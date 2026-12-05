package dev.fugu.market;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Locale;

/**
 * FX settlement cutoff schedule (Asia/Tokyo) and candle bucket timestamps.
 * Business-day cutoffs skip weekends so Saturday/Sunday orders target Monday's fixing.
 */
public final class FxSchedule {
    public static final String DEFAULT_BOJ_CUTOFF = "15:00";
    public static final String DEFAULT_ECB_CUTOFF = "21:00";
    public static final long TEN_MIN_MS = 600_000L;
    public static final long ONE_HOUR_MS = 3_600_000L;
    public static final long ONE_DAY_MS = 86_400_000L;

    public enum SettlementMode {
        CUTOFF,
        INSTANT;

        public static SettlementMode parse(String raw) {
            if (raw != null && "instant".equalsIgnoreCase(raw.trim())) {
                return INSTANT;
            }
            return CUTOFF;
        }
    }

    private FxSchedule() {}

    public static LocalTime parseCutoff(String raw, String fallback) {
        LocalTime parsed = tryParseTime(raw);
        if (parsed != null) {
            return parsed;
        }
        LocalTime fb = tryParseTime(fallback);
        return fb != null ? fb : LocalTime.of(15, 0);
    }

    private static LocalTime tryParseTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        String[] parts = text.split(":");
        if (parts.length != 2) {
            return null;
        }
        try {
            int hour = Integer.parseInt(parts[0]);
            int minute = Integer.parseInt(parts[1]);
            if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
                return null;
            }
            return LocalTime.of(hour, minute);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public static String normalizeCutoff(String raw, String fallback) {
        LocalTime t = parseCutoff(raw, fallback);
        return String.format(Locale.US, "%02d:%02d", t.getHour(), t.getMinute());
    }

    public static LocalTime cutoffFor(MarketCatalog.Kind kind, MarketRules rules) {
        if (kind == MarketCatalog.Kind.FX_BOJ) {
            return parseCutoff(rules == null ? null : rules.fxBojCutoffJst(), DEFAULT_BOJ_CUTOFF);
        }
        return parseCutoff(rules == null ? null : rules.fxEcbCutoffJst(), DEFAULT_ECB_CUTOFF);
    }

    /**
     * Next business-day cutoff strictly after {@code nowMs} in Asia/Tokyo.
     * Orders placed on Saturday or Sunday always target Monday's cutoff.
     */
    public static long nextCutoffMs(MarketCatalog.Kind kind, long nowMs, MarketRules rules) {
        return nextCutoffMs(nowMs, cutoffFor(kind, rules));
    }

    public static long nextCutoffMs(long nowMs, LocalTime cutoff) {
        ZonedDateTime zoned = Instant.ofEpochMilli(nowMs).atZone(MarketDay.ZONE);
        LocalDate date = zoned.toLocalDate();
        DayOfWeek dow = date.getDayOfWeek();
        if (dow == DayOfWeek.SATURDAY) {
            date = date.plusDays(2);
        } else if (dow == DayOfWeek.SUNDAY) {
            date = date.plusDays(1);
        } else if (!zoned.toLocalTime().isBefore(cutoff)) {
            date = date.plusDays(1);
            if (date.getDayOfWeek() == DayOfWeek.SATURDAY) {
                date = date.plusDays(2);
            } else if (date.getDayOfWeek() == DayOfWeek.SUNDAY) {
                date = date.plusDays(1);
            }
        }
        return ZonedDateTime.of(date, cutoff, MarketDay.ZONE).toInstant().toEpochMilli();
    }

    /** True when {@code observationDate} is strictly newer than {@code createdObservationDate}. */
    public static boolean isNewerObservation(String observationDate, String createdObservationDate) {
        if (observationDate == null || observationDate.isBlank()) {
            return false;
        }
        LocalDate obs;
        try {
            obs = LocalDate.parse(observationDate.trim());
        } catch (RuntimeException ex) {
            return false;
        }
        if (createdObservationDate == null || createdObservationDate.isBlank()) {
            return true;
        }
        try {
            LocalDate created = LocalDate.parse(createdObservationDate.trim());
            return obs.isAfter(created);
        } catch (RuntimeException ex) {
            return true;
        }
    }

    /**
     * Candle bucket start timestamp.
     * {@code 10m} and {@code 1h} align to UTC epoch boundaries; {@code 1d} aligns to the Fugu
     * 02:00 Asia/Tokyo market day start.
     */
    public static long candleBucketStartMs(String bucket, long epochMs, String dayKey) {
        if ("10m".equals(bucket)) {
            return epochMs - Math.floorMod(epochMs, TEN_MIN_MS);
        }
        if ("1h".equals(bucket)) {
            return epochMs - Math.floorMod(epochMs, ONE_HOUR_MS);
        }
        if ("1d".equals(bucket)) {
            String key = (dayKey == null || dayKey.isBlank()) ? MarketDay.dayKey(epochMs) : dayKey;
            try {
                LocalDate d = LocalDate.parse(key);
                return ZonedDateTime.of(d, MarketDay.ROLLOVER, MarketDay.ZONE).toInstant().toEpochMilli();
            } catch (RuntimeException ex) {
                return epochMs - Math.floorMod(epochMs, ONE_DAY_MS);
            }
        }
        return epochMs;
    }

    public static long fxDayBucketStartMs(String observationDate) {
        LocalDate date = LocalDate.parse(observationDate.trim());
        return date.atStartOfDay(MarketDay.ZONE).toInstant().toEpochMilli();
    }

    public static String formatJstShort(long epochMs) {
        ZonedDateTime zoned = Instant.ofEpochMilli(epochMs).atZone(MarketDay.ZONE);
        return String.format(
                Locale.US,
                "%02d/%02d %02d:%02d",
                zoned.getMonthValue(),
                zoned.getDayOfMonth(),
                zoned.getHour(),
                zoned.getMinute());
    }
}
