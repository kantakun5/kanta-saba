package dev.fugu.gacha;

import dev.fugu.api.actionbar.ActionBarOutbox;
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
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Server-authoritative Crash (Rocket Multiplier) service.
 *
 * <p>Flow: holdFundsAsync → 2-tick flight loop → cashout / auto-cashout / crash → release+transfer
 * or capture → SQLite stats & zero-inflation mini-jackpot on 10x+ cashout.
 */
public final class CrashService {
    static final String HOLD_REASON = "crash";
    private static final int MAX_HISTORY = 12;

    private final JavaPlugin plugin;
    private final CasinoWagerGate dailyWagers;
    private final CasinoStatsStore statsStore;
    private final CurrencyId currencyId;
    private final UUID treasury;
    private final int scale;
    private final Map<UUID, Flight> activeFlights = new ConcurrentHashMap<>();
    private final Map<UUID, CasinoWireCodec.CrashView> lastViews = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> autoCashoutPrefs = new ConcurrentHashMap<>();
    private final PurchaseGuard startGuard = new PurchaseGuard();
    private final Set<UUID> settlingPlayers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> orphanScanInFlight = ConcurrentHashMap.newKeySet();
    private final Set<CompletableFuture<Void>> inFlightSettlements = ConcurrentHashMap.newKeySet();
    private final Deque<Integer> recentCrashHistory = new ArrayDeque<>();
    private volatile CasinoEventSink eventSink = CasinoEventSink.NOOP;
    private BukkitTask tickTask;

    public CrashService(JavaPlugin plugin, CasinoWagerGate dailyWagers, CasinoStatsStore statsStore) {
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
        return plugin.getConfig().getBoolean("crash-enabled", true);
    }

    public long minStakeMinor() {
        return Math.max(100L, plugin.getConfig().getLong("crash-min-stake-minor", 10_000L));
    }

    public long maxStakeMinor() {
        return Math.max(minStakeMinor(), plugin.getConfig().getLong("crash-max-stake-minor", 1_000_000L));
    }

    public int scale() {
        return scale;
    }

    public void start() {
        tickTask =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(plugin, this::tickActiveFlights, 2L, 2L);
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
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        for (UUID playerId : List.copyOf(activeFlights.keySet())) {
            Flight flight = activeFlights.remove(playerId);
            if (flight == null) {
                continue;
            }
            synchronized (flight) {
                if (flight.settled) {
                    continue;
                }
                flight.settled = true;
                releaseOnShutdown(flight);
            }
        }
        List<CompletableFuture<Void>> pending = List.copyOf(inFlightSettlements);
        if (!pending.isEmpty()) {
            try {
                CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new))
                        .get(3L, TimeUnit.SECONDS);
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING, "crash shutdown await failed", ex);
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
        Flight flight = activeFlights.get(player.getUniqueId());
        if (flight == null) {
            return;
        }
        // Auto-cashout safely at current multiplier if still flying below crash point.
        synchronized (flight) {
            if (flight.settled) {
                return;
            }
            long elapsed = Math.max(0L, System.currentTimeMillis() - flight.startedMs);
            int cur = CrashMath.multiplierBpsAt(elapsed);
            if (cur >= flight.crashPointBps) {
                settleFlightLocked(player, flight, false, flight.crashPointBps);
            } else {
                settleFlightLocked(player, flight, true, Math.max(CrashMath.MIN_MULT_BPS, cur));
            }
        }
    }

    public int autoCashoutBps(UUID playerId) {
        return autoCashoutPrefs.getOrDefault(playerId, 200);
    }

    public void setAutoCashoutBps(Player player, int requestedBps) {
        if (player == null) {
            return;
        }
        int norm = CrashMath.normalizeAutoCashoutBps(requestedBps);
        autoCashoutPrefs.put(player.getUniqueId(), norm);
        String label = norm == 0 ? "OFF" : CrashMath.formatMult(norm);
        eventSink.onStateChanged(player.getUniqueId(), "オート利確: " + label);
    }

    public boolean isFlying(UUID playerId) {
        return playerId != null && activeFlights.containsKey(playerId);
    }

    public List<Integer> recentHistory() {
        synchronized (recentCrashHistory) {
            return List.copyOf(recentCrashHistory);
        }
    }

    public CasinoWireCodec.CrashView view(UUID playerId) {
        if (playerId == null) {
            return CasinoWireCodec.CrashView.IDLE;
        }
        Flight flight = activeFlights.get(playerId);
        if (flight != null) {
            synchronized (flight) {
                long elapsed = Math.max(0L, System.currentTimeMillis() - flight.startedMs);
                int cur = Math.min(flight.crashPointBps, CrashMath.multiplierBpsAt(elapsed));
                // Anti-cheat: revealedCrashBps is ALWAYS 0 while flying.
                return new CasinoWireCodec.CrashView(
                        "FLYING",
                        cur,
                        0,
                        flight.autoCashoutBps,
                        flight.stakeMinor,
                        elapsed,
                        recentHistory());
            }
        }
        CasinoWireCodec.CrashView last = lastViews.get(playerId);
        if (last != null) {
            return new CasinoWireCodec.CrashView(
                    last.phase(),
                    last.currentMultBps(),
                    last.revealedCrashBps(),
                    autoCashoutBps(playerId),
                    last.stakeMinor(),
                    last.elapsedMs(),
                    recentHistory());
        }
        return new CasinoWireCodec.CrashView(
                "IDLE", 100, 0, autoCashoutBps(playerId), 0L, 0L, recentHistory());
    }

    public void startRound(Player player, long stakeMinor, int autoCashoutBps) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!enabled()) {
            notifyNotice(player, "クラッシュは現在停止中です");
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!startGuard.enter(playerId)) {
            notifyNotice(player, "開始処理中です — 少しお待ちください");
            return;
        }
        CasinoWagerGate.Attempt wager = null;
        boolean handedOff = false;
        try {
            if (activeFlights.containsKey(playerId)) {
                notifyNotice(player, "すでにロケット飛行中です！");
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
            int normAuto = CrashMath.normalizeAutoCashoutBps(autoCashoutBps);
            autoCashoutPrefs.put(playerId, normAuto);
            final CasinoWagerGate.Attempt reservedWager = wager;
            String idem = "crash-start-" + playerId + "-" + UUID.randomUUID();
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
                                                                normAuto,
                                                                hold,
                                                                err,
                                                                reservedWager));
                                if (!scheduled) {
                                    startGuard.leave(playerId);
                                    dailyWagers.refund(reservedWager);
                                    releaseQuietIfHeld(eco, hold, err, "crash-rel-shutdown-");
                                }
                            });
            handedOff = true;
        } catch (RuntimeException ex) {
            if (wager != null) {
                dailyWagers.refund(wager);
            }
            plugin.getLogger().log(Level.WARNING, "crash start failed player=" + playerId, ex);
            notifyNotice(player, "クラッシュ開始に失敗しました");
        } finally {
            if (!handedOff) {
                startGuard.leave(playerId);
            }
        }
    }

    private void afterHold(
            Player player,
            ActiveEconomy eco,
            long stakeMinor,
            int autoCashoutBps,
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
            if (!plugin.isEnabled() || !player.isOnline() || activeFlights.containsKey(playerId)) {
                releaseQuiet(eco, holdOp, "crash-rel-dup-" + holdOp.value());
                dailyWagers.refund(wager);
                return;
            }
            dailyWagers.attach(wager, holdOp.value());
            int crashPointBps = CrashMath.rollCrashPointBps();
            long now = System.currentTimeMillis();
            Flight flight =
                    new Flight(
                            UUID.randomUUID(),
                            playerId,
                            stakeMinor,
                            holdOp,
                            eco,
                            crashPointBps,
                            autoCashoutBps,
                            now);
            activeFlights.put(playerId, flight);
            if (crashPointBps <= CrashMath.MIN_MULT_BPS) {
                // Instant 1.00x bust (~3% chance)
                synchronized (flight) {
                    settleFlightLocked(player, flight, false, CrashMath.MIN_MULT_BPS);
                }
                return;
            }
            CasinoJuice.playTickEscalation(player, CrashMath.MIN_MULT_BPS);
            eventSink.onStateChanged(playerId, "🚀 発射！ いつ降りる！？");
        } finally {
            startGuard.leave(playerId);
        }
    }

    public void cashout(Player player) {
        if (player == null) {
            return;
        }
        Flight flight = activeFlights.get(player.getUniqueId());
        if (flight == null) {
            notifyNotice(player, "飛行中のロケットはありません");
            return;
        }
        synchronized (flight) {
            if (flight.settled) {
                return;
            }
            long elapsed = Math.max(0L, System.currentTimeMillis() - flight.startedMs);
            int cur = CrashMath.multiplierBpsAt(elapsed);
            if (cur >= flight.crashPointBps) {
                settleFlightLocked(player, flight, false, flight.crashPointBps);
            } else {
                settleFlightLocked(player, flight, true, Math.max(CrashMath.MIN_MULT_BPS, cur));
            }
        }
    }

    private void tickActiveFlights() {
        if (activeFlights.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (UUID playerId : List.copyOf(activeFlights.keySet())) {
            Flight flight = activeFlights.get(playerId);
            if (flight == null) {
                continue;
            }
            Player player = Bukkit.getPlayer(playerId);
            synchronized (flight) {
                if (flight.settled) {
                    continue;
                }
                long elapsed = Math.max(0L, now - flight.startedMs);
                int cur = CrashMath.multiplierBpsAt(elapsed);
                // Check auto-cashout strictly BEFORE crash check so tick quantization / lag never
                // turns a valid auto-cashout below crashPoint into a bust.
                if (flight.autoCashoutBps > 0
                        && flight.autoCashoutBps < flight.crashPointBps
                        && cur >= flight.autoCashoutBps) {
                    settleFlightLocked(player, flight, true, flight.autoCashoutBps);
                    continue;
                }
                if (cur >= flight.crashPointBps) {
                    settleFlightLocked(player, flight, false, flight.crashPointBps);
                    continue;
                }
                if (player != null && player.isOnline()) {
                    flight.tickCount++;
                    if (flight.tickCount % 3 == 0) {
                        CasinoJuice.playTickEscalation(player, cur);
                    }
                    long estPayout = CrashMath.payoutMinor(flight.stakeMinor, cur);
                    ActionBarOutbox.show("FuguGacha", player,
                            Component.text(
                                    "🚀 " + CrashMath.formatMult(cur)
                                            + "  現在払戻: "
                                            + BlackjackMath.formatMinor(estPayout, scale)
                                            + " コイン",
                                    cur >= 500 ? NamedTextColor.LIGHT_PURPLE : (cur >= 200 ? NamedTextColor.GOLD : NamedTextColor.AQUA),
                                    TextDecoration.BOLD));
                }
                eventSink.onFlightTick(playerId);
            }
        }
    }

    private void settleFlightLocked(Player player, Flight flight, boolean cashedOut, int exitMultBps) {
        if (flight.settled) {
            return;
        }
        flight.settled = true;
        settlingPlayers.add(flight.playerId);
        activeFlights.remove(flight.playerId, flight);
        dailyWagers.commit(flight.holdOp.value());
        recordHistory(flight.crashPointBps);

        long elapsed = Math.max(0L, System.currentTimeMillis() - flight.startedMs);
        long totalPayout = cashedOut ? CrashMath.payoutMinor(flight.stakeMinor, exitMultBps) : 0L;
        long profit = cashedOut ? CrashMath.profitMinor(flight.stakeMinor, exitMultBps) : 0L;
        boolean push = cashedOut && exitMultBps == CrashMath.MIN_MULT_BPS;

        long miniJackpot = 0L;
        if (cashedOut && exitMultBps >= CrashMath.MINI_JACKPOT_THRESHOLD_BPS && statsStore != null) {
            miniJackpot = statsStore.claimJackpotSlice(flight.playerId, 2500, 10_000L);
        }
        final long jpBonus = miniJackpot;
        final long finalPayout = totalPayout + jpBonus;
        final long finalProfit = profit + jpBonus;

        lastViews.put(
                flight.playerId,
                new CasinoWireCodec.CrashView(
                        cashedOut ? "CASHED_OUT" : "CRASHED",
                        cashedOut ? exitMultBps : flight.crashPointBps,
                        flight.crashPointBps,
                        flight.autoCashoutBps,
                        flight.stakeMinor,
                        elapsed,
                        recentHistory()));

        CompletableFuture<Void> chain;
        if (cashedOut) {
            chain =
                    requireOk(
                            flight.eco.currency.releaseHoldAsync(
                                    new CurrencyService.ReleaseRequest(
                                            new IdempotencyKey("crash-rel-" + flight.holdOp.value()),
                                            flight.holdOp,
                                            flight.eco.ctx)),
                            "crash-release");
            if (finalProfit > 0L) {
                chain =
                        chain.thenCompose(
                                ignored ->
                                        requireOk(
                                                flight.eco.currency.transferAsync(
                                                        new CurrencyService.TransferRequest(
                                                                new IdempotencyKey("crash-win-" + flight.roundId),
                                                                new PlayerId(treasury.toString()),
                                                                new PlayerId(flight.playerId.toString()),
                                                                Money.ofMinor(currencyId, finalProfit),
                                                                flight.eco.ctx,
                                                                "crash_win")),
                                                "crash-win-transfer"));
            }
        } else {
            chain =
                    requireOk(
                            flight.eco.currency.captureHoldAsync(
                                    new CurrencyService.CaptureRequest(
                                            new IdempotencyKey("crash-cap-" + flight.holdOp.value()),
                                            flight.holdOp,
                                            flight.eco.ctx)),
                            "crash-capture");
        }
        final CompletableFuture<Void> tracked = chain;
        inFlightSettlements.add(tracked);
        tracked.whenComplete(
                (ok, err) -> {
                    inFlightSettlements.remove(tracked);
                    settlingPlayers.remove(flight.playerId);
                    int streakNow = 0;
                    if (err != null) {
                        if (jpBonus > 0L && statsStore != null) {
                            statsStore.refundJackpotClaim(flight.playerId, jpBonus);
                        }
                        plugin.getLogger()
                                .log(Level.SEVERE, "crash settle failed player=" + flight.playerId, err);
                    } else if (statsStore != null) {
                        var upd = statsStore.recordRound(flight.playerId, flight.stakeMinor, totalPayout, push);
                        streakNow = upd.stats().currentStreak();
                        if (jpBonus > 0L) {
                            statsStore.recordBestPayout(flight.playerId, finalPayout);
                        }
                    }
                    final int finalStreak = streakNow;
                    runOnMain(
                            () -> {
                                Player online = Bukkit.getPlayer(flight.playerId);
                                CasinoJuice.Tier tier =
                                        cashedOut
                                                ? CasinoJuice.classifyWin(exitMultBps, jpBonus)
                                                : CasinoJuice.Tier.CRASH_BUST;
                                String title =
                                        cashedOut
                                                ? (jpBonus > 0L
                                                        ? "★ CRASH JACKPOT!! " + CrashMath.formatMult(exitMultBps)
                                                        : "🚀 利確成功! " + CrashMath.formatMult(exitMultBps))
                                                : "💥 CRASHED @ " + CrashMath.formatMult(flight.crashPointBps);
                                String sub =
                                        cashedOut
                                                ? "+" + BlackjackMath.formatMinor(finalPayout, scale) + " コイン"
                                                : "-" + BlackjackMath.formatMinor(flight.stakeMinor, scale) + " コイン";
                                if (online != null && online.isOnline()) {
                                    if (err != null) {
                                        online.sendMessage("§cクラッシュ精算エラーが発生しました");
                                    } else {
                                        CasinoJuice.playWinFx(
                                                plugin,
                                                online,
                                                tier,
                                                "CRASH",
                                                finalPayout,
                                                jpBonus,
                                                finalStreak,
                                                scale);
                                        online.sendMessage(
                                                cashedOut
                                                        ? "§a[CRASH] §f" + CrashMath.formatMult(exitMultBps) + " で利確！ 払戻 §e" + BlackjackMath.formatMinor(finalPayout, scale) + " コイン"
                                                        : "§c[CRASH] §f" + CrashMath.formatMult(flight.crashPointBps) + " でクラッシュ…");
                                    }
                                }
                                eventSink.onJuiceEvent(
                                        flight.playerId,
                                        tier,
                                        title,
                                        sub,
                                        finalPayout,
                                        cashedOut ? finalProfit : -flight.stakeMinor,
                                        jpBonus,
                                        cashedOut ? exitMultBps : flight.crashPointBps);
                                eventSink.onStateChanged(flight.playerId, title + " " + sub);
                            });
                });
    }

    private void recordHistory(int crashBps) {
        synchronized (recentCrashHistory) {
            recentCrashHistory.addFirst(crashBps);
            while (recentCrashHistory.size() > MAX_HISTORY) {
                recentCrashHistory.removeLast();
            }
        }
    }

    private void releaseOnShutdown(Flight flight) {
        try {
            CurrencyService.PostingResult res =
                    flight.eco.currency
                            .releaseHoldAsync(
                                    new CurrencyService.ReleaseRequest(
                                            new IdempotencyKey("crash-shutdown-rel-" + flight.holdOp.value()),
                                            flight.holdOp,
                                            flight.eco.ctx))
                            .get(3L, TimeUnit.SECONDS);
            if (isResultOk(res)) {
                dailyWagers.voidHold(flight.holdOp.value());
            }
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "crash shutdown release failed", ex);
        }
    }

    public void recoverOrphanHolds(Player player) {
        if (player == null || !plugin.isEnabled()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (activeFlights.containsKey(playerId)
                || startGuard.active(playerId)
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
                        plugin.getLogger().log(Level.FINE, "crash orphan scan skipped", ex);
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
                || activeFlights.containsKey(playerId)
                || startGuard.active(playerId)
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
                                    new IdempotencyKey("crash-orphan-rel-" + h.operationId().value()),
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
            player.sendMessage("§e[CRASH] §f" + msg);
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

    private static final class Flight {
        final UUID roundId;
        final UUID playerId;
        final long stakeMinor;
        final OperationId holdOp;
        final ActiveEconomy eco;
        final int crashPointBps;
        final int autoCashoutBps;
        final long startedMs;
        int tickCount;
        boolean settled;

        Flight(
                UUID roundId,
                UUID playerId,
                long stakeMinor,
                OperationId holdOp,
                ActiveEconomy eco,
                int crashPointBps,
                int autoCashoutBps,
                long startedMs) {
            this.roundId = roundId;
            this.playerId = playerId;
            this.stakeMinor = stakeMinor;
            this.holdOp = holdOp;
            this.eco = eco;
            this.crashPointBps = crashPointBps;
            this.autoCashoutBps = autoCashoutBps;
            this.startedMs = startedMs;
        }
    }
}
