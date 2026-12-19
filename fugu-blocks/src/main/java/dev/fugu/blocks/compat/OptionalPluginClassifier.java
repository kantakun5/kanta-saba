package dev.fugu.blocks.compat;

import java.util.Objects;

/**
 * Classifies raw probe facts into the strict three-state presence model
 * (B-233b design 1.1). Inconsistent or undetectable fact combinations are
 * {@link OptionalPluginPresence#INSTALLED_INVALID} whenever any installation signal
 * exists — never silently downgraded to absence.
 */
public final class OptionalPluginClassifier {
    private OptionalPluginClassifier() {}

    public static OptionalPluginPresence classify(OptionalPluginProbeFacts facts) {
        Objects.requireNonNull(facts, "facts");
        boolean jar = facts.jarPresent();
        Boolean manager = facts.managerPresent();
        Boolean enabled = facts.enabled();
        Boolean compatible = facts.classCompatible();

        if (!jar) {
            // Absence requires BOTH signals to agree it is gone.
            if (Boolean.FALSE.equals(manager)
                    && !Boolean.TRUE.equals(enabled)
                    && !Boolean.TRUE.equals(compatible)) {
                return OptionalPluginPresence.NOT_INSTALLED;
            }
            // Manager claims presence without a JAR, undetectable, or contradictory flags.
            return OptionalPluginPresence.INSTALLED_INVALID;
        }
        // JAR present from here on: anything undetectable or contradictory is invalid,
        // except the plain installed-but-not-enabled state.
        if (manager == null || Boolean.FALSE.equals(manager)) {
            return OptionalPluginPresence.INSTALLED_INVALID;
        }
        if (enabled == null) {
            return OptionalPluginPresence.INSTALLED_INVALID;
        }
        if (!enabled) {
            return OptionalPluginPresence.INSTALLED_NOT_ENABLED;
        }
        if (!Boolean.TRUE.equals(compatible)) {
            return OptionalPluginPresence.INSTALLED_INVALID;
        }
        return OptionalPluginPresence.INSTALLED_ENABLED;
    }
}
