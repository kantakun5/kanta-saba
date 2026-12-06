package dev.fugu.lounge.roulette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.roulette.RouletteTableEngine.ActionResult;
import dev.fugu.lounge.roulette.RouletteTableEngine.Phase;
import dev.fugu.lounge.roulette.RouletteTableEngine.SpinOutcome;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RoulettePatrolHardeningTest {

    @Test
    void markPendingLeaveKeepsLockedRealBettorThroughSettlementThenAutoUnseats() {
        RouletteTableEngine engine = new RouletteTableEngine();
        UUID alice = UUID.randomUUID();
        assertTrue(engine.seatPlayer(alice, "Alice", false, 50_000L).ok());
        assertTrue(engine.placeBet(alice, "S_17", 500L, 10_000L, 50_000L).ok());

        // Disallow non-chip partial removal amounts while allowing full removal (0)
        ActionResult badRemove = engine.removeBet(alice, "S_17", 123L);
        assertFalse(badRemove.ok());
        assertEquals("INVALID_CHIP", badRemove.eventKind());

        engine.beginSpin(Set.of(alice), 17, 99L);
        assertEquals(Phase.SPINNING, engine.phase());
        assertTrue(engine.isPlayerLockedInSpin(alice));
        // Normal unseat refuses locked real bettors during spin
        assertFalse(engine.unseatPlayer(alice).ok());

        // Disconnected real bettor is marked pendingLeave, stays through finishSpin settlement, then auto-unseats
        assertTrue(engine.markPendingLeave(alice));
        assertTrue(engine.isSeated(alice));
        SpinOutcome outcome = engine.finishSpin();
        assertEquals(1, outcome.settlements().size());
        assertEquals(18_000L, outcome.settlements().get(0).totalPayoutCoins());
        assertFalse(engine.isSeated(alice));
        assertEquals(0, engine.seatCount());

        engine.updateLimits(100_000L, 75_000L);
        assertEquals(100_000L, engine.maxSpinCoins());
        assertEquals(75_000L, engine.defaultPracticeChips());
    }

    @Test
    void feltLocalPosForAllPocketsAlignsWithEastFeltUvQuad() {
        for (int pocket = 0; pocket <= 36; pocket++) {
            Vec3 pos = RouletteTableVisuals.feltLocalPosForNumber(pocket);
            assertEquals(0.0, pos.y(), 1e-9, "pocket " + pocket + " y must be flush 0.0");
            assertTrue(pos.x() >= 0.0 && pos.x() <= 1.2125, "pocket " + pocket + " x out of bounds: " + pos.x());
            assertTrue(pos.z() >= -0.375 && pos.z() <= 0.375, "pocket " + pocket + " z out of bounds: " + pos.z());
        }
        Vec3 pos17 = RouletteTableVisuals.feltLocalPosForNumber(17);
        assertEquals(0.554, pos17.x(), 0.002);
        assertEquals(-0.120, pos17.z(), 0.002);
    }

    @Test
    void orphanReleaseFilterProtectsPendingCapturesPartialSettlesAndActiveRoundHolds() {
        Set<String> pendingCaptureOrPartial = Set.of("hold-cap-1", "hold-partial-2");
        Set<String> activeRound = Set.of("hold-active-3");

        assertTrue(RouletteManager.shouldSkipOrphanRelease("hold-cap-1", pendingCaptureOrPartial, activeRound));
        assertTrue(RouletteManager.shouldSkipOrphanRelease("hold-partial-2", pendingCaptureOrPartial, activeRound));
        assertTrue(RouletteManager.shouldSkipOrphanRelease("hold-active-3", pendingCaptureOrPartial, activeRound));
        assertTrue(RouletteManager.shouldSkipOrphanRelease("", pendingCaptureOrPartial, activeRound));
        assertTrue(RouletteManager.shouldSkipOrphanRelease(null, pendingCaptureOrPartial, activeRound));

        assertFalse(RouletteManager.shouldSkipOrphanRelease("hold-orphan-99", pendingCaptureOrPartial, activeRound));
    }
}
