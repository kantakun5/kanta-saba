package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossStanceRules;
import dev.fugu.api.combat.BossStanceTracker;
import dev.fugu.api.combat.BossStanceTuning;
import dev.fugu.api.combat.BossStanceView;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class HuntStanceMathTest {

    @Test
    void behindWhenFacingDotAttackerIsNegative() {
        // facing +Z, attacker behind (-Z side)
        assertTrue(HuntStanceMath.isBehind(0, 1, 0, -5));
        assertTrue(HuntStanceMath.isBehind(1, 0, -2, 0.1));
        // front / side / zero vectors are not behind
        assertFalse(HuntStanceMath.isBehind(0, 1, 0, 5));
        assertFalse(HuntStanceMath.isBehind(0, 1, 5, 0));
        assertFalse(HuntStanceMath.isBehind(0, 0, 0, -5));
        assertFalse(HuntStanceMath.isBehind(0, 1, 0, 0));
        assertFalse(HuntStanceMath.isBehind(Double.NaN, 1, 0, -5));
    }

    @Test
    void ashvaldProgressMapsRemainingStanceToBuildup() {
        assertEquals(0.0d, HuntStanceMath.ashvaldProgress(100, 100), 1.0e-9d);
        assertEquals(50.0d, HuntStanceMath.ashvaldProgress(50, 100), 1.0e-9d);
        assertEquals(100.0d, HuntStanceMath.ashvaldProgress(0, 120), 1.0e-9d);
        assertEquals(50.0d, HuntStanceMath.ashvaldProgress(60, 120), 1.0e-9d);
        assertEquals(0.0d, HuntStanceMath.ashvaldProgress(10, 0), 1.0e-9d);
        assertEquals(0.0d, HuntStanceMath.ashvaldProgress(Double.NaN, 100), 1.0e-9d);
    }

    @Test
    void ashvaldViewIsDisplayOnlyNatureWithBrokenUntil() {
        long nowNanos = 5_000_000_000L;
        BossStanceView view = HuntStanceMath.ashvaldView("ashvald", 0, 100, true, 1_500L, nowNanos);
        assertEquals("ashvald", view.bossId());
        assertEquals(BossElement.NATURE, view.weakness());
        assertTrue(view.displayOnly());
        assertTrue(view.broken());
        assertEquals(100.0d, view.progress(), 1.0e-9d);
        assertEquals(nowNanos + 1_500_000_000L, view.brokenUntilNanos());
        assertEquals(1_500L, view.remainingBrokenMs(nowNanos));

        BossStanceView idle = HuntStanceMath.ashvaldView("ashvald", 100, 100, false, 0L, nowNanos);
        assertFalse(idle.broken());
        assertEquals(0L, idle.brokenUntilNanos());
        assertEquals(0.0d, idle.progress(), 1.0e-9d);
    }

    @Test
    void tuningDefaultsWhenConfigMissingAllKeys() {
        BossStanceTuning tuning = HuntStanceMath.tuningFromConfig(new YamlConfiguration());
        assertEquals(BossStanceTuning.defaults(), tuning);
        assertEquals(2.0d, tuning.gainNormal(), 1.0e-9d);
        assertEquals(4.0d, tuning.gainWeak(), 1.0e-9d);
        assertEquals(12.0d, tuning.gainJustDodge(), 1.0e-9d);
        assertEquals(12.0d, tuning.gainCounter(), 1.0e-9d);
        assertEquals(25.0d, tuning.gainPartBreak(), 1.0e-9d);
        assertEquals(3_000L, tuning.breakDurationMs());
        assertEquals(1.5d, tuning.breakDamageMultiplier(), 1.0e-9d);
        assertEquals(20_000L, tuning.lockDurationMs());
        assertEquals(BossStanceTuning.defaults(), HuntStanceMath.tuningFromConfig(null));
    }

    @Test
    void tuningReadsConfigAndClampsInvalidValuesViaCore() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("hunt.stance.gain-normal", 3.0d);
        config.set("hunt.stance.gain-weak", 999.0d);
        config.set("hunt.stance.gain-just-dodge", -5.0d);
        config.set("hunt.stance.break-duration-ms", 0L);
        config.set("hunt.stance.break-damage-multiplier", Double.NaN);
        BossStanceTuning tuning = HuntStanceMath.tuningFromConfig(config);
        assertEquals(3.0d, tuning.gainNormal(), 1.0e-9d);
        assertEquals(100.0d, tuning.gainWeak(), 1.0e-9d);
        // 負値は既定 12 へ戻る（コアのクランプ）。
        assertEquals(BossStanceRules.GAIN_JUST_DODGE, tuning.gainJustDodge(), 1.0e-9d);
        assertEquals(BossStanceRules.BREAK_DURATION_MS, tuning.breakDurationMs());
        assertEquals(BossStanceRules.BREAK_DAMAGE_MULTIPLIER, tuning.breakDamageMultiplier(), 1.0e-9d);
    }

    @Test
    void gainDebugLineMatchesLiveContract() {
        BossStanceTracker tracker = new BossStanceTracker();
        BossStanceTracker.GainResult hit = tracker.applyHit(false, 1.0, 1_000L);
        assertEquals(
                "stance boss=nikillum event=gain kind=NORMAL weak=false requested=2.0 gained=2.0 gauge=2.0 breakStarted=false blocked=false",
                HuntStanceMath.gainDebugLine("nikillum", BossStanceTracker.GainKind.NORMAL, false, hit));

        BossStanceTracker.GainResult weak = tracker.applyHit(true, 1.0, 1_000L);
        assertEquals(
                "stance boss=nikillum event=gain kind=WEAK weak=true requested=4.0 gained=4.0 gauge=6.0 breakStarted=false blocked=false",
                HuntStanceMath.gainDebugLine("nikillum", BossStanceTracker.GainKind.WEAK, true, weak));

        assertEquals(
                "stance boss=chogath event=break_end gauge=0",
                HuntStanceMath.breakEndDebugLine("chogath"));
        assertEquals(
                "stance boss=chogath event=lock_end gauge=0",
                HuntStanceMath.lockEndDebugLine("chogath"));
        assertEquals(
                "deepening boss=ignis_rex event=lava_cooled floor=2",
                HuntStanceMath.deepeningDebugLine("ignis_rex", "lava_cooled", "floor=2"));
    }

    @Test
    void blockedGainDuringBreakStillFormatsAsBlocked() {
        BossStanceTuning tuning =
                BossStanceTuning.of(100.0, 100.0, 12.0, 12.0, 25.0, 3_000L, 1.5, 20_000L);
        BossStanceTracker tracker = new BossStanceTracker(tuning);
        tracker.applyHit(false, 1.0, 0L);
        BossStanceTracker.GainResult blocked = tracker.applyHit(false, 1.0, 100L);
        String line =
                HuntStanceMath.gainDebugLine(
                        "nikillum", BossStanceTracker.GainKind.NORMAL, false, blocked);
        assertTrue(line.contains("event=gain"), line);
        assertTrue(line.contains("gained=0.0"), line);
        assertTrue(line.contains("blocked=true"), line);
    }

    @Test
    void allKindsHaveWeaknessLoreLineForGuiAndLobby() {
        // HuntGui / ロビーは HuntKitKind.weaknessLoreLine() を共用するため全ボス分を固定する。
        for (HuntKitKind kind : HuntKitKind.values()) {
            String line = kind.weaknessLoreLine();
            assertTrue(line.startsWith("・弱点: "), kind.id() + ": " + line);
            assertTrue(line.contains(kind.weaknessDisplayJa()), kind.id() + ": " + line);
            assertTrue(kind.weaknessElement() != null, kind.id());
        }
        assertTrue(HuntKitKind.NIKILLUM.weaknessLoreLine().contains("体勢蓄積×2"));
        assertTrue(HuntKitKind.ASHVALD.weaknessLoreLine().contains("自然"));
    }

    @Test
    void kitKindWeaknessHelpersMatchCatalog() {
        assertEquals(BossElement.LIGHTNING, HuntKitKind.NIKILLUM.weaknessElement());
        assertEquals("雷", HuntKitKind.NIKILLUM.weaknessDisplayJa());
        assertTrue(HuntKitKind.NIKILLUM.weaknessLoreLine().contains("弱点: 雷"));
        assertEquals(BossElement.LIGHT, HuntKitKind.CHOGATH.weaknessElement());
        assertEquals(BossElement.ICE, HuntKitKind.IGNIS_REX.weaknessElement());
        assertEquals(BossElement.FIRE, HuntKitKind.GLACIES_MECH.weaknessElement());
        assertEquals(BossElement.NATURE, HuntKitKind.ASHVALD.weaknessElement());
        assertTrue(HuntKitKind.ASHVALD.weaknessLoreLine().contains("弱点: 自然"));
    }
}
