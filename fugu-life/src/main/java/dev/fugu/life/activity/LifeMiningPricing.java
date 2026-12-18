package dev.fugu.life.activity;

import java.util.Set;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/**
 * Production mining pricing table (B-245b Slice 1, frozen design section 3.2.2):
 * one block break is one event ({@code count=1}, {@code maxCount=1}). The
 * {@code RUNE_XP} branch is deliberately excluded because the existing
 * LifeRuneListener already covers mining (double-count prevention); there is
 * no {@code BYPRODUCT} branch for mining.
 */
public final class LifeMiningPricing {

    /** Branches every mining activity may request (also the frozen eligible set). */
    public static final Set<RewardBranch> MINING_BRANCHES =
            Set.of(RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP, RewardBranch.QUEST_PROGRESS);

    private static final String TAX_POLICY_VERSION = "v1";

    private LifeMiningPricing() {
    }

    /** Builds the production table with the seven frozen mining action keys. */
    public static ActionPricingTable productionTable() {
        ActionPricingTable table = new ActionPricingTable();
        table.register("miner_stone", pricing(300L, 4L));
        table.register("miner_dirt", pricing(200L, 3L));
        table.register("miner_ore_basic", pricing(1_000L, 14L));
        table.register("miner_ore_mid", pricing(1_600L, 20L));
        table.register("miner_diamond", pricing(4_000L, 45L));
        table.register("miner_emerald", pricing(5_500L, 60L));
        table.register("miner_ancient_debris", pricing(16_000L, 150L));
        return table;
    }

    private static ActionPricingTable.Pricing pricing(long unitMinor, long unitXp) {
        return new ActionPricingTable.Pricing(
                unitMinor, unitXp, 1, 1, MINING_BRANCHES, TAX_POLICY_VERSION, null, false);
    }
}
