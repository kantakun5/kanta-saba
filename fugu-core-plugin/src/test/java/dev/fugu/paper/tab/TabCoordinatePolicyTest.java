package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabState;
import org.junit.jupiter.api.Test;

/** B-134 ﾂｧ7.3 coordinate masking: public / approx100 / hidden and world safety. */
class TabCoordinatePolicyTest {
    private static final long NOW = 1_700_000_000_000L;

    private static TabCoordinatePolicy.Input input(
            boolean spectator,
            boolean vanished,
            boolean worldAllowed,
            TabCoordinatePolicy.Mode mode,
            double x,
            double y,
            double z) {
        return new TabCoordinatePolicy.Input(
                spectator, vanished, worldAllowed, mode, "world", x, y, z);
    }

    @Test
    void publicKeepsExistingPrecisionAndAddsTheWorldName() {
        TabFieldValue value =
                TabCoordinatePolicy.evaluate(
                        input(false, false, true, TabCoordinatePolicy.Mode.PUBLIC, 12.4, -30.2, 640.4),
                        NOW);
        assertEquals(TabFieldKind.COORDINATES, value.kind());
        assertEquals(TabState.VISIBLE, value.state());
        assertEquals("world 12 -30 640", value.textValue());
    }

    @Test
    void approximateFloorsEveryAxisToA100BlockCell() {
        TabFieldValue value =
                TabCoordinatePolicy.evaluate(
                        input(
                                false,
                                false,
                                true,
                                TabCoordinatePolicy.Mode.APPROXIMATE,
                                1250.7,
                                -30.2,
                                -1.0),
                        NOW);
        assertEquals(TabState.VISIBLE, value.state());
        assertEquals("world 1200 -100 -100", value.textValue());
        assertEquals(1200.0, TabCoordinatePolicy.cell100(1250.7));
    }

    @Test
    void negativeZeroIsNormalised() {
        TabFieldValue value =
                TabCoordinatePolicy.evaluate(
                        input(false, false, true, TabCoordinatePolicy.Mode.PUBLIC, -0.4, 0.4, 0.0),
                        NOW);
        assertEquals("world 0 0 0", value.textValue());
    }

    @Test
    void hiddenModeHasNoCoordinatesOrWorldName() {
        TabFieldValue value =
                TabCoordinatePolicy.evaluate(
                        input(false, false, true, TabCoordinatePolicy.Mode.HIDDEN, 1, 2, 3), NOW);
        assertEquals(TabState.HIDDEN, value.state());
        assertFalse(value.hasValue());
        assertTrue(value.text().isEmpty());
        assertTrue(value.number().isEmpty());
    }

    @Test
    void unlistedOrCustomWorldIsHiddenEvenWhenTheModeIsPublic() {
        TabFieldValue value =
                TabCoordinatePolicy.evaluate(
                        input(false, false, false, TabCoordinatePolicy.Mode.PUBLIC, 1, 2, 3), NOW);
        assertEquals(TabState.HIDDEN, value.state());
    }

    @Test
    void spectatorAndVanishAreHiddenAndConcealed() {
        assertTrue(TabCoordinatePolicy.concealed(true, false));
        assertTrue(TabCoordinatePolicy.concealed(false, true));
        assertFalse(TabCoordinatePolicy.concealed(false, false));
        assertEquals(
                TabState.HIDDEN,
                TabCoordinatePolicy.evaluate(
                                input(true, false, true, TabCoordinatePolicy.Mode.PUBLIC, 1, 2, 3),
                                NOW)
                        .state());
        assertEquals(
                TabState.HIDDEN,
                TabCoordinatePolicy.evaluate(
                                input(false, true, true, TabCoordinatePolicy.Mode.PUBLIC, 1, 2, 3),
                                NOW)
                        .state());
    }

    @Test
    void worldNameIsEscapedSoItCannotAddSeparatorsOrPlaceholders() {
        TabFieldValue value =
                TabCoordinatePolicy.evaluate(
                        new TabCoordinatePolicy.Input(
                                false,
                                false,
                                true,
                                TabCoordinatePolicy.Mode.PUBLIC,
                                "bad|name%",
                                1,
                                2,
                                3),
                        NOW);
        assertEquals("bad/name％ 1 2 3", value.textValue());
    }

    @Test
    void blankWorldNameIsHiddenInsteadOfShowingBareCoordinates() {
        TabFieldValue value =
                TabCoordinatePolicy.evaluate(
                        new TabCoordinatePolicy.Input(
                                false, false, true, TabCoordinatePolicy.Mode.PUBLIC, "  ", 1, 2, 3),
                        NOW);
        assertEquals(TabState.HIDDEN, value.state());
    }

    @Test
    void visibleTimestampsAreTheSnapshotTime() {
        TabFieldValue value =
                TabCoordinatePolicy.evaluate(
                        input(false, false, true, TabCoordinatePolicy.Mode.PUBLIC, 1, 2, 3), NOW);
        assertEquals(NOW, value.updatedAtEpochMs());
        assertTrue(value.isFresh(NOW + 500, 1_000));
        assertFalse(value.isFresh(NOW + 1_500, 1_000));
    }
}

