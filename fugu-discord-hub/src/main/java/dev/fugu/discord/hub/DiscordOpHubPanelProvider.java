package dev.fugu.discord.hub;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.discord.hub.identity.IdentityCommand;
import dev.fugu.discord.hub.identity.LinkIdentityAdopter;
import dev.fugu.discord.hub.presence.PresenceBridge;
import dev.fugu.discord.hub.summary.SummaryLimits;
import java.util.ArrayList;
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

/** Inline companion panel provider for {@code op_discord} (OP-only). */
public final class DiscordOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_discord";
    public static final String PERMISSION = "fugu.discord.admin";

    public static final String ACTION_TAB_STATUS = "tab_status";
    public static final String ACTION_TAB_PRESENCE = "tab_presence";
    public static final String ACTION_TAB_CATCHUP = "tab_catchup";
    public static final String ACTION_INSPECT_ID = "inspect_id";
    public static final String ACTION_REQ_ADOPT = "req_adopt";
    public static final String ACTION_CONFIRM_ADOPT = "confirm_adopt";
    public static final String ACTION_REQ_THRESHOLD = "req_threshold";
    public static final String ACTION_CONFIRM_THRESHOLD = "confirm_threshold";
    public static final String ACTION_CANCEL_OP = "cancel_op";

    private static final int MAX_TRACKED_PLAYERS = 1024;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    enum Tab {
        STATUS,
        PRESENCE,
        CATCHUP
    }

    enum PendingOp {
        ADOPT,
        THRESHOLD
    }

    record PendingConfirm(PendingOp op, int thresholdMinutes) {}

    record StatusSnapshot(
            boolean discordSrvUp,
            boolean linkRequired,
            String linkSourceName,
            long identityRevision,
            int presenceCount,
            boolean summaryEnabled,
            boolean apiKeyPresent,
            int chatLines,
            int thresholdMinutes,
            int minMessages,
            List<PresenceBridge.Entry> presenceEntries,
            List<String> catchUpLines) {}

    private final FuguDiscordHubPlugin plugin;
    private final Map<UUID, Tab> tabByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, PendingConfirm> pendingByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, String> inputByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, List<String>> inspectLinesByAdmin = new ConcurrentHashMap<>();

    public DiscordOpHubPanelProvider(FuguDiscordHubPlugin plugin) {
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
        UUID id = event.getPlayer().getUniqueId();
        tabByAdmin.remove(id);
        pendingByAdmin.remove(id);
        inputByAdmin.remove(id);
        inspectLinesByAdmin.remove(id);
    }

    public void clearState() {
        tabByAdmin.clear();
        pendingByAdmin.clear();
        inputByAdmin.clear();
        inspectLinesByAdmin.clear();
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || !player.hasPermission(PERMISSION)) {
            return permissionDeniedView();
        }
        UUID adminId = player.getUniqueId();
        Tab tab = tabByAdmin.getOrDefault(adminId, Tab.STATUS);
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;

        if (isAction) {
            switch (request.actionId()) {
                case ACTION_TAB_STATUS -> {
                    tab = Tab.STATUS;
                    putBounded(tabByAdmin, adminId, tab);
                    pendingByAdmin.remove(adminId);
                }
                case ACTION_TAB_PRESENCE -> {
                    tab = Tab.PRESENCE;
                    putBounded(tabByAdmin, adminId, tab);
                    pendingByAdmin.remove(adminId);
                }
                case ACTION_TAB_CATCHUP -> {
                    tab = Tab.CATCHUP;
                    putBounded(tabByAdmin, adminId, tab);
                    pendingByAdmin.remove(adminId);
                }
                case ACTION_INSPECT_ID -> {
                    pendingByAdmin.remove(adminId);
                    String query = request.input() == null ? "" : request.input().trim();
                    putBounded(inputByAdmin, adminId, query);
                    if (query.isEmpty()) {
                        notice = "照会対象名または principal (mc:/discord:) を入力してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        IdentityCommand.Outcome outcome = plugin.inspectIdentity(query);
                        putBounded(inspectLinesByAdmin, adminId, outcome.lines());
                        notice =
                                outcome.lines().isEmpty()
                                        ? "照会結果がありません"
                                        : String.join(" / ", outcome.lines());
                        noticeTone = outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                    }
                }
                case ACTION_REQ_ADOPT -> {
                    putBounded(
                            pendingByAdmin, adminId, new PendingConfirm(PendingOp.ADOPT, 0));
                    notice = "確認: 現在の自分のリンク情報から Identity 再連携を実行しますか？";
                    noticeTone = HubPanelView.TONE_WARN;
                }
                case ACTION_CONFIRM_ADOPT -> {
                    PendingConfirm pending = pendingByAdmin.remove(adminId);
                    if (pending == null || pending.op() != PendingOp.ADOPT) {
                        notice = "確認期限が切れました。もう一度『Identity再適用』を押してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        LinkIdentityAdopter.Result result = plugin.adoptPlayer(player);
                        if (result == null) {
                            notice = "IdentityAdoptListener が初期化されていません";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            notice =
                                    "Identity再適用: "
                                            + result.outcome()
                                            + " revision="
                                            + result.revision();
                            noticeTone = HubPanelView.TONE_OK;
                            refreshDashboard = true;
                        }
                    }
                }
                case ACTION_REQ_THRESHOLD -> {
                    String raw = request.input() == null ? "" : request.input().trim();
                    putBounded(inputByAdmin, adminId, raw);
                    Integer minutes = parseThresholdMinutes(raw);
                    if (minutes == null) {
                        notice = "しきい値(分)は 0〜100000 の整数で入力してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        putBounded(
                                pendingByAdmin,
                                adminId,
                                new PendingConfirm(PendingOp.THRESHOLD, minutes));
                        notice = "確認: 不在まとめのしきい値を " + minutes + " 分に変更しますか？";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
                case ACTION_CONFIRM_THRESHOLD -> {
                    PendingConfirm pending = pendingByAdmin.remove(adminId);
                    SummaryLimits limits = plugin.summaryLimits();
                    if (pending == null || pending.op() != PendingOp.THRESHOLD) {
                        notice = "確認期限が切れました。もう一度『しきい値変更』を押してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else if (limits == null) {
                        notice = HubTexts.SUMMARY_OFF;
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        limits.setOfflineMinutes(pending.thresholdMinutes());
                        notice = HubTexts.summaryThresholdSet(pending.thresholdMinutes());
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

        SummaryLimits limits = plugin.summaryLimits();
        boolean apiKey = plugin.hasSummaryApiKey();
        List<PresenceBridge.Entry> presence = plugin.presenceSnapshot();
        StatusSnapshot snap =
                new StatusSnapshot(
                        plugin.isDiscordSrvActive(),
                        plugin.isLinkRequired(),
                        plugin.linkSourceName(),
                        plugin.identityRevision(),
                        presence.size(),
                        limits != null && limits.configEnabled() && apiKey,
                        apiKey,
                        plugin.chatLogLineCount(),
                        limits == null ? 0 : limits.offlineMinutes(),
                        limits == null ? 0 : limits.minMessages(),
                        presence,
                        plugin.catchUpLines());

        PendingConfirm pending = pendingByAdmin.get(adminId);
        String inputVal = inputByAdmin.getOrDefault(adminId, "");
        List<String> inspectLines = inspectLinesByAdmin.getOrDefault(adminId, List.of());
        return buildView(snap, tab, pending, inputVal, inspectLines)
                .withNotice(notice, noticeTone, refreshDashboard);
    }

    static Integer parseThresholdMinutes(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            return val >= 0 && val <= 100_000 ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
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
                "【OP専用】Discord連携・要約管理",
                "連携状態・Identity照会・プレゼンス・要約設定",
                "停止中",
                HubPanelView.TONE_WARN,
                "Discord連携管理",
                "状態",
                "停止中",
                "プラグインが停止しているため操作できません");
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】Discord連携・要約管理",
                "連携状態・Identity照会・プレゼンス・要約設定",
                "OP専用・権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERMISSION,
                "Discord 管理操作には fugu.discord.admin が必要です");
    }

    static HubPanelView buildView(
            StatusSnapshot snap,
            Tab tab,
            PendingConfirm pending,
            String inputValue,
            List<String> inspectLines) {
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "DiscordSRV",
                                snap.discordSrvUp() ? "稼働中" : "未接続",
                                snap.discordSrvUp() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric(
                                "Identity Rev",
                                String.valueOf(snap.identityRevision()),
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "プレゼンス人数",
                                snap.presenceCount() + "名",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "要約APIキー",
                                snap.apiKeyPresent() ? "設定済み" : "未設定",
                                snap.apiKeyPresent() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));

        List<HubPanelView.Section> sections = new ArrayList<>();
        if (tab == Tab.PRESENCE) {
            List<HubPanelView.Row> rows = new ArrayList<>();
            if (snap.presenceEntries().isEmpty()) {
                rows.add(
                        new HubPanelView.Row(
                                "プレゼンスキャッシュ空", "0名", "オンライン連携プレイヤーのキャッシュがありません", HubPanelView.TONE_INFO));
            } else {
                int limit = Math.min(HubPanelView.MAX_ROWS_PER_SECTION, snap.presenceEntries().size());
                for (int i = 0; i < limit; i++) {
                    PresenceBridge.Entry e = snap.presenceEntries().get(i);
                    rows.add(
                            new HubPanelView.Row(
                                    e.minecraftUuid().toString().substring(0, 8),
                                    e.presence().name(),
                                    "Discord=" + e.maskedDiscordId(),
                                    e.presence() == PresenceBridge.DiscordPresence.ONLINE
                                            ? HubPanelView.TONE_OK
                                            : HubPanelView.TONE_INFO));
                }
            }
            sections.add(new HubPanelView.Section("キャッシュ中プレゼンス", rows));
        } else if (tab == Tab.CATCHUP) {
            List<HubPanelView.Row> rows = new ArrayList<>();
            List<String> lines = snap.catchUpLines() == null ? List.of() : snap.catchUpLines();
            int start = Math.max(0, lines.size() - HubPanelView.MAX_ROWS_PER_SECTION);
            for (int i = lines.size() - 1; i >= start; i--) {
                rows.add(new HubPanelView.Row("ログ", lines.get(i), "", HubPanelView.TONE_INFO));
            }
            if (rows.isEmpty()) {
                rows.add(new HubPanelView.Row("履歴なし", "0件", "バッファされたチャットはありません", HubPanelView.TONE_INFO));
            }
            sections.add(new HubPanelView.Section("直近リダクション済みチャット", rows));
        } else {
            List<HubPanelView.Row> statusRows =
                    List.of(
                            new HubPanelView.Row(
                                    "リンク必須 / ソース",
                                    (snap.linkRequired() ? "必須" : "任意") + " / " + snap.linkSourceName(),
                                    "DiscordSRV=" + (snap.discordSrvUp() ? "ON" : "OFF"),
                                    snap.discordSrvUp() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                            new HubPanelView.Row(
                                    "要約しきい値 (threshold-minutes)",
                                    snap.thresholdMinutes() + "分",
                                    "最低発言数(min-messages): " + snap.minMessages() + "件 / ログ " + snap.chatLines() + "行",
                                    HubPanelView.TONE_INFO),
                            new HubPanelView.Row(
                                    "要約機能 / APIキー",
                                    (snap.summaryEnabled() ? "有効" : "無効")
                                            + " / "
                                            + (snap.apiKeyPresent() ? "キーあり" : "キーなし"),
                                    "入力欄にプレイヤー名(または分数)を入れて下の操作ボタンを押してください",
                                    snap.apiKeyPresent() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
            sections.add(new HubPanelView.Section("Discord連携・要約ステータス", statusRows));
        }

        if (inspectLines != null && !inspectLines.isEmpty()) {
            List<HubPanelView.Row> idRows = new ArrayList<>();
            for (int i = 0; i < Math.min(HubPanelView.MAX_ROWS_PER_SECTION, inspectLines.size()); i++) {
                idRows.add(
                        new HubPanelView.Row(
                                "結果 #" + (i + 1),
                                inspectLines.get(i),
                                "",
                                HubPanelView.TONE_INFO));
            }
            sections.add(new HubPanelView.Section("Identity 照会結果", idRows));
        }

        List<HubPanelView.Action> actions = new ArrayList<>();
        if (pending != null) {
            if (pending.op() == PendingOp.ADOPT) {
                actions.add(
                        new HubPanelView.Action(
                                ACTION_CONFIRM_ADOPT,
                                "確定: Identity再適用",
                                HubPanelView.STYLE_DANGER,
                                true));
            } else {
                actions.add(
                        new HubPanelView.Action(
                                ACTION_CONFIRM_THRESHOLD,
                                "確定: しきい値 " + pending.thresholdMinutes() + "分",
                                HubPanelView.STYLE_DANGER,
                                true));
            }
            actions.add(
                    new HubPanelView.Action(
                            ACTION_CANCEL_OP, "キャンセル", HubPanelView.STYLE_SECONDARY, true));
        } else {
            actions.add(
                    new HubPanelView.Action(
                            ACTION_TAB_STATUS, "状態", HubPanelView.STYLE_SECONDARY, tab != Tab.STATUS));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_TAB_PRESENCE,
                            "プレゼンス",
                            HubPanelView.STYLE_SECONDARY,
                            tab != Tab.PRESENCE));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_TAB_CATCHUP,
                            "キャッチアップ",
                            HubPanelView.STYLE_SECONDARY,
                            tab != Tab.CATCHUP));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_INSPECT_ID, "Identity照会", HubPanelView.STYLE_PRIMARY, true));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REQ_ADOPT, "Identity再適用", HubPanelView.STYLE_SECONDARY, true));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REQ_THRESHOLD, "しきい値変更", HubPanelView.STYLE_PRIMARY, true));
        }

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】Discord連携・要約管理",
                "連携状態・Identity照会・プレゼンス・要約設定",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                sections,
                actions,
                "",
                HubPanelView.TONE_INFO,
                false,
                new HubPanelView.Input(
                        "照会対象名 または しきい値(分)",
                        inputValue == null ? "" : inputValue,
                        HubPanelView.Input.MODE_TEXT,
                        48));
    }
}
