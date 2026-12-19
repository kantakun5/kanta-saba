package dev.fugu.life.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class LifePayoutCalculatorTest {
    @Test
    void levelAndMainBps() {
        assertEquals(10_000, LifePayoutCalculator.levelBps(1));
        assertEquals(15_880, LifePayoutCalculator.levelBps(50));
        assertEquals(21_880, LifePayoutCalculator.levelBps(100));
        assertEquals(12_000, LifePayoutCalculator.mainBps(true));
        assertEquals(10_000, LifePayoutCalculator.mainBps(false));
        assertThrows(IllegalArgumentException.class, () -> LifePayoutCalculator.levelBps(0));
    }

    @Test
    void coinMainBpsSeparatedFromXpBps() {
        // B-284: coin multiplier unchanged (main 12,000 / non-main 10,000);
        // work-XP multiplier halves non-main only (main 12,000 / non-main 5,000).
        assertEquals(12_000, LifePayoutCalculator.MAIN_BPS);
        assertEquals(10_000, LifePayoutCalculator.NON_MAIN_BPS);
        assertEquals(5_000, LifePayoutCalculator.NON_MAIN_XP_BPS);
        assertEquals(12_000, LifePayoutCalculator.xpBps(true));
        assertEquals(5_000, LifePayoutCalculator.xpBps(false));
        assertEquals(10_000, LifePayoutCalculator.mainBps(false));
    }

    @Test
    void tokyoTwoAmBusinessDay() {
        assertEquals(LocalDate.of(2026, 12, 13),
                LifePayoutCalculator.businessDay(Instant.parse("2026-12-13T16:59:59.999Z"))); // 01:59:59.999 JST
        assertEquals(LocalDate.of(2026, 12, 14),
                LifePayoutCalculator.businessDay(Instant.parse("2026-12-13T17:00:00.000Z"))); // 02:00:00.000 JST
        assertEquals("2026-12-13", LifePayoutCalculator.dayKey(Instant.parse("2026-12-13T16:59:59.999Z")));
        assertEquals("2026-12-14", LifePayoutCalculator.dayKey(Instant.parse("2026-12-13T17:00:00.000Z")));
        Instant rollover = LifePayoutCalculator.nextRollover(Instant.parse("2026-12-13T16:59:59.999Z"));
        assertEquals(Instant.parse("2026-12-13T17:00:00.000Z"), rollover);
        assertEquals("2026-12-14", LifePayoutCalculator.dayKey(rollover));
        assertEquals(Instant.parse("2026-12-13T17:00:00.000Z"),
                LifePayoutCalculator.businessDayStart(LocalDate.of(2026, 12, 14)));
        assertEquals(100_000L, LifePayoutCalculator.PAID_MAIN_SWITCH_MINOR);
        assertTrue(LifePayoutCalculator.isValidDayKey("2024-02-29"));
        assertFalse(LifePayoutCalculator.isValidDayKey("2026-02-30"));
        assertFalse(LifePayoutCalculator.isValidDayKey("2026-13-01"));
        assertFalse(LifePayoutCalculator.isValidDayKey("2026-2-3"));
    }

    @Test
    void weekKeyMondayTwoAmBoundary() {
        // 2026-12-14 is a Monday; 2026-12-07 is the previous Monday.
        // Sunday 2026-12-13 23:00 JST belongs to the week of Monday 2026-12-07.
        assertEquals("2026-12-07", LifePayoutCalculator.weekKey(Instant.parse("2026-12-13T14:00:00Z")));
        // Monday 01:59:59 JST is still the previous business week.
        assertEquals("2026-12-07", LifePayoutCalculator.weekKey(Instant.parse("2026-12-13T16:59:59Z")));
        // Monday 02:00:00 JST starts the new week.
        assertEquals("2026-12-14", LifePayoutCalculator.weekKey(Instant.parse("2026-12-13T17:00:00Z")));
        // Monday daytime and the following Sunday stay in the same week.
        assertEquals("2026-12-14", LifePayoutCalculator.weekKey(Instant.parse("2026-12-14T03:00:00Z")));
        // Sunday 2026-12-20 23:00 JST is the last day of the week of Monday 2026-12-14.
        assertEquals("2026-12-14", LifePayoutCalculator.weekKey(Instant.parse("2026-12-20T14:00:00Z")));
        assertEquals("2026-12-14", LifePayoutCalculator.weekKey(Instant.parse("2026-12-20T16:59:59Z")));
        // The next Monday 02:00 JST rolls over.
        assertEquals("2026-12-21", LifePayoutCalculator.weekKey(Instant.parse("2026-12-20T17:00:00Z")));

        assertTrue(LifePayoutCalculator.isValidWeekKey("2026-12-14")); // Monday
        assertTrue(LifePayoutCalculator.isValidWeekKey("2026-12-07")); // previous Monday
        assertFalse(LifePayoutCalculator.isValidWeekKey("2026-12-13")); // Sunday
        assertFalse(LifePayoutCalculator.isValidWeekKey("2026-12-15")); // Tuesday
        assertFalse(LifePayoutCalculator.isValidWeekKey("2026-02-30")); // not a real date
        assertFalse(LifePayoutCalculator.isValidWeekKey("2026-13-07")); // month out of range
        assertFalse(LifePayoutCalculator.isValidWeekKey("2026-2-3"));
        assertFalse(LifePayoutCalculator.isValidWeekKey(null));
        assertFalse(LifePayoutCalculator.isValidWeekKey(""));
    }

    @Test
    void countTimesUnitSpecExample() {
        // Non-main (B-284): coin stays 100% (6,000), work XP is halved (80 -> 40).
        LifePayoutCalculator.WorkEventResult result = LifePayoutCalculator.calculateWorkEvent(
                600L, 8L, 10, 64, 1, false, 0L, 0L, 0L);
        assertEquals(6_000L, result.totalBaseMinor());
        assertEquals(6_000L, result.payoutMinor());
        assertEquals(80L, result.totalBaseXp());
        assertEquals(40L, result.gainedXp());
        assertEquals(0L, result.payoutCarryRem());
        assertEquals(0L, result.xpCarryRem());
    }

    @Test
    void mainWorkEventKeepsPlus20PercentCoinAndXp() {
        LifePayoutCalculator.WorkEventResult result = LifePayoutCalculator.calculateWorkEvent(
                600L, 8L, 10, 64, 1, true, 0L, 0L, 0L);
        assertEquals(7_200L, result.payoutMinor());
        assertEquals(96L, result.gainedXp());
        assertEquals(0L, result.xpCarryRem());
    }

    @Test
    void countValidation() {
        assertThrows(IllegalArgumentException.class,
                () -> LifePayoutCalculator.calculateWorkEvent(600L, 8L, 0, 64, 1, false, 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> LifePayoutCalculator.calculateWorkEvent(600L, 8L, 65, 64, 1, false, 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> LifePayoutCalculator.calculateWorkEvent(-1L, 8L, 1, 64, 1, false, 0L, 0L, 0L));
    }

    @Test
    void decayBoundary600SpecExample() {
        // W = 590C (5.9e12 scaled), D = 30C (0.3e12): x1=10C, x2=20C -> 20C = 2000 minor.
        // totalBaseMinor 3,000 at lv1 non-main gives D = 3000*10000*10000 = 3e11 scaled = 3,000 minor = 30C.
        LifePayoutCalculator.PayoutResult result = LifePayoutCalculator.calculatePayout(
                3_000L, 1, false, 5_900_000_000_000L, 0L);
        assertEquals(2_000L, result.payoutMinor());
        assertEquals(0L, result.payoutCarryRem());
    }

    @Test
    void decayBoundary1000SpecExample() {
        // W = 990C, D = 30C: x2=10C at 50%, x3=20C at 20% -> 5C + 4C = 9C = 900 minor.
        LifePayoutCalculator.PayoutResult result = LifePayoutCalculator.calculatePayout(
                3_000L, 1, false, 9_900_000_000_000L, 0L);
        assertEquals(900L, result.payoutMinor());
        assertEquals(0L, result.payoutCarryRem());
    }

    @Test
    void lv100MainStoneCarrySequence() {
        LifePayoutCalculator.PayoutResult first = LifePayoutCalculator.calculatePayout(
                300L, 100, true, 0L, 0L);
        assertEquals(787L, first.payoutMinor());
        assertEquals(680_000_000_000L, first.payoutCarryRem());

        LifePayoutCalculator.PayoutResult second = LifePayoutCalculator.calculatePayout(
                300L, 100, true, 0L, first.payoutCarryRem());
        assertEquals(788L, second.payoutMinor());
        assertEquals(360_000_000_000L, second.payoutCarryRem());
    }

    @Test
    void zeroMinorSkipAccumulatesCarry() {
        // baseMinor=1, Lv1 non-main, W >= 1000C: segment rate 2000bps.
        // D = 1 * 10000 * 10000 = 1e8; weighted per event = 1e8 * 2000 = 2e11; /1e12.
        long carry = 0L;
        long w = 10_000_000_000_000L;
        for (int i = 1; i <= 4; i++) {
            LifePayoutCalculator.PayoutResult result =
                    LifePayoutCalculator.calculatePayout(1L, 1, false, w, carry);
            assertEquals(0L, result.payoutMinor(), "event " + i);
            carry = result.payoutCarryRem();
            w += 100_000_000L;
        }
        LifePayoutCalculator.PayoutResult fifth =
                LifePayoutCalculator.calculatePayout(1L, 1, false, w, carry);
        assertEquals(1L, fifth.payoutMinor());
        assertEquals(0L, fifth.payoutCarryRem());
    }

    @Test
    void workXpCarrySpecExample() {
        long carry = 0L;
        long totalGained = 0L;
        long[] expected = {4L, 5L, 5L, 5L, 5L};
        for (int i = 0; i < 5; i++) {
            LifePayoutCalculator.WorkXpResult result =
                    LifePayoutCalculator.calculateWorkXp(4L, true, carry);
            assertEquals(expected[i], result.gainedXp(), "event " + (i + 1));
            carry = result.xpCarryRem();
            totalGained += result.gainedXp();
        }
        assertEquals(24L, totalGained);
        assertEquals(0L, carry);
    }

    @Test
    void nonMainWorkXpHalvedWithCarry() {
        // B-284: base 3 XP at 5,000 bps. Event 1: (3*5,000+0) -> gained 1, carry 5,000.
        // Event 2: (15,000+5,000) -> gained 2, carry 0. Sequence 1,2,1,2 (total 6, final carry 0).
        long[] expected = {1L, 2L, 1L, 2L};
        long carry = 0L;
        long totalGained = 0L;
        for (int i = 0; i < expected.length; i++) {
            LifePayoutCalculator.WorkXpResult result =
                    LifePayoutCalculator.calculateWorkXp(3L, false, carry);
            assertEquals(expected[i], result.gainedXp(), "event " + (i + 1));
            carry = result.xpCarryRem();
            totalGained += result.gainedXp();
        }
        assertEquals(6L, totalGained);
        assertEquals(0L, carry);
        // Single-event halves: 4 XP -> 2, 5 XP -> 2 with 5,000 remainder.
        assertEquals(2L, LifePayoutCalculator.calculateWorkXp(4L, false, 0L).gainedXp());
        LifePayoutCalculator.WorkXpResult five = LifePayoutCalculator.calculateWorkXp(5L, false, 0L);
        assertEquals(2L, five.gainedXp());
        assertEquals(5_000L, five.xpCarryRem());
        // Main is unchanged at +20%: 4 XP -> 4 remainder 8,000, then 5 (see carry test above).
        assertEquals(12_000, LifePayoutCalculator.xpBps(true));
    }

    @Test
    void questRewardsSumTo10000C() {
        assertEquals(100_000L, LifePayoutCalculator.questRewardMinor(0));
        assertEquals(250_000L, LifePayoutCalculator.questRewardMinor(1));
        assertEquals(400_000L, LifePayoutCalculator.questRewardMinor(2));
        assertEquals(250_000L, LifePayoutCalculator.QUEST_BONUS_REWARD_MINOR);
        long gross = LifePayoutCalculator.questRewardMinor(0)
                + LifePayoutCalculator.questRewardMinor(1)
                + LifePayoutCalculator.questRewardMinor(2)
                + LifePayoutCalculator.QUEST_BONUS_REWARD_MINOR;
        assertEquals(1_000_000L, gross); // 10,000 C
        assertEquals(500L, LifePayoutCalculator.QUEST_BONUS_REWARD_XP);
    }

    @Test
    void milestoneRewards() {
        assertEquals(150_000L, LifePayoutCalculator.milestoneRewardMinor(10));
        assertEquals(350_000L, LifePayoutCalculator.milestoneRewardMinor(25));
        assertEquals(700_000L, LifePayoutCalculator.milestoneRewardMinor(40));
        assertEquals(1_200_000L, LifePayoutCalculator.milestoneRewardMinor(60));
        assertEquals(2_000_000L, LifePayoutCalculator.milestoneRewardMinor(80));
        assertEquals(3_500_000L, LifePayoutCalculator.milestoneRewardMinor(100));
        assertThrows(IllegalArgumentException.class, () -> LifePayoutCalculator.milestoneRewardMinor(11));
    }

    @Test
    void mainOnlyMilestoneLevelRule() {
        assertTrue(LifePayoutCalculator.isMainOnlyMilestoneLevel(60));
        assertTrue(LifePayoutCalculator.isMainOnlyMilestoneLevel(80));
        assertTrue(LifePayoutCalculator.isMainOnlyMilestoneLevel(100));
        for (int level : new int[] {0, 1, 10, 25, 40, 59, 61, 79, 81, 99, 101, -1}) {
            assertFalse(LifePayoutCalculator.isMainOnlyMilestoneLevel(level), "level=" + level);
        }
    }

    @Test
    void milestoneAllowedForJobRule() {
        // Lv10/25/40: every job (main or not).
        for (int level : new int[] {10, 25, 40}) {
            assertTrue(LifePayoutCalculator.isMilestoneAllowedForJob(level, true), "level=" + level);
            assertTrue(LifePayoutCalculator.isMilestoneAllowedForJob(level, false), "level=" + level);
        }
        // Lv60/80/100: main only.
        for (int level : new int[] {60, 80, 100}) {
            assertTrue(LifePayoutCalculator.isMilestoneAllowedForJob(level, true), "level=" + level);
            assertFalse(LifePayoutCalculator.isMilestoneAllowedForJob(level, false), "level=" + level);
        }
        // Non-milestone levels: never allowed (and never throw).
        for (int level : new int[] {0, 1, 11, 59, 61, 101, -1}) {
            assertFalse(LifePayoutCalculator.isMilestoneAllowedForJob(level, true), "level=" + level);
            assertFalse(LifePayoutCalculator.isMilestoneAllowedForJob(level, false), "level=" + level);
        }
    }

    @Test
    void progressiveTaxSpecExample() {
        // Already collected 15,000C, quest total 10,000C -> tax 500C, net 9,500C, treasury/burn 250C each.
        LifePayoutCalculator.TaxBreakdown result = LifePayoutCalculator.applyTax(1_500_000L, 1_000_000L);
        assertEquals(1_000_000L, result.grossMinor());
        assertEquals(50_000L, result.taxDeltaMinor());
        assertEquals(950_000L, result.netMinor());
        assertEquals(25_000L, result.treasuryMinor());
        assertEquals(25_000L, result.burnMinor());
    }

    @Test
    void zeroNetSpecExample() {
        LifePayoutCalculator.TaxBreakdown result = LifePayoutCalculator.applyTax(1_500_039L, 1L);
        assertEquals(1L, result.taxDeltaMinor());
        assertEquals(0L, result.netMinor());
        assertEquals(1L, result.treasuryMinor());
        assertEquals(0L, result.burnMinor());
        assertTrue(result.isZeroNet());
    }

    @Test
    void cumulativeTaxBracketFloors() {
        assertEquals(0L, LifePayoutCalculator.cumulativeTaxMinor(0L));
        assertEquals(0L, LifePayoutCalculator.cumulativeTaxMinor(1_500_000L));
        assertEquals(0L, LifePayoutCalculator.cumulativeTaxMinor(1_500_019L));
        assertEquals(1L, LifePayoutCalculator.cumulativeTaxMinor(1_500_020L));
        assertEquals(175_000L, LifePayoutCalculator.cumulativeTaxMinor(5_000_000L));
        assertEquals(175_000L, LifePayoutCalculator.cumulativeTaxMinor(5_000_009L));
        assertEquals(175_001L, LifePayoutCalculator.cumulativeTaxMinor(5_000_010L));
        // Crossing the 50k boundary with a single 1-minor payout yields 1 minor of tax.
        assertEquals(1L, LifePayoutCalculator.taxOnPayoutMinor(4_999_999L, 1L));
        assertEquals(0L, LifePayoutCalculator.taxOnPayoutMinor(5_000_000L, 9L));
        assertEquals(1L, LifePayoutCalculator.taxOnPayoutMinor(5_000_009L, 1L));
        assertEquals(2L, LifePayoutCalculator.taxOnPayoutMinor(4_999_999L, 11L));
    }

    @Test
    void treasuryCumulativeDeltaConverges() {
        // One-minor taxes at 50% must alternate treasury 0,1,0,1 via the cumulative delta.
        long taxBefore = 1L; // cumulative tax after first 1-minor tax
        assertEquals(0L, LifePayoutCalculator.treasuryOnDeltaMinor(0L, 1L, 5_000));
        assertEquals(1L, LifePayoutCalculator.treasuryOnDeltaMinor(taxBefore, 1L, 5_000));
        assertEquals(0L, LifePayoutCalculator.treasuryOnDeltaMinor(2L, 1L, 5_000));
        assertEquals(1L, LifePayoutCalculator.treasuryOnDeltaMinor(3L, 1L, 5_000));
        assertEquals(2L, LifePayoutCalculator.treasuryMinor(5L, 5_000));
        assertEquals(0L, LifePayoutCalculator.treasuryMinor(1L, 5_000));
    }

    @Test
    void taxTierBoundaries() {
        assertEquals(0, LifePayoutCalculator.taxTier(0L));
        assertEquals(0, LifePayoutCalculator.taxTier(1_500_000L));
        assertEquals(1, LifePayoutCalculator.taxTier(1_500_001L));
        assertEquals(1, LifePayoutCalculator.taxTier(5_000_000L));
        assertEquals(2, LifePayoutCalculator.taxTier(5_000_001L));
    }

    @Test
    void taxBreakdownInvariantRejectsInconsistentParts() {
        assertThrows(IllegalArgumentException.class,
                () -> new LifePayoutCalculator.TaxBreakdown(100L, 90L, 5L, 5L, 0L));
    }
}
