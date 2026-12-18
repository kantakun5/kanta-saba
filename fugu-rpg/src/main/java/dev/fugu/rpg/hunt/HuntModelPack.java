package dev.fugu.rpg.hunt;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Serves BetterModel's generated zip so hunt bosses are visible next to the gacha ticket pack.
 *
 * <p>B-221 §3.6: with {@code hunt.model-pack-gateway-path} set, the pack is mirrored atomically
 * into the target for the MediaGateway {@code /packs/} endpoint and the built-in HTTP server
 * never starts. Any mirror-mode failure (invalid config, missing/corrupt/invalid zip, IO)
 * clears {@code url/zip/sha1} and deletes the existing mirror file instead of falling back.
 */
public final class HuntModelPack implements Listener {
    static final UUID PACK_ID = UUID.nameUUIDFromBytes("fugu-hunt-boss-pack-v2".getBytes(StandardCharsets.UTF_8));

    enum PackMode {
        DISABLED,
        MIRROR,
        TRADITIONAL,
        FAIL_CLOSED
    }

    record PackDecision(PackMode mode, Optional<Path> mirrorPath, String mirrorUrl) {}

    private final JavaPlugin plugin;
    private Path zipFile;
    private HttpServer http;
    private byte[] zip = new byte[0];
    private byte[] sha1 = new byte[0];
    private String url = "";
    private boolean mirrorMode;
    private Path mirrorPath;
    private String mirrorUrl = "";

    public HuntModelPack(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** Test-only state (no Bukkit plugin): exercises mirror/traditional reload without Paper. */
    HuntModelPack(Path zipFile, Path mirrorPath, String mirrorUrl) {
        this.plugin = null;
        this.zipFile = zipFile;
        this.mirrorPath = mirrorPath;
        this.mirrorMode = mirrorPath != null;
        this.mirrorUrl = mirrorUrl == null ? "" : mirrorUrl;
        this.url = this.mirrorUrl;
    }

    public void start() {
        stop();
        mirrorPath = null;
        mirrorMode = false;
        mirrorUrl = "";
        if (plugin == null) {
            return;
        }
        if (!plugin.getConfig().getBoolean("hunt.model-pack-enabled", true)) {
            // Spec table (enabled=false): neither mirror nor built-in HTTP starts and
            // url/zip/sha1 stay empty. An existing mirror file is deliberately left
            // untouched in this state (no deletion, no publication).
            return;
        }
        zipFile =
                plugin.getDataFolder()
                        .getParentFile()
                        .toPath()
                        .resolve("BetterModel")
                        .resolve("build.zip");
        Path targetRoot = resolveTargetRoot(plugin.getDataFolder().toPath());
        String gatewayPath = plugin.getConfig().getString("hunt.model-pack-gateway-path", "");
        int port = plugin.getConfig().getInt("hunt.model-pack-port", 8166);
        String publicBaseUrl = plugin.getConfig().getString("hunt.model-pack-public-base-url", "");
        // Configuration is resolved before the BetterModel availability check so that a
        // stale mirror is still deleted (404-ised) when BetterModel is absent/disabled.
        PackDecision decision = decidePackMode(true, gatewayPath, port, publicBaseUrl, targetRoot);
        boolean betterModelAvailable = HuntBetterModel.available();
        switch (decision.mode()) {
            case DISABLED -> {
                return;
            }
            case FAIL_CLOSED -> {
                warning("hunt pack fail-closed: invalid mirror/port configuration");
                if (decision.mirrorPath().isPresent()) {
                    mirrorMode = true;
                    mirrorPath = decision.mirrorPath().orElseThrow();
                    discardStaleMirror();
                    mirrorPath = null;
                    mirrorMode = false;
                }
                clearPackMemory();
                return;
            }
            case MIRROR -> {
                mirrorMode = true;
                mirrorPath = decision.mirrorPath().orElseThrow();
                mirrorUrl = decision.mirrorUrl();
                url = mirrorUrl;
                if (isMirrorSourceUnavailable(decision, betterModelAvailable)) {
                    warning("hunt pack mirror source unavailable (BetterModel not enabled); deleting stale mirror");
                    discardStaleMirror();
                    mirrorPath = null;
                    mirrorMode = false;
                    mirrorUrl = "";
                    return;
                }
                info("hunt pack mirror url=" + url);
            }
            case TRADITIONAL -> {
                if (!betterModelAvailable) {
                    info("hunt pack skipped: BetterModel is not enabled");
                    return;
                }
                String base = plugin.getConfig().getString("hunt.model-pack-url", "");
                if (base == null || base.isBlank()) {
                    base = "http://" + lanHost() + ":" + port;
                }
                url = stripTrailingSlashes(base.strip()) + "/nikillum.zip";
                try {
                    http = HttpServer.create(new InetSocketAddress(port), 0);
                    http.createContext("/nikillum.zip", this::serve);
                    http.setExecutor(null);
                    http.start();
                    info("hunt pack url=" + url);
                } catch (IOException e) {
                    warning("hunt pack HTTP failed: " + e);
                    clearPackMemory();
                    return;
                }
            }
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
        clearPackMemory();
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

    boolean reloadZip() {
        if (mirrorMode) {
            return reloadMirrorZip();
        }
        if (zipFile == null || !Files.isRegularFile(zipFile)) {
            warning("BetterModel pack missing at " + zipFile);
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
            info("hunt pack bytes=" + zip.length);
            return true;
        } catch (IOException | NoSuchAlgorithmException e) {
            warning("BetterModel pack read failed: " + e);
            return false;
        }
    }

    private boolean reloadMirrorZip() {
        if (zipFile == null || mirrorPath == null || !isValidPackZip(zipFile)) {
            warning("BetterModel pack mirror source invalid at " + zipFile);
            clearPackMemory();
            deleteMirrorQuietly();
            return false;
        }
        try {
            byte[] next = Files.readAllBytes(zipFile);
            byte[] nextSha = MessageDigest.getInstance("SHA-1").digest(next);
            boolean unchangedInMemory =
                    zip.length == next.length && Arrays.equals(sha1, nextSha);
            boolean mirrorCurrent =
                    unchangedInMemory
                            && Files.isRegularFile(mirrorPath)
                            && Arrays.equals(Files.readAllBytes(mirrorPath), next);
            zip = next;
            sha1 = nextSha;
            if (!mirrorCurrent && !mirrorAtomically(next, mirrorPath)) {
                warning("BetterModel pack mirror write failed: " + mirrorPath);
                clearPackMemory();
                deleteMirrorQuietly();
                return false;
            }
            url = mirrorUrl;
            info("hunt pack bytes=" + zip.length);
            return true;
        } catch (IOException | NoSuchAlgorithmException e) {
            warning("BetterModel pack mirror read failed: " + e);
            clearPackMemory();
            deleteMirrorQuietly();
            return false;
        }
    }

    private void clearPackMemory() {
        url = "";
        zip = new byte[0];
        sha1 = new byte[0];
    }

    /**
     * Deletes the existing mirror file (so the gateway answers 404 for it) and clears the
     * in-memory publication. Used when the mirror source cannot be (re)generated; never
     * falls back to built-in HTTP.
     */
    void discardStaleMirror() {
        deleteMirrorQuietly();
        clearPackMemory();
    }

    /** Mirror mode with an unavailable BetterModel source must discard the stale mirror. */
    static boolean isMirrorSourceUnavailable(PackDecision decision, boolean betterModelAvailable) {
        return decision != null
                && decision.mode() == PackMode.MIRROR
                && !betterModelAvailable;
    }

    private void deleteMirrorQuietly() {
        if (mirrorPath != null) {
            try {
                Files.deleteIfExists(mirrorPath);
            } catch (IOException ignored) {
                // Fail-closed state is already in memory; a undeletable mirror must not
                // turn into a fallback publication.
            }
        }
    }

    private void info(String message) {
        if (plugin != null) {
            plugin.getLogger().info(message);
        }
    }

    private void warning(String message) {
        if (plugin != null) {
            plugin.getLogger().warning(message);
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

    // Package-private test views (no Bukkit objects involved).
    String packUrl() {
        return url;
    }

    byte[] packZip() {
        return zip;
    }

    byte[] packSha1() {
        return sha1;
    }

    Path mirrorPath() {
        return mirrorPath;
    }

    boolean mirrorMode() {
        return mirrorMode;
    }

    boolean httpRunning() {
        return http != null;
    }

    static boolean isValidHttpPort(int port) {
        return port >= 1 && port <= 65535;
    }

    static String stripTrailingSlashes(String value) {
        if (value == null) {
            return "";
        }
        String stripped = value;
        while (stripped.endsWith("/")) {
            stripped = stripped.substring(0, stripped.length() - 1);
        }
        return stripped;
    }

    static String mirrorUrl(String publicBaseUrl, Path mirrorPath) {
        String base = stripTrailingSlashes(publicBaseUrl == null ? "" : publicBaseUrl.strip());
        return base + "/" + mirrorPath.getFileName().toString();
    }

    /**
     * B-221 §3.6 key table. {@code port} is consulted only in traditional mode; a non-blank
     * gateway path always selects mirror mode (or fail-closed) regardless of the port value.
     */
    static PackDecision decidePackMode(
            boolean enabled, String gatewayPath, int port, String publicBaseUrl, Path targetRoot) {
        if (!enabled) {
            return new PackDecision(PackMode.DISABLED, Optional.empty(), "");
        }
        String configured = gatewayPath == null ? "" : gatewayPath.strip();
        if (!configured.isEmpty()) {
            Optional<Path> resolved = resolveGatewayPath(targetRoot, configured);
            if (resolved.isEmpty() || publicBaseUrl == null || publicBaseUrl.isBlank()) {
                return new PackDecision(PackMode.FAIL_CLOSED, resolved, "");
            }
            Path mirror = resolved.get();
            return new PackDecision(PackMode.MIRROR, resolved, mirrorUrl(publicBaseUrl, mirror));
        }
        if (!isValidHttpPort(port)) {
            return new PackDecision(PackMode.FAIL_CLOSED, Optional.empty(), "");
        }
        return new PackDecision(PackMode.TRADITIONAL, Optional.empty(), "");
    }

    /**
     * Derives the server root ({@code <Target>}) from the plugin data folder
     * ({@code <Target>/plugins/<Plugin>}). Paper may return a relative data folder
     * ({@code plugins\FuguRpg}), so the path is absolutized first; otherwise the
     * parent-of-parent would be {@code null} and mirror mode would always fail closed.
     * Returns {@code null} only when the parent chain is unavailable.
     */
    static Path resolveTargetRoot(Path dataFolder) {
        if (dataFolder == null) {
            return null;
        }
        Path absolute = dataFolder.toAbsolutePath().normalize();
        Path plugins = absolute.getParent();
        if (plugins == null) {
            return null;
        }
        return plugins.getParent();
    }

    /**
     * Resolves a configured gateway path against the server root ({@code <Target>}). Relative
     * paths resolve under the target; absolute paths are accepted only when their normalized
     * real path (existing ancestors resolved, remainder appended) stays inside the target.
     */
    static Optional<Path> resolveGatewayPath(Path targetRoot, String configuredPath) {
        if (targetRoot == null || configuredPath == null || configuredPath.isBlank()) {
            return Optional.empty();
        }
        Path target = toRealPathBestEffort(targetRoot);
        Path raw = Path.of(configuredPath.strip());
        Path candidate =
                raw.isAbsolute()
                        ? raw.normalize()
                        : targetRoot.toAbsolutePath().normalize().resolve(raw).normalize();
        Path candidateReal = toRealPathBestEffort(candidate);
        if (candidateReal.equals(target) || !candidateReal.startsWith(target)) {
            return Optional.empty();
        }
        if (candidateReal.getFileName() == null) {
            return Optional.empty();
        }
        return Optional.of(candidateReal);
    }

    private static Path toRealPathBestEffort(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        Path current = absolute;
        List<Path> suffix = new ArrayList<>();
        while (current != null && !Files.exists(current)) {
            Path leaf = current.getFileName();
            if (leaf == null) {
                break;
            }
            suffix.add(leaf);
            current = current.getParent();
        }
        Path resolved = absolute;
        if (current != null) {
            try {
                resolved = current.toRealPath();
            } catch (IOException ignored) {
                resolved = current;
            }
            for (int i = suffix.size() - 1; i >= 0; i--) {
                resolved = resolved.resolve(suffix.get(i));
            }
        }
        return resolved.normalize();
    }

    /**
     * Mirror-source gate: non-empty regular file, openable as a {@link ZipFile}, at least one
     * entry, a top-level {@code pack.mcmeta}, and every entry fully readable.
     */
    static boolean isValidPackZip(Path zipPath) {
        if (zipPath == null || !Files.isRegularFile(zipPath)) {
            return false;
        }
        try {
            if (Files.size(zipPath) <= 0L) {
                return false;
            }
        } catch (IOException e) {
            return false;
        }
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int count = 0;
            boolean hasPackMcmeta = false;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                count++;
                if ("pack.mcmeta".equals(entry.getName())) {
                    hasPackMcmeta = true;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    if (in == null) {
                        return false;
                    }
                    in.readAllBytes();
                }
            }
            return count >= 1 && hasPackMcmeta;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Writes via a sibling {@code .tmp} file and an atomic replace; the tmp file never remains. */
    static boolean mirrorAtomically(byte[] bytes, Path mirrorPath) {
        if (bytes == null || bytes.length == 0 || mirrorPath == null || mirrorPath.getFileName() == null) {
            return false;
        }
        Path tmp = null;
        try {
            Path parent = mirrorPath.getParent();
            if (parent == null) {
                return false;
            }
            Files.createDirectories(parent);
            tmp = parent.resolve(mirrorPath.getFileName().toString() + ".tmp");
            Files.write(tmp, bytes);
            try {
                Files.move(
                        tmp,
                        mirrorPath,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                return false;
            }
            return Files.isRegularFile(mirrorPath);
        } catch (IOException | RuntimeException e) {
            return false;
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best-effort tmp cleanup; the mirror result above already decided success.
                }
            }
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
