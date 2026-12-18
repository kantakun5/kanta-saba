package dev.fugu.companion.fabric.client.life;

import dev.fugu.life.core.LifeConsentClientState;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure beneficiary gating for the consent bar (no Minecraft types). Only the
 * beneficiary of a consent may approve/deny a pending prompt or revoke an
 * approved/continuing one; the caster (and any third party, and an unknown local
 * player) sees the status text only, never an actionable button. An unresolvable
 * local UUID is always treated as "not the beneficiary" (safe side).
 */
public final class LifeConsentBarLogic {
    /** Consent states shown on the bar: PENDING(1), APPROVED(2), ACTIVE_CONTINUOUS(8). */
    public static final int STATE_PENDING = 1;
    public static final int STATE_APPROVED = 2;
    public static final int STATE_ACTIVE_CONTINUOUS = 8;

    private LifeConsentBarLogic() {}

    public static boolean isBeneficiary(UUID localUuid, UUID beneficiaryUuid) {
        return localUuid != null && beneficiaryUuid != null && localUuid.equals(beneficiaryUuid);
    }

    /** Approve/deny are only meaningful for the beneficiary's own pending prompt. */
    public static boolean canApproveOrDeny(UUID localUuid, UUID beneficiaryUuid, int consentState) {
        return consentState == STATE_PENDING && isBeneficiary(localUuid, beneficiaryUuid);
    }

    /** Revoke is only meaningful for the beneficiary's approved/continuing consent. */
    public static boolean canRevoke(UUID localUuid, UUID beneficiaryUuid, int consentState) {
        return (consentState == STATE_APPROVED || consentState == STATE_ACTIVE_CONTINUOUS)
                && isBeneficiary(localUuid, beneficiaryUuid);
    }

    /** Whether any consent-bar button may be shown/active for this local player. */
    public static boolean canAct(UUID localUuid, UUID beneficiaryUuid, int consentState) {
        return canApproveOrDeny(localUuid, beneficiaryUuid, consentState)
                || canRevoke(localUuid, beneficiaryUuid, consentState);
    }

    public static boolean isDisplayableState(int consentState) {
        return consentState == STATE_PENDING
                || consentState == STATE_APPROVED
                || consentState == STATE_ACTIVE_CONTINUOUS;
    }

    /**
     * Chooses the entry to display: the local beneficiary's actionable entry first
     * (pending, then approved/continuing, in map iteration order), otherwise the
     * first displayable entry for an informational (button-less) bar. When the
     * local player is unknown, no entry is actionable, so only the informational
     * fallback can be chosen.
     */
    public static Optional<Map.Entry<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry>>
            chooseForDisplay(
                    Map<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> active,
                    UUID localUuid) {
        if (active == null || active.isEmpty()) {
            return Optional.empty();
        }
        for (Map.Entry<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> e :
                active.entrySet()) {
            if (e.getKey() != null
                    && e.getValue() != null
                    && canApproveOrDeny(localUuid, e.getKey().beneficiaryUuid(), e.getValue().consentState())) {
                return Optional.of(e);
            }
        }
        for (Map.Entry<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> e :
                active.entrySet()) {
            if (e.getKey() != null
                    && e.getValue() != null
                    && canRevoke(localUuid, e.getKey().beneficiaryUuid(), e.getValue().consentState())) {
                return Optional.of(e);
            }
        }
        for (Map.Entry<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> e :
                active.entrySet()) {
            if (e.getKey() != null
                    && e.getValue() != null
                    && isDisplayableState(e.getValue().consentState())) {
                return Optional.of(e);
            }
        }
        return Optional.empty();
    }
}
