package dev.fugu.enchant;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Read-only diagnostics for FuguEnchantBridge (B-243a sections 2.3/R11/R13): {@code
 * /enchantbridge diag identity} (same JSON schema as {@code /qol diag identity}, including the
 * 3-contract SPI matrix, computed under call-site {@code catch (LinkageError)}) and {@code
 * /enchantbridge diag perf} (a fixed 1,200-tick O(1) ring buffer fed by {@link ServerTickEndEvent}).
 * Works identically with FuguQoL present or absent.
 */
public final class EnchantDiagCommand implements CommandExecutor, TabCompleter, Listener {
    public static final int RING_CAPACITY = 1200;

    private final JavaPlugin plugin;
    private final MendingOpsStore mendingStore;
    private final EnchantActionGuardHelper guardHelper;
    private final double[] durationsMs = new double[RING_CAPACITY];
    private final long[] tickNumbers = new long[RING_CAPACITY];
    private final long[] timestampsMs = new long[RING_CAPACITY];
    private volatile int writeIndex = 0;
    private volatile int filled = 0;
    private volatile long currentTick = 0L;
    private volatile String sqliteCodeSourceCache;
    /** Frozen at construction (startup) so identity output never changes mid-run. */
    private final String frozenServerDirHash;

    public EnchantDiagCommand(
            JavaPlugin plugin, MendingOpsStore mendingStore, EnchantActionGuardHelper guardHelper) {
        this(plugin, mendingStore, guardHelper, null);
    }

    EnchantDiagCommand(
            JavaPlugin plugin,
            MendingOpsStore mendingStore,
            EnchantActionGuardHelper guardHelper,
            String frozenServerDirHash) {
        this.plugin = plugin;
        this.mendingStore = mendingStore;
        this.guardHelper = guardHelper;
        if (frozenServerDirHash != null) {
            this.frozenServerDirHash = frozenServerDirHash;
        } else {
            String hash;
            try {
                hash = computeServerDirHash(pluginsFolderParent());
            } catch (Exception e) {
                hash = "";
            }
            this.frozenServerDirHash = hash;
        }
    }

    /** Startup-frozen {@code server_dir_hash} used by every identity response from this instance. */
    public String frozenServerDirHash() {
        return frozenServerDirHash;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServerTickEnd(ServerTickEndEvent event) {
        int index = writeIndex;
        durationsMs[index] = event.getTickDuration();
        tickNumbers[index] = event.getTickNumber();
        timestampsMs[index] = System.currentTimeMillis();
        writeIndex = (index + 1) % RING_CAPACITY;
        if (filled < RING_CAPACITY) {
            filled++;
        }
        currentTick = event.getTickNumber();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!isAuthorized(sender)) {
            sender.sendMessage("console/OP only");
            return true;
        }
        if (args.length < 2 || !"diag".equals(args[0])) {
            sender.sendMessage("usage: /" + label + " diag <identity|perf>");
            return true;
        }
        if ("identity".equals(args[1])) {
            sender.sendMessage(identityJson());
        } else if ("perf".equals(args[1])) {
            sender.sendMessage(perfJson());
        } else {
            sender.sendMessage("usage: /" + label + " diag <identity|perf>");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!isAuthorized(sender)) {
            return List.of();
        }
        if (args.length == 1) {
            return filter(List.of("diag"), args[0]);
        }
        if (args.length == 2 && "diag".equals(args[0])) {
            return filter(List.of("identity", "perf"), args[1]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String option : options) {
            if (option.startsWith(lower)) {
                out.add(option);
            }
        }
        return out;
    }

    private boolean isAuthorized(CommandSender sender) {
        return sender instanceof ConsoleCommandSender
                || sender.isOp()
                || sender.hasPermission("fugu.enchant.admin");
    }

    /** Identity JSON (boot/sqlite/SPI matrix) — mirrors the QoL schema exactly. */
    public String identityJson() {
        String bootId = mendingStore == null ? "" : nullToEmpty(mendingStore.bootId());
        long bootGen = mendingStore == null ? 0L : mendingStore.bootGen();
        long pid = ProcessHandle.current().pid();
        long startMs = ManagementFactory.getRuntimeMXBean().getStartTime();
        String serverDirHash = frozenServerDirHash;
        String spiMatrix;
        try {
            spiMatrix = guardHelper == null ? "[]" : guardHelper.spiMatrixJson();
        } catch (LinkageError e) {
            spiMatrix = "[]";
        }
        long tick;
        try {
            tick = Bukkit.getServer().getCurrentTick();
        } catch (RuntimeException | LinkageError e) {
            tick = currentTick;
        }
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"boot_id\":\"").append(escapeJson(bootId)).append('"');
        sb.append(",\"boot_gen\":").append(bootGen);
        sb.append(",\"pid\":").append(pid);
        sb.append(",\"process_start_ms\":").append(startMs);
        sb.append(",\"server_dir_hash\":\"").append(escapeJson(serverDirHash)).append('"');
        sb.append(",\"sqlite_code_source\":\"").append(escapeJson(sqliteCodeSource())).append('"');
        sb.append(",\"current_tick\":").append(tick);
        sb.append(",\"spi_matrix\":").append(spiMatrix == null || spiMatrix.isBlank() ? "[]" : spiMatrix);
        return sb.append('}').toString();
    }

    /** Perf JSON over the last {@value #RING_CAPACITY} ticks. */
    public String perfJson() {
        int window = filled;
        List<Double> values = new ArrayList<>(window);
        long firstTs = 0L;
        long lastTs = 0L;
        if (window > 0) {
            int start = (writeIndex - window + RING_CAPACITY) % RING_CAPACITY;
            firstTs = timestampsMs[start];
            for (int i = 0; i < window; i++) {
                int idx = (start + i) % RING_CAPACITY;
                values.add(durationsMs[idx]);
                lastTs = timestampsMs[idx];
            }
        }
        double avg = 0.0;
        double p95 = 0.0;
        if (!values.isEmpty()) {
            double sum = 0.0;
            for (double v : values) {
                sum += v;
            }
            avg = sum / values.size();
            List<Double> sorted = new ArrayList<>(values);
            sorted.sort(Double::compare);
            int index = (int) Math.ceil(0.95 * sorted.size()) - 1;
            p95 = sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
        }
        long wallMs = window > 0 ? Math.max(0L, lastTs - firstTs) : 0L;
        double tps = wallMs > 0 ? Math.min(20.0, window * 1000.0 / (double) wallMs) : 0.0;
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"current_tick\":").append(currentTick);
        sb.append(",\"window_ticks\":").append(window);
        sb.append(",\"wall_elapsed_ms\":").append(wallMs);
        sb.append(",\"avg_mspt\":").append(formatNumber(avg));
        sb.append(",\"p95_mspt\":").append(formatNumber(p95));
        sb.append(",\"tps_from_window\":").append(formatNumber(tps));
        return sb.append('}').toString();
    }

    private Path pluginsFolderParent() {
        try {
            java.io.File folder = Bukkit.getPluginsFolder();
            if (folder != null) {
                Path parent = folder.toPath().getParent();
                if (parent != null) {
                    return parent;
                }
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        return Path.of(System.getProperty("user.dir"));
    }

    /** Frozen-set hash (section 2.3 normative definition; identical to the QoL computation). */
    static String computeServerDirHash(Path serverDir) throws Exception {
        Path realDir =
                serverDir == null
                        ? Path.of(System.getProperty("user.dir")).toRealPath()
                        : serverDir.toAbsolutePath().normalize().toRealPath();
        StringBuilder canonical =
                new StringBuilder(realDir.toString().toLowerCase(Locale.ROOT).replace('\\', '/'))
                        .append('\n');
        Path pluginsDir = realDir.resolve("plugins");
        List<Path> jars = new ArrayList<>();
        if (Files.isDirectory(pluginsDir)) {
            try (var stream = Files.list(pluginsDir)) {
                stream.filter(
                                path ->
                                        Files.isRegularFile(path)
                                                && path.getFileName() != null
                                                && path.getFileName()
                                                        .toString()
                                                        .toLowerCase(Locale.ROOT)
                                                        .endsWith(".jar"))
                        .forEach(jars::add);
            }
        }
        jars.sort(
                Comparator.comparing((Path path) -> path.getFileName().toString().toLowerCase(Locale.ROOT))
                        .thenComparing(path -> path.getFileName().toString()));
        for (Path jar : jars) {
            canonical
                    .append(jar.getFileName())
                    .append(':')
                    .append(Files.size(jar))
                    .append(':')
                    .append(sha256Hex(jar))
                    .append('\n');
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            hex.append(String.format(Locale.ROOT, "%02x", b));
        }
        return hex.toString();
    }

    /** Structured boot-identity log line (section 2.3): emitted once, right after runtime-meta commit. */
    public static void logBootIdentity(Logger logger, MendingOpsStore store) {
        if (logger == null || store == null) {
            return;
        }
        logger.info(
                "[FUGU-BOOT-IDENTITY] plugin=FuguEnchantBridge boot_id="
                        + store.bootId()
                        + " boot_gen="
                        + store.bootGen()
                        + " pid="
                        + store.jvmPid()
                        + " start_ms="
                        + store.processStartMs());
    }

    String sqliteCodeSource() {
        String cached = sqliteCodeSourceCache;
        if (cached != null) {
            return cached;
        }
        String computed;
        try {
            Class<?> jdbcClass = Class.forName("org.sqlite.JDBC", false, EnchantDiagCommand.class.getClassLoader());
            var protectionDomain = jdbcClass.getProtectionDomain();
            var codeSource = protectionDomain == null ? null : protectionDomain.getCodeSource();
            URL location = codeSource == null ? null : codeSource.getLocation();
            if (location == null) {
                computed = "unknown";
            } else {
                String base = location.toString();
                try {
                    Path jar = Path.of(location.toURI());
                    computed = Files.isRegularFile(jar) ? base + "#sha256=" + sha256Hex(jar) : base;
                } catch (Exception ignored) {
                    computed = base;
                }
            }
        } catch (Throwable ex) {
            computed = "unknown";
        }
        sqliteCodeSourceCache = computed;
        return computed;
    }

    static String sha256Hex(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    if (read > 0) {
                        digest.update(buffer, 0, read);
                    }
                }
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) {
                hex.append(String.format(Locale.ROOT, "%02x", b));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static String formatNumber(double value) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        return String.format(Locale.ROOT, "%.3f", value);
    }

    static String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
