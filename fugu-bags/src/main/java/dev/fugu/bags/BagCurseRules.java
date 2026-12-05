package dev.fugu.bags;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** Offline-safe curse inspection helpers backed by {@link EnchantBridgeContract}. */
final class BagCurseRules {
    static final int MAX_CONTAINER_DEPTH = 4;
    private static final NamespacedKey LEGACY_TRUE_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_KEY_KEY);
    private static final NamespacedKey LEGACY_TRUE_LEVEL =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY);

    private BagCurseRules() {}

    static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    static Map<String, Integer> effectiveEnchants(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return Map.of();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return Map.of();
        }
        Map<String, Integer> applied = new LinkedHashMap<>();
        collectEnchantMap(applied, meta.getEnchants());
        Map<String, Integer> stored = new LinkedHashMap<>();
        if (meta instanceof EnchantmentStorageMeta storage) {
            collectEnchantMap(stored, storage.getStoredEnchants());
        }
        return effectiveEnchantsFromParts(applied, stored, meta.getPersistentDataContainer());
    }

    static Map<String, Integer> effectiveEnchantsFromParts(
            Map<String, Integer> appliedEnchants,
            Map<String, Integer> storedEnchants,
            PersistentDataContainer pdc) {
        Map<String, Integer> baseEnchants = new LinkedHashMap<>();
        mergeRawEnchantMap(baseEnchants, appliedEnchants);
        mergeRawEnchantMap(baseEnchants, storedEnchants);

        Map<String, Integer> perEnchantTrue = new LinkedHashMap<>();
        String legacyKey = null;
        Integer legacyLevel = null;
        if (pdc != null) {
            for (NamespacedKey key : pdc.getKeys()) {
                if (key == null
                        || !EnchantBridgeContract.PDC_NAMESPACE.equalsIgnoreCase(
                                key.getNamespace())) {
                    continue;
                }
                String enchantKey = EnchantBridgeContract.extractEnchantKeyFromTruePdc(key.getKey());
                if (enchantKey == null) {
                    continue;
                }
                Integer level = safeGetInt(pdc, key);
                if (level != null && level > 0) {
                    perEnchantTrue.merge(enchantKey, level, Math::max);
                }
            }
            if (LEGACY_TRUE_KEY != null) {
                legacyKey = safeGetString(pdc, LEGACY_TRUE_KEY);
            }
            if (LEGACY_TRUE_LEVEL != null) {
                legacyLevel = safeGetInt(pdc, LEGACY_TRUE_LEVEL);
            }
        }
        return EnchantBridgeContract.resolveEffectiveEnchants(
                baseEnchants, perEnchantTrue, legacyKey, legacyLevel);
    }

    static int vanishingLevel(ItemStack stack) {
        return curseLevel(stack, EnchantBridgeContract.VANISHING_CURSE_KEY);
    }

    static int bindingLevel(ItemStack stack) {
        return curseLevel(stack, EnchantBridgeContract.BINDING_CURSE_KEY);
    }

    static boolean hasBindingOrVanishingCurse(ItemStack stack) {
        return hasBindingOrVanishingCurse(stack, 0);
    }

    private static boolean hasBindingOrVanishingCurse(ItemStack stack, int depth) {
        if (stack == null || isAir(stack.getType()) || depth > MAX_CONTAINER_DEPTH) {
            return false;
        }
        Map<String, Integer> resolved = effectiveEnchants(stack);
        if (EnchantBridgeContract.hasCurse(resolved, EnchantBridgeContract.BINDING_CURSE_KEY)
                || EnchantBridgeContract.hasCurse(resolved, EnchantBridgeContract.VANISHING_CURSE_KEY)) {
            return true;
        }
        if (depth == MAX_CONTAINER_DEPTH) {
            return false;
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                for (ItemStack child : bundle.getItems()) {
                    if (hasBindingOrVanishingCurse(child, depth + 1)) {
                        return true;
                    }
                }
            }
            if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
                BlockState state = blockMeta.getBlockState();
                if (state instanceof Container container) {
                    for (ItemStack child : container.getInventory().getContents()) {
                        if (hasBindingOrVanishingCurse(child, depth + 1)) {
                            return true;
                        }
                    }
                } else if (state instanceof InventoryHolder holder) {
                    for (ItemStack child : holder.getInventory().getContents()) {
                        if (hasBindingOrVanishingCurse(child, depth + 1)) {
                            return true;
                        }
                    }
                }
            }
        }
        try {
            if (stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null) {
                    for (ItemStack child : contents.contents()) {
                        if (hasBindingOrVanishingCurse(child, depth + 1)) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null) {
                    for (ItemStack child : bundle.contents()) {
                        if (hasBindingOrVanishingCurse(child, depth + 1)) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        return false;
    }

    private static int curseLevel(ItemStack stack, String curseKey) {
        Map<String, Integer> resolved = effectiveEnchants(stack);
        Integer level = resolved.get(curseKey);
        return level == null ? 0 : Math.max(0, level);
    }

    private static void collectEnchantMap(
            Map<String, Integer> target, Map<Enchantment, Integer> source) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (Map.Entry<Enchantment, Integer> entry : source.entrySet()) {
            Enchantment enchantment = entry.getKey();
            Integer level = entry.getValue();
            if (enchantment == null || enchantment.getKey() == null || level == null || level <= 0) {
                continue;
            }
            target.merge(enchantment.getKey().toString(), level, Math::max);
        }
    }

    private static void mergeRawEnchantMap(
            Map<String, Integer> target, Map<String, Integer> source) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = entry.getKey();
            Integer level = entry.getValue();
            if (key == null || key.isBlank() || level == null || level <= 0) {
                continue;
            }
            target.merge(key, level, Math::max);
        }
    }

    private static Integer safeGetInt(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            return pdc.get(key, PersistentDataType.INTEGER);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String safeGetString(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            return pdc.get(key, PersistentDataType.STRING);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
