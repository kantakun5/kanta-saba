package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Immutable, read-only TAB view built on the Bukkit main thread. Placeholder and detail reads only
 * touch this object (or the provider registry), never {@code Bukkit.getPlayer} or a world.
 *
 * <p>{@code coordinates} is already masked by {@link TabCoordinatePolicy}. A row for a concealed
 * player carries no coordinates at all.
 */
public final class TabSnapshot {
    public record Row(
            UUID playerId,
            String name,
            boolean concealed,
            TabFieldValue coordinates,
            String publicWorldName) {
        public Row(UUID playerId, String name, boolean concealed, TabFieldValue coordinates) {
            this(playerId, name, concealed, coordinates, null);
        }

        public Row {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(coordinates, "coordinates");
            if (name.isBlank()) {
                throw new IllegalArgumentException("name must not be blank");
            }
            if (coordinates.kind() != TabFieldKind.COORDINATES) {
                throw new IllegalArgumentException("row coordinates must be COORDINATES");
            }
            if (concealed && coordinates.hasValue()) {
                throw new IllegalArgumentException(
                        "concealed rows must not carry coordinates: " + playerId);
            }
            if (concealed && publicWorldName != null) {
                throw new IllegalArgumentException(
                        "concealed rows must not carry publicWorldName: " + playerId);
            }
            if (publicWorldName != null && publicWorldName.isBlank()) {
                publicWorldName = null;
            }
        }
    }

    public static final TabSnapshot EMPTY = new TabSnapshot(Map.of(), 0L, 0L);

    private final Map<UUID, Row> rows;
    private final long builtAtEpochMs;
    private final long generation;

    public TabSnapshot(Map<UUID, Row> rows, long builtAtEpochMs, long generation) {
        this.rows = Map.copyOf(Objects.requireNonNull(rows, "rows"));
        if (builtAtEpochMs < 0) {
            throw new IllegalArgumentException("builtAtEpochMs must be >= 0");
        }
        if (generation < 0) {
            throw new IllegalArgumentException("generation must be >= 0");
        }
        this.builtAtEpochMs = builtAtEpochMs;
        this.generation = generation;
    }

    public Map<UUID, Row> rows() {
        return rows;
    }

    public long builtAtEpochMs() {
        return builtAtEpochMs;
    }

    public long generation() {
        return generation;
    }

    public Optional<Row> row(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(rows.get(playerId));
    }

    public boolean online(UUID playerId) {
        return playerId != null && rows.containsKey(playerId);
    }

    public Optional<String> nameOf(UUID playerId) {
        return row(playerId).map(Row::name);
    }

    public List<UUID> onlineIds() {
        return List.copyOf(rows.keySet());
    }

    /** True for the empty snapshot and for a snapshot older than {@code ttlMillis}. */
    public boolean isStale(long nowEpochMs, long ttlMillis) {
        if (builtAtEpochMs <= 0) {
            return true;
        }
        long ttl = Math.max(0L, ttlMillis);
        long age = nowEpochMs - builtAtEpochMs;
        return age < 0 || age > ttl;
    }

    /**
     * Coordinates for a target. A visible value older than the TTL is downgraded to UNKNOWN so a
     * frozen snapshot cannot keep showing where someone used to be. Hidden stays hidden.
     */
    public TabFieldValue coordinates(UUID playerId, long nowEpochMs, long ttlMillis) {
        Optional<Row> row = row(playerId);
        if (row.isEmpty()) {
            return TabFieldValue.unknown(TabFieldKind.COORDINATES, Math.max(1L, nowEpochMs));
        }
        TabFieldValue value = row.orElseThrow().coordinates();
        if (value.hasValue() && !value.isFresh(nowEpochMs, ttlMillis)) {
            return TabFieldValue.unknown(TabFieldKind.COORDINATES, Math.max(1L, nowEpochMs));
        }
        return value;
    }
}
