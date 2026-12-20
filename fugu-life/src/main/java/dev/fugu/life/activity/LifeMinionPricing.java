package dev.fugu.life.activity;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/**
 * Production pricing for minion action increments (B-302 F): one action is one base XP
 * ({@code unitBaseXp=1}) with no coin payout ({@code unitBaseMinor=0}), capped at {@code
 * maxCount=500} per event, and only the {@code JOB_XP} branch is ever eligible — minion work
 * never pays coins, quest progress, rune XP or byproducts through this table. The main-job
 * +20% / sub-job 50% multipliers are not applied here; the existing {@code xpBps} rule in the
 * activity service applies them exactly once at acceptance.
 *
 * <p>{@link #ACTION_JOBS} is also the strict attributed-recording allow-list: each minion
 * action key is bound to exactly one life job, and a request pairing the key with any other job
 * is rejected without writes.
 */
public final class LifeMinionPricing {

    /** Source id under which minion action increments are recorded. */
    public static final String SOURCE_ID = "fugu_minions";

    /** The sole branch every minion action may request (and the frozen eligible set). */
    public static final Set<RewardBranch> MINION_BRANCHES = Set.of(RewardBranch.JOB_XP);

    private static final String TAX_POLICY_VERSION = "v1";

    private static final Map<String, LifeJobKey> ACTION_JOBS = createActionJobs();

    private static Map<String, LifeJobKey> createActionJobs() {
        Map<String, LifeJobKey> jobs = new LinkedHashMap<>();
        jobs.put("minion_action_miner", LifeJobKey.MINER);
        jobs.put("minion_action_lumber", LifeJobKey.HARVESTER_CHEF);
        jobs.put("minion_action_farmer", LifeJobKey.HARVESTER_CHEF);
        jobs.put("minion_action_fisher", LifeJobKey.ANGLER);
        jobs.put("minion_action_crafter", LifeJobKey.BLACKSMITH);
        jobs.put("minion_action_slayer", LifeJobKey.EXPLORER);
        return Map.copyOf(jobs);
    }

    private LifeMinionPricing() {
    }

    /** All six frozen minion action keys and their single permitted life job (unmodifiable). */
    public static Map<String, LifeJobKey> actionJobs() {
        return ACTION_JOBS;
    }

    /** The permitted life job for {@code actionKey}, or empty for an unknown minion action. */
    public static Optional<LifeJobKey> jobForAction(String actionKey) {
        return actionKey == null ? Optional.empty() : Optional.ofNullable(ACTION_JOBS.get(actionKey));
    }

    /** Whether {@code (actionKey, job)} is an allow-listed minion pairing. */
    public static boolean isAllowed(String actionKey, LifeJobKey job) {
        return jobForAction(actionKey).map(permitted -> permitted == job).orElse(false);
    }

    /** Registers the six frozen minion action keys into {@code table}. */
    public static void registerInto(ActionPricingTable table) {
        Objects.requireNonNull(table, "table");
        for (String actionKey : ACTION_JOBS.keySet()) {
            table.register(actionKey, new ActionPricingTable.Pricing(
                    0L, 1L, 500, 1, MINION_BRANCHES, TAX_POLICY_VERSION, null, false));
        }
    }
}
