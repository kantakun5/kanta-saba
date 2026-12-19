package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/**
 * B-238 aggregation (design §2.1/§5): all 24 registry equipment SKUs surface on the /shop
 * shelf, search results, and quote pre-issuance targets exactly once per trader.
 */
class ShopEquipmentAggregationTest {

    private static TraderEquipmentProvider.EquipmentOffer offer(
            String stableKey, String traderId, String providerId, long priceMinor) {
        return offer(stableKey, traderId, providerId, priceMinor, "minecraft:paper", false);
    }

    private static TraderEquipmentProvider.EquipmentOffer offer(
            String stableKey,
            String traderId,
            String providerId,
            long priceMinor,
            String materialKey,
            boolean instrumentRequired) {
        return new TraderEquipmentProvider.EquipmentOffer(
                stableKey, traderId, providerId, priceMinor, 1, 1, materialKey, null,
                instrumentRequired);
    }

    private static TraderEquipmentProvider fakeProvider(
            String providerId, String traderId, List<TraderEquipmentProvider.EquipmentOffer> offers) {
        return new TraderEquipmentProvider() {
            @Override
            public String providerId() {
                return providerId;
            }

            @Override
            public String traderId() {
                return traderId;
            }

            @Override
            public List<TraderEquipmentProvider.EquipmentOffer> catalogOffers() {
                return offers;
            }

            @Override
            public byte[] buildUnitItemBytes(TraderEquipmentProvider.BuildUnitItemRequest request) {
                return new byte[] {1};
            }
        };
    }

    /** Registry populated with all 24 SKUs across the 7 providers. */
    private static TraderEquipmentRegistry fullRegistry() {
        TraderEquipmentRegistry registry = new TraderEquipmentRegistry();
        registry.refreshSnapshot(
                List.of(
                        fakeProvider(
                                "fugu-lounge",
                                "blocks",
                                List.of(
                                        offer("EQ:fugu-lounge:billiards", "blocks", "fugu-lounge", 1_500_000L),
                                        offer("EQ:fugu-lounge:darts", "blocks", "fugu-lounge", 500_000L),
                                        offer("EQ:fugu-lounge:card_table", "blocks", "fugu-lounge", 800_000L),
                                        offer("EQ:fugu-lounge:poker_table", "blocks", "fugu-lounge", 2_000_000L),
                                        offer("EQ:fugu-lounge:roulette_table", "blocks", "fugu-lounge", 2_000_000L),
                                        offer("EQ:fugu-lounge:blackjack_table", "blocks", "fugu-lounge", 2_000_000L),
                                        offer("EQ:fugu-lounge:life_game_table", "blocks", "fugu-lounge", 2_000_000L))),
                        fakeProvider(
                                "fugu-fishing",
                                "blocks",
                                List.of(
                                        offer("EQ:fugu-fishing:aquarium", "blocks", "fugu-fishing", 500_000L),
                                        offer("EQ:fugu-fishing:gyotaku", "blocks", "fugu-fishing", 150_000L))),
                        fakeProvider(
                                "fugu-market",
                                "blocks",
                                List.of(
                                        offer("EQ:fugu-market:board_1x1", "blocks", "fugu-market", 100_000L, "minecraft:glow_item_frame", true),
                                        offer("EQ:fugu-market:board_2x2", "blocks", "fugu-market", 300_000L, "minecraft:glow_item_frame", true),
                                        offer("EQ:fugu-market:board_6x2", "blocks", "fugu-market", 800_000L, "minecraft:glow_item_frame", true),
                                        offer("EQ:fugu-market:board_2x6", "blocks", "fugu-market", 800_000L, "minecraft:glow_item_frame", true),
                                        offer("EQ:fugu-market:board_4x4", "blocks", "fugu-market", 1_000_000L, "minecraft:glow_item_frame", true))),
                        fakeProvider(
                                "fugu-potions",
                                "potion",
                                List.of(
                                        offer("EQ:fugu-potions:alchemy_cauldron", "potion", "fugu-potions", 500_000L, "minecraft:cauldron", false))),
                        fakeProvider(
                                "fugu-cooking",
                                "food",
                                List.of(
                                        offer("EQ:fugu-cooking:iron_skillet", "food", "fugu-cooking", 50_000L),
                                        offer("EQ:fugu-cooking:cutting_board", "food", "fugu-cooking", 50_000L),
                                        offer("EQ:fugu-cooking:stone_oven", "food", "fugu-cooking", 80_000L),
                                        offer("EQ:fugu-cooking:cafe_counter", "food", "fugu-cooking", 40_000L),
                                        offer("EQ:fugu-cooking:smoker_hearth", "food", "fugu-cooking", 60_000L))),
                        fakeProvider(
                                "fugu-combat",
                                "weapons",
                                List.of(
                                        offer("EQ:fugu-combat:training_dummy", "weapons", "fugu-combat", 50_000L, "minecraft:armor_stand", false))),
                        fakeProvider(
                                "fugu-tv",
                                "blocks",
                                List.of(
                                        offer("EQ:fugu-tv:tv_small_1x1", "blocks", "fugu-tv", 500_000L, "minecraft:polished_blackstone_slab", false),
                                        offer("EQ:fugu-tv:tv_wide_3x2", "blocks", "fugu-tv", 1_500_000L, "minecraft:polished_blackstone_slab", false),
                                        offer("EQ:fugu-tv:tv_theater_4x3", "blocks", "fugu-tv", 3_000_000L, "minecraft:polished_blackstone_slab", false)))));
        return registry;
    }

    private static TraderDefinition def(
            String id,
            String name,
            String genre,
            boolean includePotions,
            boolean includeCooking,
            int itemCount) {
        List<TraderItem> items = new ArrayList<>();
        for (int i = 0; i < itemCount; i++) {
            items.add(new TraderItem(Material.STONE, 1, 10, 1000L, null, null, 0, 0));
        }
        return new TraderDefinition(
                id, name, genre, "FARMER", "PLAINS", id, 1.0, false,
                includePotions, includeCooking, items, List.of(), List.of());
    }

    @Test
    void registryAggregatesAll24SkusAcrossFourTraders() {
        TraderEquipmentRegistry registry = fullRegistry();
        assertEquals(17, registry.offersForTrader("blocks").size());
        assertEquals(1, registry.offersForTrader("potion").size());
        assertEquals(5, registry.offersForTrader("food").size());
        assertEquals(1, registry.offersForTrader("weapons").size());
        Set<String> all = new LinkedHashSet<>();
        for (String traderId : List.of("blocks", "potion", "food", "weapons")) {
            for (var offer : registry.offersForTrader(traderId)) {
                assertTrue(all.add(offer.stableKey()), "duplicate stableKey " + offer.stableKey());
            }
        }
        assertEquals(24, all.size());
    }

    @Test
    void companionShelfEntriesCoverEveryBlocksOfferOnce() {
        TraderEquipmentRegistry registry = fullRegistry();
        Map<String, TraderEquipmentService.EquipmentQuoteResult> quotes = new HashMap<>();
        quotes.put(
                ShopCompanionBridge.equipmentQuoteKey("EQ:fugu-lounge:billiards", "", 9L),
                TraderEquipmentService.EquipmentQuoteResult.ok(
                        "quote-billiards", 1_500_000L, 3L, 1L, 9L, "2026-12-15T00:01:00Z"));
        var entries =
                ShopCompanionBridge.equipmentBuyEntries(
                        registry.offersForTrader("blocks"),
                        "建築士 トビ",
                        0,
                        true,
                        9L,
                        quotes,
                        minor -> Long.toString(minor));
        assertEquals(17, entries.size());
        Set<String> keys = new LinkedHashSet<>();
        for (var entry : entries) {
            assertTrue(entry.equipment());
            assertTrue(keys.add(entry.itemKey()), "duplicate entry " + entry.itemKey());
            assertEquals(1, entry.amount());
        }
        var billiards = entries.stream()
                .filter(e -> "EQ:fugu-lounge:billiards".equals(e.itemKey()))
                .findFirst()
                .orElseThrow();
        assertEquals("quote-billiards", billiards.quoteId());
        assertEquals("", billiards.lockedReason());
        var board = entries.stream()
                .filter(e -> "EQ:fugu-market:board_6x2".equals(e.itemKey()))
                .findFirst()
                .orElseThrow();
        assertEquals(800_000L, board.expectedPriceMinor());
        assertEquals("SERVER_CONTRACT_UNSUPPORTED", board.lockedReason());
        assertEquals("壁掛け株価ボード（6×2）", board.displayName());
    }

    @Test
    void foodShelfDedupsCookingSectionAgainstRegistryAndKeeps27() {
        TraderEquipmentRegistry registry = fullRegistry();
        TraderDefinition food = def("food", "マロン", "食料品", false, true, 22);
        var registryOffers = registry.offersForTrader("food");

        List<String> displayedCooking =
                TraderEquipmentRegistry.displayedCookingUtensils(
                        true, true, List.copyOf(CookingSoftDep.EQUIPMENT_UTENSIL_IDS), registryOffers);
        // Every utensil is supplied by the registry, so the legacy section shows none of them.
        assertTrue(displayedCooking.isEmpty());

        var unrepresented =
                ShopCompanionBridge.unrepresentedRegistryOffers(food, registryOffers, displayedCooking, false);
        assertEquals(5, unrepresented.size());
        // Maron shelf: 22 fixed items + 0 legacy cooking + 5 equipment = 27, each utensil once.
        assertEquals(27, food.items().size() + displayedCooking.size() + unrepresented.size());
        Set<String> stableKeys = new LinkedHashSet<>();
        for (var offer : unrepresented) {
            assertTrue(stableKeys.add(offer.stableKey()));
        }
        assertEquals(
                Set.of(
                        "EQ:fugu-cooking:iron_skillet",
                        "EQ:fugu-cooking:cutting_board",
                        "EQ:fugu-cooking:stone_oven",
                        "EQ:fugu-cooking:cafe_counter",
                        "EQ:fugu-cooking:smoker_hearth"),
                stableKeys);

        // Without a registry provider the legacy cooking section keeps all five (no loss).
        List<String> legacyOnly =
                TraderEquipmentRegistry.displayedCookingUtensils(
                        true, true, List.copyOf(CookingSoftDep.EQUIPMENT_UTENSIL_IDS), List.of());
        assertEquals(5, legacyOnly.size());
    }

    @Test
    void potionShelfHasAlchemyExactlyOnce() {
        TraderEquipmentRegistry registry = fullRegistry();
        var offers = registry.offersForTrader("potion");
        assertEquals(1, offers.size());
        assertEquals("EQ:fugu-potions:alchemy_cauldron", offers.get(0).stableKey());
        // PotionSoftDep.pricedKinds() excludes the furnace, so nothing represents it yet.
        var unrepresented =
                ShopCompanionBridge.unrepresentedRegistryOffers(
                        def("potion", "リラ", "薬屋", true, false, 0), offers, List.of(), false);
        assertEquals(1, unrepresented.size());
        var entries =
                ShopCompanionBridge.equipmentBuyEntries(
                        unrepresented, "薬屋 リラ", 3, true, 9L, Map.of(), minor -> Long.toString(minor));
        assertEquals(1, entries.size());
        assertEquals("禁断の錬金炉", entries.get(0).displayName());
        assertEquals(3, entries.get(0).index());
    }

    @Test
    void displayNamesCoverCanonicalSkus() {
        assertEquals("フグ人生ゲーム卓", TraderEquipmentRegistry.equipmentDisplayName("EQ:fugu-lounge:life_game_table"));
        assertEquals("訓練かかし", TraderEquipmentRegistry.equipmentDisplayName("EQ:fugu-combat:training_dummy"));
        assertEquals("ガラス水槽キット", TraderEquipmentRegistry.equipmentDisplayName("EQ:fugu-fishing:aquarium"));
        assertEquals("Fugu TV 1x1", TraderEquipmentRegistry.equipmentDisplayName("EQ:fugu-tv:tv_small_1x1"));
        assertEquals("Fugu TV 3x2", TraderEquipmentRegistry.equipmentDisplayName("EQ:fugu-tv:tv_wide_3x2"));
        assertEquals("Fugu TV 4x3", TraderEquipmentRegistry.equipmentDisplayName("EQ:fugu-tv:tv_theater_4x3"));
        assertEquals("bar baz", TraderEquipmentRegistry.equipmentDisplayName("EQ:foo:bar_baz"));
    }

    @Test
    void searchAggregatesEquipmentWithoutDuplicates() {
        TraderEquipmentRegistry registry = fullRegistry();
        TraderDefinition food = def("food", "マロン", "食料品", false, true, 2);
        TraderDefinition potion = def("potion", "リラ", "薬屋", true, false, 1);
        TraderDefinition blocks = def("blocks", "トビ", "建築士", false, false, 1);
        TraderDefinition weapons = def("weapons", "ガルド", "武器屋", false, false, 1);
        List<TraderDefinition> traders = List.of(food, potion, blocks, weapons);
        Map<String, List<TraderEquipmentProvider.EquipmentOffer>> byTrader = new HashMap<>();
        for (TraderDefinition d : traders) {
            byTrader.put(d.id(), registry.offersForTrader(d.id()));
        }
        List<String> cooking = List.of("iron_skillet", "cutting_board", "stone_oven", "cafe_counter", "smoker_hearth");
        Function<String, String> identity = s -> s;

        // Stone oven: exactly one equipment result, no legacy cooking duplicate.
        var oven = TraderSearch.search(traders, List.of("amplify"), identity, cooking, identity, byTrader, "石窯");
        assertEquals(1, oven.size(), () -> "oven results: " + oven);
        assertTrue(oven.get(0).isEquipment());
        assertFalse(oven.get(0).isCooking());
        assertEquals("EQ:fugu-cooking:stone_oven", oven.get(0).equipmentOffer().stableKey());
        // Slot index: 2 fixed items + 0 displayed cooking (registry-owned) + sorted equipment
        // position of stone_oven (cafe, cutting, iron, smoker, stone) = 2 + 4.
        assertEquals(6, oven.get(0).traderSlotIndex());

        // Frying pan: single equipment hit.
        var pan = TraderSearch.search(traders, List.of("amplify"), identity, cooking, identity, byTrader, "フライパン");
        assertEquals(1, pan.size());
        assertTrue(pan.get(0).isEquipment());

        // Alchemy furnace on the potion trader.
        var furnace = TraderSearch.search(traders, List.of("amplify"), identity, cooking, identity, byTrader, "錬金炉");
        assertEquals(1, furnace.size());
        assertEquals("EQ:fugu-potions:alchemy_cauldron", furnace.get(0).equipmentOffer().stableKey());
        assertEquals("potion", furnace.get(0).trader().id());

        // Training dummy on weapons.
        var dummy = TraderSearch.search(traders, List.of("amplify"), identity, cooking, identity, byTrader, "訓練かかし");
        assertEquals(1, dummy.size());
        assertEquals("EQ:fugu-combat:training_dummy", dummy.get(0).equipmentOffer().stableKey());

        // Stock boards: all five sizes via display name.
        var boards = TraderSearch.search(traders, List.of("amplify"), identity, cooking, identity, byTrader, "株価ボード");
        assertEquals(5, boards.size(), () -> "board results: " + boards);
        assertTrue(boards.stream().allMatch(TraderSearch.Result::isEquipment));

        // Trader-name hit surfaces that trader's equipment too.
        var tobi = TraderSearch.search(traders, List.of("amplify"), identity, cooking, identity, byTrader, "トビ");
        long tobiEquipment = tobi.stream().filter(TraderSearch.Result::isEquipment).count();
        assertEquals(17, tobiEquipment);
    }

    @Test
    void ensureTargetsUnionCoversAll24WithoutDuplicates() {
        TraderEquipmentRegistry registry = fullRegistry();
        Set<String> union = new LinkedHashSet<>();
        for (String traderId : List.of("blocks", "potion", "food", "weapons")) {
            for (var offer : registry.offersForTrader(traderId)) {
                union.add(offer.stableKey());
            }
        }
        // Legacy cooking-shelf targets are a subset of the registry food offers (dedup proof).
        TraderDefinition food = def("food", "マロン", "食料品", false, true, 22);
        for (var target : ShopCompanionBridge.equipmentQuoteTargetsFor(food, true)) {
            assertTrue(union.contains(target.stableKey()), "legacy target not in registry: " + target.stableKey());
        }
        assertEquals(24, union.size());
    }
}
