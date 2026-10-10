package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SlotAnnounceTest {
    @Test
    void coinPlainIncludesPlayerAndPayout() {
        String line = SlotAnnounce.coinPlain("kanta", "トーテム | トーテム | トーテム", 50L, "100.00", "5000.00");
        assertTrue(line.contains("kanta"));
        assertTrue(line.contains("×50"));
        assertTrue(line.contains("トーテム"));
        assertTrue(line.startsWith("[スロット]"));
    }

    @Test
    void ticketPlainIncludesRarity() {
        String line = SlotAnnounce.ticketPlain("kanta", "アルティメット", 3);
        assertTrue(line.contains("kanta"));
        assertTrue(line.contains("アルティメット"));
        assertTrue(line.contains("×3"));
    }

    @Test
    void stripSectionRemovesLegacyColor() {
        assertEquals("アルティメット", SlotAnnounce.stripSection("§5アルティメット"));
    }

    @Test
    void ticketDisplayLineIsTriple() {
        SlotMath.SpinResult result =
                new SlotMath.SpinResult(
                        new SlotMath.Symbol[] {
                            SlotMath.Symbol.APPLE, SlotMath.Symbol.BELL, SlotMath.Symbol.TOTEM
                        },
                        0L,
                        SlotMath.OutcomeKind.LOSE,
                        java.util.List.of(GachaTicketItems.Rarity.DIRT),
                        false);
        assertEquals("ダート | ダート | ダート", result.ticketDisplayLine());
    }
}
