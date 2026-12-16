package dev.fugu.fishing.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FishCoreCatalogTest {

    @Test
    void catalogHasExactly56UniqueSpeciesWithExpectedRarityBreakdown() {
        assertEquals(56, FishCoreCatalog.TOTAL_SPECIES);
        assertEquals(56, FishCoreCatalog.totalSpecies());
        assertEquals(56, FishCoreCatalog.all().size());
        assertEquals(18, FishCoreCatalog.byRarity(FishCoreRarity.COMMON).size());
        assertEquals(15, FishCoreCatalog.byRarity(FishCoreRarity.UNCOMMON).size());
        assertEquals(11, FishCoreCatalog.byRarity(FishCoreRarity.RARE).size());
        assertEquals(9, FishCoreCatalog.byRarity(FishCoreRarity.EPIC).size());
        assertEquals(3, FishCoreCatalog.byRarity(FishCoreRarity.LEGENDARY).size());

        Set<String> ids = new HashSet<>();
        for (FishCoreSpecies species : FishCoreCatalog.all()) {
            assertTrue(ids.add(species.id()), "duplicate id: " + species.id());
            assertFalse(species.jaName().isBlank(), species.id());
            assertFalse(species.habitats().isEmpty(), species.id());
        }
    }

    @Test
    void findNormalizesIdAndHandlesBlankOrUnknown() {
        assertTrue(FishCoreCatalog.find("funa").isPresent());
        assertTrue(FishCoreCatalog.find("  FUNA ").isPresent());
        assertEquals("フナ", FishCoreCatalog.find("funa").orElseThrow().jaName());
        assertTrue(FishCoreCatalog.find(null).isEmpty());
        assertTrue(FishCoreCatalog.find("  ").isEmpty());
        assertTrue(FishCoreCatalog.find("katsuo").isEmpty());
    }

    @Test
    void habitatTagsMatchSpawnConditionClassification() {
        assertEquals(
                Set.of(FishCoreHabitat.OVERWORLD, FishCoreHabitat.END),
                FishCoreCatalog.find("starlight_whale").orElseThrow().habitats());
        assertEquals(
                Set.of(FishCoreHabitat.OVERWORLD, FishCoreHabitat.END),
                FishCoreCatalog.find("gold_kanta_fish").orElseThrow().habitats());
        assertEquals(
                Set.of(FishCoreHabitat.NETHER_LAVA),
                FishCoreCatalog.find("magma_medaka").orElseThrow().habitats());
        assertEquals(
                Set.of(FishCoreHabitat.NETHER_LAVA),
                FishCoreCatalog.find("magma_kasago").orElseThrow().habitats());
        assertEquals(
                Set.of(FishCoreHabitat.NETHER_LAVA),
                FishCoreCatalog.find("magma_maguro").orElseThrow().habitats());
        assertEquals(
                Set.of(FishCoreHabitat.NETHER_LAVA),
                FishCoreCatalog.find("lava_utsubo_king").orElseThrow().habitats());
        assertEquals(
                Set.of(FishCoreHabitat.END),
                FishCoreCatalog.find("ender_ray").orElseThrow().habitats());
        assertEquals(
                Set.of(FishCoreHabitat.END),
                FishCoreCatalog.find("chorus_coelacanth").orElseThrow().habitats());
        assertEquals(
                Set.of(FishCoreHabitat.OVERWORLD),
                FishCoreCatalog.find("funa").orElseThrow().habitats());
    }

    @Test
    void catalogAndSpeciesAreImmutable() {
        assertThrows(
                UnsupportedOperationException.class,
                () -> FishCoreCatalog.all().add(FishCoreCatalog.all().get(0)));
        assertThrows(
                UnsupportedOperationException.class,
                () ->
                        FishCoreCatalog.find("funa")
                                .orElseThrow()
                                .habitats()
                                .add(FishCoreHabitat.END));
    }
}
