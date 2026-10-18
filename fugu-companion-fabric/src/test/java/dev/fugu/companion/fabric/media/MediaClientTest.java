package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MediaClientTest {
    @Test
    void decodesOfferFrameVersionOne() {
        MediaOfferDecoder.Offer offer = MediaOfferDecoder.decode(sampleFrame());
        assertEquals("abc", offer.assetId());
        assertEquals("image/png", offer.mime());
        assertEquals(4, offer.byteLength());
        assertEquals("tok", offer.readToken());
        assertEquals("http://127.0.0.1:8787", offer.gatewayUrl());
    }

    @Test
    void rejectsOfferFrameVersionTwo() {
        byte[] bad = sampleFrame();
        bad[5] = 2;
        assertThrows(IllegalArgumentException.class, () -> MediaOfferDecoder.decode(bad));
    }

    @Test
    void gatewayUrlGuard() {
        assertNull(MediaPreviewClient.rejectGateway("http://127.0.0.1:8787"));
        assertEquals("BAD_GATEWAY", MediaPreviewClient.rejectGateway("file:///tmp/x"));
        assertEquals("BAD_GATEWAY", MediaPreviewClient.rejectGateway("https://user@cdn.discordapp.com"));
        assertEquals("BAD_GATEWAY", MediaPreviewClient.rejectGateway("https://cdn.discordapp.com/attachments/1/2/a.png"));
    }

    @Test
    void fileMagic() {
        byte[] png = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0, 0, 0, 0};
        assertTrue(ImageFileCheck.check(png, "shot.png").ok());
        assertEquals("image/png", ImageFileCheck.check(png, "shot.png").mime());
        assertEquals("MIME_MISMATCH", ImageFileCheck.check(png, "shot.jpg").code());
        assertEquals("BAD_TYPE", ImageFileCheck.check(png, "shot.exe").code());
        assertEquals("BAD_MAGIC", ImageFileCheck.check(new byte[] {'M', 'Z', 0, 0}, "a.png").code());
        byte[] webp = new byte[12];
        webp[0] = 'R';
        webp[1] = 'I';
        webp[2] = 'F';
        webp[3] = 'F';
        webp[8] = 'W';
        webp[9] = 'E';
        webp[10] = 'B';
        webp[11] = 'P';
        assertEquals("image/webp", ImageFileCheck.check(webp, "a.webp").mime());
    }

    @Test
    void animationClockLoopsAndRejectsTooManyFrames() {
        assertEquals(0, AnimPayload.indexAt(new int[] {100, 300}, 0));
        assertEquals(0, AnimPayload.indexAt(new int[] {100, 300}, 99));
        assertEquals(1, AnimPayload.indexAt(new int[] {100, 300}, 100));
        assertEquals(1, AnimPayload.indexAt(new int[] {100, 300}, 399));
        assertEquals(0, AnimPayload.indexAt(new int[] {100, 300}, 400));
        assertEquals(0, AnimPayload.indexAt(new int[] {100}, 5000));

        byte[] png = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0, 0, 0, 0};
        AnimPayload.Parsed one = AnimPayload.parse(clip(1, png, 40));
        assertTrue(one.ok());
        assertEquals(40, one.frames().get(0).delayMs());
        assertEquals(AnimPayload.MIN_DELAY_MS, AnimPayload.parse(clip(1, png, 5)).frames().get(0).delayMs());
        AnimPayload.Parsed zero = AnimPayload.parse(clip(1, png, 0));
        assertEquals(AnimPayload.ZERO_DELAY_MS, zero.frames().get(0).delayMs());
        AnimPayload.Parsed tooMany = AnimPayload.parse(clip(AnimPayload.MAX_FRAMES + 1, png, 100));
        assertFalse(tooMany.ok());
        assertEquals("TOO_MANY_FRAMES", tooMany.code());
        assertEquals("BAD_IMAGE", AnimPayload.parse(new byte[] {'F', 'A', 'N', 'I', 0, 1, 0, 0}).code());
    }

    @Test
    void uploadFailureIsJapaneseAndDoesNotEchoTheExceptionText() {
        assertEquals(
                UploadMessages.UPLOAD_TIMEOUT,
                UploadMessages.ioFailure(new SocketTimeoutException("Read timed out")));
        assertEquals(
                UploadMessages.UPLOAD_TIMEOUT,
                UploadMessages.ioFailure(new IllegalStateException("connect timed out")));
        String other = UploadMessages.ioFailure(new IllegalStateException("secret-value"));
        assertEquals("アップロードに失敗しました（IllegalStateException）", other);
        assertFalse(other.contains("secret"));
        assertEquals(UploadMessages.STILL_PICKING, UploadMessages.repeat(true));
        assertEquals(UploadMessages.UPLOADING, UploadMessages.repeat(false));
        assertEquals("アップロードに失敗しました（BAD_IMAGE）", UploadMessages.rejected("BAD_IMAGE"));
        assertEquals(120_000L, UploadMessages.PICK_TIMEOUT_MS);
    }

    @Test
    void chosenFileIgnoresBlankAndFilterPatterns() {
        assertNull(ChosenImageFile.path(null, "a.png"));
        assertNull(ChosenImageFile.path("C:\\pic", "  "));
        assertNull(ChosenImageFile.path("C:\\pic", "*.png"));
        assertEquals(Path.of("C:\\pic").resolve("a.png"), ChosenImageFile.path("C:\\pic", "a.png"));
    }

    @Test
    void assetIdMustBeCanonicalUuid() {
        String id = UUID.randomUUID().toString();
        assertNull(MediaPreviewClient.rejectAssetId(id));
        assertEquals("BAD_ASSET", MediaPreviewClient.rejectAssetId("deadbeef"));
        assertEquals("BAD_ASSET", MediaPreviewClient.rejectAssetId("../" + id));
    }

    private static byte[] sampleFrame() {
        ByteBuffer buf = ByteBuffer.allocate(128);
        buf.putInt(0x464D4441);
        buf.putShort((short) 1);
        put(buf, "abc");
        put(buf, "image/png");
        buf.putInt(4);
        put(buf, "tok");
        put(buf, "http://127.0.0.1:8787");
        byte[] out = new byte[buf.position()];
        buf.flip();
        buf.get(out);
        return out;
    }

    private static byte[] clip(int frames, byte[] png, int delayMs) {
        int total = 8 + frames * (8 + png.length);
        ByteBuffer buf = ByteBuffer.allocate(total);
        buf.putInt(AnimPayload.MAGIC);
        buf.putShort((short) AnimPayload.VERSION);
        buf.putShort((short) frames);
        for (int i = 0; i < frames; i++) {
            buf.putInt(delayMs);
            buf.putInt(png.length);
            buf.put(png);
        }
        return buf.array();
    }

    private static void put(ByteBuffer buf, String value) {
        byte[] raw = value.getBytes(StandardCharsets.UTF_8);
        buf.putShort((short) raw.length);
        buf.put(raw);
    }
}
