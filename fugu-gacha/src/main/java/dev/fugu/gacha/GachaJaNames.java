package dev.fugu.gacha;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;

/**
 * Forces Japanese display names via bundled {@code lang/ja_jp.json}, so prizes stay Japanese even
 * when the client language is English.
 */
public final class GachaJaNames {
    private GachaJaNames() {}

    public static Component material(Material material) {
        if (material == null) {
            return Component.text("?");
        }
        String key = material.translationKey();
        return Component.text(JaLang.translateOr(key, fallbackMaterial(material)));
    }

    public static Component materialFromName(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return Component.text("?");
        }
        try {
            return material(Material.valueOf(materialName));
        } catch (IllegalArgumentException ex) {
            return Component.text(materialName);
        }
    }

    public static Component enchant(Enchantment enchantment) {
        if (enchantment == null) {
            return Component.text("?");
        }
        String key = enchantTranslationKey(enchantment);
        return Component.text(JaLang.translateOr(key, fallbackEnchant(enchantment)));
    }

    public static String enchantTranslationKey(Enchantment enchantment) {
        var key = enchantment.getKey();
        return "enchantment." + key.getNamespace() + "." + key.getKey();
    }

    /** Ticket rarity label for chat (uses colored rarityLabel). */
    public static String ticketRarity(String rarityName) {
        return GachaTicketItems.Rarity.parse(rarityName)
                .map(GachaTicketItems.Rarity::rarityLabel)
                .orElse(rarityName == null ? "?" : rarityName);
    }

    public static String ticketRarity(GachaTicketItems.Rarity rarity) {
        return rarity == null ? "?" : rarity.rarityLabel();
    }

    private static String fallbackMaterial(Material material) {
        String name = material.name().toLowerCase().replace('_', ' ');
        return name;
    }

    private static String fallbackEnchant(Enchantment enchantment) {
        return enchantment.getKey().getKey().replace('_', ' ');
    }
}
