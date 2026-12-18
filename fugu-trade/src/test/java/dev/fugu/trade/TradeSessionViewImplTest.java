package dev.fugu.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trade.TradeSessionView;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Phase-to-status mapping of {@link TradeSessionViewImpl}. Sessions are real {@link TradeSession}
 * instances with an explicitly set phase, so no running server (or Bukkit plugin) is needed.
 */
class TradeSessionViewImplTest {
    private static final UUID ALICE = UUID.randomUUID();
    private static final UUID BOB = UUID.randomUUID();
    private static final UUID CAROL = UUID.randomUUID();

    @Test
    void busyPhasesAreSettlingSidePhasesOnly() {
        assertFalse(TradeSessionViewImpl.isBusyPhase(TradeSession.Phase.OFFERING));
        assertTrue(TradeSessionViewImpl.isBusyPhase(TradeSession.Phase.SETTLING));
        assertTrue(TradeSessionViewImpl.isBusyPhase(TradeSession.Phase.PARTIAL_CAPTURED));
        assertTrue(TradeSessionViewImpl.isBusyPhase(TradeSession.Phase.CAPTURED));
        assertFalse(TradeSessionViewImpl.isBusyPhase(TradeSession.Phase.DONE));
    }

    @Test
    void samePairPhaseMappingNeverResumesWhileSettling() {
        assertEquals(
                TradeSessionView.Status.RESUME,
                status(session(TradeSession.Phase.OFFERING, ALICE, BOB), null));
        assertEquals(
                TradeSessionView.Status.SETTLING,
                status(session(TradeSession.Phase.SETTLING, ALICE, BOB), null));
        // Regression: PARTIAL_CAPTURED is a settling-side phase and must not resolve to RESUME.
        assertEquals(
                TradeSessionView.Status.SETTLING,
                status(session(TradeSession.Phase.PARTIAL_CAPTURED, ALICE, BOB), null));
        assertEquals(
                TradeSessionView.Status.SETTLING,
                status(session(TradeSession.Phase.CAPTURED, ALICE, BOB), null));
        // DONE sessions are unregistered from the live map, so they read as absent.
        TradeSession done = session(TradeSession.Phase.DONE, ALICE, BOB);
        assertEquals(
                TradeSessionView.Status.AVAILABLE,
                TradeSessionViewImpl.resolveStatus(ALICE, BOB, done, done));
    }

    @Test
    void freeAndBusyCombinations() {
        assertEquals(
                TradeSessionView.Status.AVAILABLE,
                TradeSessionViewImpl.resolveStatus(ALICE, BOB, null, null));
        assertEquals(
                TradeSessionView.Status.VIEWER_BUSY,
                status(session(TradeSession.Phase.OFFERING, ALICE, CAROL), null));
        assertEquals(
                TradeSessionView.Status.TARGET_BUSY,
                TradeSessionViewImpl.resolveStatus(
                        ALICE, BOB, null, session(TradeSession.Phase.OFFERING, BOB, CAROL)));
        assertEquals(
                TradeSessionView.Status.BOTH_BUSY,
                TradeSessionViewImpl.resolveStatus(
                        ALICE,
                        BOB,
                        session(TradeSession.Phase.OFFERING, ALICE, CAROL),
                        session(TradeSession.Phase.OFFERING, BOB, CAROL)));
    }

    @Test
    void settlingSidePhaseOverridesBusyOutcomes() {
        assertEquals(
                TradeSessionView.Status.SETTLING,
                status(session(TradeSession.Phase.PARTIAL_CAPTURED, ALICE, CAROL), null));
        assertEquals(
                TradeSessionView.Status.SETTLING,
                TradeSessionViewImpl.resolveStatus(
                        ALICE, BOB, null, session(TradeSession.Phase.CAPTURED, BOB, CAROL)));
    }

    @Test
    void selfPairAndNullIdsAreUnavailableInEveryPhase() {
        for (TradeSession.Phase phase : TradeSession.Phase.values()) {
            TradeSession own = session(phase, ALICE, BOB);
            assertEquals(
                    TradeSessionView.Status.UNAVAILABLE,
                    TradeSessionViewImpl.resolveStatus(ALICE, ALICE, own, own),
                    "phase=" + phase);
        }
        assertEquals(
                TradeSessionView.Status.UNAVAILABLE,
                TradeSessionViewImpl.resolveStatus(null, BOB, null, null));
        assertEquals(
                TradeSessionView.Status.UNAVAILABLE,
                TradeSessionViewImpl.resolveStatus(ALICE, null, null, null));
        assertEquals(
                TradeSessionView.Status.UNAVAILABLE,
                TradeSessionViewImpl.resolveStatus(null, null, null, null));
    }

    /** Status for ALICE looking at BOB, where {@code viewerSession} is ALICE's own session. */
    private static TradeSessionView.Status status(TradeSession viewerSession, TradeSession targetSession) {
        return TradeSessionViewImpl.resolveStatus(ALICE, BOB, viewerSession, targetSession);
    }

    private static TradeSession session(TradeSession.Phase phase, UUID left, UUID right) {
        TradeSession session = new TradeSession(UUID.randomUUID(), left, "L", right, "R");
        session.setPhase(phase);
        return session;
    }
}
