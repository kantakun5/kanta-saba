package dev.fugu.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JobsBracketTaxTest {
    private static final List<JobsBracketTax.Bracket> BANDS = JobsBracketTax.defaults(2);
    private static final List<Long> THRESHOLDS = JobsBracketTax.finiteThresholds(BANDS);
    private static final long BAND_15K = 1_500_000L;
    private static final long BAND_50K = 5_000_000L;

    @Test
    void zeroThroughFifteenThousandIsUntaxed() {
        assertEquals(0L, JobsBracketTax.taxOnPayout(0L, BAND_15K, BANDS));
        assertEquals(0L, JobsBracketTax.taxOnPayout(1_000_000L, 500_000L, BANDS));
    }

    @Test
    void onlyTheSliceAboveFifteenThousandIsFivePercent() {
        // 15000 + 1000 major -> 1000 at 5% = 50 coins (5000 minor).
        assertEquals(5_000L, JobsBracketTax.taxOnPayout(BAND_15K, 100_000L, BANDS));
        // Exactly 50000 stays in the 5% band: 35000 at 5% = 1750 coins (175,000 minor).
        assertEquals(175_000L, JobsBracketTax.taxOnPayout(0L, BAND_50K, BANDS));
    }

    @Test
    void sliceAboveFiftyThousandIsTenPercent() {
        // Exactly 50000 + 1000 major -> 1000 at 10% = 100 coins.
        assertEquals(10_000L, JobsBracketTax.taxOnPayout(BAND_50K, 100_000L, BANDS));
        // 49000 + 2000 -> 1000 at 5% (50) + 1000 at 10% (100) = 150 coins.
        assertEquals(15_000L, JobsBracketTax.taxOnPayout(4_900_000L, 200_000L, BANDS));
        // 0 to 60000 -> 35000*5% (1750) + 10000*10% (1000) = 2750 coins.
        assertEquals(275_000L, JobsBracketTax.taxOnPayout(0L, 6_000_000L, BANDS));
    }

    @Test
    void floorDropsFractionalMinor() {
        assertEquals(0L, JobsBracketTax.taxOnPayout(BAND_15K, 1L, BANDS));
        assertEquals(0L, JobsBracketTax.taxOnPayout(BAND_15K, 19L, BANDS));
        assertEquals(1L, JobsBracketTax.taxOnPayout(BAND_15K, 20L, BANDS));
        // 10 minor still in 0% band, 20 minor at 5% -> 1 minor.
        assertEquals(1L, JobsBracketTax.taxOnPayout(BAND_15K - 10L, 30L, BANDS));
        // Cumulative at 4,999,985 is floor(3,499,985 * 5%) = 174,999;
        // at 5,000,025 is 175,000 + floor(25 * 10%) = 175,002 -> delta = 3.
        assertEquals(3L, JobsBracketTax.taxOnPayout(4_999_985L, 40L, BANDS));
    }

    @Test
    void smallSlicesMatchSingleLumpSumExactly() {
        // 0.15 coin (15 minor) x 1000 payouts in the 5% band must equal 150 coin lump sum (750 minor).
        long gross = BAND_15K;
        long totalTax = 0L;
        for (int i = 0; i < 1_000; i++) {
            long sliceTax = JobsBracketTax.taxOnPayout(gross, 15L, BANDS);
            totalTax += sliceTax;
            gross += 15L;
        }
        assertEquals(750L, totalTax);
        assertEquals(JobsBracketTax.taxOnPayout(BAND_15K, 15_000L, BANDS), totalTax);

        // 0.09 coin (9 minor) x 1000 payouts in the 10% band must equal 90 coin lump sum (900 minor).
        long gross10 = BAND_50K;
        long totalTax10 = 0L;
        for (int i = 0; i < 1_000; i++) {
            totalTax10 += JobsBracketTax.taxOnPayout(gross10, 9L, BANDS);
            gross10 += 9L;
        }
        assertEquals(900L, totalTax10);
        assertEquals(JobsBracketTax.taxOnPayout(BAND_50K, 9_000L, BANDS), totalTax10);

        // Sweep across both thresholds in small steps matches cumulativeTax with zero drift.
        long sweepGross = 1_495_000L;
        long sweepTax = 0L;
        for (int i = 0; i < 1_000; i++) {
            sweepTax += JobsBracketTax.taxOnPayout(sweepGross, 3_515L, BANDS);
            sweepGross += 3_515L;
        }
        assertEquals(5_010_000L, sweepGross);
        assertEquals(JobsBracketTax.cumulativeTax(sweepGross, BANDS), sweepTax);
    }

    @Test
    void treasuryOnDeltaAccumulatesAcrossOneMinorTaxes() {
        long taxBefore = 0L;
        long totalTreasury = 0L;
        for (int i = 0; i < 100; i++) {
            long delta = JobsBracketTax.treasuryOnDelta(taxBefore, 1L, 5_000);
            totalTreasury += delta;
            taxBefore += 1L;
            assertEquals(JobsBracketTax.treasuryMinor(taxBefore, 5_000), totalTreasury);
        }
        assertEquals(50L, totalTreasury);

        JobsTaxSettings settings =
                JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, List.of())
                        .settings();
        assertEquals(1L, settings.treasuryOnDelta(1L, 1L));
        assertEquals(0L, settings.treasuryOnDelta(0L, 1L));
    }

    @Test
    void cumulativeTaxAndBracketCrossingsAreExact() {
        assertEquals(0L, JobsBracketTax.cumulativeTax(0L, BANDS));
        assertEquals(0L, JobsBracketTax.cumulativeTax(BAND_15K, BANDS));
        assertEquals(0L, JobsBracketTax.cumulativeTax(BAND_15K + 19L, BANDS));
        assertEquals(1L, JobsBracketTax.cumulativeTax(BAND_15K + 20L, BANDS));
        assertEquals(174_999L, JobsBracketTax.cumulativeTax(BAND_50K - 1L, BANDS));
        assertEquals(175_000L, JobsBracketTax.cumulativeTax(BAND_50K, BANDS));
        assertEquals(175_000L, JobsBracketTax.cumulativeTax(BAND_50K + 9L, BANDS));
        assertEquals(175_001L, JobsBracketTax.cumulativeTax(BAND_50K + 10L, BANDS));

        assertEquals(1L, JobsBracketTax.taxOnPayout(BAND_50K - 1L, 1L, BANDS));
        assertEquals(0L, JobsBracketTax.taxOnPayout(BAND_50K, 9L, BANDS));
        assertEquals(1L, JobsBracketTax.taxOnPayout(BAND_50K + 9L, 1L, BANDS));
        assertEquals(2L, JobsBracketTax.taxOnPayout(BAND_50K - 1L, 11L, BANDS));
        assertEquals(175_001L, JobsBracketTax.taxOnPayout(BAND_15K - 1L, 3_500_011L, BANDS));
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
        assertEquals(List.of(BAND_15K, BAND_50K), THRESHOLDS);
        assertEquals(List.of(BAND_15K), JobsBracketTax.crossed(0L, BAND_15K + 1L, THRESHOLDS));
        assertEquals(List.of(), JobsBracketTax.crossed(BAND_15K, BAND_15K, THRESHOLDS));
        assertEquals(List.of(BAND_15K), JobsBracketTax.crossed(BAND_15K, BAND_15K + 1L, THRESHOLDS));
        assertEquals(List.of(BAND_50K), JobsBracketTax.crossed(BAND_15K + 1L, BAND_50K + 1L, THRESHOLDS));
        assertEquals(List.of(BAND_15K, BAND_50K), JobsBracketTax.crossed(0L, BAND_50K + 1L, THRESHOLDS));
        assertEquals(List.of(), JobsBracketTax.crossed(BAND_50K + 1L, BAND_50K + 100_000L, THRESHOLDS));
        assertEquals(500, JobsBracketTax.rateAfter(BAND_15K, BANDS));
        assertEquals(1_000, JobsBracketTax.rateAfter(BAND_50K, BANDS));
    }

    @Test
    void nextStageDistance() {
        JobsBracketTax.NextStage atTenThousand = JobsBracketTax.nextStage(1_000_000L, BANDS);
        assertEquals(BAND_15K, atTenThousand.boundaryMinor());
        assertEquals(500_000L, atTenThousand.remainingMinor());
        assertEquals(500, atTenThousand.nextRateBps());
        JobsBracketTax.NextStage onFifteenThousand = JobsBracketTax.nextStage(BAND_15K, BANDS);
        assertTrue(onFifteenThousand.onBoundary());
        assertEquals(500, onFifteenThousand.nextRateBps());
        JobsBracketTax.NextStage aboveFifteenThousand = JobsBracketTax.nextStage(BAND_15K + 1L, BANDS);
        assertEquals(BAND_50K, aboveFifteenThousand.boundaryMinor());
        assertEquals(3_499_999L, aboveFifteenThousand.remainingMinor());
        assertEquals(1_000, aboveFifteenThousand.nextRateBps());
        JobsBracketTax.NextStage onFiftyThousand = JobsBracketTax.nextStage(BAND_50K, BANDS);
        assertTrue(onFiftyThousand.onBoundary());
        assertEquals(1_000, onFiftyThousand.nextRateBps());
        assertNull(JobsBracketTax.nextStage(BAND_50K + 1L, BANDS));
        assertEquals("5%", JobsBracketTax.percent(500));
        assertEquals("10%", JobsBracketTax.percent(1000));
    }

    @Test
    void sixHundredMajorParsesToMinor() {
        assertEquals(60_000L, JobsBracketTax.parseMajorToMinor("600", 2));
        assertEquals(60_050L, JobsBracketTax.parseMajorToMinor("600.50", 2));
    }

    @Test
    void badBracketsFallBackToDefaults() throws Exception {
        JobsTaxSettings.Loaded bad =
                JobsTaxSettings.parse(
                        true,
                        5_000,
                        JobsTaxSettings.DEFAULT_TREASURY,
                        2,
                        List.of(Map.of("up-to-major", 500.5d, "rate-bps", 0)));
        assertEquals(1, bad.warnings().size());
        assertSameThreeBands(bad.settings());
        JobsTaxSettings.Loaded defaults =
                JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, List.of());
        assertTrue(defaults.warnings().isEmpty());
        assertSameThreeBands(defaults.settings());
        assertEquals(250L, defaults.settings().treasuryOf(500L));
        assertEquals(250L, defaults.settings().burnOf(500L));
        String yaml = Files.readString(Path.of("src/main/resources/config.yml"));
        assertTrue(yaml.contains("treasury-share-bps: 5000"));
        assertTrue(yaml.contains("up-to-major: 15000"));
        assertTrue(yaml.contains("up-to-major: 50000"));
        JobsTaxSettings.Loaded fromFile =
                JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, readBrackets(yaml));
        assertTrue(fromFile.warnings().isEmpty(), fromFile.warnings().toString());
        assertEquals(JobsBracketTax.defaults(2), fromFile.settings().brackets());
    }

    private static void assertSameThreeBands(JobsTaxSettings settings) {
        assertEquals(JobsBracketTax.defaults(2), settings.brackets());
        assertEquals(0L, settings.taxOn(0L, BAND_15K));
        assertEquals(5_000L, settings.taxOn(BAND_15K, 100_000L));
        assertEquals(175_000L, settings.taxOn(0L, BAND_50K));
        assertEquals(275_000L, settings.taxOn(0L, 6_000_000L));
    }

    private static List<Map<String, Object>> readBrackets(String yaml) {
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> current = null;
        boolean in = false;
        for (String raw : yaml.split("\\R")) {
            if ("brackets:".equals(raw.trim())) {
                in = true;
                continue;
            }
            if (!in) {
                continue;
            }
            if (!raw.startsWith("    ")) {
                break;
            }
            String line = raw.trim();
            if (line.startsWith("- ")) {
                if (current != null) {
                    rows.add(current);
                }
                current = new LinkedHashMap<>();
                line = line.substring(2).trim();
            }
            if (current == null || line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (!value.isEmpty()) {
                current.put(key, Integer.valueOf(value));
            }
        }
        if (current != null) {
            rows.add(current);
        }
        return rows;
    }
}
