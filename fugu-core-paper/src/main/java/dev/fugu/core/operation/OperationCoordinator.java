package dev.fugu.core.operation;

import dev.fugu.api.admission.AdmissionService;
import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.api.entitlement.VerifiedItemPayload;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.core.admission.AdmissionGate;
import dev.fugu.core.control.ControlPlane;
import dev.fugu.core.currency.CurrencyCore;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import dev.fugu.core.entitlement.EntitlementCore;
import dev.fugu.core.migration.MigrationRunner;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Core operation coordinator (B-238 design §3.1): 1-TX sink charge + entitlement, canonical
 * tombstone abort (usable in MAINTENANCE, bypassing admission), legacy-lounge migration grant, and
 * two-axis inspection. The single linearization point for stop/provider/epoch checks is TX begin on
 * the single-writer engine; everything before it is pre-validation only.
 */
public final class OperationCoordinator implements OperationService {
    private final SingleWriterSqliteEngine engine;
    private final AdmissionGate admissionGate;
    private final ControlPlane controlPlane;
    private final CurrencyCore currencyCore;
    private final EntitlementCore entitlementCore;
    private final CoreOperationControlRegistry registry;
    private final List<Consumer<PlayerId>> entitlementListeners = new CopyOnWriteArrayList<>();
    private volatile ClaimProofJournalReader claimProofJournalReader;

    public OperationCoordinator(
            SingleWriterSqliteEngine engine,
            AdmissionGate admissionGate,
            ControlPlane controlPlane,
            CurrencyCore currencyCore,
            EntitlementCore entitlementCore) {
        this(engine, admissionGate, controlPlane, currencyCore, entitlementCore,
                new CoreOperationControlRegistry());
    }

    public OperationCoordinator(
            SingleWriterSqliteEngine engine,
            AdmissionGate admissionGate,
            ControlPlane controlPlane,
            CurrencyCore currencyCore,
            EntitlementCore entitlementCore,
            CoreOperationControlRegistry registry) {
        this.engine = engine;
        this.admissionGate = admissionGate;
        this.controlPlane = controlPlane;
        this.currencyCore = currencyCore;
        this.entitlementCore = entitlementCore;
        this.registry = registry == null ? new CoreOperationControlRegistry() : registry;
    }

    public CoreOperationControlRegistry registry() {
        return registry;
    }

    public void setClaimProofJournalReader(ClaimProofJournalReader reader) {
        this.claimProofJournalReader = reader;
    }

    /**
     * Shares the boot-scoped {@link VerifiedItemPayload} seal secret with this coordinator (stored
     * on the shared registry, also read by {@code CurrencyCore}). Once wired, charge/migration TXs
     * re-verify the item seal at TX begin and reject forged, empty, or mismatched seals.
     */
    public void setItemPayloadSealSecret(byte[] secret) {
        registry.setItemPayloadSealSecret(secret);
    }

    /** Test-only opt-in (default false): accept unsealed payloads when no secret is wired. */
    public void setAllowUnsealedItemPayloadForTesting(boolean allow) {
        registry.setAllowUnsealedItemPayloadForTesting(allow);
    }

    public ClaimProofJournalReader claimProofJournalReader() {
        return claimProofJournalReader;
    }

    /** Called after a reward creates an AVAILABLE entitlement (runs on the writer thread). */
    public void addEntitlementListener(Consumer<PlayerId> listener) {
        if (listener != null) {
            entitlementListeners.add(listener);
        }
    }

    private void notifyEntitlementCreated(PlayerId playerId) {
        for (Consumer<PlayerId> listener : entitlementListeners) {
            try {
                listener.accept(playerId);
            } catch (RuntimeException ignored) {
                // A UI cache hook must never fail the reward transaction.
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Legacy reward path (unchanged)
    // -------------------------------------------------------------------------------------------------

    @Override
    public OperationResult executeReward(RewardOperationRequest request) {
        AdmissionService.AdmissionResult admission =
                admissionGate.admit(new AdmissionService.AdmissionRequest("reward", request.controlContext()));
        if (admission.errorCode() != FuguErrorCode.OK) {
            return OperationResult.error(admission.errorCode());
        }
        try {
            return engine.submitAndJoin(() -> executeRewardTx(request, admission.assignedContext()));
        } catch (SingleWriterSqliteEngine.QueueFullException ex) {
            return OperationResult.error(FuguErrorCode.QUEUE_FULL);
        } catch (ControlPlane.StaleEpochException ex) {
            return OperationResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
        } catch (RuntimeException ex) {
            if (ex instanceof SingleWriterSqliteEngine.QueueFullException
                    || ex.getCause() instanceof SingleWriterSqliteEngine.QueueFullException) {
                return OperationResult.error(FuguErrorCode.QUEUE_FULL);
            }
            if (ex instanceof ControlPlane.StaleEpochException
                    || ex.getCause() instanceof ControlPlane.StaleEpochException) {
                return OperationResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
            }
            throw ex;
        }
    }

    private OperationResult executeRewardTx(RewardOperationRequest request, ControlContext assigned)
            throws SQLException {
        controlPlane.fenceStaleOrThrow(assigned);
        if (request.sourceAmount().amountMinor() < 0) {
            return OperationResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        String payloadHash = CanonicalJson.encodeAndHashHex(Map.of(
                "amount_minor", request.sourceAmount().amountMinor(),
                "currency_id", request.sourceAmount().currencyId().value(),
                "entitlement_payload", request.entitlementPayloadJson(),
                "entitlement_type", request.entitlementType(),
                "idempotency_key", request.idempotencyKey().value(),
                "player_id", request.playerId().value()));
        try (PreparedStatement existing = engine.connection().prepareStatement(
                """
                SELECT o.operation_id, o.status, o.payload_hash, e.entitlement_id
                FROM operations o
                LEFT JOIN entitlements e ON e.operation_id = o.operation_id
                WHERE o.idempotency_key = ?
                """)) {
            existing.setString(1, request.idempotencyKey().value());
            try (ResultSet rs = existing.executeQuery()) {
                if (rs.next()) {
                    if (!payloadHash.equals(rs.getString("payload_hash"))) {
                        return OperationResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
                    }
                    return OperationResult.ok(
                            new OperationId(rs.getString("operation_id")),
                            OperationStatus.parseExact(OperationStatus.NAMESPACE, 1, rs.getString("status")),
                            rs.getString("entitlement_id"),
                            true);
                }
            }
        }
        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        currencyCore.insertCommittedOperation(
                operationId, request.idempotencyKey().value(), payloadHash, assigned, request.playerId().value());
        if (request.sourceAmount().isPositive()) {
            currencyCore.applySourceRewardLegs(operationId, request.playerId(), request.sourceAmount());
            currencyCore.scheduleBalanceCommitNotification(request.playerId());
        }
        EntitlementId entitlementId = entitlementCore.createAvailable(
                operationId, request.playerId(), request.entitlementType(), request.entitlementPayloadJson());
        if (!entitlementListeners.isEmpty()) {
            PlayerId recipient = request.playerId();
            engine.afterCommit(() -> notifyEntitlementCreated(recipient));
        }
        return OperationResult.ok(operationId, OperationStatus.COMMITTED, entitlementId.value(), false);
    }

    @Override
    public OperationResult getStatus(OperationId operationId) {
        return engine.submitAndJoin(() -> {
            try (PreparedStatement ps = engine.connection().prepareStatement(
                    """
                    SELECT o.status, e.entitlement_id
                    FROM operations o
                    LEFT JOIN entitlements e ON e.operation_id = o.operation_id
                    WHERE o.operation_id = ?
                    """)) {
                ps.setString(1, operationId.value());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return OperationResult.error(FuguErrorCode.NOT_FOUND);
                    }
                    return OperationResult.ok(
                            operationId,
                            OperationStatus.parseExact(OperationStatus.NAMESPACE, 1, rs.getString(1)),
                            rs.getString(2),
                            false);
                }
            }
        });
    }

    // -------------------------------------------------------------------------------------------------
    // B-238: 1-TX sink charge + entitlement
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<OperationExecutionResult> executeSinkEntitlementAsync(SinkEntitlementRequest request) {
        Objects.requireNonNull(request, "request");
        ExpectedOperationContract contract = request.contract();
        VerifiedItemPayload verified = request.verifiedItem();
        if (contract.kind() != ExpectedOperationContract.Kind.EQUIPMENT_SINK_ENTITLEMENT
                || !verified.canonicalPayloadJson().equals(contract.canonicalPayloadJsonOrNull())
                || !verified.payloadSha256().equals(contract.payloadSha256OrNull())
                || !verified.equipmentKey().equals(contract.equipmentKeyOrNull())
                || !verified.optionArg().equals(contract.optionArgOrNull())
                || request.authToken().scope() != OperationAuthScope.CHARGE_NEW_PURCHASE) {
            return CompletableFuture.completedFuture(OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.VALIDATION_FAILED,
                    FuguErrorCode.VALIDATION_FAILED, null));
        }
        AdmissionService.AdmissionResult admission =
                admissionGate.admit(new AdmissionService.AdmissionRequest("equipment.purchase", request.controlContext()));
        if (!admission.errorCode().isOk()) {
            return CompletableFuture.completedFuture(OperationExecutionResult.stoppedOrStaleBeforeTx());
        }
        ControlContext assigned = admission.assignedContext() != null
                ? admission.assignedContext() : request.controlContext();
        return engine.submit(() -> executeSinkTx(contract, verified, request.authToken(), assigned))
                .handle((result, error) -> error == null ? result : mapExecutionFailure(error));
    }

    private OperationExecutionResult executeSinkTx(
            ExpectedOperationContract contract,
            VerifiedItemPayload verified,
            AuthorizedOperationToken token,
            ControlContext assigned)
            throws SQLException {
        try {
            controlPlane.fenceStaleOrThrow(assigned);
        } catch (ControlPlane.StaleEpochException ex) {
            return OperationExecutionResult.stoppedOrStaleBeforeTx();
        }
        // TX-begin linearization point (design §3.1): every check below is inside BEGIN IMMEDIATE.
        // The verified item's HMAC seal is mandatory here (fail-closed): an unwired secret
        // rejects unless the explicit test-only opt-in was set on the registry.
        if (!registry.verifyVerifiedItemSealGate(verified)) {
            return OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.VALIDATION_FAILED,
                    FuguErrorCode.VALIDATION_FAILED, null);
        }
        if (!registry.verifyAuthorizedOperationToken(token, contract)
                || token.isExpiredAt(System.currentTimeMillis())) {
            return OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.VALIDATION_FAILED,
                    FuguErrorCode.VALIDATION_FAILED, null);
        }
        if (!registry.isGlobalEquipmentPurchasesEnabled()
                || token.expectedCoreControlEpoch() != registry.coreControlEpoch()) {
            return OperationExecutionResult.stoppedOrStaleBeforeTx();
        }
        if (token.providerIdOrNull() != null
                && !registry.isProviderActive(token.providerIdOrNull(), token.expectedProviderEpoch())) {
            return OperationExecutionResult.stoppedOrStaleBeforeTx();
        }

        ExistingCheck existing = verifyExistingLocked(contract);
        if (existing.status() == ExistingStatus.COMMITTED_VERIFIED) {
            return OperationExecutionResult.committed(existing.operationId(), existing.entitlementIdOrNull(), true);
        }
        if (existing.status() == ExistingStatus.ABORTED_FENCED) {
            return OperationExecutionResult.abortedFenced(existing.operationId(), true);
        }
        if (existing.status() == ExistingStatus.CONTRADICTORY) {
            return OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.CONTRADICTORY_OR_CORRUPT,
                    FuguErrorCode.IDEMPOTENCY_CONFLICT, existing.operationId());
        }

        PlayerId playerId = new PlayerId(contract.playerId());
        Money amount = Money.ofMinor(new CurrencyId(contract.currencyIdOrNull()), contract.amountMinor());
        long balance = currencyCore.balanceMinorLocked(playerId, amount.currencyId());
        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        if (balance < contract.amountMinor()) {
            currencyCore.insertRejectedOperation(
                    operationId, contract.idempotencyKey(), contract.expectedAbortHash(), assigned, contract.playerId());
            return OperationExecutionResult.insufficientFundsFenced(operationId.value());
        }
        currencyCore.insertCommittedOperation(
                operationId, contract.idempotencyKey(), contract.expectedPayloadHash(), assigned, contract.playerId());
        currencyCore.applySinkChargeLegs(operationId, playerId, amount);
        currencyCore.scheduleBalanceCommitNotification(playerId);
        EntitlementId entitlementId = entitlementCore.createAvailable(
                operationId, playerId, contract.entitlementTypeOrNull(), contract.canonicalPayloadJsonOrNull());
        if (!entitlementListeners.isEmpty()) {
            engine.afterCommit(() -> notifyEntitlementCreated(playerId));
        }
        return OperationExecutionResult.committed(operationId.value(), entitlementId.value(), false);
    }

    // -------------------------------------------------------------------------------------------------
    // B-238: tombstone abort (MAINTENANCE-safe: AdmissionGate deliberately not consulted)
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<OperationExecutionResult> abortUncommittedOperationAsync(AbortOperationRequest request) {
        Objects.requireNonNull(request, "request");
        ExpectedOperationContract contract = request.contract();
        if (request.authToken().scope() != OperationAuthScope.ABORT_EXISTING_CONTRACT) {
            return CompletableFuture.completedFuture(OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.VALIDATION_FAILED,
                    FuguErrorCode.VALIDATION_FAILED, null));
        }
        // Intentionally no AdmissionGate.admit(...) here: ABORT_EXISTING_CONTRACT must remain usable
        // during MAINTENANCE / while purchases are stopped / after provider deregistration.
        return engine.submit(() -> abortTx(contract, request.authToken(), request.controlContext()))
                .handle((result, error) -> error == null ? result : mapExecutionFailure(error));
    }

    private OperationExecutionResult abortTx(
            ExpectedOperationContract contract, AuthorizedOperationToken token, ControlContext ctx)
            throws SQLException {
        controlPlane.fenceStaleOrThrow(ctx);
        // Strict abort evidence (design §3.1): the tombstone may only be written for a contract
        // Core itself registered by issuing this exact ABORT token. Scope, idempotency key,
        // player, and the Core-recomputed payload hash must match the contract field-for-field,
        // the seal must be non-blank, unexpired, and backed by the registry's issued-record
        // store. A forged, mismatched, or never-issued token inserts nothing — an arbitrary
        // unseen key can never be fenced by a self-made token.
        boolean evidenceOk = token.scope() == OperationAuthScope.ABORT_EXISTING_CONTRACT
                && token.sealHex() != null
                && !token.sealHex().isBlank()
                && token.contractKind().equals(contract.kind().name())
                && token.idempotencyKey().equals(contract.idempotencyKey())
                && token.playerId().equals(contract.playerId())
                && token.expectedPayloadHash().equals(contract.expectedPayloadHash())
                && !token.isExpiredAt(System.currentTimeMillis())
                && registry.issuedOperationToken(token)
                        .filter(issued -> issued.scope() == OperationAuthScope.ABORT_EXISTING_CONTRACT)
                        .isPresent()
                && registry.verifyAuthorizedOperationToken(token, contract);
        if (!evidenceOk) {
            return OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.VALIDATION_FAILED,
                    FuguErrorCode.VALIDATION_FAILED, null);
        }
        ExistingCheck existing = verifyExistingLocked(contract);
        if (existing.status() == ExistingStatus.COMMITTED_VERIFIED) {
            return OperationExecutionResult.committed(existing.operationId(), existing.entitlementIdOrNull(), true);
        }
        if (existing.status() == ExistingStatus.ABORTED_FENCED) {
            return OperationExecutionResult.abortedFenced(existing.operationId(), true);
        }
        if (existing.status() == ExistingStatus.CONTRADICTORY) {
            return OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.CONTRADICTORY_OR_CORRUPT,
                    FuguErrorCode.IDEMPOTENCY_CONFLICT, existing.operationId());
        }
        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        currencyCore.insertRejectedOperation(
                operationId, contract.idempotencyKey(), contract.expectedAbortHash(), ctx, contract.playerId());
        return OperationExecutionResult.abortedFenced(operationId.value(), false);
    }

    // -------------------------------------------------------------------------------------------------
    // B-238: legacy lounge migration entitlement (1 TX)
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<OperationExecutionResult> executeLegacyLoungeMigrationEntitlementAsync(
            LegacyMigrationEntitlementRequest request) {
        Objects.requireNonNull(request, "request");
        ExpectedOperationContract migration = request.migrationContract();
        ExpectedOperationContract sink = request.expectedSink();
        ExpectedOperationContract refund = request.expectedRefund();
        VerifiedItemPayload verified = request.verifiedItem();
        boolean shapeOk = migration.kind() == ExpectedOperationContract.Kind.LEGACY_LOUNGE_MIGRATION_ENTITLEMENT
                && sink.kind() == ExpectedOperationContract.Kind.LEGACY_LOUNGE_SINK
                && refund.kind() == ExpectedOperationContract.Kind.LEGACY_SOURCE_REFUND
                && migration.playerId().equals(sink.playerId())
                && migration.playerId().equals(refund.playerId())
                && sink.idempotencyKey().equals("lng-" + migration.legacyOpIdOrNull() + "-claim-charge")
                && refund.idempotencyKey().equals("lng-" + migration.legacyOpIdOrNull() + "-claim-refund")
                && migration.idempotencyKey().equals("lng-mig-" + migration.legacyOpIdOrNull())
                && verified.canonicalPayloadJson().equals(migration.canonicalPayloadJsonOrNull())
                && verified.payloadSha256().equals(migration.payloadSha256OrNull())
                && request.authToken().scope() == OperationAuthScope.LEGACY_MIGRATION_ENTITLEMENT;
        if (!shapeOk) {
            return CompletableFuture.completedFuture(OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.VALIDATION_FAILED,
                    FuguErrorCode.VALIDATION_FAILED, null));
        }
        AdmissionService.AdmissionResult admission =
                admissionGate.admit(new AdmissionService.AdmissionRequest("lounge.migration", request.controlContext()));
        if (!admission.errorCode().isOk()) {
            return CompletableFuture.completedFuture(OperationExecutionResult.stoppedOrStaleBeforeTx());
        }
        ControlContext assigned = admission.assignedContext() != null
                ? admission.assignedContext() : request.controlContext();
        return engine.submit(() -> migrationTx(migration, sink, refund, verified, request.authToken(), assigned))
                .handle((result, error) -> error == null ? result : mapExecutionFailure(error));
    }

    private OperationExecutionResult migrationTx(
            ExpectedOperationContract migration,
            ExpectedOperationContract sink,
            ExpectedOperationContract refund,
            VerifiedItemPayload verified,
            AuthorizedOperationToken token,
            ControlContext assigned) throws SQLException {
        try {
            controlPlane.fenceStaleOrThrow(assigned);
        } catch (ControlPlane.StaleEpochException ex) {
            return OperationExecutionResult.stoppedOrStaleBeforeTx();
        }
        if (!registry.verifyVerifiedItemSealGate(verified)) {
            return OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.VALIDATION_FAILED,
                    FuguErrorCode.VALIDATION_FAILED, null);
        }
        if (!registry.verifyAuthorizedOperationToken(token, migration)) {
            return OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.VALIDATION_FAILED,
                    FuguErrorCode.VALIDATION_FAILED, null);
        }
        ExistingCheck existingMigration = verifyExistingLocked(migration);
        if (existingMigration.status() == ExistingStatus.COMMITTED_VERIFIED) {
            return OperationExecutionResult.committed(
                    existingMigration.operationId(), existingMigration.entitlementIdOrNull(), true);
        }
        if (existingMigration.status() == ExistingStatus.ABORTED_FENCED) {
            return OperationExecutionResult.abortedFenced(existingMigration.operationId(), true);
        }
        if (existingMigration.status() == ExistingStatus.CONTRADICTORY) {
            return OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.CONTRADICTORY_OR_CORRUPT,
                    FuguErrorCode.IDEMPOTENCY_CONFLICT, existingMigration.operationId());
        }
        // ① Old sink must be a verified committed charge.
        ExistingCheck sinkCheck = verifyExistingLocked(sink);
        if (sinkCheck.status() != ExistingStatus.COMMITTED_VERIFIED) {
            return OperationExecutionResult.error(
                    sinkCheck.status() == ExistingStatus.CONTRADICTORY
                            ? OperationService.OperationExecutionStatus.CONTRADICTORY_OR_CORRUPT
                            : OperationService.OperationExecutionStatus.VALIDATION_FAILED,
                    FuguErrorCode.VALIDATION_FAILED, sinkCheck.operationId());
        }
        // ② Refund: absent -> tombstone in this TX; canonical tombstone -> ok; committed -> already refunded, refuse.
        ExistingCheck refundCheck = verifyExistingLocked(refund);
        if (refundCheck.status() == ExistingStatus.COMMITTED_VERIFIED) {
            return OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.VALIDATION_FAILED,
                    FuguErrorCode.VALIDATION_FAILED, refundCheck.operationId());
        }
        if (refundCheck.status() == ExistingStatus.CONTRADICTORY) {
            return OperationExecutionResult.error(
                    OperationService.OperationExecutionStatus.CONTRADICTORY_OR_CORRUPT,
                    FuguErrorCode.IDEMPOTENCY_CONFLICT, refundCheck.operationId());
        }
        if (refundCheck.status() == ExistingStatus.ABSENT) {
            OperationId refundOpId = new OperationId(UUID.randomUUID().toString());
            currencyCore.insertRejectedOperation(
                    refundOpId, refund.idempotencyKey(), refund.expectedAbortHash(), assigned, refund.playerId());
        }
        // ③ Zero-charge migration entitlement.
        OperationId operationId = new OperationId(UUID.randomUUID().toString());
        currencyCore.insertCommittedOperation(
                operationId, migration.idempotencyKey(), migration.expectedPayloadHash(), assigned, migration.playerId());
        PlayerId playerId = new PlayerId(migration.playerId());
        EntitlementId entitlementId = entitlementCore.createAvailable(
                operationId, playerId, migration.entitlementTypeOrNull(), migration.canonicalPayloadJsonOrNull());
        if (!entitlementListeners.isEmpty()) {
            engine.afterCommit(() -> notifyEntitlementCreated(playerId));
        }
        return OperationExecutionResult.committed(operationId.value(), entitlementId.value(), false);
    }

    // -------------------------------------------------------------------------------------------------
    // B-238: existing-operation verification (axis 1) shared by charge / abort / migration
    // -------------------------------------------------------------------------------------------------

    private enum ExistingStatus { ABSENT, COMMITTED_VERIFIED, ABORTED_FENCED, CONTRADICTORY }

    private record ExistingCheck(ExistingStatus status, String operationId, String entitlementIdOrNull) {}

    private ExistingCheck verifyExistingLocked(ExpectedOperationContract contract) throws SQLException {
        OperationRow op = loadOperationByKey(contract.idempotencyKey());
        if (op == null) {
            return new ExistingCheck(ExistingStatus.ABSENT, null, null);
        }
        if (!contract.playerId().equals(op.playerId())) {
            return new ExistingCheck(ExistingStatus.CONTRADICTORY, op.operationId(), null);
        }
        if ("COMMITTED".equals(op.status())) {
            if (!contract.expectedPayloadHash().equals(op.payloadHash())) {
                return new ExistingCheck(ExistingStatus.CONTRADICTORY, op.operationId(), null);
            }
            EntitlementCore.LoadedEntitlement entitlement = verifyCommittedFactsLocked(contract, op.operationId());
            if (isEntitlementBearing(contract.kind()) && entitlement == null) {
                return new ExistingCheck(ExistingStatus.CONTRADICTORY, op.operationId(), null);
            }
            if (!isEntitlementBearing(contract.kind())
                    && !entitlementCore.listByOperationId(op.operationId()).isEmpty()) {
                return new ExistingCheck(ExistingStatus.CONTRADICTORY, op.operationId(), null);
            }
            if (!verifyLegsLocked(contract, op.operationId())) {
                return new ExistingCheck(ExistingStatus.CONTRADICTORY, op.operationId(), null);
            }
            return new ExistingCheck(
                    ExistingStatus.COMMITTED_VERIFIED, op.operationId(),
                    entitlement == null ? null : entitlement.entitlementId());
        }
        if ("REJECTED".equals(op.status())) {
            if (contract.expectedAbortHash().equals(op.payloadHash())
                    && countPostings(op.operationId()) == 0
                    && entitlementCore.listByOperationId(op.operationId()).isEmpty()
                    && countClaimAttemptsForOperation(op.operationId()) == 0) {
                return new ExistingCheck(ExistingStatus.ABORTED_FENCED, op.operationId(), null);
            }
            return new ExistingCheck(ExistingStatus.CONTRADICTORY, op.operationId(), null);
        }
        return new ExistingCheck(ExistingStatus.CONTRADICTORY, op.operationId(), null);
    }

    /**
     * Verifies entitlement facts for a committed operation. Returns the entitlement, or {@code null}
     * when the contract legitimately has none (verifyLegs still runs) or when facts contradict (the
     * caller distinguishes via {@link #isEntitlementBearing}).
     */
    private EntitlementCore.LoadedEntitlement verifyCommittedFactsLocked(
            ExpectedOperationContract contract, String operationId) throws SQLException {
        List<EntitlementCore.LoadedEntitlement> ents = entitlementCore.listByOperationId(operationId);
        if (!isEntitlementBearing(contract.kind())) {
            return ents.isEmpty() ? null : null;
        }
        if (ents.size() != 1) {
            return null;
        }
        EntitlementCore.LoadedEntitlement ent = ents.get(0);
        if (!contract.playerId().equals(ent.playerId())
                || !Objects.equals(contract.entitlementTypeOrNull(), ent.entitlementType())
                || !Objects.equals(contract.canonicalPayloadJsonOrNull(), ent.payloadJson())) {
            return null;
        }
        return ent;
    }

    private static boolean isEntitlementBearing(ExpectedOperationContract.Kind kind) {
        return kind == ExpectedOperationContract.Kind.EQUIPMENT_SINK_ENTITLEMENT
                || kind == ExpectedOperationContract.Kind.LEGACY_LOUNGE_MIGRATION_ENTITLEMENT;
    }

    private boolean verifyLegsLocked(ExpectedOperationContract contract, String operationId) throws SQLException {
        List<String[]> rows = new ArrayList<>();
        try (PreparedStatement ps = engine.connection().prepareStatement(
                """
                SELECT p.account_id, p.currency_id, p.amount_minor, p.leg_kind, a.currency_id
                FROM postings p LEFT JOIN accounts a ON a.account_id = p.account_id
                WHERE p.operation_id = ?
                """)) {
            ps.setString(1, operationId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getString(1) == null || rs.getString(5) == null) {
                        return false;
                    }
                    rows.add(new String[] {
                        rs.getString(1), rs.getString(2), String.valueOf(rs.getLong(3)), rs.getString(4), rs.getString(5)
                    });
                }
            }
        }
        List<String[]> expected = expectedLegs(contract);
        if (expected == null || rows.size() != expected.size()) {
            return false;
        }
        for (String[] exp : expected) {
            boolean found = false;
            for (String[] row : rows) {
                if (java.util.Arrays.equals(row, exp)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    private static List<String[]> expectedLegs(ExpectedOperationContract contract) {
        String currency = contract.currencyIdOrNull();
        String playerAccount = "player:" + contract.playerId() + ":" + currency;
        long amount = contract.amountMinor();
        return switch (contract.kind()) {
            case EQUIPMENT_SINK_ENTITLEMENT, LEGACY_LOUNGE_SINK -> List.of(
                    new String[] {playerAccount, currency, String.valueOf(-amount), "SINK", currency},
                    new String[] {"system:sink", currency, String.valueOf(amount), "SINK", currency});
            case LEGACY_SOURCE_REFUND, TRADER_SELL_SOURCE, MINION_SELL_SOURCE -> List.of(
                    new String[] {"system:source", currency, String.valueOf(-amount), "SOURCE", currency},
                    new String[] {playerAccount, currency, String.valueOf(amount), "SINK", currency});
            case LEGACY_LOUNGE_MIGRATION_ENTITLEMENT -> List.of();
        };
    }

    private OperationRow loadOperationByKey(String idempotencyKey) throws SQLException {
        try (PreparedStatement ps = engine.connection().prepareStatement(
                "SELECT operation_id, status, payload_hash, player_id FROM operations WHERE idempotency_key = ?")) {
            ps.setString(1, idempotencyKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new OperationRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4));
            }
        }
    }

    private int countPostings(String operationId) throws SQLException {
        try (PreparedStatement ps = engine.connection()
                .prepareStatement("SELECT COUNT(*) FROM postings WHERE operation_id = ?")) {
            ps.setString(1, operationId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private int countClaimAttemptsForOperation(String operationId) throws SQLException {
        try (PreparedStatement ps = engine.connection().prepareStatement(
                """
                SELECT COUNT(*) FROM claim_attempts ca
                JOIN entitlements e ON e.entitlement_id = ca.entitlement_id
                WHERE e.operation_id = ?
                """)) {
            ps.setString(1, operationId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private record OperationRow(String operationId, String status, String payloadHash, String playerId) {}

    private static OperationExecutionResult mapExecutionFailure(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof SingleWriterSqliteEngine.QueueFullException) {
            return OperationExecutionResult.lookupUnavailable();
        }
        if (cause instanceof ControlPlane.StaleEpochException) {
            return OperationExecutionResult.stoppedOrStaleBeforeTx();
        }
        if (cause instanceof RuntimeException re) {
            throw re;
        }
        throw new CompletionException(cause);
    }

    // -------------------------------------------------------------------------------------------------
    // B-238: two-axis inspection (Step 1 Core snapshot, Step 2 off-writer journal composition)
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<OperationInspectionResult> inspectOperationByIdempotencyKeyAsync(
            OperationInspectionRequest request) {
        Objects.requireNonNull(request, "request");
        AdmissionService.AdmissionResult admission =
                admissionGate.admit(new AdmissionService.AdmissionRequest("operation.inspect", request.controlContext()));
        if (!admission.errorCode().isOk()) {
            return CompletableFuture.completedFuture(
                    OperationInspectionResult.lookupUnavailable("admission rejected: " + admission.errorCode()));
        }
        ControlContext assigned = admission.assignedContext() != null
                ? admission.assignedContext() : request.controlContext();
        ExpectedOperationContract contract = request.contract();
        return engine.submit(() -> {
                    try {
                        controlPlane.fenceStaleOrThrow(assigned);
                    } catch (ControlPlane.StaleEpochException ex) {
                        return InspectSnapshot.lookupUnavailable("stale control epoch");
                    }
                    return snapshotLocked(contract);
                })
                .handle((snapshot, error) -> {
                    if (error != null) {
                        Throwable cause = error;
                        while (cause instanceof CompletionException && cause.getCause() != null) {
                            cause = cause.getCause();
                        }
                        if (cause instanceof SingleWriterSqliteEngine.QueueFullException
                                || cause instanceof SQLException) {
                            return InspectSnapshot.lookupUnavailable("core snapshot unavailable");
                        }
                        if (cause instanceof RuntimeException re) {
                            throw re;
                        }
                        throw new CompletionException(cause);
                    }
                    return snapshot;
                })
                .thenCompose(snapshot -> composeDeliveryAxis(contract, assigned, snapshot));
    }

    private InspectSnapshot snapshotLocked(ExpectedOperationContract contract) throws SQLException {
        OperationRow op = loadOperationByKey(contract.idempotencyKey());
        long opsCount;
        try (ResultSet rs = engine.connection().createStatement().executeQuery("SELECT COUNT(*) FROM operations")) {
            rs.next();
            opsCount = rs.getLong(1);
        }
        if (op == null) {
            return new InspectSnapshot(
                    OperationInspectionResult.OperationLedgerStatus.ABSENT_STILL_POSSIBLE,
                    null, null, List.of(), List.of(), List.of(), opsCount, null);
        }
        List<EntitlementCore.LoadedEntitlement> ents = entitlementCore.listByOperationId(op.operationId());
        List<AttemptRow> attempts = new ArrayList<>();
        for (EntitlementCore.LoadedEntitlement ent : ents) {
            attempts.addAll(loadAttemptsForEntitlement(ent.entitlementId()));
        }
        // Intent rows (for payload/save-gen binding on the delivery axis), keyed by attempt below.
        List<IntentRow> intents = new ArrayList<>();
        for (AttemptRow attempt : attempts) {
            IntentRow intent = loadIntent(attempt.claimAttemptId());
            if (intent != null) {
                intents.add(intent);
            }
        }
        OperationInspectionResult.OperationLedgerStatus axis1;
        if ("COMMITTED".equals(op.status())) {
            boolean ok = contract.playerId().equals(op.playerId())
                    && contract.expectedPayloadHash().equals(op.payloadHash())
                    && verifyLegsLocked(contract, op.operationId());
            if (ok && isEntitlementBearing(contract.kind())) {
                EntitlementCore.LoadedEntitlement ent =
                        verifyCommittedFactsLocked(contract, op.operationId());
                ok = ent != null;
            } else if (ok) {
                ok = ents.isEmpty();
            }
            axis1 = ok
                    ? OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED
                    : OperationInspectionResult.OperationLedgerStatus.CONTRADICTORY_OR_CORRUPT;
        } else if ("REJECTED".equals(op.status())) {
            boolean fenced = contract.playerId().equals(op.playerId())
                    && contract.expectedAbortHash().equals(op.payloadHash())
                    && countPostings(op.operationId()) == 0
                    && ents.isEmpty()
                    && attempts.isEmpty();
            axis1 = fenced
                    ? OperationInspectionResult.OperationLedgerStatus.ABORTED_FENCED
                    : OperationInspectionResult.OperationLedgerStatus.CONTRADICTORY_OR_CORRUPT;
        } else {
            axis1 = OperationInspectionResult.OperationLedgerStatus.CONTRADICTORY_OR_CORRUPT;
        }
        return new InspectSnapshot(axis1, op.operationId(), op.playerId(), ents, attempts, intents, opsCount, null);
    }

    private CompletableFuture<OperationInspectionResult> composeDeliveryAxis(
            ExpectedOperationContract contract, ControlContext assigned, InspectSnapshot snapshot) {
        if (snapshot.lookupFailureDetail() != null) {
            return CompletableFuture.completedFuture(
                    OperationInspectionResult.lookupUnavailable(snapshot.lookupFailureDetail()));
        }
        if (snapshot.axis1() != OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED) {
            return CompletableFuture.completedFuture(new OperationInspectionResult(
                    snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE,
                    snapshot.operationId(), null, null, null));
        }
        if (!isEntitlementBearing(contract.kind()) || snapshot.entitlements().isEmpty()) {
            return CompletableFuture.completedFuture(new OperationInspectionResult(
                    snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE,
                    snapshot.operationId(), null, null, null));
        }
        EntitlementCore.LoadedEntitlement ent = snapshot.entitlements().get(0);
        String entitlementId = ent.entitlementId();
        ClaimProofJournalReader reader = claimProofJournalReader;
        if (reader == null) {
            return CompletableFuture.completedFuture(
                    OperationInspectionResult.deliveryLookupUnavailable(
                            snapshot.operationId(), entitlementId, "claim-proof journal reader is not wired"));
        }
        ClaimProofJournalReader.RestoreLedgerVerification verification;
        try {
            verification = reader.verifyRestoreLedgerForClaim(
                    assigned.deploymentId().value(), MigrationRunner.MAX_SCHEMA_VERSION, snapshot.operationsCount());
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(
                    OperationInspectionResult.deliveryLookupUnavailable(
                            snapshot.operationId(), entitlementId, "restore verification failed: " + ex.getMessage()));
        }
        if (verification == null || !verification.ok()) {
            return CompletableFuture.completedFuture(
                    OperationInspectionResult.deliveryLookupUnavailable(
                            snapshot.operationId(), entitlementId, "restore ledger verification failed closed"));
        }

        List<AttemptRow> attempts = snapshot.attempts();
        // Contradiction / quarantine priority before any single normal condition (design §3.1).
        for (AttemptRow attempt : attempts) {
            if (!contract.playerId().equals(attempt.playerId())
                    || !entitlementId.equals(attempt.entitlementId())) {
                return CompletableFuture.completedFuture(new OperationInspectionResult(
                        snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.CLAIM_QUARANTINED,
                        snapshot.operationId(), entitlementId, attempt.claimAttemptId(), "attempt player/entitlement mismatch"));
            }
        }
        for (AttemptRow attempt : attempts) {
            if (attempt.status() == ClaimStatus.QUARANTINED) {
                return CompletableFuture.completedFuture(new OperationInspectionResult(
                        snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.CLAIM_QUARANTINED,
                        snapshot.operationId(), entitlementId, attempt.claimAttemptId(), null));
            }
        }

        switch (ent.status()) {
            case CANCELLED, EXPIRED -> {
                return CompletableFuture.completedFuture(new OperationInspectionResult(
                        snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.CANCELLED_OR_EXPIRED,
                        snapshot.operationId(), entitlementId, null, null));
            }
            case AVAILABLE -> {
                for (AttemptRow attempt : attempts) {
                    if (attempt.status() == ClaimStatus.CLAIMING
                            || attempt.status() == ClaimStatus.PENDING_RETRY
                            || attempt.status() == ClaimStatus.DELIVERED) {
                        return CompletableFuture.completedFuture(new OperationInspectionResult(
                                snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.CLAIM_IN_PROGRESS,
                                snapshot.operationId(), entitlementId, attempt.claimAttemptId(), null));
                    }
                    if (attempt.status() == ClaimStatus.CLAIMED) {
                        // CLAIMED attempt but entitlement still AVAILABLE: inconsistent generations.
                        return CompletableFuture.completedFuture(OperationInspectionResult.deliveryLookupUnavailable(
                                snapshot.operationId(), entitlementId, "claimed attempt with AVAILABLE entitlement"));
                    }
                }
                return CompletableFuture.completedFuture(new OperationInspectionResult(
                        snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.UNCLAIMED_AVAILABLE,
                        snapshot.operationId(), entitlementId, null, null));
            }
            case FULFILLED -> {
                List<AttemptRow> claimed = attempts.stream()
                        .filter(a -> a.status() == ClaimStatus.CLAIMED)
                        .toList();
                if (claimed.size() != 1) {
                    return CompletableFuture.completedFuture(new OperationInspectionResult(
                            snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.FULFILLED_UNPROVEN_ANOMALY,
                            snapshot.operationId(), entitlementId,
                            claimed.isEmpty() ? null : claimed.get(0).claimAttemptId(),
                            "expected exactly one CLAIMED attempt"));
                }
                AttemptRow attempt = claimed.get(0);
                dev.fugu.contracts.ids.ClaimAttemptId attemptId =
                        new dev.fugu.contracts.ids.ClaimAttemptId(attempt.claimAttemptId());
                CompletableFuture<Optional<ClaimProofJournalReader.ClaimProofRecord>> lookup;
                try {
                    lookup = reader.lookupProofAsync(attemptId);
                } catch (RuntimeException ex) {
                    return CompletableFuture.completedFuture(
                            OperationInspectionResult.deliveryLookupUnavailable(
                                    snapshot.operationId(), entitlementId, "journal lookup failed: " + ex.getMessage()));
                }
                return lookup.handle((found, error) -> {
                    if (error != null || found == null || found.isEmpty()) {
                        if (error != null) {
                            return OperationInspectionResult.deliveryLookupUnavailable(
                                    snapshot.operationId(), entitlementId, "journal lookup unavailable");
                        }
                        return new OperationInspectionResult(
                                snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.FULFILLED_UNPROVEN_ANOMALY,
                                snapshot.operationId(), entitlementId, attempt.claimAttemptId(),
                                "claim-proof journal original missing");
                    }
                    ClaimProofJournalReader.ClaimProofRecord record = found.get();
                    IntentRow intent = snapshot.intents().stream()
                            .filter(i -> i.claimAttemptId().equals(attempt.claimAttemptId()))
                            .findFirst().orElse(null);
                    boolean matches = record.claimAttemptId().equals(attemptId)
                            && record.entitlementId().value().equals(entitlementId)
                            && record.operationId().equals(snapshot.operationId())
                            && record.playerUuid().equals(contract.playerId())
                            && record.payloadSha256().equals(contract.payloadSha256OrNull())
                            && intent != null
                            && record.saveGeneration() == intent.expectedSaveGen()
                            && record.restoreCheckpointIdOrNull() != null
                            && intent.restoreCheckpointId() != null
                            && record.restoreCheckpointIdOrNull().equals(intent.restoreCheckpointId());
                    if (!matches) {
                        return new OperationInspectionResult(
                                snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.FULFILLED_UNPROVEN_ANOMALY,
                                snapshot.operationId(), entitlementId, attempt.claimAttemptId(),
                                "claim-proof journal original mismatch");
                    }
                    if (record.isProvenPendingCore()) {
                        return new OperationInspectionResult(
                                snapshot.axis1(),
                                OperationInspectionResult.DeliveryProofStatus.FULFILLED_AWAITING_JOURNAL_CONFIRM,
                                snapshot.operationId(), entitlementId, attempt.claimAttemptId(), null);
                    }
                    if (record.isCoreConfirmed()) {
                        return new OperationInspectionResult(
                                snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.FULFILLED_PROVEN,
                                snapshot.operationId(), entitlementId, attempt.claimAttemptId(), null);
                    }
                    return new OperationInspectionResult(
                            snapshot.axis1(), OperationInspectionResult.DeliveryProofStatus.FULFILLED_UNPROVEN_ANOMALY,
                            snapshot.operationId(), entitlementId, attempt.claimAttemptId(),
                            "unknown journal stage: " + record.stage());
                });
            }
            default -> {
                return CompletableFuture.completedFuture(OperationInspectionResult.deliveryLookupUnavailable(
                        snapshot.operationId(), entitlementId, "unknown entitlement status " + ent.status()));
            }
        }
    }

    private List<AttemptRow> loadAttemptsForEntitlement(String entitlementId) throws SQLException {
        List<AttemptRow> out = new ArrayList<>();
        try (PreparedStatement ps = engine.connection().prepareStatement(
                """
                SELECT claim_attempt_id, entitlement_id, player_id, status FROM claim_attempts
                WHERE entitlement_id = ? ORDER BY created_at_utc
                """)) {
            ps.setString(1, entitlementId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new AttemptRow(
                            rs.getString(1), rs.getString(2), rs.getString(3), ClaimStatus.parseExact(rs.getString(4))));
                }
            }
        }
        return out;
    }

    private IntentRow loadIntent(String claimAttemptId) throws SQLException {
        try (PreparedStatement ps = engine.connection().prepareStatement(
                """
                SELECT claim_attempt_id, expected_save_gen, restore_checkpoint_id, dataset_fingerprint_sha256, intent_phase
                FROM claim_attempt_intents WHERE claim_attempt_id = ?
                """)) {
            ps.setString(1, claimAttemptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new IntentRow(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5));
            }
        }
    }

    private record AttemptRow(String claimAttemptId, String entitlementId, String playerId, ClaimStatus status) {}

    private record IntentRow(
            String claimAttemptId, long expectedSaveGen, String restoreCheckpointId,
            String datasetFingerprintSha256, String intentPhase) {}

    private record InspectSnapshot(
            OperationInspectionResult.OperationLedgerStatus axis1,
            String operationId,
            String playerId,
            List<EntitlementCore.LoadedEntitlement> entitlements,
            List<AttemptRow> attempts,
            List<IntentRow> intents,
            long operationsCount,
            String lookupFailureDetail) {

        static InspectSnapshot lookupUnavailable(String detail) {
            return new InspectSnapshot(
                    OperationInspectionResult.OperationLedgerStatus.LOOKUP_UNAVAILABLE,
                    null, null, List.of(), List.of(), List.of(), 0L, detail);
        }
    }
}
