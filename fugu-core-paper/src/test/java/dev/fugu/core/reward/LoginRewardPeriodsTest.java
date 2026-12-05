package dev.fugu.core.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class LoginRewardPeriodsTest {
    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

    @Test
    void rollsAtTwoAmTokyo() {
        Instant before =
                ZonedDateTime.of(LocalDate.of(2026, 8, 9), LocalTime.of(1, 59), TOKYO).toInstant();
        Instant after =
                ZonedDateTime.of(LocalDate.of(2026, 8, 9), LocalTime.of(2, 0), TOKYO).toInstant();
        Clock clock = Clock.fixed(after, TOKYO);
        assertEquals(LocalDate.of(2026, 8, 8), LoginRewardPeriods.periodDate(before, clock));
        assertEquals(LocalDate.of(2026, 8, 9), LoginRewardPeriods.periodDate(after, clock));
    }

    @Test
    void backlogWindowOldestFirst() {
        List<LocalDate> window =
                LoginRewardPeriods.backlogWindow(LocalDate.of(2026, 8, 9), 3);
        assertEquals(
                List.of(
                        LocalDate.of(2026, 8, 7),
                        LocalDate.of(2026, 8, 8),
                        LocalDate.of(2026, 8, 9)),
                window);
    }

    @Test
    void consecutiveGraceSkipsOneGap() {
        List<LocalDate> claimed =
                List.of(
                        LocalDate.of(2026, 8, 9),
                        LocalDate.of(2026, 8, 8),
                        // gap 8-7 missing — grace
                        LocalDate.of(2026, 8, 6));
        assertEquals(3, LoginRewardPeriods.consecutiveWithGrace(claimed));
    }

    @Test
    void consecutiveBreaksOnTwoDayGap() {
        List<LocalDate> claimed =
                List.of(
                        LocalDate.of(2026, 8, 9),
                        // missing 8 and 7
                        LocalDate.of(2026, 8, 6));
        assertEquals(1, LoginRewardPeriods.consecutiveWithGrace(claimed));
    }

    @Test
    void consecutiveWithCurrentPeriodResetsWhenGapExceedsTwoDays() {
        List<LocalDate> claimed =
                List.of(LocalDate.of(2026, 8, 9), LocalDate.of(2026, 8, 8));
        assertEquals(2, LoginRewardPeriods.consecutiveWithGrace(claimed, LocalDate.of(2026, 8, 9)));
        assertEquals(2, LoginRewardPeriods.consecutiveWithGrace(claimed, LocalDate.of(2026, 8, 10)));
        assertEquals(2, LoginRewardPeriods.consecutiveWithGrace(claimed, LocalDate.of(2026, 8, 11)));
        assertEquals(0, LoginRewardPeriods.consecutiveWithGrace(claimed, LocalDate.of(2026, 8, 12)));

        List<String> claimedStrings = List.of("2026-08-09", "2026-08-08", "2026-08-06");
        assertEquals(3, LoginRewardPeriods.consecutiveWithGrace(claimedStrings, "2026-08-11"));
        assertEquals(0, LoginRewardPeriods.consecutiveWithGrace(claimedStrings, "2026-08-12"));
    }

    @Test
    void periodIdIsIsoDate() {
        assertEquals("2026-08-09", LoginRewardPeriods.periodId(LocalDate.of(2026, 8, 9)));
        assertFalse(LoginRewardPeriods.periodId(LocalDate.of(2026, 8, 9)).contains("T"));
        assertTrue(LoginRewardPeriods.DEFAULT_BACKLOG_CAP_DAYS == 90);
    }
}
