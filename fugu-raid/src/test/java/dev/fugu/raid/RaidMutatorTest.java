package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Unit tests for Tier 3 {@link RaidMutator} deterministic selection, labels, and bonuses. */
final class RaidMutatorTest {
    @Test
    void lowerTiersSelectNoMutatorsWhileTier3SelectsOneOrTwoDeterministically() {
        assertTrue(RaidMutator.selectForRun(RaidTier.TIER_1, 42L).isEmpty());
        assertTrue(RaidMutator.selectForRun(RaidTier.TIER_2, 42L).isEmpty());

        List<RaidMutator> first = RaidMutator.selectForRun(RaidTier.TIER_3, 42L);
        List<RaidMutator> second = RaidMutator.selectForRun(RaidTier.TIER_3, 42L);
        assertEquals(first, second, "same seed must produce identical mutators");
        assertTrue(first.size() >= 1 && first.size() <= 2);
        assertEquals(first.size(), new HashSet<>(first).size(), "selected mutators must be distinct");

        Set<RaidMutator> seen = new HashSet<>();
        for (long seed = 1L; seed <= 50L; seed++) {
            List<RaidMutator> picked = RaidMutator.selectForRun(RaidTier.TIER_3, seed);
            assertTrue(picked.size() >= 1 && picked.size() <= 2);
            seen.addAll(picked);
        }
        assertEquals(8, seen.size(), "all 8 mutators reachable across seeds");
    }

    @Test
    void labelsAndLootBonusMatchSpecification() {
        assertEquals("", RaidMutator.formatLabel(List.of()));
        assertEquals(
                "暗闇強化 / 敵迅速",
                RaidMutator.formatLabel(List.of(RaidMutator.SHADOW_VEIL, RaidMutator.FRENZY)));
        assertEquals(0.15, RaidMutator.SHADOW_VEIL.lootBonus(), 1e-9);
        assertEquals(0.20, RaidMutator.FRENZY.lootBonus(), 1e-9);
        assertEquals(0.25, RaidMutator.ELITE_SURGE.lootBonus(), 1e-9);
        assertEquals(0.20, RaidMutator.VOLATILE_FLOOR.lootBonus(), 1e-9);
        assertEquals(
                0.45,
                RaidMutator.bonusMultiplier(List.of(RaidMutator.FRENZY, RaidMutator.ELITE_SURGE)),
                1e-9);
    }
}
