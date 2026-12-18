package dev.fugu.potions;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strengths and durations for the 23 potions. Missing or out-of-range config values fall back to the
 * constants on {@link PotionLogic}.
 */
public final class PotionTuning {
    private final Map<PotionKind, Integer> seconds;
    private final double dealtMultiplier;
    private final double dealtBossMultiplier;
    private final double takenMultiplier;
    private final double lowGravityScalar;
    private final double highGravityScalar;
    private final double lowGravitySafeFall;
    private final double highGravityFallMultiplier;
    private final double shrinkScale;
    private final double growScale;
    private final double fovWideMultiplier;
    private final double fovNarrowMultiplier;
    private final int fovFadeTicks;
    private final double slipAdd;
    private final double slipCap;
    private final int foodDoubleExtraCap;
    private final double foodDoubleSaturationMultiplier;
    private final int foodHalfDivisor;
    private final int doubleXpExtraCap;
    private final double grownWidth;
    private final double grownHeight;
    private final Map<String, Integer> amplifyCaps;
    private final List<String> rejected;

    private PotionTuning(
            Map<PotionKind, Integer> seconds,
            double dealtMultiplier,
            double dealtBossMultiplier,
            double takenMultiplier,
            double lowGravityScalar,
            double highGravityScalar,
            double lowGravitySafeFall,
            double highGravityFallMultiplier,
            double shrinkScale,
            double growScale,
            double fovWideMultiplier,
            double fovNarrowMultiplier,
            int fovFadeTicks,
            double slipAdd,
            double slipCap,
            int foodDoubleExtraCap,
            double foodDoubleSaturationMultiplier,
            int foodHalfDivisor,
            int doubleXpExtraCap,
            double grownWidth,
            double grownHeight,
            Map<String, Integer> amplifyCaps,
            List<String> rejected) {
        this.seconds = Map.copyOf(seconds);
        this.dealtMultiplier = dealtMultiplier;
        this.dealtBossMultiplier = dealtBossMultiplier;
        this.takenMultiplier = takenMultiplier;
        this.lowGravityScalar = lowGravityScalar;
        this.highGravityScalar = highGravityScalar;
        this.lowGravitySafeFall = lowGravitySafeFall;
        this.highGravityFallMultiplier = highGravityFallMultiplier;
        this.shrinkScale = shrinkScale;
        this.growScale = growScale;
        this.fovWideMultiplier = fovWideMultiplier;
        this.fovNarrowMultiplier = fovNarrowMultiplier;
        this.fovFadeTicks = fovFadeTicks;
        this.slipAdd = slipAdd;
        this.slipCap = slipCap;
        this.foodDoubleExtraCap = foodDoubleExtraCap;
        this.foodDoubleSaturationMultiplier = foodDoubleSaturationMultiplier;
        this.foodHalfDivisor = foodHalfDivisor;
        this.doubleXpExtraCap = doubleXpExtraCap;
        this.grownWidth = grownWidth;
        this.grownHeight = grownHeight;
        this.amplifyCaps = Map.copyOf(amplifyCaps);
        this.rejected = List.copyOf(rejected);
    }

    public static PotionTuning defaults() {
        return Holder.DEFAULTS;
    }

    public static PotionTuning load(ConfigNumbers source) {
        ConfigNumbers in = source == null ? EmptyNumbers.INSTANCE : source;
        ArrayList<String> rejected = new ArrayList<>();
        LinkedHashMap<PotionKind, Integer> seconds = new LinkedHashMap<>();
        for (PotionKind kind : PotionKind.values()) {
            int fallback = PotionLogic.defaultDurationSeconds(kind);
            seconds.put(
                    kind,
                    whole(in, "kinds." + kind.id() + ".duration-seconds", fallback, 1, 86_400, rejected));
        }
        double dealt = real(in, "tuning.dealt-multiplier", PotionLogic.DEALT_MULTIPLIER, 0.0, 100.0, false, rejected);
        double boss = real(
                in, "tuning.dealt-boss-multiplier", PotionLogic.DEALT_BOSS_MULTIPLIER, 0.0, 100.0, false, rejected);
        double taken = real(in, "tuning.taken-multiplier", PotionLogic.TAKEN_MULTIPLIER, 0.0, 100.0, false, rejected);
        double lowG = real(in, "tuning.low-gravity-scalar", PotionLogic.LOW_GRAVITY_SCALAR, -1.0, 20.0, false, rejected);
        double highG = real(in, "tuning.high-gravity-scalar", PotionLogic.HIGH_GRAVITY_SCALAR, -1.0, 20.0, false, rejected);
        double safeFall = real(
                in, "tuning.low-gravity-safe-fall", PotionLogic.LOW_GRAVITY_SAFE_FALL, 0.0, 256.0, true, rejected);
        double fall = real(
                in,
                "tuning.high-gravity-fall-multiplier",
                PotionLogic.HIGH_GRAVITY_FALL_MULTIPLIER,
                1.0,
                100.0,
                true,
                rejected);
        double shrink = real(in, "tuning.shrink-scale", PotionLogic.SHRINK_SCALE, -1.0, 20.0, false, rejected);
        double grow = real(in, "tuning.grow-scale", PotionLogic.GROW_SCALE, -1.0, 20.0, false, rejected);
        double fovWide = real(in, "tuning.fov-wide-multiplier", PotionLogic.FOV_WIDE_MULTIPLIER, 0.6, 1.4, true, rejected);
        double fovNarrow = real(
                in, "tuning.fov-narrow-multiplier", PotionLogic.FOV_NARROW_MULTIPLIER, 0.6, 1.4, true, rejected);
        int fade = whole(in, "tuning.fov-fade-ticks", PotionLogic.FOV_FADE_TICKS, 0, 100, rejected);
        double slipCap = real(in, "tuning.slip-cap", PotionLogic.SLIP_CAP, 0.0, 1.0, false, rejected);
        double slipAdd = real(in, "tuning.slip-add", PotionLogic.SLIP_ADD, 0.0, slipCap, false, rejected);
        if (!(slipAdd > 0.0d && slipAdd < slipCap)) {
            if (in.contains("tuning.slip-add") && slipAdd != PotionLogic.SLIP_ADD) {
                reject(rejected, "tuning.slip-add");
            }
            slipAdd = PotionLogic.SLIP_ADD;
            if (!(slipAdd < slipCap)) {
                if (in.contains("tuning.slip-cap")) {
                    reject(rejected, "tuning.slip-cap");
                }
                slipCap = PotionLogic.SLIP_CAP;
            }
        }
        int foodCap = whole(in, "tuning.food-double-extra-cap", PotionLogic.FOOD_DOUBLE_EXTRA_CAP, 0, 20, rejected);
        double foodGain = real(
                in,
                "tuning.food-double-saturation-multiplier",
                PotionLogic.FOOD_DOUBLE_SATURATION,
                0.0,
                20.0,
                false,
                rejected);
        int foodHalf = whole(in, "tuning.food-half-divisor", PotionLogic.FOOD_HALF_DIVISOR, 1, 20, rejected);
        int xpCap = whole(in, "tuning.double-xp-extra-cap", PotionLogic.DOUBLE_XP_EXTRA_CAP, 0, 10_000, rejected);
        double width = real(in, "tuning.grown-width", PotionLogic.GROWN_WIDTH, 0.0, 16.0, false, rejected);
        double height = real(in, "tuning.grown-height", PotionLogic.GROWN_HEIGHT, 0.0, 16.0, false, rejected);
        LinkedHashMap<String, Integer> caps = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : PotionLogic.AMPLIFY_CAPS.entrySet()) {
            String shortId = entry.getKey().substring("minecraft:".length());
            caps.put(entry.getKey(), whole(in, "tuning.amplify-caps." + shortId, entry.getValue(), 0, 255, rejected));
        }
        for (String key : in.section("tuning.amplify-caps").keySet()) {
            if (!PotionLogic.AMPLIFY_CAPS.containsKey(effectId(key))) {
                reject(rejected, "tuning.amplify-caps." + key);
            }
        }
        return new PotionTuning(
                seconds,
                dealt,
                boss,
                taken,
                lowG,
                highG,
                safeFall,
                fall,
                shrink,
                grow,
                fovWide,
                fovNarrow,
                fade,
                slipAdd,
                slipCap,
                foodCap,
                foodGain,
                foodHalf,
                xpCap,
                width,
                height,
                caps,
                rejected);
    }

    public int durationSeconds(PotionKind kind) {
        return seconds.getOrDefault(kind, PotionLogic.defaultDurationSeconds(kind));
    }

    public long durationMillis(PotionKind kind) {
        return durationSeconds(kind) * 1_000L;
    }

    /** Companion hold window. Protocol accepts at most 600 seconds. */
    public int fovHoldTicks(PotionKind kind) {
        long ticks = durationSeconds(kind) * 20L;
        if (ticks > 12_000L) {
            return 12_000;
        }
        return (int) ticks;
    }

    public int fovFadeTicks() {
        return fovFadeTicks;
    }

    public double dealtMultiplier() {
        return dealtMultiplier;
    }

    public double dealtBossMultiplier() {
        return dealtBossMultiplier;
    }

    public double takenMultiplier() {
        return takenMultiplier;
    }

    public double lowGravityScalar() {
        return lowGravityScalar;
    }

    public double highGravityScalar() {
        return highGravityScalar;
    }

    public double lowGravitySafeFall() {
        return lowGravitySafeFall;
    }

    public double highGravityFallMultiplier() {
        return highGravityFallMultiplier;
    }

    public double shrinkScale() {
        return shrinkScale;
    }

    public double growScale() {
        return growScale;
    }

    public double fovMultiplier(PotionKind kind) {
        return switch (kind) {
            case FOV_WIDE -> fovWideMultiplier;
            case FOV_NARROW -> fovNarrowMultiplier;
            default -> 1.0d;
        };
    }

    public double slipAdd() {
        return slipAdd;
    }

    public double slipCap() {
        return slipCap;
    }

    public int foodDoubleExtraCap() {
        return foodDoubleExtraCap;
    }

    public double foodDoubleSaturationMultiplier() {
        return foodDoubleSaturationMultiplier;
    }

    public int foodHalfDivisor() {
        return foodHalfDivisor;
    }

    public int doubleXpExtraCap() {
        return doubleXpExtraCap;
    }

    public double grownWidth() {
        return grownWidth;
    }

    public double grownHeight() {
        return grownHeight;
    }

    public Integer amplifyCap(String effectKey) {
        if (effectKey == null) {
            return null;
        }
        return amplifyCaps.get(effectKey);
    }

    public Map<String, Integer> amplifyCaps() {
        return amplifyCaps;
    }

    public List<String> rejected() {
        return rejected;
    }

    public List<PotionLogic.ModifierSpec> modifiers(PotionKind kind) {
        return switch (kind) {
            case LOW_GRAVITY -> List.of(
                    new PotionLogic.ModifierSpec(
                            "low_gravity_gravity", "gravity", lowGravityScalar, PotionLogic.Operation.ADD_SCALAR),
                    new PotionLogic.ModifierSpec(
                            "low_gravity_safe_fall",
                            "safe_fall_distance",
                            lowGravitySafeFall,
                            PotionLogic.Operation.ADD_NUMBER));
            case HIGH_GRAVITY -> List.of(new PotionLogic.ModifierSpec(
                    "high_gravity_gravity", "gravity", highGravityScalar, PotionLogic.Operation.ADD_SCALAR));
            case SHRINK -> List.of(new PotionLogic.ModifierSpec(
                    "shrink_scale", "scale", shrinkScale, PotionLogic.Operation.ADD_NUMBER));
            case GROW -> List.of(
                    new PotionLogic.ModifierSpec("grow_scale", "scale", growScale, PotionLogic.Operation.ADD_NUMBER));
            case MOON_LEAP -> List.of(
                    new PotionLogic.ModifierSpec(
                            "moon_leap_jump", "jump_strength", PotionLogic.MOON_LEAP_JUMP, PotionLogic.Operation.ADD_NUMBER),
                    new PotionLogic.ModifierSpec(
                            "moon_leap_safe_fall",
                            "safe_fall_distance",
                            PotionLogic.MOON_LEAP_SAFE_FALL,
                            PotionLogic.Operation.ADD_NUMBER));
            case DASH_WIND -> List.of(
                    new PotionLogic.ModifierSpec(
                            "dash_wind_speed",
                            "movement_speed",
                            PotionLogic.DASH_WIND_SPEED,
                            PotionLogic.Operation.ADD_SCALAR),
                    new PotionLogic.ModifierSpec(
                            "dash_wind_step", "step_height", PotionLogic.DASH_WIND_STEP, PotionLogic.Operation.ADD_NUMBER));
            case RAINBOW_AURA -> List.of(
                    new PotionLogic.ModifierSpec(
                            "rainbow_aura_luck", "luck", PotionLogic.RAINBOW_AURA_LUCK, PotionLogic.Operation.ADD_NUMBER));
            case TITAN_REACH -> List.of(
                    new PotionLogic.ModifierSpec(
                            "titan_reach_block",
                            "block_interaction_range",
                            PotionLogic.TITAN_REACH_BLOCK,
                            PotionLogic.Operation.ADD_NUMBER));
            case AMPLIFY,
                    DEALT_UP,
                    TAKEN_UP,
                    FOOD_DOUBLE,
                    FOOD_HALF,
                    POOP_SMELL,
                    POOP_SLIP,
                    FOV_WIDE,
                    FOV_NARROW,
                    MAGNET,
                    ORE_SONAR,
                    DECOY_CLONE,
                    FEATHER_STEP,
                    DOUBLE_XP,
                    MYSTERY_BREW,
                    BOSS_SLAYER_GUARD,
                    BOSS_SLAYER_FOCUS,
                    BOSS_SLAYER_PURGE,
                    ABYSS_ELIXIR ->
                    List.of();
        };
    }

    /**
     * Numbers read from plugin config. A present value that is not a finite number is reported as
     * {@code null} so the loader can fall back to the code default.
     */
    public interface ConfigNumbers {
        boolean contains(String path);

        Double number(String path);

        Map<String, Double> section(String path);
    }

    private static int whole(
            ConfigNumbers source, String path, int fallback, int min, int max, List<String> rejected) {
        if (!source.contains(path)) {
            return fallback;
        }
        Double raw = source.number(path);
        if (raw == null || !isWhole(raw) || raw < min || raw > max) {
            reject(rejected, path);
            return fallback;
        }
        return raw.intValue();
    }

    /**
     * @param minInclusive when false, {@code min} itself is rejected ({@code value > min})
     */
    private static double real(
            ConfigNumbers source,
            String path,
            double fallback,
            double min,
            double max,
            boolean minInclusive,
            List<String> rejected) {
        if (!source.contains(path)) {
            return fallback;
        }
        Double raw = source.number(path);
        boolean low = raw != null && (minInclusive ? raw >= min : raw > min);
        if (raw == null || !low || raw > max) {
            reject(rejected, path);
            return fallback;
        }
        return raw;
    }

    private static void reject(List<String> rejected, String path) {
        if (!rejected.contains(path)) {
            rejected.add(path);
        }
    }

    private static boolean isWhole(double value) {
        return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE && value == Math.rint(value);
    }

    private static String effectId(String raw) {
        String key = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (key.startsWith("minecraft:")) {
            return key;
        }
        return "minecraft:" + key;
    }

    private static final class Holder {
        private static final PotionTuning DEFAULTS = load(EmptyNumbers.INSTANCE);
    }

    private enum EmptyNumbers implements ConfigNumbers {
        INSTANCE;

        @Override
        public boolean contains(String path) {
            return false;
        }

        @Override
        public Double number(String path) {
            return null;
        }

        @Override
        public Map<String, Double> section(String path) {
            return Map.of();
        }
    }
}
