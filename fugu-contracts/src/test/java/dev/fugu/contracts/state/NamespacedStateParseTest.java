package dev.fugu.contracts.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class NamespacedStateParseTest {
    @Test
    void parsesExactEntitlementStatus() {
        assertEquals(
                EntitlementStatus.AVAILABLE,
                EntitlementStatus.parseExact("entitlement_status", 1, "AVAILABLE"));
    }

    @Test
    void rejectsCaseMismatchFailClosed() {
        assertThrows(
                IllegalArgumentException.class,
                () -> OperationStatus.parseExact("operation_status", 1, "Pending"));
        assertThrows(
                IllegalArgumentException.class,
                () -> ClaimStatus.parseExact("claim_status", 1, "claiming"));
    }

    @Test
    void rejectsWrongNamespaceOrVersion() {
        assertThrows(
                IllegalArgumentException.class,
                () -> ClaimStatus.parseExact("operation_status", 1, "CLAIMING"));
        assertThrows(
                IllegalArgumentException.class,
                () -> CasinoWagerStatus.parseExact("casino_wager_status", 2, "QUOTED"));
    }

    @Test
    void rejectsUnknownValue() {
        assertThrows(
                IllegalArgumentException.class,
                () -> WorkerJobStatus.parseExact("worker_job_status", 1, "DONE"));
    }

    @Test
    void roundTripsNamespacedState() {
        NamespacedState wire = CoreLocalState.MAINTENANCE.toNamespaced();
        assertEquals(CoreLocalState.MAINTENANCE, CoreLocalState.parseExact(wire));
        assertEquals(
                ControllerDesiredState.ACTIVE,
                ControllerDesiredState.parseExact("controller_desired_state", 1, "ACTIVE"));
        assertEquals(
                EffectiveLifecycleState.MAINTENANCE,
                EffectiveLifecycleState.parseExact("effective_lifecycle_state", 1, "MAINTENANCE"));
        assertEquals(
                ApprovalStatus.UNUSED,
                ApprovalStatus.parseExact("approval_status", 1, "UNUSED"));
        assertEquals(
                BreakGlassActivationStatus.CONSUMED,
                BreakGlassActivationStatus.parseExact("break_glass_activation_status", 1, "CONSUMED"));
        assertEquals(
                ControlTransitionStatus.MAINTENANCE_READY,
                ControlTransitionStatus.parseExact("control_transition_status", 1, "MAINTENANCE_READY"));
    }
}
