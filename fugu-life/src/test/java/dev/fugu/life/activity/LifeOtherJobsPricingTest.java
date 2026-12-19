package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/**
 * B-245b Slice 3: frozen pricing for the other five jobs' vanilla
 * activities (section 3.2.2), including which actions carry RUNE_XP and
 * the single first-discovery flag; plus the Slice 4 FuguFishing custom
 * catch rarity pricing (five keys, no RUNE_XP branch).
 */
class LifeOtherJobsPricingTest {

    private static final Set<RewardBranch> NO_RUNE = Set.of(
            RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP, RewardBranch.QUEST_PROGRESS);
    private static final Set<RewardBranch> WITH_RUNE = Set.of(
            RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP, RewardBranch.QUEST_PROGRESS,
            RewardBranch.RUNE_XP);

    @Test
    void registerIntoEmptyTableAddsExactlyTheTwelveFrozenKeys() {
        ActionPricingTable table = new ActionPricingTable();
        LifeOtherJobsPricing.registerInto(table);
        assertPricing(table, "farm_crop_harvest", 700L, 10L, 1, NO_RUNE, false);
        assertPricing(table, "farm_log_break", 700L, 10L, 1, NO_RUNE, false);
        assertPricing(table, "farm_bamboo_break", 100L, 2L, 1, WITH_RUNE, false);
        assertPricing(table, "farm_livestock", 1_000L, 15L, 1, WITH_RUNE, false);
        assertPricing(table, "fish_vanilla_catch", 1_200L, 18L, 1, NO_RUNE, false);
        assertPricing(table, "craft_equipment_basic", 1_500L, 20L, 16, WITH_RUNE, false);
        assertPricing(table, "craft_equipment_mid", 3_000L, 40L, 16, WITH_RUNE, false);
        assertPricing(table, "craft_equipment_high", 5_000L, 65L, 16, WITH_RUNE, false);
        assertPricing(table, "arch_modern_place", 300L, 5L, 1, NO_RUNE, false);
        assertPricing(table, "explore_chunk", 1_500L, 20L, 1, WITH_RUNE, true);
        assertPricing(table, "explore_loot_chest", 7_000L, 90L, 1, WITH_RUNE, false);
        assertPricing(table, "explore_brush", 3_000L, 40L, 1, WITH_RUNE, false);
        // Nearby names are not registered by accident.
        assertTrue(table.find("farm_crop").isEmpty());
        assertTrue(table.find("craft_equipment").isEmpty());
        assertTrue(table.find("explore_brush_extra").isEmpty());
        // Mining/container keys are not added by the other-jobs registrar alone.
        assertTrue(table.find("miner_stone").isEmpty());
        assertTrue(table.find("miner_smelt").isEmpty());
    }

    @Test
    void registerIntoProductionTableLeavesMiningAndContainerKeysUnchanged() {
        ActionPricingTable table = LifeMiningPricing.productionTable();
        LifeContainerPricing.registerInto(table);
        LifeOtherJobsPricing.registerInto(table);
        LifeFishingPricing.registerInto(table);
        assertPricing(table, "miner_stone", 300L, 4L, 1, NO_RUNE, false);
        assertPricing(table, "miner_smelt", 600L, 8L, 64, WITH_RUNE, false);
        assertPricing(table, "alch_brew", 1800L, 24L, 3, WITH_RUNE, false);
        assertPricing(table, "farm_crop_harvest", 700L, 10L, 1, NO_RUNE, false);
        assertPricing(table, "explore_chunk", 1_500L, 20L, 1, WITH_RUNE, true);
        // Slice 4: the production table also carries the five fishing keys.
        assertPricing(table, "fish_species_common", 1_200L, 18L, 1, NO_RUNE, false);
        assertPricing(table, "fish_species_uncommon", 2_500L, 38L, 1, NO_RUNE, false);
        assertPricing(table, "fish_species_rare", 5_500L, 82L, 1, NO_RUNE, false);
        assertPricing(table, "fish_species_epic", 10_000L, 150L, 1, NO_RUNE, false);
        assertPricing(table, "fish_species_legendary", 18_000L, 220L, 1, NO_RUNE, false);
    }

    @Test
    void fishingPricingRegistersExactlyTheFiveFrozenRarityKeysWithoutRune() {
        ActionPricingTable table = new ActionPricingTable();
        LifeFishingPricing.registerInto(table);
        assertPricing(table, "fish_species_common", 1_200L, 18L, 1, NO_RUNE, false);
        assertPricing(table, "fish_species_uncommon", 2_500L, 38L, 1, NO_RUNE, false);
        assertPricing(table, "fish_species_rare", 5_500L, 82L, 1, NO_RUNE, false);
        assertPricing(table, "fish_species_epic", 10_000L, 150L, 1, NO_RUNE, false);
        assertPricing(table, "fish_species_legendary", 18_000L, 220L, 1, NO_RUNE, false);
        for (String actionKey : List.of(
                "fish_species_common", "fish_species_uncommon", "fish_species_rare",
                "fish_species_epic", "fish_species_legendary")) {
            ActionPricingTable.Pricing pricing = table.find(actionKey).orElseThrow();
            assertFalse(pricing.eligibleBranches().contains(RewardBranch.RUNE_XP), actionKey);
            assertFalse(pricing.firstDiscovery(), actionKey);
        }
        // The fishing registrar alone adds neither vanilla nor other-job keys.
        assertTrue(table.find("fish_vanilla_catch").isEmpty());
        assertTrue(table.find("fish_species").isEmpty());
        assertTrue(table.find("miner_stone").isEmpty());
        assertThrows(NullPointerException.class, () -> LifeFishingPricing.registerInto(null));
    }

    @Test
    void branchSetsMatchTheFrozenRuneCoverageSplit() {
        assertFalse(LifeOtherJobsPricing.NO_RUNE_BRANCHES.contains(RewardBranch.RUNE_XP));
        assertFalse(LifeOtherJobsPricing.NO_RUNE_BRANCHES.contains(RewardBranch.BYPRODUCT));
        assertTrue(LifeOtherJobsPricing.WITH_RUNE_BRANCHES.contains(RewardBranch.RUNE_XP));
        assertFalse(LifeOtherJobsPricing.WITH_RUNE_BRANCHES.contains(RewardBranch.BYPRODUCT));
        assertEquals(3, LifeOtherJobsPricing.NO_RUNE_BRANCHES.size());
        assertEquals(4, LifeOtherJobsPricing.WITH_RUNE_BRANCHES.size());
    }

    @Test
    void registerIntoNullTableThrowsNpe() {
        assertThrows(NullPointerException.class, () -> LifeOtherJobsPricing.registerInto(null));
    }

    private static void assertPricing(ActionPricingTable table, String actionKey,
                                      long unitMinor, long unitXp, int maxCount,
                                      Set<RewardBranch> expectedBranches,
                                      boolean expectedFirstDiscovery) {
        ActionPricingTable.Pricing pricing = table.find(actionKey).orElseThrow();
        assertEquals(unitMinor, pricing.unitBaseMinor(), actionKey);
        assertEquals(unitXp, pricing.unitBaseXp(), actionKey);
        assertEquals(maxCount, pricing.maxCount(), actionKey);
        assertEquals(1, pricing.pricingVersion(), actionKey);
        assertEquals(expectedBranches, pricing.eligibleBranches(), actionKey);
        assertFalse(pricing.eligibleBranches().contains(RewardBranch.BYPRODUCT), actionKey);
        assertEquals("v1", pricing.taxPolicyVersion(), actionKey);
        assertNull(pricing.byproductKeyOrNull(), actionKey);
        assertEquals(expectedFirstDiscovery, pricing.firstDiscovery(), actionKey);
    }
}
