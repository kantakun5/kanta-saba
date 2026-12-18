package dev.fugu.companion.fabric.client.voice;

import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.client.voice.VoiceTime;
import dev.fugu.companion.fabric.media.MediaPreviewClient;
import dev.fugu.companion.fabric.media.VoiceFetchClient;
import dev.fugu.companion.fabric.media.VoiceMessages;
import dev.fugu.companion.fabric.media.VoiceOfferDecoder;
import dev.fugu.companion.fabric.media.VoicePlaybackModel;
import dev.fugu.jukebox.core.dsp.OggOpusDecoder;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.sounds.SoundSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Local-only voice playback (B-261): handles {@code fugu:voice_offer},
 * fetches the raw Ogg from the gateway with the read token, decodes with
 * {@link OggOpusDecoder} and plays through the dedicated {@link VoiceAudioEngine}.
 * Only the clicking player hears it; nothing autoplays. Starting a clip
 * stops the previous one; the client-local stop line is intercepted in chat
 * and never sent to the server.
 */
public final class VoicePlaybackService {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final VoicePlaybackModel MODEL = new VoicePlaybackModel();
    private static final VoiceAudioEngine ENGINE = new VoiceAudioEngine();
    private static final AtomicLong SEQ = new AtomicLong(0L);
    private static final ExecutorService WORKER =
            Executors.newSingleThreadExecutor(
                    runnable -> {
                        Thread thread = new Thread(runnable, "fugu-voice-fetch");
                        thread.setDaemon(true);
                        return thread;
                    });
    private static volatile String lastError = "";

    private VoicePlaybackService() {}

    /** {@code fugu:voice_offer} received: validate, fetch, decode, play for this player only. */
    public static void onOffer(Minecraft client, byte[] data) {
        if (client == null) {
            return;
        }
        VoiceOfferDecoder.Offer offer;
        try {
            offer = VoiceOfferDecoder.decode(data);
        } catch (RuntimeException ex) {
            lastError = "BAD_FRAME";
            tell(client, "ボイスメッセージを再生できません（不正なデータ）");
            return;
        }
        String reject = MediaPreviewClient.rejectAssetId(offer.assetId());
        if (reject == null) {
            reject = MediaPreviewClient.rejectGateway(offer.gatewayUrl());
        }
        if (reject != null) {
            lastError = reject;
            tell(client, VoiceMessages.playbackFailure(reject));
            return;
        }
        if (offer.mime() == null || !offer.mime().equalsIgnoreCase("audio/ogg")) {
            lastError = "BAD_TYPE";
            tell(client, VoiceMessages.playbackFailure("BAD_TYPE"));
            return;
        }
        List<String> gateways = MediaGatewayState.fetchOrder(offer.gatewayUrl());
        if (gateways.isEmpty()) {
            gateways = List.of(offer.gatewayUrl());
        }
        long generation = SEQ.incrementAndGet();
        MODEL.beginLoading(VoicePlaybackModel.Kind.REMOTE, offer.assetId(), offer.durationMs());
        ENGINE.stopCurrent();
        lastError = "";
        final List<String> candidates = gateways;
        WORKER.execute(
                () -> {
                    VoiceFetchClient.Fetch fetch =
                            VoiceFetchClient.fetchWithFallback(
                                    candidates,
                                    offer.assetId(),
                                    offer.readToken(),
                                    3000,
                                    20_000,
                                    next -> LOG.info("voice fetch fallback"));
                    client.execute(() -> onFetched(client, generation, offer, fetch));
                });
    }

    /** Decodes and locally plays our own just-recorded preview (no chat stop line). */
    public static boolean playPreview(Minecraft client, byte[] oggBytes, int durationMs) {
        if (client == null || oggBytes == null || oggBytes.length == 0) {
            return false;
        }
        long generation = SEQ.incrementAndGet();
        MODEL.beginLoading(VoicePlaybackModel.Kind.PREVIEW, "", durationMs);
        ENGINE.stopCurrent();
        lastError = "";
        WORKER.execute(
                () -> client.execute(() -> startDecoded(client, generation, oggBytes, durationMs, false)));
        return true;
    }

    /**
     * Intercepts the client-local stop command. Returns true when the command
     * is ours (playing or not) so it is never forwarded to the server.
     */
    public static boolean handleStopCommand(Minecraft client, String command) {
        if (!VoicePlaybackModel.isStopCommand(command)) {
            return false;
        }
        SEQ.incrementAndGet();
        boolean wasActive = MODEL.isActive();
        MODEL.stop();
        ENGINE.stopCurrent();
        if (wasActive && client != null) {
            tell(client, VoiceMessages.STOPPED);
        }
        return true;
    }

    /** Silently stops preview playback (used by the preview panel buttons). */
    public static void stopPreview() {
        if (MODEL.kind() == VoicePlaybackModel.Kind.PREVIEW && MODEL.isActive()) {
            SEQ.incrementAndGet();
            MODEL.stop();
            ENGINE.stopCurrent();
        }
    }

    public static void tick(Minecraft client) {
        if (MODEL.isPlaying() && !ENGINE.isPlaying()) {
            MODEL.finish();
        }
    }

    public static void onDisconnect(Minecraft client) {
        SEQ.incrementAndGet();
        MODEL.stop();
        ENGINE.stopCurrent();
        lastError = "";
    }

    public static void onLevelChange(Minecraft client) {
        onDisconnect(client);
    }

    private static void onFetched(
            Minecraft client, long generation, VoiceOfferDecoder.Offer offer, VoiceFetchClient.Fetch fetch) {
        if (generation != SEQ.get() || !MODEL.isLoading()) {
            return;
        }
        if (fetch == null || !fetch.ok()) {
            String code = fetch == null ? "FAIL" : fetch.code();
            MODEL.finish();
            lastError = code == null ? "" : code;
            tell(client, VoiceMessages.playbackFailure(code));
            return;
        }
        startDecoded(client, generation, fetch.body(), offer.durationMs(), true);
    }

    private static void startDecoded(
            Minecraft client, long generation, byte[] oggBytes, int durationHintMs, boolean remote) {
        if (generation != SEQ.get() || !MODEL.isLoading()) {
            return;
        }
        float[] stereo;
        try {
            stereo = OggOpusDecoder.decodeAll(oggBytes);
        } catch (Throwable t) {
            LOG.warn("voice decode failed: {}", t.getClass().getSimpleName());
            MODEL.finish();
            lastError = "BAD_OGG";
            tell(client, VoiceMessages.DECODE_FAILURE);
            return;
        }
        if (stereo == null || stereo.length < 2) {
            MODEL.finish();
            lastError = "EMPTY";
            tell(client, VoiceMessages.DECODE_FAILURE);
            return;
        }
        short[] pcm = floatStereoToShort(stereo);
        int frames = pcm.length / 2;
        int durationMs =
                durationHintMs > 0
                        ? Math.min(durationHintMs, 60_000)
                        : (int) Math.min(60_000L, (long) frames * 1000L / 48_000L);
        String assetId = remote ? MODEL.assetId() : "";
        VoicePlaybackModel.Kind kind = remote ? VoicePlaybackModel.Kind.REMOTE : VoicePlaybackModel.Kind.PREVIEW;
        MODEL.beginPlaying(kind, assetId, durationMs);
        ENGINE.play(
                pcm,
                48_000,
                masterGain(client),
                generation,
                finished -> client.execute(() -> onEngineFinished(finished)));
        if (remote) {
            sendPlayingLine(client, durationMs);
        }
    }

    private static void onEngineFinished(long generation) {
        if (generation != SEQ.get()) {
            return;
        }
        if (MODEL.isPlaying()) {
            MODEL.finish();
        }
    }

    private static void sendPlayingLine(Minecraft client, int durationMs) {
        if (client == null || client.player == null) {
            return;
        }
        Component stop =
                Component.literal("[■ 停止]")
                        .withStyle(
                                style ->
                                        style.withColor(ChatFormatting.RED)
                                                .withClickEvent(new ClickEvent.RunCommand(VoicePlaybackModel.STOP_COMMAND))
                                                .withHoverEvent(new HoverEvent.ShowText(Component.literal("クリックで停止"))));
        Component line =
                Component.literal("[fugu] ボイスメッセージ再生中 " + VoiceTime.format(Math.max(0L, durationMs)) + " ")
                        .withStyle(style -> style.withColor(ChatFormatting.AQUA))
                        .append(stop);
        client.player.sendSystemMessage(line);
    }

    private static float masterGain(Minecraft client) {
        try {
            if (client == null || client.options == null) {
                return 1.0f;
            }
            float gain = (float) client.options.getSoundSourceVolume(SoundSource.MASTER);
            if (Float.isNaN(gain) || Float.isInfinite(gain)) {
                return 1.0f;
            }
            return Math.max(0.0f, Math.min(1.0f, gain));
        } catch (Throwable t) {
            return 1.0f;
        }
    }

    static short[] floatStereoToShort(float[] stereo) {
        short[] out = new short[stereo.length];
        for (int i = 0; i < stereo.length; i++) {
            float v = stereo[i];
            if (!Float.isFinite(v)) {
                v = 0.0f;
            }
            v = Math.max(-1.0f, Math.min(1.0f, v));
            out[i] = (short) Math.round(v * 32767.0f);
        }
        return out;
    }

    private static void tell(Minecraft client, String message) {
        if (client != null && client.player != null && message != null && !message.isBlank()) {
            client.player.sendSystemMessage(Component.literal("[fugu] " + message));
        }
    }

    // --- Test hooks for clientBot ---

    public static boolean isPlayingForTest() {
        return MODEL.isPlaying();
    }

    public static boolean isLoadingForTest() {
        return MODEL.isLoading();
    }

    public static boolean isPreviewPlayingForTest() {
        return MODEL.isPlaying() && MODEL.kind() == VoicePlaybackModel.Kind.PREVIEW;
    }

    public static boolean isRemotePlayingForTest() {
        return MODEL.isPlaying() && MODEL.kind() == VoicePlaybackModel.Kind.REMOTE;
    }

    public static int durationMsForTest() {
        return MODEL.durationMs();
    }

    public static String lastErrorForTest() {
        return lastError;
    }

    public static VoicePlaybackModel modelForTest() {
        return MODEL;
    }
}
