package dev.fugu.market;

import java.io.IOException;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * One in-flight order. The book is saved before each ledger call. Resume uses the same operation
 * ids, so a crash retries the unfinished step instead of paying twice.
 */
public final class MarketBroker {
    private final JavaPlugin plugin;
    private final MarketBook book;
    private final MarketStore store;
    private final MarketSettings settings;
    private final MarketEconomy economy;
    private boolean chain;

    public MarketBroker(
            JavaPlugin plugin, MarketBook book, MarketStore store, MarketSettings settings, MarketEconomy economy) {
        this.plugin = plugin;
        this.book = book;
        this.store = store;
        this.settings = settings;
        this.economy = economy;
    }

    public MarketBook book() {
        return book;
    }

    public MarketRules rules() {
        return settings.rules();
    }

    public void trade(Player player, String instrumentId, MarketBook.Side side, long coins, Long shownGeneration) {
        book.rememberPlayer(player.getUniqueId());
        long now = System.currentTimeMillis();
        MarketRules rules = rules();
        long cap = MarketJobs.profitCapMinor(player.getUniqueId(), MarketDay.dayKey(now), rules);
        MarketBook.Attempt attempt =
                book.tryAccept(
                        player.getUniqueId(),
                        instrumentId,
                        side,
                        coins,
                        now,
                        MarketDay.dayKey(now),
                        rules,
                        shownGeneration,
                        cap);
        if (attempt.refuse() != MarketBook.Refuse.OK) {
            MarketBook.Inst inst = book.instrument(instrumentId);
            long until = inst == null ? 0L : inst.bandHaltUntilMs;
            player.sendMessage(MarketTexts.explain(attempt.refuse(), until, cap));
            return;
        }
        if (!save()) {
            rollbackUnsent(attempt.order());
            save();
            player.sendMessage(MarketTexts.economy());
            return;
        }
        resume(attempt.order());
    }

    public void resume(MarketBook.Order order) {
        if (order == null || !plugin.isEnabled() || chain) {
            return;
        }
        chain = true;
        dispatch(order);
    }

    public void resumeIfIdle() {
        if (chain) {
            return;
        }
        resume(book.inFlight());
    }

    private void dispatch(MarketBook.Order order) {
        switch (order.status) {
            case BUY_OPEN -> debitBuy(order);
            case BUY_DEBITED -> feeThenApplyBuy(order);
            case REVERSING -> reverseBuy(order);
            case SELL_RESERVED -> paySellEscrow(order);
            case SELL_ESCROW_PAID -> paySellIssue(order);
            case SELL_GROSS_PAID -> feeThenFinishSell(order);
            case SWEEP -> collectSweep(order);
            default -> stop();
        }
    }

    private void stop() {
        chain = false;
    }

    public boolean save() {
        try {
            store.save(book);
            return true;
        } catch (IOException ex) {
            plugin.getLogger().warning("market book save failed");
            return false;
        }
    }

    private void debitBuy(MarketBook.Order order) {
        economy.transfer(order.id, "buy-notional", order.player, economy.escrowId(), order.amountMinor)
                .whenComplete(
                        (pay, err) ->
                                main(
                                        () -> {
                                            if (err != null || pay == null || !pay.ok()) {
                                                book.markFailed(order.id);
                                                save();
                                                tell(order.player, pay != null && pay.nsf() ? MarketTexts.notEnoughCoins() : MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            if (!book.markDebited(order.id) || !save()) {
                                                tell(order.player, MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            feeThenApplyBuy(order);
                                        }));
    }

    private void feeThenApplyBuy(MarketBook.Order order) {
        economy.fee(order.id, "buy-fee", order.player, order.feeMinor)
                .whenComplete(
                        (route, err) ->
                                main(
                                        () -> {
                                            if (err != null || route == null || !route.ok()) {
                                                if (book.markReversing(order.id)) {
                                                    save();
                                                    reverseBuy(order);
                                                } else {
                                                    stop();
                                                }
                                                return;
                                            }
                                            noteFallback(order.id, route);
                                            if (!book.applyBuy(order.id) || !save()) {
                                                tell(order.player, MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            tell(order.player, MarketTexts.bought(name(order), order.amountMinor, order.feeMinor));
                                            tell(order.player, MarketTexts.feeDestination());
                                            stop();
                                        }));
    }

    private void reverseBuy(MarketBook.Order order) {
        economy.transfer(order.id, "buy-rev", economy.escrowId(), order.player, order.amountMinor)
                .whenComplete(
                        (pay, err) ->
                                main(
                                        () -> {
                                            if (err != null || pay == null || !pay.ok()) {
                                                plugin.getLogger().warning("market buy reverse still open " + order.id);
                                                tell(order.player, MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            book.markFailed(order.id);
                                            save();
                                            tell(order.player, MarketTexts.economy());
                                            stop();
                                        }));
    }

    private void paySellEscrow(MarketBook.Order order) {
        economy.transfer(order.id, "sell-escrow", economy.escrowId(), order.player, order.fromEscrowMinor)
                .whenComplete(
                        (pay, err) ->
                                main(
                                        () -> {
                                            if (err != null || pay == null || !pay.ok()) {
                                                book.failSell(order.id);
                                                save();
                                                tell(order.player, MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            if (!book.markSellEscrowPaid(order.id) || !save()) {
                                                tell(order.player, MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            paySellIssue(order);
                                        }));
    }

    private void paySellIssue(MarketBook.Order order) {
        economy.source(order.id, "sell-issue", order.player, order.issueMinor)
                .whenComplete(
                        (pay, err) ->
                                main(
                                        () -> {
                                            if (err != null || pay == null || !pay.ok()) {
                                                plugin.getLogger().warning("market sell issue still open " + order.id);
                                                tell(order.player, MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            if (!book.markSellGrossPaid(order.id) || !save()) {
                                                tell(order.player, MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            feeThenFinishSell(order);
                                        }));
    }

    private void feeThenFinishSell(MarketBook.Order order) {
        economy.fee(order.id, "sell-fee", order.player, order.feeMinor)
                .whenComplete(
                        (route, err) ->
                                main(
                                        () -> {
                                            if (err != null || route == null || !route.ok()) {
                                                plugin.getLogger().warning("market sell fee still open " + order.id);
                                                tell(order.player, MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            noteFallback(order.id, route);
                                            long extra = book.beginSweep(order.id, rules());
                                            save();
                                            if (extra <= 0) {
                                                tellSold(order);
                                                stop();
                                                return;
                                            }
                                            collectSweep(order);
                                        }));
    }

    private void collectSweep(MarketBook.Order order) {
        economy.fee(order.id, "sweep", economy.escrowId(), order.sweepMinor)
                .whenComplete(
                        (route, err) ->
                                main(
                                        () -> {
                                            if (err != null || route == null || !route.ok()) {
                                                plugin.getLogger().warning("market surplus left in escrow " + order.id);
                                                book.abortSweep(order.id);
                                            } else {
                                                noteFallback(order.id, route);
                                                book.finishSweep(order.id);
                                            }
                                            save();
                                            tellSold(order);
                                            stop();
                                        }));
    }

    private void tellSold(MarketBook.Order order) {
        long net = order.proceedsMinor - order.feeMinor;
        tell(order.player, MarketTexts.sold(name(order), order.amountMinor, net, order.feeMinor, order.profitMinor));
        tell(order.player, MarketTexts.feeDestination());
    }

    public long profitCapMinor(UUID player, long nowMs) {
        return MarketJobs.profitCapMinor(player, MarketDay.dayKey(nowMs), rules());
    }

    private void rollbackUnsent(MarketBook.Order order) {
        if (order.side == MarketBook.Side.SELL) {
            book.failSell(order.id);
        } else {
            book.markFailed(order.id);
        }
    }

    private void noteFallback(UUID orderId, FeeSplit.RouteResult route) {
        if (route.treasuryFellBack()) {
            plugin.getLogger().warning("market fee treasury fallback order=" + orderId);
        }
    }

    private void tell(UUID playerId, String message) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && message != null && !message.isBlank()) {
            player.sendMessage(message);
        }
    }

    private static String name(MarketBook.Order order) {
        MarketCatalog.Def def = MarketCatalog.find(order.instrument);
        return def == null ? order.instrument : def.name();
    }

    private void main(Runnable task) {
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, task);
    }

    public void remember(UUID player) {
        book.rememberPlayer(player);
    }

    public void addMobKill(UUID killer) {
        book.rememberPlayer(killer);
        book.addMobs(1);
    }
}
