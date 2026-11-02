package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

final class GachaRerollCostsTest {
    /** Dirt: 1500 / 1000 / 1000 coin → minor ×100. */
    private final GachaRerollCosts costs = new GachaRerollCosts(150_000, 100_000, 100_000);

    @Test
    void dirtBaselines() {
        assertEquals(150_000, costs.cost(GachaTicketItems.Rarity.DIRT, GachaRerollMode.ITEM));
        assertEquals(100_000, costs.cost(GachaTicketItems.Rarity.DIRT, GachaRerollMode.ENCHANT));
        assertEquals(100_000, costs.cost(GachaTicketItems.Rarity.DIRT, GachaRerollMode.LEVEL));
        assertEquals(350_000, costs.cost(GachaTicketItems.Rarity.DIRT, GachaRerollMode.FULL));
    }

    @Test
    void legendaryScalesFromDirt() {
        // Legendary multiplier 18× → item 27_000 coin
        assertEquals(2_700_000, costs.cost(GachaTicketItems.Rarity.LEGENDARY, GachaRerollMode.ITEM));
        assertEquals(1_800_000, costs.cost(GachaTicketItems.Rarity.LEGENDARY, GachaRerollMode.ENCHANT));
        assertEquals(6_300_000, costs.cost(GachaTicketItems.Rarity.LEGENDARY, GachaRerollMode.FULL));
    }

    @Test
    void formatCoinShowsMajor() {
        assertEquals("1500.00 coin", costs.formatCoin(150_000));
        assertEquals("150000 coin", new GachaRerollCosts(150_000, 100_000, 100_000, 0).formatCoin(150_000));
        assertEquals(
                "150.000 coin",
                new GachaRerollCosts(150_000, 100_000, 100_000, 3).formatCoin(150_000));
    }
}
