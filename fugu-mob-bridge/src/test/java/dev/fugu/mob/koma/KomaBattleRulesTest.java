package dev.fugu.mob.koma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class KomaBattleRulesTest {
    @Test
    void participantNormalizesWeightAndBlankMvpLabel() {
        UUID id = UUID.randomUUID();
        KomaParticipant low = new KomaParticipant(id, "Alice", 0.01, "   ");
        assertEquals(0.1, low.weight());
        assertNull(low.mvpLabel());

        KomaParticipant nan = new KomaParticipant(id, " ", Double.NaN, "MVP");
        assertEquals(0.1, nan.weight());
        assertEquals("MVP", nan.mvpLabel());
        assertEquals(id.toString().substring(0, 8), nan.playerName());
    }

    @Test
    void entryDefensivelyCopiesLoreLines() {
        List<String> mutable = new ArrayList<>(List.of("line1"));
        KomaEntry entry =
                new KomaEntry(
                        "e1", KomaTier.GRAND, "Prize", null, null, 100, 1, null, 0, 0, false, mutable);
        mutable.add("line2");
        assertEquals(List.of("line1"), entry.loreLines());
        assertThrows(UnsupportedOperationException.class, () -> entry.loreLines().add("x"));

        KomaEntry nullLore =
                new KomaEntry("e2", null, null, null, null, -5, -1, null, -3, -2, false, null);
        assertEquals(KomaTier.SMALL, nullLore.tier());
        assertEquals(List.of(), nullLore.loreLines());
        assertEquals(0, nullLore.coins());
    }

    @Test
    void assignUnselectedPrioritizesUnoccupiedSlots() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        List<KomaEntry> entries =
                List.of(
                        new KomaEntry("a", KomaTier.GRAND, "A", null, null, 0, 0, null, 0, 0, false, null),
                        new KomaEntry("b", KomaTier.MEDIUM, "B", null, null, 0, 0, null, 0, 0, false, null),
                        new KomaEntry("c", KomaTier.SMALL, "C", null, null, 0, 0, null, 0, 0, false, null));

        Map<UUID, String> assigned =
                KomaBattleRules.assignUnselected(
                        List.of(p1, p2, p3),
                        Map.of(p1, "b"),
                        Set.of(),
                        entries);
        assertEquals("b", assigned.get(p1));
        assertEquals("a", assigned.get(p2));
        assertEquals("c", assigned.get(p3));
    }

    @Test
    void assignUnselectedReplacesConfirmedOrInvalidChoice() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        List<KomaEntry> entries =
                List.of(
                        new KomaEntry("a", KomaTier.GRAND, "A", null, null, 0, 0, null, 0, 0, false, null),
                        new KomaEntry("b", KomaTier.MEDIUM, "B", null, null, 0, 0, null, 0, 0, false, null));

        Map<UUID, String> assigned =
                KomaBattleRules.assignUnselected(
                        List.of(p1, p2),
                        Map.of(p1, "a", p2, "nonexistent"),
                        Set.of("a"),
                        entries);
        assertEquals("b", assigned.get(p1));
        assertEquals("b", assigned.get(p2));
    }

    @Test
    void rollEliminationOrderRespectsMvpWeightAndCoversAllContenders() {
        UUID mvpId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        List<KomaParticipant> contenders =
                List.of(
                        new KomaParticipant(mvpId, "MVP", 1.25, "MVP"),
                        new KomaParticipant(otherId, "Other", 1.0, null));
        SplittableRandom rng = new SplittableRandom(42L);
        int mvpWins = 0;
        int trials = 10_000;
        for (int i = 0; i < trials; i++) {
            List<UUID> order = KomaBattleRules.rollEliminationOrder(contenders, rng);
            assertEquals(2, order.size());
            assertEquals(Set.of(mvpId, otherId), new HashSet<>(order));
            if (mvpId.equals(order.get(order.size() - 1))) {
                mvpWins++;
            }
        }
        double rate = mvpWins / (double) trials;
        // Expected 1.25 / 2.25 ≈ 0.5556
        assertTrue(rate > 0.53 && rate < 0.58, "MVP win rate out of expected band: " + rate);
    }

    @Test
    void boardSizingAndBonusRulesMatchSpec() {
        assertEquals(0, KomaBattleRules.multiBonusPercent(1));
        assertEquals(10, KomaBattleRules.multiBonusPercent(2));
        assertEquals(20, KomaBattleRules.multiBonusPercent(3));
        assertEquals(35, KomaBattleRules.multiBonusPercent(4));
        assertEquals(35, KomaBattleRules.multiBonusPercent(8));

        assertEquals(3, KomaBattleRules.totalEntryCount(1, true));
        assertEquals(4, KomaBattleRules.totalEntryCount(4, false));
        assertEquals(2, KomaBattleRules.maxGrandSlots(5, false));
        assertEquals(1, KomaBattleRules.maxGrandSlots(1, true));
    }
}
