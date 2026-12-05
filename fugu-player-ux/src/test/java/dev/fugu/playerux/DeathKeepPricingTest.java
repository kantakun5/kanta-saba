package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.PriceOracleService;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class DeathKeepPricingTest {
    @Test
    void keepFeeIsEightyPercentWithFallbackUnit() {
        DeathKeepPricing pricing = new DeathKeepPricing(2, 100L, 0.8d);
        assertEquals(160L, pricing.keepFee(200L));
        assertEquals(80, pricing.keepRatePercent());
        assertEquals("80", pricing.keepRatePercentLabel());
        assertEquals("1.60", pricing.formatMinor(160L));
    }

    @Test
    void keepFeeHonoursFractionalRateAndCurrencyScale() {
        DeathKeepPricing pricing = new DeathKeepPricing(3, 100L, 0.855d);
        assertEquals(171L, pricing.keepFee(200L));
        assertEquals("85.5", pricing.keepRatePercentLabel());
        assertEquals("0.171", pricing.formatMinor(171L));
    }

    @Test
    void deathCoordLineFormat() {
        String line = DeathCoordMessages.formatLine("Overworld", 10.5, 64.0, -20.25);
        assertEquals("Overworld 10.5 64.0 -20.3", line);
    }

    @Test
    void relativeAgoFormats() {
        assertEquals("たった今", DeathCoordMessages.relativeAgo(500));
        assertEquals("3分前", DeathCoordMessages.relativeAgo(3L * 60_000L));
        assertEquals("2時間前", DeathCoordMessages.relativeAgo(2L * 3_600_000L));
    }

    @Test
    void decodeItemsPrefersBytesKeyPresence() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("items-bytes", List.of(""));
        List<org.bukkit.inventory.ItemStack> items = DeathEscrowStore.decodeItems(yaml);
        assertEquals(1, items.size());
        org.junit.jupiter.api.Assertions.assertNull(items.get(0));
    }

    @Test
    void trySettleOnlyOnce() {
        DeathEscrow escrow =
                new DeathEscrow(
                        java.util.UUID.randomUUID(),
                        java.util.UUID.randomUUID(),
                        "world",
                        0,
                        64,
                        0,
                        System.currentTimeMillis(),
                        System.currentTimeMillis() + 60_000L,
                        List.of(),
                        DeathEscrow.Status.OPEN);
        assertTrue(escrow.trySettle());
        org.junit.jupiter.api.Assertions.assertFalse(escrow.trySettle());
    }

    @Test
    void oracleStoppedUsesSafeFallbackFloorNotEightyCents() {
        YamlConfiguration legacyYaml = new YamlConfiguration();
        legacyYaml.set("deathkeep-fallback-minor", 100L);
        legacyYaml.set("deathkeep-rate", 0.8d);
        legacyYaml.set("currency-scale", 2);
        DeathKeepPricing pricing = new DeathKeepPricing(legacyYaml);
        assertEquals(50_000L, pricing.fallbackMinor());

        DeathKeepPricing.AppraisalItem sword =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:netherite_sword", 1, Map.of(), null, List.of(), false);
        DeathKeepPricing.ItemQuote quote = pricing.quoteNode(sword, id -> Optional.empty());
        assertEquals(50_000L, quote.totalMinor());
        assertEquals(40_000L, pricing.keepFee(quote.totalMinor()));

        YamlConfiguration customYaml = new YamlConfiguration();
        customYaml.set("deathkeep-fallback-item-minor", 75_000L);
        DeathKeepPricing customPricing = new DeathKeepPricing(customYaml);
        assertEquals(75_000L, customPricing.fallbackMinor());
    }

    @Test
    void recursiveShulkerAndBundleValuationAppliesDepthLimit() {
        DeathKeepPricing pricing = new DeathKeepPricing(2, 50_000L, 0.8d);
        DeathKeepPricing.OracleLookup oracle =
                id -> switch (id) {
                    case "minecraft:diamond" -> quote(id, 450.0, 1L);
                    case "minecraft:bundle" -> quote(id, 10.0, 2L);
                    case "minecraft:shulker_box" -> quote(id, 200.0, 3L);
                    default -> Optional.empty();
                };
        DeathKeepPricing.AppraisalItem diamonds =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:diamond", 4, Map.of(), null, List.of(), false);
        DeathKeepPricing.AppraisalItem bundle =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:bundle", 1, Map.of(), null, List.of(diamonds), false);
        DeathKeepPricing.AppraisalItem shulker =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:shulker_box", 1, Map.of(), null, List.of(bundle), false);

        DeathKeepPricing.ItemQuote q = pricing.quoteNode(shulker, oracle);
        // shulker 200 + bundle 10 + 4*450 = 2010 coins = 201_000 minor
        assertEquals(201_000L, q.totalMinor());
        assertEquals(3L, q.oracleVersion());
        assertEquals(160_800L, pricing.keepFee(q.totalMinor()));

        // Exceeding depth limit stops recursion safely and adds fallback floor
        DeathKeepPricing.AppraisalItem current =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:diamond", 1, Map.of(), null, List.of(), false);
        for (int i = 0; i < DeathKeepPricing.MAX_CONTAINER_DEPTH + 2; i++) {
            current =
                    new DeathKeepPricing.AppraisalItem(
                            "minecraft:bundle", 1, Map.of(), null, List.of(current), false);
        }
        DeathKeepPricing.ItemQuote deepQuote = pricing.quoteNode(current, oracle);
        // Outer 8 bundles (depth 0..7) + depth 8 bundle with depth_cap fallback (50_000)
        long expectedDeep = 9L * 1_000L + 50_000L;
        assertEquals(expectedDeep, deepQuote.totalMinor());
    }

    @Test
    void enchantValuationCoversPerKeyLegacyAndGachaPrize() {
        DeathKeepPricing pricing = new DeathKeepPricing(2, 50_000L, 0.8d);
        DeathKeepPricing.OracleLookup oracle = id -> quote(id, 1.0, 1L); // dirt/stick = 1 coin

        // Vanilla Sharpness 5: round(45 * sqrt(5)) = 101 coins = 10_100 minor
        DeathKeepPricing.AppraisalItem vanillaSword =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:diamond_sword", 1, Map.of("sharpness", 5), null, List.of(), false);
        assertEquals(10_200L, pricing.quoteNode(vanillaSword, oracle).totalMinor());

        // Per-enchant fugu:enchant_true_<name> + legacy fugu:enchant_true_level
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_efficiency"), 2048);
        pdcMap.put(DeathKeepPricing.TRUE_LEVEL, 9);
        pdcMap.put(DeathKeepPricing.TRUE_KEY, "minecraft:unbreaking");
        DeathKeepPricing.AppraisalItem godTool =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:stick", 1, Map.of(), pdcView(pdcMap), List.of(), false);
        // Capped at 2000 coins = 200_000 minor + 100 base = 200_100 minor
        assertEquals(200_100L, pricing.quoteNode(godTool, oracle).totalMinor());

        // Gacha prize uses capped gacha enchant scale (15 * sqrt(lv), cap 500 coins)
        Map<NamespacedKey, Object> gachaPdc = new LinkedHashMap<>(pdcMap);
        gachaPdc.put(DeathKeepPricing.GACHA_PRIZE, (byte) 1);
        DeathKeepPricing.AppraisalItem gachaStick =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:stick", 1, Map.of(), pdcView(gachaPdc), List.of(), false);
        // 500 coins (50_000) + 100 base = 50_100 minor (not 0.80 coin, not 2000 coin)
        assertEquals(50_100L, pricing.quoteNode(gachaStick, oracle).totalMinor());
    }

    @Test
    void extremePotionsAndGachaTicketsUseBaselineNotMaterialPrice() {
        DeathKeepPricing pricing = new DeathKeepPricing(2, 50_000L, 0.8d);
        DeathKeepPricing.OracleLookup cheapOracle =
                id -> quote(id, 0.50, 1L); // paper/potion = 0.50 coin

        Map<NamespacedKey, Object> ampPotion = new LinkedHashMap<>();
        ampPotion.put(DeathKeepPricing.FUGU_POTION_KIND, "amplify");
        DeathKeepPricing.AppraisalItem potionItem =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:potion", 1, Map.of(), pdcView(ampPotion), List.of(), false);
        assertEquals(60_000L, pricing.quoteNode(potionItem, cheapOracle).totalMinor());

        Map<NamespacedKey, Object> rareTicket = new LinkedHashMap<>();
        rareTicket.put(DeathKeepPricing.GACHA_TICKET_RARITY, "RARE");
        DeathKeepPricing.AppraisalItem ticketItem =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:paper", 2, Map.of(), pdcView(rareTicket), List.of(), false);
        assertEquals(200_000L, pricing.quoteNode(ticketItem, cheapOracle).totalMinor());

        // When Oracle is down, even low-tier DIRT ticket stays >= fallbackMinor (50_000)
        Map<NamespacedKey, Object> dirtTicket = new LinkedHashMap<>();
        dirtTicket.put(DeathKeepPricing.GACHA_TICKET_RARITY, "DIRT");
        DeathKeepPricing.AppraisalItem dirtItem =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:paper", 1, Map.of(), pdcView(dirtTicket), List.of(), false);
        assertEquals(50_000L, pricing.quoteNode(dirtItem, id -> Optional.empty()).totalMinor());
    }

    @Test
    void overflowIsClampedWithoutWrappingNegativeOrZero() {
        assertEquals(Long.MAX_VALUE, DeathKeepPricing.saturatingAdd(Long.MAX_VALUE - 10L, 50L));
        assertEquals(Long.MAX_VALUE, DeathKeepPricing.saturatingMultiply(Long.MAX_VALUE / 2L, 4L));
        assertEquals(Long.MAX_VALUE, DeathKeepPricing.majorToMinor(1.0e25d, 2));

        DeathKeepPricing pricing = new DeathKeepPricing(2, 50_000L, 0.8d);
        long fee = pricing.keepFee(Long.MAX_VALUE);
        assertTrue(fee > 0L);
        DeathKeepPricing fullPricing = new DeathKeepPricing(2, 50_000L, 1.0d);
        assertEquals(Long.MAX_VALUE, fullPricing.keepFee(Long.MAX_VALUE));

        DeathKeepPricing.OracleLookup hugeOracle = id -> quote(id, 1.0e18d, 1L);
        DeathKeepPricing.AppraisalItem hugeItem =
                new DeathKeepPricing.AppraisalItem(
                        "minecraft:diamond", 64, Map.of(), null, List.of(), false);
        DeathKeepPricing.SelectionQuote sel =
                pricing.quoteNodeSelection(List.of(hugeItem, hugeItem), hugeOracle);
        assertTrue(sel.totalMinor() > 0L);
    }

    @Test
    void resolveFallbackMinorRespectsLegacyConfigWhenDefaultsPresent() {
        YamlConfiguration defaults = new YamlConfiguration();
        defaults.set("deathkeep-fallback-item-minor", 50_000L);
        defaults.set("deathkeep-fallback-minor", 50_000L);

        YamlConfiguration user = new YamlConfiguration();
        user.setDefaults(defaults);
        user.set("deathkeep-fallback-minor", 100_000L);
        assertEquals(100_000L, DeathKeepPricing.resolveFallbackMinor(user));

        user.set("deathkeep-fallback-minor", 100L);
        assertEquals(50_000L, DeathKeepPricing.resolveFallbackMinor(user));

        user.set("deathkeep-fallback-item-minor", 75_000L);
        assertEquals(75_000L, DeathKeepPricing.resolveFallbackMinor(user));
    }

    private static Optional<PriceOracleService.Quote> quote(
            String targetId, double price, long version) {
        return Optional.of(new PriceOracleService.Quote(targetId, price, version, 0L, "test"));
    }

    private static PersistentDataContainerView pdcView(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                return store.get((NamespacedKey) args[0]);
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey((NamespacedKey) args[0]);
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            return null;
                        });
    }
}
