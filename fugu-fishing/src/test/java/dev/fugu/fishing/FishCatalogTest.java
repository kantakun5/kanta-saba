package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class FishCatalogTest {
    private static final Set<Material> VANILLA_FISH_MATERIALS =
            EnumSet.of(
                    Material.COD,
                    Material.SALMON,
                    Material.TROPICAL_FISH,
                    Material.PUFFERFISH);

    @Test
    void catalogHasExactly56UniqueSpeciesWithValidMaterialsAndRarityBreakdown() {
        assertEquals(56, FishCatalog.TOTAL_SPECIES);
        assertEquals(56, FishCatalog.all().size());
        assertEquals(18, FishCatalog.byRarity(FishRarity.COMMON).size());
        assertEquals(15, FishCatalog.byRarity(FishRarity.UNCOMMON).size());
        assertEquals(11, FishCatalog.byRarity(FishRarity.RARE).size());
        assertEquals(9, FishCatalog.byRarity(FishRarity.EPIC).size());
        assertEquals(3, FishCatalog.byRarity(FishRarity.LEGENDARY).size());

        Set<String> ids = new HashSet<>();
        for (FishSpecies species : FishCatalog.all()) {
            assertTrue(ids.add(species.id()), "duplicate id: " + species.id());
            assertFalse(species.jaName().isBlank());
            assertTrue(
                    VANILLA_FISH_MATERIALS.contains(species.material()),
                    "non-fish material on " + species.id() + ": " + species.material());
            assertTrue(species.minCm() > 0 && species.minCm() < species.maxCm());
            assertTrue(species.densityFactor() >= 0.6 && species.densityFactor() <= 1.4);
            assertTrue(species.basePriceCoins() > 0);
        }
    }

    @Test
    void exactlyThirtySpeciesHaveCustomFriendTexturesWithExpectedItemModels() {
        Set<String> expectedCustomIds =
                Set.of(
                        "funa", "aji", "namazu", "piranha", "madai", "unagi", "kuromaguro", "itou",
                        "chochin_anko",
                        "fish_bone", "shouyu_sashi", "kingyo", "guppy", "mizukurage", "demekin",
                        "suzuki", "akagani", "nyuudou_kajika", "ise_ebi", "nishikigoi",
                        "ecchi_gani", "kajiki", "robofish", "omaewo_kesu_houhou",
                        "hoojirozame", "uo_wara", "mirabo_ankou", "gyaku_ningyo", "kanta_fish",
                        "gold_kanta_fish");
        assertEquals(30, expectedCustomIds.size());

        Set<String> customIds = new HashSet<>();
        for (FishSpecies species : FishCatalog.all()) {
            if (species.hasCustomTexture()) {
                customIds.add(species.id());
                assertEquals(
                        new NamespacedKey("fugu_fishing", "fish_" + species.id()),
                        species.itemModelKey(),
                        "itemModelKey for " + species.id());
            } else {
                assertNull(species.itemModelKey(), "non-custom species must have no item model: " + species.id());
            }
        }
        assertEquals(expectedCustomIds, customIds);
    }

    @Test
    void newSpecies21ArePresentWithConfirmedRarityPriceAndMaterial() {
        record Expected(FishRarity rarity, Material material, long priceCoins, double minCm, double maxCm) {}
        Map<String, Expected> expected =
                Map.ofEntries(
                        Map.entry("fish_bone", new Expected(FishRarity.COMMON, Material.COD, 25L, 12, 30)),
                        Map.entry("shouyu_sashi", new Expected(FishRarity.COMMON, Material.COD, 40L, 8, 16)),
                        Map.entry("kingyo", new Expected(FishRarity.COMMON, Material.TROPICAL_FISH, 70L, 12, 28)),
                        Map.entry("guppy", new Expected(FishRarity.COMMON, Material.TROPICAL_FISH, 75L, 8, 20)),
                        Map.entry("mizukurage", new Expected(FishRarity.COMMON, Material.TROPICAL_FISH, 80L, 15, 45)),
                        Map.entry("demekin", new Expected(FishRarity.COMMON, Material.TROPICAL_FISH, 85L, 12, 28)),
                        Map.entry("suzuki", new Expected(FishRarity.UNCOMMON, Material.COD, 210L, 40, 85)),
                        Map.entry("akagani", new Expected(FishRarity.UNCOMMON, Material.SALMON, 240L, 20, 50)),
                        Map.entry("nyuudou_kajika", new Expected(FishRarity.UNCOMMON, Material.PUFFERFISH, 260L, 30, 65)),
                        Map.entry("ise_ebi", new Expected(FishRarity.UNCOMMON, Material.SALMON, 290L, 25, 55)),
                        Map.entry("nishikigoi", new Expected(FishRarity.UNCOMMON, Material.TROPICAL_FISH, 300L, 40, 88)),
                        Map.entry("ecchi_gani", new Expected(FishRarity.RARE, Material.SALMON, 680L, 28, 62)),
                        Map.entry("kajiki", new Expected(FishRarity.RARE, Material.SALMON, 780L, 110, 210)),
                        Map.entry("robofish", new Expected(FishRarity.RARE, Material.COD, 820L, 45, 105)),
                        Map.entry("omaewo_kesu_houhou", new Expected(FishRarity.RARE, Material.TROPICAL_FISH, 880L, 80, 160)),
                        Map.entry("hoojirozame", new Expected(FishRarity.EPIC, Material.COD, 2050L, 150, 290)),
                        Map.entry("uo_wara", new Expected(FishRarity.EPIC, Material.TROPICAL_FISH, 2100L, 35, 80)),
                        Map.entry("mirabo_ankou", new Expected(FishRarity.EPIC, Material.PUFFERFISH, 2200L, 75, 165)),
                        Map.entry("gyaku_ningyo", new Expected(FishRarity.EPIC, Material.SALMON, 2350L, 110, 200)),
                        Map.entry("kanta_fish", new Expected(FishRarity.EPIC, Material.TROPICAL_FISH, 2500L, 85, 180)),
                        Map.entry("gold_kanta_fish", new Expected(FishRarity.LEGENDARY, Material.PUFFERFISH, 7777L, 180, 380)));
        assertEquals(21, expected.size());
        for (Map.Entry<String, Expected> entry : expected.entrySet()) {
            FishSpecies species = FishCatalog.find(entry.getKey()).orElseThrow();
            assertEquals(entry.getValue().rarity(), species.rarity(), entry.getKey());
            assertEquals(entry.getValue().material(), species.material(), entry.getKey());
            assertEquals(entry.getValue().priceCoins(), species.basePriceCoins(), entry.getKey());
            assertEquals(entry.getValue().minCm(), species.minCm(), 1e-9, entry.getKey());
            assertEquals(entry.getValue().maxCm(), species.maxCm(), 1e-9, entry.getKey());
            assertTrue(species.hasCustomTexture(), entry.getKey());
        }

        assertEquals("しょう油差し", FishCatalog.find("shouyu_sashi").orElseThrow().jaName());
        assertEquals("うお(笑)", FishCatalog.find("uo_wara").orElseThrow().jaName());
        assertEquals("カジキ", FishCatalog.find("kajiki").orElseThrow().jaName());
        assertEquals("Q:お前を消す方法", FishCatalog.find("omaewo_kesu_houhou").orElseThrow().jaName());
        assertTrue(FishCatalog.find("kajiki").orElseThrow().deepSea());
        assertTrue(FishCatalog.find("nyuudou_kajika").orElseThrow().deepSea());
        assertTrue(FishCatalog.find("hoojirozame").orElseThrow().deepSea());
        assertTrue(FishCatalog.find("mirabo_ankou").orElseThrow().deepSea());
        assertFalse(FishCatalog.find("gold_kanta_fish").orElseThrow().deepSea());
    }

    @Test
    void goldKantaFishHasEndAndNightRainOceanRiverSpawnRules() {
        FishSpecies gold = FishCatalog.find("gold_kanta_fish").orElseThrow();
        assertEquals(2, gold.spawnRules().size());
        assertEquals(Set.of(FishHabitat.END_WATER), gold.spawnRules().get(0).habitats());
        assertEquals(TimeWindow.ANY, gold.spawnRules().get(0).timeWindow());
        assertEquals(WeatherReq.ANY, gold.spawnRules().get(0).weatherReq());
        assertEquals(
                Set.of(FishHabitat.OCEAN, FishHabitat.RIVER), gold.spawnRules().get(1).habitats());
        assertEquals(TimeWindow.NIGHT, gold.spawnRules().get(1).timeWindow());
        assertEquals(WeatherReq.RAIN, gold.spawnRules().get(1).weatherReq());
        assertTrue(gold.matches(FishHabitat.END_WATER, 6_000L, false, false));
        assertTrue(gold.matches(FishHabitat.OCEAN, 18_000L, true, false));
        assertTrue(gold.matches(FishHabitat.RIVER, 18_000L, false, true));
        assertFalse(gold.matches(FishHabitat.OCEAN, 6_000L, false, false));
        assertFalse(gold.matches(FishHabitat.OCEAN, 18_000L, false, false));
    }

    @Test
    void multiRuleTimeAndWeatherHintsAreBuiltFromEachSpawnRule() {
        FishSpecies whale = FishCatalog.find("starlight_whale").orElseThrow();
        assertEquals("エンド水辺 常時 / 海・冷たい海 夜・雨天", whale.timeAndWeatherHintJa());

        FishSpecies gold = FishCatalog.find("gold_kanta_fish").orElseThrow();
        assertEquals("エンド水辺 常時 / 川・水辺・海 夜・雨天", gold.timeAndWeatherHintJa());

        // Single-rule hints remain unchanged.
        assertEquals("常時", FishCatalog.find("funa").orElseThrow().timeAndWeatherHintJa());
        assertEquals("夜", FishCatalog.find("namazu").orElseThrow().timeAndWeatherHintJa());
        assertEquals("雨天", FishCatalog.find("golden_koi").orElseThrow().timeAndWeatherHintJa());
        assertEquals(
                "夜・雨天", FishCatalog.find("golden_fugu_king").orElseThrow().timeAndWeatherHintJa());
    }

    @Test
    void dexMilestonesHaveSixStagesUpTo56Species() {
        Map<Integer, Long> expected =
                Map.of(10, 2_000L, 20, 5_000L, 30, 12_000L, 35, 30_000L, 45, 40_000L, 56, 60_000L);
        assertEquals(expected, FishingConfig.defaultMilestones());
        FishingConfig config = FishingConfig.defaults();
        assertEquals(expected, config.milestones());
        assertEquals(40_000L, config.milestoneRewardCoins(45));
        assertEquals(60_000L, config.milestoneRewardCoins(56));
        assertEquals(FishingConfig.COMPLETE_TITLE_JA, config.milestoneTitle(56));
        assertEquals("", config.milestoneTitle(45));
        assertEquals("", config.milestoneTitle(35));
    }

    @Test
    void legacyFourKeyDexMilestonesAreMergedWithDefaultsPreservingCustomValues() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("dex-milestones.10", 3_000L);
        yaml.set("dex-milestones.20", 6_000L);
        yaml.set("dex-milestones.30", 12_000L);
        yaml.set("dex-milestones.35", 25_000L);

        FishingConfig config = FishingConfig.fromConfig(yaml);

        assertEquals(3_000L, config.milestoneRewardCoins(10));
        assertEquals(6_000L, config.milestoneRewardCoins(20));
        assertEquals(12_000L, config.milestoneRewardCoins(30));
        assertEquals(25_000L, config.milestoneRewardCoins(35));
        assertEquals(40_000L, config.milestoneRewardCoins(45));
        assertEquals(60_000L, config.milestoneRewardCoins(56));
        assertNotNull(config.milestoneTitle(56));
        assertEquals(FishingConfig.COMPLETE_TITLE_JA, config.milestoneTitle(56));
    }

    @Test
    void customTexturePngFilesMatchCatalogCustomTextureIdsWhenResourcepackIsPresent()
            throws IOException {
        Path[] candidates = {
            Path.of("../distribution/resourcepack/fugu-fishing/assets/fugu_fishing/textures/item"),
            Path.of("distribution/resourcepack/fugu-fishing/assets/fugu_fishing/textures/item")
        };
        Path textureDir = null;
        for (Path candidate : candidates) {
            if (Files.isDirectory(candidate)) {
                textureDir = candidate;
                break;
            }
        }
        Assumptions.assumeTrue(
                textureDir != null, "fugu-fishing resourcepack textures directory not found");

        Set<String> pngIds = new HashSet<>();
        try (Stream<Path> stream = Files.list(textureDir)) {
            stream.forEach(
                    path -> {
                        String name = path.getFileName().toString();
                        if (name.startsWith("fish_") && name.endsWith(".png")) {
                            pngIds.add(name.substring("fish_".length(), name.length() - ".png".length()));
                        }
                    });
        }

        Set<String> customIds = new HashSet<>();
        for (FishSpecies species : FishCatalog.all()) {
            if (species.hasCustomTexture()) {
                customIds.add(species.id());
            }
        }

        assertEquals(30, customIds.size());
        assertEquals(customIds, pngIds);
    }

    @Test
    void habitatResolverHandlesDimensionsCavesAndBiomes() {
        assertEquals(
                FishHabitat.NETHER_LAVA,
                FishHabitat.resolve(World.Environment.NETHER, "nether_wastes", 32, 0));
        assertEquals(
                FishHabitat.END_WATER,
                FishHabitat.resolve(World.Environment.THE_END, "the_end", 64, 15));
        assertEquals(
                FishHabitat.CAVE,
                FishHabitat.resolve(World.Environment.NORMAL, "plains", 40, 2));
        assertEquals(
                FishHabitat.CAVE,
                FishHabitat.resolve(World.Environment.NORMAL, "minecraft:lush_caves", 70, 15));
        assertEquals(
                FishHabitat.WARM_OCEAN,
                FishHabitat.resolve(World.Environment.NORMAL, "minecraft:lukewarm_ocean", 62, 15));
        assertEquals(
                FishHabitat.COLD_OCEAN,
                FishHabitat.resolve(World.Environment.NORMAL, "frozen_ocean", 62, 15));
        assertEquals(
                FishHabitat.SWAMP,
                FishHabitat.resolve(World.Environment.NORMAL, "mangrove_swamp", 62, 15));
        assertEquals(
                FishHabitat.JUNGLE,
                FishHabitat.resolve(World.Environment.NORMAL, "bamboo_jungle", 62, 15));
        assertEquals(
                FishHabitat.FROZEN,
                FishHabitat.resolve(World.Environment.NORMAL, "frozen_river", 62, 15));
        assertEquals(
                FishHabitat.OCEAN,
                FishHabitat.resolve(World.Environment.NORMAL, "deep_ocean", 62, 15));
        assertEquals(
                FishHabitat.RIVER,
                FishHabitat.resolve(World.Environment.NORMAL, "plains", 64, 15));
    }

    @Test
    void luckOfTheSeaCapsAt2048LevelCeiling() {
        assertEquals(0.0, FishCatalog.luckRareBoostPct(-10), 1e-9);
        assertEquals(0.0, FishCatalog.luckMinSizeFloorBoost(-10), 1e-9);
        assertEquals(5.0, FishCatalog.luckRareBoostPct(2048), 1e-9);
        assertEquals(0.10, FishCatalog.luckMinSizeFloorBoost(2048), 1e-9);
        assertEquals(5.0, FishCatalog.luckRareBoostPct(5000), 1e-9);
        assertEquals(0.10, FishCatalog.luckMinSizeFloorBoost(5000), 1e-9);
        assertEquals(2048, FishCatalog.clampLuckLevel(9999));
        assertEquals(500, FishCatalog.clampLuckLevel(999, 500));
        assertEquals(5.0, FishCatalog.luckRareBoostPct(500, 500), 1e-9);
        assertEquals(0.0, FishCatalog.luckRareBoostPct(100, 0), 1e-9);

        FishSpecies whale = FishCatalog.find("starlight_whale").orElseThrow();
        assertEquals(630.0, FishCommand.clampAdminSizeCm(whale, 630.0), 1e-9);
        assertEquals(240.0, FishCommand.clampAdminSizeCm(whale, -50.0), 1e-9);
        assertEquals(652.5, FishCommand.clampAdminSizeCm(whale, 9999.0), 1e-9);
        assertEquals(null, FishCommand.parseFiniteDoubleOrNull("NaN"));
        assertEquals(null, FishCommand.parseFiniteDoubleOrNull("abc"));
        assertEquals(315.0, FishCommand.parseFiniteDoubleOrNull("315"));
    }

    @Test
    void rarityWeightsShiftCorrectlyForLuckBaitsAndNabura() {
        FishCatalog.RarityWeights base =
                FishCatalog.computeRarityWeights(FishHabitat.OCEAN, 0, null, false);
        assertEquals(52.0, base.commonPct(), 1e-9);
        assertEquals(27.0, base.uncommonPct(), 1e-9);
        assertEquals(14.0, base.rarePct(), 1e-9);
        assertEquals(5.5, base.epicPct(), 1e-9);
        assertEquals(1.5, base.legendaryPct(), 1e-9);

        FishCatalog.RarityWeights magmaInOcean =
                FishCatalog.computeRarityWeights(FishHabitat.OCEAN, 0, BaitType.MAGMA_BAIT, false);
        assertEquals(base.rarePct(), magmaInOcean.rarePct(), 1e-9);

        FishCatalog.RarityWeights magmaInNether =
                FishCatalog.computeRarityWeights(
                        FishHabitat.NETHER_LAVA, 2048, BaitType.MAGMA_BAIT, true);
        double expectedShift = 5.0 + 10.0 + 8.0;
        assertEquals(52.0 - expectedShift, magmaInNether.commonPct(), 1e-9);
        assertEquals(
                100.0,
                magmaInNether.commonPct()
                        + magmaInNether.uncommonPct()
                        + magmaInNether.rarePct()
                        + magmaInNether.epicPct()
                        + magmaInNether.legendaryPct(),
                1e-9);

        FishCatalog.RarityWeights chum =
                FishCatalog.computeRarityWeights(FishHabitat.OCEAN, 0, BaitType.GOLDEN_CHUM, false);
        assertEquals(2.5, chum.legendaryPct(), 1e-9);
        assertEquals(51.0, chum.commonPct(), 1e-9);
    }

    @Test
    void netherLavaRollsExclusivelyFromNetherSpecies() {
        Random rng = new Random(42L);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 400; i++) {
            FishCatalog.RolledFish caught =
                    FishCatalog.rollCatch(
                            FishHabitat.NETHER_LAVA,
                            18_000L,
                            false,
                            false,
                            2048,
                            BaitType.MAGMA_BAIT,
                            true,
                            rng);
            assertNotNull(caught);
            assertTrue(caught.species().matchesHabitat(FishHabitat.NETHER_LAVA));
            seen.add(caught.species().id());
        }
        assertTrue(seen.contains("magma_medaka"));
        assertTrue(seen.contains("lava_utsubo_king"));
    }

    @Test
    void endWaterUsesEndSpeciesForRarePlusAndCleanlyFallsBackForCommonUncommon() {
        assertEquals(
                Set.of("ender_ray"),
                Set.copyOf(
                        FishCatalog.resolveCandidates(
                                        FishHabitat.END_WATER, FishRarity.RARE, 6000L, false, false)
                                .stream()
                                .map(FishSpecies::id)
                                .toList()));
        assertEquals(
                Set.of("chorus_coelacanth"),
                Set.copyOf(
                        FishCatalog.resolveCandidates(
                                        FishHabitat.END_WATER, FishRarity.EPIC, 6000L, false, false)
                                .stream()
                                .map(FishSpecies::id)
                                .toList()));
        assertEquals(
                Set.of("starlight_whale", "gold_kanta_fish"),
                Set.copyOf(
                        FishCatalog.resolveCandidates(
                                        FishHabitat.END_WATER, FishRarity.LEGENDARY, 6000L, false, false)
                                .stream()
                                .map(FishSpecies::id)
                                .toList()));

        Random rng = new Random(99L);
        Set<FishRarity> rarities = new HashSet<>();
        for (int i = 0; i < 400; i++) {
            FishCatalog.RolledFish caught =
                    FishCatalog.rollCatch(
                            FishHabitat.END_WATER, 6000L, false, false, 0, null, false, rng);
            assertNotNull(caught);
            assertFalse(caught.species().matchesHabitat(FishHabitat.NETHER_LAVA));
            rarities.add(caught.species().rarity());
        }
        assertTrue(rarities.contains(FishRarity.COMMON));
        assertTrue(rarities.contains(FishRarity.UNCOMMON));
    }

    @Test
    void rollCatchNeverFailsInAnyHabitatTimeOrWeather() {
        Random rng = new Random(12345L);
        long[] times = {3_000L, 12_500L, 18_000L, 23_000L};
        for (FishHabitat habitat : FishHabitat.values()) {
            for (long t : times) {
                for (boolean storm : new boolean[] {false, true}) {
                    FishCatalog.RolledFish caught =
                            FishCatalog.rollCatch(habitat, t, storm, storm, 100, BaitType.WORM, false, rng);
                    assertNotNull(caught);
                    assertTrue(caught.sizeCm() >= caught.species().minCm());
                    assertTrue(caught.sizeCm() <= caught.species().absoluteMaxCm());
                    assertTrue(caught.weightKg() >= 0.01);
                    assertTrue(caught.sellCoins() >= 1L);
                }
            }
        }
    }

    @Test
    void sellCoinsAndMinigameBonusFollowPricingFormula() {
        FishSpecies whale = FishCatalog.find("starlight_whale").orElseThrow();
        // mid = (240 + 450) / 2 = 345
        assertEquals(8500L, FishCatalog.calculateSellCoins(whale, 345.0, false));
        // Clamped low at 0.70x -> 8500 * 0.70 = 5950
        assertEquals(5950L, FishCatalog.calculateSellCoins(whale, 100.0, false));
        // Clamped high at 1.80x with minigame 1.30x -> 8500 * 1.80 * 1.30 = 19890
        assertEquals(19_890L, FishCatalog.calculateSellCoins(whale, 900.0, true));
    }

    @Test
    void goldenChumRaisesAverageFishSize() {
        FishSpecies kuromaguro = FishCatalog.find("kuromaguro").orElseThrow();
        Random rngNormal = new Random(777L);
        Random rngChum = new Random(777L);
        double sumNormal = 0.0;
        double sumChum = 0.0;
        int n = 200;
        for (int i = 0; i < n; i++) {
            sumNormal += FishCatalog.rollSizeCm(kuromaguro, 0, null, rngNormal);
            sumChum += FishCatalog.rollSizeCm(kuromaguro, 0, BaitType.GOLDEN_CHUM, rngChum);
        }
        assertTrue((sumChum / n) > (sumNormal / n) * 1.15);
    }

    @Test
    void shopCatalogContainsConfirmedBaitsAndDisplays() {
        assertEquals(6, FishingShopCatalog.all().size());
        assertEquals(50L, BaitType.WORM.priceCoins());
        assertEquals(10, BaitType.WORM.bundleCount());
        assertEquals(250L, BaitType.GLOW_LURE.priceCoins());
        assertEquals(400L, BaitType.MAGMA_BAIT.priceCoins());
        assertEquals(800L, BaitType.GOLDEN_CHUM.priceCoins());
        assertEquals(5, BaitType.GOLDEN_CHUM.bundleCount());
        assertEquals(1500L, DisplayKitKind.GYOTAKU.priceCoins());
        assertEquals(5000L, DisplayKitKind.AQUARIUM.priceCoins());
        assertTrue(FishingShopCatalog.find("aquarium").isPresent());
        assertTrue(FishingShopCatalog.find("gyotaku").isPresent());
    }
}
