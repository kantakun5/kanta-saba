package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.media.ClipboardImageReader;
import dev.fugu.companion.client.media.MediaGatewaySetting;
import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.client.media.MediaSessionParse;
import dev.fugu.companion.client.media.MediaUploadClient;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.media.ImageCompress;
import dev.fugu.companion.fabric.media.ImageFileCheck;
import dev.fugu.companion.fabric.media.ImageFolderList;
import dev.fugu.companion.fabric.media.MediaClientConfig;
import dev.fugu.companion.fabric.media.UploadMessages;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * I-005 upload (clipboard U, file J) and click-to-load preview, plus job skill slots
 * ({@code /js1}, {@code /js2}; defaults R / G).
 * Keys are rebindable in Controls.
 */
public final class FuguCompanionClient implements ClientModInitializer {
    public static final KeyMapping.Category FUGU_CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("fugu-companion", "companion"));
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final AtomicReference<MediaSessionParse.Session> SESSION = new AtomicReference<>();
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static volatile FuguCompanionClient instance;

    private KeyMapping uploadKey;
    private KeyMapping pickFileKey;
    private KeyMapping jobSkill1Key;
    private KeyMapping jobSkill2Key;
    private KeyMapping fovEffectKey;
    private KeyMapping reduceMotionKey;
    private String fileGatewayUrl = MediaGatewaySetting.DEFAULT_GATEWAY;
    private boolean autoComplete = true;
    private volatile boolean autoDiscord = false;
    private boolean configLoaded;
    private volatile Path configFile;

    @Override
    public void onInitializeClient() {
        instance = this;
        ClipboardImageReader.ensureAwtClipboardAllowed();

        CompanionNetworking.register();
        MediaPreviewNetworking.register();
        MediaConfigNetworking.register();
        InlineThumbs.register();
        InlineThumbs.reload(Minecraft.getInstance());
        MoneyHudOverlay.register();
        InventoryEnchantOverlay.register();
        SlotOddsHudOverlay.register();
        JukeboxClientMod.init();
        HubClientMod.init();
        ClientPlayConnectionEvents.JOIN.register(
                (handler, sender, client) ->
                        client.execute(
                                () -> {
                                    ensureConfig(client);
                                    MediaGatewayState.localGateway(fileGatewayUrl);
                                    String address =
                                            client.getCurrentServer() == null
                                                    ? null
                                                    : client.getCurrentServer().ip;
                                    MediaGatewayState.localServer(
                                            MediaGatewaySetting.isLoopbackAddress(address));
                                    LOG.info(
                                            "media routing localServer={} localGateway={}",
                                            MediaGatewayState.localServer(),
                                            MediaGatewayState.localGateway());
                                    CompanionNetworking.onPlayJoin();
                                    JukeboxClientMod.onPlayJoin(client);
                                    HubClientMod.onPlayJoin(client);
                                    ClientUpdateProbe.onJoin(client);
                                    InlineThumbs.reload(client);
                                    InlineThumbs.rescan(client);
                                }));
        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) ->
                        client.execute(
                                () -> {
                                    MediaGatewayState.clear();
                                    ClientUpdateProbe.onDisconnect();
                                    CompanionHudState.get().reset();
                                    FovEffect.clear();
                                    InlineThumbs.clear(client);
                                    JukeboxClientMod.onDisconnect(client);
                                    HubClientMod.onDisconnect(client);
                                }));
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register(
                (client, level) -> {
                    FovEffect.clear();
                    JukeboxClientMod.onLevelChange(client);
                    HubClientMod.onLevelChange(client);
                });

        uploadKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.upload",
                                InputConstants.Type.KEYSYM,
                                GLFW.GLFW_KEY_U,
                                FUGU_CATEGORY));
        pickFileKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.pick_file",
                                InputConstants.Type.KEYSYM,
                                GLFW.GLFW_KEY_J,
                                FUGU_CATEGORY));
        jobSkill1Key =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jobskill1",
                                InputConstants.Type.KEYSYM,
                                GLFW.GLFW_KEY_R,
                                FUGU_CATEGORY));
        jobSkill2Key =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.jobskill2",
                                InputConstants.Type.KEYSYM,
                                GLFW.GLFW_KEY_G,
                                FUGU_CATEGORY));
        fovEffectKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.fov_effect",
                                InputConstants.Type.KEYSYM,
                                GLFW.GLFW_KEY_F8,
                                FUGU_CATEGORY));
        reduceMotionKey =
                KeyMappingHelper.registerKeyMapping(
                        new KeyMapping(
                                "key.fugu-companion.reduce_motion",
                                InputConstants.Type.KEYSYM,
                                GLFW.GLFW_KEY_F9,
                                FUGU_CATEGORY));

        ClientTickEvents.END_CLIENT_TICK.register(
                client -> {
                    FovClientSettings.ensureLoaded(
                            client.gameDirectory == null ? null : client.gameDirectory.toPath());
                    InlineThumbs.ensure(client);
                    InlineThumbs.tick(client);
                    CompanionNetworking.clientTick();
                    JukeboxClientMod.onClientTick(client);
                    HubClientMod.onClientTick(client);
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

    public boolean isAutoDiscord() {
        return autoDiscord;
    }

    public void setAutoDiscord(boolean enabled) {
        this.autoDiscord = enabled;
        Path cfg = this.configFile;
        if (cfg == null) {
            Minecraft client = Minecraft.getInstance();
            if (client != null && client.gameDirectory != null) {
                cfg = MediaClientConfig.configFile(client.gameDirectory.toPath());
                this.configFile = cfg;
            }
        }
        if (cfg != null) {
            try {
                MediaClientConfig.saveAutoDiscord(cfg, enabled);
            } catch (Exception ex) {
                LOG.warn("autoDiscord save failed: {}", ex.toString());
            }
        }
    }

    public static boolean autoDiscordSetting() {
        FuguCompanionClient inst = instance;
        return inst != null && inst.isAutoDiscord();
    }

    public static void saveAutoDiscordSetting(boolean enabled) {
        FuguCompanionClient inst = instance;
        if (inst != null) {
            inst.setAutoDiscord(enabled);
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.gameDirectory != null) {
            try {
                MediaClientConfig.saveAutoDiscord(
                        MediaClientConfig.configFile(client.gameDirectory.toPath()), enabled);
            } catch (Exception ex) {
                LOG.warn("autoDiscord save failed: {}", ex.toString());
            }
        }
    }

    private void ensureConfig(Minecraft client) {
        if (configLoaded || client.gameDirectory == null) {
            return;
        }
        configLoaded = true;
        try {
            Path cfg = MediaClientConfig.configFile(client.gameDirectory.toPath());
            this.configFile = cfg;
            MediaClientConfig.Settings settings = MediaClientConfig.loadOrCreate(cfg);
            fileGatewayUrl = settings.gatewayUrl();
            MediaGatewayState.localGateway(fileGatewayUrl);
            autoComplete = settings.autoComplete();
            autoDiscord = settings.autoDiscord();
            LOG.info(
                    "media config gateway={} autoComplete={} autoDiscord={}",
                    fileGatewayUrl,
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
                tell(client, "session cached gateway=" + parsed.get().gatewayUrl());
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
                                String inputProblem = ImageFolderList.inputSizeProblem(size);
                                if (inputProblem != null) {
                                    client.execute(() -> tell(client, inputProblem));
                                    return;
                                }
                                if (size > ImageFileCheck.MAX_BYTES) {
                                    client.execute(() -> tell(client, UploadMessages.COMPRESSING));
                                }
                                byte[] raw = Files.readAllBytes(path);
                                String name =
                                        path.getFileName() == null ? "" : path.getFileName().toString();
                                ImageCompress.Result compressed = ImageCompress.compress(raw, name);
                                if (!compressed.ok()) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressionFailure(
                                                                    compressed.code())));
                                    return;
                                }
                                ImageFileCheck.Result checked =
                                        ImageFileCheck.checkFormat(compressed.bytes());
                                if (!checked.ok()
                                        || !checked.mime().equals(compressed.mime())
                                        || compressed.outputBytes() > ImageFileCheck.MAX_BYTES) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressionFailure(
                                                                    checked.ok()
                                                                            ? "STILL_TOO_LARGE"
                                                                            : checked.code())));
                                    return;
                                }
                                if (compressed.changed()) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressed(
                                                                    compressed.originalBytes(),
                                                                    compressed.outputBytes(),
                                                                    compressed.note())));
                                }
                                uploadNow(client, compressed.bytes(), compressed.mime(), subject);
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
                                if (png.length > ImageFileCheck.MAX_BYTES) {
                                    client.execute(() -> tell(client, UploadMessages.COMPRESSING));
                                }
                                ImageCompress.Result compressed =
                                        ImageCompress.compress(png, "clipboard.png");
                                if (!compressed.ok()) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressionFailure(
                                                                    compressed.code())));
                                    return;
                                }
                                ImageFileCheck.Result checked =
                                        ImageFileCheck.checkFormat(compressed.bytes());
                                if (!checked.ok()
                                        || !checked.mime().equals(compressed.mime())
                                        || compressed.outputBytes() > ImageFileCheck.MAX_BYTES) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressionFailure(
                                                                    checked.ok()
                                                                            ? "STILL_TOO_LARGE"
                                                                            : checked.code())));
                                    return;
                                }
                                if (compressed.changed()) {
                                    client.execute(
                                            () ->
                                                    tell(
                                                            client,
                                                            UploadMessages.compressed(
                                                                    compressed.originalBytes(),
                                                                    compressed.outputBytes(),
                                                                    compressed.note())));
                                }
                                uploadNow(client, compressed.bytes(), compressed.mime(), subject);
                            } finally {
                                BUSY.set(false);
                            }
                        },
                        "fugu-media-oneshot");
        thread.setDaemon(true);
        thread.start();
    }

    private void uploadNow(Minecraft client, byte[] body, String mime, String subject) {
        MediaSessionParse.Session cached = SESSION.get();
        List<String> gateways =
                MediaGatewaySetting.uploadOrder(
                        MediaGatewayState.serverGateway(),
                        cached == null ? null : cached.gatewayUrl(),
                        fileGatewayUrl,
                        MediaGatewayState.localServer());
        LOG.info(
                "media upload gateway={} candidates={} localServer={}",
                gateways.get(0),
                gateways.size(),
                MediaGatewayState.localServer());
        client.execute(() -> tell(client, "一撃 upload… (" + body.length + " bytes)"));
        Exception last = null;
        for (int i = 0; i < gateways.size(); i++) {
            String gateway = gateways.get(i);
            try {
                if (uploadVia(client, gateway, body, mime, subject)) {
                    return;
                }
            } catch (Exception ex) {
                last = ex;
                LOG.warn(
                        "media upload failed gateway={} error={}",
                        gateway,
                        ex.getClass().getSimpleName());
            }
            if (i + 1 < gateways.size()) {
                LOG.info("media upload fallback next={}", gateways.get(i + 1));
                client.execute(() -> tell(client, "送り先を切り替えます…"));
            }
        }
        String message = last == null ? "token 発行失敗（Gateway 起動？）" : UploadMessages.ioFailure(last);
        client.execute(() -> tell(client, message));
    }

    /** Returns false when a token could not be minted, so the caller can try the next gateway. */
    private boolean uploadVia(
            Minecraft client, String gateway, byte[] body, String mime, String subject)
            throws Exception {
        MediaUploadClient api = new MediaUploadClient(gateway, 3000, 20000);
        String grant =
                sameGateway(api.baseUrl(), MediaGatewayState.serverGateway())
                                || (MediaGatewayState.localServer()
                                        && sameGateway(
                                                api.baseUrl(), MediaGatewayState.localGateway()))
                        ? MediaGatewayState.serverGrant()
                        : "";
        Optional<String> minted = api.issueToken(subject, grant);
        String token = minted.orElse(null);
        if (token == null) {
            MediaSessionParse.Session cached = SESSION.get();
            if (cached != null && sameGateway(api.baseUrl(), cached.gatewayUrl())) {
                token = cached.token();
            }
        } else {
            SESSION.set(new MediaSessionParse.Session(api.baseUrl(), token, subject));
        }
        if (token == null || token.isBlank()) {
            LOG.info("media token unavailable gateway={}", gateway);
            return false;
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
        return true;
    }

    private static boolean sameGateway(String first, String second) {
        if (first == null || second == null) {
            return false;
        }
        return stripTrailingSlash(first).equals(stripTrailingSlash(second));
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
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
