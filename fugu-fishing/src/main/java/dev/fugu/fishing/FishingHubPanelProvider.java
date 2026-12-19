package dev.fugu.fishing;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Inline Companion {@code /menu} panel provider for {@code entryId = "fishing"}.
 */
public final class FishingHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "fishing";
    public static final String ACT_OPEN_GUI = "open_gui";
    public static final String ACT_SELL_ALL = "sell_all";
    public static final String ACT_VOTE_TOURNEY = "vote_tourney";
    public static final String ACT_OPEN_TOURNEY = "open_tourney";
    public static final String ACT_OPEN_CLASSIC = "open_classic";
    static final String PANEL_TITLE = "本格釣り・図鑑・水槽";
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    record SummarySnapshot(
            int discovered,
            int totalSpecies,
            int totalCaught,
            long dailySoldCoins,
            long dailyLimitCoins,
            int inventoryFishCount,
            int displayCount,
            int displayLimit,
            boolean minigameEnabled,
            String titleLabel,
            FishingTournamentService.TourneyStatus tourney) {}

    interface Runtime {
        boolean isEnabled();

        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        boolean isOnline(UUID playerId);

        default String worldName(UUID playerId) {
            return "world";
        }

        SummarySnapshot readSummary(UUID playerId);

        boolean openFishingUi(UUID playerId);

        default boolean openFishingTourney(UUID playerId) {
            return openFishingUi(playerId);
        }

        boolean openClassicGui(UUID playerId);

        FishingGameplayService.OpResult sellAll(UUID playerId);

        FishingTournamentService.VoteOutcome voteTourney(UUID playerId);
    }

    private final Runtime runtime;

    public FishingHubPanelProvider(
            FuguFishingPlugin plugin,
            FishingConfig config,
            FishingDatabase database,
            FishingGameplayService gameplayService,
            FishingTournamentService tourneyService,
            FishDisplayManager displayManager,
            FishingCompanionBridge companionBridge,
            FishingChestGui chestGui) {
        this(
                new PluginRuntime(
                        Objects.requireNonNull(plugin, "plugin"),
                        Objects.requireNonNull(config, "config"),
                        Objects.requireNonNull(database, "database"),
                        Objects.requireNonNull(gameplayService, "gameplayService"),
                        Objects.requireNonNull(tourneyService, "tourneyService"),
                        Objects.requireNonNull(displayManager, "displayManager"),
                        Objects.requireNonNull(companionBridge, "companionBridge"),
                        Objects.requireNonNull(chestGui, "chestGui")));
    }

    FishingHubPanelProvider(Runtime runtime) {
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
        // No per-player cached panel state to leak.
    }

    public void clearState() {}

    private CompletableFuture<HubPanelView> dispatch(HubPanelRequest request, boolean isAction) {
        if (!runtime.isEnabled()) {
            return CompletableFuture.completedFuture(stoppedView(request.entryId()));
        }
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        Runnable task =
                () -> {
                    try {
                        future.complete(handleOnMain(request, isAction));
                    } catch (Throwable t) {
                        future.complete(stoppedView(request.entryId()));
                    }
                };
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
                    PANEL_TITLE,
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
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;
        if (isAction && request.hasAction()) {
            String action = request.actionId();
            boolean inForbiddenWorld = FishDisplayLogic.isForbiddenWorld(runtime.worldName(playerId));
            switch (action) {
                case ACT_OPEN_GUI -> {
                    if (inForbiddenWorld) {
                        notice = "レイド・保護区域では釣り手帳を開けません";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else if (runtime.openFishingUi(playerId)) {
                        notice = "釣り手帳を開きました";
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        notice = "釣り手帳を開けませんでした";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
                case ACT_OPEN_CLASSIC -> {
                    if (inForbiddenWorld) {
                        notice = "レイド・保護区域ではチェストUIを開けません";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else if (runtime.openClassicGui(playerId)) {
                        notice = "54枠チェストUIを開きました";
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        notice = "チェストUIを開けませんでした";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
                case ACT_SELL_ALL -> {
                    if (inForbiddenWorld) {
                        notice = "レイド・保護区域では魚を売却できません";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        var res = runtime.sellAll(playerId);
                        notice = res.message();
                        noticeTone = res.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                        refreshDashboard = res.ok();
                    }
                }
                case ACT_VOTE_TOURNEY -> {
                    if (inForbiddenWorld) {
                        notice = "レイド・保護区域では大会に投票できません";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else {
                        var vote = runtime.voteTourney(playerId);
                        notice = vote.message();
                        noticeTone = vote.accepted() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                    }
                }
                case ACT_OPEN_TOURNEY -> {
                    if (inForbiddenWorld) {
                        notice = "レイド・保護区域では大会画面を開けません";
                        noticeTone = HubPanelView.TONE_WARN;
                    } else if (runtime.openFishingTourney(playerId)) {
                        notice = "大会順位を開きました";
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        notice = "大会順位を開けませんでした";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
                default -> {
                    notice = "未対応の操作です";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            }
        }
        SummarySnapshot snap = runtime.readSummary(playerId);
        return buildView(snap, notice, noticeTone, refreshDashboard);
    }

    static HubPanelView buildView(
            SummarySnapshot snap, String notice, String noticeTone, boolean refreshDashboard) {
        FishingTournamentService.TourneyStatus ts = snap.tourney();
        String tourneyBadge =
                ts.active()
                        ? shortTourneyMode(ts) + " (" + FishingTournamentService.formatMmSs(ts.remainingSec()) + ")"
                        : "待機中 (次 " + FishingTournamentService.formatMmSs(ts.nextAutoSec()) + ")";
        String statusBadge = ts.active() ? "大会開催中" : "図鑑 " + snap.discovered() + "/" + snap.totalSpecies();
        String statusTone = ts.active() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "図鑑",
                                snap.discovered() + "/" + snap.totalSpecies(),
                                snap.discovered() >= snap.totalSpecies() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "本日売却",
                                FishingRodHelper.formatCoins(snap.dailySoldCoins())
                                        + "/"
                                        + FishingRodHelper.formatCoins(snap.dailyLimitCoins()),
                                snap.dailySoldCoins() >= snap.dailyLimitCoins()
                                        ? HubPanelView.TONE_WARN
                                        : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "大会状況",
                                tourneyBadge,
                                ts.active() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "拠点水槽",
                                snap.displayCount() + "/" + snap.displayLimit(),
                                HubPanelView.TONE_INFO));

        List<HubPanelView.Row> statusRows = new ArrayList<>();
        String totalCaughtText =
                snap.titleLabel().isEmpty()
                        ? snap.totalCaught() + " 匹"
                        : snap.totalCaught() + " 匹 [" + snap.titleLabel() + "]";
        statusRows.add(new HubPanelView.Row("累計釣獲", totalCaughtText, HubPanelView.TONE_INFO));
        statusRows.add(new HubPanelView.Row("所持カスタム魚", snap.inventoryFishCount() + " 枠", snap.inventoryFishCount() > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
        statusRows.add(new HubPanelView.Row("引き上げミニゲーム", snap.minigameEnabled() ? "ON" : "OFF", HubPanelView.TONE_INFO));

        List<HubPanelView.Section> sections =
                List.of(new HubPanelView.Section("釣り師ステータス", statusRows));

        HubPanelView.Action tourneyAction =
                ts.active()
                        ? new HubPanelView.Action(ACT_OPEN_TOURNEY, "大会順位を見る", HubPanelView.STYLE_SECONDARY, true)
                        : new HubPanelView.Action(ACT_VOTE_TOURNEY, "大会に投票", HubPanelView.STYLE_SECONDARY, true);

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(ACT_OPEN_GUI, "釣り手帳を開く", HubPanelView.STYLE_PRIMARY, true),
                        new HubPanelView.Action(ACT_SELL_ALL, "魚をまとめて売却", HubPanelView.STYLE_SECONDARY, snap.inventoryFishCount() > 0),
                        tourneyAction,
                        new HubPanelView.Action(ACT_OPEN_CLASSIC, "54枠チェストUI", HubPanelView.STYLE_SECONDARY, true));

        return new HubPanelView(
                ENTRY_ID,
                PANEL_TITLE,
                "67種図鑑・水槽・魚拓・10分大会",
                statusBadge,
                statusTone,
                metrics,
                sections,
                actions,
                notice == null ? "" : notice,
                noticeTone == null ? HubPanelView.TONE_INFO : noticeTone,
                refreshDashboard);
    }

    private static String shortTourneyMode(FishingTournamentService.TourneyStatus ts) {
        return switch (ts.modeId()) {
            case "BIGGEST_SIZE" -> "最大サイズ";
            case "RARITY_POINTS" -> "レアPt";
            case "TARGET_SPECIES" -> "指定魚";
            default -> ts.modeLabel().isBlank() ? "開催中" : ts.modeLabel();
        };
    }

    private static HubPanelView offlineView() {
        return HubPanelView.message(
                ENTRY_ID,
                PANEL_TITLE,
                "釣りの状況を確認",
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
                PANEL_TITLE,
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "状態",
                "停止中",
                "-",
                "FuguFishing が停止しているため表示できません");
    }

    private static final class PluginRuntime implements Runtime {
        private final FuguFishingPlugin plugin;
        private final FishingConfig config;
        private final FishingDatabase database;
        private final FishingGameplayService gameplayService;
        private final FishingTournamentService tourneyService;
        private final FishDisplayManager displayManager;
        private final FishingCompanionBridge companionBridge;
        private final FishingChestGui chestGui;

        PluginRuntime(
                FuguFishingPlugin plugin,
                FishingConfig config,
                FishingDatabase database,
                FishingGameplayService gameplayService,
                FishingTournamentService tourneyService,
                FishDisplayManager displayManager,
                FishingCompanionBridge companionBridge,
                FishingChestGui chestGui) {
            this.plugin = plugin;
            this.config = config;
            this.database = database;
            this.gameplayService = gameplayService;
            this.tourneyService = tourneyService;
            this.displayManager = displayManager;
            this.companionBridge = companionBridge;
            this.chestGui = chestGui;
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
        public boolean isOnline(UUID playerId) {
            Player p = Bukkit.getPlayer(playerId);
            return p != null && p.isOnline();
        }

        @Override
        public String worldName(UUID playerId) {
            Player p = Bukkit.getPlayer(playerId);
            return p == null || p.getWorld() == null ? "" : p.getWorld().getName();
        }

        @Override
        public SummarySnapshot readSummary(UUID playerId) {
            int discovered = 0;
            int totalCaught = 0;
            long soldCoins = 0L;
            try {
                discovered = database.countDiscoveredSpecies(playerId);
                totalCaught = database.countTotalCaught(playerId);
                soldCoins =
                        config.minorToCoins(
                                database.getDailySoldMinor(playerId, FishingDatabase.dayKey(Instant.now())));
            } catch (IOException ignored) {
            }
            Player p = Bukkit.getPlayer(playerId);
            int invFish = p == null ? 0 : gameplayService.listInventoryFish(p).size();
            int dispCount = displayManager.displaysOf(playerId).size();
            var prefs = gameplayService.getPrefs(playerId);
            String title = prefs.titleUnlocked() && prefs.activeTitle() != null ? prefs.activeTitle() : "";
            return new SummarySnapshot(
                    discovered,
                    FishCatalog.TOTAL_SPECIES,
                    totalCaught,
                    soldCoins,
                    config.dailySellLimitCoins(),
                    invFish,
                    dispCount,
                    config.maxDisplaysPerPlayer(),
                    prefs.minigameEnabled(),
                    title,
                    tourneyService.statusFor(playerId));
        }

        @Override
        public boolean openFishingUi(UUID playerId) {
            Player p = Bukkit.getPlayer(playerId);
            if (p == null || !p.isOnline()) {
                return false;
            }
            companionBridge.openUi(p, FishingWireCodec.FishingSnapshot.TAB_DEX);
            return true;
        }

        @Override
        public boolean openFishingTourney(UUID playerId) {
            Player p = Bukkit.getPlayer(playerId);
            if (p == null || !p.isOnline()) {
                return false;
            }
            companionBridge.openUi(p, FishingWireCodec.FishingSnapshot.TAB_TOURNEY);
            return true;
        }

        @Override
        public boolean openClassicGui(UUID playerId) {
            Player p = Bukkit.getPlayer(playerId);
            if (p == null || !p.isOnline()) {
                return false;
            }
            chestGui.open(p, FishingWireCodec.FishingSnapshot.TAB_DEX);
            return true;
        }

        @Override
        public FishingGameplayService.OpResult sellAll(UUID playerId) {
            Player p = Bukkit.getPlayer(playerId);
            if (p == null || !p.isOnline()) {
                return FishingGameplayService.OpResult.warn("オフラインです");
            }
            return gameplayService.sellAll(p);
        }

        @Override
        public FishingTournamentService.VoteOutcome voteTourney(UUID playerId) {
            Player p = Bukkit.getPlayer(playerId);
            if (p == null || !p.isOnline()) {
                return new FishingTournamentService.VoteOutcome(false, false, "オフラインです", 0, 0);
            }
            return tourneyService.voteToStart(p);
        }
    }
}
