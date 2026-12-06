package dev.fugu.minion;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.time.Instant;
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

    private final FuguMinionBridgePlugin plugin;
    private final Set<UUID> confirmingRunPlayers = ConcurrentHashMap.newKeySet();

    public MinionHubPanelProvider(FuguMinionBridgePlugin plugin) {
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
        confirmingRunPlayers.remove(event.getPlayer().getUniqueId());
    }

    public void clearState() {
        confirmingRunPlayers.clear();
    }

    private HubPanelView handleOnMain(HubPanelRequest request, String actionId) {
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || !player.hasPermission("fugu.minion.sell")) {
            return permissionDeniedView();
        }

        UUID playerId = player.getUniqueId();
        boolean isAdmin = player.hasPermission("fugu.minion.admin");
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;

        if (actionId != null && !actionId.isEmpty()) {
            switch (actionId) {
                case ACTION_TOGGLE_ON -> {
                    confirmingRunPlayers.remove(playerId);
                    notice = plugin.toggle(playerId, true);
                    noticeTone =
                            MinionTexts.saveFailed().equals(notice)
                                    ? HubPanelView.TONE_DANGER
                                    : HubPanelView.TONE_OK;
                }
                case ACTION_TOGGLE_OFF -> {
                    confirmingRunPlayers.remove(playerId);
                    notice = plugin.toggle(playerId, false);
                    noticeTone =
                            MinionTexts.saveFailed().equals(notice)
                                    ? HubPanelView.TONE_DANGER
                                    : HubPanelView.TONE_INFO;
                }
                case ACTION_RUN_NOW -> {
                    if (!canRunNow(isAdmin)) {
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
                        notice = plugin.runNow();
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

        OwnerBook book = plugin.book();
        boolean enabled = book.enabled(playerId);
        long spentMinor = book.spent(playerId, MinionDay.dayKey(Instant.now()));
        MinionPriceMath.ShopRates rates = ShopRatesReader.rates();
        boolean confirmingRun = isAdmin && confirmingRunPlayers.contains(playerId);
        return buildView(
                        enabled,
                        spentMinor,
                        plugin.capCoins(),
                        plugin.intervalMinutes(),
                        rates,
                        isAdmin,
                        confirmingRun)
                .withNotice(notice, noticeTone, refreshDashboard);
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
            remainingText = "店舗設定未読込";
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
                                ? "FuguServerShop が未接続のためレート読込待ち"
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

    static String formatRatePercent(int sellBps) {
        int whole = sellBps / 100;
        int frac = Math.abs(sellBps % 100);
        if (frac == 0) {
            return whole + "%";
        }
        return whole + "." + (frac < 10 ? "0" : "") + frac + "%";
    }
}
