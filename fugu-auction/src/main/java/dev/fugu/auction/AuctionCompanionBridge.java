package dev.fugu.auction;

import dev.fugu.auction.AuctionWireCodec.AuctionAction;
import dev.fugu.auction.AuctionWireCodec.AuctionSnapshot;
import dev.fugu.auction.AuctionWireCodec.HistoryView;
import dev.fugu.auction.AuctionWireCodec.ListingView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Server-side Companion bridge for {@code FuguAuction} over {@code fugu:auction_s2c} ({@code FAH1})
 * and {@code fugu:auction_c2s} ({@code FAA1}), with per-player 150ms rate limit, off-main-thread
 * SQLite/balance snapshot assembly, and automatic classic chest GUI fallback.
 */
final class AuctionCompanionBridge implements Listener, PluginMessageListener {
    static final long RATE_LIMIT_MS = 150L;
    static final int COMPANION_PAGE_SIZE = 20;

    static final class SessionState {
        volatile String tab = AuctionHouseGui.TAB_BROWSE;
        volatile AuctionHouseItemInspector.Category category = AuctionHouseItemInspector.Category.ALL;
        volatile AuctionHouseStore.SortOrder sort = AuctionHouseStore.SortOrder.NEWEST;
        volatile String query = "";
        volatile int page = 0;
        volatile String notice = "";
        volatile boolean open = true;
        final AtomicBoolean pushQueued = new AtomicBoolean(false);
    }

    private record SnapshotRequest(
            UUID playerId,
            Player fallbackPlayer,
            SessionState state,
            boolean open,
            String tab,
            AuctionHouseItemInspector.Category category,
            AuctionHouseStore.SortOrder sort,
            String query,
            int page,
            String notice,
            boolean liveActive,
            String liveSummary) {}

    private final JavaPlugin plugin;
    private final AuctionHouseService house;
    private final AuctionHouseGui gui;
    private final AuctionService liveService;
    private final Logger logger;
    private final Executor mainExecutor;
    private final Executor asyncExecutor;
    private final Set<UUID> classicOptOut = ConcurrentHashMap.newKeySet();
    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastActionAtMs = new ConcurrentHashMap<>();
    private final AtomicBoolean broadcastRefreshQueued = new AtomicBoolean(false);

    AuctionCompanionBridge(
            JavaPlugin plugin,
            AuctionHouseService house,
            AuctionHouseGui gui,
            AuctionService liveService) {
        this(
                plugin,
                house,
                gui,
                liveService,
                plugin.getLogger(),
                task -> plugin.getServer().getScheduler().runTask(plugin, task),
                task -> plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task));
    }

    AuctionCompanionBridge(
            JavaPlugin plugin,
            AuctionHouseService house,
            AuctionHouseGui gui,
            AuctionService liveService,
            Logger logger,
            Executor mainExecutor,
            Executor asyncExecutor) {
        this.plugin = plugin;
        this.house = house;
        this.gui = gui;
        this.liveService = liveService;
        this.logger = logger == null ? Logger.getLogger("FuguAuctionBridge") : logger;
        this.mainExecutor = mainExecutor == null ? Runnable::run : mainExecutor;
        this.asyncExecutor = asyncExecutor == null ? Runnable::run : asyncExecutor;
    }

    void start() {
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, AuctionWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .registerIncomingPluginChannel(plugin, AuctionWireCodec.C2S_CHANNEL, this);
        house.setNoticeListener(this::onHouseNotice);
        house.setChangeListener(this::refreshOpenSessions);
    }

    void stop() {
        house.setNoticeListener(null);
        house.setChangeListener(null);
        if (plugin != null && plugin.getServer() != null) {
            plugin.getServer()
                    .getMessenger()
                    .unregisterOutgoingPluginChannel(plugin, AuctionWireCodec.S2C_CHANNEL);
            plugin.getServer()
                    .getMessenger()
                    .unregisterIncomingPluginChannel(plugin, AuctionWireCodec.C2S_CHANNEL, this);
        }
        broadcastRefreshQueued.set(false);
        sessions.clear();
        lastActionAtMs.clear();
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
            sendClosedSnapshot(player, st);
        }
        return true;
    }

    boolean isCompanionCapable(Player player) {
        return isCompanionCapable(
                player != null && player.isOnline(),
                player != null && player.getListeningPluginChannels().contains(AuctionWireCodec.S2C_CHANNEL),
                player != null && classicOptOut.contains(player.getUniqueId()));
    }

    static boolean isCompanionCapable(boolean online, boolean listeningS2c, boolean classicOptedOut) {
        return online && listeningS2c && !classicOptedOut;
    }

    static boolean allowAction(long lastMs, long nowMs, String type) {
        if ("CLOSE".equals(type)) {
            return true;
        }
        if (lastMs <= 0L) {
            return true;
        }
        return nowMs - lastMs >= RATE_LIMIT_MS;
    }

    void open(Player player, String tab, String query) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!house.isEnabled()) {
            player.sendMessage(AuctionTexts.personalText("オークションハウスは現在停止中です。"));
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        st.tab = normalizeTab(tab);
        if (query != null) {
            st.query = query.trim();
        }
        st.page = 0;
        st.notice = "";
        pushSnapshotAsync(player, st);
    }

    void refreshOpenSessions() {
        if (sessions.isEmpty() || !isPluginEnabled() || !broadcastRefreshQueued.compareAndSet(false, true)) {
            return;
        }
        mainExecutor.execute(
                () -> {
                    broadcastRefreshQueued.set(false);
                    if (!isPluginEnabled() || sessions.isEmpty()) {
                        return;
                    }
                    List<SnapshotRequest> requests = new ArrayList<>();
                    for (Map.Entry<UUID, SessionState> entry : sessions.entrySet()) {
                        UUID playerId = entry.getKey();
                        SessionState st = entry.getValue();
                        if (!st.open || classicOptOut.contains(playerId)) {
                            continue;
                        }
                        Player player = Bukkit.getServer() == null ? null : Bukkit.getPlayer(playerId);
                        if (player == null || !player.isOnline()) {
                            sessions.remove(playerId);
                            continue;
                        }
                        if (!player.getListeningPluginChannels().contains(AuctionWireCodec.S2C_CHANNEL)) {
                            continue;
                        }
                        st.pushQueued.set(false);
                        requests.add(captureRequest(player, st));
                    }
                    if (requests.isEmpty()) {
                        return;
                    }
                    asyncExecutor.execute(
                            () -> {
                                for (SnapshotRequest req : requests) {
                                    if (!isPluginEnabled() || !house.isEnabled()) {
                                        return;
                                    }
                                    buildAndDispatchOnMain(req);
                                }
                            });
                });
    }

    private void onHouseNotice(UUID playerId, String message) {
        if (playerId == null || message == null || message.isBlank()) {
            return;
        }
        SessionState st = sessions.get(playerId);
        if (st == null || !st.open) {
            return;
        }
        st.notice = message;
        schedulePush(playerId, st);
    }

    private void schedulePush(UUID playerId, SessionState st) {
        if (playerId == null
                || st == null
                || !st.open
                || !isPluginEnabled()
                || !st.pushQueued.compareAndSet(false, true)) {
            return;
        }
        mainExecutor.execute(
                () -> {
                    st.pushQueued.set(false);
                    if (!isPluginEnabled() || !st.open || classicOptOut.contains(playerId)) {
                        return;
                    }
                    Player p = Bukkit.getServer() == null ? null : Bukkit.getPlayer(playerId);
                    if (p != null && p.isOnline()) {
                        pushSnapshotAsync(p, st);
                    }
                });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        sessions.remove(id);
        lastActionAtMs.remove(id);
        classicOptOut.remove(id);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!AuctionWireCodec.C2S_CHANNEL.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        if (!player.hasPermission("fugu.auction.use") || !house.isEnabled()) {
            return;
        }
        AuctionAction action;
        try {
            action = AuctionWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            logger.log(Level.FINE, "Invalid auction_c2s packet from " + player.getName(), ex);
            return;
        }
        UUID playerId = player.getUniqueId();
        if (classicOptOut.contains(playerId) && !"CLOSE".equals(action.type())) {
            return;
        }
        long now = System.currentTimeMillis();
        long prev = lastActionAtMs.getOrDefault(playerId, 0L);
        if (!allowAction(prev, now, action.type())) {
            return;
        }
        if (!"CLOSE".equals(action.type())) {
            lastActionAtMs.put(playerId, now);
        }
        handleAction(player, action);
    }

    private void handleAction(Player player, AuctionAction action) {
        UUID playerId = player.getUniqueId();
        if ("CLOSE".equals(action.type())) {
            SessionState existing = sessions.remove(playerId);
            if (existing != null) {
                existing.open = false;
            }
            return;
        }
        SessionState st = sessions.computeIfAbsent(playerId, k -> new SessionState());
        switch (action.type()) {
            case "OPEN" -> {
                st.open = true;
                st.notice = "";
                schedulePush(playerId, st);
            }
            case "CLASSIC" -> {
                classicOptOut.add(playerId);
                st.open = false;
                sessions.remove(playerId);
                sendClosedSnapshot(player, st);
                gui.open(player, st.tab, st.category, st.sort, st.query, st.page);
            }
            case "TAB" -> {
                st.tab = normalizeTab(action.arg());
                st.page = 0;
                st.notice = "";
                st.open = true;
                schedulePush(playerId, st);
            }
            case "FILTER" -> {
                st.category = AuctionHouseItemInspector.Category.parse(action.arg());
                st.tab = AuctionHouseGui.TAB_BROWSE;
                st.page = 0;
                st.open = true;
                schedulePush(playerId, st);
            }
            case "SORT" -> {
                st.sort = AuctionHouseStore.SortOrder.parse(action.arg());
                st.page = 0;
                st.open = true;
                schedulePush(playerId, st);
            }
            case "SEARCH" -> {
                st.query = action.arg();
                st.tab = AuctionHouseGui.TAB_BROWSE;
                st.page = 0;
                st.open = true;
                schedulePush(playerId, st);
            }
            case "PAGE" -> {
                int parsedPage = parsePageArg(action.arg(), st.page);
                st.page = Math.max(0, parsedPage);
                st.open = true;
                schedulePush(playerId, st);
            }
            case "BID" -> {
                st.open = true;
                st.notice = "";
                house.placeBid(player, action.listingId(), action.amountMinor());
                schedulePush(playerId, st);
            }
            case "BUY_NOW" -> {
                st.open = true;
                st.notice = "";
                house.buyNow(player, action.listingId());
                schedulePush(playerId, st);
            }
            case "CANCEL" -> {
                st.open = true;
                st.notice = "";
                house.cancelListing(player, action.listingId());
                schedulePush(playerId, st);
            }
            case "CLAIM" -> {
                st.open = true;
                st.notice = "";
                house.claimPending(player);
                schedulePush(playerId, st);
            }
            case "POST" -> {
                st.open = true;
                st.notice = "";
                house.postListing(
                        player,
                        action.amountMinor(),
                        action.buyoutMinor(),
                        action.durationHours());
                schedulePush(playerId, st);
            }
            default -> {}
        }
    }

    private void pushSnapshotAsync(Player player, SessionState st) {
        if (!isPluginEnabled()
                || !player.isOnline()
                || !player.getListeningPluginChannels().contains(AuctionWireCodec.S2C_CHANNEL)) {
            return;
        }
        SnapshotRequest req = captureRequest(player, st);
        asyncExecutor.execute(() -> buildAndDispatchOnMain(req));
    }

    private SnapshotRequest captureRequest(Player player, SessionState st) {
        boolean liveActive = liveService != null && liveService.isLiveActive();
        String liveSummary = liveService == null ? "" : liveService.liveSummary();
        return new SnapshotRequest(
                player.getUniqueId(),
                player,
                st,
                st.open,
                st.tab,
                st.category,
                st.sort,
                st.query,
                st.page,
                st.notice,
                liveActive,
                liveSummary);
    }

    private void buildAndDispatchOnMain(SnapshotRequest req) {
        if (!isPluginEnabled() || !house.isEnabled()) {
            return;
        }
        final AuctionSnapshot snapshot;
        final byte[] payload;
        try {
            snapshot = buildSnapshotOffMain(req);
            payload = AuctionWireCodec.encodeSnapshotS2C(snapshot);
        } catch (Exception ex) {
            logger.log(Level.FINE, "auction_s2c async build failed", ex);
            return;
        }
        if (!isPluginEnabled() || !house.isEnabled()) {
            return;
        }
        try {
            mainExecutor.execute(
                    () -> {
                        if (!isPluginEnabled()
                            || !req.state().open
                            || classicOptOut.contains(req.playerId())
                            || sessions.get(req.playerId()) != req.state()) {
                        return;
                    }
                    req.state().page = snapshot.page();
                    Player target =
                            Bukkit.getServer() == null
                                    ? req.fallbackPlayer()
                                    : Bukkit.getPlayer(req.playerId());
                    if (target == null
                            || !target.isOnline()
                            || !target.getListeningPluginChannels().contains(AuctionWireCodec.S2C_CHANNEL)) {
                        return;
                    }
                        try {
                            target.sendPluginMessage(plugin, AuctionWireCodec.S2C_CHANNEL, payload);
                        } catch (Exception ex) {
                            logger.log(Level.FINE, "auction_s2c send failed", ex);
                        }
                    });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "auction_s2c main dispatch skipped", ex);
        }
    }

    private void sendClosedSnapshot(Player player, SessionState st) {
        if (!player.isOnline()
                || !player.getListeningPluginChannels().contains(AuctionWireCodec.S2C_CHANNEL)) {
            return;
        }
        AuctionSnapshot closed =
                new AuctionSnapshot(
                        false,
                        st.tab,
                        st.category.name(),
                        st.sort.name(),
                        st.query,
                        st.page,
                        1,
                        0L,
                        house.config().scale(),
                        0,
                        0,
                        house.config().maxListingsPerPlayer(),
                        house.config().taxPercent(),
                        false,
                        "",
                        "",
                        List.of(),
                        List.of());
        try {
            player.sendPluginMessage(
                    plugin, AuctionWireCodec.S2C_CHANNEL, AuctionWireCodec.encodeSnapshotS2C(closed));
        } catch (Exception ex) {
            logger.log(Level.FINE, "auction_s2c close send failed", ex);
        }
    }

    private AuctionSnapshot buildSnapshotOffMain(SnapshotRequest req) throws IOException {
        UUID playerId = req.playerId();
        long now = System.currentTimeMillis();
        int scale = house.config().scale();
        long balance = house.economy().balanceMinor(playerId).orElse(0L);
        int pendingCount = house.pendingCount(playerId);
        int myActiveCount = house.store().countActiveBySeller(playerId);

        List<ListingView> listingViews = new ArrayList<>();
        List<HistoryView> historyViews = new ArrayList<>();
        int totalPages = 1;
        int page = 0;

        if (AuctionHouseGui.TAB_HISTORY.equals(req.tab())) {
            List<AuctionHouseStore.HistoryEntry> history =
                    house.store().listRecentHistory(AuctionHouseStore.MAX_HISTORY_QUERY);
            totalPages = Math.max(1, (history.size() + COMPANION_PAGE_SIZE - 1) / COMPANION_PAGE_SIZE);
            page = Math.max(0, Math.min(req.page(), totalPages - 1));
            int start = page * COMPANION_PAGE_SIZE;
            for (int i = 0; i < COMPANION_PAGE_SIZE && start + i < history.size(); i++) {
                AuctionHouseStore.HistoryEntry h = history.get(start + i);
                historyViews.add(
                        new HistoryView(
                                h.displayName(),
                                h.material(),
                                h.amount(),
                                h.sellerName(),
                                h.buyerName(),
                                h.priceMinor(),
                                h.buyout(),
                                h.settledAtMs()));
            }
        } else {
            List<AuctionHouseStore.ListingSummary> rows =
                    AuctionHouseGui.TAB_MINE.equals(req.tab())
                            ? house.store().listActiveSummariesBySeller(playerId)
                            : house.store().queryActiveSummaries(req.category(), req.query(), req.sort());
            totalPages = Math.max(1, (rows.size() + COMPANION_PAGE_SIZE - 1) / COMPANION_PAGE_SIZE);
            page = Math.max(0, Math.min(req.page(), totalPages - 1));
            int start = page * COMPANION_PAGE_SIZE;
            for (int i = 0; i < COMPANION_PAGE_SIZE && start + i < rows.size(); i++) {
                AuctionHouseStore.ListingSummary l = rows.get(start + i);
                long minNext =
                        AuctionHouseService.minNextBidMinor(
                                l.startMinor(),
                                l.currentBidMinor(),
                                l.bidCount(),
                                house.config().minBidIncrementBps(),
                                scale);
                long remSec = Math.max(0L, (l.endsAtMs() - now + 999L) / 1000L);
                listingViews.add(
                        new ListingView(
                                l.id(),
                                l.shortId(),
                                l.sellerName(),
                                playerId.equals(l.sellerUuid()),
                                l.material(),
                                l.displayName(),
                                l.category(),
                                l.amount(),
                                l.enchantSummary(),
                                l.affixSummary(),
                                l.cursed(),
                                l.startMinor(),
                                l.currentBidMinor(),
                                minNext,
                                l.buyoutMinor(),
                                l.bidderName() == null ? "" : l.bidderName(),
                                l.bidCount(),
                                remSec));
            }
        }

        return new AuctionSnapshot(
                req.open(),
                req.tab(),
                req.category().name(),
                req.sort().name(),
                req.query(),
                page,
                totalPages,
                balance,
                scale,
                pendingCount,
                myActiveCount,
                house.config().maxListingsPerPlayer(),
                house.config().taxPercent(),
                req.liveActive(),
                req.liveSummary(),
                req.notice(),
                listingViews,
                historyViews);
    }

    private boolean isPluginEnabled() {
        return plugin == null || plugin.isEnabled();
    }

    private static int parsePageArg(String arg, int fallback) {
        if (arg == null || arg.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(arg.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static String normalizeTab(String raw) {
        if (raw == null || raw.isBlank()) {
            return AuctionHouseGui.TAB_BROWSE;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case AuctionHouseGui.TAB_MINE -> AuctionHouseGui.TAB_MINE;
            case AuctionHouseGui.TAB_HISTORY -> AuctionHouseGui.TAB_HISTORY;
            default -> AuctionHouseGui.TAB_BROWSE;
        };
    }
}
