package dev.fugu.life.activity;

import java.util.Objects;
import java.util.Set;
import dev.fugu.api.skill.BossProcessingRewards;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/**
 * Production pricing for boss processing (B-268 / B-251 §3.2.2): refining,
 * boss cooking, boss brewing and whetstone / reinforcement tool crafting
 * grant life-job XP only — {@code unitBaseMinor=0}, the frozen XP values
 * 8 / 40 / 55 / 20 from {@link BossProcessingRewards}, and
 * {@code eligibleBranches={JOB_XP}} only. No coin payout, quest progress,
 * rune XP or byproduct branch is ever eligible, so boss processing can
 * never mint coins or double-grant existing B-245 rewards. All keys use
 * {@code pricingVersion=1} / {@code taxPolicyVersion="v1"} with no
 * byproduct key and no first-discovery flag.
 */
public final class LifeBossProcessingPricing {

    /** The only reward branch boss processing may ever freeze. */
    public static final Set<RewardBranch> BOSS_PROCESSING_BRANCHES = Set.of(RewardBranch.JOB_XP);

    private static final String TAX_POLICY_VERSION = "v1";

    private LifeBossProcessingPricing() {
    }

    /** Registers the four frozen boss-processing action keys into {@code table}. */
    public static void registerInto(ActionPricingTable table) {
        Objects.requireNonNull(table, "table");
        for (BossProcessingRewards.Spec spec : BossProcessingRewards.all()) {
            table.register(spec.actionKey(), new ActionPricingTable.Pricing(
                    0L, spec.baseXp(), spec.maxCount(), 1, BOSS_PROCESSING_BRANCHES,
                    TAX_POLICY_VERSION, null, false));
        }
    }
}
