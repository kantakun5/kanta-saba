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
        // audio/opus mime with an .opus/.ogg extension also qualifies (Fix-B).
        assertEquals(
                1,
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "clip.opus", "audio/opus")),
                                false, "", true, null, false)
                        .size());
        assertEquals(
                1,
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "clip.ogg", "audio/opus")),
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
        // Fix-B: non-Ogg/Opus audio (mp3/wav/flac, bare audio/*) is no longer selected,
        // so it can never consume the inbound gate.
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL.replace("voice.ogg", "song.mp3"), "song.mp3", "audio/mpeg")),
                                false, "", true, null, false)
                        .isEmpty());
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL.replace("voice.ogg", "song.wav"), "song.wav", "audio/wav")),
                                false, "", true, null, false)
                        .isEmpty());
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL.replace("voice.ogg", "song.flac"), "song.flac", "audio/flac")),
                                false, "", true, null, false)
                        .isEmpty());
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "clip", "audio/opus")),
                                false, "", true, null, false)
                        .isEmpty(),
                "bare audio/opus mime without an .ogg/.opus extension is not selected");
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "clip", "audio/mpeg")),
                                false, "", true, null, false)
                        .isEmpty());
        assertTrue(
                VoiceAttachmentFilter.select(
                                List.of(voice(VOICE_URL, "voice.ogg", "audio/mpeg")),
                                false, "", true, null, false)
                        .isEmpty(),
                "an .ogg name contradicted by a non-Ogg/Opus mime is not selected");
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
        volatile int maxSeconds = 30;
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
                            () -> enabled,
                            () -> maxSeconds);
        }

        void handle(long nowMs) {
            handle(List.of(voice(VOICE_URL, "voice.ogg", "audio/ogg")), nowMs);
        }

        void handle(List<DiscordAttachmentFilter.View> attachments, long nowMs) {
            inbound.handle(
                    "discorduser",
                    "chan-1",
                    attachments,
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
    void nonOggImportResultIsLogOnlyBadMime() {
        Harness mpeg = new Harness();
        mpeg.importResult =
                CompletableFuture.completedFuture(
                        GatewayClient.ReadGrant.ok(ASSET_ID, "audio/mpeg", 4800, "tok", 12_000));
        mpeg.handle(5_000L);
        assertTrue(mpeg.broadcasts.isEmpty());
        assertEquals(List.of("voice inbound failed code=BAD_MIME"), mpeg.logs);
        assertFalse(mpeg.logs.get(0).contains(VOICE_URL));

        Harness nullMime = new Harness();
        nullMime.importResult =
                CompletableFuture.completedFuture(
                        GatewayClient.ReadGrant.ok(ASSET_ID, null, 4800, "tok", 12_000));
        nullMime.handle(5_000L);
        assertTrue(nullMime.broadcasts.isEmpty());
        assertEquals(List.of("voice inbound failed code=BAD_MIME"), nullMime.logs);
    }

    @Test
    void tooLongOrTooBigImportResultIsIgnoredWithBareCode() {
        Harness tooLong = new Harness();
        tooLong.importResult =
                CompletableFuture.completedFuture(
                        GatewayClient.ReadGrant.ok(ASSET_ID, "audio/ogg", 4800, "tok", 30_501));
        tooLong.handle(5_000L);
        assertTrue(tooLong.broadcasts.isEmpty());
        assertEquals(List.of("voice inbound failed code=TOO_LONG"), tooLong.logs);

        Harness tooBig = new Harness();
        tooBig.importResult =
                CompletableFuture.completedFuture(
                        GatewayClient.ReadGrant.ok(
                                ASSET_ID, "audio/ogg", 512 * 1024 + 1, "tok", 12_000));
        tooBig.handle(5_000L);
        assertTrue(tooBig.broadcasts.isEmpty());
        assertEquals(List.of("voice inbound failed code=TOO_BIG"), tooBig.logs);
        assertFalse(tooBig.logs.get(0).contains(VOICE_URL));
    }

    @Test
    void durationAndSizeBoundariesAreBroadcast() {
        Harness at305 = new Harness();
        at305.importResult =
                CompletableFuture.completedFuture(
                        GatewayClient.ReadGrant.ok(ASSET_ID, "audio/ogg", 4800, "tok", 30_500));
        at305.handle(5_000L);
        assertEquals(1, at305.broadcasts.size());
        assertEquals(
                "[ボイス] discorduser ▶ 0:30",
                PlainTextComponentSerializer.plainText().serialize(at305.broadcasts.get(0)));

        Harness exactBytes = new Harness();
        exactBytes.importResult =
                CompletableFuture.completedFuture(
                        GatewayClient.ReadGrant.ok(
                                ASSET_ID, "audio/ogg", 512 * 1024, "tok", 12_000));
        exactBytes.handle(5_000L);
        assertEquals(1, exactBytes.broadcasts.size());
    }

    @Test
    void configuredMaxSecondsIsEnforcedOnInbound() {
        Harness harness = new Harness();
        harness.maxSeconds = 5;
        harness.importResult =
                CompletableFuture.completedFuture(
                        GatewayClient.ReadGrant.ok(ASSET_ID, "audio/ogg", 4800, "tok", 6_000));
        harness.handle(5_000L);
        assertTrue(harness.broadcasts.isEmpty());
        assertEquals(List.of("voice inbound failed code=TOO_LONG"), harness.logs);
    }

    @Test
    void mp3AttachmentDoesNotConsumeInboundGate() {
        Harness harness = new Harness();
        harness.handle(
                List.of(voice(VOICE_URL.replace("voice.ogg", "song.mp3"), "song.mp3", "audio/mpeg")),
                5_000L);
        assertEquals(0, harness.importCalls.get());
        // A genuine Ogg voice right after still imports: the mp3 did not burn the gate.
        harness.handle(5_000L);
        assertEquals(1, harness.importCalls.get());
        assertEquals(1, harness.broadcasts.size());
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
