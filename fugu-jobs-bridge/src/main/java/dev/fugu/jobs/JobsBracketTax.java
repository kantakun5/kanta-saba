package dev.fugu.jobs;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Marginal Jobs tax in minor units (D-050). Each bracket covers {@code (previous, upTo]} and
 * cumulative tax is {@code FLOOR(bandWidth * rateBps / 10000)} summed per bracket; each payout's
 * tax is {@code cumulativeTax(grossBefore + payout) - cumulativeTax(grossBefore)}.
 */
public final class JobsBracketTax {
    public static final int BPS_SCALE = 10_000;

    public record Bracket(long upToMinorInclusive, int rateBps) {
        public Bracket {
            if (upToMinorInclusive <= 0L) {
                throw new IllegalArgumentException("upTo");
            }
            if (rateBps < 0 || rateBps > BPS_SCALE) {
                throw new IllegalArgumentException("rate");
            }
        }
    }

    /** Remaining headroom until the next rate, or {@code null} when already in the open top band. */
    public record NextStage(long boundaryMinor, long remainingMinor, int nextRateBps) {
        public boolean onBoundary() {
            return remainingMinor == 0L;
        }
    }

    private JobsBracketTax() {}

    /** Default bands in major units: through 2000 at 0%, through 6000 at 5%, through 12000 at 10%, above that at 20%. */
    public static List<Bracket> defaults(int scale) {
        long unit = minorPerMajor(scale);
        return List.of(
                new Bracket(Math.multiplyExact(2_000L, unit), 0),
                new Bracket(Math.multiplyExact(6_000L, unit), 500),
                new Bracket(Math.multiplyExact(12_000L, unit), 1_000),
                new Bracket(Long.MAX_VALUE, 2_000));
    }

    /** Cumulative marginal tax across {@code [0, totalGrossMinor]}. */
    public static long cumulativeTax(long totalGrossMinor, List<Bracket> brackets) {
        if (totalGrossMinor < 0L) {
            throw new IllegalArgumentException("negative amount");
        }
        if (brackets == null || brackets.isEmpty()) {
            throw new IllegalArgumentException("brackets");
        }
        if (totalGrossMinor == 0L) {
            return 0L;
        }
        long tax = 0L;
        long bandLo = 0L;
        for (Bracket bracket : brackets) {
            long bandHi = bracket.upToMinorInclusive();
            if (bandHi <= bandLo) {
                throw new IllegalArgumentException("brackets not increasing");
            }
            long sliceEnd = bandHi == Long.MAX_VALUE ? totalGrossMinor : Math.min(totalGrossMinor, bandHi);
            if (sliceEnd > bandLo) {
                tax = Math.addExact(tax, floorBps(sliceEnd - bandLo, bracket.rateBps()));
            }
            if (bandHi == Long.MAX_VALUE || bandHi >= totalGrossMinor) {
                break;
            }
            bandLo = bandHi;
        }
        if (tax > totalGrossMinor) {
            throw new IllegalArgumentException("tax exceeds totalGross");
        }
        return tax;
    }

    public static long taxOnPayout(long grossBefore, long payoutMinor, List<Bracket> brackets) {
        if (grossBefore < 0L || payoutMinor < 0L) {
            throw new IllegalArgumentException("negative amount");
        }
        if (brackets == null || brackets.isEmpty()) {
            throw new IllegalArgumentException("brackets");
        }
        if (payoutMinor == 0L) {
            return 0L;
        }
        long end = Math.addExact(grossBefore, payoutMinor);
        long tax = Math.subtractExact(cumulativeTax(end, brackets), cumulativeTax(grossBefore, brackets));
        if (tax > payoutMinor) {
            throw new IllegalArgumentException("tax exceeds payout");
        }
        return tax;
    }

    /** {@code floor(tax * shareBps / 10000)}. At 50% the odd minor stays on the burn side. */
    public static long treasuryMinor(long taxMinor, int shareBps) {
        if (taxMinor < 0L) {
            throw new IllegalArgumentException("tax");
        }
        if (shareBps < 0 || shareBps > BPS_SCALE) {
            throw new IllegalArgumentException("share");
        }
        return floorBps(taxMinor, shareBps);
    }

    /**
     * Cumulative-delta treasury allocation so repeated 1-minor taxes converge to {@code shareBps}.
     */
    public static long treasuryOnDelta(long taxBefore, long taxDelta, int shareBps) {
        if (taxBefore < 0L || taxDelta < 0L) {
            throw new IllegalArgumentException("tax");
        }
        if (shareBps < 0 || shareBps > BPS_SCALE) {
            throw new IllegalArgumentException("share");
        }
        if (taxDelta == 0L) {
            return 0L;
        }
        long taxAfter = Math.addExact(taxBefore, taxDelta);
        return treasuryMinor(taxAfter, shareBps) - treasuryMinor(taxBefore, shareBps);
    }

    public static long burnMinor(long taxMinor, int shareBps) {
        return taxMinor - treasuryMinor(taxMinor, shareBps);
    }

    public static List<Long> finiteThresholds(List<Bracket> brackets) {
        List<Long> out = new ArrayList<>();
        for (Bracket bracket : brackets) {
            if (bracket.upToMinorInclusive() != Long.MAX_VALUE) {
                out.add(bracket.upToMinorInclusive());
            }
        }
        return List.copyOf(out);
    }

    /** Thresholds this payout strictly exceeds for the first time ({@code before <= t < after}). */
    public static List<Long> crossed(long before, long after, List<Long> thresholds) {
        List<Long> out = new ArrayList<>();
        for (long threshold : thresholds) {
            if (before <= threshold && after > threshold) {
                out.add(threshold);
            }
        }
        return List.copyOf(out);
    }

    public static int rateAfter(long boundaryMinor, List<Bracket> brackets) {
        boolean passed = false;
        for (Bracket bracket : brackets) {
            if (passed) {
                return bracket.rateBps();
            }
            if (bracket.upToMinorInclusive() == boundaryMinor) {
                passed = true;
            }
        }
        throw new IllegalArgumentException("unknown boundary");
    }

    public static NextStage nextStage(long grossMinor, List<Bracket> brackets) {
        if (grossMinor < 0L) {
            throw new IllegalArgumentException("gross");
        }
        for (long threshold : finiteThresholds(brackets)) {
            if (grossMinor <= threshold) {
                return new NextStage(threshold, threshold - grossMinor, rateAfter(threshold, brackets));
            }
        }
        return null;
    }

    public static String percent(int rateBps) {
        int whole = rateBps / 100;
        int frac = Math.abs(rateBps % 100);
        if (frac == 0) {
            return whole + "%";
        }
        return whole + "." + (frac < 10 ? "0" : "") + frac + "%";
    }

    public static long parseMajorToMinor(String text, int scale) {
        Objects.requireNonNull(text, "text");
        if (scale < 0) {
            throw new IllegalArgumentException("scale");
        }
        BigDecimal major = new BigDecimal(text.trim());
        if (major.signum() <= 0) {
            throw new IllegalArgumentException("non-positive");
        }
        return major.movePointRight(scale).longValueExact();
    }

    public static long minorPerMajor(int scale) {
        if (scale < 0 || scale > 9) {
            throw new IllegalArgumentException("scale");
        }
        long unit = 1L;
        for (int i = 0; i < scale; i++) {
            unit *= 10L;
        }
        return unit;
    }

    static long floorBps(long amount, int rateBps) {
        if (amount <= 0L || rateBps <= 0) {
            return 0L;
        }
        return BigInteger.valueOf(amount)
                .multiply(BigInteger.valueOf(rateBps))
                .divide(BigInteger.valueOf(BPS_SCALE))
                .longValueExact();
    }
}
