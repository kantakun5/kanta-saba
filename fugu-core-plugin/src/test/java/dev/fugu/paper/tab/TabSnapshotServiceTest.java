package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.fugu.companion.bridge.CoordinateShareService;
import org.junit.jupiter.api.Test;

/**
 * Snapshot row publication rules: the public world name fed to co-op is only published when the
 * player's own coordinate visibility is PUBLIC/APPROXIMATE in an allow-listed NORMAL world.
 */
class TabSnapshotServiceTest {

    @Test
    void visibilityModesMapOntoCoordinateModes() {
        assertEquals(
                TabCoordinatePolicy.Mode.PUBLIC,
                TabSnapshotService.modeOf(CoordinateShareService.Visibility.PUBLIC));
        assertEquals(
                TabCoordinatePolicy.Mode.APPROXIMATE,
                TabSnapshotService.modeOf(CoordinateShareService.Visibility.APPROXIMATE));
        assertEquals(
                TabCoordinatePolicy.Mode.HIDDEN,
                TabSnapshotService.modeOf(CoordinateShareService.Visibility.HIDDEN));
        assertEquals(
                TabCoordinatePolicy.Mode.HIDDEN,
                TabSnapshotService.modeOf(CoordinateShareService.Visibility.PARTY));
        assertEquals(TabCoordinatePolicy.Mode.HIDDEN, TabSnapshotService.modeOf(null));
    }

    @Test
    void publicWorldNameRequiresVisibleModeAllowedWorldAndNonConcealed() {
        assertEquals(
                "world",
                TabSnapshotService.publicWorldName(
                        false, true, TabCoordinatePolicy.Mode.PUBLIC, "world"));
        assertEquals(
                "world",
                TabSnapshotService.publicWorldName(
                        false, true, TabCoordinatePolicy.Mode.APPROXIMATE, "world"));
        assertNull(
                TabSnapshotService.publicWorldName(
                        false, true, TabCoordinatePolicy.Mode.HIDDEN, "world"));
        assertNull(
                TabSnapshotService.publicWorldName(
                        false,
                        true,
                        TabSnapshotService.modeOf(CoordinateShareService.Visibility.PARTY),
                        "world"));
        assertNull(
                TabSnapshotService.publicWorldName(
                        true, true, TabCoordinatePolicy.Mode.PUBLIC, "world"));
        assertNull(
                TabSnapshotService.publicWorldName(
                        false, false, TabCoordinatePolicy.Mode.PUBLIC, "world"));
    }
}
