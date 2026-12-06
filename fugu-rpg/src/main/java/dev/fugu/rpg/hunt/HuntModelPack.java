package dev.fugu.rpg.hunt;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.api.pack.PackEntry;
import dev.fugu.api.pack.PackUrls;
import dev.fugu.api.pack.ResourcePackCoordinator;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/** Serves BetterModel's generated zip so hunt bosses are visible next to the gacha ticket pack. */
public final class HuntModelPack implements Listener {
    static final UUID PACK_ID = UUID.nameUUIDFromBytes("fugu-hunt-boss-pack-v2".getBytes(StandardCharsets.UTF_8));
    /** B-134: stable coordinator key and Japanese labels. */
    static final String PACK_KEY = "hunt_models";

    static final String PACK_LABEL = "ハントボス見た目";
    static final String PACK_PURPOSE = "BetterModel のハントボスモデル";

    private final JavaPlugin plugin;
    private Path zipFile;
    private HttpServer http;
    private byte[] zip = new byte[0];
    private byte[] sha1 = new byte[0];
    private String url = "";
    private String publicUrl = "";
    private String lanUrl = "";
    private boolean coordinatorManaged;

    public HuntModelPack(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        stop();
        if (!plugin.getConfig().getBoolean("hunt.model-pack-enabled", true)) {
            return;
        }
        if (!HuntBetterModel.available()) {
            plugin.getLogger().info("hunt pack skipped: BetterModel is not enabled");
            return;
        }
        zipFile =
                plugin.getDataFolder()
                        .getParentFile()
                        .toPath()
                        .resolve("BetterModel")
                        .resolve("build.zip");
        int port = Math.max(1, plugin.getConfig().getInt("hunt.model-pack-port", 8166));
        String base = plugin.getConfig().getString("hunt.model-pack-url", "");
        lanUrl = "http://" + lanHost() + ":" + port + "/nikillum.zip";
        if (base == null || base.isBlank()) {
            // No public endpoint: LAN only. Outside players must never receive this URL.
            publicUrl = "";
            url = lanUrl;
        } else {
            publicUrl = base.replaceAll("/$", "") + "/nikillum.zip";
            url = publicUrl;
        }
        try {
            http = HttpServer.create(new InetSocketAddress(port), 0);
            http.createContext("/nikillum.zip", this::serve);
            http.setExecutor(null);
            http.start();
            plugin.getLogger().info("hunt pack url=" + url);
        } catch (IOException e) {
            plugin.getLogger().warning("hunt pack HTTP failed: " + e);
            url = "";
            return;
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        // B-134: register once and let FuguCore decide who gets it; no 40/80/200 tick spam.
        reloadZip();
    }

    public void stop() {
        if (http != null) {
            http.stop(0);
            http = null;
        }
        unregisterFromCoordinator();
        url = "";
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (!event.getPlayer().isOnline()) {
                                return;
                            }
                            reloadZip();
                            if (!coordinatorManaged) {
                                // FuguCore may have enabled after FuguRpg.
                                registerWithCoordinator();
                            }
                            if (coordinatorManaged) {
                                // FuguCore's join listener sends every registered pack.
                                return;
                            }
                            send(event.getPlayer());
                        },
                        40L);
    }

    public void send(Player player) {
        if (player == null || !player.isOnline() || sha1.length == 0) {
            return;
        }
        boolean localPlayer = PackUrls.isLocalPlayerAddress(addressOf(player));
        String resolved = deliveryUrl(publicUrl, lanUrl, localPlayer);
        if (resolved.isEmpty()) {
            plugin.getLogger()
                    .warning(
                            "hunt pack skipped for "
                                    + player.getName()
                                    + " (no public URL reachable from outside)");
            return;
        }
        player.addResourcePack(PACK_ID, resolved, sha1, PACK_LABEL, false);
    }

    boolean coordinatorManaged() {
        return coordinatorManaged;
    }

    /** Same LAN-safe rule as the coordinator; empty means "do not send". */
    static String deliveryUrl(String publicUrl, String lanUrl, boolean localPlayer) {
        return PackUrls.resolveDeliveryUrl(publicUrl, lanUrl, localPlayer).orElse("");
    }

    private void registerWithCoordinator() {
        if (sha1.length == 0) {
            return;
        }
        try {
            RegisteredServiceProvider<ResourcePackCoordinator> registration =
                    plugin.getServer()
                            .getServicesManager()
                            .getRegistration(ResourcePackCoordinator.class);
            ResourcePackCoordinator coordinator =
                    registration == null ? null : registration.getProvider();
            if (coordinator == null) {
                coordinatorManaged = false;
                return;
            }
            coordinator.register(
                    new PackEntry(
                            PACK_ID, PACK_KEY, PACK_LABEL, PACK_PURPOSE, publicUrl, lanUrl, sha1, false));
            coordinatorManaged = true;
            plugin.getLogger()
                    .info("hunt pack registered with FuguCore coordinator key=" + PACK_KEY);
        } catch (LinkageError | RuntimeException ex) {
            coordinatorManaged = false;
            plugin.getLogger()
                    .info(
                            "hunt pack stays standalone (coordinator unavailable: "
                                    + ex.getClass().getSimpleName()
                                    + ")");
        }
    }

    private void unregisterFromCoordinator() {
        if (!coordinatorManaged) {
            return;
        }
        coordinatorManaged = false;
        try {
            RegisteredServiceProvider<ResourcePackCoordinator> registration =
                    plugin.getServer()
                            .getServicesManager()
                            .getRegistration(ResourcePackCoordinator.class);
            if (registration != null && registration.getProvider() != null) {
                registration.getProvider().unregister(PACK_KEY);
            }
        } catch (LinkageError | RuntimeException ignored) {
            // Shutdown must never fail because the coordinator is already gone.
        }
    }

    /** Reads the zip and only re-registers (and re-notifies) when the SHA-1 really changed. */
    private boolean reloadZip() {
        if (zipFile == null || !Files.isRegularFile(zipFile)) {
            plugin.getLogger().warning("BetterModel pack missing at " + zipFile);
            return false;
        }
        try {
            byte[] next = Files.readAllBytes(zipFile);
            byte[] nextSha = MessageDigest.getInstance("SHA-1").digest(next);
            zip = next;
            if (Arrays.equals(sha1, nextSha)) {
                return true;
            }
            sha1 = nextSha;
            plugin.getLogger().info("hunt pack bytes=" + zip.length);
            registerWithCoordinator();
            return true;
        } catch (IOException | NoSuchAlgorithmException e) {
            plugin.getLogger().warning("BetterModel pack read failed: " + e);
            return false;
        }
    }

    private void serve(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
            return;
        }
        if (zip.length == 0) {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "application/zip");
        exchange.sendResponseHeaders(200, zip.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(zip);
        }
    }

    private static InetAddress addressOf(Player player) {
        try {
            InetSocketAddress socket = player.getAddress();
            return socket == null ? null : socket.getAddress();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String lanHost() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address v4 && !v4.isLoopbackAddress()) {
                        return v4.getHostAddress();
                    }
                }
            }
        } catch (IOException ignored) {
            // fall through
        }
        return "127.0.0.1";
    }
}
