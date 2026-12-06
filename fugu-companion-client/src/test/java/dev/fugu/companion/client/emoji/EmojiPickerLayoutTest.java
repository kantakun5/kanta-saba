package dev.fugu.companion.client.emoji;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EmojiPickerLayoutTest {
    @Test
    void parsesValidInsertionsAndRejectsInvalidOnes() {
        EmojiPickerLayout.ParsedInsertion parsed =
                EmojiPickerLayout.parseInsertion("fugu_emoji:123456789012345678:blob_cat");
        assertNotNull(parsed);
        assertEquals("123456789012345678", parsed.id());
        assertEquals("blob_cat", parsed.alias());

        assertNull(EmojiPickerLayout.parseInsertion(null));
        assertNull(EmojiPickerLayout.parseInsertion("other:123456789012345678:blob"));
        assertNull(EmojiPickerLayout.parseInsertion("fugu_emoji:123:blob"));
        assertNull(EmojiPickerLayout.parseInsertion("fugu_emoji:123456789012345678:bad-name"));
        assertNull(EmojiPickerLayout.parseInsertion("fugu_emoji:123456789012345678:"));
    }

    @Test
    void computesPickerAndAutocompleteGeometryWithoutOverlap() {
        assertPickerClearanceAndContainment(640, 360, 4);
        assertPickerClearanceAndContainment(320, 180, 2);

        EmojiPickerLayout.PickerGeometry picker = EmojiPickerLayout.pickerLayout(640, 360);
        EmojiPickerLayout.Rect cell0 = picker.gridCellRect(0);
        EmojiPickerLayout.Rect cell7 = picker.gridCellRect(7);
        assertEquals(0, picker.gridIndexAt(cell0.x() + 5, cell0.y() + 5, 0, 30));
        assertEquals(13, picker.gridIndexAt(cell7.x() + 5, cell7.y() + 5, 1, 30));
        assertEquals(-1, picker.gridIndexAt(cell7.x() + 5, cell7.y() + 5, 0, 5));

        assertEquals(1, EmojiPickerLayout.maxScrollRow(30));
        assertEquals(1, EmojiPickerLayout.clampScrollRow(99, 30));
        assertEquals(0, EmojiPickerLayout.clampScrollRow(-5, 30));

        EmojiPickerLayout.AutocompleteGeometry ac =
                EmojiPickerLayout.autocompleteLayout(640, 360, 4);
        assertEquals(4, ac.rowCount());
        EmojiPickerLayout.Rect row2 = ac.rowRect(2);
        assertEquals(2, ac.rowIndexAt(row2.x() + 10, row2.y() + 5));
    }

    private static void assertPickerClearanceAndContainment(
            int screenWidth, int screenHeight, int expectedRows) {
        EmojiPickerLayout.Rect btn = EmojiPickerLayout.chatEmojiButtonRect(screenWidth, screenHeight);
        int inputW = EmojiPickerLayout.chatInputWidth(screenWidth);
        assertTrue(4 + inputW < btn.x());

        EmojiPickerLayout.PickerGeometry picker = EmojiPickerLayout.pickerLayout(screenWidth, screenHeight);
        assertEquals(expectedRows, picker.visibleRows());
        assertTrue(picker.panel().x() >= 4);
        assertTrue(picker.panel().y() >= 4);
        assertTrue(picker.panel().bottom() <= btn.y());

        // Clean >= 2px clearance between header, searchBox, recentLabel, recentWell, gridLabel, gridWell, panel bottom
        assertTrue(picker.searchBox().y() - picker.header().bottom() >= 2);
        assertTrue(picker.recentLabelY() - picker.searchBox().bottom() >= 2);
        assertTrue(picker.recentWell().y() - (picker.recentLabelY() + EmojiPickerLayout.LABEL_HEIGHT) >= 2);
        assertTrue(picker.gridLabelY() - picker.recentWell().bottom() >= 2);
        assertTrue(picker.gridWell().y() - (picker.gridLabelY() + EmojiPickerLayout.LABEL_HEIGHT) >= 2);
        assertTrue(picker.gridWell().bottom() <= picker.panel().bottom() - 4);
        assertTrue(picker.scrollbar().bottom() <= picker.panel().bottom() - 4);

        // P2-3: all 6 vertical columns align identically between recent row and main grid
        assertEquals(picker.recentWell().x(), picker.gridWell().x());
        assertEquals(picker.recentWell().width(), picker.gridWell().width());
        for (int col = 0; col < EmojiPickerLayout.PICKER_COLS; col++) {
            assertEquals(picker.recentCellRect(col).x(), picker.gridCellRect(col).x());
            assertEquals(picker.recentCellRect(col).width(), picker.gridCellRect(col).width());
        }
    }
}
