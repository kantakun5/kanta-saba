package dev.fugu.combat;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Offline-safe helper for inspecting curses, effective enchantments (including {@code fugu:enchant_true_*}),
 * and preserving external Bridge/Crafting/Bag PDC, enchantments, flags, and lore across item rewrites.
 */
public final class CombatEnchantGuard {
    private static final List<PersistentDataType<?, ?>> SCALAR_PDC_TYPES =
            List.of(
                    PersistentDataType.INTEGER,
                    PersistentDataType.STRING,
                    PersistentDataType.BYTE,
                    PersistentDataType.LONG,
                    PersistentDataType.DOUBLE,
                    PersistentDataType.FLOAT,
                    PersistentDataType.SHORT,
                    PersistentDataType.BOOLEAN,
                    PersistentDataType.BYTE_ARRAY,
                    PersistentDataType.INTEGER_ARRAY,
                    PersistentDataType.LONG_ARRAY);

    private static final List<PersistentDataType<?, ?>> LIST_PDC_TYPES =
            List.of(
                    PersistentDataType.LIST.strings(),
                    PersistentDataType.LIST.integers(),
                    PersistentDataType.LIST.bytes(),
                    PersistentDataType.LIST.shorts(),
                    PersistentDataType.LIST.longs(),
                    PersistentDataType.LIST.floats(),
                    PersistentDataType.LIST.doubles(),
                    PersistentDataType.LIST.booleans(),
                    PersistentDataType.LIST.byteArrays(),
                    PersistentDataType.LIST.integerArrays(),
                    PersistentDataType.LIST.longArrays());

    private static final PlainTextComponentSerializer PLAIN_TEXT =
            PlainTextComponentSerializer.plainText();

    private CombatEnchantGuard() {}

    /** Offline-safe air check avoiding {@link Material#isAir()} server registry lookups. */
    public static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    /**
     * Resolves all effective enchantments on {@code stack}, including applied enchants,
     * {@link EnchantmentStorageMeta} stored enchants, {@code fugu:enchant_true_*}, and the legacy pair.
     */
    public static Map<String, Integer> resolveEffectiveEnchants(ItemStack stack) {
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
        return resolveEffectiveEnchantsFromParts(applied, stored, meta.getPersistentDataContainer());
    }

    /**
     * Resolves effective applied enchantments for active weapon/tool use, returning empty for
     * unapplied {@link Material#ENCHANTED_BOOK} or {@link EnchantmentStorageMeta} items.
     */
    public static Map<String, Integer> resolveAppliedEffectiveEnchants(ItemStack stack) {
        if (stack == null
                || isAir(stack.getType())
                || stack.getType() == Material.ENCHANTED_BOOK
                || !stack.hasItemMeta()) {
            return Map.of();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || meta instanceof EnchantmentStorageMeta) {
            return Map.of();
        }
        Map<String, Integer> applied = new LinkedHashMap<>();
        collectEnchantMap(applied, meta.getEnchants());
        return resolveEffectiveEnchantsFromParts(applied, Map.of(), meta.getPersistentDataContainer());
    }

    static Map<String, Integer> resolveEffectiveEnchantsFromParts(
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
                        || !EnchantBridgeContract.PDC_NAMESPACE.equalsIgnoreCase(key.getNamespace())) {
                    continue;
                }
                String keyName = key.getKey();
                if (EnchantBridgeContract.LEGACY_TRUE_KEY_KEY.equalsIgnoreCase(keyName)) {
                    legacyKey = safeGetString(pdc, key);
                    continue;
                }
                if (EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY.equalsIgnoreCase(keyName)) {
                    legacyLevel = safeGetInt(pdc, key);
                    continue;
                }
                String enchantKey = EnchantBridgeContract.extractEnchantKeyFromTruePdc(keyName);
                if (enchantKey == null) {
                    continue;
                }
                Integer level = safeGetInt(pdc, key);
                if (level != null && level > 0) {
                    perEnchantTrue.merge(enchantKey, level, Math::max);
                }
            }
        }
        return EnchantBridgeContract.resolveEffectiveEnchants(
                baseEnchants, perEnchantTrue, legacyKey, legacyLevel);
    }

    /** Returns true when {@code stack} carries Binding or Vanishing Curse (> 0) from any source. */
    public static boolean hasBindingOrVanishingCurse(ItemStack stack) {
        Map<String, Integer> resolved = resolveEffectiveEnchants(stack);
        return EnchantBridgeContract.hasCurse(resolved, EnchantBridgeContract.BINDING_CURSE_KEY)
                || EnchantBridgeContract.hasCurse(resolved, EnchantBridgeContract.VANISHING_CURSE_KEY);
    }

    /**
     * Returns true when {@code stack} carries any vanilla/stored enchantment or protected external PDC
     * state (e.g. {@code fugu:enchant_true_*}, {@code fugu:gacha_prize}, {@code fugu:trader_bought},
     * {@code fugucrafting:*}, {@code fugubags:*}, or protected {@code fuguenchantbridge:*} counters),
     * ignoring {@code fugucombat:*} keys and transient {@code stat_lore_sig}.
     */
    public static boolean hasProtectedExternalState(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        if (!resolveEffectiveEnchants(stack).isEmpty()) {
            return true;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc != null) {
            for (NamespacedKey key : pdc.getKeys()) {
                if (key == null) {
                    continue;
                }
                String namespace = key.getNamespace();
                if (EnchantBridgeContract.COMBAT_NAMESPACE.equalsIgnoreCase(namespace)) {
                    continue;
                }
                if (EnchantBridgeContract.isProtectedPdcKey(namespace, key.getKey())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Copies external enchantments, non-{@code fugucombat} PDC entries, hide-enchant flags, and
     * non-combat foreign lore lines (placing {@code fuguenchantbridge/stat_lore} before
     * {@code fugucrafting/affix} at the tail) from {@code source} onto {@code target}.
     */
    public static void preserveExternalState(ItemStack source, ItemStack target) {
        preserveExternalState(source, target, Set.of());
    }

    /**
     * Overload that also strips unmarked ({@code insertion == null}) legacy combat skill lore lines
     * matching {@code legacyOwnPlainLines} when {@code source} lore lacks the
     * {@link EnchantBridgeContract#LORE_INSERTION_COMBAT_SKILL} marker.
     */
    public static void preserveExternalState(
            ItemStack source, ItemStack target, Set<String> legacyOwnPlainLines) {
        if (source == null
                || target == null
                || isAir(source.getType())
                || isAir(target.getType())
                || !source.hasItemMeta()) {
            return;
        }
        ItemMeta srcMeta = source.getItemMeta();
        ItemMeta dstMeta = target.getItemMeta();
        if (srcMeta == null || dstMeta == null) {
            return;
        }

        Map<Enchantment, Integer> applied = srcMeta.getEnchants();
        if (applied != null) {
            for (Map.Entry<Enchantment, Integer> entry : applied.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                    dstMeta.addEnchant(entry.getKey(), entry.getValue(), true);
                }
            }
        }
        if (srcMeta instanceof EnchantmentStorageMeta srcStorage
                && dstMeta instanceof EnchantmentStorageMeta dstStorage) {
            Map<Enchantment, Integer> stored = srcStorage.getStoredEnchants();
            if (stored != null) {
                for (Map.Entry<Enchantment, Integer> entry : stored.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0) {
                        dstStorage.addStoredEnchant(entry.getKey(), entry.getValue(), true);
                    }
                }
            }
        }

        if (srcMeta.hasItemFlag(ItemFlag.HIDE_ENCHANTS)) {
            dstMeta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        }
        if (srcMeta.hasItemFlag(ItemFlag.HIDE_STORED_ENCHANTS)) {
            dstMeta.addItemFlags(ItemFlag.HIDE_STORED_ENCHANTS);
        }

        PersistentDataContainer srcPdc = srcMeta.getPersistentDataContainer();
        PersistentDataContainer dstPdc = dstMeta.getPersistentDataContainer();
        if (srcPdc != null && dstPdc != null) {
            for (NamespacedKey key : srcPdc.getKeys()) {
                if (key == null || EnchantBridgeContract.COMBAT_NAMESPACE.equalsIgnoreCase(key.getNamespace())) {
                    continue;
                }
                copyPdcKey(srcPdc, dstPdc, key);
            }
        }

        mergeForeignLore(srcMeta, dstMeta, legacyOwnPlainLines);
        target.setItemMeta(dstMeta);
    }

    private static void mergeForeignLore(
            ItemMeta srcMeta, ItemMeta dstMeta, Set<String> legacyOwnPlainLines) {
        List<Component> srcLore = srcMeta.hasLore() ? srcMeta.lore() : null;
        if (srcLore == null || srcLore.isEmpty()) {
            return;
        }
        boolean stripLegacyOwn =
                legacyOwnPlainLines != null
                        && !legacyOwnPlainLines.isEmpty()
                        && !hasCombatSkillMarker(srcLore);
        List<Component> otherForeign = new ArrayList<>();
        List<Component> bridgeLines = new ArrayList<>();
        List<Component> affixLines = new ArrayList<>();
        for (Component line : srcLore) {
            if (line == null) {
                continue;
            }
            String insertion = line.insertion();
            if (EnchantBridgeContract.isCombatLoreInsertion(insertion)) {
                continue;
            }
            if (stripLegacyOwn
                    && insertion == null
                    && legacyOwnPlainLines.contains(PLAIN_TEXT.serialize(line))) {
                continue;
            }
            if (EnchantBridgeContract.isBridgeLoreInsertion(insertion)) {
                bridgeLines.add(line);
            } else if (EnchantBridgeContract.isAffixLoreInsertion(insertion)) {
                affixLines.add(line);
            } else {
                otherForeign.add(line);
            }
        }
        if (otherForeign.isEmpty() && bridgeLines.isEmpty() && affixLines.isEmpty()) {
            return;
        }
        List<Component> merged = new ArrayList<>();
        List<Component> dstLore = dstMeta.hasLore() ? dstMeta.lore() : null;
        if (dstLore != null) {
            for (Component line : dstLore) {
                if (line != null) {
                    merged.add(line);
                }
            }
        }
        merged.addAll(otherForeign);
        merged.addAll(bridgeLines);
        merged.addAll(affixLines);
        dstMeta.lore(merged);
    }

    private static boolean hasCombatSkillMarker(List<Component> lore) {
        for (Component line : lore) {
            if (line != null
                    && EnchantBridgeContract.LORE_INSERTION_COMBAT_SKILL.equals(line.insertion())) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void copyPdcKey(
            PersistentDataContainer src, PersistentDataContainer dst, NamespacedKey key) {
        for (PersistentDataType type : SCALAR_PDC_TYPES) {
            if (safeCopy(src, dst, key, type)) {
                return;
            }
        }
        for (PersistentDataType type : LIST_PDC_TYPES) {
            if (safeCopy(src, dst, key, type)) {
                return;
            }
        }
        if (safeCopy(src, dst, key, PersistentDataType.LIST.dataContainers())) {
            return;
        }
        safeCopy(src, dst, key, PersistentDataType.TAG_CONTAINER);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean safeCopy(
            PersistentDataContainer src,
            PersistentDataContainer dst,
            NamespacedKey key,
            PersistentDataType type) {
        try {
            if (!src.has(key, type)) {
                return false;
            }
            Object val = src.get(key, type);
            if (val != null && type.getComplexType().isInstance(val)) {
                dst.set(key, type, val);
                return true;
            }
        } catch (RuntimeException ignored) {
            return false;
        }
        return false;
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
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String safeGetString(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            return pdc.get(key, PersistentDataType.STRING);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
