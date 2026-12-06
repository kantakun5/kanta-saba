package dev.fugu.signshop;

import java.util.List;
import java.util.OptionalInt;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** Sold-out / buyback-full notification for sign shops. */
public final class ShopNotifier implements Listener {
    private final SignShopPlugin plugin;
    private final ShopStore store;
    private final ShopSalesLedger salesLedger;
    private final ShopPricing pricing;

    public ShopNotifier(SignShopPlugin plugin, ShopStore store) {
        this(plugin, store, null, null);
    }

    public ShopNotifier(
            SignShopPlugin plugin,
            ShopStore store,
            ShopSalesLedger salesLedger,
            ShopPricing pricing) {
        this.plugin = plugin;
        this.store = store;
        this.salesLedger = salesLedger;
        this.pricing = pricing;
    }

    /** Called after a completed trade so stock 0 can notify immediately. */
    public void checkAfterTrade(ShopRecord shop) {
        ShopRecord current = store.byId(shop.shopId()).orElse(shop);
        OptionalInt stockOpt = ShopVisuals.stockIfLoaded(current);
        if (stockOpt.isEmpty()) {
            return;
        }
        int stock = stockOpt.getAsInt();
        if (stock > 0) {
            if (current.soldOutNotified()) {
                persist(current.withSoldOutNotified(false));
            }
            return;
        }
        if (current.soldOutNotified()) {
            return;
        }
        ShopRecord updated = current.withSoldOutNotified(true);
        if (!store.put(updated)) {
            plugin.getLogger().warning("sold-out flag not saved shop=" + current.shopId());
            return;
        }
        Player owner = Bukkit.getPlayer(updated.ownerId());
        if (owner != null && owner.isOnline()) {
            owner.sendMessage(message(updated));
        }
    }

    /**
     * Clears a stale notification flag after restock. Stock 0 is not armed here; only a completed
     * trade (or login notification) may set it, so the 30-second poll cannot re-notify a sold-out
     * shop. Skips unloaded chunks to avoid synchronous chunk loads.
     */
    public void refresh(ShopRecord shop) {
        ShopRecord current = store.byId(shop.shopId()).orElse(shop);
        OptionalInt stockOpt = ShopVisuals.stockIfLoaded(current);
        if (stockOpt.isEmpty()) {
            return;
        }
        if (stockOpt.getAsInt() > 0 && current.soldOutNotified()) {
            persist(current.withSoldOutNotified(false));
        }
    }

    /** Offline owners receive the pending notification on their next login. */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        for (ShopRecord shop : store.byOwner(player.getUniqueId())) {
            if (!shop.soldOutNotified()) {
                continue;
            }
            OptionalInt stockOpt = ShopVisuals.stockIfLoaded(shop);
            if (stockOpt.isEmpty() || stockOpt.getAsInt() == 0) {
                player.sendMessage(message(shop));
            }
            persist(shop.withSoldOutNotified(false));
        }
        if (salesLedger != null) {
            ShopSalesLedger.OfflineSummary summary =
                    salesLedger.consumeOfflineSummary(player.getUniqueId());
            if (summary.totalTrades() > 0) {
                player.sendMessage(formatOfflineSummary(summary, pricing));
            }
        }
    }

    static String formatOfflineSummary(
            ShopSalesLedger.OfflineSummary summary, ShopPricing pricing) {
        int scale = pricing != null ? pricing.scale() : 2;
        StringBuilder sb = new StringBuilder("不在中の看板店取引: ");
        boolean hasSell = summary.sellCount() > 0;
        boolean hasBuy = summary.buyCount() > 0;
        if (hasSell) {
            sb.append("販売 ")
                    .append(summary.sellCount())
                    .append("件（+")
                    .append(ShopPriceParser.formatMinor(summary.sellNetMinor(), scale))
                    .append(" コイン）");
        }
        if (hasSell && hasBuy) {
            sb.append(" / ");
        }
        if (hasBuy) {
            sb.append("買取 ")
                    .append(summary.buyCount())
                    .append("件（-")
                    .append(ShopPriceParser.formatMinor(summary.buyGrossMinor(), scale))
                    .append(" コイン）");
        }
        sb.append(" — 履歴: /fugushop sales");
        return sb.toString();
    }

    public void refreshAll() {
        for (ShopRecord shop : List.copyOf(store.all())) {
            refresh(shop);
        }
    }

    private void persist(ShopRecord record) {
        if (!store.put(record)) {
            plugin.getLogger().warning("sold-out flag not saved shop=" + record.shopId());
        }
    }

    private static String message(ShopRecord shop) {
        int x = shop.hasDistinctSign() ? shop.signX() : shop.chestX();
        int y = shop.hasDistinctSign() ? shop.signY() : shop.chestY();
        int z = shop.hasDistinctSign() ? shop.signZ() : shop.chestZ();
        String state = shop.mode() == ShopMode.SELL ? "売り切れ" : "買取枠が満杯";
        return "看板店が"
                + state
                + "です: "
                + ItemNames.japanese(shop.template())
                + " @ "
                + shop.worldName()
                + " "
                + x
                + " "
                + y
                + " "
                + z
                + "（/fugushop browse）";
    }
}
