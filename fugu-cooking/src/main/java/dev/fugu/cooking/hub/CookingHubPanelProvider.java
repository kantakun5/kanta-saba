package dev.fugu.cooking.hub;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.cooking.companion.CookingCompanionBridge;
import dev.fugu.cooking.core.ChefJournalMilestone;
import dev.fugu.cooking.core.CookingRank;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.gui.CookingGui;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

/**
 * Inline Companion {@code /menu} panel provider for {@code entryId = "cooking"} (B-240),
 * modelled on {@code FishingHubPanelProvider}.
 */
public final class CookingHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "cooking";
    public static final String ACT_OPEN_GUI = "open_gui";
    public static final String ACT_OPEN_STUDIO = "open_studio";
    public static final String ACT_OPEN_CLASSIC = "open_classic";
    static final String PANEL_TITLE = "グルメ料理";
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    record SummarySnapshot(
            int rankLevel,
            String rankTitle,
            int discoveredCount,
            int totalDishes,
            String dailySpecialName,
            boolean dailyCompletedToday,
            int journalAchieved,
            int journalTotal,
            String activeTitle) {}

    interface Runtime {
        boolean isEnabled();

        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        boolean isOnline(UUID playerId);

        SummarySnapshot readSummary(UUID playerId);

        boolean openGui(UUID playerId);

        boolean openStudio(UUID playerId);

        boolean openClassic(UUID playerId);
    }

    private final Runtime runtime;

    public CookingHubPanelProvider(
            Plugin plugin,
            CookingDatabase database,
            CookingGui cookingGui,
            CookingCompanionBridge companionBridge) {
        this(new PluginRuntime(
                Objects.requireNonNull(plugin, "plugin"),
                Objects.requireNonNull(database, "database"),
                Objects.requireNonNull(cookingGui, "cookingGui"),
                Objects.requireNonNull(companionBridge, "companionBridge")));
    }

    CookingHubPanelProvider(Runtime runtime) {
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
        Runnable task = () -> {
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
                    request.entryId(), PANEL_TITLE, "", "不明", HubPanelView.TONE_WARN,
                    "エラー", "未対応項目", request.entryId(), "この項目はサポートされていません");
        }
        UUID playerId = request.playerId();
        if (!runtime.isOnline(playerId)) {
            return offlineView();
        }
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (isAction && request.hasAction()) {
            switch (request.actionId()) {
                case ACT_OPEN_GUI -> {
                    if (runtime.openGui(playerId)) {
                        notice = "料理UIを開きました";
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        notice = "料理UIを開けませんでした";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
                case ACT_OPEN_STUDIO -> {
                    if (runtime.openStudio(playerId)) {
                        notice = "見た目スタジオを開きました";
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        notice = "見た目スタジオを開けませんでした";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
                case ACT_OPEN_CLASSIC -> {
                    if (runtime.openClassic(playerId)) {
                        notice = "チェストUIを開きました";
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        notice = "チェストUIを開けませんでした";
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
        return buildView(snap, notice, noticeTone);
    }

    static HubPanelView buildView(SummarySnapshot snap, String notice, String noticeTone) {
        List<HubPanelView.Metric> metrics = List.of(
                new HubPanelView.Metric(
                        "料理人ランク",
                        "Lv." + snap.rankLevel() + " " + snap.rankTitle(),
                        HubPanelView.TONE_INFO),
                new HubPanelView.Metric(
                        "定番図鑑",
                        snap.discoveredCount() + "/" + snap.totalDishes(),
                        snap.discoveredCount() >= snap.totalDishes()
                                ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                new HubPanelView.Metric(
                        "本日まかない",
                        snap.dailySpecialName(),
                        snap.dailyCompletedToday() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                new HubPanelView.Metric(
                        "シェフ手帳",
                        snap.journalAchieved() + "/" + snap.journalTotal(),
                        snap.journalAchieved() >= snap.journalTotal()
                                ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows = new ArrayList<>();
        rows.add(new HubPanelView.Row(
                "本日のまかない",
                snap.dailySpecialName() + (snap.dailyCompletedToday() ? "（達成済み）" : "（未達成）"),
                HubPanelView.TONE_INFO));
        if (!snap.activeTitle().isEmpty()) {
            rows.add(new HubPanelView.Row("称号", snap.activeTitle(), HubPanelView.TONE_OK));
        }

        List<HubPanelView.Action> actions = List.of(
                new HubPanelView.Action(ACT_OPEN_GUI, "料理UIを開く", HubPanelView.STYLE_PRIMARY, true),
                new HubPanelView.Action(ACT_OPEN_STUDIO, "見た目スタジオ", HubPanelView.STYLE_SECONDARY, true),
                new HubPanelView.Action(ACT_OPEN_CLASSIC, "チェストUI", HubPanelView.STYLE_SECONDARY, true));

        return new HubPanelView(
                ENTRY_ID,
                PANEL_TITLE,
                "図鑑40種・AI創作・見た目スタジオ・器具ショップ",
                "Lv." + snap.rankLevel(),
                HubPanelView.TONE_INFO,
                metrics,
                List.of(new HubPanelView.Section("料理人ステータス", rows)),
                actions,
                notice == null ? "" : notice,
                noticeTone == null ? HubPanelView.TONE_INFO : noticeTone,
                false);
    }

    private static HubPanelView offlineView() {
        return HubPanelView.message(
                ENTRY_ID, PANEL_TITLE, "料理の状況を確認", "オフライン", HubPanelView.TONE_WARN,
                "状態", "オフラインです", "-", "オンライン中に再度お試しください");
    }

    private static HubPanelView stoppedView(String entryId) {
        return HubPanelView.message(
                entryId, PANEL_TITLE, "", "停止中", HubPanelView.TONE_WARN,
                "状態", "停止中", "-", "FuguCooking が停止しているため表示できません");
    }

    private static final class PluginRuntime implements Runtime {
        private final Plugin plugin;
        private final CookingDatabase database;
        private final CookingGui cookingGui;
        private final CookingCompanionBridge companionBridge;

        PluginRuntime(
                Plugin plugin, CookingDatabase database, CookingGui cookingGui,
                CookingCompanionBridge companionBridge) {
            this.plugin = plugin;
            this.database = database;
            this.cookingGui = cookingGui;
            this.companionBridge = companionBridge;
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
        public SummarySnapshot readSummary(UUID playerId) {
            long nowMs = System.currentTimeMillis();
            try {
                CookingDatabase.ProfileRow profile = database.getOrCreateProfile(playerId, nowMs);
                CookingRank rank = CookingRank.forLevel(profile.rankLevel());
                int discovered = database.listDexEntries(playerId).size();
                // Daily bonus day is the canonical completion marker.
                boolean dailyDone = DailySpecial.currentDayKey().equals(profile.dailyBonusDay());
                int aiDiscoveries = database.countAiDiscoveriesByPlayer(playerId);
                int journal = ChefJournalMilestone.unlockedFor(
                                ChefJournalMilestone.Axis.AI_DISCOVERIES, aiDiscoveries).size()
                        + ChefJournalMilestone.unlockedFor(
                                ChefJournalMilestone.Axis.THREE_STAR_COOKS, profile.threeStarCooks()).size()
                        + ChefJournalMilestone.unlockedFor(
                                ChefJournalMilestone.Axis.FEAST_HOSPITALITY, profile.feastGuestsServed()).size()
                        + ChefJournalMilestone.unlockedFor(
                                ChefJournalMilestone.Axis.STATION_MASTERY, profile.masteredStations().size()).size();
                return new SummarySnapshot(
                        rank.level(), rank.title(), discovered,
                        dev.fugu.cooking.catalog.DishCatalog.allDishes().size(),
                        DailySpecial.forToday().displayName(), dailyDone,
                        journal, ChefJournalMilestone.values().length,
                        profile.title() == null ? "" : profile.title());
            } catch (SQLException ex) {
                plugin.getLogger().log(Level.WARNING, "cooking hub summary failed", ex);
                return new SummarySnapshot(
                        1, CookingRank.LV1.title(), 0,
                        dev.fugu.cooking.catalog.DishCatalog.allDishes().size(),
                        DailySpecial.forToday().displayName(), false,
                        0, ChefJournalMilestone.values().length, "");
            }
        }

        @Override
        public boolean openGui(UUID playerId) {
            Player p = Bukkit.getPlayer(playerId);
            if (p == null || !p.isOnline()) {
                return false;
            }
            companionBridge.openUi(p, "classic");
            return true;
        }

        @Override
        public boolean openStudio(UUID playerId) {
            Player p = Bukkit.getPlayer(playerId);
            if (p == null || !p.isOnline()) {
                return false;
            }
            companionBridge.openStudio(p, null);
            return true;
        }

        @Override
        public boolean openClassic(UUID playerId) {
            Player p = Bukkit.getPlayer(playerId);
            if (p == null || !p.isOnline()) {
                return false;
            }
            cookingGui.openDex(p);
            return true;
        }
    }
}
