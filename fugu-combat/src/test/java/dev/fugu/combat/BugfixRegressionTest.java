package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatProtocolCodec;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.CooldownMath;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.HunterTiers;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.junit.jupiter.api.Test;

final class BugfixRegressionTest {
    @Test
    void combatDamageListenerRunsAtHighPriorityAndUses1800msComboWindow() throws Exception {
        var method = CombatDamageListener.class.getMethod("onDamage", EntityDamageByEntityEvent.class);
        var annotation = method.getAnnotation(org.bukkit.event.EventHandler.class);
        assertEquals(EventPriority.HIGH, annotation.priority());
        assertTrue(annotation.ignoreCancelled());
        assertEquals(1800L, CombatDamageListener.COMBO_WINDOW_MS);
    }

    @Test
    void deadStatsExposeCappedHelpersAndCastSpeedScaling() {
        CombatStats stats =
                CombatStats.of(
                        List.of(
                                new SkillItem(
                                        HunterSkills.RAIN,
                                        5,
                                        Rarity.LEGENDARY,
                                        3,
                                        Map.of(
                                                StatKey.SKILL_RANGE, 9,
                                                StatKey.CAST_SPEED, 80,
                                                StatKey.CC_RESIST, 95,
                                                StatKey.SOUL_DAMAGE, 30,
                                                StatKey.ELEMENT_DAMAGE, 15,
                                                StatKey.HEALING, 40))));

        assertEquals(6.0, stats.effectiveSkillRangeBonus(), 0.0001);
        assertEquals(2.1, stats.effectiveAoeBonus(), 0.0001);
        assertEquals(50, stats.effectiveCastSpeedCapPercent());
        assertEquals(75, stats.effectiveCcResistPercent());
        assertEquals(30, stats.soulDamagePercent());
        assertEquals(15, stats.elementDamagePercent());
        assertEquals(40, stats.healingPercent());

        assertEquals(0.5, CooldownMath.castSpeedScale(90), 0.0001);
        assertEquals(1_000L, CooldownMath.scaleByCastSpeedMillis(2_000L, 50));
        assertEquals(5L, CooldownMath.scaleTicks(10L, 50));
    }

    @Test
    void preservesCrossbowBaseCompatAndModeToggle() {
        assertEquals(9.0, SkillService.crossbowBase(), 0.0001);
        assertEquals(CombatMode.COMBAT, CombatMode.LIFE.toggled());
        assertEquals(CombatMode.LIFE, CombatMode.COMBAT.toggled());
        assertFalse(HunterSkills.ult().element().isBlank());
        assertTrue(HunterSkills.ult().soulCost() > 0);
    }

    @Test
    void deduplicatesSameSkillAcrossMultipleSlots() {
        SkillItem copy =
                new SkillItem(
                        HunterSkills.RAPID,
                        5,
                        Rarity.LEGENDARY,
                        3,
                        Map.of(StatKey.DAMAGE, 9, StatKey.CRIT_CHANCE, 6),
                        true);
        List<SkillItem> deduped =
                CombatStatsService.deduplicateSkills(List.of(copy, copy, copy, copy, copy, copy));
        assertEquals(1, deduped.size());
        CombatStats stats = CombatStats.of(deduped);
        assertEquals(9, stats.damagePercent());
        assertEquals(6, stats.critChancePercent());
    }

    @Test
    void higherScoreSkillOverridesPinnedLowRarityItem() {
        SkillItem pinnedCommon =
                new SkillItem(HunterSkills.RAPID, 1, Rarity.COMMON, 0, Map.of());
        SkillItem droppedLegendary =
                new SkillItem(
                        HunterSkills.RAPID,
                        5,
                        Rarity.LEGENDARY,
                        3,
                        Map.of(StatKey.DAMAGE, 9));
        SkillItem picked = CombatStatsService.pickHigherScore(pinnedCommon, droppedLegendary);
        assertNotNull(picked);
        assertEquals(Rarity.LEGENDARY, picked.rarity());
        assertEquals(5, picked.level());
        // If pinned is already equal or better, keep pinned.
        assertEquals(
                droppedLegendary,
                CombatStatsService.pickHigherScore(droppedLegendary, pinnedCommon));
    }

    @Test
    void strongerMarkIsNotDowngradedByWeakerMark() {
        long now = 10_000L;
        HunterTiers.MarkState strong =
                new HunterTiers.MarkState(now + 15_000L, 3, true); // 30% bonus
        HunterTiers.MarkState afterRapid =
                HunterTiers.mergeMark(strong, now + 1_000L, 10_000L, 0, false); // 15% bonus
        assertEquals(strong, afterRapid);

        // Equal bonus keeps the longer expiry.
        HunterTiers.MarkState basicShort = new HunterTiers.MarkState(now + 3_000L, 0, false);
        HunterTiers.MarkState extended =
                HunterTiers.mergeMark(basicShort, now + 1_000L, 10_000L, 0, false);
        assertEquals(now + 11_000L, extended.expiryMillis());

        // Stronger mark upgrades existing weaker mark.
        HunterTiers.MarkState upgraded =
                HunterTiers.mergeMark(basicShort, now + 1_000L, 10_000L, 3, true);
        assertEquals(3, upgraded.tier());
        assertTrue(upgraded.evolved());
    }

    @Test
    void c2sValidationRejectsUnknownActionsAndEnforcesRateLimit() {
        assertFalse(CombatProtocolCodec.isValidAction(""));
        assertFalse(CombatProtocolCodec.isValidAction("ADMIN:OP"));
        assertFalse(CombatProtocolCodec.isValidAction("SKILL:6"));
        assertTrue(CombatProtocolCodec.isValidAction("SKILL:0"));
        assertTrue(CombatProtocolCodec.isValidAction("DODGE"));

        CombatProtocolCodec.C2sRateLimiter limiter = new CombatProtocolCodec.C2sRateLimiter();
        UUID playerId = UUID.randomUUID();
        assertTrue(limiter.allow(playerId, 1_000L));
        // Too soon (< 40ms interval)
        assertFalse(limiter.allow(playerId, 1_020L));
        // Send 19 more spaced by 45ms -> 20 total within 1000ms window
        long t = 1_000L;
        for (int i = 1; i < 20; i++) {
            t += 45L;
            assertTrue(limiter.allow(playerId, t), "message " + i + " should be allowed");
        }
        // 21st within 1000ms window is rejected
        assertFalse(limiter.allow(playerId, t + 45L));
        // After window expires, allowed again
        assertTrue(limiter.allow(playerId, 2_100L));
        limiter.remove(playerId);
    }
}
