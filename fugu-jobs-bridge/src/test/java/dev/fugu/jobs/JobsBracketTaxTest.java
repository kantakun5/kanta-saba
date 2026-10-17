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

    @Test
    void zeroThroughTwoThousandIsUntaxed() {
        assertEquals(0L, JobsBracketTax.taxOnPayout(0L, 200_000L, BANDS));
        assertEquals(0L, JobsBracketTax.taxOnPayout(100_000L, 100_000L, BANDS));
    }

    @Test
    void onlyTheSliceAboveTwoThousandIsFivePercent() {
        // 2000 + 1000 major → 1000 at 5% = 50 coins.
        assertEquals(5_000L, JobsBracketTax.taxOnPayout(200_000L, 100_000L, BANDS));
        // Exactly 6000 stays in the 5% band: 4000 at 5% = 200 coins.
        assertEquals(20_000L, JobsBracketTax.taxOnPayout(0L, 600_000L, BANDS));
    }

    @Test
    void sliceAboveSixThousandIsTenPercent() {
        // Exactly 6000 + 1000 major → 1000 at 10% = 100 coins.
        assertEquals(10_000L, JobsBracketTax.taxOnPayout(600_000L, 100_000L, BANDS));
        // 5000 + 2000 → 1000 at 5% and 1000 at 10% = 150 coins.
        assertEquals(15_000L, JobsBracketTax.taxOnPayout(500_000L, 200_000L, BANDS));
        // Exactly 12000: 200 coins at 5% and 600 coins at 10% = 800 coins.
        assertEquals(80_000L, JobsBracketTax.taxOnPayout(0L, 1_200_000L, BANDS));
    }

    @Test
    void sliceAboveTwelveThousandIsTwentyPercent() {
        // 12000 + 1000 major → 1000 at 20% = 200 coins.
        assertEquals(20_000L, JobsBracketTax.taxOnPayout(1_200_000L, 100_000L, BANDS));
        // 11000 + 2000 → 1000 at 10% and 1000 at 20% = 300 coins.
        assertEquals(30_000L, JobsBracketTax.taxOnPayout(1_100_000L, 200_000L, BANDS));
        // 0 to 13000 → 200 + 600 + 200 = 1000 coins.
        assertEquals(100_000L, JobsBracketTax.taxOnPayout(0L, 1_300_000L, BANDS));
    }

    @Test
    void floorDropsFractionalMinor() {
        assertEquals(0L, JobsBracketTax.taxOnPayout(200_000L, 1L, BANDS));
        assertEquals(0L, JobsBracketTax.taxOnPayout(200_000L, 19L, BANDS));
        assertEquals(1L, JobsBracketTax.taxOnPayout(200_000L, 20L, BANDS));
        // 10 minor still in the 0% band, 20 minor at 5% → 1 minor.
        assertEquals(1L, JobsBracketTax.taxOnPayout(199_990L, 30L, BANDS));
        // 15 minor at 10% floors to 1; 25 minor at 20% floors to 5.
        assertEquals(6L, JobsBracketTax.taxOnPayout(1_199_985L, 40L, BANDS));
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
        assertEquals(List.of(200_000L), JobsBracketTax.crossed(0L, 200_001L, THRESHOLDS));
        assertEquals(List.of(), JobsBracketTax.crossed(200_000L, 200_000L, THRESHOLDS));
        assertEquals(List.of(200_000L), JobsBracketTax.crossed(200_000L, 200_001L, THRESHOLDS));
        assertEquals(List.of(600_000L), JobsBracketTax.crossed(200_001L, 600_001L, THRESHOLDS));
        assertEquals(
                List.of(200_000L, 600_000L, 1_200_000L),
                JobsBracketTax.crossed(0L, 1_200_001L, THRESHOLDS));
        assertEquals(List.of(), JobsBracketTax.crossed(1_200_001L, 1_300_000L, THRESHOLDS));
        assertEquals(500, JobsBracketTax.rateAfter(200_000L, BANDS));
        assertEquals(1_000, JobsBracketTax.rateAfter(600_000L, BANDS));
        assertEquals(2_000, JobsBracketTax.rateAfter(1_200_000L, BANDS));
    }

    @Test
    void nextStageDistance() {
        JobsBracketTax.NextStage atOneThousand = JobsBracketTax.nextStage(100_000L, BANDS);
        assertEquals(200_000L, atOneThousand.boundaryMinor());
        assertEquals(100_000L, atOneThousand.remainingMinor());
        assertEquals(500, atOneThousand.nextRateBps());
        JobsBracketTax.NextStage onTwoThousand = JobsBracketTax.nextStage(200_000L, BANDS);
        assertTrue(onTwoThousand.onBoundary());
        assertEquals(500, onTwoThousand.nextRateBps());
        JobsBracketTax.NextStage aboveTwoThousand = JobsBracketTax.nextStage(200_001L, BANDS);
        assertEquals(600_000L, aboveTwoThousand.boundaryMinor());
        assertEquals(399_999L, aboveTwoThousand.remainingMinor());
        assertEquals(1_000, aboveTwoThousand.nextRateBps());
        JobsBracketTax.NextStage onSixThousand = JobsBracketTax.nextStage(600_000L, BANDS);
        assertTrue(onSixThousand.onBoundary());
        assertEquals(1_000, onSixThousand.nextRateBps());
        JobsBracketTax.NextStage aboveSixThousand = JobsBracketTax.nextStage(600_001L, BANDS);
        assertEquals(1_200_000L, aboveSixThousand.boundaryMinor());
        assertEquals(599_999L, aboveSixThousand.remainingMinor());
        assertEquals(2_000, aboveSixThousand.nextRateBps());
        assertTrue(JobsBracketTax.nextStage(1_200_000L, BANDS).onBoundary());
        assertNull(JobsBracketTax.nextStage(1_200_001L, BANDS));
        assertEquals("5%", JobsBracketTax.percent(500));
        assertEquals("10%", JobsBracketTax.percent(1000));
        assertEquals("20%", JobsBracketTax.percent(2000));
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
        assertSameFourBands(bad.settings());
        JobsTaxSettings.Loaded defaults =
                JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, List.of());
        assertTrue(defaults.warnings().isEmpty());
        assertSameFourBands(defaults.settings());
        assertEquals(250L, defaults.settings().treasuryOf(500L));
        assertEquals(250L, defaults.settings().burnOf(500L));
        String yaml = Files.readString(Path.of("src/main/resources/config.yml"));
        assertTrue(yaml.contains("treasury-share-bps: 5000"));
        JobsTaxSettings.Loaded fromFile =
                JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, readBrackets(yaml));
        assertTrue(fromFile.warnings().isEmpty(), fromFile.warnings().toString());
        assertEquals(JobsBracketTax.defaults(2), fromFile.settings().brackets());
    }

    private static void assertSameFourBands(JobsTaxSettings settings) {
        assertEquals(JobsBracketTax.defaults(2), settings.brackets());
        assertEquals(0L, settings.taxOn(0L, 200_000L));
        assertEquals(5_000L, settings.taxOn(200_000L, 100_000L));
        assertEquals(20_000L, settings.taxOn(0L, 600_000L));
        assertEquals(80_000L, settings.taxOn(0L, 1_200_000L));
        assertEquals(100_000L, settings.taxOn(0L, 1_300_000L));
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
