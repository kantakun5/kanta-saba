package dev.fugu.rpg;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.rpg.catchup.CatchUpBonus;
import dev.fugu.rpg.catchup.CatchUpMath;
import dev.fugu.rpg.catchup.CatchUpSettings;
import dev.fugu.rpg.catchup.CatchUpTexts;
import dev.fugu.rpg.hunt.HuntService;
import java.util.ArrayList;
import java.util.Comparator;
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
 * Inline Companion {@code /menu} panel provider for {@code progress} and {@code op_rpg} (OP専用).
 */
public final class RpgHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "progress";
    public static final String ENTRY_OP_RPG = "op_rpg";
    public static final String PERMISSION = "fugu.progress.view";
    public static final String PERM_RUNES = "fugu.runes.use";
    public static final String PERM_PROGRESS_GRANT = "fugu.progress.grant";
    public static final String PERM_HUNT_ADMIN = "fugu.hunt.admin";

    static final int MAX_PLAYERS_SHOWN = 12;
    private static final int MAX_TRACKED_PLAYERS = 2048;

    enum Access {
        ALLOWED,
        DENIED,
        OFFLINE
    }

    enum PendingOp {
        NONE,
        XP_GRANT,
        XP_SET,
        HUNT_ARENA,
        HUNT_STOP
    }

    record OnlinePlayerSummary(UUID playerId, String name, long lifetimeXp, int availableSp) {}

    record HuntOpSummary(boolean active, boolean enabled, String statusLine, boolean hasArena) {}

    record PendingAction(PendingOp op, UUID targetPlayerId, String targetPlayerName, long amount) {}

    record XpWriteResult(boolean ok, long currentXp) {}

    static final class OpState {
        UUID targetPlayerId;
        List<UUID> lastPlayerIds = List.of();
        PendingOp pending = PendingOp.NONE;
        PendingAction pendingAction;

        void clearPending() {
            this.pending = PendingOp.NONE;
            this.pendingAction = null;
        }

        void setPending(PendingAction action) {
            this.pending = action.op();
            this.pendingAction = action;
        }
    }

    interface RuntimePort {
        boolean isEnabled();

        boolean isPrimaryThread();

        void scheduleSync(Runnable task);

        boolean isOnline(UUID playerId);

        Access checkAccess(UUID playerId, String permission);

        boolean hasPermission(UUID playerId, String permission);

        void openRunes(UUID playerId);

        List<OnlinePlayerSummary> onlinePlayers();

        HuntOpSummary huntSummary();

        long grantXp(UUID targetId, long amount);

        long setXp(UUID targetId, long amount);

        default boolean canGrantXp() {
            return true;
        }

        default boolean canSetXp() {
            return true;
        }

        default XpWriteResult tryGrantXp(UUID targetId, long amount) {
            return new XpWriteResult(true, grantXp(targetId, amount));
        }

        default XpWriteResult trySetXp(UUID targetId, long amount) {
            return new XpWriteResult(true, setXp(targetId, amount));
        }

        String setHuntArenaHere(UUID actorId);

        String stopHunt();
    }

    private final LifetimeXpStore xpStore;
    private final SkillPointService skillPoints;
    private final AttackTreeService attackTree;
    private final CatchUpBonus catchUp;
    private final Set<String> supported;
    private final boolean showRunesButton;
    private final RuntimePort runtime;
    private final ConcurrentHashMap<UUID, OpState> opStates = new ConcurrentHashMap<>();

    public RpgHubPanelProvider(
            LifetimeXpStore xpStore,
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            CatchUpBonus catchUp) {
        this(xpStore, skillPoints, attackTree, catchUp, RpgHubPanelProvider::bukkitAccess);
    }

    RpgHubPanelProvider(
            LifetimeXpStore xpStore,
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            CatchUpBonus catchUp,
            Function<UUID, Access> accessCheck) {
        this.xpStore = Objects.requireNonNull(xpStore, "xpStore");
        this.skillPoints = Objects.requireNonNull(skillPoints, "skillPoints");
        this.attackTree = Objects.requireNonNull(attackTree, "attackTree");
        this.catchUp = Objects.requireNonNull(catchUp, "catchUp");
        this.supported = Set.of(ENTRY_ID);
        this.showRunesButton = false;
        this.runtime = new LegacyPort(accessCheck);
    }

    public RpgHubPanelProvider(
            JavaPlugin plugin,
            LifetimeXpStore xpStore,
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            CatchUpBonus catchUp,
            RunesGui runesGui,
            HuntService huntService) {
        this(
                xpStore,
                skillPoints,
                attackTree,
                catchUp,
                Set.of(ENTRY_ID, ENTRY_OP_RPG),
                runesGui != null,
                new BukkitRuntimePort(
                        plugin, xpStore, skillPoints, attackTree, catchUp, runesGui, huntService));
    }

    RpgHubPanelProvider(
            LifetimeXpStore xpStore,
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            CatchUpBonus catchUp,
            boolean showRunesButton,
            RuntimePort runtime) {
        this(
                xpStore,
                skillPoints,
                attackTree,
                catchUp,
                Set.of(ENTRY_ID, ENTRY_OP_RPG),
                showRunesButton,
                runtime);
    }

    private RpgHubPanelProvider(
            LifetimeXpStore xpStore,
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            CatchUpBonus catchUp,
            Set<String> supported,
            boolean showRunesButton,
            RuntimePort runtime) {
        this.xpStore = Objects.requireNonNull(xpStore, "xpStore");
        this.skillPoints = Objects.requireNonNull(skillPoints, "skillPoints");
        this.attackTree = Objects.requireNonNull(attackTree, "attackTree");
        this.catchUp = Objects.requireNonNull(catchUp, "catchUp");
        this.supported = supported;
        this.showRunesButton = showRunesButton;
        this.runtime = Objects.requireNonNull(runtime, "runtime");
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
            opStates.remove(playerId);
        }
    }

    public void clearAll() {
        opStates.clear();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            clearPlayer(event.getPlayer().getUniqueId());
        }
    }

    private void runOnMain(
            CompletableFuture<HubPanelView> future, String entryId, Runnable task) {
        try {
            if (!runtime.isEnabled()) {
                future.complete(stoppedView(entryId));
                return;
            }
            Runnable guarded =
                    () -> {
                        try {
                            task.run();
                        } catch (Throwable t) {
                            future.complete(errorView(entryId));
                        }
                    };
            if (runtime.isPrimaryThread()) {
                guarded.run();
                return;
            }
            runtime.scheduleSync(guarded);
        } catch (Throwable t) {
            future.complete(stoppedView(entryId));
        }
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        String entryId = request.entryId();
        if (!supported.contains(entryId)) {
            return HubPanelView.message(
                    entryId,
                    "成長進捗",
                    "",
                    "未対応",
                    HubPanelView.TONE_WARN,
                    "エラー",
                    "項目",
                    entryId,
                    "未対応のパネル項目です");
        }
        if (ENTRY_OP_RPG.equals(entryId)) {
            if (!runtime.isOnline(request.playerId())) {
                return offlineView(entryId);
            }
            boolean hasGrant = runtime.hasPermission(request.playerId(), PERM_PROGRESS_GRANT);
            boolean hasHuntAdmin = runtime.hasPermission(request.playerId(), PERM_HUNT_ADMIN);
            if (!hasGrant && !hasHuntAdmin) {
                clearPlayer(request.playerId());
                return permissionDeniedView(entryId, PERM_PROGRESS_GRANT + " / " + PERM_HUNT_ADMIN);
            }
            return handleOpRpg(request, isAction, hasGrant, hasHuntAdmin);
        }
        Access access = runtime.checkAccess(request.playerId(), PERMISSION);
        if (access == Access.DENIED) {
            return permissionDeniedView(entryId, PERMISSION);
        }
        if (access == Access.OFFLINE) {
            return offlineView(entryId);
        }
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (isAction && request.hasAction()) {
            if ("open_runes".equals(request.actionId()) && showRunesButton) {
                if (!runtime.hasPermission(request.playerId(), PERM_RUNES)) {
                    notice = "攻撃ルーンGUIを利用する権限がありません (" + PERM_RUNES + ")";
                    noticeTone = HubPanelView.TONE_DANGER;
                } else {
                    runtime.openRunes(request.playerId());
                    notice = "攻撃ルーンGUIを開きました";
                    noticeTone = HubPanelView.TONE_OK;
                }
            } else {
                notice = "不明な操作です";
                noticeTone = HubPanelView.TONE_WARN;
            }
        }
        return buildView(
                request.playerId(),
                request.playerName(),
                runtime.huntSummary(),
                showRunesButton,
                notice,
                noticeTone);
    }

    private HubPanelView handleOpRpg(
            HubPanelRequest request, boolean isAction, boolean hasGrant, boolean hasHuntAdmin) {
        UUID actorId = request.playerId();
        if (opStates.size() >= MAX_TRACKED_PLAYERS && !opStates.containsKey(actorId)) {
            opStates.clear();
        }
        OpState state = opStates.computeIfAbsent(actorId, id -> new OpState());
        List<OnlinePlayerSummary> players = runtime.onlinePlayers();
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        String preserveInput = "";

        if (isAction && request.hasAction()) {
            String actionId = request.actionId();
            if ("cancel_confirm".equals(actionId)) {
                state.clearPending();
                notice = "確認をキャンセルしました";
            } else if (actionId.startsWith("select_player_")) {
                if (!hasGrant) {
                    return permissionDeniedView(ENTRY_OP_RPG, PERM_PROGRESS_GRANT);
                }
                state.clearPending();
                Integer idx = parseTrailingIndex(actionId, "select_player_", MAX_PLAYERS_SHOWN);
                if (idx != null && idx < state.lastPlayerIds.size()) {
                    state.targetPlayerId = state.lastPlayerIds.get(idx);
                    String name =
                            players.stream()
                                    .filter(p -> p.playerId().equals(state.targetPlayerId))
                                    .map(OnlinePlayerSummary::name)
                                    .findFirst()
                                    .orElse("プレイヤー");
                    notice = "対象プレイヤーを選択しました: " + name;
                    noticeTone = HubPanelView.TONE_OK;
                } else {
                    notice = "対象のプレイヤーが見つかりません";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            } else if ("req_xp_grant".equals(actionId)) {
                if (!hasGrant) {
                    return permissionDeniedView(ENTRY_OP_RPG, PERM_PROGRESS_GRANT);
                }
                Long amount = parsePositiveLong(request.input());
                OnlinePlayerSummary target = resolveTargetSummary(state, players, actorId);
                if (!runtime.canGrantXp()) {
                    state.clearPending();
                    notice = "現在RPGデータの保護モード中のため生涯XPを付与できません";
                    noticeTone = HubPanelView.TONE_DANGER;
                } else if (target == null) {
                    state.clearPending();
                    notice = "対象プレイヤーが見つかりません";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (amount == null || amount <= 0L) {
                    state.clearPending();
                    preserveInput = request.input();
                    notice = "正の整数（例: 1000）を入力してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    state.setPending(
                            new PendingAction(
                                    PendingOp.XP_GRANT, target.playerId(), target.name(), amount));
                    preserveInput = Long.toString(amount);
                    notice =
                            "【確認】"
                                    + target.name()
                                    + " へ +"
                                    + amount
                                    + " XP を付与します。確定ボタンをもう一度押してください";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            } else if ("confirm_xp_grant".equals(actionId)) {
                if (!hasGrant) {
                    return permissionDeniedView(ENTRY_OP_RPG, PERM_PROGRESS_GRANT);
                }
                PendingAction pending = state.pendingAction;
                state.clearPending();
                if (pending == null
                        || pending.op() != PendingOp.XP_GRANT
                        || pending.targetPlayerId() == null
                        || pending.amount() <= 0L) {
                    notice = "先に『XP付与』から有効な数値で確認状態にしてください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (players.stream()
                        .noneMatch(p -> p.playerId().equals(pending.targetPlayerId()))) {
                    notice = "対象プレイヤーがオフラインになりました: " + pending.targetPlayerName();
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    XpWriteResult res =
                            runtime.tryGrantXp(pending.targetPlayerId(), pending.amount());
                    players = runtime.onlinePlayers();
                    if (!res.ok()) {
                        notice =
                                "RPGデータの保存に失敗したため生涯XPの付与を中止しました（保護モードまたは書込エラー）";
                        noticeTone = HubPanelView.TONE_DANGER;
                    } else {
                        notice =
                                pending.targetPlayerName()
                                        + " に生涯XPを +"
                                        + pending.amount()
                                        + " 付与しました（合計 "
                                        + res.currentXp()
                                        + " XP）";
                        noticeTone = HubPanelView.TONE_OK;
                    }
                }
            } else if ("req_xp_set".equals(actionId)) {
                if (!hasGrant) {
                    return permissionDeniedView(ENTRY_OP_RPG, PERM_PROGRESS_GRANT);
                }
                Long amount = parseNonNegativeLong(request.input());
                OnlinePlayerSummary target = resolveTargetSummary(state, players, actorId);
                if (!runtime.canSetXp()) {
                    state.clearPending();
                    notice = "現在RPGデータの保護モード中のため生涯XPを設定できません";
                    noticeTone = HubPanelView.TONE_DANGER;
                } else if (target == null) {
                    state.clearPending();
                    notice = "対象プレイヤーが見つかりません";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (amount == null || amount < 0L) {
                    state.clearPending();
                    preserveInput = request.input();
                    notice = "0以上の整数（例: 1000）を入力してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    state.setPending(
                            new PendingAction(
                                    PendingOp.XP_SET, target.playerId(), target.name(), amount));
                    preserveInput = Long.toString(amount);
                    notice =
                            "【確認】"
                                    + target.name()
                                    + " の生涯XPを "
                                    + amount
                                    + " に上書き設定します。確定ボタンをもう一度押してください";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            } else if ("confirm_xp_set".equals(actionId)) {
                if (!hasGrant) {
                    return permissionDeniedView(ENTRY_OP_RPG, PERM_PROGRESS_GRANT);
                }
                PendingAction pending = state.pendingAction;
                state.clearPending();
                if (pending == null
                        || pending.op() != PendingOp.XP_SET
                        || pending.targetPlayerId() == null
                        || pending.amount() < 0L) {
                    notice = "先に『XP設定』から有効な数値で確認状態にしてください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (players.stream()
                        .noneMatch(p -> p.playerId().equals(pending.targetPlayerId()))) {
                    notice = "対象プレイヤーがオフラインになりました: " + pending.targetPlayerName();
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    XpWriteResult res =
                            runtime.trySetXp(pending.targetPlayerId(), pending.amount());
                    players = runtime.onlinePlayers();
                    if (!res.ok()) {
                        notice =
                                "RPGデータの保存に失敗したため生涯XPの設定を中止しました（保護モードまたは書込エラー）";
                        noticeTone = HubPanelView.TONE_DANGER;
                    } else {
                        notice =
                                pending.targetPlayerName()
                                        + " の生涯XPを "
                                        + res.currentXp()
                                        + " XP に設定しました";
                        noticeTone = HubPanelView.TONE_OK;
                    }
                }
            } else if ("req_hunt_arena".equals(actionId)) {
                if (!hasHuntAdmin) {
                    return permissionDeniedView(ENTRY_OP_RPG, PERM_HUNT_ADMIN);
                }
                state.setPending(new PendingAction(PendingOp.HUNT_ARENA, null, "", 0L));
                notice = "【確認】現在位置をハントアリーナに設定します。確定ボタンをもう一度押してください";
                noticeTone = HubPanelView.TONE_WARN;
            } else if ("confirm_hunt_arena".equals(actionId)) {
                if (!hasHuntAdmin) {
                    return permissionDeniedView(ENTRY_OP_RPG, PERM_HUNT_ADMIN);
                }
                PendingAction pending = state.pendingAction;
                state.clearPending();
                if (pending == null || pending.op() != PendingOp.HUNT_ARENA) {
                    notice = "先に『アリーナ設定』を押して確認状態にしてください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    notice = stripSection(runtime.setHuntArenaHere(actorId));
                    noticeTone = HubPanelView.TONE_OK;
                }
            } else if ("req_hunt_stop".equals(actionId)) {
                if (!hasHuntAdmin) {
                    return permissionDeniedView(ENTRY_OP_RPG, PERM_HUNT_ADMIN);
                }
                state.setPending(new PendingAction(PendingOp.HUNT_STOP, null, "", 0L));
                notice = "【確認】進行中のハントを強制終了します。確定ボタンをもう一度押してください";
                noticeTone = HubPanelView.TONE_WARN;
            } else if ("confirm_hunt_stop".equals(actionId)) {
                if (!hasHuntAdmin) {
                    return permissionDeniedView(ENTRY_OP_RPG, PERM_HUNT_ADMIN);
                }
                PendingAction pending = state.pendingAction;
                state.clearPending();
                if (pending == null || pending.op() != PendingOp.HUNT_STOP) {
                    notice = "先に『ハント強制終了』を押して確認状態にしてください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    notice = stripSection(runtime.stopHunt());
                    noticeTone = HubPanelView.TONE_OK;
                }
            } else if ("refresh".equals(actionId)) {
                state.clearPending();
                notice = "最新の状態を更新しました";
            } else {
                state.clearPending();
                notice = "不明な操作です";
                noticeTone = HubPanelView.TONE_WARN;
            }
        }

        List<UUID> shownIds = new ArrayList<>();
        for (int i = 0; i < Math.min(MAX_PLAYERS_SHOWN, players.size()); i++) {
            shownIds.add(players.get(i).playerId());
        }
        state.lastPlayerIds = List.copyOf(shownIds);
        OnlinePlayerSummary selectedSummary = resolveTargetSummary(state, players, actorId);
        UUID selectedId = selectedSummary == null ? null : selectedSummary.playerId();

        return buildOpRpgView(
                request.playerName(),
                hasGrant,
                hasHuntAdmin,
                players,
                selectedId,
                runtime.huntSummary(),
                state.pending,
                state.pendingAction,
                preserveInput,
                notice,
                noticeTone);
    }

    private static OnlinePlayerSummary resolveTargetSummary(
            OpState state, List<OnlinePlayerSummary> players, UUID fallbackActor) {
        if (players == null || players.isEmpty()) {
            return null;
        }
        if (state.targetPlayerId != null) {
            for (OnlinePlayerSummary p : players) {
                if (p.playerId().equals(state.targetPlayerId)) {
                    return p;
                }
            }
        }
        OnlinePlayerSummary chosen =
                players.stream()
                        .filter(p -> p.playerId().equals(fallbackActor))
                        .findFirst()
                        .orElse(players.get(0));
        state.targetPlayerId = chosen.playerId();
        return chosen;
    }

    static HubPanelView buildOpRpgView(
            String actorName,
            boolean hasGrant,
            boolean hasHuntAdmin,
            List<OnlinePlayerSummary> players,
            UUID selectedPlayerId,
            HuntOpSummary hunt,
            PendingOp pending,
            String inputValue,
            String notice,
            String noticeTone) {
        return buildOpRpgView(
                actorName,
                hasGrant,
                hasHuntAdmin,
                players,
                selectedPlayerId,
                hunt,
                pending,
                null,
                inputValue,
                notice,
                noticeTone);
    }

    static HubPanelView buildOpRpgView(
            String actorName,
            boolean hasGrant,
            boolean hasHuntAdmin,
            List<OnlinePlayerSummary> players,
            UUID selectedPlayerId,
            HuntOpSummary hunt,
            PendingOp pending,
            PendingAction pendingAction,
            String inputValue,
            String notice,
            String noticeTone) {
        List<OnlinePlayerSummary> list = players == null ? List.of() : players;
        OnlinePlayerSummary selected =
                list.stream()
                        .filter(p -> p.playerId().equals(selectedPlayerId))
                        .findFirst()
                        .orElse(null);
        HuntOpSummary safeHunt =
                hunt == null ? new HuntOpSummary(false, false, "情報なし", false) : hunt;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "選択対象",
                                selected == null ? "なし" : selected.name(),
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "対象累計XP",
                                selected == null
                                        ? "-"
                                        : String.format(Locale.ROOT, "%,d XP", selected.lifetimeXp()),
                                HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "ハント状態",
                                safeHunt.active() ? "進行中" : (safeHunt.enabled() ? "待機中" : "無効"),
                                safeHunt.active() ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "アリーナ設定",
                                safeHunt.hasArena() ? "設定済み" : "未設定",
                                safeHunt.hasArena() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));

        List<HubPanelView.Row> playerRows = new ArrayList<>();
        if (pending != PendingOp.NONE) {
            String pendingTitle = "確認待ち操作: " + pending.name();
            if (pendingAction != null && pendingAction.op() == pending) {
                pendingTitle =
                        switch (pending) {
                            case XP_GRANT ->
                                    "確認待ち: "
                                            + pendingAction.targetPlayerName()
                                            + " へ +"
                                            + pendingAction.amount()
                                            + " XP";
                            case XP_SET ->
                                    "確認待ち: "
                                            + pendingAction.targetPlayerName()
                                            + " の生涯XP="
                                            + pendingAction.amount();
                            case HUNT_ARENA -> "確認待ち: ハントアリーナ設定";
                            case HUNT_STOP -> "確認待ち: ハント強制終了";
                            case NONE -> pendingTitle;
                        };
            }
            playerRows.add(
                    new HubPanelView.Row(
                            pendingTitle,
                            "クリックでキャンセル",
                            "誤操作防止の2段階確認中です",
                            HubPanelView.TONE_WARN,
                            "cancel_confirm"));
        }
        if (list.isEmpty()) {
            playerRows.add(
                    new HubPanelView.Row("オンラインなし", "0人", "対象プレイヤーがいません", HubPanelView.TONE_WARN));
        } else {
            int limit = Math.min(MAX_PLAYERS_SHOWN, list.size());
            for (int i = 0; i < limit; i++) {
                OnlinePlayerSummary p = list.get(i);
                boolean sel = p.playerId().equals(selectedPlayerId);
                playerRows.add(
                        new HubPanelView.Row(
                                (sel ? "▶ " : "") + p.name(),
                                String.format(
                                        Locale.ROOT,
                                        "%,d XP (残SP %d)",
                                        p.lifetimeXp(),
                                        p.availableSp()),
                                "クリックでXP変更対象に選択",
                                sel ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                                hasGrant ? "select_player_" + i : ""));
            }
        }

        List<HubPanelView.Row> huntRows =
                List.of(
                        new HubPanelView.Row(
                                "ハント詳細",
                                safeHunt.active() ? "戦闘中" : "待機",
                                stripSection(safeHunt.statusLine()),
                                safeHunt.active() ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO));

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                pending == PendingOp.XP_GRANT ? "confirm_xp_grant" : "req_xp_grant",
                                pending == PendingOp.XP_GRANT ? "確定: XP付与" : "XP付与",
                                pending == PendingOp.XP_GRANT
                                        ? HubPanelView.STYLE_DANGER
                                        : HubPanelView.STYLE_PRIMARY,
                                hasGrant && selected != null),
                        new HubPanelView.Action(
                                pending == PendingOp.XP_SET ? "confirm_xp_set" : "req_xp_set",
                                pending == PendingOp.XP_SET ? "確定: XP設定" : "XP設定",
                                pending == PendingOp.XP_SET
                                        ? HubPanelView.STYLE_DANGER
                                        : HubPanelView.STYLE_SECONDARY,
                                hasGrant && selected != null),
                        new HubPanelView.Action(
                                pending == PendingOp.HUNT_ARENA
                                        ? "confirm_hunt_arena"
                                        : "req_hunt_arena",
                                pending == PendingOp.HUNT_ARENA ? "確定: アリーナ設定" : "アリーナ設定",
                                pending == PendingOp.HUNT_ARENA
                                        ? HubPanelView.STYLE_DANGER
                                        : HubPanelView.STYLE_SECONDARY,
                                hasHuntAdmin),
                        new HubPanelView.Action(
                                pending == PendingOp.HUNT_STOP
                                        ? "confirm_hunt_stop"
                                        : "req_hunt_stop",
                                pending == PendingOp.HUNT_STOP ? "確定: ハント停止" : "ハント強制終了",
                                HubPanelView.STYLE_DANGER,
                                hasHuntAdmin && safeHunt.active()),
                        new HubPanelView.Action("refresh", "更新", HubPanelView.STYLE_SECONDARY, true));

        HubPanelView.Input input =
                new HubPanelView.Input("XP数値（例: 1000）", inputValue, HubPanelView.Input.MODE_NUMBER, 12);

        return new HubPanelView(
                ENTRY_OP_RPG,
                "【OP専用】RPG生涯XP・ハント管理",
                (actorName == null || actorName.isBlank() ? "" : actorName + " ・ ") + "OP専用管理パネル",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(
                        new HubPanelView.Section("オンラインプレイヤー（クリックで選択）", playerRows),
                        new HubPanelView.Section("協力ハント状態", huntRows)),
                actions,
                notice,
                noticeTone,
                false,
                input);
    }

    private HubPanelView buildView(
            UUID playerId,
            String playerName,
            HuntOpSummary huntSummary,
            boolean includeRunesAction,
            String notice,
            String noticeTone) {
        long lifetimeXp = xpStore.get(playerId);
        int earnedSp = skillPoints.totalSpEarned(playerId);
        int spentSp = attackTree.spentSp(playerId);
        int availableSp = skillPoints.availableSp(playerId, spentSp);
        Set<String> unlocked = attackTree.unlocked(playerId);
        double baseMultiplier = AttackTreeService.damageMultiplierFor(unlocked);

        CatchUpBonus.Snapshot snap = catchUp.snapshot(playerId);
        CatchUpSettings settings = catchUp.settings();
        String catchUpPct = CatchUpTexts.formatPercent(snap.fraction);
        boolean hasCatchUpBonus = snap.enabled && snap.fraction > 0d && !"0".equals(catchUpPct);

        String catchUpKpiValue;
        String catchUpKpiTone;
        if (!snap.enabled) {
            catchUpKpiValue = "無効";
            catchUpKpiTone = HubPanelView.TONE_INFO;
        } else if (hasCatchUpBonus) {
            catchUpKpiValue =
                    String.format(Locale.ROOT, "x%.2f (+%s%%)", 1.0d + snap.fraction, catchUpPct);
            catchUpKpiTone = snap.active ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
        } else {
            catchUpKpiValue = "x1.00 (なし)";
            catchUpKpiTone = HubPanelView.TONE_INFO;
        }

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "累計XP",
                                String.format(Locale.ROOT, "%,d XP", lifetimeXp),
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "所持SP",
                                availableSp + " SP",
                                availableSp > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "習得ノード",
                                unlocked.size() + " / " + AttackTreeService.NODES.size(),
                                unlocked.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK),
                        new HubPanelView.Metric("キャッチアップ倍率", catchUpKpiValue, catchUpKpiTone));

        List<HubPanelView.Row> xpRows =
                List.of(
                        new HubPanelView.Row(
                                "生涯XP",
                                String.format(Locale.ROOT, "%,d XP", lifetimeXp),
                                "サーバー参加以降の累積獲得XP",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "SP獲得状況",
                                "累計 " + earnedSp + " SP (使用 " + spentSp + " / 残り " + availableSp + ")",
                                "生涯XPの到達しきい値に応じてSPを獲得します",
                                availableSp > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "通常攻撃倍率",
                                String.format(Locale.ROOT, "x%.2f", baseMultiplier),
                                "習得済みノードの常時適用倍率（条件付きボーナス別）",
                                baseMultiplier > 1.0d ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));

        List<HubPanelView.Row> treeRows = new ArrayList<>();
        treeRows.add(
                new HubPanelView.Row(
                        "攻撃ツリー進捗",
                        unlocked.size() + " / " + AttackTreeService.NODES.size() + " 習得",
                        "未使用SP: " + availableSp + " SP（/runes で解放）",
                        unlocked.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK));
        for (AttackTreeService.Node node : AttackTreeService.NODES) {
            boolean isUnlocked = unlocked.contains(node.id());
            boolean reqMet = node.requires() == null || unlocked.contains(node.requires());
            boolean canUnlock = !isUnlocked && reqMet && availableSp >= node.costSp();
            String value =
                    isUnlocked
                            ? "習得済み"
                            : (canUnlock
                                    ? "解放可能 (" + node.costSp() + " SP)"
                                    : "未習得 (" + node.costSp() + " SP)");
            String subtext =
                    node.effect()
                            + (node.requires() == null ? "" : " ・ 前提: " + node.requires());
            String tone =
                    isUnlocked
                            ? HubPanelView.TONE_OK
                            : (canUnlock ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO);
            treeRows.add(new HubPanelView.Row(node.id() + " " + node.name(), value, subtext, tone));
        }

        List<HubPanelView.Row> catchUpRows = new ArrayList<>();
        catchUpRows.add(
                new HubPanelView.Row(
                        "補正状況",
                        CatchUpTexts.status(snap.enabled, snap.progressXp, snap.expectedXp, snap.fraction),
                        "上限 +" + settings.maxBonusPercent() + "% ・ 猶予 " + settings.graceDays() + "日",
                        !snap.enabled
                                ? HubPanelView.TONE_WARN
                                : (hasCatchUpBonus ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO)));
        catchUpRows.add(
                new HubPanelView.Row(
                        "稼働判定",
                        snap.active ? "アクティブ" : "待機中 (AFK)",
                        snap.active ? "移動・戦闘を検知して補正が有効です" : CatchUpTexts.AFK,
                        snap.active ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        if (CatchUpTexts.showMobDamage(snap.enabled, snap.fraction, settings.mobDamageReduction())) {
            String cutPct = CatchUpTexts.formatPercent(CatchUpMath.mobDamageReduction(snap.fraction));
            catchUpRows.add(
                    new HubPanelView.Row(
                            "被ダメージ軽減",
                            "-" + cutPct + "%",
                            "キャッチアップ適用中はモブからの被ダメを軽減",
                            HubPanelView.TONE_OK));
        }
        catchUpRows.add(
                new HubPanelView.Row(
                        "進捗 / 目安",
                        String.format(Locale.ROOT, "%,d / %,d XP", snap.progressXp, snap.expectedXp),
                        "1サーバー日あたり目安 +" + settings.xpPerServerDay() + " XP",
                        HubPanelView.TONE_INFO));

        List<HubPanelView.Section> sections = new ArrayList<>(4);
        sections.add(new HubPanelView.Section("XP進捗", xpRows));
        sections.add(new HubPanelView.Section("SP・攻撃ツリー状況", treeRows));
        sections.add(new HubPanelView.Section("キャッチアップボーナス詳細", catchUpRows));
        if (huntSummary != null && huntSummary.statusLine() != null && !huntSummary.statusLine().isBlank()) {
            String huntState =
                    huntSummary.active() ? "進行中" : (huntSummary.enabled() ? "待機中" : "無効");
            String huntTone =
                    huntSummary.active()
                            ? HubPanelView.TONE_WARN
                            : (huntSummary.enabled() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO);
            sections.add(
                    new HubPanelView.Section(
                            "協力ハント状況",
                            List.of(
                                    new HubPanelView.Row(
                                            "ハント状態",
                                            huntState,
                                            stripSection(huntSummary.statusLine()),
                                            huntTone),
                                    new HubPanelView.Row(
                                            "アリーナ",
                                            huntSummary.hasArena() ? "設定済み" : "未設定",
                                            "/hunt で参加・開始・報酬受取ができます",
                                            huntSummary.hasArena()
                                                    ? HubPanelView.TONE_OK
                                                    : HubPanelView.TONE_INFO))));
        }

        List<HubPanelView.Action> actions =
                includeRunesAction
                        ? List.of(
                                new HubPanelView.Action(
                                        "open_runes",
                                        "攻撃ルーンGUIを開く",
                                        HubPanelView.STYLE_PRIMARY,
                                        true))
                        : List.of();

        String subtitle =
                playerName == null || playerName.isBlank()
                        ? "RPG成長ステータス"
                        : playerName + " のRPG成長ステータス";
        String badge = availableSp > 0 ? "SP未使用あり" : (hasCatchUpBonus ? "追いつき適用中" : "確認完了");
        String badgeTone =
                availableSp > 0 || hasCatchUpBonus ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO;

        return new HubPanelView(
                ENTRY_ID,
                "成長進捗",
                subtitle,
                badge,
                badgeTone,
                metrics,
                sections,
                actions,
                notice,
                noticeTone,
                false);
    }

    private static Integer parseTrailingIndex(String actionId, String prefix, int maxExclusive) {
        if (actionId == null || !actionId.startsWith(prefix)) {
            return null;
        }
        try {
            int idx = Integer.parseInt(actionId.substring(prefix.length()));
            return (idx >= 0 && idx < maxExclusive) ? idx : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Long parsePositiveLong(String raw) {
        Long v = parseNonNegativeLong(raw);
        return (v != null && v > 0L) ? v : null;
    }

    private static Long parseNonNegativeLong(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long v = Long.parseLong(raw.trim());
            return v >= 0L ? v : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String stripSection(String raw) {
        return raw == null ? "" : raw.replaceAll("§[0-9A-FK-ORa-fk-or]", "");
    }

    private static Access bukkitAccess(UUID playerId) {
        if (Bukkit.getServer() == null) {
            return Access.OFFLINE;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return Access.OFFLINE;
        }
        return player.hasPermission(PERMISSION) ? Access.ALLOWED : Access.DENIED;
    }

    private static HubPanelView permissionDeniedView(String entryId, String perm) {
        return HubPanelView.message(
                entryId,
                ENTRY_OP_RPG.equals(entryId) ? "【OP専用】RPG生涯XP・ハント管理" : "成長進捗",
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
                ENTRY_OP_RPG.equals(entryId) ? "【OP専用】RPG生涯XP・ハント管理" : "成長進捗",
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
                ENTRY_OP_RPG.equals(entryId) ? "【OP専用】RPG生涯XP・ハント管理" : "成長進捗",
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "状態",
                "プラグイン",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static HubPanelView errorView(String entryId) {
        return HubPanelView.message(
                entryId,
                ENTRY_OP_RPG.equals(entryId) ? "【OP専用】RPG生涯XP・ハント管理" : "成長進捗",
                "",
                "取得エラー",
                HubPanelView.TONE_DANGER,
                "エラー",
                "状態",
                "取得失敗",
                "少し待ってから再読み込みしてください");
    }

    private static final class BukkitRuntimePort implements RuntimePort {
        private final JavaPlugin plugin;
        private final LifetimeXpStore xpStore;
        private final SkillPointService skillPoints;
        private final AttackTreeService attackTree;
        private final CatchUpBonus catchUp;
        private final RunesGui runesGui;
        private final HuntService hunt;

        private BukkitRuntimePort(
                JavaPlugin plugin,
                LifetimeXpStore xpStore,
                SkillPointService skillPoints,
                AttackTreeService attackTree,
                CatchUpBonus catchUp,
                RunesGui runesGui,
                HuntService hunt) {
            this.plugin = Objects.requireNonNull(plugin, "plugin");
            this.xpStore = xpStore;
            this.skillPoints = skillPoints;
            this.attackTree = attackTree;
            this.catchUp = catchUp;
            this.runesGui = runesGui;
            this.hunt = hunt;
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
        public boolean isOnline(UUID playerId) {
            if (Bukkit.getServer() == null) {
                return false;
            }
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline();
        }

        @Override
        public Access checkAccess(UUID playerId, String permission) {
            if (Bukkit.getServer() == null) {
                return Access.OFFLINE;
            }
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return Access.OFFLINE;
            }
            return player.hasPermission(permission) ? Access.ALLOWED : Access.DENIED;
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            if (Bukkit.getServer() == null) {
                return false;
            }
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission(permission);
        }

        @Override
        public void openRunes(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null
                    && player.isOnline()
                    && player.hasPermission(PERM_RUNES)
                    && runesGui != null) {
                runesGui.open(player);
            }
        }

        @Override
        public List<OnlinePlayerSummary> onlinePlayers() {
            List<OnlinePlayerSummary> out = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                UUID id = p.getUniqueId();
                long xp = xpStore.get(id);
                int spent = attackTree.spentSp(id);
                int avail = skillPoints.availableSp(id, spent);
                out.add(new OnlinePlayerSummary(id, p.getName(), xp, avail));
            }
            out.sort(Comparator.comparing(OnlinePlayerSummary::name, String.CASE_INSENSITIVE_ORDER));
            return List.copyOf(out);
        }

        @Override
        public HuntOpSummary huntSummary() {
            if (hunt == null) {
                return new HuntOpSummary(false, false, "Hunt未接続", false);
            }
            return new HuntOpSummary(
                    hunt.active(), hunt.enabled(), hunt.statusLine(), hunt.arena().isPresent());
        }

        @Override
        public long grantXp(UUID targetId, long amount) {
            if (!xpStore.tryAddAndSave(targetId, amount)) {
                return xpStore.get(targetId);
            }
            return xpStore.get(targetId);
        }

        @Override
        public long setXp(UUID targetId, long amount) {
            catchUp.trySetProgress(targetId, amount);
            return xpStore.get(targetId);
        }

        @Override
        public boolean canGrantXp() {
            return xpStore != null && xpStore.ensureHealthy();
        }

        @Override
        public boolean canSetXp() {
            return xpStore != null
                    && xpStore.ensureHealthy()
                    && catchUp != null
                    && catchUp.isHealthy();
        }

        @Override
        public XpWriteResult tryGrantXp(UUID targetId, long amount) {
            boolean ok = xpStore.tryAddAndSave(targetId, amount);
            return new XpWriteResult(ok, xpStore.get(targetId));
        }

        @Override
        public XpWriteResult trySetXp(UUID targetId, long amount) {
            boolean ok = catchUp.trySetProgress(targetId, amount);
            return new XpWriteResult(ok, xpStore.get(targetId));
        }

        @Override
        public String setHuntArenaHere(UUID actorId) {
            Player actor = Bukkit.getPlayer(actorId);
            if (actor == null || hunt == null) {
                return "アリーナ設定を実行できません";
            }
            return hunt.setArenaHere(actor);
        }

        @Override
        public String stopHunt() {
            if (hunt == null) {
                return "Hunt未接続";
            }
            return hunt.stop("admin");
        }
    }

    private static final class LegacyPort implements RuntimePort {
        private final Function<UUID, Access> accessCheck;

        private LegacyPort(Function<UUID, Access> accessCheck) {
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
        public boolean isOnline(UUID playerId) {
            return accessCheck.apply(playerId) != Access.OFFLINE;
        }

        @Override
        public Access checkAccess(UUID playerId, String permission) {
            return accessCheck.apply(playerId);
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            return false;
        }

        @Override
        public void openRunes(UUID playerId) {}

        @Override
        public List<OnlinePlayerSummary> onlinePlayers() {
            return List.of();
        }

        @Override
        public HuntOpSummary huntSummary() {
            return new HuntOpSummary(false, false, "", false);
        }

        @Override
        public long grantXp(UUID targetId, long amount) {
            return 0L;
        }

        @Override
        public long setXp(UUID targetId, long amount) {
            return 0L;
        }

        @Override
        public boolean canGrantXp() {
            return false;
        }

        @Override
        public boolean canSetXp() {
            return false;
        }

        @Override
        public XpWriteResult tryGrantXp(UUID targetId, long amount) {
            return new XpWriteResult(false, 0L);
        }

        @Override
        public XpWriteResult trySetXp(UUID targetId, long amount) {
            return new XpWriteResult(false, 0L);
        }

        @Override
        public String setHuntArenaHere(UUID actorId) {
            return "";
        }

        @Override
        public String stopHunt() {
            return "";
        }
    }
}
