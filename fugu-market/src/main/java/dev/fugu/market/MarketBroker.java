package dev.fugu.market;

import dev.fugu.contracts.error.FuguErrorCode;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Coordinates per-player in-flight market orders and FX cutoff pending orders. The SQLite store is
 * saved before each ledger call, and resume replays the same idempotent operation keys.
 */
public final class MarketBroker {
    public static final int MAX_RETRY_ATTEMPTS = 20;
    private static final long BASE_BACKOFF_MS = 10_000L;
    private static final long MAX_BACKOFF_MS = 300_000L;
    private static final long STUCK_BACKOFF_MS = 600_000L;

    private final MarketBook book;
    private final MarketStore store;
    private final MarketEconomy.Ledger ledger;
    private final Supplier<MarketRules> rulesSupplier;
    private final BooleanSupplier enabled;
    private final Executor mainThread;
    private final BiConsumer<UUID, String> messenger;
    private final Consumer<String> warnLog;
    private final BiConsumer<String, Throwable> errorLog;
    private final LongSupplier clock;
    private final Set<UUID> activeOrders = new LinkedHashSet<>();
    private final Set<UUID> activePending = new LinkedHashSet<>();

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
                (msg, ex) -> plugin.getLogger().log(Level.SEVERE, msg, ex),
                System::currentTimeMillis);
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
                (msg, ex) -> logger.log(Level.SEVERE, msg, ex),
                System::currentTimeMillis);
    }

    MarketBroker(
            MarketBook book,
            MarketStore store,
            MarketEconomy.Ledger ledger,
            Supplier<MarketRules> rulesSupplier,
            BooleanSupplier enabled,
            Executor mainThread,
            BiConsumer<UUID, String> messenger,
            Logger logger,
            LongSupplier clock) {
        this(
                book,
                store,
                ledger,
                rulesSupplier,
                enabled,
                mainThread,
                messenger,
                logger::warning,
                (msg, ex) -> logger.log(Level.SEVERE, msg, ex),
                clock);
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
            BiConsumer<String, Throwable> errorLog,
            LongSupplier clock) {
        this.book = book;
        this.store = store;
        this.ledger = ledger;
        this.rulesSupplier = rulesSupplier;
        this.enabled = enabled;
        this.mainThread = mainThread;
        this.messenger = messenger;
        this.warnLog = warnLog;
        this.errorLog = errorLog;
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    public MarketBook book() {
        return book;
    }

    public MarketStore store() {
        return store;
    }

    public MarketRules rules() {
        return rulesSupplier.get();
    }

    boolean inFlightActive() {
        return !activeOrders.isEmpty() || !activePending.isEmpty();
    }

    boolean isOrderActive(UUID orderId) {
        return activeOrders.contains(orderId);
    }

    public int stuckOrderCount() {
        int count = 0;
        for (MarketBook.Order order : book.inFlightOrders()) {
            if (order.attempts >= MAX_RETRY_ATTEMPTS) {
                count++;
            }
        }
        for (MarketBook.FxPending pending : book.activeFxPending()) {
            if (pending.attempts >= MAX_RETRY_ATTEMPTS) {
                count++;
            }
        }
        return count;
    }

    static long backoffMs(int attempts) {
        if (attempts <= 0) {
            return 0L;
        }
        if (attempts >= MAX_RETRY_ATTEMPTS) {
            return STUCK_BACKOFF_MS;
        }
        int shift = Math.min(5, attempts - 1);
        return Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS * (1L << shift));
    }

    public void trade(Player player, String instrumentId, MarketBook.Side side, long coins, Long shownGeneration) {
        trade(player.getUniqueId(), instrumentId, side, coins, shownGeneration, clock.getAsLong());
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
        MarketBook.Inst inst = book.instrument(instrumentId);
        if (inst != null && book.usesFxCutoff(inst, rules)) {
            submitFxPending(playerId, instrumentId, side, coins, now, rules);
            return;
        }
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
        resume(attempt.order(), false);
    }

    private void submitFxPending(
            UUID playerId,
            String instrumentId,
            MarketBook.Side side,
            long coins,
            long now,
            MarketRules rules) {
        MarketBook.FxPendingAttempt attempt =
                book.tryAcceptFxPending(playerId, instrumentId, side, coins, now, MarketDay.dayKey(now), rules);
        if (attempt.refuse() != MarketBook.Refuse.OK) {
            tell(playerId, MarketTexts.refuse(attempt.refuse()));
            return;
        }
        MarketBook.FxPending pending = attempt.pending();
        if (!save()) {
            book.markFxPendingFailed(pending.id);
            save();
            tell(playerId, MarketTexts.economy());
            return;
        }
        if (pending.side == MarketBook.Side.SELL) {
            tell(playerId, MarketTexts.fxPendingSell(name(pending.instrument), pending.amountMinor, pending.cutoffAtMs));
            return;
        }
        resumePending(pending, false);
    }

    public void cancelFxPending(Player player, String token) {
        MarketBook.FxPending found = book.findOpenFxPending(player.getUniqueId(), token);
        if (found == null) {
            tell(player.getUniqueId(), MarketTexts.noPendingFound());
            return;
        }
        cancelFxPending(player.getUniqueId(), found.id, clock.getAsLong());
    }

    public void cancelFxPending(UUID playerId, UUID pendingId) {
        cancelFxPending(playerId, pendingId, clock.getAsLong());
    }

    void cancelFxPending(UUID playerId, UUID pendingId, long now) {
        MarketBook.CancelAttempt attempt = book.beginCancelFxPending(playerId, pendingId, now);
        switch (attempt.status()) {
            case NOT_FOUND -> tell(playerId, MarketTexts.noPendingFound());
            case BUSY -> tell(playerId, MarketTexts.refuse(MarketBook.Refuse.BUSY));
            case CUTOFF_PASSED -> tell(playerId, MarketTexts.fxCancelCutoffPassed());
            case CANCELLED_IMMEDIATELY -> {
                if (!save()) {
                    book.rollbackUnsentCancel(attempt);
                    save();
                    tell(playerId, MarketTexts.economy());
                    return;
                }
                tell(
                        playerId,
                        MarketTexts.fxCancelled(
                                name(attempt.pending().instrument), attempt.pending().amountMinor));
            }
            case RELEASING_HOLD -> {
                if (!save()) {
                    book.rollbackUnsentCancel(attempt);
                    save();
                    tell(playerId, MarketTexts.economy());
                    return;
                }
                resumePending(attempt.pending(), false);
            }
        }
    }

    /**
     * Settles all eligible {@code OPEN} FX pending orders for {@code instrumentId} using the
     * instrument's latest official publication.
     */
    public int settleEligibleFxPending(
            String instrumentId, String newObservationDate, long newQuotedAtMs, boolean forceForAdminPublish) {
        List<MarketBook.FxPending> eligible =
                book.eligibleFxPendingForSettlement(instrumentId, newObservationDate, newQuotedAtMs, forceForAdminPublish);
        if (eligible.isEmpty()) {
            return 0;
        }
        long now = clock.getAsLong();
        String dayKey = MarketDay.dayKey(now);
        MarketRules rules = rules();
        int promoted = 0;
        for (MarketBook.FxPending pending : eligible) {
            long cap = profitCapMinor(pending.player, now);
            MarketBook.PromoteResult res =
                    book.promoteFxPendingToOrder(pending.id, now, dayKey, rules, cap);
            switch (res.kind()) {
                case PROMOTED -> {
                    if (!save()) {
                        book.rollbackUnsentPromotion(res);
                        save();
                        continue;
                    }
                    promoted++;
                    resume(res.order(), false);
                }
                case CANCEL_BUY_HOLD -> {
                    if (!save()) {
                        book.rollbackUnsentPromotion(res);
                        save();
                        continue;
                    }
                    tell(pending.player, MarketTexts.fxSettleBuyCancelled(name(pending.instrument), res.refuse()));
                    resumePending(pending, false);
                }
                case REFUNDED_SELL_POSITION -> {
                    if (!save()) {
                        book.rollbackUnsentPromotion(res);
                        save();
                        continue;
                    }
                    tell(pending.player, MarketTexts.fxSettleSellRefunded(name(pending.instrument), res.refuse()));
                }
                case SKIPPED -> {
                    // Player busy or instrument halted; picked up on next resumeIfIdle().
                }
            }
        }
        return promoted;
    }

    public void resume(MarketBook.Order order) {
        resume(order, false);
    }

    private void resume(MarketBook.Order order, boolean fromRetry) {
        if (order == null || !enabled.getAsBoolean() || !activeOrders.add(order.id)) {
            return;
        }
        try {
            dispatch(order, fromRetry);
        } catch (Throwable ex) {
            errorLog.accept("market order dispatch threw order=" + order.id, ex);
            if (fromRetry) {
                recordOrderRetryFailure(order);
            }
            stopOrder(order.id);
        }
    }

    private void resumePending(MarketBook.FxPending pending, boolean fromRetry) {
        if (pending == null || !enabled.getAsBoolean() || !activePending.add(pending.id)) {
            return;
        }
        try {
            if (pending.status == MarketBook.FxPendingStatus.HOLDING) {
                holdPendingBuy(pending, fromRetry);
            } else if (pending.status == MarketBook.FxPendingStatus.CANCELLING) {
                releasePendingBuy(pending, fromRetry);
            } else {
                stopPending(pending.id);
            }
        } catch (Throwable ex) {
            errorLog.accept("market fx pending dispatch threw pending=" + pending.id, ex);
            if (fromRetry) {
                recordPendingRetryFailure(pending);
            }
            stopPending(pending.id);
        }
    }

    public boolean refreshExpiredFxHalts() {
        if (book.clearExpiredFxHalts(clock.getAsLong(), rules())) {
            return save();
        }
        return false;
    }

    public void resumeIfIdle() {
        refreshExpiredFxHalts();
        long now = clock.getAsLong();
        for (MarketBook.FxPending pending : book.activeFxPending()) {
            if ((pending.status == MarketBook.FxPendingStatus.HOLDING
                            || pending.status == MarketBook.FxPendingStatus.CANCELLING)
                    && !activePending.contains(pending.id)
                    && now >= pending.nextRetryAtMs) {
                resumePending(pending, true);
            }
        }
        for (MarketBook.Order order : book.inFlightOrders()) {
            if (!activeOrders.contains(order.id) && now >= order.nextRetryAtMs) {
                resume(order, true);
            }
        }
        for (MarketCatalog.Def def : MarketCatalog.fxDefs()) {
            MarketBook.Inst inst = book.instrument(def.id());
            if (inst != null
                    && !inst.admin
                    && !inst.halted
                    && inst.index > 0
                    && inst.lastRealObservationDate != null
                    && !inst.lastRealObservationDate.isBlank()) {
                settleEligibleFxPending(def.id(), inst.lastRealObservationDate, inst.lastRealQuotedAt, false);
            }
        }
    }

    private void dispatch(MarketBook.Order order, boolean fromRetry) {
        switch (order.status) {
            case BUY_OPEN -> holdBuy(order, fromRetry);
            case BUY_HELD -> captureBuy(order, fromRetry);
            case BUY_DEBITED -> feeThenApplyBuy(order, fromRetry);
            case REVERSING -> reverseBuy(order, fromRetry);
            case SELL_RESERVED -> paySellEscrow(order, fromRetry);
            case SELL_ESCROW_PAID -> paySellIssue(order, fromRetry);
            case SELL_NET_PAID -> feeThenFinishSell(order, ledger.escrowId(), fromRetry);
            case SELL_GROSS_PAID -> feeThenFinishSell(order, order.player, fromRetry);
            case SWEEP -> collectSweep(order, fromRetry);
            default -> stopOrder(order.id);
        }
    }

    private void stopOrder(UUID orderId) {
        activeOrders.remove(orderId);
    }

    private void stopPending(UUID pendingId) {
        activePending.remove(pendingId);
    }

    private void recordOrderRetryFailure(MarketBook.Order order) {
        order.attempts++;
        order.nextRetryAtMs = clock.getAsLong() + backoffMs(order.attempts);
        save();
        if (order.attempts == MAX_RETRY_ATTEMPTS) {
            errorLog.accept(
                    "market order reached max retries (" + MAX_RETRY_ATTEMPTS + ") order=" + order.id
                            + " status=" + order.status + " player=" + order.player,
                    null);
        }
    }

    private void recordPendingRetryFailure(MarketBook.FxPending pending) {
        pending.attempts++;
        pending.nextRetryAtMs = clock.getAsLong() + backoffMs(pending.attempts);
        save();
        if (pending.attempts == MAX_RETRY_ATTEMPTS) {
            errorLog.accept(
                    "market fx pending reached max retries (" + MAX_RETRY_ATTEMPTS + ") id=" + pending.id
                            + " status=" + pending.status + " player=" + pending.player,
                    null);
        }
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

    private void holdPendingBuy(MarketBook.FxPending pending, boolean fromRetry) {
        long totalMinor;
        try {
            totalMinor = Math.addExact(pending.amountMinor, pending.feeMinor);
        } catch (ArithmeticException ex) {
            book.markFxPendingFailed(pending.id);
            save();
            tell(pending.player, MarketTexts.economy());
            stopPending(pending.id);
            return;
        }
        ledger.hold(pending.id, "fx-buy-hold", pending.player, ledger.escrowId(), totalMinor)
                .whenComplete(
                        (pay, err) ->
                                mainPending(
                                        pending.id,
                                        () -> {
                                            if (err != null || pay == null || !pay.ok() || pay.operationId().isBlank()) {
                                                boolean retryable =
                                                        err != null || pay == null || pay.isRetryableUnknown();
                                                if (retryable) {
                                                    warnLog.accept(
                                                            "market fx pending hold uncertain; keeping HOLDING for retry id="
                                                                    + pending.id
                                                                    + (pay != null ? " code=" + pay.errorCode() : ""));
                                                    if (fromRetry) {
                                                        recordPendingRetryFailure(pending);
                                                    }
                                                    tell(pending.player, MarketTexts.economy());
                                                    stopPending(pending.id);
                                                    return;
                                                }
                                                book.markFxPendingFailed(pending.id);
                                                save();
                                                tell(
                                                        pending.player,
                                                        pay != null && pay.nsf()
                                                                ? MarketTexts.notEnoughCoins()
                                                                : MarketTexts.economy());
                                                stopPending(pending.id);
                                                return;
                                            }
                                            if (!book.markFxPendingHeld(pending.id, pay.operationId())) {
                                                releaseUnsavedPendingHold(pending, pay.operationId());
                                                return;
                                            }
                                            if (!save()) {
                                                book.markFxPendingCancelling(pending.id);
                                                releaseUnsavedPendingHold(pending, pay.operationId());
                                                return;
                                            }
                                            tell(
                                                    pending.player,
                                                    MarketTexts.fxPendingBuy(
                                                            name(pending.instrument),
                                                            pending.amountMinor,
                                                            pending.feeMinor,
                                                            pending.cutoffAtMs));
                                            stopPending(pending.id);
                                        }));
    }

    private void releaseUnsavedPendingHold(MarketBook.FxPending pending, String holdOpId) {
        ledger.release(pending.id, "fx-buy-save-rel", holdOpId)
                .whenComplete(
                        (rel, err) ->
                                mainPending(
                                        pending.id,
                                        () -> {
                                            if (err == null && rel != null && rel.ok()) {
                                                book.markFxPendingFailed(pending.id);
                                                save();
                                            } else {
                                                warnLog.accept("market fx pending save-rollback release still open " + pending.id);
                                            }
                                            tell(pending.player, MarketTexts.economy());
                                            stopPending(pending.id);
                                        }));
    }

    private void releasePendingBuy(MarketBook.FxPending pending, boolean fromRetry) {
        if (pending.holdOperationId == null || pending.holdOperationId.isBlank()) {
            book.markFxPendingCancelled(pending.id);
            save();
            tell(pending.player, MarketTexts.fxCancelled(name(pending.instrument), pending.amountMinor));
            stopPending(pending.id);
            return;
        }
        ledger.release(pending.id, "fx-buy-cancel", pending.holdOperationId)
                .whenComplete(
                        (pay, err) -> {
                            if (err == null && pay != null && pay.ok()) {
                                mainPending(
                                        pending.id,
                                        () -> {
                                            book.markFxPendingCancelled(pending.id);
                                            save();
                                            tell(
                                                    pending.player,
                                                    MarketTexts.fxCancelled(
                                                            name(pending.instrument), pending.amountMinor));
                                            stopPending(pending.id);
                                        });
                                return;
                            }
                            ledger.holdStatus(pending.holdOperationId)
                                    .whenComplete(
                                            (lookup, lookupErr) ->
                                                    mainPending(
                                                            pending.id,
                                                            () -> {
                                                                MarketEconomy.HoldLookup status =
                                                                        lookupErr != null || lookup == null
                                                                                ? MarketEconomy.HoldLookup.UNKNOWN
                                                                                : lookup;
                                                                if (status == MarketEconomy.HoldLookup.RELEASED
                                                                        || status == MarketEconomy.HoldLookup.NOT_FOUND) {
                                                                    book.markFxPendingCancelled(pending.id);
                                                                    save();
                                                                    tell(
                                                                            pending.player,
                                                                            MarketTexts.fxCancelled(
                                                                                    name(pending.instrument),
                                                                                    pending.amountMinor));
                                                                    stopPending(pending.id);
                                                                    return;
                                                                }
                                                                warnLog.accept(
                                                                        "market fx pending cancel still open "
                                                                                + pending.id
                                                                                + " status="
                                                                                + status);
                                                                if (fromRetry) {
                                                                    recordPendingRetryFailure(pending);
                                                                }
                                                                tell(pending.player, MarketTexts.economy());
                                                                stopPending(pending.id);
                                                            }));
                        });
    }

    private void holdBuy(MarketBook.Order order, boolean fromRetry) {
        long totalMinor;
        try {
            totalMinor = Math.addExact(order.amountMinor, order.feeMinor);
        } catch (ArithmeticException ex) {
            book.markFailed(order.id);
            save();
            tell(order.player, MarketTexts.economy());
            stopOrder(order.id);
            return;
        }
        ledger.hold(order.id, "buy-hold", order.player, ledger.escrowId(), totalMinor)
                .whenComplete(
                        (pay, err) ->
                                mainOrder(
                                        order.id,
                                        () -> {
                                            if (err != null || pay == null || !pay.ok() || pay.operationId().isBlank()) {
                                                boolean retryable =
                                                        err != null || pay == null || pay.isRetryableUnknown();
                                                if (retryable) {
                                                    warnLog.accept(
                                                            "market buy hold uncertain; keeping BUY_OPEN for retry order="
                                                                    + order.id
                                                                    + (pay != null ? " code=" + pay.errorCode() : ""));
                                                    if (fromRetry) {
                                                        recordOrderRetryFailure(order);
                                                    }
                                                    tell(order.player, MarketTexts.economy());
                                                    stopOrder(order.id);
                                                    return;
                                                }
                                                book.markFailed(order.id);
                                                save();
                                                tell(
                                                        order.player,
                                                        pay != null && pay.nsf()
                                                                ? MarketTexts.notEnoughCoins()
                                                                : MarketTexts.economy());
                                                stopOrder(order.id);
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
                                            captureBuy(order, fromRetry);
                                        }));
    }

    private void releaseUnsavedHold(MarketBook.Order order, String holdOpId) {
        ledger.release(order.id, "buy-save-rel", holdOpId)
                .whenComplete(
                        (rel, err) ->
                                mainOrder(
                                        order.id,
                                        () -> {
                                            if (err == null && rel != null && rel.ok()) {
                                                book.markFailed(order.id);
                                                save();
                                            } else {
                                                warnLog.accept("market buy save-rollback release still open " + order.id);
                                            }
                                            tell(order.player, MarketTexts.economy());
                                            stopOrder(order.id);
                                        }));
    }

    private void captureBuy(MarketBook.Order order, boolean fromRetry) {
        if (order.holdOperationId == null || order.holdOperationId.isBlank()) {
            warnLog.accept("market buy missing hold id " + order.id);
            if (book.markReversing(order.id)) {
                save();
            }
            book.markFailed(order.id);
            save();
            tell(order.player, MarketTexts.economy());
            stopOrder(order.id);
            return;
        }
        ledger.capture(order.id, "buy-cap", order.holdOperationId)
                .whenComplete(
                        (cap, err) -> {
                            if (err == null && cap != null && cap.ok()) {
                                mainOrder(
                                        order.id,
                                        () -> {
                                            if (!book.markDebited(order.id) || !save()) {
                                                if (fromRetry) {
                                                    recordOrderRetryFailure(order);
                                                }
                                                tell(order.player, MarketTexts.economy());
                                                stopOrder(order.id);
                                                return;
                                            }
                                            feeThenApplyBuy(order, fromRetry);
                                        });
                                return;
                            }
                            boolean transientOrUnknown =
                                    err != null || cap == null || cap.isRetryableUnknown();
                            ledger.holdStatus(order.holdOperationId)
                                    .whenComplete(
                                            (lookup, lookupErr) ->
                                                    mainOrder(
                                                            order.id,
                                                            () ->
                                                                    handleCaptureFailure(
                                                                            order,
                                                                            cap,
                                                                            transientOrUnknown,
                                                                            lookupErr != null
                                                                                    ? MarketEconomy.HoldLookup.UNKNOWN
                                                                                    : lookup,
                                                                            fromRetry)));
                        });
    }

    private void handleCaptureFailure(
            MarketBook.Order order,
            MarketEconomy.Pay cap,
            boolean transientOrUnknown,
            MarketEconomy.HoldLookup lookup,
            boolean fromRetry) {
        MarketEconomy.HoldLookup status =
                lookup == null ? MarketEconomy.HoldLookup.UNKNOWN : lookup;
        if (status == MarketEconomy.HoldLookup.COMMITTED) {
            warnLog.accept("market buy capture confirmed via status lookup order=" + order.id);
            if (!book.markDebited(order.id) || !save()) {
                if (fromRetry) {
                    recordOrderRetryFailure(order);
                }
                tell(order.player, MarketTexts.economy());
                stopOrder(order.id);
                return;
            }
            feeThenApplyBuy(order, fromRetry);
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
            stopOrder(order.id);
            return;
        }
        if (transientOrUnknown) {
            warnLog.accept(
                    "market buy capture uncertain; keeping BUY_HELD for retry order="
                            + order.id
                            + (cap != null ? " code=" + cap.errorCode() : ""));
            if (fromRetry) {
                recordOrderRetryFailure(order);
            }
            tell(order.player, MarketTexts.economy());
            stopOrder(order.id);
            return;
        }
        if (book.markReversing(order.id)) {
            save();
            reverseBuy(order, fromRetry);
        } else {
            if (fromRetry) {
                recordOrderRetryFailure(order);
            }
            tell(order.player, MarketTexts.economy());
            stopOrder(order.id);
        }
    }

    private void feeThenApplyBuy(MarketBook.Order order, boolean fromRetry) {
        UUID feePayer =
                order.holdOperationId != null && !order.holdOperationId.isBlank()
                        ? ledger.escrowId()
                        : order.player;
        ledger.fee(order.id, "buy-fee", feePayer, order.feeMinor)
                .whenComplete(
                        (route, err) ->
                                mainOrder(
                                        order.id,
                                        () -> {
                                            if (err != null || route == null || !route.ok()) {
                                                if (feePayer.equals(order.player) && book.markReversing(order.id)) {
                                                    save();
                                                    reverseBuy(order, fromRetry);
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
                                                    if (fromRetry) {
                                                        recordOrderRetryFailure(order);
                                                    }
                                                    tell(order.player, MarketTexts.economy());
                                                    stopOrder(order.id);
                                                }
                                                return;
                                            }
                                            noteFallback(order.id, route);
                                            if (!book.applyBuy(order.id, clock.getAsLong()) || !save()) {
                                                if (fromRetry) {
                                                    recordOrderRetryFailure(order);
                                                }
                                                tell(order.player, MarketTexts.economy());
                                                stopOrder(order.id);
                                                return;
                                            }
                                            recordSettledTrade(order);
                                            tell(
                                                    order.player,
                                                    MarketTexts.bought(
                                                            name(order.instrument), order.amountMinor, order.feeMinor));
                                            tell(order.player, MarketTexts.feeDestination());
                                            stopOrder(order.id);
                                        }));
    }

    private void reverseBuy(MarketBook.Order order, boolean fromRetry) {
        boolean hasHold = order.holdOperationId != null && !order.holdOperationId.isBlank();
        CompletableFuture<MarketEconomy.Pay> undo =
                hasHold
                        ? ledger.release(order.id, "buy-cap-rel", order.holdOperationId)
                        : ledger.transfer(order.id, "buy-rev", ledger.escrowId(), order.player, order.amountMinor);
        undo.whenComplete(
                (pay, err) -> {
                    if (err == null && pay != null && pay.ok()) {
                        mainOrder(
                                order.id,
                                () -> {
                                    book.markFailed(order.id);
                                    save();
                                    tell(order.player, MarketTexts.economy());
                                    stopOrder(order.id);
                                });
                        return;
                    }
                    if (!hasHold) {
                        mainOrder(
                                order.id,
                                () -> {
                                    warnLog.accept("market buy reverse still open " + order.id);
                                    if (fromRetry) {
                                        recordOrderRetryFailure(order);
                                    }
                                    tell(order.player, MarketTexts.economy());
                                    stopOrder(order.id);
                                });
                        return;
                    }
                    ledger.holdStatus(order.holdOperationId)
                            .whenComplete(
                                    (lookup, lookupErr) ->
                                            mainOrder(
                                                    order.id,
                                                    () ->
                                                            handleReverseFailure(
                                                                    order,
                                                                    lookupErr != null
                                                                            ? MarketEconomy.HoldLookup.UNKNOWN
                                                                            : lookup,
                                                                    fromRetry)));
                });
    }

    private void handleReverseFailure(MarketBook.Order order, MarketEconomy.HoldLookup lookup, boolean fromRetry) {
        MarketEconomy.HoldLookup status =
                lookup == null ? MarketEconomy.HoldLookup.UNKNOWN : lookup;
        if (status == MarketEconomy.HoldLookup.RELEASED || status == MarketEconomy.HoldLookup.NOT_FOUND) {
            warnLog.accept("market buy reverse resolved as " + status + " order=" + order.id);
            book.markFailed(order.id);
            save();
            tell(order.player, MarketTexts.economy());
            stopOrder(order.id);
            return;
        }
        if (status == MarketEconomy.HoldLookup.COMMITTED) {
            warnLog.accept("market buy reverse found hold already committed order=" + order.id);
            if (!book.markDebited(order.id) || !save()) {
                if (fromRetry) {
                    recordOrderRetryFailure(order);
                }
                tell(order.player, MarketTexts.economy());
                stopOrder(order.id);
                return;
            }
            feeThenApplyBuy(order, fromRetry);
            return;
        }
        warnLog.accept("market buy reverse still open " + order.id + " status=" + status);
        if (fromRetry) {
            recordOrderRetryFailure(order);
        }
        tell(order.player, MarketTexts.economy());
        stopOrder(order.id);
    }

    private void paySellEscrow(MarketBook.Order order, boolean fromRetry) {
        long escrowToPlayer = MarketBook.sellEscrowToPlayer(order);
        ledger.transfer(order.id, "sell-escrow", ledger.escrowId(), order.player, escrowToPlayer)
                .whenComplete(
                        (pay, err) ->
                                mainOrder(
                                        order.id,
                                        () -> {
                                            if (err != null || pay == null || !pay.ok()) {
                                                boolean retryable =
                                                        err != null || pay == null || pay.isRetryableUnknown();
                                                if (retryable) {
                                                    warnLog.accept(
                                                            "market sell escrow uncertain; keeping SELL_RESERVED for retry order="
                                                                    + order.id
                                                                    + (pay != null ? " code=" + pay.errorCode() : ""));
                                                    if (fromRetry) {
                                                        recordOrderRetryFailure(order);
                                                    }
                                                    tell(order.player, MarketTexts.economy());
                                                    stopOrder(order.id);
                                                    return;
                                                }
                                                book.failSell(order.id);
                                                save();
                                                tell(order.player, MarketTexts.economy());
                                                stopOrder(order.id);
                                                return;
                                            }
                                            if (!book.markSellEscrowPaid(order.id) || !save()) {
                                                if (fromRetry) {
                                                    recordOrderRetryFailure(order);
                                                }
                                                tell(order.player, MarketTexts.economy());
                                                stopOrder(order.id);
                                                return;
                                            }
                                            paySellIssue(order, fromRetry);
                                        }));
    }

    private void paySellIssue(MarketBook.Order order, boolean fromRetry) {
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
                                mainOrder(
                                        order.id,
                                        () -> {
                                            if (err != null || pay == null || !pay.ok()) {
                                                warnLog.accept("market sell issue still open " + order.id);
                                                if (fromRetry) {
                                                    recordOrderRetryFailure(order);
                                                }
                                                tell(order.player, MarketTexts.economy());
                                                stopOrder(order.id);
                                                return;
                                            }
                                            if (!book.markSellNetPaid(order.id) || !save()) {
                                                if (fromRetry) {
                                                    recordOrderRetryFailure(order);
                                                }
                                                tell(order.player, MarketTexts.economy());
                                                stopOrder(order.id);
                                                return;
                                            }
                                            feeThenFinishSell(order, ledger.escrowId(), fromRetry);
                                        }));
    }

    private void feeThenFinishSell(MarketBook.Order order, UUID feePayer, boolean fromRetry) {
        ledger.fee(order.id, "sell-fee", feePayer, order.feeMinor)
                .whenComplete(
                        (route, err) ->
                                mainOrder(
                                        order.id,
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
                                                if (fromRetry) {
                                                    recordOrderRetryFailure(order);
                                                }
                                                tell(order.player, MarketTexts.economy());
                                                stopOrder(order.id);
                                                return;
                                            }
                                            noteFallback(order.id, route);
                                            long extra = book.beginSweep(order.id, rules());
                                            save();
                                            if (extra <= 0) {
                                                recordSettledTrade(order);
                                                tellSold(order);
                                                stopOrder(order.id);
                                                return;
                                            }
                                            collectSweep(order, fromRetry);
                                        }));
    }

    private void collectSweep(MarketBook.Order order, boolean fromRetry) {
        long requestedSweep = order.sweepMinor;
        ledger.fee(order.id, "sweep", ledger.escrowId(), requestedSweep)
                .whenComplete(
                        (route, err) ->
                                mainOrder(
                                        order.id,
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
                                            recordSettledTrade(order);
                                            tellSold(order);
                                            stopOrder(order.id);
                                        }));
    }

    private void recordSettledTrade(MarketBook.Order order) {
        long now = clock.getAsLong();
        try {
            boolean inserted =
                    store.insertTrade(
                            order.id,
                            order.player,
                            order.instrument,
                            order.side,
                            order.unitsScaled,
                            order.amountMinor,
                            order.index,
                            order.feeMinor,
                            order.profitMinor,
                            now);
            if (inserted) {
                store.recordTradeVolumeCandles(order.instrument, order.index, order.amountMinor, now, order.dayKey);
            }
        } catch (IOException ex) {
            warnLog.accept("market trade history write failed order=" + order.id);
        }
    }

    private void tellSold(MarketBook.Order order) {
        long net = order.proceedsMinor - order.feeMinor;
        tell(
                order.player,
                MarketTexts.sold(
                        name(order.instrument), order.amountMinor, net, order.feeMinor, order.profitMinor));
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

    private static String name(String instrumentId) {
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        return def == null ? instrumentId : def.name();
    }

    private void mainOrder(UUID orderId, Runnable task) {
        if (!enabled.getAsBoolean()) {
            stopOrder(orderId);
            return;
        }
        try {
            mainThread.execute(
                    () -> {
                        try {
                            task.run();
                        } catch (Throwable ex) {
                            errorLog.accept("market callback threw order=" + orderId, ex);
                            stopOrder(orderId);
                        }
                    });
        } catch (Throwable ex) {
            errorLog.accept("market schedule failed order=" + orderId, ex);
            stopOrder(orderId);
        }
    }

    private void mainPending(UUID pendingId, Runnable task) {
        if (!enabled.getAsBoolean()) {
            stopPending(pendingId);
            return;
        }
        try {
            mainThread.execute(
                    () -> {
                        try {
                            task.run();
                        } catch (Throwable ex) {
                            errorLog.accept("market pending callback threw id=" + pendingId, ex);
                            stopPending(pendingId);
                        }
                    });
        } catch (Throwable ex) {
            errorLog.accept("market pending schedule failed id=" + pendingId, ex);
            stopPending(pendingId);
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
