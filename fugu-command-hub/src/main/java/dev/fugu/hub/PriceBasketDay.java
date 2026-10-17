package dev.fugu.hub;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** Date key for bukka-daily.txt. Before 02:00 in {@code zone}, the key is the previous day. */
public final class PriceBasketDay {
    public static final LocalTime ROLLOVER = LocalTime.of(2, 0);

    private PriceBasketDay() {}

    public static LocalDate businessDay(Instant instant, ZoneId zone) {
        ZonedDateTime zoned = instant.atZone(zone);
        LocalDate date = zoned.toLocalDate();
        if (zoned.toLocalTime().isBefore(ROLLOVER)) {
            date = date.minusDays(1);
        }
        return date;
    }
}
