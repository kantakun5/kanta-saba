package dev.fugu.holdings;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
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

/** Inline companion panel provider for {@code op_holdings} (OP-only). */
public final class HoldingsOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_holdings";
    public static final String PERMISSION = "fugu.holdings.admin";
    public static final String ACTION_REQ_SCAN = "req_scan";
    public static final String ACTION_CONFIRM_SCAN = "confirm_scan";
    public static final String ACTION_CANCEL_SCAN = "cancel_scan";

    private static final int MAX_TRACKED_PLAYERS = 1024;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    private final FuguHoldingsPlugin plugin;
    private final Set<UUID> confirmingPlayers = ConcurrentHashMap.newKeySet();

    public HoldingsOpHubPanelProvider(FuguHoldingsPlugin plugin) {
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
        runOnMain(future, () -> future.complete(handleOnMain(request, false)));
        return future;
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(future, () -> future.complete(handleOnMain(request, true)));
        return future;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        confirmingPlayers.remove(event.getPlayer().getUniqueId());
    }

    public void clearState() {
        confirmingPlayers.clear();
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || !player.hasPermission(PERMISSION)) {
            return permissionDeniedView();
        }
        UUID adminId = player.getUniqueId();
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;

        if (isAction) {
            switch (request.actionId()) {
                case ACTION_REQ_SCAN -> {
                    if (confirmingPlayers.size() > MAX_TRACKED_PLAYERS
                            && !confirmingPlayers.contains(adminId)) {
                        confirmingPlayers.clear();
                    }
                    confirmingPlayers.add(adminId);
                    notice = "確認: オンラインプレイヤーと読込済み全チャンクの在庫走査を実行しますか？";
                    noticeTone = HubPanelView.TONE_WARN;
                }
                case ACTION_CONFIRM_SCAN -> {
                    if (!confirmingPlayers.remove(adminId)) {
                        notice = "確認期限が切れました。もう一度『手動スキャン実行』を押してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        FuguHoldingsPlugin.StatusSnapshot before = plugin.snapshotStatus();
                        if (!before.serviceAvailable()) {
                            notice = HoldingsTexts.noService();
                            noticeTone = HubPanelView.TONE_WARN;
                        } else if (before.trackedItems() <= 0) {
                            notice = HoldingsTexts.noTargets();
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            plugin.scan(player);
                            FuguHoldingsPlugin.StatusSnapshot after = plugin.snapshotStatus();
                            notice =
                                    after.queueSize() > 0
                                            ? "手動スキャンを開始しました（チャンクキュー " + after.queueSize() + "件）"
                                            : "手動スキャンを実行しました";
                            noticeTone = HubPanelView.TONE_OK;
                            refreshDashboard = true;
                        }
                    }
                }
                case ACTION_CANCEL_SCAN -> {
                    confirmingPlayers.remove(adminId);
                    notice = "手動スキャンをキャンセルしました";
                    noticeTone = HubPanelView.TONE_INFO;
                }
                default -> {
                    // Ignore unknown action.
                }
            }
        }

        FuguHoldingsPlugin.StatusSnapshot snap = plugin.snapshotStatus();
        boolean confirming = confirmingPlayers.contains(adminId);
        return buildView(
                        snap.lastSweepMillis(),
                        snap.queueSize(),
                        snap.reportedChunks(),
                        snap.serviceAvailable(),
                        snap.trackedItems(),
                        confirming,
                        ZoneId.systemDefault())
                .withNotice(notice, noticeTone, refreshDashboard);
    }

    private void runOnMain(CompletableFuture<HubPanelView> future, Runnable task) {
        if (!plugin.isEnabled()) {
            future.complete(stoppedView());
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            try {
                task.run();
            } catch (RuntimeException ex) {
                future.complete(stoppedView());
            }
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (RuntimeException ex) {
            future.complete(stoppedView());
        }
    }

    private static HubPanelView stoppedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】在庫スキャン・オラクル集計",
                "プレイヤー・コンテナ在庫の走査状況確認と手動スキャン",
                "停止中",
                HubPanelView.TONE_WARN,
                "在庫スキャン",
                "状態",
                "停止中",
                "プラグインが停止しているため操作できません");
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】在庫スキャン・オラクル集計",
                "プレイヤー・コンテナ在庫の走査状況確認と手動スキャン",
                "OP専用・権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERMISSION,
                HoldingsTexts.noPermission());
    }

    static HubPanelView buildView(
            long lastSweepMillis,
            int queueSize,
            int reportedChunks,
            boolean serviceAvailable,
            int trackedItems,
            boolean confirming,
            ZoneId zone) {
        ZoneId safeZone = zone == null ? ZoneId.systemDefault() : zone;
        String lastSweepText =
                lastSweepMillis <= 0L
                        ? "未実行"
                        : TIME_FMT.format(Instant.ofEpochMilli(lastSweepMillis).atZone(safeZone));
        String queueText = Math.max(0, queueSize) + "件";
        String serviceText =
                !serviceAvailable
                        ? "未接続"
                        : (trackedItems > 0 ? "稼働中 (" + trackedItems + "品目)" : "対象品目なし");
        String serviceTone =
                serviceAvailable && trackedItems > 0
                        ? HubPanelView.TONE_OK
                        : HubPanelView.TONE_WARN;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("最終走査時刻", lastSweepText, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "チャンクキュー",
                                queueText,
                                queueSize > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK),
                        new HubPanelView.Metric("集計サービス", serviceText, serviceTone),
                        new HubPanelView.Metric(
                                "記録済みチャンク", Math.max(0, reportedChunks) + "件", HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "最終定期走査",
                                lastSweepText,
                                "30分ごとの自動チャンク走査の最終開始時刻",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "チャンク走査キュー",
                                queueText,
                                "1tick あたり最大 " + HoldingsLogic.CHUNKS_PER_TICK + " チャンクずつ非同期処理",
                                queueSize > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "ItemHoldingsService",
                                serviceText,
                                "Oracle へプレイヤー/コンテナ保有量を報告します",
                                serviceTone));

        List<HubPanelView.Action> actions =
                confirming
                        ? List.of(
                                new HubPanelView.Action(
                                        ACTION_CONFIRM_SCAN,
                                        "確定: スキャン実行",
                                        HubPanelView.STYLE_DANGER,
                                        true),
                                new HubPanelView.Action(
                                        ACTION_CANCEL_SCAN,
                                        "キャンセル",
                                        HubPanelView.STYLE_SECONDARY,
                                        true))
                        : List.of(
                                new HubPanelView.Action(
                                        ACTION_REQ_SCAN,
                                        "手動スキャン実行",
                                        HubPanelView.STYLE_PRIMARY,
                                        true));

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】在庫スキャン・オラクル集計",
                "プレイヤー・コンテナ在庫の走査状況確認と手動スキャン",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("走査ステータス", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }
}
