package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class PullMinigameSessionTest {
    @Test
    void zoneWidthsAndCursorBounceAcross15Cells() {
        assertEquals(4, PullMinigameSession.zoneWidthFor(FishRarity.RARE));
        assertEquals(3, PullMinigameSession.zoneWidthFor(FishRarity.EPIC));
        assertEquals(3, PullMinigameSession.zoneWidthFor(FishRarity.LEGENDARY));

        PullMinigameSession session = new PullMinigameSession(FishRarity.RARE, 3, 6.0, 1000L, new Random(7L));
        assertEquals(0, session.cursor());
        for (int i = 1; i <= 14; i++) {
            session.advanceTick();
            assertEquals(i, session.cursor());
        }
        session.advanceTick();
        assertEquals(13, session.cursor());
        for (int i = 12; i >= 0; i--) {
            session.advanceTick();
            assertEquals(i, session.cursor());
        }
        session.advanceTick();
        assertEquals(1, session.cursor());
    }

    @Test
    void threeHitsInsideZoneSucceedWithBonusAndRespectDebounce() {
        PullMinigameSession session = new PullMinigameSession(FishRarity.EPIC, 3, 6.0, 10_000L, new Random(42L));
        long now = 10_200L;
        // Move cursor outside zone first -> MISS
        while (session.isCursorInZone()) {
            session.advanceTick();
        }
        assertEquals(PullMinigameSession.HitOutcome.MISS, session.attemptHit(now));
        assertEquals(0, session.hits());

        // Within 150ms -> DEBOUNCED
        assertEquals(PullMinigameSession.HitOutcome.DEBOUNCED, session.attemptHit(now + 50L));

        // Hit 1, Hit 2, Hit 3
        now += 300L;
        for (int hit = 1; hit <= 3; hit++) {
            while (!session.isCursorInZone()) {
                session.advanceTick();
            }
            int prevZone = session.zoneStart();
            PullMinigameSession.HitOutcome outcome = session.attemptHit(now);
            if (hit < 3) {
                assertEquals(PullMinigameSession.HitOutcome.HIT, outcome);
                assertEquals(hit, session.hits());
                assertFalse(session.isFinished());
                assertTrue(session.zoneStart() != prevZone || session.zoneWidth() > 0);
            } else {
                assertEquals(PullMinigameSession.HitOutcome.SUCCEEDED, outcome);
                assertTrue(session.isFinished());
                assertTrue(session.isSucceeded());
                assertTrue(session.sizeBonusFraction() >= 0.15 && session.sizeBonusFraction() <= 0.35);
            }
            now += 250L;
        }

        String gauge = session.renderActionBarGauge(now);
        assertTrue(gauge.contains("3/3"));
        for (int i = 0; i < gauge.length(); i++) {
            assertFalse(Character.isSurrogate(gauge.charAt(i)), "No surrogate-pair emoji allowed");
        }
    }

    @Test
    void timeoutCompletesGracefullyWithoutLosingFish() {
        PullMinigameSession session = new PullMinigameSession(FishRarity.LEGENDARY, 3, 6.0, 5_000L, new Random(99L));
        assertFalse(session.isTimedOut(10_999L));
        assertTrue(session.isTimedOut(11_000L));
        assertEquals(PullMinigameSession.HitOutcome.TIMED_OUT, session.attemptHit(11_000L));
        assertTrue(session.isFinished());
        assertFalse(session.isSucceeded());
        assertEquals(0.0, session.sizeBonusFraction(), 1e-9);
    }
}
