package dev.fugu.crafting;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

/** Inline companion panel provider for {@code craftlevel}. */
public final class CraftingHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "craftlevel";
    public static final String ACT_TAB_STATUS = "tab_status";
    public static final String ACT_TAB_GUIDE = "tab_guide";
    public static final String ACT_OPEN_GUI = "open_gui";
    static final String PANEL_TITLE = "作業台レベル・付け直し";
    private static final int MAX_TRACKED_PLAYERS = 2048;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    enum Tab {
        STATUS,
        GUIDE
    }

    interface Runtime {
        boolean isEnabled();

        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        boolean isOnline(UUID playerId);

        int craftCount(UUID playerId);

        /** Opens the reroll GUI on the main thread; false when the GUI is unavailable. */
        boolean openCraftGui(UUID playerId);
    }

    private final Runtime runtime;
    private final CraftTables tables;
    private final Map<UUID, Tab> tabByPlayer = new ConcurrentHashMap<>();

    public CraftingHubPanelProvider(
            FuguCraftingPlugin plugin, CraftTables tables, PlayerCraftProgress progress, CraftGui craftGui) {
        this(
                new PluginRuntime(
                        Objects.requireNonNull(plugin, "plugin"),
                        Objects.requireNonNull(progress, "progress"),
                        craftGui),
                Objects.requireNonNull(tables, "tables"));
    }

    CraftingHubPanelProvider(Runtime runtime, CraftTables tables) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.tables = Objects.requireNonNull(tables, "tables");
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
        tabByPlayer.remove(event.getPlayer().getUniqueId());
    }

    public void clearState() {
        tabByPlayer.clear();
    }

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
        if (isAction && request.hasAction()) {
            String action = request.actionId();
            if (ACT_TAB_STATUS.equals(action)) {
                tabByPlayer.remove(playerId);
            } else if (ACT_TAB_GUIDE.equals(action)) {
                if (tabByPlayer.size() > MAX_TRACKED_PLAYERS && !tabByPlayer.containsKey(playerId)) {
                    tabByPlayer.clear();
                }
                tabByPlayer.put(playerId, Tab.GUIDE);
            } else if (ACT_OPEN_GUI.equals(action)) {
                if (runtime.openCraftGui(playerId)) {
                    notice = "付け直し台を開きました";
                    noticeTone = HubPanelView.TONE_OK;
                } else {
                    notice = "付け直し台を開けませんでした";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            }
        }
        Tab tab = tabByPlayer.getOrDefault(playerId, Tab.STATUS);
        int count = runtime.craftCount(playerId);
        return buildView(count, tables, tab, notice, noticeTone);
    }

    static HubPanelView buildView(int craftCount, CraftTables tables, Tab tab) {
        return buildView(craftCount, tables, tab, "", HubPanelView.TONE_INFO);
    }

    static HubPanelView buildView(
            int craftCount, CraftTables tables, Tab tab, String notice, String noticeTone) {
        int[] thresholds = tables.thresholds();
        int level = CraftLevel.level(craftCount, thresholds);
        int toNext = CraftLevel.craftsToNext(craftCount, thresholds);
        double[] weights = tables.weightsFor(level);
        double totalWeight = 0.0;
        for (double w : weights) {
            totalWeight += Math.max(0.0, w);
        }
        if (totalWeight <= 0.0) {
            totalWeight = 1.0;
        }

        String levelValue = level >= 5 ? "Lv.5 (最大)" : "Lv." + level;
        String nextValue = level >= 5 ? "最大達成" : "あと " + toNext + " 個";
        double legendaryPct = (weights[Rarity.LEGENDARY.ordinal()] / totalWeight) * 100.0;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "作業台レベル", levelValue, level >= 5 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("累計クラフト", craftCount + " 個", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "次レベルまで", nextValue, level >= 5 ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric(
                                "レジェンド率",
                                String.format(Locale.ROOT, "%.1f%%", legendaryPct),
                                HubPanelView.TONE_OK));

        List<HubPanelView.Section> sections = new ArrayList<>();
        if (tab == Tab.GUIDE) {
            sections.add(
                    new HubPanelView.Section(
                            "基本ルール・金床継承",
                            List.of(
                                    new HubPanelView.Row(
                                            "基本仕様",
                                            "付加 1〜2 個",
                                            "作業台で道具・武器・防具を作るとレアリティと付加効果が付く（同じ効果は重複なし）",
                                            HubPanelView.TONE_INFO),
                                    new HubPanelView.Row(
                                            "レベル効果",
                                            "作るほど上昇",
                                            "作るほど作業台レベルが上がり、高いレアリティが出やすくなる",
                                            HubPanelView.TONE_OK),
                                    new HubPanelView.Row(
                                            "金床継承ルール",
                                            "左側アイテム優先",
                                            "金床では左側の付加が残る（修繕や改名でも左側の付加効果を引き継ぐ）",
                                            HubPanelView.TONE_WARN))));

            List<HubPanelView.Row> affixRows = new ArrayList<>();
            for (AffixKind kind : AffixKind.values()) {
                affixRows.add(
                        new HubPanelView.Row(
                                CraftTexts.affixName(kind),
                                tables.percent(kind, Rarity.COMMON) + "〜" + tables.percent(kind, Rarity.LEGENDARY) + "%",
                                affixGuideText(kind) + " / 各レアリティ: " + affixPercentSummary(tables, kind),
                                HubPanelView.TONE_INFO));
            }
            sections.add(new HubPanelView.Section(AffixKind.values().length + "種の付加効果", affixRows));

            List<HubPanelView.Row> rarityRows = new ArrayList<>();
            for (Rarity rarity : Rarity.values()) {
                double pct = (weights[rarity.ordinal()] / totalWeight) * 100.0;
                String slotText = tables.slots(rarity) + "枠";
                if (rarity == Rarity.RARE) {
                    slotText += " (" + Math.round(tables.rareSecondSlotChance() * 100.0) + "%で2枠)";
                }
                rarityRows.add(
                        new HubPanelView.Row(
                                CraftTexts.rarityName(rarity),
                                String.format(Locale.ROOT, "%.1f%%", pct),
                                "付加枠数: " + slotText,
                                rarity == Rarity.LEGENDARY || rarity == Rarity.EPIC
                                        ? HubPanelView.TONE_OK
                                        : HubPanelView.TONE_INFO));
            }
            sections.add(new HubPanelView.Section("レアリティ確率・枠数", rarityRows));
        } else {
            List<HubPanelView.Row> statusRows = new ArrayList<>();
            statusRows.add(
                    new HubPanelView.Row(
                            "現在レベル",
                            levelValue,
                            level >= 5 ? "最高レベルに到達しています" : "Lv." + (level + 1) + " まであと " + toNext + " 個",
                            level >= 5 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
            statusRows.add(
                    new HubPanelView.Row(
                            "累計クラフト数",
                            craftCount + " 個",
                            "作業台で付加対象アイテムを作った合計数",
                            HubPanelView.TONE_INFO));
            for (int i = 0; i < thresholds.length; i++) {
                boolean reached = level >= (i + 1);
                statusRows.add(
                        new HubPanelView.Row(
                                "Lv." + (i + 1) + " 到達条件",
                                thresholds[i] + " 個〜",
                                reached ? "到達済み" : "あと " + Math.max(0, thresholds[i] - craftCount) + " 個",
                                reached ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
            }
            sections.add(new HubPanelView.Section("進捗・レベル条件", statusRows));

            List<HubPanelView.Row> rateRows = new ArrayList<>();
            for (Rarity rarity : Rarity.values()) {
                double pct = (weights[rarity.ordinal()] / totalWeight) * 100.0;
                rateRows.add(
                        new HubPanelView.Row(
                                CraftTexts.rarityName(rarity),
                                String.format(Locale.ROOT, "%.1f%%", pct),
                                "現在Lv." + level + " での抽選率（付加 " + tables.slots(rarity) + "枠）",
                                HubPanelView.TONE_INFO));
            }
            sections.add(new HubPanelView.Section("現在レベルのレアリティ確率", rateRows));
        }

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACT_TAB_STATUS,
                                "進捗・レベル",
                                tab == Tab.STATUS ? HubPanelView.STYLE_PRIMARY : HubPanelView.STYLE_SECONDARY,
                                tab != Tab.STATUS),
                        new HubPanelView.Action(
                                ACT_TAB_GUIDE,
                                "付加・金床ガイド",
                                tab == Tab.GUIDE ? HubPanelView.STYLE_PRIMARY : HubPanelView.STYLE_SECONDARY,
                                tab != Tab.GUIDE),
                        new HubPanelView.Action(
                                ACT_OPEN_GUI, "付け直し台を開く", HubPanelView.STYLE_PRIMARY, true));

        return new HubPanelView(
                ENTRY_ID,
                PANEL_TITLE,
                tab == Tab.GUIDE ? "付加効果・レアリティ・金床継承ガイド" : "作業台クラフトの進捗とレアリティ確率",
                levelValue,
                level >= 5 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                metrics,
                sections,
                actions,
                notice == null ? "" : notice,
                noticeTone == null ? HubPanelView.TONE_INFO : noticeTone,
                false);
    }

    static String affixGuideText(AffixKind kind) {
        return CraftTexts.affixTargets(kind) + "。" + CraftTexts.affixDescription(kind);
    }

    static String affixPercentSummary(CraftTables tables, AffixKind kind) {
        return tables.percent(kind, Rarity.COMMON)
                + "/"
                + tables.percent(kind, Rarity.UNCOMMON)
                + "/"
                + tables.percent(kind, Rarity.RARE)
                + "/"
                + tables.percent(kind, Rarity.EPIC)
                + "/"
                + tables.percent(kind, Rarity.LEGENDARY)
                + "%";
    }

    private static HubPanelView offlineView() {
        return HubPanelView.message(
                ENTRY_ID,
                PANEL_TITLE,
                "作業台のレベルを確認",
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
                "作業台レベル",
                "状態",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static final class PluginRuntime implements Runtime {
        private final FuguCraftingPlugin plugin;
        private final PlayerCraftProgress progress;
        private final CraftGui craftGui;

        PluginRuntime(FuguCraftingPlugin plugin, PlayerCraftProgress progress, CraftGui craftGui) {
            this.plugin = plugin;
            this.progress = progress;
            this.craftGui = craftGui;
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
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline();
        }

        @Override
        public int craftCount(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player == null ? 0 : progress.count(player);
        }

        @Override
        public boolean openCraftGui(UUID playerId) {
            if (craftGui == null) {
                return false;
            }
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return false;
            }
            craftGui.openMain(player);
            return true;
        }
    }
}
