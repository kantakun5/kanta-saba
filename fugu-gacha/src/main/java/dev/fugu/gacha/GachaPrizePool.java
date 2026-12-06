package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Wide item + enchant prize pool (D-031): survival-ish items × vanilla enchants.
 * Draw order D-027: item → enchant → level (level from D-028 bands).
 */
public final class GachaPrizePool {
    /** Shared with FuguEnchantBridge — real level beyond vanilla store cap 255. */
    public static final NamespacedKey TRUE_LEVEL_KEY =
            NamespacedKey.fromString("fugu:enchant_true_level");
    public static final NamespacedKey TRUE_ENCHANT_KEY =
            NamespacedKey.fromString("fugu:enchant_true_key");
    /** Marks every prize built here so shop / minion / villager buyback can refuse it (B-133). */
    public static final NamespacedKey GACHA_PRIZE_KEY =
            NamespacedKey.fromString("fugu:gacha_prize");

    public static final int VANILLA_ENCHANT_STORE_CAP = 255;

    /** Legacy (pre-B-133) prizes have no PDC tag: name prefix + this lore marker identify them. */
    private static final String LEGACY_PRIZE_NAME_PREFIX = "ガチャ ";

    private static final String LEGACY_PRIZE_LORE_MARKER = "（相性不問）";
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    private final List<Material> items;
    private final List<Enchantment> enchants;

    public GachaPrizePool(List<Material> items, List<Enchantment> enchants) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("items empty");
        }
        if (enchants == null || enchants.isEmpty()) {
            throw new IllegalArgumentException("enchants empty");
        }
        this.items = List.copyOf(items);
        this.enchants = List.copyOf(enchants);
    }

    public static GachaPrizePool createDefault() {
        List<Material> items = new ArrayList<>();
        for (Material material : Material.values()) {
            if (includeItem(material)) {
                items.add(material);
            }
        }
        List<Enchantment> enchants = new ArrayList<>();
        for (Enchantment enchantment : Registry.ENCHANTMENT) {
            enchants.add(enchantment);
        }
        if (items.isEmpty() || enchants.isEmpty()) {
            throw new IllegalStateException(
                    "gacha prize pool empty items=" + items.size() + " enchants=" + enchants.size());
        }
        return new GachaPrizePool(items, enchants);
    }

    public int itemCount() {
        return items.size();
    }

    /** Admin tool: current item pool, one material id per line (B-102 price seed). */
    public List<String> itemIds() {
        return items.stream().map(m -> m.getKey().toString()).toList();
    }

    public int enchantCount() {
        return enchants.size();
    }

    /** D-027 conditional: roll item, then enchant (full pool / 相性不問), apply level. */
    public Prize roll(int level) {
        Material material = rollItem();
        Enchantment enchant = rollEnchant();
        return buildPrize(material, enchant, level);
    }

    public Material rollItem() {
        return items.get(ThreadLocalRandom.current().nextInt(items.size()));
    }

    public Enchantment rollEnchant() {
        return enchants.get(ThreadLocalRandom.current().nextInt(enchants.size()));
    }

    public Prize buildPrize(Material material, Enchantment enchant, int level) {
        int safeLevel = Math.max(1, level);
        ItemStack stack = new ItemStack(material, 1);
        ItemMeta meta = stack.getItemMeta();
        // Keep enchantKey for lookup; enchantLabel stays the key path for session/logs.
        String enchantKey = enchant.getKey().getKey();
        if (meta != null) {
            // Paper/vanilla clamp stored enchant levels to 255 — keep glow via capped store,
            // put the real gacha level in PDC for Bridge + display.
            int storeLevel = Math.min(VANILLA_ENCHANT_STORE_CAP, safeLevel);
            meta.addEnchant(enchant, storeLevel, true);
            if (TRUE_LEVEL_KEY != null && TRUE_ENCHANT_KEY != null) {
                meta.getPersistentDataContainer()
                        .set(TRUE_LEVEL_KEY, PersistentDataType.INTEGER, safeLevel);
                meta.getPersistentDataContainer()
                        .set(
                                TRUE_ENCHANT_KEY,
                                PersistentDataType.STRING,
                                enchant.getKey().toString());
            }
            // Translatable → client shows official ja_jp (or whatever language the player uses).
            meta.displayName(
                    Component.text("ガチャ ", NamedTextColor.GOLD)
                            .append(GachaJaNames.material(material).color(NamedTextColor.WHITE))
                            .append(Component.text(" · ", NamedTextColor.GRAY))
                            .append(GachaJaNames.enchant(enchant).color(NamedTextColor.AQUA))
                            .append(Component.text(" " + safeLevel, NamedTextColor.AQUA))
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            GachaJaNames.material(material)
                                    .color(NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            GachaJaNames.enchant(enchant)
                                    .append(
                                            Component.text(
                                                    " Lv" + safeLevel + "（相性不問）",
                                                    NamedTextColor.DARK_GRAY))
                                    .decoration(TextDecoration.ITALIC, false)));
            markGachaPrize(meta);
            stack.setItemMeta(meta);
        }
        return new Prize(stack, material.name(), enchantKey, safeLevel, enchantKey);
    }

    /** Tags {@code meta} as a gacha prize ({@code fugu:gacha_prize = BYTE 1}). */
    static void markGachaPrize(ItemMeta meta) {
        if (meta == null || GACHA_PRIZE_KEY == null) {
            return;
        }
        meta.getPersistentDataContainer().set(GACHA_PRIZE_KEY, PersistentDataType.BYTE, (byte) 1);
    }

    /** B-133: tags a live stack as a gacha prize (no-op when it cannot carry meta). */
    public static void markGachaPrize(ItemStack stack) {
        if (stack == null) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        markGachaPrize(meta);
        stack.setItemMeta(meta);
    }

    /**
     * B-133: true when the stack is a gacha prize.
     *
     * <p>Canonical check is {@code fugu:gacha_prize = BYTE 1}; prizes handed out before B-133 are
     * recognised by their legacy layout (display name starting with {@code "ガチャ "} and a lore
     * line containing {@code "（相性不問）"}) so crafting/anvil/grindstone can continue the tag.
     */
    public static boolean isGachaPrize(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        if (GACHA_PRIZE_KEY != null) {
            Byte tag =
                    meta.getPersistentDataContainer()
                            .get(GACHA_PRIZE_KEY, PersistentDataType.BYTE);
            if (tag != null && tag == (byte) 1) {
                return true;
            }
        }
        if (!meta.hasDisplayName() || meta.displayName() == null) {
            return false;
        }
        if (!PLAIN.serialize(meta.displayName()).startsWith(LEGACY_PRIZE_NAME_PREFIX)) {
            return false;
        }
        List<Component> lore = meta.hasLore() ? meta.lore() : null;
        if (lore == null) {
            return false;
        }
        for (Component line : lore) {
            if (line != null && PLAIN.serialize(line).contains(LEGACY_PRIZE_LORE_MARKER)) {
                return true;
            }
        }
        return false;
    }

    static boolean includeItem(Material material) {
        Objects.requireNonNull(material, "material");
        String name = material.name();
        if ("AIR".equals(name) || "CAVE_AIR".equals(name) || "VOID_AIR".equals(name)) {
            return false;
        }
        if (name.endsWith("_SPAWN_EGG")) {
            return false;
        }
        boolean excluded =
                switch (name) {
                    case "BARRIER",
                            "LIGHT",
                            "STRUCTURE_VOID",
                            "STRUCTURE_BLOCK",
                            "JIGSAW",
                            "COMMAND_BLOCK",
                            "CHAIN_COMMAND_BLOCK",
                            "REPEATING_COMMAND_BLOCK",
                            "COMMAND_BLOCK_MINECART",
                            "DEBUG_STICK",
                            "KNOWLEDGE_BOOK",
                            "BEDROCK",
                            "END_PORTAL_FRAME",
                            "PETRIFIED_OAK_SLAB" -> true;
                    default -> false;
                };
        if (excluded) {
            return false;
        }
        try {
            return material.isItem();
        } catch (ExceptionInInitializerError | NoClassDefFoundError | IllegalStateException ex) {
            return true;
        }
    }

    public record Prize(
            ItemStack stack, String materialName, String enchantLabel, int level, String enchantKey) {}
}
