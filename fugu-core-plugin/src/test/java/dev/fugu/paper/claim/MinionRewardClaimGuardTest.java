package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.entitlement.EntitlementClaimGuard;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-302 L0: {@code EntitlementClaimGuard} wiring in {@link MailboxClaimRunner} — entry
 * (pre-reserve) and pre-grant denial transitions for {@code minion_reward} only, with general
 * mailbox behaviour unchanged.
 */
class MinionRewardClaimGuardTest {
    @TempDir Path temp;

    private static final String MINION_PAYLOAD = "{\"id\":\"fugu:minion_reward\",\"count\":1}";

    static final class RecordingGuard implements EntitlementClaimGuard {
        final List<GuardRequest> requests = new ArrayList<>();
        final Set<GuardStage> denyStages = EnumSet.noneOf(EntitlementClaimGuard.GuardStage.class);
        boolean throwAlways;
        boolean returnNull;
        final Set<EntitlementClaimGuard.GuardStage> errorStages =
                EnumSet.noneOf(EntitlementClaimGuard.GuardStage.class);

        RecordingGuard denyAt(GuardStage stage) {
            denyStages.add(stage);
            return this;
        }

        @Override
        public GuardDecision check(GuardRequest request) {
            requests.add(request);
            if (errorStages.contains(request.stage())) {
                throw new AssertionError("guard error boom");
            }
            if (throwAlways) {
                throw new IllegalStateException("guard boom");
            }
            if (returnNull) {
                return null;
            }
            return denyStages.contains(request.stage())
                    ? GuardDecision.deny("test denial at " + request.stage())
                    : GuardDecision.allow();
        }

        List<GuardStage> stages() {
            return requests.stream().map(GuardRequest::stage).toList();
        }
    }

    private EntitlementId grantMinion(
            FakeClaimTestSupport.Fixture fixture, FakeClaimTestSupport.FakeSession session, String key) {
        var reward = fixture.core.operations().executeReward(new OperationService.RewardOperationRequest(
                new IdempotencyKey(key), session.playerId(),
                Money.ofMinor(new CurrencyId("fugu_coin"), 0L), "minion_reward", MINION_PAYLOAD, fixture.ctx));
        assertEquals(FuguErrorCode.OK, reward.errorCode());
        EntitlementId entitlementId = new EntitlementId(reward.entitlementId().orElseThrow());
        session.operationByEntitlement.put(entitlementId.value(), reward.operationId().orElseThrow().value());
        return entitlementId;
    }

    private MailboxClaimRunner<FakeClaimTestSupport.FakeItem> runnerWithGuard(
            FakeClaimTestSupport.Fixture fixture, EntitlementClaimGuard guard) {
        var runner = fixture.runner();
        runner.setEntitlementClaimGuard(guard);
        return runner;
    }

    @Test
    void minionRewardAllowedAtBothStagesIsClaimed() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId entId = grantMinion(fixture, session, "guard-allow-1");
            var guard = new RecordingGuard();

            var outcome = FakeClaimTestSupport.claimBatchSync(runnerWithGuard(fixture, guard), session);
            assertEquals(1, outcome.claimed());
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(fixture, entId));
            assertEquals("minion_reward", storage[0].key());
            assertEquals(
                    List.of(EntitlementClaimGuard.GuardStage.PRE_RESERVE, EntitlementClaimGuard.GuardStage.PRE_GRANT), guard.stages());
            assertNull(guard.requests.get(0).claimAttemptIdOrNull());
            assertTrue(guard.requests.get(1).claimAttemptIdOrNull() != null);
            assertEquals("minion_reward", guard.requests.get(0).entitlementType());
            assertEquals(MINION_PAYLOAD, guard.requests.get(1).payloadJson());
        }
    }

    @Test
    void minionRewardDeniedAtPreReserveBurnsNoAttempt() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId entId = grantMinion(fixture, session, "guard-deny-entry-1");
            var guard = new RecordingGuard().denyAt(EntitlementClaimGuard.GuardStage.PRE_RESERVE).denyAt(EntitlementClaimGuard.GuardStage.PRE_GRANT);

            var outcome = FakeClaimTestSupport.claimBatchSync(runnerWithGuard(fixture, guard), session);
            assertEquals(0, outcome.claimed());
            assertEquals(0, countAttempts(fixture, entId));
            assertEquals(EntitlementStatus.AVAILABLE, fixture.entry(session, entId).status());
            assertNull(storage[0]);
            assertEquals(0, session.saveCalls);
            assertTrue(session.receipts.isEmpty());
            assertEquals(List.of(EntitlementClaimGuard.GuardStage.PRE_RESERVE), guard.stages());
        }
    }

    @Test
    void minionRewardDeniedAtPreGrantCancelsPreStartAndKeepsAvailable() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId entId = grantMinion(fixture, session, "guard-deny-grant-1");
            var guard = new RecordingGuard().denyAt(EntitlementClaimGuard.GuardStage.PRE_GRANT);

            var outcome = FakeClaimTestSupport.claimBatchSync(runnerWithGuard(fixture, guard), session);
            assertEquals(0, outcome.claimed());
            // Pre-start cancel: attempt row deleted, intent remains as CANCELLED_PRE_START-proof.
            assertEquals(0, countAttempts(fixture, entId));
            assertEquals("CANCELLED_PRE_START", intentPhase(fixture, singleIntentAttemptId(fixture, entId)));
            assertEquals(EntitlementStatus.AVAILABLE, fixture.entry(session, entId).status());
            assertNull(storage[0]);
            assertEquals(0, session.saveCalls);
            assertTrue(session.receipts.isEmpty());
            assertEquals(List.of(EntitlementClaimGuard.GuardStage.PRE_RESERVE, EntitlementClaimGuard.GuardStage.PRE_GRANT), guard.stages());
            assertTrue(guard.requests.get(1).claimAttemptIdOrNull() != null);
        }
    }

    @Test
    void minionRewardWithoutGuardFailsClosedBeforeReservation() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId entId = grantMinion(fixture, session, "guard-absent-1");

            // Default fixture runner: no guard registered.
            var outcome = FakeClaimTestSupport.claimBatchSync(fixture.runner(), session);
            assertEquals(0, outcome.claimed());
            assertEquals(0, countAttempts(fixture, entId));
            assertEquals(EntitlementStatus.AVAILABLE, fixture.entry(session, entId).status());
            assertNull(storage[0]);
        }
    }

    @Test
    void minionRewardThrowingGuardFailsClosedBeforeReservation() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId entId = grantMinion(fixture, session, "guard-throws-1");
            var guard = new RecordingGuard();
            guard.throwAlways = true;

            var outcome = FakeClaimTestSupport.claimBatchSync(runnerWithGuard(fixture, guard), session);
            assertEquals(0, outcome.claimed());
            assertEquals(0, countAttempts(fixture, entId));
            assertEquals(EntitlementStatus.AVAILABLE, fixture.entry(session, entId).status());
            assertNull(storage[0]);
        }
    }

    @Test
    void preGrantDenialDoesNotStopLaterGeneralMailInBatch() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId minion = grantMinion(fixture, session, "guard-pregrant-batch-1");
            EntitlementId general = fixture.grant(session, "guard-pregrant-batch-2", "{\"id\":\"minecraft:diamond\",\"count\":1}");
            var guard = new RecordingGuard().denyAt(EntitlementClaimGuard.GuardStage.PRE_GRANT);

            var outcome = FakeClaimTestSupport.claimBatchSync(runnerWithGuard(fixture, guard), session);
            // The clean pre-start cancel is a skip: the later general item still claims.
            assertEquals(1, outcome.claimed());
            assertEquals(0, countAttempts(fixture, minion));
            assertEquals("CANCELLED_PRE_START", intentPhase(fixture, singleIntentAttemptId(fixture, minion)));
            assertEquals(EntitlementStatus.AVAILABLE, fixture.entry(session, minion).status());
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(fixture, general));
            assertEquals("diamond", storage[0].key());
            assertEquals(
                    List.of(
                            EntitlementClaimGuard.GuardStage.PRE_RESERVE,
                            EntitlementClaimGuard.GuardStage.PRE_GRANT),
                    guard.stages());
        }
    }

    @Test
    void nullDecisionGuardFailsClosedBeforeReservation() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId entId = grantMinion(fixture, session, "guard-null-1");
            var guard = new RecordingGuard();
            guard.returnNull = true;

            var outcome = FakeClaimTestSupport.claimBatchSync(runnerWithGuard(fixture, guard), session);
            assertEquals(0, outcome.claimed());
            assertEquals(0, countAttempts(fixture, entId));
            assertEquals(EntitlementStatus.AVAILABLE, fixture.entry(session, entId).status());
            assertNull(storage[0]);
        }
    }

    @Test
    void errorThrowingGuardAtPreGrantFailsClosedAndCancelsPreStart() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId entId = grantMinion(fixture, session, "guard-error-1");
            var guard = new RecordingGuard();
            guard.errorStages.add(EntitlementClaimGuard.GuardStage.PRE_GRANT);

            var outcome = FakeClaimTestSupport.claimBatchSync(runnerWithGuard(fixture, guard), session);
            assertEquals(0, outcome.claimed());
            assertEquals(0, countAttempts(fixture, entId));
            assertEquals("CANCELLED_PRE_START", intentPhase(fixture, singleIntentAttemptId(fixture, entId)));
            assertEquals(EntitlementStatus.AVAILABLE, fixture.entry(session, entId).status());
            assertNull(storage[0]);
            assertEquals(0, session.saveCalls);
        }
    }

    @Test
    void generalMailIsUnaffectedByDenyingGuardAndByMissingGuard() throws Exception {
        try (var fixture = FakeClaimTestSupport.Fixture.open(temp, FakeClaimTestSupport.PLAYER)) {
            var storage = new FakeClaimTestSupport.FakeItem[] {null};
            var session = new FakeClaimTestSupport.FakeSession(
                    FakeClaimTestSupport.PLAYER, storage, fixture.epoch);
            EntitlementId entId = fixture.grant(session, "guard-general-1", "{\"id\":\"minecraft:diamond\",\"count\":1}");
            var guard = new RecordingGuard().denyAt(EntitlementClaimGuard.GuardStage.PRE_RESERVE).denyAt(EntitlementClaimGuard.GuardStage.PRE_GRANT);

            var outcome = FakeClaimTestSupport.claimBatchSync(runnerWithGuard(fixture, guard), session);
            assertEquals(1, outcome.claimed());
            assertEquals(ClaimStatus.CLAIMED.name(), singleAttemptStatus(fixture, entId));
            assertEquals("diamond", storage[0].key());
            // The guard is never consulted for non-minion_reward entitlements.
            assertTrue(guard.requests.isEmpty());
        }
    }

    private static int countAttempts(FakeClaimTestSupport.Fixture fixture, EntitlementId entId) {
        return fixture.core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = fixture.core.engine().connection().prepareStatement(
                    "SELECT COUNT(*) FROM claim_attempts WHERE entitlement_id = ?")) {
                ps.setString(1, entId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : -1;
                }
            }
        });
    }

    private static String singleAttemptStatus(FakeClaimTestSupport.Fixture fixture, EntitlementId entId) {
        return fixture.core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = fixture.core.engine().connection().prepareStatement(
                    "SELECT status FROM claim_attempts WHERE entitlement_id = ?")) {
                ps.setString(1, entId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        });
    }

    private static String singleIntentAttemptId(FakeClaimTestSupport.Fixture fixture, EntitlementId entId) {
        return fixture.core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = fixture.core.engine().connection().prepareStatement(
                    "SELECT claim_attempt_id FROM claim_attempt_intents WHERE entitlement_id = ?")) {
                ps.setString(1, entId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        });
    }

    private static String intentPhase(FakeClaimTestSupport.Fixture fixture, String attemptId) {
        if (attemptId == null) {
            return null;
        }
        return fixture.core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = fixture.core.engine().connection().prepareStatement(
                    "SELECT intent_phase FROM claim_attempt_intents WHERE claim_attempt_id = ?")) {
                ps.setString(1, attemptId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        });
    }
}
