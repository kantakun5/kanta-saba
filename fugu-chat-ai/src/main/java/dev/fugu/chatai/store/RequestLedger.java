package dev.fugu.chatai.store;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Request ledger ({@code chat_requests}; additional-design section 3): acceptance-time fixed
 * values, the durable {@code ACCEPTED -> SENT} step before any send, the single-transaction
 * success commit, and fail-closed failure/restart reconciliation. A request is settled
 * exactly once; an already {@code COMMITTED} request is read back, never re-executed.
 */
public final class RequestLedger {

    public enum Status {
        ACCEPTED,
        SENT,
        COMMITTED,
        FAILED,
        CANCELLED,
        UNKNOWN
    }

    /** Acceptance-fixed identity/generations; {@code dayKey} is never recomputed later. */
    public record AcceptedRequest(
            String requestId,
            UUID playerId,
            String dayKey,
            long loginGeneration,
            long historyGeneration,
            String configGeneration,
            String provider,
            String consentId,
            String policyHash,
            Status status,
            long createdAtMs,
            long updatedAtMs) {}

    /** Parameters of the atomic success commit (one serial DB transaction). */
    public record CommitSuccess(
            AcceptedRequest accepted,
            String userText,
            String assistantText,
            boolean saveHistory) {}

    private final ChatAiDatabase database;

    public RequestLedger(ChatAiDatabase database) {
        this.database = database;
    }

    /** Durably reserves the request row (and, in L2, the personal slot in the same TX). */
    public CompletableFuture<AcceptedRequest> reserveAsync(AcceptedRequest accepted) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /**
     * Persists {@code SENT} before the irreversible handoff. {@code SENT} alone does not prove
     * a send happened; unknown send state is reconciled, never resent.
     */
    public CompletableFuture<Boolean> markSentAsync(String requestId, UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /**
     * One TX: verify the still-valid unsettled {@code SENT} request, mark {@code COMMITTED},
     * optionally insert the user+assistant pair, prune beyond 100 complete turns, increment
     * the acceptance-day usage count, and confirm any verifiable budget reservation.
     */
    public CompletableFuture<Boolean> commitSuccessAsync(CommitSuccess commit) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /**
     * {@code billingProvenNone=true} settles as {@code FAILED} (budget released); otherwise
     * {@code UNKNOWN} (budget held as {@code UNKNOWN_PENDING}). Neither writes history or a
     * success count.
     */
    public CompletableFuture<Boolean> failAsync(String requestId, UUID playerId, boolean billingProvenNone) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Cancels only requests proven not sent; anything else stays {@code UNKNOWN}. */
    public CompletableFuture<Boolean> cancelNotSentAsync(String requestId, UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public CompletableFuture<Optional<AcceptedRequest>> findAsync(String requestId, UUID playerId) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Startup reconciliation: proven-not-sent to {@code CANCELLED}, unknown sends stay closed. */
    public CompletableFuture<Void> reconcileOnStartupAsync() {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public ChatAiDatabase database() {
        return database;
    }
}
