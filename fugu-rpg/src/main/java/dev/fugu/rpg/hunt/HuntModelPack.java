package dev.fugu.rpg.hunt;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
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
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Serves BetterModel's generated zip so hunt bosses are visible next to the gacha ticket pack. */
public final class HuntModelPack implements Listener {
    static final UUID PACK_ID = UUID.nameUUIDFromBytes("fugu-hunt-boss-pack-v2".getBytes(StandardCharsets.UTF_8));

    private final JavaPlugin plugin;
    private Path zipFile;
    private HttpServer http;
    private byte[] zip = new byte[0];
    private byte[] sha1 = new byte[0];
    private String url = "";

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
        if (base == null || base.isBlank()) {
            base = "http://" + lanHost() + ":" + port;
        }
        url = base.replaceAll("/$", "") + "/nikillum.zip";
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
        reloadZip();
        scheduleSend(40L);
        scheduleSend(80L);
        scheduleSend(200L);
    }

    public void stop() {
        if (http != null) {
            http.stop(0);
            http = null;
        }
        url = "";
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            reloadZip();
                            send(event.getPlayer());
                        },
                        40L);
    }

    public void send(Player player) {
        if (player == null || url.isBlank() || sha1.length == 0) {
            return;
        }
        player.addResourcePack(PACK_ID, url, sha1, "ハントボス", false);
    }

    private void scheduleSend(long delay) {
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            reloadZip();
                            for (Player player : Bukkit.getOnlinePlayers()) {
                                send(player);
                            }
                        },
                        delay);
    }

    private boolean reloadZip() {
        if (zipFile == null || !Files.isRegularFile(zipFile)) {
            plugin.getLogger().warning("BetterModel pack missing at " + zipFile);
            return false;
        }
        try {
            byte[] next = Files.readAllBytes(zipFile);
            byte[] nextSha = MessageDigest.getInstance("SHA-1").digest(next);
            if (zip.length == next.length && Arrays.equals(sha1, nextSha)) {
                return true;
            }
            zip = next;
            sha1 = nextSha;
            plugin.getLogger().info("hunt pack bytes=" + zip.length);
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
