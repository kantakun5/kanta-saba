package dev.fugu.cooking.pack;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.cooking.core.CookingConfig;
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
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Self-hosts {@code FuguCooking3D.zip} via embedded HTTP and pushes it as a non-mandatory
 * ({@code required=false}) resource pack. Resolves ports {@code 1123->8171}, {@code 1124->8271},
 * {@code 1125->8371}, default {@code 8171}, with automatic ephemeral port {@code 0} fallback.
 */
public final class CookingResourcePackService implements AutoCloseable {
    public static final String DEFAULT_ZIP_NAME = "FuguCooking3D.zip";
    public static final UUID PACK_ID =
            UUID.nameUUIDFromBytes("fugu-cooking-pack-v1".getBytes(StandardCharsets.UTF_8));

    private final JavaPlugin plugin;
    private final Logger logger;
    private CookingConfig config;
    private Path serverRoot;
    private int serverPort;
    private HttpServer httpServer;
    private volatile byte[] packBytes = new byte[0];
    private volatile byte[] packSha1 = new byte[0];
    private volatile String downloadUrl = "";
    private volatile String prompt = "Fugu グルメ料理 3D";
    private volatile boolean required;
    private volatile boolean enabled;
    private volatile String httpPath = "/" + DEFAULT_ZIP_NAME;
    private volatile int boundPort;

    public CookingResourcePackService(JavaPlugin plugin, CookingConfig config) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.logger = plugin.getLogger();
        this.config = config == null ? CookingConfig.defaults() : config;
        this.serverRoot = Path.of(".").toAbsolutePath().normalize();
        this.serverPort = Bukkit.getServer() != null ? Bukkit.getPort() : 0;
    }

    /** Pure-Java constructor for unit testing without a Bukkit Server instance. */
    public CookingResourcePackService(
            CookingConfig config, Path serverRoot, int serverPort, Logger logger) {
        this.plugin = null;
        this.logger = logger == null ? Logger.getLogger(CookingResourcePackService.class.getName()) : logger;
        this.config = config == null ? CookingConfig.defaults() : config;
        this.serverRoot = serverRoot == null
                ? Path.of(".").toAbsolutePath().normalize()
                : serverRoot.toAbsolutePath().normalize();
        this.serverPort = serverPort;
    }

    public void start() {
        stop();
        if (!config.resourcePackEnabled()) {
            enabled = false;
            logger.info("cooking resource pack hosting disabled");
            return;
        }

        Path packFile = resolvePackFile(serverRoot, config.resourcePackFile());
        if (!Files.isRegularFile(packFile)) {
            logger.warning("cooking resource pack missing at " + packFile);
            enabled = false;
            return;
        }

        try {
            packBytes = Files.readAllBytes(packFile);
            packSha1 = sha1(packBytes);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "failed to read cooking resource pack", ex);
            enabled = false;
            return;
        }

        httpPath = normalizeHttpPath(config.resourcePackHttpPath());
        prompt = config.resourcePackPrompt();
        required = config.resourcePackRequired();

        int targetPort = resolvePort(config.resourcePackPort(), serverPort);
        boolean allowEphemeralFallback = config.resourcePackPort() <= 0;
        try {
            httpServer = createAndBindServer(targetPort, allowEphemeralFallback);
            boundPort = httpServer.getAddress().getPort();
            httpServer.createContext(httpPath, this::servePack);
            httpServer.setExecutor(null);
            httpServer.start();
            enabled = true;
            String publicBase = config.resourcePackPublicBaseUrl();
            if (publicBase.isEmpty()) {
                publicBase = "http://" + guessLanHost() + ":" + boundPort;
            }
            downloadUrl = joinUrl(publicBase, httpPath);
            logger.info("cooking resource pack hosted on port " + boundPort
                    + " url=" + downloadUrl + " sha1=" + toHex(packSha1));
        } catch (IOException ex) {
            logger.log(Level.WARNING, "failed to start cooking resource pack HTTP server", ex);
            enabled = false;
            boundPort = 0;
            return;
        }

        if (plugin != null && plugin.isEnabled() && config.resourcePackSendOnEnable() && Bukkit.getServer() != null) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (!plugin.isEnabled()) {
                    return;
                }
                for (Player player : Bukkit.getOnlinePlayers()) {
                    sendTo(player);
                }
            }, 20L);
        }
    }

    private static HttpServer createAndBindServer(int targetPort, boolean allowEphemeralFallback)
            throws IOException {
        try {
            return HttpServer.create(new InetSocketAddress(targetPort), 0);
        } catch (IOException ex) {
            if (!allowEphemeralFallback) {
                throw ex;
            }
            return HttpServer.create(new InetSocketAddress(0), 0);
        }
    }

    public void stop() {
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
        }
        boundPort = 0;
        enabled = false;
    }

    @Override
    public void close() {
        stop();
    }

    public boolean enabled() {
        return enabled;
    }

    public int boundPort() {
        return boundPort;
    }

    public String downloadUrl() {
        return downloadUrl;
    }

    public String sha1Hex() {
        return toHex(packSha1);
    }

    public byte[] sha1Bytes() {
        return packSha1.clone();
    }

    public void sendTo(Player player) {
        if (!enabled || player == null || downloadUrl.isBlank() || packSha1.length == 0) {
            return;
        }
        player.addResourcePack(PACK_ID, downloadUrl, packSha1, prompt, required);
    }

    /** Resolves port: explicit positive port wins; otherwise maps 1123->8171, 1124->8271, 1125->8371, default->8171. */
    public static int resolvePort(int configuredPort, int serverPort) {
        if (configuredPort > 0) {
            return configuredPort;
        }
        return switch (serverPort) {
            case 1123 -> 8171;
            case 1124 -> 8271;
            case 1125 -> 8371;
            default -> 8171;
        };
    }

    private void servePack(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "application/zip");
        exchange.sendResponseHeaders(200, packBytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(packBytes);
        }
    }

    static Path resolvePackFile(Path root, String configuredPath) {
        Path raw = Path.of(Objects.requireNonNullElse(configuredPath, DEFAULT_ZIP_NAME));
        if (raw.isAbsolute()) {
            return raw.normalize();
        }
        return root.resolve(raw).normalize();
    }

    static String normalizeHttpPath(String path) {
        String trimmed = Objects.requireNonNullElse(path, "/" + DEFAULT_ZIP_NAME).trim();
        if (trimmed.isEmpty()) {
            return "/" + DEFAULT_ZIP_NAME;
        }
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    static String joinUrl(String base, String path) {
        String b = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return b + normalizeHttpPath(path);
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
        }
        for (String candidate : candidates) {
            if (candidate.startsWith("192.168.") || candidate.startsWith("10.")) {
                return candidate;
            }
        }
        if (!candidates.isEmpty()) {
            return candidates.get(0);
        }
        return "127.0.0.1";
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
