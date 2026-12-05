package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalTime;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class FxScheduleTest {
    private static long jst(int y, int m, int d, int h, int min) {
        return ZonedDateTime.of(y, m, d, h, min, 0, 0, MarketDay.ZONE).toInstant().toEpochMilli();
    }

    @Test
    void weekdayAndWeekendCutoffsSkipSaturdayAndSundayCleanly() {
        LocalTime boj = LocalTime.of(15, 0);
        LocalTime ecb = LocalTime.of(21, 0);

        // Monday 2026-12-07 14:59 -> same day 15:00
        assertEquals(jst(2026, 12, 7, 15, 0), FxSchedule.nextCutoffMs(jst(2026, 12, 7, 14, 59), boj));
        // Monday 15:00 exact -> Tuesday 15:00
        assertEquals(jst(2026, 12, 8, 15, 0), FxSchedule.nextCutoffMs(jst(2026, 12, 7, 15, 0), boj));
        // Friday 2026-12-04 14:30 -> Friday 15:00
        assertEquals(jst(2026, 12, 4, 15, 0), FxSchedule.nextCutoffMs(jst(2026, 12, 4, 14, 30), boj));
        // Friday 2026-12-04 15:00 -> Monday 2026-12-07 15:00
        assertEquals(jst(2026, 12, 7, 15, 0), FxSchedule.nextCutoffMs(jst(2026, 12, 4, 15, 0), boj));
        // Saturday morning & evening -> Monday 15:00 (never Tuesday)
        assertEquals(jst(2026, 12, 7, 15, 0), FxSchedule.nextCutoffMs(jst(2026, 12, 5, 10, 0), boj));
        assertEquals(jst(2026, 12, 7, 15, 0), FxSchedule.nextCutoffMs(jst(2026, 12, 5, 22, 0), boj));
        // Sunday morning & late evening -> Monday 15:00 / 21:00
        assertEquals(jst(2026, 12, 7, 15, 0), FxSchedule.nextCutoffMs(jst(2026, 12, 6, 9, 0), boj));
        assertEquals(jst(2026, 12, 7, 21, 0), FxSchedule.nextCutoffMs(jst(2026, 12, 6, 23, 30), ecb));
    }

    @Test
    void observationDateComparisonAndCandleBuckets() {
        assertTrue(FxSchedule.isNewerObservation("2026-12-07", "2026-12-04"));
        assertTrue(FxSchedule.isNewerObservation("2026-12-07", ""));
        assertFalse(FxSchedule.isNewerObservation("2026-12-07", "2026-12-07"));
        assertFalse(FxSchedule.isNewerObservation("2026-12-04", "2026-12-07"));
        assertFalse(FxSchedule.isNewerObservation("", "2026-12-04"));

        long t = jst(2026, 12, 7, 14, 27);
        assertEquals(jst(2026, 12, 7, 14, 20), FxSchedule.candleBucketStartMs("10m", t, "2026-12-07"));
        assertEquals(jst(2026, 12, 7, 14, 0), FxSchedule.candleBucketStartMs("1h", t, "2026-12-07"));
        assertEquals(jst(2026, 12, 7, 2, 0), FxSchedule.candleBucketStartMs("1d", t, "2026-12-07"));
    }

    @Test
    void positionValuationAndSignedFormattingAndGuiSlotCompat() {
        assertEquals(10_500L, MarketMath.positionValueMinor(10_000L, 10_000L, 10_500L));
        assertEquals(500L, MarketMath.unrealizedPnlMinor(10_000L, 10_000L, 10_000L, 10_500L));
        assertEquals(-500L, MarketMath.unrealizedPnlMinor(10_000L, 10_000L, 10_000L, 9_500L));
        assertEquals("+5.00", MarketMath.formatSignedMinor(500L));
        assertEquals("-5.00", MarketMath.formatSignedMinor(-500L));
        assertEquals("±0.00", MarketMath.formatSignedMinor(0L));

        // B-083 live test market-tuning.mjs clicks FUGU at slot 12
        assertEquals("FUGU", MarketCatalog.ALL.get(2).id());
        assertEquals(12, MarketGui.LIST_SLOTS[2]);
        assertEquals(MarketCatalog.ALL.size(), MarketGui.LIST_SLOTS.length);
        assertEquals("EURUSD", MarketCatalog.find("eurusd").id());
    }
}
