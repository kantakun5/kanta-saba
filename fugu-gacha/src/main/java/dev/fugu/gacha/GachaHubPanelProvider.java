package dev.fugu.gacha;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-138 inline companion panel provider for {@code slot_play} and {@code op_casino} (OP専用).
 */
public final class GachaHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_SLOT_PLAY = "slot_play";
    public static final String ENTRY_OP_CASINO = "op_casino";

    public static final String PERM_CASINO_USE = "fugu.casino.use";
    public static final String PERM_GACHA_ADMIN = "fugu.gacha.admin";
    public static final String PERM_CASINO_ADMIN = "fugu.casino.admin";

    static final int MAX_CLAIMS_SHOWN = 10;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_SLOT_PLAY, ENTRY_OP_CASINO);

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

        long balanceMinor(UUID playerId);

        int scale();

        boolean slotEnabled();

        long defaultStakeMinor();

        long maxStakeMinor();

        boolean isSpinning(UUID playerId);

        boolean isSeated(UUID playerId);

        boolean spin(UUID playerId, long stakeMinor);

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
    private final ConcurrentHashMap<UUID, Long> selectedStakesMinor = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, OpState> opStates = new ConcurrentHashMap<>();

    public GachaHubPanelProvider(
            JavaPlugin plugin,
            GachaPullService pullService,
            SlotService slotService,
            SlotMachineManager slotMachineManager,
            GachaResourcePackService resourcePackService) {
        this(new BukkitRuntimePort(plugin, pullService, slotService, slotMachineManager, resourcePackService));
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
            selectedStakesMinor.remove(playerId);
            opStates.remove(playerId);
        }
    }

    public void clearAll() {
        selectedStakesMinor.clear();
        opStates.clear();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            clearPlayer(event.getPlayer().getUniqueId());
        }
    }

    private void runOnMain(CompletableFuture<HubPanelView> future, String entryId, Runnable task) {
        if (!runtime.isEnabled()) {
            future.complete(stoppedView(entryId));
            return;
        }
        if (runtime.isPrimaryThread()) {
            try {
                task.run();
            } catch (RuntimeException ex) {
                future.completeExceptionally(ex);
            }
            return;
        }
        try {
            runtime.scheduleSync(() -> {
                try {
                    task.run();
                } catch (RuntimeException ex) {
                    future.completeExceptionally(ex);
                }
            });
        } catch (RuntimeException ex) {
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
        if (ENTRY_SLOT_PLAY.equals(entryId)) {
            if (!runtime.hasPermission(request.playerId(), PERM_CASINO_USE)) {
                return permissionDeniedView(entryId, PERM_CASINO_USE);
            }
            return handleSlotPlay(request, isAction);
        }
        boolean hasGachaAdmin = runtime.hasPermission(request.playerId(), PERM_GACHA_ADMIN);
        boolean hasCasinoAdmin = runtime.hasPermission(request.playerId(), PERM_CASINO_ADMIN);
        if (!hasGachaAdmin && !hasCasinoAdmin) {
            return permissionDeniedView(entryId, PERM_GACHA_ADMIN + " / " + PERM_CASINO_ADMIN);
        }
        return handleOpCasino(request, isAction, hasGachaAdmin, hasCasinoAdmin);
    }

    private HubPanelView handleSlotPlay(HubPanelRequest request, boolean isAction) {
        UUID playerId = request.playerId();
        int scale = Math.max(0, runtime.scale());
        long unit = pow10(scale);
        long defaultMinor = Math.max(unit, runtime.defaultStakeMinor());
        long stakeMinor = selectedStakesMinor.computeIfAbsent(playerId, id -> defaultMinor);
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;
        String inputValue = "";

        if (isAction && request.hasAction()) {
            String actionId = request.actionId();
            Long presetMajor = parsePresetMajor(actionId);
            if (presetMajor != null) {
                long candidate = safeMultiply(presetMajor, unit);
                long maxStake = runtime.maxStakeMinor();
                if (maxStake > 0L && candidate > maxStake) {
                    notice = "上限超過（最大 " + BlackjackMath.formatMinor(maxStake, scale) + "F）";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    stakeMinor = candidate;
                    selectedStakesMinor.put(playerId, stakeMinor);
                    notice = "賭け金を " + BlackjackMath.formatMinor(stakeMinor, scale) + "F に設定しました";
                    noticeTone = HubPanelView.TONE_OK;
                }
            } else if ("bet_custom".equals(actionId)) {
                String raw = request.input().trim();
                inputValue = raw;
                if (raw.isEmpty()) {
                    notice = "上の入力欄へ賭け金（例: 500）を入力してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    try {
                        long customMinor = BlackjackMath.majorToMinor(raw, scale);
                        long maxStake = runtime.maxStakeMinor();
                        if (customMinor <= 0L) {
                            notice = "1以上の金額を入力してください";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else if (maxStake > 0L && customMinor > maxStake) {
                            notice = "上限超過（最大 " + BlackjackMath.formatMinor(maxStake, scale) + "F）";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            stakeMinor = customMinor;
                            selectedStakesMinor.put(playerId, stakeMinor);
                            notice = "カスタム賭け金を " + BlackjackMath.formatMinor(stakeMinor, scale) + "F に設定しました";
                            noticeTone = HubPanelView.TONE_OK;
                        }
                    } catch (RuntimeException ex) {
                        notice = "数値が不正です（例: 500）";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
            } else if ("spin_now".equals(actionId)) {
                if (!runtime.slotEnabled()) {
                    notice = "スロットは現在設定で無効です";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (runtime.isSpinning(playerId)) {
                    notice = "スピン演出中です。完了をお待ちください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    boolean launched = runtime.spin(playerId, stakeMinor);
                    if (launched) {
                        notice = "スロットを回しました！（賭け金 " + BlackjackMath.formatMinor(stakeMinor, scale) + "F）";
                        noticeTone = HubPanelView.TONE_OK;
                        refreshDashboard = true;
                    } else {
                        notice = "スピンを開始できませんでした";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
            } else {
                notice = "不明な操作です";
                noticeTone = HubPanelView.TONE_WARN;
            }
        }

        return buildSlotPlayView(
                request.playerName(),
                stakeMinor,
                runtime.balanceMinor(playerId),
                scale,
                runtime.slotEnabled(),
                runtime.isSpinning(playerId),
                runtime.isSeated(playerId),
                runtime.maxStakeMinor(),
                runtime.luck(),
                inputValue,
                notice,
                noticeTone,
                refreshDashboard);
    }

    static HubPanelView buildSlotPlayView(
            String playerName,
            long stakeMinor,
            long balanceMinor,
            int scale,
            boolean slotEnabled,
            boolean spinning,
            boolean seated,
            long maxStakeMinor,
            SlotLuck luck,
            String inputValue,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        SlotLuck safeLuck = luck == null ? SlotLuck.NONE : luck;
        String stakeLabel = BlackjackMath.formatMinor(stakeMinor, scale) + "F";
        String balLabel = balanceMinor < 0L ? "確認不可" : BlackjackMath.formatMinor(balanceMinor, scale) + "F";
        boolean affordable = balanceMinor < 0L || balanceMinor >= stakeMinor;
        double rtpPct = SlotStakeOdds.rtpNumerator(stakeMinor) * 100.0d / SlotMath.DENOMINATOR;
        double hitPct = SlotStakeOdds.hitPercent(stakeMinor);

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("選択ベット", stakeLabel, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("現在残高", balLabel, affordable ? HubPanelView.TONE_OK : HubPanelView.TONE_DANGER),
                        new HubPanelView.Metric("プレイ形態", seated ? "筐体着席中" : "GUI即スピン", seated ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "現在の運気",
                                safeLuck.active() ? safeLuck.shortLabel() : "通常 (本番)",
                                safeLuck.active() ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "操作方法",
                                seated ? "筐体リール演出で回転" : "SlotReelGuiで即回転",
                                "プリセットまたは上の入力欄で賭け金を設定して『スロットを回す』を押してください",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "選択テーブル確率",
                                "当たり率 " + SlotOddsPanel.formatPct(hitPct) + " / 理論RTP " + String.format(Locale.ROOT, "%.2f%%", rtpPct),
                                "上限賭け金: " + (maxStakeMinor > 0L ? BlackjackMath.formatMinor(maxStakeMinor, scale) + "F" : "なし"),
                                HubPanelView.TONE_OK));

        long unit = pow10(scale);
        List<HubPanelView.Action> actions =
                List.of(
                        presetAction("bet_1", "1F", stakeMinor == 1L * unit),
                        presetAction("bet_10", "10F", stakeMinor == 10L * unit),
                        presetAction("bet_100", "100F", stakeMinor == 100L * unit),
                        presetAction("bet_1000", "1,000F", stakeMinor == 1000L * unit),
                        presetAction("bet_10000", "10,000F", stakeMinor == 10000L * unit),
                        new HubPanelView.Action("bet_custom", "入力額セット", HubPanelView.STYLE_SECONDARY, true),
                        new HubPanelView.Action("spin_now", "スロットを回す", HubPanelView.STYLE_PRIMARY, slotEnabled && !spinning && affordable));

        String subtitle = (playerName == null || playerName.isBlank() ? "" : playerName + " ・ ") + "スロットプレイ";
        HubPanelView.Input input = new HubPanelView.Input("カスタム賭け金（例: 500）", inputValue, HubPanelView.Input.MODE_NUMBER, 12);
        return new HubPanelView(
                ENTRY_SLOT_PLAY,
                "スロットを回す",
                subtitle,
                slotEnabled ? (spinning ? "回転中" : "準備OK") : "無効",
                slotEnabled ? (spinning ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK) : HubPanelView.TONE_DANGER,
                metrics,
                List.of(new HubPanelView.Section("スロットプレイ状況", rows)),
                actions,
                notice,
                noticeTone,
                refreshDashboard,
                input);
    }

    private HubPanelView handleOpCasino(
            HubPanelRequest request, boolean isAction, boolean hasGachaAdmin, boolean hasCasinoAdmin) {
        UUID playerId = request.playerId();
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
                    state.setPending(new PendingAction(PendingOpAction.GIVE_TICKET, targetName, rarity, amount, null, ""));
                    preserveInput = targetName;
                    String targetDesc = targetName.isEmpty() ? "自分(" + request.playerName() + ")" : targetName;
                    notice = "【確認】" + targetDesc + " へ " + plainTicket(rarity) + "×" + amount + " を配布します。確定ボタンをもう一度押してください";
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
                    String targetDisplay = pending.targetName().isEmpty() ? request.playerName() : pending.targetName();
                    if (ok) {
                        notice = targetDisplay + " へ " + plainTicket(pending.rarity()) + "×" + pending.amount() + " を配布しました";
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        notice = "配布対象プレイヤーが見つかりません（オンライン名を指定）: " + pending.targetName();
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
                        state.setPending(new PendingAction(PendingOpAction.FULFILL, "", state.rarity, 0, claimId, rawNote));
                        preserveInput = rawNote;
                        String noteDesc = rawNote.isEmpty() ? "なし" : rawNote;
                        notice = "【確認】極上 claim " + claimId + "（メモ: " + noteDesc + "）を発送済にします。確定ボタンをもう一度押してください";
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
                } else if (openClaims.stream().noneMatch(c -> c.claimId().equals(pending.claimId()))) {
                    notice = "選択された claim は既に処理済みか存在しません: " + pending.claimId();
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    boolean ok = runtime.fulfillGokujo(pending.claimId(), request.playerName(), pending.note());
                    openClaims = runtime.openGokujoClaims();
                    if (ok) {
                        notice = "極上 claim " + pending.claimId() + " を発送済にしました" + (pending.note().isEmpty() ? "" : "（メモ: " + pending.note() + "）");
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
                state.setPending(new PendingAction(PendingOpAction.SLOT_REMOVE, "", state.rarity, 0, null, ""));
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

    private static String resolveSelectedClaimId(OpState state, List<GokujoWinStore.Claim> openClaims) {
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
            List<GokujoWinStore.Claim> openClaims,
            SlotLuck luck,
            int machineCount,
            boolean packEnabled,
            String inputValue,
            String notice,
            String noticeTone) {
        return buildOpCasinoView(
                playerName,
                hasGachaAdmin,
                hasCasinoAdmin,
                selectedRarity,
                selectedClaimId,
                pending,
                null,
                openClaims,
                luck,
                machineCount,
                packEnabled,
                inputValue,
                notice,
                noticeTone);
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
                        new HubPanelView.Metric("未発送極上", claims.size() + "件", claims.isEmpty() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric("選択極上", selectedClaimId == null ? "なし" : selectedClaimId, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("配布レア度", plainTicket(selectedRarity), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("テスト運", safeLuck.active() ? safeLuck.shortLabel() : "本番確率", safeLuck.active() ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));

        List<HubPanelView.Row> claimRows = new ArrayList<>();
        if (pending != PendingOpAction.NONE) {
            String pendingTitle = "確認待ち操作: " + pending.name();
            if (pendingAction != null && pendingAction.action() == pending) {
                pendingTitle = switch (pending) {
                    case GIVE_TICKET -> {
                        String targetDesc = pendingAction.targetName().isEmpty() ? "自分(" + playerName + ")" : pendingAction.targetName();
                        yield "確認待ち: " + targetDesc + " へ " + plainTicket(pendingAction.rarity()) + "×" + pendingAction.amount();
                    }
                    case FULFILL -> "確認待ち: " + pendingAction.claimId() + (pendingAction.note().isEmpty() ? "" : " (メモ: " + pendingAction.note() + ")");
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
            claimRows.add(new HubPanelView.Row("未発送なし", "0件", "すべての極上当選は発送済みです", HubPanelView.TONE_OK));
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
        statusRows.add(new HubPanelView.Row("設置済みスロット筐体", machineCount + "台", "プレイヤー足元/視線先へ設置・近くを撤去", HubPanelView.TONE_INFO));
        statusRows.add(new HubPanelView.Row("ガチャリソースパック", packEnabled ? "有効" : "無効", "/gacha resourcepack reload", packEnabled ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        int idx = 1;
        for (String line : safeLuck.statusLines()) {
            statusRows.add(new HubPanelView.Row("運状態 " + idx++, stripSection(line), "", safeLuck.active() ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO));
        }

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action("cycle_rarity", "レア: " + shortRarity(selectedRarity), HubPanelView.STYLE_SECONDARY, hasGachaAdmin),
                        new HubPanelView.Action(
                                pending == PendingOpAction.GIVE_TICKET ? "confirm_give_ticket" : "req_give_ticket",
                                pending == PendingOpAction.GIVE_TICKET ? "確定: チケ配布" : "チケ配布",
                                pending == PendingOpAction.GIVE_TICKET ? HubPanelView.STYLE_DANGER : HubPanelView.STYLE_PRIMARY,
                                hasGachaAdmin),
                        new HubPanelView.Action(
                                pending == PendingOpAction.FULFILL ? "confirm_fulfill" : "req_fulfill",
                                pending == PendingOpAction.FULFILL ? "確定: 極上発送" : "極上発送済",
                                pending == PendingOpAction.FULFILL ? HubPanelView.STYLE_DANGER : HubPanelView.STYLE_SECONDARY,
                                hasGachaAdmin && selectedClaimId != null),
                        new HubPanelView.Action("slot_place", "筐体設置", HubPanelView.STYLE_SECONDARY, hasCasinoAdmin),
                        new HubPanelView.Action(
                                pending == PendingOpAction.SLOT_REMOVE ? "confirm_slot_remove" : "req_slot_remove",
                                pending == PendingOpAction.SLOT_REMOVE ? "確定: 筐体撤去" : "筐体撤去",
                                pending == PendingOpAction.SLOT_REMOVE ? HubPanelView.STYLE_DANGER : HubPanelView.STYLE_DANGER,
                                hasCasinoAdmin),
                        new HubPanelView.Action("set_luck", "運設定", HubPanelView.STYLE_SECONDARY, hasCasinoAdmin),
                        new HubPanelView.Action("reset_luck", "運解除", HubPanelView.STYLE_SECONDARY, hasCasinoAdmin),
                        new HubPanelView.Action("reload_pack", "パック再読込", HubPanelView.STYLE_SECONDARY, hasGachaAdmin));

        HubPanelView.Input input =
                new HubPanelView.Input("配布相手 / メモ / 運設定(例: 50% や off)", inputValue, HubPanelView.Input.MODE_TEXT, 48);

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

    private static HubPanelView.Action presetAction(String id, String label, boolean selected) {
        return new HubPanelView.Action(
                id, label, selected ? HubPanelView.STYLE_PRIMARY : HubPanelView.STYLE_SECONDARY, true);
    }

    private static Long parsePresetMajor(String actionId) {
        return switch (actionId) {
            case "bet_1" -> 1L;
            case "bet_10" -> 10L;
            case "bet_100" -> 100L;
            case "bet_1000" -> 1000L;
            case "bet_10000" -> 10000L;
            default -> null;
        };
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

    private static long pow10(int scale) {
        long v = 1L;
        for (int i = 0; i < scale; i++) {
            v *= 10L;
        }
        return v;
    }

    private static long safeMultiply(long a, long b) {
        try {
            return Math.multiplyExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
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
                ENTRY_OP_CASINO.equals(entryId) ? "【OP専用】ガチャ・カジノ管理" : "スロットを回す",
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
                ENTRY_OP_CASINO.equals(entryId) ? "【OP専用】ガチャ・カジノ管理" : "スロットを回す",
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
                ENTRY_OP_CASINO.equals(entryId) ? "【OP専用】ガチャ・カジノ管理" : "スロットを回す",
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "状態",
                "プラグイン",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static final class BukkitRuntimePort implements RuntimePort {
        private final JavaPlugin plugin;
        private final GachaPullService pullService;
        private final SlotService slotService;
        private final SlotMachineManager slotMachineManager;
        private final GachaResourcePackService resourcePackService;
        private final CurrencyId currencyId;

        private BukkitRuntimePort(
                JavaPlugin plugin,
                GachaPullService pullService,
                SlotService slotService,
                SlotMachineManager slotMachineManager,
                GachaResourcePackService resourcePackService) {
            this.plugin = Objects.requireNonNull(plugin, "plugin");
            this.pullService = Objects.requireNonNull(pullService, "pullService");
            this.slotService = Objects.requireNonNull(slotService, "slotService");
            this.slotMachineManager = slotMachineManager;
            this.resourcePackService = resourcePackService;
            this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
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
            return p != null && p.hasPermission(permission);
        }

        @Override
        public long balanceMinor(UUID playerId) {
            if (Bukkit.getServer() == null) {
                return -1L;
            }
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                return -1L;
            }
            ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                return -1L;
            }
            CurrencyService.BalanceResult res =
                    currencyRsp
                            .getProvider()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(playerId.toString()),
                                            currencyId,
                                            status.adoptedContext().get()));
            if (res.errorCode() != FuguErrorCode.OK || res.balance().isEmpty()) {
                return -1L;
            }
            return res.balance().get().amountMinor();
        }

        @Override
        public int scale() {
            return slotService.scale();
        }

        @Override
        public boolean slotEnabled() {
            return slotService.enabled();
        }

        @Override
        public long defaultStakeMinor() {
            return slotService.defaultStakeMinor();
        }

        @Override
        public long maxStakeMinor() {
            return plugin.getConfig().getLong("slot-max-stake-minor", 1_000_000L);
        }

        @Override
        public boolean isSpinning(UUID playerId) {
            return slotService.isSpinning(playerId);
        }

        @Override
        public boolean isSeated(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && slotMachineManager != null && slotMachineManager.liveForSeated(player) != null;
        }

        @Override
        public boolean spin(UUID playerId, long stakeMinor) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return false;
            }
            if (slotMachineManager != null && slotMachineManager.spinSeated(player, stakeMinor)) {
                return true;
            }
            slotService.spinMinor(player, stakeMinor);
            return true;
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
        public boolean giveTicket(UUID actorId, String targetNameOrEmpty, GachaTicketItems.Rarity rarity) {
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
