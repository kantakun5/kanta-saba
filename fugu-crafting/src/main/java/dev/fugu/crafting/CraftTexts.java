package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;

final class CraftTexts {
    private CraftTexts() {}

    record ColoredSpan(String text, String color) {}

    static String rarityName(Rarity rarity) {
        return switch (rarity) {
            case COMMON -> "コモン";
            case UNCOMMON -> "アンコモン";
            case RARE -> "レア";
            case EPIC -> "エピック";
            case LEGENDARY -> "レジェンダリー";
        };
    }

    static String rarityNameColor(Rarity rarity) {
        return switch (rarity) {
            case COMMON -> "GRAY";
            case UNCOMMON -> "GREEN";
            case RARE -> "AQUA";
            case EPIC -> "LIGHT_PURPLE";
            case LEGENDARY -> "GOLD";
        };
    }

    static String affixName(AffixKind kind) {
        return switch (kind) {
            case ATTACK -> "攻撃+";
            case MINING -> "掘削+";
            case DURABILITY -> "耐久+";
            case MOVE -> "移動+";
            case FALL -> "落下耐性";
            case LUCK -> "幸運+";
            case HEALTH -> "最大体力+";
            case DEFENSE -> "防御+";
            case KNOCKBACK -> "ノックバック耐性";
            case HASTE -> "攻撃速度+";
            case CRIT -> "会心+";
            case REACH -> "採掘リーチ+";
        };
    }

    static String affixTargets(AffixKind kind) {
        return switch (kind) {
            case ATTACK -> "剣・斧・メイス・槍・弓・クロスボウ";
            case MINING -> "ツルハシ・シャベル・斧・クワ";
            case DURABILITY -> "全部";
            case MOVE -> "レギンス・ブーツ";
            case FALL -> "ブーツ";
            case LUCK -> "ツルハシ・シャベル・クワ";
            case HEALTH -> "ヘルメット・チェストプレート・レギンス";
            case DEFENSE -> "ヘルメット・チェストプレート・レギンス・ブーツ";
            case KNOCKBACK -> "ヘルメット・チェストプレート・レギンス";
            case HASTE -> "剣・斧・メイス・槍";
            case CRIT -> "剣・斧・メイス・槍・弓・クロスボウ";
            case REACH -> "ツルハシ・シャベル・クワ・斧";
        };
    }

    static String helpTargets(AffixKind kind) {
        return switch (kind) {
            case DEFENSE -> "防具4部位";
            case HEALTH, KNOCKBACK -> "頭・胴・脚";
            default -> affixTargets(kind);
        };
    }

    static String affixDescription(AffixKind kind) {
        return switch (kind) {
            case ATTACK -> "与えるダメージが増える";
            case MINING -> "採掘が速くなる";
            case DURABILITY -> "減りにくくなる（弓・クロスボウも）";
            case MOVE -> "移動が速くなる";
            case FALL -> "落下ダメージが減る";
            case LUCK -> "鉱石・作物が1個多く出ることがある";
            case HEALTH -> "最大体力が増える";
            case DEFENSE -> "受けるダメージが減る（合計上限20%）";
            case KNOCKBACK -> "ノックバックしにくくなる";
            case HASTE -> "攻撃速度が上がる";
            case CRIT -> "確率で会心の一撃が出る";
            case REACH -> "ブロックに届く距離が伸びる";
        };
    }

    static List<ColoredSpan> raritySpans(Rarity rarity) {
        return List.of(
                new ColoredSpan("レアリティ: ", "GRAY"),
                new ColoredSpan(rarityName(rarity), rarityNameColor(rarity)));
    }

    static List<ColoredSpan> affixSpans(AffixKind kind, int percent) {
        return List.of(new ColoredSpan(affixName(kind) + " ", "GRAY"), new ColoredSpan(percent + "%", "WHITE"));
    }

    static List<List<ColoredSpan>> loreSpans(AffixRecord record) {
        ArrayList<List<ColoredSpan>> lines = new ArrayList<>();
        lines.add(raritySpans(record.rarity()));
        for (RolledAffix affix : record.affixes()) {
            lines.add(affixSpans(affix.kind(), affix.percent()));
        }
        return lines;
    }

    static String plain(List<ColoredSpan> spans) {
        StringBuilder builder = new StringBuilder();
        for (ColoredSpan span : spans) {
            builder.append(span.text());
        }
        return builder.toString();
    }

    static String levelUp(int level) {
        if (level <= 1) {
            return null;
        }
        if (level >= 5) {
            return "作業台 Lv5 になった。最大レベル";
        }
        return "作業台 Lv" + level + " になった。レアが出やすくなった";
    }

    static String craftRarityNotice(Rarity rarity) {
        if (rarity == null) {
            return null;
        }
        return switch (rarity) {
            case EPIC -> "✦ エピック装備を作成！";
            case LEGENDARY -> "★ レジェンダリー装備を作成！！";
            default -> null;
        };
    }

    static String rerollRarityNotice(Rarity rarity) {
        if (rarity == null) {
            return null;
        }
        return switch (rarity) {
            case EPIC -> "✦ リロールでエピックが付与された！";
            case LEGENDARY -> "★ リロールでレジェンダリーが付与された！！";
            default -> null;
        };
    }

    static List<String> craftLevel(int level, int count, int toNext) {
        ArrayList<String> lines = new ArrayList<>();
        if (level >= 5) {
            lines.add("作業台レベル: Lv5（最大）");
        } else {
            lines.add("作業台レベル: Lv" + level);
        }
        lines.add("作った数: " + count + " 個");
        if (level >= 5) {
            lines.add("最大レベルです");
        } else {
            lines.add("次の Lv" + (level + 1) + " まで あと " + toNext + " 個");
        }
        return lines;
    }

    static List<String> help() {
        ArrayList<String> lines = new ArrayList<>();
        lines.add("作業台で道具・武器・防具を作ると、レアリティと付加効果が付く");
        lines.add("付加効果は 1〜2 個。同じ効果は 2 回付かない");
        lines.add("作るほど作業台レベルが上がり、レアが出やすくなる");
        lines.add("金床では、左側の付加が残る");
        for (AffixKind kind : AffixKind.values()) {
            lines.add(affixName(kind) + "：" + helpTargets(kind) + " / " + affixDescription(kind));
        }
        return List.copyOf(lines);
    }

    static String playersOnly() {
        return "プレイヤーだけ使えます";
    }
}
