package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class VoiceInboundTest {
    private static final String ASSET_ID = "22222222-2222-4222-8222-222222222222";
    private static final String VOICE_URL = "https://cdn.discordapp.com/attachments/1/2/voice.ogg?ex=1";

    private static DiscordAttachmentFilter.View voice(String url, String filename, String mime) {
        return new DiscordAttachmentFilter.View(url, filename, mime, 10_000, false);
    }

    @Test
    void filterAcceptsAudioMimeAndOggOpusExtensions() {
        assertEquals(
                1,
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "voice-message.ogg", "audio/ogg")),
                                false, "", true, null, false)
                        .size());
        assertEquals(
                1,
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "clip.opus", "application/octet-stream")),
                                false, "", true, null, false)
                        .size());
        assertEquals(
                1,
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "clip.OGG", null)),
                                false, "", true, null, false)
                        .size());
        assertEquals(
                1,
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "clip", "audio/opus")),
                                false, "", true, null, false)
                        .size());
    }

    @Test
    void filterRejectsImagesVideoUnlinkedOversizedAndBadHosts() {
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(
                                        new DiscordAttachmentFilter.View(
                                                VOICE_URL, "a.png", "image/png", 100, true)),
                                false, "", true, null, false)
                        .isEmpty());
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL.replace("voice.ogg", "movie.mp4"), "movie.mp4", "video/mp4")),
                                false, "", true, null, false)
                        .isEmpty());
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "voice.ogg", "audio/ogg")),
                                false, "", false, null, false)
                        .isEmpty());
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(
                                        new DiscordAttachmentFilter.View(
                                                VOICE_URL,
                                                "voice.ogg",
                                                "audio/ogg",
                                                VoiceAttachmentFilter.MAX_BYTES + 1,
                                                false)),
                                false, "", true, null, false)
                        .isEmpty());
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(voice("https://evil.example/voice.ogg", "voice.ogg", "audio/ogg")),
                                false, "", true, null, false)
                        .isEmpty());
        assertTrue(
                VoiceAttachmentFilter.select(List.of(), false, "", true, null, false).isEmpty());
    }

    @Test
    void filterExcludesSelfWebhookCaptionAndRecentSelfUrlButKeepsGenuineUser() {
        // Self webhook echo (MC:<name> caption + recent tracker) is excluded.
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "voice.ogg", "audio/ogg")),
                                true, "MC:kantatest", true, url -> false, true)
                        .isEmpty());
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "voice.ogg", "audio/ogg")),
                                true, "MC:kantatest", true, null, false)
                        .isEmpty());

        // Recent self URL excluded even with unexpected caption; other URLs pass.
        String otherUrl = "https://cdn.discordapp.com/attachments/1/2/other.ogg";
        List<DiscordAttachmentFilter.View> selected =
                VoiceAttachmentFilter.select(
                        List.of(
                                voice(VOICE_URL, "voice.ogg", "audio/ogg"),
                                voice(otherUrl, "other.ogg", "audio/ogg")),
                        true,
                        "announcement",
                        true,
                        url -> url != null && url.contains("voice.ogg"),
                        false);
        assertEquals(1, selected.size());
        assertEquals(otherUrl, selected.get(0).url());

        // Genuine Discord user (non-webhook) passes even if text looks like MC:<name>.
        assertEquals(
                1,
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "voice.ogg", "audio/ogg")),
                                false, "MC:kantatest", true, url -> false, false)
                        .size());
    }

    private static final class Harness {
        final RateGate gate = new RateGate(1, 10_000);
        final List<Component> broadcasts = new ArrayList<>();
        final List<String> logs = new ArrayList<>();
        final AtomicInteger importCalls = new AtomicInteger();
        final AtomicReference<String> importUrl = new AtomicReference<>();
        final AtomicReference<String> importSubject = new AtomicReference<>();
        volatile CompletableFuture<GatewayClient.ReadGrant> importResult =
                CompletableFuture.completedFuture(
                        GatewayClient.ReadGrant.ok(ASSET_ID, "audio/ogg", 4800, "tok", 12_000));
        volatile boolean enabled = true;
        final VoiceInbound inbound;

        Harness() {
            this.inbound =
                    new VoiceInbound(
                            gate,
                            (url, sub) -> {
                                importCalls.incrementAndGet();
                                importUrl.set(url);
                                importSubject.set(sub);
                                return importResult;
                            },
                            broadcasts::add,
                            Runnable::run,
                            logs::add,
                            () -> enabled);
        }

        void handle(long nowMs) {
            inbound.handle(
                    "discorduser",
                    "chan-1",
                    List.of(voice(VOICE_URL, "voice.ogg", "audio/ogg")),
                    false,
                    "",
                    true,
                    null,
                    false,
                    nowMs);
        }
    }

    @Test
    void successfulImportBroadcastsVoiceLineWithGatewayDuration() {
        Harness harness = new Harness();
        harness.handle(5_000L);

        assertEquals(1, harness.importCalls.get());
        assertEquals(VOICE_URL, harness.importUrl.get());
        assertEquals("discord-voice", harness.importSubject.get());
        assertEquals(1, harness.broadcasts.size());
        assertEquals(
                "[ボイス] discorduser ▶ 0:12",
                PlainTextComponentSerializer.plainText().serialize(harness.broadcasts.get(0)));
        assertFalse(
                PlainTextComponentSerializer.plainText()
                        .serialize(harness.broadcasts.get(0))
                        .contains("http"));
    }

    @Test
    void perChannelGateSuppressesSecondImportWithinWindow() {
        Harness harness = new Harness();
        harness.handle(5_000L);
        harness.handle(6_000L);
        assertEquals(1, harness.importCalls.get());
        assertEquals(1, harness.broadcasts.size());
        assertTrue(harness.logs.stream().anyMatch(m -> m.contains("RATE")));

        harness.handle(15_001L);
        assertEquals(2, harness.importCalls.get());
        assertEquals(2, harness.broadcasts.size());
    }

    @Test
    void importFailureIsLogOnlyWithoutUrl() {
        Harness harness = new Harness();
        harness.importResult =
                CompletableFuture.completedFuture(GatewayClient.ReadGrant.fail("UNKNOWN_ASSET"));
        harness.handle(5_000L);

        assertTrue(harness.broadcasts.isEmpty());
        assertEquals(1, harness.logs.size());
        assertTrue(harness.logs.get(0).contains("UNKNOWN_ASSET"));
        assertFalse(harness.logs.get(0).contains(VOICE_URL));
        assertFalse(harness.logs.get(0).contains("cdn.discordapp.com"));
    }

    @Test
    void selfWebhookEchoAndDisabledVoiceAreSkippedBeforeImport() {
        Harness harness = new Harness();
        harness.inbound.handle(
                "bot",
                "chan-1",
                List.of(voice(VOICE_URL, "voice.ogg", "audio/ogg")),
                true,
                "MC:kantatest",
                true,
                null,
                true,
                5_000L);
        assertEquals(0, harness.importCalls.get());
        assertTrue(harness.broadcasts.isEmpty());

        Harness disabled = new Harness();
        disabled.enabled = false;
        disabled.handle(5_000L);
        assertEquals(0, disabled.importCalls.get());
        assertTrue(disabled.broadcasts.isEmpty());
    }

    @Test
    void listenerStyleSelfTrackerIntegration() {
        SelfPostTracker tracker = new SelfPostTracker();
        tracker.recordCaption("MC:kantatest");
        tracker.recordUrl(VOICE_URL);

        Harness harness = new Harness();
        harness.inbound.handle(
                "bot",
                "chan-1",
                List.of(voice(VOICE_URL, "voice.ogg", "audio/ogg")),
                true,
                "MC:kantatest",
                true,
                tracker::isRecentUrl,
                tracker.hasRecentCaption("MC:kantatest"),
                5_000L);
        assertEquals(0, harness.importCalls.get());
    }
}
