package dev.fugu.minion;

import com.artillexstudios.axminions.api.utils.Keys;
import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.LinkedHashMap;
import java.util.Map;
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
    private static final NamespacedKey TICKET = NamespacedKey.fromString("fugu:gacha_ticket_rarity");
    private static final NamespacedKey POTION = NamespacedKey.fromString("fugupotions:kind");
    static final NamespacedKey GACHA_PRIZE =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.GACHA_PRIZE_KEY);
    static final NamespacedKey TRADER_BOUGHT =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE + ":" + EnchantBridgeContract.TRADER_BOUGHT_KEY);
    private static final NamespacedKey AFFIX_BODY = NamespacedKey.fromString("fugucrafting:affix_body");
    private static final NamespacedKey AFFIX_RARITY = NamespacedKey.fromString("fugucrafting:affix_rarity");
    private static final NamespacedKey COMBAT_SKILL = NamespacedKey.fromString("fugucombat:skill_id");
    private static final NamespacedKey TRAINING_DUMMY =
            NamespacedKey.fromString("fugucombat:training_dummy_item");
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
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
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
        return filledContainer(meta);
    }

    static boolean hasProtectedCustomPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        if (hasAnyType(pdc, BAG)
                || hasAnyType(pdc, TICKET)
                || hasAnyType(pdc, POTION)
                || hasAnyType(pdc, AFFIX_BODY)
                || hasAnyType(pdc, AFFIX_RARITY)
                || hasAnyType(pdc, COMBAT_SKILL)
                || hasAnyType(pdc, TRAINING_DUMMY)) {
            return true;
        }
        return hasRaidPdc(pdc)
                || hasCookingPdc(pdc)
                || hasBossLifePdc(pdc)
                || hasCurse(Map.of(), pdc);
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

    private static boolean filledContainer(ItemMeta meta) {
        if (meta instanceof BundleMeta bundle) {
            return bundle.hasItems();
        }
        if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
            if (blockMeta.getBlockState() instanceof Container container) {
                return hasAnyItem(container);
            }
            if (blockMeta.getBlockState() instanceof InventoryHolder holder) {
                return hasAnyItem(holder);
            }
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
