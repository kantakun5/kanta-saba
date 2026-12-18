package dev.fugu.tv.playback;

import dev.fugu.tv.core.protocol.TvRejectionCode;

/**
 * Single linearization runner for playback/queue mutations (design section
 * 5.1). The only ordering authority is the {@code tv-db-writer} FIFO
 * transaction: check the lease before {@code BEGIN IMMEDIATE}, check it again
 * immediately before the update, and classify every interleaving into exactly
 * one of three outcomes:
 *
 * <ul>
 *   <li><b>A {@link Kind#INVALIDATED_BEFORE}</b> — revocation reached the
 *       linearization point first: rollback, zero DB diff,
 *       {@code ACTOR_SESSION_INVALIDATED}.</li>
 *   <li><b>B {@link Kind#COMMITTED}</b> — the second check passed, so the
 *       commit is a confirmed fact even if the main thread revoked the lease
 *       during update/commit. Never rolled back or re-applied; when the
 *       lease is inactive after commit the caller suppresses only the
 *       individual success reply to the revoked actor.</li>
 *   <li><b>C {@link Kind#COMMIT_UNKNOWN}</b> — after the linearization point
 *       an exception left the commit outcome indeterminate: rollback is
 *       attempted, nothing is retried or re-applied, and no success/failure
 *       reply may be sent.</li>
 * </ul>
 *
 * <p>Business rejections (stale CAS, permission, invalid state, ...) decided
 * from the in-transaction snapshot are a fourth, certain outcome:
 * {@link Kind#BUSINESS_REJECTED} with a rollback and zero DB diff.</p>
 */
public final class TvLinearizer {

    public enum Kind {
        COMMITTED,
        INVALIDATED_BEFORE,
        COMMIT_UNKNOWN,
        BUSINESS_REJECTED
    }

    public record Result<T>(Kind kind, T value, TvRejectionCode rejection, String detail,
            boolean leaseInvalidatedAfterCommit) {
        public boolean committedWithoutLeaseInvalidation() {
            return kind == Kind.COMMITTED && !leaseInvalidatedAfterCommit;
        }
    }

    /** Signals a certain business rejection decided from the transaction snapshot. */
    public static final class BusinessReject extends Exception {
        private final TvRejectionCode code;

        public BusinessReject(TvRejectionCode code, String detail) {
            super(detail);
            this.code = code;
        }

        public TvRejectionCode code() {
            return code;
        }
    }

    public interface Tx<T> {
        void begin() throws Exception;

        T work() throws Exception;

        void commit() throws Exception;

        void rollback();
    }

    private TvLinearizer() {}

    public static <T> Result<T> run(ActorMutationLease lease, boolean leaseRequired, Tx<T> tx) {
        return run(lease, leaseRequired, tx, null);
    }

    /**
     * @param afterSecondCheckHook test/diagnostic seam invoked immediately
     *     after the linearization check passes, before any update. A throwing
     *     hook is treated like a post-linearization fault (case C).
     */
    public static <T> Result<T> run(ActorMutationLease lease, boolean leaseRequired, Tx<T> tx,
            Runnable afterSecondCheckHook) {
        if (leaseRequired && (lease == null || !lease.isActive())) {
            return new Result<>(Kind.INVALIDATED_BEFORE, null,
                    TvRejectionCode.ACTOR_SESSION_INVALIDATED, "lease-inactive-before-begin", lease != null && !lease.isActive());
        }
        try {
            tx.begin();
        } catch (Exception e) {
            // A failed BEGIN never yields a certain business outcome: whether any
            // transaction state was entered is unknowable here, so this is case C
            // (commit-unknown side), never a certain rejection.
            return new Result<>(Kind.COMMIT_UNKNOWN, null, null,
                    "begin-failed:" + e.getClass().getSimpleName(), lease != null && !lease.isActive());
        }
        // Linearization point: second check after BEGIN IMMEDIATE, before UPDATE.
        if (leaseRequired && !lease.isActive()) {
            if (!rollbackQuietly(tx)) {
                return new Result<>(Kind.COMMIT_UNKNOWN, null, null,
                        "rollback-failed:lease-inactive-at-linearization", true);
            }
            return new Result<>(Kind.INVALIDATED_BEFORE, null,
                    TvRejectionCode.ACTOR_SESSION_INVALIDATED, "lease-inactive-at-linearization", true);
        }
        try {
            if (afterSecondCheckHook != null) {
                afterSecondCheckHook.run();
            }
            T value = tx.work();
            tx.commit();
            boolean invalidatedAfter = lease != null && !lease.isActive();
            return new Result<>(Kind.COMMITTED, value, null, "committed", invalidatedAfter);
        } catch (BusinessReject reject) {
            if (!rollbackQuietly(tx)) {
                // Rollback failure makes even a certain business rejection
                // indeterminate: classify to the unknown side (case C).
                return new Result<>(Kind.COMMIT_UNKNOWN, null, null,
                        "rollback-failed:" + String.valueOf(reject.getMessage()),
                        lease != null && !lease.isActive());
            }
            return new Result<>(Kind.BUSINESS_REJECTED, null, reject.code(),
                    String.valueOf(reject.getMessage()), false);
        } catch (Exception e) {
            boolean rolledBack = rollbackQuietly(tx);
            return new Result<>(Kind.COMMIT_UNKNOWN, null, null,
                    "commit-outcome-unknown:" + e.getClass().getSimpleName()
                            + (rolledBack ? ":rolled-back" : ":rollback-failed"),
                    lease != null && !lease.isActive());
        }
    }

    /** @return true when rollback completed without throwing. */
    private static boolean rollbackQuietly(Tx<?> tx) {
        try {
            tx.rollback();
            return true;
        } catch (Throwable ignored) {
            // A failed rollback is itself part of the case-C uncertainty; the
            // caller classifies it to the unknown side instead of trusting it.
            return false;
        }
    }
}
