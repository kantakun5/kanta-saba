package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class VoiceOfferDecoderTest {
    private static final String ASSET = UUID.randomUUID().toString();
    private static final String MIME = "audio/ogg";
    private static final String TOKEN = "read-token-value";
    private static final String GATEWAY = "https://media.example.invalid:8787";

    @Test
    void decodesHandBuiltFrameMatchingServerLayout() {
        // Hand-built with the exact L2 VoiceOfferFrame.encode byte layout.
        VoiceOfferDecoder.Offer offer = VoiceOfferDecoder.decode(wire(ASSET, MIME, 12345, 12000, TOKEN, GATEWAY));
        assertEquals(ASSET, offer.assetId());
        assertEquals(MIME, offer.mime());
        assertEquals(12345, offer.byteLength());
        assertEquals(12000, offer.durationMs());
        assertEquals(TOKEN, offer.readToken());
        assertEquals(GATEWAY, offer.gatewayUrl());
    }

    @Test
    void roundTripsThroughEncode() {
        VoiceOfferDecoder.Offer original =
                new VoiceOfferDecoder.Offer(ASSET, MIME, 999, 3000, TOKEN, GATEWAY);
        assertEquals(original, VoiceOfferDecoder.decode(VoiceOfferDecoder.encode(original)));
    }

    @Test
    void rejectsBadMagicWrongVersionAndTrailingBytes() {
        byte[] badMagic = wire(ASSET, MIME, 1, 2, TOKEN, GATEWAY);
        badMagic[3] = 0;
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferDecoder.decode(badMagic));

        byte[] badVersion = wire(ASSET, MIME, 1, 2, TOKEN, GATEWAY);
        badVersion[5] = 9;
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferDecoder.decode(badVersion));

        byte[] base = wire(ASSET, MIME, 1, 2, TOKEN, GATEWAY);
        byte[] trailing = new byte[base.length + 1];
        System.arraycopy(base, 0, trailing, 0, base.length);
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferDecoder.decode(trailing));
    }

    @Test
    void rejectsShortEmptyNullAndNegativeFields() {
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferDecoder.decode(null));
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferDecoder.decode(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferDecoder.decode(new byte[5]));
        assertThrows(
                IllegalArgumentException.class,
                () -> VoiceOfferDecoder.decode(wire(ASSET, MIME, -1, 2, TOKEN, GATEWAY)));
        assertThrows(
                IllegalArgumentException.class,
                () -> VoiceOfferDecoder.decode(wire(ASSET, MIME, 1, -5, TOKEN, GATEWAY)));
        assertThrows(
                IllegalArgumentException.class,
                () -> VoiceOfferDecoder.decode(wire(ASSET, MIME, VoiceOfferDecoder.MAX_BYTE_LENGTH + 1, 2, TOKEN, GATEWAY)));
    }

    @Test
    void rejectsOversizeString() {
        String huge = "x".repeat(VoiceOfferDecoder.MAX_STRING_BYTES + 1);
        assertThrows(
                IllegalArgumentException.class,
                () -> VoiceOfferDecoder.decode(wire(huge, MIME, 1, 2, TOKEN, GATEWAY)));
    }

    private static byte[] wire(
            String assetId, String mime, int byteLength, int durationMs, String token, String gateway) {
        byte[] a = assetId.getBytes(StandardCharsets.UTF_8);
        byte[] m = mime.getBytes(StandardCharsets.UTF_8);
        byte[] t = token.getBytes(StandardCharsets.UTF_8);
        byte[] g = gateway.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf =
                ByteBuffer.allocate(4 + 2 + 2 + a.length + 2 + m.length + 4 + 4 + 2 + t.length + 2 + g.length);
        buf.putInt(VoiceOfferDecoder.MAGIC);
        buf.putShort((short) VoiceOfferDecoder.VERSION);
        buf.putShort((short) a.length);
        buf.put(a);
        buf.putShort((short) m.length);
        buf.put(m);
        buf.putInt(byteLength);
        buf.putInt(durationMs);
        buf.putShort((short) t.length);
        buf.put(t);
        buf.putShort((short) g.length);
        buf.put(g);
        return buf.array();
    }
}
