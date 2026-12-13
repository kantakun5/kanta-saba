package dev.fugu.paper.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.bridge.CoordinateShareService;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FuguCoordsExpansionTest {
    private static CoordinateShareService.ServerCoordinates coords(
            String displayWorld, String rawWorld, double x, double y, double z) {
        return new CoordinateShareService.ServerCoordinates(displayWorld, x, y, z, rawWorld);
    }

    @Test
    void approximateYIsEmptyAndLineOmitsY() {
        CoordinateShareService.ServerCoordinates approx =
                coords("Overworld", "world", 150.0, Double.NaN, -20.0);
        Optional<CoordinateShareService.ServerCoordinates> opt = Optional.of(approx);
        assertEquals("", FuguCoordsExpansion.formatPlaceholder(opt, "y"));
        assertEquals("150 -20", FuguCoordsExpansion.formatPlaceholder(opt, "line"));
        assertEquals("150", FuguCoordsExpansion.formatPlaceholder(opt, "x"));
        assertEquals("-20", FuguCoordsExpansion.formatPlaceholder(opt, "z"));
        assertEquals("Overworld", FuguCoordsExpansion.formatPlaceholder(opt, "world"));
    }

    @Test
    void finiteYIsFormatted() {
        Optional<CoordinateShareService.ServerCoordinates> opt =
                Optional.of(coords("Overworld", "world", 150.0, 64.0, -20.0));
        assertEquals("64", FuguCoordsExpansion.formatPlaceholder(opt, "y"));
        assertEquals("150 64 -20", FuguCoordsExpansion.formatPlaceholder(opt, "line"));
    }

    @Test
    void emptyCoordsReturnEmptyForEveryKnownPlaceholder() {
        Optional<CoordinateShareService.ServerCoordinates> empty = Optional.empty();
        for (String param : new String[] {"line", "tab", "world", "x", "y", "z"}) {
            assertEquals("", FuguCoordsExpansion.formatPlaceholder(empty, param), param);
        }
    }

    @Test
    void restrictedWorldViaRealServiceReturnsEmpty() {
        UUID playerUuid = UUID.fromString("44444444-4444-4444-4444-444444444444");
        CoordinateShareService service =
                new CoordinateShareService(
                        playerId -> Optional.of(coords("Overworld", "fugu_raid", 10.0, 64.0, 10.0)));
        // PUBLIC mode and a mapped-world filter that still excludes the raid world by default.
        Optional<CoordinateShareService.ServerCoordinates> tab =
                service.tabCoordinates(playerUuid.toString());
        assertTrue(tab.isEmpty(), "restricted world TAB coordinates must be empty");
        for (String param : new String[] {"line", "world", "x", "y", "z"}) {
            assertEquals("", FuguCoordsExpansion.formatPlaceholder(tab, param), param);
        }
    }

    @Test
    void unknownParamReturnsNullWhenCoordsPresent() {
        Optional<CoordinateShareService.ServerCoordinates> opt =
                Optional.of(coords("Overworld", "world", 1, 2, 3));
        assertNull(FuguCoordsExpansion.formatPlaceholder(opt, "nope"));
    }
}
