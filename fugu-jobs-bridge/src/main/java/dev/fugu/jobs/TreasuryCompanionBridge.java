package dev.fugu.jobs;

import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.jobs.TreasuryWireCodec.Action;
import dev.fugu.jobs.TreasuryWireCodec.BracketView;
import dev.fugu.jobs.TreasuryWireCodec.RedemptionView;
import dev.fugu.jobs.TreasuryWireCodec.Snapshot;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;

/**
 * Server-side Companion bridge for {@code /tax} & {@code /treasury} over {@code fugu:treasury_s2c}
 * ({@code FTR1}) and {@code fugu:treasury_c2s} ({@code FTA1}). Offloads SQLite + balance reads off
 * the main thread, strictly checks {@code fugu.treasury.admin} on every mutating action, and
 * preserves zero-inflation guarantees and classic chat fallback.
 */
final class TreasuryCompanionBridge implements Listener, PluginMessageListener {
    static final long RATE_LIMIT_MS = 150L;
    static final String ADMIN_PERM = "fugu.treasury.admin";

    static final class SessionState {
        volatile String tab = TreasuryWireCodec.TAB_OVERVIEW;
        volatile String notice = "";
        volatile boolean noticeError = false;
        volatile boolean open = true;
        final AtomicLong snapshotSeq = new AtomicLong();
    }

    interface PacketPort {
        void sendPacket(Player player, byte[] payload);

        List<String> onlinePlayerNames();

        Player findOnlinePlayer(String exactName);

        void showClassicChat(Player player);
    }

    private final JobsBridgePlugin plugin;
    private final JobsTaxSettings taxSettings;
    private final TreasuryService treasuryService;
    private final Supplier<JobsDailyIncomeService> incomeSupplier;
    private final Logger logger;
    private final Executor mainExecutor;
    private final Executor asyncExecutor;
    private final PacketPort packetPort;
    private final LongSupplier clockMs;

    private final Set<UUID> classicOptOut = ConcurrentHashMap.newKeySet();
    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastActionMs = new ConcurrentHashMap<>();

    TreasuryCompanionBridge(
            JobsBridgePlugin plugin,
            JobsTaxSettings taxSettings,
            TreasuryService treasuryService) {
        this(
                plugin,
                taxSettings,
                treasuryService,
                TreasuryCompanionBridge::defaultIncomeService,
                plugin.getLogger(),
                task -> {
                    if (plugin.isEnabled()) {
                        plugin.getServer().getScheduler().runTask(plugin, task);
                    }
                },
                task -> {
                    if (plugin.isEnabled()) {
                        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task);
                    }
                },
                new BukkitPacketPort(plugin, taxSettings, treasuryService),
                System::currentTimeMillis);
    }

    TreasuryCompanionBridge(
            JobsBridgePlugin plugin,
            JobsTaxSettings taxSettings,
            TreasuryService treasuryService,
            Supplier<JobsDailyIncomeService> incomeSupplier,
            Logger logger,
            Executor mainExecutor,
            Executor asyncExecutor,
            PacketPort packetPort,
            LongSupplier clockMs) {
        this.plugin = plugin;
        this.taxSettings = taxSettings;
        this.treasuryService = treasuryService;
        this.incomeSupplier = incomeSupplier != null ? incomeSupplier : () -> null;
        this.logger = logger != null ? logger : Logger.getLogger("TreasuryCompanionBridge");
        this.mainExecutor = mainExecutor != null ? mainExecutor : Runnable::run;
        this.asyncExecutor = asyncExecutor != null ? asyncExecutor : Runnable::run;
        this.packetPort = packetPort;
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
    }

    void start() {
        if (plugin == null || plugin.getServer() == null) {
            return;
        }
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, TreasuryWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .registerIncomingPluginChannel(plugin, TreasuryWireCodec.C2S_CHANNEL, this);
    }

    void stop() {
        if (plugin != null && plugin.getServer() != null) {
            plugin.getServer()
                    .getMessenger()
                    .unregisterOutgoingPluginChannel(plugin, TreasuryWireCodec.S2C_CHANNEL);
            plugin.getServer()
                    .getMessenger()
                    .unregisterIncomingPluginChannel(plugin, TreasuryWireCodec.C2S_CHANNEL, this);
        }
        sessions.clear();
        lastActionMs.clear();
        classicOptOut.clear();
    }

    boolean isClassic(UUID playerId) {
        return playerId != null && classicOptOut.contains(playerId);
    }

    boolean toggleClassic(Player player) {
        if (player == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        if (classicOptOut.remove(id)) {
            return false;
        }
        classicOptOut.add(id);
        SessionState st = sessions.remove(id);
        if (st != null) {
            st.open = false;
            st.snapshotSeq.incrementAndGet();
            sendClosedSnapshot(player);
        }
        return true;
    }

    boolean isCompanionCapable(Player player) {
        return player != null
                && player.isOnline()
                && !classicOptOut.contains(player.getUniqueId())
                && player.getListeningPluginChannels().contains(TreasuryWireCodec.S2C_CHANNEL);
    }

    void open(Player player, String requestedTab) {
        if (player == null) {
            return;
        }
        boolean isAdmin = player.hasPermission(ADMIN_PERM);
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        st.tab = normalizeTab(requestedTab, isAdmin);
        st.notice = "";
        st.noticeError = false;
        pushSnapshot(player, st);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            UUID id = event.getPlayer().getUniqueId();
            SessionState removed = sessions.remove(id);
            if (removed != null) {
                removed.open = false;
                removed.snapshotSeq.incrementAndGet();
            }
            lastActionMs.remove(id);
            classicOptOut.remove(id);
        }
    }

    @Override
    public void onPluginMessageReceived(
            @NotNull String channel, @NotNull Player player, byte @NotNull [] message) {
        if (!TreasuryWireCodec.C2S_CHANNEL.equals(channel) || player == null) {
            return;
        }
        Action action;
        try {
            action = TreasuryWireCodec.decodeActionC2S(message);
        } catch (IOException ex) {
            logger.log(Level.FINE, "Rejected invalid treasury_c2s packet from " + player.getName(), ex);
            return;
        }
        handleAction(player, action);
    }

    void handleAction(Player player, Action action) {
        if (player == null || action == null || !action.isValid()) {
            return;
        }
        UUID pid = player.getUniqueId();
        if (TreasuryWireCodec.ACT_CLOSE.equals(action.action())) {
            SessionState removed = sessions.remove(pid);
            if (removed != null) {
                removed.open = false;
                removed.snapshotSeq.incrementAndGet();
            }
            return;
        }
        boolean isAdmin = player.hasPermission(ADMIN_PERM);
        boolean hasBasePerm =
                isAdmin
                        || player.hasPermission("fugu.tax.use")
                        || player.hasPermission("fugu.treasury.use");
        if (!player.isOnline() || classicOptOut.contains(pid) || !hasBasePerm) {
            return;
        }
        long now = clockMs.getAsLong();
        Long prev = lastActionMs.get(pid);
        if (prev != null && now - prev >= 0L && now - prev < RATE_LIMIT_MS) {
            return;
        }
        lastActionMs.put(pid, now);
        SessionState st = sessions.computeIfAbsent(pid, k -> new SessionState());
        st.open = true;
        switch (action.action()) {
            case TreasuryWireCodec.ACT_OPEN_TAB -> {
                st.tab = normalizeTab(action.tab(), isAdmin);
                st.notice = "";
                st.noticeError = false;
                pushSnapshot(player, st);
            }
            case TreasuryWireCodec.ACT_REFRESH -> {
                st.notice = "";
                st.noticeError = false;
                pushSnapshot(player, st);
            }
            case TreasuryWireCodec.ACT_OPEN_CLASSIC -> {
                st.open = false;
                st.snapshotSeq.incrementAndGet();
                sessions.remove(pid);
                sendClosedSnapshot(player);
                if (packetPort != null) {
                    packetPort.showClassicChat(player);
                }
            }
            case TreasuryWireCodec.ACT_ADMIN_DIVIDEND -> handleAdminDividend(player, st, action, isAdmin);
            case TreasuryWireCodec.ACT_ADMIN_BOOST_START -> handleAdminBoostStart(player, st, action, isAdmin);
            case TreasuryWireCodec.ACT_ADMIN_BOOST_STOP -> handleAdminBoostStop(player, st, isAdmin);
            case TreasuryWireCodec.ACT_ADMIN_GRANT -> handleAdminGrant(player, st, action, isAdmin);
            case TreasuryWireCodec.ACT_ADMIN_BURN -> handleAdminBurn(player, st, action, isAdmin);
            case TreasuryWireCodec.ACT_ADMIN_AUTO_SET -> handleAdminAutoSet(player, st, action, isAdmin);
            default -> {}
        }
    }

    private boolean requireAdmin(Player player, SessionState st, boolean isAdmin, String actionName) {
        if (isAdmin) {
            return true;
        }
        logger.warning(
                "Denied non-admin treasury action " + actionName + " from player " + player.getName());
        st.tab = TreasuryWireCodec.TAB_OVERVIEW;
        st.notice = "この操作には管理者権限（fugu.treasury.admin）が必要です";
        st.noticeError = true;
        pushSnapshot(player, st);
        return false;
    }

    private void handleAdminDividend(Player player, SessionState st, Action action, boolean isAdmin) {
        if (!requireAdmin(player, st, isAdmin, action.action()) || treasuryService == null) {
            return;
        }
        treasuryService
                .executeDividend(player.getName(), action.amountMinor())
                .thenAccept(res -> finishAdminOutcome(player, st, res));
    }

    private void handleAdminBoostStart(Player player, SessionState st, Action action, boolean isAdmin) {
        if (!requireAdmin(player, st, isAdmin, action.action()) || treasuryService == null) {
            return;
        }
        treasuryService
                .activateBoost(
                        player.getName(),
                        action.amountMinor(),
                        action.intParam1(),
                        action.intParam2())
                .thenAccept(res -> finishAdminOutcome(player, st, res));
    }

    private void handleAdminBoostStop(Player player, SessionState st, boolean isAdmin) {
        if (!requireAdmin(player, st, isAdmin, TreasuryWireCodec.ACT_ADMIN_BOOST_STOP)
                || treasuryService == null) {
            return;
        }
        asyncExecutor.execute(
                () -> {
                    TreasuryService.ActionOutcome res = treasuryService.stopBoost(player.getName());
                    finishAdminOutcome(player, st, res);
                });
    }

    private void handleAdminGrant(Player player, SessionState st, Action action, boolean isAdmin) {
        if (!requireAdmin(player, st, isAdmin, action.action()) || treasuryService == null) {
            return;
        }
        Player target = packetPort != null ? packetPort.findOnlinePlayer(action.targetName()) : null;
        if (target == null) {
            st.notice = "プレイヤーがオンラインではありません: " + action.targetName();
            st.noticeError = true;
            pushSnapshot(player, st);
            return;
        }
        treasuryService
                .executeGrant(
                        player.getName(),
                        target.getUniqueId(),
                        target.getName(),
                        action.amountMinor(),
                        action.note())
                .whenComplete((res, err) -> finishAdminOutcome(player, st, err == null ? res : null));
    }

    private void handleAdminBurn(Player player, SessionState st, Action action, boolean isAdmin) {
        if (!requireAdmin(player, st, isAdmin, action.action()) || treasuryService == null) {
            return;
        }
        treasuryService
                .executeBurn(player.getName(), action.amountMinor(), action.note())
                .whenComplete((res, err) -> finishAdminOutcome(player, st, err == null ? res : null));
    }

    private void handleAdminAutoSet(Player player, SessionState st, Action action, boolean isAdmin) {
        if (!requireAdmin(player, st, isAdmin, action.action()) || treasuryService == null) {
            return;
        }
        TreasurySettings.AutoMode mode =
                TreasurySettings.AutoMode.parse(action.targetName(), null);
        long threshold = action.amountMinor() > 0L ? action.amountMinor() : -1L;
        boolean enabled = action.boolParam();
        asyncExecutor.execute(
                () -> {
                    TreasuryStateStore.AutoTriggerState updated =
                            treasuryService.stateStore().updateAutoState(enabled, mode, threshold);
                    String msg =
                            "自動還元を更新: "
                                    + (updated.enabled() ? "ON" : "OFF")
                                    + " ("
                                    + updated.mode().label()
                                    + " / 閾値 "
                                    + JobsTaxMessages.coins(updated.thresholdMinor(), treasuryService.scale())
                                    + ")";
                    finishAdminOutcome(player, st, new TreasuryService.ActionOutcome(true, msg, 0L, 1));
                });
    }

    private void finishAdminOutcome(
            Player player, SessionState st, TreasuryService.ActionOutcome res) {
        UUID pid = player.getUniqueId();
        mainExecutor.execute(
                () -> {
                    if ((plugin != null && !plugin.isEnabled())
                            || !player.isOnline()
                            || sessions.get(pid) != st
                            || !st.open
                            || classicOptOut.contains(pid)) {
                        return;
                    }
                    String msg = res == null ? "処理に失敗しました" : stripColor(res.message());
                    st.notice = msg;
                    st.noticeError = res == null || !res.ok();
                    pushSnapshot(player, st);
                });
    }

    void pushSnapshot(Player player, SessionState st) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        boolean isAdmin = player.hasPermission(ADMIN_PERM);
        String activeTab = normalizeTab(st.tab, isAdmin);
        st.tab = activeTab;
        String notice = st.notice;
        boolean noticeError = st.noticeError;
        List<String> onlinePlayers =
                isAdmin && packetPort != null ? packetPort.onlinePlayerNames() : List.of();
        JobsDailyIncomeService income = incomeSupplier.get();
        final long seq = st.snapshotSeq.incrementAndGet();

        asyncExecutor.execute(
                () -> {
                    Instant now = Instant.ofEpochMilli(clockMs.getAsLong());
                    long grossMinor = 0L;
                    long taxMinor = 0L;
                    long resetSeconds = 0L;
                    if (income != null) {
                        try {
                            String day = income.dayKey(now);
                            JobsDailyIncomeService.Snapshot incSnap = income.get(playerId.toString(), day);
                            if (incSnap != null) {
                                grossMinor = Math.max(0L, incSnap.grossMinor());
                                taxMinor = Math.max(0L, incSnap.taxMinor());
                            }
                            Instant rollover = income.nextRollover(now);
                            if (rollover != null) {
                                resetSeconds = Math.max(0L, Duration.between(now, rollover).getSeconds());
                            }
                        } catch (RuntimeException ex) {
                            logger.log(Level.FINE, "Treasury UI daily income read failed", ex);
                        }
                    }

                    List<JobsBracketTax.Bracket> rawBrackets = taxSettings.brackets();
                    int activeIdx = JobsTaxPanelBuilder.activeBracketIndex(grossMinor, rawBrackets);
                    int activeRateBps =
                            (taxSettings.enabled() && activeIdx >= 0 && activeIdx < rawBrackets.size())
                                    ? rawBrackets.get(activeIdx).rateBps()
                                    : 0;
                    JobsBracketTax.NextStage next =
                            taxSettings.enabled()
                                    ? JobsBracketTax.nextStage(grossMinor, rawBrackets)
                                    : null;
                    long nextRem = next != null ? next.remainingMinor() : -1L;
                    int nextRate = next != null ? next.nextRateBps() : 0;

                    List<BracketView> bracketViews = new ArrayList<>(rawBrackets.size());
                    for (JobsBracketTax.Bracket b : rawBrackets) {
                        bracketViews.add(new BracketView(b.upToMinorInclusive(), b.rateBps()));
                    }

                    OptionalLong balOpt =
                            treasuryService != null
                                    ? treasuryService.readBalanceSync()
                                    : OptionalLong.empty();
                    TreasurySettings tCfg =
                            treasuryService != null
                                    ? treasuryService.settings()
                                    : TreasurySettings.defaults(taxSettings.scale());
                    Optional<TreasuryStateStore.ActiveBoost> boostOpt =
                            treasuryService != null ? treasuryService.activeBoost() : Optional.empty();
                    TreasuryStateStore.AutoTriggerState auto =
                            treasuryService != null
                                    ? treasuryService.stateStore().autoState()
                                    : new TreasuryStateStore.AutoTriggerState(
                                            false,
                                            TreasurySettings.AutoMode.BOOST,
                                            tCfg.autoThresholdMinor(),
                                            0L);
                    List<TreasuryStateStore.RedemptionRecord> rawHist =
                            treasuryService != null
                                    ? treasuryService.stateStore().recentRedemptions(20)
                                    : List.of();
                    List<RedemptionView> histViews = new ArrayList<>(rawHist.size());
                    for (TreasuryStateStore.RedemptionRecord r : rawHist) {
                        histViews.add(
                                new RedemptionView(
                                        r.atMs(), r.mode(), r.amountMinor(), r.detail(), r.actor()));
                    }

                    long nowMs = now.toEpochMilli();
                    boolean boostActive = boostOpt.isPresent();
                    TreasuryStateStore.ActiveBoost boost = boostOpt.orElse(null);

                    Snapshot snap =
                            new Snapshot(
                                    true,
                                    isAdmin,
                                    taxSettings.enabled(),
                                    balOpt.isPresent(),
                                    boostActive,
                                    auto.enabled(),
                                    noticeError,
                                    activeTab,
                                    taxSettings.scale(),
                                    grossMinor,
                                    taxMinor,
                                    activeIdx,
                                    activeRateBps,
                                    nextRem,
                                    nextRate,
                                    resetSeconds,
                                    taxSettings.treasuryShareBps(),
                                    bracketViews,
                                    balOpt.orElse(0L),
                                    tCfg.goalMinor(),
                                    boost != null ? boost.bonusBps() : 0,
                                    boost != null ? boost.budgetMinor() : 0L,
                                    boost != null ? boost.spentMinor() : 0L,
                                    boost != null ? boost.remainingMinutes(nowMs) : 0L,
                                    boost != null ? boost.startedBy() : "",
                                    auto.mode().key(),
                                    auto.thresholdMinor(),
                                    tCfg.defaultDividendMinor(),
                                    tCfg.defaultBoostBudgetMinor(),
                                    tCfg.defaultBoostBonusBps(),
                                    tCfg.defaultBoostDurationMinutes(),
                                    JobsTaxMessages.serverTaxSummaryLine(),
                                    notice,
                                    histViews,
                                    onlinePlayers);
                    try {
                        byte[] encoded = TreasuryWireCodec.encodeSnapshotS2C(snap);
                        mainExecutor.execute(
                                () -> {
                                    if ((plugin == null || plugin.isEnabled())
                                            && player.isOnline()
                                            && packetPort != null
                                            && sessions.get(playerId) == st
                                            && st.open
                                            && !classicOptOut.contains(playerId)
                                            && st.snapshotSeq.get() == seq) {
                                        packetPort.sendPacket(player, encoded);
                                    }
                                });
                    } catch (IOException ex) {
                        logger.log(Level.WARNING, "Failed to encode Treasury S2C snapshot", ex);
                    }
                });
    }

    private void sendClosedSnapshot(Player player) {
        if (player == null || !player.isOnline() || packetPort == null) {
            return;
        }
        Snapshot closed =
                new Snapshot(
                        false,
                        false,
                        taxSettings.enabled(),
                        false,
                        false,
                        false,
                        false,
                        TreasuryWireCodec.TAB_OVERVIEW,
                        taxSettings.scale(),
                        0L,
                        0L,
                        0,
                        0,
                        -1L,
                        0,
                        0L,
                        taxSettings.treasuryShareBps(),
                        List.of(),
                        0L,
                        0L,
                        0,
                        0L,
                        0L,
                        0L,
                        "",
                        "boost",
                        0L,
                        0L,
                        0L,
                        2500,
                        60,
                        "",
                        "",
                        List.of(),
                        List.of());
        try {
            packetPort.sendPacket(player, TreasuryWireCodec.encodeSnapshotS2C(closed));
        } catch (IOException ex) {
            logger.log(Level.FINE, "Failed to send closed Treasury snapshot", ex);
        }
    }

    private static String normalizeTab(String raw, boolean isAdmin) {
        if (TreasuryWireCodec.TAB_HISTORY.equalsIgnoreCase(raw)) {
            return TreasuryWireCodec.TAB_HISTORY;
        }
        if (isAdmin && TreasuryWireCodec.TAB_ADMIN.equalsIgnoreCase(raw)) {
            return TreasuryWireCodec.TAB_ADMIN;
        }
        return TreasuryWireCodec.TAB_OVERVIEW;
    }

    private static String stripColor(String raw) {
        return raw == null ? "" : raw.replaceAll("§.", "");
    }

    private static JobsDailyIncomeService defaultIncomeService() {
        if (Bukkit.getServer() == null) {
            return null;
        }
        RegisteredServiceProvider<JobsDailyIncomeService> rsp =
                Bukkit.getServicesManager().getRegistration(JobsDailyIncomeService.class);
        return rsp == null ? null : rsp.getProvider();
    }

    private static final class BukkitPacketPort implements PacketPort {
        private final JobsBridgePlugin plugin;
        private final JobsTaxSettings taxSettings;
        private final TreasuryService treasuryService;

        private BukkitPacketPort(
                JobsBridgePlugin plugin,
                JobsTaxSettings taxSettings,
                TreasuryService treasuryService) {
            this.plugin = plugin;
            this.taxSettings = taxSettings;
            this.treasuryService = treasuryService;
        }

        @Override
        public void sendPacket(Player player, byte[] payload) {
            player.sendPluginMessage(plugin, TreasuryWireCodec.S2C_CHANNEL, payload);
        }

        @Override
        public List<String> onlinePlayerNames() {
            if (Bukkit.getServer() == null) {
                return List.of();
            }
            List<String> names = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                names.add(p.getName());
            }
            return names;
        }

        @Override
        public Player findOnlinePlayer(String exactName) {
            if (exactName == null || exactName.isBlank() || Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getPlayerExact(exactName);
        }

        @Override
        public void showClassicChat(Player player) {
            JobsTaxCommand.show(plugin, taxSettings, treasuryService, player);
        }
    }
}
