package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.ItemTradeVolume;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MarketSalesTest {
    @Test
    void themesFollowTheLockedItemIds() {
        assertEquals("FUGU", MarketSales.instrumentFor("minecraft:cod"));
        assertEquals("FUGU", MarketSales.instrumentFor("minecraft:cooked_salmon"));
        assertEquals("FUGU", MarketSales.instrumentFor("MINECRAFT:Pufferfish"));
        assertEquals("FUGU", MarketSales.instrumentFor("minecraft:kelp"));
        assertEquals("FUGU", MarketSales.instrumentFor(" minecraft:bread "));
        assertEquals("FUGU", MarketSales.instrumentFor("minecraft:beef"));
        assertEquals("FUGU", MarketSales.instrumentFor("minecraft:golden_apple"));
        assertEquals("FUGU", MarketSales.instrumentFor("minecraft:honey_bottle"));
        assertEquals("FUGU", MarketSales.instrumentFor("minecraft:baked_potato"));
        assertEquals("FUGU", MarketSales.instrumentFor("minecraft:pumpkin_pie"));
        assertEquals("FUGU", MarketSales.instrumentFor("minecraft:beetroot_soup"));
        assertEquals("FUGU", MarketSales.instrumentFor("custom:bread"));

        assertEquals("MOCHI", MarketSales.instrumentFor("minecraft:wheat"));
        assertEquals("MOCHI", MarketSales.instrumentFor("minecraft:carrot"));
        assertEquals("MOCHI", MarketSales.instrumentFor("minecraft:potato"));
        assertEquals("MOCHI", MarketSales.instrumentFor("minecraft:beetroot"));
        assertEquals("MOCHI", MarketSales.instrumentFor("minecraft:melon_slice"));
        assertEquals("MOCHI", MarketSales.instrumentFor("minecraft:sugar_cane"));
        assertEquals("MOCHI", MarketSales.instrumentFor("minecraft:pumpkin"));
        assertEquals("MOCHI", MarketSales.instrumentFor("minecraft:honeycomb"));

        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:iron_ingot"));
        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:iron_nugget"));
        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:netherite_ingot"));
        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:iron_ore"));
        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:deepslate_iron_ore"));
        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:raw_iron"));
        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:coal"));
        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:diamond"));
        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:nether_quartz"));
        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:ancient_debris"));
        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:netherite_scrap"));
        assertEquals("YAMA", MarketSales.instrumentFor("minecraft:amethyst_shard"));

        assertEquals("NEON", MarketSales.instrumentFor("minecraft:copper_ingot"));
        assertEquals("NEON", MarketSales.instrumentFor("minecraft:raw_copper"));
        assertEquals("NEON", MarketSales.instrumentFor("minecraft:copper_ore"));
        assertEquals("NEON", MarketSales.instrumentFor("minecraft:redstone"));
        assertEquals("NEON", MarketSales.instrumentFor("minecraft:redstone_ore"));
        assertEquals("NEON", MarketSales.instrumentFor("minecraft:repeater"));
        assertEquals("NEON", MarketSales.instrumentFor("minecraft:lightning_rod"));

        assertEquals("TSUKI", MarketSales.instrumentFor("minecraft:potion"));
        assertEquals("TSUKI", MarketSales.instrumentFor("minecraft:gunpowder"));
        assertEquals("TSUKI", MarketSales.instrumentFor("minecraft:spider_eye"));
        assertEquals("TSUKI", MarketSales.instrumentFor("minecraft:ghast_tear"));
        assertEquals("TSUKI", MarketSales.instrumentFor("minecraft:phantom_membrane"));
        assertEquals("TSUKI", MarketSales.instrumentFor("minecraft:dragon_breath"));
        assertEquals("TSUKI", MarketSales.instrumentFor("minecraft:rabbit_foot"));
        assertEquals("TSUKI", MarketSales.instrumentFor("minecraft:golden_carrot"));
        assertEquals("TSUKI", MarketSales.instrumentFor("minecraft:sugar"));
        assertEquals("TSUKI", MarketSales.instrumentFor("minecraft:glowstone_dust"));
        assertEquals("TSUKI", MarketSales.instrumentFor("minecraft:glistering_melon_slice"));

        assertEquals("SAKURA", MarketSales.instrumentFor("minecraft:oak_log"));
        assertEquals("SAKURA", MarketSales.instrumentFor("minecraft:rail"));
        assertEquals("SAKURA", MarketSales.instrumentFor("minecraft:cherry_planks"));
        assertEquals("SAKURA", MarketSales.instrumentFor("minecraft:oak_boat"));

        assertEquals("KAZE", MarketSales.instrumentFor("minecraft:elytra"));
        assertEquals("KAZE", MarketSales.instrumentFor("minecraft:firework_rocket"));
        assertEquals("KAZE", MarketSales.instrumentFor("minecraft:blue_shulker_box"));
        assertEquals("KAZE", MarketSales.instrumentFor("minecraft:wind_charge"));

        assertEquals("HOSHI", MarketSales.instrumentFor("minecraft:spyglass"));
        assertEquals("HOSHI", MarketSales.instrumentFor("minecraft:ender_pearl"));
        assertEquals("HOSHI", MarketSales.instrumentFor("minecraft:blaze_rod"));
        assertEquals("HOSHI", MarketSales.instrumentFor("minecraft:glowstone"));
        assertEquals("HOSHI", MarketSales.instrumentFor("minecraft:nether_star"));

        assertNull(MarketSales.instrumentFor("minecraft:feather"));
        assertNull(MarketSales.instrumentFor("minecraft:stick"));
        assertNull(MarketSales.instrumentFor("minecraft:diamond_sword"));
        assertNull(MarketSales.instrumentFor("minecraft:dirt"));
        assertNull(MarketSales.instrumentFor(null));
        assertNull(MarketSales.instrumentFor(""));
        assertTrue(MarketSales.themed("SAKURA"));
        assertTrue(MarketSales.themed("KAZE"));
        assertTrue(MarketSales.themed("HOSHI"));
        assertTrue(MarketSales.themed("FUGU"));
        assertTrue(MarketSales.themed("YAMA"));
        assertTrue(MarketSales.themed("MOCHI"));
        assertTrue(MarketSales.themed("NEON"));
        assertTrue(MarketSales.themed("TSUKI"));
        assertFalse(MarketSales.themed("USDJPY"));
    }

    @Test
    void coinsDivideAfterSummingMinorAndBpsClampsWithActivity() {
        List<ItemTradeVolume> rows =
                List.of(
                        new ItemTradeVolume("minecraft:bread", 150L),
                        new ItemTradeVolume("minecraft:beef", 50L),
                        new ItemTradeVolume("minecraft:wheat", 99L),
                        new ItemTradeVolume("minecraft:oak_log", 10_000L),
                        new ItemTradeVolume("minecraft:iron_ingot", 250L));
        assertEquals(Map.of("FUGU", 2L, "SAKURA", 100L, "YAMA", 2L), MarketSales.coinsByInstrument(rows));
        assertEquals(Map.of(), MarketSales.coinsByInstrument(List.of()));
        assertEquals(Map.of(), MarketSales.coinsByInstrument(null));

        assertEquals(2, MarketSales.bps(250L, 100L));
        assertEquals(0, MarketSales.bps(99L, 100L));
        assertEquals(0, MarketSales.bps(1_000L, 0L));
        assertEquals(0, MarketSales.bps(-5L, 100L));
        assertEquals(40, MarketSales.combine(40, 20, 40));
        assertEquals(-30, MarketSales.combine(-40, 10, 40));
        assertEquals(40, MarketSales.combine(-40, 100, 40));
        assertEquals(6, MarketSales.combine(6, 0, 40));
        assertEquals(0, MarketSales.combine(6, 10, 0));
        assertTrue(MarketRules.defaults().salesSignalEnabled());
        assertEquals(100L, MarketRules.defaults().salesCoinsPerBp());
    }
}
