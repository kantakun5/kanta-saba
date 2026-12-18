package dev.fugu.blocks.harness;

import dev.fugu.blocks.anchor.DelegatingExternalEvidenceReader;
import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.ExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.world.ConfirmedWorldInventory;
import dev.fugu.blocks.world.PhysicalBlockAuthority;
import dev.fugu.blocks.world.WorldCell;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * B-233b B3 {@code SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT} Lane V seeder: on a
 * quarantined B1 clone (WorkDir), uses production public APIs only
 * ({@code BlocksDatabase}, {@code ExternalWalStore}, {@code RuntimeExecutionGate},
 * {@code DbStudioActionPort.WalAnchorPublisher} in its legacy
 * source-less form, {@code PhysicalBlockAuthority}) to create exactly one
 * RESERVED place intent/cell reservation/fence and publish the matching
 * {@code PRE_BOUNDARY(step=1, WORLD_PHYSICAL)} checkpoint (anchor seq 2) to
 * the external WAL. It never touches world/core/gateway files (they are only
 * hashed, read-only, by the evidence reader), never commits the boundary,
 * and closes the DB before returning.
 *
 * <p>No Bukkit/Paper types are referenced: the four evidence areas are hashed
 * directly from WorkDir files. Always writes the
 * {@code b233b-b3-residual-seed/v1} JSON report (UTF-8, no BOM, temp +
 * atomic rename), even on failure, and exits 0 only when the seed completed
 * and verified. No secrets are handled or emitted.
 */
public final class BaselineResidualSeeder {

    public static final String BOUNDARY_ID = "phys-place:b3-residual-1";
    public static final String INTENT_ID = "intent-b3-residual-1";
    public static final String FENCE_ID = "fence-b3-residual-1";
    public static final String BLOCK_DEF_ID = "blk-b3-residual-000001";

    private static final String DEFAULT_WORLD_KEY = "minecraft:overworld";
    private static final String DEFAULT_DEPLOYMENT_ID = "deploy-s3-paper-26.2-87";
    private static final long DEFAULT_CONTROL_EPOCH = 1L;

    private final Path workDir;
    private final String worldUuid;
    private final String worldKey;
    private final String deploymentId;
    private final long controlEpoch;
    private final Path outPath;

    private final List<String> errors = new ArrayList<>();
    private long anchorSeqBefore;
    private long anchorSeqAfter;
    private String lastBoundaryPhase;
    private long lastBoundaryStepSeq;
    private long walEntries;
    private boolean selfConsistencyOk;
    private boolean dbCheckpointStoredEquals;
    private boolean residualIntentReserved;
    private boolean residualFenceActive;

    private BaselineResidualSeeder(Path workDir, String worldUuid, String worldKey,
            String deploymentId, long controlEpoch, Path outPath) {
        this.workDir = workDir;
        this.worldUuid = worldUuid;
        this.worldKey = worldKey;
        this.deploymentId = deploymentId;
        this.controlEpoch = controlEpoch;
        this.outPath = outPath;
    }

    public static void main(String[] args) {
        Path outPath = extractOutPath(args);
        BaselineResidualSeeder seeder = null;
        boolean completed = false;
        try {
            ParsedArgs parsed = parseArgs(args);
            seeder = new BaselineResidualSeeder(parsed.workDir, parsed.worldUuid, parsed.worldKey,
                    parsed.deploymentId, parsed.controlEpoch, parsed.out);
            seeder.run();
            completed = seeder.isCompleted();
        } catch (Throwable ex) {
            if (seeder == null && outPath != null) {
                seeder = new BaselineResidualSeeder(
                        lenientPath(extractValue(args, "--work-dir")),
                        firstNonBlank(extractValue(args, "--world-uuid"), ""),
                        firstNonBlank(extractValue(args, "--world-key"), DEFAULT_WORLD_KEY),
                        firstNonBlank(extractValue(args, "--deployment-id"), DEFAULT_DEPLOYMENT_ID),
                        parseLongLenient(extractValue(args, "--control-epoch"), DEFAULT_CONTROL_EPOCH),
                        outPath);
            }
            if (seeder != null) {
                seeder.addError(ex.getClass().getSimpleName() + ": " + ex.getMessage());
                completed = seeder.isCompleted();
            }
        } finally {
            if (seeder != null) {
                try {
                    seeder.writeReport(completed);
                } catch (Throwable writeEx) {
                    System.err.println("BaselineResidualSeeder: failed to write report: " + writeEx);
                    completed = false;
                }
            }
        }
        System.exit(completed ? 0 : 1);
    }

    private boolean isCompleted() {
        return errors.isEmpty()
                && anchorSeqBefore == 1L
                && anchorSeqAfter == 2L
                && walEntries == 2L
                && selfConsistencyOk
                && dbCheckpointStoredEquals
                && residualIntentReserved
                && residualFenceActive
                && "PRE_BOUNDARY".equals(lastBoundaryPhase)
                && lastBoundaryStepSeq == 1L;
    }

    private void addError(String message) {
        errors.add(message);
    }

    private void run() throws Exception {
        // Fail closed before any mutation on an unsafe world key (the lenient
        // fallback constructor in main may carry a raw CLI value).
        requireValidWorldKey(worldKey);
        Path blocksDbPath = workDir.resolve("blocks-db/blocks.db");
        Path anchorDir = workDir.resolve("external-anchor");
        Path coreDbPath = workDir.resolve("plugins/FuguCore/fugu-core.db");
        Path gatewayRoot = workDir.resolve("blocks-root");
        Path regionDir = workDir.resolve("world/dimensions/minecraft/overworld/region");
        Path playersDir = workDir.resolve("world/players/data");

        // Fail closed before any mutation when required inputs are absent.
        requireRegularFile(blocksDbPath, "blocks db");
        requireRegularFile(coreDbPath, "core db");
        requireDirectory(gatewayRoot, "gateway root");
        requireDirectory(regionDir, "world region dir");
        requireDirectory(playersDir, "players data dir");

        // Canonical lowercase world UUID (enforced by WorldCell) + fixed seed cell.
        WorldCell cell = new WorldCell(worldUuid, 16, 100, 16);
        String actorUuid = UUID.nameUUIDFromBytes(
                "OfflinePlayer:fugubot1".getBytes(StandardCharsets.UTF_8)).toString();
        long nowMs = System.currentTimeMillis();
        long nowSec = nowMs / 1000L;

        try (BlocksDatabase db = BlocksDatabase.open(blocksDbPath)) {
            // Windows NTFS cannot fsync a directory handle; the isolated WorkDir
            // harness store therefore uses the no-op directory syncer (same seam
            // the production tests use). File fsync/rename durability is unaffected.
            ExternalWalStore walStore = new ExternalWalStore(anchorDir, directory -> {});
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            ExternalEvidenceReader reader = buildEvidenceReader(
                    coreDbPath, gatewayRoot, regionDir, playersDir);
            // Legacy source-less publisher: reads the existing seq1 INIT_EMPTY
            // baseline snapshot/digests and appends the seq2 checkpoint only.
            DbStudioActionPort.WalAnchorPublisher publisher =
                    new DbStudioActionPort.WalAnchorPublisher(
                            walStore, gate, () -> db, reader, deploymentId, controlEpoch,
                            System::currentTimeMillis);

            long before = walStore.lastSeq();
            anchorSeqBefore = before;
            if (before != 1L) {
                throw new IllegalStateException(
                        "expected external anchor seq 1 before seeding, wal lastSeq=" + before);
            }
            publisher.ensureInitialized();

            // The loaded seq1 tail must belong to the CLI deployment/epoch, or the
            // seq2 checkpoint would extend a foreign anchor chain. Fail closed
            // before beginPlace (no intent/fence mutation has happened yet).
            List<ExternalWalStore.WalEntry> loaded =
                    walStore.readWalEntriesStrict();
            if (loaded.isEmpty()) {
                throw new IllegalStateException("no external WAL entries loaded (expected seq1)");
            }
            var tail = loaded.get(loaded.size() - 1).checkpoint();
            if (!deploymentId.equals(tail.deploymentId())
                    || tail.controlEpoch() != controlEpoch) {
                throw new IllegalStateException(
                        "seq1 tail checkpoint deployment/epoch mismatch: wal deploymentId="
                                + tail.deploymentId() + " controlEpoch=" + tail.controlEpoch()
                                + ", cli deploymentId=" + deploymentId
                                + " controlEpoch=" + controlEpoch);
            }

            PhysicalBlockAuthority authority = new PhysicalBlockAuthority(
                    db, gate, new ConfirmedWorldInventory(1L, Set.of()));
            // live_state_ver is a 64-hex absent-marker (DDL CHECK length=64).
            String liveStateVer = Sha256.hexOfUtf8("absent:b3-residual-1");
            PhysicalBlockAuthority.PlaceRequest request = new PhysicalBlockAuthority.PlaceRequest(
                    INTENT_ID, BOUNDARY_ID, actorUuid, "nonce-b3-residual-1", cell, worldKey,
                    BLOCK_DEF_ID, "{\"blockData\":\"minecraft:stone\"}", "{\"op\":\"PLACE\"}",
                    liveStateVer, FENCE_ID, nowSec, nowMs);
            // Production step 1: RESERVED intent + intent cell + cell reservation +
            // player lineage reservation + OP_SHORT_TERM ACTIVE fence, one TX.
            authority.beginPlace(request);

            EffectLaunchPermit permit = publisher.grantPublishPermit(
                    BOUNDARY_ID, "PRE_BOUNDARY", "WORLD_PHYSICAL");
            if (permit == null) {
                throw new IllegalStateException("publish permit refused (gate not OPEN)");
            }
            var checkpoint = db.inImmediateTransaction(conn -> {
                var next = publisher.nextCheckpoint(
                        conn, BOUNDARY_ID, 1L, "PRE_BOUNDARY", null, "WORLD_PHYSICAL", INTENT_ID);
                DbStudioActionPort.insertCheckpoint(conn, next);
                return next;
            });
            publisher.publishCheckpoint(checkpoint, permit);
            anchorSeqAfter = walStore.lastSeq();

            ExternalWalStore.VerificationReport consistency =
                    walStore.verifyExternalSelfConsistency();
            selfConsistencyOk = consistency.ok();
            if (!consistency.ok()) {
                throw new IllegalStateException(
                        "external WAL self-consistency failed: " + consistency.problems());
            }
            List<ExternalWalStore.WalEntry> entries = walStore.readWalEntriesStrict();
            walEntries = entries.size();
            if (entries.size() != 2) {
                throw new IllegalStateException(
                        "expected exactly 2 WAL entries after seeding, got " + entries.size());
            }
            var last = entries.get(entries.size() - 1);
            if (!last.checkpoint().storedEquals(checkpoint)) {
                throw new IllegalStateException(
                        "WAL tail checkpoint does not storedEquals the inserted checkpoint");
            }
            if (!BOUNDARY_ID.equals(last.checkpoint().boundaryId())) {
                throw new IllegalStateException(
                        "WAL tail boundaryId mismatch: " + last.checkpoint().boundaryId());
            }
            lastBoundaryPhase = last.checkpoint().boundaryPhase();
            lastBoundaryStepSeq = last.checkpoint().boundaryStepSeq();

            // Post-publish DB re-read (SELECT only on the blocks DB; world/core/
            // gateway remain read-only): the stored seq2 row must equal the
            // published checkpoint, and the residual intent/fence must exist in
            // exactly the expected states.
            Connection conn = db.connection();
            CanonicalStateDigest.AnchorCheckpoint stored =
                    CanonicalStateDigest.AnchorCheckpoint.readStored(conn, checkpoint.anchorSeq());
            dbCheckpointStoredEquals = stored.storedEquals(checkpoint);
            if (!dbCheckpointStoredEquals) {
                throw new IllegalStateException(
                        "DB checkpoint seq=" + checkpoint.anchorSeq()
                                + " does not storedEquals the published checkpoint");
            }
            residualIntentReserved = countRows(conn,
                    "SELECT COUNT(*) FROM placed_block_intents"
                            + " WHERE intent_id = ? AND boundary_id = ? AND intent_state = 'RESERVED'",
                    INTENT_ID, BOUNDARY_ID) == 1L;
            if (!residualIntentReserved) {
                throw new IllegalStateException(
                        "placed_block_intents RESERVED row for intent " + INTENT_ID + " not found");
            }
            residualFenceActive = countRows(conn,
                    "SELECT COUNT(*) FROM operation_fences"
                            + " WHERE fence_id = ? AND fence_kind = 'OP_SHORT_TERM'"
                            + " AND fence_state = 'ACTIVE' AND bound_boundary_id = ?",
                    FENCE_ID, BOUNDARY_ID) == 1L;
            if (!residualFenceActive) {
                throw new IllegalStateException(
                        "operation_fences OP_SHORT_TERM ACTIVE row for fence " + FENCE_ID
                                + " not found");
            }
        }
    }

    private static long countRows(Connection conn, String sql, String... params)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setString(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    /** Namespaced, non-blank, whitespace/control/pipe-free world key (mirrors the wire rule). */
    private static void requireValidWorldKey(String value) {
        if (value == null || value.isBlank() || value.length() > 128 || !value.contains(":")) {
            throw new IllegalArgumentException("invalid --world-key: " + value);
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c) || c == '|') {
                throw new IllegalArgumentException("invalid --world-key: " + value);
            }
        }
    }

    private static void requireRegularFile(Path path, String label) {
        if (!Files.isRegularFile(path)) {
            throw new IllegalStateException(label + " missing or not a regular file: " + path);
        }
    }

    private static void requireDirectory(Path path, String label) {
        if (!Files.isDirectory(path)) {
            throw new IllegalStateException(label + " missing or not a directory: " + path);
        }
    }

    // ----- Evidence reader: hash the real WorkDir files, read-only -----

    private static ExternalEvidenceReader buildEvidenceReader(
            Path coreDbPath, Path gatewayRoot, Path regionDir, Path playersDir) {
        Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaProbe> probes =
                new EnumMap<>(IndependentEvidenceArea.class);
        probes.put(IndependentEvidenceArea.CORE,
                request -> areaEvidence(IndependentEvidenceArea.CORE, digestCore(coreDbPath)));
        probes.put(IndependentEvidenceArea.GATEWAY,
                request -> areaEvidence(IndependentEvidenceArea.GATEWAY, digestTree(gatewayRoot, null)));
        probes.put(IndependentEvidenceArea.WORLD,
                request -> areaEvidence(IndependentEvidenceArea.WORLD, digestTree(regionDir, ".mca")));
        probes.put(IndependentEvidenceArea.PLAYERS,
                request -> areaEvidence(IndependentEvidenceArea.PLAYERS, digestTree(playersDir, ".dat")));
        return new DelegatingExternalEvidenceReader(probes);
    }

    private static ExternalEvidenceReader.AreaEvidence areaEvidence(
            IndependentEvidenceArea area, String digestSha256) {
        // Deterministic observed generation from the digest's first 15 hex digits.
        long observedGen = Long.parseLong(digestSha256.substring(0, 15), 16);
        return new ExternalEvidenceReader.AreaEvidence(
                area, true, "READABLE", observedGen, digestSha256, Set.of());
    }

    private static String digestCore(Path coreDbPath) {
        try {
            return sha256HexFile(coreDbPath);
        } catch (IOException ex) {
            // DelegatingExternalEvidenceReader captures this as UNREADABLE_UNKNOWN.
            throw new IllegalStateException("core evidence unreadable: " + coreDbPath, ex);
        }
    }

    private static String digestTree(Path root, String suffix) {
        try {
            if (!Files.isDirectory(root)) {
                throw new IOException("missing directory: " + root);
            }
            List<Path> files = new ArrayList<>();
            try (Stream<Path> stream = Files.walk(root)) {
                stream.filter(Files::isRegularFile)
                        .filter(p -> suffix == null
                                || p.getFileName().toString().endsWith(suffix))
                        .forEach(files::add);
            }
            files.sort(Comparator.comparing(
                    p -> root.relativize(p).toString().replace('\\', '/')));
            StringBuilder input = new StringBuilder();
            for (Path file : files) {
                String rel = root.relativize(file).toString().replace('\\', '/');
                input.append(rel).append('|')
                        .append(Files.size(file)).append('|')
                        .append(sha256HexFile(file)).append('\n');
            }
            return Sha256.hexOfUtf8(input.toString());
        } catch (IOException ex) {
            throw new IllegalStateException("evidence tree unreadable: " + root, ex);
        }
    }

    private static String sha256HexFile(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    // ----- Report -----

    private void writeReport(boolean completed) throws Exception {
        Map<String, Object> report = new TreeMap<>();
        report.put("schema", "b233b-b3-residual-seed/v1");
        report.put("completed", Boolean.valueOf(completed));
        report.put("errors", new ArrayList<>(errors));
        report.put("boundaryId", BOUNDARY_ID);
        report.put("intentId", INTENT_ID);
        report.put("fenceId", FENCE_ID);
        report.put("blockDefId", BLOCK_DEF_ID);
        report.put("worldUuid", worldUuid);
        report.put("worldKey", worldKey);
        report.put("anchorSeqBefore", Long.valueOf(anchorSeqBefore));
        report.put("anchorSeqAfter", Long.valueOf(anchorSeqAfter));
        report.put("lastBoundaryPhase", lastBoundaryPhase);
        report.put("lastBoundaryStepSeq", Long.valueOf(lastBoundaryStepSeq));
        report.put("walEntries", Long.valueOf(walEntries));
        report.put("selfConsistencyOk", Boolean.valueOf(selfConsistencyOk));
        report.put("dbCheckpointStoredEquals", Boolean.valueOf(dbCheckpointStoredEquals));
        report.put("residualIntentReserved", Boolean.valueOf(residualIntentReserved));
        report.put("residualFenceActive", Boolean.valueOf(residualFenceActive));

        Path parent = outPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] bytes = CanonicalJson.encode(report).getBytes(StandardCharsets.UTF_8);
        Path dir = parent != null ? parent : Path.of(".").toAbsolutePath();
        Path tmp = Files.createTempFile(dir, "b3-residual-seed-", ".tmp");
        boolean moved = false;
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, outPath, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, outPath, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    // ----- Args -----

    private record ParsedArgs(Path workDir, String worldUuid, String worldKey,
            String deploymentId, long controlEpoch, Path out) {}

    private static ParsedArgs parseArgs(String[] args) {
        String workDirValue = extractValue(args, "--work-dir");
        String worldUuid = extractValue(args, "--world-uuid");
        String outValue = extractValue(args, "--out");
        String worldKey = extractValue(args, "--world-key");
        String deploymentId = extractValue(args, "--deployment-id");
        String controlEpochValue = extractValue(args, "--control-epoch");
        if (workDirValue == null || workDirValue.isBlank()) {
            throw new IllegalArgumentException("--work-dir is required");
        }
        if (worldUuid == null || worldUuid.isBlank()) {
            throw new IllegalArgumentException("--world-uuid is required");
        }
        if (outValue == null || outValue.isBlank()) {
            throw new IllegalArgumentException("--out is required");
        }
        if (worldKey == null) {
            worldKey = DEFAULT_WORLD_KEY;
        }
        // Explicitly given blank/unsafe values are rejected, never silently defaulted.
        requireValidWorldKey(worldKey);
        if (deploymentId == null || deploymentId.isBlank()) {
            deploymentId = DEFAULT_DEPLOYMENT_ID;
        }
        long controlEpoch = DEFAULT_CONTROL_EPOCH;
        if (controlEpochValue != null && !controlEpochValue.isBlank()) {
            try {
                controlEpoch = Long.parseLong(controlEpochValue.trim());
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("--control-epoch must be an integer >= 0");
            }
            if (controlEpoch < 0L) {
                throw new IllegalArgumentException("--control-epoch must be >= 0");
            }
        }
        String[] known = {"--work-dir", "--world-uuid", "--out", "--world-key",
                "--deployment-id", "--control-epoch"};
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            boolean isKnown = false;
            for (String candidate : known) {
                if (arg.equals(candidate)) {
                    isKnown = true;
                    break;
                }
            }
            if (arg.startsWith("--") && !isKnown) {
                throw new IllegalArgumentException("unknown argument: " + arg);
            }
            if (isKnown && i + 1 >= args.length) {
                throw new IllegalArgumentException("missing value for " + arg);
            }
        }
        Path workDir = Path.of(workDirValue).toAbsolutePath().normalize();
        Path out = Path.of(outValue).toAbsolutePath().normalize();
        return new ParsedArgs(workDir, worldUuid, worldKey, deploymentId, controlEpoch, out);
    }

    private static String extractValue(String[] args, String name) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (args[i].equals(name)) {
                return args[i + 1];
            }
        }
        return null;
    }

    private static Path extractOutPath(String[] args) {
        String value = extractValue(args, "--out");
        if (value == null || value.isBlank()) {
            return null;
        }
        return Path.of(value).toAbsolutePath().normalize();
    }

    private static Path lenientPath(String value) {
        if (value == null || value.isBlank()) {
            return Path.of(".").toAbsolutePath().normalize();
        }
        return Path.of(value).toAbsolutePath().normalize();
    }

    private static String firstNonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static long parseLongLenient(String value, long fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
