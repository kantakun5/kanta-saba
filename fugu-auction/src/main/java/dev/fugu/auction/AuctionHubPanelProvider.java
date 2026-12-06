package dev.fugu.auction;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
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

/** Inline companion panel provider for {@code auction}. */
public final class AuctionHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "auction";
    public static final String PERMISSION = "fugu.auction.use";

    public static final String ACT_REQ_SELL = "req_sell";
    public static final String ACT_CONFIRM_SELL = "confirm_sell";
    public static final String ACT_CANCEL_CONFIRM = "cancel_confirm";
    public static final String ACT_JOIN = "join_auction";
    public static final String ACT_REQ_CANCEL = "req_cancel";
    public static final String ACT_CONFIRM_CANCEL = "confirm_cancel";
    public static final String ACT_BID_PLUS_10 = "bid_plus_10";
    public static final String ACT_BID_PLUS_100 = "bid_plus_100";
    public static final String ACT_BID_PLUS_1000 = "bid_plus_1000";
    public static final String ACT_BID_CUSTOM = "bid_custom";

    private static final int MAX_TRACKED_PLAYERS = 2048;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    record PendingSell(String amountText, long minMinor, String itemDesc) {}

    record PendingCancel(UUID lotId) {}

    interface Runtime {
        boolean isEnabled();

        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        boolean isOnlineAndPermitted(UUID playerId);

        boolean isOnline(UUID playerId);

        AuctionService.StatusSnapshot snapshot(UUID playerId);

        String mainHandDesc(UUID playerId);

        String mainHandRejectReason(UUID playerId);

        AuctionService.ActionOutcome sell(UUID playerId, String amountText);

        AuctionService.ActionOutcome join(UUID playerId);

        AuctionService.ActionOutcome cancel(UUID playerId);

        AuctionService.ActionOutcome bid(UUID playerId, long minor);
    }

    private final Runtime runtime;
    private final Map<UUID, PendingSell> pendingSellByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, PendingCancel> pendingCancelByPlayer = new ConcurrentHashMap<>();

    public AuctionHubPanelProvider(FuguAuctionPlugin plugin, AuctionService service) {
        this(new PluginRuntime(Objects.requireNonNull(plugin, "plugin"), Objects.requireNonNull(service, "service")));
    }

    AuctionHubPanelProvider(Runtime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED;
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        return dispatch(request, false);
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        return dispatch(request, true);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        pendingSellByPlayer.remove(id);
        pendingCancelByPlayer.remove(id);
    }

    public void clearState() {
        pendingSellByPlayer.clear();
        pendingCancelByPlayer.clear();
    }

    private CompletableFuture<HubPanelView> dispatch(HubPanelRequest request, boolean isAction) {
        if (!runtime.isEnabled()) {
            return CompletableFuture.completedFuture(stoppedView(request.entryId()));
        }
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        Runnable task = () -> future.complete(handleOnMain(request, isAction));
        if (runtime.isPrimaryThread()) {
            task.run();
            return future;
        }
        try {
            runtime.runOnMain(task);
        } catch (RuntimeException ex) {
            future.complete(stoppedView(request.entryId()));
        }
        return future;
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        if (!ENTRY_ID.equals(request.entryId())) {
            return HubPanelView.message(
                    request.entryId(),
                    "オークション",
                    "",
                    "不明",
                    HubPanelView.TONE_WARN,
                    "エラー",
                    "未対応項目",
                    request.entryId(),
                    "この項目はサポートされていません");
        }
        UUID playerId = request.playerId();
        if (!runtime.isOnline(playerId)) {
            return offlineView();
        }
        if (!runtime.isOnlineAndPermitted(playerId)) {
            return permissionDeniedView();
        }
        AuctionService.StatusSnapshot snap = runtime.snapshot(playerId);
        if (snap.phase() != AuctionService.PhaseView.IDLE) {
            pendingSellByPlayer.remove(playerId);
        }
        if (snap.phase() != AuctionService.PhaseView.JOINING || !snap.callerIsSeller()) {
            pendingCancelByPlayer.remove(playerId);
        }

        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDash = false;

        if (isAction && request.hasAction()) {
            String action = request.actionId();
            if (ACT_CANCEL_CONFIRM.equals(action)) {
                pendingSellByPlayer.remove(playerId);
                pendingCancelByPlayer.remove(playerId);
                notice = "確認をキャンセルしました";
                noticeTone = HubPanelView.TONE_INFO;
            } else if (snap.phase() == AuctionService.PhaseView.IDLE) {
                ActionResult res = handleIdleAction(playerId, snap, action, request.input());
                notice = res.notice();
                noticeTone = res.tone();
                refreshDash = res.refreshDash();
                snap = runtime.snapshot(playerId);
            } else if (snap.phase() == AuctionService.PhaseView.JOINING) {
                ActionResult res = handleJoiningAction(playerId, snap, action);
                notice = res.notice();
                noticeTone = res.tone();
                refreshDash = res.refreshDash();
                snap = runtime.snapshot(playerId);
            } else if (snap.phase() == AuctionService.PhaseView.BIDDING) {
                ActionResult res = handleBiddingAction(playerId, snap, action, request.input());
                notice = res.notice();
                noticeTone = res.tone();
                refreshDash = res.refreshDash();
                snap = runtime.snapshot(playerId);
            } else {
                notice = "精算中のため操作できません";
                noticeTone = HubPanelView.TONE_WARN;
            }
        }

        return buildView(
                snap,
                runtime.mainHandDesc(playerId),
                runtime.mainHandRejectReason(playerId),
                pendingSellByPlayer.get(playerId),
                pendingCancelByPlayer.get(playerId),
                notice,
                noticeTone,
                refreshDash);
    }

    private record ActionResult(String notice, String tone, boolean refreshDash) {}

    private ActionResult handleIdleAction(
            UUID playerId, AuctionService.StatusSnapshot snap, String action, String rawInput) {
        String handDesc = runtime.mainHandDesc(playerId);
        String reject = runtime.mainHandRejectReason(playerId);
        if (ACT_REQ_SELL.equals(action)) {
            if (reject != null) {
                pendingSellByPlayer.remove(playerId);
                return new ActionResult(reject, HubPanelView.TONE_WARN, false);
            }
            String trimmed = rawInput == null ? "" : rawInput.trim();
            if (AuctionLogic.parseMajor(trimmed) == null) {
                return new ActionResult("最低入札額は半角整数で入力してください（例: 100）", HubPanelView.TONE_WARN, false);
            }
            Long minor = AuctionLogic.parseBidMinor(trimmed, snap.scale(), snap.maxMinor());
            if (minor == null) {
                return new ActionResult(
                        "上限は " + AuctionLogic.formatBidCoins(snap.maxMinor(), snap.scale()) + " です",
                        HubPanelView.TONE_WARN,
                        false);
            }
            boundMap(pendingSellByPlayer, playerId);
            pendingSellByPlayer.put(playerId, new PendingSell(trimmed, minor, handDesc));
            return new ActionResult(
                    "出品内容を確認して「出品を確定する」を押してください", HubPanelView.TONE_WARN, false);
        }
        if (ACT_CONFIRM_SELL.equals(action)) {
            PendingSell pending = pendingSellByPlayer.remove(playerId);
            if (pending == null) {
                return new ActionResult("先に出品確認を開始してください", HubPanelView.TONE_WARN, false);
            }
            if (reject != null) {
                return new ActionResult(reject, HubPanelView.TONE_WARN, false);
            }
            if (!pending.itemDesc().equals(handDesc)) {
                return new ActionResult(
                        "手持ちアイテムが変更されたため中止しました。再度入力してください",
                        HubPanelView.TONE_WARN,
                        false);
            }
            AuctionService.ActionOutcome outcome = runtime.sell(playerId, pending.amountText());
            return new ActionResult(
                    outcome.message(),
                    outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                    outcome.ok());
        }
        return new ActionResult("この状態では実行できない操作です", HubPanelView.TONE_WARN, false);
    }

    private ActionResult handleJoiningAction(
            UUID playerId, AuctionService.StatusSnapshot snap, String action) {
        if (ACT_JOIN.equals(action)) {
            AuctionService.ActionOutcome outcome = runtime.join(playerId);
            return new ActionResult(
                    outcome.message(),
                    outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                    false);
        }
        if (ACT_REQ_CANCEL.equals(action)) {
            if (!snap.callerIsSeller()) {
                return new ActionResult("出品者のみ取り消せます", HubPanelView.TONE_WARN, false);
            }
            boundMap(pendingCancelByPlayer, playerId);
            pendingCancelByPlayer.put(playerId, new PendingCancel(snap.lotId()));
            return new ActionResult(
                    "本当に取り消す場合は「取消を確定」を押してください", HubPanelView.TONE_WARN, false);
        }
        if (ACT_CONFIRM_CANCEL.equals(action)) {
            PendingCancel pending = pendingCancelByPlayer.remove(playerId);
            if (pending == null || snap.lotId() == null || !pending.lotId().equals(snap.lotId())) {
                return new ActionResult("取消対象が見つかりませんでした", HubPanelView.TONE_WARN, false);
            }
            AuctionService.ActionOutcome outcome = runtime.cancel(playerId);
            return new ActionResult(
                    outcome.message(),
                    outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                    false);
        }
        return new ActionResult("この状態では実行できない操作です", HubPanelView.TONE_WARN, false);
    }

    private ActionResult handleBiddingAction(
            UUID playerId, AuctionService.StatusSnapshot snap, String action, String rawInput) {
        long targetMinor;
        if (ACT_BID_PLUS_10.equals(action)) {
            targetMinor = incrementalBidMinor(snap, 10L);
        } else if (ACT_BID_PLUS_100.equals(action)) {
            targetMinor = incrementalBidMinor(snap, 100L);
        } else if (ACT_BID_PLUS_1000.equals(action)) {
            targetMinor = incrementalBidMinor(snap, 1_000L);
        } else if (ACT_BID_CUSTOM.equals(action)) {
            String trimmed = rawInput == null ? "" : rawInput.trim();
            if (AuctionLogic.parseMajor(trimmed) == null) {
                return new ActionResult("入札額は半角整数で入力してください（例: 250）", HubPanelView.TONE_WARN, false);
            }
            Long parsed = AuctionLogic.parseBidMinor(trimmed, snap.scale(), snap.maxMinor());
            if (parsed == null) {
                return new ActionResult(
                        "上限は " + AuctionLogic.formatBidCoins(snap.maxMinor(), snap.scale()) + " です",
                        HubPanelView.TONE_WARN,
                        false);
            }
            targetMinor = parsed;
        } else {
            return new ActionResult("この状態では実行できない操作です", HubPanelView.TONE_WARN, false);
        }
        AuctionService.ActionOutcome outcome = runtime.bid(playerId, targetMinor);
        return new ActionResult(
                outcome.message(),
                outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                outcome.ok());
    }

    static long incrementalBidMinor(AuctionService.StatusSnapshot snap, long deltaMajor) {
        long deltaMinor = AuctionLogic.toMinor(deltaMajor, snap.scale());
        long base = snap.highMinor() > 0L ? snap.highMinor() : snap.minMinor();
        try {
            return Math.addExact(base, deltaMinor);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    static HubPanelView buildView(
            AuctionService.StatusSnapshot snap,
            String mainHandDesc,
            String mainHandRejectReason,
            PendingSell pendingSell,
            PendingCancel pendingCancel,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        if (snap.phase() == AuctionService.PhaseView.IDLE) {
            boolean canSell = mainHandRejectReason == null;
            List<HubPanelView.Metric> metrics =
                    List.of(
                            new HubPanelView.Metric("状態", "出品待ち", HubPanelView.TONE_INFO),
                            new HubPanelView.Metric(
                                    "手持ち", mainHandDesc == null || mainHandDesc.isBlank() ? "なし" : mainHandDesc,
                                    canSell ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                            new HubPanelView.Metric(
                                    "上限額", AuctionLogic.formatBidCoins(snap.maxMinor(), snap.scale()), HubPanelView.TONE_INFO));

            List<HubPanelView.Row> rows = new ArrayList<>();
            rows.add(
                    new HubPanelView.Row(
                            "メインハンド",
                            mainHandDesc == null || mainHandDesc.isBlank() ? "なし" : mainHandDesc,
                            canSell ? "出品可能なアイテムです" : mainHandRejectReason,
                            canSell ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
            rows.add(
                    new HubPanelView.Row(
                            "出品方法",
                            "下の欄に最低入札額を入力",
                            "最低額を入力し「出品する」→ 確認で即出品されます",
                            HubPanelView.TONE_INFO));

            List<HubPanelView.Section> sections = new ArrayList<>();
            sections.add(new HubPanelView.Section("新規出品", rows));

            List<HubPanelView.Action> actions;
            HubPanelView.Input input;
            if (pendingSell != null) {
                sections.add(
                        new HubPanelView.Section(
                                "出品確認",
                                List.of(
                                        new HubPanelView.Row(
                                                "対象アイテム",
                                                pendingSell.itemDesc(),
                                                "確定するとアイテムを一時預かりします",
                                                HubPanelView.TONE_WARN),
                                        new HubPanelView.Row(
                                                "最低入札額",
                                                AuctionLogic.formatBidCoins(pendingSell.minMinor(), snap.scale()),
                                                "告知後に自動で入札受付が始まります",
                                                HubPanelView.TONE_WARN))));
                actions =
                        List.of(
                                new HubPanelView.Action(
                                        ACT_CONFIRM_SELL, "出品を確定する", HubPanelView.STYLE_PRIMARY, canSell),
                                new HubPanelView.Action(
                                        ACT_CANCEL_CONFIRM, "やめる", HubPanelView.STYLE_SECONDARY, true));
                input =
                        new HubPanelView.Input(
                                "最低入札額（例: 100）", pendingSell.amountText(), HubPanelView.Input.MODE_NUMBER, 16);
            } else {
                actions =
                        List.of(
                                new HubPanelView.Action(
                                        ACT_REQ_SELL, "出品する（確認へ）", HubPanelView.STYLE_PRIMARY, canSell));
                input =
                        new HubPanelView.Input(
                                "最低入札額（例: 100）", "", HubPanelView.Input.MODE_NUMBER, 16);
            }

            return new HubPanelView(
                    ENTRY_ID,
                    "オークション",
                    "手持ちアイテムを出品・入札できます",
                    "出品なし",
                    HubPanelView.TONE_INFO,
                    metrics,
                    sections,
                    actions,
                    notice,
                    noticeTone,
                    refreshDashboard,
                    input);
        }

        if (snap.phase() == AuctionService.PhaseView.JOINING) {
            String remainClock = AuctionLogic.formatClock(snap.remainMs());
            String minCoins = AuctionLogic.formatBidCoins(snap.minMinor(), snap.scale());
            List<HubPanelView.Metric> metrics =
                    List.of(
                            new HubPanelView.Metric("状態", "参加受付中", HubPanelView.TONE_OK),
                            new HubPanelView.Metric("最低額", minCoins, HubPanelView.TONE_INFO),
                            new HubPanelView.Metric("開始まで", remainClock, HubPanelView.TONE_WARN),
                            new HubPanelView.Metric("参加者", snap.participantCount() + "人", HubPanelView.TONE_INFO));

            List<HubPanelView.Row> rows =
                    List.of(
                            new HubPanelView.Row("出品物", snap.itemName(), "出品者: " + snap.sellerName(), HubPanelView.TONE_OK),
                            new HubPanelView.Row("最低入札額", minCoins, "開始まで " + remainClock, HubPanelView.TONE_INFO),
                            new HubPanelView.Row(
                                    "参加状況",
                                    snap.callerIsSeller() ? "あなたは出品者" : (snap.callerJoined() ? "参加済み" : "未参加"),
                                    "現在 " + snap.participantCount() + "人参加中",
                                    snap.callerJoined() || snap.callerIsSeller() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));

            List<HubPanelView.Section> sections = new ArrayList<>();
            sections.add(new HubPanelView.Section("告知中のオークション", rows));

            List<HubPanelView.Action> actions;
            if (snap.callerIsSeller()) {
                if (pendingCancel != null && snap.lotId() != null && snap.lotId().equals(pendingCancel.lotId())) {
                    sections.add(
                            new HubPanelView.Section(
                                    "取消確認",
                                    List.of(
                                            new HubPanelView.Row(
                                                    "確認",
                                                    snap.itemName() + " の出品を取り消します",
                                                    "アイテムはインベントリ（満杯時は受取保管）に戻ります",
                                                    HubPanelView.TONE_DANGER))));
                    actions =
                            List.of(
                                    new HubPanelView.Action(ACT_CONFIRM_CANCEL, "取消を確定", HubPanelView.STYLE_DANGER, true),
                                    new HubPanelView.Action(ACT_CANCEL_CONFIRM, "戻る", HubPanelView.STYLE_SECONDARY, true));
                } else {
                    actions =
                            List.of(
                                    new HubPanelView.Action(ACT_REQ_CANCEL, "出品を取り消す", HubPanelView.STYLE_DANGER, true));
                }
            } else {
                actions =
                        List.of(
                                new HubPanelView.Action(
                                        ACT_JOIN,
                                        snap.callerJoined() ? "参加済み" : "参加する",
                                        HubPanelView.STYLE_PRIMARY,
                                        !snap.callerJoined()));
            }

            return new HubPanelView(
                    ENTRY_ID,
                    "オークション",
                    "入札開始前に参加ボタンを押してください",
                    "参加受付中",
                    HubPanelView.TONE_OK,
                    metrics,
                    sections,
                    actions,
                    notice,
                    noticeTone,
                    refreshDashboard,
                    null);
        }

        if (snap.phase() == AuctionService.PhaseView.BIDDING) {
            String remainClock = AuctionLogic.formatClock(snap.remainMs());
            String minCoins = AuctionLogic.formatBidCoins(snap.minMinor(), snap.scale());
            String highText =
                    snap.highMinor() > 0L
                            ? AuctionLogic.formatBidCoins(snap.highMinor(), snap.scale())
                            : "入札なし";
            String highWho = snap.highMinor() > 0L ? snap.highBidderName() : "-";

            List<HubPanelView.Metric> metrics =
                    List.of(
                            new HubPanelView.Metric("状態", "入札中", HubPanelView.TONE_OK),
                            new HubPanelView.Metric("現在最高額", highText, HubPanelView.TONE_OK),
                            new HubPanelView.Metric("最高入札者", highWho, HubPanelView.TONE_INFO),
                            new HubPanelView.Metric("残り時間", remainClock, HubPanelView.TONE_WARN));

            List<HubPanelView.Row> rows =
                    List.of(
                            new HubPanelView.Row("出品物", snap.itemName(), "出品者: " + snap.sellerName(), HubPanelView.TONE_INFO),
                            new HubPanelView.Row("最低額 / 最高額", minCoins + " / " + highText, "最高入札者: " + highWho, HubPanelView.TONE_OK),
                            new HubPanelView.Row(
                                    "参加状態",
                                    snap.callerIsSeller() ? "出品者（入札不可）" : (snap.callerJoined() ? "参加中（入札可）" : "未参加（入札不可）"),
                                    "残り " + remainClock + "（残り10秒以内の入札で+15秒延長）",
                                    snap.callerJoined() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));

            boolean canBid = snap.callerJoined() && !snap.callerIsSeller();
            List<HubPanelView.Action> actions;
            HubPanelView.Input input = null;
            if (canBid) {
                actions =
                        List.of(
                                new HubPanelView.Action(ACT_BID_PLUS_10, "+10 入札", HubPanelView.STYLE_SECONDARY, true),
                                new HubPanelView.Action(ACT_BID_PLUS_100, "+100 入札", HubPanelView.STYLE_SECONDARY, true),
                                new HubPanelView.Action(ACT_BID_PLUS_1000, "+1,000 入札", HubPanelView.STYLE_PRIMARY, true),
                                new HubPanelView.Action(ACT_BID_CUSTOM, "入力額で入札", HubPanelView.STYLE_PRIMARY, true));
                input =
                        new HubPanelView.Input(
                                "入札額（整数コイン）", "", HubPanelView.Input.MODE_NUMBER, 16);
            } else {
                actions = List.of();
            }

            return new HubPanelView(
                    ENTRY_ID,
                    "オークション",
                    "ボタンまたは入力額でそのまま入札できます",
                    "入札中",
                    HubPanelView.TONE_OK,
                    metrics,
                    List.of(new HubPanelView.Section("進行中の入札", rows)),
                    actions,
                    notice,
                    noticeTone,
                    refreshDashboard,
                    input);
        }

        return HubPanelView.message(
                ENTRY_ID,
                "オークション",
                "精算処理中",
                "精算中",
                HubPanelView.TONE_WARN,
                "精算中",
                "対象アイテム",
                snap.itemName(),
                "まもなく精算が完了します");
    }

    private static <K, V> void boundMap(Map<K, V> map, K key) {
        if (map.size() > MAX_TRACKED_PLAYERS && !map.containsKey(key)) {
            map.clear();
        }
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "オークション",
                "出品・入札で売買",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERMISSION,
                "オークションを利用する権限がありません");
    }

    private static HubPanelView offlineView() {
        return HubPanelView.message(
                ENTRY_ID,
                "オークション",
                "出品・入札で売買",
                "オフライン",
                HubPanelView.TONE_WARN,
                "状態",
                "オフラインです",
                "-",
                "オンライン中に再度お試しください");
    }

    private static HubPanelView stoppedView(String entryId) {
        return HubPanelView.message(
                entryId,
                "オークション",
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "オークション",
                "状態",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static final class PluginRuntime implements Runtime {
        private final FuguAuctionPlugin plugin;
        private final AuctionService service;

        PluginRuntime(FuguAuctionPlugin plugin, AuctionService service) {
            this.plugin = plugin;
            this.service = service;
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
        public void runOnMain(Runnable task) {
            Bukkit.getScheduler().runTask(plugin, task);
        }

        @Override
        public boolean isOnlineAndPermitted(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission(PERMISSION);
        }

        @Override
        public boolean isOnline(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline();
        }

        @Override
        public AuctionService.StatusSnapshot snapshot(UUID playerId) {
            return service.statusSnapshot(playerId);
        }

        @Override
        public String mainHandDesc(UUID playerId) {
            return service.describeMainHand(Bukkit.getPlayer(playerId));
        }

        @Override
        public String mainHandRejectReason(UUID playerId) {
            return service.mainHandRejectReason(Bukkit.getPlayer(playerId));
        }

        @Override
        public AuctionService.ActionOutcome sell(UUID playerId, String amountText) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return new AuctionService.ActionOutcome(false, "オフラインです");
            }
            return service.sellFromUi(player, amountText);
        }

        @Override
        public AuctionService.ActionOutcome join(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return new AuctionService.ActionOutcome(false, "オフラインです");
            }
            return service.joinFromUi(player);
        }

        @Override
        public AuctionService.ActionOutcome cancel(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return new AuctionService.ActionOutcome(false, "オフラインです");
            }
            return service.cancelFromUi(player);
        }

        @Override
        public AuctionService.ActionOutcome bid(UUID playerId, long minor) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return new AuctionService.ActionOutcome(false, "オフラインです");
            }
            return service.bidFromUi(player, minor);
        }
    }
}
