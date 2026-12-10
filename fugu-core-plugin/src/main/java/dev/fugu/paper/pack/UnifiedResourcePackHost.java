package dev.fugu.paper.pack;

import dev.fugu.api.pack.UnifiedResourcePackService;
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
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class UnifiedResourcePackHost implements UnifiedResourcePackService {
    public static final String DEFAULT_ZIP_NAME = "FuguUnifiedPack.zip";
    public static final String DEFAULT_PROMPT = "Fugu 統合リソースパック";
    public static final UUID PACK_ID =
            UUID.nameUUIDFromBytes("fugu-unified-pack-v1".getBytes(StandardCharsets.UTF_8));

    private final JavaPlugin plugin;
    private final Logger logger;
    private final Runnable onlineSendScheduler;
    private final Set<UUID> discardRetried = ConcurrentHashMap.newKeySet();

    private volatile boolean enabled;
    private volatile byte[] packBytes = new byte[0];
    private volatile byte[] packSha1 = new byte[0];
    private volatile String downloadUrl = "";
    private volatile String prompt = DEFAULT_PROMPT;
    private volatile boolean required;
    private volatile int boundPort;
    private volatile String httpPath = "/FuguUnifiedPack.zip";
    private HttpServer httpServer;

    public UnifiedResourcePackHost(JavaPlugin plugin) {
        this(plugin, plugin.getLogger(), null);
    }

    public UnifiedResourcePackHost(JavaPlugin plugin, Logger logger) {
        this(plugin, logger, null);
    }

    UnifiedResourcePackHost(JavaPlugin plugin, Logger logger, Runnable onlineSendScheduler) {
        this.plugin = plugin;
        this.logger = Objects.requireNonNull(logger, "logger");
        this.onlineSendScheduler = onlineSendScheduler;
    }

    public void start() {
        start(plugin == null ? null : plugin.getConfig(), true);
    }

    public void start(FileConfiguration config) {
        start(config, true);
    }

    public void start(FileConfiguration config, boolean scheduleOnlineSend) {
        boolean rpEnabled = config == null || config.getBoolean("unified-resource-pack.enabled", true);
        if (!rpEnabled) {
            stop();
            logger.info("unified resource pack hosting disabled");
            return;
        }
        String filePath = config == null
                ? "resourcepacks/" + DEFAULT_ZIP_NAME
                : config.getString("unified-resource-pack.file", "resourcepacks/" + DEFAULT_ZIP_NAME);
        int configuredPort = config == null ? 0 : config.getInt("unified-resource-pack.http-port", 0);
        String publicBaseUrl = config == null ? "" : config.getString("unified-resource-pack.public-base-url", "");
        String configuredHttpPath = config == null ? "/FuguUnifiedPack.zip" : config.getString("unified-resource-pack.http-path", "/FuguUnifiedPack.zip");
        String promptText = config == null ? DEFAULT_PROMPT : config.getString("unified-resource-pack.prompt", DEFAULT_PROMPT);
        boolean isRequired = config != null && config.getBoolean("unified-resource-pack.required", false);
        String gatewayPackPath = config == null ? "" : config.getString("unified-resource-pack.gateway-pack-path", "");
        boolean sendOnEnable = config == null || config.getBoolean("unified-resource-pack.send-on-enable", true);

        Path packFile = resolvePackFile(plugin, filePath);
        int bukkitPort = (Bukkit.getServer() != null) ? Bukkit.getPort() : 1123;
        startWith(packFile, configuredPort, bukkitPort, publicBaseUrl, configuredHttpPath, promptText, isRequired, gatewayPackPath);

        if (enabled && scheduleOnlineSend && sendOnEnable) {
            scheduleSendToOnlinePlayers();
        }
    }

    public void startWith(
            Path packFile,
            int configuredPort,
            int bukkitPort,
            String publicBaseUrl,
            String configuredHttpPath,
            String promptText,
            boolean isRequired) {
        startWith(packFile, configuredPort, bukkitPort, publicBaseUrl, configuredHttpPath, promptText, isRequired, "");
    }

    public void startWith(
            Path packFile,
            int configuredPort,
            int bukkitPort,
            String publicBaseUrl,
            String configuredHttpPath,
            String promptText,
            boolean isRequired,
            String gatewayPackPath) {
        stop();
        if (packFile == null || !Files.isRegularFile(packFile)) {
            logger.warning("unified resource pack missing at " + packFile);
            enabled = false;
            return;
        }

        try {
            packBytes = Files.readAllBytes(packFile);
            packSha1 = sha1(packBytes);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "failed to read unified resource pack", ex);
            enabled = false;
            return;
        }

        int preferredPort = resolvePort(configuredPort, bukkitPort);
        httpPath = normalizeHttpPath(configuredHttpPath);
        prompt = (promptText == null || promptText.isBlank()) ? DEFAULT_PROMPT : promptText;
        required = isRequired;

        String base = (publicBaseUrl == null) ? "" : publicBaseUrl.trim();

        // Mirror to gateway packs dir if configured.
        if (gatewayPackPath != null && !gatewayPackPath.isBlank()) {
            try {
                mirrorToGateway(gatewayPackPath, packBytes);
            } catch (IOException ex) {
                logger.log(Level.WARNING, "failed to mirror unified resource pack to gateway path " + gatewayPackPath, ex);
            }
        }

        try {
            httpServer = bindServer(preferredPort);
            boundPort = httpServer.getAddress().getPort();
            httpServer.createContext(httpPath, this::servePack);
            httpServer.setExecutor(null);
            httpServer.start();
        } catch (IOException ex) {
            if (!base.isEmpty()) {
                // External delivery mode: keep active even if local bind fails.
                httpServer = null;
                boundPort = 0;
                downloadUrl = joinUrl(base, httpPath);
                enabled = true;
                logger.log(Level.WARNING, "failed to start unified resource pack HTTP server on port " + preferredPort + " — continuing in external delivery mode", ex);
                logger.info("unified resource pack external url=" + downloadUrl + " sha1=" + toHex(packSha1));
                return;
            }
            logger.log(Level.WARNING, "failed to start unified resource pack HTTP server", ex);
            stop();
            return;
        }

        if (base.isEmpty()) {
            base = "http://" + guessLanHost() + ":" + boundPort;
        }
        downloadUrl = joinUrl(base, httpPath);
        enabled = true;
        logger.info("unified resource pack hosted on port " + boundPort + " url=" + downloadUrl + " sha1=" + toHex(packSha1));
    }

    private static HttpServer bindServer(int preferredPort) throws IOException {
        try {
            return HttpServer.create(new InetSocketAddress(preferredPort), 0);
        } catch (IOException ex) {
            if (preferredPort == 0) {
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
        downloadUrl = "";
        packBytes = new byte[0];
        packSha1 = new byte[0];
        discardRetried.clear();
    }

    public void reload() {
        reload(true);
    }

    public void reload(boolean resendToOnlinePlayers) {
        if (plugin != null) {
            plugin.reloadConfig();
        }
        reload(plugin == null ? null : plugin.getConfig(), resendToOnlinePlayers);
    }

    public void reload(FileConfiguration config, boolean resendToOnlinePlayers) {
        stop();
        start(config, false);
        if (enabled && resendToOnlinePlayers) {
            scheduleSendToOnlinePlayers();
        }
    }

    private void scheduleSendToOnlinePlayers() {
        if (onlineSendScheduler != null) {
            onlineSendScheduler.run();
            return;
        }
        if (plugin != null && Bukkit.getServer() != null) {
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

    @Override
    public boolean isActive() {
        return enabled;
    }

    @Override
    public boolean sendToPlayer(UUID playerId) {
        if (!enabled || playerId == null) {
            return false;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return false;
        }
        sendTo(player);
        return true;
    }

    @Override
    public String downloadUrl() {
        return downloadUrl;
    }

    @Override
    public String sha1Hex() {
        return toHex(packSha1);
    }

    @Override
    public int boundPort() {
        return boundPort;
    }

    public boolean enabled() {
        return enabled;
    }

    public String prompt() {
        return prompt;
    }

    public boolean required() {
        return required;
    }

    public void sendTo(Player player) {
        String url = downloadUrl;
        byte[] sha1 = packSha1;
        if (!enabled || player == null || url.isBlank() || sha1.length == 0) {
            return;
        }
        player.addResourcePack(PACK_ID, url, sha1, prompt, required);
    }

    public void handlePackStatus(Player player, UUID packId, PlayerResourcePackStatusEvent.Status status) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!shouldRetryOnDiscard(playerId, packId, status)) {
            return;
        }
        logger.info("re-sending unified resource pack after batch discard for player=" + player.getName());
        if (plugin != null && Bukkit.getServer() != null) {
            Bukkit.getScheduler().runTaskLater(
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
        byte[] body = packBytes;
        exchange.getResponseHeaders().set("Content-Type", "application/zip");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    public static int resolvePort(int configuredPort, int bukkitPort) {
        if (configuredPort > 0 && configuredPort <= 65535) {
            return configuredPort;
        }
        return switch (bukkitPort) {
            case 1123 -> 8165;
            case 1124 -> 8265;
            case 1125 -> 8365;
            default -> 8165;
        };
    }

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
        String trimmed = Objects.requireNonNullElse(path, "/FuguUnifiedPack.zip").trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.isEmpty()) {
            return "/FuguUnifiedPack.zip";
        }
        return "/" + trimmed;
    }

    public static String joinUrl(String base, String path) {
        String b = (base == null) ? "" : base.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        String p = normalizeHttpPath(path);
        while (b.endsWith("/packs") && p.startsWith("/packs/")) {
            p = p.substring("/packs".length());
        }
        return b + p;
    }

    public static void mirrorToGateway(String gatewayPackPath, byte[] packBytes) throws IOException {
        Path target = Path.of(gatewayPackPath);
        if (!target.isAbsolute()) {
            target = Path.of(".").toAbsolutePath().normalize().resolve(target).normalize();
        }
        Path parent = target.getParent();
        if (parent == null) {
            throw new IOException("no parent directory for gateway pack path: " + target);
        }
        Files.createDirectories(parent);
        Path tmp = Files.createTempFile(parent, target.getFileName().toString() + ".", ".tmp");
        try {
            Files.write(tmp, packBytes);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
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