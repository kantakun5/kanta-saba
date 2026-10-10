package dev.fugu.potions;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class PotionLogic {
    public static final int FOOD_LEVEL_MAX = 20;
    public static final int FOOD_DOUBLE_EXTRA_CAP = 8;
    public static final double DEALT_MULTIPLIER = 1.4;
    public static final double DEALT_BOSS_MULTIPLIER = 1.2;
    public static final double TAKEN_MULTIPLIER = 1.4;
    public static final double SLIP_ADD = 0.04;
    public static final double SLIP_CAP = 0.35;
    public static final double SLIP_MOVE_EPSILON = 0.03;
    public static final double GROWN_WIDTH = 0.9;
    public static final double GROWN_HEIGHT = 2.7;
    public static final double FOV_WIDE_MULTIPLIER = 1.4;
    public static final double FOV_NARROW_MULTIPLIER = 0.6;
    public static final int FOV_FADE_TICKS = 10;
    public static final int FOV_HOLD_TICKS = 900;
    public static final double LOW_GRAVITY_SCALAR = -0.5;
    public static final double HIGH_GRAVITY_SCALAR = 0.8;
    public static final double LOW_GRAVITY_SAFE_FALL = 6.0;
    public static final double SHRINK_SCALE = -0.5;
    public static final double GROW_SCALE = 0.5;

    public static final Map<String, Integer> AMPLIFY_CAPS = Map.ofEntries(
            Map.entry("minecraft:speed", 4),
            Map.entry("minecraft:slowness", 3),
            Map.entry("minecraft:haste", 4),
            Map.entry("minecraft:mining_fatigue", 2),
            Map.entry("minecraft:strength", 3),
            Map.entry("minecraft:weakness", 2),
            Map.entry("minecraft:jump_boost", 3),
            Map.entry("minecraft:regeneration", 3),
            Map.entry("minecraft:resistance", 2),
            Map.entry("minecraft:absorption", 4),
            Map.entry("minecraft:poison", 3),
            Map.entry("minecraft:hunger", 3),
            Map.entry("minecraft:luck", 3),
            Map.entry("minecraft:unluck", 3));

    public enum FoodMode {
        DOUBLE,
        HALF
    }

    public enum Operation {
        ADD_NUMBER,
        ADD_SCALAR
    }

    public record Motion(double x, double y, double z) {}

    public record ModifierSpec(String key, String attribute, double amount, Operation operation) {}

    public record EffectView(String effectKey, int amplifier, int durationTicks, boolean infinite) {}

    public record AmplifyChange(String effectKey, int originalAmplifier, int amplifier, int durationTicks) {}

    public record AmplifyMark(String effectKey, int originalAmplifier, int appliedAmplifier) {}

    public record Expired(UUID playerId, PotionKind kind, List<AmplifyMark> amplifyMarks) {}

    public record DrinkResult(
            PotionKind applied,
            boolean refreshed,
            PotionKind replaced,
            List<Expired> expired,
            boolean applyAmplify) {}

    public record ClearResult(Set<PotionKind> kinds, List<AmplifyMark> amplifyMarks) {}

    @FunctionalInterface
    public interface BlockGrid {
        boolean blocked(int x, int y, int z);
    }

    private final Map<UUID, EnumMap<PotionKind, Long>> ends = new LinkedHashMap<>();
    private final Map<UUID, Map<String, AmplifyMark>> amplify = new LinkedHashMap<>();

    public static long durationMillis(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY, LOW_GRAVITY, HIGH_GRAVITY -> 60_000L;
            case SHRINK, GROW, POOP_SMELL, FOV_WIDE, FOV_NARROW -> 45_000L;
            case DEALT_UP, TAKEN_UP, POOP_SLIP -> 30_000L;
            case FOOD_DOUBLE, FOOD_HALF -> 90_000L;
        };
    }

    public static PotionKind opposite(PotionKind kind) {
        return switch (kind) {
            case LOW_GRAVITY -> PotionKind.HIGH_GRAVITY;
            case HIGH_GRAVITY -> PotionKind.LOW_GRAVITY;
            case SHRINK -> PotionKind.GROW;
            case GROW -> PotionKind.SHRINK;
            case DEALT_UP -> PotionKind.TAKEN_UP;
            case TAKEN_UP -> PotionKind.DEALT_UP;
            case FOOD_DOUBLE -> PotionKind.FOOD_HALF;
            case FOOD_HALF -> PotionKind.FOOD_DOUBLE;
            case FOV_WIDE -> PotionKind.FOV_NARROW;
            case FOV_NARROW -> PotionKind.FOV_WIDE;
            case AMPLIFY, POOP_SMELL, POOP_SLIP -> null;
        };
    }

    public static List<ModifierSpec> modifiers(PotionKind kind) {
        return switch (kind) {
            case LOW_GRAVITY -> List.of(
                    new ModifierSpec("low_gravity_gravity", "gravity", LOW_GRAVITY_SCALAR, Operation.ADD_SCALAR),
                    new ModifierSpec(
                            "low_gravity_safe_fall", "safe_fall_distance", LOW_GRAVITY_SAFE_FALL, Operation.ADD_NUMBER));
            case HIGH_GRAVITY -> List.of(
                    new ModifierSpec("high_gravity_gravity", "gravity", HIGH_GRAVITY_SCALAR, Operation.ADD_SCALAR));
            case SHRINK -> List.of(new ModifierSpec("shrink_scale", "scale", SHRINK_SCALE, Operation.ADD_NUMBER));
            case GROW -> List.of(new ModifierSpec("grow_scale", "scale", GROW_SCALE, Operation.ADD_NUMBER));
            case AMPLIFY, DEALT_UP, TAKEN_UP, FOOD_DOUBLE, FOOD_HALF, POOP_SMELL, POOP_SLIP, FOV_WIDE, FOV_NARROW ->
                    List.of();
        };
    }

    public static List<String> allModifierKeys() {
        return List.of(
                "low_gravity_gravity",
                "low_gravity_safe_fall",
                "high_gravity_gravity",
                "shrink_scale",
                "grow_scale");
    }

    public static boolean fov(PotionKind kind) {
        return kind == PotionKind.FOV_WIDE || kind == PotionKind.FOV_NARROW;
    }

    public static double fovMultiplier(PotionKind kind) {
        return switch (kind) {
            case FOV_WIDE -> FOV_WIDE_MULTIPLIER;
            case FOV_NARROW -> FOV_NARROW_MULTIPLIER;
            default -> 1.0;
        };
    }

    public boolean has(UUID playerId, PotionKind kind, long nowMillis) {
        Long end = endOf(playerId, kind);
        return end != null && end > nowMillis;
    }

    public DrinkResult drink(UUID playerId, PotionKind kind, long nowMillis) {
        List<Expired> expired = expirePlayer(playerId, nowMillis);
        EnumMap<PotionKind, Long> active = ends.computeIfAbsent(playerId, id -> new EnumMap<>(PotionKind.class));
        long end = nowMillis + durationMillis(kind);
        Long existing = active.get(kind);
        if (existing != null && existing > nowMillis) {
            active.put(kind, end);
            return new DrinkResult(kind, true, null, expired, kind == PotionKind.AMPLIFY);
        }
        PotionKind opposite = opposite(kind);
        PotionKind replaced = null;
        if (opposite != null && active.containsKey(opposite)) {
            active.remove(opposite);
            replaced = opposite;
        }
        active.put(kind, end);
        return new DrinkResult(kind, false, replaced, expired, kind == PotionKind.AMPLIFY);
    }

    public List<Expired> expire(long nowMillis) {
        List<Expired> out = new ArrayList<>();
        for (UUID playerId : List.copyOf(ends.keySet())) {
            out.addAll(expirePlayer(playerId, nowMillis));
        }
        return out;
    }

    public ClearResult clear(UUID playerId) {
        EnumMap<PotionKind, Long> active = ends.remove(playerId);
        Map<String, AmplifyMark> marks = amplify.remove(playerId);
        Set<PotionKind> kinds = active == null ? Set.of() : Set.copyOf(active.keySet());
        List<AmplifyMark> list = marks == null ? List.of() : List.copyOf(marks.values());
        return new ClearResult(kinds, list);
    }

    public List<AmplifyMark> clearKind(UUID playerId, PotionKind kind) {
        EnumMap<PotionKind, Long> active = ends.get(playerId);
        if (active != null) {
            active.remove(kind);
            if (active.isEmpty()) {
                ends.remove(playerId);
            }
        }
        if (kind != PotionKind.AMPLIFY) {
            return List.of();
        }
        Map<String, AmplifyMark> marks = amplify.remove(playerId);
        return marks == null ? List.of() : List.copyOf(marks.values());
    }

    public List<UUID> playersWith(PotionKind kind, long nowMillis) {
        List<UUID> out = new ArrayList<>();
        for (Map.Entry<UUID, EnumMap<PotionKind, Long>> entry : ends.entrySet()) {
            Long end = entry.getValue().get(kind);
            if (end != null && end > nowMillis) {
                out.add(entry.getKey());
            }
        }
        return out;
    }

    public void rememberAmplify(UUID playerId, List<AmplifyChange> changes) {
        if (changes == null || changes.isEmpty()) {
            return;
        }
        Map<String, AmplifyMark> marks = amplify.computeIfAbsent(playerId, id -> new LinkedHashMap<>());
        for (AmplifyChange change : changes) {
            AmplifyMark previous = marks.get(change.effectKey());
            int original = previous == null ? change.originalAmplifier() : previous.originalAmplifier();
            marks.put(change.effectKey(), new AmplifyMark(change.effectKey(), original, change.amplifier()));
        }
    }

    public static List<AmplifyChange> planAmplify(List<EffectView> effects) {
        if (effects == null || effects.isEmpty()) {
            return List.of();
        }
        ArrayList<AmplifyChange> out = new ArrayList<>();
        for (EffectView effect : effects) {
            if (effect == null || effect.infinite() || effect.durationTicks() < 0) {
                continue;
            }
            Integer cap = AMPLIFY_CAPS.get(effect.effectKey());
            if (cap == null || effect.amplifier() >= cap) {
                continue;
            }
            int next = Math.min(effect.amplifier() + 1, cap.intValue());
            out.add(new AmplifyChange(effect.effectKey(), effect.amplifier(), next, effect.durationTicks()));
        }
        return List.copyOf(out);
    }

    public static boolean shouldRestoreAmplify(int currentAmplifier, int appliedAmplifier) {
        return currentAmplifier == appliedAmplifier;
    }

    public static Integer adjustFoodLevel(int currentFood, int proposedFood, FoodMode mode) {
        int delta = proposedFood - currentFood;
        if (delta <= 0 || mode == null) {
            return null;
        }
        long increased = (long) currentFood + scaledFoodDelta(delta, mode);
        if (increased < 0L) {
            return 0;
        }
        if (increased > FOOD_LEVEL_MAX) {
            return FOOD_LEVEL_MAX;
        }
        return (int) increased;
    }

    public static float adjustSaturation(float currentSaturation, float vanillaGain, int newFoodLevel, FoodMode mode) {
        float gain = Math.max(0f, vanillaGain);
        float adjusted = switch (mode) {
            case DOUBLE -> gain * 2f;
            case HALF -> (float) Math.floor(gain / 2.0);
        };
        float saturation = currentSaturation + adjusted;
        if (saturation < 0f) {
            saturation = 0f;
        }
        float cap = Math.max(0, newFoodLevel);
        if (saturation > cap) {
            saturation = cap;
        }
        return saturation;
    }

    public static double scaleDamage(double damage, boolean attackerDealtUp, boolean victimBoss, boolean victimTakenUp) {
        double multiplier = 1.0;
        if (attackerDealtUp) {
            multiplier *= victimBoss ? DEALT_BOSS_MULTIPLIER : DEALT_MULTIPLIER;
        }
        if (victimTakenUp) {
            multiplier *= TAKEN_MULTIPLIER;
        }
        return damage * multiplier;
    }

    public static Motion slip(
            Motion velocity, boolean onGround, boolean flying, boolean gliding, boolean inWater, boolean falling) {
        if (velocity == null || !onGround || flying || gliding || inWater || falling) {
            return velocity;
        }
        double speed = Math.hypot(velocity.x(), velocity.z());
        if (speed < SLIP_MOVE_EPSILON || speed >= SLIP_CAP) {
            return velocity;
        }
        double nx = velocity.x() / speed;
        double nz = velocity.z() / speed;
        double x = velocity.x() + nx * SLIP_ADD;
        double z = velocity.z() + nz * SLIP_ADD;
        double next = Math.hypot(x, z);
        if (next > SLIP_CAP) {
            double scale = SLIP_CAP / next;
            x *= scale;
            z *= scale;
        }
        return new Motion(x, velocity.y(), z);
    }

    public static boolean headroomClear(double feetX, double feetY, double feetZ, BlockGrid grid) {
        if (grid == null) {
            return false;
        }
        double half = GROWN_WIDTH / 2.0;
        double minX = feetX - half;
        double maxX = feetX + half;
        double minY = feetY;
        double maxY = feetY + GROWN_HEIGHT;
        double minZ = feetZ - half;
        double maxZ = feetZ + half;
        int x0 = minIndex(minX);
        int x1 = maxIndex(minX, maxX);
        int y0 = minIndex(minY);
        int y1 = maxIndex(minY, maxY);
        int z0 = minIndex(minZ);
        int z1 = maxIndex(minZ, maxZ);
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    if (grid.blocked(x, y, z)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static long scaledFoodDelta(int delta, FoodMode mode) {
        return switch (mode) {
            case DOUBLE -> (long) delta + Math.min(delta, FOOD_DOUBLE_EXTRA_CAP);
            case HALF -> delta / 2L;
        };
    }

    private static int minIndex(double min) {
        return (int) Math.floor(min);
    }

    private static int maxIndex(double min, double max) {
        if (max <= min) {
            return (int) Math.floor(min);
        }
        return (int) Math.floor(Math.nextDown(max));
    }

    private Long endOf(UUID playerId, PotionKind kind) {
        EnumMap<PotionKind, Long> active = ends.get(playerId);
        if (active == null) {
            return null;
        }
        return active.get(kind);
    }

    private List<Expired> expirePlayer(UUID playerId, long nowMillis) {
        EnumMap<PotionKind, Long> active = ends.get(playerId);
        if (active == null || active.isEmpty()) {
            return List.of();
        }
        List<PotionKind> due = new ArrayList<>();
        for (Map.Entry<PotionKind, Long> entry : active.entrySet()) {
            if (entry.getValue() <= nowMillis) {
                due.add(entry.getKey());
            }
        }
        if (due.isEmpty()) {
            return List.of();
        }
        List<Expired> out = new ArrayList<>();
        for (PotionKind kind : due) {
            active.remove(kind);
            List<AmplifyMark> marks = List.of();
            if (kind == PotionKind.AMPLIFY) {
                Map<String, AmplifyMark> stored = amplify.remove(playerId);
                if (stored != null) {
                    marks = List.copyOf(stored.values());
                }
            }
            out.add(new Expired(playerId, kind, marks));
        }
        if (active.isEmpty()) {
            ends.remove(playerId);
        }
        return out;
    }
}
