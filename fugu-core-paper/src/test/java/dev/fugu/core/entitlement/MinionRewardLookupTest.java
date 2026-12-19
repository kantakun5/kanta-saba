package dev.fugu.core.entitlement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.entitlement.EntitlementDeliveryLookupRequest;
import dev.fugu.api.entitlement.EntitlementDeliveryLookupResult;
import dev.fugu.api.entitlement.RewardKeyLookupResult;
import dev.fugu.api.entitlement.RewardKeyLookupRequest;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.B238ClaimTestSupport;
import dev.fugu.core.FuguCore;
import java.sql.PreparedStatement;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-302 L0: {@code lookupRewardByKey} / {@code lookupDelivery} plus guarded reward issuance.
 * Axis-2 regression for the shared composer is covered by
 * {@code OperationCoordinatorB238Test.twoAxisInspectionTracksDeliveryProofLifecycle}.
 */
class MinionRewardLookupTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000d1");
    private static final PlayerId OTHER = new PlayerId("00000000-0000-0000-0000-0000000000d2");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-minion-lookup-test");
    private static final String PAYLOAD = "{\"id\":\"fugu:minion_reward\",\"count\":1,\"item_b64\":\"AAAA\"}";

    private record Setup(
            ControlContext ctx,
            B238ClaimTestSupport.Principals principals,
            B238ClaimTestSupport.FakeJournalReader reader) {}

    private static Setup setup(FuguCore core) {
        ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
        var reader = new B238ClaimTestSupport.FakeJournalReader();
        core.setClaimProofJournalReader(reader);
        // Production wiring (FuguCorePlugin) injects the same reader into EntitlementCore.
        ((EntitlementCore) core.entitlements()).setClaimProofJournalReader(reader);
        var principals = B238ClaimTestSupport.registerPrincipals(core);
        B238ClaimTestSupport.joinPlayer(core, PLAYER);
        core.setAllowUnsealedItemPayloadForTesting(true);
        return new Setup(ctx, principals, reader);
    }

    private static String rewardKey(PlayerId player, int stage) {
        return "minion-milestone-v1-" + player.value() + "-" + stage;
    }

    private record Granted(EntitlementId entitlementId, String operationId) {}

    private static Granted grantReward(
            FuguCore core, ControlContext ctx, PlayerId player, String key, String type, long amountMinor) {
        var result = core.operations().executeReward(new OperationService.RewardOperationRequest(
                new IdempotencyKey(key), player, Money.ofMinor(COIN, amountMinor), type, PAYLOAD, ctx));
        assertEquals(FuguErrorCode.OK, result.errorCode());
        return new Granted(
                new EntitlementId(result.entitlementId().orElseThrow()),
                result.operationId().orElseThrow().value());
    }

    private static RewardKeyLookupRequest rewardLookup(ControlContext ctx, PlayerId player, String key) {
        return new RewardKeyLookupRequest(player, new IdempotencyKey(key), ctx);
    }

    @Test
    void lookupRewardByKeyFoundReturnsStoredFactsVerbatim() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var granted = grantReward(core, s.ctx(), PLAYER, rewardKey(PLAYER, 1), "minion_reward", 0L);

            var found = core.entitlements().lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 1)));
            assertEquals(RewardKeyLookupResult.Status.FOUND, found.status());
            assertEquals(FuguErrorCode.OK, found.errorCode());
            assertEquals(granted.operationId(), found.operationIdOrNull());
            assertEquals(granted.entitlementId().value(), found.entitlementIdOrNull());
            assertEquals("minion_reward", found.entitlementTypeOrNull());
            assertEquals(PAYLOAD, found.payloadJsonOrNull());
            assertEquals(EntitlementStatus.AVAILABLE, found.entitlementStatusOrNull());

            // Unknown stage for the same owner: clean ABSENT (not contradictory).
            var absent = core.entitlements().lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 2)));
            assertEquals(RewardKeyLookupResult.Status.ABSENT, absent.status());
            assertEquals(FuguErrorCode.NOT_FOUND, absent.errorCode());
            assertNull(absent.operationIdOrNull());
        }
    }

    @Test
    void lookupRewardByKeyContradictionsAreFailClosed() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            grantReward(core, s.ctx(), PLAYER, rewardKey(PLAYER, 1), "minion_reward", 0L);
            // Wrong entitlement type under a milestone key.
            grantReward(core, s.ctx(), PLAYER, rewardKey(PLAYER, 3), "item", 0L);
            // Positive amount/reward legs under a milestone key (axis-1 zero-leg rule).
            grantReward(core, s.ctx(), PLAYER, rewardKey(PLAYER, 4), "minion_reward", 100L);

            var mismatchedOwner = core.entitlements()
                    .lookupRewardByKey(rewardLookup(s.ctx(), OTHER, rewardKey(PLAYER, 1)));
            assertEquals(
                    RewardKeyLookupResult.Status.CONTRADICTORY, mismatchedOwner.status());

            var malformedKey = core.entitlements()
                    .lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, "minion-milestone-v1-not-a-uuid-1"));
            assertEquals(RewardKeyLookupResult.Status.CONTRADICTORY, malformedKey.status());

            var wrongStage = core.entitlements()
                    .lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 11)));
            assertEquals(RewardKeyLookupResult.Status.CONTRADICTORY, wrongStage.status());

            var wrongType = core.entitlements()
                    .lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 3)));
            assertEquals(RewardKeyLookupResult.Status.CONTRADICTORY, wrongType.status());

            var withLegs = core.entitlements()
                    .lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 4)));
            assertEquals(RewardKeyLookupResult.Status.CONTRADICTORY, withLegs.status());
        }
    }

    @Test
    void lookupRewardByKeyContradictoryWhenOperationHasTwoEntitlements() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var granted = grantReward(core, s.ctx(), PLAYER, rewardKey(PLAYER, 1), "minion_reward", 0L);
            insertDuplicateEntitlement(core, granted);

            var result = core.entitlements().lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 1)));
            assertEquals(RewardKeyLookupResult.Status.CONTRADICTORY, result.status());

            var delivery = core.entitlements().lookupDelivery(
                    new EntitlementDeliveryLookupRequest(granted.entitlementId(), PLAYER, s.ctx()));
            assertEquals(
                    OperationInspectionResult.OperationLedgerStatus.CONTRADICTORY_OR_CORRUPT,
                    delivery.ledgerStatus());
        }
    }

    @Test
    void lookupDeliveryUnclaimedAvailableWithoutJournalInteraction() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var granted = grantReward(core, s.ctx(), PLAYER, rewardKey(PLAYER, 1), "minion_reward", 0L);

            var result = core.entitlements().lookupDelivery(
                    new EntitlementDeliveryLookupRequest(granted.entitlementId(), PLAYER, s.ctx()));
            assertEquals(
                    OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED, result.ledgerStatus());
            assertEquals(
                    OperationInspectionResult.DeliveryProofStatus.UNCLAIMED_AVAILABLE, result.proofStatus());
            assertEquals(FuguErrorCode.OK, result.errorCode());
            assertEquals(EntitlementStatus.AVAILABLE, result.entitlementStatusOrNull());
            assertEquals(granted.operationId(), result.operationIdOrNull());
            assertEquals(Sha256.hexOfUtf8(PAYLOAD), result.payloadSha256OrNull());
            assertNull(result.claimAttemptIdOrNull());
            assertNull(result.savedDatSha256OrNull());
            assertNull(result.saveGenerationOrNull());
            assertNull(result.proofStageOrNull());
        }
    }

    @Test
    void lookupDeliveryAbsentOwnerMismatchAndWrongType() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var granted = grantReward(core, s.ctx(), PLAYER, rewardKey(PLAYER, 1), "minion_reward", 0L);
            var wrongType = grantReward(core, s.ctx(), PLAYER, "plain-item-key-1", "item", 0L);

            var absent = core.entitlements().lookupDelivery(new EntitlementDeliveryLookupRequest(
                    new EntitlementId(UUID.randomUUID().toString()), PLAYER, s.ctx()));
            assertEquals(
                    OperationInspectionResult.OperationLedgerStatus.ABSENT_STILL_POSSIBLE, absent.ledgerStatus());
            assertEquals(
                    OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE, absent.proofStatus());
            assertEquals(FuguErrorCode.NOT_FOUND, absent.errorCode());

            var ownerMismatch = core.entitlements().lookupDelivery(
                    new EntitlementDeliveryLookupRequest(granted.entitlementId(), OTHER, s.ctx()));
            assertEquals(
                    OperationInspectionResult.OperationLedgerStatus.CONTRADICTORY_OR_CORRUPT,
                    ownerMismatch.ledgerStatus());
            assertEquals(FuguErrorCode.PERMISSION_DENIED, ownerMismatch.errorCode());
            assertNull(ownerMismatch.operationIdOrNull());
            // Patrol A P3: a non-owner caller must not learn the entitlement status either.
            assertNull(ownerMismatch.entitlementStatusOrNull());

            var typeMismatch = core.entitlements().lookupDelivery(
                    new EntitlementDeliveryLookupRequest(wrongType.entitlementId(), PLAYER, s.ctx()));
            assertEquals(
                    OperationInspectionResult.OperationLedgerStatus.CONTRADICTORY_OR_CORRUPT,
                    typeMismatch.ledgerStatus());
            assertEquals(
                    OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE, typeMismatch.proofStatus());
        }
    }

    @Test
    void lookupDeliveryFulfilledProofStagesAndFields() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var granted = grantReward(core, s.ctx(), PLAYER, rewardKey(PLAYER, 1), "minion_reward", 0L);
            var grantedView = new B238ClaimTestSupport.GrantedEntitlement(
                    granted.entitlementId(), granted.operationId(), PAYLOAD);
            var completed = B238ClaimTestSupport.completeClaimFully(
                    core, s.ctx(), s.principals(), s.reader(), PLAYER, grantedView, DEPLOYMENT.value());
            assertEquals(dev.fugu.contracts.state.ClaimStatus.CLAIMED, completed.claimStatus().orElseThrow());
            var attemptId = completed.claimAttemptId().orElseThrow();

            var request = new EntitlementDeliveryLookupRequest(granted.entitlementId(), PLAYER, s.ctx());
            var awaiting = core.entitlements().lookupDelivery(request);
            assertEquals(
                    OperationInspectionResult.DeliveryProofStatus.FULFILLED_AWAITING_JOURNAL_CONFIRM,
                    awaiting.proofStatus());
            assertEquals(attemptId.value(), awaiting.claimAttemptIdOrNull());
            assertEquals(B238ClaimTestSupport.SAVED_DAT_SHA, awaiting.savedDatSha256OrNull());
            assertEquals(6L, awaiting.saveGenerationOrNull());
            assertNull(awaiting.proofStageOrNull());

            restage(core, s, attemptId.value(), "CORE_CONFIRMED");
            var proven = core.entitlements().lookupDelivery(request);
            assertEquals(
                    OperationInspectionResult.DeliveryProofStatus.FULFILLED_PROVEN, proven.proofStatus());
            assertEquals(
                    EntitlementDeliveryLookupResult.ProofStage.CORE_CONFIRMED, proven.proofStageOrNull());
            assertEquals(Sha256.hexOfUtf8(PAYLOAD), proven.payloadSha256OrNull());
            assertEquals(granted.operationId(), proven.operationIdOrNull());
            assertEquals(EntitlementStatus.FULFILLED, proven.entitlementStatusOrNull());

            restage(core, s, attemptId.value(), "PRUNED");
            var pruned = core.entitlements().lookupDelivery(request);
            assertEquals(
                    OperationInspectionResult.DeliveryProofStatus.FULFILLED_PROVEN, pruned.proofStatus());
            assertEquals(EntitlementDeliveryLookupResult.ProofStage.PRUNED, pruned.proofStageOrNull());

            // lookupRewardByKey still reports the stored entitlement facts after fulfilment.
            var found = core.entitlements().lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 1)));
            assertEquals(RewardKeyLookupResult.Status.FOUND, found.status());
            assertEquals(EntitlementStatus.FULFILLED, found.entitlementStatusOrNull());
        }
    }

    @Test
    void lookupDeliveryWithoutJournalReaderFailsClosedOnAxis2Only() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            core.setAllowUnsealedItemPayloadForTesting(true);
            // NOTE: no EntitlementCore journal-reader injection on this core.
            var granted = grantReward(core, ctx, PLAYER, rewardKey(PLAYER, 1), "minion_reward", 0L);

            var result = core.entitlements().lookupDelivery(
                    new EntitlementDeliveryLookupRequest(granted.entitlementId(), PLAYER, ctx));
            assertEquals(
                    OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED, result.ledgerStatus());
            assertEquals(
                    OperationInspectionResult.DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE,
                    result.proofStatus());
            assertEquals(FuguErrorCode.INTERNAL, result.errorCode());
            assertEquals(granted.operationId(), result.operationIdOrNull());
        }
    }

    @Test
    void guardedRewardIssuesAndReplaysOnlyAtExpectedRestoreBaseline() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var reward = new OperationService.RewardOperationRequest(
                    new IdempotencyKey(rewardKey(PLAYER, 1)), PLAYER,
                    Money.ofMinor(COIN, 0L), "minion_reward", PAYLOAD, s.ctx());

            var issued = core.operations().executeRewardGuarded(
                    new OperationService.GuardedRewardRequest(reward, 1L, 0L));
            assertEquals(FuguErrorCode.OK, issued.errorCode());
            assertFalse(issued.replay());
            assertTrue(issued.entitlementId().isPresent());

            // Replay returns the stored operation without new issuance (even if a later caller
            // presents a different baseline, no second entitlement is created).
            var replay = core.operations().executeRewardGuarded(
                    new OperationService.GuardedRewardRequest(reward, 99L, 0L));
            assertEquals(FuguErrorCode.OK, replay.errorCode());
            assertTrue(replay.replay());
            assertEquals(issued.operationId(), replay.operationId());
            var found = core.entitlements().lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 1)));
            assertEquals(RewardKeyLookupResult.Status.FOUND, found.status());
        }
    }

    @Test
    void guardedRewardRefusesNewIssuanceOnBaselineMismatchOrUnavailableLedger() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var reward = new OperationService.RewardOperationRequest(
                    new IdempotencyKey(rewardKey(PLAYER, 1)), PLAYER,
                    Money.ofMinor(COIN, 0L), "minion_reward", PAYLOAD, s.ctx());

            var mismatch = core.operations().executeRewardGuarded(
                    new OperationService.GuardedRewardRequest(reward, 99L, 0L));
            assertEquals(FuguErrorCode.STALE_CONTROL_EPOCH, mismatch.errorCode());
            var absentAfterMismatch = core.entitlements()
                    .lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 1)));
            assertEquals(RewardKeyLookupResult.Status.ABSENT, absentAfterMismatch.status());

            s.reader().ok = false;
            var unavailable = core.operations().executeRewardGuarded(
                    new OperationService.GuardedRewardRequest(reward, 1L, 0L));
            assertEquals(FuguErrorCode.INTERNAL, unavailable.errorCode());
            s.reader().ok = true;

            var tooFewOps = core.operations().executeRewardGuarded(
                    new OperationService.GuardedRewardRequest(reward, 1L, 999_999L));
            assertEquals(FuguErrorCode.STALE_CONTROL_EPOCH, tooFewOps.errorCode());
            var stillAbsent = core.entitlements()
                    .lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 1)));
            assertEquals(RewardKeyLookupResult.Status.ABSENT, stillAbsent.status());
        }
    }

    @Test
    void guardedRewardRejectsNonMinionRewardRequests() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var wrongType = new OperationService.RewardOperationRequest(
                    new IdempotencyKey(rewardKey(PLAYER, 1)), PLAYER,
                    Money.ofMinor(COIN, 0L), "item", PAYLOAD, s.ctx());
            assertEquals(
                    FuguErrorCode.VALIDATION_FAILED,
                    core.operations()
                            .executeRewardGuarded(new OperationService.GuardedRewardRequest(wrongType, 1L, 0L))
                            .errorCode());

            var positiveAmount = new OperationService.RewardOperationRequest(
                    new IdempotencyKey(rewardKey(PLAYER, 1)), PLAYER,
                    Money.ofMinor(COIN, 100L), "minion_reward", PAYLOAD, s.ctx());
            assertEquals(
                    FuguErrorCode.VALIDATION_FAILED,
                    core.operations()
                            .executeRewardGuarded(new OperationService.GuardedRewardRequest(positiveAmount, 1L, 0L))
                            .errorCode());
        }
    }

    private static OperationService.OperationResult issueGuarded(FuguCore core, Setup s, String key) {
        var reward = new OperationService.RewardOperationRequest(
                new IdempotencyKey(key), PLAYER,
                Money.ofMinor(COIN, 0L), "minion_reward", PAYLOAD, s.ctx());
        var result = core.operations().executeRewardGuarded(
                new OperationService.GuardedRewardRequest(reward, 1L, 0L));
        assertEquals(FuguErrorCode.OK, result.errorCode());
        return result;
    }

    private static OperationService.OperationResult replayGuarded(FuguCore core, Setup s, String key) {
        var reward = new OperationService.RewardOperationRequest(
                new IdempotencyKey(key), PLAYER,
                Money.ofMinor(COIN, 0L), "minion_reward", PAYLOAD, s.ctx());
        return core.operations().executeRewardGuarded(
                new OperationService.GuardedRewardRequest(reward, 1L, 0L));
    }

    @Test
    void guardedReplayRejectsDuplicateEntitlement() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var issued = issueGuarded(core, s, rewardKey(PLAYER, 1));
            insertDuplicateEntitlement(core, new Granted(
                    new EntitlementId(issued.entitlementId().orElseThrow()),
                    issued.operationId().orElseThrow().value()));

            var replay = replayGuarded(core, s, rewardKey(PLAYER, 1));
            assertEquals(FuguErrorCode.IDEMPOTENCY_CONFLICT, replay.errorCode());
            assertFalse(replay.replay());
        }
    }

    @Test
    void guardedReplayRejectsZeroEntitlements() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var issued = issueGuarded(core, s, rewardKey(PLAYER, 1));
            executeSql(core, "DELETE FROM entitlements WHERE operation_id = ?",
                    ps -> ps.setString(1, issued.operationId().orElseThrow().value()));

            var replay = replayGuarded(core, s, rewardKey(PLAYER, 1));
            assertEquals(FuguErrorCode.IDEMPOTENCY_CONFLICT, replay.errorCode());
            assertFalse(replay.replay());
        }
    }

    @Test
    void guardedReplayRejectsEntitlementPlayerMismatch() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var issued = issueGuarded(core, s, rewardKey(PLAYER, 1));
            executeSql(core, "UPDATE entitlements SET player_id = ? WHERE entitlement_id = ?",
                    ps -> {
                        ps.setString(1, OTHER.value());
                        ps.setString(2, issued.entitlementId().orElseThrow());
                    });

            var replay = replayGuarded(core, s, rewardKey(PLAYER, 1));
            assertEquals(FuguErrorCode.IDEMPOTENCY_CONFLICT, replay.errorCode());
            assertFalse(replay.replay());
        }
    }

    @Test
    void guardedIssuanceRejectsMalformedIdempotencyKeys() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            String[] badKeys = {
                "bogus-key",
                rewardKey(OTHER, 1),
                rewardKey(PLAYER, 0),
                rewardKey(PLAYER, 11),
                "minion-milestone-v1-" + PLAYER.value() + "-01"
            };
            for (String key : badKeys) {
                var reward = new OperationService.RewardOperationRequest(
                        new IdempotencyKey(key), PLAYER,
                        Money.ofMinor(COIN, 0L), "minion_reward", PAYLOAD, s.ctx());
                assertEquals(
                        FuguErrorCode.VALIDATION_FAILED,
                        core.operations()
                                .executeRewardGuarded(new OperationService.GuardedRewardRequest(reward, 1L, 0L))
                                .errorCode(),
                        "key=" + key);
            }
            var absent = core.entitlements()
                    .lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 1)));
            assertEquals(RewardKeyLookupResult.Status.ABSENT, absent.status());
        }
    }

    @Test
    void corruptEntitlementStatusFailsClosedAsLookupUnavailable() {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var granted = grantReward(core, s.ctx(), PLAYER, rewardKey(PLAYER, 1), "minion_reward", 0L);
            executeSql(core, "UPDATE entitlements SET status = 'BOGUS' WHERE entitlement_id = ?",
                    ps -> ps.setString(1, granted.entitlementId().value()));

            var byKey = core.entitlements().lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 1)));
            assertEquals(RewardKeyLookupResult.Status.LOOKUP_UNAVAILABLE, byKey.status());
            assertEquals(FuguErrorCode.INTERNAL, byKey.errorCode());

            var delivery = core.entitlements().lookupDelivery(
                    new EntitlementDeliveryLookupRequest(granted.entitlementId(), PLAYER, s.ctx()));
            assertEquals(
                    OperationInspectionResult.OperationLedgerStatus.LOOKUP_UNAVAILABLE, delivery.ledgerStatus());
            assertEquals(
                    OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE, delivery.proofStatus());
            assertEquals(FuguErrorCode.INTERNAL, delivery.errorCode());

            // Restoring the stored status makes the same lookups succeed again.
            executeSql(core, "UPDATE entitlements SET status = 'AVAILABLE' WHERE entitlement_id = ?",
                    ps -> ps.setString(1, granted.entitlementId().value()));
            var found = core.entitlements().lookupRewardByKey(rewardLookup(s.ctx(), PLAYER, rewardKey(PLAYER, 1)));
            assertEquals(RewardKeyLookupResult.Status.FOUND, found.status());
        }
    }

    @Test
    void embeddedRewardOwnerParsing() {
        assertEquals(Optional.of(PLAYER.value()), EntitlementCore.embeddedRewardOwner(rewardKey(PLAYER, 1)));
        assertEquals(Optional.of(PLAYER.value()), EntitlementCore.embeddedRewardOwner(rewardKey(PLAYER, 10)));
        assertTrue(EntitlementCore.embeddedRewardOwner(rewardKey(PLAYER, 0)).isEmpty());
        assertTrue(EntitlementCore.embeddedRewardOwner(rewardKey(PLAYER, 11)).isEmpty());
        assertTrue(EntitlementCore.embeddedRewardOwner(
                "minion-milestone-v1-" + PLAYER.value() + "-01").isEmpty());
        assertTrue(EntitlementCore.embeddedRewardOwner(
                "minion-milestone-v1-" + PLAYER.value().toUpperCase() + "-1").isEmpty());
        assertTrue(EntitlementCore.embeddedRewardOwner("other-key").isEmpty());
    }

    private static void restage(FuguCore core, Setup s, String attemptId, String stage) {
        var record = s.reader().records.get(attemptId);
        s.reader().putRecord(new dev.fugu.api.delivery.ClaimProofJournalReader.ClaimProofRecord(
                record.claimAttemptId(), record.entitlementId(), record.operationId(), record.playerUuid(),
                record.payloadSha256(), record.saveGeneration(), record.savedDatSha256(), stage,
                record.restoreCheckpointIdOrNull(), record.datasetFingerprintSha256OrNull()));
    }

    private interface SqlBinder {
        void bind(PreparedStatement ps) throws java.sql.SQLException;
    }

    private static void executeSql(FuguCore core, String sql, SqlBinder binder) {
        core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = core.engine().connection().prepareStatement(sql)) {
                binder.bind(ps);
                ps.executeUpdate();
                return null;
            }
        });
    }

    private static void insertDuplicateEntitlement(FuguCore core, Granted granted) {
        core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = core.engine().connection().prepareStatement(
                    """
                    INSERT INTO entitlements(entitlement_id, operation_id, player_id, entitlement_type, payload_json, status, created_at_utc)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """)) {
                ps.setString(1, UUID.randomUUID().toString());
                ps.setString(2, granted.operationId());
                ps.setString(3, PLAYER.value());
                ps.setString(4, "minion_reward");
                ps.setString(5, PAYLOAD);
                ps.setString(6, EntitlementStatus.AVAILABLE.name());
                ps.setString(7, "2026-12-20T00:00:00Z");
                ps.executeUpdate();
                return null;
            }
        });
    }
}
