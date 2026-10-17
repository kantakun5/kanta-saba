package dev.fugu.gacha;

/**
 * Shared daily casino cap. Cash floor is {@code minCoins}; jobs gross can raise it.
 * Per-bet max is a separate check and stays in front of this cap.
 */
final class CasinoDailyLimits {
    enum StakeCheck {
        OK,
        PER_BET,
        DAILY
    }

    private CasinoDailyLimits() {}

    static long limitMinor(long minCoins, int scale, double jobsRatio, long grossMinor) {
        return Math.max(floorMinor(minCoins, scale), jobsAllowanceMinor(grossMinor, jobsRatio));
    }

    static long floorMinor(long minCoins, int scale) {
        if (minCoins <= 0L) {
            return 0L;
        }
        long unit = pow10(scale);
        if (minCoins > Long.MAX_VALUE / unit) {
            return Long.MAX_VALUE;
        }
        return minCoins * unit;
    }

    static long jobsAllowanceMinor(long grossMinor, double jobsRatio) {
        if (grossMinor <= 0L || !(jobsRatio > 0.0) || Double.isNaN(jobsRatio) || Double.isInfinite(jobsRatio)) {
            return 0L;
        }
        double scaled = grossMinor * jobsRatio;
        if (scaled >= Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        long allowance = Math.round(scaled);
        return Math.max(0L, allowance);
    }

    /** Per-bet max wins over the daily cap so a too-large single bet keeps its old message. */
    static StakeCheck classify(long stakeMinor, long perBetMaxMinor, long remainingMinor) {
        if (stakeMinor > perBetMaxMinor) {
            return StakeCheck.PER_BET;
        }
        if (stakeMinor > remainingMinor) {
            return StakeCheck.DAILY;
        }
        return StakeCheck.OK;
    }

    static String overLimitMessage(long remainingMinor, int scale) {
        return "今日の賭け上限を超えています。残り "
                + BlackjackMath.formatMinor(Math.max(0L, remainingMinor), scale)
                + "。仕事で稼ぐと増えます";
    }

    private static long pow10(int scale) {
        if (scale < 0 || scale > 9) {
            throw new IllegalArgumentException("scale");
        }
        long unit = 1L;
        for (int i = 0; i < scale; i++) {
            unit *= 10L;
        }
        return unit;
    }
}
