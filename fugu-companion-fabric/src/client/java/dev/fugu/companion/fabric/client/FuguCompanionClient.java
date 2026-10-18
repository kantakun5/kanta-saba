package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.media.ClipboardImageReader;
import dev.fugu.companion.client.media.MediaSessionParse;
import dev.fugu.companion.client.media.MediaUploadClient;
import dev.fugu.companion.fabric.media.ImageFileCheck;
import dev.fugu.companion.fabric.media.ImageFolderList;
import dev.fugu.companion.fabric.media.UploadMessages;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * I-005 upload (clipboard U, file J) and click-to-load preview, plus job skill slots
 * ({@code /js1}, {@code /js2}; defaults R / G).
 * Keys are rebindable in Controls.
 */
public final class FuguCompanionClient implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final AtomicReference<MediaSessionParse.Session> SESSION = new AtomicReference<>();
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);

    private KeyMapping uploadKey;
    private KeyMapping pickFileKey;
    private KeyMapping jobSkill1Key;
    private KeyMapping jobSkill2Key;
    private KeyMapping fovEffectKey;
    private KeyMapping reduceMotionKey;
    private String gatewayUrl = "http://127.0.0.1:8787";
    private boolean autoComplete = true;
    private boolean autoDiscord = true;
    private boolean configLoaded;

    @Override
    public void onInitializeClient() {
        ClipboardImageReader.ensureAwtClipboardAllowed();

        CompanionNetworking.register();
        MediaPreviewNetworking.register();
        InlineThumbs.register();
        InlineThumbs.reload(Minecraft.getInstance());
        MoneyHudOverlay.register();
        InventoryEnchantOverlay.register();
        SlotOddsHudOverlay.register();
        ClientPlayConnectionEvents.JOIN.register(
                (handler, sender, client) ->
                        client.execute(
                                () -> {
                                    CompanionNetworking.onPlayJoin();
                                    ClientUpdateProbe.onJoin(client);
                                    InlineThumbs.reload(client);
                                    InlineThumbs.rescan(client);
                                }));
        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) ->
                        client.execute(
                                () -> {
                                    ClientUpdateProbe.onDisconnect();
                                    CompanionHudState.get().reset();
                                    FovEffect.clear();
                                    InlineThumbs.clear(client);
                                }));
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> FovEffect.clear());

        uploadKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.upload",
                                InputConstants.Type.KEYSYM,
                                GLFW.GLFW_KEY_U,
                                KeyMapping.Category.MISC));
        pickFileKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.pick_file",
                                InputConstants.Type.KEYSYM,
                                GLFW.GLFW_KEY_J,
                                KeyMapping.Category.MISC));
        jobSkill1Key =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jobskill1",
                                InputConstants.Type.KEYSYM,
                                GLFW.GLFW_KEY_R,
                                KeyMapping.Category.MISC));
        jobSkill2Key =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jobskill2",
                                InputConstants.Type.KEYSYM,
                                GLFW.GLFW_KEY_G,
                                KeyMapping.Category.MISC));
        fovEffectKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.fov_effect",
                                InputConstants.Type.KEYSYM,
                                InputConstants.UNKNOWN.getValue(),
                                KeyMapping.Category.MISC));
        reduceMotionKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.reduce_motion",
                                InputConstants.Type.KEYSYM,
                                InputConstants.UNKNOWN.getValue(),
                                KeyMapping.Category.MISC));

        ClientTickEvents.END_CLIENT_TICK.register(
                client -> {
                    FovClientSettings.ensureLoaded(
                            client.gameDirectory == null ? null : client.gameDirectory.toPath());
                    InlineThumbs.ensure(client);
                    InlineThumbs.tick(client);
                    CompanionNetworking.clientTick();
                    while (uploadKey.consumeClick()) {
                        try {
                            ensureConfig(client);
                            onUploadKey(client);
                        } catch (Throwable t) {
                            LOG.warn("upload key failed", t);
                            if (client.player != null) {
                                client.player.sendSystemMessage(
                                        Component.literal(
                                                "[fugu] upload error: "
                                                        + (t.getMessage() == null
                                                                ? t.getClass().getSimpleName()
                                                                : t.getMessage())));
                            }
                        }
                    }
                    while (pickFileKey.consumeClick()) {
                        try {
                            ensureConfig(client);
                            onPickFile(client);
                        } catch (Throwable t) {
                            Throwable cause = t.getCause();
                            LOG.warn(
                                    "file pick failed: {} cause={}",
                                    t.getClass().getSimpleName(),
                                    cause == null ? "-" : cause.getClass().getSimpleName());
                            tell(client, "ファイル選択に失敗しました");
                        }
                    }
                    while (jobSkill1Key.consumeClick()) {
                        runCommand(client, "js1");
                    }
                    while (jobSkill2Key.consumeClick()) {
                        runCommand(client, "js2");
                    }
                    while (fovEffectKey.consumeClick()) {
                        FovClientSettings.toggleFovEffect();
                        tell(client, FovClientSettings.fovEffect() ? "FOV演出: オン" : "FOV演出: オフ");
                    }
                    while (reduceMotionKey.consumeClick()) {
                        FovClientSettings.toggleReduceMotion();
                        tell(
                                client,
                                FovClientSettings.reduceMotion() ? "動きを減らす: オン" : "動きを減らす: オフ");
                    }
                });
        LOG.info(
                "Fugu Companion keys: upload=U, file=J, jobskill1=R (/js1), jobskill2=G (/js2); FOV effect on; money HUD enabled");
    }

    private void ensureConfig(Minecraft client) {
        if (configLoaded || client.gameDirectory == null) {
            return;
        }
        configLoaded = true;
        try {
            Path cfgDir = client.gameDirectory.toPath().resolve("config").resolve("fugu-companion");
            Files.createDirectories(cfgDir);
            Path cfg = cfgDir.resolve("media.properties");
            if (!Files.isRegularFile(cfg)) {
                Files.writeString(
                        cfg,
                        """
                        gateway=http://127.0.0.1:8787
                        autoComplete=true
                        autoDiscord=true
                        # imageFolders は ; 区切り。空ならピクチャ、ダウンロード、デスクトップ、スクリーンショット
                        imageFolders=
                        # inlineThumbnails=false でチャットの小さい画像を出さない
                        inlineThumbnails=true
                        # inlineThumbHeightLines はサムネの高さ（チャットの行数、2〜10、既定 4）
                        inlineThumbHeightLines=4
                        """,
                        StandardCharsets.UTF_8);
            }
            Properties p = new Properties();
            try (var in = Files.newInputStream(cfg)) {
                p.load(in);
            }
            gatewayUrl = p.getProperty("gateway", gatewayUrl).trim();
            autoComplete = Boolean.parseBoolean(p.getProperty("autoComplete", "true"));
            autoDiscord = Boolean.parseBoolean(p.getProperty("autoDiscord", "true"));
            LOG.info(
                    "media config gateway={} autoComplete={} autoDiscord={}",
                    gatewayUrl,
                    autoComplete,
                    autoDiscord);
        } catch (Exception ex) {
            LOG.warn("config load failed: {}", ex.toString());
        }
    }

    private void onUploadKey(Minecraft client) {
        if (client.player == null) {
            return;
        }
        ClipboardImageReader.Result clip = ClipboardImageReader.readPng();
        if (clip.ok()) {
            oneShotUpload(client, clip.pngBytes());
            return;
        }
        Optional<String> text = ClipboardImageReader.readText();
        if (text.isPresent()) {
            var parsed = MediaSessionParse.parse(text.get());
            if (parsed.isPresent()) {
                SESSION.set(parsed.get());
                gatewayUrl = parsed.get().gatewayUrl();
                tell(client, "session cached gateway=" + gatewayUrl);
                return;
            }
        }
        tell(client, "clipboard に画像がありません（スクショをコピーして U、ファイルは J）");
    }

    private void onPickFile(Minecraft client) {
        if (client.player == null) {
            return;
        }
        if (client.gui.screen() instanceof ImagePickScreen) {
            tell(client, UploadMessages.STILL_PICKING);
            return;
        }
        if (BUSY.get()) {
            tell(client, UploadMessages.UPLOADING);
            return;
        }
        client.mouseHandler.releaseMouse();
        LOG.info("image picker opening");
        tell(client, UploadMessages.CHOOSE);
        Path gameDir = client.gameDirectory == null ? Path.of(".") : client.gameDirectory.toPath();
        // setScreen only. setScreenAndShow calls renderFrame from this tick; if that render
        // throws, the window surface stays acquired and later frames are never presented.
        client.gui.setScreen(
                new ImagePickScreen(
                        gameDir,
                        path -> uploadFile(client, path),
                        () -> tell(client, "ファイル選択をキャンセルしました"),
                        message -> tell(client, message)));
    }

    private void uploadFile(Minecraft client, Path path) {
        if (client.player == null) {
            return;
        }
        if (!BUSY.compareAndSet(false, true)) {
            tell(client, UploadMessages.UPLOADING);
            return;
        }
        String subject = client.player.getUUID().toString();
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                if (path == null || !Files.isRegularFile(path)) {
                                    client.execute(() -> tell(client, "ファイルを読めません"));
                                    return;
                                }
                                long size = Files.size(path);
                                if (ImageFolderList.sizeProblem(size) != null) {
                                    client.execute(() -> tell(client, ImageFolderList.TOO_LARGE));
                                    return;
                                }
                                byte[] body = Files.readAllBytes(path);
                                String name =
                                        path.getFileName() == null ? "" : path.getFileName().toString();
                                ImageFileCheck.Result checked = ImageFileCheck.check(body, name);
                                if (!checked.ok()) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            "png / jpg / gif / webp だけ送れます（"
                                                                    + checked.code()
                                                                    + "）"));
                                    return;
                                }
                                uploadNow(client, body, checked.mime(), subject);
                            } catch (Exception ex) {
                                client.execute(() -> tell(client, "ファイルを読めません"));
                            } finally {
                                BUSY.set(false);
                            }
                        },
                        "fugu-media-file");
        thread.setDaemon(true);
        thread.start();
    }

    private void oneShotUpload(Minecraft client, byte[] png) {
        if (client.player == null) {
            return;
        }
        if (!BUSY.compareAndSet(false, true)) {
            tell(client, UploadMessages.UPLOADING);
            return;
        }
        String subject = client.player.getUUID().toString();
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                uploadNow(client, png, "image/png", subject);
                            } finally {
                                BUSY.set(false);
                            }
                        },
                        "fugu-media-oneshot");
        thread.setDaemon(true);
        thread.start();
    }

    private void uploadNow(Minecraft client, byte[] body, String mime, String subject) {
        String gw = resolveGateway();
        client.execute(() -> tell(client, "一撃 upload… (" + body.length + " bytes)"));
        try {
            MediaUploadClient api = new MediaUploadClient(gw, 3000, 20000);
            Optional<String> minted = api.issueToken(subject);
            String token = minted.orElse(null);
            if (token == null) {
                MediaSessionParse.Session cached = SESSION.get();
                if (cached != null) {
                    token = cached.token();
                }
            } else {
                SESSION.set(new MediaSessionParse.Session(api.baseUrl(), token, subject));
            }
            if (token == null || token.isBlank()) {
                client.execute(() -> tell(client, "token 発行失敗（Gateway 起動？）"));
                return;
            }
            MediaUploadClient.UploadResult r = api.uploadBytes(token, body, mime);
            client.execute(
                    () -> {
                        if (!r.ok()) {
                            tell(client, UploadMessages.rejected(r.code()));
                            return;
                        }
                        String id = r.assetId();
                        tell(client, "UPLOAD_OK assetId=" + id);
                        if (autoComplete) {
                            runCommand(client, "media complete " + id);
                        }
                        if (autoDiscord) {
                            runCommand(client, "media discord " + id);
                        }
                        if (!autoComplete && !autoDiscord) {
                            tell(client, "→ /media complete " + id);
                        }
                    });
        } catch (Exception ex) {
            String message = UploadMessages.ioFailure(ex);
            client.execute(() -> tell(client, message));
        }
    }

    private String resolveGateway() {
        MediaSessionParse.Session cached = SESSION.get();
        if (cached != null && cached.gatewayUrl() != null && !cached.gatewayUrl().isBlank()) {
            return cached.gatewayUrl();
        }
        return gatewayUrl;
    }

    private static void runCommand(Minecraft client, String commandWithoutSlash) {
        if (client.getConnection() == null) {
            return;
        }
        client.getConnection().sendCommand(commandWithoutSlash);
    }

    private static void tell(Minecraft client, String msg) {
        if (client.player != null) {
            client.player.sendSystemMessage(Component.literal("[fugu] " + msg));
        }
    }
}
