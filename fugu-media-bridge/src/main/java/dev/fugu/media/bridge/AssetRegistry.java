package dev.fugu.media.bridge;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Metadata-only registry of Companion-reported uploads (no image bytes). */
public final class AssetRegistry {
    public record Entry(String assetId, UUID playerId, String playerName, long notedAtEpochMs) {}

    public enum NoteResult {
        ADDED,
        ALREADY_OWNED,
        OWNED_BY_OTHER
    }

    private final Map<String, Entry> byId = new ConcurrentHashMap<>();

    /**
     * Records an asset. The first owner wins; a later caller cannot take over the asset.
     */
    public NoteResult note(String assetId, UUID playerId, String playerName) {
        Entry next = new Entry(assetId, playerId, playerName, System.currentTimeMillis());
        Entry existing = byId.putIfAbsent(assetId, next);
        if (existing == null) {
            return NoteResult.ADDED;
        }
        return existing.playerId().equals(playerId)
                ? NoteResult.ALREADY_OWNED
                : NoteResult.OWNED_BY_OTHER;
    }

    public Optional<Entry> get(String assetId) {
        if (assetId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byId.get(assetId));
    }

    public boolean forget(String assetId) {
        if (assetId == null) {
            return false;
        }
        return byId.remove(assetId) != null;
    }

    public int size() {
        return byId.size();
    }

    public List<Entry> recentEntries(int limit) {
        if (limit <= 0) {
            return List.of();
        }
        return byId.values().stream()
                .sorted(Comparator.comparingLong(Entry::notedAtEpochMs).reversed())
                .limit(limit)
                .toList();
    }
}
