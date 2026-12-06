package dev.fugu.enchant;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Enchantments carried by food/potions. Eating or drinking stores the item's enchants on the
 * player (PDC, so it survives logout/restart); every live effect calculation adds them through
 * {@link EnchantHands}. Death clears everything.
 *
 * <p>Curses are stored on the item only and never become player effects.
 */
public final class ConsumedEnchantStore {
    private static final String LIST_KEY = "consumed_enchant_keys";
    private static final Map<UUID, Map<Enchantment, Integer>> CACHE = new ConcurrentHashMap<>();

    private ConsumedEnchantStore() {}

    /** Adds every non-curse enchant on the consumed stack, adding levels of the same enchant. */
    public static void addAll(Player player, ItemStack stack) {
        if (player == null || stack == null) {
            return;
        }
        for (Map.Entry<Enchantment, Integer> entry : EnchantStatLore.enchantsOf(stack).entrySet()) {
            Enchantment enchantment = entry.getKey();
            int level = entry.getValue() == null ? 0 : entry.getValue();
            if (enchantment == null || enchantment.isCursed() || level <= 0) {
                continue;
            }
            add(player, enchantment, level);
        }
    }

    public static void add(Player player, Enchantment enchantment, int amount) {
        if (player == null || enchantment == null || amount <= 0 || enchantment.isCursed()) {
            return;
        }
        NamespacedKey levelKey = levelKey(enchantment);
        if (levelKey == null) {
            return;
        }
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        int current = pdc.getOrDefault(levelKey, PersistentDataType.INTEGER, 0);
        long next = Math.min(Integer.MAX_VALUE, (long) current + amount);
        pdc.set(levelKey, PersistentDataType.INTEGER, (int) next);
        rememberKey(player, enchantment);
        Map<Enchantment, Integer> cached = CACHE.get(player.getUniqueId());
        if (cached != null) {
            cached.put(enchantment, (int) next);
        }
    }

    public static int level(Player player, Enchantment enchantment) {
        if (player == null || enchantment == null) {
            return 0;
        }
        Map<Enchantment, Integer> levels =
                CACHE.computeIfAbsent(player.getUniqueId(), ignored -> read(player));
        Integer level = levels.get(enchantment);
        return level == null ? 0 : Math.max(0, level);
    }

    /** Drops every consumed enchant (death) and reports how many enchant types were removed. */
    public static int clearReturningCount(Player player) {
        if (player == null) {
            return 0;
        }
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        NamespacedKey listKey = listKey();
        String raw = pdc.get(listKey, PersistentDataType.STRING);
        int cleared = 0;
        if (raw != null && !raw.isBlank()) {
            Set<String> seen = new LinkedHashSet<>();
            for (String key : raw.split(",")) {
                String trimmed = key == null ? "" : key.trim();
                if (trimmed.isEmpty() || !seen.add(trimmed)) {
                    continue;
                }
                Enchantment enchantment = enchantment(trimmed);
                NamespacedKey levelKey = levelKey(enchantment);
                if (levelKey != null) {
                    Integer level = pdc.get(levelKey, PersistentDataType.INTEGER);
                    if (level != null && level > 0) {
                        cleared++;
                    }
                    pdc.remove(levelKey);
                }
            }
        }
        pdc.remove(listKey);
        Map<Enchantment, Integer> cached = CACHE.remove(player.getUniqueId());
        int cachedPositive = 0;
        if (cached != null) {
            for (Integer level : cached.values()) {
                if (level != null && level > 0) {
                    cachedPositive++;
                }
            }
        }
        return Math.max(cleared, cachedPositive);
    }

    /** Drops every consumed enchant (death). */
    public static void clear(Player player) {
        clearReturningCount(player);
    }

    /** Loads the player into the cache (join / plugin enable). */
    public static void warm(Player player) {
        if (player != null) {
            CACHE.put(player.getUniqueId(), read(player));
        }
    }

    public static void unload(Player player) {
        if (player != null) {
            CACHE.remove(player.getUniqueId());
        }
    }

    private static Map<Enchantment, Integer> read(Player player) {
        Map<Enchantment, Integer> out = new LinkedHashMap<>();
        if (player == null) {
            return out;
        }
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        String raw = pdc.get(listKey(), PersistentDataType.STRING);
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String key : raw.split(",")) {
            Enchantment enchantment = enchantment(key);
            NamespacedKey levelKey = levelKey(enchantment);
            if (levelKey == null) {
                continue;
            }
            Integer level = pdc.get(levelKey, PersistentDataType.INTEGER);
            if (level != null && level > 0) {
                out.put(enchantment, level);
            }
        }
        return out;
    }

    private static void rememberKey(Player player, Enchantment enchantment) {
        String key = canonical(enchantment);
        if (key.isEmpty()) {
            return;
        }
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        NamespacedKey listKey = listKey();
        String raw = pdc.get(listKey, PersistentDataType.STRING);
        Set<String> keys = new LinkedHashSet<>();
        if (raw != null && !raw.isBlank()) {
            for (String part : raw.split(",")) {
                if (!part.isBlank()) {
                    keys.add(part.trim());
                }
            }
        }
        if (keys.add(key)) {
            pdc.set(listKey, PersistentDataType.STRING, String.join(",", keys));
        }
    }

    private static Enchantment enchantment(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        NamespacedKey namespaced = NamespacedKey.fromString(key.trim());
        return namespaced == null ? null : Registry.ENCHANTMENT.get(namespaced);
    }

    private static String canonical(Enchantment enchantment) {
        return enchantment == null || enchantment.getKey() == null
                ? ""
                : enchantment.getKey().toString().toLowerCase(Locale.ROOT);
    }

    private static NamespacedKey levelKey(Enchantment enchantment) {
        if (enchantment == null || enchantment.getKey() == null) {
            return null;
        }
        String name = enchantment.getKey().getKey().toLowerCase(Locale.ROOT);
        StringBuilder safe = new StringBuilder("consumed_");
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            safe.append(Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '-' ? c : '_');
        }
        return new NamespacedKey("fugu", safe.toString());
    }

    private static NamespacedKey listKey() {
        return new NamespacedKey("fugu", LIST_KEY);
    }
}
