package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class MediaConfigFrameTest {
    private static final String URL = "http://practically-terrier.tun.ply.gg:58136";
    private static final String GRANT = "payload.signature";

    @Test
    void roundTripsVersionTwo() {
        MediaConfigFrame.Config config = new MediaConfigFrame.Config(URL, GRANT);
        assertEquals(config, MediaConfigFrame.decode(MediaConfigFrame.encode(config)));
    }

    @Test
    void decodesLegacyVersionOne() {
        MediaConfigFrame.Config config = MediaConfigFrame.decode(legacyWire(URL));
        assertEquals(URL, config.gatewayUrl());
        assertEquals("", config.uploadGrant());
    }

    @Test
    void wireFormatMatchesTheClientDecoder() {
        assertArrayEquals(
                wire(URL, GRANT),
                MediaConfigFrame.encode(new MediaConfigFrame.Config(URL, GRANT)));
    }

    @Test
    void rejectsTrailingBytes() {
        byte[] frame = MediaConfigFrame.encode(new MediaConfigFrame.Config(URL, GRANT));
        byte[] trailing = new byte[frame.length + 1];
        System.arraycopy(frame, 0, trailing, 0, frame.length);
        assertThrows(IllegalArgumentException.class, () -> MediaConfigFrame.decode(trailing));
    }

    @Test
    void rejectsBadMagicAndVersion() {
        byte[] badMagic = MediaConfigFrame.encode(new MediaConfigFrame.Config(URL, GRANT));
        badMagic[0] = 0;
        assertThrows(IllegalArgumentException.class, () -> MediaConfigFrame.decode(badMagic));

        byte[] badVersion = MediaConfigFrame.encode(new MediaConfigFrame.Config(URL, GRANT));
        badVersion[5] = 9;
        assertThrows(IllegalArgumentException.class, () -> MediaConfigFrame.decode(badVersion));
    }

    @Test
    void rejectsOversizeAndBlank() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MediaConfigFrame.encode(
                                new MediaConfigFrame.Config(
                                        "http://" + "a".repeat(MediaConfigFrame.MAX_URL_BYTES))));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MediaConfigFrame.encode(
                                new MediaConfigFrame.Config(
                                        URL, "g".repeat(MediaConfigFrame.MAX_GRANT_BYTES + 1))));
        assertThrows(IllegalArgumentException.class, () -> new MediaConfigFrame.Config(" "));
    }

    private static byte[] wire(String url, String grant) {
        byte[] raw = url.getBytes(StandardCharsets.UTF_8);
        byte[] g = grant.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(8 + raw.length + 2 + g.length);
        buf.putInt(MediaConfigFrame.MAGIC);
        buf.putShort((short) MediaConfigFrame.VERSION);
        buf.putShort((short) raw.length);
        buf.put(raw);
        buf.putShort((short) g.length);
        buf.put(g);
        return buf.array();
    }

    private static byte[] legacyWire(String url) {
        byte[] raw = url.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(8 + raw.length);
        buf.putInt(MediaConfigFrame.MAGIC);
        buf.putShort((short) MediaConfigFrame.LEGACY_VERSION);
        buf.putShort((short) raw.length);
        buf.put(raw);
        return buf.array();
    }
}
