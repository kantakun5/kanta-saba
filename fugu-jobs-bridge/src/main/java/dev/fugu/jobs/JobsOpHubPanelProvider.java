package dev.fugu.jobs;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.Comparator;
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

/** Inline companion panel provider for {@code op_jobs} (OP-only, fail-closed). */
public final class JobsOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_jobs";
    public static final String PERMISSION = "fugu.jobs.admin";
    public static final String ACTION_REQ_GRANT = "req_grant";
    public static final String ACTION_CONFIRM_GRANT = "confirm_grant";
    public static final String ACTION_CANCEL_GRANT = "cancel_grant";

    private static final int MAX_TRACKED_PLAYERS = 1024;
    private static final int MAX_SELECTABLE_PLAYERS = 12;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    record OnlinePlayerOption(UUID playerId, String name) {}

    record PendingGrant(UUID targetId, String targetName, long minor, String inputText) {}

    interface RuntimePort {
        boolean isEnabled();

        boolean isPrimaryThread();

        void scheduleSync(Runnable task);

        boolean hasAdminAccess(UUID playerId);

        List<OnlinePlayerOption> readOnlinePlayers();

        OnlinePlayerOption findOnlinePlayer(UUID playerId);

        boolean grantFromPanel(UUID playerId, String playerName, long minor);

        List<String> recentPaymentsSnapshot();

        boolean taxEnabled();

        int currencyScale();
    }

    private final RuntimePort runtime;
    private final Map<UUID, UUID> selectedTargetByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, PendingGrant> pendingGrantByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, String> amountInputByAdmin = new ConcurrentHashMap<>();

    public JobsOpHubPanelProvider(JobsBridgePlugin plugin) {
        this(new BukkitRuntimePort(Objects.requireNonNull(plugin, "plugin")));
    }

    JobsOpHubPanelProvider(RuntimePort runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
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
        if (event.getPlayer() != null) {
            UUID id = event.getPlayer().getUniqueId();
            clearPlayer(id);
        }
    }

    private void clearPlayer(UUID id) {
        if (id != null) {
            selectedTargetByAdmin.remove(id);
            pendingGrantByAdmin.remove(id);
            amountInputByAdmin.remove(id);
        }
    }

    public void clearState() {
        selectedTargetByAdmin.clear();
        pendingGrantByAdmin.clear();
        amountInputByAdmin.clear();
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        UUID adminId = request.playerId();
        if (!runtime.hasAdminAccess(adminId)) {
            clearPlayer(adminId);
            return permissionDeniedView();
        }
        List<OnlinePlayerOption> online = runtime.readOnlinePlayers();
        UUID selectedId = resolveSelectedTarget(adminId, online);

        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;

        if (isAction) {
            String actionId = request.actionId();
            if (actionId.startsWith("select_p_")) {
                int idx = parseIndexSuffix(actionId, "select_p_");
                if (idx >= 0 && idx < Math.min(online.size(), MAX_SELECTABLE_PLAYERS)) {
                    selectedId = online.get(idx).playerId();
                    putBounded(selectedTargetByAdmin, adminId, selectedId);
                    pendingGrantByAdmin.remove(adminId);
                    notice = "支給対象を選択しました: " + online.get(idx).name();
                    noticeTone = HubPanelView.TONE_INFO;
                }
            } else {
                switch (actionId) {
                    case ACTION_REQ_GRANT -> {
                        String raw = request.input() == null ? "" : request.input().trim();
                        putBounded(amountInputByAdmin, adminId, raw);
                        OnlinePlayerOption target = findTarget(online, selectedId);
                        if (target == null) {
                            notice = "オンラインの支給対象プレイヤーを選択してください";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            int scale = runtime.currencyScale();
                            Long minor = parsePositiveMinor(raw, scale);
                            if (minor == null) {
                                notice = JobsTaxMessages.grantBadAmount();
                                noticeTone = HubPanelView.TONE_WARN;
                            } else {
                                putBounded(
                                        pendingGrantByAdmin,
                                        adminId,
                                        new PendingGrant(
                                                target.playerId(), target.name(), minor, raw));
                                String coins = JobsTaxMessages.coins(minor, scale);
                                notice =
                                        "確認: "
                                                + target.name()
                                                + " に "
                                                + coins
                                                + " コインをテスト支給しますか？（累進税適用）";
                                noticeTone = HubPanelView.TONE_WARN;
                            }
                        }
                    }
                    case ACTION_CONFIRM_GRANT -> {
                        PendingGrant pending = pendingGrantByAdmin.remove(adminId);
                        if (pending == null) {
                            notice = "確認期限が切れました。もう一度『テスト支給』を押してください";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            OnlinePlayerOption target =
                                    runtime.findOnlinePlayer(pending.targetId());
                            if (target == null) {
                                notice = JobsTaxMessages.grantOffline(pending.targetName());
                                noticeTone = HubPanelView.TONE_WARN;
                            } else if (!runtime.grantFromPanel(
                                    target.playerId(), target.name(), pending.minor())) {
                                notice = "FuguJobsBridge が準備中のため支給できません";
                                noticeTone = HubPanelView.TONE_DANGER;
                            } else {
                                String coins =
                                        JobsTaxMessages.coins(
                                                pending.minor(), runtime.currencyScale());
                                notice = JobsTaxMessages.grantQueued(target.name(), coins);
                                noticeTone = HubPanelView.TONE_OK;
                                refreshDashboard = true;
                            }
                        }
                    }
                    case ACTION_CANCEL_GRANT -> {
                        pendingGrantByAdmin.remove(adminId);
                        notice = "テスト支給をキャンセルしました";
                        noticeTone = HubPanelView.TONE_INFO;
                    }
                    default -> {
                        // Refresh snapshot.
                    }
                }
            }
        }

        List<String> logs = runtime.recentPaymentsSnapshot();
        PendingGrant pending = pendingGrantByAdmin.get(adminId);
        String amountInput = amountInputByAdmin.getOrDefault(adminId, "");
        return buildView(
                        logs,
                        online,
                        selectedId,
                        pending,
                        amountInput,
                        runtime.taxEnabled(),
                        runtime.currencyScale())
                .withNotice(notice, noticeTone, refreshDashboard);
    }

    static Long parsePositiveMinor(String raw, int scale) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            long minor = JobsBracketTax.parseMajorToMinor(raw.trim(), scale);
            return minor > 0L ? minor : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private UUID resolveSelectedTarget(UUID adminId, List<OnlinePlayerOption> online) {
        UUID current = selectedTargetByAdmin.get(adminId);
        if (current != null && online.stream().anyMatch(p -> p.playerId().equals(current))) {
            return current;
        }
        if (online.isEmpty()) {
            selectedTargetByAdmin.remove(adminId);
            return null;
        }
        UUID fallback =
                online.stream()
                        .filter(p -> p.playerId().equals(adminId))
                        .map(OnlinePlayerOption::playerId)
                        .findFirst()
                        .orElse(online.get(0).playerId());
        putBounded(selectedTargetByAdmin, adminId, fallback);
        return fallback;
    }

    private static OnlinePlayerOption findTarget(List<OnlinePlayerOption> online, UUID targetId) {
        if (targetId == null) {
            return null;
        }
        return online.stream().filter(p -> p.playerId().equals(targetId)).findFirst().orElse(null);
    }

    private static int parseIndexSuffix(String actionId, String prefix) {
        if (actionId == null || !actionId.startsWith(prefix)) {
            return -1;
        }
        try {
            return Integer.parseInt(actionId.substring(prefix.length()));
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static <V> void putBounded(Map<UUID, V> map, UUID key, V value) {
        if (map.size() > MAX_TRACKED_PLAYERS && !map.containsKey(key)) {
            map.clear();
        }
        map.put(key, value);
    }

    private void runOnMain(CompletableFuture<HubPanelView> future, Runnable task) {
        try {
            if (!runtime.isEnabled()) {
                future.complete(stoppedView());
                return;
            }
            Runnable guarded =
                    () -> {
                        try {
                            task.run();
                        } catch (Throwable t) {
                            future.complete(stoppedView());
                        }
                    };
            if (runtime.isPrimaryThread()) {
                guarded.run();
                return;
            }
            runtime.scheduleSync(guarded);
        } catch (Throwable t) {
            future.complete(stoppedView());
        }
    }

    static HubPanelView stoppedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】Jobs報酬・テスト支給",
                "jobs_pay 直近ログとテスト報酬支給",
                "停止中",
                HubPanelView.TONE_WARN,
                "Jobs管理",
                "状態",
                "停止中",
                "プラグインが停止しているため操作できません");
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】Jobs報酬・テスト支給",
                "jobs_pay 直近ログとテスト報酬支給",
                "OP専用・権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERMISSION,
                "Jobs 管理操作には fugu.jobs.admin が必要です");
    }

    static HubPanelView buildView(
            List<String> recentLogs,
            List<OnlinePlayerOption> onlinePlayers,
            UUID selectedTargetId,
            PendingGrant pending,
            String amountInput,
            boolean taxEnabled,
            int scale) {
        List<String> logs = recentLogs == null ? List.of() : recentLogs;
        List<OnlinePlayerOption> online = onlinePlayers == null ? List.of() : onlinePlayers;
        OnlinePlayerOption selected = findTarget(online, selectedTargetId);

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "支払いログ", logs.size() + "件", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "支給対象",
                                selected == null ? "未選択" : selected.name(),
                                selected == null ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "累進税",
                                taxEnabled ? "有効" : "無効",
                                taxEnabled ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));

        List<HubPanelView.Row> playerRows = new ArrayList<>();
        if (online.isEmpty()) {
            playerRows.add(
                    new HubPanelView.Row(
                            "オンラインなし",
                            "0人",
                            "テスト支給可能なプレイヤーがいません",
                            HubPanelView.TONE_WARN));
        } else {
            int limit = Math.min(online.size(), MAX_SELECTABLE_PLAYERS);
            for (int i = 0; i < limit; i++) {
                OnlinePlayerOption opt = online.get(i);
                boolean isSelected =
                        selected != null && opt.playerId().equals(selected.playerId());
                playerRows.add(
                        new HubPanelView.Row(
                                (isSelected ? "▶ " : "") + opt.name(),
                                isSelected ? "選択中" : "クリックで選択",
                                "UUID: " + opt.playerId().toString().substring(0, 8),
                                isSelected ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                                "select_p_" + i));
            }
        }

        List<HubPanelView.Row> logRows = new ArrayList<>();
        if (logs.isEmpty()) {
            logRows.add(
                    new HubPanelView.Row(
                            "支払いログなし",
                            "0件",
                            "職業作業またはテスト支給が実行されると記録されます",
                            HubPanelView.TONE_INFO));
        } else {
            int start = Math.max(0, logs.size() - HubPanelView.MAX_ROWS_PER_SECTION);
            for (int i = logs.size() - 1; i >= start; i--) {
                String line = logs.get(i);
                logRows.add(
                        new HubPanelView.Row("#" + (i + 1), line, "", HubPanelView.TONE_INFO));
            }
        }

        List<HubPanelView.Action> actions =
                pending != null
                        ? List.of(
                                new HubPanelView.Action(
                                        ACTION_CONFIRM_GRANT,
                                        "確定: "
                                                + JobsTaxMessages.coins(pending.minor(), scale)
                                                + " コイン支給",
                                        HubPanelView.STYLE_DANGER,
                                        true),
                                new HubPanelView.Action(
                                        ACTION_CANCEL_GRANT,
                                        "キャンセル",
                                        HubPanelView.STYLE_SECONDARY,
                                        true))
                        : List.of(
                                new HubPanelView.Action(
                                        ACTION_REQ_GRANT,
                                        "テスト支給を実行",
                                        HubPanelView.STYLE_PRIMARY,
                                        selected != null));

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】Jobs報酬・テスト支給",
                "直近 jobs_pay ログ確認とテスト報酬支給",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(
                        new HubPanelView.Section("支給対象プレイヤー（クリック選択）", playerRows),
                        new HubPanelView.Section("直近 jobs_pay ログ", logRows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false,
                new HubPanelView.Input(
                        "テスト支給額（例: 100）",
                        amountInput == null ? "" : amountInput,
                        HubPanelView.Input.MODE_NUMBER,
                        16));
    }

    private static final class BukkitRuntimePort implements RuntimePort {
        private final JobsBridgePlugin plugin;

        private BukkitRuntimePort(JobsBridgePlugin plugin) {
            this.plugin = Objects.requireNonNull(plugin, "plugin");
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
        public void scheduleSync(Runnable task) {
            Bukkit.getScheduler().runTask(plugin, task);
        }

        @Override
        public boolean hasAdminAccess(UUID playerId) {
            if (Bukkit.getServer() == null) {
                return false;
            }
            Player admin = Bukkit.getPlayer(playerId);
            return admin != null && admin.isOnline() && admin.hasPermission(PERMISSION);
        }

        @Override
        public List<OnlinePlayerOption> readOnlinePlayers() {
            if (Bukkit.getServer() == null) {
                return List.of();
            }
            List<OnlinePlayerOption> out = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p != null && p.isOnline()) {
                    out.add(new OnlinePlayerOption(p.getUniqueId(), p.getName()));
                }
            }
            out.sort(
                    Comparator.comparing(
                            OnlinePlayerOption::name, String.CASE_INSENSITIVE_ORDER));
            return List.copyOf(out);
        }

        @Override
        public OnlinePlayerOption findOnlinePlayer(UUID playerId) {
            if (Bukkit.getServer() == null || playerId == null) {
                return null;
            }
            Player target = Bukkit.getPlayer(playerId);
            if (target == null || !target.isOnline()) {
                return null;
            }
            return new OnlinePlayerOption(target.getUniqueId(), target.getName());
        }

        @Override
        public boolean grantFromPanel(UUID playerId, String playerName, long minor) {
            return plugin.grantFromPanel(playerId, playerName, minor);
        }

        @Override
        public List<String> recentPaymentsSnapshot() {
            return plugin.recentPaymentsSnapshot();
        }

        @Override
        public boolean taxEnabled() {
            return plugin.taxSettings().enabled();
        }

        @Override
        public int currencyScale() {
            return plugin.currencyScale();
        }
    }
}
