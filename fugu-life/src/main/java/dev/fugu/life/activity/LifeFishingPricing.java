package dev.fugu.life.activity;

import java.util.Objects;
import java.util.Set;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/**
 * Production pricing for FuguFishing custom catches (B-245b Slice 4,
 * frozen design section 3.2.2): the five rarity tiers of the 67-species
 * custom fish catalogue (Common 20 / Uncommon 19 / Rare 14 / Epic 11 /
 * Legendary 3). All keys use {@code pricingVersion=1} /
 * {@code taxPolicyVersion="v1"} with no {@code BYPRODUCT} branch and no
 * first-discovery bonus.
 *
 * <p>There is deliberately no {@code RUNE_XP} branch: the existing
 * LifeRuneListener already covers fishing, so a custom catch must not
 * grant life-rune XP a second time (same split as the Slice 3 vanilla
 * {@code fish_vanilla_catch} key).
 */
public final class LifeFishingPricing {

    /** Branches every custom fishing catch may request (no {@code RUNE_XP}). */
    public static final Set<RewardBranch> NO_RUNE_BRANCHES = Set.of(
            RewardBranch.COIN_PAYOUT, RewardBranch.JOB_XP, RewardBranch.QUEST_PROGRESS);

    private static final String TAX_POLICY_VERSION = "v1";

    private LifeFishingPricing() {
    }

    /** Registers the five frozen Slice 4 rarity action keys into {@code table}. */
    public static void registerInto(ActionPricingTable table) {
        Objects.requireNonNull(table, "table");
        register(table, "fish_species_common", 1_200L, 18L);
        register(table, "fish_species_uncommon", 2_500L, 38L);
        register(table, "fish_species_rare", 5_500L, 82L);
        register(table, "fish_species_epic", 10_000L, 150L);
        register(table, "fish_species_legendary", 18_000L, 220L);
    }

    private static void register(ActionPricingTable table, String actionKey,
                                 long unitMinor, long unitXp) {
        table.register(actionKey, new ActionPricingTable.Pricing(
                unitMinor, unitXp, 1, 1, NO_RUNE_BRANCHES, TAX_POLICY_VERSION, null,
                false));
    }
}
