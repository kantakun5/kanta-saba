package dev.fugu.market;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/** Integer prices. Ledger rates are never doubles. Index 10_000 is 1.0000 of the anchor. */
public final class MarketMath {
    public static final int INDEX_SCALE = 10_000;
    public static final int UNIT_SCALE = 10_000;
    public static final int RATE_DIGITS = 4;
    public static final long MINOR_PER_COIN = 100L;
    public static final int DEFAULT_FEE_BPS = 50;
    public static final long MIN_FX_SCALED = 10_000L;
    public static final long MAX_FX_SCALED = 100_000_000L;
    /** EUR/USD sanity bounds: 0.5000 .. 5.0000 (handles parity dips safely). */
    public static final long EURUSD_MIN_FX_SCALED = 5_000L;
    public static final long EURUSD_MAX_FX_SCALED = 50_000L;

    private MarketMath() {}

    public static long coinsToMinor(long coins) {
        if (coins <= 0) {
            throw new IllegalArgumentException("coins");
        }
        return Math.multiplyExact(coins, MINOR_PER_COIN);
    }

    public static long feeMinor(long notionalMinor, int feeBps) {
        if (notionalMinor <= 0 || feeBps <= 0) {
            return 0L;
        }
        long fee = Math.multiplyExact(notionalMinor, feeBps) / 10_000L;
        return Math.max(1L, fee);
    }

    /** One unit, in minor, at this index. Truncates. */
    public static long unitMinor(long baseUnitMinor, long index) {
        if (baseUnitMinor <= 0 || index <= 0) {
            return 0L;
        }
        return Math.multiplyExact(baseUnitMinor, index) / INDEX_SCALE;
    }

    public static long unitsForCost(long costMinor, long unitPriceMinor) {
        if (costMinor <= 0 || unitPriceMinor <= 0) {
            return 0L;
        }
        return Math.multiplyExact(costMinor, UNIT_SCALE) / unitPriceMinor;
    }

    /**
     * Gross proceeds for closing {@code sellCostMinor} of a position. Closing the whole position
     * uses every unit so rounding dust does not remain.
     */
    public static long proceedsMinor(long costMinor, long unitsScaled, long sellCostMinor, long unitPriceMinor) {
        if (sellCostMinor <= 0 || costMinor <= 0 || unitsScaled <= 0 || unitPriceMinor <= 0) {
            return 0L;
        }
        if (sellCostMinor > costMinor) {
            throw new IllegalArgumentException("sell exceeds cost");
        }
        long units =
                sellCostMinor == costMinor
                        ? unitsScaled
                        : Math.multiplyExact(unitsScaled, sellCostMinor) / costMinor;
        return Math.multiplyExact(units, unitPriceMinor) / UNIT_SCALE;
    }

    /** Positive net of the sell fee only. Buy fees are not profit. Losses are zero. */
    public static long netProfitMinor(long proceedsMinor, long feeMinor, long costMinor) {
        long net = proceedsMinor - feeMinor - costMinor;
        return Math.max(0L, net);
    }

    /** Half-up index from an anchor rate. Both rates are scaled by 10^4. */
    public static long fxIndex(long anchorRateScaled, long rateScaled) {
        if (anchorRateScaled <= 0 || rateScaled <= 0) {
            throw new IllegalArgumentException("rate");
        }
        return (Math.multiplyExact((long) INDEX_SCALE, rateScaled) + anchorRateScaled / 2) / anchorRateScaled;
    }

    public static long scaleRate(String token) {
        if (token == null || !token.matches("[0-9]+(\\.[0-9]+)?")) {
            throw new IllegalArgumentException("rate");
        }
        BigDecimal value = new BigDecimal(token);
        if (value.signum() <= 0) {
            throw new IllegalArgumentException("rate");
        }
        long scaled = value.movePointRight(RATE_DIGITS).setScale(0, RoundingMode.HALF_UP).longValueExact();
        if (scaled <= 0L) {
            throw new IllegalArgumentException("rate");
        }
        return scaled;
    }

    public static long scaleFxRate(String token) {
        return scaleFxRate(token, MIN_FX_SCALED, MAX_FX_SCALED);
    }

    public static long scaleFxRate(String token, long minScaled, long maxScaled) {
        long scaled = scaleRate(token);
        if (scaled < minScaled || scaled > maxScaled) {
            throw new IllegalArgumentException("fx rate out of bounds");
        }
        return scaled;
    }

    /** Marked-to-market gross value of {@code unitsScaled} at {@code index}. */
    public static long positionValueMinor(long unitsScaled, long baseUnitMinor, long index) {
        if (unitsScaled <= 0 || baseUnitMinor <= 0 || index <= 0) {
            return 0L;
        }
        long unit = unitMinor(baseUnitMinor, index);
        if (unit <= 0) {
            return 0L;
        }
        try {
            return Math.multiplyExact(unitsScaled, unit) / UNIT_SCALE;
        } catch (ArithmeticException ex) {
            return BigDecimal.valueOf(unitsScaled)
                    .multiply(BigDecimal.valueOf(unit))
                    .divideToIntegralValue(BigDecimal.valueOf(UNIT_SCALE))
                    .longValueExact();
        }
    }

    /** Unrealized gross P&L ({@code currentValue - costMinor}); may be negative. */
    public static long unrealizedPnlMinor(long unitsScaled, long costMinor, long baseUnitMinor, long index) {
        return positionValueMinor(unitsScaled, baseUnitMinor, index) - costMinor;
    }

    public static long applyStep(long index, int deltaBps) {
        if (index <= 0) {
            return index;
        }
        return index + Math.multiplyExact(index, (long) deltaBps) / 10_000L;
    }

    public static long clampDaily(long dayOpen, long next, int dailyMoveBps) {
        if (dayOpen <= 0) {
            return Math.max(0L, next);
        }
        long lo = bandLow(dayOpen, dailyMoveBps);
        long hi = bandHigh(dayOpen, dailyMoveBps);
        if (next < lo) {
            return lo;
        }
        if (next > hi) {
            return hi;
        }
        return next;
    }

    /**
     * True when {@code index} sits on the daily band edge, and that edge is strictly away from the
     * open. A degenerate band (the edge collapses onto the open) is not a hit.
     */
    public static boolean atDailyBand(long dayOpen, long index, int dailyMoveBps) {
        if (dayOpen <= 0 || index <= 0 || dailyMoveBps <= 0) {
            return false;
        }
        long lo = bandLow(dayOpen, dailyMoveBps);
        long hi = bandHigh(dayOpen, dailyMoveBps);
        if (lo >= dayOpen || hi <= dayOpen) {
            return false;
        }
        return index == lo || index == hi;
    }

    /**
     * Larger of the coin floor and today's Jobs gross times {@code ratioScaled} (parts per 10_000).
     * A missing Jobs row is gross 0, so the floor stands. Losses are not an input.
     */
    public static long profitCapMinor(long floorMinor, long jobsGrossMinor, int ratioScaled) {
        long floor = Math.max(0L, floorMinor);
        if (jobsGrossMinor <= 0 || ratioScaled <= 0) {
            return floor;
        }
        long jobsPart;
        try {
            jobsPart = Math.multiplyExact(jobsGrossMinor, (long) ratioScaled) / 10_000L;
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
        return Math.max(floor, jobsPart);
    }

    private static int bandCap(int dailyMoveBps) {
        return Math.max(0, Math.min(dailyMoveBps, 10_000));
    }

    private static long bandLow(long dayOpen, int dailyMoveBps) {
        int cap = bandCap(dailyMoveBps);
        return Math.multiplyExact(dayOpen, 10_000L - cap) / 10_000L;
    }

    private static long bandHigh(long dayOpen, int dailyMoveBps) {
        int cap = bandCap(dailyMoveBps);
        return Math.multiplyExact(dayOpen, 10_000L + cap) / 10_000L;
    }

    public static int clampSignal(long raw, int perUnit, int cap) {
        if (raw == 0 || perUnit == 0 || cap <= 0) {
            return 0;
        }
        long bps;
        try {
            bps = Math.multiplyExact(raw, (long) perUnit);
        } catch (ArithmeticException ex) {
            boolean positive = (raw > 0) == (perUnit > 0);
            return positive ? cap : -cap;
        }
        if (bps > cap) {
            return cap;
        }
        if (bps < -cap) {
            return -cap;
        }
        return (int) bps;
    }

    public static int meanReversionBps(
            long index, long baseIndex, int deadbandBps, int strengthBps, int capBps) {
        if (index <= 0 || baseIndex <= 0 || strengthBps <= 0 || capBps <= 0) {
            return 0;
        }
        long devBps;
        try {
            devBps = Math.multiplyExact(index - baseIndex, (long) INDEX_SCALE) / baseIndex;
        } catch (ArithmeticException ex) {
            return index > baseIndex ? -capBps : capBps;
        }
        long deadband = Math.max(0, deadbandBps);
        long absDev = Math.abs(devBps);
        if (absDev <= deadband) {
            return 0;
        }
        long excess = devBps > 0 ? devBps - deadband : devBps + deadband;
        long pull;
        try {
            pull = -Math.multiplyExact(excess, (long) strengthBps) / INDEX_SCALE;
        } catch (ArithmeticException ex) {
            return excess > 0 ? -capBps : capBps;
        }
        if (pull > capBps) {
            return capBps;
        }
        if (pull < -capBps) {
            return -capBps;
        }
        return (int) pull;
    }

    public static boolean jumpTooBig(long previousScaled, long nextScaled, int maxJumpBps) {
        if (previousScaled <= 0 || nextScaled <= 0 || maxJumpBps < 0) {
            return true;
        }
        long delta = Math.abs(nextScaled - previousScaled);
        long limit = Math.multiplyExact(previousScaled, maxJumpBps) / 10_000L;
        return delta > limit;
    }

    /** True when the quote is strictly older than {@code maxAgeDays}. */
    public static boolean stale(long quotedAtMs, long nowMs, int maxAgeDays) {
        if (quotedAtMs <= 0 || maxAgeDays < 0) {
            return true;
        }
        long age = nowMs - quotedAtMs;
        if (age < 0) {
            return false;
        }
        return age > Math.multiplyExact((long) maxAgeDays, 86_400_000L);
    }

    public static long surplusMinor(long escrowMinor, long openCostMinor, long ceilingMinor) {
        long spare = escrowMinor - openCostMinor;
        if (ceilingMinor < 0 || spare <= ceilingMinor) {
            return 0L;
        }
        return spare - ceilingMinor;
    }

    public static String formatMinor(long minor) {
        String sign = minor < 0 ? "-" : "";
        long value = Math.abs(minor);
        return sign + (value / MINOR_PER_COIN) + "." + String.format(Locale.US, "%02d", value % MINOR_PER_COIN);
    }

    public static String formatSignedMinor(long minor) {
        if (minor == 0L) {
            return "±0.00";
        }
        return (minor > 0L ? "+" : "") + formatMinor(minor);
    }

    public static String formatChange(long from, long to) {
        if (from <= 0 || to <= 0) {
            return "—";
        }
        long delta = to - from;
        if (delta == 0) {
            return "±0";
        }
        long tenths = divRound(delta * 1000L, from);
        if (tenths == 0) {
            return "±0";
        }
        long abs = Math.abs(tenths);
        String number = (abs / 10) + "." + (abs % 10) + "%";
        return tenths > 0 ? "+" + number : "-" + number;
    }

    private static long divRound(long numerator, long denominator) {
        if (denominator <= 0) {
            return 0L;
        }
        if (numerator >= 0) {
            return (numerator + denominator / 2) / denominator;
        }
        return -((-numerator + denominator / 2) / denominator);
    }
}
