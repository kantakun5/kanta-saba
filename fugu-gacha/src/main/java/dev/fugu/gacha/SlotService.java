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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * House slot (D-041 thin): hold stake → item reels → capture, or release plus (multiplier − 1).
 * The shown multiplier already includes the stake. Tickets are extras.
 */
public final class SlotService {
    static final String HOLD_REASON = "slot";
    private final Plugin plugin;
    private final SlotReelGui reelGui;
    private final GachaPullService pullService;
    private final CasinoWagerGate dailyWagers;
    private final SlotPendingPayoutStore store;
    private final CurrencyId currencyId;
    private final UUID treasury;
    private final int scale;
    private final Map<UUID, PendingSpin> pendingByPlayer = new ConcurrentHashMap<>();
    private final Map<String, SlotPendingPayoutStore.PendingSpinRecord> pendingSpinPersist =
            new ConcurrentHashMap<>();
    private final Map<String, SlotPendingPayoutStore.PendingPayout> pendingPayoutPersist =
            new ConcurrentHashMap<>();
    private final Set<String> payoutInFlight = ConcurrentHashMap.newKeySet();
    private final Set<String> spinRecoveryInFlight = ConcurrentHashMap.newKeySet();
    private CasinoHoldRecovery holdRecovery;
    private BukkitTask recoveryTask;

    public SlotService(
            JavaPlugin plugin, SlotReelGui reelGui, GachaPullService pullService, CasinoWagerGate dailyWagers) {
        this((Plugin) plugin, reelGui, pullService, dailyWagers);
    }

    SlotService(
            Plugin plugin, SlotReelGui reelGui, GachaPullService pullService, CasinoWagerGate dailyWagers) {
        this(
                plugin,
                reelGui,
                pullService,
                dailyWagers,
                new SlotPendingPayoutStore(plugin.getDataFolder(), plugin.getLogger()));
    }

    SlotService(
            Plugin plugin,
            SlotReelGui reelGui,
            GachaPullService pullService,
            CasinoWagerGate dailyWagers,
            SlotPendingPayoutStore store) {
        this.plugin = plugin;
        this.reelGui = reelGui;
        this.pullService = pullService;
        this.dailyWagers = dailyWagers;
        this.store = store;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.treasury =
                UUID.fromString(
                        plugin.getConfig()
                                .getString(
                                        "treasury-player-uuid",
                                        "00000000-0000-0000-0000-000000000001"));
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
        this.holdRecovery = new CasinoHoldRecovery(plugin, dailyWagers, scale, this::isTrackedHold);
    }

    void setHoldRecovery(CasinoHoldRecovery holdRecovery) {
        this.holdRecovery = holdRecovery;
    }

    SlotPendingPayoutStore store() {
        return store;
    }

    boolean isTrackedHold(OperationId operationId) {
        if (operationId == null) {
            return false;
        }
        for (PendingSpin spin : pendingByPlayer.values()) {
            if (spin.hold.equals(operationId)) {
                return true;
            }
        }
        String opId = operationId.value();
        if (pendingSpinPersist.containsKey(opId) || hasPendingPayoutPersist(opId)) {
            return true;
        }
        return store.isTrackedHold(opId);
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("slot-enabled", true);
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

    public long defaultStakeMinor() {
        return plugin.getConfig().getLong("slot-default-stake-minor", 1000L);
    }

    public boolean isSpinning(UUID playerId) {
        return pendingByPlayer.containsKey(playerId);
    }

    public void start() {
        if (recoveryTask != null) {
            return;
        }
        recoveryTask =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    retryPendingSpinsAndPayouts();
                                    if (holdRecovery != null) {
                                        holdRecovery.scanAllAsync();
                                    }
                                },
                                40L,
                                100L);
    }

    public void shutdown() {
        if (recoveryTask != null) {
            recoveryTask.cancel();
            recoveryTask = null;
        }
        for (UUID playerId : List.copyOf(pendingByPlayer.keySet())) {
            settle(playerId);
        }
        store.save();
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
        spinMinor(player, stakeMinor);
    }

    public void spinMinor(Player player, long stakeMinor) {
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
        if (pendingByPlayer.containsKey(player.getUniqueId())) {
            player.sendMessage("スピン中です — 演出完了を待ってください");
            onFail.run();
            return;
        }
        if (stakeMinor <= 0L) {
            player.sendMessage("金額が不正です");
            onFail.run();
            return;
        }
        long max = plugin.getConfig().getLong("slot-max-stake-minor", 1_000_000L);
        if (stakeMinor > max) {
            player.sendMessage("上限超過 最大=" + BlackjackMath.formatMinor(max, scale));
            onFail.run();
            return;
        }
        ActiveEconomy eco = economy();
        if (eco == null) {
            player.sendMessage("FuguCore が利用できません / 経済が有効ではありません");
            onFail.run();
            return;
        }
        CasinoWagerGate.Attempt wager = dailyWagers.begin(player.getUniqueId(), stakeMinor);
        if (!wager.accepted()) {
            player.sendMessage(wager.message());
            onFail.run();
            return;
        }

        String idem = "slot-" + player.getUniqueId() + "-" + UUID.randomUUID();
        player.sendMessage(
                "スロット 仮押さえ中… 賭け金=" + BlackjackMath.formatMinor(stakeMinor, scale));
        eco.currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(player.getUniqueId().toString()),
                                new PlayerId(treasury.toString()),
                                Money.ofMinor(currencyId, stakeMinor),
                                eco.ctx,
                                HOLD_REASON,
                                Optional.empty()))
                .whenComplete(
                        (hold, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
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
                                                                wager)));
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
        if (err != null
                || hold == null
                || hold.errorCode() != FuguErrorCode.OK
                || hold.operationId().isEmpty()) {
            dailyWagers.refund(wager);
            player.sendMessage("スロット開始失敗: 残高不足または仮押さえ失敗");
            onFail.run();
            return;
        }
        OperationId holdOp = hold.operationId().get();
        if (pendingByPlayer.containsKey(player.getUniqueId())) {
            releaseQuiet(eco, holdOp, "slot-rel-dup-" + holdOp.value());
            dailyWagers.refund(wager);
            player.sendMessage("スロット開始失敗: セッション競合");
            onFail.run();
            return;
        }

        SlotMath.SpinResult result = SlotMath.roll(stakeMinor);
        if (SlotLuck.current().active()) {
            player.sendMessage("§c[テスト運] " + SlotLuck.current().shortLabel());
        }
        long extraMinor =
                SlotMath.winProfitTransferMinor(result.profitMultiplier(), stakeMinor);
        SlotPendingPayoutStore.PendingSpinRecord spinRecord =
                new SlotPendingPayoutStore.PendingSpinRecord(
                        holdOp.value(),
                        player.getUniqueId(),
                        stakeMinor,
                        result.profitMultiplier(),
                        result.coinWin(),
                        extraMinor,
                        false,
                        false,
                        System.currentTimeMillis());
        if (!store.putSpin(spinRecord)) {
            releaseQuiet(eco, holdOp, "slot-rel-savefail-" + holdOp.value());
            dailyWagers.refund(wager);
            player.sendMessage("スロット開始失敗: 状態保存に失敗しました");
            onFail.run();
            return;
        }
        dailyWagers.attach(wager, holdOp.value());

        PendingSpin pending =
                new PendingSpin(
                        player.getUniqueId(),
                        stakeMinor,
                        holdOp,
                        result,
                        eco,
                        skipSettleFx,
                        spinRecord);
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
    }

    /** Called when reel animation completes or GUI closes. Idempotent. */
    public void settle(UUID playerId) {
        PendingSpin pending = pendingByPlayer.get(playerId);
        if (pending == null || pending.settled) {
            return;
        }
        pending.settled = true;
        pendingByPlayer.remove(playerId);
        dailyWagers.commit(pending.hold.value());
        SlotPendingPayoutStore.PendingSpinRecord settlingRecord = pending.record.withSettling();
        if (!store.putSpin(settlingRecord)) {
            pendingSpinPersist.put(settlingRecord.operationId(), settlingRecord);
        }

        Player player = Bukkit.getPlayer(playerId);
        ActiveEconomy eco = pending.eco;
        long payoutMinor =
                SlotMath.cashPayoutMinor(pending.result.profitMultiplier(), pending.stakeMinor);
        long extraMinor =
                SlotMath.winProfitTransferMinor(pending.result.profitMultiplier(), pending.stakeMinor);
        boolean coinWin = pending.result.coinWin();

        final boolean[] releaseSucceeded = new boolean[1];
        final long extraPayFinal = extraMinor;
        CompletableFuture<Void> chain;
        if (coinWin) {
            chain =
                    requireOk(
                                    eco.currency.releaseHoldAsync(
                                            new CurrencyService.ReleaseRequest(
                                                    new IdempotencyKey(
                                                            "slot-rel-" + pending.hold.value()),
                                                    pending.hold,
                                                    eco.ctx)),
                                    "slot-release")
                            .thenApply(
                                    ignored -> {
                                        releaseSucceeded[0] = true;
                                        SlotPendingPayoutStore.PendingSpinRecord settled =
                                                settlingRecord.withHoldSettled();
                                        if (store.putSpin(settled)) {
                                            pendingSpinPersist.remove(settled.operationId());
                                        } else {
                                            pendingSpinPersist.put(settled.operationId(), settled);
                                        }
                                        return null;
                                    });
            if (extraMinor > 0L) {
                long extraPay = extraMinor;
                String payoutIdem = payoutIdemKey(playerId, pending.hold);
                SlotPendingPayoutStore.PendingPayout payoutRecord =
                        new SlotPendingPayoutStore.PendingPayout(
                                payoutIdem,
                                playerId,
                                pending.hold.value(),
                                extraPay,
                                System.currentTimeMillis());
                chain =
                        chain.thenCompose(
                                ignored -> {
                                    if (!store.transitionSpinToPayout(
                                            pending.hold.value(), payoutRecord)) {
                                        plugin.getLogger()
                                                .severe(
                                                        "slot-pending.yml save failed for payout "
                                                                + payoutIdem);
                                        pendingPayoutPersist.put(payoutIdem, payoutRecord);
                                        return CompletableFuture.failedFuture(
                                                new IllegalStateException(
                                                        "slot-pending.yml save failed for payout "
                                                                + payoutIdem));
                                    }
                                    pendingSpinPersist.remove(pending.hold.value());
                                    pendingPayoutPersist.remove(payoutIdem);
                                    return requireOk(
                                                    eco.currency.transferAsync(
                                                            new CurrencyService.TransferRequest(
                                                                    new IdempotencyKey(payoutIdem),
                                                                    new PlayerId(treasury.toString()),
                                                                    new PlayerId(playerId.toString()),
                                                                    Money.ofMinor(currencyId, extraPay),
                                                                    eco.ctx,
                                                                    "slot_win")),
                                                    "slot-win-transfer")
                                            .thenRun(() -> store.removePayout(payoutIdem));
                                });
            } else {
                chain = chain.thenRun(() -> store.removeSpin(pending.hold.value()));
            }
        } else {
            chain =
                    requireOk(
                                    eco.currency.captureHoldAsync(
                                            new CurrencyService.CaptureRequest(
                                                    new IdempotencyKey("slot-cap-" + pending.hold.value()),
                                                    pending.hold,
                                                    eco.ctx)),
                                    "slot-capture")
                            .thenRun(() -> store.removeSpin(pending.hold.value()));
        }

        final long profitMsg = payoutMinor;
        final long stakeMsg = pending.stakeMinor;
        final SlotMath.SpinResult resultMsg = pending.result;
        final boolean skipFx = pending.skipSettleFx;
        chain.whenComplete(
                (ok, settleErr) ->
                        Bukkit.getScheduler()
                                .runTask(
                                        plugin,
                                        () -> {
                                            if (settleErr != null) {
                                                plugin.getLogger()
                                                        .warning(
                                                                "slot settle failed (persisted for retry) player="
                                                                        + playerId
                                                                        + " "
                                                                        + settleErr.getMessage());
                                                if (coinWin && releaseSucceeded[0] && extraPayFinal > 0L) {
                                                    retryWinTransfer(
                                                            eco,
                                                            playerId,
                                                            pending.hold,
                                                            extraPayFinal);
                                                    if (player != null) {
                                                        player.sendMessage(
                                                                "スロット配当の送金を自動再試行します…");
                                                    }
                                                } else {
                                                    retryHold(eco, pending.hold, coinWin, extraPayFinal, playerId);
                                                    if (player != null) {
                                                        player.sendMessage(
                                                                "スロット精算エラー。賭け金の仮押さえを自動再処理します");
                                                    }
                                                }
                                                return;
                                            }
                                            grantTicketBonuses(playerId, player, resultMsg);
                                            String name =
                                                    player != null
                                                            ? player.getName()
                                                            : Bukkit.getOfflinePlayer(playerId).getName();
                                            SlotAnnounce.afterSettle(
                                                    plugin,
                                                    name == null ? playerId.toString() : name,
                                                    resultMsg,
                                                    stakeMsg,
                                                    profitMsg,
                                                    scale);
                                            if (player == null) {
                                                return;
                                            }
                                            if (coinWin) {
                                                player.sendMessage(
                                                        "§a当たり! "
                                                                + resultMsg.displayLine()
                                                                + "  ×"
                                                                + resultMsg.profitMultiplier()
                                                                + "  受け取り "
                                                                + BlackjackMath.formatMinor(profitMsg, scale)
                                                                + "（賭け金込み）");
                                            } else {
                                                player.sendMessage(
                                                        "§7はずれ  "
                                                                + resultMsg.displayLine()
                                                                + "  賭け金 "
                                                                + BlackjackMath.formatMinor(
                                                                        stakeMsg, scale)
                                                                + " 没収");
                                            }
                                            if (resultMsg.hasTicketBonus()) {
                                                StringBuilder extras = new StringBuilder("§eおまけ");
                                                for (GachaTicketItems.Rarity rarity :
                                                        resultMsg.ticketBonuses()) {
                                                    extras.append(' ')
                                                            .append(GachaJaNames.ticketRarity(rarity))
                                                            .append('×')
                                                            .append(SlotMath.TICKET_PAYOUT);
                                                }
                                                player.sendMessage(extras.toString());
                                            }
                                            if (!skipFx) {
                                                if (coinWin) {
                                                    SlotFx.win(
                                                            plugin, player, player.getLocation(), resultMsg);
                                                }
                                                if (resultMsg.hasTicketBonus()) {
                                                    SlotFx.ticketBonus(
                                                            plugin, player, player.getLocation(), resultMsg);
                                                }
                                            }
                                        }));
    }

    private void grantTicketBonuses(UUID playerId, Player player, SlotMath.SpinResult result) {
        if (pullService == null || !result.hasTicketBonus()) {
            return;
        }
        for (GachaTicketItems.Rarity rarity : result.ticketBonuses()) {
            if (player != null && player.isOnline()) {
                pullService.deliverTicket(
                        player, rarity, SlotMath.TICKET_PAYOUT, !SlotMath.ultimateOrAbove(rarity));
            } else {
                pullService
                        .pending()
                        .enqueue(playerId, GachaTicketItems.create(rarity, SlotMath.TICKET_PAYOUT));
                LifeNotes.ticket(playerId, player == null ? "" : player.getName(), rarity);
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
        if (holdRecovery != null) {
            holdRecovery.scanPlayerAsync(player.getUniqueId());
        }
    }

    void retryPendingSpinsAndPayouts() {
        if (store.allSpins().isEmpty()
                && store.allPayouts().isEmpty()
                && pendingSpinPersist.isEmpty()
                && pendingPayoutPersist.isEmpty()) {
            return;
        }
        ActiveEconomy eco = economy();
        if (eco == null) {
            return;
        }
        retryPendingSpinsAndPayouts(eco.currency, eco.ctx);
    }

    CompletableFuture<Integer> retryPendingSpinsAndPayouts(
            CurrencyService currency, ControlContext ctx) {
        if (currency == null || ctx == null) {
            return CompletableFuture.completedFuture(0);
        }
        for (Map.Entry<String, SlotPendingPayoutStore.PendingSpinRecord> entry :
                List.copyOf(pendingSpinPersist.entrySet())) {
            if (store.putSpin(entry.getValue())) {
                pendingSpinPersist.remove(entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<String, SlotPendingPayoutStore.PendingPayout> entry :
                List.copyOf(pendingPayoutPersist.entrySet())) {
            SlotPendingPayoutStore.PendingPayout buffered = entry.getValue();
            if (store.transitionSpinToPayout(buffered.holdOperationId(), buffered)) {
                pendingPayoutPersist.remove(entry.getKey(), buffered);
                pendingSpinPersist.remove(buffered.holdOperationId());
            }
        }
        ActiveEconomy eco = new ActiveEconomy(currency, ctx);
        List<CompletableFuture<Boolean>> futures = new ArrayList<>();
        for (SlotPendingPayoutStore.PendingSpinRecord spin : store.allSpins()) {
            if (isLiveHold(spin.operationId())
                    || hasPendingPayoutPersist(spin.operationId())) {
                continue;
            }
            futures.add(recoverSpinRecord(eco, spin));
        }
        for (SlotPendingPayoutStore.PendingPayout payout : store.allPayouts()) {
            futures.add(attemptPayout(eco, payout));
        }
        if (futures.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(
                        ignored -> {
                            int ok = 0;
                            for (CompletableFuture<Boolean> f : futures) {
                                if (Boolean.TRUE.equals(f.join())) {
                                    ok++;
                                }
                            }
                            return ok;
                        });
    }

    private boolean hasPendingPayoutPersist(String opId) {
        for (SlotPendingPayoutStore.PendingPayout payout : pendingPayoutPersist.values()) {
            if (opId.equals(payout.holdOperationId())) {
                return true;
            }
        }
        return false;
    }

    private boolean isLiveHold(String opId) {
        for (PendingSpin spin : pendingByPlayer.values()) {
            if (spin.hold.value().equals(opId)) {
                return true;
            }
        }
        return false;
    }

    private CompletableFuture<Boolean> recoverSpinRecord(
            ActiveEconomy eco, SlotPendingPayoutStore.PendingSpinRecord spin) {
        if (!spinRecoveryInFlight.add(spin.operationId())) {
            return CompletableFuture.completedFuture(false);
        }
        OperationId opId = new OperationId(spin.operationId());
        if (!spin.settling()) {
            // Crashed before settle(): safely release stake and void wager.
            return eco.currency
                    .releaseHoldAsync(
                            new CurrencyService.ReleaseRequest(
                                    new IdempotencyKey("slot-orphan-rel-" + spin.operationId()),
                                    opId,
                                    eco.ctx))
                    .handle(
                            (res, err) -> {
                                spinRecoveryInFlight.remove(spin.operationId());
                                if (err == null
                                        && res != null
                                        && (res.errorCode() == FuguErrorCode.OK
                                                || res.errorCode() == FuguErrorCode.NOT_FOUND)) {
                                    store.removeSpin(spin.operationId());
                                    dailyWagers.voidHold(spin.operationId());
                                    return true;
                                }
                                return false;
                            });
        }
        if (spin.coinWin()) {
            CompletableFuture<Boolean> relFuture =
                    spin.holdSettled()
                            ? CompletableFuture.completedFuture(true)
                            : eco.currency
                                    .releaseHoldAsync(
                                            new CurrencyService.ReleaseRequest(
                                                    new IdempotencyKey(
                                                            "slot-rel-" + spin.operationId()),
                                                    opId,
                                                    eco.ctx))
                                    .handle(
                                            (res, err) ->
                                                    err == null
                                                            && res != null
                                                            && res.errorCode() == FuguErrorCode.OK);
            return relFuture.thenCompose(
                    relOk -> {
                        if (!relOk) {
                            spinRecoveryInFlight.remove(spin.operationId());
                            return CompletableFuture.completedFuture(false);
                        }
                        if (spin.extraMinor() > 0L) {
                            String idem = payoutIdemKey(spin.playerId(), opId);
                            SlotPendingPayoutStore.PendingPayout payout =
                                    new SlotPendingPayoutStore.PendingPayout(
                                            idem,
                                            spin.playerId(),
                                            spin.operationId(),
                                            spin.extraMinor(),
                                            System.currentTimeMillis());
                            if (!store.transitionSpinToPayout(spin.operationId(), payout)) {
                                plugin.getLogger()
                                        .severe("slot-pending.yml save failed for payout " + idem);
                                SlotPendingPayoutStore.PendingSpinRecord settled =
                                        spin.withHoldSettled();
                                if (!store.putSpin(settled)) {
                                    pendingSpinPersist.put(spin.operationId(), settled);
                                }
                                pendingPayoutPersist.put(idem, payout);
                                spinRecoveryInFlight.remove(spin.operationId());
                                return CompletableFuture.completedFuture(false);
                            }
                            pendingSpinPersist.remove(spin.operationId());
                            pendingPayoutPersist.remove(idem);
                            spinRecoveryInFlight.remove(spin.operationId());
                            return attemptPayout(eco, payout);
                        }
                        store.removeSpin(spin.operationId());
                        pendingSpinPersist.remove(spin.operationId());
                        spinRecoveryInFlight.remove(spin.operationId());
                        return CompletableFuture.completedFuture(true);
                    });
        }
        return eco.currency
                .captureHoldAsync(
                        new CurrencyService.CaptureRequest(
                                new IdempotencyKey("slot-cap-" + spin.operationId()),
                                opId,
                                eco.ctx))
                .handle(
                        (res, err) -> {
                            spinRecoveryInFlight.remove(spin.operationId());
                            if (err == null
                                    && res != null
                                    && res.errorCode() == FuguErrorCode.OK) {
                                store.removeSpin(spin.operationId());
                                return true;
                            }
                            return false;
                        });
    }

    /** Durable unlimited-retry win transfer using the exact same idempotency key (P-008). */
    void retryWinTransfer(ActiveEconomy eco, UUID playerId, OperationId holdOp, long extraPay) {
        if (extraPay <= 0L) {
            return;
        }
        String idem = payoutIdemKey(playerId, holdOp);
        SlotPendingPayoutStore.PendingPayout payout =
                new SlotPendingPayoutStore.PendingPayout(
                        idem, playerId, holdOp.value(), extraPay, System.currentTimeMillis());
        if (!store.transitionSpinToPayout(holdOp.value(), payout)) {
            plugin.getLogger().severe("slot-pending.yml save failed for payout " + idem);
            pendingPayoutPersist.put(idem, payout);
            return;
        }
        pendingSpinPersist.remove(holdOp.value());
        pendingPayoutPersist.remove(idem);
        attemptPayout(eco, payout);
    }

    private CompletableFuture<Boolean> attemptPayout(
            ActiveEconomy eco, SlotPendingPayoutStore.PendingPayout payout) {
        if (payout == null || payout.amountMinor() <= 0L) {
            return CompletableFuture.completedFuture(true);
        }
        if (!payoutInFlight.add(payout.idempotencyKey())) {
            return CompletableFuture.completedFuture(false);
        }
        try {
            return eco.currency
                    .transferAsync(
                            new CurrencyService.TransferRequest(
                                    new IdempotencyKey(payout.idempotencyKey()),
                                    new PlayerId(treasury.toString()),
                                    new PlayerId(payout.playerId().toString()),
                                    Money.ofMinor(currencyId, payout.amountMinor()),
                                    eco.ctx,
                                    "slot_win"))
                    .handle(
                            (res, err) -> {
                                payoutInFlight.remove(payout.idempotencyKey());
                                if (err == null
                                        && res != null
                                        && res.errorCode() == FuguErrorCode.OK) {
                                    store.removePayout(payout.idempotencyKey());
                                    plugin.getLogger()
                                            .info(
                                                    "slot win transfer succeeded key="
                                                            + payout.idempotencyKey()
                                                            + " replay="
                                                            + res.replay());
                                    return true;
                                }
                                String detail =
                                        err != null
                                                ? err.getMessage()
                                                : (res == null ? "null" : res.errorCode().name());
                                plugin.getLogger()
                                        .warning(
                                                "slot win transfer failed (persisted for retry) key="
                                                        + payout.idempotencyKey()
                                                        + " "
                                                        + detail);
                                return false;
                            });
        } catch (RuntimeException ex) {
            payoutInFlight.remove(payout.idempotencyKey());
            plugin.getLogger()
                    .warning(
                            "slot win transfer threw (persisted for retry) key="
                                    + payout.idempotencyKey()
                                    + " "
                                    + ex.getMessage());
            return CompletableFuture.completedFuture(false);
        }
    }

    private void retryHold(
            ActiveEconomy eco, OperationId holdOp, boolean release, long extraPay, UUID playerId) {
        requireOk(
                        release
                                ? eco.currency.releaseHoldAsync(
                                        new CurrencyService.ReleaseRequest(
                                                new IdempotencyKey("slot-rel-" + holdOp.value()),
                                                holdOp,
                                                eco.ctx))
                                : eco.currency.captureHoldAsync(
                                        new CurrencyService.CaptureRequest(
                                                new IdempotencyKey("slot-cap-" + holdOp.value()),
                                                holdOp,
                                                eco.ctx)),
                        release ? "slot-release-retry" : "slot-capture-retry")
                .whenComplete(
                        (ok, err) -> {
                            if (err != null) {
                                plugin.getLogger()
                                        .warning(
                                                "slot hold retry failed (persisted for retry) "
                                                        + holdOp.value()
                                                        + " "
                                                        + err.getMessage());
                                return;
                            }
                            if (release && extraPay > 0L) {
                                retryWinTransfer(eco, playerId, holdOp, extraPay);
                            } else {
                                store.removeSpin(holdOp.value());
                            }
                        });
    }

    private void releaseQuiet(ActiveEconomy eco, OperationId holdOp, String key) {
        eco.currency.releaseHoldAsync(
                new CurrencyService.ReleaseRequest(new IdempotencyKey(key), holdOp, eco.ctx));
    }

    static String payoutIdemKey(UUID playerId, OperationId holdOp) {
        return "slot-win-" + playerId + "-" + holdOp.value();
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

    record ActiveEconomy(CurrencyService currency, ControlContext ctx) {}

    private static final class PendingSpin {
        final UUID playerId;
        final long stakeMinor;
        final OperationId hold;
        final SlotMath.SpinResult result;
        final ActiveEconomy eco;
        final boolean skipSettleFx;
        final SlotPendingPayoutStore.PendingSpinRecord record;
        boolean settled;

        PendingSpin(
                UUID playerId,
                long stakeMinor,
                OperationId hold,
                SlotMath.SpinResult result,
                ActiveEconomy eco,
                boolean skipSettleFx,
                SlotPendingPayoutStore.PendingSpinRecord record) {
            this.playerId = playerId;
            this.stakeMinor = stakeMinor;
            this.hold = hold;
            this.result = result;
            this.eco = eco;
            this.skipSettleFx = skipSettleFx;
            this.record = record;
        }
    }
}
