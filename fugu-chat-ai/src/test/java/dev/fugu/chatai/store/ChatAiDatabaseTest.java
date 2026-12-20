package dev.fugu.chatai.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChatAiDatabaseTest {

    @TempDir Path tempDir;

    private Path dbPath;
    private ChatAiDatabase database;

    @BeforeEach
    void setUp() {
        dbPath = tempDir.resolve("nested").resolve("chat-ai.db");
        database = new ChatAiDatabase(dbPath);
        database.initialize();
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    @Test
    void initializeCreatesSchemaAndIsIdempotent() throws Exception {
        assertTrue(database.isReady());
        database.initialize();
        assertTrue(database.isReady());

        Set<String> tables = new HashSet<>();
        try (Connection conn = raw(); Statement st = conn.createStatement();
                ResultSet rs =
                        st.executeQuery("SELECT name FROM sqlite_master WHERE type='table'")) {
            while (rs.next()) {
                tables.add(rs.getString(1));
            }
        }
        for (String table :
                List.of(
                        "chat_messages",
                        "chat_personas",
                        "chat_usage",
                        "chat_meta",
                        "chat_requests",
                        "chat_history_state",
                        "chat_consents",
                        "chat_budget_ledger",
                        "chat_budget_reservations")) {
            assertTrue(tables.contains(table), table);
        }
    }

    @Test
    void callSerialExecutesInSubmissionOrder() throws Exception {
        List<Integer> seen = new ArrayList<>();
        List<java.util.concurrent.CompletableFuture<Void>> futures = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            int value = i;
            futures.add(database.runSerial(() -> seen.add(value)));
        }
        for (var future : futures) {
            future.get();
        }
        List<Integer> expected = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            expected.add(i);
        }
        assertEquals(expected, seen);
        assertEquals(42, (int) database.callSerial(() -> 42).get());
    }

    @Test
    void consentRoundTripAndRevoke() throws Exception {
        UUID player = UUID.randomUUID();
        long now = System.currentTimeMillis();
        ChatAiDatabase.ConsentRow row =
                new ChatAiDatabase.ConsentRow(
                        player, "consent-1", "hash-a", "local", "local_verified", "",
                        "http://127.0.0.1/v1", "model-a", "v1", "text", now - 1000,
                        now + 86_400_000L, null);
        database.saveConsentAsync(row).get();

        var found = database.findConsentAsync(player, "hash-a").get();
        assertTrue(found.isPresent());
        assertEquals("consent-1", found.get().consentId());
        assertTrue(database.findConsentAsync(player, "other-hash").get().isEmpty());
        assertTrue(database.findConsentAsync(UUID.randomUUID(), "hash-a").get().isEmpty());

        database.revokeConsentsAsync(player, now).get();
        assertTrue(database.findConsentAsync(player, "hash-a").get().isEmpty());
    }

    @Test
    void expiredConsentIsNotReturned() throws Exception {
        UUID player = UUID.randomUUID();
        long now = System.currentTimeMillis();
        database
                .saveConsentAsync(
                        new ChatAiDatabase.ConsentRow(
                                player, "c1", "hash-x", "local", "local_verified", "", "dest",
                                "model", "v1", "text", now - 10_000, now - 1, null))
                .get();
        assertTrue(database.findConsentAsync(player, "hash-x").get().isEmpty());
    }

    @Test
    void revokedConsentDoesNotResurrectFromRestoredDatabaseRow() throws Exception {
        UUID player = UUID.randomUUID();
        long now = System.currentTimeMillis();
        database
                .saveConsentAsync(
                        new ChatAiDatabase.ConsentRow(
                                player, "c1", "hash-r", "local", "local_verified", "", "dest",
                                "model", "v1", "text", now - 1000, now + 86_400_000L, null))
                .get();
        database.revokeConsentsAsync(player, now).get();
        database.close();

        // Simulate restoring an older backup whose row predates the revocation.
        try (Connection conn = raw(); Statement st = conn.createStatement()) {
            st.execute("UPDATE chat_consents SET revoked_at_ms=NULL WHERE player_uuid='" + player + "'");
        }

        database = new ChatAiDatabase(dbPath);
        database.initialize();
        assertTrue(database.findConsentAsync(player, "hash-r").get().isEmpty());
    }

    @Test
    void personaSaveLoadResetAndIsolation() throws Exception {
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        database.savePersonaAsync(player, "丁寧な案内役", 1000L).get();
        assertEquals("丁寧な案内役", database.personaAsync(player).get().orElseThrow());
        assertTrue(database.personaAsync(other).get().isEmpty());

        database.resetPersonaAsync(player).get();
        assertTrue(database.personaAsync(player).get().isEmpty());
    }

    private Path anchorFile() {
        return dbPath.resolveSibling(dbPath.getFileName().toString() + ".generations");
    }

    private UUID seedTracesThenClose() throws Exception {
        UUID player = UUID.randomUUID();
        long now = System.currentTimeMillis();
        database.savePersonaAsync(player, "痕跡人格", now).get();
        database
                .saveConsentAsync(
                        new ChatAiDatabase.ConsentRow(
                                player, "c1", "hash-t", "local", "local_verified", "", "dest",
                                "model", "v1", "text", now - 1000, now + 86_400_000L, null))
                .get();
        database.revokeConsentsAsync(player, now).get();
        database.close();
        return player;
    }

    @Test
    void virginDatabaseWithoutAnchorInitializesAndCreatesAnchor() throws Exception {
        Path virginPath = tempDir.resolve("virgin").resolve("chat-ai.db");
        ChatAiDatabase virgin = new ChatAiDatabase(virginPath);
        try {
            virgin.initialize();
            assertTrue(virgin.isReady());
            Path anchor = virginPath.resolveSibling(virginPath.getFileName() + ".generations");
            assertTrue(java.nio.file.Files.exists(anchor));
        } finally {
            virgin.close();
        }
    }

    @Test
    void missingAnchorWithTracesFailsClosedOnReopen() throws Exception {
        UUID player = seedTracesThenClose();
        java.nio.file.Files.delete(anchorFile());

        database = new ChatAiDatabase(dbPath);
        assertThrows(IllegalStateException.class, () -> database.initialize());
        assertFalse(database.isReady());
        // History/persona reads stay closed: nothing resurrects or leaks.
        assertThrows(ExecutionException.class, () -> database.personaAsync(player).get());
    }

    @Test
    void blankAnchorWithTracesFailsClosedOnReopen() throws Exception {
        seedTracesThenClose();
        java.nio.file.Files.writeString(anchorFile(), "", java.nio.charset.StandardCharsets.UTF_8);

        database = new ChatAiDatabase(dbPath);
        assertThrows(IllegalStateException.class, () -> database.initialize());
        assertFalse(database.isReady());
    }

    @Test
    void malformedAnchorWithTracesFailsClosedOnReopen() throws Exception {
        seedTracesThenClose();
        java.nio.file.Files.writeString(
                anchorFile(), "v1\nGARBAGE LINE\n", java.nio.charset.StandardCharsets.UTF_8);

        database = new ChatAiDatabase(dbPath);
        assertThrows(Exception.class, () -> database.initialize());
        assertFalse(database.isReady());
    }

    @Test
    void resavingRevokedConsentCannotResurrectIt() throws Exception {
        UUID player = UUID.randomUUID();
        long now = System.currentTimeMillis();
        var grant =
                new ChatAiDatabase.ConsentRow(
                        player, "c1", "hash-b11", "local", "local_verified", "", "dest", "model",
                        "v1", "text", now - 1000, now + 86_400_000L, null);
        database.saveConsentAsync(grant).get();
        database.revokeConsentsAsync(player, now).get();
        assertTrue(database.findConsentAsync(player, "hash-b11").get().isEmpty());

        // Re-saving the same consent_id as unrevoked must not clear the durable revocation.
        database.saveConsentAsync(grant).get();
        assertTrue(database.findConsentAsync(player, "hash-b11").get().isEmpty());

        database.close();
        database = new ChatAiDatabase(dbPath);
        database.initialize();
        assertTrue(database.findConsentAsync(player, "hash-b11").get().isEmpty());
    }

    @Test
    void closedDatabaseFailsClosed() {
        database.close();
        assertFalse(database.isReady());
        assertThrows(ExecutionException.class, () -> database.callSerial(() -> 1).get());
        database.close();
    }

    private Connection raw() throws Exception {
        return DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
    }
}
