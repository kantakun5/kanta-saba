package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/**
 * B-245b Slice 3: frozen pricing for the other five jobs' vanilla
 * activities (section 3.2.2), including which actions carry RUNE_XP and
 * the single first-discovery flag.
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
        assertPricing(table, "miner_stone", 300L, 4L, 1, NO_RUNE, false);
        assertPricing(table, "miner_smelt", 600L, 8L, 64, WITH_RUNE, false);
        assertPricing(table, "alch_brew", 1800L, 24L, 3, WITH_RUNE, false);
        assertPricing(table, "farm_crop_harvest", 700L, 10L, 1, NO_RUNE, false);
        assertPricing(table, "explore_chunk", 1_500L, 20L, 1, WITH_RUNE, true);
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
