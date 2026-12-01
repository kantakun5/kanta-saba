package dev.fugu.jobs;

import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * Crash-atomic multi-leg tax settlement (BUG-046 / P-011).
 *
 * <p>The gross payout has already succeeded when this class runs, so the tax obligation must
 * survive a crash at any point:
 *
 * <ol>
 *   <li>{@link #beginAfterGross(String, JobsPendingLedger.PendingTax)} writes the tax row and drops
 *       the gross pay row in the same atomic file replace, before any tax money moves.
 *   <li>{@link #split} persists the treasury leg as done before starting the burn leg, and only
 *       deletes the tax row after every leg finished.
 *   <li>A leg that already reached Core is replayed with the identical idempotency key, so resuming
 *       never charges twice.
 * </ol>
 */
final class JobsTaxSettlement {
    /** One idempotent tax leg (treasury transfer or burn sink charge). */
    interface Leg {
        CompletableFuture<Boolean> run();
    }

    /** Outcome of one settlement pass; {@code converged} means the tax row is gone from disk. */
    record Result(boolean treasuryOk, boolean burnOk, boolean converged) {
        boolean allOk() {
            return treasuryOk && burnOk && converged;
        }
    }

    private final JobsPendingLedger ledger;
    private final Logger logger;

    JobsTaxSettlement(JobsPendingLedger ledger, Logger logger) {
        this.ledger = ledger;
        this.logger = logger;
    }

    /**
     * Persists the tax row and removes the gross pay row atomically, BEFORE the first tax leg.
     *
     * @return {@code false} when the atomic write failed; the in-memory ledger still holds the
     *     transition and the following leg save retries the write.
     */
    boolean beginAfterGross(String payId, JobsPendingLedger.PendingTax tax) {
        return ledger.transitionPayToTax(payId, tax);
    }

    /**
     * Runs the unfinished legs in order, persisting each finished leg before the next one starts.
     * The tax row is deleted only after every leg completed.
     */
    CompletableFuture<Result> split(
            JobsPendingLedger.PendingTax tax, Leg treasuryLeg, Leg burnLeg) {
        boolean treasuryNeeded = tax.treasuryMinor() > 0L && !tax.treasuryDone();
        CompletableFuture<Boolean> treasuryFut =
                treasuryNeeded ? run(treasuryLeg) : CompletableFuture.completedFuture(true);
        return treasuryFut.thenCompose(
                treasuryOk -> {
                    if (!Boolean.TRUE.equals(treasuryOk)) {
                        // No tax money moved yet: the durable row already describes this state.
                        return CompletableFuture.completedFuture(new Result(false, false, false));
                    }
                    JobsPendingLedger.PendingTax afterTreasury =
                            treasuryNeeded ? withTreasuryDone(tax) : tax;
                    boolean treasuryPersisted = true;
                    if (treasuryNeeded) {
                        treasuryPersisted = ledger.saveTax(afterTreasury);
                        if (!treasuryPersisted) {
                            warn("treasury leg not persisted (idempotent replay will re-check)", tax);
                        }
                    }
                    boolean burnNeeded = tax.burnMinor() > 0L && !tax.burnDone();
                    CompletableFuture<Boolean> burnFut =
                            burnNeeded ? run(burnLeg) : CompletableFuture.completedFuture(true);
                    boolean treasurySettled = treasuryPersisted;
                    return burnFut.thenApply(
                            burnOk -> {
                                if (!Boolean.TRUE.equals(burnOk)) {
                                    if (treasuryNeeded && !treasurySettled) {
                                        // Keep the durable row coherent with the paid treasury leg.
                                        ledger.saveTax(afterTreasury);
                                    }
                                    return new Result(true, false, false);
                                }
                                JobsPendingLedger.PendingTax afterBurn =
                                        burnNeeded ? withBurnDone(afterTreasury) : afterTreasury;
                                // saveTax() deletes a complete row, only now that all legs finished.
                                boolean converged = ledger.saveTax(afterBurn);
                                if (!converged) {
                                    warn("completed tax row not deleted (idempotent replay will converge)", tax);
                                }
                                return new Result(true, true, converged);
                            });
                });
    }

    private static JobsPendingLedger.PendingTax withTreasuryDone(JobsPendingLedger.PendingTax tax) {
        return new JobsPendingLedger.PendingTax(
                tax.id(),
                tax.playerId(),
                tax.name(),
                tax.treasuryMinor(),
                tax.burnMinor(),
                tax.treasuryIdemKey(),
                tax.burnIdemKey(),
                true,
                tax.burnDone());
    }

    private static JobsPendingLedger.PendingTax withBurnDone(JobsPendingLedger.PendingTax tax) {
        return new JobsPendingLedger.PendingTax(
                tax.id(),
                tax.playerId(),
                tax.name(),
                tax.treasuryMinor(),
                tax.burnMinor(),
                tax.treasuryIdemKey(),
                tax.burnIdemKey(),
                tax.treasuryDone(),
                true);
    }

    private static CompletableFuture<Boolean> run(Leg leg) {
        try {
            CompletableFuture<Boolean> future = leg.run();
            return future == null ? CompletableFuture.completedFuture(false) : future;
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(false);
        }
    }

    private void warn(String message, JobsPendingLedger.PendingTax tax) {
        logger.warning("jobs_tax " + message + " tax=" + tax.id() + " player=" + tax.name());
    }
}
