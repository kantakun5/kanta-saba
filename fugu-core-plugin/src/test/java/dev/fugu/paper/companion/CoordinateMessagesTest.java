package dev.fugu.paper.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.companion.bridge.CoordinateShareService;
import org.junit.jupiter.api.Test;

class CoordinateMessagesTest {
    @Test
    void tabLineOmitsYWhenNaN() {
        CoordinateShareService.ServerCoordinates approx =
                new CoordinateShareService.ServerCoordinates("world", 150.0, Double.NaN, -20.0);
        assertEquals("150 -20", CoordinateMessages.tabLine(approx));
    }

    @Test
    void tabLineKeepsYWhenFinite() {
        CoordinateShareService.ServerCoordinates exact =
                new CoordinateShareService.ServerCoordinates("world", 150.0, 64.0, -20.0);
        assertEquals("150 64 -20", CoordinateMessages.tabLine(exact));
    }
}
