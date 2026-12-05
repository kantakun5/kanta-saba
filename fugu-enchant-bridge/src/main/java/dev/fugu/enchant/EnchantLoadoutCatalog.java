package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;

/**
 * Combined equipped-enchant catalog for the Companion inventory panel. One line per enchant:
 * protection is summed cut, Luck of the Sea is extras + absolute gacha %.
 */
public final class EnchantLoadoutCatalog {
    private EnchantLoadoutCatalog() {}

    public record Row(String group, String label, String levelText, String effect) {}

    private enum Mode {
        GEAR_SUM,
        HANDS_SUM,
        HANDS_MAX
    }

    private record Spec(String key, String group, String label, Mode mode) {}

    private static final List<Spec> SPECS =
            List.of(
                    new Spec("protection", "防御", "防護", Mode.GEAR_SUM),
                    new Spec("fire_protection", "防御", "火炎耐性", Mode.GEAR_SUM),
                    new Spec("blast_protection", "防御", "爆発耐性", Mode.GEAR_SUM),
                    new Spec("projectile_protection", "防御", "飛び道具耐性", Mode.GEAR_SUM),
                    new Spec("feather_falling", "防御", "落下耐性", Mode.GEAR_SUM),
                    new Spec("thorns", "防御", "棘の鎧", Mode.GEAR_SUM),
                    new Spec("sharpness", "攻撃", "ダメージ増加", Mode.HANDS_SUM),
                    new Spec("smite", "攻撃", "アンデッド特効", Mode.HANDS_SUM),
                    new Spec("bane_of_arthropods", "攻撃", "虫特効", Mode.HANDS_SUM),
                    new Spec("impaling", "攻撃", "水生特効", Mode.HANDS_SUM),
                    new Spec("fire_aspect", "攻撃", "火属性", Mode.HANDS_SUM),
                    new Spec("knockback", "攻撃", "ノックバック", Mode.HANDS_SUM),
                    new Spec("looting", "攻撃", "ドロップ増加", Mode.HANDS_SUM),
                    new Spec("sweeping_edge", "攻撃", "範囲ダメージ", Mode.HANDS_SUM),
                    new Spec("density", "攻撃", "密度", Mode.HANDS_SUM),
                    new Spec("breach", "攻撃", "防具貫通", Mode.HANDS_SUM),
                    new Spec("wind_burst", "攻撃", "ウィンドバースト", Mode.HANDS_SUM),
                    new Spec("lunge", "攻撃", "突進", Mode.HANDS_SUM),
                    new Spec("power", "攻撃", "パワー", Mode.HANDS_SUM),
                    new Spec("punch", "攻撃", "パンチ", Mode.HANDS_SUM),
                    new Spec("flame", "攻撃", "フレイム", Mode.HANDS_SUM),
                    new Spec("luck_of_the_sea", "釣り", "宝釣り", Mode.HANDS_SUM),
                    new Spec("lure", "釣り", "入れ食い", Mode.HANDS_MAX),
                    new Spec("efficiency", "ツール", "効率強化", Mode.HANDS_SUM),
                    new Spec("fortune", "ツール", "幸運", Mode.HANDS_SUM),
                    new Spec("silk_touch", "ツール", "シルクタッチ", Mode.HANDS_SUM),
                    new Spec("aqua_affinity", "移動", "水中採掘", Mode.GEAR_SUM),
                    new Spec("depth_strider", "移動", "水中歩行", Mode.GEAR_SUM),
                    new Spec("respiration", "移動", "水中呼吸", Mode.GEAR_SUM),
                    new Spec("frost_walker", "移動", "氷渡り", Mode.GEAR_SUM),
                    new Spec("soul_speed", "移動", "ソウルスピード", Mode.GEAR_SUM),
                    new Spec("swift_sneak", "移動", "スニーク速度", Mode.GEAR_SUM),
                    new Spec("infinity", "飛び道具", "無限", Mode.HANDS_SUM),
                    new Spec("piercing", "飛び道具", "貫通", Mode.HANDS_SUM),
                    new Spec("multishot", "飛び道具", "拡散", Mode.HANDS_SUM),
                    new Spec("quick_charge", "飛び道具", "高速装填", Mode.HANDS_SUM),
                    new Spec("loyalty", "トライデント", "忠誠", Mode.HANDS_SUM),
                    new Spec("channeling", "トライデント", "召雷", Mode.HANDS_SUM),
                    new Spec("riptide", "トライデント", "激流", Mode.HANDS_SUM));

    public static List<String> lines(Player player, EnchantBridgeConfig cfg) {
        List<Row> rows = new ArrayList<>();
        for (Spec spec : SPECS) {
            int level = combinedLevel(player, spec, cfg);
            if (level <= 0) {
                continue;
            }
            rows.add(rowFor(spec.key(), spec.group(), spec.label(), level, spec.mode() == Mode.GEAR_SUM, cfg));
        }
        return toLines(rows);
    }

    public static Row rowFor(
            String key,
            String group,
            String label,
            int level,
            boolean summed,
            EnchantBridgeConfig cfg) {
        String lv = summed ? "合計Lv" + level : "Lv" + level;
        return new Row(group, label, lv, effectFor(key, level, cfg));
    }

    public static List<String> toLines(List<Row> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of("（エンチャ付き装備なし）");
        }
        List<String> out = new ArrayList<>();
        String lastGroup = "";
        for (Row row : rows) {
            if (row.group() != null && !row.group().equals(lastGroup)) {
                out.add("— " + row.group() + " —");
                lastGroup = row.group();
            }
            out.add(row.label() + "  " + row.levelText() + "  " + row.effect());
        }
        return out;
    }

    static String effectFor(String key, int level, EnchantBridgeConfig cfg) {
        if ("protection".equals(key)) {
            double raw = cfg.protectionPerLevel() * level;
            double cut = cfg.clampFlatProtection(raw);
            String body = String.format(Locale.ROOT, "−%.2fカット", cut);
            if (cut + 1e-9 < raw) {
                return body + "*";
            }
            return body;
        }
        if ("luck_of_the_sea".equals(key)) {
            int extras = cfg.luckOfTheSeaExtraItems(level);
            double chance = LuckOfTheSeaBridge.gachaTicketChance(level, cfg.softCapKey(key));
            return "+" + extras + "個  ガチャ" + percent(chance);
        }
        return EnchantStatLore.effectOnly(key, level, cfg);
    }

    static String percent(double fraction) {
        double pct = fraction * 100.0;
        if (Math.abs(pct - Math.rint(pct)) < 0.05) {
            return String.format(Locale.ROOT, "%.0f%%", pct);
        }
        return String.format(Locale.ROOT, "%.1f%%", pct);
    }

    private static int combinedLevel(Player player, Spec spec, EnchantBridgeConfig cfg) {
        Enchantment enchantment = enchantment(spec.key());
        if (enchantment == null) {
            return 0;
        }
        int cap = cfg.softCap(enchantment);
        return switch (spec.mode()) {
            case GEAR_SUM -> EnchantHands.gearPowerSum(player, enchantment, cap);
            case HANDS_SUM -> EnchantHands.mainOffSum(player, enchantment, cap);
            case HANDS_MAX -> EnchantHands.mainOffMax(player, enchantment, cap);
        };
    }

    static String modeNameFor(String key) {
        for (Spec spec : SPECS) {
            if (spec.key().equals(key)) {
                return spec.mode().name();
            }
        }
        return null;
    }

    private static Enchantment enchantment(String key) {
        try {
            return Enchantment.getByKey(NamespacedKey.minecraft(key));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Offline helper used by tests: keep insertion order. */
    public static List<Row> rowsFromLevels(
            LinkedHashMap<String, Integer> levels, EnchantBridgeConfig cfg) {
        Map<String, Spec> byKey = new LinkedHashMap<>();
        for (Spec spec : SPECS) {
            byKey.put(spec.key(), spec);
        }
        List<Row> rows = new ArrayList<>();
        for (Map.Entry<String, Integer> e : levels.entrySet()) {
            Spec spec = byKey.get(e.getKey());
            if (spec == null || e.getValue() == null || e.getValue() <= 0) {
                continue;
            }
            rows.add(
                    rowFor(
                            spec.key(),
                            spec.group(),
                            spec.label(),
                            e.getValue(),
                            spec.mode() == Mode.GEAR_SUM,
                            cfg));
        }
        return rows;
    }
}
