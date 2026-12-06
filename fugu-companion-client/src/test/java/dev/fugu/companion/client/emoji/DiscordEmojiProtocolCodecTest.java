package dev.fugu.companion.client.emoji;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.emoji.DiscordEmojiCatalog.Catalog;
import dev.fugu.companion.client.emoji.DiscordEmojiCatalog.Entry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class DiscordEmojiProtocolCodecTest {
    @Test
    void roundTripsCatalogAndSupportsFastLookup() {
        Catalog catalog =
                new Catalog(
                        "v42",
                        true,
                        12,
                        24,
                        List.of(
                                new Entry("123456789012345678", "blob", "blob", false, true),
                                new Entry("123456789012345679", "blob", "blob_2", true, false)));
        byte[] wire = DiscordEmojiProtocolCodec.encode(catalog);
        assertEquals('F', wire[0]);
        assertEquals('D', wire[1]);
        assertEquals('E', wire[2]);
        assertEquals('1', wire[3]);
        assertEquals(1, wire[4]);

        Catalog decoded = DiscordEmojiProtocolCodec.decode(wire);
        assertEquals(catalog, decoded);
        assertEquals(2, decoded.emojis().size());
        assertEquals(1, decoded.usableEmojis().size());
        assertTrue(decoded.byId("123456789012345678").isPresent());
        assertTrue(decoded.byAlias("blob_2").isPresent());
        assertFalse(decoded.byAlias("blob_2").orElseThrow().usable());
    }

    @Test
    void clampsFpsAndFramesAndRejectsForbiddenOrMalformedPayloads() {
        String rawJson =
                "{\"version\":1,\"catalogVersion\":\"v1\",\"animatedDefault\":true,"
                        + "\"maxFps\":60,\"maxFrames\":200,\"emojis\":["
                        + "{\"id\":\"123456789012345678\",\"name\":\"party\",\"alias\":\"party\",\"animated\":true,\"usable\":true}]}";
        Catalog clamped = DiscordEmojiProtocolCodec.decode(wrapFde1(rawJson));
        assertEquals(15, clamped.maxFps());
        assertEquals(32, clamped.maxFrames());

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        DiscordEmojiProtocolCodec.decode(
                                wrapFde1(
                                        "{\"version\":1,\"catalogVersion\":\"v1\",\"guildId\":\"999\","
                                                + "\"animatedDefault\":true,\"maxFps\":15,\"maxFrames\":32,\"emojis\":[]}")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        DiscordEmojiProtocolCodec.decode(
                                wrapFde1(
                                        "{\"version\":1,\"catalogVersion\":\"https://cdn.example/x\","
                                                + "\"animatedDefault\":true,\"maxFps\":15,\"maxFrames\":32,\"emojis\":[]}")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        DiscordEmojiProtocolCodec.decode(
                                wrapFde1(
                                        "{\"version\":1,\"catalogVersion\":\"v1\",\"animatedDefault\":true,"
                                                + "\"maxFps\":015,\"maxFrames\":32,\"emojis\":[]}")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        DiscordEmojiProtocolCodec.decode(
                                wrapFde1(
                                        "{\"version\":1,\"catalogVersion\":\"\\uD800\","
                                                + "\"animatedDefault\":true,\"maxFps\":15,\"maxFrames\":32,\"emojis\":[]}")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        DiscordEmojiProtocolCodec.decode(
                                wrapFde1(
                                        "{\"version\":1,\"catalogVersion\":\"v1\",\"animatedDefault\":true,"
                                                + "\"maxFps\":15,\"maxFrames\":32,\"emojis\":[{\"id\":\"12345\",\"name\":\"a\",\"alias\":\"a\",\"animated\":false,\"usable\":true}]}")));
        byte[] badUtf8 = new byte[] {'F', 'D', 'E', '1', 1, (byte) 0xFF, (byte) 0xFE};
        assertThrows(IllegalArgumentException.class, () -> DiscordEmojiProtocolCodec.decode(badUtf8));
    }

    private static byte[] wrapFde1(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        byte[] packet = new byte[5 + body.length];
        packet[0] = 'F';
        packet[1] = 'D';
        packet[2] = 'E';
        packet[3] = '1';
        packet[4] = 1;
        System.arraycopy(body, 0, packet, 5, body.length);
        return packet;
    }
}
