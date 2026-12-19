package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;

/**
 * B-288 pure logic for the multiline chat input: line splitting, cursor/selection math,
 * newline insertion under the 256-char cap, vertical movement, panel geometry without a
 * fixed row cap, horizontal scrolling, and the reference send normalization.
 */
class ChatMultilineTextTest {

    private static final ToIntFunction<String> CHAR_WIDTH = String::length;
    private static final ToIntFunction<String> WIDE_W_WIDTH =
            s -> s.chars().map(c -> c == 'W' ? 3 : 1).sum();

    // --- line splitting -------------------------------------------------

    @Test
    void splitLinesKeepsEmptyAndTrailingLines() {
        assertEquals(List.of(""), ChatMultilineText.splitLines(""));
        assertEquals(List.of(""), ChatMultilineText.splitLines(null));
        assertEquals(List.of("abc"), ChatMultilineText.splitLines("abc"));
        assertEquals(List.of("a", "b"), ChatMultilineText.splitLines("a\nb"));
        assertEquals(List.of("a", ""), ChatMultilineText.splitLines("a\n"));
        assertEquals(List.of("", ""), ChatMultilineText.splitLines("\n"));
        assertEquals(List.of("", "", ""), ChatMultilineText.splitLines("\n\n"));
        assertEquals(List.of("a", "", "b"), ChatMultilineText.splitLines("a\n\nb"));
    }

    @Test
    void lineCountAndStartsMatchSplitting() {
        assertEquals(1, ChatMultilineText.lineCount(""));
        assertEquals(1, ChatMultilineText.lineCount(null));
        assertEquals(3, ChatMultilineText.lineCount("a\nb\n"));
        assertEquals(4, ChatMultilineText.lineCount("a\n\n\nb"));
        assertArrayEquals(new int[] {0, 3, 6, 7}, ChatMultilineText.lineStarts("ab\ncd\n\nef"));
        assertArrayEquals(new int[] {0}, ChatMultilineText.lineStarts(""));
        assertEquals(2, ChatMultilineText.lineLength("ab\ncd\n\nef", 0));
        assertEquals(0, ChatMultilineText.lineLength("ab\ncd\n\nef", 2));
        assertEquals(2, ChatMultilineText.lineLength("ab\ncd\n\nef", 99));
        assertEquals(3, ChatMultilineText.lineStartOffset("ab\ncd", 1));
        assertEquals(3, ChatMultilineText.lineStartOffset("ab\ncd", 99));
    }

    @Test
    void cursorLineAndColumnFollowNewlinesAndClamp() {
        String value = "ab\ncd";
        assertEquals(0, ChatMultilineText.cursorLine(value, 0));
        assertEquals(0, ChatMultilineText.cursorColumn(value, 0));
        assertEquals(2, ChatMultilineText.cursorColumn(value, 2));
        assertEquals(0, ChatMultilineText.cursorLine(value, 2));
        assertEquals(1, ChatMultilineText.cursorLine(value, 3));
        assertEquals(0, ChatMultilineText.cursorColumn(value, 3));
        assertEquals(1, ChatMultilineText.cursorLine(value, 99));
        assertEquals(2, ChatMultilineText.cursorColumn(value, 99));
        assertEquals(0, ChatMultilineText.cursorColumn(value, -3));
        // Columns are char units: the emoji in line 0 occupies two of them.
        assertEquals(4, ChatMultilineText.cursorColumn("a😀b\nx", 4));
        assertEquals(1, ChatMultilineText.cursorLine("a😀b\nx", 5));
        assertEquals(0, ChatMultilineText.cursorColumn("a😀b\nx", 5));
    }

    @Test
    void surrogateBoundariesFloorAndCeilOutOfPairs() {
        String value = "a😀b"; // a(0) high(1) low(2) b(3)
        assertFalse(ChatMultilineText.isSurrogateBoundary(value, 2));
        assertTrue(ChatMultilineText.isSurrogateBoundary(value, 1));
        assertTrue(ChatMultilineText.isSurrogateBoundary(value, 3));
        assertEquals(1, ChatMultilineText.floorToBoundary(value, 2));
        assertEquals(3, ChatMultilineText.ceilToBoundary(value, 2));
        assertEquals(3, ChatMultilineText.floorToBoundary(value, 3));
        assertEquals(1, ChatMultilineText.ceilToBoundary(value, 1));
        assertEquals(0, ChatMultilineText.floorToBoundary(value, -5));
        assertEquals(4, ChatMultilineText.ceilToBoundary(value, 99));
    }

    // --- newline insertion -------------------------------------------------

    @Test
    void insertNewlineSplitsAtCursor() {
        ChatMultilineText.ReplacementResult end =
                ChatMultilineText.insertNewline("hello", 5, 5, 256);
        assertNotNull(end);
        assertEquals("hello\n", end.text());
        assertEquals(6, end.cursorPos());
        assertEquals(List.of("hello", ""), ChatMultilineText.splitLines(end.text()));

        ChatMultilineText.ReplacementResult start =
                ChatMultilineText.insertNewline("hello", 0, 0, 256);
        assertNotNull(start);
        assertEquals("\nhello", start.text());
        assertEquals(1, start.cursorPos());

        ChatMultilineText.ReplacementResult mid =
                ChatMultilineText.insertNewline("hello", 2, 2, 256);
        assertNotNull(mid);
        assertEquals("he\nllo", mid.text());
        assertEquals(3, mid.cursorPos());
    }

    @Test
    void insertNewlineReplacesSelectionInEitherDirection() {
        // cursor ahead of highlight: " wo" (5..8) is replaced by the newline.
        ChatMultilineText.ReplacementResult reversed =
                ChatMultilineText.insertNewline("hello world", 8, 5, 256);
        assertNotNull(reversed);
        assertEquals("hello\nrld", reversed.text());
        assertEquals(6, reversed.cursorPos());

        ChatMultilineText.ReplacementResult whole =
                ChatMultilineText.insertNewline("a\nb\nc", 0, 5, 256);
        assertNotNull(whole);
        assertEquals("\n", whole.text());
        assertEquals(1, whole.cursorPos());
    }

    @Test
    void insertNewlineHonoursThe256CapWithoutTruncating() {
        String maxed = "a".repeat(255);
        ChatMultilineText.ReplacementResult ok =
                ChatMultilineText.insertNewline(maxed, 255, 255, 256);
        assertNotNull(ok);
        assertEquals(256, ok.text().length());
        assertEquals(256, ok.cursorPos());

        assertNull(ChatMultilineText.insertNewline("a".repeat(256), 256, 256, 256));

        // Replacing a selection frees room under the cap.
        ChatMultilineText.ReplacementResult freed =
                ChatMultilineText.insertNewline("a".repeat(256), 10, 0, 256);
        assertNotNull(freed);
        assertEquals(247, freed.text().length());
        assertEquals("\n" + "a".repeat(246), freed.text());
        assertEquals(1, freed.cursorPos());
    }

    @Test
    void insertionNeverSplitsSurrogatePairs() {
        // Cursor inside the emoji pair expands to replace the whole emoji.
        ChatMultilineText.ReplacementResult inside =
                ChatMultilineText.insertNewline("a😀b", 2, 2, 256);
        assertNotNull(inside);
        assertEquals("a\nb", inside.text());
        assertEquals(2, inside.cursorPos());

        // 253 letters + emoji fill the cap exactly; one more char must refuse, not split.
        String filled = "a".repeat(253) + "😀";
        assertEquals(255, filled.length());
        assertNull(ChatMultilineText.insertNewline(filled, 255, 255, 255));
        ChatMultilineText.ReplacementResult fits =
                ChatMultilineText.insertNewline(filled, 255, 255, 256);
        assertNotNull(fits);
        assertEquals(256, fits.text().length());
        assertEquals('\n', fits.text().charAt(255));
        assertTrue(Character.isLowSurrogate(fits.text().charAt(254)));

        // A two-char insertion with one char of room refuses instead of cutting the pair.
        assertNull(ChatMultilineText.insertText("ab", 2, 2, "😀", 3));
        ChatMultilineText.ReplacementResult emoji =
                ChatMultilineText.insertText("ab", 2, 2, "😀", 4);
        assertNotNull(emoji);
        assertEquals("ab😀", emoji.text());
        assertEquals(4, emoji.cursorPos());
    }

    // --- vertical movement ---------------------------------------------------

    @Test
    void verticalMovementKeepsColumnAndClampsToShortLines() {
        String value = "abcd\nef\nghijkl";
        // Line 0 col 3 -> line 1 (len 2) clamps to its end (offset of the '\n' at 7).
        assertEquals(7, ChatMultilineText.verticalCursorOffset(value, 3, 1));
        // Line 1 col 2 -> line 2 col 2.
        assertEquals(10, ChatMultilineText.verticalCursorOffset(value, 7, 1));
        // Line 2 col 3 -> line 1 clamps to col 2.
        assertEquals(7, ChatMultilineText.verticalCursorOffset(value, 11, -1));
        // Column preserved when the target line is longer.
        assertEquals(4, ChatMultilineText.verticalCursorOffset("ab\ncdefgh", 1, 1));
    }

    @Test
    void verticalMovementStopsAtEdgesAndSingleLine() {
        assertEquals(-1, ChatMultilineText.verticalCursorOffset("abcd\nef", 0, -1));
        assertEquals(-1, ChatMultilineText.verticalCursorOffset("abcd\nef", 7, 1));
        assertEquals(-1, ChatMultilineText.verticalCursorOffset("abc", 1, 1));
        assertEquals(-1, ChatMultilineText.verticalCursorOffset("abc", 1, -1));
        assertEquals(-1, ChatMultilineText.verticalCursorOffset("a\nb", 0, 0));
        // Empty middle line participates like any other line.
        assertEquals(3, ChatMultilineText.verticalCursorOffset("ab\n\ncd", 4, -1));
        assertEquals(0, ChatMultilineText.verticalCursorOffset("ab\n\ncd", 3, -1));
        // Landing inside a surrogate pair floors to the pair start.
        assertEquals(3, ChatMultilineText.verticalCursorOffset("ab\n😀x", 1, 1));
    }

    @Test
    void wordSelectionTreatsNewlineAsSeparator() {
        assertArrayEquals(new int[] {0, 6}, ChatMultilineText.wordSelectionRange("hello world\nnext line", 2));
        assertArrayEquals(new int[] {6, 12}, ChatMultilineText.wordSelectionRange("hello world\nnext line", 8));
        assertArrayEquals(new int[] {6, 12}, ChatMultilineText.wordSelectionRange("hello world\nnext line", 11));
        // Exactly at a word start the backward scan first skips the separator before it,
        // matching vanilla EditBox word selection, so the range starts at the prior word.
        assertArrayEquals(new int[] {6, 17}, ChatMultilineText.wordSelectionRange("hello world\nnext line", 12));
    }

    @Test
    void wordSelectionRangeAtEdgesAndInsidePair() {
        String value = "hello world\nnext line";
        assertArrayEquals(new int[] {0, 6}, ChatMultilineText.wordSelectionRange(value, 0));
        assertArrayEquals(new int[] {17, 21}, ChatMultilineText.wordSelectionRange(value, 21));
        // Position inside a surrogate pair floors to the pair start (index 1) first.
        assertArrayEquals(new int[] {0, 5}, ChatMultilineText.wordSelectionRange("a😀b c", 2));
        assertArrayEquals(new int[] {0, 0}, ChatMultilineText.wordSelectionRange("", 0));
    }

    @Test
    void insertionClampsOutOfRangeCursorsAndNonPositiveCap() {
        ChatMultilineText.ReplacementResult beforeStart =
                ChatMultilineText.insertNewline("abc", -5, -5, 256);
        assertNotNull(beforeStart);
        assertEquals("\nabc", beforeStart.text());
        assertEquals(1, beforeStart.cursorPos());

        ChatMultilineText.ReplacementResult afterEnd =
                ChatMultilineText.insertNewline("abc", 99, 99, 256);
        assertNotNull(afterEnd);
        assertEquals("abc\n", afterEnd.text());
        assertEquals(4, afterEnd.cursorPos());

        // A non-positive cap falls back to the 256 chat cap.
        assertNull(ChatMultilineText.insertNewline("a".repeat(256), 256, 256, 0));
        ChatMultilineText.ReplacementResult capped =
                ChatMultilineText.insertNewline("a".repeat(255), 255, 255, 0);
        assertNotNull(capped);
        assertEquals(256, capped.text().length());
    }

    @Test
    void nonPositiveLineHeightAndExtremeDeltasAreSafe() {
        assertEquals(25, ChatMultilineText.maxVisibleRows(240, 0));
        assertEquals(30, ChatMultilineText.widgetHeight(3, 0));
        assertEquals(-1, ChatMultilineText.verticalCursorOffset("a\nb", 0, Integer.MAX_VALUE));
        assertEquals(-1, ChatMultilineText.verticalCursorOffset("a\nb", 2, Integer.MIN_VALUE));
    }

    // --- panel geometry -------------------------------------------------------

    @Test
    void singleRowGeometryMatchesVanillaChatStrip() {
        assertEquals(228, ChatMultilineText.bottomRowTextY(240));
        assertEquals(228, ChatMultilineText.widgetY(240, 1, 9));
        assertEquals(12, ChatMultilineText.widgetHeight(1, 9));
        assertEquals(226, ChatMultilineText.panelTop(240, 1, 9));
        assertEquals(238, ChatMultilineText.panelBottom(240));
    }

    @Test
    void multilineGeometryExpandsUpwards() {
        assertEquals(210, ChatMultilineText.widgetY(240, 3, 9));
        assertEquals(30, ChatMultilineText.widgetHeight(3, 9));
        assertEquals(208, ChatMultilineText.panelTop(240, 3, 9));
        assertEquals(32, ChatMultilineText.widgetHeight(3, 10));
    }

    @Test
    void visibleRowsHaveNoFixedCapOnlyTheScreenLimit() {
        assertEquals(25, ChatMultilineText.maxVisibleRows(240, 9));
        assertEquals(23, ChatMultilineText.maxVisibleRows(240, 10));
        assertEquals(159, ChatMultilineText.maxVisibleRows(1440, 9));
        assertTrue(ChatMultilineText.maxVisibleRows(1440, 9) > 100);
        assertEquals(2, ChatMultilineText.visibleRows(2, 240, 9));
        assertEquals(25, ChatMultilineText.visibleRows(100, 240, 9));
        assertEquals(1, ChatMultilineText.visibleRows(5, 10, 9));
        assertEquals(1, ChatMultilineText.maxVisibleRows(0, 9));
        for (int height : new int[] {100, 240, 480}) {
            int visible = ChatMultilineText.visibleRows(999, height, 9);
            assertTrue(
                    ChatMultilineText.panelTop(height, visible, 9) >= ChatMultilineText.TOP_MARGIN_PX,
                    "panel top must respect the 4px margin at height " + height);
        }
    }

    @Test
    void scrollWindowMovesMinimallyToKeepTheCursorVisible() {
        assertEquals(0, ChatMultilineText.clampScrollWindow(0, 10, 0, 3));
        assertEquals(0, ChatMultilineText.clampScrollWindow(0, 10, 2, 3));
        assertEquals(1, ChatMultilineText.clampScrollWindow(0, 10, 3, 3));
        assertEquals(7, ChatMultilineText.clampScrollWindow(0, 10, 9, 3));
        assertEquals(7, ChatMultilineText.clampScrollWindow(99, 10, 9, 3));
        assertEquals(5, ChatMultilineText.clampScrollWindow(7, 10, 5, 3));
        assertEquals(2, ChatMultilineText.clampScrollWindow(2, 10, 4, 3));
        assertEquals(0, ChatMultilineText.clampScrollWindow(0, 2, 1, 10));
    }

    // --- horizontal scrolling ---------------------------------------------------

    @Test
    void horizontalStartKeepsCursorInsideTheInnerWidth() {
        assertEquals(4, ChatMultilineText.horizontalStart("abcdefghij", 9, 5, CHAR_WIDTH));
        assertEquals(5, ChatMultilineText.horizontalStart("abcdefghij", 10, 5, CHAR_WIDTH));
        assertEquals(0, ChatMultilineText.horizontalStart("abcdefghij", 3, 5, CHAR_WIDTH));
        assertEquals(0, ChatMultilineText.horizontalStart("abc", 3, 5, CHAR_WIDTH));
        assertEquals(0, ChatMultilineText.horizontalStart("abcdefghij", 0, 5, CHAR_WIDTH));
        assertEquals(0, ChatMultilineText.horizontalStart("abcdefghij", 9, 0, CHAR_WIDTH));
        assertEquals(1, ChatMultilineText.horizontalStart("Wabcd", 5, 4, WIDE_W_WIDTH));
        assertEquals(3, ChatMultilineText.horizontalStart("abWcd", 5, 4, WIDE_W_WIDTH));
        // Start is ceiled out of the surrogate pair it would otherwise split (B-288 patrol
        // A-1): flooring to 2 would widen the window to substring(2,8) length 6 > 5 and
        // hide the cursor; ceiling gives start 4 with substring(4,8) length 4 <= 5.
        assertEquals(4, ChatMultilineText.horizontalStart("😀😀😀😀", 8, 5, CHAR_WIDTH));
        // A single glyph wider than the inner width keeps start == cursor.
        assertEquals(1, ChatMultilineText.horizontalStart("W", 1, 2, WIDE_W_WIDTH));
        assertEquals(2, ChatMultilineText.horizontalStart("😀a", 2, 1, CHAR_WIDTH));
    }

    @Test
    void horizontalStartAlwaysSatisfiesWindowInvariant() {
        assertHorizontalWindow("😀😀😀😀", 8, 5, CHAR_WIDTH);
        assertHorizontalWindow("😀😀😀😀", 7, 5, CHAR_WIDTH);
        assertHorizontalWindow("abcdefghij", 9, 5, CHAR_WIDTH);
        assertHorizontalWindow("abcdefghij", 10, 5, CHAR_WIDTH);
        assertHorizontalWindow("abcdefghij", 3, 5, CHAR_WIDTH);
        assertHorizontalWindow("abWcd", 5, 4, WIDE_W_WIDTH);
        assertHorizontalWindow("Wabcd", 5, 4, WIDE_W_WIDTH);
        assertHorizontalWindow("W", 1, 2, WIDE_W_WIDTH);
        assertHorizontalWindow("😀a", 2, 1, CHAR_WIDTH);
        assertHorizontalWindow("a😀b😀c", 6, 3, CHAR_WIDTH);
    }

    private static void assertHorizontalWindow(
            String line, int cursorColumn, int innerWidth, ToIntFunction<String> widthOf) {
        int flooredCursor = ChatMultilineText.floorToBoundary(line, cursorColumn);
        int start = ChatMultilineText.horizontalStart(line, cursorColumn, innerWidth, widthOf);
        assertTrue(
                ChatMultilineText.isSurrogateBoundary(line, start),
                "start must be a surrogate boundary: " + start + " in " + line);
        assertTrue(
                start >= 0 && start <= flooredCursor,
                "start must be within [0,cursor]: start=" + start + " cursor=" + flooredCursor);
        int windowWidth = widthOf.applyAsInt(line.substring(start, flooredCursor));
        assertTrue(
                windowWidth <= innerWidth || start == flooredCursor,
                "window width " + windowWidth + " must fit inner " + innerWidth
                        + " or start==cursor (start=" + start + ", cursor=" + flooredCursor + ")");
    }

    @Test
    void columnAtPixelResolvesClicksByCodepoint() {
        assertEquals(5, ChatMultilineText.columnAtPixel("abcdefgh", 2, 3, 100, CHAR_WIDTH));
        assertEquals(2, ChatMultilineText.columnAtPixel("abcdefgh", 2, 0, 100, CHAR_WIDTH));
        assertEquals(6, ChatMultilineText.columnAtPixel("abcdefgh", 2, 99, 4, CHAR_WIDTH));
        assertEquals(8, ChatMultilineText.columnAtPixel("abcdefgh", 8, 5, 100, CHAR_WIDTH));
        assertEquals(1, ChatMultilineText.columnAtPixel("Wabc", 0, 3, 100, WIDE_W_WIDTH));
        assertEquals(2, ChatMultilineText.columnAtPixel("Wabc", 0, 4, 100, WIDE_W_WIDTH));
        assertEquals(0, ChatMultilineText.columnAtPixel("😀a", 0, 1, 100, CHAR_WIDTH));
    }

    // --- send normalization reference ---------------------------------------------

    @Test
    void normalizeForSendApproximatesVanillaWhitespaceCollapse() {
        assertEquals("a b c", ChatMultilineText.normalizeForSend("  a\n\n b\tc  "));
        assertEquals("a b", ChatMultilineText.normalizeForSend("a b"));
        assertEquals("", ChatMultilineText.normalizeForSend(""));
        assertEquals("", ChatMultilineText.normalizeForSend(null));
        assertEquals("", ChatMultilineText.normalizeForSend(" \n\t "));
        assertEquals(256, ChatMultilineText.normalizeForSend("a".repeat(300)).length());
        String split = ChatMultilineText.normalizeForSend("a".repeat(255) + "😀x");
        assertEquals(255, split.length());
        assertEquals('a', split.charAt(254));
    }

    // --- source contracts -----------------------------------------------------------

    @Test
    void mixinsJsonRegistersTheMultilineMixins() {
        String json = readModuleText("src/client/resources/fugu-companion.client.mixins.json");
        assertTrue(json.contains("\"EditBoxMixin\""), "EditBoxMixin must be registered");
        assertTrue(json.contains("\"MultilineChatAccessor\""), "MultilineChatAccessor must be registered");
    }

    @Test
    void emojiAutocompleteConfirmExcludesShiftEnter() {
        String source =
                readModuleText(
                        "src/client/java/dev/fugu/companion/fabric/client/ChatEmojiUi.java");
        String compact = source.replaceAll("\\s+", "");
        assertTrue(
                compact.contains("event.isConfirmation()&&!event.hasShiftDown()"),
                "Shift+Enter must never confirm emoji autocomplete");
    }

    private static String readModuleText(String moduleRelative) {
        Path path = Path.of(moduleRelative);
        if (!Files.exists(path)) {
            path = Path.of("fugu-companion-fabric/" + moduleRelative);
        }
        assertTrue(Files.exists(path), "module file missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }
}
