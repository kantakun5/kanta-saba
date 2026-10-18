package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

class PreviewLoadTest {
    @Test
    void viewDoesNotOpenInsideTheCurrentFrame() {
        assertFalse(PreviewMessages.opensInsideCurrentFrame());
        assertFalse(PreviewMessages.extractsOwnBackground());
        assertFalse(PreviewMessages.shouldUpload(true, false, false, true));
        assertTrue(PreviewMessages.shouldUpload(true, false, false, false));
        assertFalse(PreviewMessages.shouldUpload(false, false, false, false));
        assertFalse(PreviewMessages.shouldUpload(true, true, false, false));
        assertFalse(PreviewMessages.shouldUpload(true, false, true, false));
    }

    @Test
    void timeoutAndFailureStayJapanese() {
        assertFalse(PreviewMessages.timedOut(1_000L, 1_000L + PreviewMessages.BUDGET_MS - 1, false));
        assertTrue(PreviewMessages.timedOut(1_000L, 1_000L + PreviewMessages.BUDGET_MS, false));
        assertFalse(PreviewMessages.timedOut(1_000L, 1_000L + PreviewMessages.BUDGET_MS + 5_000L, true));
        assertEquals(PreviewMessages.TIMEOUT, PreviewMessages.forCode("TIMEOUT"));
        assertEquals(PreviewMessages.TOO_LARGE, PreviewMessages.forCode("TOO_LARGE"));
        assertEquals(PreviewMessages.FAILED, PreviewMessages.forCode("BAD_IMAGE"));
        assertEquals("画像を表示できません（OVERSIZED）", PreviewMessages.forCode("OVERSIZED"));
        String leaked = PreviewMessages.forCode("Bearer secret-value");
        assertEquals(PreviewMessages.FAILED, leaked);
        assertFalse(leaked.contains("secret"));
        assertEquals("TIMEOUT", PreviewMessages.ioCode(new SocketTimeoutException("Read timed out")));
        assertEquals("IO", PreviewMessages.ioCode(new IllegalStateException("token-secret")));
        assertEquals(PreviewMessages.LOADING, "読み込み中…");
    }

    @Test
    void rejectsOversizedHeadersBeforeDecode() {
        assertTrue(PreviewDecode.from(MediaPreviewClient.Fetch.png(png(32, 32))).ok());
        assertTrue(PreviewDecode.from(MediaPreviewClient.Fetch.png(png(2000, 2000))).ok());
        PreviewDecode.Plan huge = PreviewDecode.from(MediaPreviewClient.Fetch.png(png(3000, 3000)));
        assertFalse(huge.ok());
        assertEquals(PreviewMessages.TOO_LARGE, huge.message());
        PreviewDecode.Plan wide = PreviewDecode.from(MediaPreviewClient.Fetch.png(png(8193, 8)));
        assertEquals(PreviewMessages.TOO_LARGE, wide.message());
        assertEquals(PreviewMessages.FAILED, PreviewDecode.from(MediaPreviewClient.Fetch.png(new byte[] {1, 2, 3})).message());
        assertEquals(PreviewMessages.TIMEOUT, PreviewDecode.from(MediaPreviewClient.Fetch.fail("TIMEOUT")).message());
    }

    @Test
    void animationBudgetIsTheSumOfFrames() {
        byte[] one = clip(png(1000, 1000));
        PreviewDecode.Plan ok = PreviewDecode.from(MediaPreviewClient.Fetch.anim(one));
        assertTrue(ok.ok());
        assertEquals(1, ok.pngs().size());
        assertEquals(40, ok.delays()[0]);

        byte[] two = clip(png(1000, 1001), png(1000, 1001));
        PreviewDecode.Plan over = PreviewDecode.from(MediaPreviewClient.Fetch.anim(two));
        assertFalse(over.ok());
        assertEquals(PreviewMessages.TOO_LARGE, over.message());
        assertTrue(over.pngs().isEmpty());
    }

    private static byte[] png(int width, int height) {
        byte[] raw = new byte[24];
        raw[0] = (byte) 0x89;
        raw[1] = 0x50;
        raw[2] = 0x4E;
        raw[3] = 0x47;
        raw[12] = 'I';
        raw[13] = 'H';
        raw[14] = 'D';
        raw[15] = 'R';
        putInt(raw, 16, width);
        putInt(raw, 20, height);
        return raw;
    }

    private static void putInt(byte[] raw, int offset, int value) {
        raw[offset] = (byte) (value >>> 24);
        raw[offset + 1] = (byte) (value >>> 16);
        raw[offset + 2] = (byte) (value >>> 8);
        raw[offset + 3] = (byte) value;
    }

    private static byte[] clip(byte[]... frames) {
        int total = 8;
        for (byte[] frame : frames) {
            total += 8 + frame.length;
        }
        ByteBuffer buf = ByteBuffer.allocate(total);
        buf.putInt(AnimPayload.MAGIC);
        buf.putShort((short) AnimPayload.VERSION);
        buf.putShort((short) frames.length);
        for (byte[] frame : frames) {
            buf.putInt(40);
            buf.putInt(frame.length);
            buf.put(frame);
        }
        return buf.array();
    }
}
