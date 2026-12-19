package dev.fugu.api.skill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.skill.LifeSkillService.ActivityRecordResult;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordStatus;
import dev.fugu.api.skill.LifeSkillService.BranchOutcome;
import dev.fugu.api.skill.LifeSkillService.BranchState;
import dev.fugu.api.skill.LifeSkillService.LifeActivityEvent;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * B-268: {@link BossProcessingRewards} constants, safe rejection contract and
 * the exact event shape handed to {@link LifeSkillService#recordActivity}
 * (source, parent kind, JOB_XP-only branch, operation id, evidence digest).
 */
class BossProcessingRewardsTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String WORLD = "00000000-0000-4000-8000-000000000010";
    private static final Instant T0 = Instant.parse("2026-12-19T10:00:00Z");

    /** Fake provider capturing the event and reporting ACCEPTED, like a real ledger. */
    private static final class RecordingService implements LifeSkillService {
        private final AtomicInteger calls = new AtomicInteger();
        private LifeActivityEvent lastEvent;
        private RuntimeException failure;

        @Override
        public ActivityRecordResult recordActivity(LifeActivityEvent event) {
            calls.incrementAndGet();
            lastEvent = event;
            if (failure != null) {
                throw failure;
            }
            return new ActivityRecordResult(
                    ActivityRecordStatus.ACCEPTED,
                    "OK",
                    event.parentId().canonicalString(),
                    Map.of(
                            RewardBranch.JOB_XP,
                            new BranchOutcome(RewardBranch.JOB_XP, BranchState.COMPLETED, "result-1")));
        }
    }

    @Test
    void constantsAndSpecsCarryFrozenKeysJobsXpAndLimits() {
        assertEquals("fugu_life", BossProcessingRewards.SOURCE_ID);
        assertEquals("fugu_life", BossProcessingRewards.PARENT_DOMAIN);
        assertEquals("boss_processing", BossProcessingRewards.PARENT_KIND);
        assertEquals(Set.of(RewardBranch.JOB_XP), BossProcessingRewards.ELIGIBLE_BRANCHES);

        List<BossProcessingRewards.Spec> all = BossProcessingRewards.all();
        assertEquals(4, all.size());
        assertSpec(all.get(0), "boss_refine", LifeJobKey.MINER, 8, 64);
        assertSpec(all.get(1), "boss_cook", LifeJobKey.HARVESTER_CHEF, 40, 64);
        assertSpec(all.get(2), "boss_brew", LifeJobKey.ALCHEMIST, 55, 3);
        assertSpec(all.get(3), "boss_tool", LifeJobKey.BLACKSMITH, 20, 64);

        assertEquals(all.get(0), BossProcessingRewards.find("boss_refine").orElseThrow());
        assertEquals(all.get(2), BossProcessingRewards.find("boss_brew").orElseThrow());
        assertTrue(BossProcessingRewards.find("boss_unknown").isEmpty());
        assertTrue(BossProcessingRewards.find("").isEmpty());
        assertTrue(BossProcessingRewards.find(null).isEmpty());
    }

    private static void assertSpec(BossProcessingRewards.Spec spec, String actionKey,
                                   LifeJobKey job, int baseXp, int maxCount) {
        assertEquals(actionKey, spec.actionKey());
        assertEquals(job, spec.job());
        assertEquals(baseXp, spec.baseXp());
        assertEquals(maxCount, spec.maxCount());
    }

    @Test
    void recordBuildsJobXpOnlyEventWithCanonicalParentAndDigest() throws Exception {
        RecordingService service = new RecordingService();
        ActivityRecordResult result = BossProcessingRewards.record(
                service, "boss_refine", PLAYER, WORLD, 2, T0);

        assertEquals(ActivityRecordStatus.ACCEPTED, result.status());
        assertEquals(1, service.calls.get());
        LifeActivityEvent event = service.lastEvent;
        assertNotNull(event);
        assertEquals("fugu_life", event.sourceId());
        assertEquals(PLAYER, event.playerId());
        assertEquals(LifeJobKey.MINER, event.job());
        assertEquals("boss_refine", event.actionKey());
        assertEquals(2, event.count());
        assertEquals(T0, event.completedAt());
        assertEquals(1, event.evidenceVersion());
        assertEquals(Set.of(RewardBranch.JOB_XP), event.requestedBranches());

        assertEquals("fugu_life", event.parentId().domain());
        assertEquals("boss_processing", event.parentId().entityKind());
        assertEquals(3, event.parentId().components().size());
        assertEquals(WORLD, event.parentId().components().get(0));
        assertEquals(PLAYER.toString(), event.parentId().components().get(1));
        String nonce = event.parentId().components().get(2);
        assertFalse(nonce.isBlank());
        assertEquals("boss:boss_refine:" + PLAYER + ":" + nonce, event.operationId());

        String digest = event.evidenceDigest();
        assertEquals(64, digest.length());
        assertTrue(digest.chars().allMatch(c -> (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')),
                digest);
        assertEquals(digest, BossProcessingRewards.evidenceDigest(
                PLAYER, "boss_refine", WORLD, 2, nonce, T0));
        // Independent recomputation of the frozen digest input format.
        String input = "boss_processing:v1:" + PLAYER + ":boss_refine:" + WORLD + ":2:" + nonce
                + ":" + T0;
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(input.getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected, digest);
    }

    @Test
    void recordMapsEachActionToItsFrozenJobAndBranch() {
        assertEventJob("boss_refine", LifeJobKey.MINER);
        assertEventJob("boss_cook", LifeJobKey.HARVESTER_CHEF);
        assertEventJob("boss_brew", LifeJobKey.ALCHEMIST);
        assertEventJob("boss_tool", LifeJobKey.BLACKSMITH);
    }

    private static void assertEventJob(String actionKey, LifeJobKey expectedJob) {
        RecordingService service = new RecordingService();
        ActivityRecordResult result = BossProcessingRewards.record(
                service, actionKey, PLAYER, WORLD, 1, T0);
        assertEquals(ActivityRecordStatus.ACCEPTED, result.status(), actionKey);
        assertEquals(expectedJob, service.lastEvent.job(), actionKey);
        assertEquals(actionKey, service.lastEvent.actionKey());
        assertEquals(Set.of(RewardBranch.JOB_XP), service.lastEvent.requestedBranches());
        assertEquals("boss_processing", service.lastEvent.parentId().entityKind());
    }

    @Test
    void recordSafelyRejectsNullUnknownAndOutOfRangeWithoutCallingService() {
        RecordingService service = new RecordingService();

        assertRejected(BossProcessingRewards.record(null, "boss_refine", PLAYER, WORLD, 1, T0));
        assertRejected(BossProcessingRewards.record(service, null, PLAYER, WORLD, 1, T0));
        assertRejected(BossProcessingRewards.record(service, "", PLAYER, WORLD, 1, T0));
        assertRejected(BossProcessingRewards.record(service, "boss_unknown", PLAYER, WORLD, 1, T0));
        assertRejected(BossProcessingRewards.record(service, "boss_refine", null, WORLD, 1, T0));
        assertRejected(BossProcessingRewards.record(service, "boss_refine", PLAYER, null, 1, T0));
        assertRejected(BossProcessingRewards.record(service, "boss_refine", PLAYER, "  ", 1, T0));
        assertRejected(BossProcessingRewards.record(service, "boss_refine", PLAYER, "bad/world", 1, T0));
        assertRejected(BossProcessingRewards.record(service, "boss_refine", PLAYER, WORLD, 1, null));
        assertRejected(BossProcessingRewards.record(service, "boss_refine", PLAYER, WORLD, 0, T0));
        assertRejected(BossProcessingRewards.record(service, "boss_refine", PLAYER, WORLD, -1, T0));
        assertRejected(BossProcessingRewards.record(service, "boss_refine", PLAYER, WORLD, 65, T0));
        assertRejected(BossProcessingRewards.record(service, "boss_cook", PLAYER, WORLD, 65, T0));
        assertRejected(BossProcessingRewards.record(service, "boss_brew", PLAYER, WORLD, 4, T0));
        assertRejected(BossProcessingRewards.record(service, "boss_tool", PLAYER, WORLD, 65, T0));

        assertEquals(0, service.calls.get());
        assertNull(service.lastEvent);
    }

    @Test
    void recordConvertsProviderFailureIntoSafeRejectedResult() {
        RecordingService service = new RecordingService();
        service.failure = new IllegalStateException("ledger unavailable");
        ActivityRecordResult result = BossProcessingRewards.record(
                service, "boss_cook", PLAYER, WORLD, 1, T0);
        assertRejected(result);
        assertEquals("INVALID_EVENT_PAYLOAD", result.reasonCode());
        assertEquals(1, service.calls.get());
    }

    private static void assertRejected(ActivityRecordResult result) {
        assertNotNull(result);
        assertEquals(ActivityRecordStatus.REJECTED, result.status());
        assertFalse(result.canonicalParentId().isBlank());
        assertTrue(result.branchOutcomes().containsKey(RewardBranch.JOB_XP));
    }
}
