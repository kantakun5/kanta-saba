package dev.fugu.chatai.store;

import dev.fugu.chatai.ChatAiConfig;
import dev.fugu.chatai.knowledge.KnowledgeSearch;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Local conversation history (additional-design section 3): at most 100 complete turns / 200
 * rows per player, 365-day retention, and a per-player history generation that is bumped in
 * the same transaction as {@code /ai clear} so stale async work can never resurrect deleted
 * turns. History is never a factual source and is never sent on the external route.
 *
 * <p>Generation checks are re-read from the durable state row inside the serial task itself,
 * so submission/execution ordering on the single serial thread is the arbiter: work submitted
 * after a clear observes the new generation and is rejected as stale. Retention is applied as
 * a query cutoff on every read (expired rows never surface) and physically by
 * {@link #purgeExpiredAsync(long)}.
 */
public final class HistoryStore {

    private static final int MAX_RECENT_ROWS = 100;
    private static final int MAX_RELATED_ROWS = 5;
    private static final int MAX_DISPLAY_TURNS = 20;
    private static final long DAY_MS = 86_400_000L;

    private final ChatAiDatabase database;
    private final ChatAiConfig.History historyConfig;
    private final ConcurrentHashMap<UUID, Long> generations = new ConcurrentHashMap<>();

    public HistoryStore(ChatAiDatabase database, ChatAiConfig.History historyConfig) {
        this.database = database;
        this.historyConfig =
                historyConfig == null ? ChatAiConfig.defaults().history() : historyConfig;
    }

    /** Current in-memory generation for this player (0 before first load). */
    public long currentGeneration(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return generations.getOrDefault(playerId, 0L);
    }

    /** Refreshes the in-memory generation from the durable state row. */
    public CompletableFuture<Long> reloadGenerationAsync(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return database.callSerial(
                () -> {
                    long generation =
                            ChatAiDatabase.readHistoryGeneration(database.connection(), playerId);
                    generations.put(playerId, generation);
                    return generation;
                });
    }

    /** Newest rows for context; empty when {@code expectedGeneration} is stale. */
    public CompletableFuture<List<StoredMessage>> recentAsync(
            UUID playerId, int limit, long expectedGeneration) {
        Objects.requireNonNull(playerId, "playerId");
        int effectiveLimit = Math.max(1, Math.min(MAX_RECENT_ROWS, limit));
        return database.callSerial(
                () -> {
                    Connection conn = database.connection();
                    if (!generationMatches(conn, playerId, expectedGeneration)) {
                        return List.of();
                    }
                    long cutoffMs = retentionCutoffMs(System.currentTimeMillis());
                    String sql =
                            "SELECT id, player_uuid, request_id, role, content, day_key, created_at_ms"
                                    + " FROM chat_messages WHERE player_uuid=? AND created_at_ms>=?"
                                    + " ORDER BY id DESC LIMIT ?";
                    List<StoredMessage> rows = new ArrayList<>();
                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        ps.setString(1, playerId.toString());
                        ps.setLong(2, cutoffMs);
                        ps.setInt(3, effectiveLimit);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                rows.add(ChatAiDatabase.mapMessage(rs));
                            }
                        }
                    }
                    java.util.Collections.reverse(rows);
                    return List.copyOf(rows);
                });
    }

    /** Older related rows (excluding the recent window); empty when stale or expired. */
    public CompletableFuture<List<StoredMessage>> relatedAsync(
            UUID playerId, String question, int limit, long expectedGeneration) {
        Objects.requireNonNull(playerId, "playerId");
        int configRelated = historyConfig.relatedContextMessages();
        int effectiveLimit =
                Math.min(MAX_RELATED_ROWS, Math.max(0, Math.min(limit, configRelated)));
        return database.callSerial(
                () -> {
                    Connection conn = database.connection();
                    if (effectiveLimit == 0
                            || question == null
                            || question.isBlank()
                            || !generationMatches(conn, playerId, expectedGeneration)) {
                        return List.of();
                    }
                    long cutoffMs = retentionCutoffMs(System.currentTimeMillis());
                    Set<String> recentRequestIds = recentRequestIds(conn, playerId, cutoffMs);
                    String sql =
                            "SELECT id, player_uuid, request_id, role, content, day_key, created_at_ms"
                                    + " FROM chat_messages WHERE player_uuid=? AND created_at_ms>=?"
                                    + " ORDER BY id ASC";
                    List<StoredMessage> candidates = new ArrayList<>();
                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        ps.setString(1, playerId.toString());
                        ps.setLong(2, cutoffMs);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                StoredMessage message = ChatAiDatabase.mapMessage(rs);
                                if (!recentRequestIds.contains(message.requestId())) {
                                    candidates.add(message);
                                }
                            }
                        }
                    }
                    List<Scored> scored = new ArrayList<>();
                    for (StoredMessage candidate : candidates) {
                        double score = KnowledgeSearch.scoreText(candidate.content(), question);
                        if (score > 0) {
                            scored.add(new Scored(candidate, score));
                        }
                    }
                    scored.sort(
                            (a, b) -> {
                                int byScore = Double.compare(b.score(), a.score());
                                return byScore != 0
                                        ? byScore
                                        : Long.compare(b.message().id(), a.message().id());
                            });
                    List<StoredMessage> selected = new ArrayList<>();
                    for (int i = 0; i < Math.min(effectiveLimit, scored.size()); i++) {
                        selected.add(scored.get(i).message());
                    }
                    selected.sort((a, b) -> Long.compare(a.id(), b.id()));
                    return List.copyOf(selected);
                });
    }

    /** Committed local history for {@code /ai history}; model-free and count-free. */
    public CompletableFuture<List<StoredMessage>> historyForDisplayAsync(
            UUID playerId, int turns, long expectedGeneration) {
        Objects.requireNonNull(playerId, "playerId");
        int effectiveTurns = Math.max(1, Math.min(MAX_DISPLAY_TURNS, turns));
        return database.callSerial(
                () -> {
                    Connection conn = database.connection();
                    if (!generationMatches(conn, playerId, expectedGeneration)) {
                        return List.of();
                    }
                    long cutoffMs = retentionCutoffMs(System.currentTimeMillis());
                    String turnsSql =
                            "SELECT request_id FROM chat_messages"
                                    + " WHERE player_uuid=? AND created_at_ms>=?"
                                    + " GROUP BY request_id"
                                    + " HAVING SUM(CASE WHEN role='user' THEN 1 ELSE 0 END)>=1"
                                    + " AND SUM(CASE WHEN role='assistant' THEN 1 ELSE 0 END)>=1"
                                    + " ORDER BY MIN(created_at_ms) DESC, request_id DESC LIMIT ?";
                    List<String> requestIds = new ArrayList<>();
                    try (PreparedStatement ps = conn.prepareStatement(turnsSql)) {
                        ps.setString(1, playerId.toString());
                        ps.setLong(2, cutoffMs);
                        ps.setInt(3, effectiveTurns);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                requestIds.add(rs.getString(1));
                            }
                        }
                    }
                    if (requestIds.isEmpty()) {
                        return List.of();
                    }
                    StringBuilder sql =
                            new StringBuilder(
                                    "SELECT id, player_uuid, request_id, role, content, day_key, created_at_ms"
                                            + " FROM chat_messages WHERE player_uuid=? AND created_at_ms>=?"
                                            + " AND request_id IN (");
                    for (int i = 0; i < requestIds.size(); i++) {
                        if (i > 0) {
                            sql.append(',');
                        }
                        sql.append('?');
                    }
                    sql.append(") ORDER BY id ASC");
                    List<StoredMessage> rows = new ArrayList<>();
                    try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                        ps.setString(1, playerId.toString());
                        ps.setLong(2, cutoffMs);
                        for (int i = 0; i < requestIds.size(); i++) {
                            ps.setString(3 + i, requestIds.get(i));
                        }
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                rows.add(ChatAiDatabase.mapMessage(rs));
                            }
                        }
                    }
                    return List.copyOf(rows);
                });
    }

    /**
     * Deletes all of this player's local rows (all roles/generations) and bumps only this
     * player's generation in one serial transaction. Completes true only after the durable
     * commit; usage counts, persona and consents are untouched.
     */
    public CompletableFuture<Boolean> clearAsync(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        generations.remove(playerId);
        return database.callSerial(
                () -> {
                    long newGeneration =
                            database.runInTransaction(
                                    conn -> {
                                        long nowMs = System.currentTimeMillis();
                                        long next =
                                                ChatAiDatabase.readHistoryGeneration(conn, playerId)
                                                        + 1L;
                                        try (PreparedStatement ps =
                                                conn.prepareStatement(
                                                        "DELETE FROM chat_messages WHERE player_uuid=?")) {
                                            ps.setString(1, playerId.toString());
                                            ps.executeUpdate();
                                        }
                                        ChatAiDatabase.upsertHistoryGeneration(
                                                conn, playerId, next, nowMs);
                                        return next;
                                    });
                    // Only after the durable commit: publish the generation and anchor it.
                    generations.put(playerId, newGeneration);
                    database.recordClearAnchor(
                            playerId, newGeneration, System.currentTimeMillis());
                    return true;
                });
    }

    /** Inserts one user+assistant pair and prunes beyond 100 complete turns (same TX in L2). */
    public CompletableFuture<Void> appendPairAsync(
            RequestLedger.AcceptedRequest accepted, String userText, String assistantText) {
        if (accepted == null || accepted.playerId() == null || isBlank(accepted.requestId())) {
            return failedFuture(new IllegalArgumentException("accepted request is incomplete"));
        }
        UUID playerId = accepted.playerId();
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn -> {
                                    long currentGeneration =
                                            ChatAiDatabase.readHistoryGeneration(conn, playerId);
                                    if (currentGeneration != accepted.historyGeneration()) {
                                        throw new IllegalStateException("stale history generation");
                                    }
                                    long createdAtMs =
                                            accepted.createdAtMs() > 0
                                                    ? accepted.createdAtMs()
                                                    : System.currentTimeMillis();
                                    RequestLedger.insertPair(
                                            conn,
                                            playerId,
                                            accepted.requestId(),
                                            accepted.dayKey(),
                                            userText,
                                            assistantText,
                                            createdAtMs);
                                    ChatAiDatabase.pruneCompleteTurns(
                                            conn, playerId, effectiveMaxTurns());
                                    generations.put(playerId, currentGeneration);
                                    return null;
                                }));
    }

    /**
     * Physically deletes retention-expired rows for all players.
     *
     * @return number of deleted rows
     */
    public CompletableFuture<Integer> purgeExpiredAsync(long nowMs) {
        long cutoffMs = retentionCutoffMs(nowMs);
        return database.callSerial(
                () ->
                        database.runInTransaction(
                                conn -> {
                                    try (PreparedStatement ps =
                                            conn.prepareStatement(
                                                    "DELETE FROM chat_messages WHERE created_at_ms<?")) {
                                        ps.setLong(1, cutoffMs);
                                        return ps.executeUpdate();
                                    }
                                }));
    }

    public ChatAiDatabase database() {
        return database;
    }

    public ChatAiConfig.History historyConfig() {
        return historyConfig;
    }

    private record Scored(StoredMessage message, double score) {}

    private boolean generationMatches(Connection conn, UUID playerId, long expectedGeneration)
            throws SQLException {
        long current = ChatAiDatabase.readHistoryGeneration(conn, playerId);
        generations.put(playerId, current);
        return current == expectedGeneration;
    }

    private Set<String> recentRequestIds(Connection conn, UUID playerId, long cutoffMs) throws SQLException {
        int recentRows =
                Math.max(0, Math.min(MAX_RECENT_ROWS, historyConfig.recentContextMessages()));
        Set<String> requestIds = new HashSet<>();
        if (recentRows == 0) {
            return requestIds;
        }
        String sql =
                "SELECT request_id FROM chat_messages WHERE player_uuid=? AND created_at_ms>=?"
                        + " ORDER BY id DESC LIMIT ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerId.toString());
            ps.setLong(2, cutoffMs);
            ps.setInt(3, recentRows);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    requestIds.add(rs.getString(1));
                }
            }
        }
        return requestIds;
    }

    private int effectiveMaxTurns() {
        int byRows = Math.max(1, historyConfig.maxMessagesPerPlayer() / 2);
        return Math.min(RequestLedger.MAX_COMPLETE_TURNS, byRows);
    }

    private long retentionCutoffMs(long nowMs) {
        int retentionDays = historyConfig.retentionDays();
        if (retentionDays <= 0) {
            retentionDays = 365;
        }
        long retentionMs = Math.multiplyExact((long) retentionDays, DAY_MS);
        return nowMs - retentionMs;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static <T> CompletableFuture<T> failedFuture(Throwable failure) {
        CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(failure);
        return future;
    }
}
