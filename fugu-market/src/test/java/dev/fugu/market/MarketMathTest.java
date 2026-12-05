package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.RoundingMode;
import org.junit.jupiter.api.Test;

class MarketMathTest {
    @Test
    void feeIsHalfPercentFlooredWithOneMinorFloor() {
        assertEquals(50L, MarketMath.feeMinor(10_000L, 50));
        assertEquals(1L, MarketMath.feeMinor(1L, 50));
        assertEquals(1L, MarketMath.feeMinor(100L, 50));
        assertEquals(0L, MarketMath.feeMinor(0L, 50));
        assertEquals(0L, MarketMath.feeMinor(10_000L, 0));
    }

    @Test
    void rateScaleKeepsPublishedDigits() {
        assertEquals(1_581_100L, MarketMath.scaleRate("158.11"));
        assertEquals(1_597_000L, MarketMath.scaleRate("159.7"));
    }

    @Test
    void fxIndexMatchesHalfUpRatio() {
        long index =
                MarketMath.fxIndex(MarketMath.scaleRate("158.11"), MarketMath.scaleRate("159.70"));
        BigDecimal expected =
                new BigDecimal("159.70")
                        .divide(new BigDecimal("158.11"), 10, RoundingMode.HALF_UP)
                        .multiply(new BigDecimal("10000"))
                        .setScale(0, RoundingMode.HALF_UP);
        assertEquals(expected.longValueExact(), index);
        assertEquals(10_400L, MarketMath.fxIndex(MarketMath.scaleRate("150"), MarketMath.scaleRate("156")));
    }

    @Test
    void stalenessIsStrictlyOlderThanNDays() {
        long now = 1_700_000_000_000L;
        long day = 86_400_000L;
        assertFalse(MarketMath.stale(now - 5 * day, now, 5));
        assertTrue(MarketMath.stale(now - 5 * day - 1, now, 5));
        assertTrue(MarketMath.stale(0L, now, 5));
    }

    @Test
    void jumpAllowsTheConfiguredBand() {
        long previous = MarketMath.scaleRate("100");
        assertFalse(MarketMath.jumpTooBig(previous, MarketMath.scaleRate("108"), 800));
        assertTrue(MarketMath.jumpTooBig(previous, MarketMath.scaleRate("108.01"), 800));
    }

    @Test
    void dailyBandAndFloorUseIntegers() {
        assertEquals(10_800L, MarketMath.clampDaily(10_000L, 11_000L, 800));
        assertEquals(9_200L, MarketMath.clampDaily(10_000L, 1_000L, 800));
        assertEquals(40, MarketMath.clampSignal(1_000L, 2, 40));
        assertEquals(6, MarketMath.clampSignal(3L, 2, 40));
    }

    @Test
    void roundTripAtAHigherIndexPaysTheMarkedProceeds() {
        long unit = MarketMath.unitMinor(10_000L, 10_400L);
        long proceeds = MarketMath.proceedsMinor(10_000L, 10_000L, 10_000L, unit);
        long fee = MarketMath.feeMinor(proceeds, 50);
        assertEquals(10_400L, proceeds);
        assertEquals(52L, fee);
        assertEquals(348L, MarketMath.netProfitMinor(proceeds, fee, 10_000L));
    }

    @Test
    void formatsCoinsAndChange() {
        assertEquals("100.50", MarketMath.formatMinor(10_050L));
        assertEquals("0.50", MarketMath.formatMinor(50L));
        assertEquals("+4.0%", MarketMath.formatChange(10_000L, 10_400L));
        assertEquals("±0", MarketMath.formatChange(10_000L, 10_000L));
    }

    @Test
    void chatLinesMatchTheCopy() {
        assertEquals("買った ドル円 100.00（手数料 0.50）", MarketTexts.bought("ドル円", 10_000L, 50L));
        assertEquals(
                "売った ドル円 100.00 受け取り 103.48（手数料 0.52、利益 3.48）",
                MarketTexts.sold("ドル円", 10_000L, 10_348L, 52L, 348L));
        assertEquals("持ち分が足りません", MarketTexts.refuse(MarketBook.Refuse.POSITION));
        assertEquals("更新待ちです", MarketTexts.refuse(MarketBook.Refuse.STALE));
        assertEquals("値段が変わったので、もう一度", MarketTexts.refuse(MarketBook.Refuse.QUOTE_CHANGED));
        assertEquals("手数料の半分は国庫へ、半分は消える", MarketTexts.feeDestination());
        assertEquals("今日の利益の上限です（上限 2000.00）", MarketTexts.profitCapRefuse(200_000L));
        assertEquals("今日の利益の上限  2000.00", MarketTexts.profitCapStatus(200_000L));
        long until = MarketDay.atTokyo(2026, 10, 13, 2);
        assertEquals("取引停止中（1日の値幅の端。2026-10-13 02:00まで）", MarketTexts.bandHalt(until));
    }

    @Test
    void noiseDefaultIsFortyBasisPoints() {
        assertEquals(40, MarketRules.defaults().noiseBps());
        assertEquals(5_000, MarketRules.defaults().capProfitJobsRatioScaled());
    }

    @Test
    void profitCapIsTheLargerOfFloorAndHalfTheJobsGross() {
        assertEquals(100_000L, MarketMath.profitCapMinor(100_000L, 0L, 5_000));
        assertEquals(100_000L, MarketMath.profitCapMinor(100_000L, 50_000L, 5_000));
        assertEquals(200_000L, MarketMath.profitCapMinor(100_000L, 400_000L, 5_000));
        assertEquals(100_000L, MarketMath.profitCapMinor(100_000L, 400_000L, 0));
    }

    @Test
    void dailyBandEdgeAndNextMorning() {
        assertTrue(MarketMath.atDailyBand(10_000L, 10_800L, 800));
        assertTrue(MarketMath.atDailyBand(10_000L, 9_200L, 800));
        assertFalse(MarketMath.atDailyBand(10_000L, 10_799L, 800));
        assertFalse(MarketMath.atDailyBand(2_100L, 2_000L, 800));
        long afternoon = MarketDay.atTokyo(2026, 10, 12, 15);
        assertEquals(MarketDay.atTokyo(2026, 10, 13, 2), MarketDay.nextRolloverMs(afternoon));
        assertEquals(MarketDay.atTokyo(2026, 10, 12, 2), MarketDay.nextRolloverMs(MarketDay.atTokyo(2026, 10, 12, 1)));
        assertEquals(MarketDay.atTokyo(2026, 10, 13, 2), MarketDay.nextRolloverMs(MarketDay.atTokyo(2026, 10, 12, 2)));
    }

    @Test
    void clampSignalSupportsNegativeDeltasAndSaturation() {
        assertEquals(0, MarketMath.clampSignal(0L, 2, 15));
        assertEquals(-6, MarketMath.clampSignal(-3L, 2, 15));
        assertEquals(-15, MarketMath.clampSignal(-1_000L, 2, 15));
        assertEquals(15, MarketMath.clampSignal(Long.MAX_VALUE, 2, 15));
        assertEquals(-15, MarketMath.clampSignal(Long.MIN_VALUE, 2, 15));
    }

    @Test
    void meanReversionPullsOutsideDeadbandAndCaps() {
        assertEquals(0, MarketMath.meanReversionBps(10_000L, 10_000L, 200, 200, 25));
        assertEquals(0, MarketMath.meanReversionBps(10_200L, 10_000L, 200, 200, 25));
        assertEquals(0, MarketMath.meanReversionBps(9_800L, 10_000L, 200, 200, 25));
        assertEquals(-15, MarketMath.meanReversionBps(10_950L, 10_000L, 200, 200, 25));
        assertEquals(-25, MarketMath.meanReversionBps(12_000L, 10_000L, 200, 200, 25));
        assertEquals(16, MarketMath.meanReversionBps(9_000L, 10_000L, 200, 200, 25));
    }

    @Test
    void scaleFxRateRejectsNonPositiveNanAndOutOfBounds() {
        assertEquals(1_500_000L, MarketMath.scaleFxRate("150"));
        assertEquals(10_000L, MarketMath.scaleFxRate("1.0000"));
        assertEquals(100_000_000L, MarketMath.scaleFxRate("10000.0000"));
        assertThrows(IllegalArgumentException.class, () -> MarketMath.scaleFxRate(null));
        assertThrows(IllegalArgumentException.class, () -> MarketMath.scaleFxRate("NaN"));
        assertThrows(IllegalArgumentException.class, () -> MarketMath.scaleFxRate("Infinity"));
        assertThrows(IllegalArgumentException.class, () -> MarketMath.scaleFxRate("-150"));
        assertThrows(IllegalArgumentException.class, () -> MarketMath.scaleFxRate("0"));
        assertThrows(IllegalArgumentException.class, () -> MarketMath.scaleFxRate("0.9999"));
        assertThrows(IllegalArgumentException.class, () -> MarketMath.scaleFxRate("10000.0001"));
    }
}
