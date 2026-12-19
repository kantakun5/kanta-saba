package dev.fugu.api.combat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** {@link BossElement} と {@link BossWeaknessCatalog} の固定テスト（B-275 §2.1）。 */
class BossElementWeaknessCatalogTest {

    @Test
    void BossElementは6種で順序固定と日本語表示名() {
        assertArrayEquals(
                new BossElement[] {
                    BossElement.FIRE,
                    BossElement.ICE,
                    BossElement.LIGHTNING,
                    BossElement.NATURE,
                    BossElement.LIGHT,
                    BossElement.DARK
                },
                BossElement.values());
        assertEquals("炎", BossElement.FIRE.displayJa());
        assertEquals("氷", BossElement.ICE.displayJa());
        assertEquals("雷", BossElement.LIGHTNING.displayJa());
        assertEquals("自然", BossElement.NATURE.displayJa());
        assertEquals("光", BossElement.LIGHT.displayJa());
        assertEquals("闇", BossElement.DARK.displayJa());
    }

    @Test
    void idはenum名() {
        for (BossElement element : BossElement.values()) {
            assertEquals(element.name(), element.id());
        }
    }

    @Test
    void parseはtrimと大小無視で解決する() {
        assertEquals(BossElement.FIRE, BossElement.parse(" fire ").orElseThrow());
        assertEquals(BossElement.LIGHTNING, BossElement.parse("LiGhTnInG").orElseThrow());
        assertEquals(BossElement.DARK, BossElement.parse("dark").orElseThrow());
    }

    @Test
    void parseはnullと不正値を空にする() {
        assertTrue(BossElement.parse(null).isEmpty());
        assertTrue(BossElement.parse("").isEmpty());
        assertTrue(BossElement.parse("   ").isEmpty());
        assertTrue(BossElement.parse("plasma").isEmpty());
        assertTrue(BossElement.parse("炎").isEmpty());
    }

    @Test
    void 弱点カタログは9件で計画2_1と順序を含めて完全一致する() {
        Map<String, BossElement> expected = Map.ofEntries(
                Map.entry("nikillum", BossElement.LIGHTNING),
                Map.entry("chogath", BossElement.LIGHT),
                Map.entry("ignis_rex", BossElement.ICE),
                Map.entry("glacies_mech", BossElement.FIRE),
                Map.entry("ashvald", BossElement.NATURE),
                Map.entry("iron_warden", BossElement.LIGHTNING),
                Map.entry("arch_lich", BossElement.LIGHT),
                Map.entry("forge_titan", BossElement.ICE),
                Map.entry("void_sovereign", BossElement.LIGHT));
        List<BossWeaknessCatalog.Entry> all = BossWeaknessCatalog.all();
        assertEquals(9, all.size());
        for (BossWeaknessCatalog.Entry entry : all) {
            assertEquals(expected.get(entry.bossId()), entry.element(), entry.bossId());
            assertEquals(entry.element(), entry.weakness());
            assertFalse(entry.displayName().isBlank());
        }
        // 表示名の既存和名（代表分）
        assertEquals("ニッキルム", all.get(0).displayName());
        assertEquals("紅蓮竜帝・イグニスレックス", all.get(2).displayName());
        assertEquals("氷結機神・グラキエス", all.get(3).displayName());
        assertEquals("灰燼の覇王・アシュヴァルド", all.get(4).displayName());
        assertEquals("アイアン・ウォーデン", all.get(5).displayName());
        assertEquals("ヴォイド・ソヴリン", all.get(8).displayName());
    }

    @Test
    void 弱点カタログのボスID集合と順序は残滓カタログと完全一致する() {
        List<String> weaknessIds = BossWeaknessCatalog.all().stream()
                .map(BossWeaknessCatalog.Entry::bossId)
                .toList();
        List<String> residueIds = BossResidueCatalog.all().stream()
                .map(BossResidueCatalog.Residue::bossId)
                .toList();
        assertEquals(residueIds, weaknessIds);
    }

    @Test
    void 検索はtrimと大小無視でnullと未知は空() {
        assertEquals(
                BossElement.LIGHTNING,
                BossWeaknessCatalog.elementForBossId(" NIKILLUM ").orElseThrow());
        assertEquals(
                "nikillum",
                BossWeaknessCatalog.weaknessOf("Nikillum").orElseThrow().bossId());
        assertEquals(
                BossWeaknessCatalog.weaknessOf("ashvald"),
                BossWeaknessCatalog.weaknessForBossId("ASHVALD"));
        assertTrue(BossWeaknessCatalog.weaknessOf(null).isEmpty());
        assertTrue(BossWeaknessCatalog.weaknessOf(" ").isEmpty());
        assertTrue(BossWeaknessCatalog.weaknessOf("unknown_boss").isEmpty());
        assertTrue(BossWeaknessCatalog.elementForBossId(null).isEmpty());
    }

    @Test
    void isWeaknessの判定() {
        assertTrue(BossWeaknessCatalog.isWeakness("nikillum", BossElement.LIGHTNING));
        assertTrue(BossWeaknessCatalog.isWeakness(" VOID_Sovereign ", BossElement.LIGHT));
        assertFalse(BossWeaknessCatalog.isWeakness("nikillum", BossElement.FIRE));
        assertFalse(BossWeaknessCatalog.isWeakness("nikillum", null));
        assertFalse(BossWeaknessCatalog.isWeakness(null, BossElement.FIRE));
        assertFalse(BossWeaknessCatalog.isWeakness("unknown", BossElement.FIRE));
        // DARK は弱点に使われない。
        for (BossWeaknessCatalog.Entry entry : BossWeaknessCatalog.all()) {
            assertFalse(BossWeaknessCatalog.isWeakness(entry.bossId(), BossElement.DARK));
        }
    }
}
