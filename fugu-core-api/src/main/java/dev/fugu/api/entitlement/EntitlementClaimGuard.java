package dev.fugu.api.entitlement;

import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import java.util.Objects;

/**
 * Pre-delivery guard SPI for {@code minion_reward} entitlements only (B-302 R4-B/R5-B1).
 *
 * <p>The Core mailbox claim runner invokes the single registered guard at exactly two points for
 * entitlements whose stored type is {@link #MINION_REWARD_ENTITLEMENT_TYPE}: (a) {@link
 * GuardStage#PRE_RESERVE} before any claim attempt is created, and (b) {@link
 * GuardStage#PRE_GRANT} on the main thread after the claim intent is durably {@code FIXED} and
 * immediately before the start grant. A denial at (a) leaves the entitlement {@code AVAILABLE}
 * with no attempt row; a denial at (b) cancels the attempt pre-start ({@code
 * CANCELLED_PRE_START} plus attempt-row deletion) leaving the entitlement {@code AVAILABLE} and
 * the inventory untouched. No guard check runs after the start grant: denying there would need a
 * new Core transition proving non-placement, which is intentionally not implemented (B stays
 * disabled until/unless that transition is approved).
 *
 * <p>Fail-closed contract: when no guard is registered, when the guard returns {@code null}, or
 * when it throws, {@code minion_reward} claims are denied. Other entitlement types are never
 * routed to the guard and their general mailbox behaviour is unchanged.
 */
public interface EntitlementClaimGuard {

    /** Fixed entitlement type guarded by this SPI (B-302 contract value). */
    String MINION_REWARD_ENTITLEMENT_TYPE = "minion_reward";

    /** The two pre-grant invocation points in the claim runner. */
    enum GuardStage {
        /** Before reservation: no claim attempt exists yet ({@code claimAttemptIdOrNull == null}). */
        PRE_RESERVE,
        /** After FIXED fixation, main thread, immediately before the start grant. */
        PRE_GRANT
    }

    /**
     * One guard check. {@code claimAttemptIdOrNull} is {@code null} at {@link
     * GuardStage#PRE_RESERVE} and the reserved attempt id at {@link GuardStage#PRE_GRANT}.
     */
    record GuardRequest(
            EntitlementId entitlementId,
            String entitlementType,
            String payloadJson,
            PlayerId ownerPlayerId,
            ClaimAttemptId claimAttemptIdOrNull,
            String operationIdOrNull,
            GuardStage stage) {

        public GuardRequest {
            Objects.requireNonNull(entitlementId, "entitlementId");
            Objects.requireNonNull(entitlementType, "entitlementType");
            Objects.requireNonNull(payloadJson, "payloadJson");
            Objects.requireNonNull(ownerPlayerId, "ownerPlayerId");
            Objects.requireNonNull(stage, "stage");
        }
    }

    /** Guard verdict. Denial reasons are surfaced to the claiming player/log by the runner. */
    record GuardDecision(boolean allowed, String reasonOrNull) {

        public static GuardDecision allow() {
            return new GuardDecision(true, null);
        }

        public static GuardDecision deny(String reasonOrNull) {
            return new GuardDecision(
                    false, reasonOrNull == null || reasonOrNull.isBlank() ? "denied by claim guard" : reasonOrNull);
        }
    }

    GuardDecision check(GuardRequest request);

    static boolean isMinionRewardType(String entitlementType) {
        return MINION_REWARD_ENTITLEMENT_TYPE.equals(entitlementType);
    }
}
