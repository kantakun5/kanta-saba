package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class VoiceChatTest {
    private static final String ASSET_ID = "11111111-1111-4111-8111-111111111111";

    @Test
    void formatsDurationAsClampedMinutesSeconds() {
        assertEquals("0:00", VoiceChat.formatDurationMs(0));
        assertEquals("0:00", VoiceChat.formatDurationMs(999));
        assertEquals("0:01", VoiceChat.formatDurationMs(1000));
        assertEquals("0:12", VoiceChat.formatDurationMs(12_000));
        assertEquals("0:12", VoiceChat.formatDurationMs(12_999));
        assertEquals("0:30", VoiceChat.formatDurationMs(30_000));
        assertEquals("0:30", VoiceChat.formatDurationMs(30_500));
        assertEquals("0:30", VoiceChat.formatDurationMs(60_000));
        assertEquals("0:00", VoiceChat.formatDurationMs(-5_000));
    }

    @Test
    void plainLineHasNoAssetIdUrlOrToken() {
        String plain = VoiceChat.plain("kantatest", 12_000);
        assertEquals("[ボイス] kantatest ▶ 0:12", plain);
        assertFalse(plain.contains(ASSET_ID));
        assertFalse(plain.contains("http"));
        assertFalse(plain.contains("token"));
    }

    @Test
    void componentClicksShowCommandWithOnlyAssetIdAndHoversPlayHint() {
        Component component = VoiceChat.component("kantatest", ASSET_ID, 12_000);
        assertEquals(
                "[ボイス] kantatest ▶ 0:12",
                PlainTextComponentSerializer.plainText().serialize(component));
        assertEquals(NamedTextColor.AQUA, component.color());

        ClickEvent click = component.clickEvent();
        assertNotNull(click);
        assertEquals(ClickEvent.Action.RUN_COMMAND, click.action());
        String command = ((ClickEvent.Payload.Text) click.payload()).value();
        assertEquals("media voice show " + ASSET_ID, command);
        assertFalse(command.contains("http"));
        assertFalse(command.contains("token"));

        HoverEvent<?> hover = component.hoverEvent();
        assertNotNull(hover);
        assertEquals(HoverEvent.Action.SHOW_TEXT, hover.action());
        Component hoverText = (Component) hover.value();
        assertEquals(
                "クリックで再生（自分のクライアントだけに聞こえます）",
                PlainTextComponentSerializer.plainText().serialize(hoverText));
    }

    @Test
    void authorIsSanitizedLikeImageChat() {
        assertEquals("Discord", VoiceChat.author(null));
        assertEquals("Discord", VoiceChat.author("  "));
        assertEquals("a b", VoiceChat.author("a\nb"));
        assertEquals("x".repeat(32), VoiceChat.author("x".repeat(50)));
    }

    @Test
    void bundledConfigAndUsageMentionVoice() throws Exception {
        String config =
                readResource("/config.yml");
        assertTrue(config.contains("voice-enabled: true"));
        assertTrue(config.contains("voice-cooldown-seconds: 10"));
        assertTrue(config.contains("voice-inbound-cooldown-seconds: 10"));
        assertTrue(config.contains("voice-max-seconds: 30"));

        String pluginYml = readResource("/plugin.yml");
        assertTrue(pluginYml.contains("|voice>"));
        assertTrue(pluginYml.contains("fugu.media.use"));
    }

    @Test
    void voiceMaxSecondsIsClampedToOneToThirtyWithDefaultThirty() {
        assertEquals(30, VoiceChat.normalizeMaxSeconds(30));
        assertEquals(30, VoiceChat.normalizeMaxSeconds(31));
        assertEquals(30, VoiceChat.normalizeMaxSeconds(100));
        assertEquals(30, VoiceChat.normalizeMaxSeconds(86_400));
        assertEquals(30, VoiceChat.normalizeMaxSeconds(0));
        assertEquals(30, VoiceChat.normalizeMaxSeconds(-3));
        assertEquals(30, VoiceChat.normalizeMaxSeconds(999_999));
        assertEquals(5, VoiceChat.normalizeMaxSeconds(5));
        assertEquals(1, VoiceChat.normalizeMaxSeconds(1));
        // Plugin entry point delegates to the same normalization.
        assertEquals(30, FuguMediaBridgePlugin.normalizeVoiceMaxSeconds(31));
        assertEquals(30, FuguMediaBridgePlugin.normalizeVoiceMaxSeconds(0));
        assertEquals(5, FuguMediaBridgePlugin.normalizeVoiceMaxSeconds(5));
    }

    @Test
    void durationAndBytesLimitsIncludeHalfSecondToleranceAnd512KiB() {
        assertEquals(30_500L, VoiceChat.maxDurationMs(30));
        assertEquals(5_500L, VoiceChat.maxDurationMs(5));
        assertFalse(VoiceChat.exceedsMaxDuration(30_000, 30));
        assertFalse(VoiceChat.exceedsMaxDuration(30_500, 30));
        assertTrue(VoiceChat.exceedsMaxDuration(30_501, 30));
        assertTrue(VoiceChat.exceedsMaxDuration(-1, 30));
        assertFalse(VoiceChat.exceedsMaxBytes(512 * 1024));
        assertTrue(VoiceChat.exceedsMaxBytes(512 * 1024 + 1));
        assertTrue(VoiceChat.exceedsMaxBytes(-1));
    }

    @Test
    void oggMimeNormalizationIsCaseAndParameterTolerantButStrict() {
        assertTrue(VoiceChat.isOggMime("audio/ogg"));
        assertTrue(VoiceChat.isOggMime(" AUDIO/OGG "));
        assertTrue(VoiceChat.isOggMime("audio/ogg; codecs=opus"));
        assertFalse(VoiceChat.isOggMime(null));
        assertFalse(VoiceChat.isOggMime(""));
        assertFalse(VoiceChat.isOggMime("audio/mpeg"));
        assertFalse(VoiceChat.isOggMime("audio/opus"));
        assertFalse(VoiceChat.isOggMime("image/png"));
    }

    @Test
    void cooldownSecondsNormalizationFallsBackSafely() {
        assertEquals(10, FuguMediaBridgePlugin.normalizeSeconds(10, 10));
        assertEquals(10, FuguMediaBridgePlugin.normalizeSeconds(0, 10));
        assertEquals(10, FuguMediaBridgePlugin.normalizeSeconds(-3, 10));
        assertEquals(30, FuguMediaBridgePlugin.normalizeSeconds(0, 30));
        assertEquals(10, FuguMediaBridgePlugin.normalizeSeconds(999_999, 10));
        assertEquals(5, FuguMediaBridgePlugin.normalizeSeconds(5, 10));
    }

    private static String readResource(String path) throws Exception {
        try (InputStream in = VoiceChatTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "missing classpath resource " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
