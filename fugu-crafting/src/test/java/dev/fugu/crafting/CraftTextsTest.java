package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
    void affixNamesTargetsDescriptionsAndHelpCoverAllTwelve() {
        assertEquals("最大体力+", CraftTexts.affixName(AffixKind.HEALTH));
        assertEquals("防御+", CraftTexts.affixName(AffixKind.DEFENSE));
        assertEquals("ノックバック耐性", CraftTexts.affixName(AffixKind.KNOCKBACK));
        assertEquals("攻撃速度+", CraftTexts.affixName(AffixKind.HASTE));
        assertEquals("会心+", CraftTexts.affixName(AffixKind.CRIT));
        assertEquals("採掘リーチ+", CraftTexts.affixName(AffixKind.REACH));
        assertEquals("幸運+", CraftTexts.affixName(AffixKind.LUCK));
        assertEquals("幸運+ 2%", CraftTexts.plain(CraftTexts.affixSpans(AffixKind.LUCK, 2)));

        for (AffixKind kind : AffixKind.values()) {
            assertFalse(CraftTexts.affixName(kind).isBlank());
            assertFalse(CraftTexts.affixTargets(kind).isBlank());
            assertFalse(CraftTexts.affixDescription(kind).isBlank());
        }

        List<String> help = CraftTexts.help();
        assertEquals(16, help.size());
        assertEquals("攻撃+: 剣・斧・メイス・槍・弓・クロスボウ。与えるダメージが増える", help.get(4));
        assertEquals("採掘リーチ+: ツルハシ・シャベル・クワ・斧。ブロックに届く距離が伸びる", help.get(15));
    }

    @Test
    void craftRarityNoticeOnlyForEpicAndLegendary() {
        assertNull(CraftTexts.craftRarityNotice(null));
        assertNull(CraftTexts.craftRarityNotice(Rarity.COMMON));
        assertNull(CraftTexts.craftRarityNotice(Rarity.UNCOMMON));
        assertNull(CraftTexts.craftRarityNotice(Rarity.RARE));
        assertNotNull(CraftTexts.craftRarityNotice(Rarity.EPIC));
        assertNotNull(CraftTexts.craftRarityNotice(Rarity.LEGENDARY));
    }
}
