package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.villager.ShopWireCodec.DeliveryCard;
import dev.fugu.villager.ShopWireCodec.SellEntry;
import dev.fugu.villager.ShopWireCodec.ShopSnapshot;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class TraderCraftAffixBuybackTest {

    @Test
    void pdcConstantsAndCraftAffixHelpersParseNormalizeAndFormatSummaryLines() {
        assertEquals("fugucrafting:affix_v", TraderEnchantments.CRAFT_AFFIX_V.asString());
        assertEquals("fugucrafting:affix_rarity", TraderEnchantments.CRAFT_AFFIX_RARITY.asString());
        assertEquals("fugucrafting:affix_body", TraderEnchantments.CRAFT_AFFIX_BODY.asString());

        assertFalse(TraderEnchantments.hasCraftAffix((ItemStack) null));
        assertFalse(TraderEnchantments.hasCraftAffix((PersistentDataContainerView) null));
        assertFalse(TraderEnchantments.hasCraftAffix(pdcFromMap(Map.of())));
        assertEquals("", TraderEnchantments.craftAffixRarity((ItemStack) null));
        assertEquals("", TraderEnchantments.craftAffixRarity((PersistentDataContainerView) null));
        assertEquals("", TraderEnchantments.craftAffixBody((ItemStack) null));
        assertEquals("", TraderEnchantments.craftAffixBody((PersistentDataContainerView) null));
        assertEquals("", TraderEnchantments.craftAffixSummaryLine((ItemStack) null));
        assertEquals("", TraderEnchantments.craftAffixSummaryLine((PersistentDataContainerView) null));

        assertEquals("コモン", TraderEnchantments.craftAffixRarityJa("common"));
        assertEquals("アンコモン", TraderEnchantments.craftAffixRarityJa("UNCOMMON"));
        assertEquals("レア", TraderEnchantments.craftAffixRarityJa(" rare "));
        assertEquals("エピック", TraderEnchantments.craftAffixRarityJa("EPIC"));
        assertEquals("レジェンダリー", TraderEnchantments.craftAffixRarityJa("legendary"));
        assertEquals("", TraderEnchantments.craftAffixRarityJa("MYTHIC"));
        assertEquals("", TraderEnchantments.craftAffixRarityJa(null));

        Map<NamespacedKey, Object> epicMap = new LinkedHashMap<>();
        epicMap.put(TraderEnchantments.CRAFT_AFFIX_V, 1);
        epicMap.put(TraderEnchantments.CRAFT_AFFIX_RARITY, "epic");
        epicMap.put(TraderEnchantments.CRAFT_AFFIX_BODY, "attack=12,crit=6");
        ItemStack epicSword =
                new FakeItemStack(Material.DIAMOND_SWORD, 1, new FakeItemMeta(epicMap));
        assertTrue(TraderEnchantments.hasCraftAffix(epicSword));
        assertEquals("EPIC", TraderEnchantments.craftAffixRarity(epicSword));
        assertEquals("attack=12,crit=6", TraderEnchantments.craftAffixBody(epicSword));
        assertEquals(
                "付加効果[エピック]: 攻撃+12%, 会心+6%",
                TraderEnchantments.craftAffixSummaryLine(epicSword));

        // Rarity-only affix (no body) still produces clean summary line without trailing colon
        PersistentDataContainerView rareNoBody =
                pdcFromMap(Map.of(TraderEnchantments.CRAFT_AFFIX_RARITY, " rare "));
        assertTrue(TraderEnchantments.hasCraftAffix(rareNoBody));
        assertEquals("RARE", TraderEnchantments.craftAffixRarity(rareNoBody));
        assertEquals("付加効果[レア]", TraderEnchantments.craftAffixSummaryLine(rareNoBody));

        // Unknown custom affix token falls back verbatim
        PersistentDataContainerView customBody =
                pdcFromMap(
                        Map.of(
                                TraderEnchantments.CRAFT_AFFIX_RARITY, "UNCOMMON",
                                TraderEnchantments.CRAFT_AFFIX_BODY, "custom_mod=7"));
        assertEquals(
                "付加効果[アンコモン]: custom_mod=7",
                TraderEnchantments.craftAffixSummaryLine(customBody));

        // Malformed / wrong-type PDC must fail-closed without throwing
        Map<NamespacedKey, Object> badTypes = new LinkedHashMap<>();
        badTypes.put(TraderEnchantments.CRAFT_AFFIX_V, "not-an-int");
        badTypes.put(TraderEnchantments.CRAFT_AFFIX_RARITY, 999);
        badTypes.put(TraderEnchantments.CRAFT_AFFIX_BODY, 123);
        PersistentDataContainerView badView = pdcFromMap(badTypes);
        assertFalse(TraderEnchantments.hasCraftAffix(badView));
        assertEquals("", TraderEnchantments.craftAffixRarity(badView));
        assertEquals("", TraderEnchantments.craftAffixBody(badView));
        assertEquals("", TraderEnchantments.craftAffixSummaryLine(badView));

        PersistentDataContainerView invalidRarity =
                pdcFromMap(Map.of(TraderEnchantments.CRAFT_AFFIX_RARITY, "MYTHIC"));
        assertFalse(TraderEnchantments.hasCraftAffix(invalidRarity));
        assertEquals("", TraderEnchantments.craftAffixRarity(invalidRarity));
    }

    @Test
    void allFiveRaritiesBonusMathAndCapClampingAndEdgeCases() {
        // Low/medium unitBase = 8_000 minor (80.00 coins): all 5 rarities below cap
        assertEquals(0L, TraderBuybackMath.craftAffixBonusMinor(8_000L, "COMMON", 0, 0, 2));
        assertEquals(320L, TraderBuybackMath.craftAffixBonusMinor(8_000L, "UNCOMMON", 400, 40, 2));
        assertEquals(800L, TraderBuybackMath.craftAffixBonusMinor(8_000L, "RARE", 1000, 150, 2));
        assertEquals(1_600L, TraderBuybackMath.craftAffixBonusMinor(8_000L, "EPIC", 2000, 500, 2));
        assertEquals(
                3_200L, TraderBuybackMath.craftAffixBonusMinor(8_000L, "LEGENDARY", 4000, 1200, 2));

        // High unitBase = 400_000 minor (4,000 coins): every non-common rarity clamps to cap-major * 10^2
        assertEquals(0L, TraderBuybackMath.craftAffixBonusMinor(400_000L, "COMMON", 0, 0, 2));
        assertEquals(
                4_000L, TraderBuybackMath.craftAffixBonusMinor(400_000L, "UNCOMMON", 400, 40, 2));
        assertEquals(
                15_000L, TraderBuybackMath.craftAffixBonusMinor(400_000L, "RARE", 1000, 150, 2));
        assertEquals(
                50_000L, TraderBuybackMath.craftAffixBonusMinor(400_000L, "EPIC", 2000, 500, 2));
        assertEquals(
                120_000L,
                TraderBuybackMath.craftAffixBonusMinor(400_000L, "LEGENDARY", 4000, 1200, 2));

        // Eligibility checks: WOODEN_* / STONE_* always excluded; below min-base-major excluded
        assertEquals(1_000L, TraderBuybackMath.minBaseMajorToMinor(10.0, 2));
        assertEquals(0L, TraderBuybackMath.minBaseMajorToMinor(-5.0, 2));
        assertEquals(0L, TraderBuybackMath.minBaseMajorToMinor(Double.NaN, 2));
        assertTrue(TraderBuybackMath.isExcludedAffixMaterial(Material.WOODEN_SHOVEL));
        assertTrue(TraderBuybackMath.isExcludedAffixMaterial(Material.WOODEN_PICKAXE));
        assertTrue(TraderBuybackMath.isExcludedAffixMaterial(Material.STONE_SHOVEL));
        assertTrue(TraderBuybackMath.isExcludedAffixMaterial(Material.STONE_PICKAXE));
        assertFalse(TraderBuybackMath.isExcludedAffixMaterial(Material.IRON_SHOVEL));
        assertFalse(TraderBuybackMath.isExcludedAffixMaterial(Material.DIAMOND_SHOVEL));
        assertFalse(TraderBuybackMath.isEligibleForAffixBonus(Material.WOODEN_SHOVEL, 500_000L, 0L));
        assertFalse(TraderBuybackMath.isEligibleForAffixBonus(Material.STONE_PICKAXE, 500_000L, 0L));
        assertFalse(TraderBuybackMath.isEligibleForAffixBonus(Material.COPPER_PICKAXE, 979L));
        assertFalse(TraderBuybackMath.isEligibleForAffixBonus(Material.BOW, 892L));
        assertFalse(TraderBuybackMath.isEligibleForAffixBonus(Material.FISHING_ROD, 652L));
        assertTrue(TraderBuybackMath.isEligibleForAffixBonus(Material.IRON_SHOVEL, 1_075L));
        assertTrue(TraderBuybackMath.isEligibleForAffixBonus(Material.COPPER_CHESTPLATE, 2_304L));
        assertEquals(
                0L,
                TraderBuybackMath.craftAffixBonusMinor(
                        Material.STONE_SHOVEL, 163L, "LEGENDARY", 4000, 1200, 1_000L, 2));
        assertEquals(
                0L,
                TraderBuybackMath.craftAffixBonusMinor(
                        Material.WOODEN_PICKAXE, 50_000L, "LEGENDARY", 4000, 1200, 0L, 2));
        assertEquals(
                0L,
                TraderBuybackMath.craftAffixBonusMinor(
                        Material.COPPER_PICKAXE, 979L, "LEGENDARY", 4000, 1200, 1_000L, 2));
        assertEquals(
                430L,
                TraderBuybackMath.craftAffixBonusMinor(
                        Material.IRON_SHOVEL, 1_075L, "LEGENDARY", 4000, 1200, 1_000L, 2));

        // Invalid / boundary inputs return 0L safely
        assertEquals(0L, TraderBuybackMath.craftAffixBonusMinor(0L, "RARE", 1000, 150, 2));
        assertEquals(0L, TraderBuybackMath.craftAffixBonusMinor(-100L, "RARE", 1000, 150, 2));
        assertEquals(0L, TraderBuybackMath.craftAffixBonusMinor(8_000L, null, 1000, 150, 2));
        assertEquals(0L, TraderBuybackMath.craftAffixBonusMinor(8_000L, "   ", 1000, 150, 2));
        assertEquals(0L, TraderBuybackMath.craftAffixBonusMinor(8_000L, "RARE", 0, 150, 2));
        assertEquals(0L, TraderBuybackMath.craftAffixBonusMinor(8_000L, "RARE", -500, 150, 2));
        assertEquals(0L, TraderBuybackMath.craftAffixBonusMinor(8_000L, "RARE", 1000, 150, -1));
        assertEquals(0L, TraderBuybackMath.craftAffixBonusMinor(8_000L, "RARE", 1000, 0, 2));

        // bps > 10_000 clamps to 10_000; capMajor < 0 means uncapped; Long.MAX_VALUE does not overflow
        assertEquals(8_000L, TraderBuybackMath.craftAffixBonusMinor(8_000L, "LEGENDARY", 25_000, -1, 2));
        assertEquals(
                120_000L,
                TraderBuybackMath.craftAffixBonusMinor(
                        Long.MAX_VALUE, "LEGENDARY", 4000, 1200, 2));
    }

    @Test
    void configYamlDefaultsAndCatalogGettersClampBoundsSafely() throws Exception {
        YamlConfiguration cfg;
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertNotNull(in, "config.yml resource");
            cfg =
                    YamlConfiguration.loadConfiguration(
                            new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        assertTrue(TraderCatalog.craftAffixBonusEnabled(cfg));
        assertEquals(10.0, TraderCatalog.craftAffixMinBaseMajor(cfg), 1e-9);
        assertEquals(1_000L, TraderCatalog.craftAffixMinBaseMinor(cfg, 2));
        assertEquals(0, TraderCatalog.craftAffixBonusBps(cfg, "COMMON"));
        assertEquals(400, TraderCatalog.craftAffixBonusBps(cfg, "UNCOMMON"));
        assertEquals(1000, TraderCatalog.craftAffixBonusBps(cfg, "RARE"));
        assertEquals(2000, TraderCatalog.craftAffixBonusBps(cfg, "EPIC"));
        assertEquals(4000, TraderCatalog.craftAffixBonusBps(cfg, "LEGENDARY"));
        assertEquals(0, TraderCatalog.craftAffixCapMajor(cfg, "COMMON"));
        assertEquals(40, TraderCatalog.craftAffixCapMajor(cfg, "UNCOMMON"));
        assertEquals(150, TraderCatalog.craftAffixCapMajor(cfg, "RARE"));
        assertEquals(500, TraderCatalog.craftAffixCapMajor(cfg, "EPIC"));
        assertEquals(1200, TraderCatalog.craftAffixCapMajor(cfg, "LEGENDARY"));

        // Missing config falls back to safe defaults
        assertTrue(TraderCatalog.craftAffixBonusEnabled(null));
        assertEquals(10.0, TraderCatalog.craftAffixMinBaseMajor(null), 1e-9);
        assertEquals(1_000L, TraderCatalog.craftAffixMinBaseMinor(null, 2));
        assertEquals(1000, TraderCatalog.craftAffixBonusBps(null, "rare"));
        assertEquals(500, TraderCatalog.craftAffixCapMajor(null, "epic"));
        assertEquals(0, TraderCatalog.craftAffixBonusBps(cfg, "UNKNOWN"));
        assertEquals(0, TraderCatalog.craftAffixCapMajor(cfg, null));

        // Out-of-bounds config values are clamped to [0..10_000] and >= 0
        YamlConfiguration extreme = new YamlConfiguration();
        extreme.set("craft-affix-bonus.enabled", false);
        extreme.set("craft-affix-bonus.min-base-major", -5.0);
        extreme.set("craft-affix-bonus.bps.RARE", -999);
        extreme.set("craft-affix-bonus.bps.LEGENDARY", 50_000);
        extreme.set("craft-affix-bonus.cap-major.EPIC", -25);
        assertFalse(TraderCatalog.craftAffixBonusEnabled(extreme));
        assertEquals(0.0, TraderCatalog.craftAffixMinBaseMajor(extreme), 1e-9);
        assertEquals(0, TraderCatalog.craftAffixBonusBps(extreme, "RARE"));
        assertEquals(10_000, TraderCatalog.craftAffixBonusBps(extreme, "LEGENDARY"));
        assertEquals(0, TraderCatalog.craftAffixCapMajor(extreme, "EPIC"));
    }

    @Test
    void craftLv5ExpectedSellReturnIsStrictlyBelowOracleBuyFloorZeroArbitrage() {
        // Craft Lv5 rarity weights from fugu-crafting: [40, 30, 18, 9, 6] (total = 103)
        String[] rarities = {"COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY"};
        int[] weights = {40, 30, 18, 9, 6};
        int totalWeight = 0;
        double weightedBpsSum = 0.0;
        for (int i = 0; i < rarities.length; i++) {
            totalWeight += weights[i];
            weightedBpsSum += weights[i] * TraderCatalog.craftAffixBonusBps(null, rarities[i]);
        }
        assertEquals(103, totalWeight);
        double expectedAffixFraction = weightedBpsSum / (totalWeight * 10_000.0);
        // E[affix] = 72_000 / 1_030_000 = 6.9903% < 10.0% and 0.96 * (1 + E[affix]) = 1.0271 < 1.058
        assertTrue(
                expectedAffixFraction < 0.10,
                "Craft Lv5 E[affix] " + expectedAffixFraction + " must stay strictly < 10%");
        assertTrue(
                0.96 * (1.0 + expectedAffixFraction) < 1.058,
                "Craft Lv5 1-step labor buyback 0.96*(1+E[affix]) must stay strictly < ores T4 1.058");
        double expectedSellReturnOfOracle = 0.80 * (1.0 + expectedAffixFraction);
        double oracleBuyFloorFraction = TraderHaggleRules.HARD_MIN_ORACLE_BUY_BPS / 10_000.0;
        assertEquals(0.92, oracleBuyFloorFraction, 1e-9);
        // Analytical worst-case (uncapped): 0.80 * (1 + 72_000 / 1_030_000) = 0.85592... < 0.92
        assertTrue(
                expectedSellReturnOfOracle < oracleBuyFloorFraction,
                "Craft Lv5 uncapped EV " + expectedSellReturnOfOracle + " must stay strictly < 0.92");
        assertTrue(0.80 * (1.0 + (weightedBpsSum / 1_000_000.0)) < oracleBuyFloorFraction);

        // Concrete capped evaluations across Oracle price tiers: EV strictly below 0.92 * Oracle
        long[] oraclePrices = {1_000L, 10_000L, 50_000L, 250_000L, 1_000_000L, 10_000_000L};
        long minBaseMinor = TraderCatalog.craftAffixMinBaseMinor(null, 2);
        for (long oracleMinor : oraclePrices) {
            long unitBase = TraderCatalog.sellMinor(oracleMinor, 8_000);
            double expectedSellMinor = 0.0;
            for (int i = 0; i < rarities.length; i++) {
                int bps = TraderCatalog.craftAffixBonusBps(null, rarities[i]);
                int cap = TraderCatalog.craftAffixCapMajor(null, rarities[i]);
                long bonus =
                        TraderBuybackMath.craftAffixBonusMinor(
                                Material.DIAMOND_SWORD,
                                unitBase,
                                rarities[i],
                                bps,
                                cap,
                                minBaseMinor,
                                2);
                expectedSellMinor += (weights[i] / (double) totalWeight) * (unitBase + bonus);
            }
            double finalExpectedSell = expectedSellMinor;
            double minBuyMinor = oracleMinor * oracleBuyFloorFraction;
            assertTrue(
                    finalExpectedSell < minBuyMinor,
                    () ->
                            "Arbitrage risk at oracle="
                                    + oracleMinor
                                    + " expectedSell="
                                    + finalExpectedSell
                                    + " minBuy="
                                    + minBuyMinor);
        }
    }

    @Test
    void rawMaterialCraftingBuybackArbitrageAndRerollEvAreStrictlyNegative() throws Exception {
        YamlConfiguration cfg;
        try (InputStream in = getClass().getResourceAsStream("/config.yml")) {
            assertNotNull(in, "config.yml resource");
            cfg =
                    YamlConfiguration.loadConfiguration(
                            new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        YamlConfiguration tradersYaml;
        try (InputStream in = getClass().getResourceAsStream("/traders.yml")) {
            assertNotNull(in, "traders.yml resource");
            tradersYaml =
                    YamlConfiguration.loadConfiguration(
                            new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        TraderProgression prog = TraderProgression.parse(tradersYaml.getConfigurationSection("progression"));
        double blocksMult = tradersYaml.getDouble("traders.blocks.price-multiplier");
        double oresMult = tradersYaml.getDouble("traders.ores.price-multiplier");
        double generalMult = tradersYaml.getDouble("traders.general.price-multiplier");
        assertEquals(1.10, blocksMult, 1e-9);
        assertEquals(1.15, oresMult, 1e-9);
        assertEquals(1.20, generalMult, 1e-9);

        Map<Material, Long> oracle = loadOracleBaseMinor();
        assertFalse(oracle.isEmpty());

        String[] rarities = {"COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY"};
        // Exact fugu-crafting rarity-weights interpolation across Craft Lv1..Lv5
        double[] lv1Weights = {60.0, 25.0, 10.0, 4.0, 1.0};
        double[] lv5Weights = {40.0, 30.0, 18.0, 9.0, 6.0};
        long minBaseMinor = TraderCatalog.craftAffixMinBaseMinor(cfg, 2);

        TraderHaggleRules.HaggleConfig haggleCfg = TraderHaggleRules.HaggleConfig.fromConfig(cfg);
        assertEquals(TraderHaggleRules.HARD_MIN_BASIC_ORACLE_BUY_BPS, haggleCfg.minBasicOracleBuyBps());

        // Parse actual TraderDefinition / TraderItem records from traders.yml so production item.basic()
        // and usesCraftMaterialOracleFloor(item) are exercised directly (including non-basic DIAMOND!).
        List<TraderDefinition> traders =
                TraderCatalog.parse(
                        tradersYaml.getConfigurationSection("traders"),
                        prog,
                        null,
                        java.util.logging.Logger.getLogger("CraftAffixTest"));
        record TraderMaterialRef(TraderDefinition def, TraderItem item) {}
        Map<Material, TraderMaterialRef> cheapestTraderByMat = new java.util.EnumMap<>(Material.class);
        for (TraderDefinition def : traders) {
            for (TraderItem item : def.items()) {
                if (item.isBag() || item.material() == null || item.priceMinor() != null) {
                    continue;
                }
                TraderMaterialRef prev = cheapestTraderByMat.get(item.material());
                if (prev == null || def.priceMultiplier() < prev.def().priceMultiplier()) {
                    cheapestTraderByMat.put(item.material(), new TraderMaterialRef(def, item));
                }
            }
        }

        // Verify non-basic DIAMOND & RAW_GOLD in traders.yml are covered by usesCraftMaterialOracleFloor
        // without altering item.basic() daily limits, while non-material non-basic gear stays on 0.92x.
        TraderMaterialRef diamondRef = cheapestTraderByMat.get(Material.DIAMOND);
        assertNotNull(diamondRef, "DIAMOND must exist in traders.yml");
        assertFalse(diamondRef.item().basic(), "DIAMOND keeps basic=false daily purchase limit");
        assertTrue(
                TraderCatalog.usesCraftMaterialOracleFloor(diamondRef.item()),
                "DIAMOND must enforce craft-material 1.06x Oracle floor");
        TraderMaterialRef rawGoldRef = cheapestTraderByMat.get(Material.RAW_GOLD);
        assertNotNull(rawGoldRef, "RAW_GOLD must exist in traders.yml");
        assertTrue(TraderCatalog.usesCraftMaterialOracleFloor(rawGoldRef.item()));
        TraderMaterialRef sampleNonBasicGear = cheapestTraderByMat.get(Material.IRON_SWORD);
        assertNotNull(sampleNonBasicGear, "IRON_SWORD must exist in traders.yml");
        assertFalse(sampleNonBasicGear.item().basic());
        assertFalse(TraderCatalog.usesCraftMaterialOracleFloor(sampleNonBasicGear.item()));

        // Verify actual production quote helper for DIAMOND vs non-material IRON_SWORD at T4 + 10% haggle
        long diamondBatchOracle = oracle.get(Material.DIAMOND) * diamondRef.item().amount();
        long diamondBaseBuy = (long) Math.ceil(diamondBatchOracle * diamondRef.def().priceMultiplier());
        long diamondMaxDisc =
                TraderCatalog.applyFixedPriceWithOracleEnchantFloor(
                        diamondBaseBuy,
                        diamondBatchOracle,
                        0L,
                        0L,
                        prog.discountBps(4),
                        haggleCfg.maxDiscountBps(),
                        haggleCfg.minOracleBuyBps(),
                        haggleCfg.minFixedBuyBps(),
                        TraderCatalog.usesCraftMaterialOracleFloor(diamondRef.item()),
                        haggleCfg.minBasicOracleBuyBps());
        assertEquals((long) Math.ceil(diamondBatchOracle * 1.06), diamondMaxDisc);
        long swordOracle = oracle.get(Material.IRON_SWORD) * sampleNonBasicGear.item().amount();
        long swordBaseBuy = (long) Math.ceil(swordOracle * sampleNonBasicGear.def().priceMultiplier());
        long swordMaxDisc =
                TraderCatalog.applyFixedPriceWithOracleEnchantFloor(
                        swordBaseBuy,
                        swordOracle,
                        0L,
                        0L,
                        prog.discountBps(4),
                        haggleCfg.maxDiscountBps(),
                        haggleCfg.minOracleBuyBps(),
                        haggleCfg.minFixedBuyBps(),
                        TraderCatalog.usesCraftMaterialOracleFloor(sampleNonBasicGear.item()),
                        haggleCfg.minBasicOracleBuyBps());
        long swordExpectedNoBasicFloor =
                TraderCatalog.applyFixedPriceWithOracleEnchantFloor(
                        swordBaseBuy,
                        swordOracle,
                        0L,
                        0L,
                        prog.discountBps(4),
                        haggleCfg.maxDiscountBps(),
                        haggleCfg.minOracleBuyBps(),
                        haggleCfg.minFixedBuyBps(),
                        false,
                        haggleCfg.minBasicOracleBuyBps());
        assertEquals(swordExpectedNoBasicFloor, swordMaxDisc);
        assertTrue(
                swordMaxDisc < (long) Math.ceil(swordOracle * 1.06),
                "non-material gear must NOT be raised to the 1.06x craft-material floor");

        record Ingredient(Material mat, double units) {}
        record CraftRecipe(Material mat, List<Ingredient> ingredients, boolean excludedFromAffix) {}
        // Exact raw-material ingredient counts matching GearKind.craftTarget():
        // 1 STICK = 0.50 OAK_PLANKS; 1 TRIPWIRE_HOOK (outputs 2) = 0.5 IRON_INGOT + 0.75 OAK_PLANKS.
        // CROSSBOW = 3 sticks (1.5 planks) + 1/2 tripwire_hook (0.75 planks + 0.5 iron) + 1 iron + 2 string
        //          = 2.25 OAK_PLANKS + 1.5 IRON_INGOT + 2.0 STRING.
        List<CraftRecipe> recipes =
                List.of(
                        // WOODEN_*, STONE_*, CROSSBOW (explicitly excluded from affix bonus)
                        new CraftRecipe(Material.STONE_SHOVEL, List.of(new Ingredient(Material.COBBLESTONE, 1.0), new Ingredient(Material.OAK_PLANKS, 1.0)), true),
                        new CraftRecipe(Material.STONE_SPEAR, List.of(new Ingredient(Material.COBBLESTONE, 1.0), new Ingredient(Material.OAK_PLANKS, 1.0)), true),
                        new CraftRecipe(Material.WOODEN_SHOVEL, List.of(new Ingredient(Material.OAK_PLANKS, 2.0)), true),
                        new CraftRecipe(Material.WOODEN_SPEAR, List.of(new Ingredient(Material.OAK_PLANKS, 2.0)), true),
                        new CraftRecipe(Material.WOODEN_SWORD, List.of(new Ingredient(Material.OAK_PLANKS, 2.5)), true),
                        new CraftRecipe(Material.WOODEN_HOE, List.of(new Ingredient(Material.OAK_PLANKS, 3.0)), true),
                        new CraftRecipe(Material.WOODEN_PICKAXE, List.of(new Ingredient(Material.OAK_PLANKS, 4.0)), true),
                        new CraftRecipe(Material.WOODEN_AXE, List.of(new Ingredient(Material.OAK_PLANKS, 4.0)), true),
                        new CraftRecipe(Material.STONE_SWORD, List.of(new Ingredient(Material.COBBLESTONE, 2.0), new Ingredient(Material.OAK_PLANKS, 0.5)), true),
                        new CraftRecipe(Material.STONE_HOE, List.of(new Ingredient(Material.COBBLESTONE, 2.0), new Ingredient(Material.OAK_PLANKS, 1.0)), true),
                        new CraftRecipe(Material.STONE_PICKAXE, List.of(new Ingredient(Material.COBBLESTONE, 3.0), new Ingredient(Material.OAK_PLANKS, 1.0)), true),
                        new CraftRecipe(Material.STONE_AXE, List.of(new Ingredient(Material.COBBLESTONE, 3.0), new Ingredient(Material.OAK_PLANKS, 1.0)), true),
                        new CraftRecipe(Material.CROSSBOW, List.of(new Ingredient(Material.OAK_PLANKS, 2.25), new Ingredient(Material.IRON_INGOT, 1.5), new Ingredient(Material.STRING, 2.0)), true),
                        // COPPER_*
                        new CraftRecipe(Material.COPPER_SHOVEL, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.COPPER_INGOT, 1.0)), false),
                        new CraftRecipe(Material.COPPER_SPEAR, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.COPPER_INGOT, 1.0)), false),
                        new CraftRecipe(Material.COPPER_SWORD, List.of(new Ingredient(Material.OAK_PLANKS, 0.5), new Ingredient(Material.COPPER_INGOT, 2.0)), false),
                        new CraftRecipe(Material.COPPER_HOE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.COPPER_INGOT, 2.0)), false),
                        new CraftRecipe(Material.COPPER_PICKAXE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.COPPER_INGOT, 3.0)), false),
                        new CraftRecipe(Material.COPPER_AXE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.COPPER_INGOT, 3.0)), false),
                        new CraftRecipe(Material.COPPER_BOOTS, List.of(new Ingredient(Material.COPPER_INGOT, 4.0)), false),
                        new CraftRecipe(Material.COPPER_HELMET, List.of(new Ingredient(Material.COPPER_INGOT, 5.0)), false),
                        new CraftRecipe(Material.COPPER_LEGGINGS, List.of(new Ingredient(Material.COPPER_INGOT, 7.0)), false),
                        new CraftRecipe(Material.COPPER_CHESTPLATE, List.of(new Ingredient(Material.COPPER_INGOT, 8.0)), false),
                        // IRON_*
                        new CraftRecipe(Material.IRON_SHOVEL, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.IRON_INGOT, 1.0)), false),
                        new CraftRecipe(Material.IRON_SPEAR, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.IRON_INGOT, 1.0)), false),
                        new CraftRecipe(Material.IRON_SWORD, List.of(new Ingredient(Material.OAK_PLANKS, 0.5), new Ingredient(Material.IRON_INGOT, 2.0)), false),
                        new CraftRecipe(Material.IRON_HOE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.IRON_INGOT, 2.0)), false),
                        new CraftRecipe(Material.IRON_PICKAXE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.IRON_INGOT, 3.0)), false),
                        new CraftRecipe(Material.IRON_AXE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.IRON_INGOT, 3.0)), false),
                        new CraftRecipe(Material.IRON_BOOTS, List.of(new Ingredient(Material.IRON_INGOT, 4.0)), false),
                        new CraftRecipe(Material.IRON_HELMET, List.of(new Ingredient(Material.IRON_INGOT, 5.0)), false),
                        new CraftRecipe(Material.IRON_LEGGINGS, List.of(new Ingredient(Material.IRON_INGOT, 7.0)), false),
                        new CraftRecipe(Material.IRON_CHESTPLATE, List.of(new Ingredient(Material.IRON_INGOT, 8.0)), false),
                        // GOLDEN_*
                        new CraftRecipe(Material.GOLDEN_SHOVEL, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.GOLD_INGOT, 1.0)), false),
                        new CraftRecipe(Material.GOLDEN_SPEAR, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.GOLD_INGOT, 1.0)), false),
                        new CraftRecipe(Material.GOLDEN_SWORD, List.of(new Ingredient(Material.OAK_PLANKS, 0.5), new Ingredient(Material.GOLD_INGOT, 2.0)), false),
                        new CraftRecipe(Material.GOLDEN_HOE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.GOLD_INGOT, 2.0)), false),
                        new CraftRecipe(Material.GOLDEN_PICKAXE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.GOLD_INGOT, 3.0)), false),
                        new CraftRecipe(Material.GOLDEN_AXE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.GOLD_INGOT, 3.0)), false),
                        new CraftRecipe(Material.GOLDEN_BOOTS, List.of(new Ingredient(Material.GOLD_INGOT, 4.0)), false),
                        new CraftRecipe(Material.GOLDEN_HELMET, List.of(new Ingredient(Material.GOLD_INGOT, 5.0)), false),
                        new CraftRecipe(Material.GOLDEN_LEGGINGS, List.of(new Ingredient(Material.GOLD_INGOT, 7.0)), false),
                        new CraftRecipe(Material.GOLDEN_CHESTPLATE, List.of(new Ingredient(Material.GOLD_INGOT, 8.0)), false),
                        // DIAMOND_*
                        new CraftRecipe(Material.DIAMOND_SHOVEL, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.DIAMOND, 1.0)), false),
                        new CraftRecipe(Material.DIAMOND_SPEAR, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.DIAMOND, 1.0)), false),
                        new CraftRecipe(Material.DIAMOND_SWORD, List.of(new Ingredient(Material.OAK_PLANKS, 0.5), new Ingredient(Material.DIAMOND, 2.0)), false),
                        new CraftRecipe(Material.DIAMOND_HOE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.DIAMOND, 2.0)), false),
                        new CraftRecipe(Material.DIAMOND_PICKAXE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.DIAMOND, 3.0)), false),
                        new CraftRecipe(Material.DIAMOND_AXE, List.of(new Ingredient(Material.OAK_PLANKS, 1.0), new Ingredient(Material.DIAMOND, 3.0)), false),
                        new CraftRecipe(Material.DIAMOND_BOOTS, List.of(new Ingredient(Material.DIAMOND, 4.0)), false),
                        new CraftRecipe(Material.DIAMOND_HELMET, List.of(new Ingredient(Material.DIAMOND, 5.0)), false),
                        new CraftRecipe(Material.DIAMOND_LEGGINGS, List.of(new Ingredient(Material.DIAMOND, 7.0)), false),
                        new CraftRecipe(Material.DIAMOND_CHESTPLATE, List.of(new Ingredient(Material.DIAMOND, 8.0)), false),
                        // LEATHER_* & BOW
                        new CraftRecipe(Material.LEATHER_BOOTS, List.of(new Ingredient(Material.LEATHER, 4.0)), false),
                        new CraftRecipe(Material.LEATHER_HELMET, List.of(new Ingredient(Material.LEATHER, 5.0)), false),
                        new CraftRecipe(Material.LEATHER_LEGGINGS, List.of(new Ingredient(Material.LEATHER, 7.0)), false),
                        new CraftRecipe(Material.LEATHER_CHESTPLATE, List.of(new Ingredient(Material.LEATHER, 8.0)), false),
                        new CraftRecipe(Material.BOW, List.of(new Ingredient(Material.OAK_PLANKS, 1.5), new Ingredient(Material.STRING, 3.0)), false));

        int[] haggleBpsLevels = {0, 200, 400, 600, 800, haggleCfg.maxDiscountBps()};

        for (CraftRecipe recipe : recipes) {
            Long oracleMinor = oracle.get(recipe.mat());
            assertNotNull(oracleMinor, "missing oracle price for " + recipe.mat());
            long baseSellMinor = TraderCatalog.sellMinor(oracleMinor, prog.sellRateBps());

            for (int craftLv = 1; craftLv <= 5; craftLv++) {
                double t = (craftLv - 1) / 4.0;
                double weightSum = 0.0;
                double expectedSellMinor = 0.0;
                for (int r = 0; r < rarities.length; r++) {
                    double w = lv1Weights[r] + (lv5Weights[r] - lv1Weights[r]) * t;
                    weightSum += w;
                    int bps = TraderCatalog.craftAffixBonusBps(cfg, rarities[r]);
                    int cap = TraderCatalog.craftAffixCapMajor(cfg, rarities[r]);
                    TraderSellService.SlotAppraisal app =
                            TraderSellService.appraiseBlackmarketNonBag(
                                    affixPdc(rarities[r], "attack=5"),
                                    recipe.mat(),
                                    false,
                                    true,
                                    false,
                                    false,
                                    oracleMinor,
                                    prog.sellRateBps(),
                                    new int[0],
                                    45,
                                    2000,
                                    2,
                                    true,
                                    bps,
                                    cap,
                                    minBaseMinor);
                    assertTrue(app.sellable());
                    if (recipe.excludedFromAffix()) {
                        assertEquals(
                                0L,
                                app.affixBonusMinor(),
                                () -> recipe.mat() + " must never receive craft-affix bonus");
                    }
                    expectedSellMinor += w * app.unitSellMinor();
                }
                expectedSellMinor /= weightSum;
                double finalExpectedSell = expectedSellMinor;
                int finalLv = craftLv;

                // Overall return must always stay strictly below 0.92 * Oracle
                assertTrue(
                        finalExpectedSell < oracleMinor * 0.92,
                        () ->
                                recipe.mat()
                                        + " Lv"
                                        + finalLv
                                        + " EV="
                                        + finalExpectedSell
                                        + " must be < 0.92*Oracle="
                                        + (oracleMinor * 0.92));

                // Check ALL Tier 0..4 x ALL Haggle 0%..10% using real traders.yml TraderItem + TraderCatalog quote math
                for (int tier = 0; tier <= 4; tier++) {
                    int tierBps = prog.discountBps(tier);
                    for (int haggleBps : haggleBpsLevels) {
                        double matCostMinor = 0.0;
                        for (Ingredient ing : recipe.ingredients()) {
                            TraderMaterialRef ref = cheapestTraderByMat.get(ing.mat());
                            assertNotNull(ref, "traders.yml missing ingredient " + ing.mat());
                            Long ingOracleUnit = oracle.get(ing.mat());
                            assertNotNull(ingOracleUnit, "oracle missing ingredient " + ing.mat());
                            int batchAmt = Math.max(1, ref.item().amount());
                            long batchOracle = Math.multiplyExact(ingOracleUnit, (long) batchAmt);
                            long baseBuy = Math.max(1L, (long) Math.ceil(batchOracle * ref.def().priceMultiplier()));
                            long finalBatchBuy =
                                    TraderCatalog.applyFixedPriceWithOracleEnchantFloor(
                                            baseBuy,
                                            batchOracle,
                                            0L,
                                            0L,
                                            tierBps,
                                            haggleBps,
                                            haggleCfg.minOracleBuyBps(),
                                            haggleCfg.minFixedBuyBps(),
                                            TraderCatalog.usesCraftMaterialOracleFloor(ref.item()),
                                            haggleCfg.minBasicOracleBuyBps());
                            matCostMinor += ((double) finalBatchBuy / batchAmt) * ing.units();
                        }
                        double finalMatCost = matCostMinor;
                        int finalTier = tier;
                        int finalHaggle = haggleBps;
                        if (recipe.excludedFromAffix()) {
                            assertEquals(
                                    (double) baseSellMinor,
                                    finalExpectedSell,
                                    1e-9,
                                    () -> recipe.mat() + " Lv" + finalLv + " must add 0 affix EV");
                            if (recipe.mat() == Material.CROSSBOW
                                    || recipe.mat() == Material.WOODEN_SHOVEL
                                    || recipe.mat() == Material.WOODEN_PICKAXE
                                    || recipe.mat() == Material.STONE_PICKAXE
                                    || (tier == 0 && haggleBps == 0)) {
                                assertTrue(
                                        finalExpectedSell < finalMatCost,
                                        () ->
                                                recipe.mat()
                                                        + " T" + finalTier
                                                        + " H" + finalHaggle
                                                        + " Lv" + finalLv
                                                        + " expectedSell=" + finalExpectedSell
                                                        + " >= matCost=" + finalMatCost);
                            }
                        } else {
                            assertTrue(
                                    finalExpectedSell < finalMatCost,
                                    () ->
                                            recipe.mat()
                                                    + " T" + finalTier
                                                    + " H" + finalHaggle
                                                    + " Lv" + finalLv
                                                    + " expectedSell=" + finalExpectedSell
                                                    + " >= matCost=" + finalMatCost);
                        }
                    }
                }
            }
        }

        // Reroll EV check: cheapest FULL reroll in fugu-crafting costs 500 coins (50_000 minor).
        // Even at Craft Lv5 on COMMON -> max possible expected bonus (all rarities capped) is strictly < 50_000 minor.
        long cheapestFullRerollMinor = 50_000L;
        long[] rerollTestBases = {
            TraderCatalog.sellMinor(oracle.get(Material.IRON_CHESTPLATE), prog.sellRateBps()),
            TraderCatalog.sellMinor(oracle.get(Material.GOLDEN_CHESTPLATE), prog.sellRateBps()),
            TraderCatalog.sellMinor(oracle.get(Material.DIAMOND_SHOVEL), prog.sellRateBps()),
            TraderCatalog.sellMinor(oracle.get(Material.DIAMOND_CHESTPLATE), prog.sellRateBps()),
            TraderCatalog.sellMinor(oracle.get(Material.NETHERITE_CHESTPLATE), prog.sellRateBps()),
            Long.MAX_VALUE
        };
        for (long unitBase : rerollTestBases) {
            double weightSum = 0.0;
            double expectedBonusMinor = 0.0;
            for (int r = 0; r < rarities.length; r++) {
                weightSum += lv5Weights[r];
                int bps = TraderCatalog.craftAffixBonusBps(cfg, rarities[r]);
                int cap = TraderCatalog.craftAffixCapMajor(cfg, rarities[r]);
                long bonus =
                        TraderBuybackMath.craftAffixBonusMinor(
                                Material.DIAMOND_CHESTPLATE,
                                unitBase,
                                rarities[r],
                                bps,
                                cap,
                                minBaseMinor,
                                2);
                expectedBonusMinor += lv5Weights[r] * bonus;
            }
            expectedBonusMinor /= weightSum;
            double rerollNetEv = expectedBonusMinor - cheapestFullRerollMinor;
            assertTrue(
                    rerollNetEv < 0.0,
                    "Reroll EV must be strictly negative at unitBase="
                            + unitBase
                            + " got expectedBonus="
                            + expectedBonusMinor);
        }
    }

    @Test
    void blackmarketCombinesBaseEnchantAndAffixAndBlocksAntiArbitrageCases() {
        long oracleMinor = 10_000L; // base sell at 80% = 8_000

        // 1. Clean EPIC craft-affix item (no enchant)
        PersistentDataContainerView epicPdc = affixPdc("epic", "attack=12");
        TraderSellService.SlotAppraisal epicOnly =
                TraderSellService.appraiseBlackmarketNonBag(
                        epicPdc, false, true, false, false, oracleMinor, 8_000, new int[0], 45, 2000, 2, true, 4000, 500);
        assertTrue(epicOnly.sellable());
        assertEquals(8_000L, epicOnly.baseMinor());
        assertEquals(0L, epicOnly.enchantBonusMinor());
        assertEquals(3_200L, epicOnly.affixBonusMinor());
        assertEquals("EPIC", epicOnly.affixRarity());
        assertEquals(11_200L, epicOnly.unitSellMinor());

        // 2. Clean EPIC craft-affix item WITH Sharpness 1 enchant (+4_500): both bonuses add cleanly
        TraderSellService.SlotAppraisal enchantAndAffix =
                TraderSellService.appraiseBlackmarketNonBag(
                        epicPdc, false, true, false, false, oracleMinor, 8_000, new int[] {1}, 45, 2000, 2, true, 4000, 500);
        assertTrue(enchantAndAffix.sellable());
        assertEquals(8_000L, enchantAndAffix.baseMinor());
        assertEquals(4_500L, enchantAndAffix.enchantBonusMinor());
        assertEquals(3_200L, enchantAndAffix.affixBonusMinor());
        assertEquals(15_700L, enchantAndAffix.unitSellMinor());

        // 3. fugu:trader_bought + LEGENDARY affix -> 0 affix bonus
        Map<NamespacedKey, Object> boughtMap = affixMap("legendary", "attack=20");
        boughtMap.put(TraderEnchantments.TRADER_BOUGHT, (byte) 1);
        TraderSellService.SlotAppraisal traderBought =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdcFromMap(boughtMap), false, true, false, false, oracleMinor, 8_000, new int[0], 45, 2000, 2, true, 7500, 1200);
        assertTrue(traderBought.sellable());
        assertEquals(8_000L, traderBought.unitSellMinor());
        assertEquals(0L, traderBought.affixBonusMinor());

        // 4. fugu:gacha_prize + LEGENDARY affix -> 0 affix bonus
        Map<NamespacedKey, Object> gachaMap = affixMap("legendary", "attack=20");
        gachaMap.put(TraderEnchantments.GACHA_PRIZE, (byte) 1);
        TraderSellService.SlotAppraisal gachaPrize =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdcFromMap(gachaMap), false, true, false, false, oracleMinor, 8_000, new int[0], 45, 2000, 2, true, 7500, 1200);
        assertTrue(gachaPrize.sellable());
        assertTrue(gachaPrize.gachaPrize());
        assertEquals(8_000L, gachaPrize.unitSellMinor());
        assertEquals(0L, gachaPrize.affixBonusMinor());

        // 5. VANISHING_CURSE + LEGENDARY affix -> sellable at base only, 0 affix bonus
        NamespacedKey vanishTrue =
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_vanishing_curse");
        Map<NamespacedKey, Object> vanishMap = affixMap("legendary", "attack=20");
        vanishMap.put(vanishTrue, 1);
        TraderSellService.SlotAppraisal vanishing =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdcFromMap(vanishMap), false, true, false, false, oracleMinor, 8_000, new int[0], 45, 2000, 2, true, 7500, 1200);
        assertTrue(vanishing.sellable());
        assertEquals(8_000L, vanishing.unitSellMinor());
        assertEquals(0L, vanishing.affixBonusMinor());

        // 6. BINDING_CURSE + LEGENDARY affix -> rejected both at preconditions and blackmarket appraisal
        NamespacedKey bindTrue =
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_binding_curse");
        Map<NamespacedKey, Object> bindMap = affixMap("legendary", "attack=20");
        bindMap.put(bindTrue, 1);
        ItemStack boundAffixed =
                new FakeItemStack(Material.DIAMOND_CHESTPLATE, 1, new FakeItemMeta(bindMap));
        TraderSellService.SlotAppraisal precondReject =
                TraderSellService.checkSellPreconditions(boundAffixed);
        assertNotNull(precondReject);
        assertFalse(precondReject.sellable());
        assertEquals(0L, precondReject.affixBonusMinor());
        assertEquals("束縛の呪い付きアイテムは売却できません", precondReject.rejectReason());

        TraderSellService.SlotAppraisal bmBindReject =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdcFromMap(bindMap), false, true, false, false, oracleMinor, 8_000, new int[0], 45, 2000, 2, true, 7500, 1200);
        assertFalse(bmBindReject.sellable());
        assertEquals(0L, bmBindReject.unitSellMinor());
        assertEquals(0L, bmBindReject.affixBonusMinor());

        // 7. affixEligible=false (disabled in config or vanilla-cursed stack) -> 0 affix bonus
        TraderSellService.SlotAppraisal disabled =
                TraderSellService.appraiseBlackmarketNonBag(
                        epicPdc, false, true, false, false, oracleMinor, 8_000, new int[0], 45, 2000, 2, false, 4000, 500);
        assertTrue(disabled.sellable());
        assertEquals(8_000L, disabled.unitSellMinor());
        assertEquals(0L, disabled.affixBonusMinor());

        // 8. Raid artifact with stray affix PDC -> exact artifact value, 0 affix bonus
        Map<NamespacedKey, Object> artifactWithAffix = affixMap("legendary", "attack=20");
        artifactWithAffix.put(TraderEnchantments.RAID_ARTIFACT_ID, "clockwork_heart");
        artifactWithAffix.put(TraderEnchantments.RAID_ARTIFACT_TIER, 3);
        artifactWithAffix.put(TraderEnchantments.RAID_ARTIFACT_VALUE_MINOR, 500_000L);
        TraderSellService.SlotAppraisal artifactApp =
                TraderSellService.appraiseBlackmarketNonBag(
                        pdcFromMap(artifactWithAffix), false, true, false, false, oracleMinor, 8_000, new int[0], 45, 2000, 2, true, 7500, 1200);
        assertTrue(artifactApp.sellable());
        assertEquals(500_000L, artifactApp.unitSellMinor());
        assertEquals(0L, artifactApp.affixBonusMinor());

        // 9. Legacy 11-arg overload preserves 0 affix bonus
        TraderSellService.SlotAppraisal legacy11 =
                TraderSellService.appraiseBlackmarketNonBag(
                        epicPdc, false, true, false, false, oracleMinor, 8_000, new int[0], 45, 2000, 2);
        assertTrue(legacy11.sellable());
        assertEquals(8_000L, legacy11.unitSellMinor());
        assertEquals(0L, legacy11.affixBonusMinor());

        // 9b. Excluded WOODEN_*/STONE_* and sub-threshold materials get 0 affix bonus even with LEGENDARY affix
        PersistentDataContainerView legendaryPdc = affixPdc("legendary", "attack=20");
        TraderSellService.SlotAppraisal woodShovel =
                TraderSellService.appraiseBlackmarketNonBag(
                        legendaryPdc,
                        Material.WOODEN_SHOVEL,
                        false,
                        true,
                        false,
                        false,
                        264L,
                        8_000,
                        new int[0],
                        45,
                        2000,
                        2,
                        true,
                        4000,
                        1200,
                        1_000L);
        assertTrue(woodShovel.sellable());
        assertEquals(211L, woodShovel.baseMinor());
        assertEquals(0L, woodShovel.affixBonusMinor());
        assertEquals(211L, woodShovel.unitSellMinor());

        TraderSellService.SlotAppraisal stoneShovelHighOracle =
                TraderSellService.appraiseBlackmarketNonBag(
                        legendaryPdc,
                        Material.STONE_SHOVEL,
                        false,
                        true,
                        false,
                        false,
                        50_000L,
                        8_000,
                        new int[0],
                        45,
                        2000,
                        2,
                        true,
                        4000,
                        1200,
                        1_000L);
        assertTrue(stoneShovelHighOracle.sellable());
        assertEquals(40_000L, stoneShovelHighOracle.baseMinor());
        assertEquals(0L, stoneShovelHighOracle.affixBonusMinor());
        assertEquals(40_000L, stoneShovelHighOracle.unitSellMinor());

        TraderSellService.SlotAppraisal copperPickBelowFloor =
                TraderSellService.appraiseBlackmarketNonBag(
                        legendaryPdc,
                        Material.COPPER_PICKAXE,
                        false,
                        true,
                        false,
                        false,
                        1_224L,
                        8_000,
                        new int[0],
                        45,
                        2000,
                        2,
                        true,
                        4000,
                        1200,
                        1_000L);
        assertTrue(copperPickBelowFloor.sellable());
        assertEquals(979L, copperPickBelowFloor.baseMinor());
        assertEquals(0L, copperPickBelowFloor.affixBonusMinor());
        assertEquals(979L, copperPickBelowFloor.unitSellMinor());

        // 10. Chat gold bonus segment formatting
        assertEquals(
                "（付加効果[エピック] +32.00）",
                TraderSellService.formatAffixBonusSegment(3_200L, "EPIC", "32.00"));
        assertEquals("", TraderSellService.formatAffixBonusSegment(0L, "EPIC", "0.00"));
    }

    @Test
    void shouldRecordVanillaSaleLogReturnsFalseForAllAffixedItems() {
        PersistentDataContainerView commonAffix = affixPdc("common", "durability=5");
        PersistentDataContainerView legendaryAffix = affixPdc("legendary", "attack=20");
        PersistentDataContainerView versionOnly =
                pdcFromMap(Map.of(TraderEnchantments.CRAFT_AFFIX_V, 1));
        PersistentDataContainerView plainPdc = pdcFromMap(Map.of());

        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, commonAffix));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, commonAffix, 0L, 0L));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, legendaryAffix));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, versionOnly));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, plainPdc, 0L, 1_600L));
        assertTrue(TraderSellService.shouldRecordVanillaSaleLog(false, plainPdc, 0L, 0L));

        ItemStack commonAffixSword =
                new FakeItemStack(
                        Material.IRON_SWORD, 1, new FakeItemMeta(affixMap("common", "attack=4")));
        ItemStack excludedWoodShovelLegendary =
                new FakeItemStack(
                        Material.WOODEN_SHOVEL, 1, new FakeItemMeta(affixMap("legendary", "mining=20")));
        ItemStack plainSword =
                new FakeItemStack(Material.IRON_SWORD, 1, new FakeItemMeta(Map.of()));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, commonAffixSword));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, commonAffixSword, 0L, 0L));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, excludedWoodShovelLegendary, 0L, 0L));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, plainSword, 0L, 500L));
        assertTrue(TraderSellService.shouldRecordVanillaSaleLog(false, plainSword, 0L, 0L));
    }

    @Test
    void nonBuybackAllTradersRejectAffixedItemsWithGuidanceMessage() {
        TraderDefinition garudo =
                new TraderDefinition(
                        "weapons",
                        "ガルド",
                        "武器屋",
                        "WEAPONSMITH",
                        "PLAINS",
                        "weapons",
                        1.25,
                        false,
                        false,
                        List.of(),
                        List.of(new TraderBuyback(Material.IRON_SWORD)),
                        List.of());
        TraderDefinition zan =
                new TraderDefinition(
                        "blackmarket",
                        "ザン",
                        "闇市",
                        "NITWIT",
                        "SWAMP",
                        "blackmarket",
                        1.30,
                        true,
                        false,
                        List.of(),
                        List.of(),
                        List.of());
        PersistentDataContainerView affixedPdc = affixPdc("rare", "attack=10");
        PersistentDataContainerView plainPdc = pdcFromMap(Map.of());

        Optional<TraderSellService.SlotAppraisal> rejected =
                TraderSellService.rejectNonBlackmarketAffix(garudo, affixedPdc);
        assertTrue(rejected.isPresent());
        assertFalse(rejected.get().sellable());
        assertEquals(0L, rejected.get().unitSellMinor());
        assertEquals(0L, rejected.get().affixBonusMinor());
        assertEquals("付加効果付き装備は闇市ザンで査定売却できます", rejected.get().rejectReason());
        assertEquals("RARE", rejected.get().affixRarity());

        assertTrue(TraderSellService.rejectNonBlackmarketAffix(garudo, plainPdc).isEmpty());
        assertTrue(TraderSellService.rejectNonBlackmarketAffix(zan, affixedPdc).isEmpty());
    }

    @Test
    void shopCompanionBridgeFingerprintDetectsAffixSwapAndSellEntryShowsSummaryAndTotalBonus() {
        ItemStack plainSword =
                new FakeItemStack(Material.DIAMOND_SWORD, 1, new FakeItemMeta(Map.of()));
        ItemStack rareSword =
                new FakeItemStack(
                        Material.DIAMOND_SWORD, 1, new FakeItemMeta(affixMap("rare", "attack=10")));
        ItemStack epicSameBody =
                new FakeItemStack(
                        Material.DIAMOND_SWORD, 1, new FakeItemMeta(affixMap("epic", "attack=10")));
        ItemStack epicDiffBody =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(affixMap("epic", "attack=15,crit=8")));
        ItemStack epicDiffBodyCopy =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(affixMap("epic", "attack=15,crit=8")));

        String fpPlain = ShopCompanionBridge.slotFingerprint(plainSword);
        String fpRare = ShopCompanionBridge.slotFingerprint(rareSword);
        String fpEpicSame = ShopCompanionBridge.slotFingerprint(epicSameBody);
        String fpEpicDiff = ShopCompanionBridge.slotFingerprint(epicDiffBody);
        String fpEpicDiffCopy = ShopCompanionBridge.slotFingerprint(epicDiffBodyCopy);

        assertNotEquals(fpPlain, fpRare);
        assertNotEquals(fpRare, fpEpicSame);
        assertNotEquals(fpEpicSame, fpEpicDiff);
        assertEquals(fpEpicDiff, fpEpicDiffCopy);

        // Existing 6-arg and 8-arg overloads remain backwards compatible
        assertEquals(
                ShopCompanionBridge.computeSlotFingerprint(
                        "DIAMOND_SWORD", Map.of(), false, false, false, 0L),
                ShopCompanionBridge.computeSlotFingerprint(
                        "DIAMOND_SWORD", Map.of(), false, false, false, 0L, "", ""));
        assertNotEquals(
                ShopCompanionBridge.computeSlotFingerprint(
                        "DIAMOND_SWORD", Map.of(), false, false, false, 0L, "", "", "", ""),
                ShopCompanionBridge.computeSlotFingerprint(
                        "DIAMOND_SWORD",
                        Map.of(),
                        false,
                        false,
                        false,
                        0L,
                        "",
                        "",
                        "EPIC",
                        "attack=15"));

        // Sell summary appends craft affix line after enchant lines
        NamespacedKey sharpTrue =
                new NamespacedKey(EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_sharpness");
        Map<NamespacedKey, Object> comboPdc = affixMap("epic", "attack=15,crit=8");
        comboPdc.put(sharpTrue, 5);
        ItemStack comboSword =
                new FakeItemStack(Material.DIAMOND_SWORD, 1, new FakeItemMeta(comboPdc));
        List<String> summary = ShopCompanionBridge.buildSellSummaryLines(comboSword);
        assertEquals(2, summary.size());
        assertTrue(summary.get(0).contains("Lv5"));
        assertEquals("付加効果[エピック]: 攻撃+15%, 会心+8%", summary.get(1));

        // SellEntry maps total bonus (enchant + affix) cleanly over unchanged FSH1 v1 wire format
        TraderSellService.SlotAppraisal appraisal =
                new TraderSellService.SlotAppraisal(
                        true, 21_300L, 8_000L, 10_100L, 5, false, false, "", 3_200L, "EPIC");
        SellEntry entry =
                ShopCompanionBridge.toSellEntry(
                        4, "業物の剣", "DIAMOND_SWORD", 1, appraisal, summary, false);
        assertEquals(21_300L, entry.unitSellMinor());
        assertEquals(8_000L, entry.baseMinor());
        assertEquals(13_300L, entry.enchantBonusMinor());
        assertEquals(summary, entry.enchantSummary());

        ShopSnapshot snap =
                new ShopSnapshot(
                        true,
                        "SELL",
                        "blackmarket",
                        "ザン",
                        "闇市",
                        "blackmarket",
                        0,
                        "顔見知り",
                        0,
                        20,
                        0,
                        0,
                        50,
                        0,
                        4,
                        false,
                        false,
                        "NEUTRAL",
                        "何を持ってきた？",
                        0L,
                        2,
                        "",
                        0,
                        1,
                        "",
                        List.of(),
                        List.of(),
                        List.of(entry),
                        DeliveryCard.EMPTY,
                        List.of());
        byte[] wire = ShopWireCodec.encodeSnapshotS2C(snap);
        assertEquals(ShopWireCodec.MAGIC_S2C, ByteBuffer.wrap(wire).getInt(0));
        assertEquals(1, wire[4]);
        String json =
                new String(
                        wire,
                        ShopWireCodec.HEADER_BYTES,
                        wire.length - ShopWireCodec.HEADER_BYTES,
                        StandardCharsets.UTF_8);
        assertTrue(json.contains("付加効果[エピック]: 攻撃+15%, 会心+8%"));
        assertTrue(json.contains("\"enchantBonusMinor\":13300"));
        assertTrue(json.contains("\"unitSellMinor\":21300"));
    }

    private static Map<Material, Long> loadOracleBaseMinor() throws Exception {
        List<Path> candidates =
                List.of(
                        Path.of("../fugu-core-paper/src/main/resources/prices/oracle-base.csv"),
                        Path.of("fugu-core-paper/src/main/resources/prices/oracle-base.csv"),
                        Path.of("../../fugu-core-paper/src/main/resources/prices/oracle-base.csv"));
        Path csv = null;
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                csv = p;
                break;
            }
        }
        assertNotNull(csv, "oracle-base.csv not found");
        Map<Material, Long> map = new HashMap<>();
        List<String> lines = Files.readAllLines(csv, StandardCharsets.UTF_8);
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] cols = line.split(",");
            if (cols.length < 2) {
                continue;
            }
            String id = cols[0].trim();
            String key = id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
            Material mat = Material.matchMaterial(key);
            if (mat == null || mat == Material.AIR) {
                continue;
            }
            double major = Double.parseDouble(cols[1].trim());
            map.put(mat, Math.max(1L, Math.round(major * 100.0)));
        }
        return map;
    }

    private static Map<NamespacedKey, Object> affixMap(String rarity, String body) {
        Map<NamespacedKey, Object> map = new LinkedHashMap<>();
        map.put(TraderEnchantments.CRAFT_AFFIX_V, 1);
        map.put(TraderEnchantments.CRAFT_AFFIX_RARITY, rarity);
        map.put(TraderEnchantments.CRAFT_AFFIX_BODY, body);
        return map;
    }

    private static PersistentDataContainerView affixPdc(String rarity, String body) {
        return pdcFromMap(affixMap(rarity, body));
    }

    private static PersistentDataContainerView pdcFromMap(Map<NamespacedKey, Object> store) {
        return pdcProxy(new LinkedHashMap<>(store));
    }

    private static PersistentDataContainer pdcProxy(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2
                                        && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("Type mismatch");
                                }
                                return val;
                            }
                            if ("set".equals(name) && args != null && args.length >= 3) {
                                store.put((NamespacedKey) args[0], args[2]);
                                return null;
                            }
                            if ("remove".equals(name) && args != null && args.length >= 1) {
                                store.remove((NamespacedKey) args[0]);
                                return null;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            throw new UnsupportedOperationException(name);
                        });
    }

    private static final class FakeItemStack extends ItemStack {
        private final Material type;
        private int amount;
        private FakeItemMeta meta;

        FakeItemStack(Material type, int amount, FakeItemMeta meta) {
            this.type = type;
            this.amount = amount;
            this.meta = meta == null ? null : meta.copy();
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public boolean isEmpty() {
            return amount <= 0;
        }

        @Override
        public int getMaxStackSize() {
            return 1;
        }

        @Override
        public boolean hasItemMeta() {
            return meta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta == null ? null : meta.asProxy();
        }

        @Override
        public boolean setItemMeta(ItemMeta itemMeta) {
            if (itemMeta == null) {
                this.meta = null;
            }
            return true;
        }

        @Override
        public boolean isSimilar(ItemStack stack) {
            if (this == stack) {
                return true;
            }
            if (!(stack instanceof FakeItemStack other) || this.type != other.type) {
                return false;
            }
            if (this.meta == null && other.meta == null) {
                return true;
            }
            if (this.meta == null || other.meta == null) {
                return false;
            }
            return Objects.equals(this.meta.pdc, other.meta.pdc);
        }

        @Override
        public ItemStack clone() {
            return new FakeItemStack(type, amount, meta);
        }
    }

    private static final class FakeItemMeta {
        final Component displayName;
        final List<Component> lore;
        final Set<ItemFlag> flags;
        final Map<NamespacedKey, Object> pdc;

        FakeItemMeta(Map<NamespacedKey, Object> pdc) {
            this(null, List.of(), EnumSet.noneOf(ItemFlag.class), pdc);
        }

        FakeItemMeta(
                Component displayName,
                List<Component> lore,
                Set<ItemFlag> flags,
                Map<NamespacedKey, Object> pdc) {
            this.displayName = displayName;
            this.lore = lore == null ? new ArrayList<>() : new ArrayList<>(lore);
            this.flags = flags == null ? EnumSet.noneOf(ItemFlag.class) : EnumSet.copyOf(flags);
            this.pdc = pdc == null ? new LinkedHashMap<>() : new LinkedHashMap<>(pdc);
        }

        FakeItemMeta copy() {
            return new FakeItemMeta(displayName, lore, flags, pdc);
        }

        ItemMeta asProxy() {
            PersistentDataContainer pdcProxy = pdcProxy(pdc);
            return (ItemMeta)
                    Proxy.newProxyInstance(
                            ItemMeta.class.getClassLoader(),
                            new Class<?>[] {ItemMeta.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "hasDisplayName", "hasCustomName" ->
                                                displayName != null;
                                        case "displayName", "customName" -> displayName;
                                        case "hasLore" -> lore != null && !lore.isEmpty();
                                        case "lore" -> List.copyOf(lore);
                                        case "getEnchants" -> Map.of();
                                        case "getItemFlags" -> Set.copyOf(flags);
                                        case "getPersistentDataContainer" -> pdcProxy;
                                        default -> throw new UnsupportedOperationException(
                                                method.getName());
                                    });
        }
    }
}
