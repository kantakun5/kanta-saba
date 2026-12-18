package dev.fugu.lounge.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.entitlement.VerifiedItemPayload;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.api.operation.OperationInspectionResult.OperationLedgerStatus;
import dev.fugu.api.operation.OperationService;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.ClaimRecord;
import dev.fugu.lounge.db.LoungeDatabase.ClaimSourceKind;
import dev.fugu.lounge.db.LoungeDatabase.ClaimState;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-238 §8.2 legacy gate: INTENT tombstone, ENTITLED/DELIVERING delivered-proof or quarantine
 * (never writing undefined values into {@code lounge_claims}), REFUND_PENDING verification, and
 * the administrator-only explicit migration with a mandatory evidence id.
 */
class LoungeLegacyGateTest {

    private static LoungeDatabase openDb(Path path) throws IOException {
        LoungeDatabase db = new LoungeDatabase(path, 0);
        return db;
    }

    private static final class NullLedger implements Ledger {
        @Override
        public CompletableFuture<Long> getBalanceMinor(UUID playerId) {
            return CompletableFuture.completedFuture(0L);
        }

        @Override
        public CompletableFuture<Pay> sinkCharge(UUID opId, String step, UUID player, long minor) {
            throw new AssertionError("legacy gate must never charge");
        }

        @Override
        public CompletableFuture<Pay> sourceRefund(UUID opId, String step, UUID player, long minor) {
            throw new AssertionError("legacy gate must never refund");
        }

        @Override
        public CompletableFuture<Pay> holdFunds(UUID opId, String step, UUID from, UUID to, long minor) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> captureHold(UUID opId, String step, String holdOperationId) {
            return CompletableFuture.completedFuture(Pay.good());
        }

        @Override
        public CompletableFuture<Pay> releaseHold(UUID opId, String step, String holdOperationId) {
            return CompletableFuture.completedFuture(Pay.good());
        }
    }

    private static final class FakePort implements LoungeClaimService.LegacyCorePort {
        final Map<ExpectedOperationContract.Kind, OperationLedgerStatus> inspectByKind =
                new ConcurrentHashMap<>();
        final List<ExpectedOperationContract> inspectedContracts = new ArrayList<>();
        final List<ExpectedOperationContract> abortedContracts = new ArrayList<>();
        final List<OperationAuthScope> issuedScopes = new ArrayList<>();
        OperationService.OperationExecutionStatus abortStatus =
                OperationService.OperationExecutionStatus.ABORTED_FENCED;
        OperationService.OperationExecutionStatus migrationStatus =
                OperationService.OperationExecutionStatus.COMMITTED_VERIFIED;
        boolean snapshotProves;
        int verifyCalls;
        int executeMigrationCalls;
        ExpectedOperationContract lastMigration;
        ExpectedOperationContract lastSink;
        ExpectedOperationContract lastRefund;
        VerifiedItemPayload lastVerified;

        static VerifiedItemPayload fakeVerified(LoungeType type) {
            String key = "EQ:fugu-lounge:" + type.key();
            String json = "{\"id\":\"minecraft:dark_oak_slab\",\"count\":1,\"item_b64\":\"AA==\"}";
            return VerifiedItemPayload.of(1, key, "", json, "sha-" + type.key(), "seal");
        }

        private static OperationInspectionResult inspection(OperationLedgerStatus status) {
            return new OperationInspectionResult(status, OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE,
                    "op-1", "ent-1", null, null);
        }

        @Override
        public CompletableFuture<OperationInspectionResult> inspect(ExpectedOperationContract contract) {
            inspectedContracts.add(contract);
            OperationLedgerStatus status = inspectByKind.getOrDefault(
                    contract.kind(), OperationLedgerStatus.LOOKUP_UNAVAILABLE);
            return CompletableFuture.completedFuture(inspection(status));
        }

        @Override
        public CompletableFuture<OperationService.OperationExecutionResult> abort(
                ExpectedOperationContract contract, AuthorizedOperationToken token) {
            abortedContracts.add(contract);
            return CompletableFuture.completedFuture(switch (abortStatus) {
                case ABORTED_FENCED -> OperationService.OperationExecutionResult.abortedFenced("abort-op", false);
                case COMMITTED_VERIFIED -> OperationService.OperationExecutionResult.committed("op", "ent", false);
                default -> OperationService.OperationExecutionResult.error(abortStatus, dev.fugu.contracts.error.FuguErrorCode.INTERNAL, "abort-op");
            });
        }

        @Override
        public CompletableFuture<OperationService.OperationExecutionResult> executeMigration(
                ExpectedOperationContract migrationContract,
                ExpectedOperationContract expectedSink,
                ExpectedOperationContract expectedRefund,
                VerifiedItemPayload verifiedItem,
                AuthorizedOperationToken token) {
            executeMigrationCalls++;
            lastMigration = migrationContract;
            lastSink = expectedSink;
            lastRefund = expectedRefund;
            lastVerified = verifiedItem;
            return CompletableFuture.completedFuture(switch (migrationStatus) {
                case COMMITTED_VERIFIED ->
                        OperationService.OperationExecutionResult.committed("mig-op", "mig-ent", false);
                default -> OperationService.OperationExecutionResult.error(
                        migrationStatus, dev.fugu.contracts.error.FuguErrorCode.INTERNAL, "mig-op");
            });
        }

        @Override
        public AuthorizedOperationToken issueToken(OperationAuthScope scope, ExpectedOperationContract contract) {
            issuedScopes.add(scope);
            return new AuthorizedOperationToken(
                    scope, contract.kind().name(), contract.idempotencyKey(), contract.playerId(),
                    contract.expectedPayloadHash(), null, 0L, 0L,
                    System.currentTimeMillis() + 120_000L, "fake-seal");
        }

        @Override
        public VerifiedItemPayload verifyMigrationItem(LoungeType type) {
            verifyCalls++;
            return fakeVerified(type);
        }

        @Override
        public CompletableFuture<Boolean> snapshotProvesDelivered(UUID playerUuid, UUID opId) {
            return CompletableFuture.completedFuture(snapshotProves);
        }
    }

    private static ClaimRecord purchaseRow(
            UUID opId, UUID player, LoungeType type, ClaimState state, long amountMinor, long now) {
        return new ClaimRecord(
                LoungeClaimService.claimIdFor(opId), opId, player, type,
                ClaimSourceKind.PURCHASE, state, amountMinor, type == null ? "" : type.name(),
                0, now, now, now);
    }

    private static LoungeClaimService service(LoungeDatabase db, FakePort port) {
        LoungeClaimService claims = new LoungeClaimService(db, new NullLedger());
        claims.setLegacyCorePort(port);
        return claims;
    }

    @Test
    void intentAbsentSinkIsTombstonedThenArchivedAndDeleted(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakePort port = new FakePort();
        port.inspectByKind.put(
                ExpectedOperationContract.Kind.LEGACY_LOUNGE_SINK, OperationLedgerStatus.ABSENT_STILL_POSSIBLE);

        try (LoungeDatabase db = openDb(tempDir.resolve("gate-intent.db"))) {
            db.insertClaimIfAbsent(purchaseRow(opId, player, LoungeType.BILLIARDS, ClaimState.INTENT, 1_500_000L, 1000L));
            var report = service(db, port).evaluateLegacyPurchaseGateAsync(2000L).join();

            assertTrue(report.gateOpen());
            assertEquals(1, report.scanned());
            assertEquals(1, report.tombstonedIntent());
            assertEquals(0, report.quarantined());
            assertEquals(1, port.abortedContracts.size());
            assertEquals("lng-" + opId + "-claim-charge", port.abortedContracts.get(0).idempotencyKey());
            assertEquals(
                    List.of(OperationAuthScope.ABORT_EXISTING_CONTRACT), port.issuedScopes);
            assertTrue(db.findClaimByOpId(opId).isEmpty());
            var archived = db.findArchivedClaim(opId).orElseThrow();
            assertEquals("intent-tombstoned-aborted-fenced", archived.archiveReason());
            assertTrue(db.listLegacyQuarantine().isEmpty());
        }
    }

    @Test
    void intentChargedRowIsQuarantinedWithoutTouchingLiveRow(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakePort port = new FakePort();
        port.inspectByKind.put(
                ExpectedOperationContract.Kind.LEGACY_LOUNGE_SINK, OperationLedgerStatus.COMMITTED_VERIFIED);

        try (LoungeDatabase db = openDb(tempDir.resolve("gate-intent-charged.db"))) {
            db.insertClaimIfAbsent(purchaseRow(opId, player, LoungeType.DARTS, ClaimState.INTENT, 500_000L, 1000L));
            var report = service(db, port).evaluateLegacyPurchaseGateAsync(2000L).join();

            assertFalse(report.gateOpen());
            assertEquals(1, report.quarantined());
            assertEquals(0, port.abortedContracts.size());
            // Live row untouched: still INTENT, no undefined state written into lounge_claims.
            assertEquals(ClaimState.INTENT, db.findClaimByOpId(opId).orElseThrow().state());
            var quarantine = db.findLegacyQuarantine(opId).orElseThrow();
            assertEquals("LEGACY_INTENT_CHARGED", quarantine.reasonCode());
            assertFalse(db.isLegacyPurchaseGateClear());
        }
    }

    @Test
    void entitledRowWithSnapshotProofIsArchivedDelivered(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakePort port = new FakePort();
        port.snapshotProves = true;

        try (LoungeDatabase db = openDb(tempDir.resolve("gate-entitled-proof.db"))) {
            db.insertClaimIfAbsent(purchaseRow(opId, player, LoungeType.CARD_TABLE, ClaimState.ENTITLED, 800_000L, 1000L));
            var report = service(db, port).evaluateLegacyPurchaseGateAsync(2000L).join();

            assertTrue(report.gateOpen());
            assertEquals(1, report.archivedDelivered());
            assertTrue(db.findClaimByOpId(opId).isEmpty());
            var archived = db.findArchivedClaim(opId).orElseThrow();
            assertEquals(ClaimState.DELIVERED, archived.claim().state());
            assertEquals("snapshot-claim-op-id-proof", archived.archiveReason());
        }
    }

    @Test
    void entitledRowWithoutProofIsQuarantinedAndLiveStateUnchanged(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID deliveringOp = UUID.randomUUID();
        UUID entitledOp = UUID.randomUUID();
        FakePort port = new FakePort();
        port.snapshotProves = false;
        port.inspectByKind.put(
                ExpectedOperationContract.Kind.LEGACY_LOUNGE_MIGRATION_ENTITLEMENT,
                OperationLedgerStatus.ABSENT_STILL_POSSIBLE);

        try (LoungeDatabase db = openDb(tempDir.resolve("gate-entitled-unproven.db"))) {
            db.insertClaimIfAbsent(purchaseRow(entitledOp, player, LoungeType.POKER_TABLE, ClaimState.ENTITLED, 2_000_000L, 1000L));
            db.insertClaimIfAbsent(purchaseRow(deliveringOp, player, LoungeType.ROULETTE_TABLE, ClaimState.DELIVERING, 2_000_000L, 1100L));
            var report = service(db, port).evaluateLegacyPurchaseGateAsync(2000L).join();

            assertFalse(report.gateOpen());
            assertEquals(2, report.quarantined());
            // No auto mail creation and no state rewrite on the legacy table.
            assertEquals(ClaimState.ENTITLED, db.findClaimByOpId(entitledOp).orElseThrow().state());
            assertEquals(ClaimState.DELIVERING, db.findClaimByOpId(deliveringOp).orElseThrow().state());
            assertEquals("LEGACY_ENTITLED_UNPROVEN", db.findLegacyQuarantine(entitledOp).orElseThrow().reasonCode());
            assertEquals("LEGACY_DELIVERING_UNPROVEN", db.findLegacyQuarantine(deliveringOp).orElseThrow().reasonCode());
            assertEquals(2, db.listLegacyQuarantine().size());
            assertTrue(db.findArchivedClaim(entitledOp).isEmpty());
        }
    }

    @Test
    void entitledRowWithCommittedMigrationIsArchivedWithoutNewMail(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakePort port = new FakePort();
        port.snapshotProves = false;
        port.inspectByKind.put(
                ExpectedOperationContract.Kind.LEGACY_LOUNGE_MIGRATION_ENTITLEMENT,
                OperationLedgerStatus.COMMITTED_VERIFIED);

        try (LoungeDatabase db = openDb(tempDir.resolve("gate-entitled-migrated.db"))) {
            db.insertClaimIfAbsent(purchaseRow(opId, player, LoungeType.BLACKJACK_TABLE, ClaimState.ENTITLED, 2_000_000L, 1000L));
            var report = service(db, port).evaluateLegacyPurchaseGateAsync(2000L).join();

            assertTrue(report.gateOpen());
            assertEquals(1, report.archivedDelivered());
            assertEquals(0, port.executeMigrationCalls);
            assertTrue(db.findClaimByOpId(opId).isEmpty());
            assertEquals("migration-already-committed", db.findArchivedClaim(opId).orElseThrow().archiveReason());
        }
    }

    @Test
    void refundPendingArchivesOnlyWhenRefundContractCommitted(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID refundedOp = UUID.randomUUID();
        UUID unprovenOp = UUID.randomUUID();
        FakePort port = new FakePort();
        // Per-kind fake cannot distinguish two refund rows; run refunded case first, then flip.
        try (LoungeDatabase db = openDb(tempDir.resolve("gate-refund.db"))) {
            db.insertClaimIfAbsent(purchaseRow(refundedOp, player, LoungeType.BILLIARDS, ClaimState.REFUND_PENDING, 1_500_000L, 1000L));
            port.inspectByKind.put(
                    ExpectedOperationContract.Kind.LEGACY_SOURCE_REFUND, OperationLedgerStatus.COMMITTED_VERIFIED);
            var first = service(db, port).evaluateLegacyPurchaseGateAsync(2000L).join();
            assertTrue(first.gateOpen());
            assertEquals(1, first.archivedRefunded());
            assertTrue(db.findClaimByOpId(refundedOp).isEmpty());
            assertEquals(ClaimState.REFUNDED, db.findArchivedClaim(refundedOp).orElseThrow().claim().state());

            db.insertClaimIfAbsent(purchaseRow(unprovenOp, player, LoungeType.DARTS, ClaimState.REFUND_PENDING, 500_000L, 1000L));
            port.inspectByKind.put(
                    ExpectedOperationContract.Kind.LEGACY_SOURCE_REFUND, OperationLedgerStatus.ABSENT_STILL_POSSIBLE);
            var second = service(db, port).evaluateLegacyPurchaseGateAsync(3000L).join();
            assertFalse(second.gateOpen());
            assertEquals(ClaimState.REFUND_PENDING, db.findClaimByOpId(unprovenOp).orElseThrow().state());
            assertEquals(
                    "LEGACY_REFUND_PENDING_UNPROVEN",
                    db.findLegacyQuarantine(unprovenOp).orElseThrow().reasonCode());
        }
    }

    @Test
    void pickupRowsAreNeverScannedByTheGate(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID pickupOp = UUID.randomUUID();
        FakePort port = new FakePort();

        try (LoungeDatabase db = openDb(tempDir.resolve("gate-pickup.db"))) {
            db.insertClaimIfAbsent(new ClaimRecord(
                    LoungeClaimService.claimIdFor(pickupOp), pickupOp, player, LoungeType.DARTS,
                    ClaimSourceKind.PICKUP, ClaimState.INTENT, 0L, "install=t1", 0, 1000L, 1000L, 1000L));
            var report = service(db, port).evaluateLegacyPurchaseGateAsync(2000L).join();

            assertTrue(report.gateOpen());
            assertEquals(0, report.scanned());
            assertEquals(ClaimState.INTENT, db.findClaimByOpId(pickupOp).orElseThrow().state());
            assertTrue(db.findLegacyQuarantine(pickupOp).isEmpty());
            assertTrue(port.inspectedContracts.isEmpty());
        }
    }

    @Test
    void gateReevaluationResolvesPreviouslyQuarantinedRow(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakePort port = new FakePort();
        port.snapshotProves = false;

        try (LoungeDatabase db = openDb(tempDir.resolve("gate-reeval.db"))) {
            db.insertClaimIfAbsent(purchaseRow(opId, player, LoungeType.BILLIARDS, ClaimState.ENTITLED, 1_500_000L, 1000L));
            var first = service(db, port).evaluateLegacyPurchaseGateAsync(2000L).join();
            assertFalse(first.gateOpen());
            assertTrue(db.isLegacyQuarantined(opId));

            // Later proof appears (e.g. Core became available): same live row archives, quarantine clears.
            port.snapshotProves = true;
            var second = service(db, port).evaluateLegacyPurchaseGateAsync(3000L).join();
            assertTrue(second.gateOpen());
            assertTrue(db.findClaimByOpId(opId).isEmpty());
            assertTrue(db.findLegacyQuarantine(opId).isEmpty());
            assertTrue(db.isLegacyPurchaseGateClear());
        }
    }

    @Test
    void explicitMigrationRequiresEvidenceAndConfirmAndArchivesOnCommit(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakePort port = new FakePort();

        try (LoungeDatabase db = openDb(tempDir.resolve("gate-migrate.db"))) {
            db.insertClaimIfAbsent(purchaseRow(opId, player, LoungeType.ROULETTE_TABLE, ClaimState.ENTITLED, 2_000_000L, 1000L));
            db.quarantineLegacyClaim(new LoungeDatabase.LegacyQuarantineRecord(
                    opId, "LEGACY_ENTITLED_UNPROVEN", "state=ENTITLED", 1500L));
            LoungeClaimService claims = service(db, port);

            var noEvidence = claims.migrateLegacyPurchaseEntitlementAsync(opId, "  ", true, 2000L).join();
            assertFalse(noEvidence.ok());
            assertEquals("evidence-id-required", noEvidence.detail());
            assertEquals(0, port.executeMigrationCalls);

            var noConfirm = claims.migrateLegacyPurchaseEntitlementAsync(opId, "ev-1", false, 2000L).join();
            assertFalse(noConfirm.ok());
            assertEquals("confirm-undelivered-required", noConfirm.detail());
            assertEquals(0, port.executeMigrationCalls);

            var migrated = claims.migrateLegacyPurchaseEntitlementAsync(opId, "ev-42", true, 2100L).join();
            assertTrue(migrated.ok(), migrated.detail());
            assertEquals("mig-op", migrated.operationIdOrNull());
            assertEquals("mig-ent", migrated.entitlementIdOrNull());
            assertEquals(1, port.executeMigrationCalls);
            assertEquals(
                    List.of(OperationAuthScope.LEGACY_MIGRATION_ENTITLEMENT), port.issuedScopes);
            assertEquals("lng-" + opId + "-claim-charge", port.lastSink.idempotencyKey());
            assertEquals("lng-" + opId + "-claim-refund", port.lastRefund.idempotencyKey());
            assertEquals("lng-mig-" + opId, port.lastMigration.idempotencyKey());
            assertEquals(opId.toString(), port.lastMigration.legacyOpIdOrNull());
            assertEquals(port.lastVerified.canonicalPayloadJson(), port.lastMigration.canonicalPayloadJsonOrNull());
            assertEquals("lounge", port.lastSink.reasonOrNull());

            assertTrue(db.findClaimByOpId(opId).isEmpty());
            assertTrue(db.findLegacyQuarantine(opId).isEmpty());
            var archived = db.findArchivedClaim(opId).orElseThrow();
            assertEquals(ClaimState.DELIVERED, archived.claim().state());
            assertEquals("migrated-evidence:ev-42", archived.archiveReason());
            assertTrue(db.isLegacyPurchaseGateClear());

            // Replay is idempotent via the archive record.
            var replay = claims.migrateLegacyPurchaseEntitlementAsync(opId, "ev-42", true, 2200L).join();
            assertTrue(replay.ok());
            assertEquals("already-archived", replay.detail());
            assertEquals(1, port.executeMigrationCalls);
        }
    }

    @Test
    void explicitMigrationNonCommittedCoreOutcomeLeavesRowUntouched(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        FakePort port = new FakePort();
        port.migrationStatus = OperationService.OperationExecutionStatus.VALIDATION_FAILED;

        try (LoungeDatabase db = openDb(tempDir.resolve("gate-migrate-fail.db"))) {
            db.insertClaimIfAbsent(purchaseRow(opId, player, LoungeType.DARTS, ClaimState.ENTITLED, 500_000L, 1000L));
            var outcome = service(db, port)
                    .migrateLegacyPurchaseEntitlementAsync(opId, "ev-9", true, 2000L)
                    .join();

            assertFalse(outcome.ok());
            assertEquals(ClaimState.ENTITLED, db.findClaimByOpId(opId).orElseThrow().state());
            assertTrue(db.findArchivedClaim(opId).isEmpty());
            assertFalse(db.isLegacyPurchaseGateClear());
        }
    }

    @Test
    void contractBuildersMatchLegacyKeyFormatsAndReasons() {
        UUID opId = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        var sink = LoungeClaimService.legacySinkContract(opId, player, "fugu_coin", 1_500_000L);
        var refund = LoungeClaimService.legacyRefundContract(opId, player, "fugu_coin", 1_500_000L);
        assertEquals("lng-" + opId + "-claim-charge", sink.idempotencyKey());
        assertEquals("lng-" + opId + "-claim-refund", refund.idempotencyKey());
        assertEquals(player.toString(), sink.playerId());
        assertEquals("fugu_coin", sink.currencyIdOrNull());
        assertEquals(1_500_000L, sink.amountMinor());
        assertEquals("lounge", sink.reasonOrNull());
        assertEquals("lounge", refund.reasonOrNull());
        // Hashes must compute (key-format validation in the factories would throw otherwise).
        assertFalse(sink.expectedPayloadHash().isBlank());
        assertFalse(refund.expectedPayloadHash().isBlank());

        var migration = LoungeClaimService.legacyMigrationContract(
                opId, player, FakePort.fakeVerified(LoungeType.BILLIARDS));
        assertEquals("lng-mig-" + opId, migration.idempotencyKey());
        assertEquals(0L, migration.amountMinor());
        assertFalse(migration.expectedPayloadHash().isBlank());
    }

    @Test
    void quarantineTableIsSeparateAndArchiveIsAtomicAcrossReopen(@TempDir Path tempDir) throws Exception {
        UUID player = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        Path dbPath = tempDir.resolve("gate-persist.db");

        try (LoungeDatabase db = openDb(dbPath)) {
            db.insertClaimIfAbsent(purchaseRow(opId, player, LoungeType.BILLIARDS, ClaimState.ENTITLED, 1_500_000L, 1000L));
            assertTrue(db.quarantineLegacyClaim(new LoungeDatabase.LegacyQuarantineRecord(
                    opId, "LEGACY_ENTITLED_UNPROVEN", "notes", 1100L)));
            assertFalse(db.quarantineLegacyClaim(new LoungeDatabase.LegacyQuarantineRecord(
                    opId, "OTHER", "notes2", 1200L)));
            assertEquals(1, db.countLegacyQuarantine());
            assertEquals(1, db.countOpenPurchaseClaims());
            assertFalse(db.isLegacyPurchaseGateClear());
            // Quarantine never rewrote the live row.
            assertEquals(ClaimState.ENTITLED, db.findClaimByOpId(opId).orElseThrow().state());
        }

        try (LoungeDatabase reopened = openDb(dbPath)) {
            assertEquals(1, reopened.countLegacyQuarantine());
            assertTrue(reopened.archiveAndDeleteClaim(opId, ClaimState.DELIVERED, "migrated-evidence:ev-1", 2000L));
            assertTrue(reopened.findClaimByOpId(opId).isEmpty());
            assertTrue(reopened.listLegacyQuarantine().isEmpty());
            assertTrue(reopened.isLegacyPurchaseGateClear());
            // Idempotent re-archive after the live row is already gone.
            assertTrue(reopened.archiveAndDeleteClaim(opId, ClaimState.DELIVERED, "migrated-evidence:ev-1", 2100L));
            assertFalse(reopened.archiveAndDeleteClaim(UUID.randomUUID(), ClaimState.DELIVERED, "x", 2100L));
        }
    }

    @Test
    void emptyDatabaseGateIsClear(@TempDir Path tempDir) throws Exception {
        try (LoungeDatabase db = openDb(tempDir.resolve("gate-empty.db"))) {
            assertTrue(db.isLegacyPurchaseGateClear());
            var report = service(db, new FakePort()).evaluateLegacyPurchaseGateAsync(1000L).join();
            assertTrue(report.gateOpen());
            assertEquals(0, report.scanned());
        }
    }

    @Test
    void enumKindMapSanity() {
        // Guard the fake's per-kind map type used above compiles with all contract kinds present.
        Map<ExpectedOperationContract.Kind, Integer> counts =
                new EnumMap<>(ExpectedOperationContract.Kind.class);
        for (var kind : ExpectedOperationContract.Kind.values()) {
            counts.put(kind, 1);
        }
        assertEquals(6, counts.size());
    }
}
