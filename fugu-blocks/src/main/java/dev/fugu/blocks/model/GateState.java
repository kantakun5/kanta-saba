package dev.fugu.blocks.model;

import java.util.Objects;

/**
 * Runtime admission gate state (B-233b design 2.2.1): {@code HALTED} outranks
 * {@code DRAINING} outranks {@code OPEN} without exception. {@code DRAINING} permits
 * only the same-boundary terminal/no-op closure, and any abnormality overwrites it
 * with the irreversible {@code HALTED} immediately.
 */
public enum GateState {
    OPEN,
    DRAINING,
    HALTED;

    /** Higher wins: HALTED (2) &gt; DRAINING (1) &gt; OPEN (0). */
    public int priority() {
        return switch (this) {
            case OPEN -> 0;
            case DRAINING -> 1;
            case HALTED -> 2;
        };
    }

    public static GateState highestPriority(GateState a, GateState b) {
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");
        return a.priority() >= b.priority() ? a : b;
    }

    public boolean isHalted() {
        return this == HALTED;
    }

    public boolean isDraining() {
        return this == DRAINING;
    }

    public boolean isOpen() {
        return this == OPEN;
    }
}
