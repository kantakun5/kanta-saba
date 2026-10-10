package dev.fugu.villager;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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

    private final VillagerPricing pricing;
    private final VillagerBarter barter;
    private final NamespacedKey keyVillager;
    private final NamespacedKey keyRecipe;
    private final NamespacedKey keyMinor;
    private final NamespacedKey keyVersion;
    private final NamespacedKey keySource;
    private final NamespacedKey keyKind;
    private final NamespacedKey keyGiveSpec;

    public VillagerTradeGui(FuguVillagerBridgePlugin plugin) {
        this.pricing = new VillagerPricing(plugin);
        this.barter = new VillagerBarter(pricing);
        this.keyVillager = new NamespacedKey(plugin, "villager_id");
        this.keyRecipe = new NamespacedKey(plugin, "recipe_index");
        this.keyMinor = new NamespacedKey(plugin, "price_minor");
        this.keyVersion = new NamespacedKey(plugin, "oracle_version");
        this.keySource = new NamespacedKey(plugin, "price_source");
        this.keyKind = new NamespacedKey(plugin, "trade_kind");
        this.keyGiveSpec = new NamespacedKey(plugin, "give_spec");
    }

    public void open(Player player, AbstractVillager villager) {
        int size = inventorySize(villager);
        String name = villagerDisplayName(villager);
        Inventory inv =
                Bukkit.createInventory(
                        player, size, Component.text(TITLE_PREFIX + name, NamedTextColor.DARK_GREEN));
        populate(inv, player, villager);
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
        populate(inv, player, villager);
        player.updateInventory();
    }

    private int inventorySize(AbstractVillager villager) {
        List<Integer> indices = tradeableIndices(villager);
        int size = Math.min(54, Math.max(9, ((indices.size() + 8) / 9) * 9));
        return size == 0 ? 9 : size;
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

    private void populate(Inventory inv, Player player, AbstractVillager villager) {
        List<Integer> indices = tradeableIndices(villager);
        int slot = 0;
        for (int recipeIndex : indices) {
            if (slot >= inv.getSize()) {
                break;
            }
            MerchantRecipe recipe = villager.getRecipes().get(recipeIndex);
            if (VillagerBarter.isBarter(recipe)) {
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
