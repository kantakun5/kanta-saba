package dev.fugu.gacha;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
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
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Inline Companion {@code /menu} panel provider for {@code op_casino} (OP専用).
 *
 * <p>Note: {@code slot_play} is intentionally excluded so B-170 Casino Reborn's dedicated Neon
 * Slot Companion UI handles {@code /casino slot}.
 */
public final class GachaHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_OP_CASINO = "op_casino";

    public static final String PERM_GACHA_ADMIN = "fugu.gacha.admin";
    public static final String PERM_CASINO_ADMIN = "fugu.casino.admin";

    static final int MAX_CLAIMS_SHOWN = 10;
    private static final int MAX_TRACKED_PLAYERS = 2048;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_OP_CASINO);

    enum PendingOpAction {
        NONE,
        GIVE_TICKET,
        FULFILL,
        SLOT_REMOVE
    }

    record PendingAction(
            PendingOpAction action,
            String targetName,
            GachaTicketItems.Rarity rarity,
            int amount,
            String claimId,
            String note) {}

    static final class OpState {
        GachaTicketItems.Rarity rarity = GachaTicketItems.Rarity.COMMON;
        String selectedClaimId;
        List<String> lastClaimIds = List.of();
        PendingOpAction pending = PendingOpAction.NONE;
        PendingAction pendingAction;

        void clearPending() {
            this.pending = PendingOpAction.NONE;
            this.pendingAction = null;
        }

        void setPending(PendingAction action) {
            this.pending = action.action();
            this.pendingAction = action;
        }
    }

    interface RuntimePort {
        boolean isEnabled();

        boolean isPrimaryThread();

        void scheduleSync(Runnable task);

        boolean isOnline(UUID playerId);

        boolean hasPermission(UUID playerId, String permission);

        SlotLuck luck();

        List<GokujoWinStore.Claim> openGokujoClaims();

        boolean giveTicket(UUID actorId, String targetNameOrEmpty, GachaTicketItems.Rarity rarity);

        boolean fulfillGokujo(String claimId, String actorName, String note);

        void placeSlotMachine(UUID playerId);

        void removeNearestSlotMachine(UUID playerId);

        int slotMachineCount();

        boolean reloadResourcePack();

        boolean resourcePackEnabled();
    }

    private final RuntimePort runtime;
    private final ConcurrentHashMap<UUID, OpState> opStates = new ConcurrentHashMap<>();

    public GachaHubPanelProvider(
            JavaPlugin plugin,
            GachaPullService pullService,
            SlotMachineManager slotMachineManager,
            GachaResourcePackService resourcePackService) {
        this(
                new BukkitRuntimePort(
                        plugin, pullService, slotMachineManager, resourcePackService));
    }

    GachaHubPanelProvider(RuntimePort runtime) {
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
        if (!SUPPORTED.contains(entryId)) {
            return HubPanelView.message(
                    entryId,
                    "未対応パネル",
                    "",
                    "未対応",
                    HubPanelView.TONE_WARN,
                    "エラー",
                    "項目",
                    entryId,
                    "未対応のパネル項目です");
        }
        if (!runtime.isOnline(request.playerId())) {
            return offlineView(entryId);
        }
        boolean hasGachaAdmin = runtime.hasPermission(request.playerId(), PERM_GACHA_ADMIN);
        boolean hasCasinoAdmin = runtime.hasPermission(request.playerId(), PERM_CASINO_ADMIN);
        if (!hasGachaAdmin && !hasCasinoAdmin) {
            clearPlayer(request.playerId());
            return permissionDeniedView(entryId, PERM_GACHA_ADMIN + " / " + PERM_CASINO_ADMIN);
        }
        return handleOpCasino(request, isAction, hasGachaAdmin, hasCasinoAdmin);
    }

    private HubPanelView handleOpCasino(
            HubPanelRequest request,
            boolean isAction,
            boolean hasGachaAdmin,
            boolean hasCasinoAdmin) {
        UUID playerId = request.playerId();
        if (opStates.size() >= MAX_TRACKED_PLAYERS && !opStates.containsKey(playerId)) {
            opStates.clear();
        }
        OpState state = opStates.computeIfAbsent(playerId, id -> new OpState());
        List<GokujoWinStore.Claim> openClaims = runtime.openGokujoClaims();
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        String preserveInput = "";

        if (isAction && request.hasAction()) {
            String actionId = request.actionId();
            if ("cancel_confirm".equals(actionId)) {
                state.clearPending();
                notice = "確認をキャンセルしました";
            } else if (actionId.startsWith("select_claim_")) {
                if (!hasGachaAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_GACHA_ADMIN);
                }
                state.clearPending();
                Integer idx = parseTrailingIndex(actionId, "select_claim_", MAX_CLAIMS_SHOWN);
                if (idx != null && idx < state.lastClaimIds.size()) {
                    state.selectedClaimId = state.lastClaimIds.get(idx);
                    notice = "極上 claim を選択しました: " + state.selectedClaimId;
                    noticeTone = HubPanelView.TONE_OK;
                } else {
                    notice = "該当する claim が見つかりません";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            } else if ("cycle_rarity".equals(actionId)) {
                if (!hasGachaAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_GACHA_ADMIN);
                }
                state.clearPending();
                GachaTicketItems.Rarity[] vals = GachaTicketItems.Rarity.values();
                state.rarity = vals[(state.rarity.ordinal() + 1) % vals.length];
                notice = "配布レア度を " + plainTicket(state.rarity) + " に切り替えました";
                noticeTone = HubPanelView.TONE_OK;
            } else if ("req_give_ticket".equals(actionId)) {
                if (!hasGachaAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_GACHA_ADMIN);
                }
                String targetName = request.input() == null ? "" : request.input().trim();
                GachaTicketItems.Rarity rarity = state.rarity;
                int amount = 1;
                if (!targetName.isEmpty() && hasWhitespaceOrControl(targetName)) {
                    state.clearPending();
                    preserveInput = request.input();
                    notice = "配布先プレイヤー名に空白や制御文字は含められません";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (rarity == null) {
                    state.clearPending();
                    notice = "配布レア度が未選択です";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    state.setPending(
                            new PendingAction(
                                    PendingOpAction.GIVE_TICKET,
                                    targetName,
                                    rarity,
                                    amount,
                                    null,
                                    ""));
                    preserveInput = targetName;
                    String targetDesc =
                            targetName.isEmpty()
                                    ? "自分(" + request.playerName() + ")"
                                    : targetName;
                    notice =
                            "【確認】"
                                    + targetDesc
                                    + " へ "
                                    + plainTicket(rarity)
                                    + "×"
                                    + amount
                                    + " を配布します。確定ボタンをもう一度押してください";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            } else if ("confirm_give_ticket".equals(actionId)) {
                if (!hasGachaAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_GACHA_ADMIN);
                }
                PendingAction pending = state.pendingAction;
                state.clearPending();
                if (pending == null
                        || pending.action() != PendingOpAction.GIVE_TICKET
                        || pending.rarity() == null
                        || pending.amount() <= 0) {
                    notice = "先に『チケ配布』を押して確認状態にしてください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    boolean ok = runtime.giveTicket(playerId, pending.targetName(), pending.rarity());
                    String targetDisplay =
                            pending.targetName().isEmpty()
                                    ? request.playerName()
                                    : pending.targetName();
                    if (ok) {
                        notice =
                                targetDisplay
                                        + " へ "
                                        + plainTicket(pending.rarity())
                                        + "×"
                                        + pending.amount()
                                        + " を配布しました";
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        notice =
                                "配布対象プレイヤーが見つかりません（オンライン名を指定）: "
                                        + pending.targetName();
                        noticeTone = HubPanelView.TONE_DANGER;
                    }
                }
            } else if ("req_fulfill".equals(actionId)) {
                if (!hasGachaAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_GACHA_ADMIN);
                }
                String claimId = resolveSelectedClaimId(state, openClaims);
                if (claimId == null || claimId.isBlank()) {
                    state.clearPending();
                    notice = "未発送の極上 claim がありません";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    String rawNote = request.input() == null ? "" : request.input().trim();
                    if (hasControlChars(rawNote)) {
                        state.clearPending();
                        preserveInput = request.input();
                        notice = "発送メモに制御文字は使用できません";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        state.setPending(
                                new PendingAction(
                                        PendingOpAction.FULFILL,
                                        "",
                                        state.rarity,
                                        0,
                                        claimId,
                                        rawNote));
                        preserveInput = rawNote;
                        String noteDesc = rawNote.isEmpty() ? "なし" : rawNote;
                        notice =
                                "【確認】極上 claim "
                                        + claimId
                                        + "（メモ: "
                                        + noteDesc
                                        + "）を発送済にします。確定ボタンをもう一度押してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
            } else if ("confirm_fulfill".equals(actionId)) {
                if (!hasGachaAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_GACHA_ADMIN);
                }
                PendingAction pending = state.pendingAction;
                state.clearPending();
                if (pending == null
                        || pending.action() != PendingOpAction.FULFILL
                        || pending.claimId() == null
                        || pending.claimId().isBlank()) {
                    notice = "先に『極上発送済』を押して確認状態にしてください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (openClaims.stream()
                        .noneMatch(c -> c.claimId().equals(pending.claimId()))) {
                    notice = "選択された claim は既に処理済みか存在しません: " + pending.claimId();
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    boolean ok =
                            runtime.fulfillGokujo(
                                    pending.claimId(), request.playerName(), pending.note());
                    openClaims = runtime.openGokujoClaims();
                    if (ok) {
                        notice =
                                "極上 claim "
                                        + pending.claimId()
                                        + " を発送済にしました"
                                        + (pending.note().isEmpty()
                                                ? ""
                                                : "（メモ: " + pending.note() + "）");
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        notice = "発送記録に失敗しました: " + pending.claimId();
                        noticeTone = HubPanelView.TONE_DANGER;
                    }
                }
            } else if ("slot_place".equals(actionId)) {
                if (!hasCasinoAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_CASINO_ADMIN);
                }
                state.clearPending();
                runtime.placeSlotMachine(playerId);
                notice = "現在位置にスロット筐体設置を実行しました";
                noticeTone = HubPanelView.TONE_OK;
            } else if ("req_slot_remove".equals(actionId)) {
                if (!hasCasinoAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_CASINO_ADMIN);
                }
                state.setPending(
                        new PendingAction(
                                PendingOpAction.SLOT_REMOVE, "", state.rarity, 0, null, ""));
                notice = "【確認】近くのスロット筐体を撤去します。確定ボタンをもう一度押してください";
                noticeTone = HubPanelView.TONE_WARN;
            } else if ("confirm_slot_remove".equals(actionId)) {
                if (!hasCasinoAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_CASINO_ADMIN);
                }
                PendingAction pending = state.pendingAction;
                state.clearPending();
                if (pending == null || pending.action() != PendingOpAction.SLOT_REMOVE) {
                    notice = "先に『筐体撤去』を押して確認状態にしてください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    runtime.removeNearestSlotMachine(playerId);
                    notice = "近くのスロット筐体撤去を実行しました";
                    noticeTone = HubPanelView.TONE_OK;
                }
            } else if ("set_luck".equals(actionId)) {
                if (!hasCasinoAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_CASINO_ADMIN);
                }
                state.clearPending();
                String raw = request.input().trim();
                if (raw.isEmpty()) {
                    notice = "上の入力欄へ運設定（例: 50% / x10 / totem / ticket ultimate / off）を入力してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    String[] tokens = raw.split("\\s+");
                    List<String> lines = runtime.luck().apply(tokens);
                    String joined = String.join(" / ", lines).replaceAll("§[0-9A-FK-ORa-fk-or]", "");
                    notice = joined;
                    noticeTone = joined.contains("不明") ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK;
                }
            } else if ("reset_luck".equals(actionId)) {
                if (!hasCasinoAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_CASINO_ADMIN);
                }
                state.clearPending();
                runtime.luck().reset();
                notice = "テスト運を解除しました（本番確率）";
                noticeTone = HubPanelView.TONE_OK;
            } else if ("reload_pack".equals(actionId)) {
                if (!hasGachaAdmin) {
                    return permissionDeniedView(ENTRY_OP_CASINO, PERM_GACHA_ADMIN);
                }
                state.clearPending();
                boolean ok = runtime.reloadResourcePack();
                notice = ok ? "ガチャリソースパックを再読込しました" : "リソースパックは無効です（設定/zip確認）";
                noticeTone = ok ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
            } else {
                state.clearPending();
                notice = "不明な操作です";
                noticeTone = HubPanelView.TONE_WARN;
            }
        }

        List<String> claimIds = new ArrayList<>();
        for (int i = 0; i < Math.min(MAX_CLAIMS_SHOWN, openClaims.size()); i++) {
            claimIds.add(openClaims.get(i).claimId());
        }
        state.lastClaimIds = List.copyOf(claimIds);
        String selectedClaimId = resolveSelectedClaimId(state, openClaims);

        return buildOpCasinoView(
                request.playerName(),
                hasGachaAdmin,
                hasCasinoAdmin,
                state.rarity,
                selectedClaimId,
                state.pending,
                state.pendingAction,
                openClaims,
                runtime.luck(),
                runtime.slotMachineCount(),
                runtime.resourcePackEnabled(),
                preserveInput,
                notice,
                noticeTone);
    }

    private static String resolveSelectedClaimId(
            OpState state, List<GokujoWinStore.Claim> openClaims) {
        if (openClaims == null || openClaims.isEmpty()) {
            state.selectedClaimId = null;
            return null;
        }
        if (state.selectedClaimId != null
                && openClaims.stream().anyMatch(c -> c.claimId().equals(state.selectedClaimId))) {
            return state.selectedClaimId;
        }
        state.selectedClaimId = openClaims.get(0).claimId();
        return state.selectedClaimId;
    }

    static HubPanelView buildOpCasinoView(
            String playerName,
            boolean hasGachaAdmin,
            boolean hasCasinoAdmin,
            GachaTicketItems.Rarity selectedRarity,
            String selectedClaimId,
            PendingOpAction pending,
            PendingAction pendingAction,
            List<GokujoWinStore.Claim> openClaims,
            SlotLuck luck,
            int machineCount,
            boolean packEnabled,
            String inputValue,
            String notice,
            String noticeTone) {
        SlotLuck safeLuck = luck == null ? SlotLuck.NONE : luck;
        List<GokujoWinStore.Claim> claims = openClaims == null ? List.of() : openClaims;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "未発送極上",
                                claims.size() + "件",
                                claims.isEmpty() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric(
                                "選択極上",
                                selectedClaimId == null ? "なし" : selectedClaimId,
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "配布レア度", plainTicket(selectedRarity), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "テスト運",
                                safeLuck.active() ? safeLuck.shortLabel() : "本番確率",
                                safeLuck.active() ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));

        List<HubPanelView.Row> claimRows = new ArrayList<>();
        if (pending != PendingOpAction.NONE) {
            String pendingTitle = "確認待ち操作: " + pending.name();
            if (pendingAction != null && pendingAction.action() == pending) {
                pendingTitle =
                        switch (pending) {
                            case GIVE_TICKET -> {
                                String targetDesc =
                                        pendingAction.targetName().isEmpty()
                                                ? "自分(" + playerName + ")"
                                                : pendingAction.targetName();
                                yield "確認待ち: "
                                        + targetDesc
                                        + " へ "
                                        + plainTicket(pendingAction.rarity())
                                        + "×"
                                        + pendingAction.amount();
                            }
                            case FULFILL ->
                                    "確認待ち: "
                                            + pendingAction.claimId()
                                            + (pendingAction.note().isEmpty()
                                                    ? ""
                                                    : " (メモ: " + pendingAction.note() + ")");
                            case SLOT_REMOVE -> "確認待ち: スロット筐体撤去";
                            case NONE -> pendingTitle;
                        };
            }
            claimRows.add(
                    new HubPanelView.Row(
                            pendingTitle,
                            "クリックでキャンセル",
                            "誤操作防止の2段階確認中です",
                            HubPanelView.TONE_WARN,
                            "cancel_confirm"));
        }
        if (claims.isEmpty()) {
            claimRows.add(
                    new HubPanelView.Row(
                            "未発送なし", "0件", "すべての極上当選は発送済みです", HubPanelView.TONE_OK));
        } else {
            int limit = Math.min(MAX_CLAIMS_SHOWN, claims.size());
            for (int i = 0; i < limit; i++) {
                GokujoWinStore.Claim c = claims.get(i);
                boolean sel = c.claimId().equals(selectedClaimId);
                claimRows.add(
                        new HubPanelView.Row(
                                (sel ? "▶ " : "") + c.claimId() + " (" + c.playerName() + ")",
                                c.prizeLabel(),
                                "クリックで発送対象に選択",
                                sel ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                                hasGachaAdmin ? "select_claim_" + i : ""));
            }
        }

        List<HubPanelView.Row> statusRows = new ArrayList<>();
        statusRows.add(
                new HubPanelView.Row(
                        "設置済みスロット筐体",
                        machineCount + "台",
                        "プレイヤー足元/視線先へ設置・近くを撤去",
                        HubPanelView.TONE_INFO));
        statusRows.add(
                new HubPanelView.Row(
                        "ガチャリソースパック",
                        packEnabled ? "有効" : "無効",
                        "/gacha resourcepack reload",
                        packEnabled ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        int idx = 1;
        for (String line : safeLuck.statusLines()) {
            statusRows.add(
                    new HubPanelView.Row(
                            "運状態 " + idx++,
                            stripSection(line),
                            "",
                            safeLuck.active() ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO));
        }

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                "cycle_rarity",
                                "レア: " + shortRarity(selectedRarity),
                                HubPanelView.STYLE_SECONDARY,
                                hasGachaAdmin),
                        new HubPanelView.Action(
                                pending == PendingOpAction.GIVE_TICKET
                                        ? "confirm_give_ticket"
                                        : "req_give_ticket",
                                pending == PendingOpAction.GIVE_TICKET ? "確定: チケ配布" : "チケ配布",
                                pending == PendingOpAction.GIVE_TICKET
                                        ? HubPanelView.STYLE_DANGER
                                        : HubPanelView.STYLE_PRIMARY,
                                hasGachaAdmin),
                        new HubPanelView.Action(
                                pending == PendingOpAction.FULFILL
                                        ? "confirm_fulfill"
                                        : "req_fulfill",
                                pending == PendingOpAction.FULFILL ? "確定: 極上発送" : "極上発送済",
                                pending == PendingOpAction.FULFILL
                                        ? HubPanelView.STYLE_DANGER
                                        : HubPanelView.STYLE_SECONDARY,
                                hasGachaAdmin && selectedClaimId != null),
                        new HubPanelView.Action(
                                "slot_place", "筐体設置", HubPanelView.STYLE_SECONDARY, hasCasinoAdmin),
                        new HubPanelView.Action(
                                pending == PendingOpAction.SLOT_REMOVE
                                        ? "confirm_slot_remove"
                                        : "req_slot_remove",
                                pending == PendingOpAction.SLOT_REMOVE ? "確定: 筐体撤去" : "筐体撤去",
                                HubPanelView.STYLE_DANGER,
                                hasCasinoAdmin),
                        new HubPanelView.Action(
                                "set_luck", "運設定", HubPanelView.STYLE_SECONDARY, hasCasinoAdmin),
                        new HubPanelView.Action(
                                "reset_luck", "運解除", HubPanelView.STYLE_SECONDARY, hasCasinoAdmin),
                        new HubPanelView.Action(
                                "reload_pack",
                                "パック再読込",
                                HubPanelView.STYLE_SECONDARY,
                                hasGachaAdmin));

        HubPanelView.Input input =
                new HubPanelView.Input(
                        "配布相手 / メモ / 運設定(例: 50% や off)",
                        inputValue,
                        HubPanelView.Input.MODE_TEXT,
                        48);

        return new HubPanelView(
                ENTRY_OP_CASINO,
                "【OP専用】ガチャ・カジノ管理",
                (playerName == null || playerName.isBlank() ? "" : playerName + " ・ ") + "OP専用管理パネル",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(
                        new HubPanelView.Section("未発送の極上当選（クリックで選択）", claimRows),
                        new HubPanelView.Section("スロット・パック・運設定", statusRows)),
                actions,
                notice,
                noticeTone,
                false,
                input);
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

    private static String plainTicket(GachaTicketItems.Rarity rarity) {
        return rarity == null ? "" : stripSection(GachaJaNames.ticketRarity(rarity));
    }

    private static String shortRarity(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return "?";
        }
        return switch (rarity) {
            case DIRT -> "ダート";
            case POTETO -> "ポテト";
            case COMMON -> "コモン";
            case UNCOMMON -> "アンコモン";
            case RARE -> "レア";
            case EPIC -> "エピック";
            case ULTIMATE -> "アルティ";
            case LEGENDARY -> "レジェンド";
            case GODLIKE -> "ゴッド";
            case MORIMORI -> "もりもり";
            case GOKUJO -> "極上";
        };
    }

    private static boolean hasWhitespaceOrControl(String raw) {
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasControlChars(String raw) {
        for (int i = 0; i < raw.length(); i++) {
            if (Character.isISOControl(raw.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static String stripSection(String raw) {
        return raw == null ? "" : raw.replaceAll("§[0-9A-FK-ORa-fk-or]", "");
    }

    static HubPanelView permissionDeniedView(String entryId, String permission) {
        return HubPanelView.message(
                entryId,
                "【OP専用】ガチャ・カジノ管理",
                "",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス制限",
                "権限不足",
                permission,
                "この項目を利用する権限がありません");
    }

    static HubPanelView offlineView(String entryId) {
        return HubPanelView.message(
                entryId,
                "【OP専用】ガチャ・カジノ管理",
                "",
                "オフライン",
                HubPanelView.TONE_WARN,
                "状態",
                "プレイヤー",
                "オフライン",
                "オンライン時に再度開いてください");
    }

    static HubPanelView stoppedView(String entryId) {
        return HubPanelView.message(
                entryId,
                "【OP専用】ガチャ・カジノ管理",
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "状態",
                "プラグイン",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    static HubPanelView errorView(String entryId) {
        return HubPanelView.message(
                entryId,
                "【OP専用】ガチャ・カジノ管理",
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
        private final GachaPullService pullService;
        private final SlotMachineManager slotMachineManager;
        private final GachaResourcePackService resourcePackService;

        private BukkitRuntimePort(
                JavaPlugin plugin,
                GachaPullService pullService,
                SlotMachineManager slotMachineManager,
                GachaResourcePackService resourcePackService) {
            this.plugin = Objects.requireNonNull(plugin, "plugin");
            this.pullService = Objects.requireNonNull(pullService, "pullService");
            this.slotMachineManager = slotMachineManager;
            this.resourcePackService = resourcePackService;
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
            Player p = Bukkit.getPlayer(playerId);
            return p != null && p.isOnline();
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            if (Bukkit.getServer() == null) {
                return false;
            }
            Player p = Bukkit.getPlayer(playerId);
            return p != null && p.isOnline() && p.hasPermission(permission);
        }

        @Override
        public SlotLuck luck() {
            return SlotLuck.current();
        }

        @Override
        public List<GokujoWinStore.Claim> openGokujoClaims() {
            return pullService.gokujoWins().listOpen();
        }

        @Override
        public boolean giveTicket(
                UUID actorId, String targetNameOrEmpty, GachaTicketItems.Rarity rarity) {
            Player target;
            if (targetNameOrEmpty == null || targetNameOrEmpty.isBlank()) {
                target = Bukkit.getPlayer(actorId);
            } else {
                target = Bukkit.getPlayerExact(targetNameOrEmpty.trim());
            }
            if (target == null || !target.isOnline()) {
                return false;
            }
            pullService.deliverTicket(target, rarity, 1);
            return true;
        }

        @Override
        public boolean fulfillGokujo(String claimId, String actorName, String note) {
            return pullService.fulfillGokujo(claimId, actorName, note);
        }

        @Override
        public void placeSlotMachine(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && slotMachineManager != null) {
                slotMachineManager.place(player);
            }
        }

        @Override
        public void removeNearestSlotMachine(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && slotMachineManager != null) {
                slotMachineManager.removeNearest(player);
            }
        }

        @Override
        public int slotMachineCount() {
            return slotMachineManager == null ? 0 : slotMachineManager.machineCount();
        }

        @Override
        public boolean reloadResourcePack() {
            if (resourcePackService == null) {
                return false;
            }
            resourcePackService.stop();
            resourcePackService.start();
            return resourcePackService.enabled();
        }

        @Override
        public boolean resourcePackEnabled() {
            return resourcePackService != null && resourcePackService.enabled();
        }
    }
}
