package dev.fugu.api.economy;

/** Append-only item trades for anonymous aggregates. No player identity. */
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
}
