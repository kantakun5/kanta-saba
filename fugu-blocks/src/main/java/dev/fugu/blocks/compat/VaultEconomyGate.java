package dev.fugu.blocks.compat;

/**
 * Vault economy gate observations (B-233b design 1.1/1.2, R11a).
 *
 * <p>Two physically different Vault-missing situations are kept apart:
 * <ul>
 *   <li>{@link Observation#OBSERVED_DEPENDENCY_LOAD_HALT} — the Vault API JAR itself is
 *       missing, so FuguCore dies resolving {@code Economy.class} before registering
 *       any service (and possibly before FuguBlocks even loads). This must never be
 *       counted as the rank-2 gate passing or failing.</li>
 *   <li>{@link Observation#GATE_INNER_VAULT_MISSING} — rank 1 demonstrably passed
 *       (API resolvable, FuguCore ACTIVE) but the Vault plugin / FuguCore-registered
 *       {@code Economy} provider is absent (the {@code VaultApiOnlyStub} fixture case).</li>
 * </ul>
 */
public final class VaultEconomyGate {
    private VaultEconomyGate() {}

    public enum Observation {
        VAULT_READY,
        GATE_INNER_VAULT_MISSING,
        OBSERVED_DEPENDENCY_LOAD_HALT,
        NOT_REACHED_RANK1
    }

    /**
     * @param economyApiClassResolvable Vault {@code Economy} API class resolves on the classpath
     * @param rank1Passed inner rank 1 (desired-state ACTIVE + core services) demonstrably passed
     * @param coreActive FuguCore adopted context is ACTIVE
     * @param vaultPluginEnabled Vault/VaultUnlocked plugin is enabled
     * @param economyProviderRegisteredByCore an {@code Economy} provider registered by FuguCore exists
     */
    public record VaultProbeFacts(
            boolean economyApiClassResolvable,
            boolean rank1Passed,
            boolean coreActive,
            boolean vaultPluginEnabled,
            boolean economyProviderRegisteredByCore) {}

    public static Observation classify(VaultProbeFacts facts) {
        if (facts == null) {
            throw new IllegalArgumentException("facts must not be null");
        }
        if (!facts.economyApiClassResolvable()) {
            return Observation.OBSERVED_DEPENDENCY_LOAD_HALT;
        }
        if (!facts.rank1Passed() || !facts.coreActive()) {
            return Observation.NOT_REACHED_RANK1;
        }
        if (facts.vaultPluginEnabled() && facts.economyProviderRegisteredByCore()) {
            return Observation.VAULT_READY;
        }
        return Observation.GATE_INNER_VAULT_MISSING;
    }

    public static String innerGateCode(Observation observation) {
        if (observation == null) {
            throw new IllegalArgumentException("observation must not be null");
        }
        return switch (observation) {
            case VAULT_READY, NOT_REACHED_RANK1 -> null;
            case GATE_INNER_VAULT_MISSING -> "GATE_INNER_VAULT_MISSING";
            case OBSERVED_DEPENDENCY_LOAD_HALT -> "OBSERVED_DEPENDENCY_LOAD_HALT";
        };
    }
}
