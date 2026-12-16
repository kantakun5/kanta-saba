package dev.fugu.life.skill;

import dev.fugu.api.combat.CombatModeQuerySpi;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Fail-closed composite eligibility (spec 3.6.5): every condition is AND-ed and
 * evaluated in the fixed order combat-provider health, combat/restricted OR,
 * allowed world, protection, then consent for other-player targets.
 */
public final class LifeEligibilityEvaluator {

    public static final Set<String> REQUIRED_PROVIDERS = Set.of("COMBAT", "RPG", "RAID");

    public record Evaluation(boolean allowed, String reasonCode) {
        public Evaluation {
            Objects.requireNonNull(reasonCode, "reasonCode");
        }

        static Evaluation ok() {
            return new Evaluation(true, "OK");
        }

        static Evaluation denied(String reasonCode) {
            return new Evaluation(false, reasonCode);
        }
    }

    private LifeEligibilityEvaluator() {
    }

    /**
     * @param providers every registered combat provider (combined by OR)
     * @param protection pure protection snapshot, or {@code null} when no provider answered
     * @param allowedWorlds server-side world allowlist
     * @param consentValid whether a fully epoch-bound consent currently holds (other-player checks)
     */
    public static Evaluation evaluate(UUID casterUuid, UUID beneficiaryUuid,
                                      List<CombatModeQuerySpi> providers,
                                      ProtectionQueryResult protection,
                                      Set<UUID> allowedWorlds, UUID worldId,
                                      boolean consentValid) {
        Objects.requireNonNull(casterUuid, "casterUuid");

        // 1. Required combat providers must all be present and healthy.
        if (providers == null || providers.isEmpty()) {
            return Evaluation.denied("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY");
        }
        Map<String, Long> generationByProviderId = new HashMap<>();
        for (CombatModeQuerySpi provider : providers) {
            if (provider == null) {
                return Evaluation.denied("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY");
            }
            String providerId;
            long generation;
            try {
                providerId = provider.providerId();
                generation = provider.providerGeneration();
            } catch (RuntimeException e) {
                return Evaluation.denied("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY");
            }
            if (providerId == null || providerId.isEmpty() || generation <= 0) {
                return Evaluation.denied("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY");
            }
            Long previous = generationByProviderId.putIfAbsent(providerId, generation);
            if (previous != null && previous.longValue() != generation) {
                return Evaluation.denied("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY");
            }
        }
        for (String required : REQUIRED_PROVIDERS) {
            if (!generationByProviderId.containsKey(required)) {
                return Evaluation.denied("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY");
            }
        }

        // 2. Any provider reporting real combat or a restricted encounter denies.
        try {
            for (CombatModeQuerySpi provider : providers) {
                if (provider.isInCombatMode(casterUuid)
                    || provider.isInRestrictedEncounter(casterUuid)) {
                    return Evaluation.denied("DENIED_COMBAT_OR_RESTRICTED");
                }
                if (beneficiaryUuid != null
                    && (provider.isInCombatMode(beneficiaryUuid)
                        || provider.isInRestrictedEncounter(beneficiaryUuid))) {
                    return Evaluation.denied("DENIED_COMBAT_OR_RESTRICTED");
                }
            }
        } catch (RuntimeException e) {
            return Evaluation.denied("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY");
        }

        // 3. The target world must be explicitly allowed.
        if (worldId == null || allowedWorlds == null || !allowedWorlds.contains(worldId)) {
            return Evaluation.denied("DENIED_WORLD_NOT_ALLOWED");
        }

        // 4. Protection must be registered, well-epoched, and allowing. Default-deny.
        if (protection == null || !protection.providerRegistered() || protection.protectionEpoch() <= 0) {
            return Evaluation.denied("DENIED_PROTECTION_PROVIDER_MISSING");
        }
        if (!protection.allowed()) {
            return Evaluation.denied("DENIED_PROTECTION");
        }

        // 5. Other-player skills additionally need a currently valid bound consent.
        if (beneficiaryUuid != null && !consentValid) {
            return Evaluation.denied("DENIED_CONSENT_INVALID");
        }
        return Evaluation.ok();
    }
}
