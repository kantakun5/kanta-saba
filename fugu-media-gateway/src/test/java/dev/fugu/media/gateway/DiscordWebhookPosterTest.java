package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DiscordWebhookPosterTest {
    @Test
    void multipartContainsFilenameAndPayload() throws Exception {
        byte[] body =
                DiscordWebhookPoster.buildMultipart(
                        "bound",
                        InspectService.tinyPng(),
                        "a.png",
                        "image/png",
                        "hello");
        String asText = new String(body, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(asText.contains("payload_json"));
        assertTrue(asText.contains("filename=\"a.png\""));
        assertTrue(asText.contains("hello"));
    }

    @Test
    void captionControlCharactersAreJsonEscaped() throws Exception {
        String caption = "a\nb\rc\td\u0001e\"f\\g";
        byte[] body =
                DiscordWebhookPoster.buildMultipart(
                        "bound", InspectService.tinyPng(), "a.png", "image/png", caption);
        String asText = new String(body, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(
                asText.contains("\"content\":\"a\\nb\\rc\\td\\u0001e\\\"f\\\\g\""), asText);
        assertTrue(!asText.contains("a\nb"), asText);
    }

    @Test
    void parsesAttachmentUrl() {
        String json =
                "{\"id\":\"1\",\"attachments\":[{\"url\":\"https://cdn.discordapp.com/attachments/1/2/a.png\"}]}";
        assertEquals(
                "https://cdn.discordapp.com/attachments/1/2/a.png",
                DiscordWebhookPoster.parseAttachmentUrl(json).orElseThrow());
    }

    @Test
    void parsesTopLevelMessageIdFromHead() {
        String json =
                "{\"id\":\"1234567890123456789\",\"type\":0,\"content\":\"hi\","
                        + "\"channel_id\":\"1111111111111111111\","
                        + "\"author\":{\"id\":\"2222222222222222222\"},"
                        + "\"attachments\":[{\"id\":\"3333333333333333333\","
                        + "\"filename\":\"voice-message.ogg\","
                        + "\"url\":\"https://cdn.discordapp.com/attachments/111/333/voice-message.ogg\"}]}";
        assertEquals("1234567890123456789", DiscordWebhookPoster.parseMessageId(json).orElseThrow());
        assertEquals(
                "https://cdn.discordapp.com/attachments/111/333/voice-message.ogg",
                DiscordWebhookPoster.parseAttachmentUrl(json).orElseThrow());
    }

    @Test
    void parsesTopLevelMessageIdWithWhitespace() {
        String json = "{ \"id\" : \"42\" , \"attachments\" : [ { \"id\" : \"99\" } ] }";
        assertEquals("42", DiscordWebhookPoster.parseMessageId(json).orElseThrow());
    }

    @Test
    void topLevelMessageIdFoundAfterNestedObjectWithId() {
        String json =
                "{\"author\":{\"id\":\"222\"},\"id\":\"111\","
                        + "\"attachments\":[{\"id\":\"333\",\"url\":\"https://example.invalid/x\"}]}";
        assertEquals("111", DiscordWebhookPoster.parseMessageId(json).orElseThrow());
    }

    @Test
    void doesNotConfuseNestedAttachmentIdForMessageId() {
        String json =
                "{\"url\":\"https://discord.com/channels/1/2/3\","
                        + "\"attachments\":[{\"id\":\"3333333333333333333\","
                        + "\"url\":\"https://cdn.discordapp.com/attachments/1/333/a.png\"}]}";
        assertTrue(DiscordWebhookPoster.parseMessageId(json).isEmpty());
        assertTrue(DiscordWebhookPoster.parseMessageId(null).isEmpty());
        assertTrue(DiscordWebhookPoster.parseMessageId("").isEmpty());
        assertTrue(DiscordWebhookPoster.parseMessageId("[]").isEmpty());
        assertTrue(DiscordWebhookPoster.parseMessageId("{\"id\":\"abc\"}").isEmpty());
    }

    @Test
    void resultKeepsLegacyShapesAndCarriesMessageId() {
        DiscordWebhookPoster.Result legacy5 =
                new DiscordWebhookPoster.Result(true, "OK", "m", "a", "d");
        assertFalse(legacy5.voiceMessage());
        assertNull(legacy5.messageId());
        assertEquals("m", legacy5.messageUrl());
        assertEquals("a", legacy5.attachmentUrl());

        DiscordWebhookPoster.Result legacy6 =
                new DiscordWebhookPoster.Result(true, "OK", "m", "a", "d", true);
        assertTrue(legacy6.voiceMessage());
        assertNull(legacy6.messageId());

        DiscordWebhookPoster.Result withId =
                DiscordWebhookPoster.Result.ok("m", "a", "9876543210987654321", "posted", true);
        assertTrue(withId.ok());
        assertTrue(withId.voiceMessage());
        assertEquals("9876543210987654321", withId.messageId());
        assertEquals("m", withId.messageUrl());
        assertEquals("a", withId.attachmentUrl());
    }
}
