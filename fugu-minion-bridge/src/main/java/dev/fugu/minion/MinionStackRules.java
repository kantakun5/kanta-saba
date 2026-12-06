package dev.fugu.minion;

import com.artillexstudios.axminions.api.utils.Keys;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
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
    private static final NamespacedKey TRUE_LEVEL = NamespacedKey.fromString("fugu:enchant_true_level");
    private static final NamespacedKey TRUE_KEY = NamespacedKey.fromString("fugu:enchant_true_key");
    /** B-133: canonical gacha prize tag (BYTE 1). */
    private static final NamespacedKey GACHA_PRIZE = NamespacedKey.fromString("fugu:gacha_prize");

    private static final String LEGACY_GACHA_NAME_PREFIX = "ガチャ ";
    private static final String LEGACY_GACHA_LORE_MARKER = "（相性不問）";
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    private MinionStackRules() {}

    static boolean skip(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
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
        if (isGachaPrize(meta)) {
            return true;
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
        if (pdc.has(Keys.MINION_TYPE, PersistentDataType.STRING)) {
            return true;
        }
        return filledContainer(meta);
    }

    /** B-133: gacha prizes (tagged or legacy layout) must stay out of minion auto-sell. */
    static boolean isGachaPrize(ItemMeta meta) {
        if (meta == null) {
            return false;
        }
        boolean hasTag = false;
        if (GACHA_PRIZE != null) {
            Byte tag = meta.getPersistentDataContainer().get(GACHA_PRIZE, PersistentDataType.BYTE);
            hasTag = tag != null && tag == (byte) 1;
        }
        String plainName =
                meta.hasDisplayName() && meta.displayName() != null
                        ? PLAIN.serialize(meta.displayName())
                        : null;
        List<String> plainLore = new ArrayList<>();
        List<Component> lore = meta.hasLore() ? meta.lore() : null;
        if (lore != null) {
            for (Component line : lore) {
                if (line != null) {
                    plainLore.add(PLAIN.serialize(line));
                }
            }
        }
        return isGachaPrize(hasTag, plainName, plainLore);
    }

    /** Pure decision helper kept separate so the rules stay unit-testable without a server. */
    static boolean isGachaPrize(boolean hasTag, String plainDisplayName, List<String> plainLore) {
        if (hasTag) {
            return true;
        }
        if (plainDisplayName == null || !plainDisplayName.startsWith(LEGACY_GACHA_NAME_PREFIX)) {
            return false;
        }
        if (plainLore == null) {
            return false;
        }
        for (String line : plainLore) {
            if (line != null && line.contains(LEGACY_GACHA_LORE_MARKER)) {
                return true;
            }
        }
        return false;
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
        if (meta == null) {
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
