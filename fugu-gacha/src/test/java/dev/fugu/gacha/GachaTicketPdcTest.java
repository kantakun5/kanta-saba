package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GachaTicketPdcTest {
    @Test
    void rarityKeyMatchesCoreTicketIdentity() {
        assertEquals("fugu:gacha_ticket_rarity", GachaTicketPdc.RARITY_KEY.asString());
        assertEquals("fugu:gacha_ticket_id", GachaTicketItems.IDENTITY_KEY.asString());
        assertTrue(GachaTicketPdc.readRarityName(null).isEmpty());
    }

    @Test
    void customModelDataMatchesResourcePack() {
        assertEquals(10001, GachaTicketItems.Rarity.COMMON.customModelData());
        assertEquals(10005, GachaTicketItems.Rarity.LEGENDARY.customModelData());
        assertEquals(10010, GachaTicketItems.Rarity.POTETO.customModelData());
        assertEquals(10011, GachaTicketItems.Rarity.GOKUJO.customModelData());
        assertTrue(GachaTicketItems.Rarity.DIRT.chestLoot());
        assertTrue(GachaTicketItems.Rarity.COMMON.chestLoot());
        assertFalse(GachaTicketItems.Rarity.GOKUJO.chestLoot());
    }
}
