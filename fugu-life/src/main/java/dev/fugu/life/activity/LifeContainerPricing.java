package dev.fugu.life.activity;

import java.util.Objects;
import java.util.Set;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/**
 * Production container (smelting / brewing) pricing (B-245b Slice 2B, frozen
 * design section 3.2.2): smelting pays 600 minor / 8 XP per input (max 64 per
 * event) and brewing pays 1800 minor / 24 XP per bottle (max 3 per event),
 * both at {@code pricingVersion=1} / {@code taxPolicyVersion="v1"} with no
 * {@code BYPRODUCT} branch and no first-discovery flag. The {@code RUNE_XP}
 * branch is included (user-confirmed for Slice 2B): smelting and brewing are
 * activities not covered by the existing LifeRuneListener (which already
 * covers mining, hence mining deliberately excludes {@code RUNE_XP}), so they
 * follow the frozen default of returning 30% of gained job XP as life-rune XP
 * ({@code reserved_rune_xp = gainedXp * 30 / 100}, floored) via
 * {@code LifeRuneXpSpi} with source keys {@code life_smelt} / {@code life_brew}.
 */
public final class LifeContainerPricing {

    public static final String SMELT_ACTION_KEY = "miner_smelt";
    public static final String BREW_ACTION_KEY = "alch_brew";

    public static final long SMELT_UNIT_MINOR = 600L;
    public static final long SMELT_UNIT_XP = 8L;
    public static final int SMELT_MAX_COUNT = 64;

    public static final long BREW_UNIT_MINOR = 1800L;
    public static final long BREW_UNIT_XP = 24L;
    public static final int BREW_MAX_COUNT = 3;

    /** Branches every smelting / brewing activity may request (also the frozen eligible set). */
    public static final Set<RewardBranch> CONTAINER_BRANCHES = Set.of(
            RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP, RewardBranch.QUEST_PROGRESS,
            RewardBranch.RUNE_XP);

    private static final String TAX_POLICY_VERSION = "v1";

    private LifeContainerPricing() {
    }

    /** Registers the two frozen container action keys into {@code table}. */
    public static void registerInto(ActionPricingTable table) {
        Objects.requireNonNull(table, "table");
        table.register(SMELT_ACTION_KEY, new ActionPricingTable.Pricing(
                SMELT_UNIT_MINOR, SMELT_UNIT_XP, SMELT_MAX_COUNT, 1, CONTAINER_BRANCHES,
                TAX_POLICY_VERSION, null, false));
        table.register(BREW_ACTION_KEY, new ActionPricingTable.Pricing(
                BREW_UNIT_MINOR, BREW_UNIT_XP, BREW_MAX_COUNT, 1, CONTAINER_BRANCHES,
                TAX_POLICY_VERSION, null, false));
    }

    /**
     * Builds the full production table: the seven frozen mining keys from
     * {@link LifeMiningPricing#productionTable()} plus the two container keys
     * from {@link #registerInto(ActionPricingTable)}.
     */
    public static ActionPricingTable productionTable() {
        ActionPricingTable table = LifeMiningPricing.productionTable();
        registerInto(table);
        return table;
    }
}
