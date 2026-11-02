package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.Test;

class InlineThumbTest {
    @Test
    void fitsInsideDefaultBoxAndDoesNotUpscale() {
        assertEquals(9, InlineThumbLayout.lineHeight(0));
        assertEquals(72, InlineThumbLayout.blockHeight(0));
        assertEquals(18, InlineThumbLayout.lineHeight(1));
        assertEquals(200, InlineThumbLayout.maxWidth(320));
        assertEquals(92, InlineThumbLayout.maxWidth(100));
        assertEquals(1, InlineThumbLayout.maxWidth(4));
        assertEquals(35, InlineThumbLayout.spaceCount(4, 140));
        assertEquals(10, InlineThumbLayout.spaceCount(0, 10));
        assertEquals(1, InlineThumbLayout.spaceCount(4, 1));
        assertFalse(InlineThumbLayout.blockFull(0, 27, 9));
        assertTrue(InlineThumbLayout.blockFull(0, 72, 9));

        InlineThumbLayout.Box wide = InlineThumbLayout.fit(400, 200, 200, 72);
        assertEquals(144, wide.width());
        assertEquals(72, wide.height());
        InlineThumbLayout.Box tall = InlineThumbLayout.fit(100, 400, 200, 72);
        assertEquals(18, tall.width());
        assertEquals(72, tall.height());
        InlineThumbLayout.Box square = InlineThumbLayout.fit(1000, 1000, 200, 72);
        assertEquals(72, square.width());
        assertEquals(72, square.height());
        InlineThumbLayout.Box small = InlineThumbLayout.fit(20, 10, 200, 72);
        assertEquals(20, small.width());
        assertEquals(10, small.height());
        assertEquals(new InlineThumbLayout.Box(1, 1), InlineThumbLayout.fit(0, 10, 200, 72));
    }

    @Test
    void sizingDefaultsToLargeGuiBoxAndMigratesTheOldFour() {
        InlineThumbSettings.Sizing defaults = InlineThumbSettings.sizing(new Properties());
        assertEquals(200, defaults.widthPx());
        assertEquals(72, defaults.heightPx());
        assertEquals(0, defaults.heightLines());
        assertTrue(defaults.useHeightPx());

        Properties oldDefault = new Properties();
        oldDefault.setProperty(InlineThumbSettings.HEIGHT_KEY, "4");
        InlineThumbSettings.Sizing migrated = InlineThumbSettings.sizing(oldDefault);
        assertEquals(72, migrated.heightPx());
        assertTrue(migrated.useHeightPx());

        Properties oldSix = new Properties();
        oldSix.setProperty(InlineThumbSettings.HEIGHT_KEY, "6");
        InlineThumbSettings.Sizing legacy = InlineThumbSettings.sizing(oldSix);
        assertEquals(0, legacy.heightPx());
        assertEquals(6, legacy.heightLines());
        assertFalse(legacy.useHeightPx());

        Properties both = new Properties();
        both.setProperty(InlineThumbSettings.WIDTH_PX_KEY, "240");
        both.setProperty(InlineThumbSettings.HEIGHT_PX_KEY, "90");
        both.setProperty(InlineThumbSettings.HEIGHT_KEY, "6");
        InlineThumbSettings.Sizing preferred = InlineThumbSettings.sizing(both);
        assertEquals(240, preferred.widthPx());
        assertEquals(90, preferred.heightPx());
        assertEquals(0, preferred.heightLines());
        assertTrue(preferred.useHeightPx());
    }

    @Test
    void thumbSettingValuesClampToTheirRanges() {
        assertEquals(200, InlineThumbSettings.widthPx((String) null));
        assertEquals(200, InlineThumbSettings.widthPx(""));
        assertEquals(200, InlineThumbSettings.widthPx("nope"));
        assertEquals(32, InlineThumbSettings.widthPx("1"));
        assertEquals(240, InlineThumbSettings.widthPx(" 240 "));
        assertEquals(320, InlineThumbSettings.widthPx("999"));

        assertEquals(0, InlineThumbSettings.heightPx((String) null));
        assertEquals(0, InlineThumbSettings.heightPx(""));
        assertEquals(0, InlineThumbSettings.heightPx("nope"));
        assertEquals(0, InlineThumbSettings.heightPx("0"));
        assertEquals(18, InlineThumbSettings.heightPx("1"));
        assertEquals(72, InlineThumbSettings.heightPx("72"));
        assertEquals(90, InlineThumbSettings.heightPx("999"));

        assertEquals(8, InlineThumbSettings.heightLines((String) null));
        assertEquals(7, InlineThumbSettings.heightLines(" 7 "));
        assertEquals(2, InlineThumbSettings.heightLines("1"));
        assertEquals(10, InlineThumbSettings.heightLines("11"));
    }

    @Test
    void thumbHeightRoundsToWholeChatRows() {
        assertEquals(8, InlineThumbLayout.rowsForHeight(72, 9));
        assertEquals(4, InlineThumbLayout.rowsForHeight(72, 18));
        assertEquals(3, InlineThumbLayout.rowsForHeight(72, 27));
        assertEquals(10, InlineThumbLayout.rowsForHeight(90, 9));
        assertEquals(2, InlineThumbLayout.rowsForHeight(1, 9));
    }

    @Test
    void autoShowLeavesAGapForAManualClick() {
        assertTrue(InlineThumbLayout.maySendAuto(0, 0, 0));
        assertFalse(InlineThumbLayout.maySendAuto(5_999, 1_000, 0));
        assertTrue(InlineThumbLayout.maySendAuto(6_000, 1_000, 0));
        assertFalse(InlineThumbLayout.maySendAuto(20_000, 0, 20_001));
        assertEquals(1f, InlineThumbLayout.lineAlpha(100, 100, false));
        assertEquals(1f, InlineThumbLayout.lineAlpha(280, 100, false));
        assertEquals(0f, InlineThumbLayout.lineAlpha(300, 100, false));
        assertEquals(1f, InlineThumbLayout.lineAlpha(300, 100, true));
    }

    @Test
    void lruDropsTheOldestAndKeepsTouchedKeys() {
        ThumbLru<String> lru = new ThumbLru<>(2);
        assertTrue(lru.put("a", "A").isEmpty());
        assertTrue(lru.put("b", "B").isEmpty());
        assertEquals(List.of("A"), lru.put("c", "C"));
        assertFalse(lru.contains("a"));
        assertEquals("B", lru.get("b"));
        assertEquals(List.of("C"), lru.put("d", "D"));
        assertEquals(List.of("B"), lru.retain(Set.of("d")));
        assertEquals(1, lru.size());
        assertTrue(lru.contains("d"));
        assertEquals(List.of("D"), lru.retain(Set.of()));
        assertEquals(0, lru.size());
    }

    @Test
    void pixelScaleAveragesABlock() {
        int[] src = new int[] {0xFF000001, 0xFF000003, 0xFF000005, 0xFF000007};
        int[] out = ThumbPixels.scale(src, 2, 2, 1, 1);
        assertEquals(1, out.length);
        assertEquals(0xFF000004, out[0]);
        assertNull(ThumbPixels.scale(src, 3, 3, 1, 1));
        assertNull(ThumbPixels.scale(null, 1, 1, 1, 1));

        int[] wide = new int[] {0xFF000000, 0xFF000003, 0xFF000009};
        int[] weighted = ThumbPixels.scale(wide, 3, 1, 2, 1);
        assertEquals(0xFF000001, weighted[0]);
        assertEquals(0xFF000007, weighted[1]);

        int[] checker =
                new int[] {
                    0xFF000000, 0xFF0000FF, 0xFF000000, 0xFF0000FF,
                    0xFF0000FF, 0xFF000000, 0xFF0000FF, 0xFF000000,
                    0xFF000000, 0xFF0000FF, 0xFF000000, 0xFF0000FF,
                    0xFF0000FF, 0xFF000000, 0xFF0000FF, 0xFF000000
                };
        int[] blocks = ThumbPixels.scale(checker, 4, 4, 2, 2);
        assertEquals(0xFF000080, blocks[0]);
        assertEquals(0xFF000080, blocks[3]);
    }

    @Test
    void textureUsesPhysicalPixelsAndCapsTheLongSide() {
        assertEquals(4.0, InlineThumbLayout.pixelsPerUnit(4, 1.0));
        assertEquals(2.0, InlineThumbLayout.pixelsPerUnit(4, 0.5));
        assertEquals(0.5, InlineThumbLayout.pixelsPerUnit(0, 0.5));
        assertEquals(1.0, InlineThumbLayout.pixelsPerUnit(-2, 1.0));
        assertEquals(3.0, InlineThumbLayout.pixelsPerUnit(3, Double.NaN));

        assertEquals(new InlineThumbLayout.Box(144, 144), InlineThumbLayout.textureSize(2000, 2000, 36, 36, 4));
        assertEquals(new InlineThumbLayout.Box(512, 128), InlineThumbLayout.textureSize(4000, 1000, 140, 35, 4));
        assertEquals(new InlineThumbLayout.Box(20, 10), InlineThumbLayout.textureSize(20, 10, 20, 10, 4));
        assertEquals(new InlineThumbLayout.Box(100, 100), InlineThumbLayout.textureSize(100, 100, 36, 36, 4));
        assertEquals(new InlineThumbLayout.Box(36, 36), InlineThumbLayout.textureSize(1000, 1000, 36, 36, 0));
        assertEquals(new InlineThumbLayout.Box(1, 1), InlineThumbLayout.textureSize(0, 10, 36, 36, 4));
        InlineThumbLayout.Box capped = InlineThumbLayout.textureSize(8000, 2000, 140, 36, 8);
        assertEquals(new InlineThumbLayout.Box(512, 132), capped);
        assertTrue(Math.max(capped.width(), capped.height()) <= InlineThumbLayout.TEXTURE_EDGE);

        assertFalse(InlineThumbLayout.needsLinear(144, 144, 36, 36, 4));
        assertTrue(InlineThumbLayout.needsLinear(100, 100, 36, 36, 4));
        assertTrue(InlineThumbLayout.needsLinear(512, 128, 140, 35, 4));
        assertFalse(InlineThumbLayout.needsLinear(72, 72, 36, 36, 4));
        assertEquals(18, InlineThumbLayout.blockHeight(0, 2));
        assertEquals(90, InlineThumbLayout.blockHeight(0, 10));
        assertEquals(18, InlineThumbLayout.blockHeight(0, 1));
        assertEquals(90, InlineThumbLayout.blockHeight(0, 11));
        assertTrue(InlineThumbLayout.blockFull(0, 18, 9, 2));
        assertFalse(InlineThumbLayout.blockFull(0, 18, 9, 4));
    }

    @Test
    void readsImageLinesAndShowCommands() {
        assertEquals("deadbeef", MediaLineRef.fromPlain("[画像] A クリックで見る id=deadbeef"));
        assertEquals("deadbeef", MediaLineRef.fromPlain("[画像] A クリックで見る id=DEADBEEF"));
        String uuid = "12345678-1234-1234-1234-123456789abc";
        assertEquals(uuid, MediaLineRef.fromPlain("[画像] me クリックで見る id=" + uuid));
        assertTrue(MediaLineRef.isUuid(uuid));
        assertFalse(MediaLineRef.isUuid("deadbeef"));
        assertNull(MediaLineRef.fromPlain("hello id=deadbeef"));
        assertNull(MediaLineRef.fromPlain("[画像] クリックで見る id=nope"));
        assertEquals("deadbeef", MediaLineRef.commandTarget("media show deadbeef"));
        assertEquals("deadbeef", MediaLineRef.commandTarget("/media show DEADBEEF"));
        assertNull(MediaLineRef.commandTarget("media show deadbeef extra"));
        assertNull(MediaLineRef.commandTarget("/say hi"));
        assertTrue(MediaLineRef.spacesOnly("   "));
        assertFalse(MediaLineRef.spacesOnly(""));
        assertFalse(MediaLineRef.spacesOnly(" a"));
    }

    @Test
    void settingDefaultsOnAndStatusLinesStayExact() {
        assertTrue(InlineThumbSettings.enabled((String) null));
        assertTrue(InlineThumbSettings.enabled(""));
        assertTrue(InlineThumbSettings.enabled("true"));
        assertFalse(InlineThumbSettings.enabled(" false "));
        Properties properties = new Properties();
        assertTrue(InlineThumbSettings.enabled(properties));
        properties.setProperty(InlineThumbSettings.KEY, "false");
        assertFalse(InlineThumbSettings.enabled(properties));
        assertEquals(8, InlineThumbSettings.heightLines((String) null));
        assertEquals(8, InlineThumbSettings.heightLines(""));
        assertEquals(8, InlineThumbSettings.heightLines("nope"));
        assertEquals(8, InlineThumbSettings.heightLines(properties));
        assertEquals(7, InlineThumbSettings.heightLines(" 7 "));
        assertEquals(2, InlineThumbSettings.heightLines("1"));
        assertEquals(10, InlineThumbSettings.heightLines("11"));
        properties.setProperty(InlineThumbSettings.HEIGHT_KEY, "6");
        assertEquals(6, InlineThumbSettings.heightLines(properties));

        assertEquals(InlineThumbStatus.Kind.PROGRESS, InlineThumbStatus.classify("画像を開いています…"));
        assertEquals(InlineThumbStatus.Kind.PROGRESS, InlineThumbStatus.classify("画像を取得しています…"));
        assertEquals(
                InlineThumbStatus.Kind.PROGRESS,
                InlineThumbStatus.classify("表示を送りました。開かないときは Companion を更新してください"));
        assertEquals(InlineThumbStatus.Kind.RATE, InlineThumbStatus.classify("画像の表示が多すぎます"));
        assertEquals(InlineThumbStatus.Kind.FAILURE, InlineThumbStatus.classify("不明な画像"));
        assertEquals(InlineThumbStatus.Kind.FAILURE, InlineThumbStatus.classify("表示できません（IO）"));
        assertEquals(InlineThumbStatus.Kind.NONE, InlineThumbStatus.classify("[画像] A クリックで見る id=deadbeef"));
        assertEquals(InlineThumbStatus.LOADING, "読み込み中…");
        assertEquals(InlineThumbStatus.FAILED, "画像を表示できません");
        assertEquals("image/png", MediaPreviewClient.acceptHeader(false));
        assertFalse(MediaPreviewClient.acceptHeader(false).contains("anim"));
        assertTrue(MediaPreviewClient.acceptHeader(true).contains(AnimPayload.CONTENT_TYPE));
    }
}
