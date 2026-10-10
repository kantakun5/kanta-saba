package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class GachaTicketUpgradeTest {
    @Test
    void ladder_dirtToMorimori() {
        GachaTicketItems.Rarity[] expected = {
            GachaTicketItems.Rarity.DIRT,
            GachaTicketItems.Rarity.POTETO,
            GachaTicketItems.Rarity.COMMON,
            GachaTicketItems.Rarity.UNCOMMON,
            GachaTicketItems.Rarity.RARE,
            GachaTicketItems.Rarity.EPIC,
            GachaTicketItems.Rarity.ULTIMATE,
            GachaTicketItems.Rarity.LEGENDARY,
            GachaTicketItems.Rarity.GODLIKE,
            GachaTicketItems.Rarity.MORIMORI,
            GachaTicketItems.Rarity.GOKUJO
        };
        for (int i = 0; i < expected.length - 1; i++) {
            Optional<GachaTicketItems.Rarity> next = GachaTicketUpgrade.next(expected[i]);
            assertEquals(expected[i + 1], next.orElseThrow());
            Optional<GachaTicketItems.Rarity> prev = GachaTicketUpgrade.previous(expected[i + 1]);
            assertEquals(expected[i], prev.orElseThrow());
        }
        assertTrue(GachaTicketUpgrade.next(GachaTicketItems.Rarity.GOKUJO).isEmpty());
        assertTrue(GachaTicketUpgrade.previous(GachaTicketItems.Rarity.DIRT).isEmpty());
    }

    @Test
    void next_nullIsEmpty() {
        assertTrue(GachaTicketUpgrade.next(null).isEmpty());
        assertTrue(GachaTicketUpgrade.previous(null).isEmpty());
    }

    @Test
    void previous_epicToRare() {
        assertEquals(
                GachaTicketItems.Rarity.RARE,
                GachaTicketUpgrade.previous(GachaTicketItems.Rarity.EPIC).orElseThrow());
    }
}
