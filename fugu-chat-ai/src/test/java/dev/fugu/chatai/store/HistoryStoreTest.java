package dev.fugu.chatai.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.chatai.ChatAiConfig;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HistoryStoreTest {

    @TempDir Path tempDir;

    private Path dbPath;
    private ChatAiDatabase database;
    private HistoryStore history;
    private UUID player;
    private UUID other;

    @BeforeEach
    void setUp() {
        dbPath = tempDir.resolve("chat-ai.db");
        database = new ChatAiDatabase(dbPath);
        database.initialize();
        history = new HistoryStore(database, historyConfig(365));
        player = UUID.randomUUID();
        other = UUID.randomUUID();
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private static ChatAiConfig.History historyConfig(int retentionDays) {
        return new ChatAiConfig.History(200, 20, 5, retentionDays);
    }

    private RequestLedger.AcceptedRequest accepted(String requestId, UUID playerId, long createdAtMs) {
        return new RequestLedger.AcceptedRequest(
                requestId, playerId, "2026-12-19", 1L, history.currentGeneration(playerId), "cfg-1",
                "local", "consent-1", "hash-1", RequestLedger.Status.ACCEPTED, createdAtMs, createdAtMs);
    }

    private void append(String requestId, UUID playerId, String user, String assistant, long createdAtMs)
            throws Exception {
        long generation = history.reloadGenerationAsync(playerId).get();
        var request = accepted(requestId, playerId, createdAtMs);
        request =
                new RequestLedger.AcceptedRequest(
                        request.requestId(), playerId, request.dayKey(), 1L, generation, "cfg-1",
                        "local", "consent-1", "hash-1", RequestLedger.Status.ACCEPTED, createdAtMs,
                        createdAtMs);
        history.appendPairAsync(request, user, assistant).get();
    }

    @Test
    void appendAndRecentReturnsChronologicalPair() throws Exception {
        long now = System.currentTimeMillis();
        append("req-1", player, "質問1", "回答1", now - 2000);
        append("req-2", player, "質問2", "回答2", now - 1000);
        long generation = history.reloadGenerationAsync(player).get();
        var rows = history.recentAsync(player, 20, generation).get();
        assertEquals(4, rows.size());
        assertEquals("質問1", rows.get(0).content());
        assertEquals(StoredMessage.Role.ASSISTANT, rows.get(1).role());
        assertEquals("回答2", rows.get(3).content());
    }

    @Test
    void staleGenerationReadsEmpty() throws Exception {
        long now = System.currentTimeMillis();
        append("req-1", player, "質問1", "回答1", now);
        assertTrue(history.recentAsync(player, 20, 999L).get().isEmpty());
        assertTrue(history.relatedAsync(player, "質問", 5, 999L).get().isEmpty());
        assertTrue(history.historyForDisplayAsync(player, 5, 999L).get().isEmpty());
    }

    @Test
    void pruningKeepsNewestHundredCompleteTurnsOnlyForThatPlayer() throws Exception {
        long now = System.currentTimeMillis();
        for (int i = 0; i < 101; i++) {
            append("req-%03d".formatted(i), player, "質問" + i, "回答" + i, now - (200 - i) * 60_000L);
        }
        append("req-other", other, "他人の質問", "他人の回答", now);
        assertEquals(200, count("SELECT COUNT(*) FROM chat_messages WHERE player_uuid='" + player + "'"));
        assertEquals(0, count("SELECT COUNT(*) FROM chat_messages WHERE request_id='req-000'"));
        assertEquals(2, count("SELECT COUNT(*) FROM chat_messages WHERE request_id='req-100'"));
        assertEquals(2, count("SELECT COUNT(*) FROM chat_messages WHERE player_uuid='" + other + "'"));
    }

    @Test
    void relatedExcludesRecentWindowAndHonoursLimit() throws Exception {
        long now = System.currentTimeMillis();
        append("req-old", player, "温泉旅行の計画を立てたい", "いいですね", now - 12 * 60_000L);
        append("req-mid", player, "今日の天気は晴れ", "そうです", now - 11 * 60_000L);
        for (int i = 0; i < 10; i++) {
            append("req-r" + i, player, "釣りの記録" + i, "了解" + i, now - (10 - i) * 60_000L);
        }
        // The newest turn also mentions the keyword but sits inside the recent 20 rows.
        append("req-new", player, "温泉旅行の写真を見た", "素敵です", now);
        long generation = history.reloadGenerationAsync(player).get();
        var related = history.relatedAsync(player, "温泉旅行を計画したい", 5, generation).get();
        assertFalse(related.isEmpty());
        assertTrue(related.stream().anyMatch(m -> m.content().contains("温泉旅行の計画")));
        assertTrue(related.stream().noneMatch(m -> m.content().contains("写真")));
    }

    @Test
    void historyForDisplayReturnsNewestCompleteTurns() throws Exception {
        long now = System.currentTimeMillis();
        append("req-1", player, "質問1", "回答1", now - 3000);
        append("req-2", player, "質問2", "回答2", now - 2000);
        append("req-3", player, "質問3", "回答3", now - 1000);
        long generation = history.reloadGenerationAsync(player).get();
        var rows = history.historyForDisplayAsync(player, 2, generation).get();
        assertEquals(4, rows.size());
        assertEquals("質問2", rows.get(0).content());
        assertEquals("回答3", rows.get(3).content());
    }

    @Test
    void clearIsDurableScopedAndBumpsOnlyOwnGeneration() throws Exception {
        long now = System.currentTimeMillis();
        append("req-1", player, "質問1", "回答1", now - 1000);
        append("req-o", other, "他人の質問", "他人の回答", now);
        database.savePersonaAsync(player, "人格テスト", now).get();
        long nowMs = System.currentTimeMillis();
        database
                .saveConsentAsync(
                        new ChatAiDatabase.ConsentRow(
                                player, "c1", "hash-1", "local", "local_verified", "", "dest", "model",
                                "v1", "text", nowMs - 1000, nowMs + 86_400_000L, null))
                .get();
        try (Connection conn = raw();
                PreparedStatement ps =
                        conn.prepareStatement(
                                "INSERT INTO chat_usage(player_uuid, day_key, count) VALUES(?,?,7)")) {
            ps.setString(1, player.toString());
            ps.setString(2, "2026-12-19");
            ps.executeUpdate();
        }
        long oldGeneration = history.reloadGenerationAsync(player).get();

        assertTrue(history.clearAsync(player).get());

        assertEquals(oldGeneration + 1, history.reloadGenerationAsync(player).get());
        assertTrue(history.recentAsync(player, 20, oldGeneration).get().isEmpty());
        assertTrue(history.recentAsync(player, 20, oldGeneration + 1).get().isEmpty());
        // Other player, persona, consent and usage are untouched.
        assertEquals(2, history.recentAsync(other, 20, 0L).get().size());
        assertEquals("人格テスト", database.personaAsync(player).get().orElseThrow());
        assertTrue(database.findConsentAsync(player, "hash-1").get().isPresent());
        assertEquals(
                7,
                count("SELECT count FROM chat_usage WHERE player_uuid='" + player + "'"));
    }

    @Test
    void restoredOldDatabaseCannotResurrectClearedHistory() throws Exception {
        long now = System.currentTimeMillis();
        append("req-1", player, "消える質問", "消える回答", now - 1000);
        assertTrue(history.clearAsync(player).get());
        database.close();

        // Simulate an old backup restored over the database file: rows and the old
        // generation come back, but the sidecar anchor (generation 1) does not revert.
        try (Connection conn = raw();
                PreparedStatement ps =
                        conn.prepareStatement(
                                "INSERT INTO chat_messages(player_uuid, request_id, role, content,"
                                        + " day_key, created_at_ms) VALUES(?,?,?,?,?,?)")) {
            ps.setString(1, player.toString());
            ps.setString(2, "req-1");
            ps.setString(3, "user");
            ps.setString(4, "消える質問");
            ps.setString(5, "2026-12-19");
            ps.setLong(6, now - 1000);
            ps.executeUpdate();
            try (PreparedStatement reset =
                    conn.prepareStatement(
                            "UPDATE chat_history_state SET generation=0 WHERE player_uuid=?")) {
                reset.setString(1, player.toString());
                reset.executeUpdate();
            }
        }

        database = new ChatAiDatabase(dbPath);
        database.initialize();
        history = new HistoryStore(database, historyConfig(365));
        assertEquals(1L, history.reloadGenerationAsync(player).get());
        assertTrue(history.recentAsync(player, 20, 1L).get().isEmpty());
        assertEquals(0, count("SELECT COUNT(*) FROM chat_messages WHERE player_uuid='" + player + "'"));
    }

    @Test
    void retentionExcludesAndPurgesExpiredRows() throws Exception {
        HistoryStore shortRetention = new HistoryStore(database, historyConfig(1));
        long now = System.currentTimeMillis();
        long generation = shortRetention.reloadGenerationAsync(player).get();
        var request =
                new RequestLedger.AcceptedRequest(
                        "req-old", player, "2026-12-19", 1L, generation, "cfg-1", "local", "c", "h",
                        RequestLedger.Status.ACCEPTED, now - 2 * DAY_MS_TEST, now);
        shortRetention.appendPairAsync(request, "古い質問", "古い回答").get();

        assertTrue(shortRetention.recentAsync(player, 20, generation).get().isEmpty());
        assertTrue(shortRetention.historyForDisplayAsync(player, 5, generation).get().isEmpty());
        assertEquals(2, shortRetention.purgeExpiredAsync(now).get());
        assertEquals(0, count("SELECT COUNT(*) FROM chat_messages"));
    }

    private static final long DAY_MS_TEST = 86_400_000L;

    @Test
    void appendWithStaleGenerationFailsClosed() throws Exception {
        long now = System.currentTimeMillis();
        var stale =
                new RequestLedger.AcceptedRequest(
                        "req-1", player, "2026-12-19", 1L, 42L, "cfg-1", "local", "c", "h",
                        RequestLedger.Status.ACCEPTED, now, now);
        org.junit.jupiter.api.Assertions.assertThrows(
                ExecutionException.class, () -> history.appendPairAsync(stale, "q", "a").get());
        assertEquals(0, count("SELECT COUNT(*) FROM chat_messages"));
    }

    private int count(String sql) throws Exception {
        try (Connection conn = raw();
                java.sql.Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private Connection raw() throws Exception {
        return DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
    }
}
