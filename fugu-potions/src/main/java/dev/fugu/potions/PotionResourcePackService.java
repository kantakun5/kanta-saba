package dev.fugu.potions;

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
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import dev.fugu.api.pack.UnifiedResourcePackService;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Self-hosts {@code FuguPotions3D.zip} over HTTP and sends it to players via {@code Player#addResourcePack}.
 */
public final class PotionResourcePackService {
    public static final String DEFAULT_ZIP_NAME = "FuguPotions3D.zip";
    public static final String DEFAULT_PROMPT = "Fugu 禁断の錬金炉 3D モデルパック";
    public static final UUID PACK_ID =
            UUID.nameUUIDFromBytes("fugu-potions-pack-v1".getBytes(StandardCharsets.UTF_8));

    private final JavaPlugin plugin;
    private final Logger logger;
    private final Supplier<UnifiedResourcePackService> unifiedLoader;
    private final Set<UUID> discardRetried = ConcurrentHashMap.newKeySet();
    private HttpServer httpServer;
    private volatile byte[] packBytes = new byte[0];
    private volatile byte[] packSha1 = new byte[0];
    private String downloadUrl = "";
    private String prompt = DEFAULT_PROMPT;
    private boolean required;
    private boolean enabled;
    private int boundPort;
    private String httpPath = "/" + DEFAULT_ZIP_NAME;
    private UnifiedResourcePackService unified;

    public PotionResourcePackService(JavaPlugin plugin) {
        this(plugin, plugin.getLogger(), PotionResourcePackService::loadUnified);
    }

    public PotionResourcePackService(JavaPlugin plugin, Logger logger) {
        this(plugin, logger, PotionResourcePackService::loadUnified);
    }

    PotionResourcePackService(JavaPlugin plugin, Logger logger, Supplier<UnifiedResourcePackService> unifiedLoader) {
        this.plugin = plugin;
        this.logger = Objects.requireNonNull(logger, "logger");
        this.unifiedLoader = Objects.requireNonNull(unifiedLoader, "unifiedLoader");
    }

    public void start(FileConfiguration config) {
        stop();
        UnifiedResourcePackService resolved = unifiedLoader.get();
        if (resolved != null && resolved.isActive()) {
            unified = resolved;
            enabled = true;
            downloadUrl = resolved.downloadUrl();
            boundPort = resolved.boundPort();
            logger.info("potions resource pack delegated to unified host url=" + downloadUrl);
            return;
        }
        boolean rpEnabled = config == null || config.getBoolean("resource-pack.enabled", true);
        if (!rpEnabled) {
            stop();
            logger.info("potions resource pack hosting disabled");
            return;
        }

        String filePath = config == null
                ? "resourcepacks/" + DEFAULT_ZIP_NAME
                : config.getString("resource-pack.file", "resourcepacks/" + DEFAULT_ZIP_NAME);
        int configuredPort = config == null ? 0 : Math.max(0, Math.min(65535, config.getInt("resource-pack.http-port", 0)));
        String publicBaseUrl = config == null ? "" : config.getString("resource-pack.public-base-url", "");
        String configuredHttpPath = config == null ? "/" + DEFAULT_ZIP_NAME : config.getString("resource-pack.http-path", "/" + DEFAULT_ZIP_NAME);
        String promptText = config == null ? DEFAULT_PROMPT : config.getString("resource-pack.prompt", DEFAULT_PROMPT);
        boolean isRequired = config != null && config.getBoolean("resource-pack.required", false);
        boolean sendOnEnable = config == null || config.getBoolean("resource-pack.send-on-enable", true);

        Path packFile = resolvePackFile(plugin, filePath);
        int bukkitPort = Bukkit.getServer() != null ? Bukkit.getPort() : 25565;
        startWith(packFile, configuredPort, bukkitPort, publicBaseUrl, configuredHttpPath, promptText, isRequired);

        if (enabled && sendOnEnable && plugin != null && Bukkit.getServer() != null) {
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
            logger.warning("potions resource pack missing at " + packFile);
            enabled = false;
            return;
        }

        try {
            packBytes = Files.readAllBytes(packFile);
            packSha1 = sha1(packBytes);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "failed to read potions resource pack", ex);
            enabled = false;
            return;
        }

        int preferredPort = resolvePort(configuredPort, bukkitPort);
        httpPath = normalizeHttpPath(configuredHttpPath);
        prompt = (promptText == null || promptText.isBlank()) ? DEFAULT_PROMPT : promptText;
        required = isRequired;

        try {
            httpServer = bindServer(preferredPort);
            boundPort = httpServer.getAddress().getPort();
            httpServer.createContext(httpPath, this::servePack);
            httpServer.setExecutor(null);
            httpServer.start();
        } catch (IOException ex) {
            logger.log(Level.WARNING, "failed to start potions resource pack HTTP server", ex);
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
        logger.info("potions resource pack hosted on port " + boundPort + " url=" + downloadUrl + " sha1=" + toHex(packSha1));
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
        discardRetried.clear();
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

    public void handlePackStatus(Player player, UUID packId, PlayerResourcePackStatusEvent.Status status) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!shouldRetryOnDiscard(playerId, packId, status)) {
            return;
        }
        logger.info("re-sending potions resource pack after batch discard for player=" + player.getName());
        if (plugin != null && Bukkit.getServer() != null) {
            Bukkit.getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!enabled) {
                                    return;
                                }
                                Player online = Bukkit.getPlayer(playerId);
                                if (online != null && online.isOnline()) {
                                    sendTo(online);
                                }
                            },
                            30L);
        }
    }

    boolean shouldRetryOnDiscard(UUID playerId, UUID packId, PlayerResourcePackStatusEvent.Status status) {
        if (!enabled || playerId == null || !PACK_ID.equals(packId) || status == null) {
            return false;
        }
        if (status == PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED) {
            discardRetried.remove(playerId);
            return false;
        }
        if (status == PlayerResourcePackStatusEvent.Status.DISCARDED) {
            return discardRetried.add(playerId);
        }
        return false;
    }

    public void clearPlayerState(UUID playerId) {
        if (playerId != null) {
            discardRetried.remove(playerId);
        }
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
            case 1123 -> 8169;
            case 1124 -> 8269;
            case 1125 -> 8369;
            default -> 8169;
        };
    }

    /**
     * Resolves {@code FuguPotions3D.zip} in priority order:
     * {@code resourcepacks/FuguPotions3D.zip} -> {@code plugins/FuguPotions/FuguPotions3D.zip}
     * -> repo {@code distribution/resourcepack/FuguPotions3D.zip}.
     */
    public static Path resolvePackFile(JavaPlugin plugin, String configuredPath) {
        Path serverRoot = Path.of(".").toAbsolutePath().normalize();
        String rel = (configuredPath == null || configuredPath.isBlank())
                ? "resourcepacks/" + DEFAULT_ZIP_NAME
                : configuredPath.trim();
        Path raw = Path.of(rel);
        Path primary = raw.isAbsolute() ? raw.normalize() : serverRoot.resolve(raw).normalize();
        if (Files.isRegularFile(primary)) {
            return primary;
        }
        if (plugin != null) {
            Path pluginZip = plugin.getDataFolder().toPath().toAbsolutePath().normalize().resolve(DEFAULT_ZIP_NAME);
            if (Files.isRegularFile(pluginZip)) {
                return pluginZip;
            }
        }
        Path cursor = serverRoot;
        for (int depth = 0; depth < 5 && cursor != null; depth++) {
            Path repoZip = cursor.resolve("distribution").resolve("resourcepack").resolve(DEFAULT_ZIP_NAME).normalize();
            if (Files.isRegularFile(repoZip)) {
                return repoZip;
            }
            cursor = cursor.getParent();
        }
        return primary;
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
