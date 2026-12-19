package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.update.ClientChannel;
import dev.fugu.companion.client.update.SelfUpdatePlan;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Checks knt5.com on join. When a valid self-update plan exists it hands off to
 * {@link ClientUpdateManager}; otherwise it keeps the legacy installer-version
 * notice with a page link.
 */
public final class ClientUpdateProbe {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final AtomicLong GENERATION = new AtomicLong(0);
    private static final int CONNECT_MS = 2500;
    private static final int READ_MS = 4000;

    private ClientUpdateProbe() {}

    public static void onJoin(Minecraft client) {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        long generation = GENERATION.incrementAndGet();
        try {
            ClientUpdateManager.writeSessionLock(client);
            String modVersion = resolveModVersion();
            SelfUpdateContext context = resolveSelfUpdateContext(client);
            Thread t =
                    new Thread(
                            () -> run(client, generation, modVersion, context),
                            "fugu-client-update");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            LOG.debug("client update join skipped: {}", t.getClass().getSimpleName());
            if (generation == GENERATION.get()) {
                STARTED.set(false);
            }
        }
    }

    public static void onDisconnect() {
        GENERATION.incrementAndGet();
        STARTED.set(false);
        ClientUpdateManager.onDisconnect();
    }

    public static void tick(Minecraft client) {
        ClientUpdateManager.tick(client);
    }

    public static boolean handleClickCommand(Minecraft client, String command) {
        try {
            return ClientUpdateManager.handleClickCommand(client, command);
        } catch (Throwable t) {
            // Recognized update commands must never reach the server.
            return isUpdateClickCommand(command);
        }
    }

    public static boolean isUpdateClickCommand(String command) {
        try {
            return ClientUpdateMessages.parseClickCommand(command)
                    != ClientUpdateMessages.ClickAction.NONE;
        } catch (Throwable t) {
            return false;
        }
    }

    private record SelfUpdateContext(Path modJar, boolean eligible) {}

    private static String resolveModVersion() {
        try {
            return FabricLoader.getInstance()
                    .getModContainer("fugu-companion")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .orElse("");
        } catch (Throwable t) {
            return "";
        }
    }

    private static SelfUpdateContext resolveSelfUpdateContext(Minecraft client) {
        try {
            FabricLoader loader = FabricLoader.getInstance();
            if (loader.isDevelopmentEnvironment()) {
                return new SelfUpdateContext(null, false);
            }
            if (!hasUsableSessionUser(client)) {
                return new SelfUpdateContext(null, false);
            }
            Optional<ModContainer> container = loader.getModContainer("fugu-companion");
            if (container.isEmpty()) {
                return new SelfUpdateContext(null, false);
            }
            Path root = resolveModJarPath(container.get());
            if (root == null || !Files.isRegularFile(root)) {
                return new SelfUpdateContext(null, false);
            }
            ModOrigin origin = container.get().getOrigin();
            if (origin != null && origin.getKind() == ModOrigin.Kind.NESTED) {
                return new SelfUpdateContext(null, false);
            }
            String name = root.getFileName() == null ? "" : root.getFileName().toString();
            if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
                return new SelfUpdateContext(null, false);
            }
            return new SelfUpdateContext(root.toAbsolutePath().normalize(), true);
        } catch (Throwable t) {
            LOG.debug("self-update context skipped: {}", t.getClass().getSimpleName());
            return new SelfUpdateContext(null, false);
        }
    }

    /** Checks session presence only; user values are used locally and never stored. */
    private static boolean hasUsableSessionUser(Minecraft client) {
        try {
            if (client == null || client.getUser() == null) {
                return false;
            }
            var user = client.getUser();
            String profileId = user.getProfileId() == null ? null : user.getProfileId().toString();
            return ClientUpdateMessages.isUsableSessionUser(
                    user.getName(), profileId, user.getAccessToken());
        } catch (Throwable t) {
            return false;
        }
    }

    private static Path resolveModJarPath(ModContainer container) {
        try {
            ModOrigin origin = container.getOrigin();
            if (origin != null && !origin.getPaths().isEmpty()) {
                return origin.getPaths().get(0);
            }
        } catch (Throwable ignored) {
            // fall through to root paths
        }
        try {
            if (!container.getRootPaths().isEmpty()) {
                return container.getRootPaths().get(0);
            }
        } catch (Throwable ignored) {
            // no usable path
        }
        return null;
    }

    private static void run(
            Minecraft client, long generation, String modVersion, SelfUpdateContext context) {
        try {
            Path gameDir = client.gameDirectory == null ? null : client.gameDirectory.toPath();
            Properties install = loadInstall(gameDir);
            if ("false".equalsIgnoreCase(install.getProperty("updateCheck", "true"))) {
                return;
            }
            String localInstaller = install.getProperty("installerVersion", "0.0.0").trim();
            String channel =
                    install.getProperty("channelUrl", ClientChannel.DEFAULT_CHANNEL_URL).trim();
            String json = httpGet(channel);
            if (generation != GENERATION.get()) {
                return;
            }
            Optional<ClientChannel.Snapshot> snap = ClientChannel.parse(json);
            if (snap.isEmpty()) {
                return;
            }
            ClientChannel.Snapshot latest = snap.get();
            String page =
                    latest.pageUrl() == null || latest.pageUrl().isBlank()
                            ? ClientChannel.DEFAULT_PAGE_URL
                            : latest.pageUrl();

            if (generation != GENERATION.get()) {
                return;
            }
            Optional<SelfUpdatePlan.Plan> plan = Optional.empty();
            if (context != null && context.eligible()) {
                plan = SelfUpdatePlan.create(latest, modVersion);
            }
            if (plan.isPresent()) {
                boolean handled =
                        ClientUpdateManager.begin(
                                client,
                                plan.get(),
                                page,
                                gameDir,
                                context.modJar(),
                                () -> generation == GENERATION.get());
                if (handled) {
                    return;
                }
                // begin() declined (e.g. dirs unwritable): fall through to legacy notice.
            }

            if (generation != GENERATION.get()) {
                return;
            }
            if (!ClientChannel.isNewer(latest.installerVersion(), localInstaller)) {
                if (!ClientUpdateManager.isActive()) {
                    CompanionHudState.get().setClientUpdateNotice("");
                }
                return;
            }
            String hud =
                    ClientUpdateMessages.legacyNotice(
                            display(localInstaller), latest.installerVersion());
            CompanionHudState.get().setClientUpdateNotice(hud);
            String notes =
                    latest.notes() == null || latest.notes().isBlank() ? "" : "  " + latest.notes();
            boolean pageLinkable = isLinkablePage(page);
            client.execute(
                    () -> {
                        if (generation != GENERATION.get()) {
                            return;
                        }
                        tell(
                                client,
                                Component.literal(
                                                "[fugu] クライアントが古いです（入ってる v"
                                                        + display(localInstaller)
                                                        + " → 最新 v"
                                                        + latest.installerVersion()
                                                        + "）"
                                                        + notes)
                                        .withStyle(ChatFormatting.YELLOW));
                        if (pageLinkable) {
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
                        } else {
                            tell(
                                    client,
                                    Component.literal(
                                            "[fugu] " + page + " から入れ直してください"));
                        }
                    });
        } catch (Throwable ex) {
            LOG.debug("client update check skipped: {}", ex.getClass().getSimpleName());
            if (generation == GENERATION.get()) {
                STARTED.set(false);
            }
        }
    }

    private static boolean isLinkablePage(String page) {
        try {
            URI uri = URI.create(page);
            String scheme = uri.getScheme();
            return scheme != null
                    && (scheme.equalsIgnoreCase("https") || scheme.equalsIgnoreCase("http"))
                    && uri.getHost() != null;
        } catch (Throwable t) {
            return false;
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
            LOG.debug("install.properties read failed: {}", ex.getClass().getSimpleName());
        }
        return p;
    }

    private static String httpGet(String url) throws Exception {
        URI uri = URI.create(url.trim());
        HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
        conn.setConnectTimeout(CONNECT_MS);
        conn.setReadTimeout(READ_MS);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "FuguCompanion");
        conn.setRequestProperty("Accept", "application/json");
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new IllegalStateException("HTTP " + code);
            }
            try (InputStream stream = conn.getInputStream()) {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static void tell(Minecraft client, Component msg) {
        if (client.player != null) {
            client.player.sendSystemMessage(msg);
        }
    }
}
