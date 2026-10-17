package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;

class CraftTextsTest {
    @Test
    void rarityNamesAndColorsMatchTheDesignTable() {
        assertEquals("コモン", CraftTexts.rarityName(Rarity.COMMON));
        assertEquals("アンコモン", CraftTexts.rarityName(Rarity.UNCOMMON));
        assertEquals("レア", CraftTexts.rarityName(Rarity.RARE));
        assertEquals("エピック", CraftTexts.rarityName(Rarity.EPIC));
        assertEquals("レジェンダリー", CraftTexts.rarityName(Rarity.LEGENDARY));
        assertEquals("GRAY", CraftTexts.rarityNameColor(Rarity.COMMON));
        assertEquals("GREEN", CraftTexts.rarityNameColor(Rarity.UNCOMMON));
        assertEquals("AQUA", CraftTexts.rarityNameColor(Rarity.RARE));
        assertEquals("LIGHT_PURPLE", CraftTexts.rarityNameColor(Rarity.EPIC));
        assertEquals("GOLD", CraftTexts.rarityNameColor(Rarity.LEGENDARY));
    }

    @Test
    void levelUpAndCraftLevelCopy() {
        assertNull(CraftTexts.levelUp(1));
        assertEquals("作業台 Lv2 になった。レアが出やすくなった", CraftTexts.levelUp(2));
        assertEquals("作業台 Lv4 になった。レアが出やすくなった", CraftTexts.levelUp(4));
        assertEquals("作業台 Lv5 になった。最大レベル", CraftTexts.levelUp(5));
        assertEquals(
                List.of("作業台レベル: Lv1", "作った数: 0 個", "次の Lv2 まで あと 20 個"),
                CraftTexts.craftLevel(1, 0, 20));
        assertEquals(
                List.of("作業台レベル: Lv5（最大）", "作った数: 300 個", "最大レベルです"),
                CraftTexts.craftLevel(5, 300, 0));
    }

    @Test
    void helpCopy() {
        assertEquals(
                List.of(
                        "作業台で道具・武器・防具を作ると、レアリティと付加効果が付く",
                        "付加効果は 1〜2 個。同じ効果は 2 回付かない",
                        "作るほど作業台レベルが上がり、レアが出やすくなる",
                        "金床では、左側の付加が残る",
                        "攻撃+: 剣・斧・メイス・槍・弓・クロスボウ。与えるダメージが増える",
                        "掘削+: ツルハシ・シャベル・斧・クワ。採掘が速くなる",
                        "耐久+: 全部。減りにくくなる（弓・クロスボウも）",
                        "移動+: レギンス・ブーツ。移動が速くなる",
                        "落下耐性: ブーツ。落下ダメージが減る",
                        "幸運+: ツルハシ・シャベル・クワ。鉱石・作物が 1 個多く出ることがある"),
                CraftTexts.help());
        assertEquals("幸運+", CraftTexts.affixName(AffixKind.LUCK));
        assertEquals("幸運+ 2%", CraftTexts.plain(CraftTexts.affixSpans(AffixKind.LUCK, 2)));
    }
}
