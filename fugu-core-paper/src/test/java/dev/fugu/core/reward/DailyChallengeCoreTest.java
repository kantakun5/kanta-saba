package dev.fugu.core.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.core.FuguCore;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class DailyChallengeCoreTest {
    private static final String PLAYER = "11111111-1111-1111-1111-111111111111";
    private static final String PERIOD = "2026-10-25";

    @Test
    void setProgressWritesWithoutReadingBack() {
        try (FuguCore core = FuguCore.openInMemory()) {
            DailyChallengeCore daily = core.dailyChallenge();
            daily.ensureAssignments(PERIOD, PLAYER, "test-secret", Instant.parse("2026-10-25T00:00:00Z"));
            DailyChallengeCore.PlayerDay before = daily.loadDay(PERIOD, PLAYER);
            int target = before.shared().targetN();

            DailyChallengeCore.ProgressRow updated =
                    daily.setProgress(PERIOD, PLAYER, DailyChallengeCore.SLOT_SHARED, 7, target, Instant.now());
            assertEquals(7, updated.progress());

            DailyChallengeCore.PlayerDay after = daily.loadDay(PERIOD, PLAYER);
            assertEquals(7, after.progressShared().progress());
            assertEquals(target == 7, after.progressShared().completed());
        }
    }

    @Test
    void setProgressCapsAtTargetAndKeepsCompletedAt() {
        try (FuguCore core = FuguCore.openInMemory()) {
            DailyChallengeCore daily = core.dailyChallenge();
            daily.ensureAssignments(PERIOD, PLAYER, "test-secret", Instant.parse("2026-10-25T00:00:00Z"));
            DailyChallengeCore.PlayerDay before = daily.loadDay(PERIOD, PLAYER);
            int target = before.personal0().targetN();

            daily.setProgress(PERIOD, PLAYER, DailyChallengeCore.SLOT_PERSONAL0, target + 50, target, Instant.now());
            DailyChallengeCore.PlayerDay after = daily.loadDay(PERIOD, PLAYER);
            assertEquals(target, after.progress0().progress());
            assertTrue(after.progress0().completed());
        }
    }
}
