package dev.fugu.proposal.worker;

/**
 * Saturating arithmetic for holdings and quantity counts. Raw {@code long} addition can wrap to a
 * negative value when a count is at or near {@link Long#MAX_VALUE}; these helpers clamp instead.
 * Normal (non-overflowing) values are unchanged, and every result is non-negative.
 */
final class SaturatingMath {

    private SaturatingMath() {}

    /**
     * {@code a + b} with negative inputs treated as 0. Saturates at {@link Long#MAX_VALUE}
     * instead of wrapping. The result is always {@code >= 0}.
     */
    static long saturatedAdd(long a, long b) {
        long x = a < 0 ? 0 : a;
        long y = b < 0 ? 0 : b;
        if (x > Long.MAX_VALUE - y) {
            return Long.MAX_VALUE;
        }
        return x + y;
    }

    /**
     * Clamp {@code v} into {@code [0, Integer.MAX_VALUE]}. Non-finite values (NaN/Infinity) and
     * negative values become 0; values above {@link Integer#MAX_VALUE} become {@code
     * Integer.MAX_VALUE}. Fractional parts truncate toward zero, matching a direct {@code (int)}
     * cast for ordinary values.
     */
    static int clampToNonNegativeInt(double v) {
        if (!Double.isFinite(v) || v <= 0) {
            return 0;
        }
        if (v > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) v;
    }

    /**
     * Clamp {@code v} into {@code [0, Long.MAX_VALUE]}. Non-finite values (NaN/Infinity) and
     * negative values become 0; values above {@link Long#MAX_VALUE} become {@code
     * Long.MAX_VALUE}. Note {@code (double) Long.MAX_VALUE} rounds up to 2^63, so the boundary is
     * checked with {@code >=} that value: any double at or above 2^63 saturates to {@code
     * Long.MAX_VALUE} rather than relying on cast overflow. Fractional parts truncate toward zero,
     * matching a direct {@code (long)} cast for ordinary values.
     */
    static long clampToNonNegativeLong(double v) {
        if (!Double.isFinite(v) || v <= 0) {
            return 0;
        }
        if (v >= (double) Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        return (long) v;
    }
}
