package dev.fugu.api.economy;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Read-only cash ranking from {@code balance_projections}.
 *
 * <p>The future completes on the Core SQLite writer thread. Callers must not join it on the server
 * thread, and must not touch Bukkit until they hop back to the main thread.
 */
public interface CashTopService {
    /** Public board length. The list itself is the whole eligible population. */
    int TOP_LIMIT = 10;

    /** Fail the read instead of publishing a truncated ranking. */
    int MAX_POPULATION = 10_000;

    /**
     * One eligible player. List order is the ranking: index 0 is rank 1. Equal balances do not
     * share a rank; {@code playerId} ascending breaks ties.
     */
    record Row(String playerId, long balanceMinor) {}

    /**
     * Eligible player balances, richest first.
     *
     * <p>Includes zero and negative balances. Omits players with no projection row, {@code
     * system:*} accounts, and every non-{@code PLAYER} account. {@code excludePlayerIds} is copied
     * immediately and matched exactly against {@code accounts.player_id} (treasury and hidden ids).
     * Open holds are not added back. Duplicate player ids keep the greater balance.
     *
     * <p>The future completes exceptionally with {@link IllegalArgumentException} when {@code
     * currencyId} is null or not {@code [A-Za-z0-9_]{1,64}}, and with {@link IllegalStateException}
     * when the eligible population exceeds {@link #MAX_POPULATION}.
     */
    CompletableFuture<List<Row>> list(String currencyId, Set<String> excludePlayerIds);
}
