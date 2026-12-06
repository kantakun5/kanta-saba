package dev.fugu.enchant;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Canonical {@code fugu:gacha_prize} tag helpers shared by crafting and placed/vehicle snapshots.
 * A gacha prize must never lose its tag through crafting or place/break round trips.
 */
final class GachaPrizeTag {
    static final NamespacedKey KEY = NamespacedKey.fromString("fugu:gacha_prize");
    private static final String LEGACY_NAME_PREFIX = "ガチャ ";
    private static final String LEGACY_LORE_MARKER = "（相性不問）";
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    private GachaPrizeTag() {}

    /** True for the canonical BYTE=1 tag or a legacy gacha prize (name + lore marker). */
    static boolean isGachaPrize(ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return false;
        }
        return hasTag(stack) || isLegacyGachaPrize(stack);
    }

    static boolean hasTag(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        return hasTag(stack.getItemMeta());
    }

    static boolean hasTag(ItemMeta meta) {
        if (meta == null || KEY == null) {
            return false;
        }
        try {
            Byte value =
                    meta.getPersistentDataContainer().get(KEY, PersistentDataType.BYTE);
            return value != null && value == (byte) 1;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    static boolean isLegacyGachaPrize(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        return isLegacyGachaPrize(stack.getItemMeta());
    }

    static boolean isLegacyGachaPrize(ItemMeta meta) {
        if (meta == null) {
            return false;
        }
        String name = plain(meta.displayName());
        if (name == null || !name.startsWith(LEGACY_NAME_PREFIX)) {
            return false;
        }
        List<Component> lore = meta.lore();
        if (lore == null) {
            return false;
        }
        for (Component line : lore) {
            String text = plain(line);
            if (text != null && text.contains(LEGACY_LORE_MARKER)) {
                return true;
            }
        }
        return false;
    }

    /** Offline-testable legacy check (plain name + plain lore lines). */
    static boolean isLegacyGachaPrize(String displayName, List<String> loreLines) {
        if (displayName == null || !displayName.startsWith(LEGACY_NAME_PREFIX)) {
            return false;
        }
        if (loreLines == null) {
            return false;
        }
        for (String line : loreLines) {
            if (line != null && line.contains(LEGACY_LORE_MARKER)) {
                return true;
            }
        }
        return false;
    }

    static void mark(ItemMeta meta) {
        if (meta == null || KEY == null) {
            return;
        }
        meta.getPersistentDataContainer().set(KEY, PersistentDataType.BYTE, (byte) 1);
    }

    static void mark(ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        mark(meta);
        stack.setItemMeta(meta);
    }

    /**
     * Runs a meta rewrite (lore refresh) while guaranteeing the gacha tag survives. If the item
     * was tagged (or a legacy prize) before the refresh, the canonical tag is re-applied after it.
     */
    static void keepThroughRefresh(ItemStack stack, Runnable refresh) {
        if (stack == null) {
            return;
        }
        boolean tagged = hasTag(stack) || isLegacyGachaPrize(stack);
        if (refresh != null) {
            refresh.run();
        }
        if (tagged) {
            mark(stack);
        }
    }

    /** Place/vehicle snapshot gate: keep enchanted items and gacha prizes (even unenchanted). */
    static boolean shouldPreserve(ItemStack stack) {
        return EnchantLevels.hasAny(stack) || isGachaPrize(stack);
    }

    /** {@link Material#isAir()} equivalent without touching the server registry. */
    static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    private static String plain(Component component) {
        if (component == null) {
            return null;
        }
        try {
            return PLAIN.serialize(component);
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
