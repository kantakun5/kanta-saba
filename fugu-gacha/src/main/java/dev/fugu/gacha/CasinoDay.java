package dev.fugu.gacha;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** Asia/Tokyo day that rolls at 02:00, same period as {@code JobsDailyIncomeService.dayKey}. */
final class CasinoDay {
    static final ZoneId ZONE = ZoneId.of("Asia/Tokyo");
    static final LocalTime ROLLOVER = LocalTime.of(2, 0);

    private CasinoDay() {}

    static String dayKey(Instant instant) {
        ZonedDateTime zoned = instant.atZone(ZONE);
        LocalDate date = zoned.toLocalDate();
        if (zoned.toLocalTime().isBefore(ROLLOVER)) {
            date = date.minusDays(1);
        }
        return date.toString();
    }
}
