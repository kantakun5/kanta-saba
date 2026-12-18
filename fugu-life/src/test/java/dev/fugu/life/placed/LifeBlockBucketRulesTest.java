package dev.fugu.life.placed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.life.placed.LifeBlockBucketRules.Bucket;
import org.junit.jupiter.api.Test;

/** Pure bucket/placement classification of {@link LifeBlockBucketRules} (spec 3.10). */
class LifeBlockBucketRulesTest {

    @Test
    void highValueMaterialsAreClassifiedHighValue() {
        for (String name : new String[] {
            "DIAMOND_ORE",
            "DEEPSLATE_REDSTONE_ORE",
            "DEEPSLATE_DIAMOND_ORE",
            "COAL_ORE",
            "ANCIENT_DEBRIS",
            "OAK_LOG",
            "STRIPPED_WARPED_STEM",
            "CRIMSON_STEM",
            "MUSHROOM_STEM",
            "WARPED_HYPHAE",
            "OAK_WOOD",
            "SUSPICIOUS_SAND",
            "SUSPICIOUS_GRAVEL"
        }) {
            assertTrue(LifeBlockBucketRules.isHighValue(name), name);
            assertEquals(Bucket.HIGH_VALUE, LifeBlockBucketRules.bucketFor(name), name);
        }
    }

    @Test
    void ordinaryMaterialsAreGeneral() {
        for (String name : new String[] {
            "STONE", "DIRT", "GLASS", "IRON_BLOCK", "COBBLESTONE", "BEDROCK", "AIR", "OAK_PLANKS"
        }) {
            assertFalse(LifeBlockBucketRules.isHighValue(name), name);
            assertEquals(Bucket.GENERAL, LifeBlockBucketRules.bucketFor(name), name);
        }
    }

    @Test
    void nullAndBlankNamesAreGeneralAndNotHighValue() {
        assertFalse(LifeBlockBucketRules.isHighValue(null));
        assertFalse(LifeBlockBucketRules.isHighValue(""));
        assertFalse(LifeBlockBucketRules.isHighValue("  "));
        assertEquals(Bucket.GENERAL, LifeBlockBucketRules.bucketFor(null));
        assertEquals(Bucket.GENERAL, LifeBlockBucketRules.bucketFor(" "));
    }

    @Test
    void materialNamesAreTrimmedAndUpperCaseNormalised() {
        assertTrue(LifeBlockBucketRules.isHighValue("diamond_ore"));
        assertTrue(LifeBlockBucketRules.isHighValue(" oak_log "));
        assertEquals(Bucket.HIGH_VALUE, LifeBlockBucketRules.bucketFor("Suspicious_Gravel"));
        assertEquals(Bucket.GENERAL, LifeBlockBucketRules.bucketFor(" stone "));
    }

    @Test
    void airLikeAndMissingPlacementsAreUntrackable() {
        for (String name : new String[] {null, "", "  ", "AIR", "CAVE_AIR", "VOID_AIR", "STRUCTURE_VOID"}) {
            assertFalse(LifeBlockBucketRules.isTrackablePlacement(name, false), String.valueOf(name));
            assertFalse(LifeBlockBucketRules.isTrackablePlacement(name, true), String.valueOf(name));
        }
    }

    @Test
    void ageableFarmCropsAreExcludedOnlyWhenAgeable() {
        for (String name : new String[] {
            "WHEAT",
            "CARROTS",
            "POTATOES",
            "BEETROOTS",
            "NETHER_WART",
            "COCOA",
            "SWEET_BERRY_BUSH",
            "MELON_STEM",
            "PUMPKIN_STEM",
            "TORCHFLOWER_CROP",
            "PITCHER_CROP"
        }) {
            assertFalse(LifeBlockBucketRules.isTrackablePlacement(name, true), name);
            assertTrue(LifeBlockBucketRules.isAgeableFarmCrop(name), name);
        }
        // Same names are trackable when the placed data is not ageable (reference behaviour).
        assertTrue(LifeBlockBucketRules.isTrackablePlacement("WHEAT", false));
        assertTrue(LifeBlockBucketRules.isTrackablePlacement("SWEET_BERRY_BUSH", false));
    }

    @Test
    void ordinaryBlocksAreTrackable() {
        assertTrue(LifeBlockBucketRules.isTrackablePlacement("STONE", false));
        assertTrue(LifeBlockBucketRules.isTrackablePlacement("STONE", true));
        assertTrue(LifeBlockBucketRules.isTrackablePlacement("DIAMOND_ORE", true));
        assertTrue(LifeBlockBucketRules.isTrackablePlacement("OAK_LOG", false));
    }

    @Test
    void formedGeneratorBlocksAreRecognised() {
        for (String name : new String[] {
            "COBBLESTONE", "STONE", "OBSIDIAN", "BASALT", "COBBLED_DEEPSLATE", "DEEPSLATE"
        }) {
            assertTrue(LifeBlockBucketRules.isFormedGeneratorBlock(name), name);
        }
        assertTrue(LifeBlockBucketRules.isFormedGeneratorBlock("stone"));
        for (String name : new String[] {null, "", "AIR", "DIRT", "GLASS", "DIAMOND_ORE"}) {
            assertFalse(LifeBlockBucketRules.isFormedGeneratorBlock(name), String.valueOf(name));
        }
    }
}
