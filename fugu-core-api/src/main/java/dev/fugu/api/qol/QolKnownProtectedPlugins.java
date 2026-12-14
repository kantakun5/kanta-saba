package dev.fugu.api.qol;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Fixed known-plugin sets for the QoL fail-closed guards (B-243a section 1.5/1.6).
 *
 * <p>All names are stored {@code Locale.ROOT} lower-case normalized, matching
 * {@link DeployedPluginInventory#deployedNames()}:
 *
 * <ul>
 *   <li>{@link #EXISTING_PROVIDERS} (12): {@code FuguEnchantBridge}, {@code FuguPotions},
 *       {@code FuguSignShop}, {@code FuguMarket}, {@code FuguGacha}, {@code FuguCombat},
 *       {@code FuguRaid}, {@code FuguFishing}, {@code FuguJukebox}, {@code FuguLounge},
 *       {@code FuguCooking}, {@code FuguRpg}
 *   <li>{@link #PROTECTED_BLOCK_OWNERS} (13): the 12 providers plus {@code FuguQoL}
 *   <li>{@link #PLAYER_ACTION_GUARD_OWNERS} (8): {@code FuguEnchantBridge}, {@code FuguPotions},
 *       {@code FuguCombat}, {@code FuguRaid}, {@code FuguFishing}, {@code FuguLounge},
 *       {@code FuguCooking}, {@code FuguRpg}
 *   <li>{@link #ENCHANT_DURABILITY_OWNERS} (1): {@code FuguEnchantBridge}
 *   <li>{@link #UNINTEGRATED_FAIL_CLOSED_PLUGINS} (8): {@code FuguBlocks}, {@code FuguLife},
 *       {@code FuguTv}, {@code FuguHousing}, {@code FuguFoundation}, {@code WorldGuard},
 *       {@code WorldEdit}, {@code FastAsyncWorldEdit}
 *   <li>{@link #KNOWN_PROTECTED_PLUGINS} (21): 12 providers + {@code FuguQoL} + the 8
 *       unintegrated plugins
 * </ul>
 */
public final class QolKnownProtectedPlugins {

    /**
     * Sorted, unmodifiable set with deterministic iteration order.
     *
     * <p>All {@code Set} constants in this class are built through this helper, so iteration order
     * is always alphabetical regardless of declaration order.
     */
    private static Set<String> sortedUnmodifiable(String... values) {
        return Collections.unmodifiableSet(
                new LinkedHashSet<>(Arrays.stream(values).sorted().toList()));
    }

    /** Existing 12 providers (the {@code ProtectedBlockQuerySpi} owners before {@code FuguQoL}). */
    public static final Set<String> EXISTING_PROVIDERS =
            sortedUnmodifiable(
                    "fugucombat",
                    "fugucooking",
                    "fuguenchantbridge",
                    "fugufishing",
                    "fugugacha",
                    "fugujukebox",
                    "fugulounge",
                    "fugumarket",
                    "fugupotions",
                    "fuguraid",
                    "fugurpg",
                    "fugusignshop");

    /** 13 protected-block owners: the existing 12 providers plus {@code FuguQoL}. */
    public static final Set<String> PROTECTED_BLOCK_OWNERS =
            sortedUnmodifiable(
                    "fugucombat",
                    "fugucooking",
                    "fuguenchantbridge",
                    "fugufishing",
                    "fugugacha",
                    "fugujukebox",
                    "fugulounge",
                    "fugumarket",
                    "fugupotions",
                    "fuguqol",
                    "fuguraid",
                    "fugurpg",
                    "fugusignshop");

    /** 8 player-action-guard owners. */
    public static final Set<String> PLAYER_ACTION_GUARD_OWNERS =
            sortedUnmodifiable(
                    "fugucombat",
                    "fugucooking",
                    "fuguenchantbridge",
                    "fugufishing",
                    "fugulounge",
                    "fugupotions",
                    "fuguraid",
                    "fugurpg");

    /** 1 enchant-durability owner. */
    public static final Set<String> ENCHANT_DURABILITY_OWNERS =
            sortedUnmodifiable("fuguenchantbridge");

    /** 8 unintegrated plugins that always fail closed when deployed or loaded. */
    public static final Set<String> UNINTEGRATED_FAIL_CLOSED_PLUGINS =
            sortedUnmodifiable(
                    "fastasyncworldedit",
                    "fugublocks",
                    "fugufoundation",
                    "fuguhousing",
                    "fugulife",
                    "fugutv",
                    "worldedit",
                    "worldguard");

    /** All 21 known protected plugins (12 providers + {@code FuguQoL} + 8 unintegrated). */
    public static final Set<String> KNOWN_PROTECTED_PLUGINS =
            sortedUnmodifiable(
                    "fastasyncworldedit",
                    "fugublocks",
                    "fugucombat",
                    "fugucooking",
                    "fuguenchantbridge",
                    "fugufishing",
                    "fugufoundation",
                    "fugugacha",
                    "fuguhousing",
                    "fugujukebox",
                    "fugulife",
                    "fugulounge",
                    "fugumarket",
                    "fugupotions",
                    "fuguqol",
                    "fuguraid",
                    "fugurpg",
                    "fugusignshop",
                    "fugutv",
                    "worldedit",
                    "worldguard");

    /** Alias of {@link #KNOWN_PROTECTED_PLUGINS}. */
    public static final Set<String> ALL_KNOWN_PROTECTED_PLUGINS = KNOWN_PROTECTED_PLUGINS;

    private QolKnownProtectedPlugins() {}

    /** {@code Locale.ROOT} lower-case normalization; {@code null} becomes {@code ""}. */
    public static String normalize(String pluginName) {
        return pluginName == null ? "" : pluginName.strip().toLowerCase(Locale.ROOT);
    }

    public static boolean contains(Set<String> plugins, String pluginName) {
        return plugins != null && plugins.contains(normalize(pluginName));
    }

    public static boolean isKnownProtectedPlugin(String pluginName) {
        return KNOWN_PROTECTED_PLUGINS.contains(normalize(pluginName));
    }

    public static boolean isProtectedBlockOwner(String pluginName) {
        return PROTECTED_BLOCK_OWNERS.contains(normalize(pluginName));
    }

    public static boolean isPlayerActionGuardOwner(String pluginName) {
        return PLAYER_ACTION_GUARD_OWNERS.contains(normalize(pluginName));
    }

    public static boolean isEnchantDurabilityOwner(String pluginName) {
        return ENCHANT_DURABILITY_OWNERS.contains(normalize(pluginName));
    }

    public static boolean isUnintegratedFailClosedPlugin(String pluginName) {
        return UNINTEGRATED_FAIL_CLOSED_PLUGINS.contains(normalize(pluginName));
    }
}
