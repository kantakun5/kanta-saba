package dev.fugu.market;

import dev.fugu.contracts.error.FuguErrorCode;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * One in-flight order. The book is saved before each ledger call. Resume uses the same operation
 * ids, so a crash retries the unfinished step instead of paying twice.
 */
public final class MarketBroker {
    private final MarketBook book;
    private final MarketStore store;
    private final MarketEconomy.Ledger ledger;
    private final Supplier<MarketRules> rulesSupplier;
    private final BooleanSupplier enabled;
    private final Executor mainThread;
    private final BiConsumer<UUID, String> messenger;
    private final Consumer<String> warnLog;
    private final BiConsumer<String, Throwable> errorLog;
    private boolean chain;

    public MarketBroker(
            JavaPlugin plugin, MarketBook book, MarketStore store, MarketSettings settings, MarketEconomy economy) {
        this(
                book,
                store,
                economy.asLedger(),
                settings::rules,
                plugin::isEnabled,
                task -> scheduleMain(plugin, task),
                MarketBroker::sendBukkit,
                msg -> plugin.getLogger().warning(msg),
                (msg, ex) -> plugin.getLogger().log(Level.SEVERE, msg, ex));
    }

    MarketBroker(
            MarketBook book,
            MarketStore store,
            MarketEconomy.Ledger ledger,
            Supplier<MarketRules> rulesSupplier,
            BooleanSupplier enabled,
            Executor mainThread,
            BiConsumer<UUID, String> messenger,
            Logger logger) {
        this(
                book,
                store,
                ledger,
                rulesSupplier,
                enabled,
                mainThread,
                messenger,
                logger::warning,
                (msg, ex) -> logger.log(Level.SEVERE, msg, ex));
    }

    private MarketBroker(
            MarketBook book,
            MarketStore store,
            MarketEconomy.Ledger ledger,
            Supplier<MarketRules> rulesSupplier,
            BooleanSupplier enabled,
            Executor mainThread,
            BiConsumer<UUID, String> messenger,
            Consumer<String> warnLog,
            BiConsumer<String, Throwable> errorLog) {
        this.book = book;
        this.store = store;
        this.ledger = ledger;
        this.rulesSupplier = rulesSupplier;
        this.enabled = enabled;
        this.mainThread = mainThread;
        this.messenger = messenger;
        this.warnLog = warnLog;
        this.errorLog = errorLog;
    }

    public MarketBook book() {
        return book;
    }

    public MarketRules rules() {
        return rulesSupplier.get();
    }

    boolean inFlightActive() {
        return chain;
    }

    public void trade(Player player, String instrumentId, MarketBook.Side side, long coins, Long shownGeneration) {
        trade(player.getUniqueId(), instrumentId, side, coins, shownGeneration, System.currentTimeMillis());
    }

    void trade(
            UUID playerId,
            String instrumentId,
            MarketBook.Side side,
            long coins,
            Long shownGeneration,
            long now) {
        book.rememberPlayer(playerId);
        MarketRules rules = rules();
        long cap = profitCapMinor(playerId, now);
        MarketBook.Attempt attempt =
                book.tryAccept(
                        playerId,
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
            tell(playerId, MarketTexts.explain(attempt.refuse(), until, cap));
            return;
        }
        if (!save()) {
            rollbackUnsent(attempt.order());
            save();
            tell(playerId, MarketTexts.economy());
            return;
        }
        resume(attempt.order());
    }

    public void resume(MarketBook.Order order) {
        if (order == null || !enabled.getAsBoolean() || chain) {
            return;
        }
        chain = true;
        try {
            dispatch(order);
        } catch (Throwable ex) {
            errorLog.accept("market order dispatch threw order=" + order.id, ex);
            stop();
        }
    }

    public boolean refreshExpiredFxHalts() {
        if (book.clearExpiredFxHalts(System.currentTimeMillis(), rules())) {
            return save();
        }
        return false;
    }

    public void resumeIfIdle() {
        refreshExpiredFxHalts();
        if (chain) {
            return;
        }
        resume(book.inFlight());
    }

    private void dispatch(MarketBook.Order order) {
        switch (order.status) {
            case BUY_OPEN -> holdBuy(order);
            case BUY_HELD -> captureBuy(order);
            case BUY_DEBITED -> feeThenApplyBuy(order);
            case REVERSING -> reverseBuy(order);
            case SELL_RESERVED -> paySellEscrow(order);
            case SELL_ESCROW_PAID -> paySellIssue(order);
            case SELL_NET_PAID -> feeThenFinishSell(order, ledger.escrowId());
            case SELL_GROSS_PAID -> feeThenFinishSell(order, order.player);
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
            warnLog.accept("market book save failed");
            return false;
        }
    }

    private void holdBuy(MarketBook.Order order) {
        long totalMinor;
        try {
            totalMinor = Math.addExact(order.amountMinor, order.feeMinor);
        } catch (ArithmeticException ex) {
            book.markFailed(order.id);
            save();
            tell(order.player, MarketTexts.economy());
            stop();
            return;
        }
        ledger.hold(order.id, "buy-hold", order.player, ledger.escrowId(), totalMinor)
                .whenComplete(
                        (pay, err) ->
                                main(
                                        () -> {
                                            if (err != null || pay == null || !pay.ok() || pay.operationId().isBlank()) {
                                                book.markFailed(order.id);
                                                save();
                                                tell(
                                                        order.player,
                                                        pay != null && pay.nsf()
                                                                ? MarketTexts.notEnoughCoins()
                                                                : MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            if (!book.markBuyHeld(order.id, pay.operationId())) {
                                                releaseUnsavedHold(order, pay.operationId());
                                                return;
                                            }
                                            if (!save()) {
                                                // Transition in-memory to REVERSING so resumeIfIdle() releases instead of capturing.
                                                book.markReversing(order.id);
                                                releaseUnsavedHold(order, pay.operationId());
                                                return;
                                            }
                                            captureBuy(order);
                                        }));
    }

    private void releaseUnsavedHold(MarketBook.Order order, String holdOpId) {
        ledger.release(order.id, "buy-save-rel", holdOpId)
                .whenComplete(
                        (rel, err) ->
                                main(
                                        () -> {
                                            if (err == null && rel != null && rel.ok()) {
                                                book.markFailed(order.id);
                                                save();
                                            } else {
                                                warnLog.accept("market buy save-rollback release still open " + order.id);
                                            }
                                            tell(order.player, MarketTexts.economy());
                                            stop();
                                        }));
    }

    private void captureBuy(MarketBook.Order order) {
        if (order.holdOperationId == null || order.holdOperationId.isBlank()) {
            warnLog.accept("market buy missing hold id " + order.id);
            if (book.markReversing(order.id)) {
                save();
            }
            book.markFailed(order.id);
            save();
            tell(order.player, MarketTexts.economy());
            stop();
            return;
        }
        ledger.capture(order.id, "buy-cap", order.holdOperationId)
                .whenComplete(
                        (cap, err) -> {
                            if (err == null && cap != null && cap.ok()) {
                                main(
                                        () -> {
                                            if (!book.markDebited(order.id) || !save()) {
                                                tell(order.player, MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            feeThenApplyBuy(order);
                                        });
                                return;
                            }
                            boolean transientOrUnknown =
                                    err != null || cap == null || cap.isRetryableUnknown();
                            ledger.holdStatus(order.holdOperationId)
                                    .whenComplete(
                                            (lookup, lookupErr) ->
                                                    main(
                                                            () ->
                                                                    handleCaptureFailure(
                                                                            order,
                                                                            cap,
                                                                            transientOrUnknown,
                                                                            lookupErr != null
                                                                                    ? MarketEconomy.HoldLookup.UNKNOWN
                                                                                    : lookup)));
                        });
    }

    private void handleCaptureFailure(
            MarketBook.Order order,
            MarketEconomy.Pay cap,
            boolean transientOrUnknown,
            MarketEconomy.HoldLookup lookup) {
        MarketEconomy.HoldLookup status =
                lookup == null ? MarketEconomy.HoldLookup.UNKNOWN : lookup;
        if (status == MarketEconomy.HoldLookup.COMMITTED) {
            warnLog.accept("market buy capture confirmed via status lookup order=" + order.id);
            if (!book.markDebited(order.id) || !save()) {
                tell(order.player, MarketTexts.economy());
                stop();
                return;
            }
            feeThenApplyBuy(order);
            return;
        }
        if (status == MarketEconomy.HoldLookup.RELEASED
                || status == MarketEconomy.HoldLookup.NOT_FOUND
                || (cap != null && cap.errorCode() == FuguErrorCode.NOT_FOUND)) {
            warnLog.accept("market buy hold already released/absent order=" + order.id + " status=" + status);
            if (book.markReversing(order.id)) {
                save();
            }
            book.markFailed(order.id);
            save();
            tell(order.player, MarketTexts.economy());
            stop();
            return;
        }
        if (transientOrUnknown) {
            warnLog.accept(
                    "market buy capture uncertain; keeping BUY_HELD for retry order="
                            + order.id
                            + (cap != null ? " code=" + cap.errorCode() : ""));
            tell(order.player, MarketTexts.economy());
            stop();
            return;
        }
        if (book.markReversing(order.id)) {
            save();
            reverseBuy(order);
        } else {
            tell(order.player, MarketTexts.economy());
            stop();
        }
    }

    private void feeThenApplyBuy(MarketBook.Order order) {
        UUID feePayer =
                order.holdOperationId != null && !order.holdOperationId.isBlank()
                        ? ledger.escrowId()
                        : order.player;
        ledger.fee(order.id, "buy-fee", feePayer, order.feeMinor)
                .whenComplete(
                        (route, err) ->
                                main(
                                        () -> {
                                            if (err != null || route == null || !route.ok()) {
                                                if (feePayer.equals(order.player) && book.markReversing(order.id)) {
                                                    save();
                                                    reverseBuy(order);
                                                } else {
                                                    warnLog.accept(
                                                            "market buy fee pending order="
                                                                    + order.id
                                                                    + " payer="
                                                                    + feePayer
                                                                    + (route != null
                                                                            ? " burned="
                                                                                    + route.burned()
                                                                                    + " treasury="
                                                                                    + route.treasuryPaid()
                                                                            : ""));
                                                    tell(order.player, MarketTexts.economy());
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
                                            tell(
                                                    order.player,
                                                    MarketTexts.bought(name(order), order.amountMinor, order.feeMinor));
                                            tell(order.player, MarketTexts.feeDestination());
                                            stop();
                                        }));
    }

    private void reverseBuy(MarketBook.Order order) {
        boolean hasHold = order.holdOperationId != null && !order.holdOperationId.isBlank();
        CompletableFuture<MarketEconomy.Pay> undo =
                hasHold
                        ? ledger.release(order.id, "buy-cap-rel", order.holdOperationId)
                        : ledger.transfer(order.id, "buy-rev", ledger.escrowId(), order.player, order.amountMinor);
        undo.whenComplete(
                (pay, err) -> {
                    if (err == null && pay != null && pay.ok()) {
                        main(
                                () -> {
                                    book.markFailed(order.id);
                                    save();
                                    tell(order.player, MarketTexts.economy());
                                    stop();
                                });
                        return;
                    }
                    if (!hasHold) {
                        main(
                                () -> {
                                    warnLog.accept("market buy reverse still open " + order.id);
                                    tell(order.player, MarketTexts.economy());
                                    stop();
                                });
                        return;
                    }
                    ledger.holdStatus(order.holdOperationId)
                            .whenComplete(
                                    (lookup, lookupErr) ->
                                            main(
                                                    () ->
                                                            handleReverseFailure(
                                                                    order,
                                                                    lookupErr != null
                                                                            ? MarketEconomy.HoldLookup.UNKNOWN
                                                                            : lookup)));
                });
    }

    private void handleReverseFailure(MarketBook.Order order, MarketEconomy.HoldLookup lookup) {
        MarketEconomy.HoldLookup status =
                lookup == null ? MarketEconomy.HoldLookup.UNKNOWN : lookup;
        if (status == MarketEconomy.HoldLookup.RELEASED || status == MarketEconomy.HoldLookup.NOT_FOUND) {
            warnLog.accept("market buy reverse resolved as " + status + " order=" + order.id);
            book.markFailed(order.id);
            save();
            tell(order.player, MarketTexts.economy());
            stop();
            return;
        }
        if (status == MarketEconomy.HoldLookup.COMMITTED) {
            warnLog.accept("market buy reverse found hold already committed order=" + order.id);
            if (!book.markDebited(order.id) || !save()) {
                tell(order.player, MarketTexts.economy());
                stop();
                return;
            }
            feeThenApplyBuy(order);
            return;
        }
        warnLog.accept("market buy reverse still open " + order.id + " status=" + status);
        tell(order.player, MarketTexts.economy());
        stop();
    }

    private void paySellEscrow(MarketBook.Order order) {
        long escrowToPlayer = MarketBook.sellEscrowToPlayer(order);
        ledger.transfer(order.id, "sell-escrow", ledger.escrowId(), order.player, escrowToPlayer)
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
        long issueToPlayer = MarketBook.sellIssueToPlayer(order);
        long feeFromIssue = MarketBook.sellFeeFromIssue(order);
        CompletableFuture<MarketEconomy.Pay> playerStep =
                issueToPlayer > 0
                        ? ledger.source(order.id, "sell-issue", order.player, issueToPlayer)
                        : CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        CompletableFuture<MarketEconomy.Pay> feeEscrowStep =
                feeFromIssue > 0
                        ? ledger.source(order.id, "sell-fee-issue", ledger.escrowId(), feeFromIssue)
                        : CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        playerStep
                .thenCombine(
                        feeEscrowStep,
                        (pPay, fPay) -> {
                            if (pPay == null || !pPay.ok() || fPay == null || !fPay.ok()) {
                                return MarketEconomy.Pay.bad(false);
                            }
                            return MarketEconomy.Pay.good();
                        })
                .whenComplete(
                        (pay, err) ->
                                main(
                                        () -> {
                                            if (err != null || pay == null || !pay.ok()) {
                                                warnLog.accept("market sell issue still open " + order.id);
                                                tell(order.player, MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            if (!book.markSellNetPaid(order.id) || !save()) {
                                                tell(order.player, MarketTexts.economy());
                                                stop();
                                                return;
                                            }
                                            feeThenFinishSell(order, ledger.escrowId());
                                        }));
    }

    private void feeThenFinishSell(MarketBook.Order order, UUID feePayer) {
        ledger.fee(order.id, "sell-fee", feePayer, order.feeMinor)
                .whenComplete(
                        (route, err) ->
                                main(
                                        () -> {
                                            if (err != null || route == null || !route.ok()) {
                                                warnLog.accept(
                                                        "market sell fee pending order="
                                                                + order.id
                                                                + " payer="
                                                                + feePayer
                                                                + (route != null
                                                                        ? " burned="
                                                                                + route.burned()
                                                                                + " treasury="
                                                                                + route.treasuryPaid()
                                                                        : ""));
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
        long requestedSweep = order.sweepMinor;
        ledger.fee(order.id, "sweep", ledger.escrowId(), requestedSweep)
                .whenComplete(
                        (route, err) ->
                                main(
                                        () -> {
                                            if (err != null || route == null || !route.ok()) {
                                                long settled =
                                                        route == null
                                                                ? 0L
                                                                : Math.max(
                                                                        0L,
                                                                        Math.min(
                                                                                requestedSweep,
                                                                                route.treasuryPaid() + route.burned()));
                                                long left = requestedSweep - settled;
                                                warnLog.accept(
                                                        "market surplus sweep partial/failed order="
                                                                + order.id
                                                                + " requested="
                                                                + requestedSweep
                                                                + " settled="
                                                                + settled
                                                                + " leftInEscrow="
                                                                + left
                                                                + (route != null
                                                                        ? " treasuryPaid="
                                                                                + route.treasuryPaid()
                                                                                + " burned="
                                                                                + route.burned()
                                                                                + " stuck="
                                                                                + route.treasuryStuck()
                                                                        : " err=" + (err == null ? "null" : err.getMessage())));
                                                book.partialAbortSweep(order.id, settled);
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
        try {
            return MarketJobs.profitCapMinor(player, MarketDay.dayKey(nowMs), rules());
        } catch (Throwable ex) {
            // Unit tests without Bukkit runtime fall back to configured floor.
            return Math.max(0L, rules().capProfitMinor());
        }
    }

    private void rollbackUnsent(MarketBook.Order order) {
        if (order.side == MarketBook.Side.SELL) {
            book.failSell(order.id);
        } else {
            book.markFailed(order.id);
        }
    }

    private void noteFallback(UUID orderId, FeeSplit.RouteResult route) {
        if (route.treasuryStuck()) {
            warnLog.accept(
                    "market fee treasury hold stuck order="
                            + orderId
                            + " burned="
                            + route.burned());
        } else if (route.treasuryFellBack()) {
            warnLog.accept("market fee treasury fallback order=" + orderId);
        }
    }

    private void tell(UUID playerId, String message) {
        if (playerId != null && message != null && !message.isBlank()) {
            messenger.accept(playerId, message);
        }
    }

    private static void sendBukkit(UUID playerId, String message) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) {
            player.sendMessage(message);
        }
    }

    private static String name(MarketBook.Order order) {
        MarketCatalog.Def def = MarketCatalog.find(order.instrument);
        return def == null ? order.instrument : def.name();
    }

    private void main(Runnable task) {
        if (!enabled.getAsBoolean()) {
            stop();
            return;
        }
        try {
            mainThread.execute(
                    () -> {
                        try {
                            task.run();
                        } catch (Throwable ex) {
                            errorLog.accept("market callback threw", ex);
                            stop();
                        }
                    });
        } catch (Throwable ex) {
            errorLog.accept("market schedule failed", ex);
            stop();
        }
    }

    private static void scheduleMain(JavaPlugin plugin, Runnable task) {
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
