package dev.fugu.life.activity;

import java.util.Objects;
import java.util.Set;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/**
 * Production pricing for the remaining five jobs' vanilla activities
 * (B-245b Slice 3, frozen design section 3.2.2): harvester/chef, angler,
 * blacksmith, architect and explorer. All keys use
 * {@code pricingVersion=1} / {@code taxPolicyVersion="v1"} with no
 * {@code BYPRODUCT} branch; only {@code explore_chunk} is first-discovery.
 *
 * <p>The {@code RUNE_XP} branch (30% of gained job XP) is present only for
 * activities the existing LifeRuneListener does not already cover (bamboo,
 * livestock, equipment crafting and the three explorer actions); crop
 * harvest, log breaks, vanilla fishing and block placement deliberately
 * exclude it to avoid double counting.
 */
public final class LifeOtherJobsPricing {

    /** Branches without {@code RUNE_XP} (crop, log, fishing, placement). */
    public static final Set<RewardBranch> NO_RUNE_BRANCHES = Set.of(
            RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP, RewardBranch.QUEST_PROGRESS);

    /** Branches with the frozen 30% life-rune XP return. */
    public static final Set<RewardBranch> WITH_RUNE_BRANCHES = Set.of(
            RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP, RewardBranch.QUEST_PROGRESS,
            RewardBranch.RUNE_XP);

    private static final String TAX_POLICY_VERSION = "v1";

    private LifeOtherJobsPricing() {
    }

    /** Registers the twelve frozen Slice 3 action keys into {@code table}. */
    public static void registerInto(ActionPricingTable table) {
        Objects.requireNonNull(table, "table");
        register(table, "farm_crop_harvest", 700L, 10L, 1, NO_RUNE_BRANCHES, false);
        register(table, "farm_log_break", 700L, 10L, 1, NO_RUNE_BRANCHES, false);
        register(table, "farm_bamboo_break", 100L, 2L, 1, WITH_RUNE_BRANCHES, false);
        register(table, "farm_livestock", 1_000L, 15L, 1, WITH_RUNE_BRANCHES, false);
        register(table, "fish_vanilla_catch", 1_200L, 18L, 1, NO_RUNE_BRANCHES, false);
        register(table, "craft_equipment_basic", 1_500L, 20L, 16, WITH_RUNE_BRANCHES, false);
        register(table, "craft_equipment_mid", 3_000L, 40L, 16, WITH_RUNE_BRANCHES, false);
        register(table, "craft_equipment_high", 5_000L, 65L, 16, WITH_RUNE_BRANCHES, false);
        register(table, "arch_modern_place", 300L, 5L, 1, NO_RUNE_BRANCHES, false);
        register(table, "explore_chunk", 1_500L, 20L, 1, WITH_RUNE_BRANCHES, true);
        register(table, "explore_loot_chest", 7_000L, 90L, 1, WITH_RUNE_BRANCHES, false);
        register(table, "explore_brush", 3_000L, 40L, 1, WITH_RUNE_BRANCHES, false);
    }

    private static void register(ActionPricingTable table, String actionKey,
                                 long unitMinor, long unitXp, int maxCount,
                                 Set<RewardBranch> branches, boolean firstDiscovery) {
        table.register(actionKey, new ActionPricingTable.Pricing(
                unitMinor, unitXp, maxCount, 1, branches, TAX_POLICY_VERSION, null,
                firstDiscovery));
    }
}
