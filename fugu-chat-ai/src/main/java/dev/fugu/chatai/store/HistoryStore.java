package dev.fugu.chatai.store;

import dev.fugu.chatai.ChatAiConfig;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Local conversation history (additional-design section 3): at most 100 complete turns / 200
 * rows per player, 365-day retention, and a per-player history generation that is bumped in
 * the same transaction as {@code /ai clear} so stale async work can never resurrect deleted
 * turns. History is never a factual source and is never sent on the external route.
 */
public final class HistoryStore {

    private final ChatAiDatabase database;
    private final ChatAiConfig.History historyConfig;

    public HistoryStore(ChatAiDatabase database, ChatAiConfig.History historyConfig) {
        this.database = database;
        this.historyConfig = historyConfig;
    }

    /** Current in-memory generation for this player (0 before first load). */
    public long currentGeneration(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Refreshes the in-memory generation from the durable state row. */
    public CompletableFuture<Long> reloadGenerationAsync(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Newest rows for context; empty when {@code expectedGeneration} is stale. */
    public CompletableFuture<List<StoredMessage>> recentAsync(
            UUID playerId, int limit, long expectedGeneration) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Older related rows (excluding the recent window); empty when stale or expired. */
    public CompletableFuture<List<StoredMessage>> relatedAsync(
            UUID playerId, String question, int limit, long expectedGeneration) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Committed local history for {@code /ai history}; model-free and count-free. */
    public CompletableFuture<List<StoredMessage>> historyForDisplayAsync(
            UUID playerId, int turns, long expectedGeneration) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /**
     * Deletes all of this player's local rows (all roles/generations) and bumps only this
     * player's generation in one serial transaction. Completes true only after the durable
     * commit; usage counts, persona and consents are untouched.
     */
    public CompletableFuture<Boolean> clearAsync(UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Inserts one user+assistant pair and prunes beyond 100 complete turns (same TX in L2). */
    public CompletableFuture<Void> appendPairAsync(
            RequestLedger.AcceptedRequest accepted, String userText, String assistantText) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public ChatAiDatabase database() {
        return database;
    }

    public ChatAiConfig.History historyConfig() {
        return historyConfig;
    }
}
