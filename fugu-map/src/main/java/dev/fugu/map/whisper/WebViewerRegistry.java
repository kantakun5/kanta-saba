package dev.fugu.map.whisper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry of authenticated web-map viewers (filled by the gateway side via the
 * plugin wiring whenever a web session subscribes/unsubscribes).
 */
public final class WebViewerRegistry {

    public record WebViewer(UUID uuid, String name) {
        public WebViewer {
            Objects.requireNonNull(uuid, "uuid");
            Objects.requireNonNull(name, "name");
        }
    }

    private final ConcurrentHashMap<UUID, WebViewer> byUuid = new ConcurrentHashMap<>();

    public void register(UUID uuid, String name) {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(name, "name");
        byUuid.put(uuid, new WebViewer(uuid, name));
    }

    public void unregister(UUID uuid) {
        if (uuid != null) {
            byUuid.remove(uuid);
        }
    }

    public boolean isViewing(UUID uuid) {
        return uuid != null && byUuid.containsKey(uuid);
    }

    public Optional<WebViewer> findByUuid(UUID uuid) {
        return uuid == null ? Optional.empty() : Optional.ofNullable(byUuid.get(uuid));
    }

    public Optional<WebViewer> findByName(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        for (WebViewer viewer : byUuid.values()) {
            if (viewer.name().equalsIgnoreCase(name)) {
                return Optional.of(viewer);
            }
        }
        return Optional.empty();
    }

    /** Immutable snapshot sorted by name (stable completion/dispatch order). */
    public List<WebViewer> snapshot() {
        List<WebViewer> out = new ArrayList<>(byUuid.values());
        out.sort(Comparator.comparing(WebViewer::name, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(out);
    }

    public List<String> names() {
        return snapshot().stream().map(WebViewer::name).toList();
    }

    /** Immutable copy of all currently-viewing UUIDs (extra-viewer supplier for the tracker). */
    public Set<UUID> allViewerUuids() {
        return Set.copyOf(new HashSet<>(byUuid.keySet()));
    }

    public void clear() {
        byUuid.clear();
    }

    public int size() {
        return byUuid.size();
    }
}
