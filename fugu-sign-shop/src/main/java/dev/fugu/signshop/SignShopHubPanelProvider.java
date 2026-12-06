package dev.fugu.signshop;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/** Inline companion panel provider for {@code fugushop_list}, {@code fugushop_browse}, and {@code op_signshop}. */
public final class SignShopHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_LIST = "fugushop_list";
    public static final String ENTRY_BROWSE = "fugushop_browse";
    public static final String ENTRY_OP = "op_signshop";

    public static final String ACTION_PREV = "page_prev";
    public static final String ACTION_NEXT = "page_next";
    public static final String ACTION_SEARCH_APPLY = "search_apply";
    public static final String ACTION_SEARCH_CLEAR = "search_clear";
    public static final String ACTION_TOGGLE_MODE = "toggle_mode";
    public static final String ACTION_SET_PRICE = "set_price";
    public static final String ACTION_SET_ORACLE = "set_oracle";
    public static final String ACTION_REQ_REMOVE = "req_remove";
    public static final String ACTION_CONFIRM_REMOVE = "confirm_remove";
    public static final String ACTION_CREATE_SHOP = "create_shop";
    public static final String ACTION_REQ_REFRESH = "req_refresh";
    public static final String ACTION_CONFIRM_REFRESH = "confirm_refresh";
    public static final String ACTION_CANCEL_CONFIRM = "cancel_confirm";

    static final String SELECT_ROW_PREFIX = "select_s_";
    static final int PAGE_SIZE = 8;
    private static final int MAX_TRACKED_PLAYERS = 2048;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_LIST, ENTRY_BROWSE, ENTRY_OP);

    /** Pure-Java shop row projection for unit-testable panel formatting. */
    record ShopViewEntry(
            UUID shopId,
            String itemName,
            String formattedPrice,
            ShopMode mode,
            int stock,
            String ownerName,
            String worldName,
            int x,
            int y,
            int z) {
        ShopViewEntry(
                String itemName,
                String formattedPrice,
                ShopMode mode,
                int stock,
                String ownerName,
                String worldName,
                int x,
                int y,
                int z) {
            this(null, itemName, formattedPrice, mode, stock, ownerName, worldName, x, y, z);
        }
    }

    private final SignShopPlugin plugin;
    private final Map<UUID, Map<String, Integer>> pageByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, String> browseQueryByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> selectedShopByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> pendingRemoveByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> pendingOpRefreshByPlayer = new ConcurrentHashMap<>();

    public SignShopHubPanelProvider(SignShopPlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED;
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(future, request.entryId(), () -> future.complete(handleOnMain(request, false)));
        return future;
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(future, request.entryId(), () -> future.complete(handleOnMain(request, true)));
        return future;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        pageByPlayer.remove(id);
        browseQueryByPlayer.remove(id);
        selectedShopByPlayer.remove(id);
        pendingRemoveByPlayer.remove(id);
        pendingOpRefreshByPlayer.remove(id);
    }

    public void clearState() {
        pageByPlayer.clear();
        browseQueryByPlayer.clear();
        selectedShopByPlayer.clear();
        pendingRemoveByPlayer.clear();
        pendingOpRefreshByPlayer.clear();
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        String entryId = request.entryId();
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline()) {
            return offlineView(entryId);
        }
        if (ENTRY_OP.equals(entryId)) {
            if (!player.hasPermission("fugu.signshop.admin")) {
                return adminDeniedView();
            }
        } else if (!player.hasPermission("fugu.signshop.use")) {
            return permissionDeniedView(entryId);
        }

        ShopStore store = plugin.store();
        ShopPricing pricing = plugin.pricing();
        int taxPercent = plugin.taxPercent();
        if (store == null || pricing == null) {
            return HubPanelView.message(
                    entryId,
                    panelTitle(entryId),
                    "看板ショップ",
                    "準備中",
                    HubPanelView.TONE_WARN,
                    "看板ショップ",
                    "状態",
                    "初期化中",
                    "ショップデータの読み込みが完了していません");
        }

        if (ENTRY_LIST.equals(entryId)) {
            return handleList(player, request, isAction, store, pricing, taxPercent);
        }
        if (ENTRY_BROWSE.equals(entryId)) {
            return handleBrowse(player, request, isAction, store, pricing, taxPercent);
        }
        if (ENTRY_OP.equals(entryId)) {
            return handleOp(player, request, isAction, store);
        }

        return HubPanelView.message(
                entryId,
                "看板ショップ",
                "",
                "不明",
                HubPanelView.TONE_WARN,
                "エラー",
                "未対応項目",
                entryId,
                "この項目はサポートされていません");
    }

    private HubPanelView handleList(
            Player player,
            HubPanelRequest request,
            boolean isAction,
            ShopStore store,
            ShopPricing pricing,
            int taxPercent) {
        UUID playerId = player.getUniqueId();
        int pageDelta = isAction ? pageDelta(request.actionId()) : 0;
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;

        if (isAction && request.hasAction()) {
            String action = request.actionId();
            if (ACTION_CANCEL_CONFIRM.equals(action)) {
                pendingRemoveByPlayer.remove(playerId);
                notice = "削除確認をキャンセルしました";
            } else if (action.startsWith(SELECT_ROW_PREFIX)) {
                Integer rowIndex = parseRowIndex(action);
                List<ShopRecord> currentOwn = store.byOwner(playerId);
                int currentTotalPages = totalPages(currentOwn.size());
                int currentPage = updatePage(playerId, ENTRY_LIST, 0, currentTotalPages);
                int idx = rowIndex == null ? -1 : (currentPage - 1) * PAGE_SIZE + rowIndex;
                if (idx >= 0 && idx < currentOwn.size()) {
                    ShopRecord picked = currentOwn.get(idx);
                    boundMap(selectedShopByPlayer, playerId);
                    selectedShopByPlayer.put(playerId, picked.shopId());
                    pendingRemoveByPlayer.remove(playerId);
                    notice = "ショップを選択しました: " + ItemNames.japanese(picked.template());
                }
            } else if (ACTION_CREATE_SHOP.equals(action)) {
                SignShopPlugin.ActionOutcome res =
                        plugin.createShopFromUi(player, request.input(), ShopMode.SELL);
                notice = res.message();
                noticeTone = res.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                if (res.ok() && res.shopId() != null) {
                    boundMap(selectedShopByPlayer, playerId);
                    selectedShopByPlayer.put(playerId, res.shopId());
                }
                pendingRemoveByPlayer.remove(playerId);
            } else if (ACTION_TOGGLE_MODE.equals(action)) {
                UUID selectedId = selectedShopByPlayer.get(playerId);
                if (selectedId == null) {
                    notice = "先に上のリストからショップを選択してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    SignShopPlugin.ActionOutcome res = plugin.toggleModeById(player, selectedId);
                    notice = res.message();
                    noticeTone = res.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                }
            } else if (ACTION_SET_PRICE.equals(action)) {
                UUID selectedId = selectedShopByPlayer.get(playerId);
                if (selectedId == null) {
                    notice = "先に上のリストからショップを選択してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    SignShopPlugin.ActionOutcome res =
                            plugin.setPriceById(player, selectedId, request.input());
                    notice = res.message();
                    noticeTone = res.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                }
            } else if (ACTION_SET_ORACLE.equals(action)) {
                UUID selectedId = selectedShopByPlayer.get(playerId);
                if (selectedId == null) {
                    notice = "先に上のリストからショップを選択してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    SignShopPlugin.ActionOutcome res =
                            plugin.setPriceById(player, selectedId, "oracle");
                    notice = res.message();
                    noticeTone = res.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                }
            } else if (ACTION_REQ_REMOVE.equals(action)) {
                UUID selectedId = selectedShopByPlayer.get(playerId);
                if (selectedId == null) {
                    notice = "先に上のリストからショップを選択してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    boundMap(pendingRemoveByPlayer, playerId);
                    pendingRemoveByPlayer.put(playerId, selectedId);
                    notice = "本当に削除する場合は「削除を確定」を押してください";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            } else if (ACTION_CONFIRM_REMOVE.equals(action)) {
                UUID selectedId = selectedShopByPlayer.get(playerId);
                UUID pendingId = pendingRemoveByPlayer.remove(playerId);
                if (selectedId == null || pendingId == null || !selectedId.equals(pendingId)) {
                    notice = "削除確認が見つかりませんでした";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    SignShopPlugin.ActionOutcome res = plugin.removeShopById(player, selectedId);
                    notice = res.message();
                    noticeTone = res.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                    if (res.ok()) {
                        selectedShopByPlayer.remove(playerId);
                    }
                }
            }
        }

        List<ShopRecord> ownShops = store.byOwner(playerId);
        int totalPages = totalPages(ownShops.size());
        int page = updatePage(playerId, ENTRY_LIST, pageDelta, totalPages);
        int inStockCount = 0;
        List<ShopViewEntry> pageEntries = new ArrayList<>();
        int from = (page - 1) * PAGE_SIZE;
        int to = Math.min(ownShops.size(), from + PAGE_SIZE);
        UUID selectedId = selectedShopByPlayer.get(playerId);
        ShopViewEntry selectedEntry = null;
        for (int i = 0; i < ownShops.size(); i++) {
            ShopRecord shop = ownShops.get(i);
            int stock = safeStock(shop);
            if (stock > 0) {
                inStockCount++;
            }
            ShopViewEntry entry = toViewEntry(shop, stock, pricing);
            if (selectedId != null && selectedId.equals(shop.shopId())) {
                selectedEntry = entry;
            }
            if (i >= from && i < to) {
                pageEntries.add(entry);
            }
        }
        if (selectedEntry == null) {
            selectedShopByPlayer.remove(playerId);
            pendingRemoveByPlayer.remove(playerId);
        }
        boolean confirmingRemove =
                selectedEntry != null
                        && selectedEntry.shopId() != null
                        && selectedEntry.shopId().equals(pendingRemoveByPlayer.get(playerId));
        return buildListView(
                ownShops.size(),
                inStockCount,
                page,
                totalPages,
                taxPercent,
                pageEntries,
                selectedEntry,
                confirmingRemove,
                notice,
                noticeTone);
    }

    private HubPanelView handleBrowse(
            Player player,
            HubPanelRequest request,
            boolean isAction,
            ShopStore store,
            ShopPricing pricing,
            int taxPercent) {
        UUID playerId = player.getUniqueId();
        int pageDelta = isAction ? pageDelta(request.actionId()) : 0;
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (isAction && request.hasAction()) {
            String action = request.actionId();
            if (ACTION_SEARCH_APPLY.equals(action)) {
                String q = request.input() == null ? "" : request.input().trim();
                if (q.isEmpty()) {
                    browseQueryByPlayer.remove(playerId);
                    notice = "検索条件をクリアしました";
                } else {
                    boundMap(browseQueryByPlayer, playerId);
                    browseQueryByPlayer.put(playerId, q);
                    notice = "検索: " + q;
                }
                resetPage(playerId, ENTRY_BROWSE);
                pageDelta = 0;
            } else if (ACTION_SEARCH_CLEAR.equals(action)) {
                browseQueryByPlayer.remove(playerId);
                resetPage(playerId, ENTRY_BROWSE);
                pageDelta = 0;
                notice = "検索条件をクリアしました";
            }
        }
        String query = browseQueryByPlayer.getOrDefault(playerId, "");
        String normalizedQuery = ShopBrowser.normalize(query);
        List<ShopRecord> allShops = List.copyOf(store.all());
        List<ShopRecord> filtered;
        if (normalizedQuery.isEmpty()) {
            filtered = allShops;
        } else {
            filtered = new ArrayList<>();
            for (ShopRecord shop : allShops) {
                if (ShopBrowser.matches(shop, normalizedQuery)) {
                    filtered.add(shop);
                }
            }
        }
        int totalPages = totalPages(filtered.size());
        int page = updatePage(playerId, ENTRY_BROWSE, pageDelta, totalPages);
        int from = (page - 1) * PAGE_SIZE;
        int to = Math.min(filtered.size(), from + PAGE_SIZE);
        List<ShopViewEntry> pageEntries = new ArrayList<>();
        for (int i = from; i < to; i++) {
            ShopRecord shop = filtered.get(i);
            pageEntries.add(toViewEntry(shop, safeStock(shop), pricing));
        }
        return buildBrowseView(
                filtered.size(),
                allShops.size(),
                page,
                totalPages,
                taxPercent,
                pageEntries,
                query,
                notice,
                noticeTone);
    }

    private HubPanelView handleOp(
            Player player, HubPanelRequest request, boolean isAction, ShopStore store) {
        UUID playerId = player.getUniqueId();
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (isAction && request.hasAction()) {
            String action = request.actionId();
            if (ACTION_CANCEL_CONFIRM.equals(action)) {
                pendingOpRefreshByPlayer.remove(playerId);
                notice = "リフレッシュ確認をキャンセルしました";
            } else if (ACTION_REQ_REFRESH.equals(action)) {
                boundMap(pendingOpRefreshByPlayer, playerId);
                pendingOpRefreshByPlayer.put(playerId, Boolean.TRUE);
                notice = "全看板店の表示・看板を再生成します。「確定」を押してください";
                noticeTone = HubPanelView.TONE_WARN;
            } else if (ACTION_CONFIRM_REFRESH.equals(action)) {
                Boolean pending = pendingOpRefreshByPlayer.remove(playerId);
                if (!Boolean.TRUE.equals(pending)) {
                    notice = "先に「全体リフレッシュ」を押してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (!player.hasPermission("fugu.signshop.admin")) {
                    return adminDeniedView();
                } else {
                    plugin.refreshAllVisuals();
                    if (plugin.notifier() != null) {
                        plugin.notifier().refreshAll();
                    }
                    notice = "全看板店（" + store.all().size() + "件）の表示・看板を再構築しました";
                    noticeTone = HubPanelView.TONE_OK;
                }
            }
        }
        boolean confirming = Boolean.TRUE.equals(pendingOpRefreshByPlayer.get(playerId));
        int total = store.all().size();
        int sellCount = 0;
        int buyCount = 0;
        int oracleCount = 0;
        for (ShopRecord shop : store.all()) {
            if (shop.mode() == ShopMode.SELL) {
                sellCount++;
            } else {
                buyCount++;
            }
            if (shop.pricingMode() == PricingMode.ORACLE) {
                oracleCount++;
            }
        }
        return buildOpView(
                total,
                sellCount,
                buyCount,
                oracleCount,
                store.readOnly(),
                confirming,
                notice,
                noticeTone);
    }

    private static Integer parseRowIndex(String actionId) {
        if (actionId == null || !actionId.startsWith(SELECT_ROW_PREFIX)) {
            return null;
        }
        String suffix = actionId.substring(SELECT_ROW_PREFIX.length());
        try {
            int idx = Integer.parseInt(suffix);
            return idx >= 0 && idx < PAGE_SIZE ? idx : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static <K, V> void boundMap(Map<K, V> map, K key) {
        if (map.size() > MAX_TRACKED_PLAYERS && !map.containsKey(key)) {
            map.clear();
        }
    }

    private void resetPage(UUID playerId, String entryId) {
        Map<String, Integer> pages = pageByPlayer.get(playerId);
        if (pages != null) {
            pages.remove(entryId);
            if (pages.isEmpty()) {
                pageByPlayer.remove(playerId);
            }
        }
    }

    private int updatePage(UUID playerId, String entryId, int delta, int totalPages) {
        if (pageByPlayer.size() > MAX_TRACKED_PLAYERS && !pageByPlayer.containsKey(playerId)) {
            pageByPlayer.clear();
        }
        Map<String, Integer> pages =
                pageByPlayer.computeIfAbsent(playerId, ignored -> new ConcurrentHashMap<>());
        int current = pages.getOrDefault(entryId, 1);
        int next = clampPage(current + delta, totalPages);
        if (next == 1) {
            pages.remove(entryId);
            if (pages.isEmpty()) {
                pageByPlayer.remove(playerId);
            }
        } else {
            pages.put(entryId, next);
        }
        return next;
    }

    private void runOnMain(
            CompletableFuture<HubPanelView> future, String entryId, Runnable task) {
        if (!plugin.isEnabled()) {
            future.complete(stoppedView(entryId));
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (RuntimeException ex) {
            future.complete(stoppedView(entryId));
        }
    }

    private static String panelTitle(String entryId) {
        return switch (entryId == null ? "" : entryId) {
            case ENTRY_LIST -> "マイショップ一覧";
            case ENTRY_BROWSE -> "公開ショップ一覧";
            case ENTRY_OP -> "【OP専用】看板店全体リフレッシュ";
            default -> "看板ショップ";
        };
    }

    private static HubPanelView offlineView(String entryId) {
        return HubPanelView.message(
                entryId,
                panelTitle(entryId),
                "看板ショップ",
                "オフライン",
                HubPanelView.TONE_WARN,
                "状態",
                "オフラインです",
                "-",
                "オンライン中に再度お試しください");
    }

    private static HubPanelView stoppedView(String entryId) {
        return HubPanelView.message(
                entryId,
                panelTitle(entryId),
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "看板ショップ",
                "状態",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static ShopViewEntry toViewEntry(ShopRecord shop, int stock, ShopPricing pricing) {
        ShopPricing.Quote quote = pricing.quoteFor(shop);
        int x = shop.hasDistinctSign() ? shop.signX() : shop.chestX();
        int y = shop.hasDistinctSign() ? shop.signY() : shop.chestY();
        int z = shop.hasDistinctSign() ? shop.signZ() : shop.chestZ();
        return new ShopViewEntry(
                shop.shopId(),
                ItemNames.japanese(shop.template()),
                pricing.format(quote),
                shop.mode(),
                stock,
                shop.ownerName(),
                shop.worldName(),
                x,
                y,
                z);
    }

    /** Reads chest stock only when the target chunk is already loaded; never force-loads chunks. */
    static int safeStock(ShopRecord shop) {
        Location loc = shop.chestLocation();
        if (loc == null || loc.getWorld() == null) {
            return -1;
        }
        World world = loc.getWorld();
        if (!world.isChunkLoaded(shop.chestX() >> 4, shop.chestZ() >> 4)) {
            return -1;
        }
        return ShopVisuals.stockForSign(shop);
    }

    static int pageDelta(String actionId) {
        return switch (actionId == null ? "" : actionId) {
            case ACTION_PREV -> -1;
            case ACTION_NEXT -> 1;
            default -> 0;
        };
    }

    static HubPanelView permissionDeniedView(String entryId) {
        return HubPanelView.message(
                entryId,
                panelTitle(entryId),
                "看板ショップ",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                "fugu.signshop.use",
                "看板ショップ情報を閲覧する権限がありません");
    }

    static HubPanelView adminDeniedView() {
        return HubPanelView.message(
                ENTRY_OP,
                "【OP専用】看板店全体リフレッシュ",
                "管理者専用",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                "fugu.signshop.admin",
                "看板店の管理機能を利用する権限がありません");
    }

    static int totalPages(int itemCount) {
        if (itemCount <= 0) {
            return 1;
        }
        return Math.max(1, (itemCount + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    static int clampPage(int page, int totalPages) {
        int max = Math.max(1, totalPages);
        return Math.max(1, Math.min(page, max));
    }

    static HubPanelView buildListView(
            int totalShops,
            int inStockCount,
            int page,
            int totalPages,
            int taxPercent,
            List<ShopViewEntry> pageEntries) {
        return buildListView(
                totalShops,
                inStockCount,
                page,
                totalPages,
                taxPercent,
                pageEntries,
                null,
                false,
                "",
                HubPanelView.TONE_INFO);
    }

    static HubPanelView buildListView(
            int totalShops,
            int inStockCount,
            int page,
            int totalPages,
            int taxPercent,
            List<ShopViewEntry> pageEntries,
            ShopViewEntry selectedShop,
            boolean confirmingRemove,
            String notice,
            String noticeTone) {
        int safePage = clampPage(page, totalPages);
        int safeTotalPages = Math.max(1, totalPages);
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "所有ショップ数", totalShops + "件", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "在庫あり",
                                inStockCount + "件",
                                inStockCount > 0
                                        ? HubPanelView.TONE_OK
                                        : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "ページ",
                                safePage + " / " + safeTotalPages,
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "販売税率", taxPercent + "%", HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows = new ArrayList<>();
        if (pageEntries == null || pageEntries.isEmpty()) {
            rows.add(
                    new HubPanelView.Row(
                            "所有ショップなし",
                            "0件",
                            "チェストを見て商品を持ち、下で価格を入力して「新規出店」を押してください",
                            HubPanelView.TONE_INFO));
        } else {
            for (int i = 0; i < pageEntries.size() && i < PAGE_SIZE; i++) {
                rows.add(toRow(pageEntries.get(i), false, SELECT_ROW_PREFIX + i));
            }
        }

        List<HubPanelView.Section> sections = new ArrayList<>();
        sections.add(new HubPanelView.Section("所有ショップ（クリックで選択）", List.copyOf(rows)));

        if (selectedShop != null) {
            String stockText =
                    selectedShop.stock() < 0
                            ? "未読込チャンク"
                            : (selectedShop.mode() == ShopMode.SELL ? "在庫 " : "買取枠 ")
                                    + selectedShop.stock();
            String coords =
                    selectedShop.worldName()
                            + " "
                            + selectedShop.x()
                            + " "
                            + selectedShop.y()
                            + " "
                            + selectedShop.z();
            List<HubPanelView.Row> detailRows = new ArrayList<>();
            detailRows.add(
                    new HubPanelView.Row(
                            "商品 / モード",
                            selectedShop.itemName() + " [" + selectedShop.mode().label() + "]",
                            "価格: " + selectedShop.formattedPrice() + " ふぐコイン",
                            HubPanelView.TONE_OK));
            detailRows.add(
                    new HubPanelView.Row(
                            "座標 / 在庫",
                            stockText,
                            coords,
                            selectedShop.stock() == 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO));
            if (confirmingRemove) {
                detailRows.add(
                        new HubPanelView.Row(
                                "削除確認",
                                selectedShop.itemName() + " の看板店を削除しますか？",
                                "看板と浮遊表示を削除します（チェストの中身は残ります）",
                                HubPanelView.TONE_DANGER));
            }
            sections.add(new HubPanelView.Section("選択中のショップ", detailRows));
        }

        List<HubPanelView.Action> actions = new ArrayList<>();
        if (confirmingRemove && selectedShop != null) {
            actions.add(
                    new HubPanelView.Action(
                            ACTION_CONFIRM_REMOVE, "削除を確定", HubPanelView.STYLE_DANGER, true));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_CANCEL_CONFIRM, "キャンセル", HubPanelView.STYLE_SECONDARY, true));
        } else {
            actions.addAll(pageActions(safePage, safeTotalPages));
            if (selectedShop != null) {
                actions.add(
                        new HubPanelView.Action(
                                ACTION_TOGGLE_MODE, "販売/買取切替", HubPanelView.STYLE_SECONDARY, true));
                actions.add(
                        new HubPanelView.Action(
                                ACTION_SET_PRICE, "入力価格に変更", HubPanelView.STYLE_PRIMARY, true));
                actions.add(
                        new HubPanelView.Action(
                                ACTION_SET_ORACLE, "Oracle価格化", HubPanelView.STYLE_SECONDARY, true));
                actions.add(
                        new HubPanelView.Action(
                                ACTION_REQ_REMOVE, "店を削除", HubPanelView.STYLE_DANGER, true));
            }
            actions.add(
                    new HubPanelView.Action(
                            ACTION_CREATE_SHOP, "視線先に出店", HubPanelView.STYLE_PRIMARY, true));
        }

        String statusBadge = totalShops == 0 ? "未出店" : totalShops + "件所有";
        String statusTone = totalShops == 0 ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK;

        return new HubPanelView(
                ENTRY_LIST,
                "マイショップ一覧",
                "所有している看板ショップ（クリックで編集・新規出店も可能）",
                statusBadge,
                statusTone,
                metrics,
                sections,
                actions,
                notice,
                noticeTone,
                false,
                new HubPanelView.Input(
                        "価格（例: 100）または oracle", "", HubPanelView.Input.MODE_TEXT, 32));
    }

    static HubPanelView buildBrowseView(
            int totalShops,
            int page,
            int totalPages,
            int taxPercent,
            List<ShopViewEntry> pageEntries) {
        return buildBrowseView(
                totalShops,
                totalShops,
                page,
                totalPages,
                taxPercent,
                pageEntries,
                "",
                "",
                HubPanelView.TONE_INFO);
    }

    static HubPanelView buildBrowseView(
            int matchedShops,
            int allShops,
            int page,
            int totalPages,
            int taxPercent,
            List<ShopViewEntry> pageEntries,
            String query,
            String notice,
            String noticeTone) {
        int safePage = clampPage(page, totalPages);
        int safeTotalPages = Math.max(1, totalPages);
        String cleanQuery = query == null ? "" : query.trim();
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                cleanQuery.isEmpty() ? "公開ショップ数" : "一致ショップ",
                                matchedShops + "件",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "表示ページ",
                                safePage + " / " + safeTotalPages,
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "販売税率", taxPercent + "%", HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows = new ArrayList<>();
        if (pageEntries == null || pageEntries.isEmpty()) {
            rows.add(
                    new HubPanelView.Row(
                            "公開ショップなし",
                            "0件",
                            cleanQuery.isEmpty()
                                    ? "現在登録されている公開看板ショップはありません"
                                    : "「" + cleanQuery + "」に一致する看板ショップはありません",
                            HubPanelView.TONE_INFO));
        } else {
            for (ShopViewEntry entry : pageEntries) {
                rows.add(toRow(entry, true, ""));
            }
        }

        List<HubPanelView.Action> actions = new ArrayList<>();
        actions.addAll(pageActions(safePage, safeTotalPages));
        actions.add(
                new HubPanelView.Action(
                        ACTION_SEARCH_APPLY, "検索", HubPanelView.STYLE_PRIMARY, true));
        actions.add(
                new HubPanelView.Action(
                        ACTION_SEARCH_CLEAR, "クリア", HubPanelView.STYLE_SECONDARY, !cleanQuery.isEmpty()));

        String statusBadge = matchedShops == 0 ? "該当なし" : matchedShops + "件公開";
        String statusTone = matchedShops == 0 ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK;
        String subtitle =
                cleanQuery.isEmpty()
                        ? "ワールド内の看板ショップ（1ページ " + PAGE_SIZE + "件）"
                        : "検索中: 「" + cleanQuery + "」（全 " + allShops + "件中 " + matchedShops + "件）";

        return new HubPanelView(
                ENTRY_BROWSE,
                "公開ショップ一覧",
                subtitle,
                statusBadge,
                statusTone,
                metrics,
                List.of(new HubPanelView.Section("公開ショップ", List.copyOf(rows))),
                actions,
                notice,
                noticeTone,
                false,
                new HubPanelView.Input(
                        "商品名や店主名で検索", cleanQuery, HubPanelView.Input.MODE_TEXT, 48));
    }

    static HubPanelView buildOpView(
            int total,
            int sellCount,
            int buyCount,
            int oracleCount,
            boolean readOnly,
            boolean confirmingRefresh,
            String notice,
            String noticeTone) {
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("総看板店数", total + "件", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("販売店", sellCount + "件", HubPanelView.TONE_OK),
                        new HubPanelView.Metric("買取店", buyCount + "件", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("Oracle連動", oracleCount + "件", HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows = new ArrayList<>();
        rows.add(
                new HubPanelView.Row(
                        "登録状況",
                        "販売 " + sellCount + "件 / 買取 " + buyCount + "件",
                        "Oracle価格連動: " + oracleCount + "件 / 手動価格: " + Math.max(0, total - oracleCount) + "件",
                        HubPanelView.TONE_INFO));
        rows.add(
                new HubPanelView.Row(
                        "データストア状態",
                        readOnly ? "読み取り専用" : "正常（書込可）",
                        readOnly ? "shops.yml が読込エラーのため読み取り専用です" : "shops.yml は正常に保存されます",
                        readOnly ? HubPanelView.TONE_DANGER : HubPanelView.TONE_OK));
        if (confirmingRefresh) {
            rows.add(
                    new HubPanelView.Row(
                            "再構築確認",
                            "全 " + total + "件の看板と浮遊表示を再生成します",
                            "よろしければ「リフレッシュ確定」を押してください",
                            HubPanelView.TONE_WARN));
        }

        List<HubPanelView.Action> actions =
                confirmingRefresh
                        ? List.of(
                                new HubPanelView.Action(
                                        ACTION_CONFIRM_REFRESH, "リフレッシュ確定", HubPanelView.STYLE_DANGER, true),
                                new HubPanelView.Action(
                                        ACTION_CANCEL_CONFIRM, "キャンセル", HubPanelView.STYLE_SECONDARY, true))
                        : List.of(
                                new HubPanelView.Action(
                                        ACTION_REQ_REFRESH, "全看板店リフレッシュ", HubPanelView.STYLE_PRIMARY, true));

        return new HubPanelView(
                ENTRY_OP,
                "【OP専用】看板店全体リフレッシュ",
                "サーバー内すべての看板店の内訳確認と表示再構築",
                readOnly ? "読取専用" : total + "件稼働",
                readOnly ? HubPanelView.TONE_DANGER : HubPanelView.TONE_OK,
                metrics,
                List.of(new HubPanelView.Section("全体ステータス", rows)),
                actions,
                notice,
                noticeTone,
                false);
    }

    private static List<HubPanelView.Action> pageActions(int page, int totalPages) {
        return List.of(
                new HubPanelView.Action(
                        ACTION_PREV, "前のページ", HubPanelView.STYLE_SECONDARY, page > 1),
                new HubPanelView.Action(
                        ACTION_NEXT, "次のページ", HubPanelView.STYLE_PRIMARY, page < totalPages));
    }

    private static HubPanelView.Row toRow(ShopViewEntry entry, boolean includeOwner, String actionId) {
        boolean sell = entry.mode() == ShopMode.SELL;
        String stockText;
        String tone;
        if (entry.stock() < 0) {
            stockText = "未読込チャンク";
            tone = HubPanelView.TONE_INFO;
        } else if (entry.stock() == 0) {
            stockText = sell ? "在庫 0（売り切れ）" : "買取枠 0（満杯）";
            tone = HubPanelView.TONE_WARN;
        } else {
            stockText = (sell ? "在庫 " : "買取枠 ") + entry.stock();
            tone = HubPanelView.TONE_OK;
        }
        String coords = entry.worldName() + " " + entry.x() + " " + entry.y() + " " + entry.z();
        String subtext =
                includeOwner
                        ? stockText + " / 店主: " + entry.ownerName() + " / " + coords
                        : stockText + " / " + coords;
        return new HubPanelView.Row(
                entry.itemName() + " [" + entry.mode().label() + "]",
                entry.formattedPrice() + " ふぐコイン",
                subtext,
                tone,
                actionId);
    }
}
