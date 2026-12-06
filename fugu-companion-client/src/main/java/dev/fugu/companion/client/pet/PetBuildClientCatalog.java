package dev.fugu.companion.client.pet;

import java.util.List;
import java.util.Locale;

/** Client-side pure-Java mirror of B-201 Awakening, 3-Path Build Tree (24 nodes), and 8 Accessories. */
public final class PetBuildClientCatalog {
    public static final int MAX_STARS = 5;
    public static final int BUILD_TIERS = 4;
    public static final long PATH_SWITCH_COINS = 1_000L;

    private static final int[] MAX_LEVEL_BY_STARS = {20, 25, 30, 35, 40, 50};
    private static final long[] AWAKEN_COINS = {0L, 3_000L, 8_000L, 18_000L, 35_000L, 70_000L};
    private static final int[] AWAKEN_SHARDS = {0, 1, 2, 3, 5, 8};

    public record PathDef(String id, String label, String summary) {}

    public record NodeDef(
            String id, String pathId, int tier, int choice, String label, String summary, String detail) {}

    public record AccessoryDef(
            String id, String label, long costCoins, String iconMaterial, String summary, String detail) {}

    public static final List<PathDef> PATHS =
            List.of(
                    new PathDef("STRIKER", "猛攻", "攻撃・会心・吸血・処刑特化"),
                    new PathDef("GUARDIAN", "守護", "最大HP・軽減・反射・護衛特化"),
                    new PathDef("SUPPORT", "支援", "回復・吸収・運・絆XP・範囲特化"));

    public static final List<NodeDef> NODES =
            List.of(
                    new NodeDef("STR_T1_A", "STRIKER", 0, 0, "鋭爪連撃", "攻撃 +10%", "ペットの攻撃力 +10%"),
                    new NodeDef("STR_T1_B", "STRIKER", 0, 1, "急所狙い", "会心+8% / 倍率+0.1", "会心率 +8% / 会心倍率 +0.10"),
                    new NodeDef("STR_T2_A", "STRIKER", 1, 0, "血気吸収", "与ダメ8% 自己回復", "攻撃時、与ダメージの 8% 自己回復"),
                    new NodeDef("STR_T2_B", "STRIKER", 1, 1, "追撃の牙", "攻撃+12% / 速度+8%", "攻撃力 +12% / 移動速度 +8%"),
                    new NodeDef("STR_T3_A", "STRIKER", 2, 0, "処刑者の本能", "瀕死敵へダメ+22%", "HP50%以下の敵へ与ダメージ +22%"),
                    new NodeDef("STR_T3_B", "STRIKER", 2, 1, "狂戦士の咆哮", "攻撃+15% / 種族+20%", "攻撃力 +15% / 種族パッシブ効果 +20%"),
                    new NodeDef("STR_T4_A", "STRIKER", 3, 0, "極限連撃", "攻撃+18% / 会心+10%", "攻撃力 +18% / 会心率 +10%"),
                    new NodeDef("STR_T4_B", "STRIKER", 3, 1, "覇王の牙", "会心+0.25 / 撃破HP+3", "会心倍率 +0.25 / 撃破時 HP+3 回復"),
                    new NodeDef("GRD_T1_A", "GUARDIAN", 0, 0, "鋼の毛並み", "最大HP +15%", "ペットの最大HP +15%"),
                    new NodeDef("GRD_T1_B", "GUARDIAN", 0, 1, "鉄壁の構え", "被ダメージ -10%", "ペットの被ダメージ -10%"),
                    new NodeDef("GRD_T2_A", "GUARDIAN", 1, 0, "不動の心", "KB耐+35% / HP+10%", "ノックバック耐性 +35% / 最大HP +10%"),
                    new NodeDef("GRD_T2_B", "GUARDIAN", 1, 1, "反射の棘", "被弾ダメ20%反射", "被弾時ダメージの 20% を攻撃者へ反射"),
                    new NodeDef("GRD_T3_A", "GUARDIAN", 2, 0, "主護りの誓い", "12m主被ダメ -8%", "12m内の飼い主の被ダメージ -8%"),
                    new NodeDef("GRD_T3_B", "GUARDIAN", 2, 1, "不屈の再生", "再生強 / 瀕死軽減18%", "自然再生強化 / HP30%以下被ダメージ -18%"),
                    new NodeDef("GRD_T4_A", "GUARDIAN", 3, 0, "金剛の守護者", "HP+25% / 被ダメ-10%", "最大HP +25% / 被ダメージ -10%"),
                    new NodeDef("GRD_T4_B", "GUARDIAN", 3, 1, "奇跡の踏ん張り", "致死HP25%で生存", "致死ダメージ時に HP25% で耐える (CD120秒)"),
                    new NodeDef("SUP_T1_A", "SUPPORT", 0, 0, "慈愛の調べ", "回復・吸収 +18%", "回復・吸収効果 +18%"),
                    new NodeDef("SUP_T1_B", "SUPPORT", 0, 1, "幸運の足取り", "撃破XP+12% / 運+5%", "撃破XP +12% / 追加ドロップ運 +5%"),
                    new NodeDef("SUP_T2_A", "SUPPORT", 1, 0, "妖精の追い風", "主微速 / 範囲+4m", "飼い主微速 / 回収・回復範囲 +4m"),
                    new NodeDef("SUP_T2_B", "SUPPORT", 1, 1, "絆の共鳴", "絆XP+20% / 機嫌+5%", "獲得絆XP +20% / ご機嫌効果 +5%"),
                    new NodeDef("SUP_T3_A", "SUPPORT", 2, 0, "癒しの円舞", "10s毎 味方HP+2.5", "10秒毎に12m内の味方を HP+2.5 回復"),
                    new NodeDef("SUP_T3_B", "SUPPORT", 2, 1, "豊穣の祝福", "運+10% / 撃破XP+18%", "追加ドロップ運 +10% / 撃破XP +18%"),
                    new NodeDef("SUP_T4_A", "SUPPORT", 3, 0, "聖域の加護", "主軽減6% / 吸収+2", "飼い主被ダメ -6% / 12秒毎に吸収ハート+2"),
                    new NodeDef("SUP_T4_B", "SUPPORT", 3, 1, "永遠の相棒", "種族+25% / 機嫌+3分", "種族パッシブ +25% / ご機嫌持続 +3分"));

    public static final List<AccessoryDef> ACCESSORIES =
            List.of(
                    new AccessoryDef("FANG_COLLAR", "牙の首輪", 2_500L, "IRON_NUGGET", "攻撃+8% / 会心+5%", "攻撃力 +8% / 会心率 +5%"),
                    new AccessoryDef("GUARD_BROOCH", "守護のブローチ", 2_500L, "SHIELD", "HP+10% / 被ダメ-6%", "最大HP +10% / 被ダメージ -6%"),
                    new AccessoryDef("HEALING_BELL", "癒しの鈴", 3_500L, "BELL", "回復+15% / 再生強化", "回復・吸収効果 +15% / ご機嫌時再生強化"),
                    new AccessoryDef("LUCKY_CHARM", "招福のお守り", 4_000L, "RABBIT_FOOT", "撃破XP+12% / 運+6%", "撃破XP +12% / 追加ドロップ運 +6%"),
                    new AccessoryDef("WIND_ANKLET", "疾風のアンクレット", 4_000L, "FEATHER", "速度+12% / 回避+6%", "移動速度 +12% / 回避率 +6%"),
                    new AccessoryDef("FAIRY_STONE", "妖精の輝石", 6_000L, "AMETHYST_SHARD", "種族+15% / 範囲+3m", "種族パッシブ効果 +15% / 範囲 +3m"),
                    new AccessoryDef("FLUFFY_RIBBON", "もふもふリボン", 8_000L, "PINK_DYE", "絆+20% / 機嫌+3分", "獲得絆XP +20% / ご機嫌持続 +3分 / ナデCD -15秒"),
                    new AccessoryDef("CROWN_EMBLEM", "相棒の王冠", 15_000L, "GOLDEN_HELMET", "HP攻+12% / 軽減速+8%", "最大HP +12% / 攻撃 +12% / 被ダメ軽減 +8% / 移動速度 +8%"));

    private PetBuildClientCatalog() {}

    public static int maxLevelForStars(int stars) {
        int s = Math.max(0, Math.min(MAX_STARS, stars));
        return MAX_LEVEL_BY_STARS[s];
    }

    public static long awakenCostCoins(int targetStars) {
        if (targetStars < 1 || targetStars > MAX_STARS) return 0L;
        return AWAKEN_COINS[targetStars];
    }

    public static int awakenCostShards(int targetStars) {
        if (targetStars < 1 || targetStars > MAX_STARS) return 0;
        return AWAKEN_SHARDS[targetStars];
    }

    public static int accessorySlotsUnlocked(int stars) {
        return stars >= 3 ? 2 : 1;
    }

    public static boolean isTierUnlocked(int tier, int bondLevel, int stars) {
        return switch (tier) {
            case 0 -> bondLevel >= 5;
            case 1 -> bondLevel >= 12;
            case 2 -> bondLevel >= 20;
            case 3 -> stars >= 3;
            default -> false;
        };
    }

    public static String tierTag(int tier) {
        return switch (tier) {
            case 0 -> "Lv.5";
            case 1 -> "Lv.12";
            case 2 -> "Lv.20";
            case 3 -> "★3";
            default -> "";
        };
    }

    public static List<NodeDef> nodesFor(String pathId, int tier) {
        if (pathId == null || pathId.isBlank()) return List.of();
        String norm = pathId.trim().toUpperCase(Locale.ROOT);
        return NODES.stream().filter(n -> n.pathId().equals(norm) && n.tier() == tier).toList();
    }

    public static String formatCoins(long coins) {
        return String.format(Locale.US, "%,d C", coins);
    }
}
