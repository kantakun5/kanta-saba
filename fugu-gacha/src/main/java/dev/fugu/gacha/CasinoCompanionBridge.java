package dev.fugu.gacha;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.gacha.CasinoWireCodec.CasinoAction;
import dev.fugu.gacha.CasinoWireCodec.CasinoSnapshot;
import dev.fugu.gacha.CasinoWireCodec.JuiceEvent;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Server-side Companion Casino Lounge bridge over {@code fugu:casino_s2c} ({@code FCG1} v1) and
 * {@code fugu:casino_c2s} ({@code FCK1} v1).
 */
public final class CasinoCompanionBridge implements Listener, PluginMessageListener, CasinoEventSink {
    private static final long ACTION_COOLDOWN_MS = 140L;

    private static final class SessionState {
        boolean open;
        String activeGame = "LOBBY";
        long selectedBetMinor = 10_000L;
        String notice = "";
        long lastActionMs;
        long seq;
        JuiceEvent lastEvent = JuiceEvent.NONE;
        long cachedBalanceMinor;
        long cachedDailyRemMinor;
        long cachedDailyLimMinor;
        long cachedJackpotPoolMinor;
        CasinoStatsStore.PlayerStats cachedStats = CasinoStatsStore.PlayerStats.EMPTY;
        long cacheRefreshedMs;
    }

    private final JavaPlugin plugin;
    private final CasinoWagerGate wagerGate;
    private final CasinoStatsStore statsStore;
    private final CrashService crashService;
    private final RouletteService rouletteService;
    private final BlackjackService blackjackService;
    private final SlotService slotService;
    private final CoinflipService coinflipService;
    private final CurrencyId currencyId;
    private final int scale;
    private final Set<UUID> classicOptOut = ConcurrentHashMap.newKeySet();
    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final AtomicLong eventCounter = new AtomicLong(1L);
    private volatile Consumer<Player> vanillaOpenCallback = p -> {};
    private volatile Consumer<Player> vanillaRefreshCallback = p -> {};

    public CasinoCompanionBridge(
            JavaPlugin plugin,
            CasinoWagerGate wagerGate,
            CasinoStatsStore statsStore,
            CrashService crashService,
            RouletteService rouletteService,
            BlackjackService blackjackService,
            SlotService slotService,
            CoinflipService coinflipService) {
        this.plugin = plugin;
        this.wagerGate = wagerGate;
        this.statsStore = statsStore;
        this.crashService = crashService;
        this.rouletteService = rouletteService;
        this.blackjackService = blackjackService;
        this.slotService = slotService;
        this.coinflipService = coinflipService;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
    }

    public void setVanillaCallbacks(Consumer<Player> openCallback, Consumer<Player> refreshCallback) {
        this.vanillaOpenCallback = openCallback == null ? p -> {} : openCallback;
        this.vanillaRefreshCallback = refreshCallback == null ? p -> {} : refreshCallback;
    }

    public void start() {
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, CasinoWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .registerIncomingPluginChannel(plugin, CasinoWireCodec.C2S_CHANNEL, this);
    }

    public void stop() {
        plugin.getServer()
                .getMessenger()
                .unregisterOutgoingPluginChannel(plugin, CasinoWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .unregisterIncomingPluginChannel(plugin, CasinoWireCodec.C2S_CHANNEL, this);
        sessions.clear();
    }

    public boolean isClassic(UUID playerId) {
        return playerId != null && classicOptOut.contains(playerId);
    }

    public boolean toggleClassic(Player player) {
        if (player == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        if (classicOptOut.remove(id)) {
            return false;
        }
        classicOptOut.add(id);
        sessions.remove(id);
        return true;
    }

    public boolean isCompanionCapable(Player player) {
        return player != null
                && player.isOnline()
                && player.getListeningPluginChannels().contains(CasinoWireCodec.S2C_CHANNEL)
                && !classicOptOut.contains(player.getUniqueId());
    }

    public void open(Player player, String initialGame) {
        if (player == null || !player.isOnline()) {
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        st.activeGame = normalizeGame(initialGame);
        st.notice = "";
        pushSnapshot(player, st);
    }

    public void close(Player player) {
        if (player == null) {
            return;
        }
        SessionState st = sessions.get(player.getUniqueId());
        if (st != null) {
            st.open = false;
            if (player.isOnline()) {
                pushSnapshot(player, st);
            }
        }
    }

    public long selectedBetMinor(UUID playerId) {
        SessionState st = sessions.get(playerId);
        return st == null ? 10_000L : st.selectedBetMinor;
    }

    public void setSelectedBetMinor(UUID playerId, long betMinor) {
        SessionState st = sessions.computeIfAbsent(playerId, k -> new SessionState());
        st.selectedBetMinor = clampBet(betMinor);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public void onStateChanged(UUID playerId, String notice) {
        if (playerId == null) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        vanillaRefreshCallback.accept(player);
        SessionState st = sessions.get(playerId);
        if (st != null && st.open && isCompanionCapable(player)) {
            if (notice != null && !notice.isBlank()) {
                st.notice = notice;
            }
            pushSnapshot(player, st, true);
        }
    }

    @Override
    public void onFlightTick(UUID playerId) {
        if (playerId == null) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        // Only refresh vanilla CrashGui if open (avoid hitting CasinoHubGui SQLite queries at 10Hz).
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof CrashGui.Holder) {
            vanillaRefreshCallback.accept(player);
        }
        SessionState st = sessions.get(playerId);
        if (st != null && st.open && isCompanionCapable(player)) {
            // Lightweight push reusing cached balance/stats/jackpot (zero SQLite on 10Hz ticks).
            pushSnapshot(player, st, false);
        }
    }

    @Override
    public void onJuiceEvent(
            UUID playerId,
            CasinoJuice.Tier tier,
            String title,
            String subtitle,
            long payoutMinor,
            long profitMinor,
            long jackpotBonusMinor,
            int multiplierBps) {
        if (playerId == null) {
            return;
        }
        SessionState st = sessions.computeIfAbsent(playerId, k -> new SessionState());
        st.lastEvent =
                new JuiceEvent(
                        eventCounter.getAndIncrement(),
                        tier == null ? "NONE" : tier.name(),
                        title == null ? "" : title,
                        subtitle == null ? "" : subtitle,
                        payoutMinor,
                        profitMinor,
                        jackpotBonusMinor,
                        multiplierBps);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!CasinoWireCodec.C2S_CHANNEL.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        if (!player.hasPermission("fugu.casino.use")) {
            return;
        }
        final CasinoAction action;
        try {
            action = CasinoWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "bad casino_c2s from " + player.getName(), ex);
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        String verb = action.verb().trim().toUpperCase(Locale.ROOT);
        // Only bypass cooldown for genuine emergency Cashout (while flying) or Close (while open).
        if ("CLOSE".equals(verb) && !st.open) {
            return;
        }
        boolean emergencyCashout = "CRASH_CASHOUT".equals(verb) && crashService.isFlying(player.getUniqueId());
        boolean activeClose = "CLOSE".equals(verb) && st.open;
        long now = System.currentTimeMillis();
        if (!emergencyCashout && !activeClose) {
            if (now - st.lastActionMs < ACTION_COOLDOWN_MS) {
                return;
            }
            st.lastActionMs = now;
        }
        handleAction(player, st, verb, action.arg1(), action.arg2(), action.arg3());
    }

    private void handleAction(
            Player player, SessionState st, String verb, String arg1, long arg2, int arg3) {
        switch (verb) {
            case "OPEN_GAME" -> {
                st.open = true;
                st.activeGame = normalizeGame(arg1);
                st.notice = "";
                pushSnapshot(player, st);
            }
            case "SET_BET" -> {
                st.selectedBetMinor = computeAdjustedBet(player, st.selectedBetMinor, arg1, arg2);
                st.notice = "賭け金: " + BlackjackMath.formatMinor(st.selectedBetMinor, scale) + " コイン";
                pushSnapshot(player, st);
            }
            case "CRASH_START" -> {
                st.activeGame = "CRASH";
                long bet = arg2 > 0L ? clampBet(arg2) : st.selectedBetMinor;
                st.selectedBetMinor = bet;
                int auto = arg3 >= 0 ? arg3 : crashService.autoCashoutBps(player.getUniqueId());
                crashService.startRound(player, bet, auto);
            }
            case "CRASH_CASHOUT" -> crashService.cashout(player);
            case "CRASH_AUTO" -> crashService.setAutoCashoutBps(player, arg3);
            case "ROULETTE_SPIN" -> {
                st.activeGame = "ROULETTE";
                long bet = arg2 > 0L ? clampBet(arg2) : st.selectedBetMinor;
                st.selectedBetMinor = bet;
                RouletteMath.BetType betType = RouletteMath.BetType.parse(arg1);
                rouletteService.spin(player, betType, arg3, bet);
            }
            case "BJ_DEAL" -> {
                st.activeGame = "BLACKJACK";
                long bet = arg2 > 0L ? clampBet(arg2) : st.selectedBetMinor;
                st.selectedBetMinor = bet;
                blackjackService.deal(player, BlackjackMath.formatMinor(bet, scale));
            }
            case "BJ_HIT" -> blackjackService.hit(player);
            case "BJ_STAND" -> blackjackService.stand(player);
            case "BJ_DOUBLE" -> blackjackService.doubleDown(player);
            case "BJ_SURRENDER" -> blackjackService.surrender(player);
            case "BJ_INSURANCE" -> blackjackService.takeInsurance(player);
            case "BJ_NO_INSURANCE" -> blackjackService.declineInsurance(player);
            case "SLOT_SPIN" -> {
                st.activeGame = "SLOT";
                long bet = arg2 > 0L ? clampBet(arg2) : st.selectedBetMinor;
                st.selectedBetMinor = bet;
                slotService.spinFromCompanion(player, bet);
            }
            case "COINFLIP_SOLO" -> {
                st.activeGame = "COINFLIP";
                long bet = arg2 > 0L ? clampBet(arg2) : st.selectedBetMinor;
                st.selectedBetMinor = bet;
                boolean heads = arg3 == 0;
                coinflipService.playSolo(player, heads, bet);
            }
            case "COINFLIP_ACCEPT" -> coinflipService.accept(player);
            case "COINFLIP_DENY" -> coinflipService.deny(player);
            case "CLASSIC" -> {
                st.open = false;
                classicOptOut.add(player.getUniqueId());
                pushSnapshot(player, st);
                vanillaOpenCallback.accept(player);
            }
            case "CLOSE" -> {
                st.open = false;
                pushSnapshot(player, st);
            }
            case "PING" -> {
                if (st.open) {
                    pushSnapshot(player, st);
                }
            }
            default -> {}
        }
    }

    private long computeAdjustedBet(Player player, long current, String mode, long rawAmount) {
        String m = mode == null ? "" : mode.trim().toUpperCase(Locale.ROOT);
        if ("HALF".equals(m)) {
            return clampBet(current / 2L);
        }
        if ("DOUBLE".equals(m)) {
            return clampBet(current * 2L);
        }
        if ("MAX".equals(m)) {
            long bal = playerBalanceMinor(player);
            long rem = wagerGate.budget(player.getUniqueId()).remainingMinor();
            long cap = Math.min(maxConfiguredStake(), Math.min(bal, rem));
            return clampBet(cap);
        }
        return clampBet(rawAmount > 0L ? rawAmount : current);
    }

    private long clampBet(long minor) {
        long min = 10_000L;
        long max = maxConfiguredStake();
        return Math.max(min, Math.min(max, minor));
    }

    private long maxConfiguredStake() {
        return Math.max(10_000L, plugin.getConfig().getLong("slot-max-stake-minor", 1_000_000L));
    }

    public CasinoSnapshot buildSnapshot(Player player, SessionState st, boolean refreshEconomy) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        if (refreshEconomy || st.cacheRefreshedMs == 0L || (now - st.cacheRefreshedMs) > 2500L) {
            CasinoWagerGate.BudgetView budget = wagerGate.budget(id);
            st.cachedDailyRemMinor = budget.remainingMinor();
            st.cachedDailyLimMinor = budget.limitMinor();
            st.cachedStats =
                    statsStore == null ? CasinoStatsStore.PlayerStats.EMPTY : statsStore.getStats(id);
            st.cachedJackpotPoolMinor = statsStore == null ? 0L : statsStore.getJackpotPoolMinor();
            st.cachedBalanceMinor = playerBalanceMinor(player);
            st.cacheRefreshedMs = now;
        }
        CasinoStatsStore.PlayerStats stats = st.cachedStats;
        st.seq++;
        return new CasinoSnapshot(
                st.open,
                st.activeGame,
                st.seq,
                st.cachedBalanceMinor,
                st.cachedDailyRemMinor,
                st.cachedDailyLimMinor,
                st.selectedBetMinor,
                scale,
                st.cachedJackpotPoolMinor,
                stats.currentStreak(),
                stats.bestStreak(),
                stats.feverActive(),
                stats.wins(),
                stats.gamesPlayed(),
                stats.netProfitMinor(),
                stats.bestPayoutMinor(),
                st.lastEvent,
                crashService.view(id),
                rouletteService.view(id),
                blackjackService.companionView(id),
                slotService.companionView(id),
                coinflipService.companionView(id),
                st.notice);
    }

    private void pushSnapshot(Player player, SessionState st) {
        pushSnapshot(player, st, true);
    }

    private void pushSnapshot(Player player, SessionState st, boolean refreshEconomy) {
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            byte[] bytes = CasinoWireCodec.encodeSnapshotS2C(buildSnapshot(player, st, refreshEconomy));
            player.sendPluginMessage(plugin, CasinoWireCodec.S2C_CHANNEL, bytes);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "casino_s2c send skipped for " + player.getName(), ex);
        }
    }

    public long playerBalanceMinor(Player player) {
        if (player == null) {
            return 0L;
        }
        try {
            RegisteredServiceProvider<CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> ctrlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (curRsp == null || ctrlRsp == null) {
                return 0L;
            }
            ControlPlaneService.StatusResult status = ctrlRsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK || status.adoptedContext().isEmpty()) {
                return 0L;
            }
            ControlContext ctx = status.adoptedContext().get();
            CurrencyService.BalanceResult bal =
                    curRsp.getProvider()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(player.getUniqueId().toString()), currencyId, ctx));
            if (bal != null && bal.errorCode() == FuguErrorCode.OK && bal.balance().isPresent()) {
                return Math.max(0L, bal.balance().get().amountMinor());
            }
        } catch (RuntimeException ignored) {
            // best effort
        }
        return 0L;
    }

    static String normalizeGame(String raw) {
        if (raw == null || raw.isBlank()) {
            return "LOBBY";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "CRASH", "ROCKET" -> "CRASH";
            case "ROULETTE", "WHEEL", "RL" -> "ROULETTE";
            case "BLACKJACK", "BJ" -> "BLACKJACK";
            case "SLOT", "SLOTS" -> "SLOT";
            case "COINFLIP", "CF", "COIN" -> "COINFLIP";
            default -> "LOBBY";
        };
    }
}
