package dev.fugu.media.bridge;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;

/**
 * {@code /media voice <assetId>} (B-261): ownership + mime checks on the gateway, per-player
 * cooldown, Discord post attempt, then the MC {@code [ボイス]} broadcast.
 * The MC line is broadcast even when Discord is unconfigured/fails; only the sender is notified
 * (with a bare reason code, never a URL or secret). Other players' assets are never published.
 */
public final class VoicePublishService {
    private final Function<String, CompletableFuture<GatewayClient.AssetMetaResult>> metaFn;
    private final BiFunction<String, String, CompletableFuture<GatewayClient.DiscordPostResult>>
            discordPostFn;
    private final AssetRegistry assets;
    private final SelfPostTracker selfPosts;
    private final RateGate voiceGate;
    private final BooleanSupplier voiceEnabledFn;
    private final Consumer<Component> broadcastFn;
    private final Consumer<Runnable> mainThreadRunner;
    private final LongSupplier clock;
    private final IntSupplier voiceMaxSecondsFn;

    public VoicePublishService(FuguMediaBridgePlugin plugin, GatewayClient client, AssetRegistry assets) {
        this(
                client == null ? null : client::assetMetaAsync,
                client == null ? null : client::discordPostAsync,
                assets,
                plugin == null ? null : plugin.selfPosts(),
                plugin != null && plugin.voiceGate() != null
                        ? plugin.voiceGate()
                        : new RateGate(1, 10_000),
                () -> plugin == null || plugin.voiceEnabled(),
                component -> Bukkit.broadcast(component, "fugu.media.use"),
                task -> runOnMainThread(plugin, task),
                System::currentTimeMillis,
                () -> plugin == null ? VoiceChat.DEFAULT_MAX_SECONDS : plugin.voiceMaxSeconds());
    }

    VoicePublishService(
            Function<String, CompletableFuture<GatewayClient.AssetMetaResult>> metaFn,
            BiFunction<String, String, CompletableFuture<GatewayClient.DiscordPostResult>> discordPostFn,
            AssetRegistry assets,
            SelfPostTracker selfPosts,
            RateGate voiceGate,
            BooleanSupplier voiceEnabledFn,
            Consumer<Component> broadcastFn,
            Consumer<Runnable> mainThreadRunner,
            LongSupplier clock) {
        this(
                metaFn,
                discordPostFn,
                assets,
                selfPosts,
                voiceGate,
                voiceEnabledFn,
                broadcastFn,
                mainThreadRunner,
                clock,
                () -> VoiceChat.DEFAULT_MAX_SECONDS);
    }

    VoicePublishService(
            Function<String, CompletableFuture<GatewayClient.AssetMetaResult>> metaFn,
            BiFunction<String, String, CompletableFuture<GatewayClient.DiscordPostResult>> discordPostFn,
            AssetRegistry assets,
            SelfPostTracker selfPosts,
            RateGate voiceGate,
            BooleanSupplier voiceEnabledFn,
            Consumer<Component> broadcastFn,
            Consumer<Runnable> mainThreadRunner,
            LongSupplier clock,
            IntSupplier voiceMaxSecondsFn) {
        this.metaFn = metaFn;
        this.discordPostFn = discordPostFn;
        this.assets = assets;
        this.selfPosts = selfPosts;
        this.voiceGate = voiceGate != null ? voiceGate : new RateGate(1, 10_000);
        this.voiceEnabledFn = voiceEnabledFn != null ? voiceEnabledFn : () -> true;
        this.broadcastFn = broadcastFn;
        this.mainThreadRunner = mainThreadRunner != null ? mainThreadRunner : Runnable::run;
        this.clock = clock != null ? clock : System::currentTimeMillis;
        this.voiceMaxSecondsFn =
                voiceMaxSecondsFn != null
                        ? voiceMaxSecondsFn
                        : () -> VoiceChat.DEFAULT_MAX_SECONDS;
    }

    private int voiceMaxSeconds() {
        try {
            return VoiceChat.normalizeMaxSeconds(voiceMaxSecondsFn.getAsInt());
        } catch (RuntimeException ex) {
            return VoiceChat.DEFAULT_MAX_SECONDS;
        }
    }

    private static void runOnMainThread(FuguMediaBridgePlugin plugin, Runnable task) {
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (IllegalPluginAccessException ignored) {
            // plugin disabled concurrently
        }
    }

    public void publish(Player player, String rawAssetId) {
        if (player == null) {
            return;
        }
        String assetId = ImageIds.canonicalUuid(rawAssetId == null ? "" : rawAssetId.trim());
        if (assetId == null) {
            player.sendMessage("assetId が不正");
            return;
        }
        if (!voiceEnabledFn.getAsBoolean()) {
            player.sendMessage("ボイスメッセージは無効です");
            return;
        }
        if (!voiceGate.allow(player.getUniqueId().toString(), clock.getAsLong())) {
            player.sendMessage("ボイス送信の間隔が短すぎます。しばらく待ってから再送してください");
            return;
        }
        if (metaFn == null) {
            player.sendMessage("ボイスを確認できません（NO_GATEWAY）");
            return;
        }
        CompletableFuture<GatewayClient.AssetMetaResult> metaFuture;
        try {
            metaFuture = metaFn.apply(assetId);
        } catch (RuntimeException ex) {
            metaFuture = CompletableFuture.failedFuture(ex);
        }
        if (metaFuture == null) {
            player.sendMessage("ボイスを確認できません（NO_GATEWAY）");
            return;
        }
        metaFuture
                .orTimeout(5, TimeUnit.SECONDS)
                .whenComplete(
                        (meta, err) ->
                                mainThreadRunner.accept(() -> finishMeta(player, assetId, meta, err)));
    }

    private void finishMeta(
            Player player, String assetId, GatewayClient.AssetMetaResult meta, Throwable err) {
        if (err != null || meta == null || !meta.ok()) {
            String code = codeOf(meta, err);
            if ("ASSET_EXPIRED".equals(code)) {
                player.sendMessage("ボイスメッセージは期限切れです");
            } else if ("UNKNOWN_ASSET".equals(code)) {
                player.sendMessage("不明なボイスメッセージ");
            } else {
                player.sendMessage("ボイスを確認できません（" + ImageIds.safeCode(code) + "）");
            }
            return;
        }
        long expires = meta.expiresEpochSeconds();
        if (expires > 0 && expires <= clock.getAsLong() / 1000L) {
            player.sendMessage("ボイスメッセージは期限切れです");
            return;
        }
        if (!VoiceChat.isOggMime(meta.mime())) {
            player.sendMessage("ボイスメッセージではありません");
            return;
        }
        if (!MediaOwnership.owns(meta.subject(), player.getUniqueId())) {
            player.sendMessage("このボイスメッセージの所有者ではありません");
            return;
        }
        // Gateway meta is re-validated here (B-261 Fix-B): never trust a >max/oversized asset
        // into a broadcast. Limit = voice-max-seconds (1..30) + 500ms tolerance, aligning the
        // client fixed 30s recording cap with the gateway 30.5s rejection. The per-player
        // RateGate above is already consumed at this point (kept as-is for gateway protection).
        int maxSeconds = voiceMaxSeconds();
        if (VoiceChat.exceedsMaxDuration(meta.durationMs(), maxSeconds)) {
            player.sendMessage("ボイスメッセージが長すぎます（最大 " + maxSeconds + " 秒）");
            return;
        }
        if (VoiceChat.exceedsMaxBytes(meta.bytes())) {
            player.sendMessage("ボイスメッセージが大きすぎます（最大 512 KiB）");
            return;
        }
        if (assets != null) {
            AssetRegistry.NoteResult noted =
                    assets.note(assetId, player.getUniqueId(), player.getName());
            if (noted == AssetRegistry.NoteResult.OWNED_BY_OTHER) {
                player.sendMessage("このボイスメッセージは他のプレイヤーが登録済みです");
                return;
            }
        }
        postToDiscord(player, assetId, meta.durationMs());
    }

    private void postToDiscord(Player player, String assetId, int durationMs) {
        String caption = "MC:" + player.getName();
        if (selfPosts != null) {
            // Recorded before posting (same pattern as /media discord) so the webhook echo
            // is suppressed even if DiscordSRV delivers it before the gateway responds.
            selfPosts.recordCaption(caption);
        }
        if (discordPostFn == null) {
            broadcastAndNotify(player, assetId, durationMs, null, null);
            return;
        }
        CompletableFuture<GatewayClient.DiscordPostResult> postFuture;
        try {
            postFuture = discordPostFn.apply(assetId, caption);
        } catch (RuntimeException ex) {
            postFuture = CompletableFuture.failedFuture(ex);
        }
        if (postFuture == null) {
            broadcastAndNotify(player, assetId, durationMs, null, null);
            return;
        }
        postFuture
                .orTimeout(20, TimeUnit.SECONDS)
                .whenComplete(
                        (res, err) ->
                                mainThreadRunner.accept(
                                        () -> broadcastAndNotify(player, assetId, durationMs, res, err)));
    }

    private void broadcastAndNotify(
            Player player,
            String assetId,
            int durationMs,
            GatewayClient.DiscordPostResult res,
            Throwable err) {
        boolean discordOk = err == null && res != null && res.ok();
        if (discordOk
                && res.attachmentUrl() != null
                && !res.attachmentUrl().isBlank()
                && selfPosts != null) {
            selfPosts.recordUrl(res.attachmentUrl());
        }
        // MC delivery happens regardless of the Discord outcome.
        if (broadcastFn != null) {
            broadcastFn.accept(VoiceChat.component(player.getName(), assetId, durationMs));
        }
        if (!player.isOnline()) {
            return;
        }
        if (discordOk) {
            player.sendMessage("ボイスメッセージを送信しました");
        } else {
            String code = err != null ? "IO" : res == null ? "NO_GATEWAY" : res.code();
            player.sendMessage(
                    "ボイスメッセージを MC に配信しました（Discord 投稿は失敗しました: "
                            + ImageIds.safeCode(code)
                            + "）");
        }
    }

    private static String codeOf(GatewayClient.AssetMetaResult meta, Throwable err) {
        if (meta != null && meta.code() != null && !meta.code().isBlank()) {
            return meta.code();
        }
        if (err != null) {
            return "IO";
        }
        return "FAIL";
    }
}
