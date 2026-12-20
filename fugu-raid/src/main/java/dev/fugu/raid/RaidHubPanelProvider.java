package dev.fugu.raid;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Inline Companion {@code /menu} panel provider for {@code raid_status} and {@code op_raid}.
 */
public final class RaidHubPanelProvider implements HubPanelProvider {
    public static final String ENTRY_RAID_STATUS = "raid_status";
    public static final String ENTRY_OP_RAID = "op_raid";

    public static final String ACT_OPEN_UI = "open_ui";
    public static final String ACT_JOIN_RUN = "join_run";
    public static final String ACT_CANCEL_WAIT = "cancel_wait";
    public static final String ACT_SELL_ARTIFACTS = "sell_artifacts";
    public static final String ACT_REFRESH = "refresh";

    public static final String ACT_OPEN_OP_UI = "open_op_ui";
    public static final String ACT_OPEN_CODEX_UI = "open_codex_ui";
    public static final String ACT_OP_END = "op_end";
    public static final String ACT_OP_REBUILD = "op_rebuild";
    public static final String ACT_OP_RESETCD = "op_resetcd";

    private static final String STATUS_TITLE = "レイド管理・状況";
    private static final String STATUS_SUBTITLE = "Fugu Raid 稼働状況・パーティ・戦績・換金";
    private static final String OP_TITLE = "レイド管理・再生成";
    private static final String OP_SUBTITLE = "【OP】強制終了・再生成・CDリセット";

    private static final Set<String> SUPPORTED = Set.of(ENTRY_RAID_STATUS, ENTRY_OP_RAID);

    record StatusSnapshot(
            boolean inRaidWorld,
            String runStateName,
            boolean runBusy,
            String activeRunId,
            String activeTierName,
            long remainingSec,
            int participantCount,
            boolean canJoinActiveRun,
            boolean canCancelWait,
            String rankName,
            int runsStarted,
            int extractions,
            int bossKills,
            long totalLootCoins,
            String selectedTierName,
            boolean inParty,
            boolean isPartyLeader,
            boolean partyAllReady,
            int partyMemberCount,
            int partyMaxMembers,
            List<String> partyMemberSummaries,
            int incomingInviteCount,
            int carriedArtifactCount,
            long carriedArtifactCoins,
            boolean exchangeInFlight) {}

    record OpSnapshot(
            boolean inRaidWorld,
            String runStateName,
            boolean runActiveOrStarting,
            String activeRunId,
            String activeTierName,
            long remainingSec,
            int participantCount,
            int uniqueTemplates,
            int totalTemplates,
            int aliveMobs,
            int plannedMobs,
            String metricsLine,
            String statusLine,
            List<String> participantNames) {}

    record ActionOutcome(boolean ok, String message, boolean refreshDashboard) {
        static ActionOutcome ok(String message) {
            return new ActionOutcome(true, message, false);
        }

        static ActionOutcome okRefresh(String message) {
            return new ActionOutcome(true, message, true);
        }

        static ActionOutcome fail(String message) {
            return new ActionOutcome(false, message, false);
        }

        /**
         * B-271 §8.4: accepted/processing — explicitly not a success. The async entry result
         * is only known later, so the panel must not show a completed/success outcome yet.
         */
        static ActionOutcome processing(String message) {
            return new ActionOutcome(false, message, true);
        }
    }

    interface Runtime {
        boolean isEnabled();

        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        boolean isOnline(UUID playerId);

        boolean hasUsePermission(UUID playerId);

        boolean isAdminOrOp(UUID playerId);

        boolean isInRaidOrActive(UUID playerId);

        boolean openCompanionUi(UUID playerId, int tab);

        ActionOutcome joinActiveRun(UUID playerId);

        ActionOutcome cancelPendingWait(UUID playerId);

        ActionOutcome sellArtifacts(UUID playerId);

        StatusSnapshot readStatusSnapshot(UUID playerId);

        ActionOutcome adminEndRun(UUID playerId);

        ActionOutcome adminRebuild(UUID playerId, String seedInput);

        ActionOutcome adminResetCooldown(UUID playerId, String targetInput);

        OpSnapshot readOpSnapshot(UUID playerId);
    }

    private final Runtime runtime;

    public RaidHubPanelProvider(
            JavaPlugin plugin,
            RaidWorldService worldService,
            RaidRunService runService,
            RaidMobService mobService,
            RaidLobbyService lobbyService,
            RaidStatsStore statsStore,
            RaidArtifactExchangeService exchangeService,
            RaidCompanionBridge companionBridge) {
        this(
                new PluginRuntime(
                        plugin,
                        worldService,
                        runService,
                        mobService,
                        lobbyService,
                        statsStore,
                        exchangeService,
                        companionBridge));
    }

    RaidHubPanelProvider(Runtime runtime) {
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

    private CompletableFuture<HubPanelView> dispatch(HubPanelRequest request, boolean isAction) {
        String entryId = request.entryId();
        if (!runtime.isEnabled()) {
            return CompletableFuture.completedFuture(stoppedView(entryId));
        }
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        Runnable task =
                () -> {
                    try {
                        future.complete(handleOnMain(request, isAction));
                    } catch (Throwable t) {
                        future.complete(stoppedView(entryId));
                    }
                };
        if (runtime.isPrimaryThread()) {
            task.run();
            return future;
        }
        try {
            runtime.runOnMain(task);
        } catch (Throwable ex) {
            future.complete(stoppedView(entryId));
        }
        return future;
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        String entryId = request.entryId();
        if (!SUPPORTED.contains(entryId)) {
            return HubPanelView.message(
                    entryId,
                    "FuguRaid",
                    "",
                    "不明",
                    HubPanelView.TONE_WARN,
                    "エラー",
                    "未対応項目",
                    entryId,
                    "この項目はサポートされていません");
        }
        UUID playerId = request.playerId();
        if (!runtime.isOnline(playerId)) {
            return offlineView(entryId);
        }
        String actionId = (isAction && request.hasAction()) ? request.actionId() : "";
        if (ENTRY_RAID_STATUS.equals(entryId)) {
            return handleStatusPanel(playerId, actionId);
        }
        return handleOpPanel(playerId, actionId, request.input());
    }

    private HubPanelView handleStatusPanel(UUID playerId, String actionId) {
        if (!runtime.hasUsePermission(playerId)) {
            return HubPanelView.message(
                    ENTRY_RAID_STATUS,
                    STATUS_TITLE,
                    STATUS_SUBTITLE,
                    "権限なし",
                    HubPanelView.TONE_DANGER,
                    "アクセス権限",
                    "権限不足",
                    "fugu.raid.use が必要です",
                    "権限がないため表示・操作できません");
        }

        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;
        if (!actionId.isEmpty()) {
            switch (actionId) {
                case ACT_OPEN_UI -> {
                    boolean opened = runtime.openCompanionUi(playerId, 0);
                    notice = opened ? "専用レイドUIを開きました" : "レイドUIを開けませんでした（レイド内では使用不可）";
                    noticeTone = opened ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                }
                case ACT_JOIN_RUN -> {
                    ActionOutcome outcome = runtime.joinActiveRun(playerId);
                    notice = outcome.message();
                    noticeTone = outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                    refreshDashboard = outcome.refreshDashboard();
                }
                case ACT_CANCEL_WAIT -> {
                    ActionOutcome outcome = runtime.cancelPendingWait(playerId);
                    notice = outcome.message();
                    noticeTone = outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                    refreshDashboard = outcome.refreshDashboard();
                }
                case ACT_SELL_ARTIFACTS -> {
                    ActionOutcome outcome = runtime.sellArtifacts(playerId);
                    notice = outcome.message();
                    noticeTone = outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                    refreshDashboard = outcome.refreshDashboard();
                }
                case ACT_REFRESH -> {
                    notice = "最新の状態に更新しました";
                    noticeTone = HubPanelView.TONE_INFO;
                }
                default -> {
                    notice = "不明な操作です: " + actionId;
                    noticeTone = HubPanelView.TONE_WARN;
                }
            }
        }

        StatusSnapshot snap = runtime.readStatusSnapshot(playerId);
        return buildStatusView(snap, notice, noticeTone, refreshDashboard);
    }

    static HubPanelView buildStatusView(
            StatusSnapshot snap, String notice, String noticeTone, boolean refreshDashboard) {
        String stateLabel = formatRunState(snap.runStateName());
        String stateTone = runStateTone(snap.runStateName());
        String statusBadge = snap.inRaidWorld() ? "レイド出撃中" : stateLabel;
        String badgeTone = snap.inRaidWorld() ? HubPanelView.TONE_WARN : stateTone;

        String partyMetricValue =
                snap.inParty()
                        ? (snap.partyMemberCount() + "/" + Math.max(1, snap.partyMaxMembers()) + "人")
                        : "ソロ";
        String partyMetricTone =
                !snap.inParty()
                        ? HubPanelView.TONE_INFO
                        : (snap.partyAllReady() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN);

        String lootMetricValue =
                snap.carriedArtifactCount() > 0
                        ? (snap.carriedArtifactCount() + "点 (¥" + formatCoins(snap.carriedArtifactCoins()) + ")")
                        : "0点";
        String lootMetricTone =
                snap.carriedArtifactCount() > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("稼働状態", stateLabel, stateTone),
                        new HubPanelView.Metric(
                                "自分の称号", safeOrDefault(snap.rankName(), "見習い探索者"), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("パーティ", partyMetricValue, partyMetricTone),
                        new HubPanelView.Metric("所持鑑定お宝", lootMetricValue, lootMetricTone));

        List<HubPanelView.Row> runRows = new ArrayList<>();
        String runDetail =
                snap.runBusy()
                        ? (safeOrDefault(snap.activeTierName(), "-")
                                + " / 残り "
                                + formatDuration(snap.remainingSec())
                                + " / 参加者 "
                                + snap.participantCount()
                                + "人")
                        : "現在開催中のレイドはありません（出撃またはパーティ編成が可能）";
        runRows.add(
                new HubPanelView.Row(
                        "稼働状態",
                        stateLabel
                                + (snap.activeRunId().isEmpty() ? "" : " (" + snap.activeRunId() + ")"),
                        runDetail,
                        stateTone));
        runRows.add(
                new HubPanelView.Row(
                        "現在位置",
                        snap.inRaidWorld() ? "レイドワールド内" : "ロビー（出撃可能）",
                        snap.inRaidWorld()
                                ? "レイド中は専用UI・換金は利用できません（脱出後に利用可能）"
                                : "専用UIから Tier選択・パーティ招待・図鑑閲覧が可能",
                        snap.inRaidWorld() ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));
        if (snap.carriedArtifactCount() > 0) {
            runRows.add(
                    new HubPanelView.Row(
                            "脱出済み鑑定お宝",
                            snap.carriedArtifactCount() + "点 / ¥" + formatCoins(snap.carriedArtifactCoins()),
                            snap.exchangeInFlight()
                                    ? "現在換金処理中です…"
                                    : "下の「お宝一括換金」または専用UIから即時換金できます",
                            HubPanelView.TONE_OK));
        }

        List<HubPanelView.Row> partyRows = new ArrayList<>();
        partyRows.add(
                new HubPanelView.Row(
                        "選択 Tier",
                        safeOrDefault(snap.selectedTierName(), RaidTier.TIER_1.displayName()),
                        snap.inParty()
                                ? (snap.isPartyLeader() ? "あなたがリーダー（Tier変更可）" : "リーダーがTierを選択中")
                                : "ソロ出撃時の選択難易度",
                        HubPanelView.TONE_INFO));
        if (snap.inParty()) {
            String memberSummary =
                    (snap.partyMemberSummaries() == null || snap.partyMemberSummaries().isEmpty())
                            ? "メンバー情報取得中"
                            : String.join(" / ", snap.partyMemberSummaries());
            partyRows.add(
                    new HubPanelView.Row(
                            "パーティ編成",
                            snap.partyMemberCount()
                                    + "/"
                                    + Math.max(1, snap.partyMaxMembers())
                                    + "人 "
                                    + (snap.partyAllReady() ? "(全員Ready)" : "(準備待ち)"),
                            memberSummary,
                            snap.partyAllReady() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        } else {
            partyRows.add(
                    new HubPanelView.Row(
                            "パーティ編成",
                            "未参加（ソロ）",
                            "専用UIの「パーティ」タブで作成・1クリック招待が可能",
                            HubPanelView.TONE_INFO));
        }
        partyRows.add(
                new HubPanelView.Row(
                        "受信中の招待",
                        snap.incomingInviteCount() + "件",
                        snap.incomingInviteCount() > 0
                                ? "専用UIの「パーティ」タブから1クリックで参加できます"
                                : "現在届いているパーティ招待はありません",
                        snap.incomingInviteCount() > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));

        List<HubPanelView.Row> statsRows =
                List.of(
                        new HubPanelView.Row(
                                "出撃 / 脱出成功",
                                snap.runsStarted() + "回 / " + snap.extractions() + "回",
                                "ボス討伐 " + snap.bossKills() + "回",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "累計獲得お宝",
                                "¥" + formatCoins(snap.totalLootCoins()),
                                "称号: " + safeOrDefault(snap.rankName(), "見習い探索者"),
                                HubPanelView.TONE_OK));

        List<HubPanelView.Section> sections =
                List.of(
                        new HubPanelView.Section("レイド稼働状況", runRows),
                        new HubPanelView.Section("パーティ＆準備状況", partyRows),
                        new HubPanelView.Section("通算戦績", statsRows));

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACT_OPEN_UI,
                                "専用レイドUIを開く",
                                HubPanelView.STYLE_PRIMARY,
                                !snap.inRaidWorld()),
                        new HubPanelView.Action(
                                ACT_JOIN_RUN,
                                "進行中レイドへ参加",
                                HubPanelView.STYLE_SECONDARY,
                                snap.canJoinActiveRun()),
                        new HubPanelView.Action(
                                ACT_CANCEL_WAIT,
                                "待機キャンセル",
                                HubPanelView.STYLE_DANGER,
                                snap.canCancelWait()),
                        new HubPanelView.Action(
                                ACT_SELL_ARTIFACTS,
                                "お宝一括換金",
                                HubPanelView.STYLE_SECONDARY,
                                snap.carriedArtifactCount() > 0
                                        && !snap.exchangeInFlight()
                                        && !snap.inRaidWorld()),
                        new HubPanelView.Action(ACT_REFRESH, "最新化", HubPanelView.STYLE_SECONDARY, true));

        return new HubPanelView(
                ENTRY_RAID_STATUS,
                STATUS_TITLE,
                STATUS_SUBTITLE,
                statusBadge,
                badgeTone,
                metrics,
                sections,
                actions,
                safeOrDefault(notice, ""),
                noticeTone == null ? HubPanelView.TONE_INFO : noticeTone,
                refreshDashboard);
    }

    private HubPanelView handleOpPanel(UUID playerId, String actionId, String rawInput) {
        if (!runtime.isAdminOrOp(playerId)) {
            return HubPanelView.message(
                    ENTRY_OP_RAID,
                    OP_TITLE,
                    OP_SUBTITLE,
                    "権限なし",
                    HubPanelView.TONE_DANGER,
                    "アクセス権限",
                    "OP/管理者権限が必要",
                    "fugu.raid.admin",
                    "OPまたは管理者権限がないため表示・操作できません");
        }

        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;
        if (!actionId.isEmpty()) {
            switch (actionId) {
                case ACT_OPEN_OP_UI -> {
                    boolean opened = runtime.openCompanionUi(playerId, 4);
                    notice = opened ? "専用UI（OP管理タブ）を開きました" : "専用UIを開けませんでした（レイド内では使用不可）";
                    noticeTone = opened ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                }
                case ACT_OPEN_CODEX_UI -> {
                    boolean opened = runtime.openCompanionUi(playerId, 3);
                    notice = opened ? "専用UI（アイテム図鑑）を開きました" : "専用UIを開けませんでした（レイド内では使用不可）";
                    noticeTone = opened ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                }
                case ACT_OP_END -> {
                    ActionOutcome outcome = runtime.adminEndRun(playerId);
                    notice = outcome.message();
                    noticeTone = outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                    refreshDashboard = outcome.refreshDashboard();
                }
                case ACT_OP_REBUILD -> {
                    ActionOutcome outcome = runtime.adminRebuild(playerId, rawInput);
                    notice = outcome.message();
                    noticeTone = outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                    refreshDashboard = outcome.refreshDashboard();
                }
                case ACT_OP_RESETCD -> {
                    ActionOutcome outcome = runtime.adminResetCooldown(playerId, rawInput);
                    notice = outcome.message();
                    noticeTone = outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                    refreshDashboard = outcome.refreshDashboard();
                }
                case ACT_REFRESH -> {
                    notice = "最新の状態に更新しました";
                    noticeTone = HubPanelView.TONE_INFO;
                }
                default -> {
                    notice = "不明な操作です: " + actionId;
                    noticeTone = HubPanelView.TONE_WARN;
                }
            }
        }

        OpSnapshot snap = runtime.readOpSnapshot(playerId);
        return buildOpView(snap, notice, noticeTone, refreshDashboard);
    }

    static HubPanelView buildOpView(
            OpSnapshot snap, String notice, String noticeTone, boolean refreshDashboard) {
        String stateLabel = formatRunState(snap.runStateName());
        String stateTone = runStateTone(snap.runStateName());

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("稼働状態", stateLabel, stateTone),
                        new HubPanelView.Metric(
                                "参加者数",
                                snap.participantCount() + "人",
                                snap.participantCount() > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "テンプレート数",
                                snap.uniqueTemplates() + "/" + Math.max(1, snap.totalTemplates()),
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "生存Mob",
                                snap.aliveMobs() + "/" + snap.plannedMobs(),
                                snap.aliveMobs() > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO));

        List<HubPanelView.Row> metricRows = new ArrayList<>();
        metricRows.add(
                new HubPanelView.Row(
                        "生成メトリクス",
                        snap.runActiveOrStarting()
                                ? (safeOrDefault(snap.activeTierName(), "-")
                                        + " · 残り "
                                        + formatDuration(snap.remainingSec()))
                                : "待機中",
                        safeOrDefault(snap.metricsLine(), "metrics=none"),
                        HubPanelView.TONE_INFO));
        metricRows.add(
                new HubPanelView.Row(
                        "ワールド状態",
                        safeOrDefault(snap.activeRunId(), "runId=none"),
                        safeOrDefault(snap.statusLine(), "status=unavailable"),
                        stateTone));

        List<HubPanelView.Row> participantRows = new ArrayList<>();
        List<String> names =
                snap.participantNames() == null ? List.of() : snap.participantNames();
        if (names.isEmpty()) {
            participantRows.add(
                    new HubPanelView.Row(
                            "アクティブ参加者なし",
                            "0人",
                            "現在レイドに参加中のプレイヤーはいません",
                            HubPanelView.TONE_INFO));
        } else {
            for (String name : names) {
                if (participantRows.size() >= HubPanelView.MAX_ROWS_PER_SECTION) {
                    break;
                }
                participantRows.add(
                        new HubPanelView.Row(name, "参戦中", "", HubPanelView.TONE_OK));
            }
        }

        List<HubPanelView.Section> sections =
                List.of(
                        new HubPanelView.Section("稼働・生成メトリクス", metricRows),
                        new HubPanelView.Section("参加者一覧", participantRows));

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACT_OPEN_OP_UI,
                                "OP専用UI",
                                HubPanelView.STYLE_PRIMARY,
                                !snap.inRaidWorld()),
                        new HubPanelView.Action(
                                ACT_OPEN_CODEX_UI,
                                "図鑑31種",
                                HubPanelView.STYLE_SECONDARY,
                                !snap.inRaidWorld()),
                        new HubPanelView.Action(
                                ACT_OP_END,
                                "強制終了",
                                HubPanelView.STYLE_DANGER,
                                snap.runActiveOrStarting()),
                        new HubPanelView.Action(
                                ACT_OP_REBUILD,
                                "再生成",
                                HubPanelView.STYLE_SECONDARY,
                                !snap.runActiveOrStarting()),
                        new HubPanelView.Action(
                                ACT_OP_RESETCD, "CDリセット", HubPanelView.STYLE_SECONDARY, true),
                        new HubPanelView.Action(ACT_REFRESH, "最新化", HubPanelView.STYLE_SECONDARY, true));

        HubPanelView.Input input =
                new HubPanelView.Input(
                        "シード数値 または CD対象プレイヤー名", "", HubPanelView.Input.MODE_TEXT, 32);

        return new HubPanelView(
                ENTRY_OP_RAID,
                OP_TITLE,
                OP_SUBTITLE,
                stateLabel,
                stateTone,
                metrics,
                sections,
                actions,
                safeOrDefault(notice, ""),
                noticeTone == null ? HubPanelView.TONE_INFO : noticeTone,
                refreshDashboard,
                input);
    }

    private static String formatRunState(String raw) {
        if (raw == null || raw.isBlank()) {
            return "待機中";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "STARTING" -> "開始準備中";
            case "ACTIVE" -> "進行中";
            case "FINISHING" -> "精算終了中";
            case "ENDED" -> "終了済み";
            default -> "待機中";
        };
    }

    private static String runStateTone(String raw) {
        if (raw == null || raw.isBlank()) {
            return HubPanelView.TONE_INFO;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "ACTIVE" -> HubPanelView.TONE_OK;
            case "STARTING", "FINISHING" -> HubPanelView.TONE_WARN;
            default -> HubPanelView.TONE_INFO;
        };
    }

    private static String formatDuration(long totalSec) {
        long sec = Math.max(0L, totalSec);
        long m = sec / 60L;
        long s = sec % 60L;
        return String.format(Locale.ROOT, "%d:%02d", m, s);
    }

    private static String formatCoins(long coins) {
        return NumberFormat.getIntegerInstance(Locale.US).format(Math.max(0L, coins));
    }

    private static String safeOrDefault(String raw, String fallback) {
        return (raw == null || raw.isEmpty()) ? fallback : raw;
    }

    private static HubPanelView offlineView(String entryId) {
        boolean op = ENTRY_OP_RAID.equals(entryId);
        return HubPanelView.message(
                entryId,
                op ? OP_TITLE : STATUS_TITLE,
                op ? OP_SUBTITLE : STATUS_SUBTITLE,
                "オフライン",
                HubPanelView.TONE_WARN,
                "状態",
                "オフラインです",
                "-",
                "オンライン中に再度お試しください");
    }

    private static HubPanelView stoppedView(String entryId) {
        boolean op = ENTRY_OP_RAID.equals(entryId);
        return HubPanelView.message(
                entryId,
                op ? OP_TITLE : STATUS_TITLE,
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "FuguRaid",
                "状態",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static final class PluginRuntime implements Runtime {
        private final JavaPlugin plugin;
        private final RaidWorldService worldService;
        private final RaidRunService runService;
        private final RaidMobService mobService;
        private final RaidLobbyService lobbyService;
        private final RaidStatsStore statsStore;
        private final RaidArtifactExchangeService exchangeService;
        private final RaidCompanionBridge companionBridge;

        PluginRuntime(
                JavaPlugin plugin,
                RaidWorldService worldService,
                RaidRunService runService,
                RaidMobService mobService,
                RaidLobbyService lobbyService,
                RaidStatsStore statsStore,
                RaidArtifactExchangeService exchangeService,
                RaidCompanionBridge companionBridge) {
            this.plugin = Objects.requireNonNull(plugin, "plugin");
            this.worldService = Objects.requireNonNull(worldService, "worldService");
            this.runService = Objects.requireNonNull(runService, "runService");
            this.mobService = mobService;
            this.lobbyService = Objects.requireNonNull(lobbyService, "lobbyService");
            this.statsStore = statsStore;
            this.exchangeService = exchangeService;
            this.companionBridge = companionBridge;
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
        public boolean hasUsePermission(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission("fugu.raid.use");
        }

        @Override
        public boolean isAdminOrOp(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission("fugu.raid.admin");
        }

        @Override
        public boolean isInRaidOrActive(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null
                    && (worldService.isInRaid(player) || runService.isActiveParticipant(playerId));
        }

        @Override
        public boolean openCompanionUi(UUID playerId, int tab) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline() || companionBridge == null) {
                return false;
            }
            return companionBridge.open(player, tab);
        }

        @Override
        public ActionOutcome joinActiveRun(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return ActionOutcome.fail("オンラインプレイヤーが見つかりません");
            }
            if (isInRaidOrActive(playerId)) {
                return ActionOutcome.fail("すでにレイドに参加しています");
            }
            RaidRunState st = runService.state();
            if (st == RaidRunState.STARTING) {
                return ActionOutcome.fail("レイド準備中のため途中参加できません（開始後は同一パーティのみ /raid join 可）");
            }
            if (st != RaidRunState.ACTIVE) {
                return ActionOutcome.fail("進行中のレイドランはありません");
            }
            if (runService.hasParticipated(playerId)) {
                return ActionOutcome.fail("このレイドランにはすでに精算済みのため再参加できません");
            }
            // B-271 §8.4: join is asynchronous (charge/revalidate/teleport). Until its
            // confirmation callback has actually fired, report only accepted/processing —
            // never success. A callback that already fired synchronously decides the outcome.
            java.util.concurrent.atomic.AtomicBoolean settled =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            java.util.concurrent.atomic.AtomicBoolean confirmed =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            runService.joinRun(
                    player,
                    result -> {
                        confirmed.set(result);
                        settled.set(true);
                    });
            if (!settled.get()) {
                return ActionOutcome.processing(
                        "参加を受け付けました（処理中）。確定結果はチャットでご確認ください");
            }
            return confirmed.get()
                    ? ActionOutcome.okRefresh("レイドランに参加しました")
                    : ActionOutcome.fail("参加できませんでした（チャットを確認してください）");
        }

        @Override
        public ActionOutcome cancelPendingWait(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return ActionOutcome.fail("オンラインプレイヤーが見つかりません");
            }
            if (runService.handleLeave(player)) {
                return ActionOutcome.okRefresh("レイド開始の待機をキャンセルしました");
            }
            return ActionOutcome.fail("キャンセル可能な待機状態ではありません");
        }

        @Override
        public ActionOutcome sellArtifacts(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return ActionOutcome.fail("オンラインプレイヤーが見つかりません");
            }
            if (exchangeService == null) {
                return ActionOutcome.fail("換金サービスが利用できません");
            }
            if (isInRaidOrActive(playerId)) {
                return ActionOutcome.fail("レイド内では換金できません（脱出後に利用してください）");
            }
            if (exchangeService.isInFlight(playerId)) {
                return ActionOutcome.fail("換金処理中です…しばらくお待ちください");
            }
            RaidArtifactExchangeService.AppraisalSummary summary =
                    exchangeService.summarizeCarriedExtracted(player);
            if (summary.itemCount() <= 0 || summary.totalMinor() <= 0L) {
                return ActionOutcome.fail("換金可能な脱出済み鑑定お宝を所持していません");
            }
            exchangeService.exchangeAllExtracted(
                    player,
                    () -> {
                        if (companionBridge != null) {
                            companionBridge.refreshIfOpen(playerId);
                        }
                    });
            return ActionOutcome.okRefresh("鑑定お宝 " + summary.itemCount() + "点の換金を実行しました");
        }

        @Override
        public StatusSnapshot readStatusSnapshot(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            boolean inRaidWorld =
                    player != null
                            && (worldService.isInRaid(player)
                                    || runService.isActiveParticipant(playerId));
            RaidRunState st = runService.state();
            RaidTier activeTier = runService.activeTier();
            String activeTierName = activeTier == null ? "" : activeTier.displayName();
            String activeRunId = runService.activeRunId() == null ? "" : runService.activeRunId();
            boolean canJoin =
                    st == RaidRunState.ACTIVE
                            && !runService.hasParticipated(playerId)
                            && !inRaidWorld;
            boolean canCancelWait = runService.isPendingStarter(playerId);

            RaidStatsStore.PlayerStats ps =
                    statsStore != null
                            ? statsStore.snapshot(playerId)
                            : new RaidStatsStore.PlayerStats(playerId);

            RaidParty party = lobbyService.partyOf(playerId);
            RaidTier selectedTier = lobbyService.preferredTier(playerId);
            List<String> memberSummaries = new ArrayList<>();
            if (party != null) {
                for (UUID memberId : party.members()) {
                    String name = RaidLobbyService.resolvePlayerName(memberId);
                    String tag =
                            party.isLeader(memberId)
                                    ? "★"
                                    : (party.isReady(memberId) ? "✓" : "…");
                    memberSummaries.add(tag + name);
                }
            }
            int inviteCount = lobbyService.incomingInvitesFor(playerId).size();
            RaidArtifactExchangeService.AppraisalSummary lootSummary =
                    (player != null && exchangeService != null)
                            ? exchangeService.summarizeCarriedExtracted(player)
                            : new RaidArtifactExchangeService.AppraisalSummary(0, 0L, 0L);
            boolean inFlight = exchangeService != null && exchangeService.isInFlight(playerId);

            return new StatusSnapshot(
                    inRaidWorld,
                    st.name(),
                    runService.isBusy(),
                    activeRunId,
                    activeTierName,
                    runService.remainingSeconds(),
                    runService.participantCount(),
                    canJoin,
                    canCancelWait,
                    ps.rank().displayName(),
                    ps.runsStarted(),
                    ps.extractions(),
                    ps.bossKills(),
                    ps.totalLootCoins(),
                    selectedTier.displayName(),
                    party != null,
                    party != null && party.isLeader(playerId),
                    party != null && party.isAllReady(),
                    party != null ? party.memberCount() : 1,
                    RaidParty.MAX_MEMBERS,
                    List.copyOf(memberSummaries),
                    inviteCount,
                    lootSummary.itemCount(),
                    lootSummary.totalCoins(),
                    inFlight);
        }

        @Override
        public ActionOutcome adminEndRun(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return ActionOutcome.fail("オンライン管理者が見つかりません");
            }
            if (!runService.isRunActiveOrStarting()) {
                return ActionOutcome.fail("進行中のレイドランはありません");
            }
            runService.endRunByAdmin(player);
            return ActionOutcome.okRefresh("レイドを強制終了しました");
        }

        @Override
        public ActionOutcome adminRebuild(UUID playerId, String seedInput) {
            if (runService.isRunActiveOrStarting()) {
                return ActionOutcome.fail("レイド進行中は再生成できません。先に強制終了してください");
            }
            Long requestedSeed = null;
            if (seedInput != null && !seedInput.isBlank()) {
                try {
                    requestedSeed = Long.parseLong(seedInput.trim());
                } catch (NumberFormatException ex) {
                    return ActionOutcome.fail("シードは整数で指定してください: " + seedInput.trim());
                }
            }
            long seed = worldService.rebuildAsync(requestedSeed, playerId);
            return ActionOutcome.ok("マップ再生成を開始しました (seed=" + seed + ")");
        }

        @Override
        public ActionOutcome adminResetCooldown(UUID playerId, String targetInput) {
            if (statsStore == null) {
                return ActionOutcome.fail("戦績ストアが利用できません");
            }
            // B-271 (CB210): a degraded stats ledger refuses the reset; fail, never success.
            if (statsStore.isDegraded()) {
                return ActionOutcome.fail("戦績ストアが異常なためクールダウンをリセットできません");
            }
            Player actor = Bukkit.getPlayer(playerId);
            String targetName =
                    (targetInput == null || targetInput.isBlank())
                            ? (actor != null ? actor.getName() : "")
                            : targetInput.trim();
            if (targetName.isEmpty()) {
                return ActionOutcome.fail("対象プレイヤー名を指定してください");
            }
            Player online = Bukkit.getPlayerExact(targetName);
            if (online == null) {
                online = Bukkit.getPlayer(targetName);
            }
            UUID targetId =
                    online != null
                            ? online.getUniqueId()
                            : statsStore.findUuidByLastName(targetName);
            String resolvedName = online != null ? online.getName() : targetName;
            if (targetId == null && Bukkit.getServer() != null) {
                OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(targetName);
                if (cached != null) {
                    targetId = cached.getUniqueId();
                    if (cached.getName() != null && !cached.getName().isBlank()) {
                        resolvedName = cached.getName();
                    }
                }
            }
            if (targetId == null) {
                return ActionOutcome.fail("プレイヤーが見つかりません: " + targetName);
            }
            boolean cleared = statsStore.clearCooldowns(targetId);
            if (!cleared) {
                // §8.4: success only when the save succeeded. A failed save write-holds the
                // store (isDegraded), which is a failure reply — not "nothing to reset".
                if (statsStore.isDegraded()) {
                    return ActionOutcome.fail("戦績ストアが異常なためクールダウンをリセットできません");
                }
                return ActionOutcome.ok(resolvedName + " にリセット対象のクールダウンはありません");
            }
            if (online != null && online.isOnline()) {
                if (!targetId.equals(playerId)) {
                    online.sendMessage("§a[Raid] 管理者によりレイド入場クールダウンがリセットされました。");
                }
                if (companionBridge != null) {
                    companionBridge.refreshIfOpen(targetId, "管理者によりクールダウンがリセットされました", "info");
                }
            }
            return ActionOutcome.ok(resolvedName + " のクールダウンをリセットしました");
        }

        @Override
        public OpSnapshot readOpSnapshot(UUID playerId) {
            boolean inRaidWorld = isInRaidOrActive(playerId);
            int aliveMobs =
                    mobService != null ? mobService.aliveCount() : worldService.aliveMobCount();
            int uniqueTemplates = worldService.uniqueTemplateCount();
            int plannedMobs = worldService.plannedMobCount();
            String statusLine = worldService.status();
            if (!statusLine.contains("templates=")) {
                statusLine =
                        statusLine
                                + " "
                                + RaidCommand.formatP5StatusSuffix(
                                        uniqueTemplates, aliveMobs, plannedMobs);
            }
            RaidTier activeTier = runService.activeTier();
            List<String> participantNames =
                    runService.activeParticipants().stream()
                            .map(RaidLobbyService::resolvePlayerName)
                            .toList();
            return new OpSnapshot(
                    inRaidWorld,
                    runService.state().name(),
                    runService.isRunActiveOrStarting(),
                    runService.activeRunId() == null ? "" : runService.activeRunId(),
                    activeTier == null ? "" : activeTier.displayName(),
                    runService.remainingSeconds(),
                    runService.participantCount(),
                    uniqueTemplates,
                    RaidRoomCatalog.CATALOG_SIZE,
                    aliveMobs,
                    plannedMobs,
                    worldService.metricsLine(),
                    statusLine,
                    participantNames);
        }
    }
}
