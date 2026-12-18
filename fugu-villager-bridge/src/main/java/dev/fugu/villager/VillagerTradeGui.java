package dev.fugu.villager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

public final class VillagerTradeGui {
    public static final String TITLE_PREFIX = "Fugu村人 ";
    public static final String KIND_EMERALD = "emerald";
    public static final String KIND_BARTER = "barter";
    public static final String KIND_FIXED = "fixed";
    public static final String KIND_FUGU_POTION = "fugu_potion";
    public static final String KIND_FUGU_COOKING = "fugu_cooking";
    /** B-238 registry equipment offer (quote via coordinator, delivery by Core mail). */
    public static final String KIND_EQUIPMENT = "equipment";

    public static final String ACTION_PREV = "page_prev";
    public static final String ACTION_NEXT = "page_next";
    public static final String ACTION_HUB = "hub";
    public static final String ACTION_TAB_BUY = "tab_buy";
    public static final String ACTION_TAB_SELL = "tab_sell";
    public static final String ACTION_DELIVERY = "delivery";
    public static final String ACTION_CLOSE = "close";
    public static final String ACTION_NOOP = "noop";
    public static final String ACTION_OFFER = "offer";
    public static final String ACTION_SELL = "sell";

    public enum Tab {
        BUY,
        SELL
    }

    private final FuguVillagerBridgePlugin plugin;
    private final VillagerPricing pricing;
    private final VillagerBarter barter;
    private final NamespacedKey keyAction;
    private final NamespacedKey keyVillager;
    private final NamespacedKey keyTrader;
    private final NamespacedKey keyRecipe;
    private final NamespacedKey keyItemKey;
    private final NamespacedKey keyPotionKind;
    private final NamespacedKey keyCookingUtensil;
    private final NamespacedKey keyBagRarity;
    private final NamespacedKey keyMinor;
    private final NamespacedKey keyVersion;
    private final NamespacedKey keySource;
    private final NamespacedKey keyKind;
    private final NamespacedKey keyGiveSpec;
    private final NamespacedKey keySell;
    private final NamespacedKey keyEquipmentOption;

    public VillagerTradeGui(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
        this.pricing = new VillagerPricing(plugin);
        this.barter = new VillagerBarter(pricing);
        this.keyAction = new NamespacedKey(plugin, "gui_action");
        this.keyVillager = new NamespacedKey(plugin, "villager_id");
        this.keyTrader = new NamespacedKey(plugin, "trader_id");
        this.keyRecipe = new NamespacedKey(plugin, "recipe_index");
        this.keyItemKey = new NamespacedKey(plugin, "trader_item_key");
        this.keyPotionKind = new NamespacedKey(plugin, "trader_potion_kind");
        this.keyCookingUtensil = new NamespacedKey(plugin, "trader_cooking_utensil");
        this.keyBagRarity = new NamespacedKey(plugin, "trader_bag_rarity");
        this.keyMinor = new NamespacedKey(plugin, "price_minor");
        this.keyVersion = new NamespacedKey(plugin, "oracle_version");
        this.keySource = new NamespacedKey(plugin, "price_source");
        this.keyKind = new NamespacedKey(plugin, "trade_kind");
        this.keyGiveSpec = new NamespacedKey(plugin, "give_spec");
        this.keySell = new NamespacedKey(plugin, "trader_sell_material");
        this.keyEquipmentOption = new NamespacedKey(plugin, "trader_equipment_option");
    }

    public void open(Player player, AbstractVillager villager) {
        open(player, villager, Tab.BUY);
    }

    public void open(Player player, AbstractVillager villager, Tab tab) {
        Optional<TraderDefinition> trader = plugin.traders().definition(villager);
        if (trader.isPresent()) {
            openTrader(player, villager.getUniqueId(), trader.get(), tab, 0);
        } else {
            openVanilla(player, villager, 0);
        }
    }

    public void openTrader(Player player, TraderDefinition def, Tab tab, int page) {
        openTrader(player, null, def, tab, page);
    }

    public void openTrader(
            Player player, UUID villagerId, TraderDefinition def, Tab tab, int page) {
        if (player == null || def == null) {
            return;
        }
        Tab useTab = tab == null ? Tab.BUY : tab;
        int itemCount = fixedItemCount(player, def, useTab);
        int size = VillagerTradeGuiLayout.inventorySize(itemCount);
        int totalPages = VillagerTradeGuiLayout.totalPages(itemCount);
        int clampedPage = VillagerTradeGuiLayout.clampPage(page, totalPages);
        TraderGuiHolder holder =
                new TraderGuiHolder(player.getUniqueId(), villagerId, def.id(), useTab, clampedPage);
        String titleText =
                TITLE_PREFIX
                        + def.displayName()
                        + (totalPages > 1 ? " (" + (clampedPage + 1) + "/" + totalPages + ")" : "");
        Inventory inv =
                Bukkit.createInventory(
                        holder, size, Component.text(titleText, NamedTextColor.DARK_GREEN));
        holder.setInventory(inv);
        populateFixed(inv, player, holder, def);
        player.openInventory(inv);
    }

    public void openVanilla(Player player, AbstractVillager villager, int page) {
        if (player == null || villager == null) {
            return;
        }
        List<Integer> indices = tradeableIndices(villager);
        int size = VillagerTradeGuiLayout.inventorySize(indices.size());
        int totalPages = VillagerTradeGuiLayout.totalPages(indices.size());
        int clampedPage = VillagerTradeGuiLayout.clampPage(page, totalPages);
        TraderGuiHolder holder =
                new TraderGuiHolder(
                        player.getUniqueId(), villager.getUniqueId(), null, Tab.BUY, clampedPage);
        String titleText =
                TITLE_PREFIX
                        + villagerDisplayName(villager)
                        + (totalPages > 1 ? " (" + (clampedPage + 1) + "/" + totalPages + ")" : "");
        Inventory inv =
                Bukkit.createInventory(
                        holder, size, Component.text(titleText, NamedTextColor.DARK_GREEN));
        holder.setInventory(inv);
        populateVanilla(inv, player, villager, holder, indices);
        player.openInventory(inv);
    }

    /** Rebuild offer slots while the player keeps the trade GUI open. */
    public void refresh(Player player, TraderGuiHolder holder) {
        if (player == null || holder == null || !player.isOnline()) {
            return;
        }
        Inventory top = player.getOpenInventory().getTopInventory();
        if (top.getHolder() != holder) {
            return;
        }
        if (holder.isFixedTrader()) {
            TraderDefinition def = plugin.traders().get(holder.traderId()).orElse(null);
            if (def == null) {
                player.closeInventory();
                return;
            }
            int itemCount = fixedItemCount(player, def, holder.tab());
            int neededSize = VillagerTradeGuiLayout.inventorySize(itemCount);
            int totalPages = VillagerTradeGuiLayout.totalPages(itemCount);
            int clampedPage = VillagerTradeGuiLayout.clampPage(holder.page(), totalPages);
            if (neededSize != top.getSize()) {
                openTrader(player, holder.villagerId(), def, holder.tab(), clampedPage);
                return;
            }
            holder.setPage(clampedPage);
            top.clear();
            populateFixed(top, player, holder, def);
            player.updateInventory();
            return;
        }
        Entity entity = holder.villagerId() == null ? null : Bukkit.getEntity(holder.villagerId());
        if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
            player.closeInventory();
            return;
        }
        List<Integer> indices = tradeableIndices(villager);
        int neededSize = VillagerTradeGuiLayout.inventorySize(indices.size());
        int totalPages = VillagerTradeGuiLayout.totalPages(indices.size());
        int clampedPage = VillagerTradeGuiLayout.clampPage(holder.page(), totalPages);
        if (neededSize != top.getSize()) {
            openVanilla(player, villager, clampedPage);
            return;
        }
        holder.setPage(clampedPage);
        top.clear();
        populateVanilla(top, player, villager, holder, indices);
        player.updateInventory();
    }

    /** Refresh by matching an open {@link TraderGuiHolder} for this player/villager. */
    public void refresh(Player player, AbstractVillager villager) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof TraderGuiHolder holder) {
            refresh(player, holder);
        } else if (villager != null) {
            open(player, villager);
        }
    }

    private int fixedItemCount(Player player, TraderDefinition def, Tab tab) {
        if (tab == Tab.SELL) {
            if (def.buybackAll()) {
                return collectPlainMaterials(player).size();
            }
            int count = def.buyback().size();
            if (def.hasBags() && BagSoftDep.available()) {
                count += emptyBagRarities(player).size();
            }
            return count;
        }
        int count = def.items().size();
        List<String> potions = potionKindsFor(def);
        List<String> cooking = cookingUtensilsFor(def);
        return count + potions.size() + cooking.size() + equipmentOffersFor(def).size();
    }

    /** Registry equipment offers for this trader not already represented above (dedup 0). */
    private List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> equipmentOffersFor(
            TraderDefinition def) {
        TraderEquipmentRegistry registry = plugin.equipmentRegistry();
        if (registry == null) {
            return List.of();
        }
        List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> offers =
                registry.offersForTrader(def.id());
        if (offers.isEmpty()) {
            return offers;
        }
        java.util.Set<String> represented = new java.util.LinkedHashSet<>();
        for (String utensilId : cookingUtensilsFor(def)) {
            represented.add(CookingSoftDep.equipmentStableKey(utensilId));
        }
        if (potionKindsFor(def).contains(PotionSoftDep.ALCHEMY_CAULDRON_KIND)) {
            represented.add("EQ:fugu-potions:alchemy_cauldron");
        }
        return TraderEquipmentRegistry.unrepresentedOffers(offers, represented);
    }

    private List<String> potionKindsFor(TraderDefinition def) {
        if (!def.includeFuguPotions() || !PotionSoftDep.available()) {
            return List.of();
        }
        List<String> kinds = PotionSoftDep.pricedKinds();
        return TraderPotionRules.showPotions(def.includeFuguPotions(), true, kinds.size())
                ? kinds
                : List.of();
    }

    private List<String> cookingUtensilsFor(TraderDefinition def) {
        if (!def.includeFuguCooking() || !CookingSoftDep.available()) {
            return List.of();
        }
        List<String> ids = CookingSoftDep.utensilIds();
        if (!TraderCookingRules.showCooking(def.includeFuguCooking(), true, ids.size())) {
            return List.of();
        }
        // Dedup: utensils supplied by the registry appear once, in the equipment section.
        TraderEquipmentRegistry registry = plugin.equipmentRegistry();
        List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> registryOffers =
                registry == null ? List.of() : registry.offersForTrader(def.id());
        return TraderEquipmentRegistry.displayedCookingUtensils(
                def.includeFuguCooking(), true, ids, registryOffers);
    }

    private void populateFixed(
            Inventory inv, Player player, TraderGuiHolder holder, TraderDefinition def) {
        int totalItems = fixedItemCount(player, def, holder.tab());
        int totalPages = VillagerTradeGuiLayout.totalPages(totalItems);
        int page = VillagerTradeGuiLayout.clampPage(holder.page(), totalPages);
        holder.setPage(page);
        if (holder.tab() == Tab.SELL) {
            populateFixedSell(inv, player, def, page);
        } else {
            populateFixedBuy(inv, player, def, page);
        }
        fillFixedControlBar(inv, player, def, holder.tab(), page, totalPages);
    }

    private void populateFixedBuy(
            Inventory inv, Player player, TraderDefinition def, int page) {
        int slotCap = VillagerTradeGuiLayout.itemSlotsPerPage(inv.getSize());
        int from = page * VillagerTradeGuiLayout.MAX_ITEMS_PER_PAGE;
        int tier = plugin.traders().tier(player, def.id());
        List<TraderItem> items = def.items();
        List<String> potions = potionKindsFor(def);
        List<String> cooking = cookingUtensilsFor(def);
        List<dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer> equipment =
                equipmentOffersFor(def);
        int total = items.size() + potions.size() + cooking.size() + equipment.size();
        if (total == 0) {
            inv.setItem(4, infoBarrier("取扱商品がありません", List.of()));
            return;
        }
        String period = TraderRestockService.dayKey(Instant.now());
        int slot = 0;
        for (int idx = from; idx < total && slot < slotCap; idx++) {
            if (idx < items.size()) {
                inv.setItem(
                        slot++,
                        fixedItemDisplay(player, def, items.get(idx), idx, tier, period));
            } else if (idx < items.size() + potions.size()) {
                String kindId = potions.get(idx - items.size());
                inv.setItem(slot++, fuguPotionDisplay(player, def, kindId, tier, period));
            } else if (idx < items.size() + potions.size() + cooking.size()) {
                String utensilId = cooking.get(idx - items.size() - potions.size());
                inv.setItem(slot++, fuguCookingDisplay(player, def, utensilId, tier, period));
            } else {
                var offer = equipment.get(idx - items.size() - potions.size() - cooking.size());
                inv.setItem(slot++, equipmentDisplay(player, def, offer, tier, period));
            }
        }
    }

    /** B-238 equipment shelf entry: fixed list price, quantity 1, purchase via Core mail. */
    private ItemStack equipmentDisplay(
            Player player,
            TraderDefinition def,
            dev.fugu.api.trader.TraderEquipmentProvider.EquipmentOffer offer,
            int tier,
            String period) {
        Material material = null;
        try {
            String rawMaterial = offer.materialKey();
            int colon = rawMaterial == null ? -1 : rawMaterial.indexOf(':');
            String enumName =
                    (colon >= 0 ? rawMaterial.substring(colon + 1) : rawMaterial)
                            .toUpperCase(Locale.ROOT);
            material = Material.matchMaterial(enumName);
        } catch (RuntimeException ignored) {
            material = null;
        }
        if (material == null || material.isAir()) {
            material = Material.PAPER;
        }
        ItemStack display = new ItemStack(material);
        ItemMeta meta = display.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text(
                            TraderEquipmentRegistry.equipmentDisplayName(offer.stableKey())));
            if (offer.itemModelOrNull() != null && !offer.itemModelOrNull().isBlank()) {
                NamespacedKey modelKey = NamespacedKey.fromString(offer.itemModelOrNull());
                if (modelKey != null) {
                    meta.setItemModel(modelKey);
                }
            }
            List<Component> lore = new ArrayList<>();
            lore.add(Component.empty());
            lore.add(
                    Component.text(
                            "価格: " + pricing.formatMajor(offer.priceMinor()) + " ふぐコイン",
                            NamedTextColor.GOLD));
            lore.add(
                    Component.text(
                            "定価固定: " + pricing.formatMajor(offer.priceMinor()) + "（割引なし）",
                            NamedTextColor.GRAY));
            lore.add(Component.text("設備・郵便でお届け（/fugu claim）", NamedTextColor.DARK_GRAY));
            lore.add(Component.text("クリックで購入（残高から）", NamedTextColor.AQUA));
            meta.lore(lore);
            var pdc = meta.getPersistentDataContainer();
            pdc.set(keyAction, PersistentDataType.STRING, ACTION_OFFER);
            pdc.set(keyKind, PersistentDataType.STRING, KIND_EQUIPMENT);
            pdc.set(keyTrader, PersistentDataType.STRING, def.id());
            pdc.set(keyItemKey, PersistentDataType.STRING, offer.stableKey());
            pdc.set(keyMinor, PersistentDataType.LONG, offer.priceMinor());
            pdc.set(keyVersion, PersistentDataType.LONG, 0L);
            pdc.set(keySource, PersistentDataType.STRING, offer.providerId());
            pdc.set(keyEquipmentOption, PersistentDataType.STRING, "");
            display.setItemMeta(meta);
        }
        return display;
    }

    private ItemStack fixedItemDisplay(
            Player player,
            TraderDefinition def,
            TraderItem item,
            int itemIndex,
            int tier,
            String period) {
        if (item.minTier() > tier) {
            return lockedDisplay(item);
        }
        if (item.isBag() && !BagSoftDep.available()) {
            return unavailableDisplay(
                    "バックパック [" + item.normalizedBagRarity() + "]",
                    "FuguBags が起動していません");
        }
        Optional<TraderCatalog.TraderQuote> quoted = plugin.traders().quoteFixed(player, def, item);
        if (quoted.isEmpty()) {
            // Fail-closed: never fall back to vanilla 1-coin pricing for fixed traders.
            return unavailableDisplay(
                    item.material().name(), "Oracle 価格未設定・購入不可");
        }
        TraderCatalog.TraderQuote quote = quoted.get();
        int maxStock = Math.max(1, item.stock());
        int used = plugin.traders().globalUsed(def.id(), item.key(), period);
        int remaining = Math.max(0, maxStock - used);
        boolean soldOut = remaining <= 0;

        ItemStack display =
                soldOut
                        ? new ItemStack(Material.BARRIER)
                        : (item.isBag()
                                ? BagSoftDep.displayIcon(item.normalizedBagRarity())
                                : item.createStack());
        ItemMeta meta = display.getItemMeta();
        if (meta != null) {
            if (soldOut) {
                meta.displayName(
                        Component.text(
                                (item.isBag()
                                                ? "バックパック [" + item.normalizedBagRarity() + "]"
                                                : item.material().name())
                                        + " 売り切れ",
                                NamedTextColor.RED));
            }
            List<Component> lore = new ArrayList<>();
            if (soldOut) {
                lore.add(Component.text("売り切れ（restock待ち）", NamedTextColor.RED));
                lore.add(
                        Component.text(
                                "全体在庫 0/" + maxStock, NamedTextColor.DARK_GRAY));
            } else {
                if (item.isBag()) {
                    lore.addAll(BagSoftDep.extraLore(item.normalizedBagRarity()));
                }
                lore.add(
                        Component.text(
                                "価格: " + pricing.formatMajor(quote.amountMinor()) + " ふぐコイン",
                                NamedTextColor.GOLD));
                String discountLabel = plugin.traders().progression().formatDiscount(tier);
                String breakdown =
                        quote.fixedPrice()
                                ? VillagerTradeGuiLayout.formatFixedPriceBreakdown(
                                        pricing.formatMajor(quote.baseMinor()), discountLabel)
                                : VillagerTradeGuiLayout.formatOraclePriceBreakdown(
                                        pricing.formatMajor(quote.baseMinor()),
                                        quote.factor(),
                                        discountLabel);
                lore.add(Component.text(breakdown, NamedTextColor.GRAY));
                if (item.isBag()) {
                    lore.add(Component.text("仮価格", NamedTextColor.DARK_GRAY));
                }
                int limit = plugin.traders().purchaseLimit(tier, item.basic());
                int bought = plugin.traders().purchased(player, def.id(), item.key(), period);
                lore.add(
                        Component.text(
                                "全体在庫 "
                                        + remaining
                                        + "/"
                                        + maxStock
                                        + " / 本日上限 "
                                        + bought
                                        + "/"
                                        + limit
                                        + (item.basic() ? "（基本資材）" : ""),
                                NamedTextColor.GRAY));
                int rep = plugin.traders().reputation(player, def.id());
                int next = plugin.traders().progression().nextTierPoints(tier);
                lore.add(
                        Component.text(
                                "なじみ度 "
                                        + rep
                                        + (next > 0 ? "/" + next : " (MAX)")
                                        + "（"
                                        + plugin.traders().progression().tierName(tier)
                                        + "） 割引 "
                                        + discountLabel,
                                NamedTextColor.LIGHT_PURPLE));
                if (bought >= limit) {
                    lore.add(Component.text("本日の購入上限に達しました", NamedTextColor.RED));
                } else {
                    lore.add(Component.text("クリックで購入（残高から）", NamedTextColor.AQUA));
                }
                var pdc = meta.getPersistentDataContainer();
                pdc.set(keyAction, PersistentDataType.STRING, ACTION_OFFER);
                pdc.set(keyKind, PersistentDataType.STRING, KIND_FIXED);
                pdc.set(keyTrader, PersistentDataType.STRING, def.id());
                pdc.set(keyRecipe, PersistentDataType.INTEGER, itemIndex);
                pdc.set(keyItemKey, PersistentDataType.STRING, item.key());
                pdc.set(keyMinor, PersistentDataType.LONG, quote.amountMinor());
                pdc.set(keyVersion, PersistentDataType.LONG, quote.oracleVersion());
                pdc.set(keySource, PersistentDataType.STRING, quote.source());
                if (item.isBag()) {
                    pdc.set(
                            keyBagRarity,
                            PersistentDataType.STRING,
                            item.normalizedBagRarity());
                }
            }
            meta.lore(lore);
            display.setItemMeta(meta);
        }
        return display;
    }

    private ItemStack fuguPotionDisplay(
            Player player, TraderDefinition def, String kindId, int tier, String period) {
        long priceCoins = PotionSoftDep.priceCoins(kindId);
        int scale = plugin.traders().scale();
        long baseMinor = TraderPotionRules.baseBuyMinor(priceCoins, scale);
        long buyMinor = plugin.traders().quoteFuguPotionMinor(player, def, kindId);
        if (buyMinor < 1L) {
            return unavailableDisplay(PotionSoftDep.displayName(kindId), "価格未設定・購入不可");
        }
        String itemKey = TraderPotionRules.itemKey(kindId);
        int maxStock = TraderPotionRules.DEFAULT_STOCK;
        int used = plugin.traders().globalUsed(def.id(), itemKey, period);
        int remaining = Math.max(0, maxStock - used);
        boolean soldOut = remaining <= 0;
        ItemStack display = soldOut ? new ItemStack(Material.BARRIER) : PotionSoftDep.create(kindId, 1);
        if (display == null) {
            return unavailableDisplay(PotionSoftDep.displayName(kindId), "FuguPotions が無効です");
        }
        ItemMeta meta = display.getItemMeta();
        if (meta != null) {
            List<Component> lore = new ArrayList<>();
            if (soldOut) {
                meta.displayName(
                        Component.text(
                                PotionSoftDep.displayName(kindId) + " 売り切れ",
                                NamedTextColor.RED));
                lore.add(Component.text("売り切れ（restock待ち）", NamedTextColor.RED));
                lore.add(Component.text("全体在庫 0/" + maxStock, NamedTextColor.DARK_GRAY));
            } else {
                if (meta.lore() != null) {
                    lore.addAll(meta.lore());
                }
                lore.add(Component.empty());
                lore.add(
                        Component.text(
                                "価格: " + pricing.formatMajor(buyMinor) + " ふぐコイン",
                                NamedTextColor.GOLD));
                String discountLabel = plugin.traders().progression().formatDiscount(tier);
                lore.add(
                        Component.text(
                                VillagerTradeGuiLayout.formatFixedPriceBreakdown(
                                        pricing.formatMajor(baseMinor), discountLabel),
                                NamedTextColor.GRAY));
                lore.add(Component.text("買うだけ・買取不可", NamedTextColor.DARK_GRAY));
                int limit = plugin.traders().purchaseLimit(tier, TraderPotionRules.DEFAULT_BASIC);
                int bought = plugin.traders().purchased(player, def.id(), itemKey, period);
                lore.add(
                        Component.text(
                                "全体在庫 "
                                        + remaining
                                        + "/"
                                        + maxStock
                                        + " / 本日上限 "
                                        + bought
                                        + "/"
                                        + limit
                                        + "（基本資材）",
                                NamedTextColor.GRAY));
                int rep = plugin.traders().reputation(player, def.id());
                int next = plugin.traders().progression().nextTierPoints(tier);
                lore.add(
                        Component.text(
                                "なじみ度 "
                                        + rep
                                        + (next > 0 ? "/" + next : " (MAX)")
                                        + "（"
                                        + plugin.traders().progression().tierName(tier)
                                        + "） 割引 "
                                        + discountLabel,
                                NamedTextColor.LIGHT_PURPLE));
                if (bought >= limit) {
                    lore.add(Component.text("本日の購入上限に達しました", NamedTextColor.RED));
                } else {
                    lore.add(Component.text("クリックで購入（残高から）", NamedTextColor.AQUA));
                }
                var pdc = meta.getPersistentDataContainer();
                pdc.set(keyAction, PersistentDataType.STRING, ACTION_OFFER);
                pdc.set(keyKind, PersistentDataType.STRING, KIND_FUGU_POTION);
                pdc.set(keyTrader, PersistentDataType.STRING, def.id());
                pdc.set(keyPotionKind, PersistentDataType.STRING, kindId);
                pdc.set(keyItemKey, PersistentDataType.STRING, itemKey);
                pdc.set(keyMinor, PersistentDataType.LONG, buyMinor);
                pdc.set(keyVersion, PersistentDataType.LONG, 0L);
                pdc.set(keySource, PersistentDataType.STRING, "fugu-potion");
            }
            meta.lore(lore);
            display.setItemMeta(meta);
        }
        return display;
    }

    private ItemStack fuguCookingDisplay(
            Player player, TraderDefinition def, String utensilId, int tier, String period) {
        long priceCoins = CookingSoftDep.priceCoins(utensilId);
        int scale = plugin.traders().scale();
        long baseMinor = TraderCookingRules.fixedBuyMinor(priceCoins, scale);
        // Fixed list price: quoteFuguCookingMinor applies no tier/haggle discount (0% by design).
        long buyMinor = plugin.traders().quoteFuguCookingMinor(player, def, utensilId);
        if (buyMinor < 1L) {
            return unavailableDisplay(CookingSoftDep.displayName(utensilId), "価格未設定・購入不可");
        }
        String itemKey = TraderCookingRules.itemKey(utensilId);
        int maxStock = TraderCookingRules.DEFAULT_STOCK;
        int used = plugin.traders().globalUsed(def.id(), itemKey, period);
        int remaining = Math.max(0, maxStock - used);
        boolean soldOut = remaining <= 0;
        ItemStack display =
                soldOut ? new ItemStack(Material.BARRIER) : CookingSoftDep.createUtensil(utensilId);
        if (display == null) {
            return unavailableDisplay(CookingSoftDep.displayName(utensilId), "FuguCooking が無効です");
        }
        ItemMeta meta = display.getItemMeta();
        if (meta != null) {
            List<Component> lore = new ArrayList<>();
            if (soldOut) {
                meta.displayName(
                        Component.text(
                                CookingSoftDep.displayName(utensilId) + " 売り切れ",
                                NamedTextColor.RED));
                lore.add(Component.text("売り切れ（restock待ち）", NamedTextColor.RED));
                lore.add(Component.text("全体在庫 0/" + maxStock, NamedTextColor.DARK_GRAY));
            } else {
                // B-240 P2-7: createUtensil() already carries its lore, so only fall back to
                // loreLines() when meta has none; the price line below stays the single
                // unified price (the fallback's trailing price line is dropped there).
                lore.addAll(mergeCookingLore(meta.lore(), CookingSoftDep.loreLines(utensilId)));
                lore.add(Component.empty());
                lore.add(
                        Component.text(
                                "価格: " + pricing.formatMajor(buyMinor) + " ふぐコイン",
                                NamedTextColor.GOLD));
                lore.add(
                        Component.text(
                                "定価固定: " + pricing.formatMajor(baseMinor) + "（割引なし）",
                                NamedTextColor.GRAY));
                lore.add(Component.text("買うだけ・買取不可", NamedTextColor.DARK_GRAY));
                int limit = plugin.traders().purchaseLimit(tier, TraderCookingRules.DEFAULT_BASIC);
                int bought = plugin.traders().purchased(player, def.id(), itemKey, period);
                lore.add(
                        Component.text(
                                "全体在庫 "
                                        + remaining
                                        + "/"
                                        + maxStock
                                        + " / 本日上限 "
                                        + bought
                                        + "/"
                                        + limit
                                        + "（基本資材）",
                                NamedTextColor.GRAY));
                int rep = plugin.traders().reputation(player, def.id());
                int next = plugin.traders().progression().nextTierPoints(tier);
                lore.add(
                        Component.text(
                                "なじみ度 "
                                        + rep
                                        + (next > 0 ? "/" + next : " (MAX)")
                                        + "（"
                                        + plugin.traders().progression().tierName(tier)
                                        + "） 定価固定・割引なし",
                                NamedTextColor.LIGHT_PURPLE));
                if (bought >= limit) {
                    lore.add(Component.text("本日の購入上限に達しました", NamedTextColor.RED));
                } else {
                    lore.add(Component.text("クリックで購入（残高から）", NamedTextColor.AQUA));
                }
                var pdc = meta.getPersistentDataContainer();
                pdc.set(keyAction, PersistentDataType.STRING, ACTION_OFFER);
                pdc.set(keyKind, PersistentDataType.STRING, KIND_FUGU_COOKING);
                pdc.set(keyTrader, PersistentDataType.STRING, def.id());
                pdc.set(keyCookingUtensil, PersistentDataType.STRING, utensilId);
                pdc.set(keyItemKey, PersistentDataType.STRING, itemKey);
                pdc.set(keyMinor, PersistentDataType.LONG, buyMinor);
                pdc.set(keyVersion, PersistentDataType.LONG, 0L);
                pdc.set(keySource, PersistentDataType.STRING, "fugu-cooking");
            }
            meta.lore(lore);
            display.setItemMeta(meta);
        }
        return display;
    }

    /**
     * B-240 P2-7: utensil lore for the cooking shelf, without duplication. When the created
     * stack already carries lore it is used as-is and the fallback lines (the same
     * placement/flavour/station lines) are not appended again. Only when it has none are
     * the fallback lines used, minus a trailing duplicate price line — the shelf adds its
     * own unified {@code 価格: ... ふぐコイン} line.
     */
    static List<Component> mergeCookingLore(
            List<Component> existingLore, List<String> fallbackLines) {
        List<Component> out = new ArrayList<>();
        if (existingLore != null && !existingLore.isEmpty()) {
            out.addAll(existingLore);
            return out;
        }
        if (fallbackLines == null || fallbackLines.isEmpty()) {
            return out;
        }
        int end = fallbackLines.size();
        if (end > 0 && isCookingPriceLine(fallbackLines.get(end - 1))) {
            end--;
        }
        for (int i = 0; i < end; i++) {
            String line = fallbackLines.get(i);
            if (line != null) {
                out.add(Component.text(line, NamedTextColor.GRAY));
            }
        }
        return out;
    }

    private static boolean isCookingPriceLine(String line) {
        if (line == null) {
            return false;
        }
        String trimmed = line.strip();
        return trimmed.startsWith("価格:") || trimmed.startsWith("価格：");
    }

    private void populateFixedSell(
            Inventory inv, Player player, TraderDefinition def, int page) {
        int slotCap = VillagerTradeGuiLayout.itemSlotsPerPage(inv.getSize());
        int from = page * VillagerTradeGuiLayout.MAX_ITEMS_PER_PAGE;
        if (def.buybackAll()) {
            List<Material> materials = collectPlainMaterials(player);
            if (materials.isEmpty()) {
                inv.setItem(
                        4,
                        infoBarrier(
                                "下のインベントリをクリックして売却",
                                List.of(
                                        Component.text(
                                                "エンチャント付きや装備は下の枠から直接クリックできます",
                                                NamedTextColor.AQUA),
                                        Component.text(
                                                "左クリック ×1 / シフトでそのスロット全部",
                                                NamedTextColor.GRAY),
                                        Component.text(
                                                "エンチャント査定: 1つあたり round("
                                                        + plugin.traders().enchantBaseMajor()
                                                        + "×√Lv)（上限 "
                                                        + plugin.traders().enchantCapMajor()
                                                        + "）",
                                                NamedTextColor.GOLD))));
                return;
            }
            int slot = 0;
            for (int idx = from; idx < materials.size() && slot < slotCap; idx++) {
                inv.setItem(
                        slot++,
                        sellDisplay(player, def, new TraderBuyback(materials.get(idx))));
            }
            return;
        }
        List<TraderBuyback> buybacks = def.buyback();
        List<String> bagRarities =
                def.hasBags() && BagSoftDep.available() ? emptyBagRarities(player) : List.of();
        int total = buybacks.size() + bagRarities.size();
        if (total == 0) {
            inv.setItem(4, infoBarrier("このトレーダーの買取はありません", List.of()));
            return;
        }
        int slot = 0;
        for (int idx = from; idx < total && slot < slotCap; idx++) {
            if (idx < buybacks.size()) {
                inv.setItem(slot++, sellDisplay(player, def, buybacks.get(idx)));
            } else {
                String rarity = bagRarities.get(idx - buybacks.size());
                inv.setItem(slot++, emptyBagSellDisplay(def, rarity));
            }
        }
    }

    private ItemStack emptyBagSellDisplay(TraderDefinition def, String rarity) {
        long buyMinor = plugin.traders().bagPriceMinor(rarity);
        long sellMinor =
                TraderBuybackMath.listedSellMinor(
                        buyMinor, plugin.traders().progression().sellRateBps());
        if (sellMinor < 1L) {
            return unavailableDisplay("バックパック [" + rarity + "]", "買取不可");
        }
        ItemStack display = BagSoftDep.displayIcon(rarity);
        ItemMeta meta = display.getItemMeta();
        if (meta != null) {
            List<Component> lore = new ArrayList<>();
            lore.addAll(BagSoftDep.extraLore(rarity));
            lore.add(
                    Component.text(
                            "買取: " + pricing.formatMajor(sellMinor) + " ふぐコイン（空のみ）",
                            NamedTextColor.GOLD));
            lore.add(Component.text("下のインベントリの空バッグをクリックして売却", NamedTextColor.AQUA));
            meta.lore(lore);
            var pdc = meta.getPersistentDataContainer();
            pdc.set(keyAction, PersistentDataType.STRING, ACTION_NOOP);
            pdc.set(keyTrader, PersistentDataType.STRING, def.id());
            display.setItemMeta(meta);
        }
        return display;
    }

    private List<Material> collectPlainMaterials(Player player) {
        LinkedHashSet<Material> materials = new LinkedHashSet<>();
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.getType() == Material.AIR) {
                continue;
            }
            if (TraderSellService.isPlain(stack, stack.getType())) {
                materials.add(stack.getType());
            }
        }
        return List.copyOf(materials);
    }

    private List<String> emptyBagRarities(Player player) {
        LinkedHashSet<String> rarities = new LinkedHashSet<>();
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (BagSoftDep.isEmptyBag(stack)) {
                String r = BagSoftDep.rarityName(stack);
                if (r != null) {
                    rarities.add(r.toUpperCase(Locale.ROOT));
                }
            }
        }
        return List.copyOf(rarities);
    }

    private ItemStack sellDisplay(
            Player player, TraderDefinition def, TraderBuyback entry) {
        Optional<TraderCatalog.SellQuote> quoted = plugin.traders().sellQuote(player, def, entry);
        if (quoted.isEmpty()) {
            return unavailableDisplay(entry.material().name() + " 買取不可", "Oracle価格がありません");
        }
        TraderCatalog.SellQuote quote = quoted.get();
        int owned = TraderSellService.countPlain(player.getInventory(), entry.material());
        ItemStack display = new ItemStack(entry.material());
        ItemMeta meta = display.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(entry.material().name(), NamedTextColor.WHITE));
            List<Component> lore = new ArrayList<>();
            lore.add(
                    Component.text(
                            "買取: "
                                    + pricing.formatMajor(quote.unitMinor())
                                    + " ふぐコイン / 個",
                            NamedTextColor.GOLD));
            lore.add(Component.text("所持（プレーン）: " + owned, NamedTextColor.GRAY));
            lore.add(
                    Component.text(
                            "本日の売却評価: "
                                    + quote.repToday()
                                    + "/"
                                    + quote.repCap(),
                            NamedTextColor.LIGHT_PURPLE));
            if (quote.repToday() >= quote.repCap()) {
                lore.add(
                        Component.text(
                                "本日の評価は上限（コインは受け取れます）", NamedTextColor.DARK_GRAY));
            }
            int shiftQty = Math.max(1, plugin.getConfig().getInt("sell-shift-qty", 16));
            lore.add(
                    Component.text(
                            "クリックで1個 / Shift+クリックで最大" + shiftQty + "個",
                            NamedTextColor.AQUA));
            meta.lore(lore);
            var pdc = meta.getPersistentDataContainer();
            pdc.set(keyAction, PersistentDataType.STRING, ACTION_SELL);
            pdc.set(keyTrader, PersistentDataType.STRING, def.id());
            pdc.set(keySell, PersistentDataType.STRING, entry.material().name());
            pdc.set(keyMinor, PersistentDataType.LONG, quote.unitMinor());
            pdc.set(keyVersion, PersistentDataType.LONG, quote.oracleVersion());
            pdc.set(keySource, PersistentDataType.STRING, quote.source());
            display.setItemMeta(meta);
        }
        return display;
    }

    private void fillFixedControlBar(
            Inventory inv,
            Player player,
            TraderDefinition def,
            Tab tab,
            int page,
            int totalPages) {
        int base = VillagerTradeGuiLayout.barBase(inv.getSize());
        if (page > 0) {
            inv.setItem(
                    base + VillagerTradeGuiLayout.OFFSET_PREV,
                    controlButton(
                            Material.ARROW,
                            ACTION_PREV,
                            "前のページ",
                            NamedTextColor.YELLOW,
                            List.of()));
        }
        inv.setItem(
                base + VillagerTradeGuiLayout.OFFSET_INFO,
                traderInfoButton(player, def, tab, page, totalPages));
        if (page + 1 < totalPages) {
            inv.setItem(
                    base + VillagerTradeGuiLayout.OFFSET_NEXT,
                    controlButton(
                            Material.ARROW,
                            ACTION_NEXT,
                            "次のページ",
                            NamedTextColor.YELLOW,
                            List.of()));
        }
        inv.setItem(
                base + VillagerTradeGuiLayout.OFFSET_HUB,
                controlButton(
                        Material.CHEST,
                        ACTION_HUB,
                        "ハブへ戻る",
                        NamedTextColor.GOLD,
                        List.of(Component.text("/shop 一覧に戻る", NamedTextColor.GRAY))));
        inv.setItem(
                base + VillagerTradeGuiLayout.OFFSET_TAB_BUY,
                tabButton(Tab.BUY, tab == Tab.BUY));
        inv.setItem(
                base + VillagerTradeGuiLayout.OFFSET_TAB_SELL,
                tabButton(Tab.SELL, tab == Tab.SELL));
        if (!def.deliveries().isEmpty()) {
            inv.setItem(
                    base + VillagerTradeGuiLayout.OFFSET_DELIVERY,
                    deliveryButton(def, player));
        }
        inv.setItem(
                base + VillagerTradeGuiLayout.OFFSET_CLOSE,
                controlButton(
                        Material.BARRIER,
                        ACTION_CLOSE,
                        "閉じる",
                        NamedTextColor.RED,
                        List.of()));
    }

    private ItemStack traderInfoButton(
            Player player, TraderDefinition def, Tab tab, int page, int totalPages) {
        int tier = plugin.traders().tier(player, def.id());
        int rep = plugin.traders().reputation(player, def.id());
        int next = plugin.traders().progression().nextTierPoints(tier);
        List<Component> lore = new ArrayList<>();
        lore.add(
                Component.text(
                        "なじみ度 "
                                + rep
                                + (next > 0 ? "/" + next : " (MAX)")
                                + "（"
                                + plugin.traders().progression().tierName(tier)
                                + "）",
                        NamedTextColor.LIGHT_PURPLE));
        lore.add(
                Component.text(
                        "割引 "
                                + plugin.traders().progression().formatDiscount(tier)
                                + " / ページ "
                                + (page + 1)
                                + "/"
                                + totalPages,
                        NamedTextColor.GRAY));
        if (tab == Tab.SELL && def.buybackAll()) {
            lore.add(Component.text("下のインベントリをクリックして売却", NamedTextColor.AQUA));
            lore.add(Component.text("左=1個 / Shift=スロット全部", NamedTextColor.GRAY));
            lore.add(
                    Component.text(
                            "エンチャント査定: 1つあたり √Lv×"
                                    + plugin.traders().enchantBaseMajor()
                                    + "（上限"
                                    + plugin.traders().enchantCapMajor()
                                    + "）",
                            NamedTextColor.GOLD));
            lore.add(Component.text("中身入りコンテナ・極端ポーション等は不可", NamedTextColor.DARK_GRAY));
        } else if (tab == Tab.SELL && def.hasBags()) {
            lore.add(Component.text("空バッグは下のインベントリをクリックして売却", NamedTextColor.AQUA));
        }
        return controlButton(
                Material.BOOK, ACTION_NOOP, def.displayName(), NamedTextColor.WHITE, lore);
    }

    private void populateVanilla(
            Inventory inv,
            Player player,
            AbstractVillager villager,
            TraderGuiHolder holder,
            List<Integer> indices) {
        int slotCap = VillagerTradeGuiLayout.itemSlotsPerPage(inv.getSize());
        int totalPages = VillagerTradeGuiLayout.totalPages(indices.size());
        int page = VillagerTradeGuiLayout.clampPage(holder.page(), totalPages);
        holder.setPage(page);
        int from = page * VillagerTradeGuiLayout.MAX_ITEMS_PER_PAGE;
        if (indices.isEmpty()) {
            inv.setItem(4, infoBarrier("コイン化できる取引なし", List.of()));
        } else {
            int slot = 0;
            for (int idx = from; idx < indices.size() && slot < slotCap; idx++) {
                int recipeIndex = indices.get(idx);
                MerchantRecipe recipe = villager.getRecipes().get(recipeIndex);
                if (VillagerBarter.isBarter(recipe)) {
                    inv.setItem(slot++, barterDisplay(villager, player, recipe, recipeIndex));
                } else {
                    inv.setItem(slot++, emeraldDisplay(villager, player, recipe, recipeIndex));
                }
            }
        }
        int base = VillagerTradeGuiLayout.barBase(inv.getSize());
        if (page > 0) {
            inv.setItem(
                    base + VillagerTradeGuiLayout.OFFSET_PREV,
                    controlButton(
                            Material.ARROW,
                            ACTION_PREV,
                            "前のページ",
                            NamedTextColor.YELLOW,
                            List.of()));
        }
        inv.setItem(
                base + VillagerTradeGuiLayout.OFFSET_INFO,
                controlButton(
                        Material.BOOK,
                        ACTION_NOOP,
                        villagerDisplayName(villager),
                        NamedTextColor.WHITE,
                        List.of(
                                Component.text(
                                        "ページ " + (page + 1) + "/" + totalPages,
                                        NamedTextColor.GRAY))));
        if (page + 1 < totalPages) {
            inv.setItem(
                    base + VillagerTradeGuiLayout.OFFSET_NEXT,
                    controlButton(
                            Material.ARROW,
                            ACTION_NEXT,
                            "次のページ",
                            NamedTextColor.YELLOW,
                            List.of()));
        }
        inv.setItem(
                base + VillagerTradeGuiLayout.OFFSET_CLOSE,
                controlButton(
                        Material.BARRIER,
                        ACTION_CLOSE,
                        "閉じる",
                        NamedTextColor.RED,
                        List.of()));
    }

    private ItemStack emeraldDisplay(
            AbstractVillager villager, Player player, MerchantRecipe recipe, int recipeIndex) {
        VillagerPricing.Quote quote = pricing.priceOf(villager, player, recipe);
        ItemStack display =
                quote.soldOut() ? new ItemStack(Material.BARRIER) : recipe.getResult().clone();
        ItemMeta meta = display.getItemMeta();
        if (meta != null) {
            if (quote.soldOut()) {
                meta.displayName(
                        Component.text(
                                recipe.getResult().getType().name() + " 売り切れ",
                                NamedTextColor.RED));
            }
            List<Component> lore = new ArrayList<>();
            if (meta.hasLore()) {
                List<Component> existingLore = meta.lore();
                if (existingLore != null) {
                    lore.addAll(existingLore);
                }
            }
            if (quote.soldOut()) {
                lore.add(Component.text("売り切れ（restock待ち）", NamedTextColor.RED));
                lore.add(
                        Component.text(
                                "uses " + quote.uses() + "/" + quote.maxUses(),
                                NamedTextColor.DARK_GRAY));
            } else {
                lore.add(
                        Component.text(
                                "価格: " + pricing.formatMajor(quote.amountMinor()) + " ふぐコイン",
                                NamedTextColor.GOLD));
                lore.add(
                        Component.text(
                                "算出: "
                                        + quote.source()
                                        + (quote.oracleVersion() > 0
                                                ? " v" + quote.oracleVersion()
                                                : "")
                                        + " ×"
                                        + String.format(Locale.ROOT, "%.2f", quote.factor()),
                                NamedTextColor.GRAY));
                lore.add(
                        Component.text(
                                "エメラルド換算 "
                                        + quote.baseEmeralds()
                                        + "→"
                                        + quote.adjustedEmeralds()
                                        + " special="
                                        + quote.specialPrice()
                                        + " rep="
                                        + quote.reputationScore(),
                                NamedTextColor.DARK_GRAY));
                lore.add(
                        Component.text(
                                "uses " + quote.uses() + "/" + quote.maxUses(),
                                NamedTextColor.DARK_GRAY));
                lore.add(Component.text("クリックで購入（残高から）", NamedTextColor.AQUA));
            }
            meta.lore(lore);
            writeVanillaCommon(
                    meta,
                    villager.getUniqueId(),
                    recipeIndex,
                    quote.amountMinor(),
                    quote.oracleVersion(),
                    quote.source(),
                    KIND_EMERALD,
                    "");
            display.setItemMeta(meta);
        }
        return display;
    }

    private ItemStack barterDisplay(
            AbstractVillager villager, Player player, MerchantRecipe recipe, int recipeIndex) {
        VillagerBarter.Quote quote = barter.priceOf(villager, player, recipe);
        ItemStack display =
                quote.soldOut() ? new ItemStack(Material.BARRIER) : recipe.getResult().clone();
        ItemMeta meta = display.getItemMeta();
        if (meta != null) {
            if (quote.soldOut()) {
                meta.displayName(
                        Component.text(
                                recipe.getResult().getType().name() + " 売り切れ",
                                NamedTextColor.RED));
            }
            List<Component> lore = new ArrayList<>();
            if (meta.hasLore()) {
                List<Component> existingLore = meta.lore();
                if (existingLore != null) {
                    lore.addAll(existingLore);
                }
            }
            if (quote.soldOut()) {
                lore.add(Component.text("売り切れ（restock待ち）", NamedTextColor.RED));
            } else {
                lore.add(
                        Component.text(
                                "渡す: " + VillagerBarter.formatGive(quote.give()),
                                NamedTextColor.YELLOW));
                if (quote.qtyBumped() > 0) {
                    lore.add(
                            Component.text(
                                    "個数寄せ +" + quote.qtyBumped() + "（D-049）",
                                    NamedTextColor.GRAY));
                }
                if (quote.coinMinor() > 0) {
                    lore.add(
                            Component.text(
                                    "追加コイン: "
                                            + pricing.formatMajor(quote.coinMinor())
                                            + " ふぐコイン",
                                    NamedTextColor.GOLD));
                } else {
                    lore.add(Component.text("追加コイン: なし", NamedTextColor.DARK_GREEN));
                }
                lore.add(
                        Component.text(
                                "価値 give "
                                        + pricing.formatMajor(quote.vGiveMinor())
                                        + " / recv "
                                        + pricing.formatMajor(quote.vReceiveMinor()),
                                NamedTextColor.DARK_GRAY));
                lore.add(
                        Component.text(
                                "算出: "
                                        + quote.source()
                                        + (quote.oracleVersion() > 0
                                                ? " v" + quote.oracleVersion()
                                                : ""),
                                NamedTextColor.GRAY));
                lore.add(
                        Component.text(
                                "uses "
                                        + quote.uses()
                                        + "/"
                                        + quote.maxUses()
                                        + " special="
                                        + quote.specialPrice()
                                        + " rep="
                                        + quote.reputationScore(),
                                NamedTextColor.DARK_GRAY));
                lore.add(Component.text("クリックで交換", NamedTextColor.AQUA));
            }
            meta.lore(lore);
            writeVanillaCommon(
                    meta,
                    villager.getUniqueId(),
                    recipeIndex,
                    quote.coinMinor(),
                    quote.oracleVersion(),
                    quote.source(),
                    KIND_BARTER,
                    encodeGive(quote.give()));
            display.setItemMeta(meta);
        }
        return display;
    }

    private ItemStack lockedDisplay(TraderItem item) {
        String name =
                item.isBag()
                        ? "バックパック [" + item.normalizedBagRarity() + "]"
                        : item.material().name();
        return infoBarrier(
                name + " 未解放",
                List.of(
                        Component.text(
                                "ティア "
                                        + item.minTier()
                                        + "（"
                                        + plugin.traders()
                                                .progression()
                                                .tierName(item.minTier())
                                        + "）以上で解放",
                                NamedTextColor.GRAY),
                        Component.text("納品・購入・売却でなじみ度を上げよう", NamedTextColor.DARK_GRAY)));
    }

    private static ItemStack unavailableDisplay(String title, String reason) {
        return infoBarrier(title, List.of(Component.text(reason, NamedTextColor.GRAY)));
    }

    private static ItemStack infoBarrier(String title, List<Component> lore) {
        ItemStack barrier = new ItemStack(Material.BARRIER);
        ItemMeta meta = barrier.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text(title, NamedTextColor.RED)
                            .decoration(TextDecoration.ITALIC, false));
            if (!lore.isEmpty()) {
                meta.lore(lore);
            }
            barrier.setItemMeta(meta);
        }
        return barrier;
    }

    private ItemStack controlButton(
            Material material,
            String action,
            String title,
            NamedTextColor color,
            List<Component> lore) {
        ItemStack button = new ItemStack(material);
        ItemMeta meta = button.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
            if (!lore.isEmpty()) {
                meta.lore(lore);
            }
            meta.getPersistentDataContainer().set(keyAction, PersistentDataType.STRING, action);
            button.setItemMeta(meta);
        }
        return button;
    }

    private ItemStack tabButton(Tab tab, boolean selected) {
        ItemStack button = new ItemStack(tab == Tab.BUY ? Material.EMERALD : Material.GOLD_INGOT);
        ItemMeta meta = button.getItemMeta();
        if (meta != null) {
            String label = tab == Tab.BUY ? "購入" : "売却";
            meta.displayName(
                    Component.text(
                                    (selected ? "■ " : "□ ") + label,
                                    selected ? NamedTextColor.GREEN : NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            Component.text(
                                    selected ? "表示中" : "クリックで切替",
                                    NamedTextColor.DARK_GRAY)));
            if (selected) {
                meta.setEnchantmentGlintOverride(true);
            }
            meta.getPersistentDataContainer()
                    .set(
                            keyAction,
                            PersistentDataType.STRING,
                            tab == Tab.BUY ? ACTION_TAB_BUY : ACTION_TAB_SELL);
            button.setItemMeta(meta);
        }
        return button;
    }

    private ItemStack deliveryButton(TraderDefinition def, Player player) {
        ItemStack button = new ItemStack(Material.PAPER);
        ItemMeta meta = button.getItemMeta();
        if (meta == null) {
            return button;
        }
        meta.displayName(Component.text("納品", NamedTextColor.GOLD));
        List<Component> lore = new ArrayList<>();
        var offer = plugin.traders().deliveryFor(player, def);
        if (offer.isEmpty()) {
            lore.add(Component.text("本日の納品はありません", NamedTextColor.GRAY));
        } else {
            TraderCatalog.DeliveryOffer delivery = offer.get();
            lore.add(
                    Component.text(
                            "必要: " + requirementText(delivery.delivery().require()),
                            NamedTextColor.YELLOW));
            lore.add(
                    Component.text(
                            "報酬: "
                                    + pricing.formatMajor(delivery.reward().coinsMinor())
                                    + " ふぐコイン / なじみ度 +"
                                    + delivery.reward().rep(),
                            NamedTextColor.GOLD));
            if (delivery.reward().item() != null) {
                lore.add(
                        Component.text(
                                "アイテム: " + rewardItemText(delivery.reward().item()),
                                NamedTextColor.AQUA));
            }
            if (delivery.completed()) {
                button.setType(Material.CHEST);
                lore.add(Component.text("本日分は納品済み", NamedTextColor.DARK_GRAY));
            } else {
                lore.add(Component.text("クリックで納品", NamedTextColor.AQUA));
            }
        }
        meta.lore(lore);
        var pdc = meta.getPersistentDataContainer();
        pdc.set(keyAction, PersistentDataType.STRING, ACTION_DELIVERY);
        pdc.set(keyTrader, PersistentDataType.STRING, def.id());
        button.setItemMeta(meta);
        return button;
    }

    private static String requirementText(List<TraderRequirement> require) {
        StringBuilder sb = new StringBuilder();
        for (TraderRequirement req : require) {
            if (sb.length() > 0) {
                sb.append(" + ");
            }
            sb.append(req.material().name()).append("×").append(req.amount());
        }
        return sb.toString();
    }

    private static String rewardItemText(TraderItem item) {
        return item.material().name() + "×" + item.amount();
    }

    private static String villagerDisplayName(AbstractVillager villager) {
        return villager.customName() != null
                ? PlainTextComponentSerializer.plainText().serialize(villager.customName())
                : villager.getType().name();
    }

    private static List<Integer> tradeableIndices(AbstractVillager villager) {
        List<MerchantRecipe> recipes = villager.getRecipes();
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < recipes.size(); i++) {
            MerchantRecipe r = recipes.get(i);
            if (VillagerPricing.isEmeraldBuy(r) || VillagerBarter.isBarter(r)) {
                indices.add(i);
            }
        }
        return indices;
    }

    public String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta()
                .getPersistentDataContainer()
                .get(keyAction, PersistentDataType.STRING);
    }

    public record SellMeta(
            String traderId,
            Material material,
            long unitMinor,
            long oracleVersion,
            String source) {}

    public Optional<SellMeta> readSell(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        var pdc = stack.getItemMeta().getPersistentDataContainer();
        if (!ACTION_SELL.equals(pdc.get(keyAction, PersistentDataType.STRING))) {
            return Optional.empty();
        }
        String traderId = pdc.get(keyTrader, PersistentDataType.STRING);
        String rawMaterial = pdc.get(keySell, PersistentDataType.STRING);
        Long unit = pdc.get(keyMinor, PersistentDataType.LONG);
        Long version = pdc.get(keyVersion, PersistentDataType.LONG);
        String source = pdc.get(keySource, PersistentDataType.STRING);
        if (traderId == null
                || rawMaterial == null
                || unit == null
                || version == null
                || source == null) {
            return Optional.empty();
        }
        Material material = Material.matchMaterial(rawMaterial);
        if (material == null || material == Material.AIR) {
            return Optional.empty();
        }
        return Optional.of(new SellMeta(traderId, material, unit, version, source));
    }

    public record OfferMeta(
            UUID villagerId,
            String traderId,
            int recipeIndex,
            String itemKey,
            String potionKind,
            String cookingUtensil,
            String bagRarity,
            long priceMinor,
            long oracleVersion,
            String source,
            String kind,
            List<ItemStack> give,
            String equipmentProviderId,
            String equipmentOptionArg) {
        /** Legacy constructor kept for backwards compatibility (no cooking utensil). */
        public OfferMeta(
                UUID villagerId,
                String traderId,
                int recipeIndex,
                String itemKey,
                String potionKind,
                String bagRarity,
                long priceMinor,
                long oracleVersion,
                String source,
                String kind,
                List<ItemStack> give) {
            this(
                    villagerId,
                    traderId,
                    recipeIndex,
                    itemKey,
                    potionKind,
                    null,
                    bagRarity,
                    priceMinor,
                    oracleVersion,
                    source,
                    kind,
                    give,
                    null,
                    "");
        }

        /** Pre-equipment constructor kept for backwards compatibility. */
        public OfferMeta(
                UUID villagerId,
                String traderId,
                int recipeIndex,
                String itemKey,
                String potionKind,
                String cookingUtensil,
                String bagRarity,
                long priceMinor,
                long oracleVersion,
                String source,
                String kind,
                List<ItemStack> give) {
            this(
                    villagerId,
                    traderId,
                    recipeIndex,
                    itemKey,
                    potionKind,
                    cookingUtensil,
                    bagRarity,
                    priceMinor,
                    oracleVersion,
                    source,
                    kind,
                    give,
                    null,
                    "");
        }
    }

    public OptionalOffer readOffer(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return OptionalOffer.empty();
        }
        var pdc = stack.getItemMeta().getPersistentDataContainer();
        String action = pdc.get(keyAction, PersistentDataType.STRING);
        if (!ACTION_OFFER.equals(action)) {
            return OptionalOffer.empty();
        }
        String kind = pdc.get(keyKind, PersistentDataType.STRING);
        Long minor = pdc.get(keyMinor, PersistentDataType.LONG);
        Long ver = pdc.get(keyVersion, PersistentDataType.LONG);
        String source = pdc.get(keySource, PersistentDataType.STRING);
        if (kind == null || minor == null || ver == null || source == null) {
            return OptionalOffer.empty();
        }
        if (KIND_FIXED.equals(kind)) {
            String traderId = pdc.get(keyTrader, PersistentDataType.STRING);
            Integer itemIndex = pdc.get(keyRecipe, PersistentDataType.INTEGER);
            String itemKey = pdc.get(keyItemKey, PersistentDataType.STRING);
            String bagRarity = pdc.get(keyBagRarity, PersistentDataType.STRING);
            if (traderId == null || itemIndex == null || itemKey == null) {
                return OptionalOffer.empty();
            }
            return OptionalOffer.of(
                    new OfferMeta(
                            null,
                            traderId,
                            itemIndex,
                            itemKey,
                            null,
                            bagRarity,
                            minor,
                            ver,
                            source,
                            KIND_FIXED,
                            List.of()));
        }
        if (KIND_FUGU_POTION.equals(kind)) {
            String traderId = pdc.get(keyTrader, PersistentDataType.STRING);
            String potionKind = pdc.get(keyPotionKind, PersistentDataType.STRING);
            String itemKey = pdc.get(keyItemKey, PersistentDataType.STRING);
            if (traderId == null || potionKind == null || itemKey == null) {
                return OptionalOffer.empty();
            }
            return OptionalOffer.of(
                    new OfferMeta(
                            null,
                            traderId,
                            -1,
                            itemKey,
                            potionKind,
                            null,
                            minor,
                            ver,
                            source,
                            KIND_FUGU_POTION,
                            List.of()));
        }
        if (KIND_FUGU_COOKING.equals(kind)) {
            String traderId = pdc.get(keyTrader, PersistentDataType.STRING);
            String utensilId = pdc.get(keyCookingUtensil, PersistentDataType.STRING);
            String itemKey = pdc.get(keyItemKey, PersistentDataType.STRING);
            if (traderId == null || utensilId == null || itemKey == null) {
                return OptionalOffer.empty();
            }
            return OptionalOffer.of(
                    new OfferMeta(
                            null,
                            traderId,
                            -1,
                            itemKey,
                            null,
                            utensilId,
                            null,
                            minor,
                            ver,
                            source,
                            KIND_FUGU_COOKING,
                            List.of()));
        }
        if (KIND_EQUIPMENT.equals(kind)) {
            String traderId = pdc.get(keyTrader, PersistentDataType.STRING);
            String stableKey = pdc.get(keyItemKey, PersistentDataType.STRING);
            String providerId = pdc.get(keySource, PersistentDataType.STRING);
            String optionArg = pdc.get(keyEquipmentOption, PersistentDataType.STRING);
            if (traderId == null || stableKey == null || providerId == null) {
                return OptionalOffer.empty();
            }
            return OptionalOffer.of(
                    new OfferMeta(
                            null,
                            traderId,
                            -1,
                            stableKey,
                            null,
                            null,
                            null,
                            minor,
                            ver,
                            source,
                            KIND_EQUIPMENT,
                            List.of(),
                            providerId,
                            optionArg == null ? "" : optionArg));
        }
        String vid = pdc.get(keyVillager, PersistentDataType.STRING);
        Integer recipe = pdc.get(keyRecipe, PersistentDataType.INTEGER);
        String giveSpec = pdc.get(keyGiveSpec, PersistentDataType.STRING);
        if (vid == null || recipe == null) {
            return OptionalOffer.empty();
        }
        try {
            return OptionalOffer.of(
                    new OfferMeta(
                            UUID.fromString(vid),
                            null,
                            recipe,
                            null,
                            null,
                            null,
                            minor,
                            ver,
                            source,
                            kind,
                            decodeGive(giveSpec)));
        } catch (IllegalArgumentException ex) {
            return OptionalOffer.empty();
        }
    }

    private void writeVanillaCommon(
            ItemMeta meta,
            UUID villagerId,
            int recipeIndex,
            long minor,
            long version,
            String source,
            String kind,
            String giveSpec) {
        var pdc = meta.getPersistentDataContainer();
        pdc.set(keyAction, PersistentDataType.STRING, ACTION_OFFER);
        pdc.set(keyVillager, PersistentDataType.STRING, villagerId.toString());
        pdc.set(keyRecipe, PersistentDataType.INTEGER, recipeIndex);
        pdc.set(keyMinor, PersistentDataType.LONG, minor);
        pdc.set(keyVersion, PersistentDataType.LONG, version);
        pdc.set(keySource, PersistentDataType.STRING, source);
        pdc.set(keyKind, PersistentDataType.STRING, kind);
        pdc.set(keyGiveSpec, PersistentDataType.STRING, giveSpec == null ? "" : giveSpec);
    }

    /** Encode give stacks as MATERIAL:amount,MATERIAL:amount */
    static String encodeGive(List<ItemStack> give) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < give.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            ItemStack s = give.get(i);
            sb.append(s.getType().name()).append(':').append(s.getAmount());
        }
        return sb.toString();
    }

    static List<ItemStack> decodeGive(String spec) {
        List<ItemStack> out = new ArrayList<>();
        if (spec == null || spec.isBlank()) {
            return out;
        }
        for (String part : spec.split(",")) {
            String[] kv = part.split(":");
            if (kv.length != 2) {
                continue;
            }
            Material m = Material.matchMaterial(kv[0]);
            if (m == null) {
                continue;
            }
            int amt;
            try {
                amt = Integer.parseInt(kv[1]);
            } catch (NumberFormatException ex) {
                continue;
            }
            if (amt > 0) {
                out.add(new ItemStack(m, amt));
            }
        }
        return out;
    }

    public record OptionalOffer(OfferMeta value) {
        static OptionalOffer empty() {
            return new OptionalOffer(null);
        }

        static OptionalOffer of(OfferMeta m) {
            return new OptionalOffer(m);
        }

        boolean isPresent() {
            return value != null;
        }
    }
}
