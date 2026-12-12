package dev.fugu.lounge.pack;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeConfig.ResourcePackConfig;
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
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import dev.fugu.api.pack.UnifiedResourcePackService;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Self-hosts {@code FuguLounge3D.zip} over HTTP and sends it to players via {@code Player#addResourcePack}.
 */
public final class LoungeResourcePackService {
    public static final String DEFAULT_ZIP_NAME = "FuguLounge3D.zip";
    public static final UUID PACK_ID =
            UUID.nameUUIDFromBytes("fugu-lounge-pack-v1".getBytes(StandardCharsets.UTF_8));

    private final JavaPlugin plugin;
    private final Logger logger;
    private final Supplier<UnifiedResourcePackService> unifiedLoader;
    private HttpServer httpServer;
    private volatile byte[] packBytes = new byte[0];
    private volatile byte[] packSha1 = new byte[0];
    private String downloadUrl = "";
    private String prompt = "Fugu Lounge 3D ビリヤード＆ダーツ";
    private boolean required;
    private boolean enabled;
    private int boundPort;
    private String httpPath = "/" + DEFAULT_ZIP_NAME;
    private UnifiedResourcePackService unified;

    public LoungeResourcePackService(JavaPlugin plugin) {
        this(plugin, plugin.getLogger(), LoungeResourcePackService::loadUnified);
    }

    public LoungeResourcePackService(JavaPlugin plugin, Logger logger) {
        this(plugin, logger, LoungeResourcePackService::loadUnified);
    }

    LoungeResourcePackService(JavaPlugin plugin, Logger logger, Supplier<UnifiedResourcePackService> unifiedLoader) {
        this.plugin = plugin;
        this.logger = Objects.requireNonNull(logger, "logger");
        this.unifiedLoader = Objects.requireNonNull(unifiedLoader, "unifiedLoader");
    }

    public void start(LoungeConfig config) {
        Objects.requireNonNull(config, "config");
        stop();
        UnifiedResourcePackService resolved = unifiedLoader.get();
        if (resolved != null && resolved.isActive()) {
            unified = resolved;
            enabled = true;
            downloadUrl = resolved.downloadUrl();
            boundPort = resolved.boundPort();
            logger.info("lounge resource pack delegated to unified host url=" + downloadUrl);
            return;
        }
        ResourcePackConfig rp = config.resourcePack();
        if (!rp.enabled()) {
            stop();
            enabled = false;
            logger.info("lounge resource pack hosting disabled");
            return;
        }

        Path packFile = resolvePackFile(rp.file());
        int bukkitPort = Bukkit.getServer() != null ? Bukkit.getPort() : 25565;
        startWith(packFile, rp.httpPort(), bukkitPort, rp.publicBaseUrl(), rp.httpPath(), rp.prompt(), rp.required());

        if (enabled && rp.sendOnEnable() && plugin != null && Bukkit.getServer() != null) {
            Bukkit.getScheduler().runTaskLater(
                    plugin,
                    () -> {
                        for (Player player : Bukkit.getOnlinePlayers()) {
                            sendTo(player);
                        }
                    },
                    20L);
        }
    }

    /**
     * Starts hosting the specified ZIP file without requiring a live Bukkit server.
     */
    public void startWith(
            Path packFile,
            int configuredPort,
            int bukkitPort,
            String publicBaseUrl,
            String configuredHttpPath,
            String promptText,
            boolean isRequired) {
        stop();
        if (packFile == null || !Files.isRegularFile(packFile)) {
            logger.warning("lounge resource pack missing at " + packFile);
            enabled = false;
            return;
        }

        try {
            packBytes = Files.readAllBytes(packFile);
            packSha1 = sha1(packBytes);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "failed to read lounge resource pack", ex);
            enabled = false;
            return;
        }

        int preferredPort = resolvePort(configuredPort, bukkitPort);
        httpPath = normalizeHttpPath(configuredHttpPath);
        prompt = (promptText == null || promptText.isBlank()) ? "Fugu Lounge 3D ビリヤード＆ダーツ" : promptText;
        required = isRequired;

        try {
            httpServer = bindServer(preferredPort);
            boundPort = httpServer.getAddress().getPort();
            httpServer.createContext(httpPath, this::servePack);
            httpServer.setExecutor(null);
            httpServer.start();
        } catch (IOException ex) {
            logger.log(Level.WARNING, "failed to start lounge resource pack HTTP server", ex);
            enabled = false;
            boundPort = 0;
            return;
        }

        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        if (base.isEmpty()) {
            base = "http://" + guessLanHost() + ":" + boundPort;
        }
        downloadUrl = joinUrl(base, httpPath);
        enabled = true;
        logger.info("lounge resource pack hosted on port " + boundPort + " url=" + downloadUrl + " sha1=" + toHex(packSha1));
    }

    private static HttpServer bindServer(int preferredPort) throws IOException {
        try {
            return HttpServer.create(new InetSocketAddress(preferredPort), 0);
        } catch (IOException ex) {
            if (preferredPort == 0) {
                throw ex;
            }
            // Fallback to ephemeral port if preferred port is occupied
            return HttpServer.create(new InetSocketAddress(0), 0);
        }
    }

    public void stop() {
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
        }
        unified = null;
        boundPort = 0;
        enabled = false;
    }

    public boolean enabled() {
        if (unified != null && unified.isActive()) {
            return true;
        }
        return enabled;
    }

    public String downloadUrl() {
        if (unified != null && unified.isActive()) {
            return unified.downloadUrl();
        }
        return downloadUrl;
    }

    public String sha1Hex() {
        if (unified != null && unified.isActive()) {
            return unified.sha1Hex();
        }
        return toHex(packSha1);
    }

    public int boundPort() {
        if (unified != null && unified.isActive()) {
            return unified.boundPort();
        }
        return boundPort;
    }

    public void sendTo(Player player) {
        if (unified != null && unified.isActive()) {
            if (player != null) {
                unified.sendToPlayer(player.getUniqueId());
            }
            return;
        }
        if (!enabled || player == null || downloadUrl.isBlank() || packSha1.length == 0) {
            return;
        }
        player.addResourcePack(PACK_ID, downloadUrl, packSha1, prompt, required);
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

    public static int resolvePort(int configuredPort, int bukkitPort) {
        if (configuredPort > 0) {
            return configuredPort;
        }
        return switch (bukkitPort) {
            case 1123 -> 8168;
            case 1124 -> 8268;
            case 1125 -> 8368;
            default -> 8168;
        };
    }

    public static Path resolvePackFile(String configuredPath) {
        Path raw = Path.of(Objects.requireNonNullElse(configuredPath, DEFAULT_ZIP_NAME));
        if (raw.isAbsolute()) {
            return raw.normalize();
        }
        Path serverRoot = Path.of(".").toAbsolutePath().normalize();
        return serverRoot.resolve(raw).normalize();
    }

    public static String normalizeHttpPath(String path) {
        String trimmed = Objects.requireNonNullElse(path, "/" + DEFAULT_ZIP_NAME).trim();
        if (trimmed.isEmpty()) {
            return "/" + DEFAULT_ZIP_NAME;
        }
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    public static String joinUrl(String base, String path) {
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

    private static UnifiedResourcePackService loadUnified() {
        try {
            UnifiedResourcePackService svc = Bukkit.getServicesManager().load(UnifiedResourcePackService.class);
            if (svc != null && svc.isActive()) {
                return svc;
            }
        } catch (NoClassDefFoundError | Exception ignored) {
        }
        return null;
    }

    public static byte[] sha1(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-1 missing", ex);
        }
    }

    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b));
        }
        return sb.toString();
    }
}
