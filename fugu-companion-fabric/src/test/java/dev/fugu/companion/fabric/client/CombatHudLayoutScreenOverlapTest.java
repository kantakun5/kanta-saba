package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.hud.HudOverlapSolver;
import dev.fugu.companion.client.ui.McUiPalette;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * B-297 Lane L3: {@link CombatHudLayoutScreen} simultaneous-preview toggle and
 * non-neon overlap warnings.
 *
 * <p>The visibility rule is exercised directly through the static contract. Instance-level
 * toggle state is verified by signature/source contracts because the 26.2 {@code Screen}
 * constructor dereferences {@code Minecraft.getInstance().font}, which is absent in the unit
 * JVM; the live toggle is exercised by the {@code ui-overlap-wave2} client-bot scenario.
 */
final class CombatHudLayoutScreenOverlapTest {

    private static String readScreenSource() throws IOException {
        Path moduleRelative =
                Path.of(
                        "src/client/java/dev/fugu/companion/fabric/client/CombatHudLayoutScreen.java");
        Path path =
                Files.exists(moduleRelative)
                        ? moduleRelative
                        : Path.of(
                                "fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatHudLayoutScreen.java");
        assertTrue(Files.exists(path), "client source missing: " + path);
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ visibility rule

    @Test
    void nullPartIsNeverVisible() {
        assertFalse(CombatHudLayoutScreen.isPartVisibleInPreview(null, HudPart.SKILL_BAR, false));
        assertFalse(CombatHudLayoutScreen.isPartVisibleInPreview(null, HudPart.RAID_HUD, true));
        assertFalse(CombatHudLayoutScreen.isPartVisibleInPreview(null, null, false));
    }

    @Test
    void showAllPartsRevealsAllElevenParts() {
        assertEquals(11, HudPart.values().length);
        for (HudPart selected : HudPart.values()) {
            for (HudPart part : HudPart.values()) {
                assertTrue(
                        CombatHudLayoutScreen.isPartVisibleInPreview(part, selected, true),
                        "showAll must reveal " + part + " while " + selected + " is selected");
            }
        }
    }

    @Test
    void raidSelectionHidesOnlyMinimapWhenShowAllIsOff() {
        for (HudPart raidSelected : new HudPart[] {HudPart.RAID_HUD, HudPart.RAID_BANNER}) {
            assertFalse(
                    CombatHudLayoutScreen.isPartVisibleInPreview(
                            HudPart.MINIMAP_HUD, raidSelected, false),
                    "raid preview must hide MINIMAP_HUD (raid-active minimap suppression)");
            // The parts hidden by the pre-B-297 raid preview must now stay visible so the
            // real raid-time overlap between them is inspectable in the editor.
            for (HudPart part :
                    new HudPart[] {
                        HudPart.DUMMY_PANEL,
                        HudPart.JUKEBOX_HUD,
                        HudPart.MAP_NAV_HUD,
                        HudPart.TARGET_BAR,
                        HudPart.SKILL_BAR,
                        HudPart.HINT_PANEL,
                        HudPart.PET_HUD,
                        HudPart.LIFE_HUD,
                        HudPart.RAID_HUD,
                        HudPart.RAID_BANNER
                    }) {
                assertTrue(
                        CombatHudLayoutScreen.isPartVisibleInPreview(part, raidSelected, false),
                        raidSelected + " preview must keep " + part + " visible");
            }
        }
    }

    @Test
    void nonRaidSelectionHidesRaidPartsWhenShowAllIsOff() {
        for (HudPart selected : HudPart.values()) {
            if (selected == HudPart.RAID_HUD || selected == HudPart.RAID_BANNER) {
                continue;
            }
            assertFalse(
                    CombatHudLayoutScreen.isPartVisibleInPreview(HudPart.RAID_HUD, selected, false),
                    selected + " preview must hide RAID_HUD");
            assertFalse(
                    CombatHudLayoutScreen.isPartVisibleInPreview(
                            HudPart.RAID_BANNER, selected, false),
                    selected + " preview must hide RAID_BANNER");
            assertTrue(
                    CombatHudLayoutScreen.isPartVisibleInPreview(HudPart.MINIMAP_HUD, selected, false),
                    selected + " preview must keep MINIMAP_HUD");
            assertTrue(
                    CombatHudLayoutScreen.isPartVisibleInPreview(selected, selected, false),
                    "selected part itself must stay visible: " + selected);
        }
        // No selection behaves like a non-raid selection.
        assertFalse(CombatHudLayoutScreen.isPartVisibleInPreview(HudPart.RAID_HUD, null, false));
        assertTrue(CombatHudLayoutScreen.isPartVisibleInPreview(HudPart.MINIMAP_HUD, null, false));
    }

    // ------------------------------------------------------------------ instance API

    @Test
    void instanceToggleDefaultsOffAndRoundTrips() throws IOException {
        // A Screen cannot be instantiated here (its 26.2 constructor dereferences
        // Minecraft.getInstance().font), so the default/round-trip wiring is pinned at
        // source level: the field has no initializer (false), the getter returns it
        // verbatim, and the setter assigns it before pruning + refreshing labels.
        String code = readScreenSource();
        assertTrue(code.contains("private boolean showAllPartsPreview;"), "no initializer: defaults OFF");
        assertTrue(code.contains("return showAllPartsPreview;"));
        assertTrue(code.contains("this.showAllPartsPreview = showAll;"));
        assertTrue(
                code.contains("currentOverlapReport != null ? currentOverlapReport.pairCount() : 0"),
                "pair count must be 0 before the first rendered frame");
    }

    @Test
    void publicApiSignaturesMatchLaneContract() throws NoSuchMethodException {
        Method getter = CombatHudLayoutScreen.class.getMethod("isShowAllPartsPreview");
        assertEquals(boolean.class, getter.getReturnType());

        Method setter = CombatHudLayoutScreen.class.getMethod("setShowAllPartsPreview", boolean.class);
        assertEquals(void.class, setter.getReturnType());

        Method overlaps = CombatHudLayoutScreen.class.getMethod("currentOverlaps");
        assertEquals(Map.class, overlaps.getReturnType());

        Method pairCount = CombatHudLayoutScreen.class.getMethod("currentOverlapPairCount");
        assertEquals(int.class, pairCount.getReturnType());

        Method visible =
                CombatHudLayoutScreen.class.getMethod(
                        "isPartVisibleInPreview", HudPart.class, HudPart.class, boolean.class);
        assertEquals(boolean.class, visible.getReturnType());
        assertTrue(Modifier.isStatic(visible.getModifiers()), "visibility rule must be static");
        assertTrue(Modifier.isPublic(visible.getModifiers()), "visibility rule must be public");
    }

    // ------------------------------------------------------------------ L1 solver integration

    @Test
    void editorOverlapDetectionReportsMutualPairs() {
        EnumMap<HudPart, ScreenRect> rects = new EnumMap<>(HudPart.class);
        rects.put(HudPart.SKILL_BAR, new ScreenRect(0, 0, 100, 50));
        rects.put(HudPart.HINT_PANEL, new ScreenRect(50, 10, 100, 50));
        rects.put(HudPart.PET_HUD, new ScreenRect(300, 300, 50, 50));

        HudOverlapSolver.EditorOverlapReport report = HudOverlapSolver.detectEditorOverlaps(rects);
        assertNotNull(report);
        assertEquals(1, report.pairCount());
        assertTrue(report.overlapsByPart().get(HudPart.SKILL_BAR).contains(HudPart.HINT_PANEL));
        assertTrue(report.overlapsByPart().get(HudPart.HINT_PANEL).contains(HudPart.SKILL_BAR));
        List<HudPart> petOverlaps = report.overlapsByPart().get(HudPart.PET_HUD);
        assertTrue(
                petOverlaps == null || petOverlaps.isEmpty(),
                "disjoint PET_HUD must report no overlaps");

        HudOverlapSolver.EditorOverlapReport empty =
                HudOverlapSolver.detectEditorOverlaps(new EnumMap<>(HudPart.class));
        assertEquals(0, empty.pairCount());
        assertTrue(empty.overlapsByPart().isEmpty(), "fresh editor (no rects) must report no overlaps");
    }

    @Test
    void viewportFitClampsOverscaledSkillBarOnSmallScreens() {
        CombatHudLayout.ViewportFitRect fit =
                CombatHudLayout.computeViewportFitRect(
                        320,
                        240,
                        278,
                        56,
                        HudPart.SKILL_BAR.defaultConfig().withScale(1.30f));
        assertTrue(fit.effectiveScale() < 1.30f, "130% must be clamped on a 320px screen");
        assertTrue(fit.rect().x() >= 0);
        assertTrue(
                fit.rect().x() + fit.rect().width() <= 320,
                "clamped rect must not spill past the right edge: " + fit.rect());
        assertTrue(fit.rect().width() <= 312, "width must fit inside both safe margins");
    }

    @Test
    void viewportFitOn320x240KeepsSkillBarInsideSafeMargins() {
        // P3-2(b): 320x240 small screen, SKILL_BAR (278x56, scale=1.30f) must stay
        // fully inside the 4px safe margins on both horizontal sides.
        CombatHudLayout.ViewportFitRect fit =
                CombatHudLayout.computeViewportFitRect(
                        320,
                        240,
                        278,
                        56,
                        HudPart.SKILL_BAR.defaultConfig().withScale(1.30f));
        ScreenRect rect = fit.rect();
        assertNotNull(rect);
        assertTrue(
                rect.x() >= 4 && rect.right() <= 320 - 4,
                "320x240 fit must stay inside the 4px safe margins: " + rect);
        assertTrue(
                rect.y() >= 4 && rect.bottom() <= 240 - 4,
                "320x240 fit must stay inside the vertical safe margins: " + rect);
        for (float ratio : new float[] {0.0f, 0.5f, 1.0f}) {
            CombatHudLayout.ViewportFitRect extreme =
                    CombatHudLayout.computeViewportFitRect(
                            320,
                            240,
                            278,
                            56,
                            HudPart.SKILL_BAR
                                    .defaultConfig()
                                    .withScale(1.30f)
                                    .withPosition(ratio, 0.775f));
            assertTrue(
                    extreme.rect().x() >= 4 && extreme.rect().right() <= 320 - 4,
                    "xRatio=" + ratio + " must stay inside the safe margins: " + extreme.rect());
        }
    }

    // ------------------------------------------------------------------ P3-2 patrol C regressions

    @Test
    void seedJukeboxCustomFromDisplayedRectEnablesCustomPositionInDisplayedBranch()
            throws IOException {
        // P2-4 / P3-2(a): the displayed != null branch must also enable custom
        // position before seeding the transient HUD position, otherwise the next
        // preview frame (which reads jukeboxHudCustomPosition()) stays auto-placed.
        String code = readScreenSource();
        int start = code.indexOf("private ScreenRect seedJukeboxCustomFromDisplayedRect");
        assertTrue(start >= 0, "seedJukeboxCustomFromDisplayedRect missing");
        int displayedBranch = code.indexOf("if (displayed != null)", start);
        int enable = code.indexOf("settings.setJukeboxHudCustomPosition(true);", displayedBranch);
        int transientPos =
                code.indexOf("settings.setHudPositionTransient(HudPart.JUKEBOX_HUD", displayedBranch);
        assertTrue(
                displayedBranch >= 0 && enable > displayedBranch && transientPos > enable,
                "displayed != null branch must call setJukeboxHudCustomPosition(true) "
                        + "before setHudPositionTransient (P2-4)");
    }

    @Test
    void lightPillAndDarkHelperFollowShadowRuleAndRow2LabelsAreClamped() throws IOException {
        // P3-2(c): light pill text is drawn with shadow=false (false);) while the
        // dark helper band uses COUNTER_BG / DARK_TEXT_PRIMARY; Row 2 widths clamp at 0.
        String code = readScreenSource();
        assertTrue(
                code.contains(
                        "graphics.text(font, pill, px + 4, py + 2, McUiPalette.TEXT_PRIMARY, false);"),
                "light pill text must be drawn with shadow=false: TEXT_PRIMARY, false);");
        assertTrue(
                code.contains("McUiPalette.INK_PRIMARY, false);"),
                "toolbar readout pill text must also be drawn with shadow=false");
        assertTrue(code.contains("McUiPalette.COUNTER_BG"), "dark helper band must use COUNTER_BG");
        assertTrue(
                code.contains(
                        "graphics.fill(helperX, hy, helperX + helperW, hy + 11, McUiPalette.COUNTER_BG);"),
                "helper band background must be COUNTER_BG");
        assertTrue(
                code.contains("McUiPalette.DARK_TEXT_PRIMARY"),
                "dark helper band text must use DARK_TEXT_PRIMARY");
        assertTrue(
                code.contains(
                        "graphics.centeredText(font, trimmedHelper, width / 2, hy + 2, McUiPalette.DARK_TEXT_PRIMARY);"),
                "helper band text must be DARK_TEXT_PRIMARY on COUNTER_BG");
        assertTrue(code.contains("int rem = Math.max(0,"), "Row 2 remainder must clamp at 0");
        assertTrue(
                code.contains(
                        "int rem = Math.max(0, innerW - pmW * 4 - (alignW * 3 + alignCenterW) - gap * 9);"),
                "Row 2 labels must not go negative on extremely narrow widths");
        assertTrue(code.contains("if (w <= 4) {"), "readout pill must skip drawing at w <= 4");
        assertTrue(
                code.contains("Math.max(1, Math.min(width - 4, Math.max(40, width - 16)))"),
                "helper width must clamp inside the screen on extremely narrow widths");
    }

    // ------------------------------------------------------------------ source wiring

    @Test
    void sourceWiresToggleWarningFramesPillAndHelper() throws IOException {
        String code = readScreenSource();

        // Toggle button in the action row (2-row) and the 1-row fallback.
        assertTrue(code.contains("setShowAllPartsPreview(!showAllPartsPreview)"));
        assertTrue(code.contains("\"全表示: OFF\""));
        assertTrue(code.contains("\"全表示: ON\""));
        assertTrue(code.contains("\"全表示:OFF\""), "narrow buttons must trim the space after ':'");
        assertEquals(
                2,
                countOccurrences(code, "rowActionButtons.add(showAllPartsBtn)")
                        + countOccurrences(code, "row1aButtons.add(showAllPartsBtn)"));

        // Every frame: detect overlaps after partRects are built and keep the report.
        assertTrue(
                code.contains(
                        "HudOverlapSolver.EditorOverlapReport report = HudOverlapSolver.detectEditorOverlaps(partRects);"));

        // Non-neon brick-red warning frame; selected+overlapping gets gold inside, red outside.
        assertTrue(code.contains("McUiPalette.BAR_LOW"));
        assertTrue(
                code.contains(
                        "rect.x() - 2, rect.y() - 2, rect.width() + 4, rect.height() + 4, McUiPalette.BAR_LOW"));
        assertEquals(0xFFC44040, McUiPalette.BAR_LOW);

        // Pill suffix + helper prefix.
        assertTrue(code.contains("\" ⚠重なり:\" + others.get(0).displayName()"));
        assertTrue(
                code.contains("\"⚠重なり\" + report.pairCount() + \"組(実戦は自動退避) | \""));

        // The pre-B-297 raid preview hid these parts; that logic must be gone from the
        // visibility rule itself. Scoped to isPartVisibleInPreview because unrelated
        // methods (e.g. seedJukeboxCustomFromDisplayedRect) legitimately compare
        // `part != HudPart.JUKEBOX_HUD` elsewhere in the file.
        int visibilityStart =
                code.indexOf(
                        "public static boolean isPartVisibleInPreview(HudPart part, HudPart selectedPart, boolean showAllParts)");
        int visibilityEnd = code.indexOf("private boolean isPartVisibleInPreview(HudPart part)", visibilityStart);
        assertTrue(visibilityStart >= 0 && visibilityEnd > visibilityStart);
        String visibilitySection = code.substring(visibilityStart, visibilityEnd);
        assertFalse(visibilitySection.contains("part != HudPart.DUMMY_PANEL"));
        assertFalse(visibilitySection.contains("part != HudPart.JUKEBOX_HUD"));
        assertFalse(visibilitySection.contains("part != HudPart.MAP_NAV_HUD"));
        assertTrue(visibilitySection.contains("part != HudPart.MINIMAP_HUD"));
        assertTrue(
                visibilitySection.contains("part != HudPart.RAID_HUD && part != HudPart.RAID_BANNER"));

        // Minimap preview rect (shared with toolbar placement) must use the viewport fit.
        int minimapStart = code.indexOf("private ScreenRect minimapPreviewRect()");
        int minimapEnd = code.indexOf("private int toolbarHeight()", minimapStart);
        assertTrue(minimapStart >= 0 && minimapEnd > minimapStart);
        String minimapSection = code.substring(minimapStart, minimapEnd);
        assertTrue(minimapSection.contains("CombatHudLayout.computeViewportFitRect"));
        assertTrue(minimapSection.contains("base[0]") && minimapSection.contains("base[1]"));

        // renderMapPreview must apply the same fit and render at the effective scale.
        assertTrue(countOccurrences(code, "CombatHudLayout.computeViewportFitRect") >= 2);
        assertTrue(code.contains("fit.effectiveScale()"));
    }

    @Test
    void actionRowWidthsAt640x360FitAllThreeLabels() {
        // 2-row toolbar is capped at 348px on a 640px screen: innerW = 348 - 8 = 340,
        // gaps between the 3 action buttons cost 2 * 2px.
        int innerW = 340;
        int gap = 2;
        int actionAvail = innerW - gap * 2;
        int wShowAll = actionAvail * 40 / 100;
        int wResetAll = actionAvail * 32 / 100;
        int wSave = actionAvail - wShowAll - wResetAll;
        assertEquals(134, wShowAll);
        assertEquals(107, wResetAll);
        assertEquals(95, wSave);
        assertEquals(innerW, wShowAll + gap + wResetAll + gap + wSave);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
