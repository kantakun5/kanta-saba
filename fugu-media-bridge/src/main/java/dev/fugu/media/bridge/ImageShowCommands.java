package dev.fugu.media.bridge;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** /media inbound and /media show. Paper never reads image bytes. */
public final class ImageShowCommands {
    private final FuguMediaBridgePlugin plugin;
    private final GatewayClient client;
    private final String baseUrlOverride;
    private final BiFunction<String, String, CompletableFuture<GatewayClient.ReadGrant>> readTokenFn;
    private final Consumer<Runnable> mainThreadRunner;
    private final RateGate fallbackShowGate = new RateGate(3, 10_000);

    public ImageShowCommands(FuguMediaBridgePlugin plugin, GatewayClient client) {
        this(
                plugin,
                client,
                null,
                client == null ? null : client::readTokenAsync,
                task -> Bukkit.getScheduler().runTask(plugin, task));
    }

    ImageShowCommands(
            FuguMediaBridgePlugin plugin,
            GatewayClient client,
            String baseUrlOverride,
            BiFunction<String, String, CompletableFuture<GatewayClient.ReadGrant>> readTokenFn,
            Consumer<Runnable> mainThreadRunner) {
        this.plugin = plugin;
        this.client = client;
        this.baseUrlOverride = baseUrlOverride;
        this.readTokenFn = readTokenFn;
        this.mainThreadRunner = mainThreadRunner != null ? mainThreadRunner : Runnable::run;
    }

    private String effectiveBaseUrl() {
        if (baseUrlOverride != null) {
            return baseUrlOverride;
        }
        return client == null ? "" : client.baseUrl();
    }

    public void inbound(Player player, String url) {
        if (!plugin.inboundGate().allow(player.getUniqueId().toString(), System.currentTimeMillis())) {
            player.sendMessage("画像の案内が多すぎます");
            return;
        }
        var rejected = DiscordCdnUrls.reject(url);
        if (rejected.isPresent()) {
            player.sendMessage("画像URLを拒否しました（" + rejected.get() + "）");
            return;
        }
        String code = plugin.announce(player.getName(), url, 0);
        if ("DUP".equals(code)) {
            player.sendMessage("同じ画像はすでに案内済みです");
            return;
        }
        if (!"OK".equals(code)) {
            player.sendMessage("画像URLを拒否しました（" + ImageIds.safeCode(code) + "）");
        }
    }

    public void show(Player player, String rawId) {
        RateGate gate = plugin != null ? plugin.showGate() : fallbackShowGate;
        if (!gate.allow(player.getUniqueId().toString(), System.currentTimeMillis())) {
            player.sendMessage("画像の表示が多すぎます");
            return;
        }
        String id = rawId == null ? "" : rawId.trim().toLowerCase(Locale.ROOT);
        if (ImageIds.offerId(id)) {
            showOffer(player, id);
            return;
        }
        String assetId = ImageIds.canonicalUuid(id);
        if (assetId != null) {
            if (!hasMediaCompanion(player) && !PublicGatewayUrlValidator.isSafePublicGatewayUrl(effectiveBaseUrl())) {
                player.sendMessage(honestNoCompanionComponent());
                return;
            }
            mint(player, assetId);
            return;
        }
        player.sendMessage("画像 id が不正");
    }

    private void showOffer(Player player, String offerId) {
        var entry = plugin.offers().get(offerId, System.currentTimeMillis());
        if (entry.isEmpty()) {
            player.sendMessage("不明な画像");
            return;
        }
        String known = entry.get().assetId();
        if (known != null && !known.isBlank()) {
            if (!hasMediaCompanion(player) && !PublicGatewayUrlValidator.isSafePublicGatewayUrl(effectiveBaseUrl())) {
                player.sendMessage(honestNoCompanionComponent());
                return;
            }
            mint(player, known);
            return;
        }
        if (!hasMediaCompanion(player) && !PublicGatewayUrlValidator.isSafePublicGatewayUrl(effectiveBaseUrl())) {
            player.sendMessage(honestNoCompanionComponent());
            return;
        }
        String url = entry.get().url();
        player.sendMessage("画像を取得しています…");
        String subject = player.getUniqueId().toString();
        client.importDiscordAsync(url, subject)
                .orTimeout(25, TimeUnit.SECONDS)
                .whenComplete(
                        (res, err) ->
                                mainThreadRunner.accept(() -> finishImport(player, offerId, res, err)));
    }

    private void finishImport(Player player, String offerId, GatewayClient.ReadGrant res, Throwable err) {
        if (!player.isOnline()) {
            return;
        }
        if (err != null || res == null || !res.ok()) {
            if (!hasMediaCompanion(player)) {
                player.sendMessage(honestNoCompanionComponent());
            } else {
                player.sendMessage("表示できません（" + ImageIds.safeCode(codeOf(res, err)) + "）");
            }
            return;
        }
        plugin.offers().rememberAsset(offerId, res.assetId());
        deliver(player, res);
    }

    private void mint(Player player, String assetId) {
        if (readTokenFn == null) {
            if (!hasMediaCompanion(player)) {
                player.sendMessage(honestNoCompanionComponent());
            } else {
                player.sendMessage("表示できません（NO_GATEWAY）");
            }
            return;
        }
        boolean modClient = hasMediaCompanion(player);
        if (modClient) {
            player.sendMessage("画像を開いています…");
        }
        readTokenFn
                .apply(assetId, player.getUniqueId().toString())
                .orTimeout(8, TimeUnit.SECONDS)
                .whenComplete(
                        (res, err) ->
                                mainThreadRunner.accept(
                                        () -> {
                                            if (!player.isOnline()) {
                                                return;
                                            }
                                            if (err != null || res == null || !res.ok()) {
                                                if (!hasMediaCompanion(player)) {
                                                    player.sendMessage(honestNoCompanionComponent());
                                                } else {
                                                    player.sendMessage(
                                                            "表示できません（"
                                                                    + ImageIds.safeCode(codeOf(res, err))
                                                                    + "）");
                                                }
                                                return;
                                            }
                                            deliver(player, res);
                                        }));
    }

    static boolean hasMediaCompanion(Player player) {
        if (player == null) {
            return false;
        }
        Set<String> channels = player.getListeningPluginChannels();
        return channels != null && channels.contains(MediaOfferFrame.CHANNEL);
    }

    static Optional<String> buildBrowserViewUrl(
            String publicGatewayBaseUrl, String assetId, String readToken) {
        if (!PublicGatewayUrlValidator.isSafePublicGatewayUrl(publicGatewayBaseUrl)) {
            return Optional.empty();
        }
        String base = GatewayOrigin.accept(publicGatewayBaseUrl).orElse("");
        if (base.isEmpty()) {
            return Optional.empty();
        }
        String canonical = ImageIds.canonicalUuid(assetId == null ? "" : assetId.trim());
        if (canonical == null || readToken == null || readToken.isBlank()) {
            return Optional.empty();
        }
        String encoded = URLEncoder.encode(readToken.trim(), StandardCharsets.UTF_8);
        return Optional.of(base + "/v1/view/" + canonical + "?t=" + encoded);
    }

    static Component honestNoCompanionComponent() {
        return Component.text("チャット内画像プレビューには Companion MOD が必要です")
                .color(NamedTextColor.GRAY);
    }

    static Component nonModFallbackComponent(
            String publicGatewayBaseUrl, String assetId, String readToken) {
        Optional<String> browserUrl = buildBrowserViewUrl(publicGatewayBaseUrl, assetId, readToken);
        if (browserUrl.isPresent()) {
            String url = browserUrl.get();
            return Component.text(
                            "Companion MOD 未導入のためチャット内プレビューは表示できません。ブラウザで開く: " + url)
                    .color(NamedTextColor.YELLOW)
                    .clickEvent(ClickEvent.openUrl(url))
                    .hoverEvent(HoverEvent.showText(Component.text("クリックしてブラウザで画像を開く")));
        }
        return honestNoCompanionComponent();
    }

    void deliver(Player player, GatewayClient.ReadGrant res) {
        if (!hasMediaCompanion(player)) {
            player.sendMessage(nonModFallbackComponent(effectiveBaseUrl(), res.assetId(), res.readToken()));
            return;
        }
        try {
            byte[] payload =
                    MediaOfferFrame.encode(
                            new MediaOfferFrame.Offer(
                                    res.assetId(),
                                    res.mime() == null ? "image/png" : res.mime(),
                                    Math.max(0, res.bytes()),
                                    res.readToken(),
                                    effectiveBaseUrl()));
            player.sendPluginMessage(plugin, MediaOfferFrame.CHANNEL, payload);
            player.sendMessage("表示を送りました。開かないときは Companion を更新してください");
        } catch (RuntimeException ex) {
            player.sendMessage("表示できません（FRAME）");
        }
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
