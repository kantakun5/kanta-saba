package dev.fugu.companion.client.combat;

import java.util.Optional;

/**
 * Single-slot pre-input buffer with a 220ms grace window. Retains only the most recent buffered
 * action and automatically drops expired entries.
 */
public final class CombatInputBuffer {
    public static final long DEFAULT_WINDOW_MS = 220L;
    public static final long DEFAULT_RECOVERY_WINDOW_MS = 180L;

    private final long windowMs;
    private String pendingAction;
    private long bufferedAtMs;
    private long activeWindowMs;

    public CombatInputBuffer() {
        this(DEFAULT_WINDOW_MS);
    }

    public CombatInputBuffer(long windowMs) {
        if (windowMs <= 0L) {
            throw new IllegalArgumentException("windowMs must be positive");
        }
        this.windowMs = windowMs;
        this.activeWindowMs = windowMs;
    }

    public synchronized void buffer(String action, long nowMs) {
        buffer(action, nowMs, this.windowMs);
    }

    public synchronized void buffer(String action, long nowMs, long windowMs) {
        if (action == null || action.isBlank()) {
            return;
        }
        if (windowMs <= 0L) {
            throw new IllegalArgumentException("windowMs must be positive");
        }
        this.pendingAction = action;
        this.bufferedAtMs = nowMs;
        this.activeWindowMs = windowMs;
    }

    public static boolean shouldBufferForMotion(long remainingActiveMs) {
        return remainingActiveMs > 0L && remainingActiveMs <= DEFAULT_RECOVERY_WINDOW_MS;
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
        activeWindowMs = windowMs;
        return Optional.of(action);
    }

    public synchronized boolean hasPending(long nowMs) {
        pruneIfExpired(nowMs);
        return pendingAction != null;
    }

    public synchronized void clear() {
        pendingAction = null;
        bufferedAtMs = 0L;
        activeWindowMs = windowMs;
    }

    private void pruneIfExpired(long nowMs) {
        if (pendingAction == null) {
            return;
        }
        long age = nowMs - bufferedAtMs;
        if (age < 0L || age > activeWindowMs) {
            pendingAction = null;
            bufferedAtMs = 0L;
            activeWindowMs = windowMs;
        }
    }
}
