package dev.fugu.villager;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AbstractVillager;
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

    public enum Tab {
        BUY,
        SELL
    }

    private final FuguVillagerBridgePlugin plugin;
    private final VillagerPricing pricing;
    private final VillagerBarter barter;
    private final NamespacedKey keyVillager;
    private final NamespacedKey keyRecipe;
    private final NamespacedKey keyMinor;
    private final NamespacedKey keyVersion;
    private final NamespacedKey keySource;
    private final NamespacedKey keyKind;
    private final NamespacedKey keyGiveSpec;
    private final NamespacedKey keyDelivery;
    private final NamespacedKey keyTab;
    private final NamespacedKey keySell;
    private final Map<UUID, Tab> tabs = new ConcurrentHashMap<>();

    public VillagerTradeGui(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
        this.pricing = new VillagerPricing(plugin);
        this.barter = new VillagerBarter(pricing);
        this.keyVillager = new NamespacedKey(plugin, "villager_id");
        this.keyRecipe = new NamespacedKey(plugin, "recipe_index");
        this.keyMinor = new NamespacedKey(plugin, "price_minor");
        this.keyVersion = new NamespacedKey(plugin, "oracle_version");
        this.keySource = new NamespacedKey(plugin, "price_source");
        this.keyKind = new NamespacedKey(plugin, "trade_kind");
        this.keyGiveSpec = new NamespacedKey(plugin, "give_spec");
        this.keyDelivery = new NamespacedKey(plugin, "trader_delivery");
        this.keyTab = new NamespacedKey(plugin, "trader_tab");
        this.keySell = new NamespacedKey(plugin, "trader_sell_material");
    }

    public void open(Player player, AbstractVillager villager) {
        open(player, villager, Tab.BUY);
    }

    public void open(Player player, AbstractVillager villager, Tab tab) {
        tabs.put(player.getUniqueId(), tab);
        int size = inventorySize(villager);
        String name = villagerDisplayName(villager);
        Inventory inv =
                Bukkit.createInventory(
                        player, size, Component.text(TITLE_PREFIX + name, NamedTextColor.DARK_GREEN));
        populate(inv, player, villager, tab);
        player.openInventory(inv);
    }

    /** Rebuild offer slots while the player keeps the Fugu trade GUI open. */
    public void refresh(Player player, AbstractVillager villager) {
        if (player == null || villager == null || !player.isOnline()) {
            return;
        }
        if (player.getOpenInventory() == null
                || player.getOpenInventory().getTopInventory() == null
                || player.getOpenInventory().title() == null
                || !isOurTitle(player.getOpenInventory().title())) {
            return;
        }
        Inventory inv = player.getOpenInventory().getTopInventory();
        inv.clear();
        populate(inv, player, villager, tabs.getOrDefault(player.getUniqueId(), Tab.BUY));
        player.updateInventory();
    }

    private int inventorySize(AbstractVillager villager) {
        List<Integer> indices = tradeableIndices(villager);
        TraderDefinition def = plugin.traders().definition(villager).orElse(null);
        if (def != null && def.buybackAll()) {
            return 54;
        }
        boolean tabs = def != null;
        int buyback = def == null ? 0 : def.buyback().size();
        int items = Math.max(indices.size(), buyback);
        int extra = tabs ? 3 : (hasDeliveries(villager) ? 1 : 0);
        int needed = items + extra;
        int size = Math.min(54, Math.max(9, ((needed + 8) / 9) * 9));
        return size == 0 ? 9 : size;
    }

    private boolean hasTabs(AbstractVillager villager) {
        return plugin.traders().definition(villager).isPresent();
    }

    private boolean hasDeliveries(AbstractVillager villager) {
        return plugin.traders()
                .definition(villager)
                .map(def -> !def.deliveries().isEmpty())
                .orElse(false);
    }

    private static String villagerDisplayName(AbstractVillager villager) {
        return villager.customName() != null
                ? net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                        .plainText()
                        .serialize(villager.customName())
                : villager.getType().name();
    }

    private List<Integer> tradeableIndices(AbstractVillager villager) {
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

    private void populate(
            Inventory inv, Player player, AbstractVillager villager, Tab tab) {
        boolean tabs = hasTabs(villager);
        boolean deliveries = hasDeliveries(villager);
        int itemLimit = inv.getSize() - (tabs ? 3 : (deliveries ? 1 : 0));
        if (tab == Tab.SELL && tabs) {
            populateSell(inv, player, villager, itemLimit);
        } else {
            populateBuy(inv, player, villager, itemLimit);
        }
        if (tabs) {
            int base = inv.getSize() - 3;
            inv.setItem(base, tabButton(villager, Tab.BUY, tab == Tab.BUY));
            inv.setItem(base + 1, tabButton(villager, Tab.SELL, tab == Tab.SELL));
            if (deliveries) {
                inv.setItem(inv.getSize() - 1, deliveryButton(villager, player));
            }
        } else if (deliveries) {
            inv.setItem(inv.getSize() - 1, deliveryButton(villager, player));
        }
    }

    private void populateBuy(
            Inventory inv, Player player, AbstractVillager villager, int itemLimit) {
        List<Integer> indices = tradeableIndices(villager);
        int tier =
                plugin.traders()
                        .definition(villager)
                        .map(def -> plugin.traders().tier(player, def.id()))
                        .orElse(0);
        int slot = 0;
        for (int recipeIndex : indices) {
            if (slot >= itemLimit) {
                break;
            }
            MerchantRecipe recipe = villager.getRecipes().get(recipeIndex);
            TraderItem traderItem = plugin.traders().itemFor(villager, recipe).orElse(null);
            if (traderItem != null && traderItem.minTier() > tier) {
                inv.setItem(slot++, lockedDisplay(traderItem));
            } else if (VillagerBarter.isBarter(recipe)) {
                inv.setItem(slot++, barterDisplay(villager, player, recipe, recipeIndex));
            } else {
                inv.setItem(slot++, emeraldDisplay(villager, player, recipe, recipeIndex));
            }
        }
        if (indices.isEmpty()) {
            ItemStack empty = new ItemStack(Material.BARRIER);
            ItemMeta meta = empty.getItemMeta();
            if (meta != null) {
                meta.displayName(Component.text("コイン化できる取引なし", NamedTextColor.RED));
                empty.setItemMeta(meta);
            }
            inv.setItem(4, empty);
        }
    }

    private void populateSell(
            Inventory inv, Player player, AbstractVillager villager, int itemLimit) {
        TraderDefinition def = plugin.traders().definition(villager).orElse(null);
        if (def == null) {
            return;
        }
        if (def.buybackAll()) {
            populateSellAll(inv, player, villager, def, itemLimit);
            return;
        }
        if (def.buyback().isEmpty()) {
            ItemStack empty = new ItemStack(Material.BARRIER);
            ItemMeta meta = empty.getItemMeta();
            if (meta != null) {
                meta.displayName(Component.text("このトレーダーの買取はありません", NamedTextColor.RED));
                empty.setItemMeta(meta);
            }
            inv.setItem(4, empty);
            return;
        }
        int slot = 0;
        for (TraderBuyback entry : def.buyback()) {
            if (slot >= itemLimit) {
                break;
            }
            inv.setItem(slot++, sellDisplay(villager, player, def, entry));
        }
    }

    private void populateSellAll(
            Inventory inv,
            Player player,
            AbstractVillager villager,
            TraderDefinition def,
            int itemLimit) {
        LinkedHashSet<Material> materials = new LinkedHashSet<>();
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.getType() == Material.AIR) {
                continue;
            }
            if (TraderSellService.isPlain(stack, stack.getType())
                    && plugin.buybackPolicy().allows(stack.getType().name())) {
                materials.add(stack.getType());
            }
        }
        if (materials.isEmpty()) {
            ItemStack empty = new ItemStack(Material.BARRIER);
            ItemMeta meta = empty.getItemMeta();
            if (meta != null) {
                meta.displayName(Component.text("売却できるアイテムがありません", NamedTextColor.RED));
                empty.setItemMeta(meta);
            }
            inv.setItem(4, empty);
            return;
        }
        int slot = 0;
        for (Material material : materials) {
            if (slot >= itemLimit) {
                break;
            }
            inv.setItem(
                    slot++, sellDisplay(villager, player, def, new TraderBuyback(material)));
        }
    }

    private ItemStack emeraldDisplay(
            AbstractVillager villager, Player player, MerchantRecipe recipe, int recipeIndex) {
        VillagerPricing.Quote quote =
                plugin.traders()
                        .quote(villager, player, recipe)
                        .orElseGet(() -> pricing.priceOf(villager, player, recipe));
        TraderItem traderItem = plugin.traders().itemFor(villager, recipe).orElse(null);
        ItemStack display =
                quote.soldOut() ? new ItemStack(Material.BARRIER) : recipe.getResult().clone();
        ItemMeta meta = display.getItemMeta();
        if (meta != null) {
            if (quote.soldOut()) {
                meta.displayName(
                        Component.text(
                                recipe.getResult().getType().name() + " 売り切れ", NamedTextColor.RED));
            }
            List<Component> lore = new ArrayList<>();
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
                                        + String.format(
                                                java.util.Locale.ROOT, "%.2f", quote.factor()),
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
                if (traderItem != null) {
                    plugin.traders()
                            .definition(villager)
                            .ifPresent(
                                    def -> {
                                        int tier = plugin.traders().tier(player, def.id());
                                        int rep = plugin.traders().reputation(player, def.id());
                                        int next =
                                                plugin.traders()
                                                        .progression()
                                                        .nextTierPoints(tier);
                                        int limit = plugin.traders().purchaseLimit(tier);
                                        String period =
                                                TraderRestockService.dayKey(
                                                        java.time.Instant.now());
                                        int bought =
                                                plugin.traders()
                                                        .purchased(
                                                                player,
                                                                def.id(),
                                                                traderItem.key(),
                                                                period);
                                        lore.add(
                                                Component.text(
                                                        "なじみ度 "
                                                                + rep
                                                                + (next > 0
                                                                        ? "/" + next
                                                                        : " (MAX)")
                                                                + "（"
                                                                + plugin.traders()
                                                                        .progression()
                                                                        .tierName(tier)
                                                                + "）",
                                                        NamedTextColor.LIGHT_PURPLE));
                                        lore.add(
                                                Component.text(
                                                        "割引 "
                                                                + plugin.traders()
                                                                        .progression()
                                                                        .formatDiscount(tier)
                                                                + " / 本日 "
                                                                + bought
                                                                + "/"
                                                                + limit,
                                                        NamedTextColor.GRAY));
                                        if (bought >= limit) {
                                            lore.add(
                                                    Component.text(
                                                            "本日の購入上限に達しました",
                                                            NamedTextColor.RED));
                                        }
                                    });
                }
                lore.add(Component.text("クリックで購入（残高から）", NamedTextColor.AQUA));
            }
            meta.lore(lore);
            writeCommon(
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
                                recipe.getResult().getType().name() + " 売り切れ", NamedTextColor.RED));
            }
            List<Component> lore = new ArrayList<>();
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
            writeCommon(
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
        ItemStack barrier = new ItemStack(Material.BARRIER);
        ItemMeta meta = barrier.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(item.material().name() + " 未解放", NamedTextColor.RED));
            meta.lore(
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
                            Component.text(
                                    "納品・購入・売却でなじみ度を上げよう", NamedTextColor.DARK_GRAY)));
        }
        return barrier;
    }

    private ItemStack tabButton(AbstractVillager villager, Tab tab, boolean selected) {
        ItemStack button = new ItemStack(tab == Tab.BUY ? Material.EMERALD : Material.GOLD_INGOT);
        ItemMeta meta = button.getItemMeta();
        if (meta != null) {
            String label = tab == Tab.BUY ? "購入" : "売却";
            meta.displayName(
                    Component.text(
                            (selected ? "■ " : "□ ") + label,
                            selected ? NamedTextColor.GREEN : NamedTextColor.GRAY));
            meta.lore(
                    List.of(
                            Component.text(
                                    selected ? "表示中" : "クリックで切替",
                                    NamedTextColor.DARK_GRAY)));
            var pdc = meta.getPersistentDataContainer();
            pdc.set(keyTab, PersistentDataType.STRING, tab == Tab.BUY ? "buy" : "sell");
            pdc.set(keyVillager, PersistentDataType.STRING, villager.getUniqueId().toString());
            button.setItemMeta(meta);
        }
        return button;
    }

    private ItemStack sellDisplay(
            AbstractVillager villager,
            Player player,
            TraderDefinition def,
            TraderBuyback entry) {
        Optional<TraderCatalog.SellQuote> quoted = plugin.traders().sellQuote(player, def, entry);
        if (quoted.isEmpty()) {
            ItemStack barrier = new ItemStack(Material.BARRIER);
            ItemMeta meta = barrier.getItemMeta();
            if (meta != null) {
                meta.displayName(
                        Component.text(
                                entry.material().name() + " 買取不可", NamedTextColor.RED));
                meta.lore(List.of(Component.text("Oracle価格がありません", NamedTextColor.GRAY)));
            }
            return barrier;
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
            lore.add(Component.text("所持: " + owned, NamedTextColor.GRAY));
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
            lore.add(
                    Component.text(
                            "クリックで1個 / Shift+クリックで最大16個", NamedTextColor.AQUA));
            meta.lore(lore);
            var pdc = meta.getPersistentDataContainer();
            pdc.set(keyVillager, PersistentDataType.STRING, villager.getUniqueId().toString());
            pdc.set(keySell, PersistentDataType.STRING, entry.material().name());
            pdc.set(keyMinor, PersistentDataType.LONG, quote.unitMinor());
            pdc.set(keyVersion, PersistentDataType.LONG, quote.oracleVersion());
            pdc.set(keySource, PersistentDataType.STRING, quote.source());
            display.setItemMeta(meta);
        }
        return display;
    }

    public record TabMeta(UUID villagerId, Tab tab) {}

    public Optional<TabMeta> readTab(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        var pdc = stack.getItemMeta().getPersistentDataContainer();
        String rawTab = pdc.get(keyTab, PersistentDataType.STRING);
        String rawVillager = pdc.get(keyVillager, PersistentDataType.STRING);
        if (rawTab == null || rawVillager == null) {
            return Optional.empty();
        }
        Tab tab =
                switch (rawTab.toLowerCase(java.util.Locale.ROOT)) {
                    case "sell" -> Tab.SELL;
                    case "buy" -> Tab.BUY;
                    default -> null;
                };
        if (tab == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new TabMeta(UUID.fromString(rawVillager), tab));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public record SellMeta(
            UUID villagerId,
            Material material,
            long unitMinor,
            long oracleVersion,
            String source) {}

    public Optional<SellMeta> readSell(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        var pdc = stack.getItemMeta().getPersistentDataContainer();
        String rawVillager = pdc.get(keyVillager, PersistentDataType.STRING);
        String rawMaterial = pdc.get(keySell, PersistentDataType.STRING);
        Long unit = pdc.get(keyMinor, PersistentDataType.LONG);
        Long version = pdc.get(keyVersion, PersistentDataType.LONG);
        String source = pdc.get(keySource, PersistentDataType.STRING);
        if (rawVillager == null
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
        try {
            return Optional.of(
                    new SellMeta(UUID.fromString(rawVillager), material, unit, version, source));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private ItemStack deliveryButton(AbstractVillager villager, Player player) {
        ItemStack button = new ItemStack(Material.PAPER);
        ItemMeta meta = button.getItemMeta();
        TraderDefinition def = plugin.traders().definition(villager).orElse(null);
        if (meta == null || def == null) {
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
        pdc.set(keyDelivery, PersistentDataType.STRING, def.id());
        pdc.set(keyVillager, PersistentDataType.STRING, villager.getUniqueId().toString());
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

    public Optional<String> readDelivery(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        String id =
                stack.getItemMeta()
                        .getPersistentDataContainer()
                        .get(keyDelivery, PersistentDataType.STRING);
        return Optional.ofNullable(id);
    }

    public Optional<UUID> readVillagerId(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        String raw =
                stack.getItemMeta()
                        .getPersistentDataContainer()
                        .get(keyVillager, PersistentDataType.STRING);
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(raw));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private void writeCommon(
            ItemMeta meta,
            UUID villagerId,
            int recipeIndex,
            long minor,
            long version,
            String source,
            String kind,
            String giveSpec) {
        var pdc = meta.getPersistentDataContainer();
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

    public static boolean isOurTitle(Component title) {
        String plain =
                net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                        .serialize(title);
        return plain.startsWith(TITLE_PREFIX);
    }

    public record OfferMeta(
            UUID villagerId,
            int recipeIndex,
            long priceMinor,
            long oracleVersion,
            String source,
            String kind,
            List<ItemStack> give) {}

    public OptionalOffer readOffer(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return OptionalOffer.empty();
        }
        var pdc = stack.getItemMeta().getPersistentDataContainer();
        String vid = pdc.get(keyVillager, PersistentDataType.STRING);
        Integer recipe = pdc.get(keyRecipe, PersistentDataType.INTEGER);
        Long minor = pdc.get(keyMinor, PersistentDataType.LONG);
        Long ver = pdc.get(keyVersion, PersistentDataType.LONG);
        String source = pdc.get(keySource, PersistentDataType.STRING);
        String kind = pdc.get(keyKind, PersistentDataType.STRING);
        String giveSpec = pdc.get(keyGiveSpec, PersistentDataType.STRING);
        if (vid == null || recipe == null || minor == null || ver == null || source == null) {
            return OptionalOffer.empty();
        }
        if (kind == null) {
            kind = KIND_EMERALD;
        }
        try {
            return OptionalOffer.of(
                    new OfferMeta(
                            UUID.fromString(vid),
                            recipe,
                            minor,
                            ver,
                            source,
                            kind,
                            decodeGive(giveSpec)));
        } catch (IllegalArgumentException ex) {
            return OptionalOffer.empty();
        }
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
