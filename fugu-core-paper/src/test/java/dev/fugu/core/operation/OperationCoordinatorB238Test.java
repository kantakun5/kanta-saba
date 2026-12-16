package dev.fugu.core.operation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.entitlement.VerifiedItemPayload;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.core.B238ClaimTestSupport;
import dev.fugu.core.FuguCore;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** B-238 OperationCoordinator: 1-TX charge+grant, tombstones, migration, two-axis inspection. */
class OperationCoordinatorB238Test {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000c1");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-coord-test");
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    private record Setup(
            ControlContext ctx,
            B238ClaimTestSupport.Principals principals,
            B238ClaimTestSupport.FakeJournalReader reader) {}

    private static Setup setup(FuguCore core) {
        ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
        var reader = new B238ClaimTestSupport.FakeJournalReader();
        core.setClaimProofJournalReader(reader);
        var principals = B238ClaimTestSupport.registerPrincipals(core);
        B238ClaimTestSupport.joinPlayer(core, PLAYER);
        core.controlRegistry().setGlobalEquipmentPurchasesEnabled(true);
        core.controlRegistry().setProviderActive("fugu-lounge", true);
        // Headless tests use fake seals: explicit test-only opt-in (default is fail-closed).
        core.setAllowUnsealedItemPayloadForTesting(true);
        return new Setup(ctx, principals, reader);
    }

    private static void fund(FuguCore core, ControlContext ctx, long amountMinor) {
        var result = core.currency().postSourceReward(new CurrencyService.PostingRequest(
                new IdempotencyKey("fund-" + UUID.randomUUID()), PLAYER, UNUSED_SINK,
                Money.ofMinor(COIN, amountMinor), ctx, "test_fund"));
        assertEquals(FuguErrorCode.OK, result.errorCode());
    }

    private static long balance(FuguCore core, ControlContext ctx) {
        return core.currency().getBalance(new CurrencyService.BalanceRequest(PLAYER, COIN, ctx))
                .balance().orElseThrow().amountMinor();
    }

    private static VerifiedItemPayload verifiedFor(ExpectedOperationContract contract) {
        return VerifiedItemPayload.of(
                1,
                contract.equipmentKeyOrNull(),
                contract.optionArgOrNull() == null ? "" : contract.optionArgOrNull(),
                contract.canonicalPayloadJsonOrNull(),
                contract.payloadSha256OrNull(),
                "test-seal");
    }

    private static AuthorizedOperationToken chargeToken(
            FuguCore core, B238ClaimTestSupport.Principals principals, ExpectedOperationContract contract) {
        var registry = core.controlRegistry();
        long providerEpoch = contract.kind() == ExpectedOperationContract.Kind.EQUIPMENT_SINK_ENTITLEMENT
                ? registry.providerState("fugu-lounge").providerEpoch() : 0L;
        String providerId = contract.kind() == ExpectedOperationContract.Kind.EQUIPMENT_SINK_ENTITLEMENT
                ? "fugu-lounge" : null;
        var principal = switch (contract.kind()) {
            case LEGACY_LOUNGE_SINK, LEGACY_SOURCE_REFUND, LEGACY_LOUNGE_MIGRATION_ENTITLEMENT -> principals.lounge();
            case MINION_SELL_SOURCE -> principals.minion();
            default -> principals.villager();
        };
        return core.operationAuthorizationCore().issueAuthorizedOperationToken(
                principal, OperationAuthScope.CHARGE_NEW_PURCHASE, contract,
                providerId, providerEpoch, registry.coreControlEpoch(), 120_000L);
    }

    private static AuthorizedOperationToken abortToken(
            FuguCore core, B238ClaimTestSupport.Principals principals, ExpectedOperationContract contract) {
        var registry = core.controlRegistry();
        var principal = switch (contract.kind()) {
            case LEGACY_LOUNGE_SINK, LEGACY_SOURCE_REFUND, LEGACY_LOUNGE_MIGRATION_ENTITLEMENT -> principals.lounge();
            case MINION_SELL_SOURCE -> principals.minion();
            default -> principals.villager();
        };
        return core.operationAuthorizationCore().issueAuthorizedOperationToken(
                principal, OperationAuthScope.ABORT_EXISTING_CONTRACT, contract,
                null, 0L, registry.coreControlEpoch(), 120_000L);
    }

    @Test
    void sinkEntitlementChargesAndGrantsAtomicallyWithReplay() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            fund(core, s.ctx(), 100_000L);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 50_000L);
            var token = chargeToken(core, s.principals(), contract);

            var result = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, verifiedFor(contract), token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.COMMITTED_VERIFIED, result.status());
            assertFalse(result.replay());
            assertTrue(result.operationIdOrNull() != null);
            assertTrue(result.entitlementIdOrNull() != null);
            assertEquals(50_000L, balance(core, s.ctx()));
            var mailbox = core.entitlements().listMailbox(new EntitlementService.MailboxRequest(PLAYER, s.ctx()));
            assertEquals(1, mailbox.entries().size());
            assertEquals(result.entitlementIdOrNull(), mailbox.entries().get(0).entitlementId().value());

            var replay = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, verifiedFor(contract), token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.COMMITTED_VERIFIED, replay.status());
            assertTrue(replay.replay());
            assertEquals(50_000L, balance(core, s.ctx()));
            assertEquals(1, core.entitlements().listMailbox(new EntitlementService.MailboxRequest(PLAYER, s.ctx())).entries().size());
        }
    }

    @Test
    void insufficientFundsCommitsCanonicalTombstone() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 50_000L);
            var token = chargeToken(core, s.principals(), contract);
            var result = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, verifiedFor(contract), token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.INSUFFICIENT_FUNDS_FENCED, result.status());
            assertTrue(result.isFenced());
            assertEquals(0L, balance(core, s.ctx()));
            assertTrue(core.entitlements().listMailbox(new EntitlementService.MailboxRequest(PLAYER, s.ctx())).entries().isEmpty());
            assertEquals("REJECTED", operationStatus(core, contract.idempotencyKey()));
            assertEquals(contract.expectedAbortHash(), operationHash(core, contract.idempotencyKey()));
            assertEquals(0, postingCount(core, result.operationIdOrNull()));

            var inspected = core.operations().inspectOperationByIdempotencyKeyAsync(
                            new OperationService.OperationInspectionRequest(contract, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationInspectionResult.OperationLedgerStatus.ABORTED_FENCED, inspected.ledgerStatus());
        }
    }

    @Test
    void stoppedOrInvalidatedProviderBeforeTxChargesNothingThenAbortFences() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            fund(core, s.ctx(), 100_000L);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 10_000L);
            var token = chargeToken(core, s.principals(), contract);

            core.controlRegistry().setGlobalEquipmentPurchasesEnabled(false);
            var stopped = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, verifiedFor(contract), token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.STOPPED_OR_STALE_BEFORE_TX, stopped.status());
            assertEquals(100_000L, balance(core, s.ctx()));
            assertEquals(null, operationStatus(core, contract.idempotencyKey()));

            // Abort token remains usable while stopped and fences the fixed contract.
            var abort = abortToken(core, s.principals(), contract);
            var fenced = core.operations().abortUncommittedOperationAsync(
                            new OperationService.AbortOperationRequest(contract, abort, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.ABORTED_FENCED, fenced.status());
            assertEquals(100_000L, balance(core, s.ctx()));
        }

        // Provider invalidation between issuance and TX begin also stops the charge.
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            fund(core, s.ctx(), 100_000L);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 10_000L);
            var token = chargeToken(core, s.principals(), contract);
            core.controlRegistry().invalidateProvider("fugu-lounge");
            var stopped = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, verifiedFor(contract), token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.STOPPED_OR_STALE_BEFORE_TX, stopped.status());
            assertEquals(null, operationStatus(core, contract.idempotencyKey()));
        }
    }

    @Test
    void abortWorksDuringMaintenanceWhileChargeIsAdmissionRejected() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            fund(core, s.ctx(), 100_000L);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 10_000L);
            var charge = chargeToken(core, s.principals(), contract);
            var abort = abortToken(core, s.principals(), contract);

            // Switch to MAINTENANCE (epoch 2, desireActive=false).
            ControlPlaneService.AdoptResult adopted = core.controlPlane().adoptContract(
                    new ControlPlaneService.AdoptRequest(DEPLOYMENT, 2L, false));
            assertEquals(FuguErrorCode.OK, adopted.errorCode());
            assertEquals(CoreLocalState.MAINTENANCE, adopted.localState());
            ControlContext maintenanceCtx = adopted.adoptedContext();

            var chargeResult = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, verifiedFor(contract), charge, maintenanceCtx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.STOPPED_OR_STALE_BEFORE_TX, chargeResult.status());
            assertEquals(null, operationStatus(core, contract.idempotencyKey()));

            var abortResult = core.operations().abortUncommittedOperationAsync(
                            new OperationService.AbortOperationRequest(contract, abort, maintenanceCtx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.ABORTED_FENCED, abortResult.status());
            assertEquals("REJECTED", operationStatus(core, contract.idempotencyKey()));
            assertEquals(100_000L, balance(core, maintenanceCtx));
        }
    }

    @Test
    void tamperedTokenAndMismatchedVerifiedItemChargeNothing() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            fund(core, s.ctx(), 100_000L);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 10_000L);
            var token = chargeToken(core, s.principals(), contract);
            var tampered = new AuthorizedOperationToken(
                    token.scope(), token.contractKind(), token.idempotencyKey(), token.playerId(),
                    token.expectedPayloadHash(), token.providerIdOrNull(), token.expectedProviderEpoch(),
                    token.expectedCoreControlEpoch(), token.expiresAtMs(), "0".repeat(64));
            var r1 = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, verifiedFor(contract), tampered, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.VALIDATION_FAILED, r1.status());

            var wrongItem = VerifiedItemPayload.of(
                    1, contract.equipmentKeyOrNull(), contract.optionArgOrNull(),
                    "{\"id\":\"minecraft:dirt\"}", contract.payloadSha256OrNull(), "seal");
            var r2 = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, wrongItem, token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.VALIDATION_FAILED, r2.status());
            assertEquals(100_000L, balance(core, s.ctx()));
            assertEquals(null, operationStatus(core, contract.idempotencyKey()));
        }
    }

    @Test
    void twoAxisInspectionTracksDeliveryProofLifecycle() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            fund(core, s.ctx(), 100_000L);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 50_000L);
            var token = chargeToken(core, s.principals(), contract);
            var purchased = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, verifiedFor(contract), token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertTrue(purchased.isCommitted());

            var req = new OperationService.OperationInspectionRequest(contract, s.ctx());
            var unclaimed = core.operations().inspectOperationByIdempotencyKeyAsync(req).get(10, TimeUnit.SECONDS);
            assertEquals(OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED, unclaimed.ledgerStatus());
            assertEquals(OperationInspectionResult.DeliveryProofStatus.UNCLAIMED_AVAILABLE, unclaimed.deliveryStatus());
            assertEquals(purchased.entitlementIdOrNull(), unclaimed.entitlementIdOrNull());

            // Fulfil via the full claim protocol; journal stage is still PROVEN_PENDING_CORE.
            var granted = new B238ClaimTestSupport.GrantedEntitlement(
                    new EntitlementId(purchased.entitlementIdOrNull()), purchased.operationIdOrNull(),
                    contract.canonicalPayloadJsonOrNull());
            var completed = B238ClaimTestSupport.completeClaimFully(
                    core, s.ctx(), s.principals(), s.reader(), PLAYER, granted, DEPLOYMENT.value());
            assertEquals(ClaimStatus.CLAIMED, completed.claimStatus().orElseThrow());
            ClaimAttemptId attemptId = completed.claimAttemptId().orElseThrow();

            var awaiting = core.operations().inspectOperationByIdempotencyKeyAsync(req).get(10, TimeUnit.SECONDS);
            assertEquals(OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED, awaiting.ledgerStatus());
            assertEquals(OperationInspectionResult.DeliveryProofStatus.FULFILLED_AWAITING_JOURNAL_CONFIRM, awaiting.deliveryStatus());

            // Journal promotion to CORE_CONFIRMED flips the delivery axis to proven.
            var record = s.reader().records.get(attemptId.value());
            s.reader().putRecord(new dev.fugu.api.delivery.ClaimProofJournalReader.ClaimProofRecord(
                    record.claimAttemptId(), record.entitlementId(), record.operationId(), record.playerUuid(),
                    record.payloadSha256(), record.saveGeneration(), record.savedDatSha256(),
                    "CORE_CONFIRMED", record.restoreCheckpointIdOrNull(), record.datasetFingerprintSha256OrNull()));
            var proven = core.operations().inspectOperationByIdempotencyKeyAsync(req).get(10, TimeUnit.SECONDS);
            assertEquals(OperationInspectionResult.DeliveryProofStatus.FULFILLED_PROVEN, proven.deliveryStatus());

            // Null restoreCheckpointId on the journal original is never a match (axis-2 strictness):
            // an unproven fulfilled delivery must surface as an anomaly, not as proven.
            s.reader().putRecord(new dev.fugu.api.delivery.ClaimProofJournalReader.ClaimProofRecord(
                    record.claimAttemptId(), record.entitlementId(), record.operationId(), record.playerUuid(),
                    record.payloadSha256(), record.saveGeneration(), record.savedDatSha256(),
                    "CORE_CONFIRMED", null, record.datasetFingerprintSha256OrNull()));
            var nullCheckpoint = core.operations().inspectOperationByIdempotencyKeyAsync(req).get(10, TimeUnit.SECONDS);
            assertEquals(
                    OperationInspectionResult.DeliveryProofStatus.FULFILLED_UNPROVEN_ANOMALY,
                    nullCheckpoint.deliveryStatus());

            // Missing V15 intent row for the CLAIMED attempt is likewise unproven, never a match.
            s.reader().putRecord(new dev.fugu.api.delivery.ClaimProofJournalReader.ClaimProofRecord(
                    record.claimAttemptId(), record.entitlementId(), record.operationId(), record.playerUuid(),
                    record.payloadSha256(), record.saveGeneration(), record.savedDatSha256(),
                    "CORE_CONFIRMED", record.restoreCheckpointIdOrNull(), record.datasetFingerprintSha256OrNull()));
            core.engine().submitAndJoin(() -> {
                try (PreparedStatement ps = core.engine().connection().prepareStatement(
                        "DELETE FROM claim_attempt_intents WHERE claim_attempt_id = ?")) {
                    ps.setString(1, attemptId.value());
                    ps.executeUpdate();
                    return null;
                }
            });
            var noIntent = core.operations().inspectOperationByIdempotencyKeyAsync(req).get(10, TimeUnit.SECONDS);
            assertEquals(
                    OperationInspectionResult.DeliveryProofStatus.FULFILLED_UNPROVEN_ANOMALY,
                    noIntent.deliveryStatus());

            // Absent contract: ABSENT_STILL_POSSIBLE, never a guessed absence-as-success.
            var absentContract = ExpectedOperationContract.minionSellSource(
                    "minion-sell-" + UUID.randomUUID(), PLAYER.value(), "fugu_coin", 100L);
            var absent = core.operations().inspectOperationByIdempotencyKeyAsync(
                            new OperationService.OperationInspectionRequest(absentContract, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationInspectionResult.OperationLedgerStatus.ABSENT_STILL_POSSIBLE, absent.ledgerStatus());
            assertEquals(OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE, absent.deliveryStatus());
        }

        // Unwired journal: axis 1 stays verified, axis 2 is a fail-closed hold.
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            core.controlRegistry().setGlobalEquipmentPurchasesEnabled(true);
            core.controlRegistry().setProviderActive("fugu-lounge", true);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            core.setAllowUnsealedItemPayloadForTesting(true);
            fund(core, ctx, 100_000L);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 50_000L);
            var token = chargeToken(core, principals, contract);
            // NOTE: no setClaimProofJournalReader here.
            var purchased = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, verifiedFor(contract), token, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertTrue(purchased.isCommitted());
            var inspected = core.operations().inspectOperationByIdempotencyKeyAsync(
                            new OperationService.OperationInspectionRequest(contract, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED, inspected.ledgerStatus());
            assertEquals(OperationInspectionResult.DeliveryProofStatus.DELIVERY_LOOKUP_UNAVAILABLE, inspected.deliveryStatus());
        }
    }

    @Test
    void legacyMigrationGrantsAtomicallyTombstonesRefundAndReplays() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            fund(core, s.ctx(), 100_000L);
            String legacyOpId = UUID.randomUUID().toString();
            String canonical = "{\"id\":\"minecraft:oak_slab\"}";
            var sink = ExpectedOperationContract.legacyLoungeSink(
                    "lng-" + legacyOpId + "-claim-charge", PLAYER.value(), "fugu_coin", 5_000L, "lounge_claim_charge");
            var refund = ExpectedOperationContract.legacySourceRefund(
                    "lng-" + legacyOpId + "-claim-refund", PLAYER.value(), "fugu_coin", 5_000L, "lounge_claim_refund");
            var migration = ExpectedOperationContract.legacyLoungeMigrationEntitlement(
                    "lng-mig-" + legacyOpId, PLAYER.value(), "item", canonical,
                    Sha256.hexOfUtf8(canonical), legacyOpId);

            // Old paid sink charge commits through the legacy currency path.
            var sinkResult = core.currency().postSinkCharge(new CurrencyService.PostingRequest(
                    new IdempotencyKey(sink.idempotencyKey()), PLAYER, UNUSED_SINK,
                    Money.ofMinor(COIN, 5_000L), s.ctx(), "lounge_claim_charge"));
            assertEquals(FuguErrorCode.OK, sinkResult.errorCode());

            var token = core.operationAuthorizationCore().issueAuthorizedOperationToken(
                    s.principals().lounge(), OperationAuthScope.LEGACY_MIGRATION_ENTITLEMENT, migration,
                    null, 0L, core.controlRegistry().coreControlEpoch(), 120_000L);
            var verified = VerifiedItemPayload.of(1, "EQ:fugu-lounge:billiards", "", canonical, Sha256.hexOfUtf8(canonical), "seal");
            var request = new OperationService.LegacyMigrationEntitlementRequest(migration, sink, refund, verified, token, s.ctx());
            var result = core.operations().executeLegacyLoungeMigrationEntitlementAsync(request).get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.COMMITTED_VERIFIED, result.status());
            assertTrue(result.entitlementIdOrNull() != null);
            assertEquals("REJECTED", operationStatus(core, refund.idempotencyKey()));
            assertEquals(refund.expectedAbortHash(), operationHash(core, refund.idempotencyKey()));
            assertEquals(95_000L, balance(core, s.ctx()));
            assertEquals(1, core.entitlements().listMailbox(new EntitlementService.MailboxRequest(PLAYER, s.ctx())).entries().size());

            var replay = core.operations().executeLegacyLoungeMigrationEntitlementAsync(request).get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.COMMITTED_VERIFIED, replay.status());
            assertTrue(replay.replay());
            assertEquals(95_000L, balance(core, s.ctx()));
        }
    }

    @Test
    void legacyMigrationRefusesWhenAlreadyRefundedOrSinkAbsent() throws Exception {
        // Already refunded.
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            fund(core, s.ctx(), 100_000L);
            String legacyOpId = UUID.randomUUID().toString();
            String canonical = "{\"id\":\"minecraft:oak_slab\"}";
            var sink = ExpectedOperationContract.legacyLoungeSink(
                    "lng-" + legacyOpId + "-claim-charge", PLAYER.value(), "fugu_coin", 5_000L, "lounge_claim_charge");
            var refund = ExpectedOperationContract.legacySourceRefund(
                    "lng-" + legacyOpId + "-claim-refund", PLAYER.value(), "fugu_coin", 5_000L, "lounge_claim_refund");
            var migration = ExpectedOperationContract.legacyLoungeMigrationEntitlement(
                    "lng-mig-" + legacyOpId, PLAYER.value(), "item", canonical,
                    Sha256.hexOfUtf8(canonical), legacyOpId);
            assertEquals(FuguErrorCode.OK, core.currency().postSinkCharge(new CurrencyService.PostingRequest(
                    new IdempotencyKey(sink.idempotencyKey()), PLAYER, UNUSED_SINK,
                    Money.ofMinor(COIN, 5_000L), s.ctx(), "lounge_claim_charge")).errorCode());
            assertEquals(FuguErrorCode.OK, core.currency().postSourceReward(new CurrencyService.PostingRequest(
                    new IdempotencyKey(refund.idempotencyKey()), PLAYER, UNUSED_SINK,
                    Money.ofMinor(COIN, 5_000L), s.ctx(), "lounge_claim_refund")).errorCode());
            var token = core.operationAuthorizationCore().issueAuthorizedOperationToken(
                    s.principals().lounge(), OperationAuthScope.LEGACY_MIGRATION_ENTITLEMENT, migration,
                    null, 0L, core.controlRegistry().coreControlEpoch(), 120_000L);
            var verified = VerifiedItemPayload.of(1, "EQ:fugu-lounge:billiards", "", canonical, Sha256.hexOfUtf8(canonical), "seal");
            var result = core.operations().executeLegacyLoungeMigrationEntitlementAsync(
                            new OperationService.LegacyMigrationEntitlementRequest(migration, sink, refund, verified, token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.VALIDATION_FAILED, result.status());
            assertTrue(core.entitlements().listMailbox(new EntitlementService.MailboxRequest(PLAYER, s.ctx())).entries().isEmpty());
            assertEquals(null, operationStatus(core, migration.idempotencyKey()));
        }
        // Sink absent: no refund tombstone is written either.
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            String legacyOpId = UUID.randomUUID().toString();
            String canonical = "{\"id\":\"minecraft:oak_slab\"}";
            var sink = ExpectedOperationContract.legacyLoungeSink(
                    "lng-" + legacyOpId + "-claim-charge", PLAYER.value(), "fugu_coin", 5_000L, "lounge_claim_charge");
            var refund = ExpectedOperationContract.legacySourceRefund(
                    "lng-" + legacyOpId + "-claim-refund", PLAYER.value(), "fugu_coin", 5_000L, "lounge_claim_refund");
            var migration = ExpectedOperationContract.legacyLoungeMigrationEntitlement(
                    "lng-mig-" + legacyOpId, PLAYER.value(), "item", canonical,
                    Sha256.hexOfUtf8(canonical), legacyOpId);
            var token = core.operationAuthorizationCore().issueAuthorizedOperationToken(
                    s.principals().lounge(), OperationAuthScope.LEGACY_MIGRATION_ENTITLEMENT, migration,
                    null, 0L, core.controlRegistry().coreControlEpoch(), 120_000L);
            var verified = VerifiedItemPayload.of(1, "EQ:fugu-lounge:billiards", "", canonical, Sha256.hexOfUtf8(canonical), "seal");
            var result = core.operations().executeLegacyLoungeMigrationEntitlementAsync(
                            new OperationService.LegacyMigrationEntitlementRequest(migration, sink, refund, verified, token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.VALIDATION_FAILED, result.status());
            assertEquals(null, operationStatus(core, refund.idempotencyKey()));
        }
    }

    @Test
    void currencyTokenBoundChargeSourceAndChargeGrant() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            fund(core, s.ctx(), 100_000L);

            // chargeCurrencyAndGrantEntitlementAsync: atomic twin of executeSinkEntitlementAsync.
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 30_000L);
            var token = chargeToken(core, s.principals(), contract);
            var grantRequest = new CurrencyService.ChargeAndGrantEntitlementRequest(
                    new IdempotencyKey(contract.idempotencyKey()), PLAYER, Money.ofMinor(COIN, 30_000L),
                    verifiedFor(contract), token, s.ctx());
            var granted = core.currency().chargeCurrencyAndGrantEntitlementAsync(grantRequest).get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, granted.errorCode());
            assertTrue(granted.entitlementId().isPresent());
            assertEquals(70_000L, balance(core, s.ctx()));
            var grantReplay = core.currency().chargeCurrencyAndGrantEntitlementAsync(grantRequest).get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, grantReplay.errorCode());
            assertTrue(grantReplay.replay());
            assertEquals(70_000L, balance(core, s.ctx()));

            // Amount substitution against the same token is refused before any TX write.
            var tampered = new CurrencyService.ChargeAndGrantEntitlementRequest(
                    new IdempotencyKey(contract.idempotencyKey()), PLAYER, Money.ofMinor(COIN, 999L),
                    verifiedFor(contract), token, s.ctx());
            var tamperedResult = core.currency().chargeCurrencyAndGrantEntitlementAsync(tampered).get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.VALIDATION_FAILED, tamperedResult.errorCode());
            assertEquals(70_000L, balance(core, s.ctx()));

            // Plain token-bound sink charge (legacy lounge sink contract).
            String legacyOpId = UUID.randomUUID().toString();
            var sinkContract = ExpectedOperationContract.legacyLoungeSink(
                    "lng-" + legacyOpId + "-claim-charge", PLAYER.value(), "fugu_coin", 5_000L, "lounge_claim_charge");
            var sinkToken = chargeToken(core, s.principals(), sinkContract);
            var charge = core.currency().chargeCurrencyAsync(new CurrencyService.ChargeCurrencyRequest(
                            new IdempotencyKey(sinkContract.idempotencyKey()), PLAYER, Money.ofMinor(COIN, 5_000L),
                            sinkToken, s.ctx(), "lounge_claim_charge"))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, charge.errorCode());
            assertEquals(65_000L, balance(core, s.ctx()));

            // Plain token-bound source reward (trader sell contract).
            var sellContract = ExpectedOperationContract.traderSellSource(
                    "trader-sell-2026-12-15-" + UUID.randomUUID() + "-blocks-" + UUID.randomUUID(),
                    PLAYER.value(), "fugu_coin", 700L);
            var sellToken = chargeToken(core, s.principals(), sellContract);
            var source = core.currency().sourceCurrencyAsync(new CurrencyService.SourceCurrencyRequest(
                            new IdempotencyKey(sellContract.idempotencyKey()), PLAYER, Money.ofMinor(COIN, 700L),
                            sellToken, s.ctx(), "trader_sell"))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, source.errorCode());
            assertEquals(65_700L, balance(core, s.ctx()));
            var sourceReplay = core.currency().sourceCurrencyAsync(new CurrencyService.SourceCurrencyRequest(
                            new IdempotencyKey(sellContract.idempotencyKey()), PLAYER, Money.ofMinor(COIN, 700L),
                            sellToken, s.ctx(), "trader_sell"))
                    .get(10, TimeUnit.SECONDS);
            assertTrue(sourceReplay.replay());
            assertEquals(65_700L, balance(core, s.ctx()));
        }

        // Insufficient funds on charge+grant commits the canonical tombstone.
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 30_000L);
            var token = chargeToken(core, s.principals(), contract);
            var result = core.currency().chargeCurrencyAndGrantEntitlementAsync(
                            new CurrencyService.ChargeAndGrantEntitlementRequest(
                                    new IdempotencyKey(contract.idempotencyKey()), PLAYER, Money.ofMinor(COIN, 30_000L),
                                    verifiedFor(contract), token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.VALIDATION_FAILED, result.errorCode());
            assertTrue(result.operationId().isPresent());
            assertEquals("REJECTED", operationStatus(core, contract.idempotencyKey()));
            assertEquals(contract.expectedAbortHash(), operationHash(core, contract.idempotencyKey()));
        }
    }

    private static VerifiedItemPayload sealedFor(ExpectedOperationContract contract, byte[] secret) {
        String seal = VerifiedItemPayload.computeItemSeal(
                secret,
                1,
                contract.equipmentKeyOrNull(),
                contract.optionArgOrNull() == null ? "" : contract.optionArgOrNull(),
                contract.canonicalPayloadJsonOrNull(),
                contract.payloadSha256OrNull());
        return VerifiedItemPayload.of(
                1,
                contract.equipmentKeyOrNull(),
                contract.optionArgOrNull() == null ? "" : contract.optionArgOrNull(),
                contract.canonicalPayloadJsonOrNull(),
                contract.payloadSha256OrNull(),
                seal);
    }

    @Test
    void wiredSealSecretRejectsForgedItemPayloadAtTxBegin() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            fund(core, s.ctx(), 100_000L);
            byte[] secret = new byte[32];
            java.util.Arrays.fill(secret, (byte) 3);
            core.setItemPayloadSealSecret(secret);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 10_000L);
            var token = chargeToken(core, s.principals(), contract);

            // Fake "test-seal" payloads are rejected once the boot secret is wired.
            var forged = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, verifiedFor(contract), token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.VALIDATION_FAILED, forged.status());
            assertEquals(100_000L, balance(core, s.ctx()));
            assertEquals(null, operationStatus(core, contract.idempotencyKey()));

            // CurrencyCore charge+grant twin rejects the same forged seal.
            var forgedGrant = core.currency().chargeCurrencyAndGrantEntitlementAsync(
                            new CurrencyService.ChargeAndGrantEntitlementRequest(
                                    new IdempotencyKey(contract.idempotencyKey()), PLAYER,
                                    Money.ofMinor(COIN, 10_000L), verifiedFor(contract), token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.VALIDATION_FAILED, forgedGrant.errorCode());
            assertEquals(null, operationStatus(core, contract.idempotencyKey()));

            // A payload sealed with the wired secret commits normally.
            var committed = core.operations().executeSinkEntitlementAsync(
                            new OperationService.SinkEntitlementRequest(contract, sealedFor(contract, secret), token, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.COMMITTED_VERIFIED, committed.status());
            assertEquals(90_000L, balance(core, s.ctx()));
        }
    }

    @Test
    void unwiredSealSecretFailsClosedUnlessTestOptInIsSet() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            // Manual setup WITHOUT the setup() helper's test opt-in: the default gate must
            // reject fake-sealed payloads instead of silently skipping seal verification.
            ControlContext ctx = B238ClaimTestSupport.activate(core, DEPLOYMENT, 1L);
            core.setClaimProofJournalReader(new B238ClaimTestSupport.FakeJournalReader());
            var principals = B238ClaimTestSupport.registerPrincipals(core);
            B238ClaimTestSupport.joinPlayer(core, PLAYER);
            core.controlRegistry().setGlobalEquipmentPurchasesEnabled(true);
            core.controlRegistry().setProviderActive("fugu-lounge", true);
            assertFalse(core.controlRegistry().allowUnsealedItemPayloadForTesting());
            fund(core, ctx, 100_000L);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 10_000L);
            var token = chargeToken(core, principals, contract);
            var request = new OperationService.SinkEntitlementRequest(contract, verifiedFor(contract), token, ctx);

            var rejected = core.operations().executeSinkEntitlementAsync(request).get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.VALIDATION_FAILED, rejected.status());
            assertEquals(null, operationStatus(core, contract.idempotencyKey()));
            assertEquals(100_000L, balance(core, ctx));

            // The CurrencyCore twin fails closed the same way.
            var grantRejected = core.currency().chargeCurrencyAndGrantEntitlementAsync(
                            new CurrencyService.ChargeAndGrantEntitlementRequest(
                                    new IdempotencyKey(contract.idempotencyKey()), PLAYER,
                                    Money.ofMinor(COIN, 10_000L), verifiedFor(contract), token, ctx))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.VALIDATION_FAILED, grantRejected.errorCode());
            assertEquals(null, operationStatus(core, contract.idempotencyKey()));

            // Explicit test-only opt-in re-enables fake seals for headless tests.
            core.setAllowUnsealedItemPayloadForTesting(true);
            var committed = core.operations().executeSinkEntitlementAsync(request).get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.COMMITTED_VERIFIED, committed.status());
            assertEquals(90_000L, balance(core, ctx));
        }
    }

    @Test
    void abortWithoutIssuedEvidenceWritesNoTombstone() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            var s = setup(core);
            fund(core, s.ctx(), 100_000L);
            var contract = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 10_000L);

            // Forged seal: never issued by Core, so no tombstone may be written.
            var forged = new AuthorizedOperationToken(
                    OperationAuthScope.ABORT_EXISTING_CONTRACT, contract.kind().name(),
                    contract.idempotencyKey(), contract.playerId(), contract.expectedPayloadHash(),
                    null, 0L, core.controlRegistry().coreControlEpoch(),
                    System.currentTimeMillis() + 120_000L, "0".repeat(64));
            var r1 = core.operations().abortUncommittedOperationAsync(
                            new OperationService.AbortOperationRequest(contract, forged, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.VALIDATION_FAILED, r1.status());
            assertEquals(null, operationStatus(core, contract.idempotencyKey()));

            // A token issued for a different contract (key/hash mismatch) is not evidence here.
            var other = OperationAuthorizationCoreTest.equipmentContract(PLAYER, 10_000L);
            var foreignAbort = abortToken(core, s.principals(), other);
            var r2 = core.operations().abortUncommittedOperationAsync(
                            new OperationService.AbortOperationRequest(contract, foreignAbort, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.VALIDATION_FAILED, r2.status());
            assertEquals(null, operationStatus(core, contract.idempotencyKey()));
            assertEquals(null, operationStatus(core, other.idempotencyKey()));

            // A CHARGE-scoped token is not abort evidence.
            var charge = chargeToken(core, s.principals(), contract);
            var r3 = core.operations().abortUncommittedOperationAsync(
                            new OperationService.AbortOperationRequest(contract, charge, s.ctx()))
                    .get(10, TimeUnit.SECONDS);
            assertEquals(OperationService.OperationExecutionStatus.VALIDATION_FAILED, r3.status());
            assertEquals(null, operationStatus(core, contract.idempotencyKey()));
            assertEquals(100_000L, balance(core, s.ctx()));
        }
    }

    // -------------------------------------------------------------------------------------------------
    // DB helpers
    // -------------------------------------------------------------------------------------------------

    private static String operationStatus(FuguCore core, String idempotencyKey) throws Exception {
        return operationField(core, idempotencyKey, "status");
    }

    private static String operationHash(FuguCore core, String idempotencyKey) throws Exception {
        return operationField(core, idempotencyKey, "payload_hash");
    }

    private static String operationField(FuguCore core, String idempotencyKey, String column) throws Exception {
        return core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = core.engine().connection()
                    .prepareStatement("SELECT " + column + " FROM operations WHERE idempotency_key = ?")) {
                ps.setString(1, idempotencyKey);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        });
    }

    private static int postingCount(FuguCore core, String operationId) throws Exception {
        if (operationId == null) {
            return -1;
        }
        return core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = core.engine().connection()
                    .prepareStatement("SELECT COUNT(*) FROM postings WHERE operation_id = ?")) {
                ps.setString(1, operationId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : -1;
                }
            }
        });
    }
}
