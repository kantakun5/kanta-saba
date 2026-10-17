package dev.fugu.api.economy;

import java.time.Instant;
import java.util.List;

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
     * Sum of {@code amount_minor} for each {@code target_id} with {@code created_at_utc} in
     * {@code [fromInclusive, toExclusive)}. Buy and sell are both counted. Channels already stored
     * are server shop, sign shop, villager, and minion. An empty window returns an empty list.
     * A failed read throws; it does not return an empty list.
     */
    List<ItemTradeVolume> volumeBetween(Instant fromInclusive, Instant toExclusive);
}
