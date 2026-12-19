package dev.fugu.companion.fabric.client.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.life.core.LifeConsentClientState;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeConsentBarLogicTest {
    private static final UUID CASTER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BENEFICIARY = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID THIRD_PARTY = UUID.fromString("00000000-0000-4000-8000-000000000003");

    private static LifeConsentClientState.TrackedConsentEntry entry(int consentState) {
        return new LifeConsentClientState.TrackedConsentEntry(
                "con-1", 1L, 1L, consentState, LifeConsentClientState.stateRank(consentState), 0L, 0L);
    }

    private static Map.Entry<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry>
            choose(
                    Map<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> active,
                    UUID localUuid) {
        return LifeConsentBarLogic.chooseForDisplay(active, localUuid).orElseThrow();
    }

    @Test
    void beneficiaryOnlyMayApproveDenyPending() {
        assertTrue(LifeConsentBarLogic.canApproveOrDeny(BENEFICIARY, BENEFICIARY, 1));
        assertTrue(LifeConsentBarLogic.canAct(BENEFICIARY, BENEFICIARY, 1));
        // The caster's own pending prompt must offer no approve/deny buttons.
        assertFalse(LifeConsentBarLogic.canApproveOrDeny(CASTER, BENEFICIARY, 1));
        assertFalse(LifeConsentBarLogic.canAct(CASTER, BENEFICIARY, 1));
        assertFalse(LifeConsentBarLogic.canAct(THIRD_PARTY, BENEFICIARY, 1));
        // Unknown local player fails safe.
        assertFalse(LifeConsentBarLogic.canApproveOrDeny(null, BENEFICIARY, 1));
        assertFalse(LifeConsentBarLogic.canAct(null, BENEFICIARY, 1));
        assertFalse(LifeConsentBarLogic.isBeneficiary(null, BENEFICIARY));
        assertFalse(LifeConsentBarLogic.isBeneficiary(BENEFICIARY, null));
        assertFalse(LifeConsentBarLogic.canAct(BENEFICIARY, null, 1));
    }

    @Test
    void beneficiaryOnlyMayRevokeApprovedOrContinuing() {
        for (int state : new int[] {2, 8}) {
            assertTrue(LifeConsentBarLogic.canRevoke(BENEFICIARY, BENEFICIARY, state));
            assertTrue(LifeConsentBarLogic.canAct(BENEFICIARY, BENEFICIARY, state));
            assertFalse(LifeConsentBarLogic.canRevoke(CASTER, BENEFICIARY, state));
            assertFalse(LifeConsentBarLogic.canAct(CASTER, BENEFICIARY, state));
            assertFalse(LifeConsentBarLogic.canAct(null, BENEFICIARY, state));
            assertFalse(
                    LifeConsentBarLogic.canApproveOrDeny(BENEFICIARY, BENEFICIARY, state),
                    "approved/continuing states use revoke, not approve/deny");
        }
        // Terminal/other states are never actionable, even for the beneficiary.
        for (int state : new int[] {3, 4, 5, 6, 7, 9}) {
            assertFalse(LifeConsentBarLogic.canAct(BENEFICIARY, BENEFICIARY, state));
        }
    }

    @Test
    void choosePrefersBeneficiaryPendingOverEarlierCasterPending() {
        LifeConsentClientState.BindingKey casterKey =
                new LifeConsentClientState.BindingKey(BENEFICIARY, CASTER, 0, 1);
        LifeConsentClientState.BindingKey beneficiaryKey =
                new LifeConsentClientState.BindingKey(CASTER, BENEFICIARY, 3, 2);
        Map<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> active =
                new LinkedHashMap<>();
        // First in iteration order the local player is the caster of ...
        active.put(casterKey, entry(1));
        // ... then caster of the local player's own pending beneficiary prompt.
        active.put(beneficiaryKey, entry(1));

        var chosen = choose(active, BENEFICIARY);
        assertEquals(beneficiaryKey, chosen.getKey(), "beneficiary pending must win over caster pending");
        assertTrue(
                LifeConsentBarLogic.canAct(
                        BENEFICIARY, chosen.getKey().beneficiaryUuid(), chosen.getValue().consentState()));
    }

    @Test
    void choosePrefersBeneficiaryRevokeOverCasterPending() {
        LifeConsentClientState.BindingKey casterPending =
                new LifeConsentClientState.BindingKey(BENEFICIARY, CASTER, 0, 1);
        LifeConsentClientState.BindingKey beneficiaryApproved =
                new LifeConsentClientState.BindingKey(CASTER, BENEFICIARY, 3, 2);
        Map<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> active =
                new LinkedHashMap<>();
        active.put(casterPending, entry(1));
        active.put(beneficiaryApproved, entry(8));

        var chosen = choose(active, BENEFICIARY);
        assertEquals(beneficiaryApproved, chosen.getKey());
        assertTrue(
                LifeConsentBarLogic.canRevoke(
                        BENEFICIARY, chosen.getKey().beneficiaryUuid(), chosen.getValue().consentState()));
    }

    @Test
    void casterOnlyEntryIsDisplayableButNeverActionable() {
        LifeConsentClientState.BindingKey casterKey =
                new LifeConsentClientState.BindingKey(CASTER, BENEFICIARY, 3, 2);
        Map<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> active =
                Map.of(casterKey, entry(1));

        var chosen = choose(active, CASTER);
        assertEquals(casterKey, chosen.getKey(), "status text may still be shown");
        assertFalse(
                LifeConsentBarLogic.canAct(
                        CASTER, chosen.getKey().beneficiaryUuid(), chosen.getValue().consentState()),
                "but no button may be shown or activated for the caster");

        // Unknown local player: same informational choice, still no action.
        var unknownChosen = choose(active, null);
        assertEquals(casterKey, unknownChosen.getKey());
        assertFalse(
                LifeConsentBarLogic.canAct(
                        null, unknownChosen.getKey().beneficiaryUuid(), unknownChosen.getValue().consentState()));
    }

    @Test
    void chooseReturnsEmptyForEmptyNullOrNonDisplayableStates() {
        assertTrue(LifeConsentBarLogic.chooseForDisplay(null, BENEFICIARY).isEmpty());
        assertTrue(LifeConsentBarLogic.chooseForDisplay(Map.of(), BENEFICIARY).isEmpty());
        LifeConsentClientState.BindingKey key =
                new LifeConsentClientState.BindingKey(CASTER, BENEFICIARY, 3, 2);
        assertTrue(
                LifeConsentBarLogic.chooseForDisplay(Map.of(key, entry(3)), BENEFICIARY).isEmpty(),
                "terminal states are not displayable on the consent bar");
    }
}
