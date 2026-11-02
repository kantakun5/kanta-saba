package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class MediaConfigDecoderTest {
    private static final String URL = "http://practically-terrier.tun.ply.gg:58136";
    private static final String GRANT = "payload.signature";

    @Test
    void decodesTheServerFrameVersionTwo() {
        MediaConfigDecoder.Config config = MediaConfigDecoder.decode(wire(URL, GRANT));
        assertEquals(URL, config.gatewayUrl());
        assertEquals(GRANT, config.uploadGrant());
    }

    @Test
    void decodesLegacyVersionOneWithoutGrant() {
        MediaConfigDecoder.Config config = MediaConfigDecoder.decode(legacyWire(URL));
        assertEquals(URL, config.gatewayUrl());
        assertEquals("", config.uploadGrant());
    }

    @Test
    void rejectsBadMagicWrongVersionAndTrailingBytes() {
        byte[] badMagic = wire(URL, GRANT);
        badMagic[0] = 0;
        assertThrows(IllegalArgumentException.class, () -> MediaConfigDecoder.decode(badMagic));

        byte[] badVersion = wire(URL, GRANT);
        badVersion[5] = 9;
        assertThrows(IllegalArgumentException.class, () -> MediaConfigDecoder.decode(badVersion));

        byte[] base = wire(URL, GRANT);
        byte[] trailing = new byte[base.length + 1];
        System.arraycopy(base, 0, trailing, 0, base.length);
        assertThrows(IllegalArgumentException.class, () -> MediaConfigDecoder.decode(trailing));
    }

    @Test
    void rejectsShortAndOversizeFrames() {
        assertThrows(IllegalArgumentException.class, () -> MediaConfigDecoder.decode(new byte[7]));

        byte[] oversize = new byte[8 + MediaConfigDecoder.MAX_URL_BYTES + 1];
        ByteBuffer buf = ByteBuffer.wrap(oversize);
        buf.putInt(MediaConfigDecoder.MAGIC);
        buf.putShort((short) MediaConfigDecoder.VERSION);
        buf.putShort((short) (MediaConfigDecoder.MAX_URL_BYTES + 1));
        assertThrows(IllegalArgumentException.class, () -> MediaConfigDecoder.decode(oversize));
    }

    private static byte[] wire(String url, String grant) {
        byte[] raw = url.getBytes(StandardCharsets.UTF_8);
        byte[] g = grant.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(8 + raw.length + 2 + g.length);
        buf.putInt(MediaConfigDecoder.MAGIC);
        buf.putShort((short) MediaConfigDecoder.VERSION);
        buf.putShort((short) raw.length);
        buf.put(raw);
        buf.putShort((short) g.length);
        buf.put(g);
        return buf.array();
    }

    private static byte[] legacyWire(String url) {
        byte[] raw = url.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(8 + raw.length);
        buf.putInt(MediaConfigDecoder.MAGIC);
        buf.putShort((short) MediaConfigDecoder.LEGACY_VERSION);
        buf.putShort((short) raw.length);
        buf.put(raw);
        return buf.array();
    }
}
