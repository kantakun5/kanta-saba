package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.fishing.core.FishCoreCatalog;
import dev.fugu.fishing.core.FishCoreHabitat;
import dev.fugu.fishing.core.FishCoreSpecies;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Enforces that the shared {@code fugu-fishing-core} catalog stays fully in sync with
 * the authoritative {@link FishCatalog} (56 species): identical id set, Japanese
 * names, rarity names and coarse habitat classifications derived from spawn rules.
 */
class FishCoreCatalogSyncTest {

    @Test
    void coreCatalogExactlyMatchesFishingCatalogForAll56Species() {
        assertEquals(56, FishCatalog.TOTAL_SPECIES);
        assertEquals(FishCatalog.TOTAL_SPECIES, FishCoreCatalog.totalSpecies());
        assertEquals(FishCatalog.all().size(), FishCoreCatalog.all().size());

        Set<String> fishingIds = new HashSet<>();
        for (FishSpecies species : FishCatalog.all()) {
            fishingIds.add(species.id());
        }
        Set<String> coreIds = new HashSet<>();
        for (FishCoreSpecies species : FishCoreCatalog.all()) {
            coreIds.add(species.id());
        }
        assertEquals(fishingIds, coreIds, "species id sets must be identical");

        for (FishSpecies species : FishCatalog.all()) {
            FishCoreSpecies core = FishCoreCatalog.find(species.id()).orElseThrow();
            assertEquals(species.jaName(), core.jaName(), "jaName mismatch: " + species.id());
            assertEquals(
                    species.rarity().name(),
                    core.rarity().name(),
                    "rarity mismatch: " + species.id());
            assertEquals(
                    classifyHabitats(species),
                    core.habitats(),
                    "habitat tags mismatch: " + species.id());
        }
    }

    @Test
    void dualHabitatLegendarySpeciesCarryBothOverworldAndEndTags() {
        assertEquals(
                Set.of(FishCoreHabitat.OVERWORLD, FishCoreHabitat.END),
                FishCoreCatalog.find("starlight_whale").orElseThrow().habitats());
        assertEquals(
                Set.of(FishCoreHabitat.OVERWORLD, FishCoreHabitat.END),
                FishCoreCatalog.find("gold_kanta_fish").orElseThrow().habitats());
        assertTrue(FishCatalog.find("starlight_whale").orElseThrow().matchesHabitat(FishHabitat.END_WATER));
        assertTrue(FishCatalog.find("gold_kanta_fish").orElseThrow().matchesHabitat(FishHabitat.END_WATER));
    }

    /**
     * Coarse classification rule: NETHER_LAVA and END_WATER spawn habitats map to
     * NETHER_LAVA / END respectively; every other (overworld) habitat maps to
     * OVERWORLD. All applicable tags are kept.
     */
    private static Set<FishCoreHabitat> classifyHabitats(FishSpecies species) {
        Set<FishCoreHabitat> tags = EnumSet.noneOf(FishCoreHabitat.class);
        for (FishSpecies.SpawnRule rule : species.spawnRules()) {
            for (FishHabitat habitat : rule.habitats()) {
                switch (habitat) {
                    case NETHER_LAVA -> tags.add(FishCoreHabitat.NETHER_LAVA);
                    case END_WATER -> tags.add(FishCoreHabitat.END);
                    default -> tags.add(FishCoreHabitat.OVERWORLD);
                }
            }
        }
        return tags;
    }
}
