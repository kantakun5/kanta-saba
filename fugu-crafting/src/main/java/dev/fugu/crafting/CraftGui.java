package dev.fugu.crafting;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.TooltipDisplay;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Paper 54-slot chest GUI for workbench level progress, affix catalog, odds table, and rerolling. */
final class CraftGui {
    static final int GUI_SIZE = 54;
    static final int STORAGE_SLOTS = 36;
    static final int LEVEL_SLOT_START = 2;
    static final int BALANCE_SLOT = 8;
    static final int PREVIEW_SLOT = 20;
    static final int FULL_REROLL_SLOT = 22;
    static final int KEEP_REROLL_SLOT = 24;
    static final int SELECT_MAINHAND_SLOT = 31;
    static final int CATALOG_BUTTON_SLOT = 46;
    static final int ODDS_BUTTON_SLOT = 48;
    static final int HELP_BUTTON_SLOT = 50;
    static final int CLOSE_BUTTON_SLOT = 52;

    static final int HEADER_SLOT = 4;
    static final int BOSS_TOOL_LABEL_SLOT = 28;
    static final int BOSS_WHETSTONE_SLOT = 29;
    static final int BOSS_REINFORCE_SLOT = 30;
    static final int BACK_SLOT = 45;
    static final int SUBVIEW_CLOSE_SLOT = 53;
    static final int ODDS_LEVEL_SLOT_START = 20;
    static final int ODDS_RARITY_SLOT_START = 29;
    private static final int[] CATALOG_SLOTS = {10, 11, 12, 13, 14, 15, 19, 20, 21, 22, 23, 24};

    static final String ACTION_REROLL_FULL = "reroll_full";
    static final String ACTION_REROLL_KEEP = "reroll_keep";
    static final String ACTION_SELECT_MAINHAND = "select_mainhand";
    static final String ACTION_OPEN_CATALOG = "open_catalog";
    static final String ACTION_OPEN_ODDS = "open_odds";
    static final String ACTION_OPEN_MAIN = "open_main";
    static final String ACTION_SEND_HELP = "send_help";
    static final String ACTION_CLOSE = "close";

    private final CraftTables tables;
    private final RerollConfig rerollConfig;
    private final AffixItems items;
    private final PlayerCraftProgress progress;
    private final CraftEconomy economy;
    private final RerollService rerollService;
    private final NamespacedKey actionKey;
    private final boolean bossToolsEnabled;

    CraftGui(
            JavaPlugin plugin,
            CraftTables tables,
            RerollConfig rerollConfig,
            AffixItems items,
            PlayerCraftProgress progress,
            CraftEconomy economy,
            RerollService rerollService) {
        this(plugin, tables, rerollConfig, items, progress, economy, rerollService, false);
    }

    CraftGui(
            JavaPlugin plugin,
            CraftTables tables,
            RerollConfig rerollConfig,
            AffixItems items,
            PlayerCraftProgress progress,
            CraftEconomy economy,
            RerollService rerollService,
            boolean bossToolsEnabled) {
        Objects.requireNonNull(plugin, "plugin");
        this.tables = Objects.requireNonNull(tables, "tables");
        this.rerollConfig = rerollConfig == null ? RerollConfig.defaults() : rerollConfig;
        this.items = Objects.requireNonNull(items, "items");
        this.progress = Objects.requireNonNull(progress, "progress");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.rerollService = Objects.requireNonNull(rerollService, "rerollService");
        this.actionKey = new NamespacedKey(plugin, "craft_gui_action");
        this.bossToolsEnabled = bossToolsEnabled;
    }

    void openMain(Player player) {
        if (player == null) {
            return;
        }
        openMain(player, player.getInventory().getHeldItemSlot());
    }

    void openMain(Player player, int selectedPlayerSlot) {
        openView(player, CraftGuiHolder.View.MAIN, selectedPlayerSlot, null);
    }

    void openMain(Player player, CraftGuiHolder previous) {
        openView(
                player,
                CraftGuiHolder.View.MAIN,
                previous == null ? player.getInventory().getHeldItemSlot() : previous.selectedPlayerSlot(),
                previous);
    }

    void openCatalog(Player player, int selectedPlayerSlot) {
        openView(player, CraftGuiHolder.View.CATALOG, selectedPlayerSlot, null);
    }

    void openCatalog(Player player, CraftGuiHolder previous) {
        openView(
                player,
                CraftGuiHolder.View.CATALOG,
                previous == null ? player.getInventory().getHeldItemSlot() : previous.selectedPlayerSlot(),
                previous);
    }

    void openOdds(Player player, int selectedPlayerSlot) {
        openView(player, CraftGuiHolder.View.ODDS, selectedPlayerSlot, null);
    }

    void openOdds(Player player, CraftGuiHolder previous) {
        openView(
                player,
                CraftGuiHolder.View.ODDS,
                previous == null ? player.getInventory().getHeldItemSlot() : previous.selectedPlayerSlot(),
                previous);
    }

    void refresh(Player player) {
        refreshCached(player);
    }

    void refreshCached(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Inventory top = player.getOpenInventory().getTopInventory();
        if (!(top.getHolder() instanceof CraftGuiHolder holder)) {
            return;
        }
        if (!holder.balanceLoaded()) {
            refreshBalanceCache(player.getUniqueId(), holder);
        }
        render(player, holder, top);
    }

    void refreshWithBalance(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Inventory top = player.getOpenInventory().getTopInventory();
        if (!(top.getHolder() instanceof CraftGuiHolder holder)) {
            return;
        }
        refreshBalanceCache(player.getUniqueId(), holder);
        render(player, holder, top);
    }

    String readAction(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    private void openView(
            Player player,
            CraftGuiHolder.View view,
            int selectedPlayerSlot,
            CraftGuiHolder previous) {
        if (player == null || !player.isOnline()) {
            return;
        }
        CraftGuiHolder holder = new CraftGuiHolder(view, selectedPlayerSlot);
        if (previous != null && previous.balanceLoaded()) {
            holder.copyBalanceFrom(previous);
        } else {
            refreshBalanceCache(player.getUniqueId(), holder);
        }
        Inventory inv = Bukkit.createInventory(holder, GUI_SIZE, titleFor(view));
        holder.setInventory(inv);
        render(player, holder, inv);
        player.openInventory(inv);
    }

    private void refreshBalanceCache(UUID playerId, CraftGuiHolder holder) {
        boolean available = economy.isAvailable();
        Optional<Long> balance = available ? economy.balanceMinor(playerId) : Optional.empty();
        holder.setBalanceCache(available, balance);
    }

    private void render(Player player, CraftGuiHolder holder, Inventory inv) {
        fillBackground(inv);
        switch (holder.view()) {
            case MAIN -> renderMain(player, holder, inv);
            case CATALOG -> renderCatalog(player, inv);
            case ODDS -> renderOdds(player, inv);
        }
    }

    private void fillBackground(Inventory inv) {
        ItemStack filler = filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
    }

    private void renderMain(Player player, CraftGuiHolder holder, Inventory inv) {
        int count = progress.count(player);
        int currentLevel = CraftLevel.level(count, tables.thresholds());
        int[] thresholds = tables.thresholds();
        for (int lvl = 1; lvl <= 5; lvl++) {
            inv.setItem(LEVEL_SLOT_START + (lvl - 1), levelNodeItem(lvl, currentLevel, count, thresholds));
        }
        inv.setItem(BALANCE_SLOT, balanceItem(holder));

        int selectedSlot = holder.selectedPlayerSlot();
        int storageSize = player.getInventory().getStorageContents().length;
        ItemStack target =
                isStorageSlot(selectedSlot, storageSize)
                        ? player.getInventory().getItem(selectedSlot)
                        : null;
        AffixRecord record = RerollService.isSelectableTarget(target, items) ? items.read(target) : null;
        int rerolls = record == null ? 0 : items.readRerolls(target);
        GearKind gear =
                record == null || target == null
                        ? GearKind.OTHER
                        : GearKind.fromMaterialName(target.getType().name());
        int heldSlot = player.getInventory().getHeldItemSlot();

        inv.setItem(PREVIEW_SLOT, previewItem(target, record, rerolls, selectedSlot, heldSlot));
        inv.setItem(
                FULL_REROLL_SLOT,
                fullRerollButton(player.getUniqueId(), selectedSlot, currentLevel, record, rerolls));
        inv.setItem(KEEP_REROLL_SLOT, keepRerollButton(gear, record, rerolls));
        inv.setItem(
                SELECT_MAINHAND_SLOT,
                button(
                        Material.COMPASS,
                        ACTION_SELECT_MAINHAND,
                        "メインハンドの装備を選択",
                        NamedTextColor.YELLOW,
                        List.of(
                                "現在の選択: " + slotLabel(selectedSlot, heldSlot),
                                "下のインベントリの装備をクリックで対象切替",
                                "クリックでメインハンドを選択")));

        inv.setItem(
                CATALOG_BUTTON_SLOT,
                button(
                        Material.BOOK,
                        ACTION_OPEN_CATALOG,
                        "付加効果図鑑（全 12 種）",
                        NamedTextColor.AQUA,
                        List.of("全 12 種類の付加効果と", "レアリティ別数値・対象装備を確認")));
        inv.setItem(
                ODDS_BUTTON_SLOT,
                button(
                        Material.NETHER_STAR,
                        ACTION_OPEN_ODDS,
                        "レアリティ排出確率表（Lv1〜Lv5）",
                        NamedTextColor.AQUA,
                        List.of("作業台レベルごとの排出率と", "レアリティ別の付与枠数を確認")));
        inv.setItem(
                HELP_BUTTON_SLOT,
                button(
                        Material.PAPER,
                        ACTION_SEND_HELP,
                        "ヘルプをチャットに表示",
                        NamedTextColor.YELLOW,
                        List.of("作業台と付加効果の仕組みを", "チャット欄へまとめて表示")));
        inv.setItem(
                CLOSE_BUTTON_SLOT,
                button(Material.BARRIER, ACTION_CLOSE, "閉じる", NamedTextColor.RED, List.of("メニューを閉じる")));
    }

    private void renderCatalog(Player player, Inventory inv) {
        inv.setItem(
                HEADER_SLOT,
                button(
                        Material.BOOK,
                        null,
                        "付加効果図鑑（全 12 種）",
                        NamedTextColor.GOLD,
                        List.of(
                                "作業台で作った装備には 1〜2 個の付加効果が付きます",
                                "同じ効果は 1 つの装備に重複して付きません")));
        AffixKind[] kinds = AffixKind.values();
        for (int i = 0; i < kinds.length && i < CATALOG_SLOTS.length; i++) {
            AffixKind kind = kinds[i];
            ArrayList<Component> lore = new ArrayList<>();
            lore.add(loreLine("対象: " + CraftTexts.affixTargets(kind)));
            lore.add(loreLine("効果: " + CraftTexts.affixDescription(kind)));
            lore.addAll(formatAffixValueLines(kind, tables));
            if (kind == AffixKind.DEFENSE) {
                lore.add(loreLine("防具 4 部位の合計上限: " + tables.defenseMaxPercent() + "%"));
            } else if (kind == AffixKind.CRIT) {
                lore.add(loreLine("会心時ダメージ倍率: ×" + tables.critDamageMultiplier()));
            }
            inv.setItem(
                    CATALOG_SLOTS[i],
                    buttonComponents(
                            iconFor(kind),
                            null,
                            CraftTexts.affixName(kind),
                            NamedTextColor.AQUA,
                            lore));
        }
        boolean bossUnlocked =
                player != null && BossProcessingAccess.isBlacksmithUnlocked(player.getUniqueId());
        if (!bossToolSlots(bossToolsEnabled, bossUnlocked).isEmpty()) {
            inv.setItem(
                    BOSS_TOOL_LABEL_SLOT,
                    button(
                            Material.NETHER_STAR,
                            null,
                            "王殺しの道具",
                            NamedTextColor.GOLD,
                            List.of("精錬残滓から作る対ボス準備品", "武器・防具に適用して20分間有効")));
            inv.setItem(
                    BOSS_WHETSTONE_SLOT,
                    buttonComponents(
                            Material.valueOf(BossToolCatalog.WHETSTONE.baseMaterialName()),
                            null,
                            BossToolCatalog.WHETSTONE.displayName(),
                            NamedTextColor.GOLD,
                            loreComponents(bossToolGuideLines(BossToolCatalog.WHETSTONE))));
            inv.setItem(
                    BOSS_REINFORCE_SLOT,
                    buttonComponents(
                            Material.valueOf(BossToolCatalog.REINFORCE.baseMaterialName()),
                            null,
                            BossToolCatalog.REINFORCE.displayName(),
                            NamedTextColor.GOLD,
                            loreComponents(bossToolGuideLines(BossToolCatalog.REINFORCE))));
        }
        inv.setItem(
                BACK_SLOT,
                button(Material.ARROW, ACTION_OPEN_MAIN, "戻る", NamedTextColor.AQUA, List.of("メイン画面へ戻る")));
        inv.setItem(
                SUBVIEW_CLOSE_SLOT,
                button(Material.BARRIER, ACTION_CLOSE, "閉じる", NamedTextColor.RED, List.of("メニューを閉じる")));
    }

    private static List<Component> loreComponents(List<String> lines) {
        ArrayList<Component> lore = new ArrayList<>();
        for (String line : lines) {
            lore.add(loreLine(line));
        }
        return lore;
    }

    static List<Integer> bossToolSlots(boolean enabled) {
        // Player 文脈が取れない純表示用の互換シグネチャ（解禁状態は画面を開く Player 側で絞る）。
        return bossToolSlots(enabled, true);
    }

    static List<Integer> bossToolSlots(boolean enabled, boolean unlocked) {
        return enabled && unlocked
                ? List.of(BOSS_TOOL_LABEL_SLOT, BOSS_WHETSTONE_SLOT, BOSS_REINFORCE_SLOT)
                : List.of();
    }

    static List<String> bossToolGuideLines(BossToolCatalog.Definition definition) {
        return BossToolCatalog.guideLines(definition);
    }

    boolean bossToolsEnabled() {
        return bossToolsEnabled;
    }

    private void renderOdds(Player player, Inventory inv) {
        int count = progress.count(player);
        int currentLevel = CraftLevel.level(count, tables.thresholds());
        int[] thresholds = tables.thresholds();
        inv.setItem(
                HEADER_SLOT,
                button(
                        Material.NETHER_STAR,
                        null,
                        "レアリティ排出確率表（Lv1〜Lv5）",
                        NamedTextColor.GOLD,
                        List.of(
                                "現在: Lv" + currentLevel + "（作成数: " + count + " 個）",
                                "作るほど高いレアリティが出やすくなります")));
        for (int lvl = 1; lvl <= 5; lvl++) {
            inv.setItem(ODDS_LEVEL_SLOT_START + (lvl - 1), levelNodeItem(lvl, currentLevel, count, thresholds));
        }
        for (Rarity rarity : Rarity.values()) {
            ArrayList<String> lore = new ArrayList<>();
            lore.add("付与枠数: " + tables.slots(rarity) + " 枠");
            if (rarity == Rarity.RARE) {
                long bonusPct = Math.round(tables.rareSecondSlotChance() * 100.0);
                lore.add("追加 2 枠目確率: " + bonusPct + "%");
            }
            lore.add(
                    "効果だけリロール基本料: "
                            + RerollPricing.formatCoins(rerollConfig.keepRarityBaseCoins(rarity)));
            inv.setItem(
                    ODDS_RARITY_SLOT_START + rarity.ordinal(),
                    button(
                            rarityIcon(rarity),
                            null,
                            CraftTexts.rarityName(rarity),
                            rarityColor(rarity),
                            lore));
        }
        inv.setItem(
                BACK_SLOT,
                button(Material.ARROW, ACTION_OPEN_MAIN, "戻る", NamedTextColor.AQUA, List.of("メイン画面へ戻る")));
        inv.setItem(
                SUBVIEW_CLOSE_SLOT,
                button(Material.BARRIER, ACTION_CLOSE, "閉じる", NamedTextColor.RED, List.of("メニューを閉じる")));
    }

    private ItemStack levelNodeItem(int lvl, int currentLevel, int count, int[] thresholds) {
        int threshold = thresholds.length >= lvl ? thresholds[lvl - 1] : 0;
        Material material;
        NamedTextColor titleColor;
        String statusSuffix;
        if (lvl == currentLevel) {
            material = Material.SMITHING_TABLE;
            titleColor = NamedTextColor.GOLD;
            statusSuffix = "（現在）";
        } else if (lvl < currentLevel) {
            material = Material.LIME_STAINED_GLASS_PANE;
            titleColor = NamedTextColor.GREEN;
            statusSuffix = "（到達済み）";
        } else {
            material = Material.LIGHT_GRAY_STAINED_GLASS_PANE;
            titleColor = NamedTextColor.GRAY;
            statusSuffix = "（未到達）";
        }
        ArrayList<Component> lore = new ArrayList<>();
        lore.add(loreLine("必要作成数: " + threshold + " 個"));
        if (lvl == currentLevel) {
            int toNext = CraftLevel.craftsToNext(count, thresholds);
            lore.add(loreLine("現在進捗: " + count + " 個"));
            lore.add(loreLine(lvl >= 5 ? "最大レベル到達！" : "次の Lv" + (lvl + 1) + " まであと " + toNext + " 個"));
        } else if (lvl > currentLevel) {
            lore.add(loreLine("あと " + Math.max(0, threshold - count) + " 個で到達"));
        }
        lore.add(Component.empty());
        if (lvl == currentLevel && lvl < 5) {
            lore.add(loreLine("排出確率（カッコ内は Lv" + (lvl + 1) + " との差）:"));
            lore.addAll(levelOddsComponentsWithNextDelta(tables, lvl));
        } else {
            lore.add(loreLine("排出確率:"));
            lore.addAll(levelOddsComponents(tables, lvl));
        }
        return buttonComponents(material, null, "作業台 Lv" + lvl + statusSuffix, titleColor, lore);
    }

    private ItemStack balanceItem(CraftGuiHolder holder) {
        if (!holder.economyAvailable()) {
            return button(
                    Material.GOLD_INGOT,
                    null,
                    "所持金",
                    NamedTextColor.GOLD,
                    List.of("経済停止中", "リロールは現在利用できません"));
        }
        Optional<Long> balance = holder.cachedBalanceMinor();
        String text =
                balance.isPresent()
                        ? RerollPricing.formatMinor(balance.get(), rerollConfig.currencyScale())
                        : "取得失敗";
        return button(
                Material.GOLD_INGOT,
                null,
                "所持金",
                NamedTextColor.GOLD,
                List.of(text, "リロールは全額システム回収されます"));
    }

    private ItemStack previewItem(
            ItemStack target, AffixRecord record, int rerolls, int selectedSlot, int heldSlot) {
        if (target == null || record == null) {
            return button(
                    Material.IRON_SWORD,
                    null,
                    "対象装備が未選択",
                    NamedTextColor.YELLOW,
                    List.of("下のインベントリから", "付加効果付きの装備をクリックして選択"));
        }
        ItemStack clone = target.clone();
        ItemMeta meta = clone.getItemMeta();
        if (meta != null) {
            List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
            lore.add(Component.empty());
            lore.add(
                    Component.text("選択スロット: " + slotLabel(selectedSlot, heldSlot), NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text("付け直し回数: " + rerolls + " 回", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
            clone.setItemMeta(meta);
        }
        return clone;
    }

    private ItemStack fullRerollButton(
            UUID playerId, int selectedSlot, int currentLevel, AffixRecord record, int rerolls) {
        if (record == null) {
            return button(
                    Material.ANVIL,
                    ACTION_REROLL_FULL,
                    "全体リロール",
                    NamedTextColor.GRAY,
                    List.of("レアリティと効果種類をすべて再抽選", "下のインベントリから装備を選択してください"));
        }
        long costCoins = RerollPricing.costCoins(RerollMode.FULL, record.rarity(), rerolls, rerollConfig);
        long nextCoins =
                RerollPricing.costCoins(
                        RerollMode.FULL, record.rarity(), RerollService.nextRerollCount(rerolls), rerollConfig);
        boolean confirming = rerollService.isConfirmPending(playerId, selectedSlot, RerollMode.FULL);
        ArrayList<Component> lore = new ArrayList<>();
        if (confirming) {
            lore.add(loreLine("警告：レアリティが下がる可能性があります！"));
            lore.add(loreLine("もう一度クリックで確定実行"));
            lore.add(Component.empty());
        }
        lore.add(loreLine("現在 Lv" + currentLevel + " の確率でレアリティ＋効果を再抽選"));
        lore.add(loreLine("現在料金: " + RerollPricing.formatCoins(costCoins)));
        lore.add(loreLine("次回料金: " + RerollPricing.formatCoins(nextCoins)));
        lore.add(fullRerollCurrentRarityLine(record.rarity()));
        lore.add(Component.empty());
        lore.add(loreLine("Lv" + currentLevel + " 排出確率:"));
        lore.addAll(levelOddsComponents(tables, currentLevel));
        if (!rerollConfig.enabled()) {
            lore.add(loreLine("※ 現在リロール機能は無効です"));
        } else if (!economy.isAvailable()) {
            lore.add(loreLine("※ 現在経済システム停止中のため利用できません"));
        } else if (RerollPricing.requiresHighRarityConfirm(RerollMode.FULL, record.rarity()) && !confirming) {
            lore.add(loreLine("※ 高レアリティ保護: 2 クリック確認が必要です"));
        }
        return buttonComponents(
                confirming ? Material.BLAZE_POWDER : Material.ANVIL,
                ACTION_REROLL_FULL,
                confirming ? "もう一度クリックで確定（警告）" : "全体リロール",
                confirming ? NamedTextColor.RED : NamedTextColor.AQUA,
                lore);
    }

    private ItemStack keepRerollButton(GearKind gear, AffixRecord record, int rerolls) {
        if (record == null) {
            return button(
                    Material.ENCHANTING_TABLE,
                    ACTION_REROLL_KEEP,
                    "効果だけリロール",
                    NamedTextColor.GRAY,
                    List.of("レアリティと枠数を維持して効果だけ再抽選", "下のインベントリから装備を選択してください"));
        }
        long costCoins = RerollPricing.costCoins(RerollMode.KEEP_RARITY, record.rarity(), rerolls, rerollConfig);
        long nextCoins =
                RerollPricing.costCoins(
                        RerollMode.KEEP_RARITY,
                        record.rarity(),
                        RerollService.nextRerollCount(rerolls),
                        rerollConfig);
        ArrayList<Component> lore = new ArrayList<>();
        lore.add(keepRerollMaintainLine(record.rarity(), record.affixes().size()));
        lore.add(loreLine("現在料金: " + RerollPricing.formatCoins(costCoins)));
        lore.add(loreLine("次回料金: " + RerollPricing.formatCoins(nextCoins)));
        lore.add(loreLine("候補効果: " + candidateNames(gear)));
        if (!rerollConfig.enabled()) {
            lore.add(loreLine("※ 現在リロール機能は無効です"));
        } else if (!economy.isAvailable()) {
            lore.add(loreLine("※ 現在経済システム停止中のため利用できません"));
        } else {
            lore.add(loreLine("クリックで効果だけリロールを実行"));
        }
        return buttonComponents(
                Material.ENCHANTING_TABLE,
                ACTION_REROLL_KEEP,
                "効果だけリロール",
                NamedTextColor.AQUA,
                lore);
    }

    private static ItemStack filler() {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
        meta.setHideTooltip(true);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack button(
            Material material, String action, String title, NamedTextColor color, List<String> loreLines) {
        List<Component> lore = new ArrayList<>();
        for (String line : loreLines) {
            lore.add(loreLine(line));
        }
        return buttonComponents(material, action, title, color, lore);
    }

    private ItemStack buttonComponents(
            Material material, String action, String title, NamedTextColor color, List<Component> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
        meta.lore(new ArrayList<>(lore));
        if (action != null && !action.isBlank()) {
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        }
        stack.setItemMeta(meta);
        stack.setData(
                DataComponentTypes.TOOLTIP_DISPLAY,
                TooltipDisplay.tooltipDisplay()
                        .addHiddenComponents(DataComponentTypes.ATTRIBUTE_MODIFIERS));
        return stack;
    }

    static Component loreLine(String line) {
        if (line == null || line.isBlank()) {
            return Component.empty();
        }
        NamedTextColor lineColor = line.startsWith("警告") || line.startsWith("※")
                ? NamedTextColor.RED
                : NamedTextColor.GRAY;
        return Component.text(line, lineColor).decoration(TextDecoration.ITALIC, false);
    }

    private static Component span(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static Component joinLine(List<Component> parts) {
        TextComponent.Builder builder = Component.text().decoration(TextDecoration.ITALIC, false);
        for (Component part : parts) {
            builder.append(part);
        }
        return builder.build();
    }

    static Component fullRerollCurrentRarityLine(Rarity rarity) {
        return joinLine(
                List.of(
                        span("現在レアリティ: ", NamedTextColor.GRAY),
                        span(CraftTexts.rarityName(rarity), rarityColor(rarity))));
    }

    static Component keepRerollMaintainLine(Rarity rarity, int slots) {
        return joinLine(
                List.of(
                        span("レアリティ（", NamedTextColor.GRAY),
                        span(CraftTexts.rarityName(rarity), rarityColor(rarity)),
                        span("）と枠数（" + slots + " 枠）を維持", NamedTextColor.GRAY)));
    }

    static Component titleFor(CraftGuiHolder.View view) {
        CraftGuiHolder.View effective = view == null ? CraftGuiHolder.View.MAIN : view;
        String title = switch (effective) {
            case MAIN -> "作業台レベル・付け直し";
            case CATALOG -> "付加効果図鑑（全 12 種）";
            case ODDS -> "レアリティ排出確率表（Lv1〜Lv5）";
        };
        return Component.text(title, NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);
    }

    static int[] catalogSlots() {
        return CATALOG_SLOTS.clone();
    }

    static String formatWeightPercent(double weight, double totalWeight) {
        if (totalWeight <= 0.0 || weight <= 0.0 || !Double.isFinite(weight) || !Double.isFinite(totalWeight)) {
            return "0.0%";
        }
        return String.format(Locale.US, "%.1f%%", (weight / totalWeight) * 100.0);
    }

    private static String[] levelOddsPercents(CraftTables tables, int level) {
        CraftTables effective = tables == null ? CraftTables.defaults() : tables;
        double[] weights = effective.weightsFor(level);
        double total = 0.0;
        for (double w : weights) {
            if (w > 0.0) {
                total += w;
            }
        }
        String[] percents = new String[Rarity.values().length];
        for (Rarity rarity : Rarity.values()) {
            percents[rarity.ordinal()] = formatWeightPercent(weights[rarity.ordinal()], total);
        }
        return percents;
    }

    static List<String> levelOddsLines(CraftTables tables, int level) {
        String[] percents = levelOddsPercents(tables, level);
        ArrayList<String> lines = new ArrayList<>(Rarity.values().length);
        for (Rarity rarity : Rarity.values()) {
            lines.add("  " + CraftTexts.rarityName(rarity) + ": " + percents[rarity.ordinal()]);
        }
        return lines;
    }

    static List<Component> levelOddsComponents(CraftTables tables, int level) {
        String[] percents = levelOddsPercents(tables, level);
        ArrayList<Component> lines = new ArrayList<>(Rarity.values().length);
        for (Rarity rarity : Rarity.values()) {
            lines.add(
                    joinLine(
                            List.of(
                                    span("  ", NamedTextColor.GRAY),
                                    span(CraftTexts.rarityName(rarity), rarityColor(rarity)),
                                    span(": ", NamedTextColor.GRAY),
                                    span(percents[rarity.ordinal()], NamedTextColor.WHITE))));
        }
        return lines;
    }

    static List<Component> levelOddsComponentsWithNextDelta(CraftTables tables, int level) {
        CraftTables effective = tables == null ? CraftTables.defaults() : tables;
        int clamped = Math.max(1, Math.min(5, level));
        if (clamped >= 5) {
            return levelOddsComponents(effective, clamped);
        }
        int[] cur = WorkbenchSyncProtocol.oddsTenths(effective, clamped);
        int[] next = WorkbenchSyncProtocol.oddsTenths(effective, clamped + 1);
        ArrayList<Component> lines = new ArrayList<>(Rarity.values().length);
        for (Rarity rarity : Rarity.values()) {
            int i = rarity.ordinal();
            int delta = next[i] - cur[i];
            NamedTextColor deltaColor = delta > 0 ? NamedTextColor.GREEN : NamedTextColor.GRAY;
            lines.add(
                    joinLine(
                            List.of(
                                    span("  ", NamedTextColor.GRAY),
                                    span(CraftTexts.rarityName(rarity), rarityColor(rarity)),
                                    span(": ", NamedTextColor.GRAY),
                                    span(WorkbenchSyncProtocol.formatTenths(cur[i]), NamedTextColor.WHITE),
                                    span(
                                            " (次Lv "
                                                    + WorkbenchSyncProtocol.formatSignedDeltaTenths(delta)
                                                    + ")",
                                            deltaColor))));
        }
        return lines;
    }

    static List<Component> formatAffixValueLines(AffixKind kind, CraftTables tables) {
        CraftTables effective = tables == null ? CraftTables.defaults() : tables;
        return List.of(
                affixValueLine(kind, effective, Rarity.COMMON, Rarity.UNCOMMON, Rarity.RARE),
                affixValueLine(kind, effective, Rarity.EPIC, Rarity.LEGENDARY));
    }

    private static Component affixValueLine(AffixKind kind, CraftTables tables, Rarity... rarities) {
        ArrayList<Component> parts = new ArrayList<>();
        for (Rarity rarity : rarities) {
            if (!parts.isEmpty()) {
                parts.add(span(" / ", NamedTextColor.DARK_GRAY));
            }
            parts.add(span(CraftTexts.rarityName(rarity), rarityColor(rarity)));
            parts.add(span(" " + tables.percent(kind, rarity) + "%", NamedTextColor.WHITE));
        }
        return joinLine(parts);
    }

    static String formatAffixValues(AffixKind kind, CraftTables tables) {
        CraftTables effective = tables == null ? CraftTables.defaults() : tables;
        StringBuilder builder = new StringBuilder();
        for (Rarity rarity : Rarity.values()) {
            if (!builder.isEmpty()) {
                builder.append(" / ");
            }
            builder.append(effective.percent(kind, rarity)).append("%");
        }
        return builder.toString();
    }

    static String candidateNames(GearKind gear) {
        if (gear == null || !gear.craftTarget()) {
            return "なし";
        }
        StringBuilder builder = new StringBuilder();
        for (AffixKind kind : AffixKind.applicable(gear)) {
            if (!builder.isEmpty()) {
                builder.append("・");
            }
            builder.append(CraftTexts.affixName(kind));
        }
        return builder.toString();
    }

    static boolean isStorageSlot(int slot) {
        return slot >= 0 && slot < STORAGE_SLOTS;
    }

    static boolean isStorageSlot(int slot, int storageSize) {
        return slot >= 0 && slot < Math.min(STORAGE_SLOTS, Math.max(0, storageSize));
    }

    static String slotLabel(int playerSlot, int heldSlot) {
        if (playerSlot == heldSlot && playerSlot >= 0 && playerSlot <= 8) {
            return "メインハンド (ホットバー " + (playerSlot + 1) + ")";
        }
        if (playerSlot == heldSlot) {
            return "メインハンド (スロット " + (playerSlot + 1) + ")";
        }
        if (playerSlot >= 0 && playerSlot <= 8) {
            return "ホットバー " + (playerSlot + 1);
        }
        if (playerSlot >= 9 && playerSlot < STORAGE_SLOTS) {
            return "インベントリ " + (playerSlot - 8);
        }
        return "スロット " + (playerSlot + 1);
    }

    private static Material iconFor(AffixKind kind) {
        return switch (kind) {
            case ATTACK -> Material.IRON_SWORD;
            case MINING -> Material.IRON_PICKAXE;
            case DURABILITY -> Material.ANVIL;
            case MOVE -> Material.FEATHER;
            case FALL -> Material.IRON_BOOTS;
            case LUCK -> Material.EMERALD;
            case HEALTH -> Material.GOLDEN_APPLE;
            case DEFENSE -> Material.SHIELD;
            case KNOCKBACK -> Material.IRON_CHESTPLATE;
            case HASTE -> Material.GOLDEN_SWORD;
            case CRIT -> Material.DIAMOND_AXE;
            case REACH -> Material.DIAMOND_PICKAXE;
        };
    }

    private static Material rarityIcon(Rarity rarity) {
        return switch (rarity) {
            case COMMON -> Material.GRAY_DYE;
            case UNCOMMON -> Material.LIME_DYE;
            case RARE -> Material.LIGHT_BLUE_DYE;
            case EPIC -> Material.MAGENTA_DYE;
            case LEGENDARY -> Material.ORANGE_DYE;
        };
    }

    static NamedTextColor rarityColor(Rarity rarity) {
        return switch (rarity) {
            case COMMON -> NamedTextColor.GRAY;
            case UNCOMMON -> NamedTextColor.GREEN;
            case RARE -> NamedTextColor.AQUA;
            case EPIC -> NamedTextColor.LIGHT_PURPLE;
            case LEGENDARY -> NamedTextColor.GOLD;
        };
    }
}
