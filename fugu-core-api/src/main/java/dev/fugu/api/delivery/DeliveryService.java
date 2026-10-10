package dev.fugu.api.delivery;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import java.util.Optional;

public interface DeliveryService {
    ClaimResult startClaim(StartClaimRequest request);

    ClaimResult completeClaim(CompleteClaimRequest request);

    /**
     * Convenience path: start then complete when inventory and playerdata barriers are satisfied.
     */
    default ClaimResult claim(ClaimRequest request) {
        ClaimResult started =
                startClaim(new StartClaimRequest(request.playerId(), request.entitlementId(), request.controlContext()));
        if (!started.errorCode().isOk()) {
            return started;
        }
        ClaimAttemptId attemptId =
                started.claimAttemptId().orElseThrow(() -> new IllegalStateException("missing claimAttemptId"));
        return completeClaim(
                new CompleteClaimRequest(
                        request.playerId(),
                        request.entitlementId(),
                        attemptId,
                        request.controlContext(),
                        request.inventoryAccepted(),
                        request.playerdataSaveObserved()));
    }

    record StartClaimRequest(PlayerId playerId, EntitlementId entitlementId, ControlContext controlContext) {}

    record CompleteClaimRequest(
            PlayerId playerId,
            EntitlementId entitlementId,
            ClaimAttemptId claimAttemptId,
            ControlContext controlContext,
            boolean inventoryAccepted,
            boolean playerdataSaveObserved) {}

    record ClaimRequest(
            PlayerId playerId,
            EntitlementId entitlementId,
            ControlContext controlContext,
            boolean inventoryAccepted,
            boolean playerdataSaveObserved) {}

    record ClaimResult(
            FuguErrorCode errorCode,
            Optional<ClaimAttemptId> claimAttemptId,
            Optional<ClaimStatus> claimStatus,
            Optional<EntitlementStatus> entitlementStatus) {
        public static ClaimResult ok(
                ClaimAttemptId claimAttemptId, ClaimStatus claimStatus, EntitlementStatus entitlementStatus) {
            return new ClaimResult(
                    FuguErrorCode.OK,
                    Optional.of(claimAttemptId),
                    Optional.of(claimStatus),
                    Optional.of(entitlementStatus));
        }

        public static ClaimResult error(FuguErrorCode code) {
            return new ClaimResult(code, Optional.empty(), Optional.empty(), Optional.empty());
        }
    }
}
