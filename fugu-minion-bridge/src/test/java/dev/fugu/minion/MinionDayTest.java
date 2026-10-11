package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class MinionDayTest {
    @Test
    void rollsAtTwoAmTokyo() {
        Instant before =
                ZonedDateTime.of(LocalDate.of(2026, 8, 9), LocalTime.of(1, 59), MinionDay.ZONE).toInstant();
        Instant after =
                ZonedDateTime.of(LocalDate.of(2026, 8, 9), LocalTime.of(2, 0), MinionDay.ZONE).toInstant();
        assertEquals("2026-08-08", MinionDay.dayKey(before));
        assertEquals("2026-08-09", MinionDay.dayKey(after));
    }

    @Test
    void interval_clampsAndUsesGameTicks() {
        assertEquals(12_000L, MinionSchedule.intervalTicks(10));
        assertEquals(1_200L, MinionSchedule.intervalTicks(0));
        assertEquals(MinionSchedule.MAX_MINUTES, MinionSchedule.minutes(99_999));
    }
}
