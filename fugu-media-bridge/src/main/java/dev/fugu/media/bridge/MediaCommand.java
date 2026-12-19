package dev.fugu.media.bridge;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;

public final class MediaCommand implements CommandExecutor {
    private static final long DISCORD_WAIT_COMPLETE_SECONDS = 6L;

    private final FuguMediaBridgePlugin plugin;
    private final GatewayClient client;
    private final AssetRegistry assets;
    private final ImageShowCommands images;
    private final VoiceShowCommands voiceShows;
    private final VoicePublishService voicePublish;
    private final ConcurrentHashMap<String, CompletableFuture<Boolean>> pendingCompletes =
            new ConcurrentHashMap<>();
    private final Set<String> activeDiscordWaits = ConcurrentHashMap.newKeySet();

    public MediaCommand(FuguMediaBridgePlugin plugin, GatewayClient client, AssetRegistry assets) {
        this.plugin = plugin;
        this.client = client;
        this.assets = assets;
        this.images = new ImageShowCommands(plugin, client);
        this.voiceShows = new VoiceShowCommands(plugin, client);
        this.voicePublish = new VoicePublishService(plugin, client, assets);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(
                    "/media <status|token|session|complete|info|discord|forget|inbound|show|voice>");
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
            case "voice" -> voice(sender, args);
            default ->
                    sender.sendMessage(
                            "/media <status|token|session|complete|info|discord|forget|inbound|show|voice>");
        }
        return true;
    }

    private void status(CommandSender sender) {
        sender.sendMessage("MediaGateway probe… (" + client.baseUrl() + ")");
        client.healthAsync()
                .orTimeout(3, TimeUnit.SECONDS)
                .whenComplete(
                        (up, err) ->
                                runSync(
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
                .orTimeout(3, TimeUnit.SECONDS)
                .whenComplete(
                        (tok, err) ->
                                runSync(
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
        CompletableFuture<Boolean> pending = new CompletableFuture<>();
        registerPendingComplete(pendingCompletes, assetId, pending);
        sender.sendMessage("Gateway で所有者を確認中…");
        client.assetMetaAsync(assetId)
                .orTimeout(5, TimeUnit.SECONDS)
                .whenComplete(
                        (meta, err) ->
                                runSync(
                                        () -> {
                                            boolean notedOk = false;
                                            try {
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
                                                        meta.subject(), player.getUniqueId())) {
                                                    sender.sendMessage("この画像の所有者ではありません");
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
                                                    sender.sendMessage("この画像は他のプレイヤーが登録済みです");
                                                    return;
                                                }
                                                notedOk = true;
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
                                            } finally {
                                                completePending(
                                                        pendingCompletes, assetId, pending, notedOk);
                                            }
                                        },
                                        () ->
                                                completePending(
                                                        pendingCompletes, assetId, pending, false)));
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
        awaitPendingComplete(
                pendingCompletes,
                assets,
                assetId,
                DISCORD_WAIT_COMPLETE_SECONDS,
                TimeUnit.SECONDS,
                this::runSync,
                player::isOnline,
                activeDiscordWaits,
                player.getUniqueId() + ":" + assetId,
                () -> player.sendMessage("Discord 投稿の完了待機中です…"),
                entry -> continueDiscordPost(player, assetId, entry),
                () -> player.sendMessage("先に /media complete <assetId> が必要（Paper メタ登録）"));
    }

    private void continueDiscordPost(Player player, String assetId, AssetRegistry.Entry entry) {
        boolean admin = player.isOp() || player.hasPermission("fugu.media.admin");
        if (!admin && !entry.playerId().equals(player.getUniqueId())) {
            player.sendMessage("自分の画像だけ Discord に投稿できます");
            return;
        }
        if (!plugin.discordGate()
                .allow(player.getUniqueId().toString(), System.currentTimeMillis())) {
            player.sendMessage("Discord 投稿の連打は控えてください");
            return;
        }
        player.sendMessage("Discord 投稿依頼中…（Gateway が送信・Paper はバイナリ無し）");
        String caption = "MC:" + player.getName();
        SelfPostTracker selfPosts = plugin.selfPosts();
        if (selfPosts != null) {
            selfPosts.recordCaption(caption);
        }
        client.discordPostAsync(assetId, caption)
                .orTimeout(20, TimeUnit.SECONDS)
                .whenComplete(
                        (res, err) -> {
                            if (err == null
                                    && res != null
                                    && res.ok()
                                    && res.attachmentUrl() != null
                                    && !res.attachmentUrl().isBlank()
                                    && selfPosts != null) {
                                selfPosts.recordUrl(res.attachmentUrl());
                            }
                            runSync(
                                    () -> {
                                        if (err != null || res == null || !res.ok()) {
                                            String code =
                                                    err != null
                                                            ? err.getMessage()
                                                            : res == null ? "?" : res.code();
                                            player.sendMessage(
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
                                                                && !res.attachmentUrl().isBlank()
                                                        ? res.attachmentUrl()
                                                        : res.messageUrl();
                                        player.sendMessage(
                                                "Discord OK"
                                                        + (link == null || link.isBlank()
                                                                ? ""
                                                                : " url=" + link));
                                        Bukkit.broadcast(
                                                net.kyori.adventure.text.Component.text(
                                                        "[media] "
                                                                + player.getName()
                                                                + " → Discord"
                                                                + (link == null || link.isBlank()
                                                                        ? ""
                                                                        : " " + link)),
                                                "fugu.media.use");
                                    });
                        });
    }

    static void registerPendingComplete(
            ConcurrentHashMap<String, CompletableFuture<Boolean>> pendingCompletes,
            String assetId,
            CompletableFuture<Boolean> pending) {
        CompletableFuture<Boolean> previous = pendingCompletes.put(assetId, pending);
        if (previous != null && !previous.isDone()) {
            pending.whenComplete(
                    (ok, throwable) -> {
                        if (Boolean.TRUE.equals(ok) && throwable == null) {
                            previous.complete(true);
                        }
                    });
        }
    }

    static void completePending(
            ConcurrentHashMap<String, CompletableFuture<Boolean>> pendingCompletes,
            String assetId,
            CompletableFuture<Boolean> pending,
            boolean success) {
        pending.complete(success);
        pendingCompletes.remove(assetId, pending);
    }

    static void awaitPendingComplete(
            ConcurrentHashMap<String, CompletableFuture<Boolean>> pendingCompletes,
            AssetRegistry assets,
            String assetId,
            long timeout,
            TimeUnit timeoutUnit,
            Consumer<Runnable> mainThreadRunner,
            BooleanSupplier isOnline,
            Consumer<AssetRegistry.Entry> onReady,
            Runnable onMissingOrFailed) {
        awaitPendingComplete(
                pendingCompletes,
                assets,
                assetId,
                timeout,
                timeoutUnit,
                mainThreadRunner,
                isOnline,
                null,
                null,
                null,
                onReady,
                onMissingOrFailed);
    }

    static void awaitPendingComplete(
            ConcurrentHashMap<String, CompletableFuture<Boolean>> pendingCompletes,
            AssetRegistry assets,
            String assetId,
            long timeout,
            TimeUnit timeoutUnit,
            Consumer<Runnable> mainThreadRunner,
            BooleanSupplier isOnline,
            Set<String> activeWaits,
            String waitKey,
            Runnable onAlreadyWaiting,
            Consumer<AssetRegistry.Entry> onReady,
            Runnable onMissingOrFailed) {
        Optional<AssetRegistry.Entry> immediate = assets.get(assetId);
        if (immediate.isPresent()) {
            onReady.accept(immediate.get());
            return;
        }
        CompletableFuture<Boolean> inFlight = pendingCompletes.get(assetId);
        if (inFlight == null) {
            Optional<AssetRegistry.Entry> recheck = assets.get(assetId);
            if (recheck.isPresent()) {
                onReady.accept(recheck.get());
            } else {
                onMissingOrFailed.run();
            }
            return;
        }
        if (activeWaits != null && waitKey != null && !activeWaits.add(waitKey)) {
            if (onAlreadyWaiting != null) {
                onAlreadyWaiting.run();
            }
            return;
        }
        inFlight.copy()
                .orTimeout(timeout, timeoutUnit)
                .whenComplete(
                        (completed, err) -> {
                            if (activeWaits != null && waitKey != null) {
                                activeWaits.remove(waitKey);
                            }
                            mainThreadRunner.accept(
                                    () -> {
                                        if (!isOnline.getAsBoolean()) {
                                            return;
                                        }
                                        Optional<AssetRegistry.Entry> resolved =
                                                assets.get(assetId);
                                        if (err != null || resolved.isEmpty()) {
                                            onMissingOrFailed.run();
                                            return;
                                        }
                                        onReady.accept(resolved.get());
                                    });
                        });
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

    private void voice(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return;
        }
        if (args.length < 2) {
            sender.sendMessage("/media voice <assetId>");
            return;
        }
        // /media voice show <assetId> is the click-to-play path; /media voice <assetId> publishes.
        if (args.length >= 3 && "show".equalsIgnoreCase(args[1])) {
            voiceShows.show(player, args[2]);
            return;
        }
        voicePublish.publish(player, args[1]);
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
                .orTimeout(8, TimeUnit.SECONDS)
                .whenComplete(
                        (res, err) ->
                                runSync(
                                        () -> {
                                            boolean gatewayOk =
                                                    err == null && res != null && res.ok();
                                            String code =
                                                    err != null
                                                            ? err.getMessage()
                                                            : res == null ? "?" : res.code();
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

    private void runSync(Runnable task) {
        runSync(task, null);
    }

    private void runSync(Runnable task, Runnable onUnavailable) {
        if (task == null || !plugin.isEnabled()) {
            if (onUnavailable != null) {
                onUnavailable.run();
            }
            return;
        }
        try {
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (!plugin.isEnabled()) {
                                    if (onUnavailable != null) {
                                        onUnavailable.run();
                                    }
                                    return;
                                }
                                task.run();
                            });
        } catch (IllegalPluginAccessException ex) {
            if (onUnavailable != null) {
                onUnavailable.run();
            }
        }
    }
}
