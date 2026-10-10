package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RainbowMobLootTest {
    @Test
    void baseTicketAlwaysGranted() {
        assertEquals(1, RainbowMobLoot.ticketCount(0, () -> 0.0));
    }

    @Test
    void lootingRollsCanAddExtras() {
        AtomicInteger seq = new AtomicInteger();
        assertEquals(
                2,
                RainbowMobLoot.ticketCount(
                        3,
                        () -> {
                            int n = seq.getAndIncrement();
                            return n == 0 ? 0.1 : n == 1 ? 0.6 : 0.9;
                        }));
    }
}
