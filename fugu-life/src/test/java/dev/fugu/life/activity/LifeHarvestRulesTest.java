package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * B-245b Slice 3: harvester/chef pure classification rules (crops incl.
 * maturity, logs, bamboo, milking targets, livestock kinds).
 */
class LifeHarvestRulesTest {

    @Test
    void frozenCropMaterialsAreRewardableAndStemsAreNot() {
        for (String crop : new String[] {
                "WHEAT", "CARROTS", "POTATOES", "BEETROOTS", "NETHER_WART", "COCOA",
                "SWEET_BERRY_BUSH", "TORCHFLOWER_CROP", "PITCHER_CROP"}) {
            assertTrue(LifeHarvestRules.isCropMaterial(crop), crop);
        }
        // Stems, other plants and non-crops are never rewardable crops.
        for (String notCrop : new String[] {
                "MELON_STEM", "PUMPKIN_STEM", "ATTACHED_MELON_STEM", "OAK_LOG",
                "SUGAR_CANE", "CACTUS", "BAMBOO", "DIRT", "STONE", "", "  "}) {
            assertFalse(LifeHarvestRules.isCropMaterial(notCrop), notCrop);
        }
        assertFalse(LifeHarvestRules.isCropMaterial(null));
        // Normalisation: trim + case.
        assertTrue(LifeHarvestRules.isCropMaterial(" wheat "));
        assertTrue(LifeHarvestRules.isCropMaterial("nether_wart"));
    }

    @Test
    void matureCropRequiresCropAndReachedMaxAge() {
        assertTrue(LifeHarvestRules.isMatureCrop("WHEAT", 7, 7));
        assertTrue(LifeHarvestRules.isMatureCrop("WHEAT", 8, 7));
        assertTrue(LifeHarvestRules.isMatureCrop("COCOA", 2, 2));
        assertTrue(LifeHarvestRules.isMatureCrop("SWEET_BERRY_BUSH", 0, 0));
        assertFalse(LifeHarvestRules.isMatureCrop("WHEAT", 6, 7));
        assertFalse(LifeHarvestRules.isMatureCrop("WHEAT", 7, -1));
        assertFalse(LifeHarvestRules.isMatureCrop("WHEAT", -1, 0));
        // Non-crop materials are never mature crops even at/above max age.
        assertFalse(LifeHarvestRules.isMatureCrop("MELON_STEM", 7, 7));
        assertFalse(LifeHarvestRules.isMatureCrop("OAK_LOG", 7, 7));
        assertFalse(LifeHarvestRules.isMatureCrop(null, 7, 7));
    }

    @Test
    void rewardableLogsCoverModernLogsWoodStemsAndHyphae() {
        for (String log : new String[] {
                "OAK_LOG", "STRIPPED_OAK_LOG", "SPRUCE_LOG", "BIRCH_WOOD",
                "STRIPPED_BIRCH_WOOD", "PALE_OAK_LOG", "MANGROVE_WOOD",
                "CRIMSON_STEM", "WARPED_STEM", "STRIPPED_CRIMSON_STEM",
                "CRIMSON_HYPHAE", "WARPED_HYPHAE", "MUSHROOM_STEM"}) {
            assertTrue(LifeHarvestRules.isRewardableLog(log), log);
        }
        for (String notLog : new String[] {
                "OAK_PLANKS", "OAK_LEAVES", "BAMBOO", "BAMBOO_BLOCK", "DIRT",
                "STONE", "LOG", "WOOD", "", "  "}) {
            assertFalse(LifeHarvestRules.isRewardableLog(notLog), notLog);
        }
        assertFalse(LifeHarvestRules.isRewardableLog(null));
        assertTrue(LifeHarvestRules.isRewardableLog(" oak_log "));
        assertTrue(LifeHarvestRules.isRewardableLog("warped_hyphae"));
        // Crop stems end in _STEM but are never rewardable logs, while the
        // nether stems/hyphae above (CRIMSON/WARPED, stripped or not) stay true.
        for (String cropStem : new String[] {
                "MELON_STEM", "PUMPKIN_STEM", "ATTACHED_MELON_STEM",
                "ATTACHED_PUMPKIN_STEM", "BIG_DRIPLEAF_STEM"}) {
            assertFalse(LifeHarvestRules.isRewardableLog(cropStem), cropStem);
        }
        assertFalse(LifeHarvestRules.isRewardableLog(" melon_stem "));
        assertTrue(LifeHarvestRules.isRewardableLog("CRIMSON_STEM"));
        assertTrue(LifeHarvestRules.isRewardableLog("WARPED_STEM"));
        assertTrue(LifeHarvestRules.isRewardableLog("STRIPPED_WARPED_STEM"));
    }

    @Test
    void bambooIsOnlyThePlainBambooBlock() {
        assertTrue(LifeHarvestRules.isBamboo("BAMBOO"));
        assertTrue(LifeHarvestRules.isBamboo(" bamboo "));
        assertFalse(LifeHarvestRules.isBamboo("BAMBOO_BLOCK"));
        assertFalse(LifeHarvestRules.isBamboo("BAMBOO_PLANKS"));
        assertFalse(LifeHarvestRules.isBamboo("SUGAR_CANE"));
        assertFalse(LifeHarvestRules.isBamboo(null));
        assertFalse(LifeHarvestRules.isBamboo(""));
    }

    @Test
    void milkingTargetsAreCowAndMooshroom() {
        assertTrue(LifeHarvestRules.isMilkingTarget("COW"));
        assertTrue(LifeHarvestRules.isMilkingTarget("MUSHROOM_COW"));
        assertTrue(LifeHarvestRules.isMilkingTarget(" cow "));
        assertFalse(LifeHarvestRules.isMilkingTarget("SHEEP"));
        assertFalse(LifeHarvestRules.isMilkingTarget("GOAT"));
        assertFalse(LifeHarvestRules.isMilkingTarget("PIG"));
        assertFalse(LifeHarvestRules.isMilkingTarget(null));
        assertFalse(LifeHarvestRules.isMilkingTarget(""));
    }

    @Test
    void livestockKindsAreBreedShearMilkOnly() {
        assertTrue(LifeHarvestRules.isLivestockKind("breed"));
        assertTrue(LifeHarvestRules.isLivestockKind("shear"));
        assertTrue(LifeHarvestRules.isLivestockKind("milk"));
        assertTrue(LifeHarvestRules.isLivestockKind(" BREED "));
        assertTrue(LifeHarvestRules.isLivestockKind("Milk"));
        assertFalse(LifeHarvestRules.isLivestockKind("feed"));
        assertFalse(LifeHarvestRules.isLivestockKind("breed/shear"));
        assertFalse(LifeHarvestRules.isLivestockKind("breeding"));
        assertFalse(LifeHarvestRules.isLivestockKind(""));
        assertFalse(LifeHarvestRules.isLivestockKind("  "));
        assertFalse(LifeHarvestRules.isLivestockKind(null));
    }
}
