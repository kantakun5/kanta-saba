package dev.fugu.market;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.contracts.error.FuguErrorCode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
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
    private final BiConsumer<UUID, String> actionBarMessenger;
    private final Supplier<Set<UUID>> onlinePlayersSupplier;
    private final Consumer<String> warnLog;
    private final BiConsumer<String, Throwable> errorLog;
    private final LongSupplier clock;
    private final Set<UUID> activeOrders = new LinkedHashSet<>();
    private final Set<UUID> activePending = new LinkedHashSet<>();
    private final Set<UUID> activeLimits = new LinkedHashSet<>();
    private final Set<String> activeDividends = new LinkedHashSet<>();
    private final List<MarketNews.Listener> newsListeners = new CopyOnWriteArrayList<>();
    private final List<Runnable> changeListeners = new CopyOnWriteArrayList<>();
    private volatile BiPredicate<UUID, MarketNews.Entry> newsToastDeliverer;
    private volatile BiConsumer<UUID, String> noticeListener;
    private MarketRanking.Snapshot cachedRanking;
    private long cachedRankingAtMs;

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
                MarketBroker::sendBukkitActionBar,
                MarketBroker::onlineBukkitPlayerIds,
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
                (u, m) -> {},
                () -> knownPlayerUuids(book),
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
                (u, m) -> {},
                () -> knownPlayerUuids(book),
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
            BiConsumer<UUID, String> actionBarMessenger,
            Supplier<Set<UUID>> onlinePlayersSupplier,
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
        this.actionBarMessenger = actionBarMessenger;
        this.onlinePlayersSupplier = onlinePlayersSupplier;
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
        return !activeOrders.isEmpty()
                || !activePending.isEmpty()
                || !activeLimits.isEmpty()
                || !activeDividends.isEmpty();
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
        for (MarketBook.LimitOrder lo : book.activeLimitOrders()) {
            if (lo.attempts >= MAX_RETRY_ATTEMPTS) {
                count++;
            }
        }
        for (MarketBook.DividendPayout dp : book.pendingDividends()) {
            if (dp.attempts >= MAX_RETRY_ATTEMPTS) {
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
        for (MarketBook.LimitOrder lo : book.activeLimitOrders()) {
            if ((lo.status == MarketBook.LimitStatus.HOLDING
                            || lo.status == MarketBook.LimitStatus.CANCELLING
                            || lo.status == MarketBook.LimitStatus.EXPIRING)
                    && !activeLimits.contains(lo.id)
                    && now >= lo.nextRetryAtMs) {
                resumeLimit(lo, true);
            }
        }
        for (MarketBook.DividendPayout dp : book.pendingDividends()) {
            if (!activeDividends.contains(dp.key()) && now >= dp.nextRetryAtMs) {
                resumeDividend(dp, true);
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
        processLimitOrders();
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
        cachedRanking = null;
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
                                            markGuideMarketStep(order.player);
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
                notifyChanged();
            }
        } catch (IOException ex) {
            warnLog.accept("market trade history write failed order=" + order.id);
        }
    }

    private void markGuideMarketStep(UUID playerId) {
        try {
            Player player = playerId == null ? null : Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) {
                AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH5_MARKET);
            } else {
                AdventureGuideSignals.markStep(playerId, AdventureGuideSteps.CH5_MARKET);
            }
        } catch (Throwable ignored) {
            // guide is optional; never affect the primary action
        }
    }

    private void tellSold(MarketBook.Order order) {
        long net = order.proceedsMinor - order.feeMinor;
        tell(
                order.player,
                MarketTexts.sold(
                        name(order.instrument), order.amountMinor, net, order.feeMinor, order.profitMinor));
        tell(order.player, MarketTexts.feeDestination());
        markGuideMarketStep(order.player);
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
            BiConsumer<UUID, String> hook = this.noticeListener;
            if (hook != null) {
                try {
                    hook.accept(playerId, message);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void sendBukkit(UUID playerId, String message) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) {
            player.sendMessage(message);
        }
    }

    private static void sendBukkitActionBar(UUID playerId, String message) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) {
            ActionBarOutbox.show("FuguMarket", player, Component.text(message, NamedTextColor.GOLD));
        }
    }

    private static Set<UUID> onlineBukkitPlayerIds() {
        Set<UUID> ids = new LinkedHashSet<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            ids.add(p.getUniqueId());
        }
        return ids;
    }

    private static Set<UUID> knownPlayerUuids(MarketBook book) {
        Set<UUID> ids = new LinkedHashSet<>();
        for (String raw : book.knownPlayerIds()) {
            try {
                ids.add(UUID.fromString(raw));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return ids;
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

    public void addTransitEvent(UUID player) {
        book.rememberPlayer(player);
        book.addTransit(1);
    }

    public void addArcaneEvent(UUID player) {
        book.rememberPlayer(player);
        book.addArcane(1);
    }

    // ======================== Limit / Stop Orders (B-155) ========================

    public void placeLimitOrder(
            Player player, String instrumentId, MarketBook.LimitType type, long coins, long targetIndex) {
        placeLimitOrder(player.getUniqueId(), instrumentId, type, coins, targetIndex, clock.getAsLong());
    }

    void placeLimitOrder(
            UUID playerId,
            String instrumentId,
            MarketBook.LimitType type,
            long coins,
            long targetIndex,
            long now) {
        book.rememberPlayer(playerId);
        MarketRules rules = rules();
        MarketBook.LimitAttempt attempt =
                book.tryAcceptLimitOrder(playerId, instrumentId, type, coins, targetIndex, now, rules);
        if (attempt.refuse() != MarketBook.Refuse.OK) {
            if (attempt.refuse() == MarketBook.Refuse.LIMIT_COUNT_CAP) {
                tell(playerId, MarketTexts.limitCountCap(rules.limitMaxPerPlayer()));
                return;
            }
            MarketBook.Inst inst = book.instrument(instrumentId);
            long until = inst == null ? 0L : inst.bandHaltUntilMs;
            tell(playerId, MarketTexts.explain(attempt.refuse(), until, profitCapMinor(playerId, now)));
            return;
        }
        MarketBook.LimitOrder lo = attempt.order();
        if (!save()) {
            book.rollbackUnsentLimitCreate(lo);
            save();
            tell(playerId, MarketTexts.economy());
            return;
        }
        long targetUnit = MarketMath.unitMinor(rules.baseUnitMinor(), lo.targetIndex);
        if (lo.type == MarketBook.LimitType.LIMIT_SELL) {
            tell(playerId, MarketTexts.limitSellReserved(name(lo.instrument), lo.amountMinor, targetUnit));
            return;
        }
        if (lo.type == MarketBook.LimitType.STOP_SELL) {
            tell(playerId, MarketTexts.stopSellReserved(name(lo.instrument), lo.amountMinor, targetUnit));
            return;
        }
        resumeLimit(lo, false);
    }

    public void cancelLimitOrder(Player player, String token) {
        MarketBook.LimitOrder found = book.findOpenLimitOrder(player.getUniqueId(), token);
        if (found == null) {
            tell(player.getUniqueId(), MarketTexts.noPendingFound());
            return;
        }
        cancelLimitOrder(player.getUniqueId(), found.id);
    }

    public void cancelLimitOrder(UUID playerId, UUID limitId) {
        MarketBook.LimitCancelAttempt attempt = book.beginCancelLimitOrder(playerId, limitId);
        switch (attempt.status()) {
            case NOT_FOUND -> tell(playerId, MarketTexts.noPendingFound());
            case BUSY -> tell(playerId, MarketTexts.refuse(MarketBook.Refuse.BUSY));
            case CUTOFF_PASSED -> tell(playerId, MarketTexts.noPendingFound());
            case CANCELLED_IMMEDIATELY -> {
                if (!save()) {
                    book.rollbackUnsentLimitCancel(attempt);
                    save();
                    tell(playerId, MarketTexts.economy());
                    return;
                }
                tell(playerId, MarketTexts.limitCancelled(name(attempt.order().instrument), attempt.order().amountMinor));
            }
            case RELEASING_HOLD -> {
                if (!save()) {
                    book.rollbackUnsentLimitCancel(attempt);
                    save();
                    tell(playerId, MarketTexts.economy());
                    return;
                }
                resumeLimit(attempt.order(), false);
            }
        }
    }

    /** Expires overdue limit orders and triggers any open limit/stop orders whose condition is met. */
    public int processLimitOrders() {
        long now = clock.getAsLong();
        List<MarketBook.LimitOrder> expired = book.expireLimitOrders(now);
        if (!expired.isEmpty()) {
            if (!save()) {
                warnLog.accept("market limit expiry save failed count=" + expired.size());
            }
            for (MarketBook.LimitOrder lo : expired) {
                if (lo.status == MarketBook.LimitStatus.EXPIRING) {
                    resumeLimit(lo, false);
                } else if (lo.status == MarketBook.LimitStatus.EXPIRED) {
                    tell(lo.player, MarketTexts.limitExpired(name(lo.instrument), lo.amountMinor));
                }
            }
        }
        List<MarketBook.LimitOrder> eligible = book.eligibleLimitOrdersForTrigger(now);
        if (eligible.isEmpty()) {
            return 0;
        }
        String dayKey = MarketDay.dayKey(now);
        MarketRules rules = rules();
        int promoted = 0;
        for (MarketBook.LimitOrder lo : eligible) {
            long cap = profitCapMinor(lo.player, now);
            MarketBook.LimitPromoteResult res =
                    book.promoteLimitOrderToOrder(lo.id, now, dayKey, rules, cap);
            switch (res.kind()) {
                case PROMOTED -> {
                    if (!save()) {
                        book.rollbackUnsentLimitPromotion(res);
                        save();
                        continue;
                    }
                    promoted++;
                    resume(res.order(), false);
                }
                case CANCEL_BUY_HOLD -> {
                    if (!save()) {
                        book.rollbackUnsentLimitPromotion(res);
                        save();
                        continue;
                    }
                    tell(lo.player, MarketTexts.fxSettleBuyCancelled(name(lo.instrument), res.refuse()));
                    resumeLimit(lo, false);
                }
                case REFUNDED_SELL_POSITION -> {
                    if (!save()) {
                        book.rollbackUnsentLimitPromotion(res);
                        save();
                        continue;
                    }
                    tell(lo.player, MarketTexts.fxSettleSellRefunded(name(lo.instrument), res.refuse()));
                }
                case SKIPPED -> {
                }
            }
        }
        return promoted;
    }

    private void resumeLimit(MarketBook.LimitOrder lo, boolean fromRetry) {
        if (lo == null || !enabled.getAsBoolean() || !activeLimits.add(lo.id)) {
            return;
        }
        try {
            if (lo.status == MarketBook.LimitStatus.HOLDING) {
                holdLimitBuy(lo, fromRetry);
            } else if (lo.status == MarketBook.LimitStatus.CANCELLING
                    || lo.status == MarketBook.LimitStatus.EXPIRING) {
                releaseLimitBuy(lo, fromRetry);
            } else {
                stopLimit(lo.id);
            }
        } catch (Throwable ex) {
            errorLog.accept("market limit order dispatch threw id=" + lo.id, ex);
            if (fromRetry) {
                recordLimitRetryFailure(lo);
            }
            stopLimit(lo.id);
        }
    }

    private void holdLimitBuy(MarketBook.LimitOrder lo, boolean fromRetry) {
        long totalMinor;
        try {
            totalMinor = Math.addExact(lo.amountMinor, lo.feeMinor);
        } catch (ArithmeticException ex) {
            book.markLimitFailed(lo.id);
            save();
            tell(lo.player, MarketTexts.economy());
            stopLimit(lo.id);
            return;
        }
        ledger.hold(lo.id, "lim-buy-hold", lo.player, ledger.escrowId(), totalMinor)
                .whenComplete(
                        (pay, err) ->
                                mainLimit(
                                        lo.id,
                                        () -> {
                                            if (err != null || pay == null || !pay.ok() || pay.operationId().isBlank()) {
                                                boolean retryable =
                                                        err != null || pay == null || pay.isRetryableUnknown();
                                                if (retryable) {
                                                    warnLog.accept(
                                                            "market limit buy hold uncertain; keeping HOLDING for retry id="
                                                                    + lo.id
                                                                    + (pay != null ? " code=" + pay.errorCode() : ""));
                                                    if (fromRetry) {
                                                        recordLimitRetryFailure(lo);
                                                    }
                                                    tell(lo.player, MarketTexts.economy());
                                                    stopLimit(lo.id);
                                                    return;
                                                }
                                                book.markLimitFailed(lo.id);
                                                save();
                                                tell(
                                                        lo.player,
                                                        pay != null && pay.nsf()
                                                                ? MarketTexts.notEnoughCoins()
                                                                : MarketTexts.economy());
                                                stopLimit(lo.id);
                                                return;
                                            }
                                            if (!book.markLimitHeld(lo.id, pay.operationId())) {
                                                releaseUnsavedLimitHold(lo, pay.operationId());
                                                return;
                                            }
                                            if (!save()) {
                                                lo.status = MarketBook.LimitStatus.CANCELLING;
                                                releaseUnsavedLimitHold(lo, pay.operationId());
                                                return;
                                            }
                                            long targetUnit = MarketMath.unitMinor(rules().baseUnitMinor(), lo.targetIndex);
                                            tell(
                                                    lo.player,
                                                    MarketTexts.limitBuyReserved(
                                                            name(lo.instrument),
                                                            lo.amountMinor,
                                                            targetUnit,
                                                            lo.feeMinor));
                                            stopLimit(lo.id);
                                        }));
    }

    private void releaseUnsavedLimitHold(MarketBook.LimitOrder lo, String holdOpId) {
        ledger.release(lo.id, "lim-buy-save-rel", holdOpId)
                .whenComplete(
                        (rel, err) ->
                                mainLimit(
                                        lo.id,
                                        () -> {
                                            if (err == null && rel != null && rel.ok()) {
                                                book.markLimitFailed(lo.id);
                                                save();
                                            } else {
                                                warnLog.accept("market limit save-rollback release still open " + lo.id);
                                            }
                                            tell(lo.player, MarketTexts.economy());
                                            stopLimit(lo.id);
                                        }));
    }

    private void releaseLimitBuy(MarketBook.LimitOrder lo, boolean fromRetry) {
        boolean expiring = lo.status == MarketBook.LimitStatus.EXPIRING;
        if (lo.holdOperationId == null || lo.holdOperationId.isBlank()) {
            finishLimitRelease(lo, expiring);
            return;
        }
        String step = expiring ? "lim-buy-expire" : "lim-buy-cancel";
        ledger.release(lo.id, step, lo.holdOperationId)
                .whenComplete(
                        (pay, err) -> {
                            if (err == null && pay != null && pay.ok()) {
                                mainLimit(lo.id, () -> finishLimitRelease(lo, expiring));
                                return;
                            }
                            ledger.holdStatus(lo.holdOperationId)
                                    .whenComplete(
                                            (lookup, lookupErr) ->
                                                    mainLimit(
                                                            lo.id,
                                                            () -> {
                                                                MarketEconomy.HoldLookup status =
                                                                        lookupErr != null || lookup == null
                                                                                ? MarketEconomy.HoldLookup.UNKNOWN
                                                                                : lookup;
                                                                if (status == MarketEconomy.HoldLookup.RELEASED
                                                                        || status == MarketEconomy.HoldLookup.NOT_FOUND) {
                                                                    finishLimitRelease(lo, expiring);
                                                                    return;
                                                                }
                                                                warnLog.accept(
                                                                        "market limit release still open "
                                                                                + lo.id
                                                                                + " status="
                                                                                + status);
                                                                if (fromRetry) {
                                                                    recordLimitRetryFailure(lo);
                                                                }
                                                                if (!expiring) {
                                                                    tell(lo.player, MarketTexts.economy());
                                                                }
                                                                stopLimit(lo.id);
                                                            }));
                        });
    }

    private void finishLimitRelease(MarketBook.LimitOrder lo, boolean expiring) {
        if (expiring) {
            book.markLimitExpired(lo.id);
        } else {
            book.markLimitCancelled(lo.id);
        }
        save();
        tell(
                lo.player,
                expiring
                        ? MarketTexts.limitExpired(name(lo.instrument), lo.amountMinor)
                        : MarketTexts.limitCancelled(name(lo.instrument), lo.amountMinor));
        stopLimit(lo.id);
    }

    private void stopLimit(UUID limitId) {
        activeLimits.remove(limitId);
    }

    private void recordLimitRetryFailure(MarketBook.LimitOrder lo) {
        lo.attempts++;
        lo.nextRetryAtMs = clock.getAsLong() + backoffMs(lo.attempts);
        save();
        if (lo.attempts == MAX_RETRY_ATTEMPTS) {
            errorLog.accept(
                    "market limit order reached max retries (" + MAX_RETRY_ATTEMPTS + ") id=" + lo.id
                            + " status=" + lo.status + " player=" + lo.player,
                    null);
        }
    }

    private void mainLimit(UUID limitId, Runnable task) {
        if (!enabled.getAsBoolean()) {
            stopLimit(limitId);
            return;
        }
        try {
            mainThread.execute(
                    () -> {
                        try {
                            task.run();
                        } catch (Throwable ex) {
                            errorLog.accept("market limit callback threw id=" + limitId, ex);
                            stopLimit(limitId);
                        }
                    });
        } catch (Throwable ex) {
            errorLog.accept("market limit schedule failed id=" + limitId, ex);
            stopLimit(limitId);
        }
    }

    // ======================== Daily Dividends (B-155) ========================

    public record DividendBatchResult(int players, long totalMinor) {}

    public DividendBatchResult distributeDailyDividends(String dayKey) {
        long now = clock.getAsLong();
        String previousDay = book.lastDividendDay();
        List<MarketBook.DividendPayout> created = book.planDailyDividends(dayKey, now, rules());
        if (created.isEmpty()) {
            if (!save()) {
                warnLog.accept("market dividend day-mark save failed day=" + dayKey);
            }
            return new DividendBatchResult(0, 0L);
        }
        if (!save()) {
            book.rollbackUnsentDividends(previousDay, created);
            save();
            return new DividendBatchResult(0, 0L);
        }
        long totalMinor = 0L;
        for (MarketBook.DividendPayout dp : created) {
            totalMinor += dp.amountMinor;
            resumeDividend(dp, false);
        }
        publishNews(
                MarketNews.Category.DIVIDEND,
                "",
                MarketNews.Severity.INFO,
                "日次配当を実施（" + created.size() + "名・計 " + MarketMath.formatMinor(totalMinor) + "）",
                "対象日 " + dayKey + " / 相場: " + book.regime().label(),
                0);
        return new DividendBatchResult(created.size(), totalMinor);
    }

    private void resumeDividend(MarketBook.DividendPayout dp, boolean fromRetry) {
        if (dp == null || !enabled.getAsBoolean() || !activeDividends.add(dp.key())) {
            return;
        }
        try {
            if (dp.status == MarketBook.DividendStatus.PENDING_ESCROW) {
                payDividendEscrow(dp, fromRetry);
            } else if (dp.status == MarketBook.DividendStatus.PENDING_ISSUE) {
                payDividendIssue(dp, fromRetry);
            } else {
                stopDividend(dp.key());
            }
        } catch (Throwable ex) {
            errorLog.accept("market dividend dispatch threw key=" + dp.key(), ex);
            if (fromRetry) {
                recordDividendRetryFailure(dp);
            }
            stopDividend(dp.key());
        }
    }

    private void payDividendEscrow(MarketBook.DividendPayout dp, boolean fromRetry) {
        if (dp.fromEscrowMinor <= 0) {
            if (book.markDividendEscrowPaid(dp.key())) {
                save();
            }
            if (dp.status == MarketBook.DividendStatus.PENDING_ISSUE) {
                payDividendIssue(dp, fromRetry);
            } else {
                tell(dp.player, dividendNotification(dp));
                stopDividend(dp.key());
            }
            return;
        }
        ledger.transfer(dividendOpId(dp), "div-escrow", ledger.escrowId(), dp.player, dp.fromEscrowMinor)
                .whenComplete(
                        (pay, err) ->
                                mainDividend(
                                        dp.key(),
                                        () -> {
                                            if (err != null || pay == null || !pay.ok()) {
                                                boolean retryable = err != null || pay == null || pay.isRetryableUnknown();
                                                if (retryable) {
                                                    warnLog.accept(
                                                            "market dividend escrow uncertain; keeping PENDING_ESCROW key="
                                                                    + dp.key()
                                                                    + (pay != null ? " code=" + pay.errorCode() : ""));
                                                    if (fromRetry) {
                                                        recordDividendRetryFailure(dp);
                                                    }
                                                    stopDividend(dp.key());
                                                    return;
                                                }
                                                book.failDividendEscrow(dp.key());
                                                save();
                                                stopDividend(dp.key());
                                                return;
                                            }
                                            book.markDividendEscrowPaid(dp.key());
                                            save();
                                            if (dp.status == MarketBook.DividendStatus.PENDING_ISSUE) {
                                                payDividendIssue(dp, fromRetry);
                                            } else {
                                                tell(dp.player, dividendNotification(dp));
                                                stopDividend(dp.key());
                                            }
                                        }));
    }

    private void payDividendIssue(MarketBook.DividendPayout dp, boolean fromRetry) {
        if (dp.issueMinor <= 0) {
            book.markDividendIssuePaid(dp.key());
            save();
            tell(dp.player, dividendNotification(dp));
            stopDividend(dp.key());
            return;
        }
        ledger.source(dividendOpId(dp), "div-issue", dp.player, dp.issueMinor)
                .whenComplete(
                        (pay, err) ->
                                mainDividend(
                                        dp.key(),
                                        () -> {
                                            if (err != null || pay == null || !pay.ok()) {
                                                boolean retryable = err != null || pay == null || pay.isRetryableUnknown();
                                                if (retryable) {
                                                    warnLog.accept(
                                                            "market dividend issue uncertain; keeping PENDING_ISSUE key="
                                                                    + dp.key()
                                                                    + (pay != null ? " code=" + pay.errorCode() : ""));
                                                    if (fromRetry) {
                                                        recordDividendRetryFailure(dp);
                                                    }
                                                    stopDividend(dp.key());
                                                    return;
                                                }
                                                book.failDividendIssue(dp.key());
                                                save();
                                                stopDividend(dp.key());
                                                return;
                                            }
                                            book.markDividendIssuePaid(dp.key());
                                            save();
                                            tell(dp.player, dividendNotification(dp));
                                            stopDividend(dp.key());
                                        }));
    }

    private static UUID dividendOpId(MarketBook.DividendPayout dp) {
        return UUID.nameUUIDFromBytes(("mkt-div:" + dp.dayKey + ":" + dp.player).getBytes(StandardCharsets.UTF_8));
    }

    private void stopDividend(String key) {
        activeDividends.remove(key);
    }

    private void recordDividendRetryFailure(MarketBook.DividendPayout dp) {
        dp.attempts++;
        dp.nextRetryAtMs = clock.getAsLong() + backoffMs(dp.attempts);
        save();
        if (dp.attempts == MAX_RETRY_ATTEMPTS) {
            errorLog.accept(
                    "market dividend reached max retries (" + MAX_RETRY_ATTEMPTS + ") key=" + dp.key()
                            + " status=" + dp.status,
                    null);
        }
    }

    private void mainDividend(String key, Runnable task) {
        if (!enabled.getAsBoolean()) {
            stopDividend(key);
            return;
        }
        try {
            mainThread.execute(
                    () -> {
                        try {
                            task.run();
                        } catch (Throwable ex) {
                            errorLog.accept("market dividend callback threw key=" + key, ex);
                            stopDividend(key);
                        }
                    });
        } catch (Throwable ex) {
            errorLog.accept("market dividend schedule failed key=" + key, ex);
            stopDividend(key);
        }
    }

    // ======================== Market News & Notifications (B-155) ========================

    public void addNewsListener(MarketNews.Listener listener) {
        if (listener != null) {
            newsListeners.add(listener);
        }
    }

    public void removeNewsListener(MarketNews.Listener listener) {
        newsListeners.remove(listener);
    }

    public void addChangeListener(Runnable listener) {
        if (listener != null) {
            changeListeners.add(listener);
        }
    }

    public void removeChangeListener(Runnable listener) {
        changeListeners.remove(listener);
    }

    public void notifyChanged() {
        cachedRanking = null;
        for (Runnable listener : changeListeners) {
            try {
                listener.run();
            } catch (Throwable ex) {
                warnLog.accept("market change listener failed");
            }
        }
    }

    public void setNewsToastDeliverer(BiPredicate<UUID, MarketNews.Entry> deliverer) {
        this.newsToastDeliverer = deliverer;
    }

    public void setNoticeListener(BiConsumer<UUID, String> listener) {
        this.noticeListener = listener;
    }

    public boolean isNewsNotifyEnabled(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        try {
            return store.isNewsNotifyEnabled(playerId);
        } catch (IOException ex) {
            warnLog.accept("market news pref read failed");
            return false;
        }
    }

    public boolean setNewsNotifyEnabled(UUID playerId, boolean enabledFlag) {
        if (playerId == null) {
            return false;
        }
        try {
            store.setNewsNotifyEnabled(playerId, enabledFlag, clock.getAsLong());
            return true;
        } catch (IOException ex) {
            warnLog.accept("market news pref write failed");
            return false;
        }
    }

    public boolean toggleNewsNotify(UUID playerId) {
        boolean current = isNewsNotifyEnabled(playerId);
        boolean next = !current;
        return setNewsNotifyEnabled(playerId, next) ? next : current;
    }

    /** Toggles notification and returns the new state, or {@code null} if persisting failed. */
    public Boolean tryToggleNewsNotify(UUID playerId) {
        boolean next = !isNewsNotifyEnabled(playerId);
        return setNewsNotifyEnabled(playerId, next) ? next : null;
    }

    public MarketNews.Entry publishNews(
            MarketNews.Category category,
            String instrument,
            MarketNews.Severity severity,
            String headline,
            String detail,
            int deltaBps) {
        long now = clock.getAsLong();
        MarketNews.Entry entry;
        try {
            entry = store.insertNews(category, instrument, severity, headline, detail, deltaBps, now);
        } catch (IOException ex) {
            warnLog.accept("market news insert failed");
            return null;
        }
        for (MarketNews.Listener listener : newsListeners) {
            try {
                listener.onNewsPublished(entry);
            } catch (Throwable ex) {
                warnLog.accept("market news listener failed");
            }
        }
        Set<UUID> subscribers;
        try {
            subscribers = store.listNewsNotifySubscribers();
        } catch (IOException ex) {
            warnLog.accept("market news subscriber query failed");
            return entry;
        }
        if (subscribers.isEmpty()) {
            return entry;
        }
        Set<UUID> online = onlinePlayersSupplier.get();
        if (online == null || online.isEmpty()) {
            return entry;
        }
        String chat = MarketTexts.newsChatLine(entry.headline());
        String bar = MarketTexts.newsActionBar(entry.headline());
        for (UUID playerId : online) {
            if (subscribers.contains(playerId)) {
                BiPredicate<UUID, MarketNews.Entry> toastHook = this.newsToastDeliverer;
                if (toastHook != null && toastHook.test(playerId, entry)) {
                    continue;
                }
                actionBarMessenger.accept(playerId, bar);
                tell(playerId, chat);
            }
        }
        return entry;
    }

    public void handleTickSummary(MarketBook.TickSummary summary) {
        if (summary == null) {
            return;
        }
        if (summary.regimeChanged() && summary.newRegime() != null) {
            String headline = "市場相場が「" + summary.newRegime().label() + "」局面へ移行";
            String detail = summary.previousRegime().label() + " → " + summary.newRegime().label();
            publishNews(MarketNews.Category.REGIME, "", MarketNews.Severity.INFO, headline, detail, 0);
        }
        for (MarketBook.MoveAlert alert : summary.alerts()) {
            publishMoveAlert(alert);
        }
        if (summary.earningsOutcome() != null
                && summary.earningsOutcome().kind() != MarketEarnings.OutcomeKind.NONE) {
            handleEarningsOutcome(summary.earningsOutcome(), MarketDay.dayKey(clock.getAsLong()));
        }
    }

    // ======================== Shareholder Perks, Ranking & Earnings (B-179) ========================

    public MarketRanking.Snapshot rankingSnapshot() {
        long now = clock.getAsLong();
        MarketRanking.Snapshot cached = this.cachedRanking;
        if (cached != null && Math.abs(now - cachedRankingAtMs) < 2_000L) {
            return cached;
        }
        MarketRanking.Snapshot fresh = MarketRanking.compute(book, rules());
        this.cachedRanking = fresh;
        this.cachedRankingAtMs = now;
        return fresh;
    }

    /** Resolves a player's display name safely on the main thread (falls back to short UUID). */
    public String playerDisplayName(UUID playerId) {
        if (playerId == null) {
            return "-";
        }
        try {
            Player online = Bukkit.getPlayer(playerId);
            if (online != null && online.getName() != null && !online.getName().isBlank()) {
                return online.getName();
            }
            OfflinePlayer offline = Bukkit.getOfflinePlayer(playerId);
            if (offline.getName() != null && !offline.getName().isBlank()) {
                return offline.getName();
            }
        } catch (Throwable ignored) {
            // Unit test environment without Bukkit server
        }
        return playerId.toString().substring(0, 8);
    }

    /**
     * Evaluates and claims a daily shareholder perk for {@code player} on {@code instrumentId}.
     * Records claim atomically in SQLite BEFORE applying effects to prevent double-claiming.
     */
    public boolean claimShareholderPerk(Player player, String instrumentId) {
        if (player == null) {
            return false;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return false;
        }
        if (MarketPerkService.isDisallowedWorld(player)) {
            player.sendMessage(
                    MarketTexts.perkRefuse(
                            new MarketPerks.Eligibility(
                                    false,
                                    MarketPerks.Tier.NONE,
                                    MarketPerks.RefuseReason.DISALLOWED_WORLD,
                                    0L,
                                    0L,
                                    0L,
                                    false,
                                    false),
                            rules()));
            return false;
        }
        long now = clock.getAsLong();
        String dayKey = MarketDay.dayKey(now);
        UUID playerId = player.getUniqueId();
        MarketRules rules = rules();
        MarketPerks.PerkDef def = MarketPerks.find(instrumentId);
        Set<String> claimedToday;
        try {
            claimedToday = store.listPerkClaimsForPlayerOnDay(playerId, dayKey);
        } catch (IOException ex) {
            warnLog.accept("market perk claim lookup failed player=" + playerId);
            player.sendMessage(MarketTexts.economy());
            return false;
        }
        boolean already = def != null && claimedToday.contains(def.instrumentId());
        MarketRanking.Snapshot ranking = rankingSnapshot();
        MarketPerks.Eligibility eval =
                MarketPerks.evaluate(playerId, instrumentId, book, rules, ranking, already, now);
        if (!eval.eligible() || def == null) {
            player.sendMessage(MarketTexts.perkRefuse(eval, rules));
            return false;
        }
        boolean inserted;
        try {
            inserted =
                    store.tryInsertPerkClaim(
                            new MarketPerks.ClaimRecord(dayKey, playerId, def.instrumentId(), eval.tier().level(), now));
        } catch (IOException ex) {
            warnLog.accept("market perk claim insert failed player=" + playerId);
            player.sendMessage(MarketTexts.economy());
            return false;
        }
        if (!inserted) {
            player.sendMessage(
                    MarketTexts.perkRefuse(
                            new MarketPerks.Eligibility(
                                    false,
                                    eval.tier(),
                                    MarketPerks.RefuseReason.ALREADY_CLAIMED,
                                    eval.basisMinor(),
                                    eval.requiredMinor(),
                                    0L,
                                    eval.topHolder(),
                                    true),
                            rules));
            return false;
        }
        MarketPerkService.applyPerk(player, def, eval.tier());
        player.sendMessage(MarketTexts.perkClaimed(def, eval.tier()));
        return true;
    }

    public DividendBatchResult handleEarningsOutcome(MarketEarnings.StepOutcome outcome, String dayKey) {
        if (outcome == null || outcome.kind() == MarketEarnings.OutcomeKind.NONE) {
            return new DividendBatchResult(0, 0L);
        }
        long now = clock.getAsLong();
        if (outcome.kind() == MarketEarnings.OutcomeKind.PREVIEW_STARTED) {
            publishNews(
                    MarketNews.Category.EARNINGS,
                    outcome.instrument(),
                    MarketNews.Severity.INFO,
                    outcome.headline(),
                    outcome.detail(),
                    0);
            notifyChanged();
            return new DividendBatchResult(0, 0L);
        }
        int divPlayers = 0;
        long divTotalMinor = 0L;
        if (outcome.specialDividendBps() > 0 && rules().dividendEnabled()) {
            String divKey = MarketEarnings.specialDividendDayKey(dayKey, outcome.cycleId(), outcome.instrument());
            List<MarketBook.DividendPayout> created =
                    book.planSpecialDividend(
                            divKey,
                            outcome.instrument(),
                            outcome.specialDividendBps(),
                            outcome.specialDividendCapMinor(),
                            now,
                            dayKey,
                            rules());
            if (!created.isEmpty()) {
                if (!save()) {
                    warnLog.accept("market special dividend save failed; rolled back key=" + divKey + " count=" + created.size());
                    book.rollbackUnsentSpecialDividends(created);
                    save();
                } else {
                    divPlayers = created.size();
                    for (MarketBook.DividendPayout dp : created) {
                        divTotalMinor += dp.amountMinor;
                        resumeDividend(dp, false);
                    }
                }
            }
        }
        try {
            store.insertEarningsHistory(
                    new MarketEarnings.HistoryRecord(
                            0L,
                            outcome.cycleId(),
                            outcome.instrument(),
                            outcome.outlook(),
                            outcome.grade(),
                            outcome.actualDeltaBps(),
                            outcome.specialDividendBps(),
                            divPlayers,
                            divTotalMinor,
                            outcome.headline(),
                            outcome.detail(),
                            now));
            store.pruneOldEarnings();
        } catch (IOException ex) {
            warnLog.accept("market earnings history write failed cycle=" + outcome.cycleId());
        }
        String detail = outcome.detail();
        if (divPlayers > 0 && divTotalMinor > 0L) {
            detail = detail + "（" + divPlayers + "名・計 " + MarketMath.formatMinor(divTotalMinor) + "）";
        }
        publishNews(
                MarketNews.Category.EARNINGS,
                outcome.instrument(),
                outcome.grade() != null && outcome.grade().highSeverity()
                        ? MarketNews.Severity.HIGH
                        : MarketNews.Severity.INFO,
                outcome.headline(),
                detail,
                outcome.actualDeltaBps());
        if (outcome.bandHalted()) {
            MarketBook.Inst haltedInst = book.instrument(outcome.instrument());
            long refIndex = haltedInst != null && haltedInst.dayOpen > 0L ? haltedInst.dayOpen : outcome.prevIndex();
            int dayDeltaBps = refIndex > 0L
                    ? (int) Math.round((outcome.newIndex() - refIndex) * 10_000.0 / refIndex)
                    : outcome.actualDeltaBps();
            publishMoveAlert(
                    new MarketBook.MoveAlert(
                            outcome.instrument(),
                            refIndex,
                            outcome.newIndex(),
                            dayDeltaBps,
                            true));
        }
        notifyChanged();
        return new DividendBatchResult(divPlayers, divTotalMinor);
    }

    private String dividendNotification(MarketBook.DividendPayout dp) {
        if (dp != null && MarketEarnings.isEarningsDividendKey(dp.dayKey)) {
            int lastDash = dp.dayKey.lastIndexOf('-');
            String instId = lastDash >= 0 && lastDash < dp.dayKey.length() - 1 ? dp.dayKey.substring(lastDash + 1) : "";
            return MarketTexts.specialDividendReceived(name(instId), dp.amountMinor);
        }
        return MarketTexts.dividendReceived(dp == null ? 0L : dp.amountMinor, dp == null ? 0 : dp.instrumentCount);
    }

    public void publishMoveAlert(MarketBook.MoveAlert alert) {
        if (alert == null) {
            return;
        }
        String stockName = name(alert.instrumentId());
        String pct = MarketMath.formatChange(alert.prevIndex(), alert.newIndex());
        long newUnit = MarketMath.unitMinor(rules().baseUnitMinor(), alert.newIndex());
        if (alert.bandHalted()) {
            String dir = alert.deltaBps() >= 0 ? "ストップ高" : "ストップ安";
            publishNews(
                    MarketNews.Category.BAND_HALT,
                    alert.instrumentId(),
                    MarketNews.Severity.HIGH,
                    stockName + "が値幅制限（" + dir + "・" + pct + "）",
                    "現在値 " + MarketMath.formatMinor(newUnit) + " / 翌 02:00 JST まで取引停止",
                    alert.deltaBps());
        } else {
            String verb = alert.deltaBps() >= 0 ? "急騰" : "急落";
            publishNews(
                    MarketNews.Category.MOVE,
                    alert.instrumentId(),
                    Math.abs(alert.deltaBps()) >= 500 ? MarketNews.Severity.HIGH : MarketNews.Severity.INFO,
                    stockName + "が" + verb + "（" + pct + "）",
                    "現在値 " + MarketMath.formatMinor(newUnit),
                    alert.deltaBps());
        }
    }
}
