package dev.fugu.gacha;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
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
    /** Marks all gacha-rolled prize items so shop/minion buyback skips enchant bonuses. */
    public static final NamespacedKey GACHA_PRIZE_KEY =
            NamespacedKey.fromString("fugu:gacha_prize");
    public static final int VANILLA_ENCHANT_STORE_CAP = 255;
    /**
     * B-279 D-4 (EC393): recorded on every new {@code gacha_sessions} row. Rows whose recorded
     * version differs are not rebuilt from column data (their {@code prize_bytes}, when present,
     * still load as-is).
     */
    public static final int POOL_VERSION = 2;
    private static final String TRUE_PREFIX = "enchant_true_";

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

    public static boolean isGachaPrize(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta() || GACHA_PRIZE_KEY == null) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && isGachaPrize(meta.getPersistentDataContainer());
    }

    static boolean isGachaPrize(PersistentDataContainerView pdc) {
        return pdc != null && GACHA_PRIZE_KEY != null && pdc.has(GACHA_PRIZE_KEY);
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
        // B-279 D-4 (EC395): enchantKey is the canonical namespace:path form for exact lookup;
        // enchantLabel stays the bare key path for session/logs/display.
        String enchantKey = enchant.getKey().toString();
        String enchantLabel = enchant.getKey().getKey();
        if (meta != null) {
            // Paper/vanilla clamp stored enchant levels to 255 — keep glow via capped store,
            // put the real gacha level in PDC for Bridge + display.
            int storeLevel = Math.min(VANILLA_ENCHANT_STORE_CAP, safeLevel);
            applyEnchantToMeta(meta, enchant, storeLevel);
            writeTrueLevelPdc(
                    meta.getPersistentDataContainer(), enchant.getKey().toString(), safeLevel);
            if (GACHA_PRIZE_KEY != null) {
                meta.getPersistentDataContainer()
                        .set(GACHA_PRIZE_KEY, PersistentDataType.BYTE, (byte) 1);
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
            stack.setItemMeta(meta);
        }
        return new Prize(stack, material.name(), enchantLabel, safeLevel, enchantKey);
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

    static void applyEnchantToMeta(ItemMeta meta, Enchantment enchant, int storeLevel) {
        if (meta == null) {
            return;
        }
        if (meta instanceof EnchantmentStorageMeta storage) {
            storage.addStoredEnchant(enchant, storeLevel, true);
        } else {
            meta.addEnchant(enchant, storeLevel, true);
        }
    }

    /**
     * B-279 D-4 (EC395): canonical {@code namespace:path} form for exact enchant-key matching.
     * Bare legacy keys map to {@code minecraft:<key>} only (never to other namespaces). Returns
     * {@code null} for blank/invalid input. Pure string logic (no registry access) so it is
     * unit-testable without a server.
     */
    public static String normalizeEnchantKey(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return null;
        }
        String namespace;
        String path;
        int colon = trimmed.indexOf(':');
        if (colon < 0) {
            namespace = "minecraft";
            path = trimmed;
        } else {
            namespace = trimmed.substring(0, colon);
            path = trimmed.substring(colon + 1);
        }
        if (!isValidKeyPart(namespace, false) || !isValidKeyPart(path, true)) {
            return null;
        }
        return namespace + ":" + path;
    }

    private static boolean isValidKeyPart(String part, boolean allowSlash) {
        if (part.isEmpty()) {
            return false;
        }
        for (int i = 0; i < part.length(); i++) {
            char c = part.charAt(i);
            boolean ok =
                    (c >= 'a' && c <= 'z')
                            || (c >= '0' && c <= '9')
                            || c == '.'
                            || c == '_'
                            || c == '-'
                            || (allowSlash && c == '/');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    static String perEnchantKeyName(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return null;
        }
        int colon = rawKey.indexOf(':');
        String bare = colon >= 0 ? rawKey.substring(colon + 1) : rawKey;
        String name = bare.trim().toLowerCase(Locale.ROOT);
        if (name.isEmpty()) {
            return null;
        }
        StringBuilder safe = new StringBuilder(TRUE_PREFIX);
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean allowed =
                    (c >= 'a' && c <= 'z')
                            || (c >= '0' && c <= '9')
                            || c == '_'
                            || c == '.'
                            || c == '-';
            safe.append(allowed ? c : '_');
        }
        return safe.toString();
    }

    static void writeTrueLevelPdc(PersistentDataContainer pdc, String enchantKey, int safeLevel) {
        if (pdc == null
                || enchantKey == null
                || enchantKey.isBlank()
                || safeLevel <= VANILLA_ENCHANT_STORE_CAP) {
            return;
        }
        String perName = perEnchantKeyName(enchantKey);
        if (perName != null) {
            NamespacedKey perKey = NamespacedKey.fromString("fugu:" + perName);
            if (perKey != null) {
                pdc.set(perKey, PersistentDataType.INTEGER, safeLevel);
            }
        }
        if (TRUE_LEVEL_KEY != null && TRUE_ENCHANT_KEY != null) {
            pdc.set(TRUE_LEVEL_KEY, PersistentDataType.INTEGER, safeLevel);
            pdc.set(TRUE_ENCHANT_KEY, PersistentDataType.STRING, enchantKey);
        }
    }

    public record Prize(
            ItemStack stack, String materialName, String enchantLabel, int level, String enchantKey) {}
}
