package dev.fugu.blocks.compat;

/**
 * Presence state of an optional (softdepend) plugin (B-233b design 1.1, three-state rule):
 * <ol>
 *   <li>{@link #NOT_INSTALLED} — JAR absent AND plugin-manager absent (both agree),</li>
 *   <li>{@link #INSTALLED_ENABLED} — installed and normally enabled,</li>
 *   <li>{@link #INSTALLED_NOT_ENABLED} / {@link #INSTALLED_INVALID} — installed but
 *       enable-failed, stopped midway, type-mismatched, or undetectable.</li>
 * </ol>
 * States 2/3 must never be conflated with state 1: an installed-but-broken plugin is a
 * fail-closed dependency-invalid condition, not an absence.
 */
public enum OptionalPluginPresence {
    NOT_INSTALLED,
    INSTALLED_ENABLED,
    INSTALLED_NOT_ENABLED,
    INSTALLED_INVALID;

    public boolean isAbsent() {
        return this == NOT_INSTALLED;
    }

    public boolean isInstalledEnabled() {
        return this == INSTALLED_ENABLED;
    }

    /** True when integration with this plugin must fail closed (invalid or not enabled). */
    public boolean isFailClosedInvalid() {
        return this == INSTALLED_NOT_ENABLED || this == INSTALLED_INVALID;
    }
}
