package dev.fugu.qol.store;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Personal feature preferences backed by {@code player_prefs} (B-243a §3.2).
 *
 * <p>Contract: an absent row means the feature default (ON for every personal toggle). The first
 * write for a {@code (player, feature)} pair is {@code INSERT ... ON CONFLICT DO NOTHING} with
 * {@code pref_gen = 1}; every later write is a strict compare-and-set
 * {@code UPDATE ... WHERE pref_gen = expected} whose update count must be exactly 1, so a stale
 * (late-arriving) writer is rejected instead of silently overwriting a newer toggle.
 *
 * <p>All SQL runs on the {@link QolDatabase} single writer thread (one transaction per call);
 * reads for gameplay come from an in-memory cache primed by {@link #loadAndCache(UUID)} so the
 * main thread never blocks on SQLite.
 */
public final class PlayerPrefsStore {

    /** One persisted preference row. {@code featureKey} is {@link QolConfig.Feature#configKey()}. */
    public record PrefRow(String featureKey, boolean enabled, long prefGen, long updatedMs) {}

    private final QolDatabase database;
    /** playerId -> (featureKey -> row). Absence of an entry means "default ON". */
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, PrefRow>> cache = new ConcurrentHashMap<>();

    public PlayerPrefsStore(QolDatabase database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    public QolDatabase database() {
        return database;
    }

    /** Canonical feature key used in {@code player_prefs.feature_key}. */
    public static String featureKey(QolConfig.Feature feature) {
        return Objects.requireNonNull(feature, "feature").configKey();
    }

    static String requireFeatureKey(String featureKey) {
        if (featureKey == null || QolConfig.Feature.byConfigKey(featureKey) == null) {
            throw new IllegalArgumentException("unknown feature key: " + featureKey);
        }
        return featureKey;
    }

    /**
     * Cached preference for gameplay checks: {@code true} (default ON) when no row is cached for
     * the pair, otherwise the cached {@code enabled} value. Never touches SQL.
     */
    public boolean isEnabled(UUID playerId, QolConfig.Feature feature) {
        return isEnabled(playerId, featureKey(feature));
    }

    public boolean isEnabled(UUID playerId, String featureKey) {
        requireFeatureKey(featureKey);
        if (playerId == null) {
            return true;
        }
        ConcurrentHashMap<String, PrefRow> byFeature = cache.get(playerId);
        if (byFeature == null) {
            return true;
        }
        PrefRow row = byFeature.get(featureKey);
        return row == null || row.enabled();
    }

    /** Cached row if present (empty = default ON, nothing persisted yet). */
    public Optional<PrefRow> cached(UUID playerId, QolConfig.Feature feature) {
        if (playerId == null) {
            return Optional.empty();
        }
        ConcurrentHashMap<String, PrefRow> byFeature = cache.get(playerId);
        return byFeature == null ? Optional.empty() : Optional.ofNullable(byFeature.get(featureKey(feature)));
    }

    /** Loads every persisted row of a player from the DB and replaces the cache slice. */
    public CompletableFuture<Map<String, PrefRow>> loadAndCache(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return database
                .call(conn -> readAll(conn, playerId))
                .thenApply(
                        rows -> {
                            ConcurrentHashMap<String, PrefRow> slice = new ConcurrentHashMap<>(rows);
                            cache.put(playerId, slice);
                            return Map.copyOf(rows);
                        });
    }

    /** Async fresh read (writer thread); also refreshes the cache. Empty = default ON. */
    public CompletableFuture<Optional<PrefRow>> find(UUID playerId, QolConfig.Feature feature) {
        return find(playerId, featureKey(feature));
    }

    public CompletableFuture<Optional<PrefRow>> find(UUID playerId, String featureKey) {
        Objects.requireNonNull(playerId, "playerId");
        requireFeatureKey(featureKey);
        return database.call(conn -> readOne(conn, playerId, featureKey)).thenApply(row -> {
            cache.computeIfAbsent(playerId, ignored -> new ConcurrentHashMap<>());
            if (row.isPresent()) {
                cache.get(playerId).put(featureKey, row.get());
            } else {
                cache.get(playerId).remove(featureKey);
            }
            return row;
        });
    }

    /**
     * Read-modify-write toggle inside one writer transaction: reads the current {@code pref_gen}
     * (0 when absent) and applies the strict CAS with {@code pref_gen + 1}. Returns {@code true}
     * iff the CAS update count was exactly 1.
     */
    public CompletableFuture<Boolean> setEnabled(UUID playerId, QolConfig.Feature feature, boolean enabled) {
        return setEnabled(playerId, featureKey(feature), enabled, System.currentTimeMillis());
    }

    public CompletableFuture<Boolean> setEnabled(UUID playerId, String featureKey, boolean enabled) {
        return setEnabled(playerId, featureKey, enabled, System.currentTimeMillis());
    }

    public CompletableFuture<Boolean> setEnabled(UUID playerId, String featureKey, boolean enabled, long nowMs) {
        Objects.requireNonNull(playerId, "playerId");
        requireFeatureKey(featureKey);
        // Cache the committed row directly from the CAS result (known gen = expected+1):
        // a follow-up re-read can fail and would leave the cache stale, so it is not used.
        return database
                .call(
                        conn -> {
                            long currentGen = readGen(conn, playerId, featureKey);
                            return casSetRow(conn, playerId, featureKey, enabled, currentGen, nowMs);
                        })
                .thenApply(
                        row -> {
                            if (row != null) {
                                cacheRow(playerId, row);
                                return true;
                            }
                            return false;
                        });
    }

    /** Reflects a committed CAS row into the in-memory cache (no DB re-read involved). */
    private void cacheRow(UUID playerId, PrefRow row) {
        cache.computeIfAbsent(playerId, ignored -> new ConcurrentHashMap<>()).put(row.featureKey(), row);
    }

    /**
     * Strict CAS write with an explicit expected generation: {@code expectedGen == 0} inserts with
     * {@code pref_gen = 1} ({@code ON CONFLICT DO NOTHING}); otherwise updates only the row whose
     * {@code pref_gen} still equals {@code expectedGen}, stamping {@code expectedGen + 1}.
     * Returns {@code true} iff exactly one row was written.
     */
    public CompletableFuture<Boolean> setEnabledCas(
            UUID playerId, QolConfig.Feature feature, boolean enabled, long expectedGen) {
        return setEnabledCas(playerId, featureKey(feature), enabled, expectedGen, System.currentTimeMillis());
    }

    public CompletableFuture<Boolean> setEnabledCas(
            UUID playerId, String featureKey, boolean enabled, long expectedGen, long nowMs) {
        Objects.requireNonNull(playerId, "playerId");
        requireFeatureKey(featureKey);
        if (expectedGen < 0L) {
            throw new IllegalArgumentException("expectedGen must be >= 0: " + expectedGen);
        }
        return database
                .call(conn -> casSetRow(conn, playerId, featureKey, enabled, expectedGen, nowMs))
                .thenApply(
                        row -> {
                            if (row != null) {
                                cacheRow(playerId, row);
                                return true;
                            }
                            return false;
                        });
    }

    /**
     * The strict CAS primitive, executed inside the caller's transaction (single writer thread).
     * Package-visible for unit tests that drive it through {@link QolDatabase#call}.
     */
    static boolean casSet(
            Connection conn, UUID playerId, String featureKey, boolean enabled, long expectedGen, long nowMs)
            throws Exception {
        return casSetRow(conn, playerId, featureKey, enabled, expectedGen, nowMs) != null;
    }

    /**
     * Row-returning CAS primitive: returns the committed row ({@code pref_gen = expectedGen + 1},
     * or {@code 1} for a first write) when exactly one row was written, {@code null} when the CAS
     * lost. Callers cache this row directly instead of re-reading.
     */
    static PrefRow casSetRow(
            Connection conn, UUID playerId, String featureKey, boolean enabled, long expectedGen, long nowMs)
            throws Exception {
        requireFeatureKey(featureKey);
        String playerUuid = playerId.toString();
        int rows;
        if (expectedGen == 0L) {
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "INSERT INTO player_prefs(player_uuid, feature_key, enabled, pref_gen, updated_ms)"
                                    + " VALUES (?, ?, ?, 1, ?) ON CONFLICT(player_uuid, feature_key) DO NOTHING")) {
                ps.setString(1, playerUuid);
                ps.setString(2, featureKey);
                ps.setInt(3, enabled ? 1 : 0);
                ps.setLong(4, nowMs);
                rows = ps.executeUpdate();
            }
        } else {
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "UPDATE player_prefs SET enabled = ?, pref_gen = ?, updated_ms = ?"
                                    + " WHERE player_uuid = ? AND feature_key = ? AND pref_gen = ?")) {
                ps.setInt(1, enabled ? 1 : 0);
                ps.setLong(2, expectedGen + 1L);
                ps.setLong(3, nowMs);
                ps.setString(4, playerUuid);
                ps.setString(5, featureKey);
                ps.setLong(6, expectedGen);
                rows = ps.executeUpdate();
            }
        }
        if (rows != 1) {
            return null;
        }
        long committedGen = expectedGen == 0L ? 1L : expectedGen + 1L;
        return new PrefRow(featureKey, enabled, committedGen, nowMs);
    }

    static long readGen(Connection conn, UUID playerId, String featureKey) throws Exception {
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT pref_gen FROM player_prefs WHERE player_uuid = ? AND feature_key = ?")) {
            ps.setString(1, playerId.toString());
            ps.setString(2, featureKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    static Optional<PrefRow> readOne(Connection conn, UUID playerId, String featureKey) throws Exception {
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT feature_key, enabled, pref_gen, updated_ms FROM player_prefs"
                                + " WHERE player_uuid = ? AND feature_key = ?")) {
            ps.setString(1, playerId.toString());
            ps.setString(2, featureKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(
                        new PrefRow(rs.getString(1), rs.getInt(2) == 1, rs.getLong(3), rs.getLong(4)));
            }
        }
    }

    static Map<String, PrefRow> readAll(Connection conn, UUID playerId) throws Exception {
        Map<String, PrefRow> rows = new LinkedHashMap<>();
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT feature_key, enabled, pref_gen, updated_ms FROM player_prefs"
                                + " WHERE player_uuid = ? ORDER BY feature_key")) {
            ps.setString(1, playerId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    PrefRow row =
                            new PrefRow(rs.getString(1), rs.getInt(2) == 1, rs.getLong(3), rs.getLong(4));
                    rows.put(row.featureKey(), row);
                }
            }
        }
        return rows;
    }

    /** Drops the cache slice (player quit); persisted rows are untouched. */
    public void forget(UUID playerId) {
        if (playerId != null) {
            cache.remove(playerId);
        }
    }
}
