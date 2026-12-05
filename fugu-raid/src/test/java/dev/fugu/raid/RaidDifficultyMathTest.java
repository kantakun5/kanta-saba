package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Unit tests for Wave 2A difficulty scaling math and {@link RaidMobRole} rules. */
final class RaidDifficultyMathTest {
    @Test
    void partyScaleAndAttackScaleFollowExactMultipliers() {
        assertEquals(1.00, RaidDifficultyMath.partyScale(1), 1e-9);
        assertEquals(1.55, RaidDifficultyMath.partyScale(2), 1e-9);
        assertEquals(2.10, RaidDifficultyMath.partyScale(3), 1e-9);
        assertEquals(2.65, RaidDifficultyMath.partyScale(4), 1e-9);

        assertEquals(1.00, RaidDifficultyMath.partyAttackScale(1), 1e-9);
        assertEquals(1.10, RaidDifficultyMath.partyAttackScale(2), 1e-9);
        assertEquals(1.20, RaidDifficultyMath.partyAttackScale(3), 1e-9);
        assertEquals(1.30, RaidDifficultyMath.partyAttackScale(4), 1e-9);
    }

    @Test
    void allArchetypesLandInsideTierHpAndAttackBandsAndScaleWithPartySize() {
        for (RaidTier tier : RaidTier.values()) {
            double bossSolo = RaidDifficultyMath.bossMaxHp(tier, 1);
            assertEquals(tier.soloBossHp(), bossSolo, 1e-9);
            assertEquals(Math.round(tier.soloBossHp() * 2.65), RaidDifficultyMath.bossMaxHp(tier, 4), 1e-9);

            for (RaidMobArchetype archetype : RaidMobArchetype.values()) {
                double hp = RaidDifficultyMath.mobMaxHp(archetype, tier, 1);
                double atk = RaidDifficultyMath.mobAttackDamage(archetype, tier, 1);
                if (archetype.elite()) {
                    assertTrue(
                            hp >= RaidDifficultyMath.eliteMinHp(tier)
                                    && hp <= RaidDifficultyMath.eliteMaxHp(tier),
                            tier + " elite HP out of range for " + archetype + ": " + hp);
                } else {
                    assertTrue(
                            hp >= RaidDifficultyMath.mobMinHp(tier)
                                    && hp <= RaidDifficultyMath.mobMaxHp(tier),
                            tier + " mob HP out of range for " + archetype + ": " + hp);
                }
                assertTrue(
                        atk >= RaidDifficultyMath.atkMin(tier)
                                && atk <= RaidDifficultyMath.atkMax(tier),
                        tier + " atk out of range for " + archetype + ": " + atk);

                double hp4 = RaidDifficultyMath.mobMaxHp(archetype, tier, 4);
                double atk4 = RaidDifficultyMath.mobAttackDamage(archetype, tier, 4);
                assertTrue(hp4 > hp * 2.5, "4-player HP must scale with 2.65x");
                assertTrue(atk4 > atk, "4-player atk must scale up (+30%)");
            }
        }
    }

    @Test
    void allFiveMobRolesAssignedAndAlarmScoutTimingAndCapWorkDeterministically() {
        Set<RaidMobRole> seenRoles = EnumSet.noneOf(RaidMobRole.class);
        for (RaidMobArchetype archetype : RaidMobArchetype.values()) {
            seenRoles.add(archetype.role());
        }
        assertEquals(EnumSet.allOf(RaidMobRole.class), seenRoles, "all 5 roles must be mapped");
        assertEquals(0.45, RaidMobRole.VANGUARD.knockbackResistance(), 1e-9);

        long t0 = 1_000_000_000L;
        // Before 6 seconds: false
        assertFalse(
                RaidMobService.shouldTriggerAlarm(
                        RaidMobRole.ALARM_SCOUT,
                        true,
                        t0,
                        t0 + 5_999_999_999L,
                        false,
                        0,
                        RaidMobService.MAX_REINFORCEMENTS_PER_RUN));
        // At 6 seconds: true
        assertTrue(
                RaidMobService.shouldTriggerAlarm(
                        RaidMobRole.ALARM_SCOUT,
                        true,
                        t0,
                        t0 + 6_000_000_000L,
                        false,
                        0,
                        RaidMobService.MAX_REINFORCEMENTS_PER_RUN));
        // Already triggered or at cap or dead -> false
        assertFalse(
                RaidMobService.shouldTriggerAlarm(
                        RaidMobRole.ALARM_SCOUT,
                        true,
                        t0,
                        t0 + 7_000_000_000L,
                        true,
                        0,
                        RaidMobService.MAX_REINFORCEMENTS_PER_RUN));
        assertFalse(
                RaidMobService.shouldTriggerAlarm(
                        RaidMobRole.ALARM_SCOUT,
                        true,
                        t0,
                        t0 + 7_000_000_000L,
                        false,
                        RaidMobService.MAX_REINFORCEMENTS_PER_RUN,
                        RaidMobService.MAX_REINFORCEMENTS_PER_RUN));
        assertFalse(
                RaidMobService.shouldTriggerAlarm(
                        RaidMobRole.ALARM_SCOUT,
                        false,
                        t0,
                        t0 + 7_000_000_000L,
                        false,
                        0,
                        RaidMobService.MAX_REINFORCEMENTS_PER_RUN));
        assertFalse(
                RaidMobService.shouldTriggerAlarm(
                        RaidMobRole.VANGUARD,
                        true,
                        t0,
                        t0 + 10_000_000_000L,
                        false,
                        0,
                        RaidMobService.MAX_REINFORCEMENTS_PER_RUN));
    }
}
