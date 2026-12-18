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
 * B-245b Slice 2B: frozen container (smelting / brewing) pricing (section
 * 3.2.2) coexisting with the unchanged mining table, including the
 * user-confirmed {@code RUNE_XP} branch.
 */
class LifeContainerPricingTest {

    private static final Set<RewardBranch> CONTAINER_BRANCHES = Set.of(
            RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP, RewardBranch.QUEST_PROGRESS,
            RewardBranch.RUNE_XP);
    private static final Set<RewardBranch> MINING_BRANCHES = Set.of(
            RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP, RewardBranch.QUEST_PROGRESS);

    @Test
    void constantsCarryFrozenActionKeysAndAmounts() {
        assertEquals("miner_smelt", LifeContainerPricing.SMELT_ACTION_KEY);
        assertEquals("alch_brew", LifeContainerPricing.BREW_ACTION_KEY);
        assertEquals(600L, LifeContainerPricing.SMELT_UNIT_MINOR);
        assertEquals(8L, LifeContainerPricing.SMELT_UNIT_XP);
        assertEquals(64, LifeContainerPricing.SMELT_MAX_COUNT);
        assertEquals(1800L, LifeContainerPricing.BREW_UNIT_MINOR);
        assertEquals(24L, LifeContainerPricing.BREW_UNIT_XP);
        assertEquals(3, LifeContainerPricing.BREW_MAX_COUNT);
    }

    @Test
    void productionTableCoexistsMiningAndContainerKeysUnchanged() {
        ActionPricingTable table = LifeContainerPricing.productionTable();
        // Mining 7 keys: frozen amounts unchanged, still without RUNE_XP.
        assertPricing(table, "miner_stone", 300L, 4L, 1, MINING_BRANCHES);
        assertPricing(table, "miner_dirt", 200L, 3L, 1, MINING_BRANCHES);
        assertPricing(table, "miner_ore_basic", 1_000L, 14L, 1, MINING_BRANCHES);
        assertPricing(table, "miner_ore_mid", 1_600L, 20L, 1, MINING_BRANCHES);
        assertPricing(table, "miner_diamond", 4_000L, 45L, 1, MINING_BRANCHES);
        assertPricing(table, "miner_emerald", 5_500L, 60L, 1, MINING_BRANCHES);
        assertPricing(table, "miner_ancient_debris", 16_000L, 150L, 1, MINING_BRANCHES);
        // Container 2 keys: frozen amounts with RUNE_XP.
        assertPricing(table, LifeContainerPricing.SMELT_ACTION_KEY, 600L, 8L, 64, CONTAINER_BRANCHES);
        assertPricing(table, LifeContainerPricing.BREW_ACTION_KEY, 1800L, 24L, 3, CONTAINER_BRANCHES);
        assertTrue(table.find("miner_unobtainium").isEmpty());
        assertTrue(table.find("miner_smelt_extra").isEmpty());
    }

    @Test
    void registerIntoEmptyTableAddsOnlyContainerKeys() {
        ActionPricingTable table = new ActionPricingTable();
        LifeContainerPricing.registerInto(table);
        assertPricing(table, "miner_smelt", 600L, 8L, 64, CONTAINER_BRANCHES);
        assertPricing(table, "alch_brew", 1800L, 24L, 3, CONTAINER_BRANCHES);
        // Mining keys are not added by registerInto alone.
        assertTrue(table.find("miner_stone").isEmpty());
    }

    @Test
    void registerIntoNullTableThrowsNpe() {
        assertThrows(NullPointerException.class, () -> LifeContainerPricing.registerInto(null));
    }

    private static void assertPricing(ActionPricingTable table, String actionKey,
                                      long unitMinor, long unitXp, int maxCount,
                                      Set<RewardBranch> expectedBranches) {
        ActionPricingTable.Pricing pricing = table.find(actionKey).orElseThrow();
        assertEquals(unitMinor, pricing.unitBaseMinor(), actionKey);
        assertEquals(unitXp, pricing.unitBaseXp(), actionKey);
        assertEquals(maxCount, pricing.maxCount(), actionKey);
        assertEquals(1, pricing.pricingVersion(), actionKey);
        assertEquals(expectedBranches, pricing.eligibleBranches(), actionKey);
        assertFalse(pricing.eligibleBranches().contains(RewardBranch.BYPRODUCT), actionKey);
        assertEquals("v1", pricing.taxPolicyVersion(), actionKey);
        assertNull(pricing.byproductKeyOrNull(), actionKey);
        assertFalse(pricing.firstDiscovery(), actionKey);
    }
}
