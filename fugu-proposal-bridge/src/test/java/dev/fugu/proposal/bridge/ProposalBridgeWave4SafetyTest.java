package dev.fugu.proposal.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Regression tests for W4-C fugu-proposal-bridge fixes (BUG-061, BUG-095). */
final class ProposalBridgeWave4SafetyTest {
    @Test
    void bug061ComputeNextPriceRejectsInfinityAndOverflow() {
        // Double.MAX_VALUE / Double.MIN_VALUE overflows ratio to Infinity -> must reject, not saturate to Long.MAX_VALUE.
        assertTrue(
                OracleApplier.computeNextPrice(
                                100.0, Double.MIN_VALUE, Double.MAX_VALUE, Double.POSITIVE_INFINITY)
                        .isEmpty());
        assertTrue(
                OracleApplier.computeNextPrice(100.0, 1.0, Double.POSITIVE_INFINITY, 0.2).isEmpty());
        assertTrue(OracleApplier.computeNextPrice(100.0, 1.0, Double.NaN, 0.2).isEmpty());

        var ok = OracleApplier.computeNextPrice(100.0, 100.0, 115.0, 0.20);
        assertTrue(ok.isPresent());
        assertEquals(115.0, ok.getAsDouble(), 1e-9);
    }

    @Test
    void bug095ApplyFailedCanBeRetriedViaApprove() {
        ProposalInbox inbox = new ProposalInbox();
        inbox.putPending("p-retry", "{}");
        inbox.markApplyFailed("p-retry", "ORACLE_COLD");
        assertEquals(ProposalInbox.Status.APPLY_FAILED, inbox.get("p-retry").orElseThrow().status());

        // Single approver retry transitions APPLY_FAILED -> ACCEPTED_STUB.
        var retried = inbox.approve("p-retry", UUID.randomUUID(), 1).orElseThrow();
        assertEquals(ProposalInbox.Status.ACCEPTED_STUB, retried.status());
    }
}
