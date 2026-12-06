package dev.fugu.contracts.enchant;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java contract defining PDC keys, lore insertion tags, level resolution, and Japanese
 * display names shared across FuguEnchantBridge and sibling Fugu plugins.
 */
public final class EnchantBridgeContract {
    public static final String PDC_NAMESPACE = "fugu";
    public static final String BRIDGE_NAMESPACE = "fuguenchantbridge";
    public static final String CRAFTING_NAMESPACE = "fugucrafting";
    public static final String BAGS_NAMESPACE = "fugubags";
    public static final String COMBAT_NAMESPACE = "fugucombat";

    public static final String TRUE_ENCHANT_PREFIX = "enchant_true_";
    public static final String LEGACY_TRUE_LEVEL_KEY = "enchant_true_level";
    public static final String LEGACY_TRUE_KEY_KEY = "enchant_true_key";
    public static final String CONSUMED_PREFIX = "consumed_";
    public static final String CONSUMED_KEYS_KEY = "consumed_enchant_keys";
    public static final String GACHA_PRIZE_KEY = "gacha_prize";
    public static final String STAT_LORE_SIG_KEY = "stat_lore_sig";
    public static final String BAG_INSTANCE_KEY = "bag_instance";
    public static final String BAG_RARITY_KEY = "bag_rarity";
    public static final String BAG_GENERATION_KEY = "bag_generation";
    public static final String BINDING_DEATHS_LEFT_KEY = "binding_deaths_left";
    public static final String INFINITY_USES_USED_KEY = "infinity_uses_used";
    public static final String UNBREAKING_BASE_MAX_KEY = "unbreaking_base_max";
    public static final String BRIDGE_DROP_SNAPSHOT_KEY = "bridge_drop_snapshot";
    public static final String TRADER_BOUGHT_KEY = "trader_bought";

    public static final String BINDING_CURSE_KEY = "binding_curse";
    public static final String VANISHING_CURSE_KEY = "vanishing_curse";

    public static final String LORE_INSERTION_BRIDGE = "fuguenchantbridge/stat_lore";
    public static final String LORE_INSERTION_AFFIX = "fugucrafting/affix";
    public static final String LORE_INSERTION_BAG = "fugubags/bag_lore";
    public static final String LORE_INSERTION_PET_GEAR = "fuguplayerux/pet_gear";
    public static final String LORE_INSERTION_TRADE = "fugutrade/partner_view";
    public static final String LORE_INSERTION_COMBAT_SKILL = "fugucombat/skill_item";
    public static final String LORE_INSERTION_COMBAT_DUMMY = "fugucombat/training_dummy";

    public static final String LEGACY_BRIDGE_HEADER_FULL = "✦ 実効";
    public static final String LEGACY_BRIDGE_HEADER_COMPACT = "✦ エンチャント";
    public static final String LEGACY_BRIDGE_FOOTER = "※ 攻撃・ツールはメイン+オフ合算 / 防御は防具+手合算";

    private static final String MINECRAFT_PREFIX = "minecraft:";

    private static final Set<String> PROTECTED_FUGU_KEYS =
            Set.of(
                    GACHA_PRIZE_KEY,
                    LEGACY_TRUE_LEVEL_KEY,
                    LEGACY_TRUE_KEY_KEY,
                    BAG_INSTANCE_KEY,
                    BAG_RARITY_KEY,
                    BAG_GENERATION_KEY,
                    BRIDGE_DROP_SNAPSHOT_KEY,
                    TRADER_BOUGHT_KEY);

    private static final Set<String> PROTECTED_BRIDGE_KEYS =
            Set.of(
                    BINDING_DEATHS_LEFT_KEY,
                    INFINITY_USES_USED_KEY,
                    UNBREAKING_BASE_MAX_KEY);

    private static final Map<String, String> DISPLAY_NAMES_JA =
            Map.ofEntries(
                    Map.entry("protection", "防護"),
                    Map.entry("fire_protection", "火炎耐性"),
                    Map.entry("blast_protection", "爆発耐性"),
                    Map.entry("projectile_protection", "飛び道具耐性"),
                    Map.entry("feather_falling", "落下耐性"),
                    Map.entry("thorns", "棘の鎧"),
                    Map.entry("sharpness", "ダメージ増加"),
                    Map.entry("smite", "アンデッド特効"),
                    Map.entry("bane_of_arthropods", "虫特効"),
                    Map.entry("impaling", "水生特効"),
                    Map.entry("fire_aspect", "火属性"),
                    Map.entry("knockback", "ノックバック"),
                    Map.entry("looting", "ドロップ増加"),
                    Map.entry("sweeping_edge", "範囲ダメージ"),
                    Map.entry("density", "密度"),
                    Map.entry("breach", "防具貫通"),
                    Map.entry("wind_burst", "ウィンドバースト"),
                    Map.entry("lunge", "突進"),
                    Map.entry("power", "パワー"),
                    Map.entry("punch", "パンチ"),
                    Map.entry("flame", "フレイム"),
                    Map.entry("luck_of_the_sea", "宝釣り"),
                    Map.entry("lure", "入れ食い"),
                    Map.entry("efficiency", "効率強化"),
                    Map.entry("fortune", "幸運"),
                    Map.entry("silk_touch", "シルクタッチ"),
                    Map.entry("aqua_affinity", "水中採掘"),
                    Map.entry("depth_strider", "水中歩行"),
                    Map.entry("respiration", "水中呼吸"),
                    Map.entry("frost_walker", "氷渡り"),
                    Map.entry("soul_speed", "ソウルスピード"),
                    Map.entry("swift_sneak", "スニーク速度"),
                    Map.entry("infinity", "無限"),
                    Map.entry("piercing", "貫通"),
                    Map.entry("multishot", "拡散"),
                    Map.entry("quick_charge", "高速装填"),
                    Map.entry("loyalty", "忠誠"),
                    Map.entry("channeling", "召雷"),
                    Map.entry("riptide", "激流"),
                    Map.entry("unbreaking", "耐久力"),
                    Map.entry("mending", "修繕"),
                    Map.entry("binding_curse", "束縛の呪い"),
                    Map.entry("vanishing_curse", "消滅の呪い"));

    private EnchantBridgeContract() {}

    /** Normalizes an enchantment key by trimming, lowercasing, and stripping {@code minecraft:}. */
    public static String normalizeEnchantKey(String raw) {
        if (raw == null) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (norm.startsWith(MINECRAFT_PREFIX)) {
            norm = norm.substring(MINECRAFT_PREFIX.length()).trim();
        }
        return norm.isEmpty() ? null : norm;
    }

    /** Returns the per-enchantment {@code fugu:enchant_true_<key>} PDC key name, or null if invalid. */
    public static String trueEnchantPdcKey(String enchantKey) {
        String norm = normalizeEnchantKey(enchantKey);
        return norm == null ? null : TRUE_ENCHANT_PREFIX + norm;
    }

    /**
     * Extracts the normalized enchantment key from a per-enchantment true-level PDC key, ignoring
     * legacy single-pair keys ({@link #LEGACY_TRUE_LEVEL_KEY} and {@link #LEGACY_TRUE_KEY_KEY}).
     */
    public static String extractEnchantKeyFromTruePdc(String pdcKey) {
        if (pdcKey == null) {
            return null;
        }
        String lower = pdcKey.trim().toLowerCase(Locale.ROOT);
        if (!lower.startsWith(TRUE_ENCHANT_PREFIX)
                || LEGACY_TRUE_LEVEL_KEY.equals(lower)
                || LEGACY_TRUE_KEY_KEY.equals(lower)) {
            return null;
        }
        return normalizeEnchantKey(lower.substring(TRUE_ENCHANT_PREFIX.length()));
    }

    /** Returns true if {@code namespace:key} must be preserved across crafting/bridge rewrites. */
    public static boolean isProtectedPdcKey(String namespace, String key) {
        if (namespace == null || key == null || key.isBlank()) {
            return false;
        }
        if (BAGS_NAMESPACE.equalsIgnoreCase(namespace)
                || CRAFTING_NAMESPACE.equalsIgnoreCase(namespace)
                || COMBAT_NAMESPACE.equalsIgnoreCase(namespace)) {
            return true;
        }
        String lowerKey = key.toLowerCase(Locale.ROOT);
        if (BRIDGE_NAMESPACE.equalsIgnoreCase(namespace)) {
            return PROTECTED_BRIDGE_KEYS.contains(lowerKey);
        }
        if (!PDC_NAMESPACE.equalsIgnoreCase(namespace)) {
            return false;
        }
        return lowerKey.startsWith(TRUE_ENCHANT_PREFIX) || PROTECTED_FUGU_KEYS.contains(lowerKey);
    }

    /**
     * Merges vanilla/stored enchants with per-enchant true PDC levels and the legacy single-pair
     * override using {@link Math#max} so higher base levels are never downgraded.
     */
    public static Map<String, Integer> resolveEffectiveEnchants(
            Map<String, Integer> baseEnchants,
            Map<String, Integer> perEnchantTrueLevels,
            String legacyTrueKey,
            Integer legacyTrueLevel) {
        LinkedHashMap<String, Integer> resolved = new LinkedHashMap<>();
        mergeValidEnchants(resolved, baseEnchants);
        mergeValidEnchants(resolved, perEnchantTrueLevels);
        if (legacyTrueLevel != null && legacyTrueLevel > 0) {
            String normLegacy = normalizeEnchantKey(legacyTrueKey);
            if (normLegacy != null) {
                resolved.merge(normLegacy, legacyTrueLevel, Math::max);
            }
        }
        return resolved;
    }

    private static void mergeValidEnchants(
            Map<String, Integer> target, Map<String, Integer> source) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = normalizeEnchantKey(entry.getKey());
            Integer value = entry.getValue();
            if (key != null && value != null && value > 0) {
                target.merge(key, value, Math::max);
            }
        }
    }

    /** Resolves the effective level for a single enchantment key without downgrading {@code baseLevel}. */
    public static int resolveLevel(
            String enchantKey,
            int baseLevel,
            Integer perEnchantTrue,
            String legacyTrueKey,
            Integer legacyTrueLevel) {
        String norm = normalizeEnchantKey(enchantKey);
        if (norm == null) {
            return 0;
        }
        int best = Math.max(0, baseLevel);
        if (perEnchantTrue != null && perEnchantTrue > 0) {
            best = Math.max(best, perEnchantTrue);
        }
        if (legacyTrueLevel != null
                && legacyTrueLevel > 0
                && norm.equals(normalizeEnchantKey(legacyTrueKey))) {
            best = Math.max(best, legacyTrueLevel);
        }
        return best;
    }

    /** Returns true when {@code resolvedEnchants} maps the normalized {@code curseKey} to > 0. */
    public static boolean hasCurse(Map<String, Integer> resolvedEnchants, String curseKey) {
        if (resolvedEnchants == null || resolvedEnchants.isEmpty()) {
            return false;
        }
        String norm = normalizeEnchantKey(curseKey);
        if (norm == null) {
            return false;
        }
        Integer direct = resolvedEnchants.get(norm);
        if (direct != null && direct > 0) {
            return true;
        }
        for (Map.Entry<String, Integer> entry : resolvedEnchants.entrySet()) {
            Integer value = entry.getValue();
            if (value != null && value > 0 && norm.equals(normalizeEnchantKey(entry.getKey()))) {
                return true;
            }
        }
        return false;
    }

    /** Returns true when {@code enchantKey} normalizes to binding or vanishing curse. */
    public static boolean isCurseKey(String enchantKey) {
        String norm = normalizeEnchantKey(enchantKey);
        return BINDING_CURSE_KEY.equals(norm) || VANISHING_CURSE_KEY.equals(norm);
    }

    /**
     * Returns a {@link LinkedHashMap} of all entries from {@code resolved} with a valid
     * normalized non-curse key and positive level.
     */
    public static Map<String, Integer> nonCurseEnchants(Map<String, Integer> resolved) {
        LinkedHashMap<String, Integer> filtered = new LinkedHashMap<>();
        if (resolved == null || resolved.isEmpty()) {
            return filtered;
        }
        for (Map.Entry<String, Integer> entry : resolved.entrySet()) {
            String key = normalizeEnchantKey(entry.getKey());
            Integer value = entry.getValue();
            if (key != null && !isCurseKey(key) && value != null && value > 0) {
                filtered.merge(key, value, Math::max);
            }
        }
        return filtered;
    }

    public static boolean isBridgeLoreInsertion(String insertion) {
        return LORE_INSERTION_BRIDGE.equals(insertion);
    }

    public static boolean isAffixLoreInsertion(String insertion) {
        return LORE_INSERTION_AFFIX.equals(insertion);
    }

    public static boolean isBagLoreInsertion(String insertion) {
        return LORE_INSERTION_BAG.equals(insertion);
    }

    public static boolean isCombatLoreInsertion(String insertion) {
        return LORE_INSERTION_COMBAT_SKILL.equals(insertion)
                || LORE_INSERTION_COMBAT_DUMMY.equals(insertion);
    }

    public static boolean isLegacyBridgeHeader(String plainText) {
        return plainText != null
                && (plainText.contains(LEGACY_BRIDGE_HEADER_FULL)
                        || plainText.contains(LEGACY_BRIDGE_HEADER_COMPACT));
    }

    public static boolean isLegacyBridgeFooter(String plainText) {
        return plainText != null && plainText.contains(LEGACY_BRIDGE_FOOTER);
    }

    /** Returns the Japanese display name for Paper 26.2 enchantments, or {@code norm.replace('_', ' ')}. */
    public static String formatDisplayNameJa(String enchantKey) {
        String norm = normalizeEnchantKey(enchantKey);
        if (norm == null) {
            return "";
        }
        String known = DISPLAY_NAMES_JA.get(norm);
        return known != null ? known : norm.replace('_', ' ');
    }
}
