package dev.fugu.trade;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Inspects applied, stored, and Bridge true-level PDC enchantments and curses on trade items. */
final class TradeEnchantInspector {
    private static final NamespacedKey TRUE_LEVEL =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY);
    private static final NamespacedKey TRUE_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_KEY_KEY);

    record Inspection(
            boolean enchantedBook,
            Map<String, Integer> effectiveEnchants,
            boolean hasOver255,
            boolean hasBindingCurse,
            int bindingLevel,
            boolean hasVanishingCurse,
            int vanishingLevel) {
        static final Inspection EMPTY =
                new Inspection(false, Map.of(), false, false, 0, false, 0);

        boolean hasAnyCurse() {
            return hasBindingCurse || hasVanishingCurse;
        }
    }

    private TradeEnchantInspector() {}

    static Inspection inspect(ItemStack stack) {
        if (TradeSession.isEmpty(stack)) {
            return Inspection.EMPTY;
        }
        boolean enchantedBook = stack.getType() == Material.ENCHANTED_BOOK;
        if (!stack.hasItemMeta()) {
            return inspect(enchantedBook, Map.of(), null);
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return inspect(enchantedBook, Map.of(), null);
        }
        Map<String, Integer> base = new LinkedHashMap<>();
        for (Map.Entry<Enchantment, Integer> entry : meta.getEnchants().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                String key = EnchantBridgeContract.normalizeEnchantKey(entry.getKey().getKey().getKey());
                if (key != null) {
                    base.merge(key, entry.getValue(), Math::max);
                }
            }
        }
        if (meta instanceof EnchantmentStorageMeta storage) {
            for (Map.Entry<Enchantment, Integer> entry : storage.getStoredEnchants().entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                    String key = EnchantBridgeContract.normalizeEnchantKey(entry.getKey().getKey().getKey());
                    if (key != null) {
                        base.merge(key, entry.getValue(), Math::max);
                    }
                }
            }
        }
        return inspect(enchantedBook, base, meta.getPersistentDataContainer());
    }

    static Inspection inspect(
            boolean enchantedBook,
            Map<String, Integer> baseEnchants,
            PersistentDataContainerView pdc) {
        Map<String, Integer> perEnchant = extractPerEnchantTrueLevels(pdc);
        String legacyKey = extractLegacyTrueKey(pdc);
        Integer legacyLevel = extractLegacyTrueLevel(pdc);
        Map<String, Integer> resolved =
                new LinkedHashMap<>(
                        EnchantBridgeContract.resolveEffectiveEnchants(
                                baseEnchants, perEnchant, legacyKey, legacyLevel));
        if (legacyLevel != null
                && legacyLevel > 0
                && EnchantBridgeContract.normalizeEnchantKey(legacyKey) == null
                && resolved.size() == 1) {
            String onlyKey = resolved.keySet().iterator().next();
            resolved.merge(onlyKey, legacyLevel, Math::max);
        }
        boolean over255 = false;
        for (Integer lv : resolved.values()) {
            if (lv != null && lv > 255) {
                over255 = true;
                break;
            }
        }
        boolean hasBinding =
                EnchantBridgeContract.hasCurse(resolved, EnchantBridgeContract.BINDING_CURSE_KEY);
        int bindingLv =
                hasBinding ? resolved.getOrDefault(EnchantBridgeContract.BINDING_CURSE_KEY, 0) : 0;
        boolean hasVanishing =
                EnchantBridgeContract.hasCurse(resolved, EnchantBridgeContract.VANISHING_CURSE_KEY);
        int vanishingLv =
                hasVanishing ? resolved.getOrDefault(EnchantBridgeContract.VANISHING_CURSE_KEY, 0) : 0;
        return new Inspection(
                enchantedBook,
                Map.copyOf(resolved),
                over255,
                hasBinding,
                bindingLv,
                hasVanishing,
                vanishingLv);
    }

    static boolean hasBindingCurse(ItemStack stack) {
        return inspect(stack).hasBindingCurse();
    }

    static boolean hasVanishingCurse(ItemStack stack) {
        return inspect(stack).hasVanishingCurse();
    }

    static boolean hasBindingCurse(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        return inspect(false, baseEnchants, pdc).hasBindingCurse();
    }

    static boolean hasVanishingCurse(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        return inspect(false, baseEnchants, pdc).hasVanishingCurse();
    }

    private static Map<String, Integer> extractPerEnchantTrueLevels(
            PersistentDataContainerView pdc) {
        Map<String, Integer> levels = new LinkedHashMap<>();
        if (pdc == null) {
            return levels;
        }
        for (NamespacedKey key : pdc.getKeys()) {
            if (!EnchantBridgeContract.PDC_NAMESPACE.equals(key.getNamespace())) {
                continue;
            }
            String enchantName = EnchantBridgeContract.extractEnchantKeyFromTruePdc(key.getKey());
            if (enchantName == null || !pdc.has(key, PersistentDataType.INTEGER)) {
                continue;
            }
            Integer lv = pdc.get(key, PersistentDataType.INTEGER);
            if (lv != null && lv > 0) {
                levels.merge(enchantName, lv, Math::max);
            }
        }
        return levels;
    }

    private static String extractLegacyTrueKey(PersistentDataContainerView pdc) {
        if (pdc == null || TRUE_KEY == null || !pdc.has(TRUE_KEY, PersistentDataType.STRING)) {
            return null;
        }
        return pdc.get(TRUE_KEY, PersistentDataType.STRING);
    }

    private static Integer extractLegacyTrueLevel(PersistentDataContainerView pdc) {
        if (pdc == null || TRUE_LEVEL == null || !pdc.has(TRUE_LEVEL, PersistentDataType.INTEGER)) {
            return null;
        }
        return pdc.get(TRUE_LEVEL, PersistentDataType.INTEGER);
    }
}
