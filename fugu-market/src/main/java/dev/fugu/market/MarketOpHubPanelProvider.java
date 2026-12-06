package dev.fugu.market;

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
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/** Inline companion panel provider for {@code op_market} (OP only). */
public final class MarketOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_market";
    public static final String PERMISSION = "fugu.market.admin";

    public static final String ACT_REQ_TICK = "req_tick";
    public static final String ACT_CONFIRM_TICK = "confirm_tick";
    public static final String ACT_REQ_FETCH = "req_fetch";
    public static final String ACT_CONFIRM_FETCH = "confirm_fetch";
    public static final String ACT_RESUME_TICKER = "resume_ticker";
    public static final String ACT_REQ_BAND = "req_band";
    public static final String ACT_CONFIRM_BAND = "confirm_band";
    public static final String ACT_CLEAR_FX = "clear_fx";
    public static final String ACT_SET_FX = "set_fx";
    public static final String ACT_CANCEL_CONFIRM = "cancel_confirm";

    private static final int MAX_TRACKED_PLAYERS = 2048;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);
    private static final DateTimeFormatter TOKYO_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of("Asia/Tokyo"));

    enum PendingKind {
        TICK,
        FETCH,
        BAND
    }

    record PendingOp(PendingKind kind, String ticker) {}

    record HaltedTicker(String id, String name, String reason, String untilText) {}

    interface Runtime {
        boolean isEnabled();

        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        boolean isOnline(UUID playerId);

        boolean hasPermission(UUID playerId);

        MarketBook book();

        MarketRules rules();

        boolean allowAdminPrice();

        void saveBook();

        void requestTick();

        void requestFetch();
    }

    private final Runtime runtime;
    private final Map<UUID, PendingOp> pendingByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, String> lastInputByPlayer = new ConcurrentHashMap<>();

    public MarketOpHubPanelProvider(
            FuguMarketPlugin plugin,
            MarketBroker broker,
            MarketSettings settings,
            Runnable requestTick,
            Runnable requestFetch) {
        this(
                new PluginRuntime(
                        Objects.requireNonNull(plugin, "plugin"),
                        Objects.requireNonNull(broker, "broker"),
                        Objects.requireNonNull(settings, "settings"),
                        Objects.requireNonNull(requestTick, "requestTick"),
                        Objects.requireNonNull(requestFetch, "requestFetch")));
    }

    MarketOpHubPanelProvider(Runtime runtime) {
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
        pendingByPlayer.remove(id);
        lastInputByPlayer.remove(id);
    }

    public void clearState() {
        pendingByPlayer.clear();
        lastInputByPlayer.clear();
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
        if (!ENTRY_ID.equals(request.entryId())) {
            return HubPanelView.message(
                    request.entryId(),
                    "【OP専用】株・為替マーケット管理",
                    "",
                    "不明",
                    HubPanelView.TONE_WARN,
                    "エラー",
                    "未対応項目",
                    request.entryId(),
                    "この項目はサポートされていません");
        }
        UUID playerId = request.playerId();
        if (!runtime.isOnline(playerId)) {
            return offlineView();
        }
        if (!runtime.hasPermission(playerId)) {
            return permissionDeniedView();
        }
        MarketBook book = runtime.book();
        if (book == null) {
            return stoppedView(ENTRY_ID);
        }

        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        long now = System.currentTimeMillis();
        if (isAction && request.hasAction()) {
            String rawInput = request.input() == null ? "" : request.input().trim();
            if (!rawInput.isEmpty()) {
                boundMap(lastInputByPlayer, playerId);
                lastInputByPlayer.put(playerId, rawInput);
            }
            ActionOutcome outcome = handleAction(playerId, book, request.actionId(), rawInput, now);
            notice = outcome.notice();
            noticeTone = outcome.tone();
        }

        List<HaltedTicker> halted = collectHalted(book, now);
        return buildView(
                book.escrowMinor(),
                book.issuedMinor(),
                book.openCost(),
                runtime.allowAdminPrice(),
                halted,
                pendingByPlayer.get(playerId),
                lastInputByPlayer.getOrDefault(playerId, ""),
                notice,
                noticeTone);
    }

    private record ActionOutcome(String notice, String tone) {}

    private ActionOutcome handleAction(
            UUID playerId, MarketBook book, String action, String rawInput, long now) {
        if (ACT_CANCEL_CONFIRM.equals(action)) {
            pendingByPlayer.remove(playerId);
            return new ActionOutcome("操作確認をキャンセルしました", HubPanelView.TONE_INFO);
        }
        if (ACT_REQ_TICK.equals(action)) {
            boundMap(pendingByPlayer, playerId);
            pendingByPlayer.put(playerId, new PendingOp(PendingKind.TICK, ""));
            return new ActionOutcome("架空銘柄の強制ティック実行を確認してください", HubPanelView.TONE_WARN);
        }
        if (ACT_CONFIRM_TICK.equals(action)) {
            PendingOp pending = pendingByPlayer.remove(playerId);
            if (pending == null || pending.kind() != PendingKind.TICK) {
                return new ActionOutcome("確認状態が見つかりません", HubPanelView.TONE_WARN);
            }
            runtime.requestTick();
            return new ActionOutcome(MarketTexts.adminTick(), HubPanelView.TONE_OK);
        }
        if (ACT_REQ_FETCH.equals(action)) {
            boundMap(pendingByPlayer, playerId);
            pendingByPlayer.put(playerId, new PendingOp(PendingKind.FETCH, ""));
            return new ActionOutcome("公式為替レートの強制取得を確認してください", HubPanelView.TONE_WARN);
        }
        if (ACT_CONFIRM_FETCH.equals(action)) {
            PendingOp pending = pendingByPlayer.remove(playerId);
            if (pending == null || pending.kind() != PendingKind.FETCH) {
                return new ActionOutcome("確認状態が見つかりません", HubPanelView.TONE_WARN);
            }
            runtime.requestFetch();
            return new ActionOutcome(MarketTexts.adminFetch(), HubPanelView.TONE_OK);
        }
        if (ACT_RESUME_TICKER.equals(action)) {
            pendingByPlayer.remove(playerId);
            MarketCatalog.Def def = MarketCatalog.find(rawInput);
            if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
                return new ActionOutcome(MarketTexts.adminFictionOnly(), HubPanelView.TONE_WARN);
            }
            if (!book.clearBandHalt(def.id(), now)) {
                return new ActionOutcome(MarketTexts.notHalted(), HubPanelView.TONE_WARN);
            }
            runtime.saveBook();
            return new ActionOutcome(MarketTexts.adminResumed(def.name()), HubPanelView.TONE_OK);
        }
        if (ACT_REQ_BAND.equals(action)) {
            MarketCatalog.Def def = MarketCatalog.find(rawInput);
            if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
                return new ActionOutcome(MarketTexts.adminFictionOnly(), HubPanelView.TONE_WARN);
            }
            boundMap(pendingByPlayer, playerId);
            pendingByPlayer.put(playerId, new PendingOp(PendingKind.BAND, def.id()));
            return new ActionOutcome(def.name() + " を値幅端へ移動する確認をしてください", HubPanelView.TONE_WARN);
        }
        if (ACT_CONFIRM_BAND.equals(action)) {
            PendingOp pending = pendingByPlayer.remove(playerId);
            if (pending == null || pending.kind() != PendingKind.BAND) {
                return new ActionOutcome("確認状態が見つかりません", HubPanelView.TONE_WARN);
            }
            MarketCatalog.Def def = MarketCatalog.find(pending.ticker());
            if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
                return new ActionOutcome(MarketTexts.adminFictionOnly(), HubPanelView.TONE_WARN);
            }
            book.move(def.id(), 100_000, now, MarketDay.dayKey(now), runtime.rules());
            MarketBook.Inst inst = book.instrument(def.id());
            if (inst == null || inst.bandHaltUntilMs <= now) {
                return new ActionOutcome(MarketTexts.adminBandMiss(), HubPanelView.TONE_WARN);
            }
            runtime.saveBook();
            return new ActionOutcome(MarketTexts.adminBand(def.name()), HubPanelView.TONE_OK);
        }
        if (ACT_CLEAR_FX.equals(action)) {
            pendingByPlayer.remove(playerId);
            if (!runtime.allowAdminPrice()) {
                return new ActionOutcome(MarketTexts.adminOff(), HubPanelView.TONE_WARN);
            }
            MarketCatalog.Def def = MarketCatalog.find(rawInput);
            if (def == null || def.kind() == MarketCatalog.Kind.FICTION) {
                return new ActionOutcome(MarketTexts.adminFxOnly(), HubPanelView.TONE_WARN);
            }
            if (!book.clearAdmin(def.id(), now, runtime.rules())) {
                return new ActionOutcome("検証用価格は設定されていません: " + def.name(), HubPanelView.TONE_WARN);
            }
            runtime.saveBook();
            return new ActionOutcome(MarketTexts.adminClear(def.name()), HubPanelView.TONE_OK);
        }
        if (ACT_SET_FX.equals(action)) {
            pendingByPlayer.remove(playerId);
            if (!runtime.allowAdminPrice()) {
                return new ActionOutcome(MarketTexts.adminOff(), HubPanelView.TONE_WARN);
            }
            String[] parts = rawInput.split("\\s+");
            if (parts.length != 2) {
                return new ActionOutcome("入力例: USDJPY 155.0", HubPanelView.TONE_WARN);
            }
            MarketCatalog.Def def = MarketCatalog.find(parts[0]);
            if (def == null || def.kind() == MarketCatalog.Kind.FICTION) {
                return new ActionOutcome(MarketTexts.adminFxOnly(), HubPanelView.TONE_WARN);
            }
            try {
                MarketMath.scaleRate(parts[1]);
            } catch (RuntimeException ex) {
                return new ActionOutcome("為替レートが不正です: " + parts[1], HubPanelView.TONE_WARN);
            }
            if (!book.adminFx(def.id(), parts[1], now, runtime.rules())) {
                return new ActionOutcome(MarketTexts.adminFxOnly(), HubPanelView.TONE_WARN);
            }
            runtime.saveBook();
            return new ActionOutcome(MarketTexts.adminSet(def.name(), parts[1]), HubPanelView.TONE_OK);
        }
        return new ActionOutcome("不明な操作です", HubPanelView.TONE_WARN);
    }

    static List<HaltedTicker> collectHalted(MarketBook book, long nowMs) {
        List<HaltedTicker> out = new ArrayList<>();
        for (MarketCatalog.Def def : MarketCatalog.ALL) {
            MarketBook.Inst inst = book.instrument(def.id());
            if (inst == null) {
                continue;
            }
            if (def.kind() == MarketCatalog.Kind.FICTION && inst.bandHaltUntilMs > nowMs) {
                String until = TOKYO_TIME.format(Instant.ofEpochMilli(inst.bandHaltUntilMs));
                out.add(new HaltedTicker(def.id(), def.name(), "値幅制限停止", until + " まで"));
            } else if (inst.halted) {
                out.add(new HaltedTicker(def.id(), def.name(), "急変停止 (FX)", "次回更新/手動設定まで"));
            }
        }
        return out;
    }

    static HubPanelView buildView(
            long escrowMinor,
            long issuedMinor,
            long openCostMinor,
            boolean allowAdminPrice,
            List<HaltedTicker> halted,
            PendingOp pending,
            String inputValue,
            String notice,
            String noticeTone) {
        List<HaltedTicker> haltedList = halted == null ? List.of() : halted;
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "市場預かり残高", MarketMath.formatMinor(escrowMinor), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "本日発行額", MarketMath.formatMinor(issuedMinor), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "建玉総額", MarketMath.formatMinor(openCostMinor), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "停止中銘柄",
                                haltedList.size() + "件",
                                haltedList.isEmpty() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));

        List<HubPanelView.Row> statusRows = new ArrayList<>();
        statusRows.add(
                new HubPanelView.Row(
                        "預かり / 本日発行",
                        MarketMath.formatMinor(escrowMinor) + " / " + MarketMath.formatMinor(issuedMinor),
                        "建玉総額: " + MarketMath.formatMinor(openCostMinor) + " コイン",
                        HubPanelView.TONE_INFO));
        statusRows.add(
                new HubPanelView.Row(
                        "検証用FX上書き",
                        allowAdminPrice ? "許可" : "無効",
                        "銘柄ID例: " + MarketCatalog.ids(),
                        allowAdminPrice ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
        if (pending != null) {
            String desc =
                    switch (pending.kind()) {
                        case TICK -> "架空銘柄の価格ティックを強制実行します";
                        case FETCH -> "日銀・ECBの公式為替レートを取得します";
                        case BAND -> pending.ticker() + " を1日の値幅端まで移動し停止状態にします";
                    };
            statusRows.add(new HubPanelView.Row("実行確認", desc, "よろしければ「確定」を押してください", HubPanelView.TONE_DANGER));
        }

        List<HubPanelView.Row> haltedRows = new ArrayList<>();
        if (haltedList.isEmpty()) {
            haltedRows.add(
                    new HubPanelView.Row("取引停止銘柄", "なし", "すべての銘柄が通常状態です", HubPanelView.TONE_OK));
        } else {
            for (HaltedTicker item : haltedList) {
                haltedRows.add(
                        new HubPanelView.Row(
                                item.id() + " (" + item.name() + ")",
                                item.reason(),
                                item.untilText(),
                                HubPanelView.TONE_WARN));
            }
        }

        List<HubPanelView.Action> actions;
        if (pending != null) {
            String confirmId =
                    switch (pending.kind()) {
                        case TICK -> ACT_CONFIRM_TICK;
                        case FETCH -> ACT_CONFIRM_FETCH;
                        case BAND -> ACT_CONFIRM_BAND;
                    };
            actions =
                    List.of(
                            new HubPanelView.Action(confirmId, "実行を確定", HubPanelView.STYLE_DANGER, true),
                            new HubPanelView.Action(
                                    ACT_CANCEL_CONFIRM, "キャンセル", HubPanelView.STYLE_SECONDARY, true));
        } else {
            actions =
                    List.of(
                            new HubPanelView.Action(ACT_REQ_TICK, "ティック実行", HubPanelView.STYLE_PRIMARY, true),
                            new HubPanelView.Action(ACT_REQ_FETCH, "為替取得", HubPanelView.STYLE_PRIMARY, true),
                            new HubPanelView.Action(ACT_RESUME_TICKER, "停止解除", HubPanelView.STYLE_SECONDARY, true),
                            new HubPanelView.Action(ACT_REQ_BAND, "値幅端へ", HubPanelView.STYLE_DANGER, true),
                            new HubPanelView.Action(
                                    ACT_CLEAR_FX, "FX上書き解除", HubPanelView.STYLE_SECONDARY, allowAdminPrice),
                            new HubPanelView.Action(
                                    ACT_SET_FX, "FX上書き設定", HubPanelView.STYLE_SECONDARY, allowAdminPrice));
        }

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】株・為替マーケット管理",
                "市場預かり・本日発行額・停止銘柄の管理",
                haltedList.isEmpty() ? "通常稼働" : haltedList.size() + "件停止中",
                haltedList.isEmpty() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                metrics,
                List.of(
                        new HubPanelView.Section("市場ステータス", statusRows),
                        new HubPanelView.Section("取引停止銘柄一覧", haltedRows)),
                actions,
                notice,
                noticeTone,
                false,
                new HubPanelView.Input(
                        "銘柄ID または USDJPY 155.0",
                        inputValue == null ? "" : inputValue,
                        HubPanelView.Input.MODE_TEXT,
                        48));
    }

    private static <K, V> void boundMap(Map<K, V> map, K key) {
        if (map.size() > MAX_TRACKED_PLAYERS && !map.containsKey(key)) {
            map.clear();
        }
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】株・為替マーケット管理",
                "管理者専用",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERMISSION,
                "マーケット管理機能を利用する権限がありません");
    }

    private static HubPanelView offlineView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】株・為替マーケット管理",
                "管理者専用",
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
                "【OP専用】株・為替マーケット管理",
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "株・為替マーケット",
                "状態",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static final class PluginRuntime implements Runtime {
        private final FuguMarketPlugin plugin;
        private final MarketBroker broker;
        private final MarketSettings settings;
        private final Runnable requestTick;
        private final Runnable requestFetch;

        PluginRuntime(
                FuguMarketPlugin plugin,
                MarketBroker broker,
                MarketSettings settings,
                Runnable requestTick,
                Runnable requestFetch) {
            this.plugin = plugin;
            this.broker = broker;
            this.settings = settings;
            this.requestTick = requestTick;
            this.requestFetch = requestFetch;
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
        public boolean hasPermission(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission(PERMISSION);
        }

        @Override
        public MarketBook book() {
            return broker.book();
        }

        @Override
        public MarketRules rules() {
            return broker.rules();
        }

        @Override
        public boolean allowAdminPrice() {
            return settings.allowAdminPrice();
        }

        @Override
        public void saveBook() {
            broker.save();
        }

        @Override
        public void requestTick() {
            requestTick.run();
        }

        @Override
        public void requestFetch() {
            requestFetch.run();
        }
    }
}
