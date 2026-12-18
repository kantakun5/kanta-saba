package dev.fugu.api.item;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog.Category;
import dev.fugu.api.item.BossResidueCatalog.Residue;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** {@link BossResidueCatalog} の単体テスト（B-251 §3.2.1 確定データの固定）。 */
class BossResidueCatalogTest {

    @Test
    void 全9件ハント5件レイド4件で順序固定() {
        List<Residue> all = BossResidueCatalog.all();
        assertEquals(9, all.size());
        assertEquals(5, BossResidueCatalog.hunt().size());
        assertEquals(4, BossResidueCatalog.raid().size());

        assertEquals(
                List.of("nikillum", "chogath", "ignis_rex", "glacies_mech", "ashvald",
                        "iron_warden", "arch_lich", "forge_titan", "void_sovereign"),
                all.stream().map(Residue::bossId).toList());
        assertEquals(
                List.of("nikillum", "chogath", "ignis_rex", "glacies_mech", "ashvald"),
                BossResidueCatalog.hunt().stream().map(Residue::bossId).toList());
        assertEquals(
                List.of("iron_warden", "arch_lich", "forge_titan", "void_sovereign"),
                BossResidueCatalog.raid().stream().map(Residue::bossId).toList());

        // 区分・ティア・上限・確率の確定値
        assertTrue(all.subList(0, 5).stream().allMatch(r -> r.category() == Category.HUNT));
        assertTrue(all.subList(5, 9).stream().allMatch(r -> r.category() == Category.RAID));
        assertEquals(2, all.get(0).tier());
        assertEquals(3, all.get(1).tier());
        assertEquals(3, all.get(2).tier());
        assertEquals(4, all.get(3).tier());
        assertEquals(5, all.get(4).tier());
        assertEquals(1, all.get(5).tier());
        assertEquals(2, all.get(6).tier());
        assertEquals(3, all.get(7).tier());
        assertEquals(4, all.get(8).tier());
        assertEquals(3, all.get(0).dailyCap());
        assertEquals(2, all.get(4).dailyCap());
        assertEquals(0, all.get(5).dailyCap());
        assertEquals(25, all.get(0).extraChancePercent());
        assertEquals(0, all.get(8).extraChancePercent());
        assertEquals("鋸刃の残滓", all.get(0).displayName());
        assertEquals("精錬・虚核の残滓", all.get(8).refinedName());
    }

    @Test
    void 全9件の全項目が正本表と順序を含めて完全一致する() {
        // 期待値は B-251 §3.2.1 正本表（実装からは写さない）
        List<Residue> expected = List.of(
                new Residue("nikillum", "nikillum_blade_residue", "nikillum_refined",
                        "鋸刃の残滓", "精錬・鋸刃の残滓", Category.HUNT, 2, 3, 25),
                new Residue("chogath", "chogath_void_residue", "chogath_refined",
                        "虚無の残滓", "精錬・虚無の残滓", Category.HUNT, 3, 3, 25),
                new Residue("ignis_rex", "ignis_flame_residue", "ignis_rex_refined",
                        "紅蓮の残滓", "精錬・紅蓮の残滓", Category.HUNT, 3, 3, 25),
                new Residue("glacies_mech", "glacies_frost_residue", "glacies_mech_refined",
                        "氷結の残滓", "精錬・氷結の残滓", Category.HUNT, 4, 3, 25),
                new Residue("ashvald", "ashvald_ash_residue", "ashvald_refined",
                        "灰燼の残滓", "精錬・灰燼の残滓", Category.HUNT, 5, 2, 25),
                new Residue("iron_warden", "warden_iron_residue", "iron_warden_refined",
                        "鉄心の残滓", "精錬・鉄心の残滓", Category.RAID, 1, 0, 0),
                new Residue("arch_lich", "lich_bone_residue", "arch_lich_refined",
                        "霊骨の残滓", "精錬・霊骨の残滓", Category.RAID, 2, 0, 0),
                new Residue("forge_titan", "titan_core_residue", "forge_titan_refined",
                        "炉心の残滓", "精錬・炉心の残滓", Category.RAID, 3, 0, 0),
                new Residue("void_sovereign", "sovereign_void_residue", "void_sovereign_refined",
                        "虚核の残滓", "精錬・虚核の残滓", Category.RAID, 4, 0, 0));
        assertEquals(expected, BossResidueCatalog.all());
    }

    @Test
    void bossIdとresidueIdとrefinedIdが全件ユニーク() {
        List<Residue> all = BossResidueCatalog.all();
        Set<String> bossIds = new HashSet<>();
        Set<String> residueIds = new HashSet<>();
        Set<String> refinedIds = new HashSet<>();
        for (Residue r : all) {
            assertTrue(bossIds.add(r.bossId()), "bossId 重複: " + r.bossId());
            assertTrue(residueIds.add(r.residueId()), "residueId 重複: " + r.residueId());
            assertTrue(refinedIds.add(r.refinedId()), "refinedId 重複: " + r.refinedId());
        }
        assertEquals(9, bossIds.size());
        assertEquals(9, residueIds.size());
        assertEquals(9, refinedIds.size());
    }

    @Test
    void 検索は正常大文字空白null未知IDに対応() {
        Residue nikillum = BossResidueCatalog.all().get(0);

        assertTrue(BossResidueCatalog.byBossId("nikillum").isPresent());
        assertSame(nikillum, BossResidueCatalog.byBossId("nikillum").orElseThrow());
        assertEquals(nikillum, BossResidueCatalog.byBossId("NIKILLUM").orElseThrow());
        assertEquals(nikillum, BossResidueCatalog.byBossId("  Nikillum  ").orElseThrow());
        assertTrue(BossResidueCatalog.byBossId(null).isEmpty());
        assertTrue(BossResidueCatalog.byBossId("").isEmpty());
        assertTrue(BossResidueCatalog.byBossId("   ").isEmpty());
        assertTrue(BossResidueCatalog.byBossId("unknown_boss").isEmpty());

        assertEquals(nikillum, BossResidueCatalog.byResidueId("nikillum_blade_residue").orElseThrow());
        assertEquals(nikillum, BossResidueCatalog.byResidueId("NIKILLUM_BLADE_RESIDUE").orElseThrow());
        assertEquals(nikillum, BossResidueCatalog.byResidueId(" nikillum_blade_residue ").orElseThrow());
        assertTrue(BossResidueCatalog.byResidueId(null).isEmpty());
        assertTrue(BossResidueCatalog.byResidueId("nope").isEmpty());

        assertEquals(nikillum, BossResidueCatalog.byRefinedId("nikillum_refined").orElseThrow());
        assertEquals(nikillum, BossResidueCatalog.byRefinedId("NIKILLUM_REFINED").orElseThrow());
        assertEquals(nikillum, BossResidueCatalog.byRefinedId(" nikillum_refined ").orElseThrow());
        assertTrue(BossResidueCatalog.byRefinedId(null).isEmpty());
        assertTrue(BossResidueCatalog.byRefinedId("nope").isEmpty());
    }

    @Test
    void remainingTodayの上限計算() {
        Residue hunt = BossResidueCatalog.byBossId("nikillum").orElseThrow(); // dailyCap 3
        assertEquals(3, BossResidueCatalog.remainingToday(hunt, 0));
        assertEquals(1, BossResidueCatalog.remainingToday(hunt, 2));
        assertEquals(0, BossResidueCatalog.remainingToday(hunt, 3));
        assertEquals(0, BossResidueCatalog.remainingToday(hunt, 4));

        Residue raid = BossResidueCatalog.byBossId("iron_warden").orElseThrow(); // dailyCap 0
        assertEquals(Integer.MAX_VALUE, BossResidueCatalog.remainingToday(raid, 0));
        assertEquals(Integer.MAX_VALUE, BossResidueCatalog.remainingToday(raid, 5));
        assertEquals(Integer.MAX_VALUE, BossResidueCatalog.remainingToday(raid, 100));
    }

    @Test
    void extraGrantOnRollの境界と範囲外() {
        Residue hunt = BossResidueCatalog.byBossId("chogath").orElseThrow(); // 25%
        for (int roll = 0; roll <= 24; roll++) {
            assertTrue(BossResidueCatalog.extraGrantOnRoll(hunt, roll), "roll=" + roll);
        }
        for (int roll = 25; roll <= 99; roll++) {
            assertFalse(BossResidueCatalog.extraGrantOnRoll(hunt, roll), "roll=" + roll);
        }
        assertThrows(IllegalArgumentException.class,
                () -> BossResidueCatalog.extraGrantOnRoll(hunt, -1));
        assertThrows(IllegalArgumentException.class,
                () -> BossResidueCatalog.extraGrantOnRoll(hunt, 100));

        Residue raid = BossResidueCatalog.byBossId("void_sovereign").orElseThrow(); // 0%
        assertFalse(BossResidueCatalog.extraGrantOnRoll(raid, 0));
        assertFalse(BossResidueCatalog.extraGrantOnRoll(raid, 50));
        assertFalse(BossResidueCatalog.extraGrantOnRoll(raid, 99));
    }

    @Test
    void 不正なResidue生成はIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                " ", "r1", "rf1", "名前", "精錬・名前", Category.HUNT, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                null, "r1", "rf1", "名前", "精錬・名前", Category.HUNT, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "r1", "rf1", "", "精錬・名前", Category.HUNT, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "r1", "rf1", "名前", "精錬・名前", Category.HUNT, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "r1", "rf1", "名前", "精錬・名前", Category.HUNT, 6, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "r1", "rf1", "名前", "精錬・名前", Category.HUNT, 1, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "r1", "rf1", "名前", "精錬・名前", Category.HUNT, 1, 0, 101));
    }

    @Test
    void remainingTodayは負の既付与数をクランプし上限境界を守る() {
        Residue huntCap3 = BossResidueCatalog.byBossId("nikillum").orElseThrow(); // dailyCap 3
        assertEquals(3, BossResidueCatalog.remainingToday(huntCap3, -1));
        assertEquals(3, BossResidueCatalog.remainingToday(huntCap3, Integer.MIN_VALUE));
        assertEquals(3, BossResidueCatalog.remainingToday(huntCap3, 0));
        assertEquals(2, BossResidueCatalog.remainingToday(huntCap3, 1));
        assertEquals(1, BossResidueCatalog.remainingToday(huntCap3, 2));
        assertEquals(0, BossResidueCatalog.remainingToday(huntCap3, 3));
        assertEquals(0, BossResidueCatalog.remainingToday(huntCap3, 4));
        assertEquals(0, BossResidueCatalog.remainingToday(huntCap3, Integer.MAX_VALUE));

        Residue huntCap2 = BossResidueCatalog.byBossId("ashvald").orElseThrow(); // dailyCap 2
        assertEquals(2, BossResidueCatalog.remainingToday(huntCap2, -1));
        assertEquals(2, BossResidueCatalog.remainingToday(huntCap2, Integer.MIN_VALUE));

        Residue raidCap0 = BossResidueCatalog.byBossId("iron_warden").orElseThrow(); // dailyCap 0
        assertEquals(Integer.MAX_VALUE, BossResidueCatalog.remainingToday(raidCap0, -1));
        assertEquals(Integer.MAX_VALUE,
                BossResidueCatalog.remainingToday(raidCap0, Integer.MIN_VALUE));
        assertEquals(Integer.MAX_VALUE, BossResidueCatalog.remainingToday(raidCap0, 0));
        assertEquals(Integer.MAX_VALUE,
                BossResidueCatalog.remainingToday(raidCap0, Integer.MAX_VALUE));
    }

    @Test
    void extraGrantOnRollレイド側の範囲外例外と範囲内false() {
        Residue raid = BossResidueCatalog.byBossId("forge_titan").orElseThrow(); // 0%
        for (int roll = 0; roll <= 99; roll++) {
            assertFalse(BossResidueCatalog.extraGrantOnRoll(raid, roll), "roll=" + roll);
        }
        assertThrows(IllegalArgumentException.class,
                () -> BossResidueCatalog.extraGrantOnRoll(raid, -1));
        assertThrows(IllegalArgumentException.class,
                () -> BossResidueCatalog.extraGrantOnRoll(raid, 100));
        assertThrows(IllegalArgumentException.class,
                () -> BossResidueCatalog.extraGrantOnRoll(raid, 101));

        Residue hunt = BossResidueCatalog.byBossId("nikillum").orElseThrow();
        assertThrows(IllegalArgumentException.class,
                () -> BossResidueCatalog.extraGrantOnRoll(hunt, 101));
    }

    @Test
    void Residueコンストラクタ追加検証とdailyCap上限許容() {
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", null, "rf1", "名前", "精錬・名前", Category.HUNT, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "  ", "rf1", "名前", "精錬・名前", Category.HUNT, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "r1", null, "名前", "精錬・名前", Category.HUNT, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "r1", " ", "名前", "精錬・名前", Category.HUNT, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "r1", "rf1", "名前", null, Category.HUNT, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "r1", "rf1", "名前", " ", Category.HUNT, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "r1", "rf1", "名前", "精錬・名前", null, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Residue(
                "b1", "r1", "rf1", "名前", "精錬・名前", Category.HUNT, 1, 0, -1));

        // dailyCap の Integer.MAX_VALUE は許容される（上限なしの極値として保持される）
        Residue maxCap = assertDoesNotThrow(() -> new Residue(
                "b1", "r1", "rf1", "名前", "精錬・名前", Category.HUNT, 1,
                Integer.MAX_VALUE, 0));
        assertEquals(Integer.MAX_VALUE, maxCap.dailyCap());
    }

    @Test
    void allは不変リスト() {
        assertThrows(UnsupportedOperationException.class,
                () -> BossResidueCatalog.all().add(BossResidueCatalog.all().get(0)));
        assertThrows(UnsupportedOperationException.class,
                () -> BossResidueCatalog.hunt().add(BossResidueCatalog.all().get(0)));
        assertThrows(UnsupportedOperationException.class,
                () -> BossResidueCatalog.raid().add(BossResidueCatalog.all().get(0)));
    }
}
