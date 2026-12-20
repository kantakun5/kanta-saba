package dev.fugu.market;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.market.MarketBoardGeometry.BlockPos;
import dev.fugu.market.MarketBoardGeometry.BoardRecord;
import dev.fugu.market.MarketBoardGeometry.Facing;
import dev.fugu.market.MarketBoardGeometry.TilePlacement;
import dev.fugu.market.MarketBoardRenderer.CandleView;
import dev.fugu.market.MarketBoardRenderer.InstrumentView;
import dev.fugu.market.MarketBoardRenderer.NewsView;
import dev.fugu.market.MarketBoardRenderer.RenderSnapshot;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Rotation;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.GlowItemFrame;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Runtime manager for wall-mounted real-time market boards (GlowItemFrame + custom MapRenderer).
 * Works identically on Vanilla and Companion clients without requiring any client mod.
 */
public final class MarketBoardManager implements Listener, MarketNews.Listener {
    private static final int HEARTBEAT_PERIOD_TICKS = 40;
    private static final int MAX_CANDLES = 36;
    private static final int MAX_NEWS = 6;
    private static final long INTERACT_THROTTLE_MS = 200L;
    private static final double NEAR_COMMAND_RADIUS_SQ = 14.0 * 14.0;
    private static final long RENDER_CACHE_TTL_MS = 2_500L;
    private static final long DB_WARN_COOLDOWN_MS = 30_000L;

    private record PosKey(String world, int x, int y, int z) {}

    public record BoardItemSpec(MarketBoardSize size, String instrument) {}

    private record CachedCandles(List<CandleView> candles, long expiresAtMs) {}

    private record CachedNews(List<NewsView> news, long expiresAtMs) {}

    private record MainThreadSnapshotInput(
            long nowMs,
            MarketRegime regime,
            List<InstrumentView> instruments,
            String featuredId,
            boolean featuredFx,
            long featuredAnchorScaled,
            List<Long> featuredHistoryIndices,
            long baseUnitMinor,
            String timeframe,
            String chartStyle,
            boolean autoCycle,
            String featuredTopHolder,
            String earningsBanner) {}

    private static final class TileMapRenderer extends MapRenderer {
        private final BoardRuntime runtime;
        private final int tileIndex;
        private final ConcurrentHashMap<UUID, Long> lastRenderedByPlayer = new ConcurrentHashMap<>();

        TileMapRenderer(BoardRuntime runtime, int tileIndex) {
            super(true);
            this.runtime = runtime;
            this.tileIndex = tileIndex;
        }

        @Override
        @SuppressWarnings("deprecation")
        public void render(MapView map, MapCanvas canvas, Player player) {
            if (player == null) {
                return;
            }
            long ver = runtime.renderVersion.get();
            byte[][] tiles = runtime.tilePixels;
            if (ver == 0L || tiles == null || tileIndex < 0 || tileIndex >= tiles.length) {
                return;
            }
            UUID playerId = player.getUniqueId();
            Long prev = lastRenderedByPlayer.get(playerId);
            if (prev != null && prev == ver) {
                return;
            }
            byte[] tile = tiles[tileIndex];
            if (tile == null || tile.length != MarketBoardSize.TILE_PIXELS * MarketBoardSize.TILE_PIXELS) {
                return;
            }
            int idx = 0;
            for (int y = 0; y < MarketBoardSize.TILE_PIXELS; y++) {
                for (int x = 0; x < MarketBoardSize.TILE_PIXELS; x++) {
                    canvas.setPixel(x, y, tile[idx++]);
                }
            }
            lastRenderedByPlayer.put(playerId, ver);
        }

        void clearPlayer(UUID playerId) {
            lastRenderedByPlayer.remove(playerId);
        }

        void clearAllPlayers() {
            lastRenderedByPlayer.clear();
        }
    }

    private static final class BoardRuntime {
        BoardRecord record;
        List<TilePlacement> tiles;
        final List<MapView> mapViews = new ArrayList<>();
        final List<TileMapRenderer> renderers = new ArrayList<>();
        final Map<Integer, UUID> entityByTile = new HashMap<>();
        final ConcurrentHashMap<UUID, Long> sentVersionByPlayer = new ConcurrentHashMap<>();
        final AtomicBoolean dirty = new AtomicBoolean(true);
        final AtomicBoolean renderInFlight = new AtomicBoolean(false);
        final AtomicLong renderVersion = new AtomicLong(0L);
        volatile byte[][] tilePixels;
        int cycleIndex;
        long lastCycleAtMs;

        BoardRuntime(BoardRecord record) {
            this.record = record;
            this.tiles = record.tiles();
            this.cycleIndex = initialCycleIndex(record.instrument());
            this.lastCycleAtMs = System.currentTimeMillis();
        }

        String effectiveFeaturedId() {
            if (!record.autoCycle() && !record.instrument().isBlank()) {
                MarketCatalog.Def def = MarketCatalog.find(record.instrument());
                if (def != null) {
                    return def.id();
                }
            }
            List<MarketCatalog.Def> all = MarketCatalog.ALL;
            if (all.isEmpty()) {
                return "FUGU";
            }
            return all.get(Math.floorMod(cycleIndex, all.size())).id();
        }

        private static int initialCycleIndex(String inst) {
            if (inst != null && !inst.isBlank()) {
                for (int i = 0; i < MarketCatalog.ALL.size(); i++) {
                    if (MarketCatalog.ALL.get(i).id().equalsIgnoreCase(inst)) {
                        return i;
                    }
                }
            }
            return 2; // FUGU default
        }
    }

    private final JavaPlugin plugin;
    private final MarketBroker broker;
    private final MarketGui gui;
    private final MarketSettings settings;
    private final MarketCompanionBridge companionBridge;

    private final NamespacedKey keyItemSize;
    private final NamespacedKey keyItemInstrument;
    private final NamespacedKey keyEntityBoardId;
    private final NamespacedKey keyEntityTile;
    private final NamespacedKey keyMapMarker;
    private final NamespacedKey keyTraderEquipment;

    private final Map<String, BoardRuntime> boardsById = new LinkedHashMap<>();
    private final Map<UUID, String> boardIdByEntity = new HashMap<>();
    private final Map<PosKey, String> boardIdByAirPos = new HashMap<>();
    private final Map<PosKey, Set<String>> boardIdsByBackingPos = new HashMap<>();
    private final Map<String, EquipmentQuoteInfo> equipmentQuotesById = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicLong> commandViewEpochs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> interactThrottleMs = new HashMap<>();
    private final ConcurrentHashMap<String, CachedCandles> candleCache = new ConcurrentHashMap<>();
    private volatile CachedNews newsCache;
    private final AtomicLong lastDbWarnMs = new AtomicLong(0L);
    private final Runnable changeListener = this::markAllDirty;

    private ExecutorService renderExecutor;
    private BukkitTask heartbeatTask;
    private volatile boolean stopped;
    private volatile boolean storeLoadedSuccessfully;
    private volatile long loadGeneration;

    public MarketBoardManager(
            JavaPlugin plugin,
            MarketBroker broker,
            MarketGui gui,
            MarketSettings settings,
            MarketCompanionBridge companionBridge) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.broker = Objects.requireNonNull(broker, "broker");
        this.gui = Objects.requireNonNull(gui, "gui");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.companionBridge = companionBridge;
        this.keyItemSize = new NamespacedKey(plugin, "board_item_size");
        this.keyItemInstrument = new NamespacedKey(plugin, "board_item_instrument");
        this.keyEntityBoardId = new NamespacedKey(plugin, "board_entity_id");
        this.keyEntityTile = new NamespacedKey(plugin, "board_entity_tile");
        this.keyMapMarker = new NamespacedKey(plugin, "board_map_marker");
        this.keyTraderEquipment =
                Objects.requireNonNull(NamespacedKey.fromString("fugu:trader_equipment"));
    }

    public void start() {
        stopped = false;
        storeLoadedSuccessfully = false;
        loadGeneration = 0L;
        renderExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "fugu-market-board-render");
            t.setDaemon(true);
            return t;
        });
        broker.addNewsListener(this);
        broker.addChangeListener(changeListener);
        loadBoardsFromStore();
        heartbeatTask = plugin.getServer()
                .getScheduler()
                .runTaskTimer(plugin, this::onHeartbeat, 20L, HEARTBEAT_PERIOD_TICKS);
    }

    public void stop() {
        stopped = true;
        if (heartbeatTask != null) {
            heartbeatTask.cancel();
            heartbeatTask = null;
        }
        broker.removeNewsListener(this);
        broker.removeChangeListener(changeListener);
        if (renderExecutor != null) {
            renderExecutor.shutdownNow();
            try {
                if (!renderExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
                    plugin.getLogger().warning("market board render executor did not terminate within 3s");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            renderExecutor = null;
        }
        for (BoardRuntime rt : boardsById.values()) {
            detachRenderers(rt);
        }
        boardsById.clear();
        boardIdByEntity.clear();
        boardIdByAirPos.clear();
        boardIdsByBackingPos.clear();
        candleCache.clear();
        newsCache = null;
        interactThrottleMs.clear();
        equipmentQuotesById.clear();
        commandViewEpochs.clear();
    }

    @Override
    public void onNewsPublished(MarketNews.Entry entry) {
        markAllDirty();
    }

    /** Marks every mounted board dirty so nearby viewers see updated data promptly. */
    public void markAllDirty() {
        candleCache.clear();
        newsCache = null;
        if (stopped || !plugin.isEnabled()) {
            return;
        }
        if (!Bukkit.isPrimaryThread()) {
            try {
                plugin.getServer().getScheduler().runTask(plugin, this::markAllDirty);
            } catch (IllegalPluginAccessException ignored) {
            }
            return;
        }
        for (BoardRuntime rt : boardsById.values()) {
            rt.dirty.set(true);
            if (hasNearbyViewer(rt)) {
                scheduleRender(rt, false);
            }
        }
    }

    /** Forces immediate re-render and push for every mounted board (admin command). */
    public int refreshAllNow() {
        int count = 0;
        for (BoardRuntime rt : boardsById.values()) {
            rt.dirty.set(true);
            scheduleRender(rt, true);
            count++;
        }
        return count;
    }

    public int boardCount() {
        return boardsById.size();
    }

    public List<BoardRecord> listBoards() {
        List<BoardRecord> out = new ArrayList<>(boardsById.size());
        for (BoardRuntime rt : boardsById.values()) {
            out.add(rt.record);
        }
        return out;
    }

    public List<BoardRecord> listBoardsForOwner(UUID owner) {
        if (owner == null) {
            return List.of();
        }
        List<BoardRecord> out = new ArrayList<>();
        for (BoardRuntime rt : boardsById.values()) {
            if (owner.equals(rt.record.owner())) {
                out.add(rt.record);
            }
        }
        return out;
    }

    public int countBoardsOwnedBy(UUID owner) {
        int count = 0;
        for (BoardRuntime rt : boardsById.values()) {
            if (owner.equals(rt.record.owner())) {
                count++;
            }
        }
        return count;
    }

    // ======================== Board Item Creation & Purchase ========================

    public ItemStack createBoardItem(MarketBoardSize size, String instrumentId) {
        Objects.requireNonNull(size, "size");
        String normInst = normalizeOptionalInstrument(instrumentId);
        ItemStack stack = new ItemStack(Material.GLOW_ITEM_FRAME, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text("マーケット株価ボード [" + size.displayName() + "]", NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false));
            MarketCatalog.Def def = normInst.isEmpty() ? null : MarketCatalog.find(normInst);
            String instLabel =
                    def == null ? "自動巡回（全11銘柄）" : def.name() + " (" + def.id() + ")";
            List<Component> lore = List.of(
                    loreLine("サイズ: " + size.width() + "×" + size.height() + "（" + size.pixelWidth() + "×" + size.pixelHeight() + "px）", NamedTextColor.GRAY),
                    loreLine("表示銘柄: " + instLabel, NamedTextColor.YELLOW),
                    loreLine("設置: 平らな壁の左下ブロック側面を右クリック", NamedTextColor.WHITE),
                    loreLine("操作: 右クリックで取引 / Shift+右クリックで銘柄切替", NamedTextColor.GRAY),
                    loreLine("撤去: 所有者またはOPが Shift+左クリックで回収", NamedTextColor.GRAY));
            meta.lore(lore);
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(keyItemSize, PersistentDataType.STRING, size.token());
            pdc.set(keyItemInstrument, PersistentDataType.STRING, normInst);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public boolean isBoardItem(ItemStack item) {
        return readBoardItemSpec(item) != null;
    }

    public BoardItemSpec readBoardItemSpec(ItemStack item) {
        if (item == null || item.getType() != Material.GLOW_ITEM_FRAME || !item.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return null;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        String sizeRaw = pdc.get(keyItemSize, PersistentDataType.STRING);
        MarketBoardSize size = MarketBoardSize.parse(sizeRaw);
        if (size == null) {
            return null;
        }
        String inst = pdc.getOrDefault(keyItemInstrument, PersistentDataType.STRING, "");
        return new BoardItemSpec(size, normalizeOptionalInstrument(inst));
    }

    /**
     * Creates the equipment-order board item: the legacy board item plus the shared {@code
     * fugu:trader_equipment} stable-key marker the Core payload verifier requires. Placement and
     * removal return items keep using {@link #createBoardItem} (identity PDC only).
     */
    public ItemStack createEquipmentBoardItem(
            MarketBoardSize size, String instrumentId, String stableKey) {
        ItemStack stack = createBoardItem(size, instrumentId);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.getPersistentDataContainer()
                    .set(keyTraderEquipment, PersistentDataType.STRING, stableKey);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    // ======================== Equipment purchase (B-238 common quote/order) ========================
    //
    // The legacy direct sink charge, its in-memory unresolved purchase /
    // refund maps and the automatic-refund path were removed in B-238: board purchases now go
    // through the durable two-step TraderEquipmentService quote -> commit flow and delivery is
    // FuguCore mail (/fugu claim) only. MarketEconomy itself is unchanged and stays for stock/FX.

    /** Cached durable-quote snapshot used to bind the command confirm step. */
    public record EquipmentQuoteInfo(
            String quoteId,
            String playerUuid,
            String stableKey,
            String optionArg,
            long priceMinor,
            long catalogGeneration,
            long providerRegEpoch,
            long viewEpoch,
            long connectionEpoch,
            long expiresAtMs) {
        public boolean isExpiredAt(long nowMs) {
            return expiresAtMs > 0L && nowMs >= expiresAtMs;
        }
    }

    public EquipmentQuoteInfo cachedQuote(String quoteId) {
        if (quoteId == null || quoteId.isBlank()) {
            return null;
        }
        EquipmentQuoteInfo info = equipmentQuotesById.get(quoteId);
        if (info == null || info.isExpiredAt(System.currentTimeMillis())) {
            if (info != null) {
                equipmentQuotesById.remove(quoteId, info);
            }
            return null;
        }
        return info;
    }

    /** Drops every cached equipment quote of the player (board instrument switch discards stale quotes). */
    public void evictCachedQuotesFor(UUID playerId) {
        if (playerId == null) {
            return;
        }
        String owner = playerId.toString();
        equipmentQuotesById.values().removeIf(info -> owner.equals(info.playerUuid()));
    }

    public EquipmentQuoteInfo cachedQuoteFor(UUID playerId, MarketBoardSize size, String optionArg) {
        if (playerId == null || size == null) {
            return null;
        }
        String stableKey = MarketEquipmentProvider.stableKeyFor(size);
        String option = optionArg == null ? "" : optionArg;
        long now = System.currentTimeMillis();
        EquipmentQuoteInfo best = null;
        for (EquipmentQuoteInfo info : equipmentQuotesById.values()) {
            if (info.isExpiredAt(now)) {
                continue;
            }
            if (!playerId.toString().equals(info.playerUuid())
                    || !stableKey.equals(info.stableKey())
                    || !option.equals(info.optionArg())) {
                continue;
            }
            if (best == null || info.expiresAtMs() > best.expiresAtMs()) {
                best = info;
            }
        }
        return best;
    }

    /** Step 1 for {@code /kabu board buy}: issues a durable quote and tells the player how to confirm. */
    public void requestBoardQuoteFromCommand(Player player, MarketBoardSize size, String rawInstrument) {
        if (player == null || size == null) {
            return;
        }
        long viewEpoch =
                commandViewEpochs.computeIfAbsent(player.getUniqueId(), k -> new AtomicLong(0L))
                        .incrementAndGet();
        requestBoardQuote(
                player,
                size,
                rawInstrument,
                "command",
                viewEpoch,
                info ->
                        player.sendMessage(
                                "株価ボード ["
                                        + size.displayName()
                                        + "] の見積を発行しました: "
                                        + MarketMath.formatMinor(info.priceMinor())
                                        + "（見積ID: "
                                        + info.quoteId()
                                        + "）\n購入を確定するには /kabu board buy "
                                        + size.token()
                                        + (info.optionArg().isEmpty() ? "" : " " + info.optionArg())
                                        + " confirm "
                                        + info.quoteId()
                                        + " を実行してください（60秒有効）。決済確定後は /fugu claim で受け取ります。"),
                error -> player.sendMessage(error));
    }

    /**
     * Step 2 for {@code /kabu board buy ... confirm <quoteId>}: commits the cached quote. The
     * size parsed from the command must match the quote's {@code stableKey}; a quote issued for
     * a different size is never committed under the specified size.
     */
    public void confirmBoardQuoteFromCommand(
            Player player, MarketBoardSize size, String quoteId, String rawInstrument) {
        if (player == null || quoteId == null || quoteId.isBlank()) {
            if (player != null) {
                player.sendMessage(
                        "使い方: /kabu board buy <1x1|2x2|4x4|6x2|2x6> [銘柄|auto] confirm <見積ID>");
            }
            return;
        }
        EquipmentQuoteInfo info = cachedQuote(quoteId);
        if (info == null) {
            player.sendMessage(
                    "見積が見つかりません（期限切れの可能性があります）。再度 /kabu board buy <サイズ> [銘柄] で見積を取得してください");
            return;
        }
        if (!player.getUniqueId().toString().equals(info.playerUuid())) {
            player.sendMessage("この見積はあなたのものではありません");
            return;
        }
        if (size == null || !MarketEquipmentProvider.stableKeyFor(size).equals(info.stableKey())) {
            player.sendMessage("PRICE_OR_GENERATION_MISMATCH: サイズが見積時と異なります");
            return;
        }
        if (rawInstrument != null && !rawInstrument.isBlank()) {
            var normalized = MarketEquipmentProvider.normalizeOptionArg(rawInstrument);
            if (normalized.isEmpty()) {
                player.sendMessage("OPTION_ARG_MISMATCH: 銘柄が見積時と異なります");
                return;
            }
            if (!normalized.get().equals(info.optionArg())) {
                player.sendMessage("OPTION_ARG_MISMATCH: 銘柄が見積時と異なります");
                return;
            }
        }
        confirmBoardQuote(
                player,
                info.quoteId(),
                info.quoteId(),
                info.optionArg(),
                "command",
                info.priceMinor(),
                info.catalogGeneration(),
                info.viewEpoch(),
                result -> player.sendMessage(purchaseResultMessage(result)));
    }

    /**
     * Issues a durable equipment quote for one board size/instrument. Pre-checks (boards enabled,
     * permissions, instrument validity, inventory space) fail before any service call; the
     * coordinator re-checks unlock/eligibility/price and persists the quote.
     */
    public void requestBoardQuote(
            Player player,
            MarketBoardSize size,
            String rawInstrument,
            String surfaceId,
            long viewEpoch,
            Consumer<EquipmentQuoteInfo> onQuote,
            Consumer<String> onError) {
        Objects.requireNonNull(onQuote, "onQuote");
        Objects.requireNonNull(onError, "onError");
        if (player == null || size == null) {
            onError.accept("SERVER_CONTRACT_UNSUPPORTED: 対象の株価ボードを指定してください");
            return;
        }
        if (!settings.boardEnabled()) {
            onError.accept("PURCHASES_DISABLED: いまは株価ボードを購入できません");
            return;
        }
        if (!player.hasPermission("fugu.market.use") || !player.hasPermission("fugu.villager.buy")) {
            onError.accept("PURCHASES_DISABLED: 購入権限がありません (fugu.market.use / fugu.villager.buy)");
            return;
        }
        var normalized = MarketEquipmentProvider.normalizeOptionArg(rawInstrument);
        if (normalized.isEmpty()) {
            onError.accept("OPTION_ARG_MISMATCH: 指定できる銘柄は MarketCatalog の銘柄IDか auto です");
            return;
        }
        String optionArg = normalized.get();
        if (player.getInventory().firstEmpty() == -1) {
            onError.accept("インベントリに空きがありません（1枠以上空けてから購入してください）");
            return;
        }
        TraderEquipmentService service = equipmentService();
        if (service == null) {
            onError.accept("SERVER_CONTRACT_UNSUPPORTED: 共通購入サービスが利用できません");
            return;
        }
        Optional<ControlContext> ctx = activeControlContext();
        if (ctx.isEmpty()) {
            onError.accept("PURCHASES_DISABLED: Core制御情報が取得できません");
            return;
        }
        OptionalLong epoch = currentConnectionEpoch(player.getUniqueId());
        if (epoch.isEmpty()) {
            onError.accept("PRICE_OR_GENERATION_MISMATCH: 接続情報が取得できません");
            return;
        }
        String stableKey = MarketEquipmentProvider.stableKeyFor(size);
        CompletableFuture<TraderEquipmentService.EquipmentQuoteResult> future;
        try {
            future =
                    service.createEquipmentQuoteAsync(
                            new TraderEquipmentService.EquipmentQuoteRequest(
                                    player.getUniqueId(),
                                    MarketEquipmentProvider.PROVIDER_ID,
                                    stableKey,
                                    optionArg,
                                    surfaceId == null || surfaceId.isBlank() ? "market" : surfaceId,
                                    epoch.getAsLong(),
                                    viewEpoch,
                                    ctx.get()));
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("market board quote issuance failed: " + ex.getMessage());
            onError.accept("SERVER_CONTRACT_UNSUPPORTED: 見積発行に失敗しました");
            return;
        }
        if (future == null) {
            onError.accept("SERVER_CONTRACT_UNSUPPORTED: 見積発行に失敗しました");
            return;
        }
        future.whenComplete(
                (result, err) ->
                        runOnMain(
                                () -> {
                                    if (stopped || !plugin.isEnabled()) {
                                        return;
                                    }
                                    if (err != null || result == null) {
                                        plugin.getLogger()
                                                .warning(
                                                        "market board quote failed: "
                                                                + (err == null ? "null result" : err.getMessage()));
                                        onError.accept("SERVER_CONTRACT_UNSUPPORTED: 見積発行に失敗しました");
                                        return;
                                    }
                                    if (!result.ok()) {
                                        onError.accept(quoteRejectMessage(result.rejectReasonOrNull()));
                                        return;
                                    }
                                    if (result.quoteIdOrNull() == null
                                            || result.quoteIdOrNull().isBlank()) {
                                        onError.accept("SERVER_CONTRACT_UNSUPPORTED: 見積発行に失敗しました");
                                        return;
                                    }
                                    EquipmentQuoteInfo info =
                                            new EquipmentQuoteInfo(
                                                    result.quoteIdOrNull(),
                                                    player.getUniqueId().toString(),
                                                    stableKey,
                                                    optionArg,
                                                    result.priceMinor(),
                                                    result.catalogGeneration(),
                                                    result.providerRegEpoch(),
                                                    result.viewEpoch(),
                                                    epoch.getAsLong(),
                                                    parseExpiresAtMs(result.expiresAtUtcOrNull()));
                                    equipmentQuotesById.put(info.quoteId(), info);
                                    if (player.isOnline()) {
                                        onQuote.accept(info);
                                    }
                                }));
    }

    /** Commits a previously issued quote through the common equipment order service. */
    public void confirmBoardQuote(
            Player player,
            String quoteId,
            String orderOpId,
            String optionArg,
            String surfaceId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch,
            Consumer<TraderEquipmentService.EquipmentPurchaseResult> onDone) {
        Objects.requireNonNull(onDone, "onDone");
        if (quoteId == null || quoteId.isBlank()) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED,
                            "QUOTE_REQUIRED_OR_EXPIRED"));
            return;
        }
        if (orderOpId == null || orderOpId.isBlank()) {
            // No quoteId substitution: a strict purchase must carry its own order operation id.
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.CONTRACT_VERSION_MISMATCH,
                            "CONTRACT_VERSION_MISMATCH"));
            return;
        }
        if (player == null
                || !player.hasPermission("fugu.market.use")
                || !player.hasPermission("fugu.villager.buy")) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.PURCHASES_DISABLED, "PURCHASES_DISABLED"));
            return;
        }
        var normalized = MarketEquipmentProvider.normalizeOptionArg(optionArg);
        if (normalized.isEmpty()) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.OPTION_ARG_MISMATCH, "OPTION_ARG_MISMATCH"));
            return;
        }
        if (player.getInventory().firstEmpty() == -1) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT, "NO_INVENTORY_SPACE"));
            return;
        }
        TraderEquipmentService service = equipmentService();
        if (service == null) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED,
                            "SERVER_CONTRACT_UNSUPPORTED"));
            return;
        }
        Optional<ControlContext> ctx = activeControlContext();
        if (ctx.isEmpty()) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.PURCHASES_DISABLED, "PURCHASES_DISABLED"));
            return;
        }
        OptionalLong epoch = currentConnectionEpoch(player.getUniqueId());
        if (epoch.isEmpty()) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH,
                            "PRICE_OR_GENERATION_MISMATCH"));
            return;
        }
        String stableOrderOpId = orderOpId.trim();
        CompletableFuture<TraderEquipmentService.EquipmentPurchaseResult> future;
        try {
            future =
                    service.commitEquipmentPurchaseAsync(
                            new TraderEquipmentService.EquipmentPurchaseRequest(
                                    player.getUniqueId(),
                                    quoteId.trim(),
                                    stableOrderOpId,
                                    normalized.get(),
                                    surfaceId == null || surfaceId.isBlank() ? "market" : surfaceId,
                                    expectedPriceMinor,
                                    catalogGeneration,
                                    viewEpoch,
                                    epoch.getAsLong(),
                                    ctx.get()));
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("market board purchase commit failed: " + ex.getMessage());
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING"));
            return;
        }
        if (future == null) {
            onDone.accept(
                    TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING"));
            return;
        }
        future.whenComplete(
                (result, err) ->
                        runOnMain(
                                () -> {
                                    if (err != null || result == null) {
                                        plugin.getLogger()
                                                .warning(
                                                        "market board purchase outcome unknown: "
                                                                + (err == null ? "null result" : err.getMessage()));
                                        onDone.accept(
                                                TraderEquipmentService.EquipmentPurchaseResult.rejected(
                                                        EquipmentRejectReason.EXISTING_ORDER_CONFLICT,
                                                        "RECONCILING"));
                                        return;
                                    }
                                    onDone.accept(result);
                                }));
    }

    static String quoteRejectMessage(EquipmentRejectReason reason) {
        if (reason == null) {
            return "SERVER_CONTRACT_UNSUPPORTED: 見積を発行できませんでした";
        }
        String detail =
                switch (reason) {
                    case TRADER_LOCKED -> "建築士トビが未解放です（対面で解放してください）";
                    case PURCHASES_DISABLED -> "現在購入できません";
                    case OPTION_ARG_MISMATCH -> "銘柄の指定が不正です";
                    case INELIGIBLE_OWNERSHIP_LIMIT -> "購入条件を満たしていません";
                    case INSUFFICIENT_FUNDS -> "残高が不足しています";
                    case QUOTE_REQUIRED_OR_EXPIRED -> "見積が期限切れです。再度見積を取得してください";
                    case PRICE_OR_GENERATION_MISMATCH -> "価格・世代情報が一致しません。再度見積を取得してください";
                    case EXISTING_ORDER_CONFLICT -> "既存の注文と競合しています";
                    default -> "購入できません";
                };
        return reason.name() + ": " + detail;
    }

    static String purchaseResultMessage(TraderEquipmentService.EquipmentPurchaseResult result) {
        if (result == null) {
            return "SERVER_CONTRACT_UNSUPPORTED: 購入結果を確認できませんでした";
        }
        if (result.ok()) {
            return "株価ボードの決済が確定しました（注文ID: "
                    + result.orderIdOrNull()
                    + " / 郵便ID: "
                    + result.entitlementIdOrNull()
                    + "）。/fugu claim で受け取ってください";
        }
        return quoteRejectMessage(result.rejectReasonOrNull())
                + (result.outcomeCode() == null ? "" : " [" + result.outcomeCode() + "]");
    }

    private TraderEquipmentService equipmentService() {
        try {
            RegisteredServiceProvider<TraderEquipmentService> rsp =
                    Bukkit.getServicesManager().getRegistration(TraderEquipmentService.class);
            return rsp == null ? null : rsp.getProvider();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private Optional<ControlContext> activeControlContext() {
        try {
            RegisteredServiceProvider<ControlPlaneService> rsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (rsp == null || rsp.getProvider() == null) {
                return Optional.empty();
            }
            ControlPlaneService.StatusResult status = rsp.getProvider().status();
            if (status == null
                    || status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext() == null
                    || status.adoptedContext().isEmpty()) {
                return Optional.empty();
            }
            return status.adoptedContext();
        } catch (RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private OptionalLong currentConnectionEpoch(UUID playerId) {
        try {
            RegisteredServiceProvider<OperationAuthorizationService> rsp =
                    Bukkit.getServicesManager().getRegistration(OperationAuthorizationService.class);
            if (rsp == null || rsp.getProvider() == null || playerId == null) {
                return OptionalLong.empty();
            }
            OptionalLong epoch = rsp.getProvider().currentConnectionEpoch(playerId);
            return epoch == null ? OptionalLong.empty() : epoch;
        } catch (RuntimeException | LinkageError ex) {
            return OptionalLong.empty();
        }
    }

    private void runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, task);
        } catch (RuntimeException ex) {
            if (plugin.isEnabled()) {
                task.run();
            }
        }
    }

    private static long parseExpiresAtMs(String expiresAtUtcOrNull) {
        if (expiresAtUtcOrNull == null || expiresAtUtcOrNull.isBlank()) {
            return System.currentTimeMillis() + 60_000L;
        }
        try {
            return java.time.Instant.parse(expiresAtUtcOrNull).toEpochMilli();
        } catch (RuntimeException ex) {
            return System.currentTimeMillis() + 60_000L;
        }
    }

    public void giveBoard(CommandSender sender, Player target, MarketBoardSize size, String rawInstrument) {
        String instId;
        if (rawInstrument == null || rawInstrument.isBlank() || "auto".equalsIgnoreCase(rawInstrument.trim())) {
            instId = "";
        } else {
            MarketCatalog.Def def = MarketCatalog.find(rawInstrument);
            if (def == null) {
                sender.sendMessage(MarketTexts.refuse(MarketBook.Refuse.UNKNOWN));
                return;
            }
            instId = def.id();
        }
        ItemStack item = createBoardItem(size, instId);
        boolean dropped = giveOrDrop(target, item);
        String instNote = instId.isEmpty() ? "自動巡回" : instId;
        sender.sendMessage(
                target.getName()
                        + " に株価ボード ["
                        + size.token()
                        + " / "
                        + instNote
                        + "] を付与しました"
                        + (dropped ? "（足元ドロップ）" : ""));
        if (!sender.equals(target)) {
            target.sendMessage("管理者から株価ボード [" + size.displayName() + "] を受け取りました");
        }
    }

    // ======================== Command Operations ========================

    public boolean updateBoardSetting(
            Player player, String targetRef, String option, boolean allowAdminOverride) {
        BoardRuntime runtime = resolveTargetBoard(player, targetRef, allowAdminOverride);
        if (runtime == null) {
            return false;
        }
        BoardRecord cur = runtime.record;
        String tok = option == null ? "" : option.trim();
        String newInst = cur.instrument();
        String newTf = cur.timeframe();
        String newStyle = cur.chartStyle();
        boolean newAuto = cur.autoCycle();
        String desc;

        if ("auto".equalsIgnoreCase(tok)) {
            newInst = "";
            newAuto = true;
            desc = "自動巡回（全11銘柄）";
        } else if ("10m".equalsIgnoreCase(tok) || "1h".equalsIgnoreCase(tok) || "1d".equalsIgnoreCase(tok)) {
            newTf = tok.toLowerCase(Locale.ROOT);
            desc = "時間軸 " + newTf;
        } else if ("candle".equalsIgnoreCase(tok) || "line".equalsIgnoreCase(tok)) {
            newStyle = tok.toLowerCase(Locale.ROOT);
            desc = "チャート形式 " + ("line".equals(newStyle) ? "ライン" : "ローソク足");
        } else {
            MarketCatalog.Def def = MarketCatalog.find(tok);
            if (def == null) {
                player.sendMessage("指定できる設定: <銘柄名|auto|10m|1h|1d|candle|line>");
                return false;
            }
            newInst = def.id();
            newAuto = false;
            desc = def.name() + " (" + def.id() + ")";
        }

        long now = System.currentTimeMillis();
        BoardRecord updated = cur.withDisplay(newInst, newTf, newStyle, newAuto, now);
        try {
            broker.store().upsertBoard(updated);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "failed to update market board " + cur.id(), ex);
            player.sendMessage(MarketTexts.economy());
            return false;
        }
        runtime.record = updated;
        if (!newAuto && !newInst.isBlank()) {
            runtime.cycleIndex = BoardRuntime.initialCycleIndex(newInst);
        }
        runtime.lastCycleAtMs = now;
        runtime.dirty.set(true);
        scheduleRender(runtime, true);
        player.sendMessage("株価ボード [" + updated.shortId() + "] の表示を " + desc + " に変更しました");
        return true;
    }

    public boolean removeBoardCommand(CommandSender sender, String targetRef, boolean adminOverride) {
        BoardRuntime runtime;
        if (sender instanceof Player player) {
            runtime = resolveTargetBoard(player, targetRef, adminOverride);
        } else {
            runtime = findBoardByIdPrefix(targetRef);
            if (runtime == null) {
                sender.sendMessage("対象の株価ボードが見つかりません");
            }
        }
        if (runtime == null) {
            return false;
        }
        Player receiver = sender instanceof Player p ? p : null;
        boolean returnItem = receiver != null;
        BoardRecord removed = runtime.record;
        if (!removeBoard(removed.id(), receiver, returnItem)) {
            sender.sendMessage("対象の株価ボードが見つかりません");
            return false;
        }
        sender.sendMessage(
                "株価ボード ["
                        + removed.shortId()
                        + " / "
                        + removed.size().token()
                        + "] を撤去しました"
                        + (returnItem ? "（アイテムを回収しました）" : ""));
        return true;
    }

    private BoardRuntime resolveTargetBoard(Player player, String targetRef, boolean adminOverride) {
        BoardRuntime runtime;
        if (targetRef == null || targetRef.isBlank() || "near".equalsIgnoreCase(targetRef.trim())) {
            runtime = findNearestBoard(player, adminOverride);
            if (runtime == null) {
                player.sendMessage("近くに操作できる株価ボードがありません（14ブロック以内、または /kabu board list でID指定）");
                return null;
            }
        } else {
            runtime = findBoardByIdPrefix(targetRef);
            if (runtime == null) {
                player.sendMessage("指定したIDの株価ボードが見つかりません");
                return null;
            }
        }
        if (!adminOverride && !player.getUniqueId().equals(runtime.record.owner())) {
            player.sendMessage("この株価ボードは所有者または管理者のみ操作できます");
            return null;
        }
        return runtime;
    }

    private BoardRuntime findBoardByIdPrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return null;
        }
        String norm = prefix.trim().toLowerCase(Locale.ROOT);
        BoardRuntime exact = boardsById.get(prefix.trim());
        if (exact != null) {
            return exact;
        }
        for (BoardRuntime rt : boardsById.values()) {
            if (rt.record.id().toLowerCase(Locale.ROOT).startsWith(norm)) {
                return rt;
            }
        }
        return null;
    }

    private BoardRuntime findNearestBoard(Player player, boolean adminOverride) {
        Location loc = player.getLocation();
        String worldName = loc.getWorld() == null ? "" : loc.getWorld().getName();
        BoardRuntime best = null;
        double bestDistSq = NEAR_COMMAND_RADIUS_SQ;
        for (BoardRuntime rt : boardsById.values()) {
            if (!worldName.equals(rt.record.world())) {
                continue;
            }
            if (!adminOverride && !player.getUniqueId().equals(rt.record.owner())) {
                continue;
            }
            double d2 = MarketBoardGeometry.distanceSquaredToBoard(rt.record, loc.getX(), loc.getY(), loc.getZ());
            if (d2 <= bestDistSq) {
                bestDistSq = d2;
                best = rt;
            }
        }
        return best;
    }

    // ======================== Placement & Removal ========================

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent event) {
        if (isBoardItem(event.getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) {
            return;
        }
        ItemStack item = event.getItem();
        BoardItemSpec spec = readBoardItemSpec(item);
        if (spec == null) {
            return;
        }
        // Always cancel vanilla GlowItemFrame placement for board items.
        event.setCancelled(true);
        Player player = event.getPlayer();
        if (isThrottled(player.getUniqueId())) {
            return;
        }
        if (!settings.boardEnabled()) {
            player.sendMessage("いまは株価ボードを設置できません");
            return;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return;
        }
        Facing facing = toFacing(event.getBlockFace());
        if (facing == null) {
            player.sendMessage("垂直な壁の側面（北・南・東・西）の左下ブロックを右クリックしてください");
            return;
        }
        Block clicked = event.getClickedBlock();
        World world = clicked.getWorld();
        if (MarketBoardGeometry.isDisallowedWorld(world.getName())) {
            player.sendMessage("このワールドには株価ボードを設置できません");
            return;
        }
        boolean isAdmin = player.hasPermission("fugu.market.admin");
        int maxBoards = settings.boardMaxPerPlayer();
        if (!isAdmin && countBoardsOwnedBy(player.getUniqueId()) >= maxBoards) {
            player.sendMessage("株価ボードの設置上限（" + maxBoards + "枚）に達しています。不要なボードを撤去してください");
            return;
        }

        BlockPos origin = new BlockPos(clicked.getX(), clicked.getY(), clicked.getZ());
        List<TilePlacement> tiles = MarketBoardGeometry.computeTiles(origin, facing, spec.size());
        String validationError = validateWallSpace(world, tiles);
        if (validationError != null) {
            player.sendMessage(validationError);
            return;
        }

        String boardId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        BlockFace bukkitFace = toBlockFace(facing);
        List<GlowItemFrame> spawned = new ArrayList<>(tiles.size());
        try {
            for (int i = 0; i < tiles.size(); i++) {
                TilePlacement tp = tiles.get(i);
                Location loc = new Location(world, tp.airPos().x(), tp.airPos().y(), tp.airPos().z());
                GlowItemFrame frame = spawnTileFrame(world, loc, bukkitFace, boardId, i, null);
                spawned.add(frame);
            }
        } catch (RuntimeException ex) {
            for (GlowItemFrame f : spawned) {
                if (f != null && f.isValid()) {
                    f.remove();
                }
            }
            player.sendMessage("この壁面には設置できません（石・木材など平らな固体ブロックの壁が必要です）");
            return;
        }

        // Allocate MapViews only after every tile frame spawned cleanly (avoids wasting map IDs on failure).
        List<MapView> views = new ArrayList<>(tiles.size());
        List<Integer> mapIds = new ArrayList<>(tiles.size());
        for (int i = 0; i < tiles.size(); i++) {
            MapView view = Bukkit.createMap(world);
            configureMapView(view);
            views.add(view);
            mapIds.add(view.getId());
        }

        boolean autoCycle = spec.instrument().isEmpty();
        BoardRecord record = new BoardRecord(
                boardId,
                player.getUniqueId(),
                world.getName(),
                origin.x(),
                origin.y(),
                origin.z(),
                facing,
                spec.size(),
                spec.instrument(),
                "10m",
                "candle",
                autoCycle,
                mapIds,
                now,
                now);
        try {
            broker.store().upsertBoard(record);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "failed to persist new market board", ex);
            for (GlowItemFrame f : spawned) {
                if (f != null && f.isValid()) {
                    f.remove();
                }
            }
            player.sendMessage(MarketTexts.economy());
            return;
        }
        for (int i = 0; i < spawned.size(); i++) {
            spawned.get(i).setItem(createMapItem(boardId, views.get(i)), false);
        }

        if (player.getGameMode() != GameMode.CREATIVE) {
            consumeOneFromHand(player, event.getHand());
        }

        BoardRuntime runtime = new BoardRuntime(record);
        for (int i = 0; i < views.size(); i++) {
            TileMapRenderer renderer = new TileMapRenderer(runtime, i);
            views.get(i).addRenderer(renderer);
            runtime.mapViews.add(views.get(i));
            runtime.renderers.add(renderer);
            runtime.entityByTile.put(i, spawned.get(i).getUniqueId());
        }
        registerRuntime(runtime);
        scheduleRender(runtime, true);
        player.sendMessage(
                "株価ボード ["
                        + record.size().displayName()
                        + " / ID:"
                        + record.shortId()
                        + "] を設置しました（右クリックで取引 / Shift+右クリックで銘柄切替 / Shift+左クリックで回収）");
    }

    /**
     * Atomically removes a mounted board, cleans up all tile frames and DB row, and optionally
     * returns a single board item to {@code actor}. Idempotent against duplicate break events.
     */
    public boolean removeBoard(String boardId, Player actor, boolean returnItem) {
        BoardRuntime existing = boardsById.get(boardId);
        if (existing == null) {
            return false;
        }
        try {
            broker.store().deleteBoard(boardId);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "failed to delete market board " + boardId, ex);
            if (actor != null && actor.isOnline()) {
                actor.sendMessage(MarketTexts.economy());
            }
            return false;
        }
        BoardRuntime runtime = boardsById.remove(boardId);
        if (runtime == null) {
            return false;
        }
        unregisterSpatialIndexes(runtime);
        detachRenderers(runtime);
        removeBoardEntities(runtime);
        if (returnItem && actor != null && actor.isOnline()) {
            String inst = runtime.record.autoCycle() ? "" : runtime.record.instrument();
            ItemStack item = createBoardItem(runtime.record.size(), inst);
            giveOrDrop(actor, item);
        }
        return true;
    }

    // ======================== Frame Interaction & Fail-Closed Protection ========================

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        BoardRuntime runtime = findRuntimeByEntity(event.getRightClicked());
        if (runtime == null) {
            if (removeIfOrphanBoardFrame(event.getRightClicked())) {
                event.setCancelled(true);
            }
            return;
        }
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (isThrottled(player.getUniqueId())) {
            return;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return;
        }
        if (player.isSneaking()) {
            boolean canEdit =
                    player.getUniqueId().equals(runtime.record.owner())
                            || player.hasPermission("fugu.market.admin");
            if (!canEdit) {
                player.sendMessage("所有者または管理者が表示銘柄を変更できます（通常右クリックで取引画面を開きます）");
                return;
            }
            cycleBoardInstrumentByUser(player, runtime);
            return;
        }
        String featuredId = runtime.effectiveFeaturedId();
        if (companionBridge != null && companionBridge.isCompanionCapable(player)) {
            companionBridge.openTerminal(player, "CHART", featuredId);
        } else {
            gui.openDetail(player, featuredId);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        BoardRuntime runtime = findRuntimeByEntity(event.getEntity());
        if (runtime == null) {
            if (removeIfOrphanBoardFrame(event.getEntity())) {
                event.setCancelled(true);
            }
            return;
        }
        event.setCancelled(true);
        if (event.getDamager() instanceof Player player) {
            handleBoardPunch(player, runtime);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntityDamage(EntityDamageEvent event) {
        if (findRuntimeByEntity(event.getEntity()) != null || removeIfOrphanBoardFrame(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onHangingBreakByEntity(HangingBreakByEntityEvent event) {
        BoardRuntime runtime = findRuntimeByEntity(event.getEntity());
        if (runtime == null) {
            if (removeIfOrphanBoardFrame(event.getEntity())) {
                event.setCancelled(true);
            }
            return;
        }
        event.setCancelled(true);
        if (event.getRemover() instanceof Player player) {
            handleBoardPunch(player, runtime);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onHangingBreak(HangingBreakEvent event) {
        if (findRuntimeByEntity(event.getEntity()) != null || removeIfOrphanBoardFrame(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block b = event.getBlock();
        PosKey key = new PosKey(b.getWorld().getName(), b.getX(), b.getY(), b.getZ());
        if (boardIdsByBackingPos.containsKey(key) || boardIdByAirPos.containsKey(key)) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("株価ボードが設置された壁は破壊できません（先にボードを Shift+左クリック で回収してください）");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Block b = event.getBlockPlaced();
        PosKey key = new PosKey(b.getWorld().getName(), b.getX(), b.getY(), b.getZ());
        if (boardIdByAirPos.containsKey(key)) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("株価ボードの設置面にはブロックを置けません");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockMultiPlace(BlockMultiPlaceEvent event) {
        for (BlockState state : event.getReplacedBlockStates()) {
            Block b = state.getBlock();
            PosKey key = new PosKey(b.getWorld().getName(), b.getX(), b.getY(), b.getZ());
            if (boardIdByAirPos.containsKey(key)) {
                event.setCancelled(true);
                event.getPlayer().sendMessage("株価ボードの設置面にはブロックを置けません");
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        filterExplosionBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        filterExplosionBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        BlockFace dir = event.getDirection();
        if (isProtectedBlock(event.getBlock().getRelative(dir))
                || pistonTouchesProtected(event.getBlocks(), dir)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (pistonTouchesProtected(event.getBlocks(), event.getDirection())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        Block b = event.getBlock();
        if (isProtectedBlock(b)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        Block b = event.getBlock();
        if (isProtectedBlock(b)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldLoad(WorldLoadEvent event) {
        if (stopped || !plugin.isEnabled()) {
            return;
        }
        loadBoardsForWorld(event.getWorld());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (stopped || !plugin.isEnabled()) {
            return;
        }
        Chunk chunk = event.getChunk();
        String worldName = chunk.getWorld().getName();
        // Clean up any stale entity frames whose board was deleted while unloaded.
        // Only sweep orphans when initial DB load succeeded (prevents wiping valid frames on DB boot error).
        if (storeLoadedSuccessfully) {
            for (Entity entity : event.getEntities()) {
                if (entity instanceof GlowItemFrame frame) {
                    String taggedId = frame.getPersistentDataContainer().get(keyEntityBoardId, PersistentDataType.STRING);
                    if (taggedId != null && !boardsById.containsKey(taggedId)) {
                        boardIdByEntity.remove(frame.getUniqueId());
                        frame.remove();
                    }
                }
            }
        }
        List<Entity> loadedEntities = event.getEntities();
        for (BoardRuntime rt : boardsById.values()) {
            if (!worldName.equals(rt.record.world())) {
                continue;
            }
            if (boardIntersectsChunk(rt, chunk.getX(), chunk.getZ())) {
                reconcileEntitiesForChunk(rt, chunk.getWorld(), chunk.getX(), chunk.getZ(), loadedEntities);
            }
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        interactThrottleMs.remove(id);
        for (BoardRuntime rt : boardsById.values()) {
            rt.sentVersionByPlayer.remove(id);
            for (TileMapRenderer renderer : rt.renderers) {
                renderer.clearPlayer(id);
            }
        }
    }

    private void handleBoardPunch(Player player, BoardRuntime runtime) {
        if (isThrottled(player.getUniqueId())) {
            return;
        }
        if (!player.isSneaking()) {
            player.sendMessage("株価ボードを回収するには Shift+左クリック してください");
            return;
        }
        boolean canRemove =
                player.getUniqueId().equals(runtime.record.owner())
                        || player.hasPermission("fugu.market.admin");
        if (!canRemove) {
            player.sendMessage("この株価ボードは所有者または管理者のみ回収できます");
            return;
        }
        MarketBoardSize size = runtime.record.size();
        if (removeBoard(runtime.record.id(), player, true)) {
            player.sendMessage("株価ボード [" + size.displayName() + "] を回収しました");
        }
    }

    private void cycleBoardInstrumentByUser(Player player, BoardRuntime runtime) {
        List<MarketCatalog.Def> all = MarketCatalog.ALL;
        if (all.isEmpty()) {
            return;
        }
        BoardRecord cur = runtime.record;
        String nextInst;
        boolean nextAuto;
        String label;
        if (cur.autoCycle()) {
            MarketCatalog.Def first = all.get(0);
            nextInst = first.id();
            nextAuto = false;
            label = first.name() + " (" + first.id() + ")";
        } else {
            int idx = -1;
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).id().equalsIgnoreCase(cur.instrument())) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0 || idx + 1 >= all.size()) {
                nextInst = "";
                nextAuto = true;
                label = "自動巡回（全" + all.size() + "銘柄）";
            } else {
                MarketCatalog.Def next = all.get(idx + 1);
                nextInst = next.id();
                nextAuto = false;
                label = next.name() + " (" + next.id() + ")";
            }
        }
        long now = System.currentTimeMillis();
        BoardRecord updated = cur.withDisplay(nextInst, cur.timeframe(), cur.chartStyle(), nextAuto, now);
        try {
            broker.store().upsertBoard(updated);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "failed to persist board cycle", ex);
            player.sendMessage(MarketTexts.economy());
            return;
        }
        runtime.record = updated;
        if (!nextAuto) {
            runtime.cycleIndex = BoardRuntime.initialCycleIndex(nextInst);
        }
        runtime.lastCycleAtMs = now;
        runtime.dirty.set(true);
        scheduleRender(runtime, true);
        ActionBarOutbox.show("FuguMarket", player, Component.text("株価ボード表示: " + label, NamedTextColor.GOLD));
    }

    // ======================== Heartbeat & Async Rendering ========================

    private void onHeartbeat() {
        if (stopped || !plugin.isEnabled()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (boardsById.isEmpty()) {
            return;
        }
        long cycleIntervalMs = settings.boardCycleSeconds() * 1000L;
        for (BoardRuntime rt : boardsById.values()) {
            List<Player> viewers = nearbyViewers(rt);
            if (viewers.isEmpty()) {
                continue;
            }
            if (rt.record.autoCycle() && now - rt.lastCycleAtMs >= cycleIntervalMs) {
                rt.cycleIndex = (rt.cycleIndex + 1) % Math.max(1, MarketCatalog.ALL.size());
                rt.lastCycleAtMs = now;
                rt.dirty.set(true);
            }
            if (rt.dirty.get() || rt.renderVersion.get() == 0L) {
                scheduleRender(rt, false);
            } else {
                long currentVer = rt.renderVersion.get();
                for (Player viewer : viewers) {
                    Long sent = rt.sentVersionByPlayer.get(viewer.getUniqueId());
                    if (sent == null || sent != currentVer) {
                        pushMapsToPlayer(rt, viewer, currentVer);
                    }
                }
            }
        }
    }

    private void scheduleRender(BoardRuntime runtime, boolean forceEvenWithoutViewers) {
        if (stopped || !plugin.isEnabled() || renderExecutor == null || renderExecutor.isShutdown()) {
            return;
        }
        if (!forceEvenWithoutViewers && !hasNearbyViewer(runtime)) {
            runtime.dirty.set(true);
            return;
        }
        if (!runtime.renderInFlight.compareAndSet(false, true)) {
            runtime.dirty.set(true);
            return;
        }
        runtime.dirty.set(false);
        MainThreadSnapshotInput input = captureMainThreadInput(runtime);
        MarketBoardSize size = runtime.record.size();
        String boardId = runtime.record.id();
        renderExecutor.execute(() -> {
            if (stopped || Thread.currentThread().isInterrupted()) {
                runtime.renderInFlight.set(false);
                return;
            }
            byte[][] tiles = null;
            try {
                RenderSnapshot snap = completeSnapshotOffThread(input);
                if (stopped || Thread.currentThread().isInterrupted()) {
                    runtime.renderInFlight.set(false);
                    return;
                }
                BufferedImage image = MarketBoardRenderer.render(size, snap);
                tiles = MarketMapPalette.quantizeTiles(image, size.width(), size.height());
            } catch (Throwable ex) {
                if (!stopped) {
                    plugin.getLogger().log(Level.WARNING, "market board render failed id=" + boardId, ex);
                }
            }
            byte[][] finalTiles = tiles;
            if (stopped || !plugin.isEnabled()) {
                runtime.renderInFlight.set(false);
                return;
            }
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    runtime.renderInFlight.set(false);
                    if (stopped || !plugin.isEnabled() || boardsById.get(boardId) != runtime) {
                        return;
                    }
                    if (finalTiles != null) {
                        runtime.tilePixels = finalTiles;
                        long newVer = runtime.renderVersion.incrementAndGet();
                        for (Player viewer : nearbyViewers(runtime)) {
                            pushMapsToPlayer(runtime, viewer, newVer);
                        }
                    }
                    if (runtime.dirty.get() && hasNearbyViewer(runtime)) {
                        scheduleRender(runtime, false);
                    }
                });
            } catch (IllegalPluginAccessException ignored) {
                runtime.renderInFlight.set(false);
            }
        });
    }

    private MainThreadSnapshotInput captureMainThreadInput(BoardRuntime runtime) {
        long now = System.currentTimeMillis();
        MarketBook book = broker.book();
        MarketRules rules = broker.rules();
        long base = rules.baseUnitMinor();
        String featuredId = runtime.effectiveFeaturedId();
        MarketCatalog.Def featuredDef = MarketCatalog.find(featuredId);
        if (featuredDef == null && !MarketCatalog.ALL.isEmpty()) {
            featuredDef = MarketCatalog.ALL.get(0);
            featuredId = featuredDef.id();
        }
        List<InstrumentView> rows = new ArrayList<>(MarketCatalog.ALL.size());
        for (MarketCatalog.Def def : MarketCatalog.ALL) {
            MarketBook.Inst inst = book.instrument(def.id());
            long unitMinor = inst != null && inst.index > 0L ? MarketMath.unitMinor(base, inst.index) : 0L;
            int changeBps = 0;
            if (inst != null && inst.index > 0L && inst.dayOpen > 0L) {
                changeBps = (int) Math.clamp(
                        Math.round((inst.index - inst.dayOpen) * 10_000.0 / inst.dayOpen),
                        Integer.MIN_VALUE,
                        Integer.MAX_VALUE);
            }
            boolean fx = MarketCatalog.isFx(def);
            boolean halted = false;
            if (inst != null) {
                MarketBook.Refuse gate = book.tradable(inst, now, rules);
                halted = gate == MarketBook.Refuse.BAND || gate == MarketBook.Refuse.HALTED;
            }
            String officialToken = inst == null || inst.officialText == null ? "" : inst.officialText;
            String officialDate = inst == null || inst.lastRealObservationDate == null ? "" : inst.lastRealObservationDate;
            String creditLabel = !fx
                    ? MarketTexts.fiction()
                    : (def.kind() == MarketCatalog.Kind.FX_BOJ ? MarketTexts.creditBoj() : MarketTexts.creditEcb());
            rows.add(new InstrumentView(
                    def.id(),
                    def.name(),
                    def.sector().label(),
                    fx,
                    unitMinor,
                    changeBps,
                    halted,
                    officialToken,
                    officialDate,
                    creditLabel));
        }
        MarketBook.Inst fInst = book.instrument(featuredId);
        long anchorScaled = fInst != null ? fInst.anchorRateScaled : 0L;
        List<Long> historyCopy = fInst == null ? List.of() : List.copyOf(fInst.history);
        boolean featuredFx = featuredDef != null && MarketCatalog.isFx(featuredDef);
        String effectiveTf = featuredFx ? "1d" : runtime.record.timeframe();
        String topHolder = "";
        if (!featuredFx && featuredDef != null) {
            MarketRanking.TopHolderEntry crown = broker.rankingSnapshot().topHolderOf(featuredDef.id());
            if (crown != null) {
                topHolder = broker.playerDisplayName(crown.player());
            }
        }
        String earningsBanner = "";
        MarketEarnings.State es = book.earningsState();
        if (rules.earningsEnabled() && es.hasActivePreview()) {
            MarketCatalog.Def pDef = MarketCatalog.find(es.previewInstrument);
            String pName = pDef == null ? es.previewInstrument : pDef.name();
            String oLabel = es.previewOutlook == null ? "堅調観測" : es.previewOutlook.label();
            earningsBanner = "決算予告: " + pName + " (" + oLabel + ")";
        }
        return new MainThreadSnapshotInput(
                now,
                book.regime(),
                rows,
                featuredId,
                featuredFx,
                anchorScaled,
                historyCopy,
                base,
                effectiveTf,
                runtime.record.chartStyle(),
                runtime.record.autoCycle(),
                topHolder,
                earningsBanner);
    }

    private RenderSnapshot completeSnapshotOffThread(MainThreadSnapshotInput input) {
        List<CandleView> candles = loadCandles(input);
        List<NewsView> news = loadNews();
        return new RenderSnapshot(
                input.nowMs(),
                input.regime(),
                input.instruments(),
                input.featuredId(),
                input.timeframe(),
                input.chartStyle(),
                input.autoCycle(),
                candles,
                news,
                input.featuredTopHolder(),
                input.earningsBanner());
    }

    private List<CandleView> loadCandles(MainThreadSnapshotInput input) {
        if (stopped || Thread.currentThread().isInterrupted()) {
            return List.of();
        }
        String cacheKey = input.featuredId() + "|" + input.timeframe() + "|" + (input.featuredFx() ? input.featuredAnchorScaled() : 0L);
        long now = System.currentTimeMillis();
        CachedCandles cached = candleCache.get(cacheKey);
        if (cached != null && cached.expiresAtMs() > now) {
            return cached.candles();
        }
        long base = input.baseUnitMinor();
        if (input.featuredFx()) {
            try {
                List<MarketStore.FxObservation> obs =
                        broker.store().listRecentFxObservations(input.featuredId(), MAX_CANDLES);
                if (!obs.isEmpty() && input.featuredAnchorScaled() > 0L) {
                    List<CandleView> bars = new ArrayList<>(obs.size());
                    long prevUnit = 0L;
                    for (MarketStore.FxObservation row : obs) {
                        if (row.rateScaled() <= 0L) {
                            continue;
                        }
                        long idx = MarketMath.fxIndex(input.featuredAnchorScaled(), row.rateScaled());
                        long close = MarketMath.unitMinor(base, idx);
                        long open = prevUnit > 0L ? prevUnit : close;
                        long high = Math.max(open, close);
                        long low = Math.min(open, close);
                        long ts = FxSchedule.fxDayBucketStartMs(row.observationDate());
                        bars.add(new CandleView(ts, open, high, low, close, 0L));
                        prevUnit = close;
                    }
                    if (!bars.isEmpty()) {
                        List<CandleView> immutable = List.copyOf(bars);
                        candleCache.put(cacheKey, new CachedCandles(immutable, now + RENDER_CACHE_TTL_MS));
                        return immutable;
                    }
                }
            } catch (IOException ex) {
                warnDbReadFailed("loadFxObservations(" + input.featuredId() + ")", ex);
            }
        }
        if (stopped || Thread.currentThread().isInterrupted()) {
            return List.of();
        }
        try {
            List<MarketStore.Candle> raw =
                    broker.store().listRecentCandles(input.featuredId(), input.timeframe(), MAX_CANDLES);
            if (raw.size() >= 2 || (!raw.isEmpty() && input.featuredHistoryIndices().size() <= 1)) {
                List<CandleView> bars = new ArrayList<>(raw.size());
                for (MarketStore.Candle c : raw) {
                    long o = MarketMath.unitMinor(base, c.open());
                    long h = MarketMath.unitMinor(base, c.high());
                    long l = MarketMath.unitMinor(base, c.low());
                    long cl = MarketMath.unitMinor(base, c.close());
                    bars.add(new CandleView(c.bucketStartMs(), o, Math.max(h, Math.max(o, cl)), Math.min(l, Math.min(o, cl)), cl, c.volume()));
                }
                List<CandleView> immutable = List.copyOf(bars);
                candleCache.put(cacheKey, new CachedCandles(immutable, now + RENDER_CACHE_TTL_MS));
                return immutable;
            }
        } catch (IOException ex) {
            warnDbReadFailed("loadCandles(" + input.featuredId() + "," + input.timeframe() + ")", ex);
        }
        // Fallback to in-memory history points when candle table has not accumulated points yet.
        List<Long> hist = input.featuredHistoryIndices();
        if (hist.isEmpty()) {
            return List.of();
        }
        List<CandleView> fallback = new ArrayList<>(hist.size());
        long stepMs = "1d".equals(input.timeframe()) ? 86_400_000L : ("1h".equals(input.timeframe()) ? 3_600_000L : 600_000L);
        long startMs = input.nowMs() - stepMs * Math.max(1, hist.size() - 1);
        long prev = 0L;
        for (int i = 0; i < hist.size(); i++) {
            long idx = hist.get(i);
            if (idx <= 0L) {
                continue;
            }
            long close = MarketMath.unitMinor(base, idx);
            long open = prev > 0L ? prev : close;
            fallback.add(new CandleView(startMs + i * stepMs, open, Math.max(open, close), Math.min(open, close), close, 0L));
            prev = close;
        }
        return fallback;
    }

    private List<NewsView> loadNews() {
        if (stopped || Thread.currentThread().isInterrupted()) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        CachedNews cached = newsCache;
        if (cached != null && cached.expiresAtMs() > now) {
            return cached.news();
        }
        try {
            List<MarketNews.Entry> entries = broker.store().listRecentNews(MAX_NEWS);
            List<NewsView> out = new ArrayList<>(entries.size());
            for (MarketNews.Entry e : entries) {
                out.add(new NewsView(
                        e.category().name(),
                        e.category().label(),
                        FxSchedule.formatJstShort(e.createdAtMs()),
                        e.headline(),
                        e.detail(),
                        e.deltaBps()));
            }
            List<NewsView> immutable = List.copyOf(out);
            newsCache = new CachedNews(immutable, now + RENDER_CACHE_TTL_MS);
            return immutable;
        } catch (IOException ex) {
            warnDbReadFailed("loadNews", ex);
            return List.of();
        }
    }

    private void warnDbReadFailed(String op, IOException ex) {
        if (stopped) {
            return;
        }
        long now = System.currentTimeMillis();
        long prev = lastDbWarnMs.get();
        if (now - prev >= DB_WARN_COOLDOWN_MS && lastDbWarnMs.compareAndSet(prev, now)) {
            plugin.getLogger().log(Level.WARNING, "market board DB read failed during " + op, ex);
        }
    }

    private void pushMapsToPlayer(BoardRuntime rt, Player player, long ver) {
        if (player == null || !player.isOnline()) {
            return;
        }
        for (MapView view : rt.mapViews) {
            if (view != null) {
                player.sendMap(view);
            }
        }
        rt.sentVersionByPlayer.put(player.getUniqueId(), ver);
    }

    private boolean hasNearbyViewer(BoardRuntime rt) {
        return !nearbyViewers(rt).isEmpty();
    }

    private List<Player> nearbyViewers(BoardRuntime rt) {
        World world = Bukkit.getWorld(rt.record.world());
        if (world == null) {
            return List.of();
        }
        double maxDist = settings.boardViewDistance();
        double maxDistSq = maxDist * maxDist;
        List<Player> out = new ArrayList<>();
        for (Player p : world.getPlayers()) {
            Location loc = p.getLocation();
            double d2 = MarketBoardGeometry.distanceSquaredToBoard(rt.record, loc.getX(), loc.getY(), loc.getZ());
            if (d2 <= maxDistSq) {
                out.add(p);
            }
        }
        return out;
    }

    // ======================== Persistence Loading & Entity Reconciliation ========================

    private void loadBoardsFromStore() {
        List<BoardRecord> loaded;
        try {
            loaded = broker.store().listBoards();
        } catch (IOException ex) {
            // B-243a section 1.6-4: a failed (re)load downgrades the whole store, never
            // leaves a stale success generation behind.
            storeLoadedSuccessfully = false;
            loadGeneration = 0L;
            plugin.getLogger().log(Level.WARNING, "failed to load market boards from store", ex);
            return;
        }
        storeLoadedSuccessfully = true;
        loadGeneration++;
        for (BoardRecord record : loaded) {
            World world = Bukkit.getWorld(record.world());
            if (world == null) {
                continue;
            }
            mountBoardRecord(world, record);
        }
    }

    private void loadBoardsForWorld(World world) {
        if (world == null) {
            return;
        }
        List<BoardRecord> loaded;
        try {
            loaded = broker.store().listBoards();
        } catch (IOException ex) {
            // B-243a section 1.6-4: a failed world reload downgrades the whole store.
            storeLoadedSuccessfully = false;
            loadGeneration = 0L;
            plugin.getLogger().log(Level.WARNING, "failed to load market boards for world " + world.getName(), ex);
            return;
        }
        storeLoadedSuccessfully = true;
        loadGeneration++;
        String worldName = world.getName();
        for (BoardRecord record : loaded) {
            if (worldName.equals(record.world()) && !boardsById.containsKey(record.id())) {
                mountBoardRecord(world, record);
            }
        }
    }

    private void mountBoardRecord(World world, BoardRecord record) {
        if (boardsById.containsKey(record.id())) {
            return;
        }
        BoardRuntime runtime = new BoardRuntime(record);
        List<Integer> effectiveIds = new ArrayList<>(runtime.tiles.size());
        boolean mapIdsChanged = false;
        for (int i = 0; i < runtime.tiles.size(); i++) {
            MapView view = null;
            if (i < record.mapIds().size()) {
                view = Bukkit.getMap(record.mapIds().get(i));
            }
            if (view == null) {
                view = Bukkit.createMap(world);
                mapIdsChanged = true;
            }
            configureMapView(view);
            TileMapRenderer renderer = new TileMapRenderer(runtime, i);
            view.addRenderer(renderer);
            runtime.mapViews.add(view);
            runtime.renderers.add(renderer);
            effectiveIds.add(view.getId());
        }
        if (mapIdsChanged) {
            BoardRecord updated = record.withMapIds(effectiveIds, System.currentTimeMillis());
            runtime.record = updated;
            try {
                broker.store().upsertBoard(updated);
            } catch (IOException ex) {
                plugin.getLogger().log(Level.WARNING, "failed to persist refreshed map IDs for board " + updated.id(), ex);
            }
        }
        registerRuntime(runtime);
        reconcileEntities(runtime);
        if (hasNearbyViewer(runtime)) {
            scheduleRender(runtime, false);
        }
    }

    private void reconcileEntities(BoardRuntime runtime) {
        World world = Bukkit.getWorld(runtime.record.world());
        if (world == null) {
            return;
        }
        Set<Long> visitedChunks = new HashSet<>();
        for (TilePlacement tp : runtime.tiles) {
            int cx = tp.airPos().x() >> 4;
            int cz = tp.airPos().z() >> 4;
            long ck = (((long) cx) << 32) ^ (cz & 0xFFFFFFFFL);
            if (!visitedChunks.add(ck) || !world.isChunkLoaded(cx, cz)) {
                continue;
            }
            Chunk chunk = world.getChunkAt(cx, cz);
            // Never spawn replacement frames before Paper finishes loading the chunk's entity slice.
            if (!chunk.isEntitiesLoaded()) {
                continue;
            }
            reconcileEntitiesForChunk(runtime, world, cx, cz, List.of(chunk.getEntities()));
        }
    }

    private void reconcileEntitiesForChunk(
            BoardRuntime runtime, World world, int chunkX, int chunkZ, List<Entity> chunkEntities) {
        String boardId = runtime.record.id();
        BlockFace bukkitFace = toBlockFace(runtime.record.facing());
        for (TilePlacement tp : runtime.tiles) {
            if ((tp.airPos().x() >> 4) != chunkX || (tp.airPos().z() >> 4) != chunkZ) {
                continue;
            }
            GlowItemFrame matched = null;
            List<GlowItemFrame> duplicates = new ArrayList<>();
            for (Entity entity : chunkEntities) {
                if (!(entity instanceof GlowItemFrame frame)) {
                    continue;
                }
                PersistentDataContainer pdc = frame.getPersistentDataContainer();
                String eid = pdc.get(keyEntityBoardId, PersistentDataType.STRING);
                Integer tileIdx = pdc.get(keyEntityTile, PersistentDataType.INTEGER);
                if (boardId.equals(eid) && tileIdx != null && tileIdx == tp.tileIndex()) {
                    if (matched == null) {
                        matched = frame;
                    } else {
                        duplicates.add(frame);
                    }
                }
            }
            for (GlowItemFrame dup : duplicates) {
                boardIdByEntity.remove(dup.getUniqueId());
                dup.remove();
            }
            if (matched != null) {
                if (matched.isValid()) {
                    ensureFrameMapItem(matched, boardId, runtime.mapViews.get(tp.tileIndex()));
                    runtime.entityByTile.put(tp.tileIndex(), matched.getUniqueId());
                    boardIdByEntity.put(matched.getUniqueId(), boardId);
                }
                continue;
            }
            // Re-spawn missing frame if backing wall is still intact.
            Block backing = world.getBlockAt(tp.backingPos().x(), tp.backingPos().y(), tp.backingPos().z());
            Block air = world.getBlockAt(tp.airPos().x(), tp.airPos().y(), tp.airPos().z());
            if (isValidBackingBlock(backing) && (air.isEmpty() || air.isPassable())) {
                try {
                    Location loc = new Location(world, tp.airPos().x(), tp.airPos().y(), tp.airPos().z());
                    GlowItemFrame respawned =
                            spawnTileFrame(world, loc, bukkitFace, boardId, tp.tileIndex(), runtime.mapViews.get(tp.tileIndex()));
                    runtime.entityByTile.put(tp.tileIndex(), respawned.getUniqueId());
                    boardIdByEntity.put(respawned.getUniqueId(), boardId);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private GlowItemFrame spawnTileFrame(
            World world, Location loc, BlockFace face, String boardId, int tileIndex, MapView mapView) {
        return world.spawn(loc, GlowItemFrame.class, frame -> {
            frame.setFacingDirection(face, true);
            frame.setRotation(Rotation.NONE);
            frame.setVisible(false);
            frame.setItemDropChance(0.0f);
            frame.setPersistent(true);
            PersistentDataContainer pdc = frame.getPersistentDataContainer();
            pdc.set(keyEntityBoardId, PersistentDataType.STRING, boardId);
            pdc.set(keyEntityTile, PersistentDataType.INTEGER, tileIndex);
            if (mapView != null) {
                frame.setItem(createMapItem(boardId, mapView), false);
            }
        });
    }

    private void ensureFrameMapItem(GlowItemFrame frame, String boardId, MapView view) {
        frame.setRotation(Rotation.NONE);
        frame.setVisible(false);
        frame.setItemDropChance(0.0f);
        ItemStack current = frame.getItem();
        if (current.getType() == Material.FILLED_MAP && current.getItemMeta() instanceof MapMeta mm) {
            if (mm.hasMapView() && mm.getMapView() != null && mm.getMapView().getId() == view.getId()) {
                return;
            }
        }
        frame.setItem(createMapItem(boardId, view), false);
    }

    private ItemStack createMapItem(String boardId, MapView view) {
        ItemStack map = new ItemStack(Material.FILLED_MAP, 1);
        if (map.getItemMeta() instanceof MapMeta meta) {
            meta.setMapView(view);
            meta.getPersistentDataContainer().set(keyMapMarker, PersistentDataType.STRING, boardId);
            map.setItemMeta(meta);
        }
        return map;
    }

    private static void configureMapView(MapView view) {
        view.setTrackingPosition(false);
        view.setUnlimitedTracking(false);
        for (MapRenderer existing : List.copyOf(view.getRenderers())) {
            view.removeRenderer(existing);
        }
    }

    private static void detachRenderers(BoardRuntime rt) {
        for (int i = 0; i < rt.mapViews.size() && i < rt.renderers.size(); i++) {
            MapView view = rt.mapViews.get(i);
            TileMapRenderer renderer = rt.renderers.get(i);
            if (view != null && renderer != null) {
                view.removeRenderer(renderer);
                renderer.clearAllPlayers();
            }
        }
        rt.sentVersionByPlayer.clear();
    }

    private void removeBoardEntities(BoardRuntime runtime) {
        World world = Bukkit.getWorld(runtime.record.world());
        String boardId = runtime.record.id();
        Set<UUID> known = new HashSet<>(runtime.entityByTile.values());
        for (UUID uid : known) {
            boardIdByEntity.remove(uid);
            Entity e = Bukkit.getEntity(uid);
            if (e != null && e.isValid()) {
                e.remove();
            }
        }
        runtime.entityByTile.clear();
        if (world != null) {
            Set<Long> checkedChunks = new HashSet<>();
            for (TilePlacement tp : runtime.tiles) {
                int cx = tp.airPos().x() >> 4;
                int cz = tp.airPos().z() >> 4;
                long ck = (((long) cx) << 32) ^ (cz & 0xFFFFFFFFL);
                if (!checkedChunks.add(ck)) {
                    continue;
                }
                boolean wasLoaded = world.isChunkLoaded(cx, cz);
                Chunk chunk = world.getChunkAt(cx, cz);
                // getEntities() forces synchronous entity slice load in Paper so remote removal clears unloaded frames.
                for (Entity entity : chunk.getEntities()) {
                    if (entity instanceof GlowItemFrame frame) {
                        String tagged = frame.getPersistentDataContainer().get(keyEntityBoardId, PersistentDataType.STRING);
                        if (boardId.equals(tagged)) {
                            boardIdByEntity.remove(frame.getUniqueId());
                            frame.remove();
                        }
                    }
                }
                if (!wasLoaded) {
                    world.unloadChunkRequest(cx, cz);
                }
            }
        }
    }

    private void registerRuntime(BoardRuntime runtime) {
        String id = runtime.record.id();
        String world = runtime.record.world();
        boardsById.put(id, runtime);
        for (UUID uid : runtime.entityByTile.values()) {
            boardIdByEntity.put(uid, id);
        }
        for (TilePlacement tp : runtime.tiles) {
            boardIdByAirPos.put(new PosKey(world, tp.airPos().x(), tp.airPos().y(), tp.airPos().z()), id);
            PosKey backKey = new PosKey(world, tp.backingPos().x(), tp.backingPos().y(), tp.backingPos().z());
            boardIdsByBackingPos.computeIfAbsent(backKey, k -> new HashSet<>()).add(id);
        }
    }

    private void unregisterSpatialIndexes(BoardRuntime runtime) {
        String id = runtime.record.id();
        String world = runtime.record.world();
        for (TilePlacement tp : runtime.tiles) {
            boardIdByAirPos.remove(new PosKey(world, tp.airPos().x(), tp.airPos().y(), tp.airPos().z()), id);
            PosKey backKey = new PosKey(world, tp.backingPos().x(), tp.backingPos().y(), tp.backingPos().z());
            Set<String> set = boardIdsByBackingPos.get(backKey);
            if (set != null) {
                set.remove(id);
                if (set.isEmpty()) {
                    boardIdsByBackingPos.remove(backKey);
                }
            }
        }
    }

    private BoardRuntime findRuntimeByEntity(Entity entity) {
        if (!(entity instanceof GlowItemFrame frame)) {
            return null;
        }
        String id = boardIdByEntity.get(frame.getUniqueId());
        if (id == null) {
            id = frame.getPersistentDataContainer().get(keyEntityBoardId, PersistentDataType.STRING);
            if (id != null && boardsById.containsKey(id)) {
                boardIdByEntity.put(frame.getUniqueId(), id);
            }
        }
        return id == null ? null : boardsById.get(id);
    }

    /** Fail-closed guard: orphaned tagged board frames are removed without ever dropping a GlowItemFrame. */
    private boolean removeIfOrphanBoardFrame(Entity entity) {
        if (!(entity instanceof GlowItemFrame frame)) {
            return false;
        }
        String taggedId = frame.getPersistentDataContainer().get(keyEntityBoardId, PersistentDataType.STRING);
        if (taggedId == null || boardsById.containsKey(taggedId)) {
            return false;
        }
        if (storeLoadedSuccessfully) {
            boardIdByEntity.remove(frame.getUniqueId());
            frame.remove();
        }
        // Return true even if initial DB load failed so the tagged frame remains protected fail-closed.
        return true;
    }

    private static boolean isValidBackingBlock(Block backing) {
        Material type = backing.getType();
        if (!type.isSolid() || backing.isPassable() || type.hasGravity() || type == Material.TNT) {
            return false;
        }
        return type.isOccluding() || type == Material.GLASS || type.name().endsWith("_GLASS");
    }

    private String validateWallSpace(World world, List<TilePlacement> tiles) {
        String worldName = world.getName();
        for (TilePlacement tp : tiles) {
            int y = tp.airPos().y();
            if (y < world.getMinHeight() || y >= world.getMaxHeight()) {
                return "ワールドの高さ制限を超えるため設置できません";
            }
            PosKey airKey = new PosKey(worldName, tp.airPos().x(), tp.airPos().y(), tp.airPos().z());
            if (boardIdByAirPos.containsKey(airKey)) {
                return "別の株価ボードと重なるため設置できません";
            }
            Block backing = world.getBlockAt(tp.backingPos().x(), tp.backingPos().y(), tp.backingPos().z());
            if (!isValidBackingBlock(backing)) {
                return "背面の壁が不足しています（" + tiles.size() + "タイル分の重力落下しない平らな固体壁が必要です）";
            }
            Block air = world.getBlockAt(tp.airPos().x(), tp.airPos().y(), tp.airPos().z());
            if (!air.isEmpty() && !air.isPassable()) {
                return "ボードの前面に障害物があるため設置できません";
            }
            Location center = new Location(world, tp.airPos().x() + 0.5, tp.airPos().y() + 0.5, tp.airPos().z() + 0.5);
            for (Entity existing : world.getNearbyEntities(center, 0.45, 0.45, 0.45)) {
                if (existing instanceof Hanging) {
                    return "壁面にすでに額縁・絵画などの装飾があるため設置できません";
                }
            }
        }
        return null;
    }

    private void filterExplosionBlocks(List<Block> blocks) {
        blocks.removeIf(this::isProtectedBlock);
    }

    private boolean pistonTouchesProtected(List<Block> blocks, BlockFace dir) {
        for (Block b : blocks) {
            if (isProtectedBlock(b) || isProtectedBlock(b.getRelative(dir))) {
                return true;
            }
        }
        return false;
    }

    /** Pure read (B-243a Wave 1b-2): whether the board store loaded successfully at least once. */
    public boolean isStoreLoadedSuccessfully() {
        return storeLoadedSuccessfully;
    }

    /** Pure read (B-243a Wave 1b-2): monotonic generation, incremented on each successful board load. */
    public long loadGeneration() {
        return loadGeneration;
    }

    /** Pure read (B-243a Wave 1b-2): board space cell or backing wall cell, by coordinates. */
    public boolean isProtectedBlock(String world, int x, int y, int z) {
        if (world == null) {
            return false;
        }
        PosKey key = new PosKey(world, x, y, z);
        return boardIdsByBackingPos.containsKey(key) || boardIdByAirPos.containsKey(key);
    }

    public boolean isProtectedBlock(Block b) {
        if (b == null || b.getWorld() == null) {
            return false;
        }
        return isProtectedBlock(b.getWorld().getName(), b.getX(), b.getY(), b.getZ());
    }

    /**
     * Pure read (B-243a Wave 1b-2): whether the entity is a managed board frame, i.e. tracked in
     * {@code boardIdByEntity} or carrying the {@code fugumarket:board_entity_id} PDC tag (orphan
     * tagged frames included, fail-closed). Never mutates the tracking map.
     */
    public boolean isManagedBoardFrame(Entity entity) {
        if (entity == null) {
            return false;
        }
        if (boardIdByEntity.containsKey(entity.getUniqueId())) {
            return true;
        }
        if (!(entity instanceof GlowItemFrame)) {
            return false;
        }
        String taggedId =
                entity.getPersistentDataContainer().get(keyEntityBoardId, PersistentDataType.STRING);
        return taggedId != null && !taggedId.isBlank();
    }

    /** Pure read (B-243a Wave 1b-2): tracked managed board frame by entity id. */
    public boolean isManagedBoardFrame(UUID entityId) {
        return entityId != null && boardIdByEntity.containsKey(entityId);
    }

    /** Test hook (B-243a Wave 1b-2): indexes a protected cell without mounting a board. */
    void indexProtectedCellForTest(String world, int x, int y, int z) {
        PosKey key = new PosKey(world, x, y, z);
        boardIdByAirPos.put(key, "test-board");
        boardIdsByBackingPos.put(key, Set.of("test-board"));
    }

    /** Test hook (B-243a Wave 1b-2): tracks a managed frame entity id without mounting a board. */
    void indexManagedFrameForTest(UUID entityId) {
        boardIdByEntity.put(entityId, "test-board");
    }

    private static boolean boardIntersectsChunk(BoardRuntime rt, int chunkX, int chunkZ) {
        for (TilePlacement tp : rt.tiles) {
            if ((tp.airPos().x() >> 4) == chunkX && (tp.airPos().z() >> 4) == chunkZ) {
                return true;
            }
        }
        return false;
    }

    private boolean isThrottled(UUID playerId) {
        long now = System.currentTimeMillis();
        Long prev = interactThrottleMs.get(playerId);
        if (prev != null && now - prev < INTERACT_THROTTLE_MS) {
            return true;
        }
        interactThrottleMs.put(playerId, now);
        return false;
    }

    private static boolean giveOrDrop(Player player, ItemStack item) {
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(item);
        if (leftover.isEmpty()) {
            return false;
        }
        for (ItemStack rem : leftover.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), rem);
        }
        return true;
    }

    private static void consumeOneFromHand(Player player, EquipmentSlot hand) {
        ItemStack cur =
                hand == EquipmentSlot.OFF_HAND
                        ? player.getInventory().getItemInOffHand()
                        : player.getInventory().getItemInMainHand();
        if (cur == null || cur.getType().isAir()) {
            return;
        }
        int next = cur.getAmount() - 1;
        if (next <= 0) {
            cur = null;
        } else {
            cur.setAmount(next);
        }
        if (hand == EquipmentSlot.OFF_HAND) {
            player.getInventory().setItemInOffHand(cur);
        } else {
            player.getInventory().setItemInMainHand(cur);
        }
    }

    private static String normalizeOptionalInstrument(String raw) {
        if (raw == null || raw.isBlank() || "auto".equalsIgnoreCase(raw.trim())) {
            return "";
        }
        MarketCatalog.Def def = MarketCatalog.find(raw);
        return def == null ? "" : def.id();
    }

    private static Component loreLine(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static Facing toFacing(BlockFace face) {
        if (face == null) {
            return null;
        }
        return switch (face) {
            case NORTH -> Facing.NORTH;
            case SOUTH -> Facing.SOUTH;
            case EAST -> Facing.EAST;
            case WEST -> Facing.WEST;
            default -> null;
        };
    }

    private static BlockFace toBlockFace(Facing facing) {
        return switch (facing) {
            case NORTH -> BlockFace.NORTH;
            case SOUTH -> BlockFace.SOUTH;
            case EAST -> BlockFace.EAST;
            case WEST -> BlockFace.WEST;
        };
    }
}
