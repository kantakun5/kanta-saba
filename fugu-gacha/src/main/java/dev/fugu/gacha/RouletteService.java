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
import dev.fugu.gacha.RouletteMath.BetType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Server-authoritative European Neon Roulette (0–36, 97.3% RTP) with decelerating wheel spin
 * presentation, Straight-Up 36x mini-jackpot trigger, and full hold/orphan recovery.
 */
public final class RouletteService {
    static final String HOLD_REASON = "roulette";
    private static final int MAX_HISTORY = 12;
    private static final long SPIN_DURATION_TICKS = 34L; // 1.7s thrilling wheel spin

    private final JavaPlugin plugin;
    private final CasinoWagerGate dailyWagers;
    private final CasinoStatsStore statsStore;
    private final CurrencyId currencyId;
    private final UUID treasury;
    private final int scale;
    private final Map<UUID, PendingSpin> activeSpins = new ConcurrentHashMap<>();
    private final Map<UUID, CasinoWireCodec.RouletteView> lastViews = new ConcurrentHashMap<>();
    private final PurchaseGuard spinGuard = new PurchaseGuard();
    private final Set<UUID> settlingPlayers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> orphanScanInFlight = ConcurrentHashMap.newKeySet();
    private final Set<CompletableFuture<Void>> inFlightSettlements = ConcurrentHashMap.newKeySet();
    private final Deque<Integer> recentNumbers = new ArrayDeque<>();
    private volatile CasinoEventSink eventSink = CasinoEventSink.NOOP;

    public RouletteService(JavaPlugin plugin, CasinoWagerGate dailyWagers, CasinoStatsStore statsStore) {
        this.plugin = plugin;
        this.dailyWagers = dailyWagers;
        this.statsStore = statsStore;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.treasury =
                UUID.fromString(
                        plugin.getConfig()
                                .getString(
                                        "treasury-player-uuid",
                                        "00000000-0000-0000-0000-000000000001"));
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
    }

    public void setEventSink(CasinoEventSink sink) {
        this.eventSink = sink == null ? CasinoEventSink.NOOP : sink;
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("roulette-enabled", true);
    }

    public long minStakeMinor() {
        return Math.max(100L, plugin.getConfig().getLong("roulette-min-stake-minor", 10_000L));
    }

    public long maxStakeMinor() {
        return Math.max(minStakeMinor(), plugin.getConfig().getLong("roulette-max-stake-minor", 1_000_000L));
    }

    public int scale() {
        return scale;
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
        for (UUID playerId : List.copyOf(activeSpins.keySet())) {
            PendingSpin spin = activeSpins.get(playerId);
            if (spin != null) {
                settleSpin(spin);
            }
        }
        List<CompletableFuture<Void>> pending = List.copyOf(inFlightSettlements);
        if (!pending.isEmpty()) {
            try {
                CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new))
                        .get(3L, TimeUnit.SECONDS);
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING, "roulette shutdown await failed", ex);
            }
        }
    }

    public void onJoin(Player player) {
        if (player != null) {
            recoverOrphanHolds(player);
        }
    }

    public void onQuit(Player player) {
        if (player == null) {
            return;
        }
        PendingSpin spin = activeSpins.get(player.getUniqueId());
        if (spin != null) {
            settleSpin(spin);
        }
    }

    public boolean isSpinning(UUID playerId) {
        return playerId != null && activeSpins.containsKey(playerId);
    }

    public List<Integer> recentHistory() {
        synchronized (recentNumbers) {
            return List.copyOf(recentNumbers);
        }
    }

    public CasinoWireCodec.RouletteView view(UUID playerId) {
        if (playerId == null) {
            return CasinoWireCodec.RouletteView.IDLE;
        }
        PendingSpin active = activeSpins.get(playerId);
        if (active != null) {
            return new CasinoWireCodec.RouletteView(
                    "SPINNING",
                    active.betType.name(),
                    active.targetNumber,
                    active.stakeMinor,
                    active.winningPocket,
                    active.spinSeed,
                    recentHistory());
        }
        CasinoWireCodec.RouletteView last = lastViews.get(playerId);
        if (last != null) {
            return new CasinoWireCodec.RouletteView(
                    last.phase(),
                    last.betType(),
                    last.betNumber(),
                    last.stakeMinor(),
                    last.winningNumber(),
                    last.spinSeed(),
                    recentHistory());
        }
        return new CasinoWireCodec.RouletteView("IDLE", "RED", 0, 0L, -1, 0L, recentHistory());
    }

    public void spin(Player player, BetType betType, int targetNumber, long stakeMinor) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!enabled()) {
            notifyNotice(player, "ルーレットは現在停止中です");
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!spinGuard.enter(playerId)) {
            notifyNotice(player, "回転処理中です — 少しお待ちください");
            return;
        }
        CasinoWagerGate.Attempt wager = null;
        boolean handedOff = false;
        try {
            if (activeSpins.containsKey(playerId)) {
                notifyNotice(player, "ホイール回転中です！");
                return;
            }
            if (settlingPlayers.contains(playerId)) {
                notifyNotice(player, "前回の精算処理中です — 少しお待ちください");
                return;
            }
            if (orphanScanInFlight.contains(playerId)) {
                notifyNotice(player, "未精算賭け金の返却処理中です");
                return;
            }
            BetType safeBet = betType == null ? BetType.RED : betType;
            int safeNum = Math.max(0, Math.min(36, targetNumber));
            if (safeBet == BetType.GREEN_ZERO) {
                safeNum = 0;
            }
            long min = minStakeMinor();
            long max = maxStakeMinor();
            if (stakeMinor < min) {
                notifyNotice(player, "最低賭け金は " + BlackjackMath.formatMinor(min, scale) + " コインです");
                return;
            }
            if (stakeMinor > max) {
                notifyNotice(player, "上限超過 最大=" + BlackjackMath.formatMinor(max, scale));
                return;
            }
            ActiveEconomy eco = economy();
            if (eco == null) {
                notifyNotice(player, "経済システムが利用できません");
                return;
            }
            wager = dailyWagers.begin(playerId, stakeMinor);
            if (!wager.accepted()) {
                notifyNotice(player, wager.message());
                return;
            }
            final CasinoWagerGate.Attempt reservedWager = wager;
            final int chosenNumber = safeNum;
            String idem = "rl-spin-" + playerId + "-" + UUID.randomUUID();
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
                                                                safeBet,
                                                                chosenNumber,
                                                                stakeMinor,
                                                                hold,
                                                                err,
                                                                reservedWager));
                                if (!scheduled) {
                                    spinGuard.leave(playerId);
                                    dailyWagers.refund(reservedWager);
                                    releaseQuietIfHeld(eco, hold, err, "rl-rel-shutdown-");
                                }
                            });
            handedOff = true;
        } catch (RuntimeException ex) {
            if (wager != null) {
                dailyWagers.refund(wager);
            }
            plugin.getLogger().log(Level.WARNING, "roulette spin failed player=" + playerId, ex);
            notifyNotice(player, "ルーレット開始に失敗しました");
        } finally {
            if (!handedOff) {
                spinGuard.leave(playerId);
            }
        }
    }

    private void afterHold(
            Player player,
            ActiveEconomy eco,
            BetType betType,
            int targetNumber,
            long stakeMinor,
            CurrencyService.PostingResult hold,
            Throwable err,
            CasinoWagerGate.Attempt wager) {
        UUID playerId = player.getUniqueId();
        try {
            if (err != null || !isResultOk(hold) || hold.operationId().isEmpty()) {
                dailyWagers.refund(wager);
                notifyNotice(player, "残高不足または仮押さえに失敗しました");
                return;
            }
            OperationId holdOp = hold.operationId().get();
            if (!plugin.isEnabled() || !player.isOnline() || activeSpins.containsKey(playerId)) {
                releaseQuiet(eco, holdOp, "rl-rel-dup-" + holdOp.value());
                dailyWagers.refund(wager);
                return;
            }
            dailyWagers.attach(wager, holdOp.value());
            int winningPocket = RouletteMath.spinPocket();
            long spinSeed = ThreadLocalRandom.current().nextLong();
            PendingSpin spin =
                    new PendingSpin(
                            UUID.randomUUID(),
                            playerId,
                            betType,
                            targetNumber,
                            stakeMinor,
                            winningPocket,
                            spinSeed,
                            holdOp,
                            eco);
            activeSpins.put(playerId, spin);
            // Wheel spin ticking clicks decelerating toward stop
            int[] clickTicks = {0, 3, 6, 10, 15, 21, 28};
            for (int i = 0; i < clickTicks.length; i++) {
                final float pitch = 1.65f - i * 0.12f;
                plugin.getServer()
                        .getScheduler()
                        .runTaskLater(
                                plugin,
                                () -> {
                                    Player online = Bukkit.getPlayer(playerId);
                                    if (online != null && online.isOnline() && activeSpins.get(playerId) == spin) {
                                        online.playSound(online.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, 0.55f, pitch);
                                    }
                                },
                                clickTicks[i]);
            }
            eventSink.onStateChanged(playerId, "🎡 ホイール回転中… (" + betType.label() + ")");
            spin.settleTask =
                    plugin.getServer()
                            .getScheduler()
                            .runTaskLater(plugin, () -> settleSpin(spin), SPIN_DURATION_TICKS);
        } finally {
            spinGuard.leave(playerId);
        }
    }

    private void settleSpin(PendingSpin spin) {
        synchronized (spin) {
            if (spin.settled) {
                return;
            }
            spin.settled = true;
            if (spin.settleTask != null) {
                spin.settleTask.cancel();
            }
        }
        settlingPlayers.add(spin.playerId);
        activeSpins.remove(spin.playerId, spin);
        dailyWagers.commit(spin.holdOp.value());
        recordHistory(spin.winningPocket);

        boolean win = RouletteMath.isWin(spin.betType, spin.targetNumber, spin.winningPocket);
        long totalPayout =
                RouletteMath.totalPayoutMinor(spin.stakeMinor, spin.betType, spin.targetNumber, spin.winningPocket);
        long profit =
                RouletteMath.profitMinor(spin.stakeMinor, spin.betType, spin.targetNumber, spin.winningPocket);
        int multBps = win ? spin.betType.totalMultiplier() * 100 : 0;

        long miniJackpot = 0L;
        if (win
                && (spin.betType == BetType.STRAIGHT || spin.betType == BetType.GREEN_ZERO)
                && statsStore != null) {
            miniJackpot = statsStore.claimJackpotSlice(spin.playerId, 2500, 10_000L);
        }
        final long jpBonus = miniJackpot;
        final long finalPayout = totalPayout + jpBonus;
        final long finalProfit = profit + jpBonus;

        lastViews.put(
                spin.playerId,
                new CasinoWireCodec.RouletteView(
                        "RESULT",
                        spin.betType.name(),
                        spin.targetNumber,
                        spin.stakeMinor,
                        spin.winningPocket,
                        spin.spinSeed,
                        recentHistory()));

        CompletableFuture<Void> chain;
        if (win) {
            chain =
                    requireOk(
                            spin.eco.currency.releaseHoldAsync(
                                    new CurrencyService.ReleaseRequest(
                                            new IdempotencyKey("rl-rel-" + spin.holdOp.value()),
                                            spin.holdOp,
                                            spin.eco.ctx)),
                            "rl-release");
            if (finalProfit > 0L) {
                chain =
                        chain.thenCompose(
                                ignored ->
                                        requireOk(
                                                spin.eco.currency.transferAsync(
                                                        new CurrencyService.TransferRequest(
                                                                new IdempotencyKey("rl-win-" + spin.roundId),
                                                                new PlayerId(treasury.toString()),
                                                                new PlayerId(spin.playerId.toString()),
                                                                Money.ofMinor(currencyId, finalProfit),
                                                                spin.eco.ctx,
                                                                "roulette_win")),
                                                "rl-win-transfer"));
            }
        } else {
            chain =
                    requireOk(
                            spin.eco.currency.captureHoldAsync(
                                    new CurrencyService.CaptureRequest(
                                            new IdempotencyKey("rl-cap-" + spin.holdOp.value()),
                                            spin.holdOp,
                                            spin.eco.ctx)),
                            "rl-capture");
        }
        final CompletableFuture<Void> tracked = chain;
        inFlightSettlements.add(tracked);
        tracked.whenComplete(
                (ok, err) -> {
                    inFlightSettlements.remove(tracked);
                    settlingPlayers.remove(spin.playerId);
                    int streakNow = 0;
                    if (err != null) {
                        if (jpBonus > 0L && statsStore != null) {
                            statsStore.refundJackpotClaim(spin.playerId, jpBonus);
                        }
                        plugin.getLogger()
                                .log(Level.SEVERE, "roulette settle failed player=" + spin.playerId, err);
                    } else if (statsStore != null) {
                        var upd = statsStore.recordRound(spin.playerId, spin.stakeMinor, totalPayout, false);
                        streakNow = upd.stats().currentStreak();
                        if (jpBonus > 0L) {
                            statsStore.recordBestPayout(spin.playerId, finalPayout);
                        }
                    }
                    final int finalStreak = streakNow;
                    runOnMain(
                            () -> {
                                Player online = Bukkit.getPlayer(spin.playerId);
                                CasinoJuice.Tier tier =
                                        win
                                                ? CasinoJuice.classifyWin(multBps, jpBonus)
                                                : CasinoJuice.Tier.LOSS;
                                String pocketText = RouletteMath.pocketLabel(spin.winningPocket);
                                String title =
                                        win
                                                ? (jpBonus > 0L
                                                        ? "★ ROULETTE JACKPOT!! " + pocketText
                                                        : "🎡 的中! " + pocketText + " (" + spin.betType.totalMultiplier() + "x)")
                                                : "🎡 出目: " + pocketText + " (ハズレ)";
                                String sub =
                                        win
                                                ? "+" + BlackjackMath.formatMinor(finalPayout, scale) + " コイン"
                                                : "-" + BlackjackMath.formatMinor(spin.stakeMinor, scale) + " コイン";
                                if (online != null && online.isOnline()) {
                                    if (err != null) {
                                        online.sendMessage("§cルーレット精算エラーが発生しました");
                                    } else {
                                        CasinoJuice.playWinFx(
                                                plugin,
                                                online,
                                                tier,
                                                "ROULETTE",
                                                finalPayout,
                                                jpBonus,
                                                finalStreak,
                                                scale);
                                        online.sendMessage(
                                                (win ? "§a[ROULETTE] §f" : "§7[ROULETTE] §f")
                                                        + RouletteMath.colorCode(spin.winningPocket)
                                                        + pocketText
                                                        + "§f → "
                                                        + (win
                                                                ? "§e+" + BlackjackMath.formatMinor(finalPayout, scale) + " コイン"
                                                                : "ハズレ"));
                                    }
                                }
                                eventSink.onJuiceEvent(
                                        spin.playerId,
                                        tier,
                                        title,
                                        sub,
                                        finalPayout,
                                        win ? finalProfit : -spin.stakeMinor,
                                        jpBonus,
                                        multBps);
                                eventSink.onStateChanged(spin.playerId, title + " " + sub);
                            });
                });
    }

    private void recordHistory(int pocket) {
        synchronized (recentNumbers) {
            recentNumbers.addFirst(pocket);
            while (recentNumbers.size() > MAX_HISTORY) {
                recentNumbers.removeLast();
            }
        }
    }

    public void recoverOrphanHolds(Player player) {
        if (player == null || !plugin.isEnabled()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (activeSpins.containsKey(playerId)
                || spinGuard.active(playerId)
                || settlingPlayers.contains(playerId)
                || !orphanScanInFlight.add(playerId)) {
            return;
        }
        ActiveEconomy eco = economy();
        if (eco == null) {
            orphanScanInFlight.remove(playerId);
            return;
        }
        CompletableFuture.runAsync(
                () -> {
                    boolean handedMain = false;
                    try {
                        List<CurrencyService.OpenHold> orphans = new ArrayList<>();
                        for (CurrencyService.OpenHold h :
                                eco.currency.listOpenHolds(new PlayerId(playerId.toString()), eco.ctx)) {
                            if (HOLD_REASON.equals(h.reason())) {
                                orphans.add(h);
                            }
                        }
                        if (orphans.isEmpty()) {
                            return;
                        }
                        handedMain = runOnMain(() -> releaseOrphansOnMain(playerId, eco, orphans));
                    } catch (Exception ex) {
                        plugin.getLogger().log(Level.FINE, "roulette orphan scan skipped", ex);
                    } finally {
                        if (!handedMain) {
                            orphanScanInFlight.remove(playerId);
                        }
                    }
                });
    }

    private void releaseOrphansOnMain(
            UUID playerId, ActiveEconomy eco, List<CurrencyService.OpenHold> orphans) {
        if (orphans.isEmpty()
                || activeSpins.containsKey(playerId)
                || spinGuard.active(playerId)
                || settlingPlayers.contains(playerId)) {
            orphanScanInFlight.remove(playerId);
            return;
        }
        java.util.concurrent.atomic.AtomicInteger remaining =
                new java.util.concurrent.atomic.AtomicInteger(orphans.size());
        for (CurrencyService.OpenHold h : orphans) {
            eco.currency
                    .releaseHoldAsync(
                            new CurrencyService.ReleaseRequest(
                                    new IdempotencyKey("rl-orphan-rel-" + h.operationId().value()),
                                    h.operationId(),
                                    eco.ctx))
                    .whenComplete(
                            (rel, err) -> {
                                try {
                                    if (err == null && isResultOk(rel)) {
                                        dailyWagers.voidHold(h.operationId().value());
                                    }
                                } finally {
                                    if (remaining.decrementAndGet() == 0) {
                                        orphanScanInFlight.remove(playerId);
                                    }
                                }
                            });
        }
    }

    private void notifyNotice(Player player, String msg) {
        if (player != null && player.isOnline()) {
            player.sendMessage("§e[ROULETTE] §f" + msg);
            eventSink.onStateChanged(player.getUniqueId(), msg);
        }
    }

    private ActiveEconomy economy() {
        RegisteredServiceProvider<CurrencyService> curRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> ctrlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (curRsp == null || ctrlRsp == null) {
            return null;
        }
        ControlPlaneService.StatusResult status = ctrlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return null;
        }
        return new ActiveEconomy(curRsp.getProvider(), status.adoptedContext().get());
    }

    private static boolean isResultOk(CurrencyService.PostingResult res) {
        return res != null && res.errorCode() == FuguErrorCode.OK;
    }

    private static CompletableFuture<Void> requireOk(
            CompletableFuture<CurrencyService.PostingResult> future, String label) {
        return future.thenAccept(
                res -> {
                    if (!isResultOk(res)) {
                        throw new IllegalStateException(
                                label + " non-ok: " + (res == null ? "null" : res.errorCode()));
                    }
                });
    }

    private void releaseQuietIfHeld(
            ActiveEconomy eco, CurrencyService.PostingResult hold, Throwable err, String prefix) {
        if (err == null && isResultOk(hold) && hold.operationId().isPresent()) {
            OperationId op = hold.operationId().get();
            releaseQuiet(eco, op, prefix + op.value());
        }
    }

    private void releaseQuiet(ActiveEconomy eco, OperationId op, String idem) {
        eco.currency
                .releaseHoldAsync(new CurrencyService.ReleaseRequest(new IdempotencyKey(idem), op, eco.ctx))
                .exceptionally(ex -> null);
    }

    private boolean runOnMain(Runnable task) {
        if (!plugin.isEnabled()) {
            return false;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, task);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private record ActiveEconomy(CurrencyService currency, ControlContext ctx) {}

    private static final class PendingSpin {
        final UUID roundId;
        final UUID playerId;
        final BetType betType;
        final int targetNumber;
        final long stakeMinor;
        final int winningPocket;
        final long spinSeed;
        final OperationId holdOp;
        final ActiveEconomy eco;
        BukkitTask settleTask;
        boolean settled;

        PendingSpin(
                UUID roundId,
                UUID playerId,
                BetType betType,
                int targetNumber,
                long stakeMinor,
                int winningPocket,
                long spinSeed,
                OperationId holdOp,
                ActiveEconomy eco) {
            this.roundId = roundId;
            this.playerId = playerId;
            this.betType = betType;
            this.targetNumber = targetNumber;
            this.stakeMinor = stakeMinor;
            this.winningPocket = winningPocket;
            this.spinSeed = spinSeed;
            this.holdOp = holdOp;
            this.eco = eco;
        }
    }
}
