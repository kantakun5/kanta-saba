package dev.fugu.minion;

import com.artillexstudios.axminions.api.utils.Keys;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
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
    private static final NamespacedKey BAG = NamespacedKey.fromString("fugu:bag_instance");
    private static final NamespacedKey TICKET = NamespacedKey.fromString("fugu:gacha_ticket_rarity");
    private static final NamespacedKey POTION = NamespacedKey.fromString("fugupotions:kind");
    static final NamespacedKey GACHA_PRIZE = NamespacedKey.fromString("fugu:gacha_prize");
    private static final NamespacedKey AFFIX_BODY = NamespacedKey.fromString("fugucrafting:affix_body");
    private static final NamespacedKey AFFIX_RARITY = NamespacedKey.fromString("fugucrafting:affix_rarity");
    private static final NamespacedKey COMBAT_SKILL = NamespacedKey.fromString("fugucombat:skill_id");
    private static final NamespacedKey TRAINING_DUMMY =
            NamespacedKey.fromString("fugucombat:training_dummy_item");
    static final NamespacedKey TRUE_LEVEL = NamespacedKey.fromString("fugu:enchant_true_level");
    static final NamespacedKey TRUE_KEY = NamespacedKey.fromString("fugu:enchant_true_key");
    private static final String TRUE_PREFIX = "enchant_true_";

    private MinionStackRules() {}

    static boolean skip(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() < 1) {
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
        if (hasAnyType(pdc, Keys.MINION_TYPE)) {
            return true;
        }
        return filledContainer(meta);
    }

    static boolean hasProtectedCustomPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        return hasAnyType(pdc, BAG)
                || hasAnyType(pdc, TICKET)
                || hasAnyType(pdc, POTION)
                || hasAnyType(pdc, AFFIX_BODY)
                || hasAnyType(pdc, AFFIX_RARITY)
                || hasAnyType(pdc, COMBAT_SKILL)
                || hasAnyType(pdc, TRAINING_DUMMY);
    }

    static boolean isGachaPrize(PersistentDataContainerView pdc) {
        return pdc != null && hasAnyType(pdc, GACHA_PRIZE);
    }

    static int[] enchantLevelList(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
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
        if (isGachaPrize(pdc)) {
            return new int[0];
        }
        Map<String, Integer> levels = new LinkedHashMap<>();
        if (baseEnchants != null) {
            for (Map.Entry<String, Integer> entry : baseEnchants.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) {
                    continue;
                }
                String key = bareKey(entry.getKey());
                if (!key.isEmpty()) {
                    levels.merge(key, entry.getValue(), Math::max);
                }
            }
        }
        if (levels.isEmpty()) {
            return new int[0];
        }
        if (pdc != null) {
            applyPerEnchantTrueLevels(pdc, levels);
            applyLegacyTrueLevel(pdc, levels);
        }
        int[] out = new int[levels.size()];
        int n = 0;
        for (int level : levels.values()) {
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
            if (inner != null && !inner.getType().isAir() && inner.getAmount() > 0) {
                return true;
            }
        }
        return false;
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
            String key = bareKey(entry.getKey().getKey().getKey());
            if (!key.isEmpty()) {
                target.merge(key, entry.getValue(), Math::max);
            }
        }
    }

    private static void applyPerEnchantTrueLevels(
            PersistentDataContainerView pdc, Map<String, Integer> levels) {
        for (NamespacedKey key : pdc.getKeys()) {
            if (key == null || !"fugu".equals(key.getNamespace())) {
                continue;
            }
            String name = key.getKey();
            if (!name.startsWith(TRUE_PREFIX)
                    || "enchant_true_level".equals(name)
                    || "enchant_true_key".equals(name)) {
                continue;
            }
            String enchantName = bareKey(name.substring(TRUE_PREFIX.length()));
            if (enchantName.isEmpty() || !levels.containsKey(enchantName)) {
                continue;
            }
            if (!pdc.has(key, PersistentDataType.INTEGER)) {
                continue;
            }
            Integer lv = pdc.get(key, PersistentDataType.INTEGER);
            if (lv != null && lv > 0) {
                levels.computeIfPresent(enchantName, (k, existing) -> Math.max(existing, lv));
            }
        }
    }

    private static void applyLegacyTrueLevel(
            PersistentDataContainerView pdc, Map<String, Integer> levels) {
        if (TRUE_LEVEL == null || TRUE_KEY == null) {
            return;
        }
        if (!pdc.has(TRUE_LEVEL, PersistentDataType.INTEGER)
                || !pdc.has(TRUE_KEY, PersistentDataType.STRING)) {
            return;
        }
        Integer trueLevel = pdc.get(TRUE_LEVEL, PersistentDataType.INTEGER);
        String storedKey = pdc.get(TRUE_KEY, PersistentDataType.STRING);
        if (trueLevel == null || trueLevel <= 0 || storedKey == null || storedKey.isBlank()) {
            return;
        }
        String name = bareKey(storedKey);
        if (!name.isEmpty()) {
            levels.computeIfPresent(name, (k, existing) -> Math.max(existing, trueLevel));
        }
    }

    private static String bareKey(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        int colon = trimmed.indexOf(':');
        return colon >= 0 ? trimmed.substring(colon + 1).trim() : trimmed;
    }
}
