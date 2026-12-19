package dev.fugu.api.entitlement;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.EntitlementStatus;
import java.util.List;
import java.util.Optional;

public interface EntitlementService {
    /** Fixed entitlement type for B-302 milestone rewards (contract value, never derived). */
    String MINION_REWARD_ENTITLEMENT_TYPE = "minion_reward";

    MailboxResult listMailbox(MailboxRequest request);

    /**
     * Read-only lookup of a stored {@code minion_reward} by its permanent idempotency key
     * (B-302 R4-B/R5-B4). FOUND/ABSENT/CONTRADICTORY/LOOKUP_UNAVAILABLE are distinguished; a
     * FOUND result returns the stored payload verbatim and callers must not regenerate it. The
     * default fails closed as lookup-unavailable so existing doubles keep compiling unchanged.
     */
    default RewardKeyLookupResult lookupRewardByKey(RewardKeyLookupRequest request) {
        return RewardKeyLookupResult.lookupUnavailable(
                FuguErrorCode.INTERNAL, "lookupRewardByKey is not supported by this EntitlementService");
    }

    /**
     * Read-only two-axis delivery-proof lookup for one entitlement (B-302 R5-B3): reward axis-1
     * verification plus the shared axis-2 delivery composition. Blocking (the journal lookup is
     * awaited with a bounded timeout) — callers must not invoke it on the server main thread.
     * The default fails closed as lookup-unavailable so existing doubles keep compiling unchanged.
     */
    default EntitlementDeliveryLookupResult lookupDelivery(EntitlementDeliveryLookupRequest request) {
        return EntitlementDeliveryLookupResult.lookupUnavailable(
                "lookupDelivery is not supported by this EntitlementService");
    }

    /**
     * Read-only verified restore-ledger baseline for guarded reward issuance (B-302 patrol A):
     * returns the generation/minimum Core currently verifies against so callers can pass them
     * to {@code OperationService.executeRewardGuarded}. The default fails closed ({@code ok ==
     * false}) so existing doubles keep compiling unchanged.
     */
    default RestoreLedgerBaselineResult restoreLedgerBaseline(RestoreLedgerBaselineRequest request) {
        return RestoreLedgerBaselineResult.error(
                FuguErrorCode.INTERNAL, "restoreLedgerBaseline is not supported by this EntitlementService");
    }

    record MailboxRequest(PlayerId playerId, ControlContext controlContext) {}

    record MailboxEntry(
            EntitlementId entitlementId,
            EntitlementStatus status,
            String entitlementType,
            String payloadJson) {}

    record MailboxResult(FuguErrorCode errorCode, List<MailboxEntry> entries) {
        public static MailboxResult ok(List<MailboxEntry> entries) {
            return new MailboxResult(FuguErrorCode.OK, List.copyOf(entries));
        }

        public static MailboxResult error(FuguErrorCode code) {
            return new MailboxResult(code, List.of());
        }
    }

    record EntitlementView(
            EntitlementId entitlementId,
            EntitlementStatus status,
            Optional<String> entitlementType,
            Optional<String> payloadJson) {}
}
