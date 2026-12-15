package dev.fugu.blocks.harness.preflight;

import java.io.File;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeMap;
import java.util.logging.Level;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteErrorCode;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-233b P1-PREFLIGHT Lane V measurement probe (isolated empty world only).
 *
 * <p>Runs once on the main thread shortly after enable, measures the live
 * Paper world/chunk-PDC/region-save behaviour required by the preflight
 * plan, and writes a strict canonical {@code probe-report.json} (UTF-8, no
 * BOM, temp-file then rename) into the directory named by system property
 * or environment variable {@code fugu.preflight.probe.dir} (falling back to
 * the plugin data folder). It never shuts the server down: the orchestrator
 * stops the process with the {@code stop} command after reading the report.
 */
public final class PreflightProbePlugin extends JavaPlugin {

    private static final String PROBE_DIR_PROPERTY = "fugu.preflight.probe.dir";
    private static final String REPORT_FILE = "probe-report.json";
    private static final String BASELINE_REPORT_FILE = "baseline-probe-report.json";
    private static final String BASELINE_MODE_PROPERTY = "fugu.baseline.mode";
    private static final String LIVE_DB_PROPERTY = "fugu.core.live.db";
    private static final String INSPECTION_COPY_PROPERTY = "fugu.core.inspection.copy";
    private static final int MAX_PART_BYTES = 32_768;
    private static final int MAX_PARTS = 32;
    private static final int MAX_INDEX_JSON_BYTES = 1_024;
    private static final String EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    // Paper region/chunk writes are asynchronous; poll briefly (isolated probe
    // only, server is never stopped by this plugin) until the on-disk region
    // snapshot is stable across two consecutive polls.
    private static final long REGION_WAIT_TIMEOUT_MS = 10_000L;
    private static final long REGION_POLL_MS = 150L;

    @Override
    public void onEnable() {
        if (Boolean.parseBoolean(System.getProperty(BASELINE_MODE_PROPERTY))) {
            enableBaselineMode();
            return;
        }
        getLogger().info("FuguBlocksPreflightProbe: scheduling live measurement (30 ticks)");
        getServer().getScheduler().runTaskLater(this, () -> {
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", "b233b-preflight-probe/v1");
            report.put("errors", new ArrayList<>());
            try {
                runProbe(report);
                report.put("completed", Boolean.TRUE);
                writeReport(report);
                getLogger().info("probe-report.json written: completed=true");
            } catch (Throwable ex) {
                report.put("completed", Boolean.FALSE);
                report.put("error", describe(ex));
                List<Object> errors = new ArrayList<>();
                errors.add(ex.getClass().getName() + ": " + ex.getMessage());
                report.put("errors", errors);
                getLogger().log(Level.SEVERE,
                        "preflight probe failed; writing completed=false probe-report.json", ex);
                try {
                    writeReport(report);
                } catch (Throwable writeEx) {
                    getLogger().log(Level.SEVERE,
                            "failed to write error probe-report.json", writeEx);
                }
            }
        }, 30L);
    }

    /**
     * B-233b BASELINE-INIT-EMPTY mode: make the single consistent Core
     * inspection copy synchronously in onEnable (this probe loads before
     * FuguBlocks via plugin.yml loadbefore, and depends on FuguCore, so
     * FuguCore is already initialised), never touch world/blocks/chunks,
     * then write baseline-probe-report.json ~30 ticks later.
     */
    private void enableBaselineMode() {
        BaselineCopyState state = new BaselineCopyState();
        try {
            performBaselineCopy(state);
        } catch (Throwable ex) {
            if (state.originalAfter == null && state.originalDbPath != null
                    && state.originalBefore != null) {
                try {
                    state.originalAfter = identities(Path.of(state.originalDbPath));
                    // db/wal only; "-shm" excluded (see dbAndWalUnchanged).
                    state.originalSidecarsUnchanged =
                            dbAndWalUnchanged(state.originalBefore, state.originalAfter);
                } catch (Throwable ignored) {
                    // Report still written with empty after-identities below.
                }
            }
            state.errors.add(ex.getClass().getName() + ": " + ex.getMessage());
            getLogger().log(Level.SEVERE,
                    "baseline inspection-copy failed; report will be completed=false", ex);
        }
        getLogger().info("FuguBlocksPreflightProbe: baseline mode scheduling report (30 ticks)");
        getServer().getScheduler().runTaskLater(this, () -> {
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", "b233b-baseline-probe/v1");
            report.put("completed", Boolean.FALSE);
            List<Object> errors = new ArrayList<>(state.errors);
            report.put("errors", errors);
            try {
                fillBaselineReport(report, state, errors);
                report.put("completed", Boolean.valueOf(errors.isEmpty()));
            } catch (Throwable ex) {
                errors.add(ex.getClass().getName() + ": " + ex.getMessage());
                report.put("completed", Boolean.FALSE);
                report.put("errors", errors);
                getLogger().log(Level.SEVERE,
                        "baseline probe failed; writing completed=false baseline-probe-report.json", ex);
            }
            try {
                writeNamedReport(report, BASELINE_REPORT_FILE, "baseline-probe-");
                getLogger().info("baseline-probe-report.json written: completed="
                        + report.get("completed"));
            } catch (Throwable writeEx) {
                getLogger().log(Level.SEVERE,
                        "failed to write baseline-probe-report.json", writeEx);
            }
        }, 30L);
    }

    private void fillBaselineReport(
            Map<String, Object> report, BaselineCopyState state, List<Object> errors) throws Exception {
        report.put("paperVersion", Bukkit.getVersion());
        report.put("bukkitVersion", Bukkit.getBukkitVersion());
        report.put("onlineMode", Boolean.valueOf(Bukkit.getOnlineMode()));
        report.put("dataVersion", Integer.valueOf(Bukkit.getUnsafe().getDataVersion()));

        Map<String, Object> worldInfo = new LinkedHashMap<>();
        if (Bukkit.getWorlds().isEmpty()) {
            errors.add("no world loaded");
            worldInfo.put("name", null);
            worldInfo.put("uuid", null);
            worldInfo.put("key", null);
            worldInfo.put("folder", null);
            worldInfo.put("root", null);
            worldInfo.put("playersDataDir", null);
            worldInfo.put("playersDataDirExists", Boolean.FALSE);
            worldInfo.put("minHeight", null);
            worldInfo.put("maxHeight", null);
        } else {
            World world = Bukkit.getWorlds().get(0);
            Path folderPath = world.getWorldFolder().toPath().toAbsolutePath().normalize();
            Path rootPath = Bukkit.getWorldContainer().toPath().resolve(world.getName())
                    .toAbsolutePath().normalize();
            Path playersDataDirPath = rootPath.resolve("players").resolve("data")
                    .toAbsolutePath().normalize();
            worldInfo.put("name", world.getName());
            worldInfo.put("uuid", world.getUID().toString().toLowerCase(Locale.ROOT));
            worldInfo.put("key", world.getKey().toString());
            worldInfo.put("folder", folderPath.toString());
            worldInfo.put("root", rootPath.toString());
            worldInfo.put("playersDataDir", playersDataDirPath.toString());
            worldInfo.put("playersDataDirExists", Boolean.valueOf(Files.exists(playersDataDirPath)));
            worldInfo.put("minHeight", Integer.valueOf(world.getMinHeight()));
            worldInfo.put("maxHeight", Integer.valueOf(world.getMaxHeight()));
        }
        report.put("world", worldInfo);

        Map<String, Object> copyInfo = new LinkedHashMap<>();
        copyInfo.put("method", state.method);
        copyInfo.put("copyPath", state.copyPath);
        copyInfo.put("copySha256", state.copySha256);
        copyInfo.put("copySize", state.copySize);
        copyInfo.put("originalDbPath", state.originalDbPath);
        copyInfo.put("originalBefore", state.originalBefore != null
                ? state.originalBefore : emptyIdentities());
        copyInfo.put("originalAfter", state.originalAfter != null
                ? state.originalAfter : emptyIdentities());
        copyInfo.put("originalSidecarsUnchanged",
                Boolean.valueOf(state.originalSidecarsUnchanged));
        copyInfo.put("copyQuickCheck", state.copyQuickCheck);
        copyInfo.put("tableCount", state.tableCount);
        copyInfo.put("schemaHistoryRows", state.schemaHistoryRows);
        report.put("coreInspectionCopy", copyInfo);

        boolean coreEnabled = isPluginEnabled("FuguCore");
        boolean blocksEnabled = isPluginEnabled("FuguBlocks");
        boolean probeEnabled = isEnabled();
        Map<String, Object> plugins = new LinkedHashMap<>();
        plugins.put("fuguCoreEnabled", Boolean.valueOf(coreEnabled));
        plugins.put("fuguBlocksEnabled", Boolean.valueOf(blocksEnabled));
        plugins.put("probeEnabled", Boolean.valueOf(probeEnabled));
        report.put("plugins", plugins);
        if (!coreEnabled || !blocksEnabled || !probeEnabled) {
            errors.add("expected plugins not enabled at report time: fuguCoreEnabled="
                    + coreEnabled + ", fuguBlocksEnabled=" + blocksEnabled
                    + ", probeEnabled=" + probeEnabled);
        }
        report.put("errors", errors);
    }

    private static boolean isPluginEnabled(String name) {
        org.bukkit.plugin.Plugin plugin = Bukkit.getPluginManager().getPlugin(name);
        return plugin != null && plugin.isEnabled();
    }

    private void performBaselineCopy(BaselineCopyState state) throws Exception {
        String liveValue = System.getProperty(LIVE_DB_PROPERTY);
        String copyValue = System.getProperty(INSPECTION_COPY_PROPERTY);
        if (liveValue == null || liveValue.isBlank()
                || copyValue == null || copyValue.isBlank()) {
            throw new IllegalStateException(
                    LIVE_DB_PROPERTY + " and " + INSPECTION_COPY_PROPERTY
                            + " system properties are required in baseline mode");
        }
        Path livePath = Path.of(liveValue).toAbsolutePath().normalize();
        Path copyPath = Path.of(copyValue).toAbsolutePath().normalize();
        state.originalDbPath = livePath.toString();
        state.copyPath = copyPath.toString();

        if (!Files.exists(livePath, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(livePath)
                || !Files.isRegularFile(livePath, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException(
                    "live Core DB must exist as a regular non-symlink file: " + livePath);
        }
        if (Files.exists(copyPath, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(copyPath)) {
            throw new IllegalStateException("inspection copy path already exists: " + copyPath);
        }
        Path copyParent = copyPath.getParent();
        if (copyParent != null) {
            Files.createDirectories(copyParent);
        }

        state.originalBefore = identities(livePath);
        try {
            backupLiveDb(state, livePath, copyPath);
        } catch (Throwable ex) {
            deleteQuietly(copyPath);
            deleteQuietly(sidecarPath(copyPath, "-wal"));
            deleteQuietly(sidecarPath(copyPath, "-shm"));
            throw ex;
        }
        state.originalAfter = identities(livePath);
        // Compare only "db" and "wal" (see dbAndWalUnchanged): the live "-shm"
        // file is excluded here but still recorded in originalBefore/After.
        state.originalSidecarsUnchanged =
                dbAndWalUnchanged(state.originalBefore, state.originalAfter);
        if (!state.originalSidecarsUnchanged) {
            throw new IllegalStateException(
                    "original Core DB sidecars changed during inspection-copy backup");
        }
        // backupLiveDb has verified SQLITE_OK; explicitly require a non-empty
        // regular copy file before verifyCopy() opens it.
        if (!Files.isRegularFile(copyPath, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(copyPath)
                || Files.size(copyPath) <= 0L) {
            throw new IllegalStateException(
                    "inspection copy missing or empty after sqlite backup: " + copyPath);
        }
        verifyCopy(state, copyPath);
        state.copySize = Long.valueOf(Files.size(copyPath));
        state.copySha256 = sha256Hex(copyPath);
        state.copySucceeded = true;
    }

    private static void backupLiveDb(BaselineCopyState state, Path livePath, Path copyPath)
            throws Exception {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setBusyTimeout(5000);
        Properties props = config.toProperties();
        String url = "jdbc:sqlite:" + livePath.toString();
        try (Connection connection = java.sql.DriverManager.getConnection(url, props)) {
            int rc = ((SQLiteConnection) connection).getDatabase()
                    .backup("main", copyPath.toString(), null);
            if (rc != SQLiteErrorCode.SQLITE_OK.code) {
                throw new IllegalStateException(
                        "sqlite backup returned non-OK code: " + rc);
            }
        }
        // backup() returned SQLITE_OK above; the destination must now exist
        // as a non-empty regular file before verifyCopy() opens it.
        if (!Files.isRegularFile(copyPath, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(copyPath)
                || Files.size(copyPath) <= 0L) {
            throw new IllegalStateException(
                    "inspection copy missing or empty after sqlite backup: " + copyPath);
        }
        state.method = "sqlite-jdbc-backup";
    }

    private static void verifyCopy(BaselineCopyState state, Path copyPath) throws Exception {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setBusyTimeout(5000);
        Properties props = config.toProperties();
        String url = "jdbc:sqlite:" + copyPath.toString();
        try (Connection connection = java.sql.DriverManager.getConnection(url, props);
                PreparedStatement quick = connection.prepareStatement("PRAGMA quick_check(1)");
                ResultSet quickRs = quick.executeQuery()) {
            if (!quickRs.next()) {
                throw new IllegalStateException("copy quick_check returned no row");
            }
            state.copyQuickCheck = quickRs.getString(1);
            if (!"ok".equals(state.copyQuickCheck)) {
                throw new IllegalStateException(
                        "copy quick_check is not ok: " + state.copyQuickCheck);
            }
        }
        try (Connection connection = java.sql.DriverManager.getConnection(url, props);
                PreparedStatement tables = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type='table'"
                                + " AND name NOT LIKE 'sqlite_%'");
                ResultSet tablesRs = tables.executeQuery()) {
            if (tablesRs.next()) {
                state.tableCount = Long.valueOf(tablesRs.getLong(1));
            }
        }
        try (Connection connection = java.sql.DriverManager.getConnection(url, props);
                PreparedStatement history = connection.prepareStatement(
                        "SELECT COUNT(*) FROM schema_history");
                ResultSet historyRs = history.executeQuery()) {
            if (historyRs.next()) {
                state.schemaHistoryRows = Long.valueOf(historyRs.getLong(1));
            }
        }
    }

    private static Path sidecarPath(Path dbPath, String suffix) {
        return dbPath.resolveSibling(dbPath.getFileName().toString() + suffix);
    }

    private static Map<String, Object> identities(Path livePath) throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("db", identity(livePath));
        result.put("wal", identity(sidecarPath(livePath, "-wal")));
        result.put("shm", identity(sidecarPath(livePath, "-shm")));
        return result;
    }

    /**
     * Compares only the "db" and "wal" identity maps (exists/size/mtime/sha256)
     * for {@code originalSidecarsUnchanged}. The live "-shm" file is deliberately
     * excluded: even our own read-only WAL open can update shared-memory read
     * marks in "-shm", so requiring "-shm" unchanged would fail spuriously. The
     * "-shm" identity is still recorded in originalBefore/originalAfter for audit.
     */
    private static boolean dbAndWalUnchanged(
            Map<String, Object> before, Map<String, Object> after) {
        if (before == null || after == null) {
            return false;
        }
        return Objects.equals(before.get("db"), after.get("db"))
                && Objects.equals(before.get("wal"), after.get("wal"));
    }

    private static Map<String, Object> emptyIdentities() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("db", emptyIdentity());
        result.put("wal", emptyIdentity());
        result.put("shm", emptyIdentity());
        return result;
    }

    private static Map<String, Object> emptyIdentity() {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("exists", Boolean.FALSE);
        identity.put("size", Long.valueOf(0L));
        identity.put("mtimeEpochMs", Long.valueOf(0L));
        identity.put("sha256", null);
        return identity;
    }

    private static Map<String, Object> identity(Path path) throws Exception {
        Map<String, Object> identity = new LinkedHashMap<>();
        boolean exists = Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(path);
        identity.put("exists", Boolean.valueOf(exists));
        if (!exists) {
            identity.put("size", Long.valueOf(0L));
            identity.put("mtimeEpochMs", Long.valueOf(0L));
            identity.put("sha256", null);
            return identity;
        }
        identity.put("size", Long.valueOf(Files.size(path)));
        identity.put("mtimeEpochMs",
                Long.valueOf(Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis()));
        if (Files.isRegularFile(path) && !Files.isSymbolicLink(path)) {
            identity.put("sha256", sha256Hex(path));
        } else {
            identity.put("sha256", null);
        }
        return identity;
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (Throwable ignored) {
            // Best-effort partial-copy cleanup; the backup error is already recorded.
        }
    }

    private static final class BaselineCopyState {
        private String method = "sqlite-jdbc-backup";
        private String copyPath;
        private String copySha256;
        private Long copySize;
        private String originalDbPath;
        private Map<String, Object> originalBefore;
        private Map<String, Object> originalAfter;
        private boolean originalSidecarsUnchanged;
        private String copyQuickCheck;
        private Long tableCount;
        private Long schemaHistoryRows;
        private boolean copySucceeded;
        private final List<Object> errors = new ArrayList<>();
    }

    private void runProbe(Map<String, Object> report) throws Exception {
        if (Bukkit.getWorlds().isEmpty()) {
            throw new IllegalStateException("no world loaded");
        }
        World world = Bukkit.getWorlds().get(0);

        Path folderPath = world.getWorldFolder().toPath().toAbsolutePath().normalize();
        Path containerPath = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
        Path rootPath = Bukkit.getWorldContainer().toPath().resolve(world.getName())
                .toAbsolutePath().normalize();
        Path playersDataDirPath = rootPath.resolve("players").resolve("data")
                .toAbsolutePath().normalize();
        String worldUuid = world.getUID().toString().toLowerCase(Locale.ROOT);
        String worldKey = world.getKey().toString();

        report.put("paperVersion", Bukkit.getVersion());
        report.put("bukkitVersion", Bukkit.getBukkitVersion());
        report.put("onlineMode", Boolean.valueOf(Bukkit.getOnlineMode()));
        report.put("dataVersion", Integer.valueOf(Bukkit.getUnsafe().getDataVersion()));

        Map<String, Object> worldInfo = new LinkedHashMap<>();
        worldInfo.put("name", world.getName());
        worldInfo.put("uuid", worldUuid);
        worldInfo.put("key", worldKey);
        worldInfo.put("folder", folderPath.toString());
        worldInfo.put("root", rootPath.toString());
        worldInfo.put("container", containerPath.toString());
        worldInfo.put("playersDataDir", playersDataDirPath.toString());
        worldInfo.put("playersDataDirExists", Boolean.valueOf(Files.exists(playersDataDirPath)));
        worldInfo.put("minHeight", Integer.valueOf(world.getMinHeight()));
        worldInfo.put("maxHeight", Integer.valueOf(world.getMaxHeight()));
        report.put("world", worldInfo);

        List<Object> chunks = new ArrayList<>();
        report.put("chunks", chunks);

        chunks.add(installChunkPdc(world, worldUuid, worldKey,
                "empty", 10, 10, 1L, 0L, "p1preflight-empty", 0, new byte[0],
                cell(10 * 16 + 1, 64, 10 * 16 + 1), null));

        byte[] payload511 = new byte[511 * 180];
        for (int i = 0; i < payload511.length; i++) {
            payload511[i] = (byte) ((i * 31 + 7) & 0xff);
        }
        chunks.add(installChunkPdc(world, worldUuid, worldKey,
                "split511", 12, 12, 2L, 7L, "p1preflight-511", 511, payload511,
                cell(12 * 16 + 1, 64, 12 * 16 + 1), null));

        byte[] payload512 = new byte[512 * 180];
        for (int i = 0; i < payload512.length; i++) {
            payload512[i] = (byte) ((i * 37 + 11) & 0xff);
        }
        chunks.add(installChunkPdc(world, worldUuid, worldKey,
                "split512", 14, 14, 3L, 8L, "p1preflight-512", 512, payload512,
                cell(14 * 16 + 1, 64, 14 * 16 + 1), null));

        List<Object> negYBlocks = new ArrayList<>();
        int[] negYs = {-64, -17, -16, -1, 0, 319};
        for (int y : negYs) {
            Block block = world.getBlockAt(20, y, 20);
            block.setBlockData(Bukkit.createBlockData(Material.STONE), false);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("y", Integer.valueOf(y));
            entry.put("expectedBlockData", block.getBlockData().getAsString());
            negYBlocks.add(entry);
        }
        chunks.add(installChunkPdc(world, worldUuid, worldKey,
                "negY", 1, 1, 4L, 0L, "p1preflight-neg-y", 0, new byte[0],
                cell(20, 64, 20), negYBlocks));

        world.save();
        Map<String, String> firstSaveSha =
                waitForStableRegionSnapshot(folderPath, null, "first save");

        Block dirt = world.getBlockAt(21, 100, 21);
        dirt.setBlockData(Bukkit.createBlockData(Material.DIRT), false);
        Map<String, Object> mutation = new LinkedHashMap<>();
        mutation.put("x", Integer.valueOf(21));
        mutation.put("y", Integer.valueOf(100));
        mutation.put("z", Integer.valueOf(21));
        mutation.put("material", "minecraft:dirt");
        report.put("secondSaveMutation", mutation);

        world.save();
        String r00Key = regionFileKey(folderPath, "r.0.0.mca");
        String firstR00Sha = firstSaveSha.get(r00Key);
        Map<String, String> secondSaveSha =
                waitForStableRegionSnapshot(folderPath, firstR00Sha, "second save");

        // Only files present in the (stable) first snapshot are reported, so
        // both hashes are always non-null; a file that appears only after the
        // second save is excluded rather than emitted with a null first hash.
        List<Object> regionFiles = new ArrayList<>();
        for (String path : firstSaveSha.keySet()) {
            String first = firstSaveSha.get(path);
            String second = secondSaveSha.get(path);
            if (second == null) {
                throw new IllegalStateException(
                        "region file missing after second save: " + path);
            }
            if (!isSha256Hex(first) || !isSha256Hex(second)) {
                throw new IllegalStateException(
                        "region file SHA-256 unavailable/invalid for " + path
                                + ": first=" + first + " second=" + second);
            }
            boolean changed = !first.equals(second);
            if (path.equals(r00Key) && !changed) {
                throw new IllegalStateException(
                        "r.0.0.mca SHA-256 did not change after second save: " + path);
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("path", path);
            entry.put("sha256AfterFirstSave", first);
            entry.put("sha256AfterSecondSave", second);
            entry.put("changed", Boolean.valueOf(changed));
            regionFiles.add(entry);
        }
        report.put("regionFiles", regionFiles);
    }

    private Map<String, Object> installChunkPdc(
            World world, String worldUuid, String worldKey,
            String kind, int chunkX, int chunkZ,
            long mirrorGen, long contentVersion, String intentId,
            int cellCount, byte[] payload,
            Map<String, Object> probeCell, List<Object> blocks) throws Exception {
        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        if (chunk.getX() != chunkX || chunk.getZ() != chunkZ) {
            throw new IllegalStateException("loaded chunk mismatch for " + kind
                    + ": expected (" + chunkX + "," + chunkZ + ") got ("
                    + chunk.getX() + "," + chunk.getZ() + ")");
        }
        int partCount = (payload.length + MAX_PART_BYTES - 1) / MAX_PART_BYTES;
        String sha256 = sha256Hex(payload);
        if (cellCount == 0 && (payload.length != 0 || partCount != 0
                || !EMPTY_SHA256.equals(sha256))) {
            throw new IllegalStateException("empty chunk must use the canonical empty form: " + kind);
        }
        String indexJson = canonicalIndexJson(worldUuid, worldKey, chunkX, chunkZ,
                mirrorGen, contentVersion, intentId, cellCount,
                payload.length, partCount, sha256);
        if (indexJson.getBytes(StandardCharsets.UTF_8).length >= MAX_INDEX_JSON_BYTES) {
            throw new IllegalStateException("chunk index JSON must be < 1 KiB for " + kind);
        }

        NamespacedKey genKey = Objects.requireNonNull(
                NamespacedKey.fromString("fugu_blocks:chunk_gen"), "chunk_gen key");
        NamespacedKey indexKey = Objects.requireNonNull(
                NamespacedKey.fromString("fugu_blocks:chunk_palette_v1"), "chunk_palette_v1 key");
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        pdc.set(genKey, PersistentDataType.LONG, Long.valueOf(mirrorGen));
        pdc.set(indexKey, PersistentDataType.STRING, indexJson);
        for (int i = 0; i < MAX_PARTS; i++) {
            NamespacedKey partKey = Objects.requireNonNull(
                    NamespacedKey.fromString("fugu_blocks:chunk_palette_part_" + i),
                    "chunk_palette_part_" + i + " key");
            if (i < partCount) {
                int off = i * MAX_PART_BYTES;
                int len = Math.min(MAX_PART_BYTES, payload.length - off);
                byte[] part = new byte[len];
                System.arraycopy(payload, off, part, 0, len);
                pdc.set(partKey, PersistentDataType.BYTE_ARRAY, part);
            } else if (pdc.has(partKey, PersistentDataType.BYTE_ARRAY)) {
                pdc.remove(partKey);
            }
        }

        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", kind);
        entry.put("chunkX", Integer.valueOf(chunkX));
        entry.put("chunkZ", Integer.valueOf(chunkZ));
        entry.put("probeCell", probeCell);
        entry.put("mirrorGen", Long.valueOf(mirrorGen));
        entry.put("contentVersion", Long.valueOf(contentVersion));
        entry.put("intentId", intentId);
        entry.put("cellCount", Integer.valueOf(cellCount));
        entry.put("totalBytes", Integer.valueOf(payload.length));
        entry.put("partCount", Integer.valueOf(partCount));
        entry.put("sha256", sha256);
        if (blocks != null) {
            entry.put("blocks", blocks);
        }
        return entry;
    }

    private static Map<String, Object> cell(int x, int y, int z) {
        Map<String, Object> cell = new LinkedHashMap<>();
        cell.put("x", Integer.valueOf(x));
        cell.put("y", Integer.valueOf(y));
        cell.put("z", Integer.valueOf(z));
        return cell;
    }

    /** Canonical index JSON: sorted keys, compact, integers, no pulse pair. */
    private static String canonicalIndexJson(
            String worldUuid, String worldKey, int chunkX, int chunkZ,
            long mirrorGen, long contentVersion, String intentId,
            int cellCount, int totalBytes, int partCount, String sha256) {
        Map<String, Object> index = new LinkedHashMap<>();
        index.put("cellCount", Long.valueOf(cellCount));
        index.put("chunkX", Long.valueOf(chunkX));
        index.put("chunkZ", Long.valueOf(chunkZ));
        index.put("contentVersion", Long.valueOf(contentVersion));
        index.put("formatVersion", Long.valueOf(1L));
        index.put("intentId", intentId);
        index.put("mirrorGen", Long.valueOf(mirrorGen));
        index.put("partCount", Long.valueOf(partCount));
        index.put("sha256", sha256);
        index.put("totalBytes", Long.valueOf(totalBytes));
        index.put("worldKey", worldKey);
        index.put("worldUuid", worldUuid);
        return Json.encode(index);
    }

    private Map<String, String> snapshotRegionFiles(Path folderPath) throws Exception {
        Map<String, String> result = new TreeMap<>();
        Path regionDir = folderPath.resolve("region");
        if (!Files.isDirectory(regionDir)) {
            return result;
        }
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(regionDir)) {
            for (Path entry : stream) {
                if (Files.isRegularFile(entry)
                        && entry.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".mca")) {
                    files.add(entry);
                }
            }
        }
        files.sort((a, b) -> a.toString().compareTo(b.toString()));
        for (Path file : files) {
            String path = file.toAbsolutePath().normalize().toString();
            result.put(path, sha256Hex(file));
        }
        return result;
    }

    private static String regionFileKey(Path folderPath, String fileName) {
        return folderPath.resolve("region").resolve(fileName)
                .toAbsolutePath().normalize().toString();
    }

    private static boolean isSha256Hex(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Polls {@link #snapshotRegionFiles} until {@code r.0.0.mca} exists, its
     * SHA-256 differs from {@code mustDifferFromR00Sha} (when given), and two
     * consecutive full snapshots are identical. Throws after the timeout
     * (including when {@code r.0.0.mca} never appears or cannot be hashed)
     * so the caller reports {@code completed:false} instead of a null hash.
     */
    private Map<String, String> waitForStableRegionSnapshot(
            Path folderPath, String mustDifferFromR00Sha, String phase) throws Exception {
        String r00Key = regionFileKey(folderPath, "r.0.0.mca");
        long deadlineNanos = System.nanoTime() + REGION_WAIT_TIMEOUT_MS * 1_000_000L;
        Map<String, String> previous = null;
        Exception lastSnapshotError = null;
        while (true) {
            Map<String, String> current = null;
            try {
                current = snapshotRegionFiles(folderPath);
                lastSnapshotError = null;
            } catch (Exception ex) {
                // Transient read failure while Paper is still flushing; only a
                // timeout turns this into a probe failure (below).
                lastSnapshotError = ex;
            }
            String r00Sha = current == null ? null : current.get(r00Key);
            boolean ready = r00Sha != null
                    && (mustDifferFromR00Sha == null || !mustDifferFromR00Sha.equals(r00Sha));
            if (ready && current.equals(previous)) {
                return current;
            }
            previous = ready ? current : null;
            if (System.nanoTime() >= deadlineNanos) {
                String detail = lastSnapshotError != null
                        ? "snapshot failed: " + lastSnapshotError
                        : "r.0.0.mca present=" + (r00Sha != null)
                                + " changedFromFirst=" + (r00Sha != null
                                        && mustDifferFromR00Sha != null
                                        && !mustDifferFromR00Sha.equals(r00Sha));
                throw new IllegalStateException("region file(s) not stable on disk within "
                        + REGION_WAIT_TIMEOUT_MS + " ms after " + phase + " (" + detail + ")");
            }
            Thread.sleep(REGION_POLL_MS);
        }
    }

    private Path resolveProbeDir() {
        String value = System.getProperty(PROBE_DIR_PROPERTY);
        if (value == null || value.isBlank()) {
            value = System.getenv(PROBE_DIR_PROPERTY);
        }
        if (value == null || value.isBlank()) {
            value = System.getenv("FUGU_PREFLIGHT_PROBE_DIR");
        }
        if (value == null || value.isBlank()) {
            File dataFolder = getDataFolder();
            return dataFolder.toPath().toAbsolutePath().normalize();
        }
        return Path.of(value).toAbsolutePath().normalize();
    }

    private void writeReport(Map<String, Object> report) throws Exception {
        Path dir = resolveProbeDir();
        Files.createDirectories(dir);
        String json = Json.encode(report);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        Path target = dir.resolve(REPORT_FILE);
        Path tmp = Files.createTempFile(dir, "probe-report-", ".tmp");
        boolean moved = false;
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private void writeNamedReport(Map<String, Object> report, String fileName, String tmpPrefix)
            throws Exception {
        Path dir = resolveProbeDir();
        Files.createDirectories(dir);
        String json = Json.encode(report);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        Path target = dir.resolve(fileName);
        Path tmp = Files.createTempFile(dir, tmpPrefix, ".tmp");
        boolean moved = false;
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private static String describe(Throwable ex) {
        StringWriter sw = new StringWriter();
        ex.printStackTrace(new PrintWriter(sw));
        String message = ex.getMessage();
        return ex.getClass().getName() + (message == null ? "" : ": " + message) + "\n" + sw;
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(digest.digest(bytes));
    }

    private static String sha256Hex(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Minimal canonical JSON encoder mirroring CanonicalJson (sorted keys, compact). */
    private static final class Json {
        private Json() {}

        static String encode(Object value) {
            StringBuilder sb = new StringBuilder();
            write(sb, value);
            return sb.toString();
        }

        @SuppressWarnings("unchecked")
        private static void write(StringBuilder sb, Object value) {
            if (value == null) {
                sb.append("null");
                return;
            }
            if (value instanceof String s) {
                writeString(sb, s);
                return;
            }
            if (value instanceof Boolean b) {
                sb.append(b.booleanValue());
                return;
            }
            if (value instanceof Integer || value instanceof Long
                    || value instanceof Short || value instanceof Byte) {
                sb.append(((Number) value).longValue());
                return;
            }
            if (value instanceof Float || value instanceof Double) {
                throw new IllegalArgumentException("floating values are not allowed in probe JSON");
            }
            if (value instanceof Map<?, ?> map) {
                TreeMap<String, Object> sorted = new TreeMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) {
                        throw new IllegalArgumentException("probe JSON object keys must be strings");
                    }
                    sorted.put(key, entry.getValue());
                }
                sb.append('{');
                boolean first = true;
                for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    writeString(sb, entry.getKey());
                    sb.append(':');
                    write(sb, entry.getValue());
                }
                sb.append('}');
                return;
            }
            if (value instanceof Collection<?> collection) {
                sb.append('[');
                boolean first = true;
                for (Object item : collection) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    write(sb, item);
                }
                sb.append(']');
                return;
            }
            throw new IllegalArgumentException(
                    "unsupported probe JSON type: " + value.getClass().getName());
        }

        private static void writeString(StringBuilder sb, String value) {
            sb.append('"');
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\b' -> sb.append("\\b");
                    case '\f' -> sb.append("\\f");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                    }
                }
            }
            sb.append('"');
        }
    }
}
