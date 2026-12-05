package dev.fugu.enchant;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Vanilla/Paper clamps {@code ItemMeta#addEnchant} to 255. Gacha stores the real rolled level in
 * PDC ({@code fugu:enchant_true_*}); Bridge effects and lore read that first.
 *
 * <p>B-109c writes one key per enchantment so multiple enchants can keep true levels above 255.
 * The old single {@code fugu:enchant_true_level}/{@code true_key} pair is still read.
 */
public final class EnchantTrueLevels {
    public static final NamespacedKey TRUE_LEVEL =
            NamespacedKey.fromString("fugu:enchant_true_level");
    public static final NamespacedKey TRUE_KEY = NamespacedKey.fromString("fugu:enchant_true_key");
    public static final NamespacedKey GACHA_PRIZE_KEY =
            NamespacedKey.fromString("fugu:gacha_prize");
    public static final int VANILLA_STORE_CAP = 255;
    private static final String TRUE_PREFIX = "enchant_true_";

    private EnchantTrueLevels() {}

    public static void write(ItemMeta meta, Enchantment enchantment, int trueLevel) {
        if (meta == null || enchantment == null || TRUE_LEVEL == null || TRUE_KEY == null) {
            return;
        }
        int level = Math.max(1, trueLevel);
        NamespacedKey key = keyFor(enchantment);
        if (key != null) {
            meta.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, level);
        }
        // Legacy single pair: old items keep working, and a single-enchant item still has the
        // human-readable pair that older builds wrote.
        meta.getPersistentDataContainer().set(TRUE_LEVEL, PersistentDataType.INTEGER, level);
        meta.getPersistentDataContainer()
                .set(TRUE_KEY, PersistentDataType.STRING, enchantment.getKey().toString());
    }

    public static boolean hasGachaPrize(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        return hasGachaPrize(stack.getItemMeta());
    }

    public static boolean hasGachaPrize(ItemMeta meta) {
        return meta != null && hasGachaPrize(meta.getPersistentDataContainer());
    }

    static boolean hasGachaPrize(PersistentDataContainer pdc) {
        if (pdc == null || GACHA_PRIZE_KEY == null) {
            return false;
        }
        return pdc.has(GACHA_PRIZE_KEY, PersistentDataType.BYTE)
                || pdc.getKeys().contains(GACHA_PRIZE_KEY);
    }

    public static boolean markGachaPrize(ItemMeta meta) {
        return meta != null && markGachaPrize(meta.getPersistentDataContainer());
    }

    static boolean markGachaPrize(PersistentDataContainer pdc) {
        if (pdc == null || GACHA_PRIZE_KEY == null) {
            return false;
        }
        Byte current = pdc.get(GACHA_PRIZE_KEY, PersistentDataType.BYTE);
        if (current != null && current == (byte) 1) {
            return false;
        }
        pdc.set(GACHA_PRIZE_KEY, PersistentDataType.BYTE, (byte) 1);
        return true;
    }

    static boolean propagateGachaPrize(
            Iterable<PersistentDataContainer> sources, PersistentDataContainer target) {
        if (sources == null || target == null) {
            return false;
        }
        boolean any = false;
        for (PersistentDataContainer source : sources) {
            if (hasGachaPrize(source)) {
                any = true;
                break;
            }
        }
        return any && markGachaPrize(target);
    }

    static boolean propagateGachaPrizeFromInputs(
            PersistentDataContainer first,
            PersistentDataContainer second,
            PersistentDataContainer result) {
        if (result == null) {
            return false;
        }
        if (hasGachaPrize(first) || hasGachaPrize(second)) {
            return markGachaPrize(result);
        }
        return false;
    }

    public static int level(ItemStack stack, Enchantment enchantment) {
        if (stack == null || enchantment == null || !stack.hasItemMeta()) {
            return 0;
        }
        ItemMeta meta = stack.getItemMeta(); 
        if (meta == null || TRUE_LEVEL == null || TRUE_KEY == null) {
            return 0;
        }
        NamespacedKey key = keyFor(enchantment);
        if (key != null) {
            Integer perEnchant = meta.getPersistentDataContainer().get(key, PersistentDataType.INTEGER);
            if (perEnchant != null && perEnchant > 0) {
                return perEnchant;
            }
        }
        String legacyKey = meta.getPersistentDataContainer().get(TRUE_KEY, PersistentDataType.STRING);
        Integer trueLevel =
                meta.getPersistentDataContainer().get(TRUE_LEVEL, PersistentDataType.INTEGER);
        if (legacyKey == null || trueLevel == null || trueLevel <= 0) {
            return 0;
        }
        if (!matches(enchantment, legacyKey)) {
            return 0;
        }
        return trueLevel;
    }

    /**
     * Removes stale {@code fugu:enchant_true_*} PDC entries after disenchanting (e.g. grindstone).
     * Any enchantments still present on {@code meta} (such as curses) keep their corresponding
     * {@code fugu:enchant_true_<enchant>} key; all other {@code fugu:enchant_true_*} keys and the
     * legacy single-pair keys are removed.
     *
     * @return true if the PDC was modified
     */
    public static boolean pruneRemovedEnchants(ItemMeta meta) {
        if (meta == null) {
            return false;
        }
        Set<String> remainingFullKeys = new LinkedHashSet<>();
        for (Enchantment enchantment : meta.getEnchants().keySet()) {
            remainingFullKeys.add(enchantment.getKey().toString());
        }
        if (meta instanceof EnchantmentStorageMeta storage) {
            for (Enchantment enchantment : storage.getStoredEnchants().keySet()) {
                remainingFullKeys.add(enchantment.getKey().toString());
            }
        }
        return prunePersistentData(meta.getPersistentDataContainer(), remainingFullKeys);
    }

    static boolean prunePersistentData(PersistentDataContainer pdc, Set<String> remainingFullKeys) {
        if (pdc == null) {
            return false;
        }
        Set<String> keepKeyNames = new LinkedHashSet<>();
        if (remainingFullKeys != null) {
            for (String fullKey : remainingFullKeys) {
                String perKeyName = perEnchantKeyName(fullKey);
                if (perKeyName != null) {
                    keepKeyNames.add(perKeyName);
                }
            }
        }
        boolean changed = false;
        if (TRUE_KEY != null && TRUE_LEVEL != null) {
            String legacyKey = pdc.get(TRUE_KEY, PersistentDataType.STRING);
            Integer legacyLevel = pdc.get(TRUE_LEVEL, PersistentDataType.INTEGER);
            if (legacyKey != null
                    && legacyLevel != null
                    && legacyLevel > 0
                    && matchesAny(legacyKey, remainingFullKeys)) {
                String promotedName = perEnchantKeyName(legacyKey);
                if (promotedName != null) {
                    NamespacedKey promotedKey = NamespacedKey.fromString("fugu:" + promotedName);
                    if (promotedKey != null) {
                        Integer existing = pdc.get(promotedKey, PersistentDataType.INTEGER);
                        if (existing == null || existing < legacyLevel) {
                            pdc.set(promotedKey, PersistentDataType.INTEGER, legacyLevel);
                            changed = true;
                        }
                    }
                }
            }
        }
        for (NamespacedKey key : Set.copyOf(pdc.getKeys())) {
            if (!"fugu".equals(key.getNamespace())) {
                continue;
            }
            String name = key.getKey();
            if (!name.startsWith(TRUE_PREFIX)) {
                continue;
            }
            if ("enchant_true_level".equals(name) || "enchant_true_key".equals(name)) {
                pdc.remove(key);
                changed = true;
                continue;
            }
            if (!keepKeyNames.contains(name)) {
                pdc.remove(key);
                changed = true;
            }
        }
        return changed;
    }

    private static boolean matchesAny(String storedKey, Set<String> remainingFullKeys) {
        if (storedKey == null || storedKey.isBlank() || remainingFullKeys == null) {
            return false;
        }
        for (String full : remainingFullKeys) {
            if (full.equalsIgnoreCase(storedKey)) {
                return true;
            }
            int colon = full.indexOf(':');
            String bare = colon >= 0 ? full.substring(colon + 1) : full;
            if (bare.equalsIgnoreCase(storedKey)) {
                return true;
            }
        }
        return false;
    }

    static NamespacedKey keyFor(Enchantment enchantment) {
        if (enchantment == null || enchantment.getKey() == null) {
            return null;
        }
        String name = perEnchantKeyName(enchantment.getKey().getKey());
        return name == null ? null : NamespacedKey.fromString("fugu:" + name);
    }

    static String perEnchantKeyName(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return null;
        }
        int colon = rawKey.indexOf(':');
        String bare = colon >= 0 ? rawKey.substring(colon + 1) : rawKey;
        String name = bare.toLowerCase(Locale.ROOT);
        if (name.isEmpty()) {
            return null;
        }
        StringBuilder safe = new StringBuilder(TRUE_PREFIX);
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            safe.append(Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '-' ? c : '_');
        }
        return safe.toString();
    }

    public static boolean matches(Enchantment enchantment, String storedKey) {
        if (enchantment == null || storedKey == null || storedKey.isBlank()) {
            return false;
        }
        String full = enchantment.getKey().toString();
        if (full.equalsIgnoreCase(storedKey)) {
            return true;
        }
        return enchantment.getKey().getKey().equalsIgnoreCase(storedKey);
    }

    public static int clampForVanillaStore(int trueLevel) {
        return Math.max(1, Math.min(VANILLA_STORE_CAP, trueLevel));
    }
}
