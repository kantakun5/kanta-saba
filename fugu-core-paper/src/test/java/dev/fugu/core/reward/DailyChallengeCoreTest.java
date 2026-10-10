package dev.fugu.core.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.core.FuguCore;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class DailyChallengeCoreTest {
    private FuguCore core;

    @BeforeEach
    void setUp() {
        core = FuguCore.openInMemory();
    }

    @AfterEach
    void tearDown() {
        core.close();
    }

    @Test
    void assignProgressClaim() {
        Instant now = Instant.parse("2026-08-09T10:00:00Z");
        String period = "2026-08-09";
        String player = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        core.dailyChallenge().ensureAssignments(period, player, "secret", now);
        var day = core.dailyChallenge().loadDay(period, player);
        assertEquals("break_blocks", day.shared().objectiveKey());
        assertEquals(64, day.shared().targetN());

        var progress =
                core.dailyChallenge()
                        .addProgress(period, player, DailyChallengeCore.SLOT_SHARED, 64, 64, now);
        assertTrue(progress.completed());

        assertTrue(
                core.dailyChallenge()
                        .tryRecordClaim(
                                period, player, DailyChallengeCore.SLOT_SHARED, "idem-1", now));
        assertFalse(
                core.dailyChallenge()
                        .tryRecordClaim(
                                period, player, DailyChallengeCore.SLOT_SHARED, "idem-2", now));
        assertTrue(
                core.dailyChallenge()
                        .isClaimed(period, player, DailyChallengeCore.SLOT_SHARED));
    }
}
