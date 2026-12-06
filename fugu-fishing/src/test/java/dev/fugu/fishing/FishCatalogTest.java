package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

class FishCatalogTest {
    private static final Set<Material> VANILLA_FISH_MATERIALS =
            EnumSet.of(
                    Material.COD,
                    Material.SALMON,
                    Material.TROPICAL_FISH,
                    Material.PUFFERFISH);

    @Test
    void catalogHasExactly35UniqueSpeciesWithValidMaterialsAndRarityBreakdown() {
        assertEquals(35, FishCatalog.all().size());
        assertEquals(12, FishCatalog.byRarity(FishRarity.COMMON).size());
        assertEquals(10, FishCatalog.byRarity(FishRarity.UNCOMMON).size());
        assertEquals(7, FishCatalog.byRarity(FishRarity.RARE).size());
        assertEquals(4, FishCatalog.byRarity(FishRarity.EPIC).size());
        assertEquals(2, FishCatalog.byRarity(FishRarity.LEGENDARY).size());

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
                Set.of("starlight_whale"),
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
