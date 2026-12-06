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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Thin PvP coinflip: challenge → accept → dual hold → RNG → capture loser / release winner stake.
 * Fee 0% (D-050). Not a full casino_wager_status FSM.
 */
public final class CoinflipService {
    static final String HOLD_REASON = "coinflip";
    static final String HOLD_REASON_SOLO = "coinflip_solo";
    static final int SOLO_PAYOUT_BPS = 196; // 1.96x total return = 98% RTP
    private final JavaPlugin plugin;
    private final CasinoWagerGate dailyWagers;
    private final CurrencyId currencyId;
    private final UUID treasury;
    private final int scale;
    private final Map<UUID, Pending> pendingByTarget = new ConcurrentHashMap<>();
    private final Map<UUID, CasinoWireCodec.CoinflipView> soloViews = new ConcurrentHashMap<>();
    private final Map<UUID, PendingSolo> pendingSoloByPlayer = new ConcurrentHashMap<>();
    private final PurchaseGuard activeMatches = new PurchaseGuard();
    private final Set<UUID> orphanScanInFlight = ConcurrentHashMap.newKeySet();
    private final List<CompletableFuture<Settle>> inFlightMatches =
            Collections.synchronizedList(new ArrayList<>());
    private final Set<CompletableFuture<Void>> inFlightSoloSettlements = ConcurrentHashMap.newKeySet();
    private volatile CasinoStatsStore statsStore;
    private volatile CasinoEventSink eventSink = CasinoEventSink.NOOP;

    public CoinflipService(JavaPlugin plugin, CasinoWagerGate dailyWagers) {
        this.plugin = plugin;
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

    public int scale() {
        return scale;
    }

    public static long soloTotalPayoutMinor(long stakeMinor) {
        if (stakeMinor <= 0L) {
            return 0L;
        }
        return Math.floorDiv(Math.multiplyExact(stakeMinor, SOLO_PAYOUT_BPS), 100L);
    }

    public static long soloProfitMinor(long stakeMinor) {
        return Math.max(0L, soloTotalPayoutMinor(stakeMinor) - stakeMinor);
    }

    public CasinoWireCodec.CoinflipView companionView(UUID playerId) {
        if (playerId == null) {
            return CasinoWireCodec.CoinflipView.IDLE;
        }
        CasinoWireCodec.CoinflipView base = soloViews.getOrDefault(playerId, CasinoWireCodec.CoinflipView.IDLE);
        Optional<Incoming> inc = incoming(playerId);
        String incName = inc.map(Incoming::challengerName).orElse("");
        long incMinor = 0L;
        Pending p = pendingByTarget.get(playerId);
        if (p != null && !p.expired()) {
            incMinor = p.amountMinor;
        }
        return new CasinoWireCodec.CoinflipView(
                base.phase(), base.chosenSide(), base.resultSide(), base.stakeMinor(), incName, incMinor);
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("coinflip-enabled", true);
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
        pendingByTarget.clear();
        List<CompletableFuture<Settle>> snapshot;
        synchronized (inFlightMatches) {
            snapshot = List.copyOf(inFlightMatches);
        }
        for (CompletableFuture<Settle> future : snapshot) {
            try {
                future.get(3L, TimeUnit.SECONDS);
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING, "coinflip shutdown await match failed", ex);
            }
        }
        for (UUID pid : List.copyOf(pendingSoloByPlayer.keySet())) {
            PendingSolo ps = pendingSoloByPlayer.get(pid);
            if (ps != null) {
                settleSolo(ps);
            }
        }
        for (CompletableFuture<Void> f : List.copyOf(inFlightSoloSettlements)) {
            try {
                f.get(3L, TimeUnit.SECONDS);
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING, "coinflip solo shutdown await failed", ex);
            }
        }
    }

    public void onQuit(Player player) {
        if (player == null) {
            return;
        }
        PendingSolo ps = pendingSoloByPlayer.get(player.getUniqueId());
        if (ps != null) {
            settleSolo(ps);
        }
    }

    /** Solo vs House coinflip (HEADS=0 / TAILS=1, 1.96x payout = 98% RTP). */
    public void playSolo(Player player, boolean chooseHeads, long stakeMinor) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!enabled()) {
            player.sendMessage("コイントスは無効です");
            eventSink.onStateChanged(player.getUniqueId(), "コイントスは無効です");
            return;
        }
        UUID playerId = player.getUniqueId();
        long min = Math.max(100L, plugin.getConfig().getLong("coinflip-min-stake-minor", 10_000L));
        long max = plugin.getConfig().getLong("coinflip-max-stake-minor", 1_000_000L);
        if (stakeMinor < min) {
            String m = "最低賭け金は " + BlackjackMath.formatMinor(min, scale) + " コインです";
            player.sendMessage(m);
            eventSink.onStateChanged(playerId, m);
            return;
        }
        if (stakeMinor > max) {
            String m = formatMaxStakeError(max, scale);
            player.sendMessage(m);
            eventSink.onStateChanged(playerId, m);
            return;
        }
        if (!activeMatches.enter(playerId)) {
            String m = "コイントス処理中です — 少し待ってください";
            player.sendMessage(m);
            eventSink.onStateChanged(playerId, m);
            return;
        }
        CasinoWagerGate.Attempt wager = null;
        boolean handedOff = false;
        try {
            RegisteredServiceProvider<CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> ctrlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (curRsp == null || ctrlRsp == null) {
                player.sendMessage("FuguCore が利用できません");
                return;
            }
            ControlPlaneService.StatusResult status = ctrlRsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                player.sendMessage("経済が有効ではありません");
                return;
            }
            CurrencyService currency = curRsp.getProvider();
            ControlContext ctx = status.adoptedContext().get();
            wager = dailyWagers.begin(playerId, stakeMinor);
            if (!wager.accepted()) {
                player.sendMessage(wager.message());
                eventSink.onStateChanged(playerId, wager.message());
                return;
            }
            final CasinoWagerGate.Attempt reservedWager = wager;
            final int chosenSide = chooseHeads ? 0 : 1;
            String idem = "cf-solo-" + playerId + "-" + UUID.randomUUID();
            currency.holdFundsAsync(
                            new CurrencyService.HoldRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    new PlayerId(treasury.toString()),
                                    Money.ofMinor(currencyId, stakeMinor),
                                    ctx,
                                    HOLD_REASON_SOLO,
                                    Optional.empty()))
                    .whenComplete(
                            (hold, err) -> {
                                boolean scheduled =
                                        runOnMain(
                                                () ->
                                                        afterSoloHold(
                                                                player,
                                                                currency,
                                                                ctx,
                                                                chosenSide,
                                                                stakeMinor,
                                                                hold,
                                                                err,
                                                                reservedWager));
                                if (!scheduled) {
                                    activeMatches.leave(playerId);
                                    dailyWagers.refund(reservedWager);
                                    if (err == null && isResultOk(hold) && hold.operationId().isPresent()) {
                                        OperationId op = hold.operationId().get();
                                        currency.releaseHoldAsync(
                                                        new CurrencyService.ReleaseRequest(
                                                                new IdempotencyKey("cf-solo-abort-" + op.value()),
                                                                op,
                                                                ctx))
                                                .exceptionally(ex -> null);
                                    }
                                }
                            });
            handedOff = true;
        } catch (RuntimeException ex) {
            if (wager != null) {
                dailyWagers.refund(wager);
            }
            plugin.getLogger().log(Level.WARNING, "coinflip solo failed", ex);
        } finally {
            if (!handedOff) {
                activeMatches.leave(playerId);
            }
        }
    }

    private void afterSoloHold(
            Player player,
            CurrencyService currency,
            ControlContext ctx,
            int chosenSide,
            long stakeMinor,
            CurrencyService.PostingResult hold,
            Throwable err,
            CasinoWagerGate.Attempt wager) {
        UUID playerId = player.getUniqueId();
        if (err != null || !isResultOk(hold) || hold.operationId().isEmpty()) {
            dailyWagers.refund(wager);
            activeMatches.leave(playerId);
            if (player.isOnline()) {
                player.sendMessage("§c残高不足または仮押さえに失敗しました");
                eventSink.onStateChanged(playerId, "残高不足または仮押さえ失敗");
            }
            return;
        }
        OperationId holdOp = hold.operationId().get();
        if (!plugin.isEnabled() || !player.isOnline()) {
            dailyWagers.refund(wager);
            activeMatches.leave(playerId);
            currency.releaseHoldAsync(
                            new CurrencyService.ReleaseRequest(
                                    new IdempotencyKey("cf-solo-abort-" + holdOp.value()),
                                    holdOp,
                                    ctx))
                    .exceptionally(ex -> null);
            return;
        }
        dailyWagers.attach(wager, holdOp.value());
        int resultSide = CoinflipMath.challengerWins() ? 0 : 1;
        PendingSolo pending =
                new PendingSolo(playerId, currency, ctx, holdOp, chosenSide, resultSide, stakeMinor);
        pendingSoloByPlayer.put(playerId, pending);
        soloViews.put(
                playerId,
                new CasinoWireCodec.CoinflipView("FLIPPING", chosenSide, resultSide, stakeMinor, "", 0L));
        player.playSound(player.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, 1.3f);
        eventSink.onStateChanged(playerId, "🪙 コイン回転中… (" + (chosenSide == 0 ? "表" : "裏") + ")");
        try {
            pending.task =
                    plugin.getServer()
                            .getScheduler()
                            .runTaskLater(plugin, () -> settleSolo(pending), 18L);
        } catch (RuntimeException ex) {
            settleSolo(pending);
        }
    }

    private void settleSolo(PendingSolo pending) {
        synchronized (pending) {
            if (pending.settled) {
                return;
            }
            pending.settled = true;
            if (pending.task != null) {
                pending.task.cancel();
            }
        }
        UUID playerId = pending.playerId;
        pendingSoloByPlayer.remove(playerId, pending);
        dailyWagers.commit(pending.holdOp.value());
        boolean win = pending.chosenSide == pending.resultSide;
        long totalPayout = win ? soloTotalPayoutMinor(pending.stakeMinor) : 0L;
        long profit = win ? soloProfitMinor(pending.stakeMinor) : 0L;
        soloViews.put(
                playerId,
                new CasinoWireCodec.CoinflipView(
                        "RESULT", pending.chosenSide, pending.resultSide, pending.stakeMinor, "", 0L));
        CompletableFuture<Void> chain;
        try {
            if (win) {
                chain =
                        pending.currency.releaseHoldAsync(
                                        new CurrencyService.ReleaseRequest(
                                                new IdempotencyKey("cf-solo-rel-" + pending.holdOp.value()),
                                                pending.holdOp,
                                                pending.ctx))
                                .thenCompose(
                                        rel -> {
                                            if (!isResultOk(rel)) {
                                                return CompletableFuture.failedFuture(
                                                        new IllegalStateException("cf-solo-release failed"));
                                            }
                                            if (profit <= 0L) {
                                                return CompletableFuture.completedFuture(null);
                                            }
                                            return pending.currency.transferAsync(
                                                            new CurrencyService.TransferRequest(
                                                                    new IdempotencyKey("cf-solo-win-" + pending.holdOp.value()),
                                                                    new PlayerId(treasury.toString()),
                                                                    new PlayerId(playerId.toString()),
                                                                    Money.ofMinor(currencyId, profit),
                                                                    pending.ctx,
                                                                    "coinflip_solo_win"))
                                                    .thenAccept(
                                                            tr -> {
                                                                if (!isResultOk(tr)) {
                                                                    throw new IllegalStateException("cf-solo-win transfer failed");
                                                                }
                                                            });
                                        });
            } else {
                chain =
                        pending.currency.captureHoldAsync(
                                        new CurrencyService.CaptureRequest(
                                                new IdempotencyKey("cf-solo-cap-" + pending.holdOp.value()),
                                                pending.holdOp,
                                                pending.ctx))
                                .thenAccept(
                                        cap -> {
                                            if (!isResultOk(cap)) {
                                                throw new IllegalStateException("cf-solo-capture failed");
                                            }
                                        });
            }
        } catch (RuntimeException ex) {
            activeMatches.leave(playerId);
            plugin.getLogger().log(Level.SEVERE, "coinflip solo chain start failed player=" + playerId, ex);
            return;
        }
        final CompletableFuture<Void> tracked = chain;
        inFlightSoloSettlements.add(tracked);
        tracked.whenComplete(
                (ok, err) -> {
                    inFlightSoloSettlements.remove(tracked);
                    activeMatches.leave(playerId);
                    int streakNow = 0;
                    if (err == null && statsStore != null) {
                        var upd = statsStore.recordRound(playerId, pending.stakeMinor, totalPayout, false);
                        streakNow = upd.stats().currentStreak();
                    } else if (err != null) {
                        plugin.getLogger().log(Level.SEVERE, "coinflip solo settle failed player=" + playerId, err);
                    }
                    final int finalStreak = streakNow;
                    runOnMain(
                            () -> {
                                Player online = Bukkit.getPlayer(playerId);
                                String sideStr = pending.resultSide == 0 ? "表 (GOLD)" : "裏 (CYAN)";
                                CasinoJuice.Tier tier = win ? CasinoJuice.Tier.WIN : CasinoJuice.Tier.LOSS;
                                String title = win ? "🪙 WIN! " + sideStr : "🪙 LOSE… " + sideStr;
                                String sub =
                                        win
                                                ? "+" + BlackjackMath.formatMinor(totalPayout, scale) + " コイン (1.96x)"
                                                : "-" + BlackjackMath.formatMinor(pending.stakeMinor, scale) + " コイン";
                                if (online != null && online.isOnline()) {
                                    if (err != null) {
                                        online.sendMessage("§cコイントス精算エラーが発生しました");
                                    } else {
                                        CasinoJuice.playWinFx(
                                                plugin,
                                                online,
                                                tier,
                                                "COINFLIP",
                                                totalPayout,
                                                0L,
                                                finalStreak,
                                                scale);
                                        online.sendMessage(
                                                (win ? "§a[COINFLIP] §f" : "§7[COINFLIP] §f") + title + " → " + sub);
                                    }
                                }
                                eventSink.onJuiceEvent(
                                        playerId,
                                        tier,
                                        title,
                                        sub,
                                        totalPayout,
                                        win ? profit : -pending.stakeMinor,
                                        0L,
                                        win ? SOLO_PAYOUT_BPS : 0);
                                eventSink.onStateChanged(playerId, title + " " + sub);
                            });
                });
    }

    private static final class PendingSolo {
        final UUID playerId;
        final CurrencyService currency;
        final ControlContext ctx;
        final OperationId holdOp;
        final int chosenSide;
        final int resultSide;
        final long stakeMinor;
        org.bukkit.scheduler.BukkitTask task;
        boolean settled;

        PendingSolo(
                UUID playerId,
                CurrencyService currency,
                ControlContext ctx,
                OperationId holdOp,
                int chosenSide,
                int resultSide,
                long stakeMinor) {
            this.playerId = playerId;
            this.currency = currency;
            this.ctx = ctx;
            this.holdOp = holdOp;
            this.chosenSide = chosenSide;
            this.resultSide = resultSide;
            this.stakeMinor = stakeMinor;
        }
    }

    static String formatMaxStakeError(long maxMinor, int scale) {
        return "上限超過 (最大=" + BlackjackMath.formatMinor(maxMinor, scale) + ")";
    }

    static String formatWinLine(String winnerName, long amountMinor, int scale) {
        return "コイントス結果: "
                + winnerName
                + " の勝ち（金額="
                + BlackjackMath.formatMinor(amountMinor, scale)
                + " / 手数料 0%）";
    }

    public Optional<Incoming> incoming(UUID targetId) {
        Pending pending = pendingByTarget.get(targetId);
        if (pending == null || pending.expired()) {
            return Optional.empty();
        }
        Player challenger = Bukkit.getPlayer(pending.challengerId);
        String name = challenger != null ? challenger.getName() : "?";
        return Optional.of(
                new Incoming(
                        pending.challengerId,
                        name,
                        BlackjackMath.formatMinor(pending.amountMinor, scale)));
    }

    public record Incoming(UUID challengerId, String challengerName, String amountLabel) {}

    public void challenge(Player challenger, Player target, String amountText) {
        if (!enabled()) {
            challenger.sendMessage("コイントスは無効です");
            return;
        }
        if (challenger.getUniqueId().equals(target.getUniqueId())) {
            challenger.sendMessage("自分自身には挑戦できません");
            return;
        }
        final long minor;
        try {
            minor = CoinflipMath.majorToMinor(Double.parseDouble(amountText), scale);
        } catch (RuntimeException ex) {
            challenger.sendMessage("金額が不正です: " + amountText);
            return;
        }
        long max = plugin.getConfig().getLong("coinflip-max-stake-minor", 1_000_000L);
        if (minor > max) {
            challenger.sendMessage(formatMaxStakeError(max, scale));
            return;
        }
        Optional<String> over = dailyWagers.rejection(challenger.getUniqueId(), minor);
        if (over.isPresent()) {
            challenger.sendMessage(over.get());
            return;
        }
        purgeExpired();
        if (pendingByTarget.containsKey(target.getUniqueId())) {
            challenger.sendMessage("相手は既に別の挑戦を保留中です");
            return;
        }
        for (Pending p : pendingByTarget.values()) {
            if (p.challengerId.equals(challenger.getUniqueId())) {
                challenger.sendMessage("既に別の挑戦を出しています");
                return;
            }
        }
        int expireSec = plugin.getConfig().getInt("coinflip-expire-seconds", 60);
        String formatted = BlackjackMath.formatMinor(minor, scale);
        Pending pending =
                new Pending(
                        challenger.getUniqueId(),
                        target.getUniqueId(),
                        minor,
                        System.currentTimeMillis() + expireSec * 1000L);
        pendingByTarget.put(target.getUniqueId(), pending);
        challenger.sendMessage(
                "コイントス挑戦を " + target.getName() + " に送信 金額=" + formatted + "（" + expireSec + "秒）");
        target.sendMessage(
                challenger.getName()
                        + " からコイントス挑戦 金額="
                        + formatted
                        + " → /coinflip accept または /coinflip deny");
    }

    public void deny(Player target) {
        Pending removed = pendingByTarget.remove(target.getUniqueId());
        if (removed == null || removed.expired()) {
            target.sendMessage("保留中の挑戦はありません");
            return;
        }
        target.sendMessage("コイントスを拒否しました");
        Player challenger = Bukkit.getPlayer(removed.challengerId);
        if (challenger != null) {
            challenger.sendMessage(target.getName() + " がコイントスを拒否しました");
        }
    }

    public void accept(Player target) {
        if (!enabled()) {
            target.sendMessage("コイントスは無効です");
            return;
        }
        Pending pending = pendingByTarget.remove(target.getUniqueId());
        if (pending == null || pending.expired()) {
            target.sendMessage("保留中の挑戦はありません（期限切れの可能性）");
            return;
        }
        Player challenger = Bukkit.getPlayer(pending.challengerId);
        if (challenger == null) {
            target.sendMessage("挑戦者がオフラインです");
            return;
        }
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            target.sendMessage("FuguCore が利用できません");
            return;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            target.sendMessage("経済が有効ではありません");
            return;
        }
        ControlContext ctx = status.adoptedContext().get();
        CurrencyService currency = currencyRsp.getProvider();
        CasinoWagerGate.Attempt challengerUse = dailyWagers.begin(challenger.getUniqueId(), pending.amountMinor);
        if (!challengerUse.accepted()) {
            challenger.sendMessage(challengerUse.message());
            target.sendMessage(challenger.getName() + " の今日の賭け上限を超えたため、成立しません");
            return;
        }
        CasinoWagerGate.Attempt targetUse = dailyWagers.begin(target.getUniqueId(), pending.amountMinor);
        if (!targetUse.accepted()) {
            dailyWagers.refund(challengerUse);
            target.sendMessage(targetUse.message());
            challenger.sendMessage(target.getName() + " の今日の賭け上限を超えたため、成立しません");
            return;
        }
        UUID challengerId = challenger.getUniqueId();
        UUID targetId = target.getUniqueId();
        if (!enterPair(challengerId, targetId)) {
            dailyWagers.refund(challengerUse);
            dailyWagers.refund(targetUse);
            target.sendMessage("§e現在別のコイントスまたは復旧処理中です§r — 少し待ってからもう一度");
            return;
        }
        boolean handedOff = false;
        try {
            Money stake = Money.ofMinor(currencyId, pending.amountMinor);
            String base = "cf-" + challengerId + "-" + targetId + "-" + UUID.randomUUID();

            target.sendMessage("コイントス成立 — 双方仮押さえ中…");
            challenger.sendMessage(target.getName() + " が承認 — 仮押さえ中…");

            CompletableFuture<Settle> matchFuture =
                    currency
                            .holdFundsAsync(
                                    new CurrencyService.HoldRequest(
                                            new IdempotencyKey(base + "-c"),
                                            new PlayerId(challengerId.toString()),
                                            new PlayerId(targetId.toString()),
                                            stake,
                                            ctx,
                                            HOLD_REASON,
                                            Optional.empty()))
                            .thenCompose(
                                    holdC -> {
                                        if (!isResultOk(holdC) || holdC.operationId().isEmpty()) {
                                            dailyWagers.refund(challengerUse);
                                            dailyWagers.refund(targetUse);
                                            return CompletableFuture.completedFuture(Settle.fail("挑戦者の 仮押さえ失敗"));
                                        }
                                        OperationId cOp = holdC.operationId().get();
                                        dailyWagers.attach(challengerUse, cOp.value());
                                        return currency
                                                .holdFundsAsync(
                                                        new CurrencyService.HoldRequest(
                                                                new IdempotencyKey(base + "-t"),
                                                                new PlayerId(targetId.toString()),
                                                                new PlayerId(challengerId.toString()),
                                                                stake,
                                                                ctx,
                                                                HOLD_REASON,
                                                                Optional.empty()))
                                                .thenCompose(
                                                        holdT -> {
                                                            if (!isResultOk(holdT) || holdT.operationId().isEmpty()) {
                                                                dailyWagers.refund(targetUse);
                                                                return rollbackHold(
                                                                        currency,
                                                                        ctx,
                                                                        dailyWagers,
                                                                        cOp,
                                                                        base + "-c-rel",
                                                                        plugin.getLogger());
                                                            }
                                                            OperationId tOp = holdT.operationId().get();
                                                            dailyWagers.attach(targetUse, tOp.value());
                                                            boolean challengerWins = CoinflipMath.challengerWins();
                                                            return settleDualHold(
                                                                    currency,
                                                                    ctx,
                                                                    dailyWagers,
                                                                    base,
                                                                    cOp,
                                                                    tOp,
                                                                    challengerWins,
                                                                    plugin.getLogger());
                                                        });
                                    });
            inFlightMatches.add(matchFuture);
            matchFuture.whenComplete(
                    (settle, err) -> {
                        leavePair(challengerId, targetId);
                        inFlightMatches.remove(matchFuture);
                        runOnMain(
                                () ->
                                        announce(
                                                challenger,
                                                target,
                                                pending.amountMinor,
                                                settle,
                                                err));
                    });
            handedOff = true;
        } catch (RuntimeException ex) {
            dailyWagers.refund(challengerUse);
            dailyWagers.refund(targetUse);
            plugin.getLogger().log(Level.WARNING, "coinflip accept failed", ex);
            target.sendMessage("コイントス開始失敗（処理エラー）");
        } finally {
            if (!handedOff) {
                leavePair(challengerId, targetId);
            }
        }
    }

    private static CompletableFuture<Settle> rollbackHold(
            CurrencyService currency,
            ControlContext ctx,
            CasinoWagerGate dailyWagers,
            OperationId cOp,
            String key,
            Logger logger) {
        return currency
                .releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(new IdempotencyKey(key), cOp, ctx))
                .handle(
                        (rel, err) -> {
                            if (err == null && isResultOk(rel)) {
                                dailyWagers.voidHold(cOp.value());
                                return Settle.fail("承認者の 仮押さえ失敗（挑戦者分は返却）");
                            }
                            logger.severe(
                                    "coinflip rollback release failed op="
                                            + cOp.value()
                                            + " err="
                                            + describeError(rel, err));
                            return Settle.fail("承認者の 仮押さえ失敗（挑戦者分返却エラー・再ログインで復旧）");
                        });
    }

    enum PairOutcome {
        COMPLETE,
        RETRY_WINNER_RELEASE,
        ABORT_LOSER_HOLD,
        ABORT_BOTH_HOLDS
    }

    static PairOutcome classifyPairOutcome(boolean captureLoserOk, boolean releaseWinnerOk) {
        if (captureLoserOk && releaseWinnerOk) {
            return PairOutcome.COMPLETE;
        }
        if (captureLoserOk) {
            return PairOutcome.RETRY_WINNER_RELEASE;
        }
        if (releaseWinnerOk) {
            return PairOutcome.ABORT_LOSER_HOLD;
        }
        return PairOutcome.ABORT_BOTH_HOLDS;
    }

    static CompletableFuture<Settle> settleDualHold(
            CurrencyService currency,
            ControlContext ctx,
            CasinoWagerGate dailyWagers,
            String base,
            OperationId cOp,
            OperationId tOp,
            boolean challengerWins,
            Logger logger) {
        OperationId winnerOp = challengerWins ? cOp : tOp;
        OperationId loserOp = challengerWins ? tOp : cOp;
        CompletableFuture<Boolean> capFuture =
                currency
                        .captureHoldAsync(
                                new CurrencyService.CaptureRequest(
                                        new IdempotencyKey(base + "-cap"), loserOp, ctx))
                        .handle((cap, err) -> err == null && isResultOk(cap));
        CompletableFuture<Boolean> relFuture =
                currency
                        .releaseHoldAsync(
                                new CurrencyService.ReleaseRequest(
                                        new IdempotencyKey(base + "-rel"), winnerOp, ctx))
                        .handle((rel, err) -> err == null && isResultOk(rel));
        return capFuture.thenCombine(relFuture, CoinflipService::classifyPairOutcome)
                .thenCompose(
                        outcome -> {
                            if (outcome == PairOutcome.COMPLETE) {
                                dailyWagers.commit(cOp.value());
                                dailyWagers.commit(tOp.value());
                                return CompletableFuture.completedFuture(Settle.ok(challengerWins));
                            }
                            if (outcome == PairOutcome.RETRY_WINNER_RELEASE) {
                                return currency
                                        .releaseHoldAsync(
                                                new CurrencyService.ReleaseRequest(
                                                        new IdempotencyKey(base + "-rel"),
                                                        winnerOp,
                                                        ctx))
                                        .handle(
                                                (retryRel, retryErr) -> {
                                                    dailyWagers.commit(loserOp.value());
                                                    if (retryErr == null && isResultOk(retryRel)) {
                                                        dailyWagers.commit(winnerOp.value());
                                                        return Settle.ok(challengerWins);
                                                    }
                                                    logger.severe(
                                                            "coinflip winner release retry failed winnerOp="
                                                                    + winnerOp.value()
                                                                    + " err="
                                                                    + describeError(retryRel, retryErr));
                                                    return Settle.fail("勝者の仮押さえ返却に一時失敗（再ログインまたは運営確認で復旧）");
                                                });
                            }
                            if (outcome == PairOutcome.ABORT_LOSER_HOLD) {
                                dailyWagers.voidHold(winnerOp.value());
                                return currency
                                        .releaseHoldAsync(
                                                new CurrencyService.ReleaseRequest(
                                                        new IdempotencyKey(base + "-l-abort"),
                                                        loserOp,
                                                        ctx))
                                        .handle(
                                                (abortRel, abortErr) -> {
                                                    if (abortErr == null && isResultOk(abortRel)) {
                                                        dailyWagers.voidHold(loserOp.value());
                                                        return Settle.fail("精算片側失敗のため勝負を無効にしました（双方返却）");
                                                    }
                                                    logger.severe(
                                                            "coinflip loser abort release failed loserOp="
                                                                    + loserOp.value()
                                                                    + " err="
                                                                    + describeError(abortRel, abortErr));
                                                    return Settle.fail("精算片側失敗のため勝負を無効にしました（敗者分の返却は再ログインまたは運営確認で復旧）");
                                                });
                            }
                            CompletableFuture<Boolean> relLoser =
                                    currency
                                            .releaseHoldAsync(
                                                    new CurrencyService.ReleaseRequest(
                                                            new IdempotencyKey(base + "-l-abort"),
                                                            loserOp,
                                                            ctx))
                                            .handle((r, e) -> e == null && isResultOk(r));
                            CompletableFuture<Boolean> relWinner =
                                    currency
                                            .releaseHoldAsync(
                                                    new CurrencyService.ReleaseRequest(
                                                            new IdempotencyKey(base + "-w-abort"),
                                                            winnerOp,
                                                            ctx))
                                            .handle((r, e) -> e == null && isResultOk(r));
                            return relLoser.thenCombine(
                                    relWinner,
                                    (lOk, wOk) -> {
                                        if (lOk) {
                                            dailyWagers.voidHold(loserOp.value());
                                        }
                                        if (wOk) {
                                            dailyWagers.voidHold(winnerOp.value());
                                        }
                                        logger.severe(
                                                "coinflip dual settle failed loserOp="
                                                        + loserOp.value()
                                                        + " relOk="
                                                        + lOk
                                                        + " winnerOp="
                                                        + winnerOp.value()
                                                        + " relOk="
                                                        + wOk);
                                        return Settle.fail("精算失敗のため仮押さえ返却を試行しました");
                                    });
                        });
    }

    public void recoverOrphanHolds(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (activeMatches.active(playerId) || !orphanScanInFlight.add(playerId)) {
            return;
        }
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            orphanScanInFlight.remove(playerId);
            return;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            orphanScanInFlight.remove(playerId);
            return;
        }
        CurrencyService currency = currencyRsp.getProvider();
        ControlContext ctx = status.adoptedContext().get();
        plugin.getServer()
                .getScheduler()
                .runTaskAsynchronously(
                        plugin,
                        () -> {
                            boolean handedMain = false;
                            try {
                                List<CurrencyService.OpenHold> orphans = new ArrayList<>();
                                for (CurrencyService.OpenHold hold :
                                        currency.listOpenHolds(new PlayerId(playerId.toString()), ctx)) {
                                    if (HOLD_REASON.equals(hold.reason()) || HOLD_REASON_SOLO.equals(hold.reason())) {
                                        orphans.add(hold);
                                    }
                                }
                                if (orphans.isEmpty()) {
                                    return;
                                }
                                if (runOnMain(() -> releaseOrphans(player, currency, ctx, orphans))) {
                                    handedMain = true;
                                }
                            } catch (RuntimeException ex) {
                                plugin.getLogger()
                                        .warning("coinflip orphan scan failed: " + ex.getMessage());
                            } finally {
                                if (!handedMain) {
                                    orphanScanInFlight.remove(playerId);
                                }
                            }
                        });
    }

    private void releaseOrphans(
            Player player,
            CurrencyService currency,
            ControlContext ctx,
            List<CurrencyService.OpenHold> orphans) {
        UUID playerId = player.getUniqueId();
        if (activeMatches.active(playerId) || orphans.isEmpty()) {
            orphanScanInFlight.remove(playerId);
            return;
        }
        java.util.concurrent.atomic.AtomicInteger remaining =
                new java.util.concurrent.atomic.AtomicInteger(orphans.size());
        for (CurrencyService.OpenHold hold : orphans) {
            currency
                    .releaseHoldAsync(
                            new CurrencyService.ReleaseRequest(
                                    new IdempotencyKey("cf-orphan-rel-" + hold.operationId().value()),
                                    hold.operationId(),
                                    ctx))
                    .whenComplete(
                            (rel, err) -> {
                                try {
                                    if (err != null || !isResultOk(rel)) {
                                        plugin.getLogger()
                                                .warning(
                                                        "coinflip orphan release failed "
                                                                + hold.operationId().value());
                                        return;
                                    }
                                    dailyWagers.voidHold(hold.operationId().value());
                                    plugin.getLogger()
                                            .info(
                                                    "coinflip orphan hold released player="
                                                            + playerId
                                                            + " amount="
                                                            + hold.amount().amountMinor());
                                    runOnMain(
                                            () -> {
                                                if (player.isOnline()) {
                                                    player.sendMessage(
                                                            "§eコイントスの未精算賭け金 "
                                                                    + BlackjackMath.formatMinor(
                                                                            hold.amount().amountMinor(),
                                                                            scale)
                                                                    + " を返却しました");
                                                }
                                            });
                                } finally {
                                    if (remaining.decrementAndGet() == 0) {
                                        orphanScanInFlight.remove(playerId);
                                    }
                                }
                            });
        }
    }

    private boolean enterPair(UUID a, UUID b) {
        UUID first = a.compareTo(b) <= 0 ? a : b;
        UUID second = a.compareTo(b) <= 0 ? b : a;
        if (!activeMatches.enter(first)) {
            return false;
        }
        if (!activeMatches.enter(second)) {
            activeMatches.leave(first);
            return false;
        }
        return true;
    }

    private void leavePair(UUID a, UUID b) {
        activeMatches.leave(a);
        activeMatches.leave(b);
    }

    private boolean runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return true;
        }
        if (!plugin.isEnabled()) {
            return false;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static boolean isResultOk(CurrencyService.PostingResult result) {
        return result != null && result.errorCode() == FuguErrorCode.OK;
    }

    private static String describeError(CurrencyService.PostingResult result, Throwable err) {
        if (err != null) {
            return err.getClass().getSimpleName() + ":" + err.getMessage();
        }
        return result == null ? "null" : result.errorCode().name();
    }

    private void announce(
            Player challenger, Player target, long amountMinor, Settle settle, Throwable err) {
        if (err != null || settle == null || !settle.ok) {
            String msg =
                    "コイントス失敗: "
                            + (err != null
                                    ? err.getMessage()
                                    : settle == null ? "?" : settle.message);
            if (challenger.isOnline()) {
                challenger.sendMessage(msg);
            }
            if (target.isOnline()) {
                target.sendMessage(msg);
            }
            return;
        }
        Player winner = settle.challengerWins ? challenger : target;
        Player loser = settle.challengerWins ? target : challenger;
        String line = formatWinLine(winner.getName(), amountMinor, scale);
        if (challenger.isOnline()) {
            challenger.sendMessage(line);
        }
        if (target.isOnline()) {
            target.sendMessage(line);
        }
        if (winner.isOnline()) {
            winner.sendMessage("勝利 — 相手の賭け金を受領、自分の賭け金は返却");
        }
        if (loser.isOnline()) {
            loser.sendMessage("敗北 — 賭け金は相手へ");
        }
    }

    private void purgeExpired() {
        long now = System.currentTimeMillis();
        pendingByTarget.entrySet().removeIf(e -> e.getValue().expiresAtMs < now);
    }

    private record Pending(UUID challengerId, UUID targetId, long amountMinor, long expiresAtMs) {
        boolean expired() {
            return System.currentTimeMillis() > expiresAtMs;
        }
    }

    record Settle(boolean ok, String message, boolean challengerWins) {
        static Settle ok(boolean challengerWins) {
            return new Settle(true, "ok", challengerWins);
        }

        static Settle fail(String msg) {
            return new Settle(false, msg, false);
        }
    }
}
