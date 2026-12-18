package dev.fugu.api.skill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.skill.LifeSkillService.ActivityRecordResult;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordStatus;
import dev.fugu.api.skill.LifeSkillService.BackfillRequest;
import dev.fugu.api.skill.LifeSkillService.BranchOutcome;
import dev.fugu.api.skill.LifeSkillService.BranchState;
import dev.fugu.api.skill.LifeSkillService.CanonicalParentId;
import dev.fugu.api.skill.LifeSkillService.LifeActivityEvent;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.api.skill.LifeSkillService.LifeProfileSnapshot;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeSkillServiceTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private static CanonicalParentId parent() {
        return new CanonicalParentId("life", "solo", List.of("fugu_life", "op_1"));
    }

    private static LifeActivityEvent event() {
        return new LifeActivityEvent(
                "fugu_life",
                "op_1",
                parent(),
                Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP),
                PLAYER,
                LifeJobKey.MINER,
                "miner_stone",
                1,
                Instant.parse("2026-12-13T00:00:00Z"),
                1,
                "0".repeat(64));
    }

    @Test
    void exactlyTenNestedTypes() {
        assertEquals(10, LifeSkillService.class.getDeclaredClasses().length);
    }

    @Test
    void jobKeysAreStableZeroToSixWithJapaneseNames() {
        LifeJobKey[] jobs = LifeJobKey.values();
        assertEquals(7, jobs.length);
        assertEquals("採掘師", LifeJobKey.MINER.displayName());
        assertEquals("農林料理師", LifeJobKey.HARVESTER_CHEF.displayName());
        assertEquals("漁師", LifeJobKey.ANGLER.displayName());
        assertEquals("鍛冶職人", LifeJobKey.BLACKSMITH.displayName());
        assertEquals("錬金術師", LifeJobKey.ALCHEMIST.displayName());
        assertEquals("建築士", LifeJobKey.ARCHITECT.displayName());
        assertEquals("探検家", LifeJobKey.EXPLORER.displayName());
        for (int i = 0; i < jobs.length; i++) {
            assertEquals(i, jobs[i].ordinal());
            assertEquals(i, jobs[i].stableId());
            assertEquals(jobs[i], LifeJobKey.fromStableId(i));
        }
        assertThrows(IllegalArgumentException.class, () -> LifeJobKey.fromStableId(7));
        assertThrows(IllegalArgumentException.class, () -> LifeJobKey.fromStableId(-1));
    }

    @Test
    void enumShapesAreFixed() {
        assertEquals(
                List.of(
                        RewardBranch.COIN_PAYOUT,
                        RewardBranch.JOB_XP,
                        RewardBranch.QUEST_PROGRESS,
                        RewardBranch.RUNE_XP,
                        RewardBranch.BYPRODUCT),
                List.of(RewardBranch.values()));
        assertEquals(10, ActivityRecordStatus.values().length);
        assertEquals(ActivityRecordStatus.UNCONNECTED, ActivityRecordStatus.values()[0]);
        assertEquals(ActivityRecordStatus.QUARANTINED_CONFLICT, ActivityRecordStatus.values()[9]);
        assertEquals(
                List.of(
                        BranchState.COMPLETED,
                        BranchState.RESERVED_UNFINISHED,
                        BranchState.PENDING_NOT_APPLIED,
                        BranchState.REJECTED_NOT_ELIGIBLE,
                        BranchState.PENDING_OUTCOME_UNKNOWN,
                        BranchState.UNKNOWN_QUARANTINED,
                        BranchState.QUARANTINED_CONFLICT),
                List.of(BranchState.values()));
    }

    @Test
    void canonicalStringMatchesSpecExamples() {
        assertEquals("life:solo:v1:2:9/fugu_life:4/op_1", parent().canonicalString());
        String castUuid = "123e4567-e89b-42d3-a456-426614174000";
        assertEquals(
                "fishing:cast:v1:1:36/" + castUuid,
                new CanonicalParentId("fishing", "cast", List.of(castUuid)).canonicalString());
        assertEquals(
                "cooking:dish:v1:1:36/" + castUuid,
                new CanonicalParentId("cooking", "dish", List.of(castUuid)).canonicalString());
        assertEquals(
                "crop:harvest:v1:1:36/" + castUuid,
                new CanonicalParentId("crop", "harvest", List.of(castUuid)).canonicalString());
    }

    @Test
    void canonicalStringIsInjectiveAndBounded() {
        CanonicalParentId left = new CanonicalParentId("life", "solo", List.of("a.b", "c"));
        CanonicalParentId right = new CanonicalParentId("life", "solo", List.of("a", "b.c"));
        assertFalse(left.canonicalString().equals(right.canonicalString()));

        CanonicalParentId max =
                new CanonicalParentId(
                        "a".repeat(24),
                        "b".repeat(24),
                        List.of("c".repeat(64), "d".repeat(64), "e".repeat(64), "f".repeat(64)));
        assertEquals(326, max.canonicalString().length());
        assertEquals(326, CanonicalParentId.MAX_CANONICAL_LENGTH);
    }

    @Test
    void canonicalParentIdRejectsInvalidShapes() {
        assertThrows(
                NullPointerException.class, () -> new CanonicalParentId(null, "solo", List.of("x")));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CanonicalParentId("Life", "solo", List.of("x")));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CanonicalParentId("l", "solo", List.of("x")));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CanonicalParentId("a".repeat(25), "solo", List.of("x")));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CanonicalParentId("life", "so lo", List.of("x")));
        assertThrows(
                IllegalArgumentException.class, () -> new CanonicalParentId("life", "solo", List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CanonicalParentId("life", "solo", List.of("a", "b", "c", "d", "e")));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CanonicalParentId("life", "solo", List.of("")));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CanonicalParentId("life", "solo", List.of("a:b")));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CanonicalParentId("life", "solo", List.of("a/b")));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CanonicalParentId("life", "solo", List.of("a b")));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CanonicalParentId("life", "solo", List.of("x".repeat(65))));
    }

    @Test
    void canonicalParentIdDefensivelyCopiesComponents() {
        List<String> components = new ArrayList<>(List.of("op_1"));
        CanonicalParentId id = new CanonicalParentId("life", "solo", components);
        components.clear();
        assertEquals(List.of("op_1"), id.components());
        assertThrows(UnsupportedOperationException.class, () -> id.components().add("x"));
    }

    @Test
    void branchOutcomeResultIdNullabilityIsStrict() {
        BranchOutcome completed =
                new BranchOutcome(RewardBranch.JOB_XP, BranchState.COMPLETED, "result-1");
        assertEquals("result-1", completed.resultId());
        assertThrows(
                IllegalArgumentException.class,
                () -> new BranchOutcome(RewardBranch.JOB_XP, BranchState.COMPLETED, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BranchOutcome(RewardBranch.JOB_XP, BranchState.COMPLETED, ""));
        for (BranchState state : BranchState.values()) {
            if (state == BranchState.COMPLETED) {
                continue;
            }
            BranchOutcome outcome = new BranchOutcome(RewardBranch.JOB_XP, state, null);
            assertEquals(state, outcome.state());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new BranchOutcome(RewardBranch.JOB_XP, state, "leaked"));
        }
        assertThrows(
                NullPointerException.class,
                () -> new BranchOutcome(null, BranchState.COMPLETED, "r"));
    }

    @Test
    void reasonCodeClosedSetHasExactlyTwentyCodes() {
        Set<String> expected =
                Set.of(
                        "OK",
                        "DUPLICATE",
                        "DUPLICATE_CROSS_SOURCE",
                        "MIXED_PARTIAL_BRANCHES",
                        "LOCAL_COMMIT_OUTCOME_UNKNOWN",
                        "TEMPORARY_QUERY_UNAVAILABLE",
                        "CLOCK_REGRESSION_BLOCKED",
                        "CORE_MAINTENANCE_BLOCKED",
                        "QUEST_CATALOG_VERSION_UNAVAILABLE",
                        "SOURCE_NOT_REGISTERED",
                        "INVALID_PARENT_ID",
                        "INVALID_EVENT_PAYLOAD",
                        "PARENT_NOT_FOUND",
                        "EMPTY_BRANCHES",
                        "BRANCH_NOT_ELIGIBLE",
                        "USE_BACKFILL_PATH",
                        "PARENT_CONFLICT",
                        "ALREADY_QUARANTINED",
                        "UNRESOLVED_PARENT_OR_MOCK_STATE",
                        "QUEST_SET_QUARANTINED");
        assertEquals(20, ActivityRecordResult.REASON_CODES.size());
        assertEquals(expected, ActivityRecordResult.REASON_CODES);
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActivityRecordResult(
                                ActivityRecordStatus.REJECTED,
                                "REQUEST_ID_CONFLICT",
                                "life:solo:v1:1:2/op",
                                Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActivityRecordResult(
                                ActivityRecordStatus.REJECTED,
                                "WHATEVER",
                                "life:solo:v1:1:2/op",
                                Map.of()));
    }

    @Test
    void activityRecordResultEnforcesStatusReasonPairing() {
        String canonical = parent().canonicalString();
        // Allowed pairings fixed by section 3.4.
        new ActivityRecordResult(ActivityRecordStatus.ACCEPTED, "OK", canonical, Map.of());
        new ActivityRecordResult(ActivityRecordStatus.DUPLICATE, "DUPLICATE", canonical, Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.DUPLICATE_CROSS_SOURCE,
                "DUPLICATE_CROSS_SOURCE",
                canonical,
                Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.MIXED_PARTIAL_BRANCHES,
                "MIXED_PARTIAL_BRANCHES",
                canonical,
                Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.REJECTED, "BRANCH_NOT_ELIGIBLE", canonical, Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.REJECTED, "USE_BACKFILL_PATH", canonical, Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.TEMPORARILY_BLOCKED,
                "QUEST_CATALOG_VERSION_UNAVAILABLE",
                canonical,
                Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.TEMPORARILY_BLOCKED,
                "CLOCK_REGRESSION_BLOCKED",
                canonical,
                Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.PENDING_OUTCOME_UNKNOWN,
                "LOCAL_COMMIT_OUTCOME_UNKNOWN",
                canonical,
                Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.PENDING_OUTCOME_UNKNOWN,
                "TEMPORARY_QUERY_UNAVAILABLE",
                canonical,
                Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.QUARANTINED_CONFLICT, "PARENT_CONFLICT", canonical, Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.QUARANTINED_CONFLICT, "ALREADY_QUARANTINED", canonical, Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.UNKNOWN_QUARANTINED,
                "UNRESOLVED_PARENT_OR_MOCK_STATE",
                canonical,
                Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.UNKNOWN_QUARANTINED,
                "QUEST_SET_QUARANTINED",
                canonical,
                Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.UNKNOWN_QUARANTINED, "ALREADY_QUARANTINED", canonical, Map.of());
        new ActivityRecordResult(
                ActivityRecordStatus.UNCONNECTED, "SOURCE_NOT_REGISTERED", canonical, Map.of());
        // Mismatched pairings are rejected.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActivityRecordResult(
                                ActivityRecordStatus.ACCEPTED, "DUPLICATE", canonical, Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActivityRecordResult(
                                ActivityRecordStatus.REJECTED, "OK", canonical, Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActivityRecordResult(
                                ActivityRecordStatus.TEMPORARILY_BLOCKED,
                                "PARENT_CONFLICT",
                                canonical,
                                Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActivityRecordResult(
                                ActivityRecordStatus.PENDING_OUTCOME_UNKNOWN,
                                "OK",
                                canonical,
                                Map.of()));
    }

    @Test
    void activityRecordResultValidatesCanonicalAndBranchKeys() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActivityRecordResult(
                                ActivityRecordStatus.ACCEPTED, "OK", "", Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActivityRecordResult(
                                ActivityRecordStatus.ACCEPTED, "OK", "x".repeat(327), Map.of()));
        BranchOutcome outcome =
                new BranchOutcome(RewardBranch.JOB_XP, BranchState.COMPLETED, "r1");
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActivityRecordResult(
                                ActivityRecordStatus.ACCEPTED,
                                "OK",
                                "life:solo:v1:1:2/op",
                                Map.of(RewardBranch.COIN_PAYOUT, outcome)));

        Map<RewardBranch, BranchOutcome> copyTarget = new HashMap<>();
        copyTarget.put(RewardBranch.JOB_XP, outcome);
        ActivityRecordResult result =
                new ActivityRecordResult(
                        ActivityRecordStatus.DUPLICATE,
                        "DUPLICATE",
                        "life:solo:v1:1:2/op",
                        copyTarget);
        copyTarget.clear();
        assertEquals(1, result.branchOutcomes().size());
        assertEquals(outcome, result.branchOutcomes().get(RewardBranch.JOB_XP));
    }

    @Test
    void profileSnapshotValidation() {
        EnumMap<LifeJobKey, Integer> levels = new EnumMap<>(LifeJobKey.class);
        EnumMap<LifeJobKey, Long> xp = new EnumMap<>(LifeJobKey.class);
        levels.put(LifeJobKey.MINER, 10);
        xp.put(LifeJobKey.MINER, 2540L);
        LifeProfileSnapshot snapshot =
                new LifeProfileSnapshot(
                        PLAYER, List.of(LifeJobKey.MINER, LifeJobKey.BLACKSMITH), levels, xp);
        assertEquals(10, snapshot.levels().get(LifeJobKey.MINER));

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LifeProfileSnapshot(
                                PLAYER,
                                List.of(
                                        LifeJobKey.MINER,
                                        LifeJobKey.ANGLER,
                                        LifeJobKey.EXPLORER),
                                levels,
                                xp));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new LifeProfileSnapshot(
                                PLAYER,
                                List.of(LifeJobKey.MINER, LifeJobKey.MINER),
                                levels,
                                xp));
        EnumMap<LifeJobKey, Integer> badLevels = new EnumMap<>(LifeJobKey.class);
        badLevels.put(LifeJobKey.MINER, 0);
        assertThrows(
                IllegalArgumentException.class,
                () -> new LifeProfileSnapshot(PLAYER, List.of(), badLevels, xp));
        EnumMap<LifeJobKey, Integer> badLevels2 = new EnumMap<>(LifeJobKey.class);
        badLevels2.put(LifeJobKey.MINER, 101);
        assertThrows(
                IllegalArgumentException.class,
                () -> new LifeProfileSnapshot(PLAYER, List.of(), badLevels2, xp));
        EnumMap<LifeJobKey, Long> badXp = new EnumMap<>(LifeJobKey.class);
        badXp.put(LifeJobKey.MINER, -1L);
        assertThrows(
                IllegalArgumentException.class,
                () -> new LifeProfileSnapshot(PLAYER, List.of(), levels, badXp));
        EnumMap<LifeJobKey, Long> otherXp = new EnumMap<>(LifeJobKey.class);
        otherXp.put(LifeJobKey.ANGLER, 0L);
        assertThrows(
                IllegalArgumentException.class,
                () -> new LifeProfileSnapshot(PLAYER, List.of(), levels, otherXp));
    }

    @Test
    void eventAndBackfillCarriersCopyAndAllowServiceLevelRejections() {
        LifeActivityEvent event = event();
        assertEquals(2, event.requestedBranches().size());
        // Semantically invalid payloads stay constructible so the service layer can report
        // REJECTED (INVALID_EVENT_PAYLOAD / EMPTY_BRANCHES) through the typed API.
        LifeActivityEvent invalid =
                new LifeActivityEvent(
                        "BAD SOURCE",
                        "",
                        parent(),
                        Set.of(),
                        PLAYER,
                        LifeJobKey.MINER,
                        "",
                        0,
                        Instant.parse("2026-12-13T00:00:00Z"),
                        0,
                        "not-a-digest");
        assertEquals(0, invalid.count());
        assertEquals(0, invalid.evidenceVersion());
        assertTrue(invalid.requestedBranches().isEmpty());

        BackfillRequest request =
                new BackfillRequest("fugu_life", parent(), Set.of(), PLAYER, "0".repeat(64));
        assertTrue(request.missingBranches().isEmpty());
    }

    @Test
    void noopGrantsNoBenefitAndReportsUnconnected() {
        LifeSkillService noop = LifeSkillService.NOOP;
        assertEquals(1, noop.getJobLevel(PLAYER, LifeJobKey.MINER));
        assertEquals(1, noop.getJobLevel(PLAYER, LifeJobKey.EXPLORER));
        assertFalse(noop.isMainJob(PLAYER, LifeJobKey.MINER));
        assertEquals(List.of(), noop.getMainJobs(PLAYER));

        LifeProfileSnapshot profile = noop.getProfile(PLAYER);
        assertEquals(PLAYER, profile.playerId());
        assertEquals(List.of(), profile.mainJobs());
        assertEquals(7, profile.levels().size());
        assertEquals(7, profile.totalXp().size());
        for (LifeJobKey job : LifeJobKey.values()) {
            assertEquals(1, profile.levels().get(job));
            assertEquals(0L, profile.totalXp().get(job));
        }

        ActivityRecordResult recorded = noop.recordActivity(event());
        assertEquals(ActivityRecordStatus.UNCONNECTED, recorded.status());
        assertEquals("SOURCE_NOT_REGISTERED", recorded.reasonCode());
        assertEquals(parent().canonicalString(), recorded.canonicalParentId());
        assertEquals(2, recorded.branchOutcomes().size());
        assertEquals(
                BranchState.PENDING_NOT_APPLIED,
                recorded.branchOutcomes().get(RewardBranch.COIN_PAYOUT).state());

        ActivityRecordResult backfilled =
                noop.backfillReservedBranches(
                        new BackfillRequest(
                                "fugu_fishing",
                                parent(),
                                Set.of(RewardBranch.JOB_XP),
                                PLAYER,
                                "0".repeat(64)));
        assertEquals(ActivityRecordStatus.UNCONNECTED, backfilled.status());
        assertEquals(
                BranchState.PENDING_NOT_APPLIED,
                backfilled.branchOutcomes().get(RewardBranch.JOB_XP).state());

        assertThrows(NullPointerException.class, () -> noop.recordActivity(null));
        assertThrows(NullPointerException.class, () -> noop.backfillReservedBranches(null));
        assertThrows(NullPointerException.class, () -> noop.getProfile(null));
    }
}
