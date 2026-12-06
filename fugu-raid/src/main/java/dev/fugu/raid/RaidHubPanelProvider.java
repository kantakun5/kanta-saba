package dev.fugu.raid;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-137/B-138 inline panel provider for {@code raid_status} and {@code op_raid} (OP専用).
 */
public final class RaidHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "raid_status";
    public static final String ENTRY_OP_RAID = "op_raid";
    public static final String PERMISSION = "fugu.raid.use";
    public static final String PERM_ADMIN = "fugu.raid.admin";

    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID, ENTRY_OP_RAID);

    enum Access {
        ALLOWED,
        DENIED,
        OFFLINE
    }

    enum StatusTab {
        STATUS,
        MAP
    }

    enum PendingOp {
        NONE,
        REBUILD,
        END
    }

    record PendingAction(PendingOp op, Long seed) {}

    record RaidSnapshot(
            boolean raidEnabled,
            RaidRunState runState,
            int participantCount,
            long remainingSeconds,
            int aliveMobs,
            int plannedMobs,
            boolean layoutReady,
            int uniqueTemplates,
            String activeRunId,
            boolean participating) {}

    record MapSummary(
            int floorCount,
            int moduleCount,
            int elevatorCount,
            int chestCount,
            List<RaidExtractPoint> extractPoints,
            List<RaidChestSpec> chests,
            Long seed,
            boolean waitingOrInRaid) {}

    record OpSnapshot(
            boolean raidEnabled,
            RaidBuildState buildState,
            boolean built,
            boolean worldLoaded,
            Long seed,
            int floorCount,
            int moduleCount,
            RaidRunState runState,
            String activeRunId,
            int participants,
            String metricsLine,
            boolean runActiveOrStarting) {}

    interface RuntimePort {
        boolean isEnabled();

        boolean isPrimaryThread();

        void scheduleSync(Runnable task);

        Access checkAccess(UUID playerId, String permission);

        RaidSnapshot captureStatus(UUID playerId);

        MapSummary captureMap(UUID playerId);

        OpSnapshot captureOp();

        void startRun(UUID playerId);

        void joinRun(UUID playerId);

        void leaveRaid(UUID playerId);

        void startTest(UUID playerId, Long seed);

        long rebuildAsync(UUID playerId, Long seed);

        void endRunByAdmin(UUID playerId);
    }

    private final RuntimePort runtime;
    private final Set<String> supported;
    private final ConcurrentHashMap<UUID, StatusTab> tabs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, PendingAction> pendingActions = new ConcurrentHashMap<>();

    public RaidHubPanelProvider(
            boolean raidEnabled,
            RaidWorldService world,
            RaidRunService runService,
            RaidMobService mobService) {
        this(null, raidEnabled, world, runService, mobService);
    }

    public RaidHubPanelProvider(
            JavaPlugin plugin,
            boolean raidEnabled,
            RaidWorldService world,
            RaidRunService runService,
            RaidMobService mobService) {
        this(new BukkitRuntimePort(plugin, raidEnabled, world, runService, mobService), SUPPORTED);
    }

    RaidHubPanelProvider(
            Function<UUID, RaidSnapshot> snapshotSource, Function<UUID, Access> accessCheck) {
        this(new LegacyPort(snapshotSource, accessCheck), Set.of(ENTRY_ID));
    }

    RaidHubPanelProvider(RuntimePort runtime) {
        this(runtime, SUPPORTED);
    }

    private RaidHubPanelProvider(RuntimePort runtime, Set<String> supported) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.supported = supported;
    }

    @Override
    public Set<String> supportedEntryIds() {
        return supported;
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

    public void clearPlayer(UUID playerId) {
        if (playerId != null) {
            tabs.remove(playerId);
            pendingActions.remove(playerId);
        }
    }

    public void clearAll() {
        tabs.clear();
        pendingActions.clear();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            clearPlayer(event.getPlayer().getUniqueId());
        }
    }

    private void runOnMain(CompletableFuture<HubPanelView> future, String entryId, Runnable task) {
        if (!runtime.isEnabled()) {
            future.complete(stoppedView(entryId));
            return;
        }
        if (runtime.isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            runtime.scheduleSync(task);
        } catch (RuntimeException ex) {
            future.complete(stoppedView(entryId));
        }
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        String entryId = request.entryId();
        if (!SUPPORTED.contains(entryId)) {
            return HubPanelView.message(
                    entryId,
                    "レイド状況",
                    "",
                    "未対応",
                    HubPanelView.TONE_WARN,
                    "エラー",
                    "項目",
                    entryId,
                    "未対応のパネル項目です");
        }
        String perm = ENTRY_OP_RAID.equals(entryId) ? PERM_ADMIN : PERMISSION;
        Access access = runtime.checkAccess(request.playerId(), perm);
        if (access == Access.DENIED) {
            return permissionDeniedView(entryId, perm);
        }
        if (access == Access.OFFLINE) {
            return offlineView(entryId);
        }
        if (ENTRY_OP_RAID.equals(entryId)) {
            return handleOpRaid(request, isAction);
        }
        return handleRaidStatus(request, isAction);
    }

    private HubPanelView handleRaidStatus(HubPanelRequest request, boolean isAction) {
        UUID playerId = request.playerId();
        StatusTab tab = tabs.getOrDefault(playerId, StatusTab.STATUS);
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;
        RaidSnapshot s = runtime.captureStatus(playerId);
        if (isAction && request.hasAction()) {
            String actionId = request.actionId();
            switch (actionId) {
                case "tab_status" -> {
                    tab = StatusTab.STATUS;
                    tabs.put(playerId, tab);
                    notice = "状況タブを表示しました";
                }
                case "tab_map" -> {
                    tab = StatusTab.MAP;
                    tabs.put(playerId, tab);
                    notice = "マップ要約タブを表示しました";
                }
                case "act_start" -> {
                    if (!s.raidEnabled()) {
                        notice = "現在レイド機能は無効です";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        runtime.startRun(playerId);
                        s = runtime.captureStatus(playerId);
                        notice = "レイド開始を実行しました";
                        noticeTone = HubPanelView.TONE_OK;
                        refreshDashboard = true;
                    }
                }
                case "act_join" -> {
                    if (!s.raidEnabled()) {
                        notice = "現在レイド機能は無効です";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        runtime.joinRun(playerId);
                        s = runtime.captureStatus(playerId);
                        notice = "レイド参加を実行しました";
                        noticeTone = HubPanelView.TONE_OK;
                        refreshDashboard = true;
                    }
                }
                case "act_leave" -> {
                    if (!s.raidEnabled()) {
                        notice = "現在レイド機能は無効です";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        runtime.leaveRaid(playerId);
                        s = runtime.captureStatus(playerId);
                        notice = "レイドから離脱/待機解除しました";
                        noticeTone = HubPanelView.TONE_OK;
                        refreshDashboard = true;
                    }
                }
                default -> {
                    notice = "不明な操作です";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            }
        }
        MapSummary map = runtime.captureMap(playerId);
        return buildStatusView(s, map, tab, request.playerName(), notice, noticeTone, refreshDashboard);
    }

    private HubPanelView handleOpRaid(HubPanelRequest request, boolean isAction) {
        UUID playerId = request.playerId();
        PendingAction pendingAction = pendingActions.get(playerId);
        PendingOp pending = pendingAction == null ? PendingOp.NONE : pendingAction.op();
        OpSnapshot snap = runtime.captureOp();
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        String preserveInput = "";
        boolean refreshDashboard = false;

        if (isAction && request.hasAction()) {
            String actionId = request.actionId();
            switch (actionId) {
                case "cancel_confirm" -> {
                    pending = PendingOp.NONE;
                    pendingAction = null;
                    pendingActions.remove(playerId);
                    notice = "確認をキャンセルしました";
                }
                case "op_test" -> {
                    pending = PendingOp.NONE;
                    pendingAction = null;
                    pendingActions.remove(playerId);
                    SeedParseOutcome parsed = parseOptionalSeed(request.input());
                    if (!parsed.valid) {
                        notice = "シードは整数で指定してください（空欄ならランダム）";
                        noticeTone = HubPanelView.TONE_WARN;
                        preserveInput = request.input();
                    } else {
                        runtime.startTest(playerId, parsed.seed);
                        snap = runtime.captureOp();
                        notice = parsed.seed == null ? "テストレイド参加を開始しました" : "シード " + parsed.seed + " でテスト開始しました";
                        noticeTone = HubPanelView.TONE_OK;
                    }
                }
                case "req_rebuild" -> {
                    if (snap.runActiveOrStarting()) {
                        pending = PendingOp.NONE;
                        pendingAction = null;
                        pendingActions.remove(playerId);
                        notice = "レイドラン進行中は再生成できません。先に強制終了してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        SeedParseOutcome parsed = parseOptionalSeed(request.input());
                        if (!parsed.valid) {
                            pending = PendingOp.NONE;
                            pendingAction = null;
                            pendingActions.remove(playerId);
                            notice = "シードは整数で指定してください（空欄ならランダム）";
                            noticeTone = HubPanelView.TONE_WARN;
                            preserveInput = request.input();
                        } else {
                            pending = PendingOp.REBUILD;
                            pendingAction = new PendingAction(PendingOp.REBUILD, parsed.seed);
                            pendingActions.put(playerId, pendingAction);
                            preserveInput = parsed.seed == null ? "" : Long.toString(parsed.seed);
                            notice = "【確認】マップ再生成を実行します" + (parsed.seed != null ? " (seed=" + parsed.seed + ")" : " (ランダムseed)") + "。確定ボタンをもう一度押してください";
                            noticeTone = HubPanelView.TONE_WARN;
                        }
                    }
                }
                case "confirm_rebuild" -> {
                    PendingAction snapshot = pendingActions.remove(playerId);
                    pending = PendingOp.NONE;
                    pendingAction = null;
                    if (snapshot == null || snapshot.op() != PendingOp.REBUILD) {
                        notice = "先に『マップ再生成』を押して確認状態にしてください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else if (snap.runActiveOrStarting()) {
                        notice = "レイドラン進行中は再生成できません";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        long usedSeed = runtime.rebuildAsync(playerId, snapshot.seed());
                        snap = runtime.captureOp();
                        notice = usedSeed == Long.MIN_VALUE
                                ? "再生成を開始できませんでした"
                                : "レイドマップの再生成を開始しました (seed=" + usedSeed + ")";
                        noticeTone = usedSeed == Long.MIN_VALUE ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK;
                    }
                }
                case "req_end" -> {
                    if (!snap.runActiveOrStarting()) {
                        pending = PendingOp.NONE;
                        pendingAction = null;
                        pendingActions.remove(playerId);
                        notice = "現在強制終了できる進行中レイドがありません";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        pending = PendingOp.END;
                        pendingAction = new PendingAction(PendingOp.END, null);
                        pendingActions.put(playerId, pendingAction);
                        notice = "【確認】進行中のレイドを強制終了します。確定ボタンをもう一度押してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
                case "confirm_end" -> {
                    PendingAction snapshot = pendingActions.remove(playerId);
                    pending = PendingOp.NONE;
                    pendingAction = null;
                    if (snapshot == null || snapshot.op() != PendingOp.END) {
                        notice = "先に『レイド強制終了』を押して確認状態にしてください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        runtime.endRunByAdmin(playerId);
                        snap = runtime.captureOp();
                        notice = "進行中のレイドを強制終了しました";
                        noticeTone = HubPanelView.TONE_OK;
                        refreshDashboard = true;
                    }
                }
                case "refresh" -> {
                    pending = PendingOp.NONE;
                    pendingAction = null;
                    pendingActions.remove(playerId);
                    notice = "最新の状態を更新しました";
                }
                default -> {
                    pending = PendingOp.NONE;
                    pendingAction = null;
                    pendingActions.remove(playerId);
                    notice = "不明な操作です";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            }
        }
        return buildOpRaidView(snap, pending, pendingAction, request.playerName(), preserveInput, notice, noticeTone, refreshDashboard);
    }

    static HubPanelView buildStatusView(
            RaidSnapshot s,
            MapSummary map,
            StatusTab tab,
            String playerName,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        if (!s.raidEnabled()) {
            return HubPanelView.message(
                    ENTRY_ID,
                    "レイド状況",
                    "FuguRaid",
                    "無効",
                    HubPanelView.TONE_WARN,
                    "レイド状態",
                    "機能状態",
                    "無効 (config)",
                    "現在レイド機能は設定でオフになっています");
        }
        String stateLabel = stateLabel(s.runState());
        String stateTone = stateTone(s.runState());
        String remainingText = formatRemaining(s.runState(), s.remainingSeconds());
        String remainingTone =
                s.runState() == RaidRunState.ACTIVE && s.remainingSeconds() <= 60L
                        ? HubPanelView.TONE_WARN
                        : HubPanelView.TONE_INFO;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("レイド状態", stateLabel, stateTone),
                        new HubPanelView.Metric(
                                "参加者数",
                                s.participantCount() + "人",
                                s.participantCount() > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("残り時間", remainingText, remainingTone),
                        new HubPanelView.Metric(
                                "残存Mob",
                                s.aliveMobs() + " / " + s.plannedMobs(),
                                s.aliveMobs() > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO));

        List<HubPanelView.Section> sections = new ArrayList<>();
        if (tab == StatusTab.MAP) {
            sections.add(new HubPanelView.Section("レイドマップ構造・脱出地点", buildMapRows(map)));
        } else {
            String runIdDisplay =
                    s.activeRunId() != null && !s.activeRunId().isBlank() ? s.activeRunId() : "なし";
            List<HubPanelView.Row> rows =
                    List.of(
                            new HubPanelView.Row(
                                    "レイアウト準備",
                                    s.layoutReady() ? "準備完了" : "未準備",
                                    s.layoutReady() ? "マップ構築済みで突入可能です" : "初回生成または再構築待ちです",
                                    s.layoutReady() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                            new HubPanelView.Row(
                                    "ユニークテンプレート数",
                                    s.uniqueTemplates() + " / " + RaidRoomCatalog.CATALOG_SIZE,
                                    "現在のレイアウトに使用されている部屋テンプレート種数",
                                    HubPanelView.TONE_INFO),
                            new HubPanelView.Row(
                                    "予定Mob数",
                                    s.plannedMobs() + "体 (生存 " + s.aliveMobs() + "体)",
                                    "各フロアへ配置されるレイドMobの総数",
                                    HubPanelView.TONE_INFO),
                            new HubPanelView.Row(
                                    "進行中ランID",
                                    runIdDisplay,
                                    s.activeRunId() != null ? "現在のレイドラン識別子" : "現在アクティブなランはありません",
                                    s.activeRunId() != null ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                            new HubPanelView.Row(
                                    "自身の参加状況",
                                    s.participating() ? "参加中" : "未参加",
                                    s.participating()
                                            ? "現在レイド内に参加しています（脱出地点から帰還可能）"
                                            : "下の『レイド開始』または『レイド参加』からすぐ入れます",
                                    s.participating() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
            sections.add(new HubPanelView.Section("レイド詳細", rows));
        }

        boolean canStart = s.runState() == RaidRunState.IDLE && !s.participating();
        boolean canJoin = (s.runState() == RaidRunState.STARTING || s.runState() == RaidRunState.ACTIVE) && !s.participating();
        boolean canLeave = s.participating() || (map != null && map.waitingOrInRaid());

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                "tab_status",
                                "進行状況",
                                tab == StatusTab.STATUS ? HubPanelView.STYLE_PRIMARY : HubPanelView.STYLE_SECONDARY,
                                true),
                        new HubPanelView.Action(
                                "tab_map",
                                "マップ情報",
                                tab == StatusTab.MAP ? HubPanelView.STYLE_PRIMARY : HubPanelView.STYLE_SECONDARY,
                                true),
                        new HubPanelView.Action("act_start", "レイド開始", HubPanelView.STYLE_PRIMARY, canStart),
                        new HubPanelView.Action("act_join", "レイド参加", HubPanelView.STYLE_PRIMARY, canJoin),
                        new HubPanelView.Action("act_leave", "待機解除/離脱", HubPanelView.STYLE_DANGER, canLeave));

        String badge = s.participating() ? "参加中" : stateLabel;
        String badgeTone = s.participating() ? HubPanelView.TONE_OK : stateTone;
        String subtitle =
                playerName == null || playerName.isBlank()
                        ? "レイド進行状況"
                        : playerName + " のレイド状況";

        return new HubPanelView(
                ENTRY_ID,
                "レイド状況",
                subtitle,
                badge,
                badgeTone,
                metrics,
                sections,
                actions,
                notice,
                noticeTone,
                refreshDashboard);
    }

    private static List<HubPanelView.Row> buildMapRows(MapSummary map) {
        if (map == null || map.moduleCount() <= 0) {
            return List.of(
                    new HubPanelView.Row(
                            "マップ情報", "未生成", "レイド開始または再構築後に構造が表示されます", HubPanelView.TONE_WARN));
        }
        List<HubPanelView.Row> rows = new ArrayList<>();
        rows.add(
                new HubPanelView.Row(
                        "階層 / 部屋数",
                        map.floorCount() + "階層 ・ " + map.moduleCount() + "部屋",
                        map.seed() != null ? "Seed: " + map.seed() : "ランダム生成",
                        HubPanelView.TONE_INFO));
        rows.add(
                new HubPanelView.Row(
                        "エレベーター / チェスト",
                        "EV " + map.elevatorCount() + "基 ・ 宝箱 " + map.chestCount() + "個",
                        "日照センサー上でジャンプ(上層) / スニーク(下層)",
                        HubPanelView.TONE_INFO));
        if (map.extractPoints() != null && !map.extractPoints().isEmpty()) {
            for (RaidExtractPoint ep : map.extractPoints()) {
                rows.add(
                        new HubPanelView.Row(
                                "脱出地点 (" + (ep.isPrimary() ? "主" : "予備") + " / " + (ep.floor() + 1) + "F)",
                                String.format(Locale.ROOT, "%d, %d, %d", ep.x(), ep.y(), ep.z()),
                                "範囲内に5秒留まると戦利品を持ち帰って脱出",
                                HubPanelView.TONE_OK));
            }
        }
        return rows;
    }

    static HubPanelView buildOpRaidView(
            OpSnapshot snap,
            PendingOp pending,
            String playerName,
            String inputValue,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        return buildOpRaidView(snap, pending, null, playerName, inputValue, notice, noticeTone, refreshDashboard);
    }

    static HubPanelView buildOpRaidView(
            OpSnapshot snap,
            PendingOp pending,
            PendingAction pendingAction,
            String playerName,
            String inputValue,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        String seedText = snap.seed() == null ? "未生成" : Long.toString(snap.seed());
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("ワールド状態", snap.buildState().name(), snap.buildState() == RaidBuildState.IDLE ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric("現在シード", seedText, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("ラン状態", stateLabel(snap.runState()), stateTone(snap.runState())),
                        new HubPanelView.Metric("参加人数", snap.participants() + "人", HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows = new ArrayList<>();
        if (pending != PendingOp.NONE) {
            String pendingTitle = "確認待ち: " + pending.name();
            if (pendingAction != null && pendingAction.op() == pending) {
                pendingTitle = switch (pending) {
                    case REBUILD -> "確認待ち: マップ再生成" + (pendingAction.seed() != null ? " (seed=" + pendingAction.seed() + ")" : " (ランダムseed)");
                    case END -> "確認待ち: レイド強制終了";
                    case NONE -> pendingTitle;
                };
            }
            rows.add(
                    new HubPanelView.Row(
                            pendingTitle,
                            "クリックでキャンセル",
                            "誤爆防止の2段階確認中です",
                            HubPanelView.TONE_WARN,
                            "cancel_confirm"));
        }
        rows.add(new HubPanelView.Row("マップ構築", snap.built() ? "構築済み" : "未構築", "Worldロード: " + (snap.worldLoaded() ? "OK" : "未ロード"), snap.built() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        rows.add(new HubPanelView.Row("規模", snap.floorCount() + "階層 / " + snap.moduleCount() + "部屋", "進行中RunID: " + (snap.activeRunId() == null ? "なし" : snap.activeRunId()), HubPanelView.TONE_INFO));
        rows.add(new HubPanelView.Row("ビルドメトリクス", snap.metricsLine(), "バッチ配置パフォーマンス指標", HubPanelView.TONE_INFO));

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action("op_test", "テスト開始", HubPanelView.STYLE_PRIMARY, snap.raidEnabled()),
                        new HubPanelView.Action(
                                pending == PendingOp.REBUILD ? "confirm_rebuild" : "req_rebuild",
                                pending == PendingOp.REBUILD ? "確定: 再生成" : "マップ再生成",
                                HubPanelView.STYLE_DANGER,
                                snap.raidEnabled() && !snap.runActiveOrStarting()),
                        new HubPanelView.Action(
                                pending == PendingOp.END ? "confirm_end" : "req_end",
                                pending == PendingOp.END ? "確定: 強制終了" : "レイド強制終了",
                                HubPanelView.STYLE_DANGER,
                                snap.raidEnabled() && snap.runActiveOrStarting()),
                        new HubPanelView.Action("refresh", "更新", HubPanelView.STYLE_SECONDARY, true));

        HubPanelView.Input input =
                new HubPanelView.Input("任意シード（空欄でランダム）", inputValue, HubPanelView.Input.MODE_NUMBER, 20);
        return new HubPanelView(
                ENTRY_OP_RAID,
                "【OP専用】レイド管理・再生成",
                (playerName == null || playerName.isBlank() ? "" : playerName + " ・ ") + "OP専用管理パネル",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("ワールド・シード・ビルド指標", rows)),
                actions,
                notice,
                noticeTone,
                refreshDashboard,
                input);
    }

    private record SeedParseOutcome(boolean valid, Long seed) {}

    private static SeedParseOutcome parseOptionalSeed(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new SeedParseOutcome(true, null);
        }
        try {
            return new SeedParseOutcome(true, Long.parseLong(raw.trim()));
        } catch (NumberFormatException ex) {
            return new SeedParseOutcome(false, null);
        }
    }

    private static RaidSnapshot capture(
            boolean raidEnabled,
            RaidWorldService world,
            RaidRunService runService,
            RaidMobService mobService,
            UUID playerId) {
        if (!raidEnabled) {
            return new RaidSnapshot(false, RaidRunState.IDLE, 0, 0L, 0, 0, false, 0, null, false);
        }
        RaidRunState runState = runService != null ? runService.state() : RaidRunState.IDLE;
        int participants = runService != null ? runService.participantCount() : 0;
        long remainingSeconds = runService != null ? runService.remainingSeconds() : 0L;
        int aliveMobs = mobService != null ? mobService.aliveCount() : (world != null ? world.aliveMobCount() : 0);
        int plannedMobs = world != null ? world.plannedMobCount() : 0;
        boolean layoutReady = world != null && world.isReadyLayoutAvailable();
        int uniqueTemplates = world != null ? world.uniqueTemplateCount() : 0;
        String activeRunId = runService != null ? runService.activeRunId() : null;
        boolean participating = runService != null && runService.isActiveParticipant(playerId);
        return new RaidSnapshot(
                true,
                runState,
                participants,
                remainingSeconds,
                aliveMobs,
                plannedMobs,
                layoutReady,
                uniqueTemplates,
                activeRunId,
                participating);
    }

    private static String stateLabel(RaidRunState state) {
        if (state == null) {
            return "待機中";
        }
        return switch (state) {
            case IDLE -> "待機中";
            case STARTING -> "準備中";
            case ACTIVE -> "進行中";
            case FINISHING -> "終了処理中";
            case ENDED -> "終了";
        };
    }

    private static String stateTone(RaidRunState state) {
        if (state == null) {
            return HubPanelView.TONE_INFO;
        }
        return switch (state) {
            case IDLE, ENDED -> HubPanelView.TONE_INFO;
            case STARTING, FINISHING -> HubPanelView.TONE_WARN;
            case ACTIVE -> HubPanelView.TONE_OK;
        };
    }

    private static String formatRemaining(RaidRunState state, long remainingSeconds) {
        if (state == RaidRunState.ACTIVE) {
            long sec = Math.max(0L, remainingSeconds);
            return String.format(Locale.ROOT, "%d:%02d", sec / 60L, sec % 60L);
        }
        if (state == RaidRunState.STARTING) {
            return "準備中";
        }
        if (state == RaidRunState.FINISHING) {
            return "精算中";
        }
        return "-";
    }

    private static Access bukkitAccess(UUID playerId, String permission) {
        if (Bukkit.getServer() == null) {
            return Access.OFFLINE;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return Access.OFFLINE;
        }
        return player.hasPermission(permission) ? Access.ALLOWED : Access.DENIED;
    }

    private static HubPanelView permissionDeniedView(String entryId, String perm) {
        return HubPanelView.message(
                entryId,
                ENTRY_OP_RAID.equals(entryId) ? "【OP専用】レイド管理" : "レイド状況",
                "",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス制限",
                "権限",
                "不足 (" + perm + ")",
                "この項目を閲覧する権限がありません");
    }

    private static HubPanelView offlineView(String entryId) {
        return HubPanelView.message(
                entryId,
                ENTRY_OP_RAID.equals(entryId) ? "【OP専用】レイド管理" : "レイド状況",
                "",
                "オフライン",
                HubPanelView.TONE_WARN,
                "状態",
                "プレイヤー",
                "オフライン",
                "オンライン時に再度開いてください");
    }

    private static HubPanelView stoppedView(String entryId) {
        return HubPanelView.message(
                entryId,
                ENTRY_OP_RAID.equals(entryId) ? "【OP専用】レイド管理" : "レイド状況",
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "状態",
                "プラグイン",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static final class BukkitRuntimePort implements RuntimePort {
        private final JavaPlugin plugin;
        private final boolean raidEnabled;
        private final RaidWorldService world;
        private final RaidRunService runService;
        private final RaidMobService mobService;

        private BukkitRuntimePort(
                JavaPlugin plugin,
                boolean raidEnabled,
                RaidWorldService world,
                RaidRunService runService,
                RaidMobService mobService) {
            this.plugin = plugin;
            this.raidEnabled = raidEnabled;
            this.world = world;
            this.runService = runService;
            this.mobService = mobService;
        }

        @Override
        public boolean isEnabled() {
            return plugin == null || plugin.isEnabled();
        }

        @Override
        public boolean isPrimaryThread() {
            return Bukkit.getServer() == null || Bukkit.isPrimaryThread();
        }

        @Override
        public void scheduleSync(Runnable task) {
            if (plugin != null && Bukkit.getServer() != null) {
                Bukkit.getScheduler().runTask(plugin, task);
            } else {
                task.run();
            }
        }

        @Override
        public Access checkAccess(UUID playerId, String permission) {
            return bukkitAccess(playerId, permission);
        }

        @Override
        public RaidSnapshot captureStatus(UUID playerId) {
            return capture(raidEnabled, world, runService, mobService, playerId);
        }

        @Override
        public MapSummary captureMap(UUID playerId) {
            if (!raidEnabled || world == null) {
                return new MapSummary(0, 0, 0, 0, List.of(), List.of(), null, false);
            }
            return new MapSummary(
                    world.floorCount(),
                    world.currentModuleCount(),
                    world.elevatorCount(),
                    world.chestCount(),
                    world.extractPoints(),
                    world.chestSpecs(),
                    world.currentSeedOrNull(),
                    world.isWaitingOrInRaid(playerId));
        }

        @Override
        public OpSnapshot captureOp() {
            if (!raidEnabled || world == null) {
                return new OpSnapshot(
                        false, RaidBuildState.IDLE, false, false, null, 0, 0, RaidRunState.IDLE, null, 0, "disabled", false);
            }
            return new OpSnapshot(
                    true,
                    world.buildState(),
                    world.isBuilt(),
                    world.raidWorldOrNull() != null,
                    world.currentSeedOrNull(),
                    world.floorCount(),
                    world.currentModuleCount(),
                    runService != null ? runService.state() : RaidRunState.IDLE,
                    runService != null ? runService.activeRunId() : null,
                    runService != null ? runService.participantCount() : 0,
                    world.metricsLine(),
                    runService != null && runService.isRunActiveOrStarting());
        }

        @Override
        public void startRun(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && runService != null) {
                runService.startRun(player, null);
            }
        }

        @Override
        public void joinRun(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && runService != null) {
                runService.joinRun(player);
            }
        }

        @Override
        public void leaveRaid(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null) {
                return;
            }
            if (runService != null && runService.handleLeave(player)) {
                return;
            }
            if (world != null) {
                world.leave(player);
            }
        }

        @Override
        public void startTest(UUID playerId, Long seed) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && world != null) {
                world.join(player, seed);
            }
        }

        @Override
        public long rebuildAsync(UUID playerId, Long seed) {
            if (world == null) {
                return Long.MIN_VALUE;
            }
            return world.rebuildAsync(seed, playerId);
        }

        @Override
        public void endRunByAdmin(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && runService != null) {
                runService.endRunByAdmin(player);
            }
        }
    }

    private static final class LegacyPort implements RuntimePort {
        private final Function<UUID, RaidSnapshot> snapshotSource;
        private final Function<UUID, Access> accessCheck;

        private LegacyPort(
                Function<UUID, RaidSnapshot> snapshotSource, Function<UUID, Access> accessCheck) {
            this.snapshotSource = Objects.requireNonNull(snapshotSource, "snapshotSource");
            this.accessCheck = Objects.requireNonNull(accessCheck, "accessCheck");
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public boolean isPrimaryThread() {
            return true;
        }

        @Override
        public void scheduleSync(Runnable task) {
            task.run();
        }

        @Override
        public Access checkAccess(UUID playerId, String permission) {
            Access base = accessCheck.apply(playerId);
            if (PERM_ADMIN.equals(permission) && base == Access.ALLOWED) {
                return Access.DENIED;
            }
            return base;
        }

        @Override
        public RaidSnapshot captureStatus(UUID playerId) {
            return snapshotSource.apply(playerId);
        }

        @Override
        public MapSummary captureMap(UUID playerId) {
            return new MapSummary(0, 0, 0, 0, List.of(), List.of(), null, false);
        }

        @Override
        public OpSnapshot captureOp() {
            return new OpSnapshot(false, RaidBuildState.IDLE, false, false, null, 0, 0, RaidRunState.IDLE, null, 0, "none", false);
        }

        @Override
        public void startRun(UUID playerId) {}

        @Override
        public void joinRun(UUID playerId) {}

        @Override
        public void leaveRaid(UUID playerId) {}

        @Override
        public void startTest(UUID playerId, Long seed) {}

        @Override
        public long rebuildAsync(UUID playerId, Long seed) {
            return Long.MIN_VALUE;
        }

        @Override
        public void endRunByAdmin(UUID playerId) {}
    }
}
