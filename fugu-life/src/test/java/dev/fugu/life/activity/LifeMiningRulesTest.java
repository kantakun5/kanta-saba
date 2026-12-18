package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/** B-245b Slice 1: frozen mining material mapping (section 3.2.2) + production pricing. */
class LifeMiningRulesTest {

    @Test
    void everyFrozenMaterialMapsToItsActionKey() {
        assertEquals("miner_stone", LifeMiningRules.actionKeyFor("STONE"));
        assertEquals("miner_stone", LifeMiningRules.actionKeyFor("DEEPSLATE"));
        assertEquals("miner_stone", LifeMiningRules.actionKeyFor("TUFF"));
        assertEquals("miner_stone", LifeMiningRules.actionKeyFor("BLACKSTONE"));
        assertEquals("miner_dirt", LifeMiningRules.actionKeyFor("DIRT"));
        assertEquals("miner_dirt", LifeMiningRules.actionKeyFor("GRASS_BLOCK"));
        assertEquals("miner_dirt", LifeMiningRules.actionKeyFor("SAND"));
        assertEquals("miner_dirt", LifeMiningRules.actionKeyFor("GRAVEL"));
        assertEquals("miner_dirt", LifeMiningRules.actionKeyFor("CLAY"));
        assertEquals("miner_ore_basic", LifeMiningRules.actionKeyFor("COAL_ORE"));
        assertEquals("miner_ore_basic", LifeMiningRules.actionKeyFor("DEEPSLATE_COAL_ORE"));
        assertEquals("miner_ore_basic", LifeMiningRules.actionKeyFor("COPPER_ORE"));
        assertEquals("miner_ore_basic", LifeMiningRules.actionKeyFor("DEEPSLATE_COPPER_ORE"));
        assertEquals("miner_ore_basic", LifeMiningRules.actionKeyFor("IRON_ORE"));
        assertEquals("miner_ore_basic", LifeMiningRules.actionKeyFor("DEEPSLATE_IRON_ORE"));
        assertEquals("miner_ore_basic", LifeMiningRules.actionKeyFor("NETHER_QUARTZ_ORE"));
        assertEquals("miner_ore_mid", LifeMiningRules.actionKeyFor("GOLD_ORE"));
        assertEquals("miner_ore_mid", LifeMiningRules.actionKeyFor("DEEPSLATE_GOLD_ORE"));
        assertEquals("miner_ore_mid", LifeMiningRules.actionKeyFor("NETHER_GOLD_ORE"));
        assertEquals("miner_ore_mid", LifeMiningRules.actionKeyFor("REDSTONE_ORE"));
        assertEquals("miner_ore_mid", LifeMiningRules.actionKeyFor("DEEPSLATE_REDSTONE_ORE"));
        assertEquals("miner_ore_mid", LifeMiningRules.actionKeyFor("LAPIS_ORE"));
        assertEquals("miner_ore_mid", LifeMiningRules.actionKeyFor("DEEPSLATE_LAPIS_ORE"));
        assertEquals("miner_diamond", LifeMiningRules.actionKeyFor("DIAMOND_ORE"));
        assertEquals("miner_diamond", LifeMiningRules.actionKeyFor("DEEPSLATE_DIAMOND_ORE"));
        assertEquals("miner_emerald", LifeMiningRules.actionKeyFor("EMERALD_ORE"));
        assertEquals("miner_emerald", LifeMiningRules.actionKeyFor("DEEPSLATE_EMERALD_ORE"));
        assertEquals("miner_ancient_debris", LifeMiningRules.actionKeyFor("ANCIENT_DEBRIS"));
    }

    @Test
    void unknownAndNullMaterialsAreNotRewardable() {
        assertNull(LifeMiningRules.actionKeyFor("OAK_LOG"));
        assertNull(LifeMiningRules.actionKeyFor("BEDROCK"));
        assertNull(LifeMiningRules.actionKeyFor(""));
        assertNull(LifeMiningRules.actionKeyFor(null));
        assertFalse(LifeMiningRules.isRewardable("OAK_LOG"));
        assertFalse(LifeMiningRules.isRewardable(null));
        assertTrue(LifeMiningRules.isRewardable("DIAMOND_ORE"));
        // Normalisation: surrounding whitespace / case still resolve.
        assertEquals("miner_stone", LifeMiningRules.actionKeyFor(" stone "));
    }

    @Test
    void productionTableCarriesFrozenAmountsBranchesAndVersion() {
        ActionPricingTable table = LifeMiningPricing.productionTable();
        assertPricing(table, "miner_stone", 300L, 4L);
        assertPricing(table, "miner_dirt", 200L, 3L);
        assertPricing(table, "miner_ore_basic", 1_000L, 14L);
        assertPricing(table, "miner_ore_mid", 1_600L, 20L);
        assertPricing(table, "miner_diamond", 4_000L, 45L);
        assertPricing(table, "miner_emerald", 5_500L, 60L);
        assertPricing(table, "miner_ancient_debris", 16_000L, 150L);
        assertTrue(table.find("miner_unobtainium").isEmpty());
    }

    private static void assertPricing(ActionPricingTable table, String actionKey,
                                      long unitMinor, long unitXp) {
        ActionPricingTable.Pricing pricing = table.find(actionKey).orElseThrow();
        assertEquals(unitMinor, pricing.unitBaseMinor(), actionKey);
        assertEquals(unitXp, pricing.unitBaseXp(), actionKey);
        assertEquals(1, pricing.maxCount(), actionKey);
        assertEquals(1, pricing.pricingVersion(), actionKey);
        assertEquals(Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP,
                RewardBranch.QUEST_PROGRESS), pricing.eligibleBranches(), actionKey);
        assertFalse(pricing.eligibleBranches().contains(RewardBranch.RUNE_XP), actionKey);
        assertFalse(pricing.eligibleBranches().contains(RewardBranch.BYPRODUCT), actionKey);
        assertEquals("v1", pricing.taxPolicyVersion(), actionKey);
        assertEquals(null, pricing.byproductKeyOrNull(), actionKey);
        assertFalse(pricing.firstDiscovery(), actionKey);
    }
}
