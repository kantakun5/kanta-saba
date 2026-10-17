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
        return List.of(
                "作業台で道具・武器・防具を作ると、レアリティと付加効果が付く",
                "付加効果は 1〜2 個。同じ効果は 2 回付かない",
                "作るほど作業台レベルが上がり、レアが出やすくなる",
                "金床では、左側の付加が残る",
                "攻撃+: 剣・斧・メイス・槍・弓・クロスボウ。与えるダメージが増える",
                "掘削+: ツルハシ・シャベル・斧・クワ。採掘が速くなる",
                "耐久+: 全部。減りにくくなる（弓・クロスボウも）",
                "移動+: レギンス・ブーツ。移動が速くなる",
                "落下耐性: ブーツ。落下ダメージが減る",
                "幸運+: ツルハシ・シャベル・クワ。鉱石・作物が 1 個多く出ることがある");
    }

    static String playersOnly() {
        return "プレイヤーだけ使えます";
    }
}
