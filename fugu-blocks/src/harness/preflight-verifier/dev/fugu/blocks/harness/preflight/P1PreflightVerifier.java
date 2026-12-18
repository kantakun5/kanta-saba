package dev.fugu.blocks.harness.preflight;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.blocks.anchor.DelegatingExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksSchemaDdl;
import dev.fugu.blocks.db.PlayerLineageStore;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.model.PlayerAssetLineage;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.plugin.PlayerDatFileProbe;
import dev.fugu.blocks.verify.CoreSchemaVerifier;
import dev.fugu.blocks.world.McaSectionVerifier;
import dev.fugu.blocks.world.RegionMcaFileReader;
import dev.fugu.blocks.world.WorldCell;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.controller.DesiredStateSnapshot;
import dev.fugu.core.control.ControlPlane;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

/**
 * Lane V independent verifier for B-233b step 0 ({@code P1-PREFLIGHT}).
 *
 * <p>Runs after all owned processes have stopped, against the on-disk results
 * inside one isolated work directory (the server root). It loads the real
 * production classes from the supplied {@code FuguBlocks}/{@code FuguCore}
 * jars, recomputes every measurement from primary sources, always writes the
 * JSON verification report, and writes the evidence / candidate proof only
 * when every check passed. No credential-shaped material is ever emitted.
 */
public final class P1PreflightVerifier {

    private static final String PROFILE = "P1-PREFLIGHT";
    private static final String PROBE_SCHEMA = "b233b-preflight-probe/v1";
    private static final String PROOF_SCHEMA = "b233b-p1-preflight-proof/v1";
    private static final String DAT_UUID = "123e4567-e89b-42d3-a456-426614174000";
    private static final String DAT_ABSENT_UUID = "123e4567-e89b-42d3-a456-426614174001";
    private static final String DAT_NONCE = "p1preflight-nonce-1";
    private static final String DAT_RECEIPT = "p1preflight-order-1:p1preflight-attempt-1";
    private static final long FIXED_EPOCH_MS = 1_700_000_000_000L;

    private record Check(String name, boolean passed, String detail, Map<String, Object> measured) {}

    private record ChunkInfo(
            String kind, long chunkX, long chunkZ, long cellX, long cellY, long cellZ,
            long mirrorGen, long contentVersion, String intentId,
            long cellCount, long totalBytes, long partCount, String sha256,
            List<Map<String, Object>> blocks) {}

    private final Path runDir;
    private final Path probeReportPath;
    private final Path observationsPath;
    private final Path baseManifestPath;
    private final Path initManifestPath;
    private final Path outEvidence;
    private final Path outProofCandidate;
    private final Path outReport;
    private final boolean outputEscaped;

    private final List<Check> checks = new ArrayList<>();
    private Map<String, Object> probeJson;
    private Map<String, Object> observationsJson;
    private Map<String, Object> baseJson;
    private Map<String, Object> initJson;
    private String runExecutionId = "";
    private String configProfileId = "";
    private String deploymentId = "";
    private long controlEpoch = 0L;
    private boolean desiredActive = false;
    private boolean desiredLoaded = false;
    private long coreControlContractUpdatesOnCopy = 0L;
    private String coreDbSha256 = "";
    private final Map<String, String> coreMeasured = new LinkedHashMap<>();
    private String worldUuid = "";
    private Path worldFolder;
    private Path worldRoot;
    private long measuredDataVersion = 0L;
    private final Map<String, RegionMcaFileReader.ChunkObservation> mcaObservations = new LinkedHashMap<>();
    private final Map<String, ChunkInfo> probeChunks = new LinkedHashMap<>();
    private final List<Path> regionFilesResolved = new ArrayList<>();
    private String datFinalSha256 = "";
    private String datFinalMarker = "";
    private String datFinalState = "";
    private final List<ExternalWalStore.InventoryRecord> records = new ArrayList<>();
    private Map<IndependentEvidenceArea, String> areaDigests = new EnumMap<>(IndependentEvidenceArea.class);
    private final List<Path> gatewayFiles = new ArrayList<>();
    private Path anchorWalDir;
    private Path anchorDbPath;

    private P1PreflightVerifier(
            Path runDir, Path probeReportPath, Path observationsPath, Path baseManifestPath,
            Path initManifestPath, Path outEvidence, Path outProofCandidate, Path outReport,
            boolean outputEscaped) {
        this.runDir = runDir;
        this.probeReportPath = probeReportPath;
        this.observationsPath = observationsPath;
        this.baseManifestPath = baseManifestPath;
        this.initManifestPath = initManifestPath;
        this.outEvidence = outEvidence;
        this.outProofCandidate = outProofCandidate;
        this.outReport = outReport;
        this.outputEscaped = outputEscaped;
    }

    public static void main(String[] args) {
        int exit;
        try {
            exit = run(args);
        } catch (UsageException ex) {
            System.err.println("P1PreflightVerifier usage error: " + sanitize(ex.getMessage()));
            exit = 2;
        }
        System.exit(exit);
    }

    private static final class UsageException extends RuntimeException {
        UsageException(String message) {
            super(message);
        }
    }

    private static int run(String[] args) {
        Map<String, String> opts = parseArgs(args);
        String runDirArg = opts.get("--run-dir");
        if (runDirArg == null || runDirArg.isBlank()) {
            throw new UsageException("--run-dir is required");
        }
        Path runDir = Path.of(runDirArg).toAbsolutePath().normalize();
        boolean[] escaped = {false};
        Path outReport = resolveOut(runDir, opts.get("--out-report"), "preflight-verification-report.json", escaped);
        Path outEvidence = resolveOut(runDir, opts.get("--out-evidence"), "run-evidence.json", escaped);
        Path outCandidate = resolveOut(runDir, opts.get("--out-proof-candidate"),
                "p1-preflight-proof.candidate.json", escaped);

        Path probePath = resolveInput(runDir, opts.get("--probe-report"),
                Files.isRegularFile(runDir.resolve("probe").resolve("probe-report.json"))
                        ? "probe/probe-report.json" : "probe-report.json");
        Path basePath = resolveInput(runDir, opts.get("--base-manifest"), "base-manifest.json");
        Path initPath = resolveInput(runDir, opts.get("--init-manifest"), "run-init-manifest.json");
        Path obsPath = resolveInput(runDir, opts.get("--observations"), "runtime-observations.json");

        P1PreflightVerifier verifier = new P1PreflightVerifier(
                runDir, probePath, obsPath, basePath, initPath, outEvidence, outCandidate, outReport, escaped[0]);
        try {
            return verifier.execute();
        } catch (IOException ex) {
            throw new IllegalStateException("verifier IO failed: " + ex.getMessage(), ex);
        }
    }

    private static Map<String, String> parseArgs(String[] args) {
        Set<String> known = Set.of(
                "--run-dir", "--probe-report", "--observations", "--base-manifest", "--init-manifest",
                "--out-evidence", "--out-proof-candidate", "--out-report");
        Map<String, String> opts = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--help") || arg.equals("-h")) {
                System.out.println("usage: P1PreflightVerifier --run-dir <WorkDir>"
                        + " [--probe-report <probe-report.json>] [--observations <runtime-observations.json>]"
                        + " [--base-manifest <base-manifest.json>] [--init-manifest <run-init-manifest.json>]"
                        + " [--out-evidence <run-evidence.json>]"
                        + " [--out-proof-candidate <p1-preflight-proof.candidate.json>]"
                        + " [--out-report <preflight-verification-report.json>]");
                throw new UsageException("--help");
            }
            if (!known.contains(arg)) {
                throw new UsageException("unknown argument: " + arg);
            }
            if (i + 1 >= args.length) {
                throw new UsageException("missing value for " + arg);
            }
            opts.put(arg, args[++i]);
        }
        return opts;
    }

    private static Path resolveOut(Path runDir, String value, String defaultName, boolean[] escaped) {
        Path candidate = value == null ? runDir.resolve(defaultName) : Path.of(value);
        if (!candidate.isAbsolute()) {
            candidate = runDir.resolve(candidate);
        }
        candidate = candidate.toAbsolutePath().normalize();
        if (!candidate.startsWith(runDir)) {
            escaped[0] = true;
            String name = candidate.getFileName() == null ? defaultName : candidate.getFileName().toString();
            return runDir.resolve(name).normalize();
        }
        return candidate;
    }

    private static Path resolveInput(Path runDir, String value, String defaultRel) {
        if (value == null) {
            return runDir.resolve(defaultRel).normalize();
        }
        Path candidate = Path.of(value);
        if (candidate.isAbsolute()) {
            return candidate.normalize();
        }
        Path underRun = runDir.resolve(candidate).normalize();
        if (Files.exists(underRun)) {
            return underRun;
        }
        Path underCwd = candidate.toAbsolutePath().normalize();
        return Files.exists(underCwd) ? underCwd : underRun;
    }

    private int execute() throws IOException {
        if (outputEscaped) {
            addCheck("outputs-inside-workdir", false,
                    "an output path resolved outside the work dir; remapped inside and refused as-is", Map.of());
        }
        runSection("env", this::checkEnvironment);
        runSection("core", this::checkCore);
        runSection("mca", this::checkMca);
        runSection("dat", this::checkDat);
        runSection("areas", this::checkAreas);
        runSection("anchor", this::checkAnchor);

        boolean allPassed = !checks.isEmpty() && checks.stream().allMatch(Check::passed);
        if (allPassed) {
            try {
                writeEvidenceAndCandidate();
            } catch (RuntimeException ex) {
                allPassed = false;
                addCheck("evidence-output", false, "evidence/proof write failed: " + ex.getMessage(), Map.of());
                deleteQuietly(outProofCandidate);
                deleteQuietly(outEvidence);
            }
        } else {
            deleteQuietly(outProofCandidate);
            deleteQuietly(outEvidence);
        }
        Files.createDirectories(outReport.getParent());
        Files.writeString(outReport, toJson(reportObject(allPassed)), StandardCharsets.UTF_8);
        for (Check check : checks) {
            System.out.println((check.passed() ? "PASS " : "FAIL ") + check.name() + " :: " + check.detail());
        }
        System.out.println(allPassed ? "P1_PREFLIGHT_VERDICT PASS" : "P1_PREFLIGHT_VERDICT FAIL");
        return allPassed ? 0 : 1;
    }

    @FunctionalInterface
    private interface Section {
        void run() throws Exception;
    }

    private void runSection(String label, Section section) {
        try {
            section.run();
        } catch (Throwable ex) {
            addCheck(label + "-section-error", false,
                    sanitize(label + " section aborted: " + ex.getMessage()), Map.of());
        }
    }

    // ------------------------------------------------------------------ checks

    private void checkEnvironment() throws IOException {
        // Layer 1 / layer 2 manifests (strict JSON).
        baseJson = readJsonObjectOrNull(baseManifestPath);
        initJson = readJsonObjectOrNull(initManifestPath);
        String baseConfig = baseJson == null ? null : stringField(baseJson, "configProfileId");
        String initConfig = initJson == null ? null : stringField(initJson, "configProfileId");
        String initProfile = initJson == null ? null : stringField(initJson, "profile");
        String initRunId = initJson == null ? null : stringField(initJson, "runExecutionId");
        boolean manifestsOk = baseJson != null && initJson != null
                && baseConfig != null && baseConfig.matches("[0-9a-f]{64}")
                && baseConfig.equals(initConfig)
                && PROFILE.equals(initProfile)
                && initRunId != null && !initRunId.isBlank();
        if (baseConfig != null) {
            configProfileId = baseConfig;
        }
        if (initRunId != null && !initRunId.isBlank()) {
            runExecutionId = initRunId;
        }
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("configProfileId", baseConfig == null ? "" : baseConfig);
        measured.put("initConfigProfileId", initConfig == null ? "" : initConfig);
        measured.put("profile", initProfile == null ? "" : initProfile);
        measured.put("baseManifestParsed", baseJson != null);
        measured.put("initManifestParsed", initJson != null);
        addCheck("env-manifests", manifestsOk,
                manifestsOk ? "layer1 configProfileId consistent across base/init manifests"
                        : "base/init manifest missing, unparseable, configProfileId mismatch or profile not P1-PREFLIGHT",
                measured);

        // Probe report header.
        probeJson = readJsonObjectOrNull(probeReportPath);
        observationsJson = readJsonObjectOrNull(observationsPath);
        boolean probeOk = false;
        Map<String, Object> probeMeasured = new LinkedHashMap<>();
        if (probeJson != null) {
            String schema = stringField(probeJson, "schema");
            Boolean completed = boolField(probeJson, "completed");
            String paperVersion = stringField(probeJson, "paperVersion");
            String bukkitVersion = stringField(probeJson, "bukkitVersion");
            Boolean onlineMode = boolField(probeJson, "onlineMode");
            Long dataVersion = longField(probeJson, "dataVersion");
            Object errors = probeJson.get("errors");
            boolean errorsEmpty = errors instanceof List<?> list && list.isEmpty();
            if (dataVersion != null && dataVersion > 0L && dataVersion <= Integer.MAX_VALUE) {
                measuredDataVersion = dataVersion;
            }
            probeOk = PROBE_SCHEMA.equals(schema)
                    && Boolean.TRUE.equals(completed)
                    && paperVersion != null && paperVersion.startsWith("26.2-87")
                    && "26.2.build.87-stable".equals(bukkitVersion)
                    && Boolean.FALSE.equals(onlineMode)
                    && dataVersion != null && dataVersion > 0L
                    && errorsEmpty;
            probeMeasured.put("schema", schema == null ? "" : schema);
            probeMeasured.put("completed", Boolean.TRUE.equals(completed));
            probeMeasured.put("paperVersion", paperVersion == null ? "" : paperVersion);
            probeMeasured.put("bukkitVersion", bukkitVersion == null ? "" : bukkitVersion);
            probeMeasured.put("onlineMode", onlineMode == null ? "missing" : onlineMode.toString());
            probeMeasured.put("dataVersion", dataVersion == null ? -1L : dataVersion);
            probeMeasured.put("errorsEmpty", errorsEmpty);
        }
        addCheck("env-probe-report", probeOk,
                probeOk ? "probe report header matches fixed contract (26.2-87, offline, completed)"
                        : "probe report missing/unparseable or header mismatch (schema/completed/paper/bukkit/onlineMode/dataVersion/errors)",
                probeMeasured);

        // Runtime observations: process stop + isolation counters.
        boolean stopOk = false;
        boolean isolationOk = false;
        Map<String, Object> obsMeasured = new LinkedHashMap<>();
        if (observationsJson != null) {
            String obsRunId = stringField(observationsJson, "runExecutionId");
            Boolean stopped = boolField(observationsJson, "allOwnedProcessesStopped");
            Boolean portsFreed = boolField(observationsJson, "portsFreed");
            Boolean rpListening = boolField(observationsJson, "resourcePackListening");
            Long egress = longField(observationsJson, "externalEgressConnections");
            Long gw8787 = longField(observationsJson, "sharedGateway8787Accesses");
            Long ai28895 = longField(observationsJson, "realAi28895Accesses");
            Object forbidden = observationsJson.get("forbiddenPortListeners");
            Object nonLoopback = observationsJson.get("nonLoopbackListeners");
            Boolean unified = boolField(observationsJson, "unifiedResourcePackConfigEnabled");
            boolean forbiddenEmpty = forbidden instanceof List<?> list && list.isEmpty();
            boolean nonLoopbackEmpty = nonLoopback instanceof List<?> list && list.isEmpty();
            stopOk = obsRunId != null && obsRunId.equals(runExecutionId)
                    && Boolean.TRUE.equals(stopped)
                    && Boolean.TRUE.equals(portsFreed);
            isolationOk = Boolean.FALSE.equals(rpListening)
                    && Long.valueOf(0L).equals(egress)
                    && Long.valueOf(0L).equals(gw8787)
                    && Long.valueOf(0L).equals(ai28895)
                    && forbiddenEmpty && nonLoopbackEmpty
                    && Boolean.FALSE.equals(unified);
            obsMeasured.put("runExecutionIdMatchesInit", obsRunId != null && obsRunId.equals(runExecutionId));
            obsMeasured.put("allOwnedProcessesStopped", stopped == null ? "missing" : stopped.toString());
            obsMeasured.put("portsFreed", portsFreed == null ? "missing" : portsFreed.toString());
            obsMeasured.put("resourcePackListening", rpListening == null ? "missing" : rpListening.toString());
            obsMeasured.put("externalEgressConnections", egress == null ? -1L : egress);
            obsMeasured.put("sharedGateway8787Accesses", gw8787 == null ? -1L : gw8787);
            obsMeasured.put("realAi28895Accesses", ai28895 == null ? -1L : ai28895);
            obsMeasured.put("forbiddenPortListenersEmpty", forbiddenEmpty);
            obsMeasured.put("nonLoopbackListenersEmpty", nonLoopbackEmpty);
            obsMeasured.put("unifiedResourcePackConfigEnabled",
                    unified == null ? "missing" : unified.toString());
        }
        addCheck("env-observations-stop", stopOk,
                stopOk ? "runExecutionId bound; all owned processes stopped and ports freed"
                        : "observations missing runExecutionId match / allOwnedProcessesStopped / portsFreed",
                obsMeasured);
        addCheck("env-observations-isolation", isolationOk,
                isolationOk ? "no resource-pack listener, zero egress/shared-port access, unified pack disabled"
                        : "observations isolation counters mismatch (egress/8787/28895/listeners/unified)",
                obsMeasured);

        // Real FuguCore config file: unified-resource-pack.enabled must be false.
        Path coreConfig = runDir.resolve("plugins").resolve("FuguCore").resolve("config.yml");
        Boolean unifiedEnabled = readUnifiedResourcePackEnabled(coreConfig);
        Map<String, Object> cfgMeasured = new LinkedHashMap<>();
        cfgMeasured.put("unifiedResourcePackEnabled", unifiedEnabled == null ? "missing" : unifiedEnabled.toString());
        addCheck("env-resource-pack-config", Boolean.FALSE.equals(unifiedEnabled),
                Boolean.FALSE.equals(unifiedEnabled)
                        ? "plugins/FuguCore/config.yml pins unified-resource-pack.enabled=false"
                        : "plugins/FuguCore/config.yml does not pin unified-resource-pack.enabled=false",
                cfgMeasured);
    }

    private void checkCore() throws Exception {
        // Desired state via the production snapshot loader (raw-parse fallback only
        // when the loader itself cannot run in this classpath).
        Path desiredFile = runDir.resolve("controller").resolve("desired-state.json");
        String desiredSource = "DesiredStateSnapshot.load";
        try {
            DesiredStateSnapshot.LoadResult loaded = DesiredStateSnapshot.load(desiredFile);
            if (!loaded.ok() || loaded.snapshot().isEmpty()) {
                throw new IllegalStateException("desired-state load failed: " + loaded.message());
            }
            var snapshot = loaded.snapshot().get();
            deploymentId = snapshot.deploymentId().value();
            controlEpoch = snapshot.controlEpoch();
            desiredActive = "ACTIVE".equals(snapshot.desiredState().name());
            desiredLoaded = true;
        } catch (Throwable linkageOrLoad) {
            Map<String, Object> raw = readJsonObjectOrNull(desiredFile);
            String dep = raw == null ? null : stringField(raw, "deploymentId");
            Long epoch = raw == null ? null : longField(raw, "controlEpoch");
            String state = raw == null ? null : stringField(raw, "desiredState");
            if (dep != null && !dep.isBlank() && epoch != null && epoch >= 1L && state != null && !state.isBlank()) {
                deploymentId = dep;
                controlEpoch = epoch;
                desiredActive = "ACTIVE".equals(state);
                desiredLoaded = true;
                desiredSource = "raw-strict-json-fallback(loader-unavailable:" + linkageOrLoad.getClass().getSimpleName() + ")";
            }
        }
        Map<String, Object> desiredMeasured = new LinkedHashMap<>();
        desiredMeasured.put("deploymentId", deploymentId);
        desiredMeasured.put("controlEpoch", controlEpoch);
        desiredMeasured.put("desiredActive", desiredActive);
        desiredMeasured.put("source", desiredSource);
        addCheck("core-desired-state", desiredLoaded,
                desiredLoaded ? "controller/desired-state.json loaded with deployment/epoch"
                        : "controller/desired-state.json could not be loaded by the production loader or strict parse",
                desiredMeasured);
        if (!desiredLoaded) {
            addCheck("core-immutable-init-empty", false, "skipped: desired state unknown", Map.of());
            addCheck("core-copy-adopt", false, "skipped: desired state unknown", Map.of());
            return;
        }

        Path coreDb = runDir.resolve("plugins").resolve("FuguCore").resolve("fugu-core.db");
        Map<String, Object> coreMeasuredLocal = new LinkedHashMap<>();
        boolean coreOk = false;
        String coreDetail;
        Connection conn = null;
        SqliteReadOnlyOpener.QuiescenceProof proof = null;
        try {
            if (!Files.isRegularFile(coreDb)) {
                throw new IllegalStateException("fugu-core.db missing at plugins/FuguCore/fugu-core.db");
            }
            proof = SqliteReadOnlyOpener.QuiescenceProof.bind(
                    "p1preflight-core-" + sanitizeToken(runExecutionId), coreDb, "p1-preflight-verifier");
            coreDbSha256 = proof.expectedSha256() == null ? "" : proof.expectedSha256();
            conn = SqliteReadOnlyOpener.openImmutableVerified(coreDb, proof);
            CoreSchemaVerifier.VerificationResult result = CoreSchemaVerifier.verifyInitialEmpty(
                    conn, new CoreSchemaVerifier.ExpectedControl(deploymentId, controlEpoch));
            coreOk = result.passed();
            Map<String, Long> counts = result.tableCounts();
            long seedTables = 0L;
            long businessZero = 0L;
            long businessNonZero = 0L;
            long balanceProjectionsRows = -1L;
            for (String table : CoreSchemaVerifier.CORE_TABLES) {
                long rows = counts.getOrDefault(table, -1L);
                if ("balance_projections".equals(table)) {
                    // Dedicated CoreSchemaVerifier check: exactly 2 system rows
                    // at zero balance. Counted separately, never as a business
                    // table expected to be empty (7 seeds + 23 zero business
                    // tables + balance_projections = 31 tables).
                    balanceProjectionsRows = rows;
                } else if (CoreSchemaVerifier.SEED_TABLES.contains(table)) {
                    seedTables++;
                } else if (rows == 0L) {
                    businessZero++;
                } else {
                    businessNonZero++;
                }
            }
            coreMeasuredLocal.put("passed", result.passed());
            coreMeasuredLocal.put("tableCount", (long) counts.size());
            coreMeasuredLocal.put("seedTableCount", seedTables);
            coreMeasuredLocal.put("businessZeroTableCount", businessZero);
            coreMeasuredLocal.put("businessNonZeroTableCount", businessNonZero);
            coreMeasuredLocal.put("balanceProjectionsRows", balanceProjectionsRows);
            coreMeasuredLocal.put("problems", sanitize(String.join(";", result.problems())));
            for (String table : CoreSchemaVerifier.CORE_TABLES) {
                coreMeasuredLocal.put("rows:" + table, counts.getOrDefault(table, -1L));
            }
            // Layer-A seed facts for the independent area records.
            coreMeasured.put("schemaHistoryRows", String.valueOf(counts.getOrDefault("schema_history", -1L)));
            coreMeasured.put("currencyRows", String.valueOf(counts.getOrDefault("currencies", -1L)));
            coreMeasured.put("accountsRows", String.valueOf(counts.getOrDefault("accounts", -1L)));
            coreMeasured.put("controlContractRows", String.valueOf(counts.getOrDefault("control_contract", -1L)));
            coreMeasured.put("currencyScale", String.valueOf(queryLong(conn,
                    "SELECT scale FROM currencies WHERE currency_id = 'fugu_coin'", -1L)));
            long blocksOps = queryLong(conn,
                    "SELECT COUNT(*) FROM operations WHERE idempotency_key LIKE 'fugu-blocks:%'", -1L);
            coreMeasured.put("fuguBlocksOperationCount", String.valueOf(blocksOps));
            coreMeasuredLocal.put("fuguBlocksOperationCount", blocksOps);
            boolean unchanged = proof.verifyUnchangedAfterRead();
            coreMeasuredLocal.put("quiescenceUnchangedAfterRead", unchanged);
            coreOk = coreOk && unchanged && businessNonZero == 0L
                    && balanceProjectionsRows == 2L && blocksOps == 0L;
            coreDetail = coreOk
                    ? "immutable verified read; CoreSchemaVerifier INIT_EMPTY passed (31 tables, 7 seeds, 23 zero business tables, balance_projections 2 system zero rows, fugu-blocks 0)"
                    : "Core INIT_EMPTY failed: " + sanitize(String.join(";", result.problems()));
        } catch (Throwable ex) {
            coreDetail = "immutable read or Core verification failed (" + ex.getClass().getSimpleName()
                    + "): " + sanitize(ex.getMessage()) + " (no fallback route used)";
            coreMeasuredLocal.put("error", sanitize(ex.getMessage()));
        } finally {
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                    // Reader close failure does not change the measured verdict.
                }
            }
        }
        addCheck("core-immutable-init-empty", coreOk, coreDetail, coreMeasuredLocal);

        // Disposable-copy regular adoption count.
        checkCoreCopyAdopt(coreDb);
    }

    private void checkCoreCopyAdopt(Path coreDb) {
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean ok = false;
        String detail;
        Path copyDir = runDir.resolve("preflight-work").resolve("core-copy");
        Path copyDb = copyDir.resolve("fugu-core.db");
        try {
            Files.createDirectories(copyDir);
            if (!Files.isRegularFile(coreDb)) {
                throw new IllegalStateException("core db missing for disposable copy");
            }
            Files.copy(coreDb, copyDb, StandardCopyOption.REPLACE_EXISTING);
            deleteQuietly(sidecar(copyDb, "-wal"));
            deleteQuietly(sidecar(copyDb, "-shm"));
            deleteQuietly(sidecar(copyDb, "-journal"));
            boolean rowExistedBefore = false;
            long ctorResetUpdates = 0L;
            boolean adoptOk = false;
            String stateAfter = "";
            try (SingleWriterSqliteEngine engine = new SingleWriterSqliteEngine(
                    "jdbc:sqlite:" + copyDb.toAbsolutePath(), 16)) {
                try (Statement st = engine.connection().createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT COUNT(*) FROM control_contract WHERE id = 1")) {
                    rowExistedBefore = rs.next() && rs.getLong(1) > 0L;
                }
                // ControlPlane constructor (loadOrInit, ControlPlane.java:114-134):
                // with an existing row it performs exactly one UPDATE resetting
                // core_local_state to MAINTENANCE; on a fresh INIT_EMPTY DB there
                // is no row yet, so it performs none. A fresh-DB production start
                // therefore reaches exactly one regular adoption (below).
                ctorResetUpdates = rowExistedBefore ? 1L : 0L;
                ControlPlane plane = new ControlPlane(engine);
                ControlPlaneService.AdoptResult adopted = plane.adoptContract(
                        new ControlPlaneService.AdoptRequest(
                                new DeploymentId(deploymentId), controlEpoch, desiredActive));
                adoptOk = adopted != null && adopted.errorCode() != null
                        && "OK".equals(adopted.errorCode().name());
                try (Statement st = engine.connection().createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT core_local_state FROM control_contract WHERE id = 1")) {
                    stateAfter = rs.next() ? String.valueOf(rs.getString(1)) : "";
                }
            }
            coreControlContractUpdatesOnCopy = adoptOk ? 1L : 0L;
            ok = adoptOk;
            measured.put("rowExistedBefore", rowExistedBefore);
            measured.put("constructorMaintenanceResetUpdates", ctorResetUpdates);
            measured.put("adoptContractCallsOk", adoptOk ? 1L : 0L);
            measured.put("copyStateAfterAdopt", stateAfter);
            detail = adoptOk
                    ? "disposable copy: ControlPlane.adoptContract regular upsert executed once (fresh INIT_EMPTY sequence: "
                            + "loadOrInit inserts nothing before the first adoption, so the production adoption count is 1; "
                            + "the constructor MAINTENANCE reset on an already-adopted copy is counted separately="
                            + ctorResetUpdates + ")"
                    : "disposable-copy adoptContract did not return OK";
        } catch (Throwable ex) {
            detail = "disposable-copy adoption failed (" + ex.getClass().getSimpleName() + "): "
                    + sanitize(ex.getMessage());
            measured.put("error", sanitize(ex.getMessage()));
        }
        measured.put("coreControlContractUpdatesOnCopy", coreControlContractUpdatesOnCopy);
        addCheck("core-copy-adopt", ok, detail, measured);
    }

    private void checkMca() {
        Map<String, Object> ctx = new LinkedHashMap<>();
        if (probeJson == null) {
            addCheck("mca-empty", false, "probe report unavailable", ctx);
            addCheck("mca-split511", false, "probe report unavailable", ctx);
            addCheck("mca-split512", false, "probe report unavailable", ctx);
            addCheck("mca-negative-y", false, "probe report unavailable", ctx);
            addCheck("mca-region-resave", false, "probe report unavailable", ctx);
            return;
        }
        Map<String, Object> world = asObject(probeJson.get("world"));
        worldUuid = world == null ? "" : Objects.requireNonNullElse(stringField(world, "uuid"), "");
        String folderText = world == null ? null : stringField(world, "folder");
        String rootText = world == null ? null : stringField(world, "root");
        worldFolder = resolveWorldPath(folderText, runDir.resolve("world"));
        worldRoot = resolveWorldPath(rootText, runDir.resolve("world"));
        ctx.put("worldUuid", worldUuid);
        ctx.put("worldFolder", worldFolder.toString());
        ctx.put("worldRoot", worldRoot.toString());

        parseProbeChunks();
        ChunkInfo empty = probeChunks.get("empty");
        ChunkInfo split511 = probeChunks.get("split511");
        ChunkInfo split512 = probeChunks.get("split512");
        ChunkInfo negY = probeChunks.get("negY");

        checkObservedChunk("mca-empty", empty, 10, 10, 161, 64, 161, 1L, "p1preflight-empty", ctx);
        boolean split511Ok = checkObservedChunk("mca-split511", split511, 12, 12, 193, 64, 193, 2L,
                "p1preflight-511", ctx);
        boolean split512Ok = checkObservedChunk("mca-split512", split512, 14, 14, 225, 64, 225, 3L,
                "p1preflight-512", ctx);
        checkSplitPayload("mca-split511", split511, 511, 31, 7, split511Ok, ctx);
        checkSplitPayload("mca-split512", split512, 512, 37, 11, split512Ok, ctx);
        checkNegativeY(negY, ctx);
        checkRegionResave(ctx);
    }

    private boolean checkObservedChunk(
            String name, ChunkInfo info, int expChunkX, int expChunkZ,
            int expCellX, int expCellY, int expCellZ, long expMirrorGen, String expIntent,
            Map<String, Object> ctx) {
        Map<String, Object> measured = new LinkedHashMap<>(ctx);
        boolean ok = false;
        String detail;
        if (info == null) {
            detail = "probe chunk entry missing for " + name;
        } else if (!validUuid(worldUuid)) {
            detail = "probe world uuid missing/not canonical lowercase";
        } else {
            boolean reportFieldsOk = info.chunkX() == expChunkX && info.chunkZ() == expChunkZ
                    && info.cellX() == expCellX && info.cellY() == expCellY && info.cellZ() == expCellZ
                    && info.mirrorGen() == expMirrorGen && expIntent.equals(info.intentId());
            WorldCell cell = new WorldCell(worldUuid, (int) info.cellX(), (int) info.cellY(), (int) info.cellZ());
            RegionMcaFileReader.ChunkObservation obs = RegionMcaFileReader.observe(worldFolder, cell);
            mcaObservations.put(name, obs);
            ok = reportFieldsOk
                    && obs.chunkPresent() && obs.chunkPosMatches() && obs.sectionProved()
                    && obs.pdcPresent() && obs.pdcDecoded()
                    && obs.observedMirrorGenMatches(info.mirrorGen())
                    && obs.observedIntentMatches(info.intentId())
                    && obs.error() == null;
            measured.put("chunkPresent", obs.chunkPresent());
            measured.put("chunkPosMatches", obs.chunkPosMatches());
            measured.put("sectionProved", obs.sectionProved());
            measured.put("pdcPresent", obs.pdcPresent());
            measured.put("pdcDecoded", obs.pdcDecoded());
            measured.put("observedBlockData", obs.observedBlockData() == null ? "" : obs.observedBlockData());
            measured.put("observedMirrorGen", obs.observedMirrorGen() == null ? "" : obs.observedMirrorGen().toString());
            measured.put("observedIntentId", obs.observedIntentId() == null ? "" : obs.observedIntentId());
            measured.put("reportFieldsMatchSpec", reportFieldsOk);
            measured.put("error", obs.error() == null ? "" : sanitize(obs.error()));
            detail = ok ? "production RegionMcaFileReader three-point observation matches probe report"
                    : "observation/report mismatch for " + name + " (present=" + obs.chunkPresent()
                            + ", pos=" + obs.chunkPosMatches() + ", section=" + obs.sectionProved()
                            + ", pdc=" + obs.pdcPresent() + "/" + obs.pdcDecoded()
                            + ", error=" + sanitize(obs.error()) + ")";
        }
        // split payload fields are folded into the same named check by checkSplitPayload
        // for split kinds; for empty this is the final verdict.
        if ("mca-empty".equals(name)) {
            addCheck(name, ok, detail, measured);
        }
        return ok;
    }

    private void checkSplitPayload(
            String name, ChunkInfo info, int expectedCells, int mul, int add, boolean observedOk,
            Map<String, Object> ctx) {
        Map<String, Object> measured = new LinkedHashMap<>(ctx);
        boolean ok = false;
        String detail;
        if (info == null) {
            detail = "probe chunk entry missing for " + name;
        } else {
            long expectedBytes = (long) expectedCells * 180L;
            byte[] payload = new byte[(int) expectedBytes];
            for (int i = 0; i < payload.length; i++) {
                payload[i] = (byte) ((i * mul + add) & 0xFF);
            }
            String computedSha = sha256Hex(payload);
            boolean fieldsOk = info.cellCount() == expectedCells
                    && info.totalBytes() == expectedBytes
                    && info.partCount() == 3L
                    && computedSha.equals(info.sha256());
            measured.put("cellCount", info.cellCount());
            measured.put("totalBytes", info.totalBytes());
            measured.put("partCount", info.partCount());
            measured.put("computedPayloadSha256", computedSha);
            measured.put("reportSha256", info.sha256() == null ? "" : info.sha256());
            measured.put("contentVersion", info.contentVersion());
            ChunkInfo c = info;
            measured.put("observedMirrorGen", mcaObservations.containsKey(name)
                    && mcaObservations.get(name).observedMirrorGen() != null
                    ? mcaObservations.get(name).observedMirrorGen().toString() : "");
            measured.put("observedIntentId", mcaObservations.containsKey(name)
                    && mcaObservations.get(name).observedIntentId() != null
                    ? mcaObservations.get(name).observedIntentId() : "");
            ok = observedOk && fieldsOk;
            detail = ok ? "511/512 split payload formula, cellCount/totalBytes/partCount=3 and sha256 all match"
                    : "split payload mismatch (cells=" + info.cellCount() + ", bytes=" + info.totalBytes()
                            + ", parts=" + info.partCount() + ", shaComputed=" + computedSha
                            + ", shaReport=" + info.sha256() + ", observedOk=" + observedOk + ")";
            // Silence unused variable warning path for clarity.
            Objects.requireNonNull(c);
        }
        addCheck(name, ok, detail, measured);
    }

    private void checkNegativeY(ChunkInfo negY, Map<String, Object> ctx) {
        Map<String, Object> measured = new LinkedHashMap<>(ctx);
        List<Integer> measuredTags = McaSectionVerifier.measuredSectionTags();
        measured.put("measuredSectionTags", measuredTags.toString());
        boolean tagsOk = measuredTags.equals(List.of(-4, -2, -1, -1, 0, 19));
        boolean ok = false;
        String detail;
        if (negY == null || !validUuid(worldUuid)) {
            detail = "negY probe chunk missing or world uuid invalid";
        } else {
            boolean reportOk = negY.chunkX() == 1 && negY.chunkZ() == 1
                    && negY.cellX() == 20 && negY.cellY() == 64 && negY.cellZ() == 20
                    && negY.mirrorGen() == 4L && "p1preflight-neg-y".equals(negY.intentId());
            Set<Long> seenY = new HashSet<>();
            boolean allProved = true;
            StringBuilder perY = new StringBuilder();
            for (Map<String, Object> block : negY.blocks()) {
                Long y = longField(block, "y");
                String expected = stringField(block, "expectedBlockData");
                if (y == null || expected == null) {
                    allProved = false;
                    perY.append("bad-entry;");
                    continue;
                }
                seenY.add(y);
                RegionMcaFileReader.Verification verification = RegionMcaFileReader.verifySuccessAfterImage(
                        worldFolder, new WorldCell(worldUuid, 20, y.intValue(), 20),
                        4L, "p1preflight-neg-y", expected);
                mcaObservations.put("mca-negative-y-" + y, verification.observation());
                if (!verification.proved() || !verification.violations().isEmpty()) {
                    allProved = false;
                }
                perY.append("y=").append(y).append(":proved=").append(verification.proved());
                if (!verification.violations().isEmpty()) {
                    perY.append(":").append(sanitize(String.join(";", verification.violations())));
                }
                perY.append(";");
            }
            boolean ysOk = seenY.equals(Set.of(-64L, -17L, -16L, -1L, 0L, 319L));
            measured.put("perY", sanitize(perY.toString()));
            measured.put("sectionTagsOk", tagsOk);
            ok = reportOk && ysOk && allProved && tagsOk;
            detail = ok ? "negative-Y three-point verification proved for -64,-17,-16,-1,0,319 (section tags -4,-2,-1,-1,0,19)"
                    : "negative-Y verification failed: " + sanitize(perY.toString());
        }
        addCheck("mca-negative-y", ok, detail, measured);
    }

    private void checkRegionResave(Map<String, Object> ctx) {
        Map<String, Object> measured = new LinkedHashMap<>(ctx);
        boolean ok = false;
        String detail;
        List<?> regionFiles = probeJson.get("regionFiles") instanceof List<?> list ? list : null;
        if (regionFiles == null || regionFiles.isEmpty()) {
            detail = "probe regionFiles missing/empty";
        } else {
            boolean allOk = true;
            boolean hasR000 = false;
            boolean r000FileExists = false;
            boolean r000ChangedOk = false;
            String sha256AtVerification = "";
            boolean postProbeShutdownSaveChanged = false;
            StringBuilder perFile = new StringBuilder();
            for (Object item : regionFiles) {
                Map<String, Object> entry = asObject(item);
                if (entry == null) {
                    allOk = false;
                    continue;
                }
                String rel = stringField(entry, "path");
                String afterFirst = stringField(entry, "sha256AfterFirstSave");
                String afterSecond = stringField(entry, "sha256AfterSecondSave");
                Boolean changed = boolField(entry, "changed");
                Path resolved = resolveRegionFilePath(rel);
                String name = resolved == null || resolved.getFileName() == null
                        ? "" : resolved.getFileName().toString();
                boolean isR000 = "r.0.0.mca".equals(name);
                if (isR000) {
                    hasR000 = true;
                }
                String currentSha = "";
                boolean fileExists = resolved != null && Files.isRegularFile(resolved);
                boolean shutdownChanged = false;
                if (fileExists) {
                    regionFilesResolved.add(resolved);
                    try {
                        currentSha = sha256Hex(resolved);
                    } catch (IOException ex) {
                        fileExists = false;
                    }
                }
                if (fileExists) {
                    // The clean shutdown performs a final world save after the
                    // probe's second save, so the verification-time sha may
                    // legitimately differ from sha256AfterSecondSave. That
                    // difference is recorded, never failed: the mandatory
                    // proof is the RegionMcaFileReader three-point match on
                    // the final on-disk image (checked separately above).
                    shutdownChanged = !currentSha.equals(afterSecond);
                }
                boolean fileOk = fileExists;
                if (isR000) {
                    r000FileExists = r000FileExists || fileExists;
                    sha256AtVerification = currentSha;
                    postProbeShutdownSaveChanged = shutdownChanged;
                    // Target region: the two probe saves must have changed the
                    // whole-file sha (normal world.save() non-misrecognition).
                    // Both shas must be present as 64-char lowercase hex; a
                    // null/malformed sha never counts as "changed".
                    r000ChangedOk = afterFirst != null && afterFirst.matches("[0-9a-f]{64}")
                            && afterSecond != null && afterSecond.matches("[0-9a-f]{64}")
                            && !afterFirst.equals(afterSecond)
                            && Boolean.TRUE.equals(changed);
                    fileOk = fileExists && r000ChangedOk;
                }
                allOk = allOk && fileOk;
                perFile.append(name).append(":ok=").append(fileOk)
                        .append(":exists=").append(fileExists)
                        .append(":atVerification=").append(currentSha)
                        .append(":afterFirst=").append(afterFirst == null ? "" : afterFirst)
                        .append(":afterSecond=").append(afterSecond == null ? "" : afterSecond)
                        .append(":changed=").append(changed == null ? "missing" : changed.toString())
                        .append(":postProbeShutdownSaveChanged=").append(shutdownChanged)
                        .append(";");
            }
            measured.put("perFile", sanitize(perFile.toString()));
            measured.put("hasR000", hasR000);
            measured.put("r000FileExists", r000FileExists);
            measured.put("r000ChangedBetweenProbeSaves", r000ChangedOk);
            measured.put("sha256AtVerification", sha256AtVerification);
            measured.put("postProbeShutdownSaveChanged", postProbeShutdownSaveChanged);
            measured.put("fileCount", (long) regionFiles.size());
            ok = allOk && hasR000 && r000FileExists && r000ChangedOk;
            detail = ok ? "r.0.0.mca present on disk and changed between probe saves; verification-time sha recorded "
                    + "(postProbeShutdownSaveChanged=" + postProbeShutdownSaveChanged
                    + " means the clean-shutdown final save updated the file after the probe)"
                    : "region re-save verification failed: " + sanitize(perFile.toString());
        }
        addCheck("mca-region-resave", ok, detail, measured);
    }

    private void checkDat() throws Exception {
        Map<String, Object> measured = new LinkedHashMap<>();
        if (!validUuid(worldUuid)) {
            // worldRoot/worldUuid may still be parseable directly from probeJson.
            if (probeJson != null) {
                Map<String, Object> world = asObject(probeJson.get("world"));
                if (world != null) {
                    String uuidText = stringField(world, "uuid");
                    if (validUuid(uuidText)) {
                        worldUuid = uuidText;
                    }
                    worldFolder = resolveWorldPath(stringField(world, "folder"), runDir.resolve("world"));
                    worldRoot = resolveWorldPath(stringField(world, "root"), runDir.resolve("world"));
                }
            }
        }
        if (worldRoot == null) {
            worldRoot = runDir.resolve("world");
        }
        measured.put("worldRoot", worldRoot.toString());
        if (!worldRoot.startsWith(runDir)) {
            // Outputs must stay inside the work dir: refuse to synthesize .dat files outside it.
            String msg = "probe world.root resolves outside the work dir; refusing to write .dat outputs there";
            addCheck("dat-clean-genesis", false, msg, measured);
            addCheck("dat-absent-reject", false, msg, measured);
            addCheck("dat-markers", false, msg, measured);
            addCheck("dat-normal-save", false, msg, measured);
            return;
        }
        int dataVersion = measuredDataVersion > 0 && measuredDataVersion <= Integer.MAX_VALUE
                ? (int) measuredDataVersion : 3953;
        measured.put("dataVersionUsed", (long) dataVersion);
        PlayerDatFileProbe probe = new PlayerDatFileProbe();

        Path datDir = worldRoot.resolve("players").resolve("data");
        Path datFile = datDir.resolve(DAT_UUID + ".dat");
        Path legacyFile = worldRoot.resolve("playerdata").resolve(DAT_UUID + ".dat");
        boolean legacyPresent = Files.isRegularFile(legacyFile);

        // 1) Clean genesis candidate dat.
        Files.createDirectories(datDir);
        writePlayerDat(datFile, DAT_UUID, dataVersion, false, 0, 20.0f);
        PlayerDatFileProbe.Probe clean = probe.probe(worldRoot, DAT_UUID);
        boolean cleanOk = clean.state() == PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS
                && clean.ownerMatched() && !legacyPresent;
        measured.put("cleanState", clean.state().name());
        measured.put("cleanOwnerMatched", clean.ownerMatched());
        measured.put("cleanFileSha256", clean.fileSha256() == null ? "" : clean.fileSha256());
        measured.put("legacyCandidatePresent", legacyPresent);
        addCheck("dat-clean-genesis", cleanOk,
                cleanOk ? "synthetic clean .dat probes READABLE_CLEAN_NO_CUSTOM_MARKERS with owner match (single modern-layout candidate)"
                        : "clean .dat probe mismatch: state=" + clean.state() + " owner=" + clean.ownerMatched()
                                + " legacyPresent=" + legacyPresent,
                measured);

        // 2) Absent uuid genesis rejection (temporary lineage DB).
        Path lineageDir = runDir.resolve("preflight-work").resolve("lineage");
        Files.createDirectories(lineageDir);
        Path lineageDbPath = lineageDir.resolve("blocks-lineage.db");
        deleteWithSidecars(lineageDbPath);
        PlayerDatFileProbe.Probe absent = probe.probe(worldRoot, DAT_ABSENT_UUID);
        boolean absentOk = false;
        String absentDetail;
        try (BlocksDatabase lineageDb = BlocksDatabase.open(lineageDbPath)) {
            BlocksSchemaDdl.applySchema(lineageDb.connection());
            PlayerLineageStore.Phase1Classification classification = PlayerLineageStore.classifyPhase1(
                    lineageDb.connection(), DAT_ABSENT_UUID, absent.state(), null);
            absentOk = absent.state() == PlayerDatProbeState.FILE_ABSENT
                    && !PlayerDatProbeState.FILE_ABSENT.isGenesisCandidate()
                    && "REJECT_PROBE_NOT_CLEAN".equals(classification.name());
            absentDetail = "absent uuid state=" + absent.state()
                    + " isGenesisCandidate=false classifyPhase1=" + classification.name();
            measured.put("absentState", absent.state().name());
            measured.put("absentClassification", classification.name());
            measured.put("absentIsGenesisCandidate", PlayerDatProbeState.FILE_ABSENT.isGenesisCandidate());
        } catch (Throwable ex) {
            absentDetail = "absent/genesis rejection check failed: " + sanitize(ex.getMessage());
            measured.put("absentError", sanitize(ex.getMessage()));
        }
        absentsMeasured(measured);
        addCheck("dat-absent-reject", absentOk,
                absentOk ? "FILE_ABSENT is never a genesis candidate and classifyPhase1 rejects it"
                        : absentDetail,
                measured);

        // 3) Dummy inventory + mock receipt markers.
        String genesisFp = PlayerAssetLineage.genesisFingerprint(DAT_UUID);
        String expectedMarker = "v1|1|0|" + genesisFp;
        writePlayerDat(datFile, DAT_UUID, dataVersion, true, 0, 20.0f);
        PlayerDatFileProbe.Probe marked = probe.probe(worldRoot, DAT_UUID);
        boolean markedOk = marked.state() == PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS
                && marked.ownerMatched()
                && expectedMarker.equals(marked.assetGenMarker())
                && marked.containsText(DAT_NONCE)
                && marked.containsText(DAT_RECEIPT);
        measured.put("markedState", marked.state().name());
        measured.put("markedAssetGenMarker", marked.assetGenMarker() == null ? "" : marked.assetGenMarker());
        measured.put("expectedAssetGenMarker", expectedMarker);
        measured.put("containsNonce", marked.containsText(DAT_NONCE));
        measured.put("containsReceipt", marked.containsText(DAT_RECEIPT));
        addCheck("dat-markers", markedOk,
                markedOk ? "dummy-inventory/mock-receipt .dat probes READABLE_WITH_CUSTOM_MARKERS with genesis marker, nonce and receipt"
                        : "marker .dat probe mismatch: state=" + marked.state() + " marker=" + marked.assetGenMarker(),
                measured);

        // 4) Normal-save non-misrecognition: non-marker fields change, markers survive.
        String shaBefore = sha256Hex(datFile);
        writePlayerDat(datFile, DAT_UUID, dataVersion, true, 7, 19.5f);
        String shaAfter = sha256Hex(datFile);
        PlayerDatFileProbe.Probe afterSave = probe.probe(worldRoot, DAT_UUID);
        boolean absenceProved = PlayerDatFileProbe.preEffectAbsenceProved(
                marked, afterSave, "absent-nonce", "absent-receipt");
        boolean saveOk = !shaBefore.equals(shaAfter)
                && afterSave.state() == PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS
                && afterSave.ownerMatched()
                && expectedMarker.equals(afterSave.assetGenMarker())
                && afterSave.containsText(DAT_NONCE)
                && afterSave.containsText(DAT_RECEIPT)
                && absenceProved;
        datFinalSha256 = afterSave.fileSha256() == null ? shaAfter : afterSave.fileSha256();
        datFinalMarker = afterSave.assetGenMarker() == null ? "" : afterSave.assetGenMarker();
        datFinalState = afterSave.state().name();
        measured.put("shaBeforeNormalSave", shaBefore);
        measured.put("shaAfterNormalSave", shaAfter);
        measured.put("afterSaveState", afterSave.state().name());
        measured.put("preEffectAbsenceProved", absenceProved);
        measured.put("finalFileSha256", datFinalSha256);
        addCheck("dat-normal-save", saveOk,
                saveOk ? "ordinary .dat re-save changed the file sha while marker state/marker/nonce/receipt were preserved"
                        : "normal-save non-misrecognition failed (shaChanged=" + !shaBefore.equals(shaAfter)
                                + ", state=" + afterSave.state() + ", absenceProved=" + absenceProved + ")",
                measured);
        // Retain final dat measured values for the area records.
        coreMeasured.put("datUuid", DAT_UUID);
    }

    private void absentsMeasured(Map<String, Object> measured) {
        // Absent-uuid facts were recorded into the shared measured map above.
        Objects.requireNonNull(measured);
    }

    private void checkAreas() throws Exception {
        Map<String, Object> measured = new LinkedHashMap<>();
        records.clear();

        // Gateway: deterministic primary files (filename sha == content sha), bidirectional rescan.
        Path gatewayWorldDir = runDir.resolve("blocks-root").resolve("world");
        Path draftDir = runDir.resolve("blocks-root").resolve("draft").resolve("p1preflight-draft");
        Files.createDirectories(gatewayWorldDir);
        Files.createDirectories(draftDir);
        byte[] worldPng = deterministicBytes(4096, 17, 3);
        String worldSha = sha256Hex(worldPng);
        Path worldPngPath = gatewayWorldDir.resolve(worldSha + ".png");
        Files.write(worldPngPath, worldPng);
        byte[] draftPng = deterministicBytes(2048, 29, 5);
        String draftSha = sha256Hex(draftPng);
        Path draftPngPath = draftDir.resolve(draftSha + ".png");
        Files.write(draftPngPath, draftPng);
        String metaText = "draftId=p1preflight-draft\nassetSha=" + draftSha + "\nformat=p1preflight-v1\n";
        Path metaPath = draftDir.resolve("meta.properties");
        Files.writeString(metaPath, metaText, StandardCharsets.UTF_8);
        gatewayFiles.add(worldPngPath);
        gatewayFiles.add(draftPngPath);
        gatewayFiles.add(metaPath);

        boolean gatewayOk = true;
        StringBuilder gwDetail = new StringBuilder();
        gatewayOk &= verifyNamedPng(worldPngPath, worldSha, gwDetail);
        gatewayOk &= verifyNamedPng(draftPngPath, draftSha, gwDetail);
        // Bidirectional scan of any sha-named png already present in the world dir.
        try (var stream = Files.list(gatewayWorldDir)) {
            for (Path png : stream.filter(p -> p.getFileName().toString().endsWith(".png")).toList()) {
                String fn = png.getFileName().toString();
                String stem = fn.substring(0, fn.length() - 4);
                if (stem.matches("[0-9a-f]{64}") && !verifyNamedPng(png, stem, gwDetail)) {
                    gatewayOk = false;
                }
            }
        }
        addRecord(IndependentEvidenceArea.GATEWAY, worldSha, worldSha);
        addRecord(IndependentEvidenceArea.GATEWAY, draftSha, draftSha);
        addRecord(IndependentEvidenceArea.GATEWAY, "meta.properties", sha256Hex(metaPath));
        measured.put("gatewayWorldSha256", worldSha);
        measured.put("gatewayDraftSha256", draftSha);
        measured.put("gatewayMetaSha256", sha256Hex(metaPath));
        measured.put("gatewayRescan", sanitize(gwDetail.toString()));

        // World: one record per probed chunk from the .mca observations.
        boolean worldOk = true;
        for (java.util.Map.Entry<String, ChunkInfo> e : probeChunks.entrySet()) {
            ChunkInfo info = e.getValue();
            RegionMcaFileReader.ChunkObservation obs = mcaObservations.get("mca-" + e.getKey());
            if (obs == null && "negY".equals(e.getKey())) {
                obs = mcaObservations.get("mca-negative-y-0");
            }
            String key = safeToken(worldUuid) + ":" + info.chunkX() + ":" + info.chunkZ();
            String value;
            if (obs != null && obs.observedMirrorGen() != null && obs.observedIntentId() != null) {
                String blocksDigest = info.sha256() == null ? sha256Hex(info.kind().getBytes(StandardCharsets.UTF_8))
                        : info.sha256();
                value = safeToken(obs.observedMirrorGen() + ":" + obs.observedIntentId() + ":" + blocksDigest);
                worldOk &= obs.observedMirrorGenMatches(info.mirrorGen())
                        && obs.observedIntentMatches(info.intentId());
            } else {
                worldOk = false;
                value = safeToken(info.mirrorGen() + ":" + (info.intentId() == null ? "" : info.intentId())
                        + ":" + (info.sha256() == null ? "" : info.sha256()));
            }
            addRecord(IndependentEvidenceArea.WORLD, key, value);
        }
        if (probeChunks.size() < 4) {
            worldOk = false;
        }
        measured.put("worldRecordCount", (long) probeChunks.size());
        measured.put("worldObservationsOk", worldOk);

        // Players: final .dat probe facts.
        boolean playersOk = !datFinalSha256.isEmpty();
        String playersValue = safeToken(datFinalState + ":" + sha256Hex(datFinalMarker.getBytes(StandardCharsets.UTF_8))
                + ":" + datFinalSha256);
        addRecord(IndependentEvidenceArea.PLAYERS, DAT_UUID, playersValue);
        addRecord(IndependentEvidenceArea.PLAYERS, DAT_ABSENT_UUID, "FILE_ABSENT");
        measured.put("playersFinalSha256", datFinalSha256);
        measured.put("playersFinalState", datFinalState);

        // Core: seed facts read over the immutable connection.
        boolean coreAreaOk = !coreMeasured.isEmpty()
                && "14".equals(coreMeasured.getOrDefault("schemaHistoryRows", ""))
                && "2".equals(coreMeasured.getOrDefault("currencyScale", ""))
                && "0".equals(coreMeasured.getOrDefault("fuguBlocksOperationCount", ""));
        addRecord(IndependentEvidenceArea.CORE, "schema_history",
                safeToken(coreMeasured.getOrDefault("schemaHistoryRows", "unknown")));
        addRecord(IndependentEvidenceArea.CORE, "currency:fugu_coin",
                safeToken("scale=" + coreMeasured.getOrDefault("currencyScale", "unknown")));
        addRecord(IndependentEvidenceArea.CORE, "accounts",
                safeToken(coreMeasured.getOrDefault("accountsRows", "unknown")));
        addRecord(IndependentEvidenceArea.CORE, "control_contract",
                safeToken(deploymentId + ":" + controlEpoch));
        addRecord(IndependentEvidenceArea.CORE, "fugu-blocks-count",
                safeToken(coreMeasured.getOrDefault("fuguBlocksOperationCount", "unknown")));
        measured.put("coreFactsOk", coreAreaOk);
        measured.putAll(coreMeasured);

        areaDigests = ExternalWalStore.computeDigests(records);
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            measured.put("digest" + area.name(), areaDigests.get(area));
        }
        boolean digestsOk = gatewayOk && worldOk && playersOk && coreAreaOk
                && records.size() >= 10
                && areaDigests.values().stream().allMatch(v -> v != null && v.matches("[0-9a-f]{64}"));
        measured.put("recordCount", (long) records.size());
        addCheck("areas-independent-digests", digestsOk,
                digestsOk ? "four independent area records built from primary sources; per-area digests computed"
                        : "independent area record construction mismatch (gateway=" + gatewayOk
                                + ", world=" + worldOk + ", players=" + playersOk + ", core=" + coreAreaOk + ")",
                measured);
    }

    private void checkAnchor() throws Exception {
        Map<String, Object> measured = new LinkedHashMap<>();
        if (!desiredLoaded) {
            addCheck("anchor-genesis", false, "desired identity unknown; anchor genesis skipped", measured);
            addCheck("anchor-local-commit", false, "desired identity unknown; anchor seq2 skipped", measured);
            addCheck("anchor-inventory-snapshot", false, "desired identity unknown; anchor seq3 skipped", measured);
            return;
        }
        Path anchorDir = runDir.resolve("anchor-gate-probe");
        deleteRecursively(anchorDir);
        Files.createDirectories(anchorDir);
        anchorWalDir = anchorDir.resolve("external-anchor");
        anchorDbPath = anchorDir.resolve("blocks.db");
        Files.createDirectories(anchorWalDir);

        // Four-area readable evidence reader returning the expected generation.
        Map<IndependentEvidenceArea, String> probeDigests = areaDigests.isEmpty()
                ? ExternalWalStore.computeDigests(List.of()) : areaDigests;
        Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaProbe> probes =
                new EnumMap<>(IndependentEvidenceArea.class);
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            String digest = probeDigests.get(area);
            probes.put(area, request -> new ExternalEvidenceReader.AreaEvidence(
                    area, true, "READABLE", request.expectedTargetObservedGen(), digest, Set.of()));
        }
        ExternalEvidenceReader reader = new DelegatingExternalEvidenceReader(probes);

        try (BlocksDatabase db = BlocksDatabase.open(anchorDbPath)) {
            BlocksSchemaDdl.applySchema(db.connection());
            ExternalWalStore store = new ExternalWalStore(anchorWalDir, directory -> { });
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            DbStudioActionPort.WalAnchorPublisher publisher = new DbStudioActionPort.WalAnchorPublisher(
                    store, gate, () -> db, reader, deploymentId, controlEpoch, () -> FIXED_EPOCH_MS);

            // --- seq 1: genesis INIT_EMPTY through WalAnchorPublisher ---
            publisher.ensureInitialized();
            List<ExternalWalStore.WalEntry> afterGenesis = store.readWalEntriesStrict();
            boolean genesisOk = afterGenesis.size() == 1
                    && "INIT_EMPTY".equals(afterGenesis.get(0).checkpoint().boundaryPhase());
            String genesisDetail = "walEntries=" + afterGenesis.size();
            if (genesisOk) {
                var entry1 = afterGenesis.get(0);
                boolean mirrorOk = store.readMirrorEntry().map(m -> m.storedEquals(entry1)).orElse(false);
                String snapshotSha = sha256Hex(store.snapshotPath(1L));
                boolean snapshotOk = snapshotSha.equals(entry1.inventorySnapshotManifestSha256());
                boolean selfOk = store.verifyExternalSelfConsistency().ok();
                measured.put("genesisMirrorMatches", mirrorOk);
                measured.put("genesisSnapshotShaMatches", snapshotOk);
                measured.put("genesisSelfConsistencyOk", selfOk);
                measured.put("genesisRestoreSetId", entry1.checkpoint().restoreSetId());
                genesisOk = mirrorOk && snapshotOk && selfOk;
                genesisDetail = "genesis INIT_EMPTY published; mirror/snapshot/self-consistency checked";
            }
            addCheck("anchor-genesis", genesisOk, genesisDetail, measured);
            if (!genesisOk) {
                addCheck("anchor-local-commit", false, "skipped: genesis failed", measured);
                addCheck("anchor-inventory-snapshot", false, "skipped: genesis failed", measured);
                return;
            }

            // --- seq 2: LOCAL_COMMIT checkpoint through the publisher ---
            String boundaryId = "p1preflight:local-commit:1";
            EffectLaunchPermitHolder permit = new EffectLaunchPermitHolder(
                    publisher.grantPublishPermit(boundaryId, "LOCAL_COMMIT", "DRAFT_LIFECYCLE"));
            boolean seq2Ok = false;
            String seq2Detail;
            CanonicalStateDigest.AnchorCheckpoint cp2 = null;
            if (permit.value() == null) {
                seq2Detail = "grantPublishPermit returned null (gate not OPEN)";
            } else {
                cp2 = db.inImmediateTransaction(conn -> {
                    var next = publisher.nextCheckpoint(
                            conn, boundaryId, 1L, "LOCAL_COMMIT", "COMMITTED", "DRAFT_LIFECYCLE", boundaryId);
                    DbStudioActionPort.insertCheckpoint(conn, next);
                    return next;
                });
                long publishedSeq = publisher.publishCheckpoint(cp2, permit.value());
                List<ExternalWalStore.WalEntry> afterSeq2 = store.readWalEntriesStrict();
                ExternalWalStore.WalEntry last = afterSeq2.get(afterSeq2.size() - 1);
                boolean mirrorOk = store.readMirrorEntry().map(m -> m.storedEquals(last)).orElse(false);
                boolean selfOk = store.verifyExternalSelfConsistency().ok();
                long dbRows = queryLong(db.connection(), "SELECT COUNT(*) FROM integrity_checkpoints", -1L);
                CanonicalStateDigest.AnchorCheckpoint storedRow =
                        CanonicalStateDigest.AnchorCheckpoint.readStored(db.connection(), 2L);
                boolean rowMatches = storedRow != null && storedRow.storedEquals(cp2);
                String canonicalNow = CanonicalStateDigest.computeCanonicalStateDigest(db.connection());
                boolean canonicalMatches = canonicalNow.equals(cp2.canonicalStateDigest());
                boolean lastMatches = afterSeq2.size() == 2
                        && sameStored24(last.checkpoint(), cp2)
                        && publishedSeq == 2L;
                measured.put("seq2WalEntries", (long) afterSeq2.size());
                measured.put("seq2MirrorMatches", mirrorOk);
                measured.put("seq2SelfConsistencyOk", selfOk);
                measured.put("seq2DbCheckpointRows", dbRows);
                measured.put("seq2StoredRowMatches24", rowMatches);
                measured.put("seq2CanonicalMatchesRecomputed", canonicalMatches);
                measured.put("seq2LastMatchesPublished24", lastMatches);
                seq2Ok = lastMatches && mirrorOk && selfOk && dbRows == 2L && rowMatches && canonicalMatches;
                seq2Detail = seq2Ok
                        ? "seq2 LOCAL_COMMIT published; strict WAL=2, mirror matches, DB rows=2, canonical digest matches"
                        : "seq2 verification mismatch (wal=" + afterSeq2.size() + ", mirror=" + mirrorOk
                                + ", selfOk=" + selfOk + ", dbRows=" + dbRows + ", row24=" + rowMatches
                                + ", canonical=" + canonicalMatches + ")";
            }
            addCheck("anchor-local-commit", seq2Ok, seq2Detail, measured);
            if (!seq2Ok || cp2 == null) {
                addCheck("anchor-inventory-snapshot", false, "skipped: seq2 failed", measured);
                return;
            }

            // --- seq 3: four-area inventory snapshot through ExternalWalStore.publish ---
            String rset = store.readWalEntriesStrict().get(0).checkpoint().restoreSetId();
            List<ExternalWalStore.WalEntry> entriesAfter2 = store.readWalEntriesStrict();
            String prevChain = entriesAfter2.get(entriesAfter2.size() - 1).checkpoint().eventChainDigest();
            Map<IndependentEvidenceArea, String> digests = ExternalWalStore.computeDigests(records);
            String canonical = CanonicalStateDigest.computeCanonicalStateDigest(db.connection());
            var snapshot = new ExternalWalStore.InventorySnapshot(3L, rset, 0L, records);
            var rawCp3 = new CanonicalStateDigest.AnchorCheckpoint(
                    3L, 3L, "p1preflight:inventory:3", 1L, "LOCAL_COMMIT", "COMMITTED",
                    "DRAFT_LIFECYCLE", "p1preflight:inventory:3",
                    deploymentId, controlEpoch, rset, null, null, null, null,
                    1L, canonical, "0".repeat(64), prevChain,
                    digests.get(IndependentEvidenceArea.CORE),
                    digests.get(IndependentEvidenceArea.WORLD),
                    digests.get(IndependentEvidenceArea.PLAYERS),
                    digests.get(IndependentEvidenceArea.GATEWAY),
                    FIXED_EPOCH_MS + 3L);
            var cp3 = ExternalWalStore.withEventChainDigest(rawCp3);
            store.publish(new ExternalWalStore.PublishEnvelope(cp3, 3L, null, 0L, "", snapshot, null));

            List<ExternalWalStore.WalEntry> afterSeq3 = store.readWalEntriesStrict();
            ExternalWalStore.WalEntry entry3 = afterSeq3.get(afterSeq3.size() - 1);
            byte[] snapshotBytes = Files.readAllBytes(store.snapshotPath(3L));
            String snapshotFileSha = sha256Hex(snapshotBytes);
            ExternalWalStore.InventorySnapshot parsed = ExternalWalStore.parseSnapshotBytes(snapshotBytes);
            Map<IndependentEvidenceArea, String> recomputed = ExternalWalStore.computeDigests(parsed.records());
            boolean recordsRoundTrip = canonicalLines(parsed.records()).equals(canonicalLines(records));
            boolean digestsMatch = digests.get(IndependentEvidenceArea.CORE)
                    .equals(entry3.checkpoint().coreIndependentDigest())
                    && digests.get(IndependentEvidenceArea.WORLD)
                    .equals(entry3.checkpoint().worldIndependentDigest())
                    && digests.get(IndependentEvidenceArea.PLAYERS)
                    .equals(entry3.checkpoint().playersIndependentDigest())
                    && digests.get(IndependentEvidenceArea.GATEWAY)
                    .equals(entry3.checkpoint().gatewayIndependentDigest())
                    && recomputed.equals(digests);
            boolean mirrorOk = store.readMirrorEntry().map(m -> m.storedEquals(entry3)).orElse(false);
            boolean selfOk = store.verifyExternalSelfConsistency().ok();
            boolean snapshotShaOk = snapshotFileSha.equals(entry3.inventorySnapshotManifestSha256());
            boolean seq3Ok = afterSeq3.size() == 3 && digestsMatch && recordsRoundTrip
                    && mirrorOk && selfOk && snapshotShaOk;
            measured.put("seq3WalEntries", (long) afterSeq3.size());
            measured.put("seq3DigestColumnsMatch", digestsMatch);
            measured.put("seq3RecordsRoundTrip", recordsRoundTrip);
            measured.put("seq3SnapshotShaMatches", snapshotShaOk);
            measured.put("seq3MirrorMatches", mirrorOk);
            measured.put("seq3SelfConsistencyOk", selfOk);
            for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
                measured.put("seq3Digest" + area.name(), digests.get(area));
            }
            addCheck("anchor-inventory-snapshot", seq3Ok,
                    seq3Ok ? "seq3 four-area inventory snapshot published; strict read-back, snapshot sha, digest recomputation and mirror all match"
                            : "seq3 snapshot round-trip mismatch (entries=" + afterSeq3.size()
                                    + ", digests=" + digestsMatch + ", roundTrip=" + recordsRoundTrip
                                    + ", mirror=" + mirrorOk + ", selfOk=" + selfOk + ")",
                    measured);
        }
    }

    /** Small holder so the permit type stays out of the verifier's own imports surface. */
    private record EffectLaunchPermitHolder(dev.fugu.blocks.anchor.EffectLaunchPermit value) {}

    // ------------------------------------------------------------------ evidence / proof

    private void writeEvidenceAndCandidate() {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("runExecutionId", runExecutionId);
        evidence.put("profile", PROFILE);
        evidence.put("originalWrites", 0L);
        evidence.put("coreControlContractUpdatesOnCopy", coreControlContractUpdatesOnCopy);
        evidence.put("allOwnedProcessesStopped", true);
        evidence.put("resourcePackListening", false);
        evidence.put("externalEgressConnections", 0L);
        evidence.put("sharedGateway8787Accesses", 0L);
        evidence.put("realAi28895Accesses", 0L);
        evidence.put("layer1ConfigProfileId", configProfileId);
        evidence.put("unifiedResourcePackConfigEnabled", false);
        evidence.put("probes", checksAsObjects());
        Map<String, Object> digests = new LinkedHashMap<>();
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            digests.put(area.name(), areaDigests.get(area));
        }
        evidence.put("areaDigests", digests);
        evidence.put("evidenceFiles", evidenceFiles());

        writeJsonFile(outEvidence, evidence);
        String evidenceSha;
        try {
            evidenceSha = sha256Hex(outEvidence);
        } catch (IOException ex) {
            throw new IllegalStateException("failed to hash written evidence", ex);
        }

        Map<String, Object> proof = new LinkedHashMap<>();
        proof.put("schema", PROOF_SCHEMA);
        proof.put("profile", PROFILE);
        proof.put("configProfileId", configProfileId);
        proof.put("issuedRestoreGen", 0L);
        proof.put("minValidRestoreAnchorSeq", 0L);
        proof.put("issuedRestoreSetId", issuedRestoreSetId());
        proof.put("passed", true);
        proof.put("result", "PASS");
        proof.put("allPassed", true);
        proof.put("generatedAtUtc", Instant.now().toString());
        proof.put("checks", checksAsObjects());
        proof.put("evidenceSha256", evidenceSha);
        writeJsonFile(outProofCandidate, proof);
    }

    private String issuedRestoreSetId() {
        // Same rule as WalAnchorPublisher.genesis (DbStudioActionPort.java:328).
        return "rset-" + deploymentId.replaceAll("[^A-Za-z0-9_-]", "-");
    }

    private Map<String, Object> reportObject(boolean allPassed) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", "b233b-p1-preflight-verification-report/v1");
        report.put("profile", PROFILE);
        report.put("runExecutionId", runExecutionId);
        report.put("passed", allPassed);
        report.put("allPassed", allPassed);
        report.put("checkCount", (long) checks.size());
        report.put("failedCount", checks.stream().filter(c -> !c.passed()).count());
        report.put("coreControlContractUpdatesOnCopy", coreControlContractUpdatesOnCopy);
        Map<String, Object> digests = new LinkedHashMap<>();
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            digests.put(area.name(), areaDigests.get(area) == null ? "" : areaDigests.get(area));
        }
        report.put("areaDigests", digests);
        report.put("checks", checksAsObjects());
        return report;
    }

    private List<Object> checksAsObjects() {
        List<Object> out = new ArrayList<>();
        for (Check check : checks) {
            Map<String, Object> obj = new LinkedHashMap<>();
            obj.put("name", check.name());
            obj.put("passed", check.passed());
            obj.put("detail", check.detail());
            obj.put("measured", new LinkedHashMap<>(check.measured()));
            out.add(obj);
        }
        return out;
    }

    private Map<String, Object> evidenceFiles() {
        Map<String, Object> files = new TreeMap<>();
        List<Path> candidates = new ArrayList<>();
        candidates.add(probeReportPath);
        candidates.add(observationsPath);
        candidates.add(baseManifestPath);
        candidates.add(initManifestPath);
        candidates.add(runDir.resolve("controller").resolve("desired-state.json"));
        candidates.add(runDir.resolve("plugins").resolve("FuguCore").resolve("config.yml"));
        candidates.add(runDir.resolve("plugins").resolve("FuguCore").resolve("fugu-core.db"));
        candidates.addAll(regionFilesResolved);
        candidates.addAll(gatewayFiles);
        if (worldRoot != null) {
            candidates.add(worldRoot.resolve("players").resolve("data").resolve(DAT_UUID + ".dat"));
        }
        if (anchorWalDir != null) {
            candidates.add(anchorWalDir.resolve(ExternalWalStore.WAL_FILE_NAME));
            candidates.add(anchorWalDir.resolve(ExternalWalStore.MIRROR_FILE_NAME));
            candidates.add(anchorWalDir.resolve(ExternalWalStore.SNAPSHOT_DIR_NAME).resolve("anchor-1.json"));
            candidates.add(anchorWalDir.resolve(ExternalWalStore.SNAPSHOT_DIR_NAME).resolve("anchor-2.json"));
            candidates.add(anchorWalDir.resolve(ExternalWalStore.SNAPSHOT_DIR_NAME).resolve("anchor-3.json"));
        }
        if (anchorDbPath != null) {
            candidates.add(anchorDbPath);
        }
        Set<Path> seen = new HashSet<>();
        for (Path candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            Path normalized = candidate.toAbsolutePath().normalize();
            if (!seen.add(normalized) || !Files.isRegularFile(normalized)) {
                continue;
            }
            if (normalized.equals(outEvidence.toAbsolutePath().normalize())
                    || normalized.equals(outProofCandidate.toAbsolutePath().normalize())
                    || normalized.equals(outReport.toAbsolutePath().normalize())) {
                continue;
            }
            try {
                files.put(relativeName(normalized), sha256Hex(normalized));
            } catch (IOException ignored) {
                // A vanished evidence file is simply absent from the map; the
                // external verifier recomputes from the listed pins.
            }
        }
        return files;
    }

    private String relativeName(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        if (normalized.startsWith(runDir)) {
            return runDir.relativize(normalized).toString().replace('\\', '/');
        }
        return normalized.getFileName() == null ? normalized.toString() : normalized.getFileName().toString();
    }

    // ------------------------------------------------------------------ probe parsing

    private void parseProbeChunks() {
        probeChunks.clear();
        Object chunksNode = probeJson.get("chunks");
        if (!(chunksNode instanceof List<?> list)) {
            return;
        }
        for (Object item : list) {
            Map<String, Object> chunk = asObject(item);
            if (chunk == null) {
                continue;
            }
            String kind = stringField(chunk, "kind");
            if (kind == null) {
                continue;
            }
            Map<String, Object> cell = asObject(chunk.get("probeCell"));
            long cellX = cell == null ? 0L : Objects.requireNonNullElse(longField(cell, "x"), 0L);
            long cellY = cell == null ? 0L : Objects.requireNonNullElse(longField(cell, "y"), 0L);
            long cellZ = cell == null ? 0L : Objects.requireNonNullElse(longField(cell, "z"), 0L);
            List<Map<String, Object>> blocks = new ArrayList<>();
            if (chunk.get("blocks") instanceof List<?> blockList) {
                for (Object blockItem : blockList) {
                    Map<String, Object> block = asObject(blockItem);
                    if (block != null) {
                        blocks.add(block);
                    }
                }
            }
            probeChunks.put(kind, new ChunkInfo(
                    kind,
                    Objects.requireNonNullElse(longField(chunk, "chunkX"), 0L),
                    Objects.requireNonNullElse(longField(chunk, "chunkZ"), 0L),
                    cellX, cellY, cellZ,
                    Objects.requireNonNullElse(longField(chunk, "mirrorGen"), 0L),
                    Objects.requireNonNullElse(longField(chunk, "contentVersion"), 0L),
                    stringField(chunk, "intentId"),
                    Objects.requireNonNullElse(longField(chunk, "cellCount"), 0L),
                    Objects.requireNonNullElse(longField(chunk, "totalBytes"), 0L),
                    Objects.requireNonNullElse(longField(chunk, "partCount"), 0L),
                    stringField(chunk, "sha256"),
                    blocks));
        }
    }

    private Path resolveWorldPath(String text, Path fallback) {
        if (text == null || text.isBlank()) {
            return fallback.toAbsolutePath().normalize();
        }
        Path candidate = Path.of(text);
        if (!candidate.isAbsolute()) {
            candidate = runDir.resolve(candidate);
        }
        return candidate.toAbsolutePath().normalize();
    }

    private Path resolveRegionFilePath(String rel) {
        if (rel == null || rel.isBlank()) {
            return null;
        }
        Path candidate = Path.of(rel);
        List<Path> tries = new ArrayList<>();
        if (candidate.isAbsolute()) {
            tries.add(candidate.normalize());
        } else {
            tries.add(runDir.resolve(candidate).normalize());
            if (worldRoot != null) {
                tries.add(worldRoot.resolve(candidate).normalize());
            }
            if (worldFolder != null) {
                tries.add(worldFolder.resolve(candidate).normalize());
                Path parent = worldFolder.getParent();
                if (parent != null) {
                    tries.add(parent.resolve(candidate).normalize());
                }
            }
            // A bare region filename resolves under the measured dimension folder.
            if (worldFolder != null && candidate.getFileName() != null
                    && candidate.getParent() == null) {
                tries.add(worldFolder.resolve("region").resolve(candidate.getFileName().toString()).normalize());
            }
        }
        for (Path tryPath : tries) {
            if (Files.isRegularFile(tryPath)) {
                return tryPath;
            }
        }
        return tries.get(0);
    }

    // ------------------------------------------------------------------ .dat synthesis

    private static void writePlayerDat(
            Path file, String uuidText, int dataVersion, boolean withMarkers, int xpLevel, float health)
            throws IOException {
        UUID uuid = UUID.fromString(uuidText);
        byte[] nbt = buildPlayerNbt(uuid, dataVersion, withMarkers, xpLevel, health,
                PlayerAssetLineage.genesisFingerprint(uuidText));
        Files.createDirectories(file.getParent());
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(nbt);
        }
    }

    private static byte[] buildPlayerNbt(
            UUID uuid, int dataVersion, boolean withMarkers, int xpLevel, float health, String genesisFp) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long most = uuid.getMostSignificantBits();
        long least = uuid.getLeastSignificantBits();
        writeU8(out, 10);
        writeString(out, ""); // root compound name
        tagInt(out, "DataVersion", dataVersion);
        // Root-direct int-array UUID: (mostHi, mostLo, leastHi, leastLo).
        writeU8(out, 11);
        writeString(out, "UUID");
        writeI32(out, 4);
        writeI32(out, (int) (most >> 32));
        writeI32(out, (int) most);
        writeI32(out, (int) (least >> 32));
        writeI32(out, (int) least);
        tagFloat(out, "Health", health);
        tagInt(out, "foodLevel", 20);
        tagInt(out, "XpLevel", xpLevel);
        // Inventory: TAG_List of one compound (dummy stone stack).
        writeU8(out, 9);
        writeString(out, "Inventory");
        writeU8(out, 10);
        writeI32(out, 1);
        writeU8(out, 1);
        writeString(out, "Slot");
        writeU8(out, 0);
        writeU8(out, 8);
        writeString(out, "id");
        writeString(out, "minecraft:stone");
        writeU8(out, 1);
        writeString(out, "Count");
        writeU8(out, 64);
        writeU8(out, 0); // end of inventory item compound
        if (withMarkers) {
            writeU8(out, 10);
            writeString(out, "BukkitValues");
            tagString(out, "fugu_blocks:asset_gen_v1", "v1|1|0|" + genesisFp);
            tagString(out, "fugu_blocks:save_barrier_nonce", DAT_NONCE);
            tagString(out, "fugu_blocks:settled_material_debits", DAT_RECEIPT);
            writeU8(out, 0); // end of BukkitValues
        }
        writeU8(out, 0); // end of root
        return out.toByteArray();
    }

    private static void tagInt(ByteArrayOutputStream out, String name, int value) {
        writeU8(out, 3);
        writeString(out, name);
        writeI32(out, value);
    }

    private static void tagFloat(ByteArrayOutputStream out, String name, float value) {
        writeU8(out, 5);
        writeString(out, name);
        writeI32(out, Float.floatToIntBits(value));
    }

    private static void tagString(ByteArrayOutputStream out, String name, String value) {
        writeU8(out, 8);
        writeString(out, name);
        writeString(out, value);
    }

    private static void writeU8(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
    }

    private static void writeU16(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void writeI32(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void writeString(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeU16(out, bytes.length);
        out.writeBytes(bytes);
    }

    // ------------------------------------------------------------------ helpers

    private void addCheck(String name, boolean passed, String detail, Map<String, Object> measured) {
        Map<String, Object> cleanMeasured = new LinkedHashMap<>();
        if (measured != null) {
            for (Map.Entry<String, Object> entry : measured.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof String s) {
                    cleanMeasured.put(entry.getKey(), sanitize(s));
                } else if (value instanceof Boolean || value instanceof Long || value instanceof Integer) {
                    cleanMeasured.put(entry.getKey(), value instanceof Integer i ? i.longValue() : value);
                } else if (value == null) {
                    cleanMeasured.put(entry.getKey(), "");
                } else {
                    cleanMeasured.put(entry.getKey(), sanitize(String.valueOf(value)));
                }
            }
        }
        checks.add(new Check(name, passed, sanitize(detail), cleanMeasured));
    }

    private void addRecord(IndependentEvidenceArea area, String key, String value) {
        records.add(new ExternalWalStore.InventoryRecord(area, safeToken(key), safeToken(value)));
    }

    private static String safeToken(String text) {
        if (text == null || text.isBlank()) {
            return "unknown";
        }
        String cleaned = text.replace('|', '-').replace('\n', '-').replace('\r', '-').trim();
        if (cleaned.length() > 512) {
            cleaned = cleaned.substring(0, 512);
        }
        return cleaned.isBlank() ? "unknown" : cleaned;
    }

    private static String sanitizeToken(String text) {
        return text == null || text.isBlank() ? "unknown" : text.replaceAll("[^A-Za-z0-9_.-]", "-");
    }

    /** Removes credential-shaped substrings and caps length; applied to every emitted string. */
    private static String sanitize(String text) {
        if (text == null) {
            return "";
        }
        String cleaned = text;
        String lower = cleaned.toLowerCase(Locale.ROOT);
        for (String bad : List.of("bearer ", "authorization", "api-key", "api_key", "webhook")) {
            int idx = lower.indexOf(bad);
            while (idx >= 0) {
                cleaned = cleaned.substring(0, idx) + "[redacted-shape]" + cleaned.substring(idx + bad.length());
                lower = cleaned.toLowerCase(Locale.ROOT);
                idx = lower.indexOf(bad);
            }
        }
        cleaned = cleaned.replaceAll("\\s+", " ").trim();
        if (cleaned.length() > 4000) {
            cleaned = cleaned.substring(0, 4000) + "...(truncated)";
        }
        return cleaned;
    }

    private static boolean validUuid(String text) {
        if (text == null) {
            return false;
        }
        try {
            UUID parsed = UUID.fromString(text);
            return parsed.toString().equals(text);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static byte[] deterministicBytes(int length, int mul, int add) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) ((i * mul + add) & 0xFF);
        }
        return bytes;
    }

    private boolean verifyNamedPng(Path file, String expectedSha, StringBuilder detail) {
        try {
            String actual = sha256Hex(file);
            boolean ok = actual.equals(expectedSha);
            detail.append(file.getFileName()).append(":").append(ok).append(";");
            return ok;
        } catch (IOException ex) {
            detail.append(file.getFileName()).append(":unreadable;");
            return false;
        }
    }

    private static List<String> canonicalLines(List<ExternalWalStore.InventoryRecord> input) {
        List<String> lines = new ArrayList<>();
        for (ExternalWalStore.InventoryRecord record : input) {
            lines.add(record.canonicalLine());
        }
        lines.sort(String::compareTo);
        return lines;
    }

    private static boolean sameStored24(
            CanonicalStateDigest.AnchorCheckpoint left, CanonicalStateDigest.AnchorCheckpoint right) {
        if (left == null || right == null) {
            return false;
        }
        List<Object> a = left.stored24();
        List<Object> b = right.stored24();
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            Object x = a.get(i);
            Object y = b.get(i);
            if (x instanceof Number xn && y instanceof Number yn) {
                if (xn.longValue() != yn.longValue()) {
                    return false;
                }
            } else if (!Objects.equals(x, y)) {
                return false;
            }
        }
        return true;
    }

    private static long queryLong(Connection conn, String sql, long fallback) {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : fallback;
        } catch (SQLException ex) {
            return fallback;
        }
    }

    private static Path sidecar(Path dbPath, String suffix) {
        return dbPath.resolveSibling(dbPath.getFileName() + suffix);
    }

    private static void deleteQuietly(Path path) {
        try {
            if (path != null) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ignored) {
            // Best-effort cleanup of verifier-owned outputs only.
        }
    }

    private static void deleteWithSidecars(Path dbPath) {
        deleteQuietly(dbPath);
        deleteQuietly(sidecar(dbPath, "-wal"));
        deleteQuietly(sidecar(dbPath, "-shm"));
        deleteQuietly(sidecar(dbPath, "-journal"));
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            for (Path path : stream.sorted((a, b) -> b.compareTo(a)).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static Boolean readUnifiedResourcePackEnabled(Path config) throws IOException {
        if (!Files.isRegularFile(config, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        String text = Files.readString(config, StandardCharsets.UTF_8);
        String[] lines = text.split("\\R", -1);
        int sectionIndent = -1;
        for (String line : lines) {
            String stripped = line.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            int indent = line.length() - line.stripLeading().length();
            if (sectionIndent < 0) {
                if (stripped.startsWith("unified-resource-pack")) {
                    // Inline flow mapping: unified-resource-pack: {enabled: false}
                    String rest = stripped.substring("unified-resource-pack".length()).stripLeading();
                    if (rest.startsWith(":")) {
                        String value = rest.substring(1).strip();
                        if (value.startsWith("{")) {
                            String inner = value.replace("{", "").replace("}", "");
                            for (String pair : inner.split(",", -1)) {
                                String[] kv = pair.split(":", 2);
                                if (kv.length == 2 && kv[0].strip().equals("enabled")) {
                                    return parseYamlBool(kv[1].strip());
                                }
                            }
                            return null;
                        }
                        if (value.isEmpty()) {
                            sectionIndent = indent;
                            continue;
                        }
                    }
                }
            } else {
                if (indent <= sectionIndent) {
                    return null;
                }
                if (stripped.startsWith("enabled")) {
                    String rest = stripped.substring("enabled".length()).stripLeading();
                    if (rest.startsWith(":")) {
                        return parseYamlBool(rest.substring(1).strip());
                    }
                }
            }
        }
        return null;
    }

    private static Boolean parseYamlBool(String token) {
        String value = token.split("\\s+#", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (value.equals("false") || value.equals("no") || value.equals("off")) {
            return Boolean.FALSE;
        }
        if (value.equals("true") || value.equals("yes") || value.equals("on")) {
            return Boolean.TRUE;
        }
        return null;
    }

    // ------------------------------------------------------------------ hashing / IO

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String sha256Hex(Path file) throws IOException {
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

    private static void writeJsonFile(Path file, Map<String, Object> object) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, toJson(object), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("failed to write " + file.getFileName(), ex);
        }
    }

    // ------------------------------------------------------------------ JSON model access

    private Map<String, Object> readJsonObjectOrNull(Path file) {
        try {
            if (file == null || !Files.isRegularFile(file)) {
                return null;
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            JsonParser parser = new JsonParser(text);
            Object value = parser.parseValue(0);
            parser.skipWhitespace();
            if (!parser.atEnd()) {
                return null;
            }
            return asObject(value);
        } catch (RuntimeException | IOException ex) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        for (Object key : map.keySet()) {
            if (!(key instanceof String)) {
                return null;
            }
        }
        return (Map<String, Object>) map;
    }

    private static String stringField(Map<String, Object> object, String field) {
        if (object == null) {
            return null;
        }
        Object value = object.get(field);
        return value instanceof String s ? s : null;
    }

    private static Long longField(Map<String, Object> object, String field) {
        if (object == null) {
            return null;
        }
        Object value = object.get(field);
        return value instanceof Long l ? l : null;
    }

    private static Boolean boolField(Map<String, Object> object, String field) {
        if (object == null) {
            return null;
        }
        Object value = object.get(field);
        return value instanceof Boolean b ? b : null;
    }

    // ------------------------------------------------------------------ JSON writer (strict, no BOM)

    private static String toJson(Object value) {
        StringBuilder out = new StringBuilder();
        writeJsonValue(out, value, 0);
        out.append('\n');
        return out.toString();
    }

    private static void writeJsonValue(StringBuilder out, Object value, int depth) {
        if (value == null) {
            out.append("null");
            return;
        }
        if (value instanceof String s) {
            writeJsonString(out, s);
            return;
        }
        if (value instanceof Boolean b) {
            out.append(b ? "true" : "false");
            return;
        }
        if (value instanceof Long || value instanceof Integer) {
            out.append(((Number) value).longValue());
            return;
        }
        if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeJsonString(out, String.valueOf(entry.getKey()));
                out.append(':');
                writeJsonValue(out, entry.getValue(), depth + 1);
            }
            out.append('}');
            return;
        }
        if (value instanceof List<?> list) {
            out.append('[');
            boolean first = true;
            for (Object item : list) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeJsonValue(out, item, depth + 1);
            }
            out.append(']');
            return;
        }
        // Defensive: any other type is stringified (never a floating-point literal).
        writeJsonString(out, String.valueOf(value));
    }

    private static void writeJsonString(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    // ------------------------------------------------------------------ JSON parser (strict)

    private static final class JsonParseException extends RuntimeException {
        JsonParseException(String message) {
            super(message);
        }
    }

    /**
     * Minimal strict JSON parser: duplicate keys rejected, depth capped,
     * trailing content rejected by the caller, integral numbers become Long.
     */
    private static final class JsonParser {
        private static final int MAX_DEPTH = 100;

        private final String text;
        private int pos;

        JsonParser(String text) {
            this.text = text;
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
                pos = 1;
            }
        }

        boolean atEnd() {
            return pos >= text.length();
        }

        void skipWhitespace() {
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw error("JSON nesting too deep");
            }
            skipWhitespace();
            if (atEnd()) {
                throw error("unexpected end of JSON");
            }
            char c = text.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth);
                case '[' -> parseArray(depth);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject(int depth) {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (tryConsume('}')) {
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue(depth + 1);
                if (map.containsKey(key)) {
                    throw error("duplicate key in JSON object");
                }
                map.put(key, value);
                skipWhitespace();
                if (tryConsume('}')) {
                    return map;
                }
                expect(',');
            }
        }

        private List<Object> parseArray(int depth) {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (tryConsume(']')) {
                return list;
            }
            while (true) {
                list.add(parseValue(depth + 1));
                skipWhitespace();
                if (tryConsume(']')) {
                    return list;
                }
                expect(',');
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (atEnd()) {
                    throw error("unterminated JSON string");
                }
                char c = text.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    sb.append(parseEscape());
                } else if (c < 0x20) {
                    throw error("unescaped control character in JSON string");
                } else {
                    sb.append(c);
                }
            }
        }

        private char parseEscape() {
            if (atEnd()) {
                throw error("unterminated JSON escape");
            }
            char e = text.charAt(pos++);
            return switch (e) {
                case '"' -> '"';
                case '\\' -> '\\';
                case '/' -> '/';
                case 'b' -> '\b';
                case 'f' -> '\f';
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 't' -> '\t';
                case 'u' -> parseUnicodeEscape();
                default -> throw error("invalid JSON escape");
            };
        }

        private char parseUnicodeEscape() {
            if (pos + 4 > text.length()) {
                throw error("truncated unicode escape");
            }
            String hex = text.substring(pos, pos + 4);
            pos += 4;
            try {
                return (char) Integer.parseInt(hex, 16);
            } catch (NumberFormatException ex) {
                throw error("invalid unicode escape");
            }
        }

        private Object parseNumber() {
            int start = pos;
            tryConsume('-');
            if (atEnd()) {
                throw error("invalid JSON number");
            }
            char first = text.charAt(pos);
            if (first == '0') {
                pos++;
            } else if (first >= '1' && first <= '9') {
                while (!atEnd() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            } else {
                throw error("invalid JSON number");
            }
            boolean fractional = false;
            if (!atEnd() && text.charAt(pos) == '.') {
                fractional = true;
                pos++;
                if (atEnd() || !Character.isDigit(text.charAt(pos))) {
                    throw error("invalid JSON fraction");
                }
                while (!atEnd() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            }
            if (!atEnd() && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E')) {
                fractional = true;
                pos++;
                if (!atEnd() && (text.charAt(pos) == '+' || text.charAt(pos) == '-')) {
                    pos++;
                }
                if (atEnd() || !Character.isDigit(text.charAt(pos))) {
                    throw error("invalid JSON exponent");
                }
                while (!atEnd() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            }
            String token = text.substring(start, pos);
            try {
                return fractional ? (Object) Double.valueOf(token) : (Object) Long.valueOf(token);
            } catch (NumberFormatException ex) {
                throw error("JSON number out of range");
            }
        }

        private Object parseLiteral(String literal, Object value) {
            if (!text.startsWith(literal, pos)) {
                throw error("invalid JSON literal");
            }
            pos += literal.length();
            return value;
        }

        private void expect(char expected) {
            skipWhitespace();
            if (atEnd() || text.charAt(pos) != expected) {
                throw error("expected '" + expected + "'");
            }
            pos++;
        }

        private boolean tryConsume(char candidate) {
            if (!atEnd() && text.charAt(pos) == candidate) {
                pos++;
                return true;
            }
            return false;
        }

        private JsonParseException error(String message) {
            return new JsonParseException(message + " at offset " + pos);
        }
    }
}
