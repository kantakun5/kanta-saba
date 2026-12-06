package dev.fugu.soundboard;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.List;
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

/** Inline companion panel provider for {@code op_soundboard} (OP-only). */
public final class SoundboardOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_soundboard";
    public static final String PERMISSION = "fugu.soundboard.admin";

    public static final String ACTION_REQ_RELOAD = "req_reload";
    public static final String ACTION_CONFIRM_RELOAD = "confirm_reload";
    public static final String ACTION_REQ_IMPORT = "req_import";
    public static final String ACTION_CONFIRM_IMPORT = "confirm_import";
    public static final String ACTION_CANCEL_OP = "cancel_op";

    private static final int MAX_TRACKED_PLAYERS = 1024;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    enum PendingOp {
        RELOAD,
        IMPORT
    }

    private final FuguSoundboardPlugin plugin;
    private final Map<UUID, PendingOp> pendingByAdmin = new ConcurrentHashMap<>();

    public SoundboardOpHubPanelProvider(FuguSoundboardPlugin plugin) {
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
                    notice = "確認: 設定・カスタム効果音・リソースパックを再読込しますか？";
                    noticeTone = HubPanelView.TONE_WARN;
                }
                case ACTION_CONFIRM_RELOAD -> {
                    PendingOp pending = pendingByAdmin.remove(adminId);
                    if (pending != PendingOp.RELOAD) {
                        notice = "確認期限が切れました。もう一度『再読込』を押してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else if (plugin.reloadAll()) {
                        notice = SoundboardTexts.reloadDone();
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        notice = "サウンドボードの再読込に失敗しました";
                        noticeTone = HubPanelView.TONE_DANGER;
                    }
                }
                case ACTION_REQ_IMPORT -> {
                    putBounded(pendingByAdmin, adminId, PendingOp.IMPORT);
                    notice = "確認: Discord サーバーから効果音を取り込みますか？";
                    noticeTone = HubPanelView.TONE_WARN;
                }
                case ACTION_CONFIRM_IMPORT -> {
                    PendingOp pending = pendingByAdmin.remove(adminId);
                    if (pending != PendingOp.IMPORT) {
                        notice = "確認期限が切れました。もう一度『Discord取込』を押してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        plugin.discordImporter().importAsync(player);
                        notice = "Discord 効果音取込を開始しました（結果はチャットに通知されます）";
                        noticeTone = HubPanelView.TONE_OK;
                    }
                }
                case ACTION_CANCEL_OP -> {
                    pendingByAdmin.remove(adminId);
                    notice = "操作をキャンセルしました";
                    noticeTone = HubPanelView.TONE_INFO;
                }
                default -> {
                    // Ignore unknown action.
                }
            }
        }

        SoundboardRuntime rt = plugin.runtime();
        SoundboardPackSettings pack = plugin.packSettings();
        ResourcePackHost host = plugin.packHost();
        int totalSounds = rt == null ? 0 : rt.sounds.size();
        int customSounds = rt == null || rt.custom == null ? 0 : rt.custom.entries().size();
        boolean packEnabled = pack != null && pack.enabled();
        boolean packRunning = host != null && host.running();
        PendingOp pending = pendingByAdmin.get(adminId);
        return buildView(totalSounds, customSounds, packEnabled, packRunning, pending)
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
                "【OP専用】サウンドボード管理",
                "効果音パック再生成・Discord効果音取込",
                "停止中",
                HubPanelView.TONE_WARN,
                "サウンドボード管理",
                "状態",
                "停止中",
                "プラグインが停止しているため操作できません");
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】サウンドボード管理",
                "効果音パック再生成・Discord効果音取込",
                "OP専用・権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERMISSION,
                SoundboardTexts.adminOnly());
    }

    static HubPanelView buildView(
            int totalSounds,
            int customSounds,
            boolean packEnabled,
            boolean packRunning,
            PendingOp pending) {
        String packText =
                !packEnabled ? "無効" : (packRunning ? "配信中" : "待機中/未配信");
        String packTone =
                !packEnabled
                        ? HubPanelView.TONE_INFO
                        : (packRunning ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN);

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "登録効果音数", Math.max(0, totalSounds) + "件", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "カスタム音", Math.max(0, customSounds) + "件", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("パック配信", packText, packTone));

        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "登録効果音一覧",
                                Math.max(0, totalSounds) + "件 (うちカスタム " + Math.max(0, customSounds) + "件)",
                                "バニラ効果音と Discord 取込済みカスタム効果音の合計",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "リソースパック配信",
                                packText,
                                packEnabled
                                        ? "カスタム効果音が存在する場合に HTTP/HTTPS で配信します"
                                        : "pack.enabled=false のため配信停止中",
                                packTone));

        List<HubPanelView.Action> actions =
                pending != null
                        ? List.of(
                                new HubPanelView.Action(
                                        pending == PendingOp.RELOAD
                                                ? ACTION_CONFIRM_RELOAD
                                                : ACTION_CONFIRM_IMPORT,
                                        pending == PendingOp.RELOAD
                                                ? "確定: 再読込実行"
                                                : "確定: Discord取込",
                                        HubPanelView.STYLE_DANGER,
                                        true),
                                new HubPanelView.Action(
                                        ACTION_CANCEL_OP,
                                        "キャンセル",
                                        HubPanelView.STYLE_SECONDARY,
                                        true))
                        : List.of(
                                new HubPanelView.Action(
                                        ACTION_REQ_RELOAD,
                                        "設定・パック再読込",
                                        HubPanelView.STYLE_PRIMARY,
                                        true),
                                new HubPanelView.Action(
                                        ACTION_REQ_IMPORT,
                                        "Discord効果音取込",
                                        HubPanelView.STYLE_DANGER,
                                        true));

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】サウンドボード管理",
                "効果音パック再生成・Discord効果音取込",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("サウンドボード運用状態", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }
}
