package dev.fugu.combat;

import dev.fugu.combat.core.CombatActorMotionCodec;
import dev.fugu.combat.core.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.combat.core.CombatActorMotionCodec.TargetPoint;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.SkillDefinition;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Broadcasts {@code fugu:combat_actor_motion_s2c} ({@code FCA1} v1/v2) packets to the acting player
 * and nearby Companion-connected players within {@value #BROADCAST_RADIUS} blocks.
 */
public final class CombatMotionBroadcaster {
    public static final double BROADCAST_RADIUS = 48.0;
    public static final double BROADCAST_RADIUS_SQUARED = BROADCAST_RADIUS * BROADCAST_RADIUS;
    public static final double MAX_TARGET_DISTANCE = 40.0;
    public static final double MAX_TARGET_DISTANCE_SQUARED =
            MAX_TARGET_DISTANCE * MAX_TARGET_DISTANCE;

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

    private final Plugin plugin;

    public CombatMotionBroadcaster(JavaPlugin plugin) {
        this((Plugin) plugin);
    }

    CombatMotionBroadcaster(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    public void start() {
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(
                        plugin, CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C);
    }

    public void stop() {
        plugin.getServer()
                .getMessenger()
                .unregisterOutgoingPluginChannel(
                        plugin, CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C);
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
            BasicAttackVariant variant, boolean hitTarget, boolean critical) {
        if (!hitTarget || variant == null) {
            return 0;
        }
        return switch (variant) {
            case PLUNGE -> critical ? 10 : 9;
            case DASH_ATTACK, BASIC_3 -> critical ? 8 : 6;
            case BASIC_1, BASIC_2 -> critical ? 5 : 2;
        };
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
        byte[] payload;
        try {
            payload = CombatActorMotionCodec.encode(packetFactory.get());
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("combat_actor_motion_s2c encode failed: " + ex.getMessage());
            return;
        }
        if (isListening(actor)) {
            sendPayload(actor, payload);
        }
        World world = actor.getWorld();
        Location origin = actor.getLocation();
        if (world == null || origin == null) {
            return;
        }
        List<Player> players = world.getPlayers();
        if (players == null) {
            return;
        }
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
