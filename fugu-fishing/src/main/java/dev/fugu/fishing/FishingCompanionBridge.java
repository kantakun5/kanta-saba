package dev.fugu.fishing;

import dev.fugu.fishing.FishingWireCodec.DexEntry;
import dev.fugu.fishing.FishingWireCodec.DisplayEntry;
import dev.fugu.fishing.FishingWireCodec.FishingAction;
import dev.fugu.fishing.FishingWireCodec.FishingSnapshot;
import dev.fugu.fishing.FishingWireCodec.InventoryFishEntry;
import dev.fugu.fishing.FishingWireCodec.MilestoneEntry;
import dev.fugu.fishing.FishingWireCodec.ShopItemEntry;
import dev.fugu.fishing.FishingWireCodec.TourneyState;
import dev.fugu.fishing.FishingWireCodec.TourneyTopEntry;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Server-side Companion bridge for {@code FuguFishing} over {@code fugu:fishing_s2c} ({@code FFI1})
 * and {@code fugu:fishing_c2s} ({@code FFA1}), with token-bucket rate limiting, 1-tick push
 * coalescing, and automatic fallback to {@link FishingChestGui}.
 */
public final class FishingCompanionBridge implements Listener, PluginMessageListener {
    static final double RATE_BUCKET_CAPACITY = 8.0;
    static final double VIEW_REFILL_MS = 120.0;
    static final double ACTION_REFILL_MS = 150.0;

    static final class RateBucket {
        double viewTokens = RATE_BUCKET_CAPACITY;
        long lastViewRefillMs = 0L;
        double actionTokens = RATE_BUCKET_CAPACITY;
        long lastActionRefillMs = 0L;
    }

    static final class SessionState {
        String tab = FishingSnapshot.TAB_DEX;
        String selectedFishId = "";
        String rarityFilter = FishingSnapshot.FILTER_ALL;
        String notice = "";
        String noticeTone = FishingSnapshot.TONE_INFO;
        boolean open = true;
        boolean pushQueued = false;
    }

    private final JavaPlugin plugin;
    private final FishingConfig config;
    private final FishingDatabase database;
    private final FishingEconomy economy;
    private final FishingGameplayService gameplayService;
    private final FishingTournamentService tourneyService;
    private final FishDisplayManager displayManager;
    private final NaburaService naburaService;
    private final FishingChestGui chestGui;

    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, RateBucket> rateBuckets = new ConcurrentHashMap<>();
    private final AtomicLong generationCounter = new AtomicLong(1L);

    public FishingCompanionBridge(
            JavaPlugin plugin,
            FishingConfig config,
            FishingDatabase database,
            FishingEconomy economy,
            FishingGameplayService gameplayService,
            FishingTournamentService tourneyService,
            FishDisplayManager displayManager,
            NaburaService naburaService,
            FishingChestGui chestGui) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.database = Objects.requireNonNull(database, "database");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.gameplayService = Objects.requireNonNull(gameplayService, "gameplayService");
        this.tourneyService = Objects.requireNonNull(tourneyService, "tourneyService");
        this.displayManager = Objects.requireNonNull(displayManager, "displayManager");
        this.naburaService = Objects.requireNonNull(naburaService, "naburaService");
        this.chestGui = Objects.requireNonNull(chestGui, "chestGui");
    }

    public void start() {
        var messenger = plugin.getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(plugin, FishingWireCodec.S2C_CHANNEL);
        messenger.registerIncomingPluginChannel(plugin, FishingWireCodec.C2S_CHANNEL, this);
    }

    public void stop() {
        var messenger = plugin.getServer().getMessenger();
        messenger.unregisterOutgoingPluginChannel(plugin, FishingWireCodec.S2C_CHANNEL);
        messenger.unregisterIncomingPluginChannel(plugin, FishingWireCodec.C2S_CHANNEL, this);
        sessions.clear();
        rateBuckets.clear();
    }

    public boolean isCompanionCapable(Player player) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        boolean listening = player.getListeningPluginChannels().contains(FishingWireCodec.S2C_CHANNEL);
        boolean classic = gameplayService.getPrefs(player.getUniqueId()).classicUi();
        return isCompanionCapable(true, listening, classic);
    }

    static boolean isCompanionCapable(boolean online, boolean listeningS2c, boolean classicPreferred) {
        return online && listeningS2c && !classicPreferred;
    }

    public void openUi(Player player, String tab) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (isCompanionCapable(player)) {
            openTerminal(player, tab, null);
        } else {
            chestGui.open(player, tab);
        }
    }

    public void openTerminal(Player player, String tab, String selectFishId) {
        if (player == null || !player.isOnline()) {
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        if (tab != null && !tab.isBlank()) {
            st.tab = FishingSnapshot.normalizeTab(tab);
        }
        if (selectFishId != null && !selectFishId.isBlank()) {
            st.selectedFishId = selectFishId.trim();
        }
        st.notice = "";
        st.noticeTone = FishingSnapshot.TONE_INFO;
        if (!pushSnapshot(player, st)) {
            sessions.remove(player.getUniqueId());
            chestGui.open(player, st.tab);
        }
    }

    public void closeTerminal(Player player) {
        if (player == null) {
            return;
        }
        SessionState st = sessions.remove(player.getUniqueId());
        if (st != null) {
            st.open = false;
        }
        sendClosedSnapshot(player, st == null ? new SessionState() : st);
    }

    public void notifyPlayerUpdated(UUID playerId) {
        if (playerId == null || !plugin.isEnabled()) {
            return;
        }
        SessionState st = sessions.get(playerId);
        if (st != null && st.open) {
            schedulePush(playerId, st);
        }
    }

    public void notifyAllOpenSessions() {
        if (!plugin.isEnabled()) {
            return;
        }
        for (Map.Entry<UUID, SessionState> e : sessions.entrySet()) {
            if (e.getValue().open) {
                schedulePush(e.getKey(), e.getValue());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        sessions.remove(id);
        rateBuckets.remove(id);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!FishingWireCodec.C2S_CHANNEL.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        if (!player.hasPermission("fugu.fishing.use")) {
            return;
        }
        FishingAction action;
        try {
            action = FishingWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "Invalid fishing_c2s packet from " + player.getName(), ex);
            return;
        }
        if (gameplayService.getPrefs(player.getUniqueId()).classicUi()
                && !FishingAction.CLOSE.equals(action.type())) {
            return;
        }
        handleAction(player, action);
    }

    private void handleAction(Player player, FishingAction action) {
        UUID playerId = player.getUniqueId();
        RateBucket bucket = rateBuckets.computeIfAbsent(playerId, k -> new RateBucket());
        if (!allowAction(bucket, action.type(), System.currentTimeMillis())) {
            return;
        }
        if (FishingAction.CLOSE.equals(action.type())) {
            SessionState existing = sessions.remove(playerId);
            if (existing != null) {
                existing.open = false;
            }
            return;
        }
        SessionState st = sessions.get(playerId);
        if (st == null || !st.open) {
            if (FishingAction.REFRESH.equals(action.type()) && isCompanionCapable(player)) {
                openTerminal(player, FishingSnapshot.TAB_DEX, null);
            }
            return;
        }
        switch (action.type()) {
            case FishingAction.SELECT_TAB -> {
                st.tab = FishingSnapshot.normalizeTab(action.arg());
                st.notice = "";
                st.noticeTone = FishingSnapshot.TONE_INFO;
                schedulePush(playerId, st);
            }
            case FishingAction.SELECT_FISH -> {
                if (FishCatalog.find(action.arg()).isPresent()) {
                    st.selectedFishId = action.arg().trim();
                    st.notice = "";
                    st.noticeTone = FishingSnapshot.TONE_INFO;
                    schedulePush(playerId, st);
                }
            }
            case FishingAction.SET_FILTER -> {
                st.rarityFilter = FishingSnapshot.normalizeFilter(action.arg());
                st.notice = "";
                st.noticeTone = FishingSnapshot.TONE_INFO;
                schedulePush(playerId, st);
            }
            case FishingAction.SELL_SLOT -> {
                int slot = parseIntSafe(action.arg(), -1);
                var res = gameplayService.sellSlot(player, slot);
                st.notice = res.message();
                st.noticeTone = res.tone();
                schedulePush(playerId, st);
            }
            case FishingAction.SELL_ALL -> {
                var res = gameplayService.sellAll(player);
                st.notice = res.message();
                st.noticeTone = res.tone();
                schedulePush(playerId, st);
            }
            case FishingAction.BUY_ITEM -> {
                var res = gameplayService.buyShopItem(player, action.arg());
                st.notice = res.message();
                st.noticeTone = res.tone();
                schedulePush(playerId, st);
            }
            case FishingAction.CLAIM_MILESTONE -> {
                int count = parseIntSafe(action.arg(), -1);
                var res = gameplayService.claimMilestone(player, count);
                st.notice = res.message();
                st.noticeTone = res.tone();
                schedulePush(playerId, st);
            }
            case FishingAction.VOTE_TOURNEY -> {
                var res = tourneyService.voteToStart(player);
                st.notice = res.message();
                st.noticeTone = res.accepted() ? FishingSnapshot.TONE_OK : FishingSnapshot.TONE_WARN;
                schedulePush(playerId, st);
            }
            case FishingAction.TOGGLE_MINIGAME -> {
                Boolean target =
                        "ON".equalsIgnoreCase(action.arg())
                                ? Boolean.TRUE
                                : ("OFF".equalsIgnoreCase(action.arg()) ? Boolean.FALSE : null);
                boolean next = gameplayService.toggleMinigame(playerId, target);
                st.notice = "引き上げミニゲームを " + (next ? "ON" : "OFF") + " にしました";
                st.noticeTone = FishingSnapshot.TONE_INFO;
                schedulePush(playerId, st);
            }
            case FishingAction.OPEN_CLASSIC -> {
                gameplayService.setClassicUi(playerId, true);
                String prevTab = st.tab;
                st.open = false;
                sessions.remove(playerId);
                sendClosedSnapshot(player, st);
                chestGui.open(player, prevTab);
            }
            case FishingAction.REFRESH -> schedulePush(playerId, st);
            default -> {}
        }
    }

    private void schedulePush(UUID playerId, SessionState st) {
        if (playerId == null || st == null || !st.open || st.pushQueued || !plugin.isEnabled()) {
            return;
        }
        st.pushQueued = true;
        Bukkit.getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            st.pushQueued = false;
                            if (!plugin.isEnabled()
                                    || !st.open
                                    || gameplayService.getPrefs(playerId).classicUi()) {
                                return;
                            }
                            Player p = Bukkit.getPlayer(playerId);
                            if (p != null && p.isOnline()) {
                                if (!pushSnapshot(p, st)) {
                                    sessions.remove(playerId);
                                    chestGui.open(p, st.tab);
                                }
                            }
                        });
    }

    private void sendClosedSnapshot(Player player, SessionState st) {
        if (!player.isOnline()
                || !player.getListeningPluginChannels().contains(FishingWireCodec.S2C_CHANNEL)) {
            return;
        }
        FishingSnapshot closed =
                new FishingSnapshot(
                        false,
                        generationCounter.getAndIncrement(),
                        st.tab,
                        st.selectedFishId,
                        st.rarityFilter,
                        "",
                        FishingSnapshot.TONE_INFO,
                        0L,
                        0L,
                        config.dailySellLimitCoins(),
                        0,
                        FishCatalog.TOTAL_SPECIES,
                        0,
                        true,
                        false,
                        "",
                        "",
                        0,
                        false,
                        0,
                        config.maxDisplaysPerPlayer(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        TourneyState.EMPTY,
                        List.of());
        try {
            player.sendPluginMessage(
                    plugin, FishingWireCodec.S2C_CHANNEL, FishingWireCodec.encodeSnapshotS2C(closed));
        } catch (Exception ex) {
            plugin.getLogger().log(Level.FINE, "fishing_s2c close send failed", ex);
        }
    }

    private boolean pushSnapshot(Player player, SessionState st) {
        if (player == null
                || !player.isOnline()
                || !player.getListeningPluginChannels().contains(FishingWireCodec.S2C_CHANNEL)) {
            return false;
        }
        try {
            FishingSnapshot snap = buildSnapshot(player, st);
            byte[] bytes = FishingWireCodec.encodeSnapshotS2C(snap);
            player.sendPluginMessage(plugin, FishingWireCodec.S2C_CHANNEL, bytes);
            return true;
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "fishing_s2c snapshot send failed, falling back to chest GUI", ex);
            return false;
        }
    }

    FishingSnapshot buildSnapshot(Player player, SessionState st) {
        UUID playerId = player.getUniqueId();
        FishingDatabase.PlayerPrefs prefs = gameplayService.getPrefs(playerId);
        Map<String, FishingDatabase.DexEntry> dexMap = Map.of();
        Map<String, FishingDatabase.WorldRecord> recordsMap = Map.of();
        Set<Integer> claimedMilestones = Set.of();
        long dailySoldCoins = 0L;
        int totalCaught = 0;
        try {
            dexMap = database.getPlayerDex(playerId);
            recordsMap = database.getAllWorldRecords();
            claimedMilestones = database.getClaimedMilestones(playerId);
            dailySoldCoins =
                    config.minorToCoins(
                            database.getDailySoldMinor(playerId, FishingDatabase.dayKey(Instant.now())));
            totalCaught = database.countTotalCaught(playerId);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed reading fishing snapshot DB data", ex);
        }

        List<DexEntry> dexEntries = new ArrayList<>(FishCatalog.TOTAL_SPECIES);
        String selectedId = st.selectedFishId == null ? "" : st.selectedFishId;
        boolean selectedValid = false;
        for (FishSpecies sp : FishCatalog.all()) {
            FishingDatabase.DexEntry de = dexMap.get(sp.id());
            FishingDatabase.WorldRecord wr = recordsMap.get(sp.id());
            boolean discovered = de != null;
            dexEntries.add(
                    new DexEntry(
                            sp.id(),
                            sp.jaName(),
                            sp.rarity().name(),
                            sp.material().name(),
                            sp.habitatSummaryJa(),
                            sp.timeAndWeatherHintJa(),
                            discovered,
                            discovered ? de.caughtCount() : 0,
                            discovered ? de.bestSizeCm() : 0.0,
                            sp.basePriceCoins(),
                            wr == null ? "" : wr.holderName(),
                            wr == null ? 0.0 : wr.sizeCm()));
            if (!selectedId.isEmpty() && selectedId.equalsIgnoreCase(sp.id())) {
                selectedValid = true;
            }
        }
        if (!selectedValid && !dexEntries.isEmpty()) {
            selectedId = dexEntries.get(0).fishId();
            st.selectedFishId = selectedId;
        }

        List<FishingGameplayService.InventoryFishSlot> invSlots = gameplayService.listInventoryFish(player);
        List<InventoryFishEntry> invEntries = new ArrayList<>(invSlots.size());
        for (FishingGameplayService.InventoryFishSlot s : invSlots) {
            invEntries.add(
                    new InventoryFishEntry(
                            s.slot(),
                            s.species().id(),
                            s.species().jaName(),
                            s.species().rarity().name(),
                            s.species().material().name(),
                            s.fish().sizeCm(),
                            s.fish().weightKg(),
                            s.sellCoins(),
                            s.fish().catcherName()));
        }

        List<ShopItemEntry> shopEntries = new ArrayList<>();
        for (FishingShopCatalog.ShopItem item : FishingShopCatalog.all()) {
            shopEntries.add(
                    new ShopItemEntry(
                            item.id(),
                            item.jaName(),
                            item.category(),
                            item.material().name(),
                            item.priceCoins(),
                            item.bundleCount(),
                            item.description()));
        }

        int discoveredCount = dexMap.size();
        List<MilestoneEntry> milestoneEntries = new ArrayList<>();
        for (Map.Entry<Integer, Long> m : config.milestones().entrySet()) {
            int count = m.getKey();
            long rewardCoins = m.getValue();
            boolean claimed = claimedMilestones.contains(count);
            boolean claimable = !claimed && discoveredCount >= count;
            milestoneEntries.add(
                    new MilestoneEntry(
                            count, rewardCoins, config.milestoneTitle(count), claimed, claimable));
        }

        FishingTournamentService.TourneyStatus ts = tourneyService.statusFor(playerId);
        List<TourneyTopEntry> topEntries = new ArrayList<>();
        for (FishingTournamentService.LeaderboardEntry e : ts.topEntries()) {
            topEntries.add(new TourneyTopEntry(e.rank(), e.playerName(), e.scoreText()));
        }
        TourneyState tourneyState =
                new TourneyState(
                        ts.active(),
                        ts.modeId(),
                        ts.modeLabel(),
                        ts.targetFishName(),
                        ts.remainingSec(),
                        ts.myScore(),
                        ts.myRank(),
                        ts.nextAutoSec(),
                        ts.voteCount(),
                        ts.voteNeeded(),
                        topEntries);

        List<FishingDatabase.DisplayRecord> rawDisplays = displayManager.displaysOf(playerId);
        List<DisplayEntry> displayEntries = new ArrayList<>(rawDisplays.size());
        for (FishingDatabase.DisplayRecord rec : rawDisplays) {
            int maxFish = rec.kind() == DisplayKitKind.AQUARIUM ? config.maxFishPerAquarium() : 1;
            String summaryName = "";
            double maxCm = 0.0;
            for (StoredFish f : rec.fishList()) {
                if (f.sizeCm() > maxCm) {
                    maxCm = f.sizeCm();
                    summaryName = FishCatalog.find(f.fishId()).map(FishSpecies::jaName).orElse(f.fishId());
                }
            }
            displayEntries.add(
                    new DisplayEntry(
                            rec.id(),
                            rec.kind().name(),
                            rec.world(),
                            rec.x(),
                            rec.y(),
                            rec.z(),
                            rec.fishList().size(),
                            maxFish,
                            summaryName,
                            maxCm));
        }

        var baitOpt = FishingRodHelper.inspectActiveBait(player);
        String baitName = baitOpt.map(b -> b.type().jaName()).orElse("");
        int baitCount = baitOpt.map(FishingRodHelper.BaitInfo::totalCount).orElse(0);
        boolean inNabura = naburaService.isInNabura(player.getLocation());
        long balanceCoins = economy.balanceCoins(playerId);
        String titleLabel = prefs.titleUnlocked() && prefs.activeTitle() != null ? prefs.activeTitle() : "";

        return new FishingSnapshot(
                st.open,
                generationCounter.getAndIncrement(),
                st.tab,
                selectedId,
                st.rarityFilter,
                st.notice,
                st.noticeTone,
                balanceCoins,
                dailySoldCoins,
                config.dailySellLimitCoins(),
                discoveredCount,
                FishCatalog.TOTAL_SPECIES,
                totalCaught,
                prefs.minigameEnabled(),
                prefs.classicUi(),
                titleLabel,
                baitName,
                baitCount,
                inNabura,
                displayEntries.size(),
                config.maxDisplaysPerPlayer(),
                dexEntries,
                invEntries,
                shopEntries,
                milestoneEntries,
                tourneyState,
                displayEntries);
    }

    static boolean allowAction(RateBucket bucket, String type, long nowMs) {
        if (FishingAction.CLOSE.equals(type)) {
            return true;
        }
        boolean viewOnly =
                FishingAction.SELECT_TAB.equals(type)
                        || FishingAction.SELECT_FISH.equals(type)
                        || FishingAction.SET_FILTER.equals(type)
                        || FishingAction.REFRESH.equals(type)
                        || FishingAction.OPEN_CLASSIC.equals(type);
        if (viewOnly) {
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
        if (bucket.lastActionRefillMs <= 0L) {
            bucket.lastActionRefillMs = nowMs;
            bucket.actionTokens = RATE_BUCKET_CAPACITY;
        } else if (nowMs > bucket.lastActionRefillMs) {
            bucket.actionTokens =
                    Math.min(
                            RATE_BUCKET_CAPACITY,
                            bucket.actionTokens + (nowMs - bucket.lastActionRefillMs) / ACTION_REFILL_MS);
            bucket.lastActionRefillMs = nowMs;
        }
        if (bucket.actionTokens < 1.0) {
            return false;
        }
        bucket.actionTokens -= 1.0;
        return true;
    }

    private static int parseIntSafe(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception ex) {
            return fallback;
        }
    }
}
