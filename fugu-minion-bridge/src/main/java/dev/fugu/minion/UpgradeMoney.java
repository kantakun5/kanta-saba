package dev.fugu.minion;

import java.util.OptionalLong;

/** Frozen AxMinions upgrade money schedule (B-302 §3.1.4/R5-A3): Lv2..10 major amounts, strict match. */
final class UpgradeMoney {
    private UpgradeMoney() {}

    static final double[] SCHEDULE_MAJOR = {
        1_000.0, 3_000.0, 10_000.0, 20_000.0, 50_000.0, 150_000.0, 500_000.0, 1_000_000.0, 5_000_000.0
    };

    static final String[] EXPECTED_TYPE_IDS = {
        "miner", "lumber", "farmer", "fisher", "crafter", "collector", "slayer"
    };

    static double expectedForLevel(int level) {
        if (level < 2 || level > 10) {
            throw new IllegalArgumentException("level must be 2..10: " + level);
        }
        return SCHEDULE_MAJOR[level - 2];
    }

    /** Strict equality of all nine effective values (Lv2..10) against the frozen schedule. */
    static boolean matchesSchedule(double[] valuesLv2to10) {
        if (valuesLv2to10 == null || valuesLv2to10.length != 9) {
            return false;
        }
        for (int i = 0; i < 9; i++) {
            double v = valuesLv2to10[i];
            if (!Double.isFinite(v) || v != SCHEDULE_MAJOR[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Exact major→minor conversion. Rejects negative/non-integral amounts, scales outside 0..9 and
     * overflow (fail-closed, never rounded).
     */
    static OptionalLong majorToMinor(double major, int scale) {
        if (scale < 0 || scale > 9 || !Double.isFinite(major) || major < 0.0) {
            return OptionalLong.empty();
        }
        if (major != Math.rint(major)) {
            return OptionalLong.empty();
        }
        long multiplier = 1L;
        for (int i = 0; i < scale; i++) {
            multiplier *= 10L;
        }
        try {
            long whole = (long) major;
            if ((double) whole != major) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(Math.multiplyExact(whole, multiplier));
        } catch (ArithmeticException ex) {
            return OptionalLong.empty();
        }
    }
}
