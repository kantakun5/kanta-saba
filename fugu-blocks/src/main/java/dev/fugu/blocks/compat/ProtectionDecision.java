package dev.fugu.blocks.compat;

/**
 * Protection probe verdict. {@link #UNKNOWN} is fail-closed: callers must treat it
 * exactly like a denial for admission purposes, and must never downgrade it to allow.
 */
public enum ProtectionDecision {
    ALLOW,
    DENY,
    UNKNOWN;

    public boolean isAllow() {
        return this == ALLOW;
    }

    public boolean isDenyOrUnknown() {
        return this != ALLOW;
    }
}
