package dev.fugu.companion.client.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.ui.McUiPalette;
import org.junit.jupiter.api.Test;

class JukeboxUiLabelsTest {
    @Test
    void filterTypeFormatsAllExpectedBranches() {
        assertEquals("ローシェルフ", JukeboxUiLabels.formatFilterType("LOW_SHELF"));
        assertEquals("ローシェルフ", JukeboxUiLabels.formatFilterType(" lowshelf "));
        assertEquals("ピーキング", JukeboxUiLabels.formatFilterType("PEAKING"));
        assertEquals("ハイシェルフ", JukeboxUiLabels.formatFilterType("HIGH_SHELF"));
        assertEquals("ハイシェルフ", JukeboxUiLabels.formatFilterType("highshelf"));
        assertEquals("不明", JukeboxUiLabels.formatFilterType(null));
        assertEquals("不明", JukeboxUiLabels.formatFilterType("  "));
        assertEquals("BAND_PASS", JukeboxUiLabels.formatFilterType(" BAND_PASS "));
    }

    @Test
    void ingestStateFormatsAllExpectedBranches() {
        assertEquals("待機中", JukeboxUiLabels.formatIngestState("QUEUED"));
        assertEquals("取得中", JukeboxUiLabels.formatIngestState("DOWNLOADING"));
        assertEquals("解析中", JukeboxUiLabels.formatIngestState("analyzing"));
        assertEquals("ジャケ検索", JukeboxUiLabels.formatIngestState("COVER_SEARCH"));
        assertEquals("取込完了", JukeboxUiLabels.formatIngestState("DONE"));
        assertEquals("エラー", JukeboxUiLabels.formatIngestState("ERROR"));
        assertEquals("", JukeboxUiLabels.formatIngestState(null));
        assertEquals("", JukeboxUiLabels.formatIngestState(""));
        assertEquals("CUSTOM", JukeboxUiLabels.formatIngestState(" CUSTOM "));
    }

    @Test
    void gainDbUsesConsistentHalfDbPrecision() {
        assertEquals("+5.5dB", JukeboxUiLabels.formatGainDb(5.5));
        assertEquals("+5.5dB", JukeboxUiLabels.formatGainDb(5.49));
        assertEquals("-2.0dB", JukeboxUiLabels.formatGainDb(-2.0));
        assertEquals("0.0dB", JukeboxUiLabels.formatGainDb(0.0));
        assertEquals("0.0dB", JukeboxUiLabels.formatGainDb(-0.0));
        assertEquals("0.0dB", JukeboxUiLabels.formatGainDb(-0.1));
        assertEquals("0.0dB", JukeboxUiLabels.formatGainDb(Double.NaN));
        assertEquals("+0.5dB", JukeboxUiLabels.formatGainDb(0.26));
        assertEquals(5.5, JukeboxUiLabels.snapGainDb(5.49));
        assertEquals(0.0, JukeboxUiLabels.snapGainDb(-0.1));
    }

    @Test
    void pageLabelClampsAndFormatsInJapanese() {
        assertEquals("ページ 1 / 3（24 曲）", JukeboxUiLabels.formatPageLabel(0, 3, 24));
        assertEquals("ページ 1 / 1（0 曲）", JukeboxUiLabels.formatPageLabel(0, 0, -5));
        assertEquals("ページ 2 / 2（15 曲）", JukeboxUiLabels.formatPageLabel(9, 2, 15));
        assertEquals("ページ 1 / 2（15 曲）", JukeboxUiLabels.formatPageLabel(-1, 2, 15));
    }

    @Test
    void sourceBadgeCoversAllSixVariants() {
        assertEquals("自分", JukeboxUiLabels.formatSourceBadge(true, false, false, "NONE", "fugubot1", false));
        assertEquals("背負い", JukeboxUiLabels.formatSourceBadge(true, true, false, "NONE", "fugubot1", false));
        assertEquals(
                "同期(3D): fugubot2",
                JukeboxUiLabels.formatSourceBadge(false, false, true, "3D", "fugubot2", false));
        assertEquals(
                "同期(2D): fugubot2",
                JukeboxUiLabels.formatSourceBadge(false, false, true, "2D", "fugubot2", false));
        assertEquals(
                "他: fugubot2",
                JukeboxUiLabels.formatSourceBadge(false, false, false, "3D", "fugubot2", false));
        assertEquals(
                "バニラレコード",
                JukeboxUiLabels.formatSourceBadge(true, false, false, "3D", "fugubot1", true));
        assertEquals("他: 不明", JukeboxUiLabels.formatSourceBadge(false, false, false, "3D", "  ", false));
    }

    @Test
    void distanceBadgeAndDurationAndActionConstantsMatchSpec() {
        assertEquals("3D 6.4m", JukeboxUiLabels.formatTargetDistanceBadge(true, 6.4, 48.0));
        assertEquals("3D 48.0m", JukeboxUiLabels.formatTargetDistanceBadge(true, 48.0, 48.0));
        assertEquals("2D 64m", JukeboxUiLabels.formatTargetDistanceBadge(true, 64.2, 48.0));
        assertEquals("2D 別世界", JukeboxUiLabels.formatTargetDistanceBadge(false, 5.0, 48.0));

        assertEquals("0:00", JukeboxUiLabels.formatDurationMs(-100L));
        assertEquals("0:05", JukeboxUiLabels.formatDurationMs(5_000L));
        assertEquals("1:05", JukeboxUiLabels.formatDurationMs(65_000L));
        assertEquals("1:01:01", JukeboxUiLabels.formatDurationMs(3_661_000L));

        assertEquals("ジャケ再取得", JukeboxUiLabels.BTN_REFETCH_COVER);
        assertEquals("削除", JukeboxUiLabels.BTN_DELETE);
        assertEquals("同期聴取", JukeboxUiLabels.BTN_SYNC_START);
        assertEquals("同期解除", JukeboxUiLabels.BTN_SYNC_STOP);
        assertEquals("曲を取得", JukeboxUiLabels.BTN_GRAB);
        assertEquals("取得して再生", JukeboxUiLabels.BTN_GRAB_PLAY);
        assertEquals("再生バー編集", JukeboxUiLabels.BTN_HUD_EDIT);
        assertEquals("探す・連携", JukeboxUiLabels.TAB_DISCOVER);
        assertEquals("イコライザ", JukeboxUiLabels.TAB_EQ);
        assertEquals("楽曲検索", JukeboxUiLabels.DISCOVER_MODE_SEARCH);
        assertEquals("サブスク連携", JukeboxUiLabels.DISCOVER_MODE_SUBS);
    }

    @Test
    void jukeboxPalettePairsMeetWcagAaContrast() {
        // Stone panel & recessed well light-surface text
        for (int fg : new int[] {
            McUiPalette.TEXT_TITLE,
            McUiPalette.TEXT_PRIMARY,
            McUiPalette.TEXT_PRICE_GOLD,
            McUiPalette.TEXT_SELL_GREEN,
            McUiPalette.TEXT_ACCENT_BLUE,
            McUiPalette.TEXT_DANGER
        }) {
            assertTrue(McUiPalette.contrastRatio(fg, McUiPalette.PANEL_BG) >= 4.5);
        }
        assertTrue(McUiPalette.contrastRatio(McUiPalette.TEXT_PRIMARY, McUiPalette.WELL_BG) >= 4.5);

        // Parchment card text
        assertTrue(McUiPalette.contrastRatio(McUiPalette.PARCHMENT_TEXT, McUiPalette.PARCHMENT_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.PARCHMENT_THINKING, McUiPalette.PARCHMENT_BG) >= 4.5);

        // Dark EQ/Viz well, HUD backdrop & wood header
        for (int fg : new int[] {
            McUiPalette.DARK_TEXT_PRIMARY,
            McUiPalette.DARK_TEXT_MUTED,
            McUiPalette.DARK_GOLD,
            McUiPalette.DARK_GREEN,
            McUiPalette.DARK_AQUA,
            McUiPalette.DARK_CORAL_RED
        }) {
            assertTrue(McUiPalette.contrastRatio(fg, McUiPalette.COUNTER_BG) >= 4.5);
            assertTrue(McUiPalette.contrastRatio(fg, McUiPalette.STAGE_BG_TOP) >= 4.5);
        }
        assertTrue(McUiPalette.contrastRatio(McUiPalette.WOOD_HEADER_TEXT, McUiPalette.WOOD_BEVEL_DARK) >= 4.5);
    }
}
