package dev.fugu.minion;

import com.artillexstudios.axminions.api.utils.Keys;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.LinkedHashMap;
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
    private static final NamespacedKey GACHA_PRIZE = NamespacedKey.fromString("fugu:gacha_prize");
    private static final NamespacedKey AFFIX_BODY = NamespacedKey.fromString("fugucrafting:affix_body");
    private static final NamespacedKey AFFIX_RARITY = NamespacedKey.fromString("fugucrafting:affix_rarity");
    private static final NamespacedKey COMBAT_SKILL = NamespacedKey.fromString("fugucombat:skill_id");
    private static final NamespacedKey TRAINING_DUMMY =
            NamespacedKey.fromString("fugucombat:training_dummy_item");
    private static final NamespacedKey TRUE_LEVEL = NamespacedKey.fromString("fugu:enchant_true_level");
    private static final NamespacedKey TRUE_KEY = NamespacedKey.fromString("fugu:enchant_true_key");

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
        if (pdc.has(Keys.MINION_TYPE, PersistentDataType.STRING)) {
            return true;
        }
        return filledContainer(meta);
    }

    static boolean hasProtectedCustomPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        if (BAG != null && pdc.has(BAG, PersistentDataType.STRING)) {
            return true;
        }
        if (TICKET != null && pdc.has(TICKET, PersistentDataType.STRING)) {
            return true;
        }
        if (POTION != null && pdc.has(POTION, PersistentDataType.STRING)) {
            return true;
        }
        if (AFFIX_BODY != null && pdc.has(AFFIX_BODY)) {
            return true;
        }
        if (AFFIX_RARITY != null && pdc.has(AFFIX_RARITY)) {
            return true;
        }
        if (COMBAT_SKILL != null && pdc.has(COMBAT_SKILL)) {
            return true;
        }
        return TRAINING_DUMMY != null && pdc.has(TRAINING_DUMMY);
    }

    static boolean isGachaPrize(PersistentDataContainerView pdc) {
        return pdc != null && GACHA_PRIZE != null && pdc.has(GACHA_PRIZE);
    }

    static int[] enchantLevelList(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return new int[0];
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || isGachaPrize(meta.getPersistentDataContainer())) {
            return new int[0];
        }
        try {
            Map<Enchantment, Integer> levels = enchantMap(meta);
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
        } catch (RuntimeException ex) {
            return new int[0];
        }
    }

    static int enchantLevels(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || isGachaPrize(meta.getPersistentDataContainer())) {
            return 0;
        }
        try {
            Map<Enchantment, Integer> levels = enchantMap(meta);
            int sum = 0;
            for (int level : levels.values()) {
                if (level > 0) {
                    sum = Math.addExact(sum, level);
                }
            }
            return sum;
        } catch (ArithmeticException ex) {
            return Integer.MAX_VALUE;
        } catch (RuntimeException ex) {
            return 0;
        }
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

    private static Map<Enchantment, Integer> enchantMap(ItemMeta meta) {
        Map<Enchantment, Integer> levels = new LinkedHashMap<>();
        levels.putAll(meta.getEnchants());
        if (meta instanceof EnchantmentStorageMeta storage) {
            for (Map.Entry<Enchantment, Integer> entry : storage.getStoredEnchants().entrySet()) {
                levels.merge(entry.getKey(), entry.getValue(), Math::max);
            }
        }
        applyTrueLevel(meta, levels);
        return levels;
    }

    private static void applyTrueLevel(ItemMeta meta, Map<Enchantment, Integer> levels) {
        if (TRUE_LEVEL == null || TRUE_KEY == null) {
            return;
        }
        Integer trueLevel = meta.getPersistentDataContainer().get(TRUE_LEVEL, PersistentDataType.INTEGER);
        String storedKey = meta.getPersistentDataContainer().get(TRUE_KEY, PersistentDataType.STRING);
        if (trueLevel == null || trueLevel <= 0 || storedKey == null || storedKey.isBlank()) {
            return;
        }
        for (Enchantment enchantment : levels.keySet()) {
            if (matches(enchantment, storedKey)) {
                levels.merge(enchantment, trueLevel, Math::max);
                return;
            }
        }
        Enchantment resolved = resolve(storedKey);
        if (resolved != null) {
            levels.merge(resolved, trueLevel, Math::max);
        }
    }

    private static Enchantment resolve(String storedKey) {
        NamespacedKey key =
                storedKey.contains(":") ? NamespacedKey.fromString(storedKey) : NamespacedKey.minecraft(storedKey);
        if (key == null) {
            return null;
        }
        return Enchantment.getByKey(key);
    }

    private static boolean matches(Enchantment enchantment, String storedKey) {
        if (enchantment == null || storedKey == null || storedKey.isBlank()) {
            return false;
        }
        String full = enchantment.getKey().toString();
        if (full.equalsIgnoreCase(storedKey)) {
            return true;
        }
        return enchantment.getKey().getKey().equalsIgnoreCase(storedKey);
    }
}
