package dev.fugu.companion.fabric.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TabRowColumnsTest {
    @Test
    void parsesNameClassJobsAndCoordinates() {
        TabRowColumns.Columns columns =
                TabRowColumns.parse("Demo_Aoi   [ハンター] [農家 +1] [OW 1200 64 -800]");
        assertTrue(columns.ok());
        assertEquals("Demo_Aoi", columns.name());
        assertEquals("ハンター", columns.combatClass().text());
        assertEquals("農家 +1", columns.jobs().text());
        assertEquals("OW 1200 64 -800", columns.coordinates().text());
        assertTrue(columns.combatClass().bracketed());
    }

    @Test
    void missingFieldsStayEmptyAndDoNotFail() {
        TabRowColumns.Columns columns = TabRowColumns.parse("Demo_Aoi [ハンター]");
        assertTrue(columns.ok());
        assertEquals("Demo_Aoi", columns.name());
        assertEquals("ハンター", columns.combatClass().text());
        assertEquals("", columns.jobs().text());
        assertEquals("", columns.coordinates().text());
    }

    @Test
    void aRowWithoutBracketsFallsBack() {
        TabRowColumns.Columns columns = TabRowColumns.parse("fugubot1");
        assertFalse(columns.ok());
        assertEquals("fugubot1", columns.name());
    }

    @Test
    void paddedServerCellsAreTrimmed() {
        TabRowColumns.Columns columns =
                TabRowColumns.parse("Demo_Aoi         [Hunter  ] [Farmer +2  ] [OW 1 2 3]");
        assertEquals("Demo_Aoi", columns.name());
        assertEquals("Hunter", columns.combatClass().text());
        assertEquals("Farmer +2", columns.jobs().text());
    }

    @Test
    void literalColourCodesBetweenBracketsDoNotDropJobsOrCoordinates() {
        // R3: class drew, Jobs/coords vanished. Any stray `&x`/`§x` between fields used to stop the
        // scanner, so the scan now skips to the next '[' instead of requiring a plain space.
        TabRowColumns.Columns columns =
                TabRowColumns.parse("fugubot1 &8[&7—&8] &8[&7農家 +1&8] &8[&7world 10 64 -20&8]");
        assertTrue(columns.complete(), columns.toString());
        assertEquals("fugubot1", columns.name());
        assertEquals("—", columns.combatClass().text());
        assertEquals("農家 +1", columns.jobs().text());
        assertEquals("world 10 64 -20", columns.coordinates().text());
    }

    @Test
    void nonBreakingAndFullWidthSeparatorsAreTolerated() {
        TabRowColumns.Columns columns =
                TabRowColumns.parse("fugubot1\u00a0[—]\u3000[農家 +1]\u00a0[world 1 2 3]");
        assertTrue(columns.complete());
        assertEquals("fugubot1", columns.name());
        assertEquals("—", columns.combatClass().text());
        assertEquals("農家 +1", columns.jobs().text());
        assertEquals("world 1 2 3", columns.coordinates().text());
    }

    @Test
    void aPartialRowIsNotReportedAsComplete() {
        assertFalse(TabRowColumns.parse("fugubot1 [—]").complete());
        assertFalse(TabRowColumns.parse("fugubot1 [—] [農家 +1]").complete());
        assertTrue(TabRowColumns.parse("fugubot1 [—] [農家 +1] [w 1 2 3]").complete());
    }

    @Test
    void anEmptyStatusStillLeavesTheNameIntact() {
        TabRowColumns.Columns columns =
                TabRowColumns.parse("fugubot1        [][] [world 1 2 3]");
        assertTrue(columns.complete(), "empty brackets are still fields");
        assertEquals("fugubot1", columns.name());
        assertEquals("", columns.combatClass().text());
        assertEquals("world 1 2 3", columns.coordinates().text());
    }
}
