package dev.fugu.companion.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.ui.McUiPalette;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;

class TabStatusStyleTest {
    private static final ToIntFunction<String> WIDTH = s -> s.length() * 6;

    @Test
    void everyStatusSharesTheSameInnerWidth() {
        int inner = TabStatusStyle.innerWidth(WIDTH);
        for (String label :
                new String[] {
                    TabFieldText.STATUS_ONLINE,
                    TabFieldText.STATUS_IDLE,
                    TabFieldText.STATUS_DND,
                    TabFieldText.STATUS_OFFLINE,
                    TabFieldText.STATUS_HIDDEN,
                    TabFieldText.STATUS_UNKNOWN
                }) {
            assertTrue(WIDTH.applyAsInt(label) <= inner, label);
        }
        // 8-cell labels have different pixel widths; the bracket does not.
        assertEquals(inner, TabStatusStyle.innerWidth(WIDTH));
    }

    @Test
    void labelsAreCenteredByPixelWidthNotByCharacterCount() {
        int inner = TabStatusStyle.innerWidth(WIDTH);
        int left = 6;
        int online = WIDTH.applyAsInt(TabFieldText.STATUS_ONLINE);
        int idle = WIDTH.applyAsInt(TabFieldText.STATUS_IDLE);
        int onlineX = TabStatusStyle.labelX(100, left, inner, online);
        int idleX = TabStatusStyle.labelX(100, left, inner, idle);
        assertEquals(100 + left + (inner - online) / 2, onlineX);
        assertEquals(100 + left + (inner - idle) / 2, idleX);
        assertTrue(idleX > onlineX, "the narrower label starts further right");
        assertEquals(
                100 + left + inner,
                TabStatusStyle.bracketRightX(100, left, inner));
    }

    @Test
    void statusLabelsAndColorsCoverEveryState() {
        assertEquals(TabStatusStyle.Status.ONLINE, TabStatusStyle.fromLabel("ONLINE").status());
        assertEquals(TabStatusStyle.Status.IDLE, TabStatusStyle.fromLabel("IDLE").status());
        assertEquals(TabStatusStyle.Status.DND, TabStatusStyle.fromLabel("DND").status());
        assertEquals(TabStatusStyle.Status.OFFLINE, TabStatusStyle.fromLabel("OFFLINE").status());
        assertEquals(TabStatusStyle.Status.HIDDEN, TabStatusStyle.fromLabel("非表示").status());
        assertEquals(TabStatusStyle.Status.UNKNOWN, TabStatusStyle.fromLabel("UNSUPPORTED").status());
        assertEquals("不明", TabStatusStyle.fromLabel("UNKNOWN").label());
        assertEquals("不明", TabStatusStyle.fromLabel("SOMETHING_NEW").label());
        assertTrue(TabStatusStyle.fromLabel("online").color() != TabStatusStyle.fromLabel("offline").color());
    }

    @Test
    void usesNonNeonMcUiV2PaletteTokens() {
        TabStatusStyle.Style online = TabStatusStyle.fromLabel("ONLINE");
        TabStatusStyle.Style idle = TabStatusStyle.fromLabel("IDLE");
        TabStatusStyle.Style dnd = TabStatusStyle.fromLabel("DND");
        TabStatusStyle.Style offline = TabStatusStyle.fromLabel("OFFLINE");
        TabStatusStyle.Style hidden = TabStatusStyle.fromLabel("HIDDEN");
        TabStatusStyle.Style unknown = TabStatusStyle.fromLabel("UNKNOWN");

        assertNotEquals(0xFF55FF55, online.color(), "neon green must not be used");
        assertEquals(McUiPalette.BAR_GOOD, online.color());
        assertEquals(McUiPalette.BAR_MID, idle.color());
        assertEquals(McUiPalette.BAR_LOW, dnd.color());
        assertEquals(McUiPalette.DARK_TEXT_MUTED, offline.color());
        assertEquals(McUiPalette.DARK_TEXT_MUTED, hidden.color());
        assertEquals(McUiPalette.DARK_TEXT_MUTED, unknown.color());
        // HIDDEN/UNKNOWN sit on the dark counter background, so the mid-grey tile
        // outline (too low contrast there) must not be used as the text color.
        assertNotEquals(McUiPalette.SLOT_TILE_OUTLINE, hidden.color(), "hidden must stay readable on dark");
        assertNotEquals(
                McUiPalette.SLOT_TILE_OUTLINE, unknown.color(), "unknown must stay readable on dark");
        assertTrue(
                McUiPalette.contrastRatio(hidden.color(), McUiPalette.COUNTER_BG) >= 4.5,
                "hidden text needs WCAG AA contrast on the dark counter");
        assertTrue(
                McUiPalette.contrastRatio(unknown.color(), McUiPalette.COUNTER_BG) >= 4.5,
                "unknown text needs WCAG AA contrast on the dark counter");
        assertEquals(McUiPalette.PANEL_BEVEL_DARK, online.bracketColor());
        assertEquals(McUiPalette.DISABLED_BTN_TEXT, hidden.bracketColor());
        assertTrue(
                McUiPalette.hslSaturation(online.color()) < 0.85,
                "online status color should stay non-neon");
    }

    @Test
    void legacyServerWordsStillMap() {
        assertEquals("online", TabFieldText.statusLabel("オンライン"));
        assertEquals("離席", TabFieldText.statusLabel("待機"));
        assertEquals("DND", TabFieldText.statusLabel("取込中"));
        assertEquals("offline", TabFieldText.statusLabel("オフライン"));
        assertEquals("非表示", TabFieldText.statusLabel("非公開"));
    }
}
