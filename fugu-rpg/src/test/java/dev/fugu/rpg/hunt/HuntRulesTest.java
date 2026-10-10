package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HuntRulesTest {
    @Test
    void onePlayerMeetsTemporaryMin() {
        assertTrue(HuntRules.enoughPlayers(1, 1));
        assertFalse(HuntRules.enoughPlayers(0, 1));
        assertFalse(HuntRules.enoughPlayers(2, 3));
        assertTrue(HuntRules.enoughPlayers(3, 3));
    }

    @Test
    void majorityIsStrict() {
        assertTrue(HuntRules.majority(1, 1));
        assertFalse(HuntRules.majority(1, 2));
        assertTrue(HuntRules.majority(2, 2));
        assertFalse(HuntRules.majority(2, 4));
        assertTrue(HuntRules.majority(3, 4));
    }

    @Test
    void settlementSkipsAfkAndPicksStableMvp() {
        UUID a = UUID.fromString("00000000-0000-0000-0000-00000000000a");
        UUID b = UUID.fromString("00000000-0000-0000-0000-00000000000b");
        HuntSettlement.Result r =
                HuntSettlement.settle(
                        List.of(
                                new HuntSettlement.Participant(a, 10.0, 0, 20_000, 5_000),
                                new HuntSettlement.Participant(b, 50.0, 8, 1_000, 5_000)),
                        70_000L,
                        60_000L,
                        30_000L);
        assertEquals(List.of(a), r.eligible());
        assertEquals(a, r.damageMvp().orElseThrow());
        assertTrue(r.supportMvp().isEmpty());
    }
}
