package dev.fugu.cooking.pack;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.api.pack.UnifiedResourcePackService;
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
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Self-hosts {@code FuguCooking3D.zip} via embedded HTTP and pushes it as a non-mandatory
 * ({@code required=false}) resource pack. Resolves ports {@code 1123->8171}, {@code 1124->8271},
 * {@code 1125->8371}, default {@code 8171}, with automatic ephemeral port {@code 0} fallback.
 * B-219: when the unified pack host is active, delegates entirely to it (no own HTTP port).
 */
public final class CookingResourcePackService implements AutoCloseable {
    public static final String DEFAULT_ZIP_NAME = "FuguCooking3D.zip";
    public static final UUID PACK_ID =
            UUID.nameUUIDFromBytes("fugu-cooking-pack-v1".getBytes(StandardCharsets.UTF_8));

    private final JavaPlugin plugin;
    private final Logger logger;
    private final Supplier<UnifiedResourcePackService> unifiedLoader;
    private volatile UnifiedResourcePackService unified;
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
    /** P2-3: true only while centrally delegated to an active unified host. */
    private volatile boolean delegatedToUnified;
    /** P2-3: true between {@link #start()} and {@link #stop()}; gates dynamic re-discovery. */
    private volatile boolean started;

    public CookingResourcePackService(JavaPlugin plugin, CookingConfig config) {
        this(plugin, config, CookingResourcePackService::loadUnified);
    }

    public CookingResourcePackService(
            JavaPlugin plugin,
            CookingConfig config,
            Supplier<UnifiedResourcePackService> unifiedLoader) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.logger = plugin.getLogger();
        this.unifiedLoader = Objects.requireNonNull(unifiedLoader, "unifiedLoader");
        this.config = config == null ? CookingConfig.defaults() : config;
        this.serverRoot = Path.of(".").toAbsolutePath().normalize();
        this.serverPort = Bukkit.getServer() != null ? Bukkit.getPort() : 0;
    }

    /** Pure-Java constructor for unit testing without a Bukkit Server instance. */
    public CookingResourcePackService(
            CookingConfig config, Path serverRoot, int serverPort, Logger logger) {
        this(config, serverRoot, serverPort, logger, CookingResourcePackService::loadUnified);
    }

    CookingResourcePackService(
            CookingConfig config,
            Path serverRoot,
            int serverPort,
            Logger logger,
            Supplier<UnifiedResourcePackService> unifiedLoader) {
        this.plugin = null;
        this.logger = logger == null ? Logger.getLogger(CookingResourcePackService.class.getName()) : logger;
        this.unifiedLoader = Objects.requireNonNull(unifiedLoader, "unifiedLoader");
        this.config = config == null ? CookingConfig.defaults() : config;
        this.serverRoot = serverRoot == null
                ? Path.of(".").toAbsolutePath().normalize()
                : serverRoot.toAbsolutePath().normalize();
        this.serverPort = serverPort;
    }

    public synchronized void start() {
        stop();
        started = true;
        UnifiedResourcePackService resolved;
        try {
            resolved = unifiedLoader.get();
        } catch (RuntimeException ignored) {
            resolved = null;
        }
        if (resolved != null && resolved.isActive()) {
            delegateToUnified(resolved);
            logger.info("cooking resource pack delegated to unified host url=" + downloadUrl);
            return;
        }
        unified = resolved;
        delegatedToUnified = false;
        if (!config.resourcePackEnabled()) {
            clearHostingState();
            logger.info("cooking resource pack hosting disabled");
            return;
        }

        if (!tryStartOwnHostLocked()) {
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

    /** Switches to unified delegation, stopping any own HTTP host and clearing own-pack state. */
    private void delegateToUnified(UnifiedResourcePackService resolved) {
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
        }
        unified = resolved;
        delegatedToUnified = true;
        packBytes = new byte[0];
        packSha1 = new byte[0];
        enabled = true;
        downloadUrl = resolved.downloadUrl() == null ? "" : resolved.downloadUrl();
        boundPort = resolved.boundPort();
    }

    /** Clean disabled state: no stale URL, port, or SHA-1 may leak to status/send paths (P2-3). */
    private void clearHostingState() {
        enabled = false;
        downloadUrl = "";
        boundPort = 0;
        packBytes = new byte[0];
        packSha1 = new byte[0];
    }

    /**
     * Starts the own ZIP HTTP host (used at startup and as the P2-3 fallback when unified
     * delegation goes inactive). On any failure the service is left cleanly disabled.
     *
     * @return true when the own host is serving
     */
    private boolean tryStartOwnHostLocked() {
        if (!config.resourcePackEnabled()) {
            clearHostingState();
            return false;
        }
        Path packFile = resolvePackFile(serverRoot, config.resourcePackFile());
        if (!Files.isRegularFile(packFile)) {
            logger.warning("cooking resource pack missing at " + packFile);
            clearHostingState();
            return false;
        }

        byte[] bytes;
        byte[] digest;
        try {
            bytes = Files.readAllBytes(packFile);
            digest = sha1(bytes);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "failed to read cooking resource pack", ex);
            clearHostingState();
            return false;
        }
        packBytes = bytes;
        packSha1 = digest;

        httpPath = normalizeHttpPath(config.resourcePackHttpPath());
        prompt = config.resourcePackPrompt();
        required = config.resourcePackRequired();

        int targetPort = resolvePort(config.resourcePackPort(), serverPort);
        boolean allowEphemeralFallback = config.resourcePackPort() <= 0;
        HttpServer server = null;
        try {
            server = createAndBindServer(targetPort, allowEphemeralFallback);
            server.createContext(httpPath, this::servePack);
            server.setExecutor(null);
            server.start();
            httpServer = server;
            boundPort = httpServer.getAddress().getPort();
            enabled = true;
            String publicBase = config.resourcePackPublicBaseUrl();
            if (publicBase.isEmpty()) {
                publicBase = "http://" + guessLanHost() + ":" + boundPort;
            }
            downloadUrl = joinUrl(publicBase, httpPath);
            logger.info("cooking resource pack hosted on port " + boundPort
                    + " url=" + downloadUrl + " sha1=" + toHex(packSha1));
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "failed to start cooking resource pack HTTP server", ex);
            if (server != null) {
                try {
                    server.stop(0);
                } catch (RuntimeException ignored) {
                }
            }
            httpServer = null;
            clearHostingState();
            return false;
        }
    }

    /**
     * P2-3: dynamically re-evaluates unified delegation. An active&rarr;inactive transition
     * falls back to the own HTTP host when its ZIP exists, otherwise to a clean disabled
     * state; an inactive&rarr;active transition re-delegates (stopping the own host).
     * Called internally by every accessor, and safe to call externally.
     */
    public synchronized void refreshDelegation() {
        refreshDelegationInternal();
    }

    private UnifiedResourcePackService loadUnifiedQuietly() {
        try {
            return unifiedLoader.get();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private void refreshDelegationInternal() {
        if (delegatedToUnified) {
            UnifiedResourcePackService current = unified;
            if (current != null && current.isActive()) {
                enabled = true;
                downloadUrl = current.downloadUrl() == null ? "" : current.downloadUrl();
                boundPort = current.boundPort();
                return;
            }
            // Unified went inactive after startup: never serve its stale URL/port again.
            // A replacement unified instance may already be active via the loader.
            UnifiedResourcePackService fresh = loadUnifiedQuietly();
            if (fresh != null && fresh != current && fresh.isActive()) {
                delegateToUnified(fresh);
                logger.info("cooking resource pack delegated to unified host url=" + downloadUrl);
                return;
            }
            delegatedToUnified = false;
            unified = null;
            clearHostingState();
            if (started) {
                logger.warning("cooking resource pack unified host became inactive; "
                        + "falling back to own HTTP host");
                tryStartOwnHostLocked();
            }
            return;
        }
        if (!started) {
            return;
        }
        UnifiedResourcePackService candidate = loadUnifiedQuietly();
        if (candidate == null) {
            candidate = unified;
        } else {
            unified = candidate;
        }
        if (candidate != null && candidate.isActive()) {
            delegateToUnified(candidate);
            logger.info("cooking resource pack delegated to unified host url=" + downloadUrl);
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

    public synchronized void stop() {
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
        }
        unified = null;
        delegatedToUnified = false;
        started = false;
        clearHostingState();
    }

    @Override
    public void close() {
        stop();
    }

    public boolean enabled() {
        refreshDelegation();
        if (delegatedToUnified && unified != null && unified.isActive()) {
            return true;
        }
        return enabled;
    }

    public boolean isDelegatedToUnified() {
        refreshDelegation();
        return delegatedToUnified && unified != null && unified.isActive();
    }

    public int boundPort() {
        refreshDelegation();
        if (delegatedToUnified && unified != null && unified.isActive()) {
            return unified.boundPort();
        }
        return boundPort;
    }

    public String downloadUrl() {
        refreshDelegation();
        if (delegatedToUnified && unified != null && unified.isActive()) {
            String url = unified.downloadUrl();
            return url == null ? "" : url;
        }
        return downloadUrl;
    }

    public String sha1Hex() {
        refreshDelegation();
        if (delegatedToUnified && unified != null && unified.isActive()) {
            String sha1 = unified.sha1Hex();
            return sha1 == null ? "" : sha1;
        }
        return toHex(packSha1);
    }

    public byte[] sha1Bytes() {
        refreshDelegation();
        return packSha1.clone();
    }

    public void sendTo(Player player) {
        refreshDelegation();
        if (delegatedToUnified && unified != null && unified.isActive()) {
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

    private static UnifiedResourcePackService loadUnified() {
        try {
            if (Bukkit.getServer() == null || Bukkit.getServicesManager() == null) {
                return null;
            }
            UnifiedResourcePackService svc = Bukkit.getServicesManager().load(UnifiedResourcePackService.class);
            if (svc != null && svc.isActive()) {
                return svc;
            }
        } catch (Throwable ignored) {
        }
        return null;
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
