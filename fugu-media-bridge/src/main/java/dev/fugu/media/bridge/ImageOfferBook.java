package dev.fugu.media.bridge;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Click-to-load offers. Holds CDN URLs, never image bytes. */
public final class ImageOfferBook {
    public static final int MAX_OFFERS = 128;

    public static final class Entry {
        private final String id;
        private final String author;
        private final String url;
        private final String dedupeKey;
        private final long expiresAtMs;
        private String assetId;

        Entry(String id, String author, String url, String dedupeKey, long expiresAtMs) {
            this.id = id;
            this.author = author;
            this.url = url;
            this.dedupeKey = dedupeKey;
            this.expiresAtMs = expiresAtMs;
        }

        public String id() {
            return id;
        }

        public String author() {
            return author;
        }

        public String url() {
            return url;
        }

        public long expiresAtMs() {
            return expiresAtMs;
        }

        public String assetId() {
            return assetId;
        }
    }

    public record Put(boolean duplicate, Entry entry) {}

    private final Map<String, Entry> byId = new LinkedHashMap<>();
    private final Map<String, String> idByKey = new LinkedHashMap<>();

    public synchronized Put put(String author, String url, long nowMs, long ttlMs) {
        purge(nowMs);
        String key = DiscordCdnUrls.parse(url).map(DiscordCdnUrls::dedupeKey).orElse(url);
        String existingId = idByKey.get(key);
        if (existingId != null) {
            Entry existing = byId.get(existingId);
            if (existing != null && existing.expiresAtMs > nowMs) {
                return new Put(true, existing);
            }
        }
        while (byId.size() >= MAX_OFFERS) {
            Iterator<String> it = byId.keySet().iterator();
            if (!it.hasNext()) {
                break;
            }
            drop(it.next());
        }
        String id = newId();
        Entry entry = new Entry(id, author, url, key, nowMs + Math.max(1L, ttlMs));
        byId.put(id, entry);
        idByKey.put(key, id);
        return new Put(false, entry);
    }

    public synchronized Optional<Entry> get(String id, long nowMs) {
        purge(nowMs);
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byId.get(id));
    }

    public synchronized boolean rememberAsset(String offerId, String assetId) {
        Entry entry = byId.get(offerId);
        if (entry == null || assetId == null || assetId.isBlank()) {
            return false;
        }
        entry.assetId = assetId;
        return true;
    }

    public synchronized int size() {
        return byId.size();
    }

    private void purge(long nowMs) {
        Iterator<Entry> it = byId.values().iterator();
        while (it.hasNext()) {
            Entry entry = it.next();
            if (entry.expiresAtMs <= nowMs) {
                idByKey.remove(entry.dedupeKey, entry.id);
                it.remove();
            }
        }
    }

    private void drop(String id) {
        Entry entry = byId.remove(id);
        if (entry != null) {
            idByKey.remove(entry.dedupeKey, entry.id);
        }
    }

    private String newId() {
        String id;
        do {
            id = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        } while (byId.containsKey(id));
        return id;
    }
}
