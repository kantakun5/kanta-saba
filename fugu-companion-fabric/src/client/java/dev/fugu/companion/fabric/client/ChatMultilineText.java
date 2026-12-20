package dev.fugu.companion.fabric.client;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Pure text/geometry logic for the B-288 multiline chat input (Shift+Enter newline).
 *
 * <p>No Minecraft types are referenced so the logic is unit-testable headlessly. Pixel
 * widths are supplied by the caller as a {@link ToIntFunction} over substrings (the
 * Minecraft side passes {@code Font::width}). All offsets are UTF-16 char indices, the
 * same unit as {@code EditBox} cursor/highlight positions; adjustment helpers never leave
 * an offset inside a surrogate pair.
 */
public final class ChatMultilineText {

    /** Vanilla chat input cap; kept by B-288 (the EditBox itself enforces the same value). */
    public static final int MAX_LENGTH = 256;

    /** The expanded panel may reach up to this many pixels from the top of the screen. */
    public static final int TOP_MARGIN_PX = 4;

    /** Background padding above the first visible row (matches vanilla single-row fill). */
    public static final int PANEL_TOP_PADDING_PX = 2;

    /** Background padding below the bottom row; panel bottom is {@code screenHeight - 2}. */
    public static final int PANEL_BOTTOM_PADDING_PX = 2;

    /** Vanilla chat input widget height for a single row. */
    public static final int BASE_WIDGET_HEIGHT_PX = 12;

    /** Fallback when the real font line height is unavailable (vanilla {@code Font} uses 9). */
    public static final int DEFAULT_LINE_HEIGHT_PX = 9;

    /** Result of replacing the selection with an insertion. */
    public record ReplacementResult(String text, int cursorPos) {}

    private ChatMultilineText() {}

    // --- line splitting -------------------------------------------------

    /** Splits on {@code '\n'} keeping empty lines, including a trailing empty line. */
    public static List<String> splitLines(String value) {
        String v = value == null ? "" : value;
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < v.length(); i++) {
            if (v.charAt(i) == '\n') {
                lines.add(v.substring(start, i));
                start = i + 1;
            }
        }
        lines.add(v.substring(start));
        return List.copyOf(lines);
    }

    public static int lineCount(String value) {
        String v = value == null ? "" : value;
        int count = 1;
        for (int i = 0; i < v.length(); i++) {
            if (v.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }

    /** Char offset of each line start; element 0 is always 0. */
    public static int[] lineStarts(String value) {
        String v = value == null ? "" : value;
        int[] starts = new int[lineCount(v)];
        int idx = 0;
        starts[0] = 0;
        for (int i = 0; i < v.length(); i++) {
            if (v.charAt(i) == '\n') {
                starts[++idx] = i + 1;
            }
        }
        return starts;
    }

    public static int lineStartOffset(String value, int line) {
        int[] starts = lineStarts(value);
        int clamped = Math.max(0, Math.min(starts.length - 1, line));
        return starts[clamped];
    }

    /** Length in chars of the given line, excluding its terminating {@code '\n'}. */
    public static int lineLength(String value, int line) {
        String v = value == null ? "" : value;
        int[] starts = lineStarts(v);
        int clamped = Math.max(0, Math.min(starts.length - 1, line));
        int start = starts[clamped];
        int end = clamped + 1 < starts.length ? starts[clamped + 1] - 1 : v.length();
        return Math.max(0, end - start);
    }

    // --- offsets / surrogate boundaries ----------------------------------

    public static int clampOffset(String value, int offset) {
        int len = value == null ? 0 : value.length();
        return Math.max(0, Math.min(len, offset));
    }

    /** True when {@code pos} does not fall between a high and a low surrogate. */
    public static boolean isSurrogateBoundary(String value, int pos) {
        if (value == null || pos <= 0 || pos >= value.length()) {
            return true;
        }
        return !(Character.isHighSurrogate(value.charAt(pos - 1))
                && Character.isLowSurrogate(value.charAt(pos)));
    }

    /** Largest boundary at or before {@code pos}. */
    public static int floorToBoundary(String value, int pos) {
        int clamped = clampOffset(value, pos);
        return isSurrogateBoundary(value, clamped) ? clamped : clamped - 1;
    }

    /** Smallest boundary at or after {@code pos}. */
    public static int ceilToBoundary(String value, int pos) {
        int clamped = clampOffset(value, pos);
        return isSurrogateBoundary(value, clamped) ? clamped : clamped + 1;
    }

    public static int cursorLine(String value, int offset) {
        String v = value == null ? "" : value;
        int clamped = clampOffset(v, offset);
        int line = 0;
        for (int i = 0; i < clamped; i++) {
            if (v.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    public static int cursorColumn(String value, int offset) {
        String v = value == null ? "" : value;
        int clamped = clampOffset(v, offset);
        return clamped - lineStartOffset(v, cursorLine(v, clamped));
    }

    /**
     * Selection range {@code [start, end]} for cursor/highlight, clamped to the text and
     * expanded outward so a replacement never removes half of a surrogate pair.
     */
    public static int[] selectionRange(String value, int cursorPos, int highlightPos) {
        String v = value == null ? "" : value;
        int lo = floorToBoundary(v, Math.min(cursorPos, highlightPos));
        int hi = ceilToBoundary(v, Math.max(cursorPos, highlightPos));
        if (hi < lo) {
            hi = lo;
        }
        return new int[] {lo, hi};
    }

    // --- insertion ---------------------------------------------------------

    /**
     * Replaces the selection with {@code insertion}. Returns {@code null} when the result
     * would exceed {@code maxLength} (never truncated, so a surrogate pair is never split
     * by the cap). The insertion itself must be well-formed text.
     */
    public static ReplacementResult insertText(
            String value, int cursorPos, int highlightPos, String insertion, int maxLength) {
        String v = value == null ? "" : value;
        String ins = insertion == null ? "" : insertion;
        int max = maxLength <= 0 ? MAX_LENGTH : maxLength;
        int[] range = selectionRange(v, cursorPos, highlightPos);
        int newLength = v.length() - (range[1] - range[0]) + ins.length();
        if (newLength > max) {
            return null;
        }
        String text = v.substring(0, range[0]) + ins + v.substring(range[1]);
        return new ReplacementResult(text, range[0] + ins.length());
    }

    /** Inserts one {@code '\n'} replacing the selection; {@code null} when over the cap. */
    public static ReplacementResult insertNewline(
            String value, int cursorPos, int highlightPos, int maxLength) {
        return insertText(value, cursorPos, highlightPos, "\n", maxLength);
    }

    // --- vertical cursor movement -------------------------------------------

    /**
     * New cursor offset after moving {@code deltaLines} (negative = up) from {@code cursorPos},
     * keeping the column where the target line is long enough and clamping to the target line
     * end otherwise. Returns {@code -1} when no line exists in that direction.
     */
    public static int verticalCursorOffset(String value, int cursorPos, int deltaLines) {
        if (deltaLines == 0) {
            return -1;
        }
        String v = value == null ? "" : value;
        int offset = floorToBoundary(v, cursorPos);
        int line = cursorLine(v, offset);
        int column = offset - lineStartOffset(v, line);
        int target = line + deltaLines;
        if (target < 0 || target >= lineCount(v)) {
            return -1;
        }
        int targetStart = lineStartOffset(v, target);
        int targetOffset = targetStart + Math.min(column, lineLength(v, target));
        return floorToBoundary(v, targetOffset);
    }

    /**
     * Word selection range around {@code pos} for double-click, mirroring vanilla
     * {@code EditBox} word selection (skip separators, then the word, then separators for
     * the end) with {@code '\n'} treated as a separator in addition to space.
     */
    public static int[] wordSelectionRange(String value, int pos) {
        String v = value == null ? "" : value;
        int p = floorToBoundary(v, pos);
        int start = p;
        while (start > 0 && isWordSeparator(v.charAt(start - 1))) {
            start--;
        }
        while (start > 0 && !isWordSeparator(v.charAt(start - 1))) {
            start--;
        }
        int end = p;
        while (end < v.length() && !isWordSeparator(v.charAt(end))) {
            end++;
        }
        while (end < v.length() && isWordSeparator(v.charAt(end))) {
            end++;
        }
        return new int[] {start, end};
    }

    private static boolean isWordSeparator(char c) {
        return c == ' ' || c == '\n' || c == '\t';
    }

    // --- panel geometry -------------------------------------------------------

    private static int lineHeightOrDefault(int lineHeight) {
        return lineHeight <= 0 ? DEFAULT_LINE_HEIGHT_PX : lineHeight;
    }

    /** Text Y of the bottom (base) row: the vanilla single-row input Y. */
    public static int bottomRowTextY(int screenHeight) {
        return screenHeight - BASE_WIDGET_HEIGHT_PX;
    }

    /**
     * How many rows fit between the 4px top margin and the bottom row. There is no fixed
     * cap; the screen height is the only limit (at least 1).
     */
    public static int maxVisibleRows(int screenHeight, int lineHeight) {
        int lh = lineHeightOrDefault(lineHeight);
        int minTopTextY = TOP_MARGIN_PX + PANEL_TOP_PADDING_PX;
        int bottom = bottomRowTextY(screenHeight);
        if (bottom < minTopTextY) {
            return 1;
        }
        return (bottom - minTopTextY) / lh + 1;
    }

    public static int visibleRows(int totalLines, int screenHeight, int lineHeight) {
        int total = Math.max(1, totalLines);
        return Math.max(1, Math.min(total, maxVisibleRows(screenHeight, lineHeight)));
    }

    /** Widget Y for {@code visibleRows} rows ending at the vanilla base row. */
    public static int widgetY(int screenHeight, int visibleRows, int lineHeight) {
        int lh = lineHeightOrDefault(lineHeight);
        int rows = Math.max(1, visibleRows);
        return bottomRowTextY(screenHeight) - (rows - 1) * lh;
    }

    public static int widgetHeight(int visibleRows, int lineHeight) {
        int lh = lineHeightOrDefault(lineHeight);
        int rows = Math.max(1, visibleRows);
        return BASE_WIDGET_HEIGHT_PX + (rows - 1) * lh;
    }

    /** Background top for the expanded panel; equals vanilla {@code height - 14} for one row. */
    public static int panelTop(int screenHeight, int visibleRows, int lineHeight) {
        return widgetY(screenHeight, visibleRows, lineHeight) - PANEL_TOP_PADDING_PX;
    }

    /** Background bottom; equals vanilla {@code height - 2}. */
    public static int panelBottom(int screenHeight) {
        return screenHeight - PANEL_BOTTOM_PADDING_PX;
    }

    /**
     * Minimally adjusted first visible line so {@code cursorLine} stays inside the window
     * of {@code visibleRows} rows out of {@code totalLines}. Feed the previous result back
     * in as {@code firstVisible} to get stable scrolling while the cursor moves inside.
     */
    public static int clampScrollWindow(
            int firstVisible, int totalLines, int cursorLine, int visibleRows) {
        int total = Math.max(1, totalLines);
        int vis = Math.max(1, visibleRows);
        int maxFirst = Math.max(0, total - vis);
        int first = Math.max(0, Math.min(maxFirst, firstVisible));
        int cursor = Math.max(0, Math.min(total - 1, cursorLine));
        if (cursor < first) {
            first = cursor;
        } else if (cursor >= first + vis) {
            first = cursor - vis + 1;
        }
        return Math.max(0, Math.min(maxFirst, first));
    }

    // --- horizontal scrolling ---------------------------------------------------

    /**
     * First visible char column of one long line so the cursor column is inside
     * {@code innerWidthPx}. Returns 0 when the whole line fits or the cursor is at the
     * line start. Widths are assumed monotonic in the substring length.
     *
     * <p>Contract (cursor already floored to a surrogate boundary): the returned start is
     * a surrogate boundary at or before the cursor and either
     * {@code width(substring(start, cursor)) <= innerWidthPx} holds, or
     * {@code start == cursor} when a single glyph alone is wider than the inner width.
     * The start is therefore ceiled out of a surrogate pair (never floored): flooring
     * would widen the window past {@code innerWidthPx} and could hide the cursor.
     */
    public static int horizontalStart(
            String line, int cursorColumn, int innerWidthPx, ToIntFunction<String> widthOf) {
        String s = line == null ? "" : line;
        ToIntFunction<String> width = widthOf == null ? String::length : widthOf;
        int inner = Math.max(0, innerWidthPx);
        int cursor = floorToBoundary(s, cursorColumn);
        if (inner <= 0 || cursor <= 0 || width.applyAsInt(s) <= inner) {
            return 0;
        }
        int start = cursor;
        while (start > 0 && width.applyAsInt(s.substring(start - 1, cursor)) <= inner) {
            start--;
        }
        // Ceil (not floor) out of a surrogate pair: flooring widens the window past
        // innerWidthPx and can push the cursor out of the visible substring.
        return ceilToBoundary(s, start);
    }

    /**
     * Column obtained by clicking {@code pixelOffset} pixels (from the visible start) into
     * a line: the furthest codepoint boundary whose prefix width fits the offset, mirroring
     * vanilla {@code plainSubstrByWidth} click resolution.
     */
    public static int columnAtPixel(
            String line,
            int startColumn,
            int pixelOffset,
            int innerWidthPx,
            ToIntFunction<String> widthOf) {
        String s = line == null ? "" : line;
        ToIntFunction<String> width = widthOf == null ? String::length : widthOf;
        int inner = Math.max(0, innerWidthPx);
        int start = floorToBoundary(s, startColumn);
        int px = Math.max(0, Math.min(inner, pixelOffset));
        if (px <= 0) {
            return start;
        }
        int col = start;
        while (col < s.length()) {
            int cand = col + Character.charCount(s.codePointAt(col));
            if (width.applyAsInt(s.substring(start, cand)) <= px) {
                col = cand;
            } else {
                break;
            }
        }
        return col;
    }

    // --- send normalization (reference only; real sending stays vanilla) -----------

    /**
     * Reference approximation of vanilla {@code ChatScreen.normalizeChatMessage}: trim,
     * collapse every whitespace run (newlines included) to one space, truncate to the
     * 256-char chat cap without splitting a surrogate pair. This is intentionally not
     * byte-identical to vanilla (commons-lang3 {@code normalizeSpace} also maps U+00A0
     * to a space, and vanilla truncation is a plain cut that can leave a trailing high
     * surrogate, which this reference drops). Sending itself is delegated to vanilla;
     * this exists for tests/previews.
     */
    public static String normalizeForSend(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        boolean pendingSpace = false;
        boolean started = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c)) {
                if (started) {
                    pendingSpace = true;
                }
            } else {
                if (pendingSpace) {
                    sb.append(' ');
                    pendingSpace = false;
                }
                sb.append(c);
                started = true;
            }
        }
        String result = sb.toString();
        if (result.length() > MAX_LENGTH) {
            result = result.substring(0, MAX_LENGTH);
            if (!result.isEmpty()
                    && Character.isHighSurrogate(result.charAt(result.length() - 1))) {
                result = result.substring(0, result.length() - 1);
            }
        }
        return result;
    }
}
