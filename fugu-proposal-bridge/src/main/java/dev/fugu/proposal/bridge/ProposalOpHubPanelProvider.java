package dev.fugu.proposal.bridge;

import dev.fugu.api.economy.AnonymousAggregateService;
import dev.fugu.api.economy.AnonymousAggregateSnapshot;
import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalVerifier;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/** Inline companion panel provider for {@code op_ai} (OP-only). */
public final class ProposalOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_ai";
    public static final String PERM_USE = "fugu.ai.use";
    public static final String PERM_PULL = "fugu.ai.pull";
    public static final String PERM_APPROVE = "fugu.ai.approve";

    public static final String ACTION_TAB_INBOX = "tab_inbox";
    public static final String ACTION_TAB_PRICES = "tab_prices";
    public static final String ACTION_TAB_EXPORT = "tab_export";
    public static final String ACTION_REQ_PULL = "req_pull";
    public static final String ACTION_CONFIRM_PULL = "confirm_pull";
    public static final String ACTION_REQ_APPROVE = "req_approve";
    public static final String ACTION_CONFIRM_APPROVE = "confirm_approve";
    public static final String ACTION_CANCEL_OP = "cancel_op";

    private static final int MAX_TRACKED_PLAYERS = 1024;
    private static final int MAX_SELECTABLE_PROPOSALS = 12;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    enum Tab {
        INBOX,
        PRICES,
        EXPORT
    }

    enum PendingOp {
        PULL,
        APPROVE
    }

    record PendingConfirm(PendingOp op, String proposalId) {}

    record WorkerHealth(boolean up, String mode) {}

    record ExportSummary(boolean available, String summaryLine, int jsonBytes, String error) {}

    private final FuguProposalBridgePlugin plugin;
    private final WorkerClient worker;
    private final ProposalInbox inbox;

    private final Map<UUID, Tab> tabByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, String> selectedProposalByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, PendingConfirm> pendingByAdmin = new ConcurrentHashMap<>();

    public ProposalOpHubPanelProvider(
            FuguProposalBridgePlugin plugin, WorkerClient worker, ProposalInbox inbox) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.worker = Objects.requireNonNull(worker, "worker");
        this.inbox = Objects.requireNonNull(inbox, "inbox");
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED;
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        return handleRequest(request, false);
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        return handleRequest(request, true);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        tabByAdmin.remove(id);
        selectedProposalByAdmin.remove(id);
        pendingByAdmin.remove(id);
    }

    public void clearState() {
        tabByAdmin.clear();
        selectedProposalByAdmin.clear();
        pendingByAdmin.clear();
    }

    private CompletableFuture<HubPanelView> handleRequest(
            HubPanelRequest request, boolean isAction) {
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(
                future,
                () -> {
                    Player player = Bukkit.getPlayer(request.playerId());
                    if (player == null
                            || !player.isOnline()
                            || !hasUsePermission(player)) {
                        future.complete(permissionDeniedView());
                        return;
                    }
                    UUID adminId = player.getUniqueId();
                    boolean canPull = hasPullPermission(player);
                    boolean canApprove = hasApprovePermission(player);
                    List<ProposalInbox.Entry> ordered = orderedProposals();
                    String selectedId = resolveSelectedProposal(adminId, ordered);
                    Tab tab = tabByAdmin.getOrDefault(adminId, Tab.INBOX);
                    String notice = "";
                    String noticeTone = HubPanelView.TONE_INFO;
                    boolean refreshDashboard = false;
                    boolean runPull = false;

                    if (isAction) {
                        String actionId = request.actionId();
                        if (actionId.startsWith("select_prop_")) {
                            int idx = parseIndexSuffix(actionId, "select_prop_");
                            if (idx >= 0
                                    && idx < Math.min(ordered.size(), MAX_SELECTABLE_PROPOSALS)) {
                                selectedId = ordered.get(idx).proposalId();
                                putBounded(selectedProposalByAdmin, adminId, selectedId);
                                pendingByAdmin.remove(adminId);
                                notice = "提案を選択しました: " + shortId(selectedId);
                                noticeTone = HubPanelView.TONE_INFO;
                            }
                        } else {
                            switch (actionId) {
                                case ACTION_TAB_INBOX -> {
                                    tab = Tab.INBOX;
                                    putBounded(tabByAdmin, adminId, tab);
                                    pendingByAdmin.remove(adminId);
                                }
                                case ACTION_TAB_PRICES -> {
                                    tab = Tab.PRICES;
                                    putBounded(tabByAdmin, adminId, tab);
                                    pendingByAdmin.remove(adminId);
                                }
                                case ACTION_TAB_EXPORT -> {
                                    tab = Tab.EXPORT;
                                    putBounded(tabByAdmin, adminId, tab);
                                    pendingByAdmin.remove(adminId);
                                }
                                case ACTION_REQ_PULL -> {
                                    if (!canPull) {
                                        notice = "権限がありません（fugu.ai.pull）";
                                        noticeTone = HubPanelView.TONE_DANGER;
                                    } else {
                                        putBounded(
                                                pendingByAdmin,
                                                adminId,
                                                new PendingConfirm(PendingOp.PULL, selectedId));
                                        notice = "確認: 有料AIワーカーへ集計データを送信し新規提案を取得しますか？";
                                        noticeTone = HubPanelView.TONE_WARN;
                                    }
                                }
                                case ACTION_CONFIRM_PULL -> {
                                    PendingConfirm pending = pendingByAdmin.remove(adminId);
                                    if (!canPull) {
                                        notice = "権限がありません（fugu.ai.pull）";
                                        noticeTone = HubPanelView.TONE_DANGER;
                                    } else if (pending == null || pending.op() != PendingOp.PULL) {
                                        notice = "確認期限が切れました。もう一度『新規提案を取得』を押してください";
                                        noticeTone = HubPanelView.TONE_WARN;
                                    } else {
                                        runPull = true;
                                    }
                                }
                                case ACTION_REQ_APPROVE -> {
                                    if (!canApprove) {
                                        notice = "承認権限または承認者allowlist対象外です";
                                        noticeTone = HubPanelView.TONE_DANGER;
                                    } else if (selectedId == null) {
                                        notice = "承認する提案を選択してください";
                                        noticeTone = HubPanelView.TONE_WARN;
                                    } else {
                                        putBounded(
                                                pendingByAdmin,
                                                adminId,
                                                new PendingConfirm(PendingOp.APPROVE, selectedId));
                                        notice =
                                                "確認: 提案 "
                                                        + shortId(selectedId)
                                                        + " を承認し Oracle へ適用しますか？";
                                        noticeTone = HubPanelView.TONE_WARN;
                                    }
                                }
                                case ACTION_CONFIRM_APPROVE -> {
                                    PendingConfirm pending = pendingByAdmin.remove(adminId);
                                    if (!canApprove) {
                                        notice = "承認権限または承認者allowlist対象外です";
                                        noticeTone = HubPanelView.TONE_DANGER;
                                    } else if (pending == null
                                            || pending.op() != PendingOp.APPROVE
                                            || pending.proposalId() == null) {
                                        notice = "確認期限が切れました。もう一度『選択提案を承認』を押してください";
                                        noticeTone = HubPanelView.TONE_WARN;
                                    } else {
                                        ApproveOutcome out =
                                                executeApprove(player, pending.proposalId());
                                        notice = out.notice();
                                        noticeTone = out.tone();
                                        refreshDashboard = out.refresh();
                                        ordered = orderedProposals();
                                        selectedId = resolveSelectedProposal(adminId, ordered);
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
                    }

                    if (runPull) {
                        executePullAsync(future, adminId, canPull, canApprove, tab);
                        return;
                    }
                    completeWithAsyncContext(
                            future,
                            adminId,
                            canPull,
                            canApprove,
                            tab,
                            selectedId,
                            notice,
                            noticeTone,
                            refreshDashboard);
                });
        return future;
    }

    private void executePullAsync(
            CompletableFuture<HubPanelView> future,
            UUID adminId,
            boolean canPull,
            boolean canApprove,
            Tab tab) {
        AnonymousAggregateService agg =
                Bukkit.getServicesManager().load(AnonymousAggregateService.class);
        if (agg == null) {
            completeWithAsyncContext(
                    future,
                    adminId,
                    canPull,
                    canApprove,
                    tab,
                    selectedProposalByAdmin.get(adminId),
                    "AnonymousAggregateService 未登録（FuguCore）",
                    HubPanelView.TONE_WARN,
                    false);
            return;
        }
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        long nowSec = Instant.now().getEpochSecond();
        if (oracle != null && JevCadence.paused(nowSec, oracle.jevPausedUntilEpochSec())) {
            completeWithAsyncContext(
                    future,
                    adminId,
                    canPull,
                    canApprove,
                    tab,
                    selectedProposalByAdmin.get(adminId),
                    "価格表リセット後の停止中です（次の 02:00 JST まで）",
                    HubPanelView.TONE_WARN,
                    false);
            return;
        }
        long cooldownMs =
                Math.max(1_000L, plugin.getConfig().getLong("manual-pull-cooldown-ms", 60_000L));
        long gapMs =
                Math.max(
                        0L,
                        plugin.getConfig()
                                .getLong("jev-min-gap-millis", JevCadence.MIN_GAP_MILLIS));
        PullGate.Result gate =
                plugin.pullGate().tryBegin(System.currentTimeMillis(), cooldownMs, gapMs);
        if (gate.decision() == PullGate.Decision.BUSY) {
            completeWithAsyncContext(
                    future,
                    adminId,
                    canPull,
                    canApprove,
                    tab,
                    selectedProposalByAdmin.get(adminId),
                    "提案の取得は既に実行中です",
                    HubPanelView.TONE_WARN,
                    false);
            return;
        }
        if (gate.decision() == PullGate.Decision.COOLDOWN) {
            long seconds = Math.max(1L, (gate.retryAfterMs() + 999L) / 1000L);
            completeWithAsyncContext(
                    future,
                    adminId,
                    canPull,
                    canApprove,
                    tab,
                    selectedProposalByAdmin.get(adminId),
                    "クールダウン中です（あと " + seconds + " 秒）",
                    HubPanelView.TONE_WARN,
                    false);
            return;
        }
        try {
            Bukkit.getScheduler()
                    .runTaskAsynchronously(
                            plugin,
                            () -> {
                                String pullNotice;
                                String pullTone;
                                boolean refresh = false;
                                try {
                                    AnonymousAggregateSnapshot snap =
                                            agg.snapshot(plugin.deploymentId());
                                    Optional<String> jsonOpt =
                                            worker.proposeAsync(snap.toJson())
                                                    .orTimeout(
                                                            Math.max(
                                                                    20,
                                                                    worker.proposeTimeoutMs() / 1000
                                                                            + 5),
                                                            TimeUnit.SECONDS)
                                                    .join();
                                    if (jsonOpt.isEmpty()) {
                                        pullNotice = "pull 失敗（worker 応答不良）";
                                        pullTone = HubPanelView.TONE_DANGER;
                                    } else {
                                        ProposalDocument doc =
                                                ProposalDocument.parseJson(jsonOpt.get());
                                        ProposalVerifier verifier =
                                                new ProposalVerifier(
                                                        plugin.sharedSecret(),
                                                        plugin.deploymentId());
                                        ProposalVerifier.Result v = verifier.verify(doc);
                                        if (!v.ok()) {
                                            pullNotice =
                                                    "REJECT " + v.code() + " " + v.detail();
                                            pullTone = HubPanelView.TONE_DANGER;
                                        } else if (!inbox.putPending(
                                                doc.proposalId(), jsonOpt.get())) {
                                            pullNotice = "重複 proposalId のためスキップしました";
                                            pullTone = HubPanelView.TONE_WARN;
                                        } else {
                                            putBounded(
                                                    selectedProposalByAdmin,
                                                    adminId,
                                                    doc.proposalId());
                                            pullNotice =
                                                    "提案を取得しました: "
                                                            + shortId(doc.proposalId())
                                                            + " ("
                                                            + doc.proposals().size()
                                                            + "件)";
                                            pullTone = HubPanelView.TONE_OK;
                                            refresh = true;
                                        }
                                    }
                                } catch (Exception ex) {
                                    pullNotice = "pull 失敗: " + ex.getMessage();
                                    pullTone = HubPanelView.TONE_DANGER;
                                } finally {
                                    plugin.pullGate().end();
                                }
                                final String finalNotice = pullNotice;
                                final String finalTone = pullTone;
                                final boolean finalRefresh = refresh;
                                runOnMain(
                                        future,
                                        () -> {
                                            Player online = Bukkit.getPlayer(adminId);
                                            if (online == null
                                                    || !online.isOnline()
                                                    || !hasUsePermission(online)) {
                                                future.complete(permissionDeniedView());
                                                return;
                                            }
                                            completeWithAsyncContext(
                                                    future,
                                                    adminId,
                                                    hasPullPermission(online),
                                                    hasApprovePermission(online),
                                                    tab,
                                                    selectedProposalByAdmin.get(adminId),
                                                    finalNotice,
                                                    finalTone,
                                                    finalRefresh);
                                        });
                            });
        } catch (RuntimeException ex) {
            plugin.pullGate().end();
            future.complete(stoppedView());
        }
    }

    private void completeWithAsyncContext(
            CompletableFuture<HubPanelView> future,
            UUID adminId,
            boolean canPull,
            boolean canApprove,
            Tab tab,
            String selectedId,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        List<PriceOracleService.Quote> quotes =
                oracle == null ? List.of() : oracle.listQuotes();
        AnonymousAggregateService agg =
                tab == Tab.EXPORT
                        ? Bukkit.getServicesManager().load(AnonymousAggregateService.class)
                        : null;
        String deployId = plugin.deploymentId();
        if (!plugin.isEnabled()) {
            future.complete(stoppedView());
            return;
        }
        try {
            Bukkit.getScheduler()
                    .runTaskAsynchronously(
                            plugin,
                            () -> {
                                WorkerHealth health = probeWorkerHealth();
                                ExportSummary export = null;
                                if (tab == Tab.EXPORT) {
                                    export = readExportSummary(agg, deployId);
                                }
                                WorkerHealth finalHealth = health;
                                ExportSummary finalExport = export;
                                runOnMain(
                                        future,
                                        () -> {
                                            Player online = Bukkit.getPlayer(adminId);
                                            if (online == null
                                                    || !online.isOnline()
                                                    || !hasUsePermission(online)) {
                                                future.complete(permissionDeniedView());
                                                return;
                                            }
                                            List<ProposalInbox.Entry> ordered = orderedProposals();
                                            String resolvedSelected =
                                                    resolveSelectedProposal(adminId, ordered);
                                            PendingConfirm pending = pendingByAdmin.get(adminId);
                                            future.complete(
                                                    buildView(
                                                                    finalHealth,
                                                                    tab,
                                                                    ordered,
                                                                    resolvedSelected,
                                                                    quotes,
                                                                    finalExport,
                                                                    pending,
                                                                    canPull,
                                                                    canApprove,
                                                                    plugin.requiredApprovers())
                                                            .withNotice(
                                                                    notice,
                                                                    noticeTone,
                                                                    refreshDashboard));
                                        });
                            });
        } catch (RuntimeException ex) {
            future.complete(stoppedView());
        }
    }

    private WorkerHealth probeWorkerHealth() {
        try {
            Optional<String> body =
                    worker.healthAsync().orTimeout(3, TimeUnit.SECONDS).join();
            if (body.isEmpty()) {
                return new WorkerHealth(false, "DOWN");
            }
            return new WorkerHealth(true, parseMode(body.get()));
        } catch (Exception ex) {
            return new WorkerHealth(false, "DOWN");
        }
    }

    private static ExportSummary readExportSummary(
            AnonymousAggregateService agg, String deploymentId) {
        if (agg == null) {
            return new ExportSummary(false, "", 0, "AnonymousAggregateService 未登録");
        }
        try {
            AnonymousAggregateSnapshot snap = agg.snapshot(deploymentId);
            return new ExportSummary(true, snap.summaryLine(), snap.toJson().length(), "");
        } catch (Exception ex) {
            return new ExportSummary(false, "", 0, ex.getMessage());
        }
    }

    private record ApproveOutcome(String notice, String tone, boolean refresh) {}

    private ApproveOutcome executeApprove(Player player, String proposalId) {
        Optional<ProposalInbox.Entry> updated =
                inbox.approve(proposalId, player.getUniqueId(), plugin.requiredApprovers());
        if (updated.isEmpty()) {
            return new ApproveOutcome("提案が見つかりません: " + proposalId, HubPanelView.TONE_WARN, false);
        }
        ProposalInbox.Entry e = updated.get();
        int need = plugin.requiredApprovers();
        if (e.status() == ProposalInbox.Status.APPROVED_PARTIAL) {
            return new ApproveOutcome(
                    "部分承認を記録しました（残り " + (need - e.approvers().size()) + " 名の承認が必要）",
                    HubPanelView.TONE_INFO,
                    false);
        }
        if (e.status() != ProposalInbox.Status.ACCEPTED_STUB) {
            return new ApproveOutcome(
                    "現在の状態: " + e.status().name(), HubPanelView.TONE_INFO, false);
        }
        ProposalDocument doc = ProposalDocument.parseJson(e.json());
        ProposalVerifier verifier = new ProposalVerifier(plugin.sharedSecret(), plugin.deploymentId());
        ProposalVerifier.Result verify = verifier.verify(doc);
        if (!verify.ok() || !e.proposalId().equals(doc.proposalId())) {
            inbox.reject(e.proposalId());
            return new ApproveOutcome(
                    "署名検証失敗のため却下しました: " + verify.code(), HubPanelView.TONE_DANGER, false);
        }
        if (e.approvers().size() < need) {
            inbox.reopen(e.proposalId());
            return new ApproveOutcome(
                    "承認人数が不足しています（" + e.approvers().size() + "/" + need + "）",
                    HubPanelView.TONE_WARN,
                    false);
        }
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle != null
                && JevCadence.paused(
                        Instant.now().getEpochSecond(), oracle.jevPausedUntilEpochSec())) {
            return new ApproveOutcome(
                    "価格表リセット後の停止中です（次の 02:00 JST まで）",
                    HubPanelView.TONE_WARN,
                    false);
        }
        PriceOracleService.ApplyResult result = OracleApplier.apply(doc, "dual:" + player.getName());
        if (!result.ok()) {
            inbox.markApplyFailed(e.proposalId(), result.code() + " " + result.detail());
            return new ApproveOutcome(
                    "適用失敗: " + result.code() + " " + result.detail(),
                    HubPanelView.TONE_DANGER,
                    false);
        }
        inbox.markApplied(e.proposalId(), result.detail());
        String detailText = OracleApplier.humanizeDetail(result.detail());
        return new ApproveOutcome(
                "Oracle v" + result.catalogVersion() + " へ適用しました: " + detailText,
                HubPanelView.TONE_OK,
                true);
    }

    private List<ProposalInbox.Entry> orderedProposals() {
        return inbox.list().stream()
                .sorted(Comparator.comparingLong(ProposalInbox.Entry::notedAtEpochMs).reversed())
                .toList();
    }

    private String resolveSelectedProposal(UUID adminId, List<ProposalInbox.Entry> ordered) {
        String current = selectedProposalByAdmin.get(adminId);
        if (current != null && ordered.stream().anyMatch(e -> e.proposalId().equals(current))) {
            return current;
        }
        if (ordered.isEmpty()) {
            selectedProposalByAdmin.remove(adminId);
            return null;
        }
        String first = ordered.get(0).proposalId();
        putBounded(selectedProposalByAdmin, adminId, first);
        return first;
    }

    private boolean hasUsePermission(Player player) {
        return player.hasPermission(PERM_USE) || player.isOp();
    }

    private boolean hasPullPermission(Player player) {
        return player.hasPermission(PERM_PULL) || player.isOp();
    }

    private boolean hasApprovePermission(Player player) {
        if (!player.hasPermission(PERM_APPROVE) && !player.isOp()) {
            return false;
        }
        return ApproverPolicy.allowed(
                player.getUniqueId(), plugin.getConfig().getStringList("approver-allowlist"));
    }

    static String parseMode(String body) {
        String needle = "\"mode\":\"";
        int at = body == null ? -1 : body.indexOf(needle);
        if (at < 0) {
            return "aggregate-heuristic";
        }
        int start = at + needle.length();
        int end = body.indexOf('"', start);
        return end < 0 ? "aggregate-heuristic" : body.substring(start, end);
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

    private static String shortId(String id) {
        if (id == null || id.isBlank()) {
            return "-";
        }
        return id.length() <= 10 ? id : id.substring(0, 10);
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
                "【OP専用】AI経済提案・オラクル",
                "提案取得・承認・Oracle価格確認",
                "停止中",
                HubPanelView.TONE_WARN,
                "AI経済提案",
                "状態",
                "停止中",
                "プラグインが停止しているため操作できません");
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】AI経済提案・オラクル",
                "提案取得・承認・Oracle価格確認",
                "OP専用・権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERM_USE,
                "AI経済提案の管理には fugu.ai.use が必要です");
    }

    static HubPanelView buildView(
            WorkerHealth health,
            Tab tab,
            List<ProposalInbox.Entry> proposals,
            String selectedProposalId,
            List<PriceOracleService.Quote> quotes,
            ExportSummary export,
            PendingConfirm pending,
            boolean canPull,
            boolean canApprove,
            int requiredApprovers) {
        WorkerHealth safeHealth = health == null ? new WorkerHealth(false, "DOWN") : health;
        List<ProposalInbox.Entry> list = proposals == null ? List.of() : proposals;
        List<PriceOracleService.Quote> quoteList = quotes == null ? List.of() : quotes;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "ワーカー疎通",
                                safeHealth.up() ? "UP" : "DOWN",
                                safeHealth.up() ? HubPanelView.TONE_OK : HubPanelView.TONE_DANGER),
                        new HubPanelView.Metric("モード", safeHealth.mode(), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("Inbox件数", list.size() + "件", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "必要承認数", Math.max(1, requiredApprovers) + "名", HubPanelView.TONE_INFO));

        List<HubPanelView.Section> sections = new ArrayList<>();
        if (tab == Tab.PRICES) {
            List<HubPanelView.Row> priceRows = new ArrayList<>();
            if (quoteList.isEmpty()) {
                priceRows.add(
                        new HubPanelView.Row(
                                "Oracle 価格なし", "0件", "PriceOracleService に登録がありません", HubPanelView.TONE_WARN));
            } else {
                int limit = Math.min(HubPanelView.MAX_ROWS_PER_SECTION, quoteList.size());
                for (int i = 0; i < limit; i++) {
                    PriceOracleService.Quote q = quoteList.get(i);
                    priceRows.add(
                            new HubPanelView.Row(
                                    q.targetId(),
                                    String.valueOf(q.price()),
                                    "v" + q.version() + " / proposal=" + shortId(q.lastProposalId()),
                                    HubPanelView.TONE_INFO));
                }
            }
            sections.add(new HubPanelView.Section("現在 Oracle 価格一覧 (" + quoteList.size() + "件)", priceRows));
        } else if (tab == Tab.EXPORT) {
            List<HubPanelView.Row> exportRows = new ArrayList<>();
            if (export == null || !export.available()) {
                exportRows.add(
                        new HubPanelView.Row(
                                "エクスポート不可",
                                "-",
                                export == null ? "未取得" : export.error(),
                                HubPanelView.TONE_WARN));
            } else {
                exportRows.add(
                        new HubPanelView.Row(
                                "匿名集計サマリー",
                                export.jsonBytes() + " bytes",
                                export.summaryLine(),
                                HubPanelView.TONE_OK));
            }
            sections.add(new HubPanelView.Section("匿名集計エクスポート", exportRows));
        } else {
            List<HubPanelView.Row> inboxRows = new ArrayList<>();
            ProposalInbox.Entry selected = null;
            if (list.isEmpty()) {
                inboxRows.add(
                        new HubPanelView.Row(
                                "提案なし",
                                "0件",
                                "『新規提案を取得』からワーカーに提案を問い合わせられます",
                                HubPanelView.TONE_INFO));
            } else {
                int limit = Math.min(list.size(), MAX_SELECTABLE_PROPOSALS);
                for (int i = 0; i < limit; i++) {
                    ProposalInbox.Entry e = list.get(i);
                    boolean isSel = e.proposalId().equals(selectedProposalId);
                    if (isSel) {
                        selected = e;
                    }
                    String tone =
                            isSel
                                    ? HubPanelView.TONE_OK
                                    : (e.status() == ProposalInbox.Status.APPLY_FAILED
                                                    || e.status() == ProposalInbox.Status.REJECTED
                                            ? HubPanelView.TONE_WARN
                                            : HubPanelView.TONE_INFO);
                    inboxRows.add(
                            new HubPanelView.Row(
                                    (isSel ? "▶ " : "") + shortId(e.proposalId()),
                                    e.status().name(),
                                    "承認 " + e.approvers().size() + "/" + Math.max(1, requiredApprovers),
                                    tone,
                                    "select_prop_" + i));
                }
            }
            sections.add(new HubPanelView.Section("提案 Inbox（クリック選択）", inboxRows));
            if (selected != null) {
                sections.add(
                        new HubPanelView.Section(
                                "選択中提案詳細 (" + shortId(selected.proposalId()) + ")",
                                buildSelectedDetailRows(selected)));
            }
        }

        List<HubPanelView.Action> actions = new ArrayList<>();
        if (pending != null) {
            if (pending.op() == PendingOp.PULL) {
                actions.add(
                        new HubPanelView.Action(
                                ACTION_CONFIRM_PULL,
                                "確定: 提案を取得 (有料API)",
                                HubPanelView.STYLE_DANGER,
                                true));
            } else {
                actions.add(
                        new HubPanelView.Action(
                                ACTION_CONFIRM_APPROVE,
                                "確定: 選択提案を承認",
                                HubPanelView.STYLE_DANGER,
                                true));
            }
            actions.add(
                    new HubPanelView.Action(
                            ACTION_CANCEL_OP, "キャンセル", HubPanelView.STYLE_SECONDARY, true));
        } else {
            actions.add(
                    new HubPanelView.Action(
                            ACTION_TAB_INBOX, "Inbox", HubPanelView.STYLE_SECONDARY, tab != Tab.INBOX));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_TAB_PRICES, "Oracle価格", HubPanelView.STYLE_SECONDARY, tab != Tab.PRICES));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_TAB_EXPORT, "匿名集計", HubPanelView.STYLE_SECONDARY, tab != Tab.EXPORT));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REQ_PULL, "新規提案取得", HubPanelView.STYLE_PRIMARY, canPull));
            boolean hasSel =
                    selectedProposalId != null
                            && list.stream().anyMatch(e -> e.proposalId().equals(selectedProposalId));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_REQ_APPROVE,
                            "選択提案を承認",
                            HubPanelView.STYLE_DANGER,
                            canApprove && hasSel));
        }

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】AI経済提案・オラクル",
                "提案取得・承認・Oracle価格確認",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                sections,
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private static List<HubPanelView.Row> buildSelectedDetailRows(ProposalInbox.Entry entry) {
        List<HubPanelView.Row> rows = new ArrayList<>();
        try {
            ProposalDocument doc = ProposalDocument.parseJson(entry.json());
            rows.add(
                    new HubPanelView.Row(
                            "分析期間 / ID",
                            doc.analysisPeriod(),
                            "ID: " + entry.proposalId(),
                            HubPanelView.TONE_INFO));
            if (!doc.warnings().isEmpty()) {
                rows.add(
                        new HubPanelView.Row(
                                "警告 (" + doc.warnings().size() + ")",
                                String.join(", ", doc.warnings()),
                                "適用前に内容を確認してください",
                                HubPanelView.TONE_WARN));
            }
            if (entry.applyDetail() != null && !entry.applyDetail().isBlank()) {
                rows.add(
                        new HubPanelView.Row(
                                "適用結果",
                                OracleApplier.humanizeDetail(entry.applyDetail()),
                                "",
                                HubPanelView.TONE_INFO));
            }
            if (doc.proposals().isEmpty()) {
                rows.add(
                        new HubPanelView.Row(
                                "変更案なし (NO_CHANGE)",
                                doc.noChangeReason().isBlank() ? "理由なし" : doc.noChangeReason(),
                                "価格変更は発生しません",
                                HubPanelView.TONE_INFO));
            } else {
                for (ProposalDocument.PriceProposal p : doc.proposals()) {
                    if (rows.size() >= HubPanelView.MAX_ROWS_PER_SECTION) {
                        break;
                    }
                    rows.add(
                            new HubPanelView.Row(
                                    p.targetId(),
                                    p.current() + " → " + p.proposed(),
                                    "risk=" + p.risk(),
                                    HubPanelView.TONE_INFO));
                }
            }
        } catch (RuntimeException ex) {
            rows.add(
                    new HubPanelView.Row(
                            "解析エラー",
                            ex.getClass().getSimpleName(),
                            "提案JSONを読み込めませんでした",
                            HubPanelView.TONE_DANGER));
        }
        return rows;
    }
}
