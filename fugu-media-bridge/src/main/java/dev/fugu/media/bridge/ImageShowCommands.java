package dev.fugu.media.bridge;

import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** /media inbound and /media show. Paper never reads image bytes. */
public final class ImageShowCommands {
    private final FuguMediaBridgePlugin plugin;
    private final GatewayClient client;

    public ImageShowCommands(FuguMediaBridgePlugin plugin, GatewayClient client) {
        this.plugin = plugin;
        this.client = client;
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
        if (!plugin.showGate().allow(player.getUniqueId().toString(), System.currentTimeMillis())) {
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
            mint(player, known);
            return;
        }
        String url = entry.get().url();
        player.sendMessage("画像を取得しています…");
        String subject = player.getUniqueId().toString();
        client.importDiscordAsync(url, subject)
                .orTimeout(25, TimeUnit.SECONDS)
                .whenComplete(
                        (res, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> finishImport(player, offerId, res, err)));
    }

    private void finishImport(Player player, String offerId, GatewayClient.ReadGrant res, Throwable err) {
        if (!player.isOnline()) {
            return;
        }
        if (err != null || res == null || !res.ok()) {
            player.sendMessage("表示できません（" + ImageIds.safeCode(codeOf(res, err)) + "）");
            return;
        }
        plugin.offers().rememberAsset(offerId, res.assetId());
        deliver(player, res);
    }

    private void mint(Player player, String assetId) {
        player.sendMessage("画像を開いています…");
        client.readTokenAsync(assetId, player.getUniqueId().toString())
                .orTimeout(8, TimeUnit.SECONDS)
                .whenComplete(
                        (res, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (!player.isOnline()) {
                                                        return;
                                                    }
                                                    if (err != null || res == null || !res.ok()) {
                                                        player.sendMessage(
                                                                "表示できません（" + ImageIds.safeCode(codeOf(res, err)) + "）");
                                                        return;
                                                    }
                                                    deliver(player, res);
                                                }));
    }

    private void deliver(Player player, GatewayClient.ReadGrant res) {
        try {
            byte[] payload =
                    MediaOfferFrame.encode(
                            new MediaOfferFrame.Offer(
                                    res.assetId(),
                                    res.mime() == null ? "image/png" : res.mime(),
                                    Math.max(0, res.bytes()),
                                    res.readToken(),
                                    client.baseUrl()));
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
