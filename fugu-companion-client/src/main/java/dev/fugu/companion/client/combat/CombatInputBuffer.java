package dev.fugu.companion.client.combat;

import java.util.Optional;

/**
 * Single-slot pre-input buffer with a 220ms grace window. Retains only the most recent buffered
 * action and automatically drops expired entries.
 */
public final class CombatInputBuffer {
    public static final long DEFAULT_WINDOW_MS = 220L;

    private final long windowMs;
    private String pendingAction;
    private long bufferedAtMs;

    public CombatInputBuffer() {
        this(DEFAULT_WINDOW_MS);
    }

    public CombatInputBuffer(long windowMs) {
        if (windowMs <= 0L) {
            throw new IllegalArgumentException("windowMs must be positive");
        }
        this.windowMs = windowMs;
    }

    public synchronized void buffer(String action, long nowMs) {
        if (action == null || action.isBlank()) {
            return;
        }
        this.pendingAction = action;
        this.bufferedAtMs = nowMs;
    }

    public synchronized Optional<String> peek(long nowMs) {
        pruneIfExpired(nowMs);
        return Optional.ofNullable(pendingAction);
    }

    public synchronized Optional<String> consume(long nowMs) {
        pruneIfExpired(nowMs);
        if (pendingAction == null) {
            return Optional.empty();
        }
        String action = pendingAction;
        pendingAction = null;
        bufferedAtMs = 0L;
        return Optional.of(action);
    }

    public synchronized boolean hasPending(long nowMs) {
        pruneIfExpired(nowMs);
        return pendingAction != null;
    }

    public synchronized void clear() {
        pendingAction = null;
        bufferedAtMs = 0L;
    }

    private void pruneIfExpired(long nowMs) {
        if (pendingAction == null) {
            return;
        }
        long age = nowMs - bufferedAtMs;
        if (age < 0L || age > windowMs) {
            pendingAction = null;
            bufferedAtMs = 0L;
        }
    }
}
