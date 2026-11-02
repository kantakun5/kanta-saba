package dev.fugu.soundboard;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Serves the generated custom-sound pack and pushes it to clients. */
final class ResourcePackHost {
    static final String HTTP_PATH = "/FuguSoundboardPack.zip";

    private final JavaPlugin plugin;
    private final Logger logger;
    private final SoundboardPackSettings settings;
    private HttpServer server;
    private volatile byte[] packBytes = new byte[0];
    private volatile byte[] sha1 = new byte[0];
    private volatile boolean ready;
    private String downloadUrl = "";

    ResourcePackHost(JavaPlugin plugin, SoundboardPackSettings settings) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.settings = settings;
    }

    boolean start(byte[] pack) {
        stop();
        if (!settings.enabled() || pack == null || pack.length == 0) {
            return false;
        }
        packBytes = pack;
        sha1 = sha1(pack);
        mirror(pack);
        String base = settings.publicBaseUrl();
        if (base.isBlank()) {
            base = "http://" + guessLanHost() + ":" + settings.httpPort();
        }
        downloadUrl = base + HTTP_PATH;
        try {
            server = HttpServer.create(new InetSocketAddress(settings.httpPort()), 0);
            server.createContext(HTTP_PATH, this::serve);
            server.setExecutor(null);
            server.start();
            ready = true;
            logger.info(
                    "custom sound pack hosted url="
                            + downloadUrl
                            + " bytes="
                            + pack.length
                            + " sha1="
                            + toHex(sha1));
            return true;
        } catch (IOException ex) {
            logger.log(
                    Level.WARNING,
                    "failed to start custom sound pack HTTP server on port " + settings.httpPort(),
                    ex);
            server = null;
            if (!settings.publicBaseUrl().isBlank()) {
                ready = true;
                logger.info("using public custom sound pack URL: " + downloadUrl);
                return true;
            }
            return false;
        }
    }

    void reload(byte[] pack) {
        if (pack == null || pack.length == 0 || !ready) {
            return;
        }
        packBytes = pack;
        sha1 = sha1(pack);
        mirror(pack);
    }

    void stop() {
        ready = false;
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    boolean running() {
        return ready;
    }

    String downloadUrl() {
        return downloadUrl;
    }

    void sendToAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            sendTo(player);
        }
    }

    void sendTo(Player player) {
        byte[] hash = sha1;
        String url = downloadUrl;
        if (!ready || player == null || url.isBlank() || hash.length == 0) {
            return;
        }
        player.addResourcePack(
                packId(hash), url, hash, settings.prompt(), settings.required());
    }

    /** A new id per content hash makes the client replace an older pack cleanly. */
    static UUID packId(byte[] sha1) {
        return UUID.nameUUIDFromBytes(
                ("fugu-soundboard-pack-" + toHex(sha1)).getBytes(StandardCharsets.UTF_8));
    }

    private void serve(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
            return;
        }
        byte[] body = packBytes;
        exchange.getResponseHeaders().set("Content-Type", "application/zip");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    /** Optional copy for the MediaGateway public /packs/ endpoint. */
    private void mirror(byte[] pack) {
        String configured = settings.gatewayPackPath();
        if (configured == null || configured.isBlank()) {
            return;
        }
        try {
            Path target = Path.of(configured);
            if (!target.isAbsolute()) {
                target = Path.of(".").toAbsolutePath().normalize().resolve(target).normalize();
            }
            Path parent = target.getParent();
            if (parent == null) {
                throw new IOException("no parent directory");
            }
            Files.createDirectories(parent);
            Path tmp = Files.createTempFile(parent, target.getFileName().toString() + ".", ".tmp");
            try {
                Files.write(tmp, pack);
                try {
                    Files.move(
                            tmp,
                            target,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            logger.info("custom sound pack mirrored to " + target);
        } catch (IOException ex) {
            logger.warning(
                    "custom sound pack mirror failed: " + ex.getClass().getSimpleName());
        }
    }

    static String guessLanHost() {
        List<String> candidates = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addresses = iface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address instanceof Inet4Address inet4 && !inet4.isLoopbackAddress()) {
                        candidates.add(inet4.getHostAddress());
                    }
                }
            }
        } catch (IOException ignored) {
            // fall through
        }
        for (String candidate : candidates) {
            if (candidate.startsWith("192.168.") || candidate.startsWith("10.")) {
                return candidate;
            }
        }
        return candidates.isEmpty() ? "127.0.0.1" : candidates.get(0);
    }

    static byte[] sha1(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-1 missing", ex);
        }
    }

    static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        return sb.toString();
    }
}
