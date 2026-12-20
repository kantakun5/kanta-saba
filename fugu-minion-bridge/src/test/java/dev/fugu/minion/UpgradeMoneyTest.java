package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class UpgradeMoneyTest {

    @Test
    void scheduleMatchesFrozenValues() {
        assertTrue(UpgradeMoney.matchesSchedule(UpgradeMoney.SCHEDULE_MAJOR.clone()));
        assertEquals(1_000.0, UpgradeMoney.expectedForLevel(2));
        assertEquals(5_000_000.0, UpgradeMoney.expectedForLevel(10));
    }

    @Test
    void scheduleRejectsDeviations() {
        double[] zeroed = UpgradeMoney.SCHEDULE_MAJOR.clone();
        zeroed[0] = 0.0;
        assertFalse(UpgradeMoney.matchesSchedule(zeroed));
        double[] offByOne = UpgradeMoney.SCHEDULE_MAJOR.clone();
        offByOne[8] = 5_000_001.0;
        assertFalse(UpgradeMoney.matchesSchedule(offByOne));
        assertFalse(UpgradeMoney.matchesSchedule(new double[8]));
        assertFalse(UpgradeMoney.matchesSchedule(null));
        double[] nan = UpgradeMoney.SCHEDULE_MAJOR.clone();
        nan[3] = Double.NaN;
        assertFalse(UpgradeMoney.matchesSchedule(nan));
    }

    @Test
    void majorToMinorExact() {
        assertEquals(100_000L, UpgradeMoney.majorToMinor(1_000.0, 2).orElseThrow());
        assertEquals(500_000_000L, UpgradeMoney.majorToMinor(5_000_000.0, 2).orElseThrow());
        assertEquals(1_000L, UpgradeMoney.majorToMinor(1_000.0, 0).orElseThrow());
        assertEquals(0L, UpgradeMoney.majorToMinor(0.0, 2).orElseThrow());
    }

    @Test
    void majorToMinorRejectsBadInputs() {
        assertTrue(UpgradeMoney.majorToMinor(1.5, 2).isEmpty());
        assertTrue(UpgradeMoney.majorToMinor(-100.0, 2).isEmpty());
        assertTrue(UpgradeMoney.majorToMinor(100.0, 10).isEmpty());
        assertTrue(UpgradeMoney.majorToMinor(100.0, -1).isEmpty());
        assertTrue(UpgradeMoney.majorToMinor(Double.NaN, 2).isEmpty());
        assertTrue(UpgradeMoney.majorToMinor(Double.POSITIVE_INFINITY, 2).isEmpty());
        assertTrue(UpgradeMoney.majorToMinor(9.0e18, 9).isEmpty());
        assertEquals(9, Arrays.stream(UpgradeMoney.SCHEDULE_MAJOR).toArray().length);
    }
}
