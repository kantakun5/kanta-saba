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
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Main-thread beat-synced Mob Headbang service (Req 5 & JB-11 [P1]).
 * Strictly runs on the Bukkit main thread, applies MobHeadbangFilter deny-by-default rules,
 * enforces per-session (32) and global (64) per-tick caps, applies head pitch nod and
 * safe grounded micro-hop (velY=0.18 only when onGround & headroom passable & |velY|<0.05),
 * and NEVER modifies fallDistance or AI/persistence flags.
 */
public final class MobHeadbangService {
    public static final int DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK = MobHeadbangFilter.DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK;
    private static final int BEAT_WINDOW_MS = 110;
    private static final long HOP_COOLDOWN_MS = 350L;
    private static final long SCAN_INTERVAL_TICKS = 4L;

    private final JukeboxConfig config;
    private final LibraryStore libraryStore;
    private final int maxScannedEntitiesPerTick;
    private final Map<UUID, Long> lastHopMsByMob = new HashMap<>();
    private Map<String, List<Mob>> cachedSelectedBySession = new HashMap<>();
    private long lastScanTick = -SCAN_INTERVAL_TICKS;
    private long tickCounter;

    public MobHeadbangService(JukeboxConfig config, LibraryStore libraryStore) {
        this(config, libraryStore, DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK);
    }

    public MobHeadbangService(JukeboxConfig config, LibraryStore libraryStore, int maxScannedEntitiesPerTick) {
        this.config = Objects.requireNonNull(config, "config");
        this.libraryStore = Objects.requireNonNull(libraryStore, "libraryStore");
        this.maxScannedEntitiesPerTick = Math.max(1, maxScannedEntitiesPerTick);
    }

    /**
     * Must be invoked on the Bukkit main server thread at 20Hz (every tick) so vanilla
     * LookControl never snaps head rotation back to 0 on odd ticks.
     * Entity scanning is cached every 4 ticks (5Hz) while smooth beat-synced nod applies at 20Hz.
     */
    public void tickMainThread(Collection<PlaybackSession> activeSessions, long nowMs) {
        if (activeSessions == null || activeSessions.isEmpty()) {
            cachedSelectedBySession.clear();
            if (!lastHopMsByMob.isEmpty() && (tickCounter % 100L == 0L)) {
                lastHopMsByMob.clear();
            }
            tickCounter++;
            return;
        }
        tickCounter++;
        if ((tickCounter % 200L) == 0L) {
            lastHopMsByMob.entrySet().removeIf(e -> nowMs - e.getValue() > 10_000L);
        }

        double radius = config.mobHeadbangRadius();
        double radiusSq = radius * radius;
        Map<String, BeatSnapshot> beatBySession = new HashMap<>();
        Map<String, PlaybackSession> eligibleSessions = new HashMap<>();

        for (PlaybackSession session : activeSessions) {
            if (session.paused()) {
                continue;
            }
            PlayerJukeboxSettings ownerSettings = libraryStore.getSettings(session.ownerUuid());
            if (!ownerSettings.mobHeadbangEnabled()) {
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
            beatBySession.put(session.sessionId(), computeBeatSnapshot(session, nowMs));
        }

        if (eligibleSessions.isEmpty()) {
            cachedSelectedBySession.clear();
            return;
        }

        boolean rescan = (tickCounter - lastScanTick) >= SCAN_INTERVAL_TICKS
                || !cachedSelectedBySession.keySet().equals(eligibleSessions.keySet());
        if (rescan) {
            lastScanTick = tickCounter;
            List<MobHeadbangFilter.SessionCandidates> sessionCandidateLists = new ArrayList<>();
            Map<UUID, Mob> mobsById = new HashMap<>();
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
                    candidates.add(toCandidate(mob, dSq));
                    mobsById.put(mob.getUniqueId(), mob);
                }
                if (!candidates.isEmpty()) {
                    sessionCandidateLists.add(new MobHeadbangFilter.SessionCandidates(session.sessionId(), candidates));
                }
            }

            Map<String, List<Mob>> nextCache = new HashMap<>();
            if (!sessionCandidateLists.isEmpty()) {
                Map<String, List<UUID>> selected = MobHeadbangFilter.selectForTick(
                        sessionCandidateLists,
                        config.mobHeadbangMaxPerSession(),
                        config.mobHeadbangGlobalTickCap(),
                        maxScannedEntitiesPerTick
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

        for (Map.Entry<String, List<Mob>> entry : cachedSelectedBySession.entrySet()) {
            BeatSnapshot beat = beatBySession.get(entry.getKey());
            if (beat == null) {
                continue;
            }
            for (Mob mob : entry.getValue()) {
                if (mob == null || !mob.isValid() || mob.isDead()) {
                    continue;
                }
                applyHeadbang(mob, beat, nowMs);
            }
        }
    }

    private record BeatSnapshot(boolean onBeat, float bassEnergy01, long posMs, float bpm) {
    }

    private BeatSnapshot computeBeatSnapshot(PlaybackSession session, long nowMs) {
        long posMs = session.currentPositionMs(nowMs);
        String hash = session.audioHash();
        if (!hash.isEmpty()) {
            Optional<VizFile> vizOpt = libraryStore.loadVizFile(hash);
            if (vizOpt.isPresent()) {
                VizFile viz = vizOpt.get();
                boolean onBeat = viz.isBeatNear((int) Math.min(Integer.MAX_VALUE, posMs), BEAT_WINDOW_MS);
                float bass = 0.0f;
                if (viz.frameCount() > 0) {
                    int idx = (int) Math.min(viz.frameCount() - 1, Math.max(0, posMs / viz.frameStepMs()));
                    int sum = 0;
                    for (int b = 0; b < 4; b++) {
                        sum += viz.bandEnergyUnsigned(idx, b);
                    }
                    bass = sum / (4.0f * 255.0f);
                }
                float bpm = viz.bpm() > 40.0f && viz.bpm() < 240.0f ? viz.bpm() : 120.0f;
                return new BeatSnapshot(onBeat, bass, posMs, bpm);
            }
        }
        // Fallback rhythm when playing vanilla disc or track without .viz (120 BPM = 500ms beat)
        boolean fallbackBeat = (posMs % 500L) < 110L;
        return new BeatSnapshot(fallbackBeat, fallbackBeat ? 0.65f : 0.35f, posMs, 120.0f);
    }

    private void applyHeadbang(Mob mob, BeatSnapshot beat, long nowMs) {
        Location loc = mob.getLocation();
        Location eye = mob.getEyeLocation();
        double beatPeriodMs = 60_000.0 / Math.max(60.0, beat.bpm());
        double phase = (2.0 * Math.PI * (beat.posMs() % (long) beatPeriodMs)) / beatPeriodMs;
        float energy = Math.max(0.55f, beat.bassEnergy01());
        float targetPitch;
        if (beat.onBeat()) {
            targetPitch = 26.0f + energy * 14.0f;
        } else {
            targetPitch = (float) (-24.0 * Math.sin(phase) * energy);
        }
        float clampedPitch = Math.max(-40.0f, Math.min(40.0f, targetPitch));
        // Use Paper Mob#lookAt so LookControl actively drives the head pitch during level.tick()
        // instead of resetting xRot back to 0.0f after Bukkit scheduler heartbeat.
        double yawRad = Math.toRadians(eye.getYaw());
        double pitchRad = Math.toRadians(clampedPitch);
        double horiz = Math.cos(pitchRad) * 3.0;
        double tx = eye.getX() - Math.sin(yawRad) * horiz;
        double ty = eye.getY() - Math.sin(pitchRad) * 3.0;
        double tz = eye.getZ() + Math.cos(yawRad) * horiz;
        mob.lookAt(tx, ty, tz, 60.0f, 45.0f);

        if (beat.onBeat() && beat.bassEnergy01() >= 0.35f) {
            long lastHop = lastHopMsByMob.getOrDefault(mob.getUniqueId(), 0L);
            if (nowMs - lastHop >= HOP_COOLDOWN_MS) {
                Vector vel = mob.getVelocity();
                boolean onGround = mob.isOnGround();
                Block headAbove = loc.clone().add(0.0, mob.getHeight() + 0.35, 0.0).getBlock();
                boolean headroomPassable = headAbove.isPassable();
                if (MobHeadbangFilter.canSafeMicroHop(onGround, headroomPassable, vel.getY())) {
                    // Safe micro-hop: 0.18 Y velocity causes zero fall damage and does not alter fallDistance
                    mob.setVelocity(new Vector(vel.getX(), MobHeadbangFilter.SAFE_HOP_VELOCITY_Y, vel.getZ()));
                    lastHopMsByMob.put(mob.getUniqueId(), nowMs);
                }
            }
        }
    }

    static MobHeadbangFilter.MobCandidate toCandidate(Mob mob, double distanceSq) {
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
                mob.getUniqueId(),
                typeName,
                bossInterface,
                !mob.isDead(),
                mob.isValid(),
                mob.isInvulnerable(),
                mob.hasAI(),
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
