package dev.fugu.signshop;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemType;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Resolve Japanese display names and rich item inspection previews. */
public final class ItemNames {
    private static final int SIGN_MAX = 16;
    private static final NamespacedKey TRUE_LEVEL_KEY =
            NamespacedKey.fromString("fugu:enchant_true_level");
    private static final NamespacedKey TRUE_KEY_KEY =
            NamespacedKey.fromString("fugu:enchant_true_key");
    private static final NamespacedKey GACHA_PRIZE_KEY =
            NamespacedKey.fromString("fugu:gacha_prize");
    private static final String TRUE_PREFIX = "enchant_true_";

    private ItemNames() {}

    public static String japanese(ItemStack stack) {
        if (stack == null) {
            return "?";
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null && meta.hasDisplayName()) {
            return truncate(plain(meta.displayName()));
        }

        for (String key : translationKeys(stack)) {
            String ja = JaLang.translate(key);
            if (ja != null && !ja.isBlank()) {
                return truncate(ja);
            }
        }
        return truncate(stack.getType().name().toLowerCase().replace('_', ' '));
    }

    static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    static String[] translationKeys(ItemStack stack) {
        Material type = stack.getType();
        try {
            ItemType itemType = type.asItemType();
            if (itemType != null) {
                String key = itemType.translationKey();
                // Also try the alternate item/block prefix if needed
                String path = itemType.key().value();
                return new String[] {
                    key,
                    "item.minecraft." + path,
                    "block.minecraft." + path
                };
            }
            String legacy = type.getTranslationKey();
            return new String[] {legacy};
        } catch (Throwable ignored) {
            String path = type.name().toLowerCase(Locale.ROOT);
            return new String[] {"item.minecraft." + path, "block.minecraft." + path};
        }
    }

    private static String plain(Component component) {
        if (component == null) {
            return "";
        }
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static String truncate(String text) {
        if (text == null) {
            return "";
        }
        text = text.trim();
        if (text.codePointCount(0, text.length()) <= SIGN_MAX) {
            return text;
        }
        int end = text.offsetByCodePoints(0, SIGN_MAX);
        return text.substring(0, end);
    }

    /** True for enchanted, custom-renamed, or gacha-prize items requiring 2-click buy confirm. */
    static boolean isHighRisk(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        if (meta.hasDisplayName()) {
            return true;
        }
        if (meta.getEnchants() != null && !meta.getEnchants().isEmpty()) {
            return true;
        }
        if (meta instanceof EnchantmentStorageMeta storage
                && storage.getStoredEnchants() != null
                && !storage.getStoredEnchants().isEmpty()) {
            return true;
        }
        PersistentDataContainerView pdc = meta.getPersistentDataContainer();
        return hasGachaPrize(pdc) || hasAnyTrueEnchantPdc(pdc);
    }

    static boolean isHighRiskParts(
            boolean hasDisplayName,
            Map<String, Integer> baseEnchants,
            Map<String, Integer> storedEnchants,
            PersistentDataContainerView pdc) {
        if (hasDisplayName) {
            return true;
        }
        if (baseEnchants != null && !baseEnchants.isEmpty()) {
            return true;
        }
        if (storedEnchants != null && !storedEnchants.isEmpty()) {
            return true;
        }
        return hasGachaPrize(pdc) || hasAnyTrueEnchantPdc(pdc);
    }

    static boolean hasGachaPrize(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && hasGachaPrize(meta.getPersistentDataContainer());
    }

    static boolean hasGachaPrize(PersistentDataContainerView pdc) {
        if (pdc == null || GACHA_PRIZE_KEY == null) {
            return false;
        }
        if (pdc.has(GACHA_PRIZE_KEY, PersistentDataType.BYTE)) {
            Byte val = pdc.get(GACHA_PRIZE_KEY, PersistentDataType.BYTE);
            return val == null || val != 0;
        }
        return pdc.has(GACHA_PRIZE_KEY) || pdc.getKeys().contains(GACHA_PRIZE_KEY);
    }

    private static boolean hasAnyTrueEnchantPdc(PersistentDataContainerView pdc) {
        if (pdc == null || pdc.getKeys() == null) {
            return false;
        }
        for (NamespacedKey key : pdc.getKeys()) {
            if (key != null
                    && "fugu".equals(key.getNamespace())
                    && key.getKey().startsWith(TRUE_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    static Component itemPreviewComponent(ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return Component.text("?", NamedTextColor.WHITE)
                    .decoration(TextDecoration.BOLD, false);
        }
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        Component displayName = (meta != null && meta.hasDisplayName()) ? meta.displayName() : null;
        PersistentDataContainerView pdc = meta == null ? null : meta.getPersistentDataContainer();
        Map<String, Integer> base = new LinkedHashMap<>();
        if (meta != null) {
            mergeEnchants(base, meta.getEnchants());
            if (meta instanceof EnchantmentStorageMeta storage) {
                mergeEnchants(base, storage.getStoredEnchants());
            }
        }
        return itemPreviewFromParts(
                stack.getType(),
                japanese(stack),
                displayName,
                base,
                pdc,
                durabilityText(stack));
    }

    static Component itemPreviewFromParts(
            Material material,
            String fallbackName,
            Component displayName,
            Map<String, Integer> baseFullKeyEnchants,
            PersistentDataContainerView pdc,
            String durability) {
        if (isAir(material)) {
            return Component.text("?", NamedTextColor.WHITE)
                    .decoration(TextDecoration.BOLD, false);
        }
        Component label;
        if (displayName != null) {
            label =
                    Component.text("\"", NamedTextColor.WHITE)
                            .append(displayName.decoration(TextDecoration.BOLD, false))
                            .append(
                                    Component.text(
                                            "\" (" + material.name() + ")",
                                            NamedTextColor.GRAY));
        } else {
            label = Component.text(fallbackName == null ? material.name() : fallbackName, NamedTextColor.WHITE);
        }
        if (hasGachaPrize(pdc)) {
            label =
                    label.append(
                            Component.text(" [ガチャ景品]", NamedTextColor.GOLD)
                                    .decoration(TextDecoration.BOLD, false));
        }
        List<Component> details =
                itemDetailLinesFromParts(material, displayName, baseFullKeyEnchants, pdc, durability);
        Component hover = Component.join(JoinConfiguration.newlines(), details);
        return label.decoration(TextDecoration.BOLD, false).hoverEvent(HoverEvent.showText(hover));
    }

    static List<Component> itemDetailLines(ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return itemDetailLinesFromParts(Material.AIR, null, Map.of(), null, null);
        }
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        Component displayName = (meta != null && meta.hasDisplayName()) ? meta.displayName() : null;
        PersistentDataContainerView pdc = meta == null ? null : meta.getPersistentDataContainer();
        Map<String, Integer> base = new LinkedHashMap<>();
        if (meta != null) {
            mergeEnchants(base, meta.getEnchants());
            if (meta instanceof EnchantmentStorageMeta storage) {
                mergeEnchants(base, storage.getStoredEnchants());
            }
        }
        return itemDetailLinesFromParts(stack.getType(), displayName, base, pdc, durabilityText(stack));
    }

    static List<Component> itemDetailLinesFromParts(
            Material material,
            Component displayName,
            Map<String, Integer> baseFullKeyEnchants,
            PersistentDataContainerView pdc,
            String durability) {
        List<Component> lines = new ArrayList<>();
        if (isAir(material)) {
            lines.add(Component.text("実素材: AIR", NamedTextColor.GRAY));
            return lines;
        }
        lines.add(
                Component.text("実素材: " + material.name(), NamedTextColor.GRAY)
                        .decoration(TextDecoration.BOLD, false));
        if (displayName != null) {
            lines.add(
                    Component.text("表示名: ", NamedTextColor.GRAY)
                            .append(displayName)
                            .decoration(TextDecoration.BOLD, false));
        }
        Map<String, Integer> enchants = resolveTrueEnchants(baseFullKeyEnchants, pdc);
        if (!enchants.isEmpty()) {
            lines.add(
                    Component.text("エンチャント:", NamedTextColor.AQUA)
                            .decoration(TextDecoration.BOLD, false));
            for (Map.Entry<String, Integer> entry : enchants.entrySet()) {
                lines.add(
                        Component.text(
                                        "  " + entry.getKey() + " Lv" + entry.getValue(),
                                        NamedTextColor.AQUA)
                                .decoration(TextDecoration.BOLD, false));
            }
        }
        if (durability != null) {
            lines.add(
                    Component.text("耐久: " + durability, NamedTextColor.YELLOW)
                            .decoration(TextDecoration.BOLD, false));
        }
        if (hasGachaPrize(pdc)) {
            lines.add(
                    Component.text("[ガチャ景品・査定ボーナス対象外]", NamedTextColor.GOLD)
                            .decoration(TextDecoration.BOLD, false));
        }
        return lines;
    }

    static Map<String, Integer> inspectTrueEnchants(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return Map.of();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return Map.of();
        }
        Map<String, Integer> base = new LinkedHashMap<>();
        mergeEnchants(base, meta.getEnchants());
        if (meta instanceof EnchantmentStorageMeta storage) {
            mergeEnchants(base, storage.getStoredEnchants());
        }
        return resolveTrueEnchants(base, meta.getPersistentDataContainer());
    }

    private static void mergeEnchants(Map<String, Integer> out, Map<Enchantment, Integer> src) {
        if (src == null || src.isEmpty()) {
            return;
        }
        for (Map.Entry<Enchantment, Integer> e : src.entrySet()) {
            Enchantment enchant = e.getKey();
            Integer level = e.getValue();
            if (enchant == null || enchant.getKey() == null || level == null || level <= 0) {
                continue;
            }
            out.merge(enchant.getKey().toString(), level, Math::max);
        }
    }

    static Map<String, Integer> resolveTrueEnchants(
            Map<String, Integer> baseFullKeyEnchants, PersistentDataContainerView pdc) {
        Map<String, Integer> resolved = new LinkedHashMap<>();
        if (baseFullKeyEnchants == null || baseFullKeyEnchants.isEmpty()) {
            return resolved;
        }
        String legacyKey = null;
        int legacyLevel = 0;
        if (pdc != null
                && TRUE_KEY_KEY != null
                && TRUE_LEVEL_KEY != null
                && pdc.has(TRUE_KEY_KEY, PersistentDataType.STRING)
                && pdc.has(TRUE_LEVEL_KEY, PersistentDataType.INTEGER)) {
            String lk = pdc.get(TRUE_KEY_KEY, PersistentDataType.STRING);
            Integer ll = pdc.get(TRUE_LEVEL_KEY, PersistentDataType.INTEGER);
            if (lk != null && !lk.isBlank() && ll != null && ll > 0) {
                legacyKey = lk;
                legacyLevel = ll;
            }
        }
        for (Map.Entry<String, Integer> e : baseFullKeyEnchants.entrySet()) {
            String rawKey = e.getKey();
            if (rawKey == null || rawKey.isBlank() || e.getValue() == null || e.getValue() <= 0) {
                continue;
            }
            int level = e.getValue();
            if (pdc != null) {
                NamespacedKey perKey = perEnchantKey(rawKey);
                if (perKey != null && pdc.has(perKey, PersistentDataType.INTEGER)) {
                    Integer trueLv = pdc.get(perKey, PersistentDataType.INTEGER);
                    if (trueLv != null && trueLv > 0) {
                        level = Math.max(level, trueLv);
                    }
                }
                if (legacyLevel > 0 && enchantKeyMatches(rawKey, legacyKey)) {
                    level = Math.max(level, legacyLevel);
                }
            }
            resolved.merge(displayEnchantKey(rawKey), level, Math::max);
        }
        return resolved;
    }

    static String durabilityText(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof Damageable dmg)) {
            return null;
        }
        int max = resolveMaxDamage(stack.getType(), dmg);
        if (max <= 0) {
            return null;
        }
        int damage = dmg.hasDamage() ? Math.max(0, dmg.getDamage()) : 0;
        int remaining = Math.max(0, max - damage);
        return remaining + "/" + max;
    }

    private static NamespacedKey perEnchantKey(String rawKey) {
        int colon = rawKey.indexOf(':');
        String bare = (colon >= 0 ? rawKey.substring(colon + 1) : rawKey).toLowerCase(Locale.ROOT);
        if (bare.isEmpty()) {
            return null;
        }
        StringBuilder safe = new StringBuilder(TRUE_PREFIX);
        for (int i = 0; i < bare.length(); i++) {
            char c = bare.charAt(i);
            safe.append(Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '-' ? c : '_');
        }
        return NamespacedKey.fromString("fugu:" + safe);
    }

    private static boolean enchantKeyMatches(String rawKey, String storedKey) {
        String left = normalizeBareEnchantKey(rawKey);
        String right = normalizeBareEnchantKey(storedKey);
        return !left.isEmpty() && left.equals(right);
    }

    private static String normalizeBareEnchantKey(String key) {
        if (key == null) {
            return "";
        }
        String trimmed = key.trim();
        int colon = trimmed.indexOf(':');
        String bare = colon >= 0 ? trimmed.substring(colon + 1).trim() : trimmed;
        return bare.toLowerCase(Locale.ROOT);
    }

    private static String displayEnchantKey(String rawKey) {
        int colon = rawKey.indexOf(':');
        if (colon >= 0 && "minecraft".equalsIgnoreCase(rawKey.substring(0, colon))) {
            return rawKey.substring(colon + 1);
        }
        return rawKey;
    }

    private static int resolveMaxDamage(Material material, Damageable dmg) {
        if (dmg.hasMaxDamage()) {
            return Math.max(1, dmg.getMaxDamage());
        }
        if (material != null) {
            try {
                Integer max = material.getDefaultData(DataComponentTypes.MAX_DAMAGE);
                if (max != null && max > 0) {
                    return max;
                }
            } catch (Throwable ignored) {
                // Offline unit tests without Paper registry initialization fall back to getMaxDurability().
            }
            try {
                short legacy = material.getMaxDurability();
                if (legacy > 0) {
                    return legacy;
                }
            } catch (Throwable ignored) {
                // Offline unit tests without Paper registry initialization.
            }
        }
        return 0;
    }
}
