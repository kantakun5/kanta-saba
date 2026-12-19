package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatStateSnapshot.TargetSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-275 Lane B3 HUD 補助テスト: TARGET_BAR 弱点・体勢表示の純 Java ヘルパと矩形互換。
 * 描画はサーバー値のみを使い、弱点も体勢も無い場合は従来表示と同一になる契約を固定する。
 */
class BossWaveBHudTest {

    private static TargetSnapshot target(String weakness, double stance, double stanceMax,
            boolean broken, long staggerMs, long lockedMs) {
        return new TargetSnapshot(true, "Boss", 80.0, 100.0, 5.0, true, List.of(),
                weakness, stance, stanceMax, broken, staggerMs, lockedMs);
    }

    @Test
    void targetBarBaseSizeUnchanged() {
        // レイアウトエディタ互換: 既存矩形サイズは変えない
        assertEquals(192, CombatHudOverlay.measureTargetBarBase()[0]);
        assertEquals(35, CombatHudOverlay.measureTargetBarBase()[1]);
        assertEquals(192, CombatHudOverlay.TARGET_BAR_BASE_W);
        assertEquals(35, CombatHudOverlay.TARGET_BAR_BASE_H);
    }

    @Test
    void stanceInfoPresenceMatchesLegacyRenderingGate() {
        assertFalse(CombatHudOverlay.hasBossStanceInfo(TargetSnapshot.EMPTY));
        assertFalse(CombatHudOverlay.hasBossStanceInfo(
                new TargetSnapshot(true, "X", 1.0, 2.0, 0.0, false, List.of())));
        assertFalse(CombatHudOverlay.hasBossStanceInfo(null));
        assertTrue(CombatHudOverlay.hasBossStanceInfo(target("LIGHTNING", 0.0, 0.0, false, 0L, 0L)));
        assertTrue(CombatHudOverlay.hasBossStanceInfo(target("", 10.0, 100.0, false, 0L, 0L)));
    }

    @Test
    void stanceRatioClampsAndHandlesMissingMax() {
        assertEquals(0.42, CombatHudOverlay.bossStanceRatio(target("LIGHTNING", 42.0, 100.0, false, 0L, 0L)), 1.0e-9);
        assertEquals(1.0, CombatHudOverlay.bossStanceRatio(target("", 150.0, 100.0, false, 0L, 0L)), 1.0e-9);
        assertEquals(0.0, CombatHudOverlay.bossStanceRatio(target("", 10.0, 0.0, false, 0L, 0L)), 1.0e-9);
        assertEquals(0.0, CombatHudOverlay.bossStanceRatio(null), 1.0e-9);
        // 崩し中はゲージ満タン表示（サーバー送信値 stance/stanceMax の比率のまま）
        assertEquals(1.0, CombatHudOverlay.bossStanceRatio(target("ICE", 100.0, 100.0, true, 3000L, 0L)), 1.0e-9);
    }

    @Test
    void weaknessLabelUsesJapaneseDisplayNames() {
        assertEquals("", CombatHudOverlay.bossWeaknessLabelJa(""));
        assertEquals("", CombatHudOverlay.bossWeaknessLabelJa(null));
        assertEquals("弱点 炎", CombatHudOverlay.bossWeaknessLabelJa("FIRE"));
        assertEquals("弱点 氷", CombatHudOverlay.bossWeaknessLabelJa("ICE"));
        assertEquals("弱点 雷", CombatHudOverlay.bossWeaknessLabelJa("LIGHTNING"));
        assertEquals("弱点 自然", CombatHudOverlay.bossWeaknessLabelJa("NATURE"));
        assertEquals("弱点 光", CombatHudOverlay.bossWeaknessLabelJa("LIGHT"));
        assertEquals("弱点 闇", CombatHudOverlay.bossWeaknessLabelJa("DARK"));
        assertEquals("弱点 雷", CombatHudOverlay.bossWeaknessLabelJa("lightning"));
        assertEquals("弱点 UNKNOWNX", CombatHudOverlay.bossWeaknessLabelJa("UNKNOWNX"));
    }

    @Test
    void elementColorsAreDistinctAndFallbackIsNeutral() {
        int fire = CombatHudOverlay.bossElementColorArgb("FIRE");
        int ice = CombatHudOverlay.bossElementColorArgb("ICE");
        int lightning = CombatHudOverlay.bossElementColorArgb("LIGHTNING");
        int nature = CombatHudOverlay.bossElementColorArgb("NATURE");
        int light = CombatHudOverlay.bossElementColorArgb("LIGHT");
        int dark = CombatHudOverlay.bossElementColorArgb("DARK");
        assertNotEquals(fire, ice);
        assertNotEquals(ice, lightning);
        assertNotEquals(lightning, nature);
        assertNotEquals(nature, light);
        assertNotEquals(light, dark);
        assertEquals(CombatHudOverlay.bossElementColorArgb(""), CombatHudOverlay.bossElementColorArgb("UNKNOWNX"));
        assertEquals(CombatHudOverlay.bossElementColorArgb(null), CombatHudOverlay.bossElementColorArgb("UNKNOWNX"));
    }

    @Test
    void stanceStatusLabelUsesServerRemainTimesOnly() {
        assertEquals("", CombatHudOverlay.bossStanceStatusLabel(target("ICE", 10.0, 100.0, false, 0L, 0L)));
        assertEquals("崩し中 3.0秒", CombatHudOverlay.bossStanceStatusLabel(target("ICE", 100.0, 100.0, true, 3000L, 0L)));
        assertEquals("崩し中 2.5秒", CombatHudOverlay.bossStanceStatusLabel(target("ICE", 100.0, 100.0, true, 2500L, 0L)));
        assertEquals("崩し中", CombatHudOverlay.bossStanceStatusLabel(target("ICE", 100.0, 100.0, true, 0L, 0L)));
        assertEquals("体勢ロック中 12.3秒", CombatHudOverlay.bossStanceStatusLabel(target("ICE", 0.0, 100.0, false, 0L, 12300L)));
        // 崩し中がロックより優先される
        assertEquals("崩し中 1.0秒", CombatHudOverlay.bossStanceStatusLabel(target("ICE", 100.0, 100.0, true, 1000L, 5000L)));
        assertEquals("", CombatHudOverlay.bossStanceStatusLabel(null));
    }

    @Test
    void stanceBarColorPrefersBrokenThenLockedThenElement() {
        int broken = CombatHudOverlay.bossStanceBarColorArgb(target("ICE", 100.0, 100.0, true, 1000L, 0L));
        int locked = CombatHudOverlay.bossStanceBarColorArgb(target("ICE", 0.0, 100.0, false, 0L, 5000L));
        int normal = CombatHudOverlay.bossStanceBarColorArgb(target("ICE", 10.0, 100.0, false, 0L, 0L));
        assertEquals(0xFFFFD84D, broken);
        assertNotEquals(broken, locked);
        assertEquals(CombatHudOverlay.bossElementColorArgb("ICE"), normal);
        assertNotEquals(normal, locked);
    }
}
