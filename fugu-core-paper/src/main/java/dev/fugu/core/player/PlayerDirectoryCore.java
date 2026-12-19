package dev.fugu.core.player;

import dev.fugu.api.tab.TabDirectory;
import dev.fugu.api.tab.TabDirectoryEntry;
import dev.fugu.api.tab.TabDirectoryLookup;
import dev.fugu.api.tab.TabDirectoryResolution;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Core-owned offline player index (B-134 V16). It is built only from login/quit events, never from
 * playerdata, and it never fabricates an entry: an id that never joined after V16 is NOT_FOUND even
 * while that player is online.
 *
 * <p>All database work runs through the single SQLite writer, so an upsert from login and a search
 * from a command cannot interleave. Search only trusts exact-then-prefix current names; old names
 * and ambiguous prefixes are not guessed. Timestamps never move backwards: a skewed-clock login or
 * quit cannot lower {@code last_seen_utc} below {@code first_seen_utc} (SQL {@code MAX} on write).
 * The current name still follows the newest login event.
 */
public final class PlayerDirectoryCore implements TabDirectory {
    private final SingleWriterSqliteEngine engine;

    public PlayerDirectoryCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    /**
     * Login upsert: inserts the first sighting, otherwise refreshes the current name and last seen.
     * {@code first_seen_utc} is never moved. Blocking variant for commands and tests.
     */
    public void recordSeen(UUID playerId, String currentName, long seenAtEpochMs) {
        engine.submitAndJoin(
                () -> {
                    upsertLocked(playerId, currentName, seenAtEpochMs);
                    return null;
                });
    }

    /** Non-blocking login upsert, so a join never waits on SQLite on the server thread. */
    public CompletableFuture<Void> submitSeen(UUID playerId, String currentName, long seenAtEpochMs) {
        return engine.submit(
                () -> {
                    upsertLocked(playerId, currentName, seenAtEpochMs);
                    return null;
                });
    }

    /**
     * Quit update. A missing row stays missing: quit never creates an entry and never backfills.
     * Blocking variant for commands and tests.
     */
    public void recordLastSeen(UUID playerId, long seenAtEpochMs) {
        engine.submitAndJoin(
                () -> {
                    touchLocked(playerId, seenAtEpochMs);
                    return null;
                });
    }

    /** Non-blocking quit update. */
    public CompletableFuture<Void> submitLastSeen(UUID playerId, long seenAtEpochMs) {
        return engine.submit(
                () -> {
                    touchLocked(playerId, seenAtEpochMs);
                    return null;
                });
    }

    @Override
    public TabDirectoryLookup lookup(UUID playerId) {
        if (playerId == null) {
            return TabDirectoryLookup.notFound();
        }
        try {
            return engine.submitAndJoin(() -> lookupLocked(playerId));
        } catch (RuntimeException ex) {
            return TabDirectoryLookup.unavailable();
        }
    }

    @Override
    public List<TabDirectoryEntry> searchByName(String namePrefix, int limit) {
        int capped = TabDirectory.clampLimit(limit);
        if (capped == 0) {
            return List.of();
        }
        final String prefix;
        try {
            prefix = TabDirectory.normalizeNamePrefix(namePrefix);
        } catch (IllegalArgumentException ex) {
            return List.of();
        }
        try {
            return engine.submitAndJoin(() -> searchLocked(prefix, capped));
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    /**
     * Name resolution with exact-match priority in SQL. The default interface method would classify
     * exact hits after a limited prefix scan, so a common prefix could push an old exact name out of
     * the window and turn it into a wrong AMBIGUOUS/NOT_FOUND. This override keeps one contract with
     * {@link TabDirectory#chooseResolution}: one exact hit wins, several are AMBIGUOUS, then prefix.
     */
    @Override
    public TabDirectoryResolution resolve(String nameOrUuid) {
        try {
            return engine.submitAndJoin(() -> resolveLocked(nameOrUuid));
        } catch (RuntimeException ex) {
            return TabDirectoryResolution.unavailable();
        }
    }

    /** Number of indexed players, for admin diagnostics only. -1 when the index is unavailable. */
    public int indexedCount() {
        try {
            return engine.submitAndJoin(
                    () -> {
                        try (PreparedStatement ps =
                                        engine.connection()
                                                .prepareStatement(
                                                        "SELECT COUNT(*) FROM player_directory");
                                ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            return rs.getInt(1);
                        }
                    });
        } catch (RuntimeException ex) {
            return -1;
        }
    }

    private void upsertLocked(UUID playerId, String currentName, long seenAtEpochMs) throws SQLException {
        Objects.requireNonNull(playerId, "playerId");
        String name = requireName(currentName);
        long at = normalizeTimestamp(seenAtEpochMs);
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO player_directory
                          (player_uuid, current_name, name_lower, first_seen_utc, last_seen_utc, updated_utc)
                        VALUES (?, ?, ?, ?, ?, ?)
                        ON CONFLICT(player_uuid) DO UPDATE SET
                          current_name = excluded.current_name,
                          name_lower = excluded.name_lower,
                          last_seen_utc = MAX(player_directory.last_seen_utc, excluded.last_seen_utc),
                          updated_utc = MAX(player_directory.updated_utc, excluded.updated_utc)
                        """)) {
            ps.setString(1, playerId.toString());
            ps.setString(2, name);
            ps.setString(3, name.toLowerCase(java.util.Locale.ROOT));
            ps.setLong(4, at);
            ps.setLong(5, at);
            ps.setLong(6, at);
            ps.executeUpdate();
        }
    }

    private void touchLocked(UUID playerId, long seenAtEpochMs) throws SQLException {
        Objects.requireNonNull(playerId, "playerId");
        long at = normalizeTimestamp(seenAtEpochMs);
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        UPDATE player_directory
                        SET last_seen_utc = MAX(last_seen_utc, ?), updated_utc = MAX(updated_utc, ?)
                        WHERE player_uuid = ?
                        """)) {
            ps.setLong(1, at);
            ps.setLong(2, at);
            ps.setString(3, playerId.toString());
            ps.executeUpdate();
        }
    }

    private TabDirectoryLookup lookupLocked(UUID playerId) throws SQLException {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT player_uuid, current_name, first_seen_utc, last_seen_utc
                        FROM player_directory
                        WHERE player_uuid = ?
                        """)) {
            ps.setString(1, playerId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return TabDirectoryLookup.notFound();
                }
                return TabDirectoryLookup.ok(readEntry(rs));
            }
        }
    }

    private List<TabDirectoryEntry> searchLocked(String namePrefix, int limit) throws SQLException {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT player_uuid, current_name, first_seen_utc, last_seen_utc
                        FROM player_directory
                        WHERE name_lower LIKE ? ESCAPE '\\'
                        ORDER BY last_seen_utc DESC, player_uuid ASC
                        LIMIT ?
                        """)) {
            ps.setString(1, escapeLike(namePrefix) + "%");
            ps.setInt(2, limit);
            return readEntries(ps);
        }
    }

    private TabDirectoryResolution resolveLocked(String nameOrUuid) throws SQLException {
        Optional<UUID> uuid = TabDirectory.parseUuid(nameOrUuid);
        if (uuid.isPresent()) {
            TabDirectoryLookup lookup = lookupLocked(uuid.orElseThrow());
            return switch (lookup.status()) {
                case OK -> TabDirectoryResolution.ok(lookup.entry().orElseThrow());
                case NOT_FOUND -> TabDirectoryResolution.notFound();
                case UNAVAILABLE -> TabDirectoryResolution.unavailable();
                case AMBIGUOUS -> TabDirectoryResolution.unavailable();
            };
        }
        if (nameOrUuid == null) {
            return TabDirectoryResolution.notFound();
        }
        final String prefix;
        try {
            prefix = TabDirectory.normalizeNamePrefix(nameOrUuid.strip());
        } catch (IllegalArgumentException ex) {
            return TabDirectoryResolution.notFound();
        }
        List<TabDirectoryEntry> exact = exactLocked(prefix);
        if (exact.size() == 1) {
            return TabDirectoryResolution.ok(exact.get(0));
        }
        if (exact.size() > 1) {
            return TabDirectoryResolution.ambiguous(exact);
        }
        return TabDirectory.chooseResolution(
                List.of(), searchLocked(prefix, TabDirectory.MAX_SEARCH_LIMIT));
    }

    private List<TabDirectoryEntry> exactLocked(String nameLower) throws SQLException {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT player_uuid, current_name, first_seen_utc, last_seen_utc
                        FROM player_directory
                        WHERE name_lower = ?
                        ORDER BY last_seen_utc DESC, player_uuid ASC
                        LIMIT 2
                        """)) {
            ps.setString(1, nameLower);
            return readEntries(ps);
        }
    }

    private static List<TabDirectoryEntry> readEntries(PreparedStatement ps) throws SQLException {
        List<TabDirectoryEntry> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(readEntry(rs));
            }
        }
        return List.copyOf(out);
    }

    private static TabDirectoryEntry readEntry(ResultSet rs) throws SQLException {
        UUID id;
        try {
            id = UUID.fromString(rs.getString("player_uuid"));
        } catch (IllegalArgumentException ex) {
            throw new SQLException("player_directory has a non-UUID key", ex);
        }
        return new TabDirectoryEntry(
                id,
                rs.getString("current_name"),
                rs.getLong("first_seen_utc"),
                rs.getLong("last_seen_utc"));
    }

    /** LIKE treats {@code _} and {@code %} as wildcards; names may contain {@code _}. */
    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static long normalizeTimestamp(long epochMs) {
        return epochMs > 0 ? epochMs : System.currentTimeMillis();
    }

    private static String requireName(String currentName) {
        String name = currentName == null ? "" : currentName.strip();
        if (name.isEmpty() || name.length() > TabDirectory.MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("player name must be 1-16 chars");
        }
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            boolean allowed =
                    (ch >= 'a' && ch <= 'z')
                            || (ch >= 'A' && ch <= 'Z')
                            || (ch >= '0' && ch <= '9')
                            || ch == '_';
            if (!allowed) {
                throw new IllegalArgumentException("illegal player name: " + currentName);
            }
        }
        return name;
    }
}
