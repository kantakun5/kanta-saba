package dev.fugu.jukebox.hub;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.jukebox.FuguJukeboxPlugin;
import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.ingest.YtDlpIngestService;
import dev.fugu.jukebox.net.JukeboxChannelHandler;
import dev.fugu.jukebox.service.BackpackService;
import dev.fugu.jukebox.service.PlaybackManager;
import dev.fugu.jukebox.service.PlaybackSession;
import dev.fugu.jukebox.service.SyncListenService;
import dev.fugu.jukebox.service.WorldHologramService;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.LibraryStore;
import dev.fugu.jukebox.store.QuotaManager;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Inline Companion {@code /menu} panel provider for {@code jukebox_sync} and {@code op_jukebox}.
 */
public final class JukeboxHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_SYNC = "jukebox_sync";
    public static final String ENTRY_OP = "op_jukebox";

    public static final String ACT_OPEN_SYNC_UI = "open_sync_ui";
    public static final String ACT_OPEN_LIBRARY_UI = "open_library_ui";
    public static final String ACT_STOP_SYNC = "stop_sync";
    public static final String ACT_TOGGLE_ALLOW = "toggle_allow";
    public static final String ACT_REFRESH = "refresh";
    public static final String PREFIX_LISTEN = "listen_";

    public static final String ACT_RELOAD = "reload";
    public static final String ACT_CLEANUP = "cleanup";
    public static final String ACT_OPEN_UI = "open_ui";
    public static final String PREFIX_CANCEL_JOB = "cancel_job_";

    static final int MAX_TRACKED_PLAYERS = 2048;

    private static final String SYNC_TITLE = "同期聴取・周囲の音楽";
    private static final String SYNC_SUBTITLE = "他プレイヤーの曲を3D/2D同期再生";
    private static final String OP_TITLE = "Jukebox管理・回収";
    private static final String OP_SUBTITLE = "セッション・ジョブ・回収管理";

    private static final Set<String> SUPPORTED = Set.of(ENTRY_SYNC, ENTRY_OP);

    record SyncStartOutcome(boolean accepted, String hostName, String errorMessage) {}

    record OwnPlaybackInfo(String title, String artist, String modeLabel, boolean paused) {}

    record SyncSnapshot(
            boolean allowSync,
            UUID syncHostUuid,
            String syncHostName,
            String syncTrackTitle,
            String syncTrackArtist,
            String syncSpatialMode,
            boolean syncPaused,
            OwnPlaybackInfo ownPlayback,
            int myListenersCount,
            List<JukeboxProtocol.SyncTarget> targets) {}

    record OpSessionRow(
            String ownerName, String modeLabel, String title, boolean paused, int syncListenerCount) {}

    record OpRecoveryRow(String ownerName, String instanceIdShort, long version) {}

    record OpSnapshot(
            List<OpSessionRow> sessions,
            int registeredCount,
            List<String> activeJobIds,
            String mediaModeLabel,
            long totalUsedBytes,
            List<OpRecoveryRow> recoveryList) {}

    interface Runtime {
        boolean isEnabled();

        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        boolean isOnline(UUID playerId);

        boolean hasUsePermission(UUID playerId);

        boolean isAdminOrOp(UUID playerId);

        boolean openUi(UUID playerId, String tab);

        SyncStartOutcome startSyncListen(UUID playerId, UUID hostUuid);

        boolean stopSyncListen(UUID playerId);

        boolean toggleAllowSyncListen(UUID playerId);

        SyncSnapshot readSyncSnapshot(UUID playerId);

        void reloadConfig();

        int cleanupDisplays();

        boolean cancelJob(String jobId);

        OpSnapshot readOpSnapshot();
    }

    private final Runtime runtime;
    private final Map<UUID, Map<String, UUID>> listenSlotsByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, String>> cancelJobSlotsByPlayer = new ConcurrentHashMap<>();

    public JukeboxHubPanelProvider(FuguJukeboxPlugin plugin) {
        this(new PluginRuntime(Objects.requireNonNull(plugin, "plugin")));
    }

    JukeboxHubPanelProvider(Runtime runtime) {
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
        if (event == null || event.getPlayer() == null) {
            return;
        }
        UUID playerId = event.getPlayer().getUniqueId();
        listenSlotsByPlayer.remove(playerId);
        cancelJobSlotsByPlayer.remove(playerId);
    }

    public void clearState() {
        listenSlotsByPlayer.clear();
        cancelJobSlotsByPlayer.clear();
    }

    int trackedListenPlayerCount() {
        return listenSlotsByPlayer.size();
    }

    int trackedCancelJobPlayerCount() {
        return cancelJobSlotsByPlayer.size();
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
                    "Jukebox",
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
        if (ENTRY_SYNC.equals(entryId)) {
            return handleSyncPanel(playerId, actionId);
        }
        return handleOpPanel(playerId, actionId);
    }

    private HubPanelView handleSyncPanel(UUID playerId, String actionId) {
        if (!runtime.hasUsePermission(playerId)) {
            listenSlotsByPlayer.remove(playerId);
            return HubPanelView.message(
                    ENTRY_SYNC,
                    SYNC_TITLE,
                    SYNC_SUBTITLE,
                    "権限なし",
                    HubPanelView.TONE_DANGER,
                    "アクセス権限",
                    "権限不足",
                    "fugujukebox.use が必要です",
                    "権限がないため操作できません");
        }

        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (!actionId.isEmpty()) {
            if (ACT_OPEN_SYNC_UI.equals(actionId)) {
                boolean ok = runtime.openUi(playerId, "sync");
                notice = ok ? "同期・設定タブを開きました" : "UIを開けませんでした";
                noticeTone = ok ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
            } else if (ACT_OPEN_LIBRARY_UI.equals(actionId)) {
                boolean ok = runtime.openUi(playerId, "library");
                notice = ok ? "ライブラリを開きました" : "UIを開けませんでした";
                noticeTone = ok ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
            } else if (ACT_STOP_SYNC.equals(actionId)) {
                boolean stopped = runtime.stopSyncListen(playerId);
                notice = stopped ? "同期聴取を解除しました" : "現在同期聴取していません";
                noticeTone = stopped ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO;
            } else if (ACT_TOGGLE_ALLOW.equals(actionId)) {
                boolean nextAllow = runtime.toggleAllowSyncListen(playerId);
                notice = "同期許可を " + (nextAllow ? "ON" : "OFF") + " にしました";
                noticeTone = HubPanelView.TONE_OK;
            } else if (ACT_REFRESH.equals(actionId)) {
                notice = "最新の状態に更新しました";
                noticeTone = HubPanelView.TONE_INFO;
            } else if (actionId.startsWith(PREFIX_LISTEN)) {
                Map<String, UUID> slots = listenSlotsByPlayer.get(playerId);
                UUID hostUuid = slots == null ? null : slots.get(actionId);
                if (hostUuid == null) {
                    notice = "対象の同期候補が見つかりません（最新化して再選択してください）";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    SyncStartOutcome outcome = runtime.startSyncListen(playerId, hostUuid);
                    if (outcome != null && outcome.accepted()) {
                        notice = "同期聴取を開始しました: " + outcome.hostName();
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        String err = outcome == null ? "" : outcome.errorMessage();
                        notice = err.isEmpty() ? "同期聴取を開始できませんでした" : err;
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
            }
        }

        SyncSnapshot snap = runtime.readSyncSnapshot(playerId);
        Map<String, UUID> nextSlots = new LinkedHashMap<>();
        HubPanelView view = buildSyncView(snap, notice, noticeTone, nextSlots);
        if (nextSlots.isEmpty()) {
            listenSlotsByPlayer.remove(playerId);
        } else {
            putBounded(listenSlotsByPlayer, playerId, Map.copyOf(nextSlots));
        }
        return view;
    }

    static HubPanelView buildSyncView(SyncSnapshot snap, String notice, String noticeTone) {
        return buildSyncView(snap, notice, noticeTone, null);
    }

    static HubPanelView buildSyncView(
            SyncSnapshot snap, String notice, String noticeTone, Map<String, UUID> slotOut) {
        boolean synced = snap.syncHostUuid() != null;
        String spatialLabel = JukeboxProtocol.SPATIAL_MODE_3D.equalsIgnoreCase(snap.syncSpatialMode()) ? "3D" : "2D";
        List<JukeboxProtocol.SyncTarget> targets = snap.targets() == null ? List.of() : snap.targets();

        String statusBadge;
        String statusTone;
        if (synced) {
            statusBadge = "同期中 (" + spatialLabel + ")";
            statusTone = HubPanelView.TONE_OK;
        } else if (snap.ownPlayback() != null) {
            statusBadge = "自機再生中";
            statusTone = HubPanelView.TONE_INFO;
        } else {
            statusBadge = "待機中";
            statusTone = HubPanelView.TONE_INFO;
        }

        List<HubPanelView.Metric> metrics = List.of(
                new HubPanelView.Metric(
                        "同期状態",
                        synced ? (snap.syncHostName() + " (" + spatialLabel + ")") : "未同期",
                        synced ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                new HubPanelView.Metric(
                        "同期許可",
                        snap.allowSync() ? "ON" : "OFF",
                        snap.allowSync() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                new HubPanelView.Metric(
                        "同期可能",
                        targets.size() + "人",
                        targets.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK),
                new HubPanelView.Metric(
                        "自分のリスナー",
                        snap.myListenersCount() + "人",
                        snap.myListenersCount() > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));

        List<HubPanelView.Row> currentRows = new ArrayList<>();
        if (synced) {
            String title = safeOrDefault(snap.syncTrackTitle(), "無題");
            String artist = snap.syncTrackArtist() == null || snap.syncTrackArtist().isEmpty()
                    ? ""
                    : " - " + snap.syncTrackArtist();
            currentRows.add(new HubPanelView.Row(
                    "同期再生: " + safeOrDefault(snap.syncHostName(), "Host"),
                    spatialLabel + "同期" + (snap.syncPaused() ? " (一時停止)" : ""),
                    title + artist + " / 空間モード: " + spatialLabel,
                    HubPanelView.TONE_OK));
        } else if (snap.ownPlayback() != null) {
            OwnPlaybackInfo own = snap.ownPlayback();
            String title = safeOrDefault(own.title(), "無題");
            String artist = own.artist() == null || own.artist().isEmpty() ? "" : " - " + own.artist();
            currentRows.add(new HubPanelView.Row(
                    "自機再生: " + title,
                    own.modeLabel() + (own.paused() ? " (一時停止)" : ""),
                    (artist.isEmpty() ? "" : artist.substring(3) + " / ") + "同期リスナー " + snap.myListenersCount() + "人",
                    HubPanelView.TONE_INFO));
        } else {
            currentRows.add(new HubPanelView.Row(
                    "再生なし",
                    "待機中",
                    "下のプレイヤーをクリックすると同期聴取できます（/jb ui で自機再生も可）",
                    HubPanelView.TONE_INFO));
        }

        List<HubPanelView.Row> targetRows = new ArrayList<>();
        if (targets.isEmpty()) {
            targetRows.add(new HubPanelView.Row(
                    "同期できるオンラインプレイヤーはいません",
                    "0人",
                    "他プレイヤーがカスタム曲を再生中（かつ同期許可ON）になるとここに表示されます",
                    HubPanelView.TONE_INFO));
        } else {
            int slotIdx = 0;
            for (JukeboxProtocol.SyncTarget target : targets) {
                if (targetRows.size() >= HubPanelView.MAX_ROWS_PER_SECTION) {
                    break;
                }
                boolean alreadySynced = synced
                        && target.ownerUuid() != null
                        && snap.syncHostUuid().toString().equalsIgnoreCase(target.ownerUuid());
                String distLabel = formatSyncTargetDistance(target);
                String rowLabel = (target.ownerName() != null
                        && !target.ownerName().isEmpty()
                        && !target.ownerName().equals(target.playerName()))
                        ? (target.playerName() + " → " + target.ownerName())
                        : safeOrDefault(target.playerName(), target.ownerName());
                String rowValue = (alreadySynced ? "同期中 · " : "") + distLabel;
                String trackTitle = safeOrDefault(target.title(), "不明な曲");
                String artistPart = (target.artist() == null || target.artist().isEmpty())
                        ? ""
                        : " - " + target.artist();
                String subtext = trackTitle + artistPart + " (聴取 " + target.syncedCount() + "人)";
                String rowActionId = "";
                if (alreadySynced) {
                    rowActionId = ACT_STOP_SYNC;
                } else {
                    UUID targetUuid = parseUuidOrNull(target.playerUuid());
                    if (targetUuid != null) {
                        String slotId = PREFIX_LISTEN + slotIdx;
                        slotIdx++;
                        if (slotOut != null) {
                            slotOut.put(slotId, targetUuid);
                        }
                        rowActionId = slotId;
                    }
                }
                targetRows.add(new HubPanelView.Row(
                        rowLabel,
                        rowValue,
                        subtext,
                        alreadySynced ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                        rowActionId));
            }
        }

        List<HubPanelView.Section> sections = List.of(
                new HubPanelView.Section("現在の再生・同期状態", currentRows),
                new HubPanelView.Section("同期聴取できるオンラインプレイヤー", targetRows));

        List<HubPanelView.Action> actions = List.of(
                new HubPanelView.Action(ACT_OPEN_SYNC_UI, "同期タブを開く", HubPanelView.STYLE_PRIMARY, true),
                new HubPanelView.Action(ACT_OPEN_LIBRARY_UI, "ライブラリを開く", HubPanelView.STYLE_SECONDARY, true),
                new HubPanelView.Action(ACT_STOP_SYNC, "同期解除", HubPanelView.STYLE_DANGER, synced),
                new HubPanelView.Action(
                        ACT_TOGGLE_ALLOW,
                        snap.allowSync() ? "許可OFF" : "許可ON",
                        HubPanelView.STYLE_SECONDARY,
                        true),
                new HubPanelView.Action(ACT_REFRESH, "最新化", HubPanelView.STYLE_SECONDARY, true));

        return new HubPanelView(
                ENTRY_SYNC,
                SYNC_TITLE,
                SYNC_SUBTITLE,
                statusBadge,
                statusTone,
                metrics,
                sections,
                actions,
                safeOrDefault(notice, ""),
                noticeTone == null ? HubPanelView.TONE_INFO : noticeTone,
                false);
    }

    private HubPanelView handleOpPanel(UUID playerId, String actionId) {
        if (!runtime.isAdminOrOp(playerId)) {
            cancelJobSlotsByPlayer.remove(playerId);
            return HubPanelView.message(
                    ENTRY_OP,
                    OP_TITLE,
                    OP_SUBTITLE,
                    "権限なし",
                    HubPanelView.TONE_DANGER,
                    "アクセス権限",
                    "OP/管理者権限が必要",
                    "fugujukebox.admin",
                    "OPまたは管理者権限がないため表示・操作できません");
        }

        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (!actionId.isEmpty()) {
            if (ACT_RELOAD.equals(actionId)) {
                runtime.reloadConfig();
                notice = "設定とライブラリをリロードしました";
                noticeTone = HubPanelView.TONE_OK;
            } else if (ACT_CLEANUP.equals(actionId)) {
                int removed = runtime.cleanupDisplays();
                notice = "孤児ホログラム・背負い表示を回収しました: " + removed + "件";
                noticeTone = HubPanelView.TONE_OK;
            } else if (ACT_OPEN_UI.equals(actionId)) {
                boolean ok = runtime.openUi(playerId, "library");
                notice = ok ? "Jukebox UIを開きました" : "Jukebox UIを開けませんでした";
                noticeTone = ok ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
            } else if (ACT_REFRESH.equals(actionId)) {
                notice = "最新の状態に更新しました";
                noticeTone = HubPanelView.TONE_INFO;
            } else if (actionId.startsWith(PREFIX_CANCEL_JOB)) {
                Map<String, String> slots = cancelJobSlotsByPlayer.get(playerId);
                String jobId = slots == null ? null : slots.get(actionId);
                if (jobId == null || jobId.isEmpty()) {
                    notice = "対象のジョブが見つかりません（最新化して再確認してください）";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    boolean cancelled = runtime.cancelJob(jobId);
                    notice = cancelled
                            ? "取込ジョブをキャンセルしました: " + jobId
                            : "ジョブが見つかりません: " + jobId;
                    noticeTone = cancelled ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                }
            }
        }

        OpSnapshot snap = runtime.readOpSnapshot();
        Map<String, String> nextJobSlots = new LinkedHashMap<>();
        HubPanelView view = buildOpView(snap, notice, noticeTone, nextJobSlots);
        if (nextJobSlots.isEmpty()) {
            cancelJobSlotsByPlayer.remove(playerId);
        } else {
            putBounded(cancelJobSlotsByPlayer, playerId, Map.copyOf(nextJobSlots));
        }
        return view;
    }

    static HubPanelView buildOpView(OpSnapshot snap, String notice, String noticeTone) {
        return buildOpView(snap, notice, noticeTone, null);
    }

    static HubPanelView buildOpView(
            OpSnapshot snap, String notice, String noticeTone, Map<String, String> jobSlotOut) {
        List<OpSessionRow> sessions = snap.sessions() == null ? List.of() : snap.sessions();
        List<String> jobs = snap.activeJobIds() == null ? List.of() : snap.activeJobIds();
        List<OpRecoveryRow> recovery = snap.recoveryList() == null ? List.of() : snap.recoveryList();

        String statusBadge = sessions.isEmpty() && jobs.isEmpty()
                ? "待機中"
                : "稼働中 (" + sessions.size() + "件)";
        String statusTone = jobs.isEmpty() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO;
        double usedMb = snap.totalUsedBytes() / (1024.0 * 1024.0);

        List<HubPanelView.Metric> metrics = List.of(
                new HubPanelView.Metric(
                        "稼働セッション",
                        sessions.size() + "件",
                        sessions.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK),
                new HubPanelView.Metric("登録台数", snap.registeredCount() + "台", HubPanelView.TONE_INFO),
                new HubPanelView.Metric(
                        "取込ジョブ",
                        jobs.size() + "件",
                        jobs.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_WARN),
                new HubPanelView.Metric(
                        "配信/容量",
                        safeOrDefault(snap.mediaModeLabel(), "UNKNOWN")
                                + " / "
                                + String.format(Locale.ROOT, "%.1fMB", usedMb),
                        HubPanelView.TONE_INFO));

        List<HubPanelView.Row> sessionRows = new ArrayList<>();
        if (sessions.isEmpty()) {
            sessionRows.add(new HubPanelView.Row(
                    "稼働中セッションなし", "0件", "現在再生中のジュークボックスはありません", HubPanelView.TONE_INFO));
        } else {
            for (OpSessionRow s : sessions) {
                if (sessionRows.size() >= HubPanelView.MAX_ROWS_PER_SECTION) {
                    break;
                }
                sessionRows.add(new HubPanelView.Row(
                        safeOrDefault(s.ownerName(), "Unknown"),
                        s.modeLabel() + (s.paused() ? " (一時停止)" : ""),
                        safeOrDefault(s.title(), "無題") + " / 同期リスナー " + s.syncListenerCount() + "人",
                        s.paused() ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));
            }
        }

        List<HubPanelView.Row> jobRows = new ArrayList<>();
        if (jobs.isEmpty()) {
            jobRows.add(new HubPanelView.Row(
                    "進行中の取込ジョブなし", "0件", "実行中の yt-dlp 取込ジョブはありません", HubPanelView.TONE_INFO));
        } else {
            int slotIdx = 0;
            for (String jobId : jobs) {
                if (jobRows.size() >= HubPanelView.MAX_ROWS_PER_SECTION) {
                    break;
                }
                if (jobId == null || jobId.isEmpty()) {
                    continue;
                }
                String slotId = PREFIX_CANCEL_JOB + slotIdx;
                slotIdx++;
                if (jobSlotOut != null) {
                    jobSlotOut.put(slotId, jobId);
                }
                jobRows.add(new HubPanelView.Row(
                        jobId,
                        "クリックで取消",
                        "停滞している取込ジョブを強制キャンセルします",
                        HubPanelView.TONE_WARN,
                        slotId));
            }
        }

        List<HubPanelView.Row> recoveryRows = new ArrayList<>();
        if (recovery.isEmpty()) {
            recoveryRows.add(new HubPanelView.Row(
                    "回収待ちなし", "0件", "RECOVERY状態のジュークボックスはありません", HubPanelView.TONE_INFO));
        } else {
            for (OpRecoveryRow r : recovery) {
                if (recoveryRows.size() >= HubPanelView.MAX_ROWS_PER_SECTION) {
                    break;
                }
                recoveryRows.add(new HubPanelView.Row(
                        safeOrDefault(r.ownerName(), "Unknown"),
                        "RECOVERY (v" + r.version() + ")",
                        "instance=" + r.instanceIdShort() + " (/jb admin recover <player> で復元)",
                        HubPanelView.TONE_WARN));
            }
        }

        List<HubPanelView.Section> sections = List.of(
                new HubPanelView.Section("稼働中セッション", sessionRows),
                new HubPanelView.Section("進行中の取込ジョブ", jobRows),
                new HubPanelView.Section("回収ボックス待ち (RECOVERY)", recoveryRows));

        List<HubPanelView.Action> actions = List.of(
                new HubPanelView.Action(ACT_RELOAD, "設定リロード", HubPanelView.STYLE_PRIMARY, true),
                new HubPanelView.Action(ACT_CLEANUP, "孤児ホログラム掃除", HubPanelView.STYLE_DANGER, true),
                new HubPanelView.Action(ACT_OPEN_UI, "Jukebox UIを開く", HubPanelView.STYLE_SECONDARY, true),
                new HubPanelView.Action(ACT_REFRESH, "最新化", HubPanelView.STYLE_SECONDARY, true));

        return new HubPanelView(
                ENTRY_OP,
                OP_TITLE,
                OP_SUBTITLE,
                statusBadge,
                statusTone,
                metrics,
                sections,
                actions,
                safeOrDefault(notice, ""),
                noticeTone == null ? HubPanelView.TONE_INFO : noticeTone,
                false);
    }

    private static <V> void putBounded(Map<UUID, V> map, UUID playerId, V value) {
        if (map.size() >= MAX_TRACKED_PLAYERS && !map.containsKey(playerId)) {
            map.clear();
        }
        map.put(playerId, value);
    }

    static String formatSyncTargetDistance(JukeboxProtocol.SyncTarget target) {
        if (target == null || !target.sameWorld()) {
            return "2D 別世界";
        }
        long roundedMeters = Math.max(0L, Math.round(target.distance()));
        return (target.inRange3d() ? "3D " : "2D ") + roundedMeters + "m";
    }

    private static UUID parseUuidOrNull(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String safeOrDefault(String raw, String fallback) {
        return (raw == null || raw.isEmpty()) ? fallback : raw;
    }

    private static HubPanelView offlineView(String entryId) {
        boolean op = ENTRY_OP.equals(entryId);
        return HubPanelView.message(
                entryId,
                op ? OP_TITLE : SYNC_TITLE,
                op ? OP_SUBTITLE : SYNC_SUBTITLE,
                "オフライン",
                HubPanelView.TONE_WARN,
                "状態",
                "オフラインです",
                "-",
                "オンライン中に再度お試しください");
    }

    private static HubPanelView stoppedView(String entryId) {
        boolean op = ENTRY_OP.equals(entryId);
        return HubPanelView.message(
                entryId,
                op ? OP_TITLE : SYNC_TITLE,
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "FuguJukebox",
                "状態",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static final class PluginRuntime implements Runtime {
        private final FuguJukeboxPlugin plugin;

        PluginRuntime(FuguJukeboxPlugin plugin) {
            this.plugin = plugin;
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
            return player != null && player.isOnline() && player.hasPermission("fugujukebox.use");
        }

        @Override
        public boolean isAdminOrOp(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null
                    && player.isOnline()
                    && (player.isOp() || player.hasPermission("fugujukebox.admin"));
        }

        @Override
        public boolean openUi(UUID playerId, String tab) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && plugin.openUiForPlayer(player, tab);
        }

        @Override
        public SyncStartOutcome startSyncListen(UUID playerId, UUID hostUuid) {
            Player player = Bukkit.getPlayer(playerId);
            PlaybackManager pm = plugin.playbackManager();
            if (player == null || !player.isOnline() || pm == null) {
                return new SyncStartOutcome(false, "", "プレイヤーまたは再生サービスが利用できません");
            }
            SyncListenService.StartResult res = pm.startSyncListen(player, hostUuid);
            String hostName = res.session() != null ? res.session().ownerName() : "";
            return new SyncStartOutcome(res.accepted(), hostName, res.errorMessage());
        }

        @Override
        public boolean stopSyncListen(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            PlaybackManager pm = plugin.playbackManager();
            if (player == null || !player.isOnline() || pm == null) {
                return false;
            }
            return pm.stopSyncListen(player, "同期聴取を終了しました");
        }

        @Override
        public boolean toggleAllowSyncListen(UUID playerId) {
            LibraryStore store = plugin.libraryStore();
            if (store == null) {
                return true;
            }
            PlayerJukeboxSettings cur = store.getSettings(playerId);
            boolean next = !cur.allowSyncListen();
            store.updateSettings(playerId, cur.withAllowSyncListen(next));
            JukeboxChannelHandler ch = plugin.channelHandler();
            Player player = Bukkit.getPlayer(playerId);
            if (ch != null && player != null && player.isOnline()) {
                ch.sendSettingsSync(player, 0L);
            }
            PlaybackManager pm = plugin.playbackManager();
            if (pm != null) {
                pm.onAllowSyncListenChanged(playerId, next);
            }
            return next;
        }

        @Override
        public SyncSnapshot readSyncSnapshot(UUID playerId) {
            LibraryStore store = plugin.libraryStore();
            PlaybackManager pm = plugin.playbackManager();
            Player player = Bukkit.getPlayer(playerId);
            boolean allowSync = store == null || store.getSettings(playerId).allowSyncListen();
            if (pm == null || player == null || !player.isOnline()) {
                return new SyncSnapshot(allowSync, null, "", "", "", "NONE", false, null, 0, List.of());
            }
            SyncListenService syncSvc = pm.syncListenService();
            Optional<UUID> hostOpt = syncSvc.getHost(playerId);
            int myListeners = syncSvc.getListenersForHost(playerId).size();

            UUID syncHostUuid = null;
            String syncHostName = "";
            String syncTrackTitle = "";
            String syncTrackArtist = "";
            String syncSpatial = JukeboxProtocol.SPATIAL_MODE_NONE;
            boolean syncPaused = false;
            if (hostOpt.isPresent()) {
                syncHostUuid = hostOpt.get();
                PlaybackSession hostSession = pm.findByOwner(syncHostUuid).orElse(null);
                if (hostSession != null) {
                    syncHostName = hostSession.ownerName();
                    syncTrackTitle = hostSession.displayTitle();
                    syncTrackArtist = hostSession.displayArtist();
                    syncSpatial = PlaybackManager.computeSpatialMode(player, hostSession);
                    syncPaused = hostSession.paused();
                } else {
                    syncHostName = syncHostUuid.toString().substring(0, 8);
                    syncSpatial = JukeboxProtocol.SPATIAL_MODE_2D;
                }
            }

            OwnPlaybackInfo ownPlayback = null;
            PlaybackSession ownSession = pm.findByOwner(playerId).orElse(null);
            if (ownSession != null) {
                ownPlayback = new OwnPlaybackInfo(
                        ownSession.displayTitle(),
                        ownSession.displayArtist(),
                        ownSession.mode().name(),
                        ownSession.paused());
            }

            List<JukeboxProtocol.SyncTarget> targets =
                    pm.querySyncTargets(player, System.currentTimeMillis());
            return new SyncSnapshot(
                    allowSync,
                    syncHostUuid,
                    syncHostName,
                    syncTrackTitle,
                    syncTrackArtist,
                    syncSpatial,
                    syncPaused,
                    ownPlayback,
                    myListeners,
                    targets);
        }

        @Override
        public void reloadConfig() {
            plugin.reloadJukeboxConfig();
        }

        @Override
        public int cleanupDisplays() {
            WorldHologramService holo = plugin.hologramService();
            BackpackService bp = plugin.backpackService();
            int removed = holo != null ? holo.forceCleanupAllTaggedDisplays() : 0;
            if (bp != null) {
                bp.despawnAllBackDisplays();
            }
            return removed;
        }

        @Override
        public boolean cancelJob(String jobId) {
            YtDlpIngestService ingest = plugin.ingestService();
            return ingest != null && ingest.cancelJob(jobId);
        }

        @Override
        public OpSnapshot readOpSnapshot() {
            PlaybackManager pm = plugin.playbackManager();
            JukeboxRegistry registry = plugin.registry();
            YtDlpIngestService ingest = plugin.ingestService();
            JukeboxConfig cfg = plugin.jukeboxConfig();
            QuotaManager quota = plugin.quotaManager();

            List<OpSessionRow> sessionRows = new ArrayList<>();
            if (pm != null) {
                SyncListenService syncSvc = pm.syncListenService();
                Collection<PlaybackSession> sessions = pm.activeSessions();
                for (PlaybackSession s : sessions) {
                    int listeners = syncSvc.getListenersForHost(s.ownerUuid()).size();
                    sessionRows.add(new OpSessionRow(
                            s.ownerName(),
                            s.mode().name(),
                            s.displayTitle(),
                            s.paused(),
                            listeners));
                }
            }

            List<JukeboxRegistry.JukeboxInstance> activeInstances =
                    registry != null ? registry.findAllActive() : List.of();
            List<OpRecoveryRow> recoveryRows = new ArrayList<>();
            for (JukeboxRegistry.JukeboxInstance inst : activeInstances) {
                if (inst.state() == JukeboxRegistry.State.RECOVERY) {
                    String ownerName = resolveOfflineName(inst.ownerUuid());
                    recoveryRows.add(new OpRecoveryRow(
                            ownerName,
                            inst.instanceId().toString().substring(0, 8),
                            inst.version()));
                }
            }

            List<String> jobIds = ingest != null ? ingest.activeJobIds() : List.of();
            String modeLabel = cfg != null ? cfg.mediaMode().name() : "UNKNOWN";
            long totalUsed = quota != null ? quota.totalUsedBytes() : 0L;

            return new OpSnapshot(
                    List.copyOf(sessionRows),
                    activeInstances.size(),
                    List.copyOf(jobIds),
                    modeLabel,
                    totalUsed,
                    List.copyOf(recoveryRows));
        }

        private static String resolveOfflineName(UUID uuid) {
            if (uuid == null) {
                return "Unknown";
            }
            if (Bukkit.getServer() != null) {
                Player online = Bukkit.getPlayer(uuid);
                if (online != null) {
                    return online.getName();
                }
                OfflinePlayer off = Bukkit.getOfflinePlayer(uuid);
                if (off != null && off.getName() != null && !off.getName().isEmpty()) {
                    return off.getName();
                }
            }
            return uuid.toString().substring(0, 8);
        }
    }
}
