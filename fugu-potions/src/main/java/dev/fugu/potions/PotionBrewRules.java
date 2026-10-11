package dev.fugu.potions;

import java.util.Locale;
import java.util.Set;

/**
 * Vanilla brewing modifiers that must not alter a Fugu potion: gunpowder, dragon's breath, redstone,
 * glowstone dust, and fermented spider eye.
 */
final class PotionBrewRules {
    private static final Set<String> VANILLA_MODIFIERS =
            Set.of("GUNPOWDER", "DRAGON_BREATH", "REDSTONE", "GLOWSTONE_DUST", "FERMENTED_SPIDER_EYE");

    private PotionBrewRules() {}

    static boolean blocksVanillaModifier(boolean fuguPotion, String ingredientMaterial) {
        return fuguPotion && isVanillaModifier(ingredientMaterial);
    }

    static boolean isVanillaModifier(String ingredientMaterial) {
        String key = canonical(ingredientMaterial);
        return key != null && VANILLA_MODIFIERS.contains(key);
    }

    private static String canonical(String raw) {
        if (raw == null) {
            return null;
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        if (key.startsWith("minecraft:")) {
            key = key.substring("minecraft:".length());
        }
        if (key.isEmpty()) {
            return null;
        }
        return key.toUpperCase(Locale.ROOT);
    }
}
