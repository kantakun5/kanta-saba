package dev.fugu.minion;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

/** Inline companion panel provider for {@code minionsell}. */
public final class MinionHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "minionsell";
    public static final String ACTION_TOGGLE_ON = "toggle_on";
    public static final String ACTION_TOGGLE_OFF = "toggle_off";
    public static final String ACTION_RUN_NOW = "run_now";
    public static final String ACTION_CONFIRM_RUN = "confirm_run";
    public static final String ACTION_CANCEL_RUN = "cancel_run";
    private static final int MAX_TRACKED_PLAYERS = 1024;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    record AccessState(boolean allowed, boolean isAdmin) {}

    record TokenDispatch(boolean ok, String notice) {
        static TokenDispatch accepted(String notice) {
            return new TokenDispatch(true, notice);
        }

        static TokenDispatch rejected(String notice) {
            return new TokenDispatch(false, notice);
        }
    }

    private static final class PanelState {
        long panelGeneration;
        String selectedLocKey;
        String pendingUpLocKey;
        Long pendingUpPrice;
        Integer milestoneStageSelect;
    }

    private record ActionOutcome(String notice, String tone, boolean refresh) {}

    interface RuntimePort {
        boolean isEnabled();

        boolean isPrimaryThread();

        void scheduleSync(Runnable task);

        AccessState checkAccess(UUID playerId);

        String toggle(UUID playerId, boolean force);

        String runNow();

        boolean isAutoSellEnabled(UUID playerId);

        long spentTodayMinor(UUID playerId);

        long capCoins();

        int intervalMinutes();

        MinionPriceMath.ShopRates rates();

        // B-302 overhaul defaults: existing runtimes/tests keep compiling and stay disabled.
        default boolean panelActionsEnabled() {
            return false;
        }

        default OverhaulPanelData overhaulData(UUID playerId) {
            return OverhaulPanelData.EMPTY;
        }

        default long companionSessionGeneration(UUID playerId) {
            return -1L;
        }

        default boolean companionVerified(UUID playerId) {
            return false;
        }

        default TokenDispatch dispatchToken(UUID playerId, PanelTokens.TokenEntry entry) {
            return TokenDispatch.rejected("新規操作は現在無効です");
        }
    }

    private final RuntimePort runtime;
    private final Set<UUID> confirmingRunPlayers = ConcurrentHashMap.newKeySet();
    private final PanelTokens tokens = new PanelTokens();
    private final Map<UUID, PanelState> panelStates = new ConcurrentHashMap<>();

    public MinionHubPanelProvider(FuguMinionBridgePlugin plugin) {
        this(new BukkitRuntimePort(Objects.requireNonNull(plugin, "plugin")));
    }

    MinionHubPanelProvider(RuntimePort runtime) {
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
        runOnMain(future, () -> future.complete(handleOnMain(request, null)));
        return future;
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(future, () -> future.complete(handleOnMain(request, request.actionId())));
        return future;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            UUID playerId = event.getPlayer().getUniqueId();
            confirmingRunPlayers.remove(playerId);
            tokens.clearPlayer(playerId);
            panelStates.remove(playerId);
        }
    }

    public void clearState() {
        confirmingRunPlayers.clear();
        tokens.clearAll();
        panelStates.clear();
    }

    PanelTokens tokens() {
        return tokens;
    }

    private HubPanelView handleOnMain(HubPanelRequest request, String actionId) {
        UUID playerId = request.playerId();
        AccessState access = runtime.checkAccess(playerId);
        if (access == null || !access.allowed()) {
            confirmingRunPlayers.remove(playerId);
            return permissionDeniedView();
        }

        boolean isAdmin = access.isAdmin();
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;

        boolean tokenHandled = false;
        if (actionId != null && isTokenLike(actionId)) {
            ActionOutcome outcome = handleTokenAction(playerId, actionId);
            notice = outcome.notice();
            noticeTone = outcome.tone();
            refreshDashboard = outcome.refresh();
            tokenHandled = true;
        }

        if (!tokenHandled && actionId != null && !actionId.isEmpty()) {
            switch (actionId) {
                case ACTION_TOGGLE_ON -> {
                    confirmingRunPlayers.remove(playerId);
                    notice = runtime.toggle(playerId, true);
                    noticeTone =
                            MinionTexts.saveFailed().equals(notice)
                                    ? HubPanelView.TONE_DANGER
                                    : HubPanelView.TONE_OK;
                }
                case ACTION_TOGGLE_OFF -> {
                    confirmingRunPlayers.remove(playerId);
                    notice = runtime.toggle(playerId, false);
                    noticeTone =
                            MinionTexts.saveFailed().equals(notice)
                                    ? HubPanelView.TONE_DANGER
                                    : HubPanelView.TONE_INFO;
                }
                case ACTION_RUN_NOW -> {
                    if (!canRunNow(isAdmin)) {
                        confirmingRunPlayers.remove(playerId);
                        notice = "権限がありません（fugu.minion.admin）";
                        noticeTone = HubPanelView.TONE_DANGER;
                    } else {
                        if (confirmingRunPlayers.size() > MAX_TRACKED_PLAYERS
                                && !confirmingRunPlayers.contains(playerId)) {
                            confirmingRunPlayers.clear();
                        }
                        confirmingRunPlayers.add(playerId);
                        notice = "確認: 全プレイヤーのミニオン自動売却バッチを即時実行しますか？";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
                case ACTION_CONFIRM_RUN -> {
                    if (!canRunNow(isAdmin)) {
                        confirmingRunPlayers.remove(playerId);
                        notice = "権限がありません（fugu.minion.admin）";
                        noticeTone = HubPanelView.TONE_DANGER;
                    } else if (!confirmingRunPlayers.remove(playerId)) {
                        notice = "確認期限が切れました。もう一度『今すぐ実行 (OP)』を押してください";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        notice = runtime.runNow();
                        noticeTone =
                                MinionTexts.started().equals(notice)
                                        ? HubPanelView.TONE_OK
                                        : HubPanelView.TONE_INFO;
                        refreshDashboard = true;
                    }
                }
                case ACTION_CANCEL_RUN -> {
                    confirmingRunPlayers.remove(playerId);
                    notice = "即時実行をキャンセルしました";
                    noticeTone = HubPanelView.TONE_INFO;
                }
                default -> {
                    // Unknown action falls through to current state snapshot.
                }
            }
        }

        boolean enabled = runtime.isAutoSellEnabled(playerId);
        long spentMinor = runtime.spentTodayMinor(playerId);
        MinionPriceMath.ShopRates rates = runtime.rates();
        boolean confirmingRun = isAdmin && confirmingRunPlayers.contains(playerId);
        if (runtime.panelActionsEnabled()) {
            return buildOverhaulView(
                            playerId,
                            enabled,
                            spentMinor,
                            runtime.capCoins(),
                            runtime.intervalMinutes(),
                            rates,
                            isAdmin,
                            confirmingRun)
                    .withNotice(notice, noticeTone, refreshDashboard);
        }
        return buildView(
                        enabled,
                        spentMinor,
                        runtime.capCoins(),
                        runtime.intervalMinutes(),
                        rates,
                        isAdmin,
                        confirmingRun)
                .withNotice(notice, noticeTone, refreshDashboard);
    }

    private static boolean isTokenLike(String actionId) {
        return actionId.startsWith("up_")
                || actionId.startsWith("sl_")
                || actionId.startsWith("mt_")
                || actionId.startsWith("cl_");
    }

    private PanelState stateOf(UUID playerId) {
        return panelStates.computeIfAbsent(playerId, id -> new PanelState());
    }

    private ActionOutcome handleTokenAction(UUID playerId, String actionId) {
        if (!runtime.panelActionsEnabled()) {
            return new ActionOutcome("新規操作は現在無効です", HubPanelView.TONE_WARN, false);
        }
        PanelState state = stateOf(playerId);
        String expectedStage = null;
        if (actionId.startsWith("up_")) {
            expectedStage = state.pendingUpLocKey != null ? "EXECUTE" : "CONFIRM";
        } else if (actionId.startsWith("mt_")) {
            // Re-derive the expected confirmation stage from current panel flow state (patrol D P2).
            expectedStage = state.milestoneStageSelect != null ? "EXECUTE" : "TYPE_SELECT";
        }
        long sessionGeneration = runtime.companionSessionGeneration(playerId);
        Optional<PanelTokens.TokenEntry> consumed =
                tokens.consume(playerId, actionId, expectedStage, sessionGeneration, state.panelGeneration);
        if (consumed.isEmpty()) {
            return new ActionOutcome(
                    "操作が無効です（期限切れ・再接続・画面遷移の可能性があります）", HubPanelView.TONE_WARN, false);
        }
        PanelTokens.TokenEntry entry = consumed.get();
        return switch (entry.opType()) {
            case "sl" -> {
                String locKey = targetLoc(entry.targetKey());
                OverhaulPanelData data = runtime.overhaulData(playerId);
                boolean exists = data.minions().stream().anyMatch(s -> s.locKey().equals(locKey));
                if (!exists) {
                    yield new ActionOutcome("選択対象が見つかりません", HubPanelView.TONE_WARN, false);
                }
                state.selectedLocKey = locKey;
                state.pendingUpLocKey = null;
                state.pendingUpPrice = null;
                yield new ActionOutcome("選択しました", HubPanelView.TONE_OK, true);
            }
            case "up" -> {
                String locKey = targetLoc(entry.targetKey());
                if ("CONFIRM".equals(entry.stage())) {
                    state.pendingUpLocKey = locKey;
                    state.pendingUpPrice = entry.priceMinorOrNull();
                    yield new ActionOutcome(
                            "確認: この強化を実行しますか？ 表示額を確認して、もう一度押してください",
                            HubPanelView.TONE_WARN,
                            true);
                }
                if (state.pendingUpLocKey == null
                        || !state.pendingUpLocKey.equals(locKey)
                        || !Objects.equals(state.pendingUpPrice, entry.priceMinorOrNull())) {
                    state.pendingUpLocKey = null;
                    state.pendingUpPrice = null;
                    yield new ActionOutcome("確認情報が一致しません", HubPanelView.TONE_WARN, false);
                }
                state.pendingUpLocKey = null;
                state.pendingUpPrice = null;
                TokenDispatch dispatch = runtime.dispatchToken(playerId, entry);
                yield new ActionOutcome(
                        dispatch.notice(), dispatch.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN, true);
            }
            case "mt" -> {
                int stage = targetStage(entry.targetKey());
                if ("TYPE_SELECT".equals(entry.stage())) {
                    if (stage < 1 || stage > 10) {
                        yield new ActionOutcome("対象段階が不正です", HubPanelView.TONE_WARN, false);
                    }
                    state.milestoneStageSelect = stage;
                    yield new ActionOutcome("受け取る種類を選んでください", HubPanelView.TONE_INFO, true);
                }
                state.milestoneStageSelect = null;
                TokenDispatch dispatch = runtime.dispatchToken(playerId, entry);
                yield new ActionOutcome(
                        dispatch.notice(), dispatch.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN, true);
            }
            case "cl" -> {
                state.selectedLocKey = null;
                state.pendingUpLocKey = null;
                state.pendingUpPrice = null;
                state.milestoneStageSelect = null;
                yield new ActionOutcome("選択を解除しました", HubPanelView.TONE_INFO, true);
            }
            default -> new ActionOutcome("操作が無効です", HubPanelView.TONE_WARN, false);
        };
    }

    private static String targetLoc(String targetKey) {
        if (targetKey != null && targetKey.startsWith("loc=")) {
            return targetKey.substring(4);
        }
        return targetKey;
    }

    private static int targetStage(String targetKey) {
        if (targetKey == null) {
            return -1;
        }
        for (String part : targetKey.split(";")) {
            if (part.startsWith("stage:")) {
                try {
                    return Integer.parseInt(part.substring(6));
                } catch (NumberFormatException ex) {
                    return -1;
                }
            }
        }
        return -1;
    }

    private static String targetType(String targetKey) {
        if (targetKey == null) {
            return null;
        }
        for (String part : targetKey.split(";")) {
            if (part.startsWith("type:")) {
                String v = part.substring(5);
                return v.isEmpty() ? null : v;
            }
        }
        return null;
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
                "ミニオン自動売却",
                "リンクチェスト自動回収・売却設定",
                "停止中",
                HubPanelView.TONE_WARN,
                "ミニオン自動売却",
                "状態",
                "停止中",
                "プラグインが停止しているため操作できません");
    }

    static boolean canRunNow(boolean isAdmin) {
        return isAdmin;
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "ミニオン自動売却",
                "リンクチェスト自動回収・売却設定",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                "fugu.minion.sell",
                MinionTexts.noPermission());
    }

    static HubPanelView buildView(
            boolean enabled,
            long spentMinor,
            long capCoins,
            int intervalMinutes,
            MinionPriceMath.ShopRates rates,
            boolean isAdmin) {
        return buildView(enabled, spentMinor, capCoins, intervalMinutes, rates, isAdmin, false);
    }

    static HubPanelView buildView(
            boolean enabled,
            long spentMinor,
            long capCoins,
            int intervalMinutes,
            MinionPriceMath.ShopRates rates,
            boolean isAdmin,
            boolean confirmingRun) {
        long safeSpent = Math.max(0L, spentMinor);
        int scale = rates == null ? 2 : rates.scale();

        String soldValue =
                rates == null
                        ? (safeSpent == 0L ? "0 ふぐコイン" : "—")
                        : MinionPriceMath.formatMinor(safeSpent, scale) + " ふぐコイン";
        String capValue;
        if (capCoins <= 0L) {
            capValue = "無制限";
        } else if (rates == null) {
            capValue = capCoins + " ふぐコイン";
        } else {
            capValue =
                    MinionPriceMath.formatMinor(
                                    MinionPriceMath.capMinor(capCoins, scale), scale)
                            + " ふぐコイン";
        }

        String rateValue = rates == null ? "未読込" : formatRatePercent(rates.sellBps());
        String rateTone = rates == null ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "自動売却",
                                enabled ? "ON" : "OFF",
                                enabled ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric("本日の売却額", soldValue, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("日次上限", capValue, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("買取レート", rateValue, rateTone));

        String remainingText;
        String remainingTone = HubPanelView.TONE_INFO;
        if (capCoins <= 0L) {
            remainingText = "無制限";
        } else if (rates == null) {
            remainingText = "設定未読込";
            remainingTone = HubPanelView.TONE_WARN;
        } else {
            long room = MinionPriceMath.roomMinor(capCoins, scale, safeSpent, 0L);
            remainingText = MinionPriceMath.formatMinor(room, scale) + " ふぐコイン";
            remainingTone = room == 0L ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK;
        }

        List<HubPanelView.Row> rows = new ArrayList<>();
        rows.add(
                new HubPanelView.Row(
                        "自動売却モード",
                        enabled ? "ON（有効）" : "OFF（停止中）",
                        enabled
                                ? "つないだチェスト内の売却可能アイテムを自動売却します"
                                : "ONにすると定期バッチで自動売却されます",
                        enabled ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        rows.add(
                new HubPanelView.Row(
                        "本日の残り上限",
                        remainingText,
                        "毎日 02:00 JST にリセットされます",
                        remainingTone));
        rows.add(
                new HubPanelView.Row(
                        "実行間隔",
                        intervalMinutes + "分ごと",
                        rates == null
                                ? "買取レート設定が未読込（currency-scale を確認してください）"
                                : "Oracle 基準買取レート " + formatRatePercent(rates.sellBps()),
                        HubPanelView.TONE_INFO));

        List<HubPanelView.Action> actions = new ArrayList<>();
        actions.add(
                new HubPanelView.Action(
                        ACTION_TOGGLE_ON, "自動売却をON", HubPanelView.STYLE_PRIMARY, !enabled));
        actions.add(
                new HubPanelView.Action(
                        ACTION_TOGGLE_OFF, "自動売却をOFF", HubPanelView.STYLE_SECONDARY, enabled));
        if (isAdmin) {
            if (confirmingRun) {
                actions.add(
                        new HubPanelView.Action(
                                ACTION_CONFIRM_RUN,
                                "確定: 今すぐ実行 (OP)",
                                HubPanelView.STYLE_DANGER,
                                true));
                actions.add(
                        new HubPanelView.Action(
                                ACTION_CANCEL_RUN, "キャンセル", HubPanelView.STYLE_SECONDARY, true));
            } else {
                actions.add(
                        new HubPanelView.Action(
                                ACTION_RUN_NOW, "今すぐ実行 (OP)", HubPanelView.STYLE_DANGER, true));
            }
        }

        return new HubPanelView(
                ENTRY_ID,
                "ミニオン自動売却",
                "リンクチェスト内の自動回収・売却",
                enabled ? "自動売却 ON" : "自動売却 OFF",
                enabled ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("設定と本日の状況", List.copyOf(rows))),
                List.copyOf(actions),
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    /**
     * B-302 overhaul panel (only when panel-actions-enabled): same HubPanelView ceilings as the
     * legacy view. Tokens are issued bound to the new panel generation rendered by this call.
     */
    private HubPanelView buildOverhaulView(
            UUID playerId,
            boolean enabled,
            long spentMinor,
            long capCoins,
            int intervalMinutes,
            MinionPriceMath.ShopRates rates,
            boolean isAdmin,
            boolean confirmingRun) {
        PanelState state = stateOf(playerId);
        long panelGeneration = ++state.panelGeneration;
        long sessionGeneration = runtime.companionSessionGeneration(playerId);
        boolean verified = runtime.companionVerified(playerId) && sessionGeneration > 0L;
        OverhaulPanelData data = runtime.overhaulData(playerId);
        if (data == null) {
            data = OverhaulPanelData.EMPTY;
        }
        int scale = rates == null ? 2 : rates.scale();
        long safeSpent = Math.max(0L, spentMinor);
        String soldValue =
                rates == null
                        ? (safeSpent == 0L ? "0 ふぐコイン" : "—")
                        : MinionPriceMath.formatMinor(safeSpent, scale) + " ふぐコイン";
        String capValue;
        if (capCoins <= 0L) {
            capValue = "無制限";
        } else if (rates == null) {
            capValue = capCoins + " ふぐコイン";
        } else {
            capValue =
                    MinionPriceMath.formatMinor(MinionPriceMath.capMinor(capCoins, scale), scale) + " ふぐコイン";
        }
        String awaitingValue =
                data.achievementKnown() ? Integer.toString(data.awaitingCount()) : "未確認";
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "自動売却",
                                enabled ? "ON" : "OFF",
                                enabled ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric("本日の売却額", soldValue, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "受取待ち",
                                awaitingValue,
                                data.quarantinedCount() > 0 ? HubPanelView.TONE_DANGER : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("日次上限", capValue, HubPanelView.TONE_INFO));

        OverhaulPanelData.MinionSnap selected = null;
        if (state.selectedLocKey != null) {
            for (OverhaulPanelData.MinionSnap snap : data.minions()) {
                if (snap.locKey().equals(state.selectedLocKey)) {
                    selected = snap;
                    break;
                }
            }
            if (selected == null) {
                // Selected minion vanished: discard the selection, never silently pick another.
                state.selectedLocKey = null;
                state.pendingUpLocKey = null;
                state.pendingUpPrice = null;
            }
        }

        List<HubPanelView.Section> sections = new ArrayList<>();
        // Section 1: existing status rows.
        {
            String remainingText;
            String remainingTone = HubPanelView.TONE_INFO;
            if (capCoins <= 0L) {
                remainingText = "無制限";
            } else if (rates == null) {
                remainingText = "設定未読込";
                remainingTone = HubPanelView.TONE_WARN;
            } else {
                long room = MinionPriceMath.roomMinor(capCoins, scale, safeSpent, 0L);
                remainingText = MinionPriceMath.formatMinor(room, scale) + " ふぐコイン";
                remainingTone = room == 0L ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK;
            }
            List<HubPanelView.Row> rows = new ArrayList<>();
            rows.add(
                    new HubPanelView.Row(
                            "自動売却モード",
                            enabled ? "ON（有効）" : "OFF（停止中）",
                            enabled
                                    ? "つないだチェスト内の売却可能アイテムを自動売却します"
                                    : "ONにすると定期バッチで自動売却されます",
                            enabled ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
            rows.add(
                    new HubPanelView.Row(
                            "本日の残り上限", remainingText, "毎日 02:00 JST にリセットされます", remainingTone));
            rows.add(
                    new HubPanelView.Row(
                            "実行間隔",
                            intervalMinutes + "分ごと",
                            rates == null
                                    ? "買取レート設定が未読込（currency-scale を確認してください）"
                                    : "Oracle 基準買取レート " + formatRatePercent(rates.sellBps()),
                            HubPanelView.TONE_INFO));
            sections.add(new HubPanelView.Section("設定と本日の状況", List.copyOf(rows)));
        }
        // Section 2: own minion list (async probe cache; no DB on main thread).
        {
            List<HubPanelView.Row> rows = new ArrayList<>();
            if (data.minions().isEmpty()) {
                rows.add(
                        new HubPanelView.Row(
                                "ミニオン一覧", "未確認", "配置中のミニオンが見つかりません", HubPanelView.TONE_WARN));
            } else {
                for (OverhaulPanelData.MinionSnap snap : data.minions()) {
                    boolean isSelected = selected != null && snap.locKey().equals(selected.locKey());
                    rows.add(
                            new HubPanelView.Row(
                                    displayType(snap.typeId()) + " Lv" + snap.level(),
                                    isSelected ? "選択中" : "Lv" + snap.level(),
                                    snap.locKey() + "（個体 " + snap.individualId() + "）",
                                    isSelected ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
                }
            }
            sections.add(new HubPanelView.Section("自分のミニオン", List.copyOf(rows)));
        }
        // Section 3: selected detail / upgrade requirements.
        {
            List<HubPanelView.Row> rows = new ArrayList<>();
            if (selected == null) {
                rows.add(
                        new HubPanelView.Row(
                                "詳細", "未確認", "選択中のミニオンがいません", HubPanelView.TONE_WARN));
            } else {
                String priceText =
                        selected.priceKnown()
                                ? MinionPriceMath.formatMinor(selected.priceMinor(), scale) + " ふぐコイン"
                                : "未確認";
                boolean upgradeReady =
                        verified
                                && data.economyOk()
                                && data.moneyOk()
                                && data.restoreOk()
                                && selected.priceKnown()
                                && selected.nextLevel() <= 10;
                rows.add(
                        new HubPanelView.Row(
                                displayType(selected.typeId()) + " 詳細",
                                "Lv" + selected.level() + " → Lv" + selected.nextLevel(),
                                selected.locKey() + "（個体 " + selected.individualId() + "・世代 " + selected.generation() + "）",
                                HubPanelView.TONE_INFO));
                rows.add(
                        new HubPanelView.Row(
                                "アクション要件",
                                selected.actions() + " / " + selected.requiredActions(),
                                selected.actions() >= selected.requiredActions() ? "充足" : "不足",
                                selected.actions() >= selected.requiredActions()
                                        ? HubPanelView.TONE_OK
                                        : HubPanelView.TONE_WARN));
                rows.add(
                        new HubPanelView.Row(
                                "強化費用",
                                selected.nextLevel() > 10 ? "最大レベル" : priceText,
                                upgradeReady
                                        ? "強化できます"
                                        : !verified
                                                ? "対応Companionに接続すると操作できます"
                                                : data.blockReasonOrNull() != null
                                                        ? data.blockReasonOrNull()
                                                        : "停止中です",
                                upgradeReady ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
            }
            sections.add(new HubPanelView.Section("詳細・強化", List.copyOf(rows)));
        }
        // Section 4: milestone status.
        {
            List<HubPanelView.Row> rows = new ArrayList<>();
            if (!data.achievementKnown()) {
                rows.add(
                        new HubPanelView.Row(
                                "マイルストーン",
                                "未確認",
                                "生活職レベルが未確認のため、達成数と受取資格は確定できません",
                                HubPanelView.TONE_WARN));
            } else {
                rows.add(
                        new HubPanelView.Row(
                                "達成段階",
                                data.achievement() + " / 10",
                                "全7職Lv" + (data.achievement() * 10) + "到達で次の1体が受け取れます（生涯最大10体）",
                                HubPanelView.TONE_INFO));
                rows.add(
                        new HubPanelView.Row(
                                "受取状況",
                                "受取済み " + data.deliveredCount() + "・受取待ち " + data.awaitingCount(),
                                data.quarantinedCount() > 0
                                        ? "保留中の記録 " + data.quarantinedCount() + " 件（要確認）"
                                        : verified
                                                ? "受取は郵便で届きます。`/menu` の郵便から受け取ってください"
                                                : "対応Companionに接続すると受取操作ができます",
                                data.quarantinedCount() > 0 ? HubPanelView.TONE_DANGER : HubPanelView.TONE_INFO));
            }
            sections.add(new HubPanelView.Section("マイルストーン", List.copyOf(rows)));
        }

        List<HubPanelView.Action> actions = new ArrayList<>();
        if (state.milestoneStageSelect != null) {
            int stage = state.milestoneStageSelect.intValue();
            for (Map.Entry<String, String> option : MilestoneSupport.displayOptions().entrySet()) {
                String actionId =
                        tokens.issue(
                                playerId,
                                "mt",
                                "EXECUTE",
                                "stage:" + stage + ";type:" + option.getValue(),
                                null,
                                null,
                                sessionGeneration,
                                panelGeneration,
                                PanelTokens.DEFAULT_TTL_MS);
                actions.add(new HubPanelView.Action(actionId, option.getKey(), HubPanelView.STYLE_PRIMARY, true));
            }
            String clearId =
                    tokens.issue(
                            playerId,
                            "cl",
                            "EXECUTE",
                            "clear",
                            null,
                            null,
                            sessionGeneration,
                            panelGeneration,
                            PanelTokens.DEFAULT_TTL_MS);
            actions.add(new HubPanelView.Action(clearId, "キャンセル", HubPanelView.STYLE_SECONDARY, true));
        } else {
            actions.add(
                    new HubPanelView.Action(
                            ACTION_TOGGLE_ON, "自動売却をON", HubPanelView.STYLE_PRIMARY, !enabled));
            actions.add(
                    new HubPanelView.Action(
                            ACTION_TOGGLE_OFF, "自動売却をOFF", HubPanelView.STYLE_SECONDARY, enabled));
            if (isAdmin) {
                if (confirmingRun) {
                    actions.add(
                            new HubPanelView.Action(
                                    ACTION_CONFIRM_RUN, "確定: 今すぐ実行 (OP)", HubPanelView.STYLE_DANGER, true));
                    actions.add(
                            new HubPanelView.Action(
                                    ACTION_CANCEL_RUN, "キャンセル", HubPanelView.STYLE_SECONDARY, true));
                } else {
                    actions.add(
                            new HubPanelView.Action(
                                    ACTION_RUN_NOW, "今すぐ実行 (OP)", HubPanelView.STYLE_DANGER, true));
                }
            }
            if (verified) {
                for (OverhaulPanelData.MinionSnap snap : data.minions()) {
                    if (actions.size() >= HubPanelView.MAX_ACTIONS - 2) {
                        break;
                    }
                    String actionId =
                            tokens.issue(
                                    playerId,
                                    "sl",
                                    "SELECT",
                                    "loc=" + snap.locKey(),
                                    null,
                                    null,
                                    sessionGeneration,
                                    panelGeneration,
                                    PanelTokens.DEFAULT_TTL_MS);
                    actions.add(new HubPanelView.Action(actionId, "選択", HubPanelView.STYLE_SECONDARY, true));
                }
                boolean upgradeReady =
                        selected != null
                                && data.economyOk()
                                && data.moneyOk()
                                && data.restoreOk()
                                && selected.priceKnown()
                                && selected.nextLevel() <= 10;
                if (upgradeReady && actions.size() < HubPanelView.MAX_ACTIONS) {
                    boolean pending = selected.locKey().equals(state.pendingUpLocKey);
                    String actionId =
                            tokens.issue(
                                    playerId,
                                    "up",
                                    pending ? "EXECUTE" : "CONFIRM",
                                    "loc=" + selected.locKey(),
                                    selected.priceMinor(),
                                    selected.currencyId(),
                                    sessionGeneration,
                                    panelGeneration,
                                    PanelTokens.DEFAULT_TTL_MS);
                    actions.add(
                            new HubPanelView.Action(
                                    actionId,
                                    pending ? "確定: 強化を実行" : "強化する",
                                    HubPanelView.STYLE_DANGER,
                                    true));
                }
                if (data.achievementKnown()
                        && data.nextStageOrMinusOne() >= 1
                        && data.awaitingCount() == 0
                        && data.quarantinedCount() == 0
                        && actions.size() < HubPanelView.MAX_ACTIONS) {
                    String actionId =
                            tokens.issue(
                                    playerId,
                                    "mt",
                                    "TYPE_SELECT",
                                    "stage:" + data.nextStageOrMinusOne() + ";type:",
                                    null,
                                    null,
                                    sessionGeneration,
                                    panelGeneration,
                                    PanelTokens.DEFAULT_TTL_MS);
                    actions.add(
                            new HubPanelView.Action(
                                    actionId, "報酬受取を開始", HubPanelView.STYLE_PRIMARY, true));
                }
                if ((state.selectedLocKey != null || state.pendingUpLocKey != null)
                        && actions.size() < HubPanelView.MAX_ACTIONS) {
                    String actionId =
                            tokens.issue(
                                    playerId,
                                    "cl",
                                    "EXECUTE",
                                    "clear",
                                    null,
                                    null,
                                    sessionGeneration,
                                    panelGeneration,
                                    PanelTokens.DEFAULT_TTL_MS);
                    actions.add(
                            new HubPanelView.Action(
                                    actionId, "選択を解除", HubPanelView.STYLE_SECONDARY, true));
                }
            }
        }

        return new HubPanelView(
                ENTRY_ID,
                "ミニオン自動売却",
                "リンクチェスト内の自動回収・売却",
                enabled ? "自動売却 ON" : "自動売却 OFF",
                enabled ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                metrics,
                List.copyOf(sections),
                List.copyOf(actions),
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private static String displayType(String typeId) {
        return MilestoneSupport.displayForId(typeId).orElse(typeId == null ? "ミニオン" : typeId);
    }

    static String formatRatePercent(int sellBps) {
        int whole = sellBps / 100;
        int frac = Math.abs(sellBps % 100);
        if (frac == 0) {
            return whole + "%";
        }
        return whole + "." + (frac < 10 ? "0" : "") + frac + "%";
    }

    private static final class BukkitRuntimePort implements RuntimePort {
        private final FuguMinionBridgePlugin plugin;

        private BukkitRuntimePort(FuguMinionBridgePlugin plugin) {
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
        public AccessState checkAccess(UUID playerId) {
            if (Bukkit.getServer() == null) {
                return new AccessState(false, false);
            }
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline() || !player.hasPermission("fugu.minion.sell")) {
                return new AccessState(false, false);
            }
            return new AccessState(true, player.hasPermission("fugu.minion.admin"));
        }

        @Override
        public String toggle(UUID playerId, boolean force) {
            return plugin.toggle(playerId, force);
        }

        @Override
        public String runNow() {
            return plugin.runNow();
        }

        @Override
        public boolean isAutoSellEnabled(UUID playerId) {
            return plugin.book().enabled(playerId);
        }

        @Override
        public long spentTodayMinor(UUID playerId) {
            return plugin.book().spent(playerId, MinionDay.dayKey(Instant.now()));
        }

        @Override
        public long capCoins() {
            return plugin.capCoins();
        }

        @Override
        public int intervalMinutes() {
            return plugin.intervalMinutes();
        }

        @Override
        public MinionPriceMath.ShopRates rates() {
            return ShopRatesReader.rates(plugin);
        }

        @Override
        public boolean panelActionsEnabled() {
            return plugin.overhaulFlags().panelActionsEnabled();
        }

        @Override
        public OverhaulPanelData overhaulData(UUID playerId) {
            return plugin.overhaulPanelData(playerId);
        }

        @Override
        public long companionSessionGeneration(UUID playerId) {
            return plugin.companionSessionGeneration(playerId);
        }

        @Override
        public boolean companionVerified(UUID playerId) {
            return plugin.companionVerified(playerId);
        }

        @Override
        public TokenDispatch dispatchToken(UUID playerId, PanelTokens.TokenEntry entry) {
            return plugin.dispatchOverhaulToken(playerId, entry);
        }
    }
}
