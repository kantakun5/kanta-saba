package dev.fugu.media.bridge;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Metadata-only registry of Companion-reported uploads (no image bytes). */
public final class AssetRegistry {
    public record Entry(String assetId, UUID playerId, String playerName, long notedAtEpochMs) {}

    private final Map<String, Entry> byId = new ConcurrentHashMap<>();

    public void note(String assetId, UUID playerId, String playerName) {
        byId.put(assetId, new Entry(assetId, playerId, playerName, System.currentTimeMillis()));
    }

    public Optional<Entry> get(String assetId) {
        return Optional.ofNullable(byId.get(assetId));
    }

    public boolean forget(String assetId) {
        return byId.remove(assetId) != null;
    }

    public int size() {
        return byId.size();
    }
}
