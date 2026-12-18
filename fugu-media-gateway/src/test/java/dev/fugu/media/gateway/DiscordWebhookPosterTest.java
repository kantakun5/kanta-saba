package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
