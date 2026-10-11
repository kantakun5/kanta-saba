package dev.fugu.api.economy;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;

/**
 * Today's Jobs gross and assessed tax for one player (D-050). The day key is the login-reward
 * period: Asia/Tokyo, rolling at 02:00. Callers compute the marginal tax; Core only stores it.
 */
public interface JobsDailyIncomeService {
    record Snapshot(long grossMinor, long taxMinor) {}

    record Applied(
            long grossBeforeMinor,
            long taxBeforeMinor,
            long grossAfterMinor,
            long taxAfterMinor,
            long taxDeltaMinor) {}

    /**
     * Runs on the SQLite writer thread inside the same transaction as the row update. Must be pure:
     * no Bukkit calls and no calls back into this service (that would deadlock the writer).
     */
    @FunctionalInterface
    interface TaxCalculator {
        /** Tax minor for this payout, given today's gross before the payout. Range {@code [0, grossDelta]}. */
        long taxMinor(long grossBeforeMinor);
    }

    /** Period id for {@code instant}, same rule as login rewards. */
    String dayKey(Instant instant);

    /** The next Asia/Tokyo 02:00 after the period that contains {@code instant}. */
    Instant nextRollover(Instant instant);

    /** Today's row, or zeros when the player has no income yet. Blocks until the read commits. */
    Snapshot get(String playerId, String dayKey);

    /**
     * Adds one payout. {@code taxOf} sees the gross before this payout and the delta is stored with
     * it, so a restart continues from the new totals.
     */
    CompletableFuture<Applied> apply(String playerId, String dayKey, long grossDelta, TaxCalculator taxOf);

    /**
     * Undoes one {@link #apply} when the matching payout did not land. Fails if the row cannot
     * absorb the subtraction.
     */
    CompletableFuture<Snapshot> revert(String playerId, String dayKey, long grossDelta, long taxDelta);
}
