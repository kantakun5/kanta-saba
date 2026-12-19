package dev.fugu.crafting;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Inline companion panel provider for {@code craftlevel} (in-menu reroll, progress, and 12-affix guide). */
public final class CraftingHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "craftlevel";
    public static final String ACT_TAB_REROLL = "tab_reroll";
    public static final String ACT_TAB_STATUS = "tab_status";
    public static final String ACT_TAB_GUIDE = "tab_guide";
    public static final String ACT_REROLL_FULL = "reroll_full";
    public static final String ACT_REROLL_KEEP = "reroll_keep";
    public static final String ACT_OPEN_GUI = "open_gui";
    static final String ACT_SELECT_PREFIX = "sel_";
    static final String PANEL_TITLE = "作業台レベル・付け直し";
    private static final int MAX_TRACKED_PLAYERS = 2048;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    enum Tab {
        REROLL,
        STATUS,
        GUIDE
    }

    record GearItem(
            int slot,
            String itemName,
            String materialName,
            AffixRecord record,
            int rerolls,
            boolean mainHand) {}

    record BalanceState(boolean economyAvailable, Optional<Long> balanceMinor) {
        static final BalanceState UNAVAILABLE = new BalanceState(false, Optional.empty());

        BalanceState {
            balanceMinor = balanceMinor == null ? Optional.empty() : balanceMinor;
        }
    }

    interface Runtime {
        boolean isEnabled();

        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        boolean isOnline(UUID playerId);

        int craftCount(UUID playerId);

        /** Opens the 54-slot chest reroll GUI on the main thread; false when unavailable. */
        boolean openCraftGui(UUID playerId, Integer preferredSlot);

        /** Scans storage slots 0..35 for eligible affixed gear. */
        List<GearItem> scanEligibleGear(UUID playerId);

        /** Returns economy availability and current balance in minor units. */
        BalanceState balanceState(UUID playerId);

        /** True when a reroll transaction is currently in-flight for the player. */
        boolean isInFlight(UUID playerId);

        /** True when high-rarity 2-click confirm is pending for player/slot/mode. */
        boolean isConfirmPending(UUID playerId, int slot, RerollMode mode);

        /** Clears pending confirm if player switched selection to a different slot. */
        void clearConfirmIfSlotChanged(UUID playerId, int newSlot);

        /** Clears any pending confirm state for the player unconditionally. */
        void clearConfirm(UUID playerId);

        /** Runs reroll and invokes {@code onComplete} on the main thread. */
        void attemptReroll(
                UUID playerId,
                int slot,
                RerollMode mode,
                Consumer<RerollService.RerollFeedback> onComplete);
    }

    private final Runtime runtime;
    private final CraftTables tables;
    private final RerollConfig rerollConfig;
    private final boolean bossToolsEnabled;
    private final Map<UUID, Tab> tabByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> selectedSlotByPlayer = new ConcurrentHashMap<>();

    public CraftingHubPanelProvider(
            FuguCraftingPlugin plugin,
            CraftTables tables,
            RerollConfig rerollConfig,
            AffixItems items,
            PlayerCraftProgress progress,
            CraftEconomy economy,
            RerollService rerollService,
            CraftGui craftGui) {
        this(plugin, tables, rerollConfig, items, progress, economy, rerollService, craftGui, false);
    }

    public CraftingHubPanelProvider(
            FuguCraftingPlugin plugin,
            CraftTables tables,
            RerollConfig rerollConfig,
            AffixItems items,
            PlayerCraftProgress progress,
            CraftEconomy economy,
            RerollService rerollService,
            CraftGui craftGui,
            boolean bossToolsEnabled) {
        this(
                new PluginRuntime(
                        Objects.requireNonNull(plugin, "plugin"),
                        Objects.requireNonNull(items, "items"),
                        Objects.requireNonNull(progress, "progress"),
                        economy == null ? CraftEconomy.noop() : economy,
                        rerollService,
                        craftGui),
                Objects.requireNonNull(tables, "tables"),
                rerollConfig == null ? RerollConfig.defaults() : rerollConfig,
                bossToolsEnabled);
    }

    CraftingHubPanelProvider(Runtime runtime, CraftTables tables, RerollConfig rerollConfig) {
        this(runtime, tables, rerollConfig, false);
    }

    CraftingHubPanelProvider(
            Runtime runtime, CraftTables tables, RerollConfig rerollConfig, boolean bossToolsEnabled) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.tables = Objects.requireNonNull(tables, "tables");
        this.rerollConfig = rerollConfig == null ? RerollConfig.defaults() : rerollConfig;
        this.bossToolsEnabled = bossToolsEnabled;
    }

    CraftingHubPanelProvider(Runtime runtime, CraftTables tables) {
        this(runtime, tables, RerollConfig.defaults());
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
        UUID playerId = event.getPlayer().getUniqueId();
        tabByPlayer.remove(playerId);
        selectedSlotByPlayer.remove(playerId);
    }

    public void clearState() {
        tabByPlayer.clear();
        selectedSlotByPlayer.clear();
    }

    private CompletableFuture<HubPanelView> dispatch(HubPanelRequest request, boolean isAction) {
        if (!runtime.isEnabled()) {
            return CompletableFuture.completedFuture(stoppedView(request.entryId()));
        }
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        Runnable task =
                () -> {
                    try {
                        handleOnMain(request, isAction, future);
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
        } catch (Throwable ex) {
            future.complete(stoppedView(request.entryId()));
        }
        return future;
    }

    private void handleOnMain(
            HubPanelRequest request, boolean isAction, CompletableFuture<HubPanelView> future) {
        if (!ENTRY_ID.equals(request.entryId())) {
            future.complete(
                    HubPanelView.message(
                            request.entryId(),
                            PANEL_TITLE,
                            "",
                            "不明",
                            HubPanelView.TONE_WARN,
                            "エラー",
                            "未対応項目",
                            request.entryId(),
                            "この項目はサポートされていません"));
            return;
        }
        UUID playerId = request.playerId();
        if (!runtime.isOnline(playerId)) {
            future.complete(offlineView());
            return;
        }

        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (isAction && request.hasAction()) {
            String action = request.actionId();
            if (ACT_TAB_REROLL.equals(action)) {
                tabByPlayer.remove(playerId);
            } else if (ACT_TAB_STATUS.equals(action)) {
                putBounded(tabByPlayer, playerId, Tab.STATUS);
            } else if (ACT_TAB_GUIDE.equals(action)) {
                putBounded(tabByPlayer, playerId, Tab.GUIDE);
            } else if (ACT_OPEN_GUI.equals(action)) {
                Integer preferred = selectedSlotByPlayer.get(playerId);
                if (runtime.openCraftGui(playerId, preferred)) {
                    notice = "チェスト版の付け直し台を開きました";
                    noticeTone = HubPanelView.TONE_OK;
                } else {
                    notice = "付け直し台を開けませんでした";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            } else if (ACT_REROLL_FULL.equals(action) || ACT_REROLL_KEEP.equals(action)) {
                tabByPlayer.remove(playerId);
                RerollMode mode =
                        ACT_REROLL_KEEP.equals(action) ? RerollMode.KEEP_RARITY : RerollMode.FULL;
                handleRerollAction(request.entryId(), playerId, mode, future);
                return;
            } else {
                int parsedSlot = parseSelectSlot(action);
                if (parsedSlot >= 0) {
                    tabByPlayer.remove(playerId);
                    safeClearConfirmIfSlotChanged(playerId, parsedSlot);
                    List<GearItem> eligible = safeScanEligibleGear(playerId);
                    GearItem chosen = findBySlot(eligible, parsedSlot);
                    if (chosen != null) {
                        putBounded(selectedSlotByPlayer, playerId, parsedSlot);
                        notice =
                                "対象を変更しました: "
                                        + chosen.itemName()
                                        + "（"
                                        + slotDisplayLabel(chosen.slot(), chosen.mainHand())
                                        + "）";
                        noticeTone = HubPanelView.TONE_OK;
                    } else {
                        notice = "選択されたスロットに付加効果付きの装備が見つかりません";
                        noticeTone = HubPanelView.TONE_WARN;
                    }
                }
            }
        }

        Tab tab = tabByPlayer.getOrDefault(playerId, Tab.REROLL);
        future.complete(buildCurrentView(playerId, tab, notice, noticeTone, false));
    }

    private void handleRerollAction(
            String entryId,
            UUID playerId,
            RerollMode mode,
            CompletableFuture<HubPanelView> future) {
        List<GearItem> eligible = safeScanEligibleGear(playerId);
        Integer remembered = selectedSlotByPlayer.get(playerId);
        if (eligible.isEmpty()) {
            selectedSlotByPlayer.remove(playerId);
            safeClearConfirm(playerId);
            String msg =
                    remembered != null
                            ? "選択していた装備が移動または消失したため、リロールを中断しました。対象装備を選び直してください"
                            : RerollService.validationMessage(RerollService.CandidateStatus.NO_ITEM);
            future.complete(
                    buildCurrentView(
                            playerId,
                            Tab.REROLL,
                            msg,
                            HubPanelView.TONE_WARN,
                            false));
            return;
        }
        GearItem selected = remembered == null ? null : findBySlot(eligible, remembered);
        if (selected == null) {
            selectedSlotByPlayer.remove(playerId);
            safeClearConfirm(playerId);
            future.complete(
                    buildCurrentView(
                            playerId,
                            Tab.REROLL,
                            "選択していた装備が移動または消失したため、リロールを中断しました。対象装備を選び直してください",
                            HubPanelView.TONE_WARN,
                            false));
            return;
        }
        int targetSlot = selected.slot();
        runtime.attemptReroll(
                playerId,
                targetSlot,
                mode,
                feedback -> {
                    try {
                        if (!runtime.isEnabled()) {
                            future.complete(stoppedView(entryId));
                            return;
                        }
                        if (!runtime.isOnline(playerId)) {
                            future.complete(offlineView());
                            return;
                        }
                        RerollService.RerollFeedback fb =
                                feedback == null
                                        ? new RerollService.RerollFeedback(
                                                false,
                                                false,
                                                false,
                                                "リロール結果の取得に失敗しました",
                                                HubPanelView.TONE_WARN)
                                        : feedback;
                        future.complete(
                                buildCurrentView(
                                        playerId,
                                        Tab.REROLL,
                                        fb.message(),
                                        fb.tone(),
                                        fb.success()));
                    } catch (Throwable t) {
                        future.complete(stoppedView(entryId));
                    }
                });
    }

    private HubPanelView buildCurrentView(
            UUID playerId, Tab tab, String notice, String noticeTone, boolean refreshDashboard) {
        int count = runtime.craftCount(playerId);
        if (tab == Tab.REROLL) {
            BalanceState balance = safeBalanceState(playerId);
            List<GearItem> eligible = safeScanEligibleGear(playerId);
            GearItem selected = resolveSelectedGear(playerId, eligible);
            boolean confirmFull =
                    selected != null
                            && safeIsConfirmPending(playerId, selected.slot(), RerollMode.FULL);
            boolean confirmKeep =
                    selected != null
                            && safeIsConfirmPending(playerId, selected.slot(), RerollMode.KEEP_RARITY);
            boolean inFlight = safeIsInFlight(playerId);
            return buildRerollView(
                    count,
                    tables,
                    rerollConfig,
                    balance,
                    eligible,
                    selected,
                    confirmFull || confirmKeep,
                    confirmFull,
                    inFlight,
                    notice,
                    noticeTone,
                    refreshDashboard);
        }
        boolean bossUnlocked = BossProcessingAccess.isBlacksmithUnlocked(playerId);
        return buildView(count, tables, tab, notice, noticeTone, bossToolsEnabled, bossUnlocked);
    }

    private GearItem resolveSelectedGear(UUID playerId, List<GearItem> eligible) {
        if (eligible == null || eligible.isEmpty()) {
            Integer previous = selectedSlotByPlayer.remove(playerId);
            if (previous != null) {
                safeClearConfirmIfSlotChanged(playerId, -1);
            }
            return null;
        }
        Integer remembered = selectedSlotByPlayer.get(playerId);
        if (remembered != null) {
            GearItem match = findBySlot(eligible, remembered);
            if (match != null) {
                return match;
            }
        }
        GearItem fallback = pickDefaultGear(eligible);
        if (fallback != null) {
            if (remembered != null && remembered != fallback.slot()) {
                safeClearConfirmIfSlotChanged(playerId, fallback.slot());
            }
            putBounded(selectedSlotByPlayer, playerId, fallback.slot());
        }
        return fallback;
    }

    static GearItem pickDefaultGear(List<GearItem> eligible) {
        if (eligible == null || eligible.isEmpty()) {
            return null;
        }
        for (GearItem item : eligible) {
            if (item != null && item.mainHand()) {
                return item;
            }
        }
        return eligible.get(0);
    }

    static HubPanelView buildRerollView(
            int craftCount,
            CraftTables tables,
            RerollConfig rerollConfig,
            BalanceState balance,
            List<GearItem> eligible,
            GearItem selected,
            boolean confirmAnyPending,
            boolean confirmFullPending,
            boolean inFlight,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        CraftTables effectiveTables = tables == null ? CraftTables.defaults() : tables;
        RerollConfig effectiveConfig = rerollConfig == null ? RerollConfig.defaults() : rerollConfig;
        BalanceState effectiveBalance = balance == null ? BalanceState.UNAVAILABLE : balance;
        List<GearItem> effectiveEligible = eligible == null ? List.of() : eligible;

        int level = CraftLevel.level(craftCount, effectiveTables.thresholds());
        String levelValue = level >= 5 ? "Lv.5 (最大)" : "Lv." + level;
        String coinValue;
        String coinTone;
        if (!effectiveBalance.economyAvailable()) {
            coinValue = "停止中";
            coinTone = HubPanelView.TONE_WARN;
        } else if (effectiveBalance.balanceMinor().isPresent()) {
            coinValue =
                    RerollPricing.formatMinor(
                            effectiveBalance.balanceMinor().get(), effectiveConfig.currencyScale());
            coinTone = HubPanelView.TONE_OK;
        } else {
            coinValue = "取得失敗";
            coinTone = HubPanelView.TONE_WARN;
        }

        String selectedMetricValue;
        String selectedMetricTone;
        if (selected != null) {
            selectedMetricValue =
                    selected.itemName() + " (" + CraftTexts.rarityName(selected.record().rarity()) + ")";
            selectedMetricTone = rarityTone(selected.record().rarity());
        } else {
            selectedMetricValue = "未選択";
            selectedMetricTone = HubPanelView.TONE_WARN;
        }

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("所持コイン", coinValue, coinTone),
                        new HubPanelView.Metric("選択装備", selectedMetricValue, selectedMetricTone));

        List<HubPanelView.Row> detailRows = new ArrayList<>();
        long fullCostMinor = 0L;
        long keepCostMinor = 0L;
        if (selected == null) {
            detailRows.add(
                    new HubPanelView.Row(
                            "対象装備なし",
                            "未選択",
                            "作業台で作った付加効果付き装備（1個）をインベントリに持つと、この画面から付け直しできます",
                            HubPanelView.TONE_WARN));
        } else {
            Rarity rarity = selected.record().rarity();
            fullCostMinor =
                    RerollPricing.costMinor(RerollMode.FULL, rarity, selected.rerolls(), effectiveConfig);
            keepCostMinor =
                    RerollPricing.costMinor(
                            RerollMode.KEEP_RARITY, rarity, selected.rerolls(), effectiveConfig);
            long fullNextMinor =
                    RerollPricing.costMinor(
                            RerollMode.FULL,
                            rarity,
                            RerollService.nextRerollCount(selected.rerolls()),
                            effectiveConfig);
            long keepNextMinor =
                    RerollPricing.costMinor(
                            RerollMode.KEEP_RARITY,
                            rarity,
                            RerollService.nextRerollCount(selected.rerolls()),
                            effectiveConfig);

            if (confirmAnyPending) {
                detailRows.add(
                        new HubPanelView.Row(
                                "高レア確認待ち: もう一度押すと確定",
                                CraftTexts.rarityName(rarity),
                                "全体リロールはレアリティが下がる可能性があります。確定するには下のボタンをもう一度押してください",
                                HubPanelView.TONE_DANGER));
            }
            String fullNextShort = formatShortCoin(fullNextMinor, effectiveConfig.currencyScale());
            String keepNextShort = formatShortCoin(keepNextMinor, effectiveConfig.currencyScale());
            String detailSub =
                    formatAffixesSummary(selected.record())
                            + " / 次回: 全体 "
                            + fullNextShort
                            + "・維持 "
                            + keepNextShort
                            + (RerollPricing.requiresHighRarityConfirm(RerollMode.FULL, rarity)
                                    ? "（全体2回押し）"
                                    : "");
            detailRows.add(
                    new HubPanelView.Row(
                            selected.itemName()
                                    + "（"
                                    + slotDisplayLabel(selected.slot(), selected.mainHand())
                                    + " / リロール "
                                    + selected.rerolls()
                                    + "回）",
                            CraftTexts.rarityName(rarity),
                            detailSub,
                            rarityTone(rarity)));
        }
        if (!effectiveConfig.enabled()) {
            detailRows.add(
                    new HubPanelView.Row(
                            "リロール機能",
                            "無効",
                            "現在サーバー設定によりリロール機能は無効です",
                            HubPanelView.TONE_WARN));
        } else if (!effectiveBalance.economyAvailable()) {
            detailRows.add(
                    new HubPanelView.Row(
                            "経済システム",
                            "停止中",
                            "経済システムが停止中のためリロールを実行できません",
                            HubPanelView.TONE_WARN));
        }

        List<HubPanelView.Row> gearRows = new ArrayList<>();
        if (effectiveEligible.isEmpty()) {
            gearRows.add(
                    new HubPanelView.Row(
                            "対象装備なし",
                            "0 件",
                            "インベントリ（0〜35）に付加効果付きの装備を入れると一覧に表示されます",
                            HubPanelView.TONE_INFO));
        } else {
            int limit = Math.min(effectiveEligible.size(), HubPanelView.MAX_ROWS_PER_SECTION);
            for (int i = 0; i < limit; i++) {
                GearItem item = effectiveEligible.get(i);
                boolean isSelected = selected != null && item.slot() == selected.slot();
                String label = (isSelected ? "[選択中] " : "") + item.itemName();
                String value = CraftTexts.rarityName(item.record().rarity());
                String subtext =
                        slotDisplayLabel(item.slot(), item.mainHand())
                                + " / "
                                + formatAffixesSummary(item.record())
                                + " / リロール "
                                + item.rerolls()
                                + "回";
                gearRows.add(
                        new HubPanelView.Row(
                                label,
                                value,
                                subtext,
                                isSelected ? HubPanelView.TONE_OK : rarityTone(item.record().rarity()),
                                ACT_SELECT_PREFIX + item.slot()));
            }
        }

        List<HubPanelView.Section> sections =
                List.of(
                        new HubPanelView.Section("選択中の装備・付け直し費用", detailRows),
                        new HubPanelView.Section("手持ちの対象装備（クリックで選択）", gearRows));

        boolean canReroll =
                selected != null
                        && effectiveConfig.enabled()
                        && effectiveBalance.economyAvailable()
                        && !inFlight;
        String fullButtonLabel;
        if (selected == null) {
            fullButtonLabel = "全体リロール";
        } else if (confirmFullPending) {
            fullButtonLabel = "確定: 全体リロール";
        } else {
            fullButtonLabel =
                    "全体リロール ("
                            + formatShortCoin(fullCostMinor, effectiveConfig.currencyScale())
                            + ")";
        }
        String keepButtonLabel =
                selected == null
                        ? "レア維持"
                        : "レア維持 ("
                                + formatShortCoin(keepCostMinor, effectiveConfig.currencyScale())
                                + ")";

        // Row 1 (0..3): 4 short navigation tabs; Row 2 (4..5): 2 wide reroll action buttons (zero truncation)
        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACT_TAB_REROLL,
                                "付け直し",
                                HubPanelView.STYLE_PRIMARY,
                                false),
                        new HubPanelView.Action(
                                ACT_TAB_STATUS,
                                "進捗",
                                HubPanelView.STYLE_SECONDARY,
                                true),
                        new HubPanelView.Action(
                                ACT_TAB_GUIDE,
                                "12種図鑑",
                                HubPanelView.STYLE_SECONDARY,
                                true),
                        new HubPanelView.Action(
                                ACT_OPEN_GUI,
                                "チェスト",
                                HubPanelView.STYLE_SECONDARY,
                                true),
                        new HubPanelView.Action(
                                ACT_REROLL_FULL,
                                fullButtonLabel,
                                confirmFullPending
                                        ? HubPanelView.STYLE_DANGER
                                        : HubPanelView.STYLE_PRIMARY,
                                canReroll),
                        new HubPanelView.Action(
                                ACT_REROLL_KEEP,
                                keepButtonLabel,
                                HubPanelView.STYLE_PRIMARY,
                                canReroll));

        String badge = confirmAnyPending ? "高レア確認待ち" : levelValue;
        String badgeTone =
                confirmAnyPending
                        ? HubPanelView.TONE_DANGER
                        : (level >= 5 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO);

        return new HubPanelView(
                ENTRY_ID,
                PANEL_TITLE,
                WorkbenchLevelDisplay.rerollPanelSubtitle(craftCount, effectiveTables),
                badge,
                badgeTone,
                metrics,
                sections,
                actions,
                formatPanelNotice(notice),
                noticeTone == null ? HubPanelView.TONE_INFO : noticeTone,
                refreshDashboard);
    }

    static String formatShortCoin(long minor, int scale) {
        return RerollPricing.formatMinor(minor, scale).replace(" コイン", "F");
    }

    static String formatPanelNotice(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.replace("[付け直し] ", "")
                .replace("効果だけリロール", "レア維持")
                .replace(" 消費: ", " -")
                .replace("消費: ", "-")
                .replace(" コイン", "F")
                .replace(" → ", "→")
                .replace("+ ", "+");
    }

    static HubPanelView buildView(int craftCount, CraftTables tables, Tab tab) {
        return buildView(craftCount, tables, tab, "", HubPanelView.TONE_INFO);
    }

    static HubPanelView buildView(
            int craftCount, CraftTables tables, Tab tab, String notice, String noticeTone) {
        return buildView(craftCount, tables, tab, notice, noticeTone, false);
    }

    static HubPanelView buildView(
            int craftCount,
            CraftTables tables,
            Tab tab,
            String notice,
            String noticeTone,
            boolean bossToolsEnabled) {
        // Player 文脈が取れない純表示用の互換シグネチャ（解禁状態は buildCurrentView 側で絞る）。
        return buildView(craftCount, tables, tab, notice, noticeTone, bossToolsEnabled, true);
    }

    static HubPanelView buildView(
            int craftCount,
            CraftTables tables,
            Tab tab,
            String notice,
            String noticeTone,
            boolean bossToolsEnabled,
            boolean bossToolsUnlocked) {
        if (tab == Tab.REROLL) {
            return buildRerollView(
                    craftCount,
                    tables,
                    RerollConfig.defaults(),
                    BalanceState.UNAVAILABLE,
                    List.of(),
                    null,
                    false,
                    false,
                    false,
                    notice,
                    noticeTone,
                    false);
        }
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
                                "作業台レベル",
                                levelValue,
                                level >= 5 ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("累計クラフト", craftCount + " 個", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "次レベルまで",
                                nextValue,
                                level >= 5 ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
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
                                tables.percent(kind, Rarity.COMMON)
                                        + "〜"
                                        + tables.percent(kind, Rarity.LEGENDARY)
                                        + "%",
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
                                rarityTone(rarity)));
            }
            sections.add(new HubPanelView.Section("レアリティ確率・枠数", rarityRows));
            if (bossToolsEnabled && bossToolsUnlocked) {
                List<HubPanelView.Row> bossRows = new ArrayList<>();
                for (BossToolCatalog.Definition definition : BossToolCatalog.all()) {
                    bossRows.add(
                            new HubPanelView.Row(
                                    definition.displayName(),
                                    definition.effectDescription(),
                                    BossToolCatalog.recipeDescription(definition)
                                            + " / "
                                            + definition.targetDescription(),
                                    HubPanelView.TONE_OK));
                }
                sections.add(new HubPanelView.Section("王殺しの道具（対ボス準備品）", bossRows));
            }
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

            int[] curTenths = WorkbenchSyncProtocol.oddsTenths(tables, level);
            int[] nextTenths =
                    level >= 5 ? curTenths : WorkbenchSyncProtocol.oddsTenths(tables, level + 1);
            List<HubPanelView.Row> rateRows = new ArrayList<>();
            for (Rarity rarity : Rarity.values()) {
                int idx = rarity.ordinal();
                String curPct = WorkbenchSyncProtocol.formatTenths(curTenths[idx]);
                String subtext;
                if (level < 5) {
                    int delta = nextTenths[idx] - curTenths[idx];
                    subtext =
                            "次Lv."
                                    + (level + 1)
                                    + ": "
                                    + WorkbenchSyncProtocol.formatTenths(nextTenths[idx])
                                    + " ("
                                    + WorkbenchSyncProtocol.formatSignedDeltaTenths(delta)
                                    + ") / 付加 "
                                    + tables.slots(rarity)
                                    + "枠";
                } else {
                    subtext = "最大Lv." + level + " での抽選率（付加 " + tables.slots(rarity) + "枠）";
                }
                rateRows.add(
                        new HubPanelView.Row(
                                CraftTexts.rarityName(rarity),
                                curPct,
                                subtext,
                                rarityTone(rarity)));
            }
            sections.add(new HubPanelView.Section("現在レベルのレアリティ確率", rateRows));
        }

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACT_TAB_REROLL,
                                "付け直し台",
                                HubPanelView.STYLE_SECONDARY,
                                true),
                        new HubPanelView.Action(
                                ACT_TAB_STATUS,
                                "進捗・レベル",
                                tab == Tab.STATUS
                                        ? HubPanelView.STYLE_PRIMARY
                                        : HubPanelView.STYLE_SECONDARY,
                                tab != Tab.STATUS),
                        new HubPanelView.Action(
                                ACT_TAB_GUIDE,
                                "12種図鑑",
                                tab == Tab.GUIDE
                                        ? HubPanelView.STYLE_PRIMARY
                                        : HubPanelView.STYLE_SECONDARY,
                                tab != Tab.GUIDE),
                        new HubPanelView.Action(
                                ACT_OPEN_GUI,
                                "チェスト版",
                                HubPanelView.STYLE_SECONDARY,
                                true));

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

    static int parseSelectSlot(String actionId) {
        if (actionId == null || !actionId.startsWith(ACT_SELECT_PREFIX)) {
            return -1;
        }
        String raw = actionId.substring(ACT_SELECT_PREFIX.length());
        if (raw.isEmpty() || raw.length() > 2) {
            return -1;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
        }
        int slot = Integer.parseInt(raw);
        return CraftGui.isStorageSlot(slot) ? slot : -1;
    }

    static String slotDisplayLabel(int slot, boolean mainHand) {
        if (mainHand) {
            return "メインハンド";
        }
        return "インベントリ #" + (slot + 1);
    }

    static String formatAffixesSummary(AffixRecord record) {
        if (record == null || record.affixes().isEmpty()) {
            return "なし";
        }
        StringBuilder sb = new StringBuilder();
        for (RolledAffix affix : record.affixes()) {
            if (!sb.isEmpty()) {
                sb.append(" / ");
            }
            sb.append(CraftTexts.affixName(affix.kind())).append(' ').append(affix.percent()).append('%');
        }
        return sb.toString();
    }

    static String formatMaterialName(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return "装備";
        }
        String upper = materialName.trim().toUpperCase(Locale.ROOT);
        switch (upper) {
            case "MACE" -> { return "メイス"; }
            case "BOW" -> { return "弓"; }
            case "CROSSBOW" -> { return "クロスボウ"; }
            default -> {}
        }
        int underscore = upper.indexOf('_');
        if (underscore > 0 && underscore < upper.length() - 1) {
            String tier = materialTierJa(upper.substring(0, underscore));
            String kind = gearSuffixJa(upper.substring(underscore + 1));
            if (tier != null && kind != null) {
                return tier + "の" + kind;
            }
        }
        String[] parts = upper.split("_");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(part.charAt(0));
            if (part.length() > 1) {
                sb.append(part.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return sb.isEmpty() ? "装備" : sb.toString();
    }

    private static String materialTierJa(String tier) {
        return switch (tier) {
            case "NETHERITE" -> "ネザライト";
            case "DIAMOND" -> "ダイヤ";
            case "IRON" -> "鉄";
            case "GOLDEN" -> "金";
            case "STONE" -> "石";
            case "WOODEN" -> "木";
            case "COPPER" -> "銅";
            case "LEATHER" -> "革";
            case "CHAINMAIL" -> "チェーン";
            case "TURTLE" -> "カメ";
            default -> null;
        };
    }

    private static String gearSuffixJa(String suffix) {
        return switch (suffix) {
            case "SWORD" -> "剣";
            case "AXE" -> "斧";
            case "PICKAXE" -> "ツルハシ";
            case "SHOVEL" -> "シャベル";
            case "HOE" -> "クワ";
            case "SPEAR" -> "槍";
            case "HELMET" -> "ヘルメット";
            case "CHESTPLATE" -> "チェストプレート";
            case "LEGGINGS" -> "レギンス";
            case "BOOTS" -> "ブーツ";
            default -> null;
        };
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

    private static String rarityTone(Rarity rarity) {
        return (rarity == Rarity.LEGENDARY || rarity == Rarity.EPIC)
                ? HubPanelView.TONE_OK
                : HubPanelView.TONE_INFO;
    }

    private static GearItem findBySlot(List<GearItem> eligible, int slot) {
        if (eligible == null) {
            return null;
        }
        for (GearItem item : eligible) {
            if (item != null && item.slot() == slot) {
                return item;
            }
        }
        return null;
    }

    private static <V> void putBounded(Map<UUID, V> map, UUID playerId, V value) {
        if (map.size() >= MAX_TRACKED_PLAYERS && !map.containsKey(playerId)) {
            map.clear();
        }
        map.put(playerId, value);
    }

    private BalanceState safeBalanceState(UUID playerId) {
        try {
            BalanceState state = runtime.balanceState(playerId);
            return state == null ? BalanceState.UNAVAILABLE : state;
        } catch (Throwable t) {
            return BalanceState.UNAVAILABLE;
        }
    }

    private List<GearItem> safeScanEligibleGear(UUID playerId) {
        List<GearItem> list = runtime.scanEligibleGear(playerId);
        return list == null ? List.of() : list;
    }

    private boolean safeIsInFlight(UUID playerId) {
        try {
            return runtime.isInFlight(playerId);
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean safeIsConfirmPending(UUID playerId, int slot, RerollMode mode) {
        try {
            return runtime.isConfirmPending(playerId, slot, mode);
        } catch (Throwable t) {
            return false;
        }
    }

    private void safeClearConfirmIfSlotChanged(UUID playerId, int newSlot) {
        try {
            runtime.clearConfirmIfSlotChanged(playerId, newSlot);
        } catch (Throwable ignored) {
            // Best-effort confirm cleanup.
        }
    }

    private void safeClearConfirm(UUID playerId) {
        try {
            runtime.clearConfirm(playerId);
        } catch (Throwable ignored) {
            // Best-effort confirm cleanup.
        }
    }

    private static HubPanelView offlineView() {
        return HubPanelView.message(
                ENTRY_ID,
                PANEL_TITLE,
                "作業台のレベル・付け直し",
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

    private static String readableItemName(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return "装備";
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
                String custom = PLAIN.serialize(meta.displayName()).trim();
                if (!custom.isEmpty()) {
                    return custom;
                }
            }
        }
        return formatMaterialName(stack.getType().name());
    }

    private static final class PluginRuntime implements Runtime {
        private final FuguCraftingPlugin plugin;
        private final AffixItems items;
        private final PlayerCraftProgress progress;
        private final CraftEconomy economy;
        private final RerollService rerollService;
        private final CraftGui craftGui;

        PluginRuntime(
                FuguCraftingPlugin plugin,
                AffixItems items,
                PlayerCraftProgress progress,
                CraftEconomy economy,
                RerollService rerollService,
                CraftGui craftGui) {
            this.plugin = plugin;
            this.items = items;
            this.progress = progress;
            this.economy = economy;
            this.rerollService = rerollService;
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
        public boolean openCraftGui(UUID playerId, Integer preferredSlot) {
            if (craftGui == null) {
                return false;
            }
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return false;
            }
            if (preferredSlot != null && CraftGui.isStorageSlot(preferredSlot)) {
                craftGui.openMain(player, preferredSlot);
            } else {
                craftGui.openMain(player);
            }
            return true;
        }

        @Override
        public List<GearItem> scanEligibleGear(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return List.of();
            }
            int heldSlot = player.getInventory().getHeldItemSlot();
            ItemStack[] storage = player.getInventory().getStorageContents();
            int limit = Math.min(CraftGui.STORAGE_SLOTS, storage.length);
            ArrayList<GearItem> result = new ArrayList<>();
            for (int slot = 0; slot < limit; slot++) {
                ItemStack stack = storage[slot];
                if (!RerollService.isSelectableTarget(stack, items)) {
                    continue;
                }
                AffixRecord record = items.read(stack);
                if (record == null) {
                    continue;
                }
                result.add(
                        new GearItem(
                                slot,
                                readableItemName(stack),
                                stack.getType().name(),
                                record,
                                items.readRerolls(stack),
                                slot == heldSlot));
            }
            return List.copyOf(result);
        }

        @Override
        public BalanceState balanceState(UUID playerId) {
            if (economy == null) {
                return BalanceState.UNAVAILABLE;
            }
            try {
                boolean available = economy.isAvailable();
                if (!available) {
                    return BalanceState.UNAVAILABLE;
                }
                return new BalanceState(true, economy.balanceMinor(playerId));
            } catch (Throwable t) {
                return BalanceState.UNAVAILABLE;
            }
        }

        @Override
        public boolean isInFlight(UUID playerId) {
            return rerollService != null && rerollService.isInFlight(playerId);
        }

        @Override
        public boolean isConfirmPending(UUID playerId, int slot, RerollMode mode) {
            return rerollService != null && rerollService.isConfirmPending(playerId, slot, mode);
        }

        @Override
        public void clearConfirmIfSlotChanged(UUID playerId, int newSlot) {
            if (rerollService != null) {
                rerollService.clearConfirmIfSlotChanged(playerId, newSlot);
            }
        }

        @Override
        public void clearConfirm(UUID playerId) {
            if (rerollService != null) {
                rerollService.clearConfirm(playerId);
            }
        }

        @Override
        public void attemptReroll(
                UUID playerId,
                int slot,
                RerollMode mode,
                Consumer<RerollService.RerollFeedback> onComplete) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                if (onComplete != null) {
                    onComplete.accept(
                            new RerollService.RerollFeedback(
                                    false, false, false, "オフラインのため実行できません", RerollService.TONE_WARN));
                }
                return;
            }
            if (rerollService == null) {
                if (onComplete != null) {
                    onComplete.accept(
                            new RerollService.RerollFeedback(
                                    false, false, false, "リロール機能は現在利用できません", RerollService.TONE_WARN));
                }
                return;
            }
            rerollService.attemptRerollWithOutcome(player, slot, mode, onComplete);
        }
    }
}
