package dev.fugu.life.activity;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import dev.fugu.api.skill.LifeSkillService;

/**
 * Sandbox fixture pricing table (spec 3.2.2): the only pricing contract is an exact
 * {@code actionKey -> Pricing} lookup — never implicit interpolation of unsettled range
 * prices and never a guessed product price. {@code eligibleBranches} is the server-side
 * authoritative eligibility set frozen at first acceptance; product values are agreed
 * before Wave 2, sandbox tests register their own fixtures here.
 */
public final class ActionPricingTable {

    public record Pricing(
            long unitBaseMinor,
            long unitBaseXp,
            int maxCount,
            int pricingVersion,
            Set<LifeSkillService.RewardBranch> eligibleBranches,
            String taxPolicyVersion,
            String byproductKeyOrNull,
            boolean firstDiscovery) {

        public Pricing {
            Objects.requireNonNull(eligibleBranches, "eligibleBranches");
            Objects.requireNonNull(taxPolicyVersion, "taxPolicyVersion");
            if (unitBaseMinor < 0 || unitBaseXp < 0) {
                throw new IllegalArgumentException("unit base values must be >= 0");
            }
            if (maxCount < 1) {
                throw new IllegalArgumentException("maxCount must be >= 1");
            }
            if (pricingVersion < 1) {
                throw new IllegalArgumentException("pricingVersion must be >= 1");
            }
            if (taxPolicyVersion.isEmpty() || taxPolicyVersion.equals("NONE")) {
                throw new IllegalArgumentException("taxPolicyVersion must be non-empty and != NONE");
            }
            eligibleBranches = Set.copyOf(eligibleBranches);
        }

        public static Pricing of(long unitBaseMinor, long unitBaseXp, int maxCount, int pricingVersion,
                                 Set<LifeSkillService.RewardBranch> eligibleBranches) {
            return new Pricing(unitBaseMinor, unitBaseXp, maxCount, pricingVersion,
                    eligibleBranches, "sandbox-tax-v1", null, false);
        }
    }

    private final Map<String, Pricing> byActionKey = new LinkedHashMap<>();

    public ActionPricingTable register(String actionKey, Pricing pricing) {
        Objects.requireNonNull(actionKey, "actionKey");
        Objects.requireNonNull(pricing, "pricing");
        if (actionKey.isEmpty()) {
            throw new IllegalArgumentException("actionKey must be non-empty");
        }
        byActionKey.put(actionKey, pricing);
        return this;
    }

    public Optional<Pricing> find(String actionKey) {
        return actionKey == null ? Optional.empty() : Optional.ofNullable(byActionKey.get(actionKey));
    }
}
