package dev.fugu.rewards;

import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Mailbox listing + claim orchestration helpers over Core entitlement/delivery APIs.
 */
public final class MailboxClaimOrchestrator {
    private final EntitlementService entitlementService;
    private final DeliveryService deliveryService;

    public MailboxClaimOrchestrator(EntitlementService entitlementService, DeliveryService deliveryService) {
        this.entitlementService = Objects.requireNonNull(entitlementService, "entitlementService");
        this.deliveryService = Objects.requireNonNull(deliveryService, "deliveryService");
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

    public DeliveryService.ClaimResult claimOne(
            PlayerId playerId,
            EntitlementId entitlementId,
            ControlContext controlContext,
            boolean inventoryAccepted,
            boolean playerdataSaveObserved) {
        // Barrier failures are Core-owned: Delivery quarantines the attempt and keeps
        // entitlement AVAILABLE (Spike B / D-009). Do not short-circuit here.
        return deliveryService.claim(new DeliveryService.ClaimRequest(
                playerId, entitlementId, controlContext, inventoryAccepted, playerdataSaveObserved));
    }

    public Optional<ClaimStatus> claimStatus(DeliveryService.ClaimResult result) {
        return result.claimStatus();
    }
}
