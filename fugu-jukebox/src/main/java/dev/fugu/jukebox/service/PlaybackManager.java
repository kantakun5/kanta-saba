package dev.fugu.jukebox.service;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.model.ListeningEntry;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.security.JukeboxToken;
import dev.fugu.jukebox.core.viz.VizFile;
import dev.fugu.jukebox.net.JukeboxPacketSender;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import dev.fugu.jukebox.store.LibraryStore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Coordinates all active PLACED, BACKPACK, and VANILLA_DISC jukebox sessions.
 * Runs a 10Hz main-thread tick pushing +150ms VizBundle frames, per-recipient signed tokens,
 * periodic 10-minute token refresh, NEARBY_PLAYING, token-free TAB_ROSTER, and 0-second track grabs.
 */
public final class PlaybackManager {
    private static final int VIZ_LOOKAHEAD_FRAMES = 4; // 4 * 50ms = 200ms (+150ms ahead)
    private static final int NEARBY_BROADCAST_EVERY_TICKS = 10; // every 1s (at 10Hz)
    private static final int TAB_BROADCAST_EVERY_TICKS = 5;     // every 0.5s (at 10Hz)
    private static final int MAX_NEARBY_ENTRIES = 32;
    public static final String NON_MOD_NEARBY_NOTICE =
            "近くでジュークボックスが再生中です（Companion MOD を入れると音楽を聴けます）";

    private final JukeboxConfig config;
    private final LibraryStore libraryStore;
    private final JukeboxRegistry registry;
    private final VanillaDiscCoordinator discCoordinator;
    private final ListeningRosterService rosterService;
    private final WorldHologramService hologramService;
    private final MobHeadbangService headbangService;
    private final Logger logger;
    private volatile JukeboxPacketSender packetSender;

    private final SyncListenService syncListenService = new SyncListenService();
    private final Map<UUID, PlaybackSession> sessionsByInstance =
            Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String, UUID> instanceBySessionId = new ConcurrentHashMap<>();
    private final Set<UUID> companionHelloPlayers = ConcurrentHashMap.newKeySet();
    private final ThreadLocal<Boolean> checkingSenderHello = ThreadLocal.withInitial(() -> false);
    private final Map<String, Set<UUID>> nonModNotifiedBySession = new HashMap<>();
    private final Map<UUID, String> lastSpatialModeByListener = new HashMap<>();
    private Supplier<Collection<? extends Player>> onlinePlayersSupplier =
            () -> Bukkit.getServer() == null ? List.of() : Bukkit.getOnlinePlayers();
    private long tickCount;

    public PlaybackManager(
            JukeboxConfig config,
            LibraryStore libraryStore,
            JukeboxRegistry registry,
            VanillaDiscCoordinator discCoordinator,
            ListeningRosterService rosterService,
            WorldHologramService hologramService,
            MobHeadbangService headbangService,
            Logger logger
    ) {
        this.config = Objects.requireNonNull(config, "config");
        this.libraryStore = Objects.requireNonNull(libraryStore, "libraryStore");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.discCoordinator = Objects.requireNonNull(discCoordinator, "discCoordinator");
        this.rosterService = Objects.requireNonNull(rosterService, "rosterService");
        this.hologramService = Objects.requireNonNull(hologramService, "hologramService");
        this.headbangService = Objects.requireNonNull(headbangService, "headbangService");
        this.logger = logger;
        this.hologramService.setCompanionModCheck(this::hasCompletedHelloForPlayback);
    }

    public void setPacketSender(JukeboxPacketSender sender) {
        this.packetSender = sender;
    }

    void setOnlinePlayersSupplierForTesting(Supplier<Collection<? extends Player>> supplier) {
        this.onlinePlayersSupplier = supplier != null
                ? supplier
                : (() -> Bukkit.getServer() == null ? List.of() : Bukkit.getOnlinePlayers());
    }

    public boolean isCompanionHelloPlayer(UUID playerUuid) {
        return playerUuid != null && companionHelloPlayers.contains(playerUuid);
    }

    private boolean hasCompletedHelloForPlayback(UUID playerUuid) {
        if (isCompanionHelloPlayer(playerUuid)) {
            return true;
        }
        if (playerUuid == null || Boolean.TRUE.equals(checkingSenderHello.get())) {
            return false;
        }
        JukeboxPacketSender sender = packetSender;
        if (sender == null) {
            return false;
        }
        checkingSenderHello.set(true);
        try {
            return sender.hasCompletedHello(playerUuid);
        } finally {
            checkingSenderHello.remove();
        }
    }

    public boolean isInstanceOwnerOrAdmin(Player actor, UUID instanceId) {
        if (actor == null) {
            return false;
        }
        if (instanceId == null) {
            return true;
        }
        boolean isAdmin = actor.hasPermission("fugujukebox.admin");
        Optional<JukeboxRegistry.JukeboxInstance> inst = registry.findById(instanceId);
        if (inst.isPresent()) {
            return registry.canModify(inst.get(), actor.getUniqueId(), isAdmin);
        }
        PlaybackSession session = sessionsByInstance.get(instanceId);
        if (session != null) {
            return isAdmin || session.ownerUuid().equals(actor.getUniqueId());
        }
        return false;
    }

    public Collection<PlaybackSession> activeSessions() {
        synchronized (sessionsByInstance) {
            return List.copyOf(sessionsByInstance.values());
        }
    }

    public Optional<PlaybackSession> findByInstance(UUID instanceId) {
        return instanceId == null ? Optional.empty() : Optional.ofNullable(sessionsByInstance.get(instanceId));
    }

    public Optional<PlaybackSession> findBySessionId(String sessionId) {
        if (sessionId == null) return Optional.empty();
        synchronized (sessionsByInstance) {
            UUID instId = instanceBySessionId.get(sessionId);
            if (instId == null) {
                return Optional.empty();
            }
            PlaybackSession session = sessionsByInstance.get(instId);
            return (session != null && sessionId.equals(session.sessionId()))
                    ? Optional.of(session)
                    : Optional.empty();
        }
    }

    public Optional<PlaybackSession> findSessionById(String sessionId) {
        return findBySessionId(sessionId);
    }

    public Optional<PlaybackSession> findByOwner(UUID ownerUuid) {
        if (ownerUuid == null) return Optional.empty();
        for (PlaybackSession s : activeSessions()) {
            if (s.ownerUuid().equals(ownerUuid)) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    public Optional<PlaybackSession> findByBlock(BlockKey key) {
        if (key == null) return Optional.empty();
        Optional<JukeboxRegistry.JukeboxInstance> inst = registry.findByBlock(key);
        if (inst.isPresent()) {
            PlaybackSession s = sessionsByInstance.get(inst.get().instanceId());
            if (s != null) return Optional.of(s);
        }
        for (PlaybackSession s : activeSessions()) {
            if (s.mode() != PlaybackSession.Mode.BACKPACK && key.equals(s.blockKey())) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    public SyncListenService syncListenService() {
        return syncListenService;
    }

    public boolean isCoverVisibleToPlayer(UUID playerUuid, String coverHash) {
        if (playerUuid == null || coverHash == null || coverHash.isEmpty()) {
            return false;
        }
        if (libraryStore.ownsCoverHash(playerUuid, coverHash)) {
            return true;
        }
        if (rosterService.hasCoverHash(coverHash)) {
            return true;
        }
        Optional<UUID> syncHost = syncListenService.getHost(playerUuid);
        for (PlaybackSession s : activeSessions()) {
            if (!coverHash.equals(s.coverHash())) {
                continue;
            }
            if (s.ownerUuid().equals(playerUuid) || s.listenersMap().containsKey(playerUuid)) {
                return true;
            }
            if (syncHost.isPresent() && syncHost.get().equals(s.ownerUuid())) {
                return true;
            }
            if (!s.paused() && s.mode() != PlaybackSession.Mode.VANILLA_DISC
                    && isSyncAllowedForPlayer(s.ownerUuid())) {
                return true;
            }
        }
        return false;
    }

    public String playTrack(Player actor, UUID instanceId, String trackId) {
        Objects.requireNonNull(actor, "actor");
        Optional<TrackMeta> trackOpt = libraryStore.getTrack(actor.getUniqueId(), trackId);
        if (trackOpt.isEmpty()) {
            return "指定された曲が見つかりません";
        }
        JukeboxRegistry.JukeboxInstance inst = resolveControllableInstance(actor, instanceId);
        if (inst == null) {
            return "再生先のジュークボックスが見つかりません（設置するか /jb backpack で背負ってください）";
        }
        startPlayback(actor, inst, trackOpt.get(), "", List.of(trackOpt.get()), 0, 0L, false);
        return "";
    }

    public String playAlbum(Player actor, UUID instanceId, String albumId, int startIndex) {
        Objects.requireNonNull(actor, "actor");
        Optional<Album> albumOpt = libraryStore.getAlbum(actor.getUniqueId(), albumId);
        if (albumOpt.isEmpty()) {
            return "指定されたアルバムが見つかりません";
        }
        List<TrackMeta> tracks = libraryStore.resolveAlbumTracks(actor.getUniqueId(), albumId);
        if (tracks.isEmpty()) {
            return "アルバムに曲がありません";
        }
        JukeboxRegistry.JukeboxInstance inst = resolveControllableInstance(actor, instanceId);
        if (inst == null) {
            return "再生先のジュークボックスが見つかりません（設置するか /jb backpack で背負ってください）";
        }
        int idx = Math.max(0, Math.min(tracks.size() - 1, startIndex));
        startPlayback(actor, inst, tracks.get(idx), albumId, tracks, idx, 0L, false);
        return "";
    }

    public void startPlayback(
            Player actor,
            JukeboxRegistry.JukeboxInstance inst,
            TrackMeta track,
            String albumId,
            List<TrackMeta> queue,
            int queueIndex,
            long initialPosMs,
            boolean paused
    ) {
        // Mutual exclusion: starting own playback cancels any active sync listen for owner/actor
        if (syncListenService.isSyncing(inst.ownerUuid())) {
            stopSyncListen(inst.ownerUuid(), "自分の再生を開始したため同期聴取を終了しました");
        }
        if (actor != null && !actor.getUniqueId().equals(inst.ownerUuid())
                && syncListenService.isSyncing(actor.getUniqueId())) {
            stopSyncListen(actor.getUniqueId(), "自分の再生を開始したため同期聴取を終了しました");
        }
        long now = System.currentTimeMillis();
        PlaybackSession existing;
        synchronized (sessionsByInstance) {
            existing = sessionsByInstance.remove(inst.instanceId());
            if (existing != null) {
                instanceBySessionId.remove(existing.sessionId(), inst.instanceId());
            }
        }
        if (existing != null) {
            System.out.println("[jb-srv-diag] startPlayback replacing existing sessionId=" + existing.sessionId() + " instanceId=" + existing.instanceId());
            nonModNotifiedBySession.remove(existing.sessionId());
            broadcastStop(existing);
        }

        PlaybackSession.Mode mode = inst.state() == JukeboxRegistry.State.CARRIED
                ? PlaybackSession.Mode.BACKPACK
                : PlaybackSession.Mode.PLACED;
        UUID worldUuid;
        String worldName;
        String bukkitWorldName;
        double x;
        double y;
        double z;
        if (mode == PlaybackSession.Mode.BACKPACK) {
            Location loc = actor.getLocation();
            World w = loc.getWorld();
            worldUuid = w.getUID();
            worldName = worldKeyString(w);
            bukkitWorldName = bukkitWorldNameString(w);
            x = loc.getX();
            y = loc.getY() + 1.0;
            z = loc.getZ();
        } else {
            World w = lookupWorld(inst.worldUuid());
            if (w == null && actor != null && actor.getWorld() != null && inst.worldUuid().equals(actor.getWorld().getUID())) {
                w = actor.getWorld();
            }
            worldUuid = inst.worldUuid();
            worldName = worldKeyString(w);
            bukkitWorldName = bukkitWorldNameString(w);
            x = inst.blockX() + 0.5;
            y = inst.blockY() + 0.5;
            z = inst.blockZ() + 0.5;
        }

        PlayerJukeboxSettings ownerSettings = libraryStore.getSettings(inst.ownerUuid());
        EqProfile emitterEq = ownerSettings.eq().activeOwnProfile();
        long eqRev = ownerSettings.eq().revision();

        long epoch = 1L;
        if (mode == PlaybackSession.Mode.PLACED && inst.blockKey() != null) {
            VanillaDiscCoordinator.EntryState discEntry = discCoordinator.onCustomPlayStart(
                    inst.blockKey(), inst.instanceId(), inst.ownerUuid(),
                    track.trackId(), albumId, queueIndex, initialPosMs, paused
            );
            epoch = discEntry.interruptEpoch();
        }

        String sessionId = "ses_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        PlaybackSession session = new PlaybackSession(
                sessionId,
                inst.instanceId(),
                inst.ownerUuid(),
                actor.getName(),
                mode,
                worldUuid,
                worldName,
                bukkitWorldName,
                x, y, z,
                config.maxRangeMeters(),
                track,
                albumId,
                queue,
                queueIndex,
                "",
                "",
                epoch,
                now,
                initialPosMs,
                paused,
                emitterEq,
                eqRev
        );
        session.setSyncSeq(syncListenService.nextSyncSeq());
        synchronized (sessionsByInstance) {
            PlaybackSession prev = sessionsByInstance.put(inst.instanceId(), session);
            if (prev != null && !prev.sessionId().equals(session.sessionId())) {
                instanceBySessionId.remove(prev.sessionId(), inst.instanceId());
            }
            instanceBySessionId.put(sessionId, inst.instanceId());
        }
        persistPlaybackSnapshotQuietly(inst.instanceId(), track.trackId(), albumId, queueIndex, initialPosMs, paused);
        syncListenersForSession(session, now, true);
        refreshSyncSpatialStatesForSession(session);
    }

    public String control(Player actor, UUID instanceId, String action, long positionMs) {
        PlaybackSession session = resolveControllableSession(actor, instanceId);
        if (session == null) {
            return "操作可能な再生セッションがありません";
        }
        boolean isAdmin = actor.hasPermission("fugujukebox.admin");
        if (!isAdmin && !session.ownerUuid().equals(actor.getUniqueId())) {
            return "他人のジュークボックスは操作できません";
        }
        long now = System.currentTimeMillis();
        switch (action.toUpperCase(java.util.Locale.ROOT)) {
            case "PAUSE" -> {
                session.setPaused(true, now);
                session.setSyncSeq(syncListenService.nextSyncSeq());
                if (session.mode() == PlaybackSession.Mode.PLACED) {
                    discCoordinator.updateCustomPosition(session.blockKey(), session.currentPositionMs(now), true);
                }
                persistSessionSnapshot(session, now);
                pushUpsertToAllListeners(session, now);
            }
            case "RESUME" -> {
                session.setPaused(false, now);
                session.setSyncSeq(syncListenService.nextSyncSeq());
                if (session.mode() == PlaybackSession.Mode.PLACED) {
                    discCoordinator.updateCustomPosition(session.blockKey(), session.currentPositionMs(now), false);
                }
                persistSessionSnapshot(session, now);
                pushUpsertToAllListeners(session, now);
            }
            case "PLAY_PAUSE" -> {
                session.setPaused(!session.paused(), now);
                session.setSyncSeq(syncListenService.nextSyncSeq());
                if (session.mode() == PlaybackSession.Mode.PLACED) {
                    discCoordinator.updateCustomPosition(session.blockKey(), session.currentPositionMs(now), session.paused());
                }
                persistSessionSnapshot(session, now);
                pushUpsertToAllListeners(session, now);
            }
            case "STOP" -> {
                stopSession(session.instanceId());
            }
            case "NEXT" -> {
                if (!advanceQueue(session, +1, now)) {
                    return "次の曲がありません";
                }
            }
            case "PREV" -> {
                if (!advanceQueue(session, -1, now)) {
                    session.seekTo(0L, now);
                    session.setSyncSeq(syncListenService.nextSyncSeq());
                    persistSessionSnapshot(session, now);
                    pushUpsertToAllListeners(session, now);
                }
            }
            case "SEEK" -> {
                if (session.mode() == PlaybackSession.Mode.VANILLA_DISC) {
                    return "バニラレコード再生中はシークできません";
                }
                session.seekTo(positionMs, now);
                session.setSyncSeq(syncListenService.nextSyncSeq());
                if (session.mode() == PlaybackSession.Mode.PLACED) {
                    discCoordinator.updateCustomPosition(session.blockKey(), session.currentPositionMs(now), session.paused());
                }
                persistSessionSnapshot(session, now);
                pushUpsertToAllListeners(session, now);
            }
            default -> {
                return "不明な操作: " + action;
            }
        }
        return "";
    }

    public void stopSession(UUID instanceId) {
        {
            StackTraceElement[] stack = new Throwable().getStackTrace();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(8, stack.length); i++) {
                if (i > 0) sb.append(" <- ");
                sb.append(stack[i].getClassName()).append('.').append(stack[i].getMethodName()).append(':').append(stack[i].getLineNumber());
            }
            System.out.println("[jb-srv-diag] stopSession instanceId=" + instanceId + " stack=" + sb);
        }
        if (instanceId == null) return;
        PlaybackSession session;
        synchronized (sessionsByInstance) {
            session = sessionsByInstance.remove(instanceId);
            if (session == null) return;
            instanceBySessionId.remove(session.sessionId(), instanceId);
        }
        nonModNotifiedBySession.remove(session.sessionId());
        if (session.mode() == PlaybackSession.Mode.PLACED || session.mode() == PlaybackSession.Mode.VANILLA_DISC) {
            long nextEpoch = discCoordinator.onCustomPlayStop(session.blockKey());
            session.setInterruptEpoch(nextEpoch);
        }
        broadcastStop(session);
        hologramService.remove(instanceId);
        persistPlaybackSnapshotQuietly(instanceId, "", "", 0, 0L, false);
        if (findCustomSessionByOwner(session.ownerUuid()) == null) {
            clearSyncListenersForHost(session.ownerUuid(), "ホストの再生が停止したため同期聴取を終了しました");
        }
    }

    public void stopAllInChunk(UUID worldUuid, int chunkX, int chunkZ) {
        System.out.println("[jb-srv-diag] stopAllInChunk head worldUuid=" + worldUuid + " chunkX=" + chunkX + " chunkZ=" + chunkZ);
        List<UUID> toStop = new ArrayList<>();
        for (PlaybackSession s : activeSessions()) {
            if (s.mode() != PlaybackSession.Mode.BACKPACK
                    && worldUuid.equals(s.worldUuid())
                    && (((int) Math.floor(s.x())) >> 4) == chunkX
                    && (((int) Math.floor(s.z())) >> 4) == chunkZ) {
                toStop.add(s.instanceId());
            }
        }
        System.out.println("[jb-srv-diag] stopAllInChunk worldUuid=" + worldUuid + " chunkX=" + chunkX + " chunkZ=" + chunkZ + " toStopCount=" + toStop.size() + " toStop=" + toStop);
        long now = System.currentTimeMillis();
        Set<UUID> stoppedOwners = new HashSet<>();
        for (UUID id : toStop) {
            PlaybackSession s;
            synchronized (sessionsByInstance) {
                s = sessionsByInstance.remove(id);
                if (s != null) {
                    instanceBySessionId.remove(s.sessionId(), id);
                }
            }
            if (s != null) {
                stoppedOwners.add(s.ownerUuid());
                nonModNotifiedBySession.remove(s.sessionId());
                persistSessionSnapshot(s, now);
                broadcastStop(s);
                hologramService.remove(id);
            }
        }
        for (UUID owner : stoppedOwners) {
            if (findCustomSessionByOwner(owner) == null) {
                clearSyncListenersForHost(owner, "ホストの再生が停止したため同期聴取を終了しました");
            }
        }
    }

    public void moveSessionToBackpack(UUID instanceId, Player carrier) {
        PlaybackSession session = sessionsByInstance.get(instanceId);
        if (session == null || carrier == null) return;
        if (session.mode() == PlaybackSession.Mode.PLACED) {
            discCoordinator.onCustomPlayStop(session.blockKey());
        }
        Location loc = carrier.getLocation();
        World w = loc.getWorld();
        UUID worldUuid = w != null ? w.getUID() : session.worldUuid();
        session.transitionModeAndLocation(
                PlaybackSession.Mode.BACKPACK,
                worldUuid,
                worldKeyString(w),
                bukkitWorldNameString(w),
                loc.getX(),
                loc.getY() + 1.0,
                loc.getZ()
        );
        session.setSyncSeq(syncListenService.nextSyncSeq());
        long now = System.currentTimeMillis();
        pushUpsertToAllListeners(session, now);
    }

    public void moveSessionToPlaced(UUID instanceId, BlockKey pos) {
        PlaybackSession session = sessionsByInstance.get(instanceId);
        if (session == null || pos == null) return;
        World w = lookupWorld(pos.worldUuid());
        session.transitionModeAndLocation(
                PlaybackSession.Mode.PLACED,
                pos.worldUuid(),
                worldKeyString(w),
                bukkitWorldNameString(w),
                pos.x() + 0.5,
                pos.y() + 0.5,
                pos.z() + 0.5
        );
        session.setSyncSeq(syncListenService.nextSyncSeq());
        long now = System.currentTimeMillis();
        if (session.track() != null) {
            VanillaDiscCoordinator.EntryState es = discCoordinator.onCustomPlayStart(
                    pos, instanceId, session.ownerUuid(),
                    session.track().trackId(), session.albumId(), session.queueIndex(),
                    session.currentPositionMs(now), session.paused()
            );
            session.setInterruptEpoch(es.interruptEpoch());
        }
        pushUpsertToAllListeners(session, now);
    }

    /**
     * Activates a VANILLA_DISC interrupt session so FuguCompanion routes the client-local disc
     * through 10-band EQ + volume sync (Req 13 & JB-12).
     */
    public void applyVanillaDiscInterrupt(VanillaDiscCoordinator.Action action, long nowMs) {
        if (action.type() != VanillaDiscCoordinator.ActionType.INTERRUPT_WITH_EQ) {
            return;
        }
        UUID instId = action.instanceId();
        if (instId == null) {
            return;
        }
        PlaybackSession existing;
        synchronized (sessionsByInstance) {
            existing = sessionsByInstance.remove(instId);
            if (existing != null) {
                instanceBySessionId.remove(existing.sessionId(), instId);
            }
        }
        if (existing != null) {
            nonModNotifiedBySession.remove(existing.sessionId());
            broadcastStop(existing);
        }
        BlockKey key = action.key();
        World w = lookupWorld(key.worldUuid());
        UUID ownerUuid = action.ownerUuid();
        String ownerName = resolvePlayerName(ownerUuid);
        PlayerJukeboxSettings ownerSettings = libraryStore.getSettings(ownerUuid);
        String sessionId = "disc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        PlaybackSession discSession = new PlaybackSession(
                sessionId,
                instId,
                ownerUuid,
                ownerName,
                PlaybackSession.Mode.VANILLA_DISC,
                key.worldUuid(),
                worldKeyString(w),
                bukkitWorldNameString(w),
                key.x() + 0.5, key.y() + 0.5, key.z() + 0.5,
                config.maxRangeMeters(),
                null,
                "",
                List.of(),
                0,
                action.discSoundId(),
                action.discTitle(),
                action.interruptEpoch(),
                nowMs,
                0L,
                false,
                ownerSettings.eq().activeOwnProfile(),
                ownerSettings.eq().revision()
        );
        synchronized (sessionsByInstance) {
            PlaybackSession prev = sessionsByInstance.put(instId, discSession);
            if (prev != null && !prev.sessionId().equals(discSession.sessionId())) {
                instanceBySessionId.remove(prev.sessionId(), instId);
            }
            instanceBySessionId.put(sessionId, instId);
        }
        clearSyncListenersForHost(ownerUuid, "ホストがバニラレコードへ切り替えたため同期聴取を終了しました");
        syncListenersForSession(discSession, nowMs, true);
    }

    public void applyVanillaDiscResumeOrStop(VanillaDiscCoordinator.Action action, long nowMs) {
        if (action.type() == VanillaDiscCoordinator.ActionType.RESUME_CUSTOM && action.resumeSnapshot() != null) {
            VanillaDiscCoordinator.SavedCustomSnapshot snap = action.resumeSnapshot();
            Optional<JukeboxRegistry.JukeboxInstance> instOpt = registry.findById(snap.instanceId());
            Optional<TrackMeta> trackOpt = libraryStore.getTrack(snap.ownerUuid(), snap.trackId());
            if (instOpt.isPresent() && trackOpt.isPresent()
                    && instOpt.get().state() == JukeboxRegistry.State.PLACED) {
                PlaybackSession prev;
                synchronized (sessionsByInstance) {
                    prev = sessionsByInstance.remove(snap.instanceId());
                    if (prev != null) {
                        instanceBySessionId.remove(prev.sessionId(), snap.instanceId());
                    }
                }
                if (prev != null) {
                    broadcastStop(prev);
                }
                List<TrackMeta> queue = (snap.albumId() != null && !snap.albumId().isEmpty())
                        ? libraryStore.resolveAlbumTracks(snap.ownerUuid(), snap.albumId())
                        : List.of(trackOpt.get());
                if (queue.isEmpty()) queue = List.of(trackOpt.get());
                World w = lookupWorld(action.key().worldUuid());
                PlayerJukeboxSettings ownerSettings = libraryStore.getSettings(snap.ownerUuid());
                String sessionId = "ses_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                PlaybackSession resumed = new PlaybackSession(
                        sessionId,
                        snap.instanceId(),
                        snap.ownerUuid(),
                        resolvePlayerName(snap.ownerUuid()),
                        PlaybackSession.Mode.PLACED,
                        action.key().worldUuid(),
                        worldKeyString(w),
                        bukkitWorldNameString(w),
                        action.key().x() + 0.5, action.key().y() + 0.5, action.key().z() + 0.5,
                        config.maxRangeMeters(),
                        trackOpt.get(),
                        snap.albumId(),
                        queue,
                        snap.albumIndex(),
                        "",
                        "",
                        action.interruptEpoch(),
                        nowMs,
                        snap.positionMs(),
                        snap.paused(),
                        ownerSettings.eq().activeOwnProfile(),
                        ownerSettings.eq().revision()
                );
                resumed.setSyncSeq(syncListenService.nextSyncSeq());
                synchronized (sessionsByInstance) {
                    PlaybackSession replaced = sessionsByInstance.put(snap.instanceId(), resumed);
                    if (replaced != null && !replaced.sessionId().equals(resumed.sessionId())) {
                        instanceBySessionId.remove(replaced.sessionId(), snap.instanceId());
                    }
                    instanceBySessionId.put(sessionId, snap.instanceId());
                }
                syncListenersForSession(resumed, nowMs, true);
                return;
            }
        }
        if (action.type() == VanillaDiscCoordinator.ActionType.STOP_TO_IDLE && action.instanceId() != null) {
            PlaybackSession prev;
            synchronized (sessionsByInstance) {
                prev = sessionsByInstance.remove(action.instanceId());
                if (prev != null) {
                    instanceBySessionId.remove(prev.sessionId(), action.instanceId());
                }
            }
            if (prev != null) {
                nonModNotifiedBySession.remove(prev.sessionId());
                prev.setInterruptEpoch(action.interruptEpoch());
                broadcastStop(prev);
                hologramService.remove(action.instanceId());
                if (findCustomSessionByOwner(prev.ownerUuid()) == null) {
                    clearSyncListenersForHost(prev.ownerUuid(), "ホストの再生が停止したため同期聴取を終了しました");
                }
            }
        }
    }

    public void onOwnerEqChanged(UUID ownerUuid, PlayerEqState newEq) {
        long now = System.currentTimeMillis();
        EqProfile active = newEq.activeOwnProfile();
        for (PlaybackSession s : activeSessions()) {
            if (s.ownerUuid().equals(ownerUuid)) {
                s.updateEmitterEq(active, newEq.revision());
                s.setSyncSeq(syncListenService.nextSyncSeq());
                pushUpsertToAllListeners(s, now);
            }
        }
    }

    public void onTrackCoverUpdated(UUID ownerUuid, TrackMeta updatedTrack) {
        long now = System.currentTimeMillis();
        for (PlaybackSession s : activeSessions()) {
            if (s.ownerUuid().equals(ownerUuid) && s.track() != null
                    && s.track().trackId().equals(updatedTrack.trackId())) {
                s.setTrack(updatedTrack);
                pushUpsertToAllListeners(s, now);
            }
        }
    }

    /**
     * Authorizes whether actorUuid may grab a track from the specified (or nearest) session.
     * Enforces same-world & audible-range (<= maxRange) EVEN when sessionId or ownerUuid is explicit (JB-30).
     */
    public boolean canPlayerGrab(UUID actorUuid, String sessionId, UUID targetOwnerUuid) {
        if (actorUuid == null) {
            return false;
        }
        Player grabber = lookupOnlinePlayer(actorUuid);
        return canPlayerGrab(grabber, sessionId, targetOwnerUuid);
    }

    public boolean canPlayerGrab(Player grabber, String sessionId, UUID targetOwnerUuid) {
        return resolveAuthorizedGrabTarget(grabber, sessionId, targetOwnerUuid).isPresent();
    }

    private Optional<PlaybackSession> resolveAuthorizedGrabTarget(Player grabber, String sessionId, UUID targetOwnerUuid) {
        if (grabber == null || !grabber.isOnline()) {
            return Optional.empty();
        }
        PlaybackSession target = resolveRawGrabCandidate(grabber, sessionId, targetOwnerUuid);
        if (target == null || target.track() == null || target.mode() == PlaybackSession.Mode.VANILLA_DISC) {
            return Optional.empty();
        }
        if (!isPlayerInRange(grabber, target)) {
            return Optional.empty();
        }
        return Optional.of(target);
    }

    private PlaybackSession resolveRawGrabCandidate(Player grabber, String sessionId, UUID targetOwnerUuid) {
        if (sessionId != null && !sessionId.isBlank()) {
            return findBySessionId(sessionId).orElse(null);
        }
        if (targetOwnerUuid != null) {
            return findByOwner(targetOwnerUuid).orElse(null);
        }
        return findNearestSessionForPlayer(grabber).orElse(null);
    }

    /**
     * Copies another player's currently playing track into grabber's library in 0 seconds (Req 17 / JB-30).
     * Enforces same-world & audible-range (<= maxRange) EVEN when sessionId or ownerUuid is explicitly provided.
     */
    public String grabFromSession(Player grabber, String sessionId, UUID targetOwnerUuid, boolean autoPlay) {
        Objects.requireNonNull(grabber, "grabber");
        PlaybackSession target = resolveRawGrabCandidate(grabber, sessionId, targetOwnerUuid);
        if (target == null || target.track() == null || target.mode() == PlaybackSession.Mode.VANILLA_DISC) {
            return "取得できる再生中の曲が見つかりません";
        }
        if (!isPlayerInRange(grabber, target)) {
            return "聴取範囲外の曲は取得できません";
        }
        try {
            TrackMeta grabbed = libraryStore.grabTrack(target.track(), grabber.getUniqueId());
            JukeboxPacketSender sender = packetSender;
            if (sender != null) {
                sender.sendLibraryPage(grabber, 0);
                sender.sendToast(grabber, "success", "曲を取得しました: " + grabbed.title());
            }
            if (autoPlay) {
                playTrack(grabber, null, grabbed.trackId());
            }
            return "";
        } catch (Exception e) {
            return "曲の取得に失敗しました: " + e.getMessage();
        }
    }

    public void onPlayerJoin(Player player) {
        if (player == null) {
            return;
        }
        hologramService.syncVisibilityForPlayer(player, hasCompletedHelloForPlayback(player.getUniqueId()));
    }

    public void onPlayerQuit(UUID playerUuid) {
        if (playerUuid != null) {
            companionHelloPlayers.remove(playerUuid);
            hologramService.onPlayerQuit(playerUuid);
            syncListenService.stopSync(playerUuid);
            lastSpatialModeByListener.remove(playerUuid);
            clearSyncListenersForHost(playerUuid, "ホストがログアウトしたため同期聴取を終了しました");
        }
        for (PlaybackSession s : activeSessions()) {
            s.listenersMap().remove(playerUuid);
        }
        rosterService.remove(playerUuid);
    }

    public void onPlayerHello(Player player) {
        if (player == null) {
            return;
        }
        companionHelloPlayers.add(player.getUniqueId());
        hologramService.syncVisibilityForPlayer(player, true);
        long now = System.currentTimeMillis();
        for (PlaybackSession s : activeSessions()) {
            if (isSyncBoundToSession(player.getUniqueId(), s) || isPlayerInRange(player, s)) {
                s.listenersMap().put(player.getUniqueId(), now);
                sendSessionUpsert(player, s, now);
            }
        }
        sendNearbyPlaying(player);
        sendSyncTargets(player);
        sendCurrentSyncState(player);
        sendTabRoster(player);
    }

    /**
     * Forces a full sync-listen re-hydration (SESSION_UPSERT + SYNC_STATE + SYNC_CLOCK) after a
     * listener changes worlds/dimensions, because the Fabric client clears active sessions on
     * AFTER_CLIENT_LEVEL_CHANGE.
     */
    public void onPlayerChangedWorld(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID pid = player.getUniqueId();
        hologramService.syncVisibilityForPlayer(player, hasCompletedHelloForPlayback(pid));
        if (!hasCompletedHelloForPlayback(pid)) {
            return;
        }
        UUID hostUuid = syncListenService.getHost(pid).orElse(null);
        if (hostUuid == null) {
            return;
        }
        PlaybackSession session = findCustomSessionByOwner(hostUuid);
        if (session == null) {
            return;
        }
        long now = System.currentTimeMillis();
        session.listenersMap().put(pid, now);
        sendSessionUpsert(player, session, now);
        String spatialMode = computeSpatialMode(player, session);
        lastSpatialModeByListener.put(pid, spatialModeCacheKey(session, spatialMode));
        sendSyncState(player, true, session.ownerUuid().toString(), session.ownerName(), session.sessionId(), spatialMode);
        sendSyncClock(player, session, now);
    }

    public void shutdown() {
        long now = System.currentTimeMillis();
        for (PlaybackSession s : activeSessions()) {
            persistSessionSnapshot(s, now);
            broadcastStop(s);
        }
        syncListenService.clear();
        lastSpatialModeByListener.clear();
        synchronized (sessionsByInstance) {
            sessionsByInstance.clear();
            instanceBySessionId.clear();
        }
        nonModNotifiedBySession.clear();
        companionHelloPlayers.clear();
        rosterService.clear();
        hologramService.removeAll();
    }

    /**
     * Main-thread 10Hz heartbeat (every 2 server ticks).
     */
    public void tickHeadbang20Hz() {
        headbangService.tickMainThread(activeSessions(), System.currentTimeMillis());
    }

    public void tick10Hz() {
        long now = System.currentTimeMillis();
        tickCount++;

        // 1. Check vanilla disc expected end timers
        for (VanillaDiscCoordinator.Action action : discCoordinator.tick(now)) {
            applyVanillaDiscResumeOrStop(action, now);
        }

        // 2. Update backpack positions, check track endings, update listeners, tokens, VizBundle, holograms
        Collection<PlaybackSession> snapshot = activeSessions();
        for (PlaybackSession s : snapshot) {
            if (!sessionsByInstance.containsKey(s.instanceId())) {
                continue;
            }
            boolean forcePositionSync = false;
            if (s.mode() == PlaybackSession.Mode.BACKPACK) {
                Player carrier = lookupOnlinePlayer(s.ownerUuid());
                if (carrier == null || !carrier.isOnline()) {
                    stopSession(s.instanceId());
                    continue;
                }
                Location loc = carrier.getLocation();
                World w = loc.getWorld();
                s.updateLocation(
                        w != null ? w.getUID() : s.worldUuid(),
                        worldKeyString(w),
                        bukkitWorldNameString(w),
                        loc.getX(),
                        loc.getY() + 1.0,
                        loc.getZ()
                );
                if ((tickCount & 1L) == 0L && s.movedSignificantlySinceBroadcast(0.25)) {
                    s.markLocationBroadcasted();
                    forcePositionSync = true;
                }
            }
            if (s.mode() != PlaybackSession.Mode.VANILLA_DISC && !s.paused() && s.track() != null) {
                long dur = s.track().durationMs();
                if (dur > 0L && s.currentPositionMs(now) >= dur + 400L) {
                    if (!advanceQueue(s, +1, now)) {
                        stopSession(s.instanceId());
                        continue;
                    }
                }
            }
            syncListenersForSession(s, now, forcePositionSync);
            refreshSyncSpatialStatesForSession(s);
            if (!s.paused() && s.mode() != PlaybackSession.Mode.VANILLA_DISC) {
                pushVizBundle(s, now);
            }
            if (tickCount % NEARBY_BROADCAST_EVERY_TICKS == 0L && s.mode() != PlaybackSession.Mode.VANILLA_DISC) {
                sendSyncClockToListeners(s, now);
            }
            hologramService.updateForSession(s);
        }
        hologramService.syncVisibilityForPlayers(onlinePlayersSupplier.get(), this::hasCompletedHelloForPlayback);

        // 3. Mob headbang runs at 20Hz via tickHeadbang20Hz() so vanilla LookControl never snaps pitch back to 0

        // 4. Rebuild ListeningRoster & broadcast TAB_ROSTER / NEARBY_PLAYING / SYNC_TARGETS
        rebuildRoster(now);
        if (tickCount % TAB_BROADCAST_EVERY_TICKS == 0L) {
            broadcastTabRoster();
        }
        if (tickCount % NEARBY_BROADCAST_EVERY_TICKS == 0L) {
            for (Player p : onlinePlayersSupplier.get()) {
                sendNearbyPlaying(p);
                sendSyncTargets(p);
            }
        }
    }

    private boolean advanceQueue(PlaybackSession session, int delta, long nowMs) {
        List<TrackMeta> queue = session.queue();
        if (queue.isEmpty()) {
            return false;
        }
        int nextIdx = session.queueIndex() + delta;
        if (nextIdx < 0 || nextIdx >= queue.size()) {
            return false;
        }
        TrackMeta nextTrack = queue.get(nextIdx);
        session.switchTrack(nextTrack, nextIdx, nowMs);
        session.setSyncSeq(syncListenService.nextSyncSeq());
        if (session.mode() == PlaybackSession.Mode.PLACED) {
            VanillaDiscCoordinator.EntryState es = discCoordinator.onCustomPlayStart(
                    session.blockKey(), session.instanceId(), session.ownerUuid(),
                    nextTrack.trackId(), session.albumId(), nextIdx, 0L, false
            );
            session.setInterruptEpoch(es.interruptEpoch());
        }
        persistSessionSnapshot(session, nowMs);
        pushUpsertToAllListeners(session, nowMs);
        return true;
    }

    public SyncListenService.StartResult startSyncListen(Player listener, UUID requestedHostUuid) {
        if (listener == null) {
            return SyncListenService.StartResult.reject(requestedHostUuid, "プレイヤーが見つかりません");
        }
        UUID listenerUuid = listener.getUniqueId();
        if (!hasCompletedHelloForPlayback(listenerUuid)) {
            return SyncListenService.StartResult.reject(requestedHostUuid, "同期聴取には FuguCompanion MOD が必要です");
        }
        UUID prevHostUuid = syncListenService.getHost(listenerUuid).orElse(null);
        SyncListenService.StartResult res = syncListenService.startSync(
                listenerUuid,
                requestedHostUuid,
                this::isPlayerOnline,
                this::isSyncAllowedForPlayer,
                this::findCustomSessionByOwner,
                this::findNearestCustomSessionForUuid
        );
        if (!res.accepted()) {
            return res;
        }
        long now = System.currentTimeMillis();
        // Mutual exclusion: stop ALL sessions owned by the listener (e.g. multiple placed jukeboxes)
        List<UUID> ownInstanceIds = new ArrayList<>();
        for (PlaybackSession s : activeSessions()) {
            if (listenerUuid.equals(s.ownerUuid())) {
                ownInstanceIds.add(s.instanceId());
            }
        }
        System.out.println("[jb-srv-diag] startSyncListen listener=" + listener.getName() + " listenerUuid=" + listenerUuid + " ownInstanceIds=" + ownInstanceIds);
        for (UUID ownInstanceId : ownInstanceIds) {
            stopSession(ownInstanceId);
        }
        // Immediate cleanup when switching directly from previous host A to new host B
        if (prevHostUuid != null && !prevHostUuid.equals(res.effectiveHostUuid())) {
            for (PlaybackSession s : activeSessions()) {
                if (prevHostUuid.equals(s.ownerUuid()) && s.listenersMap().remove(listenerUuid) != null) {
                    if (isPlayerInRange(listener, s)) {
                        sendSessionUpsert(listener, s, now);
                    } else {
                        sendSessionStop(listener, s);
                    }
                }
            }
        }
        PlaybackSession session = res.session();
        session.setSyncSeq(Math.max(session.syncSeq(), res.syncSeq()));
        session.listenersMap().put(listenerUuid, now);
        sendSessionUpsert(listener, session, now);
        String spatialMode = computeSpatialMode(listener, session);
        lastSpatialModeByListener.put(listenerUuid, spatialModeCacheKey(session, spatialMode));
        sendSyncState(listener, true, session.ownerUuid().toString(), session.ownerName(), session.sessionId(), spatialMode);
        sendSyncClock(listener, session, now);
        sendToast(listener, "success", "同期聴取を開始しました: " + session.ownerName());
        rebuildRoster(now);
        return res;
    }

    public boolean stopSyncListen(Player listener, String toastMessage) {
        if (listener == null) {
            return false;
        }
        return stopSyncListen(listener.getUniqueId(), toastMessage);
    }

    public boolean stopSyncListen(UUID listenerUuid, String toastMessage) {
        if (listenerUuid == null) {
            return false;
        }
        SyncListenService.StopResult stopped = syncListenService.stopSync(listenerUuid);
        lastSpatialModeByListener.remove(listenerUuid);
        if (!stopped.removed()) {
            return false;
        }
        Player p = lookupOnlinePlayer(listenerUuid);
        if (stopped.previousHostUuid() != null) {
            for (PlaybackSession s : activeSessions()) {
                if (stopped.previousHostUuid().equals(s.ownerUuid()) && s.listenersMap().remove(listenerUuid) != null) {
                    if (p != null && p.isOnline()) {
                        sendSessionStop(p, s);
                    }
                }
            }
        }
        if (p != null && p.isOnline()) {
            sendSyncState(p, false, "", "", "", JukeboxProtocol.SPATIAL_MODE_NONE);
            if (toastMessage != null && !toastMessage.isEmpty()) {
                sendToast(p, "info", toastMessage);
            }
        }
        rebuildRoster(System.currentTimeMillis());
        return true;
    }

    public void onAllowSyncListenChanged(UUID hostUuid, boolean allow) {
        if (hostUuid == null || allow) {
            return;
        }
        clearSyncListenersForHost(hostUuid, "ホストが同期聴取をオフにしたため終了しました");
    }

    private void clearSyncListenersForHost(UUID hostUuid, String toastMessage) {
        List<UUID> removed = syncListenService.clearListenersForHost(hostUuid);
        if (removed.isEmpty()) {
            return;
        }
        for (UUID listenerId : removed) {
            lastSpatialModeByListener.remove(listenerId);
            Player p = lookupOnlinePlayer(listenerId);
            for (PlaybackSession s : activeSessions()) {
                if (hostUuid.equals(s.ownerUuid()) && s.listenersMap().remove(listenerId) != null) {
                    if (p != null && p.isOnline()) {
                        sendSessionStop(p, s);
                    }
                }
            }
            if (p != null && p.isOnline()) {
                sendSyncState(p, false, "", "", "", JukeboxProtocol.SPATIAL_MODE_NONE);
                if (toastMessage != null && !toastMessage.isEmpty()) {
                    sendToast(p, "info", toastMessage);
                }
            }
        }
        rebuildRoster(System.currentTimeMillis());
    }

    private boolean isPlayerOnline(UUID playerUuid) {
        Player p = lookupOnlinePlayer(playerUuid);
        return p != null && p.isOnline();
    }

    private boolean isSyncAllowedForPlayer(UUID playerUuid) {
        if (playerUuid == null) {
            return false;
        }
        return libraryStore.getSettings(playerUuid).allowSyncListen();
    }

    private PlaybackSession findCustomSessionByOwner(UUID ownerUuid) {
        if (ownerUuid == null) {
            return null;
        }
        for (PlaybackSession s : activeSessions()) {
            if (s.ownerUuid().equals(ownerUuid) && s.mode() != PlaybackSession.Mode.VANILLA_DISC && s.track() != null) {
                return s;
            }
        }
        return null;
    }

    private PlaybackSession findNearestCustomSessionForUuid(UUID playerUuid) {
        Player p = lookupOnlinePlayer(playerUuid);
        if (p == null || !p.isOnline()) {
            return null;
        }
        PlaybackSession s = findNearestSessionForPlayer(p).orElse(null);
        if (s == null || s.mode() == PlaybackSession.Mode.VANILLA_DISC || s.track() == null) {
            return null;
        }
        return s;
    }

    private boolean isSyncBoundToSession(UUID listenerUuid, PlaybackSession session) {
        if (listenerUuid == null || session == null || session.mode() == PlaybackSession.Mode.VANILLA_DISC) {
            return false;
        }
        return syncListenService.getHost(listenerUuid)
                .map(h -> h.equals(session.ownerUuid()))
                .orElse(false);
    }

    private void refreshSyncSpatialStatesForSession(PlaybackSession session) {
        if (session == null || session.mode() == PlaybackSession.Mode.VANILLA_DISC) {
            return;
        }
        for (UUID pid : session.listenersMap().keySet()) {
            if (!isSyncBoundToSession(pid, session)) {
                continue;
            }
            Player p = lookupOnlinePlayer(pid);
            if (p == null || !p.isOnline() || !hasCompletedHelloForPlayback(pid)) {
                continue;
            }
            String nextMode = computeSpatialMode(p, session);
            String nextKey = spatialModeCacheKey(session, nextMode);
            String prevKey = lastSpatialModeByListener.get(pid);
            if (!nextKey.equals(prevKey)) {
                lastSpatialModeByListener.put(pid, nextKey);
                sendSyncState(p, true, session.ownerUuid().toString(), session.ownerName(), session.sessionId(), nextMode);
            }
        }
    }

    public void sendCurrentSyncState(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID pid = player.getUniqueId();
        UUID hostUuid = syncListenService.getHost(pid).orElse(null);
        PlaybackSession hostSession = hostUuid == null ? null : findCustomSessionByOwner(hostUuid);
        if (hostSession == null) {
            lastSpatialModeByListener.remove(pid);
            sendSyncState(player, false, "", "", "", JukeboxProtocol.SPATIAL_MODE_NONE);
            return;
        }
        String mode = computeSpatialMode(player, hostSession);
        lastSpatialModeByListener.put(pid, spatialModeCacheKey(hostSession, mode));
        sendSyncState(player, true, hostSession.ownerUuid().toString(), hostSession.ownerName(), hostSession.sessionId(), mode);
    }

    private static String spatialModeCacheKey(PlaybackSession session, String mode) {
        return (session != null ? session.sessionId() : "") + ":" + (mode != null ? mode : "");
    }

    public static String computeSpatialMode(Player listener, PlaybackSession session) {
        if (listener == null || session == null || listener.getLocation() == null || listener.getWorld() == null) {
            return JukeboxProtocol.SPATIAL_MODE_2D;
        }
        Location loc = listener.getLocation();
        if (!Objects.equals(loc.getWorld().getUID(), session.worldUuid())) {
            return JukeboxProtocol.SPATIAL_MODE_2D;
        }
        double distSq = distanceSq(loc, session);
        return distSq <= session.maxRange() * session.maxRange()
                ? JukeboxProtocol.SPATIAL_MODE_3D
                : JukeboxProtocol.SPATIAL_MODE_2D;
    }

    private void sendToast(Player recipient, String level, String message) {
        JukeboxPacketSender sender = packetSender;
        if (sender != null && recipient != null && recipient.isOnline() && hasCompletedHelloForPlayback(recipient.getUniqueId())) {
            sender.sendToast(recipient, level, message);
        }
    }

    private void sendSyncState(Player recipient, boolean active, String hostUuid, String hostName, String sessionId, String spatialMode) {
        JukeboxPacketSender sender = packetSender;
        if (sender == null || !hasCompletedHelloForPlayback(recipient.getUniqueId())) {
            return;
        }
        JukeboxProtocol.SyncState state = new JukeboxProtocol.SyncState(active, hostUuid, hostName, sessionId, spatialMode);
        sender.sendEnvelope(recipient, JukeboxProtocol.OP_SYNC_STATE, JukeboxProtocol.syncStateToMap(state));
    }

    private void sendSyncClock(Player recipient, PlaybackSession session, long nowMs) {
        JukeboxPacketSender sender = packetSender;
        if (sender == null || !hasCompletedHelloForPlayback(recipient.getUniqueId())) {
            return;
        }
        JukeboxProtocol.SyncClock clock = new JukeboxProtocol.SyncClock(
                session.sessionId(),
                nowMs,
                session.currentPositionMs(nowMs),
                session.paused(),
                session.syncSeq()
        );
        sender.sendEnvelope(recipient, JukeboxProtocol.OP_SYNC_CLOCK, JukeboxProtocol.syncClockToMap(clock));
    }

    private void sendSyncClockToListeners(PlaybackSession session, long nowMs) {
        JukeboxPacketSender sender = packetSender;
        if (sender == null || session.listenersMap().isEmpty()) {
            return;
        }
        for (UUID pid : new ArrayList<>(session.listenersMap().keySet())) {
            if (!hasCompletedHelloForPlayback(pid)) {
                continue;
            }
            Player p = lookupOnlinePlayer(pid);
            if (p != null && p.isOnline()) {
                sendSyncClock(p, session, nowMs);
            }
        }
    }

    public void sendSyncTargets(Player recipient) {
        JukeboxPacketSender sender = packetSender;
        if (recipient == null || sender == null || !hasCompletedHelloForPlayback(recipient.getUniqueId())) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        sender.sendEnvelope(recipient, JukeboxProtocol.OP_SYNC_TARGETS, buildSyncTargetsPayload(recipient, nowMs));
    }

    public Map<String, Object> buildSyncTargetsPayload(Player recipient, long nowMs) {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (JukeboxProtocol.SyncTarget target : querySyncTargets(recipient, nowMs)) {
            entries.add(JukeboxProtocol.syncTargetToMap(target));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("entries", entries);
        return payload;
    }

    public List<JukeboxProtocol.SyncTarget> querySyncTargets(Player recipient, long nowMs) {
        List<JukeboxProtocol.SyncTarget> targets = new ArrayList<>();
        if (recipient == null) {
            return targets;
        }
        Location recLoc = recipient.getLocation();
        UUID recWorld = (recLoc != null && recLoc.getWorld() != null) ? recLoc.getWorld().getUID() : null;
        List<Player> candidates = new ArrayList<>(onlinePlayersSupplier.get());
        candidates.sort(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER));
        for (Player candidate : candidates) {
            if (targets.size() >= MAX_NEARBY_ENTRIES) {
                break;
            }
            UUID cid = candidate.getUniqueId();
            if (cid.equals(recipient.getUniqueId())) {
                continue;
            }
            if (!isSyncAllowedForPlayer(cid)) {
                continue;
            }
            PlaybackSession targetSession = resolveSyncTargetSession(candidate);
            if (targetSession == null || targetSession.paused() || targetSession.track() == null
                    || targetSession.mode() == PlaybackSession.Mode.VANILLA_DISC) {
                continue;
            }
            if (!isSyncAllowedForPlayer(targetSession.ownerUuid())) {
                continue;
            }
            boolean sameWorld = recWorld != null && recWorld.equals(targetSession.worldUuid());
            double dist = sameWorld ? Math.round(Math.sqrt(distanceSq(recLoc, targetSession)) * 10.0) / 10.0 : -1.0;
            boolean inRange3d = sameWorld && Math.sqrt(distanceSq(recLoc, targetSession)) <= targetSession.maxRange();
            int syncedCount = syncListenService.getListenersForHost(targetSession.ownerUuid()).size();
            targets.add(new JukeboxProtocol.SyncTarget(
                    cid.toString(),
                    candidate.getName(),
                    targetSession.sessionId(),
                    targetSession.ownerUuid().toString(),
                    targetSession.ownerName(),
                    targetSession.track().trackId(),
                    targetSession.track().title(),
                    targetSession.track().artist(),
                    targetSession.track().coverHash(),
                    targetSession.track().durationMs(),
                    targetSession.currentPositionMs(nowMs),
                    dist,
                    sameWorld,
                    inRange3d,
                    syncedCount
            ));
        }
        return List.copyOf(targets);
    }

    private PlaybackSession resolveSyncTargetSession(Player candidate) {
        UUID cid = candidate.getUniqueId();
        PlaybackSession own = findCustomSessionByOwner(cid);
        if (own != null && !own.paused()) {
            return own;
        }
        UUID host = syncListenService.getHost(cid).orElse(null);
        if (host != null) {
            PlaybackSession hosted = findCustomSessionByOwner(host);
            if (hosted != null && !hosted.paused()) {
                return hosted;
            }
        }
        PlaybackSession nearby = findNearestCustomSessionForUuid(cid);
        if (nearby != null && !nearby.paused()) {
            return nearby;
        }
        return null;
    }

    private Player lookupOnlinePlayer(UUID playerUuid) {
        if (playerUuid == null) {
            return null;
        }
        if (Bukkit.getServer() != null) {
            Player p = Bukkit.getPlayer(playerUuid);
            if (p != null) {
                return p;
            }
        }
        for (Player p : onlinePlayersSupplier.get()) {
            if (playerUuid.equals(p.getUniqueId())) {
                return p;
            }
        }
        return null;
    }

    private void syncListenersForSession(PlaybackSession session, long nowMs, boolean forceUpsertAll) {
        Collection<? extends Player> onlinePlayers = onlinePlayersSupplier.get();
        if (onlinePlayers.isEmpty() && session.listenersMap().isEmpty()) {
            return;
        }
        long refreshIntervalMs = config.tokenRefreshSeconds() * 1000L;
        Set<UUID> inRangeNow = new HashSet<>();
        for (Player player : onlinePlayers) {
            UUID pid = player.getUniqueId();
            boolean syncBound = isSyncBoundToSession(pid, session);
            boolean inRange = isPlayerInRange(player, session);
            if (!syncBound && !inRange) {
                continue;
            }
            if (!hasCompletedHelloForPlayback(pid)) {
                if (inRange && !syncBound) {
                    maybeNotifyNonModNearby(player, session);
                }
                continue;
            }
            inRangeNow.add(pid);
            Long lastMint = session.listenersMap().get(pid);
            if (lastMint == null || forceUpsertAll) {
                session.listenersMap().put(pid, nowMs);
                sendSessionUpsert(player, session, nowMs);
            } else if ((nowMs - lastMint) >= refreshIntervalMs) {
                session.listenersMap().put(pid, nowMs);
                sendTokenRefresh(player, session);
            }
        }
        List<UUID> departed = new ArrayList<>();
        for (UUID prev : session.listenersMap().keySet()) {
            if (!inRangeNow.contains(prev)) {
                departed.add(prev);
            }
        }
        for (UUID left : departed) {
            session.listenersMap().remove(left);
            Player p = lookupOnlinePlayer(left);
            if (p != null && p.isOnline()) {
                sendSessionStop(p, session);
            }
        }
    }

    private void maybeNotifyNonModNearby(Player player, PlaybackSession session) {
        if (player == null || session == null || session.paused()) {
            return;
        }
        if (session.mode() == PlaybackSession.Mode.VANILLA_DISC) {
            return;
        }
        Set<UUID> notified = nonModNotifiedBySession.computeIfAbsent(session.sessionId(), k -> new HashSet<>());
        if (notified.add(player.getUniqueId())) {
            player.sendMessage(Component.text(NON_MOD_NEARBY_NOTICE, NamedTextColor.GRAY));
        }
    }

    private void pushUpsertToAllListeners(PlaybackSession session, long nowMs) {
        for (UUID pid : new ArrayList<>(session.listenersMap().keySet())) {
            Player p = lookupOnlinePlayer(pid);
            if (p != null && p.isOnline()) {
                session.listenersMap().put(pid, nowMs);
                sendSessionUpsert(p, session, nowMs);
                if (isSyncBoundToSession(pid, session)) {
                    String mode = computeSpatialMode(p, session);
                    String nextKey = spatialModeCacheKey(session, mode);
                    if (!nextKey.equals(lastSpatialModeByListener.get(pid))) {
                        lastSpatialModeByListener.put(pid, nextKey);
                        sendSyncState(p, true, session.ownerUuid().toString(), session.ownerName(), session.sessionId(), mode);
                    }
                    sendSyncClock(p, session, nowMs);
                }
            }
        }
    }

    private void broadcastStop(PlaybackSession session) {
        System.out.println("[jb-srv-diag] broadcastStop sessionId=" + (session == null ? null : session.sessionId()) + " instanceId=" + (session == null ? null : session.instanceId()) + " ownerUuid=" + (session == null ? null : session.ownerUuid()) + " ownerName=" + (session == null ? null : session.ownerName()) + " listeners=" + (session == null ? null : session.listenersMap().keySet()));
        nonModNotifiedBySession.remove(session.sessionId());
        for (UUID pid : new ArrayList<>(session.listenersMap().keySet())) {
            Player p = lookupOnlinePlayer(pid);
            if (p != null && p.isOnline()) {
                sendSessionStop(p, session);
            }
        }
        session.listenersMap().clear();
    }

    void putSessionForTesting(PlaybackSession session) {
        synchronized (sessionsByInstance) {
            PlaybackSession prev = sessionsByInstance.put(session.instanceId(), session);
            if (prev != null && !prev.sessionId().equals(session.sessionId())) {
                instanceBySessionId.remove(prev.sessionId(), session.instanceId());
            }
            instanceBySessionId.put(session.sessionId(), session.instanceId());
        }
    }

    public static String worldKeyString(World world) {
        if (world == null) {
            return "minecraft:overworld";
        }
        NamespacedKey key = world.getKey();
        return key != null ? key.asString() : world.getName();
    }

    public static String bukkitWorldNameString(World world) {
        if (world == null) {
            return "";
        }
        String name = world.getName();
        return name != null ? name : "";
    }

    void sendSessionUpsert(Player recipient, PlaybackSession s, long nowMs) {
        JukeboxPacketSender sender = packetSender;
        if (sender == null || !hasCompletedHelloForPlayback(recipient.getUniqueId())) {
            return;
        }
        String audioHash = s.audioHash();
        String coverHash = s.coverHash();
        long expSec = (nowMs / 1000L) + config.tokenTtlSeconds();
        String audioUrl = audioHash.isEmpty() ? "" : "/v1/jukebox/audio/" + audioHash;
        String coverUrl = coverHash.isEmpty() ? "" : "/v1/jukebox/cover/" + coverHash;
        String audioToken = audioHash.isEmpty() ? "" : JukeboxToken.mint(
                config.sharedSecret(), recipient.getUniqueId().toString(), config.deploymentId(),
                audioHash, JukeboxToken.KIND_AUDIO, expSec
        );
        String coverToken = coverHash.isEmpty() ? "" : JukeboxToken.mint(
                config.sharedSecret(), recipient.getUniqueId().toString(), config.deploymentId(),
                coverHash, JukeboxToken.KIND_COVER, expSec
        );
        boolean syncListen = isSyncBoundToSession(recipient.getUniqueId(), s);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sessionId", s.sessionId());
        fields.put("instanceId", s.instanceId().toString());
        fields.put("ownerUuid", s.ownerUuid().toString());
        fields.put("ownerName", s.ownerName());
        fields.put("mode", s.mode().name());
        fields.put("world", s.worldName());
        fields.put("x", s.x());
        fields.put("y", s.y());
        fields.put("z", s.z());
        fields.put("maxRange", s.maxRange());
        fields.put("track", s.track() != null ? JukeboxProtocol.trackMetaToMap(s.track()) : null);
        fields.put("discSoundId", s.discSoundId());
        fields.put("interruptEpoch", s.interruptEpoch());
        fields.put("audioUrl", audioUrl);
        fields.put("coverUrl", coverUrl);
        fields.put("audioToken", audioToken);
        fields.put("coverToken", coverToken);
        fields.put("startedAtServerMs", s.startedAtServerMs());
        fields.put("serverNowMs", nowMs);
        fields.put("positionMs", s.currentPositionMs(nowMs));
        fields.put("paused", s.paused());
        fields.put("emitterEq", JukeboxProtocol.eqProfileToMap(s.emitterEq()));
        fields.put("emitterEqRevision", s.emitterEqRevision());
        fields.put("syncListen", syncListen);
        fields.put("syncHostUuid", syncListen ? s.ownerUuid().toString() : "");
        fields.put("syncHostName", syncListen ? s.ownerName() : "");
        fields.put("syncSeq", syncListen ? s.syncSeq() : 0L);
        sender.sendEnvelope(recipient, "SESSION_UPSERT", fields);
    }

    private void sendTokenRefresh(Player recipient, PlaybackSession s) {
        JukeboxPacketSender sender = packetSender;
        if (sender == null || !hasCompletedHelloForPlayback(recipient.getUniqueId())) {
            return;
        }
        String audioHash = s.audioHash();
        String coverHash = s.coverHash();
        if (audioHash.isEmpty() && coverHash.isEmpty()) {
            return;
        }
        long expSec = (System.currentTimeMillis() / 1000L) + config.tokenTtlSeconds();
        String audioToken = audioHash.isEmpty() ? "" : JukeboxToken.mint(
                config.sharedSecret(), recipient.getUniqueId().toString(), config.deploymentId(),
                audioHash, JukeboxToken.KIND_AUDIO, expSec
        );
        String coverToken = coverHash.isEmpty() ? "" : JukeboxToken.mint(
                config.sharedSecret(), recipient.getUniqueId().toString(), config.deploymentId(),
                coverHash, JukeboxToken.KIND_COVER, expSec
        );
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sessionId", s.sessionId());
        fields.put("audioToken", audioToken);
        fields.put("coverToken", coverToken);
        sender.sendEnvelope(recipient, "SESSION_TOKEN_REFRESH", fields);
    }

    private void sendSessionStop(Player recipient, PlaybackSession s) {
        System.out.println("[jb-srv-diag] sendSessionStop recipient=" + (recipient == null ? null : recipient.getName()) + " sessionId=" + (s == null ? null : s.sessionId()) + " instanceId=" + (s == null ? null : s.instanceId()));
        JukeboxPacketSender sender = packetSender;
        if (sender == null || !hasCompletedHelloForPlayback(recipient.getUniqueId())) {
            return;
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sessionId", s.sessionId());
        fields.put("instanceId", s.instanceId().toString());
        fields.put("interruptEpoch", s.interruptEpoch());
        sender.sendEnvelope(recipient, "SESSION_STOP", fields);
    }

    private void pushVizBundle(PlaybackSession s, long nowMs) {
        JukeboxPacketSender sender = packetSender;
        if (sender == null || s.listenersMap().isEmpty()) {
            return;
        }
        String audioHash = s.audioHash();
        if (audioHash.isEmpty()) {
            return;
        }
        Optional<VizFile> vizOpt = libraryStore.loadVizFile(audioHash);
        if (vizOpt.isEmpty() || vizOpt.get().frameCount() == 0) {
            return;
        }
        VizFile viz = vizOpt.get();
        long posMs = s.currentPositionMs(nowMs);
        int startIdx = (int) Math.max(0L, posMs / viz.frameStepMs());
        if (startIdx >= viz.frameCount()) {
            return;
        }
        int count = Math.min(VIZ_LOOKAHEAD_FRAMES, viz.frameCount() - startIdx);
        byte[][] frames = new byte[count][];
        for (int i = 0; i < count; i++) {
            frames[i] = viz.frameBytes(startIdx + i);
        }
        int beatEnergy = viz.isBeatNear((int) Math.min(Integer.MAX_VALUE, posMs), 60)
                ? 255
                : Math.min(255, ((frames[0][0] & 0xFF) + (frames[0][1] & 0xFF)) / 2);
        JukeboxProtocol.VizBundle bundle = new JukeboxProtocol.VizBundle(
                JukeboxProtocol.hashSessionId(s.sessionId()),
                (long) startIdx * viz.frameStepMs(),
                viz.frameStepMs(),
                beatEnergy,
                frames
        );
        byte[] encoded = JukeboxProtocol.encodeVizBundle(bundle);
        for (UUID pid : s.listenersMap().keySet()) {
            if (!hasCompletedHelloForPlayback(pid)) continue;
            Player p = lookupOnlinePlayer(pid);
            if (p != null && p.isOnline()) {
                sender.sendRawFrame(p, encoded);
            }
        }
    }

    void rebuildRoster(long nowMs) {
        Map<UUID, ListeningEntry> next = new HashMap<>();
        for (Player player : onlinePlayersSupplier.get()) {
            if (!hasCompletedHelloForPlayback(player.getUniqueId())) {
                continue;
            }
            PlaybackSession active = null;
            boolean synced = false;
            UUID syncHost = syncListenService.getHost(player.getUniqueId()).orElse(null);
            if (syncHost != null) {
                active = findCustomSessionByOwner(syncHost);
                synced = active != null;
            }
            if (active == null) {
                active = findNearestSessionForPlayer(player).orElse(null);
            }
            if (active == null || active.paused()) {
                continue;
            }
            byte[] mini8 = new byte[ListeningEntry.MINI_BAND_COUNT];
            String hash = active.audioHash();
            if (!hash.isEmpty()) {
                Optional<VizFile> vizOpt = libraryStore.loadVizFile(hash);
                if (vizOpt.isPresent() && vizOpt.get().frameCount() > 0) {
                    VizFile viz = vizOpt.get();
                    int idx = (int) Math.min(viz.frameCount() - 1, Math.max(0L, active.currentPositionMs(nowMs) / viz.frameStepMs()));
                    mini8 = ListeningRosterService.downsample16To8(viz.frameBytes(idx));
                }
            }
            ListeningEntry entry = new ListeningEntry(
                    player.getUniqueId().toString(),
                    player.getName(),
                    active.sessionId(),
                    active.ownerUuid().toString(),
                    active.ownerName(),
                    active.displayTitle(),
                    active.displayArtist(),
                    active.coverHash(),
                    !synced && active.ownerUuid().equals(player.getUniqueId()),
                    mini8
            );
            next.put(player.getUniqueId(), entry);
        }
        rosterService.replaceAll(next);
    }

    private void broadcastTabRoster() {
        JukeboxPacketSender sender = packetSender;
        if (sender == null) return;
        Map<String, Object> payload = rosterService.buildTabRosterPayload();
        for (Player p : onlinePlayersSupplier.get()) {
            if (sender.hasCompletedHello(p.getUniqueId())) {
                sender.sendEnvelope(p, "TAB_ROSTER", payload);
            }
        }
    }

    private void sendTabRoster(Player player) {
        JukeboxPacketSender sender = packetSender;
        if (sender == null || !sender.hasCompletedHello(player.getUniqueId())) return;
        sender.sendEnvelope(player, "TAB_ROSTER", rosterService.buildTabRosterPayload());
    }

    public void sendNearbyPlaying(Player player) {
        JukeboxPacketSender sender = packetSender;
        if (sender == null || !sender.hasCompletedHello(player.getUniqueId())) return;
        Location loc = player.getLocation();
        List<Map<String, Object>> entries = new ArrayList<>();
        List<PlaybackSession> sorted = new ArrayList<>(activeSessions());
        sorted.sort(Comparator.comparingDouble(s -> distanceSq(loc, s)));
        for (PlaybackSession s : sorted) {
            if (entries.size() >= MAX_NEARBY_ENTRIES) break;
            if (s.paused() || s.track() == null || s.mode() == PlaybackSession.Mode.VANILLA_DISC) continue;
            if (!loc.getWorld().getUID().equals(s.worldUuid())) continue;
            double dist = Math.sqrt(distanceSq(loc, s));
            if (dist > s.maxRange()) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sessionId", s.sessionId());
            m.put("ownerUuid", s.ownerUuid().toString());
            m.put("ownerName", s.ownerName());
            m.put("trackId", s.track().trackId());
            m.put("title", s.track().title());
            m.put("artist", s.track().artist());
            m.put("coverHash", s.track().coverHash());
            m.put("durationMs", s.track().durationMs());
            m.put("distance", Math.round(dist * 10.0) / 10.0);
            entries.add(m);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("entries", entries);
        sender.sendEnvelope(player, "NEARBY_PLAYING", payload);
    }

    private Optional<PlaybackSession> findNearestSessionForPlayer(Player player) {
        Location loc = player.getLocation();
        PlaybackSession best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (PlaybackSession s : activeSessions()) {
            if (!loc.getWorld().getUID().equals(s.worldUuid())) continue;
            double dSq = distanceSq(loc, s);
            if (dSq <= s.maxRange() * s.maxRange() && dSq < bestDistSq) {
                bestDistSq = dSq;
                best = s;
            }
        }
        return Optional.ofNullable(best);
    }

    private JukeboxRegistry.JukeboxInstance resolveControllableInstance(Player actor, UUID instanceId) {
        boolean isAdmin = actor.hasPermission("fugujukebox.admin");
        if (instanceId != null) {
            Optional<JukeboxRegistry.JukeboxInstance> opt = registry.findById(instanceId);
            if (opt.isPresent() && opt.get().state() != JukeboxRegistry.State.CONSUMED
                    && registry.canModify(opt.get(), actor.getUniqueId(), isAdmin)) {
                return opt.get();
            }
            // Explicit instanceId must NEVER silently fall back to actor's own carried/placed JB
            return null;
        }
        Optional<JukeboxRegistry.JukeboxInstance> carried = registry.findCarriedByOwner(actor.getUniqueId());
        if (carried.isPresent()) {
            return carried.get();
        }
        // Find nearest placed instance owned by actor in same world
        Location loc = actor.getLocation();
        JukeboxRegistry.JukeboxInstance nearest = null;
        double bestDistSq = Double.MAX_VALUE;
        for (JukeboxRegistry.JukeboxInstance inst : registry.findAllActive()) {
            if (inst.state() != JukeboxRegistry.State.PLACED) continue;
            if (!inst.ownerUuid().equals(actor.getUniqueId())) continue;
            if (!loc.getWorld().getUID().equals(inst.worldUuid())) continue;
            double dx = (inst.blockX() + 0.5) - loc.getX();
            double dy = (inst.blockY() + 0.5) - loc.getY();
            double dz = (inst.blockZ() + 0.5) - loc.getZ();
            double dSq = dx * dx + dy * dy + dz * dz;
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                nearest = inst;
            }
        }
        return nearest;
    }

    private PlaybackSession resolveControllableSession(Player actor, UUID instanceId) {
        if (instanceId != null) {
            return sessionsByInstance.get(instanceId);
        }
        return findByOwner(actor.getUniqueId()).orElse(null);
    }

    private boolean isPlayerInRange(Player player, PlaybackSession s) {
        if (player == null || !player.isOnline()) return false;
        Location loc = player.getLocation();
        if (!loc.getWorld().getUID().equals(s.worldUuid())) return false;
        return distanceSq(loc, s) <= s.maxRange() * s.maxRange();
    }

    private static double distanceSq(Location loc, PlaybackSession s) {
        double dx = loc.getX() - s.x();
        double dy = loc.getY() - s.y();
        double dz = loc.getZ() - s.z();
        return dx * dx + dy * dy + dz * dz;
    }

    private void persistSessionSnapshot(PlaybackSession s, long nowMs) {
        String tid = s.track() != null ? s.track().trackId() : "";
        persistPlaybackSnapshotQuietly(s.instanceId(), tid, s.albumId(), s.queueIndex(), s.currentPositionMs(nowMs), s.paused());
    }

    private void persistPlaybackSnapshotQuietly(
            UUID instanceId, String trackId, String albumId, int albumIndex, long posMs, boolean paused
    ) {
        try {
            registry.updatePlaybackSnapshot(instanceId, trackId, albumId, albumIndex, posMs, paused);
        } catch (IOException e) {
            if (logger != null) {
                logger.fine("Snapshot persist failed: " + e.getClass().getSimpleName());
            }
        }
    }

    private static World lookupWorld(UUID worldUuid) {
        if (worldUuid == null || Bukkit.getServer() == null) {
            return null;
        }
        return Bukkit.getWorld(worldUuid);
    }

    private static String resolvePlayerName(UUID uuid) {
        if (uuid == null) return "";
        if (Bukkit.getServer() == null) return uuid.toString().substring(0, 8);
        Player p = Bukkit.getPlayer(uuid);
        if (p != null) return p.getName();
        String offline = Bukkit.getOfflinePlayer(uuid).getName();
        return offline != null ? offline : uuid.toString().substring(0, 8);
    }
}
