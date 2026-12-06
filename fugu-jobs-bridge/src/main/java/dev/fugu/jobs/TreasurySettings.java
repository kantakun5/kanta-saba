package dev.fugu.jobs;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Treasury visibility and zero-inflation redemption defaults (B-180, Option 1-C). */
public final class TreasurySettings {
    public enum AutoMode {
        BOOST("boost", "国庫ブースト"),
        DIVIDEND("dividend", "オンライン配当");

        private final String key;
        private final String label;

        AutoMode(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public String key() {
            return key;
        }

        public String label() {
            return label;
        }

        public static AutoMode parse(String raw, AutoMode fallback) {
            if (raw == null || raw.isBlank()) {
                return fallback;
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            if ("dividend".equals(norm) || "配当".equals(norm)) {
                return DIVIDEND;
            }
            if ("boost".equals(norm) || "ブースト".equals(norm)) {
                return BOOST;
            }
            return fallback;
        }
    }

    public record Loaded(TreasurySettings settings, List<String> warnings) {}

    public static final long DEFAULT_GOAL_MAJOR = 100_000L;
    public static final long DEFAULT_BOOST_BUDGET_MAJOR = 20_000L;
    public static final int DEFAULT_BOOST_BONUS_BPS = 2_500; // +25%
    public static final int DEFAULT_BOOST_DURATION_MINUTES = 60;
    public static final int DEFAULT_MAX_BOOST_BONUS_BPS = 10_000; // +100%
    public static final int DEFAULT_MAX_BOOST_DURATION_MINUTES = 180;
    public static final long DEFAULT_DIVIDEND_MAJOR = 10_000L;
    public static final long DEFAULT_AUTO_THRESHOLD_MAJOR = 100_000L;
    public static final int DEFAULT_AUTO_COOLDOWN_MINUTES = 180;

    private final int scale;
    private final long goalMinor;
    private final long defaultBoostBudgetMinor;
    private final int defaultBoostBonusBps;
    private final int defaultBoostDurationMinutes;
    private final int maxBoostBonusBps;
    private final int maxBoostDurationMinutes;
    private final long defaultDividendMinor;
    private final boolean autoEnabled;
    private final AutoMode autoMode;
    private final long autoThresholdMinor;
    private final int autoCooldownMinutes;

    private TreasurySettings(
            int scale,
            long goalMinor,
            long defaultBoostBudgetMinor,
            int defaultBoostBonusBps,
            int defaultBoostDurationMinutes,
            int maxBoostBonusBps,
            int maxBoostDurationMinutes,
            long defaultDividendMinor,
            boolean autoEnabled,
            AutoMode autoMode,
            long autoThresholdMinor,
            int autoCooldownMinutes) {
        this.scale = scale;
        this.goalMinor = goalMinor;
        this.defaultBoostBudgetMinor = defaultBoostBudgetMinor;
        this.defaultBoostBonusBps = defaultBoostBonusBps;
        this.defaultBoostDurationMinutes = defaultBoostDurationMinutes;
        this.maxBoostBonusBps = maxBoostBonusBps;
        this.maxBoostDurationMinutes = maxBoostDurationMinutes;
        this.defaultDividendMinor = defaultDividendMinor;
        this.autoEnabled = autoEnabled;
        this.autoMode = autoMode;
        this.autoThresholdMinor = autoThresholdMinor;
        this.autoCooldownMinutes = autoCooldownMinutes;
    }

    public static TreasurySettings defaults(int scale) {
        return parse(
                        scale,
                        DEFAULT_GOAL_MAJOR,
                        DEFAULT_BOOST_BUDGET_MAJOR,
                        DEFAULT_BOOST_BONUS_BPS,
                        DEFAULT_BOOST_DURATION_MINUTES,
                        DEFAULT_MAX_BOOST_BONUS_BPS,
                        DEFAULT_MAX_BOOST_DURATION_MINUTES,
                        DEFAULT_DIVIDEND_MAJOR,
                        false,
                        AutoMode.BOOST.key(),
                        DEFAULT_AUTO_THRESHOLD_MAJOR,
                        DEFAULT_AUTO_COOLDOWN_MINUTES)
                .settings();
    }

    public static Loaded parse(
            int scale,
            long goalMajor,
            long defaultBoostBudgetMajor,
            int defaultBoostBonusBps,
            int defaultBoostDurationMinutes,
            int maxBoostBonusBps,
            int maxBoostDurationMinutes,
            long defaultDividendMajor,
            boolean autoEnabled,
            String autoModeRaw,
            long autoThresholdMajor,
            int autoCooldownMinutes) {
        List<String> warnings = new ArrayList<>();
        int safeScale = (scale >= 0 && scale <= 9) ? scale : 2;
        long unit = JobsBracketTax.minorPerMajor(safeScale);

        long goal = toPositiveMinor(goalMajor, DEFAULT_GOAL_MAJOR, unit, "treasury.goal-major", warnings);
        long boostBudget =
                toPositiveMinor(
                        defaultBoostBudgetMajor,
                        DEFAULT_BOOST_BUDGET_MAJOR,
                        unit,
                        "treasury.default-boost-budget-major",
                        warnings);
        int maxBps = maxBoostBonusBps;
        if (maxBps < 100 || maxBps > 50_000) {
            warnings.add("treasury.max-boost-bonus-bps out of range; using " + DEFAULT_MAX_BOOST_BONUS_BPS);
            maxBps = DEFAULT_MAX_BOOST_BONUS_BPS;
        }
        int boostBps = defaultBoostBonusBps;
        if (boostBps < 100 || boostBps > maxBps) {
            warnings.add("treasury.default-boost-bonus-bps out of range; using " + Math.min(DEFAULT_BOOST_BONUS_BPS, maxBps));
            boostBps = Math.min(DEFAULT_BOOST_BONUS_BPS, maxBps);
        }
        int maxMin = maxBoostDurationMinutes;
        if (maxMin < 1 || maxMin > 1440) {
            warnings.add("treasury.max-boost-duration-minutes out of range; using " + DEFAULT_MAX_BOOST_DURATION_MINUTES);
            maxMin = DEFAULT_MAX_BOOST_DURATION_MINUTES;
        }
        int boostMin = defaultBoostDurationMinutes;
        if (boostMin < 1 || boostMin > maxMin) {
            warnings.add("treasury.default-boost-duration-minutes out of range; using " + Math.min(DEFAULT_BOOST_DURATION_MINUTES, maxMin));
            boostMin = Math.min(DEFAULT_BOOST_DURATION_MINUTES, maxMin);
        }
        long divDefault =
                toPositiveMinor(
                        defaultDividendMajor,
                        DEFAULT_DIVIDEND_MAJOR,
                        unit,
                        "treasury.default-dividend-major",
                        warnings);
        AutoMode mode = AutoMode.parse(autoModeRaw, null);
        if (mode == null) {
            warnings.add("treasury.auto-trigger.mode invalid; using boost");
            mode = AutoMode.BOOST;
        }
        long autoThreshold =
                toPositiveMinor(
                        autoThresholdMajor,
                        DEFAULT_AUTO_THRESHOLD_MAJOR,
                        unit,
                        "treasury.auto-trigger.threshold-major",
                        warnings);
        int cooldown = autoCooldownMinutes;
        if (cooldown < 5 || cooldown > 10_080) {
            warnings.add("treasury.auto-trigger.cooldown-minutes out of range; using " + DEFAULT_AUTO_COOLDOWN_MINUTES);
            cooldown = DEFAULT_AUTO_COOLDOWN_MINUTES;
        }

        return new Loaded(
                new TreasurySettings(
                        safeScale,
                        goal,
                        boostBudget,
                        boostBps,
                        boostMin,
                        maxBps,
                        maxMin,
                        divDefault,
                        autoEnabled,
                        mode,
                        autoThreshold,
                        cooldown),
                List.copyOf(warnings));
    }

    private static long toPositiveMinor(
            long major, long fallbackMajor, long unit, String field, List<String> warnings) {
        if (major <= 0L) {
            warnings.add(field + " must be positive; using " + fallbackMajor);
            return Math.multiplyExact(fallbackMajor, unit);
        }
        try {
            return Math.multiplyExact(major, unit);
        } catch (ArithmeticException ex) {
            warnings.add(field + " overflowed; using " + fallbackMajor);
            return Math.multiplyExact(fallbackMajor, unit);
        }
    }

    public int scale() {
        return scale;
    }

    public long goalMinor() {
        return goalMinor;
    }

    public long defaultBoostBudgetMinor() {
        return defaultBoostBudgetMinor;
    }

    public int defaultBoostBonusBps() {
        return defaultBoostBonusBps;
    }

    public int defaultBoostDurationMinutes() {
        return defaultBoostDurationMinutes;
    }

    public int maxBoostBonusBps() {
        return maxBoostBonusBps;
    }

    public int maxBoostDurationMinutes() {
        return maxBoostDurationMinutes;
    }

    public long defaultDividendMinor() {
        return defaultDividendMinor;
    }

    public boolean autoEnabled() {
        return autoEnabled;
    }

    public AutoMode autoMode() {
        return autoMode;
    }

    public long autoThresholdMinor() {
        return autoThresholdMinor;
    }

    public int autoCooldownMinutes() {
        return autoCooldownMinutes;
    }
}
