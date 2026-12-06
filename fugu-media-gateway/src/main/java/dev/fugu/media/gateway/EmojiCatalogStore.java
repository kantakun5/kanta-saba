package dev.fugu.media.gateway;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Thread-safe allowlist of Discord custom emoji IDs synced from Paper.
 * Stores only emoji snowflake ID -> animated flag and catalog version (no guild IDs, no CDN URLs).
 */
public final class EmojiCatalogStore {
    public static final int MAX_ENTRIES = 2000;
    private static final Pattern SNOWFLAKE = Pattern.compile("^\\d{17,20}$");

    public record Entry(String id, boolean animated) {}

    public record Snapshot(String version, Map<String, Boolean> entries) {
        public Snapshot {
            version = Objects.requireNonNullElse(version, "");
            entries = Map.copyOf(entries);
        }
    }

    private volatile Snapshot snapshot = new Snapshot("", Map.of());

    public static boolean isValidId(String id) {
        return id != null && SNOWFLAKE.matcher(id).matches();
    }

    public void replace(String version, Map<String, Boolean> entries) {
        if (version == null) {
            throw new IllegalArgumentException("version must not be null");
        }
        if (entries == null) {
            throw new IllegalArgumentException("entries must not be null");
        }
        if (entries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("too many emoji entries: " + entries.size());
        }
        for (Map.Entry<String, Boolean> e : entries.entrySet()) {
            if (!isValidId(e.getKey()) || e.getValue() == null) {
                throw new IllegalArgumentException("invalid emoji entry");
            }
        }
        this.snapshot = new Snapshot(version, entries);
    }

    public Optional<Entry> get(String id) {
        if (!isValidId(id)) {
            return Optional.empty();
        }
        Boolean animated = snapshot.entries().get(id);
        return animated == null ? Optional.empty() : Optional.of(new Entry(id, animated));
    }

    public boolean contains(String id) {
        return isValidId(id) && snapshot.entries().containsKey(id);
    }

    public int size() {
        return snapshot.entries().size();
    }

    public String version() {
        return snapshot.version();
    }

    public Snapshot snapshot() {
        return snapshot;
    }
}
