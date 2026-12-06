package dev.fugu.jukebox.cmd;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.jukebox.FuguJukeboxPlugin;
import dev.fugu.jukebox.service.PlaybackSession;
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

/** Inline companion panel provider for {@code op_jukebox} (OP-only). */
public final class JukeboxOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_jukebox";
    public static final String PERMISSION = "fugujukebox.admin";

    public static final String ACTION_REQ_RELOAD = "req_reload";
    public static final String ACTION_CONFIRM_RELOAD = "confirm_reload";
    public static final String ACTION_REQ_CLEANUP = "req_cleanup";
    public static final String ACTION_CONFIRM_CLEANUP = "confirm_cleanup";
    public static final String ACTION_REQ_CANCEL_JOBS = "req_cancel_jobs";
    public static final String ACTION_CONFIRM_CANCEL_JOBS = "confirm_cancel_jobs";
    public static final String ACTION_CANCEL_OP = "cancel_op";

    private static final int MAX_TRACKED_PLAYERS = 1024;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    enum PendingOp {
        RELOAD,
        CLEANUP,
        CANCEL_JOBS
    }

    record SessionSummary(String ownerName, String mode, String title) {}

    private final FuguJukeboxPlugin plugin;
    private final Map<UUID, PendingOp> pendingByAdmin = new ConcurrentHashMap<>();

    public JukeboxOpHubPanelProvider(FuguJukeboxPlugin plugin) {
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
        pendingByAdmin.remove(event.getPlayer().getUniqueId());
    }

    public void clearState() {
        pendingByAdmin.clear();
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || !player.hasPermission(PERMISSION)) {
            return permissionDeniedView();
        }
        UUID adminId = player.getUniqueId();
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;

        if (isAction) {
            switch (request.actionId()) {
                case ACTION_REQ_RELOAD -> {
                    putBounded(pendingByAdmin, adminId, PendingOp.RELOAD);
                    notice = "確認: FuguJukebox の設定とライブラリを再読込しますか？";
                    noticeTone = HubPanelView.TONE_WARN;
                }
                case ACTION_CONFIRM_RELOAD -> {
                    PendingOp pending = pendingByAdmin.remove(adminId);
                    if (pending != PendingOp.RELOAD) {
                        notice = "確認期限が切れました。もう一度『設定再読込』を押してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        plugin.reloadJukeboxConfig();
                        notice = "Jukebox 設定・ライブラリを再読込しました";
                        noticeTone = HubPanelView.TONE_OK;
                    }
                }
                case ACTION_REQ_CLEANUP -> {
                    putBounded(pendingByAdmin, adminId, PendingOp.CLEANUP);
                    notice = "確認: 孤児ホログラムと背負い表示をすべて回収しますか？";
                    noticeTone = HubPanelView.TONE_WARN;
                }
                case ACTION_CONFIRM_CLEANUP -> {
                    PendingOp pending = pendingByAdmin.remove(adminId);
                    if (pending != PendingOp.CLEANUP) {
                        notice = "確認期限が切れました。もう一度『孤児ホログラム回収』を押してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        int removed = plugin.hologramService().forceCleanupAllTaggedDisplays();
                        plugin.backpackService().despawnAllBackDisplays();
                        notice = "孤児ディスプレイを回収しました: " + removed + "件";
                        noticeTone = HubPanelView.TONE_OK;
                    }
                }
                case ACTION_REQ_CANCEL_JOBS -> {
                    putBounded(pendingByAdmin, adminId, PendingOp.CANCEL_JOBS);
                    notice = "確認: 実行中の全 yt-dlp 取込ジョブを取消しますか？";
                    noticeTone = HubPanelView.TONE_WARN;
                }
                case ACTION_CONFIRM_CANCEL_JOBS -> {
                    PendingOp pending = pendingByAdmin.remove(adminId);
                    if (pending != PendingOp.CANCEL_JOBS) {
                        notice = "確認期限が切れました。もう一度『取込ジョブ取消』を押してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        List<String> ids = List.copyOf(plugin.ingestService().activeJobIds());
                        int cancelled = 0;
                        for (String jobId : ids) {
                            if (plugin.ingestService().cancelJob(jobId)) {
                                cancelled++;
                            }
                        }
                        notice =
                                ids.isEmpty()
                                        ? "実行中の取込ジョブはありません"
                                        : "取込ジョブを取り消しました: " + cancelled + "/" + ids.size() + "件";
                        noticeTone = cancelled > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO;
                    }
                }
                case ACTION_CANCEL_OP -> {
                    pendingByAdmin.remove(adminId);
                    notice = "操作をキャンセルしました";
                    noticeTone = HubPanelView.TONE_INFO;
                }
                default -> {
                    // Refresh view.
                }
            }
        }

        List<SessionSummary> sessions = new ArrayList<>();
        for (PlaybackSession s : plugin.playbackManager().activeSessions()) {
            sessions.add(new SessionSummary(s.ownerName(), s.mode().name(), s.displayTitle()));
        }
        int activeJobs = plugin.ingestService().activeJobCount();
        long usedBytes = plugin.quotaManager().totalUsedBytes();
        long maxTotalBytes = plugin.jukeboxConfig().maxTotalBytes();
        String mediaMode = plugin.jukeboxConfig().mediaMode().name();
        PendingOp pending = pendingByAdmin.get(adminId);

        return buildView(mediaMode, sessions, activeJobs, usedBytes, maxTotalBytes, pending)
                .withNotice(notice, noticeTone, false);
    }

    private static <V> void putBounded(Map<UUID, V> map, UUID key, V value) {
        if (map.size() > MAX_TRACKED_PLAYERS && !map.containsKey(key)) {
            map.clear();
        }
        map.put(key, value);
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
                "【OP専用】Jukebox管理・回収",
                "設定再読込・孤児ホログラム回収・取込ジョブ取消",
                "停止中",
                HubPanelView.TONE_WARN,
                "Jukebox管理",
                "状態",
                "停止中",
                "プラグインが停止しているため操作できません");
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】Jukebox管理・回収",
                "設定再読込・孤児ホログラム回収・取込ジョブ取消",
                "OP専用・権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERMISSION,
                "Jukebox 管理操作には fugujukebox.admin が必要です");
    }

    static HubPanelView buildView(
            String mediaMode,
            List<SessionSummary> sessions,
            int activeJobs,
            long usedBytes,
            long maxTotalBytes,
            PendingOp pending) {
        List<SessionSummary> safeSessions = sessions == null ? List.of() : sessions;
        String diskText = formatMb(usedBytes);
        String quotaText =
                maxTotalBytes > 0L ? diskText + " / " + formatMb(maxTotalBytes) : diskText;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "再生セッション",
                                safeSessions.size() + "件",
                                safeSessions.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "取込ジョブ",
                                Math.max(0, activeJobs) + "件",
                                activeJobs > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("ディスク使用量", diskText, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "メディアモード",
                                mediaMode == null || mediaMode.isBlank() ? "-" : mediaMode,
                                HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows = new ArrayList<>();
        rows.add(
                new HubPanelView.Row(
                        "ストレージ使用状況",
                        quotaText,
                        "取り込み済み音声キャッシュの総容量",
                        HubPanelView.TONE_INFO));
        if (safeSessions.isEmpty()) {
            rows.add(
                    new HubPanelView.Row(
                            "再生中のJukebox", "なし", "現在再生中のセッションはありません", HubPanelView.TONE_INFO));
        } else {
            int limit = Math.min(HubPanelView.MAX_ROWS_PER_SECTION - 1, safeSessions.size());
            for (int i = 0; i < limit; i++) {
                SessionSummary s = safeSessions.get(i);
                rows.add(
                        new HubPanelView.Row(
                                s.ownerName(),
                                s.mode(),
                                s.title(),
                                HubPanelView.TONE_OK));
            }
        }

        List<HubPanelView.Action> actions = new ArrayList<>();
        if (pending != null) {
            String confirmId =
                    switch (pending) {
                        case RELOAD -> ACTION_CONFIRM_RELOAD;
                        case CLEANUP -> ACTION_CONFIRM_CLEANUP;
                        case CANCEL_JOBS -> ACTION_CONFIRM_CANCEL_JOBS;
                    };
            String confirmLabel =
                    switch (pending) {
                        case RELOAD -> "確定: 設定再読込";
                        case CLEANUP -> "確定: 孤児回収";
                        case CANCEL_JOBS -> "確定: ジョブ取消";
                    };
            actions.add(
                    new HubPanelView.Action(confirmId, confirmLabel, HubPanelView.STYLE_DANGER, true));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_CANCEL_OP, "キャンセル", HubPanelView.STYLE_SECONDARY, true));
        } else {
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REQ_RELOAD, "設定再読込", HubPanelView.STYLE_PRIMARY, true));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REQ_CLEANUP, "孤児ホログラム回収", HubPanelView.STYLE_DANGER, true));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REQ_CANCEL_JOBS,
                            "実行中ジョブ取消",
                            HubPanelView.STYLE_DANGER,
                            activeJobs > 0));
        }

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】Jukebox管理・回収",
                "再生状況・ディスク使用量・孤児回収・ジョブ取消",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("稼働状況・セッション", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private static String formatMb(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", Math.max(0L, bytes) / (1024.0 * 1024.0));
    }
}
