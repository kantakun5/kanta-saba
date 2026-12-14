package dev.fugu.qol;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * FuguQoL entry point (Wave 1a foundation skeleton).
 *
 * <p>Lifecycle: {@link #onLoad()} is the Stage A entry (100% static disk state for this
 * {@code load: STARTUP} plugin — open {@code qol.db}, persist the new boot row, emit the
 * boot-identity log line; world-facing Stage A {@code .mca} verification runs here only while
 * {@code Bukkit.getWorlds().isEmpty()}). {@link #onEnable()} is Stage B preparation (standalone
 * inventory scan, command registration); {@code intakeOpen} flips only {@code ServerLoadEvent}
 * completion. {@link #onDisable()} delegates to the single 5,000&nbsp;ms bounded database stop
 * ({@link QolDatabase#onDisable(boolean)}). No QoL SPI type is referenced in Wave 1a
 * (SPI wiring arrives in Wave 1b).
 */
public final class FuguQolPlugin extends JavaPlugin {

    private static final String PLUGIN_NAME = "FuguQoL";

    private QolDatabase database;
    private PlayerDatVerifier datVerifier;
    private ChunkActivationGuard chunkGuard;
    private QolConfig qolConfig;
    private QolStandaloneGuard standaloneGuard;
    private final QolStandaloneInventoryScanner inventoryScanner = new QolStandaloneInventoryScanner();

    private volatile boolean intakeOpen;
    private volatile boolean shuttingDown;
    private volatile boolean stageAComplete;
    private volatile boolean configValid = true;
    /** True when worlds were already loaded at plugin load, so static Stage A verification was skipped. */
    private volatile boolean staticVerificationSkipped;
    private final AtomicBoolean onLoadAttempted = new AtomicBoolean(false);
    private volatile String serverDirHash = "";

    @Override
    public void onLoad() {
        if (!onLoadAttempted.compareAndSet(false, true)) {
            getLogger().warning("FuguQoL onLoad の再入を拒否しました (Stage A は 1 回のみ実行します)");
            return;
        }
        long jvmStartMs = ManagementFactory.getRuntimeMXBean().getStartTime();
        try {
            if (!Files.exists(configPath())) {
                saveDefaultConfig();
            }
            // Strict disk load ONLY: the raw config.yml is read and parsed with syntax errors
            // propagated (never the reloadable in-memory config, which would silently fall back
            // to bundled defaults = every feature ON). Any syntax break, I/O failure or semantic
            // error shrinks fail-closed to allDisabled + intake closed.
            try {
                qolConfig = QolConfig.loadStrict(configPath());
                configValid = true;
            } catch (Exception ex) {
                configValid = false;
                qolConfig = QolConfig.allDisabled();
                intakeOpen = false;
                getLogger()
                        .log(
                                Level.SEVERE,
                                "config.yml の厳密パースに失敗したため全機能 OFF (休止) で縮退します: " + ex.getMessage(),
                                ex);
            }
            // Stage A: with load: STARTUP no world is loaded yet, so the disk is 100% static.
            boolean worldsEmpty = Bukkit.getWorlds() == null || Bukkit.getWorlds().isEmpty();
            datVerifier = new PlayerDatVerifier();
            chunkGuard = new ChunkActivationGuard();
            standaloneGuard = new QolStandaloneGuard();
            database = new QolDatabase(getDataFolder().toPath().resolve(QolDatabase.DB_FILE_NAME), getLogger());
            database.open();
            getLogger()
                    .info(
                            "[FUGU-BOOT-IDENTITY] plugin="
                                    + PLUGIN_NAME
                                    + " boot_id="
                                    + database.bootId()
                                    + " boot_gen="
                                    + database.bootGen()
                                    + " pid="
                                    + database.jvmPid()
                                    + " start_ms="
                                    + jvmStartMs);
            staticVerificationSkipped = !worldsEmpty;
            if (!worldsEmpty) {
                // Dynamic-reload style entry: static .mca reads are forbidden; pending world ops
                // are quarantined by the Stage A matrix in later waves instead of being guessed.
                // Stage B must never open intake in this state (see StageBListener).
                getLogger()
                        .warning("Stage A: worlds already loaded at plugin load; static .mca verification is skipped (fail-closed).");
            }
            stageAComplete = true;
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "FuguQoL Stage A 初期化に失敗しました", ex);
            stageAComplete = false;
        }
    }

    @Override
    public void onEnable() {
        // Stage A runs exactly once in onLoad(); onEnable never creates a second QolDatabase.
        // A failed/absent Stage A or a non-HEALTHY database is a fail-closed safe stop.
        if (!onLoadAttempted.get() || !stageAComplete || database == null || database.dbHealth() != QolDatabase.DbHealth.HEALTHY) {
            getLogger()
                    .severe(
                            "FuguQoL Stage A が完了していないか DB が HEALTHY ではありません (stageAComplete="
                                    + stageAComplete
                                    + ", dbHealth="
                                    + (database == null ? "null" : database.dbHealth())
                                    + ")。安全停止します。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            serverDirHash = computeServerDirHash(getServer().getPluginsFolder().toPath().getParent());
        } catch (Exception ex) {
            serverDirHash = "";
            getLogger().log(Level.WARNING, "FuguQoL server_dir_hash の計算に失敗しました", ex);
        }
        var qolCommand = getCommand("qol");
        if (qolCommand != null) {
            qolCommand.setExecutor(new QolCommandExecutor());
        }
        var chunkloaderCommand = getCommand("chunkloader");
        if (chunkloaderCommand != null) {
            chunkloaderCommand.setExecutor((sender, command, label, args) -> {
                sender.sendMessage("チャンクローダーは Wave 1b 以降で有効化されます (現在は基盤段階です)。");
                return true;
            });
        }
        var bedsCommand = getCommand("beds");
        if (bedsCommand != null) {
            bedsCommand.setExecutor((sender, command, label, args) -> {
                sender.sendMessage("ベッド履歴は Wave 1b 以降で有効化されます (現在は基盤段階です)。");
                return true;
            });
        }
        getServer().getPluginManager().registerEvents(new StageBListener(), this);

        // Stage B preparation: deployed-inventory vs live manager standalone decision (logged only
        // in Wave 1a; SPI registration arrives with the QoL SPI package in Wave 1b). The inventory
        // scan always consumes the 3-route --add-plugin extraction result (never assumes known).
        try {
            var addPluginArgs = resolveAddPluginArgs();
            var inventory =
                    inventoryScanner.scan(getServer().getPluginsFolder().toPath(), addPluginArgs.paths(), addPluginArgs.known());
            List<String> loaded = new ArrayList<>();
            for (var plugin : getServer().getPluginManager().getPlugins()) {
                loaded.add(plugin.getName());
            }
            var decision = standaloneGuard.evaluate(inventory, loaded);
            getLogger().info("FuguQoL standalone 判定: safe=" + decision.standaloneSafe() + " (" + decision.reason() + ")");
        } catch (RuntimeException ex) {
            getLogger().log(Level.WARNING, "FuguQoL 配備インベントリ走査に失敗しました (UNKNOWN として扱います)", ex);
        }
    }

    @Override
    public void onDisable() {
        shuttingDown = true;
        intakeOpen = false;
        if (database != null) {
            boolean cleanEligible = configValid && database.dbHealth() == QolDatabase.DbHealth.HEALTHY;
            database.onDisable(cleanEligible);
        }
    }

    public boolean isIntakeOpen() {
        // Live health gate: even after Stage B opened intake, a database that later degrades
        // (or an invalid config / skipped static verification / shutdown) closes intake at once.
        return intakeOpen
                && !shuttingDown
                && configValid
                && !staticVerificationSkipped
                && database != null
                && database.dbHealth() == QolDatabase.DbHealth.HEALTHY;
    }

    public boolean isStaticVerificationSkipped() {
        return staticVerificationSkipped;
    }

    public boolean isConfigValid() {
        return configValid;
    }

    /** Raw {@code config.yml} on disk — the only config source (see {@link QolConfig#loadStrict(Path)}). */
    private Path configPath() {
        return getDataFolder().toPath().resolve("config.yml");
    }

    public QolDatabase database() {
        return database;
    }

    public PlayerDatVerifier datVerifier() {
        return datVerifier;
    }

    public ChunkActivationGuard chunkGuard() {
        return chunkGuard;
    }

    public QolConfig qolConfig() {
        return qolConfig;
    }

    public QolStandaloneGuard standaloneGuard() {
        return standaloneGuard;
    }

    /**
     * 3-route {@code --add-plugin} extraction (§0/§1.6 layer 1): process arguments, then the raw
     * command line (Windows tokenization), then {@code sun.java.command}. Any route failure or
     * unclosed quote yields {@code known=false} so inventory callers fail closed to UNKNOWN.
     */
    static QolStandaloneInventoryScanner.AddPluginArgs resolveAddPluginArgs() {
        try {
            Optional<String[]> arguments = ProcessHandle.current().info().arguments();
            if (arguments.isPresent()) {
                return QolStandaloneInventoryScanner.extractAddPluginArgs(Arrays.asList(arguments.get()));
            }
            Optional<String> commandLine = ProcessHandle.current().info().commandLine();
            if (commandLine.isPresent()) {
                Optional<List<String>> tokens = QolStandaloneInventoryScanner.tokenizeCommandLine(commandLine.get());
                if (tokens.isEmpty()) {
                    return new QolStandaloneInventoryScanner.AddPluginArgs(false, List.of());
                }
                return QolStandaloneInventoryScanner.extractAddPluginArgs(tokens.get());
            }
            String sunJavaCommand = System.getProperty("sun.java.command");
            if (sunJavaCommand != null && !sunJavaCommand.isBlank()) {
                Optional<List<String>> tokens = QolStandaloneInventoryScanner.tokenizeCommandLine(sunJavaCommand);
                if (tokens.isEmpty()) {
                    return new QolStandaloneInventoryScanner.AddPluginArgs(false, List.of());
                }
                return QolStandaloneInventoryScanner.extractAddPluginArgs(tokens.get());
            }
        } catch (RuntimeException ex) {
            // Fall through to unknown: never assert NOT_INSTALLED from a failed extraction.
        }
        return new QolStandaloneInventoryScanner.AddPluginArgs(false, List.of());
    }

    /**
     * Frozen-set {@code server_dir_hash} (§2.3 normative definition): SHA-256 over the lower-cased
     * real server-dir path plus, for each {@code plugins/*.jar} sorted by lower-cased filename,
     * {@code "<filename>:<sizeBytes>:<sha256HexLower>\n"}.
     */
    static String computeServerDirHash(Path serverDir) throws Exception {
        Path realDir =
                serverDir == null
                        ? Path.of(System.getProperty("user.dir")).toRealPath()
                        : serverDir.toAbsolutePath().normalize().toRealPath();
        StringBuilder canonical =
                new StringBuilder(realDir.toString().toLowerCase(Locale.ROOT).replace('\\', '/')).append('\n');
        Path pluginsDir = realDir.resolve("plugins");
        List<Path> jars = new ArrayList<>();
        if (Files.isDirectory(pluginsDir)) {
            try (var stream = Files.list(pluginsDir)) {
                stream.filter(
                                path ->
                                        Files.isRegularFile(path)
                                                && path.getFileName() != null
                                                && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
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
                    .append(QolDatabase.sha256Hex(jar))
                    .append('\n');
        }
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(canonical.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            hex.append(String.format(Locale.ROOT, "%02x", b));
        }
        return hex.toString();
    }

    private final class StageBListener implements Listener {
        @EventHandler
        public void onServerLoad(ServerLoadEvent event) {
            // Only the initial STARTUP load may open intake; a RELOAD-type load (dynamic
            // re-enable) never does, and neither does a load where static Stage A verification
            // was skipped because worlds were already present.
            if (event == null || event.getType() != ServerLoadEvent.LoadType.STARTUP) {
                intakeOpen = false;
                getLogger()
                        .warning(
                                "FuguQoL Stage B: ServerLoadEvent type="
                                        + (event == null ? "null-event" : String.valueOf(event.getType()))
                                        + " のため受付を開放しません (STARTUP のみ対象)");
                return;
            }
            boolean healthy = database != null && database.dbHealth() == QolDatabase.DbHealth.HEALTHY;
            if (shuttingDown || !stageAComplete || !configValid || staticVerificationSkipped || !healthy) {
                intakeOpen = false;
                getLogger()
                        .warning(
                                "FuguQoL Stage B: 受付開放条件を満たさないため休止を継続します (stageAComplete="
                                        + stageAComplete
                                        + ", configValid="
                                        + configValid
                                        + ", staticVerificationSkipped="
                                        + staticVerificationSkipped
                                        + ", dbHealth="
                                        + (database == null ? "null" : database.dbHealth())
                                        + ")");
                return;
            }
            intakeOpen = true;
            getLogger().info("FuguQoL Stage B 完了: 受付を開始しました (boot_gen=" + database.bootGen() + ")");
        }
    }

    private final class QolCommandExecutor implements CommandExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (args.length == 0) {
                sender.sendMessage("§e/qol §7- 診断: /qol diag metrics | /qol diag identity | 再読込: /qol reload");
                return true;
            }
            String sub = args[0].toLowerCase(Locale.ROOT);
            if ("diag".equals(sub) && args.length >= 2) {
                if (!isConsoleOrOp(sender)) {
                    sender.sendMessage("§c診断コマンドはコンソールまたは OP のみ使用できます。");
                    return true;
                }
                if ("metrics".equals(args[1].toLowerCase(Locale.ROOT))) {
                    sendMetrics(sender);
                    return true;
                }
                if ("identity".equals(args[1].toLowerCase(Locale.ROOT))) {
                    sendIdentity(sender);
                    return true;
                }
                sender.sendMessage("§c/qol diag metrics または /qol diag identity を指定してください。");
                return true;
            }
            if ("reload".equals(sub)) {
                if (!sender.hasPermission("fugu.qol.reload") && !sender.isOp()) {
                    sender.sendMessage("§c再読込には OP 権限が必要です。");
                    return true;
                }
                // Same strict disk load as onLoad: syntax break / I/O failure / semantic error
                // all shrink fail-closed (allDisabled + intake closed) instead of silently
                // falling back to bundled defaults with every feature ON.
                try {
                    qolConfig = QolConfig.loadStrict(configPath());
                    configValid = true;
                    sender.sendMessage("§aFuguQoL の設定を再読込しました。");
                } catch (Exception ex) {
                    configValid = false;
                    qolConfig = QolConfig.allDisabled();
                    intakeOpen = false;
                    String detail = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                    sender.sendMessage("§c設定の再読込に失敗しました (全機能 OFF 休止へ縮退): " + detail);
                }
                return true;
            }
            sender.sendMessage("§e/qol §7- 診断: /qol diag metrics | /qol diag identity | 再読込: /qol reload");
            return true;
        }

        private boolean isConsoleOrOp(CommandSender sender) {
            return sender instanceof org.bukkit.command.ConsoleCommandSender || sender.isOp() || sender.hasPermission("fugu.qol.diag");
        }

        private void sendMetrics(CommandSender sender) {
            if (database == null) {
                sender.sendMessage("{\"error\":\"database_not_initialized\"}");
                return;
            }
            var m = database.metrics();
            var dat = datVerifier == null ? null : datVerifier.metrics();
            String json =
                    "{"
                            + "\"tx_count\":" + m.txCount()
                            + ",\"queue_depth\":" + m.queueDepth()
                            + ",\"write_p95_ms\":" + format(m.writeP95Ms())
                            + ",\"write_max_ms\":" + format(m.writeMaxMs())
                            + ",\"tx_p95_ms\":" + format(m.txP95Ms())
                            + ",\"tx_max_ms\":" + format(m.txMaxMs())
                            + ",\"dat_save_write_p95_ms\":" + format(dat == null ? 0 : dat.datSaveWriteP95Ms())
                            + ",\"dat_save_write_max_ms\":" + format(dat == null ? 0 : dat.datSaveWriteMaxMs())
                            + ",\"dat_snapshot_read_p95_ms\":" + format(dat == null ? 0 : dat.datSnapshotReadP95Ms())
                            + ",\"dat_snapshot_read_max_ms\":" + format(dat == null ? 0 : dat.datSnapshotReadMaxMs())
                            + ",\"active_loader_tickets\":" + (chunkGuard == null ? 0 : chunkGuard.activeLoaderTickets())
                            + ",\"activating_ticketed_count\":" + (chunkGuard == null ? 0 : chunkGuard.activatingTicketedCount())
                            + ",\"activating_pending_async_count\":" + (chunkGuard == null ? 0 : chunkGuard.activatingPendingAsyncCount())
                            + ",\"actual_plugin_tickets\":" + (chunkGuard == null ? 0 : chunkGuard.actualPluginTickets())
                            + ",\"peak_active_loader_tickets\":" + (chunkGuard == null ? 0 : chunkGuard.peakActiveLoaderTickets())
                            + ",\"peak_actual_plugin_tickets\":" + (chunkGuard == null ? 0 : chunkGuard.peakActualPluginTickets())
                            + ",\"creeper_new_chunk_load_count\":0"
                            + ",\"creeper_populate_event_count\":0"
                            + ",\"creeper_non_main_thread_event_count\":0"
                            + ",\"creeper_sealed_chunk_count\":0"
                            + ",\"db_health\":\"" + m.dbHealth().name().toLowerCase(Locale.ROOT) + "\""
                            + "}";
            sender.sendMessage(json);
        }

        private void sendIdentity(CommandSender sender) {
            String bootId = database == null ? "" : database.bootId();
            long bootGen = database == null ? 0 : database.bootGen();
            long pid = database == null ? 0 : database.jvmPid();
            long startMs = database == null ? 0 : database.jvmStartMs();
            String sqliteSource = database == null ? "unknown" : database.sqliteCodeSource();
            boolean standalone = standaloneGuard != null && standaloneGuard.isStandaloneSafe();
            int currentTick;
            try {
                currentTick = Bukkit.getServer().getCurrentTick();
            } catch (RuntimeException ex) {
                currentTick = -1;
            }
            String json =
                    "{"
                            + "\"plugin\":\"FuguQoL\""
                            + ",\"boot_id\":\"" + escape(bootId) + "\""
                            + ",\"boot_gen\":" + bootGen
                            + ",\"pid\":" + pid
                            + ",\"process_start_ms\":" + startMs
                            + ",\"server_dir_hash\":\"" + escape(serverDirHash) + "\""
                            + ",\"sqlite_code_source\":\"" + escape(sqliteSource) + "\""
                            + ",\"standalone_safe\":" + standalone
                            + ",\"current_tick\":" + currentTick
                            + ",\"spi_matrix\":[]"
                            + "}";
            sender.sendMessage(json);
        }

        private String format(double value) {
            if (!Double.isFinite(value)) {
                return "0";
            }
            return String.format(Locale.ROOT, "%.3f", value);
        }

        private String escape(String value) {
            return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
        }
    }
}
