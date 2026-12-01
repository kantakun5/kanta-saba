package dev.fugu.enchant;

import java.util.Locale;
import java.util.Map;

/** Pure merge/cap math for craft enchant transfer. */
final class CraftEnchantMath {
    private CraftEnchantMath() {}

    static void add(Map<String, Integer> levels, String key, int level) {
        if (levels == null || key == null || key.isBlank() || level <= 0) {
            return;
        }
        String canonical = key.toLowerCase(Locale.ROOT);
        levels.merge(canonical, level, (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + (long) b));
    }

    static int vanillaStore(int trueLevel) {
        return Math.max(1, Math.min(EnchantTrueLevels.VANILLA_STORE_CAP, trueLevel));
    }
}
