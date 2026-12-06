package dev.fugu.gacha;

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
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/** Self-host gacha ticket resource pack and push it to joining players. */
public final class GachaResourcePackService {
    static final String DEFAULT_ZIP_NAME = "FuguGachaTickets.zip";
    static final UUID PACK_ID = UUID.nameUUIDFromBytes("fugu-gacha-ticket-pack-v1".getBytes());
    /** B-134: stable coordinator key and Japanese labels. */
    static final String PACK_KEY = "gacha_tickets";

    static final String PACK_LABEL = "ガチャ券";
    static final String PACK_PURPOSE = "ガチャチケットの見た目";

    private final JavaPlugin plugin;
    private final Logger logger;
    private HttpServer httpServer;
    private byte[] packBytes = new byte[0];
    private byte[] packSha1 = new byte[0];
    private String downloadUrl = "";
    private String publicUrl = "";
    private String lanUrl = "";
    private String prompt = "Fugu ガチャチケット";
    private boolean required;
    private boolean enabled;
    private boolean coordinatorManaged;
    private String httpPath = "/" + DEFAULT_ZIP_NAME;

    public GachaResourcePackService(JavaPlugin plugin) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
    }

    public void start() {
        stop();
        FileConfiguration config = plugin.getConfig();
        enabled = config.getBoolean("ticket-resource-pack.enabled", true);
        if (!enabled) {
            logger.info("ticket resource pack hosting disabled");
            return;
        }

        Path packFile = resolvePackFile(config.getString("ticket-resource-pack.file", "resourcepacks/" + DEFAULT_ZIP_NAME));
        if (!Files.isRegularFile(packFile)) {
            logger.warning(
                    "ticket resource pack missing at "
                            + packFile
                            + " — run stage-prod-26.2.ps1 -StageNext or build-gacha-resourcepack.ps1");
            enabled = false;
            return;
        }

        try {
            packBytes = Files.readAllBytes(packFile);
            packSha1 = sha1(packBytes);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "failed to read ticket resource pack", ex);
            enabled = false;
            return;
        }

        int port = Math.max(1, config.getInt("ticket-resource-pack.http-port", 8165));
        httpPath = normalizeHttpPath(config.getString("ticket-resource-pack.http-path", "/" + DEFAULT_ZIP_NAME));
        prompt = config.getString("ticket-resource-pack.prompt", "Fugu ガチャチケット");
        required = config.getBoolean("ticket-resource-pack.required", false);

        String configuredPublicBase =
                config.getString("ticket-resource-pack.public-base-url", "").trim();
        lanUrl = joinUrl("http://" + guessLanHost() + ":" + port, httpPath);
        if (configuredPublicBase.isEmpty()) {
            // No public endpoint configured: LAN only. Outside players get nothing (never a LAN IP).
            publicUrl = "";
            downloadUrl = lanUrl;
        } else {
            publicUrl = joinUrl(configuredPublicBase, httpPath);
            downloadUrl = publicUrl;
        }

        try {
            httpServer = HttpServer.create(new InetSocketAddress(port), 0);
            httpServer.createContext(httpPath, this::servePack);
            httpServer.setExecutor(null);
            httpServer.start();
            logger.info(
                    "ticket resource pack hosted on port "
                            + port
                            + " url="
                            + downloadUrl
                            + " sha1="
                            + toHex(packSha1));
        } catch (IOException ex) {
            logger.log(Level.WARNING, "failed to start ticket resource pack HTTP server on port " + port, ex);
            enabled = false;
            return;
        }

        // B-134: FuguCore now owns the actual delivery (one prompt, LAN-safe, no duplicate sends).
        registerWithCoordinator();
        if (!coordinatorManaged && config.getBoolean("ticket-resource-pack.send-on-enable", true)) {
            Bukkit.getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                for (Player player : Bukkit.getOnlinePlayers()) {
                                    sendTo(player);
                                }
                            },
                            20L);
        }
    }

    public void stop() {
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
        }
        unregisterFromCoordinator();
    }

    public boolean enabled() {
        return enabled;
    }

    public String downloadUrl() {
        return downloadUrl;
    }

    public String sha1Hex() {
        return toHex(packSha1);
    }

    public void sendTo(Player player) {
        if (!enabled
                || player == null
                || !player.isOnline()
                || downloadUrl.isBlank()
                || packSha1.length == 0) {
            return;
        }
        boolean localPlayer = PackUrls.isLocalPlayerAddress(addressOf(player));
        String url = deliveryUrl(publicUrl, lanUrl, localPlayer);
        if (url.isEmpty()) {
            logger.warning(
                    "ticket resource pack skipped for "
                            + player.getName()
                            + " (no public URL reachable from outside)");
            return;
        }
        player.addResourcePack(PACK_ID, url, packSha1, prompt, required);
    }

    /** Join path: the FuguCore coordinator handles delivery when it is present (B-134). */
    public void sendOnJoin(Player player) {
        if (coordinatorManaged) {
            return;
        }
        sendTo(player);
    }

    /** True when FuguCore's coordinator owns delivery for this pack. */
    boolean coordinatorManaged() {
        return coordinatorManaged;
    }

    /** Same LAN-safe rule as the coordinator; empty means "do not send". */
    static String deliveryUrl(String publicUrl, String lanUrl, boolean localPlayer) {
        return PackUrls.resolveDeliveryUrl(publicUrl, lanUrl, localPlayer).orElse("");
    }

    private PackEntry packEntry() {
        return new PackEntry(
                PACK_ID,
                PACK_KEY,
                PACK_LABEL,
                PACK_PURPOSE,
                publicUrl,
                lanUrl,
                packSha1,
                required);
    }

    private void registerWithCoordinator() {
        if (!enabled || packSha1.length == 0) {
            return;
        }
        try {
            RegisteredServiceProvider<ResourcePackCoordinator> registration =
                    Bukkit.getServicesManager().getRegistration(ResourcePackCoordinator.class);
            ResourcePackCoordinator coordinator =
                    registration == null ? null : registration.getProvider();
            if (coordinator == null) {
                coordinatorManaged = false;
                return;
            }
            coordinator.register(packEntry());
            coordinatorManaged = true;
            logger.info("ticket resource pack registered with FuguCore coordinator key=" + PACK_KEY);
        } catch (LinkageError | RuntimeException ex) {
            coordinatorManaged = false;
            logger.info(
                    "ticket resource pack stays standalone (coordinator unavailable: "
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
                    Bukkit.getServicesManager().getRegistration(ResourcePackCoordinator.class);
            ResourcePackCoordinator coordinator =
                    registration == null ? null : registration.getProvider();
            if (coordinator != null) {
                coordinator.unregister(PACK_KEY);
            }
        } catch (LinkageError | RuntimeException ignored) {
            // Shutdown must never fail because the coordinator is already gone.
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

    static Path resolvePackFile(String configuredPath) {
        Path raw = Path.of(Objects.requireNonNullElse(configuredPath, DEFAULT_ZIP_NAME));
        if (raw.isAbsolute()) {
            return raw.normalize();
        }
        Path serverRoot = Path.of(".").toAbsolutePath().normalize();
        return serverRoot.resolve(raw).normalize();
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
            // fall through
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
