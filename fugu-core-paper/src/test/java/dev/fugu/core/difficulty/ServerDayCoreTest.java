package dev.fugu.core.difficulty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.core.FuguCore;
import org.junit.jupiter.api.Test;

class ServerDayCoreTest {
    @Test
    void dayAndPercentHaveNoCap() {
        assertEquals(1, ServerDayCore.dayFromUptime(0));
        assertEquals(1, ServerDayCore.dayFromUptime(ServerDayCore.MS_PER_DAY - 1));
        assertEquals(2, ServerDayCore.dayFromUptime(ServerDayCore.MS_PER_DAY));
        assertEquals(0, ServerDayCore.difficultyPercent(1));
        assertEquals(8, ServerDayCore.difficultyPercent(2));
        assertEquals(240, ServerDayCore.difficultyPercent(31));
        // No percent cap — Day 100 = +792%
        assertEquals(792, ServerDayCore.difficultyPercent(100));
        assertEquals(1.0, ServerDayCore.difficultyMultiplier(1), 1e-9);
        assertEquals(8.92, ServerDayCore.difficultyMultiplier(100), 1e-9);
    }

    @Test
    void persistsAcrossReload() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ServerDayCore days = core.serverDay();
            days.addUptime(ServerDayCore.MS_PER_DAY * 5);
            ServerDayCore.State s = days.load();
            assertEquals(6, s.currentDay());
            assertEquals(40, s.difficultyPercent());

            days.setDay(40);
            s = days.load();
            assertEquals(40, s.currentDay());
            assertEquals(312, s.difficultyPercent());
            assertTrue(s.cumulativeUptimeMs() >= ServerDayCore.MS_PER_DAY * 39);
        }
    }
}
