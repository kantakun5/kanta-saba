package dev.fugu.blocks.compat;

import java.util.Objects;

/**
 * Fail-closed shell around an optional plugin's {@link ProtectionProbe}
 * (B-233b design 1.1/4.3 protection adapters).
 *
 * <ul>
 *   <li>{@code NOT_INSTALLED}: the plugin cannot object — ALLOW (the plugin's own
 *       world/password rules still apply elsewhere; absence of an optional plugin is
 *       not itself a protection denial).</li>
 *   <li>{@code INSTALLED_ENABLED} with a delegate: the delegate's verdict, with a null
 *       verdict or a thrown exception downgraded to UNKNOWN (fail-closed).</li>
 *   <li>Any other presence (installed but not enabled / invalid), or an enabled plugin
 *       with no delegate wired: UNKNOWN — never ALLOW. An installed protection plugin
 *       whose state cannot be proven must block, because its absence-of-objection
 *       cannot be trusted.</li>
 * </ul>
 */
public final class OptionalProtectionAdapter {
    private final String pluginName;
    private final OptionalPluginPresence presence;
    private final ProtectionProbe delegate;

    public OptionalProtectionAdapter(
            String pluginName, OptionalPluginPresence presence, ProtectionProbe delegate) {
        if (pluginName == null || pluginName.isBlank()) {
            throw new IllegalArgumentException("pluginName must be non-blank");
        }
        this.pluginName = pluginName;
        this.presence = Objects.requireNonNull(presence, "presence");
        this.delegate = delegate;
    }

    public String pluginName() {
        return pluginName;
    }

    public OptionalPluginPresence presence() {
        return presence;
    }

    public ProtectionDecision evaluate(ProtectionQuery query) {
        Objects.requireNonNull(query, "query");
        if (presence.isAbsent()) {
            return ProtectionDecision.ALLOW;
        }
        if (!presence.isInstalledEnabled() || delegate == null) {
            return ProtectionDecision.UNKNOWN;
        }
        try {
            ProtectionDecision decision = delegate.evaluate(query);
            return decision == null ? ProtectionDecision.UNKNOWN : decision;
        } catch (RuntimeException ex) {
            return ProtectionDecision.UNKNOWN;
        }
    }
}
