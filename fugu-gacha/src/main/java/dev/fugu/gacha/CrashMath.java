package dev.fugu.gacha;

import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Pure math for Fugu Casino Crash (Rocket Multiplier).
 *
 * <p>House edge = 3% (97% RTP), capped at 50.00x ({@code 5000} bps where {@code 100} = {@code 1.00x}).
 * Growth curve: {@code mult(t) = exp(GROWTH_RATE * tSeconds)} so 2.00x arrives at ~10.2s, 5.00x at
 * ~23.7s, and 10.00x at ~33.9s for high-tension gameplay.
 */
public final class CrashMath {
    /** Multiplier basis points: 100 = 1.00x, 250 = 2.50x, 5000 = 50.00x. */
    public static final int MIN_MULT_BPS = 100;
    public static final int MAX_MULT_BPS = 5000;
    public static final double RTP = 0.97;
    public static final double GROWTH_RATE_PER_SEC = 0.068;
    public static final int[] AUTO_CASHOUT_PRESETS_BPS = {0, 150, 200, 300, 500, 1000};
    public static final int MINI_JACKPOT_THRESHOLD_BPS = 1000; // 10.00x+

    private CrashMath() {}

    public static int rollCrashPointBps() {
        return rollCrashPointBps(ThreadLocalRandom.current());
    }

    /**
     * Provably-fair heavy-tailed crash point with ~3% instant 1.00x bust and 97% RTP:
     * {@code raw = 0.97 / (1 - u)} floored to 0.01x steps, clamped to {@code [1.00x, 50.00x]}.
     */
    public static int rollCrashPointBps(Random rng) {
        double u = rng.nextDouble(); // [0.0, 1.0)
        return crashPointFromUniform(u);
    }

    static int crashPointFromUniform(double u) {
        double clamped = Math.max(0.0, Math.min(0.999999999, u));
        double raw = RTP / (1.0 - clamped);
        if (raw < 1.0) {
            return MIN_MULT_BPS;
        }
        int bps = (int) Math.floor(raw * 100.0);
        return Math.max(MIN_MULT_BPS, Math.min(MAX_MULT_BPS, bps));
    }

    /** Multiplier at elapsed flight milliseconds (strictly monotonic, clamped to MAX_MULT_BPS). */
    public static int multiplierBpsAt(long elapsedMs) {
        if (elapsedMs <= 0L) {
            return MIN_MULT_BPS;
        }
        double secs = elapsedMs / 1000.0;
        double mult = Math.exp(GROWTH_RATE_PER_SEC * secs);
        int bps = (int) Math.floor(mult * 100.0);
        return Math.max(MIN_MULT_BPS, Math.min(MAX_MULT_BPS, bps));
    }

    /** Total payout (including original stake) for cashing out at {@code multBps}. */
    public static long payoutMinor(long stakeMinor, int multBps) {
        if (stakeMinor <= 0L || multBps < MIN_MULT_BPS) {
            return 0L;
        }
        int clamped = Math.min(MAX_MULT_BPS, multBps);
        return Math.floorDiv(Math.multiplyExact(stakeMinor, clamped), 100L);
    }

    /** Net profit above original stake (transfer amount from treasury on win). */
    public static long profitMinor(long stakeMinor, int multBps) {
        long total = payoutMinor(stakeMinor, multBps);
        return Math.max(0L, total - stakeMinor);
    }

    public static int normalizeAutoCashoutBps(int requestedBps) {
        if (requestedBps <= 0) {
            return 0;
        }
        return Math.max(110, Math.min(MAX_MULT_BPS, requestedBps));
    }

    public static String formatMult(int multBps) {
        int safe = Math.max(0, multBps);
        return String.format(Locale.ROOT, "%d.%02dx", safe / 100, safe % 100);
    }
}
