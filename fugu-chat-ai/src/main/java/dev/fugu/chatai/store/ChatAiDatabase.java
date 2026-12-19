package dev.fugu.chatai.store;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * Single-connection, serial async SQLite owner for {@code chat-ai.db} (WAL,
 * {@code synchronous=FULL}; design section 4.4, additional-design section 3.1). The main
 * thread never waits on this class. Table details and transactions are implemented by the
 * other {@code store} classes (L2) on the serial executor exposed here.
 */
public final class ChatAiDatabase {

    /** Mirrors one {@code chat_consents} row. */
    public record ConsentRow(
            UUID playerId,
            String consentId,
            String policyHash,
            String provider,
            String scope,
            String approvedCategories,
            String destination,
            String model,
            String policyVersion,
            String consentText,
            long grantedAtMs,
            long expiresAtMs,
            Long revokedAtMs) {}

    private final Path databaseFile;
    private final Logger logger;

    public ChatAiDatabase(Path databaseFile, Logger logger) {
        this.databaseFile = databaseFile;
        this.logger = logger;
    }

    public ChatAiDatabase(Path databaseFile) {
        this(databaseFile, Logger.getLogger(ChatAiDatabase.class.getName()));
    }

    /** Creates/opens the database and applies the schema. L2 implements; call off-main-thread. */
    public void initialize() {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public void close() {
        // L0 skeleton: nothing is opened yet.
    }

    public boolean isReady() {
        return false;
    }

    /** Runs work on the single serial DB thread, in submission order. */
    public <T> CompletableFuture<T> callSerial(Callable<T> task) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public CompletableFuture<Void> runSerial(Runnable task) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public CompletableFuture<Optional<ConsentRow>> findConsentAsync(UUID playerId, String policyHash) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public CompletableFuture<Void> saveConsentAsync(ConsentRow row) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public CompletableFuture<Void> revokeConsentsAsync(UUID playerId, long revokedAtMs) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public CompletableFuture<Optional<String>> personaAsync(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public CompletableFuture<Void> savePersonaAsync(UUID playerId, String personaText, long updatedAtMs) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Resets the player's persona row (the default persona is applied by the caller). */
    public CompletableFuture<Void> resetPersonaAsync(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public Path databaseFile() {
        return databaseFile;
    }
}
