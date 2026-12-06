package dev.fugu.servershop;

import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/** Inline companion panel provider for {@code shop_search} and {@code op_price}. */
public final class ServerShopHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_SEARCH = "shop_search";
    public static final String ENTRY_OP_PRICE = "op_price";

    public static final String PERM_USE = "fugu.servershop.use";
    public static final String PERM_ADMIN = "fugu.servershop.admin";

    public static final String ACT_SEARCH_GO = "search_go";
    public static final String ACT_SEARCH_CLEAR = "search_clear";
    public static final String ACT_OPEN_GUI = "open_gui";
    public static final String ACT_OPEN_SHOP_SEARCH = "open_shop_search";
    public static final String ACT_REQ_RESET_TARGET = "req_reset_target";
    public static final String ACT_CONFIRM_RESET = "confirm_reset";
    public static final String ACT_REQ_RESET_ALL = "req_reset_all";
    public static final String ACT_CONFIRM_RESET_ALL = "confirm_reset_all";
    public static final String ACT_CANCEL_CONFIRM = "cancel_confirm";

    static final int MAX_SEARCH_ROWS = 16;
    private static final int MAX_TRACKED_PLAYERS = 2048;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_SEARCH, ENTRY_OP_PRICE);
    private static final DateTimeFormatter TOKYO_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of("Asia/Tokyo"));

    record SearchRow(
            String label,
            String materialName,
            String buyPrice,
            String sellPrice,
            boolean sellable,
            String source) {}

    record PendingReset(String target, boolean all) {}

    interface Runtime {
        boolean isEnabled();

        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        boolean isOnline(UUID playerId);

        boolean hasPermission(UUID playerId, String permission);

        List<SearchRow> searchCatalog(String query);

        void openShopSearch(UUID playerId, String query);

        PriceOracleService oracle();
    }

    private final Runtime runtime;
    private final Map<UUID, String> searchQueryByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, PendingReset> pendingResetByPlayer = new ConcurrentHashMap<>();

    public ServerShopHubPanelProvider(
            FuguServerShopPlugin plugin, ShopCatalog catalog, ShopPricing pricing, ShopGui gui) {
        this(
                new PluginRuntime(
                        Objects.requireNonNull(plugin, "plugin"),
                        Objects.requireNonNull(catalog, "catalog"),
                        Objects.requireNonNull(pricing, "pricing"),
                        Objects.requireNonNull(gui, "gui")));
    }

    ServerShopHubPanelProvider(Runtime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED;
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        return dispatch(request, false);
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        return dispatch(request, true);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        searchQueryByPlayer.remove(id);
        pendingResetByPlayer.remove(id);
    }

    public void clearState() {
        searchQueryByPlayer.clear();
        pendingResetByPlayer.clear();
    }

    private CompletableFuture<HubPanelView> dispatch(HubPanelRequest request, boolean isAction) {
        if (!runtime.isEnabled()) {
            return CompletableFuture.completedFuture(stoppedView(request.entryId()));
        }
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        Runnable task = () -> future.complete(handleOnMain(request, isAction));
        if (runtime.isPrimaryThread()) {
            task.run();
            return future;
        }
        try {
            runtime.runOnMain(task);
        } catch (RuntimeException ex) {
            future.complete(stoppedView(request.entryId()));
        }
        return future;
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        String entryId = request.entryId();
        UUID playerId = request.playerId();
        if (!runtime.isOnline(playerId)) {
            return offlineView(entryId);
        }
        if (ENTRY_SEARCH.equals(entryId)) {
            if (!runtime.hasPermission(playerId, PERM_USE)) {
                return permissionDeniedView(ENTRY_SEARCH, PERM_USE);
            }
            return handleSearch(playerId, request, isAction);
        }
        if (ENTRY_OP_PRICE.equals(entryId)) {
            if (!runtime.hasPermission(playerId, PERM_ADMIN)) {
                return permissionDeniedView(ENTRY_OP_PRICE, PERM_ADMIN);
            }
            return handleOpPrice(playerId, request, isAction);
        }
        return HubPanelView.message(
                entryId,
                "サーバーショップ",
                "",
                "不明",
                HubPanelView.TONE_WARN,
                "エラー",
                "未対応項目",
                entryId,
                "この項目はサポートされていません");
    }

    private HubPanelView handleSearch(UUID playerId, HubPanelRequest request, boolean isAction) {
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (isAction && request.hasAction()) {
            String action = request.actionId();
            if (ACT_SEARCH_GO.equals(action)) {
                String q = request.input() == null ? "" : request.input().trim();
                if (q.isEmpty()) {
                    searchQueryByPlayer.remove(playerId);
                    notice = "検索キーワードを入力してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    boundMap(searchQueryByPlayer, playerId);
                    searchQueryByPlayer.put(playerId, q);
                    notice = "検索: " + q;
                }
            } else if (ACT_SEARCH_CLEAR.equals(action)) {
                searchQueryByPlayer.remove(playerId);
                notice = "検索条件をクリアしました";
            } else if (ACT_OPEN_GUI.equals(action) || ACT_OPEN_SHOP_SEARCH.equals(action)) {
                String q = request.hasInput() ? request.input().trim() : searchQueryByPlayer.getOrDefault(playerId, "");
                if (!q.isEmpty()) {
                    boundMap(searchQueryByPlayer, playerId);
                    searchQueryByPlayer.put(playerId, q);
                }
                runtime.openShopSearch(playerId, q);
                notice = q.isEmpty() ? "サーバーショップを開きました" : "「" + q + "」の検索GUIを開きました";
                noticeTone = HubPanelView.TONE_OK;
            }
        }
        String query = searchQueryByPlayer.getOrDefault(playerId, "");
        List<SearchRow> results = query.isEmpty() ? List.of() : runtime.searchCatalog(query);
        return buildSearchView(query, results, notice, noticeTone);
    }

    private HubPanelView handleOpPrice(UUID playerId, HubPanelRequest request, boolean isAction) {
        PriceOracleService oracle = runtime.oracle();
        if (oracle == null) {
            return HubPanelView.message(
                    ENTRY_OP_PRICE,
                    "【OP専用】ショップ基準価格リセット",
                    "Oracle価格管理",
                    "未稼働",
                    HubPanelView.TONE_WARN,
                    "サービス未接続",
                    "PriceOracleService",
                    "取得不可",
                    "FuguCore が有効になるまでお待ちください");
        }
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (isAction && request.hasAction()) {
            String action = request.actionId();
            if (ACT_CANCEL_CONFIRM.equals(action)) {
                pendingResetByPlayer.remove(playerId);
                notice = "リセット確認をキャンセルしました";
            } else if (ACT_REQ_RESET_ALL.equals(action)) {
                boundMap(pendingResetByPlayer, playerId);
                pendingResetByPlayer.put(playerId, new PendingReset("--all", true));
                notice = "全基準価格へのリセットを確認してください";
                noticeTone = HubPanelView.TONE_WARN;
            } else if (ACT_REQ_RESET_TARGET.equals(action)) {
                String target = request.input() == null ? "" : request.input().trim();
                if (target.isEmpty()) {
                    notice = "アイテムID または --all を入力してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if ("--all".equalsIgnoreCase(target) || "all".equalsIgnoreCase(target)) {
                    boundMap(pendingResetByPlayer, playerId);
                    pendingResetByPlayer.put(playerId, new PendingReset("--all", true));
                    notice = "全基準価格へのリセットを確認してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (!existsInBaseTable(oracle.baseTable(), target)) {
                    notice = "基準表に無いアイテムです: " + target;
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    boundMap(pendingResetByPlayer, playerId);
                    pendingResetByPlayer.put(playerId, new PendingReset(target, false));
                    notice = target + " の基準価格リセットを確認してください";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            } else if (ACT_CONFIRM_RESET.equals(action) || ACT_CONFIRM_RESET_ALL.equals(action)) {
                PendingReset pending = pendingResetByPlayer.remove(playerId);
                if (!runtime.hasPermission(playerId, PERM_ADMIN)) {
                    return permissionDeniedView(ENTRY_OP_PRICE, PERM_ADMIN);
                }
                if (pending == null) {
                    notice = "先にリセット対象を指定して確認を開始してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (ACT_CONFIRM_RESET_ALL.equals(action) && !pending.all()) {
                    notice = "確認状態が一致しないため中止しました";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    try {
                        PriceOracleService.TableReset res = oracle.resetToTable(pending.target());
                        if (res.written() < 1) {
                            notice = "表に無いアイテムです: " + pending.target();
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            String until = TOKYO_TIME.format(Instant.ofEpochSecond(res.pausedUntilEpochSec()));
                            notice = "基準表へリセットしました（" + res.written() + "件 / 自動調整停止: " + until + " まで）";
                            noticeTone = HubPanelView.TONE_OK;
                        }
                    } catch (RuntimeException ex) {
                        notice = "値段表へ戻せませんでした";
                        noticeTone = HubPanelView.TONE_DANGER;
                    }
                }
            }
        }
        List<PriceOracleService.Quote> quotes = safeQuotes(oracle);
        List<PriceOracleService.BasePrice> baseTable = safeBaseTable(oracle);
        long pausedUntil = oracle.jevPausedUntilEpochSec();
        return buildOpPriceView(
                quotes.size(),
                baseTable.size(),
                pausedUntil,
                quotes,
                pendingResetByPlayer.get(playerId),
                notice,
                noticeTone);
    }

    static boolean existsInBaseTable(List<PriceOracleService.BasePrice> baseTable, String rawTarget) {
        if (baseTable == null || rawTarget == null || rawTarget.isBlank()) {
            return false;
        }
        String normalized = rawTarget.trim().toLowerCase(Locale.ROOT);
        String withPrefix = normalized.contains(":") ? normalized : "minecraft:" + normalized;
        for (PriceOracleService.BasePrice row : baseTable) {
            if (row == null || row.targetId() == null) {
                continue;
            }
            String tid = row.targetId().toLowerCase(Locale.ROOT);
            if (tid.equals(normalized) || tid.equals(withPrefix)) {
                return true;
            }
        }
        return false;
    }

    static HubPanelView buildSearchView(
            String query, List<SearchRow> results, String notice, String noticeTone) {
        String cleanQuery = query == null ? "" : query.trim();
        List<SearchRow> list = results == null ? List.of() : results;
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "検索語", cleanQuery.isEmpty() ? "未入力" : cleanQuery, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "一致数",
                                list.size() + "件",
                                list.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK));

        List<HubPanelView.Row> rows = new ArrayList<>();
        if (cleanQuery.isEmpty()) {
            rows.add(
                    new HubPanelView.Row(
                            "商品名で検索",
                            "未入力",
                            "下の欄に「ダイヤ」「iron」「鉱石」などを入力して「検索」を押してください",
                            HubPanelView.TONE_INFO));
        } else if (list.isEmpty()) {
            rows.add(
                    new HubPanelView.Row(
                            "該当なし",
                            "0件",
                            "「" + cleanQuery + "」に一致する商品は見つかりませんでした",
                            HubPanelView.TONE_WARN));
        } else {
            int limit = Math.min(list.size(), MAX_SEARCH_ROWS);
            for (int i = 0; i < limit; i++) {
                SearchRow item = list.get(i);
                String sellText = item.sellable() ? "売 " + item.sellPrice() : "買取不可";
                rows.add(
                        new HubPanelView.Row(
                                item.label() + " (" + item.materialName() + ")",
                                "買 " + item.buyPrice() + " / " + sellText,
                                "クリックで /shop 検索GUIを開く（" + item.source() + "）",
                                item.sellable() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                                ACT_OPEN_SHOP_SEARCH));
            }
        }

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(ACT_SEARCH_GO, "検索", HubPanelView.STYLE_PRIMARY, true),
                        new HubPanelView.Action(
                                ACT_SEARCH_CLEAR, "クリア", HubPanelView.STYLE_SECONDARY, !cleanQuery.isEmpty()),
                        new HubPanelView.Action(
                                ACT_OPEN_GUI, "ショップGUIを開く", HubPanelView.STYLE_PRIMARY, true));

        return new HubPanelView(
                ENTRY_SEARCH,
                "ショップ検索",
                "売買価格を検索し、クリックでサーバーショップGUIを直接開けます",
                cleanQuery.isEmpty() ? "検索待ち" : list.size() + "件一致",
                list.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK,
                metrics,
                List.of(new HubPanelView.Section("検索結果（クリックでGUIを開く）", rows)),
                actions,
                notice,
                noticeTone,
                false,
                new HubPanelView.Input(
                        "商品名を入力（例: ダイヤ / iron）", cleanQuery, HubPanelView.Input.MODE_TEXT, 48));
    }

    static HubPanelView buildOpPriceView(
            int quoteCount,
            int baseCount,
            long pausedUntilEpochSec,
            List<PriceOracleService.Quote> quotes,
            PendingReset pending,
            String notice,
            String noticeTone) {
        long nowSec = Instant.now().getEpochSecond();
        boolean paused = pausedUntilEpochSec > nowSec;
        String pauseText = paused ? TOKYO_TIME.format(Instant.ofEpochSecond(pausedUntilEpochSec)) + " まで停止" : "稼働中";

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("Oracle件数", quoteCount + "件", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("基準表件数", baseCount + "件", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "自動JEV調整", pauseText, paused ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));

        List<HubPanelView.Row> rows = new ArrayList<>();
        rows.add(
                new HubPanelView.Row(
                        "Oracle 状態",
                        "登録 " + quoteCount + "品目 / 基準表 " + baseCount + "品目",
                        "リセットすると次の 02:00 JST まで自動価格調整が停止します",
                        HubPanelView.TONE_INFO));
        if (quotes != null && !quotes.isEmpty()) {
            int sampleLimit = Math.min(6, quotes.size());
            for (int i = 0; i < sampleLimit; i++) {
                PriceOracleService.Quote q = quotes.get(i);
                rows.add(
                        new HubPanelView.Row(
                                q.targetId(),
                                String.format(Locale.ROOT, "%.2f コイン", q.price()),
                                "ver=" + q.version() + " / proposal=" + (q.lastProposalId() == null ? "-" : q.lastProposalId()),
                                HubPanelView.TONE_INFO));
            }
        }
        if (pending != null) {
            rows.add(
                    new HubPanelView.Row(
                            "リセット確認",
                            pending.all() ? "全基準表（" + baseCount + "件）をリセットします" : pending.target() + " を基準価格へ戻します",
                            "実行すると 02:00 JST まで自動調整が止まります",
                            HubPanelView.TONE_DANGER));
        }

        List<HubPanelView.Action> actions;
        if (pending != null) {
            actions =
                    List.of(
                            new HubPanelView.Action(
                                    pending.all() ? ACT_CONFIRM_RESET_ALL : ACT_CONFIRM_RESET,
                                    pending.all() ? "全件リセット確定" : "対象リセット確定",
                                    HubPanelView.STYLE_DANGER,
                                    true),
                            new HubPanelView.Action(
                                    ACT_CANCEL_CONFIRM, "キャンセル", HubPanelView.STYLE_SECONDARY, true));
        } else {
            actions =
                    List.of(
                            new HubPanelView.Action(
                                    ACT_REQ_RESET_TARGET, "入力対象をリセット", HubPanelView.STYLE_PRIMARY, true),
                            new HubPanelView.Action(
                                    ACT_REQ_RESET_ALL, "全件リセット (--all)", HubPanelView.STYLE_DANGER, true));
        }

        return new HubPanelView(
                ENTRY_OP_PRICE,
                "【OP専用】ショップ基準価格リセット",
                "保存されている Oracle 価格を基準表へリセットします",
                paused ? "JEV停止中" : "通常稼働",
                paused ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK,
                metrics,
                List.of(new HubPanelView.Section("Oracle 価格管理", rows)),
                actions,
                notice,
                noticeTone,
                false,
                new HubPanelView.Input(
                        "対象アイテムID または --all",
                        pending == null ? "" : pending.target(),
                        HubPanelView.Input.MODE_TEXT,
                        48));
    }

    private static List<PriceOracleService.Quote> safeQuotes(PriceOracleService oracle) {
        List<PriceOracleService.Quote> list = oracle.listQuotes();
        return list == null ? List.of() : list;
    }

    private static List<PriceOracleService.BasePrice> safeBaseTable(PriceOracleService oracle) {
        List<PriceOracleService.BasePrice> list = oracle.baseTable();
        return list == null ? List.of() : list;
    }

    private static <K, V> void boundMap(Map<K, V> map, K key) {
        if (map.size() > MAX_TRACKED_PLAYERS && !map.containsKey(key)) {
            map.clear();
        }
    }

    static HubPanelView permissionDeniedView(String entryId, String permission) {
        return HubPanelView.message(
                entryId,
                ENTRY_OP_PRICE.equals(entryId) ? "【OP専用】ショップ基準価格リセット" : "ショップ検索",
                "サーバーショップ",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                permission,
                "この操作を行う権限がありません");
    }

    private static HubPanelView offlineView(String entryId) {
        return HubPanelView.message(
                entryId,
                ENTRY_OP_PRICE.equals(entryId) ? "【OP専用】ショップ基準価格リセット" : "ショップ検索",
                "サーバーショップ",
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
                "サーバーショップ",
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "サーバーショップ",
                "状態",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static final class PluginRuntime implements Runtime {
        private final FuguServerShopPlugin plugin;
        private final ShopCatalog catalog;
        private final ShopPricing pricing;
        private final ShopGui gui;

        PluginRuntime(
                FuguServerShopPlugin plugin,
                ShopCatalog catalog,
                ShopPricing pricing,
                ShopGui gui) {
            this.plugin = plugin;
            this.catalog = catalog;
            this.pricing = pricing;
            this.gui = gui;
        }

        @Override
        public boolean isEnabled() {
            return plugin.isEnabled();
        }

        @Override
        public boolean isPrimaryThread() {
            return Bukkit.isPrimaryThread();
        }

        @Override
        public void runOnMain(Runnable task) {
            Bukkit.getScheduler().runTask(plugin, task);
        }

        @Override
        public boolean isOnline(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline();
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission(permission);
        }

        @Override
        public List<SearchRow> searchCatalog(String query) {
            List<Material> matches = ShopSearch.search(catalog, query);
            List<SearchRow> out = new ArrayList<>();
            for (Material mat : matches) {
                if (out.size() >= MAX_SEARCH_ROWS) {
                    break;
                }
                ShopPricing.Quote q = pricing.quote(mat);
                boolean sellable = "oracle".equals(q.source()) && q.sellMinor() > 0L;
                out.add(
                        new SearchRow(
                                ShopSearch.displayName(mat),
                                mat.name().toLowerCase(Locale.ROOT),
                                pricing.formatMinor(q.buyMinor()),
                                sellable ? pricing.formatMinor(q.sellMinor()) : "-",
                                sellable,
                                q.source()));
            }
            return out;
        }

        @Override
        public void openShopSearch(UUID playerId, String query) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return;
            }
            if (query == null || query.isBlank()) {
                gui.open(player, ShopGui.Mode.BUY);
            } else {
                gui.openSearch(player, query, ShopGui.Mode.BUY);
            }
        }

        @Override
        public PriceOracleService oracle() {
            return Bukkit.getServicesManager().load(PriceOracleService.class);
        }
    }
}
