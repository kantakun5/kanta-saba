package dev.fugu.jukebox.service;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.viz.VizFile;
import dev.fugu.jukebox.store.LibraryStore;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Boss;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sittable;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Villager;
import org.bukkit.entity.WanderingTrader;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Main-thread beat-synced Mob Headbang service (Req 5 & JB-11 [P1], B-260 service integration).
 * Strictly runs on the Bukkit main thread, applies MobHeadbangFilter deny-by-default rules,
 * enforces per-session (32) and global (64) per-tick caps, applies the per-group choreography
 * pose around the mob body yaw, and applies the safe grounded micro-hop (velY=0.18 only when
 * onGround &amp; headroom passable &amp; |velY|&lt;0.05). Never modifies fallDistance; the only AI
 * change is the temporary named-villager/trader freeze (B-260 rev4: setAI(false) while applying,
 * restored with setAI(true) when no longer applied, on close, or when the setting is disabled).
 * B-260b: a {@code fugujukebox:headbang_frozen_noai} BYTE marker is written before freezing and
 * removed only after AI restoration succeeds, so chunk load/unload and plugin enable can recover
 * mobs whose freeze outlived an unload or crash. Player-set NoAI without the marker is never touched.
 *
 * <p>.viz files are loaded on a single background thread into an in-service mirror cache;
 * the main thread only reads the mirror and falls back immediately on a miss, so it never
 * performs file I/O or CRC/parsing. Retry deadlines and hop elapsed times share one injected
 * monotonic clock (ms); the wall-clock {@code nowMs} tick argument is used only for session
 * playback positions.</p>
 */
public final class MobHeadbangService {
    public static final int DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK = MobHeadbangFilter.DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK;

    /** PDC namespace of the frozen-NoAI marker; equals the namespace derived from plugin name {@code FuguJukebox}. */
    public static final String PDC_FROZEN_NOAI_NAMESPACE = "fugujukebox";
    /** PDC key name of the frozen-NoAI marker (BYTE value {@code 1}). */
    public static final String PDC_FROZEN_NOAI_KEY = "headbang_frozen_noai";
    /** Marker key {@code fugujukebox:headbang_frozen_noai} (same key as {@code new NamespacedKey(plugin, PDC_FROZEN_NOAI_KEY)}). */
    public static final NamespacedKey FROZEN_NOAI_KEY =
            new NamespacedKey(PDC_FROZEN_NOAI_NAMESPACE, PDC_FROZEN_NOAI_KEY);

    static final int VIZ_MIRROR_MAX = 32;
    static final long VIZ_RETRY_INTERVAL_MS = 30_000L;
    static final int VIZ_RETRY_MAX = 512;
    static final int HOP_TRACKER_MAX = 4096;
    static final long HOP_EXPIRY_MS = 10_000L;
    private static final long SCAN_INTERVAL_TICKS = 4L;

    /** Mirror entry built once on the background thread; the beat array is shared by reference (never mutated). */
    record VizEntry(VizFile viz, int[] sortedBeatTimes) {
    }

    /** Per-session status cache entry (main-thread confined reads/writes). */
    record SessionBeat(String sessionId, String audioHash, long startedAtServerMs,
                       MobHeadbangBeatAnalysis.BeatView beat) {
    }

    private volatile JukeboxConfig config;
    private final NamespacedKey frozenNoAiKey;
    private final LibraryStore libraryStore;
    private final int maxScannedEntitiesPerTick;
    private final LongSupplier monotonicMs;
    private final ExecutorService injectedExecutor; // null => lazy internal single-thread daemon executor
    private volatile ExecutorService internalExecutor;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    // Package-private for same-package tests; production writes happen only on the viz executor thread.
    final ConcurrentHashMap<String, VizEntry> vizMirror = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, Boolean> vizInFlight = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, Long> vizRetryAfterMs = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<String> vizMirrorOrder = new ConcurrentLinkedQueue<>();

    private final LinkedHashMap<UUID, Long> lastHopMsByMob = new LinkedHashMap<>();

    /** Freeze-managed named villagers/traders (UUID -&gt; last-applied monotonic ms). Main-thread confined; package-private for tests. */
    final Map<UUID, Long> frozenVillagers = new LinkedHashMap<>();

    /** Entity lookup for freeze release; defaults to {@code Bukkit.getEntity}, substituted in tests. Main-thread confined. */
    Function<UUID, Entity> frozenEntityLookup = Bukkit::getEntity;

    private final Map<String, SessionBeat> lastBeatBySession = new LinkedHashMap<>();
    private Map<String, List<Mob>> cachedSelectedBySession = new LinkedHashMap<>();
    private long lastScanTick = -SCAN_INTERVAL_TICKS;
    private long tickCounter;

    public MobHeadbangService(JukeboxConfig config, LibraryStore libraryStore) {
        this(config, libraryStore, DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK);
    }

    public MobHeadbangService(JukeboxConfig config, LibraryStore libraryStore, int maxScannedEntitiesPerTick) {
        this(config, libraryStore, maxScannedEntitiesPerTick, null, null, FROZEN_NOAI_KEY);
    }

    /**
     * Plugin constructor carrying the plugin-derived marker key
     * ({@code new NamespacedKey(plugin, PDC_FROZEN_NOAI_KEY)}, namespace {@code fugujukebox},
     * equal to {@link #FROZEN_NOAI_KEY}).
     */
    public MobHeadbangService(JukeboxConfig config, LibraryStore libraryStore, NamespacedKey frozenNoAiKey) {
        this(config, libraryStore, DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK, null, null, frozenNoAiKey);
    }

    /** Test-injectable constructor: the injected executor is owned by this service and shut down by {@link #close()}. */
    public MobHeadbangService(JukeboxConfig config, LibraryStore libraryStore,
                              ExecutorService executor, LongSupplier monotonicMs) {
        this(config, libraryStore, DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK, executor, monotonicMs, FROZEN_NOAI_KEY);
    }

    public MobHeadbangService(JukeboxConfig config, LibraryStore libraryStore, int maxScannedEntitiesPerTick,
                              ExecutorService executor, LongSupplier monotonicMs) {
        this(config, libraryStore, maxScannedEntitiesPerTick, executor, monotonicMs, FROZEN_NOAI_KEY);
    }

    public MobHeadbangService(JukeboxConfig config, LibraryStore libraryStore, int maxScannedEntitiesPerTick,
                              ExecutorService executor, LongSupplier monotonicMs, NamespacedKey frozenNoAiKey) {
        this.config = Objects.requireNonNull(config, "config");
        this.libraryStore = Objects.requireNonNull(libraryStore, "libraryStore");
        this.maxScannedEntitiesPerTick = Math.max(1, maxScannedEntitiesPerTick);
        this.injectedExecutor = executor;
        this.monotonicMs = monotonicMs != null ? monotonicMs : () -> System.nanoTime() / 1_000_000L;
        this.frozenNoAiKey = frozenNoAiKey != null ? frozenNoAiKey : FROZEN_NOAI_KEY;
    }

    NamespacedKey frozenNoAiKey() {
        return frozenNoAiKey;
    }

    /** Swaps the live config reference; derived values (options/groups/thresholds) are re-derived every tick. */
    public void reloadConfig(JukeboxConfig newConfig) {
        this.config = Objects.requireNonNull(newConfig, "newConfig");
        if (!this.config.mobHeadbangAllowNamedVillagers()) {
            releaseAllFrozenVillagers();
        }
    }

    JukeboxConfig currentConfig() {
        return config;
    }

    /**
     * Releases every frozen named villager/trader (setAI(true) via the entity lookup), stops future
     * viz submissions (fallback behavior is preserved), and shuts the owned executor down.
     * Idempotent; safe to call before the lazy internal executor was ever created.
     */
    public void close() {
        try {
            releaseAllFrozenVillagers();
        } finally {
            if (closed.compareAndSet(false, true)) {
                ExecutorService toShutdown = injectedExecutor != null ? injectedExecutor : internalExecutor;
                if (toShutdown != null) {
                    toShutdown.shutdownNow();
                }
            }
        }
    }

    // ---------- B-260b: frozen-NoAI PDC marker ----------
    // All PDC read/write/remove operations absorb RuntimeException and fail safe:
    // an unreadable marker counts as absent (never touch player-set NoAI), a failed write
    // prevents freezing, and a failed removal keeps the management record for a later retry.

    static boolean hasFrozenNoAiMarker(Entity entity, NamespacedKey key) {
        if (entity == null || key == null) {
            return false;
        }
        try {
            PersistentDataContainer pdc = entity.getPersistentDataContainer();
            if (pdc == null) {
                return false;
            }
            Byte value = pdc.get(key, PersistentDataType.BYTE);
            return value != null && value.byteValue() == (byte) 1;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** Writes the BYTE {@code 1} marker and verifies it persisted; false on any failure. */
    static boolean writeFrozenNoAiMarker(Entity entity, NamespacedKey key) {
        if (entity == null || key == null) {
            return false;
        }
        PersistentDataContainer pdc;
        try {
            pdc = entity.getPersistentDataContainer();
            if (pdc == null) {
                return false;
            }
            pdc.set(key, PersistentDataType.BYTE, (byte) 1);
        } catch (RuntimeException ignored) {
            return false;
        }
        try {
            Byte value = pdc.get(key, PersistentDataType.BYTE);
            return value != null && value.byteValue() == (byte) 1;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** Removes the marker and verifies it is gone; false if removal or verification fails. */
    static boolean removeFrozenNoAiMarker(Entity entity, NamespacedKey key) {
        if (entity == null || key == null) {
            return false;
        }
        PersistentDataContainer pdc;
        try {
            pdc = entity.getPersistentDataContainer();
            if (pdc == null) {
                return false;
            }
            pdc.remove(key);
        } catch (RuntimeException ignored) {
            return false;
        }
        try {
            Byte value = pdc.get(key, PersistentDataType.BYTE);
            return value == null || value.byteValue() != (byte) 1;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /**
     * Releases the given frozen villagers: a valid {@link Mob} resolved via the entity lookup
     * (production: {@code Bukkit.getEntity(uuid)}) gets {@code setAI(true)} and, only after that
     * succeeds, its frozen-NoAI marker is removed. Lookup failures, null and invalid/non-mob
     * entities remove only the management record (any marker stays for load-time recovery).
     * A {@code setAI(true)} failure keeps that mob's record and marker (so a later release can
     * retry) and does not stop the remaining mobs from being released; a marker-removal failure
     * likewise keeps the record (AI already restored, so the next retry is safe).
     */
    void releaseFrozenVillagers(Set<UUID> toRelease) {
        if (toRelease == null || toRelease.isEmpty()) {
            return;
        }
        for (UUID id : toRelease) {
            if (id == null) {
                continue;
            }
            Entity entity = null;
            try {
                entity = frozenEntityLookup == null ? null : frozenEntityLookup.apply(id);
            } catch (RuntimeException ignored) {
                entity = null; // no server / entity gone: record-only removal below
            }
            if (entity instanceof Mob mob) {
                boolean valid;
                try {
                    valid = mob.isValid();
                } catch (RuntimeException ignored) {
                    continue; // cannot validate this mob: keep its record for a later retry
                }
                if (!valid) {
                    frozenVillagers.remove(id);
                    continue;
                }
                try {
                    mob.setAI(true);
                } catch (RuntimeException ignored) {
                    continue; // keep the record and marker for a later retry; other mobs still release
                }
                if (!removeFrozenNoAiMarker(mob, frozenNoAiKey)) {
                    continue; // AI is back but the marker remains: keep the record for the next retry
                }
            }
            frozenVillagers.remove(id);
        }
    }

    /** Releases every frozen villager that was not applied in the current tick. */
    void releaseUnappliedFrozenVillagers(Set<UUID> appliedThisTick) {
        releaseFrozenVillagers(computeFrozenRelease(frozenVillagers.keySet(), appliedThisTick));
    }

    private void releaseAllFrozenVillagers() {
        releaseUnappliedFrozenVillagers(Set.of());
    }

    /**
     * B-260b load-time / enable-time recovery: every {@link Mob} carrying the frozen-NoAI marker
     * gets {@code setAI(true)} plus marker removal, and any stale {@code frozenVillagers} record
     * for it is dropped. Mobs without the marker (including player-set NoAI) are never touched.
     * A per-mob failure keeps its marker (and record) for the next load/enable retry and never
     * stops the remaining entities from being processed. Main-thread only.
     */
    public void recoverLoadedEntities(Collection<? extends Entity> entities) {
        recoverMarkedEntities(entities);
    }

    /**
     * B-260b unload-time recovery: same recovery as {@link #recoverLoadedEntities} applied just
     * before the entities are saved, so a normal chunk unload does not persist {@code NoAI}
     * together with the marker. Main-thread only.
     */
    public void recoverUnloadingEntities(Collection<? extends Entity> entities) {
        recoverMarkedEntities(entities);
    }

    private void recoverMarkedEntities(Collection<? extends Entity> entities) {
        if (entities == null || entities.isEmpty()) {
            return;
        }
        for (Entity entity : entities) {
            if (!(entity instanceof Mob mob)) {
                continue;
            }
            if (!hasFrozenNoAiMarker(mob, frozenNoAiKey)) {
                continue; // no marker (player-set NoAI included): never touch the entity
            }
            try {
                mob.setAI(true);
            } catch (RuntimeException ignored) {
                continue; // keep the marker (and record) for the next load/enable retry
            }
            if (!removeFrozenNoAiMarker(mob, frozenNoAiKey)) {
                continue; // AI restored but marker remains: keep marker and record for a retry
            }
            try {
                UUID id = mob.getUniqueId();
                if (id != null) {
                    frozenVillagers.remove(id);
                }
            } catch (RuntimeException ignored) {
                // Marker is already gone; a stale record is cleaned up by the release path.
            }
        }
    }

    private ExecutorService vizExecutor() {
        ExecutorService injected = injectedExecutor;
        if (injected != null) {
            return injected;
        }
        ExecutorService existing = internalExecutor;
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            ExecutorService created = internalExecutor;
            if (created == null) {
                created = Executors.newSingleThreadExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "fugu-headbang-viz");
                    thread.setDaemon(true);
                    return thread;
                });
                internalExecutor = created;
            }
            return created;
        }
    }

    /**
     * Queues an asynchronous {@code loadVizFile} for {@code audioHash} unless a mirror entry,
     * an in-flight request, or an unexpired retry deadline already covers it.
     * Empty hashes (vanilla discs) and post-close calls are no-ops.
     */
    void requestVizAsync(String audioHash) {
        if (audioHash == null || audioHash.isEmpty() || closed.get()) {
            return;
        }
        if (vizMirror.containsKey(audioHash)) {
            return;
        }
        if (vizInFlight.putIfAbsent(audioHash, Boolean.TRUE) != null) {
            return;
        }
        long now = monotonicMs.getAsLong();
        Long retryAfter = vizRetryAfterMs.get(audioHash);
        if (retryAfter != null) {
            if (now < retryAfter) {
                vizInFlight.remove(audioHash);
                return;
            }
            vizRetryAfterMs.remove(audioHash, retryAfter); // deadline passed: lazy cleanup, retry allowed
        }
        try {
            vizExecutor().execute(() -> loadAndCacheViz(audioHash));
        } catch (RuntimeException ex) { // includes RejectedExecutionException from a shut-down executor
            vizInFlight.remove(audioHash);
            if (!closed.get()) {
                recordVizFailure(audioHash, monotonicMs.getAsLong());
            }
        }
    }

    private void loadAndCacheViz(String audioHash) {
        try {
            Optional<VizFile> loaded = libraryStore.loadVizFile(audioHash);
            if (loaded != null && loaded.isPresent()) {
                VizFile viz = loaded.get();
                int[] sortedBeatTimes = MobHeadbangBeatAnalysis.prepareBeatTimes(viz);
                putVizEntry(audioHash, new VizEntry(viz, sortedBeatTimes));
                vizRetryAfterMs.remove(audioHash);
            } else {
                recordVizFailure(audioHash, monotonicMs.getAsLong());
            }
        } catch (RuntimeException ex) {
            recordVizFailure(audioHash, monotonicMs.getAsLong());
        } finally {
            vizInFlight.remove(audioHash);
        }
    }

    void putVizEntry(String audioHash, VizEntry entry) {
        VizEntry previous = vizMirror.put(audioHash, entry);
        if (previous == null) {
            vizMirrorOrder.offer(audioHash);
            while (vizMirror.size() > VIZ_MIRROR_MAX) {
                String oldest = vizMirrorOrder.poll();
                if (oldest == null) {
                    break;
                }
                vizMirror.remove(oldest);
            }
        }
    }

    void recordVizFailure(String audioHash, long nowMonoMs) {
        vizRetryAfterMs.put(audioHash, nowMonoMs + VIZ_RETRY_INTERVAL_MS);
        trimVizRetry();
    }

    void trimVizRetry() {
        if (vizRetryAfterMs.size() <= VIZ_RETRY_MAX) {
            return;
        }
        long now = monotonicMs.getAsLong();
        vizRetryAfterMs.entrySet().removeIf(entry -> entry.getValue() <= now);
        while (vizRetryAfterMs.size() > VIZ_RETRY_MAX) {
            String evictKey = null;
            long earliest = Long.MAX_VALUE;
            for (Map.Entry<String, Long> entry : vizRetryAfterMs.entrySet()) {
                if (entry.getValue() < earliest) {
                    earliest = entry.getValue();
                    evictKey = entry.getKey();
                }
            }
            if (evictKey == null) {
                break;
            }
            vizRetryAfterMs.remove(evictKey, earliest);
        }
    }

    /**
     * Latest cached beat view for status display (main-thread reads only).
     * Returns null when nothing is cached for the session (just started, paused, disabled, or evicted).
     */
    public MobHeadbangBeatAnalysis.BeatView latestBeatForSession(String sessionId) {
        if (sessionId == null) {
            return null;
        }
        SessionBeat cached = lastBeatBySession.get(sessionId);
        return cached == null ? null : cached.beat();
    }

    /**
     * Pure beat resolution: mirror hit delegates to {@code fromViz} with the pre-sorted shared array,
     * miss yields the stateless fallback. No cloning or sorting happens here or per tick.
     */
    static MobHeadbangBeatAnalysis.BeatView resolveBeatView(VizEntry entry, long posMs, double hypeThreshold) {
        if (entry == null) {
            return MobHeadbangBeatAnalysis.fallback(posMs);
        }
        return MobHeadbangBeatAnalysis.fromViz(
                entry.viz(), entry.sortedBeatTimes(), posMs,
                MobHeadbangBeatAnalysis.BEAT_WINDOW_MS, hypeThreshold);
    }

    /**
     * Recomputes every eligible session's beat view statelessly from its current position,
     * refreshes the status cache, evicts entries for sessions that are no longer eligible,
     * and triggers asynchronous viz loads on mirror misses. Main-thread only; performs no file I/O.
     */
    void refreshBeatCache(Map<String, PlaybackSession> eligibleSessions, long nowMs) {
        Map<String, PlaybackSession> eligible = eligibleSessions == null ? Map.of() : eligibleSessions;
        lastBeatBySession.keySet().removeIf(sessionId -> !eligible.containsKey(sessionId));
        double hypeThreshold = config.mobHeadbangHypeThreshold();
        for (PlaybackSession session : eligible.values()) {
            if (session == null) {
                continue;
            }
            long posMs = session.currentPositionMs(nowMs);
            String audioHash = session.audioHash() == null ? "" : session.audioHash();
            VizEntry entry = audioHash.isEmpty() ? null : vizMirror.get(audioHash);
            if (!audioHash.isEmpty() && entry == null) {
                requestVizAsync(audioHash);
            }
            MobHeadbangBeatAnalysis.BeatView beat = resolveBeatView(entry, posMs, hypeThreshold);
            lastBeatBySession.put(session.sessionId(),
                    new SessionBeat(session.sessionId(), audioHash, session.startedAtServerMs(), beat));
        }
    }

    /**
     * Must be invoked on the Bukkit main server thread at 20Hz (every tick) so vanilla
     * LookControl never snaps head rotation back to 0 on odd ticks.
     * Entity scanning is cached every 4 ticks (5Hz) as a hint while beat-synced motion revalidates at 20Hz.
     */
    public void tickMainThread(Collection<PlaybackSession> activeSessions, long nowMs) {
        tickCounter++;
        long monoNow = monotonicMs.getAsLong();
        if ((tickCounter % 200L) == 0L && !lastHopMsByMob.isEmpty()) {
            lastHopMsByMob.entrySet().removeIf(entry -> monoNow - entry.getValue() > HOP_EXPIRY_MS);
        }
        Set<UUID> appliedThisTick = new HashSet<>();
        if (activeSessions == null || activeSessions.isEmpty()) {
            cachedSelectedBySession.clear();
            lastBeatBySession.clear();
            releaseUnappliedFrozenVillagers(appliedThisTick);
            if (!lastHopMsByMob.isEmpty() && (tickCounter % 100L) == 0L) {
                lastHopMsByMob.clear();
            }
            return;
        }

        JukeboxConfig currentConfig = this.config;
        double radius = currentConfig.mobHeadbangRadius();
        double radiusSq = radius * radius;
        Map<String, PlaybackSession> eligibleSessions = new LinkedHashMap<>();

        for (PlaybackSession session : activeSessions) {
            if (session == null || session.paused()) {
                continue;
            }
            PlayerJukeboxSettings ownerSettings = libraryStore.getSettings(session.ownerUuid());
            if (ownerSettings == null || !ownerSettings.mobHeadbangEnabled()) {
                continue;
            }
            World world = Bukkit.getWorld(session.worldUuid());
            if (world == null) {
                continue;
            }
            int chunkX = ((int) Math.floor(session.x())) >> 4;
            int chunkZ = ((int) Math.floor(session.z())) >> 4;
            if (!world.isChunkLoaded(chunkX, chunkZ)) {
                continue;
            }
            eligibleSessions.put(session.sessionId(), session);
        }

        refreshBeatCache(eligibleSessions, nowMs);

        if (eligibleSessions.isEmpty()) {
            cachedSelectedBySession.clear();
            releaseUnappliedFrozenVillagers(appliedThisTick);
            return;
        }

        MobHeadbangFilter.EligibilityOptions options = optionsFromConfig(currentConfig);
        Set<MobHeadbangChoreography.MobGroup> enabledGroups =
                enabledGroupsFromConfig(currentConfig.mobHeadbangGroups());

        boolean rescan = (tickCounter - lastScanTick) >= SCAN_INTERVAL_TICKS
                || !cachedSelectedBySession.keySet().equals(eligibleSessions.keySet());
        if (rescan) {
            lastScanTick = tickCounter;
            List<MobHeadbangFilter.SessionCandidates> sessionCandidateLists = new ArrayList<>();
            Map<UUID, Mob> mobsById = new LinkedHashMap<>();
            Set<UUID> seenEntities = new HashSet<>();
            int scannedEntities = 0;

            for (PlaybackSession session : eligibleSessions.values()) {
                if (scannedEntities >= maxScannedEntitiesPerTick) {
                    break;
                }
                World world = Bukkit.getWorld(session.worldUuid());
                if (world == null) {
                    continue;
                }
                Location center = new Location(world, session.x(), session.y(), session.z());
                Collection<Entity> nearby = world.getNearbyEntities(center, radius, radius, radius, e -> e instanceof Mob);
                List<MobHeadbangFilter.MobCandidate> candidates = new ArrayList<>();
                for (Entity entity : nearby) {
                    if (scannedEntities >= maxScannedEntitiesPerTick) {
                        break;
                    }
                    if (!(entity instanceof Mob mob)) {
                        continue;
                    }
                    if (!seenEntities.add(mob.getUniqueId())) {
                        continue;
                    }
                    scannedEntities++;
                    double dSq = mob.getLocation().distanceSquared(center);
                    if (dSq > radiusSq) {
                        continue;
                    }
                    candidates.add(toCandidate(mob, dSq, frozenVillagers.keySet()));
                    mobsById.put(mob.getUniqueId(), mob);
                }
                if (!candidates.isEmpty()) {
                    sessionCandidateLists.add(new MobHeadbangFilter.SessionCandidates(session.sessionId(), candidates));
                }
            }

            Map<String, List<Mob>> nextCache = new LinkedHashMap<>();
            if (!sessionCandidateLists.isEmpty()) {
                Map<String, List<UUID>> selected = MobHeadbangFilter.selectForTick(
                        sessionCandidateLists,
                        currentConfig.mobHeadbangMaxPerSession(),
                        currentConfig.mobHeadbangGlobalTickCap(),
                        maxScannedEntitiesPerTick,
                        options,
                        enabledGroups
                );
                for (Map.Entry<String, List<UUID>> entry : selected.entrySet()) {
                    List<Mob> mobs = new ArrayList<>(entry.getValue().size());
                    for (UUID id : entry.getValue()) {
                        Mob mob = mobsById.get(id);
                        if (mob != null) {
                            mobs.add(mob);
                        }
                    }
                    if (!mobs.isEmpty()) {
                        nextCache.put(entry.getKey(), mobs);
                    }
                }
            }
            cachedSelectedBySession = nextCache;
        }

        try {
            for (Map.Entry<String, List<Mob>> entry : cachedSelectedBySession.entrySet()) {
                String sessionId = entry.getKey();
                PlaybackSession session = eligibleSessions.get(sessionId);
                if (session == null) {
                    continue; // (ii) session no longer eligible this tick: filter only, no reassignment
                }
                SessionBeat sessionBeat = lastBeatBySession.get(sessionId);
                if (sessionBeat == null) {
                    continue;
                }
                World sessionWorld = Bukkit.getWorld(session.worldUuid());
                boolean sessionEligibleNow = sessionWorld != null;
                if (!sessionEligibleNow) {
                    continue;
                }
                MobHeadbangBeatAnalysis.BeatView beat = sessionBeat.beat();
                for (Mob mob : entry.getValue()) {
                    applyHeadbangStep(mob, beat, currentConfig.mobHeadbangPhaseSpreadMs(), monoNow,
                            currentConfig.mobHeadbangAllowNamedVillagers(),
                            sessionEligibleNow, sessionWorld,
                            session.x(), session.y(), session.z(), radiusSq,
                            options, enabledGroups, appliedThisTick);
                }
            }
        } finally {
            releaseUnappliedFrozenVillagers(appliedThisTick);
        }
    }

    /** Pure distance gate for 20Hz revalidation: finite values only, {@code distanceSq <= radiusSq}. */
    static boolean isWithinRadiusSq(double distanceSq, double radiusSq) {
        return Double.isFinite(distanceSq) && Double.isFinite(radiusSq) && distanceSq <= radiusSq;
    }

    /**
     * Pure 20Hz revalidation gate: (i) mob valid & alive, (ii) session currently eligible,
     * (iii) same world within radius, (iv) filter eligibility and group gate on a fresh candidate.
     * A rejected candidate is simply not applied this tick (no promotion, no cross-session reassignment).
     */
    static boolean passesRevalidation(
            MobHeadbangFilter.MobCandidate freshCandidate,
            boolean mobValidAndAlive,
            boolean sessionCurrentlyEligible,
            boolean sameWorldWithinRadius,
            MobHeadbangFilter.EligibilityOptions options,
            Set<MobHeadbangChoreography.MobGroup> enabledGroups) {
        if (!mobValidAndAlive || !sessionCurrentlyEligible || !sameWorldWithinRadius) {
            return false;
        }
        if (freshCandidate == null) {
            return false;
        }
        return MobHeadbangFilter.isEligible(freshCandidate, options)
                && MobHeadbangFilter.isGroupEnabled(freshCandidate, enabledGroups);
    }

    static MobHeadbangFilter.EligibilityOptions optionsFromConfig(JukeboxConfig cfg) {
        if (cfg == null) {
            return MobHeadbangFilter.EligibilityOptions.DEFAULT;
        }
        return new MobHeadbangFilter.EligibilityOptions(
                cfg.mobHeadbangAllowTamedPets(), cfg.mobHeadbangAllowNamedVillagers());
    }

    /**
     * Builds the enabled group set from the config's lowercase 8-key map.
     * A null map enables all 8 groups; a missing or null value counts as enabled (config-side default).
     * An all-false map yields an empty set (fail-closed).
     */
    static Set<MobHeadbangChoreography.MobGroup> enabledGroupsFromConfig(Map<String, Boolean> groups) {
        EnumSet<MobHeadbangChoreography.MobGroup> enabled =
                EnumSet.noneOf(MobHeadbangChoreography.MobGroup.class);
        if (groups == null) {
            enabled.addAll(EnumSet.allOf(MobHeadbangChoreography.MobGroup.class));
            return enabled;
        }
        if (groupFlag(groups, "quad")) enabled.add(MobHeadbangChoreography.MobGroup.QUAD);
        if (groupFlag(groups, "humanoid")) enabled.add(MobHeadbangChoreography.MobGroup.HUMANOID);
        if (groupFlag(groups, "arthropod")) enabled.add(MobHeadbangChoreography.MobGroup.ARTHROPOD);
        if (groupFlag(groups, "small")) enabled.add(MobHeadbangChoreography.MobGroup.SMALL);
        if (groupFlag(groups, "slime")) enabled.add(MobHeadbangChoreography.MobGroup.SLIME);
        if (groupFlag(groups, "floating")) enabled.add(MobHeadbangChoreography.MobGroup.FLOATING);
        if (groupFlag(groups, "heavy")) enabled.add(MobHeadbangChoreography.MobGroup.HEAVY);
        if (groupFlag(groups, "default")) enabled.add(MobHeadbangChoreography.MobGroup.DEFAULT);
        return enabled;
    }

    private static boolean groupFlag(Map<String, Boolean> groups, String key) {
        Boolean value = groups.get(key);
        return value == null || value;
    }

    /** Wraps a finite yaw into (-180, 180]; non-finite input is returned unchanged. */
    static float normalizeYaw(float yawDeg) {
        if (!Float.isFinite(yawDeg)) {
            return yawDeg;
        }
        float yaw = yawDeg % 360.0f;
        if (yaw <= -180.0f) {
            yaw += 360.0f;
        } else if (yaw > 180.0f) {
            yaw -= 360.0f;
        }
        return yaw;
    }

    /**
     * Target head yaw relative to the mob body yaw at this tick.
     * Returns NaN when either input is non-finite (caller then applies pitch only along the eye yaw).
     * Never accumulates previous commands or previous head yaw.
     */
    static float computeTargetYaw(float bodyYawDeg, float yawOffsetDeg) {
        if (!Float.isFinite(bodyYawDeg) || !Float.isFinite(yawOffsetDeg)) {
            return Float.NaN;
        }
        return normalizeYaw(bodyYawDeg + yawOffsetDeg);
    }

    /** lookAt target point: from the eye, horizontal 3.0 along {@code yawDeg} and pitch {@code pitchDeg} over 3.0. */
    static double[] lookTarget(double eyeX, double eyeY, double eyeZ, float yawDeg, float pitchDeg) {
        double yawRad = Math.toRadians(yawDeg);
        double pitchRad = Math.toRadians(pitchDeg);
        double horiz = Math.cos(pitchRad) * 3.0;
        double tx = eyeX - Math.sin(yawRad) * horiz;
        double ty = eyeY - Math.sin(pitchRad) * 3.0;
        double tz = eyeZ + Math.cos(yawRad) * horiz;
        return new double[]{tx, ty, tz};
    }

    /** Missing entry means "never hopped" (elapsed infinity, hop allowed); negative elapsed suppresses. */
    static long elapsedSinceHopMs(Map<UUID, Long> lastHopByMob, UUID mobId, long nowMonoMs) {
        if (lastHopByMob == null || mobId == null) {
            return Long.MAX_VALUE;
        }
        Long lastHop = lastHopByMob.get(mobId);
        return lastHop == null ? Long.MAX_VALUE : nowMonoMs - lastHop;
    }

    /** Records a hop timestamp, refreshing insertion order and evicting eldest entries beyond the cap. */
    static void putHopTimestamp(LinkedHashMap<UUID, Long> lastHopByMob, UUID mobId, long nowMonoMs) {
        if (lastHopByMob == null || mobId == null) {
            return;
        }
        lastHopByMob.remove(mobId);
        lastHopByMob.put(mobId, nowMonoMs);
        while (lastHopByMob.size() > HOP_TRACKER_MAX) {
            Iterator<UUID> iterator = lastHopByMob.keySet().iterator();
            if (!iterator.hasNext()) {
                break;
            }
            iterator.next();
            iterator.remove();
        }
    }

    /**
     * One-mob 20Hz application step, extracted from the Bukkit-static tick loop so it can be
     * exercised with Proxy fakes: revalidate (valid/alive, session eligible, same world within
     * radius, filter + group gates on a fresh candidate), freeze if needed, apply the headbang,
     * and only after a successful application record a freeze-managed mob in {@code appliedThisTick}.
     * Returns true when the headbang was applied this tick.
     */
    boolean applyHeadbangStep(Mob mob, MobHeadbangBeatAnalysis.BeatView beat, double phaseSpreadMs, long monoNowMs,
                              boolean allowNamedVillagers,
                              boolean sessionCurrentlyEligible, World sessionWorld,
                              double sessionX, double sessionY, double sessionZ, double radiusSq,
                              MobHeadbangFilter.EligibilityOptions options,
                              Set<MobHeadbangChoreography.MobGroup> enabledGroups,
                              Set<UUID> appliedThisTick) {
        if (mob == null) {
            return false;
        }
        boolean mobValidAndAlive = mob.isValid() && !mob.isDead(); // (i)
        if (!mobValidAndAlive) {
            return false;
        }
        Location mobLocation = mob.getLocation();
        boolean sameWorld = mob.getWorld() == sessionWorld; // (iii) same world
        double dx = mobLocation.getX() - sessionX;
        double dy = mobLocation.getY() - sessionY;
        double dz = mobLocation.getZ() - sessionZ;
        double distanceSq = dx * dx + dy * dy + dz * dz;
        boolean withinRadius = sameWorld && isWithinRadiusSq(distanceSq, radiusSq);
        MobHeadbangFilter.MobCandidate fresh = toCandidate(mob, distanceSq, frozenVillagers.keySet()); // (iv) fresh snapshot
        if (!passesRevalidation(fresh, mobValidAndAlive, sessionCurrentlyEligible, withinRadius, options, enabledGroups)) {
            return false;
        }
        boolean frozen = freezeVillager(mob, frozenVillagers, monoNowMs, allowNamedVillagers, frozenNoAiKey);
        applyHeadbang(mob, beat, phaseSpreadMs, monoNowMs);
        if (frozen && appliedThisTick != null) {
            appliedThisTick.add(mob.getUniqueId());
        }
        return true;
    }

    void applyHeadbang(Mob mob, MobHeadbangBeatAnalysis.BeatView beat, double phaseSpreadMs, long monoNowMs) {
        MobHeadbangChoreography.MobGroup group =
                MobHeadbangChoreography.classify(mob.getType().name());
        // beat.posMs() is the authoritative position for this tick (service and beat view generated together).
        MobHeadbangChoreography.Pose pose = MobHeadbangChoreography.pose(
                group, beat, beat.posMs(), mob.getUniqueId(), phaseSpreadMs);
        Location loc = mob.getLocation();
        Location eye = mob.getEyeLocation();
        float clampedPitch = Math.max(-40.0f, Math.min(40.0f, pose.pitchDeg()));
        UUID mobId = mob.getUniqueId();
        boolean freezeManaged = mobId != null && frozenVillagers != null && frozenVillagers.containsKey(mobId);
        if (freezeManaged) {
            // Rev5: while frozen (NoAI) LookControl never ticks, so lookAt would never take
            // effect. Apply the rotation directly instead: keep the current body yaw unchanged
            // (pitch only, no yaw offset). Non-finite body yaw falls back to a finite eye yaw,
            // then to 0, so setRotation never receives a non-finite yaw.
            float bodyYaw = loc.getYaw();
            if (!Float.isFinite(bodyYaw)) {
                float eyeYaw = eye.getYaw();
                bodyYaw = Float.isFinite(eyeYaw) ? eyeYaw : 0.0f;
            }
            mob.setRotation(bodyYaw, clampedPitch);
        } else {
            // B-260 plan §3.5 rev6 fallback: CUT04 attempt4 observed ON_CALM body-yaw drift
            // 10.78deg > 5deg threshold (vanilla RandomLookAroundGoal noise also rotates yaw/body
            // during OFF intervals), so the applied yaw amplitude is reset to 0 for re-validation
            // and production yaw sway application requires separate approval.
            // MobHeadbangChoreography.Pose.yawOffsetDeg() (±18 clamp) is kept computed/tested
            // for that future approval; only this service application uses offset 0 (body yaw only).
            float lookYawDeg = computeTargetYaw(loc.getYaw(), 0.0f);
            if (!Float.isFinite(lookYawDeg)) {
                lookYawDeg = eye.getYaw(); // body yaw unusable: pitch only along the current eye direction
            }
            // Use Paper Mob#lookAt so LookControl actively drives the head during level.tick()
            // instead of resetting rotation back to 0 after the Bukkit scheduler heartbeat.
            double[] target = lookTarget(eye.getX(), eye.getY(), eye.getZ(), lookYawDeg, clampedPitch);
            mob.lookAt(target[0], target[1], target[2], 60.0f, 45.0f);
        }

        long elapsedSinceLastHop = elapsedSinceHopMs(lastHopMsByMob, mob.getUniqueId(), monoNowMs);
        if (MobHeadbangChoreography.shouldHop(group, beat, elapsedSinceLastHop)) {
            Vector vel = mob.getVelocity();
            boolean onGround = mob.isOnGround();
            Block headAbove = loc.clone().add(0.0, mob.getHeight() + 0.35, 0.0).getBlock();
            boolean headroomPassable = headAbove.isPassable();
            if (MobHeadbangFilter.canSafeMicroHop(onGround, headroomPassable, vel.getY())) {
                // Safe micro-hop: 0.18 Y velocity causes zero fall damage and does not alter fallDistance
                mob.setVelocity(new Vector(vel.getX(), MobHeadbangFilter.SAFE_HOP_VELOCITY_Y, vel.getZ()));
                putHopTimestamp(lastHopMsByMob, mob.getUniqueId(), monoNowMs);
            }
        }
    }

    /** Freeze eligibility (B-260 rev4): named villagers/traders only. Null mob is not eligible. */
    static boolean isFreezeEligible(Mob mob) {
        if (mob == null) {
            return false;
        }
        return (mob instanceof Villager || mob instanceof WanderingTrader) && mob.customName() != null;
    }

    /** Freeze gate: eligible and named-villager participation allowed by config. */
    static boolean shouldFreezeVillager(Mob mob, boolean allowNamedVillagers) {
        return allowNamedVillagers && isFreezeEligible(mob);
    }

    /**
     * Freezes an eligible named villager/trader for this tick's application using the default
     * {@link #FROZEN_NOAI_KEY} marker; see the key-taking overload.
     */
    static boolean freezeVillager(Mob mob, Map<UUID, Long> frozenVillagers, long monoNowMs, boolean allowNamedVillagers) {
        return freezeVillager(mob, frozenVillagers, monoNowMs, allowNamedVillagers, FROZEN_NOAI_KEY);
    }

    /**
     * Freezes an eligible named villager/trader for this tick's application: unmanaged mobs get
     * the frozen-NoAI marker written first and then {@code setAI(false)}; already-managed mobs
     * get {@code setAI(false)} re-applied (with the marker re-confirmed) when their AI was
     * externally turned back on, otherwise only the marker presence and the last-applied
     * timestamp are refreshed. A marker-write failure returns false without touching AI or
     * registering/refreshing. A {@code setAI(false)} failure rolls the marker back and returns
     * false without registering or refreshing the timestamp (a managed mob keeps its existing
     * record for the release path).
     * Returns true when the mob is freeze-managed after the call (caller records it as applied).
     * A mob that already has no AI outside management (player-set NoAI, no marker) stays
     * unmanaged and untouched so that release never flips a player-set flag back on; such mobs
     * are filtered out before this point anyway.
     */
    static boolean freezeVillager(Mob mob, Map<UUID, Long> frozenVillagers, long monoNowMs,
                                  boolean allowNamedVillagers, NamespacedKey frozenNoAiKey) {
        if (mob == null || frozenVillagers == null || !shouldFreezeVillager(mob, allowNamedVillagers)) {
            return false;
        }
        NamespacedKey markerKey = frozenNoAiKey != null ? frozenNoAiKey : FROZEN_NOAI_KEY;
        UUID id = mob.getUniqueId();
        if (id == null) {
            return false;
        }
        if (!frozenVillagers.containsKey(id)) {
            if (!mob.hasAI()) {
                return false; // player-set NoAI outside management: leave AI and PDC untouched
            }
            if (!writeFrozenNoAiMarker(mob, markerKey)) {
                return false; // marker could not be written: do not freeze, AI untouched
            }
            try {
                mob.setAI(false);
            } catch (RuntimeException ignored) {
                removeFrozenNoAiMarker(mob, markerKey); // roll back; not registered
                return false;
            }
        } else if (mob.hasAI()) {
            // Externally re-enabled while managed: re-confirm the marker before re-freezing.
            if (!writeFrozenNoAiMarker(mob, markerKey)) {
                return false; // record kept, timestamp not refreshed, AI untouched
            }
            try {
                mob.setAI(false);
            } catch (RuntimeException ignored) {
                removeFrozenNoAiMarker(mob, markerKey); // roll back; record kept, timestamp not refreshed
                return false;
            }
        } else if (!hasFrozenNoAiMarker(mob, markerKey) && !writeFrozenNoAiMarker(mob, markerKey)) {
            return false; // still frozen but the marker cannot be ensured: keep record, no refresh
        }
        frozenVillagers.put(id, monoNowMs);
        return true;
    }

    /** Pure difference {@code frozenIds - appliedIds} (null inputs treated as empty); inputs are not mutated. */
    static Set<UUID> computeFrozenRelease(Set<UUID> frozenIds, Set<UUID> appliedIds) {
        Set<UUID> release = new LinkedHashSet<>();
        if (frozenIds == null || frozenIds.isEmpty()) {
            return release;
        }
        Set<UUID> applied = appliedIds == null ? Set.of() : appliedIds;
        for (UUID id : frozenIds) {
            if (id != null && !applied.contains(id)) {
                release.add(id);
            }
        }
        return release;
    }

    static MobHeadbangFilter.MobCandidate toCandidate(Mob mob, double distanceSq) {
        return toCandidate(mob, distanceSq, Set.of());
    }

    /**
     * Candidate snapshot where freeze-managed mobs count as {@code hasAi=true} even though
     * freezing set their AI off; every other field matches {@link #toCandidate(Mob, double)}.
     */
    static MobHeadbangFilter.MobCandidate toCandidate(Mob mob, double distanceSq, Set<UUID> frozenIds) {
        UUID uniqueId = mob.getUniqueId();
        boolean hasAi = mob.hasAI() || (frozenIds != null && uniqueId != null && frozenIds.contains(uniqueId));
        boolean bossInterface = mob instanceof Boss;
        boolean tamed = (mob instanceof Tameable t) && (t.isTamed() || t.getOwnerUniqueId() != null);
        boolean sittingTameable = (mob instanceof Sittable s) && s.isSitting();
        boolean namedVillager = (mob instanceof Villager || mob instanceof WanderingTrader)
                && mob.customName() != null;
        Set<String> pdcTokens = new HashSet<>();
        for (NamespacedKey key : mob.getPersistentDataContainer().getKeys()) {
            pdcTokens.add(key.getNamespace());
            pdcTokens.add(key.asString());
        }
        boolean isArmorStand = mob instanceof ArmorStand;
        boolean isPlayer = mob instanceof Player;
        String typeName = isArmorStand ? "ARMOR_STAND" : (isPlayer ? "PLAYER" : mob.getType().name());
        return new MobHeadbangFilter.MobCandidate(
                uniqueId,
                typeName,
                bossInterface,
                !mob.isDead(),
                mob.isValid(),
                mob.isInvulnerable(),
                hasAi,
                mob.isSilent(),
                mob.isLeashed(),
                mob.isInsideVehicle(),
                !mob.getPassengers().isEmpty(),
                ((LivingEntity) mob).isSleeping(),
                tamed,
                sittingTameable,
                namedVillager,
                pdcTokens,
                mob.getScoreboardTags(),
                distanceSq
        );
    }
}
