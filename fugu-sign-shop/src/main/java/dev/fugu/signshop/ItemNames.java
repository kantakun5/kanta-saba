package dev.fugu.signshop;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemType;
import org.bukkit.inventory.meta.ItemMeta;

/** Resolve Japanese display names using bundled ja_jp.json. */
public final class ItemNames {
    private static final int SIGN_MAX = 16;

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

    static String[] translationKeys(ItemStack stack) {
        ItemType itemType = stack.getType().asItemType();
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
        String legacy = stack.getType().getTranslationKey();
        return new String[] {legacy};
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
}
