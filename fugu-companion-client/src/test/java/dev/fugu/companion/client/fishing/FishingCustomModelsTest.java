package dev.fugu.companion.client.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FishingCustomModelsTest {

    // B-250/B-255: existing 10 reskinned (incl. black_bass) + new 32 (21 + 11) = exactly 42.
    private static final List<String> EXPECTED_CUSTOM_FISH_IDS =
            List.of(
                    "black_bass",
                    "funa",
                    "aji",
                    "namazu",
                    "piranha",
                    "madai",
                    "unagi",
                    "kuromaguro",
                    "itou",
                    "chochin_anko",
                    "fish_bone",
                    "shouyu_sashi",
                    "kingyo",
                    "guppy",
                    "mizukurage",
                    "demekin",
                    "suzuki",
                    "akagani",
                    "nyuudou_kajika",
                    "ise_ebi",
                    "nishikigoi",
                    "ecchi_gani",
                    "kajiki",
                    "robofish",
                    "omaewo_kesu_houhou",
                    "hoojirozame",
                    "uo_wara",
                    "mirabo_ankou",
                    "gyaku_ningyo",
                    "kanta_fish",
                    "gold_kanta_fish",
                    "ika",
                    "tanago",
                    "kinsyake",
                    "tako",
                    "kame",
                    "pinkkurage",
                    "akaika",
                    "tatunootoshigo",
                    "ushigaeru",
                    "manbo",
                    "kurione");

    @Test
    void exactlyFortyTwoCustomTextureFishIdsInFuguFishingNamespace() {
        assertEquals("fugu_fishing", FishingCustomModels.MODEL_NAMESPACE);
        assertEquals(42, EXPECTED_CUSTOM_FISH_IDS.size());
        assertEquals(42, FishingCustomModels.CUSTOM_TEXTURE_FISH_IDS.size());
        assertEquals(
                Set.copyOf(EXPECTED_CUSTOM_FISH_IDS), FishingCustomModels.CUSTOM_TEXTURE_FISH_IDS);
    }

    @Test
    void everyCustomFishIdResolvesToFishPrefixedModelPath() {
        for (String fishId : EXPECTED_CUSTOM_FISH_IDS) {
            assertTrue(FishingCustomModels.hasCustomTexture(fishId), fishId);
            assertEquals("fish_" + fishId, FishingCustomModels.modelPathForFishId(fishId), fishId);
        }
    }

    @Test
    void nonCustomAndBlankFishIdsResolveToNull() {
        for (String fishId : List.of("iwashi", "starlight_whale", "golden_fugu_king")) {
            assertFalse(FishingCustomModels.hasCustomTexture(fishId), fishId);
            assertNull(FishingCustomModels.modelPathForFishId(fishId), fishId);
        }
        assertFalse(FishingCustomModels.hasCustomTexture(null));
        assertFalse(FishingCustomModels.hasCustomTexture(""));
        assertFalse(FishingCustomModels.hasCustomTexture("   "));
        assertNull(FishingCustomModels.modelPathForFishId(null));
        assertNull(FishingCustomModels.modelPathForFishId(""));
        assertNull(FishingCustomModels.modelPathForFishId("   "));
    }

    @Test
    void fishIdLookupToleratesCaseAndSurroundingWhitespace() {
        assertTrue(FishingCustomModels.hasCustomTexture("FUNA"));
        assertEquals("fish_funa", FishingCustomModels.modelPathForFishId("FUNA"));
        assertEquals("fish_funa", FishingCustomModels.modelPathForFishId("  Funa  "));
        assertEquals(
                "fish_gold_kanta_fish",
                FishingCustomModels.modelPathForFishId(" Gold_Kanta_Fish "));
        assertEquals("fish_uo_wara", FishingCustomModels.modelPathForFishId("UO_WARA"));
        assertEquals(
                "fish_omaewo_kesu_houhou",
                FishingCustomModels.modelPathForFishId("Omaewo_Kesu_Houhou"));
    }

    @Test
    void customTextureFishIdsAreUnmodifiable() {
        assertThrows(
                UnsupportedOperationException.class,
                () -> FishingCustomModels.CUSTOM_TEXTURE_FISH_IDS.add("iwashi"));
    }

    @Test
    void emptySnapshotReportsSixtySevenTotalSpecies() {
        assertEquals(67, FishingSnapshot.empty().totalSpecies());
    }
}
