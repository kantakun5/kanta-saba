package dev.fugu.minion;

import com.artillexstudios.axminions.api.utils.Keys;
import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.api.trader.EquipmentProtectionPolicy;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Items the shop would not buy at the oracle price, or that must stay in the chest. */
final class MinionStackRules {
    private static final String RAID_NAMESPACE = "fugu_raid";
    private static final String COOKING_NAMESPACE = "fugu_cooking";
    private static final String BOSS_LIFE_NAMESPACE = BossResidueCatalog.PDC_NAMESPACE;
    private static final NamespacedKey BAG = NamespacedKey.fromString("fugu:bag_instance");
    static final NamespacedKey GACHA_PRIZE =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.GACHA_PRIZE_KEY);
    static final NamespacedKey TRADER_BOUGHT =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.TRADER_BOUGHT_KEY);
    private static final NamespacedKey AFFIX_BODY = NamespacedKey.fromString("fugucrafting:affix_body");
    private static final NamespacedKey AFFIX_RARITY = NamespacedKey.fromString("fugucrafting:affix_rarity");
    static final NamespacedKey TRUE_LEVEL =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY);
    static final NamespacedKey TRUE_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_KEY_KEY);

    private MinionStackRules() {}

    static boolean skip(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || stack.getAmount() < 1) {
            return true;
        }
        if (!stack.hasItemMeta()) {
            return filledContainer(stack);
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return filledContainer(stack);
        }
        var pdc = meta.getPersistentDataContainer();
        if (hasProtectedCustomPdc(pdc)) {
            return true;
        }
        if (hasCurse(collectBaseEnchants(meta), pdc)) {
            return true;
        }
        if (hasAnyType(pdc, Keys.MINION_TYPE)) {
            return true;
        }
        return filledContainer(stack);
    }

    static boolean hasProtectedCustomPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        // B-238 §7.1 shared policy (Tables A+B): every 3D equipment identity (training dummy,
        // alchemy furnace, cooking utensils, fishing kits, stock boards, lounge tables) and the
        // pre-existing protected keys (incl. fugupotions:kind) block the sale; a malformed
        // Table A entry protects too (fail-closed). An unreadable snapshot also protects.
        Map<String, Object> snapshot = pdcSnapshot(pdc);
        if (snapshot == null || EquipmentProtectionPolicy.isProtected(snapshot)) {
            return true;
        }
        // Minion-local protections the shared policy deliberately does not own (bag instances,
        // crafting affixes), plus the incumbent namespace-wide raid/cooking guards — kept at
        // full strength so this integration never weakens an existing rule.
        if (hasAnyType(pdc, BAG) || hasAnyType(pdc, AFFIX_BODY) || hasAnyType(pdc, AFFIX_RARITY)) {
            return true;
        }
        return hasRaidPdc(pdc)
                || hasCookingPdc(pdc)
                || hasBossLifePdc(pdc)
                || hasCurse(Map.of(), pdc);
    }

    /**
     * Converts a PDC view into the {@code "<namespace>:<key>"} snapshot {@link
     * EquipmentProtectionPolicy} consumes, keeping Bukkit scalar runtime types (String for
     * STRING, Byte for BYTE, …). Returns {@code null} when the keys cannot even be enumerated.
     */
    static Map<String, Object> pdcSnapshot(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return null;
        }
        Set<NamespacedKey> keys;
        try {
            keys = pdc.getKeys();
        } catch (RuntimeException ex) {
            return null;
        }
        if (keys == null) {
            return Map.of();
        }
        LinkedHashMap<String, Object> snapshot = new LinkedHashMap<>();
        for (NamespacedKey key : keys) {
            if (key != null) {
                snapshot.put(key.toString(), readTypedScalar(pdc, key));
            }
        }
        return snapshot;
    }

    private static Object readTypedScalar(PersistentDataContainerView pdc, NamespacedKey key) {
        Object value = getOrNull(pdc, key, PersistentDataType.STRING);
        if (value == null) {
            value = getOrNull(pdc, key, PersistentDataType.BYTE);
        }
        if (value == null) {
            value = getOrNull(pdc, key, PersistentDataType.INTEGER);
        }
        if (value == null) {
            value = getOrNull(pdc, key, PersistentDataType.LONG);
        }
        if (value == null) {
            value = getOrNull(pdc, key, PersistentDataType.DOUBLE);
        }
        if (value == null) {
            value = getOrNull(pdc, key, PersistentDataType.FLOAT);
        }
        if (value == null) {
            value = getOrNull(pdc, key, PersistentDataType.SHORT);
        }
        return value;
    }

    private static Object getOrNull(
            PersistentDataContainerView pdc, NamespacedKey key, PersistentDataType<?, ?> type) {
        try {
            return pdc.get(key, type);
        } catch (RuntimeException ex) {
            // Type-mismatched reads throw on some PDC implementations; try the next type.
            return null;
        }
    }

    private static boolean hasRaidPdc(PersistentDataContainerView pdc) {
        return hasNamespacePdc(pdc, RAID_NAMESPACE);
    }

    private static boolean hasCookingPdc(PersistentDataContainerView pdc) {
        return hasNamespacePdc(pdc, COOKING_NAMESPACE);
    }

    // B-251: protect by namespace so residue, refined and future processed items are all covered.
    private static boolean hasBossLifePdc(PersistentDataContainerView pdc) {
        return hasNamespacePdc(pdc, BOSS_LIFE_NAMESPACE);
    }

    private static boolean hasNamespacePdc(PersistentDataContainerView pdc, String namespace) {
        var keys = pdc.getKeys();
        if (keys == null) {
            return false;
        }
        for (NamespacedKey key : keys) {
            if (key != null && namespace.equalsIgnoreCase(key.getNamespace())) {
                return true;
            }
        }
        return false;
    }

    static boolean hasCurse(Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        Map<String, Integer> resolved = resolveEffectiveEnchants(baseEnchants, pdc);
        return EnchantBridgeContract.hasCurse(resolved, EnchantBridgeContract.BINDING_CURSE_KEY)
                || EnchantBridgeContract.hasCurse(resolved, EnchantBridgeContract.VANISHING_CURSE_KEY);
    }

    static boolean isGachaPrizeItem(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && isGachaPrize(meta.getPersistentDataContainer());
    }

    static boolean isGachaPrize(PersistentDataContainerView pdc) {
        return pdc != null && hasAnyType(pdc, GACHA_PRIZE);
    }

    static boolean isTraderBought(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && isTraderBoughtPdc(meta.getPersistentDataContainer());
    }

    static boolean isTraderBoughtPdc(PersistentDataContainerView pdc) {
        return pdc != null && hasAnyType(pdc, TRADER_BOUGHT);
    }

    static int[] enchantLevelList(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return new int[0];
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return new int[0];
        }
        try {
            return extractLevels(collectBaseEnchants(meta), meta.getPersistentDataContainer());
        } catch (RuntimeException ex) {
            return new int[0];
        }
    }

    static int[] extractLevels(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        if (isGachaPrize(pdc) || isTraderBoughtPdc(pdc)) {
            return new int[0];
        }
        Map<String, Integer> resolved = resolveEffectiveEnchants(baseEnchants, pdc);
        Map<String, Integer> positiveNonCurse = EnchantBridgeContract.nonCurseEnchants(resolved);
        if (positiveNonCurse.isEmpty()) {
            return new int[0];
        }
        int[] out = new int[positiveNonCurse.size()];
        int n = 0;
        for (int level : positiveNonCurse.values()) {
            if (level > 0) {
                out[n++] = level;
            }
        }
        if (n == out.length) {
            return out;
        }
        int[] trimmed = new int[n];
        System.arraycopy(out, 0, trimmed, 0, n);
        return trimmed;
    }

    static int enchantLevels(ItemStack stack) {
        return sumLevels(enchantLevelList(stack));
    }

    static int enchantLevels(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        return sumLevels(extractLevels(baseEnchants, pdc));
    }

    private static int sumLevels(int[] levels) {
        if (levels == null || levels.length == 0) {
            return 0;
        }
        try {
            int sum = 0;
            for (int level : levels) {
                if (level > 0) {
                    sum = Math.addExact(sum, level);
                }
            }
            return sum;
        } catch (ArithmeticException ex) {
            return Integer.MAX_VALUE;
        }
    }

    private static boolean hasAnyType(PersistentDataContainerView pdc, NamespacedKey key) {
        return key != null && pdc.has(key);
    }

    static boolean filledContainer(ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return false;
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                return true;
            }
            if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
                if (blockMeta.getBlockState() instanceof Container container && hasAnyItem(container)) {
                    return true;
                }
                if (blockMeta.getBlockState() instanceof InventoryHolder holder && hasAnyItem(holder)) {
                    return true;
                }
            }
        }
        try {
            if (stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null) {
                    for (ItemStack inner : contents.contents()) {
                        if (inner != null && !isAir(inner.getType()) && inner.getAmount() > 0) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components
            // (DataComponentTypes also fails to initialise without a server registry).
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null) {
                    for (ItemStack inner : bundle.contents()) {
                        if (inner != null && !isAir(inner.getType()) && inner.getAmount() > 0) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components
            // (DataComponentTypes also fails to initialise without a server registry).
        }
        return false;
    }

    private static boolean hasAnyItem(InventoryHolder holder) {
        for (ItemStack inner : holder.getInventory().getContents()) {
            if (inner != null && !isAir(inner.getType()) && inner.getAmount() > 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAir(Material m) {
        return m == null || m == Material.AIR || m == Material.CAVE_AIR || m == Material.VOID_AIR;
    }

    private static Map<String, Integer> collectBaseEnchants(ItemMeta meta) {
        Map<String, Integer> base = new LinkedHashMap<>();
        mergeEnchantEntries(meta.getEnchants(), base);
        if (meta instanceof EnchantmentStorageMeta storage) {
            mergeEnchantEntries(storage.getStoredEnchants(), base);
        }
        return base;
    }

    private static void mergeEnchantEntries(
            Map<Enchantment, Integer> source, Map<String, Integer> target) {
        for (Map.Entry<Enchantment, Integer> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) {
                continue;
            }
            String key = EnchantBridgeContract.normalizeEnchantKey(entry.getKey().getKey().getKey());
            if (key != null) {
                target.merge(key, entry.getValue(), Math::max);
            }
        }
    }

    static Map<String, Integer> resolveEffectiveEnchants(
            Map<String, Integer> baseEnchants, PersistentDataContainerView pdc) {
        Map<String, Integer> perEnchantTrue = new LinkedHashMap<>();
        String legacyTrueKey = null;
        Integer legacyTrueLevel = null;
        if (pdc != null) {
            var keys = pdc.getKeys();
            if (keys != null) {
                for (NamespacedKey key : keys) {
                    if (key == null
                            || !EnchantBridgeContract.PDC_NAMESPACE.equals(key.getNamespace())) {
                        continue;
                    }
                    String enchantName =
                            EnchantBridgeContract.extractEnchantKeyFromTruePdc(key.getKey());
                    if (enchantName == null || !pdc.has(key, PersistentDataType.INTEGER)) {
                        continue;
                    }
                    Integer lv = pdc.get(key, PersistentDataType.INTEGER);
                    if (lv != null && lv > 0) {
                        perEnchantTrue.merge(enchantName, lv, Math::max);
                    }
                }
            }
            if (TRUE_LEVEL != null
                    && TRUE_KEY != null
                    && pdc.has(TRUE_LEVEL, PersistentDataType.INTEGER)
                    && pdc.has(TRUE_KEY, PersistentDataType.STRING)) {
                legacyTrueLevel = pdc.get(TRUE_LEVEL, PersistentDataType.INTEGER);
                legacyTrueKey = pdc.get(TRUE_KEY, PersistentDataType.STRING);
            }
        }
        return EnchantBridgeContract.resolveEffectiveEnchants(
                baseEnchants, perEnchantTrue, legacyTrueKey, legacyTrueLevel);
    }
}
