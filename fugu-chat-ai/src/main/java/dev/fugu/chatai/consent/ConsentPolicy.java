package dev.fugu.chatai.consent;

import dev.fugu.chatai.ChatAiConfig;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * One send policy (additional-design section 1.1): normalized provider, scope, destination,
 * model, approved categories, send-item set, retention terms, policy version and consent-text
 * version. Its {@code policy_hash} is the consent unit; any change requires fresh consent and
 * invalidates in-flight requests at the pre-send and pre-display rechecks.
 */
public final class ConsentPolicy {

    public enum Scope {
        LOCAL_VERIFIED("local_verified"),
        EXTERNAL("external");

        private final String configValue;

        Scope(String configValue) {
            this.configValue = configValue;
        }

        public String configValue() {
            return configValue;
        }
    }

    /** Typed personal-data categories a player may approve individually for external sends. */
    public enum Category {
        BALANCE,
        LIFE_JOBS,
        LIFE_QUESTS,
        COMBAT,
        JOBS,
        RPG,
        ADVANCEMENTS,
        FISHING,
        COOKING,
        RAID,
        HUNT,
        INVENTORY
    }

    public record Policy(
            String provider,
            Scope scope,
            String destination,
            String model,
            Set<Category> approvedCategories,
            Set<String> sendItems,
            String retentionTerms,
            String policyVersion,
            String consentTextVersion,
            String policyHash) {
        public Policy {
            Objects.requireNonNull(scope, "scope");
            approvedCategories = approvedCategories == null ? Set.of() : Set.copyOf(approvedCategories);
            sendItems = sendItems == null ? Set.of() : Set.copyOf(sendItems);
        }
    }

    private final ChatAiConfig config;

    public ConsentPolicy(ChatAiConfig config) {
        this.config = config == null ? ChatAiConfig.defaults() : config;
    }

    /** The policy currently in force for the configured route. L1 implements. */
    public Policy currentPolicy() {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Policy for an explicit scope/category selection (external final-confirmation step). */
    public Policy policyFor(Scope scope, Set<Category> approvedCategories) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** SHA-256 over the normalized structured fields; L1 implements the canonical form. */
    public static String computePolicyHash(
            String provider,
            Scope scope,
            String destination,
            String model,
            Set<Category> approvedCategories,
            Set<String> sendItems,
            String retentionTerms,
            String policyVersion,
            String consentTextVersion) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Consent prompt lines: destination, model, items, retention and revocation method. */
    public List<String> consentTextLines(Policy policy) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public ChatAiConfig config() {
        return config;
    }
}
