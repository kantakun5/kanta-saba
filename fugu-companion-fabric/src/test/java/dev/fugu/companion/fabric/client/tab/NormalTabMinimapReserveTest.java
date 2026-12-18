package dev.fugu.companion.fabric.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.tab.NormalTabLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-215R: the top-right B-242c minimap HUD must not cover the normal TAB header/footer right
 * side. {@link NormalTabHudRenderer#reservedRightForMinimap} turns the live minimap rect into a
 * reserved right width, which the 11-arg {@link NormalTabLayout#compute} then keeps clear of.
 */
class NormalTabMinimapReserveTest {
    private static final Path NORMAL_TAB_RENDERER =
            Path.of(
                    "src/client/java/dev/fugu/companion/fabric/client/tab/NormalTabHudRenderer.java");

    // Same base size MinimapHudOverlay.measureBaseSize() reports (112x114).
    private static final int MINIMAP_BASE_W = 112;
    private static final int MINIMAP_BASE_H = 114;

    @Test
    void topRightMinimapReservesRightWidthAndPanelDoesNotIntersectIt() {
        ScreenRect minimap =
                CombatHudLayout.computeRect(
                        640, 360, MINIMAP_BASE_W, MINIMAP_BASE_H, HudPart.MINIMAP_HUD.defaultConfig());
        assertTrue(minimap.y() < 200, "default minimap is top-placed, was y=" + minimap.y());
        assertTrue(
                minimap.x() + minimap.width() > 640 / 2,
                "default minimap occupies the right side");

        int reservedRight = NormalTabHudRenderer.reservedRightForMinimap(640, minimap, true);
        assertEquals(Math.max(0, 640 - minimap.x() + 8), reservedRight);
        assertTrue(reservedRight > 0, "top-right minimap must reserve right width");

        // Legacy (no reservation) panel would reach into the minimap column.
        NormalTabLayout.Layout legacy =
                NormalTabLayout.compute(640, 360, 6, 44, 28, false, 120, 60, 80, 120);
        assertTrue(
                legacy.panelRight() > minimap.x(),
                "pre-fix centred panel overlapped the minimap, right="
                        + legacy.panelRight()
                        + " minimapX="
                        + minimap.x());

        NormalTabLayout.Layout layout =
                NormalTabLayout.compute(
                        640, 360, 6, 44, 28, false, 120, 60, 80, 120, reservedRight);
        assertTrue(
                layout.panelRight() <= minimap.x() - 8,
                "reserved panel must end left of the minimap, right="
                        + layout.panelRight()
                        + " minimapX="
                        + minimap.x());
        assertFalse(
                rectsIntersect(layout, minimap), "normal TAB panel must not intersect minimap");
        assertTrue(layout.panelX() >= 0 && layout.panelRight() <= 640);
    }

    @Test
    void scaledTopRightMinimapStillReservesAndClears() {
        HudPartConfig scaled = new HudPartConfig(1.30f, 0.95f, 0.992f, 0.014f);
        ScreenRect minimap =
                CombatHudLayout.computeRect(640, 360, MINIMAP_BASE_W, MINIMAP_BASE_H, scaled);

        int reservedRight = NormalTabHudRenderer.reservedRightForMinimap(640, minimap, true);
        assertEquals(Math.max(0, 640 - minimap.x() + 8), reservedRight);
        assertTrue(reservedRight > 0);

        NormalTabLayout.Layout layout =
                NormalTabLayout.compute(
                        640, 360, 6, 44, 28, false, 120, 60, 80, 120, reservedRight);
        assertTrue(layout.panelRight() <= minimap.x() - 8);
        assertFalse(rectsIntersect(layout, minimap));
    }

    @Test
    void hiddenBottomOrLeftMinimapKeepsLegacyCentredLayout() {
        ScreenRect topRight =
                CombatHudLayout.computeRect(
                        640, 360, MINIMAP_BASE_W, MINIMAP_BASE_H, HudPart.MINIMAP_HUD.defaultConfig());

        // Hidden minimap: no reservation even at the top-right default position.
        assertEquals(0, NormalTabHudRenderer.reservedRightForMinimap(640, topRight, false));
        // Null / degenerate rects are safe.
        assertEquals(0, NormalTabHudRenderer.reservedRightForMinimap(640, null, true));

        // Bottom-placed minimap (y >= 200): no reservation, layout identical to the 10-arg legacy.
        ScreenRect bottom =
                CombatHudLayout.computeRect(
                        640,
                        360,
                        MINIMAP_BASE_W,
                        MINIMAP_BASE_H,
                        new HudPartConfig(1.00f, 0.95f, 0.992f, 1.00f));
        assertTrue(bottom.y() >= 200, "bottom minimap y must be >= 200, was " + bottom.y());
        assertEquals(0, NormalTabHudRenderer.reservedRightForMinimap(640, bottom, true));

        // Left-top minimap: a right-edge reservation cannot help, so keep the legacy layout.
        ScreenRect leftTop =
                CombatHudLayout.computeRect(
                        640,
                        360,
                        MINIMAP_BASE_W,
                        MINIMAP_BASE_H,
                        new HudPartConfig(1.00f, 0.95f, 0.000f, 0.014f));
        assertEquals(0, NormalTabHudRenderer.reservedRightForMinimap(640, leftTop, true));

        NormalTabLayout.Layout legacy =
                NormalTabLayout.compute(640, 360, 6, 44, 28, false, 120, 60, 80, 120);
        NormalTabLayout.Layout withZeroReserve =
                NormalTabLayout.compute(640, 360, 6, 44, 28, false, 120, 60, 80, 120, 0);
        assertEquals(legacy.panelX(), withZeroReserve.panelX());
        assertEquals(legacy.panelWidth(), withZeroReserve.panelWidth());
        assertEquals(legacy.panelRight(), withZeroReserve.panelRight());
    }

    @Test
    void rendererPassesMinimapReservedRightToLayoutWithoutIo() throws IOException {
        String source = Files.readString(NORMAL_TAB_RENDERER);

        // Live minimap rect is derived from the same settings/layout APIs as MinimapHudOverlay.
        assertTrue(
                source.contains("MapClientSettings.get().minimapVisible()"),
                "minimap visibility must gate the reservation");
        assertTrue(
                source.contains("CombatClientSettings.get().hudLayout(CombatHudLayout.HudPart.MINIMAP_HUD)"),
                "minimap HUD part config must be read");
        assertTrue(
                source.contains("MinimapHudOverlay.measureBaseSize()"),
                "minimap base size (112x114) must come from MinimapHudOverlay");
        assertTrue(
                source.contains("CombatHudLayout.computeRect("),
                "minimap rect must use CombatHudLayout.computeRect");

        // render() must pass the computed reservedRight into the 11-arg compute call.
        int layoutStart = source.indexOf("NormalTabLayout.Layout layout =");
        int paintStart = source.indexOf("paintPanel(", layoutStart);
        assertTrue(layoutStart >= 0 && paintStart > layoutStart, "layout call site must exist");
        String callSite = source.substring(layoutStart, paintStart);
        assertTrue(callSite.contains("NormalTabLayout.compute("), "layout must be computed in render");
        assertTrue(callSite.contains("reservedRight"), "reservedRight must be passed to compute");
        assertTrue(
                source.contains("resolveMinimapReservedRight(safeScreenWidth, screenHeight)"),
                "render must resolve the reservation from the scaled screen size");

        // Read-only render path: settings are read in-memory only, failures degrade to 0.
        String resolver = methodBody(source, "private static int resolveMinimapReservedRight(");
        assertFalse(resolver.contains("ensureLoaded"), "render path must not trigger settings file I/O");
        assertTrue(resolver.contains("catch (Throwable"), "resolver must swallow read failures");
        assertTrue(resolver.contains("return 0;"), "resolver failure must keep the legacy layout");
        assertFalse(source.contains("Files."), "NormalTabHudRenderer must not do file I/O");
    }

    private static boolean rectsIntersect(NormalTabLayout.Layout panel, ScreenRect rect) {
        return panel.panelX() < rect.x() + rect.width()
                && rect.x() < panel.panelRight()
                && panel.panelY() < rect.y() + rect.height()
                && rect.y() < panel.panelBottom();
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        if (start < 0) {
            throw new AssertionError("missing " + signature);
        }
        int open = source.indexOf('{', start);
        if (open < 0) {
            throw new AssertionError("missing body for " + signature);
        }
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return source.substring(open, i + 1);
                }
            }
        }
        throw new AssertionError("unbalanced body for " + signature);
    }
}
