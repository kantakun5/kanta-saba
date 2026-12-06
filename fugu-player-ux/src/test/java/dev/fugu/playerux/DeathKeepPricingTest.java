package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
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
        List<ItemStack> items = DeathEscrowStore.decodeItems(yaml);
        assertEquals(1, items.size());
        assertNullOrEmpty(items.get(0));
    }

    @Test
    void trySettleOnlyOnce() {
        DeathEscrow escrow = new DeathEscrow(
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
        assertFalse(escrow.trySettle());
    }

    @Test
    void configDefaultsIncludeUpdatedFallbackEnchantsAffixesAndUpgrades() throws Exception {
        try (InputStream in = DeathKeepPricing.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(10_000L, yaml.getLong("deathkeep-fallback-minor"));
            assertEquals(45, yaml.getInt("deathkeep-enchant-bonus-base"));
            assertEquals(2000, yaml.getInt("deathkeep-enchant-bonus-cap-major"));
            assertEquals(50, yaml.getInt("deathkeep-affix-bonus-major.common"));
            assertEquals(150, yaml.getInt("deathkeep-affix-bonus-major.uncommon"));
            assertEquals(400, yaml.getInt("deathkeep-affix-bonus-major.rare"));
            assertEquals(1200, yaml.getInt("deathkeep-affix-bonus-major.epic"));
            assertEquals(3000, yaml.getInt("deathkeep-affix-bonus-major.legendary"));
            DeathKeepUpgradeConfig upg = DeathKeepUpgradeConfig.from(yaml.getConfigurationSection("deathkeep-upgrades"));
            assertEquals(10, upg.maxLevel(DeathKeepUpgradeType.DISCOUNT));
            assertEquals(10, upg.maxLevel(DeathKeepUpgradeType.TTL));
            assertEquals(10, upg.maxLevel(DeathKeepUpgradeType.FREE_SLOTS));
        }
    }

    @Test
    void enchantBonusCombinesPerEnchantTrueLegacyTrueVanillaAndStoredBookWithoutDoubleCounting() {
        DeathKeepPricing pricing = new DeathKeepPricing(
                2, 10_000L, 0.8d, 45, 2000, DeathKeepPricing.DEFAULT_AFFIX_BONUS_MAJOR, DeathKeepUpgradeConfig.defaults());

        // Sharpness: vanilla=255, legacy=300, per-enchant=400 -> max=400 -> round(45*20)=900 major
        // Unbreaking: per-enchant=100 -> round(45*10)=450 major
        // Total enchant bonus = 1350 major = 135,000 minor + fallback 10,000 minor = 145,000 minor
        Map<NamespacedKey, Object> pdc = new LinkedHashMap<>();
        pdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 400);
        pdc.put(NamespacedKey.fromString("fugu:enchant_true_unbreaking"), 100);
        pdc.put(DeathKeepPricing.TRUE_LEVEL_KEY, 300);
        pdc.put(DeathKeepPricing.TRUE_KEY_KEY, "minecraft:sharpness");
        ItemStack sword = fakeItem(Material.DIAMOND_SWORD, 1, Map.of(Enchantment.SHARPNESS, 255), Map.of(), pdc, false);

        DeathKeepPricing.ItemQuote quote = pricing.quoteItem(sword);
        assertEquals(145_000L, quote.unitMinor());
        assertEquals(145_000L, quote.totalMinor());

        // Enchanted book (EnchantmentStorageMeta) with stored Protection 9
        ItemStack book = fakeItem(
                Material.ENCHANTED_BOOK, 1, Map.of(), Map.of(Enchantment.PROTECTION, 9), Map.of(), true);
        // round(45 * 3) = 135 major = 13,500 minor + 10,000 fallback = 23,500 minor
        assertEquals(23_500L, pricing.quoteItem(book).unitMinor());

        // Cap clamp at 2000 major: level 10,000 -> round(45 * 100) = 4500 -> clamped to 2000 major = 200,000 minor
        Map<NamespacedKey, Object> cappedPdc = Map.of(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 10_000);
        ItemStack godSword = fakeItem(Material.NETHERITE_SWORD, 1, Map.of(), Map.of(), cappedPdc, false);
        assertEquals(210_000L, pricing.quoteItem(godSword).unitMinor());
    }

    @Test
    void affixRarityAddsExpectedMajorBonusAndCombinesWithDiscountAndFreeSlots() {
        DeathKeepPricing pricing = new DeathKeepPricing(
                2, 10_000L, 0.8d, 45, 2000, DeathKeepPricing.DEFAULT_AFFIX_BONUS_MAJOR, DeathKeepUpgradeConfig.defaults());

        ItemStack legendary = fakeItem(
                Material.NETHERITE_SWORD, 1, Map.of(), Map.of(), Map.of(DeathKeepPricing.AFFIX_RARITY_KEY, "LEGENDARY"), false);
        ItemStack rare = fakeItem(
                Material.IRON_SWORD, 1, Map.of(), Map.of(), Map.of(DeathKeepPricing.AFFIX_RARITY_KEY, "rare"), false);
        ItemStack plain = fakeItem(Material.COBBLESTONE, 1, Map.of(), Map.of(), Map.of(), false);

        // Legendary: 10,000 + 300,000 = 310,000 minor; Rare: 10,000 + 40,000 = 50,000; Plain: 10,000
        assertEquals(310_000L, pricing.quoteItem(legendary).totalMinor());
        assertEquals(50_000L, pricing.quoteItem(rare).totalMinor());
        assertEquals(10_000L, pricing.quoteItem(plain).totalMinor());

        // Lv0 profile: (310,000 + 50,000 + 10,000) * 0.8 = 296,000
        DeathKeepPricing.SelectionQuote baseQuote = pricing.quoteSelection(List.of(plain, rare, legendary), DeathKeepUpgradeProfile.EMPTY);
        assertEquals(296_000L, baseQuote.totalMinor());
        assertEquals(0, baseQuote.freeCoveredCount());
        assertFalse(baseQuote.allCoveredByFreeSlots());

        // Discount Lv10 (80% -> 30%) + FreeSlots Lv1 (legendary is free, remaining = 50,000 + 10,000 = 60,000 * 0.3 = 18,000)
        DeathKeepUpgradeProfile upgraded = new DeathKeepUpgradeProfile(10, 0, 1);
        DeathKeepPricing.SelectionQuote discounted = pricing.quoteSelection(List.of(plain, rare, legendary), upgraded);
        assertEquals(18_000L, discounted.totalMinor());
        assertEquals(1, discounted.freeCoveredCount());
        assertFalse(discounted.allCoveredByFreeSlots());
        assertEquals(Set.of(2), pricing.freeCoveredIndices(List.of(plain, rare, legendary), Set.of(0, 1, 2), upgraded));

        // FreeSlots Lv3 covers all 3 items -> 0 minor AND allCoveredByFreeSlots = true
        DeathKeepUpgradeProfile allFree = new DeathKeepUpgradeProfile(0, 0, 3);
        DeathKeepPricing.SelectionQuote freeQuote = pricing.quoteSelection(List.of(plain, rare, legendary), allFree);
        assertEquals(0L, freeQuote.totalMinor());
        assertEquals(3, freeQuote.freeCoveredCount());
        assertTrue(freeQuote.allCoveredByFreeSlots());
    }

    private static void assertNullOrEmpty(ItemStack stack) {
        assertTrue(stack == null || stack.getType().isAir());
    }

    private static ItemStack fakeItem(
            Material material,
            int amount,
            Map<Enchantment, Integer> enchants,
            Map<Enchantment, Integer> storedEnchants,
            Map<NamespacedKey, Object> pdcValues,
            boolean storageMeta) {
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                DeathKeepPricingTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (p, m, a) -> switch (m.getName()) {
                    case "get" -> pdcValues.get(a[0]);
                    case "has" -> pdcValues.containsKey(a[0]);
                    case "getKeys" -> pdcValues.keySet();
                    default -> null;
                });
        Class<?> metaIface = storageMeta ? EnchantmentStorageMeta.class : ItemMeta.class;
        ItemMeta meta = (ItemMeta) Proxy.newProxyInstance(
                DeathKeepPricingTest.class.getClassLoader(),
                new Class<?>[] {metaIface},
                (p, m, a) -> switch (m.getName()) {
                    case "getEnchants" -> enchants;
                    case "getStoredEnchants" -> storedEnchants;
                    case "getPersistentDataContainer" -> pdc;
                    default -> defaultReturn(m.getReturnType());
                });
        return new ItemStack() {
            @Override
            public Material getType() {
                return material;
            }

            @Override
            public int getAmount() {
                return amount;
            }

            @Override
            public boolean hasItemMeta() {
                return true;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public Map<Enchantment, Integer> getEnchantments() {
                return enchants;
            }
        };
    }

    private static Object defaultReturn(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0d;
        return null;
    }
}
