package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DiscordEmojiWireCodecTest {
    @Test
    void roundTripWithFde1HeaderAndRoleUsability() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("wave_hi", "100000000000000001", false),
                        new EmojiCatalog.Entry(
                                "vip_anim", "100000000000000002", true, "vip_anim", true, Set.of("99"))));

        DiscordEmojiWireCodec.CatalogPayload payload =
                DiscordEmojiWireCodec.buildPayload(
                        catalog,
                        Set.of(),
                        false,
                        true,
                        DiscordEmojiWireCodec.DEFAULT_MAX_FPS,
                        DiscordEmojiWireCodec.DEFAULT_MAX_FRAMES);
        byte[] encoded = DiscordEmojiWireCodec.encode(payload);

        assertEquals('F', encoded[0]);
        assertEquals('D', encoded[1]);
        assertEquals('E', encoded[2]);
        assertEquals('1', encoded[3]);
        assertEquals(1, encoded[4]);
        String json = new String(encoded, 5, encoded.length - 5, StandardCharsets.UTF_8);
        assertFalse(json.contains("guild"));
        assertFalse(json.contains("https://"));

        DiscordEmojiWireCodec.CatalogPayload decoded = DiscordEmojiWireCodec.decode(encoded);
        assertEquals(payload, decoded);
        assertTrue(decoded.emojis().get(0).usable());
        assertFalse(decoded.emojis().get(1).usable());
    }

    @Test
    void strictUtf8RoundTripAndInvalidUtf8Rejected() {
        DiscordEmojiWireCodec.CatalogPayload payload =
                new DiscordEmojiWireCodec.CatalogPayload(
                        1,
                        "日本語バージョン",
                        true,
                        15,
                        32,
                        List.of(
                                new DiscordEmojiWireCodec.WireEmoji(
                                        "100000000000000001", "test_1", "test_1", false, true)));
        byte[] encoded = DiscordEmojiWireCodec.encode(payload);
        DiscordEmojiWireCodec.CatalogPayload decoded = DiscordEmojiWireCodec.decode(encoded);
        assertEquals("日本語バージョン", decoded.catalogVersion());

        byte[] badUtf8 = encoded.clone();
        badUtf8[badUtf8.length - 2] = (byte) 0xFF;
        assertThrows(IllegalArgumentException.class, () -> DiscordEmojiWireCodec.decode(badUtf8));
    }

    @Test
    void rejectsBadMagicVersionOversizedAndInvalidIds() {
        DiscordEmojiWireCodec.CatalogPayload payload =
                new DiscordEmojiWireCodec.CatalogPayload(1, "v1", true, 15, 32, List.of());
        byte[] valid = DiscordEmojiWireCodec.encode(payload);

        byte[] badMagic = valid.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> DiscordEmojiWireCodec.decode(badMagic));

        byte[] badVersion = valid.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> DiscordEmojiWireCodec.decode(badVersion));

        byte[] tooShort = new byte[] {'F', 'D', 'E', '1'};
        assertThrows(IllegalArgumentException.class, () -> DiscordEmojiWireCodec.decode(tooShort));

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DiscordEmojiWireCodec.WireEmoji(
                                "not-an-id", "abc", "abc", false, true));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new DiscordEmojiWireCodec.WireEmoji(
                                "100000000000000001", "bad!", "bad", false, true));

        List<DiscordEmojiWireCodec.WireEmoji> many = new ArrayList<>();
        for (int i = 0; i < 4000; i++) {
            String id = String.format("10000000000000%04d", i);
            many.add(new DiscordEmojiWireCodec.WireEmoji(id, "emoji_" + i, "emoji_" + i, false, true));
        }
        DiscordEmojiWireCodec.CatalogPayload huge =
                new DiscordEmojiWireCodec.CatalogPayload(1, "huge", true, 15, 32, many);
        assertThrows(IllegalArgumentException.class, () -> DiscordEmojiWireCodec.encode(huge));
    }

    @Test
    void rejectsDeepNestingLoneSurrogatesFullWidthDigitsAndLeadingZeros() {
        String deepJson = "{\"a\":" + "[".repeat(10000) + "]".repeat(10000) + "}";
        assertThrows(
                IllegalArgumentException.class,
                () -> DiscordEmojiWireCodec.decode(wrapFde1(deepJson)));

        DiscordEmojiWireCodec.CatalogPayload badEncode =
                new DiscordEmojiWireCodec.CatalogPayload(1, "bad\uD800", true, 15, 32, List.of());
        assertThrows(IllegalArgumentException.class, () -> DiscordEmojiWireCodec.encode(badEncode));

        String loneHigh =
                "{\"version\":1,\"catalogVersion\":\"a\\uD800\",\"animatedDefault\":true,\"maxFps\":15,\"maxFrames\":32,\"emojis\":[]}";
        assertThrows(
                IllegalArgumentException.class,
                () -> DiscordEmojiWireCodec.decode(wrapFde1(loneHigh)));

        String loneLow =
                "{\"version\":1,\"catalogVersion\":\"a\\uDC00\",\"animatedDefault\":true,\"maxFps\":15,\"maxFrames\":32,\"emojis\":[]}";
        assertThrows(
                IllegalArgumentException.class,
                () -> DiscordEmojiWireCodec.decode(wrapFde1(loneLow)));

        String validSurrogatePair =
                "{\"version\":1,\"catalogVersion\":\"\\uD83D\\uDE00\",\"animatedDefault\":true,\"maxFps\":15,\"maxFrames\":32,\"emojis\":[]}";
        assertEquals(
                "\uD83D\uDE00",
                DiscordEmojiWireCodec.decode(wrapFde1(validSurrogatePair)).catalogVersion());

        String fullWidthDigits =
                "{\"version\":1,\"catalogVersion\":\"v1\",\"animatedDefault\":true,\"maxFps\":\uFF11\uFF15,\"maxFrames\":32,\"emojis\":[]}";
        assertThrows(
                IllegalArgumentException.class,
                () -> DiscordEmojiWireCodec.decode(wrapFde1(fullWidthDigits)));

        String leadingZero =
                "{\"version\":1,\"catalogVersion\":\"v1\",\"animatedDefault\":true,\"maxFps\":01,\"maxFrames\":32,\"emojis\":[]}";
        assertThrows(
                IllegalArgumentException.class,
                () -> DiscordEmojiWireCodec.decode(wrapFde1(leadingZero)));

        String negativeLeadingZero =
                "{\"version\":1,\"catalogVersion\":\"v1\",\"animatedDefault\":true,\"maxFps\":-01,\"maxFrames\":32,\"emojis\":[]}";
        assertThrows(
                IllegalArgumentException.class,
                () -> DiscordEmojiWireCodec.decode(wrapFde1(negativeLeadingZero)));
    }

    private static byte[] wrapFde1(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        byte[] packet = new byte[DiscordEmojiWireCodec.HEADER_BYTES + body.length];
        packet[0] = 'F';
        packet[1] = 'D';
        packet[2] = 'E';
        packet[3] = '1';
        packet[4] = 1;
        System.arraycopy(body, 0, packet, DiscordEmojiWireCodec.HEADER_BYTES, body.length);
        return packet;
    }
}
