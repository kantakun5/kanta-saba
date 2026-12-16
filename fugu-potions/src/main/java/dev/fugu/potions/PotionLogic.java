package dev.fugu.potions;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

public final class PotionLogic {
    public static final int FOOD_LEVEL_MAX = 20;
    public static final int FOOD_DOUBLE_EXTRA_CAP = 8;
    public static final double FOOD_DOUBLE_SATURATION = 2.0;
    public static final int FOOD_HALF_DIVISOR = 2;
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
    /** Fall damage multiplier while high gravity is active. Low gravity keeps the safe-fall bonus. */
    public static final double HIGH_GRAVITY_FALL_MULTIPLIER = 1.8;
    public static final double SHRINK_SCALE = -0.5;
    public static final double GROW_SCALE = 0.5;
    public static final int DOUBLE_XP_EXTRA_CAP = 50;
    public static final double MOON_LEAP_JUMP = 0.26;
    public static final double MOON_LEAP_SAFE_FALL = 12.0;
    public static final double DASH_WIND_SPEED = 0.25;
    public static final double DASH_WIND_STEP = 0.4;
    public static final double RAINBOW_AURA_LUCK = 1.0;
    public static final double TITAN_REACH_BLOCK = 2.5;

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

    private final PotionTuning tuning;
    private final Map<UUID, EnumMap<PotionKind, Long>> ends = new LinkedHashMap<>();
    private final Map<UUID, Map<String, AmplifyMark>> amplify = new LinkedHashMap<>();

    public PotionLogic() {
        this(PotionTuning.defaults());
    }

    public PotionLogic(PotionTuning tuning) {
        this.tuning = tuning == null ? PotionTuning.defaults() : tuning;
    }

    public static int defaultDurationSeconds(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY, LOW_GRAVITY, HIGH_GRAVITY, MAGNET, MOON_LEAP, TITAN_REACH -> 60;
            case SHRINK, GROW, POOP_SMELL, FOV_WIDE, FOV_NARROW, ORE_SONAR, DASH_WIND, FEATHER_STEP, MYSTERY_BREW -> 45;
            case DEALT_UP, TAKEN_UP, POOP_SLIP, DECOY_CLONE -> 30;
            case FOOD_DOUBLE, FOOD_HALF, RAINBOW_AURA, DOUBLE_XP -> 90;
            case BOSS_SLAYER_GUARD, BOSS_SLAYER_FOCUS, BOSS_SLAYER_PURGE, ABYSS_ELIXIR -> 300;
        };
    }

    public static int concentratedDurationSeconds(int baseSeconds) {
        return Math.max(1, (int) Math.round(Math.max(0, baseSeconds) * 1.3d));
    }

    public static long durationMillis(PotionKind kind) {
        return PotionTuning.defaults().durationMillis(kind);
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
            case AMPLIFY,
                    POOP_SMELL,
                    POOP_SLIP,
                    MAGNET,
                    ORE_SONAR,
                    MOON_LEAP,
                    DASH_WIND,
                    DECOY_CLONE,
                    RAINBOW_AURA,
                    TITAN_REACH,
                    FEATHER_STEP,
                    DOUBLE_XP,
                    MYSTERY_BREW,
                    BOSS_SLAYER_GUARD,
                    BOSS_SLAYER_FOCUS,
                    BOSS_SLAYER_PURGE,
                    ABYSS_ELIXIR -> null;
        };
    }

    public static List<ModifierSpec> modifiers(PotionKind kind) {
        return PotionTuning.defaults().modifiers(kind);
    }

    public static List<String> allModifierKeys() {
        return List.of(
                "low_gravity_gravity",
                "low_gravity_safe_fall",
                "high_gravity_gravity",
                "shrink_scale",
                "grow_scale",
                "moon_leap_jump",
                "moon_leap_safe_fall",
                "dash_wind_speed",
                "dash_wind_step",
                "rainbow_aura_luck",
                "titan_reach_block");
    }

    public static boolean fov(PotionKind kind) {
        return kind == PotionKind.FOV_WIDE || kind == PotionKind.FOV_NARROW;
    }

    public static double fovMultiplier(PotionKind kind) {
        return PotionTuning.defaults().fovMultiplier(kind);
    }

    public boolean has(UUID playerId, PotionKind kind, long nowMillis) {
        Long end = endOf(playerId, kind);
        return end != null && end > nowMillis;
    }

    public DrinkResult drink(UUID playerId, PotionKind kind, long nowMillis) {
        return drink(playerId, kind, nowMillis, tuning.durationMillis(kind));
    }

    public DrinkResult drink(UUID playerId, PotionKind kind, long nowMillis, long durationMillis) {
        List<Expired> expired = expirePlayer(playerId, nowMillis);
        EnumMap<PotionKind, Long> active = ends.computeIfAbsent(playerId, id -> new EnumMap<>(PotionKind.class));
        long effectiveDuration = durationMillis > 0L ? durationMillis : tuning.durationMillis(kind);
        long end = nowMillis + effectiveDuration;
        Long existing = active.get(kind);
        if (existing != null && existing > nowMillis) {
            active.put(kind, end);
            return new DrinkResult(kind, true, null, expired, false);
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

    public Map<PotionKind, Long> activeRemainingMillis(UUID playerId, long nowMillis) {
        if (playerId == null) {
            return Map.of();
        }
        EnumMap<PotionKind, Long> active = ends.get(playerId);
        if (active == null || active.isEmpty()) {
            return Map.of();
        }
        EnumMap<PotionKind, Long> out = new EnumMap<>(PotionKind.class);
        for (Map.Entry<PotionKind, Long> entry : active.entrySet()) {
            Long end = entry.getValue();
            if (end != null && end > nowMillis) {
                out.put(entry.getKey(), end - nowMillis);
            }
        }
        return out.isEmpty() ? Map.of() : Collections.unmodifiableMap(out);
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

    /** A second cup while amplify is already active only extends the timer. */
    public static boolean amplifyDrinkAllowed(boolean alreadyActive, boolean anyEffectCanRise) {
        return alreadyActive || anyEffectCanRise;
    }

    public static List<AmplifyChange> planAmplify(List<EffectView> effects) {
        return planAmplify(effects, PotionTuning.defaults());
    }

    public static List<AmplifyChange> planAmplify(List<EffectView> effects, PotionTuning tuning) {
        if (effects == null || effects.isEmpty()) {
            return List.of();
        }
        PotionTuning use = tuning == null ? PotionTuning.defaults() : tuning;
        ArrayList<AmplifyChange> out = new ArrayList<>();
        for (EffectView effect : effects) {
            if (effect == null || effect.infinite() || effect.durationTicks() < 0) {
                continue;
            }
            Integer cap = use.amplifyCap(effect.effectKey());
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
        return adjustFoodLevel(currentFood, proposedFood, mode, PotionTuning.defaults());
    }

    public static Integer adjustFoodLevel(int currentFood, int proposedFood, FoodMode mode, PotionTuning tuning) {
        int delta = proposedFood - currentFood;
        if (delta <= 0 || mode == null) {
            return null;
        }
        long increased = (long) currentFood + scaledFoodDelta(delta, mode, tuning);
        if (increased < 0L) {
            return 0;
        }
        if (increased > FOOD_LEVEL_MAX) {
            return FOOD_LEVEL_MAX;
        }
        return (int) increased;
    }

    public static float adjustSaturation(float currentSaturation, float vanillaGain, int newFoodLevel, FoodMode mode) {
        return adjustSaturation(currentSaturation, vanillaGain, newFoodLevel, mode, PotionTuning.defaults());
    }

    public static float adjustSaturation(
            float currentSaturation, float vanillaGain, int newFoodLevel, FoodMode mode, PotionTuning tuning) {
        PotionTuning use = tuning == null ? PotionTuning.defaults() : tuning;
        float gain = Math.max(0f, vanillaGain);
        float adjusted = switch (mode) {
            case DOUBLE -> gain * (float) use.foodDoubleSaturationMultiplier();
            case HALF -> (float) Math.floor(gain / (double) use.foodHalfDivisor());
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
        return scaleDamage(damage, attackerDealtUp, victimBoss, victimTakenUp, PotionTuning.defaults());
    }

    public static double scaleDamage(
            double damage, boolean attackerDealtUp, boolean victimBoss, boolean victimTakenUp, PotionTuning tuning) {
        PotionTuning use = tuning == null ? PotionTuning.defaults() : tuning;
        double multiplier = 1.0;
        if (attackerDealtUp) {
            multiplier *= victimBoss ? use.dealtBossMultiplier() : use.dealtMultiplier();
        }
        if (victimTakenUp) {
            multiplier *= use.takenMultiplier();
        }
        return damage * multiplier;
    }

    /** High gravity multiplies fall damage. Other causes, and low gravity, are unchanged. */
    public static double scaleFallDamage(double damage, boolean highGravity) {
        return scaleFallDamage(damage, highGravity, PotionTuning.defaults());
    }

    public static double scaleFallDamage(double damage, boolean highGravity, PotionTuning tuning) {
        if (!highGravity || !Double.isFinite(damage) || damage <= 0.0d) {
            return damage;
        }
        PotionTuning use = tuning == null ? PotionTuning.defaults() : tuning;
        return damage * use.highGravityFallMultiplier();
    }

    public static Motion slip(
            Motion velocity, boolean onGround, boolean flying, boolean gliding, boolean inWater, boolean falling) {
        return slip(velocity, onGround, flying, gliding, inWater, falling, PotionTuning.defaults());
    }

    public static Motion slip(
            Motion velocity,
            boolean onGround,
            boolean flying,
            boolean gliding,
            boolean inWater,
            boolean falling,
            PotionTuning tuning) {
        if (velocity == null || !onGround || flying || gliding || inWater || falling) {
            return velocity;
        }
        PotionTuning use = tuning == null ? PotionTuning.defaults() : tuning;
        double speed = Math.hypot(velocity.x(), velocity.z());
        if (speed < SLIP_MOVE_EPSILON || speed >= use.slipCap()) {
            return velocity;
        }
        double nx = velocity.x() / speed;
        double nz = velocity.z() / speed;
        double x = velocity.x() + nx * use.slipAdd();
        double z = velocity.z() + nz * use.slipAdd();
        double next = Math.hypot(x, z);
        if (next > use.slipCap()) {
            double scale = use.slipCap() / next;
            x *= scale;
            z *= scale;
        }
        return new Motion(x, velocity.y(), z);
    }

    public static boolean headroomClear(double feetX, double feetY, double feetZ, BlockGrid grid) {
        return headroomClear(feetX, feetY, feetZ, grid, PotionTuning.defaults());
    }

    public static boolean headroomClear(
            double feetX, double feetY, double feetZ, BlockGrid grid, PotionTuning tuning) {
        if (grid == null) {
            return false;
        }
        PotionTuning use = tuning == null ? PotionTuning.defaults() : tuning;
        double half = use.grownWidth() / 2.0;
        double minX = feetX - half;
        double maxX = feetX + half;
        double minY = feetY;
        double maxY = feetY + use.grownHeight();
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

    public static int scaleXp(int rawXp) {
        return scaleXp(rawXp, PotionTuning.defaults());
    }

    public static int scaleXp(int rawXp, PotionTuning tuning) {
        if (rawXp <= 0) {
            return rawXp;
        }
        PotionTuning use = tuning == null ? PotionTuning.defaults() : tuning;
        int cap = Math.max(0, use.doubleXpExtraCap());
        long scaled = ((long) rawXp * 3L + 1L) / 2L;
        long extra = Math.min(cap, scaled - (long) rawXp);
        return (int) Math.min(Integer.MAX_VALUE, (long) rawXp + extra);
    }

    public static List<PotionKind> pickMysteryPair(List<PotionKind> candidates, RandomGenerator rng) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<PotionKind> unique = new LinkedHashSet<>();
        for (PotionKind candidate : candidates) {
            // 禁断の闇鍋は従来 22 種から選ぶ。王殺し霊薬は闇鍋の対象外（既存仕様を不変に保つ）。
            if (candidate != null && candidate != PotionKind.MYSTERY_BREW && !candidate.isBossPrep()) {
                unique.add(candidate);
            }
        }
        if (unique.isEmpty()) {
            return List.of();
        }
        List<PotionKind> pool = new ArrayList<>(unique);
        if (pool.size() == 1) {
            return List.of(pool.get(0));
        }
        RandomGenerator random = rng == null ? ThreadLocalRandom.current() : rng;
        int firstIdx = random.nextInt(pool.size());
        PotionKind first = pool.remove(firstIdx);
        int secondIdx = random.nextInt(pool.size());
        PotionKind second = pool.get(secondIdx);
        return List.of(first, second);
    }

    private static long scaledFoodDelta(int delta, FoodMode mode, PotionTuning tuning) {
        PotionTuning use = tuning == null ? PotionTuning.defaults() : tuning;
        return switch (mode) {
            case DOUBLE -> (long) delta + Math.min(delta, use.foodDoubleExtraCap());
            case HALF -> delta / (long) use.foodHalfDivisor();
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
