package dev.fugu.api.summary;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class LifeKindTest {
    @Test
    void fiveKindsStayInTheLockedOrder() {
        assertEquals(
                java.util.List.of(
                        LifeKind.TICKET,
                        LifeKind.GACHA_RARE,
                        LifeKind.ACHIEVEMENT,
                        LifeKind.AUCTION_WON,
                        LifeKind.CRAFT_EPIC),
                java.util.List.of(LifeKind.values()));
    }
}
