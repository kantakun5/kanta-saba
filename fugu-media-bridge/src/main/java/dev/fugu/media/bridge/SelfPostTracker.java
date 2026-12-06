package dev.fugu.media.bridge;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Bounded, thread-safe TTL tracker of recent Discord webhook posts sent by this bridge
 * so DiscordSRV echoes are suppressed without hiding genuine Discord user uploads.
 */
public final class SelfPostTracker {
    public static final long DEFAULT_TTL_MS = 60_000L;
    public static final int MAX_ENTRIES = 128;

    private final long ttlMs;
    private final int maxEntries;
    private final LongSupplier clock;
    private final Map<String, Long> entries = new LinkedHashMap<>();

    public SelfPostTracker() {
        this(DEFAULT_TTL_MS, MAX_ENTRIES, System::currentTimeMillis);
    }

    SelfPostTracker(long ttlMs, int maxEntries, LongSupplier clock) {
        this.ttlMs = Math.max(1L, ttlMs);
        this.maxEntries = Math.max(1, maxEntries);
        this.clock = clock;
    }

    public void recordCaption(String caption) {
        if (caption == null || caption.isBlank()) {
            return;
        }
        put("c:" + caption.trim());
    }

    public boolean hasRecentCaption(String content) {
        if (content == null || content.isBlank()) {
            return false;
        }
        return contains("c:" + content.trim());
    }

    public void recordUrl(String url) {
        String normalized = DiscordAttachmentFilter.normalizeUrl(url);
        if (normalized.isEmpty()) {
            return;
        }
        put("u:" + normalized);
    }

    public boolean isRecentUrl(String url) {
        String normalized = DiscordAttachmentFilter.normalizeUrl(url);
        if (normalized.isEmpty()) {
            return false;
        }
        return contains("u:" + normalized);
    }

    public synchronized int size() {
        purgeExpired(clock.getAsLong());
        return entries.size();
    }

    private synchronized void put(String key) {
        long now = clock.getAsLong();
        purgeExpired(now);
        entries.remove(key);
        while (entries.size() >= maxEntries) {
            Iterator<String> it = entries.keySet().iterator();
            if (!it.hasNext()) {
                break;
            }
            it.next();
            it.remove();
        }
        entries.put(key, now + ttlMs);
    }

    private synchronized boolean contains(String key) {
        long now = clock.getAsLong();
        purgeExpired(now);
        Long expiresAt = entries.get(key);
        return expiresAt != null && expiresAt > now;
    }

    private void purgeExpired(long now) {
        Iterator<Map.Entry<String, Long>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue() <= now) {
                it.remove();
            }
        }
    }
}
