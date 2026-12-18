package dev.fugu.rewards;

import dev.fugu.api.delivery.ClaimAttemptIntent;
import dev.fugu.api.delivery.ClaimProofToken;
import dev.fugu.api.delivery.ClaimReservationToken;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Mailbox listing + claim orchestration over Core entitlement/delivery APIs.
 *
 * <p>B-238: delivery goes through the async six-step protocol on {@link DeliveryService}
 * (reservation, intent fixation, start grant, pre-start cancel, proof-token completion,
 * proof-less quarantine) bound by {@link ClaimReservationToken} / {@link ClaimProofToken}.
 * This class only forwards to Core via {@code fugu-core-api}; it never mints tokens itself
 * and never depends on {@code fugu-core-plugin}. Token issuance, when configured, is
 * delegated to {@link OperationAuthorizationService}.
 */
public final class MailboxClaimOrchestrator {
    private final EntitlementService entitlementService;
    private final DeliveryService deliveryService;
    private final OperationAuthorizationService authorizationServiceOrNull;

    public MailboxClaimOrchestrator(EntitlementService entitlementService, DeliveryService deliveryService) {
        this.entitlementService = Objects.requireNonNull(entitlementService, "entitlementService");
        this.deliveryService = Objects.requireNonNull(deliveryService, "deliveryService");
        this.authorizationServiceOrNull = null;
    }

    public MailboxClaimOrchestrator(
            EntitlementService entitlementService,
            DeliveryService deliveryService,
            OperationAuthorizationService authorizationService) {
        this.entitlementService = Objects.requireNonNull(entitlementService, "entitlementService");
        this.deliveryService = Objects.requireNonNull(deliveryService, "deliveryService");
        this.authorizationServiceOrNull = Objects.requireNonNull(authorizationService, "authorizationService");
    }

    public List<EntitlementService.MailboxEntry> listAvailable(PlayerId playerId, ControlContext controlContext) {
        EntitlementService.MailboxResult result =
                entitlementService.listMailbox(new EntitlementService.MailboxRequest(playerId, controlContext));
        if (!result.errorCode().isOk()) {
            return List.of();
        }
        List<EntitlementService.MailboxEntry> available = new ArrayList<>();
        for (EntitlementService.MailboxEntry entry : result.entries()) {
            if (entry.status() == EntitlementStatus.AVAILABLE) {
                available.add(entry);
            }
        }
        return List.copyOf(available);
    }

    /** Empty when the lookup failed — callers must show "unknown", not "zero". */
    public OptionalInt availableCount(PlayerId playerId, ControlContext controlContext) {
        EntitlementService.MailboxResult result =
                entitlementService.listMailbox(new EntitlementService.MailboxRequest(playerId, controlContext));
        if (!result.errorCode().isOk()) {
            return OptionalInt.empty();
        }
        int count = 0;
        for (EntitlementService.MailboxEntry entry : result.entries()) {
            if (entry.status() == EntitlementStatus.AVAILABLE) {
                count++;
            }
        }
        return OptionalInt.of(count);
    }

    /**
     * Closed legacy entry point kept for source compatibility. Physical delivery now requires
     * the Core-sealed async protocol (reservation token, fixed intent, start grant, saved-data
     * proof token); this pure-Java orchestrator has no inventory/save surface to run it, so it
     * fails closed instead of delegating to any legacy synchronous delivery path.
     *
     * @deprecated use {@link #startClaimAsync} through {@link #completeClaimAsync} instead
     */
    @Deprecated
    public DeliveryService.ClaimResult claimOne(
            PlayerId playerId,
            EntitlementId entitlementId,
            ControlContext controlContext,
            boolean inventoryAccepted,
            boolean playerdataSaveObserved) {
        throw new UnsupportedOperationException(
                "claimOne is closed; use the async reservation/intent/grant/proof-token protocol");
    }

    public Optional<ClaimStatus> claimStatus(DeliveryService.ClaimResult result) {
        return result.claimStatus();
    }

    // -------------------------------------------------------------------------------------------------
    // Authorization delegation (optional; never fabricates tokens)
    // -------------------------------------------------------------------------------------------------

    /** Core-owned connection epoch when an authorization service is configured; empty otherwise. */
    public OptionalLong currentConnectionEpoch(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return authorizationServiceOrNull == null
                ? OptionalLong.empty()
                : authorizationServiceOrNull.currentConnectionEpoch(playerId);
    }

    public ClaimReservationToken issueClaimReservationToken(
            PrincipalHandle principal,
            PlayerId playerId,
            EntitlementId entitlementId,
            long connectionEpoch,
            ControlContext controlContext) {
        requireAuthorization();
        return authorizationServiceOrNull.issueClaimReservationToken(
                principal, playerId, entitlementId, connectionEpoch, controlContext);
    }

    public ClaimProofToken issueClaimProofToken(PrincipalHandle principal, ClaimProofToken.ProofRequest request) {
        requireAuthorization();
        return authorizationServiceOrNull.issueClaimProofToken(principal, request);
    }

    private void requireAuthorization() {
        if (authorizationServiceOrNull == null) {
            throw new UnsupportedOperationException(
                    "OperationAuthorizationService is not configured; use the 3-arg constructor");
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Async six-step protocol: request-object forms (single validation path)
    // -------------------------------------------------------------------------------------------------

    public CompletableFuture<DeliveryService.StartClaimResult> startClaimAsync(
            DeliveryService.StartClaimRequest request) {
        Objects.requireNonNull(request, "request");
        if (!reservationBinds(request.reservationToken(), request.playerId(), request.entitlementId())) {
            return CompletableFuture.completedFuture(
                    DeliveryService.StartClaimResult.rejected(
                            DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED, request.reservationToken()));
        }
        return deliveryService.startClaimAsync(request);
    }

    public CompletableFuture<DeliveryService.StartClaimResult> startClaimAsync(
            PlayerId playerId,
            EntitlementId entitlementId,
            ControlContext controlContext,
            ClaimReservationToken reservationToken,
            Set<String> liveReceiptEntitlementIds,
            Set<String> liveReceiptAttemptIds,
            Set<String> liveInventoryClaimAttemptIds) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(entitlementId, "entitlementId");
        if (!reservationBinds(reservationToken, playerId, entitlementId)) {
            return CompletableFuture.completedFuture(
                    DeliveryService.StartClaimResult.rejected(
                            DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED, reservationToken));
        }
        return startClaimAsync(
                new DeliveryService.StartClaimRequest(
                        playerId,
                        entitlementId,
                        controlContext,
                        reservationToken,
                        liveReceiptEntitlementIds,
                        liveReceiptAttemptIds,
                        liveInventoryClaimAttemptIds));
    }

    public CompletableFuture<DeliveryService.ClaimIntentResult> recordClaimIntentAsync(
            DeliveryService.RecordClaimIntentRequest request) {
        Objects.requireNonNull(request, "request");
        ClaimAttemptIntent intent = request.intent();
        if (!reservationBinds(request.reservationToken(), intent.playerId(), intent.entitlementId())
                || !intent.claimAttemptId().equals(request.attemptId())
                || intent.intentPhase() != ClaimAttemptIntent.IntentPhase.FIXED) {
            return CompletableFuture.completedFuture(
                    DeliveryService.ClaimIntentResult.error(
                            DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED,
                            FuguErrorCode.VALIDATION_FAILED));
        }
        return deliveryService.recordClaimIntentAsync(request);
    }

    public CompletableFuture<DeliveryService.ClaimIntentResult> recordClaimIntentAsync(
            ClaimAttemptId attemptId,
            ClaimReservationToken reservationToken,
            ClaimAttemptIntent intent,
            ControlContext controlContext) {
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(reservationToken, "reservationToken");
        Objects.requireNonNull(intent, "intent");
        Objects.requireNonNull(controlContext, "controlContext");
        return recordClaimIntentAsync(
                new DeliveryService.RecordClaimIntentRequest(attemptId, reservationToken, intent, controlContext));
    }

    public CompletableFuture<DeliveryService.ClaimStartGrantResult> grantClaimStartAsync(
            DeliveryService.GrantClaimStartRequest request) {
        Objects.requireNonNull(request, "request");
        if (!reservationBinds(request.reservationToken(), request.playerId(), request.entitlementId())) {
            return CompletableFuture.completedFuture(
                    DeliveryService.ClaimStartGrantResult.error(
                            DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED,
                            FuguErrorCode.VALIDATION_FAILED));
        }
        return deliveryService.grantClaimStartAsync(request);
    }

    public CompletableFuture<DeliveryService.ClaimStartGrantResult> grantClaimStartAsync(
            PlayerId playerId,
            EntitlementId entitlementId,
            ClaimAttemptId attemptId,
            String expectedSlotDeltasSha256,
            String restoreCheckpointId,
            String datasetFingerprintSha256,
            ClaimReservationToken reservationToken,
            ControlContext controlContext) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(entitlementId, "entitlementId");
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(expectedSlotDeltasSha256, "expectedSlotDeltasSha256");
        Objects.requireNonNull(restoreCheckpointId, "restoreCheckpointId");
        Objects.requireNonNull(datasetFingerprintSha256, "datasetFingerprintSha256");
        Objects.requireNonNull(reservationToken, "reservationToken");
        Objects.requireNonNull(controlContext, "controlContext");
        return grantClaimStartAsync(
                new DeliveryService.GrantClaimStartRequest(
                        playerId,
                        entitlementId,
                        attemptId,
                        expectedSlotDeltasSha256,
                        restoreCheckpointId,
                        datasetFingerprintSha256,
                        reservationToken,
                        controlContext));
    }

    public CompletableFuture<DeliveryService.CancelAttemptResult> cancelUnstartedAttemptAsync(
            DeliveryService.CancelUnstartedAttemptRequest request) {
        Objects.requireNonNull(request, "request");
        if (!reservationBinds(request.reservationToken(), request.playerId(), request.entitlementId())) {
            return CompletableFuture.completedFuture(
                    DeliveryService.CancelAttemptResult.error(
                            DeliveryService.DeliveryClaimOutcome.VALIDATION_FAILED,
                            FuguErrorCode.VALIDATION_FAILED));
        }
        return deliveryService.cancelUnstartedAttemptAsync(request);
    }

    public CompletableFuture<DeliveryService.CancelAttemptResult> cancelUnstartedAttemptAsync(
            PlayerId playerId,
            EntitlementId entitlementId,
            ClaimAttemptId attemptId,
            String expectedSlotDeltasSha256,
            String restoreCheckpointId,
            String datasetFingerprintSha256,
            ClaimReservationToken reservationToken,
            ControlContext controlContext) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(entitlementId, "entitlementId");
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(expectedSlotDeltasSha256, "expectedSlotDeltasSha256");
        Objects.requireNonNull(restoreCheckpointId, "restoreCheckpointId");
        Objects.requireNonNull(datasetFingerprintSha256, "datasetFingerprintSha256");
        Objects.requireNonNull(reservationToken, "reservationToken");
        Objects.requireNonNull(controlContext, "controlContext");
        return cancelUnstartedAttemptAsync(
                new DeliveryService.CancelUnstartedAttemptRequest(
                        playerId,
                        entitlementId,
                        attemptId,
                        expectedSlotDeltasSha256,
                        restoreCheckpointId,
                        datasetFingerprintSha256,
                        reservationToken,
                        controlContext));
    }

    public CompletableFuture<DeliveryService.ClaimResult> completeClaimAsync(
            DeliveryService.CompleteClaimRequest request) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(request.playerId(), "playerId");
        Objects.requireNonNull(request.entitlementId(), "entitlementId");
        Objects.requireNonNull(request.claimAttemptId(), "claimAttemptId");
        ClaimProofToken proofToken = request.claimProofToken();
        if (proofToken == null
                || !proofToken.playerUuid().equals(request.playerId().value())
                || !proofToken.entitlementId().equals(request.entitlementId())
                || !proofToken.claimAttemptId().equals(request.claimAttemptId())) {
            return CompletableFuture.completedFuture(
                    DeliveryService.ClaimResult.error(FuguErrorCode.VALIDATION_FAILED));
        }
        return deliveryService.completeClaimAsync(request);
    }

    public CompletableFuture<DeliveryService.ClaimResult> completeClaimAsync(
            PlayerId playerId,
            EntitlementId entitlementId,
            ClaimAttemptId attemptId,
            ControlContext controlContext,
            ClaimProofToken claimProofToken) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(entitlementId, "entitlementId");
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(controlContext, "controlContext");
        Objects.requireNonNull(claimProofToken, "claimProofToken");
        return completeClaimAsync(
                new DeliveryService.CompleteClaimRequest(
                        playerId, entitlementId, attemptId, controlContext, claimProofToken));
    }

    public CompletableFuture<DeliveryService.ClaimResult> quarantineClaimAsync(
            DeliveryService.QuarantineClaimRequest request) {
        Objects.requireNonNull(request, "request");
        if (!reservationBinds(request.reservationToken(), request.playerId(), request.entitlementId())) {
            return CompletableFuture.completedFuture(
                    DeliveryService.ClaimResult.error(FuguErrorCode.VALIDATION_FAILED));
        }
        return deliveryService.quarantineClaimAsync(request);
    }

    public CompletableFuture<DeliveryService.ClaimResult> quarantineClaimAsync(
            PlayerId playerId,
            EntitlementId entitlementId,
            ClaimAttemptId attemptId,
            String reasonCode,
            ClaimReservationToken reservationToken,
            ControlContext controlContext) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(entitlementId, "entitlementId");
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(controlContext, "controlContext");
        if (reasonCode == null || reasonCode.isBlank() || !reservationBinds(reservationToken, playerId, entitlementId)) {
            return CompletableFuture.completedFuture(
                    DeliveryService.ClaimResult.error(FuguErrorCode.VALIDATION_FAILED));
        }
        return quarantineClaimAsync(
                new DeliveryService.QuarantineClaimRequest(
                        playerId, entitlementId, attemptId, reasonCode, reservationToken, controlContext));
    }

    private static boolean reservationBinds(
            ClaimReservationToken token, PlayerId playerId, EntitlementId entitlementId) {
        return token != null && token.binds(playerId, entitlementId);
    }
}
