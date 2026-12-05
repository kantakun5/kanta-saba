package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * Combined equipped-enchant catalog for the Companion inventory panel. One line per enchant:
 * protection is summed cut, Luck of the Sea is extras + absolute gacha %.
 */
public final class EnchantLoadoutCatalog {
    private EnchantLoadoutCatalog() {}

    public record Row(String group, String label, String levelText, String effect) {}

    private enum Mode {
        GEAR_SUM,
        TOTAL_GEAR_SUM,
        THORNS_GEAR,
        HANDS_SUM,
        HANDS_MAX,
        EQUIP_MAX,
        INVENTORY_MAX
    }

    private record Spec(String key, String group, String label, Mode mode) {}

    private static final List<Spec> SPECS =
            List.of(
                    new Spec("protection", "防御", "防護", Mode.GEAR_SUM),
                    new Spec("fire_protection", "防御", "火炎耐性", Mode.GEAR_SUM),
                    new Spec("blast_protection", "防御", "爆発耐性", Mode.GEAR_SUM),
                    new Spec("projectile_protection", "防御", "飛び道具耐性", Mode.GEAR_SUM),
                    new Spec("feather_falling", "防御", "落下耐性", Mode.GEAR_SUM),
                    new Spec("thorns", "防御", "棘の鎧", Mode.THORNS_GEAR),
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
                    new Spec("depth_strider", "移動", "水中歩行", Mode.TOTAL_GEAR_SUM),
                    new Spec("respiration", "移動", "水中呼吸", Mode.TOTAL_GEAR_SUM),
                    new Spec("frost_walker", "移動", "氷渡り", Mode.GEAR_SUM),
                    new Spec("soul_speed", "移動", "ソウルスピード", Mode.GEAR_SUM),
                    new Spec("swift_sneak", "移動", "スニーク速度", Mode.TOTAL_GEAR_SUM),
                    new Spec("infinity", "飛び道具", "無限", Mode.HANDS_SUM),
                    new Spec("piercing", "飛び道具", "貫通", Mode.HANDS_SUM),
                    new Spec("multishot", "飛び道具", "拡散", Mode.HANDS_SUM),
                    new Spec("quick_charge", "飛び道具", "高速装填", Mode.HANDS_SUM),
                    new Spec("loyalty", "トライデント", "忠誠", Mode.HANDS_SUM),
                    new Spec("channeling", "トライデント", "召雷", Mode.HANDS_SUM),
                    new Spec("riptide", "トライデント", "激流", Mode.HANDS_SUM),
                    new Spec("unbreaking", "汎用", "耐久力", Mode.EQUIP_MAX),
                    new Spec("mending", "汎用", "修繕", Mode.EQUIP_MAX),
                    new Spec("binding_curse", "呪い", "束縛の呪い", Mode.EQUIP_MAX),
                    new Spec("vanishing_curse", "呪い", "消滅の呪い", Mode.INVENTORY_MAX));

    public static List<String> lines(Player player, EnchantBridgeConfig cfg) {
        List<Row> rows = new ArrayList<>();
        for (Spec spec : SPECS) {
            if (spec.mode() == Mode.THORNS_GEAR) {
                int[] thorns = thornsGear(player, cfg);
                if (thorns[0] <= 0 || thorns[1] <= 0) {
                    continue;
                }
                rows.add(
                        new Row(
                                spec.group(),
                                spec.label(),
                                "合計Lv" + thorns[0],
                                thornsEffect(thorns[0], thorns[1], cfg)));
                continue;
            }
            int level = combinedLevel(player, spec, cfg);
            if (level <= 0) {
                continue;
            }
            rows.add(
                    rowFor(
                            spec.key(),
                            spec.group(),
                            spec.label(),
                            level,
                            isSummed(spec.mode()),
                            cfg));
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
        if ("luck_of_the_sea".equals(key)) {
            int extras = cfg.luckOfTheSeaExtraItems(level);
            int softCap = cfg.softCapKey(key);
            double chance = LuckOfTheSeaBridge.gachaTicketChance(level, softCap);
            String body = "+" + extras + "個  ガチャ" + percent(chance);
            int effectiveCap = (softCap <= 0 || softCap == Integer.MAX_VALUE) ? 2048 : softCap;
            return level > effectiveCap ? body + "*" : body;
        }
        return EnchantStatLore.effectOnlyCombined(key, level, cfg);
    }

    static String thornsEffect(int level, int pieces, EnchantBridgeConfig cfg) {
        int softCap = cfg.softCapKey("thorns");
        double pctReflect = cfg.thornsReflectPercent(level, softCap);
        double chance = cfg.thornsProcChance(Math.max(1, pieces));
        String body =
                String.format(
                        Locale.ROOT,
                        "発動%s/反射%s",
                        percent(chance),
                        percent(pctReflect / 100.0));
        int effectiveCap = (softCap <= 0 || softCap == Integer.MAX_VALUE) ? 2048 : softCap;
        return level > effectiveCap ? body + "*" : body;
    }

    static String percent(double fraction) {
        double pct = fraction * 100.0;
        if (Math.abs(pct - Math.rint(pct)) < 0.05) {
            return String.format(Locale.ROOT, "%.0f%%", pct);
        }
        return String.format(Locale.ROOT, "%.1f%%", pct);
    }

    private static boolean isSummed(Mode mode) {
        return mode == Mode.GEAR_SUM
                || mode == Mode.TOTAL_GEAR_SUM
                || mode == Mode.THORNS_GEAR
                || mode == Mode.HANDS_SUM;
    }

    private static int combinedLevel(Player player, Spec spec, EnchantBridgeConfig cfg) {
        Enchantment enchantment = enchantment(spec.key());
        if (enchantment == null) {
            return 0;
        }
        int cap = cfg.softCap(enchantment);
        return switch (spec.mode()) {
            case GEAR_SUM -> EnchantHands.gearPowerSum(player, enchantment, cap);
            case TOTAL_GEAR_SUM -> MovementEnchantListener.totalGearLevel(player, enchantment, cap);
            case THORNS_GEAR -> thornsGear(player, cfg)[0];
            case HANDS_SUM -> EnchantHands.mainOffSum(player, enchantment, cap);
            case HANDS_MAX -> EnchantHands.mainOffMax(player, enchantment, cap);
            case EQUIP_MAX -> equipMax(player, enchantment, cap);
            case INVENTORY_MAX ->
                    VanishingCurseListener.maxVanishingSoft(player.getInventory(), null, cfg);
        };
    }

    private static int equipMax(Player player, Enchantment enchantment, int softCap) {
        if (player == null || enchantment == null) {
            return 0;
        }
        PlayerInventory inv = player.getInventory();
        int max = 0;
        for (ItemStack armor : inv.getArmorContents()) {
            max = Math.max(max, EnchantHands.soft(EnchantLevels.level(armor, enchantment), softCap));
        }
        max = Math.max(max, EnchantHands.soft(EnchantLevels.level(inv.getItemInMainHand(), enchantment), softCap));
        max = Math.max(max, EnchantHands.soft(EnchantLevels.level(inv.getItemInOffHand(), enchantment), softCap));
        return max;
    }

    private static int[] thornsGear(Player player, EnchantBridgeConfig cfg) {
        if (player == null || cfg == null) {
            return new int[] {0, 0};
        }
        int softCap = cfg.softCap(Enchantment.THORNS);
        long soft = 0L;
        int pieces = 0;
        for (ItemStack armor : player.getInventory().getArmorContents()) {
            int pieceSoft = EnchantHands.effectSoft(armor, Enchantment.THORNS, softCap, true);
            if (pieceSoft > 0) {
                pieces++;
                soft += pieceSoft;
            }
        }
        int offSoft =
                EnchantHands.soft(
                        EnchantLevels.level(
                                player.getInventory().getItemInOffHand(), Enchantment.THORNS),
                        softCap);
        if (offSoft > 0) {
            pieces++;
            soft += offSoft;
        }
        int consumedSoft = EnchantHands.consumed(player, Enchantment.THORNS, softCap);
        if (consumedSoft > 0) {
            pieces++;
            soft += consumedSoft;
        }
        return new int[] {(int) Math.min(Integer.MAX_VALUE, soft), pieces};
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
            return Registry.ENCHANTMENT.get(NamespacedKey.minecraft(key));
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
                            isSummed(spec.mode()),
                            cfg));
        }
        return rows;
    }
}
