package dev.fugu.gacha;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * House slot (D-041 thin): hold stake → item reels → capture, or release plus (multiplier − 1).
 * The shown multiplier already includes the stake. Tickets are extras.
 * Not a full casino_wager_status FSM.
 */
public final class SlotService {
    static final String HOLD_REASON = "slot";
    private final JavaPlugin plugin;
    private final SlotReelGui reelGui;
    private final GachaPullService pullService;
    private final CasinoWagerGate dailyWagers;
    private final CurrencyId currencyId;
    private final UUID treasury;
    private final int scale;
    private final Map<UUID, PendingSpin> pendingByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, String> playerLocks = new ConcurrentHashMap<>();
    private final List<TrackedSettlement> inFlightSettlements =
            Collections.synchronizedList(new ArrayList<>());
    private final java.util.Set<CompletableFuture<Void>> inFlightJackpots = ConcurrentHashMap.newKeySet();
    private final Map<UUID, CasinoWireCodec.SlotView> companionViews = new ConcurrentHashMap<>();
    private volatile CasinoStatsStore statsStore;
    private volatile CasinoEventSink eventSink = CasinoEventSink.NOOP;

    public SlotService(
            JavaPlugin plugin, SlotReelGui reelGui, GachaPullService pullService, CasinoWagerGate dailyWagers) {
        this.plugin = plugin;
        this.reelGui = reelGui;
        this.pullService = pullService;
        this.dailyWagers = dailyWagers;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.treasury =
                UUID.fromString(
                        plugin.getConfig()
                                .getString(
                                        "treasury-player-uuid",
                                        "00000000-0000-0000-0000-000000000001"));
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
    }

    public void setStatsStore(CasinoStatsStore statsStore) {
        this.statsStore = statsStore;
    }

    public void setEventSink(CasinoEventSink sink) {
        this.eventSink = sink == null ? CasinoEventSink.NOOP : sink;
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("slot-enabled", true);
    }

    public CasinoWireCodec.SlotView companionView(UUID playerId) {
        if (playerId == null) {
            return CasinoWireCodec.SlotView.IDLE;
        }
        return companionViews.getOrDefault(playerId, CasinoWireCodec.SlotView.IDLE);
    }

    /** Spins directly inside the Companion Casino UI (no chest GUI opened). */
    public void spinFromCompanion(Player player, long stakeMinor) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        spinWithShow(
                player,
                stakeMinor,
                (p, result, done) -> {
                    SlotMath.Symbol[] r = result.reels();
                    String ticketLabel = formatTicketBonusLabel(result);
                    companionViews.put(
                            playerId,
                            new CasinoWireCodec.SlotView(
                                    "SPINNING",
                                    stakeMinor,
                                    r[0].ordinal(),
                                    r[1].ordinal(),
                                    r[2].ordinal(),
                                    result.peka(),
                                    (int) result.profitMultiplier(),
                                    ticketLabel));
                    eventSink.onStateChanged(
                            playerId, result.peka() ? "⚡ GOGOランプ点灯!! 激アツ!!" : "🎰 リール回転中…");
                    long ticks = result.peka() ? 44L : 26L;
                    plugin.getServer().getScheduler().runTaskLater(plugin, done, ticks);
                },
                () -> eventSink.onStateChanged(playerId, "スロット開始できませんでした"),
                true);
    }

    private static String formatTicketBonusLabel(SlotMath.SpinResult result) {
        if (result == null || !result.hasTicketBonus()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (GachaTicketItems.Rarity rarity : result.ticketBonuses()) {
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(GachaJaNames.ticketRarity(rarity)).append('×').append(SlotMath.TICKET_PAYOUT);
        }
        return sb.toString();
    }

    public boolean guiEnabled() {
        return plugin.getConfig().getBoolean("slot-gui-enabled", true);
    }

    public void odds(Player player) {
        player.sendMessage("§6=== スロット配当 ===");
        for (String line : SlotMath.oddsLines()) {
            player.sendMessage(line);
        }
        if (SlotLuck.current().active()) {
            player.sendMessage("§c--- テスト運 ---");
            for (String line : SlotLuck.current().statusLines()) {
                player.sendMessage(line);
            }
        }
    }

    public int scale() {
        return scale;
    }

    public long minStakeMinor() {
        return Math.max(1L, plugin.getConfig().getLong("slot-min-stake-minor", 10_000L));
    }

    public long defaultStakeMinor() {
        long min = minStakeMinor();
        return clampDefaultStake(plugin.getConfig().getLong("slot-default-stake-minor", min), min);
    }

    static long clampDefaultStake(long configuredDefault, long minMinor) {
        return Math.max(Math.max(1L, minMinor), configuredDefault);
    }

    static String validateStake(long stakeMinor, long minMinor, long maxMinor, int scale) {
        if (stakeMinor <= 0L) {
            return "金額が不正です";
        }
        if (stakeMinor < minMinor) {
            return "最低賭け金は " + BlackjackMath.formatMinor(minMinor, scale) + " コインです";
        }
        if (stakeMinor > maxMinor) {
            return "上限超過 最大=" + BlackjackMath.formatMinor(maxMinor, scale);
        }
        return null;
    }

    public boolean isSpinning(java.util.UUID playerId) {
        return pendingByPlayer.containsKey(playerId) || "SPIN".equals(playerLocks.get(playerId));
    }

    boolean tryAcquireLock(UUID playerId, String kind) {
        return playerId != null && kind != null && playerLocks.putIfAbsent(playerId, kind) == null;
    }

    void releaseLock(UUID playerId, String kind) {
        if (playerId != null && kind != null) {
            playerLocks.remove(playerId, kind);
        }
    }

    public void start() {
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            for (Player online : Bukkit.getOnlinePlayers()) {
                                recoverOrphanHolds(online);
                            }
                        },
                        40L);
    }

    public void shutdown() {
        for (UUID playerId : List.copyOf(pendingByPlayer.keySet())) {
            settleInternal(playerId);
        }
        List<TrackedSettlement> snapshot;
        synchronized (inFlightSettlements) {
            snapshot = List.copyOf(inFlightSettlements);
        }
        for (TrackedSettlement handle : snapshot) {
            if (handle.completed.get()) {
                inFlightSettlements.remove(handle);
                continue;
            }
            try {
                handle.dbChain.get(3L, TimeUnit.SECONDS);
            } catch (Exception ex) {
                handle.dbError.compareAndSet(null, ex);
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "slot shutdown await settle failed player=" + handle.playerId,
                                ex);
            }
            if (handle.completed.compareAndSet(false, true)) {
                inFlightSettlements.remove(handle);
                finishShutdownSettlement(handle);
            }
        }
        for (CompletableFuture<Void> jpF : List.copyOf(inFlightJackpots)) {
            try {
                jpF.get(3L, TimeUnit.SECONDS);
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING, "slot shutdown await jackpot failed", ex);
            }
        }
    }

    @FunctionalInterface
    public interface SpinShow {
        void show(Player player, SlotMath.SpinResult result, Runnable onComplete);
    }

    public void spin(Player player, String amountText) {
        if (!enabled()) {
            player.sendMessage("スロットは無効です");
            return;
        }
        final long stakeMinor;
        try {
            stakeMinor = BlackjackMath.majorToMinor(amountText, scale);
        } catch (RuntimeException ex) {
            player.sendMessage("金額が不正: " + amountText);
            return;
        }
        spinWithShow(
                player,
                stakeMinor,
                (p, result, done) -> {
                    if (guiEnabled()) {
                        reelGui.open(p, result, done);
                    } else {
                        done.run();
                    }
                },
                () -> {},
                false);
    }

    public void spinWithShow(
            Player player, long stakeMinor, SpinShow show, Runnable onFail, boolean skipSettleFx) {
        if (!enabled()) {
            player.sendMessage("スロットは無効です");
            onFail.run();
            return;
        }
        UUID playerId = player.getUniqueId();
        if (pendingByPlayer.containsKey(playerId) || !tryAcquireLock(playerId, "SPIN")) {
            player.sendMessage("スピンまたは復旧処理中です — 完了を待ってください");
            onFail.run();
            return;
        }
        boolean handedOff = false;
        CasinoWagerGate.Attempt wager = null;
        try {
            long min = minStakeMinor();
            long max = plugin.getConfig().getLong("slot-max-stake-minor", 1_000_000L);
            String stakeError = validateStake(stakeMinor, min, max, scale);
            if (stakeError != null) {
                player.sendMessage(stakeError);
                onFail.run();
                return;
            }
            ActiveEconomy eco = economy();
            if (eco == null) {
                player.sendMessage("FuguCore が利用できません / 経済が有効ではありません");
                onFail.run();
                return;
            }
            wager = dailyWagers.begin(playerId, stakeMinor);
            if (!wager.accepted()) {
                player.sendMessage(wager.message());
                onFail.run();
                return;
            }
            final CasinoWagerGate.Attempt reservedWager = wager;
            String idem = "slot-" + playerId + "-" + UUID.randomUUID();
            player.sendMessage(
                    "スロット 仮押さえ中… 賭け金=" + BlackjackMath.formatMinor(stakeMinor, scale));
            eco.currency
                    .holdFundsAsync(
                            new CurrencyService.HoldRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    new PlayerId(treasury.toString()),
                                    Money.ofMinor(currencyId, stakeMinor),
                                    eco.ctx,
                                    HOLD_REASON,
                                    Optional.empty()))
                    .whenComplete(
                            (hold, err) -> {
                                boolean scheduled =
                                        runOnMain(
                                                () ->
                                                        afterHold(
                                                                player,
                                                                eco,
                                                                stakeMinor,
                                                                hold,
                                                                err,
                                                                show,
                                                                onFail,
                                                                skipSettleFx,
                                                                reservedWager));
                                if (!scheduled) {
                                    releaseLock(playerId, "SPIN");
                                    dailyWagers.refund(reservedWager);
                                    if (err == null
                                            && hold != null
                                            && hold.errorCode() == FuguErrorCode.OK
                                            && hold.operationId().isPresent()) {
                                        OperationId op = hold.operationId().get();
                                        releaseQuiet(eco, op, "slot-rel-dup-" + op.value());
                                    }
                                }
                            });
            handedOff = true;
        } catch (RuntimeException ex) {
            if (wager != null) {
                dailyWagers.refund(wager);
            }
            plugin.getLogger().log(Level.WARNING, "slot spin failed player=" + playerId, ex);
            player.sendMessage("スロット開始失敗（処理エラー）");
            onFail.run();
        } finally {
            if (!handedOff) {
                releaseLock(playerId, "SPIN");
            }
        }
    }

    private void afterHold(
            Player player,
            ActiveEconomy eco,
            long stakeMinor,
            CurrencyService.PostingResult hold,
            Throwable err,
            SpinShow show,
            Runnable onFail,
            boolean skipSettleFx,
            CasinoWagerGate.Attempt wager) {
        UUID playerId = player.getUniqueId();
        try {
            if (err != null
                    || hold == null
                    || hold.errorCode() != FuguErrorCode.OK
                    || hold.operationId().isEmpty()) {
                dailyWagers.refund(wager);
                if (player.isOnline()) {
                    player.sendMessage("スロット開始失敗: 残高不足または仮押さえ失敗");
                }
                onFail.run();
                return;
            }
            OperationId holdOp = hold.operationId().get();
            if (!plugin.isEnabled() || !player.isOnline() || pendingByPlayer.containsKey(playerId)) {
                releaseQuiet(eco, holdOp, "slot-rel-dup-" + holdOp.value());
                dailyWagers.refund(wager);
                if (player.isOnline()) {
                    player.sendMessage("スロット開始失敗: セッション競合");
                }
                onFail.run();
                return;
            }
            dailyWagers.attach(wager, holdOp.value());

        SlotMath.SpinResult result = SlotMath.roll(stakeMinor);
        if (SlotLuck.current().active()) {
            player.sendMessage("§c[テスト運] " + SlotLuck.current().shortLabel());
        }
        PendingSpin pending =
                new PendingSpin(
                        player.getUniqueId(),
                        stakeMinor,
                        hold.operationId().get(),
                        result,
                        eco,
                        skipSettleFx);
        pendingByPlayer.put(player.getUniqueId(), pending);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            PendingSpin stuck = pendingByPlayer.get(player.getUniqueId());
                            if (stuck == pending && !stuck.settled) {
                                plugin.getLogger()
                                        .warning("slot settle watchdog player=" + player.getUniqueId());
                                settle(player.getUniqueId());
                            }
                        },
                        400L);

            Runnable settle = () -> settle(player.getUniqueId());
            try {
                if (show != null) {
                    show.show(player, result, settle);
                } else if (guiEnabled()) {
                    reelGui.open(player, result, settle);
                } else {
                    settle.run();
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("slot show failed: " + ex.getMessage());
                settle.run();
            }
        } finally {
            releaseLock(playerId, "SPIN");
        }
    }

    /** Called when reel animation completes or GUI closes. Idempotent. */
    public void settle(UUID playerId) {
        settleInternal(playerId);
    }

    private CompletableFuture<Void> settleInternal(UUID playerId) {
        PendingSpin pending = pendingByPlayer.get(playerId);
        if (pending == null || pending.settled) {
            return CompletableFuture.completedFuture(null);
        }
        pending.settled = true;
        pendingByPlayer.remove(playerId);
        dailyWagers.commit(pending.hold.value());

        ActiveEconomy eco = pending.eco;
        long payoutMinor =
                SlotMath.cashPayoutMinor(pending.result.profitMultiplier(), pending.stakeMinor);
        long extraMinor =
                SlotMath.winProfitTransferMinor(pending.result.profitMultiplier(), pending.stakeMinor);
        boolean coinWin = pending.result.coinWin();
        AtomicBoolean holdSettled = new AtomicBoolean(false);
        Player snapshotPlayer = Bukkit.isPrimaryThread() ? Bukkit.getPlayer(playerId) : null;
        String playerName = snapshotPlayer != null ? snapshotPlayer.getName() : "";

        CompletableFuture<Void> dbChain =
                buildSettleDbChain(eco, playerId, pending.hold, coinWin, extraMinor, holdSettled);
        TrackedSettlement handle =
                new TrackedSettlement(
                        playerId,
                        playerName,
                        eco,
                        pending.hold,
                        pending.hold.value(),
                        coinWin,
                        holdSettled,
                        payoutMinor,
                        extraMinor,
                        pending.stakeMinor,
                        pending.result,
                        pending.skipSettleFx,
                        dbChain);
        inFlightSettlements.add(handle);
        dbChain.whenComplete(
                (ok, settleErr) -> {
                    handle.dbError.set(settleErr);
                    runOnMain(() -> finishLiveSettlement(handle));
                });
        return dbChain;
    }

    private CompletableFuture<Void> buildSettleDbChain(
            ActiveEconomy eco,
            UUID playerId,
            OperationId holdOp,
            boolean coinWin,
            long extraMinor,
            AtomicBoolean holdSettled) {
        return buildSettleChain(
                eco.currency,
                eco.ctx,
                currencyId,
                treasury,
                playerId,
                holdOp,
                coinWin,
                extraMinor,
                holdSettled);
    }

    static CompletableFuture<Void> buildSettleChain(
            CurrencyService currency,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID treasury,
            UUID playerId,
            OperationId holdOp,
            boolean coinWin,
            long extraMinor,
            AtomicBoolean holdSettled) {
        String holdKey = holdSettleKey(holdOp, coinWin);
        if (coinWin) {
            CompletableFuture<Void> chain =
                    requireOk(
                                    currency.releaseHoldAsync(
                                            new CurrencyService.ReleaseRequest(
                                                    new IdempotencyKey(holdKey),
                                                    holdOp,
                                                    ctx)),
                                    "slot-release")
                            .thenRun(() -> holdSettled.set(true));
            if (extraMinor > 0L) {
                long extraPay = extraMinor;
                chain =
                        chain.thenCompose(
                                ignored ->
                                        requireOk(
                                                currency.transferAsync(
                                                        new CurrencyService.TransferRequest(
                                                                new IdempotencyKey(
                                                                        "slot-win-"
                                                                                + playerId
                                                                                + "-"
                                                                                + holdOp.value()),
                                                                new PlayerId(treasury.toString()),
                                                                new PlayerId(playerId.toString()),
                                                                Money.ofMinor(currencyId, extraPay),
                                                                ctx,
                                                                "slot_win")),
                                                "slot-win-transfer"));
            }
            return chain;
        }
        return requireOk(
                        currency.captureHoldAsync(
                                new CurrencyService.CaptureRequest(
                                        new IdempotencyKey(holdKey),
                                        holdOp,
                                        ctx)),
                        "slot-capture")
                .thenRun(() -> holdSettled.set(true));
    }

    static String holdSettleKey(OperationId holdOp, boolean coinWin) {
        return (coinWin ? "slot-rel-" : "slot-cap-") + holdOp.value();
    }

    private void finishLiveSettlement(TrackedSettlement handle) {
        if (!handle.completed.compareAndSet(false, true)) {
            return;
        }
        inFlightSettlements.remove(handle);
        Throwable settleErr = handle.dbError.get();
        Player player = Bukkit.getPlayer(handle.playerId);
        SettlementView outcome =
                classifySettlement(handle.coinWin, handle.holdSettled.get(), settleErr);
        if (outcome == SettlementView.HOLD_FAILED) {
            plugin.getLogger()
                    .warning(
                            "slot settle hold failed player="
                                    + handle.playerId
                                    + " hold="
                                    + handle.holdId
                                    + " err="
                                    + (settleErr == null ? "null" : settleErr.getMessage()));
            retryHold(handle.eco, handle.holdOp, handle.coinWin);
            if (player != null && player.isOnline()) {
                player.sendMessage("スロット精算エラー。賭け金の仮押さえを再処理します");
            }
            return;
        }
        grantTicketBonuses(handle.playerId, player, handle.result, handle.holdId);
        if (outcome == SettlementView.WIN_TRANSFER_FAILED) {
            plugin.getLogger()
                    .severe(
                            "slot win transfer failed player="
                                    + handle.playerId
                                    + " hold="
                                    + handle.holdId
                                    + " profitMinor="
                                    + handle.extraMsg
                                    + " err="
                                    + (settleErr == null ? "null" : settleErr.getMessage()));
            if (player != null && player.isOnline()) {
                player.sendMessage(
                        "§cスロット配当（+"
                                + BlackjackMath.formatMinor(handle.extraMsg, scale)
                                + "）の送金に失敗しました（賭け金は返却済み・運営確認）");
            }
            return;
        }
        String name =
                player != null ? player.getName() : Bukkit.getOfflinePlayer(handle.playerId).getName();
        SlotAnnounce.afterSettle(
                plugin,
                name == null ? handle.playerId.toString() : name,
                handle.result,
                handle.stakeMsg,
                handle.profitMsg,
                scale);

        // Record to CasinoStatsStore + progressive Jackpot pool on TOTEM (100%) / GOLD (25%).
        CasinoStatsStore.OutcomeUpdate statsUpdate =
                statsStore != null
                        ? statsStore.recordRound(
                                handle.playerId,
                                handle.stakeMsg,
                                handle.coinWin ? handle.profitMsg : 0L,
                                false)
                        : new CasinoStatsStore.OutcomeUpdate(CasinoStatsStore.PlayerStats.EMPTY, 0L, false);
        long jackpotClaimed = 0L;
        if (handle.coinWin && statsStore != null) {
            if (handle.result.profitMultiplier() >= 50L) {
                jackpotClaimed = statsStore.claimJackpotSlice(handle.playerId, 10_000, 10_000L);
            } else if (handle.result.profitMultiplier() >= 20L) {
                jackpotClaimed = statsStore.claimJackpotSlice(handle.playerId, 2500, 10_000L);
            }
        }
        final long jpBonus = jackpotClaimed;
        SlotMath.Symbol[] r = handle.result.reels();
        companionViews.put(
                handle.playerId,
                new CasinoWireCodec.SlotView(
                        "RESULT",
                        handle.stakeMsg,
                        r[0].ordinal(),
                        r[1].ordinal(),
                        r[2].ordinal(),
                        handle.result.peka(),
                        (int) handle.result.profitMultiplier(),
                        formatTicketBonusLabel(handle.result)));
        int multBps = handle.coinWin ? (int) (handle.result.profitMultiplier() * 100L) : 0;
        int streakNow = statsUpdate.stats().currentStreak();
        if (jpBonus > 0L) {
            CompletableFuture<Void> jpFuture =
                    handle.eco.currency
                            .transferAsync(
                                    new CurrencyService.TransferRequest(
                                            new IdempotencyKey("slot-jp-" + handle.holdId),
                                            new PlayerId(treasury.toString()),
                                            new PlayerId(handle.playerId.toString()),
                                            Money.ofMinor(currencyId, jpBonus),
                                            handle.eco.ctx,
                                            "slot_jackpot"))
                            .thenAccept(
                                    res -> {
                                        if (res == null || res.errorCode() != FuguErrorCode.OK) {
                                            throw new IllegalStateException("slot jackpot transfer non-ok");
                                        }
                                    });
            inFlightJackpots.add(jpFuture);
            jpFuture.whenComplete(
                    (ok, jpErr) -> {
                        inFlightJackpots.remove(jpFuture);
                        long confirmedJp = 0L;
                        if (jpErr != null) {
                            statsStore.refundJackpotClaim(handle.playerId, jpBonus);
                            plugin.getLogger().severe("slot jackpot transfer failed hold=" + handle.holdId);
                        } else {
                            confirmedJp = jpBonus;
                            statsStore.recordBestPayout(handle.playerId, handle.profitMsg + confirmedJp);
                        }
                        final long effJp = confirmedJp;
                        runOnMain(
                                () -> emitSlotSettlementJuice(handle, multBps, effJp, streakNow));
                    });
        } else {
            emitSlotSettlementJuice(handle, multBps, 0L, streakNow);
        }
        if (player == null || !player.isOnline()) {
            return;
        }
        if (handle.coinWin) {
            player.sendMessage(
                    "§a当たり! "
                            + handle.result.displayLine()
                            + "  ×"
                            + handle.result.profitMultiplier()
                            + "  受け取り "
                            + BlackjackMath.formatMinor(handle.profitMsg, scale)
                            + "（賭け金込み）");
        } else {
            player.sendMessage(
                    "§7はずれ  "
                            + handle.result.displayLine()
                            + "  賭け金 "
                            + BlackjackMath.formatMinor(handle.stakeMsg, scale)
                            + " 没収");
        }
        if (handle.result.hasTicketBonus()) {
            StringBuilder extras = new StringBuilder("§eおまけ");
            for (GachaTicketItems.Rarity rarity : handle.result.ticketBonuses()) {
                extras.append(' ')
                        .append(GachaJaNames.ticketRarity(rarity))
                        .append('×')
                        .append(SlotMath.TICKET_PAYOUT);
            }
            player.sendMessage(extras.toString());
        }
        if (!handle.skipFx) {
            if (handle.coinWin) {
                SlotFx.win(plugin, player, player.getLocation(), handle.result);
            }
            if (handle.result.hasTicketBonus()) {
                SlotFx.ticketBonus(plugin, player, player.getLocation(), handle.result);
            }
        }
    }

    private void emitSlotSettlementJuice(
            TrackedSettlement handle, int multBps, long confirmedJp, int streakNow) {
        long baseReturn = handle.coinWin ? handle.profitMsg : 0L;
        long totalReturn = baseReturn + confirmedJp;
        CasinoJuice.Tier tier =
                handle.coinWin
                        ? CasinoJuice.classifyWin(multBps, confirmedJp)
                        : CasinoJuice.Tier.LOSS;
        String title =
                confirmedJp > 0L
                        ? "★ SLOT JACKPOT!! " + handle.result.displayLine()
                        : (handle.coinWin
                                ? "🎰 " + handle.result.displayLine() + " ×" + handle.result.profitMultiplier()
                                : "🎰 " + handle.result.displayLine() + " (ハズレ)");
        String sub =
                handle.coinWin
                        ? "+" + BlackjackMath.formatMinor(totalReturn, scale) + " コイン"
                        : "-" + BlackjackMath.formatMinor(handle.stakeMsg, scale) + " コイン";
        Player online = Bukkit.getPlayer(handle.playerId);
        if (online != null && online.isOnline() && confirmedJp > 0L) {
            CasinoJuice.playWinFx(
                    plugin, online, CasinoJuice.Tier.JACKPOT, "SLOT", totalReturn, confirmedJp, streakNow, scale);
        }
        eventSink.onJuiceEvent(
                handle.playerId,
                tier,
                title,
                sub,
                totalReturn,
                handle.coinWin ? (totalReturn - handle.stakeMsg) : -handle.stakeMsg,
                confirmedJp,
                multBps);
        eventSink.onStateChanged(handle.playerId, title + " " + sub);
    }

    /** Main-thread shutdown handler: waits for DB only and persists tickets to mailbox/pending safely. */
    private void finishShutdownSettlement(TrackedSettlement handle) {
        Throwable settleErr = handle.dbError.get();
        SettlementView outcome =
                classifySettlement(handle.coinWin, handle.holdSettled.get(), settleErr);
        if (outcome == SettlementView.HOLD_FAILED) {
            plugin.getLogger()
                    .warning(
                            "slot shutdown settle hold failed player="
                                    + handle.playerId
                                    + " hold="
                                    + handle.holdId
                                    + " err="
                                    + (settleErr == null ? "null" : settleErr.getMessage()));
            retryHold(handle.eco, handle.holdOp, handle.coinWin);
            return;
        }
        if (pullService != null && handle.result.hasTicketBonus()) {
            int index = 0;
            for (GachaTicketItems.Rarity rarity : handle.result.ticketBonuses()) {
                index++;
                pullService.deliverTicketToMail(
                        handle.playerId,
                        handle.playerName,
                        rarity,
                        SlotMath.TICKET_PAYOUT,
                        "slot-ticket-" + handle.holdId + "-" + index + "-" + rarity.name());
            }
        }
        if (outcome == SettlementView.WIN_TRANSFER_FAILED) {
            plugin.getLogger()
                    .severe(
                            "slot shutdown win transfer failed player="
                                    + handle.playerId
                                    + " hold="
                                    + handle.holdId
                                    + " profitMinor="
                                    + handle.extraMsg
                                    + " err="
                                    + (settleErr == null ? "null" : settleErr.getMessage()));
        }
    }

    enum SettlementView {
        OK,
        HOLD_FAILED,
        WIN_TRANSFER_FAILED
    }

    static SettlementView classifySettlement(boolean coinWin, boolean holdSettled, Throwable settleErr) {
        if (settleErr == null) {
            return SettlementView.OK;
        }
        if (coinWin && holdSettled) {
            return SettlementView.WIN_TRANSFER_FAILED;
        }
        return SettlementView.HOLD_FAILED;
    }

    private void grantTicketBonuses(
            UUID playerId, Player player, SlotMath.SpinResult result, String holdId) {
        if (pullService == null || !result.hasTicketBonus()) {
            return;
        }
        boolean liveDeliver = plugin.isEnabled() && player != null && player.isOnline();
        String playerName = player != null ? player.getName() : "";
        int index = 0;
        for (GachaTicketItems.Rarity rarity : result.ticketBonuses()) {
            index++;
            if (liveDeliver) {
                pullService.deliverTicket(
                        player, rarity, SlotMath.TICKET_PAYOUT, !SlotMath.ultimateOrAbove(rarity));
            } else {
                pullService.deliverTicketToMail(
                        playerId,
                        playerName,
                        rarity,
                        SlotMath.TICKET_PAYOUT,
                        "slot-ticket-" + holdId + "-" + index + "-" + rarity.name());
            }
        }
    }

    public void onGuiClosed(UUID playerId) {
        settle(playerId);
    }

    public void recoverOrphanHolds(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (pendingByPlayer.containsKey(playerId) || !tryAcquireLock(playerId, "ORPHAN")) {
            return;
        }
        boolean handedOff = false;
        try {
            ActiveEconomy eco = economy();
            if (eco == null) {
                return;
            }
            plugin.getServer()
                    .getScheduler()
                    .runTaskAsynchronously(
                            plugin,
                            () -> {
                                boolean scheduledMain = false;
                                try {
                                    List<CurrencyService.OpenHold> orphans = new ArrayList<>();
                                    for (CurrencyService.OpenHold hold :
                                            eco.currency.listOpenHolds(
                                                    new PlayerId(playerId.toString()), eco.ctx)) {
                                        if (HOLD_REASON.equals(hold.reason())) {
                                            orphans.add(hold);
                                        }
                                    }
                                    if (orphans.isEmpty()) {
                                        return;
                                    }
                                    scheduledMain =
                                            runOnMain(() -> releaseOrphans(player, eco, orphans));
                                } catch (RuntimeException ex) {
                                    plugin.getLogger()
                                            .warning("slot orphan scan failed: " + ex.getMessage());
                                } finally {
                                    if (!scheduledMain) {
                                        releaseLock(playerId, "ORPHAN");
                                    }
                                }
                            });
            handedOff = true;
        } finally {
            if (!handedOff) {
                releaseLock(playerId, "ORPHAN");
            }
        }
    }

    private void releaseOrphans(Player player, ActiveEconomy eco, List<CurrencyService.OpenHold> orphans) {
        UUID playerId = player.getUniqueId();
        if (pendingByPlayer.containsKey(playerId) || orphans.isEmpty()) {
            releaseLock(playerId, "ORPHAN");
            return;
        }
        AtomicInteger remaining = new AtomicInteger(orphans.size());
        for (CurrencyService.OpenHold hold : orphans) {
            requireOk(
                            eco.currency.releaseHoldAsync(
                                    new CurrencyService.ReleaseRequest(
                                            new IdempotencyKey("slot-orphan-rel-" + hold.operationId().value()),
                                            hold.operationId(),
                                            eco.ctx)),
                            "slot-orphan-release")
                    .whenComplete(
                            (ok, err) -> {
                                try {
                                    if (err != null) {
                                        plugin.getLogger()
                                                .warning(
                                                        "slot orphan release failed "
                                                                + hold.operationId().value()
                                                                + " "
                                                                + err.getMessage());
                                        return;
                                    }
                                    plugin.getLogger()
                                            .info(
                                                    "slot orphan hold released player="
                                                            + playerId
                                                            + " amount="
                                                            + hold.amount().amountMinor());
                                    dailyWagers.voidHold(hold.operationId().value());
                                    runOnMain(
                                            () -> {
                                                if (player.isOnline()) {
                                                    player.sendMessage(
                                                            "§eスロットの未精算の賭け金 "
                                                                    + BlackjackMath.formatMinor(
                                                                            hold.amount().amountMinor(),
                                                                            scale)
                                                                    + " を返した");
                                                }
                                            });
                                } finally {
                                    if (remaining.decrementAndGet() == 0) {
                                        releaseLock(playerId, "ORPHAN");
                                    }
                                }
                            });
        }
    }

    static boolean shouldRunUiOnMain(boolean primaryThread, boolean pluginEnabled) {
        return primaryThread || pluginEnabled;
    }

    private boolean runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return true;
        }
        if (!shouldRunUiOnMain(false, plugin.isEnabled())) {
            return false;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private void retryHold(ActiveEconomy eco, OperationId holdOp, boolean release) {
        executeRetryHold(eco.currency, eco.ctx, holdOp, release, plugin.getLogger());
    }

    static CompletableFuture<Void> executeRetryHold(
            CurrencyService currency,
            ControlContext ctx,
            OperationId holdOp,
            boolean release,
            Logger logger) {
        IdempotencyKey key = new IdempotencyKey(holdSettleKey(holdOp, release));
        return requireOk(
                        release
                                ? currency.releaseHoldAsync(
                                        new CurrencyService.ReleaseRequest(key, holdOp, ctx))
                                : currency.captureHoldAsync(
                                        new CurrencyService.CaptureRequest(key, holdOp, ctx)),
                        release ? "slot-release-retry" : "slot-capture-retry")
                .whenComplete(
                        (ok, err) -> {
                            if (err != null && logger != null) {
                                logger.warning(
                                        "slot hold retry failed "
                                                + holdOp.value()
                                                + " "
                                                + err.getMessage());
                            }
                        });
    }

    private void releaseQuiet(ActiveEconomy eco, OperationId holdOp, String key) {
        eco.currency.releaseHoldAsync(
                new CurrencyService.ReleaseRequest(new IdempotencyKey(key), holdOp, eco.ctx));
    }

    private static CompletableFuture<Void> requireOk(
            CompletableFuture<CurrencyService.PostingResult> future, String what) {
        return future.thenCompose(
                result -> {
                    if (result == null || result.errorCode() != FuguErrorCode.OK) {
                        return CompletableFuture.failedFuture(
                                new IllegalStateException(
                                        what
                                                + " "
                                                + (result == null ? "null" : result.errorCode().name())));
                    }
                    return CompletableFuture.completedFuture(null);
                });
    }

    private ActiveEconomy economy() {
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            return null;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return null;
        }
        return new ActiveEconomy(currencyRsp.getProvider(), status.adoptedContext().get());
    }

    private record ActiveEconomy(CurrencyService currency, ControlContext ctx) {}

    private static final class TrackedSettlement {
        final UUID playerId;
        final String playerName;
        final ActiveEconomy eco;
        final OperationId holdOp;
        final String holdId;
        final boolean coinWin;
        final AtomicBoolean holdSettled;
        final long profitMsg;
        final long extraMsg;
        final long stakeMsg;
        final SlotMath.SpinResult result;
        final boolean skipFx;
        final CompletableFuture<Void> dbChain;
        final AtomicBoolean completed = new AtomicBoolean(false);
        final AtomicReference<Throwable> dbError = new AtomicReference<>();

        TrackedSettlement(
                UUID playerId,
                String playerName,
                ActiveEconomy eco,
                OperationId holdOp,
                String holdId,
                boolean coinWin,
                AtomicBoolean holdSettled,
                long profitMsg,
                long extraMsg,
                long stakeMsg,
                SlotMath.SpinResult result,
                boolean skipFx,
                CompletableFuture<Void> dbChain) {
            this.playerId = playerId;
            this.playerName = playerName;
            this.eco = eco;
            this.holdOp = holdOp;
            this.holdId = holdId;
            this.coinWin = coinWin;
            this.holdSettled = holdSettled;
            this.profitMsg = profitMsg;
            this.extraMsg = extraMsg;
            this.stakeMsg = stakeMsg;
            this.result = result;
            this.skipFx = skipFx;
            this.dbChain = dbChain;
        }
    }

    private static final class PendingSpin {
        final UUID playerId;
        final long stakeMinor;
        final OperationId hold;
        final SlotMath.SpinResult result;
        final ActiveEconomy eco;
        final boolean skipSettleFx;
        boolean settled;

        PendingSpin(
                UUID playerId,
                long stakeMinor,
                OperationId hold,
                SlotMath.SpinResult result,
                ActiveEconomy eco,
                boolean skipSettleFx) {
            this.playerId = playerId;
            this.stakeMinor = stakeMinor;
            this.hold = hold;
            this.result = result;
            this.eco = eco;
            this.skipSettleFx = skipSettleFx;
        }
    }
}
