package dev.fugu.api.blocks;

/**
 * Strictly separated lookup outcomes. NOT_FOUND means vanilla/unregistered (a definite
 * negative); UNLOADED / UNKNOWN / DELETED_TOMBSTONE describe an identified custom block
 * whose authoritative state is unavailable or terminal, and must fail closed.
 */
public enum LookupStatus {
    FOUND,
    NOT_FOUND,
    UNLOADED,
    UNKNOWN,
    DELETED_TOMBSTONE;

    /** True when an identified custom block must be treated as fail-closed. */
    public boolean isFailClosedRequired() {
        return this == UNLOADED || this == UNKNOWN || this == DELETED_TOMBSTONE;
    }

    public boolean isFound() {
        return this == FOUND;
    }
}
