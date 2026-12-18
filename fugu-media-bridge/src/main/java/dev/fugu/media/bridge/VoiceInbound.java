package dev.fugu.media.bridge;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;

/**
 * Discord → MC voice inbound (B-261), called from the existing single DiscordSRV subscription
 * in {@link DiscordSrvImageHooks}. Voice attachments are imported through the gateway
 * ({@code discord-voice} subject) and, on success only, broadcast as a {@code [ボイス]} line
 * on the main thread. Failures are log-only (bare codes; never URLs or secrets).
 */
public final class VoiceInbound {
    public static final String IMPORT_SUBJECT = "discord-voice";

    private final RateGate inboundGate;
    private final BiFunction<String, String, CompletableFuture<GatewayClient.ReadGrant>> importFn;
    private final Consumer<Component> broadcastFn;
    private final Consumer<Runnable> mainThreadRunner;
    private final Consumer<String> logFn;
    private final BooleanSupplier voiceEnabledFn;

    public VoiceInbound(
            RateGate inboundGate,
            BiFunction<String, String, CompletableFuture<GatewayClient.ReadGrant>> importFn,
            Consumer<Component> broadcastFn,
            Consumer<Runnable> mainThreadRunner,
            Consumer<String> logFn,
            BooleanSupplier voiceEnabledFn) {
        this.inboundGate = inboundGate;
        this.importFn = importFn;
        this.broadcastFn = broadcastFn;
        this.mainThreadRunner = mainThreadRunner != null ? mainThreadRunner : Runnable::run;
        this.logFn = logFn != null ? logFn : message -> {};
        this.voiceEnabledFn = voiceEnabledFn != null ? voiceEnabledFn : () -> true;
    }

    public void handle(
            String author,
            String channelKey,
            List<DiscordAttachmentFilter.View> attachments,
            boolean webhook,
            String content,
            boolean linkedChannel,
            Predicate<String> isSelfPostedUrl,
            boolean recentSelfCaption,
            long nowMs) {
        if (!voiceEnabledFn.getAsBoolean()) {
            return;
        }
        List<DiscordAttachmentFilter.View> selected =
                VoiceAttachmentFilter.select(
                        attachments, webhook, content, linkedChannel, isSelfPostedUrl, recentSelfCaption);
        if (selected.isEmpty()) {
            return;
        }
        String key = channelKey == null || channelKey.isBlank() ? "discord" : channelKey;
        if (inboundGate != null && !inboundGate.allow(key, nowMs)) {
            logFn.accept("voice inbound rate limited code=RATE");
            return;
        }
        if (importFn == null) {
            logFn.accept("voice inbound skipped code=NO_GATEWAY");
            return;
        }
        // One voice line per message; the per-channel gate above bounds the overall rate.
        DiscordAttachmentFilter.View view = selected.get(0);
        CompletableFuture<GatewayClient.ReadGrant> importFuture;
        try {
            importFuture = importFn.apply(view.url(), IMPORT_SUBJECT);
        } catch (RuntimeException ex) {
            logFn.accept("voice inbound failed code=IO");
            return;
        }
        if (importFuture == null) {
            logFn.accept("voice inbound failed code=NO_GATEWAY");
            return;
        }
        importFuture
                .orTimeout(25, TimeUnit.SECONDS)
                .whenComplete(
                        (res, err) ->
                                mainThreadRunner.accept(() -> finish(author, res, err)));
    }

    private void finish(String author, GatewayClient.ReadGrant res, Throwable err) {
        if (err != null || res == null || !res.ok()) {
            String code = "IO";
            if (res != null && res.code() != null && !res.code().isBlank()) {
                code = ImageIds.safeCode(res.code());
            }
            logFn.accept("voice inbound failed code=" + code);
            return;
        }
        String assetId = ImageIds.canonicalUuid(res.assetId() == null ? "" : res.assetId());
        if (assetId == null) {
            logFn.accept("voice inbound failed code=BAD_ASSET");
            return;
        }
        if (broadcastFn != null) {
            broadcastFn.accept(VoiceChat.component(author, assetId, Math.max(0, res.durationMs())));
        }
    }
}
