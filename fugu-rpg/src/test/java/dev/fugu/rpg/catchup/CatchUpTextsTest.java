package dev.fugu.rpg.catchup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CatchUpTextsTest {
    @Test
    void percentDropsATrailingZero() {
        assertEquals("25", CatchUpTexts.formatPercent(0.25d));
        assertEquals("12.5", CatchUpTexts.formatPercent(0.125d));
        assertEquals("0", CatchUpTexts.formatPercent(0d));
    }

    @Test
    void statusLinesMatchTheCopy() {
        assertEquals(
                "追いつき +25% (進捗 0 / 目安 4000)",
                CatchUpTexts.status(true, 0, 4000, 0.25d));
        assertEquals(
                "追いつき +12.5% (進捗 2000 / 目安 4000)",
                CatchUpTexts.status(true, 2000, 4000, 0.125d));
        assertEquals(
                "追いつき補正なし (進捗 4000 / 目安 4000)",
                CatchUpTexts.status(true, 4000, 4000, 0d));
        assertEquals(CatchUpTexts.EARLY, CatchUpTexts.status(true, 0, 0, 0d));
        assertEquals(CatchUpTexts.OFF, CatchUpTexts.status(false, 0, 4000, 0.25d));
    }

    @Test
    void joinAndAfk() {
        assertEquals(
                "後から来た分、経験値とドロップが少し増える (今 +25%)",
                CatchUpTexts.join(0.25d));
        assertTrue(CatchUpTexts.showJoin(0.25d));
        assertFalse(CatchUpTexts.showJoin(0d));
        List<String> idle = CatchUpTexts.lines(true, 0, 4000, 0.25d, false, true);
        assertEquals(3, idle.size());
        assertEquals("モブから受けるダメージ -12.5%", idle.get(1));
        assertEquals(CatchUpTexts.AFK, idle.get(2));
        List<String> playing = CatchUpTexts.lines(true, 0, 4000, 0.25d, true, true);
        assertEquals(2, playing.size());
        assertEquals("モブから受けるダメージ -12.5%", playing.get(1));
        assertEquals("モブから受けるダメージ -5%", CatchUpTexts.mobDamage(0.10d));
        assertEquals(1, CatchUpTexts.lines(true, 0, 4000, 0.25d, true, false).size());
        assertEquals(1, CatchUpTexts.lines(true, 4000, 4000, 0d, false, true).size());
    }
}
