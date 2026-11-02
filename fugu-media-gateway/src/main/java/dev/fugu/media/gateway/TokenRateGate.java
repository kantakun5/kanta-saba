package dev.fugu.media.gateway;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Small fixed-window limiter for token minting / uploads. Keys are player subjects. */
final class TokenRateGate {
    private record Window(long startMs, int count) {}

    private final int maxPerWindow;
    private final long windowMs;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    TokenRateGate(int maxPerWindow, long windowMs) {
        this.maxPerWindow = Math.max(1, maxPerWindow);
        this.windowMs = Math.max(1L, windowMs);
    }

    boolean allow(String key, long nowMs) {
        if (key == null || key.isBlank()) {
            return false;
        }
        if (windows.size() > 10_000) {
            windows.clear();
        }
        Window next =
                windows.compute(
                        key,
                        (k, current) -> {
                            if (current == null || nowMs - current.startMs() >= windowMs) {
                                return new Window(nowMs, 1);
                            }
                            return new Window(current.startMs(), current.count() + 1);
                        });
        return next.count() <= maxPerWindow;
    }

    int size() {
        return windows.size();
    }
}
