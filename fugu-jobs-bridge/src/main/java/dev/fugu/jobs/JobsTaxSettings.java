package dev.fugu.jobs;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Jobs-bridge tax config. Rates and the treasury share are integer basis points, never doubles. */
public final class JobsTaxSettings {
    public static final String DEFAULT_TREASURY = "00000000-0000-0000-0000-000000000001";

    public record Loaded(JobsTaxSettings settings, List<String> warnings) {}

    private final boolean enabled;
    private final int treasuryShareBps;
    private final UUID treasuryId;
    private final int scale;
    private final List<JobsBracketTax.Bracket> brackets;

    private JobsTaxSettings(
            boolean enabled,
            int treasuryShareBps,
            UUID treasuryId,
            int scale,
            List<JobsBracketTax.Bracket> brackets) {
        this.enabled = enabled;
        this.treasuryShareBps = treasuryShareBps;
        this.treasuryId = treasuryId;
        this.scale = scale;
        this.brackets = List.copyOf(brackets);
    }

    public static Loaded parse(
            boolean enabled,
            int treasuryShareBps,
            String treasuryUuid,
            int scale,
            List<Map<String, Object>> rows) {
        List<String> warnings = new ArrayList<>();
        if (scale < 0 || scale > 9) {
            warnings.add("currency-scale out of range; tax disabled");
            return new Loaded(disabled(2), List.copyOf(warnings));
        }
        int share = treasuryShareBps;
        if (share < 0 || share > JobsBracketTax.BPS_SCALE) {
            warnings.add("treasury-share-bps rejected; using 5000");
            share = 5_000;
        }
        UUID treasury = treasury(treasuryUuid, warnings);
        List<JobsBracketTax.Bracket> brackets = brackets(rows, scale, warnings);
        return new Loaded(new JobsTaxSettings(enabled, share, treasury, scale, brackets), List.copyOf(warnings));
    }

    public static JobsTaxSettings disabled(int scale) {
        int safe = scale >= 0 && scale <= 9 ? scale : 2;
        return new JobsTaxSettings(false, 5_000, UUID.fromString(DEFAULT_TREASURY), safe, JobsBracketTax.defaults(safe));
    }

    public boolean enabled() {
        return enabled;
    }

    public int treasuryShareBps() {
        return treasuryShareBps;
    }

    public UUID treasuryId() {
        return treasuryId;
    }

    public int scale() {
        return scale;
    }

    public List<JobsBracketTax.Bracket> brackets() {
        return brackets;
    }

    public long taxOn(long grossBefore, long payoutMinor) {
        return JobsBracketTax.taxOnPayout(grossBefore, payoutMinor, brackets);
    }

    public long treasuryOf(long taxMinor) {
        return JobsBracketTax.treasuryMinor(taxMinor, treasuryShareBps);
    }

    public long treasuryOnDelta(long taxBefore, long taxDelta) {
        return JobsBracketTax.treasuryOnDelta(taxBefore, taxDelta, treasuryShareBps);
    }

    public long burnOf(long taxMinor) {
        return JobsBracketTax.burnMinor(taxMinor, treasuryShareBps);
    }

    public List<Long> noticeThresholds() {
        return JobsBracketTax.finiteThresholds(brackets);
    }

    private static UUID treasury(String treasuryUuid, List<String> warnings) {
        String raw = treasuryUuid == null ? "" : treasuryUuid.trim();
        if (raw.isEmpty()) {
            raw = DEFAULT_TREASURY;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            warnings.add("treasury-player-uuid rejected; using default");
            return UUID.fromString(DEFAULT_TREASURY);
        }
    }

    private static List<JobsBracketTax.Bracket> brackets(
            List<Map<String, Object>> rows, int scale, List<String> warnings) {
        if (rows == null || rows.isEmpty()) {
            return JobsBracketTax.defaults(scale);
        }
        try {
            return parseRows(rows, scale);
        } catch (RuntimeException ex) {
            warnings.add("brackets rejected (" + ex.getMessage() + "); using defaults");
            return JobsBracketTax.defaults(scale);
        }
    }

    static List<JobsBracketTax.Bracket> parseRows(List<Map<String, Object>> rows, int scale) {
        long unit = JobsBracketTax.minorPerMajor(scale);
        List<JobsBracketTax.Bracket> out = new ArrayList<>();
        long previous = 0L;
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            int rate = (int) integral(row.get("rate-bps"), "rate-bps");
            boolean last = i == rows.size() - 1;
            Object upTo = row.get("up-to-major");
            long hi;
            if (upTo == null) {
                if (!last) {
                    throw new IllegalArgumentException("open bracket must be last");
                }
                hi = Long.MAX_VALUE;
            } else {
                long major = integral(upTo, "up-to-major");
                if (major <= 0L) {
                    throw new IllegalArgumentException("up-to-major");
                }
                hi = Math.multiplyExact(major, unit);
                if (hi <= previous) {
                    throw new IllegalArgumentException("brackets must increase");
                }
                previous = hi;
            }
            out.add(new JobsBracketTax.Bracket(hi, rate));
        }
        if (out.get(out.size() - 1).upToMinorInclusive() != Long.MAX_VALUE) {
            throw new IllegalArgumentException("last bracket must be open-ended");
        }
        return List.copyOf(out);
    }

    private static long integral(Object value, String label) {
        if (value == null) {
            throw new IllegalArgumentException(label + " missing");
        }
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            return ((Number) value).longValue();
        }
        if (value instanceof java.math.BigInteger bi) {
            return bi.longValueExact();
        }
        if (value instanceof java.math.BigDecimal bd) {
            try {
                return bd.longValueExact();
            } catch (ArithmeticException ex) {
                throw new IllegalArgumentException(label + " not an integer");
            }
        }
        if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (!Double.isFinite(d) || d != Math.rint(d)) {
                throw new IllegalArgumentException(label + " not an integer");
            }
            return (long) d;
        }
        if (value instanceof String s) {
            return Long.parseLong(s.trim());
        }
        throw new IllegalArgumentException(label + " type");
    }
}
