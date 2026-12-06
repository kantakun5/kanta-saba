package dev.fugu.rpg.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import dev.fugu.rpg.tab.JobsTabCache.ReadStatus;
import dev.fugu.rpg.tab.JobsTabCache.Snapshot;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class JobsSnapshotBuilderTest {
    private static final long NOW = 1_000L;
    private static final List<JoinedJob> API_JOBS =
            List.of(new JoinedJob("Woodcutter", "WDC", 40), new JoinedJob("Miner", "MNR", 2));

    @Test
    void apiReadIsOkWhenPapiIsUnavailable() {
        Snapshot snapshot =
                JobsSnapshotBuilder.fromRead(Optional.of(API_JOBS), Optional.empty(), NOW);
        assertEquals(ReadStatus.OK, snapshot.status());
        assertEquals(API_JOBS, snapshot.jobs());
    }

    @Test
    void apiReadIsOkWhenPapiAgreesInAnotherOrder() {
        Snapshot snapshot =
                JobsSnapshotBuilder.fromRead(
                        Optional.of(API_JOBS), Optional.of(List.of("Miner", "Woodcutter")), NOW);
        assertEquals(ReadStatus.OK, snapshot.status());
        assertEquals(API_JOBS, snapshot.jobs(), "API order (join order) must be kept");
    }

    @Test
    void disagreementMasksTheRowWithoutInventingNames() {
        Snapshot snapshot =
                JobsSnapshotBuilder.fromRead(
                        Optional.of(API_JOBS), Optional.of(List.of("Miner")), NOW);
        assertEquals(ReadStatus.UNCERTAIN, snapshot.status());
        assertEquals(API_JOBS, snapshot.jobs());
    }

    @Test
    void apiFailureUsesJobsOwnNamesAsNameOnlyFallback() {
        Snapshot snapshot =
                JobsSnapshotBuilder.fromRead(
                        Optional.empty(), Optional.of(List.of("Builder", "Miner")), NOW);
        assertEquals(ReadStatus.OK, snapshot.status());
        assertEquals(2, snapshot.jobs().size());
        assertEquals("Builder", snapshot.jobs().get(0).name());
        assertEquals("Miner", snapshot.jobs().get(1).name());
        assertEquals(-1, snapshot.jobs().get(0).level());
        assertEquals("", snapshot.jobs().get(0).shortName());
    }

    @Test
    void apiFailureWithKnownZeroJobsIsNotAFailedLookup() {
        Snapshot snapshot =
                JobsSnapshotBuilder.fromRead(Optional.empty(), Optional.of(List.of()), NOW);
        assertEquals(ReadStatus.OK, snapshot.status());
        assertTrue(snapshot.jobs().isEmpty());
    }

    @Test
    void apiFailureWithoutAPapiAnswerIsQuestionMark() {
        Snapshot snapshot =
                JobsSnapshotBuilder.fromRead(Optional.empty(), Optional.empty(), NOW);
        assertEquals(ReadStatus.FAILED, snapshot.status());
    }

    @Test
    void papiNoneWithAnApiAnswerIsADisagreement() {
        Snapshot snapshot =
                JobsSnapshotBuilder.fromRead(Optional.of(API_JOBS), Optional.of(List.of()), NOW);
        assertEquals(ReadStatus.UNCERTAIN, snapshot.status());
    }

    @Test
    void zeroJobsOnBothSidesIsOkAndNotEmptyFailure() {
        Snapshot snapshot =
                JobsSnapshotBuilder.fromRead(
                        Optional.of(List.of()), Optional.of(List.of()), NOW);
        assertEquals(ReadStatus.OK, snapshot.status());
        assertTrue(snapshot.jobs().isEmpty());
    }
}
