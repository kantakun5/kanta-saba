package dev.fugu.qol.feature.concrete;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-243a Wave 2 final-fix evidence for Q-10: op-bound .dat contract (absolute counts, no
 * baseline delegation), login-session binding predicates, shutdown/startup hold-release
 * predicates, and ApplyStartedRegistry mark/clear (failure residue) through the listener.
 */
class ConcreteWave2FinalFixTest {

    @TempDir Path tempDir;

    @Test
    void opBoundDefaultsFailClosedInsteadOfDelegatingToLegacyCheck() {
        ConcreteMixerService.DatVerificationPort legacyOnly =
                new ConcreteMixerService.DatVerificationPort() {
                    @Override
                    public ConcreteMixerService.DatResult verifyDelta(UUID playerUuid, String materialId) {
                        return new ConcreteMixerService.DatResult(true, 7L, true);
                    }
                };
        UUID player = UUID.randomUUID();
        // Legacy 2-arg still answers (wiring compat), but every op-bound overload must fail
        // closed by default — opId/deltas must never be silently discarded.
        assertTrue(legacyOnly.verifyDelta(player, "WHITE_CONCRETE").ok());
        var sevenArg = legacyOnly.verifyDelta(player, "WHITE_CONCRETE", "op-1", 3L, "WHITE_CONCRETE_POWDER", -1L, 0L);
        assertFalse(sevenArg.ok());
        assertFalse(sevenArg.stampOk());
        var absolute = legacyOnly.verifyMixAbsolute(player, "WHITE_CONCRETE", "op-1", 3L,
                "WHITE_CONCRETE_POWDER", 10L, 0L, 9L, 0L);
        assertFalse(absolute.ok(), "unimplemented absolute mix verification must fail closed");
        var pickup = legacyOnly.verifyPickupAbsolute(player, "WHITE_CONCRETE", "op-1", 0L, 4L);
        assertFalse(pickup.ok(), "unimplemented absolute pickup verification must fail closed");
    }

    @Test
    void absoluteCountHelpersEncodeBeforeMinusConsumedAndBeforePlusAdded() {
        assertEquals(36L, ConcreteMixerService.expectedPowderCountAfter(100L, 64L));
        assertEquals(10L, ConcreteMixerService.expectedResultCountAfter(0L, 10L));
        assertEquals(14L, ConcreteMixerService.expectedResultCountAfter(4L, 10L));
        assertTrue(ConcreteMixerService.absoluteCountsMatch(36L, 36L, 10L, 10L));
        assertFalse(ConcreteMixerService.absoluteCountsMatch(37L, 36L, 10L, 10L));
        assertFalse(ConcreteMixerService.absoluteCountsMatch(36L, 36L, 9L, 10L));
        assertEquals(14L, ConcreteMixerService.expectedPickupCountAfter(10L, 4L));
        assertTrue(ConcreteMixerService.pickupAbsoluteMatches(14L, 10L, 4L));
        assertFalse(ConcreteMixerService.pickupAbsoluteMatches(13L, 10L, 4L));
    }

    @Test
    void sessionBindingRequiresPresentEqualSessionIds() {
        UUID sessionA = UUID.randomUUID();
        UUID sessionB = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        assertTrue(ConcreteMixerListener.sessionMatches(sessionA, sessionA));
        assertFalse(ConcreteMixerListener.sessionMatches(sessionA, sessionB), "relogin must reject");
        assertFalse(ConcreteMixerListener.sessionMatches(null, sessionA));
        assertFalse(ConcreteMixerListener.sessionMatches(sessionA, null));
        assertFalse(ConcreteMixerListener.sessionMatches(null, null));
        assertFalse(ConcreteMixerListener.sessionMatches(player, null),
                "player UUID alone is never a session");
    }

    @Test
    void startupHoldReleaseMatrixKeepsOnlyUnconfirmedHolds() {
        // Unconfirmed HOLDING_UNPERSISTED under in-flight statuses keeps the hold.
        assertFalse(ConcreteMixerListener.shouldReleaseHoldForDbState("HOLDING_UNPERSISTED", "APPLYING"));
        assertFalse(ConcreteMixerListener.shouldReleaseHoldForDbState("HOLDING_UNPERSISTED", "LIVE_APPLIED"));
        assertFalse(ConcreteMixerListener.shouldReleaseHoldForDbState(null, "APPLYING"));
        assertFalse(ConcreteMixerListener.shouldReleaseHoldForDbState(null, null));
        // Released to world / terminal statuses release the hold (pickable again).
        assertTrue(ConcreteMixerListener.shouldReleaseHoldForDbState("RELEASED_TO_WORLD", "LIVE_APPLIED"));
        assertTrue(ConcreteMixerListener.shouldReleaseHoldForDbState("RELEASED_TO_WORLD", "COMMITTED"));
        assertTrue(ConcreteMixerListener.shouldReleaseHoldForDbState("HOLDING_UNPERSISTED", "COMMITTED"));
        assertTrue(ConcreteMixerListener.shouldReleaseHoldForDbState("HOLDING_UNPERSISTED", "FAILED_ROLLED_BACK"));
        assertTrue(ConcreteMixerListener.shouldReleaseHoldForDbState("HOLDING_UNPERSISTED", "REVIEW_REQUIRED"));
        assertTrue(ConcreteMixerListener.shouldReleaseHoldForDbState("PICKED_UP_OBSERVED", "LIVE_APPLIED"));
        assertTrue(ConcreteMixerListener.shouldReleaseHoldForDbState("REMOVED_EXTERNAL", "LIVE_APPLIED"));
    }

    @Test
    void shutdownHoldReleaseRequiresTrackedDurableOrTerminalOp() {
        Set<String> tracked = Set.of("op-live", "op-rolled-back");
        assertTrue(ConcreteMixerListener.shouldReleaseHoldOnShutdown("op-live", tracked));
        assertTrue(ConcreteMixerListener.shouldReleaseHoldOnShutdown("op-rolled-back", tracked));
        assertFalse(ConcreteMixerListener.shouldReleaseHoldOnShutdown("op-unconfirmed", tracked));
        assertFalse(ConcreteMixerListener.shouldReleaseHoldOnShutdown(null, tracked));
        assertFalse(ConcreteMixerListener.shouldReleaseHoldOnShutdown("op-live", null));
        assertFalse(ConcreteMixerListener.shouldReleaseHoldOnShutdown("op-live", Set.of()));
    }

    @Test
    void dropTrackingGateAcceptsOnlineConcretePowderOnly() {
        // B-243a Gate 3 regression: isValid() must not be an event-time gate (Paper fires
        // PlayerDropItemEvent before addFreshEntity, so Entity.valid=false at MONITOR time);
        // the pure gate decides on online + concrete-powder material only, and validity is
        // re-checked by tickTrackedLanding from the next tick.
        assertTrue(ConcreteMixerListener.shouldTrackDropOnEvent("WHITE_CONCRETE_POWDER", true));
        assertTrue(ConcreteMixerListener.shouldTrackDropOnEvent("minecraft:white_concrete_powder", true));
        assertFalse(ConcreteMixerListener.shouldTrackDropOnEvent("WHITE_CONCRETE_POWDER", false),
                "offline thrower must not be tracked");
        assertFalse(ConcreteMixerListener.shouldTrackDropOnEvent("STONE", true),
                "non-powder material must not be tracked");
        assertFalse(ConcreteMixerListener.shouldTrackDropOnEvent(null, true));
        assertFalse(ConcreteMixerListener.shouldTrackDropOnEvent("", true));
        assertFalse(ConcreteMixerListener.shouldTrackDropOnEvent("   ", true));
    }

    @Test
    void listenerMarksApplyStartedAndClearsOnlyAfterDurableSuccess() throws Exception {
        QolDatabase db = new QolDatabase(tempDir.resolve("wave2.db"));
        db.open();
        try {
            var registry = new ApplyStartedRegistry();
            UUID player = UUID.randomUUID();
            UUID session = UUID.randomUUID();
            var service = new ConcreteMixerService(
                    new ConcreteMixerStore(db), ConcreteMixerPorts.Ports.failClosed(), QolConfig.defaults(),
                    () -> true, () -> 1L);
            var listener = new ConcreteMixerListener(
                    null, service, ConcreteMixerPorts.Ports.failClosed(), null, id -> session, registry);
            // Session supplier plumbing (real login session, not the player UUID).
            assertEquals(session, listener.currentSessionId(player));
            assertNull(listener.currentSessionId(null));
            // Physical apply started -> marked; durable success -> cleared.
            listener.beginApply("op-durable");
            assertTrue(registry.hasApplyStarted("op-durable"));
            listener.completeApplyDurable("op-durable");
            assertFalse(registry.hasApplyStarted("op-durable"), "durable success clears the mark");
            // Failure path: begin without durable completion leaves the mark (blind rollback blocked).
            listener.beginApply("op-failed");
            assertTrue(registry.hasApplyStarted("op-failed"), "failed apply must keep its mark");
            assertEquals(Set.of("op-failed"), registry.snapshot());
        } finally {
            db.onDisable(false);
        }
    }

    @Test
    void listenerWithoutRegistryKeepsMarkingInertAndNullSafe() throws Exception {
        QolDatabase db = new QolDatabase(tempDir.resolve("wave2-null.db"));
        db.open();
        try {
            var service = new ConcreteMixerService(
                    new ConcreteMixerStore(db), ConcreteMixerPorts.Ports.failClosed(), QolConfig.defaults(),
                    () -> true, () -> 1L);
            // Legacy constructor: no session supplier, no registry -> inert, never throws.
            var listener = new ConcreteMixerListener(null, service, ConcreteMixerPorts.Ports.failClosed());
            assertNull(listener.currentSessionId(UUID.randomUUID()));
            listener.beginApply("op-x");
            listener.completeApplyDurable("op-x");
        } finally {
            db.onDisable(false);
        }
    }
}
