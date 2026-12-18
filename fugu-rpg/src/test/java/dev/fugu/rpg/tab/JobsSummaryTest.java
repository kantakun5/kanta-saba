package dev.fugu.rpg.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class JobsSummaryTest {
    private static final JoinedJob MINER = new JoinedJob("Miner", "MNR", 12);
    private static final JoinedJob WOODCUTTER = new JoinedJob("Woodcutter", "WDC", 3);

    @Test
    void savedChoiceWinsWhileJoined() {
        Optional<JoinedJob> rep =
                JobsSummary.representative(List.of(MINER, WOODCUTTER), "woodcutter");
        assertTrue(rep.isPresent());
        assertEquals("Woodcutter", rep.get().name());
    }

    @Test
    void invalidChoiceFallsBackToFirstWithoutDroppingTheSavedValue() {
        Optional<JoinedJob> rep =
                JobsSummary.representative(List.of(MINER, WOODCUTTER), "Farmer");
        assertTrue(rep.isPresent());
        assertEquals("Miner", rep.get().name());
    }

    @Test
    void noJobsHasNoRepresentative() {
        assertTrue(JobsSummary.representative(List.of(), "Miner").isEmpty());
    }

    @Test
    void labelCarriesTheLevelButNeverInventsZero() {
        assertEquals("MNR Lv12", JobsSummary.label(List.of(MINER), MINER));
        JoinedJob noLevel = new JoinedJob("Miner", "MNR", -1);
        assertEquals("MNR", JobsSummary.label(List.of(noLevel), noLevel));
    }

    @Test
    void duplicateShortNameFallsBackToTheCanonicalName() {
        JoinedJob a = new JoinedJob("Miner", "Same", 1);
        JoinedJob b = new JoinedJob("Mason", "same", 2);
        assertEquals("Miner Lv1", JobsSummary.label(List.of(a, b), a));
        assertFalse(JobsSummary.uniqueShortName(List.of(a, b), "same"));
    }

    @Test
    void blankShortNameUsesTheCanonicalName() {
        JoinedJob job = new JoinedJob("Miner", "", 7);
        assertEquals("Miner Lv7", JobsSummary.label(List.of(job), job));
    }

    @Test
    void defaultIsTheFirstJoinedJobNotTheHighestLevelOrNameOrder() {
        // 2026-11-15 spike: the Jobs API list is join order. Woodcutter joined first and is level
        // 40; Miner joined later and is level 2. The default must be Woodcutter, not Miner.
        JoinedJob woodcutter = new JoinedJob("Woodcutter", "WDC", 40);
        JoinedJob miner = new JoinedJob("Miner", "MNR", 2);
        Optional<JoinedJob> rep =
                JobsSummary.representative(List.of(woodcutter, miner), "");
        assertTrue(rep.isPresent());
        assertEquals("Woodcutter", rep.get().name());
        assertEquals("WDC Lv40", JobsSummary.label(List.of(woodcutter, miner), rep.get()));
    }

    @Test
    void singleJobSummaryHasNoZeroCountSuffix() {
        String summary = JobsSummary.summary(List.of(MINER), MINER);
        assertEquals("MNR Lv12", summary);
        assertFalse(summary.contains("他"));
        assertFalse(summary.contains("+0"));
    }

    @Test
    void singleJobCommandTextIsTheRepresentativeAlone() {
        assertEquals("MNR Lv12", JobsSummary.summaryWithSource(List.of(MINER), MINER, "先頭"));
        assertFalse(JobsSummary.summaryWithSource(List.of(MINER), MINER, "選択").contains("("));
    }

    @Test
    void multipleJobCommandTextKeepsCountAndSource() {
        assertEquals(
                "MNR Lv12 他1件 (先頭)",
                JobsSummary.summaryWithSource(List.of(MINER, WOODCUTTER), MINER, "先頭"));
        assertEquals(
                "WDC Lv3 他1件 (選択)",
                JobsSummary.summaryWithSource(List.of(MINER, WOODCUTTER), WOODCUTTER, "選択"));
    }

    @Test
    void multipleJobSummaryKeepsTheOtherCount() {
        assertEquals("MNR Lv12 他1件", JobsSummary.summary(List.of(MINER, WOODCUTTER), MINER));
        JoinedJob farmer = new JoinedJob("Farmer", "FRM", 4);
        assertEquals(
                "MNR Lv12 他2件",
                JobsSummary.summary(List.of(MINER, WOODCUTTER, farmer), MINER));
    }

    @Test
    void otherCountNeverGoesNegative() {
        assertEquals(0, JobsSummary.otherCount(List.of()));
        assertEquals(0, JobsSummary.otherCount(List.of(MINER)));
        assertEquals(1, JobsSummary.otherCount(List.of(MINER, WOODCUTTER)));
    }
}
