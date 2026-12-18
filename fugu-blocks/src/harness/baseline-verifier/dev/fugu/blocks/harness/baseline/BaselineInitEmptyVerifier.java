package dev.fugu.blocks.harness.baseline;

import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksSchemaDdl;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.plugin.PlayerDatFileProbe;
import dev.fugu.blocks.verify.CoreSchemaVerifier;
import dev.fugu.blocks.world.RegionMcaFileReader;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lane V independent verifier for B-233b BASELINE-INIT-EMPTY (plan 6.5).
 *
 * <p>Runs after all owned processes have stopped, against one isolated work
 * directory. Every measurement is recomputed from primary sources with the
 * production read-only verifiers; the sealed image and evidence are written
 * only when every check passes. No credential-shaped material and no live
 * config secret value is ever emitted to report, evidence, manifest or log.
 * JSON parsing is the strict P1-style parser (duplicate keys and trailing
 * data rejected). Compilation requires the production classes including
 * {@code RegionMcaFileReader.scanCustomMarkers} (plan 6.1).
 */
public final class BaselineInitEmptyVerifier {

    private static final String PROFILE = "BASELINE-INIT-EMPTY";
    private static final String BASE_SCHEMA = "b233b-layer1-base-manifest/v1";
    private static final String INIT_SCHEMA = "b233b-layer2-run-init-manifest/v1";
    private static final String P1_PROOF_SCHEMA = "b233b-p1-preflight-proof/v1";
    private static final String PROBE_SCHEMA = "b233b-baseline-probe/v1";
    private static final String WIRE_SCHEMA = "b233b-baseline-wire-probe/v1";
    private static final String REPORT_SCHEMA = "b233b-baseline-verification-report/v1";
    private static final String SEALED_SCHEMA = "b233b-sealed-baseline-a-manifest/v1";
    private static final String DEPLOYMENT_ID = "deploy-s3-paper-26.2-87";
    private static final long CONTROL_EPOCH = 1L;
    private static final String SEALED_ID_PATTERN = "^sealed-[0-9a-f]{32}$";
    private static final String HEX64_PATTERN = "^[0-9a-f]{64}$";
    private static final Set<Long> FORBIDDEN_PORTS =
            Set.of(8787L, 28895L, 25565L, 1123L, 1124L, 1125L, 25575L, 25576L, 25577L);
    private static final List<String> MANDATORY_ARTIFACTS = List.of(
            "paper", "fuguCore", "fuguBlocks", "vaultUnlocked", "blockgenWorker", "mediaGateway",
            "mockAi", "preflightProbe", "coreConfigTemplate", "fuguBlocksConfigTemplate",
            "serverPropertiesTemplate", "paperGlobalConfigTemplate", "vaultConfigTemplate",
            "bStatsConfigTemplate", "fastStatsConfigTemplate", "paperRuntimeManifest");
    private static final List<IndependentEvidenceArea> AREA_ORDER = List.of(
            IndependentEvidenceArea.CORE, IndependentEvidenceArea.WORLD,
            IndependentEvidenceArea.PLAYERS, IndependentEvidenceArea.GATEWAY);
    private static final Pattern SK_TOKEN_PATTERN =
            Pattern.compile("(?i)(?<![a-z0-9])sk-[a-z0-9_-]+");
    private static final Pattern CREDENTIAL_SHAPE_PATTERN =
            Pattern.compile("(?i)(bearer |authorization|api-key|api_key|webhook)");

    private record Check(String name, boolean passed, String detail, Map<String, Object> measured) {}

    private record SealedFile(String rel, Path src, long size, String sha256) {}

    private record SealedPlan(List<SealedFile> files, List<String> directories) {}

    private final Path runDir;
    private final Path probeReportPath;
    private final Path wireReportPath;
    private final Path observationsPath;
    private final Path baseManifestPath;
    private final Path initManifestPath;
    private final Path p1ProofPath;
    private final Path outEvidence;
    private final Path outCandidate;
    private final Path outReport;
    private final boolean outputEscaped;

    private final List<Check> checks = new ArrayList<>();
    private final List<String> secretValues = new ArrayList<>();

    private Map<String, Object> baseJson;
    private Map<String, Object> initJson;
    private Map<String, Object> p1Json;
    private Map<String, Object> supervisorJson;
    private Map<String, Object> probeJson;
    private Map<String, Object> wireJson;
    private Map<String, Object> observationsJson;

    private String configProfileId = "";
    private String runExecutionId = "";
    private String sealedRestoreSetId = "";
    private final Map<String, Long> initPorts = new LinkedHashMap<>();

    private final Map<String, String> blocksFlat = new LinkedHashMap<>();
    private final Map<String, List<String>> blocksLists = new LinkedHashMap<>();
    private String coreCopySetId = "";
    private String coreCopyGenerationProof = "";

    private boolean coreDbOk;
    private Map<String, Long> coreTableCounts = Map.of();
    private Map<String, Long> corePostRunBusinessCounts = Map.of();
    private long coreOperationCount = -1L;
    private long corePostingCount = -1L;
    private boolean coreStartupInitialEmptyVerifiedByCopy;
    private String coreDbSha256 = "";
    private long coreDbSize = -1L;
    private String coreCopySha256 = "";
    private long coreCopySize = -1L;

    private CanonicalStateDigest.AnchorCheckpoint blocksCheckpoint;
    private String blocksDbSha256 = "";
    private long blocksDbSize = -1L;
    private final Map<IndependentEvidenceArea, String> emptyDigests =
            ExternalWalStore.computeDigests(List.of());
    private final Map<IndependentEvidenceArea, String> areaDigests =
            new EnumMap<>(IndependentEvidenceArea.class);

    private String anchorWalSha256 = "";
    private String anchorMirrorSha256 = "";
    private String snapshotSha256 = "";

    private boolean worldScanOk;
    private boolean playersOk;
    private boolean gatewayOk;
    private long totalChunks;
    private long totalMarkers;
    private long mcaFileCount;
    private long datCount;
    private long datCleanCount;
    private long gatewayFileCount;
    private final List<Path> mcaFilesFound = new ArrayList<>();
    private final List<Path> datFilesFound = new ArrayList<>();
    private String paperLogText = "";

    private Path sealedDirField;
    private boolean createdSealedDir;

    private BaselineInitEmptyVerifier(
            Path runDir, Path probeReportPath, Path wireReportPath, Path observationsPath,
            Path baseManifestPath, Path initManifestPath, Path p1ProofPath,
            Path outEvidence, Path outCandidate, Path outReport, boolean outputEscaped) {
        this.runDir = runDir;
        this.probeReportPath = probeReportPath;
        this.wireReportPath = wireReportPath;
        this.observationsPath = observationsPath;
        this.baseManifestPath = baseManifestPath;
        this.initManifestPath = initManifestPath;
        this.p1ProofPath = p1ProofPath;
        this.outEvidence = outEvidence;
        this.outCandidate = outCandidate;
        this.outReport = outReport;
        this.outputEscaped = outputEscaped;
        this.sealedDirField = runDir.resolve("sealed-baseline-a").toAbsolutePath().normalize();
        areaDigests.putAll(emptyDigests);
    }

    public static void main(String[] args) {
        int exit;
        try {
            exit = run(args);
        } catch (UsageException ex) {
            System.err.println("BaselineInitEmptyVerifier usage error: " + sanitizeStatic(ex.getMessage()));
            exit = 2;
        } catch (Throwable ex) {
            System.err.println("BaselineInitEmptyVerifier fatal: " + sanitizeStatic(ex.toString()));
            exit = 1;
        }
        System.exit(exit);
    }

    private static final class UsageException extends RuntimeException {
        UsageException(String message) {
            super(message);
        }
    }

    private static int run(String[] args) {
        Map<String, String> opts;
        try {
            opts = parseArgs(args);
        } catch (UsageException ex) {
            tryWriteUsageReport(args, ex.getMessage());
            throw ex;
        }
        String runDirArg = opts.get("--run-dir");
        if (runDirArg == null || runDirArg.isBlank()) {
            tryWriteUsageReport(args, "--run-dir is required");
            throw new UsageException("--run-dir is required");
        }
        Path runDir = Path.of(runDirArg).toAbsolutePath().normalize();
        boolean[] escaped = {false};
        Path outReport = resolveOut(runDir, opts.get("--out-report"), "baseline-verification-report.json", escaped);
        Path outEvidence = resolveOut(runDir, opts.get("--out-evidence"), "run-evidence.json", escaped);
        Path outCandidate = resolveOut(runDir, opts.get("--out-sealed-candidate"),
                "sealed-baseline-a-manifest.candidate.json", escaped);
        Path probePath = resolveInput(runDir, opts.get("--probe-report"), "probe/baseline-probe-report.json");
        Path wirePath = resolveInput(runDir, opts.get("--wire-report"), "baseline-wire-observations.json");
        Path obsPath = resolveInput(runDir, opts.get("--observations"), "runtime-observations.json");
        Path basePath = resolveInput(runDir, opts.get("--base-manifest"), "base-manifest.json");
        Path initPath = resolveInput(runDir, opts.get("--init-manifest"), "run-init-manifest.json");
        Path p1Path = resolveInput(runDir, opts.get("--p1-proof"), "p1-preflight-proof.json");

        BaselineInitEmptyVerifier verifier = new BaselineInitEmptyVerifier(
                runDir, probePath, wirePath, obsPath, basePath, initPath, p1Path,
                outEvidence, outCandidate, outReport, escaped[0]);
        return verifier.execute();
    }

    private static Map<String, String> parseArgs(String[] args) {
        Set<String> known = Set.of(
                "--run-dir", "--probe-report", "--wire-report", "--observations", "--base-manifest",
                "--init-manifest", "--p1-proof", "--out-evidence", "--out-sealed-candidate", "--out-report");
        Map<String, String> opts = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--help") || arg.equals("-h")) {
                System.out.println("usage: BaselineInitEmptyVerifier --run-dir <WorkDir>"
                        + " [--probe-report <probe/baseline-probe-report.json>]"
                        + " [--wire-report <baseline-wire-observations.json>]"
                        + " [--observations <runtime-observations.json>]"
                        + " [--base-manifest <base-manifest.json>]"
                        + " [--init-manifest <run-init-manifest.json>]"
                        + " [--p1-proof <p1-preflight-proof.json>]"
                        + " [--out-evidence <run-evidence.json>]"
                        + " [--out-sealed-candidate <sealed-baseline-a-manifest.candidate.json>]"
                        + " [--out-report <baseline-verification-report.json>]");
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

    /** Best-effort report on usage errors once a run dir was supplied. */
    private static void tryWriteUsageReport(String[] args, String message) {
        try {
            String runDirArg = null;
            String outReportArg = null;
            for (int i = 0; i + 1 < args.length; i++) {
                if (args[i].equals("--run-dir")) {
                    runDirArg = args[i + 1];
                } else if (args[i].equals("--out-report")) {
                    outReportArg = args[i + 1];
                }
            }
            if (runDirArg == null || runDirArg.isBlank()) {
                return;
            }
            Path runDir = Path.of(runDirArg).toAbsolutePath().normalize();
            boolean[] escaped = {false};
            Path outReport = resolveOut(runDir, outReportArg, "baseline-verification-report.json", escaped);
            Map<String, Object> digests = new LinkedHashMap<>();
            Map<IndependentEvidenceArea, String> empty = ExternalWalStore.computeDigests(List.of());
            for (IndependentEvidenceArea area : AREA_ORDER) {
                digests.put(area.name(), empty.get(area));
            }
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("name", "usage");
            check.put("passed", false);
            check.put("detail", sanitizeStatic(message));
            check.put("measured", new LinkedHashMap<>());
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", REPORT_SCHEMA);
            report.put("profile", PROFILE);
            report.put("runExecutionId", "");
            report.put("sealedRestoreSetId", "");
            report.put("configProfileId", "");
            report.put("passed", false);
            report.put("allPassed", false);
            report.put("checkCount", 1L);
            report.put("failedCount", 1L);
            report.put("areaDigests", digests);
            report.put("checks", List.of(check));
            writeTextAtomic(outReport, toJson(report));
        } catch (Throwable ignored) {
            // Usage reporting must never mask the usage exit code.
        }
    }

    private static Path resolveOut(Path runDir, String value, String defaultName, boolean[] escaped) {
        Path candidate = value == null ? runDir.resolve(defaultName) : Path.of(value);
        if (!candidate.isAbsolute()) {
            candidate = runDir.resolve(candidate);
        }
        candidate = candidate.toAbsolutePath().normalize();
        if (!isInsideCi(runDir, candidate)) {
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

    // ------------------------------------------------------------------ driver

    private int execute() {
        baseJson = readJsonObjectOrNull(baseManifestPath);
        initJson = readJsonObjectOrNull(initManifestPath);
        p1Json = readJsonObjectOrNull(p1ProofPath);
        supervisorJson = readJsonObjectOrNull(runDir.resolve("supervisor-report.json"));
        probeJson = readJsonObjectOrNull(probeReportPath);
        wireJson = readJsonObjectOrNull(wireReportPath);
        observationsJson = readJsonObjectOrNull(observationsPath);

        addCheck("outputs-inside-workdir", !outputEscaped,
                outputEscaped
                        ? "an output path resolved outside the work dir; remapped inside and refused as-is"
                        : "all output paths resolve inside the work dir",
                Map.of());

        runSection("env", this::checkEnvironment);
        runSection("p1-proof", this::checkP1Proof);
        runSection("live-blocks-config", this::checkLiveBlocksConfig);
        runSection("supervisor-report", this::checkSupervisorReport);
        runSection("core-db", this::checkCoreDb);
        runSection("core-inspection-copy", this::checkCoreInspectionCopy);
        runSection("blocks-db", this::checkBlocksDb);
        runSection("external-anchor", this::checkExternalAnchor);
        runSection("gateway-blocks-root", this::checkGateway);
        runSection("world-custom-markers", this::checkWorldMarkers);
        runSection("player-data-clean", this::checkPlayerData);
        runSection("areas-measured-digests", this::checkAreas);
        runSection("probe-report", this::checkProbeReport);
        runSection("wire-report", this::checkWireReport);
        runSection("paper-log", this::checkPaperLog);
        runSection("observations", this::checkObservations);
        runSection("core-config", this::checkCoreConfig);
        runSection("credentials-no-leak", this::checkCredentials);

        boolean allPassed = !checks.isEmpty() && checks.stream().allMatch(Check::passed);
        if (allPassed) {
            allPassed = sealAll();
        } else {
            deleteQuietly(outCandidate);
            deleteQuietly(outEvidence);
        }
        allPassed = !checks.isEmpty() && checks.stream().allMatch(Check::passed);

        String reportText = toJson(reportObject(allPassed));
        if (leakInText(reportText)) {
            addCheck("credentials-no-leak-output", false,
                    "verification report would contain credential-shaped material; outputs withheld", Map.of());
            allPassed = false;
            deleteQuietly(outCandidate);
            deleteQuietly(outEvidence);
            deleteCreatedSealedDir();
            // Regenerate from the final check list (plus the output-leak
            // failure just added) so checkCount/failedCount/passed/allPassed
            // reflect the final checks instead of the stale pre-leak report.
            reportText = redactLeaks(toJson(reportObject(false)));
        }
        try {
            writeTextAtomic(outReport, reportText);
        } catch (IOException ex) {
            System.err.println("BaselineInitEmptyVerifier report write failed: " + sanitize(ex.getMessage()));
            for (Check check : checks) {
                System.out.println((check.passed() ? "PASS " : "FAIL ") + check.name() + " :: " + check.detail());
            }
            System.out.println("BASELINE_VERIFIER_VERDICT FAIL");
            return 1;
        }
        for (Check check : checks) {
            System.out.println((check.passed() ? "PASS " : "FAIL ") + check.name() + " :: " + check.detail());
        }
        System.out.println(allPassed ? "BASELINE_VERIFIER_VERDICT PASS" : "BASELINE_VERIFIER_VERDICT FAIL");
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

    // ------------------------------------------------------------------ 1. env

    private void checkEnvironment() {
        // Layer 1 base manifest.
        String baseConfig = baseJson == null ? null : stringField(baseJson, "configProfileId");
        String baseSchema = baseJson == null ? null : stringField(baseJson, "schema");
        Boolean baseUnified = baseJson == null ? null : boolField(baseJson, "unifiedResourcePackEnabled");
        if (baseConfig != null) {
            configProfileId = baseConfig;
        }
        boolean baseOk = baseJson != null
                && BASE_SCHEMA.equals(baseSchema)
                && baseConfig != null && baseConfig.matches(HEX64_PATTERN)
                && Boolean.FALSE.equals(baseUnified);
        Map<String, Object> baseMeasured = new LinkedHashMap<>();
        baseMeasured.put("parsed", baseJson != null);
        baseMeasured.put("schema", baseSchema == null ? "" : baseSchema);
        baseMeasured.put("configProfileId", baseConfig == null ? "" : baseConfig);
        baseMeasured.put("unifiedResourcePackEnabled", baseUnified == null ? "missing" : baseUnified.toString());
        addCheck("env-base-manifest", baseOk,
                baseOk ? "layer1 base manifest strict-parsed with pinned unified-resource-pack=false"
                        : "base manifest missing/unparseable, schema/configProfileId/unified pin mismatch",
                baseMeasured);

        // Layer 2 run-init manifest.
        String initSchema = initJson == null ? null : stringField(initJson, "schema");
        String initProfile = initJson == null ? null : stringField(initJson, "profile");
        String initMode = initJson == null ? null : stringField(initJson, "initMode");
        String initRunId = initJson == null ? null : stringField(initJson, "runExecutionId");
        String initSealed = initJson == null ? null : stringField(initJson, "sealedRestoreSetId");
        String initConfig = initJson == null ? null : stringField(initJson, "configProfileId");
        if (initRunId != null && !initRunId.isBlank()) {
            runExecutionId = initRunId;
        }
        if (initSealed != null && !initSealed.isBlank()) {
            sealedRestoreSetId = initSealed;
        }
        boolean faultKeyPresent = initJson != null && initJson.containsKey("injectedFault");
        boolean faultNull = faultKeyPresent && initJson.get("injectedFault") == null;
        boolean faultKindNullOrAbsent = initJson != null
                && (!initJson.containsKey("injectedFaultKind") || initJson.get("injectedFaultKind") == null);
        boolean gateCodeNullOrAbsent = initJson != null
                && (!initJson.containsKey("expectedGateCode") || initJson.get("expectedGateCode") == null);
        Boolean outerBypassed = initJson == null ? null : boolField(initJson, "outerGatesBypassed");
        boolean initOk = initJson != null
                && INIT_SCHEMA.equals(initSchema)
                && PROFILE.equals(initProfile)
                && "INIT_EMPTY".equals(initMode)
                && initRunId != null && !initRunId.isBlank()
                && initSealed != null && initSealed.matches(SEALED_ID_PATTERN)
                && initRunId != null && !initRunId.equals(initSealed)
                && baseConfig != null && baseConfig.equals(initConfig)
                && faultNull && faultKindNullOrAbsent && gateCodeNullOrAbsent
                && Boolean.FALSE.equals(outerBypassed);
        Map<String, Object> initMeasured = new LinkedHashMap<>();
        initMeasured.put("parsed", initJson != null);
        initMeasured.put("schema", initSchema == null ? "" : initSchema);
        initMeasured.put("profile", initProfile == null ? "" : initProfile);
        initMeasured.put("initMode", initMode == null ? "" : initMode);
        initMeasured.put("runExecutionId", initRunId == null ? "" : initRunId);
        initMeasured.put("sealedRestoreSetId", initSealed == null ? "" : initSealed);
        initMeasured.put("runExecutionIdDiffersFromSealed",
                initRunId != null && !initRunId.equals(initSealed));
        initMeasured.put("sealedIdFormatOk", initSealed != null && initSealed.matches(SEALED_ID_PATTERN));
        initMeasured.put("configProfileIdMatchesBase", baseConfig != null && baseConfig.equals(initConfig));
        initMeasured.put("injectedFaultKeyPresent", faultKeyPresent);
        initMeasured.put("injectedFaultNull", faultNull);
        initMeasured.put("injectedFaultKindNullOrAbsent", faultKindNullOrAbsent);
        initMeasured.put("expectedGateCodeNullOrAbsent", gateCodeNullOrAbsent);
        initMeasured.put("outerGatesBypassed", outerBypassed == null ? "missing" : outerBypassed.toString());
        addCheck("env-init-manifest", initOk,
                initOk ? "layer2 run-init manifest binds profile/initMode/ids and null fault fields"
                        : "run-init manifest missing or identity/fault/gate fields mismatch",
                initMeasured);

        // Artifact pins recompute the layer1 configProfileId.
        Map<String, String> artifactsByName = new LinkedHashMap<>();
        boolean artifactsWellFormed = false;
        boolean duplicateNames = false;
        if (baseJson != null && baseJson.get("artifacts") instanceof List<?> list && !list.isEmpty()) {
            artifactsWellFormed = true;
            for (Object item : list) {
                Map<String, Object> artifact = asObject(item);
                String name = artifact == null ? null : stringField(artifact, "name");
                String sha = artifact == null ? null : stringField(artifact, "sha256");
                if (name == null || name.isBlank() || sha == null || !sha.matches(HEX64_PATTERN)) {
                    artifactsWellFormed = false;
                    continue;
                }
                if (artifactsByName.put(name, sha) != null) {
                    duplicateNames = true;
                }
            }
        }
        boolean mandatoryPresent = artifactsByName.keySet().containsAll(MANDATORY_ARTIFACTS);
        String recomputed = recomputeConfigProfileId(artifactsByName);
        boolean recomputeOk = artifactsWellFormed && !duplicateNames && mandatoryPresent
                && baseConfig != null && baseConfig.equals(recomputed);
        Map<String, Object> artifactMeasured = new LinkedHashMap<>();
        artifactMeasured.put("artifactCount", (long) artifactsByName.size());
        artifactMeasured.put("duplicateNames", duplicateNames);
        artifactMeasured.put("mandatoryArtifactsPresent", mandatoryPresent);
        artifactMeasured.put("recomputedConfigProfileId", recomputed);
        artifactMeasured.put("matchesBase", baseConfig != null && baseConfig.equals(recomputed));
        addCheck("env-config-profile-recomputed", recomputeOk,
                recomputeOk ? "configProfileId recomputes from sorted artifact name:sha256 pins; mandatory artifacts present"
                        : "artifact pins malformed, mandatory artifact missing, duplicate names, or recompute mismatch",
                artifactMeasured);

        // workDir isolation + dedicated ports.
        String workDirText = initJson == null ? null : stringField(initJson, "workDir");
        boolean workDirMatches = false;
        boolean workDirIsolated = false;
        if (workDirText != null && !workDirText.isBlank()) {
            try {
                Path workDirPath = Path.of(workDirText).toAbsolutePath().normalize();
                workDirMatches = samePathCi(workDirPath, runDir);
                workDirIsolated = isIsolatedWorkDir(workDirPath);
            } catch (RuntimeException ignored) {
                workDirMatches = false;
                workDirIsolated = false;
            }
        }
        Map<String, Object> portsObj = initJson == null ? null : asObject(initJson.get("ports"));
        boolean portsOk = portsObj != null && !portsObj.isEmpty();
        initPorts.clear();
        if (portsObj != null) {
            for (Map.Entry<String, Object> entry : portsObj.entrySet()) {
                Long port = entry.getValue() instanceof Long l ? l : null;
                if (port == null || port < 0L || port > 65535L || FORBIDDEN_PORTS.contains(port)) {
                    portsOk = false;
                } else {
                    initPorts.put(entry.getKey(), port);
                }
            }
            for (String required : List.of("paperGame", "worker", "gateway", "mockAi")) {
                if (!(portsObj.get(required) instanceof Long)) {
                    portsOk = false;
                }
            }
        }
        boolean workPortsOk = workDirMatches && workDirIsolated && portsOk;
        Map<String, Object> workMeasured = new LinkedHashMap<>();
        workMeasured.put("workDirMatchesRunDir", workDirMatches);
        workMeasured.put("workDirIsolated", workDirIsolated);
        workMeasured.put("portsValid", portsOk);
        workMeasured.put("declaredPortCount", portsObj == null ? -1L : (long) portsObj.size());
        for (Map.Entry<String, Long> e : initPorts.entrySet()) {
            workMeasured.put("port:" + e.getKey(), e.getValue());
        }
        addCheck("env-workdir-ports", workPortsOk,
                workPortsOk ? "workDir is the isolated b233b-live run dir; dedicated ports valid and non-shared"
                        : "workDir mismatch/not isolated, or ports missing/out-of-range/forbidden",
                workMeasured);
    }

    private static String recomputeConfigProfileId(Map<String, String> artifactsByName) {
        String canonical = artifactsByName.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> e.getKey() + ":" + e.getValue())
                .reduce((a, b) -> a + "\n" + b)
                .orElse("");
        return sha256Hex(canonical.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isIsolatedWorkDir(Path normalized) {
        for (Path segment : normalized) {
            String name = segment.toString();
            if (name.equalsIgnoreCase("slot-1") || name.equalsIgnoreCase("slot-2")
                    || name.equalsIgnoreCase("slot-3") || name.equalsIgnoreCase("distribution")
                    || name.contains("26.2 - ")) {
                return false;
            }
        }
        Path parent = normalized.getParent();
        Path grandParent = parent == null ? null : parent.getParent();
        if (parent == null || parent.getFileName() == null
                || grandParent == null || grandParent.getFileName() == null
                || normalized.getFileName() == null
                || normalized.getFileName().toString().isBlank()) {
            return false;
        }
        if (!parent.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("b233b-live-")) {
            return false;
        }
        if (!grandParent.getFileName().toString().equalsIgnoreCase("opencode")) {
            return false;
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            Path localRoot = Path.of(localAppData).toAbsolutePath().normalize();
            Path tempRoot = localRoot.resolve("Temp").resolve("opencode").normalize();
            if (isInsideCi(localRoot, normalized) && !isInsideCi(tempRoot, normalized)) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ 2. P1 proof

    private void checkP1Proof() {
        String schema = p1Json == null ? null : stringField(p1Json, "schema");
        String profile = p1Json == null ? null : stringField(p1Json, "profile");
        Boolean passed = p1Json == null ? null : boolField(p1Json, "passed");
        String result = p1Json == null ? null : stringField(p1Json, "result");
        Boolean allPassed = p1Json == null ? null : boolField(p1Json, "allPassed");
        String proofConfig = p1Json == null ? null : stringField(p1Json, "configProfileId");
        Long issuedGen = p1Json == null ? null : longField(p1Json, "issuedRestoreGen");
        Long minSeq = p1Json == null ? null : longField(p1Json, "minValidRestoreAnchorSeq");
        String issuedSet = p1Json == null ? null : stringField(p1Json, "issuedRestoreSetId");
        boolean ok = p1Json != null
                && P1_PROOF_SCHEMA.equals(schema)
                && "P1-PREFLIGHT".equals(profile)
                && Boolean.TRUE.equals(passed)
                && "PASS".equals(result)
                && Boolean.TRUE.equals(allPassed)
                && proofConfig != null && proofConfig.equals(configProfileId)
                && Long.valueOf(0L).equals(issuedGen)
                && Long.valueOf(0L).equals(minSeq)
                && "rset-deploy-s3-paper-26-2-87".equals(issuedSet);
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("parsed", p1Json != null);
        measured.put("schema", schema == null ? "" : schema);
        measured.put("profile", profile == null ? "" : profile);
        measured.put("passed", Boolean.TRUE.equals(passed));
        measured.put("result", result == null ? "" : result);
        measured.put("allPassed", Boolean.TRUE.equals(allPassed));
        measured.put("configProfileIdMatchesBase", proofConfig != null && proofConfig.equals(configProfileId));
        measured.put("issuedRestoreGen", issuedGen == null ? -1L : issuedGen);
        measured.put("minValidRestoreAnchorSeq", minSeq == null ? -1L : minSeq);
        measured.put("issuedRestoreSetId", issuedSet == null ? "" : issuedSet);
        addCheck("p1-proof", ok,
                ok ? "P1 proof strict-parsed, PASS bound to the layer1 configProfileId at restoreGen 0"
                        : "P1 proof missing/unparseable or identity/result/generation mismatch",
                measured);
    }

    // ------------------------------------------------------------------ 3. live config

    private void checkLiveBlocksConfig() throws IOException {
        Path configPath = runDir.resolve("plugins").resolve("FuguBlocks").resolve("config.yml");
        boolean regular = Files.isRegularFile(configPath, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(configPath);
        Map<String, Object> measured = new LinkedHashMap<>();
        if (!regular) {
            measured.put("regularNonSymlink", false);
            addCheck("live-blocks-config", false,
                    "live FuguBlocks config.yml missing or not a regular non-symlink file", measured);
            return;
        }
        String text = Files.readString(configPath, StandardCharsets.UTF_8);
        boolean placeholderRemaining = text.contains("${");
        Map<String, String> flat = new LinkedHashMap<>();
        Map<String, List<String>> lists = new LinkedHashMap<>();
        boolean parseOk = true;
        String parseError = "";
        try {
            ParsedYaml parsed = parseFlattenedYaml(text);
            flat.putAll(parsed.flat());
            lists.putAll(parsed.lists());
        } catch (RuntimeException ex) {
            parseOk = false;
            parseError = ex.getMessage();
        }
        blocksFlat.putAll(flat);
        blocksLists.putAll(lists);

        // Collect secret values for leak redaction only; never measured or printed.
        List<String> secretKeys = List.of(
                "texture-token-master-secret", "worker-secret", "gateway-media-secret",
                "upstream-drain-controller.hmac-secret");
        int secretsPresent = 0;
        for (String key : secretKeys) {
            String value = flat.get(key);
            if (value != null && !value.isBlank()) {
                secretsPresent++;
                if (!secretValues.contains(value)) {
                    secretValues.add(value);
                }
            }
        }
        String hmacFile = flat.get("upstream-drain-controller.hmac-secret-file");
        boolean hmacOk = secretsPresent >= 4;
        if (!hmacOk && hmacFile != null && !hmacFile.isBlank()) {
            try {
                Path secretFile = resolveUnderRunDir(hmacFile);
                String fileValue = Files.readString(secretFile, StandardCharsets.UTF_8).strip();
                if (!fileValue.isEmpty()) {
                    hmacOk = true;
                    secretsPresent++;
                    if (!secretValues.contains(fileValue)) {
                        secretValues.add(fileValue);
                    }
                }
            } catch (IOException ignored) {
                hmacOk = false;
            }
        }
        coreCopySetId = Objects.requireNonNullElse(flat.get("core-db.inspection-copy-set-id"), "");
        coreCopyGenerationProof =
                Objects.requireNonNullElse(flat.get("core-db.inspection-copy-generation-proof"), "");

        boolean deploymentOk = DEPLOYMENT_ID.equals(flat.get("deployment-id"));
        Long epochValue = parseConfigLong(flat.get("control-epoch"));
        boolean epochOk = epochValue != null && epochValue.longValue() == CONTROL_EPOCH;
        boolean configProfileOk = configProfileId.equals(flat.get("config-profile-id"));
        boolean runExecOk = runExecutionId.equals(flat.get("run-execution-id"))
                && !runExecutionId.isBlank();
        boolean initModeOk = "INIT_EMPTY".equals(flat.get("init-mode"));
        boolean sealedOk = sealedRestoreSetId.equals(flat.get("sealed-restore-set-id"))
                && !sealedRestoreSetId.isBlank();
        boolean runInitPathOk = configPathEquals(flat.get("run-init-manifest-path"),
                runDir.resolve("run-init-manifest.json"));
        boolean proofPathOk = configPathEquals(flat.get("preflight-proof-path"),
                runDir.resolve("p1-preflight-proof.json"));
        boolean upstreamIdOk = isNonBlank(flat.get("upstream-drain-controller.id"));
        boolean attestationPathOk = isNonBlank(flat.get("upstream-drain-controller.attestation-path"));
        boolean anchorDirOk = configPathEquals(flat.get("external-anchor-dir"),
                runDir.resolve("external-anchor"));
        boolean blocksDbPathOk = configPathEquals(flat.get("blocks-db-path"),
                runDir.resolve("blocks-db").resolve("blocks.db"));
        boolean coreCopyPathOk = configPathEquals(flat.get("core-db.inspection-copy-path"),
                runDir.resolve("inspection").resolve("fugu-core-inspection.db"));
        boolean gatewayRootOk = configPathEquals(flat.get("gateway-blocks-root"),
                runDir.resolve("blocks-root"));
        Long workerPort = parseUriPort(flat.get("worker-base-uri"));
        Long gatewayPort = parseUriPort(flat.get("gateway-base-uri"));
        boolean workerUriOk = isLoopbackUriWithPort(flat.get("worker-base-uri"), initPorts.get("worker"));
        boolean gatewayUriOk = isLoopbackUriWithPort(flat.get("gateway-base-uri"), initPorts.get("gateway"));
        boolean isolatedOk = "true".equalsIgnoreCase(Objects.requireNonNullElse(flat.get("isolated-verification-mode"), ""));
        List<String> worlds = protectedWorldsFromConfig(flat, lists);
        boolean worldsOk = worlds.contains("fugu_raid") && worlds.contains("fugu_hunt_arena");
        boolean mainSecretsOk = secretsPresent >= 3
                && isNonBlank(flat.get("texture-token-master-secret"))
                && isNonBlank(flat.get("worker-secret"))
                && isNonBlank(flat.get("gateway-media-secret"));

        boolean ok = parseOk && !placeholderRemaining && deploymentOk && epochOk && configProfileOk
                && runExecOk && initModeOk && sealedOk && runInitPathOk && proofPathOk
                && upstreamIdOk && attestationPathOk && hmacOk && anchorDirOk && blocksDbPathOk
                && coreCopyPathOk && gatewayRootOk && workerUriOk && gatewayUriOk && isolatedOk
                && worldsOk && mainSecretsOk
                && isNonBlank(coreCopySetId) && isNonBlank(coreCopyGenerationProof);

        measured.put("regularNonSymlink", true);
        measured.put("parseOk", parseOk);
        if (!parseOk) {
            measured.put("parseError", parseError);
        }
        measured.put("placeholderRemaining", placeholderRemaining);
        measured.put("deploymentIdOk", deploymentOk);
        measured.put("controlEpochOk", epochOk);
        measured.put("configProfileIdOk", configProfileOk);
        measured.put("runExecutionIdOk", runExecOk);
        measured.put("initModeOk", initModeOk);
        measured.put("sealedRestoreSetIdOk", sealedOk);
        measured.put("runInitManifestPathOk", runInitPathOk);
        measured.put("preflightProofPathOk", proofPathOk);
        measured.put("upstreamIdPresent", upstreamIdOk);
        measured.put("upstreamAttestationPathPresent", attestationPathOk);
        measured.put("upstreamHmacSecretPresent", hmacOk);
        measured.put("externalAnchorDirOk", anchorDirOk);
        measured.put("blocksDbPathOk", blocksDbPathOk);
        measured.put("coreInspectionCopyPathOk", coreCopyPathOk);
        measured.put("coreCopySetIdPresent", isNonBlank(coreCopySetId));
        measured.put("coreCopyGenerationProofPresent", isNonBlank(coreCopyGenerationProof));
        measured.put("gatewayBlocksRootOk", gatewayRootOk);
        measured.put("workerUriPort", workerPort == null ? -1L : workerPort);
        measured.put("gatewayUriPort", gatewayPort == null ? -1L : gatewayPort);
        measured.put("workerUriOk", workerUriOk);
        measured.put("gatewayUriOk", gatewayUriOk);
        measured.put("isolatedVerificationMode", isolatedOk);
        measured.put("protectedWorldsIncludeDefaults", worldsOk);
        measured.put("secretFieldsPresentCount", (long) secretsPresent);
        addCheck("live-blocks-config", ok,
                ok ? "live FuguBlocks config rendered with matching ids/paths/ports; secrets present (values never emitted)"
                        : "live FuguBlocks config missing, placeholders remain, parse failed, or a pinned binding mismatches",
                measured);
    }

    private record ParsedYaml(Map<String, String> flat, Map<String, List<String>> lists) {}

    private record Frame(int indent, String segment) {}

    private static ParsedYaml parseFlattenedYaml(String text) {
        Map<String, String> flat = new LinkedHashMap<>();
        Map<String, List<String>> lists = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        Deque<Frame> stack = new ArrayDeque<>();
        String pendingListKey = null;
        int pendingListIndent = -1;
        String[] lines = text.split("\\R", -1);
        for (int lineNo = 0; lineNo < lines.length; lineNo++) {
            String raw = lines[lineNo];
            String stripped = raw.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            if (raw.startsWith("\t")) {
                throw new IllegalArgumentException("tab indentation at config line " + (lineNo + 1));
            }
            int indent = raw.length() - raw.stripLeading().length();
            if (stripped.startsWith("- ") || stripped.equals("-")) {
                if (pendingListKey == null || indent <= pendingListIndent) {
                    throw new IllegalArgumentException("stray list item at config line " + (lineNo + 1));
                }
                String value = parseYamlScalar(stripped.substring(1).strip(), lineNo);
                lists.computeIfAbsent(pendingListKey, k -> new ArrayList<>()).add(value);
                continue;
            }
            int colon = raw.indexOf(':');
            if (colon < 0) {
                throw new IllegalArgumentException("malformed config line " + (lineNo + 1));
            }
            String key = raw.substring(0, colon).strip();
            if (!key.matches("[A-Za-z0-9_.-]+")) {
                throw new IllegalArgumentException("malformed config key at line " + (lineNo + 1));
            }
            while (!stack.isEmpty() && stack.peek().indent() >= indent) {
                stack.pop();
            }
            StringBuilder dotted = new StringBuilder();
            var frameIt = stack.descendingIterator();
            while (frameIt.hasNext()) {
                Frame frame = frameIt.next();
                if (dotted.length() > 0) {
                    dotted.append('.');
                }
                dotted.append(frame.segment());
            }
            if (dotted.length() > 0) {
                dotted.append('.');
            }
            dotted.append(key);
            String dottedKey = dotted.toString();
            String valueRaw = stripInlineComment(raw.substring(colon + 1).strip()).strip();
            if (valueRaw.isEmpty()) {
                if (!seen.add(dottedKey)) {
                    throw new IllegalArgumentException("duplicate config key at line " + (lineNo + 1));
                }
                stack.push(new Frame(indent, key));
                pendingListKey = dottedKey;
                pendingListIndent = indent;
                continue;
            }
            pendingListKey = null;
            pendingListIndent = -1;
            if (!seen.add(dottedKey)) {
                throw new IllegalArgumentException("duplicate config key at line " + (lineNo + 1));
            }
            if (valueRaw.startsWith("[") && valueRaw.endsWith("]")) {
                List<String> items = parseFlowList(valueRaw, lineNo);
                lists.put(dottedKey, items);
                flat.put(dottedKey, String.join(",", items));
            } else if (valueRaw.startsWith("{") && valueRaw.endsWith("}")) {
                String inner = valueRaw.substring(1, valueRaw.length() - 1).strip();
                if (!inner.isEmpty()) {
                    for (String pair : splitFlow(inner)) {
                        int kv = pair.indexOf(':');
                        if (kv < 0) {
                            throw new IllegalArgumentException("malformed flow mapping at line " + (lineNo + 1));
                        }
                        String k = pair.substring(0, kv).strip();
                        String v = parseYamlScalar(pair.substring(kv + 1).strip(), lineNo);
                        flat.put(dottedKey + "." + k, v);
                    }
                }
            } else {
                flat.put(dottedKey, parseYamlScalar(valueRaw, lineNo));
            }
        }
        for (Map.Entry<String, List<String>> entry : lists.entrySet()) {
            flat.putIfAbsent(entry.getKey(), String.join(",", entry.getValue()));
        }
        return new ParsedYaml(flat, lists);
    }

    private static String parseYamlScalar(String token, int lineIndex) {
        String t = stripInlineComment(token).strip();
        if (t.startsWith("'")) {
            if (t.length() < 2 || !t.endsWith("'")) {
                throw new IllegalArgumentException("unterminated quoted scalar at config line " + (lineIndex + 1));
            }
            return t.substring(1, t.length() - 1).replace("''", "'");
        }
        if (t.startsWith("\"")) {
            if (t.length() < 2 || !t.endsWith("\"")) {
                throw new IllegalArgumentException("unterminated quoted scalar at config line " + (lineIndex + 1));
            }
            String inner = t.substring(1, t.length() - 1);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (c == '\\' && i + 1 < inner.length()) {
                    char next = inner.charAt(++i);
                    switch (next) {
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        default -> sb.append(next);
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
        return t;
    }

    private static List<String> parseFlowList(String token, int lineIndex) {
        String inner = token.substring(1, token.length() - 1).strip();
        List<String> out = new ArrayList<>();
        if (inner.isEmpty()) {
            return out;
        }
        for (String part : splitFlow(inner)) {
            out.add(parseYamlScalar(part.strip(), lineIndex));
        }
        return out;
    }

    private static List<String> splitFlow(String inner) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            }
            if (c == ',' && !inSingle && !inDouble) {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        parts.add(current.toString());
        return parts;
    }

    private static String stripInlineComment(String value) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == '#' && !inSingle && !inDouble && i > 0
                    && Character.isWhitespace(value.charAt(i - 1))) {
                return value.substring(0, i).strip();
            }
        }
        return value;
    }

    private static String lenientScalar(String token) {
        String t = stripInlineComment(token).strip();
        try {
            return parseYamlScalar(t, 0);
        } catch (RuntimeException ex) {
            return t;
        }
    }

    private List<String> protectedWorldsFromConfig(Map<String, String> flat, Map<String, List<String>> lists) {
        List<String> fromList = lists.get("protected-worlds");
        if (fromList != null && !fromList.isEmpty()) {
            return fromList;
        }
        String joined = flat.get("protected-worlds");
        if (joined == null || joined.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : joined.split(",", -1)) {
            String w = part.strip();
            if (!w.isEmpty()) {
                out.add(w);
            }
        }
        return out;
    }

    private boolean isLoopbackUriWithPort(String value, Long expectedPort) {
        if (value == null || expectedPort == null) {
            return false;
        }
        try {
            URI uri = URI.create(value.strip());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            return ("http".equals(scheme) || "https".equals(scheme))
                    && "127.0.0.1".equals(uri.getHost())
                    && uri.getUserInfo() == null
                    && uri.getPort() == expectedPort.intValue();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static Long parseUriPort(String value) {
        if (value == null) {
            return null;
        }
        try {
            int port = URI.create(value.strip()).getPort();
            return port < 0 ? null : (long) port;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static Long parseConfigLong(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value.strip());
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private boolean configPathEquals(String value, Path expected) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            return samePathCi(resolveUnderRunDir(value), expected);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private Path resolveUnderRunDir(String value) {
        Path p = Path.of(value.strip());
        if (!p.isAbsolute()) {
            p = runDir.resolve(p);
        }
        return p.toAbsolutePath().normalize();
    }

    private Path configPathOrDefault(String key, String defaultRel) {
        String value = blocksFlat.get(key);
        if (value == null || value.isBlank()) {
            return runDir.resolve(defaultRel).toAbsolutePath().normalize();
        }
        return resolveUnderRunDir(value);
    }

    // ------------------------------------------------------------------ 4. supervisor

    private void checkSupervisorReport() {
        boolean haltKeyPresent = supervisorJson != null && supervisorJson.containsKey("primaryHaltCode");
        boolean haltNull = haltKeyPresent && supervisorJson.get("primaryHaltCode") == null;
        List<Object> reasons = supervisorJson == null ? null : listField(supervisorJson, "observedReasons");
        List<Object> unobservable = supervisorJson == null ? null : listField(supervisorJson, "unobservableChecks");
        boolean reasonsOk = reasons != null && reasons.stream().allMatch(
                i -> i instanceof String s && isNoteLike(s));
        boolean unobservableOk = unobservable != null && unobservable.stream().allMatch(
                i -> i instanceof String s && isNoteLike(s));
        List<Object> gates = supervisorJson == null ? null : listField(supervisorJson, "priorPassedGates");
        List<String> gateNames = stringList(gates);
        boolean gatesOk = gateNames != null
                && gateNames.equals(List.of("O1", "O2", "O3", "O4", "INIT_EMPTY_FRESH"));
        Boolean paperLaunched = supervisorJson == null ? null : boolField(supervisorJson, "paperLaunched");
        boolean ok = supervisorJson != null && haltNull && reasonsOk && unobservableOk && gatesOk
                && Boolean.FALSE.equals(paperLaunched);
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("parsed", supervisorJson != null);
        measured.put("primaryHaltCodeNull", haltNull);
        measured.put("observedReasonsCount", reasons == null ? -1L : (long) reasons.size());
        measured.put("observedReasonsOnlyNotes", reasonsOk);
        measured.put("unobservableChecksCount", unobservable == null ? -1L : (long) unobservable.size());
        measured.put("unobservableOnlyNotes", unobservableOk);
        measured.put("priorPassedGates", gateNames == null ? "missing" : String.join(",", gateNames));
        measured.put("paperLaunched", paperLaunched == null ? "missing" : paperLaunched.toString());
        addCheck("supervisor-report", ok,
                ok ? "supervisor passed O1-O4 plus the INIT_EMPTY fresh gate without launching Paper"
                        : "supervisor report missing or halt/gates/paperLaunched mismatch",
                measured);
    }

    private static boolean isNoteLike(String value) {
        String lower = value.strip().toLowerCase(Locale.ROOT);
        return lower.startsWith("note:") || lower.startsWith("note ") || lower.startsWith("init_empty:");
    }

    // ------------------------------------------------------------------ 5. Core DB

    private void checkCoreDb() throws IOException {
        // Post-run validation of the live (stopped) Core DB. WireProbe
        // legitimately JOINs fugubot1 to PLAY (FBA1 client_hello), so FuguCore
        // performs normal player-session writes on this disposable DB. The
        // startup inspection copy (taken before the join) remains the
        // authoritative INIT_EMPTY layer A/B proof (checkCoreInspectionCopy);
        // the live DB must instead keep schema+seeds intact, zero
        // operations/postings (incl. layer-B fugu-blocks:*), and at most the
        // bounded fugubot1 player-session rows allowed below.
        Path coreDb = runDir.resolve("plugins").resolve("FuguCore").resolve("fugu-core.db");
        Map<String, Object> measured = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Connection conn = null;
        SqliteReadOnlyOpener.QuiescenceProof proof = null;
        boolean schemaPassed = false;
        boolean seedsOk = false;
        boolean operationsOk = false;
        boolean businessOk = false;
        boolean playerIdsOk = false;
        boolean unchanged = false;
        String state = "";
        long blocksOperationCount = -1L;
        long blocksPostingCount = -1L;
        Map<String, Long> allowedUpperBounds = new LinkedHashMap<>();
        allowedUpperBounds.put("login_reward_eligible", 1L);
        allowedUpperBounds.put("daily_shared_assignment", 1L);
        allowedUpperBounds.put("daily_personal_assignment", 2L);
        allowedUpperBounds.put("daily_progress", 3L);
        allowedUpperBounds.put("online_bonus_state", 1L);
        allowedUpperBounds.put("online_bonus_day", 1L);
        List<String> playerKeyedAllowedTables = List.of(
                "login_reward_eligible", "daily_personal_assignment", "daily_progress",
                "online_bonus_state", "online_bonus_day");
        try {
            if (!Files.isRegularFile(coreDb, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(coreDb)) {
                throw new IllegalStateException("core db missing or not regular non-symlink");
            }
            coreDbSize = Files.size(coreDb);
            coreDbSha256 = sha256Hex(coreDb);
            proof = SqliteReadOnlyOpener.QuiescenceProof.bind(
                    "baseline-verify-core-" + sanitizeToken(runExecutionId), coreDb, "baseline-verifier");
            conn = SqliteReadOnlyOpener.openImmutableVerified(coreDb, proof);
            CoreSchemaVerifier.VerificationResult schema = CoreSchemaVerifier.verifySchema(conn);
            schemaPassed = schema.passed();
            coreTableCounts = schema.tableCounts();
            Map<String, Long> counts = schema.tableCounts();
            coreOperationCount = counts.getOrDefault("operations", -1L);
            corePostingCount = counts.getOrDefault("postings", -1L);
            measured.put("tableCount", (long) counts.size());
            if (!schemaPassed) {
                problems.add("schema:" + String.join(";", schema.problems()));
            }

            boolean seeds = true;
            // schema_history: 14 rows with the frozen descriptions.
            {
                List<String> history = new ArrayList<>();
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT description FROM schema_history ORDER BY version ASC")) {
                    while (rs.next()) {
                        history.add(rs.getString(1));
                    }
                }
                boolean historyOk = counts.getOrDefault("schema_history", -1L) == 14L
                        && history.equals(CoreSchemaVerifier.EXPECTED_SCHEMA_HISTORY);
                measured.put("schemaHistoryCount", counts.getOrDefault("schema_history", -1L));
                measured.put("schemaHistoryOk", historyOk);
                if (!historyOk) {
                    seeds = false;
                    problems.add("seed-schema_history-mismatch");
                }
            }
            // currencies: exactly fugu_coin / scale 2 / amount_contract_version 1.
            {
                boolean currenciesOk = false;
                if (counts.getOrDefault("currencies", -1L) == 1L) {
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT currency_id, scale, amount_contract_version FROM currencies")) {
                        currenciesOk = rs.next()
                                && "fugu_coin".equals(rs.getString(1))
                                && rs.getLong(2) == 2L && rs.getLong(3) == 1L
                                && !rs.next();
                    }
                }
                measured.put("currenciesCount", counts.getOrDefault("currencies", -1L));
                measured.put("currenciesOk", currenciesOk);
                if (!currenciesOk) {
                    seeds = false;
                    problems.add("seed-currencies-mismatch");
                }
            }
            // accounts: exactly the two system rows, player_id null.
            {
                boolean accountsOk = false;
                if (counts.getOrDefault("accounts", -1L) == 2L) {
                    Set<String> accounts = new TreeSet<>();
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT account_id, player_id, account_kind, currency_id FROM accounts")) {
                        while (rs.next()) {
                            String playerId = rs.getString(2);
                            accounts.add(rs.getString(1) + "|" + (playerId == null ? "null" : playerId)
                                    + "|" + rs.getString(3) + "|" + rs.getString(4));
                        }
                    }
                    accountsOk = accounts.equals(Set.of(
                            "system:source|null|SOURCE|fugu_coin",
                            "system:sink|null|SINK|fugu_coin"));
                }
                measured.put("accountsCount", counts.getOrDefault("accounts", -1L));
                measured.put("accountsOk", accountsOk);
                if (!accountsOk) {
                    seeds = false;
                    problems.add("seed-accounts-mismatch");
                }
            }
            // balance_projections: exactly the two zero system rows.
            {
                boolean balancesOk = false;
                if (counts.getOrDefault("balance_projections", -1L) == 2L) {
                    Set<String> projections = new TreeSet<>();
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT account_id, currency_id, balance_minor FROM balance_projections")) {
                        while (rs.next()) {
                            projections.add(rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getLong(3));
                        }
                    }
                    balancesOk = projections.equals(Set.of(
                            "system:source|fugu_coin|0",
                            "system:sink|fugu_coin|0"));
                }
                measured.put("balanceProjectionsCount", counts.getOrDefault("balance_projections", -1L));
                measured.put("balanceProjectionsOk", balancesOk);
                if (!balancesOk) {
                    seeds = false;
                    problems.add("seed-balance_projections-mismatch");
                }
            }
            // server_day_state: one row id=1, current_day=1, uptime >= 0.
            {
                boolean dayOk = false;
                long uptimeMs = -1L;
                long currentDay = -1L;
                if (counts.getOrDefault("server_day_state", -1L) == 1L) {
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT cumulative_uptime_ms, current_day FROM server_day_state WHERE id = 1")) {
                        if (rs.next()) {
                            uptimeMs = rs.getLong(1);
                            currentDay = rs.getLong(2);
                            dayOk = uptimeMs >= 0L && currentDay == 1L;
                        }
                    }
                }
                measured.put("serverDayStateCount", counts.getOrDefault("server_day_state", -1L));
                measured.put("serverDayCurrentDay", currentDay);
                measured.put("serverDayUptimeMs", uptimeMs);
                measured.put("serverDayStateOk", dayOk);
                if (!dayOk) {
                    seeds = false;
                    problems.add("seed-server_day_state-mismatch");
                }
            }
            // price_oracle_control: one row id=1, jev paused until 0.
            {
                boolean controlOk = false;
                if (counts.getOrDefault("price_oracle_control", -1L) == 1L) {
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT jev_paused_until_epoch_sec FROM price_oracle_control WHERE id = 1")) {
                        controlOk = rs.next() && rs.getLong(1) == 0L;
                    }
                }
                measured.put("priceOracleControlCount", counts.getOrDefault("price_oracle_control", -1L));
                measured.put("priceOracleControlOk", controlOk);
                if (!controlOk) {
                    seeds = false;
                    problems.add("seed-price_oracle_control-mismatch");
                }
            }
            // price_oracle_catalog: exact frozen seed set internally compared
            // against EXPECTED_PRICE_ORACLE_SEED_PRICES; prices and target ids
            // are never dumped into the report (counts only).
            {
                long catalogCount = counts.getOrDefault("price_oracle_catalog", -1L);
                long expectedCatalogCount =
                        (long) CoreSchemaVerifier.EXPECTED_PRICE_ORACLE_SEED_PRICES.size();
                long nonSeed = -1L;
                long duplicates = -1L;
                long missingCount = -1L;
                long extraCount = -1L;
                long priceMismatchCount = -1L;
                boolean catalogReadOk = false;
                try {
                    Map<String, Double> actualCatalog = new LinkedHashMap<>();
                    long nonSeedRows = 0L;
                    long duplicateRows = 0L;
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT target_id, price, version, last_proposal_id, updated_by"
                                         + " FROM price_oracle_catalog")) {
                        while (rs.next()) {
                            String targetId = rs.getString(1);
                            double price = rs.getDouble(2);
                            long version = rs.getLong(3);
                            String proposal = rs.getString(4);
                            String updatedBy = rs.getString(5);
                            if (version != 0L || !"seed".equals(proposal)
                                    || !"core-seed".equals(updatedBy)) {
                                nonSeedRows++;
                            }
                            if (targetId == null || actualCatalog.put(targetId, price) != null) {
                                duplicateRows++;
                            }
                        }
                    }
                    long missingRows = 0L;
                    long priceMismatchRows = 0L;
                    for (Map.Entry<String, Double> expected
                            : CoreSchemaVerifier.EXPECTED_PRICE_ORACLE_SEED_PRICES.entrySet()) {
                        Double actual = actualCatalog.get(expected.getKey());
                        if (actual == null) {
                            missingRows++;
                        } else if (Double.compare(actual.doubleValue(),
                                expected.getValue().doubleValue()) == 0) {
                            // Exact price match; counts only, never the value.
                        } else {
                            priceMismatchRows++;
                        }
                    }
                    long extraRows = 0L;
                    for (String target : actualCatalog.keySet()) {
                        if (!CoreSchemaVerifier.EXPECTED_PRICE_ORACLE_SEED_PRICES
                                .containsKey(target)) {
                            extraRows++;
                        }
                    }
                    nonSeed = nonSeedRows;
                    duplicates = duplicateRows;
                    missingCount = missingRows;
                    extraCount = extraRows;
                    priceMismatchCount = priceMismatchRows;
                    catalogReadOk = true;
                } catch (SQLException ignored) {
                    // Fail closed below: counts stay at the -1 sentinel and
                    // catalogReadOk stays false, so the seed check fails.
                }
                boolean catalogOk = catalogReadOk
                        && catalogCount == expectedCatalogCount
                        && nonSeed == 0L
                        && duplicates == 0L
                        && missingCount == 0L
                        && extraCount == 0L
                        && priceMismatchCount == 0L;
                measured.put("priceOracleCatalogCount", catalogCount);
                measured.put("priceOracleCatalogExpectedCount", expectedCatalogCount);
                measured.put("priceOracleCatalogNonSeedCount", nonSeed);
                measured.put("priceOracleCatalogDuplicateCount", duplicates);
                measured.put("priceOracleCatalogMissingCount", missingCount);
                measured.put("priceOracleCatalogExtraCount", extraCount);
                measured.put("priceOracleCatalogPriceMismatchCount", priceMismatchCount);
                measured.put("priceOracleCatalogOk", catalogOk);
                if (!catalogOk) {
                    seeds = false;
                    problems.add("seed-price_oracle_catalog-mismatch");
                }
            }
            // control_contract: id=1 pinned deployment/epoch, state ACTIVE.
            {
                boolean contractOk = false;
                if (counts.getOrDefault("control_contract", -1L) == 1L) {
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT deployment_id, control_epoch, core_local_state"
                                         + " FROM control_contract WHERE id = 1")) {
                        if (rs.next()) {
                            state = rs.getString(3) == null ? "" : rs.getString(3);
                            contractOk = DEPLOYMENT_ID.equals(rs.getString(1))
                                    && rs.getLong(2) == CONTROL_EPOCH
                                    && "ACTIVE".equals(state);
                        }
                    }
                }
                measured.put("controlContractCount", counts.getOrDefault("control_contract", -1L));
                measured.put("controlContractOk", contractOk);
                if (!contractOk) {
                    seeds = false;
                    problems.add("seed-control_contract-mismatch");
                }
            }
            seedsOk = seeds;

            // operations/postings: zero overall (layer B fugu-blocks:* incl.).
            blocksOperationCount = queryLong(conn,
                    "SELECT COUNT(*) FROM operations WHERE idempotency_key LIKE 'fugu-blocks:%'", -1L);
            blocksPostingCount = queryLong(conn,
                    "SELECT COUNT(*) FROM postings p JOIN operations o ON o.operation_id = p.operation_id"
                            + " WHERE o.idempotency_key LIKE 'fugu-blocks:%'", -1L);
            operationsOk = coreOperationCount == 0L && corePostingCount == 0L
                    && blocksOperationCount == 0L && blocksPostingCount == 0L;
            if (!operationsOk) {
                problems.add("operations/postings-not-zero:operations=" + coreOperationCount
                        + ",postings=" + corePostingCount
                        + ",blocksOperations=" + blocksOperationCount
                        + ",blocksPostings=" + blocksPostingCount);
            }

            // Business tables: only the bounded player-session tables may be
            // nonzero; every other business table must stay at zero.
            {
                Set<String> seedTables = new HashSet<>(CoreSchemaVerifier.SEED_TABLES);
                Map<String, Long> postRun = new LinkedHashMap<>();
                boolean bounded = true;
                for (String table : CoreSchemaVerifier.CORE_TABLES) {
                    if (seedTables.contains(table) || "balance_projections".equals(table)) {
                        continue;
                    }
                    long rows = counts.getOrDefault(table, -1L);
                    Long limit = allowedUpperBounds.get(table);
                    if (limit != null) {
                        if (rows < 0L || rows > limit.longValue()) {
                            bounded = false;
                            problems.add("allowed-business-out-of-bounds:" + table + "=" + rows);
                        }
                        if (rows > 0L) {
                            postRun.put(table, rows);
                        }
                    } else if (rows != 0L) {
                        bounded = false;
                        problems.add("business-table-not-empty:" + table + "=" + rows);
                    }
                }
                corePostRunBusinessCounts = Map.copyOf(postRun);
                businessOk = bounded;
            }

            // Player-keyed allowed tables: any player_id must be fugubot1's
            // offline UUID (the only player the wire probe joins as).
            {
                String expectedPlayerId = UUID.nameUUIDFromBytes(
                        "OfflinePlayer:fugubot1".getBytes(StandardCharsets.UTF_8)).toString();
                boolean playersBound = true;
                for (String table : playerKeyedAllowedTables) {
                    boolean tableOk = true;
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT DISTINCT player_id FROM \"" + table + "\"")) {
                        while (rs.next()) {
                            if (!expectedPlayerId.equals(rs.getString(1))) {
                                tableOk = false;
                                break;
                            }
                        }
                    }
                    measured.put("playerIdsOk:" + table, tableOk);
                    if (!tableOk) {
                        playersBound = false;
                        problems.add("player-id-mismatch:" + table);
                    }
                }
                playerIdsOk = playersBound;
            }

            unchanged = proof.verifyUnchangedAfterRead();
            if (!unchanged) {
                problems.add("changed-after-read");
            }
        } catch (Throwable ex) {
            problems.add("core-read-failed(" + ex.getClass().getSimpleName() + "): "
                    + sanitize(ex.getMessage()));
            measured.put("error", sanitize(ex.getMessage()));
        } finally {
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                    // Reader close failure does not change the measured verdict.
                }
            }
        }
        boolean ok = problems.isEmpty() && schemaPassed && seedsOk && operationsOk
                && businessOk && playerIdsOk && unchanged && "ACTIVE".equals(state);
        String detail = ok
                ? "quiescence-proved immutable Core read passes post-run validation: schema+seeds intact,"
                        + " operations/postings zero, only bounded fugubot1 player-session rows;"
                        + " INIT_EMPTY startup proof is the inspection copy, control_contract ACTIVE"
                : "Core post-run check failed: " + String.join(";", problems);
        coreDbOk = ok;
        measured.put("schemaPassed", schemaPassed);
        measured.put("seedChecksOk", seedsOk);
        measured.put("postRunBusinessCounts", corePostRunBusinessCounts);
        measured.put("allowedPlayerSessionTables", String.join(",", allowedUpperBounds.keySet()));
        measured.put("playerKeyedAllowedTables", String.join(",", playerKeyedAllowedTables));
        measured.put("postRunBusinessOk", businessOk);
        measured.put("allowedPlayerIdsOk", playerIdsOk);
        measured.put("operationCount", coreOperationCount);
        measured.put("postingCount", corePostingCount);
        measured.put("blocksOperationCount", blocksOperationCount);
        measured.put("blocksPostingCount", blocksPostingCount);
        measured.put("operationsZeroOk", operationsOk);
        measured.put("controlState", state);
        measured.put("liveDbRequiresInitEmpty", false);
        measured.put("unchangedAfterRead", unchanged);
        measured.put("problems", String.join(";", problems));
        measured.put("coreDbSha256", coreDbSha256);
        measured.put("coreDbSize", coreDbSize);
        if (Files.isRegularFile(coreDb, LinkOption.NOFOLLOW_LINKS)) {
            try {
                measured.put("shaUnchangedAfterClose", sha256Hex(coreDb).equals(coreDbSha256));
            } catch (IOException ignored) {
                measured.put("shaUnchangedAfterClose", false);
            }
        }
        addCheck("core-db", ok, detail, measured);
    }

    // ------------------------------------------------------------------ 6. Core copy

    private void checkCoreInspectionCopy() throws IOException {
        Path liveCoreDb = runDir.resolve("plugins").resolve("FuguCore").resolve("fugu-core.db");
        Path copyPath = configPathOrDefault("core-db.inspection-copy-path", "inspection/fugu-core-inspection.db");
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean ok = false;
        String detail;
        try {
            if (!Files.isRegularFile(copyPath, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(copyPath)) {
                throw new IllegalStateException("core inspection copy missing or not regular non-symlink");
            }
            coreCopySize = Files.size(copyPath);
            coreCopySha256 = sha256Hex(copyPath);

            Map<String, Object> copyInfo = probeJson == null ? null : asObject(probeJson.get("coreInspectionCopy"));
            String probeSha = copyInfo == null ? null : stringField(copyInfo, "copySha256");
            Long probeSize = copyInfo == null ? null : longField(copyInfo, "copySize");
            String method = copyInfo == null ? null : stringField(copyInfo, "method");
            Boolean sidecarsUnchanged = copyInfo == null ? null : boolField(copyInfo, "originalSidecarsUnchanged");
            String quickCheck = copyInfo == null ? null : stringField(copyInfo, "copyQuickCheck");
            Long tableCount = copyInfo == null ? null : longField(copyInfo, "tableCount");
            Long historyRows = copyInfo == null ? null : longField(copyInfo, "schemaHistoryRows");

            boolean probeFactsOk = copyInfo != null
                    && isNonBlank(method)
                    && Boolean.TRUE.equals(sidecarsUnchanged)
                    && "ok".equals(quickCheck)
                    && Long.valueOf(31L).equals(tableCount)
                    && Long.valueOf(14L).equals(historyRows)
                    && coreCopySha256.equals(probeSha)
                    && probeSize != null && probeSize.longValue() == coreCopySize;
            boolean distinctPath = !samePathCi(copyPath, liveCoreDb);

            if (!isNonBlank(coreCopySetId) || !isNonBlank(coreCopyGenerationProof)) {
                throw new IllegalStateException("core copy set id/generation proof missing in live config");
            }
            SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                    coreCopySetId, coreCopyGenerationProof, copyPath, null);
            CoreSchemaVerifier.VerificationResult result = CoreSchemaVerifier.verifyInitialEmpty(
                    copyPath, bound, new CoreSchemaVerifier.ExpectedControl(DEPLOYMENT_ID, CONTROL_EPOCH));
            boolean unchanged = bound.verifyUnchangedAfterRead();
            ok = probeFactsOk && distinctPath && result.passed() && unchanged;
            measured.put("passed", result.passed());
            measured.put("problems", String.join(";", result.problems()));
            measured.put("probeFactsOk", probeFactsOk);
            measured.put("distinctFromLivePath", distinctPath);
            measured.put("unchangedAfterRead", unchanged);
            measured.put("methodPresent", isNonBlank(method));
            measured.put("originalSidecarsUnchanged", Boolean.TRUE.equals(sidecarsUnchanged));
            measured.put("copyQuickCheckOk", "ok".equals(quickCheck));
            measured.put("probeTableCount", tableCount == null ? -1L : tableCount);
            measured.put("probeSchemaHistoryRows", historyRows == null ? -1L : historyRows);
            detail = ok
                    ? "inspection copy matches probe pins and passes INIT_EMPTY via bound copy set"
                    : "core inspection copy mismatch: " + String.join(";", result.problems());
        } catch (Throwable ex) {
            detail = "core inspection copy check failed (" + ex.getClass().getSimpleName() + "): "
                    + sanitize(ex.getMessage());
            measured.put("error", sanitize(ex.getMessage()));
        }
        coreStartupInitialEmptyVerifiedByCopy = ok;
        measured.put("coreStartupInitialEmptyVerifiedByCopy", ok);
        measured.put("coreStartupInitialEmptyVerifiedOnInspectionCopy", ok);
        measured.put("coreInspectionCopySha256", coreCopySha256);
        measured.put("coreInspectionCopySize", coreCopySize);
        addCheck("core-inspection-copy", ok, detail, measured);
    }

    // ------------------------------------------------------------------ 7. Blocks DB

    private void checkBlocksDb() throws IOException {
        Path blocksDb = configPathOrDefault("blocks-db-path", "blocks-db/blocks.db");
        Map<String, Object> measured = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Connection conn = null;
        SqliteReadOnlyOpener.QuiescenceProof proof = null;
        Path copyDbPath = null;
        String route = "none";
        String immutableError = "";
        try {
            if (!Files.isRegularFile(blocksDb, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(blocksDb)) {
                throw new IllegalStateException("blocks db missing or not regular non-symlink");
            }
            blocksDbSize = Files.size(blocksDb);
            blocksDbSha256 = sha256Hex(blocksDb);

            boolean clean = false;
            try {
                clean = SqliteReadOnlyOpener.SidecarSnapshot.observe(blocksDb).cleanForImmutable();
            } catch (IOException ignored) {
                clean = false;
            }
            if (clean) {
                try {
                    proof = SqliteReadOnlyOpener.QuiescenceProof.bind(
                            "baseline-verify-blocks-" + sanitizeToken(runExecutionId),
                            blocksDb, "baseline-verifier");
                    conn = SqliteReadOnlyOpener.openImmutableVerified(blocksDb, proof);
                    route = "immutable";
                } catch (Throwable ex) {
                    immutableError = sanitize(ex.getMessage());
                    conn = null;
                    proof = null;
                }
            }
            if (conn == null) {
                route = "copy";
                copyDbPath = prepareBlocksCopy(blocksDb);
                SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                        "baseline-verify-blocks-copy", "baseline-verifier-copy-v1", copyDbPath, null);
                conn = SqliteReadOnlyOpener.openInspectionCopyVerified(bound);
            }
            measured.put("route", route);
            if (!immutableError.isEmpty()) {
                measured.put("immutableError", immutableError);
            }

            BlocksSchemaDdl.SchemaInfo info;
            try {
                info = BlocksSchemaDdl.verifySchema(conn, false);
                measured.put("tableCount", (long) info.tableCount());
                measured.put("indexCount", (long) info.indexCount());
                measured.put("uniqueIndexCount", (long) info.uniqueIndexCount());
                measured.put("triggerCount", (long) info.triggerCount());
            } catch (RuntimeException ex) {
                problems.add("schema-verify: " + sanitize(ex.getMessage()));
                measured.put("tableCount", -1L);
            }

            // schema_meta singleton.
            long metaRows = -1L;
            long metaId = -1L;
            long metaVersion = -1L;
            String metaSha = "";
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id, version, schema_sha256 FROM schema_meta ORDER BY id")) {
                long count = 0L;
                while (rs.next()) {
                    count++;
                    metaId = rs.getLong(1);
                    metaVersion = rs.getLong(2);
                    metaSha = rs.getString(3);
                }
                metaRows = count;
            } catch (SQLException ex) {
                problems.add("schema_meta unreadable");
            }
            boolean metaOk = metaRows == 1L && metaId == 1L && metaVersion == 1L
                    && BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256.equals(metaSha);
            measured.put("schemaMetaRows", metaRows);
            measured.put("schemaMetaVersion", metaVersion);
            measured.put("schemaMetaShaOk", BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256.equals(metaSha));
            if (!metaOk) {
                problems.add("schema_meta mismatch");
            }

            // All 24 tables: schema_meta 1, integrity_checkpoints 1, other 22 zero.
            Set<String> expectedTables = new TreeSet<>(CanonicalStateDigest.CANONICAL_TABLES);
            expectedTables.add("integrity_checkpoints");
            expectedTables.add("block_order_events");
            Set<String> actualTables = new TreeSet<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
                while (rs.next()) {
                    actualTables.add(rs.getString(1));
                }
            } catch (SQLException ex) {
                problems.add("table inventory unreadable");
            }
            measured.put("actualTableCount", (long) actualTables.size());
            if (!actualTables.equals(expectedTables)) {
                problems.add("table inventory mismatch count=" + actualTables.size());
            }
            for (String table : expectedTables) {
                long rows = queryLong(conn, "SELECT COUNT(*) FROM \"" + table.replace("\"", "\"\"") + "\"", -1L);
                measured.put("rows:" + table, rows);
                long expected = ("schema_meta".equals(table) || "integrity_checkpoints".equals(table)) ? 1L : 0L;
                if (rows != expected) {
                    problems.add("rows:" + table + "=" + rows);
                }
            }

            // Checkpoint seq 1 and all digest recomputations.
            try {
                CanonicalStateDigest.AnchorCheckpoint row =
                        CanonicalStateDigest.AnchorCheckpoint.readStored(conn, 1L);
                blocksCheckpoint = row;
                boolean fieldsOk = row.anchorSeq() == 1L
                        && row.walLineSeq() == 1L
                        && ("init:" + sealedRestoreSetId).equals(row.boundaryId())
                        && row.boundaryStepSeq() == 1L
                        && "INIT_EMPTY".equals(row.boundaryPhase())
                        && row.boundaryOutcome() == null
                        && "INIT".equals(row.boundaryDomain())
                        && sealedRestoreSetId.equals(row.boundaryRefId())
                        && DEPLOYMENT_ID.equals(row.deploymentId())
                        && row.controlEpoch() == CONTROL_EPOCH
                        && sealedRestoreSetId.equals(row.restoreSetId())
                        && row.restoreManifestSha256() == null
                        && row.supersedesRestoreSetId() == null
                        && row.supersedesAnchorSeq() == null
                        && row.restoredFromLocalSeq() == null
                        && row.schemaVersion() == 1L;
                String genesis = CanonicalStateDigest.genesisChainDigest(DEPLOYMENT_ID, sealedRestoreSetId);
                String canonicalNow = CanonicalStateDigest.computeCanonicalStateDigest(conn);
                Map<IndependentEvidenceArea, String> empty = ExternalWalStore.computeDigests(List.of());
                boolean digestsOk = genesis.equals(row.prevChainDigest())
                        && canonicalNow.equals(row.canonicalStateDigest())
                        && row.verifyEventChainDigest()
                        && empty.get(IndependentEvidenceArea.CORE).equals(row.coreIndependentDigest())
                        && empty.get(IndependentEvidenceArea.WORLD).equals(row.worldIndependentDigest())
                        && empty.get(IndependentEvidenceArea.PLAYERS).equals(row.playersIndependentDigest())
                        && empty.get(IndependentEvidenceArea.GATEWAY).equals(row.gatewayIndependentDigest())
                        && ExternalWalStore.withEventChainDigest(row).eventChainDigest()
                                .equals(row.eventChainDigest());
                measured.put("checkpointFieldsOk", fieldsOk);
                measured.put("boundaryId", row.boundaryId() == null ? "" : row.boundaryId());
                measured.put("boundaryPhase", row.boundaryPhase() == null ? "" : row.boundaryPhase());
                measured.put("restoreSetId", row.restoreSetId() == null ? "" : row.restoreSetId());
                measured.put("prevChainIsGenesis", genesis.equals(row.prevChainDigest()));
                measured.put("canonicalDigestMatchesRecomputed", canonicalNow.equals(row.canonicalStateDigest()));
                measured.put("eventChainDigestVerified", row.verifyEventChainDigest());
                measured.put("fourDigestsAreEmptyInventory", digestsOk
                        && empty.get(IndependentEvidenceArea.CORE).equals(row.coreIndependentDigest()));
                measured.put("canonicalStateDigest", row.canonicalStateDigest());
                measured.put("eventChainDigest", row.eventChainDigest());
                measured.put("digestCORE", row.coreIndependentDigest());
                measured.put("digestWORLD", row.worldIndependentDigest());
                measured.put("digestPLAYERS", row.playersIndependentDigest());
                measured.put("digestGATEWAY", row.gatewayIndependentDigest());
                if (!fieldsOk) {
                    problems.add("checkpoint fields mismatch");
                }
                if (!digestsOk) {
                    problems.add("checkpoint digest recomputation mismatch");
                }
            } catch (SQLException ex) {
                problems.add("checkpoint row unreadable");
                measured.put("checkpointFieldsOk", false);
                measured.put("error", sanitize(ex.getMessage()));
            }
        } catch (Throwable ex) {
            problems.add("blocks read failed: " + sanitize(ex.getMessage()));
            measured.put("error", sanitize(ex.getMessage()));
        } finally {
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                    // Reader close failure does not change the verdict.
                }
            }
        }

        boolean originalUnchanged = false;
        try {
            if (Files.isRegularFile(blocksDb, LinkOption.NOFOLLOW_LINKS)) {
                originalUnchanged = sha256Hex(blocksDb).equals(blocksDbSha256)
                        && Files.size(blocksDb) == blocksDbSize;
            }
            if ("immutable".equals(route) && proof != null) {
                originalUnchanged = originalUnchanged && proof.verifyUnchangedAfterRead();
            }
        } catch (IOException ignored) {
            originalUnchanged = false;
        }
        measured.put("originalUnchangedAfterRead", originalUnchanged);
        if (!originalUnchanged) {
            problems.add("original blocks db changed across read");
        }
        if (copyDbPath != null) {
            deleteWithSidecars(copyDbPath);
        }
        boolean ok = problems.isEmpty() && originalUnchanged;
        addCheck("blocks-db", ok,
                ok ? "read-only Blocks DB passes frozen schema; singleton meta/checkpoint and all digest recomputations match"
                        : "Blocks DB verification failed: " + String.join(";", problems),
                measured);
    }

    private Path prepareBlocksCopy(Path blocksDb) throws IOException {
        Path tmpDir = runDir.resolve("verifier-tmp");
        Files.createDirectories(tmpDir);
        Path dest = tmpDir.resolve("blocks-verify.db");
        for (String suffix : List.of("", "-wal", "-shm", "-journal")) {
            Path src = sidecar(blocksDb, suffix);
            Path dst = sidecar(dest, suffix);
            if (!Files.exists(src, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            if (Files.isSymbolicLink(src) || !Files.isRegularFile(src, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("blocks sidecar not regular non-symlink: " + suffix);
            }
            if (Files.exists(dst, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(dst)) {
                    throw new IllegalStateException("verifier temp sidecar is a symlink: " + suffix);
                }
                Files.deleteIfExists(dst);
            }
            Files.copy(src, dst);
        }
        return dest;
    }

    // ------------------------------------------------------------------ 8. anchor

    private void checkExternalAnchor() throws IOException {
        Path anchorDir = configPathOrDefault("external-anchor-dir", "external-anchor");
        Path walPath = anchorDir.resolve(ExternalWalStore.WAL_FILE_NAME);
        Path mirrorPath = anchorDir.resolve(ExternalWalStore.MIRROR_FILE_NAME);
        Path snapshotPath = anchorDir.resolve(ExternalWalStore.SNAPSHOT_DIR_NAME).resolve("anchor-1.json");
        Map<String, Object> measured = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        try {
            boolean walRegular = Files.isRegularFile(walPath, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(walPath);
            boolean mirrorRegular = Files.isRegularFile(mirrorPath, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(mirrorPath);
            boolean snapshotRegular = Files.isRegularFile(snapshotPath, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(snapshotPath);
            measured.put("walRegular", walRegular);
            measured.put("mirrorRegular", mirrorRegular);
            measured.put("snapshotRegular", snapshotRegular);
            if (!walRegular || !mirrorRegular || !snapshotRegular) {
                problems.add("anchor files missing/not regular");
            }
            if (walRegular) {
                anchorWalSha256 = sha256Hex(walPath);
                String walText = Files.readString(walPath, StandardCharsets.UTF_8);
                for (String secret : secretValues) {
                    if (!secret.isBlank() && walText.contains(secret)) {
                        problems.add("wal contains a config secret value");
                        break;
                    }
                }
            }
            if (mirrorRegular) {
                anchorMirrorSha256 = sha256Hex(mirrorPath);
            }
            if (snapshotRegular) {
                snapshotSha256 = sha256Hex(snapshotPath);
            }

            ExternalWalStore store = new ExternalWalStore(anchorDir, directory -> { });
            List<ExternalWalStore.WalEntry> entries = store.readWalEntriesStrict();
            measured.put("walEntryCount", (long) entries.size());
            if (entries.size() != 1) {
                problems.add("wal entry count != 1");
            } else {
                ExternalWalStore.WalEntry entry = entries.get(0);
                var cp = entry.checkpoint();
                boolean dbMatches = blocksCheckpoint != null && cp.storedEquals(blocksCheckpoint);
                boolean mirrorMatches = store.readMirrorEntry()
                        .map(m -> m.storedEquals(entry)).orElse(false);
                measured.put("restoreGen", entry.restoreGen());
                measured.put("inventoryBaseAnchorSeq", entry.inventoryBaseAnchorSeq());
                measured.put("dbRowStoredEquals", dbMatches);
                measured.put("mirrorStoredEquals", mirrorMatches);
                if (entry.restoreGen() != 0L) {
                    problems.add("restoreGen != 0");
                }
                if (entry.inventoryBaseAnchorSeq() != 1L) {
                    problems.add("inventoryBaseAnchorSeq != 1");
                }
                if (!dbMatches) {
                    problems.add("wal checkpoint != db row");
                }
                if (!mirrorMatches) {
                    problems.add("mirror != wal entry");
                }
                if (snapshotRegular) {
                    boolean fileShaOk = snapshotSha256.equals(entry.inventorySnapshotManifestSha256());
                    measured.put("snapshotShaMatchesEntry", fileShaOk);
                    if (!fileShaOk) {
                        problems.add("snapshot file sha != entry manifest sha");
                    }
                    try {
                        ExternalWalStore.InventorySnapshot snapshot =
                                ExternalWalStore.parseSnapshotBytes(Files.readAllBytes(snapshotPath));
                        boolean snapOk = snapshot.anchorSeq() == 1L
                                && sealedRestoreSetId.equals(snapshot.restoreSetId())
                                && snapshot.restoreGen() == 0L
                                && snapshot.records() != null
                                && snapshot.records().isEmpty();
                        measured.put("snapshotAnchorSeq", snapshot.anchorSeq());
                        measured.put("snapshotRecordCount", (long) snapshot.records().size());
                        measured.put("snapshotOk", snapOk);
                        if (!snapOk) {
                            problems.add("snapshot identity/records mismatch");
                        }
                    } catch (RuntimeException ex) {
                        problems.add("snapshot parse failed");
                        measured.put("snapshotOk", false);
                    }
                }
            }
            var self = store.verifyExternalSelfConsistency();
            measured.put("selfConsistencyOk", self.ok());
            measured.put("selfConsistencyProblems", String.join(";", self.problems()));
            if (!self.ok()) {
                problems.add("external self-consistency failed");
            }
            measured.put("currentRestoreGen", store.currentRestoreGen());
            measured.put("lastSeq", store.lastSeq());
            if (store.currentRestoreGen() != 0L || store.lastSeq() != 1L) {
                problems.add("tail gen/seq mismatch");
            }
        } catch (Throwable ex) {
            problems.add("anchor read failed: " + sanitize(ex.getMessage()));
            measured.put("error", sanitize(ex.getMessage()));
        }
        measured.put("anchorWalSha256", anchorWalSha256);
        measured.put("anchorMirrorSha256", anchorMirrorSha256);
        measured.put("inventorySnapshotSha256", snapshotSha256);
        addCheck("external-anchor", problems.isEmpty(),
                problems.isEmpty()
                        ? "external WAL/mirror/snapshot agree with the DB seq1 row and self-consistency passes"
                        : "external anchor verification failed: " + String.join(";", problems),
                measured);
    }

    // ------------------------------------------------------------------ 9. gateway

    private void checkGateway() throws IOException {
        Path gatewayRoot = configPathOrDefault("gateway-blocks-root", "blocks-root");
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean ok = false;
        String detail;
        try {
            boolean dirOk = Files.isDirectory(gatewayRoot, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(gatewayRoot);
            long files = 0L;
            boolean symlinkSeen = false;
            if (dirOk) {
                try (var stream = Files.walk(gatewayRoot)) {
                    for (Path p : stream.toList()) {
                        if (p.equals(gatewayRoot)) {
                            continue;
                        }
                        if (Files.isSymbolicLink(p)) {
                            symlinkSeen = true;
                        } else if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                            files++;
                        }
                    }
                }
            }
            gatewayFileCount = files;
            gatewayOk = dirOk && files == 0L && !symlinkSeen;
            ok = gatewayOk;
            measured.put("directoryPresent", dirOk);
            measured.put("symlinkSeen", symlinkSeen);
            measured.put("fileCount", files);
            detail = ok ? "gateway blocks-root contains zero regular files recursively"
                    : "gateway blocks-root missing/symlinked or contains files/symlinks";
        } catch (IOException ex) {
            detail = "gateway scan failed: " + sanitize(ex.getMessage());
            measured.put("error", sanitize(ex.getMessage()));
        }
        addCheck("gateway-blocks-root", ok, detail, measured);
    }

    // ------------------------------------------------------------------ 10. world/dats

    private ProbeWorldInfo probeWorldInfo() {
        Map<String, Object> world = probeJson == null ? null : asObject(probeJson.get("world"));
        String folderText = world == null ? null : stringField(world, "folder");
        String rootText = world == null ? null : stringField(world, "root");
        String playersText = world == null ? null : stringField(world, "playersDataDir");
        Path folder = folderText == null || folderText.isBlank()
                ? runDir.resolve("world").toAbsolutePath().normalize()
                : resolvePathText(folderText);
        Path root = rootText == null || rootText.isBlank()
                ? runDir.resolve("world").toAbsolutePath().normalize()
                : resolvePathText(rootText);
        return new ProbeWorldInfo(world, folder, root, playersText);
    }

    private record ProbeWorldInfo(Map<String, Object> world, Path folder, Path root, String playersText) {}

    private Path resolvePathText(String text) {
        Path p = Path.of(text);
        if (!p.isAbsolute()) {
            p = runDir.resolve(p);
        }
        return p.toAbsolutePath().normalize();
    }

    private void checkWorldMarkers() {
        Map<String, Object> measured = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        ProbeWorldInfo info = probeWorldInfo();
        Set<Path> folders = new LinkedHashSet<>();
        Set<String> seenFolderKeys = new HashSet<>();
        addWorldFolder(folders, seenFolderKeys, info.folder());
        addWorldFolder(folders, seenFolderKeys, info.root());
        addWorldFolder(folders, seenFolderKeys, runDir.resolve("world"));

        Path worldRootWalk = runDir.resolve("world");
        if (Files.isDirectory(worldRootWalk, LinkOption.NOFOLLOW_LINKS)) {
            try (var stream = Files.walk(worldRootWalk)) {
                for (Path p : stream.toList()) {
                    if (!p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".mca")) {
                        continue;
                    }
                    if (Files.isSymbolicLink(p) || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        problems.add("mca entry not regular non-symlink");
                        continue;
                    }
                    mcaFilesFound.add(p.toAbsolutePath().normalize());
                    Path regionDir = p.getParent();
                    Path folderCandidate = regionDir == null ? null : regionDir.getParent();
                    addWorldFolder(folders, seenFolderKeys, folderCandidate);
                }
            } catch (IOException ex) {
                problems.add("world walk failed: " + sanitize(ex.getMessage()));
            }
        }
        mcaFileCount = mcaFilesFound.size();

        long chunks = 0L;
        long markers = 0L;
        boolean anyFolderExists = false;
        StringBuilder folderDetail = new StringBuilder();
        for (Path folder : folders) {
            boolean exists = Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS);
            anyFolderExists = anyFolderExists || exists;
            try {
                RegionMcaFileReader.CustomMarkerScan scan = RegionMcaFileReader.scanCustomMarkers(folder);
                chunks += scan.chunkCount();
                markers += scan.markerCount();
                if (!scan.readable()) {
                    problems.add("unreadable world folder scan");
                }
                if (scan.markerCount() != 0L) {
                    problems.add("custom markers found");
                }
                folderDetail.append(relSlashOrName(folder))
                        .append(":readable=").append(scan.readable())
                        .append(",chunks=").append(scan.chunkCount())
                        .append(",markers=").append(scan.markerCount()).append(";");
            } catch (Throwable ex) {
                problems.add("scanCustomMarkers failed for a world folder");
                folderDetail.append(relSlashOrName(folder)).append(":error=")
                        .append(sanitize(ex.getMessage())).append(";");
            }
        }
        if (!anyFolderExists) {
            problems.add("no world folder exists");
        }
        totalChunks = chunks;
        totalMarkers = markers;
        worldScanOk = problems.isEmpty();
        measured.put("foldersScanned", (long) folders.size());
        measured.put("chunkCount", chunks);
        measured.put("markerCount", markers);
        measured.put("mcaFileCount", mcaFileCount);
        measured.put("perFolder", folderDetail.toString());
        addCheck("world-custom-markers", problems.isEmpty(),
                problems.isEmpty()
                        ? "every world folder scans readable with zero fugu_blocks custom markers"
                        : "world custom-marker scan failed: " + String.join(";", problems),
                measured);
    }

    private static void addWorldFolder(Set<Path> folders, Set<String> seenKeys, Path folder) {
        if (folder == null) {
            return;
        }
        Path normalized = folder.toAbsolutePath().normalize();
        String key = normalized.toString().toLowerCase(Locale.ROOT);
        if (seenKeys.add(key)) {
            folders.add(normalized);
        }
    }

    private void checkPlayerData() {
        Map<String, Object> measured = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        ProbeWorldInfo info = probeWorldInfo();
        Path worldFolderForProbe = Files.isDirectory(info.folder(), LinkOption.NOFOLLOW_LINKS)
                ? info.folder() : info.root();
        Path levelRoot = PlayerDatFileProbe.resolveLevelRoot(worldFolderForProbe);

        Set<Path> datDirs = new LinkedHashSet<>();
        Set<String> seenKeys = new HashSet<>();
        if (info.playersText() != null && !info.playersText().isBlank()) {
            addDatDir(datDirs, seenKeys, resolvePathText(info.playersText()));
        }
        addDatDir(datDirs, seenKeys, levelRoot.resolve("players").resolve("data"));
        addDatDir(datDirs, seenKeys, levelRoot.resolve("playerdata"));
        addDatDir(datDirs, seenKeys, runDir.resolve("world").resolve("players").resolve("data"));
        addDatDir(datDirs, seenKeys, runDir.resolve("world").resolve("playerdata"));

        Set<String> seenFiles = new HashSet<>();
        List<Path> datFiles = new ArrayList<>();
        for (Path dir : datDirs) {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try (var stream = Files.walk(dir)) {
                for (Path p : stream.toList()) {
                    if (!p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".dat")) {
                        continue;
                    }
                    Path normalized = p.toAbsolutePath().normalize();
                    if (!seenFiles.add(normalized.toString().toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                    if (Files.isSymbolicLink(p) || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        problems.add("dat entry not regular non-symlink");
                        continue;
                    }
                    datFiles.add(normalized);
                }
            } catch (IOException ex) {
                problems.add("playerdata walk failed: " + sanitize(ex.getMessage()));
            }
        }
        datFilesFound.addAll(datFiles);
        datCount = datFiles.size();

        PlayerDatFileProbe probe = new PlayerDatFileProbe();
        long clean = 0L;
        StringBuilder perFile = new StringBuilder();
        for (Path datFile : datFiles) {
            String fileName = datFile.getFileName().toString();
            String stem = fileName.substring(0, fileName.length() - ".dat".length());
            String uuidText = null;
            boolean uuidOk = false;
            try {
                UUID uuid = UUID.fromString(stem);
                uuidText = uuid.toString();
                uuidOk = uuidText.equals(stem);
            } catch (RuntimeException ignored) {
                uuidOk = false;
            }
            if (!uuidOk) {
                problems.add("dat filename is not a canonical UUID");
                perFile.append(stem).append(":bad-uuid;");
                continue;
            }
            PlayerDatFileProbe.Probe result = probe.probe(worldFolderForProbe, uuidText);
            boolean fileMatches = result.file() != null
                    && samePathCi(result.file(), datFile);
            boolean thisClean = result.state() == PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS
                    && result.ownerMatched() && fileMatches;
            if (thisClean) {
                clean++;
            } else {
                problems.add("dat probe not clean/owner-matched: " + result.state());
            }
            perFile.append(uuidText).append(":").append(result.state().name())
                    .append(":owner=").append(result.ownerMatched())
                    .append(":fileMatch=").append(fileMatches).append(";");
        }
        datCleanCount = clean;
        playersOk = problems.isEmpty();
        measured.put("datDirsChecked", (long) datDirs.size());
        measured.put("datCount", datCount);
        measured.put("cleanDatCount", clean);
        measured.put("perFile", perFile.toString());
        addCheck("player-data-clean", problems.isEmpty(),
                problems.isEmpty()
                        ? "every player .dat probes clean with owner match and zero custom markers"
                        : "player data verification failed: " + String.join(";", problems),
                measured);
    }

    private static void addDatDir(Set<Path> dirs, Set<String> seenKeys, Path dir) {
        if (dir == null) {
            return;
        }
        Path normalized = dir.toAbsolutePath().normalize();
        if (seenKeys.add(normalized.toString().toLowerCase(Locale.ROOT))) {
            dirs.add(normalized);
        }
    }

    // ------------------------------------------------------------------ areas

    private void checkAreas() {
        // Measured custom-block inventory: one record per custom asset. The
        // closed baseline has none in any area (zero markers/files/custom
        // Core operations; the bounded fugubot1 player-session rows allowed
        // by the post-run Core check are not custom-block inventory), so the
        // measured digests are the empty-inventory digests, recomputed here.
        long worldRecords = totalMarkers;
        long playersRecords = datCount - datCleanCount;
        long gatewayRecords = gatewayFileCount;
        long coreRecords = coreDbOk ? 0L : 1L;
        Map<IndependentEvidenceArea, String> measuredDigests =
                ExternalWalStore.computeDigests(List.of());
        boolean checkpointMatches = blocksCheckpoint != null
                && measuredDigests.get(IndependentEvidenceArea.CORE)
                        .equals(blocksCheckpoint.coreIndependentDigest())
                && measuredDigests.get(IndependentEvidenceArea.WORLD)
                        .equals(blocksCheckpoint.worldIndependentDigest())
                && measuredDigests.get(IndependentEvidenceArea.PLAYERS)
                        .equals(blocksCheckpoint.playersIndependentDigest())
                && measuredDigests.get(IndependentEvidenceArea.GATEWAY)
                        .equals(blocksCheckpoint.gatewayIndependentDigest());
        boolean digestsHex = measuredDigests.values().stream()
                .allMatch(v -> v != null && v.matches(HEX64_PATTERN));
        boolean ok = worldScanOk && playersOk && gatewayOk && coreDbOk
                && worldRecords == 0L && playersRecords == 0L && gatewayRecords == 0L
                && coreRecords == 0L && checkpointMatches && digestsHex;
        areaDigests.clear();
        areaDigests.putAll(measuredDigests);
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("worldScanOk", worldScanOk);
        measured.put("playersOk", playersOk);
        measured.put("gatewayOk", gatewayOk);
        measured.put("coreDbOk", coreDbOk);
        measured.put("coreCustomRecords", coreRecords);
        measured.put("worldCustomRecords", worldRecords);
        measured.put("playersCustomRecords", playersRecords);
        measured.put("gatewayRecords", gatewayRecords);
        measured.put("checkpointDigestsMatchMeasured", checkpointMatches);
        for (IndependentEvidenceArea area : AREA_ORDER) {
            measured.put("digest" + area.name(), measuredDigests.get(area));
        }
        addCheck("areas-measured-digests", ok,
                ok ? "four-area measured custom inventory is empty and digests match the sealed checkpoint"
                        : "measured area inventory/digests mismatch or an upstream area check failed",
                measured);
    }

    // ------------------------------------------------------------------ 11. probe

    private void checkProbeReport() {
        String schema = probeJson == null ? null : stringField(probeJson, "schema");
        Boolean completed = probeJson == null ? null : boolField(probeJson, "completed");
        List<Object> errors = probeJson == null ? null : listField(probeJson, "errors");
        Boolean onlineMode = probeJson == null ? null : boolField(probeJson, "onlineMode");
        String paperVersion = probeJson == null ? null : stringField(probeJson, "paperVersion");
        String bukkitVersion = probeJson == null ? null : stringField(probeJson, "bukkitVersion");
        Long dataVersion = probeJson == null ? null : longField(probeJson, "dataVersion");
        Map<String, Object> plugins = probeJson == null ? null : asObject(probeJson.get("plugins"));
        Boolean coreEnabled = plugins == null ? null : boolField(plugins, "fuguCoreEnabled");
        Boolean blocksEnabled = plugins == null ? null : boolField(plugins, "fuguBlocksEnabled");
        Boolean probeEnabled = plugins == null ? null : boolField(plugins, "probeEnabled");
        Map<String, Object> world = probeJson == null ? null : asObject(probeJson.get("world"));
        String worldUuid = world == null ? null : stringField(world, "uuid");
        String worldFolder = world == null ? null : stringField(world, "folder");
        String worldRoot = world == null ? null : stringField(world, "root");
        Map<String, Object> copyInfo = probeJson == null ? null : asObject(probeJson.get("coreInspectionCopy"));
        boolean copyPresent = copyInfo != null
                && isNonBlank(stringField(copyInfo, "method"))
                && stringField(copyInfo, "copySha256") != null
                && longField(copyInfo, "copySize") != null
                && Boolean.TRUE.equals(boolField(copyInfo, "originalSidecarsUnchanged"))
                && "ok".equals(stringField(copyInfo, "copyQuickCheck"))
                && Long.valueOf(31L).equals(longField(copyInfo, "tableCount"))
                && Long.valueOf(14L).equals(longField(copyInfo, "schemaHistoryRows"));
        boolean ok = probeJson != null
                && PROBE_SCHEMA.equals(schema)
                && Boolean.TRUE.equals(completed)
                && errors != null && errors.isEmpty()
                && Boolean.FALSE.equals(onlineMode)
                && paperVersion != null && paperVersion.startsWith("26.2-87")
                && "26.2.build.87-stable".equals(bukkitVersion)
                && Long.valueOf(4903L).equals(dataVersion)
                && Boolean.TRUE.equals(coreEnabled)
                && Boolean.TRUE.equals(blocksEnabled)
                && Boolean.TRUE.equals(probeEnabled)
                && isNonBlank(worldUuid) && isNonBlank(worldFolder) && isNonBlank(worldRoot)
                && copyPresent;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("parsed", probeJson != null);
        measured.put("schema", schema == null ? "" : schema);
        measured.put("completed", Boolean.TRUE.equals(completed));
        measured.put("errorsEmpty", errors != null && errors.isEmpty());
        measured.put("onlineMode", onlineMode == null ? "missing" : onlineMode.toString());
        measured.put("paperVersion", paperVersion == null ? "" : paperVersion);
        measured.put("bukkitVersion", bukkitVersion == null ? "" : bukkitVersion);
        measured.put("dataVersion", dataVersion == null ? -1L : dataVersion);
        measured.put("fuguCoreEnabled", Boolean.TRUE.equals(coreEnabled));
        measured.put("fuguBlocksEnabled", Boolean.TRUE.equals(blocksEnabled));
        measured.put("probeEnabled", Boolean.TRUE.equals(probeEnabled));
        measured.put("worldUuidPresent", isNonBlank(worldUuid));
        measured.put("worldFolderPresent", isNonBlank(worldFolder));
        measured.put("worldRootPresent", isNonBlank(worldRoot));
        measured.put("coreInspectionCopyPresent", copyPresent);
        addCheck("probe-report", ok,
                ok ? "baseline probe report completed on Paper 26.2-87 with all plugins enabled"
                        : "probe report missing/unparseable or header/world/copy facts mismatch",
                measured);
    }

    // ------------------------------------------------------------------ 12. wire

    private void checkWireReport() {
        String schema = wireJson == null ? null : stringField(wireJson, "schema");
        Boolean completed = wireJson == null ? null : boolField(wireJson, "completed");
        List<Object> errors = wireJson == null ? null : listField(wireJson, "errors");
        String host = wireJson == null ? null : stringField(wireJson, "host");
        Long port = wireJson == null ? null : longField(wireJson, "port");
        String username = wireJson == null ? null : stringField(wireJson, "username");
        Long protocol = wireJson == null ? null : longField(wireJson, "protocolVersion");
        List<String> channels = wireJson == null ? null : stringList(listField(wireJson, "channelsRegistered"));
        List<String> caps = wireJson == null ? null : stringList(listField(wireJson, "blocksNegotiatedCaps"));
        String action = wireJson == null ? null : stringField(wireJson, "blocksServerHelloAction");
        boolean ok = wireJson != null
                && WIRE_SCHEMA.equals(schema)
                && Boolean.TRUE.equals(completed)
                && errors != null && errors.isEmpty()
                && ("127.0.0.1".equals(host) || "::1".equals(host))
                && port != null && port.equals(initPorts.get("paperGame"))
                && "fugubot1".equals(username)
                && Long.valueOf(776L).equals(protocol)
                && Boolean.TRUE.equals(boolField(wireJson, "connected"))
                && Boolean.TRUE.equals(boolField(wireJson, "loginFinished"))
                && Boolean.TRUE.equals(boolField(wireJson, "configurationEntered"))
                && channels != null && channels.contains("fugu:hello_s2c")
                && Boolean.TRUE.equals(boolField(wireJson, "fuguCoreHelloChallengeReceived"))
                && Boolean.TRUE.equals(boolField(wireJson, "fuguCoreHelloSent"))
                && Boolean.TRUE.equals(boolField(wireJson, "configurationCompleted"))
                && Boolean.TRUE.equals(boolField(wireJson, "playEntered"))
                && Boolean.TRUE.equals(boolField(wireJson, "blocksClientHelloSent"))
                && Boolean.TRUE.equals(boolField(wireJson, "blocksServerHelloReceived"))
                && "server_hello".equals(action)
                && caps != null && caps.contains("v1_base")
                && Boolean.FALSE.equals(boolField(wireJson, "disconnectReceived"));
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("parsed", wireJson != null);
        measured.put("schema", schema == null ? "" : schema);
        measured.put("completed", Boolean.TRUE.equals(completed));
        measured.put("errorsEmpty", errors != null && errors.isEmpty());
        measured.put("hostLoopback", "127.0.0.1".equals(host) || "::1".equals(host));
        measured.put("port", port == null ? -1L : port);
        measured.put("portMatchesInitPaperGame", port != null && port.equals(initPorts.get("paperGame")));
        measured.put("username", username == null ? "" : username);
        measured.put("protocolVersion", protocol == null ? -1L : protocol);
        measured.put("configurationCompleted", Boolean.TRUE.equals(boolField(wireJson, "configurationCompleted")));
        measured.put("playEntered", Boolean.TRUE.equals(boolField(wireJson, "playEntered")));
        measured.put("blocksServerHelloAction", action == null ? "" : action);
        measured.put("blocksNegotiatedCaps", caps == null ? "missing" : String.join(",", caps));
        measured.put("disconnectReceived", boolField(wireJson, "disconnectReceived") == null
                ? "missing" : String.valueOf(boolField(wireJson, "disconnectReceived")));
        addCheck("wire-report", ok,
                ok ? "wire probe completed CONFIGURATION hello and PLAY blocks server_hello with v1_base"
                        : "wire report missing/unparseable or handshake/play/hello facts mismatch",
                measured);
    }

    // ------------------------------------------------------------------ 13. log

    private void checkPaperLog() throws IOException {
        Path logPath = runDir.resolve("logs").resolve("latest.log");
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean exists = Files.isRegularFile(logPath, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(logPath);
        if (!exists) {
            measured.put("exists", false);
            addCheck("paper-log", false, "Paper latest.log missing or not a regular non-symlink file", measured);
            return;
        }
        paperLogText = Files.readString(logPath, StandardCharsets.UTF_8);
        boolean ranksOk = true;
        StringBuilder rankCounts = new StringBuilder();
        for (int rank = 1; rank <= 7; rank++) {
            long count = countOccurrences(paperLogText, "[FuguBlocks gate] GATE_PASSED rank=" + rank);
            if (count < 1L) {
                ranksOk = false;
            }
            rankCounts.append(rank).append(":").append(count).append(";");
        }
        long enabledCount = countOccurrences(paperLogText,
                "[FuguBlocks] enabled: gates 1..7 passed=[1, 2, 3, 4, 5, 6, 7]");
        long gateFailedCount = countOccurrences(paperLogText, "GATE_FAILED");
        long haltedCount = countOccurrences(paperLogText, "startup HALTED");
        long writerFailCount = countOccurrences(paperLogText, "writer promotion failed");
        long configureAccept = countOccurrences(paperLogText, "CONFIGURE accept");
        long configureReject = countOccurrences(paperLogText, "CONFIGURE reject");
        boolean ok = ranksOk && enabledCount >= 1L
                && gateFailedCount == 0L && haltedCount == 0L && writerFailCount == 0L
                && configureAccept >= 1L && configureReject == 0L;
        measured.put("exists", true);
        measured.put("gatePassedRankCounts", rankCounts.toString());
        measured.put("enabledGatesLineCount", enabledCount);
        measured.put("gateFailedCount", gateFailedCount);
        measured.put("startupHaltedCount", haltedCount);
        measured.put("writerPromotionFailedCount", writerFailCount);
        measured.put("configureAcceptCount", configureAccept);
        measured.put("configureRejectCount", configureReject);
        addCheck("paper-log", ok,
                ok ? "Paper log shows FuguBlocks gates 1..7 passed and Core CONFIGURE accept without failures"
                        : "Paper log missing gate/enabled/CONFIGURE markers or contains a failure marker",
                measured);
    }

    private static long countOccurrences(String text, String needle) {
        long count = 0L;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += Math.max(1, needle.length());
        }
        return count;
    }

    // ------------------------------------------------------------------ 14. observations

    private void checkObservations() {
        String profile = observationsJson == null ? null : stringField(observationsJson, "profile");
        String obsRunId = observationsJson == null ? null : stringField(observationsJson, "runExecutionId");
        String obsSealed = observationsJson == null ? null : stringField(observationsJson, "sealedRestoreSetId");
        String obsWorkDir = observationsJson == null ? null : stringField(observationsJson, "workDir");
        boolean workDirMatches = false;
        if (obsWorkDir != null && !obsWorkDir.isBlank()) {
            try {
                workDirMatches = samePathCi(Path.of(obsWorkDir).toAbsolutePath().normalize(), runDir);
            } catch (RuntimeException ignored) {
                workDirMatches = false;
            }
        }
        Map<String, Object> obsPorts = observationsJson == null ? null : asObject(observationsJson.get("ports"));
        boolean portsMatch = obsPorts != null;
        if (obsPorts != null) {
            for (String key : List.of("paperGame", "worker", "gateway", "mockAi")) {
                Long want = initPorts.get(key);
                Object got = obsPorts.get(key);
                if (want == null || !(got instanceof Long) || !want.equals(got)) {
                    portsMatch = false;
                }
            }
        }
        List<Object> processes = observationsJson == null ? null : listField(observationsJson, "processes");
        boolean processesOk = processes != null && processes.size() == 4;
        StringBuilder processNames = new StringBuilder();
        if (processes != null) {
            for (Object item : processes) {
                Map<String, Object> process = asObject(item);
                if (process == null) {
                    processesOk = false;
                    continue;
                }
                String name = stringField(process, "name");
                if (name != null) {
                    if (processNames.length() > 0) {
                        processNames.append(",");
                    }
                    processNames.append(name);
                }
                if (!process.containsKey("endedAtUtc") || process.get("endedAtUtc") == null
                        || (process.get("endedAtUtc") instanceof String s && s.isBlank())) {
                    processesOk = false;
                }
            }
        }
        String stoppedAt = observationsJson == null ? null : stringField(observationsJson, "stoppedAtUtc");
        boolean listsEmpty = emptyListField(observationsJson, "nonLoopbackListeners")
                && emptyListField(observationsJson, "forbiddenPortListeners")
                && emptyListField(observationsJson, "unexpectedListeners");
        boolean ok = observationsJson != null
                && PROFILE.equals(profile)
                && runExecutionId.equals(obsRunId) && !runExecutionId.isBlank()
                && sealedRestoreSetId.equals(obsSealed) && !sealedRestoreSetId.isBlank()
                && workDirMatches && portsMatch && processesOk && isNonBlank(stoppedAt)
                && Boolean.TRUE.equals(boolField(observationsJson, "allOwnedProcessesStopped"))
                && Boolean.TRUE.equals(boolField(observationsJson, "portsFreed"))
                && Boolean.TRUE.equals(boolField(observationsJson, "paperCleanStop"))
                && Boolean.FALSE.equals(boolField(observationsJson, "resourcePackListening"))
                && Boolean.FALSE.equals(boolField(observationsJson, "unifiedResourcePackConfigEnabled"))
                && Long.valueOf(0L).equals(longField(observationsJson, "externalEgressConnections"))
                && Long.valueOf(0L).equals(longField(observationsJson, "sharedGateway8787Accesses"))
                && Long.valueOf(0L).equals(longField(observationsJson, "realAi28895Accesses"))
                && listsEmpty;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("parsed", observationsJson != null);
        measured.put("profile", profile == null ? "" : profile);
        measured.put("runExecutionIdMatches", runExecutionId.equals(obsRunId));
        measured.put("sealedRestoreSetIdMatches", sealedRestoreSetId.equals(obsSealed));
        measured.put("workDirMatchesRunDir", workDirMatches);
        measured.put("portsMatchInit", portsMatch);
        measured.put("allOwnedProcessesStopped",
                Boolean.TRUE.equals(boolField(observationsJson, "allOwnedProcessesStopped")));
        measured.put("portsFreed", Boolean.TRUE.equals(boolField(observationsJson, "portsFreed")));
        measured.put("paperCleanStop", Boolean.TRUE.equals(boolField(observationsJson, "paperCleanStop")));
        measured.put("resourcePackListening",
                boolField(observationsJson, "resourcePackListening") == null
                        ? "missing" : String.valueOf(boolField(observationsJson, "resourcePackListening")));
        measured.put("externalEgressConnections",
                longField(observationsJson, "externalEgressConnections") == null
                        ? -1L : longField(observationsJson, "externalEgressConnections"));
        measured.put("listenerListsEmpty", listsEmpty);
        measured.put("processNames", processNames.toString());
        measured.put("processesOk", processesOk);
        measured.put("stoppedAtUtcPresent", isNonBlank(stoppedAt));
        addCheck("observations", ok,
                ok ? "runtime observations bind this run with all processes stopped, ports freed, zero egress"
                        : "runtime observations missing or stop/isolation/port/process facts mismatch",
                measured);
    }

    private static boolean emptyListField(Map<String, Object> object, String field) {
        if (object == null) {
            return false;
        }
        List<Object> list = listField(object, field);
        return list != null && list.isEmpty();
    }

    // ------------------------------------------------------------------ 15. core config

    private void checkCoreConfig() throws IOException {
        Path coreConfig = runDir.resolve("plugins").resolve("FuguCore").resolve("config.yml");
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean regular = Files.isRegularFile(coreConfig, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(coreConfig);
        if (!regular) {
            measured.put("regularNonSymlink", false);
            addCheck("core-config", false,
                    "live FuguCore config.yml missing or not a regular non-symlink file", measured);
            return;
        }
        String text = Files.readString(coreConfig, StandardCharsets.UTF_8);
        Boolean unified = readUnifiedResourcePackEnabled(text);
        Map<String, String> top = new LinkedHashMap<>();
        Map<String, List<String>> lists = new LinkedHashMap<>();
        parseCoreTopLevel(text, top, lists);
        String deployment = top.get("deployment-id");
        String epoch = top.get("control-epoch");
        String companion = top.get("companion-required");
        String modVersion = top.get("required-mod-version");
        String contractId = top.get("client-contract-id");
        List<String> features = lists.getOrDefault("required-features", List.of());
        if (features.isEmpty() && top.get("required-features") != null) {
            features = List.of(top.get("required-features").split(",", -1));
        }
        String vaultExclusive = top.get("vault-exclusive");
        boolean ok = Boolean.FALSE.equals(unified)
                && "true".equalsIgnoreCase(Objects.requireNonNullElse(companion, ""))
                && DEPLOYMENT_ID.equals(deployment)
                && "1".equals(epoch)
                && "0.1.0".equals(modVersion)
                && "cc-s0-s3-v1".equals(contractId)
                && features.contains("hud");
        measured.put("regularNonSymlink", true);
        measured.put("unifiedResourcePackEnabled", unified == null ? "missing" : unified.toString());
        measured.put("deploymentIdOk", DEPLOYMENT_ID.equals(deployment));
        measured.put("controlEpoch", epoch == null ? "" : epoch);
        measured.put("companionRequired", companion == null ? "" : companion);
        measured.put("requiredModVersion", modVersion == null ? "" : modVersion);
        measured.put("clientContractId", contractId == null ? "" : contractId);
        measured.put("requiredFeatures", String.join(",", features));
        measured.put("vaultExclusiveRecorded", vaultExclusive == null ? "missing" : vaultExclusive);
        addCheck("core-config", ok,
                ok ? "FuguCore config pins unified pack off and companion-required with matching contract facts"
                        : "FuguCore config unified/companion/deployment/contract facts mismatch",
                measured);
    }

    private static void parseCoreTopLevel(String text, Map<String, String> top, Map<String, List<String>> lists) {
        boolean collectingFeatures = false;
        for (String raw : text.split("\\R", -1)) {
            String stripped = raw.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            int indent = raw.length() - raw.stripLeading().length();
            if (collectingFeatures && indent > 0
                    && (stripped.startsWith("- ") || stripped.equals("-"))) {
                lists.computeIfAbsent("required-features", k -> new ArrayList<>())
                        .add(lenientScalar(stripped.substring(1).strip()));
                continue;
            }
            if (indent != 0) {
                continue;
            }
            collectingFeatures = false;
            int colon = raw.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = raw.substring(0, colon).strip();
            if (!key.matches("[A-Za-z0-9-]+")) {
                continue;
            }
            String value = stripInlineComment(raw.substring(colon + 1).strip()).strip();
            if (value.isEmpty()) {
                if (key.equals("required-features")) {
                    collectingFeatures = true;
                    lists.putIfAbsent(key, new ArrayList<>());
                }
                continue;
            }
            top.putIfAbsent(key, lenientScalar(value));
        }
    }

    private static Boolean readUnifiedResourcePackEnabled(String text) {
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

    // ------------------------------------------------------------------ 16. credentials

    private void checkCredentials() {
        boolean shapedFound = false;
        boolean secretFound = false;
        int scanned = 0;
        for (Map<String, Object> json : List.of(
                baseJson, initJson, p1Json, supervisorJson, probeJson, wireJson, observationsJson)) {
            if (json == null) {
                continue;
            }
            scanned++;
            if (credentialShapedInObject(json)) {
                shapedFound = true;
            }
            if (containsAnySecretInObject(json)) {
                secretFound = true;
            }
        }
        // The Paper log is input evidence, not verifier output: only live
        // secret values (never generic shape words in legit log lines) fail.
        if (!paperLogText.isEmpty() && containsAnySecretInText(paperLogText)) {
            secretFound = true;
        }
        boolean ok = !shapedFound && !secretFound;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("scannedJsonObjects", (long) scanned);
        measured.put("credentialShapedFound", shapedFound);
        measured.put("configSecretValueFoundInScannedTexts", secretFound);
        measured.put("configSecretValuesHeldForRedaction", (long) secretValues.size());
        addCheck("credentials-no-leak", ok,
                ok ? "no credential-shaped material or live config secret values in scanned inputs"
                        : "credential-shaped material or a live config secret value found in scanned inputs",
                measured);
    }

    private boolean credentialShapedInObject(Object node) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (credentialShaped(String.valueOf(entry.getKey()), true)) {
                    return true;
                }
                if (credentialShapedInObject(entry.getValue())) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof List<?> list) {
            for (Object item : list) {
                if (credentialShapedInObject(item)) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof String value) {
            return credentialShaped(value, false);
        }
        return false;
    }

    private boolean containsAnySecretInObject(Object node) {
        if (secretValues.isEmpty()) {
            return false;
        }
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (containsAnySecretInObject(entry.getValue())) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof List<?> list) {
            for (Object item : list) {
                if (containsAnySecretInObject(item)) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof String value) {
            for (String secret : secretValues) {
                if (!secret.isBlank() && value.contains(secret)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean leakInText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        if (credentialShaped(text, false)) {
            return true;
        }
        return containsAnySecretInText(text);
    }

    private boolean containsAnySecretInText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (String secret : secretValues) {
            if (!secret.isBlank() && text.contains(secret)) {
                return true;
            }
        }
        return false;
    }

    private String redactLeaks(String text) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        String out = text;
        for (String secret : secretValues) {
            if (!secret.isBlank()) {
                out = out.replace(secret, "[redacted]");
            }
        }
        // Preserve the full report text (valid JSON, no whitespace collapse,
        // no truncation): only the credential shapes themselves are replaced
        // with bracket tokens, which cannot break JSON syntax.
        out = CREDENTIAL_SHAPE_PATTERN.matcher(out)
                .replaceAll(Matcher.quoteReplacement("[redacted-shape]"));
        out = SK_TOKEN_PATTERN.matcher(out)
                .replaceAll(Matcher.quoteReplacement("[redacted-shape]"));
        return out;
    }

    private static boolean credentialShaped(String text, boolean isKey) {
        String t = text.toLowerCase(Locale.ROOT);
        if (t.contains("bearer ") || t.contains("authorization") || t.contains("api-key")
                || t.contains("api_key") || t.contains("webhook")) {
            return true;
        }
        if (SK_TOKEN_PATTERN.matcher(text).find()) {
            return true;
        }
        return isKey && (t.equals("secret") || t.equals("password"));
    }

    // ------------------------------------------------------------------ 17. sealing

    private boolean sealAll() {
        if (Files.exists(sealedDirField, LinkOption.NOFOLLOW_LINKS)) {
            addCheck("sealed-image", false,
                    "sealed image root already exists; refusing to modify it", Map.of());
            deleteQuietly(outCandidate);
            deleteQuietly(outEvidence);
            return false;
        }
        SealedPlan plan;
        try {
            plan = prepareSealedPlan();
        } catch (Throwable ex) {
            addCheck("sealed-image", false,
                    "sealed image preparation failed: " + sanitize(ex.getMessage()), Map.of());
            deleteQuietly(outCandidate);
            deleteQuietly(outEvidence);
            return false;
        }
        Map<String, Object> candidate = sealedManifestObject(plan);
        String candidateText = toJson(candidate);
        if (leakInText(candidateText)) {
            addCheck("sealed-image", false,
                    "sealed manifest candidate would contain credential-shaped material", Map.of());
            deleteQuietly(outCandidate);
            deleteQuietly(outEvidence);
            return false;
        }
        try {
            Files.createDirectories(sealedDirField);
            createdSealedDir = true;
            for (String dir : plan.directories()) {
                Files.createDirectories(sealedDirField.resolve(dir));
            }
            for (SealedFile file : plan.files()) {
                Path dest = sealedDirField.resolve(file.rel());
                if (dest.getParent() != null) {
                    Files.createDirectories(dest.getParent());
                }
                Files.copy(file.src(), dest);
                if (Files.size(dest) != file.size() || !sha256Hex(dest).equals(file.sha256())) {
                    throw new IllegalStateException("sealed copy hash mismatch for " + file.rel());
                }
            }
        } catch (Throwable ex) {
            addCheck("sealed-image", false,
                    "sealed image copy failed: " + sanitize(ex.getMessage()), Map.of());
            deleteCreatedSealedDir();
            deleteQuietly(outCandidate);
            deleteQuietly(outEvidence);
            return false;
        }
        Map<String, Object> sealedMeasured = new LinkedHashMap<>();
        sealedMeasured.put("fileCount", (long) plan.files().size());
        sealedMeasured.put("directoryCount", (long) plan.directories().size());
        sealedMeasured.put("sealedImageRoot", sealedDirField.toString());
        addCheck("sealed-image", true,
                "sealed baseline-A image copied with per-file hash verification", sealedMeasured);

        String evidenceText = toJson(evidenceObject(plan));
        if (leakInText(evidenceText)) {
            addCheck("credentials-no-leak-output", false,
                    "run evidence would contain credential-shaped material; outputs withheld", Map.of());
            deleteCreatedSealedDir();
            deleteQuietly(outCandidate);
            deleteQuietly(outEvidence);
            return false;
        }
        try {
            writeTextAtomic(outCandidate, candidateText);
            writeTextAtomic(outEvidence, evidenceText);
        } catch (Throwable ex) {
            addCheck("sealed-image-write", false,
                    "evidence/candidate write failed: " + sanitize(ex.getMessage()), Map.of());
            deleteCreatedSealedDir();
            deleteQuietly(outCandidate);
            deleteQuietly(outEvidence);
            return false;
        }
        return true;
    }

    private SealedPlan prepareSealedPlan() throws IOException {
        Map<String, SealedFile> files = new TreeMap<>();
        Set<String> directories = new TreeSet<>();
        collectTree(runDir, files, directories, "blocks-db");
        collectTree(runDir, files, directories, "external-anchor");
        collectTree(runDir, files, directories, "world");
        collectTree(runDir, files, directories, "blocks-root");
        addSingleFile(runDir, files, directories, "plugins/FuguCore/fugu-core.db");
        addSingleFile(runDir, files, directories, "plugins/FuguCore/config.yml");
        addSingleFile(runDir, files, directories, "plugins/FuguBlocks/config.yml");
        addSingleFile(runDir, files, directories, "controller/desired-state.json");
        // Pristine startup Core snapshot (before the wire-probe join): the
        // authoritative INIT_EMPTY layer A/B proof. Must exist; sealing
        // fails closed when it is missing (addSingleFile throws).
        addSingleFile(runDir, files, directories, "inspection/fugu-core-inspection.db");
        for (String sidecarRel : List.of(
                "plugins/FuguCore/fugu-core.db-wal", "plugins/FuguCore/fugu-core.db-shm")) {
            Path src = runDir.resolve(sidecarRel);
            if (Files.exists(src, LinkOption.NOFOLLOW_LINKS)) {
                addSingleFile(runDir, files, directories, sidecarRel);
            }
        }
        return new SealedPlan(new ArrayList<>(files.values()), new ArrayList<>(directories));
    }

    private void collectTree(Path runDirPath, Map<String, SealedFile> files,
            Set<String> directories, String relRoot) throws IOException {
        Path root = runDirPath.resolve(relRoot);
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("sealed source directory missing: " + relRoot);
        }
        directories.add(relRoot);
        try (var stream = Files.walk(root)) {
            for (Path p : stream.toList()) {
                if (p.equals(root)) {
                    continue;
                }
                if (Files.isSymbolicLink(p)) {
                    throw new IllegalStateException("symlink in sealed source tree: " + relRoot);
                }
                String rel = relSlash(p);
                if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                    directories.add(rel);
                } else if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    SealedFile entry = new SealedFile(rel, p.toAbsolutePath().normalize(),
                            Files.size(p), sha256Hex(p));
                    if (files.put(rel, entry) != null) {
                        throw new IllegalStateException("duplicate sealed file: " + rel);
                    }
                } else {
                    throw new IllegalStateException("non-regular sealed source entry: " + relRoot);
                }
            }
        }
    }

    private void addSingleFile(Path runDirPath, Map<String, SealedFile> files,
            Set<String> directories, String rel) throws IOException {
        Path src = runDirPath.resolve(rel);
        if (Files.isSymbolicLink(src) || !Files.isRegularFile(src, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("sealed source file missing: " + rel);
        }
        String slashRel = rel.replace('\\', '/');
        Path parent = Path.of(slashRel).getParent();
        while (parent != null) {
            directories.add(parent.toString().replace('\\', '/'));
            parent = parent.getParent();
        }
        SealedFile entry = new SealedFile(slashRel, src.toAbsolutePath().normalize(),
                Files.size(src), sha256Hex(src));
        if (files.put(slashRel, entry) != null) {
            throw new IllegalStateException("duplicate sealed file: " + slashRel);
        }
    }

    private Map<String, Object> sealedManifestObject(SealedPlan plan) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schema", SEALED_SCHEMA);
        manifest.put("profile", PROFILE);
        manifest.put("configProfileId", configProfileId);
        manifest.put("runExecutionId", runExecutionId);
        manifest.put("sealedRestoreSetId", sealedRestoreSetId);
        manifest.put("initMode", "INIT_EMPTY");
        manifest.put("anchorSeq", 1L);
        manifest.put("boundaryPhase", "INIT_EMPTY");
        manifest.put("anchorBoundaryId", "init:" + sealedRestoreSetId);
        manifest.put("anchorWalSha256", anchorWalSha256);
        manifest.put("anchorMirrorSha256", anchorMirrorSha256);
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("path", "external-anchor/inventory-snapshots/anchor-1.json");
        snapshot.put("sha256", snapshotSha256);
        snapshot.put("recordCount", 0L);
        snapshot.put("restoreSetId", sealedRestoreSetId);
        snapshot.put("restoreGen", 0L);
        manifest.put("inventorySnapshot", snapshot);
        Map<String, Object> checkpointDigests = new LinkedHashMap<>();
        if (blocksCheckpoint != null) {
            checkpointDigests.put("CORE", blocksCheckpoint.coreIndependentDigest());
            checkpointDigests.put("WORLD", blocksCheckpoint.worldIndependentDigest());
            checkpointDigests.put("PLAYERS", blocksCheckpoint.playersIndependentDigest());
            checkpointDigests.put("GATEWAY", blocksCheckpoint.gatewayIndependentDigest());
        } else {
            checkpointDigests.putAll(digestsObject(emptyDigests));
        }
        manifest.put("anchorCheckpointDigests", checkpointDigests);
        manifest.put("blocksDbSha256", blocksDbSha256);
        manifest.put("coreDbSha256", coreDbSha256);
        manifest.put("coreInspectionCopySha256", coreCopySha256);
        manifest.put("areaDigests", digestsObject(areaDigests));
        manifest.put("sealedImageRoot", sealedDirField.toString());
        List<Object> fileEntries = new ArrayList<>();
        for (SealedFile file : plan.files()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("path", file.rel());
            entry.put("size", file.size());
            entry.put("sha256", file.sha256());
            fileEntries.add(entry);
        }
        manifest.put("files", fileEntries);
        manifest.put("directories", new ArrayList<>(plan.directories()));
        manifest.put("createdAtUtc", Instant.now().toString());
        return manifest;
    }

    private Map<String, Object> evidenceObject(SealedPlan plan) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("runExecutionId", runExecutionId);
        evidence.put("profile", PROFILE);
        evidence.put("originalWrites", 0L);
        evidence.put("coreControlContractUpdatesOnCopy", 0L);
        evidence.put("coreStartupInitialEmptyVerifiedOnInspectionCopy",
                coreStartupInitialEmptyVerifiedByCopy);
        evidence.put("coreStartupInitialEmptyVerifiedByCopy",
                coreStartupInitialEmptyVerifiedByCopy);
        evidence.put("corePostRunBusinessCounts", new LinkedHashMap<>(corePostRunBusinessCounts));
        evidence.put("coreOperationCount", coreOperationCount);
        evidence.put("corePostingCount", corePostingCount);
        evidence.put("allOwnedProcessesStopped", true);
        evidence.put("resourcePackListening", false);
        evidence.put("externalEgressConnections", 0L);
        evidence.put("sharedGateway8787Accesses", 0L);
        evidence.put("realAi28895Accesses", 0L);
        evidence.put("layer1ConfigProfileId", configProfileId);
        evidence.put("unifiedResourcePackConfigEnabled", false);
        evidence.put("sealedRestoreSetId", sealedRestoreSetId);
        evidence.put("probes", checksAsObjects());
        evidence.put("areaDigests", digestsObject(areaDigests));
        evidence.put("evidenceFiles", evidenceFiles());
        evidence.put("coreDbSha256", coreDbSha256);
        evidence.put("coreInspectionCopySha256", coreCopySha256);
        evidence.put("blocksDbSha256", blocksDbSha256);
        evidence.put("anchorWalSha256", anchorWalSha256);
        evidence.put("anchorMirrorSha256", anchorMirrorSha256);
        evidence.put("snapshotSha256", snapshotSha256);
        evidence.put("sealedImageFileCount", (long) plan.files().size());
        return evidence;
    }

    private List<Object> evidenceFiles() {
        Map<String, String> byRel = new TreeMap<>();
        List<Path> candidates = new ArrayList<>();
        candidates.add(baseManifestPath);
        candidates.add(initManifestPath);
        candidates.add(p1ProofPath);
        candidates.add(probeReportPath);
        candidates.add(wireReportPath);
        candidates.add(observationsPath);
        candidates.add(runDir.resolve("supervisor-report.json"));
        candidates.add(runDir.resolve("controller").resolve("desired-state.json"));
        candidates.add(runDir.resolve("plugins").resolve("FuguCore").resolve("config.yml"));
        candidates.add(runDir.resolve("plugins").resolve("FuguBlocks").resolve("config.yml"));
        candidates.add(runDir.resolve("plugins").resolve("FuguCore").resolve("fugu-core.db"));
        candidates.add(runDir.resolve("blocks-db").resolve("blocks.db"));
        candidates.add(runDir.resolve("external-anchor").resolve(ExternalWalStore.WAL_FILE_NAME));
        candidates.add(runDir.resolve("external-anchor").resolve(ExternalWalStore.MIRROR_FILE_NAME));
        candidates.add(runDir.resolve("external-anchor").resolve(ExternalWalStore.SNAPSHOT_DIR_NAME)
                .resolve("anchor-1.json"));
        candidates.add(configPathOrDefault("core-db.inspection-copy-path", "inspection/fugu-core-inspection.db"));
        candidates.add(runDir.resolve("logs").resolve("latest.log"));
        candidates.addAll(datFilesFound);
        candidates.addAll(mcaFilesFound);
        Set<String> seen = new HashSet<>();
        for (Path candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            Path normalized = candidate.toAbsolutePath().normalize();
            if (!seen.add(normalized.toString().toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (!Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(normalized)) {
                continue;
            }
            if (samePathCi(normalized, outEvidence) || samePathCi(normalized, outCandidate)
                    || samePathCi(normalized, outReport)) {
                continue;
            }
            String rel = ciRelativize(runDir, normalized);
            if (rel == null) {
                continue;
            }
            try {
                byRel.put(rel, sha256Hex(normalized));
            } catch (IOException ignored) {
                // A vanished evidence file is simply absent from the list.
            }
        }
        List<Object> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : byRel.entrySet()) {
            Map<String, Object> file = new LinkedHashMap<>();
            file.put("path", entry.getKey());
            file.put("sha256", entry.getValue());
            out.add(file);
        }
        return out;
    }

    // ------------------------------------------------------------------ report

    private Map<String, Object> reportObject(boolean allPassed) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", REPORT_SCHEMA);
        report.put("profile", PROFILE);
        report.put("runExecutionId", runExecutionId);
        report.put("sealedRestoreSetId", sealedRestoreSetId);
        report.put("configProfileId", configProfileId);
        report.put("passed", allPassed);
        report.put("allPassed", allPassed);
        report.put("checkCount", (long) checks.size());
        report.put("failedCount", checks.stream().filter(c -> !c.passed()).count());
        report.put("areaDigests", digestsObject(areaDigests));
        report.put("checks", checksAsObjects());
        return report;
    }

    private Map<String, Object> digestsObject(Map<IndependentEvidenceArea, String> digests) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (IndependentEvidenceArea area : AREA_ORDER) {
            String value = digests == null ? null : digests.get(area);
            out.put(area.name(), value == null ? "" : value);
        }
        return out;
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

    private void addCheck(String name, boolean passed, String detail, Map<String, Object> measured) {
        Map<String, Object> cleanMeasured = new LinkedHashMap<>();
        if (measured != null) {
            for (Map.Entry<String, Object> entry : measured.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof String s) {
                    cleanMeasured.put(entry.getKey(), sanitize(s));
                } else if (value instanceof Boolean || value instanceof Long) {
                    cleanMeasured.put(entry.getKey(), value);
                } else if (value instanceof Integer i) {
                    cleanMeasured.put(entry.getKey(), i.longValue());
                } else if (value == null) {
                    cleanMeasured.put(entry.getKey(), "");
                } else {
                    cleanMeasured.put(entry.getKey(), sanitize(String.valueOf(value)));
                }
            }
        }
        checks.add(new Check(name, passed, sanitize(detail), cleanMeasured));
    }

    // ------------------------------------------------------------------ helpers

    private String sanitize(String text) {
        if (text == null) {
            return "";
        }
        String cleaned = text;
        for (String secret : secretValues) {
            if (secret != null && !secret.isBlank()) {
                cleaned = cleaned.replace(secret, "[redacted]");
            }
        }
        return sanitizeStatic(cleaned);
    }

    private static String sanitizeStatic(String text) {
        if (text == null) {
            return "";
        }
        String cleaned = text;
        String lower = cleaned.toLowerCase(Locale.ROOT);
        for (String bad : List.of("bearer ", "authorization", "api-key", "api_key", "webhook")) {
            int idx = lower.indexOf(bad);
            while (idx >= 0) {
                cleaned = cleaned.substring(0, idx) + "[redacted-shape]"
                        + cleaned.substring(idx + bad.length());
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

    private static String sanitizeToken(String text) {
        return text == null || text.isBlank() ? "unknown" : text.replaceAll("[^A-Za-z0-9_.-]", "-");
    }

    private static boolean isNonBlank(String text) {
        return text != null && !text.isBlank();
    }

    private static boolean samePathCi(Path left, Path right) {
        if (left == null || right == null) {
            return false;
        }
        return left.toAbsolutePath().normalize().toString()
                .equalsIgnoreCase(right.toAbsolutePath().normalize().toString());
    }

    private static boolean isInsideCi(Path dir, Path child) {
        String dirText = dir.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
        String childText = child.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
        return childText.equals(dirText) || childText.startsWith(dirText + "\\")
                || childText.startsWith(dirText + "/");
    }

    private String relSlash(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        Path rel = runDir.relativize(normalized);
        return rel.toString().replace('\\', '/');
    }

    private String relSlashOrName(Path path) {
        String rel = ciRelativize(runDir, path);
        if (rel != null) {
            return rel;
        }
        Path name = path.getFileName();
        return name == null ? "outside" : name.toString();
    }

    private static String ciRelativize(Path base, Path path) {
        String baseText = base.toAbsolutePath().normalize().toString();
        String pathText = path.toAbsolutePath().normalize().toString();
        if (pathText.length() < baseText.length()
                || !pathText.substring(0, baseText.length()).equalsIgnoreCase(baseText)) {
            return null;
        }
        if (pathText.length() == baseText.length()) {
            return "";
        }
        char separator = pathText.charAt(baseText.length());
        if (separator != '\\' && separator != '/') {
            return null;
        }
        return pathText.substring(baseText.length() + 1).replace('\\', '/');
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

    private void deleteCreatedSealedDir() {
        if (!createdSealedDir || sealedDirField == null) {
            return;
        }
        Path expected = runDir.resolve("sealed-baseline-a").toAbsolutePath().normalize();
        if (!samePathCi(sealedDirField, expected)) {
            return;
        }
        try {
            if (Files.exists(sealedDirField, LinkOption.NOFOLLOW_LINKS)) {
                try (var stream = Files.walk(sealedDirField)) {
                    for (Path p : stream.sorted((a, b) -> b.compareTo(a)).toList()) {
                        Files.deleteIfExists(p);
                    }
                }
            }
        } catch (IOException ignored) {
            // Best-effort cleanup of the partial sealed image we just created.
        }
        createdSealedDir = false;
    }

    private static String queryString(Connection conn, String sql) {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        } catch (SQLException ex) {
            return null;
        }
    }

    private static long queryLong(Connection conn, String sql, long fallback) {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : fallback;
        } catch (SQLException ex) {
            return fallback;
        }
    }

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

    private static void writeTextAtomic(Path file, String content) throws IOException {
        Path parent = file.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path dir = parent == null ? Path.of(".").toAbsolutePath().normalize() : parent;
        String prefix = file.getFileName() == null ? "baseline-verifier" : file.getFileName().toString();
        Path tmp = Files.createTempFile(dir, prefix + ".", ".tmp");
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // Preserve the primary write failure.
            }
            throw ex;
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

    @SuppressWarnings("unchecked")
    private static List<Object> listField(Map<String, Object> object, String field) {
        if (object == null) {
            return null;
        }
        Object value = object.get(field);
        return value instanceof List<?> list ? (List<Object>) list : null;
    }

    private static List<String> stringList(List<Object> list) {
        if (list == null) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof String s)) {
                return null;
            }
            out.add(s);
        }
        return out;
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
     * Minimal strict JSON parser copied from the P1 verifier pattern:
     * duplicate keys rejected, depth capped, trailing content rejected by
     * the caller, integral numbers become Long.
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
                case '\b' -> '\b';
                case '\f' -> '\f';
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 't' -> '\t';
                case '/' -> '/';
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
                if (!atEnd() && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E')) {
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
