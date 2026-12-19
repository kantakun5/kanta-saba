package dev.fugu.companion.fabric.client.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LifeMilestoneScrollMathTest {

    @Test
    void firstWindowOf42RowsShowsFirstSix() {
        LifeMilestoneScrollMath.Window window = LifeMilestoneScrollMath.window(0, 42, 6);
        assertEquals(0, window.offset());
        assertEquals(0, window.start());
        assertEquals(6, window.endExclusive());
        assertEquals(7, window.pageCount());
        assertEquals(0, window.pageIndex());
        assertEquals("1-6 / 42", LifeMilestoneScrollMath.positionLabel(window));
    }

    @Test
    void lastWindowOf42RowsIsReachableAndClamped() {
        LifeMilestoneScrollMath.Window window = LifeMilestoneScrollMath.window(999, 42, 6);
        assertEquals(36, window.offset());
        assertEquals(36, window.start());
        assertEquals(42, window.endExclusive());
        assertEquals(6, window.pageIndex());
        assertEquals("37-42 / 42", LifeMilestoneScrollMath.positionLabel(window));

        assertEquals(36, LifeMilestoneScrollMath.offsetForPage(6, 42, 6));
        assertEquals(36, LifeMilestoneScrollMath.offsetForPage(99, 42, 6));
        assertEquals(0, LifeMilestoneScrollMath.offsetForPage(-1, 42, 6));
    }

    @Test
    void everyRowIsReachableExactlyOnceAcrossPages() {
        Set<Integer> seen = new HashSet<>();
        List<Integer> ordered = new ArrayList<>();
        for (int page = 0; page < LifeMilestoneScrollMath.pageCount(42, 6); page++) {
            int offset = LifeMilestoneScrollMath.offsetForPage(page, 42, 6);
            LifeMilestoneScrollMath.Window window = LifeMilestoneScrollMath.window(offset, 42, 6);
            for (int i = window.start(); i < window.endExclusive(); i++) {
                assertTrue(seen.add(i), "row " + i + " shown twice");
                ordered.add(i);
            }
        }
        assertEquals(42, seen.size());
        assertEquals(0, ordered.get(0));
        assertEquals(41, ordered.get(41));
    }

    @Test
    void emptyAndShortListsClampToSingleWindow() {
        LifeMilestoneScrollMath.Window empty = LifeMilestoneScrollMath.window(10, 0, 6);
        assertEquals(0, empty.offset());
        assertEquals(0, empty.start());
        assertEquals(0, empty.endExclusive());
        assertEquals(0, empty.pageCount());
        assertEquals("0 / 0", LifeMilestoneScrollMath.positionLabel(empty));

        LifeMilestoneScrollMath.Window shortList = LifeMilestoneScrollMath.window(5, 3, 6);
        assertEquals(0, shortList.offset());
        assertEquals(3, shortList.endExclusive());
        assertEquals(1, shortList.pageCount());
        assertEquals("1-3 / 3", LifeMilestoneScrollMath.positionLabel(shortList));

        assertEquals(0, LifeMilestoneScrollMath.clampOffset(-4, 42, 6));
        assertEquals(0, LifeMilestoneScrollMath.window(-100, 42, 6).offset());
    }

    @Test
    void footerNoteStatesLv60PlusMilestonesAreMainOnly() {
        // B-284: the milestones footer must keep the main-only note alongside
        // the scroll position and the workshop Wave4 note.
        assertEquals("Lv60/80/100はメイン限定", LifeMilestoneScrollMath.MAIN_ONLY_FOOTER_NOTE);
        LifeMilestoneScrollMath.Window window = LifeMilestoneScrollMath.window(0, 42, 6);
        String footer =
                LifeMilestoneScrollMath.positionLabel(window)
                        + " ホイール "
                        + LifeMilestoneScrollMath.MAIN_ONLY_FOOTER_NOTE
                        + " 工房Wave4予定";
        assertEquals("1-6 / 42 ホイール Lv60/80/100はメイン限定 工房Wave4予定", footer);
    }

    @Test
    void wheelScrollMovesOneRowPerNotchAndStopsAtEnds() {
        // Wheel up (positive deltaY) moves towards the first row, down towards the last.
        assertEquals(0, LifeMilestoneScrollMath.scrolledOffset(0, 42, 6, 1.0));
        assertEquals(1, LifeMilestoneScrollMath.scrolledOffset(0, 42, 6, -1.0));
        assertEquals(5, LifeMilestoneScrollMath.scrolledOffset(6, 42, 6, 1.0));
        assertEquals(36, LifeMilestoneScrollMath.scrolledOffset(36, 42, 6, -1.0));
        assertEquals(36, LifeMilestoneScrollMath.scrolledOffset(35, 42, 6, -3.0));
        assertEquals(0, LifeMilestoneScrollMath.scrolledOffset(0, 0, 6, -1.0));
        assertEquals(4, LifeMilestoneScrollMath.scrolledOffset(4, 42, 6, 0.0));
    }

    @Test
    void lifeScreenWiresMainOnlyStatusAndFooterNote() throws Exception {
        // Source-level wiring check (same style as LifeFabricContractSourceTest):
        // the screen must render the roster-aware status and keep the footer
        // position/Wave4 notes next to the main-only note.
        Path moduleRelative =
                Path.of(
                        "src/client/java/dev/fugu/companion/fabric/client/life/FuguLifeScreen.java");
        Path path =
                Files.exists(moduleRelative)
                        ? moduleRelative
                        : Path.of(
                                "fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/life/FuguLifeScreen.java");
        assertTrue(Files.exists(path), "client source missing: " + path);
        String screen = Files.readString(path, StandardCharsets.UTF_8);
        assertTrue(screen.contains("view.statusLabel(roster)"), "milestone rows must use the roster-aware status");
        assertTrue(
                screen.contains("LifeMilestoneScrollMath.positionLabel(window)"),
                "footer must keep the scroll position");
        assertTrue(
                screen.contains("LifeMilestoneScrollMath.MAIN_ONLY_FOOTER_NOTE"),
                "footer must keep the main-only note");
        assertTrue(screen.contains("工房Wave4予定"), "footer must keep the Wave4 workshop note");
        assertTrue(screen.contains("mainTagLabel()"), "skills header must use the main/sub tag");
        assertTrue(screen.contains("mainSlotTagLabel()"), "left dock must use the main slot tag");
    }
}
