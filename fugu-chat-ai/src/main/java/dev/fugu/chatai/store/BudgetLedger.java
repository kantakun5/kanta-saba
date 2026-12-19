package dev.fugu.chatai.store;

import dev.fugu.chatai.ChatAiConfig;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Durable budget ledger (additional-design section 4): whole-server daily caps, per-request
 * reservations fixed at acceptance (scope, rate revision, currency and cost unit are never
 * recomputed from later config), and settle-only-on-verifiable-usage semantics. Unreadable or
 * unwritable ledger state fails closed: the route stays off.
 */
public final class BudgetLedger {

    public enum Status {
        RESERVED,
        CONFIRMED,
        RELEASED,
        UNKNOWN_PENDING
    }

    public record Reservation(
            String requestId,
            String dayKey,
            String provider,
            String budgetScope,
            String rateRevisionId,
            String currencyCode,
            String costUnit,
            long reservedRequests,
            long reservedInputTokens,
            long reservedOutputTokens,
            long reservedCostMicros,
            Long actualInputTokens,
            Long actualOutputTokens,
            Long actualCostMicros,
            Status status,
            long createdAtMs,
            long updatedAtMs) {}

    /** Upper-bound estimate over ALL messages, framing and the maximum completion. */
    public record Estimate(long inputTokensUpperBound, long outputTokensUpperBound, long costMicrosUpperBound) {}

    private final ChatAiDatabase database;

    public BudgetLedger(ChatAiDatabase database) {
        this.database = database;
    }

    /** Route gate: budget enabled and, for external, a positive cost cap and both rates. */
    public static boolean externalBudgetReady(ChatAiConfig config) {
        return false;
    }

    /** Route gate for the verified-local path (cost treated as zero, still ledgered). */
    public static boolean localBudgetReady(ChatAiConfig config) {
        return false;
    }

    /** Computes the grounded upper bound for one request; L2 implements per route/model. */
    public Estimate estimate(ChatAiConfig config, String provider, List<String> messageTexts) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Durably reserves request/token/cost units for the acceptance day, or returns empty. */
    public CompletableFuture<Optional<Reservation>> reserveAsync(
            RequestLedger.AcceptedRequest accepted, Estimate estimate) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Confirms only provider-verified actuals; missing/over-reservation goes UNKNOWN_PENDING. */
    public CompletableFuture<Boolean> confirmAsync(
            String requestId, long actualInputTokens, long actualOutputTokens, long actualCostMicros) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Releases only when zero billing is proven; otherwise the reservation is held. */
    public CompletableFuture<Boolean> releaseAsync(String requestId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public CompletableFuture<Boolean> markUnknownPendingAsync(String requestId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public ChatAiDatabase database() {
        return database;
    }
}
