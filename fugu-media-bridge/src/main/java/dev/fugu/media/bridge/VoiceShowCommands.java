package dev.fugu.media.bridge;

import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;

/**
 * {@code /media voice show <assetId>} (B-261): mints a one-time read token on the gateway and
 * sends a {@link VoiceOfferFrame} only to the clicking player's Companion client.
 * No auto-play, no browser fallback, and no URL/token is ever shown in chat.
 */
public final class VoiceShowCommands {
    private final FuguMediaBridgePlugin plugin;
    private final GatewayClient client;
    private final String baseUrlOverride;
    private final BiFunction<String, String, java.util.concurrent.CompletableFuture<GatewayClient.ReadGrant>>
            readTokenFn;
    private final Consumer<Runnable> mainThreadRunner;
    private final BooleanSupplier voiceEnabledFn;
    private final RateGate fallbackShowGate = new RateGate(3, 10_000);

    public VoiceShowCommands(FuguMediaBridgePlugin plugin, GatewayClient client) {
        this(
                plugin,
                client,
                null,
                client == null ? null : client::readTokenAsync,
                task -> runOnMainThread(plugin, task),
                () -> plugin == null || plugin.voiceEnabled());
    }

    /** Same guard as {@code VoicePublishService.runOnMainThread} (B-261 Fix-B). */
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

    VoiceShowCommands(
            FuguMediaBridgePlugin plugin,
            GatewayClient client,
            String baseUrlOverride,
            BiFunction<String, String, java.util.concurrent.CompletableFuture<GatewayClient.ReadGrant>>
                    readTokenFn,
            Consumer<Runnable> mainThreadRunner,
            BooleanSupplier voiceEnabledFn) {
        this.plugin = plugin;
        this.client = client;
        this.baseUrlOverride = baseUrlOverride;
        this.readTokenFn = readTokenFn;
        this.mainThreadRunner = mainThreadRunner != null ? mainThreadRunner : Runnable::run;
        this.voiceEnabledFn = voiceEnabledFn != null ? voiceEnabledFn : () -> true;
    }

    private String effectiveBaseUrl() {
        if (baseUrlOverride != null) {
            return baseUrlOverride;
        }
        return client == null ? "" : client.baseUrl();
    }

    public void show(Player player, String rawId) {
        if (player == null) {
            return;
        }
        RateGate gate = plugin != null && plugin.showGate() != null ? plugin.showGate() : fallbackShowGate;
        if (!gate.allow(player.getUniqueId().toString(), System.currentTimeMillis())) {
            player.sendMessage("ボイスの再生が多すぎます");
            return;
        }
        String assetId = ImageIds.canonicalUuid(rawId == null ? "" : rawId.trim());
        if (assetId == null) {
            player.sendMessage("ボイス id が不正");
            return;
        }
        if (!voiceEnabledFn.getAsBoolean()) {
            player.sendMessage("ボイスメッセージは無効です");
            return;
        }
        if (!hasVoiceCompanion(player)) {
            player.sendMessage(voiceCompanionNeededComponent());
            return;
        }
        if (readTokenFn == null) {
            player.sendMessage("再生できません（NO_GATEWAY）");
            return;
        }
        final String requestedId = assetId;
        readTokenFn
                .apply(assetId, player.getUniqueId().toString())
                .orTimeout(8, TimeUnit.SECONDS)
                .whenComplete(
                        (res, err) ->
                                mainThreadRunner.accept(
                                        () -> finish(player, requestedId, res, err)));
    }

    private void finish(Player player, String requestedId, GatewayClient.ReadGrant res, Throwable err) {
        if (!player.isOnline()) {
            return;
        }
        if (err != null || res == null || !res.ok()) {
            String code = codeOf(res, err);
            if ("ASSET_EXPIRED".equals(code)) {
                player.sendMessage("ボイスメッセージは期限切れです");
            } else if ("UNKNOWN_ASSET".equals(code)) {
                player.sendMessage("不明なボイスメッセージ");
            } else {
                player.sendMessage("再生できません（" + ImageIds.safeCode(code) + "）");
            }
            return;
        }
        deliver(player, requestedId, res);
    }

    void deliver(Player player, String requestedId, GatewayClient.ReadGrant res) {
        if (!hasVoiceCompanion(player)) {
            player.sendMessage(voiceCompanionNeededComponent());
            return;
        }
        // Mime gate (B-261 Fix-B): a non-blank non-audio/ogg mime is never offered.
        // The read token is already minted/consumed at this point, but nothing is sent.
        // A blank mime keeps the legacy default of audio/ogg.
        String rawMime = res.mime();
        if (rawMime != null && !rawMime.isBlank() && !VoiceChat.isOggMime(rawMime)) {
            player.sendMessage("再生できません（BAD_MIME）");
            return;
        }
        try {
            String fromGrant = ImageIds.canonicalUuid(res.assetId() == null ? "" : res.assetId());
            String assetId = fromGrant != null ? fromGrant : requestedId;
            String mime =
                    rawMime == null || rawMime.isBlank()
                            ? "audio/ogg"
                            : VoiceChat.normalizeMime(rawMime);
            byte[] payload =
                    VoiceOfferFrame.encode(
                            new VoiceOfferFrame.Offer(
                                    assetId,
                                    mime,
                                    Math.max(0, res.bytes()),
                                    Math.max(0, res.durationMs()),
                                    res.readToken(),
                                    effectiveBaseUrl()));
            player.sendPluginMessage(plugin, VoiceOfferFrame.CHANNEL, payload);
        } catch (RuntimeException ex) {
            player.sendMessage("再生できません（FRAME）");
        }
    }

    static boolean hasVoiceCompanion(Player player) {
        if (player == null) {
            return false;
        }
        Set<String> channels = player.getListeningPluginChannels();
        return channels != null && channels.contains(VoiceOfferFrame.CHANNEL);
    }

    static Component voiceCompanionNeededComponent() {
        return Component.text("ボイス再生には Fugu Companion が必要です").color(NamedTextColor.GRAY);
    }

    private static String codeOf(GatewayClient.ReadGrant res, Throwable err) {
        if (res != null && res.code() != null && !res.code().isBlank()) {
            return res.code();
        }
        if (err != null) {
            return "IO";
        }
        return "FAIL";
    }
}
