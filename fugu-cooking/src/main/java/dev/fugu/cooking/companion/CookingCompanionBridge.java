package dev.fugu.cooking.companion;

import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.cooking.CookingEquipmentProvider;
import dev.fugu.cooking.FuguCookingPlugin;
import dev.fugu.cooking.ai.AiChefSuggestion;
import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishCategory;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.IngredientGuideCatalog;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.BossDishLevels;
import dev.fugu.cooking.core.ChefJournalMilestone;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingRank;
import dev.fugu.cooking.core.DailyCookingRequest;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.daily.DailyCookingRequestService;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingOperationJournal;
import dev.fugu.cooking.db.CookingDatabase.DishVisualRow;
import dev.fugu.cooking.db.CookingDatabase.PlacedFeastRow;
import dev.fugu.cooking.db.CookingDatabase.PlacedStationRow;
import dev.fugu.cooking.db.CookingDatabase.ProfileRow;
import dev.fugu.cooking.economy.CookingEconomy;
import dev.fugu.cooking.gui.CookingGui;
import dev.fugu.cooking.gui.CookingTexts;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.ItemTokenResolver;
import dev.fugu.cooking.station.KitchenStationManager;
import dev.fugu.cooking.visual.CookingVisualService;
import dev.fugu.cooking.visual.CookingVisualService.DeletedVisual;
import dev.fugu.cooking.visual.CookingVisualService.VisualResult;
import dev.fugu.cooking.visual.CustomPngProcessor;
import dev.fugu.cooking.visual.VesselPreset;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

/**
 * B-240 Companion bridge over {@code fugu:cooking_s2c} ({@code FGCS}) /
 * {@code fugu:cooking_c2s} ({@code FGCC}): HELLO tracking, per-player 100ms action rate
 * limiting, chunked PNG upload sessions (1/player, 16 total, 1MiB budget, 30s timeout)
 * and every C2S action from the design contract §2.3.
 */
public final class CookingCompanionBridge implements Listener, PluginMessageListener {
    static final long ACTION_RATE_MS = 100L;
    static final long UPLOAD_TIMEOUT_MS = 30_000L;
    static final int MAX_UPLOADS = 16;
    static final long MAX_UPLOAD_TOTAL_BYTES = 1_048_576L;
    static final int MAX_CHUNK_BYTES = 16_384;
    static final int CLASSIC_PAGE_SIZE = 20;
    static final int AI_PAGE_SIZE = 20;
    /** REQUEST_VISUAL token bucket: burst 8, one token refilled every 100ms (per packet). */
    static final int VISUAL_REQUEST_BURST = 8;
    static final long VISUAL_REQUEST_REFILL_MS = 100L;

    static final Set<String> TABS = Set.of("classic", "ai", "consult", "studio", "shop", "settings");

    /** Trader-unlock cache TTL: verdicts older than this are re-resolved on the next snapshot. */
    static final long FOOD_UNLOCK_CACHE_TTL_MS = 5_000L;

    static final class SessionState {
        String tab = "classic";
        String categoryFilter = "";
        int classicPage = 0;
        int aiPage = 0;
        String selectedComboHash = "";
        String studioVisualKey = "";
        String studioComboHash = "";
        String studioVessel = "";
        String notice = "";
        String noticeTone = "info";
        boolean open = false;
        boolean consultLoading = false;
        String consultText = "";
        String consultDishName = "";
        List<String> consultIngredients = List.of();
        boolean studioGenerating = false;
        long lastActionMs = 0L;
        int visualRequestTokens = VISUAL_REQUEST_BURST;
        long visualRequestLastRefillMs = 0L;
        // B-238 equipment state: null foodUnlockedCache = not yet resolved (fail-closed display).
        // The verdict is cached for a short TTL only; fetch failures/absent services leave it
        // null so the next snapshot retries instead of pinning a permanent locked verdict.
        long viewEpoch = 1L;
        Boolean foodUnlockedCache = null;
        long foodUnlockedFetchedAtMs = 0L;
        boolean foodUnlockPending = false;
        final Map<String, TraderEquipmentService.EquipmentQuoteResult> equipmentQuotes =
                new ConcurrentHashMap<>();
        final Set<String> pendingEquipmentQuotes = ConcurrentHashMap.newKeySet();
    }

    private static void bumpViewEpoch(SessionState st) {
        st.viewEpoch++;
        st.equipmentQuotes.clear();
    }

    /** Drops the cached food-trader unlock verdict (screen OPEN) so the next snapshot re-resolves it. */
    static void resetFoodUnlockCache(SessionState st) {
        if (st != null) {
            st.foodUnlockedCache = null;
            st.foodUnlockedFetchedAtMs = 0L;
        }
    }

    /** True when no verdict is cached or the cached verdict exceeded the TTL. */
    static boolean isFoodUnlockCacheStale(SessionState st, long nowMs) {
        return st == null
                || st.foodUnlockedCache == null
                || (st.foodUnlockedFetchedAtMs > 0L
                        && nowMs - st.foodUnlockedFetchedAtMs > FOOD_UNLOCK_CACHE_TTL_MS);
    }

    /** Strict v2 equipment purchase shape carried by a {@code SHOP_BUY} message (design §6.1). */
    static boolean isStrictEquipmentPurchaseRequest(Map<String, Object> msg) {
        if (msg == null) {
            return false;
        }
        return CookingWireCodec.isStrictEquipmentPurchase(
                MiniJson.getInt(msg, "contractVersion", 0),
                MiniJson.getString(msg, "itemKey", ""),
                MiniJson.getString(msg, "quoteId", ""),
                MiniJson.getString(msg, "orderOpId", ""),
                MiniJson.getLong(msg, "expectedPriceMinor", 0L));
    }

    static final class UploadSession {
        final String uploadId;
        final String name;
        final int totalBytes;
        final int totalChunks;
        final String vessel;
        final boolean applyToHeldItem;
        final String comboHash;
        final byte[][] chunks;
        int receivedChunks = 0;
        int receivedBytes = 0;
        final long createdMs;

        UploadSession(String uploadId, String name, int totalBytes, int totalChunks,
                String vessel, boolean applyToHeldItem, String comboHash, long createdMs) {
            this.uploadId = uploadId;
            this.name = name;
            this.totalBytes = totalBytes;
            this.totalChunks = totalChunks;
            this.vessel = vessel;
            this.applyToHeldItem = applyToHeldItem;
            this.comboHash = comboHash;
            this.chunks = new byte[totalChunks][];
            this.createdMs = createdMs;
        }
    }

    private final JavaPlugin plugin;
    private final CookingConfig config;
    private final CookingDatabase database;
    private final CookingEconomy economy;
    private final AiRecipeService aiRecipeService;
    private final CookingGui cookingGui;
    private final CookingVisualService visualService;
    private final dev.fugu.cooking.feast.FeastDisplayManager feastManager;
    private final KitchenStationManager kitchenStationManager;

    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final Set<UUID> helloReceived = ConcurrentHashMap.newKeySet();
    private final Map<UUID, UploadSession> uploads = new ConcurrentHashMap<>();
    private final Set<UUID> inFlightPurchases = ConcurrentHashMap.newKeySet();
    private DailyCookingRequestService dailyRequestService;
    private final AtomicLong generationCounter = new AtomicLong(1L);
    private volatile BukkitTask purgeTask;

    public CookingCompanionBridge(
            JavaPlugin plugin,
            CookingConfig config,
            CookingDatabase database,
            CookingEconomy economy,
            AiRecipeService aiRecipeService,
            CookingGui cookingGui,
            CookingVisualService visualService,
            dev.fugu.cooking.feast.FeastDisplayManager feastManager,
            KitchenStationManager kitchenStationManager) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.aiRecipeService = Objects.requireNonNull(aiRecipeService, "aiRecipeService");
        this.cookingGui = Objects.requireNonNull(cookingGui, "cookingGui");
        this.visualService = Objects.requireNonNull(visualService, "visualService");
        this.feastManager = feastManager;
        this.kitchenStationManager = kitchenStationManager;
    }

    /** Test-only lightweight constructor (B-262 contract tests): plugin/economy/visual wiring stays null. */
    CookingCompanionBridge(CookingConfig config, CookingDatabase database) {
        this.plugin = null;
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
        this.economy = null;
        this.aiRecipeService = null;
        this.cookingGui = null;
        this.visualService = null;
        this.feastManager = null;
        this.kitchenStationManager = null;
    }

    public void start() {
        var messenger = plugin.getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(plugin, CookingWireCodec.S2C_CHANNEL);
        messenger.registerIncomingPluginChannel(plugin, CookingWireCodec.C2S_CHANNEL, this);
        purgeTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::purgeExpiredUploads, 200L, 200L);
    }

    public void stop() {
        if (purgeTask != null) {
            purgeTask.cancel();
            purgeTask = null;
        }
        try {
            var messenger = plugin.getServer().getMessenger();
            messenger.unregisterOutgoingPluginChannel(plugin, CookingWireCodec.S2C_CHANNEL);
            messenger.unregisterIncomingPluginChannel(plugin, CookingWireCodec.C2S_CHANNEL, this);
        } catch (RuntimeException ignored) {
        }
        sessions.clear();
        helloReceived.clear();
        uploads.clear();
    }

    /** Wired by the plugin after construction (B-262 daily-request delegation). */
    public void setDailyRequestService(DailyCookingRequestService dailyRequestService) {
        this.dailyRequestService = dailyRequestService;
    }

    /** Pushes a fresh snapshot to {@code player} when a session exists (daily-request refresh hook). */
    public void refreshPlayer(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        SessionState st = sessions.get(player.getUniqueId());
        if (st != null) {
            pushSnapshot(player, st);
        }
    }

    public boolean hasHello(Player player) {
        return player != null && helloReceived.contains(player.getUniqueId());
    }

    public boolean isCompanionCapable(Player player) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        boolean listening = player.getListeningPluginChannels().contains(CookingWireCodec.S2C_CHANNEL);
        return listening || helloReceived.contains(player.getUniqueId());
    }

    public void openUi(Player player, String tab) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!isCompanionCapable(player)) {
            cookingGui.openDex(player);
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        bumpViewEpoch(st);
        resetFoodUnlockCache(st);
        st.tab = normalizeTab(tab);
        st.notice = "";
        st.noticeTone = "info";
        pushSnapshot(player, st);
    }

    /** Opens the studio tab (from {@code /cook studio} / chat button / hub action). */
    public void openStudio(Player player, String comboHash) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!isCompanionCapable(player)) {
            cookingGui.openDex(player);
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        st.tab = "studio";
        if (comboHash != null && !comboHash.isBlank()) {
            st.studioComboHash = CookingItems.normalizeAiVisualKey(comboHash);
            st.studioVisualKey = st.studioComboHash;
        }
        st.notice = "";
        st.noticeTone = "info";
        pushSnapshot(player, st);
        pushVisualForKey(player, st.studioVisualKey);
    }

    public void closeTerminal(Player player) {
        if (player == null) {
            return;
        }
        SessionState st = sessions.get(player.getUniqueId());
        if (st != null) {
            st.open = false;
            pushSnapshot(player, st);
        }
    }

    /** Broadcasts one visual definition to every companion-capable online player (main thread). */
    public void notifyVisualUpdated(DishVisualRow row) {
        if (row == null || !plugin.isEnabled()) {
            return;
        }
        Runnable deliver = () -> {
            Map<String, Object> msg = visualDataMessage(row);
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (isCompanionCapable(p)) {
                    sendJson(p, msg);
                }
            }
        };
        runOnMainThread(deliver);
    }

    /** Broadcasts a tombstone delete to every companion-capable online player (main thread). */
    public void notifyVisualDeleted(DeletedVisual deleted) {
        if (deleted == null || !plugin.isEnabled()) {
            return;
        }
        Runnable deliver = () -> {
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("kind", "VISUAL_DELETE");
            msg.put("visualKey", deleted.visualKey());
            msg.put("revision", (long) deleted.revision());
            msg.put("reason", "deleted");
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (isCompanionCapable(p)) {
                    sendJson(p, msg);
                }
            }
        };
        runOnMainThread(deliver);
    }

    private void runOnMainThread(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "visual broadcast scheduling failed", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        sessions.remove(id);
        helloReceived.remove(id);
        uploads.remove(id);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!CookingWireCodec.C2S_CHANNEL.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        if (!player.hasPermission("fugu.cooking.use") && !hasAdminPermission(player)) {
            return;
        }
        String json;
        try {
            json = CookingWireCodec.decodeC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "Invalid cooking_c2s packet from " + player.getName(), ex);
            return;
        }
        Map<String, Object> actionMap;
        try {
            actionMap = MiniJson.parseObject(json);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "Unparseable cooking_c2s json from " + player.getName(), ex);
            return;
        }
        String action = MiniJson.getString(actionMap, "action", "").strip().toUpperCase(Locale.ROOT);
        if (action.isEmpty()) {
            return;
        }
        handleAction(player, action, actionMap);
    }

    /** Admin check unified with {@code CookingCommand}: OP or {@code fugu.cooking.admin}. */
    static boolean hasAdminPermission(Player p) {
        return p != null && (p.isOp() || p.hasPermission("fugu.cooking.admin"));
    }

    /** Token bucket for REQUEST_VISUAL only; deliberately never touches {@link SessionState#lastActionMs}. */
    static boolean consumeVisualRequestToken(SessionState st, long nowMs) {
        if (st.visualRequestLastRefillMs == 0L) {
            st.visualRequestLastRefillMs = nowMs;
            st.visualRequestTokens = VISUAL_REQUEST_BURST;
        }
        long elapsed = nowMs - st.visualRequestLastRefillMs;
        if (elapsed >= VISUAL_REQUEST_REFILL_MS) {
            long refill = elapsed / VISUAL_REQUEST_REFILL_MS;
            long updated = Math.min(VISUAL_REQUEST_BURST, (long) st.visualRequestTokens + refill);
            st.visualRequestTokens = (int) updated;
            st.visualRequestLastRefillMs = updated >= VISUAL_REQUEST_BURST
                    ? nowMs
                    : st.visualRequestLastRefillMs + refill * VISUAL_REQUEST_REFILL_MS;
        }
        if (st.visualRequestTokens <= 0) {
            return false;
        }
        st.visualRequestTokens--;
        return true;
    }

    /**
     * B-251: Companion図鑑（classic dex）へ出す料理一覧。
     * {@code boss-dishes.enabled} OFF時は定番40種のみ、ON時はボス料理を含む44種。
     * {@link #classicDexSection} のゲート判定はこの純ロジックに集約する。
     */
    static List<DishDefinition> classicDexDishes(boolean bossDishesEnabled) {
        return DishCatalog.visibleDishes(bossDishesEnabled);
    }

    /**
     * B-268: ゲート+対象プレイヤーの農林料理師レベルで絞るCompanion図鑑一覧。
     * ゲートOFF=40種、ON+Lv&lt;10=40種、Lv10=42種、Lv30=44種。
     * 既存 {@link #classicDexDishes(boolean)} は互換維持。
     */
    static List<DishDefinition> classicDexDishes(boolean bossDishesEnabled, int harvesterLevel) {
        return DishCatalog.visibleDishes(bossDishesEnabled, harvesterLevel);
    }

    /** UUIDプレイヤーのレベルで解決する図鑑一覧（サービス未登録時はLv1でfail-closed）。 */
    static List<DishDefinition> classicDexDishesForPlayer(boolean bossDishesEnabled, UUID playerId) {
        return classicDexDishes(bossDishesEnabled, BossDishLevels.harvesterChefLevel(playerId));
    }

    static String normalizeClassicFilter(String raw) {
        if (raw == null) {
            return "";
        }
        String filter = raw.strip();
        if (filter.isEmpty() || filter.equalsIgnoreCase("all")) {
            return filter;
        }
        if (filter.length() > 32) {
            return "";
        }
        for (DishCategory category : DishCategory.values()) {
            if (category.name().equalsIgnoreCase(filter) || category.displayName().equals(filter)) {
                return filter;
            }
        }
        return "";
    }

    static int clampPage(int page, int totalPages) {
        return Math.min(Math.max(0, page), Math.max(0, totalPages - 1));
    }

    /**
     * Whether {@code action} bypasses the shared 100ms limit entirely (never reads or
     * writes {@code lastActionMs}). {@code UPLOAD_PNG_COMMIT} is exempt like
     * {@code CHUNK}: the client sends BEGIN -> CHUNK xN -> COMMIT synchronously within
     * 1ms, BEGIN already paid the 100ms limit, and COMMIT only acts (once, removing the
     * session) on a live session created by that BEGIN.
     */
    static boolean isExemptFromSharedRateLimit(String action) {
        return "UPLOAD_PNG_CHUNK".equals(action)
                || "UPLOAD_PNG_COMMIT".equals(action)
                || "CLOSE".equals(action)
                || "HELLO".equals(action)
                || "REQUEST_VISUAL".equals(action);
    }

    /** Shared 100ms user-action gate; exempt actions pass without touching {@code lastActionMs}. */
    static boolean consumeSharedActionRate(SessionState st, String action, long nowMs) {
        if (isExemptFromSharedRateLimit(action)) {
            return true;
        }
        if (nowMs - st.lastActionMs < ACTION_RATE_MS && st.lastActionMs > 0L) {
            return false;
        }
        st.lastActionMs = nowMs;
        return true;
    }

    private void handleAction(Player player, String action, Map<String, Object> msg) {
        UUID uuid = player.getUniqueId();
        long nowMs = System.currentTimeMillis();
        SessionState st = sessions.computeIfAbsent(uuid, k -> new SessionState());
        // Rate-limit separation: REQUEST_VISUAL has its own token bucket and never touches
        // lastActionMs; CLOSE is exempt (must reliably land); UPLOAD_PNG_CHUNK and
        // UPLOAD_PNG_COMMIT are exempt (BEGIN already paid the 100ms limit, and COMMIT
        // acts at most once per live BEGIN-created session).
        if ("REQUEST_VISUAL".equals(action)) {
            if (!consumeVisualRequestToken(st, nowMs)) {
                return;
            }
        } else if (!consumeSharedActionRate(st, action, nowMs)) {
            return;
        }
        try {
            switch (action) {
                case "HELLO" -> helloReceived.add(uuid);
                case "OPEN" -> {
                    st.open = true;
                    bumpViewEpoch(st);
                    resetFoodUnlockCache(st);
                    st.tab = normalizeTab(MiniJson.getString(msg, "tab", st.tab));
                    pushSnapshot(player, st);
                }
                case "CLOSE" -> {
                    st.open = false;
                    pushSnapshot(player, st);
                }
                case "SELECT_TAB" -> {
                    st.tab = normalizeTab(MiniJson.getString(msg, "tab", st.tab));
                    pushSnapshot(player, st);
                }
                case "CLASSIC_FILTER" -> {
                    st.categoryFilter = normalizeClassicFilter(MiniJson.getString(msg, "category", ""));
                    st.classicPage = Math.max(0, MiniJson.getInt(msg, "page", 0));
                    pushSnapshot(player, st);
                }
                case "CLAIM_JOURNAL" -> handleClaimJournal(player, st, msg);
                case "AI_DEX_PAGE" -> {
                    st.aiPage = Math.max(0, MiniJson.getInt(msg, "page", st.aiPage));
                    String sel = MiniJson.getString(msg, "selectedComboHash", "");
                    if (!sel.isBlank()) {
                        st.selectedComboHash = CookingItems.normalizeAiVisualKey(sel);
                    }
                    pushSnapshot(player, st);
                }
                case "CHEF_CONSULT" -> handleChefConsult(player, st);
                case "STUDIO_SELECT" -> handleStudioSelect(player, st, msg);
                case "STUDIO_GENERATE_AI" -> handleStudioGenerate(player, st, msg);
                case "STUDIO_SET_VESSEL" -> handleStudioSetVessel(player, st, msg);
                case "STUDIO_APPLY_CUSTOM" -> handleStudioApplyCustom(player, st, msg);
                case "STUDIO_VOXELIZE_PNG" -> handleStudioVoxelize(player, st, msg);
                case "STUDIO_DELETE_ART" -> handleStudioDelete(player, st, msg);
                case "UPLOAD_PNG_BEGIN" -> handleUploadBegin(player, st, msg, nowMs);
                case "UPLOAD_PNG_CHUNK" -> handleUploadChunk(player, st, msg, nowMs);
                case "UPLOAD_PNG_COMMIT" -> handleUploadCommit(player, st, msg, nowMs);
                case "SHOP_BUY" -> handleShopBuy(player, st, msg);
                case "OPEN_TRADER_SHOP" -> handleOpenTraderShop(player, st, msg);
                case "TOGGLE_MINIGAME" -> handleToggleMinigame(player, st);
                case "OPEN_CLASSIC_CHEST" -> {
                    st.open = false;
                    pushSnapshot(player, st);
                    cookingGui.openDex(player);
                }
                case "REQUEST_VISUAL" -> handleRequestVisual(player, msg);
                default -> {
                    // Unknown actions are ignored silently (forward-compatible).
                }
            }
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "cooking companion action " + action + " failed for " + player.getName(), ex);
        }
    }

    // ----- action handlers -----

    private void handleClaimJournal(Player player, SessionState st, Map<String, Object> msg) {
        String milestoneId = MiniJson.getString(msg, "milestoneId", "");
        Optional<ChefJournalMilestone> milestoneOpt = ChefJournalMilestone.byId(milestoneId);
        if (milestoneOpt.isEmpty()) {
            notice(st, "不明なシェフ手帳項目です", "warn");
            pushSnapshot(player, st);
            return;
        }
        ChefJournalMilestone milestone = milestoneOpt.get();
        UUID uuid = player.getUniqueId();
        long nowMs = System.currentTimeMillis();
        try {
            ProfileRow profile = database.getOrCreateProfile(uuid, nowMs);
            if (profile.hasClaimedMilestone(milestone.id())) {
                database.setActiveTitle(uuid, milestone.title(), nowMs);
                notice(st, "称号「" + milestone.title() + "」を装備しました", "ok");
            } else {
                int[] counters = journalCounters(uuid, profile);
                int progress = ChefJournalMilestone.progressFor(
                        milestone, counters[0], counters[1], counters[2], counters[3]);
                if (!milestone.isAchieved(progress)) {
                    notice(st, "まだ達成条件を満たしていません（現在 " + progress + " / " + milestone.requiredCount() + "）", "warn");
                } else {
                    database.markMilestoneClaimed(uuid, milestone.id(), milestone.title(), nowMs);
                    for (ChefJournalMilestone.SeasoningReward reward : milestone.rewardList()) {
                        giveOrDrop(player, CookingItems.createSeasoning(reward.seasoning(), reward.amount()));
                    }
                    database.setActiveTitle(uuid, milestone.title(), nowMs);
                    player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.25f);
                    notice(st, "シェフ手帳のご褒美を受け取りました！称号「" + milestone.title() + "」", "ok");
                }
            }
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "claim journal via companion failed", ex);
            notice(st, "受取処理に失敗しました", "warn");
        }
        pushSnapshot(player, st);
    }

    private void handleChefConsult(Player player, SessionState st) {
        if (st.consultLoading) {
            notice(st, "AIシェフが提案を作成中です", "warn");
            pushSnapshot(player, st);
            return;
        }
        List<IngredientToken> tokens = scanHeldTokens(player);
        if (tokens.isEmpty()) {
            st.consultText = "";
            st.consultDishName = "";
            st.consultIngredients = List.of();
            notice(st, "インベントリに調理可能な食材が見つかりません", "warn");
            pushSnapshot(player, st);
            return;
        }
        st.consultLoading = true;
        notice(st, "AIシェフがおすすめを考案中...", "info");
        pushSnapshot(player, st);
        UUID uuid = player.getUniqueId();
        aiRecipeService.suggestChefAsync(uuid, tokens).whenComplete((suggestion, err) -> {
            if (!plugin.isEnabled()) {
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                SessionState cur = sessions.get(uuid);
                Player online = Bukkit.getPlayer(uuid);
                if (cur == null || online == null || !online.isOnline()) {
                    return;
                }
                cur.consultLoading = false;
                cur.consultIngredients = tokens.stream().map(IngredientToken::japaneseName).toList();
                if (err == null && suggestion != null) {
                    cur.consultText = suggestion.advice();
                    cur.consultDishName = suggestion.title();
                    notice(cur, "AIシェフの提案が届きました", "ok");
                } else {
                    cur.consultText = "提案の作成に失敗しました。時間をおいて再度お試しください。";
                    cur.consultDishName = "";
                    notice(cur, "AIシェフ相談に失敗しました", "warn");
                }
                pushSnapshot(online, cur);
            });
        });
    }

    /** Applies a studio selection; a non-AI visual without an explicit combo clears any stale combo. */
    static void applyStudioSelect(SessionState st, String combo, String visual) {
        String safeVisual = visual == null ? "" : visual.strip();
        String safeCombo = combo == null ? "" : combo.strip();
        if (!safeVisual.isEmpty()) {
            st.studioVisualKey = safeVisual;
            if (safeVisual.startsWith("ai:")) {
                st.studioComboHash = safeVisual;
            } else if (!safeCombo.isEmpty()) {
                st.studioComboHash = CookingItems.normalizeAiVisualKey(safeCombo);
            } else {
                st.studioComboHash = "";
            }
        } else if (!safeCombo.isEmpty()) {
            st.studioComboHash = CookingItems.normalizeAiVisualKey(safeCombo);
            st.studioVisualKey = st.studioComboHash;
        }
    }

    /**
     * Switches the studio target to a freshly registered/applied custom art. The stale
     * AI combo is always cleared so {@code targetComboHash} can never point at an AI
     * dish while a custom art is selected (R2-A-P1-1).
     */
    static void selectCustomStudioArt(SessionState st, String visualKey) {
        st.studioVisualKey = visualKey == null ? "" : visualKey.strip();
        st.studioComboHash = "";
    }

    /** Clears the studio selection when the deleted key is the current target (visual or combo). */
    static void clearStudioSelectionIfDeleted(SessionState st, String deletedKey) {
        if (st == null || deletedKey == null) {
            return;
        }
        String key = deletedKey.strip();
        if (key.isEmpty()) {
            return;
        }
        String normalized = key.startsWith("u_") ? "" : CookingItems.normalizeAiVisualKey(key);
        if ((!key.isEmpty() && (key.equals(st.studioVisualKey) || key.equals(st.studioComboHash)))
                || (!normalized.isEmpty()
                        && (normalized.equals(st.studioVisualKey) || normalized.equals(st.studioComboHash)))) {
            st.studioVisualKey = "";
            st.studioComboHash = "";
        }
    }

    /** {@code targetComboHash}: only a live AI target exposes its combo; custom/none/deleted always {@code ""}. */
    static String studioTargetComboHash(String kind, boolean deletedRow, String targetKey) {
        return "ai".equals(kind) && !deletedRow ? (targetKey == null ? "" : targetKey) : "";
    }

    /** {@code targetVisualKey}: only a live DB row (exists, not deleted) exposes its key; otherwise {@code ""}. */
    static String studioTargetVisualKey(DishVisualRow row) {
        return row != null && !row.deleted() ? row.visualKey() : "";
    }

    /** {@code targetKind} from the DB row when present, else from the target-key prefix. */
    static String studioTargetKind(DishVisualRow row, String targetKey) {
        if (row != null) {
            return "custom".equals(row.source()) ? "custom" : "ai";
        }
        if (targetKey != null && targetKey.startsWith("u_")) {
            return "custom";
        }
        if (targetKey != null && targetKey.startsWith("ai:")) {
            return "ai";
        }
        return "none";
    }

    private void handleStudioSelect(Player player, SessionState st, Map<String, Object> msg) {
        String combo = MiniJson.getString(msg, "comboHash", "");
        String visual = MiniJson.getString(msg, "visualKey", "");
        applyStudioSelect(st, combo, visual);
        st.tab = "studio";
        pushSnapshot(player, st);
        pushVisualForKey(player, st.studioVisualKey);
    }

    private void handleStudioGenerate(Player player, SessionState st, Map<String, Object> msg) {
        String combo = CookingItems.normalizeAiVisualKey(MiniJson.getString(msg, "comboHash", st.studioComboHash));
        if (combo.isEmpty() || combo.equals("ai:")) {
            notice(st, "対象のAI料理が選択されていません", "warn");
            pushSnapshot(player, st);
            return;
        }
        String vessel = MiniJson.getString(msg, "vessel", "");
        boolean reroll = MiniJson.getBoolean(msg, "reroll", false);
        st.studioComboHash = combo;
        st.studioVisualKey = combo;
        st.studioGenerating = true;
        notice(st, "AIが見た目（24x24＋3D）を生成中...", "info");
        pushSnapshot(player, st);
        UUID uuid = player.getUniqueId();
        visualService.generateAiVisualAsync(
                        uuid, player.getName(), hasAdminPermission(player), combo, resolveDishNameForCombo(combo), vessel, reroll)
                .whenComplete((result, err) -> completeStudioAsync(uuid, st, result, err, combo));
    }

    private void handleStudioSetVessel(Player player, SessionState st, Map<String, Object> msg) {
        String visualKey = MiniJson.getString(msg, "visualKey", st.studioVisualKey);
        String vessel = MiniJson.getString(msg, "vessel", "plate");
        VisualResult result = visualService.setVessel(
                player.getUniqueId(), hasAdminPermission(player), visualKey, vessel,
                MiniJson.getString(msg, "vesselColor", ""),
                MiniJson.getString(msg, "vesselRimColor", ""),
                MiniJson.getString(msg, "fillColor", ""));
        notice(st, result.message(), result.ok() ? "ok" : "warn");
        if (result.ok()) {
            st.studioVisualKey = visualKey.strip();
            st.studioVessel = result.visual() != null
                    ? result.visual().vessel()
                    : VesselPreset.normalize(vessel).id();
        }
        pushSnapshot(player, st);
        if (result.ok() && result.visual() != null) {
            sendJson(player, visualDataMessage(result.visual()));
        }
    }

    private void handleStudioApplyCustom(Player player, SessionState st, Map<String, Object> msg) {
        String visualKey = MiniJson.getString(msg, "visualKey", "");
        String combo = MiniJson.getString(msg, "comboHash", "");
        boolean applyToHeld = MiniJson.getBoolean(msg, "applyToHeldItem", false);
        if (visualKey.isBlank() && !combo.isBlank()) {
            visualKey = CookingItems.normalizeAiVisualKey(combo);
        }
        if (visualKey.isBlank()) {
            notice(st, "適用する見た目が選択されていません", "warn");
            pushSnapshot(player, st);
            return;
        }
        Optional<DishVisualRow> rowOpt = visualService.findVisual(visualKey.strip());
        if (rowOpt.isEmpty()) {
            notice(st, "対象の見た目が見つかりません", "warn");
            pushSnapshot(player, st);
            return;
        }
        if (applyToHeld) {
            ItemStack held = player.getInventory().getItemInMainHand();
            if (held == null || held.getType().isAir()) {
                notice(st, "手持ちアイテムがありません", "warn");
            } else {
                player.getInventory().setItemInMainHand(CookingItems.withVisualId(held, visualKey.strip()));
                notice(st, "手持ちアイテムへ見た目を貼りました", "ok");
            }
        } else {
            notice(st, "見た目を選択しました", "ok");
        }
        selectCustomStudioArt(st, visualKey.strip());
        pushSnapshot(player, st);
        sendJson(player, visualDataMessage(rowOpt.get()));
    }

    private void handleStudioVoxelize(Player player, SessionState st, Map<String, Object> msg) {
        String visualKey = MiniJson.getString(msg, "visualKey", st.studioVisualKey);
        String vessel = MiniJson.getString(msg, "vessel", "");
        if (visualKey.isBlank()) {
            notice(st, "3D化する見た目が選択されていません", "warn");
            pushSnapshot(player, st);
            return;
        }
        st.studioVisualKey = visualKey.strip();
        st.studioGenerating = true;
        notice(st, "自作PNGをAIで3D化中...", "info");
        pushSnapshot(player, st);
        UUID uuid = player.getUniqueId();
        visualService.voxelizeCustomAsync(uuid, player.getName(), hasAdminPermission(player), visualKey.strip(), vessel)
                .whenComplete((result, err) -> completeStudioAsync(uuid, st, result, err, visualKey.strip()));
    }

    private void handleStudioDelete(Player player, SessionState st, Map<String, Object> msg) {
        String visualKey = MiniJson.getString(msg, "visualKey", "");
        if (visualKey.isBlank()) {
            notice(st, "削除する見た目が選択されていません", "warn");
            pushSnapshot(player, st);
            return;
        }
        VisualResult result = visualService.deleteVisual(player.getUniqueId(), hasAdminPermission(player), visualKey.strip());
        notice(st, result.message(), result.ok() ? "ok" : "warn");
        clearStudioSelectionIfDeleted(st, visualKey);
        pushSnapshot(player, st);
    }

    static boolean isValidUploadBegin(String uploadId, String name, int totalBytes, int totalChunks) {
        if (uploadId == null || uploadId.isBlank()) {
            return false;
        }
        if (name != null && name.length() > 128) {
            return false;
        }
        if (totalBytes < 1 || totalBytes > 65_536 || totalChunks < 1 || totalChunks > 4) {
            return false;
        }
        long minChunks = ((long) totalBytes + MAX_CHUNK_BYTES - 1L) / MAX_CHUNK_BYTES;
        return totalChunks >= minChunks;
    }

    /** Session-local chunk gate: strict sequence, size caps, and never exceeding the declared total. */
    static boolean canAcceptUploadChunk(UploadSession session, int chunkIndex, int dataLength) {
        return session != null
                && chunkIndex == session.receivedChunks
                && chunkIndex >= 0 && chunkIndex < session.totalChunks
                && session.chunks[chunkIndex] == null
                && dataLength > 0 && dataLength <= MAX_CHUNK_BYTES
                && session.receivedBytes + dataLength <= session.totalBytes;
    }

    static boolean isUploadComplete(UploadSession session) {
        return session != null
                && session.receivedChunks == session.totalChunks
                && session.receivedBytes == session.totalBytes;
    }

    private void handleUploadBegin(Player player, SessionState st, Map<String, Object> msg, long nowMs) {
        purgeExpiredUploads();
        UUID uuid = player.getUniqueId();
        String uploadId = MiniJson.getString(msg, "uploadId", "").strip();
        String name = MiniJson.getString(msg, "name", "my-art");
        int totalBytes = MiniJson.getInt(msg, "totalBytes", 0);
        int totalChunks = MiniJson.getInt(msg, "totalChunks", 0);
        if (!isValidUploadBegin(uploadId, name, totalBytes, totalChunks)) {
            notice(st, "PNGアップロードの開始情報が不正です", "warn");
            pushSnapshot(player, st);
            return;
        }
        if (uploads.containsKey(uuid)) {
            notice(st, "別のPNGアップロードが進行中です", "warn");
            pushSnapshot(player, st);
            return;
        }
        if (uploads.size() >= MAX_UPLOADS || uploadTotalBytes() + totalBytes > MAX_UPLOAD_TOTAL_BYTES) {
            notice(st, "アップロード混雑中のため開始できません", "warn");
            pushSnapshot(player, st);
            return;
        }
        uploads.put(uuid, new UploadSession(
                uploadId, name, totalBytes, totalChunks,
                MiniJson.getString(msg, "vessel", ""), MiniJson.getBoolean(msg, "applyToHeldItem", false),
                MiniJson.getString(msg, "comboHash", ""), nowMs));
        notice(st, "PNGアップロードを開始しました", "info");
        pushSnapshot(player, st);
    }

    private void handleUploadChunk(Player player, SessionState st, Map<String, Object> msg, long nowMs) {
        UUID uuid = player.getUniqueId();
        UploadSession session = uploads.get(uuid);
        String uploadId = MiniJson.getString(msg, "uploadId", "").strip();
        if (session == null || !session.uploadId.equals(uploadId)) {
            return;
        }
        if (nowMs - session.createdMs > UPLOAD_TIMEOUT_MS) {
            uploads.remove(uuid);
            notice(st, "PNGアップロードがタイムアウトしました", "warn");
            pushSnapshot(player, st);
            return;
        }
        int index = MiniJson.getInt(msg, "chunkIndex", -1);
        if (index != session.receivedChunks) {
            return;
        }
        byte[] data;
        try {
            data = Base64.getDecoder().decode(MiniJson.getString(msg, "dataBase64", ""));
        } catch (IllegalArgumentException ex) {
            return;
        }
        // Global budget is reserved once at BEGIN (sum of totalBytes); the per-session
        // receivedBytes+length<=totalBytes gate is the exact guarantee. No aggregate
        // re-check here (that double-counted the reservation and rejected every chunk).
        if (!canAcceptUploadChunk(session, index, data.length)) {
            return;
        }
        session.chunks[index] = data;
        session.receivedChunks++;
        session.receivedBytes += data.length;
    }

    /**
     * Upload dish-name resolution. Explicit safe handling of {@code comboHash}: a valid combo
     * the player may edit only lends its recipe name (never overwrites that AI visual — the
     * upload always registers as an independent custom art); without edit rights the combo is
     * ignored. An empty name falls back to {@code マイアート}.
     */
    private String resolveUploadDishName(UploadSession session, Player player) {
        String name = session.name == null ? "" : session.name.strip();
        String comboKey = CookingItems.normalizeAiVisualKey(session.comboHash);
        boolean comboSpecified = !comboKey.isEmpty() && !comboKey.equals("ai:");
        if (comboSpecified && mayEditCombo(player, comboKey)) {
            if (!name.isEmpty()) {
                return name;
            }
            String recipeName = resolveDishNameForCombo(comboKey);
            return recipeName.isBlank() ? "マイアート" : recipeName;
        }
        return name.isEmpty() ? "マイアート" : name;
    }

    private boolean mayEditCombo(Player player, String comboKey) {
        if (player == null) {
            return false;
        }
        if (hasAdminPermission(player)) {
            return true;
        }
        try {
            Optional<DishVisualRow> visual = database.findDishVisualIncludingDeleted(comboKey);
            if (visual.isPresent() && !visual.get().deleted()) {
                return visualService.canEditVisual(player.getUniqueId(), false, visual.get());
            }
            Optional<AiRecipeRecord> recipe = database.findAiRecipe(comboKey);
            return recipe.isPresent() && player.getUniqueId().toString()
                    .equalsIgnoreCase(recipe.get().discovererUuid() == null ? "" : recipe.get().discovererUuid());
        } catch (SQLException ex) {
            return false;
        }
    }

    /**
     * Takes (and removes) the live upload session for {@code uuid} only when the
     * {@code uploadId} matches. Absent/mismatched COMMITs are harmless no-ops, so an
     * exempt-from-rate-limit COMMIT can run at most once per BEGIN-created session.
     */
    static UploadSession takeUploadSession(Map<UUID, UploadSession> uploads, UUID uuid, String uploadId) {
        if (uploads == null || uuid == null) {
            return null;
        }
        UploadSession session = uploads.get(uuid);
        String safeUploadId = uploadId == null ? "" : uploadId.strip();
        if (session == null || !session.uploadId.equals(safeUploadId)) {
            return null;
        }
        uploads.remove(uuid);
        return session;
    }

    private void handleUploadCommit(Player player, SessionState st, Map<String, Object> msg, long nowMs) {
        UUID uuid = player.getUniqueId();
        String uploadId = MiniJson.getString(msg, "uploadId", "").strip();
        UploadSession session = takeUploadSession(uploads, uuid, uploadId);
        if (session == null) {
            return;
        }
        if (nowMs - session.createdMs > UPLOAD_TIMEOUT_MS || !isUploadComplete(session)) {
            notice(st, "PNGデータが不足しています（再送してください）", "warn");
            pushSnapshot(player, st);
            return;
        }
        byte[] all = new byte[session.receivedBytes];
        int off = 0;
        for (byte[] chunk : session.chunks) {
            if (chunk == null) {
                notice(st, "PNGデータが不足しています（再送してください）", "warn");
                pushSnapshot(player, st);
                return;
            }
            System.arraycopy(chunk, 0, all, off, chunk.length);
            off += chunk.length;
        }
        CustomPngProcessor.NormalizedPng normalized;
        try {
            normalized = CustomPngProcessor.normalize(all);
        } catch (IllegalArgumentException ex) {
            notice(st, "PNGが不正です: " + ex.getMessage(), "warn");
            pushSnapshot(player, st);
            return;
        }
        String dishName = resolveUploadDishName(session, player);
        VisualResult result = visualService.registerCustomVisual(
                uuid, player.getName(), dishName, normalized.pngBytes(),
                normalized.width(), normalized.height(), session.vessel);
        if (!result.ok() || result.visual() == null) {
            notice(st, result.message(), "warn");
            pushSnapshot(player, st);
            return;
        }
        if (session.applyToHeldItem) {
            ItemStack held = player.getInventory().getItemInMainHand();
            if (held != null && !held.getType().isAir()) {
                player.getInventory().setItemInMainHand(
                        CookingItems.withVisualId(held, result.visual().visualKey()));
            }
        }
        selectCustomStudioArt(st, result.visual().visualKey());
        st.tab = "studio";
        notice(st, "アートを登録しました（" + result.visual().visualKey() + "）", "ok");
        pushSnapshot(player, st);
        sendJson(player, visualDataMessage(result.visual()));
    }

    // ----- shop -----

    /** Tries to claim the per-player purchase lock; {@code false} means a purchase is already in flight. */
    static boolean tryStartPurchase(Set<UUID> inFlightPurchases, UUID uuid) {
        return inFlightPurchases != null && uuid != null && inFlightPurchases.add(uuid);
    }

    /**
     * A successfully paid purchase whose recipient cannot be handed the item now
     * (plugin disabled, offline, or dead) must be persisted to
     * {@code pending_shop_deliveries} instead of vanishing after the coin charge
     * (mirrors {@code CookingGui.handlePurchaseComplete}).
     */
    static boolean shouldQueuePendingDelivery(
            boolean paidOk, boolean pluginEnabled, boolean playerOnline, boolean playerDead) {
        return paidOk && (!pluginEnabled || !playerOnline || playerDead);
    }

    /**
     * Queues one paid shop item in {@code pending_deliveries} with the {@code CookingGui} contract.
     * B-271追加修正: DB closed/SQLException等でキューできない場合も、ログだけで落とさず、
     * 既存の耐久先（{@link dev.fugu.cooking.db.DurabilityJournal#appendPendingDeliveryFallback}）への
     * フォールバックを試み、失敗時も固定理由＋operationId（nonce、秘密でない）をログに残す。
     * 呼出し側は従来どおり操作ジャーナルを UNKNOWN のまま保持するため、照合・再送が可能。
     * 正常な pending_deliveries 経路は維持する。
     */
    static void queuePendingDeliverySafe(
            CookingDatabase database, java.util.logging.Logger logger,
            UUID playerUuid, UUID nonce, String itemKind, String itemId, long coins) {
        if (nonce == null || playerUuid == null) {
            if (logger != null) {
                logger.log(Level.SEVERE, "b271-online-delivery reason=QUEUE_DELIVERY_FAILED "
                        + "operationId=" + nonce + "; NOT queued; caller retains op UNKNOWN");
            }
            return;
        }
        if (database == null) {
            if (logger != null) {
                logger.log(Level.SEVERE, "b271-online-delivery reason=QUEUE_SKIPPED_DB_NULL "
                        + "operationId=" + nonce + "; NOT queued; caller retains op UNKNOWN");
            }
            return;
        }
        CookingDatabase.PendingDeliveryRow row = new CookingDatabase.PendingDeliveryRow(
                nonce.toString(),
                playerUuid.toString(),
                itemKind,
                itemId,
                1,
                coins,
                System.currentTimeMillis());
        boolean queued = false;
        String failureReason = "DB_CLOSED";
        if (!database.isClosed()) {
            try {
                database.insertPendingDelivery(row);
                queued = true;
            } catch (SQLException | RuntimeException ex) {
                failureReason = ex.getClass().getSimpleName();
            }
        }
        if (queued) {
            return;
        }
        boolean fallbackQueued = false;
        try {
            fallbackQueued = database.durabilityJournal().appendPendingDeliveryFallback(row);
        } catch (RuntimeException ignored) {
            fallbackQueued = false;
        }
        if (logger != null) {
            if (fallbackQueued) {
                logger.log(Level.SEVERE, "b271-online-delivery reason=QUEUE_FALLBACK_QUEUED "
                        + "operationId=" + nonce + " failure=" + failureReason
                        + "; durability-journal fallback queued; caller retains op UNKNOWN");
            } else {
                logger.log(Level.SEVERE, "b271-online-delivery reason=QUEUE_DELIVERY_FAILED "
                        + "operationId=" + nonce + " failure=" + failureReason
                        + "; NOT queued; caller retains op UNKNOWN for reconciliation");
            }
        }
    }

    private void queuePendingDeliverySafe(
            UUID playerUuid, UUID nonce, String itemKind, String itemId, long coins) {
        queuePendingDeliverySafe(database, plugin.getLogger(), playerUuid, nonce, itemKind, itemId, coins);
    }

    /** Waits (bounded) for in-flight companion purchases; called from {@code onDisable}. */
    public void awaitPendingPurchases(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        while (!inFlightPurchases.isEmpty() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (dailyRequestService != null) {
            dailyRequestService.awaitPendingClaims(Math.max(0L, timeoutMs));
        }
    }

    /** B-262: {@code sku="daily_request"} delegates to the daily-request service (never a purchase charge). */
    private void handleDailyRequestBuy(Player player, SessionState st) {
        if (dailyRequestService == null) {
            notice(st, "デイリー依頼サービスが利用できません", "warn");
            pushSnapshot(player, st);
            return;
        }
        UUID uuid = player.getUniqueId();
        dailyRequestService.claim(player, outcome -> {
            SessionState cur = sessions.get(uuid);
            if (cur == null) {
                cur = st;
            }
            notice(cur, outcome.message(), outcome.success() ? "ok" : "warn");
            if (!player.isOnline()) {
                return;
            }
            if (outcome.success()) {
                player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.25f);
            }
            pushSnapshot(player, cur);
        });
    }

    /** B-262: {@code sku="seed:<cropId>"} buys one seed after a fail-closed trader-unlock check. */
    private void handleSeedBuy(Player player, SessionState st, String cropId, UUID uuid, UUID nonce) {
        Optional<CropType> cropOpt = CropType.byId(cropId == null ? "" : cropId);
        if (cropOpt.isEmpty()) {
            notice(st, "不明な種です", "warn");
            pushSnapshot(player, st);
            return;
        }
        CropType crop = cropOpt.get();
        if (!tryStartPurchase(inFlightPurchases, uuid)) {
            notice(st, "購入処理中です。完了までお待ちください。", "warn");
            pushSnapshot(player, st);
            return;
        }
        Runnable proceed = () -> {
            notice(st, "購入処理中...", "info");
            pushSnapshot(player, st);
            if (!beginOnlinePurchaseOperation(uuid, nonce, "seed", crop.id(), config.seedCoins())) {
                inFlightPurchases.remove(uuid);
                notice(st, "購入処理に失敗しました (ERROR)", "warn");
                pushSnapshot(player, st);
                return;
            }
            try {
                economy.chargeSeedAsync(uuid, crop, nonce).whenComplete((res, err) ->
                        completePurchase(player, st, uuid, nonce, "seed", crop.id(),
                                res, err, config.seedCoins(), crop.seedDisplayName(),
                                () -> CookingItems.createSeed(crop, 1), nonce.toString()));
            } catch (RuntimeException | LinkageError ex) {
                // B-271追加修正: 課金ディスパッチの同期例外は課金可否不明のため、opをPROCESSINGの
                // まま残さず UNKNOWN(CHARGE_DISPATCH_FAILED) に保留し保留通知にする。
                // 課金前の事前拒否（begin失敗のERROR通知）とは区別する。
                markOnlinePurchaseUnknown(nonce.toString(), "CHARGE_DISPATCH_FAILED");
                inFlightPurchases.remove(uuid);
                notice(st, "購入結果を確認中です。時間をおいて確認してください", "warn");
                pushSnapshot(player, st);
            }
        };
        Runnable locked = () -> {
            inFlightPurchases.remove(uuid);
            notice(st, "種の購入には食料品商『マロン』の解放が必要です。街のマロンに話しかけて解放してください", "warn");
            pushSnapshot(player, st);
        };
        if (!config.requireFoodTraderUnlock()) {
            proceed.run();
            return;
        }
        CookingEquipmentProvider.isFoodTraderUnlockedAsync(uuid).whenComplete((unlocked, err) -> {
            if (!plugin.isEnabled()) {
                inFlightPurchases.remove(uuid);
                return;
            }
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (DailyCookingRequestService.canPurchaseSeed(config, err == null ? unlocked : null)) {
                        proceed.run();
                    } else {
                        locked.run();
                    }
                });
            } catch (RuntimeException ex) {
                inFlightPurchases.remove(uuid);
            }
        });
    }

    private void handleShopBuy(Player player, SessionState st, Map<String, Object> msg) {
        String sku = MiniJson.getString(msg, "sku", "").strip().toLowerCase(Locale.ROOT);
        UUID uuid = player.getUniqueId();
        UUID nonce = UUID.randomUUID();
        if ("daily_request".equals(sku)) {
            handleDailyRequestBuy(player, st);
            return;
        }
        if (sku.startsWith("seed:")) {
            handleSeedBuy(player, st, sku.substring("seed:".length()), uuid, nonce);
            return;
        }
        if (sku.startsWith("seasoning:")) {
            Optional<SeasoningType> typeOpt = SeasoningType.byId(sku);
            if (typeOpt.isEmpty()) {
                notice(st, "不明な調味料です", "warn");
                pushSnapshot(player, st);
                return;
            }
            if (!tryStartPurchase(inFlightPurchases, uuid)) {
                notice(st, "購入処理中です。完了までお待ちください。", "warn");
                pushSnapshot(player, st);
                return;
            }
            SeasoningType type = typeOpt.get();
            long coins = seasoningPrice(type);
            notice(st, "購入処理中...", "info");
            pushSnapshot(player, st);
            if (!beginOnlinePurchaseOperation(uuid, nonce, "seasoning", type.id(), coins)) {
                inFlightPurchases.remove(uuid);
                notice(st, "購入処理に失敗しました (ERROR)", "warn");
                pushSnapshot(player, st);
                return;
            }
            try {
                economy.chargeSeasoningAsync(uuid, type, nonce).whenComplete((res, err) ->
                        completePurchase(player, st, uuid, nonce, "seasoning", type.id(),
                                res, err, coins, type.displayName(),
                                () -> CookingItems.createSeasoning(type, 1), nonce.toString()));
            } catch (RuntimeException | LinkageError ex) {
                // B-271追加修正: seed購入と同様、課金ディスパッチ例外ではopを
                // UNKNOWN(CHARGE_DISPATCH_FAILED)に保留し保留通知にする（事前拒否と区別）。
                markOnlinePurchaseUnknown(nonce.toString(), "CHARGE_DISPATCH_FAILED");
                inFlightPurchases.remove(uuid);
                notice(st, "購入結果を確認中です。時間をおいて確認してください", "warn");
                pushSnapshot(player, st);
            }
            return;
        }
        String utensilId = sku.startsWith("utensil:") ? sku.substring("utensil:".length()) : sku;
        Optional<UtensilType> utensilOpt = CookingEquipmentProvider.utensilFromItemId(utensilId);
        if (utensilOpt.isEmpty()) {
            notice(st, "不明な調理器具です", "warn");
            pushSnapshot(player, st);
            return;
        }
        UtensilType type = utensilOpt.get();
        // B-238: utensils are equipment. Legacy SHOP_BUY framing (no strict v2 binding) is
        // rejected at zero charge and never reaches any economy path; the legacy direct
        // utensil charge is removed from this surface entirely.
        String itemKey = MiniJson.getString(msg, "itemKey", "");
        if (!isStrictEquipmentPurchaseRequest(msg)
                || !CookingEquipmentProvider.stableKeyFor(type).equals(itemKey)) {
            notice(st, CookingEquipmentProvider.rejectMessage(
                    dev.fugu.api.trader.EquipmentRejectReason.CONTRACT_VERSION_MISMATCH), "warn");
            pushSnapshot(player, st);
            return;
        }
        if (!player.hasPermission("fugu.villager.buy")) {
            notice(st, "設備購入の権限がありません", "warn");
            pushSnapshot(player, st);
            return;
        }
        if (!tryStartPurchase(inFlightPurchases, uuid)) {
            notice(st, "購入処理中です。完了までお待ちください。", "warn");
            pushSnapshot(player, st);
            return;
        }
        notice(st, "購入処理中...", "info");
        pushSnapshot(player, st);
        try {
            CookingEquipmentProvider.commitPurchaseAsync(
                            uuid,
                            MiniJson.getString(msg, "quoteId", ""),
                            MiniJson.getString(msg, "orderOpId", ""),
                            MiniJson.getLong(msg, "expectedPriceMinor", 0L),
                            MiniJson.getLong(msg, "catalogGeneration", 0L),
                            MiniJson.getLong(msg, "viewEpoch", 0L),
                            "cooking")
                    .whenComplete((result, err) ->
                            completeEquipmentPurchase(player, st, uuid, type, result, err));
        } catch (RuntimeException | LinkageError ex) {
            inFlightPurchases.remove(uuid);
            notice(st, "購入処理に失敗しました (SERVER_CONTRACT_UNSUPPORTED)", "warn");
            pushSnapshot(player, st);
        }
    }

    /**
     * Common-purchase completion: the entitlement is durable Core mail, so no local pending
     * delivery is queued and nothing is handed over directly (claim via {@code /fugu claim}).
     */
    private void completeEquipmentPurchase(
            Player player, SessionState st, UUID uuid, UtensilType type,
            TraderEquipmentService.EquipmentPurchaseResult result, Throwable err) {
        if (!plugin.isEnabled()) {
            inFlightPurchases.remove(uuid);
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    SessionState cur = sessions.get(uuid);
                    if (cur == null) {
                        cur = st;
                    }
                    cur.equipmentQuotes.remove(CookingEquipmentProvider.stableKeyFor(type));
                    if (err == null && result != null && result.ok()) {
                        notice(cur, "「" + type.displayName() + "」の購入が確定しました。`/fugu claim` で受け取れます", "ok");
                        if (player.isOnline()) {
                            player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.25f);
                        }
                    } else if (player.isOnline()) {
                        dev.fugu.api.trader.EquipmentRejectReason reason =
                                result != null && result.rejectReasonOrNull() != null
                                        ? result.rejectReasonOrNull()
                                        : dev.fugu.api.trader.EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED;
                        notice(cur, CookingEquipmentProvider.rejectMessage(reason), "warn");
                    }
                    if (player.isOnline()) {
                        pushSnapshot(player, cur);
                    }
                } finally {
                    inFlightPurchases.remove(uuid);
                }
            });
        } catch (RuntimeException ex) {
            inFlightPurchases.remove(uuid);
        }
    }

    /**
     * Resolves the food-trader unlock (async, fail-closed) and issues durable equipment quotes
     * for the snapshot. Completions schedule a fresh push so the client converges on shop items
     * carrying non-blank {@code quoteId}s when purchasable.
     */
    private void ensureEquipmentState(Player player, SessionState st) {
        if (player == null || st == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        if (isFoodUnlockCacheStale(st, System.currentTimeMillis())) {
            if (st.foodUnlockPending) {
                return;
            }
            // Resolve through the state service directly so an absent service / failed fetch
            // stays distinguishable from a genuine locked verdict: failures leave the cache
            // null for the next snapshot retry instead of pinning Boolean.FALSE.
            TraderStateService stateService = CookingEquipmentProvider.loadTraderStateService();
            if (stateService == null) {
                st.foodUnlockedCache = null;
                return;
            }
            java.util.concurrent.CompletableFuture<Boolean> future;
            try {
                future =
                        stateService.isUnlockedAsync(
                                new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                                CookingEquipmentProvider.TRADER_ID);
            } catch (RuntimeException | LinkageError ex) {
                st.foodUnlockedCache = null;
                return;
            }
            if (future == null) {
                st.foodUnlockedCache = null;
                return;
            }
            st.foodUnlockPending = true;
            future.whenComplete((unlocked, err) -> {
                        if (!plugin.isEnabled()) {
                            st.foodUnlockPending = false;
                            return;
                        }
                        try {
                            plugin.getServer().getScheduler().runTask(plugin, () -> {
                                st.foodUnlockPending = false;
                                if (err == null && unlocked != null) {
                                    st.foodUnlockedCache = unlocked;
                                    st.foodUnlockedFetchedAtMs = System.currentTimeMillis();
                                } else {
                                    st.foodUnlockedCache = null;
                                    st.foodUnlockedFetchedAtMs = 0L;
                                }
                                if (st.open && sessions.get(uuid) == st) {
                                    pushSnapshot(player, st);
                                }
                            });
                        } catch (RuntimeException ex) {
                            st.foodUnlockPending = false;
                            st.foodUnlockedCache = null;
                        }
                    });
            return;
        }
        if (!st.foodUnlockedCache) {
            return;
        }
        for (UtensilType type : UtensilType.values()) {
            String stableKey = CookingEquipmentProvider.stableKeyFor(type);
            if (st.equipmentQuotes.containsKey(stableKey)) {
                continue;
            }
            if (!st.pendingEquipmentQuotes.add(stableKey)) {
                continue;
            }
            long viewEpoch = st.viewEpoch;
            CookingEquipmentProvider.createQuoteAsync(uuid, stableKey, "cooking", viewEpoch)
                    .whenComplete((result, err) -> {
                        if (!plugin.isEnabled()) {
                            st.pendingEquipmentQuotes.remove(stableKey);
                            return;
                        }
                        try {
                            plugin.getServer().getScheduler().runTask(plugin, () -> {
                                st.pendingEquipmentQuotes.remove(stableKey);
                                if (result != null && st.viewEpoch == viewEpoch) {
                                    st.equipmentQuotes.put(stableKey, result);
                                }
                                if (st.open && sessions.get(uuid) == st) {
                                    pushSnapshot(player, st);
                                }
                            });
                        } catch (RuntimeException ex) {
                            st.pendingEquipmentQuotes.remove(stableKey);
                        }
                    });
        }
    }

    private void completePurchase(
            Player player, SessionState st, UUID uuid, UUID nonce, String itemKind, String itemId,
            CookingEconomy.TxResult res, Throwable err,
            long coins, String displayName, java.util.function.Supplier<ItemStack> factory,
            String operationId) {
        boolean paidOk = err == null && res != null && res.ok();
        boolean commitUnknown = err != null || (res != null && res.isCommitUnknown());
        if (!plugin.isEnabled()) {
            if (paidOk) {
                queuePendingDeliverySafe(uuid, nonce, itemKind, itemId, coins);
                markOnlinePurchaseUnknown(operationId, "PLUGIN_DISABLED");
            } else if (commitUnknown) {
                markOnlinePurchaseUnknown(operationId, "COMMIT_UNKNOWN");
            } else {
                markOnlinePurchaseDenied(operationId, res);
            }
            inFlightPurchases.remove(uuid);
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    SessionState cur = sessions.get(uuid);
                    if (cur == null) {
                        cur = st;
                    }
                    if (paidOk) {
                        if (shouldQueuePendingDelivery(
                                paidOk, plugin.isEnabled(), player.isOnline(), player.isDead())) {
                            queuePendingDeliverySafe(uuid, nonce, itemKind, itemId, coins);
                            markOnlinePurchaseUnknown(operationId, "NOT_DELIVERED_ONLINE");
                            return;
                        }
                        // B-271 revised §8.3 async-return re-check: never give directly while
                        // the operation lifecycle is blocked; queue durably instead.
                        if (database.isOperationLifecycleBlocked()) {
                            queuePendingDeliverySafe(uuid, nonce, itemKind, itemId, coins);
                            markOnlinePurchaseUnknown(operationId, "JOURNAL_INCOMPLETE");
                            notice(cur, "購入結果を確認中です。時間をおいて確認してください", "warn");
                            return;
                        }
                        // B-271 revised §8.3: staged DELIVERY child (own durable op + fixed
                        // key) is PROCESSING before the actual handover; the charge parent
                        // is confirmed only after handover AND the recipient receipt
                        // (save + readback verified) confirm under the same delivery
                        // op/item. Charge-commit-unknown never reaches here.
                        CookingOperationJournal opsJournal = database.operationJournal();
                        String deliveryOpId = CookingOperationJournal.stageOpId(operationId, "DELIVERY");
                        boolean deliveryBegun = opsJournal.beginOperation(deliveryOpId, operationId,
                                "DELIVERY", "DELIVERY", "-", "-", "cook-deliver-" + nonce,
                                uuid.toString(), itemKind + "_" + itemId, coins,
                                System.currentTimeMillis())
                                && opsJournal.markOperationProcessing(deliveryOpId);
                        if (!deliveryBegun) {
                            queuePendingDeliverySafe(uuid, nonce, itemKind, itemId, coins);
                            markOnlinePurchaseUnknown(operationId, "DELIVERY_INTENT_FAILED");
                            notice(cur, "購入結果を確認中です。時間をおいて確認してください", "warn");
                            return;
                        }
                        // B-271 P2-5: a throwing handover records UNKNOWN on the
                        // DELIVERY child + charge parent and falls back to the pending
                        // notice below; never strand PROCESSING ops or claim success.
                        boolean handedOver = FuguCookingPlugin.handoverOnlinePurchaseOrUnknown(
                                () -> giveOrDrop(player, factory.get()), opsJournal, deliveryOpId,
                                operationId, plugin.getLogger());
                        if (!handedOver) {
                            notice(cur, "購入結果を確認中です。時間をおいて確認してください", "warn");
                            return;
                        }
                        boolean receiptVerified = recordOnlinePurchaseReceipt(player, nonce)
                                && verifyOnlinePurchaseReceipt(player, nonce);
                        if (!receiptVerified) {
                            opsJournal.markOperationUnknown(deliveryOpId, "RECEIPT_FAILED");
                            markOnlinePurchaseUnknown(operationId, "RECEIPT_FAILED");
                            notice(cur, "購入結果を確認中です。時間をおいて確認してください", "warn");
                            return;
                        }
                        boolean confirmed = opsJournal.markOperationConfirmed(deliveryOpId)
                                && opsJournal.markOperationConfirmed(operationId);
                        if (!confirmed) {
                            markOnlinePurchaseUnknown(operationId, "CONFIRM_FAILED");
                            notice(cur, "購入結果を確認中です。時間をおいて確認してください", "warn");
                            return;
                        }
                        releaseOnlinePurchaseReceipt(player, nonce);
                        player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.25f);
                        notice(cur, "「" + displayName + "」を購入しました（-" + CookingTexts.formatCoins(coins) + "）", "ok");
                    } else if (player.isOnline()) {
                        if (commitUnknown) {
                            // B-271 §8.3: retained as OP_UNKNOWN; no definitive outcome shown.
                            markOnlinePurchaseUnknown(operationId, "COMMIT_UNKNOWN");
                            notice(cur, "購入結果を確認中です。時間をおいて確認してください", "warn");
                        } else if (res != null && res.nsf()) {
                            markOnlinePurchaseDenied(operationId, res);
                            notice(cur, "コインが不足しています（必要: " + CookingTexts.formatCoins(coins) + "）", "warn");
                        } else {
                            markOnlinePurchaseDenied(operationId, res);
                            String code = res != null ? res.errorCode().name() : "ERROR";
                            notice(cur, "購入処理に失敗しました (" + code + ")", "warn");
                        }
                    }
                    pushSnapshot(player, cur);
                } finally {
                    inFlightPurchases.remove(uuid);
                }
            });
        } catch (RuntimeException ex) {
            // Scheduler rejected the task (shutdown race): a paid purchase must be queued, never dropped.
            if (paidOk) {
                queuePendingDeliverySafe(uuid, nonce, itemKind, itemId, coins);
                markOnlinePurchaseUnknown(operationId, "PLUGIN_DISABLED");
            } else if (commitUnknown) {
                markOnlinePurchaseUnknown(operationId, "COMMIT_UNKNOWN");
            }
            inFlightPurchases.remove(uuid);
        }
    }

    /**
     * B-271 revised §8.3: fsyncs + reads back OP_BEGIN (fixed charge key derived exactly as
     * {@link CookingEconomy#chargeSinkAsync} derives it) and OP_PROCESSING in the separate
     * operation journal before the charge call. Refuses with no charge attempted while the
     * lifecycle is blocked (legacy load incomplete or ops journal degraded).
     */
    private boolean beginOnlinePurchaseOperation(
            UUID uuid, UUID nonce, String itemKind, String itemId, long coins) {
        if (database == null || database.isOperationLifecycleBlocked()) {
            if (plugin != null) {
                plugin.getLogger().log(Level.SEVERE, "Refusing online purchase because the "
                        + "operation lifecycle is blocked; no charge was attempted");
            }
            return false;
        }
        String chargeKey = "cook-sink-" + itemKind + "_" + itemId + "-" + nonce;
        CookingOperationJournal journal = database.operationJournal();
        return journal.beginOperation(nonce.toString(), "ONLINE_PURCHASE", chargeKey, "-",
                uuid.toString(), itemKind + "_" + itemId, coins, System.currentTimeMillis())
                && journal.markOperationProcessing(nonce.toString());
    }

    private void markOnlinePurchaseUnknown(String operationId, String reasonCode) {
        if (operationId == null || database == null) {
            return;
        }
        try {
            database.operationJournal().markOperationUnknown(operationId, reasonCode);
        } catch (RuntimeException ignored) {
        }
    }

    private void markOnlinePurchaseDenied(String operationId, CookingEconomy.TxResult res) {
        if (operationId == null || database == null) {
            return;
        }
        String reason = res != null && res.errorCode() != null
                ? res.errorCode().name() : "VALIDATION_FAILED";
        try {
            database.operationJournal().markOperationDenied(operationId, reason);
        } catch (RuntimeException ignored) {
        }
    }

    /** Fresh-store readback: the receipt must be present when re-read from the player's PDC. */
    private boolean verifyOnlinePurchaseReceipt(Player player, UUID nonce) {
        try {
            return new FuguCookingPlugin.PlayerPdcReceiptStore(
                    player, new NamespacedKey(plugin, "delivery_receipts"))
                    .hasReceipt(nonce.toString(), 0);
        } catch (RuntimeException | LinkageError ex) {
            if (plugin != null) {
                plugin.getLogger().log(Level.WARNING, "Failed to verify online purchase receipt");
            }
            return false;
        }
    }

    private boolean recordOnlinePurchaseReceipt(Player player, UUID nonce) {
        try {
            new FuguCookingPlugin.PlayerPdcReceiptStore(
                    player, new NamespacedKey(plugin, "delivery_receipts"))
                    .recordReceipt(nonce.toString(), 0);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to record online purchase receipt");
            return false;
        }
    }

    private void releaseOnlinePurchaseReceipt(Player player, UUID nonce) {
        try {
            new FuguCookingPlugin.PlayerPdcReceiptStore(
                    player, new NamespacedKey(plugin, "delivery_receipts"))
                    .releaseReceipt(nonce.toString(), 0);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    static void applyTraderShopResult(SessionState st, boolean ok) {
        // Success: the shop GUI takes over, so the cooking UI must report open=false or the
        // client would pull the shop screen back into the cooking screen. Failure keeps open=true.
        st.open = !ok;
    }

    private void handleOpenTraderShop(Player player, SessionState st, Map<String, Object> msg) {
        String traderId = MiniJson.getString(msg, "traderId", "food");
        boolean ok;
        try {
            ok = player.performCommand("shop");
        } catch (RuntimeException ex) {
            ok = false;
        }
        applyTraderShopResult(st, ok);
        notice(st, ok ? "マロンの店を開きました" : "ショップを開けませんでした（商人プラグイン未導入の可能性があります）",
                ok ? "ok" : "warn");
        pushSnapshot(player, st);
        if (ok && "food".equalsIgnoreCase(traderId)) {
            // keep notice visible in chat as well
            CookingTexts.sendInfo(player, "食料品商『マロン』の棚を開きました");
        }
    }

    private void handleToggleMinigame(Player player, SessionState st) {
        long nowMs = System.currentTimeMillis();
        try {
            ProfileRow profile = database.getOrCreateProfile(player.getUniqueId(), nowMs);
            boolean next = !profile.minigameEnabled();
            database.setMinigameEnabled(player.getUniqueId(), next, nowMs);
            notice(st, "調理ミニゲームを「" + (next ? "ON" : "簡略化") + "」に切り替えました", "ok");
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "toggle minigame via companion failed", ex);
            notice(st, "設定の保存に失敗しました", "warn");
        }
        pushSnapshot(player, st);
    }

    private void handleRequestVisual(Player player, Map<String, Object> msg) {
        List<Object> keys = MiniJson.getList(msg, "visualKeys");
        int sent = 0;
        for (Object k : keys) {
            if (sent >= 16) {
                break;
            }
            if (k instanceof String key && !key.isBlank()) {
                pushVisualForKey(player, key.strip());
                sent++;
            }
        }
    }

    // ----- async studio completion -----

    private void completeStudioAsync(UUID uuid, SessionState sessionRef, VisualResult result, Throwable err, String visualKey) {
        if (!plugin.isEnabled()) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            SessionState st = sessions.get(uuid);
            Player player = Bukkit.getPlayer(uuid);
            if (st == null || player == null || !player.isOnline()) {
                return;
            }
            st.studioGenerating = false;
            if (err != null || result == null || !result.ok()) {
                String text = result == null ? "見た目処理に失敗しました" : result.message();
                notice(st, text, "warn");
            } else {
                notice(st, result.message(), "ok");
                st.studioVisualKey = visualKey;
                if (result.visual() != null) {
                    // visual data goes to every open session via the service listener;
                    // also echo to the requester for immediacy.
                    sendJson(player, visualDataMessage(result.visual()));
                }
            }
            pushSnapshot(player, st);
        });
    }

    // ----- snapshot building -----

    private void pushSnapshot(Player player, SessionState st) {
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            ensureEquipmentState(player, st);
            Map<String, Object> snapshot = buildSnapshot(player, st);
            sendJson(player, snapshot);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "cooking snapshot build failed for " + player.getName(), ex);
        }
    }

    private void sendJson(Player player, Map<String, Object> msg) {
        if (player == null || !player.isOnline()) {
            return;
        }
        byte[] frame;
        try {
            frame = CookingWireCodec.encodeS2C(MiniJson.stringify(msg));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.WARNING, "cooking s2c frame too large for " + player.getName() + ": " + ex.getMessage());
            return;
        }
        try {
            player.sendPluginMessage(plugin, CookingWireCodec.S2C_CHANNEL, frame);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "cooking s2c send failed for " + player.getName(), ex);
        }
    }

    private void pushVisualForKey(Player player, String visualKey) {
        if (visualKey == null || visualKey.isBlank()) {
            return;
        }
        DishVisualRow row;
        try {
            Optional<DishVisualRow> rowOpt = database.findDishVisualIncludingDeleted(visualKey.strip());
            if (rowOpt.isEmpty()) {
                return;
            }
            row = rowOpt.get();
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "visual lookup failed for " + visualKey, ex);
            return;
        }
        if (row.deleted()) {
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("kind", "VISUAL_DELETE");
            msg.put("visualKey", row.visualKey());
            msg.put("revision", (long) row.revision());
            msg.put("reason", "deleted");
            sendJson(player, msg);
            return;
        }
        sendJson(player, visualDataMessage(row));
    }

    static Map<String, Object> visualDataMessage(DishVisualRow row) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", "VISUAL_DATA");
        m.put("visualKey", row.visualKey());
        m.put("revision", (long) row.revision());
        m.put("source", row.source());
        m.put("ownerUuid", row.ownerUuid());
        m.put("dishName", row.dishName());
        m.put("pngBase64", Base64.getEncoder().encodeToString(row.pngBytes()));
        m.put("pngWidth", (long) row.pngWidth());
        m.put("pngHeight", (long) row.pngHeight());
        m.put("vessel", row.vessel());
        m.put("vesselColor", row.vesselColor());
        m.put("vesselRimColor", row.vesselRimColor());
        m.put("fillColor", row.fillColor());
        m.put("voxelJson", row.voxelJson());
        return m;
    }

    private Map<String, Object> buildSnapshot(Player player, SessionState st) {
        UUID uuid = player.getUniqueId();
        long nowMs = System.currentTimeMillis();
        ProfileRow profile;
        try {
            profile = database.getOrCreateProfile(uuid, nowMs);
        } catch (SQLException ex) {
            profile = new ProfileRow(uuid.toString(), 0L, 1, true, java.util.Set.of(), "", "", nowMs);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("kind", "SNAPSHOT");
        root.put("equipmentContractVersion", (long) CookingWireCodec.EQUIPMENT_CONTRACT_VERSION);
        root.put("open", st.open);
        root.put("generation", generationCounter.getAndIncrement());
        root.put("tab", st.tab);
        root.put("notice", st.notice == null ? "" : st.notice);
        root.put("noticeTone", st.noticeTone == null ? "info" : st.noticeTone);

        boolean foodUnlocked = st.foodUnlockedCache != null && st.foodUnlockedCache;
        root.put("player", playerSection(player, profile, foodUnlocked));
        root.put("dailySpecial", dailySpecialSection(player, profile));
        root.put("classicDex", classicDexSection(player, st));
        root.put("chefJournal", chefJournalSection(player, profile));
        root.put("aiDex", aiDexSection(player, st));
        root.put("chefConsult", chefConsultSection(player, st));
        root.put("studio", studioSection(player, st));
        root.put("shop", shopSection(player, st, foodUnlocked));
        root.put("guide", guideSection());
        root.put("settings", settingsSection(player, uuid));
        return root;
    }

    private Map<String, Object> playerSection(Player player, ProfileRow profile, boolean foodUnlocked) {
        CookingRank rank = CookingRank.forLevel(profile.rankLevel());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rankLevel", (long) profile.rankLevel());
        m.put("rankTitle", rank.title());
        m.put("xp", profile.xp());
        CookingRank next = rank.next();
        m.put("nextRankXp", next == null ? profile.xp() : next.requiredXp());
        m.put("balanceMinor", economy != null ? economy.balanceMinor(player.getUniqueId()) : 0L);
        m.put("currencyScale", (long) config.currencyScale());
        m.put("minigameEnabled", profile.minigameEnabled());
        m.put("isOp", hasAdminPermission(player));
        m.put("foodTraderUnlocked", foodUnlocked);
        m.put("foodTraderGateEnabled", config.requireFoodTraderUnlock());
        m.put("activeTitle", profile.title() == null ? "" : profile.title());
        return m;
    }

    private Map<String, Object> dailySpecialSection(Player player, ProfileRow profile) {
        DishDefinition dish = DailySpecial.forToday();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dishId", dish.id());
        m.put("dishName", dish.displayName());
        m.put("station", dish.preferredStation().name());
        m.put("starsHint", 3L);
        m.put("completedToday", DailySpecial.currentDayKey().equals(profile.dailyBonusDay()));
        return m;
    }

    private Map<String, Object> classicDexSection(Player player, SessionState st) {
        UUID uuid = player.getUniqueId();
        // B-251/B-268: boss-dishes.enabled（既定OFF）のときはボス料理をCompanion図鑑にも出さない。
        // ゲートON時は対象プレイヤーの農林料理師レベルで絞る。
        List<DishDefinition> all = classicDexDishesForPlayer(config.bossDishesEnabled(), uuid);
        String filter = st.categoryFilter == null ? "" : st.categoryFilter.strip();
        List<DishDefinition> filtered = new ArrayList<>();
        for (DishDefinition d : all) {
            if (filter.isEmpty() || filter.equalsIgnoreCase("all")
                    || d.category().name().equalsIgnoreCase(filter)
                    || d.category().displayName().equals(filter)) {
                filtered.add(d);
            }
        }
        Map<String, CookingDatabase.DexEntry> dexById = new HashMap<>();
        int discovered = 0;
        int threeStar = 0;
        try {
            for (CookingDatabase.DexEntry e : database.listDexEntries(uuid)) {
                dexById.put(e.dishId(), e);
            }
            discovered = dexById.size();
            for (CookingDatabase.DexEntry e : dexById.values()) {
                if (e.bestStars() >= 3) {
                    threeStar++;
                }
            }
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "classic dex load failed", ex);
        }
        int totalPages = Math.max(1, (filtered.size() + CLASSIC_PAGE_SIZE - 1) / CLASSIC_PAGE_SIZE);
        int page = Math.min(Math.max(0, st.classicPage), totalPages - 1);
        List<Object> items = new ArrayList<>();
        int from = page * CLASSIC_PAGE_SIZE;
        int to = Math.min(filtered.size(), from + CLASSIC_PAGE_SIZE);
        for (int i = from; i < to; i++) {
            DishDefinition d = filtered.get(i);
            CookingDatabase.DexEntry e = dexById.get(d.id());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("dishId", d.id());
            item.put("name", d.displayName());
            item.put("category", d.category().name());
            item.put("station", d.preferredStation().name());
            item.put("stationName", d.preferredStation().displayName());
            item.put("materialId", baseMaterialForCategory(d.category()).name());
            item.put("modelId", d.itemModelId());
            item.put("discovered", e != null);
            item.put("bestStars", e == null ? 0L : (long) e.bestStars());
            item.put("cookCount", e == null ? 0L : (long) e.cookCount());
            List<Object> ingredients = new ArrayList<>();
            for (IngredientToken t : d.ingredients()) {
                ingredients.add(t.japaneseName());
            }
            item.put("ingredients", ingredients);
            List<Object> ingredientSources = new ArrayList<>();
            for (String source : ingredientSourceTexts(d.ingredients())) {
                ingredientSources.add(source);
            }
            item.put("ingredientSources", ingredientSources);
            item.put("buffsSummary", CookingTexts.formatBuffsSummary(d.buffs(), d.satiety()));
            item.put("bossDish", d.isBossDish());
            item.put("bossPrepSummary", dev.fugu.cooking.buff.BossDishPrepApplier.formatBossPrep(d.bossPrep()));
            item.put("preferredFishHint", String.join(", ", d.preferredFishIds()));
            items.add(item);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("totalCount", (long) all.size());
        m.put("discoveredCount", (long) discovered);
        m.put("threeStarCount", (long) threeStar);
        m.put("categoryFilter", filter);
        m.put("page", (long) page);
        m.put("totalPages", (long) totalPages);
        m.put("items", items);
        return m;
    }

    private Map<String, Object> chefJournalSection(Player player, ProfileRow profile) {
        int[] counters = journalCounters(player.getUniqueId(), profile);
        List<Object> milestones = new ArrayList<>();
        for (ChefJournalMilestone milestone : ChefJournalMilestone.values()) {
            int progress = ChefJournalMilestone.progressFor(
                    milestone, counters[0], counters[1], counters[2], counters[3]);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", milestone.id());
            m.put("axis", milestone.axis().name());
            m.put("title", milestone.title());
            m.put("description", milestone.axis().displayName() + " " + milestone.requiredCount() + " で達成");
            m.put("progress", (long) progress);
            m.put("target", (long) milestone.requiredCount());
            m.put("completed", milestone.isAchieved(progress));
            m.put("claimed", profile.hasClaimedMilestone(milestone.id()));
            List<String> rewardParts = new ArrayList<>();
            for (ChefJournalMilestone.SeasoningReward r : milestone.rewardList()) {
                rewardParts.add(r.seasoning().displayName() + " x" + r.amount());
            }
            m.put("rewardLabel", String.join(", ", rewardParts));
            m.put("titleReward", milestone.title());
            m.put("equipped", profile.hasClaimedMilestone(milestone.id())
                    && milestone.title().equals(profile.title()));
            milestones.add(m);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("milestones", milestones);
        return m;
    }

    private int[] journalCounters(UUID uuid, ProfileRow profile) {
        int aiDiscoveries = 0;
        try {
            aiDiscoveries = database.countAiDiscoveriesByPlayer(uuid);
        } catch (SQLException ignored) {
        }
        return new int[] {
            aiDiscoveries,
            profile.threeStarCooks(),
            profile.feastGuestsServed(),
            profile.masteredStations().size()
        };
    }

    /** AiVesselType (9 ids) -> VesselPreset (8 ids); a live visual's stored vessel wins. */
    static String normalizeAiDexVessel(DishVisualRow visual, AiVesselType recordVessel) {
        if (visual != null && !visual.deleted()) {
            return VesselPreset.normalize(visual.vessel()).id();
        }
        if (recordVessel == null) {
            return VesselPreset.PLATE.id();
        }
        return switch (recordVessel) {
            case RAMEN -> VesselPreset.RAMEN.id();
            case SKILLET_PLATE -> VesselPreset.SKILLET.id();
            case DONABE -> VesselPreset.DONABE.id();
            case FUNAMORI -> VesselPreset.BOARD.id();
            case DESSERT, DRINK -> VesselPreset.PARFAIT.id();
            case BOWL, PLATTER, BIZARRE -> VesselPreset.PLATE.id();
        };
    }

    private Map<String, Object> aiDexSection(Player player, SessionState st) {
        int total = 0;
        List<AiRecipeRecord> pageItems = List.of();
        int totalPages = 1;
        try {
            total = database.countAiRecipes();
            totalPages = Math.max(1, (total + AI_PAGE_SIZE - 1) / AI_PAGE_SIZE);
            st.aiPage = clampPage(st.aiPage, totalPages);
            int offset = st.aiPage * AI_PAGE_SIZE;
            pageItems = database.listAiRecipes(AI_PAGE_SIZE, offset);
        } catch (SQLException ex) {
            st.aiPage = clampPage(st.aiPage, totalPages);
            plugin.getLogger().log(Level.WARNING, "ai dex load failed", ex);
        }
        List<Object> items = new ArrayList<>();
        for (AiRecipeRecord record : pageItems) {
            String visualKey = CookingItems.normalizeAiVisualKey(record.comboHash());
            DishVisualRow visual = null;
            try {
                visual = database.findDishVisualIncludingDeleted(visualKey).orElse(null);
            } catch (SQLException ignored) {
            }
            boolean canEdit = visualService.canEditVisual(player.getUniqueId(), hasAdminPermission(player),
                    visual == null ? syntheticOwnerRow(record) : visual);
            boolean rerollUsed = visual != null && visual.rerollCount() >= 1;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("comboHash", record.comboHash());
            item.put("dishName", record.displayName());
            item.put("station", record.station().name());
            item.put("stationName", record.station().displayName());
            item.put("vessel", normalizeAiDexVessel(visual, record.vessel()));
            item.put("synergy", (long) record.synergy());
            item.put("bizarre", record.bizarre());
            item.put("comment", record.comment());
            item.put("buffsSummary", CookingTexts.formatBuffsSummary(record.buffs(), false));
            List<Object> ingredients = new ArrayList<>(record.ingredientTokens());
            item.put("ingredients", ingredients);
            item.put("discovererUuid", record.discovererUuid());
            item.put("discovererName", record.discovererName());
            item.put("timesCooked", (long) record.timesCooked());
            item.put("visualKey", visual == null || visual.deleted() ? "" : visualKey);
            item.put("canEditVisual", canEdit);
            item.put("rerollUsed", rerollUsed);
            // Free reroll is meaningful only once a visual exists, and only for its creator
            // (an OP rerolling another player's recipe does not consume the creator's slot).
            boolean isCreator = visual != null && !visual.deleted()
                    && player.getUniqueId().toString().equalsIgnoreCase(
                            visual.ownerUuid() == null ? "" : visual.ownerUuid());
            item.put("canFreeReroll", isCreator && !rerollUsed);
            items.add(item);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("page", (long) st.aiPage);
        m.put("totalPages", (long) totalPages);
        m.put("totalCount", (long) total);
        m.put("selectedComboHash", st.selectedComboHash == null ? "" : st.selectedComboHash);
        m.put("items", items);
        return m;
    }

    private DishVisualRow syntheticOwnerRow(AiRecipeRecord record) {
        long now = System.currentTimeMillis();
        return new DishVisualRow(
                CookingItems.normalizeAiVisualKey(record.comboHash()), "ai",
                record.discovererUuid() == null ? "" : record.discovererUuid(),
                record.discovererName(), record.displayName(), record.comboHash(),
                new byte[0], 0, 0, "plate", "", "", "", "", 1, 0, false, now, now);
    }

    private Map<String, Object> chefConsultSection(Player player, SessionState st) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, IngredientToken> tokensByKey = new LinkedHashMap<>();
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            ItemTokenResolver.resolveToken(stack).ifPresent(token -> {
                String key = token.canonical();
                counts.merge(key, Math.max(1, stack.getAmount()), Integer::sum);
                tokensByKey.putIfAbsent(key, token);
            });
        }
        List<Object> inventoryIngredients = new ArrayList<>();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            IngredientToken token = tokensByKey.get(e.getKey());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("token", e.getKey());
            item.put("name", token == null ? e.getKey() : token.japaneseName());
            item.put("count", (long) e.getValue());
            item.put("isFish", token != null && token.isFishLike());
            inventoryIngredients.add(item);
        }
        long aiRemaining = 0L;
        long aiCooldownSec = 0L;
        try {
            Optional<CookingDatabase.AiDailyUsageRow> usage =
                    database.getAiUsage(player.getUniqueId(), DailySpecial.currentDayKey());
            int count = usage.map(CookingDatabase.AiDailyUsageRow::count).orElse(0);
            aiRemaining = Math.max(0L, (long) config.aiDailyLimit() - count);
            long last = usage.map(CookingDatabase.AiDailyUsageRow::lastUsedMs).orElse(0L);
            if (last > 0L) {
                long remain = config.aiCooldownMs() - (System.currentTimeMillis() - last);
                aiCooldownSec = remain > 0L ? (remain + 999L) / 1000L : 0L;
            }
        } catch (SQLException ignored) {
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("inventoryIngredients", inventoryIngredients);
        m.put("adviceText", st.consultText == null ? "" : st.consultText);
        m.put("suggestedDishName", st.consultDishName == null ? "" : st.consultDishName);
        List<Object> suggested = new ArrayList<>();
        if (st.consultIngredients != null) {
            suggested.addAll(st.consultIngredients);
        }
        m.put("suggestedIngredients", suggested);
        m.put("aiRemainingToday", aiRemaining);
        m.put("aiCooldownSec", aiCooldownSec);
        m.put("loading", st.consultLoading);
        return m;
    }

    private Map<String, Object> studioSection(Player player, SessionState st) {
        String targetKey = firstNonBlank(st.studioVisualKey,
                CookingItems.normalizeAiVisualKey(st.studioComboHash));
        DishVisualRow row = null;
        if (!targetKey.isEmpty()) {
            try {
                row = database.findDishVisualIncludingDeleted(targetKey).orElse(null);
            } catch (SQLException ignored) {
            }
        }
        boolean deletedRow = row != null && row.deleted();
        String kind = studioTargetKind(row, targetKey);
        if (row != null) {
            targetKey = row.visualKey();
        }
        boolean canEdit = false;
        if (deletedRow) {
            canEdit = false;
        } else if (row != null && !row.deleted()) {
            canEdit = visualService.canEditVisual(player.getUniqueId(), hasAdminPermission(player), row);
        } else if ("ai".equals(kind)) {
            String combo = targetKey;
            try {
                Optional<AiRecipeRecord> recipe = database.findAiRecipe(combo);
                canEdit = hasAdminPermission(player) || recipe.map(r -> player.getUniqueId().toString()
                        .equalsIgnoreCase(r.discovererUuid() == null ? "" : r.discovererUuid())).orElse(false);
            } catch (SQLException ignored) {
            }
        }
        boolean liveRow = row != null && !row.deleted();
        VesselPreset vessel = deletedRow
                ? VesselPreset.PLATE
                : (liveRow ? VesselPreset.normalize(row.vessel()) : VesselPreset.normalize(st.studioVessel));
        List<Object> customArts = new ArrayList<>();
        for (DishVisualRow art : visualService.listCustomVisuals(player.getUniqueId())) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("visualKey", art.visualKey());
            item.put("name", art.dishName());
            item.put("width", (long) art.pngWidth());
            item.put("height", (long) art.pngHeight());
            item.put("vessel", art.vessel());
            item.put("hasVoxel", art.voxelJson() != null && !art.voxelJson().isBlank());
            item.put("revision", (long) art.revision());
            item.put("createdAtMs", art.createdAtMs());
            customArts.add(item);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("targetVisualKey", studioTargetVisualKey(row));
        m.put("targetComboHash", studioTargetComboHash(kind, deletedRow, targetKey));
        m.put("targetDishName", deletedRow ? "" : (liveRow ? row.dishName() : resolveDishNameForCombo(targetKey)));
        m.put("targetKind", kind);
        m.put("canEditTarget", deletedRow ? false : canEdit);
        m.put("vessel", vessel.id());
        m.put("vesselColor", liveRow ? row.vesselColor() : vessel.defaultVesselColor());
        m.put("vesselRimColor", liveRow ? row.vesselRimColor() : vessel.defaultRimColor());
        m.put("fillColor", liveRow ? row.fillColor() : vessel.defaultFillColor());
        m.put("aiVisualEnabled", config.visualEnabled());
        m.put("visualRemainingToday", (long) visualService.visualRemainingToday(player.getUniqueId()));
        m.put("visualDailyLimit", (long) config.visualDailyLimit());
        m.put("visualCooldownSec", (visualService.visualCooldownRemainingMs(player.getUniqueId()) + 999L) / 1000L);
        m.put("freeRerollAvailable", liveRow && canEdit && row.rerollCount() < 1
                && player.getUniqueId().toString().equalsIgnoreCase(
                        row.ownerUuid() == null ? "" : row.ownerUuid()));
        m.put("generationInFlight", st.studioGenerating);
        m.put("myCustomArts", customArts);
        m.put("maxCustomArts", (long) CookingVisualService.MAX_CUSTOM_ARTS);
        return m;
    }

    Map<String, Object> shopSection(Player player, SessionState st, boolean foodUnlocked) {
        List<Object> items = new ArrayList<>();
        for (SeasoningType type : SeasoningType.values()) {
            long coins = seasoningPrice(type);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sku", "seasoning:" + type.id());
            item.put("kind", "seasoning");
            item.put("name", type.displayName());
            item.put("description", seasoningDescription(type));
            item.put("priceCoins", coins);
            item.put("priceMinor", config.toMinor(coins));
            item.put("materialId", Material.PAPER.name());
            item.put("modelId", type.modelId());
            item.put("lockedByTrader", false);
            item.put("ownedPlacedCount", 0L);
            item.put("maxPlacedCount", 0L);
            item.put("equipment", false);
            item.put("itemKey", "");
            item.put("unlocked", true);
            item.put("quoteId", "");
            item.put("expectedPriceMinor", config.toMinor(coins));
            item.put("catalogGeneration", 0L);
            item.put("providerRegEpoch", 0L);
            item.put("viewEpoch", st.viewEpoch);
            item.put("traderLocationHint", "");
            item.put("lockedReason", "");
            items.add(item);
        }
        for (CropType crop : CropType.values()) {
            items.add(seedShopItem(crop, config, foodUnlocked, st.viewEpoch));
        }
        List<PlacedStationRow> stations = List.of();
        try {
            stations = database.listPlacedStationsByOwner(player.getUniqueId());
        } catch (SQLException ignored) {
        }
        CookingEquipmentProvider equipment = new CookingEquipmentProvider(config);
        for (UtensilType type : UtensilType.values()) {
            long coins = config.utensilPriceCoins(type);
            long priceMinor = equipment.priceMinorFor(type);
            long owned = stations.stream()
                    .filter(s -> type.station().name().equalsIgnoreCase(s.stationType()))
                    .count();
            String stableKey = CookingEquipmentProvider.stableKeyFor(type);
            TraderEquipmentService.EquipmentQuoteResult quote = st.equipmentQuotes.get(stableKey);
            String lockedReason;
            String quoteId = "";
            long expectedPriceMinor = priceMinor;
            long catalogGeneration = 0L;
            long providerRegEpoch = 0L;
            long viewEpoch = st.viewEpoch;
            if (!foodUnlocked) {
                lockedReason = dev.fugu.api.trader.EquipmentRejectReason.TRADER_LOCKED.name();
            } else if (quote != null && quote.ok()) {
                quoteId = quote.quoteIdOrNull() == null ? "" : quote.quoteIdOrNull();
                expectedPriceMinor = quote.priceMinor();
                catalogGeneration = quote.catalogGeneration();
                providerRegEpoch = quote.providerRegEpoch();
                viewEpoch = quote.viewEpoch();
                lockedReason = "";
            } else if (quote != null && quote.rejectReasonOrNull() != null) {
                lockedReason = quote.rejectReasonOrNull().name();
            } else {
                lockedReason =
                        dev.fugu.api.trader.EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED.name();
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sku", "utensil:" + type.id());
            item.put("kind", "utensil");
            item.put("name", type.displayName());
            item.put("description", "対応器具: " + type.station().displayName());
            item.put("priceCoins", coins);
            item.put("priceMinor", priceMinor);
            item.put("materialId", utensilMaterial(type).name());
            item.put("modelId", type.idleModelId());
            item.put("lockedByTrader", !foodUnlocked);
            item.put("ownedPlacedCount", owned);
            item.put("maxPlacedCount", (long) config.maxStationsPerTypePerPlayer());
            item.put("equipment", true);
            item.put("itemKey", stableKey);
            item.put("unlocked", foodUnlocked);
            item.put("quoteId", quoteId);
            item.put("expectedPriceMinor", expectedPriceMinor);
            item.put("catalogGeneration", catalogGeneration);
            item.put("providerRegEpoch", providerRegEpoch);
            item.put("viewEpoch", viewEpoch);
            item.put("traderLocationHint", foodUnlocked ? "" : "街の食料品商『マロン』に話しかけて解放");
            item.put("lockedReason", lockedReason);
            items.add(item);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("equipmentContractVersion", (long) CookingWireCodec.EQUIPMENT_CONTRACT_VERSION);
        m.put("foodTraderUnlocked", foodUnlocked);
        m.put("foodTraderHint", foodUnlocked ? "" : CookingShopUnlockGate.LOCKED_MESSAGE);
        m.put("items", items);
        m.put("dailyRequest", dailyRequestSection(player));
        return m;
    }

    /** B-262 one seed shop row ({@code sku="seed:<cropId>"}); existing seasoning/utensil rows unchanged. */
    static Map<String, Object> seedShopItem(
            CropType crop, CookingConfig config, boolean foodUnlocked, long viewEpoch) {
        long coins = config.seedCoins();
        boolean gated = config.requireFoodTraderUnlock();
        boolean seedUnlocked = !gated || foodUnlocked;
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("sku", "seed:" + crop.id());
        item.put("kind", "seed");
        item.put("name", crop.seedDisplayName());
        item.put("description", crop.displayName() + "の種 / " + coins + "C / "
                + (gated ? "マロン解放後に購入可能" : "いつでも購入可能"));
        item.put("priceCoins", coins);
        item.put("priceMinor", config.toMinor(coins));
        item.put("materialId", "WHEAT_SEEDS");
        item.put("modelId", "seed_" + crop.id());
        item.put("lockedByTrader", !seedUnlocked);
        item.put("ownedPlacedCount", 0L);
        item.put("maxPlacedCount", 0L);
        item.put("equipment", false);
        item.put("itemKey", "");
        item.put("unlocked", seedUnlocked);
        item.put("quoteId", "");
        item.put("expectedPriceMinor", config.toMinor(coins));
        item.put("catalogGeneration", 0L);
        item.put("providerRegEpoch", 0L);
        item.put("viewEpoch", viewEpoch);
        item.put("traderLocationHint", seedUnlocked ? "" : "街の食料品商『マロン』に話しかけて解放");
        item.put("lockedReason", seedUnlocked ? "" : "TRADER_LOCKED");
        return item;
    }

    /** B-262 today's daily-request card for the shop snapshot. */
    private Map<String, Object> dailyRequestSection(Player player) {
        DailyCookingRequest request = DailyCookingRequest.forToday(config);
        int held = DailyCookingRequestService.countHeld(player, request.ingredient());
        boolean completed = false;
        try {
            completed = database.findDailyRequestClaim(request.dayKey(), player.getUniqueId())
                    .map(CookingDatabase.DailyRequestClaimRow::completed)
                    .orElse(false);
        } catch (SQLException ignored) {
        }
        return dailyRequestSection(request, held, completed);
    }

    static Map<String, Object> dailyRequestSection(
            DailyCookingRequest request, int heldCount, boolean completed) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dayKey", request.dayKey());
        m.put("ingredientId", request.ingredientId());
        m.put("ingredientName", request.ingredientName());
        m.put("requiredCount", (long) request.requiredCount());
        m.put("heldCount", (long) Math.max(0, heldCount));
        m.put("completed", completed);
        m.put("rewardCoins", request.rewardCoins());
        m.put("rewardSeedCount", (long) request.rewardSeedCount());
        m.put("sourceText", IngredientGuideCatalog.ingredientSourceText(request.ingredient()));
        m.put("modelId", request.ingredient().modelId());
        m.put("statusText", DailyCookingRequestService.statusText(
                heldCount, request.requiredCount(), completed));
        return m;
    }

    /** B-262 root guide section: 48 entries (12 crops + 36 ingredients) in catalog order. */
    static Map<String, Object> guideSection() {
        List<Object> entries = new ArrayList<>();
        for (IngredientGuideCatalog.GuideEntry entry : IngredientGuideCatalog.guideEntries()) {
            Map<String, Object> item = new LinkedHashMap<>();
            boolean crop = entry.crop();
            item.put("kind", crop ? "crop" : "ingredient");
            item.put("id", entry.id());
            item.put("name", entry.displayName());
            if (crop) {
                CropType cropType = CropType.byId(entry.id()).orElse(null);
                item.put("sourceText", IngredientGuideCatalog.seedSourceText(cropType));
                item.put("modelId", "seed_" + entry.id());
                item.put("materialId", "WHEAT_SEEDS");
            } else {
                dev.fugu.cooking.catalog.IngredientId ing =
                        dev.fugu.cooking.catalog.IngredientId.byId(entry.id()).orElse(null);
                item.put("sourceText", IngredientGuideCatalog.ingredientSourceText(ing));
                item.put("modelId", "ing_" + entry.id());
                item.put("materialId", "PAPER");
            }
            entries.add(item);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("entries", entries);
        m.put("count", (long) entries.size());
        return m;
    }

    /** Parallel per-ingredient sourcing texts for {@code classicDex} items (same order as ingredients). */
    static List<String> ingredientSourceTexts(List<IngredientToken> tokens) {
        List<String> out = new ArrayList<>();
        if (tokens != null) {
            for (IngredientToken token : tokens) {
                out.add(IngredientGuideCatalog.tokenSourceText(token));
            }
        }
        return List.copyOf(out);
    }

    private Map<String, Object> settingsSection(Player player, UUID uuid) {
        List<Object> feasts = new ArrayList<>();
        if (feastManager != null) {
            for (PlacedFeastRow row : feastManager.listFeastsByOwner(uuid)) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", row.id());
                item.put("dishName", row.displayName());
                item.put("stars", (long) row.stars());
                item.put("servingsLeft", (long) row.servingsLeft());
                item.put("maxServings", (long) row.maxServings());
                item.put("world", row.world());
                item.put("x", (long) row.x());
                item.put("y", (long) row.y());
                item.put("z", (long) row.z());
                String visualKey = row.visualId() != null && !row.visualId().isBlank()
                        ? row.visualId()
                        : CookingItems.normalizeAiVisualKey(row.aiComboHash());
                item.put("visualKey", visualKey == null ? "" : visualKey);
                feasts.add(item);
            }
        }
        List<Object> stations = new ArrayList<>();
        try {
            for (PlacedStationRow row : database.listPlacedStationsByOwner(uuid)) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", row.id());
                item.put("type", row.stationType());
                String typeName = "";
                try {
                    typeName = DishStation.valueOf(row.stationType().toUpperCase(Locale.ROOT)).displayName();
                } catch (RuntimeException ignored) {
                }
                item.put("typeName", typeName);
                item.put("world", row.world());
                item.put("x", (long) row.x());
                item.put("y", (long) row.y());
                item.put("z", (long) row.z());
                item.put("busy", false);
                item.put("statusText", "");
                stations.add(item);
            }
        } catch (SQLException ignored) {
        }
        boolean minigame = true;
        try {
            minigame = database.getOrCreateProfile(uuid, System.currentTimeMillis()).minigameEnabled();
        } catch (SQLException ignored) {
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("minigameEnabled", minigame);
        m.put("maxFeasts", (long) config.maxFeastsPerPlayer());
        m.put("feasts", feasts);
        m.put("maxStationsPerType", (long) config.maxStationsPerTypePerPlayer());
        m.put("stations", stations);
        return m;
    }

    // ----- helpers -----

    private String resolveDishNameForCombo(String comboHash) {
        String key = CookingItems.normalizeAiVisualKey(comboHash);
        if (key.isEmpty()) {
            return "";
        }
        try {
            Optional<AiRecipeRecord> recipe = database.findAiRecipe(key);
            if (recipe.isPresent()) {
                return recipe.get().displayName();
            }
        } catch (SQLException ignored) {
        }
        return "";
    }

    private List<IngredientToken> scanHeldTokens(Player player) {
        List<IngredientToken> tokens = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack == null || stack.getType().isAir() || tokens.size() >= 12) {
                continue;
            }
            ItemTokenResolver.resolveToken(stack).ifPresent(token -> {
                if (seen.add(token.canonical())) {
                    tokens.add(token);
                }
            });
        }
        return tokens;
    }

    private long uploadTotalBytes() {
        long total = 0L;
        for (UploadSession s : uploads.values()) {
            total += s.totalBytes;
        }
        return total;
    }

    private void purgeExpiredUploads() {
        long nowMs = System.currentTimeMillis();
        uploads.entrySet().removeIf(e -> nowMs - e.getValue().createdMs > UPLOAD_TIMEOUT_MS);
    }

    private long seasoningPrice(SeasoningType type) {
        return switch (type) {
            case SECRET_DASHI -> config.secretDashiCoins();
            case SPECIAL_SPICE -> config.specialSpiceCoins();
            case GOLD_LEAF -> config.goldLeafCoins();
        };
    }

    private static String seasoningDescription(SeasoningType type) {
        if (type.forceThreeStars()) {
            return "仕上げに入れると品質 ★★★ 確定";
        }
        if (type.durationBonusPercent() > 0) {
            return "品質 +" + type.qualityBonus() + " / バフ時間 +" + type.durationBonusPercent() + "%";
        }
        return "品質 +" + type.qualityBonus();
    }

    private static Material utensilMaterial(UtensilType type) {
        return switch (type) {
            case IRON_SKILLET -> Material.IRON_INGOT;
            case CUTTING_BOARD -> Material.OAK_SLAB;
            case STONE_OVEN -> Material.FURNACE;
            case CAFE_COUNTER -> Material.CAKE;
            case SMOKER_HEARTH -> Material.SMOKER;
        };
    }

    private static Material baseMaterialForCategory(DishCategory category) {
        return switch (category) {
            case JAPANESE_SEAFOOD -> Material.COOKED_SALMON;
            case EXPLORATION_WORK -> Material.BREAD;
            case SWEETS_DRINKS -> Material.PUMPKIN_PIE;
            case HEARTY_MEAT, FEAST_PLATTER, BOSS_FEAST -> Material.COOKED_BEEF;
        };
    }

    private static String normalizeTab(String raw) {
        String tab = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        return TABS.contains(tab) ? tab : "classic";
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a.strip() : (b == null ? "" : b.strip());
    }

    private static void notice(SessionState st, String text, String tone) {
        st.notice = text == null ? "" : text;
        st.noticeTone = tone == null ? "info" : tone;
    }

    private static void giveOrDrop(Player player, ItemStack item) {
        if (player == null || item == null) {
            return;
        }
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(item);
        for (ItemStack extra : overflow.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), extra);
        }
    }
}
