package dev.fugu.companion.fabric.client.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.fabric.client.guide.GuideUiLayout.Layout;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Pure-geometry tests for the B-287 guide screen: panel shrinking at the minimum supported
 * screen ({@code 360x226}), the wide two-column layout at the {@code 442x256} reference size,
 * selection/scroll clamping and the greedy text wrap.
 */
class GuideUiLayoutTest {
    private static final Function<String, Integer> SIX_PX_PER_CHAR = s -> s.length() * 6;

    @Test
    void minimumScreenKeepsEverythingInsidePanel() {
        Layout layout = GuideUiLayout.compute(360, 226);
        assertEquals(352, layout.panel().width());
        assertEquals(218, layout.panel().height());
        assertFalse(layout.narrow(), "360px wide panel still fits the two-column layout");
        assertEquals(7, layout.chapterRows().size());
        assertRectInsidePanel(layout, layout.header());
        assertRectInsidePanel(layout, layout.progressBar());
        assertRectInsidePanel(layout, layout.chapterList());
        for (GuideUiLayout.Rect row : layout.chapterRows()) {
            assertRectInsidePanel(layout, row);
        }
        assertRectInsidePanel(layout, layout.detail());
        assertRectInsidePanel(layout, layout.prevButton());
        assertRectInsidePanel(layout, layout.nextButton());
        assertRectInsidePanel(layout, layout.backButton());
        // List and detail sit side by side without overlapping.
        assertTrue(layout.chapterList().right() <= layout.detail().x());
        assertTrue(layout.detail().height() > 40, "detail must have usable height at minimum size");
    }

    @Test
    void referenceSizeUsesPreferredPanel() {
        Layout layout = GuideUiLayout.compute(640, 360); // 1280x720 at GUI scale 2
        assertEquals(442, layout.panel().width());
        assertEquals(256, layout.panel().height());
        assertEquals((640 - 442) / 2, layout.panel().x());
        assertEquals((360 - 256) / 2, layout.panel().y());
        assertFalse(layout.narrow());
        assertRectInsidePanel(layout, layout.detail());
    }

    @Test
    void narrowPanelFallsBackToStripAndStackedDetail() {
        Layout layout = GuideUiLayout.compute(280, 200);
        assertEquals(272, layout.panel().width());
        assertTrue(layout.narrow());
        assertEquals(7, layout.chapterRows().size());
        assertTrue(layout.chapterList().bottom() <= layout.detail().y());
        assertRectInsidePanel(layout, layout.detail());
        for (GuideUiLayout.Rect row : layout.chapterRows()) {
            assertRectInsidePanel(layout, row);
        }
    }

    @Test
    void degenerateScreensYieldEmptyLayout() {
        Layout layout = GuideUiLayout.compute(0, 0);
        assertTrue(layout.panel().isEmpty());
        assertTrue(layout.chapterRows().isEmpty());
        assertTrue(layout.hubButton().isEmpty());
        Layout tiny = GuideUiLayout.compute(4, 4);
        assertTrue(tiny.panel().width() == 0 || tiny.panel().right() <= 4);
        assertTrue(GuideUiLayout.compute(0, 0, true).hubButton().isEmpty());
    }

    @Test
    void hubUnavailableKeepsLegacyFooterGeometry() {
        // 既存 compute(w,h) は compute(w,h,false) へ委譲し、hubButton は必ず空になる。
        assertEquals(GuideUiLayout.compute(480, 286), GuideUiLayout.compute(480, 286, false));
        Layout layout = GuideUiLayout.compute(480, 286, false);
        assertTrue(layout.hubButton().isEmpty());
        assertEquals(new GuideUiLayout.Rect(0, 0, 0, 0), layout.hubButton());
        assertEquals(64, layout.prevButton().width());
        assertEquals(64, layout.nextButton().width());
        assertEquals(72, layout.backButton().width());
        assertEquals(layout.prevButton().x() + 68, layout.nextButton().x());
        assertEquals(
                layout.panel().right() - GuideUiLayout.INNER_PADDING - 72,
                layout.backButton().x());
        Layout minimum = GuideUiLayout.compute(360, 226, false);
        assertTrue(minimum.hubButton().isEmpty());
        assertEquals(64, minimum.prevButton().width());
        assertEquals(72, minimum.backButton().width());
    }

    @Test
    void hubAvailableAt480x286PlacesAllFourButtonsWithoutOverlap() {
        Layout layout = GuideUiLayout.compute(480, 286, true);
        assertEquals(new GuideUiLayout.Rect(19, 15, 442, 256), layout.panel());
        assertEquals(new GuideUiLayout.Rect(27, 243, 56, 20), layout.prevButton());
        assertEquals(new GuideUiLayout.Rect(87, 243, 56, 20), layout.nextButton());
        assertEquals(new GuideUiLayout.Rect(293, 243, 88, 20), layout.hubButton());
        assertEquals(new GuideUiLayout.Rect(385, 243, 68, 20), layout.backButton());
        assertFooterButtonsDisjoint(layout);
        assertRectInsidePanel(layout, layout.hubButton());
        // フッター中央のヒント領域は 90px 以上あるため表示される。
        int hintWidth =
                (layout.hubButton().x() - 8) - (layout.nextButton().right() + 8);
        assertEquals(134, hintWidth);
        assertTrue(hintWidth >= 90, "hint must fit at 480x286: " + hintWidth);
    }

    @Test
    void hubAvailableAt360x226PlacesAllFourButtonsAndHidesHint() {
        Layout layout = GuideUiLayout.compute(360, 226, true);
        assertEquals(new GuideUiLayout.Rect(4, 4, 352, 218), layout.panel());
        assertEquals(new GuideUiLayout.Rect(12, 194, 56, 20), layout.prevButton());
        assertEquals(new GuideUiLayout.Rect(72, 194, 56, 20), layout.nextButton());
        assertEquals(new GuideUiLayout.Rect(188, 194, 88, 20), layout.hubButton());
        assertEquals(new GuideUiLayout.Rect(280, 194, 68, 20), layout.backButton());
        assertFooterButtonsDisjoint(layout);
        assertRectInsidePanel(layout, layout.hubButton());
        // ヒント領域は 90px 未満のため renderFooterHint が自動で描画しない。
        int hintWidth =
                (layout.hubButton().x() - 8) - (layout.nextButton().right() + 8);
        assertEquals(44, hintWidth);
        assertTrue(hintWidth < 90, "hint must auto-hide at 360x226: " + hintWidth);
    }

    @Test
    void hubAvailableAt280x200RetreatsHubButtonWhenTooNarrow() {
        Layout layout = GuideUiLayout.compute(280, 200, true);
        assertTrue(layout.narrow());
        assertTrue(layout.hubButton().isEmpty(), "innerW < 304 must retreat the hub button");
        assertEquals(new GuideUiLayout.Rect(0, 0, 0, 0), layout.hubButton());
        assertEquals(new GuideUiLayout.Rect(12, 168, 64, 20), layout.prevButton());
        assertEquals(new GuideUiLayout.Rect(80, 168, 64, 20), layout.nextButton());
        assertEquals(new GuideUiLayout.Rect(196, 168, 72, 20), layout.backButton());
        // 退避時はレガシー配置と完全一致する。
        assertEquals(GuideUiLayout.compute(280, 200, false), layout);
    }

    @Test
    void chapterSelectionIsClamped() {
        assertEquals(0, GuideUiLayout.clampChapter(-3, 7));
        assertEquals(0, GuideUiLayout.clampChapter(0, 7));
        assertEquals(6, GuideUiLayout.clampChapter(6, 7));
        assertEquals(6, GuideUiLayout.clampChapter(99, 7));
        assertEquals(0, GuideUiLayout.clampChapter(3, 0));
        assertEquals(3, GuideUiLayout.moveChapter(2, 1, 7));
        assertEquals(6, GuideUiLayout.moveChapter(6, 1, 7));
        assertEquals(0, GuideUiLayout.moveChapter(0, -1, 7));
    }

    @Test
    void scrollOffsetsAreClamped() {
        assertEquals(0, GuideUiLayout.maxScroll(100, 100));
        assertEquals(0, GuideUiLayout.maxScroll(50, 100));
        assertEquals(60, GuideUiLayout.maxScroll(160, 100));
        assertEquals(0, GuideUiLayout.clampScroll(-5, 160, 100));
        assertEquals(60, GuideUiLayout.clampScroll(999, 160, 100));
        assertEquals(42, GuideUiLayout.clampScroll(42, 160, 100));
        // Wheel up (positive scrollY) decreases the offset by one notch (18px).
        assertEquals(42, GuideUiLayout.scrollByWheel(60, 1.0, 160, 100));
        assertEquals(48, GuideUiLayout.scrollByWheel(30, -1.0, 160, 100));
        assertEquals(60, GuideUiLayout.scrollByWheel(60, -1.0, 160, 100));
        assertEquals(0, GuideUiLayout.scrollByWheel(10, 3.0, 160, 100));
        assertEquals(60, GuideUiLayout.scrollByWheel(50, -3.0, 160, 100));
    }

    @Test
    void progressFractionIsBounded() {
        assertEquals(0.0f, GuideUiLayout.progressFraction(0, 21));
        assertEquals(1.0f, GuideUiLayout.progressFraction(21, 21));
        assertEquals(0.5f, GuideUiLayout.progressFraction(3, 6));
        assertEquals(1.0f, GuideUiLayout.progressFraction(99, 21));
        assertEquals(0.0f, GuideUiLayout.progressFraction(-1, 21));
        assertEquals(0.0f, GuideUiLayout.progressFraction(3, 0));
    }

    @Test
    void wrapBreaksOnWidthAndHandlesEdges() {
        // 10 chars * 6px = 60px per line at maxWidth 60.
        List<String> lines = GuideUiLayout.wrap("あいうえおかきくけこさしすせそ", 60, SIX_PX_PER_CHAR);
        assertEquals(2, lines.size());
        assertEquals(10, lines.get(0).length());
        assertEquals(5, lines.get(1).length());

        assertEquals(List.of(""), GuideUiLayout.wrap("", 60, SIX_PX_PER_CHAR));
        assertEquals(List.of("short"), GuideUiLayout.wrap("short", 600, SIX_PX_PER_CHAR));
        // Zero width keeps the text whole instead of looping.
        assertEquals(List.of("abcdef"), GuideUiLayout.wrap("abcdef", 0, SIX_PX_PER_CHAR));
        // A single char wider than the limit still gets its own line.
        assertEquals(List.of("あ", "い"), GuideUiLayout.wrap("あい", 3, SIX_PX_PER_CHAR));
        // Mixed widths via a per-character measurer.
        Function<String, Integer> mixed = s -> {
            int w = 0;
            for (int i = 0; i < s.length(); i++) {
                w += s.charAt(i) < 128 ? 3 : 6;
            }
            return w;
        };
        List<String> mixedLines = GuideUiLayout.wrap("abあいうえおcd", 18, mixed);
        assertEquals(3, mixedLines.size());
        for (String line : mixedLines) {
            assertTrue(mixed.apply(line) <= 18, "line fits: " + line);
        }
    }

    private static void assertFooterButtonsDisjoint(Layout layout) {
        GuideUiLayout.Rect[] buttons = {
            layout.prevButton(), layout.nextButton(), layout.hubButton(), layout.backButton()
        };
        for (GuideUiLayout.Rect button : buttons) {
            assertFalse(button.isEmpty(), "footer button must be placed: " + button);
            assertRectInsidePanel(layout, button);
        }
        // 左から prev -> next -> hub -> back の順で重ならないこと。
        assertTrue(buttons[0].right() <= buttons[1].x(), "prev/next overlap: " + layout);
        assertTrue(buttons[1].right() <= buttons[2].x(), "next/hub overlap: " + layout);
        assertTrue(buttons[2].right() <= buttons[3].x(), "hub/back overlap: " + layout);
        for (int i = 0; i < buttons.length; i++) {
            for (int j = i + 1; j < buttons.length; j++) {
                assertTrue(
                        buttons[i].right() <= buttons[j].x()
                                || buttons[j].right() <= buttons[i].x()
                                || buttons[i].bottom() <= buttons[j].y()
                                || buttons[j].bottom() <= buttons[i].y(),
                        "footer buttons overlap: " + buttons[i] + " vs " + buttons[j]);
            }
        }
    }

    private static void assertRectInsidePanel(Layout layout, GuideUiLayout.Rect rect) {
        assertTrue(
                layout.panel().containsRect(rect),
                "rect " + rect + " must be inside panel " + layout.panel());
    }
}
