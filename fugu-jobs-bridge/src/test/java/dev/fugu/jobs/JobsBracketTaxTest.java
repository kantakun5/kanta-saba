package dev.fugu.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JobsBracketTaxTest {
    private static final List<JobsBracketTax.Bracket> BANDS = JobsBracketTax.defaults(2);
    private static final List<Long> THRESHOLDS = JobsBracketTax.finiteThresholds(BANDS);

    @Test
    void zeroBandAndExactBoundaryAreUntaxed() {
        assertEquals(0L, JobsBracketTax.taxOnPayout(0L, 50_000L, BANDS));
        assertEquals(0L, JobsBracketTax.taxOnPayout(40_000L, 10_000L, BANDS));
    }

    @Test
    void payoutFromZeroToSixHundredTaxesFiveCoins() {
        // 600.00 major: 500 at 0% and 100 at 5% = 5.00 coins = 500 minor.
        assertEquals(500L, JobsBracketTax.taxOnPayout(0L, 60_000L, BANDS));
    }

    @Test
    void payoutStraddlingFiveHundred() {
        // 400.00 + 200.00 → 100.00 in the 5% band = 5.00 coins.
        assertEquals(500L, JobsBracketTax.taxOnPayout(40_000L, 20_000L, BANDS));
    }

    @Test
    void payoutStraddlingTwoThousand() {
        // 1900.00 + 200.00 → 100.00 at 5% and 100.00 at 10% = 15.00 coins.
        assertEquals(1_500L, JobsBracketTax.taxOnPayout(190_000L, 20_000L, BANDS));
    }

    @Test
    void payoutStraddlingBothBoundaries() {
        // 0 + 2500.00 → 1500.00 at 5% (75.00) and 500.00 at 10% (50.00) = 125.00 coins.
        assertEquals(12_500L, JobsBracketTax.taxOnPayout(0L, 250_000L, BANDS));
    }

    @Test
    void floorDropsFractionalMinor() {
        assertEquals(0L, JobsBracketTax.taxOnPayout(50_000L, 1L, BANDS));
        assertEquals(0L, JobsBracketTax.taxOnPayout(50_000L, 19L, BANDS));
        assertEquals(1L, JobsBracketTax.taxOnPayout(50_000L, 20L, BANDS));
        // 10 minor still in the 0% band, 20 minor at 5% → 1 minor.
        assertEquals(1L, JobsBracketTax.taxOnPayout(49_990L, 30L, BANDS));
        // 15 minor at 5% floors to 0; 25 minor at 10% floors to 2.
        assertEquals(2L, JobsBracketTax.taxOnPayout(199_985L, 40L, BANDS));
    }

    @Test
    void oddMinorGoesToBurn() {
        assertEquals(2L, JobsBracketTax.treasuryMinor(5L, 5_000));
        assertEquals(3L, JobsBracketTax.burnMinor(5L, 5_000));
        assertEquals(0L, JobsBracketTax.treasuryMinor(1L, 5_000));
        assertEquals(1L, JobsBracketTax.burnMinor(1L, 5_000));
        assertEquals(0L, JobsBracketTax.treasuryMinor(0L, 5_000));
        assertEquals(0L, JobsBracketTax.burnMinor(0L, 5_000));
        assertEquals(250L, JobsBracketTax.treasuryMinor(500L, 5_000));
        assertEquals(250L, JobsBracketTax.burnMinor(500L, 5_000));
        assertEquals(5L, JobsBracketTax.treasuryMinor(5L, 10_000));
        assertEquals(0L, JobsBracketTax.burnMinor(5L, 10_000));
        long tax = 10_000L;
        int share = 1;
        assertEquals(tax, JobsBracketTax.treasuryMinor(tax, share) + JobsBracketTax.burnMinor(tax, share));
    }

    @Test
    void noticeFiresOncePerThreshold() {
        assertEquals(List.of(50_000L), JobsBracketTax.crossed(0L, 60_000L, THRESHOLDS));
        assertEquals(List.of(), JobsBracketTax.crossed(60_000L, 61_000L, THRESHOLDS));
        assertEquals(List.of(200_000L), JobsBracketTax.crossed(60_000L, 210_000L, THRESHOLDS));
        assertEquals(List.of(50_000L, 200_000L), JobsBracketTax.crossed(0L, 210_000L, THRESHOLDS));
        assertEquals(List.of(), JobsBracketTax.crossed(50_000L, 50_000L, THRESHOLDS));
        assertEquals(List.of(50_000L), JobsBracketTax.crossed(50_000L, 50_001L, THRESHOLDS));
        assertEquals(List.of(), JobsBracketTax.crossed(210_000L, 220_000L, THRESHOLDS));
    }

    @Test
    void nextStageDistance() {
        JobsBracketTax.NextStage at400 = JobsBracketTax.nextStage(40_000L, BANDS);
        assertEquals(50_000L, at400.boundaryMinor());
        assertEquals(10_000L, at400.remainingMinor());
        assertEquals(500, at400.nextRateBps());
        JobsBracketTax.NextStage on500 = JobsBracketTax.nextStage(50_000L, BANDS);
        assertTrue(on500.onBoundary());
        assertEquals(500, on500.nextRateBps());
        assertNull(JobsBracketTax.nextStage(200_001L, BANDS));
        assertEquals("5%", JobsBracketTax.percent(500));
        assertEquals("10%", JobsBracketTax.percent(1000));
    }

    @Test
    void sixHundredMajorParsesToMinor() {
        assertEquals(60_000L, JobsBracketTax.parseMajorToMinor("600", 2));
        assertEquals(60_050L, JobsBracketTax.parseMajorToMinor("600.50", 2));
    }

    @Test
    void badBracketsFallBackToDefaults() {
        JobsTaxSettings.Loaded bad =
                JobsTaxSettings.parse(
                        true,
                        5_000,
                        JobsTaxSettings.DEFAULT_TREASURY,
                        2,
                        List.of(Map.of("up-to-major", 500.5d, "rate-bps", 0)));
        assertEquals(1, bad.warnings().size());
        assertEquals(500L, bad.settings().taxOn(0L, 60_000L));
        JobsTaxSettings.Loaded defaults =
                JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, List.of());
        assertTrue(defaults.warnings().isEmpty());
        assertEquals(500L, defaults.settings().taxOn(0L, 60_000L));
        assertEquals(250L, defaults.settings().treasuryOf(500L));
        assertEquals(250L, defaults.settings().burnOf(500L));
    }
}
