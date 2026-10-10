package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class GachaChestListenerTest {
    @Test
    void d030NormalChances() {
        assertEquals(15.0, GachaChestListener.chance(GachaTicketItems.Rarity.DIRT, false), 1e-9);
        assertEquals(7.0, GachaChestListener.chance(GachaTicketItems.Rarity.POTETO, false), 1e-9);
        assertEquals(3.0, GachaChestListener.chance(GachaTicketItems.Rarity.COMMON, false), 1e-9);
        assertEquals(1.2, GachaChestListener.chance(GachaTicketItems.Rarity.UNCOMMON, false), 1e-9);
        assertEquals(0.30, GachaChestListener.chance(GachaTicketItems.Rarity.RARE, false), 1e-9);
        assertEquals(0.09, GachaChestListener.chance(GachaTicketItems.Rarity.EPIC, false), 1e-9);
        assertEquals(0.03, GachaChestListener.chance(GachaTicketItems.Rarity.ULTIMATE, false), 1e-9);
        assertEquals(0.008, GachaChestListener.chance(GachaTicketItems.Rarity.LEGENDARY, false), 1e-9);
        assertEquals(0.0025, GachaChestListener.chance(GachaTicketItems.Rarity.GODLIKE, false), 1e-9);
        assertEquals(0.0009, GachaChestListener.chance(GachaTicketItems.Rarity.MORIMORI, false), 1e-9);
    }

    @Test
    void d030EndChances() {
        assertEquals(25.0, GachaChestListener.chance(GachaTicketItems.Rarity.DIRT, true), 1e-9);
        assertEquals(10.0, GachaChestListener.chance(GachaTicketItems.Rarity.POTETO, true), 1e-9);
        assertEquals(5.0, GachaChestListener.chance(GachaTicketItems.Rarity.COMMON, true), 1e-9);
        assertEquals(2.0, GachaChestListener.chance(GachaTicketItems.Rarity.UNCOMMON, true), 1e-9);
        assertEquals(0.60, GachaChestListener.chance(GachaTicketItems.Rarity.RARE, true), 1e-9);
        assertEquals(0.18, GachaChestListener.chance(GachaTicketItems.Rarity.EPIC, true), 1e-9);
        assertEquals(0.06, GachaChestListener.chance(GachaTicketItems.Rarity.ULTIMATE, true), 1e-9);
        assertEquals(0.01, GachaChestListener.chance(GachaTicketItems.Rarity.LEGENDARY, true), 1e-9);
        assertEquals(0.0030, GachaChestListener.chance(GachaTicketItems.Rarity.GODLIKE, true), 1e-9);
        assertEquals(0.0010, GachaChestListener.chance(GachaTicketItems.Rarity.MORIMORI, true), 1e-9);
    }
}
