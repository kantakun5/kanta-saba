package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;
import dev.fugu.api.skill.BossProcessingRewards;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/**
 * B-268: frozen boss-processing pricing (XP-only, coin 0) registered from
 * {@link BossProcessingRewards} so the pricing table and the SPI helper can
 * never drift apart.
 */
class LifeBossProcessingPricingTest {

    private static final Set<RewardBranch> JOB_XP_ONLY = Set.of(RewardBranch.JOB_XP);

    @Test
    void registerIntoEmptyTableAddsOnlyTheFourBossProcessingKeys() {
        ActionPricingTable table = new ActionPricingTable();
        LifeBossProcessingPricing.registerInto(table);

        assertPricing(table.find("boss_refine").orElseThrow(), 0L, 8L, 64);
        assertPricing(table.find("boss_cook").orElseThrow(), 0L, 40L, 64);
        assertPricing(table.find("boss_brew").orElseThrow(), 0L, 55L, 3);
        assertPricing(table.find("boss_tool").orElseThrow(), 0L, 20L, 64);
        // registerInto alone does not add any pre-existing production keys.
        assertTrue(table.find("miner_stone").isEmpty());
        assertTrue(table.find("miner_smelt").isEmpty());
        assertTrue(table.find("boss_unknown").isEmpty());
    }

    @Test
    void registeredXpAndLimitsMatchBossProcessingRewardsSpecs() {
        ActionPricingTable table = new ActionPricingTable();
        LifeBossProcessingPricing.registerInto(table);
        for (BossProcessingRewards.Spec spec : BossProcessingRewards.all()) {
            ActionPricingTable.Pricing pricing = table.find(spec.actionKey()).orElseThrow();
            assertEquals(0L, pricing.unitBaseMinor(), spec.actionKey());
            assertEquals(spec.baseXp(), pricing.unitBaseXp(), spec.actionKey());
            assertEquals(spec.maxCount(), pricing.maxCount(), spec.actionKey());
        }
    }

    @Test
    void registerIntoNullTableThrowsNpe() {
        assertThrows(NullPointerException.class, () -> LifeBossProcessingPricing.registerInto(null));
    }

    private static void assertPricing(ActionPricingTable.Pricing pricing,
                                      long unitMinor, long unitXp, int maxCount) {
        assertEquals(unitMinor, pricing.unitBaseMinor());
        assertEquals(unitXp, pricing.unitBaseXp());
        assertEquals(maxCount, pricing.maxCount());
        assertEquals(1, pricing.pricingVersion());
        assertEquals(JOB_XP_ONLY, pricing.eligibleBranches());
        assertFalse(pricing.eligibleBranches().contains(RewardBranch.COIN_PAYOUT));
        assertFalse(pricing.eligibleBranches().contains(RewardBranch.QUEST_PROGRESS));
        assertFalse(pricing.eligibleBranches().contains(RewardBranch.RUNE_XP));
        assertFalse(pricing.eligibleBranches().contains(RewardBranch.BYPRODUCT));
        assertEquals("v1", pricing.taxPolicyVersion());
        assertNull(pricing.byproductKeyOrNull());
        assertFalse(pricing.firstDiscovery());
    }
}
