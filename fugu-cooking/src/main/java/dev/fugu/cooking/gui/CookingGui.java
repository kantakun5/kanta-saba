package dev.fugu.cooking.gui;

import dev.fugu.cooking.ai.AiChefSuggestion;
import dev.fugu.cooking.buff.BossDishPrepApplier;
import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishCategory;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.IngredientGuideCatalog;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.BossDishLevels;
import dev.fugu.cooking.core.ChefJournalMilestone;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingRank;
import dev.fugu.cooking.core.DailyCookingRequest;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.daily.DailyCookingRequestService;
import dev.fugu.cooking.FuguCookingPlugin;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingOperationJournal;
import dev.fugu.cooking.db.CookingDatabase.DexEntry;
import dev.fugu.cooking.db.CookingDatabase.ProfileRow;
import dev.fugu.cooking.economy.CookingEconomy;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.ItemTokenResolver;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * 54-slot Chest GUI for {@code /cook}: Standard Dex (40 dishes, memory-album style),
 * shared AI Dex, Coin-Sink Shop (seasonings + all 5 placeable utensils) + Self-Sufficiency
 * Guide, Chef's Journal (seasoning/title rewards, zero coins), and AI Chef Consultation.
 * Strictly cancels all clicks/drags across top and bottom inventories via custom {@link Holder}.
 */
public final class CookingGui implements Listener {
    public static final Component TITLE =
            Component.text("グルメ料理図鑑", CookingTexts.GUI_TITLE_COLOR);

    private static final int GUI_SIZE = 54;
    private static final int PAGE_SIZE = 36;

    /** B-253 self-sufficiency guide: 12 crop seeds + 36 gathered/crafted ingredients over 18-slot pages. */
    public static final int GUIDE_PAGE_SIZE = 18;
    public static final int GUIDE_FIRST_SLOT = 27;

    public record GuideEntry(boolean crop, String id, String displayName) {}

    /** All guide entries in display order: crop seeds first, then non-crop ingredients (B-262 catalog). */
    public static List<GuideEntry> guideEntries() {
        List<GuideEntry> out = new ArrayList<>();
        for (IngredientGuideCatalog.GuideEntry entry : IngredientGuideCatalog.guideEntries()) {
            out.add(new GuideEntry(entry.crop(), entry.id(), entry.displayName()));
        }
        return List.copyOf(out);
    }

    /** Non-crop (gathered/crafted) ingredients shown after the crop seeds in the guide. */
    public static List<IngredientId> guideGatheredIngredients() {
        return IngredientGuideCatalog.nonCropIngredients();
    }

    /** Clamps a user-facing 1-based guide page (1..3) into range; helper for {@code /cook guide}. */
    public static int clampGuideUserPage(int userPage) {
        return Math.max(1, Math.min(guidePageCount(), userPage));
    }

    public static int guideEntryCount() {
        return guideEntries().size();
    }

    public static int guidePageCount() {
        int count = guideEntryCount();
        return Math.max(1, (count + GUIDE_PAGE_SIZE - 1) / GUIDE_PAGE_SIZE);
    }

    public static List<GuideEntry> guidePageEntries(int page) {
        List<GuideEntry> all = guideEntries();
        int clamped = Math.max(0, Math.min(page, guidePageCount() - 1));
        int start = clamped * GUIDE_PAGE_SIZE;
        int end = Math.min(start + GUIDE_PAGE_SIZE, all.size());
        return List.copyOf(all.subList(start, end));
    }

    public enum Tab {
        DEX,
        AI_DEX,
        SHOP,
        SEEDS,
        RANK,
        CHEF
    }

    public static final class Holder implements InventoryHolder {
        private final UUID viewerUuid;
        private Inventory inventory;
        private Tab activeTab;
        private DishCategory categoryFilter;
        private int page;

        public Holder(UUID viewerUuid, Tab activeTab, DishCategory categoryFilter, int page) {
            this.viewerUuid = Objects.requireNonNull(viewerUuid, "viewerUuid");
            this.activeTab = activeTab == null ? Tab.DEX : activeTab;
            this.categoryFilter = categoryFilter;
            this.page = Math.max(0, page);
        }

        public UUID viewerUuid() {
            return viewerUuid;
        }

        public Tab activeTab() {
            return activeTab;
        }

        public void activeTab(Tab activeTab) {
            Tab next = activeTab == null ? Tab.DEX : activeTab;
            if (next != this.activeTab) {
                this.page = 0;
            }
            this.activeTab = next;
        }

        public DishCategory categoryFilter() {
            return categoryFilter;
        }

        public void categoryFilter(DishCategory categoryFilter) {
            this.categoryFilter = categoryFilter;
            this.page = 0;
        }

        public int page() {
            return page;
        }

        public void page(int page) {
            this.page = Math.max(0, page);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final Plugin plugin;
    private final CookingConfig config;
    private final CookingDatabase database;
    private final CookingEconomy economy;
    private final AiRecipeService aiService;
    private final NamespacedKey actionKey;
    private final Set<UUID> inFlightPurchases = ConcurrentHashMap.newKeySet();
    private final Set<UUID> inFlightMilestones = ConcurrentHashMap.newKeySet();
    private final Set<UUID> inFlightConsults = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> lastConsultMsByPlayer = new ConcurrentHashMap<>();
    private DailyCookingRequestService dailyRequestService;

    public CookingGui(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            CookingEconomy economy,
            AiRecipeService aiService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.aiService = Objects.requireNonNull(aiService, "aiService");
        this.actionKey = new NamespacedKey(plugin, "cook_gui_action");
    }

    public void open(Player player) {
        openDex(player);
    }

    public void openDex(Player player) {
        openDex(player, null, 0);
    }

    public void openDex(Player player, DishCategory filter, int page) {
        openTab(player, Tab.DEX, filter, page);
    }

    public void openAiDex(Player player, int page) {
        openTab(player, Tab.AI_DEX, null, Math.max(0, page));
    }

    public void openShop(Player player) {
        openTab(player, Tab.SHOP, null, 0);
    }

    /** B-262: opens the self-sufficiency guide directly at a 1-based page (clamped to 1..3). */
    public void openGuide(Player player, int userPage) {
        int index = clampGuideUserPage(userPage) - 1;
        openTab(player, Tab.SHOP, null, index);
    }

    /** Wired by the plugin after construction (daily-request claim flow). */
    public void setDailyRequestService(DailyCookingRequestService dailyRequestService) {
        this.dailyRequestService = dailyRequestService;
    }

    public void openRank(Player player) {
        openTab(player, Tab.RANK, null, 0);
    }

    public void openChefTab(Player player) {
        openTab(player, Tab.CHEF, null, 0);
    }

    public void triggerChefConsult(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        long nowMs = System.currentTimeMillis();
        long cooldownMs = config.aiCooldownMs();
        Long lastMs = lastConsultMsByPlayer.get(uuid);
        if (lastMs != null && (nowMs - lastMs) < cooldownMs) {
            long remSec = Math.max(1L, ((cooldownMs - (nowMs - lastMs)) + 999L) / 1000L);
            CookingTexts.sendWarn(player, "AIシェフ相談のクールダウン中です（あと " + remSec + " 秒）");
            return;
        }
        if (!inFlightConsults.add(uuid)) {
            CookingTexts.sendWarn(player, "AIシェフが提案を作成中です。少しお待ちください。");
            return;
        }

        List<IngredientToken> heldTokens = scanHeldIngredients(player, 12);
        if (heldTokens.isEmpty()) {
            inFlightConsults.remove(uuid);
            CookingTexts.sendWarn(player, "インベントリに調理可能な食材が見つかりません。食材を持って相談してください。");
            return;
        }

        lastConsultMsByPlayer.put(uuid, nowMs);
        CookingTexts.sendInfo(player, "AIシェフが手持ち食材（" + heldTokens.size() + "種）からおすすめを考案中...");
        aiService.suggestChefAsync(uuid, heldTokens).whenComplete((suggestion, err) -> {
            if (!plugin.isEnabled()) {
                inFlightConsults.remove(uuid);
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    if (!plugin.isEnabled() || !player.isOnline()) {
                        return;
                    }
                    if (err != null || suggestion == null) {
                        CookingTexts.sendError(player, "AIシェフ相談に失敗しました。時間をおいて再度お試しください。");
                        return;
                    }
                    deliverChefSuggestion(player, suggestion);
                } finally {
                    inFlightConsults.remove(uuid);
                }
            });
        });
    }

    public void refresh(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Inventory top = player.getOpenInventory().getTopInventory();
        if (top.getHolder() instanceof Holder holder) {
            fill(player, top, holder);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!holder.viewerUuid().equals(player.getUniqueId())) {
            return;
        }
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        String action = readAction(event.getCurrentItem());
        if (action == null || action.isBlank() || "noop".equals(action)) {
            return;
        }
        clickSound(player);
        handleAction(player, holder, action);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    private void openTab(Player player, Tab tab, DishCategory filter, int page) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Holder holder = new Holder(player.getUniqueId(), tab, filter, page);
        Inventory inv = Bukkit.createInventory(holder, GUI_SIZE, TITLE);
        holder.inventory = inv;
        fill(player, inv, holder);
        player.openInventory(inv);
    }

    private void handleAction(Player player, Holder holder, String action) {
        if ("close".equals(action)) {
            player.closeInventory();
            return;
        }
        if (action.startsWith("tab:")) {
            String tabName = action.substring("tab:".length());
            try {
                Tab next = Tab.valueOf(tabName);
                holder.activeTab(next);
                fill(player, holder.getInventory(), holder);
            } catch (IllegalArgumentException ignored) {
            }
            return;
        }
        if (action.startsWith("cat:")) {
            String catName = action.substring("cat:".length());
            if ("ALL".equals(catName)) {
                holder.categoryFilter(null);
            } else {
                try {
                    holder.categoryFilter(DishCategory.valueOf(catName));
                } catch (IllegalArgumentException ignored) {
                    return;
                }
            }
            holder.activeTab(Tab.DEX);
            fill(player, holder.getInventory(), holder);
            return;
        }
        if ("page:prev".equals(action)) {
            holder.page(Math.max(0, holder.page() - 1));
            fill(player, holder.getInventory(), holder);
            return;
        }
        if ("page:next".equals(action)) {
            holder.page(holder.page() + 1);
            fill(player, holder.getInventory(), holder);
            return;
        }
        if ("toggle:minigame".equals(action)) {
            ProfileRow profile = loadProfileSafe(player.getUniqueId());
            boolean nextState = !profile.minigameEnabled();
            try {
                database.setMinigameEnabled(player.getUniqueId(), nextState, System.currentTimeMillis());
                CookingTexts.sendInfo(
                        player,
                        "調理ミニゲームを「" + (nextState ? "ON" : "簡略化") + "」に切り替えました。");
            } catch (SQLException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed to toggle minigame setting", ex);
            }
            fill(player, holder.getInventory(), holder);
            return;
        }
        if (action.startsWith("buy:seasoning:")) {
            String id = action.substring("buy:seasoning:".length());
            SeasoningType.byId(id).ifPresent(type -> purchaseSeasoning(player, type));
            return;
        }
        if ("buy:skillet".equals(action)) {
            purchaseUtensil(player, UtensilType.IRON_SKILLET);
            return;
        }
        if (action.startsWith("buy:utensil:")) {
            String id = action.substring("buy:utensil:".length());
            UtensilType.byId(id).ifPresent(type -> purchaseUtensil(player, type));
            return;
        }
        if ("open:seeds".equals(action)) {
            holder.activeTab(Tab.SEEDS);
            holder.page(0);
            fill(player, holder.getInventory(), holder);
            return;
        }
        if (action.startsWith("buy:seed:")) {
            String id = action.substring("buy:seed:".length());
            CropType.byId(id).ifPresent(crop -> purchaseSeed(player, crop));
            return;
        }
        if ("daily:claim".equals(action)) {
            claimDailyRequest(player);
            return;
        }
        if (action.startsWith("journal:claim:")) {
            String id = action.substring("journal:claim:".length());
            ChefJournalMilestone.byId(id).ifPresent(m -> claimJournalMilestone(player, holder, m));
            return;
        }
        if (action.startsWith("journal:equip:")) {
            String id = action.substring("journal:equip:".length());
            ChefJournalMilestone.byId(id).ifPresent(m -> equipJournalTitle(player, holder, m));
            return;
        }
        if ("chef:consult".equals(action)) {
            triggerChefConsult(player);
        }
    }

    private void fill(Player player, Inventory inv, Holder holder) {
        ItemStack filler = fillerPane();
        for (int slot = 0; slot < GUI_SIZE; slot++) {
            inv.setItem(slot, filler);
        }

        ProfileRow profile = loadProfileSafe(player.getUniqueId());
        int totalPages = switch (holder.activeTab()) {
            case DEX -> drawDexTab(inv, player, holder, profile);
            case AI_DEX -> drawAiDexTab(inv, holder);
            case SHOP -> drawShopTab(inv, player, holder);
            case SEEDS -> {
                drawSeedShopTab(inv, player, holder);
                yield 1;
            }
            case RANK -> {
                drawRankTab(inv, player, profile);
                yield 1;
            }
            case CHEF -> {
                drawChefTab(inv, player);
                yield 1;
            }
        };
        drawBottomBar(inv, holder, profile, totalPages);
    }

    private int drawDexTab(Inventory inv, Player player, Holder holder, ProfileRow profile) {
        Map<String, DexEntry> dexById = loadDexMapSafe(player.getUniqueId());
        DishDefinition todaySpecial = DailySpecial.forToday();
        // B-251/B-268: boss-dishes.enabled（既定OFF）のときはボス料理を一切表示しない。
        // ゲートON時はプレイヤーの農林料理師レベルで絞る（Lv10で基本2種、Lv30で4種）。
        boolean bossDishesEnabled = config.bossDishesEnabled();
        int harvesterLevel = BossDishLevels.harvesterChefLevel(player);
        List<DishDefinition> visibleAll = DishCatalog.visibleDishes(bossDishesEnabled, harvesterLevel);
        long bossVisibleCount = visibleAll.stream().filter(DishDefinition::isBossDish).count();
        int cookedStandard = 0;
        int threeStarStandard = 0;
        for (DishDefinition def : visibleAll) {
            DexEntry entry = dexById.get(def.id());
            if (entry != null) {
                cookedStandard++;
                if (entry.bestStars() >= 3) {
                    threeStarStandard++;
                }
            }
        }

        DishCategory currentFilter = holder.categoryFilter();
        if (bossVisibleCount == 0 && currentFilter == DishCategory.BOSS_FEAST) {
            currentFilter = null;
        }
        inv.setItem(0, categoryButton("ALL", "すべて (" + visibleAll.size() + ")", Material.BOOK, currentFilter == null));
        inv.setItem(1, categoryButton(DishCategory.JAPANESE_SEAFOOD.name(),
                "和食・海鮮 (" + DishCatalog.byCategory(DishCategory.JAPANESE_SEAFOOD).size() + ")",
                Material.COD, currentFilter == DishCategory.JAPANESE_SEAFOOD));
        inv.setItem(2, categoryButton(DishCategory.HEARTY_MEAT.name(),
                "麺・ガッツリ肉 (" + DishCatalog.byCategory(DishCategory.HEARTY_MEAT).size() + ")",
                Material.COOKED_BEEF, currentFilter == DishCategory.HEARTY_MEAT));
        inv.setItem(3, categoryButton(DishCategory.EXPLORATION_WORK.name(),
                "探索・作業飯 (" + DishCatalog.byCategory(DishCategory.EXPLORATION_WORK).size() + ")",
                Material.IRON_PICKAXE, currentFilter == DishCategory.EXPLORATION_WORK));
        inv.setItem(4, categoryButton(DishCategory.SWEETS_DRINKS.name(),
                "スイーツ・飲料 (" + DishCatalog.byCategory(DishCategory.SWEETS_DRINKS).size() + ")",
                Material.CAKE, currentFilter == DishCategory.SWEETS_DRINKS));
        inv.setItem(5, categoryButton(DishCategory.FEAST_PLATTER.name(),
                "ごちそう大皿 (" + DishCatalog.byCategory(DishCategory.FEAST_PLATTER).size() + ")",
                Material.BOWL, currentFilter == DishCategory.FEAST_PLATTER));
        if (bossVisibleCount > 0) {
            // B-251/B-268: 既存DEXタブ内の区分追加（新規タブ・画面は作らない）。スロット6は従来未使用。
            // 解禁済みボス料理の件数だけを表示する（Lv10=2、Lv30=4）。
            inv.setItem(6, categoryButton(DishCategory.BOSS_FEAST.name(),
                    "覇王の饗宴 (" + bossVisibleCount + ")",
                    Material.NETHERITE_INGOT, currentFilter == DishCategory.BOSS_FEAST));
        }

        inv.setItem(7, button(
                Material.CAMPFIRE,
                "noop",
                "本日のまかない: " + todaySpecial.displayName(),
                NamedTextColor.GOLD,
                List.of(
                        "カテゴリ: " + todaySpecial.category().displayName(),
                        "推奨器具: " + todaySpecial.preferredStation().displayName(),
                        "初回調理で料理人XPが 2倍 になります！"),
                true));

        CookingRank rank = CookingRank.forLevel(profile.rankLevel());
        inv.setItem(8, button(
                Material.KNOWLEDGE_BOOK,
                "noop",
                "お手本レシピ帳（思い出アルバム）: " + cookedStandard + " / " + visibleAll.size(),
                NamedTextColor.AQUA,
                List.of(
                        "思い出アルバムとして定番" + visibleAll.size() + "種の発見・最高★・調理回数を記録します",
                        "推奨器具: " + allStationNamesLine(),
                        "★★★ 達成: " + threeStarStandard + " / " + visibleAll.size(),
                        "現在ランク: Lv." + rank.level() + " " + rank.title()),
                false));

        final DishCategory filterForList = currentFilter;
        List<DishDefinition> list = filterForList == null
                ? visibleAll
                : visibleAll.stream().filter(d -> d.category() == filterForList).toList();
        int totalPages = Math.max(1, (list.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(0, Math.min(holder.page(), totalPages - 1));
        holder.page(page);

        int start = page * PAGE_SIZE;
        for (int i = 0; i < PAGE_SIZE && start + i < list.size(); i++) {
            DishDefinition dish = list.get(start + i);
            DexEntry entry = dexById.get(dish.id());
            boolean isSpecial = todaySpecial.id().equals(dish.id());
            inv.setItem(9 + i, buildDishDexItem(dish, entry, isSpecial));
        }
        return totalPages;
    }

    private ItemStack buildDishDexItem(DishDefinition dish, DexEntry entry, boolean isDailySpecial) {
        boolean discovered = entry != null;
        int bestStars = discovered ? entry.bestStars() : 0;
        NamedTextColor titleColor;
        if (!discovered) {
            titleColor = NamedTextColor.GRAY;
        } else if (bestStars >= 3) {
            titleColor = NamedTextColor.GOLD;
        } else if (bestStars == 2) {
            titleColor = NamedTextColor.YELLOW;
        } else {
            titleColor = NamedTextColor.GREEN;
        }

        String title = dish.displayName() + (isDailySpecial ? " [本日まかない]" : "");
        List<Component> lore = new ArrayList<>();
        if (discovered) {
            lore.add(loreLine("発見済み " + CookingTexts.stars(bestStars) + " (調理 " + entry.cookCount() + " 回)", NamedTextColor.GOLD));
            lore.add(loreLine("最高★: " + CookingTexts.stars(bestStars), NamedTextColor.GOLD));
        } else {
            lore.add(loreLine("未発見 ● 食材を集めて作ってみよう", NamedTextColor.DARK_GRAY));
        }
        lore.add(loreLine("カテゴリ: " + dish.category().displayName() + " / 推奨: " + dish.preferredStation().displayName(), NamedTextColor.GRAY));
        lore.add(loreLine("必要食材: " + CookingTexts.formatIngredients(dish.ingredients()), NamedTextColor.WHITE));
        lore.add(loreLine("効果(★1): " + CookingTexts.formatBuffsSummary(dish.buffs(), dish.satiety()), NamedTextColor.GREEN));
        String bossPrepLine = BossDishPrepApplier.formatBossPrep(dish.bossPrep());
        if (!bossPrepLine.isEmpty()) {
            lore.add(loreLine("対ボス効果(10分): " + bossPrepLine, NamedTextColor.AQUA));
        }
        if (!dish.preferredFishIds().isEmpty()) {
            List<String> fishNames = new ArrayList<>();
            for (String fishId : dish.preferredFishIds()) {
                fishNames.add(FishBonusLogic.displayNameFor(fishId));
            }
            lore.add(loreLine("相性の良い魚: " + String.join(" / ", fishNames), NamedTextColor.AQUA));
        }
        if (dish.isFeastPlatter()) {
            lore.add(loreLine("ごちそう大皿: 設置して最大8人前シェア可能", NamedTextColor.YELLOW));
        }
        if (isDailySpecial) {
            lore.add(loreLine("★ 本日のまかない対象（XP 2倍）", NamedTextColor.GOLD));
        }

        ItemStack icon = CookingItems.createDisplayModelItem(dish.itemModelId());
        ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(title, titleColor).decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            if (bestStars >= 3) {
                meta.setEnchantmentGlintOverride(true);
            }
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "noop");
            icon.setItemMeta(meta);
        }
        return icon;
    }

    private int drawAiDexTab(Inventory inv, Holder holder) {
        int totalCount = 0;
        try {
            totalCount = database.countAiRecipes();
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to count AI recipes", ex);
        }
        int totalPages = Math.max(1, (totalCount + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(0, Math.min(holder.page(), totalPages - 1));
        holder.page(page);

        inv.setItem(4, button(
                Material.NETHER_STAR,
                "noop",
                "AI 創作図鑑（サーバー共有）",
                NamedTextColor.GOLD,
                List.of(
                        "登録レシピ総数: " + totalCount + " 件",
                        "ページ: " + (page + 1) + " / " + totalPages,
                        "AI創作は無料 " + config.aiDailyLimit() + " 回/日、超過は "
                                + CookingTexts.formatCoins(config.aiOverflowCostCoins()) + "/回 のSINK課金です（キャッシュ命中は無料）",
                        "対応器具（全6種）: " + allStationNamesLine(),
                        "未登録の食材コンボで作ると新レシピとして共有登録されます"),
                false));

        List<AiRecipeRecord> rows = List.of();
        try {
            rows = database.listAiRecipes(PAGE_SIZE, page * PAGE_SIZE);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to list AI recipes", ex);
        }

        if (rows.isEmpty()) {
            inv.setItem(22, button(
                    Material.PAPER,
                    "noop",
                    "まだ AI 創作料理がありません",
                    NamedTextColor.GRAY,
                    List.of("全6器具（大釜・鉄フライパン・まな板・石窯・喫茶台・囲炉裏）へ自由な食材を入れてみよう！"),
                    false));
            return totalPages;
        }

        for (int i = 0; i < PAGE_SIZE && i < rows.size(); i++) {
            inv.setItem(9 + i, buildAiDexItem(rows.get(i)));
        }
        return totalPages;
    }

    private ItemStack buildAiDexItem(AiRecipeRecord record) {
        NamedTextColor titleColor = record.bizarre()
                ? NamedTextColor.DARK_PURPLE
                : (record.synergy() >= 4 ? NamedTextColor.GOLD : NamedTextColor.AQUA);
        List<String> ingNames = new ArrayList<>();
        for (String rawToken : record.ingredientTokens()) {
            try {
                ingNames.add(IngredientToken.parse(rawToken).japaneseName());
            } catch (IllegalArgumentException ex) {
                ingNames.add(rawToken);
            }
        }
        boolean satiety = !record.bizarre() && record.buffs().stream().anyMatch(BuffSpec::satiety);

        List<Component> lore = new ArrayList<>();
        lore.add(loreLine("初代考案者: " + record.discovererName(), NamedTextColor.GRAY));
        lore.add(loreLine("器具: " + record.station().displayName() + " / 器: " + record.vessel().displayName(), NamedTextColor.GRAY));
        lore.add(loreLine("相性評価: " + CookingTexts.synergyStars(record.synergy()) + " (調理 " + record.timesCooked() + " 回)", NamedTextColor.GOLD));
        lore.add(loreLine("材料: " + (ingNames.isEmpty() ? "不明" : String.join(" / ", ingNames)), NamedTextColor.WHITE));
        if (!record.comment().isBlank()) {
            lore.add(loreLine("「" + record.comment() + "」", NamedTextColor.YELLOW));
        }
        String effectText = record.bizarre()
                ? "珍味効果（短時間・安全）"
                : CookingTexts.formatBuffsSummary(record.buffs(), satiety);
        lore.add(loreLine("効果: " + effectText, record.bizarre() ? NamedTextColor.RED : NamedTextColor.GREEN));

        ItemStack icon = CookingItems.createDisplayModelItem(record.vessel().modelId());
        ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(record.displayName(), titleColor).decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            if (!record.bizarre() && record.synergy() >= 5) {
                meta.setEnchantmentGlintOverride(true);
            }
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "noop");
            icon.setItemMeta(meta);
        }
        return icon;
    }

    private int drawShopTab(Inventory inv, Player player, Holder holder) {
        inv.setItem(4, button(
                Material.GOLD_INGOT,
                "noop",
                "調味料＆調理器具ショップ",
                NamedTextColor.GOLD,
                List.of(
                        "コインで隠し味調味料3種と設置型調理器具5種すべてを購入できます",
                        "作物・食材は下のガイドを参考に自給自足できます",
                        "種は左上の種ショップで購入できます（マロン解放後 " + config.seedCoins() + "C）"),
                false));

        inv.setItem(0, dailyRequestCard(player));
        inv.setItem(8, button(
                Material.WHEAT_SEEDS,
                "open:seeds",
                "種ショップ（" + CropType.values().length + "種）",
                NamedTextColor.GREEN,
                List.of(
                        "12種の作物の種を 1 個 " + CookingTexts.formatCoins(config.seedCoins()) + " で購入できます",
                        config.requireFoodTraderUnlock()
                                ? "購入には食料品商『マロン』の解放が必要です"
                                : "いつでも購入できます",
                        "▶ クリックして種ショップを開く"),
                false));

        inv.setItem(10, shopSeasoningButton(SeasoningType.SECRET_DASHI, config.secretDashiCoins()));
        inv.setItem(12, shopSeasoningButton(SeasoningType.SPECIAL_SPICE, config.specialSpiceCoins()));
        inv.setItem(14, shopSeasoningButton(SeasoningType.GOLD_LEAF, config.goldLeafCoins()));
        inv.setItem(16, shopUtensilButton(UtensilType.IRON_SKILLET));
        inv.setItem(19, shopUtensilButton(UtensilType.CUTTING_BOARD));
        inv.setItem(21, shopUtensilButton(UtensilType.STONE_OVEN));
        inv.setItem(23, shopUtensilButton(UtensilType.CAFE_COUNTER));
        inv.setItem(25, shopUtensilButton(UtensilType.SMOKER_HEARTH));

        inv.setItem(26, button(
                Material.COMPASS,
                "noop",
                "自給自足ガイド（作物" + CropType.values().length + "種 ＆ 採取"
                        + guideGatheredIngredients().size() + "種 ＆ 器具クラフト）",
                NamedTextColor.YELLOW,
                selfSufficiencyGuideLore(),
                false));

        int totalPages = guidePageCount();
        int page = Math.max(0, Math.min(holder.page(), totalPages - 1));
        holder.page(page);

        List<GuideEntry> entries = guidePageEntries(page);
        for (int i = 0; i < entries.size(); i++) {
            GuideEntry entry = entries.get(i);
            ItemStack icon;
            if (entry.crop()) {
                CropType crop = CropType.byId(entry.id()).orElseThrow();
                icon = CookingItems.createDisplayModelItem(crop.seedModelId());
                ItemMeta meta = icon.getItemMeta();
                if (meta != null) {
                    meta.displayName(Component.text(crop.seedDisplayName(), NamedTextColor.GREEN)
                            .decoration(TextDecoration.ITALIC, false));
                    meta.lore(List.of(
                            loreLine("収穫素材: " + crop.harvestIngredient().displayName(), NamedTextColor.WHITE),
                            loreLine(IngredientGuideCatalog.seedSourceText(crop), NamedTextColor.GRAY),
                            loreLine("栽培: 耕地へ右クリック植え・骨粉で成長促進", NamedTextColor.AQUA)));
                    meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "noop");
                    icon.setItemMeta(meta);
                }
            } else {
                IngredientId ing = IngredientId.byId(entry.id()).orElseThrow();
                icon = CookingItems.createDisplayModelItem(ing.modelId());
                ItemMeta meta = icon.getItemMeta();
                if (meta != null) {
                    meta.displayName(Component.text(ing.displayName(), NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false));
                    meta.lore(List.of(
                            loreLine(guideSourceText(ing), NamedTextColor.GRAY),
                            loreLine("大釜や鉄フライパンへ投入して調理", NamedTextColor.WHITE)));
                    meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "noop");
                    icon.setItemMeta(meta);
                }
            }
            inv.setItem(GUIDE_FIRST_SLOT + i, icon);
        }
        return totalPages;
    }

    private ItemStack dailyRequestCard(Player player) {
        DailyCookingRequest request = dailyRequestService != null
                ? dailyRequestService.todayRequest()
                : DailyCookingRequest.forToday(config);
        IngredientId ingredient = request.ingredient();
        int held = DailyCookingRequestService.countHeld(player, ingredient);
        boolean completed = isDailyCompleted(player.getUniqueId(), request.dayKey());
        String status = DailyCookingRequestService.statusText(held, request.requiredCount(), completed);
        List<String> lore = new ArrayList<>();
        lore.add("食材: " + ingredient.displayName() + "（必要 " + request.requiredCount() + " 個）");
        lore.add("所持: " + held + " 個 / 状態: " + status);
        lore.add("報酬: " + request.rewardCoins() + "C ＋ おまかせ種 1 個");
        lore.add(IngredientGuideCatalog.ingredientSourceText(ingredient));
        lore.add(completed ? "本日は完了済みです（02:00 JST に更新）" : "▶ クリックして納品する");
        return button(
                Material.WRITABLE_BOOK,
                completed ? "noop" : "daily:claim",
                "本日のマロン依頼: " + ingredient.displayName(),
                completed ? NamedTextColor.GRAY : NamedTextColor.YELLOW,
                lore,
                completed);
    }

    private boolean isDailyCompleted(UUID uuid, String dayKey) {
        if (dailyRequestService != null) {
            return dailyRequestService.isCompleted(uuid, dayKey);
        }
        try {
            return database.findDailyRequestClaim(dayKey, uuid)
                    .map(CookingDatabase.DailyRequestClaimRow::completed)
                    .orElse(false);
        } catch (SQLException ex) {
            return false;
        }
    }

    private void drawSeedShopTab(Inventory inv, Player player, Holder holder) {
        inv.setItem(4, button(
                Material.WHEAT_SEEDS,
                "noop",
                "種ショップ",
                NamedTextColor.GREEN,
                List.of(
                        "12種すべての作物の種を 1 個 " + CookingTexts.formatCoins(config.seedCoins()) + " で購入できます",
                        config.requireFoodTraderUnlock()
                                ? "購入には食料品商『マロン』の解放が必要です"
                                : "いつでも購入できます",
                        "購入上限はありません（1 回で 1 個）"),
                false));
        CropType[] crops = CropType.values();
        for (int i = 0; i < crops.length; i++) {
            inv.setItem(9 + i, seedShopButton(player, crops[i]));
        }
        inv.setItem(22, button(
                Material.ARROW,
                "tab:SHOP",
                "ショップへ戻る",
                NamedTextColor.AQUA,
                List.of("調味料・器具ショップへ戻ります"),
                false));
    }

    private ItemStack seedShopButton(Player player, CropType crop) {
        ItemStack icon = CookingItems.createSeed(crop, 1);
        ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(crop.seedDisplayName() + " を購入", NamedTextColor.GREEN)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                    loreLine("作物: " + crop.displayName() + "（収穫素材: " + crop.harvestIngredient().displayName() + "）", NamedTextColor.WHITE),
                    loreLine("価格: " + CookingTexts.formatCoins(config.seedCoins()), NamedTextColor.GOLD),
                    loreLine("所持: " + countHeldSeeds(player, crop) + " 個", NamedTextColor.AQUA),
                    loreLine(config.requireFoodTraderUnlock()
                            ? "条件: 食料品商『マロン』解放後に購入できます"
                            : "条件: いつでも購入できます", NamedTextColor.YELLOW),
                    loreLine("▶ クリックして 1 個購入", NamedTextColor.GREEN)));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "buy:seed:" + crop.id());
            icon.setItemMeta(meta);
        }
        return icon;
    }

    private static int countHeldSeeds(Player player, CropType crop) {
        if (player == null || crop == null) {
            return 0;
        }
        int total = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack != null && !stack.getType().isAir()
                    && CookingItems.readSeedCrop(stack).filter(c -> c == crop).isPresent()) {
                total += Math.max(0, stack.getAmount());
            }
        }
        ItemStack offhand = player.getInventory().getItemInOffHand();
        if (offhand != null && !offhand.getType().isAir()
                && CookingItems.readSeedCrop(offhand).filter(c -> c == crop).isPresent()) {
            total += Math.max(0, offhand.getAmount());
        }
        return total;
    }

    /** B-262 seed purchase: trader-unlock fail-closed (when gated), then the shared SINK path. */
    private void purchaseSeed(Player player, CropType crop) {
        UUID uuid = player.getUniqueId();
        if (!inFlightPurchases.add(uuid)) {
            CookingTexts.sendWarn(player, "購入処理中です。完了までお待ちください。");
            return;
        }
        if (!config.requireFoodTraderUnlock()) {
            chargeSeed(player, uuid, crop);
            return;
        }
        dev.fugu.cooking.CookingEquipmentProvider.isFoodTraderUnlockedAsync(uuid).whenComplete((unlocked, err) -> {
            if (!plugin.isEnabled()) {
                inFlightPurchases.remove(uuid);
                return;
            }
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (err == null && DailyCookingRequestService.canPurchaseSeed(config, unlocked)) {
                        chargeSeed(player, uuid, crop);
                    } else {
                        inFlightPurchases.remove(uuid);
                        if (player.isOnline()) {
                            CookingTexts.sendError(player,
                                    "種の購入には食料品商『マロン』の解放が必要です。街のマロンに話しかけて解放してください");
                        }
                    }
                });
            } catch (RuntimeException ex) {
                inFlightPurchases.remove(uuid);
            }
        });
    }

    private void chargeSeed(Player player, UUID uuid, CropType crop) {
        UUID nonce = UUID.randomUUID();
        long coins = config.seedCoins();
        if (!beginOnlinePurchaseOperation(uuid, nonce, "seed", crop.id(), coins)) {
            inFlightPurchases.remove(uuid);
            if (player.isOnline()) {
                CookingTexts.sendError(player, "購入処理に失敗しました (ERROR)");
            }
            return;
        }
        try {
            economy.chargeSeedAsync(uuid, crop, nonce).whenComplete((res, err) ->
                    handlePurchaseComplete(
                            player, uuid, nonce, "seed", crop.id(), crop.seedDisplayName(), coins,
                            () -> CookingItems.createSeed(crop, 1), res, err, nonce.toString()));
        } catch (RuntimeException | LinkageError ex) {
            inFlightPurchases.remove(uuid);
            if (player.isOnline()) {
                CookingTexts.sendError(player, "購入処理に失敗しました (ERROR)");
            }
        }
    }

    private void claimDailyRequest(Player player) {
        if (dailyRequestService == null) {
            CookingTexts.sendError(player, "デイリー依頼サービスが利用できません。時間をおいて再度お試しください。");
            return;
        }
        dailyRequestService.claim(player, outcome -> {
            if (!player.isOnline()) {
                return;
            }
            switch (outcome.status()) {
                case SUCCESS -> {
                    player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.25f);
                    CookingTexts.sendSuccess(player, outcome.message());
                }
                case ALREADY_COMPLETED, INSUFFICIENT_ITEMS, BUSY ->
                        CookingTexts.sendWarn(player, outcome.message());
                default -> CookingTexts.sendError(player, outcome.message());
            }
            refresh(player);
        });
    }

    private static String guideSourceText(IngredientId ing) {
        return IngredientGuideCatalog.ingredientSourceText(ing);
    }

    private ItemStack shopSeasoningButton(SeasoningType type, long priceCoins) {
        ItemStack icon = CookingItems.createSeasoning(type, 1);
        ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            NamedTextColor color = type == SeasoningType.GOLD_LEAF ? NamedTextColor.GOLD : NamedTextColor.YELLOW;
            meta.displayName(Component.text(type.displayName() + " を購入", color)
                    .decoration(TextDecoration.ITALIC, false));
            String effectDesc = type.forceThreeStars()
                    ? "仕上げ投入で品質 ★★★ 確定"
                    : (type.durationBonusPercent() > 0
                            ? "品質 +" + type.qualityBonus() + " / バフ時間 +" + type.durationBonusPercent() + "%"
                            : "品質 +" + type.qualityBonus());
            meta.lore(List.of(
                    loreLine("効果: " + effectDesc, NamedTextColor.AQUA),
                    loreLine("価格: " + CookingTexts.formatCoins(priceCoins), NamedTextColor.GOLD),
                    loreLine("▶ クリックして 1 個購入", NamedTextColor.GREEN)));
            meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "buy:seasoning:" + type.id());
            icon.setItemMeta(meta);
        }
        return icon;
    }

    private ItemStack shopUtensilButton(UtensilType type) {
        long priceCoins = config.utensilPriceCoins(type);
        ItemStack icon = CookingItems.createUtensil(type, 1);
        ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(type.displayName() + " を購入", NamedTextColor.WHITE)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                    loreLine("対応器具: " + type.station().displayName(), NamedTextColor.AQUA),
                    loreLine("設置: " + utensilPlacementText(type), NamedTextColor.AQUA),
                    loreLine("遊び方: " + utensilPlayText(type), NamedTextColor.GREEN),
                    loreLine("クラフト: " + utensilRecipeText(type), NamedTextColor.GRAY),
                    loreLine("価格: " + CookingTexts.formatCoins(priceCoins), NamedTextColor.GOLD),
                    loreLine("設備: 食料品商『マロン』解放後に共通購入（郵便 /fugu claim で受取）", NamedTextColor.YELLOW),
                    loreLine("▶ クリックして 1 個購入", NamedTextColor.GREEN)));
            meta.getPersistentDataContainer().set(
                    actionKey, PersistentDataType.STRING, "buy:utensil:" + type.id());
            icon.setItemMeta(meta);
        }
        return icon;
    }

    private static String utensilRecipeText(UtensilType type) {
        return switch (type) {
            case IRON_SKILLET -> "鉄3＋棒「III / _S_」";
            case CUTTING_BOARD -> "鉄1＋木材3「_I_ / PPP」";
            case STONE_OVEN -> "レンガ3＋窯＋丸石3「BBB / BFB / CCC」";
            case CAFE_COUNTER -> "ガラス瓶2＋砂糖＋木材3「GSG / PPP」";
            case SMOKER_HEARTH -> "鉄2＋丸石4＋燻製器「ICI / CSC / CCC」";
        };
    }

    private static String utensilPlacementText(UtensilType type) {
        return switch (type) {
            case IRON_SKILLET -> "焚き火の上に右クリックで設置";
            case CUTTING_BOARD, STONE_OVEN, CAFE_COUNTER, SMOKER_HEARTH ->
                    "固体ブロックの上面に右クリックで設置";
        };
    }

    private static String utensilPlayText(UtensilType type) {
        return switch (type) {
            case IRON_SKILLET -> "マウス上振りフランベ3回（＋クリック補助）";
            case CUTTING_BOARD -> "右クリック刻みのリズム切り3拍ミニゲーム";
            case STONE_OVEN -> "焼き色ゲージの黄金帯で取り出す石窯焼き（焦げロスト無し）";
            case CAFE_COUNTER -> "シェイク→クリーム→仕上げの3段階盛り付けミニゲーム";
            case SMOKER_HEARTH -> "放置熟成：120秒→★1 / 240秒→★2 / 360秒→★3（焦げロスト無し）";
        };
    }

    private List<String> selfSufficiencyGuideLore() {
        List<String> lore = new ArrayList<>();
        lore.add("ショップで食材は販売していません");
        lore.add("作物" + CropType.values().length + "種・採取/討伐/大釜クラフト"
                + guideGatheredIngredients().size() + "種を下欄でページ送り確認できます");
        lore.add("ワールドの探索・農業・採掘・大釜クラフトで集めましょう！");
        lore.add("【調理器具クラフト（ショップ購入も可）】");
        for (UtensilType type : UtensilType.values()) {
            lore.add(type.displayName() + ": " + utensilRecipeText(type));
        }
        lore.add("【全6器具の特徴】");
        lore.add("ポイポイ大釜: バニラ大釜＋熱源、火加減バー2拍");
        lore.add("鉄フライパン: 焚き火上設置、フランベ3回");
        lore.add("檜まな板＆包丁台: 固体上設置、リズム切り3拍");
        lore.add("レンガ石窯オーブン: 固体上設置、焼き色帯で取り出し");
        lore.add("喫茶・スイーツ台: 固体上設置、シェイク→クリーム→仕上げ");
        lore.add("囲炉裏・燻製器: 固体上設置、120/240/360秒の熟成で★1→★3");
        return lore;
    }

    private static String allStationNamesLine() {
        List<String> names = new ArrayList<>();
        for (DishStation station : DishStation.values()) {
            names.add(station.displayName());
        }
        return String.join(" / ", names);
    }

    private void drawRankTab(Inventory inv, Player player, ProfileRow profile) {
        CookingRank rank = CookingRank.forLevel(profile.rankLevel());
        long xp = profile.xp();
        CookingRank nextRank = rank.next();
        double ratio = rank.progressRatio(xp);
        int filledBars = Math.max(0, Math.min(10, (int) Math.round(ratio * 10.0)));
        String bar = "●".repeat(filledBars) + "○".repeat(10 - filledBars);

        int[] journal = loadJournalCounters(player.getUniqueId(), profile);
        int aiUsedToday = loadAiUsageTodaySafe(player.getUniqueId());

        inv.setItem(4, button(
                Material.NETHER_STAR,
                "noop",
                "シェフ手帳（料理人ランク＆称号）",
                NamedTextColor.GOLD,
                List.of(
                        "料理人ランク: Lv." + rank.level() + " " + rank.title(),
                        "現在装備中の称号: " + (profile.title() == null || profile.title().isBlank()
                                ? "（なし）" : "「" + profile.title() + "」"),
                        "本日のAI創作利用: " + aiUsedToday + " / " + config.aiDailyLimit() + " 回（無料）",
                        "超過分は " + CookingTexts.formatCoins(config.aiOverflowCostCoins()) + "/回 のSINK課金です",
                        "AI創作初考案（珍味除く）: " + journal[0] + " 品",
                        "★★★調理（丁寧）: " + journal[1] + " 回",
                        "大皿おもてなし人数: " + journal[2] + " 人",
                        "★★★熟練器具: " + journal[3] + " / 6"),
                false));

        List<String> rankLore = new ArrayList<>();
        rankLore.add("料理人ランク: Lv." + rank.level() + " " + rank.title());
        rankLore.add("累計経験値: " + xp + " XP");
        rankLore.add("品質スコア補正: +" + rank.qualityBonusPercent() + "%");
        if (rank.extraFeastServings() > 0) {
            rankLore.add("Lv.10特典: ごちそう大皿 +" + rank.extraFeastServings() + "人前");
        }
        rankLore.add("現在装備中の称号: " + (profile.title() == null || profile.title().isBlank()
                ? "（なし）" : "「" + profile.title() + "」"));
        rankLore.add("本日のAI創作利用: " + aiUsedToday + " / " + config.aiDailyLimit() + " 回（無料）");
        inv.setItem(11, button(
                Material.EXPERIENCE_BOTTLE,
                "noop",
                "Lv." + rank.level() + " " + rank.title(),
                NamedTextColor.GOLD,
                rankLore,
                rank.level() >= 10));

        List<String> barLore = new ArrayList<>();
        barLore.add("進捗: " + bar + " (" + Math.round(ratio * 100.0) + "%)");
        if (nextRank != null) {
            barLore.add("次のランク: Lv." + nextRank.level() + " " + nextRank.title());
            barLore.add("あと " + rank.xpToNext(xp) + " XP で昇格");
        } else {
            barLore.add("最高ランク到達済み！");
        }
        inv.setItem(13, button(
                Material.ENCHANTED_BOOK,
                "noop",
                "ランク経験値バー",
                NamedTextColor.AQUA,
                barLore,
                false));

        DishDefinition todaySpecial = DailySpecial.forToday();
        inv.setItem(15, button(
                Material.CAMPFIRE,
                "noop",
                "本日のまかない: " + todaySpecial.displayName(),
                NamedTextColor.YELLOW,
                List.of(
                        "日替わり切替: 毎日 02:00 JST",
                        "対象料理の初回調理で XP 2倍ボーナス"),
                true));

        int[] milestoneSlots = {19, 20, 21, 28, 29, 30, 37, 38, 39, 41, 42};
        ChefJournalMilestone[] milestones = ChefJournalMilestone.values();
        for (int i = 0; i < milestones.length && i < milestoneSlots.length; i++) {
            ChefJournalMilestone milestone = milestones[i];
            boolean claimed = profile.hasClaimedMilestone(milestone.id());
            int progress = ChefJournalMilestone.progressFor(
                    milestone, journal[0], journal[1], journal[2], journal[3]);
            boolean achieved = milestone.isAchieved(progress);
            String label = milestone.axis().displayName() + ": " + milestone.title();
            List<String> lore = new ArrayList<>();
            lore.add("達成条件: " + milestone.axis().displayName() + " "
                    + milestone.requiredCount() + journalAxisUnit(milestone.axis()));
            lore.add("現在進捗: " + progress + " / " + milestone.requiredCount() + " "
                    + CookingTexts.progressBar(progress, milestone.requiredCount(), 10));
            lore.add("解放称号: 「" + milestone.title() + "」");
            lore.add("ご褒美調味料: " + seasoningRewardLine(milestone));
            lore.add("コイン報酬: 0（コインは発行されません）");
            Material mat;
            NamedTextColor col;
            String action;
            boolean glint;
            if (claimed) {
                boolean equipped = milestone.title().equals(profile.title());
                mat = Material.LIME_DYE;
                col = NamedTextColor.GREEN;
                lore.add(equipped ? "状態: ● 獲得済み・装備中" : "状態: ● 獲得済み・クリックで称号を装備");
                lore.add("▶ クリックで称号を付け替え");
                action = "journal:equip:" + milestone.id();
                glint = equipped;
            } else if (achieved) {
                mat = Material.EMERALD;
                col = NamedTextColor.GOLD;
                lore.add("状態: ● 達成済み・未受取");
                lore.add("▶ クリックして調味料を受け取り称号を解放＆装備！");
                action = "journal:claim:" + milestone.id();
                glint = true;
            } else {
                mat = Material.GRAY_DYE;
                col = NamedTextColor.GRAY;
                lore.add("状態: ○ 未達成");
                action = "noop";
                glint = false;
            }
            inv.setItem(milestoneSlots[i], button(mat, action, label, col, lore, glint));
        }
    }

    private void drawChefTab(Inventory inv, Player player) {
        inv.setItem(4, button(
                Material.WRITABLE_BOOK,
                "noop",
                "AI シェフに相談",
                NamedTextColor.GOLD,
                List.of(
                        "現在の手持ち食材をスキャンし、おすすめ料理をチャット提案します",
                        "AI創作は無料 " + config.aiDailyLimit() + " 回/日、超過は "
                                + CookingTexts.formatCoins(config.aiOverflowCostCoins()) + "/回 のSINK課金です",
                        "対応器具（全6種）: " + allStationNamesLine()),
                false));

        List<IngredientToken> held = scanHeldIngredients(player, 18);
        if (held.isEmpty()) {
            inv.setItem(22, button(
                    Material.BARRIER,
                    "noop",
                    "手持ち食材が見つかりません",
                    NamedTextColor.GRAY,
                    List.of("食材をインベントリに入れてから相談してください"),
                    false));
        } else {
            for (int i = 0; i < held.size() && i < 18; i++) {
                IngredientToken token = held.get(i);
                ItemStack preview = previewStackForToken(token);
                ItemMeta meta = preview.getItemMeta();
                if (meta != null) {
                    meta.displayName(Component.text(token.japaneseName(), NamedTextColor.WHITE)
                            .decoration(TextDecoration.ITALIC, false));
                    meta.lore(List.of(loreLine("スキャン済み手持ち食材", NamedTextColor.GRAY)));
                    meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, "noop");
                    preview.setItemMeta(meta);
                }
                inv.setItem(9 + i, preview);
            }
        }

        inv.setItem(31, button(
                Material.ENCHANTED_BOOK,
                "chef:consult",
                "▶ AI シェフに相談する",
                NamedTextColor.GREEN,
                List.of(
                        "手持ち食材（" + held.size() + " 種）をもとに提案を作成します",
                        "AI創作は無料 " + config.aiDailyLimit() + " 回/日、超過は "
                                + CookingTexts.formatCoins(config.aiOverflowCostCoins()) + "/回",
                        "全6器具対応: " + allStationNamesLine(),
                        "結果はチャット欄へ通知されます（CD " + config.aiCooldownSeconds() + "秒）"),
                true));
    }

    private void drawBottomBar(Inventory inv, Holder holder, ProfileRow profile, int totalPages) {
        Tab active = holder.activeTab();
        inv.setItem(45, tabButton(Tab.DEX, "お手本レシピ帳", Material.BOOK, active == Tab.DEX));
        inv.setItem(46, tabButton(Tab.AI_DEX, "AI創作図鑑", Material.NETHER_STAR, active == Tab.AI_DEX));
        inv.setItem(47, tabButton(Tab.SHOP, "ショップ＆素材", Material.GOLD_INGOT,
                active == Tab.SHOP || active == Tab.SEEDS));
        inv.setItem(48, tabButton(Tab.RANK, "シェフ手帳", Material.EXPERIENCE_BOTTLE, active == Tab.RANK));
        inv.setItem(49, tabButton(Tab.CHEF, "AIシェフ相談", Material.WRITABLE_BOOK, active == Tab.CHEF));

        int page = holder.page();
        boolean hasPrev = totalPages > 1 && page > 0;
        boolean hasNext = totalPages > 1 && page + 1 < totalPages;
        inv.setItem(50, button(
                Material.ARROW,
                hasPrev ? "page:prev" : "noop",
                "◀ 前のページ",
                hasPrev ? NamedTextColor.AQUA : NamedTextColor.DARK_GRAY,
                List.of((page + 1) + " / " + totalPages + " ページ"),
                false));
        inv.setItem(51, button(
                Material.ARROW,
                hasNext ? "page:next" : "noop",
                "▶ 次のページ",
                hasNext ? NamedTextColor.AQUA : NamedTextColor.DARK_GRAY,
                List.of((page + 1) + " / " + totalPages + " ページ"),
                false));

        boolean mgOn = profile.minigameEnabled();
        inv.setItem(52, button(
                mgOn ? Material.REDSTONE_TORCH : Material.LEVER,
                "toggle:minigame",
                "ミニゲーム: " + (mgOn ? "ON" : "簡略化"),
                mgOn ? NamedTextColor.GREEN : NamedTextColor.YELLOW,
                List.of(
                        mgOn ? "現在: タイミング＆フランベ操作有効" : "現在: 簡略化モード（自動進行）",
                        "▶ クリックして切り替え（保存済み）"),
                false));

        inv.setItem(53, button(
                Material.BARRIER,
                "close",
                "閉じる",
                NamedTextColor.RED,
                List.of("料理図鑑を閉じます"),
                false));
    }

    private void purchaseSeasoning(Player player, SeasoningType type) {
        UUID uuid = player.getUniqueId();
        if (!inFlightPurchases.add(uuid)) {
            CookingTexts.sendWarn(player, "購入処理中です。完了までお待ちください。");
            return;
        }
        long coins = switch (type) {
            case SECRET_DASHI -> config.secretDashiCoins();
            case SPECIAL_SPICE -> config.specialSpiceCoins();
            case GOLD_LEAF -> config.goldLeafCoins();
        };
        UUID nonce = UUID.randomUUID();
        if (!beginOnlinePurchaseOperation(uuid, nonce, "seasoning", type.id(), coins)) {
            inFlightPurchases.remove(uuid);
            if (player.isOnline()) {
                CookingTexts.sendError(player, "購入処理に失敗しました (ERROR)");
            }
            return;
        }
        economy.chargeSeasoningAsync(uuid, type, nonce).whenComplete((res, err) ->
                handlePurchaseComplete(
                        player, uuid, nonce, "seasoning", type.id(), type.displayName(), coins,
                        () -> CookingItems.createSeasoning(type, 1), res, err, nonce.toString()));
    }

    /**
     * B-238: utensils purchase only via the common facade (quote + commit; Core mail delivery).
     * The legacy direct utensil charge is removed from this surface entirely; unlock and
     * emergency-stop checks are fail-closed inside the coordinator.
     */
    private void purchaseUtensil(Player player, UtensilType type) {
        UUID uuid = player.getUniqueId();
        if (!player.hasPermission("fugu.villager.buy")) {
            CookingTexts.sendError(player, "設備購入の権限がありません。");
            return;
        }
        // No sync unlock probe on the main thread: the coordinator re-verifies the food-trader
        // unlock fail-closed at quote and commit time and returns TRADER_LOCKED.
        if (!inFlightPurchases.add(uuid)) {
            CookingTexts.sendWarn(player, "購入処理中です。完了までお待ちください。");
            return;
        }
        CookingTexts.sendInfo(player, "購入手続き中...");
        try {
            dev.fugu.cooking.CookingEquipmentProvider
                    .buyCommonAsync(uuid, type, "cooking-gui", 0L)
                    .whenComplete((result, err) ->
                            handleEquipmentPurchaseComplete(player, uuid, type, result, err));
        } catch (RuntimeException | LinkageError ex) {
            inFlightPurchases.remove(uuid);
            CookingTexts.sendError(player, "購入処理に失敗しました (SERVER_CONTRACT_UNSUPPORTED)");
        }
    }

    private void handleEquipmentPurchaseComplete(
            Player player,
            UUID uuid,
            UtensilType type,
            dev.fugu.api.trader.TraderEquipmentService.EquipmentPurchaseResult result,
            Throwable err) {
        if (!plugin.isEnabled()) {
            inFlightPurchases.remove(uuid);
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    if (err == null && result != null && result.ok()) {
                        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.25f);
                        CookingTexts.sendSuccess(
                                player,
                                "「" + type.displayName() + "」の購入が確定しました。`/fugu claim` で受け取れます");
                    } else if (player.isOnline()) {
                        dev.fugu.api.trader.EquipmentRejectReason reason =
                                result != null && result.rejectReasonOrNull() != null
                                        ? result.rejectReasonOrNull()
                                        : dev.fugu.api.trader.EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED;
                        CookingTexts.sendError(
                                player,
                                dev.fugu.cooking.CookingEquipmentProvider.rejectMessage(reason));
                    }
                } finally {
                    inFlightPurchases.remove(uuid);
                }
                refresh(player);
            });
        } catch (RuntimeException ex) {
            inFlightPurchases.remove(uuid);
        }
    }

    private void handlePurchaseComplete(
            Player player,
            UUID uuid,
            UUID nonce,
            String itemKind,
            String itemId,
            String displayName,
            long coins,
            java.util.function.Supplier<ItemStack> itemFactory,
            CookingEconomy.TxResult res,
            Throwable err,
            String operationId) {
        boolean paidOk = err == null && res != null && res.ok();
        boolean commitUnknown = err != null || (res != null && res.isCommitUnknown());
        if (!plugin.isEnabled()) {
            if (paidOk) {
                queuePendingDeliverySafe(uuid, nonce, itemKind, itemId, coins);
                markOnlinePurchaseUnknown(operationId, "PLUGIN_DISABLED");
            } else if (commitUnknown) {
                markOnlinePurchaseUnknown(operationId, "COMMIT_UNKNOWN");
            } else {
                markOnlinePurchaseDenied(operationId, res);
            }
            inFlightPurchases.remove(uuid);
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            try {
                if (paidOk) {
                    if (!plugin.isEnabled() || !player.isOnline() || player.isDead()) {
                        queuePendingDeliverySafe(uuid, nonce, itemKind, itemId, coins);
                        markOnlinePurchaseUnknown(operationId, "NOT_DELIVERED_ONLINE");
                        return;
                    }
                    // B-271 revised §8.3 async-return re-check: never give directly while
                    // the operation lifecycle is blocked; queue durably for the delivery
                    // engine (which itself refuses while blocked) instead.
                    if (database.isOperationLifecycleBlocked()) {
                        queuePendingDeliverySafe(uuid, nonce, itemKind, itemId, coins);
                        markOnlinePurchaseUnknown(operationId, "JOURNAL_INCOMPLETE");
                        CookingTexts.sendWarn(player, "購入結果を確認中です。時間をおいて確認してください");
                        return;
                    }
                    // B-271 revised §8.3: staged DELIVERY child (own durable op + fixed
                    // key) is PROCESSING before the actual handover; the charge parent is
                    // confirmed only after handover AND the recipient receipt (save +
                    // readback verified) are confirmed under the same delivery op/item.
                    // Charge-commit-unknown never reaches here (retained UNKNOWN above).
                    CookingOperationJournal opsJournal = database.operationJournal();
                    String deliveryOpId = CookingOperationJournal.stageOpId(operationId, "DELIVERY");
                    boolean deliveryBegun = opsJournal.beginOperation(deliveryOpId, operationId,
                            "DELIVERY", "DELIVERY", "-", "-", "cook-deliver-" + nonce,
                            uuid.toString(), itemKind + "_" + itemId, coins,
                            System.currentTimeMillis())
                            && opsJournal.markOperationProcessing(deliveryOpId);
                    if (!deliveryBegun) {
                        queuePendingDeliverySafe(uuid, nonce, itemKind, itemId, coins);
                        markOnlinePurchaseUnknown(operationId, "DELIVERY_INTENT_FAILED");
                        CookingTexts.sendWarn(player, "購入結果を確認中です。時間をおいて確認してください");
                        return;
                    }
                    // B-271 P2-5: a throwing handover records UNKNOWN on the DELIVERY
                    // child + charge parent and falls back to the pending notice below;
                    // it must never strand PROCESSING ops or claim success.
                    boolean handedOver = FuguCookingPlugin.handoverOnlinePurchaseOrUnknown(
                            () -> giveOrDrop(player, itemFactory.get()), opsJournal, deliveryOpId,
                            operationId, plugin.getLogger());
                    if (!handedOver) {
                        CookingTexts.sendWarn(player, "購入結果を確認中です。時間をおいて確認してください");
                        return;
                    }
                    boolean receiptVerified = recordOnlinePurchaseReceipt(player, nonce)
                            && verifyOnlinePurchaseReceipt(player, nonce);
                    if (!receiptVerified) {
                        opsJournal.markOperationUnknown(deliveryOpId, "RECEIPT_FAILED");
                        markOnlinePurchaseUnknown(operationId, "RECEIPT_FAILED");
                        CookingTexts.sendWarn(player, "購入結果を確認中です。時間をおいて確認してください");
                        return;
                    }
                    boolean confirmed = opsJournal.markOperationConfirmed(deliveryOpId)
                            && opsJournal.markOperationConfirmed(operationId);
                    if (!confirmed) {
                        markOnlinePurchaseUnknown(operationId, "CONFIRM_FAILED");
                        CookingTexts.sendWarn(player, "購入結果を確認中です。時間をおいて確認してください");
                        return;
                    }
                    releaseOnlinePurchaseReceipt(player, nonce);
                    player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.25f);
                    CookingTexts.sendSuccess(
                            player,
                            "「" + displayName + "」を購入しました（-" + CookingTexts.formatCoins(coins) + "）");
                } else if (player.isOnline()) {
                    if (commitUnknown) {
                        // B-271 §8.3: COMMIT_UNKNOWN is retained as OP_UNKNOWN; neither a
                        // success nor a definitive failure is shown for it.
                        markOnlinePurchaseUnknown(operationId, "COMMIT_UNKNOWN");
                        CookingTexts.sendWarn(player, "購入結果を確認中です。時間をおいて確認してください");
                    } else if (res != null && res.nsf()) {
                        markOnlinePurchaseDenied(operationId, res);
                        CookingTexts.sendError(player, "コインが不足しています（必要: " + CookingTexts.formatCoins(coins) + "）");
                    } else {
                        markOnlinePurchaseDenied(operationId, res);
                        String code = res != null ? res.errorCode().name() : "ERROR";
                        CookingTexts.sendError(player, "購入処理に失敗しました (" + code + ")");
                    }
                }
                refresh(player);
            } finally {
                inFlightPurchases.remove(uuid);
            }
        });
    }

    /**
     * B-271 revised §8.3: fsyncs + reads back OP_BEGIN (fixed charge key derived exactly as
     * {@link CookingEconomy#chargeSinkAsync} derives it) and OP_PROCESSING in the separate
     * operation journal before the charge call. Refuses with no charge attempted while the
     * lifecycle is blocked (legacy load incomplete or ops journal degraded).
     */
    private boolean beginOnlinePurchaseOperation(
            UUID uuid, UUID nonce, String itemKind, String itemId, long coins) {
        if (database.isOperationLifecycleBlocked()) {
            plugin.getLogger().log(Level.SEVERE, "Refusing online purchase because the "
                    + "operation lifecycle is blocked; no charge was attempted");
            return false;
        }
        String chargeKey = "cook-sink-" + itemKind + "_" + itemId + "-" + nonce;
        CookingOperationJournal journal = database.operationJournal();
        return journal.beginOperation(nonce.toString(), "ONLINE_PURCHASE", chargeKey, "-",
                uuid.toString(), itemKind + "_" + itemId, coins, System.currentTimeMillis())
                && journal.markOperationProcessing(nonce.toString());
    }

    private void markOnlinePurchaseUnknown(String operationId, String reasonCode) {
        if (operationId == null) {
            return;
        }
        try {
            database.operationJournal().markOperationUnknown(operationId, reasonCode);
        } catch (RuntimeException ignored) {
        }
    }

    private void markOnlinePurchaseDenied(String operationId, CookingEconomy.TxResult res) {
        if (operationId == null) {
            return;
        }
        String reason = res != null && res.errorCode() != null
                ? res.errorCode().name() : "VALIDATION_FAILED";
        try {
            database.operationJournal().markOperationDenied(operationId, reason);
        } catch (RuntimeException ignored) {
        }
    }

    /** Fresh-store readback: the receipt must be present when re-read from the player's PDC. */
    private boolean verifyOnlinePurchaseReceipt(Player player, UUID nonce) {
        try {
            return new FuguCookingPlugin.PlayerPdcReceiptStore(
                    player, new NamespacedKey(plugin, "delivery_receipts"))
                    .hasReceipt(nonce.toString(), 0);
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to verify online purchase receipt");
            return false;
        }
    }

    private boolean recordOnlinePurchaseReceipt(Player player, UUID nonce) {
        try {
            new FuguCookingPlugin.PlayerPdcReceiptStore(
                    player, new NamespacedKey(plugin, "delivery_receipts"))
                    .recordReceipt(nonce.toString(), 0);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to record online purchase receipt");
            return false;
        }
    }

    private void releaseOnlinePurchaseReceipt(Player player, UUID nonce) {
        try {
            new FuguCookingPlugin.PlayerPdcReceiptStore(
                    player, new NamespacedKey(plugin, "delivery_receipts"))
                    .releaseReceipt(nonce.toString(), 0);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    public void awaitPendingPurchases(long maxWaitMs) {
        long deadline = System.currentTimeMillis() + Math.max(0L, maxWaitMs);
        while (!inFlightPurchases.isEmpty() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void queuePendingDeliverySafe(
            UUID playerUuid, UUID nonce, String itemKind, String itemId, long coins) {
        if (database.isClosed()) {
            plugin.getLogger().warning(
                    "b271-online-delivery reason=QUEUE_SKIPPED_DB_CLOSED pending shop delivery not queued");
            return;
        }
        try {
            database.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    nonce.toString(),
                    playerUuid.toString(),
                    itemKind,
                    itemId,
                    1,
                    coins,
                    System.currentTimeMillis()));
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "b271-online-delivery reason=QUEUE_DELIVERY_FAILED ex="
                    + ex.getClass().getSimpleName());
        }
    }

    /**
     * Chef's Journal claim (案 B): atomically marks the milestone claimed in the DB
     * first, then grants seasoning items only (zero coins) and equips the unlocked title.
     */
    private void claimJournalMilestone(Player player, Holder holder, ChefJournalMilestone milestone) {
        UUID uuid = player.getUniqueId();
        if (!inFlightMilestones.add(uuid)) {
            CookingTexts.sendWarn(player, "報酬の受取処理中です。");
            return;
        }
        try {
            long nowMs = System.currentTimeMillis();
            ProfileRow profile = loadProfileSafe(uuid);
            if (profile.hasClaimedMilestone(milestone.id())) {
                CookingTexts.sendWarn(player, "その称号はすでに獲得済みです。クリックで装備できます。");
                return;
            }
            int[] journal = loadJournalCounters(uuid, profile);
            int progress = ChefJournalMilestone.progressFor(
                    milestone, journal[0], journal[1], journal[2], journal[3]);
            if (!milestone.isAchieved(progress)) {
                CookingTexts.sendWarn(player, "まだ達成条件を満たしていません（現在 " + progress
                        + " / " + milestone.requiredCount() + "）。");
                return;
            }
            // Atomic claim first: only after this succeeds are items granted (never coins).
            database.markMilestoneClaimed(uuid, milestone.id(), milestone.title(), nowMs);
            for (Map.Entry<SeasoningType, Integer> reward : milestone.rewards().entrySet()) {
                giveOrDrop(player, CookingItems.createSeasoning(reward.getKey(), reward.getValue()));
            }
            database.setActiveTitle(uuid, milestone.title(), System.currentTimeMillis());
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.25f);
            CookingTexts.sendSuccess(player, "シェフ手帳のご褒美を受け取りました！（" + seasoningRewardLine(milestone) + "）");
            CookingTexts.sendHighlight(player, "称号「" + milestone.title() + "」を解放＆装備しました！");
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to claim chef journal milestone", ex);
            CookingTexts.sendError(player, "報酬の受取に失敗しました。時間をおいて再度お試しください。");
        } finally {
            inFlightMilestones.remove(uuid);
        }
        if (player.getOpenInventory().getTopInventory().getHolder() == holder) {
            fill(player, holder.getInventory(), holder);
        }
    }

    private void equipJournalTitle(Player player, Holder holder, ChefJournalMilestone milestone) {
        UUID uuid = player.getUniqueId();
        try {
            ProfileRow profile = loadProfileSafe(uuid);
            if (!profile.hasClaimedMilestone(milestone.id())) {
                CookingTexts.sendWarn(player, "まだその称号は解放されていません。");
                return;
            }
            database.setActiveTitle(uuid, milestone.title(), System.currentTimeMillis());
            CookingTexts.sendInfo(player, "称号「" + milestone.title() + "」を装備しました。");
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to equip chef journal title", ex);
            CookingTexts.sendError(player, "称号の装備に失敗しました。");
        }
        if (player.getOpenInventory().getTopInventory().getHolder() == holder) {
            fill(player, holder.getInventory(), holder);
        }
    }

    /** [aiDiscoveries(excl. bizarre), threeStarCooks, feastGuestsServed, masteredStations]. */
    private int[] loadJournalCounters(UUID uuid, ProfileRow profile) {
        int aiDiscoveries = 0;
        try {
            aiDiscoveries = database.countAiDiscoveriesByPlayer(uuid);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to count AI discoveries", ex);
        }
        int mastered = profile == null || profile.masteredStations() == null
                ? 0 : Math.min(6, profile.masteredStations().size());
        return new int[] {
            aiDiscoveries,
            profile == null ? 0 : profile.threeStarCooks(),
            profile == null ? 0 : profile.feastGuestsServed(),
            mastered
        };
    }

    private int loadAiUsageTodaySafe(UUID uuid) {
        try {
            return database.getAiUsage(uuid, DailySpecial.currentDayKey())
                    .map(CookingDatabase.AiDailyUsageRow::count)
                    .orElse(0);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to load AI daily usage", ex);
            return 0;
        }
    }

    private static String journalAxisUnit(ChefJournalMilestone.Axis axis) {
        return switch (axis) {
            case AI_DISCOVERIES -> "品（珍味除く）";
            case THREE_STAR_COOKS -> "回";
            case FEAST_HOSPITALITY -> "人";
            case STATION_MASTERY -> "種の器具で★3";
        };
    }

    private static String seasoningRewardLine(ChefJournalMilestone milestone) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<SeasoningType, Integer> entry : milestone.rewards().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                parts.add(entry.getKey().displayName() + " ×" + entry.getValue());
            }
        }
        return parts.isEmpty() ? "なし" : String.join(" / ", parts);
    }

    private void deliverChefSuggestion(Player player, AiChefSuggestion suggestion) {
        player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.7f, 1.2f);
        CookingTexts.sendHighlight(player, "【AIシェフの提案】" + suggestion.title());
        CookingTexts.sendInfo(player, suggestion.advice());
        if (!suggestion.targetDishId().isBlank()) {
            // ゲートOFF時・レベル不足時はボス料理をおすすめ表示しない（AI側でも受理しない二重防御）。
            DishCatalog.byId(suggestion.targetDishId())
                    .filter(dish -> DishCatalog.isVisibleOnGate(
                            dish, config.bossDishesEnabled(), BossDishLevels.harvesterChefLevel(player)))
                    .ifPresent(dish -> {
                CookingTexts.sendInfo(
                        player,
                        "おすすめ定番: " + dish.displayName()
                                + "（推奨: " + dish.preferredStation().displayName()
                                + " / 食材: " + CookingTexts.formatIngredients(dish.ingredients()) + "）");
            });
        }
    }

    private static List<IngredientToken> scanHeldIngredients(Player player, int maxUnique) {
        Map<String, IngredientToken> unique = new LinkedHashMap<>();
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            collectToken(stack, unique, maxUnique);
            if (unique.size() >= maxUnique) {
                break;
            }
        }
        if (unique.size() < maxUnique) {
            collectToken(player.getInventory().getItemInOffHand(), unique, maxUnique);
        }
        return List.copyOf(unique.values());
    }

    private static void collectToken(ItemStack stack, Map<String, IngredientToken> unique, int maxUnique) {
        if (stack == null || stack.getType().isAir() || unique.size() >= maxUnique) {
            return;
        }
        ItemTokenResolver.resolveToken(stack).ifPresent(token -> unique.putIfAbsent(token.canonical(), token));
    }

    private static ItemStack previewStackForToken(IngredientToken token) {
        if (token.kind() == IngredientToken.Kind.INGREDIENT && token.asIngredient().isPresent()) {
            return CookingItems.createDisplayModelItem(token.asIngredient().get().modelId());
        }
        if (token.kind() == IngredientToken.Kind.SEASONING && token.asSeasoning().isPresent()) {
            return CookingItems.createDisplayModelItem(token.asSeasoning().get().modelId());
        }
        if (token.kind() == IngredientToken.Kind.MATERIAL) {
            Material mat = Material.matchMaterial(token.id());
            if (mat != null && mat.isItem()) {
                return new ItemStack(mat, 1);
            }
        }
        if (token.kind() == IngredientToken.Kind.CUSTOM_FISH) {
            return new ItemStack(Material.COD, 1);
        }
        return new ItemStack(Material.PAPER, 1);
    }

    private ProfileRow loadProfileSafe(UUID uuid) {
        try {
            return database.getOrCreateProfile(uuid, System.currentTimeMillis());
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to load cook_profile", ex);
            return new ProfileRow(uuid.toString(), 0L, 1, true, Set.of(), "", "", 0L);
        }
    }

    private Map<String, DexEntry> loadDexMapSafe(UUID uuid) {
        Map<String, DexEntry> map = new LinkedHashMap<>();
        try {
            for (DexEntry entry : database.listDexEntries(uuid)) {
                map.put(entry.dishId(), entry);
            }
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to load cook_dex", ex);
        }
        return map;
    }

    private ItemStack categoryButton(String catKey, String label, Material mat, boolean selected) {
        return button(
                mat,
                "cat:" + catKey,
                label,
                selected ? NamedTextColor.GOLD : NamedTextColor.AQUA,
                List.of(selected ? "● 選択中" : "クリックで絞り込み"),
                selected);
    }

    private ItemStack tabButton(Tab tab, String label, Material mat, boolean selected) {
        return button(
                mat,
                "tab:" + tab.name(),
                label,
                selected ? NamedTextColor.GOLD : NamedTextColor.AQUA,
                List.of(selected ? "● 表示中" : "クリックで切り替え"),
                selected);
    }

    private ItemStack button(
            Material mat,
            String action,
            String title,
            NamedTextColor color,
            List<String> loreLines,
            boolean glint) {
        ItemStack stack = new ItemStack(mat, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            for (String line : loreLines) {
                if (line != null && !line.isBlank()) {
                    lore.add(loreLine(line, NamedTextColor.GRAY));
                }
            }
            meta.lore(lore);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            if (glint) {
                meta.setEnchantmentGlintOverride(true);
            }
            if (action != null && !action.isBlank()) {
                meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static ItemStack fillerPane() {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null
                ? null
                : meta.getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    private static Component loreLine(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static void giveOrDrop(Player player, ItemStack item) {
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(item);
        for (ItemStack extra : overflow.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), extra);
        }
    }

    private static void clickSound(Player player) {
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
    }
}
