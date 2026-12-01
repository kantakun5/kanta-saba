package dev.fugu.media.bridge;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class MediaCommand implements CommandExecutor {
    private final FuguMediaBridgePlugin plugin;
    private final GatewayClient client;
    private final AssetRegistry assets;
    private final ImageShowCommands images;

    public MediaCommand(FuguMediaBridgePlugin plugin, GatewayClient client, AssetRegistry assets) {
        this.plugin = plugin;
        this.client = client;
        this.assets = assets;
        this.images = new ImageShowCommands(plugin, client);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(
                    "/media <status|token|session|complete|info|discord|forget|inbound|show>");
            return true;
        }
        String sub = args[0].toLowerCase();
        switch (sub) {
            case "status" -> status(sender);
            case "token", "session" -> session(sender);
            case "complete" -> complete(sender, args);
            case "info" -> info(sender, args);
            case "discord" -> discord(sender, args);
            case "forget", "delete" -> forget(sender, args);
            case "inbound" -> inbound(sender, args);
            case "show" -> show(sender, args);
            default ->
                    sender.sendMessage(
                            "/media <status|token|session|complete|info|discord|forget|inbound|show>");
        }
        return true;
    }

    private void status(CommandSender sender) {
        sender.sendMessage("MediaGateway probe… (" + client.baseUrl() + ")");
        client.healthAsync()
                .orTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete(
                        (up, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (err != null || up.isEmpty()) {
                                                        sender.sendMessage(
                                                                "gateway=DOWN（kill 耐性: ゲーム継続・media のみ不可）");
                                                        return;
                                                    }
                                                    sender.sendMessage(
                                                            "gateway="
                                                                    + up.get()
                                                                    + " noted="
                                                                    + assets.size());
                                                }));
    }

    private void session(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return;
        }
        if (!player.hasPermission("fugu.media.session") && !player.isOp()) {
            sender.sendMessage("permission fugu.media.session が必要（管理者のみ）");
            return;
        }
        sender.sendMessage("upload session 発行中…");
        client.issueTokenAsync(player.getUniqueId().toString())
                .orTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete(
                        (tok, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (err != null
                                                            || tok.isEmpty()
                                                            || tok.get().isBlank()) {
                                                        sender.sendMessage("session 失敗（gateway DOWN?）");
                                                        return;
                                                    }
                                                    String token = tok.get();
                                                    Path out =
                                                            plugin.getDataFolder()
                                                                    .toPath()
                                                                    .resolve(
                                                                            "last-session-"
                                                                                    + player.getName()
                                                                                    + ".txt");
                                                    String body;
                                                    try {
                                                        Files.createDirectories(plugin.getDataFolder().toPath());
                                                        body =
                                                                "gateway="
                                                                        + client.baseUrl()
                                                                        + "\n"
                                                                        + "token="
                                                                        + token
                                                                        + "\n"
                                                                        + "player="
                                                                        + player.getUniqueId()
                                                                        + "\n";
                                                        Files.writeString(out, body, StandardCharsets.UTF_8);
                                                        // Shared path for same-machine Fabric Companion
                                                        Path shared =
                                                                Path.of("media-gateway")
                                                                        .toAbsolutePath()
                                                                        .normalize()
                                                                        .resolve("last-session.txt");
                                                        try {
                                                            Files.createDirectories(shared.getParent());
                                                            Files.writeString(shared, body, StandardCharsets.UTF_8);
                                                        } catch (Exception ignored) {
                                                            // optional
                                                        }
                                                    } catch (Exception ex) {
                                                        sender.sendMessage("session file write failed");
                                                        return;
                                                    }
                                                    sender.sendMessage(
                                                            "OK session gateway="
                                                                    + client.baseUrl()
                                                                    + " file="
                                                                    + out.getFileName());
                                                    player.sendMessage(
                                                            net.kyori.adventure.text.Component.text(
                                                                            "[クリックで session をコピー] Companion: 画像をコピー→キーで upload")
                                                                    .color(
                                                                            net.kyori.adventure.text.format
                                                                                    .NamedTextColor.AQUA)
                                                                    .clickEvent(
                                                                            net.kyori.adventure.text.event
                                                                                    .ClickEvent
                                                                                    .copyToClipboard(
                                                                                            body)));
                                                    sender.sendMessage(
                                                            "CLI: ClipboardUploadMain --session-file <path>");
                                                }));
    }

    private void complete(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("/media complete <assetId>");
            return;
        }
        String assetId = ImageIds.canonicalUuid(args[1].trim());
        if (assetId == null) {
            sender.sendMessage("assetId が不正");
            return;
        }
        if (!plugin.completeGate()
                .allow(player.getUniqueId().toString(), System.currentTimeMillis())) {
            sender.sendMessage("complete の連打は控えてください");
            return;
        }
        sender.sendMessage("Gateway で所有者を確認中…");
        client.assetMetaAsync(assetId)
                .orTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete(
                        (meta, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (err != null || meta == null || !meta.ok()) {
                                                        String code =
                                                                err != null
                                                                        ? err.getClass()
                                                                                .getSimpleName()
                                                                        : meta == null
                                                                                ? "?"
                                                                                : meta.code();
                                                        sender.sendMessage(
                                                                "complete 失敗: "
                                                                        + code
                                                                        + "（Gateway で確認できません）");
                                                        return;
                                                    }
                                                    if (!MediaOwnership.owns(
                                                            meta.subject(),
                                                            player.getUniqueId())) {
                                                        sender.sendMessage(
                                                                "この画像の所有者ではありません");
                                                        return;
                                                    }
                                                    AssetRegistry.NoteResult noted =
                                                            assets.note(
                                                                    assetId,
                                                                    player.getUniqueId(),
                                                                    player.getName());
                                                    if (noted
                                                            == AssetRegistry.NoteResult
                                                                    .OWNED_BY_OTHER) {
                                                        sender.sendMessage(
                                                                "この画像は他のプレイヤーが登録済みです");
                                                        return;
                                                    }
                                                    sender.sendMessage(
                                                            "OK complete assetId="
                                                                    + assetId
                                                                    + " noted="
                                                                    + assets.size()
                                                                    + "（バイナリ未受信）");
                                                    // Announce the image now; Discord posting must not
                                                    // delay the chat line.
                                                    Bukkit.broadcast(
                                                            ImageChat.component(
                                                                    player.getName(), assetId),
                                                            "fugu.media.use");
                                                }));
    }

    private void info(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("/media info <assetId>");
            return;
        }
        String canonical = ImageIds.canonicalUuid(args[1].trim());
        if (canonical == null) {
            sender.sendMessage("invalid assetId");
            return;
        }
        assets.get(canonical)
                .ifPresentOrElse(
                        e -> {
                            boolean admin =
                                    !(sender instanceof Player player)
                                            || player.isOp()
                                            || player.hasPermission("fugu.media.admin");
                            boolean owner =
                                    sender instanceof Player player
                                            && e.playerId().equals(player.getUniqueId());
                            boolean show = MediaVisibility.showOwner(admin, owner);
                            sender.sendMessage(
                                    "asset="
                                            + e.assetId()
                                            + " player="
                                            + (show ? e.playerName() : "(hidden)")
                                            + " at="
                                            + (show ? e.notedAtEpochMs() : "(hidden)"));
                        },
                        () -> sender.sendMessage("unknown assetId（Paper レジストリ）"));
    }

    private void discord(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("/media discord <assetId>");
            return;
        }
        String assetId = ImageIds.canonicalUuid(args[1].trim());
        if (assetId == null) {
            sender.sendMessage("assetId が不正");
            return;
        }
        var entry = assets.get(assetId);
        if (entry.isEmpty()) {
            sender.sendMessage("先に /media complete <assetId> が必要（Paper メタ登録）");
            return;
        }
        boolean admin = player.isOp() || player.hasPermission("fugu.media.admin");
        if (!admin && !entry.get().playerId().equals(player.getUniqueId())) {
            sender.sendMessage("自分の画像だけ Discord に投稿できます");
            return;
        }
        if (!plugin.discordGate()
                .allow(player.getUniqueId().toString(), System.currentTimeMillis())) {
            sender.sendMessage("Discord 投稿の連打は控えてください");
            return;
        }
        sender.sendMessage("Discord 投稿依頼中…（Gateway が送信・Paper はバイナリ無し）");
        String caption = "MC:" + player.getName();
        client.discordPostAsync(assetId, caption)
                .orTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete(
                        (res, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (err != null || res == null || !res.ok()) {
                                                        String code =
                                                                err != null
                                                                        ? err.getMessage()
                                                                        : res == null
                                                                                ? "?"
                                                                                : res.code();
                                                        sender.sendMessage(
                                                                "Discord 失敗: "
                                                                        + code
                                                                        + (res != null
                                                                                        && "DISCORD_DISABLED"
                                                                                                .equals(
                                                                                                        res
                                                                                                                .code())
                                                                                ? "（media-gateway/discord-webhook.url を設定）"
                                                                                : ""));
                                                        return;
                                                    }
                                                    String link =
                                                            res.attachmentUrl() != null
                                                                            && !res.attachmentUrl()
                                                                                    .isBlank()
                                                                    ? res.attachmentUrl()
                                                                    : res.messageUrl();
                                                    sender.sendMessage(
                                                            "Discord OK"
                                                                    + (link == null || link.isBlank()
                                                                            ? ""
                                                                            : " url=" + link));
                                                    Bukkit.broadcast(
                                                            net.kyori.adventure.text.Component.text(
                                                                    "[media] "
                                                                            + player.getName()
                                                                            + " → Discord"
                                                                            + (link == null
                                                                                            || link
                                                                                                    .isBlank()
                                                                                    ? ""
                                                                                    : " "
                                                                                            + link)),
                                                            "fugu.media.use");
                                                }));
    }

    private void inbound(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("/media inbound <discord cdn url>");
            return;
        }
        String url = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)).trim();
        images.inbound(player, url);
    }

    private void show(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("/media show <id>");
            return;
        }
        images.show(player, args[1]);
    }

    private void forget(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("/media forget <assetId>");
            return;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return;
        }
        String assetId = ImageIds.canonicalUuid(args[1].trim());
        if (assetId == null) {
            sender.sendMessage("assetId が不正");
            return;
        }
        boolean admin = player.isOp() || player.hasPermission("fugu.media.admin");
        var entry = assets.get(assetId);
        ForgetPolicy.Decision decision =
                ForgetPolicy.decide(
                        admin,
                        entry.map(e -> e.playerId()).orElse(null),
                        player.getUniqueId());
        if (decision == ForgetPolicy.Decision.UNKNOWN) {
            sender.sendMessage("不明な画像です");
            return;
        }
        if (decision == ForgetPolicy.Decision.NOT_OWNER) {
            sender.sendMessage("自分の画像だけ削除できます");
            return;
        }
        sender.sendMessage("Gateway 削除依頼中…（Paper はメタのみ除去）");
        client.deleteAssetAsync(assetId)
                .orTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete(
                        (res, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    boolean gatewayOk =
                                                            err == null && res != null && res.ok();
                                                    String code =
                                                            err != null
                                                                    ? err.getMessage()
                                                                    : res == null
                                                                            ? "?"
                                                                            : res.code();
                                                    if (!ForgetFlow.removeLocal(
                                                            gatewayOk,
                                                            res == null ? null : res.code())) {
                                                        sender.sendMessage(
                                                                "forget 失敗: "
                                                                        + code
                                                                        + " paper=kept（再試行できます）");
                                                        return;
                                                    }
                                                    boolean local = assets.forget(assetId);
                                                    sender.sendMessage(
                                                            "OK forget assetId="
                                                                    + assetId
                                                                    + " gateway="
                                                                    + (gatewayOk ? "DELETED" : code)
                                                                    + " paper="
                                                                    + (local ? "removed" : "absent"));
                                                }));
    }
}
