package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class TraderRestockServiceTest {
    @Test
    void dayKeyRollsAtTwoAmTokyo() {
        assertEquals(
                "2026-11-02",
                TraderRestockService.dayKey(Instant.parse("2026-11-02T16:59:59Z")));
        assertEquals(
                "2026-11-03",
                TraderRestockService.dayKey(Instant.parse("2026-11-02T17:00:00Z")));
        assertEquals(
                "2026-11-02",
                TraderRestockService.dayKey(Instant.parse("2026-11-02T05:00:00Z")));
    }
}
