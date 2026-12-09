package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** B-134 F-3: no double hide, no negative show, and no stale pairs after quit / disable. */
class VanishHideLedgerTest {
    private static final UUID VIEWER = UUID.randomUUID();
    private static final UUID TARGET = UUID.randomUUID();
    private static final UUID OTHER_VIEWER = UUID.randomUUID();

    @Test
    void firstReconcileHidesAndSecondIsIdempotent() {
        VanishHideLedger ledger = new VanishHideLedger();
        assertEquals(
                VanishHideLedger.Action.HIDE, ledger.reconcile(VIEWER, TARGET, true));
        assertEquals(VanishHideLedger.Action.NONE, ledger.reconcile(VIEWER, TARGET, true));
        assertEquals(1, ledger.pairCount());
        assertTrue(ledger.isHidden(VIEWER, TARGET));
    }

    @Test
    void showOnlyAfterOurOwnHide() {
        VanishHideLedger ledger = new VanishHideLedger();
        assertEquals(VanishHideLedger.Action.NONE, ledger.reconcile(VIEWER, TARGET, false));
        assertEquals(VanishHideLedger.Action.HIDE, ledger.reconcile(VIEWER, TARGET, true));
        assertEquals(VanishHideLedger.Action.SHOW, ledger.reconcile(VIEWER, TARGET, false));
        assertEquals(VanishHideLedger.Action.NONE, ledger.reconcile(VIEWER, TARGET, false));
        assertEquals(0, ledger.pairCount());
        assertFalse(ledger.isHidden(VIEWER, TARGET));
    }

    @Test
    void selfIsNeverHidden() {
        VanishHideLedger ledger = new VanishHideLedger();
        assertEquals(VanishHideLedger.Action.NONE, ledger.reconcile(VIEWER, VIEWER, true));
        assertEquals(0, ledger.pairCount());
    }

    @Test
    void viewersAreIndependent() {
        VanishHideLedger ledger = new VanishHideLedger();
        ledger.reconcile(VIEWER, TARGET, true);
        ledger.reconcile(OTHER_VIEWER, TARGET, true);
        ledger.reconcile(VIEWER, TARGET, false);
        assertFalse(ledger.isHidden(VIEWER, TARGET));
        assertTrue(ledger.isHidden(OTHER_VIEWER, TARGET));
        assertEquals(1, ledger.pairCount());
    }

    @Test
    void quitViewerDropsOnlyThatViewersPairs() {
        VanishHideLedger ledger = new VanishHideLedger();
        UUID target2 = UUID.randomUUID();
        ledger.reconcile(VIEWER, TARGET, true);
        ledger.reconcile(VIEWER, target2, true);
        ledger.reconcile(OTHER_VIEWER, TARGET, true);

        List<VanishHideLedger.Edge> removed = ledger.forgetViewer(VIEWER);

        assertEquals(2, removed.size());
        assertFalse(ledger.isHidden(VIEWER, TARGET));
        assertFalse(ledger.isHidden(VIEWER, target2));
        assertTrue(ledger.isHidden(OTHER_VIEWER, TARGET));
        assertEquals(1, ledger.pairCount());
    }

    @Test
    void quitTargetDropsEveryViewerPairForThatTarget() {
        VanishHideLedger ledger = new VanishHideLedger();
        ledger.reconcile(VIEWER, TARGET, true);
        ledger.reconcile(OTHER_VIEWER, TARGET, true);
        ledger.reconcile(OTHER_VIEWER, UUID.randomUUID(), true);

        List<VanishHideLedger.Edge> removed = ledger.forgetTarget(TARGET);

        assertEquals(2, removed.size());
        assertFalse(ledger.isHidden(VIEWER, TARGET));
        assertFalse(ledger.isHidden(OTHER_VIEWER, TARGET));
        assertEquals(1, ledger.pairCount());
    }

    @Test
    void revertOfFailedHideAllowsRetry() {
        VanishHideLedger ledger = new VanishHideLedger();
        VanishHideLedger.Action action = ledger.reconcile(VIEWER, TARGET, true);
        ledger.revert(action, VIEWER, TARGET);
        assertEquals(0, ledger.pairCount());
        assertEquals(VanishHideLedger.Action.HIDE, ledger.reconcile(VIEWER, TARGET, true));
    }

    @Test
    void revertOfFailedShowKeepsThePairForRetry() {
        VanishHideLedger ledger = new VanishHideLedger();
        ledger.reconcile(VIEWER, TARGET, true);
        VanishHideLedger.Action action = ledger.reconcile(VIEWER, TARGET, false);
        ledger.revert(action, VIEWER, TARGET);
        assertTrue(ledger.isHidden(VIEWER, TARGET));
        assertEquals(1, ledger.pairCount());
    }

    @Test
    void drainReturnsEverythingOnceThenIsEmpty() {
        VanishHideLedger ledger = new VanishHideLedger();
        ledger.reconcile(VIEWER, TARGET, true);
        ledger.reconcile(OTHER_VIEWER, TARGET, true);

        assertEquals(2, ledger.drain().size());
        assertEquals(0, ledger.pairCount());
        assertEquals(0, ledger.drain().size());
    }
}
