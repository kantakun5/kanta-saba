package dev.fugu.rpg.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class JobsPapiConsistencyTest {
    @Test
    void zeroJobsIsTheMeasuredNoneAnswer() {
        assertEquals(Optional.of(List.of()), JobsPapiConsistency.parseJobNames("None"));
        assertEquals(Optional.of(List.of()), JobsPapiConsistency.parseJobNames(" none "));
    }

    @Test
    void singleAndMultipleJobsKeepJoinOrder() {
        assertEquals(
                Optional.of(List.of("Miner")), JobsPapiConsistency.parseJobNames("Miner"));
        // 2026-11-15 spike: multiple names are join order, not level or name order.
        assertEquals(
                Optional.of(List.of("Builder", "Miner")),
                JobsPapiConsistency.parseJobNames("Builder, Miner"));
        assertEquals(
                Optional.of(List.of("Woodcutter", "Miner", "Farmer")),
                JobsPapiConsistency.parseJobNames(" Woodcutter , Miner ,Farmer "));
    }

    @Test
    void literalPlaceholderIsUnavailableNotAJobName() {
        assertTrue(JobsPapiConsistency.parseJobNames("%jobsr_user_jobs_clean%").isEmpty());
        assertTrue(JobsPapiConsistency.parseJobNames("%jobs_*%").isEmpty());
        assertTrue(JobsPapiConsistency.parseJobNames("").isEmpty());
        assertTrue(JobsPapiConsistency.parseJobNames(null).isEmpty());
    }

    @Test
    void mixedNoneIsInconsistentAndUnavailable() {
        assertTrue(JobsPapiConsistency.parseJobNames("None, Miner").isEmpty());
        assertTrue(JobsPapiConsistency.parseJobNames("Miner, None").isEmpty());
    }

    @Test
    void agreementIgnoresOrderButNotMembers() {
        List<JoinedJob> api =
                List.of(new JoinedJob("Miner", "MNR", 12), new JoinedJob("Builder", "BLD", 3));
        assertTrue(JobsPapiConsistency.agree(List.of("Builder", "Miner"), api));
        assertTrue(JobsPapiConsistency.agree(List.of("miner", " builder "), api));
        assertFalse(JobsPapiConsistency.agree(List.of("Miner"), api));
        assertFalse(JobsPapiConsistency.agree(List.of("Miner", "Builder", "Farmer"), api));
        assertFalse(JobsPapiConsistency.agree(List.of("Miner", "Farmer"), api));
        assertFalse(JobsPapiConsistency.agree(List.of("Miner", "Miner"), api));
        assertFalse(JobsPapiConsistency.agree(List.of("Miner", "Builder"), List.of()));
    }

    @Test
    void zeroJobsAgreesWithAnEmptyApiList() {
        assertTrue(JobsPapiConsistency.agree(List.of(), List.of()));
    }
}
