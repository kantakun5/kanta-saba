package dev.fugu.blocks.compat;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Wave-2 coexistence gate classifier (B-233b design 1.2 rank 4, APR-27).
 *
 * <p>{@code C-ALLOW} (proven coexistence) is Wave 4 work and is not unlocked in Wave 2:
 * any normally-enabled unproven copresence plugin is denied outright. Rank order is
 * preserved — an installed-but-invalid copresence plugin is the rank-3
 * {@code GATE_INNER_DEPENDENCY_INVALID} outcome, which precedes and must not be
 * reported as the rank-4 {@code GATE_INNER_COEXIST_DENY}. Missing probe entries for a
 * required plugin are treated as undetectable (invalid), never as absence.
 */
public final class CoexistenceGate {
    private CoexistenceGate() {}

    /** plugin.yml softdepend order (design 1.1): all three load before FuguBlocks. */
    public static final List<String> DENIED_COPRESENCE_PLUGINS =
            List.of("FuguSignShop", "FuguEnchantBridge", "FuguCombat");

    public enum Decision {
        PASS,
        DENY_COPRESENCE,
        DEPENDENCY_INVALID
    }

    public static String innerGateCode(Decision decision) {
        Objects.requireNonNull(decision, "decision");
        return switch (decision) {
            case PASS -> null;
            case DENY_COPRESENCE -> "GATE_INNER_COEXIST_DENY";
            case DEPENDENCY_INVALID -> "GATE_INNER_DEPENDENCY_INVALID";
        };
    }

    public static String outerGateCode(Decision decision) {
        Objects.requireNonNull(decision, "decision");
        return switch (decision) {
            case PASS -> null;
            case DENY_COPRESENCE -> "GATE_OUTER_COEXIST_DENY";
            case DEPENDENCY_INVALID -> null;
        };
    }

    /**
     * @param presenceByPlugin presence per denied plugin name; every name in
     *        {@link #DENIED_COPRESENCE_PLUGINS} must be probed (missing/null = invalid)
     */
    public static Decision classify(Map<String, OptionalPluginPresence> presenceByPlugin) {
        Objects.requireNonNull(presenceByPlugin, "presenceByPlugin");
        boolean anyEnabled = false;
        for (String plugin : DENIED_COPRESENCE_PLUGINS) {
            OptionalPluginPresence presence = presenceByPlugin.get(plugin);
            if (presence == null || presence.isFailClosedInvalid()) {
                return Decision.DEPENDENCY_INVALID;
            }
            if (presence.isInstalledEnabled()) {
                anyEnabled = true;
            }
        }
        return anyEnabled ? Decision.DENY_COPRESENCE : Decision.PASS;
    }

    /** Convenience classification through a detector over the three denied plugins. */
    public static Decision classifyWith(OptionalPluginDetector detector) {
        Objects.requireNonNull(detector, "detector");
        java.util.Map<String, OptionalPluginPresence> byPlugin = new java.util.LinkedHashMap<>();
        for (String plugin : DENIED_COPRESENCE_PLUGINS) {
            byPlugin.put(plugin, detector.detect(plugin));
        }
        return classify(byPlugin);
    }
}
