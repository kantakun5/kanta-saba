package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class VoiceOfferFrameTest {
    @Test
    void roundTripsVersionOneWithDuration() {
        byte[] encoded =
                VoiceOfferFrame.encode(
                        new VoiceOfferFrame.Offer(
                                "abc", "audio/ogg", 4800, 12000, "tok", "https://gateway.example"));
        assertArrayEquals(sampleFrame(), encoded);
        VoiceOfferFrame.Offer back = VoiceOfferFrame.decode(encoded);
        assertEquals("abc", back.assetId());
        assertEquals("audio/ogg", back.mime());
        assertEquals(4800, back.byteLength());
        assertEquals(12000, back.durationMs());
        assertEquals("tok", back.readToken());
        assertEquals("https://gateway.example", back.gatewayUrl());
    }

    @Test
    void isBigEndianWithFvoaMagic() {
        byte[] encoded =
                VoiceOfferFrame.encode(new VoiceOfferFrame.Offer("a", "audio/ogg", 1, 2, "t", "g"));
        assertEquals(0x46, encoded[0] & 0xFF);
        assertEquals(0x56, encoded[1] & 0xFF);
        assertEquals(0x4F, encoded[2] & 0xFF);
        assertEquals(0x41, encoded[3] & 0xFF);
        assertEquals(1, ((encoded[4] & 0xFF) << 8) | (encoded[5] & 0xFF));
    }

    @Test
    void rejectsBadMagicVersionTrailingAndShort() {
        byte[] badMagic = sampleFrame();
        badMagic[3] = 0x42;
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferFrame.decode(badMagic));

        byte[] badVersion = sampleFrame();
        badVersion[5] = 2;
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferFrame.decode(badVersion));

        byte[] trailing = Arrays.copyOf(sampleFrame(), sampleFrame().length + 1);
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferFrame.decode(trailing));

        assertThrows(IllegalArgumentException.class, () -> VoiceOfferFrame.decode(new byte[] {1, 2}));
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferFrame.decode(null));
    }

    @Test
    void rejectsOversizedStringsOnEncodeAndDecode() {
        String tooLong = "x".repeat(VoiceOfferFrame.MAX_STRING_BYTES + 1);
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        VoiceOfferFrame.encode(
                                new VoiceOfferFrame.Offer("a", "audio/ogg", 1, 1, tooLong, "g")));

        // Hand-built frame whose assetId length prefix exceeds the cap.
        ByteBuffer buf = ByteBuffer.allocate(512);
        buf.putInt(VoiceOfferFrame.MAGIC);
        buf.putShort((short) 1);
        buf.putShort((short) (VoiceOfferFrame.MAX_STRING_BYTES + 1));
        byte[] bad = Arrays.copyOf(buf.array(), buf.position());
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferFrame.decode(bad));
    }

    @Test
    void rejectsNegativeByteLengthAndDurationOnEncode() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        VoiceOfferFrame.encode(
                                new VoiceOfferFrame.Offer("a", "audio/ogg", -1, 1, "t", "g")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        VoiceOfferFrame.encode(
                                new VoiceOfferFrame.Offer("a", "audio/ogg", 1, -1, "t", "g")));
        assertThrows(IllegalArgumentException.class, () -> VoiceOfferFrame.encode(null));
    }

    @Test
    void rejectsNegativeByteLengthAndDurationOnDecode() {
        assertThrows(
                IllegalArgumentException.class, () -> VoiceOfferFrame.decode(frameWith(-1, 12000)));
        assertThrows(
                IllegalArgumentException.class, () -> VoiceOfferFrame.decode(frameWith(4800, -1)));
    }

    @Test
    void rejectsNullStringsOnEncode() {
        assertThrows(
                IllegalArgumentException.class,
                () -> VoiceOfferFrame.encode(new VoiceOfferFrame.Offer(null, "audio/ogg", 1, 1, "t", "g")));
    }

    static byte[] sampleFrame() {
        return frameWith(4800, 12000);
    }

    static byte[] frameWith(int byteLength, int durationMs) {
        ByteBuffer buf = ByteBuffer.allocate(256);
        buf.putInt(0x46564F41);
        buf.putShort((short) 1);
        put(buf, "abc");
        put(buf, "audio/ogg");
        buf.putInt(byteLength);
        buf.putInt(durationMs);
        put(buf, "tok");
        put(buf, "https://gateway.example");
        byte[] out = new byte[buf.position()];
        buf.flip();
        buf.get(out);
        return out;
    }

    private static void put(ByteBuffer buf, String value) {
        byte[] raw = value.getBytes(StandardCharsets.UTF_8);
        buf.putShort((short) raw.length);
        buf.put(raw);
    }
}
