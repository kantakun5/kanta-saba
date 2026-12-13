package dev.fugu.combat;

import dev.fugu.api.map.MapActorMotionListener;
import dev.fugu.api.map.MapActorMotionListener.ActorMotionEvent;
import dev.fugu.api.map.MapActorMotionListener.MotionTargetPoint;
import dev.fugu.combat.core.CombatActorMotionCodec;
import dev.fugu.combat.core.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.combat.core.CombatActorMotionCodec.TargetPoint;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.SkillDefinition;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Broadcasts {@code fugu:combat_actor_motion_s2c} ({@code FCA1} v1/v2) packets to the acting player
 * and nearby Companion-connected players within {@value #BROADCAST_RADIUS} blocks.
 */
public final class CombatMotionBroadcaster implements Listener {
    public static final double BROADCAST_RADIUS = 48.0;
    public static final double BROADCAST_RADIUS_SQUARED = BROADCAST_RADIUS * BROADCAST_RADIUS;
    public static final double MAX_TARGET_DISTANCE = 40.0;
    public static final double MAX_TARGET_DISTANCE_SQUARED =
            MAX_TARGET_DISTANCE * MAX_TARGET_DISTANCE;
    public static final long HIT_FEEDBACK_BURST_WINDOW_MS = 50L;
    public static final int HIT_FEEDBACK_PER_WINDOW_CAP = 16;

    private static final Set<String> UTILITY_SKILL_SUFFIXES =
            Set.of(
                    "dodge",
                    "just_dodge",
                    "blink",
                    "shadow_step",
                    "backstep",
                    "smoke",
                    "guard",
                    "warcry",
                    "heal",
                    "purify",
                    "blessing",
                    "aegis",
                    "bloom",
                    "sanctuary",
                    "wraith_armor",
                    "summon",
                    "curse",
                    "mark",
                    "trap",
                    "net");

    private static final Set<String> HEAVY_SKILL_SUFFIXES =
            Set.of(
                    "slam",
                    "cleave",
                    "whirlwind",
                    "counter",
                    "cull",
                    "detonate",
                    "flurry",
                    "blast",
                    "rain",
                    "smite",
                    "lance",
                    "fireball",
                    "arcane_orb",
                    "gravity",
                    "frost_nova",
                    "frost_scythe",
                    "corpse_burst",
                    "heavy",
                    "heavy_combo");

    public enum BasicAttackVariant {
        BASIC_1,
        BASIC_2,
        BASIC_3,
        PLUNGE,
        DASH_ATTACK
    }

    private record HitBurstState(long windowStartMs, int count) {}

    private final Plugin plugin;
    private final LongSupplier clock;
    private final Supplier<Collection<MapActorMotionListener>> mapMotionListenersSupplier;
    private final Map<UUID, HitBurstState> hitFeedbackBursts = new ConcurrentHashMap<>();

    public CombatMotionBroadcaster(JavaPlugin plugin) {
        this((Plugin) plugin, System::currentTimeMillis);
    }

    CombatMotionBroadcaster(Plugin plugin) {
        this(plugin, System::currentTimeMillis);
    }

    CombatMotionBroadcaster(Plugin plugin, LongSupplier clock) {
        this(plugin, clock, null);
    }

    CombatMotionBroadcaster(
            Plugin plugin,
            LongSupplier clock,
            Supplier<Collection<MapActorMotionListener>> mapMotionListenersSupplier) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.clock = clock == null ? System::currentTimeMillis : clock;
        this.mapMotionListenersSupplier =
                mapMotionListenersSupplier != null
                        ? mapMotionListenersSupplier
                        : () -> resolveServiceListeners(this.plugin);
    }

    public void start() {
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(
                        plugin, CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C);
    }

    public void stop() {
        hitFeedbackBursts.clear();
        if (plugin.getServer() != null && plugin.getServer().getMessenger() != null) {
            plugin.getServer()
                    .getMessenger()
                    .unregisterOutgoingPluginChannel(
                            plugin, CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C);
        }
    }

    public void clearPlayer(UUID playerId) {
        if (playerId != null) {
            hitFeedbackBursts.remove(playerId);
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event != null && event.getPlayer() != null) {
            clearPlayer(event.getPlayer().getUniqueId());
        }
    }

    public void broadcastPlay(
            Player actor, String motionId, float speed, int hitstopFrames) {
        if (actor == null || !actor.isOnline()) {
            return;
        }
        UUID actorId = actor.getUniqueId();
        broadcastPacket(
                actor,
                () -> CombatActorMotionCodec.play(actorId, motionId, speed, hitstopFrames));
    }

    public void broadcastPlayTargeted(
            Player actor,
            String motionId,
            float speed,
            int hitstopFrames,
            List<Location> targets) {
        if (actor == null || !actor.isOnline()) {
            return;
        }
        List<TargetPoint> filtered = filterTargetPoints(actor, targets);
        if (filtered.isEmpty()) {
            broadcastPlay(actor, motionId, speed, hitstopFrames);
            return;
        }
        UUID actorId = actor.getUniqueId();
        broadcastPacket(
                actor,
                () ->
                        CombatActorMotionCodec.playTargeted(
                                actorId, motionId, speed, hitstopFrames, filtered));
    }

    public static List<TargetPoint> filterTargetPoints(Player actor, List<Location> targets) {
        if (actor == null || targets == null || targets.isEmpty()) {
            return List.of();
        }
        try {
            Location origin = actor.getLocation();
            World actorWorld = actor.getWorld();
            if (actorWorld == null && origin != null) {
                actorWorld = origin.getWorld();
            }
            if (origin == null || actorWorld == null) {
                return List.of();
            }
            double ox = origin.getX();
            double oy = origin.getY();
            double oz = origin.getZ();
            if (!Double.isFinite(ox) || !Double.isFinite(oy) || !Double.isFinite(oz)) {
                return List.of();
            }
            List<TargetPoint> filtered =
                    new ArrayList<>(Math.min(targets.size(), CombatActorMotionCodec.MAX_TARGETS));
            for (Location loc : targets) {
                if (filtered.size() >= CombatActorMotionCodec.MAX_TARGETS) {
                    break;
                }
                if (loc == null) {
                    continue;
                }
                World locWorld = loc.getWorld();
                if (locWorld == null || !actorWorld.equals(locWorld)) {
                    continue;
                }
                double x = loc.getX();
                double y = loc.getY();
                double z = loc.getZ();
                if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                    continue;
                }
                float fx = (float) x;
                float fy = (float) y;
                float fz = (float) z;
                if (!Float.isFinite(fx) || !Float.isFinite(fy) || !Float.isFinite(fz)) {
                    continue;
                }
                double dx = x - ox;
                double dy = y - oy;
                double dz = z - oz;
                double distSq = dx * dx + dy * dy + dz * dz;
                if (!Double.isFinite(distSq) || distSq > MAX_TARGET_DISTANCE_SQUARED) {
                    continue;
                }
                filtered.add(new TargetPoint(fx, fy, fz));
            }
            return filtered.isEmpty() ? List.of() : List.copyOf(filtered);
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    public void broadcastHitstop(Player actor, int hitstopFrames) {
        if (actor == null || !actor.isOnline()) {
            return;
        }
        UUID actorId = actor.getUniqueId();
        broadcastPacket(actor, () -> CombatActorMotionCodec.hitstop(actorId, hitstopFrames));
    }

    public void broadcastStop(Player actor) {
        if (actor == null || !actor.isOnline()) {
            return;
        }
        UUID actorId = actor.getUniqueId();
        broadcastPacket(actor, () -> CombatActorMotionCodec.stop(actorId));
    }

    public void broadcastHitFeedback(
            Player actor,
            Location hitLoc,
            double damage,
            boolean crit,
            boolean backstab,
            boolean reaction,
            boolean heal,
            CombatJob job,
            ElementType element) {
        if (actor == null || !actor.isOnline() || hitLoc == null) {
            return;
        }
        if (!Double.isFinite(damage) || damage <= 0.0) {
            return;
        }
        double hx = hitLoc.getX();
        double hy = hitLoc.getY();
        double hz = hitLoc.getZ();
        if (!Double.isFinite(hx) || !Double.isFinite(hy) || !Double.isFinite(hz)) {
            return;
        }
        UUID actorId = actor.getUniqueId();
        long nowMs = clock.getAsLong();
        if (hitFeedbackBursts.size() > 128) {
            hitFeedbackBursts.entrySet().removeIf(
                    entry -> nowMs - entry.getValue().windowStartMs() > HIT_FEEDBACK_BURST_WINDOW_MS * 10L);
        }
        if (!tryAcquireHitFeedbackSlot(actorId, nowMs)) {
            return;
        }
        String jobId = job == null ? "" : job.id();
        String elemId = CombatActorMotionCodec.elementIdFor(element);
        int flags = CombatActorMotionCodec.packFlags(crit, backstab, reaction, heal, jobId, elemId);
        float dmg = (float) damage;
        float fx = (float) hx;
        float fy = (float) hy;
        float fz = (float) hz;
        if (!Float.isFinite(fx) || !Float.isFinite(fy) || !Float.isFinite(fz)) {
            return;
        }
        broadcastPacket(
                actor,
                () -> CombatActorMotionCodec.hitFeedback(actorId, dmg, flags, fx, fy, fz));
    }

    boolean tryAcquireHitFeedbackSlot(UUID actorId, long nowMs) {
        if (actorId == null) {
            return false;
        }
        HitBurstState updated =
                hitFeedbackBursts.compute(
                        actorId,
                        (id, prev) -> {
                            if (prev == null
                                    || nowMs - prev.windowStartMs() >= HIT_FEEDBACK_BURST_WINDOW_MS) {
                                return new HitBurstState(nowMs, 1);
                            }
                            int nextCount = Math.min(HIT_FEEDBACK_PER_WINDOW_CAP + 1, prev.count() + 1);
                            return new HitBurstState(prev.windowStartMs(), nextCount);
                        });
        return updated != null && updated.count() <= HIT_FEEDBACK_PER_WINDOW_CAP;
    }

    public static String motionIdForSwordCombo(int comboIndex) {
        return motionIdForBasicCombo(CombatJob.HUNTER, comboIndex);
    }

    public static String motionIdForBasicCombo(CombatJob job, int comboIndex) {
        String prefix = job == null ? CombatJob.HUNTER.id() : job.id();
        return switch (comboIndex) {
            case 1 -> prefix + "_basic_2";
            case 2 -> prefix + "_basic_3";
            default -> prefix + "_basic_1";
        };
    }

    public static String motionIdForHeavy(CombatJob job, boolean comboEnhanced) {
        String prefix = job == null ? CombatJob.HUNTER.id() : job.id();
        return prefix + (comboEnhanced ? "_heavy_combo" : "_heavy");
    }

    public static String motionIdForDodge(CombatJob job, boolean justDodge) {
        String prefix = job == null ? CombatJob.HUNTER.id() : job.id();
        return prefix + (justDodge ? "_just_dodge" : "_dodge");
    }

    public static String motionIdForPlunge(CombatJob job) {
        if (job == null || !job.implemented()) {
            return "";
        }
        return job.id() + "_plunge";
    }

    public static String motionIdForDashAttack(CombatJob job) {
        if (job == null || !job.implemented()) {
            return "";
        }
        return job.id() + "_dash_attack";
    }

    public static String motionIdForMeleeVariant(CombatJob job, BasicAttackVariant variant) {
        if (job == null || !job.implemented() || variant == null) {
            return "";
        }
        return switch (variant) {
            case PLUNGE -> motionIdForPlunge(job);
            case DASH_ATTACK -> motionIdForDashAttack(job);
            case BASIC_1 -> motionIdForBasicCombo(job, 0);
            case BASIC_2 -> motionIdForBasicCombo(job, 1);
            case BASIC_3 -> motionIdForBasicCombo(job, 2);
        };
    }

    public static BasicAttackVariant classifyMeleeAttack(
            boolean onGround,
            float fallDistance,
            double velocityY,
            boolean inWater,
            boolean gliding,
            boolean flying,
            boolean sprinting,
            int comboIndex,
            boolean plungeOnCooldown,
            boolean dashOnCooldown) {
        boolean plungingDescent =
                (Float.isFinite(fallDistance) && fallDistance >= 1.15f)
                        || (Double.isFinite(velocityY) && velocityY <= -0.18);
        if (!onGround && !inWater && !gliding && !flying && !plungeOnCooldown && plungingDescent) {
            return BasicAttackVariant.PLUNGE;
        }
        if (onGround && sprinting && !dashOnCooldown) {
            return BasicAttackVariant.DASH_ATTACK;
        }
        if (comboIndex >= 2) {
            return BasicAttackVariant.BASIC_3;
        }
        if (comboIndex == 1) {
            return BasicAttackVariant.BASIC_2;
        }
        return BasicAttackVariant.BASIC_1;
    }

    public static int hitstopFramesForMelee(
            BasicAttackVariant variant, boolean connected, boolean critical) {
        if (!connected || variant == null) {
            return 0;
        }
        int base =
                switch (variant) {
                    case BASIC_1, BASIC_2 -> 2;
                    case BASIC_3, DASH_ATTACK, PLUNGE -> 4;
                };
        return Math.min(CombatActorMotionCodec.MAX_HITSTOP_FRAMES, base + (critical ? 2 : 0));
    }

    public static int hitstopFramesForHeavy(
            boolean comboEnhanced, boolean connected, boolean critical) {
        if (!connected) {
            return 0;
        }
        int base = comboEnhanced ? 6 : 5;
        return Math.min(CombatActorMotionCodec.MAX_HITSTOP_FRAMES, base + (critical ? 2 : 0));
    }

    public static int hitstopFramesForSkill(String skillId, boolean evolved) {
        if (skillId == null || skillId.isBlank()) {
            return 0;
        }
        String normalized = skillId.trim().toLowerCase(Locale.ROOT);
        if (matchesAnySuffix(normalized, UTILITY_SKILL_SUFFIXES)) {
            return 0;
        }
        boolean isUlt =
                normalized.equals("ult")
                        || normalized.equals("ult_evolved")
                        || normalized.endsWith("_ult")
                        || normalized.endsWith("_ult_evolved")
                        || CombatSkills.byId(normalized)
                                .map(SkillDefinition::ultimate)
                                .orElse(false);
        if (isUlt || evolved) {
            return 10;
        }
        if (matchesAnySuffix(normalized, HEAVY_SKILL_SUFFIXES)) {
            return 8;
        }
        return 4;
    }

    private static boolean matchesAnySuffix(String normalized, Set<String> suffixes) {
        for (String suffix : suffixes) {
            if (normalized.equals(suffix) || normalized.endsWith("_" + suffix)) {
                return true;
            }
        }
        return false;
    }

    public static String motionIdForSkill(String skillId, boolean evolved) {
        if (skillId == null || skillId.isBlank()) {
            return "";
        }
        if (evolved
                && (HunterSkills.ULT.equals(skillId)
                        || CombatSkills.byId(skillId)
                                .map(SkillDefinition::ultimate)
                                .orElse(false))) {
            return skillId + "_evolved";
        }
        return skillId;
    }

    public static float speedForCastSpeed(int castSpeedPercent) {
        int clampedCast = Math.max(0, Math.min(50, castSpeedPercent));
        float raw = 1.0f + clampedCast * 0.008f;
        return Math.max(1.0f, Math.min(1.4f, raw));
    }

    public static boolean withinBroadcastRange(double dx, double dy, double dz) {
        if (!Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)) {
            return false;
        }
        return dx * dx + dy * dy + dz * dz <= BROADCAST_RADIUS_SQUARED;
    }

    public static boolean isListening(Player player) {
        return player != null
                && player.isOnline()
                && player.getListeningPluginChannels()
                        .contains(CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C);
    }

    private void broadcastPacket(Player actor, Supplier<ActorMotionPacket> packetFactory) {
        ActorMotionPacket pkt;
        byte[] payload;
        try {
            pkt = packetFactory.get();
            payload = CombatActorMotionCodec.encode(pkt);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("combat_actor_motion_s2c encode failed: " + ex.getMessage());
            return;
        }
        if (isListening(actor)) {
            sendPayload(actor, payload);
        }
        World world = actor.getWorld();
        Location origin = actor.getLocation();
        if (world != null && origin != null) {
            List<Player> players = world.getPlayers();
            if (players != null) {
                UUID actorId = actor.getUniqueId();
                for (Player recipient : players) {
                    if (recipient == null
                            || actorId.equals(recipient.getUniqueId())
                            || !isListening(recipient)) {
                        continue;
                    }
                    Location target = recipient.getLocation();
                    if (withinBroadcastRange(
                            target.getX() - origin.getX(),
                            target.getY() - origin.getY(),
                            target.getZ() - origin.getZ())) {
                        sendPayload(recipient, payload);
                    }
                }
            }
        }
        try {
            notifyMapMotionListeners(pkt);
        } catch (Throwable ex) {
            rethrowIfFatal(ex);
            Logger logger = plugin.getLogger();
            if (logger != null) {
                logger.warning("MapActorMotionListener dispatch failed: " + ex.getMessage());
            }
        }
    }

    void notifyMapMotionListeners(ActorMotionPacket pkt) {
        if (pkt == null) {
            return;
        }
        MapActorMotionListener.ActorMotionOp mappedOp =
                switch (pkt.op()) {
                    case PLAY -> MapActorMotionListener.ActorMotionOp.PLAY;
                    case STOP -> MapActorMotionListener.ActorMotionOp.STOP;
                    case HITSTOP -> MapActorMotionListener.ActorMotionOp.HITSTOP;
                    case HIT_FEEDBACK -> null;
                };
        if (mappedOp == null) {
            return;
        }
        List<MapActorMotionListener> listenersSnapshot;
        try {
            Collection<MapActorMotionListener> listeners = mapMotionListenersSupplier.get();
            if (listeners == null || listeners.isEmpty()) {
                return;
            }
            listenersSnapshot = new ArrayList<>(listeners);
        } catch (Throwable ex) {
            rethrowIfFatal(ex);
            Logger logger = plugin.getLogger();
            if (logger != null) {
                logger.warning("MapActorMotionListener lookup failed: " + ex.getMessage());
            }
            return;
        }
        List<TargetPoint> rawTargets = pkt.targets();
        List<MotionTargetPoint> mappedTargets;
        if (rawTargets == null || rawTargets.isEmpty()) {
            mappedTargets = List.of();
        } else {
            List<MotionTargetPoint> buf =
                    new ArrayList<>(Math.min(rawTargets.size(), ActorMotionEvent.MAX_TARGETS));
            for (TargetPoint tp : rawTargets) {
                if (buf.size() >= ActorMotionEvent.MAX_TARGETS) {
                    break;
                }
                if (tp != null
                        && Float.isFinite(tp.x())
                        && Float.isFinite(tp.y())
                        && Float.isFinite(tp.z())) {
                    buf.add(new MotionTargetPoint(tp.x(), tp.y(), tp.z()));
                }
            }
            mappedTargets = buf.isEmpty() ? List.of() : List.copyOf(buf);
        }
        float speed = Float.isFinite(pkt.speed()) ? Math.max(0.0f, pkt.speed()) : 1.0f;
        int hitstopFrames = Math.max(0, pkt.hitstopFrames());
        String motionId = pkt.motionId() == null ? "" : pkt.motionId();
        long serverTimeMs = Math.max(0L, clock.getAsLong());
        ActorMotionEvent event =
                new ActorMotionEvent(
                        pkt.actorId(),
                        mappedOp,
                        motionId,
                        speed,
                        hitstopFrames,
                        mappedTargets,
                        serverTimeMs);
        for (MapActorMotionListener listener : listenersSnapshot) {
            if (listener == null) {
                continue;
            }
            try {
                listener.onActorMotion(event);
            } catch (Throwable ex) {
                rethrowIfFatal(ex);
                Logger logger = plugin.getLogger();
                if (logger != null) {
                    logger.warning("MapActorMotionListener failed: " + ex.getMessage());
                }
            }
        }
    }

    private static void rethrowIfFatal(Throwable ex) {
        if (ex instanceof VirtualMachineError err) {
            throw err;
        }
        if (ex instanceof ThreadDeath td) {
            throw td;
        }
    }

    private static Collection<MapActorMotionListener> resolveServiceListeners(Plugin plugin) {
        try {
            Server server = plugin.getServer();
            if (server == null) {
                return List.of();
            }
            ServicesManager servicesManager = server.getServicesManager();
            if (servicesManager == null) {
                return List.of();
            }
            Collection<RegisteredServiceProvider<MapActorMotionListener>> registrations =
                    servicesManager.getRegistrations(MapActorMotionListener.class);
            if (registrations == null || registrations.isEmpty()) {
                return List.of();
            }
            List<MapActorMotionListener> listeners = new ArrayList<>(registrations.size());
            for (RegisteredServiceProvider<MapActorMotionListener> registration : registrations) {
                if (registration != null) {
                    MapActorMotionListener provider = registration.getProvider();
                    if (provider != null) {
                        listeners.add(provider);
                    }
                }
            }
            return listeners.isEmpty() ? List.of() : listeners;
        } catch (Throwable ex) {
            rethrowIfFatal(ex);
            return List.of();
        }
    }

    private void sendPayload(Player recipient, byte[] payload) {
        try {
            recipient.sendPluginMessage(
                    plugin, CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C, payload);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .warning(
                            "combat_actor_motion_s2c send to "
                                    + recipient.getName()
                                    + " failed: "
                                    + ex.getMessage());
        }
    }
}
