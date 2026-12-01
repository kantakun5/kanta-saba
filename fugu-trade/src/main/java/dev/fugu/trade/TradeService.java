package dev.fugu.trade;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.money.MoneyParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

final class TradeService {
    private final JavaPlugin plugin;
    private final TradeEconomy economy;
    private final TradePersistence persistence;
    private final TradePendingStore pending;
    private final int taxPercent;
    private final long finalWindowMs;
    private final long maxOfferMinor;
    private final long debounceMs;
    private final long chatTimeoutMs;
    private final Map<UUID, TradeSession> byPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, TradeSession> byId = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastClickMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> waitingChatUntil = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> activeSettling = ConcurrentHashMap.newKeySet();
    private TradeGui gui;

    TradeService(JavaPlugin plugin, TradeEconomy economy, TradePersistence persistence, TradePendingStore pending) {
        this.plugin = plugin;
        this.economy = economy;
        this.persistence = persistence;
        this.pending = pending;
        this.taxPercent = Math.max(0, plugin.getConfig().getInt("tax-percent", TradeLogic.DEFAULT_TAX_PERCENT));
        this.finalWindowMs =
                Math.max(0L, plugin.getConfig().getLong("final-window-ms", TradeLogic.DEFAULT_FINAL_WINDOW_MS));
        this.maxOfferMinor = Math.max(1L, plugin.getConfig().getLong("max-offer-minor", 1_000_000_000L));
        this.debounceMs = Math.max(50L, plugin.getConfig().getLong("debounce-ms", 250L));
        this.chatTimeoutMs = Math.max(5_000L, plugin.getConfig().getLong("amount-chat-timeout-ms", 30_000L));
    }

    void setGui(TradeGui gui) {
        this.gui = gui;
    }

    TradeEconomy economy() {
        return economy;
    }

    int taxPercent() {
        return taxPercent;
    }

    long finalWindowMs() {
        return finalWindowMs;
    }

    boolean waitingForAmount(UUID playerId) {
        Long until = waitingChatUntil.get(playerId);
        return until != null && until >= System.currentTimeMillis();
    }

    TradeSession sessionOf(UUID playerId) {
        return byPlayer.get(playerId);
    }

    TradeSession sessionById(UUID sessionId) {
        return byId.get(sessionId);
    }

    void recoverOnEnable() {
        Optional<ControlContext> ctx = economy.activeContext();
        for (TradeSession session : persistence.loadAll()) {
            TradeLogic.RestartAction action =
                    TradeLogic.decideRestart(session.phase(), session.commitStarted());
            if (action == TradeLogic.RestartAction.DELIVER_CAPTURED) {
                register(session);
                tryGiveCaptured(session);
                continue;
            }
            if (action == TradeLogic.RestartAction.RESUME_SETTLE) {
                plugin.getLogger()
                        .info("Resuming committed trade settlement " + session.id());
                register(session);
                resumeCommittedSettle(session);
                continue;
            }
            plugin.getLogger()
                    .info("Cancelling unsettled trade " + session.id() + " phase=" + session.phase());
            ctx.ifPresent(
                    c -> {
                        economy.releaseQuiet(session.id(), "boot-rel-left", session.leftHoldOp(), c);
                        economy.releaseQuiet(session.id(), "boot-rel-right", session.rightHoldOp(), c);
                        economy.releaseOpenTradeHolds(session.leftId(), session.id(), c);
                        economy.releaseOpenTradeHolds(session.rightId(), session.id(), c);
                    });
            if (returnOffersToOwners(session, "再起動のため取引をキャンセルしました")) {
                persistence.remove(session.id());
            }
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            deliverPending(player);
        }
    }

    void start(Player initiator, Player target) {
        if (initiator.getUniqueId().equals(target.getUniqueId())) {
            initiator.sendMessage("自分自身とは取引できません");
            return;
        }
        if (!target.isOnline()) {
            initiator.sendMessage("相手がオフラインです");
            return;
        }
        TradeSession existing = byPlayer.get(initiator.getUniqueId());
        if (existing != null && existing.isParticipant(target.getUniqueId())) {
            existing.updateNames(initiator.getName(), target.getName());
            openBoth(existing);
            return;
        }
        if (existing != null) {
            initiator.sendMessage("すでに別の取引中です（/trade cancel）");
            return;
        }
        if (byPlayer.containsKey(target.getUniqueId())) {
            initiator.sendMessage("相手は別の取引中です");
            return;
        }
        TradeSession session =
                new TradeSession(
                        UUID.randomUUID(),
                        initiator.getUniqueId(),
                        initiator.getName(),
                        target.getUniqueId(),
                        target.getName());
        register(session);
        persistence.save(session);
        initiator.sendMessage("取引を開始: " + target.getName() + "（距離・戦闘制限なし）");
        target.sendMessage(initiator.getName() + " が取引を開きました。キャンセルは GUI から。");
        openBoth(session);
    }

    void openPickerOrResume(Player player) {
        deliverPending(player);
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session != null) {
            if (gui != null) {
                gui.open(player, session);
            }
            return;
        }
        new TradePickerGui(plugin).open(player);
    }

    void cancelByPlayer(Player player) {
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage("取引中ではありません");
            return;
        }
        if (session.phase() == TradeSession.Phase.SETTLING) {
            player.sendMessage("精算中はキャンセルできません");
            return;
        }
        cancel(session, player.getName() + " がキャンセルしました");
    }

    void cancel(TradeSession session, String reason) {
        if (session.phase() == TradeSession.Phase.DONE) {
            return;
        }
        if (session.phase() == TradeSession.Phase.CAPTURED) {
            tryGiveCaptured(session);
            return;
        }
        if (!TradeLogic.canCancel(session.phase())) {
            // SETTLING: the async hold/tax/capture chain is already running.
            return;
        }
        economy.activeContext()
                .ifPresent(
                        ctx -> {
                            economy.releaseQuiet(session.id(), "cancel-rel-left", session.leftHoldOp(), ctx);
                            economy.releaseQuiet(session.id(), "cancel-rel-right", session.rightHoldOp(), ctx);
                        });
        if (returnOffersToOwners(session, reason)) {
            unregister(session);
            persistence.remove(session.id());
        }
    }

    void onQuit(Player player) {
        waitingChatUntil.remove(player.getUniqueId());
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null || session.phase() == TradeSession.Phase.DONE) {
            return;
        }
        Player partner = Bukkit.getPlayer(session.partnerId(player.getUniqueId()));
        if (partner != null && partner.isOnline()) {
            partner.sendMessage(player.getName() + " が切断しました。取引は残っています。キャンセル可。");
            refresh(session);
        }
    }

    void onJoin(Player player) {
        deliverPending(player);
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        if (session.phase() == TradeSession.Phase.CAPTURED) {
            tryGiveCaptured(session);
            return;
        }
        player.sendMessage("未完了の取引があります。/trade で再開、キャンセルは GUI から。");
        if (gui != null) {
            plugin.getServer().getScheduler().runTask(plugin, () -> gui.open(player, session));
        }
    }

    boolean beginChatAmount(Player player) {
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null || !session.offering()) {
            return false;
        }
        waitingChatUntil.put(player.getUniqueId(), System.currentTimeMillis() + chatTimeoutMs);
        player.closeInventory();
        player.sendMessage("出すコインの金額をチャットに入力（例 12.50）。cancel で戻る。");
        return true;
    }

    boolean handleChat(Player player, String raw) {
        Long until = waitingChatUntil.get(player.getUniqueId());
        if (until == null) {
            return false;
        }
        waitingChatUntil.remove(player.getUniqueId());
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null) {
            return true;
        }
        String text = raw == null ? "" : raw.trim();
        if (text.equalsIgnoreCase("cancel") || text.equalsIgnoreCase("キャンセル")) {
            player.sendMessage("金額入力をキャンセルしました");
            reopenLater(player, session);
            return true;
        }
        try {
            long minor =
                    MoneyParser.parseMajorExact(economy.currencyId(), text, economy.scale()).amountMinor();
            applyCoinAmount(player, session, minor);
        } catch (RuntimeException ex) {
            player.sendMessage("金額が不正です: " + text);
        }
        reopenLater(player, session);
        return true;
    }

    void addCoins(Player player, long deltaMinor) {
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null || !session.offering()) {
            return;
        }
        long next = session.coins(player.getUniqueId()) + deltaMinor;
        applyCoinAmount(player, session, next);
    }

    void clearCoins(Player player) {
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        applyCoinAmount(player, session, 0L);
    }

    private void applyCoinAmount(Player player, TradeSession session, long minor) {
        long clamped = Math.max(0L, minor);
        if (clamped > maxOfferMinor) {
            player.sendMessage("上限超過");
            return;
        }
        if (clamped > 0) {
            Optional<Long> bal = economy.balanceMinor(player.getUniqueId());
            if (bal.isEmpty()) {
                player.sendMessage("残高を確認できません（Core 未ACTIVE）");
                return;
            }
            if (bal.get() < clamped) {
                player.sendMessage("残高不足（残高 " + TradeLogic.formatMinor(bal.get(), economy.scale()) + "）");
                return;
            }
        }
        if (session.setCoins(player.getUniqueId(), clamped)) {
            persistence.save(session);
            refresh(session);
            Player partner = Bukkit.getPlayer(session.partnerId(player.getUniqueId()));
            if (partner != null) {
                partner.sendMessage("内容が変わったので確認を解除しました");
            }
            player.sendMessage("出すコイン: " + TradeLogic.formatMinor(clamped, economy.scale()));
        }
    }

    String tryPlace(Player player, ItemStack incoming) {
        if (TradeSession.isEmpty(incoming)) {
            return null;
        }
        return BagSoftDep.rejectReason(incoming);
    }

    void onOfferMutated(TradeSession session) {
        persistence.save(session);
        refresh(session);
        messageBoth(session, "内容が変わったので確認を解除しました");
    }

    void confirmOrFinal(Player player) {
        if (!debounced(player.getUniqueId())) {
            return;
        }
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        if (session.phase() == TradeSession.Phase.SETTLING) {
            player.sendMessage("精算中です");
            return;
        }
        if (session.phase() == TradeSession.Phase.CAPTURED) {
            tryGiveCaptured(session);
            return;
        }
        if (!session.offering()) {
            return;
        }
        if (session.bothSidesEmpty()) {
            player.sendMessage("何も出していません");
            return;
        }
        long myCoins = session.coins(player.getUniqueId());
        if (myCoins > 0) {
            Optional<Long> bal = economy.balanceMinor(player.getUniqueId());
            if (bal.isEmpty() || bal.get() < myCoins) {
                player.sendMessage("残高不足です");
                return;
            }
        }
        long now = System.currentTimeMillis();
        TradeLogic.ConfirmState st = session.confirm();
        if (!st.bothConfirmed()) {
            session.confirmFrom(player.getUniqueId(), now);
            persistence.save(session);
            refresh(session);
            if (session.confirm().bothConfirmed()) {
                messageBoth(session, "双方確認。3秒後に最終確認できます");
            } else {
                player.sendMessage("確認しました。相手の確認待ち");
            }
            return;
        }
        if (!TradeLogic.finalUnlocked(st.bothConfirmedAtMs(), now, finalWindowMs)) {
            long wait = TradeLogic.remainingWindowMs(st.bothConfirmedAtMs(), now, finalWindowMs);
            player.sendMessage("最終確認まで " + ((wait + 99L) / 100L) / 10.0 + " 秒");
            refresh(session);
            return;
        }
        boolean bothFinal = session.finalFrom(player.getUniqueId(), now, finalWindowMs);
        persistence.save(session);
        refresh(session);
        if (!bothFinal) {
            player.sendMessage("最終確認しました。相手待ち");
            return;
        }
        beginSettle(session);
    }

    void refreshOpenCountdowns() {
        for (TradeSession session : byId.values()) {
            if (session.phase() == TradeSession.Phase.SETTLING
                    && session.commitStarted()
                    && !activeSettling.contains(session.id())) {
                resumeCommittedSettle(session);
                continue;
            }
            if (!session.offering()) {
                continue;
            }
            TradeLogic.ConfirmState st = session.confirm();
            if (st.bothConfirmed() && !st.bothFinal()) {
                refresh(session);
            }
        }
    }

    void saveAll() {
        for (TradeSession session : byId.values()) {
            if (session.phase() != TradeSession.Phase.DONE) {
                persistence.save(session);
            }
        }
    }

    private void beginSettle(TradeSession session) {
        synchronized (session) {
            if (session.phase() != TradeSession.Phase.OFFERING) {
                return;
            }
            session.setPhase(TradeSession.Phase.SETTLING);
        }
        persistence.save(session);
        messageBoth(session, "精算を開始します…");
        String leftFp = session.fingerprint(session.leftId());
        String rightFp = session.fingerprint(session.rightId());
        Optional<ControlContext> ctxOpt = economy.activeContext();
        if (ctxOpt.isEmpty() || economy.currency().isEmpty()) {
            abortSettle(session, "FuguCore が利用できません");
            return;
        }
        if (!leftFp.equals(session.fingerprint(session.leftId()))
                || !rightFp.equals(session.fingerprint(session.rightId()))) {
            abortSettle(session, "内容が変わりました");
            return;
        }
        ControlContext ctx = ctxOpt.get();
        TradeLogic.SettlePlan plan =
                TradeLogic.SettlePlan.of(session.leftCoinsMinor(), session.rightCoinsMinor(), taxPercent);
        if (plan.leftOffered() > 0) {
            Optional<Long> bal = economy.balanceMinor(session.leftId());
            if (bal.isEmpty() || bal.get() < plan.leftOffered()) {
                abortSettle(session, session.leftName() + " の残高不足");
                return;
            }
        }
        if (plan.rightOffered() > 0) {
            Optional<Long> bal = economy.balanceMinor(session.rightId());
            if (bal.isEmpty() || bal.get() < plan.rightOffered()) {
                abortSettle(session, session.rightName() + " の残高不足");
                return;
            }
        }
        UUID sid = session.id();
        CompletableFuture<Chain> holdFut = CompletableFuture.completedFuture(Chain.ok());
        if (plan.leftNet() > 0) {
            holdFut =
                    holdFut.thenCompose(
                            chain ->
                                    failFast(
                                            chain,
                                            economy.hold(
                                                    sid,
                                                    "hold-left",
                                                    session.leftId(),
                                                    session.rightId(),
                                                    plan.leftNet(),
                                                    ctx),
                                            "hold-left",
                                            (c, res) -> {
                                                c.leftHold = res.operationId().orElse(null);
                                                session.setLeftHoldOp(
                                                        c.leftHold == null ? null : c.leftHold.value());
                                                persistence.save(session);
                                            }));
        }
        if (plan.rightNet() > 0) {
            holdFut =
                    holdFut.thenCompose(
                            chain ->
                                    failFast(
                                            chain,
                                            economy.hold(
                                                    sid,
                                                    "hold-right",
                                                    session.rightId(),
                                                    session.leftId(),
                                                    plan.rightNet(),
                                                    ctx),
                                            "hold-right",
                                            (c, res) -> {
                                                c.rightHold = res.operationId().orElse(null);
                                                session.setRightHoldOp(
                                                        c.rightHold == null ? null : c.rightHold.value());
                                                persistence.save(session);
                                            }));
        }
        holdFut.whenComplete(
                (chain, err) ->
                        plugin.getServer()
                                .getScheduler()
                                .runTask(
                                        plugin,
                                        () -> {
                                            if (err != null || chain == null || !chain.ok) {
                                                String msg =
                                                        err != null
                                                                ? String.valueOf(err.getMessage())
                                                                : chain == null ? "精算失敗" : chain.message;
                                                abortSettle(session, msg);
                                                return;
                                            }
                                            // Persist commit boundary BEFORE any irreversible tax/capture step (BUG-006).
                                            session.markCommitStarted();
                                            if (!persistence.save(session)) {
                                                abortSettle(session, "セッション保存に失敗しました");
                                                return;
                                            }
                                            resumeCommittedSettle(session);
                                        }));
    }

    private void resumeCommittedSettle(TradeSession session) {
        if (session.phase() != TradeSession.Phase.SETTLING || !session.commitStarted()) {
            return;
        }
        if (!activeSettling.add(session.id())) {
            return;
        }
        Optional<ControlContext> ctxOpt = economy.activeContext();
        if (ctxOpt.isEmpty() || economy.currency().isEmpty()) {
            activeSettling.remove(session.id());
            return;
        }
        ControlContext ctx = ctxOpt.get();
        TradeLogic.SettlePlan plan =
                TradeLogic.SettlePlan.of(session.leftCoinsMinor(), session.rightCoinsMinor(), taxPercent);
        UUID sid = session.id();
        Chain start = Chain.ok();
        if (session.leftHoldOp() != null && !session.leftHoldOp().isBlank()) {
            start.leftHold = new OperationId(session.leftHoldOp());
        }
        if (session.rightHoldOp() != null && !session.rightHoldOp().isBlank()) {
            start.rightHold = new OperationId(session.rightHoldOp());
        }
        CompletableFuture<Chain> fut = CompletableFuture.completedFuture(start);
        if (plan.leftTax() > 0 && !session.leftTaxDone()) {
            fut =
                    fut.thenCompose(
                            chain ->
                                    routeTax(
                                            chain, session, "left", session.leftId(), plan.leftTax(), ctx)
                                            .thenApply(
                                                    next -> {
                                                        if (next.ok) {
                                                            session.setLeftTaxDone(true);
                                                            persistence.save(session);
                                                        }
                                                        return next;
                                                    }));
        }
        if (plan.rightTax() > 0 && !session.rightTaxDone()) {
            fut =
                    fut.thenCompose(
                            chain ->
                                    routeTax(
                                            chain, session, "right", session.rightId(), plan.rightTax(), ctx)
                                            .thenApply(
                                                    next -> {
                                                        if (next.ok) {
                                                            session.setRightTaxDone(true);
                                                            persistence.save(session);
                                                        }
                                                        return next;
                                                    }));
        }
        if (plan.leftNet() > 0 && !session.leftCaptured()) {
            fut =
                    fut.thenCompose(
                            chain -> {
                                if (!chain.ok) {
                                    return CompletableFuture.completedFuture(chain);
                                }
                                CompletableFuture<Chain> ensured =
                                        chain.leftHold != null
                                                ? CompletableFuture.completedFuture(chain)
                                                : failFast(
                                                        chain,
                                                        economy.hold(
                                                                sid,
                                                                "hold-left",
                                                                session.leftId(),
                                                                session.rightId(),
                                                                plan.leftNet(),
                                                                ctx),
                                                        "hold-left",
                                                        (c, res) -> {
                                                            c.leftHold = res.operationId().orElse(null);
                                                            session.setLeftHoldOp(
                                                                    c.leftHold == null
                                                                            ? null
                                                                            : c.leftHold.value());
                                                            persistence.save(session);
                                                        });
                                return ensured.thenCompose(
                                        c2 -> {
                                            if (!c2.ok || c2.leftHold == null) {
                                                return CompletableFuture.completedFuture(
                                                        c2.ok ? Chain.fail("仮押さえIDがありません") : c2);
                                            }
                                            return failFast(
                                                    c2,
                                                    economy.capture(sid, "cap-left", c2.leftHold, ctx),
                                                    "cap-left",
                                                    (c3, res) -> {
                                                        session.setLeftCaptured(true);
                                                        persistence.save(session);
                                                    });
                                        });
                            });
        }
        if (plan.rightNet() > 0 && !session.rightCaptured()) {
            fut =
                    fut.thenCompose(
                            chain -> {
                                if (!chain.ok) {
                                    return CompletableFuture.completedFuture(chain);
                                }
                                CompletableFuture<Chain> ensured =
                                        chain.rightHold != null
                                                ? CompletableFuture.completedFuture(chain)
                                                : failFast(
                                                        chain,
                                                        economy.hold(
                                                                sid,
                                                                "hold-right",
                                                                session.rightId(),
                                                                session.leftId(),
                                                                plan.rightNet(),
                                                                ctx),
                                                        "hold-right",
                                                        (c, res) -> {
                                                            c.rightHold = res.operationId().orElse(null);
                                                            session.setRightHoldOp(
                                                                    c.rightHold == null
                                                                            ? null
                                                                            : c.rightHold.value());
                                                            persistence.save(session);
                                                        });
                                return ensured.thenCompose(
                                        c2 -> {
                                            if (!c2.ok || c2.rightHold == null) {
                                                return CompletableFuture.completedFuture(
                                                        c2.ok ? Chain.fail("仮押さえIDがありません") : c2);
                                            }
                                            return failFast(
                                                    c2,
                                                    economy.capture(sid, "cap-right", c2.rightHold, ctx),
                                                    "cap-right",
                                                    (c3, res) -> {
                                                        session.setRightCaptured(true);
                                                        persistence.save(session);
                                                    });
                                        });
                            });
        }
        fut.whenComplete(
                (chain, err) ->
                        plugin.getServer()
                                .getScheduler()
                                .runTask(
                                        plugin,
                                        () -> {
                                            activeSettling.remove(session.id());
                                            if (err != null || chain == null || !chain.ok) {
                                                String msg =
                                                        err != null
                                                                ? String.valueOf(err.getMessage())
                                                                : chain == null ? "精算再試行待ち" : chain.message;
                                                plugin.getLogger()
                                                        .warning(
                                                                "trade committed settle retry scheduled session="
                                                                        + session.id()
                                                                        + " reason="
                                                                        + msg);
                                                return;
                                            }
                                            finishCaptured(session, plan);
                                        }));
    }

    private CompletableFuture<Chain> routeTax(
            Chain chain, TradeSession session, String side, UUID payer, long tax, ControlContext ctx) {
        if (!chain.ok) {
            return CompletableFuture.completedFuture(chain);
        }
        TaxSplit.FallbackMark mark =
                new TaxSplit.FallbackMark() {
                    @Override
                    public boolean pending() {
                        return session.taxFallback(side);
                    }

                    @Override
                    public void markPending() {
                        session.setTaxFallback(side, true);
                        persistence.save(session);
                    }
                };
        return economy
                .collectTax(session.id(), side, payer, tax, ctx, mark)
                .thenApply(
                        result -> {
                            if (result == null || !result.ok()) {
                                return Chain.fail("税の処理に失敗しました");
                            }
                            return chain;
                        });
    }

    private CompletableFuture<Chain> failFast(
            Chain chain,
            CompletableFuture<CurrencyService.PostingResult> next,
            String step,
            java.util.function.BiConsumer<Chain, CurrencyService.PostingResult> onOk) {
        if (!chain.ok) {
            return CompletableFuture.completedFuture(chain);
        }
        return next.thenApply(
                res -> {
                    if (res == null || res.errorCode() != FuguErrorCode.OK) {
                        return Chain.fail(step + " 失敗 " + (res == null ? "?" : res.errorCode()));
                    }
                    onOk.accept(chain, res);
                    return chain;
                });
    }

    private void finishCaptured(TradeSession session, TradeLogic.SettlePlan plan) {
        session.markCapturedMoveOffers();
        persistence.save(session);
        tryGiveCaptured(session);
        String taxLine =
                TradeLogic.settlementTaxLine(plan.leftTax(), plan.rightTax(), economy.scale());
        messageBoth(session, "取引成立。 " + taxLine);
        closeGuis(session);
        if (session.deliverEmpty()) {
            unregister(session);
            persistence.remove(session.id());
        }
    }

    private void tryGiveCaptured(TradeSession session) {
        giveDeliverSide(session, session.leftId());
        giveDeliverSide(session, session.rightId());
        if (session.deliverEmpty()) {
            unregister(session);
            persistence.remove(session.id());
        } else {
            persistence.save(session);
        }
    }

    private void giveDeliverSide(TradeSession session, UUID playerId) {
        List<ItemStack> items = session.deliverSnapshot(playerId);
        if (items.isEmpty()) {
            return;
        }
        String side = session.isLeft(playerId) ? "left" : "right";
        String deliveryToken = "trade-" + session.id() + "-" + side;
        // Write-ahead idempotent enqueue BEFORE clearing session or calling addItem (BUG-014).
        if (!pending.enqueueOnce(deliveryToken, playerId, items)) {
            return;
        }
        session.replaceDeliver(playerId, List.of());
        persistence.save(session);
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
            pending.deliver(player);
            if (pending.size(playerId) > 0) {
                player.sendMessage("入りきらなかったアイテムはインベントリを空けて再ログインで受け取れます");
            }
        }
    }

    private void abortSettle(TradeSession session, String reason) {
        economy.activeContext()
                .ifPresent(
                        ctx -> {
                            economy.releaseQuiet(session.id(), "abort-rel-left", session.leftHoldOp(), ctx);
                            economy.releaseQuiet(session.id(), "abort-rel-right", session.rightHoldOp(), ctx);
                        });
        session.setPhase(TradeSession.Phase.OFFERING);
        session.resetConfirms();
        persistence.save(session);
        messageBoth(session, "取引失敗: " + reason + "（アイテムは提示したまま）");
        refresh(session);
    }

    private boolean returnOffersToOwners(TradeSession session, String reason) {
        List<ItemStack> unpersistedLeft = giveBack(session.leftId(), session.takeAll(session.leftId()));
        List<ItemStack> unpersistedRight = giveBack(session.rightId(), session.takeAll(session.rightId()));
        closeGuis(session);
        messageBoth(session, reason);
        if (unpersistedLeft.isEmpty() && unpersistedRight.isEmpty()) {
            return true;
        }
        if (!unpersistedLeft.isEmpty()) {
            session.restoreItems(session.leftId(), unpersistedLeft.toArray(ItemStack[]::new));
        }
        if (!unpersistedRight.isEmpty()) {
            session.restoreItems(session.rightId(), unpersistedRight.toArray(ItemStack[]::new));
        }
        persistence.save(session);
        return false;
    }

    private List<ItemStack> giveBack(UUID playerId, List<ItemStack> items) {
        Player player = Bukkit.getPlayer(playerId);
        List<ItemStack> leftover = new ArrayList<>();
        if (player != null && player.isOnline()) {
            for (ItemStack stack : items) {
                var left = player.getInventory().addItem(stack);
                leftover.addAll(left.values());
            }
        } else {
            leftover.addAll(items);
        }
        boolean stored = pending.enqueueAll(playerId, leftover);
        if (!stored) {
            plugin.getLogger().severe("trade giveBack enqueueAll failed player=" + playerId);
            if (player != null && player.isOnline()) {
                player.sendMessage("一部アイテムの保管に失敗しました。管理者に連絡してください");
            }
            return leftover;
        }
        if (player != null && player.isOnline() && pending.size(playerId) > 0) {
            player.sendMessage("入りきらなかった分はログイン時に再試行します");
        }
        if (player != null && player.isOnline()) {
            deliverPending(player);
        }
        return List.of();
    }

    void deliverPending(Player player) {
        int n = pending.deliver(player);
        if (n > 0) {
            player.sendMessage("未受取の取引アイテムを " + n + " 個受け取りました");
        }
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session != null && session.phase() == TradeSession.Phase.CAPTURED) {
            tryGiveCaptured(session);
        }
    }

    private void register(TradeSession session) {
        byId.put(session.id(), session);
        byPlayer.put(session.leftId(), session);
        byPlayer.put(session.rightId(), session);
    }

    private void unregister(TradeSession session) {
        session.setPhase(TradeSession.Phase.DONE);
        byId.remove(session.id());
        byPlayer.remove(session.leftId(), session);
        byPlayer.remove(session.rightId(), session);
    }

    private void openBoth(TradeSession session) {
        if (gui == null) {
            return;
        }
        Player left = Bukkit.getPlayer(session.leftId());
        Player right = Bukkit.getPlayer(session.rightId());
        if (left != null) {
            gui.open(left, session);
        }
        if (right != null) {
            gui.open(right, session);
        }
    }

    void refresh(TradeSession session) {
        if (gui == null) {
            return;
        }
        Player left = Bukkit.getPlayer(session.leftId());
        Player right = Bukkit.getPlayer(session.rightId());
        if (left != null) {
            gui.refresh(left, session);
        }
        if (right != null) {
            gui.refresh(right, session);
        }
    }

    private void closeGuis(TradeSession session) {
        for (UUID id : List.of(session.leftId(), session.rightId())) {
            Player player = Bukkit.getPlayer(id);
            if (player != null
                    && player.getOpenInventory().getTopInventory().getHolder() instanceof TradeGui.Holder holder
                    && holder.sessionId.equals(session.id())) {
                player.closeInventory();
            }
        }
    }

    private void messageBoth(TradeSession session, String message) {
        Player left = Bukkit.getPlayer(session.leftId());
        Player right = Bukkit.getPlayer(session.rightId());
        if (left != null) {
            left.sendMessage(message);
        }
        if (right != null) {
            right.sendMessage(message);
        }
    }

    private void reopenLater(Player player, TradeSession session) {
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (player.isOnline() && gui != null && byId.containsKey(session.id())) {
                                gui.open(player, session);
                            }
                        });
    }

    private boolean debounced(UUID playerId) {
        long now = System.currentTimeMillis();
        Long prev = lastClickMs.put(playerId, now);
        return prev == null || now - prev >= debounceMs;
    }

    private static final class Chain {
        boolean ok = true;
        String message = "ok";
        OperationId leftHold;
        OperationId rightHold;

        static Chain ok() {
            return new Chain();
        }

        static Chain fail(String message) {
            Chain c = new Chain();
            c.ok = false;
            c.message = message;
            return c;
        }
    }
}
