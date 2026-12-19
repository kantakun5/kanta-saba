package dev.fugu.api.qol;

/**
 * Whether a provider would override the vanilla respawn destination.
 *
 * <p>Mapping to the Q-17 wording used by respawn-right checks: {@link #NOT_OVERRIDDEN} corresponds
 * to Q-17 {@code ALLOWED} (the provider does not override the destination, so the vanilla/default
 * respawn may proceed); {@link #WILL_OVERRIDE} corresponds to Q-17 {@code DENIED} for the vanilla
 * destination (the provider will substitute its own return/respawn destination); and {@link
 * #UNKNOWN} means the provider could not decide (fail-closed: callers must not treat it as {@code
 * ALLOWED}).
 */
public enum RespawnRightDecision {
    /** Provider will not override the destination; equivalent to Q-17 {@code ALLOWED}. */
    NOT_OVERRIDDEN,
    /** Provider will override the vanilla destination with its own destination. */
    WILL_OVERRIDE,
    /** Undecidable / not ready; fail-closed, never equivalent to Q-17 {@code ALLOWED}. */
    UNKNOWN
}
