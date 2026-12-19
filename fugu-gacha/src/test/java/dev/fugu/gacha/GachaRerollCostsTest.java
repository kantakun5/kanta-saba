package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
    void negativeAndOverflowingBaselinesRejected() {
        // B-279 D-3 (EC398): no silent clamping; downstream (int) casts must never wrap.
        assertThrows(
                IllegalArgumentException.class, () -> new GachaRerollCosts(-1, 100_000, 100_000));
        assertThrows(
                IllegalArgumentException.class, () -> new GachaRerollCosts(150_000, -1, 100_000));
        assertThrows(
                IllegalArgumentException.class, () -> new GachaRerollCosts(150_000, 100_000, -1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new GachaRerollCosts(Integer.MAX_VALUE + 1L, 0, 0));
        // FULL at the max (Morimori 40x) multiplier would overflow int.
        assertThrows(
                IllegalArgumentException.class,
                () -> new GachaRerollCosts(100_000_000, 100_000_000, 100_000_000));
        // Zero baselines stay legal (free reroll path).
        assertEquals(
                0, new GachaRerollCosts(0, 0, 0).cost(GachaTicketItems.Rarity.MORIMORI, GachaRerollMode.FULL));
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
