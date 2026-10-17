package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SlotOddsPanelTest {
    @Test
    void formatFitsNoticeBudgetAndNamesCurrentTable() {
        for (long stake : SlotStakeOdds.STAKE_MINOR) {
            String body = SlotOddsPanel.format(stake, 2);
            assertTrue(body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= SlotOddsPanel.MAX_BYTES);
            assertTrue(body.startsWith("スロット "));
            assertTrue(body.contains("RTP 98.00%"));
            assertTrue(body.contains("賭け金込み"));
            assertTrue(body.contains("トーテム"));
            assertTrue(body.contains("ダート"));
            assertTrue(body.contains("おまけ"));
        }
        String cheap = SlotOddsPanel.format(100L, 2);
        String rich = SlotOddsPanel.format(1_000_000L, 2);
        assertTrue(cheap.contains("22.8%"));
        assertTrue(rich.contains("トーテム"));
    }
}
