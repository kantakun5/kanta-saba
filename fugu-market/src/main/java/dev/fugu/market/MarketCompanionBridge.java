package dev.fugu.market;

import dev.fugu.market.MarketWireCodec.CandleBar;
import dev.fugu.market.MarketWireCodec.DividendSummary;
import dev.fugu.market.MarketWireCodec.HoldingRow;
import dev.fugu.market.MarketWireCodec.InstrumentRow;
import dev.fugu.market.MarketWireCodec.MarketAction;
import dev.fugu.market.MarketWireCodec.MarketSnapshot;
import dev.fugu.market.MarketWireCodec.MarketToast;
import dev.fugu.market.MarketWireCodec.NewsRow;
import dev.fugu.market.MarketWireCodec.PendingRow;
import dev.fugu.market.MarketWireCodec.TradeRow;
import java.io.IOException;
import java.math.BigInteger;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Server-side Companion bridge for {@code FuguMarket} over {@code fugu:market_s2c} ({@code FMK1}),
 * {@code fugu:market_c2s} ({@code FMA1}), and {@code fugu:market_toast_s2c} ({@code FMN1}).
 *
 * <p>Detects Companion capability via {@code getListeningPluginChannels()} unless the player
 * opted into {@code /kabu classic}. Non-Companion players and bots keep the chest GUI and
 * ActionBar/chat fallback unchanged.
 */
public final class MarketCompanionBridge implements Listener, PluginMessageListener, MarketNews.Listener {
    private static final int MAX_CANDLES = 48;
    private static final int MAX_TRADES = 12;
    private static final int MAX_NEWS = 30;

    static final double RATE_BUCKET_CAPACITY = 5.0;
    static final double VIEW_REFILL_MS = 200.0;
    static final double TRADE_REFILL_MS = 100.0;

    static final class RateBucket {
        double viewTokens = RATE_BUCKET_CAPACITY;
        long lastViewRefillMs = 0L;
        double tradeTokens = RATE_BUCKET_CAPACITY;
        long lastTradeRefillMs = 0L;
    }

    static final class SessionState {
        String tab = "CHART";
        String selectedId = "FUGU";
        String fictionTimeframe = "10m";
        String notice = "";
        boolean open = true;
        boolean pushQueued = false;
    }

    private final JavaPlugin plugin;
    private final MarketBroker broker;
    private final MarketGui gui;
    private final MarketEconomy economy;
    private final Set<UUID> classicOptOut = ConcurrentHashMap.newKeySet();
    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, RateBucket> rateBuckets = new ConcurrentHashMap<>();
    private boolean broadcastRefreshQueued;

    public MarketCompanionBridge(
            JavaPlugin plugin, MarketBroker broker, MarketGui gui, MarketEconomy economy) {
        this.plugin = plugin;
        this.broker = broker;
        this.gui = gui;
        this.economy = economy;
    }

    public void start() {
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, MarketWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, MarketWireCodec.TOAST_S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .registerIncomingPluginChannel(plugin, MarketWireCodec.C2S_CHANNEL, this);
        broker.addNewsListener(this);
        broker.setNewsToastDeliverer(this::deliverToastIfCapable);
        broker.setNoticeListener(this::onBrokerNotice);
    }

    public void stop() {
        broker.removeNewsListener(this);
        broker.setNewsToastDeliverer(null);
        broker.setNoticeListener(null);
        plugin.getServer()
                .getMessenger()
                .unregisterOutgoingPluginChannel(plugin, MarketWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .unregisterOutgoingPluginChannel(plugin, MarketWireCodec.TOAST_S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .unregisterIncomingPluginChannel(plugin, MarketWireCodec.C2S_CHANNEL, this);
        sessions.clear();
        rateBuckets.clear();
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
        return isCompanionCapable(
                player != null && player.isOnline(),
                player != null && player.getListeningPluginChannels().contains(MarketWireCodec.S2C_CHANNEL),
                player != null && classicOptOut.contains(player.getUniqueId()));
    }

    static boolean isCompanionCapable(boolean online, boolean listeningMarketS2c, boolean classicOptedOut) {
        return online && listeningMarketS2c && !classicOptedOut;
    }

    public void openTerminal(Player player, String tab, String instrumentId) {
        if (player == null || !player.isOnline()) {
            return;
        }
        broker.refreshExpiredFxHalts();
        broker.remember(player.getUniqueId());
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        if (tab != null && !tab.isBlank()) {
            st.tab = normalizeTab(tab);
        }
        if (instrumentId != null && !instrumentId.isBlank()) {
            MarketCatalog.Def def = MarketCatalog.find(instrumentId);
            if (def != null) {
                st.selectedId = def.id();
            }
        }
        st.notice = "";
        pushSnapshot(player, st);
    }

    public void refreshOpenTerminals() {
        if (sessions.isEmpty() || !plugin.isEnabled() || broadcastRefreshQueued) {
            return;
        }
        broadcastRefreshQueued = true;
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            broadcastRefreshQueued = false;
                            if (!plugin.isEnabled() || sessions.isEmpty()) {
                                return;
                            }
                            for (Map.Entry<UUID, SessionState> entry : sessions.entrySet()) {
                                SessionState st = entry.getValue();
                                if (!st.open) {
                                    continue;
                                }
                                Player player = Bukkit.getPlayer(entry.getKey());
                                if (player == null || !player.isOnline()) {
                                    sessions.remove(entry.getKey());
                                    continue;
                                }
                                st.pushQueued = false;
                                pushSnapshot(player, st);
                            }
                        });
    }

    private void schedulePush(UUID playerId, SessionState st) {
        if (playerId == null || st == null || !st.open || st.pushQueued || !plugin.isEnabled()) {
            return;
        }
        st.pushQueued = true;
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            st.pushQueued = false;
                            if (!plugin.isEnabled() || !st.open || classicOptOut.contains(playerId)) {
                                return;
                            }
                            Player p = Bukkit.getPlayer(playerId);
                            if (p != null && p.isOnline()) {
                                pushSnapshot(p, st);
                            }
                        });
    }

    static boolean allowAction(RateBucket bucket, String type, long nowMs) {
        if ("CLOSE".equals(type)) {
            return true;
        }
        boolean tradeAction =
                "BUY".equals(type)
                        || "SELL".equals(type)
                        || "LIMIT_BUY".equals(type)
                        || "LIMIT_SELL".equals(type)
                        || "STOP_SELL".equals(type)
                        || "CANCEL_FX".equals(type)
                        || "CANCEL_LIMIT".equals(type);
        if (tradeAction) {
            if (bucket.lastTradeRefillMs <= 0L) {
                bucket.lastTradeRefillMs = nowMs;
                bucket.tradeTokens = RATE_BUCKET_CAPACITY;
            } else if (nowMs > bucket.lastTradeRefillMs) {
                bucket.tradeTokens =
                        Math.min(
                                RATE_BUCKET_CAPACITY,
                                bucket.tradeTokens + (nowMs - bucket.lastTradeRefillMs) / TRADE_REFILL_MS);
                bucket.lastTradeRefillMs = nowMs;
            }
            if (bucket.tradeTokens < 1.0) {
                return false;
            }
            bucket.tradeTokens -= 1.0;
            return true;
        }
        if (bucket.lastViewRefillMs <= 0L) {
            bucket.lastViewRefillMs = nowMs;
            bucket.viewTokens = RATE_BUCKET_CAPACITY;
        } else if (nowMs > bucket.lastViewRefillMs) {
            bucket.viewTokens =
                    Math.min(
                            RATE_BUCKET_CAPACITY,
                            bucket.viewTokens + (nowMs - bucket.lastViewRefillMs) / VIEW_REFILL_MS);
            bucket.lastViewRefillMs = nowMs;
        }
        if (bucket.viewTokens < 1.0) {
            return false;
        }
        bucket.viewTokens -= 1.0;
        return true;
    }

    @Override
    public void onNewsPublished(MarketNews.Entry entry) {
        if (entry == null) {
            return;
        }
        refreshOpenTerminals();
    }

    /**
     * Sends a Companion top-right NEWS toast if {@code playerId} is online and listening on
     * {@code fugu:market_toast_s2c}. Returns {@code true} when sent so {@link MarketBroker}
     * suppresses the duplicate non-mod ActionBar/chat broadcast.
     */
    boolean deliverToastIfCapable(UUID playerId, MarketNews.Entry entry) {
        if (playerId == null || entry == null || classicOptOut.contains(playerId)) {
            return false;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null
                || !player.isOnline()
                || !player.getListeningPluginChannels().contains(MarketWireCodec.TOAST_S2C_CHANNEL)) {
            return false;
        }
        try {
            MarketToast toast = toToast(entry);
            byte[] bytes = MarketWireCodec.encodeToastS2C(toast);
            player.sendPluginMessage(plugin, MarketWireCodec.TOAST_S2C_CHANNEL, bytes);
            return true;
        } catch (Exception ex) {
            plugin.getLogger().log(Level.FINE, "market_toast_s2c send failed", ex);
            return false;
        }
    }

    static MarketToast toToast(MarketNews.Entry entry) {
        String iconMaterial = toastIconMaterial(entry);
        return new MarketToast(
                entry.id(),
                entry.category().name(),
                entry.category().label(),
                entry.instrument(),
                iconMaterial,
                entry.severity().name(),
                entry.headline(),
                entry.detail(),
                entry.deltaBps(),
                entry.createdAtMs());
    }

    private static String toastIconMaterial(MarketNews.Entry entry) {
        if (entry.instrument() != null && !entry.instrument().isBlank()) {
            Material mat = MarketGui.icon(entry.instrument());
            if (mat != null) {
                return mat.name();
            }
        }
        return switch (entry.category()) {
            case DIVIDEND -> "GOLD_NUGGET";
            case EARNINGS -> "GOLD_INGOT";
            case BAND_HALT, FX_HALT -> "REDSTONE_TORCH";
            case REGIME -> "CLOCK";
            case FX -> "GOLD_INGOT";
            default -> "PAPER";
        };
    }

    private void onBrokerNotice(UUID playerId, String message) {
        if (playerId == null || message == null || message.isBlank()) {
            return;
        }
        SessionState st = sessions.get(playerId);
        if (st == null || !st.open) {
            return;
        }
        // Skip secondary fee-destination helper line so the primary trade confirmation stays visible.
        if (MarketTexts.feeDestination().equals(message)) {
            return;
        }
        st.notice = message;
        schedulePush(playerId, st);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        sessions.remove(id);
        rateBuckets.remove(id);
        classicOptOut.remove(id);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!MarketWireCodec.C2S_CHANNEL.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        if (!player.hasPermission("fugu.market.use")) {
            return;
        }
        MarketAction action;
        try {
            action = MarketWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "Invalid market_c2s packet from " + player.getName(), ex);
            return;
        }
        if (classicOptOut.contains(player.getUniqueId()) && !"CLOSE".equals(action.type())) {
            return;
        }
        handleAction(player, action);
    }

    private void handleAction(Player player, MarketAction action) {
        UUID playerId = player.getUniqueId();
        RateBucket bucket = rateBuckets.computeIfAbsent(playerId, k -> new RateBucket());
        if (!allowAction(bucket, action.type(), System.currentTimeMillis())) {
            return;
        }
        if ("CLOSE".equals(action.type())) {
            SessionState existing = sessions.remove(playerId);
            if (existing != null) {
                existing.open = false;
            }
            return;
        }
        SessionState st = sessions.computeIfAbsent(playerId, k -> new SessionState());
        switch (action.type()) {
            case "OPEN", "REFRESH" -> {
                st.open = true;
                schedulePush(playerId, st);
            }
            case "CLASSIC" -> {
                if (!classicOptOut.add(playerId)) {
                    return;
                }
                st.open = false;
                sessions.remove(playerId);
                sendClosedSnapshot(player, st);
                gui.openList(player);
            }
            case "SELECT" -> {
                MarketCatalog.Def def = MarketCatalog.find(action.instrumentId());
                if (def != null) {
                    st.selectedId = def.id();
                    st.notice = "";
                }
                st.open = true;
                schedulePush(playerId, st);
            }
            case "TAB" -> {
                st.tab = normalizeTab(action.arg());
                st.notice = "";
                st.open = true;
                schedulePush(playerId, st);
            }
            case "TIMEFRAME" -> {
                st.fictionTimeframe = normalizeTimeframe(action.arg());
                st.open = true;
                schedulePush(playerId, st);
            }
            case "TOGGLE_NEWS_NOTIFY" -> {
                Boolean next = broker.tryToggleNewsNotify(playerId);
                st.notice = next == null ? MarketTexts.economy() : MarketTexts.newsNotifyToggled(next);
                st.open = true;
                schedulePush(playerId, st);
            }
            case "BUY" -> {
                st.open = true;
                st.notice = "";
                broker.trade(
                        player,
                        action.instrumentId(),
                        MarketBook.Side.BUY,
                        action.amountCoins(),
                        Long.valueOf(action.generation()));
                schedulePush(playerId, st);
            }
            case "SELL" -> {
                st.open = true;
                st.notice = "";
                broker.trade(
                        player,
                        action.instrumentId(),
                        MarketBook.Side.SELL,
                        action.amountCoins(),
                        Long.valueOf(action.generation()));
                schedulePush(playerId, st);
            }
            case "LIMIT_BUY" -> submitLimit(player, st, MarketBook.LimitType.LIMIT_BUY, action);
            case "LIMIT_SELL" -> submitLimit(player, st, MarketBook.LimitType.LIMIT_SELL, action);
            case "STOP_SELL" -> submitLimit(player, st, MarketBook.LimitType.STOP_SELL, action);
            case "CANCEL_FX" -> {
                st.open = true;
                broker.cancelFxPending(player, action.arg());
                schedulePush(playerId, st);
            }
            case "CANCEL_LIMIT" -> {
                st.open = true;
                broker.cancelLimitOrder(player, action.arg());
                schedulePush(playerId, st);
            }
            default -> {}
        }
    }

    private void submitLimit(
            Player player, SessionState st, MarketBook.LimitType type, MarketAction action) {
        st.open = true;
        Long targetIndex = MarketCommand.parseTargetIndex(action.arg(), broker.rules().baseUnitMinor());
        if (targetIndex == null) {
            st.notice = MarketTexts.refuse(MarketBook.Refuse.LIMIT_BAD_TARGET);
            schedulePush(player.getUniqueId(), st);
            return;
        }
        st.notice = "";
        broker.placeLimitOrder(player, action.instrumentId(), type, action.amountCoins(), targetIndex);
        schedulePush(player.getUniqueId(), st);
    }

    private void sendClosedSnapshot(Player player, SessionState st) {
        if (!player.isOnline()
                || !player.getListeningPluginChannels().contains(MarketWireCodec.S2C_CHANNEL)) {
            return;
        }
        MarketSnapshot closed =
                new MarketSnapshot(
                        false,
                        st.tab,
                        st.selectedId,
                        st.fictionTimeframe,
                        broker.book().regime().name(),
                        broker.book().regime().label(),
                        0L,
                        2,
                        0L,
                        broker.rules().baseUnitMinor(),
                        broker.rules().feeBps(),
                        false,
                        "",
                        System.currentTimeMillis(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        new DividendSummary(true, 10, 12, 50_000L, 0L, 0, 0));
        try {
            player.sendPluginMessage(
                    plugin, MarketWireCodec.S2C_CHANNEL, MarketWireCodec.encodeSnapshotS2C(closed));
        } catch (Exception ex) {
            plugin.getLogger().log(Level.FINE, "market_s2c close send failed", ex);
        }
    }

    private void pushSnapshot(Player player, SessionState st) {
        if (player == null
                || !player.isOnline()
                || !player.getListeningPluginChannels().contains(MarketWireCodec.S2C_CHANNEL)) {
            return;
        }
        try {
            MarketSnapshot snap = buildSnapshot(player.getUniqueId(), st, System.currentTimeMillis());
            byte[] bytes = encodeSnapshotWithFallback(snap);
            player.sendPluginMessage(plugin, MarketWireCodec.S2C_CHANNEL, bytes);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "market_s2c snapshot send failed", ex);
        }
    }

    static byte[] encodeSnapshotWithFallback(MarketSnapshot snap) {
        try {
            return MarketWireCodec.encodeSnapshotS2C(snap);
        } catch (IllegalArgumentException oversized) {
            List<CandleBar> halfCandles =
                    snap.candles().size() > 1
                            ? snap.candles().subList(snap.candles().size() / 2, snap.candles().size())
                            : List.of();
            List<NewsRow> halfNews =
                    snap.news().size() > 1 ? snap.news().subList(0, snap.news().size() / 2) : List.of();
            MarketSnapshot trimmed = withTrimmedLists(snap, halfCandles, halfNews);
            try {
                return MarketWireCodec.encodeSnapshotS2C(trimmed);
            } catch (IllegalArgumentException stillOver) {
                return MarketWireCodec.encodeSnapshotS2C(withTrimmedLists(snap, List.of(), List.of()));
            }
        }
    }

    private static MarketSnapshot withTrimmedLists(
            MarketSnapshot s, List<CandleBar> candles, List<NewsRow> news) {
        return new MarketSnapshot(
                s.open(),
                s.tab(),
                s.selectedId(),
                s.timeframe(),
                s.regime(),
                s.regimeLabel(),
                s.balanceMinor(),
                s.currencyScale(),
                s.profitCapMinor(),
                s.baseUnitMinor(),
                s.feeBps(),
                s.newsNotifyEnabled(),
                s.notice(),
                s.serverTimeMs(),
                s.instruments(),
                candles,
                s.holdings(),
                s.pendings(),
                s.trades(),
                news,
                s.dividend());
    }

    MarketSnapshot buildSnapshot(UUID playerId, SessionState st, long nowMs) {
        MarketBook book = broker.book();
        MarketRules rules = broker.rules();
        long base = rules.baseUnitMinor();
        MarketCatalog.Def selectedDef = MarketCatalog.find(st.selectedId);
        if (selectedDef == null) {
            selectedDef = MarketCatalog.find("FUGU");
            if (selectedDef == null) {
                selectedDef = MarketCatalog.ALL.get(0);
            }
            st.selectedId = selectedDef.id();
        }
        String effectiveTf = MarketCatalog.isFx(selectedDef) ? "1d" : st.fictionTimeframe;

        List<InstrumentRow> instruments = new ArrayList<>(MarketCatalog.ALL.size());
        for (MarketCatalog.Def def : MarketCatalog.ALL) {
            instruments.add(buildInstrumentRow(playerId, def, book, rules, nowMs));
        }
        List<CandleBar> candles = buildCandles(selectedDef, effectiveTf, book, base);
        List<HoldingRow> holdings = buildHoldings(playerId, book, rules, nowMs);
        List<PendingRow> pendings = buildPendings(playerId, book, rules, nowMs);
        List<TradeRow> trades = buildTrades(playerId);
        List<NewsRow> news = buildNews();

        MarketBook.DividendEstimate divEst = book.estimateDailyDividend(playerId, nowMs, rules);
        DividendSummary dividend =
                new DividendSummary(
                        rules.dividendEnabled(),
                        rules.dividendYieldBps(),
                        rules.dividendMinHoldHours(),
                        rules.dividendDailyCapMinor(),
                        divEst.totalMinor(),
                        divEst.eligibleCount(),
                        divEst.pendingHoldCount());

        long balanceMinor = economy == null ? 0L : economy.balanceMinor(playerId);
        long profitCapMinor = broker.profitCapMinor(playerId, nowMs);
        boolean newsNotify = broker.isNewsNotifyEnabled(playerId);

        return new MarketSnapshot(
                st.open,
                st.tab,
                selectedDef.id(),
                effectiveTf,
                book.regime().name(),
                book.regime().label(),
                balanceMinor,
                2,
                profitCapMinor,
                base,
                rules.feeBps(),
                newsNotify,
                st.notice,
                nowMs,
                instruments,
                candles,
                holdings,
                pendings,
                trades,
                news,
                dividend);
    }

    private InstrumentRow buildInstrumentRow(
            UUID playerId, MarketCatalog.Def def, MarketBook book, MarketRules rules, long nowMs) {
        long base = rules.baseUnitMinor();
        MarketBook.Inst inst = book.instrument(def.id());
        long unitMinor = inst != null && inst.index > 0L ? MarketMath.unitMinor(base, inst.index) : 0L;
        long dayOpenUnit =
                inst != null && inst.dayOpen > 0L ? MarketMath.unitMinor(base, inst.dayOpen) : unitMinor;
        int changeBps = 0;
        String changeText = "0.0%";
        if (inst != null && inst.index > 0L && inst.dayOpen > 0L) {
            changeBps = Math.clamp(Math.round((inst.index - inst.dayOpen) * 10_000.0 / inst.dayOpen), Integer.MIN_VALUE, Integer.MAX_VALUE);
            changeText = MarketMath.formatChange(inst.dayOpen, inst.index);
        }
        boolean fx = MarketCatalog.isFx(def);
        String officialToken = inst == null ? "" : nonNull(inst.officialText);
        String officialDate = inst == null ? "" : nonNull(inst.lastRealObservationDate);
        String creditLine =
                !fx
                        ? MarketTexts.fiction()
                        : (def.kind() == MarketCatalog.Kind.FX_BOJ
                                ? MarketTexts.creditBoj()
                                : MarketTexts.creditEcb());
        boolean halted = false;
        String statusNote = "";
        if (inst != null) {
            MarketBook.Refuse gate = book.tradable(inst, nowMs, rules);
            if (gate == MarketBook.Refuse.BAND) {
                halted = true;
                statusNote = MarketTexts.bandHalt(inst.bandHaltUntilMs);
            } else if (gate == MarketBook.Refuse.HALTED) {
                halted = true;
                statusNote = MarketTexts.halted();
            } else if (gate == MarketBook.Refuse.STALE) {
                statusNote = MarketTexts.waiting();
            } else if (fx && book.usesFxCutoff(inst, rules)) {
                long cutoff = FxSchedule.nextCutoffMs(def.kind(), nowMs, rules);
                statusNote = MarketTexts.fxCutoffNotice(cutoff);
            } else if (inst.admin) {
                statusNote = MarketTexts.adminLabel();
            }
        }
        MarketBook.Pos pos = book.positionOf(playerId, def.id());
        long heldCost = pos == null ? 0L : pos.costMinor;
        long heldVal =
                pos != null && pos.unitsScaled > 0L && inst != null && inst.index > 0L
                        ? MarketMath.positionValueMinor(pos.unitsScaled, base, inst.index)
                        : heldCost;
        long heldPnl = heldVal - heldCost;
        Material icon = MarketGui.icon(def.id());
        return new InstrumentRow(
                def.id(),
                def.name(),
                icon == null ? "PAPER" : icon.name(),
                def.kind().name(),
                def.sector().label(),
                fx,
                unitMinor,
                dayOpenUnit,
                changeBps,
                changeText,
                officialToken,
                officialDate,
                creditLine,
                halted,
                statusNote,
                heldCost,
                heldVal,
                heldPnl,
                inst == null ? 0L : inst.generation);
    }

    List<CandleBar> buildCandles(
            MarketCatalog.Def def, String timeframe, MarketBook book, long baseUnitMinor) {
        MarketBook.Inst inst = book.instrument(def.id());
        if (MarketCatalog.isFx(def)) {
            return buildFxCandles(def, inst, baseUnitMinor);
        }
        return buildFictionCandles(def, timeframe, inst, baseUnitMinor);
    }

    private List<CandleBar> buildFxCandles(
            MarketCatalog.Def def, MarketBook.Inst inst, long baseUnitMinor) {
        long anchor = inst != null && inst.anchorRateScaled > 0L ? inst.anchorRateScaled : 0L;
        try {
            List<MarketStore.FxObservation> obs =
                    broker.store().listRecentFxObservations(def.id(), MAX_CANDLES);
            if (!obs.isEmpty() && anchor > 0L) {
                List<CandleBar> bars = new ArrayList<>(obs.size());
                long prevUnit = 0L;
                for (MarketStore.FxObservation row : obs) {
                    if (row.rateScaled() <= 0L) {
                        continue;
                    }
                    long idx = MarketMath.fxIndex(anchor, row.rateScaled());
                    long closeUnit = MarketMath.unitMinor(baseUnitMinor, idx);
                    long openUnit = prevUnit > 0L ? prevUnit : closeUnit;
                    long highUnit = Math.max(openUnit, closeUnit);
                    long lowUnit = Math.min(openUnit, closeUnit);
                    String dateLabel = shortDateLabel(row.observationDate());
                    bars.add(
                            new CandleBar(
                                    row.quotedAtMs(),
                                    dateLabel,
                                    openUnit,
                                    highUnit,
                                    lowUnit,
                                    closeUnit,
                                    0L,
                                    nonNull(row.token())));
                    prevUnit = closeUnit;
                }
                if (!bars.isEmpty()) {
                    return bars;
                }
            }
        } catch (IOException ex) {
            plugin.getLogger().log(Level.FINE, "fx observation chart read failed", ex);
        }
        return fallbackFromHistory(inst, baseUnitMinor);
    }

    private List<CandleBar> buildFictionCandles(
            MarketCatalog.Def def, String timeframe, MarketBook.Inst inst, long baseUnitMinor) {
        try {
            List<MarketStore.Candle> raw = broker.store().listRecentCandles(def.id(), timeframe, MAX_CANDLES);
            if (raw.size() >= 2) {
                List<CandleBar> bars = new ArrayList<>(raw.size());
                for (MarketStore.Candle c : raw) {
                    long o = MarketMath.unitMinor(baseUnitMinor, c.open());
                    long h = MarketMath.unitMinor(baseUnitMinor, c.high());
                    long l = MarketMath.unitMinor(baseUnitMinor, c.low());
                    long cl = MarketMath.unitMinor(baseUnitMinor, c.close());
                    long hi = Math.max(Math.max(o, cl), Math.max(h, l));
                    long lo = Math.min(Math.min(o, cl), Math.min(h, l));
                    bars.add(
                            new CandleBar(
                                    c.bucketStartMs(),
                                    formatBucketLabel(c.bucketStartMs(), timeframe),
                                    o,
                                    hi,
                                    lo,
                                    cl,
                                    c.volume(),
                                    ""));
                }
                return bars;
            }
        } catch (IOException ex) {
            plugin.getLogger().log(Level.FINE, "fiction candle chart read failed", ex);
        }
        return fallbackFromHistory(inst, baseUnitMinor);
    }

    private static List<CandleBar> fallbackFromHistory(MarketBook.Inst inst, long baseUnitMinor) {
        if (inst == null) {
            return List.of();
        }
        List<Long> hist = inst.history;
        if (hist == null || hist.isEmpty()) {
            if (inst.index <= 0L) {
                return List.of();
            }
            long u = MarketMath.unitMinor(baseUnitMinor, inst.index);
            return List.of(new CandleBar(inst.updatedAtMs, "現在", u, u, u, u, 0L, nonNull(inst.officialText)));
        }
        List<CandleBar> bars = new ArrayList<>(hist.size());
        long prev = 0L;
        for (int i = 0; i < hist.size(); i++) {
            long idx = hist.get(i);
            if (idx <= 0L) {
                continue;
            }
            long close = MarketMath.unitMinor(baseUnitMinor, idx);
            long open = prev > 0L ? prev : close;
            bars.add(
                    new CandleBar(
                            i,
                            "#" + (i + 1),
                            open,
                            Math.max(open, close),
                            Math.min(open, close),
                            close,
                            0L,
                            ""));
            prev = close;
        }
        return bars;
    }

    private List<HoldingRow> buildHoldings(
            UUID playerId, MarketBook book, MarketRules rules, long nowMs) {
        long base = rules.baseUnitMinor();
        long minHoldMs = (long) rules.dividendMinHoldHours() * 3_600_000L;
        int effectiveYieldBps =
                Math.max(0, (int) Math.round(rules.dividendYieldBps() * (book.regime().dividendPercent() / 100.0)));
        List<HoldingRow> out = new ArrayList<>();
        for (MarketBook.Pos pos : book.positionsOf(playerId)) {
            MarketCatalog.Def def = MarketCatalog.find(pos.instrument);
            MarketBook.Inst inst = book.instrument(pos.instrument);
            boolean fx = MarketCatalog.isFx(def);
            long val =
                    inst != null && inst.index > 0L
                            ? MarketMath.positionValueMinor(pos.unitsScaled, base, inst.index)
                            : pos.costMinor;
            long pnl = val - pos.costMinor;
            int pnlBps = pos.costMinor > 0L ? Math.clamp(Math.round(pnl * 10_000.0 / pos.costMinor), Integer.MIN_VALUE, Integer.MAX_VALUE) : 0;
            boolean eligible = false;
            int remainingHours = 0;
            long estDiv = 0L;
            if (!fx && rules.dividendEnabled() && effectiveYieldBps > 0) {
                long heldMs = pos.firstBoughtAtMs > 0L ? Math.max(0L, nowMs - pos.firstBoughtAtMs) : 0L;
                if (minHoldMs <= 0L || (pos.firstBoughtAtMs > 0L && heldMs >= minHoldMs)) {
                    eligible = true;
                    long basis = Math.max(0L, Math.min(pos.costMinor, val));
                    estDiv =
                            BigInteger.valueOf(basis)
                                    .multiply(BigInteger.valueOf(effectiveYieldBps))
                                    .divide(BigInteger.valueOf(10_000L))
                                    .longValue();
                } else {
                    long remMs = Math.max(0L, minHoldMs - heldMs);
                    remainingHours = (int) Math.max(1L, (remMs + 3_599_999L) / 3_600_000L);
                }
            }
            Material icon = MarketGui.icon(pos.instrument);
            out.add(
                    new HoldingRow(
                            pos.instrument,
                            def == null ? pos.instrument : def.name(),
                            icon == null ? "PAPER" : icon.name(),
                            fx,
                            pos.costMinor,
                            val,
                            pnl,
                            pnlBps,
                            estDiv,
                            eligible,
                            remainingHours));
        }
        return out;
    }

    private List<PendingRow> buildPendings(
            UUID playerId, MarketBook book, MarketRules rules, long nowMs) {
        long base = rules.baseUnitMinor();
        List<PendingRow> out = new ArrayList<>();
        for (MarketBook.FxPending p : book.openFxPendingForPlayer(playerId)) {
            MarketCatalog.Def def = MarketCatalog.find(p.instrument);
            String shortId = p.id.toString().substring(0, 8);
            boolean cancellable = nowMs < p.cutoffAtMs;
            out.add(
                    new PendingRow(
                            p.id.toString(),
                            shortId,
                            "FX",
                            p.instrument,
                            def == null ? p.instrument : def.name(),
                            p.side == MarketBook.Side.BUY ? "為替予約(買)" : "為替予約(売)",
                            p.amountMinor,
                            0L,
                            "次回公表値",
                            p.cutoffAtMs,
                            FxSchedule.formatJstShort(p.cutoffAtMs),
                            cancellable));
        }
        for (MarketBook.LimitOrder lo : book.openLimitOrdersForPlayer(playerId)) {
            MarketCatalog.Def def = MarketCatalog.find(lo.instrument);
            String shortId = lo.id.toString().substring(0, 8);
            long targetUnit = MarketMath.unitMinor(base, lo.targetIndex);
            String cond = lo.type == MarketBook.LimitType.LIMIT_SELL ? "以上" : "以下";
            out.add(
                    new PendingRow(
                            lo.id.toString(),
                            shortId,
                            "LIMIT",
                            lo.instrument,
                            def == null ? lo.instrument : def.name(),
                            MarketTexts.limitTypeLabel(lo.type),
                            lo.amountMinor,
                            targetUnit,
                            cond,
                            lo.expiresAtMs,
                            FxSchedule.formatJstShort(lo.expiresAtMs),
                            true));
        }
        return out;
    }

    private List<TradeRow> buildTrades(UUID playerId) {
        try {
            List<MarketStore.TradeRecord> rows = broker.store().listTradesForPlayer(playerId, MAX_TRADES);
            List<TradeRow> out = new ArrayList<>(rows.size());
            for (MarketStore.TradeRecord t : rows) {
                MarketCatalog.Def def = MarketCatalog.find(t.instrument());
                out.add(
                        new TradeRow(
                                t.id(),
                                t.instrument(),
                                def == null ? t.instrument() : def.name(),
                                t.side() == MarketBook.Side.BUY ? "買" : "売",
                                t.amountMinor(),
                                t.feeMinor(),
                                t.profitMinor(),
                                FxSchedule.formatJstShort(t.createdAtMs())));
            }
            return out;
        } catch (IOException ex) {
            return List.of();
        }
    }

    private List<NewsRow> buildNews() {
        try {
            List<MarketNews.Entry> rows = broker.store().listRecentNews(MAX_NEWS);
            List<NewsRow> out = new ArrayList<>(rows.size());
            for (MarketNews.Entry n : rows) {
                out.add(
                        new NewsRow(
                                n.id(),
                                n.category().name(),
                                n.category().label(),
                                n.instrument(),
                                n.severity().name(),
                                n.headline(),
                                n.detail(),
                                n.deltaBps(),
                                FxSchedule.formatJstShort(n.createdAtMs()),
                                n.createdAtMs()));
            }
            return out;
        } catch (IOException ex) {
            return List.of();
        }
    }

    private static String formatBucketLabel(long epochMs, String timeframe) {
        ZonedDateTime zdt = Instant.ofEpochMilli(epochMs).atZone(MarketDay.ZONE);
        if ("1d".equals(timeframe)) {
            return String.format(Locale.US, "%02d/%02d", zdt.getMonthValue(), zdt.getDayOfMonth());
        }
        return String.format(Locale.US, "%02d:%02d", zdt.getHour(), zdt.getMinute());
    }

    private static String shortDateLabel(String obsDate) {
        if (obsDate == null || obsDate.length() < 10) {
            return nonNull(obsDate);
        }
        return obsDate.substring(5, 7) + "/" + obsDate.substring(8, 10);
    }

    private static String normalizeTab(String raw) {
        if (raw == null || raw.isBlank()) {
            return "CHART";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "PORTFOLIO" -> "PORTFOLIO";
            case "ORDERS" -> "ORDERS";
            case "NEWS" -> "NEWS";
            default -> "CHART";
        };
    }

    private static String normalizeTimeframe(String raw) {
        if (raw == null || raw.isBlank()) {
            return "10m";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "1h" -> "1h";
            case "1d" -> "1d";
            default -> "10m";
        };
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
