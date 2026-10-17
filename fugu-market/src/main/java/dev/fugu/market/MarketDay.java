package dev.fugu.market;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** Asia/Tokyo day that rolls at 02:00, same period as login rewards and Jobs income. */
public final class MarketDay {
    public static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");
    public static final LocalTime ROLLOVER = LocalTime.of(2, 0);

    private MarketDay() {}

    public static String dayKey(Instant instant) {
        ZonedDateTime zoned = instant.atZone(ZONE);
        LocalDate date = zoned.toLocalDate();
        if (zoned.toLocalTime().isBefore(ROLLOVER)) {
            date = date.minusDays(1);
        }
        return date.toString();
    }

    public static String dayKey(long epochMs) {
        return dayKey(Instant.ofEpochMilli(epochMs));
    }

    public static long atTokyo(int year, int month, int day, int hour) {
        return ZonedDateTime.of(year, month, day, hour, 0, 0, 0, ZONE).toInstant().toEpochMilli();
    }

    /** The next 02:00 strictly after {@code epochMs}. An exact 02:00 waits until the following morning. */
    public static long nextRolloverMs(long epochMs) {
        ZonedDateTime zoned = Instant.ofEpochMilli(epochMs).atZone(ZONE);
        ZonedDateTime roll = zoned.toLocalDate().atTime(ROLLOVER).atZone(ZONE);
        if (!zoned.isBefore(roll)) {
            roll = roll.plusDays(1);
        }
        return roll.toInstant().toEpochMilli();
    }
}
