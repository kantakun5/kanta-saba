package dev.fugu.companion.client.koma;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.koma.KomaSnapshot.BattleView;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class KomaClientStateTest {

    @AfterEach
    void tearDown() {
        KomaClientState.get().reset();
    }

    private static KomaSnapshot battleSnap(String encId, String entryId, long seed, int elapsedMs) {
        UUID p1 = new UUID(1L, 1L);
        UUID p2 = new UUID(2L, 2L);
        return new KomaSnapshot(
                true,
                encId,
                "Battle",
                "HUNT",
                "ANIMATING_BATTLE",
                false,
                4,
                4,
                50,
                1,
                p1,
                entryId,
                true,
                List.of(),
                List.of(),
                new BattleView(seed, entryId, 0, 1, 4200, elapsedMs, List.of(p1, p2), List.of(p1, p2)),
                null);
    }

    @Test
    void decodesSnapshotSyncsBattleAnchorAndResistsJitterStutter() {
        KomaClientState state = KomaClientState.get();
        state.reset();

        long t0 = 10_000_000_000L;
        byte[] wire = KomaProtocolCodec.encodeSnapshotS2C(battleSnap("enc-1", "entry-1", 42L, 500));
        KomaSnapshot decoded = state.onSnapshotBytes(wire, t0);
        assertEquals("enc-1", decoded.encounterId());
        assertEquals(decoded, state.snapshot());
        assertEquals(t0, state.receivedAtNanos());
        assertEquals(0.50f, state.currentBattleElapsedSec(t0), 1e-4f);

        // Advance 100ms -> 0.60s
        long t1 = t0 + 100_000_000L;
        assertEquals(0.60f, state.currentBattleElapsedSec(t1), 1e-4f);

        // Redundant snapshot with 80ms tick-quantization jitter (says 520ms instead of 600ms) -> zero stutter
        byte[] jitterWire = KomaProtocolCodec.encodeSnapshotS2C(battleSnap("enc-1", "entry-1", 42L, 520));
        state.onSnapshotBytes(jitterWire, t1);
        assertEquals(0.60f, state.currentBattleElapsedSec(t1), 1e-4f);

        // Large drift (server says 1500ms at t1) -> gently nudges forward (<= 120ms nudge), never snaps harshly
        byte[] driftWire = KomaProtocolCodec.encodeSnapshotS2C(battleSnap("enc-1", "entry-1", 42L, 1500));
        state.onSnapshotBytes(driftWire, t1);
        float nudged = state.currentBattleElapsedSec(t1);
        assertTrue(nudged > 0.60f && nudged <= 0.73f, "expected gentle nudge, got " + nudged);

        // New battle key re-anchors immediately
        long t2 = t1 + 50_000_000L;
        state.setSnapshotForTest(battleSnap("enc-1", "entry-2", 99L, 100), t2);
        assertEquals(0.10f, state.currentBattleElapsedSec(t2), 1e-4f);
    }

    @Test
    void resetClearsSnapshotTimestampAndBattleClock() {
        KomaClientState state = KomaClientState.get();
        long t0 = 5_000_000_000L;
        state.setSnapshotForTest(battleSnap("enc-2", "e1", 7L, 800), t0);
        assertTrue(state.snapshot().open());
        assertTrue(state.currentBattleElapsedSec(t0) > 0f);

        state.reset();
        assertEquals(KomaSnapshot.EMPTY, state.snapshot());
        assertEquals(0L, state.receivedAtNanos());
        assertEquals(0.0f, state.currentBattleElapsedSec(t0 + 100_000_000L));
    }

    @Test
    void staleCloseFromDifferentEncounterDoesNotCloseActiveSession() {
        KomaClientState state = KomaClientState.get();
        long t0 = 20_000_000_000L;
        KomaSnapshot sessionB = battleSnap("enc-B", "e1", 42L, 300);
        state.setSnapshotForTest(sessionB, t0);
        assertTrue(state.snapshot().open());

        // Delayed close from enc-A must be ignored without clearing snapshot or active battle clock
        KomaSnapshot staleCloseA = new KomaSnapshot(
                false, "enc-A", "", "HUNT", "RESULT", false, 0, 0, 0, 0,
                KomaSnapshot.ZERO_UUID, "", false, List.of(), List.of(), null, null);
        state.onSnapshotBytes(KomaProtocolCodec.encodeSnapshotS2C(staleCloseA), t0 + 100_000_000L);
        assertTrue(state.snapshot().open());
        assertEquals("enc-B", state.snapshot().encounterId());
        assertEquals(0.40f, state.currentBattleElapsedSec(t0 + 100_000_000L), 1e-4f);

        // Matching encounterId closes cleanly
        KomaSnapshot closeB = new KomaSnapshot(
                false, "enc-B", "", "HUNT", "RESULT", false, 0, 0, 0, 0,
                KomaSnapshot.ZERO_UUID, "", false, List.of(), List.of(), null, null);
        state.onSnapshotBytes(KomaProtocolCodec.encodeSnapshotS2C(closeB), t0 + 200_000_000L);
        assertFalse(state.snapshot().open());
        assertEquals(0.0f, state.currentBattleElapsedSec(t0 + 250_000_000L));

        // Empty encounterId also closes cleanly
        state.setSnapshotForTest(sessionB, t0 + 300_000_000L);
        KomaSnapshot closeBlank = new KomaSnapshot(
                false, "", "", "HUNT", "RESULT", false, 0, 0, 0, 0,
                KomaSnapshot.ZERO_UUID, "", false, List.of(), List.of(), null, null);
        state.onSnapshotBytes(KomaProtocolCodec.encodeSnapshotS2C(closeBlank), t0 + 350_000_000L);
        assertFalse(state.snapshot().open());
    }
}
