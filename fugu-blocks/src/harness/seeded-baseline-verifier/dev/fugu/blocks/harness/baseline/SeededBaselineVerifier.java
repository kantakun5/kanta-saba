package dev.fugu.blocks.harness.baseline;

import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.GatewayDiskFileProbe;
import dev.fugu.blocks.anchor.StartupClassifier;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksSchemaDdl;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.GatewayDiskProbeEvidence;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.model.StartupClassificationReport;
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
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lane V independent verifier for B-233b seeded baselines B1/B2/B3
 * (plan B-233b-B1-B3-SEEDED-BASELINES-RUN section 2.4).
 *
 * <p>Runs after all owned processes have stopped (B3: after the residual
 * seeder exited; no Paper was launched), against one isolated work
 * directory cloned from a sealed source image. Every measurement is
 * recomputed from primary sources with the production read-only
 * verifiers; claimed facts in reports are cross-checked, never trusted.
 * The sealed image copy, candidate manifest and run evidence are written
 * only when every check passes. No credential-shaped material and no
 * live config secret value is ever emitted to report, evidence,
 * manifest or console. JSON parsing is the strict parser (duplicate
 * keys and trailing data rejected).
 */
public final class SeededBaselineVerifier {

    private static final String REPORT_SCHEMA = "b233b-seeded-baseline-verification-report/v1";
    private static final String BASE_SCHEMA = "b233b-layer1-base-manifest/v1";
    private static final String INIT_SCHEMA = "b233b-layer2-run-init-manifest/v1";
    private static final String P1_PROOF_SCHEMA = "b233b-p1-preflight-proof/v1";
    private static final String PROBE_SCHEMA = "b233b-baseline-probe/v1";
    private static final String WIRE_SCHEMA = "b233b-baseline-wire-probe/v1";
    private static final String SEED_SCHEMA = "b233b-b3-residual-seed/v1";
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
    private static final String FUGUBOT1_UUID = UUID.nameUUIDFromBytes(
            "OfflinePlayer:fugubot1".getBytes(StandardCharsets.UTF_8)).toString();
    private static final String B2_DRAFT_ID = "draft-b2-seed-create-1";
    private static final String B3_BOUNDARY_ID = "phys-place:b3-residual-1";
    private static final String B3_INTENT_ID = "intent-b3-residual-1";
    private static final String B3_FENCE_ID = "fence-b3-residual-1";

    private record Check(String name, boolean passed, String detail, Map<String, Object> measured) {}

    private record SealedFile(String rel, Path src, long size, String sha256) {}

    private record SealedPlan(List<SealedFile> files, List<String> directories) {}

    private record SourceFile(String rel, long size, String sha256) {}

    private final String profile;
    private final boolean isB1;
    private final boolean isB2;
    private final boolean isB3;
    private final Path runDir;
    private final Path sourceImageDir;
    private final Path sourceManifestPath;
    private final Path baseManifestPath;
    private final Path initManifestPath;
    private final Path p1ProofPath;
    private final Path supervisorReportPath;
    private final Path probeReportPath;
    private final boolean probeArgSupplied;
    private final Path wireReportPath;
    private final boolean wireArgSupplied;
    private final Path seedReportPath;
    private final boolean seedArgSupplied;
    private final Path outEvidence;
    private final Path outCandidate;
    private final Path outReport;
    private final Path sealedDirField;
    private final boolean outputEscaped;

    private final List<Check> checks = new ArrayList<>();
    private final List<String> secretValues = new ArrayList<>();

    private Map<String, Object> sourceJson;
    private Map<String, Object> baseJson;
    private Map<String, Object> initJson;
    private Map<String, Object> p1Json;
    private Map<String, Object> supervisorJson;
    private Map<String, Object> probeJson;
    private Map<String, Object> wireJson;
    private Map<String, Object> seedJson;
    private Map<String, Object> observationsJson;
    private Path observationsPath;

    private String configProfileId = "";
    private String runExecutionId = "";
    private String sealedRestoreSetId = "";
    private String sourceSealedId = "";
    private String sourceRunExecutionId = "";
    private String sourceWorldUuid = "";
    private String sourceWorldKey = "";
    private String sourceManifestSha256 = "";
    private String sourceImageDigest = "";
    private final List<SourceFile> sourceFiles = new ArrayList<>();
    private final Map<String, Long> initPorts = new LinkedHashMap<>();

    private final Map<String, String> blocksFlat = new LinkedHashMap<>();
    private final Map<String, List<String>> blocksLists = new LinkedHashMap<>();
    private String coreCopySetId = "";
    private String coreCopyGenerationProof = "";
    private String blocksCopySetId = "";
    private String blocksCopyGenerationProof = "";

    private boolean coreDbOk;
    private Map<String, Long> corePostRunBusinessCounts = Map.of();
    private long coreOperationCount = -1L;
    private long corePostingCount = -1L;
    private String coreDbSha256 = "";
    private long coreDbSize = -1L;
    private String coreCopySha256 = "";
    private long coreCopySize = -1L;
    private boolean coreCopyExists;

    private final List<CanonicalStateDigest.AnchorCheckpoint> checkpoints = new ArrayList<>();
    private CanonicalStateDigest.AnchorCheckpoint finalCheckpoint;
    private String blocksDbSha256 = "";
    private long blocksDbSize = -1L;
    private String blocksCopySha256 = "";
    private long blocksCopySize = -1L;
    private boolean blocksCopyExists;
    private final Map<IndependentEvidenceArea, String> emptyDigests =
            ExternalWalStore.computeDigests(List.of());
    private final Map<IndependentEvidenceArea, String> areaDigests =
            new EnumMap<>(IndependentEvidenceArea.class);

    private String anchorWalSha256 = "";
    private String anchorMirrorSha256 = "";
    private final List<Map<String, Object>> inventorySnapshots = new ArrayList<>();
    private final Map<Long, ExternalWalStore.InventorySnapshot> snapshotsBySeq = new TreeMap<>();
    private final List<ExternalWalStore.WalEntry> walEntries = new ArrayList<>();
    private List<ExternalWalStore.InventoryRecord> finalReconstructedRecords = List.of();
    private long finalAnchorSeq = -1L;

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

    private String b2DraftId = "";
    private String b2DraftStatus = "";
    private String b2CurrentSha = "";
    private long b2UniqueShaCount = -1L;
    private final List<String> b2AssetShas = new ArrayList<>();
    private final Map<String, Long> b2AssetBytes = new LinkedHashMap<>();
    private String b2QuoteId = "";
    private long b2InventorySnapshotSeq = -1L;
    private boolean b2FinalIssuing;

    private String step3HaltCode = "";

    private String verifiedWorldUuid = "";
    private String verifiedWorldKey = "";

    private boolean createdSealedDir;

    private SeededBaselineVerifier(
            String profile, Path runDir, Path sourceImageDir, Path sourceManifestPath,
            Path baseManifestPath, Path initManifestPath, Path p1ProofPath,
            Path supervisorReportPath, Path probeReportPath, boolean probeArgSupplied,
            Path wireReportPath, boolean wireArgSupplied,
            Path seedReportPath, boolean seedArgSupplied,
            Path outEvidence, Path outCandidate, Path outReport, Path sealedDirField,
            boolean outputEscaped) {
        this.profile = profile;
        this.isB1 = "BASELINE-EXISTING-ANCHOR".equals(profile);
        this.isB2 = "SEEDED-STORED-DRAFT-SNAPSHOT".equals(profile);
        this.isB3 = "SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT".equals(profile);
        this.runDir = runDir;
        this.sourceImageDir = sourceImageDir;
        this.sourceManifestPath = sourceManifestPath;
        this.baseManifestPath = baseManifestPath;
        this.initManifestPath = initManifestPath;
        this.p1ProofPath = p1ProofPath;
        this.supervisorReportPath = supervisorReportPath;
        this.probeReportPath = probeReportPath;
        this.probeArgSupplied = probeArgSupplied;
        this.wireReportPath = wireReportPath;
        this.wireArgSupplied = wireArgSupplied;
        this.seedReportPath = seedReportPath;
        this.seedArgSupplied = seedArgSupplied;
        this.outEvidence = outEvidence;
        this.outCandidate = outCandidate;
        this.outReport = outReport;
        this.sealedDirField = sealedDirField;
        this.outputEscaped = outputEscaped;
        areaDigests.putAll(emptyDigests);
    }

    public static void main(String[] args) {
        int exit;
        try {
            exit = run(args);
        } catch (UsageException ex) {
            System.err.println("SeededBaselineVerifier usage error: " + sanitizeStatic(ex.getMessage()));
            exit = 2;
        } catch (Throwable ex) {
            System.err.println("SeededBaselineVerifier fatal: " + sanitizeStatic(ex.toString()));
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
        String profile = opts.get("--profile");
        String runDirArg = opts.get("--run-dir");
        if (profile == null || profile.isBlank()) {
            tryWriteUsageReport(args, "--profile is required");
            throw new UsageException("--profile is required");
        }
        if (!Set.of("BASELINE-EXISTING-ANCHOR", "SEEDED-STORED-DRAFT-SNAPSHOT",
                "SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT").contains(profile)) {
            tryWriteUsageReport(args, "unknown profile: " + profile);
            throw new UsageException("unknown profile: " + profile);
        }
        if (runDirArg == null || runDirArg.isBlank()) {
            tryWriteUsageReport(args, "--run-dir is required");
            throw new UsageException("--run-dir is required");
        }
        Path runDir = Path.of(runDirArg).toAbsolutePath().normalize();
        boolean b3 = "SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT".equals(profile);
        String bNum = profile.startsWith("BASELINE-") ? "b1" : (profile.startsWith("SEEDED-STORED") ? "b2" : "b3");
        boolean[] escaped = {false};
        Path outReport = resolveOut(runDir, opts.get("--out-report"),
                "seeded-baseline-verification-report.json", escaped);
        Path outEvidence = resolveOut(runDir, opts.get("--out-evidence"), "run-evidence.json", escaped);
        Path outCandidate = resolveOut(runDir, opts.get("--out-sealed-candidate"),
                "seeded-baseline-" + bNum + "-manifest.candidate.json", escaped);
        Path sealedDir = resolveOut(runDir, opts.get("--sealed-image-dir"),
                "seeded-baseline-" + bNum, escaped);
        Path sourceImageDir = resolveInput(runDir, opts.get("--source-image-dir"), null);
        Path sourceManifest = resolveInput(runDir, opts.get("--source-manifest"), null);
        Path supervisorPath = resolveInput(runDir, opts.get("--supervisor-report"),
                "supervisor-report.json");
        Path basePath = resolveInput(runDir, opts.get("--base-manifest"), "base-manifest.json");
        Path initPath = resolveInput(runDir, opts.get("--init-manifest"), "run-init-manifest.json");
        Path p1Path = resolveInput(runDir, opts.get("--p1-proof"), "p1-preflight-proof.json");
        Path probePath = resolveInput(runDir, opts.get("--probe-report"),
                "probe/baseline-probe-report.json");
        Path wirePath = resolveInput(runDir, opts.get("--wire-report"),
                "seeded-wire-observations.json");
        Path seedPath = resolveInput(runDir, opts.get("--seed-report"),
                "b3-residual-seed-observations.json");
        SeededBaselineVerifier verifier = new SeededBaselineVerifier(
                profile, runDir, sourceImageDir, sourceManifest, basePath, initPath, p1Path,
                supervisorPath, probePath, opts.containsKey("--probe-report"),
                wirePath, opts.containsKey("--wire-report"),
                seedPath, opts.containsKey("--seed-report"),
                outEvidence, outCandidate, outReport, sealedDir, escaped[0]);
        return verifier.execute();
    }

    private static Map<String, String> parseArgs(String[] args) {
        Set<String> known = Set.of(
                "--profile", "--run-dir", "--source-image-dir", "--source-manifest",
                "--base-manifest", "--init-manifest", "--p1-proof", "--supervisor-report",
                "--out-report", "--out-evidence", "--out-sealed-candidate", "--sealed-image-dir",
                "--probe-report", "--wire-report", "--seed-report");
        Map<String, String> opts = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--help") || arg.equals("-h")) {
                System.out.println("usage: SeededBaselineVerifier --profile <BASELINE-EXISTING-ANCHOR|"
                        + "SEEDED-STORED-DRAFT-SNAPSHOT|SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT>"
                        + " --run-dir <WorkDir> --source-image-dir <dir> --source-manifest <json>"
                        + " [--probe-report <json>] [--wire-report <json>] [--seed-report <json>]"
                        + " [--out-report <json>] [--out-evidence <json>]"
                        + " [--out-sealed-candidate <json>] [--sealed-image-dir <dir>]");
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
            String profileArg = "";
            for (int i = 0; i + 1 < args.length; i++) {
                if (args[i].equals("--run-dir")) {
                    runDirArg = args[i + 1];
                } else if (args[i].equals("--out-report")) {
                    outReportArg = args[i + 1];
                } else if (args[i].equals("--profile")) {
                    profileArg = args[i + 1];
                }
            }
            if (runDirArg == null || runDirArg.isBlank()) {
                return;
            }
            Path runDir = Path.of(runDirArg).toAbsolutePath().normalize();
            boolean[] escaped = {false};
            Path outReport = resolveOut(runDir, outReportArg,
                    "seeded-baseline-verification-report.json", escaped);
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("name", "usage");
            check.put("passed", false);
            check.put("detail", sanitizeStatic(message));
            check.put("measured", new LinkedHashMap<>());
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", REPORT_SCHEMA);
            report.put("profile", profileArg);
            report.put("runExecutionId", "");
            report.put("sealedRestoreSetId", "");
            report.put("configProfileId", "");
            report.put("passed", false);
            report.put("allPassed", false);
            report.put("checkCount", 1L);
            report.put("failedCount", 1L);
            report.put("areaDigests", new LinkedHashMap<>());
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
        if (!isInsideCi(runDir, candidate) || samePathCi(runDir, candidate)) {
            escaped[0] = true;
            String name = candidate.getFileName() == null ? defaultName : candidate.getFileName().toString();
            return runDir.resolve(name).normalize();
        }
        return candidate;
    }

    private static Path resolveInput(Path runDir, String value, String defaultRel) {
        if (value == null) {
            return defaultRel == null ? null : runDir.resolve(defaultRel).normalize();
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
        sourceJson = sourceManifestPath == null ? null : readJsonObjectOrNull(sourceManifestPath);
        baseJson = readJsonObjectOrNull(baseManifestPath);
        initJson = readJsonObjectOrNull(initManifestPath);
        p1Json = readJsonObjectOrNull(p1ProofPath);
        supervisorJson = supervisorReportPath == null ? null : readJsonObjectOrNull(supervisorReportPath);
        probeJson = readJsonObjectOrNull(probeReportPath);
        wireJson = readJsonObjectOrNull(wireReportPath);
        seedJson = readJsonObjectOrNull(seedReportPath);
        observationsPath = runDir.resolve("runtime-observations.json");
        observationsJson = readJsonObjectOrNull(observationsPath);
        if (observationsJson == null) {
            Path alt = runDir.resolve("b3-residual-observations.json");
            Map<String, Object> altJson = readJsonObjectOrNull(alt);
            if (altJson != null) {
                observationsJson = altJson;
                observationsPath = alt;
            }
        }
        // Preliminary identity extraction (cross-checked strictly below).
        String baseConfig = baseJson == null ? null : stringField(baseJson, "configProfileId");
        String initConfig = initJson == null ? null : stringField(initJson, "configProfileId");
        String srcConfig = sourceJson == null ? null : stringField(sourceJson, "configProfileId");
        if (baseConfig != null && !baseConfig.isBlank()) {
            configProfileId = baseConfig;
        } else if (initConfig != null && !initConfig.isBlank()) {
            configProfileId = initConfig;
        } else if (srcConfig != null) {
            configProfileId = srcConfig;
        }
        String initRun = initJson == null ? null : stringField(initJson, "runExecutionId");
        if (initRun != null && !initRun.isBlank()) {
            runExecutionId = initRun;
        }
        String srcSealed = sourceJson == null ? null : stringField(sourceJson, "sealedRestoreSetId");
        String initSealed = initJson == null ? null : stringField(initJson, "sealedRestoreSetId");
        if (srcSealed != null && !srcSealed.isBlank()) {
            sourceSealedId = srcSealed;
            sealedRestoreSetId = srcSealed;
        } else if (initSealed != null && !initSealed.isBlank()) {
            sealedRestoreSetId = initSealed;
        }

        boolean sealedInsideSource = sourceImageDir != null
                && (samePathCi(sealedDirField, sourceImageDir)
                        || isInsideCi(sourceImageDir, sealedDirField));
        boolean sourceManifestInsideSealed = sourceManifestPath != null
                && isInsideCi(sealedDirField, sourceManifestPath.toAbsolutePath().normalize());
        boolean outputsOk = !outputEscaped && !sealedInsideSource && !sourceManifestInsideSealed;
        Map<String, Object> outMeasured = new LinkedHashMap<>();
        outMeasured.put("outputEscaped", outputEscaped);
        outMeasured.put("sealedInsideSource", sealedInsideSource);
        outMeasured.put("sourceManifestInsideSealed", sourceManifestInsideSealed);
        outMeasured.put("sealedImageDirPresentBeforeRun",
                sealedDirField != null && Files.exists(sealedDirField, LinkOption.NOFOLLOW_LINKS));
        addCheck("outputs-inside-workdir", outputsOk,
                outputsOk ? "all output paths resolve inside the work dir; sealed dir is outside the source image"
                        : "an output path escaped the work dir or the sealed dir overlaps the read-only source",
                outMeasured);

        runSection("source-manifest", this::checkSourceManifest);
        runSection("env", this::checkEnvironment);
        runSection("p1-proof", this::checkP1Proof);
        runSection("live-blocks-config", this::checkLiveBlocksConfig);
        runSection("supervisor-report", this::checkSupervisorReport);
        runSection("core-db", this::checkCoreDb);
        runSection("core-inspection-copy", this::checkCoreInspectionCopy);
        runSection("blocks-db", this::checkBlocksDb);
        runSection("blocks-inspection-copy", this::checkBlocksInspectionCopy);
        runSection("external-anchor", this::checkExternalAnchor);
        runSection("gateway", this::checkGateway);
        runSection("world-custom-markers", this::checkWorldMarkers);
        runSection("player-data-clean", this::checkPlayerData);
        runSection("areas-measured-digests", this::checkAreas);
        runSection("probe-report", this::checkProbeReport);
        runSection("wire-report", this::checkWireReport);
        runSection("seed-report", this::checkSeedReport);
        runSection("b3-classifier", this::checkB3Classifier);
        runSection("paper-log", this::checkPaperLog);
        runSection("observations", this::checkObservations);
        runSection("core-config", this::checkCoreConfig);
        runSection("credentials-no-leak", this::checkCredentials);
        runSection("source-image-unchanged", this::checkSourceUnchanged);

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
            // failure just added) so counts reflect the final checks.
            // Redaction replaces only the shapes themselves: the full
            // report text is preserved (no truncation, no whitespace
            // corruption).
            reportText = redactLeaks(toJson(reportObject(false)));
        }
        try {
            writeTextAtomic(outReport, reportText);
        } catch (IOException ex) {
            System.err.println("SeededBaselineVerifier report write failed: " + sanitize(ex.getMessage()));
            for (Check check : checks) {
                System.out.println((check.passed() ? "PASS " : "FAIL ") + check.name() + " :: " + check.detail());
            }
            System.out.println("SEEDED_BASELINE_VERIFIER_VERDICT FAIL");
            return 1;
        }
        for (Check check : checks) {
            System.out.println((check.passed() ? "PASS " : "FAIL ") + check.name() + " :: " + check.detail());
        }
        System.out.println(allPassed ? "SEEDED_BASELINE_VERIFIER_VERDICT PASS" : "SEEDED_BASELINE_VERIFIER_VERDICT FAIL");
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

    // ------------------------------------------------------------------ source

    private void checkSourceManifest() throws IOException {
        String expectedProfile = isB1 ? "BASELINE-INIT-EMPTY" : "BASELINE-EXISTING-ANCHOR";
        String expectedSchema = isB1 ? "b233b-sealed-baseline-a-manifest/v1"
                : "b233b-seeded-baseline-b1-manifest/v1";
        String srcProfile = sourceJson == null ? null : stringField(sourceJson, "profile");
        String srcSchema = sourceJson == null ? null : stringField(sourceJson, "schema");
        String srcInitMode = sourceJson == null ? null : stringField(sourceJson, "initMode");
        String srcSealed = sourceJson == null ? null : stringField(sourceJson, "sealedRestoreSetId");
        String srcConfig = sourceJson == null ? null : stringField(sourceJson, "configProfileId");
        String srcRunExec = sourceJson == null ? null : stringField(sourceJson, "runExecutionId");
        String srcWorldUuid = sourceJson == null ? null : stringField(sourceJson, "worldUuid");
        String srcWorldKey = sourceJson == null ? null : stringField(sourceJson, "worldKey");
        sourceRunExecutionId = srcRunExec == null ? "" : srcRunExec;
        sourceWorldUuid = srcWorldUuid == null ? "" : srcWorldUuid;
        sourceWorldKey = srcWorldKey == null ? "" : srcWorldKey;
        String initRunExec = initJson == null ? null : stringField(initJson, "runExecutionId");
        boolean schemaOk = expectedSchema.equals(srcSchema);
        // Sealed A (run06/07) may carry initMode=INIT_EMPTY or omit it; the
        // seeded B1 source must explicitly be EXISTING_HISTORY.
        boolean initModeOk = isB1
                ? (srcInitMode == null || "INIT_EMPTY".equals(srcInitMode))
                : "EXISTING_HISTORY".equals(srcInitMode);
        boolean runExecDistinctOk = isNonBlank(srcRunExec)
                && initRunExec != null && !initRunExec.equals(srcRunExec);
        boolean sourceWorldOk = isB1
                ? true
                : isNonBlank(srcWorldUuid) && isNonBlank(srcWorldKey);
        boolean manifestRegular = sourceManifestPath != null
                && Files.isRegularFile(sourceManifestPath, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(sourceManifestPath);
        if (manifestRegular) {
            sourceManifestSha256 = sha256Hex(sourceManifestPath);
        }
        boolean imageDirOk = sourceImageDir != null
                && Files.isDirectory(sourceImageDir, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(sourceImageDir);
        long fileCount = -1L;
        long verified = 0L;
        long missing = 0L;
        long sizeMismatch = 0L;
        long shaMismatch = 0L;
        long unsafePath = 0L;
        long malformed = 0L;
        sourceFiles.clear();
        Map<String, String> canon = new TreeMap<>();
        if (sourceJson != null && imageDirOk) {
            List<Object> files = listField(sourceJson, "files");
            if (files != null) {
                fileCount = files.size();
                for (Object item : files) {
                    Map<String, Object> entry = asObject(item);
                    String rel = entry == null ? null : stringField(entry, "path");
                    Long size = entry == null ? null : longField(entry, "size");
                    String sha = entry == null ? null : stringField(entry, "sha256");
                    if (rel == null || rel.isBlank() || size == null || size < 0L
                            || sha == null || !sha.matches(HEX64_PATTERN)) {
                        malformed++;
                        continue;
                    }
                    String slashRel = rel.replace('\\', '/');
                    Path resolved = sourceImageDir.resolve(slashRel).toAbsolutePath().normalize();
                    if (!isInsideCi(sourceImageDir.toAbsolutePath().normalize(), resolved)
                            || samePathCi(sourceImageDir, resolved)) {
                        unsafePath++;
                        continue;
                    }
                    sourceFiles.add(new SourceFile(slashRel, size, sha));
                    canon.put(slashRel, size + ":" + sha);
                    if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                            || Files.isSymbolicLink(resolved)) {
                        missing++;
                        continue;
                    }
                    if (Files.size(resolved) != size.longValue()) {
                        sizeMismatch++;
                        continue;
                    }
                    if (!sha256Hex(resolved).equals(sha)) {
                        shaMismatch++;
                        continue;
                    }
                    verified++;
                }
            }
        }
        String canonText = canon.entrySet().stream()
                .map(e -> e.getKey() + ":" + e.getValue())
                .reduce((a, b) -> a + "\n" + b).orElse("");
        sourceImageDigest = sha256Hex(canonText.getBytes(StandardCharsets.UTF_8));
        boolean identityOk = manifestRegular && imageDirOk && sourceJson != null
                && schemaOk && initModeOk && runExecDistinctOk && sourceWorldOk
                && expectedProfile.equals(srcProfile)
                && srcSealed != null && srcSealed.matches(SEALED_ID_PATTERN)
                && srcConfig != null && srcConfig.matches(HEX64_PATTERN)
                && srcConfig.equals(configProfileId);
        boolean filesOk = fileCount > 0L && malformed == 0L && unsafePath == 0L
                && missing == 0L && sizeMismatch == 0L && shaMismatch == 0L
                && verified == fileCount;
        boolean ok = identityOk && filesOk;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("parsed", sourceJson != null);
        measured.put("manifestRegularNonSymlink", manifestRegular);
        measured.put("schema", srcSchema == null ? "" : srcSchema);
        measured.put("expectedSchema", expectedSchema);
        measured.put("schemaOk", schemaOk);
        measured.put("initMode", srcInitMode == null ? "" : srcInitMode);
        measured.put("initModeOk", initModeOk);
        measured.put("profile", srcProfile == null ? "" : srcProfile);
        measured.put("expectedProfile", expectedProfile);
        measured.put("sourceRunExecutionId", srcRunExec == null ? "" : srcRunExec);
        measured.put("initRunExecutionId", initRunExec == null ? "" : initRunExec);
        measured.put("runExecutionIdDiffersFromSource", runExecDistinctOk);
        measured.put("sourceWorldUuidPresent", isNonBlank(srcWorldUuid));
        measured.put("sourceWorldKeyPresent", isNonBlank(srcWorldKey));
        measured.put("sourceWorldIdentityOk", sourceWorldOk);
        measured.put("sealedRestoreSetId", srcSealed == null ? "" : srcSealed);
        measured.put("sealedIdFormatOk", srcSealed != null && srcSealed.matches(SEALED_ID_PATTERN));
        measured.put("configProfileIdMatchesBase", srcConfig != null && srcConfig.equals(configProfileId));
        measured.put("imageDirPresentNonSymlink", imageDirOk);
        measured.put("manifestFileCount", fileCount);
        measured.put("verifiedFileCount", verified);
        measured.put("missingCount", missing);
        measured.put("sizeMismatchCount", sizeMismatch);
        measured.put("shaMismatchCount", shaMismatch);
        measured.put("unsafePathCount", unsafePath);
        measured.put("malformedEntryCount", malformed);
        measured.put("sourceManifestSha256", sourceManifestSha256);
        measured.put("sourceSealedImageSha256", sourceImageDigest);
        addCheck("source-manifest", ok,
                ok ? "sealed source manifest schema/profile/initMode/ids bind this run (new runExecutionId distinct); every source file size+sha256 verified read-only"
                        : "source manifest missing/unparseable, schema/profile/initMode/sealed/config/runExecutionId/world mismatch, or a source file fails size/sha verification",
                measured);
    }

    private void checkSourceUnchanged() throws IOException {
        long verified = 0L;
        long problems = 0L;
        String manifestShaNow = "";
        if (sourceManifestPath != null
                && Files.isRegularFile(sourceManifestPath, LinkOption.NOFOLLOW_LINKS)) {
            manifestShaNow = sha256Hex(sourceManifestPath);
        }
        boolean manifestSame = !sourceManifestSha256.isBlank()
                && sourceManifestSha256.equals(manifestShaNow);
        if (!manifestSame) {
            problems++;
        }
        if (sourceImageDir != null) {
            for (SourceFile file : sourceFiles) {
                Path resolved = sourceImageDir.resolve(file.rel()).toAbsolutePath().normalize();
                if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                        || Files.isSymbolicLink(resolved)
                        || Files.size(resolved) != file.size()
                        || !sha256Hex(resolved).equals(file.sha256())) {
                    problems++;
                } else {
                    verified++;
                }
            }
        } else {
            problems++;
        }
        boolean ok = problems == 0L && verified == sourceFiles.size() && !sourceFiles.isEmpty();
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("manifestShaUnchanged", manifestSame);
        measured.put("reverifiedFileCount", verified);
        measured.put("sourceFileCount", (long) sourceFiles.size());
        measured.put("problemCount", problems);
        addCheck("source-image-unchanged", ok,
                ok ? "sealed source manifest and every source file are byte-identical after verification (read-only)"
                        : "source manifest or a source file changed during verification",
                measured);
    }

    // ------------------------------------------------------------------ 1. env

    private void checkEnvironment() {
        String baseConfig = baseJson == null ? null : stringField(baseJson, "configProfileId");
        String baseSchema = baseJson == null ? null : stringField(baseJson, "schema");
        Boolean baseUnified = baseJson == null ? null : boolField(baseJson, "unifiedResourcePackEnabled");
        if (baseConfig != null && baseConfig.matches(HEX64_PATTERN)) {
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

        String initSchema = initJson == null ? null : stringField(initJson, "schema");
        String initProfile = initJson == null ? null : stringField(initJson, "profile");
        String initMode = initJson == null ? null : stringField(initJson, "initMode");
        String initRunId = initJson == null ? null : stringField(initJson, "runExecutionId");
        String initSealed = initJson == null ? null : stringField(initJson, "sealedRestoreSetId");
        String initConfig = initJson == null ? null : stringField(initJson, "configProfileId");
        if (initRunId != null && !initRunId.isBlank()) {
            runExecutionId = initRunId;
        }
        boolean faultKeyPresent = initJson != null && initJson.containsKey("injectedFault");
        boolean faultNull = faultKeyPresent && initJson.get("injectedFault") == null;
        boolean faultKindNullOrAbsent = initJson != null
                && (!initJson.containsKey("injectedFaultKind") || initJson.get("injectedFaultKind") == null);
        boolean gateCodeNullOrAbsent = initJson != null
                && (!initJson.containsKey("expectedGateCode") || initJson.get("expectedGateCode") == null);
        Boolean outerBypassed = initJson == null ? null : boolField(initJson, "outerGatesBypassed");
        boolean runExecFormOk = initRunId != null && initRunId.startsWith("runexec-")
                && initRunId.length() > "runexec-".length();
        boolean initOk = initJson != null
                && INIT_SCHEMA.equals(initSchema)
                && profile.equals(initProfile)
                && "EXISTING_HISTORY".equals(initMode)
                && runExecFormOk
                && initSealed != null && initSealed.matches(SEALED_ID_PATTERN)
                && !sourceSealedId.isBlank() && sourceSealedId.equals(initSealed)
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
        initMeasured.put("runExecutionIdFormOk", runExecFormOk);
        initMeasured.put("sealedRestoreSetId", initSealed == null ? "" : initSealed);
        initMeasured.put("sealedEqualsSource", !sourceSealedId.isBlank()
                && sourceSealedId.equals(initSealed));
        initMeasured.put("runExecutionIdDiffersFromSealed",
                initRunId != null && !initRunId.equals(initSealed));
        initMeasured.put("configProfileIdMatchesBase", baseConfig != null && baseConfig.equals(initConfig));
        initMeasured.put("injectedFaultKeyPresent", faultKeyPresent);
        initMeasured.put("injectedFaultNull", faultNull);
        initMeasured.put("injectedFaultKindNullOrAbsent", faultKindNullOrAbsent);
        initMeasured.put("expectedGateCodeNullOrAbsent", gateCodeNullOrAbsent);
        initMeasured.put("outerGatesBypassed", outerBypassed == null ? "missing" : outerBypassed.toString());
        addCheck("env-init-manifest", initOk,
                initOk ? "layer2 run-init manifest binds profile/EXISTING_HISTORY/new run id; sealed id inherited unchanged; null faults"
                        : "run-init manifest missing or identity/fault/gate fields mismatch",
                initMeasured);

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
        initPorts.clear();
        boolean portsPresent = portsObj != null && !portsObj.isEmpty();
        boolean portsOk = portsPresent;
        if (portsObj != null) {
            for (Map.Entry<String, Object> entry : portsObj.entrySet()) {
                Long port = entry.getValue() instanceof Long l ? l : null;
                if (port == null || port < 0L || port > 65535L || FORBIDDEN_PORTS.contains(port)) {
                    portsOk = false;
                } else {
                    initPorts.put(entry.getKey(), port);
                }
            }
        }
        boolean portsRequiredOk;
        if (isB3) {
            // B3 launches no Paper; declared ports (if any) must still be
            // valid dedicated loopback ports, but absence is not a failure.
            portsRequiredOk = !portsPresent || portsOk;
        } else {
            portsRequiredOk = portsOk;
            for (String required : List.of("paperGame", "worker", "gateway", "mockAi")) {
                if (portsObj == null || !(portsObj.get(required) instanceof Long)) {
                    portsRequiredOk = false;
                }
            }
        }
        boolean workPortsOk = workDirMatches && workDirIsolated && portsRequiredOk;
        Map<String, Object> workMeasured = new LinkedHashMap<>();
        workMeasured.put("workDirMatchesRunDir", workDirMatches);
        workMeasured.put("workDirIsolated", workDirIsolated);
        workMeasured.put("portsPresent", portsPresent);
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
        String proofProfile = p1Json == null ? null : stringField(p1Json, "profile");
        Boolean passed = p1Json == null ? null : boolField(p1Json, "passed");
        String result = p1Json == null ? null : stringField(p1Json, "result");
        Boolean allPassed = p1Json == null ? null : boolField(p1Json, "allPassed");
        String proofConfig = p1Json == null ? null : stringField(p1Json, "configProfileId");
        Long issuedGen = p1Json == null ? null : longField(p1Json, "issuedRestoreGen");
        Long minSeq = p1Json == null ? null : longField(p1Json, "minValidRestoreAnchorSeq");
        String issuedSet = p1Json == null ? null : stringField(p1Json, "issuedRestoreSetId");
        boolean ok = p1Json != null
                && P1_PROOF_SCHEMA.equals(schema)
                && "P1-PREFLIGHT".equals(proofProfile)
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
        measured.put("profile", proofProfile == null ? "" : proofProfile);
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
        blocksCopySetId = Objects.requireNonNullElse(flat.get("blocks-db.inspection-copy-set-id"), "");
        blocksCopyGenerationProof =
                Objects.requireNonNullElse(flat.get("blocks-db.inspection-copy-generation-proof"), "");

        boolean deploymentOk = DEPLOYMENT_ID.equals(flat.get("deployment-id"));
        Long epochValue = parseConfigLong(flat.get("control-epoch"));
        boolean epochOk = epochValue != null && epochValue.longValue() == CONTROL_EPOCH;
        boolean configProfileOk = configProfileId.equals(flat.get("config-profile-id"));
        boolean runExecOk = runExecutionId.equals(flat.get("run-execution-id"))
                && !runExecutionId.isBlank();
        boolean initModeOk = "EXISTING_HISTORY".equals(flat.get("init-mode"));
        boolean sealedOk = sealedRestoreSetId.equals(flat.get("sealed-restore-set-id"))
                && !sealedRestoreSetId.isBlank() && sealedRestoreSetId.equals(sourceSealedId);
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
        boolean blocksCopyPathOk = configPathEquals(flat.get("blocks-db.inspection-copy-path"),
                runDir.resolve("inspection").resolve("blocks-inspection-copy.db"));
        boolean gatewayRootOk = configPathEquals(flat.get("gateway-blocks-root"),
                runDir.resolve("blocks-root"));
        Long workerPort = parseUriPort(flat.get("worker-base-uri"));
        Long gatewayPort = parseUriPort(flat.get("gateway-base-uri"));
        boolean workerUriOk;
        boolean gatewayUriOk;
        if (isB3) {
            workerUriOk = isLoopbackUriWithPort(flat.get("worker-base-uri"), initPorts.get("worker"));
            gatewayUriOk = isLoopbackUriWithPort(flat.get("gateway-base-uri"), initPorts.get("gateway"));
        } else {
            workerUriOk = isLoopbackUriWithPort(flat.get("worker-base-uri"), initPorts.get("worker"));
            gatewayUriOk = isLoopbackUriWithPort(flat.get("gateway-base-uri"), initPorts.get("gateway"));
        }
        boolean isolatedOk = "true".equalsIgnoreCase(Objects.requireNonNullElse(flat.get("isolated-verification-mode"), ""));
        List<String> worlds = protectedWorldsFromConfig(flat, lists);
        boolean worldsOk = worlds.contains("fugu_raid") && worlds.contains("fugu_hunt_arena");
        boolean secretsOk = secretsPresent >= 4 && hmacOk
                && isNonBlank(flat.get("texture-token-master-secret"))
                && isNonBlank(flat.get("worker-secret"))
                && isNonBlank(flat.get("gateway-media-secret"));
        boolean coreProofOk = isNonBlank(coreCopySetId)
                && coreCopyGenerationProof.contains(runExecutionId) && !runExecutionId.isBlank();
        boolean blocksProofOk = isNonBlank(blocksCopySetId)
                && blocksCopyGenerationProof.contains(runExecutionId) && !runExecutionId.isBlank();

        boolean ok = parseOk && !placeholderRemaining && deploymentOk && epochOk && configProfileOk
                && runExecOk && initModeOk && sealedOk && runInitPathOk && proofPathOk
                && upstreamIdOk && attestationPathOk && secretsOk && anchorDirOk && blocksDbPathOk
                && coreCopyPathOk && blocksCopyPathOk && coreProofOk && blocksProofOk
                && gatewayRootOk && workerUriOk && gatewayUriOk && isolatedOk && worldsOk;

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
        measured.put("sealedEqualsSource", sealedRestoreSetId.equals(sourceSealedId));
        measured.put("runInitManifestPathOk", runInitPathOk);
        measured.put("preflightProofPathOk", proofPathOk);
        measured.put("upstreamIdPresent", upstreamIdOk);
        measured.put("upstreamAttestationPathPresent", attestationPathOk);
        measured.put("externalAnchorDirOk", anchorDirOk);
        measured.put("blocksDbPathOk", blocksDbPathOk);
        measured.put("coreInspectionCopyPathOk", coreCopyPathOk);
        measured.put("blocksInspectionCopyPathOk", blocksCopyPathOk);
        measured.put("coreCopySetIdPresent", isNonBlank(coreCopySetId));
        measured.put("coreCopySetIdContainsRunExec", coreCopySetId.contains(runExecutionId));
        measured.put("coreCopyGenerationProofContainsRunExec", coreProofOk);
        measured.put("blocksCopySetIdPresent", isNonBlank(blocksCopySetId));
        measured.put("blocksCopySetIdContainsRunExec", blocksCopySetId.contains(runExecutionId));
        measured.put("blocksCopyGenerationProofContainsRunExec", blocksProofOk);
        measured.put("gatewayBlocksRootOk", gatewayRootOk);
        measured.put("workerUriPort", workerPort == null ? -1L : workerPort);
        measured.put("gatewayUriPort", gatewayPort == null ? -1L : gatewayPort);
        measured.put("workerUriOk", workerUriOk);
        measured.put("gatewayUriOk", gatewayUriOk);
        measured.put("isolatedVerificationMode", isolatedOk);
        measured.put("protectedWorldsIncludeDefaults", worldsOk);
        measured.put("secretFieldsPresentCount", (long) secretsPresent);
        addCheck("live-blocks-config", ok,
                ok ? "live FuguBlocks config rendered EXISTING_HISTORY with matching ids/paths/ports; secrets present (values never emitted)"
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
        if (value == null) {
            return false;
        }
        try {
            URI uri = URI.create(value.strip());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            boolean loopbackPortOk;
            if (expectedPort != null) {
                loopbackPortOk = uri.getPort() == expectedPort.intValue();
            } else {
                int p = uri.getPort();
                loopbackPortOk = p > 0 && p <= 65535 && !FORBIDDEN_PORTS.contains((long) p);
            }
            return ("http".equals(scheme) || "https".equals(scheme))
                    && "127.0.0.1".equals(uri.getHost())
                    && uri.getUserInfo() == null
                    && loopbackPortOk;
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
        List<String> gateNames = stringList(supervisorJson == null ? null
                : listField(supervisorJson, "priorPassedGates"));
        boolean gatesOk = gateNames != null && gateNames.containsAll(
                List.of("O1", "O2", "O3", "O4", "O5", "O6a", "O6b", "O6c"));
        Boolean paperLaunched = supervisorJson == null ? null : boolField(supervisorJson, "paperLaunched");

        // Supervisor console log: a PASS line for this profile and no DENY.
        Path logPath = findSupervisorLog();
        boolean logPresent = logPath != null;
        boolean logPassOk = false;
        boolean logDenySeen = false;
        if (logPresent) {
            try {
                String logText = Files.readString(logPath, StandardCharsets.UTF_8);
                logPassOk = logText.contains("SUPERVISOR_PREFLIGHT_PASS")
                        && logText.contains("profile=" + profile);
                logDenySeen = logText.contains("SUPERVISOR_DENY");
            } catch (IOException ignored) {
                logPassOk = false;
            }
        }
        boolean logOk = logPresent && logPassOk && !logDenySeen;
        boolean ok = supervisorJson != null && haltNull && reasonsOk && unobservableOk && gatesOk
                && Boolean.FALSE.equals(paperLaunched) && logOk;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("parsed", supervisorJson != null);
        measured.put("primaryHaltCodeNull", haltNull);
        measured.put("observedReasonsCount", reasons == null ? -1L : (long) reasons.size());
        measured.put("observedReasonsOnlyNotes", reasonsOk);
        measured.put("unobservableChecksCount", unobservable == null ? -1L : (long) unobservable.size());
        measured.put("unobservableOnlyNotes", unobservableOk);
        measured.put("priorPassedGates", gateNames == null ? "missing" : String.join(",", gateNames));
        measured.put("requiredGatesPresent", gatesOk);
        measured.put("paperLaunched", paperLaunched == null ? "missing" : paperLaunched.toString());
        measured.put("supervisorLogPresent", logPresent);
        measured.put("supervisorLogPassLineOk", logPassOk);
        measured.put("supervisorLogDenySeen", logDenySeen);
        measured.put("supervisorLogFile", logPath == null ? "" : relSlashOrName(logPath));
        addCheck("supervisor-report", ok,
                ok ? "supervisor passed O1-O6c without a halt code; log shows the profile PASS line and no DENY"
                        : "supervisor report/log missing or halt/gates/paperLaunched/log mismatch",
                measured);
    }

    private Path findSupervisorLog() {
        List<Path> candidates = List.of(
                runDir.resolve("supervisor.log"),
                runDir.resolve("supervisor.out.log"),
                runDir.resolve("logs").resolve("supervisor.log"),
                runDir.resolve("logs").resolve("supervisor.out.log"));
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(candidate)) {
                return candidate;
            }
        }
        Path logs = runDir.resolve("logs");
        if (Files.isDirectory(logs, LinkOption.NOFOLLOW_LINKS)) {
            try (var stream = Files.list(logs)) {
                Optional<Path> found = stream
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)
                                .contains("supervisor"))
                        .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                        .sorted()
                        .findFirst();
                if (found.isPresent()) {
                    return found.get();
                }
            } catch (IOException ignored) {
                // Fall through: no supervisor log found.
            }
        }
        return null;
    }

    private static boolean isNoteLike(String value) {
        String lower = value.strip().toLowerCase(Locale.ROOT);
        return lower.startsWith("note:") || lower.startsWith("note ")
                || lower.startsWith("note") || lower.startsWith("init_empty:");
    }

    // ------------------------------------------------------------------ 5. Core DB

    private record CoreOutcome(boolean ok, List<String> problems, String state,
                               long operationCount, long postingCount,
                               Map<String, Long> postRunBusinessCounts) {}

    private void checkCoreDb() throws IOException {
        Path coreDb = runDir.resolve("plugins").resolve("FuguCore").resolve("fugu-core.db");
        Map<String, Object> measured = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Connection conn = null;
        SqliteReadOnlyOpener.QuiescenceProof proof = null;
        boolean unchanged = false;
        try {
            if (!Files.isRegularFile(coreDb, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(coreDb)) {
                throw new IllegalStateException("core db missing or not regular non-symlink");
            }
            coreDbSize = Files.size(coreDb);
            coreDbSha256 = sha256Hex(coreDb);
            proof = SqliteReadOnlyOpener.QuiescenceProof.bind(
                    "seeded-verify-core-" + sanitizeToken(runExecutionId), coreDb, "seeded-verifier");
            conn = SqliteReadOnlyOpener.openImmutableVerified(coreDb, proof);
            CoreOutcome outcome = validateCoreConnection(conn, measured);
            problems.addAll(outcome.problems());
            coreOperationCount = outcome.operationCount();
            corePostingCount = outcome.postingCount();
            corePostRunBusinessCounts = outcome.postRunBusinessCounts();
            measured.put("controlState", outcome.state());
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
        boolean ok = problems.isEmpty() && unchanged;
        coreDbOk = ok;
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
        addCheck("core-db", ok,
                ok ? "quiescence-proved immutable Core read: schema 31 + exact seeds, control ACTIVE,"
                        + " operations/postings zero, only bounded fugubot1 player-session rows"
                        : "Core live DB check failed: " + String.join(";", problems),
                measured);
    }

    private CoreOutcome validateCoreConnection(Connection conn, Map<String, Object> measured) {
        List<String> problems = new ArrayList<>();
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
        String state = "";
        long operationCount = -1L;
        long postingCount = -1L;
        Map<String, Long> postRun = new LinkedHashMap<>();
        try {
            CoreSchemaVerifier.VerificationResult schema = CoreSchemaVerifier.verifySchema(conn);
            Map<String, Long> counts = schema.tableCounts();
            operationCount = counts.getOrDefault("operations", -1L);
            postingCount = counts.getOrDefault("postings", -1L);
            measured.put("tableCount", (long) counts.size());
            measured.put("schemaPassed", schema.passed());
            if (!schema.passed()) {
                problems.add("schema:" + String.join(";", schema.problems()));
            }
            if (counts.size() != 31) {
                problems.add("table-count!=31:" + counts.size());
            }

            // schema_history frozen descriptions.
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
                    problems.add("seed-schema_history-mismatch");
                }
            }
            // currencies singleton.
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
                measured.put("currenciesOk", currenciesOk);
                if (!currenciesOk) {
                    problems.add("seed-currencies-mismatch");
                }
            }
            // accounts: exactly the two system rows.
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
                measured.put("accountsOk", accountsOk);
                if (!accountsOk) {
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
                measured.put("balanceProjectionsOk", balancesOk);
                if (!balancesOk) {
                    problems.add("seed-balance_projections-mismatch");
                }
            }
            // server_day_state singleton day 1.
            {
                boolean dayOk = false;
                if (counts.getOrDefault("server_day_state", -1L) == 1L) {
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT cumulative_uptime_ms, current_day FROM server_day_state WHERE id = 1")) {
                        dayOk = rs.next() && rs.getLong(1) >= 0L && rs.getLong(2) == 1L;
                    }
                }
                measured.put("serverDayStateOk", dayOk);
                if (!dayOk) {
                    problems.add("seed-server_day_state-mismatch");
                }
            }
            // price_oracle_control singleton.
            {
                boolean controlOk = false;
                if (counts.getOrDefault("price_oracle_control", -1L) == 1L) {
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT jev_paused_until_epoch_sec FROM price_oracle_control WHERE id = 1")) {
                        controlOk = rs.next() && rs.getLong(1) == 0L;
                    }
                }
                measured.put("priceOracleControlOk", controlOk);
                if (!controlOk) {
                    problems.add("seed-price_oracle_control-mismatch");
                }
            }
            // price_oracle_catalog exact frozen seed set (counts only).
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
                                expected.getValue().doubleValue()) != 0) {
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
                    catalogReadOk = false;
                }
                boolean catalogOk = catalogReadOk
                        && catalogCount == expectedCatalogCount
                        && nonSeed == 0L && duplicates == 0L
                        && missingCount == 0L && extraCount == 0L && priceMismatchCount == 0L;
                measured.put("priceOracleCatalogCount", catalogCount);
                measured.put("priceOracleCatalogExpectedCount", expectedCatalogCount);
                measured.put("priceOracleCatalogOk", catalogOk);
                if (!catalogOk) {
                    problems.add("seed-price_oracle_catalog-mismatch");
                }
            }
            // control_contract pinned ACTIVE.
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
                measured.put("controlContractOk", contractOk);
                if (!contractOk) {
                    problems.add("seed-control_contract-mismatch");
                }
            }

            // operations/postings zero overall, incl. fugu-blocks:* rows.
            long blocksOps = queryLong(conn,
                    "SELECT COUNT(*) FROM operations WHERE idempotency_key LIKE 'fugu-blocks:%'", -1L);
            long blocksPostings = queryLong(conn,
                    "SELECT COUNT(*) FROM postings p JOIN operations o ON o.operation_id = p.operation_id"
                            + " WHERE o.idempotency_key LIKE 'fugu-blocks:%'", -1L);
            boolean operationsOk = operationCount == 0L && postingCount == 0L
                    && blocksOps == 0L && blocksPostings == 0L;
            measured.put("operationCount", operationCount);
            measured.put("postingCount", postingCount);
            measured.put("blocksOperationCount", blocksOps);
            measured.put("blocksPostingCount", blocksPostings);
            measured.put("operationsZeroOk", operationsOk);
            if (!operationsOk) {
                problems.add("operations/postings-not-zero");
            }

            // Bounded player-session tables only; all other business tables zero.
            {
                Set<String> seedTables = new HashSet<>(CoreSchemaVerifier.SEED_TABLES);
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
                measured.put("postRunBusinessOk", bounded);
                if (rowsPresent(postRun)) {
                    measured.put("postRunBusinessCounts", new LinkedHashMap<>(postRun));
                }
            }

            // Player-keyed allowed rows must belong to fugubot1 only.
            {
                boolean playersBound = true;
                for (String table : playerKeyedAllowedTables) {
                    boolean tableOk = true;
                    try (Statement st = conn.createStatement();
                         ResultSet rs = st.executeQuery(
                                 "SELECT DISTINCT player_id FROM \"" + table + "\"")) {
                        while (rs.next()) {
                            if (!FUGUBOT1_UUID.equals(rs.getString(1))) {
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
                measured.put("allowedPlayerIdsOk", playersBound);
            }
        } catch (Throwable ex) {
            problems.add("core-validate-failed(" + ex.getClass().getSimpleName() + "): "
                    + sanitize(ex.getMessage()));
        }
        return new CoreOutcome(problems.isEmpty(), List.copyOf(problems), state,
                operationCount, postingCount, Map.copyOf(postRun));
    }

    private static boolean rowsPresent(Map<String, Long> postRun) {
        return postRun != null && !postRun.isEmpty();
    }

    // ------------------------------------------------------------------ 6. Core copy

    private void checkCoreInspectionCopy() throws IOException {
        Path liveCoreDb = runDir.resolve("plugins").resolve("FuguCore").resolve("fugu-core.db");
        Path copyPath = configPathOrDefault("core-db.inspection-copy-path",
                "inspection/fugu-core-inspection.db");
        Map<String, Object> measured = new LinkedHashMap<>();
        if (isB3) {
            coreCopyExists = Files.isRegularFile(copyPath, LinkOption.NOFOLLOW_LINKS);
            measured.put("applicable", false);
            measured.put("exists", coreCopyExists);
            addCheck("core-inspection-copy", true,
                    "B3 launches no Paper and takes no startup Core inspection copy; live Core DB validated instead",
                    measured);
            return;
        }
        boolean ok = false;
        String detail;
        try {
            if (!Files.isRegularFile(copyPath, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(copyPath)) {
                throw new IllegalStateException("core inspection copy missing or not regular non-symlink");
            }
            coreCopyExists = true;
            coreCopySize = Files.size(copyPath);
            coreCopySha256 = sha256Hex(copyPath);

            Map<String, Object> copyInfo = probeJson == null ? null
                    : asObject(probeJson.get("coreInspectionCopy"));
            String probeSha = copyInfo == null ? null : stringField(copyInfo, "copySha256");
            Long probeSize = copyInfo == null ? null : longField(copyInfo, "copySize");
            String method = copyInfo == null ? null : stringField(copyInfo, "method");
            Boolean sidecarsUnchanged = copyInfo == null ? null
                    : boolField(copyInfo, "originalSidecarsUnchanged");
            String quickCheck = copyInfo == null ? null : stringField(copyInfo, "copyQuickCheck");
            Long tableCount = copyInfo == null ? null : longField(copyInfo, "tableCount");
            Long historyRows = copyInfo == null ? null : longField(copyInfo, "schemaHistoryRows");
            String probeCopyPathText = copyInfo == null ? null : stringField(copyInfo, "copyPath");
            boolean probePathInside = false;
            boolean probePathMatchesConfig = false;
            if (probeCopyPathText != null && !probeCopyPathText.isBlank()) {
                Path probeCopyPath = resolvePathText(probeCopyPathText);
                probePathInside = isInsideCi(runDir, probeCopyPath);
                probePathMatchesConfig = samePathCi(probeCopyPath, copyPath);
            }

            boolean probeFactsOk = copyInfo != null
                    && "sqlite-jdbc-backup".equals(method)
                    && Boolean.TRUE.equals(sidecarsUnchanged)
                    && "ok".equals(quickCheck)
                    && Long.valueOf(31L).equals(tableCount)
                    && Long.valueOf(14L).equals(historyRows)
                    && coreCopySha256.equals(probeSha)
                    && probeSize != null && probeSize.longValue() == coreCopySize
                    && probePathInside && probePathMatchesConfig;
            boolean distinctPath = !samePathCi(copyPath, liveCoreDb);

            if (!isNonBlank(coreCopySetId) || !isNonBlank(coreCopyGenerationProof)) {
                throw new IllegalStateException("core copy set id/generation proof missing in live config");
            }
            SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                    coreCopySetId, coreCopyGenerationProof, copyPath, null);
            Map<String, Object> copyMeasured = new LinkedHashMap<>();
            Connection conn = SqliteReadOnlyOpener.openInspectionCopyVerified(bound);
            CoreOutcome outcome;
            try {
                outcome = validateCoreConnection(conn, copyMeasured);
            } finally {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                    // Reader close failure does not change the verdict.
                }
            }
            boolean unchanged = bound.verifyUnchangedAfterRead();
            // The startup copy is taken from a clone of a post-run sealed
            // image, so it may legitimately carry bounded prior
            // player-session rows: validate copy contents directly,
            // never via the INIT_EMPTY initial-empty verifier.
            ok = probeFactsOk && distinctPath && outcome.ok() && unchanged;
            for (Map.Entry<String, Object> e : copyMeasured.entrySet()) {
                measured.put("copy." + e.getKey(), e.getValue());
            }
            measured.put("probeFactsOk", probeFactsOk);
            measured.put("distinctFromLivePath", distinctPath);
            measured.put("unchangedAfterRead", unchanged);
            measured.put("methodSqliteBackup", "sqlite-jdbc-backup".equals(method));
            measured.put("originalSidecarsUnchanged", Boolean.TRUE.equals(sidecarsUnchanged));
            measured.put("copyQuickCheckOk", "ok".equals(quickCheck));
            measured.put("probeTableCount", tableCount == null ? -1L : tableCount);
            measured.put("probeSchemaHistoryRows", historyRows == null ? -1L : historyRows);
            measured.put("probeCopyPathInsideRunDir", probePathInside);
            measured.put("probeCopyPathMatchesConfig", probePathMatchesConfig);
            measured.put("copyProblems", String.join(";", outcome.problems()));
            detail = ok
                    ? "startup Core inspection copy matches probe pins and passes schema/seeds/bounds via bound copy set"
                    : "core inspection copy mismatch: " + String.join(";", outcome.problems());
        } catch (Throwable ex) {
            detail = "core inspection copy check failed (" + ex.getClass().getSimpleName() + "): "
                    + sanitize(ex.getMessage());
            measured.put("error", sanitize(ex.getMessage()));
        }
        measured.put("coreInspectionCopySha256", coreCopySha256);
        measured.put("coreInspectionCopySize", coreCopySize);
        addCheck("core-inspection-copy", ok, detail, measured);
    }

    // ------------------------------------------------------------------ 7. Blocks DB

    private record BlocksAccess(Connection conn, SqliteReadOnlyOpener.QuiescenceProof proof,
                                Path copyPath, String route) {}

    private BlocksAccess openBlocksForVerify(Path blocksDb, String tmpName) throws Exception {
        boolean clean = false;
        try {
            clean = SqliteReadOnlyOpener.SidecarSnapshot.observe(blocksDb).cleanForImmutable();
        } catch (IOException ignored) {
            clean = false;
        }
        if (clean) {
            try {
                SqliteReadOnlyOpener.QuiescenceProof proof = SqliteReadOnlyOpener.QuiescenceProof.bind(
                        "seeded-verify-blocks-" + sanitizeToken(runExecutionId),
                        blocksDb, "seeded-verifier");
                Connection conn = SqliteReadOnlyOpener.openImmutableVerified(blocksDb, proof);
                return new BlocksAccess(conn, proof, null, "immutable");
            } catch (Throwable ignored) {
                // Fall through to the inspection-copy route.
            }
        }
        Path copyDbPath = prepareBlocksCopy(blocksDb, tmpName);
        SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                "seeded-verify-blocks-copy", "seeded-verify-blocks-copy-v1", copyDbPath, null);
        Connection conn = SqliteReadOnlyOpener.openInspectionCopyVerified(bound);
        return new BlocksAccess(conn, null, copyDbPath, "copy");
    }

    private void checkBlocksDb() throws IOException {
        Path blocksDb = configPathOrDefault("blocks-db-path", "blocks-db/blocks.db");
        Map<String, Object> schemaMeasured = new LinkedHashMap<>();
        Map<String, Object> checkpointMeasured = new LinkedHashMap<>();
        Map<String, Object> businessMeasured = new LinkedHashMap<>();
        List<String> schemaProblems = new ArrayList<>();
        List<String> checkpointProblems = new ArrayList<>();
        List<String> businessProblems = new ArrayList<>();
        BlocksAccess access = null;
        String route = "none";
        Map<String, Long> tableRows = new LinkedHashMap<>();
        Set<String> expectedTables = expectedBlocksTables();
        try {
            if (!Files.isRegularFile(blocksDb, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(blocksDb)) {
                throw new IllegalStateException("blocks db missing or not regular non-symlink");
            }
            blocksDbSize = Files.size(blocksDb);
            blocksDbSha256 = sha256Hex(blocksDb);
            access = openBlocksForVerify(blocksDb, "blocks-verify.db");
            route = access.route();
            Connection conn = access.conn();
            schemaMeasured.put("route", route);

            // Frozen schema inventory.
            try {
                BlocksSchemaDdl.SchemaInfo info = BlocksSchemaDdl.verifySchema(conn, false);
                schemaMeasured.put("tableCount", (long) info.tableCount());
                schemaMeasured.put("indexCount", (long) info.indexCount());
                schemaMeasured.put("uniqueIndexCount", (long) info.uniqueIndexCount());
                schemaMeasured.put("normalIndexCount", (long) info.normalIndexCount());
                schemaMeasured.put("triggerCount", (long) info.triggerCount());
                boolean countsOk = info.tableCount() == BlocksSchemaDdl.EXPECTED_TABLE_COUNT
                        && info.indexCount() == BlocksSchemaDdl.EXPECTED_INDEX_COUNT
                        && info.uniqueIndexCount() == BlocksSchemaDdl.EXPECTED_UNIQUE_INDEX_COUNT
                        && info.normalIndexCount() == BlocksSchemaDdl.EXPECTED_NORMAL_INDEX_COUNT
                        && info.triggerCount() == BlocksSchemaDdl.EXPECTED_TRIGGER_COUNT;
                schemaMeasured.put("schemaCountsOk", countsOk);
                if (!countsOk) {
                    schemaProblems.add("schema-inventory-mismatch");
                }
            } catch (RuntimeException ex) {
                schemaProblems.add("schema-verify: " + sanitize(ex.getMessage()));
                schemaMeasured.put("tableCount", -1L);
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
                schemaProblems.add("schema_meta unreadable");
            }
            boolean metaOk = metaRows == 1L && metaId == 1L && metaVersion == 1L
                    && BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256.equals(metaSha);
            schemaMeasured.put("schemaMetaRows", metaRows);
            schemaMeasured.put("schemaMetaVersion", metaVersion);
            schemaMeasured.put("schemaMetaShaOk", BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256.equals(metaSha));
            if (!metaOk) {
                schemaProblems.add("schema_meta mismatch");
            }

            // Table inventory + per-table row counts.
            Set<String> actualTables = new TreeSet<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
                while (rs.next()) {
                    actualTables.add(rs.getString(1));
                }
            } catch (SQLException ex) {
                schemaProblems.add("table inventory unreadable");
            }
            schemaMeasured.put("actualTableCount", (long) actualTables.size());
            schemaMeasured.put("expectedTableCount", (long) expectedTables.size());
            if (!actualTables.equals(expectedTables)) {
                schemaProblems.add("table inventory mismatch count=" + actualTables.size());
            }
            for (String table : expectedTables) {
                long rows = queryLong(conn,
                        "SELECT COUNT(*) FROM \"" + table.replace("\"", "\"\"") + "\"", -1L);
                tableRows.put(table, rows);
                businessMeasured.put("rows:" + table, rows);
            }

            // Integrity checkpoints: common linkage + digest recomputation.
            checkpoints.clear();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT anchor_seq FROM integrity_checkpoints ORDER BY anchor_seq ASC")) {
                List<Long> seqs = new ArrayList<>();
                while (rs.next()) {
                    seqs.add(rs.getLong(1));
                }
                for (Long seq : seqs) {
                    checkpoints.add(CanonicalStateDigest.AnchorCheckpoint.readStored(conn, seq));
                }
            }
            checkpointMeasured.put("checkpointCount", (long) checkpoints.size());
            String genesis = CanonicalStateDigest.genesisChainDigest(DEPLOYMENT_ID, sealedRestoreSetId);
            String canonicalNow = CanonicalStateDigest.computeCanonicalStateDigest(conn);
            for (int i = 0; i < checkpoints.size(); i++) {
                CanonicalStateDigest.AnchorCheckpoint row = checkpoints.get(i);
                long expectedSeq = i + 1L;
                if (row.anchorSeq() != expectedSeq || row.walLineSeq() != expectedSeq) {
                    checkpointProblems.add("seq-gap-at-" + expectedSeq);
                }
                if (!row.verifyEventChainDigest()) {
                    checkpointProblems.add("event-chain-mismatch:seq=" + row.anchorSeq());
                }
                if (i == 0 && !genesis.equals(row.prevChainDigest())) {
                    checkpointProblems.add("seq1-prev-not-genesis");
                }
                if (i > 0 && !checkpoints.get(i - 1).eventChainDigest().equals(row.prevChainDigest())) {
                    checkpointProblems.add("prev-chain-link-mismatch:seq=" + row.anchorSeq());
                }
                if (!DEPLOYMENT_ID.equals(row.deploymentId()) || row.controlEpoch() != CONTROL_EPOCH
                        || !sealedRestoreSetId.equals(row.restoreSetId()) || row.schemaVersion() != 1L) {
                    checkpointProblems.add("checkpoint-identity-mismatch:seq=" + row.anchorSeq());
                }
            }
            if (!checkpoints.isEmpty()) {
                finalCheckpoint = checkpoints.get(checkpoints.size() - 1);
                finalAnchorSeq = finalCheckpoint.anchorSeq();
                checkpointMeasured.put("finalSeq", finalAnchorSeq);
                checkpointMeasured.put("finalBoundaryPhase", finalCheckpoint.boundaryPhase());
                checkpointMeasured.put("finalBoundaryId", finalCheckpoint.boundaryId());
                checkpointMeasured.put("canonicalMatchesFinal",
                        canonicalNow.equals(finalCheckpoint.canonicalStateDigest()));
                checkpointMeasured.put("canonicalStateDigest", finalCheckpoint.canonicalStateDigest());
                if (!canonicalNow.equals(finalCheckpoint.canonicalStateDigest())) {
                    checkpointProblems.add("canonical-digest-mismatch-final");
                }
                areaDigests.clear();
                areaDigests.put(IndependentEvidenceArea.CORE, finalCheckpoint.coreIndependentDigest());
                areaDigests.put(IndependentEvidenceArea.WORLD, finalCheckpoint.worldIndependentDigest());
                areaDigests.put(IndependentEvidenceArea.PLAYERS, finalCheckpoint.playersIndependentDigest());
                areaDigests.put(IndependentEvidenceArea.GATEWAY, finalCheckpoint.gatewayIndependentDigest());
            }

            // Profile checkpoint specifics.
            if (isB1) {
                if (checkpoints.size() != 1) {
                    checkpointProblems.add("b1-checkpoint-count!=1");
                } else {
                    CanonicalStateDigest.AnchorCheckpoint row = checkpoints.get(0);
                    boolean fieldsOk = row.anchorSeq() == 1L && row.walLineSeq() == 1L
                            && ("init:" + sealedRestoreSetId).equals(row.boundaryId())
                            && row.boundaryStepSeq() == 1L
                            && "INIT_EMPTY".equals(row.boundaryPhase())
                            && row.boundaryOutcome() == null
                            && "INIT".equals(row.boundaryDomain())
                            && sealedRestoreSetId.equals(row.boundaryRefId())
                            && row.restoreManifestSha256() == null
                            && row.supersedesRestoreSetId() == null
                            && row.supersedesAnchorSeq() == null
                            && row.restoredFromLocalSeq() == null;
                    checkpointMeasured.put("seq1FieldsOk", fieldsOk);
                    if (!fieldsOk) {
                        checkpointProblems.add("b1-seq1-fields-mismatch");
                    }
                }
            } else if (isB3) {
                if (checkpoints.size() != 2) {
                    checkpointProblems.add("b3-checkpoint-count!=2");
                } else {
                    CanonicalStateDigest.AnchorCheckpoint r1 = checkpoints.get(0);
                    CanonicalStateDigest.AnchorCheckpoint r2 = checkpoints.get(1);
                    boolean r1Ok = "INIT_EMPTY".equals(r1.boundaryPhase())
                            && ("init:" + sealedRestoreSetId).equals(r1.boundaryId())
                            && r1.boundaryStepSeq() == 1L && r1.boundaryOutcome() == null
                            && "INIT".equals(r1.boundaryDomain());
                    boolean r2Ok = r2.anchorSeq() == 2L && r2.walLineSeq() == 2L
                            && "PRE_BOUNDARY".equals(r2.boundaryPhase())
                            && r2.boundaryStepSeq() == 1L
                            && r2.boundaryOutcome() == null
                            && "WORLD_PHYSICAL".equals(r2.boundaryDomain())
                            && B3_BOUNDARY_ID.equals(r2.boundaryId())
                            && B3_INTENT_ID.equals(r2.boundaryRefId())
                            && r2.restoreManifestSha256() == null
                            && r2.supersedesRestoreSetId() == null
                            && r2.supersedesAnchorSeq() == null
                            && r2.restoredFromLocalSeq() == null;
                    boolean anyCommitted = checkpoints.stream().anyMatch(
                            c -> "COMMITTED_BOUNDARY".equals(c.boundaryPhase()));
                    checkpointMeasured.put("seq1InitEmptyOk", r1Ok);
                    checkpointMeasured.put("seq2PreBoundaryOk", r2Ok);
                    checkpointMeasured.put("anyCommittedBoundary", anyCommitted);
                    if (!r1Ok || !r2Ok || anyCommitted) {
                        checkpointProblems.add("b3-checkpoint-fields-mismatch");
                    }
                }
            } else {
                if (checkpoints.size() < 2) {
                    checkpointProblems.add("b2-checkpoint-count<2");
                } else {
                    CanonicalStateDigest.AnchorCheckpoint r1 = checkpoints.get(0);
                    boolean r1Ok = "INIT_EMPTY".equals(r1.boundaryPhase())
                            && ("init:" + sealedRestoreSetId).equals(r1.boundaryId())
                            && r1.boundaryStepSeq() == 1L && r1.boundaryOutcome() == null
                            && "INIT".equals(r1.boundaryDomain());
                    checkpointMeasured.put("seq1InitEmptyOk", r1Ok);
                    List<String> phases = new ArrayList<>();
                    List<String> domains = new ArrayList<>();
                    for (CanonicalStateDigest.AnchorCheckpoint row : checkpoints) {
                        phases.add(row.boundaryPhase());
                        domains.add(row.boundaryDomain());
                    }
                    checkpointMeasured.put("boundaryPhases", String.join(",", phases));
                    checkpointMeasured.put("boundaryDomains", String.join(",", domains));
                    if (!r1Ok) {
                        checkpointProblems.add("b2-seq1-fields-mismatch");
                    }
                }
            }

            // Profile business-state specifics.
            if (isB1) {
                checkBusinessCounts(tableRows, expectedBusinessCountsB1(checkpoints.size()),
                        businessProblems);
            } else if (isB2) {
                checkBusinessCounts(tableRows, expectedBusinessCountsB2(checkpoints.size()),
                        businessProblems);
                checkB2Business(conn, businessMeasured, businessProblems);
            } else {
                checkBusinessCounts(tableRows, expectedBusinessCountsB3(),
                        businessProblems);
                checkB3Business(conn, businessMeasured, businessProblems);
            }
        } catch (Throwable ex) {
            String msg = sanitize(ex.getMessage());
            schemaProblems.add("blocks read failed: " + msg);
            schemaMeasured.put("error", msg);
        } finally {
            if (access != null && access.conn() != null) {
                try {
                    access.conn().close();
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
            if ("immutable".equals(route) && access != null && access.proof() != null) {
                originalUnchanged = originalUnchanged && access.proof().verifyUnchangedAfterRead();
            }
        } catch (IOException ignored) {
            originalUnchanged = false;
        }
        schemaMeasured.put("originalUnchangedAfterRead", originalUnchanged);
        if (!originalUnchanged) {
            schemaProblems.add("original blocks db changed across read");
        }
        if (access != null && access.copyPath() != null) {
            deleteWithSidecars(access.copyPath());
            cleanupVerifierTmp();
        }
        if (checkpoints.isEmpty()) {
            checkpointProblems.add("no checkpoints read");
        }
        if (tableRows.isEmpty()) {
            businessProblems.add("business tables not read");
        }
        schemaMeasured.put("blocksDbSha256", blocksDbSha256);
        schemaMeasured.put("blocksDbSize", blocksDbSize);
        addCheck("blocks-db-schema", schemaProblems.isEmpty() && originalUnchanged,
                schemaProblems.isEmpty() && originalUnchanged
                        ? "read-only Blocks DB passes frozen schema 24/32/2 with singleton schema_meta"
                        : "Blocks schema verification failed: " + String.join(";", schemaProblems),
                schemaMeasured);
        addCheck("blocks-checkpoints", checkpointProblems.isEmpty(),
                checkpointProblems.isEmpty()
                        ? "checkpoint chain linkage/genesis/canonical recomputation match for profile " + profile
                        : "checkpoint verification failed: " + String.join(";", checkpointProblems),
                checkpointMeasured);
        addCheck("blocks-business", businessProblems.isEmpty(),
                businessProblems.isEmpty()
                        ? "Blocks business tables match the " + profile + " seeded state exactly"
                        : "Blocks business verification failed: " + String.join(";", businessProblems),
                businessMeasured);
    }

    private static Set<String> expectedBlocksTables() {
        Set<String> tables = new TreeSet<>(CanonicalStateDigest.CANONICAL_TABLES);
        tables.add("integrity_checkpoints");
        tables.add("block_order_events");
        return tables;
    }

    private Map<String, Long> expectedBusinessCountsB1(long checkpointCount) {
        Map<String, Long> expected = new LinkedHashMap<>();
        for (String table : expectedBlocksTables()) {
            expected.put(table, 0L);
        }
        expected.put("schema_meta", 1L);
        expected.put("integrity_checkpoints", checkpointCount);
        return expected;
    }

    private Map<String, Long> expectedBusinessCountsB2(long checkpointCount) {
        Map<String, Long> expected = expectedBusinessCountsB1(checkpointCount);
        expected.put("block_drafts", 1L);
        expected.put("draft_assets", 2L);
        expected.put("generation_requests", 2L);
        expected.put("block_quotes", 1L);
        return expected;
    }

    private Map<String, Long> expectedBusinessCountsB3() {
        Map<String, Long> expected = expectedBusinessCountsB1(2L);
        expected.put("placed_block_intents", 1L);
        expected.put("intent_cells", 1L);
        expected.put("cell_reservations", 1L);
        expected.put("operation_fences", 1L);
        expected.put("player_asset_generations", 1L);
        expected.put("player_asset_gen_reservations", 1L);
        return expected;
    }

    private static void checkBusinessCounts(Map<String, Long> actual, Map<String, Long> expected,
                                            List<String> problems) {
        for (Map.Entry<String, Long> e : expected.entrySet()) {
            Long got = actual.get(e.getKey());
            if (got == null || !got.equals(e.getValue())) {
                problems.add("rows:" + e.getKey() + "=" + got + ",expected=" + e.getValue());
            }
        }
    }

    private void checkB2Business(Connection conn, Map<String, Object> measured,
                                 List<String> problems) throws SQLException {
        // The single seeded draft.
        long draftRows = 0L;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT draft_id, owner_uuid, status, current_sha256, unique_sha_count"
                             + " FROM block_drafts")) {
            while (rs.next()) {
                draftRows++;
                b2DraftId = rs.getString(1) == null ? "" : rs.getString(1);
                String owner = rs.getString(2);
                b2DraftStatus = rs.getString(3) == null ? "" : rs.getString(3);
                b2CurrentSha = rs.getString(4) == null ? "" : rs.getString(4);
                b2UniqueShaCount = rs.getLong(5);
                measured.put("draftId", b2DraftId);
                measured.put("draftOwnerIsFugubot1", FUGUBOT1_UUID.equals(owner));
                measured.put("draftStatus", b2DraftStatus);
                measured.put("draftCurrentShaPresent", rs.getString(4) != null);
                measured.put("draftUniqueShaCount", b2UniqueShaCount);
                if (!FUGUBOT1_UUID.equals(owner)) {
                    problems.add("b2-draft-owner-not-fugubot1");
                }
                if (!"ready".equals(b2DraftStatus)) {
                    problems.add("b2-draft-status-not-ready:" + b2DraftStatus);
                }
                if (rs.getString(4) == null) {
                    problems.add("b2-draft-current-sha-null");
                }
                if (b2UniqueShaCount != 2L) {
                    problems.add("b2-draft-unique-sha-count!=2");
                }
            }
        }
        measured.put("draftRowCount", draftRows);
        if (draftRows != 1L) {
            problems.add("b2-draft-rows!=1");
        }

        // Exactly two stored/finished draft assets for the draft.
        b2AssetShas.clear();
        b2AssetBytes.clear();
        long assetRows = 0L;
        boolean assetsOk = true;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT sha256, bytes, status, put_phase, delete_phase FROM draft_assets"
                             + " WHERE draft_id = '" + b2DraftId.replace("'", "''") + "'"
                             + " ORDER BY sha256 ASC")) {
            while (rs.next()) {
                assetRows++;
                String sha = rs.getString(1);
                long bytes = rs.getLong(2);
                String status = rs.getString(3);
                String putPhase = rs.getString(4);
                String deletePhase = rs.getString(5);
                if (sha != null) {
                    b2AssetShas.add(sha);
                    b2AssetBytes.put(sha, bytes);
                }
                boolean rowOk = "STORED".equals(status) && "FINISHED".equals(putPhase)
                        && ("OPEN".equals(deletePhase) || "CLOSED".equals(deletePhase))
                        && bytes > 0L;
                if (!rowOk) {
                    assetsOk = false;
                }
            }
        }
        measured.put("draftAssetRowCount", assetRows);
        measured.put("draftAssetShas", String.join(",", b2AssetShas));
        measured.put("draftAssetsStoredFinishedOk", assetsOk);
        measured.put("draftAssetShaDistinctCount", (long) new HashSet<>(b2AssetShas).size());
        if (assetRows != 2L || !assetsOk || new HashSet<>(b2AssetShas).size() != 2) {
            problems.add("b2-draft-assets-mismatch");
        }
        if (!b2CurrentSha.isBlank() && !b2AssetShas.contains(b2CurrentSha)) {
            problems.add("b2-draft-current-sha-not-in-assets");
        }
        measured.put("draftCurrentShaInAssets", b2AssetShas.contains(b2CurrentSha));

        // Two completed generation requests for the draft.
        long genRows = queryLong(conn,
                "SELECT COUNT(*) FROM generation_requests WHERE draft_id = '"
                        + b2DraftId.replace("'", "''") + "'", -1L);
        long genCompleted = queryLong(conn,
                "SELECT COUNT(*) FROM generation_requests WHERE draft_id = '"
                        + b2DraftId.replace("'", "''") + "' AND status = 'COMPLETED'", -1L);
        measured.put("generationRequestRows", genRows);
        measured.put("generationCompletedRows", genCompleted);
        if (genRows != 2L || genCompleted != 2L) {
            problems.add("b2-generation-requests-mismatch");
        }

        // Exactly one unconsumed REGISTER_PAID quote for the planned def id.
        long quoteRows = 0L;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT quote_id, order_kind, target_block_def_id, consumed_order_id"
                             + " FROM block_quotes")) {
            while (rs.next()) {
                quoteRows++;
                b2QuoteId = rs.getString(1) == null ? "" : rs.getString(1);
                String kind = rs.getString(2);
                String target = rs.getString(3);
                String consumed = rs.getString(4);
                String expectedTarget = "blk-" + sha256Hex(
                        b2DraftId.getBytes(StandardCharsets.UTF_8)).substring(0, 24);
                measured.put("quoteId", b2QuoteId);
                measured.put("quoteOrderKind", kind == null ? "" : kind);
                measured.put("quoteTargetMatchesPlanned", expectedTarget.equals(target));
                measured.put("quoteConsumedOrderPresent", consumed != null);
                if (!"REGISTER_PAID".equals(kind)) {
                    problems.add("b2-quote-kind-not-register-paid");
                }
                if (!expectedTarget.equals(target)) {
                    problems.add("b2-quote-target-mismatch");
                }
                if (consumed != null) {
                    problems.add("b2-quote-already-consumed");
                }
            }
        }
        measured.put("quoteRowCount", quoteRows);
        if (quoteRows != 1L) {
            problems.add("b2-quote-rows!=1");
        }
    }

    private void checkB3Business(Connection conn, Map<String, Object> measured,
                                 List<String> problems) throws SQLException {
        // placed_block_intents: exactly the RESERVED residual intent.
        String cellWorld = "";
        long cellX = 0L;
        long cellY = 0L;
        long cellZ = 0L;
        String intentWorldUuid = "";
        long intentChunkX = 0L;
        long intentChunkZ = 0L;
        boolean intentSeen = false;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT intent_id, boundary_id, intent_state, op_kind, actor_uuid,"
                             + " world_uuid, chunk_x, chunk_z FROM placed_block_intents")) {
            while (rs.next()) {
                intentSeen = true;
                String intentId = rs.getString(1);
                String boundaryId = rs.getString(2);
                String state = rs.getString(3);
                String opKind = rs.getString(4);
                String actor = rs.getString(5);
                String worldUuid = rs.getString(6);
                long chunkX = rs.getLong(7);
                long chunkZ = rs.getLong(8);
                measured.put("intentId", intentId == null ? "" : intentId);
                measured.put("intentBoundaryId", boundaryId == null ? "" : boundaryId);
                measured.put("intentState", state == null ? "" : state);
                measured.put("intentOpKind", opKind == null ? "" : opKind);
                measured.put("intentActorIsFugubot1", FUGUBOT1_UUID.equals(actor));
                if (!B3_INTENT_ID.equals(intentId) || !B3_BOUNDARY_ID.equals(boundaryId)
                        || !"RESERVED".equals(state) || !"PLACE".equals(opKind)
                        || !FUGUBOT1_UUID.equals(actor)) {
                    problems.add("b3-intent-row-mismatch");
                }
                intentWorldUuid = worldUuid == null ? "" : worldUuid;
                intentChunkX = chunkX;
                intentChunkZ = chunkZ;
                measured.put("intentWorldUuid", intentWorldUuid);
                measured.put("intentChunkX", chunkX);
                measured.put("intentChunkZ", chunkZ);
                measured.put("intentWorldUuidPresent", isNonBlank(worldUuid));
            }
        }
        if (!intentSeen) {
            problems.add("b3-intent-missing");
        }

        // intent_cells: exactly one cell for the intent.
        long cellRows = 0L;
        String cellDef = "";
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT intent_id, world_uuid, x, y, z, block_def_id FROM intent_cells")) {
            while (rs.next()) {
                cellRows++;
                String intentId = rs.getString(1);
                cellWorld = rs.getString(2) == null ? "" : rs.getString(2);
                cellX = rs.getLong(3);
                cellY = rs.getLong(4);
                cellZ = rs.getLong(5);
                cellDef = rs.getString(6) == null ? "" : rs.getString(6);
                measured.put("cellIntentId", intentId == null ? "" : intentId);
                measured.put("cellWorldUuid", cellWorld);
                measured.put("cellBlockDefPresent", isNonBlank(cellDef));
                if (!B3_INTENT_ID.equals(intentId) || !isNonBlank(cellDef)) {
                    problems.add("b3-intent-cell-mismatch");
                }
            }
        }
        // End-to-end world binding: intent world == cell world == source
        // sealed B1 manifest worldUuid, and intent chunk == cell chunk.
        boolean intentCellWorldEqual = isNonBlank(intentWorldUuid)
                && intentWorldUuid.equals(cellWorld);
        boolean intentCellWorldMatchesSource = isNonBlank(sourceWorldUuid)
                && sourceWorldUuid.equals(intentWorldUuid)
                && sourceWorldUuid.equals(cellWorld);
        boolean chunkMatchesCell = intentSeen && cellRows == 1L
                && Math.floorDiv(cellX, 16L) == intentChunkX
                && Math.floorDiv(cellZ, 16L) == intentChunkZ;
        measured.put("intentCellWorldEqual", intentCellWorldEqual);
        measured.put("intentCellWorldMatchesSource", intentCellWorldMatchesSource);
        measured.put("sourceWorldUuid", sourceWorldUuid);
        measured.put("expectedCellChunkX", Math.floorDiv(cellX, 16L));
        measured.put("expectedCellChunkZ", Math.floorDiv(cellZ, 16L));
        measured.put("intentChunkMatchesCell", chunkMatchesCell);
        if (!intentCellWorldEqual) {
            problems.add("b3-intent-cell-world-mismatch");
        }
        if (!intentCellWorldMatchesSource) {
            problems.add("b3-cell-world!=source-world");
        }
        if (!chunkMatchesCell) {
            problems.add("b3-intent-chunk!=cell-chunk");
        }
        if (isNonBlank(cellWorld)) {
            // Verified B3 world identity from the DB cell row (no probe in B3).
            verifiedWorldUuid = cellWorld;
        }
        if (intentCellWorldMatchesSource && isNonBlank(sourceWorldKey)) {
            verifiedWorldKey = sourceWorldKey;
        }
        measured.put("intentCellRows", cellRows);
        measured.put("cellX", cellX);
        measured.put("cellY", cellY);
        measured.put("cellZ", cellZ);
        if (cellRows != 1L) {
            problems.add("b3-intent-cell-rows!=1");
        }

        // cell_reservations: exactly one reservation for the same cell.
        long reservationRows = 0L;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT world_uuid, x, y, z, intent_id FROM cell_reservations")) {
            while (rs.next()) {
                reservationRows++;
                boolean sameCell = cellWorld.equals(rs.getString(1))
                        && rs.getLong(2) == cellX && rs.getLong(3) == cellY && rs.getLong(4) == cellZ
                        && B3_INTENT_ID.equals(rs.getString(5));
                measured.put("cellReservationSameCell", sameCell);
                if (!sameCell) {
                    problems.add("b3-cell-reservation-mismatch");
                }
            }
        }
        measured.put("cellReservationRows", reservationRows);
        if (reservationRows != 1L) {
            problems.add("b3-cell-reservation-rows!=1");
        }

        // operation_fences: exactly the ACTIVE short-term fence for the cell.
        String expectedResourceKey = "cell:" + cellWorld + ":" + cellX + ":" + cellY + ":" + cellZ;
        long fenceRows = 0L;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT fence_id, resource_key, owner_kind, owner_id, order_id, fence_kind,"
                             + " bound_boundary_id, fence_state, step_gen FROM operation_fences")) {
            while (rs.next()) {
                fenceRows++;
                String fenceId = rs.getString(1);
                String resourceKey = rs.getString(2);
                String ownerKind = rs.getString(3);
                String ownerId = rs.getString(4);
                String orderId = rs.getString(5);
                String fenceKind = rs.getString(6);
                String boundBoundary = rs.getString(7);
                String fenceState = rs.getString(8);
                long stepGen = rs.getLong(9);
                measured.put("fenceId", fenceId == null ? "" : fenceId);
                measured.put("fenceResourceKeyMatchesCell", expectedResourceKey.equals(resourceKey));
                measured.put("fenceState", fenceState == null ? "" : fenceState);
                boolean fenceOk = B3_FENCE_ID.equals(fenceId)
                        && expectedResourceKey.equals(resourceKey)
                        && "WORLD_PHYSICAL".equals(ownerKind)
                        && B3_INTENT_ID.equals(ownerId)
                        && orderId == null
                        && "OP_SHORT_TERM".equals(fenceKind)
                        && B3_BOUNDARY_ID.equals(boundBoundary)
                        && "ACTIVE".equals(fenceState)
                        && stepGen == 1L;
                if (!fenceOk) {
                    problems.add("b3-fence-row-mismatch");
                }
            }
        }
        measured.put("fenceRowCount", fenceRows);
        if (fenceRows != 1L) {
            problems.add("b3-fence-rows!=1");
        }

        // player_asset_generations: single fugubot1 row, next=2/min=0, no last facts.
        long generationRows = 0L;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT actor_uuid, next_alloc_gen, min_committed_gen, last_committed_ref_id,"
                             + " last_committed_fingerprint, last_op_kind, last_tracked_state_digest"
                             + " FROM player_asset_generations")) {
            while (rs.next()) {
                generationRows++;
                boolean rowOk = FUGUBOT1_UUID.equals(rs.getString(1))
                        && rs.getLong(2) == 2L && rs.getLong(3) == 0L
                        && rs.getString(4) == null && rs.getString(5) == null
                        && rs.getString(6) == null && rs.getString(7) == null;
                measured.put("generationActorIsFugubot1", FUGUBOT1_UUID.equals(rs.getString(1)));
                measured.put("generationNextAllocGen", rs.getLong(2));
                measured.put("generationMinCommittedGen", rs.getLong(3));
                if (!rowOk) {
                    problems.add("b3-player-generation-row-mismatch");
                }
            }
        }
        measured.put("playerGenerationRows", generationRows);
        if (generationRows != 1L) {
            problems.add("b3-player-generation-rows!=1");
        }

        // player_asset_gen_reservations: single RESERVED place reservation.
        long lineageRows = 0L;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT actor_uuid, reserved_gen, op_kind, attempt_ref_id,"
                             + " reservation_state, prev_committed_gen"
                             + " FROM player_asset_gen_reservations")) {
            while (rs.next()) {
                lineageRows++;
                boolean rowOk = FUGUBOT1_UUID.equals(rs.getString(1))
                        && rs.getLong(2) == 1L
                        && "PLACE".equals(rs.getString(3))
                        && B3_INTENT_ID.equals(rs.getString(4))
                        && "RESERVED".equals(rs.getString(5))
                        && rs.getLong(6) == 0L;
                measured.put("lineageActorIsFugubot1", FUGUBOT1_UUID.equals(rs.getString(1)));
                measured.put("lineageReservedGen", rs.getLong(2));
                measured.put("lineageOpKind", rs.getString(3) == null ? "" : rs.getString(3));
                measured.put("lineageState", rs.getString(5) == null ? "" : rs.getString(5));
                if (!rowOk) {
                    problems.add("b3-lineage-reservation-row-mismatch");
                }
            }
        }
        measured.put("lineageReservationRows", lineageRows);
        if (lineageRows != 1L) {
            problems.add("b3-lineage-reservation-rows!=1");
        }
    }

    private Path prepareBlocksCopy(Path blocksDb, String destName) throws IOException {
        Path tmpDir = runDir.resolve("verification-tmp");
        Files.createDirectories(tmpDir);
        Path dest = tmpDir.resolve(destName);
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

    private void cleanupVerifierTmp() {
        Path tmpDir = runDir.resolve("verification-tmp");
        try {
            if (Files.isDirectory(tmpDir, LinkOption.NOFOLLOW_LINKS)) {
                try (var stream = Files.list(tmpDir)) {
                    if (stream.findAny().isEmpty()) {
                        Files.deleteIfExists(tmpDir);
                    }
                }
            }
        } catch (IOException ignored) {
            // Best-effort cleanup of verifier-owned temp space.
        }
    }

    // ------------------------------------------------------------------ blocks copy

    private void checkBlocksInspectionCopy() throws IOException {
        Path liveBlocksDb = configPathOrDefault("blocks-db-path", "blocks-db/blocks.db");
        Path copyPath = configPathOrDefault("blocks-db.inspection-copy-path",
                "inspection/blocks-inspection-copy.db");
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean exists = Files.isRegularFile(copyPath, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(copyPath);
        blocksCopyExists = exists;
        if (!exists) {
            measured.put("exists", false);
            measured.put("profile", profile);
            addCheck("blocks-inspection-copy", false,
                    "Blocks inspection copy missing (B1/B2: runner pre-creates before Paper launch;"
                            + " B3: runner creates it after the residual seeder)",
                    measured);
            return;
        }
        blocksCopySize = Files.size(copyPath);
        blocksCopySha256 = sha256Hex(copyPath);
        measured.put("exists", true);
        boolean ok = false;
        String detail;
        Connection conn = null;
        try {
            boolean distinct = !samePathCi(copyPath, liveBlocksDb);
            measured.put("distinctFromLivePath", distinct);
            if (!isNonBlank(blocksCopySetId) || !isNonBlank(blocksCopyGenerationProof)) {
                throw new IllegalStateException("blocks copy set id/generation proof missing in live config");
            }
            // Optional probe-reported blocks copy facts, validated when present.
            boolean probeFactsOk = true;
            Map<String, Object> blocksCopyInfo = probeJson == null ? null
                    : asObject(probeJson.get("blocksInspectionCopy"));
            if (blocksCopyInfo != null) {
                String probeSha = stringField(blocksCopyInfo, "copySha256");
                Long probeSize = longField(blocksCopyInfo, "copySize");
                String probePathText = stringField(blocksCopyInfo, "copyPath");
                if (probeSha != null && !probeSha.equals(blocksCopySha256)) {
                    probeFactsOk = false;
                }
                if (probeSize != null && probeSize.longValue() != blocksCopySize) {
                    probeFactsOk = false;
                }
                if (probePathText != null && !probePathText.isBlank()
                        && !samePathCi(resolvePathText(probePathText), copyPath)) {
                    probeFactsOk = false;
                }
                measured.put("probeBlocksCopyFieldsPresent", true);
            } else {
                measured.put("probeBlocksCopyFieldsPresent", false);
            }
            measured.put("probeBlocksCopyFactsOk", probeFactsOk);
            SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                    blocksCopySetId, blocksCopyGenerationProof, copyPath, null);
            conn = SqliteReadOnlyOpener.openInspectionCopyVerified(bound);
            BlocksSchemaDdl.SchemaInfo info = BlocksSchemaDdl.verifySchema(conn, false);
            boolean countsOk = info.tableCount() == BlocksSchemaDdl.EXPECTED_TABLE_COUNT
                    && info.indexCount() == BlocksSchemaDdl.EXPECTED_INDEX_COUNT
                    && info.triggerCount() == BlocksSchemaDdl.EXPECTED_TRIGGER_COUNT;
            long metaRows = queryLong(conn, "SELECT COUNT(*) FROM schema_meta", -1L);
            boolean unchanged = bound.verifyUnchangedAfterRead();
            measured.put("tableCount", (long) info.tableCount());
            measured.put("indexCount", (long) info.indexCount());
            measured.put("triggerCount", (long) info.triggerCount());
            measured.put("schemaMetaRows", metaRows);
            measured.put("unchangedAfterRead", unchanged);
            ok = distinct && probeFactsOk && countsOk && metaRows == 1L && unchanged;
            detail = ok
                    ? "Blocks inspection copy is a valid read-only schema snapshot bound from live config"
                    : "Blocks inspection copy schema/probe/distinctness mismatch";
        } catch (Throwable ex) {
            detail = "Blocks inspection copy check failed (" + ex.getClass().getSimpleName() + "): "
                    + sanitize(ex.getMessage());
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
        measured.put("blocksInspectionCopySha256", blocksCopySha256);
        measured.put("blocksInspectionCopySize", blocksCopySize);
        addCheck("blocks-inspection-copy", ok, detail, measured);
    }

    // ------------------------------------------------------------------ 8. anchor

    private void checkExternalAnchor() throws IOException {
        Path anchorDir = configPathOrDefault("external-anchor-dir", "external-anchor");
        Path walPath = anchorDir.resolve(ExternalWalStore.WAL_FILE_NAME);
        Path mirrorPath = anchorDir.resolve(ExternalWalStore.MIRROR_FILE_NAME);
        Map<String, Object> measured = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        walEntries.clear();
        snapshotsBySeq.clear();
        inventorySnapshots.clear();
        try {
            boolean walRegular = Files.isRegularFile(walPath, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(walPath);
            boolean mirrorRegular = Files.isRegularFile(mirrorPath, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(mirrorPath);
            measured.put("walRegular", walRegular);
            measured.put("mirrorRegular", mirrorRegular);
            if (!walRegular || !mirrorRegular) {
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

            ExternalWalStore store = new ExternalWalStore(anchorDir, directory -> { });
            List<ExternalWalStore.WalEntry> entries = store.readWalEntriesStrict();
            walEntries.addAll(entries);
            measured.put("walEntryCount", (long) entries.size());
            measured.put("dbCheckpointCount", (long) checkpoints.size());
            if (entries.size() != checkpoints.size()) {
                problems.add("wal/db checkpoint count mismatch");
            }
            Map<Long, CanonicalStateDigest.AnchorCheckpoint> dbBySeq = new TreeMap<>();
            for (CanonicalStateDigest.AnchorCheckpoint row : checkpoints) {
                dbBySeq.put(row.anchorSeq(), row);
            }
            boolean allDbEqual = true;
            for (int i = 0; i < entries.size(); i++) {
                ExternalWalStore.WalEntry entry = entries.get(i);
                var cp = entry.checkpoint();
                if (cp.anchorSeq() != i + 1L || cp.walLineSeq() != i + 1L) {
                    problems.add("wal seq gap at line " + (i + 1));
                }
                if (entry.restoreGen() != 0L) {
                    problems.add("wal restoreGen!=0 at seq=" + cp.anchorSeq());
                }
                CanonicalStateDigest.AnchorCheckpoint dbRow = dbBySeq.get(cp.anchorSeq());
                if (dbRow == null || !cp.storedEquals(dbRow)) {
                    allDbEqual = false;
                    problems.add("wal checkpoint != db row at seq=" + cp.anchorSeq());
                }
            }
            measured.put("allWalDbStoredEquals", allDbEqual);
            boolean mirrorMatches = !entries.isEmpty() && store.readMirrorEntry()
                    .map(m -> m.storedEquals(entries.get(entries.size() - 1))).orElse(false);
            measured.put("mirrorStoredEqualsLast", mirrorMatches);
            if (!mirrorMatches) {
                problems.add("mirror != last wal entry");
            }

            // Referenced snapshots: existence, sha, parsed identity.
            Map<Long, String> shaByBase = new TreeMap<>();
            Map<Long, ExternalWalStore.InventorySnapshot> parsedByBase = new TreeMap<>();
            Set<Long> referencedBases = new TreeSet<>();
            for (ExternalWalStore.WalEntry entry : entries) {
                referencedBases.add(entry.inventoryBaseAnchorSeq());
                String prev = shaByBase.putIfAbsent(entry.inventoryBaseAnchorSeq(),
                        entry.inventorySnapshotManifestSha256());
                if (prev != null && !prev.equals(entry.inventorySnapshotManifestSha256())) {
                    problems.add("snapshot sha inconsistent for base=" + entry.inventoryBaseAnchorSeq());
                }
            }
            for (Long base : referencedBases) {
                Path snapshotPath = anchorDir.resolve(ExternalWalStore.SNAPSHOT_DIR_NAME)
                        .resolve("anchor-" + base + ".json");
                boolean regular = Files.isRegularFile(snapshotPath, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isSymbolicLink(snapshotPath);
                if (!regular) {
                    problems.add("referenced snapshot missing base=" + base);
                    continue;
                }
                String fileSha = sha256Hex(snapshotPath);
                if (!fileSha.equals(shaByBase.get(base))) {
                    problems.add("snapshot file sha mismatch base=" + base);
                }
                try {
                    ExternalWalStore.InventorySnapshot snapshot =
                            ExternalWalStore.parseSnapshotBytes(Files.readAllBytes(snapshotPath));
                    parsedByBase.put(base, snapshot);
                    snapshotsBySeq.put(base, snapshot);
                    boolean identityOk = snapshot.anchorSeq() == base.longValue()
                            && sealedRestoreSetId.equals(snapshot.restoreSetId())
                            && snapshot.restoreGen() == 0L;
                    if (!identityOk) {
                        problems.add("snapshot identity mismatch base=" + base);
                    }
                    Map<String, Object> snapMeasured = new LinkedHashMap<>();
                    snapMeasured.put("seq", base);
                    snapMeasured.put("path", "external-anchor/inventory-snapshots/anchor-" + base + ".json");
                    snapMeasured.put("sha256", fileSha);
                    snapMeasured.put("recordCount", (long) snapshot.records().size());
                    inventorySnapshots.add(snapMeasured);
                } catch (RuntimeException ex) {
                    problems.add("snapshot parse failed base=" + base);
                }
            }
            // No orphan snapshot files beyond the referenced set.
            Set<Long> onDiskBases = new TreeSet<>();
            Path snapshotDir = anchorDir.resolve(ExternalWalStore.SNAPSHOT_DIR_NAME);
            if (Files.isDirectory(snapshotDir, LinkOption.NOFOLLOW_LINKS)) {
                try (var stream = Files.list(snapshotDir)) {
                    for (Path p : stream.toList()) {
                        String name = p.getFileName().toString();
                        if (name.startsWith("anchor-") && name.endsWith(".json")) {
                            try {
                                onDiskBases.add(Long.parseLong(
                                        name.substring("anchor-".length(), name.length() - ".json".length())));
                            } catch (NumberFormatException ignored) {
                                problems.add("unparsable snapshot filename");
                            }
                        }
                    }
                }
            }
            measured.put("referencedSnapshotBases", referencedBases.toString());
            measured.put("onDiskSnapshotBases", onDiskBases.toString());
            if (!onDiskBases.equals(referencedBases)) {
                problems.add("snapshot files on disk != referenced bases");
            }

            var self = store.verifyExternalSelfConsistency();
            measured.put("externalSelfConsistencyOk", self.ok());
            measured.put("externalSelfConsistencyProblems", String.join(";", self.problems()));
            if (!self.ok()) {
                problems.add("external self-consistency failed");
            }
            measured.put("unreferencedSnapshotSeqs", self.unreferencedSnapshotSeqs().toString());
            if (!self.unreferencedSnapshotSeqs().isEmpty()) {
                problems.add("unreferenced snapshots present");
            }
            measured.put("currentRestoreGen", store.currentRestoreGen());
            measured.put("lastSeq", store.lastSeq());
            if (store.currentRestoreGen() != 0L) {
                problems.add("tail restoreGen != 0");
            }
            long expectedLastSeq = checkpoints.isEmpty() ? 0L : checkpoints.get(checkpoints.size() - 1).anchorSeq();
            if (store.lastSeq() != expectedLastSeq) {
                problems.add("tail lastSeq mismatch");
            }

            // Profile entry-count expectations.
            if (isB1 && entries.size() != 1) {
                problems.add("b1 wal entries!=1");
            }
            if (isB3 && entries.size() != 2) {
                problems.add("b3 wal entries!=2");
            }
            if (isB2 && entries.size() < 2) {
                problems.add("b2 wal entries<2");
            }

            // Independent reconstruction of the final inventory.
            finalReconstructedRecords = reconstructFinalRecords(entries, parsedByBase);
            measured.put("finalReconstructedRecordCount", (long) finalReconstructedRecords.size());
            if (!entries.isEmpty()) {
                ExternalWalStore.WalEntry last = entries.get(entries.size() - 1);
                finalAnchorSeq = last.checkpoint().anchorSeq();
                boolean issuing = last.inventoryBaseAnchorSeq() == finalAnchorSeq;
                measured.put("finalEntryIssuing", issuing);
                measured.put("finalInventoryBaseSeq", last.inventoryBaseAnchorSeq());
                if (isB2) {
                    b2InventorySnapshotSeq = last.inventoryBaseAnchorSeq();
                    b2FinalIssuing = issuing;
                }
                Map<IndependentEvidenceArea, String> selfDigests = self.digestsBySeq()
                        .getOrDefault(finalAnchorSeq, Map.of());
                boolean digestMatch = finalCheckpoint != null
                        && Objects.equals(selfDigests.get(IndependentEvidenceArea.CORE),
                                finalCheckpoint.coreIndependentDigest())
                        && Objects.equals(selfDigests.get(IndependentEvidenceArea.WORLD),
                                finalCheckpoint.worldIndependentDigest())
                        && Objects.equals(selfDigests.get(IndependentEvidenceArea.PLAYERS),
                                finalCheckpoint.playersIndependentDigest())
                        && Objects.equals(selfDigests.get(IndependentEvidenceArea.GATEWAY),
                                finalCheckpoint.gatewayIndependentDigest());
                measured.put("reconstructedDigestsMatchFinalCheckpoint", digestMatch);
                if (!digestMatch) {
                    problems.add("reconstructed digests != final checkpoint digests");
                }
            }
        } catch (Throwable ex) {
            problems.add("anchor read failed: " + sanitize(ex.getMessage()));
            measured.put("error", sanitize(ex.getMessage()));
        }
        measured.put("anchorWalSha256", anchorWalSha256);
        measured.put("anchorMirrorSha256", anchorMirrorSha256);
        measured.put("inventorySnapshotCount", (long) inventorySnapshots.size());
        addCheck("external-anchor", problems.isEmpty(),
                problems.isEmpty()
                        ? "external WAL/mirror/snapshots agree with DB checkpoints and self-consistency passes"
                        : "external anchor verification failed: " + String.join(";", problems),
                measured);
    }

    private static List<ExternalWalStore.InventoryRecord> reconstructFinalRecords(
            List<ExternalWalStore.WalEntry> entries,
            Map<Long, ExternalWalStore.InventorySnapshot> snapshotsByBase) {
        Map<IndependentEvidenceArea, TreeMap<String, ExternalWalStore.InventoryRecord>> inventory =
                new EnumMap<>(IndependentEvidenceArea.class);
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            inventory.put(area, new TreeMap<>());
        }
        boolean started = false;
        for (ExternalWalStore.WalEntry entry : entries) {
            long seq = entry.checkpoint().anchorSeq();
            if (entry.inventoryBaseAnchorSeq() == seq) {
                ExternalWalStore.InventorySnapshot snapshot = snapshotsByBase.get(seq);
                if (snapshot == null) {
                    return List.of();
                }
                for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
                    inventory.get(area).clear();
                }
                for (ExternalWalStore.InventoryRecord record : snapshot.records()) {
                    inventory.get(record.area()).put(record.key(), record);
                }
                started = true;
            } else if (!started) {
                return List.of();
            } else {
                String delta = entry.externalInventoryDelta();
                if (delta != null && !delta.isEmpty()) {
                    for (String line : delta.split("\n", -1)) {
                        if (line.isEmpty()) {
                            continue;
                        }
                        if (line.startsWith("A|")) {
                            ExternalWalStore.InventoryRecord record =
                                    ExternalWalStore.InventoryRecord.parseCanonicalLine(line.substring(2));
                            inventory.get(record.area()).put(record.key(), record);
                        } else if (line.startsWith("D|")) {
                            String[] parts = line.split("\\|", -1);
                            if (parts.length == 3) {
                                inventory.get(IndependentEvidenceArea.valueOf(parts[1]))
                                        .remove(parts[2]);
                            }
                        }
                    }
                }
            }
        }
        List<ExternalWalStore.InventoryRecord> out = new ArrayList<>();
        for (IndependentEvidenceArea area : AREA_ORDER) {
            out.addAll(inventory.get(area).values());
        }
        return out;
    }

    // ------------------------------------------------------------------ 9. gateway

    private void checkGateway() throws IOException {
        Path gatewayRoot = configPathOrDefault("gateway-blocks-root", "blocks-root");
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean dirOk = Files.isDirectory(gatewayRoot, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(gatewayRoot);
        measured.put("directoryPresentNonSymlink", dirOk);
        List<String> files = new ArrayList<>();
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
                        files.add(relSlash(p, gatewayRoot));
                    }
                }
            }
        }
        files.sort(null);
        gatewayFileCount = files.size();
        measured.put("symlinkSeen", symlinkSeen);
        measured.put("fileCount", (long) files.size());
        measured.put("files", String.join(",", files));

        if (!isB2) {
            gatewayOk = dirOk && files.isEmpty() && !symlinkSeen;
            addCheck("gateway-blocks-root", gatewayOk,
                    gatewayOk ? "gateway blocks-root contains zero regular files recursively"
                            : "gateway blocks-root missing/symlinked or contains files/symlinks",
                    measured);
            return;
        }

        // B2: exact draft file set on disk.
        List<String> expected = new ArrayList<>();
        for (String sha : b2AssetShas) {
            expected.add("draft/" + b2DraftId + "/" + sha + ".png");
        }
        expected.add("draft/" + b2DraftId + "/meta.properties");
        expected.sort(null);
        boolean exactFiles = dirOk && !symlinkSeen && files.equals(expected);
        measured.put("expectedFiles", String.join(",", expected));
        measured.put("exactDraftFileSetOk", exactFiles);
        List<String> problems = new ArrayList<>();
        if (!exactFiles) {
            problems.add("draft disk file set mismatch");
        }

        // Per-asset production disk probe + reconstructed gateway records.
        List<ExternalWalStore.InventoryRecord> diskRecords = new ArrayList<>();
        boolean probesOk = true;
        for (String sha : b2AssetShas) {
            GatewayDiskProbeEvidence evidence =
                    GatewayDiskFileProbe.draftFile(gatewayRoot, b2DraftId, sha).observe();
            Long dbBytes = b2AssetBytes.get(sha);
            boolean stripOk = (evidence.pngWidth() == 96 && evidence.pngHeight() == 16)
                    || ((evidence.pngHeight() == 16 || evidence.pngHeight() == 32
                            || evidence.pngHeight() == 64)
                            && evidence.pngWidth() == 6 * evidence.pngHeight());
            boolean rowOk = evidence.state() == GatewayDiskProbeState.PRESENT_VERIFIED
                    && sha.equals(evidence.diskSha256())
                    && dbBytes != null && evidence.diskBytes() == dbBytes.longValue()
                    && stripOk
                    && FUGUBOT1_UUID.equals(evidence.metaOwnerUuid())
                    && evidence.metaCreatedEpochSec() != null && evidence.metaCreatedEpochSec() > 0L
                    && evidence.metaExpiresEpochSec() != null && evidence.metaExpiresEpochSec() > 0L
                    && evidence.metaExpiresEpochSec() >= evidence.metaCreatedEpochSec();
            measured.put("diskProbeOk:" + sha.substring(0, 12), rowOk);
            measured.put("diskWidth:" + sha.substring(0, 12), (long) evidence.pngWidth());
            measured.put("diskHeight:" + sha.substring(0, 12), (long) evidence.pngHeight());
            if (!rowOk) {
                probesOk = false;
                problems.add("draft disk probe mismatch sha=" + sha.substring(0, 12)
                        + " state=" + evidence.state());
                continue;
            }
            String value = "v1;bytes=" + evidence.diskBytes()
                    + ";sha256=" + evidence.diskSha256()
                    + ";width=" + evidence.pngWidth()
                    + ";height=" + evidence.pngHeight()
                    + ";owner=" + evidence.metaOwnerUuid()
                    + ";created=" + evidence.metaCreatedEpochSec()
                    + ";expires=" + evidence.metaExpiresEpochSec();
            diskRecords.add(new ExternalWalStore.InventoryRecord(
                    IndependentEvidenceArea.GATEWAY,
                    "draft/" + b2DraftId + "/" + sha, value));
        }
        measured.put("diskProbesOk", probesOk);
        measured.put("diskRecordCount", (long) diskRecords.size());
        gatewayOk = exactFiles && probesOk;
        addCheck("gateway-blocks-root", gatewayOk,
                gatewayOk ? "gateway disk holds exactly the two draft PNGs plus shared meta.properties, probes verified"
                        : "gateway disk verification failed: " + String.join(";", problems),
                measured);

        // The final reconstructed inventory must be exactly the two
        // disk-verified gateway records, and the final checkpoint's
        // gateway digest must recompute from both the records and disk.
        Map<String, Object> snapMeasured = new LinkedHashMap<>();
        List<String> snapProblems = new ArrayList<>();
        boolean recordsOk = finalReconstructedRecords.size() == 2;
        Set<String> recordKeys = new TreeSet<>();
        for (ExternalWalStore.InventoryRecord record : finalReconstructedRecords) {
            recordKeys.add(record.area().name() + "|" + record.key());
            if (record.area() != IndependentEvidenceArea.GATEWAY) {
                recordsOk = false;
            }
        }
        Set<String> expectedKeys = new TreeSet<>();
        for (ExternalWalStore.InventoryRecord record : diskRecords) {
            expectedKeys.add(record.area().name() + "|" + record.key());
        }
        boolean keysMatch = recordKeys.equals(expectedKeys);
        boolean valuesMatch = diskRecords.stream().allMatch(disk -> finalReconstructedRecords.stream()
                .anyMatch(r -> r.area() == disk.area() && r.key().equals(disk.key())
                        && r.value().equals(disk.value())));
        Map<IndependentEvidenceArea, String> diskDigests =
                ExternalWalStore.computeDigests(diskRecords);
        boolean gatewayDigestOk = finalCheckpoint != null
                && diskDigests.get(IndependentEvidenceArea.GATEWAY)
                        .equals(finalCheckpoint.gatewayIndependentDigest())
                && !diskDigests.get(IndependentEvidenceArea.GATEWAY)
                        .equals(emptyDigests.get(IndependentEvidenceArea.GATEWAY));
        boolean otherAreasEmpty = finalCheckpoint != null
                && emptyDigests.get(IndependentEvidenceArea.CORE)
                        .equals(finalCheckpoint.coreIndependentDigest())
                && emptyDigests.get(IndependentEvidenceArea.WORLD)
                        .equals(finalCheckpoint.worldIndependentDigest())
                && emptyDigests.get(IndependentEvidenceArea.PLAYERS)
                        .equals(finalCheckpoint.playersIndependentDigest());
        snapMeasured.put("finalRecordCount", (long) finalReconstructedRecords.size());
        snapMeasured.put("finalRecordKeys", String.join(";", recordKeys));
        snapMeasured.put("recordKeysMatchDisk", keysMatch);
        snapMeasured.put("recordValuesMatchDisk", valuesMatch);
        snapMeasured.put("finalEntryIssuing", b2FinalIssuing);
        snapMeasured.put("inventorySnapshotSeq", b2InventorySnapshotSeq);
        snapMeasured.put("gatewayDigestMatchesDiskRecords", gatewayDigestOk);
        snapMeasured.put("otherAreaDigestsEmpty", otherAreasEmpty);
        if (!b2FinalIssuing) {
            snapProblems.add("B2 final checkpoint is not snapshot-issuing");
        }
        if (!recordsOk || !keysMatch || !valuesMatch) {
            snapProblems.add("final inventory records != two disk-verified gateway records");
        }
        if (!gatewayDigestOk) {
            snapProblems.add("gateway_independent_digest mismatch vs disk records");
        }
        if (!otherAreasEmpty) {
            snapProblems.add("non-gateway final digests are not the empty inventory digests");
        }
        addCheck("b2-gateway-inventory-snapshot", snapProblems.isEmpty(),
                snapProblems.isEmpty()
                        ? "snapshot-issuing final checkpoint inventory is exactly the two gateway draft records matching disk; digests recompute"
                        : "B2 inventory snapshot verification failed: " + String.join(";", snapProblems),
                snapMeasured);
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
        long worldRecords = totalMarkers;
        long playersRecords = datCount - datCleanCount;
        long gatewayRecords = isB2 ? 2L : gatewayFileCount;
        long coreRecords = coreDbOk ? 0L : 1L;
        Map<IndependentEvidenceArea, String> measuredDigests;
        if (isB2) {
            // Independently reconstructed from the verified final records.
            measuredDigests = ExternalWalStore.computeDigests(finalReconstructedRecords);
        } else {
            measuredDigests = ExternalWalStore.computeDigests(List.of());
        }
        boolean checkpointMatches = finalCheckpoint != null
                && measuredDigests.get(IndependentEvidenceArea.CORE)
                        .equals(finalCheckpoint.coreIndependentDigest())
                && measuredDigests.get(IndependentEvidenceArea.WORLD)
                        .equals(finalCheckpoint.worldIndependentDigest())
                && measuredDigests.get(IndependentEvidenceArea.PLAYERS)
                        .equals(finalCheckpoint.playersIndependentDigest())
                && measuredDigests.get(IndependentEvidenceArea.GATEWAY)
                        .equals(finalCheckpoint.gatewayIndependentDigest());
        boolean digestsHex = measuredDigests.values().stream()
                .allMatch(v -> v != null && v.matches(HEX64_PATTERN));
        boolean gatewayRecordsOk = isB2
                ? finalReconstructedRecords.size() == 2 && gatewayOk
                : gatewayRecords == 0L;
        boolean ok = worldScanOk && playersOk && gatewayOk && coreDbOk
                && worldRecords == 0L && playersRecords == 0L && gatewayRecordsOk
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
                ok ? "four-area measured inventory matches the final checkpoint digests"
                        : "measured area inventory/digests mismatch or an upstream area check failed",
                measured);
    }

    // ------------------------------------------------------------------ 11. probe

    private void checkProbeReport() {
        if (isB3 && probeJson == null) {
            Map<String, Object> measured = new LinkedHashMap<>();
            measured.put("applicable", false);
            measured.put("parsed", false);
            measured.put("argSupplied", probeArgSupplied);
            addCheck("probe-report", true,
                    "B3 launches no Paper and produces no baseline probe report; absence is not a failure",
                    measured);
            return;
        }
        String schema = probeJson == null ? null : stringField(probeJson, "schema");
        Boolean completed = probeJson == null ? null : boolField(probeJson, "completed");
        List<Object> errors = probeJson == null ? null : listField(probeJson, "errors");
        Boolean onlineMode = probeJson == null ? null : boolLooseField(probeJson, "onlineMode");
        String paperVersion = probeJson == null ? null : stringField(probeJson, "paperVersion");
        String bukkitVersion = probeJson == null ? null : stringField(probeJson, "bukkitVersion");
        Long dataVersion = probeJson == null ? null : longField(probeJson, "dataVersion");
        Map<String, Object> plugins = probeJson == null ? null : asObject(probeJson.get("plugins"));
        Boolean coreEnabled = plugins == null ? null : boolLooseField(plugins, "fuguCoreEnabled");
        Boolean blocksEnabled = plugins == null ? null : boolLooseField(plugins, "fuguBlocksEnabled");
        Boolean probeEnabled = plugins == null ? null : boolLooseField(plugins, "probeEnabled");
        Map<String, Object> world = probeJson == null ? null : asObject(probeJson.get("world"));
        String worldUuid = world == null ? null : stringField(world, "uuid");
        String worldKey = world == null ? null : stringField(world, "key");
        if (isNonBlank(worldUuid)) {
            verifiedWorldUuid = worldUuid;
        }
        if (isNonBlank(worldKey)) {
            verifiedWorldKey = worldKey;
        }
        String worldFolder = world == null ? null : stringField(world, "folder");
        String worldRoot = world == null ? null : stringField(world, "root");
        Map<String, Object> copyInfo = probeJson == null ? null : asObject(probeJson.get("coreInspectionCopy"));
        boolean copyPresent = copyInfo != null
                && "sqlite-jdbc-backup".equals(stringField(copyInfo, "method"))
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
                && copyPresent
                && (!isB2 || (worldUuid != null && worldUuid.equals(sourceWorldUuid)
                        && worldKey != null && worldKey.equals(sourceWorldKey)));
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
        measured.put("worldKeyPresent", isNonBlank(worldKey));
        measured.put("sourceWorldUuid", sourceWorldUuid);
        measured.put("sourceWorldKey", sourceWorldKey);
        measured.put("probeWorldMatchesSource", !isB2 || (worldUuid != null
                && worldUuid.equals(sourceWorldUuid)
                && worldKey != null && worldKey.equals(sourceWorldKey)));
        measured.put("worldFolderPresent", isNonBlank(worldFolder));
        measured.put("worldRootPresent", isNonBlank(worldRoot));
        measured.put("coreInspectionCopyPresent", copyPresent);
        addCheck("probe-report", ok,
                ok ? "baseline probe report completed on Paper 26.2-87 with all plugins enabled"
                        : "probe report missing/unparseable or header/world/copy facts mismatch",
                measured);
    }

    private static Boolean boolLooseField(Map<String, Object> object, String field) {
        if (object == null) {
            return null;
        }
        Object value = object.get(field);
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof String s) {
            if ("true".equalsIgnoreCase(s.strip())) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(s.strip())) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ 12. wire / seed

    private void checkWireReport() {
        if (isB3) {
            Map<String, Object> measured = new LinkedHashMap<>();
            measured.put("applicable", false);
            measured.put("parsed", wireJson != null);
            measured.put("argSupplied", wireArgSupplied);
            addCheck("wire-report", true,
                    "B3 launches no Paper and runs no wire probe; absence is not a failure",
                    measured);
            return;
        }
        if (isB2) {
            checkWireReportB2();
            return;
        }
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

    private void checkWireReportB2() {
        Boolean completed = wireJson == null ? null : boolField(wireJson, "completed");
        List<Object> errors = wireJson == null ? null : listField(wireJson, "errors");
        String seedMode = findStringDeep(wireJson, "seedMode", "mode", "wireMode");
        String seedDraftId = findStringDeep(wireJson, "seedDraftId", "draftId");
        Boolean draftCreated = findBoolDeep(wireJson, "seedDraftCreated", "draftCreated");
        Boolean generateAccepted = findBoolDeep(wireJson, "seedGenerateAccepted", "generateAccepted");
        Boolean editAccepted = findBoolDeep(wireJson, "seedEditAccepted", "editAccepted");
        List<String> assetShas = findStringListDeep(wireJson,
                "seedGeneratedAssetShas", "generatedAssetShas", "assetShas", "seedAssetShas");
        Boolean quoteReceived = findBoolDeep(wireJson,
                "seedOrderQuoteReceived", "orderQuoteReceived", "quoteReceived");
        String quoteId = findStringDeep(wireJson, "quoteId", "seedQuoteId");
        Long quoteAmount = findLongDeep(wireJson,
                "quoteAmountMinor", "seedQuoteAmountMinor", "amountMinor", "quoteAmount");
        Boolean disconnect = findBoolDeep(wireJson, "disconnectReceived", "disconnect");
        if (disconnect == null && wireJson != null) {
            disconnect = boolField(wireJson, "disconnectReceived");
        }
        boolean assetSetMatchesDb = assetShas != null && !assetShas.isEmpty()
                && new HashSet<>(assetShas).size() == assetShas.size()
                && assetShas.size() >= 2
                && new HashSet<>(assetShas).equals(new HashSet<>(b2AssetShas));
        boolean draftMatches = seedDraftId != null
                && seedDraftId.equals(b2DraftId) && B2_DRAFT_ID.equals(seedDraftId);
        boolean quoteMatches = quoteId != null && !b2QuoteId.isBlank() && quoteId.equals(b2QuoteId);
        boolean ok = wireJson != null
                && Boolean.TRUE.equals(completed)
                && errors != null && errors.isEmpty()
                && "b2-stored-draft".equals(seedMode)
                && draftMatches
                && Boolean.TRUE.equals(draftCreated)
                && Boolean.TRUE.equals(generateAccepted)
                && Boolean.TRUE.equals(editAccepted)
                && assetSetMatchesDb
                && Boolean.TRUE.equals(quoteReceived)
                && quoteMatches
                && quoteAmount != null && quoteAmount > 0L
                && Boolean.FALSE.equals(disconnect);
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("parsed", wireJson != null);
        measured.put("completed", Boolean.TRUE.equals(completed));
        measured.put("errorsEmpty", errors != null && errors.isEmpty());
        measured.put("seedMode", seedMode == null ? "" : seedMode);
        measured.put("seedDraftId", seedDraftId == null ? "" : seedDraftId);
        measured.put("seedDraftIdMatchesDb", seedDraftId != null && seedDraftId.equals(b2DraftId));
        measured.put("seedDraftCreated", Boolean.TRUE.equals(draftCreated));
        measured.put("seedGenerateAccepted", Boolean.TRUE.equals(generateAccepted));
        measured.put("seedEditAccepted", Boolean.TRUE.equals(editAccepted));
        measured.put("seedGeneratedAssetShaCount", assetShas == null ? -1L : (long) assetShas.size());
        measured.put("seedGeneratedAssetShasMatchDb", assetSetMatchesDb);
        measured.put("seedOrderQuoteReceived", Boolean.TRUE.equals(quoteReceived));
        measured.put("quoteIdMatchesDb", quoteMatches);
        measured.put("quoteAmountMinor", quoteAmount == null ? -1L : quoteAmount);
        measured.put("disconnectReceived", disconnect == null ? "missing" : String.valueOf(disconnect));
        addCheck("wire-report", ok,
                ok ? "B2 seed wire completed create/generate/edit/quote; draft, asset shas and quote cross-match the DB"
                        : "B2 seed wire report missing/unparseable or seed/quote facts mismatch",
                measured);
    }

    private void checkSeedReport() {
        if (!isB3) {
            Map<String, Object> measured = new LinkedHashMap<>();
            measured.put("applicable", false);
            measured.put("parsed", seedJson != null);
            measured.put("argSupplied", seedArgSupplied);
            addCheck("seed-report", true,
                    "residual seed report is B3-only; not applicable to " + profile,
                    measured);
            return;
        }
        String schema = seedJson == null ? null : stringField(seedJson, "schema");
        Boolean completed = seedJson == null ? null : boolField(seedJson, "completed");
        List<Object> errors = seedJson == null ? null : listField(seedJson, "errors");
        String boundaryId = findStringDeep(seedJson, "boundaryId");
        String intentId = findStringDeep(seedJson, "intentId");
        String fenceId = findStringDeep(seedJson, "fenceId");
        Long seqBefore = findLongDeep(seedJson, "anchorSeqBefore", "seqBefore", "beforeSeq");
        Long seqAfter = findLongDeep(seedJson, "anchorSeqAfter", "seqAfter", "afterSeq");
        Boolean selfOk = findBoolDeep(seedJson,
                "selfConsistencyOk", "externalSelfConsistencyOk", "selfConsistency");
        String seedWorldUuid = findStringDeep(seedJson, "worldUuid", "worldUUID");
        String seedWorldKey = findStringDeep(seedJson, "worldKey", "dimensionKey");
        boolean seedWorldOk = isNonBlank(seedWorldUuid) && isNonBlank(seedWorldKey)
                && seedWorldUuid.equals(sourceWorldUuid)
                && seedWorldKey.equals(sourceWorldKey);
        if (isNonBlank(seedWorldUuid)) {
            verifiedWorldUuid = seedWorldUuid;
        }
        if (isNonBlank(seedWorldKey)) {
            verifiedWorldKey = seedWorldKey;
        }
        boolean ok = seedJson != null
                && SEED_SCHEMA.equals(schema)
                && Boolean.TRUE.equals(completed)
                && errors != null && errors.isEmpty()
                && B3_BOUNDARY_ID.equals(boundaryId)
                && B3_INTENT_ID.equals(intentId)
                && B3_FENCE_ID.equals(fenceId)
                && Long.valueOf(1L).equals(seqBefore)
                && Long.valueOf(2L).equals(seqAfter)
                && Boolean.TRUE.equals(selfOk)
                && seedWorldOk;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("parsed", seedJson != null);
        measured.put("schema", schema == null ? "" : schema);
        measured.put("completed", Boolean.TRUE.equals(completed));
        measured.put("errorsEmpty", errors != null && errors.isEmpty());
        measured.put("boundaryId", boundaryId == null ? "" : boundaryId);
        measured.put("intentId", intentId == null ? "" : intentId);
        measured.put("fenceId", fenceId == null ? "" : fenceId);
        measured.put("anchorSeqBefore", seqBefore == null ? -1L : seqBefore);
        measured.put("anchorSeqAfter", seqAfter == null ? -1L : seqAfter);
        measured.put("selfConsistencyOk", Boolean.TRUE.equals(selfOk));
        measured.put("seedWorldUuid", seedWorldUuid == null ? "" : seedWorldUuid);
        measured.put("sourceWorldUuid", sourceWorldUuid);
        measured.put("seedWorldUuidMatchesSource",
                seedWorldUuid != null && seedWorldUuid.equals(sourceWorldUuid));
        measured.put("seedWorldKey", seedWorldKey == null ? "" : seedWorldKey);
        measured.put("sourceWorldKey", sourceWorldKey);
        measured.put("seedWorldKeyMatchesSource",
                seedWorldKey != null && seedWorldKey.equals(sourceWorldKey));
        measured.put("seedWorldIdentityOk", seedWorldOk);
        addCheck("seed-report", ok,
                ok ? "B3 residual seeder report binds boundary/intent/fence at seq 1->2 and world identity to the sealed source"
                        : "B3 seed report missing/unparseable or boundary/seq/self-consistency/world facts mismatch",
                measured);
    }

    private static String findStringDeep(Map<String, Object> object, String... aliases) {
        if (object == null) {
            return null;
        }
        for (String alias : aliases) {
            String value = stringField(object, alias);
            if (value != null) {
                return value;
            }
        }
        for (Object value : object.values()) {
            Map<String, Object> nested = asObject(value);
            if (nested != null) {
                String found = findStringDeep(nested, aliases);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static Boolean findBoolDeep(Map<String, Object> object, String... aliases) {
        if (object == null) {
            return null;
        }
        for (String alias : aliases) {
            Boolean value = boolLooseField(object, alias);
            if (value != null) {
                return value;
            }
        }
        for (Object value : object.values()) {
            Map<String, Object> nested = asObject(value);
            if (nested != null) {
                Boolean found = findBoolDeep(nested, aliases);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static Long findLongDeep(Map<String, Object> object, String... aliases) {
        if (object == null) {
            return null;
        }
        for (String alias : aliases) {
            Long value = longField(object, alias);
            if (value != null) {
                return value;
            }
        }
        for (Object value : object.values()) {
            Map<String, Object> nested = asObject(value);
            if (nested != null) {
                Long found = findLongDeep(nested, aliases);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static List<String> findStringListDeep(Map<String, Object> object, String... aliases) {
        if (object == null) {
            return null;
        }
        for (String alias : aliases) {
            List<String> value = stringList(listField(object, alias));
            if (value != null) {
                return value;
            }
        }
        for (Object value : object.values()) {
            Map<String, Object> nested = asObject(value);
            if (nested != null) {
                List<String> found = findStringListDeep(nested, aliases);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ B3 classifier

    private void checkB3Classifier() throws Exception {
        if (!isB3) {
            return;
        }
        Path blocksDb = configPathOrDefault("blocks-db-path", "blocks-db/blocks.db");
        Path anchorDir = configPathOrDefault("external-anchor-dir", "external-anchor");
        Map<String, Object> measured = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Path copyPath = null;
        String shaBefore = blocksDbSha256;
        try {
            if (shaBefore.isBlank()
                    && Files.isRegularFile(blocksDb, LinkOption.NOFOLLOW_LINKS)) {
                shaBefore = sha256Hex(blocksDb);
            }
            copyPath = prepareBlocksCopy(blocksDb, "blocks-classifier-copy.db");
            SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                    "seeded-verify-b3-classifier", "seeded-verify-b3-classifier-v1", copyPath, null);
            ExternalWalStore store = new ExternalWalStore(anchorDir, directory -> { });
            StartupClassifier classifier = new StartupClassifier(store, DEPLOYMENT_ID, CONTROL_EPOCH);
            StartupClassifier.BlocksDbAccess access =
                    StartupClassifier.BlocksDbAccess.inspectionCopy(copyPath, bound);
            StartupClassificationReport report =
                    classifier.classifyDetailed(access, StartupClassifier.Step4Inputs.allReadable()).report();
            step3HaltCode = report.primaryHaltCode().haltCode();
            List<String> observed = report.observedReasons();
            List<String> unobservable = report.unobservableChecks();
            boolean primaryOk = report.primaryHaltCode() == HaltCode.RESIDUAL_UNFINISHED
                    && "HALT-RESIDUAL-UNFINISHED".equals(step3HaltCode);
            boolean boundaryReason = observed.contains("Step3:unfinished-boundary:" + B3_BOUNDARY_ID);
            boolean fenceReason = observed.stream().anyMatch(r ->
                    r.startsWith("Step3:operation_fences.OP_SHORT_TERM:ACTIVE:"));
            boolean intentReason = observed.stream().anyMatch(r ->
                    r.startsWith("Step3:placed_block_intents"));
            boolean lineageReason = observed.stream().anyMatch(r ->
                    r.startsWith("Step3:player_asset_gen_reservations"));
            boolean step4aUnobservable = unobservable.stream().anyMatch(r -> r.contains("Step 4a"));
            boolean step4bcUnobservable = unobservable.stream().anyMatch(r -> r.contains("Step 4b/4c"));
            boolean wrongPrimary = observed.contains(HaltCode.LOCAL_DB_DIGEST_MISMATCH.haltCode())
                    || observed.contains(HaltCode.WAL_CORRUPT_OR_MIRROR_MISMATCH.haltCode())
                    || observed.contains(HaltCode.EXTERNAL_AHEAD.haltCode());
            measured.put("primaryHaltCode", step3HaltCode);
            measured.put("primaryIsResidualUnfinished", primaryOk);
            measured.put("observedReasons", String.join(";", observed));
            measured.put("unobservableChecks", String.join(";", unobservable));
            measured.put("unfinishedBoundaryReasonOk", boundaryReason);
            measured.put("operationFenceReasonOk", fenceReason);
            measured.put("placedIntentReasonOk", intentReason);
            measured.put("lineageReservationReasonOk", lineageReason);
            measured.put("step4aUnobservableOk", step4aUnobservable);
            measured.put("step4bcUnobservableOk", step4bcUnobservable);
            measured.put("wrongStepCodeSeen", wrongPrimary);
            if (!primaryOk) {
                problems.add("primary halt is not RESIDUAL_UNFINISHED");
            }
            if (!boundaryReason) {
                problems.add("unfinished-boundary reason missing");
            }
            if (!fenceReason) {
                problems.add("operation_fences residual reason missing");
            }
            if (!intentReason) {
                problems.add("placed_block_intents residual reason missing");
            }
            if (!lineageReason) {
                problems.add("player_asset_gen_reservations residual reason missing");
            }
            if (!step4aUnobservable || !step4bcUnobservable) {
                problems.add("Step4 unobservable entries missing");
            }
            if (wrongPrimary) {
                problems.add("Step1/2 halt code present instead of Step3");
            }
            boolean originalUnchanged = sha256Hex(blocksDb).equals(shaBefore);
            measured.put("originalBlocksDbUnchanged", originalUnchanged);
            if (!originalUnchanged) {
                problems.add("original blocks db changed across classification");
            }
        } catch (Throwable ex) {
            problems.add("classifier failed (" + ex.getClass().getSimpleName() + "): "
                    + sanitize(ex.getMessage()));
            measured.put("error", sanitize(ex.getMessage()));
        } finally {
            if (copyPath != null) {
                deleteWithSidecars(copyPath);
            }
            cleanupVerifierTmp();
        }
        addCheck("b3-startup-classifier", problems.isEmpty(),
                problems.isEmpty()
                        ? "production StartupClassifier on a read-only copy reaches Step3 HALT-RESIDUAL-UNFINISHED only"
                        : "B3 classifier verification failed: " + String.join(";", problems),
                measured);
    }

    // ------------------------------------------------------------------ 13. paper log

    private void checkPaperLog() throws IOException {
        Map<String, Object> measured = new LinkedHashMap<>();
        if (isB3) {
            measured.put("applicable", false);
            addCheck("paper-log", true,
                    "B3 launches no Paper; paper log gates are not applicable",
                    measured);
            return;
        }
        Path logPath = runDir.resolve("logs").resolve("paper.out.log");
        if (!Files.isRegularFile(logPath, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(logPath)) {
            Path latest = runDir.resolve("logs").resolve("latest.log");
            if (Files.isRegularFile(latest, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(latest)) {
                logPath = latest;
            }
        }
        boolean exists = Files.isRegularFile(logPath, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(logPath);
        if (!exists) {
            measured.put("exists", false);
            addCheck("paper-log", false,
                    "Paper log (logs/paper.out.log or logs/latest.log) missing or not regular non-symlink",
                    measured);
            return;
        }
        paperLogText = Files.readString(logPath, StandardCharsets.UTF_8);
        boolean ranksOk = true;
        StringBuilder rankCounts = new StringBuilder();
        for (int rank = 1; rank <= 7; rank++) {
            long count = countOccurrences(paperLogText, "GATE_PASSED rank=" + rank);
            if (count < 1L) {
                ranksOk = false;
            }
            rankCounts.append(rank).append(":").append(count).append(";");
        }
        long enabledCount = countOccurrences(paperLogText, "gates 1..7 passed");
        long gateFailedCount = countOccurrences(paperLogText, "GATE_FAILED");
        long haltedCount = countOccurrences(paperLogText, "startup HALTED");
        long writerFailCount = countOccurrences(paperLogText, "writer promotion failed");
        long initEmptyCount = countOccurrences(paperLogText, "INIT_EMPTY eligibility");
        long configureAccept = countOccurrences(paperLogText, "CONFIGURE accept");
        long configureReject = countOccurrences(paperLogText, "CONFIGURE reject");
        boolean ok = ranksOk && enabledCount >= 1L
                && gateFailedCount == 0L && haltedCount == 0L && writerFailCount == 0L
                && initEmptyCount == 0L
                && configureAccept >= 1L && configureReject == 0L;
        measured.put("exists", true);
        measured.put("logFile", relSlashOrName(logPath));
        measured.put("gatePassedRankCounts", rankCounts.toString());
        measured.put("enabledGatesLineCount", enabledCount);
        measured.put("gateFailedCount", gateFailedCount);
        measured.put("startupHaltedCount", haltedCount);
        measured.put("writerPromotionFailedCount", writerFailCount);
        measured.put("initEmptyEligibilityCount", initEmptyCount);
        measured.put("configureAcceptCount", configureAccept);
        measured.put("configureRejectCount", configureReject);
        addCheck("paper-log", ok,
                ok ? "Paper log shows gates 1..7 passed, no INIT_EMPTY eligibility line and no halt markers"
                        : "Paper log missing gate/enabled markers or contains a forbidden marker",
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
        Map<String, Object> measured = new LinkedHashMap<>();
        if (observationsJson == null) {
            measured.put("parsed", false);
            measured.put("applicable", !isB3);
            addCheck("observations", isB3,
                    isB3 ? "no runtime observations for B3 (no Paper launched); not required"
                            : "runtime observations missing for a Paper-launched seeded run",
                    measured);
            return;
        }
        String obsProfile = stringField(observationsJson, "profile");
        String obsRunExec = stringField(observationsJson, "runExecutionId");
        if (obsRunExec == null) {
            String obsRunId = stringField(observationsJson, "runId");
            if (obsRunId != null) {
                obsRunExec = obsRunId.startsWith("runexec-") ? obsRunId : "runexec-" + obsRunId;
            }
        }
        String obsConfig = stringField(observationsJson, "configProfileId");
        String obsSealed = stringField(observationsJson, "sealedRestoreSetId");
        String obsWorkDir = stringField(observationsJson, "workDir");
        boolean workDirMatches = false;
        if (obsWorkDir != null && !obsWorkDir.isBlank()) {
            try {
                workDirMatches = samePathCi(Path.of(obsWorkDir).toAbsolutePath().normalize(), runDir);
            } catch (RuntimeException ignored) {
                workDirMatches = false;
            }
        }
        Map<String, Object> obsPorts = asObject(observationsJson.get("ports"));
        boolean portsMatch = obsPorts != null;
        if (obsPorts != null) {
            for (Map.Entry<String, Long> e : initPorts.entrySet()) {
                Object got = obsPorts.get(e.getKey());
                if (!(got instanceof Long) || !e.getValue().equals(got)) {
                    portsMatch = false;
                }
            }
            if (!isB3) {
                for (String key : List.of("paperGame", "worker", "gateway", "mockAi")) {
                    if (!(obsPorts.get(key) instanceof Long)) {
                        portsMatch = false;
                    }
                }
            }
        }
        List<Object> processes = listField(observationsJson, "processes");
        boolean processesOk = true;
        if (processes != null) {
            for (Object item : processes) {
                Map<String, Object> process = asObject(item);
                if (process == null) {
                    processesOk = false;
                    continue;
                }
                Object ended = process.get("endedAtUtc");
                if (ended == null || (ended instanceof String s && s.isBlank())) {
                    processesOk = false;
                }
            }
        }
        boolean listsEmpty = emptyListField(observationsJson, "nonLoopbackListeners")
                && emptyListField(observationsJson, "forbiddenPortListeners")
                && emptyListField(observationsJson, "unexpectedListeners");
        Boolean unified = boolField(observationsJson, "unifiedResourcePackConfigEnabled");
        if (unified == null) {
            unified = boolField(observationsJson, "unifiedResourcePackEnabled");
        }
        boolean identityOk = profile.equals(obsProfile)
                && runExecutionId.equals(obsRunExec) && !runExecutionId.isBlank()
                && configProfileId.equals(obsConfig)
                && sealedRestoreSetId.equals(obsSealed)
                && workDirMatches;
        boolean isolationOk = Boolean.FALSE.equals(boolField(observationsJson, "resourcePackListening"))
                && Boolean.FALSE.equals(unified)
                && Long.valueOf(0L).equals(longField(observationsJson, "externalEgressConnections"))
                && Long.valueOf(0L).equals(longField(observationsJson, "sharedGateway8787Accesses"))
                && Long.valueOf(0L).equals(longField(observationsJson, "realAi28895Accesses"))
                && listsEmpty;
        boolean stopOk;
        if (isB3) {
            // No Paper/processes were launched; stop facts are validated
            // only when the observations file asserts them.
            stopOk = boolField(observationsJson, "allOwnedProcessesStopped") != Boolean.FALSE
                    && boolField(observationsJson, "portsFreed") != Boolean.FALSE;
            measured.put("paperCleanStopAsserted",
                    Boolean.TRUE.equals(boolField(observationsJson, "paperCleanStop")));
        } else {
            stopOk = Boolean.TRUE.equals(boolField(observationsJson, "allOwnedProcessesStopped"))
                    && Boolean.TRUE.equals(boolField(observationsJson, "portsFreed"))
                    && Boolean.TRUE.equals(boolField(observationsJson, "paperCleanStop"));
        }
        boolean ok = identityOk && portsMatch && processesOk && stopOk && isolationOk;
        measured.put("parsed", true);
        measured.put("observationsFile", relSlashOrName(observationsPath));
        measured.put("profile", obsProfile == null ? "" : obsProfile);
        measured.put("runExecutionIdMatches", runExecutionId.equals(obsRunExec));
        measured.put("configProfileIdMatches", configProfileId.equals(obsConfig));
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
        measured.put("processesOk", processesOk);
        measured.put("processCount", processes == null ? -1L : (long) processes.size());
        addCheck("observations", ok,
                ok ? "runtime observations bind this run/ports/config/sealed id with clean stop and zero egress"
                        : "runtime observations identity/stop/isolation/port facts mismatch",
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
        List<Map<String, Object>> scannedJsons = new ArrayList<>();
        scannedJsons.add(sourceJson);
        scannedJsons.add(baseJson);
        scannedJsons.add(initJson);
        scannedJsons.add(p1Json);
        scannedJsons.add(supervisorJson);
        scannedJsons.add(probeJson);
        scannedJsons.add(wireJson);
        scannedJsons.add(seedJson);
        scannedJsons.add(observationsJson);
        for (Map<String, Object> json : scannedJsons) {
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

    private String sealedSchema() {
        if (isB1) {
            return "b233b-seeded-baseline-b1-manifest/v1";
        }
        if (isB2) {
            return "b233b-seeded-baseline-b2-manifest/v1";
        }
        return "b233b-seeded-baseline-b3-manifest/v1";
    }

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
                "seeded baseline image copied with per-file hash verification", sealedMeasured);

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
        if (isB3) {
            Path inspection = runDir.resolve("inspection");
            if (Files.isDirectory(inspection, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(inspection)) {
                collectTree(runDir, files, directories, "inspection");
            }
        } else {
            collectTree(runDir, files, directories, "inspection");
        }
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

    /**
     * World identity for the sealed manifest top level. B1/B2 take it from
     * the verified probe report world block; B3 (no Paper/probe) takes the
     * UUID from the verified DB cell row and falls back to the seed report.
     */
    private String manifestWorldUuid() {
        if (isNonBlank(verifiedWorldUuid)) {
            return verifiedWorldUuid;
        }
        String fromSeed = findStringDeep(seedJson, "worldUuid", "worldUUID");
        if (isNonBlank(fromSeed)) {
            return fromSeed;
        }
        if (isNonBlank(sourceWorldUuid)) {
            return sourceWorldUuid;
        }
        Map<String, Object> world = probeJson == null ? null : asObject(probeJson.get("world"));
        String fromProbe = world == null ? null : stringField(world, "uuid");
        return fromProbe == null ? "" : fromProbe;
    }

    private String manifestWorldKey() {
        if (isNonBlank(verifiedWorldKey)) {
            return verifiedWorldKey;
        }
        String fromSeed = findStringDeep(seedJson, "worldKey", "dimensionKey");
        if (isNonBlank(fromSeed)) {
            return fromSeed;
        }
        if (isNonBlank(sourceWorldKey)) {
            return sourceWorldKey;
        }
        Map<String, Object> world = probeJson == null ? null : asObject(probeJson.get("world"));
        String fromProbe = world == null ? null : stringField(world, "key");
        return fromProbe == null ? "" : fromProbe;
    }

    private Map<String, Object> sealedManifestObject(SealedPlan plan) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schema", sealedSchema());
        manifest.put("profile", profile);
        manifest.put("configProfileId", configProfileId);
        manifest.put("runExecutionId", runExecutionId);
        manifest.put("sealedRestoreSetId", sealedRestoreSetId);
        manifest.put("initMode", "EXISTING_HISTORY");
        manifest.put("sourceProfile", sourceJson == null ? "" : stringField(sourceJson, "profile"));
        manifest.put("sourceSealedManifestSha256", sourceManifestSha256);
        manifest.put("sourceSealedImageSha256", sourceImageDigest);
        manifest.put("sourceRunExecutionId", sourceRunExecutionId);
        manifest.put("sourceWorldUuid", sourceWorldUuid);
        manifest.put("sourceWorldKey", sourceWorldKey);
        manifest.put("anchorSeq", finalAnchorSeq < 0L ? 0L : finalAnchorSeq);
        manifest.put("boundaryPhase", finalCheckpoint == null ? "" : finalCheckpoint.boundaryPhase());
        manifest.put("anchorBoundaryId", finalCheckpoint == null ? "" : finalCheckpoint.boundaryId());
        manifest.put("anchorWalSha256", anchorWalSha256);
        manifest.put("anchorMirrorSha256", anchorMirrorSha256);
        manifest.put("inventorySnapshots", new ArrayList<>(inventorySnapshots));
        manifest.put("blocksDbSha256", blocksDbSha256);
        manifest.put("coreDbSha256", coreDbSha256);
        manifest.put("coreInspectionCopySha256", coreCopySha256);
        manifest.put("blocksInspectionCopySha256", blocksCopySha256);
        manifest.put("areaDigests", digestsObject(areaDigests));
        manifest.put("sealedImageRoot", sealedDirField.toString());
        manifest.put("worldUuid", manifestWorldUuid());
        manifest.put("worldKey", manifestWorldKey());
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
        if (isB2) {
            manifest.put("b2DraftId", b2DraftId);
            manifest.put("b2AssetShas", new ArrayList<>(b2AssetShas));
            manifest.put("b2InventorySnapshotSeq", b2InventorySnapshotSeq);
            manifest.put("b2FinalEntryIssuing", b2FinalIssuing);
        }
        if (isB3) {
            manifest.put("b3BoundaryId", B3_BOUNDARY_ID);
            manifest.put("b3IntentId", B3_INTENT_ID);
            manifest.put("b3FenceId", B3_FENCE_ID);
            manifest.put("step3HaltCode", step3HaltCode);
        }
        return manifest;
    }

    private Map<String, Object> evidenceObject(SealedPlan plan) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("runExecutionId", runExecutionId);
        evidence.put("profile", profile);
        evidence.put("originalWrites", 0L);
        evidence.put("coreControlContractUpdatesOnCopy", 0L);
        evidence.put("corePostRunBusinessCounts", new LinkedHashMap<>(corePostRunBusinessCounts));
        evidence.put("coreOperationCount", coreOperationCount);
        evidence.put("corePostingCount", corePostingCount);
        evidence.put("allOwnedProcessesStopped", true);
        evidence.put("resourcePackListening", false);
        evidence.put("externalEgressConnections", 0L);
        evidence.put("sharedGateway8787Accesses", 0L);
        evidence.put("realAi28895Accesses", 0L);
        evidence.put("layer1ConfigProfileId", configProfileId);
        evidence.put("configProfileId", configProfileId);
        evidence.put("unifiedResourcePackConfigEnabled", false);
        evidence.put("sealedRestoreSetId", sealedRestoreSetId);
        evidence.put("initMode", "EXISTING_HISTORY");
        evidence.put("sourceSealedManifestSha256", sourceManifestSha256);
        evidence.put("sourceRunExecutionId", sourceRunExecutionId);
        evidence.put("sourceWorldUuid", sourceWorldUuid);
        evidence.put("sourceWorldKey", sourceWorldKey);
        evidence.put("anchorSeq", finalAnchorSeq < 0L ? 0L : finalAnchorSeq);
        evidence.put("boundaryPhase", finalCheckpoint == null ? "" : finalCheckpoint.boundaryPhase());
        evidence.put("probes", checksAsObjects());
        evidence.put("areaDigests", digestsObject(areaDigests));
        evidence.put("evidenceFiles", evidenceFiles());
        evidence.put("coreDbSha256", coreDbSha256);
        evidence.put("coreInspectionCopySha256", coreCopySha256);
        evidence.put("blocksDbSha256", blocksDbSha256);
        evidence.put("blocksInspectionCopySha256", blocksCopySha256);
        evidence.put("anchorWalSha256", anchorWalSha256);
        evidence.put("anchorMirrorSha256", anchorMirrorSha256);
        evidence.put("inventorySnapshots", new ArrayList<>(inventorySnapshots));
        evidence.put("sealedImageFileCount", (long) plan.files().size());
        evidence.put("worldUuid", manifestWorldUuid());
        evidence.put("worldKey", manifestWorldKey());
        if (isB2) {
            evidence.put("b2DraftId", b2DraftId);
            evidence.put("b2AssetShas", new ArrayList<>(b2AssetShas));
            evidence.put("b2QuoteId", b2QuoteId);
            evidence.put("b2InventorySnapshotSeq", b2InventorySnapshotSeq);
        }
        if (isB3) {
            evidence.put("b3BoundaryId", B3_BOUNDARY_ID);
            evidence.put("b3IntentId", B3_INTENT_ID);
            evidence.put("b3FenceId", B3_FENCE_ID);
            evidence.put("step3HaltCode", step3HaltCode);
            evidence.put("paperLaunched", false);
        }
        return evidence;
    }

    private List<Object> evidenceFiles() {
        Map<String, String> byRel = new TreeMap<>();
        List<Path> candidates = new ArrayList<>();
        candidates.add(baseManifestPath);
        candidates.add(initManifestPath);
        candidates.add(p1ProofPath);
        candidates.add(supervisorReportPath);
        candidates.add(sourceManifestPath);
        candidates.add(probeReportPath);
        candidates.add(wireReportPath);
        candidates.add(seedReportPath);
        if (observationsPath != null) {
            candidates.add(observationsPath);
        }
        candidates.add(runDir.resolve("controller").resolve("desired-state.json"));
        candidates.add(runDir.resolve("plugins").resolve("FuguCore").resolve("config.yml"));
        candidates.add(runDir.resolve("plugins").resolve("FuguBlocks").resolve("config.yml"));
        candidates.add(runDir.resolve("plugins").resolve("FuguCore").resolve("fugu-core.db"));
        candidates.add(runDir.resolve("blocks-db").resolve("blocks.db"));
        candidates.add(runDir.resolve("external-anchor").resolve(ExternalWalStore.WAL_FILE_NAME));
        candidates.add(runDir.resolve("external-anchor").resolve(ExternalWalStore.MIRROR_FILE_NAME));
        for (Map<String, Object> snapshot : inventorySnapshots) {
            Object pathValue = snapshot.get("path");
            if (pathValue instanceof String p) {
                candidates.add(runDir.resolve(p));
            }
        }
        Path coreCopyPath = configPathOrDefault("core-db.inspection-copy-path",
                "inspection/fugu-core-inspection.db");
        candidates.add(coreCopyPath);
        Path blocksCopyPath = configPathOrDefault("blocks-db.inspection-copy-path",
                "inspection/blocks-inspection-copy.db");
        candidates.add(blocksCopyPath);
        candidates.add(runDir.resolve("logs").resolve("paper.out.log"));
        candidates.add(runDir.resolve("logs").resolve("latest.log"));
        Path supervisorLog = findSupervisorLog();
        if (supervisorLog != null) {
            candidates.add(supervisorLog);
        }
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
        report.put("profile", profile);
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
        if (dir == null || child == null) {
            return false;
        }
        String dirText = dir.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
        String childText = child.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
        return childText.equals(dirText) || childText.startsWith(dirText + "\\")
                || childText.startsWith(dirText + "/");
    }

    private String relSlash(Path path) {
        return relSlash(path, runDir);
    }

    private static String relSlash(Path path, Path base) {
        Path normalized = path.toAbsolutePath().normalize();
        Path rel = base.toAbsolutePath().normalize().relativize(normalized);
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
        if (!isInsideCi(runDir, sealedDirField) || samePathCi(runDir, sealedDirField)) {
            return;
        }
        if (sourceImageDir != null && isInsideCi(sourceImageDir, sealedDirField)) {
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
        String prefix = file.getFileName() == null ? "seeded-baseline-verifier" : file.getFileName().toString();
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
                case 'b' -> '\b';
                case 'f' -> '\f';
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
                throw new JsonParseException("truncated unicode escape at offset " + pos);
            }
            String hex = text.substring(pos, pos + 4);
            pos += 4;
            try {
                return (char) Integer.parseInt(hex, 16);
            } catch (NumberFormatException ex) {
                throw new JsonParseException("invalid unicode escape at offset " + pos);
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
                if (!atEnd() && (text.charAt(pos) == '-' || text.charAt(pos) == '+')) {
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
                throw new JsonParseException("JSON number out of range at offset " + pos);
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
