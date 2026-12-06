package dev.fugu.enchant;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.enchantments.Enchantment;

/**
 * Resolves per-enchant effect soft-caps (high-level headroom) from config. See canvas
 * 「エンチャント × 高レベル挙動」.
 */
public final class EnchantSoftCaps {
    public enum Mode {
        /** Use category / default / enchants map numbers as-is. */
        ABSOLUTE,
        /** softCap = Enchantment#getMaxLevel() (vanilla table max). */
        VANILLA_MAX,
        /** softCap = ceil(vanillaMax × multiplier), then enchants overrides still win. */
        VANILLA_MAX_TIMES
    }

    private static final Set<String> COMBAT =
            Set.of(
                    "sharpness",
                    "smite",
                    "bane_of_arthropods",
                    "impaling",
                    "fire_aspect",
                    "knockback",
                    "looting",
                    "sweeping_edge");
    private static final Set<String> TOOLS =
            Set.of("efficiency", "fortune", "silk_touch", "lure", "luck_of_the_sea");
    private static final Set<String> MOVEMENT =
            Set.of(
                    "aqua_affinity",
                    "depth_strider",
                    "respiration",
                    "frost_walker",
                    "soul_speed",
                    "swift_sneak");
    private static final Set<String> RANGED =
            Set.of(
                    "power",
                    "punch",
                    "flame",
                    "infinity",
                    "piercing",
                    "multishot",
                    "quick_charge",
                    "loyalty",
                    "riptide",
                    "channeling");
    private static final Set<String> MACE = Set.of("density", "breach", "wind_burst");
    private static final Set<String> PROTECTION =
            Set.of(
                    "protection",
                    "fire_protection",
                    "blast_protection",
                    "projectile_protection",
                    "feather_falling",
                    "thorns");

    /**
     * B-131 user-locked defaults. These enchants used to be {@code 0 = unlimited}; a missing, zero,
     * negative or MAX_VALUE setting now resolves to the locked value. Explicit positive values are
     * still honoured.
     */
    private static final Map<String, Integer> LOCKED_DEFAULTS =
            Map.of(
                    "smite", 2048,
                    "bane_of_arthropods", 2048,
                    "impaling", 2048);

    private final Mode mode;
    private final double vanillaMaxMultiplier;
    private final int defaultCap;
    private final int combatCap;
    private final int toolsCap;
    private final int movementCap;
    private final int rangedCap;
    private final int maceCap;
    private final int protectionCap;
    private final Map<String, Integer> byEnchant;

    public EnchantSoftCaps(FileConfiguration config) {
        ConfigurationSection root = config.getConfigurationSection("soft-caps");
        String modeRaw =
                root == null ? "absolute" : root.getString("mode", "absolute");
        this.mode = parseMode(modeRaw);
        this.vanillaMaxMultiplier =
                root == null
                        ? 1.0
                        : Math.max(0.1, root.getDouble("vanilla-max-multiplier", 1.0));
        this.defaultCap = Math.max(1, sectionInt(root, "default", 10));
        this.combatCap = Math.max(1, sectionInt(root, "combat", 32));
        this.toolsCap = Math.max(1, sectionInt(root, "tools", 10));
        this.movementCap = Math.max(1, sectionInt(root, "movement", 10));
        this.rangedCap = Math.max(1, sectionInt(root, "ranged", 10));
        this.maceCap = Math.max(1, sectionInt(root, "mace", 10));
        // Prefer nested soft-caps.protection; fall back to legacy protection-level-soft-cap.
        int legacyProt = Math.max(1, config.getInt("protection-level-soft-cap", 20));
        this.protectionCap = Math.max(1, sectionInt(root, "protection", legacyProt));
        this.byEnchant = new HashMap<>();
        if (root != null) {
            ConfigurationSection enchants = root.getConfigurationSection("enchants");
            if (enchants != null) {
                for (String key : enchants.getKeys(false)) {
                    // 0 or negative = unlimited (no soft-cap) for the remaining keys. The three
                    // B-131 keys are sanitized back to their locked default in resolve().
                    int v = enchants.getInt(key);
                    byEnchant.put(normalize(key), v <= 0 ? Integer.MAX_VALUE : v);
                }
            }
        }
        // Missing entries for the B-131 keys must not fall back to the combat category (32).
        LOCKED_DEFAULTS.forEach(byEnchant::putIfAbsent);
    }

    public int protectionCap() {
        return protectionCap;
    }

    public int defaultCap() {
        return defaultCap;
    }

    public Mode mode() {
        return mode;
    }

    /** Resolve soft-cap by minecraft enchant key (offline-safe; no registry). */
    public int resolveKey(String enchantKey) {
        String key = normalize(enchantKey);
        if (key.isEmpty()) {
            return defaultCap;
        }
        Integer override = byEnchant.get(key);
        if (override != null) {
            return sanitize(key, override);
        }
        return categoryBaseline(key);
    }

    public int resolve(Enchantment enchantment) {
        if (enchantment == null) {
            return defaultCap;
        }
        String key = normalize(enchantment.getKey().getKey());
        Integer override = byEnchant.get(key);
        if (override != null) {
            return sanitize(key, override);
        }
        int baseline = categoryBaseline(key);
        return switch (mode) {
            case ABSOLUTE -> baseline;
            case VANILLA_MAX -> Math.max(1, vanillaMax(enchantment));
            case VANILLA_MAX_TIMES ->
                    Math.max(
                            1,
                            (int) Math.ceil(vanillaMax(enchantment) * vanillaMaxMultiplier));
        };
    }

    public int soft(Enchantment enchantment, int rawLevel) {
        return EnchantHands.soft(rawLevel, resolve(enchantment));
    }

    /** Turn legacy "unlimited" for the B-131 keys into their locked default. */
    private static int sanitize(String key, int value) {
        Integer locked = LOCKED_DEFAULTS.get(key);
        if (locked == null) {
            return value;
        }
        if (value <= 0 || value == Integer.MAX_VALUE) {
            return locked;
        }
        return value;
    }

    private int categoryBaseline(String key) {
        return switch (categoryOf(key)) {
            case COMBAT -> combatCap;
            case TOOLS -> toolsCap;
            case MOVEMENT -> movementCap;
            case RANGED -> rangedCap;
            case MACE -> maceCap;
            case PROTECTION -> protectionCap;
            default -> defaultCap;
        };
    }

    private static int vanillaMax(Enchantment enchantment) {
        try {
            return Math.max(1, enchantment.getMaxLevel());
        } catch (Throwable ignored) {
            return 1;
        }
    }

    private static Mode parseMode(String raw) {
        if (raw == null) {
            return Mode.ABSOLUTE;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT).replace('-', '_')) {
            case "vanilla_max", "vanillamax" -> Mode.VANILLA_MAX;
            case "vanilla_max_times", "vanillamaxtimes", "vanilla_times" -> Mode.VANILLA_MAX_TIMES;
            default -> Mode.ABSOLUTE;
        };
    }

    private static int sectionInt(ConfigurationSection root, String key, int fallback) {
        if (root == null) {
            return fallback;
        }
        return root.getInt(key, fallback);
    }

    private static String normalize(String key) {
        if (key == null) {
            return "";
        }
        String k = key.toLowerCase(Locale.ROOT);
        int slash = k.indexOf(':');
        return slash >= 0 ? k.substring(slash + 1) : k;
    }

    private enum Category {
        COMBAT,
        TOOLS,
        MOVEMENT,
        RANGED,
        MACE,
        PROTECTION,
        OTHER
    }

    private static Category categoryOf(String key) {
        if (COMBAT.contains(key)) {
            return Category.COMBAT;
        }
        if (TOOLS.contains(key)) {
            return Category.TOOLS;
        }
        if (MOVEMENT.contains(key)) {
            return Category.MOVEMENT;
        }
        if (RANGED.contains(key)) {
            return Category.RANGED;
        }
        if (MACE.contains(key)) {
            return Category.MACE;
        }
        if (PROTECTION.contains(key)) {
            return Category.PROTECTION;
        }
        return Category.OTHER;
    }
}
