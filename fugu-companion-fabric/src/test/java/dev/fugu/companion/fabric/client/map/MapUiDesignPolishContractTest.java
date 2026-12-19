package dev.fugu.companion.fabric.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.fabric.client.HudToolbarPlacement;
import dev.fugu.companion.client.map.MapClientState;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.map.core.protocol.MapDyeColor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * B-242h Companion-side design-polish contracts (C1-C7): full coordinates, member fallback
 * labels, in-frame visibility selection, two-step danger confirmation, marker de-collision +
 * hover frames, 92% panel / 1.0 initial bpp, minimap height/circle badge/2x2 averaging,
 * compass ticks/dots, and the non-neon HUD editor. Pure logic is exercised directly; the rest
 * is pinned through source contracts like the other Fabric UI contract tests.
 */
class MapUiDesignPolishContractTest {

    private static final String MAP_DIR = "src/client/java/dev/fugu/companion/fabric/client/map/";
    private static final String CLIENT_DIR = "src/client/java/dev/fugu/companion/fabric/client/";

    private static String readSource(String moduleRelative) throws IOException {
        Path path = Path.of(moduleRelative);
        if (!Files.exists(path)) {
            path = Path.of("fugu-companion-fabric/" + moduleRelative);
        }
        assertTrue(Files.exists(path), "source missing: " + path);
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    private static String mapScreen() throws IOException {
        return readSource(MAP_DIR + "FuguMapScreen.java");
    }

    private static int intConstant(String code, String name) {
        Matcher m = Pattern.compile(Name(name) + " = (\\d+)").matcher(code);
        assertTrue(m.find(), "constant not found: " + name);
        return Integer.parseInt(m.group(1));
    }

    private static String Name(String name) {
        return Pattern.quote(name);
    }

    // ------------------------------------------------------------------ C1/C2 pure logic

    @Test
    void coordinatesAreFormattedInFull() {
        assertEquals("10019, 150, 10019", FuguMapScreen.formatCoords(10019.0, 150.0, 10019.0));
        assertEquals("-12, 64, 300", FuguMapScreen.formatCoords(-12.4, 63.6, 300.2));
    }

    /** Fake MC-like measurer: digits/minus 6px, comma/space 3px, other glyphs 8px. */
    private static final ToIntFunction<String> FAKE_FONT_MEASURER =
            s ->
                    s.chars()
                            .map(
                                    ch -> {
                                        if (ch == ',' || ch == ' ') {
                                            return 3;
                                        }
                                        return ch >= 0 && ch < 128 ? 6 : 8;
                                    })
                            .sum();

    @Test
    void coordsFallBackToCompactWhenSpacedDoesNotFit() {
        // GUI 480x270 (scale 4): panelW=442, map/side 64/36 -> sideW=151, contentW=141,
        // coordAvailW=141-12=129. The 112px case below is a conservative boundary width.
        // Spaced "10019, 150, 10019" measures 90px with FAKE_FONT_MEASURER, so it fits at 112.
        assertEquals(
                "10019, 150, 10019",
                FuguMapScreen.formatCoordsForWidth(10019.0, 150.0, 10019.0, 112, FAKE_FONT_MEASURER));
        // Compact measures 84px; at 88px only the spaceless form fits.
        assertEquals(
                "10019,150,10019",
                FuguMapScreen.formatCoordsForWidth(10019.0, 150.0, 10019.0, 88, FAKE_FONT_MEASURER));
        // Extreme values never ellipsize: even 1px returns the full compact string.
        String extreme =
                FuguMapScreen.formatCoordsForWidth(-10019.0, -150.0, -10019.0, 1, FAKE_FONT_MEASURER);
        assertEquals("-10019,-150,-10019", extreme);
        assertFalse(extreme.contains("…"));
        // Event sub-line: prefix + spaced coords when it fits, prefix + compact otherwise.
        assertEquals(
                "イベント 10019, 150, 10019",
                FuguMapScreen.formatSubLineForWidth(
                        "イベント", 10019.0, 150.0, 10019.0, 200, FAKE_FONT_MEASURER));
        String sub =
                FuguMapScreen.formatSubLineForWidth(
                        "イベント", 10019.0, 150.0, 10019.0, 112, FAKE_FONT_MEASURER);
        assertEquals("イベント 10019,150,10019", sub);
        assertFalse(sub.contains("…"));
    }

    @Test
    void tabWidthsFitAllLabelsAtRepresentativeLogicalWidths() {
        int[] labels = {16, 16, 32, 32}; // ピン/死亡/パーティ/イベント at 8px per full-width char
        // Map/side 64/36 at panel 92%: sideW = 204/172/151 for logical 640/542/480,
        // so the tab area (sideW-2, incl. 1px gaps) is 202/170/149.
        for (int available : new int[] {202, 170, 149}) {
            int[] widths = FuguMapScreen.layoutTabWidths(available, labels);
            assertEquals(4, widths.length);
            int sum = 0;
            for (int i = 0; i < widths.length; i++) {
                sum += widths[i];
                assertTrue(
                        widths[i] >= labels[i] + 8,
                        "tab " + i + " width " + widths[i] + " < label+8 at available " + available);
                assertTrue(
                        widths[i] >= labels[i] + 4,
                        "creative-tab trim (width-4) would ellipsize tab " + i);
            }
            assertEquals(available - 3, sum, "widths + 3 gaps must fill the available area");
        }
        // Wider labels receive more of the surplus than narrower ones.
        int[] widths = FuguMapScreen.layoutTabWidths(149, labels);
        assertTrue(widths[2] > widths[0] && widths[3] > widths[1]);
        // Minima do not fit: equal-split fallback (budget 97 -> 25/24/24/24).
        int[] fallback = FuguMapScreen.layoutTabWidths(100, labels);
        assertEquals(25, fallback[0]);
        assertEquals(24, fallback[1]);
        assertEquals(24, fallback[2]);
        assertEquals(24, fallback[3]);
    }

    @Test
    void unresolvedMemberNameFallsBackToHashTailWithoutEllipsis() {
        UUID member = UUID.fromString("00000000-0000-0000-0000-000000000302");
        String full = "メンバー #0302"; // FAKE_FONT_MEASURER width = 65
        // Logical 542 leader row textW = 78 -> full; logical 480 textW = 57 -> "#0302".
        assertEquals(full, FuguMapScreen.fitUnresolvedMemberName(full, member, 78, FAKE_FONT_MEASURER));
        assertEquals("#0302", FuguMapScreen.fitUnresolvedMemberName(full, member, 57, FAKE_FONT_MEASURER));
        assertEquals(full, FuguMapScreen.fitUnresolvedMemberName(full, member, 10, null));
        // Resolved names pass through unchanged even when long.
        assertEquals(
                "someLongResolvedPlayerNameHere",
                FuguMapScreen.fitUnresolvedMemberName(
                        "someLongResolvedPlayerNameHere", member, 10, FAKE_FONT_MEASURER));
    }

    @Test
    void deathTitleFallsBackToSpacelessFormWithoutEllipsis() {
        // FAKE widths: ドロップ 残5 = 49, ドロップ5 = 38; 保管中 残8 = 41, 保管中8 = 38.
        assertEquals(
                "ドロップ 残5",
                FuguMapScreen.fitDeathTitle("ドロップ 残5", 64, FAKE_FONT_MEASURER));
        assertEquals(
                "ドロップ5", FuguMapScreen.fitDeathTitle("ドロップ 残5", 43, FAKE_FONT_MEASURER));
        assertEquals(
                "保管中 残8", FuguMapScreen.fitDeathTitle("保管中 残8", 43, FAKE_FONT_MEASURER));
        assertEquals(
                "保管中8", FuguMapScreen.fitDeathTitle("保管中 残8", 40, FAKE_FONT_MEASURER));
        assertEquals("丸腰死亡", FuguMapScreen.fitDeathTitle("丸腰死亡", 1, FAKE_FONT_MEASURER));
        assertFalse(
                FuguMapScreen.fitDeathTitle("ドロップ 残5", 1, FAKE_FONT_MEASURER).contains("…"));
    }

    @Test
    void unresolvedMemberLabelUsesUuidTail() {
        assertEquals(
                "メンバー #0302",
                FuguMapScreen.unresolvedMemberLabel(
                        UUID.fromString("00000000-0000-0000-0000-000000000302")));
        assertEquals(
                "メンバー #ABCD",
                FuguMapScreen.unresolvedMemberLabel(
                        UUID.fromString("12345678-1234-1234-1234-12345678abcd")));
        assertEquals("メンバー #????", FuguMapScreen.unresolvedMemberLabel(null));
    }

    // ------------------------------------------------------------------ C7 pure logic

    @Test
    void dangerConfirmArmsThenExecutesWithinTimeout() {
        FuguMapScreen.DangerConfirm confirm = new FuguMapScreen.DangerConfirm();
        assertFalse(confirm.tryConfirm("pin:1", 1_000L), "first click must only arm");
        assertTrue(confirm.isArmed("pin:1", 2_000L));
        assertTrue(confirm.isArmed("pin:1", 4_000L), "still armed at exactly 3000ms");
        assertFalse(confirm.isArmed("pin:1", 4_001L), "expired just past the timeout");
        assertTrue(confirm.tryConfirm("pin:1", 4_000L), "second click within timeout executes");
        assertFalse(confirm.isArmed("pin:1", 4_000L), "execution clears the arm");
    }

    @Test
    void dangerConfirmSwitchesArmToLatestKey() {
        FuguMapScreen.DangerConfirm confirm = new FuguMapScreen.DangerConfirm();
        assertFalse(confirm.tryConfirm("party-leave", 0L));
        assertFalse(confirm.tryConfirm("party-disband", 100L), "a different action re-arms");
        assertFalse(confirm.isArmed("party-leave", 200L));
        assertTrue(confirm.isArmed("party-disband", 200L));
        confirm.clear();
        assertFalse(confirm.isArmed("party-disband", 200L));
    }

    @Test
    void markerOffsetsSeparateCoincidentMarkers() {
        List<int[]> shifted =
                FuguMapScreen.computeMarkerOffsets(
                        List.of(
                                new int[] {100, 100},
                                new int[] {100, 100},
                                new int[] {100, 100},
                                new int[] {200, 200}));
        assertEquals(4, shifted.size());
        assertEquals(100, shifted.get(0)[0]);
        assertEquals(108, shifted.get(1)[0], "second coincident marker steps right by 4px steps");
        assertEquals(100, shifted.get(1)[1]);
        assertEquals(116, shifted.get(2)[0], "third coincident marker steps further right");
        assertEquals(200, shifted.get(3)[0], "distant markers stay put");
        for (int i = 0; i < shifted.size(); i++) {
            for (int j = i + 1; j < shifted.size(); j++) {
                int dx = shifted.get(i)[0] - shifted.get(j)[0];
                int dy = shifted.get(i)[1] - shifted.get(j)[1];
                boolean overlapping = dx * dx + dy * dy <= 36;
                assertFalse(overlapping, "markers " + i + " and " + j + " still overlap");
            }
        }
    }

    @Test
    void markerOffsetsFallBackLeftAtRightEdge() {
        List<int[]> shifted =
                FuguMapScreen.computeMarkerOffsets(
                        List.of(new int[] {98, 50}, new int[] {98, 50}, new int[] {98, 50}),
                        0,
                        100,
                        0,
                        100);
        assertEquals(98, shifted.get(0)[0]);
        assertTrue(shifted.get(1)[0] < 98, "second marker must fall back leftward at the right edge");
        assertTrue(shifted.get(2)[0] < shifted.get(1)[0], "third marker steps further left");
        for (int i = 0; i < shifted.size(); i++) {
            assertTrue(shifted.get(i)[0] >= 0 && shifted.get(i)[0] <= 100);
            for (int j = i + 1; j < shifted.size(); j++) {
                int dx = shifted.get(i)[0] - shifted.get(j)[0];
                int dy = shifted.get(i)[1] - shifted.get(j)[1];
                assertFalse(dx * dx + dy * dy <= 36, "edge-clamped markers must not re-collide");
            }
        }
    }

    // ------------------------------------------------------------------ C4 pure logic

    @Test
    void areaAverageExcludesUnknownCells() {
        int unknown = McUiPalette.SLOT_SHADOW;
        assertEquals(unknown, MapTileAtlas.averageKnownColors4(unknown, unknown, unknown, unknown));
        assertEquals(
                0xFF320000,
                MapTileAtlas.averageKnownColors4(0xFF000000, 0xFF640000, unknown, unknown),
                "unknown cells must not be mixed into the mean");
        assertEquals(
                0xFF102030,
                MapTileAtlas.averageKnownColors4(0xFF102030, 0xFF102030, 0xFF102030, 0xFF102030));
        assertFalse(MapTileAtlas.useAreaAverage(1.99));
        assertTrue(MapTileAtlas.useAreaAverage(2.0));
        assertFalse(MapTileAtlas.useAreaAverage(Double.NaN));
    }

    @Test
    void terrainGridOnlyMarksUnknownCells() {
        int unknown = McUiPalette.SLOT_SHADOW;
        assertTrue(MapTileAtlas.isTerrainGridPixel(unknown, 32, 5));
        assertTrue(MapTileAtlas.isTerrainGridPixel(unknown, 5, 64));
        assertFalse(MapTileAtlas.isTerrainGridPixel(unknown, 5, 5));
        assertFalse(MapTileAtlas.isTerrainGridPixel(0xFF102030, 32, 32));
    }

    // ------------------------------------------------------------------ C5 pure logic

    @Test
    void destinationDotColorsFollowKind() {
        assertEquals(
                McUiPalette.DARK_CORAL_RED,
                MapNavHudOverlay.destinationDotColor(null, guidance("death"), false));
        assertEquals(
                MapDyeColor.STEEL_BLUE.argb(),
                MapNavHudOverlay.destinationDotColor(null, guidance("player"), false));
        assertEquals(
                MapDyeColor.FOREST_GREEN.argb(),
                MapNavHudOverlay.destinationDotColor(null, guidance("pin"), false));
        assertEquals(
                MapDyeColor.FOREST_GREEN.argb(),
                MapNavHudOverlay.destinationDotColor(null, MapClientState.NavGuidance.inactive(), true),
                "editor preview sample uses the pin-green dot");
        // Bot samples send uppercase kinds ("PIN"); normalization must still hit the same colors.
        assertEquals(
                MapDyeColor.FOREST_GREEN.argb(),
                MapNavHudOverlay.destinationDotColor(null, guidance("PIN"), false));
        assertEquals(
                McUiPalette.DARK_CORAL_RED,
                MapNavHudOverlay.destinationDotColor(null, guidance("DEATH"), false));
        assertEquals(
                MapDyeColor.STEEL_BLUE.argb(),
                MapNavHudOverlay.destinationDotColor(null, guidance("PLAYER"), false));
        assertEquals("pin", MapNavHudOverlay.normalizeKind(guidance("PIN")));
        assertEquals("", MapNavHudOverlay.normalizeKind(null));
    }

    private static MapClientState.NavGuidance guidance(String kind) {
        return new MapClientState.NavGuidance(true, kind, "world", 0, 0, 0, true, 10.0, 0.0, false);
    }

    // ------------------------------------------------------------------ C1/C2/C6/C7 source

    @Test
    void mapScreenCoordinatesNeverTrimmedAndRowsFitThem() throws IOException {
        String code = mapScreen();
        assertTrue(intConstant(code, "ROW_H") >= 30, "two-line rows need ROW_H >= 30");
        assertTrue(code.contains("formatCoordsForWidth(pin.x(), pin.y(), pin.z(), coordAvailW"));
        assertTrue(code.contains("formatCoordsForWidth(death.x(), death.y(), death.z(), coordAvailW"));
        assertTrue(code.contains("formatSubLineForWidth(categoryLabel(event.category())"));
        assertTrue(code.contains("g.text(font, sub, l.contentX() + 6, rowY + 17"));
        assertTrue(code.contains("l.contentW() - 12"), "coord line uses the widest card width");
        assertTrue(code.contains("innerW * 64 / 100"), "map/side ratio must be 64/36");
        assertFalse(code.contains("innerW * 68 / 100"), "old 68% map ratio must be gone");
        assertTrue(
                code.contains("l.contentW() - 18 - (BTN_W * 2 + 4) - 4"),
                "first-line textW must be the measured gap to the buttons");
        assertTrue(code.contains("l.contentW() - BTN_W - 24"), "event textW must be the measured gap");
        assertTrue(code.contains("layoutTabWidths("), "tab widths must come from measured labels");
        assertTrue(code.contains("fitUnresolvedMemberName("));
        assertTrue(code.contains("fitDeathTitle("));
        assertFalse(code.contains("trimText(formatCoords"), "coordinates must never ellipsis-clip");
        assertFalse(code.contains("trimText(sub"), "event coordinates must never ellipsis-clip");
        assertFalse(code.contains("substring(0, 8)"), "old UUID-head fallback must be gone");
    }

    @Test
    void mapScreenVisibilitySelectionIsInsideTheButton() throws IOException {
        String code = mapScreen();
        assertTrue(code.contains("class VisibilityButton"));
        assertTrue(code.contains("McUiPalette.SLOT_TILE_HOVER"));
        assertTrue(code.contains("McUiPalette.CREATIVE_TAB_GOLD"));
        assertTrue(code.contains("McUiPalette.INK_AMBER"));
        assertFalse(code.contains("warm gold underline"), "out-of-frame underline must be gone");
        assertFalse(code.contains("visibilityButtonsY(l) + BTN_H + 1"));
        for (String label : new String[] {"\"公開\"", "\"おおよそ\"", "\"パーティ\"", "\"非公開\""}) {
            assertTrue(code.contains(label), "visibility label changed: " + label);
        }
    }

    @Test
    void mapScreenPanelZoomAndBackdropContracts() throws IOException {
        String code = mapScreen();
        assertTrue(code.contains("blocksPerPixel = 1.0"), "initial bpp must be 1.0");
        assertFalse(code.contains("blocksPerPixel = 2.0"));
        assertTrue(code.contains("width * 0.92"), "panel occupancy width must be 92%");
        assertTrue(code.contains("height * 0.92"), "panel occupancy height must be 92%");
        assertFalse(code.contains("* 0.94"), "old 94% occupancy must be gone");
        assertTrue(code.contains("0x38101010"), "extra backdrop dim is required");
        assertTrue(code.contains("drawCanvasVignette"), "2px canvas vignette is required");
    }

    private static String section(String code, String from, String to) {
        int start = code.indexOf(from);
        assertTrue(start >= 0, "section start missing: " + from);
        int end = to == null ? code.length() : code.indexOf(to, start + from.length());
        assertTrue(end > start, "section end missing: " + to);
        return code.substring(start, end);
    }

    @Test
    void mapScreenDangerAndHoverContracts() throws IOException {
        String code = mapScreen();
        assertTrue(code.contains("TIMEOUT_MS = 3000"));
        assertTrue(code.contains("DANGER_CONFIRM_LABEL = \"確認\""));
        for (String label : new String[] {"確認削除", "確認追放", "確認離脱", "確認解散"}) {
            assertFalse(code.contains(label), "over-long armed label must be gone: " + label);
        }
        assertTrue(code.contains("tryDangerConfirm(\"pin:\""));
        assertTrue(code.contains("tryDangerConfirm(\"party-kick:\""));
        assertTrue(code.contains("tryDangerConfirm(\"party-leave\")"));
        assertTrue(code.contains("tryDangerConfirm(\"party-disband\")"));
        assertTrue(code.contains("McUiPalette.TEXT_DANGER"), "danger accent token required");
        assertTrue(code.contains("McUiPalette.BAR_LOW"), "armed danger frame token required");
        assertTrue(code.contains("computeMarkerOffsets"));
        assertTrue(code.contains("drawGoldHoverFrame"));
        assertTrue(code.contains("\"+ 現在地にピン\""), "non-destructive quick pin stays immediate");
        // Non-danger handlers must disarm at entry (Patrol-1 clearDangerArm unification).
        for (String handler :
                new String[] {
                    "public boolean mouseDragged", "public boolean mouseScrolled",
                    "private void navigateToFirstActiveDeath()",
                    "private void sendPartyAcceptGuarded()", "private Button makeEventChip",
                    "private void zoomBy(double factor)", "private void placePartyPinAt"
                }) {
            String body = section(code, handler, null);
            assertTrue(
                    body.substring(0, Math.min(body.length(), 400)).contains("clearDangerArm()"),
                    handler + " must clearDangerArm at entry");
        }
        String navClick = section(code, "tryNavigateFromMapClick", "placePartyPinAt");
        assertTrue(navClick.contains("shiftedMarkerPositions(l)"), "click must share shifted positions");
        assertTrue(navClick.contains("nearShifted("), "click must hit-test shifted centres");
        String hover = section(code, "private int hoveredRowIndexFor", "drawGoldHoverFrame");
        assertTrue(hover.contains("visibleRowCount(l, total)"), "hover must clamp to visible rows");
        String party = section(code, "private void renderParty", "private void renderEvents");
        assertTrue(
                party.contains("visibleRowCount(l, cachedMembers.size())"),
                "party rendering must clamp to visible rows");
    }

    // ------------------------------------------------------------------ C4 source

    @Test
    void minimapHeaderRemovedAndNorthBadgeGated() throws IOException {
        String code = readSource(MAP_DIR + "MinimapHudOverlay.java");
        assertEquals(120, intConstant(code, "BASE_HEIGHT"));
        assertEquals(120, MinimapHudOverlay.BASE_HEIGHT);
        int[] baseSize = MinimapHudOverlay.measureBaseSize();
        assertEquals(2, baseSize.length, "measureBaseSize must return {width, height}");
        assertEquals(112, baseSize[0], "measureBaseSize width must stay 112");
        assertEquals(120, baseSize[1], "measureBaseSize height must track BASE_HEIGHT=120 (B-242k)");
        assertEquals(4, intConstant(code, "MAP_Y"));
        assertFalse(code.contains("drawWoodHeaderBar"), "wooden header must be gone");
        assertFalse(code.contains("\"ミニマップ\""), "header title must be gone");
        assertTrue(code.contains("drawCircleBezel"), "circle bezel is required");
        assertTrue(code.contains("!follow && font != null"), "N badge only while north-locked");
        assertTrue(code.contains("\"N\""));
        assertFalse(code.contains("northRight"), "rotated follow-mode N marker must be gone");
        // Coordinate strip sits 2px below the map well (map bottom = MAP_Y+MAP_SIZE = 104)
        // and its 8px text (106..113) must stay inside the panel inner area (3px bevel:
        // inner bottom edge = BASE_HEIGHT-3 = 117) with at least 1px spare (B-242k regression).
        int mapY = intConstant(code, "MAP_Y");
        int mapSize = intConstant(code, "MAP_SIZE");
        int coordY = intConstant(code, "COORD_Y");
        assertEquals(106, coordY, "COORD_Y must stay 106 (B-242k)");
        assertEquals(mapY + mapSize + 2, coordY, "coord strip must follow the map well");
        assertTrue(coordY > mapY + mapSize, "coord strip must start below the map well");
        assertTrue(
                coordY + 8 <= MinimapHudOverlay.BASE_HEIGHT - 3 - 1,
                "coord text (8px) must fit inside the 3px-bevel inner area with >=1px spare");
        // Square keeps the stone well + square outline; circle uses the bezel instead.
        assertTrue(code.contains("MapClientSettings.Shape.CIRCLE"));
        assertTrue(code.contains("drawInsetWellWithOpacity(gui, MAP_X, MAP_Y, MAP_SIZE, MAP_SIZE"));
        assertTrue(code.contains("gui.outline(MAP_X, MAP_Y, MAP_SIZE, MAP_SIZE"));
        // Markers shrunk (pin/party 4px, gold guide 6px; no 5px pin or 7px gold remains).
        assertTrue(
                code.contains(
                        "drawMarker(gui, (int) Math.round(projected[0]), (int) Math.round(projected[1]), color, op, 4)"),
                "pin marker must be 4px");
        assertTrue(
                Pattern.compile("CREATIVE_TAB_GOLD,\\s*op,\\s*6\\)").matcher(code).find(),
                "gold guide marker must be 6px");
        assertFalse(
                Pattern.compile("CREATIVE_TAB_GOLD,\\s*op,\\s*7\\)").matcher(code).find(),
                "old 7px gold guide marker must be gone");
    }

    // ------------------------------------------------------------------ B-242l coord overflow

    /** MC-like measurer for coord layout: digits/sign/labels 6px, comma 2px, space 4px, ellipsis 8px. */
    private static final ToIntFunction<String> COORD_FONT_MEASURER =
            s ->
                    s.chars()
                            .map(
                                    ch -> {
                                        if (ch == ',') {
                                            return 2;
                                        }
                                        if (ch == ' ') {
                                            return 4;
                                        }
                                        if (ch == '…') {
                                            return 8;
                                        }
                                        return 6;
                                    })
                            .sum();

    @Test
    void minimapCoordLayoutStaysSingleLineWithin102px() {
        var normal = MinimapHudOverlay.resolveCoordLayout("10000", "150", "10000", COORD_FONT_MEASURER);
        assertEquals(List.of("10000, 150, 10000"), normal.lines());
        assertEquals(120, normal.height());
        assertEquals(MinimapHudOverlay.BASE_HEIGHT, normal.height());

        // Exactly 102px: still one line.
        assertEquals(102, COORD_FONT_MEASURER.applyAsInt("999999, 150, 999999"));
        var exact = MinimapHudOverlay.resolveCoordLayout("999999", "150", "999999", COORD_FONT_MEASURER);
        assertEquals(List.of("999999, 150, 999999"), exact.lines());
        assertEquals(120, exact.height());
    }

    @Test
    void minimapCoordLayoutFallsBackToB1TwoLinesOnOverflow() {
        var sevenDigit = MinimapHudOverlay.resolveCoordLayout("1000000", "150", "1000000", COORD_FONT_MEASURER);
        assertEquals(List.of("X 1000000", "Z 1000000  Y 150"), sevenDigit.lines());
        assertEquals(128, sevenDigit.height());
        assertEquals(MinimapHudOverlay.TWO_LINE_HEIGHT, sevenDigit.height());

        var negative = MinimapHudOverlay.resolveCoordLayout("-12345678", "150", "-12345678", COORD_FONT_MEASURER);
        assertEquals(List.of("X -12345678", "Z -12345678  Y 150"), negative.lines());
        assertEquals(64, COORD_FONT_MEASURER.applyAsInt("X -12345678"));
        assertEquals(100, COORD_FONT_MEASURER.applyAsInt("Z -12345678  Y 150"));
        assertEquals(128, negative.height());
    }

    @Test
    void minimapCoordLayoutFallsBackToB2ThenB1Lines() {
        // Single line (132px) and B-1 second line (118px) overflow the 102px limit,
        // while B-2 lines fit at 100px / 58px (B-1 first line alone would fit at 40px).
        assertEquals(132, COORD_FONT_MEASURER.applyAsInt("10000, 1234567, 99999999"));
        assertEquals(40, COORD_FONT_MEASURER.applyAsInt("X 10000"));
        assertEquals(118, COORD_FONT_MEASURER.applyAsInt("Z 99999999  Y 1234567"));
        assertEquals(100, COORD_FONT_MEASURER.applyAsInt("X 10000  Y 1234567"));
        assertEquals(58, COORD_FONT_MEASURER.applyAsInt("Z 99999999"));
        var b2 = MinimapHudOverlay.resolveCoordLayout("10000", "1234567", "99999999", COORD_FONT_MEASURER);
        assertEquals(List.of("X 10000  Y 1234567", "Z 99999999"), b2.lines());
        assertEquals(128, b2.height());

        // Neither B-1 nor B-2 fits (B-1 second line 148px, B-2 first line 118px, both over 102px):
        // B-1 lines are returned at two-line height (trimmed per line when drawn).
        assertEquals(148, COORD_FONT_MEASURER.applyAsInt("Z 1234567890  Y 1234567890"));
        assertEquals(118, COORD_FONT_MEASURER.applyAsInt("X 10000  Y 1234567890"));
        var extreme = MinimapHudOverlay.resolveCoordLayout("10000", "1234567890", "1234567890", COORD_FONT_MEASURER);
        assertEquals(List.of("X 10000", "Z 1234567890  Y 1234567890"), extreme.lines());
        assertEquals(128, extreme.height());
    }

    @Test
    void minimapTwoLineHeightAndLayoutContracts() throws IOException {
        String code = readSource(MAP_DIR + "MinimapHudOverlay.java");
        assertEquals(128, MinimapHudOverlay.TWO_LINE_HEIGHT);
        assertEquals(128, intConstant(code, "TWO_LINE_HEIGHT"));
        int coordY = intConstant(code, "COORD_Y");
        int coordYLine2 = intConstant(code, "COORD_Y_LINE2");
        assertEquals(106, coordY);
        assertEquals(115, coordYLine2, "second coord line Y must stay 115 (B-242l B-1)");
        assertTrue(coordY + 8 < coordYLine2, "first coord line (8px) must clear the second line");
        assertTrue(
                coordYLine2 + 8 <= MinimapHudOverlay.TWO_LINE_HEIGHT - 3 - 1,
                "second coord line (8px) must fit inside the 128px panel bevel with >=1px spare");
        int[] nullBase = MinimapHudOverlay.measureBaseSize(null);
        assertEquals(2, nullBase.length);
        assertEquals(112, nullBase[0], "measureBaseSize(null) width must be 112");
        assertEquals(120, nullBase[1], "measureBaseSize(null) must fall back to the 1-line height");

        assertTrue(code.contains("resolveCoordLayout("), "pure coord layout function is required");
        assertTrue(code.contains("\"X \" + x"), "B-1/B-2 first line must start with X label");
        assertTrue(code.contains("\"Z \" + z + \"  Y \" + y"), "B-1 second line must be Z then Y");
        assertTrue(code.contains("\"X \" + x + \"  Y \" + y"), "B-2 first line must be X then Y");
        assertTrue(code.contains("measureBaseSize(client)"), "live HUD must use measureBaseSize(client)");
        assertTrue(
                code.contains("drawPanelWithOpacity(gui, 0, 0, BASE_WIDTH, panelHeight, op)"),
                "renderAt panel height must follow the coord layout height");
        assertTrue(code.contains("COORD_Y_LINE2"), "second line drawing must use COORD_Y_LINE2");

        String editor = readSource(CLIENT_DIR + "CombatHudLayoutScreen.java");
        String editorSection =
                section(editor, "private ScreenRect minimapPreviewRect()", "private int toolbarHeight()");
        assertTrue(
                editorSection.contains("MinimapHudOverlay.measureBaseSize(minecraft)"),
                "minimapPreviewRect must use measureBaseSize(minecraft) (B-242l)");
        assertTrue(
                editorSection.contains("base[0]") && editorSection.contains("base[1]"),
                "minimapPreviewRect must pass base[0]/base[1] to computeRect");
    }

    @Test
    void tileAtlasAreaAverageAndGridContracts() throws IOException {
        String code = readSource(MAP_DIR + "MapTileAtlas.java");
        assertTrue(code.contains("AREA_AVERAGE_MIN_BPP = 2.0"));
        assertTrue(code.contains("averageKnownColors4"));
        assertTrue(code.contains("useAreaAverage(blocksPerPixel)"));
        assertTrue(code.contains("TERRAIN_GRID_STEP_PX = 32"));
        assertTrue(code.contains("isTerrainGridPixel(sampled, px, py)"));
        assertTrue(code.contains("McUiPalette.MICRO_TAG_LIGHT"), "grid uses an existing token");
    }

    @Test
    void minimapAndTerrainBlitsUseThirteenArgDestUvTexForm() throws IOException {
        // Regression (Visual QA P1): the 11-arg blit reuses width/height as BOTH the dest size
        // and the UV source size, so only the top-left 100x100 texels of the 128x128 minimap
        // canvas were drawn 1:1 and the circular mask spilled outside the bezel. The 13-arg
        // form separates dest (MAP_SIZE) from UV/tex (MINIMAP_CANVAS_PX) and scales correctly.
        String minimap =
                readSource(MAP_DIR + "MinimapHudOverlay.java").replaceAll("\\s+", " ");
        assertTrue(
                minimap.contains(
                        "gui.blit( RenderPipelines.GUI_TEXTURED, texture, MAP_X, MAP_Y, 0.0f, 0.0f,"
                                + " MAP_SIZE, MAP_SIZE, MINIMAP_CANVAS_PX, MINIMAP_CANVAS_PX,"
                                + " MINIMAP_CANVAS_PX, MINIMAP_CANVAS_PX, applyOp(0xFFFFFFFF, op))"),
                "minimap blit must be dest=MAP_SIZE, uv/tex=MINIMAP_CANVAS_PX (13 args)");
        assertFalse(
                minimap.contains(
                        "MAP_SIZE, MAP_SIZE, MINIMAP_CANVAS_PX, MINIMAP_CANVAS_PX, applyOp("),
                "old 11-arg minimap blit must be gone");

        String atlas = readSource(MAP_DIR + "MapTileAtlas.java").replaceAll("\\s+", " ");
        assertTrue(
                atlas.contains(
                        "gui.blit( RenderPipelines.GUI_TEXTURED, TERRAIN_TEXTURE_ID, screenX, screenY,"
                                + " 0.0f, 0.0f, width, height, canvasW, canvasH, canvasW, canvasH,"
                                + " 0xFFFFFFFF)"),
                "terrain blit must be dest=width/height, uv/tex=canvasW/canvasH (13 args)");
        assertFalse(
                atlas.contains("width, height, canvasW, canvasH, 0xFFFFFFFF"),
                "old 11-arg terrain blit must be gone");
    }

    // ------------------------------------------------------------------ C5 source

    @Test
    void compassTicksBadgeAndLabelContracts() throws IOException {
        String code = readSource(MAP_DIR + "MapNavHudOverlay.java");
        assertTrue(code.contains("COMPASS_TICK_STEP_DEGREES = 15.0"));
        assertTrue(code.contains("McUiPalette.DARK_CORAL_RED"), "N must be coral red");
        assertTrue(code.contains("McUiPalette.DARK_TEXT_MUTED"), "other cardinals stay muted");
        assertTrue(code.contains("TRACK_Y + TRACK_H - 2"), "caret pinned to the track bottom");
        assertFalse(code.contains("TRACK_Y + TRACK_H - 5"), "old tall caret must be gone");
        assertTrue(code.contains("destinationDotColor"));
        assertTrue(
                code.contains(
                        "gui.text(font, shownLabel, labelX, TEXT_Y, applyOp(McUiPalette.TEXT_PRIMARY, op), false)"),
                "destination label must use TEXT_PRIMARY");
        assertEquals(220, MapNavHudOverlay.BASE_WIDTH);
        assertEquals(26, MapNavHudOverlay.BASE_HEIGHT);
        // 15-degree minor ticks with taller 30-degree ticks pinned to the track bottom.
        assertTrue(code.contains("% 30 == 0) ? 3 : 2"), "30-degree ticks must be taller");
        assertTrue(code.contains("trackBottom - tickH"), "ticks sit at the track bottom");
        assertTrue(code.contains("normalizeKind"), "kind input must be case-normalized");
        assertTrue(code.contains("toLowerCase(Locale.ROOT)"));
        // Cross-dimension targets suppress the distance marker and show the other-dimension text.
        String crossDim = section(code, "\"別ディメンション\"", "distanceText = Math.round");
        assertTrue(crossDim.contains("showTargetMarker = false"));
    }

    // ------------------------------------------------------------------ C3 source

    @Test
    void hudEditorHasNoNeonAndShowsPillOnlyForSelectedOrHovered() throws IOException {
        String code = readSource(CLIENT_DIR + "CombatHudLayoutScreen.java");
        for (String neon :
                new String[] {
                    "38BDF8", "0B111C", "0B101A", "0C2238", "060B14", "080C14", "131C2E",
                    "3B4861", "94A3B8", "E2E8F0", "CBD5E1", "E0F2FE"
                }) {
            assertFalse(code.contains(neon), "neon/slate literal remains: " + neon);
        }
        assertTrue(code.contains("McGuiChrome.drawScreenBackdrop"));
        assertTrue(code.contains("McGuiChrome.drawTexturedContainerPanel"));
        assertTrue(code.contains("McUiPalette.CREATIVE_TAB_GOLD"));
        assertTrue(code.contains("boolean showPill = selected || isHovered"));
        assertTrue(code.contains("\" 拡大\""), "pill must read 拡大..% 透明..%");
        assertTrue(code.contains("\"透明\" + cfg.opacityPercent()"));
        assertFalse(code.contains("\"サイズ:\""), "old scale readout label must be gone");
        assertTrue(code.contains("\"拡大\" + cfg.scalePercent()"));
        assertTrue(code.contains("McUiPalette.WELL_BG"), "readout pill uses the inset well tone");
        assertTrue(code.contains("McUiPalette.INK_PRIMARY"));
        assertTrue(
                code.contains("+ \"% 透明\" + cfg.opacityPercent() + \"%\""),
                "pill must read 拡大..% 透明..%");
        // Minimap preview size must track the overlay (112x120, or 128 on coord overflow),
        // never a hardcoded literal (B-242l).
        assertFalse(
                code.contains("(minimap ? 120"),
                "hardcoded minimap fallback height must be gone (use MinimapHudOverlay.measureBaseSize)");
        assertTrue(
                code.contains("MinimapHudOverlay.measureBaseSize(minecraft)"),
                "minimapPreviewRect must use measureBaseSize(minecraft) so 2-line height is reflected");
        assertTrue(
                code.contains("MinimapHudOverlay.measureBaseSize()"),
                "minimapPreviewRect must fall back to measureBaseSize() when minecraft is null");
        assertEquals(112, MinimapHudOverlay.BASE_WIDTH);
        // Hover must ignore parts behind the toolbar/helper rectangle while not dragging.
        assertTrue(
                code.contains("rectsOverlap(mouseX, mouseY, 1, 1, exclX, exclY, exclW, exclH)"),
                "hover must be excluded over the toolbar rectangle");
        // Row 3 (context) adds exactly one 20px row over the compact 2-row toolbar.
        assertEquals(84, intConstant(code, "TOOLBAR_HEIGHT_COMPACT_2ROW"));
        assertEquals(104, intConstant(code, "TOOLBAR_HEIGHT_JUKEBOX_2ROW"));
        assertEquals(
                intConstant(code, "TOOLBAR_HEIGHT_COMPACT_2ROW") + 20,
                intConstant(code, "TOOLBAR_HEIGHT_JUKEBOX_2ROW"));
    }

    // ------------------------------------------------------------------ B-242j C1

    private static boolean rectsOverlapInts(
            int ax, int ay, int aw, int ah, int bx, int by, int bw, int bh) {
        return ax < bx + bw && bx < ax + aw && ay < by + bh && by < ay + ah;
    }

    @Test
    void hudEditorToolbarPlacementUsesSharedPureFunction() throws IOException {
        String code = readSource(CLIENT_DIR + "CombatHudLayoutScreen.java");
        String normalized = code.replaceAll("\\s+", " ");
        String placement = section(code, "private HudToolbarPlacement.Placement toolbarPlacement()", "private int toolbarHeight()");
        for (String part :
                new String[] {
                    "selectedPart == HudPart.MAP_NAV_HUD",
                    "selectedPart == HudPart.TARGET_BAR",
                    "selectedPart == HudPart.RAID_BANNER",
                    "selectedPart == HudPart.RAID_HUD"
                }) {
            assertTrue(
                    placement.contains(part),
                    "toolbarPlacement() must force the bottom for " + part + " (B-242j C1)");
        }
        assertTrue(
                placement.contains("selectedPart == HudPart.MINIMAP_HUD ? minimapPreviewRect() : null"),
                "MINIMAP_HUD must resolve against its preview rect instead of a fixed bottom dock");
        assertTrue(
                normalized.contains("HudToolbarPlacement.resolve( width, height, toolbarW, toolbarHeight(), TOOLBAR_Y, forceBottom, previewRect, 2, measuredHelperWidth())"),
                "editor must delegate toolbar placement (with the measured helper width) to HudToolbarPlacement.resolve");
        assertTrue(
                code.contains("font.width(trimmedHelperText()) + 10"),
                "helper width must be the font-measured width shared by placement and drawing");
        assertTrue(
                code.contains("HudToolbarPlacement.toolbarX(width, toolbarW)"),
                "init() must share the toolbarX formula with HudToolbarPlacement");
        assertTrue(
                normalized.contains(
                        "CombatHudLayout.computeRect( width, height, base[0], base[1], CombatClientSettings.get().hudLayout(HudPart.MINIMAP_HUD))"),
                "minimap preview rect must come from the shared computeRect call");
        assertTrue(
                normalized.contains("MinimapHudOverlay.measureBaseSize(minecraft)"),
                "minimapPreviewRect must pass measureBaseSize(minecraft) base[0]/base[1] (B-242l)");
        assertFalse(
                placement.contains("height - toolbarHeight() - 16"),
                "candidate Y formula must live in HudToolbarPlacement, not the screen");
        assertTrue(
                code.contains("if (hy >= 0 && helperW > 0)"),
                "helper strip must be omitted when helperY < 0 or the width is unmeasured");
        assertTrue(
                code.contains("twoPartRows ? 348"),
                "two-part-rows toolbar width cap must stay 348px");
        assertEquals(112, MinimapHudOverlay.BASE_WIDTH);
        assertEquals(120, MinimapHudOverlay.BASE_HEIGHT);
    }

    /** Stand-in for the screen's font-measured helper width (placement and tests share it). */
    private static final int TEST_HELPER_W = 240;

    private static HudToolbarPlacement.Placement resolveForMinimap(int width, int height, ScreenRect preview) {
        return HudToolbarPlacement.resolve(width, height, 348, 104, 6, false, preview, 2, TEST_HELPER_W);
    }

    private static void assertHelperClearsExpandedPreview(
            int width, HudToolbarPlacement.Placement placement, ScreenRect preview) {
        if (placement.helperY() < 0 || preview == null) {
            return;
        }
        int helperX = (width - TEST_HELPER_W) / 2;
        assertFalse(
                rectsOverlapInts(
                        helperX,
                        placement.helperY(),
                        TEST_HELPER_W,
                        11,
                        preview.x() - 2,
                        preview.y() - 2,
                        preview.width() + 4,
                        preview.height() + 4),
                "centered helper rect must clear the framed preview (placement="
                        + placement
                        + ", preview="
                        + preview
                        + ")");
    }

    private static ScreenRect minimapPreview(int width, int height, HudPartConfig cfg) {
        return CombatHudLayout.computeRect(
                width, height, MinimapHudOverlay.BASE_WIDTH, MinimapHudOverlay.BASE_HEIGHT, cfg);
    }

    private static void assertToolbarClearsExpandedPreview(
            int width, int height, HudToolbarPlacement.Placement placement, ScreenRect preview) {
        int toolbarX = HudToolbarPlacement.toolbarX(width, 348);
        assertFalse(
                rectsOverlapInts(
                        preview.x() - 2,
                        preview.y() - 2,
                        preview.width() + 4,
                        preview.height() + 4,
                        toolbarX,
                        placement.toolbarY(),
                        348,
                        104),
                "toolbar must clear the framed (+-2px) minimap preview at "
                        + width
                        + "x"
                        + height
                        + " (preview="
                        + preview
                        + ", placement="
                        + placement
                        + ")");
    }

    @Test
    void toolbarPlacementResolvesPerResolutionForDefaultMinimap() {
        // MINIMAP_HUD has a context row, so the toolbar uses the 104px height (348px wide cap).
        // 640x360: preview sits right of the centered toolbar -> top candidate clears it.
        ScreenRect preview640 =
                minimapPreview(640, 360, HudPart.MINIMAP_HUD.defaultConfig());
        HudToolbarPlacement.Placement at640 = resolveForMinimap(640, 360, preview640);
        assertEquals(6, at640.toolbarY(), "640x360 must keep the toolbar at the top");
        assertEquals(112, at640.helperY(), "640x360 helper sits below the top toolbar");
        assertToolbarClearsExpandedPreview(640, 360, at640, preview640);
        assertHelperClearsExpandedPreview(640, at640, preview640);

        // 542x360 / 480x270: the top candidate overlaps the framed preview -> bottom margin 16.
        for (int[] size : new int[][] {{542, 360}, {480, 270}}) {
            int screenW = size[0];
            int screenH = size[1];
            ScreenRect preview =
                    minimapPreview(screenW, screenH, HudPart.MINIMAP_HUD.defaultConfig());
            HudToolbarPlacement.Placement placement = resolveForMinimap(screenW, screenH, preview);
            assertEquals(
                    screenH - 104 - 16,
                    placement.toolbarY(),
                    screenW + "x" + screenH + " must dock at bottom margin 16");
            assertEquals(
                    placement.toolbarY() + 104 + 2,
                    placement.helperY(),
                    "helper must sit directly below the docked toolbar at " + screenW + "x" + screenH);
            assertTrue(
                    placement.helperY() + 11 + 2 <= screenH,
                    "helper strip (incl. 2px pad) must fit on screen at " + screenW + "x" + screenH);
            assertToolbarClearsExpandedPreview(screenW, screenH, placement, preview);
            assertHelperClearsExpandedPreview(screenW, placement, preview);
        }

        // 384x240: bottom margin 16 still clips the framed preview, margin 8 clears it;
        // the helper then fits neither below (off-screen) nor above (preview band) -> omitted.
        ScreenRect preview384x240 =
                minimapPreview(384, 240, HudPart.MINIMAP_HUD.defaultConfig());
        HudToolbarPlacement.Placement at384x240 = resolveForMinimap(384, 240, preview384x240);
        assertEquals(128, at384x240.toolbarY(), "384x240 must use bottom margin 8 (240-104-8)");
        assertEquals(-1, at384x240.helperY(), "384x240 helper must be omitted instead of clipping");
        assertToolbarClearsExpandedPreview(384, 240, at384x240, preview384x240);

        // 384x216: no candidate fully clears the preview (logical height < ~236 is a known
        // constraint); resolve must fall back to the smallest-overlap bottom margin 4.
        ScreenRect preview384x216 =
                minimapPreview(384, 216, HudPart.MINIMAP_HUD.defaultConfig());
        HudToolbarPlacement.Placement at384x216 = resolveForMinimap(384, 216, preview384x216);
        assertEquals(108, at384x216.toolbarY(), "384x216 must use the minimal-overlap margin 4");
        assertEquals(-1, at384x216.helperY(), "384x216 helper must be omitted");
        int toolbarX216 = HudToolbarPlacement.toolbarX(384, 348);
        assertTrue(
                rectsOverlapInts(
                        preview384x216.x() - 2,
                        preview384x216.y() - 2,
                        preview384x216.width() + 4,
                        preview384x216.height() + 4,
                        toolbarX216,
                        at384x216.toolbarY(),
                        348,
                        104),
                "384x216 is the documented minimal-overlap exception (preview="
                        + preview384x216
                        + ")");
    }

    @Test
    void toolbarPlacementFollowsMinimapMoveAndScale() {
        // User moved the minimap to the bottom (via HudPartConfig + computeRect, so a
        // conversion regression in the shared rect derivation is detectable here).
        HudPartConfig bottomCfg =
                HudPart.MINIMAP_HUD.defaultConfig().withPosition(0.992f, 0.986f);
        ScreenRect bottomPreview =
                CombatHudLayout.computeRect(
                        542,
                        360,
                        MinimapHudOverlay.BASE_WIDTH,
                        MinimapHudOverlay.BASE_HEIGHT,
                        bottomCfg);
        assertEquals(423, bottomPreview.x(), "bottom-moved preview x must derive from computeRect");
        assertEquals(233, bottomPreview.y(), "bottom-moved preview y must derive from computeRect");
        HudToolbarPlacement.Placement movedDown = resolveForMinimap(542, 360, bottomPreview);
        assertEquals(6, movedDown.toolbarY(), "bottom-moved minimap must keep the toolbar at the top");
        assertToolbarClearsExpandedPreview(542, 360, movedDown, bottomPreview);
        assertHelperClearsExpandedPreview(542, movedDown, bottomPreview);

        // Scale is reflected through computeRect: a shrunken minimap clears the top
        // toolbar at 542x360, an enlarged one still forces the bottom dock.
        HudPartConfig small = HudPart.MINIMAP_HUD.defaultConfig().withScale(0.50f);
        ScreenRect smallPreview = minimapPreview(542, 360, small);
        assertEquals(56, smallPreview.width(), "scale 0.5 must shrink the preview rect");
        HudToolbarPlacement.Placement smallPlacement = resolveForMinimap(542, 360, smallPreview);
        assertEquals(6, smallPlacement.toolbarY(), "shrunken minimap must clear the top toolbar");
        assertHelperClearsExpandedPreview(542, smallPlacement, smallPreview);

        HudPartConfig large = HudPart.MINIMAP_HUD.defaultConfig().withScale(1.30f);
        ScreenRect largePreview = minimapPreview(542, 360, large);
        assertEquals(146, largePreview.width(), "scale 1.3 must grow the preview rect");
        HudToolbarPlacement.Placement largePlacement = resolveForMinimap(542, 360, largePreview);
        assertEquals(240, largePlacement.toolbarY(), "enlarged minimap must dock the toolbar at margin 16");
        assertToolbarClearsExpandedPreview(542, 360, largePlacement, largePreview);
        assertHelperClearsExpandedPreview(542, largePlacement, largePreview);
    }

    @Test
    void helperBelowToolbarAvoidsPreviewMovedJustBelowToolbar() {
        // 640x360 with the minimap moved (via HudPartConfig + computeRect) to just below the
        // top toolbar: the toolbar itself still clears the preview, but the helper strip
        // directly under the toolbar would overlap it, and above the toolbar is off-screen.
        // yRatio 0.466 keeps that geometry under BASE_HEIGHT=120 (preview.y=112, so the
        // frame-expanded top is 110, exactly the top-toolbar bottom).
        HudPartConfig cfg = HudPart.MINIMAP_HUD.defaultConfig().withPosition(0.50f, 0.466f);
        ScreenRect preview =
                CombatHudLayout.computeRect(
                        640,
                        360,
                        MinimapHudOverlay.BASE_WIDTH,
                        MinimapHudOverlay.BASE_HEIGHT,
                        cfg);
        assertEquals(264, preview.x(), "preview x must derive from computeRect");
        assertEquals(112, preview.y(), "preview y must derive from computeRect");
        HudToolbarPlacement.Placement placement = resolveForMinimap(640, 360, preview);
        assertEquals(6, placement.toolbarY(), "top toolbar must clear the preview moved below it");
        assertEquals(
                -1,
                placement.helperY(),
                "helper must be omitted instead of overlapping the preview below the toolbar");
    }

    @Test
    void selectedMinimapPillBelowPreviewClearsResolvedToolbar() {
        // Pill mirrors the editor: below the preview (y + height + 2), 12px tall, with a
        // conservative fixed width (text-measured width would need the live MC font).
        int pillW = 140;
        int pillH = 12;
        for (int[] size : new int[][] {{640, 360}, {542, 360}, {480, 270}}) {
            int screenW = size[0];
            int screenH = size[1];
            ScreenRect preview =
                    minimapPreview(screenW, screenH, HudPart.MINIMAP_HUD.defaultConfig());
            HudToolbarPlacement.Placement placement = resolveForMinimap(screenW, screenH, preview);
            int pillX = Math.max(2, Math.min(screenW - pillW - 2, preview.x()));
            int pillY = preview.y() + preview.height() + 2;
            assertFalse(
                    rectsOverlapInts(
                            pillX,
                            pillY,
                            pillW,
                            pillH,
                            HudToolbarPlacement.toolbarX(screenW, 348),
                            placement.toolbarY(),
                            348,
                            104),
                    "selected-minimap pill below the preview must clear the toolbar at "
                            + screenW
                            + "x"
                            + screenH
                            + " (pill="
                            + pillX
                            + ","
                            + pillY
                            + ", placement="
                            + placement
                            + ")");
        }
    }

    @Test
    void forceBottomAndHelperAboveBranchesResolveDirectly() {
        // Forced-bottom parts skip the top candidate entirely.
        HudToolbarPlacement.Placement forced =
                HudToolbarPlacement.resolve(640, 360, 348, 104, 6, true, null, 2, TEST_HELPER_W);
        assertEquals(240, forced.toolbarY(), "forceBottom must dock at bottom margin 16");
        assertEquals(346, forced.helperY(), "forced-bottom helper must sit below the toolbar");

        // Helper above: a low top candidate whose below-helper would leave the screen.
        HudToolbarPlacement.Placement helperAbove =
                HudToolbarPlacement.resolve(640, 160, 348, 104, 50, false, null, 2, TEST_HELPER_W);
        assertEquals(50, helperAbove.toolbarY());
        assertEquals(37, helperAbove.helperY(), "helper must move above the toolbar when below overflows");
    }
}
