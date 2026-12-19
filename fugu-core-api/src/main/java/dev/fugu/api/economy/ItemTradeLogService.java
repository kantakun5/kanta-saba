package dev.fugu.api.economy;

import dev.fugu.contracts.codec.Sha256;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/** Anonymous item trades. No player identity. Writes are append-only. */
public interface ItemTradeLogService {
    String SERVER_SHOP = "server_shop";
    String SIGN_SHOP = "sign_shop";
    String VILLAGER = "villager";
    /** Minion chest autosell. Counted like the other channels. */
    String MINION = "minion";
    String BUY = "buy";
    String SELL = "sell";

    /**
     * Queue one row. Buy means the player received the item; sell means the player gave it.
     * Returns immediately. A rejected or failed write is logged and does not throw.
     */
    void record(String targetId, String channel, String direction, int quantity, long amountMinor);

    /**
     * Durable, idempotent recording for executed sales (B-238 design §7.3.4, V15 {@code
     * item_trade_log_dedup}). Completes {@code true} only when the fingerprint-bound row exists
     * after COMMIT (first insert or idempotent replay with a matching fingerprint); validation
     * refusals, SQL failures, and fingerprint conflicts all complete {@code false} — never an
     * exception the caller could mistake for success. The default (service absent/unimplemented)
     * is {@code false}: callers keep the operation in {@code PAID_PENDING_CLEANUP} instead of
     * deleting its journal.
     */
    default CompletableFuture<Boolean> recordDurableAsync(
            String opId, int entryIndex, String targetId, String channel, String direction,
            int quantity, long amountMinor) {
        return CompletableFuture.completedFuture(Boolean.FALSE);
    }

    /**
     * Canonical durable-entry fingerprint (design §7.3.4):
     * {@code hex(opId|entryIndex|targetId|channel|direction|quantity|amountMinor)}. For the minion
     * path channel/direction are {@code MINION}/{@code SELL}.
     */
    static String durableEntryFingerprint(
            String opId, int entryIndex, String targetId, String channel, String direction,
            int quantity, long amountMinor) {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(direction, "direction");
        return Sha256.hexOfUtf8(
                opId + "|" + entryIndex + "|" + targetId + "|" + channel + "|" + direction + "|" + quantity + "|" + amountMinor);
    }

    /**
     * Sum of {@code amount_minor} for each {@code target_id} with {@code created_at_utc} in
     * {@code [fromInclusive, toExclusive)}. Buy and sell are both counted. Channels already stored
     * are server shop, sign shop, villager, and minion. An empty window returns an empty list.
     * A failed read throws; it does not return an empty list.
     */
    List<ItemTradeVolume> volumeBetween(Instant fromInclusive, Instant toExclusive);
}
