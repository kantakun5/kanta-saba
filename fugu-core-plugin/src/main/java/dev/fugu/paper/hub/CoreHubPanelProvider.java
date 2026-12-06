package dev.fugu.paper.hub;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.api.pack.PackEntry;
import dev.fugu.api.pack.PackUrls;
import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.difficulty.ServerDayCore;
import dev.fugu.paper.FuguCorePlugin;
import dev.fugu.paper.claim.PlayerdataPaths;
import dev.fugu.paper.companion.CompanionHudPublisher;
import dev.fugu.paper.companion.CoordinateShareBridge;
import dev.fugu.paper.difficulty.MobDayCap;
import dev.fugu.paper.difficulty.ServerDayService;
import dev.fugu.paper.mailbox.MailboxFormatter;
import dev.fugu.paper.notice.JoinNotices;
import dev.fugu.paper.pack.CoreResourcePackCoordinator;
import dev.fugu.paper.pay.PayService;
import dev.fugu.paper.reward.DailyChallengeService;
import dev.fugu.vault.VaultAmountConverter;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * B-137 + B-138 {@link HubPanelProvider} for FuguCore inline panels: {@code fugu_mailbox},
 * {@code fugu_claim}, {@code fugu_packs}, {@code fugu_pay}, {@code hud}, {@code coords_gui},
 * {@code difficulty}, {@code op_core}, and {@code op_hud_perf}.
 */
public final class CoreHubPanelProvider implements HubPanelProvider {
    public static final String ENTRY_MAILBOX = "fugu_mailbox";
    public static final String ENTRY_CLAIM = "fugu_claim";
    public static final String ENTRY_PACKS = "fugu_packs";
    public static final String ENTRY_PAY = "fugu_pay";
    public static final String ENTRY_HUD = "hud";
    public static final String ENTRY_COORDS = "coords_gui";
    public static final String ENTRY_DIFFICULTY = "difficulty";
    public static final String ENTRY_OP_CORE = "op_core";
    public static final String ENTRY_OP_HUD_PERF = "op_hud_perf";

    public static final String ACTION_CLAIM_ALL = "claim_all";
    public static final String ACTION_REAPPLY = "reapply";

    // fugu_pay actions (all match [a-z0-9_]{1,32})
    public static final String ACTION_PAY_FIND = "find_player";
    public static final String ACTION_PAY_SET_AMOUNT = "set_amount";
    public static final String ACTION_PAY_ADD_10 = "add_10";
    public static final String ACTION_PAY_ADD_100 = "add_100";
    public static final String ACTION_PAY_ADD_1000 = "add_1000";
    public static final String ACTION_PAY_RESET = "reset_draft";
    public static final String ACTION_PAY_TO_CONFIRM = "to_confirm";
    public static final String ACTION_PAY_CONFIRM_SEND = "confirm_send";
    public static final String ACTION_PAY_BACK_EDIT = "back_edit";
    public static final String PREFIX_SELECT_PLAYER = "select_p_";
    private static final int MAX_ONLINE_CANDIDATES = 16;

    // hud / op_hud_perf actions
    public static final String ACTION_TOGGLE_MONEY = "toggle_money";
    public static final String ACTION_TOGGLE_STATS = "toggle_stats";
    public static final String ACTION_TOGGLE_PERF = "toggle_perf";

    // coords_gui actions
    public static final String ACTION_SHARE_NOW = "share_now";
    public static final String ACTION_VIS_PUBLIC = "vis_public";
    public static final String ACTION_VIS_APPROX = "vis_approx";
    public static final String ACTION_VIS_HIDDEN = "vis_hidden";

    // difficulty actions
    public static final String ACTION_REFRESH = "refresh";

    // op_core actions
    public static final String ACTION_OP_SELFTEST = "run_selftest";
    public static final String ACTION_OP_REQ_SETDAY = "req_setday";
    public static final String ACTION_OP_CONFIRM_SETDAY = "confirm_setday";
    public static final String ACTION_OP_REQ_ASYNCREWARD = "req_asyncreward";
    public static final String ACTION_OP_CONFIRM_ASYNCREWARD = "confirm_asyncreward";
    public static final String ACTION_OP_REQ_SMOKE_DAILY = "req_smoke_daily";
    public static final String ACTION_OP_CONFIRM_SMOKE_DAILY = "confirm_smoke_daily";
    public static final String ACTION_OP_CANCEL = "cancel_op";

    public static final String PERMISSION_COMMAND = "fugu.command";
    public static final String PERMISSION_PAY = "fugu.pay.use";
    public static final String PERMISSION_HUD = "fugu.hud.use";
    public static final String PERMISSION_COORDS_SHARE = "fugu.coords.share";
    public static final String PERMISSION_COORDS_VISIBILITY = "fugu.coords.visibility";
    public static final String PERMISSION_DIFFICULTY_VIEW = "fugu.difficulty.view";
    public static final String PERMISSION_DIFFICULTY_ADMIN = "fugu.difficulty.admin";
    public static final String PERMISSION_ADMIN = "fugu.admin";
    private static final int MAX_SETDAY = 10_000;
    private static final long MAX_TEST_REWARD_MINOR = 100_000_000L;

    private static final Set<String> SUPPORTED_ENTRY_IDS =
            Set.of(
                    ENTRY_MAILBOX,
                    ENTRY_CLAIM,
                    ENTRY_PACKS,
                    ENTRY_PAY,
                    ENTRY_HUD,
                    ENTRY_COORDS,
                    ENTRY_DIFFICULTY,
                    ENTRY_OP_CORE,
                    ENTRY_OP_HUD_PERF);

    enum Access {
        ALLOWED,
        DENIED,
        OFFLINE
    }

    record PlayerState(Access access, boolean localAddress) {}

    public record ClaimBatchOutcome(
            int claimed,
            List<String> summaries,
            boolean empty,
            boolean inventoryFull,
            String stopReason) {
        public ClaimBatchOutcome {
            summaries = summaries == null ? List.of() : List.copyOf(summaries);
            stopReason = stopReason == null ? "" : stopReason;
        }
    }

    record HudSnapshot(
            boolean moneyVisible,
            boolean statsVisible,
            boolean perfVisible,
            boolean isOp,
            double tps,
            double mspt) {}

    record CoordsSnapshot(
            String worldName,
            double x,
            double y,
            double z,
            CoordinateShareService.Visibility visibility,
            boolean canShare,
            boolean canChangeVisibility) {}

    record DifficultySnapshot(ServerDayCore.State state, MobDayCap scaling) {}

    record ControlStatusSnapshot(
            String localState,
            String deploymentId,
            long epoch,
            boolean economyActive,
            int currentDay,
            int openHoldsCount) {}

    record ActionOutcome(boolean ok, String message) {}

    interface Runtime {
        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        void runAsync(Runnable task);

        PlayerState inspectPlayer(UUID playerId);

        boolean isEconomyActive();

        EntitlementService entitlementService();

        ControlContext controlContext();

        ClaimBatchOutcome claimAll(UUID playerId);

        List<PackEntry> registeredPacks();

        boolean isPackCurrent(UUID playerId, PackEntry entry, boolean localPlayer);

        void reapplyPacks(UUID playerId);

        default boolean hasPermission(UUID playerId, String permission) {
            PlayerState state = inspectPlayer(playerId);
            return state != null && state.access() == Access.ALLOWED;
        }

        default boolean isOp(UUID playerId) {
            return false;
        }

        default boolean isInRaidWorld(UUID playerId) {
            return false;
        }

        default int currencyScale() {
            return 2;
        }

        default PayService payService() {
            return null;
        }

        default HudSnapshot hudSnapshot(UUID playerId) {
            return null;
        }

        default boolean toggleHud(UUID playerId, String noticeType) {
            return false;
        }

        default CoordsSnapshot coordsSnapshot(UUID playerId) {
            return null;
        }

        default ActionOutcome shareCoordsNow(UUID playerId) {
            return new ActionOutcome(false, "座標機能は利用できません。");
        }

        default ActionOutcome setCoordsVisibility(
                UUID playerId, CoordinateShareService.Visibility visibility) {
            return new ActionOutcome(false, "座標機能は利用できません。");
        }

        default DifficultySnapshot difficultySnapshot() {
            return null;
        }

        default DifficultySnapshot setServerDay(int day) {
            return null;
        }

        default ControlStatusSnapshot controlStatusSnapshot(UUID playerId) {
            ControlContext ctx = controlContext();
            return new ControlStatusSnapshot(
                    isEconomyActive() ? "ACTIVE" : "MAINTENANCE",
                    ctx == null ? "unknown" : ctx.deploymentId().value(),
                    ctx == null ? 0L : ctx.controlEpoch(),
                    isEconomyActive(),
                    1,
                    0);
        }

        default String runSelftest() {
            return "selftest: unavailable";
        }

        default CompletableFuture<ActionOutcome> grantAsyncTestReward(UUID playerId, long minor) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "CurrencyService が利用できません。"));
        }

        default ActionOutcome smokeCompleteDaily(UUID playerId) {
            return new ActionOutcome(false, "DailyChallengeService が利用できません。");
        }
    }

    private record Notice(String text, String tone) {}

    private static final class PayDraft {
        volatile UUID targetId;
        volatile String targetName = "";
        volatile boolean targetOnline;
        volatile long amountMinor;
        volatile boolean confirming;
        volatile List<PayService.TargetInfo> candidates = List.of();
    }

    private enum OpActionKind {
        SET_DAY,
        ASYNC_REWARD,
        SMOKE_DAILY
    }

    private record OpPending(OpActionKind kind, int dayValue, long minorValue) {}

    private final Runtime runtime;
    private final MailboxFormatter mailboxFormatter;
    private final Map<UUID, PayDraft> payDrafts = new ConcurrentHashMap<>();
    private final Map<UUID, OpPending> opPendingActions = new ConcurrentHashMap<>();

    public CoreHubPanelProvider(FuguCorePlugin plugin) {
        this(
                new PluginRuntime(Objects.requireNonNull(plugin, "plugin")),
                plugin.mailboxFormatter());
    }

    CoreHubPanelProvider(Runtime runtime, MailboxFormatter mailboxFormatter) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.mailboxFormatter =
                mailboxFormatter == null ? new MailboxFormatter(2) : mailboxFormatter;
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED_ENTRY_IDS;
    }

    public void clearPlayerState(UUID playerId) {
        if (playerId != null) {
            payDrafts.remove(playerId);
            opPendingActions.remove(playerId);
        }
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        String entryId = request.entryId();
        if (!SUPPORTED_ENTRY_IDS.contains(entryId)) {
            return CompletableFuture.completedFuture(unsupportedEntryView(entryId));
        }
        return runOnMainFuture(
                        () -> {
                            UUID playerId = request.playerId();
                            PlayerState state = runtime.inspectPlayer(playerId);
                            return dispatchInspect(playerId, entryId, state);
                        })
                .thenCompose(f -> f)
                .exceptionally(ex -> errorView(entryId, "パネル情報の取得に失敗しました", ex.getMessage()));
    }

    private CompletableFuture<HubPanelView> dispatchInspect(
            UUID playerId, String entryId, PlayerState state) {
        HubPanelView gate = gateView(playerId, entryId, state);
        if (gate != null) {
            return CompletableFuture.completedFuture(gate);
        }
        return switch (entryId) {
            case ENTRY_PACKS -> CompletableFuture.completedFuture(
                    buildPacksView(playerId, state.localAddress(), runtime.isEconomyActive()));
            case ENTRY_PAY -> inspectPayAsync(playerId, "", HubPanelView.TONE_INFO, false);
            case ENTRY_HUD -> CompletableFuture.completedFuture(buildHudView(playerId));
            case ENTRY_COORDS -> CompletableFuture.completedFuture(buildCoordsView(playerId));
            case ENTRY_DIFFICULTY -> CompletableFuture.completedFuture(buildDifficultyView());
            case ENTRY_OP_CORE -> inspectOpCoreAsync(playerId, "", HubPanelView.TONE_INFO, false);
            case ENTRY_OP_HUD_PERF -> CompletableFuture.completedFuture(buildOpPerfView(playerId));
            default -> inspectMailboxAsync(
                    playerId, entryId, null, "", HubPanelView.TONE_INFO, false);
        };
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        String entryId = request.entryId();
        if (!SUPPORTED_ENTRY_IDS.contains(entryId)) {
            return CompletableFuture.completedFuture(unsupportedEntryView(entryId));
        }
        String actionId = request.actionId();
        return runOnMainFuture(
                        () -> {
                            UUID playerId = request.playerId();
                            PlayerState state = runtime.inspectPlayer(playerId);
                            HubPanelView gate = gateView(playerId, entryId, state);
                            if (gate != null) {
                                return CompletableFuture.completedFuture(gate);
                            }
                            return switch (entryId) {
                                case ENTRY_PACKS -> actPacks(
                                        playerId, state.localAddress(), actionId);
                                case ENTRY_PAY -> actPay(request);
                                case ENTRY_HUD -> actHud(playerId, actionId);
                                case ENTRY_COORDS -> actCoords(playerId, actionId);
                                case ENTRY_DIFFICULTY -> actDifficulty(actionId);
                                case ENTRY_OP_CORE -> actOpCore(request);
                                case ENTRY_OP_HUD_PERF -> actOpPerf(playerId, actionId);
                                default -> actMailbox(playerId, entryId, actionId);
                            };
                        })
                .thenCompose(f -> f)
                .exceptionally(ex -> errorView(entryId, "操作の実行に失敗しました", ex.getMessage()));
    }

    // ------------------------------------------------------------------------- fugu_packs

    private CompletableFuture<HubPanelView> actPacks(
            UUID playerId, boolean localAddress, String actionId) {
        boolean economyActive = runtime.isEconomyActive();
        if (!ACTION_REAPPLY.equals(actionId)) {
            return CompletableFuture.completedFuture(
                    buildPacksView(playerId, localAddress, economyActive)
                            .withNotice("未対応の操作です: " + actionId, HubPanelView.TONE_WARN, false));
        }
        if (runtime.registeredPacks().isEmpty()) {
            return CompletableFuture.completedFuture(
                    buildPacksView(playerId, localAddress, economyActive)
                            .withNotice("送信できるリソースパックがありません", HubPanelView.TONE_WARN, false));
        }
        runtime.reapplyPacks(playerId);
        return CompletableFuture.completedFuture(
                buildPacksView(playerId, localAddress, economyActive)
                        .withNotice("リソースパックを再送信しました", HubPanelView.TONE_OK, false));
    }

    // ------------------------------------------------------------------------- fugu_mailbox / fugu_claim

    private CompletableFuture<HubPanelView> actMailbox(
            UUID playerId, String entryId, String actionId) {
        if (!runtime.isEconomyActive()) {
            return CompletableFuture.completedFuture(
                    maintenanceMailboxView(entryId)
                            .withNotice(JoinNotices.MAINTENANCE, HubPanelView.TONE_WARN, false));
        }
        if (!ACTION_CLAIM_ALL.equals(actionId)) {
            return inspectMailboxAsync(
                    playerId,
                    entryId,
                    null,
                    "未対応の操作です: " + actionId,
                    HubPanelView.TONE_WARN,
                    false);
        }
        ClaimBatchOutcome outcome = runtime.claimAll(playerId);
        return inspectMailboxAsync(playerId, entryId, outcome, "", HubPanelView.TONE_INFO, true);
    }

    private CompletableFuture<HubPanelView> inspectMailboxAsync(
            UUID playerId,
            String entryId,
            ClaimBatchOutcome outcome,
            String fixedNotice,
            String fixedNoticeTone,
            boolean refreshDashboard) {
        if (!runtime.isEconomyActive()) {
            return CompletableFuture.completedFuture(
                    applyMailboxOutcomeNotice(
                            maintenanceMailboxView(entryId),
                            outcome,
                            0,
                            fixedNotice,
                            fixedNoticeTone,
                            refreshDashboard));
        }
        EntitlementService entitlements = runtime.entitlementService();
        ControlContext ctx = runtime.controlContext();
        if (entitlements == null || ctx == null) {
            HubPanelView unavailable =
                    HubPanelView.message(
                            entryId,
                            mailboxTitle(entryId),
                            mailboxSubtitle(entryId),
                            "準備中",
                            HubPanelView.TONE_WARN,
                            "状態",
                            "郵便受け",
                            "ただいま起動中です。少し待ってから再度お試しください。",
                            "");
            return CompletableFuture.completedFuture(
                    applyMailboxOutcomeNotice(
                            unavailable,
                            outcome,
                            0,
                            fixedNotice,
                            fixedNoticeTone,
                            refreshDashboard));
        }
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        try {
            runtime.runAsync(
                    () -> {
                        try {
                            EntitlementService.MailboxResult result =
                                    entitlements.listMailbox(
                                            new EntitlementService.MailboxRequest(
                                                    new PlayerId(playerId.toString()), ctx));
                            if (!result.errorCode().isOk()) {
                                future.complete(
                                        applyMailboxOutcomeNotice(
                                                mailboxErrorView(entryId, result.errorCode().name()),
                                                outcome,
                                                0,
                                                fixedNotice,
                                                fixedNoticeTone,
                                                refreshDashboard));
                                return;
                            }
                            List<EntitlementService.MailboxEntry> available = new ArrayList<>();
                            for (EntitlementService.MailboxEntry entry : result.entries()) {
                                if (entry.status() == EntitlementStatus.AVAILABLE) {
                                    available.add(entry);
                                }
                            }
                            future.complete(
                                    applyMailboxOutcomeNotice(
                                            buildMailboxView(entryId, available),
                                            outcome,
                                            available.size(),
                                            fixedNotice,
                                            fixedNoticeTone,
                                            refreshDashboard));
                        } catch (RuntimeException ex) {
                            future.complete(
                                    applyMailboxOutcomeNotice(
                                            mailboxErrorView(entryId, ex.getMessage()),
                                            outcome,
                                            0,
                                            fixedNotice,
                                            fixedNoticeTone,
                                            refreshDashboard));
                        }
                    });
        } catch (RuntimeException ex) {
            future.complete(
                    applyMailboxOutcomeNotice(
                            mailboxErrorView(entryId, ex.getMessage()),
                            outcome,
                            0,
                            fixedNotice,
                            fixedNoticeTone,
                            refreshDashboard));
        }
        return future;
    }

    // ------------------------------------------------------------------------- fugu_pay

    private CompletableFuture<HubPanelView> inspectPayAsync(
            UUID playerId, String notice, String noticeTone, boolean refreshDashboard) {
        return runOnMainFuture(
                        () -> {
                            PayService payService = runtime.payService();
                            if (payService == null || !runtime.isEconomyActive()) {
                                return CompletableFuture.completedFuture(
                                        maintenancePayView(notice, noticeTone, refreshDashboard));
                            }
                            PayDraft draft =
                                    payDrafts.computeIfAbsent(playerId, ignored -> new PayDraft());
                            List<PayService.TargetInfo> onlineTargets =
                                    limitCandidates(payService.listOnlineTargets(playerId));
                            draft.candidates = onlineTargets;
                            boolean inRaid = runtime.isInRaidWorld(playerId);
                            return payService
                                    .getBalanceMinorAsync(playerId)
                                    .handle(
                                            (balOpt, ex) ->
                                                    ex != null || balOpt == null
                                                            ? OptionalLong.empty()
                                                            : balOpt)
                                    .thenCompose(
                                            balOpt ->
                                                    runOnMainFuture(
                                                            () ->
                                                                    buildPayView(
                                                                            playerId,
                                                                            payService,
                                                                            draft,
                                                                            onlineTargets,
                                                                            balOpt,
                                                                            inRaid,
                                                                            notice,
                                                                            noticeTone,
                                                                            refreshDashboard)));
                        })
                .thenCompose(f -> f);
    }

    private CompletableFuture<HubPanelView> actPay(HubPanelRequest request) {
        UUID playerId = request.playerId();
        PayService payService = runtime.payService();
        if (payService == null || !runtime.isEconomyActive()) {
            return CompletableFuture.completedFuture(
                    maintenancePayView(JoinNotices.MAINTENANCE, HubPanelView.TONE_WARN, false));
        }
        PayDraft draft = payDrafts.computeIfAbsent(playerId, ignored -> new PayDraft());
        String action = request.actionId();

        if (ACTION_PAY_RESET.equals(action)) {
            payDrafts.put(playerId, new PayDraft());
            return inspectPayAsync(playerId, "入力内容をリセットしました", HubPanelView.TONE_INFO, false);
        }
        if (ACTION_PAY_BACK_EDIT.equals(action)) {
            draft.confirming = false;
            return inspectPayAsync(playerId, "修正画面に戻りました", HubPanelView.TONE_INFO, false);
        }
        if (action.startsWith(PREFIX_SELECT_PLAYER)) {
            return handlePaySelectCandidate(playerId, draft, action, payService);
        }
        if (ACTION_PAY_FIND.equals(action)) {
            return handlePayFindPlayer(playerId, draft, request.input(), payService);
        }
        if (ACTION_PAY_SET_AMOUNT.equals(action)) {
            return handlePaySetAmount(playerId, draft, request.input(), payService);
        }
        if (ACTION_PAY_ADD_10.equals(action)
                || ACTION_PAY_ADD_100.equals(action)
                || ACTION_PAY_ADD_1000.equals(action)) {
            long addMajor =
                    switch (action) {
                        case ACTION_PAY_ADD_10 -> 10L;
                        case ACTION_PAY_ADD_100 -> 100L;
                        default -> 1000L;
                    };
            long addMinor = payService.majorToMinor(addMajor);
            long next = Math.min(payService.maxMinor(), saturatingAdd(draft.amountMinor, addMinor));
            draft.amountMinor = next;
            draft.confirming = false;
            return inspectPayAsync(
                    playerId,
                    "送金額: " + payService.formatCoins(next) + " コイン",
                    HubPanelView.TONE_INFO,
                    false);
        }
        if (ACTION_PAY_TO_CONFIRM.equals(action)) {
            return handlePayToConfirm(playerId, draft, payService);
        }
        if (ACTION_PAY_CONFIRM_SEND.equals(action)) {
            return handlePayConfirmSend(request, draft, payService);
        }
        return inspectPayAsync(playerId, "未対応の操作です: " + action, HubPanelView.TONE_WARN, false);
    }

    private CompletableFuture<HubPanelView> handlePaySelectCandidate(
            UUID playerId, PayDraft draft, String action, PayService payService) {
        String suffix = action.substring(PREFIX_SELECT_PLAYER.length());
        int idx;
        try {
            idx = Integer.parseInt(suffix);
        } catch (NumberFormatException ex) {
            return inspectPayAsync(playerId, "プレイヤー選択が不正です", HubPanelView.TONE_WARN, false);
        }
        List<PayService.TargetInfo> candidates = draft.candidates;
        if (idx < 0 || idx >= candidates.size()) {
            return inspectPayAsync(
                    playerId, "選択したプレイヤーが見つかりません。一覧を更新しました", HubPanelView.TONE_WARN, false);
        }
        PayService.TargetInfo picked = candidates.get(idx);
        draft.targetId = picked.playerId();
        draft.targetName = picked.name();
        draft.targetOnline = picked.online();
        draft.confirming = false;
        return inspectPayAsync(
                playerId, "送り先を " + picked.name() + " に設定しました", HubPanelView.TONE_OK, false);
    }

    private CompletableFuture<HubPanelView> handlePayFindPlayer(
            UUID playerId, PayDraft draft, String rawInput, PayService payService) {
        PayService.TargetLookup lookup = payService.resolveTarget(playerId, rawInput);
        return switch (lookup.status()) {
            case EMPTY_INPUT -> inspectPayAsync(
                    playerId, "上の入力欄に相手プレイヤー名を入力してください", HubPanelView.TONE_WARN, false);
            case SELF -> inspectPayAsync(
                    playerId, "自分自身には送金できません", HubPanelView.TONE_WARN, false);
            case NOT_FOUND -> inspectPayAsync(
                    playerId,
                    "相手が見つかりません（オンラインまたは接続履歴のある名前のみ）",
                    HubPanelView.TONE_WARN,
                    false);
            case FOUND -> {
                PayService.TargetInfo target = lookup.target();
                draft.targetId = target.playerId();
                draft.targetName = target.name();
                draft.targetOnline = target.online();
                draft.confirming = false;
                String mode = target.online() ? "オンライン" : "オフライン/キャッシュ";
                yield inspectPayAsync(
                        playerId,
                        "送り先を " + target.name() + " (" + mode + ") に設定しました",
                        HubPanelView.TONE_OK,
                        false);
            }
        };
    }

    private CompletableFuture<HubPanelView> handlePaySetAmount(
            UUID playerId, PayDraft draft, String rawInput, PayService payService) {
        OptionalLong parsed = payService.parseAmountMinor(rawInput);
        if (parsed.isEmpty()) {
            return inspectPayAsync(
                    playerId,
                    "上の入力欄に正しい正の金額を入力してください（例: 100 または 10.5）",
                    HubPanelView.TONE_WARN,
                    false);
        }
        long minor = parsed.getAsLong();
        if (minor < payService.minMinor()) {
            return inspectPayAsync(
                    playerId,
                    "最小送金額は " + payService.formatCoins(payService.minMinor()) + " ふぐコインです",
                    HubPanelView.TONE_WARN,
                    false);
        }
        if (minor > payService.maxMinor()) {
            return inspectPayAsync(
                    playerId,
                    "1回あたりの送金上限（" + payService.formatCoins(payService.maxMinor()) + " ふぐコイン）を超えています",
                    HubPanelView.TONE_WARN,
                    false);
        }
        draft.amountMinor = minor;
        draft.confirming = false;
        return inspectPayAsync(
                playerId,
                "送金額を " + payService.formatCoins(minor) + " コインに設定しました",
                HubPanelView.TONE_OK,
                false);
    }

    private CompletableFuture<HubPanelView> handlePayToConfirm(
            UUID playerId, PayDraft draft, PayService payService) {
        if (runtime.isInRaidWorld(playerId)) {
            return inspectPayAsync(playerId, "レイドワールド内からは送金できません", HubPanelView.TONE_WARN, false);
        }
        if (draft.targetId == null) {
            return inspectPayAsync(playerId, "先に送り先を選択してください", HubPanelView.TONE_WARN, false);
        }
        if (draft.amountMinor < payService.minMinor()) {
            return inspectPayAsync(playerId, "正の送金額を指定してください", HubPanelView.TONE_WARN, false);
        }
        if (draft.amountMinor > payService.maxMinor()) {
            return inspectPayAsync(
                    playerId,
                    "1回あたりの送金上限（" + payService.formatCoins(payService.maxMinor()) + " ふぐコイン）を超えています",
                    HubPanelView.TONE_WARN,
                    false);
        }
        return payService
                .getBalanceMinorAsync(playerId)
                .thenCompose(
                        balOpt ->
                                runOnMainFuture(
                                                () -> {
                                                    if (balOpt.isPresent()
                                                            && balOpt.getAsLong() < draft.amountMinor) {
                                                        return inspectPayAsync(
                                                                playerId,
                                                                "所持金が不足しています",
                                                                HubPanelView.TONE_WARN,
                                                                false);
                                                    }
                                                    draft.confirming = true;
                                                    return inspectPayAsync(
                                                            playerId,
                                                            "内容を確認して「送金を実行」を押してください",
                                                            HubPanelView.TONE_INFO,
                                                            false);
                                                })
                                        .thenCompose(f -> f));
    }

    private CompletableFuture<HubPanelView> handlePayConfirmSend(
            HubPanelRequest request, PayDraft draft, PayService payService) {
        UUID playerId = request.playerId();
        if (runtime.isInRaidWorld(playerId)) {
            draft.confirming = false;
            return inspectPayAsync(playerId, "レイドワールド内からは送金できません", HubPanelView.TONE_WARN, false);
        }
        if (!draft.confirming || draft.targetId == null || draft.amountMinor <= 0L) {
            draft.confirming = false;
            return inspectPayAsync(
                    playerId, "送金内容が確定していません。やり直してください", HubPanelView.TONE_WARN, false);
        }
        UUID targetId = draft.targetId;
        String targetName = draft.targetName;
        long amountMinor = draft.amountMinor;
        return payService
                .transferAsync(playerId, request.playerName(), targetId, targetName, amountMinor)
                .thenCompose(
                        outcome ->
                                runOnMainFuture(
                                                () -> {
                                                    if (outcome != null && outcome.ok()) {
                                                        payDrafts.remove(playerId);
                                                        return inspectPayAsync(
                                                                playerId,
                                                                outcome.message(),
                                                                HubPanelView.TONE_OK,
                                                                true);
                                                    }
                                                    draft.confirming = false;
                                                    String msg =
                                                            outcome == null
                                                                    ? "送金に失敗しました"
                                                                    : outcome.message();
                                                    return inspectPayAsync(
                                                            playerId,
                                                            msg,
                                                            HubPanelView.TONE_WARN,
                                                            false);
                                                })
                                        .thenCompose(f -> f));
    }

    private HubPanelView buildPayView(
            UUID playerId,
            PayService payService,
            PayDraft draft,
            List<PayService.TargetInfo> onlineTargets,
            OptionalLong balanceOpt,
            boolean inRaid,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        long bal = balanceOpt.isPresent() ? balanceOpt.getAsLong() : -1L;
        String balText = bal >= 0L ? payService.formatCoins(bal) + " コイン" : "取得中...";
        String targetText =
                draft.targetId == null
                        ? "未選択"
                        : draft.targetName + (draft.targetOnline ? " (オンライン)" : " (キャッシュ)");
        String amountText = payService.formatCoins(draft.amountMinor) + " コイン";

        if (draft.confirming && draft.targetId != null && draft.amountMinor > 0L) {
            String afterText =
                    bal < 0L
                            ? "確認不可"
                            : (bal >= draft.amountMinor
                                    ? payService.formatCoins(bal - draft.amountMinor) + " コイン"
                                    : "残高不足");
            List<HubPanelView.Metric> metrics =
                    List.of(
                            new HubPanelView.Metric("送り先", draft.targetName, HubPanelView.TONE_INFO),
                            new HubPanelView.Metric("送金額", amountText, HubPanelView.TONE_WARN),
                            new HubPanelView.Metric("現在残高", balText, HubPanelView.TONE_INFO),
                            new HubPanelView.Metric(
                                    "送金後残高目安",
                                    afterText,
                                    bal >= draft.amountMinor
                                            ? HubPanelView.TONE_OK
                                            : HubPanelView.TONE_DANGER));
            List<HubPanelView.Row> rows =
                    List.of(
                            new HubPanelView.Row(
                                    "送り先",
                                    draft.targetName,
                                    draft.targetOnline
                                            ? "オンライン（送金時に即時通知されます）"
                                            : "オフライン（キャッシュ済みプレイヤー）",
                                    HubPanelView.TONE_INFO),
                            new HubPanelView.Row(
                                    "送金額",
                                    payService.formatCoins(draft.amountMinor) + " ふぐコイン",
                                    "1回上限: " + payService.formatCoins(payService.maxMinor()) + " コイン",
                                    HubPanelView.TONE_WARN),
                            new HubPanelView.Row(
                                    "送金後残高目安",
                                    afterText,
                                    "「送金を実行」を押すと取り消しできません。",
                                    bal >= draft.amountMinor
                                            ? HubPanelView.TONE_OK
                                            : HubPanelView.TONE_DANGER));
            boolean canSend =
                    !inRaid
                            && runtime.isEconomyActive()
                            && !payService.isInFlight(playerId)
                            && (bal < 0L || bal >= draft.amountMinor);
            List<HubPanelView.Action> actions =
                    List.of(
                            new HubPanelView.Action(
                                    ACTION_PAY_CONFIRM_SEND,
                                    "送金を実行",
                                    HubPanelView.STYLE_PRIMARY,
                                    canSend),
                            new HubPanelView.Action(
                                    ACTION_PAY_BACK_EDIT,
                                    "戻って修正",
                                    HubPanelView.STYLE_SECONDARY,
                                    true));
            return new HubPanelView(
                    ENTRY_PAY,
                    "送金（最終確認）",
                    "送り先と送金額を確認して実行",
                    "確認中",
                    HubPanelView.TONE_WARN,
                    metrics,
                    List.of(new HubPanelView.Section("送金確認", rows)),
                    actions,
                    notice,
                    noticeTone,
                    refreshDashboard,
                    null);
        }

        boolean insufficient = bal >= 0L && draft.amountMinor > bal;
        String stateLabel =
                inRaid
                        ? "レイド中不可"
                        : insufficient
                                ? "残高不足"
                                : (draft.targetId != null && draft.amountMinor >= payService.minMinor()
                                        ? "確認可能"
                                        : "作成中");
        String stateTone =
                inRaid || insufficient
                        ? HubPanelView.TONE_DANGER
                        : ("確認可能".equals(stateLabel)
                                ? HubPanelView.TONE_OK
                                : HubPanelView.TONE_INFO);

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("利用可能残高", balText, HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "選択相手",
                                targetText,
                                draft.targetId != null ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric("送金額", amountText, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("状態", stateLabel, stateTone));

        List<HubPanelView.Section> sections = new ArrayList<>();
        if (draft.targetId != null && !draft.targetOnline) {
            sections.add(
                    new HubPanelView.Section(
                            "選択中の送り先",
                            List.of(
                                    new HubPanelView.Row(
                                            draft.targetName,
                                            "選択中（オフライン）",
                                            "キャッシュ済みアカウントへ送金します",
                                            HubPanelView.TONE_OK))));
        }
        List<HubPanelView.Row> candidateRows = new ArrayList<>();
        if (onlineTargets.isEmpty()) {
            candidateRows.add(
                    new HubPanelView.Row(
                            "状態",
                            "他のオンラインプレイヤーはいません",
                            "上の入力欄にプレイヤー名を入力して「相手を検索」を押してください。",
                            HubPanelView.TONE_INFO));
        } else {
            for (int i = 0; i < onlineTargets.size(); i++) {
                PayService.TargetInfo target = onlineTargets.get(i);
                boolean selected = draft.targetId != null && draft.targetId.equals(target.playerId());
                candidateRows.add(
                        new HubPanelView.Row(
                                target.name(),
                                selected ? "選択中" : "選択",
                                selected ? "このプレイヤーが送り先に選ばれています" : "クリックして送り先に選択",
                                selected ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                                PREFIX_SELECT_PLAYER + i));
            }
        }
        sections.add(new HubPanelView.Section("オンラインプレイヤー（クリックで選択）", candidateRows));

        boolean canConfirm =
                !inRaid
                        && draft.targetId != null
                        && draft.amountMinor >= payService.minMinor()
                        && draft.amountMinor <= payService.maxMinor()
                        && (bal < 0L || bal >= draft.amountMinor);
        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_PAY_FIND, "相手を検索", HubPanelView.STYLE_SECONDARY, !inRaid),
                        new HubPanelView.Action(
                                ACTION_PAY_SET_AMOUNT, "入力額をセット", HubPanelView.STYLE_SECONDARY, !inRaid),
                        new HubPanelView.Action(
                                ACTION_PAY_ADD_10, "+10", HubPanelView.STYLE_SECONDARY, !inRaid),
                        new HubPanelView.Action(
                                ACTION_PAY_ADD_100, "+100", HubPanelView.STYLE_SECONDARY, !inRaid),
                        new HubPanelView.Action(
                                ACTION_PAY_ADD_1000, "+1,000", HubPanelView.STYLE_SECONDARY, !inRaid),
                        new HubPanelView.Action(
                                ACTION_PAY_RESET, "リセット", HubPanelView.STYLE_SECONDARY, true),
                        new HubPanelView.Action(
                                ACTION_PAY_TO_CONFIRM, "確認へ進む", HubPanelView.STYLE_PRIMARY, canConfirm));

        return new HubPanelView(
                ENTRY_PAY,
                "送金",
                "相手を選んで金額を指定し確認後にコインを送金",
                inRaid ? "レイド中不可" : (canConfirm ? "確認可能" : "入力待ち"),
                stateTone,
                metrics,
                sections,
                actions,
                notice,
                noticeTone,
                refreshDashboard,
                new HubPanelView.Input(
                        "相手名 または 金額（例: 100）", "", HubPanelView.Input.MODE_TEXT, 32));
    }

    private HubPanelView maintenancePayView(
            String notice, String noticeTone, boolean refreshDashboard) {
        return new HubPanelView(
                ENTRY_PAY,
                "送金",
                "他プレイヤーへのコイン送金",
                "メンテナンス中",
                HubPanelView.TONE_WARN,
                List.of(new HubPanelView.Metric("状態", "メンテナンス中", HubPanelView.TONE_WARN)),
                List.of(
                        new HubPanelView.Section(
                                "案内",
                                List.of(
                                        new HubPanelView.Row(
                                                "送金機能",
                                                JoinNotices.MAINTENANCE,
                                                "経済機能の再開後に利用できます。",
                                                HubPanelView.TONE_WARN)))),
                List.of(),
                notice,
                noticeTone,
                refreshDashboard,
                null);
    }

    private static List<PayService.TargetInfo> limitCandidates(
            List<PayService.TargetInfo> targets) {
        if (targets == null || targets.isEmpty()) {
            return List.of();
        }
        int count = Math.min(MAX_ONLINE_CANDIDATES, targets.size());
        return List.copyOf(targets.subList(0, count));
    }

    // ------------------------------------------------------------------------- hud

    private HubPanelView buildHudView(UUID playerId) {
        HudSnapshot snap = runtime.hudSnapshot(playerId);
        if (snap == null) {
            return HubPanelView.message(
                    ENTRY_HUD,
                    "HUD表示",
                    "所持金・ステータス表示のON/OFF切替",
                    "停止中",
                    HubPanelView.TONE_WARN,
                    "状態",
                    "HUD",
                    "HUD機能は現在無効またはメンテナンス中です。",
                    "");
        }
        List<HubPanelView.Metric> metrics = new ArrayList<>();
        metrics.add(
                new HubPanelView.Metric(
                        "所持金 HUD",
                        snap.moneyVisible() ? "ON" : "OFF",
                        snap.moneyVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        metrics.add(
                new HubPanelView.Metric(
                        "ステータス HUD",
                        snap.statsVisible() ? "ON" : "OFF",
                        snap.statsVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        if (snap.isOp()) {
            metrics.add(
                    new HubPanelView.Metric(
                            "TPS / MSPT HUD",
                            snap.perfVisible() ? "ON" : "OFF",
                            snap.perfVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        }

        List<HubPanelView.Row> rows = new ArrayList<>();
        rows.add(
                new HubPanelView.Row(
                        "所持金 HUD",
                        snap.moneyVisible() ? "ON (表示中)" : "OFF (非表示)",
                        "Companion 所持金オーバーレイとバニラサイドバーを切り替えます",
                        snap.moneyVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
        rows.add(
                new HubPanelView.Row(
                        "ATK / DEF / REG ステータス HUD",
                        snap.statsVisible() ? "ON (表示中)" : "OFF (非表示)",
                        "現在の攻撃力・防御力・回復表示を切り替えます",
                        snap.statsVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
        if (snap.isOp()) {
            rows.add(
                    new HubPanelView.Row(
                            "TPS / MSPT パフォーマンス HUD (OP限定)",
                            snap.perfVisible() ? "ON (表示中)" : "OFF (非表示)",
                            String.format(
                                    Locale.ROOT,
                                    "現在 TPS: %.2f / MSPT: %.2f ms",
                                    snap.tps(),
                                    snap.mspt()),
                            snap.perfVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
        }

        List<HubPanelView.Action> actions = new ArrayList<>();
        actions.add(
                new HubPanelView.Action(
                        ACTION_TOGGLE_MONEY,
                        "所持金 HUD: " + (snap.moneyVisible() ? "OFFにする" : "ONにする"),
                        HubPanelView.STYLE_PRIMARY,
                        true));
        actions.add(
                new HubPanelView.Action(
                        ACTION_TOGGLE_STATS,
                        "ステータス HUD: " + (snap.statsVisible() ? "OFFにする" : "ONにする"),
                        HubPanelView.STYLE_SECONDARY,
                        true));
        if (snap.isOp()) {
            actions.add(
                    new HubPanelView.Action(
                            ACTION_TOGGLE_PERF,
                            "TPS/MSPT HUD: " + (snap.perfVisible() ? "OFFにする" : "ONにする"),
                            HubPanelView.STYLE_SECONDARY,
                            true));
        }
        return new HubPanelView(
                ENTRY_HUD,
                "HUD表示",
                "所持金・ステータス表示のON/OFFを即切替",
                "表示設定",
                HubPanelView.TONE_INFO,
                metrics,
                List.of(new HubPanelView.Section("現在の HUD 状態", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private CompletableFuture<HubPanelView> actHud(UUID playerId, String actionId) {
        if (!runtime.hasPermission(playerId, PERMISSION_HUD)) {
            return CompletableFuture.completedFuture(deniedView(ENTRY_HUD));
        }
        if (ACTION_TOGGLE_MONEY.equals(actionId)) {
            boolean ok = runtime.toggleHud(playerId, "hud_money_toggle");
            return CompletableFuture.completedFuture(
                    buildHudView(playerId)
                            .withNotice(
                                    ok ? "所持金 HUD を切り替えました" : "HUD機能が利用できません",
                                    ok ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                    false));
        }
        if (ACTION_TOGGLE_STATS.equals(actionId)) {
            boolean ok = runtime.toggleHud(playerId, "hud_stats_toggle");
            return CompletableFuture.completedFuture(
                    buildHudView(playerId)
                            .withNotice(
                                    ok ? "ステータス HUD (ATK/DEF/REG) を切り替えました" : "HUD機能が利用できません",
                                    ok ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                    false));
        }
        if (ACTION_TOGGLE_PERF.equals(actionId)) {
            if (!runtime.isOp(playerId)) {
                return CompletableFuture.completedFuture(
                        buildHudView(playerId)
                                .withNotice("TPS/MSPT HUD の切替は OP 専用です", HubPanelView.TONE_DANGER, false));
            }
            boolean ok = runtime.toggleHud(playerId, "hud_perf_toggle");
            return CompletableFuture.completedFuture(
                    buildHudView(playerId)
                            .withNotice(
                                    ok ? "TPS/MSPT HUD を切り替えました" : "HUD機能が利用できません",
                                    ok ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                    false));
        }
        return CompletableFuture.completedFuture(
                buildHudView(playerId)
                        .withNotice("未対応の操作です: " + actionId, HubPanelView.TONE_WARN, false));
    }

    // ------------------------------------------------------------------------- coords_gui

    private HubPanelView buildCoordsView(UUID playerId) {
        CoordsSnapshot snap = runtime.coordsSnapshot(playerId);
        if (snap == null) {
            return HubPanelView.message(
                    ENTRY_COORDS,
                    "座標共有",
                    "現在座標の即時共有とTAB表示設定",
                    "停止中",
                    HubPanelView.TONE_WARN,
                    "状態",
                    "座標共有",
                    "座標機能は現在利用できません。",
                    "");
        }
        String modeLabel = visibilityLabel(snap.visibility());
        String coordsText =
                String.format(Locale.ROOT, "%.1f, %.1f, %.1f", snap.x(), snap.y(), snap.z());
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("ワールド", snap.worldName(), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("現在座標", coordsText, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("TAB 表示", modeLabel, visibilityTone(snap.visibility())));

        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "現在地",
                                snap.worldName() + " (" + coordsText + ")",
                                "「今すぐ座標共有」でチャットへ正確な座標を共有できます",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "TAB 可視性モード",
                                modeLabel,
                                "公開: 正確な座標 / だいたい: 100m単位 / 隠す: TAB非表示",
                                visibilityTone(snap.visibility())));

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_SHARE_NOW, "今すぐ座標共有", HubPanelView.STYLE_PRIMARY, snap.canShare()),
                        new HubPanelView.Action(
                                ACTION_VIS_PUBLIC,
                                "TAB: 公開",
                                snap.visibility() == CoordinateShareService.Visibility.PUBLIC
                                        ? HubPanelView.STYLE_PRIMARY
                                        : HubPanelView.STYLE_SECONDARY,
                                snap.canChangeVisibility()),
                        new HubPanelView.Action(
                                ACTION_VIS_APPROX,
                                "TAB: だいたい",
                                snap.visibility() == CoordinateShareService.Visibility.APPROXIMATE
                                        ? HubPanelView.STYLE_PRIMARY
                                        : HubPanelView.STYLE_SECONDARY,
                                snap.canChangeVisibility()),
                        new HubPanelView.Action(
                                ACTION_VIS_HIDDEN,
                                "TAB: 隠す",
                                snap.visibility() == CoordinateShareService.Visibility.HIDDEN
                                        ? HubPanelView.STYLE_PRIMARY
                                        : HubPanelView.STYLE_SECONDARY,
                                snap.canChangeVisibility()));
        return new HubPanelView(
                ENTRY_COORDS,
                "座標共有",
                "現在座標の即時共有とTAB表示モード切替",
                "TAB: " + modeLabel,
                visibilityTone(snap.visibility()),
                metrics,
                List.of(new HubPanelView.Section("座標とTAB表示", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private CompletableFuture<HubPanelView> actCoords(UUID playerId, String actionId) {
        if (ACTION_SHARE_NOW.equals(actionId)) {
            if (!runtime.hasPermission(playerId, PERMISSION_COORDS_SHARE)) {
                return CompletableFuture.completedFuture(deniedView(ENTRY_COORDS));
            }
            ActionOutcome outcome = runtime.shareCoordsNow(playerId);
            return CompletableFuture.completedFuture(
                    buildCoordsView(playerId)
                            .withNotice(
                                    outcome.message(),
                                    outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                    false));
        }
        CoordinateShareService.Visibility target =
                switch (actionId) {
                    case ACTION_VIS_PUBLIC -> CoordinateShareService.Visibility.PUBLIC;
                    case ACTION_VIS_APPROX -> CoordinateShareService.Visibility.APPROXIMATE;
                    case ACTION_VIS_HIDDEN -> CoordinateShareService.Visibility.HIDDEN;
                    default -> null;
                };
        if (target == null) {
            return CompletableFuture.completedFuture(
                    buildCoordsView(playerId)
                            .withNotice("未対応の操作です: " + actionId, HubPanelView.TONE_WARN, false));
        }
        if (!runtime.hasPermission(playerId, PERMISSION_COORDS_VISIBILITY)) {
            return CompletableFuture.completedFuture(
                    buildCoordsView(playerId)
                            .withNotice(
                                    "権限がありません (" + PERMISSION_COORDS_VISIBILITY + ")",
                                    HubPanelView.TONE_DANGER,
                                    false));
        }
        ActionOutcome outcome = runtime.setCoordsVisibility(playerId, target);
        return CompletableFuture.completedFuture(
                buildCoordsView(playerId)
                        .withNotice(
                                outcome.message(),
                                outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                false));
    }

    private static String visibilityLabel(CoordinateShareService.Visibility v) {
        return switch (v) {
            case PUBLIC -> "公開";
            case APPROXIMATE -> "だいたい";
            case HIDDEN -> "隠す";
            case PARTY -> "パーティ";
        };
    }

    private static String visibilityTone(CoordinateShareService.Visibility v) {
        return switch (v) {
            case PUBLIC -> HubPanelView.TONE_OK;
            case APPROXIMATE -> HubPanelView.TONE_INFO;
            case HIDDEN, PARTY -> HubPanelView.TONE_WARN;
        };
    }

    // ------------------------------------------------------------------------- difficulty

    private HubPanelView buildDifficultyView() {
        DifficultySnapshot snap = runtime.difficultySnapshot();
        if (snap == null || snap.state() == null || snap.scaling() == null) {
            return HubPanelView.message(
                    ENTRY_DIFFICULTY,
                    "稼働日・モブ強化",
                    "稼働日数とモブ倍率の段階表",
                    "停止中",
                    HubPanelView.TONE_WARN,
                    "状態",
                    "稼働日機能",
                    "現在稼働日サービスは利用できません。",
                    "");
        }
        ServerDayCore.State state = snap.state();
        MobDayCap scaling = snap.scaling();
        int day = Math.max(1, state.currentDay());
        long remMs = ServerDayCore.MS_PER_DAY - (state.cumulativeUptimeMs() % ServerDayCore.MS_PER_DAY);
        if (remMs == ServerDayCore.MS_PER_DAY) {
            remMs = 0L;
        }
        long remH = remMs / (60L * 60L * 1000L);
        long remM = (remMs / (60L * 1000L)) % 60L;
        boolean atCap = scaling.atCap(day);

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("現在稼働日", "Day " + day, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "HP / ATK 倍率",
                                formatMult(scaling.hpMultiplier(day)) + (atCap ? " (上限)" : ""),
                                atCap ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "ドロップ / XP 倍率",
                                formatMult(scaling.dropMultiplier(day)),
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("次日までの残り", remH + "h " + remM + "m", HubPanelView.TONE_INFO));

        List<HubPanelView.Row> summaryRows =
                List.of(
                        new HubPanelView.Row(
                                "現在倍率",
                                scaling.statusLine(day),
                                "サーバー停止中は経過しません（/time set の影響を受けません）",
                                atCap ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK),
                        new HubPanelView.Row(
                                "上限設定",
                                "Day " + scaling.capDay() + " で " + scaling.capLabel(),
                                "HP/攻撃 +" + scaling.hpPercentPerDay() + "%/日 / ドロップ・XP +" + scaling.dropPercentPerDay() + "%/日",
                                HubPanelView.TONE_INFO));

        Set<Integer> milestones = new LinkedHashSet<>();
        milestones.add(1);
        milestones.add(7);
        milestones.add(14);
        milestones.add(scaling.capDay());
        milestones.add(30);
        milestones.add(60);
        List<Integer> sortedDays = milestones.stream().sorted().toList();
        List<HubPanelView.Row> tableRows = new ArrayList<>();
        for (int stageDay : sortedDays) {
            boolean reached = day >= stageDay;
            boolean isCap = stageDay == scaling.capDay();
            String label = "Day " + stageDay + (isCap ? " (上限到達)" : "");
            String value =
                    "HP/ATK " + formatMult(scaling.hpMultiplier(stageDay)) + " / Drop " + formatMult(scaling.dropMultiplier(stageDay));
            String sub = reached ? "到達済み" : "未到達（あと " + (stageDay - day) + " 日）";
            tableRows.add(
                    new HubPanelView.Row(
                            label,
                            value,
                            sub,
                            reached ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
        }

        return new HubPanelView(
                ENTRY_DIFFICULTY,
                "稼働日・モブ強化",
                "現在稼働日とモブHP/ATK・ドロップ倍率",
                "Day " + day + (atCap ? " (上限)" : ""),
                atCap ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO,
                metrics,
                List.of(
                        new HubPanelView.Section("現在の倍率", summaryRows),
                        new HubPanelView.Section("稼働日段階表", tableRows)),
                List.of(
                        new HubPanelView.Action(
                                ACTION_REFRESH, "最新状態に更新", HubPanelView.STYLE_SECONDARY, true)),
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private CompletableFuture<HubPanelView> actDifficulty(String actionId) {
        if (ACTION_REFRESH.equals(actionId)) {
            return CompletableFuture.completedFuture(
                    buildDifficultyView().withNotice("稼働日情報を更新しました", HubPanelView.TONE_OK, false));
        }
        return CompletableFuture.completedFuture(
                buildDifficultyView()
                        .withNotice("未対応の操作です: " + actionId, HubPanelView.TONE_WARN, false));
    }

    private static String formatMult(double mult) {
        String formatted = String.format(Locale.ROOT, "%.2f", mult);
        if (formatted.endsWith("0")) {
            formatted = formatted.substring(0, formatted.length() - 1);
        }
        return "x" + formatted;
    }

    // ------------------------------------------------------------------------- op_core

    private CompletableFuture<HubPanelView> inspectOpCoreAsync(
            UUID playerId, String notice, String noticeTone, boolean refreshDashboard) {
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        try {
            runtime.runAsync(
                    () -> {
                        try {
                            ControlStatusSnapshot snap = runtime.controlStatusSnapshot(playerId);
                            runOnMainFuture(() -> buildOpCoreView(playerId, snap, notice, noticeTone, refreshDashboard))
                                    .whenComplete(
                                            (view, err) -> {
                                                if (err != null) {
                                                    future.complete(
                                                            errorView(
                                                                    ENTRY_OP_CORE,
                                                                    "OP管理パネルの構築に失敗しました",
                                                                    err.getMessage()));
                                                } else {
                                                    future.complete(view);
                                                }
                                            });
                        } catch (RuntimeException ex) {
                            future.complete(
                                    errorView(ENTRY_OP_CORE, "OP管理情報の取得に失敗しました", ex.getMessage()));
                        }
                    });
        } catch (RuntimeException ex) {
            future.complete(errorView(ENTRY_OP_CORE, "非同期取得を開始できませんでした", ex.getMessage()));
        }
        return future;
    }

    private CompletableFuture<HubPanelView> actOpCore(HubPanelRequest request) {
        UUID playerId = request.playerId();
        String action = request.actionId();
        boolean isAdmin = hasAdminPermission(playerId);
        boolean isDifficultyAdmin = hasDifficultyAdminPermission(playerId);
        if (!isAdmin && !isDifficultyAdmin) {
            return CompletableFuture.completedFuture(deniedView(ENTRY_OP_CORE));
        }

        if (ACTION_OP_CANCEL.equals(action)) {
            opPendingActions.remove(playerId);
            return inspectOpCoreAsync(playerId, "確認をキャンセルしました", HubPanelView.TONE_INFO, false);
        }
        if (ACTION_OP_SELFTEST.equals(action)) {
            if (!isAdmin) {
                return inspectOpCoreAsync(
                        playerId, "権限がありません (" + PERMISSION_ADMIN + ")", HubPanelView.TONE_DANGER, false);
            }
            opPendingActions.remove(playerId);
            String result = runtime.runSelftest();
            return inspectOpCoreAsync(playerId, result, HubPanelView.TONE_OK, false);
        }
        if (ACTION_OP_REQ_SETDAY.equals(action)) {
            if (!isDifficultyAdmin) {
                return inspectOpCoreAsync(
                        playerId,
                        "権限がありません (" + PERMISSION_DIFFICULTY_ADMIN + ")",
                        HubPanelView.TONE_DANGER,
                        false);
            }
            OptionalLong dayOpt = parsePositiveInt(request.input(), MAX_SETDAY);
            if (dayOpt.isEmpty()) {
                return inspectOpCoreAsync(
                        playerId,
                        "上の入力欄に稼働日数（1〜" + MAX_SETDAY + " の整数）を入力してください",
                        HubPanelView.TONE_WARN,
                        false);
            }
            opPendingActions.put(playerId, new OpPending(OpActionKind.SET_DAY, (int) dayOpt.getAsLong(), 0L));
            return inspectOpCoreAsync(
                    playerId,
                    "稼働日を Day " + dayOpt.getAsLong() + " に変更する準備ができました",
                    HubPanelView.TONE_INFO,
                    false);
        }
        if (ACTION_OP_CONFIRM_SETDAY.equals(action)) {
            if (!isDifficultyAdmin) {
                opPendingActions.remove(playerId);
                return inspectOpCoreAsync(
                        playerId,
                        "権限がありません (" + PERMISSION_DIFFICULTY_ADMIN + ")",
                        HubPanelView.TONE_DANGER,
                        false);
            }
            OpPending pending = opPendingActions.remove(playerId);
            if (pending == null || pending.kind() != OpActionKind.SET_DAY) {
                return inspectOpCoreAsync(
                        playerId, "確認状態が無効です。再度操作してください", HubPanelView.TONE_WARN, false);
            }
            DifficultySnapshot updated = runtime.setServerDay(pending.dayValue());
            if (updated == null || updated.state() == null) {
                return inspectOpCoreAsync(
                        playerId, "稼働日サービスが利用できません", HubPanelView.TONE_WARN, false);
            }
            return inspectOpCoreAsync(
                    playerId,
                    "稼働日を Day " + updated.state().currentDay() + " (+" + updated.state().difficultyPercent() + "%) に変更しました",
                    HubPanelView.TONE_OK,
                    true);
        }
        if (ACTION_OP_REQ_ASYNCREWARD.equals(action)) {
            if (!isAdmin) {
                return inspectOpCoreAsync(
                        playerId, "権限がありません (" + PERMISSION_ADMIN + ")", HubPanelView.TONE_DANGER, false);
            }
            if (!runtime.isEconomyActive()) {
                return inspectOpCoreAsync(playerId, JoinNotices.MAINTENANCE, HubPanelView.TONE_WARN, false);
            }
            long minor;
            if (!request.hasInput()) {
                minor = 100L;
            } else {
                OptionalLong parsed = parseMajorToMinor(request.input(), runtime.currencyScale(), MAX_TEST_REWARD_MINOR);
                if (parsed.isEmpty()) {
                    return inspectOpCoreAsync(
                            playerId,
                            "正しい正のテスト額を入力してください（空欄で 1 コイン）",
                            HubPanelView.TONE_WARN,
                            false);
                }
                minor = parsed.getAsLong();
            }
            opPendingActions.put(playerId, new OpPending(OpActionKind.ASYNC_REWARD, 0, minor));
            return inspectOpCoreAsync(
                    playerId,
                    "テスト報酬 +" + mailboxFormatter.formatCoins(minor) + " コインの付与確認へ進みます",
                    HubPanelView.TONE_INFO,
                    false);
        }
        if (ACTION_OP_CONFIRM_ASYNCREWARD.equals(action)) {
            if (!isAdmin) {
                opPendingActions.remove(playerId);
                return inspectOpCoreAsync(
                        playerId, "権限がありません (" + PERMISSION_ADMIN + ")", HubPanelView.TONE_DANGER, false);
            }
            OpPending pending = opPendingActions.remove(playerId);
            if (pending == null || pending.kind() != OpActionKind.ASYNC_REWARD) {
                return inspectOpCoreAsync(
                        playerId, "確認状態が無効です。再度操作してください", HubPanelView.TONE_WARN, false);
            }
            if (!runtime.isEconomyActive()) {
                return inspectOpCoreAsync(playerId, JoinNotices.MAINTENANCE, HubPanelView.TONE_WARN, false);
            }
            return runtime.grantAsyncTestReward(playerId, pending.minorValue())
                    .thenCompose(
                            outcome ->
                                    inspectOpCoreAsync(
                                            playerId,
                                            outcome.message(),
                                            outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                            outcome.ok()));
        }
        if (ACTION_OP_REQ_SMOKE_DAILY.equals(action)) {
            if (!isAdmin) {
                return inspectOpCoreAsync(
                        playerId, "権限がありません (" + PERMISSION_ADMIN + ")", HubPanelView.TONE_DANGER, false);
            }
            opPendingActions.put(playerId, new OpPending(OpActionKind.SMOKE_DAILY, 0, 0L));
            return inspectOpCoreAsync(
                    playerId, "デイリー課題テスト完了の確認へ進みます", HubPanelView.TONE_INFO, false);
        }
        if (ACTION_OP_CONFIRM_SMOKE_DAILY.equals(action)) {
            if (!isAdmin) {
                opPendingActions.remove(playerId);
                return inspectOpCoreAsync(
                        playerId, "権限がありません (" + PERMISSION_ADMIN + ")", HubPanelView.TONE_DANGER, false);
            }
            OpPending pending = opPendingActions.remove(playerId);
            if (pending == null || pending.kind() != OpActionKind.SMOKE_DAILY) {
                return inspectOpCoreAsync(
                        playerId, "確認状態が無効です。再度操作してください", HubPanelView.TONE_WARN, false);
            }
            ActionOutcome outcome = runtime.smokeCompleteDaily(playerId);
            return inspectOpCoreAsync(
                    playerId,
                    outcome.message(),
                    outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                    false);
        }
        return inspectOpCoreAsync(playerId, "未対応の操作です: " + action, HubPanelView.TONE_WARN, false);
    }

    private HubPanelView buildOpCoreView(
            UUID playerId,
            ControlStatusSnapshot snap,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        boolean isAdmin = hasAdminPermission(playerId);
        boolean isDifficultyAdmin = hasDifficultyAdminPermission(playerId);
        String depPrefix =
                snap.deploymentId() == null || snap.deploymentId().isBlank()
                        ? "unknown"
                        : snap.deploymentId().substring(0, Math.min(12, snap.deploymentId().length()));

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "ControlPlane",
                                snap.localState(),
                                snap.economyActive() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric(
                                "Epoch / Deploy", "e" + snap.epoch() + " / " + depPrefix, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("現在稼働日", "Day " + snap.currentDay(), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "保留 hold", snap.openHoldsCount() + " 件", HubPanelView.TONE_INFO));

        OpPending pending = opPendingActions.get(playerId);
        List<HubPanelView.Section> sections = new ArrayList<>();
        sections.add(
                new HubPanelView.Section(
                        "Core 稼働状態",
                        List.of(
                                new HubPanelView.Row(
                                        "ControlPlane / 経済状態",
                                        snap.localState() + " (economyActive=" + snap.economyActive() + ")",
                                        "deploymentId: " + depPrefix + " / epoch: " + snap.epoch(),
                                        snap.economyActive() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                                new HubPanelView.Row(
                                        "現在稼働日 / 保留 hold",
                                        "Day " + snap.currentDay() + " / hold " + snap.openHoldsCount() + " 件",
                                        "OP専用管理操作パネル",
                                        HubPanelView.TONE_INFO))));

        if (pending != null) {
            String confirmDesc =
                    switch (pending.kind()) {
                        case SET_DAY -> "稼働日を Day " + pending.dayValue() + " に強制変更";
                        case ASYNC_REWARD ->
                                "自分にテスト報酬 +" + mailboxFormatter.formatCoins(pending.minorValue()) + " コインを付与";
                        case SMOKE_DAILY -> "自分の本日のデイリー課題 3 件を即時完了にする";
                    };
            String confirmActionId =
                    switch (pending.kind()) {
                        case SET_DAY -> ACTION_OP_CONFIRM_SETDAY;
                        case ASYNC_REWARD -> ACTION_OP_CONFIRM_ASYNCREWARD;
                        case SMOKE_DAILY -> ACTION_OP_CONFIRM_SMOKE_DAILY;
                    };
            sections.add(
                    new HubPanelView.Section(
                            "【OP専用】2段階確認中",
                            List.of(
                                    new HubPanelView.Row(
                                            "実行予定の操作",
                                            confirmDesc,
                                            "実行ボタンを押すまで反映されません。",
                                            HubPanelView.TONE_DANGER))));
            return new HubPanelView(
                    ENTRY_OP_CORE,
                    "経済・稼働日・報酬管理",
                    "【OP専用】確認待ち",
                    "OP専用 / 確認中",
                    HubPanelView.TONE_WARN,
                    metrics,
                    sections,
                    List.of(
                            new HubPanelView.Action(
                                    confirmActionId, "実行を確定", HubPanelView.STYLE_DANGER, true),
                            new HubPanelView.Action(
                                    ACTION_OP_CANCEL, "確認取消", HubPanelView.STYLE_SECONDARY, true)),
                    notice,
                    noticeTone,
                    refreshDashboard,
                    null);
        }

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_OP_SELFTEST, "selftest 実行", HubPanelView.STYLE_SECONDARY, isAdmin),
                        new HubPanelView.Action(
                                ACTION_OP_REQ_SETDAY,
                                "稼働日変更(要確認)",
                                HubPanelView.STYLE_PRIMARY,
                                isDifficultyAdmin),
                        new HubPanelView.Action(
                                ACTION_OP_REQ_ASYNCREWARD,
                                "テスト報酬(要確認)",
                                HubPanelView.STYLE_PRIMARY,
                                isAdmin && snap.economyActive()),
                        new HubPanelView.Action(
                                ACTION_OP_REQ_SMOKE_DAILY,
                                "デイリー完了(要確認)",
                                HubPanelView.STYLE_DANGER,
                                isAdmin && snap.economyActive()));

        return new HubPanelView(
                ENTRY_OP_CORE,
                "経済・稼働日・報酬管理",
                "【OP専用】Core稼働状態・稼働日・テスト操作",
                "OP専用 / " + snap.localState(),
                snap.economyActive() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                metrics,
                sections,
                actions,
                notice,
                noticeTone,
                refreshDashboard,
                new HubPanelView.Input(
                        "稼働日数(例: 14) または テスト額(例: 100)",
                        "",
                        HubPanelView.Input.MODE_TEXT,
                        32));
    }

    // ------------------------------------------------------------------------- op_hud_perf

    private HubPanelView buildOpPerfView(UUID playerId) {
        HudSnapshot snap = runtime.hudSnapshot(playerId);
        if (snap == null) {
            return HubPanelView.message(
                    ENTRY_OP_HUD_PERF,
                    "TPS/MSPT HUD管理",
                    "【OP専用】パフォーマンスHUD切替",
                    "OP専用 / 停止中",
                    HubPanelView.TONE_WARN,
                    "状態",
                    "HUD",
                    "Companion HUD Publisher が無効です。",
                    "");
        }
        String tpsStr = String.format(Locale.ROOT, "%.2f", snap.tps());
        String msptStr = String.format(Locale.ROOT, "%.2f ms", snap.mspt());
        String tpsTone = snap.tps() >= 18.0 ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
        return new HubPanelView(
                ENTRY_OP_HUD_PERF,
                "TPS/MSPT HUD管理",
                "【OP専用】サーバー TPS/MSPT 現在値と HUD 切替",
                "OP専用 / " + (snap.perfVisible() ? "ON" : "OFF"),
                snap.perfVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                List.of(
                        new HubPanelView.Metric("TPS (1m)", tpsStr, tpsTone),
                        new HubPanelView.Metric("MSPT", msptStr, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "パフォーマンス HUD",
                                snap.perfVisible() ? "ON" : "OFF",
                                snap.perfVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric("権限", "OP専用", HubPanelView.TONE_DANGER)),
                List.of(
                        new HubPanelView.Section(
                                "【OP専用】パフォーマンス計測",
                                List.of(
                                        new HubPanelView.Row(
                                                "サーバー負荷",
                                                "TPS " + tpsStr + " / MSPT " + msptStr,
                                                "Companion 上の OP 専用パフォーマンス表示を切り替えられます。",
                                                tpsTone)))),
                List.of(
                        new HubPanelView.Action(
                                ACTION_TOGGLE_PERF,
                                snap.perfVisible()
                                        ? "パフォーマンス HUD を OFF にする"
                                        : "パフォーマンス HUD を ON にする",
                                HubPanelView.STYLE_PRIMARY,
                                true)),
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private CompletableFuture<HubPanelView> actOpPerf(UUID playerId, String actionId) {
        if (!runtime.isOp(playerId)) {
            return CompletableFuture.completedFuture(deniedView(ENTRY_OP_HUD_PERF));
        }
        if (!ACTION_TOGGLE_PERF.equals(actionId)) {
            return CompletableFuture.completedFuture(
                    buildOpPerfView(playerId)
                            .withNotice("未対応の操作です: " + actionId, HubPanelView.TONE_WARN, false));
        }
        boolean ok = runtime.toggleHud(playerId, "hud_perf_toggle");
        return CompletableFuture.completedFuture(
                buildOpPerfView(playerId)
                        .withNotice(
                                ok ? "TPS/MSPT パフォーマンス HUD を切り替えました" : "HUD機能が利用できません",
                                ok ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                false));
    }

    // ------------------------------------------------------------------------- mailbox/packs builders & helpers

    private HubPanelView applyMailboxOutcomeNotice(
            HubPanelView view,
            ClaimBatchOutcome outcome,
            int remaining,
            String fixedNotice,
            String fixedNoticeTone,
            boolean refreshDashboard) {
        Notice notice =
                outcome != null
                        ? claimNotice(outcome, remaining)
                        : new Notice(fixedNotice, fixedNoticeTone);
        boolean shouldRefresh = refreshDashboard || outcome != null;
        if (!notice.text().isEmpty() || shouldRefresh) {
            return view.withNotice(notice.text(), notice.tone(), shouldRefresh);
        }
        return view;
    }

    private Notice claimNotice(ClaimBatchOutcome outcome, int remaining) {
        if (outcome.claimed() > 0 && outcome.inventoryFull()) {
            return new Notice(
                    outcome.claimed()
                            + " 件受け取りましたが、カバンがいっぱいのため残り "
                            + remaining
                            + " 件は保留されました",
                    HubPanelView.TONE_WARN);
        }
        if (outcome.claimed() > 0 && !outcome.stopReason().isEmpty()) {
            return new Notice(
                    outcome.claimed() + " 件受け取り後に中断しました: " + outcome.stopReason(),
                    HubPanelView.TONE_WARN);
        }
        if (outcome.claimed() > 0) {
            if (remaining <= 0) {
                return new Notice(outcome.claimed() + " 件の郵便を受け取りました", HubPanelView.TONE_OK);
            }
            return new Notice(
                    outcome.claimed() + " 件受け取りました（残り " + remaining + " 件）",
                    HubPanelView.TONE_OK);
        }
        if (outcome.inventoryFull()) {
            return new Notice(
                    "カバンがいっぱいです。空きを作ってから再度受け取ってください。", HubPanelView.TONE_WARN);
        }
        if (!outcome.stopReason().isEmpty()) {
            return new Notice(outcome.stopReason(), HubPanelView.TONE_WARN);
        }
        return new Notice(MailboxFormatter.CLAIM_EMPTY, HubPanelView.TONE_INFO);
    }

    private HubPanelView buildMailboxView(
            String entryId, List<EntitlementService.MailboxEntry> available) {
        int pending = available.size();
        MailboxFormatter.Summary summary = mailboxFormatter.summarize(available);
        String statusBadge = pending > 0 ? "未受取 " + pending + "件" : "未受取なし";
        String statusTone = pending > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "未受取件数",
                                pending + " 件",
                                pending > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "コイン合計",
                                mailboxFormatter.formatCoins(summary.coinTotalMinor()) + " コイン",
                                summary.coinTotalMinor() > 0
                                        ? HubPanelView.TONE_INFO
                                        : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "アイテム件数",
                                summary.itemCount() + " 件",
                                summary.itemCount() > 0
                                        ? HubPanelView.TONE_INFO
                                        : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "受取状態",
                                pending > 0 ? "受取可能" : "受取済み",
                                pending > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));

        List<HubPanelView.Row> rows = new ArrayList<>();
        if (pending == 0) {
            rows.add(
                    new HubPanelView.Row(
                            "状態",
                            MailboxFormatter.EMPTY,
                            "新しい報酬が届くとここに表示されます。",
                            HubPanelView.TONE_OK));
        } else {
            int limit =
                    pending > HubPanelView.MAX_ROWS_PER_SECTION
                            ? HubPanelView.MAX_ROWS_PER_SECTION - 1
                            : pending;
            for (int i = 0; i < limit; i++) {
                String description = mailboxFormatter.describe(available.get(i));
                rows.add(
                        new HubPanelView.Row(
                                (i + 1) + ". " + description, "未受取", "", HubPanelView.TONE_INFO));
            }
            if (pending > limit) {
                rows.add(
                        new HubPanelView.Row(
                                "ほか " + (pending - limit) + " 件",
                                "省略表示",
                                "「すべて受け取る」でまとめて受け取れます。",
                                HubPanelView.TONE_INFO));
            }
        }

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_CLAIM_ALL,
                                "すべて受け取る",
                                HubPanelView.STYLE_PRIMARY,
                                pending > 0));

        return new HubPanelView(
                entryId,
                mailboxTitle(entryId),
                mailboxSubtitle(entryId),
                statusBadge,
                statusTone,
                metrics,
                List.of(new HubPanelView.Section("未受取一覧", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private HubPanelView maintenanceMailboxView(String entryId) {
        List<HubPanelView.Metric> metrics =
                List.of(new HubPanelView.Metric("受取状態", "メンテナンス中", HubPanelView.TONE_WARN));
        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "案内",
                                JoinNotices.MAINTENANCE,
                                "経済機能の再開後に受け取れます。",
                                HubPanelView.TONE_WARN));
        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_CLAIM_ALL, "すべて受け取る", HubPanelView.STYLE_PRIMARY, false));
        return new HubPanelView(
                entryId,
                mailboxTitle(entryId),
                mailboxSubtitle(entryId),
                "メンテナンス中",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("状態", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private HubPanelView mailboxErrorView(String entryId, String detail) {
        return new HubPanelView(
                entryId,
                mailboxTitle(entryId),
                mailboxSubtitle(entryId),
                "取得エラー",
                HubPanelView.TONE_DANGER,
                List.of(new HubPanelView.Metric("受取状態", "取得失敗", HubPanelView.TONE_DANGER)),
                List.of(
                        new HubPanelView.Section(
                                "エラー",
                                List.of(
                                        new HubPanelView.Row(
                                                "郵便受け",
                                                "一覧を取得できませんでした",
                                                detail == null || detail.isBlank()
                                                        ? "少し待ってから再度お試しください。"
                                                        : detail,
                                                HubPanelView.TONE_DANGER)))),
                List.of(
                        new HubPanelView.Action(
                                ACTION_CLAIM_ALL, "すべて受け取る", HubPanelView.STYLE_PRIMARY, false)),
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private HubPanelView buildPacksView(UUID playerId, boolean localPlayer, boolean economyActive) {
        List<PackEntry> registered = runtime.registeredPacks();
        int total = registered.size();
        int sentCount = 0;
        int deliverableCount = 0;
        List<HubPanelView.Row> rows = new ArrayList<>();

        for (PackEntry entry : registered) {
            Optional<String> delivery = PackUrls.resolveDeliveryUrl(entry, localPlayer);
            boolean deliverable = delivery.isPresent();
            boolean current = deliverable && runtime.isPackCurrent(playerId, entry, localPlayer);
            if (deliverable) {
                deliverableCount++;
                if (current) {
                    sentCount++;
                }
            }
            String reqText = entry.required() ? "必須" : "任意";
            String deliveryStatus = !deliverable ? "配信対象外" : (current ? "送信済み" : "未送信");
            String shaHex = entry.sha1Hex();
            String shaPrefix =
                    shaHex.isEmpty()
                            ? "未設定"
                            : shaHex.substring(0, Math.min(8, shaHex.length()));
            String scopeText = describeUrlScope(entry, deliverable);
            String displayLabel =
                    (entry.label().isBlank() ? entry.key() : entry.label())
                            + " ("
                            + entry.key()
                            + ")";
            String subtext =
                    "SHA-1: "
                            + shaPrefix
                            + " / 配信範囲: "
                            + scopeText
                            + (entry.purpose().isBlank() ? "" : " / " + entry.purpose());
            String rowTone =
                    !deliverable
                            ? HubPanelView.TONE_WARN
                            : (current ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO);
            rows.add(new HubPanelView.Row(displayLabel, reqText + " / " + deliveryStatus, subtext, rowTone));
        }

        if (rows.isEmpty()) {
            rows.add(
                    new HubPanelView.Row(
                            "状態",
                            "登録されたリソースパックはありません。",
                            "パック提供プラグインが起動するとここに一覧表示されます。",
                            HubPanelView.TONE_WARN));
        }

        String statusBadge;
        String statusTone;
        if (total == 0) {
            statusBadge = "登録なし";
            statusTone = HubPanelView.TONE_WARN;
        } else if (deliverableCount > 0 && sentCount == deliverableCount) {
            statusBadge = "送信済み (" + total + "件)";
            statusTone = HubPanelView.TONE_OK;
        } else {
            statusBadge = total + "件登録";
            statusTone = HubPanelView.TONE_INFO;
        }

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "登録パック数",
                                total + " 件",
                                total == 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "送信済み",
                                sentCount + " / " + total + " 件",
                                deliverableCount > 0 && sentCount == deliverableCount
                                        ? HubPanelView.TONE_OK
                                        : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "接続種別",
                                localPlayer ? "LAN / ローカル" : "外部ネットワーク",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "稼働状態",
                                economyActive ? "通常稼働" : "メンテナンス中（利用可）",
                                economyActive ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_REAPPLY, "リソースパック再送信", HubPanelView.STYLE_PRIMARY, total > 0));

        return new HubPanelView(
                ENTRY_PACKS,
                "リソースパック",
                "サーバー用パックの登録状況と再送信",
                statusBadge,
                statusTone,
                metrics,
                List.of(new HubPanelView.Section("登録パック一覧", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private static String describeUrlScope(PackEntry entry, boolean deliverable) {
        if (!deliverable) {
            return "配信なし（LAN専用）";
        }
        if (!entry.publicUrl().isBlank() && !PackUrls.isLanOrLoopbackUrl(entry.publicUrl())) {
            return "公開URL";
        }
        return "LAN限定URL";
    }

    private <T> CompletableFuture<T> runOnMainFuture(Supplier<T> supplier) {
        if (runtime.isPrimaryThread()) {
            try {
                return CompletableFuture.completedFuture(supplier.get());
            } catch (RuntimeException ex) {
                return CompletableFuture.failedFuture(ex);
            }
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            runtime.runOnMain(
                    () -> {
                        try {
                            future.complete(supplier.get());
                        } catch (RuntimeException ex) {
                            future.completeExceptionally(ex);
                        }
                    });
        } catch (RuntimeException ex) {
            future.completeExceptionally(ex);
        }
        return future;
    }

    private HubPanelView gateView(UUID playerId, String entryId, PlayerState state) {
        if (state == null || state.access() == Access.OFFLINE) {
            return offlineView(entryId);
        }
        if (state.access() == Access.DENIED || !hasEntryAccess(playerId, entryId)) {
            return deniedView(entryId);
        }
        return null;
    }

    private boolean hasEntryAccess(UUID playerId, String entryId) {
        return switch (entryId) {
            case ENTRY_MAILBOX, ENTRY_CLAIM, ENTRY_PACKS ->
                    runtime.hasPermission(playerId, PERMISSION_COMMAND);
            case ENTRY_PAY -> runtime.hasPermission(playerId, PERMISSION_PAY);
            case ENTRY_HUD -> runtime.hasPermission(playerId, PERMISSION_HUD);
            case ENTRY_COORDS -> runtime.hasPermission(playerId, PERMISSION_COORDS_SHARE);
            case ENTRY_DIFFICULTY -> runtime.hasPermission(playerId, PERMISSION_DIFFICULTY_VIEW);
            case ENTRY_OP_CORE -> hasAdminPermission(playerId) || hasDifficultyAdminPermission(playerId);
            case ENTRY_OP_HUD_PERF -> runtime.isOp(playerId);
            default -> false;
        };
    }

    private boolean hasAdminPermission(UUID playerId) {
        return runtime.isOp(playerId) || runtime.hasPermission(playerId, PERMISSION_ADMIN);
    }

    private boolean hasDifficultyAdminPermission(UUID playerId) {
        return runtime.isOp(playerId) || runtime.hasPermission(playerId, PERMISSION_DIFFICULTY_ADMIN);
    }

    private HubPanelView offlineView(String entryId) {
        return HubPanelView.message(
                entryId,
                titleFor(entryId),
                subtitleFor(entryId),
                "オフライン",
                HubPanelView.TONE_WARN,
                "状態",
                "プレイヤー",
                "オフラインのため表示できません",
                "オンライン時に再度開いてください。");
    }

    private HubPanelView deniedView(String entryId) {
        String permLabel = requiredPermissionLabel(entryId);
        return HubPanelView.message(
                entryId,
                titleFor(entryId),
                subtitleFor(entryId),
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス制限",
                "権限",
                "不足 (" + permLabel + ")",
                "この項目を表示する権限がありません。");
    }

    private static String requiredPermissionLabel(String entryId) {
        return switch (entryId) {
            case ENTRY_PAY -> PERMISSION_PAY;
            case ENTRY_HUD -> PERMISSION_HUD;
            case ENTRY_COORDS -> PERMISSION_COORDS_SHARE;
            case ENTRY_DIFFICULTY -> PERMISSION_DIFFICULTY_VIEW;
            case ENTRY_OP_CORE -> PERMISSION_ADMIN + " / " + PERMISSION_DIFFICULTY_ADMIN;
            case ENTRY_OP_HUD_PERF -> "OP限定";
            default -> PERMISSION_COMMAND;
        };
    }

    private static HubPanelView unsupportedEntryView(String entryId) {
        return HubPanelView.message(
                entryId,
                "未対応のパネル",
                "",
                "未対応",
                HubPanelView.TONE_WARN,
                "エラー",
                "項目",
                entryId,
                "未対応のパネル項目です。");
    }

    private static HubPanelView errorView(String entryId, String headline, String detail) {
        return HubPanelView.message(
                entryId,
                titleFor(entryId),
                subtitleFor(entryId),
                "エラー",
                HubPanelView.TONE_DANGER,
                "エラー",
                headline,
                detail == null || detail.isBlank() ? "再試行してください。" : detail,
                "");
    }

    private static String titleFor(String entryId) {
        return switch (entryId) {
            case ENTRY_PACKS -> "リソースパック";
            case ENTRY_CLAIM -> "郵便受け取り";
            case ENTRY_MAILBOX -> "郵便受け";
            case ENTRY_PAY -> "送金";
            case ENTRY_HUD -> "HUD表示";
            case ENTRY_COORDS -> "座標共有";
            case ENTRY_DIFFICULTY -> "稼働日・モブ強化";
            case ENTRY_OP_CORE -> "経済・稼働日・報酬管理";
            case ENTRY_OP_HUD_PERF -> "TPS/MSPT HUD管理";
            default -> "FuguCore";
        };
    }

    private static String subtitleFor(String entryId) {
        return switch (entryId) {
            case ENTRY_PACKS -> "サーバー用パックの登録状況と再送信";
            case ENTRY_CLAIM, ENTRY_MAILBOX -> mailboxSubtitle(entryId);
            case ENTRY_PAY -> "他プレイヤーへコイン送金";
            case ENTRY_HUD -> "所持金・ステータス表示のON/OFF切替";
            case ENTRY_COORDS -> "現在座標の即時共有とTAB表示設定";
            case ENTRY_DIFFICULTY -> "稼働日数とモブHP/ATK・ドロップ倍率";
            case ENTRY_OP_CORE -> "【OP専用】Core稼働状態・稼働日・テスト操作";
            case ENTRY_OP_HUD_PERF -> "【OP専用】パフォーマンスHUD切替";
            default -> "";
        };
    }

    private static String mailboxTitle(String entryId) {
        return ENTRY_CLAIM.equals(entryId) ? "郵便受け取り" : "郵便受け";
    }

    private static String mailboxSubtitle(String entryId) {
        return ENTRY_CLAIM.equals(entryId)
                ? "未受取アイテム・報酬の一括受取"
                : "報酬アイテム・コインの受取箱";
    }

    private static OptionalLong parsePositiveInt(String raw, int max) {
        if (raw == null) {
            return OptionalLong.empty();
        }
        String trimmed = raw.replace('\u3000', ' ').trim();
        if (trimmed.isEmpty()) {
            return OptionalLong.empty();
        }
        try {
            long val = Long.parseLong(trimmed);
            if (val < 1L || val > max) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(val);
        } catch (NumberFormatException ex) {
            return OptionalLong.empty();
        }
    }

    private static OptionalLong parseMajorToMinor(String raw, int scale, long maxMinor) {
        if (raw == null) {
            return OptionalLong.empty();
        }
        String cleaned = raw.replace('\u3000', ' ').trim().replace(",", "");
        if (cleaned.isEmpty()) {
            return OptionalLong.empty();
        }
        try {
            BigDecimal major = new BigDecimal(cleaned);
            if (major.signum() <= 0) {
                return OptionalLong.empty();
            }
            long minor = VaultAmountConverter.toMinorExact(major, scale);
            if (minor <= 0L || minor > maxMinor) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(minor);
        } catch (RuntimeException ex) {
            return OptionalLong.empty();
        }
    }

    private static long saturatingAdd(long a, long b) {
        if (b > 0L && Long.MAX_VALUE - a < b) {
            return Long.MAX_VALUE;
        }
        return a + b;
    }

    private static final class PluginRuntime implements Runtime {
        private final FuguCorePlugin plugin;

        private PluginRuntime(FuguCorePlugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public boolean isPrimaryThread() {
            return Bukkit.isPrimaryThread();
        }

        @Override
        public void runOnMain(Runnable task) {
            if (Bukkit.isPrimaryThread()) {
                task.run();
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, task);
        }

        @Override
        public void runAsync(Runnable task) {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task);
        }

        @Override
        public PlayerState inspectPlayer(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return new PlayerState(Access.OFFLINE, false);
            }
            InetSocketAddress socket = player.getAddress();
            boolean local = PackUrls.isLocalPlayerAddress(socket == null ? null : socket.getAddress());
            return new PlayerState(Access.ALLOWED, local);
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission(permission);
        }

        @Override
        public boolean isOp(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.isOp();
        }

        @Override
        public boolean isInRaidWorld(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null
                    && player.isOnline()
                    && PayService.isRaidWorldName(player.getWorld().getName());
        }

        @Override
        public int currencyScale() {
            return plugin.currencyScale();
        }

        @Override
        public boolean isEconomyActive() {
            return plugin.isEconomyActive();
        }

        @Override
        public EntitlementService entitlementService() {
            return plugin.entitlementService();
        }

        @Override
        public ControlContext controlContext() {
            return plugin.controlContext();
        }

        @Override
        public ClaimBatchOutcome claimAll(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return new ClaimBatchOutcome(0, List.of(), false, false, "オフラインのため受け取れません。");
            }
            if (!player.hasPermission(PERMISSION_COMMAND)) {
                return new ClaimBatchOutcome(0, List.of(), false, false, "権限がありません。");
            }
            if (!plugin.isEconomyActive()) {
                return new ClaimBatchOutcome(0, List.of(), false, false, JoinNotices.MAINTENANCE);
            }
            return plugin.claimAllFromPanel(player);
        }

        @Override
        public List<PackEntry> registeredPacks() {
            CoreResourcePackCoordinator coordinator = plugin.packCoordinator();
            return coordinator == null ? List.of() : coordinator.registered();
        }

        @Override
        public boolean isPackCurrent(UUID playerId, PackEntry entry, boolean localPlayer) {
            CoreResourcePackCoordinator coordinator = plugin.packCoordinator();
            return coordinator != null && coordinator.isCurrent(playerId, entry, localPlayer);
        }

        @Override
        public void reapplyPacks(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            CoreResourcePackCoordinator coordinator = plugin.packCoordinator();
            if (player != null && player.isOnline() && coordinator != null) {
                coordinator.applyTo(player);
            }
        }

        @Override
        public PayService payService() {
            return plugin.payService();
        }

        @Override
        public HudSnapshot hudSnapshot(UUID playerId) {
            CompanionHudPublisher hud = plugin.companionHudPublisher();
            if (hud == null) {
                return null;
            }
            Player player = Bukkit.getPlayer(playerId);
            boolean isOp = player != null && player.isOp();
            return new HudSnapshot(
                    hud.isMoneyVisible(playerId),
                    hud.isStatsVisible(playerId),
                    hud.isPerfVisible(playerId),
                    isOp,
                    isOp ? hud.currentTps() : -1.0d,
                    isOp ? hud.currentMspt() : -1.0d);
        }

        @Override
        public boolean toggleHud(UUID playerId, String noticeType) {
            CompanionHudPublisher hud = plugin.companionHudPublisher();
            Player player = Bukkit.getPlayer(playerId);
            if (hud == null || player == null || !player.isOnline()) {
                return false;
            }
            hud.sendHudToggle(player, noticeType);
            return true;
        }

        @Override
        public CoordsSnapshot coordsSnapshot(UUID playerId) {
            CoordinateShareBridge bridge = plugin.coordinateShareBridge();
            Player player = Bukkit.getPlayer(playerId);
            if (bridge == null || player == null || !player.isOnline()) {
                return null;
            }
            CoordinateShareService.ServerCoordinates coords = bridge.currentCoordinates(player);
            return new CoordsSnapshot(
                    coords.worldName(),
                    coords.x(),
                    coords.y(),
                    coords.z(),
                    bridge.visibilityOf(playerId),
                    player.hasPermission(PERMISSION_COORDS_SHARE),
                    player.hasPermission(PERMISSION_COORDS_VISIBILITY));
        }

        @Override
        public ActionOutcome shareCoordsNow(UUID playerId) {
            CoordinateShareBridge bridge = plugin.coordinateShareBridge();
            Player player = Bukkit.getPlayer(playerId);
            if (bridge == null || player == null || !player.isOnline()) {
                return new ActionOutcome(false, "座標機能は利用できません。");
            }
            CoordinateShareBridge.PanelShareResult res = bridge.shareFromPanel(player);
            return new ActionOutcome(res.shared(), res.message());
        }

        @Override
        public ActionOutcome setCoordsVisibility(
                UUID playerId, CoordinateShareService.Visibility visibility) {
            CoordinateShareBridge bridge = plugin.coordinateShareBridge();
            Player player = Bukkit.getPlayer(playerId);
            if (bridge == null || player == null || !player.isOnline()) {
                return new ActionOutcome(false, "座標機能は利用できません。");
            }
            boolean ok = bridge.setVisibility(player, visibility);
            return new ActionOutcome(
                    ok,
                    ok
                            ? "TAB座標表示を「" + visibilityLabel(visibility) + "」に変更しました"
                            : "TAB座標表示を変更できませんでした");
        }

        @Override
        public DifficultySnapshot difficultySnapshot() {
            ServerDayService service = plugin.serverDayService();
            MobDayCap cap = plugin.mobDayCap();
            if (service == null || cap == null) {
                return null;
            }
            return new DifficultySnapshot(service.snapshot(), cap);
        }

        @Override
        public DifficultySnapshot setServerDay(int day) {
            ServerDayService service = plugin.serverDayService();
            MobDayCap cap = plugin.mobDayCap();
            if (service == null || cap == null) {
                return null;
            }
            return new DifficultySnapshot(service.setDay(day), cap);
        }

        @Override
        public ControlStatusSnapshot controlStatusSnapshot(UUID playerId) {
            var core = plugin.core();
            ControlContext ctx = plugin.controlContext();
            String localState = "UNINITIALIZED";
            if (core != null) {
                ControlPlaneService.StatusResult status = core.controlPlane().status();
                localState = status.localState().name();
            }
            String depId = ctx == null ? "none" : ctx.deploymentId().value();
            long epoch = ctx == null ? 0L : ctx.controlEpoch();
            ServerDayService dayService = plugin.serverDayService();
            int day = dayService == null ? 1 : dayService.cachedOrLoad().currentDay();
            int openHolds = 0;
            if (core != null && ctx != null && plugin.isEconomyActive()) {
                openHolds = core.currency().listOpenHolds(new PlayerId(playerId.toString()), ctx).size();
            }
            return new ControlStatusSnapshot(
                    localState, depId, epoch, plugin.isEconomyActive(), day, openHolds);
        }

        @Override
        public String runSelftest() {
            Path world = plugin.getServer().getWorldContainer().toPath().resolve("world");
            boolean modern = PlayerdataPaths.isModernLayout(world);
            return "selftest modernLayout="
                    + modern
                    + " playersDir="
                    + world.resolve("players");
        }

        @Override
        public CompletableFuture<ActionOutcome> grantAsyncTestReward(UUID playerId, long minor) {
            var core = plugin.core();
            ControlContext ctx = plugin.controlContext();
            if (core == null || ctx == null || !plugin.isEconomyActive()) {
                return CompletableFuture.completedFuture(
                        new ActionOutcome(false, JoinNotices.MAINTENANCE));
            }
            CurrencyId curId = plugin.currencyId();
            IdempotencyKey key =
                    new IdempotencyKey("op-panel-reward-" + playerId + "-" + System.currentTimeMillis());
            CurrencyService.PostingRequest req =
                    new CurrencyService.PostingRequest(
                            key,
                            new PlayerId(playerId.toString()),
                            new AccountId("unused:sink"),
                            Money.ofMinor(curId, minor),
                            ctx,
                            "op_panel_asyncreward");
            try {
                return core.currency()
                        .postSourceRewardAsync(req)
                        .handle(
                            (result, err) -> {
                                if (err != null) {
                                    return new ActionOutcome(false, "テスト報酬失敗: " + err.getMessage());
                                }
                                if (result == null || result.errorCode() != FuguErrorCode.OK) {
                                    return new ActionOutcome(
                                            false,
                                            "テスト報酬失敗: "
                                                    + (result == null ? "null" : result.errorCode().name()));
                                }
                                return new ActionOutcome(
                                        true,
                                        "テスト報酬 +"
                                                + plugin.mailboxFormatter().formatCoins(minor)
                                                + " コインを付与しました");
                            });
            } catch (RuntimeException ex) {
                return CompletableFuture.completedFuture(
                        new ActionOutcome(false, "テスト報酬失敗: " + ex.getMessage()));
            }
        }

        @Override
        public ActionOutcome smokeCompleteDaily(UUID playerId) {
            DailyChallengeService daily = plugin.dailyChallengeService();
            if (daily == null) {
                return new ActionOutcome(false, "デイリー課題サービスが無効です。");
            }
            daily.smokeComplete(new PlayerId(playerId.toString()), DailyChallengeService.ClaimTarget.ALL);
            return new ActionOutcome(true, "本日のデイリー課題 3 件を完了状態にしました。");
        }
    }
}
