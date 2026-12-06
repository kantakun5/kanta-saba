package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.update.ClientChannel;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Checks knt5.com for a newer Windows installer / Companion pack. */
final class ClientUpdateProbe {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final int CONNECT_MS = 2500;
    private static final int READ_MS = 4000;

    private ClientUpdateProbe() {}

    static void onJoin(Minecraft client) {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        Thread t =
                new Thread(
                        () -> run(client),
                        "fugu-client-update");
        t.setDaemon(true);
        t.start();
    }

    static void onDisconnect() {
        STARTED.set(false);
    }

    private static void run(Minecraft client) {
        try {
            Path gameDir = client.gameDirectory == null ? null : client.gameDirectory.toPath();
            Properties install = loadInstall(gameDir);
            if ("false".equalsIgnoreCase(install.getProperty("updateCheck", "true"))) {
                return;
            }
            String installerVer = install.getProperty("installerVersion", "").trim();
            String modVer = CompanionNetworking.resolveModVersion();
            String channel =
                    install.getProperty("channelUrl", ClientChannel.DEFAULT_CHANNEL_URL).trim();
            if (channel.isEmpty()) {
                channel = ClientChannel.DEFAULT_CHANNEL_URL;
            }
            String json = httpGet(channel);
            Optional<ClientChannel.Snapshot> snap = ClientChannel.parse(json);
            if (snap.isEmpty()) {
                return;
            }
            Optional<ClientChannel.UpdateInfo> updateOpt =
                    ClientChannel.evaluateUpdate(snap.get(), installerVer, modVer);
            if (updateOpt.isEmpty()) {
                CompanionHudState.get().setClientUpdateNotice("");
                return;
            }
            ClientChannel.UpdateInfo update = updateOpt.get();
            String page = update.pageUrl();
            String hud =
                    "更新あり v"
                            + display(update.localVersion())
                            + " → v"
                            + update.remoteVersion()
                            + "  knt5.com";
            CompanionHudState.get().setClientUpdateNotice(hud);
            String notes = update.notes().isBlank() ? "" : "  " + update.notes();
            client.execute(
                    () -> {
                        tell(
                                client,
                                Component.literal(
                                                "[fugu] クライアントが古いです（入ってる v"
                                                        + display(update.localVersion())
                                                        + " → 最新 v"
                                                        + update.remoteVersion()
                                                        + "）"
                                                        + notes)
                                        .withStyle(ChatFormatting.YELLOW));
                        tell(
                                client,
                                Component.literal("[fugu] " + page + " から入れ直してください")
                                        .withStyle(
                                                Style.EMPTY
                                                        .withColor(ChatFormatting.AQUA)
                                                        .withUnderlined(true)
                                                        .withClickEvent(
                                                                new ClickEvent.OpenUrl(
                                                                        URI.create(page)))));
                    });
        } catch (Exception ex) {
            LOG.debug("client update check skipped: {}", ex.toString());
            STARTED.set(false);
        }
    }

    private static String display(String local) {
        if (local == null || local.isBlank() || "0.0.0".equals(local)) {
            return "未導入";
        }
        return local;
    }

    private static Properties loadInstall(Path gameDir) {
        Properties p = new Properties();
        if (gameDir == null) {
            return p;
        }
        Path file = gameDir.resolve("config").resolve("fugu-companion").resolve("install.properties");
        if (!Files.isRegularFile(file)) {
            return p;
        }
        try (var in = Files.newInputStream(file)) {
            p.load(in);
        } catch (Exception ex) {
            LOG.debug("install.properties read failed: {}", ex.toString());
        }
        return p;
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
        conn.setConnectTimeout(CONNECT_MS);
        conn.setReadTimeout(READ_MS);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "FuguCompanion");
        conn.setRequestProperty("Accept", "application/json");
        int code = conn.getResponseCode();
        InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = stream == null ? "" : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        conn.disconnect();
        if (code != 200) {
            throw new IllegalStateException("HTTP " + code);
        }
        return body;
    }

    private static void tell(Minecraft client, Component msg) {
        if (client.player != null) {
            client.player.sendSystemMessage(msg);
        }
    }
}
