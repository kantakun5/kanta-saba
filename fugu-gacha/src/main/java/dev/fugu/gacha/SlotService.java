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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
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

    public boolean isSpinning(java.util.UUID playerId) {
        return pendingByPlayer.containsKey(playerId);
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
            settle(playerId);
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

        String idem = "slot-" + player.getUniqueId() + "-" + System.currentTimeMillis();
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
        if (pendingByPlayer.containsKey(player.getUniqueId())) {
            releaseQuiet(eco, hold.operationId().get(), "slot-rel-dup-" + hold.operationId().get().value());
            dailyWagers.refund(wager);
            player.sendMessage("スロット開始失敗: セッション競合");
            onFail.run();
            return;
        }
        dailyWagers.attach(wager, hold.operationId().get().value());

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

        Player player = Bukkit.getPlayer(playerId);
        ActiveEconomy eco = pending.eco;
        long payoutMinor =
                SlotMath.cashPayoutMinor(pending.result.profitMultiplier(), pending.stakeMinor);
        long extraMinor =
                SlotMath.winProfitTransferMinor(pending.result.profitMultiplier(), pending.stakeMinor);
        boolean coinWin = pending.result.coinWin();

        CompletableFuture<Void> chain;
        if (coinWin) {
            chain =
                    requireOk(
                            eco.currency.releaseHoldAsync(
                                    new CurrencyService.ReleaseRequest(
                                            new IdempotencyKey("slot-rel-" + pending.hold.value()),
                                            pending.hold,
                                            eco.ctx)),
                            "slot-release");
            if (extraMinor > 0L) {
                long extraPay = extraMinor;
                chain =
                        chain.thenCompose(
                                ignored ->
                                        requireOk(
                                                eco.currency.transferAsync(
                                                        new CurrencyService.TransferRequest(
                                                                new IdempotencyKey(
                                                                        "slot-win-"
                                                                                + playerId
                                                                                + "-"
                                                                                + pending.hold.value()),
                                                                new PlayerId(treasury.toString()),
                                                                new PlayerId(playerId.toString()),
                                                                Money.ofMinor(currencyId, extraPay),
                                                                eco.ctx,
                                                                "slot_win")),
                                                "slot-win-transfer"));
            }
        } else {
            chain =
                    requireOk(
                            eco.currency.captureHoldAsync(
                                    new CurrencyService.CaptureRequest(
                                            new IdempotencyKey("slot-cap-" + pending.hold.value()),
                                            pending.hold,
                                            eco.ctx)),
                            "slot-capture");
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
                                                                "slot settle failed player="
                                                                        + playerId
                                                                        + " "
                                                                        + settleErr.getMessage());
                                                retryHold(eco, pending.hold, coinWin);
                                                if (player != null) {
                                                    player.sendMessage(
                                                            "スロット精算エラー。賭け金の仮押さえを再処理します");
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
        if (pendingByPlayer.containsKey(player.getUniqueId())) {
            return;
        }
        ActiveEconomy eco = economy();
        if (eco == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        plugin.getServer()
                .getScheduler()
                .runTaskAsynchronously(
                        plugin,
                        () -> {
                            List<CurrencyService.OpenHold> orphans = new ArrayList<>();
                            try {
                                for (CurrencyService.OpenHold hold :
                                        eco.currency.listOpenHolds(
                                                new PlayerId(playerId.toString()), eco.ctx)) {
                                    if (HOLD_REASON.equals(hold.reason())) {
                                        orphans.add(hold);
                                    }
                                }
                            } catch (RuntimeException ex) {
                                plugin.getLogger()
                                        .warning("slot orphan scan failed: " + ex.getMessage());
                                return;
                            }
                            if (orphans.isEmpty()) {
                                return;
                            }
                            Bukkit.getScheduler()
                                    .runTask(
                                            plugin,
                                            () -> releaseOrphans(player, eco, orphans));
                        });
    }

    private void releaseOrphans(Player player, ActiveEconomy eco, List<CurrencyService.OpenHold> orphans) {
        if (pendingByPlayer.containsKey(player.getUniqueId())) {
            return;
        }
        for (CurrencyService.OpenHold hold : orphans) {
            requireOk(
                            eco.currency.releaseHoldAsync(
                                    new CurrencyService.ReleaseRequest(
                                            new IdempotencyKey("slot-orphan-rel-" + hold.operationId().value()),
                                            hold.operationId(),
                                            eco.ctx)),
                            "slot-orphan-release")
                    .whenComplete(
                            (ok, err) ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () -> {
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
                                                                                + player.getUniqueId()
                                                                                + " amount="
                                                                                + hold.amount().amountMinor());
                                                        dailyWagers.voidHold(hold.operationId().value());
                                                        if (player.isOnline()) {
                                                            player.sendMessage(
                                                                    "§eスロットの未精算の賭け金 "
                                                                            + BlackjackMath.formatMinor(
                                                                                    hold.amount().amountMinor(),
                                                                                    scale)
                                                                            + " を返した");
                                                        }
                                                    }));
        }
    }

    private void retryHold(ActiveEconomy eco, OperationId holdOp, boolean release) {
        requireOk(
                        release
                                ? eco.currency.releaseHoldAsync(
                                        new CurrencyService.ReleaseRequest(
                                                new IdempotencyKey("slot-rel-retry-" + holdOp.value()),
                                                holdOp,
                                                eco.ctx))
                                : eco.currency.captureHoldAsync(
                                        new CurrencyService.CaptureRequest(
                                                new IdempotencyKey("slot-cap-retry-" + holdOp.value()),
                                                holdOp,
                                                eco.ctx)),
                        release ? "slot-release-retry" : "slot-capture-retry")
                .whenComplete(
                        (ok, err) -> {
                            if (err != null) {
                                plugin.getLogger()
                                        .warning("slot hold retry failed " + holdOp.value() + " " + err.getMessage());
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
