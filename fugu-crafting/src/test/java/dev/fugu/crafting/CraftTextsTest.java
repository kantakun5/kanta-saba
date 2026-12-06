package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        assertEquals("作業台で道具・武器・防具を作ると、レアリティと付加効果が付く", help.get(0));
        assertEquals("付加効果は 1〜2 個。同じ効果は 2 回付かない", help.get(1));
        assertEquals("作るほど作業台レベルが上がり、レアが出やすくなる", help.get(2));
        assertEquals("金床では、左側の付加が残る", help.get(3));
        assertEquals("攻撃+：剣・斧・メイス・槍・弓・クロスボウ / 与えるダメージが増える", help.get(4));
        assertEquals("採掘リーチ+：ツルハシ・シャベル・クワ・斧 / ブロックに届く距離が伸びる", help.get(15));
        assertEquals(
                "防御+：防具4部位 / 受けるダメージが減る（合計上限20%）",
                help.get(4 + AffixKind.DEFENSE.ordinal()));
        assertEquals(
                "幸運+：ツルハシ・シャベル・クワ / 鉱石・作物が1個多く出ることがある",
                help.get(4 + AffixKind.LUCK.ordinal()));
        for (AffixKind kind : AffixKind.values()) {
            String line = help.get(4 + kind.ordinal());
            assertTrue(line.startsWith(CraftTexts.affixName(kind) + "："), line);
            assertFalse(line.contains(": "), line);
            assertFalse(line.contains("： "), line);
            assertTrue(line.contains(" / "), line);
        }
    }

    @Test
    void helpTargetsShortenOnlyLongArmorLists() {
        assertEquals("防具4部位", CraftTexts.helpTargets(AffixKind.DEFENSE));
        assertEquals("頭・胴・脚", CraftTexts.helpTargets(AffixKind.HEALTH));
        assertEquals("頭・胴・脚", CraftTexts.helpTargets(AffixKind.KNOCKBACK));
        assertEquals(CraftTexts.affixTargets(AffixKind.ATTACK), CraftTexts.helpTargets(AffixKind.ATTACK));
        assertEquals("ヘルメット・チェストプレート・レギンス・ブーツ", CraftTexts.affixTargets(AffixKind.DEFENSE));
        assertEquals("ヘルメット・チェストプレート・レギンス", CraftTexts.affixTargets(AffixKind.HEALTH));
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
