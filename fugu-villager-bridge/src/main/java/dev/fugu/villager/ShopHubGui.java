package dev.fugu.villager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.kyori.adventure.text.Component;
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

/** /shop hub (9 traders) and cross-trader search results GUI. */
public final class ShopHubGui {
    public static final String ACTION_OPEN_TRADER = "open_trader";
    public static final String ACTION_OPEN_BLACKMARKET_SELL = "open_bm_sell";
    public static final String ACTION_HUB = "hub";
    public static final String ACTION_PREV = "prev";
    public static final String ACTION_NEXT = "next";
    public static final String ACTION_CLOSE = "close";
    public static final String ACTION_NOOP = "noop";

    private final FuguVillagerBridgePlugin plugin;
    private final VillagerPricing pricing;
    private final NamespacedKey keyAction;
    private final NamespacedKey keyTraderId;
    private final NamespacedKey keyPage;

    public ShopHubGui(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
        this.pricing = new VillagerPricing(plugin);
        this.keyAction = new NamespacedKey(plugin, "hub_action");
        this.keyTraderId = new NamespacedKey(plugin, "hub_trader_id");
        this.keyPage = new NamespacedKey(plugin, "hub_target_page");
    }

    public void openHub(Player player) {
        if (player == null) {
            return;
        }
        ShopHubHolder holder = new ShopHubHolder(player.getUniqueId(), ShopHubHolder.View.HUB, null, 0);
        Inventory inv =
                Bukkit.createInventory(
                        holder,
                        27,
                        Component.text("トレーダーショップ一覧", NamedTextColor.GOLD)
                                .decoration(TextDecoration.BOLD, true));
        holder.setInventory(inv);
        fillHub(player, inv);
        player.openInventory(inv);
    }

    public void openSearch(Player player, String query, int page) {
        if (player == null) {
            return;
        }
        String clean = query == null ? "" : query.trim();
        List<TraderSearch.Result> results =
                TraderSearch.search(plugin.traders(), plugin.equipmentRegistry(), clean);
        int totalPages = VillagerTradeGuiLayout.totalPages(results.size());
        int clampedPage = VillagerTradeGuiLayout.clampPage(page, totalPages);
        ShopHubHolder holder =
                new ShopHubHolder(
                        player.getUniqueId(), ShopHubHolder.View.SEARCH, clean, clampedPage);
        String title =
                "検索: "
                        + clean
                        + (totalPages > 1 ? " (" + (clampedPage + 1) + "/" + totalPages + ")" : "");
        Inventory inv =
                Bukkit.createInventory(
                        holder,
                        54,
                        Component.text(title, NamedTextColor.GOLD)
                                .decoration(TextDecoration.BOLD, true));
        holder.setInventory(inv);
        fillSearch(player, inv, clean, results, clampedPage, totalPages);
        player.openInventory(inv);
    }

    private void fillHub(Player player, Inventory inv) {
        Collection<TraderDefinition> traders = plugin.traders().all();
        Set<String> unlocked = plugin.traders().unlockedTraders(player);
        int slot = 0;
        for (TraderDefinition def : traders) {
            if (slot >= 18) {
                break;
            }
            boolean isUnlocked = unlocked.contains(def.id());
            inv.setItem(slot++, traderCard(player, def, isUnlocked));
        }
        inv.setItem(
                18,
                button(
                        Material.COMPASS,
                        ACTION_NOOP,
                        "横断検索",
                        NamedTextColor.AQUA,
                        List.of(
                                Component.text("/shop search <語>", NamedTextColor.YELLOW)
                                        .decoration(TextDecoration.ITALIC, false),
                                Component.text("日本語・英語・店名で全トレーダー検索", NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false))));
        boolean bmUnlocked = unlocked.contains("blackmarket");
        inv.setItem(
                22,
                button(
                        Material.GOLD_INGOT,
                        ACTION_OPEN_BLACKMARKET_SELL,
                        "闇市 なんでも買取",
                        bmUnlocked ? NamedTextColor.GOLD : NamedTextColor.GRAY,
                        List.of(
                                Component.text("/shop sell でも直通", NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false),
                                Component.text(
                                                bmUnlocked
                                                        ? "クリックで闇市の売却タブを開く"
                                                        : "未解放 — 拠点の闇市NPCを訪問してください",
                                                bmUnlocked ? NamedTextColor.AQUA : NamedTextColor.RED)
                                        .decoration(TextDecoration.ITALIC, false))));
        inv.setItem(
                26,
                button(
                        Material.BARRIER,
                        ACTION_CLOSE,
                        "閉じる",
                        NamedTextColor.RED,
                        List.of()));
    }

    private ItemStack traderCard(Player player, TraderDefinition def, boolean unlocked) {
        ItemStack icon = new ItemStack(iconFor(def));
        ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text(
                                    def.displayName(),
                                    unlocked ? NamedTextColor.GREEN : NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false));
            int tier = plugin.traders().tier(player, def.id());
            int rep = plugin.traders().reputation(player, def.id());
            int next = plugin.traders().progression().nextTierPoints(tier);
            String discount = plugin.traders().progression().formatDiscount(tier);
            String deliveryState =
                    plugin.traders()
                            .deliveryFor(player, def)
                            .map(offer -> offer.completed() ? "納品済み" : "納品未")
                            .orElse("納品なし");
            int extraPotions =
                    def.includeFuguPotions() && PotionSoftDep.available()
                            ? PotionSoftDep.pricedKinds().size()
                            : 0;
            TraderEquipmentRegistry registry = plugin.equipmentRegistry();
            var registryOffers = registry == null ? List.<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer>of() : registry.offersForTrader(def.id());
            var displayedCookingList =
                    TraderEquipmentRegistry.displayedCookingUtensils(
                            def.includeFuguCooking(),
                            CookingSoftDep.available(),
                            CookingSoftDep.available() ? CookingSoftDep.utensilIds() : List.of(),
                            registryOffers);
            int equipmentExtra =
                    ShopCompanionBridge.unrepresentedRegistryOffers(
                                    def,
                                    registryOffers,
                                    displayedCookingList,
                                    def.includeFuguPotions()
                                            && PotionSoftDep.available()
                                            && PotionSoftDep.pricedKinds()
                                                    .contains(PotionSoftDep.ALCHEMY_CAULDRON_KIND))
                            .size();
            int shownCooking = displayedCookingList.size();
            List<Component> lore = new ArrayList<>();
            lore.add(
                    Component.text(
                                    "取扱: "
                                            + def.items().size()
                                            + "品"
                                            + (extraPotions > 0 ? " + 極端ポーション" + extraPotions + "種" : "")
                                            + (shownCooking > 0 ? " + 調理器具" + shownCooking + "種（定価）" : "")
                                            + (equipmentExtra > 0 ? " + 設備" + equipmentExtra + "種" : ""),
                                    NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text(
                                    "なじみ度 "
                                            + rep
                                            + (next > 0 ? "/" + next : " (MAX)")
                                            + "（"
                                            + plugin.traders().progression().tierName(tier)
                                            + "） / 割引 "
                                            + discount,
                                    NamedTextColor.LIGHT_PURPLE)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text("本日の納品: " + deliveryState, NamedTextColor.YELLOW)
                            .decoration(TextDecoration.ITALIC, false));
            if (unlocked) {
                lore.add(
                        Component.text("解放済み — クリックで遠隔取引を開く", NamedTextColor.AQUA)
                                .decoration(TextDecoration.ITALIC, false));
                meta.setEnchantmentGlintOverride(true);
            } else {
                lore.add(
                        Component.text("未解放 — 拠点のNPCを訪問すると解放", NamedTextColor.RED)
                                .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            var pdc = meta.getPersistentDataContainer();
            pdc.set(keyAction, PersistentDataType.STRING, ACTION_OPEN_TRADER);
            pdc.set(keyTraderId, PersistentDataType.STRING, def.id());
            pdc.set(keyPage, PersistentDataType.INTEGER, 0);
            icon.setItemMeta(meta);
        }
        return icon;
    }

    private void fillSearch(
            Player player,
            Inventory inv,
            String query,
            List<TraderSearch.Result> results,
            int page,
            int totalPages) {
        Set<String> unlocked = plugin.traders().unlockedTraders(player);
        int from = page * VillagerTradeGuiLayout.MAX_ITEMS_PER_PAGE;
        if (results.isEmpty()) {
            inv.setItem(
                    22,
                    button(
                            Material.BARRIER,
                            ACTION_NOOP,
                            "該当なし",
                            NamedTextColor.RED,
                            List.of(
                                    Component.text("別の語で検索してください", NamedTextColor.GRAY)
                                            .decoration(TextDecoration.ITALIC, false))));
        } else {
            for (int i = 0;
                    i < VillagerTradeGuiLayout.MAX_ITEMS_PER_PAGE && from + i < results.size();
                    i++) {
                TraderSearch.Result result = results.get(from + i);
                boolean isUnlocked = unlocked.contains(result.trader().id());
                inv.setItem(i, searchResultItem(player, result, isUnlocked));
            }
        }
        if (page > 0) {
            inv.setItem(
                    45,
                    button(
                            Material.ARROW,
                            ACTION_PREV,
                            "前のページ",
                            NamedTextColor.YELLOW,
                            List.of()));
        }
        inv.setItem(
                46,
                button(
                        Material.BOOK,
                        ACTION_NOOP,
                        "検索: " + query + " (" + results.size() + "件)",
                        NamedTextColor.WHITE,
                        List.of(
                                Component.text(
                                                "ページ " + (page + 1) + "/" + totalPages,
                                                NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false))));
        if (page + 1 < totalPages) {
            inv.setItem(
                    47,
                    button(
                            Material.ARROW,
                            ACTION_NEXT,
                            "次のページ",
                            NamedTextColor.YELLOW,
                            List.of()));
        }
        inv.setItem(
                49,
                button(
                        Material.CHEST,
                        ACTION_HUB,
                        "一覧へ戻る",
                        NamedTextColor.GOLD,
                        List.of()));
        inv.setItem(
                53,
                button(
                        Material.BARRIER,
                        ACTION_CLOSE,
                        "閉じる",
                        NamedTextColor.RED,
                        List.of()));
    }

    private ItemStack searchResultItem(
            Player player, TraderSearch.Result result, boolean unlocked) {
        TraderDefinition def = result.trader();
        int tier = plugin.traders().tier(player, def.id());
        String discountLabel = plugin.traders().progression().formatDiscount(tier);
        int targetPage = result.traderSlotIndex() / VillagerTradeGuiLayout.MAX_ITEMS_PER_PAGE;
        ItemStack icon;
        List<Component> lore = new ArrayList<>();
        if (result.isEquipment()) {
            var offer = result.equipmentOffer();
            Material material = null;
            try {
                String rawMaterial = offer.materialKey();
                int colon = rawMaterial == null ? -1 : rawMaterial.indexOf(':');
                String enumName =
                        (colon >= 0 ? rawMaterial.substring(colon + 1) : rawMaterial)
                                .toUpperCase(java.util.Locale.ROOT);
                material = Material.matchMaterial(enumName);
            } catch (RuntimeException ignored) {
                material = null;
            }
            icon = new ItemStack(material == null || material.isAir() ? Material.PAPER : material);
            ItemMeta meta = icon.getItemMeta();
            if (meta != null) {
                meta.displayName(
                        Component.text(
                                TraderEquipmentRegistry.equipmentDisplayName(offer.stableKey()),
                                NamedTextColor.GOLD));
                if (offer.itemModelOrNull() != null && !offer.itemModelOrNull().isBlank()) {
                    org.bukkit.NamespacedKey modelKey =
                            org.bukkit.NamespacedKey.fromString(offer.itemModelOrNull());
                    if (modelKey != null) {
                        meta.setItemModel(modelKey);
                    }
                }
                icon.setItemMeta(meta);
            }
            lore.add(
                    Component.text("取扱: " + def.displayName(), NamedTextColor.YELLOW)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text(
                                    "価格: "
                                            + pricing.formatMajor(offer.priceMinor())
                                            + " ふぐコイン",
                                    NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text("定価固定・郵便受取（設備）", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false));
            if (!unlocked) {
                lore.add(
                        Component.text("未解放（拠点のNPCで解放してください）", NamedTextColor.RED)
                                .decoration(TextDecoration.ITALIC, false));
            }
        } else if (result.isCooking()) {
            ItemStack created = CookingSoftDep.createUtensil(result.cookingUtensilId());
            icon = created != null ? created : new ItemStack(Material.PAPER);
            ItemMeta meta = icon.getItemMeta();
            if (meta != null && meta.lore() != null) {
                lore.addAll(meta.lore());
                lore.add(Component.empty());
            }
            long coins = CookingSoftDep.priceCoins(result.cookingUtensilId());
            int scale = plugin.traders().scale();
            long baseMinor = TraderCookingRules.fixedBuyMinor(coins, scale);
            // Fixed list price: no tier/haggle discount is ever shown or applied here.
            long buyMinor = plugin.traders().quoteFuguCookingMinor(player, def, result.cookingUtensilId());
            lore.add(
                    Component.text("取扱: " + def.displayName(), NamedTextColor.YELLOW)
                            .decoration(TextDecoration.ITALIC, false));
            if (buyMinor > 0L) {
                lore.add(
                        Component.text(
                                        "価格: " + pricing.formatMajor(buyMinor) + " ふぐコイン",
                                        NamedTextColor.GOLD)
                                .decoration(TextDecoration.ITALIC, false));
                lore.add(
                        Component.text(
                                        "定価固定: " + pricing.formatMajor(baseMinor) + "（割引なし）",
                                        NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false));
                lore.add(
                        Component.text("買うだけ・買取不可", NamedTextColor.DARK_GRAY)
                                .decoration(TextDecoration.ITALIC, false));
            } else {
                lore.add(
                        Component.text("価格未設定・購入不可", NamedTextColor.RED)
                                .decoration(TextDecoration.ITALIC, false));
            }
        } else if (result.isPotion()) {
            ItemStack created = PotionSoftDep.create(result.potionKindId(), 1);
            icon = created != null ? created : new ItemStack(Material.POTION);
            ItemMeta meta = icon.getItemMeta();
            if (meta != null && meta.lore() != null) {
                lore.addAll(meta.lore());
                lore.add(Component.empty());
            }
            long coins = PotionSoftDep.priceCoins(result.potionKindId());
            int scale = plugin.traders().scale();
            long baseMinor = TraderPotionRules.baseBuyMinor(coins, scale);
            long buyMinor = plugin.traders().quoteFuguPotionMinor(player, def, result.potionKindId());
            lore.add(
                    Component.text("取扱: " + def.displayName(), NamedTextColor.YELLOW)
                            .decoration(TextDecoration.ITALIC, false));
            if (buyMinor > 0L) {
                lore.add(
                        Component.text(
                                        "価格: " + pricing.formatMajor(buyMinor) + " ふぐコイン",
                                        NamedTextColor.GOLD)
                                .decoration(TextDecoration.ITALIC, false));
                lore.add(
                        Component.text(
                                        VillagerTradeGuiLayout.formatFixedPriceBreakdown(
                                                pricing.formatMajor(baseMinor), discountLabel),
                                        NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false));
            } else {
                lore.add(
                        Component.text("価格未設定・購入不可", NamedTextColor.RED)
                                .decoration(TextDecoration.ITALIC, false));
            }
        } else {
            TraderItem item = result.item();
            icon =
                    item.isBag()
                            ? BagSoftDep.displayIcon(item.normalizedBagRarity())
                            : item.createStack();
            if (item.isBag()) {
                lore.addAll(BagSoftDep.extraLore(item.normalizedBagRarity()));
            }
            lore.add(
                    Component.text("取扱: " + def.displayName(), NamedTextColor.YELLOW)
                            .decoration(TextDecoration.ITALIC, false));
            if (item.minTier() > tier) {
                lore.add(
                        Component.text(
                                        "必要ティア: Tier "
                                                + item.minTier()
                                                + "（"
                                                + plugin.traders()
                                                        .progression()
                                                        .tierName(item.minTier())
                                                + "）",
                                        NamedTextColor.RED)
                                .decoration(TextDecoration.ITALIC, false));
            } else {
                Optional<TraderCatalog.TraderQuote> quoted =
                        plugin.traders().quoteFixed(player, def, item);
                if (quoted.isEmpty()) {
                    lore.add(
                            Component.text("Oracle 価格未設定・購入不可", NamedTextColor.RED)
                                    .decoration(TextDecoration.ITALIC, false));
                } else {
                    TraderCatalog.TraderQuote q = quoted.get();
                    lore.add(
                            Component.text(
                                            "価格: " + pricing.formatMajor(q.amountMinor()) + " ふぐコイン",
                                            NamedTextColor.GOLD)
                                    .decoration(TextDecoration.ITALIC, false));
                    String breakdown =
                            q.fixedPrice()
                                    ? VillagerTradeGuiLayout.formatFixedPriceBreakdown(
                                            pricing.formatMajor(q.baseMinor()), discountLabel)
                                    : VillagerTradeGuiLayout.formatOraclePriceBreakdown(
                                            pricing.formatMajor(q.baseMinor()),
                                            q.factor(),
                                            discountLabel);
                    lore.add(
                            Component.text(breakdown, NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false));
                }
            }
        }
        if (unlocked) {
            lore.add(
                    Component.text("解放済み — クリックでこのトレーダーを開く", NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false));
        } else {
            lore.add(
                    Component.text("未解放 — 拠点のNPC訪問で遠隔取引できます", NamedTextColor.RED)
                            .decoration(TextDecoration.ITALIC, false));
        }
        ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            meta.lore(lore);
            var pdc = meta.getPersistentDataContainer();
            pdc.set(keyAction, PersistentDataType.STRING, ACTION_OPEN_TRADER);
            pdc.set(keyTraderId, PersistentDataType.STRING, def.id());
            pdc.set(keyPage, PersistentDataType.INTEGER, targetPage);
            icon.setItemMeta(meta);
        }
        return icon;
    }

    private ItemStack button(
            Material material,
            String action,
            String title,
            NamedTextColor color,
            List<Component> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
            if (!lore.isEmpty()) {
                meta.lore(lore);
            }
            meta.getPersistentDataContainer().set(keyAction, PersistentDataType.STRING, action);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta()
                .getPersistentDataContainer()
                .get(keyAction, PersistentDataType.STRING);
    }

    public String readTraderId(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta()
                .getPersistentDataContainer()
                .get(keyTraderId, PersistentDataType.STRING);
    }

    public int readTargetPage(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return 0;
        }
        Integer page =
                stack.getItemMeta()
                        .getPersistentDataContainer()
                        .get(keyPage, PersistentDataType.INTEGER);
        return page == null ? 0 : Math.max(0, page);
    }

    private static Material iconFor(TraderDefinition def) {
        return switch (def.id()) {
            case "weapons" -> Material.IRON_SWORD;
            case "armor" -> Material.IRON_CHESTPLATE;
            case "food" -> Material.BREAD;
            case "potion" -> Material.BREWING_STAND;
            case "ores" -> Material.DIAMOND;
            case "magic" -> Material.ENCHANTED_BOOK;
            case "blocks" -> Material.OAK_LOG;
            case "blackmarket" -> Material.NETHER_STAR;
            case "general" -> Material.BUNDLE;
            default -> Material.EMERALD;
        };
    }
}
