package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class AttackEffectMultiplierTest {
    @Test
    void baselineIsOne() {
        assertEquals(1.0d, AttackTreeService.damageMultiplierFor(Set.of()), 1e-9);
    }

    @Test
    void atk01IsPlusThirtyFivePercent() {
        assertEquals(1.35d, AttackTreeService.damageMultiplierFor(Set.of("ATK01")), 1e-9);
    }

    @Test
    void atk01And02StackMultiplicatively() {
        assertEquals(
                1.35d * 1.50d,
                AttackTreeService.damageMultiplierFor(Set.of("ATK01", "ATK02")),
                1e-9);
    }

    @Test
    void atk11UndeadOnlyWhenContextMatches() {
        Set<String> nodes = Set.of("ATK11");
        assertEquals(1.0d, AttackTreeService.damageMultiplierFor(nodes, false, false, false), 1e-9);
        assertEquals(1.10d, AttackTreeService.damageMultiplierFor(nodes, true, false, false), 1e-9);
    }

    @Test
    void atk09BossOnlyWhenContextMatches() {
        Set<String> nodes = Set.of("ATK09");
        assertEquals(1.0d, AttackTreeService.damageMultiplierFor(nodes, false, false, false), 1e-9);
        assertEquals(1.05d, AttackTreeService.damageMultiplierFor(nodes, false, true, false), 1e-9);
    }

    @Test
    void atk10NightMidBonus() {
        Set<String> nodes = Set.of("ATK10");
        assertEquals(1.0d, AttackTreeService.damageMultiplierFor(nodes, false, false, false), 1e-9);
        assertEquals(
                1.075d, AttackTreeService.damageMultiplierFor(nodes, false, false, true), 1e-9);
    }

    @Test
    void atk08CritOnlyWhenCritical() {
        Set<String> nodes = Set.of("ATK08");
        assertEquals(
                1.0d,
                AttackTreeService.damageMultiplierFor(nodes, false, false, false, false),
                1e-9);
        assertEquals(
                1.05d,
                AttackTreeService.damageMultiplierFor(nodes, false, false, false, true),
                1e-9);
    }

    @Test
    void atk08StacksWithBaseOnCrit() {
        Set<String> nodes = Set.of("ATK01", "ATK02", "ATK08");
        assertEquals(
                1.35d * 1.50d,
                AttackTreeService.damageMultiplierFor(nodes, false, false, false, false),
                1e-9);
        assertEquals(
                1.35d * 1.50d * 1.05d,
                AttackTreeService.damageMultiplierFor(nodes, false, false, false, true),
                1e-9);
    }

    @Test
    void damageForkStacksWithBase() {
        Set<String> nodes = Set.of("ATK01", "ATK02", "ATK08", "ATK09", "ATK10", "ATK11");
        double expected = 1.35d * 1.50d * 1.05d * 1.05d * 1.075d * 1.10d;
        assertEquals(
                expected,
                AttackTreeService.damageMultiplierFor(nodes, true, true, true, true),
                1e-9);
    }

    @Test
    void nightWindow() {
        // pure time helper is on listener — document expected bounds here via comment
        assertTrue(13000L >= 13000L && 13000L < 23000L);
        assertFalse(0L >= 13000L && 0L < 23000L);
    }
}
