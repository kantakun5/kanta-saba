package dev.fugu.core.delivery;

import dev.fugu.api.admission.AdmissionService;
import dev.fugu.api.delivery.ClaimAttemptIntent;
import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.api.delivery.ClaimProofToken;
import dev.fugu.api.delivery.ClaimReservationToken;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.control.ControlPlane;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import dev.fugu.core.migration.MigrationRunner;
import dev.fugu.core.operation.CoreOperationControlRegistry;
import dev.fugu.core.support.Ids;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Common-mail delivery core (B-238 design §3.4): the synchronous {@code startClaim} /
 * {@code completeClaim} / {@code claim} paths are closed (they throw), and delivery runs the
 * six-step async protocol — reservation, V15 intent fixation, start grant, pre-start cancel,
 * proof-token completion, proof-less quarantine — with no synchronous SQLite waits. Live
 * receipt/inventory evidence (bounded to 256 ids each) and the injected {@link
 * ClaimProofJournalReader} restore ledger guard every forward step against partial restores.
 */
public final class DeliveryCore implements DeliveryService {
    /** Per-set bound for live receipt / inventory attempt evidence presented to {@code startClaimAsync}. */
    public static final int MAX_LIVE_EVIDENCE_IDS = 256;

    private final SingleWriterSqliteEngine engine;
    private final AdmissionService admission;
    private final ControlPlane controlPlane;
    private final CoreOperationControlRegistry registry;
    private volatile ClaimProofJournalReader claimProofJournalReader;

    public DeliveryCore(SingleWriterSqliteEngine engine, AdmissionService admission) {
        this(engine, admission, null, new CoreOperationControlRegistry());
    }

    public DeliveryCore(
            SingleWriterSqliteEngine engine,
            AdmissionService admission,
            ControlPlane controlPlane,
            CoreOperationControlRegistry registry) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.admission = admission;
        this.controlPlane = controlPlane;
        this.registry = registry == null ? new CoreOperationControlRegistry() : registry;
    }

    public CoreOperationControlRegistry registry() {
        return registry;
    }

    public void setClaimProofJournalReader(ClaimProofJournalReader reader) {
        this.claimProofJournalReader = reader;
    }

    public ClaimProofJournalReader claimProofJournalReader() {
        return claimProofJournalReader;
    }

    /**
     * Startup restore-ledger verification hook (design §3.4.2): delegates to the injected journal
     * reader; unwired readers fail closed. Called by {@code FuguCore} before the writer accepts claim
     * work, after migrations and with the pre-open Core DB hash.
     */
    public ClaimProofJournalReader.RestoreLedgerVerification verifyRestoreLedgerOnStartup(
            String deploymentId, String currentCoreDbSha256, long currentCoreOperationsCount) {
        ClaimProofJournalReader reader = claimProofJournalReader;
        if (reader == null) {
            return ClaimProofJournalReader.RestoreLedgerVerification.failed(
                    "claim-proof journal reader is not wired");
        }
        return reader.verifyRestoreLedgerOnStartup(
                deploymentId, MigrationRunner.MAX_SCHEMA_VERSION, currentCoreDbSha256, currentCoreOperationsCount);
    }

    // -------------------------------------------------------------------------------------------------
    // Closed legacy sync paths
    // -------------------------------------------------------------------------------------------------

    @Deprecated
    @Override
    public ClaimResult startClaim(StartClaimRequest request) {
        throw new UnsupportedOperationException("startClaim is closed; use startClaimAsync");
    }

    @Deprecated
    @Override
    public ClaimResult completeClaim(CompleteClaimRequest request) {
        throw new UnsupportedOperationException("completeClaim is closed; use completeClaimAsync");
    }

    @Deprecated
    @Override
    public ClaimResult claim(ClaimRequest request) {
        throw new UnsupportedOperationException("claim is closed; use the async six-step protocol");
    }

    // -------------------------------------------------------------------------------------------------
    // Step 0: reservation (startClaimAsync)
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<StartClaimResult> startClaimAsync(StartClaimRequest request) {
        Objects.requireNonNull(request, "request");
        AdmissionOutcome admissionOutcome = admitOrNull("delivery.startClaim", request.controlContext());
        if (admissionOutcome.error() != null) {
            return CompletableFuture.completedFuture(StartClaimResult.rejected(
                    admissionOutcome.error() == FuguErrorCode.INVALID_ARGUMENT
                            ? DeliveryClaimOutcome.VALIDATION_FAILED
                            : DeliveryClaimOutcome.LOOKUP_UNAVAILABLE,
                    request.reservationToken()));
        }
        ControlContext assigned = admissionOutcome.context();
        return engine.submit(() -> startClaimTx(request, assigned))
                .handle((result, error) -> error == null ? result : mapStartFailure(error, request.reservationToken()));
    }

    private StartClaimResult startClaimTx(StartClaimRequest request, ControlContext assigned) throws SQLException {
        try {
            fence(assigned);
        } catch (ControlPlane.StaleEpochException ex) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, request.reservationToken());
        }
        ClaimReservationToken token = request.reservationToken();
        if (token == null || !token.binds(request.playerId(), request.entitlementId())
                || !registry.isClaimReservationUsable(token, false)) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.VALIDATION_FAILED, token);
        }
        Connection connection = engine.connection();
        EntitlementRow entitlement = loadEntitlement(connection, request.entitlementId().value());
        if (entitlement == null) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.VALIDATION_FAILED, token);
        }
        if (!entitlement.playerId().equals(request.playerId().value())) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.VALIDATION_FAILED, token);
        }
        // ECO-C10 first (contradiction priority): a quarantined entitlement can never be re-claimed.
        if (hasQuarantinedClaim(connection, request.entitlementId().value())) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.QUARANTINED_ENTITLEMENT, token);
        }
        ClaimRow active = loadActiveClaim(connection, request.entitlementId().value());
        if (active != null) {
            if (!active.playerId().equals(request.playerId().value())) {
                return StartClaimResult.rejected(DeliveryClaimOutcome.VALIDATION_FAILED, token);
            }
            ClaimAttemptIntent existingIntent = loadIntent(connection, active.claimAttemptId());
            // Resume is not a free pass: the same-TX restore/ECO-C10/live-evidence guards that
            // protect a fresh reservation also protect a resumed one (only the fresh-path
            // live-receipt-entitlement rejection is skipped — a legitimately placed resume
            // already holds its receipt). ECO-C10 quarantine was already checked above.
            RestoreCheck resumeRestore = restoreCheck(
                    connection, assigned,
                    existingIntent == null ? null : existingIntent.restoreCheckpointId());
            if (!resumeRestore.ok()) {
                return StartClaimResult.rejected(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, token);
            }
            if (existingIntent != null
                    && (existingIntent.intentPhase() == ClaimAttemptIntent.IntentPhase.CANCELLED_PRE_START
                            || !existingIntent.entitlementId().equals(request.entitlementId())
                            || !existingIntent.playerId().equals(request.playerId())
                            || !existingIntent.operationId().equals(entitlement.operationId()))) {
                return StartClaimResult.rejected(DeliveryClaimOutcome.QUARANTINED_ENTITLEMENT, token);
            }
            if (request.liveReceiptEntitlementIds().size() > MAX_LIVE_EVIDENCE_IDS
                    || request.liveReceiptAttemptIds().size() > MAX_LIVE_EVIDENCE_IDS
                    || request.liveInventoryClaimAttemptIds().size() > MAX_LIVE_EVIDENCE_IDS) {
                return StartClaimResult.rejected(DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, token);
            }
            if (!allLiveAttemptsKnown(connection, request)) {
                return StartClaimResult.rejected(DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, token);
            }
            return StartClaimResult.resumed(new ClaimAttemptId(active.claimAttemptId()), existingIntent, token);
        }
        if (entitlement.status() != EntitlementStatus.AVAILABLE) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.VALIDATION_FAILED, token);
        }
        // New reservation: same-TX restore + partial-restore + ECO-C10 intent checks BEFORE any INSERT.
        RestoreCheck restore = restoreCheck(connection, assigned, null);
        if (!restore.ok()) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, token);
        }
        if (hasUncancelledIntent(connection, request.entitlementId().value())) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.QUARANTINED_ENTITLEMENT, token);
        }
        if (request.liveReceiptEntitlementIds().size() > MAX_LIVE_EVIDENCE_IDS
                || request.liveReceiptAttemptIds().size() > MAX_LIVE_EVIDENCE_IDS
                || request.liveInventoryClaimAttemptIds().size() > MAX_LIVE_EVIDENCE_IDS) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, token);
        }
        if (request.liveReceiptEntitlementIds().contains(request.entitlementId().value())) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, token);
        }
        if (!allLiveAttemptsKnown(connection, request)) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.PARTIAL_RESTORE_SUSPECTED, token);
        }

        String claimAttemptId = Ids.newId("claim");
        String now = Instant.now().toString();
        try (PreparedStatement ps = connection.prepareStatement(
                """
                INSERT INTO claim_attempts(
                  claim_attempt_id, entitlement_id, player_id, status,
                  deployment_id, control_epoch, created_at_utc, updated_at_utc)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            ps.setString(1, claimAttemptId);
            ps.setString(2, request.entitlementId().value());
            ps.setString(3, request.playerId().value());
            ps.setString(4, ClaimStatus.CLAIMING.name());
            ps.setString(5, assigned.deploymentId().value());
            ps.setLong(6, assigned.controlEpoch());
            ps.setString(7, now);
            ps.setString(8, now);
            ps.executeUpdate();
        }
        return StartClaimResult.started(new ClaimAttemptId(claimAttemptId), token);
    }

    // -------------------------------------------------------------------------------------------------
    // Step 1a: durable intent fixation (recordClaimIntentAsync)
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<ClaimIntentResult> recordClaimIntentAsync(RecordClaimIntentRequest request) {
        Objects.requireNonNull(request, "request");
        AdmissionOutcome admissionOutcome = admitOrNull("delivery.recordClaimIntent", request.controlContext());
        if (admissionOutcome.error() != null) {
            return CompletableFuture.completedFuture(ClaimIntentResult.error(
                    DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, FuguErrorCode.ADMISSION_REJECTED));
        }
        ControlContext assigned = admissionOutcome.context();
        return engine.submit(() -> recordIntentTx(request, assigned))
                .handle((result, error) -> error == null ? result : mapIntentFailure(error));
    }

    private ClaimIntentResult recordIntentTx(RecordClaimIntentRequest request, ControlContext assigned)
            throws SQLException {
        try {
            fence(assigned);
        } catch (ControlPlane.StaleEpochException ex) {
            return ClaimIntentResult.error(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, FuguErrorCode.STALE_CONTROL_EPOCH);
        }
        ClaimAttemptIntent intent = request.intent();
        ClaimReservationToken token = request.reservationToken();
        if (!request.attemptId().equals(intent.claimAttemptId())
                || intent.intentPhase() != ClaimAttemptIntent.IntentPhase.FIXED
                || !token.binds(intent.playerId(), intent.entitlementId())
                || !registry.isClaimReservationUsable(token, false)) {
            return ClaimIntentResult.error(DeliveryClaimOutcome.VALIDATION_FAILED, FuguErrorCode.VALIDATION_FAILED);
        }
        Connection connection = engine.connection();
        EntitlementRow entitlement = loadEntitlement(connection, intent.entitlementId().value());
        if (entitlement == null
                || !entitlement.playerId().equals(intent.playerId().value())
                || entitlement.status() != EntitlementStatus.AVAILABLE
                || !entitlement.operationId().equals(intent.operationId())) {
            return ClaimIntentResult.error(DeliveryClaimOutcome.CONFLICT, FuguErrorCode.VALIDATION_FAILED);
        }
        ClaimRow claim = loadClaim(connection, request.attemptId().value());
        if (claim == null
                || !claim.entitlementId().equals(intent.entitlementId().value())
                || !claim.playerId().equals(intent.playerId().value())) {
            return ClaimIntentResult.error(DeliveryClaimOutcome.CONFLICT, FuguErrorCode.VALIDATION_FAILED);
        }
        RestoreCheck restore = restoreCheck(connection, assigned, intent.restoreCheckpointId());
        if (!restore.ok()) {
            return ClaimIntentResult.error(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, FuguErrorCode.INTERNAL);
        }
        ClaimAttemptIntent existing = loadIntent(connection, request.attemptId().value());
        if (existing != null) {
            if (existing.intentPhase() == ClaimAttemptIntent.IntentPhase.FIXED && sameIntent(existing, intent)) {
                return ClaimIntentResult.fixed();
            }
            return ClaimIntentResult.error(DeliveryClaimOutcome.CONFLICT, FuguErrorCode.IDEMPOTENCY_CONFLICT);
        }
        String now = Instant.now().toString();
        try (PreparedStatement ps = connection.prepareStatement(
                """
                INSERT INTO claim_attempt_intents(
                  claim_attempt_id, entitlement_id, player_id, operation_id, payload_sha256,
                  before_save_gen, expected_save_gen, before_count, delta_count, min_after_count,
                  expected_slot_deltas_json, expected_slot_deltas_sha256, restore_checkpoint_id,
                  dataset_fingerprint_sha256, intent_phase, created_at_utc)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            ps.setString(1, intent.claimAttemptId().value());
            ps.setString(2, intent.entitlementId().value());
            ps.setString(3, intent.playerId().value());
            ps.setString(4, intent.operationId());
            ps.setString(5, intent.payloadSha256());
            ps.setLong(6, intent.beforeSaveGen());
            ps.setLong(7, intent.expectedSaveGen());
            ps.setLong(8, intent.beforeCount());
            ps.setLong(9, intent.deltaCount());
            ps.setLong(10, intent.minAfterCount());
            ps.setString(11, intent.expectedSlotDeltasJson());
            ps.setString(12, intent.expectedSlotDeltasSha256());
            ps.setString(13, intent.restoreCheckpointId());
            ps.setString(14, intent.datasetFingerprintSha256());
            ps.setString(15, ClaimAttemptIntent.IntentPhase.FIXED.name());
            ps.setString(16, now);
            ps.executeUpdate();
        }
        return ClaimIntentResult.fixed();
    }

    // -------------------------------------------------------------------------------------------------
    // Step 1b: start grant (grantClaimStartAsync) — FIXED -> START_GRANTED one-row CAS
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<ClaimStartGrantResult> grantClaimStartAsync(GrantClaimStartRequest request) {
        Objects.requireNonNull(request, "request");
        AdmissionOutcome admissionOutcome = admitOrNull("delivery.grantClaimStart", request.controlContext());
        if (admissionOutcome.error() != null) {
            return CompletableFuture.completedFuture(ClaimStartGrantResult.error(
                    DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, FuguErrorCode.ADMISSION_REJECTED));
        }
        ControlContext assigned = admissionOutcome.context();
        return engine.submit(() -> grantStartTx(request, assigned))
                .handle((result, error) -> error == null ? result : mapGrantFailure(error));
    }

    private ClaimStartGrantResult grantStartTx(GrantClaimStartRequest request, ControlContext assigned)
            throws SQLException {
        try {
            fence(assigned);
        } catch (ControlPlane.StaleEpochException ex) {
            return ClaimStartGrantResult.error(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, FuguErrorCode.STALE_CONTROL_EPOCH);
        }
        ClaimReservationToken token = request.reservationToken();
        if (!token.binds(request.playerId(), request.entitlementId())
                || !registry.isClaimReservationUsable(token, false)) {
            return ClaimStartGrantResult.error(DeliveryClaimOutcome.VALIDATION_FAILED, FuguErrorCode.VALIDATION_FAILED);
        }
        Connection connection = engine.connection();
        ClaimAttemptIntent intent = loadIntent(connection, request.attemptId().value());
        if (intent == null || !intentMatchesRequest(intent, request)) {
            return ClaimStartGrantResult.error(DeliveryClaimOutcome.CONFLICT, FuguErrorCode.VALIDATION_FAILED);
        }
        EntitlementRow entitlement = loadEntitlement(connection, request.entitlementId().value());
        ClaimRow claim = loadClaim(connection, request.attemptId().value());
        if (entitlement == null
                || claim == null
                || !entitlement.operationId().equals(intent.operationId())
                || !claim.entitlementId().equals(request.entitlementId().value())
                || !claim.playerId().equals(request.playerId().value())
                || !isActiveClaimStatus(claim.status())) {
            return ClaimStartGrantResult.error(DeliveryClaimOutcome.CONFLICT, FuguErrorCode.VALIDATION_FAILED);
        }
        RestoreCheck restore = restoreCheck(connection, assigned, request.restoreCheckpointId());
        if (!restore.ok()) {
            return ClaimStartGrantResult.error(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, FuguErrorCode.INTERNAL);
        }
        if (intent.intentPhase() == ClaimAttemptIntent.IntentPhase.START_GRANTED) {
            return ClaimStartGrantResult.granted();
        }
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                """
                UPDATE claim_attempt_intents SET intent_phase = 'START_GRANTED'
                WHERE claim_attempt_id = ? AND intent_phase = 'FIXED'
                  AND entitlement_id = ? AND player_id = ?
                  AND expected_slot_deltas_sha256 = ? AND restore_checkpoint_id = ?
                  AND dataset_fingerprint_sha256 = ?
                """)) {
            ps.setString(1, request.attemptId().value());
            ps.setString(2, request.entitlementId().value());
            ps.setString(3, request.playerId().value());
            ps.setString(4, request.expectedSlotDeltasSha256());
            ps.setString(5, request.restoreCheckpointId());
            ps.setString(6, request.datasetFingerprintSha256());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            return ClaimStartGrantResult.error(DeliveryClaimOutcome.CONFLICT, FuguErrorCode.VALIDATION_FAILED);
        }
        return ClaimStartGrantResult.granted();
    }

    // -------------------------------------------------------------------------------------------------
    // Pre-start cancellation (cancelUnstartedAttemptAsync) — FIXED -> CANCELLED_PRE_START + row delete
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<CancelAttemptResult> cancelUnstartedAttemptAsync(CancelUnstartedAttemptRequest request) {
        Objects.requireNonNull(request, "request");
        // Terminal safety step: no AdmissionGate (usable after disconnect), token may be disconnected.
        return engine.submit(() -> cancelTx(request))
                .handle((result, error) -> error == null ? result : mapCancelFailure(error));
    }

    private CancelAttemptResult cancelTx(CancelUnstartedAttemptRequest request) throws SQLException {
        ControlContext ctx = effectiveContextOrAdopted(request.controlContext());
        if (ctx == null) {
            return CancelAttemptResult.error(DeliveryClaimOutcome.VALIDATION_FAILED, FuguErrorCode.INVALID_ARGUMENT);
        }
        try {
            fence(ctx);
        } catch (ControlPlane.StaleEpochException ex) {
            return CancelAttemptResult.error(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, FuguErrorCode.STALE_CONTROL_EPOCH);
        }
        ClaimReservationToken token = request.reservationToken();
        if (!token.binds(request.playerId(), request.entitlementId())
                || !registry.isClaimReservationUsable(token, true)) {
            return CancelAttemptResult.error(DeliveryClaimOutcome.VALIDATION_FAILED, FuguErrorCode.VALIDATION_FAILED);
        }
        Connection connection = engine.connection();
        ClaimAttemptIntent intent = loadIntent(connection, request.attemptId().value());
        if (intent == null || !intentMatchesCancel(intent, request)) {
            return CancelAttemptResult.error(DeliveryClaimOutcome.CONFLICT, FuguErrorCode.VALIDATION_FAILED);
        }
        EntitlementRow entitlement = loadEntitlement(connection, request.entitlementId().value());
        ClaimRow claim = loadClaim(connection, request.attemptId().value());
        if (entitlement == null
                || claim == null
                || !entitlement.operationId().equals(intent.operationId())
                || claim.status() != ClaimStatus.CLAIMING) {
            return CancelAttemptResult.error(DeliveryClaimOutcome.CONFLICT, FuguErrorCode.VALIDATION_FAILED);
        }
        if (intent.intentPhase() != ClaimAttemptIntent.IntentPhase.FIXED) {
            return CancelAttemptResult.error(DeliveryClaimOutcome.CONFLICT, FuguErrorCode.VALIDATION_FAILED);
        }
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                """
                UPDATE claim_attempt_intents SET intent_phase = 'CANCELLED_PRE_START'
                WHERE claim_attempt_id = ? AND intent_phase = 'FIXED'
                  AND entitlement_id = ? AND player_id = ?
                  AND expected_slot_deltas_sha256 = ? AND restore_checkpoint_id = ?
                  AND dataset_fingerprint_sha256 = ?
                """)) {
            ps.setString(1, request.attemptId().value());
            ps.setString(2, request.entitlementId().value());
            ps.setString(3, request.playerId().value());
            ps.setString(4, request.expectedSlotDeltasSha256());
            ps.setString(5, request.restoreCheckpointId());
            ps.setString(6, request.datasetFingerprintSha256());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            return CancelAttemptResult.error(DeliveryClaimOutcome.CONFLICT, FuguErrorCode.VALIDATION_FAILED);
        }
        int deleted;
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM claim_attempts WHERE claim_attempt_id = ? AND status = 'CLAIMING'")) {
            ps.setString(1, request.attemptId().value());
            deleted = ps.executeUpdate();
        }
        if (deleted != 1) {
            throw new SQLException("unstarted claim row vanished during cancel (rolling back CAS)");
        }
        engine.afterCommit(() -> registry.consumeClaimReservation(token));
        return CancelAttemptResult.cancelled();
    }

    // -------------------------------------------------------------------------------------------------
    // Step 3: completion (completeClaimAsync) — ClaimProofToken + START_GRANTED required
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<ClaimResult> completeClaimAsync(CompleteClaimRequest request) {
        Objects.requireNonNull(request, "request");
        AdmissionOutcome admissionOutcome = admitOrNull("delivery.completeClaim", request.controlContext());
        if (admissionOutcome.error() != null) {
            return CompletableFuture.completedFuture(ClaimResult.error(admissionOutcome.error()));
        }
        ControlContext assigned = admissionOutcome.context();
        return engine.submit(() -> completeTx(request, assigned))
                .handle((result, error) -> error == null ? result : mapClaimFailure(error));
    }

    private ClaimResult completeTx(CompleteClaimRequest request, ControlContext assigned) throws SQLException {
        try {
            fence(assigned);
        } catch (ControlPlane.StaleEpochException ex) {
            return ClaimResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
        }
        ClaimProofToken proof = request.claimProofToken();
        if (proof == null
                || !proof.playerUuid().equals(request.playerId().value())
                || !proof.binds(request.entitlementId(), request.claimAttemptId(), proof.operationId())
                || registry.isClaimProofConsumed(proof)
                || !registry.verifyClaimProofSeal(proof)) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        Connection connection = engine.connection();
        EntitlementRow entitlement = loadEntitlement(connection, request.entitlementId().value());
        if (entitlement == null
                || !entitlement.playerId().equals(request.playerId().value())
                || !entitlement.operationId().equals(proof.operationId())) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        ClaimRow claim = loadClaim(connection, request.claimAttemptId().value());
        if (claim == null
                || !claim.entitlementId().equals(request.entitlementId().value())
                || !claim.playerId().equals(request.playerId().value())) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        ClaimAttemptIntent intent = loadIntent(connection, request.claimAttemptId().value());
        if (intent == null
                || intent.intentPhase() != ClaimAttemptIntent.IntentPhase.START_GRANTED
                || !intent.operationId().equals(proof.operationId())
                || !intent.payloadSha256().equals(proof.payloadSha256())
                || intent.expectedSaveGen() != proof.saveGeneration()
                || !intent.restoreCheckpointId().equals(proof.restoreCheckpointId())
                || !intent.datasetFingerprintSha256().equals(proof.datasetFingerprintSha256())) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        RestoreCheck restore = restoreCheck(connection, assigned, proof.restoreCheckpointId());
        if (!restore.ok()) {
            return ClaimResult.error(FuguErrorCode.INTERNAL);
        }
        if (entitlement.status() != EntitlementStatus.AVAILABLE || !isActiveClaimStatus(claim.status())) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        int updatedEntitlements;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE entitlements SET status = ? WHERE entitlement_id = ? AND status = 'AVAILABLE'")) {
            ps.setString(1, EntitlementStatus.FULFILLED.name());
            ps.setString(2, request.entitlementId().value());
            updatedEntitlements = ps.executeUpdate();
        }
        if (updatedEntitlements != 1) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        int updatedClaims;
        try (PreparedStatement ps = connection.prepareStatement(
                """
                UPDATE claim_attempts SET status = ?, updated_at_utc = ?
                WHERE claim_attempt_id = ? AND status IN ('CLAIMING', 'PENDING_RETRY', 'DELIVERED')
                """)) {
            ps.setString(1, ClaimStatus.CLAIMED.name());
            ps.setString(2, Instant.now().toString());
            ps.setString(3, request.claimAttemptId().value());
            updatedClaims = ps.executeUpdate();
        }
        if (updatedClaims != 1) {
            throw new SQLException("claim attempt vanished during completion (rolling back entitlement)");
        }
        engine.afterCommit(() -> {
            registry.consumeClaimProofToken(proof);
            registry.consumeClaimReservationsForEntitlement(request.entitlementId());
        });
        return ClaimResult.ok(request.claimAttemptId(), ClaimStatus.CLAIMED, EntitlementStatus.FULFILLED);
    }

    // -------------------------------------------------------------------------------------------------
    // Proof-less quarantine (quarantineClaimAsync) — terminal guards, no admission gate
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<ClaimResult> quarantineClaimAsync(QuarantineClaimRequest request) {
        Objects.requireNonNull(request, "request");
        return engine.submit(() -> quarantineTx(request))
                .handle((result, error) -> error == null ? result : mapClaimFailure(error));
    }

    private ClaimResult quarantineTx(QuarantineClaimRequest request) throws SQLException {
        ControlContext ctx = effectiveContextOrAdopted(request.controlContext());
        if (ctx == null) {
            return ClaimResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }
        try {
            fence(ctx);
        } catch (ControlPlane.StaleEpochException ex) {
            return ClaimResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
        }
        ClaimReservationToken token = request.reservationToken();
        if (!token.binds(request.playerId(), request.entitlementId())
                || !registry.isClaimReservationUsable(token, true)) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        Connection connection = engine.connection();
        EntitlementRow entitlement = loadEntitlement(connection, request.entitlementId().value());
        if (entitlement == null || !entitlement.playerId().equals(request.playerId().value())) {
            return ClaimResult.error(
                    entitlement == null ? FuguErrorCode.NOT_FOUND : FuguErrorCode.PERMISSION_DENIED);
        }
        ClaimAttemptIntent intent = loadIntent(connection, request.attemptId().value());
        if (intent != null && intent.intentPhase() == ClaimAttemptIntent.IntentPhase.CANCELLED_PRE_START) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        ClaimRow claim = loadClaim(connection, request.attemptId().value());
        if (claim == null
                || !claim.entitlementId().equals(request.entitlementId().value())
                || !claim.playerId().equals(request.playerId().value())) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        if (claim.status() == ClaimStatus.CLAIMED) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        if (claim.status() == ClaimStatus.QUARANTINED) {
            engine.afterCommit(() -> registry.consumeClaimReservation(token));
            return ClaimResult.ok(request.attemptId(), ClaimStatus.QUARANTINED, entitlement.status());
        }
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(
                """
                UPDATE claim_attempts SET status = ?, updated_at_utc = ?
                WHERE claim_attempt_id = ? AND status IN ('CLAIMING', 'PENDING_RETRY', 'DELIVERED')
                """)) {
            ps.setString(1, ClaimStatus.QUARANTINED.name());
            ps.setString(2, Instant.now().toString());
            ps.setString(3, request.attemptId().value());
            updated = ps.executeUpdate();
        }
        if (updated != 1) {
            return ClaimResult.error(FuguErrorCode.VALIDATION_FAILED);
        }
        engine.afterCommit(() -> registry.consumeClaimReservation(token));
        return ClaimResult.ok(request.attemptId(), ClaimStatus.QUARANTINED, entitlement.status());
    }

    // -------------------------------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------------------------------

    private record AdmissionOutcome(ControlContext context, FuguErrorCode error) {}

    private AdmissionOutcome admitOrNull(String scope, ControlContext proposed) {
        if (admission == null) {
            return new AdmissionOutcome(proposed, proposed == null ? FuguErrorCode.INVALID_ARGUMENT : null);
        }
        AdmissionService.AdmissionResult admitted =
                admission.admit(new AdmissionService.AdmissionRequest(scope, proposed));
        if (!admitted.errorCode().isOk()) {
            return new AdmissionOutcome(null, admitted.errorCode());
        }
        ControlContext effective = admitted.assignedContext() != null ? admitted.assignedContext() : proposed;
        if (effective == null) {
            return new AdmissionOutcome(null, FuguErrorCode.INVALID_ARGUMENT);
        }
        return new AdmissionOutcome(effective, null);
    }

    private ControlContext effectiveContextOrAdopted(ControlContext proposed) {
        if (proposed != null) {
            return proposed;
        }
        if (controlPlane != null) {
            try {
                return controlPlane.requireAdopted();
            } catch (IllegalStateException ignored) {
                return null;
            }
        }
        return null;
    }

    private void fence(ControlContext ctx) throws SQLException {
        if (controlPlane != null && ctx != null) {
            controlPlane.fenceStaleOrThrow(ctx);
        }
    }

    private record RestoreCheck(boolean ok, String checkpointIdOrNull) {}

    /**
     * Restore-ledger verification inside the writer TX against the cached reader snapshot
     * (no disk wait on this path, design §3.4.2). An unwired reader fails closed for the forward
     * steps; ops count must be at least the ledger minimum and the checkpoint must match when given.
     */
    private RestoreCheck restoreCheck(Connection connection, ControlContext assigned, String expectedCheckpoint)
            throws SQLException {
        ClaimProofJournalReader reader = claimProofJournalReader;
        if (reader == null) {
            return new RestoreCheck(false, null);
        }
        long opsCount;
        try (ResultSet rs = connection.createStatement().executeQuery("SELECT COUNT(*) FROM operations")) {
            rs.next();
            opsCount = rs.getLong(1);
        }
        ClaimProofJournalReader.RestoreLedgerVerification verification;
        try {
            verification = reader.verifyRestoreLedgerForClaim(
                    assigned.deploymentId().value(), MigrationRunner.MAX_SCHEMA_VERSION, opsCount);
        } catch (RuntimeException ex) {
            return new RestoreCheck(false, null);
        }
        if (verification == null || !verification.ok() || opsCount < verification.minCoreOperationsCount()) {
            return new RestoreCheck(false, null);
        }
        // A ledger snapshot without a checkpoint id can never satisfy a restore check (fail
        // closed), and a presented expectation must match the ledger checkpoint exactly.
        String actualCheckpoint = verification.restoreCheckpointIdOrNull();
        if (actualCheckpoint == null) {
            return new RestoreCheck(false, null);
        }
        if (expectedCheckpoint != null && !actualCheckpoint.equals(expectedCheckpoint)) {
            return new RestoreCheck(false, actualCheckpoint);
        }
        return new RestoreCheck(true, actualCheckpoint);
    }

    private boolean allLiveAttemptsKnown(Connection connection, StartClaimRequest request) throws SQLException {
        Set<String> all = new java.util.LinkedHashSet<>();
        all.addAll(request.liveReceiptAttemptIds());
        all.addAll(request.liveInventoryClaimAttemptIds());
        for (String attemptId : all) {
            ClaimRow row = loadClaim(connection, attemptId);
            if (row == null || !row.playerId().equals(request.playerId().value())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isActiveClaimStatus(ClaimStatus status) {
        return status == ClaimStatus.CLAIMING
                || status == ClaimStatus.PENDING_RETRY
                || status == ClaimStatus.DELIVERED;
    }

    private static boolean intentMatchesRequest(ClaimAttemptIntent intent, GrantClaimStartRequest request) {
        return intent.playerId().equals(request.playerId())
                && intent.entitlementId().equals(request.entitlementId())
                && intent.claimAttemptId().equals(request.attemptId())
                && intent.expectedSlotDeltasSha256().equals(request.expectedSlotDeltasSha256())
                && intent.restoreCheckpointId().equals(request.restoreCheckpointId())
                && intent.datasetFingerprintSha256().equals(request.datasetFingerprintSha256());
    }

    private static boolean intentMatchesCancel(ClaimAttemptIntent intent, CancelUnstartedAttemptRequest request) {
        return intent.playerId().equals(request.playerId())
                && intent.entitlementId().equals(request.entitlementId())
                && intent.claimAttemptId().equals(request.attemptId())
                && intent.expectedSlotDeltasSha256().equals(request.expectedSlotDeltasSha256())
                && intent.restoreCheckpointId().equals(request.restoreCheckpointId())
                && intent.datasetFingerprintSha256().equals(request.datasetFingerprintSha256());
    }

    private static boolean sameIntent(ClaimAttemptIntent a, ClaimAttemptIntent b) {
        return a.claimAttemptId().equals(b.claimAttemptId())
                && a.entitlementId().equals(b.entitlementId())
                && a.playerId().equals(b.playerId())
                && a.operationId().equals(b.operationId())
                && a.payloadSha256().equals(b.payloadSha256())
                && a.beforeSaveGen() == b.beforeSaveGen()
                && a.expectedSaveGen() == b.expectedSaveGen()
                && a.beforeCount() == b.beforeCount()
                && a.deltaCount() == b.deltaCount()
                && a.minAfterCount() == b.minAfterCount()
                && a.expectedSlotDeltasJson().equals(b.expectedSlotDeltasJson())
                && a.expectedSlotDeltasSha256().equals(b.expectedSlotDeltasSha256())
                && a.restoreCheckpointId().equals(b.restoreCheckpointId())
                && a.datasetFingerprintSha256().equals(b.datasetFingerprintSha256());
    }

    private static ClaimAttemptIntent loadIntent(Connection connection, String claimAttemptId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                """
                SELECT claim_attempt_id, entitlement_id, player_id, operation_id, payload_sha256,
                       before_save_gen, expected_save_gen, before_count, delta_count, min_after_count,
                       expected_slot_deltas_json, expected_slot_deltas_sha256, restore_checkpoint_id,
                       dataset_fingerprint_sha256, intent_phase
                FROM claim_attempt_intents WHERE claim_attempt_id = ?
                """)) {
            ps.setString(1, claimAttemptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new ClaimAttemptIntent(
                        new ClaimAttemptId(rs.getString(1)),
                        new EntitlementId(rs.getString(2)),
                        new PlayerId(rs.getString(3)),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getLong(6),
                        rs.getLong(7),
                        rs.getLong(8),
                        rs.getLong(9),
                        rs.getLong(10),
                        rs.getString(11),
                        rs.getString(12),
                        rs.getString(13),
                        rs.getString(14),
                        ClaimAttemptIntent.IntentPhase.valueOf(rs.getString(15)));
            }
        }
    }

    private static boolean hasUncancelledIntent(Connection connection, String entitlementId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                """
                SELECT 1 FROM claim_attempt_intents
                WHERE entitlement_id = ? AND intent_phase != 'CANCELLED_PRE_START' LIMIT 1
                """)) {
            ps.setString(1, entitlementId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean hasQuarantinedClaim(Connection connection, String entitlementId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                """
                SELECT 1 FROM claim_attempts
                WHERE entitlement_id = ? AND status = ?
                LIMIT 1
                """)) {
            ps.setString(1, entitlementId);
            ps.setString(2, ClaimStatus.QUARANTINED.name());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static ClaimRow loadActiveClaim(Connection connection, String entitlementId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                """
                SELECT claim_attempt_id, entitlement_id, player_id, status
                FROM claim_attempts
                WHERE entitlement_id = ?
                  AND status IN ('CLAIMING', 'PENDING_RETRY', 'DELIVERED')
                ORDER BY created_at_utc DESC
                LIMIT 1
                """)) {
            ps.setString(1, entitlementId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new ClaimRow(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getString(3),
                        ClaimStatus.parseExact(rs.getString(4)));
            }
        }
    }

    private static EntitlementRow loadEntitlement(Connection connection, String entitlementId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                """
                SELECT player_id, status, operation_id FROM entitlements WHERE entitlement_id = ?
                """)) {
            ps.setString(1, entitlementId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new EntitlementRow(
                        rs.getString(1),
                        EntitlementStatus.parseExact(rs.getString(2)),
                        rs.getString(3));
            }
        }
    }

    private static ClaimRow loadClaim(Connection connection, String claimAttemptId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                """
                SELECT claim_attempt_id, entitlement_id, player_id, status
                FROM claim_attempts WHERE claim_attempt_id = ?
                """)) {
            ps.setString(1, claimAttemptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new ClaimRow(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getString(3),
                        ClaimStatus.parseExact(rs.getString(4)));
            }
        }
    }

    private static StartClaimResult mapStartFailure(Throwable error, ClaimReservationToken token) {
        Throwable cause = unwrap(error);
        if (cause instanceof SingleWriterSqliteEngine.QueueFullException) {
            return StartClaimResult.rejected(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, token);
        }
        if (cause instanceof RuntimeException re) {
            throw re;
        }
        throw new CompletionException(cause);
    }

    private static ClaimIntentResult mapIntentFailure(Throwable error) {
        Throwable cause = unwrap(error);
        if (cause instanceof SingleWriterSqliteEngine.QueueFullException) {
            return ClaimIntentResult.error(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, FuguErrorCode.QUEUE_FULL);
        }
        if (cause instanceof RuntimeException re) {
            throw re;
        }
        throw new CompletionException(cause);
    }

    private static ClaimStartGrantResult mapGrantFailure(Throwable error) {
        Throwable cause = unwrap(error);
        if (cause instanceof SingleWriterSqliteEngine.QueueFullException) {
            return ClaimStartGrantResult.error(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, FuguErrorCode.QUEUE_FULL);
        }
        if (cause instanceof RuntimeException re) {
            throw re;
        }
        throw new CompletionException(cause);
    }

    private static CancelAttemptResult mapCancelFailure(Throwable error) {
        Throwable cause = unwrap(error);
        if (cause instanceof SingleWriterSqliteEngine.QueueFullException) {
            return CancelAttemptResult.error(DeliveryClaimOutcome.LOOKUP_UNAVAILABLE, FuguErrorCode.QUEUE_FULL);
        }
        if (cause instanceof RuntimeException re) {
            throw re;
        }
        throw new CompletionException(cause);
    }

    private static ClaimResult mapClaimFailure(Throwable error) {
        Throwable cause = unwrap(error);
        if (cause instanceof SingleWriterSqliteEngine.QueueFullException) {
            return ClaimResult.error(FuguErrorCode.QUEUE_FULL);
        }
        if (cause instanceof ControlPlane.StaleEpochException) {
            return ClaimResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
        }
        if (cause instanceof RuntimeException re) {
            throw re;
        }
        throw new CompletionException(cause);
    }

    private static Throwable unwrap(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private record EntitlementRow(String playerId, EntitlementStatus status, String operationId) {}

    private record ClaimRow(
            String claimAttemptId, String entitlementId, String playerId, ClaimStatus status) {}
}
