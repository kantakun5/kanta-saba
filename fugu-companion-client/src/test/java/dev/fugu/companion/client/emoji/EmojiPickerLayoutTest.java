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

    // ---- B-296 anchored layouts (added; existing assertions above unchanged) ----

    @Test
    void anchoredPickerClampsPanelToHudBandAt640x360() {
        EmojiPickerLayout.AnchoredPickerGeometry picker =
                EmojiPickerLayout.pickerLayoutAnchored(640, 360, 348);
        assertTrue(picker.valid());
        assertTrue(picker.fits());
        assertEquals(316, picker.availableHeight());
        assertEquals(190, picker.panelHeight());
        assertEquals(4, picker.visibleRows());
        assertEquals(472, picker.panel().x());
        assertEquals(130, picker.panel().y());
        assertEquals(320, picker.panel().bottom());
        assertEquals(22, picker.searchBox().y() - picker.panel().y());
        assertEquals(49, picker.recentWell().y() - picker.panel().y());
        assertEquals(88, picker.gridWell().y() - picker.panel().y());
        assertEquals(90, picker.grid().y() - picker.panel().y());
        assertEquals(39, picker.recentLabelY() - picker.panel().y());
        assertEquals(78, picker.gridLabelY() - picker.panel().y());
        assertTrue(picker.gridWell().bottom() <= picker.panel().bottom() - 4);
        EmojiPickerLayout.Rect lastCell = picker.gridCellRect(23);
        assertEquals(23, picker.gridIndexAt(lastCell.x() + 5, lastCell.y() + 5, 0, 100));
    }

    @Test
    void anchoredPickerAt542x360And427x240() {
        EmojiPickerLayout.AnchoredPickerGeometry wide =
                EmojiPickerLayout.pickerLayoutAnchored(542, 360, 348);
        assertTrue(wide.valid());
        assertEquals(374, wide.panel().x());
        assertEquals(320, wide.panel().bottom());

        EmojiPickerLayout.AnchoredPickerGeometry small =
                EmojiPickerLayout.pickerLayoutAnchored(427, 240, 228);
        assertTrue(small.valid());
        assertEquals(196, small.availableHeight());
        assertEquals(190, small.panelHeight());
        assertEquals(4, small.visibleRows());
        assertEquals(259, small.panel().x());
        assertEquals(10, small.panel().y());
        assertEquals(200, small.panel().bottom());
    }

    @Test
    void anchoredPickerFollowsMultilineInput() {
        EmojiPickerLayout.AnchoredPickerGeometry fourLines =
                EmojiPickerLayout.pickerLayoutAnchored(640, 360, 321);
        assertEquals(319, fourLines.panel().bottom());
        assertEquals(129, fourLines.panel().y());

        EmojiPickerLayout.AnchoredPickerGeometry fiveLines =
                EmojiPickerLayout.pickerLayoutAnchored(640, 360, 312);
        assertEquals(306, fiveLines.availableHeight());
        assertEquals(190, fiveLines.panelHeight());
        assertEquals(120, fiveLines.panel().y());
        assertEquals(310, fiveLines.panel().bottom());
    }

    @Test
    void anchoredPickerAvailableHeightBoundary119Invalid120Valid() {
        EmojiPickerLayout.AnchoredPickerGeometry invalid =
                EmojiPickerLayout.pickerLayoutAnchored(640, 360, 125);
        assertTrue(!invalid.valid());
        assertTrue(!invalid.fits());
        assertEquals(119, invalid.availableHeight());
        assertEquals(119, invalid.panelHeight());
        assertEquals(0, invalid.visibleRows());
        assertEquals(0, invalid.panel().width());
        assertEquals(0, invalid.panel().height());
        assertEquals(0, invalid.searchBox().width());
        assertTrue(!invalid.panel().contains(5, 5));
        assertEquals(0, invalid.gridCellRect(0).width());
        assertEquals(0, invalid.recentCellRect(0).width());
        assertEquals(-1, invalid.gridIndexAt(5, 5, 0, 30));
        assertEquals(-1, invalid.recentIndexAt(5, 5, 6));

        EmojiPickerLayout.AnchoredPickerGeometry valid =
                EmojiPickerLayout.pickerLayoutAnchored(640, 360, 126);
        assertTrue(valid.valid());
        assertEquals(120, valid.availableHeight());
        assertEquals(120, valid.panelHeight());
        assertEquals(1, valid.visibleRows());
        assertEquals(4, valid.panel().y());
        assertEquals(124, valid.panel().bottom());
        assertTrue(valid.gridCellRect(5).width() > 0);
        assertEquals(0, valid.gridCellRect(6).width());
        EmojiPickerLayout.Rect cell5 = valid.gridCellRect(5);
        assertEquals(5, valid.gridIndexAt(cell5.x() + 5, cell5.y() + 5, 0, 30));
        assertTrue(valid.gridWell().bottom() <= valid.panel().bottom() - 4);
    }

    @Test
    void anchoredPickerVisibleRowsTruncateByPanelHeight() {
        assertEquals(0, EmojiPickerLayout.anchoredPickerVisibleRows(119));
        assertEquals(1, EmojiPickerLayout.anchoredPickerVisibleRows(120));
        assertEquals(1, EmojiPickerLayout.anchoredPickerVisibleRows(141));
        assertEquals(2, EmojiPickerLayout.anchoredPickerVisibleRows(142));
        assertEquals(2, EmojiPickerLayout.anchoredPickerVisibleRows(163));
        assertEquals(3, EmojiPickerLayout.anchoredPickerVisibleRows(164));
        assertEquals(3, EmojiPickerLayout.anchoredPickerVisibleRows(185));
        assertEquals(4, EmojiPickerLayout.anchoredPickerVisibleRows(186));
        assertEquals(4, EmojiPickerLayout.anchoredPickerVisibleRows(190));
        assertEquals(190, EmojiPickerLayout.anchoredPickerPanelHeight(316));
        assertEquals(100, EmojiPickerLayout.anchoredPickerPanelHeight(100));
        assertEquals(0, EmojiPickerLayout.anchoredPickerPanelHeight(-5));

        // sh=1000 keeps anchorBottom = panelHeight + 4 so availableHeight == panelHeight.
        assertEquals(1, EmojiPickerLayout.pickerLayoutAnchored(640, 1000, 147).visibleRows());
        assertEquals(2, EmojiPickerLayout.pickerLayoutAnchored(640, 1000, 148).visibleRows());
        assertEquals(2, EmojiPickerLayout.pickerLayoutAnchored(640, 1000, 169).visibleRows());
        assertEquals(3, EmojiPickerLayout.pickerLayoutAnchored(640, 1000, 170).visibleRows());
        assertEquals(3, EmojiPickerLayout.pickerLayoutAnchored(640, 1000, 191).visibleRows());
        assertEquals(4, EmojiPickerLayout.pickerLayoutAnchored(640, 1000, 192).visibleRows());
        assertEquals(4, EmojiPickerLayout.pickerLayoutAnchored(640, 1000, 196).visibleRows());
    }

    @Test
    void anchoredPickerInvalidOnDegenerateAnchor() {
        EmojiPickerLayout.AnchoredPickerGeometry picker =
                EmojiPickerLayout.pickerLayoutAnchored(640, 360, 0);
        assertTrue(!picker.valid());
        assertEquals(0, picker.availableHeight());
        assertEquals(0, picker.panelHeight());
        assertEquals(0, picker.visibleRows());
        assertEquals(0, picker.panel().width());
    }

    @Test
    void anchoredAutocompleteCapsRowsAndSitsOnAnchor() {
        EmojiPickerLayout.AnchoredAutocompleteGeometry ac =
                EmojiPickerLayout.autocompleteLayoutAnchored(640, 360, 10, 348);
        assertTrue(ac.valid());
        assertTrue(ac.fits());
        assertEquals(316, ac.availableHeight());
        assertEquals(6, ac.rowCount());
        assertEquals(4, ac.panel().x());
        assertEquals(172, ac.panel().width());
        assertEquals(102, ac.panel().height());
        assertEquals(218, ac.panel().y());
        assertEquals(320, ac.panel().bottom());
        EmojiPickerLayout.Rect row2 = ac.rowRect(2);
        assertEquals(253, row2.y());
        assertEquals(2, ac.rowIndexAt(row2.x() + 10, row2.y() + 5));

        EmojiPickerLayout.AnchoredAutocompleteGeometry three =
                EmojiPickerLayout.autocompleteLayoutAnchored(640, 360, 3, 348);
        assertEquals(3, three.rowCount());
        assertEquals(266, three.panel().y());
        assertEquals(320, three.panel().bottom());
    }

    @Test
    void anchoredAutocompleteInvalidWithoutRows() {
        EmojiPickerLayout.AnchoredAutocompleteGeometry none =
                EmojiPickerLayout.autocompleteLayoutAnchored(640, 360, 0, 348);
        assertTrue(!none.valid());
        assertEquals(316, none.availableHeight());
        assertEquals(0, none.rowCount());
        assertEquals(0, none.panel().width());
        assertEquals(0, none.rowRect(0).width());
        assertEquals(-1, none.rowIndexAt(10, 10));

        EmojiPickerLayout.AnchoredAutocompleteGeometry negative =
                EmojiPickerLayout.autocompleteLayoutAnchored(640, 360, -3, 348);
        assertTrue(!negative.valid());
        assertEquals(0, negative.rowCount());
    }

    @Test
    void anchoredAutocompleteFitBoundaryAndTruncation() {
        // sh=1000: anchorBottom = availableHeight + 4, inputTopY = anchorBottom + 2.
        EmojiPickerLayout.AnchoredAutocompleteGeometry oneRow =
                EmojiPickerLayout.autocompleteLayoutAnchored(640, 1000, 6, 28);
        assertTrue(oneRow.valid());
        assertEquals(22, oneRow.availableHeight());
        assertEquals(1, oneRow.rowCount());
        assertEquals(4, oneRow.panel().y());
        assertEquals(26, oneRow.panel().bottom());

        EmojiPickerLayout.AnchoredAutocompleteGeometry tooShort =
                EmojiPickerLayout.autocompleteLayoutAnchored(640, 1000, 6, 27);
        assertTrue(!tooShort.valid());
        assertEquals(21, tooShort.availableHeight());
        assertEquals(0, tooShort.rowCount());

        assertEquals(
                3, EmojiPickerLayout.autocompleteLayoutAnchored(640, 1000, 10, 60).rowCount());
        assertEquals(
                2, EmojiPickerLayout.autocompleteLayoutAnchored(640, 1000, 10, 59).rowCount());
    }

    @Test
    void anchoredAutocompleteKeepsExistingWidthRule() {
        assertEquals(
                92,
                EmojiPickerLayout.autocompleteLayoutAnchored(100, 360, 2, 348).panel().width());
        assertEquals(
                80,
                EmojiPickerLayout.autocompleteLayoutAnchored(50, 360, 2, 348).panel().width());
        assertEquals(
                4, EmojiPickerLayout.autocompleteLayoutAnchored(50, 360, 2, 348).panel().x());
    }
}
