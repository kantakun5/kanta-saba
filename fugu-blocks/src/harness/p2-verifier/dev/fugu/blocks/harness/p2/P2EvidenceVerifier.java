package dev.fugu.blocks.harness.p2;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lane V independent evidence verifier for B-233b P2 runtime-fault cases
 * (plan B-233b-P2-RUNTIME-FAULTS-RUN sections 2.5/3/4, lane P2-C2).
 *
 * <p>Runs after Paper has cleanly stopped, against one isolated work dir.
 * Every verdict is recomputed from primary sources: the three-layer
 * manifests and P1 proof, the sealed B1/B2 source image files, layer-1
 * before/after snapshots, runtime observations, effective config, Paper
 * logs, the wire-client / probe / contract reports, and an independent
 * read-only copy of the live {@code blocks.db} together with the external
 * anchor WAL/mirror/snapshots. Probe- or wire-reported PASS words alone are
 * never trusted: case-specific disk facts are re-queried from SQLite and
 * re-hashed from files. No credential-shaped material and no live config
 * secret value is ever emitted; secret values from the live configs are
 * held in memory only to prove they do not leak into scanned evidence.
 * JSON is strict (duplicate keys / trailing data rejected); outputs are
 * UTF-8 without BOM, written via a temp file plus atomic rename.
 */
public final class P2EvidenceVerifier {

    private static final String REPORT_SCHEMA = "b233b-p2-verification-report/v1";
    private static final String EVIDENCE_SCHEMA = "b233b-p2-run-evidence/v1";
    private static final String EXPECTED_CONFIG_PROFILE_ID =
            "2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98";
    private static final String EXPECTED_P1_PROOF_SHA256 =
            "46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2";
    private static final String EXPECTED_SEALED_RESTORE_SET_ID =
            "sealed-8ef40dd34703eb74d42a2910f7834f03";
    private static final String EXPECTED_BLOCKS_SCHEMA_SHA256 =
            "f4b41fd64e14cf327d2185cb59cb11adb75d7895d07892d884c3a974117bc799";
    private static final String BASE_SCHEMA = "b233b-layer1-base-manifest/v1";
    private static final String P1_PROOF_SCHEMA = "b233b-p1-preflight-proof/v1";
    private static final String B1_SCHEMA = "b233b-seeded-baseline-b1-manifest/v1";
    private static final String B2_SCHEMA = "b233b-seeded-baseline-b2-manifest/v1";
    private static final String B1_PROFILE = "BASELINE-EXISTING-ANCHOR";
    private static final String B2_PROFILE = "SEEDED-STORED-DRAFT-SNAPSHOT";
    private static final String B2_DRAFT_ID = "draft-b2-seed-create-1";
    private static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern SEALED_ID = Pattern.compile("^sealed-[0-9a-f]{32}$");
    private static final Set<String> CASE_IDS = Set.of(
            "P2-01-ANCHOR", "P2-01B-ANCHOR-ORPHAN", "P2-02-BASE-GUARD", "P2-03-RUNTIME-GATE",
            "P2-06-PHYSICAL", "P2-07-FAILURE-CLASSES", "P2-07B-LOCAL-UNKNOWN", "P2-08-PLAYER-R01",
            "P2-09-BREAK-R04", "P2-N01-CHUNK-SYNC", "P2-CONTRACT");
    private static final Set<String> CONTRACT_REQUIRED_IDS = Set.of(
            "VEC1", "VEC2", "VEC3", "VEC4", "VEC5", "VEC4_23_24", "DDL24_TABLES", "TRIGGERS2",
            "SHORT_FENCE", "PLACE16", "SAVE_ANOMALIES", "CORE_V1_SCHEMA", "CORE_PAYLOAD_HASH",
            "ANCHOR_RECAPTURE", "ANCHOR_UNREADABLE", "FAILURE_REAL_STATE", "CHECKPOINT_23_24");
    private static final List<String> ENTRY_KEYS = List.of(
            "anchorSeq", "walLineSeq", "boundaryId", "boundaryStepSeq", "boundaryPhase",
            "boundaryOutcome", "boundaryDomain", "boundaryRefId", "deploymentId", "controlEpoch",
            "restoreSetId", "restoreManifestSha256", "supersedesRestoreSetId", "supersedesAnchorSeq",
            "restoredFromLocalSeq", "schemaVersion", "canonicalStateDigest", "eventChainDigest",
            "prevChainDigest", "coreIndependentDigest", "worldIndependentDigest",
            "playersIndependentDigest", "gatewayIndependentDigest", "createdEpochMs",
            "inventoryBaseAnchorSeq", "inventorySnapshotManifestSha256", "restoreGen",
            "externalInventoryDelta");
    private static final String[][] CHECKPOINT_COLS = {
            {"anchorSeq", "anchor_seq"}, {"walLineSeq", "wal_line_seq"}, {"boundaryId", "boundary_id"},
            {"boundaryStepSeq", "boundary_step_seq"}, {"boundaryPhase", "boundary_phase"},
            {"boundaryOutcome", "boundary_outcome"}, {"boundaryDomain", "boundary_domain"},
            {"boundaryRefId", "boundary_ref_id"}, {"deploymentId", "deployment_id"},
            {"controlEpoch", "control_epoch"}, {"restoreSetId", "restore_set_id"},
            {"restoreManifestSha256", "restore_manifest_sha256"},
            {"supersedesRestoreSetId", "supersedes_restore_set_id"},
            {"supersedesAnchorSeq", "supersedes_anchor_seq"},
            {"restoredFromLocalSeq", "restored_from_local_seq"}, {"schemaVersion", "schema_version"},
            {"canonicalStateDigest", "canonical_state_digest"}, {"eventChainDigest", "event_chain_digest"},
            {"prevChainDigest", "prev_chain_digest"}, {"coreIndependentDigest", "core_independent_digest"},
            {"worldIndependentDigest", "world_independent_digest"},
            {"playersIndependentDigest", "players_independent_digest"},
            {"gatewayIndependentDigest", "gateway_independent_digest"}, {"createdEpochMs", "created_epoch_ms"}};
    private static final List<String> BLOCKS_TABLES = List.of(
            "schema_meta", "player_asset_generations", "player_asset_gen_reservations",
            "world_texture_assets", "block_defs", "block_scripts", "block_drafts",
            "generation_requests", "draft_assets", "placed_blocks", "chunk_sync_meta",
            "placed_block_intents", "intent_cells", "cell_reservations", "drop_ledger",
            "break_script_audit", "active_redstone_pulses", "block_quotes", "block_orders",
            "block_order_events", "operation_fences", "asset_attempts", "world_asset_uses",
            "integrity_checkpoints");
    private static final Pattern[] SECRET_SHAPE_PATTERNS = {
            Pattern.compile("(?i)bearer\\s+\\S+"),
            Pattern.compile("(?i)authorization\\s*[:=]"),
            Pattern.compile("(?i)api[-_]?key\\s*[:=]"),
            Pattern.compile("(?i)https?://[^\\s\"']*webhook[^\\s\"']*"),
            Pattern.compile("(?i)(?<![a-z0-9])sk-[a-z0-9_-]{8,}"),
            Pattern.compile("(?i)(worker-secret|gateway-media-secret|texture-token-master-secret|hmac-secret)\\s*[:=]\\s*\\S+")};
    private static final Pattern GATES_PASSED = Pattern.compile(
            "enabled:\\s*gates\\s+1\\.\\.7\\s+passed=\\[?\\s*1\\s*,\\s*2\\s*,\\s*3\\s*,\\s*4\\s*,\\s*5\\s*,\\s*6\\s*,\\s*7\\s*\\]?\\s+mapSpiRegistered=false");
    private static final Pattern ANCHOR_FILE_NAME = Pattern.compile("anchor-(\\d+)\\.json");

    private static final class CheckRec {
        private final String id;
        private boolean passed;
        private String detail;
        private final Map<String, Object> observed;

        CheckRec(String id, boolean passed, String detail, Map<String, Object> observed) {
            this.id = id;
            this.passed = passed;
            this.detail = detail;
            this.observed = observed == null ? new LinkedHashMap<>() : observed;
        }
    }

    private record SourceFileEnt(String rel, long size, String sha256) {}

    private final Map<String, String> opts;
    private final String caseId;
    private final Path runDir;
    private final Path sourceImageDir;
    private final Path sourceManifestPath;
    private final Path baseManifestPath;
    private final Path initManifestPath;
    private final Path p2ToolsPath;
    private final Path effectiveConfigPath;
    private final Path observationsPath;
    private final Path probeResultPath;
    private final List<Path> wirePaths;
    private final Path paperOutLogPath;
    private final Path paperLatestLogPath;
    private final Path layer1BeforePath;
    private final Path layer1AfterPath;
    private final Path contractReportPath;
    private final Path v1SqlPath;
    private final Path p1ProofPath;
    private final Path outReport;
    private final Path outEvidence;
    private final boolean outputEscaped;

    private final List<CheckRec> checks = new ArrayList<>();
    private final List<String> secretValues = new ArrayList<>();
    private final Map<String, String> inputRawText = new LinkedHashMap<>();
    private final List<String> inputParseFailures = new ArrayList<>();

    private Map<String, Object> sourceJson;
    private Map<String, Object> baseJson;
    private Map<String, Object> initJson;
    private Map<String, Object> p1Json;
    private Map<String, Object> toolsJson;
    private Map<String, Object> effectiveJson;
    private Map<String, Object> observationsJson;
    private Map<String, Object> probeJson;
    private Map<String, Object> contractJson;
    private Map<String, Object> layer1BeforeJson;
    private Map<String, Object> layer1AfterJson;
    private final List<Map<String, Object>> wireJsons = new ArrayList<>();

    private String runId = "";
    private String runExecutionId = "";
    private String configProfileId = "";
    private String sealedRestoreSetId = "";
    private String sourceRunExecutionId = "";
    private String sourceManifestSha256 = "";
    private String baseManifestSha256 = "";
    private String initManifestSha256 = "";
    private String p1ProofSha256 = "";
    private final List<SourceFileEnt> sourceFiles = new ArrayList<>();
    private long sourceFilesVerifiedStart = -1L;
    private final Map<String, String> layer1BeforeMap = new LinkedHashMap<>();
    private final Map<String, Long> layer1BeforeSizes = new LinkedHashMap<>();
    private final Map<String, String> layer1AfterMap = new LinkedHashMap<>();
    private final Map<String, Long> layer1AfterSizes = new LinkedHashMap<>();
    private String layer1BeforeSha256 = "";
    private String layer1AfterSha256 = "";
    private String paperLogText = "";
    private String probeRawText = "";
    private boolean contractFactsOk;
    private boolean contractFactsComputed;

    // Live DB / anchor facts (filled by loadDbAndAnchor).
    private boolean dbLoaded;
    private String dbLoadError = "";
    private Path liveDbPath;
    private Path anchorDir;
    private Path gatewayRootPath;
    private String liveDbSha256 = "";
    private long liveDbSize = -1L;
    private boolean liveDbWalPresent;
    private boolean liveDbShmPresent;
    private String walSha256 = "";
    private String mirrorSha256 = "";
    private final List<Map<String, Object>> walEntries = new ArrayList<>();
    private Map<String, Object> mirrorEntry;
    private final Set<Long> referencedBases = new TreeSet<>();
    private final Map<Long, String> snapshotShaByBase = new TreeMap<>();
    private final Map<Long, Path> snapshotFilesBySeq = new TreeMap<>();
    private final Map<Long, Map<String, Object>> snapshotsParsed = new TreeMap<>();
    private final Set<Long> missingReferenced = new TreeSet<>();
    private final Set<Long> orphanSnapshotSeqs = new TreeSet<>();
    private final Map<String, Long> dbTableCounts = new LinkedHashMap<>();
    private final List<Map<String, Object>> dbCheckpoints = new ArrayList<>();
    private final List<Map<String, Object>> dbIntents = new ArrayList<>();
    private final Map<String, List<String>> dbIntentCells = new LinkedHashMap<>();
    private final Map<String, Long> dbReservationsByIntent = new HashMap<>();
    private final Map<String, Long> dbReservationsByBoundary = new HashMap<>();
    private final List<Map<String, Object>> dbGenReservations = new ArrayList<>();
    private final List<Map<String, Object>> dbGenerations = new ArrayList<>();
    private final List<Map<String, Object>> dbFences = new ArrayList<>();
    private final List<Map<String, Object>> dbPulses = new ArrayList<>();
    private final List<Map<String, Object>> dbDraftAssetsB2 = new ArrayList<>();
    private final Map<String, Long> dbDropStatuses = new LinkedHashMap<>();
    private final Map<String, Long> dbBreakStatuses = new LinkedHashMap<>();
    private final Map<String, Long> dbAttemptsByPhase = new LinkedHashMap<>();
    private final Map<String, Long> dbPlacedByCellState = new LinkedHashMap<>();
    private long dbDefsDeletedCount;
    private long dbSchemaTableCount = -1L;
    private long dbSchemaIndexCount = -1L;
    private long dbSchemaTriggerCount = -1L;
    private String dbSchemaMetaSha = "";
    private long dbSchemaMetaVersion = -1L;
    private String dbIntegrity = "";
    private long dbCheckpointCount;

    // Source DB / anchor baseline facts.
    private boolean sourceDbLoaded;
    private long sourceDbCheckpointCount = -1L;
    private final Map<String, Long> sourceTableCounts = new LinkedHashMap<>();
    private long sourceWalLineCount = -1L;
    private String sourceWalSha256 = "";
    private String sourceMirrorSha256 = "";
    private final Set<Long> sourceSnapshotSeqs = new TreeSet<>();

    private Map<String, Object> toolFacts = new LinkedHashMap<>();
    private boolean toolsOk;
    private Map<String, Object> caseFacts = new LinkedHashMap<>();

    private P2EvidenceVerifier(Map<String, String> opts, boolean escaped,
                               Path outReport, Path outEvidence) {
        this.opts = opts;
        this.outputEscaped = escaped;
        this.outReport = outReport;
        this.outEvidence = outEvidence;
        this.caseId = Objects.requireNonNullElse(opts.get("--case"), "").strip();
        this.runDir = Path.of(opts.get("--run-dir")).toAbsolutePath().normalize();
        this.sourceImageDir = resolveInput(opts.get("--source-image-dir"));
        this.sourceManifestPath = resolveInput(opts.get("--source-manifest"));
        this.baseManifestPath = resolveInput(opts.get("--base-manifest"));
        this.initManifestPath = resolveInput(opts.get("--init-manifest"));
        this.p2ToolsPath = resolveInput(opts.get("--p2-tools"));
        this.effectiveConfigPath = resolveInput(opts.get("--effective-config"));
        this.observationsPath = resolveInput(opts.get("--runtime-observations"));
        this.probeResultPath = resolveInput(opts.get("--probe-result"));
        List<Path> wires = new ArrayList<>();
        wires.add(resolveInput(opts.get("--wire-report")));
        if (opts.containsKey("--wire-report2")) {
            wires.add(resolveInput(opts.get("--wire-report2")));
        }
        if (opts.containsKey("--wire-report3")) {
            wires.add(resolveInput(opts.get("--wire-report3")));
        }
        this.wirePaths = wires;
        this.paperOutLogPath = resolveInput(opts.get("--paper-out-log"));
        this.paperLatestLogPath = resolveInput(opts.get("--paper-latest-log"));
        this.layer1BeforePath = resolveInput(opts.get("--layer1-before"));
        this.layer1AfterPath = resolveInput(opts.get("--layer1-after"));
        this.contractReportPath = opts.containsKey("--contract-report")
                ? resolveInput(opts.get("--contract-report")) : null;
        this.v1SqlPath = opts.containsKey("--v1-sql") ? resolveInput(opts.get("--v1-sql")) : null;
        this.p1ProofPath = opts.containsKey("--p1-proof")
                ? resolveInput(opts.get("--p1-proof")) : runDir.resolve("p1-preflight-proof.json");
    }

    public static void main(String[] args) {
        int exit;
        try {
            exit = run733(args);
        } catch (UsageException ex) {
            System.err.println("P2EvidenceVerifier usage error: " + ex.getMessage());
            exit = 2;
        } catch (Throwable ex) {
            System.err.println("P2EvidenceVerifier fatal: " + ex.toString());
            exit = 1;
        }
        System.exit(exit);
    }

    private static final class UsageException extends RuntimeException {
        UsageException(String m) { super(m); }
    }

    private static int run733(String[] args) {
        Map<String, String> opts;
        try {
            opts = parseArgs(args);
        } catch (UsageException ex) {
            tryWriteUsageReport(args, ex.getMessage());
            throw ex;
        }
        List<String> required = List.of("--case", "--run-dir", "--source-image-dir", "--source-manifest",
                "--base-manifest", "--init-manifest", "--p2-tools", "--effective-config",
                "--runtime-observations", "--probe-result", "--wire-report", "--paper-out-log",
                "--paper-latest-log", "--layer1-before", "--layer1-after", "--out-report", "--out-evidence");
        for (String req : required) {
            if (!opts.containsKey(req) || opts.get(req).isBlank()) {
                tryWriteUsageReport(args, req + " is required");
                throw new UsageException(req + " is required");
            }
        }
        Path runDir = Path.of(opts.get("--run-dir")).toAbsolutePath().normalize();
        boolean[] escaped = {false};
        Path outReport = resolveOut(runDir, opts.get("--out-report"), "p2-verification-report.json", escaped);
        Path outEvidence = resolveOut(runDir, opts.get("--out-evidence"), "run-evidence.json", escaped);
        P2EvidenceVerifier verifier = new P2EvidenceVerifier(opts, escaped[0], outReport, outEvidence);
        return verifier.execute();
    }

    private static Map<String, String> parseArgs(String[] args) {
        Set<String> known = Set.of("--case", "--run-dir", "--source-image-dir", "--source-manifest",
                "--base-manifest", "--init-manifest", "--p2-tools", "--effective-config",
                "--runtime-observations", "--probe-result", "--wire-report", "--wire-report2",
                "--wire-report3", "--paper-out-log", "--paper-latest-log", "--layer1-before",
                "--layer1-after", "--contract-report", "--v1-sql", "--p1-proof",
                "--out-report", "--out-evidence");
        Map<String, String> opts = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--help") || arg.equals("-h")) {
                System.out.println("usage: P2EvidenceVerifier --case <CaseId> --run-dir <WorkDir>"
                        + " --source-image-dir <dir> --source-manifest <json> --base-manifest <json>"
                        + " --init-manifest <json> --p2-tools <json> --effective-config <json>"
                        + " --runtime-observations <json> --probe-result <json> --wire-report <json>"
                        + " [--wire-report2 <json> --wire-report3 <json>] --paper-out-log <json-log>"
                        + " --paper-latest-log <json-log> --layer1-before <json> --layer1-after <json>"
                        + " [--contract-report <json>] [--v1-sql <sql>]"
                        + " --out-report <json> --out-evidence <json>");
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

    private static void tryWriteUsageReport(String[] args, String message) {
        try {
            String runDirArg = null;
            String outArg = null;
            String caseArg = "";
            for (int i = 0; i + 1 < args.length; i++) {
                if (args[i].equals("--run-dir")) {
                    runDirArg = args[i + 1];
                } else if (args[i].equals("--out-report")) {
                    outArg = args[i + 1];
                } else if (args[i].equals("--case")) {
                    caseArg = args[i + 1];
                }
            }
            if (runDirArg == null || runDirArg.isBlank()) {
                return;
            }
            Path runDir = Path.of(runDirArg).toAbsolutePath().normalize();
            boolean[] escaped = {false};
            Path out = resolveOut(runDir, outArg, "p2-verification-report.json", escaped);
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("id", "usage");
            check.put("passed", false);
            check.put("detail", sanitizeStatic(message));
            check.put("observed", new LinkedHashMap<>());
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", REPORT_SCHEMA);
            report.put("caseId", caseArg);
            report.put("runId", "");
            report.put("runExecutionId", "");
            report.put("configProfileId", "");
            report.put("sealedRestoreSetId", "");
            report.put("checks", List.of(check));
            report.put("passed", false);
            report.put("allPassed", false);
            report.put("checkCount", 1L);
            report.put("failedCount", 1L);
            writeTextAtomic(out, MiniJson.write(report));
        } catch (Throwable ignored) {
            // Usage reporting must never mask the usage exit code.
        }
    }

    private Path resolveInput(String value) {
        Path candidate = Path.of(value);
        if (candidate.isAbsolute()) {
            return candidate.normalize();
        }
        Path underRun = runDir.resolve(candidate).normalize();
        if (Files.exists(underRun, LinkOption.NOFOLLOW_LINKS)) {
            return underRun;
        }
        Path underCwd = candidate.toAbsolutePath().normalize();
        return Files.exists(underCwd, LinkOption.NOFOLLOW_LINKS) ? underCwd : underRun;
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

    // ------------------------------------------------------------------ driver

    private int execute() {
        collectSecretValues();
        loadInputs();
        deriveIdentity();

        Map<String, Object> outMeasured = new LinkedHashMap<>();
        boolean outSymlink = isSymlink(outReport) || isSymlink(outEvidence);
        outMeasured.put("outputEscapedWorkDir", outputEscaped);
        outMeasured.put("outputIsSymlink", outSymlink);
        addCheck("outputs-inside-workdir", !outputEscaped && !outSymlink,
                !outputEscaped && !outSymlink
                        ? "report/evidence outputs resolve inside the work dir and are not symlinks"
                        : "an output path escaped the work dir or an output path is a symlink (remapped inside)",
                outMeasured);

        runSection("inputs", this::checkInputs);
        runSection("source-manifest", this::checkSourceManifest);
        runSection("layer1-base", this::checkLayer1Base);
        runSection("p1-proof", this::checkP1Proof);
        runSection("layer2-init", this::checkLayer2Init);
        runSection("layer1-snapshots", this::checkLayer1Snapshots);
        runSection("runtime-observations", this::checkRuntimeObservations);
        runSection("effective-config", this::checkEffectiveConfig);
        runSection("live-server-config", this::checkLiveServerConfig);
        runSection("paper-log", this::checkPaperLog);
        runSection("wire-reports", this::checkWireReports);
        runSection("probe-result", this::checkProbeResult);
        if (contractReportPath != null || "P2-CONTRACT".equals(caseId)) {
            runSection("contract-report", this::checkContractReport);
        }
        runSection("p2-tools", this::checkP2Tools);
        runSection("db-load", this::loadDbAndAnchor);
        runSection("db-common", this::checkDbCommon);
        runSection("anchor-common", this::checkAnchorCommon);
        runSection("case-disk", this::checkCaseDisk);
        runSection("secrets", this::checkSecrets);
        runSection("source-final", this::checkSourceUnchangedFinal);

        boolean allPassed = computeAllPassed();
        Map<String, Object> report = reportObject(allPassed);
        String reportText = MiniJson.write(report);
        Map<String, Object> evidence = evidenceObject(allPassed);
        String evidenceText = MiniJson.write(evidence);
        if (leakInText(reportText) || leakInText(evidenceText)) {
            CheckRec sec = findCheck("secrets-no-leak");
            if (sec != null && sec.passed) {
                sec.passed = false;
                sec.detail = "generated report/evidence would contain credential-shaped material; outputs redacted";
            }
            allPassed = false;
            reportText = redactLeaks(MiniJson.write(reportObject(false)));
            evidenceText = redactLeaks(MiniJson.write(evidenceObject(false)));
        }

        boolean writeOk = true;
        try {
            writeTextAtomic(outReport, reportText);
        } catch (IOException ex) {
            writeOk = false;
            System.err.println("P2EvidenceVerifier report write failed: " + sanitizeStatic(ex.getMessage()));
        }
        try {
            writeTextAtomic(outEvidence, evidenceText);
        } catch (IOException ex) {
            writeOk = false;
            System.err.println("P2EvidenceVerifier evidence write failed: " + sanitizeStatic(ex.getMessage()));
        }
        if (!writeOk) {
            allPassed = false;
        }
        for (CheckRec c : checks) {
            System.out.println((c.passed ? "PASS " : "FAIL ") + c.id + " :: " + c.detail);
        }
        long failed = failedCount();
        if (allPassed && failed == 0 && writeOk) {
            System.out.println("P2_VERIFIER_VERDICT PASS case=" + caseId);
            return 0;
        }
        System.out.println("P2_VERIFIER_VERDICT FAIL case=" + caseId + " failed=" + Math.max(1L, failed));
        return 1;
    }

    private boolean computeAllPassed() {
        return !checks.isEmpty() && checks.stream().allMatch(c -> c.passed);
    }

    private long failedCount() {
        return checks.stream().filter(c -> !c.passed).count();
    }

    private CheckRec findCheck(String id) {
        for (CheckRec c : checks) {
            if (c.id.equals(id)) {
                return c;
            }
        }
        return null;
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

    private void addCheck(String id, boolean passed, String detail, Map<String, Object> observed) {
        checks.add(new CheckRec(id, passed, sanitize(detail), observed == null ? new LinkedHashMap<>() : observed));
    }

    // ------------------------------------------------------------------ loading

    private void loadInputs() {
        sourceJson = readJsonObjectOrNull(sourceManifestPath, "source-manifest");
        baseJson = readJsonObjectOrNull(baseManifestPath, "base-manifest");
        initJson = readJsonObjectOrNull(initManifestPath, "init-manifest");
        p1Json = readJsonObjectOrNull(p1ProofPath, "p1-proof");
        toolsJson = readJsonObjectOrNull(p2ToolsPath, "p2-tools");
        effectiveJson = readJsonObjectOrNull(effectiveConfigPath, "effective-config");
        observationsJson = readJsonObjectOrNull(observationsPath, "runtime-observations");
        probeJson = readJsonObjectOrNull(probeResultPath, "probe-result");
        contractJson = contractReportPath == null ? null : readJsonObjectOrNull(contractReportPath, "contract-report");
        layer1BeforeJson = readJsonObjectOrNull(layer1BeforePath, "layer1-before");
        layer1AfterJson = readJsonObjectOrNull(layer1AfterPath, "layer1-after");
        wireJsons.clear();
        for (Path p : wirePaths) {
            wireJsons.add(readJsonObjectOrNull(p, "wire-report"));
        }
        probeRawText = inputRawText.getOrDefault(probeResultPath.toString(), "");
        StringBuilder logs = new StringBuilder();
        for (Path log : List.of(paperOutLogPath, paperLatestLogPath)) {
            String t = readTextOrNull(log);
            if (t != null) {
                inputRawText.put(log.toString(), t);
                logs.append(t).append('\n');
            }
        }
        paperLogText = logs.toString();
        if (sourceManifestPath != null && Files.isRegularFile(sourceManifestPath, LinkOption.NOFOLLOW_LINKS)) {
            try { sourceManifestSha256 = sha256Hex(sourceManifestPath); } catch (IOException ignored) { }
        }
        if (baseManifestPath != null && Files.isRegularFile(baseManifestPath, LinkOption.NOFOLLOW_LINKS)) {
            try { baseManifestSha256 = sha256Hex(baseManifestPath); } catch (IOException ignored) { }
        }
        if (initManifestPath != null && Files.isRegularFile(initManifestPath, LinkOption.NOFOLLOW_LINKS)) {
            try { initManifestSha256 = sha256Hex(initManifestPath); } catch (IOException ignored) { }
        }
        if (p1ProofPath != null && Files.isRegularFile(p1ProofPath, LinkOption.NOFOLLOW_LINKS)) {
            try { p1ProofSha256 = sha256Hex(p1ProofPath); } catch (IOException ignored) { }
        }
    }

    private void deriveIdentity() {
        if (initJson != null) {
            String r = stringField(initJson, "runExecutionId");
            if (r != null && !r.isBlank()) {
                runExecutionId = r;
            }
        }
        if (runExecutionId.startsWith("runexec-")) {
            runId = runExecutionId.substring("runexec-".length());
        }
        if (runId.isBlank() && observationsJson != null) {
            String r = stringField(observationsJson, "runId");
            if (r != null && !r.isBlank()) {
                runId = r;
            }
        }
        if (runId.isBlank() && initJson != null) {
            String r = stringField(initJson, "runId");
            if (r != null && !r.isBlank()) {
                runId = r;
            }
        }
        String baseConfig = baseJson == null ? null : stringField(baseJson, "configProfileId");
        String initConfig = initJson == null ? null : stringField(initJson, "configProfileId");
        String srcConfig = sourceJson == null ? null : stringField(sourceJson, "configProfileId");
        configProfileId = firstNonBlank(baseConfig, initConfig, srcConfig, "");
        String srcSealed = sourceJson == null ? null : stringField(sourceJson, "sealedRestoreSetId");
        String initSealed = initJson == null ? null : stringField(initJson, "sealedRestoreSetId");
        sealedRestoreSetId = firstNonBlank(srcSealed, initSealed, "");
        sourceRunExecutionId = sourceJson == null ? "" : Objects.requireNonNullElse(stringField(sourceJson, "runExecutionId"), "");
    }

    private Map<String, Object> readJsonObjectOrNull(Path path, String label) {
        if (path == null) {
            inputParseFailures.add(label + ":path-missing-arg");
            return null;
        }
        String text = readTextOrNull(path);
        if (text == null) {
            inputParseFailures.add(label + ":unreadable-or-missing");
            return null;
        }
        inputRawText.put(path.toString(), text);
        try {
            return MiniJson.parseObject(text);
        } catch (RuntimeException ex) {
            inputParseFailures.add(label + ":" + sanitizeStatic(ex.getMessage()));
            return null;
        }
    }

    private String readTextOrNull(Path path) {
        if (path == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
            return null;
        }
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    // ------------------------------------------------------------------ checks

    private void checkInputs() throws IOException {
        Map<String, Object> measured = new LinkedHashMap<>();
        List<Path> requiredPaths = new ArrayList<>(List.of(
                sourceImageDir, sourceManifestPath, baseManifestPath, initManifestPath, p2ToolsPath,
                effectiveConfigPath, observationsPath, probeResultPath, paperOutLogPath,
                paperLatestLogPath, layer1BeforePath, layer1AfterPath, p1ProofPath));
        requiredPaths.addAll(wirePaths);
        if (contractReportPath != null) {
            requiredPaths.add(contractReportPath);
        }
        if ("P2-CONTRACT".equals(caseId) && contractReportPath == null) {
            requiredPaths.add(null);
        }
        long problems = 0L;
        long checked = 0L;
        for (Path p : requiredPaths) {
            checked++;
            boolean okPath = p != null && Files.exists(p, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(p)
                    && (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                            || Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS));
            if (!okPath) {
                problems++;
            }
            measured.put("path" + checked, p == null ? "null-arg" : relDisplay(p));
            measured.put("ok" + checked, okPath);
        }
        boolean caseOk = CASE_IDS.contains(caseId);
        measured.put("caseIdKnown", caseOk);
        measured.put("jsonParseFailureCount", (long) inputParseFailures.size());
        measured.put("jsonParseFailures", sanitize(String.join(";", inputParseFailures)));
        boolean ok = problems == 0L && inputParseFailures.isEmpty() && caseOk;
        addCheck("inputs-exist-and-json-valid", ok,
                ok ? "every required input exists as a regular non-symlink file (source image dir as directory) and every JSON input strict-parses; case id is one of the 11 P2 cases"
                        : "an input is missing/symlink/unparseable, or the case id is unknown",
                measured);
    }

    private void checkSourceManifest() throws IOException {
        boolean expectB2 = "P2-01-ANCHOR".equals(caseId);
        String expectedSchema = expectB2 ? B2_SCHEMA : B1_SCHEMA;
        String expectedProfile = expectB2 ? B2_PROFILE : B1_PROFILE;
        String srcSchema = sourceJson == null ? null : stringField(sourceJson, "schema");
        String srcProfile = sourceJson == null ? null : stringField(sourceJson, "profile");
        String srcSealed = sourceJson == null ? null : stringField(sourceJson, "sealedRestoreSetId");
        String srcConfig = sourceJson == null ? null : stringField(sourceJson, "configProfileId");
        String srcRunExec = sourceJson == null ? null : stringField(sourceJson, "runExecutionId");
        boolean manifestRegular = sourceManifestPath != null
                && Files.isRegularFile(sourceManifestPath, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(sourceManifestPath);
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
        long symlinkFiles = 0L;
        sourceFiles.clear();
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
                            || sha == null || !HEX64.matcher(sha).matches()) {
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
                    sourceFiles.add(new SourceFileEnt(slashRel, size, sha));
                    if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) {
                        missing++;
                        continue;
                    }
                    if (Files.isSymbolicLink(resolved)) {
                        symlinkFiles++;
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
        sourceFilesVerifiedStart = verified;
        boolean identityOk = manifestRegular && imageDirOk && sourceJson != null
                && expectedSchema.equals(srcSchema) && expectedProfile.equals(srcProfile)
                && srcSealed != null && SEALED_ID.matcher(srcSealed).matches()
                && EXPECTED_SEALED_RESTORE_SET_ID.equals(srcSealed)
                && EXPECTED_CONFIG_PROFILE_ID.equals(srcConfig)
                && srcRunExec != null && !srcRunExec.isBlank()
                && !srcRunExec.equals(runExecutionId);
        boolean filesOk = fileCount > 0L && malformed == 0L && unsafePath == 0L && missing == 0L
                && sizeMismatch == 0L && shaMismatch == 0L && symlinkFiles == 0L && verified == fileCount;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("schema", srcSchema == null ? "" : srcSchema);
        measured.put("expectedSchema", expectedSchema);
        measured.put("profile", srcProfile == null ? "" : srcProfile);
        measured.put("expectedProfile", expectedProfile);
        measured.put("configProfileId", srcConfig == null ? "" : srcConfig);
        measured.put("sealedRestoreSetId", srcSealed == null ? "" : srcSealed);
        measured.put("sourceRunExecutionId", srcRunExec == null ? "" : srcRunExec);
        measured.put("initRunExecutionId", runExecutionId);
        measured.put("manifestSha256", sourceManifestSha256);
        measured.put("fileCount", fileCount);
        measured.put("verifiedFileCount", verified);
        measured.put("missingCount", missing);
        measured.put("sizeMismatchCount", sizeMismatch);
        measured.put("shaMismatchCount", shaMismatch);
        measured.put("unsafePathCount", unsafePath);
        measured.put("malformedEntryCount", malformed);
        measured.put("symlinkFileCount", symlinkFiles);
        addCheck("source-manifest-identity-and-files", identityOk && filesOk,
                identityOk && filesOk
                        ? "sealed source manifest schema/profile/configProfileId/sealedRestoreSetId/runExecutionId bind this run; every manifest file exists non-symlink with exact size and SHA-256 (read-only)"
                        : "source manifest identity mismatch, or a manifest file is missing/symlink/size-or-sha mismatched",
                measured);
    }

    private void checkSourceUnchangedFinal() throws IOException {
        long problems = 0L;
        long verified = 0L;
        String manifestShaNow = "";
        if (sourceManifestPath != null && Files.isRegularFile(sourceManifestPath, LinkOption.NOFOLLOW_LINKS)) {
            manifestShaNow = sha256Hex(sourceManifestPath);
        }
        boolean manifestSame = !sourceManifestSha256.isBlank() && sourceManifestSha256.equals(manifestShaNow);
        if (!manifestSame) {
            problems++;
        }
        if (sourceImageDir != null) {
            for (SourceFileEnt f : sourceFiles) {
                Path resolved = sourceImageDir.resolve(f.rel()).toAbsolutePath().normalize();
                if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(resolved)
                        || Files.size(resolved) != f.size() || !sha256Hex(resolved).equals(f.sha256())) {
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
        addCheck("source-image-unchanged-final", ok,
                ok ? "sealed source manifest and every manifest-listed file are byte-identical after all verification (read-only; extra non-manifest sidecars are not judged here)"
                        : "sealed source manifest or a manifest-listed file changed during verification",
                measured);
    }

    private void checkLayer1Base() {
        String schema = baseJson == null ? null : stringField(baseJson, "schema");
        String baseConfig = baseJson == null ? null : stringField(baseJson, "configProfileId");
        Boolean unified = baseJson == null ? null : boolField(baseJson, "unifiedResourcePackEnabled");
        Map<String, String> byName = new LinkedHashMap<>();
        boolean wellFormed = false;
        boolean duplicate = false;
        long artifactCount = -1L;
        if (baseJson != null && baseJson.get("artifacts") instanceof List<?> list) {
            artifactCount = list.size();
            wellFormed = !list.isEmpty();
            for (Object item : list) {
                Map<String, Object> a = asObject(item);
                String name = a == null ? null : stringField(a, "name");
                String sha = a == null ? null : stringField(a, "sha256");
                if (name == null || name.isBlank() || sha == null || !HEX64.matcher(sha).matches()) {
                    wellFormed = false;
                    continue;
                }
                if (byName.put(name, sha) != null) {
                    duplicate = true;
                }
            }
        }
        String recomputed = recomputeConfigProfileId(byName);
        boolean ok = baseJson != null && BASE_SCHEMA.equals(schema) && wellFormed && !duplicate
                && artifactCount == 16L && byName.size() == 16
                && EXPECTED_CONFIG_PROFILE_ID.equals(baseConfig)
                && EXPECTED_CONFIG_PROFILE_ID.equals(recomputed)
                && Boolean.FALSE.equals(unified);
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("schema", schema == null ? "" : schema);
        measured.put("configProfileId", baseConfig == null ? "" : baseConfig);
        measured.put("recomputedConfigProfileId", recomputed);
        measured.put("artifactCount", artifactCount);
        measured.put("duplicateNames", duplicate);
        measured.put("unifiedResourcePackEnabled", unified == null ? "missing" : unified.toString());
        measured.put("baseManifestSha256", baseManifestSha256);
        addCheck("layer1-config-profile", ok,
                ok ? "16 artifacts recompute (ordinal name:sha256) to the pinned configProfileId 2117a089...; unified-resource-pack pinned false"
                        : "base manifest schema/artifact set/recomputed configProfileId/unified pin mismatch",
                measured);
    }

    private void checkP1Proof() {
        String schema = p1Json == null ? null : stringField(p1Json, "schema");
        String proofConfig = p1Json == null ? null : stringField(p1Json, "configProfileId");
        Boolean passed = p1Json == null ? null : boolField(p1Json, "passed");
        Boolean allPassed = p1Json == null ? null : boolField(p1Json, "allPassed");
        String result = p1Json == null ? null : stringField(p1Json, "result");
        boolean ok = p1Json != null && P1_PROOF_SCHEMA.equals(schema)
                && EXPECTED_CONFIG_PROFILE_ID.equals(proofConfig)
                && Boolean.TRUE.equals(passed) && Boolean.TRUE.equals(allPassed)
                && EXPECTED_P1_PROOF_SHA256.equals(p1ProofSha256);
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("schema", schema == null ? "" : schema);
        measured.put("configProfileId", proofConfig == null ? "" : proofConfig);
        measured.put("passed", passed == null ? "missing" : passed.toString());
        measured.put("allPassed", allPassed == null ? "missing" : allPassed.toString());
        measured.put("result", result == null ? "" : result);
        measured.put("proofFileSha256", p1ProofSha256);
        measured.put("expectedProofFileSha256", EXPECTED_P1_PROOF_SHA256);
        addCheck("p1-proof", ok,
                ok ? "WorkDir p1-preflight-proof.json has the pinned SHA-256 46b086fa..., matching configProfileId, and passed/allPassed true"
                        : "P1 proof missing, SHA-256 differs from the pinned value, or config/pass flags mismatch",
                measured);
    }

    private void checkLayer2Init() {
        String schema = initJson == null ? null : stringField(initJson, "schema");
        String profile = initJson == null ? null : stringField(initJson, "profile");
        String initMode = initJson == null ? null : stringField(initJson, "initMode");
        String initRun = initJson == null ? null : stringField(initJson, "runExecutionId");
        String initSealed = initJson == null ? null : stringField(initJson, "sealedRestoreSetId");
        String initConfig = initJson == null ? null : stringField(initJson, "configProfileId");
        String evidenceClass = initJson == null ? null : stringField(initJson, "evidenceClass");
        String srcSealed = sourceJson == null ? null : stringField(sourceJson, "sealedRestoreSetId");
        boolean runFormOk = initRun != null && initRun.startsWith("runexec-") && initRun.length() > 8
                && runId != null && !runId.isBlank() && initRun.equals("runexec-" + runId);
        boolean ok = initJson != null && schema != null && !schema.isBlank()
                && "P2".equals(profile) && "EXISTING_HISTORY".equals(initMode)
                && runFormOk && initRun != null && !initRun.equals(sourceRunExecutionId)
                && initSealed != null && initSealed.equals(srcSealed)
                && EXPECTED_SEALED_RESTORE_SET_ID.equals(initSealed)
                && EXPECTED_CONFIG_PROFILE_ID.equals(initConfig)
                && "LIVE_HELLO_RUNTIME_FAULT_INJECTION".equals(evidenceClass);
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("schema", schema == null ? "" : schema);
        measured.put("profile", profile == null ? "" : profile);
        measured.put("initMode", initMode == null ? "" : initMode);
        measured.put("runExecutionId", initRun == null ? "" : initRun);
        measured.put("derivedRunId", runId);
        measured.put("runExecutionIdFormOk", runFormOk);
        measured.put("differsFromSourceRunExecutionId",
                initRun != null && !initRun.equals(sourceRunExecutionId));
        measured.put("sealedRestoreSetId", initSealed == null ? "" : initSealed);
        measured.put("sealedEqualsSource", initSealed != null && initSealed.equals(srcSealed));
        measured.put("configProfileId", initConfig == null ? "" : initConfig);
        measured.put("evidenceClass", evidenceClass == null ? "" : evidenceClass);
        measured.put("initManifestSha256", initManifestSha256);
        addCheck("layer2-init-manifest", ok,
                ok ? "profile P2, EXISTING_HISTORY, fresh runExecutionId=runexec-<runId> distinct from the sealed source, sealed id inherited unchanged, configProfileId pinned, evidenceClass LIVE_HELLO_RUNTIME_FAULT_INJECTION"
                        : "run-init manifest profile/initMode/runExecutionId/sealed/config/evidenceClass mismatch",
                measured);
    }

    private void checkLayer1Snapshots() throws IOException {
        layer1BeforeSha256 = shaOrEmpty(layer1BeforePath);
        layer1AfterSha256 = shaOrEmpty(layer1AfterPath);
        fillSnapshot(layer1BeforeJson, layer1BeforeMap, layer1BeforeSizes);
        fillSnapshot(layer1AfterJson, layer1AfterMap, layer1AfterSizes);
        String beforeSchema = layer1BeforeJson == null ? null : stringField(layer1BeforeJson, "schema");
        String afterSchema = layer1AfterJson == null ? null : stringField(layer1AfterJson, "schema");
        boolean schemasOk = beforeSchema != null && !beforeSchema.isBlank()
                && afterSchema != null && !afterSchema.isBlank();
        boolean identical = layer1BeforeMap.equals(layer1AfterMap) && layer1BeforeSizes.equals(layer1AfterSizes);
        // Every snapshot entry must still match the live file on disk.
        long diskProblems = 0L;
        long diskChecked = 0L;
        for (Map.Entry<String, String> e : layer1BeforeMap.entrySet()) {
            Path resolved = runDir.resolve(e.getKey().replace('/', '\\')).toAbsolutePath().normalize();
            diskChecked++;
            if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(resolved)
                    || !isInsideCi(runDir, resolved)) {
                diskProblems++;
                continue;
            }
            Long sz = layer1BeforeSizes.get(e.getKey());
            if (sz == null || Files.size(resolved) != sz.longValue() || !sha256Hex(resolved).equals(e.getValue())) {
                diskProblems++;
            }
        }
        boolean ok = layer1BeforeJson != null && layer1AfterJson != null && schemasOk && identical
                && !layer1BeforeMap.isEmpty() && diskProblems == 0L;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("beforeSchema", beforeSchema == null ? "" : beforeSchema);
        measured.put("afterSchema", afterSchema == null ? "" : afterSchema);
        measured.put("schemasEqual", Objects.equals(beforeSchema, afterSchema));
        measured.put("beforeFileCount", (long) layer1BeforeMap.size());
        measured.put("afterFileCount", (long) layer1AfterMap.size());
        measured.put("mapsIdentical", identical);
        measured.put("diskCheckedCount", diskChecked);
        measured.put("diskMismatchCount", diskProblems);
        measured.put("beforeSha256", layer1BeforeSha256);
        measured.put("afterSha256", layer1AfterSha256);
        addCheck("layer1-snapshots", ok,
                ok ? "layer1 before/after snapshots are schema-valid, file lists (path/size/sha256) are completely identical, and every entry still matches the live file on disk (templates unchanged; N01 live FuguBlocks config before==after)"
                        : "layer1 snapshot missing/schema-invalid, before!=after, or a snapshot entry no longer matches disk",
                measured);

        // Consistency with the base manifest artifact pins.
        long artifactProblems = 0L;
        long artifactChecked = 0L;
        Set<String> snapshotShas = new HashSet<>(layer1BeforeMap.values());
        if (baseJson != null && baseJson.get("artifacts") instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> a = asObject(item);
                String sha = a == null ? null : stringField(a, "sha256");
                String pathText = a == null ? null : stringField(a, "path");
                artifactChecked++;
                boolean matched = false;
                if (sha != null && pathText != null && !pathText.isBlank()) {
                    Path p = Path.of(pathText);
                    if (!p.isAbsolute()) {
                        p = runDir.resolve(p);
                    }
                    p = p.toAbsolutePath().normalize();
                    if (isInsideCi(runDir, p)) {
                        String rel = runDir.relativize(p).toString().replace('\\', '/');
                        matched = sha.equals(layer1BeforeMap.get(rel));
                    } else {
                        matched = snapshotShas.contains(sha);
                    }
                } else {
                    matched = sha != null && snapshotShas.contains(sha);
                }
                if (!matched) {
                    artifactProblems++;
                }
            }
        }
        boolean baseOk = artifactChecked == 16L && artifactProblems == 0L;
        Map<String, Object> baseMeasured = new LinkedHashMap<>();
        baseMeasured.put("artifactChecked", artifactChecked);
        baseMeasured.put("artifactMismatchCount", artifactProblems);
        addCheck("layer1-base-consistency", baseOk,
                baseOk ? "all 16 base-manifest artifact SHA pins are present in the layer1 snapshot (path-matched when inside the work dir)"
                        : "a base-manifest artifact pin is absent from / mismatched against the layer1 snapshot",
                baseMeasured);
    }

    private void fillSnapshot(Map<String, Object> json, Map<String, String> shas, Map<String, Long> sizes) {
        shas.clear();
        sizes.clear();
        if (json == null || !(json.get("files") instanceof List<?> list)) {
            return;
        }
        for (Object item : list) {
            Map<String, Object> e = asObject(item);
            String rel = e == null ? null : stringField(e, "path");
            Long size = e == null ? null : longField(e, "size");
            String sha = e == null ? null : stringField(e, "sha256");
            if (rel == null || rel.isBlank() || size == null || sha == null || !HEX64.matcher(sha).matches()) {
                continue;
            }
            String slash = rel.replace('\\', '/');
            if (slash.startsWith("/") || slash.contains("../") || slash.equals("..")) {
                continue;
            }
            shas.put(slash, sha);
            sizes.put(slash, size);
        }
    }

    private void checkRuntimeObservations() {
        Map<String, Object> measured = new LinkedHashMap<>();
        if (observationsJson == null) {
            addCheck("runtime-observations", false, "runtime observations missing or unparseable", measured);
            return;
        }
        String obsRun = stringField(observationsJson, "runExecutionId");
        String obsRunId = stringField(observationsJson, "runId");
        String obsCase = firstStringField(observationsJson, "caseId", "case");
        String obsConfig = stringField(observationsJson, "configProfileId");
        Boolean launched = boolField(observationsJson, "paperLaunched");
        Boolean cleanStop = boolField(observationsJson, "paperCleanStop");
        Boolean allStopped = boolField(observationsJson, "allOwnedProcessesStopped");
        Boolean portsFreed = boolField(observationsJson, "portsFreed");
        Boolean rpListening = boolField(observationsJson, "resourcePackListening");
        Boolean unified = boolField(observationsJson, "unifiedResourcePackConfigEnabled");
        Long egress = longField(observationsJson, "externalEgressConnections");
        boolean nonLoopbackEmpty = emptyListField(observationsJson, "nonLoopbackListeners");
        boolean forbiddenEmpty = emptyListField(observationsJson, "forbiddenPortListeners");
        boolean unexpectedEmpty = emptyListField(observationsJson, "unexpectedListeners");
        boolean listenersPresent = observationsJson.containsKey("nonLoopbackListeners")
                && observationsJson.containsKey("forbiddenPortListeners")
                && observationsJson.containsKey("unexpectedListeners");

        // paperListeningPorts: numbers, "host:port" strings, or objects.
        List<Object> listening = listField(observationsJson, "paperListeningPorts");
        List<Long> listeningPorts = new ArrayList<>();
        boolean listeningLoopback = true;
        boolean listeningSeen = listening != null && !listening.isEmpty();
        if (listening != null) {
            for (Object o : listening) {
                if (o instanceof Long l) {
                    listeningPorts.add(l);
                } else if (o instanceof Map<?, ?> m) {
                    Map<String, Object> mm = asObject(m);
                    Long p = mm == null ? null : firstLongField(mm, "port", "localPort", "processPort");
                    if (p != null) {
                        listeningPorts.add(p);
                    }
                    String addr = mm == null ? null
                            : firstStringField(mm, "address", "localAddress", "host", "ip");
                    if (addr != null && !isLoopbackText(addr)) {
                        listeningLoopback = false;
                    }
                } else if (o instanceof String s) {
                    Matcher m = Pattern.compile(":(\\d+)\\s*$").matcher(s.trim());
                    if (m.find()) {
                        try { listeningPorts.add(Long.parseLong(m.group(1))); } catch (NumberFormatException ignored) { }
                    }
                    String hostPart = s.contains(":") ? s.substring(0, s.lastIndexOf(':')) : s;
                    if (!hostPart.isBlank() && !isLoopbackText(hostPart)) {
                        listeningLoopback = false;
                    }
                }
            }
        }
        Long expectedPaperPort = null;
        Map<String, Object> portsObj = asObject(observationsJson.get("ports"));
        if (portsObj == null && initJson != null) {
            portsObj = asObject(initJson.get("ports"));
        }
        if (portsObj != null) {
            expectedPaperPort = firstLongField(portsObj, "paperGame", "paper", "game", "paperPort");
        }
        final Long expectedPaperPortFinal = expectedPaperPort;
        boolean listeningPortsOk = listeningSeen && !listeningPorts.isEmpty() && listeningLoopback
                && (expectedPaperPortFinal == null
                        || listeningPorts.stream().allMatch(p -> p.equals(expectedPaperPortFinal)));

        // Processes: every listed owned process exited 0; worker/gateway/mock never started.
        List<Object> processes = listField(observationsJson, "processes");
        boolean processesOk = processes != null && !processes.isEmpty();
        boolean workerStarted = false;
        if (processes != null) {
            for (Object o : processes) {
                Map<String, Object> pm = asObject(o);
                if (pm == null) {
                    processesOk = false;
                    continue;
                }
                Long exitCode = longField(pm, "exitCode");
                if (exitCode != null && exitCode.longValue() != 0L) {
                    processesOk = false;
                }
                if (exitCode == null && pm.containsKey("exitCode")) {
                    processesOk = false;
                }
                String name = Objects.requireNonNullElse(firstStringField(pm, "name", "process", "kind"), "").toLowerCase(Locale.ROOT);
                Object pid = pm.get("pid");
                boolean pidPresent = pid != null;
                if ((name.contains("worker") || name.contains("gateway") || name.contains("mock"))
                        && pidPresent) {
                    workerStarted = true;
                }
            }
        }
        for (String pidKey : List.of("workerPid", "gatewayPid", "mockAiPid", "mockAIPid")) {
            if (observationsJson.containsKey(pidKey) && observationsJson.get(pidKey) != null) {
                workerStarted = true;
            }
        }
        for (String listKey : List.of("workerListeningPorts", "gatewayListeningPorts", "mockAiListeningPorts")) {
            if (observationsJson.containsKey(listKey) && !emptyListField(observationsJson, listKey)) {
                workerStarted = true;
            }
        }
        Long gw8787 = longField(observationsJson, "sharedGateway8787Accesses");
        Long ai28895 = longField(observationsJson, "realAi28895Accesses");
        Boolean authlibPinned = boolField(observationsJson, "authlibLoopbackPinned");
        boolean ok = obsRun != null && obsRun.equals(runExecutionId)
                && (obsCase == null || obsCase.equals(caseId))
                && (obsConfig == null || obsConfig.equals(EXPECTED_CONFIG_PROFILE_ID))
                && (obsRunId == null || runExecutionId.equals("runexec-" + obsRunId))
                && Boolean.TRUE.equals(launched) && Boolean.TRUE.equals(cleanStop)
                && Boolean.TRUE.equals(allStopped) && Boolean.TRUE.equals(portsFreed)
                && listenersPresent && nonLoopbackEmpty && forbiddenEmpty && unexpectedEmpty
                && listeningPortsOk && Boolean.FALSE.equals(rpListening)
                && Boolean.FALSE.equals(unified) && Long.valueOf(0L).equals(egress)
                && processesOk && !workerStarted
                && gw8787 != null && gw8787.longValue() == 0L
                && ai28895 != null && ai28895.longValue() == 0L
                && Boolean.TRUE.equals(authlibPinned);
        measured.put("runExecutionIdMatches", obsRun != null && obsRun.equals(runExecutionId));
        measured.put("paperLaunched", launched == null ? "missing" : launched.toString());
        measured.put("paperCleanStop", cleanStop == null ? "missing" : cleanStop.toString());
        measured.put("allOwnedProcessesStopped", allStopped == null ? "missing" : allStopped.toString());
        measured.put("portsFreed", portsFreed == null ? "missing" : portsFreed.toString());
        measured.put("nonLoopbackEmpty", nonLoopbackEmpty);
        measured.put("forbiddenEmpty", forbiddenEmpty);
        measured.put("unexpectedEmpty", unexpectedEmpty);
        measured.put("paperListeningPorts", listeningPorts.toString());
        measured.put("expectedPaperPort", expectedPaperPort == null ? "unknown" : expectedPaperPort.toString());
        measured.put("resourcePackListening", rpListening == null ? "missing" : rpListening.toString());
        measured.put("unifiedResourcePackConfigEnabled", unified == null ? "missing" : unified.toString());
        measured.put("externalEgressConnections", egress == null ? "missing" : egress.toString());
        measured.put("processEntryCount", processes == null ? -1L : (long) processes.size());
        measured.put("workerGatewayMockStarted", workerStarted);
        measured.put("sharedGateway8787Accesses", gw8787 == null ? "missing" : gw8787.toString());
        measured.put("realAi28895Accesses", ai28895 == null ? "missing" : ai28895.toString());
        measured.put("authlibLoopbackPinned", authlibPinned == null ? "missing" : authlibPinned.toString());
        addCheck("runtime-observations", ok,
                ok ? "Paper launched and cleanly stopped (exit 0), all owned processes stopped, ports freed, no non-loopback/forbidden/unexpected listeners, Paper listened only on its loopback game port, resource pack not listening, unified pack disabled, egress 0, worker/gateway/mock-AI never started"
                        : "runtime observations stop/isolation/port/process facts mismatch",
                measured);
    }

    private void checkEffectiveConfig() {
        boolean isN01 = "P2-N01-CHUNK-SYNC".equals(caseId);
        long expectedMaxPlayers = isN01 ? 2L : 1L;
        Boolean advertise = effectiveJson == null ? null
                : findBool(effectiveJson, "advertiseChunkSplit", "advertise-chunk-split", "advertise_chunk_split");
        Long maxPlayers = effectiveJson == null ? null
                : findLong(effectiveJson, "maxPlayers", "max-players", "max_players");
        Long whitelistCount = null;
        if (effectiveJson != null) {
            Object wl = findValue(effectiveJson, "whitelistCount", "whitelistSize");
            if (wl instanceof Long l) {
                whitelistCount = l;
            }
            if (whitelistCount == null) {
                Object w = findValue(effectiveJson, "whitelist", "whitelistPlayers", "whitelistNames",
                        "whitelistedUsernames", "whitelistedPlayers");
                if (w instanceof List<?> list) {
                    whitelistCount = (long) list.size();
                } else if (w instanceof Long l) {
                    whitelistCount = l;
                } else if (w instanceof Map<?, ?> m) {
                    Object users = asObject(m) == null ? null : asObject(m).get("users");
                    if (users instanceof List<?> list) {
                        whitelistCount = (long) list.size();
                    }
                }
            }
        }
        boolean advertiseOk = advertise != null && advertise.booleanValue() == isN01;
        boolean maxOk = maxPlayers != null && maxPlayers.longValue() == expectedMaxPlayers;
        boolean whitelistOk = whitelistCount != null && whitelistCount.longValue() == expectedMaxPlayers;
        boolean ok = effectiveJson != null && advertiseOk && maxOk && whitelistOk;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("advertiseChunkSplit", advertise == null ? "missing" : advertise.toString());
        measured.put("expectedAdvertiseChunkSplit", isN01);
        measured.put("maxPlayers", maxPlayers == null ? "missing" : maxPlayers.toString());
        measured.put("expectedMaxPlayers", expectedMaxPlayers);
        measured.put("whitelistCount", whitelistCount == null ? "missing" : whitelistCount.toString());
        addCheck("effective-config", ok,
                ok ? (isN01
                        ? "effective-config records the N01 layer-2 settings: advertiseChunkSplit=true, maxPlayers=2, whitelist of 2"
                        : "effective-config records the standard layer-2 settings: advertiseChunkSplit=false, maxPlayers=1, whitelist of 1")
                        : "effective-config missing, or advertiseChunkSplit/maxPlayers/whitelist disagree with the case expectation",
                measured);
    }

    private void checkLiveServerConfig() throws IOException {
        boolean isN01 = "P2-N01-CHUNK-SYNC".equals(caseId);
        long expectedMaxPlayers = isN01 ? 2L : 1L;
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean ok = true;
        // Live FuguBlocks config advertise flag (template file itself is layer-1 pinned; checked via snapshots).
        Path liveBlocksConfig = runDir.resolve("plugins").resolve("FuguBlocks").resolve("config.yml");
        Boolean liveAdvertise = null;
        String liveConfigText = readTextOrNull(liveBlocksConfig);
        if (liveConfigText != null) {
            Matcher m = Pattern.compile("(?m)^\\s*advertise-chunk-split\\s*:\\s*(true|false)").matcher(liveConfigText);
            if (m.find()) {
                liveAdvertise = Boolean.valueOf(m.group(1));
            }
        }
        boolean advertiseOk = liveAdvertise != null && liveAdvertise.booleanValue() == isN01;
        measured.put("liveAdvertiseChunkSplit", liveAdvertise == null ? "missing" : liveAdvertise.toString());
        ok = ok && advertiseOk;
        // server.properties
        Path serverProps = runDir.resolve("server.properties");
        String propsText = readTextOrNull(serverProps);
        Long maxPlayersProp = null;
        String onlineMode = null;
        String whiteList = null;
        if (propsText != null) {
            for (String line : propsText.split("\\R")) {
                String t = line.trim();
                if (t.startsWith("max-players=")) {
                    try { maxPlayersProp = Long.parseLong(t.substring("max-players=".length()).trim()); }
                    catch (NumberFormatException ignored) { }
                } else if (t.startsWith("online-mode=")) {
                    onlineMode = t.substring("online-mode=".length()).trim();
                } else if (t.startsWith("white-list=")) {
                    whiteList = t.substring("white-list=".length()).trim();
                }
            }
        }
        boolean maxOk = maxPlayersProp != null && maxPlayersProp.longValue() == expectedMaxPlayers;
        boolean onlineOk = onlineMode == null || "false".equalsIgnoreCase(onlineMode);
        boolean whitelistFlagOk = whiteList == null || "true".equalsIgnoreCase(whiteList);
        measured.put("serverMaxPlayers", maxPlayersProp == null ? "missing" : maxPlayersProp.toString());
        measured.put("onlineMode", onlineMode == null ? "missing" : onlineMode);
        measured.put("whiteList", whiteList == null ? "missing" : whiteList);
        ok = ok && maxOk && onlineOk && whitelistFlagOk;
        // whitelist.json
        Path whitelistPath = runDir.resolve("whitelist.json");
        Set<String> names = new TreeSet<>();
        String wlText = readTextOrNull(whitelistPath);
        if (wlText != null) {
            try {
                Object parsed = MiniJson.parse(wlText);
                if (parsed instanceof List<?> list) {
                    for (Object item : list) {
                        Map<String, Object> e = asObject(item);
                        String n = e == null ? null : stringField(e, "name");
                        if (n != null) {
                            names.add(n);
                        }
                    }
                }
            } catch (RuntimeException ignored) {
                names.clear();
            }
        }
        Set<String> expectedNames = isN01 ? Set.of("fugubot1", "fugubot2") : Set.of("fugubot1");
        boolean whitelistOk = names.equals(expectedNames);
        measured.put("whitelistNames", names.toString());
        ok = ok && whitelistOk;
        addCheck("live-server-config", ok,
                ok ? "live plugins/FuguBlocks/config.yml advertise-chunk-split, live server.properties max-players/online-mode/white-list, and whitelist.json membership all match the case layer-2 expectation (template file itself unchanged per layer1 snapshots)"
                        : "live advertise flag, server.properties, or whitelist.json disagrees with the case layer-2 expectation",
                measured);
    }

    private void checkPaperLog() {
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean coreEnabling = paperLogText.contains("Enabling FuguCore");
        boolean blocksEnabling = paperLogText.contains("Enabling FuguBlocks");
        boolean gatesLine = GATES_PASSED.matcher(paperLogText).find();
        boolean probeReady = paperLogText.contains("[FuguBlocksP2Probe]")
                && paperLogText.contains("FUGU_P2_PROBE_READY case=" + caseId);
        boolean done = paperLogText.contains("Done (");
        boolean startupHalted = paperLogText.contains("startup HALTED");
        boolean fatal = paperLogText.contains("Error occurred while enabling")
                || paperLogText.contains("Could not load plugin")
                || paperLogText.contains("Could not initialize plugin")
                || paperLogText.contains("Exception in thread \"main\"");
        long haltedLines = paperLogText.lines().filter(l -> l.contains("HALTED")).count();
        boolean ok = coreEnabling && blocksEnabling && gatesLine && probeReady && done
                && !startupHalted && !fatal && !paperLogText.isBlank();
        measured.put("fuguCoreEnabling", coreEnabling);
        measured.put("fuguBlocksEnabling", blocksEnabling);
        measured.put("gatesPassedLine", gatesLine);
        measured.put("probeReadyLine", probeReady);
        measured.put("paperDone", done);
        measured.put("startupHaltedPresent", startupHalted);
        measured.put("fatalPluginErrorPresent", fatal);
        measured.put("haltedLineCount", haltedLines);
        measured.put("paperOutSha256", shaOrEmpty(paperOutLogPath));
        measured.put("paperLatestSha256", shaOrEmpty(paperLatestLogPath));
        addCheck("paper-log-startup", ok,
                ok ? "Paper logs show FuguCore/FuguBlocks enabling, [FuguBlocks] enabled: gates 1..7 passed=[1..7] mapSpiRegistered=false, [FuguBlocksP2Probe] FUGU_P2_PROBE_READY case=<case>, and Paper Done; no startup HALTED or fatal plugin-enable error (injected runtime HALTED lines, if any, are not startup-gate failures)"
                        : "Paper logs missing FuguCore/FuguBlocks enabling, gates-passed line, probe-ready line, or Done; or contain startup HALTED / a fatal enable error",
                measured);
    }

    // ------------------------------------------------------------------ wire reports

    private void checkWireReports() {
        boolean isN01 = "P2-N01-CHUNK-SYNC".equals(caseId);
        List<Map<String, Object>> reports = new ArrayList<>();
        List<String> rawTexts = new ArrayList<>();
        for (int i = 0; i < wirePaths.size(); i++) {
            Map<String, Object> w = i < wireJsons.size() ? wireJsons.get(i) : null;
            reports.add(w);
            rawTexts.add(inputRawText.getOrDefault(wirePaths.get(i).toString(), ""));
        }
        // Classify.
        Map<String, Object> hold = null;
        Map<String, Object> split = null;
        Map<String, Object> legacy = null;
        String holdRaw = "";
        String splitRaw = "";
        String legacyRaw = "";
        List<String> otherNotes = new ArrayList<>();
        boolean duplicateSplit = false;
        boolean duplicateLegacy = false;
        for (int i = 0; i < reports.size(); i++) {
            Map<String, Object> r = reports.get(i);
            if (r == null) {
                otherNotes.add("wire" + (i + 1) + ":unparseable");
                continue;
            }
            String cls = classifyWire(r);
            if ("hold".equals(cls) && hold == null) {
                hold = r; holdRaw = rawTexts.get(i);
            } else if ("n01-split".equals(cls) && split == null) {
                split = r; splitRaw = rawTexts.get(i);
            } else if ("n01-legacy".equals(cls) && legacy == null) {
                legacy = r; legacyRaw = rawTexts.get(i);
            } else if ("hold".equals(cls)) {
                // Extra hold-like report: it must satisfy the hold rules too.
                otherNotes.add("extra-hold-report-" + (i + 1));
                Map<String, Object> extraMeasured = new LinkedHashMap<>();
                if (!verifyHoldReport(r, extraMeasured)) {
                    otherNotes.add("extra-hold-failed");
                }
            } else {
                otherNotes.add("wire" + (i + 1) + ":duplicate-" + cls);
                if ("n01-split".equals(cls)) {
                    duplicateSplit = true;
                } else if ("n01-legacy".equals(cls)) {
                    duplicateLegacy = true;
                }
            }
        }
        if (!isN01) {
            Map<String, Object> measured = new LinkedHashMap<>();
            boolean ok = hold != null && verifyHoldReport(hold, measured)
                    && split == null && legacy == null && !otherNotes.contains("extra-hold-failed");
            measured.put("classifiedHoldPresent", hold != null);
            measured.put("notes", sanitize(String.join(";", otherNotes)));
            addCheck("wire-hold", ok,
                    ok ? "hold wire report: completed with Core CONFIGURATION hello (challenge received/sent, mode configuration-challenge-response), play entered, FBA1 client_hello sent, server_hello received, caps include v1_base+v1_studio_v2, errors empty, secret-free"
                            : "hold wire report missing, misclassified, or hello/caps/errors facts mismatch",
                    measured);
            if (split != null || legacy != null) {
                addCheck("wire-unexpected-n01-reports", false,
                        "split/legacy reports were supplied for a non-N01 case", Map.of());
            }
        } else {
            if (hold != null) {
                Map<String, Object> hm = new LinkedHashMap<>();
                boolean holdOk = verifyHoldReport(hold, hm)
                        && !otherNotes.contains("extra-hold-failed");
                hm.put("notes", sanitize(String.join(";", otherNotes)));
                addCheck("wire-hold", holdOk,
                        holdOk ? "supplied hold report also satisfies the hold hello contract"
                                : "supplied hold report fails the hold hello contract",
                        hm);
            }
            Map<String, Object> sm = new LinkedHashMap<>();
            boolean splitOk = split != null && verifySplitReport(split, splitRaw, sm)
                    && !duplicateSplit;
            sm.put("splitReportPresent", split != null);
            sm.put("notes", sanitize(String.join(";", otherNotes)));
            addCheck("wire-n01-split", splitOk,
                    splitOk ? "n01-split report: every connection completed the Core hello, negotiated v1_chunk_split, headless part discarded with baseMissing resync, stale ACK rejected, correct ACK sent, point-2 delta based on the ACKed version with fresh seq, new-generation snapshot+ACK, future report rejected/suspended, bounded recovery exhausted then recovered after resubscribe, errors empty"
                            : "n01-split report missing or split-sync facts mismatch (hello/caps/headless/delta/new-gen/future/recovery/errors)",
                    sm);
            Map<String, Object> lm = new LinkedHashMap<>();
            boolean legacyOk = legacy != null && verifyLegacyReport(legacy, lm) && !duplicateLegacy;
            lm.put("notes", sanitize(String.join(";", otherNotes)));
            lm.put("legacyReportPresent", legacy != null);
            addCheck("wire-n01-legacy", legacyOk,
                    legacyOk ? "n01-legacy report (fugubot2): hello completed without v1_chunk_split, no ACK sent, zero split frames received, at least two snapshot generations with increasing chunkGen, errors empty"
                            : "n01-legacy report missing or legacy facts mismatch (username/caps/ack/split-frames/generations/errors)",
                    lm);
        }
    }

    private String classifyWire(Map<String, Object> r) {
        String mode = firstStringField(r, "mode", "clientMode", "wireMode");
        if (mode != null) {
            String m = mode.trim().toLowerCase(Locale.ROOT);
            if (m.contains("legacy")) {
                return "n01-legacy";
            }
            if (m.contains("split")) {
                return "n01-split";
            }
            if (m.contains("hold")) {
                return "hold";
            }
        }
        String username = stringField(r, "username");
        Set<String> caps = collectCaps(r);
        if ("fugubot2".equals(username)) {
            return "n01-legacy";
        }
        if (caps.contains("v1_chunk_split")) {
            return "n01-split";
        }
        return "hold";
    }

    private boolean verifyHoldReport(Map<String, Object> r, Map<String, Object> measured) {
        List<String> fails = new ArrayList<>();
        if (!Boolean.TRUE.equals(boolField(r, "completed"))) { fails.add("completed!=true"); }
        if (!Boolean.TRUE.equals(boolField(r, "connected"))) { fails.add("connected!=true"); }
        if (!Boolean.TRUE.equals(boolField(r, "loginFinished"))) { fails.add("loginFinished!=true"); }
        if (!Boolean.TRUE.equals(boolField(r, "configurationEntered"))) { fails.add("configurationEntered!=true"); }
        if (!Boolean.TRUE.equals(boolField(r, "configurationCompleted"))) { fails.add("configurationCompleted!=true"); }
        if (!Boolean.TRUE.equals(boolField(r, "fuguCoreHelloChallengeReceived"))) { fails.add("helloChallenge!=true"); }
        if (!Boolean.TRUE.equals(boolField(r, "fuguCoreHelloSent"))) { fails.add("helloSent!=true"); }
        if (!"configuration-challenge-response".equals(stringField(r, "fuguCoreHelloMode"))) { fails.add("helloMode mismatch"); }
        if (!Boolean.TRUE.equals(boolField(r, "playEntered"))) { fails.add("playEntered!=true"); }
        if (!Boolean.TRUE.equals(boolField(r, "blocksClientHelloSent"))) { fails.add("blocksClientHelloSent!=true"); }
        if (!Boolean.TRUE.equals(boolField(r, "blocksServerHelloReceived"))) { fails.add("blocksServerHelloReceived!=true"); }
        if (!"server_hello".equals(stringField(r, "blocksServerHelloAction"))) { fails.add("serverHelloAction mismatch"); }
        String username = stringField(r, "username");
        if (username != null && !"fugubot1".equals(username)) { fails.add("username!=fugubot1"); }
        Set<String> caps = collectCaps(r);
        if (!caps.contains("v1_base") || !caps.contains("v1_studio_v2")) { fails.add("caps missing v1_base/v1_studio_v2: " + caps); }
        if (!errorsEmpty(r)) { fails.add("errors not empty"); }
        measured.put("username", username == null ? "" : username);
        measured.put("negotiatedCaps", new ArrayList<>(new TreeSet<>(caps)));
        measured.put("subFailures", sanitize(String.join(";", fails)));
        return fails.isEmpty();
    }

    private boolean verifySplitReport(Map<String, Object> r, String raw, Map<String, Object> measured) {
        List<String> fails = new ArrayList<>();
        if (!Boolean.TRUE.equals(boolField(r, "completed"))) { fails.add("completed!=true"); }
        if (!errorsEmpty(r)) { fails.add("errors not empty"); }
        String username = stringField(r, "username");
        if (username != null && !"fugubot1".equals(username)) { fails.add("username!=fugubot1"); }
        // Per-connection hello: either a connections list (every entry) or top-level flags.
        List<Object> conns = firstListByKeys(r, "connections", "sessions", "attempts", "clients");
        boolean helloOk;
        long connCount = 0L;
        if (conns != null && !conns.isEmpty()) {
            connCount = conns.size();
            helloOk = true;
            for (Object o : conns) {
                Map<String, Object> c = asObject(o);
                if (c == null) {
                    helloOk = false;
                    continue;
                }
                if (!Boolean.TRUE.equals(findBool(c, "fuguCoreHelloChallengeReceived", "helloChallengeReceived"))
                        || !Boolean.TRUE.equals(findBool(c, "fuguCoreHelloSent", "helloSent"))
                        || !Boolean.TRUE.equals(findBool(c, "configurationCompleted", "playEntered", "connected"))) {
                    helloOk = false;
                }
                String hm = firstStringField(c, "fuguCoreHelloMode", "helloMode");
                if (hm != null && !"configuration-challenge-response".equals(hm)) {
                    helloOk = false;
                }
                Set<String> connCaps = collectCaps(c);
                if (!connCaps.contains("v1_base") || !connCaps.contains("v1_studio_v2")
                        || !connCaps.contains("v1_chunk_split")) {
                    helloOk = false;
                }
                if (c.containsKey("errors") && !errorsEmpty(c)) {
                    helloOk = false;
                }
            }
        } else {
            helloOk = Boolean.TRUE.equals(boolField(r, "fuguCoreHelloChallengeReceived"))
                    && Boolean.TRUE.equals(boolField(r, "fuguCoreHelloSent"))
                    && Boolean.TRUE.equals(boolField(r, "configurationCompleted"));
        }
        if (!helloOk) { fails.add("core hello not established on every connection"); }
        Set<String> caps = collectCaps(r);
        if (!caps.contains("v1_chunk_split")) { fails.add("v1_chunk_split not negotiated: " + caps); }
        if (!caps.contains("v1_base")) { fails.add("v1_base not negotiated"); }
        requireTrueFlag(r, fails, "headlessDiscarded", "headlessDiscarded", "headlessPartDiscarded", "firstPartDiscarded");
        requireTrueFlag(r, fails, "baseMissingResyncSent", "baseMissingResyncSent", "headlessResyncSent", "firstResyncSent");
        requireTrueFlag(r, fails, "sameContentVersionFreshSeqReceived", "sameContentVersionFreshSeqReceived");
        requireTrueFlag(r, fails, "staleAckRejected", "staleAckRejected", "oldAckRejected", "staleAckRefused");
        requireTrueFlag(r, fails, "correctAckSent", "correctAckSent", "point1AckSent");
        requireTrueFlag(r, fails, "point2DeltaReceived", "deltaAfterAckObserved");
        requireTrueFlag(r, fails, "deltaValidated", "deltaValidated");
        Boolean deltaBeforeAck = findBool(r, "deltaBeforeCorrectAckObserved");
        if (Boolean.TRUE.equals(deltaBeforeAck)) {
            fails.add("deltaBeforeCorrectAckObserved!=false");
        }
        requireTrueFlag(r, fails, "newGenSnapshotReceived", "newGenSnapshotReceived", "newGenerationSnapshotReceived", "sharedGenSnapshotReceived");
        requireTrueFlag(r, fails, "newGenAckSent", "newGenAckSent", "newGenerationAckSent");
        requireTrueFlag(r, fails, "futureReportSent", "futureReportSent", "futureSeqReportSent", "futureResyncSent");
        boolean futureRejected = Boolean.TRUE.equals(findBool(r, "futureReportRejected", "futureSuspended", "futureReportSuspended"))
                || (raw != null && raw.contains("SYNC_SUSPENDED_UNRECOVERABLE"));
        if (!futureRejected) { fails.add("futureReportRejected/SYNC_SUSPENDED_UNRECOVERABLE not observed"); }
        requireTrueFlag(r, fails, "reconnectRecoveredOnce", "reconnectRecoveredOnce", "reconnectedRecovered", "reconnect1AckSent");
        requireTrueFlag(r, fails, "recoveryExhausted", "recoveryExhausted", "baseMissingExhausted", "recoveryLimitExhausted");
        requireTrueFlag(r, fails, "recoveredAfterResubscribe", "recoveredAfterResubscribe", "recoveredAfterResubscription");
        // Headless first-attempt discard must be evidenced as a real dropped
        // attempt, not just a flag: part 0 was received, dropped without being
        // assembled/applied, and the discarded tuple must be absent from
        // completedSnapshots while the same-attempt fresh seq is present.
        Map<String, Object> discardEntry = asObject(findValue(r, "discardedAttempt"));
        Map<String, Object> firstEntry = asObject(findValue(r, "firstAttempt"));
        Map<String, Object> freshEntry = asObject(findValue(r, "freshAttempt"));
        boolean part0DroppedListed = false;
        Object droppedObj = r.get("discardedAttemptDroppedParts");
        if (droppedObj instanceof List<?> droppedList) {
            for (Object o : droppedList) {
                if (o instanceof Number n && n.longValue() == 0L) {
                    part0DroppedListed = true;
                }
            }
        }
        boolean discardEvidenced = discardEntry != null
                && Boolean.FALSE.equals(findBool(discardEntry, "applied"))
                && Boolean.TRUE.equals(findBool(discardEntry, "part0FrameObserved"))
                && Boolean.TRUE.equals(findBool(r, "discardedAttemptPart0FrameObserved"))
                && Boolean.FALSE.equals(findBool(r, "discardedAttemptApplied"))
                && part0DroppedListed
                && Long.valueOf(0L).equals(longField(r, "discardedPartIndex"));
        if (!discardEvidenced) {
            fails.add("headlessDiscardNotEvidencedAsDroppedUnappliedAttempt");
        }
        boolean firstAbsent = firstEntry != null
                && !completedSnapshotsContainTuple(firstListByKeys(r, "completedSnapshots"), firstEntry);
        boolean freshPresent = freshEntry != null
                && completedSnapshotsContainTuple(firstListByKeys(r, "completedSnapshots"), freshEntry);
        if (!firstAbsent) { fails.add("discardedFirstAttemptPresentInCompletedSnapshotsOrMissing"); }
        if (!freshPresent) { fails.add("freshAttemptMissingFromCompletedSnapshots"); }
        boolean freshLineageOk = false;
        if (firstEntry != null && freshEntry != null) {
            Long firstSeq = longField(firstEntry, "seq");
            Long freshSeq = longField(freshEntry, "seq");
            Long firstEp = longField(firstEntry, "subscriptionEpoch");
            Long freshEp = longField(freshEntry, "subscriptionEpoch");
            Long firstGen = longField(firstEntry, "chunkGen");
            Long freshGen = longField(freshEntry, "chunkGen");
            Long firstVer = longField(firstEntry, "contentVersion");
            Long freshVer = longField(freshEntry, "contentVersion");
            freshLineageOk = firstSeq != null && freshSeq != null && freshSeq > firstSeq
                    && Objects.equals(firstEp, freshEp)
                    && Objects.equals(firstGen, freshGen)
                    && Objects.equals(firstVer, freshVer)
                    && sameChunkCoords(firstEntry, freshEntry);
        }
        if (!freshLineageOk) { fails.add("freshAttemptNotSameAttemptLineageWithFreshSeq"); }
        // Old-generation chunkGen report after the shared generation moved:
        // report chunkGen 0 / seq 0, server must branch to the current
        // generation's full image (fresh seq, same current tuple) without
        // suspension, client ACKs it and records no studio_error.
        requireTrueFlag(r, fails, "oldGenResyncSent", "oldGenResyncSent");
        requireTrueFlag(r, fails, "oldGenFreshSeqReceived", "oldGenFreshSeqReceived");
        requireTrueFlag(r, fails, "oldGenAckSent", "oldGenAckSent");
        requireTrueFlag(r, fails, "oldGenNoErrorObserved", "oldGenNoErrorObserved");
        Map<String, Object> oldGenEntry = asObject(findValue(r, "oldGenRecoveryAttempt"));
        Map<String, Object> newGenEntryForOld = asObject(findValue(r, "newGenAttempt"));
        Long oldGenReportedGen = findLong(r, "oldGenResyncReportedChunkGen");
        Long oldGenReportedAppliedSeq = findLong(r, "oldGenResyncReportedAppliedSeq");
        Long oldGenReportedAppliedVer = findLong(r, "oldGenResyncReportedAppliedVersion");
        boolean oldGenLineageOk = false;
        if (oldGenEntry != null && newGenEntryForOld != null && firstEntry != null) {
            Long ogEp = longField(oldGenEntry, "subscriptionEpoch");
            Long fEp = longField(firstEntry, "subscriptionEpoch");
            Long ogGen = longField(oldGenEntry, "chunkGen");
            Long fGen = longField(firstEntry, "chunkGen");
            Long ngGen = longField(newGenEntryForOld, "chunkGen");
            Long ogCv = longField(oldGenEntry, "contentVersion");
            Long ngCv = longField(newGenEntryForOld, "contentVersion");
            Long ogSeq = longField(oldGenEntry, "seq");
            Long ngSeq = longField(newGenEntryForOld, "seq");
            // The old-generation report must carry chunkGen<current but an
            // appliedSeq ABOVE the current-generation lastSentSeq, proving the
            // server took the old-generation branch (ignoring seq) instead of
            // the same-generation future-seq suspension path.
            oldGenLineageOk = sameChunkCoords(oldGenEntry, firstEntry)
                    && ogEp != null && ogEp.equals(fEp)
                    && ogGen != null && ngGen != null && fGen != null
                    && ogGen.equals(ngGen) && ogGen > fGen
                    && ogCv != null && ogCv.equals(ngCv)
                    && ogSeq != null && ngSeq != null && ogSeq > ngSeq
                    && oldGenReportedGen != null && oldGenReportedGen.equals(fGen)
                    && oldGenReportedGen < ogGen
                    && oldGenReportedAppliedSeq != null && ngSeq != null
                    && oldGenReportedAppliedSeq > ngSeq
                    && oldGenReportedAppliedVer != null
                    && oldGenReportedAppliedVer.equals(ngCv);
        }
        if (!oldGenLineageOk) {
            fails.add("oldGenResyncRecoveryNotEvidenced");
        }
        Map<String, Object> oldGenErr = asObject(r.get("oldGenResyncError"));
        if (oldGenErr != null) {
            fails.add("oldGenResyncErrorPresent");
        }
        measured.put("oldGenResyncReportedChunkGen", oldGenReportedGen == null ? "missing" : oldGenReportedGen.toString());
        measured.put("oldGenResyncReportedAppliedSeq", oldGenReportedAppliedSeq == null ? "missing" : oldGenReportedAppliedSeq.toString());
        measured.put("oldGenRecoveryChunkGen", oldGenEntry == null ? "missing" : String.valueOf(longField(oldGenEntry, "chunkGen")));
        measured.put("oldGenRecoveryFreshSeq", oldGenEntry == null ? "missing" : String.valueOf(longField(oldGenEntry, "seq")));
        measured.put("oldGenResyncAllActiveEvidence", oldGenLineageOk);
        // Bounded baseMissing recovery: exactly 3 accepted recovery attempts
        // (fresh snapshots observed) then the 4th request triggers exhaustion,
        // all within the 10-second recovery window.
        Long recSends = findLong(r, "recoveryResyncAttemptCount");
        Long recAccepted = findLong(r, "recoveryAcceptedAttemptCount");
        Long recElapsed = findLong(r, "recoveryWindowElapsedMs");
        Long recLimit = findLong(r, "recoveryWindowLimitMs");
        List<Object> recSeqs = firstListByKeys(r, "recoveryFreshSnapshotSeqs");
        String recExhId = stringField(r, "recoveryExhaustionRequestId");
        long limit = recLimit == null ? 10_000L : recLimit.longValue();
        boolean recoveryBoundOk = recSends != null && recSends.longValue() == 4L
                && recAccepted != null && recAccepted.longValue() == 3L
                && recSeqs != null && recSeqs.size() == 3
                && recLimit != null && recLimit.longValue() == 10_000L
                && recElapsed != null && recElapsed.longValue() >= 0L
                && recElapsed.longValue() <= limit
                && "p2-recovery-resync-4".equals(recExhId);
        if (!recoveryBoundOk) {
            fails.add("boundedRecoveryNotEvidenced (sends=" + recSends + " accepted=" + recAccepted
                    + " seqs=" + recSeqs + " elapsedMs=" + recElapsed + " limitMs=" + recLimit
                    + " exhaustionRequestId=" + recExhId + ")");
        }
        measured.put("headlessDiscardEvidenced", discardEvidenced);
        measured.put("discardedAttemptAbsentFromCompleted", firstAbsent);
        measured.put("freshAttemptPresentInCompleted", freshPresent);
        measured.put("freshAttemptSameLineageFreshSeq", freshLineageOk);
        measured.put("recoveryResyncSends", recSends == null ? "missing" : recSends.toString());
        measured.put("recoveryAcceptedAttempts", recAccepted == null ? "missing" : recAccepted.toString());
        measured.put("recoveryFreshSnapshotSeqs", recSeqs == null ? "missing" : recSeqs.toString());
        measured.put("recoveryWindowElapsedMs", recElapsed == null ? "missing" : recElapsed.toString());
        measured.put("recoveryExhaustionRequestId", recExhId == null ? "" : recExhId);
        // Delta binding: base == ACKed version and seq > ACKed seq. Primary
        // route uses the actual report shape (deltaAfterAck vs freshAttempt);
        // the generic anywhere-search is the fallback for flatter reports.
        boolean[] delta = findDeltaBinding(r);
        Map<String, Object> deltaEntry = asObject(findValue(r, "deltaAfterAck"));
        if (deltaEntry != null && freshEntry != null) {
            Long baseVer = longField(deltaEntry, "baseContentVersion");
            Long ackedVer = longField(freshEntry, "contentVersion");
            Long dSeq = longField(deltaEntry, "seq");
            Long ackSeq = longField(freshEntry, "seq");
            delta[0] = baseVer != null && baseVer.equals(ackedVer);
            delta[1] = dSeq != null && ackSeq != null && dSeq.longValue() > ackSeq.longValue();
            measured.put("deltaBaseContentVersion", baseVer == null ? "missing" : baseVer.toString());
            measured.put("freshAttemptContentVersion", ackedVer == null ? "missing" : ackedVer.toString());
            measured.put("deltaSeq", dSeq == null ? "missing" : dSeq.toString());
            measured.put("freshAttemptSeq", ackSeq == null ? "missing" : ackSeq.toString());
        }
        measured.put("deltaBaseEqualsAckedVersion", delta[0]);
        measured.put("deltaSeqGreaterThanAckedSeq", delta[1]);
        if (!delta[0]) { fails.add("no delta with baseContentVersion==ackedVersion"); }
        if (!delta[1]) { fails.add("no delta with seq>ackedSeq"); }
        measured.put("connectionCount", connCount);
        measured.put("negotiatedCaps", new ArrayList<>(new TreeSet<>(caps)));
        measured.put("subFailures", sanitize(String.join(";", fails)));
        return fails.isEmpty();
    }

    private boolean verifyLegacyReport(Map<String, Object> r, Map<String, Object> measured) {
        List<String> fails = new ArrayList<>();
        if (!Boolean.TRUE.equals(boolField(r, "completed"))) { fails.add("completed!=true"); }
        if (!errorsEmpty(r)) { fails.add("errors not empty"); }
        String username = stringField(r, "username");
        if (!"fugubot2".equals(username)) { fails.add("username!=fugubot2"); }
        // Hello facts (top-level or anywhere true).
        requireTrueFlag(r, fails, "connected", "connected");
        requireTrueFlag(r, fails, "configurationCompleted", "configurationCompleted");
        requireTrueFlag(r, fails, "coreHello", "fuguCoreHelloChallengeReceived", "helloChallengeReceived");
        requireTrueFlag(r, fails, "blocksServerHelloReceived", "blocksServerHelloReceived");
        Set<String> caps = collectCaps(r);
        if (caps.isEmpty()) { fails.add("no caps observed"); }
        if (caps.contains("v1_chunk_split")) { fails.add("legacy negotiated v1_chunk_split"); }
        Boolean ack = findBool(r, "legacyAckSent", "ackSentByLegacy", "legacyClientAckSent");
        // ackSent generic is only consulted when no legacy-specific field exists.
        if (ack == null) {
            ack = findBool(r, "ackSent");
        }
        if (ack == null || ack.booleanValue()) { fails.add("legacyAckSent must be present and false"); }
        Long splitFrames = findLong(r, "receivedSplitFrames", "splitFramesReceived",
                "chunkSplitFramesReceived", "splitPartFramesReceived");
        if (splitFrames == null || splitFrames.longValue() != 0L) { fails.add("receivedSplitFrames must be 0"); }
        boolean gensOk = legacyChunkGenProgressionObserved(r, measured);
        if (!gensOk) { fails.add("need >=2 snapshot generations with increasing chunkGen for the same chunk"); }
        measured.put("username", username == null ? "" : username);
        measured.put("negotiatedCaps", new ArrayList<>(new TreeSet<>(caps)));
        measured.put("legacyAckSent", ack == null ? "missing" : ack.toString());
        measured.put("receivedSplitFrames", splitFrames == null ? "missing" : splitFrames.toString());
        measured.put("subFailures", sanitize(String.join(";", fails)));
        return fails.isEmpty();
    }

    /**
     * Legacy viewer must keep receiving the old single chunk_snapshot across a
     * shared chunkGen update: prove the same chunk (worldKey, chunkX, chunkZ)
     * was observed with two distinct chunkGen values (higher later), or fall
     * back to the report's distinct generation list when per-frame coords are
     * absent.
     */
    private boolean legacyChunkGenProgressionObserved(Map<String, Object> r, Map<String, Object> measured) {
        Object snapsObj = r.get("snapshots");
        if (snapsObj instanceof List<?> snaps && !snaps.isEmpty()) {
            Map<String, TreeSet<Long>> gensByChunk = new LinkedHashMap<>();
            for (Object o : snaps) {
                Map<String, Object> e = asObject(o);
                if (e == null) {
                    continue;
                }
                Long g = firstLongFieldByAliases(e, "chunkGen", "chunkGeneration", "generation");
                String wk = stringField(e, "worldKey");
                Long cx = longField(e, "chunkX");
                Long cz = longField(e, "chunkZ");
                if (g != null && wk != null && cx != null && cz != null) {
                    gensByChunk.computeIfAbsent(wk + "|" + cx + "|" + cz, k -> new TreeSet<>()).add(g);
                }
            }
            for (Map.Entry<String, TreeSet<Long>> e : gensByChunk.entrySet()) {
                TreeSet<Long> gs = e.getValue();
                if (gs.size() >= 2 && gs.last() > gs.first()) {
                    measured.put("legacyChunkGenProgress", e.getKey() + ":" + gs.first() + "->" + gs.last());
                    measured.put("legacyDistinctChunkGens", new ArrayList<>(gs));
                    return true;
                }
            }
        }
        for (String key : List.of("distinctChunkGensObserved", "distinctChunkGens",
                "chunkGenerations", "snapshotGenerations")) {
            Object v = r.get(key);
            if (v instanceof List<?> list) {
                TreeSet<Long> gens = new TreeSet<>();
                for (Object o : list) {
                    if (o instanceof Number n) {
                        gens.add(Long.valueOf(n.longValue()));
                    }
                }
                if (gens.size() >= 2 && gens.last() > gens.first()) {
                    measured.put("legacyChunkGenProgress", "distinct-list:" + gens.first() + "->" + gens.last());
                    measured.put("legacyDistinctChunkGens", new ArrayList<>(gens));
                    return true;
                }
            }
        }
        return false;
    }

    private void requireTrueFlag(Object root, List<String> fails, String label, String... keys) {
        Boolean v = findBool(root, keys);
        if (!Boolean.TRUE.equals(v)) {
            fails.add(label + "!=true");
        }
    }

    private static boolean sameChunkCoords(Map<String, Object> a, Map<String, Object> b) {
        if (a == null || b == null) {
            return false;
        }
        String aw = stringField(a, "worldKey");
        String bw = stringField(b, "worldKey");
        Long ax = longField(a, "chunkX");
        Long bx = longField(b, "chunkX");
        Long az = longField(a, "chunkZ");
        Long bz = longField(b, "chunkZ");
        return aw != null && aw.equals(bw)
                && ax != null && ax.equals(bx)
                && az != null && az.equals(bz);
    }

    /**
     * True when a completedSnapshots row matches the full server-authoritative
     * attempt tuple of needle (world/chunk coords, subscription epoch, chunk
     * generation, seq, content version).
     */
    private static boolean completedSnapshotsContainTuple(List<Object> rows, Map<String, Object> needle) {
        if (rows == null || needle == null) {
            return false;
        }
        for (Object o : rows) {
            Map<String, Object> row = asObject(o);
            if (row == null || !sameChunkCoords(row, needle)) {
                continue;
            }
            Long rep = longField(row, "subscriptionEpoch");
            Long nep = longField(needle, "subscriptionEpoch");
            Long rgen = longField(row, "chunkGen");
            Long ngen = longField(needle, "chunkGen");
            Long rseq = longField(row, "seq");
            Long nseq = longField(needle, "seq");
            Long rver = longField(row, "contentVersion");
            Long nver = longField(needle, "contentVersion");
            if (rep != null && rep.equals(nep) && rgen != null && rgen.equals(ngen)
                    && rseq != null && rseq.equals(nseq)
                    && rver != null && rver.equals(nver)) {
                return true;
            }
        }
        return false;
    }

    private boolean[] findDeltaBinding(Object root) {
        boolean[] out = {false, false};
        findDeltaBindingRec(root, out, 0);
        return out;
    }

    private void findDeltaBindingRec(Object node, boolean[] out, int depth) {
        if (depth > 12 || node == null) {
            return;
        }
        if (node instanceof Map<?, ?> m) {
            Map<String, Object> map = asObject(m);
            if (map != null) {
                Long base = firstLongFieldByAliases(map, "baseContentVersion", "baseVersion", "deltaBaseContentVersion", "point2BaseContentVersion");
                Long acked = firstLongFieldByAliases(map, "ackedVersion", "ackedContentVersion", "ackContentVersion", "baseAckedVersion");
                Long seq = firstLongFieldByAliases(map, "seq", "deltaSeq", "frameSeq", "point2Seq", "sentSeq");
                Long ackedSeq = firstLongFieldByAliases(map, "ackedSeq", "ackSeq", "lastAckedSeq", "acknowledgedSeq");
                if (base != null && acked != null && base.equals(acked)) {
                    out[0] = true;
                }
                if (seq != null && ackedSeq != null && seq.longValue() > ackedSeq.longValue()) {
                    out[1] = true;
                }
                for (Object v : map.values()) {
                    findDeltaBindingRec(v, out, depth + 1);
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object v : list) {
                findDeltaBindingRec(v, out, depth + 1);
            }
        }
    }

    private List<Long> findChunkGens(Object root) {
        List<Long> best = new ArrayList<>();
        for (String key : List.of("snapshots", "distinctChunkGensObserved", "receivedSnapshots",
                "snapshotGens", "generations", "snapshotGenerations", "chunkSnapshots",
                "receivedGenerations")) {
            Object v = findValue(root, key);
            if (!(v instanceof List<?> list)) {
                continue;
            }
            List<Long> extracted = new ArrayList<>();
            for (Object o : list) {
                if (o instanceof Long l) {
                    extracted.add(l);
                } else if (o instanceof Number n) {
                    extracted.add(n.longValue());
                } else {
                    Map<String, Object> mm = asObject(o);
                    Long g = mm == null ? null : firstLongFieldByAliases(mm, "chunkGen", "chunkGeneration", "generation");
                    if (g != null) {
                        extracted.add(g);
                    }
                }
            }
            if (extracted.size() > best.size()) {
                best = extracted;
            }
        }
        return best;
    }

    private boolean errorsEmpty(Map<String, Object> r) {
        if (r == null) {
            return false;
        }
        Object e = r.get("errors");
        if (e instanceof List<?> list) {
            return list.isEmpty();
        }
        if (e == null) {
            return false;
        }
        if (e instanceof String s) {
            return s.isBlank();
        }
        return false;
    }

    /**
     * Negotiated caps only when such lists exist anywhere in the report
     * (requested-caps lists must never masquerade as negotiated caps);
     * otherwise falls back to any caps-like list.
     */
    private Set<String> collectCaps(Object root) {
        Set<String> negotiated = new TreeSet<>();
        collectCapsRec(root, negotiated, 0, true);
        if (!negotiated.isEmpty()) {
            return negotiated;
        }
        Set<String> any = new TreeSet<>();
        collectCapsRec(root, any, 0, false);
        return any;
    }

    private void collectCapsRec(Object node, Set<String> out, int depth, boolean negotiatedOnly) {
        if (depth > 12 || node == null) {
            return;
        }
        if (node instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String key = String.valueOf(e.getKey()).toLowerCase(Locale.ROOT);
                Object v = e.getValue();
                boolean keyOk = negotiatedOnly
                        ? (key.contains("negotiated") && key.contains("cap"))
                        : key.contains("cap");
                if (keyOk && v instanceof List<?> list) {
                    for (Object item : list) {
                        if (item instanceof String s) {
                            out.add(s.trim().toLowerCase(Locale.ROOT));
                        }
                    }
                }
                collectCapsRec(v, out, depth + 1, negotiatedOnly);
            }
        } else if (node instanceof List<?> list) {
            for (Object v : list) {
                collectCapsRec(v, out, depth + 1, negotiatedOnly);
            }
        }
    }

    // ------------------------------------------------------------------ probe

    private void checkProbeResult() {
        Map<String, Object> measured = new LinkedHashMap<>();
        if (probeJson == null) {
            addCheck("probe-result", false, "probe result missing or unparseable", measured);
            return;
        }
        String schema = stringField(probeJson, "schema");
        String pCase = firstStringField(probeJson, "caseId", "case");
        String pRunExec = stringField(probeJson, "runExecutionId");
        String commandId = stringField(probeJson, "commandId");
        Boolean okFlag = boolField(probeJson, "ok");
        Object error = probeJson.get("error");
        boolean errorEmpty = error == null || (error instanceof String s && s.isBlank());
        if (!errorEmpty && probeJson.get("errors") instanceof List<?> el && el.isEmpty()) {
            errorEmpty = true;
        }
        List<Object> checksList = listField(probeJson, "checks");
        long checkCount = checksList == null ? -1L : checksList.size();
        long failedChecks = 0L;
        List<String> failedIds = new ArrayList<>();
        List<String> checkIds = new ArrayList<>();
        if (checksList != null) {
            for (Object o : checksList) {
                Map<String, Object> c = asObject(o);
                String id = c == null ? null : firstStringField(c, "id", "name");
                Boolean passed = c == null ? null : firstBoolField(c, "passed", "ok");
                if (id != null && !id.isBlank()) {
                    checkIds.add(id);
                }
                if (!Boolean.TRUE.equals(passed)) {
                    failedChecks++;
                    failedIds.add(id == null ? "?" : id);
                }
            }
        }
        String fileName = probeResultPath.getFileName() == null ? "" : probeResultPath.getFileName().toString();
        boolean commandMatchesFile = commandId != null && !commandId.isBlank()
                && fileName.startsWith("result-") && fileName.endsWith(".json")
                && fileName.substring("result-".length(), fileName.length() - ".json".length())
                        .equals(commandId);
        List<String> requiredProbeIds = requiredProbeCheckIds(caseId);
        List<String> missingRequiredProbeIds = new ArrayList<>();
        for (String requiredId : requiredProbeIds) {
            if (!checkIds.contains(requiredId)) {
                missingRequiredProbeIds.add(requiredId);
            }
        }
        boolean ok = "b233b-p2-probe-result/v1".equals(schema)
                && caseId.equals(pCase)
                && pRunExec != null && pRunExec.equals(runExecutionId)
                && Boolean.TRUE.equals(okFlag) && errorEmpty
                && checksList != null && !checksList.isEmpty() && failedChecks == 0L
                && missingRequiredProbeIds.isEmpty()
                && commandId != null && !commandId.isBlank() && commandMatchesFile;
        measured.put("schema", schema == null ? "" : schema);
        measured.put("caseId", pCase == null ? "" : pCase);
        measured.put("runExecutionIdMatches", pRunExec != null && pRunExec.equals(runExecutionId));
        measured.put("runExecutionIdPresent", pRunExec != null);
        measured.put("ok", okFlag == null ? "missing" : okFlag.toString());
        measured.put("errorEmpty", errorEmpty);
        measured.put("checkCount", checkCount);
        measured.put("failedCheckCount", failedChecks);
        measured.put("failedCheckIds", sanitize(String.join(",", failedIds)));
        measured.put("checkIds", sanitize(String.join(",", checkIds)));
        measured.put("requiredCheckIds", sanitize(String.join(",", requiredProbeIds)));
        measured.put("missingRequiredCheckIds", sanitize(String.join(",", missingRequiredProbeIds)));
        measured.put("commandId", commandId == null ? "" : commandId);
        measured.put("commandIdMatchesFile", commandMatchesFile);
        addCheck("probe-result", ok,
                ok ? "probe result schema/caseId/runExecutionId bind this run, ok=true, error empty, every plan-required case check id is present and passed (case-specific disk facts are independently re-derived in the case check, never taken from probe PASS words)"
                        : "probe result missing/unparseable, identity mismatch, ok!=true, error present, a plan-required case check id is missing/failed, or another probe check failed",
                measured);
    }

    /**
     * Plan-required probe check IDs per case: the probe result must not pass
     * when a handler silently omits a plan-mandated check item.
     */
    private static List<String> requiredProbeCheckIds(String caseId) {
        if (caseId == null) {
            return List.of();
        }
        return switch (caseId) {
            case "P2-01-ANCHOR" -> List.of(
                    "pre_target_set_fixed", "pre_delete_submitted_inventory_unchanged",
                    "draft_directory_deleted", "disk_probes_absent_proved",
                    "target_set_proved_released_one_diff", "snapshot_issuing_boundary_published",
                    "referenced_snapshot_deleted_nonissuing_halted");
            case "P2-01B-ANCHOR-ORPHAN" -> List.of(
                    "orphan_snapshot_preserved_wal_unchanged");
            case "P2-02-BASE-GUARD" -> List.of(
                    "gateway_absent_proved", "gateway_present_verified",
                    "gateway_content_change_corrupt", "gateway_fixture_restored_verified",
                    "gateway_root_missing_unreadable_unknown",
                    "unreadable_root_publish_class0_halt_zero_append",
                    "blocks_root_restored_after_attempt");
            case "P2-03-RUNTIME-GATE" -> List.of(
                    "gate_initially_open", "open_local_handoff_and_linearize",
                    "open_external_handoff", "permits_granted_before_drain",
                    "drain_rejects_new_grants", "drain_rejects_new_work_and_wrong_boundary",
                    "drain_allows_same_boundary_terminal_handoff_rejected",
                    "snapshot_for_preservation_enumerates_live_permits_before_halt",
                    "trigger_halt_overwrites_draining_o1",
                    "seal_all_handed_off_unknown_after_halt",
                    "post_halt_studio_operation_rejected_zero_writes");
            case "P2-06-PHYSICAL" -> List.of(
                    "fixture_def_ensured", "preconfirmed_other_cell",
                    "place_begin_non_subtracting_first_tx",
                    "place_world_observed_submitted_together", "place_commit_contractI",
                    "place_abort_contractII_1", "place_abort_contractII_2",
                    "contract_mismatch_rejected_no_write",
                    "contract_mismatch_cleaned_by_correct_abort", "pulse_subject_placed",
                    "pulse_start_begin_prepared_closure",
                    "pulse_start_live_closure_never_released",
                    "pulse_extend_begin_pending_only", "pulse_extending_exclusivity_cas",
                    "pulse_extend_commit_new_timer_only_after_commit",
                    "pulse_restore_begin_restoring",
                    "pulse_restore_mca_only_releases_closure",
                    "pulse_start_live_rejects_mca_claim",
                    "logical_delete_durable_tombstone_pending");
            case "P2-07-FAILURE-CLASSES" -> List.of(
                    "classify_pre_commit_rollback", "classify_local_commit_outcome_unknown",
                    "classify_unknown_intent_committed", "classify_anchor_sync_failed",
                    "classify_class4_outranks_class1", "class1_precommit_rejection_no_write",
                    "class3_mark_unknown_quarantine",
                    "noop_proof_incomplete_and_mismatched_rejected",
                    "noop_proof_complete_retirement",
                    "wal_db_checkpoint_23_24_match",
                    "checkpoint_single_column_tamper_detected",
                    "class4_anchor_sync_failed_after_local_commit",
                    "post_class4_operation_rejected");
            case "P2-07B-LOCAL-UNKNOWN" -> List.of(
                    "local_unknown_halt_and_return",
                    "local_unknown_rows_observed_not_asserted",
                    "local_unknown_further_operations_rejected");
            case "P2-08-PLAYER-R01" -> List.of(
                    "dat_absent_state", "dat_clean_state", "dat_markers_state",
                    "dat_owner_mismatch_state", "dat_corrupt_state",
                    "pre_effect_absence_vanilla_save_true",
                    "pre_effect_absence_nonce_false", "pre_effect_absence_receipt_false",
                    "pre_effect_absence_asset_gen_change_false",
                    "online_fugubot1_dat_after_save",
                    "evaluation_gen0_markers_startup_contradiction",
                    "evaluation_gen0_markers_phase2_candidate",
                    "evaluation_gen0_markers_halted_readonly",
                    "lineage_g0_before_any_allocation",
                    "lineage_g2_current_attempt_reserved",
                    "lineage_g1_after_no_effect_and_bijection_holds",
                    "lineage_commit_generation_and_bijection",
                    "bijection_violation_detected",
                    "first_place_1tx_atomic_parent_reservation",
                    "first_debit_1tx_atomic_parent_reservation",
                    "debit_prepared_no_effect_close",
                    "debit_begin_rejected_rolls_back_atomically",
                    "first_grant_1tx_atomic_g2",
                    "grant_prepared_no_effect_restores_paid_pending",
                    "grant_rebegin_fresh_attempt_generation_right_kept",
                    "dat_fixture_final_disk_hashes");
            case "P2-09-BREAK-R04" -> List.of(
                    "break_skip_terminates_at_boundary1",
                    "break_second_attempt_rejected",
                    "break_boundary1_pending_for_survival_drop",
                    "boundary3_cannot_start_before_boundary2_observed",
                    "break_boundary2_submitted_to_observed",
                    "break_boundary3_denied_post_boundary_zero_effects_only",
                    "break_boundary3_fired", "break_boundary3_unknown_partial_no_replay",
                    "entry2_close_pending_after_drop_unknown_keeps_old_fence",
                    "entry2_second_close_rejected",
                    "entry2_unconfirmed_anchor_rejected_no_writes",
                    "entry2_confirmed_close_succeeds_after_rejection",
                    "logical_delete_blocked_pending_drop_fence",
                    "logical_delete_blocked_boundary_reserved_brk_fence",
                    "logical_delete_blocked_executing_brk_fence",
                    "logical_delete_blocked_unknown_partial_brk_fence",
                    "logical_delete_blocked_drop_unknown_brk_reconcile_fence",
                    "logical_delete_blocked_by_unresolved_break_and_drop",
                    "logical_delete_after_release_durable_columns");
            case "P2-N01-CHUNK-SYNC" -> List.of(
                    "both_viewer_sessions_discovered", "legacy_active_without_ack_wait",
                    "split_awaiting_delta_withheld",
                    "split_resync_fresh_seq_then_active",
                    "point2_fresh_delta_sent_after_ack",
                    "shared_gen_propagation_split_awaiting_legacy_active",
                    "split_new_gen_ack_active",
                    "old_gen_resync_recovers_current_gen_active",
                    "future_applied_seq_suspends_split_only",
                    "resubscribe_base_missing_limit_then_active");
            case "P2-CONTRACT" -> List.of(
                    "contract_runtime_running", "contract_gates_1_to_7_passed",
                    "contract_custom_block_service_registered",
                    "contract_map_query_spi_unregistered",
                    "contract_custom_block_snapshot_initialized");
            default -> List.of();
        };
    }

    // ------------------------------------------------------------------ contract

    private Map<String, Object> contractCheckObserved(List<Object> checksList, String id) {
        if (checksList == null) {
            return null;
        }
        for (Object o : checksList) {
            Map<String, Object> c = asObject(o);
            String cid = c == null ? null : firstStringField(c, "id", "name");
            if (id.equals(cid)) {
                return asObject(c.get("observed"));
            }
        }
        return null;
    }

    private void checkContractReport() {
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean requiredCase = "P2-CONTRACT".equals(caseId);
        if (contractJson == null) {
            contractFactsOk = false;
            contractFactsComputed = true;
            addCheck("contract-report", false,
                    "P2-CONTRACT case requires --contract-report, but it is missing or unparseable", measured);
            return;
        }
        String schema = stringField(contractJson, "schema");
        Boolean allPassed = firstBoolField(contractJson, "allPassed", "passed");
        Long failedCount = longField(contractJson, "failedCount");
        List<Object> checksList = listField(contractJson, "checks");
        Set<String> passedIds = new HashSet<>();
        Set<String> presentIds = new HashSet<>();
        long badEntries = 0L;
        if (checksList != null) {
            for (Object o : checksList) {
                Map<String, Object> c = asObject(o);
                String id = c == null ? null : firstStringField(c, "id", "name");
                Boolean passed = c == null ? null : firstBoolField(c, "passed", "ok");
                if (id == null || id.isBlank()) {
                    badEntries++;
                    continue;
                }
                presentIds.add(id);
                if (Boolean.TRUE.equals(passed)) {
                    passedIds.add(id);
                }
            }
        }
        Set<String> missing = new TreeSet<>(CONTRACT_REQUIRED_IDS);
        missing.removeAll(presentIds);
        Set<String> notPassed = new TreeSet<>(CONTRACT_REQUIRED_IDS);
        notPassed.removeAll(passedIds);
        boolean idsOk = checksList != null && !checksList.isEmpty() && badEntries == 0L
                && missing.isEmpty() && notPassed.isEmpty();
        boolean headerOk = schema != null && !schema.isBlank()
                && Boolean.TRUE.equals(allPassed)
                && (failedCount == null || failedCount.longValue() == 0L);
        // Independent report-internal observations, scoped to the actual
        // contract checks: DDL24_TABLES coveredTables/tableCount, PLACE16
        // observed.matrix rows, top-level v1SqlSha256.
        String v1Sha = stringField(contractJson, "v1SqlSha256");
        if (v1Sha == null) {
            Map<String, Object> coreV1Obs = contractCheckObserved(checksList, "CORE_V1_SCHEMA");
            v1Sha = coreV1Obs == null ? null : stringField(coreV1Obs, "v1SqlSha256");
        }
        if (v1Sha == null) {
            v1Sha = findStringByKeyFragments(contractJson, List.of("v1"), List.of("sha"));
        }
        Long tableCoverage = null;
        Map<String, Object> ddlObs = contractCheckObserved(checksList, "DDL24_TABLES");
        if (ddlObs != null) {
            tableCoverage = firstLongField(ddlObs, "coveredTables", "tableCount");
        }
        if (tableCoverage == null) {
            tableCoverage = findLongByKeyFragments(contractJson, List.of("table"),
                    List.of("count", "covered", "coverage", "total"));
        }
        Long matrixRows = null;
        Map<String, Object> placeObs = contractCheckObserved(checksList, "PLACE16");
        if (placeObs != null && placeObs.get("matrix") instanceof List<?> matrixList) {
            matrixRows = (long) matrixList.size();
        }
        if (matrixRows == null) {
            List<Object> matrix = firstListByKeys(contractJson, "matrix", "placeMatrix", "matrix16",
                    "combinations", "place16Matrix");
            if (matrix != null) {
                matrixRows = (long) matrix.size();
            }
        }
        boolean observationsOk = v1Sha != null && HEX64.matcher(v1Sha.trim().toLowerCase(Locale.ROOT)).matches()
                && Long.valueOf(24L).equals(tableCoverage) && Long.valueOf(16L).equals(matrixRows);
        // Independent V1 SQL file hash: fail closed unless a non-symlink file is
        // resolved (explicit --v1-sql or a path present in the report) and its
        // on-disk SHA-256 equals the reported SHA-256.
        String v1Independent = "";
        boolean v1FileOk = false;
        Path v1Path = v1SqlPath;
        String v1PathText = stringField(contractJson, "v1Sql");
        if (v1PathText == null) {
            v1PathText = findStringByKeyFragments(contractJson, List.of("v1sql"), List.of("path"));
        }
        if (v1Path == null && v1PathText != null && !v1PathText.isBlank()) {
            Path cand = Path.of(v1PathText);
            List<Path> tries = new ArrayList<>();
            if (cand.isAbsolute()) {
                tries.add(cand.normalize());
            } else {
                tries.add(Path.of(System.getProperty("user.dir")).resolve(cand).normalize());
                tries.add(runDir.resolve(cand).normalize());
            }
            for (Path t : tries) {
                if (Files.isRegularFile(t, LinkOption.NOFOLLOW_LINKS)) {
                    v1Path = t;
                    break;
                }
            }
        }
        if (v1Path != null && !Files.isSymbolicLink(v1Path)
                && Files.isRegularFile(v1Path, LinkOption.NOFOLLOW_LINKS)) {
            try {
                v1Independent = sha256Hex(v1Path);
                v1FileOk = v1Sha != null && v1Independent.equalsIgnoreCase(v1Sha.trim());
            } catch (IOException ex) {
                v1FileOk = false;
            }
        } else {
            v1FileOk = false;
        }
        boolean ok = headerOk && idsOk && observationsOk && v1FileOk && (!requiredCase || contractReportPath != null);
        contractFactsOk = ok;
        contractFactsComputed = true;
        measured.put("schema", schema == null ? "" : schema);
        measured.put("allPassed", allPassed == null ? "missing" : allPassed.toString());
        measured.put("failedCount", failedCount == null ? "missing" : failedCount.toString());
        measured.put("missingRequiredIds", sanitize(missing.toString()));
        measured.put("notPassedRequiredIds", sanitize(notPassed.toString()));
        measured.put("badCheckEntries", badEntries);
        measured.put("v1SqlSha256InReport", v1Sha == null ? "" : sanitize(v1Sha));
        measured.put("v1SqlSha256Independent", v1Independent);
        measured.put("tableCoverageObserved", tableCoverage == null ? "missing" : tableCoverage.toString());
        measured.put("placeMatrixRowsObserved", matrixRows == null ? "missing" : matrixRows.toString());
        addCheck("contract-report", ok,
                ok ? "contract report schema/allPassed/failedCount are sound, every required check id (VEC1..5, VEC4_23_24, DDL24_TABLES, TRIGGERS2, SHORT_FENCE, PLACE16, SAVE_ANOMALIES, CORE_V1_SCHEMA, CORE_PAYLOAD_HASH, ANCHOR_RECAPTURE, ANCHOR_UNREADABLE, FAILURE_REAL_STATE, CHECKPOINT_23_24) is present and passed, report observations show the V1 SQL SHA, 24-table coverage and 16-row PLACE matrix, and any supplied V1 SQL file hashes independently to the reported SHA"
                        : "contract report missing/mislabelled, a required check id is absent or not passed, or V1-SQL/24-table/16-row observations are absent or mismatched",
                measured);
    }

    // ------------------------------------------------------------------ tools

    private void checkP2Tools() throws IOException {
        List<String> fails = new ArrayList<>();
        List<Object> entries = new ArrayList<>();
        int[] found = {0};
        if (toolsJson != null) {
            harvestToolEntries(toolsJson, entries, found);
        }
        // Flat name->sha maps without paths: resolve by basename search inside the work dir.
        if (entries.isEmpty() && toolsJson != null) {
            harvestFlatToolMap(toolsJson, entries);
        }
        long checkedFiles = 0L;
        long matched = 0L;
        for (Object o : entries) {
            Map<String, Object> e = asObject(o);
            if (e == null) {
                continue;
            }
            String sha = firstStringField(e, "sha256", "sha", "hash", "digest");
            String pathText = firstStringField(e, "path", "file", "jar", "location", "name");
            String name = firstStringField(e, "name", "tool", "id");
            if (sha == null || pathText == null || !HEX64.matcher(sha).matches()) {
                fails.add("malformed-tool-entry:" + (name == null ? "?" : sanitize(name)));
                continue;
            }
            Path resolved = resolveToolPath(pathText);
            if (resolved == null || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(resolved) || !isInsideCi(runDir, resolved.toAbsolutePath().normalize())) {
                fails.add("tool-file-missing-or-outside-workdir:" + sanitize(relDisplay(Path.of(pathText))));
                continue;
            }
            checkedFiles++;
            if (sha256Hex(resolved).equals(sha)) {
                matched++;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", name == null ? pathText : name);
                row.put("path", relDisplay(resolved));
                row.put("sha256", sha);
                row.put("matched", true);
                entries.set(entries.indexOf(o), row);
            } else {
                fails.add("tool-sha-mismatch:" + sanitize(relDisplay(resolved)));
            }
        }
        toolsOk = toolsJson != null && !entries.isEmpty() && fails.isEmpty() && matched == entries.size();
        toolFacts = new LinkedHashMap<>();
        toolFacts.put("entryCount", (long) entries.size());
        toolFacts.put("checkedFileCount", checkedFiles);
        toolFacts.put("matchedCount", matched);
        toolFacts.put("subFailures", sanitize(String.join(";", fails)));
        List<Object> summarized = new ArrayList<>();
        for (Object o : entries) {
            summarized.add(o);
        }
        toolFacts.put("tools", summarized);
        addCheck("p2-tools-sha", toolsOk,
                toolsOk ? "every p2-tools.json tool entry resolves inside the work dir as a non-symlink file whose SHA-256 exactly matches the recorded value"
                        : "p2-tools.json missing, has no recognizable tool entries, or a tool file is missing/outside the work dir/SHA-mismatched",
                toolFacts);
    }

    private void harvestToolEntries(Object node, List<Object> out, int[] foundIgnored) {
        if (node instanceof Map<?, ?> m) {
            Map<String, Object> map = asObject(m);
            if (map == null) {
                return;
            }
            String sha = firstStringField(map, "sha256", "sha", "hash");
            String path = firstStringField(map, "path", "file", "jar", "location");
            if (sha != null && path != null) {
                out.add(map);
                return;
            }
            for (Object v : map.values()) {
                harvestToolEntries(v, out, foundIgnored);
            }
        } else if (node instanceof List<?> list) {
            for (Object v : list) {
                harvestToolEntries(v, out, foundIgnored);
            }
        }
    }

    private void harvestFlatToolMap(Map<String, Object> root, List<Object> out) {
        // {"<file>.jar": "<sha256>", ...} at any nesting level.
        harvestFlatRec(root, out, 0);
    }

    private void harvestFlatRec(Object node, List<Object> out, int depth) {
        if (depth > 6 || !(node instanceof Map<?, ?> m)) {
            return;
        }
        Map<String, Object> map = asObject(m);
        if (map == null) {
            return;
        }
        for (Map.Entry<String, Object> e : map.entrySet()) {
            Object v = e.getValue();
            if (v instanceof String s && HEX64.matcher(s).matches()
                    && (e.getKey().contains(".") || e.getKey().contains("/"))) {
                Map<String, Object> synthetic = new LinkedHashMap<>();
                synthetic.put("name", e.getKey());
                synthetic.put("path", e.getKey());
                synthetic.put("sha256", s);
                out.add(synthetic);
            } else {
                harvestFlatRec(v, out, depth + 1);
            }
        }
    }

    private Path resolveToolPath(String pathText) {
        Path p = Path.of(pathText);
        if (p.isAbsolute()) {
            return p.normalize();
        }
        Path underRun = runDir.resolve(p).normalize();
        if (Files.exists(underRun, LinkOption.NOFOLLOW_LINKS)) {
            return underRun;
        }
        // Basename search inside the work dir (tool jars under tools/).
        String base = p.getFileName() == null ? pathText : p.getFileName().toString();
        List<Path> found = new ArrayList<>();
        try (var stream = Files.walk(runDir)) {
            stream.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)
                            && f.getFileName() != null && f.getFileName().toString().equals(base))
                    .limit(5).forEach(found::add);
        } catch (IOException | RuntimeException ignored) {
            return underRun;
        }
        return found.isEmpty() ? underRun : found.get(0);
    }

    // ------------------------------------------------------------------ secrets

    private void collectSecretValues() {
        secretValues.clear();
        for (Path cfg : List.of(
                runDir.resolve("plugins").resolve("FuguBlocks").resolve("config.yml"),
                runDir.resolve("plugins").resolve("FuguCore").resolve("config.yml"))) {
            String text = readTextOrNull(cfg);
            if (text == null) {
                continue;
            }
            for (String line : text.split("\\R")) {
                String t = line.strip();
                int colon = t.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String key = t.substring(0, colon).strip().toLowerCase(Locale.ROOT);
                if (!key.contains("secret")) {
                    continue;
                }
                String value = t.substring(colon + 1).strip();
                if (value.length() >= 2 && ((value.startsWith("'") && value.endsWith("'"))
                        || (value.startsWith("\"") && value.endsWith("\"")))) {
                    value = value.substring(1, value.length() - 1).strip();
                }
                if (value.length() >= 8 && !value.contains("${")) {
                    secretValues.add(value);
                }
            }
        }
    }

    private void checkSecrets() {
        List<String> scanned = new ArrayList<>();
        boolean leak = false;
        // Scan every input JSON raw text and both paper logs (live configs and
        // runtime/*.secret files are deliberately excluded: they hold the
        // secrets by design and are never copied into evidence).
        for (Map.Entry<String, String> e : inputRawText.entrySet()) {
            scanned.add(relDisplay(Path.of(e.getKey())));
            if (textLeaksSecret(e.getValue())) {
                leak = true;
            }
        }
        // WAL/mirror are evidence-bearing files: scan them for exact secret values too.
        if (anchorDir != null) {
            for (String name : List.of("external-anchor.wal.jsonl", "external-anchor.json")) {
                String t = readTextOrNull(anchorDir.resolve(name));
                if (t != null) {
                    scanned.add("external-anchor/" + name);
                    if (textLeaksSecret(t)) {
                        leak = true;
                    }
                }
            }
        }
        boolean jsonTreeLeak = credentialLeakInTree(sourceJson) || credentialLeakInTree(baseJson)
                || credentialLeakInTree(initJson) || credentialLeakInTree(toolsJson)
                || credentialLeakInTree(effectiveJson) || credentialLeakInTree(observationsJson)
                || credentialLeakInTree(probeJson) || credentialLeakInTree(contractJson);
        for (Map<String, Object> w : wireJsons) {
            if (credentialLeakInTree(w)) {
                jsonTreeLeak = true;
            }
        }
        boolean ok = !leak && !jsonTreeLeak;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("scannedFileCount", (long) scanned.size());
        measured.put("scannedFiles", sanitize(String.join(",", scanned)));
        measured.put("excludedByDesign", "plugins/FuguCore/config.yml, plugins/FuguBlocks/config.yml, runtime/*.secret");
        measured.put("liveSecretValueCountCheckedInternally", (long) secretValues.size());
        measured.put("credentialShapeInTree", jsonTreeLeak);
        addCheck("secrets-no-leak", ok,
                ok ? "no Bearer/Authorization/api-key/webhook/sk-token shapes and no live config secret value appears in any scanned JSON or paper log; secret-bearing config/secret files were excluded from scanning and are represented by SHA-256 only"
                        : "credential-shaped material or a live secret value was found in scanned evidence",
                measured);
    }

    private boolean textLeaksSecret(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (String secret : secretValues) {
            if (!secret.isBlank() && text.contains(secret)) {
                return true;
            }
        }
        for (Pattern p : SECRET_SHAPE_PATTERNS) {
            if (p.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    private boolean leakInText(String text) {
        return textLeaksSecret(text);
    }

    private String redactLeaks(String text) {
        String out = text;
        for (String secret : secretValues) {
            if (!secret.isBlank()) {
                out = out.replace(secret, "[redacted]");
            }
        }
        for (Pattern p : SECRET_SHAPE_PATTERNS) {
            out = p.matcher(out).replaceAll("[redacted]");
        }
        return out;
    }

    private boolean credentialLeakInTree(Object node) {
        if (node instanceof Map<?, ?> m) {
            Map<String, Object> map = asObject(m);
            if (map == null) {
                return false;
            }
            for (Map.Entry<String, Object> e : map.entrySet()) {
                String k = e.getKey().toLowerCase(Locale.ROOT);
                Object v = e.getValue();
                if (v instanceof String s && !s.isBlank()
                        && (k.equals("secret") || k.equals("password") || k.equals("api-key")
                        || k.equals("apikey") || k.equals("api_key") || k.equals("hmac-secret")
                        || k.endsWith("-secret") || k.endsWith("_secret"))) {
                    // A secret-named key carrying a real string value in evidence is a leak.
                    // Boolean/count placeholders are not strings and pass here.
                    if (!s.equalsIgnoreCase("true") && !s.equalsIgnoreCase("false") && !s.equalsIgnoreCase("null")) {
                        // Length>=8 string values are treated as material; short labels are not.
                        if (s.length() >= 8 && HEX64.matcher(s.toLowerCase(Locale.ROOT)).matches()) {
                            return true;
                        }
                        if (s.length() >= 16) {
                            return true;
                        }
                    }
                }
                if (credentialLeakInTree(v)) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof List<?> list) {
            for (Object v : list) {
                if (credentialLeakInTree(v)) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof String s) {
            for (Pattern p : SECRET_SHAPE_PATTERNS) {
                if (p.matcher(s).find()) {
                    return true;
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ DB + anchor loading

    private void loadDbAndAnchor() throws IOException {
        // Discovery from the live FuguBlocks config (values only; file never emitted).
        Map<String, String> liveCfg = parseLiveBlocksConfigPaths();
        String dbPathText = liveCfg.get("blocks-db-path");
        String anchorText = liveCfg.get("external-anchor-dir");
        String gatewayText = liveCfg.get("gateway-blocks-root");
        anchorDir = anchorText == null ? runDir.resolve("external-anchor")
                : resolveCfgPath(anchorText);
        gatewayRootPath = gatewayText == null ? runDir.resolve("blocks-root")
                : resolveCfgPath(gatewayText);
        liveDbPath = null;
        if (dbPathText != null) {
            Path cand = resolveCfgPath(dbPathText);
            if (Files.isRegularFile(cand, LinkOption.NOFOLLOW_LINKS)) {
                liveDbPath = cand;
            }
        }
        if (liveDbPath == null) {
            Path def = runDir.resolve("blocks-db").resolve("blocks.db");
            if (Files.isRegularFile(def, LinkOption.NOFOLLOW_LINKS)) {
                liveDbPath = def;
            }
        }
        if (liveDbPath == null) {
            List<Path> candidates = new ArrayList<>();
            try (var stream = Files.walk(runDir)) {
                stream.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)
                                && "blocks.db".equals(f.getFileName() == null ? "" : f.getFileName().toString()))
                        .forEach(candidates::add);
            } catch (IOException | RuntimeException ignored) {
                candidates.clear();
            }
            candidates.sort(Comparator.comparingInt(p -> runDir.relativize(p.toAbsolutePath().normalize()).getNameCount()));
            if (!candidates.isEmpty()) {
                liveDbPath = candidates.get(0);
            }
        }
        loadAnchorFiles();
        loadSourceAnchorBaseline();
        if (liveDbPath == null) {
            dbLoaded = false;
            dbLoadError = "live blocks.db not found (config path and work-dir search both empty)";
            return;
        }
        liveDbSha256 = sha256Hex(liveDbPath);
        liveDbSize = Files.size(liveDbPath);
        liveDbWalPresent = Files.exists(sidecar(liveDbPath, "-wal"), LinkOption.NOFOLLOW_LINKS);
        liveDbShmPresent = Files.exists(sidecar(liveDbPath, "-shm"), LinkOption.NOFOLLOW_LINKS);
        try {
            withDbCopy(liveDbPath, conn -> {
                loadDbFacts(conn, true);
                return null;
            });
            dbLoaded = true;
        } catch (Exception ex) {
            dbLoaded = false;
            dbLoadError = sanitize(ex.getMessage());
        }
        loadSourceDbBaseline();
    }

    private Map<String, String> parseLiveBlocksConfigPaths() {
        Map<String, String> out = new HashMap<>();
        Path cfg = runDir.resolve("plugins").resolve("FuguBlocks").resolve("config.yml");
        String text = readTextOrNull(cfg);
        if (text == null) {
            return out;
        }
        for (String line : text.split("\\R")) {
            String t = line.strip();
            int colon = t.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = t.substring(0, colon).strip();
            String value = t.substring(colon + 1).strip();
            if (value.length() >= 2 && ((value.startsWith("'") && value.endsWith("'"))
                    || (value.startsWith("\"") && value.endsWith("\"")))) {
                value = value.substring(1, value.length() - 1);
            }
            if (key.equals("blocks-db-path") || key.equals("external-anchor-dir")
                    || key.equals("gateway-blocks-root")) {
                out.put(key, value);
            }
        }
        return out;
    }

    private Path resolveCfgPath(String text) {
        Path p = Path.of(text);
        return p.isAbsolute() ? p.normalize() : runDir.resolve(p).normalize();
    }

    private static Path sidecar(Path db, String suffix) {
        return db.resolveSibling(db.getFileName().toString() + suffix);
    }

    private void loadAnchorFiles() throws IOException {
        walEntries.clear();
        mirrorEntry = null;
        referencedBases.clear();
        snapshotShaByBase.clear();
        snapshotFilesBySeq.clear();
        snapshotsParsed.clear();
        missingReferenced.clear();
        orphanSnapshotSeqs.clear();
        walSha256 = "";
        mirrorSha256 = "";
        if (anchorDir == null) {
            return;
        }
        Path wal = anchorDir.resolve("external-anchor.wal.jsonl");
        Path mirror = anchorDir.resolve("external-anchor.json");
        if (Files.isRegularFile(wal, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(wal)) {
            walSha256 = sha256Hex(wal);
            String text = Files.readString(wal, StandardCharsets.UTF_8);
            String body = text.startsWith("\uFEFF") ? text.substring(1) : text;
            if (!body.isBlank()) {
                for (String line : body.split("\n", -1)) {
                    String t = line.strip();
                    if (t.isEmpty()) {
                        continue;
                    }
                    try {
                        walEntries.add(MiniJson.parseObject(t));
                    } catch (RuntimeException ignored) {
                        Map<String, Object> bad = new LinkedHashMap<>();
                        bad.put("__unparseable__", true);
                        walEntries.add(bad);
                    }
                }
            }
        }
        if (Files.isRegularFile(mirror, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(mirror)) {
            mirrorSha256 = sha256Hex(mirror);
            String text = Files.readString(mirror, StandardCharsets.UTF_8).strip();
            if (!text.isBlank()) {
                try {
                    mirrorEntry = MiniJson.parseObject(text.startsWith("\uFEFF") ? text.substring(1) : text);
                } catch (RuntimeException ignored) {
                    mirrorEntry = null;
                }
            }
        }
        for (Map<String, Object> e : walEntries) {
            Long base = longField(e, "inventoryBaseAnchorSeq");
            String sha = stringField(e, "inventorySnapshotManifestSha256");
            if (base != null) {
                referencedBases.add(base);
                if (sha != null) {
                    snapshotShaByBase.put(base, sha);
                }
            }
        }
        Path snapDir = anchorDir.resolve("inventory-snapshots");
        if (Files.isDirectory(snapDir, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(snapDir)) {
            try (var stream = Files.list(snapDir)) {
                for (Path p : stream.toList()) {
                    String name = p.getFileName().toString();
                    Matcher m = ANCHOR_FILE_NAME.matcher(name);
                    if (m.matches() && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                            && !Files.isSymbolicLink(p)) {
                        try {
                            long seq = Long.parseLong(m.group(1));
                            snapshotFilesBySeq.put(seq, p);
                        } catch (NumberFormatException ignored) { }
                    }
                }
            }
        }
        for (Long base : referencedBases) {
            Path p = snapshotFilesBySeq.get(base);
            if (p == null) {
                missingReferenced.add(base);
                continue;
            }
            try {
                String fileSha = sha256Hex(p);
                String expected = snapshotShaByBase.get(base);
                if (expected != null && !expected.equals(fileSha)) {
                    // Recorded as a mismatch in anchor-common via sha comparison.
                }
                Map<String, Object> parsed = MiniJson.parseObject(
                        new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
                snapshotsParsed.put(base, parsed);
            } catch (IOException | RuntimeException ignored) {
                // Unparseable snapshot: parsed map stays absent; checks fail accordingly.
            }
        }
        for (Long seq : snapshotFilesBySeq.keySet()) {
            if (!referencedBases.contains(seq)) {
                orphanSnapshotSeqs.add(seq);
            }
        }
    }

    private void loadSourceAnchorBaseline() {
        sourceWalLineCount = -1L;
        sourceWalSha256 = "";
        sourceMirrorSha256 = "";
        sourceSnapshotSeqs.clear();
        for (SourceFileEnt f : sourceFiles) {
            String rel = f.rel();
            if (rel.endsWith("external-anchor/external-anchor.wal.jsonl")) {
                sourceWalSha256 = f.sha256();
                Path p = sourceImageDir.resolve(rel.replace('/', '\\'));
                try {
                    if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        String text = Files.readString(p, StandardCharsets.UTF_8);
                        long n = text.lines().filter(l -> !l.isBlank()).count();
                        sourceWalLineCount = n;
                    }
                } catch (IOException | RuntimeException ignored) { }
            } else if (rel.endsWith("external-anchor/external-anchor.json")) {
                sourceMirrorSha256 = f.sha256();
            } else if (rel.contains("inventory-snapshots/anchor-") && rel.endsWith(".json")) {
                Matcher m = ANCHOR_FILE_NAME.matcher(rel.substring(rel.lastIndexOf('/') + 1));
                if (m.matches()) {
                    try { sourceSnapshotSeqs.add(Long.parseLong(m.group(1))); }
                    catch (NumberFormatException ignored) { }
                }
            }
        }
        if (sourceWalLineCount < 0 && !sourceWalSha256.isBlank() && sourceImageDir != null) {
            // Fallback: direct path under the source image.
            Path p = sourceImageDir.resolve("external-anchor").resolve("external-anchor.wal.jsonl");
            try {
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    sourceWalSha256 = sha256Hex(p);
                    sourceWalLineCount = Files.readString(p, StandardCharsets.UTF_8).lines()
                            .filter(l -> !l.isBlank()).count();
                }
            } catch (IOException | RuntimeException ignored) { }
        }
    }

    private void loadSourceDbBaseline() {
        sourceDbLoaded = false;
        sourceDbCheckpointCount = -1L;
        sourceTableCounts.clear();
        Path srcDb = null;
        String bestRel = null;
        for (SourceFileEnt f : sourceFiles) {
            if (f.rel().endsWith("/blocks.db") || f.rel().equals("blocks.db")) {
                if (bestRel == null || f.rel().length() < bestRel.length()) {
                    bestRel = f.rel();
                }
            }
        }
        if (bestRel != null && sourceImageDir != null) {
            srcDb = sourceImageDir.resolve(bestRel.replace('/', '\\'));
        }
        if (srcDb == null || !Files.isRegularFile(srcDb, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            final long[] cpCount = {-1L};
            withDbCopy(srcDb, conn -> {
                cpCount[0] = queryLong(conn, "SELECT COUNT(*) FROM integrity_checkpoints");
                for (String t : BLOCKS_TABLES) {
                    try {
                        sourceTableCounts.put(t, queryLong(conn, "SELECT COUNT(*) FROM " + t));
                    } catch (SQLException ignored) {
                        sourceTableCounts.put(t, -1L);
                    }
                }
                return null;
            });
            sourceDbCheckpointCount = cpCount[0];
            sourceDbLoaded = sourceDbCheckpointCount >= 0;
        } catch (Exception ignored) {
            sourceDbLoaded = false;
        }
    }

    @FunctionalInterface
    private interface DbWork<T> {
        T run(Connection conn) throws Exception;
    }

    /**
     * Opens a throwaway copy (db + wal/shm sidecars) in a temp directory so the
     * live/sealed files are never opened by SQLite directly (no sidecar is
     * ever created next to the originals).
     */
    private <T> T withDbCopy(Path dbPath, DbWork<T> work) throws Exception {
        Class.forName("org.sqlite.JDBC");
        Path tmpDir = Files.createTempDirectory("p2evidence-");
        Path copy = tmpDir.resolve("copy.db");
        try {
            Files.copy(dbPath, copy, StandardCopyOption.REPLACE_EXISTING);
            for (String suffix : List.of("-wal", "-shm", "-journal")) {
                Path side = sidecar(dbPath, suffix);
                if (Files.isRegularFile(side, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(side)) {
                    Files.copy(side, sidecar(copy, suffix), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            String url = "jdbc:sqlite:" + copy.toAbsolutePath().toString().replace('\\', '/');
            try (Connection conn = DriverManager.getConnection(url)) {
                try (Statement st = conn.createStatement()) {
                    st.execute("PRAGMA busy_timeout = 5000");
                }
                return work.run(conn);
            }
        } finally {
            deleteTreeQuietly(tmpDir);
        }
    }

    private void loadDbFacts(Connection conn, boolean live) throws SQLException {
        dbSchemaTableCount = queryLong(conn,
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'");
        dbSchemaIndexCount = queryLong(conn,
                "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND sql IS NOT NULL AND name NOT LIKE 'sqlite_%'");
        dbSchemaTriggerCount = queryLong(conn,
                "SELECT COUNT(*) FROM sqlite_master WHERE type='trigger' AND name NOT LIKE 'sqlite_%'");
        dbTableCounts.clear();
        for (String t : BLOCKS_TABLES) {
            try {
                dbTableCounts.put(t, queryLong(conn, "SELECT COUNT(*) FROM " + t));
            } catch (SQLException ignored) {
                dbTableCounts.put(t, -1L);
            }
        }
        dbSchemaMetaSha = "";
        dbSchemaMetaVersion = -1L;
        try {
            List<Map<String, Object>> meta = queryRows(conn, "SELECT version, schema_sha256 FROM schema_meta");
            if (!meta.isEmpty()) {
                Object v = meta.get(0).get("version");
                Object s = meta.get(0).get("schema_sha256");
                dbSchemaMetaVersion = v instanceof Number n ? n.longValue() : -1L;
                dbSchemaMetaSha = s == null ? "" : String.valueOf(s);
            }
        } catch (SQLException ignored) { }
        String integrity = "";
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
            if (rs.next()) {
                integrity = String.valueOf(rs.getString(1));
            }
        } catch (SQLException ignored) { }
        dbIntegrity = integrity;
        dbCheckpoints.clear();
        dbCheckpoints.addAll(queryRows(conn, "SELECT * FROM integrity_checkpoints ORDER BY anchor_seq ASC"));
        dbCheckpointCount = dbCheckpoints.size();
        dbIntents.clear();
        dbIntents.addAll(queryRows(conn,
                "SELECT intent_id, boundary_id, op_kind, intent_state, actor_uuid, expected_asset_gen, created_epoch_sec"
                        + " FROM placed_block_intents ORDER BY created_epoch_sec ASC, intent_id ASC"));
        dbIntentCells.clear();
        for (Map<String, Object> r : queryRows(conn,
                "SELECT intent_id, world_uuid, x, y, z FROM intent_cells")) {
            String iid = strVal(r.get("intent_id"));
            String coord = strVal(r.get("world_uuid")) + ":" + numVal(r.get("x")) + "," + numVal(r.get("y")) + "," + numVal(r.get("z"));
            dbIntentCells.computeIfAbsent(iid, k -> new ArrayList<>()).add(coord);
        }
        dbReservationsByIntent.clear();
        for (Map<String, Object> r : queryRows(conn,
                "SELECT intent_id, COUNT(*) AS c FROM cell_reservations GROUP BY intent_id")) {
            dbReservationsByIntent.put(strVal(r.get("intent_id")), numVal(r.get("c")));
        }
        dbReservationsByBoundary.clear();
        for (Map<String, Object> r : queryRows(conn,
                "SELECT i.boundary_id AS b, COUNT(cr.intent_id) AS c FROM placed_block_intents i"
                        + " LEFT JOIN cell_reservations cr ON cr.intent_id = i.intent_id GROUP BY i.boundary_id")) {
            dbReservationsByBoundary.put(strVal(r.get("b")), numVal(r.get("c")));
        }
        dbGenReservations.clear();
        dbGenReservations.addAll(queryRows(conn,
                "SELECT actor_uuid, reserved_gen, op_kind, reservation_state FROM player_asset_gen_reservations"));
        dbGenerations.clear();
        dbGenerations.addAll(queryRows(conn,
                "SELECT actor_uuid, next_alloc_gen, min_committed_gen, last_op_kind FROM player_asset_generations"));
        dbFences.clear();
        dbFences.addAll(queryRows(conn,
                "SELECT fence_id, resource_key, owner_kind, owner_id, fence_kind, bound_boundary_id, fence_state"
                        + " FROM operation_fences"));
        dbPulses.clear();
        dbPulses.addAll(queryRows(conn,
                "SELECT world_uuid, x, y, z, placement_id, pulse_id, pulse_gen, expires_tick, pulse_state"
                        + " FROM active_redstone_pulses"));
        dbDraftAssetsB2.clear();
        dbDraftAssetsB2.addAll(queryRows(conn,
                "SELECT draft_id, sha256, status, delete_phase FROM draft_assets WHERE draft_id = ?",
                B2_DRAFT_ID));
        dbDropStatuses.clear();
        for (Map<String, Object> r : queryRows(conn, "SELECT status, COUNT(*) AS c FROM drop_ledger GROUP BY status")) {
            dbDropStatuses.put(strVal(r.get("status")), numVal(r.get("c")));
        }
        dbBreakStatuses.clear();
        for (Map<String, Object> r : queryRows(conn,
                "SELECT fire_status, COUNT(*) AS c FROM break_script_audit GROUP BY fire_status")) {
            dbBreakStatuses.put(strVal(r.get("fire_status")), numVal(r.get("c")));
        }
        dbAttemptsByPhase.clear();
        for (Map<String, Object> r : queryRows(conn,
                "SELECT phase, action, COUNT(*) AS c FROM asset_attempts GROUP BY phase, action")) {
            dbAttemptsByPhase.put(strVal(r.get("phase")) + ":" + strVal(r.get("action")), numVal(r.get("c")));
        }
        dbPlacedByCellState.clear();
        for (Map<String, Object> r : queryRows(conn,
                "SELECT cell_state, COUNT(*) AS c FROM placed_blocks GROUP BY cell_state")) {
            dbPlacedByCellState.put(strVal(r.get("cell_state")), numVal(r.get("c")));
        }
        dbDefsDeletedCount = queryLong(conn,
                "SELECT COUNT(*) FROM block_defs WHERE lifecycle_state = 'DELETED_TOMBSTONE'"
                        + " AND deleted_actor_kind IS NOT NULL AND deleted_boundary_id IS NOT NULL");
    }

    private void checkDbCommon() {
        Map<String, Object> measured = new LinkedHashMap<>();
        List<String> fails = new ArrayList<>();
        if (!dbLoaded) {
            measured.put("dbLoaded", false);
            measured.put("dbLoadError", sanitize(dbLoadError));
            addCheck("db-schema-and-checkpoints", false,
                    "live blocks.db could not be opened as a read-only copy: " + sanitize(dbLoadError), measured);
            return;
        }
        if (dbSchemaTableCount != 24L) { fails.add("tableCount=" + dbSchemaTableCount); }
        if (dbSchemaIndexCount != 32L) { fails.add("indexCount=" + dbSchemaIndexCount); }
        if (dbSchemaTriggerCount != 2L) { fails.add("triggerCount=" + dbSchemaTriggerCount); }
        if (dbSchemaMetaVersion != 1L || !EXPECTED_BLOCKS_SCHEMA_SHA256.equals(dbSchemaMetaSha)) {
            fails.add("schema_meta version/sha mismatch");
        }
        if (!"ok".equalsIgnoreCase(dbIntegrity)) { fails.add("integrity_check=" + dbIntegrity); }
        // WAL contiguity + strict key set.
        long walProblems = 0L;
        for (int i = 0; i < walEntries.size(); i++) {
            Map<String, Object> e = walEntries.get(i);
            Long seq = longField(e, "anchorSeq");
            Long walSeq = longField(e, "walLineSeq");
            if (e.containsKey("__unparseable__") || seq == null || seq.longValue() != i + 1L
                    || walSeq == null || !walSeq.equals(seq) || !e.keySet().equals(new HashSet<>(ENTRY_KEYS))) {
                walProblems++;
            }
        }
        if (walProblems > 0L) { fails.add("walContiguityOrKeysetProblems=" + walProblems); }
        // Prefix equality: every WAL checkpoint equals the DB row with the same seq (24 stored columns).
        long prefixMismatches = 0L;
        Map<Long, Map<String, Object>> dbBySeq = new HashMap<>();
        for (Map<String, Object> row : dbCheckpoints) {
            dbBySeq.put(numVal(row.get("anchor_seq")), row);
        }
        for (Map<String, Object> e : walEntries) {
            Long seq = longField(e, "anchorSeq");
            Map<String, Object> row = seq == null ? null : dbBySeq.get(seq);
            if (row == null) {
                prefixMismatches++;
                continue;
            }
            for (String[] pair : CHECKPOINT_COLS) {
                Object walVal = e.get(pair[0]);
                Object dbVal = row.get(pair[1]);
                if (!storedEquals(walVal, dbVal)) {
                    prefixMismatches++;
                    break;
                }
            }
        }
        if (prefixMismatches > 0L) { fails.add("walDbPrefixMismatches=" + prefixMismatches); }
        long extraDb = dbCheckpointCount - walEntries.size();
        boolean extraAllowedCase = Set.of("P2-01-ANCHOR", "P2-01B-ANCHOR-ORPHAN",
                "P2-02-BASE-GUARD", "P2-07-FAILURE-CLASSES").contains(caseId)
                || probeRawText.contains("HALTED_ANCHOR_SYNC_FAILED");
        boolean extraOk = extraDb == 0L || (extraAllowedCase && extraDb == 1L);
        if (!extraOk) { fails.add("dbCheckpointsAheadOfWalBy=" + extraDb); }
        boolean ok = fails.isEmpty();
        measured.put("liveDbPath", liveDbPath == null ? "" : relDisplay(liveDbPath));
        measured.put("liveDbSha256", liveDbSha256);
        measured.put("liveDbSize", liveDbSize);
        measured.put("tableCount", dbSchemaTableCount);
        measured.put("indexCount", dbSchemaIndexCount);
        measured.put("triggerCount", dbSchemaTriggerCount);
        measured.put("schemaMetaVersion", dbSchemaMetaVersion);
        measured.put("schemaMetaSha256", dbSchemaMetaSha);
        measured.put("integrityCheck", dbIntegrity);
        measured.put("walEntryCount", (long) walEntries.size());
        measured.put("dbCheckpointCount", dbCheckpointCount);
        measured.put("walDbPrefixMismatches", prefixMismatches);
        measured.put("extraDbCheckpointsBeyondWal", extraDb);
        measured.put("subFailures", sanitize(String.join(";", fails)));
        addCheck("db-schema-and-checkpoints", ok,
                ok ? "live blocks.db (opened via throwaway copy, originals untouched) is schema-valid (24 tables/32 indexes/2 triggers, schema_meta pinned, integrity_check ok); WAL is contiguous with the strict 28-key entry set and every WAL checkpoint equals its DB row on all 24 stored columns; DB is at most one local-commit checkpoint ahead of WAL in anchor-fault cases"
                        : "blocks.db schema/WAL contiguity/checkpoint prefix facts mismatch: " + sanitize(String.join(";", fails)),
                measured);
    }

    private boolean storedEquals(Object walVal, Object dbVal) {
        if (walVal == null || dbVal == null) {
            return walVal == null && dbVal == null;
        }
        if (walVal instanceof Number wn && dbVal instanceof Number dn) {
            return wn.longValue() == dn.longValue();
        }
        return String.valueOf(walVal).equals(String.valueOf(dbVal));
    }

    private void checkAnchorCommon() {
        Map<String, Object> measured = new LinkedHashMap<>();
        List<String> fails = new ArrayList<>();
        boolean walPresent = anchorDir != null
                && Files.isRegularFile(anchorDir.resolve("external-anchor.wal.jsonl"), LinkOption.NOFOLLOW_LINKS);
        if (!walPresent) { fails.add("wal missing"); }
        if (walEntries.isEmpty()) { fails.add("wal empty"); }
        boolean mirrorMatches = false;
        if (mirrorEntry != null && !walEntries.isEmpty()) {
            Map<String, Object> last = walEntries.get(walEntries.size() - 1);
            mirrorMatches = mirrorEntry.keySet().equals(last.keySet());
            if (mirrorMatches) {
                for (String k : ENTRY_KEYS) {
                    if (!Objects.equals(mirrorEntry.get(k), last.get(k))) {
                        mirrorMatches = false;
                        break;
                    }
                }
            }
        }
        if (!mirrorMatches) { fails.add("mirror != last WAL entry on main fields"); }
        // Referenced snapshots: exist + SHA match (P2-01 deleted-snapshot allowance handled in the case check).
        long snapShaProblems = 0L;
        long snapParsedOk = 0L;
        for (Long base : referencedBases) {
            Path p = snapshotFilesBySeq.get(base);
            if (p == null) {
                continue;
            }
            try {
                String fileSha = sha256Hex(p);
                String expected = snapshotShaByBase.get(base);
                if (expected != null && !expected.equals(fileSha)) {
                    snapShaProblems++;
                }
                Map<String, Object> parsed = snapshotsParsed.get(base);
                if (parsed != null) {
                    Long aseq = longField(parsed, "anchorSeq");
                    String rsid = stringField(parsed, "restoreSetId");
                    if (aseq != null && aseq.equals(base) && sealedRestoreSetId.equals(rsid)) {
                        snapParsedOk++;
                    }
                }
            } catch (IOException ignored) {
                snapShaProblems++;
            }
        }
        if (snapShaProblems > 0L) { fails.add("snapshotShaProblems=" + snapShaProblems); }
        boolean is01 = "P2-01-ANCHOR".equals(caseId);
        if (!missingReferenced.isEmpty() && !is01) {
            fails.add("referencedSnapshotsMissing=" + missingReferenced);
        }
        long lastSeq = walEntries.isEmpty() ? -1L
                : Objects.requireNonNullElse(longField(walEntries.get(walEntries.size() - 1), "anchorSeq"), -1L);
        boolean ok = fails.isEmpty() && walPresent && !walEntries.isEmpty() && mirrorMatches;
        measured.put("anchorDir", anchorDir == null ? "" : relDisplay(anchorDir));
        measured.put("walSha256", walSha256);
        measured.put("mirrorSha256", mirrorSha256);
        measured.put("walLineCount", (long) walEntries.size());
        measured.put("lastAnchorSeq", lastSeq);
        measured.put("mirrorEqualsLastWal", mirrorMatches);
        measured.put("referencedSnapshotBases", referencedBases.toString());
        measured.put("missingReferencedSnapshots", missingReferenced.toString());
        measured.put("onDiskSnapshotSeqs", snapshotFilesBySeq.keySet().toString());
        measured.put("orphanSnapshotSeqs", orphanSnapshotSeqs.toString());
        measured.put("snapshotShaProblemCount", snapShaProblems);
        measured.put("snapshotParsedIdentityOkCount", snapParsedOk);
        measured.put("subFailures", sanitize(String.join(";", fails)));
        addCheck("anchor-common", ok,
                ok ? "external-anchor WAL has >=1 contiguous line, mirror external-anchor.json equals the final WAL line on all main fields, and every referenced snapshot present on disk hash/identity-matches its WAL reference (orphans, if any, are accounted in the case check)"
                        : "external anchor facts mismatch: " + sanitize(String.join(";", fails)),
                measured);
    }

    // ------------------------------------------------------------------ case disk checks

    private void checkCaseDisk() {
        caseFacts = new LinkedHashMap<>();
        List<String> fails = new ArrayList<>();
        long walCount = walEntries.size();
        long srcWal = sourceWalLineCount >= 0 ? sourceWalLineCount : ("P2-01-ANCHOR".equals(caseId) ? -1L : 1L);
        boolean srcWalKnown = sourceWalLineCount >= 0;
        long srcCp = sourceDbLoaded ? sourceDbCheckpointCount : 1L;
        switch (caseId) {
            case "P2-01-ANCHOR" -> {
                boolean draftOk = !dbDraftAssetsB2.isEmpty()
                        && dbDraftAssetsB2.stream().allMatch(r -> "RELEASED".equals(strVal(r.get("status")))
                                && "PROVED".equals(strVal(r.get("delete_phase"))));
                if (!draftOk) { fails.add("b2DraftAssetsNotAllReleasedProved"); }
                if (!paperLogText.contains("HALTED_ANCHOR_SYNC_FAILED")
                        && !probeRawText.contains("HALTED_ANCHOR_SYNC_FAILED")) {
                    fails.add("haltAnchorSyncFailedNotObserved");
                }
                if (missingReferenced.isEmpty()) { fails.add("deletedReferencedSnapshotNotMissing"); }
                Set<Long> probeSeqs = probeAnchorSeqs();
                Long deletedSeq = findLong(probeJson, "deletedSeq");
                if (deletedSeq != null) {
                    probeSeqs.add(deletedSeq);
                }
                caseFacts.put("probeDeletedSnapshotSeqs", probeSeqs.toString());
                boolean probeCorrelation = probeSeqs.isEmpty()
                        || probeSeqs.stream().anyMatch(missingReferenced::contains);
                if (!probeSeqs.isEmpty() && !probeCorrelation) {
                    fails.add("probeDeletedSnapshotSeqsDoNotMatchMissing");
                }
                // Actual probe observed keys (CasesAnchor): afterWalLines /
                // afterWalSha256 / afterMirrorSha256 in the halted check.
                Long walAfter = findLong(probeJson, "afterWalLines", "walAfterNormalPublish",
                        "walLineCountAfterNormalPublish", "walCountAfterNormal", "walLinesAfterPublish");
                if (walAfter != null) {
                    caseFacts.put("probeAfterWalLines", walAfter);
                    if (walAfter.longValue() != walCount) { fails.add("walChangedAfterNormalPublish"); }
                }
                String walShaAfter = stringValueByExactKey(probeJson, "afterWalSha256");
                if (walShaAfter != null && HEX64.matcher(walShaAfter.trim().toLowerCase(Locale.ROOT)).matches()) {
                    caseFacts.put("probeAfterWalShaMatched", walShaAfter.equalsIgnoreCase(walSha256));
                    if (!walShaAfter.equalsIgnoreCase(walSha256)) { fails.add("walShaChangedAfterFault"); }
                }
                String mirrorAfter = stringValueByExactKey(probeJson, "afterMirrorSha256");
                if (mirrorAfter == null) {
                    mirrorAfter = findStringByKeyFragments(probeJson, List.of("mirror"),
                            List.of("after", "sha", "final"));
                }
                if (mirrorAfter != null && HEX64.matcher(mirrorAfter.trim().toLowerCase(Locale.ROOT)).matches()) {
                    caseFacts.put("probeMirrorShaCorrelation", mirrorAfter.equalsIgnoreCase(mirrorSha256));
                    if (!mirrorAfter.equalsIgnoreCase(mirrorSha256)) { fails.add("mirrorShaChangedAfterFault"); }
                }
                Long localCpRows = findLong(probeJson, "localCheckpointRowsForAttempt");
                if (localCpRows != null) {
                    caseFacts.put("probeLocalCheckpointRowsForAttempt", localCpRows);
                    if (localCpRows.longValue() != 1L
                            || dbCheckpointCount != walCount + 1L) {
                        fails.add("attemptLocalCheckpointRowMismatch");
                    }
                }
                caseFacts.put("b2DraftAssetCount", (long) dbDraftAssetsB2.size());
                caseFacts.put("b2DraftAllReleasedProved", draftOk);
                caseFacts.put("deletedSnapshotMissing", !missingReferenced.isEmpty());
            }
            case "P2-01B-ANCHOR-ORPHAN" -> {
                boolean walUnchanged = srcWalKnown
                        ? (walCount == srcWal && (sourceWalSha256.isBlank() || sourceWalSha256.equals(walSha256)))
                        : walCount == 1L;
                if (!walUnchanged) { fails.add("walChanged"); }
                boolean mirrorUnchanged = !srcWalKnown || sourceMirrorSha256.isBlank()
                        || sourceMirrorSha256.equals(mirrorSha256);
                if (!mirrorUnchanged) { fails.add("mirrorChanged"); }
                if (dbCheckpointCount != walCount + 1L) { fails.add("dbMustHaveExactlyOneNewCheckpointRow"); }
                if (orphanSnapshotSeqs.isEmpty()) { fails.add("noOrphanSnapshot"); }
                if (!orphanSnapshotSeqs.contains(walCount + 1L)) { fails.add("orphanSeqIsNotAttemptedSeq"); }
                boolean orphanParsedOk = false;
                for (Long seq : orphanSnapshotSeqs) {
                    Path p = snapshotFilesBySeq.get(seq);
                    if (p == null) { continue; }
                    try {
                        Map<String, Object> parsed = MiniJson.parseObject(
                                new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
                        if (seq.equals(longField(parsed, "anchorSeq"))
                                && sealedRestoreSetId.equals(stringField(parsed, "restoreSetId"))) {
                            orphanParsedOk = true;
                        }
                    } catch (RuntimeException | IOException ignored) { }
                }
                if (!orphanParsedOk) { fails.add("orphanSnapshotUnparseableOrIdentityMismatch"); }
                // Probe-recorded orphan path/sha correlation when present.
                String orphanPath = findStringByKeyFragments(probeJson, List.of("orphan"), List.of("path", "file"));
                if (orphanPath != null && !orphanPath.isBlank()) {
                    Path resolved = resolveToolPath(orphanPath);
                    boolean exists = resolved != null && Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS);
                    caseFacts.put("probeOrphanPathExists", exists);
                    if (!exists) { fails.add("probeOrphanPathMissingOnDisk"); }
                    String orphanSha = stringValueByExactKey(probeJson, "orphanSnapshotSha256");
                    if (orphanSha == null) {
                        orphanSha = findStringByKeyFragments(probeJson, List.of("orphan"), List.of("sha"));
                    }
                    if (exists && orphanSha != null && HEX64.matcher(orphanSha.trim().toLowerCase(Locale.ROOT)).matches()) {
                        try {
                            boolean shaOk = sha256Hex(resolved).equalsIgnoreCase(orphanSha.trim());
                            caseFacts.put("probeOrphanShaMatches", shaOk);
                            if (!shaOk) { fails.add("probeOrphanShaMismatch"); }
                        } catch (IOException ignored) {
                            fails.add("probeOrphanShaUnreadable");
                        }
                    }
                }
                // Actual probe observed: orphanSnapshotSha256 + expectedSeq.
                String orphanShaExact = stringValueByExactKey(probeJson, "orphanSnapshotSha256");
                Long expectedOrphanSeq = findLong(probeJson, "expectedSeq");
                if (orphanShaExact != null && HEX64.matcher(orphanShaExact.trim().toLowerCase(Locale.ROOT)).matches()) {
                    Path op = expectedOrphanSeq == null ? null : snapshotFilesBySeq.get(expectedOrphanSeq);
                    if (op == null && !orphanSnapshotSeqs.isEmpty()) {
                        op = snapshotFilesBySeq.get(orphanSnapshotSeqs.iterator().next());
                    }
                    if (op != null) {
                        try {
                            boolean shaOk = sha256Hex(op).equalsIgnoreCase(orphanShaExact.trim());
                            caseFacts.put("probeOrphanShaMatches", shaOk);
                            if (!shaOk) { fails.add("probeOrphanShaMismatch"); }
                        } catch (IOException ignored) {
                            fails.add("probeOrphanShaUnreadable");
                        }
                    }
                }
                String walShaAfter01B = stringValueByExactKey(probeJson, "afterWalSha256");
                if (walShaAfter01B != null && HEX64.matcher(walShaAfter01B.trim().toLowerCase(Locale.ROOT)).matches()
                        && !walShaAfter01B.equalsIgnoreCase(walSha256)) {
                    fails.add("probeAfterWalShaMismatch");
                }
                if (!paperLogText.contains("HALTED_ANCHOR_SYNC_FAILED")
                        && !probeRawText.contains("HALTED_ANCHOR_SYNC_FAILED")) {
                    fails.add("haltAnchorSyncFailedNotObserved");
                }
                caseFacts.put("sourceWalLineCount", srcWalKnown ? srcWal : -1L);
                caseFacts.put("walUnchanged", walUnchanged);
                caseFacts.put("orphanSnapshotSeqs", orphanSnapshotSeqs.toString());
                caseFacts.put("orphanParsedOk", orphanParsedOk);
                caseFacts.put("dbCheckpointCount", dbCheckpointCount);
            }
            case "P2-02-BASE-GUARD" -> {
                boolean walUnchanged = srcWalKnown
                        ? (walCount == srcWal && (sourceWalSha256.isBlank() || sourceWalSha256.equals(walSha256)))
                        : walCount == 1L;
                if (!walUnchanged) { fails.add("walAppended"); }
                boolean mirrorUnchanged = !srcWalKnown || sourceMirrorSha256.isBlank()
                        || sourceMirrorSha256.equals(mirrorSha256);
                if (!mirrorUnchanged) { fails.add("mirrorChanged"); }
                // Actual probe flow inserts the local checkpoint row before the
                // class-0 publish attempt, so DB ends exactly one ahead of WAL.
                if (dbLoaded && dbCheckpointCount != srcCp + 1L) { fails.add("dbMustBeOneCheckpointAheadOfSource"); }
                boolean snapsUnchanged = !srcWalKnown || sourceSnapshotSeqs.isEmpty()
                        || snapshotFilesBySeq.keySet().equals(sourceSnapshotSeqs);
                if (!snapsUnchanged) { fails.add("snapshotSetChanged"); }
                for (String state : List.of("ABSENT_PROVED", "PRESENT_VERIFIED",
                        "PRESENT_CORRUPT_OR_MISMATCH", "UNREADABLE_UNKNOWN")) {
                    if (!probeRawText.contains(state)) {
                        fails.add("probeMissingGatewayState:" + state);
                    }
                }
                boolean haltUnreadableObserved = paperLogText.contains("HALTED_UNREADABLE")
                        || probeRawText.contains("HALTED_UNREADABLE")
                        || probeRawText.contains("ANCHOR_PUBLISH_EVIDENCE_UNREADABLE")
                        || probeRawText.contains("ANCHOR_INVENTORY_CAPTURE_FAILED")
                        || probeRawText.contains("HALTED_UNREADABLE_EVIDENCE");
                if (!haltUnreadableObserved) {
                    fails.add("haltUnreadableNotObserved");
                }
                boolean rootExists = gatewayRootPath != null
                        && Files.exists(gatewayRootPath, LinkOption.NOFOLLOW_LINKS);
                Boolean rootAfter = findBool(probeJson, "rootExistsAfterRestore");
                if (rootAfter != null && rootAfter.booleanValue() != rootExists) {
                    fails.add("blocksRootRestoreStateMismatch");
                }
                caseFacts.put("blocksRootExistsAtEnd", rootExists);
                caseFacts.put("blocksRootPath", gatewayRootPath == null ? "" : relDisplay(gatewayRootPath));
                Object evacuated = findValue(probeJson, "blocksRootEvacuated", "rootEvacuated", "blocksRootMovedAway");
                caseFacts.put("probeBlocksRootEvacuatedObserved", evacuated == null ? "missing" : String.valueOf(evacuated));
                caseFacts.put("walUnchanged", walUnchanged);
                caseFacts.put("dbCheckpointCount", dbCheckpointCount);
                caseFacts.put("sourceDbCheckpointCount", srcCp);
            }
            case "P2-03-RUNTIME-GATE" -> {
                boolean walUnchanged = !srcWalKnown || sourceWalSha256.isBlank()
                        || sourceWalSha256.equals(walSha256);
                if (!walUnchanged) { fails.add("walChanged"); }
                if (dbLoaded && dbCheckpointCount != srcCp) { fails.add("dbCheckpointsChanged"); }
                for (String token : List.of("OPEN", "DRAINING", "HALTED")) {
                    if (!probeRawText.contains(token)) {
                        fails.add("probeMissingGateToken:" + token);
                    }
                }
                if (!paperLogText.contains("HALTED") && !probeRawText.contains("HALTED")) {
                    fails.add("haltNotObserved");
                }
                caseFacts.put("walUnchanged", walUnchanged);
                caseFacts.put("dbCheckpointCount", dbCheckpointCount);
                caseFacts.put("sourceDbCheckpointCount", srcCp);
                caseFacts.put("dbTableCounts", new LinkedHashMap<>(dbTableCounts));
            }
            case "P2-06-PHYSICAL" -> checkCase06(fails);
            case "P2-07-FAILURE-CLASSES" -> checkCase07(fails);
            case "P2-07B-LOCAL-UNKNOWN" -> checkCase07B(fails, srcCp);
            case "P2-08-PLAYER-R01" -> checkCase08(fails);
            case "P2-09-BREAK-R04" -> checkCase09(fails);
            case "P2-N01-CHUNK-SYNC" -> {
                boolean walUnchanged = !srcWalKnown || sourceWalSha256.isBlank()
                        || sourceWalSha256.equals(walSha256);
                if (!walUnchanged) { fails.add("walChanged"); }
                if (dbLoaded && dbCheckpointCount != srcCp) { fails.add("dbCheckpointsChanged"); }
                if (sourceDbLoaded && dbLoaded) {
                    boolean tablesEqual = dbTableCounts.equals(sourceTableCounts);
                    caseFacts.put("dbTableCountsEqualSource", tablesEqual);
                    if (!tablesEqual) { fails.add("liveDbRowsAdded"); }
                }
                if (!probeRawText.toLowerCase(Locale.ROOT).contains("chunkgen")) {
                    fails.add("probeMissingChunkGenObservation");
                }
                if (!paperLogText.contains("fugubot1") || !paperLogText.contains("fugubot2")) {
                    fails.add("paperLogMissingTwoClientJoins");
                }
                // Independent cross-check: the probe's point-2 withholding proof
                // must have run on the real wire subscription (never a synthetic
                // probe subscription), and the withheld dummy delta must never
                // appear later in the wire client's received delta frames.
                Map<String, Object> splitReport = null;
                for (Map<String, Object> w : wireJsons) {
                    if ("n01-split".equals(stringField(w, "mode"))) {
                        splitReport = w;
                        break;
                    }
                }
                Map<String, Object> withheldObs = contractCheckObserved(
                        listField(probeJson, "checks"), "split_awaiting_delta_withheld");
                Map<String, Object> splitFirstAttempt = splitReport == null ? null
                        : asObject(splitReport.get("firstAttempt"));
                Long splitEpoch = splitFirstAttempt == null ? null
                        : longField(splitFirstAttempt, "subscriptionEpoch");
                boolean wireSourceOk = withheldObs != null
                        && "wire_subscription".equals(stringField(withheldObs, "sessionSource"))
                        && Boolean.FALSE.equals(boolField(withheldObs, "sent"))
                        && Long.valueOf(0L).equals(longField(withheldObs, "frames"))
                        && splitEpoch != null
                        && splitEpoch.equals(longField(withheldObs, "wireSubscriptionEpoch"));
                String dummyDef = withheldObs == null ? null
                        : stringField(withheldObs, "dummyBlockDefId");
                Long dummyX = withheldObs == null ? null : longField(withheldObs, "dummyX");
                Long dummyY = withheldObs == null ? null : longField(withheldObs, "dummyY");
                Long dummyZ = withheldObs == null ? null : longField(withheldObs, "dummyZ");
                Long dummyRev = withheldObs == null ? null : longField(withheldObs, "dummyRevision");
                Long dummyState = withheldObs == null ? null : longField(withheldObs, "dummyStateIndex");
                boolean dummyDescribed = dummyDef != null && !dummyDef.isBlank()
                        && dummyX != null && dummyY != null && dummyZ != null
                        && dummyRev != null && dummyState != null;
                boolean withheldResent = false;
                long scannedDeltaFrames = 0L;
                List<Object> splitFrames = splitReport == null ? null
                        : listField(splitReport, "receivedFrames");
                if (splitFrames != null) {
                    for (Object fo : splitFrames) {
                        Map<String, Object> fm = asObject(fo);
                        if (fm == null || !"chunk_delta".equals(stringField(fm, "kind"))) {
                            continue;
                        }
                        scannedDeltaFrames++;
                        if (!dummyDescribed) {
                            continue;
                        }
                        List<Object> changes = listField(fm, "changes");
                        if (changes == null) {
                            fails.add("wireSplitDeltaChangesMissing");
                            continue;
                        }
                        for (Object co : changes) {
                            Map<String, Object> cm = asObject(co);
                            if (cm == null) {
                                continue;
                            }
                            if (dummyDef.equals(stringField(cm, "blockDefId"))
                                    && dummyX.equals(longField(cm, "x"))
                                    && dummyY.equals(longField(cm, "y"))
                                    && dummyZ.equals(longField(cm, "z"))
                                    && dummyRev.equals(longField(cm, "revision"))
                                    && dummyState.equals(longField(cm, "stateIndex"))) {
                                withheldResent = true;
                            }
                        }
                    }
                }
                boolean deltaFramesScanned = splitFrames != null && scannedDeltaFrames > 0L;
                boolean dummyAbsenceProven = dummyDescribed && deltaFramesScanned && !withheldResent;
                if (!deltaFramesScanned) {
                    fails.add("wireSplitDeltaFramesMissingForWithheldCheck");
                }
                if (!wireSourceOk || !dummyAbsenceProven) {
                    fails.add("wireWithheldDeltaProofMissingOrSyntheticSource");
                }
                if (withheldResent) {
                    fails.add("withheldDummyDeltaAppearedInWireReport");
                }
                // Cross-check: the probe's observed old-generation recovery
                // fresh seq must equal the wire report's old-generation
                // recovery snapshot seq (and both must be ACTIVE-recovered).
                Map<String, Object> oldGenProbeObs = contractCheckObserved(
                        listField(probeJson, "checks"), "old_gen_resync_recovers_current_gen_active");
                Long probeOldGenFreshSeq = oldGenProbeObs == null ? null
                        : longField(oldGenProbeObs, "oldGenFreshSeq");
                Map<String, Object> wireOldGenEntry = splitReport == null ? null
                        : asObject(splitReport.get("oldGenRecoveryAttempt"));
                Long wireOldGenSeq = wireOldGenEntry == null ? null
                        : longField(wireOldGenEntry, "seq");
                boolean probeOldGenOk = oldGenProbeObs != null
                        && Boolean.TRUE.equals(boolField(oldGenProbeObs, "oldGenAwaitingObserved"))
                        && Boolean.TRUE.equals(boolField(oldGenProbeObs, "oldGenRecoveredActive"))
                        && probeOldGenFreshSeq != null && wireOldGenSeq != null
                        && probeOldGenFreshSeq.equals(wireOldGenSeq);
                if (!probeOldGenOk) {
                    fails.add("probeWireOldGenFreshSeqMismatchOrMissing");
                }
                caseFacts.put("probeOldGenFreshSeq", probeOldGenFreshSeq);
                caseFacts.put("wireOldGenRecoverySeq", wireOldGenSeq);
                caseFacts.put("probeWireOldGenSeqMatch", probeOldGenOk);
                caseFacts.put("withheldDeltaWireSource", withheldObs == null ? "missing"
                        : stringField(withheldObs, "sessionSource"));
                caseFacts.put("withheldDeltaWireEpoch", longField(withheldObs, "wireSubscriptionEpoch"));
                caseFacts.put("splitFirstAttemptEpoch", splitEpoch);
                caseFacts.put("withheldDummyBlockDefId", dummyDef == null ? "" : dummyDef);
                caseFacts.put("splitDeltaFramesScanned", Long.valueOf(scannedDeltaFrames));
                caseFacts.put("withheldDummyAbsentFromWireDeltas", dummyAbsenceProven);
                caseFacts.put("walUnchanged", walUnchanged);
                caseFacts.put("dbCheckpointCount", dbCheckpointCount);
                caseFacts.put("sourceDbCheckpointCount", srcCp);
            }
            case "P2-CONTRACT" -> {
                if (!contractFactsComputed) {
                    fails.add("contractFactsNotComputed");
                } else if (!contractFactsOk) {
                    fails.add("contractReportNotFullyPassed");
                }
                caseFacts.put("walLineCountAtLeastOne", walCount >= 1L);
                if (walCount < 1L) { fails.add("walEmpty"); }
            }
            default -> fails.add("unknownCase");
        }
        if (!dbLoaded && !"P2-CONTRACT".equals(caseId)) {
            fails.add("liveDbUnavailable");
        }
        caseFacts.put("liveTableCounts", new LinkedHashMap<>(dbTableCounts));
        boolean ok = fails.isEmpty();
        Map<String, Object> measured = new LinkedHashMap<>(caseFacts);
        measured.put("subFailures", sanitize(String.join(";", fails)));
        addCheck("case-disk-" + caseId, ok,
                ok ? "case-specific independent disk facts re-derived from the live blocks.db copy, external anchor files and Paper logs all hold (probe/wire PASS words were not trusted)"
                        : "case-specific independent disk facts mismatch: " + sanitize(String.join(";", fails)),
                measured);
    }

    private void checkCase06(List<String> fails) {
        long placedOk = dbPlacedByCellState.getOrDefault("ACTIVE", 0L)
                + dbPlacedByCellState.getOrDefault("TOMBSTONE_PENDING", 0L);
        if (placedOk < 1L) { fails.add("noPlacedBlocksRow"); }
        if (dbDefsDeletedCount < 1L) { fails.add("noDeletedBlockDefWithDurableColumns"); }
        boolean placeCommitted = dbIntents.stream().anyMatch(i -> "PLACE".equals(strVal(i.get("op_kind")))
                && "COMMITTED".equals(strVal(i.get("intent_state"))));
        boolean placeAborted = dbIntents.stream().anyMatch(i -> "PLACE".equals(strVal(i.get("op_kind")))
                && "ABORTED".equals(strVal(i.get("intent_state"))));
        if (!placeCommitted) { fails.add("noCommittedPlaceIntent"); }
        if (!placeAborted) { fails.add("noAbortedPlaceIntent"); }
        boolean resCommitted = dbGenReservations.stream().anyMatch(r -> "COMMITTED".equals(strVal(r.get("reservation_state"))));
        boolean resNoEffectPlace = dbGenReservations.stream().anyMatch(r -> "NO_EFFECT".equals(strVal(r.get("reservation_state")))
                && "PLACE".equals(strVal(r.get("op_kind"))));
        if (!resCommitted) { fails.add("noCommittedGenerationReservation"); }
        if (!resNoEffectPlace) { fails.add("noNoEffectPlaceReservation"); }
        boolean genPromoted = dbGenerations.stream().anyMatch(g -> numVal(g.get("min_committed_gen")) >= 1L);
        if (!genPromoted) { fails.add("noGenerationPromotion"); }
        boolean committedCellFree = dbIntents.stream()
                .filter(i -> "PLACE".equals(strVal(i.get("op_kind"))) && "COMMITTED".equals(strVal(i.get("intent_state"))))
                .anyMatch(i -> dbReservationsByBoundary.getOrDefault(strVal(i.get("boundary_id")), 0L) == 0L);
        if (!committedCellFree) { fails.add("committedPlaceCellReservationNotReleased"); }
        Set<String> committedPlaceBoundaries = new HashSet<>();
        for (Map<String, Object> i : dbIntents) {
            if ("PLACE".equals(strVal(i.get("op_kind"))) && "COMMITTED".equals(strVal(i.get("intent_state")))) {
                committedPlaceBoundaries.add(strVal(i.get("boundary_id")));
            }
        }
        boolean fenceAwaiting = dbFences.stream().anyMatch(f -> "COMMITTED_AWAITING_ANCHOR".equals(strVal(f.get("fence_state"))));
        boolean fenceReleasedForPlace = dbFences.stream().anyMatch(f -> "RELEASED".equals(strVal(f.get("fence_state")))
                && committedPlaceBoundaries.contains(strVal(f.get("bound_boundary_id"))));
        if (!fenceAwaiting && !fenceReleasedForPlace) { fails.add("noAwaitingOrReleasedPlaceFence"); }
        boolean pulseStartCommitted = dbIntents.stream().anyMatch(i -> "PULSE_START".equals(strVal(i.get("op_kind")))
                && "COMMITTED".equals(strVal(i.get("intent_state"))));
        boolean pulseExtendCommitted = dbIntents.stream().anyMatch(i -> "PULSE_EXTEND".equals(strVal(i.get("op_kind")))
                && "COMMITTED".equals(strVal(i.get("intent_state"))));
        boolean pulseRestoreCommitted = dbIntents.stream().anyMatch(i -> "PULSE_RESTORE".equals(strVal(i.get("op_kind")))
                && "COMMITTED".equals(strVal(i.get("intent_state"))));
        if (!pulseStartCommitted) { fails.add("noCommittedPulseStartIntent"); }
        if (!pulseExtendCommitted) { fails.add("noCommittedPulseExtendIntent"); }
        if (!pulseRestoreCommitted) { fails.add("noCommittedPulseRestoreIntent"); }
        Set<String> pulseCoords = new HashSet<>();
        for (Map<String, Object> p : dbPulses) {
            pulseCoords.add(strVal(p.get("world_uuid")) + ":" + numVal(p.get("x")) + "," + numVal(p.get("y")) + "," + numVal(p.get("z")));
        }
        Set<String> restoreCoords = new HashSet<>();
        if (pulseRestoreCommitted) {
            for (Map<String, Object> i : dbIntents) {
                if ("PULSE_RESTORE".equals(strVal(i.get("op_kind"))) && "COMMITTED".equals(strVal(i.get("intent_state")))) {
                    restoreCoords.addAll(dbIntentCells.getOrDefault(strVal(i.get("intent_id")), List.of()));
                }
            }
        }
        boolean pulseClosedByRestore = pulseRestoreCommitted
                && !restoreCoords.isEmpty()
                && restoreCoords.stream().noneMatch(pulseCoords::contains);
        if (!pulseClosedByRestore) { fails.add("pulseClosureNotReleasedByCommittedRestore"); }
        boolean pulseGenTrace = pulseExtendCommitted
                || dbPulses.stream().anyMatch(p -> numVal(p.get("pulse_gen")) >= 2L);
        if (!pulseGenTrace) { fails.add("noPulseGenExtendTrace"); }
        caseFacts.put("placedRowCount", dbTableCounts.getOrDefault("placed_blocks", -1L));
        caseFacts.put("deletedDefsCount", dbDefsDeletedCount);
        caseFacts.put("placeCommitted", placeCommitted);
        caseFacts.put("placeAborted", placeAborted);
        caseFacts.put("committedPlaceCellFree", committedCellFree);
        caseFacts.put("fenceAwaitingAnchor", fenceAwaiting);
        caseFacts.put("pulseRestoreCommitted", pulseRestoreCommitted);
        caseFacts.put("pulseClosedByRestore", pulseClosedByRestore);
        caseFacts.put("activePulseRows", (long) dbPulses.size());
    }

    private void checkCase07(List<String> fails) {
        List<Map<String, Object>> unknownIntents = dbIntents.stream()
                .filter(i -> "UNKNOWN".equals(strVal(i.get("intent_state")))).toList();
        if (unknownIntents.isEmpty()) { fails.add("noUnknownIntent"); }
        boolean unknownReservationKept = unknownIntents.stream()
                .anyMatch(i -> dbReservationsByIntent.getOrDefault(strVal(i.get("intent_id")), 0L) >= 1L);
        if (!unknownIntents.isEmpty() && !unknownReservationKept) { fails.add("unknownIntentCellReservationNotKept"); }
        boolean shortFenceActive = dbFences.stream().anyMatch(f -> "ACTIVE".equals(strVal(f.get("fence_state")))
                && "OP_SHORT_TERM".equals(strVal(f.get("fence_kind"))));
        if (!shortFenceActive) { fails.add("noActiveOpShortTermFence"); }
        long extra = dbCheckpointCount - walEntries.size();
        // Actual probe flow: class-4 local commit flips intent/fence state and
        // halts without inserting an anchor checkpoint, so DB and WAL remain
        // in lockstep (prefix equality is enforced by db-common).
        if (extra != 0L) { fails.add("dbAndWalCheckpointCountsMustMatch"); }
        // Class-4 subject (probe-fixed intent id p2o7-c4): COMMITTED intent,
        // zero cell reservations (never recreated), fence COMMITTED_AWAITING_ANCHOR.
        Map<String, Object> class4Intent = dbIntents.stream()
                .filter(i -> "p2o7-c4".equals(strVal(i.get("intent_id")))).findFirst().orElse(null);
        if (class4Intent == null) {
            fails.add("class4IntentMissing");
        } else {
            long reservations = dbReservationsByIntent.getOrDefault(strVal(class4Intent.get("intent_id")), 0L);
            boolean fenceAwaiting = dbFences.stream().anyMatch(f -> "fence-p2o7-c4".equals(strVal(f.get("fence_id")))
                    && "COMMITTED_AWAITING_ANCHOR".equals(strVal(f.get("fence_state"))));
            caseFacts.put("class4IntentState", strVal(class4Intent.get("intent_state")));
            caseFacts.put("class4CellReservationCount", reservations);
            caseFacts.put("class4FenceAwaitingAnchor", fenceAwaiting);
            if (!"COMMITTED".equals(strVal(class4Intent.get("intent_state")))) {
                fails.add("class4IntentNotCommitted");
            }
            if (reservations != 0L) { fails.add("class4CellReservationsRecreated"); }
            if (!fenceAwaiting) { fails.add("class4FenceNotAwaitingAnchor"); }
        }
        if (!paperLogText.contains("HALTED_ANCHOR_SYNC_FAILED")
                && !probeRawText.contains("HALTED_ANCHOR_SYNC_FAILED")) {
            fails.add("haltAnchorSyncFailedNotObserved");
        }
        caseFacts.put("unknownIntentCount", (long) unknownIntents.size());
        caseFacts.put("unknownReservationKept", unknownReservationKept);
        caseFacts.put("shortFenceActive", shortFenceActive);
        caseFacts.put("extraDbCheckpoints", extra);
    }

    private void checkCase07B(List<String> fails, long srcCp) {
        boolean walUnchanged = sourceWalLineCount < 0 || sourceWalSha256.isBlank()
                || sourceWalSha256.equals(walSha256);
        if (!walUnchanged) { fails.add("walChanged"); }
        if (dbLoaded && dbCheckpointCount != srcCp) { fails.add("dbCheckpointsChanged"); }
        boolean haltObserved = paperLogText.contains("HALTED_LOCAL_COMMIT_OUTCOME_UNKNOWN")
                || probeRawText.contains("HALTED_LOCAL_COMMIT_OUTCOME_UNKNOWN")
                || probeRawText.contains("LOCAL_COMMIT_OUTCOME_UNKNOWN");
        if (!haltObserved) { fails.add("haltLocalCommitOutcomeUnknownNotObserved"); }
        // The plan explicitly forbids asserting residual-row presence here: correlate by probe id if given.
        List<String> probeIntentIds = findStringsByKeyFragments(probeJson, List.of("intent"), List.of("id"));
        Set<String> dbIntentIds = new HashSet<>();
        Map<String, String> stateById = new HashMap<>();
        for (Map<String, Object> i : dbIntents) {
            dbIntentIds.add(strVal(i.get("intent_id")));
            stateById.put(strVal(i.get("intent_id")), strVal(i.get("intent_state")));
        }
        String matchedId = null;
        for (String pid : probeIntentIds) {
            if (dbIntentIds.contains(pid)) {
                matchedId = pid;
                break;
            }
        }
        boolean hasUnknown = dbIntents.stream().anyMatch(i -> "UNKNOWN".equals(strVal(i.get("intent_state"))));
        boolean hasPlace = dbIntents.stream().anyMatch(i -> "PLACE".equals(strVal(i.get("op_kind"))));
        if (matchedId == null && !hasUnknown && !hasPlace) {
            fails.add("noCorrelatableIntentRowForLocalUnknown");
        }
        caseFacts.put("probeIntentIdMatchedInDb", matchedId != null);
        caseFacts.put("matchedIntentState", matchedId == null ? "" : stateById.getOrDefault(matchedId, ""));
        caseFacts.put("unknownIntentPresent", hasUnknown);
        caseFacts.put("walUnchanged", walUnchanged);
        caseFacts.put("dbCheckpointCount", dbCheckpointCount);
        caseFacts.put("sourceDbCheckpointCount", srcCp);
        caseFacts.put("cellReservationCount", dbTableCounts.getOrDefault("cell_reservations", -1L));
        long activeFences = dbFences.stream().filter(f -> "ACTIVE".equals(strVal(f.get("fence_state")))).count();
        caseFacts.put("activeFenceCount", activeFences);
    }

    private void checkCase08(List<String> fails) {
        try {
            checkCase08Inner(fails);
        } catch (IOException ex) {
            fails.add("datFixtureIo:" + sanitizeStatic(ex.getMessage()));
        }
    }

    private void checkCase08Inner(List<String> fails) throws IOException {
        boolean gen2 = dbGenerations.stream().anyMatch(g -> numVal(g.get("min_committed_gen")) >= 2L);
        if (!gen2) { fails.add("noGenerationAtLeastG2Committed"); }
        boolean resCommitted = dbGenReservations.stream().anyMatch(r -> "COMMITTED".equals(strVal(r.get("reservation_state"))));
        boolean resNoEffect = dbGenReservations.stream().anyMatch(r -> "NO_EFFECT".equals(strVal(r.get("reservation_state"))));
        boolean grantNoEffect = dbGenReservations.stream().anyMatch(r -> "NO_EFFECT".equals(strVal(r.get("reservation_state")))
                && "GRANT".equals(strVal(r.get("op_kind"))))
                || dbAttemptsByPhase.keySet().stream().anyMatch(k -> k.equals("NO_EFFECT:GRANT"));
        if (!resCommitted) { fails.add("noCommittedReservation"); }
        if (!resNoEffect) { fails.add("noNoEffectReservation"); }
        if (!grantNoEffect) { fails.add("noGrantNoEffectTrace"); }
        for (String state : List.of("READABLE_CLEAN_NO_CUSTOM_MARKERS", "READABLE_WITH_CUSTOM_MARKERS",
                "FILE_ABSENT", "OWNER_MISMATCH", "MULTIPLE_OR_CORRUPT_OR_UNREADABLE")) {
            if (!probeRawText.contains(state)) {
                fails.add("probeMissingDatState:" + state);
            }
        }
        // Fixture .dat files the probe left inside the work dir, with real hashes.
        List<Path> fixtures = new ArrayList<>();
        Path probeDir = runDir.resolve("probe");
        if (Files.isDirectory(probeDir, LinkOption.NOFOLLOW_LINKS)) {
            try (var stream = Files.walk(probeDir)) {
                stream.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)
                                && f.getFileName() != null && f.getFileName().toString().endsWith(".dat"))
                        .forEach(fixtures::add);
            }
        }
        // Plus any .dat paths named by the probe result that resolve inside the work dir.
        Set<String> probeHex = new HashSet<>();
        collectHex64(probeJson, probeHex);
        List<Object> fixtureFacts = new ArrayList<>();
        boolean anyShaMatched = probeHex.isEmpty();
        for (Path f : fixtures) {
            String sha = sha256Hex(f);
            if (probeHex.contains(sha)) {
                anyShaMatched = true;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("path", relDisplay(f));
            row.put("sha256", sha);
            row.put("size", Files.size(f));
            fixtureFacts.add(row);
        }
        if (fixtures.isEmpty()) { fails.add("noProbeDatFixturesInWorkDir"); }
        if (!probeHex.isEmpty() && !anyShaMatched) { fails.add("probeRecordedShaDoesNotMatchAnyFixtureDat"); }
        caseFacts.put("generationAtLeastG2", gen2);
        caseFacts.put("grantNoEffectTrace", grantNoEffect);
        caseFacts.put("datFixtures", fixtureFacts);
        caseFacts.put("probeRecordedDatShaMatched", anyShaMatched);
    }

    private void checkCase09(List<String> fails) {
        if (dbDropStatuses.getOrDefault("SKIP", 0L) < 1L) { fails.add("noDropSkipRow"); }
        if (dbDropStatuses.getOrDefault("OBSERVED", 0L) < 1L) { fails.add("noDropObservedRow"); }
        for (String st : List.of("NOT_ELIGIBLE_PRE_BOUNDARY", "FIRED", "UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY")) {
            if (dbBreakStatuses.getOrDefault(st, 0L) < 1L) {
                fails.add("noBreakAuditRow:" + st);
            }
        }
        boolean breakCommittedIntent = dbIntents.stream().anyMatch(i -> "BREAK".equals(strVal(i.get("op_kind")))
                && "COMMITTED".equals(strVal(i.get("intent_state"))));
        if (!breakCommittedIntent) { fails.add("noCommittedBreakIntent"); }
        boolean brkActive = dbFences.stream().anyMatch(f -> "ACTIVE".equals(strVal(f.get("fence_state")))
                && strVal(f.get("resource_key")).startsWith("brk:"));
        if (!brkActive) { fails.add("noActiveBrkFenceForUnknownPartial"); }
        boolean dropActive = dbFences.stream().anyMatch(f -> "ACTIVE".equals(strVal(f.get("fence_state")))
                && strVal(f.get("resource_key")).startsWith("drop:"));
        if (!dropActive) { fails.add("noRetainedDropFence"); }
        boolean reconcile = dbFences.stream().anyMatch(f -> strVal(f.get("resource_key")).startsWith("brk-reconcile:"));
        if (!reconcile) { fails.add("noBrkReconcileFence"); }
        if (dbDefsDeletedCount < 1L) { fails.add("noDeletedDefAfterRelease"); }
        caseFacts.put("dropStatuses", new LinkedHashMap<>(dbDropStatuses));
        caseFacts.put("breakAuditStatuses", new LinkedHashMap<>(dbBreakStatuses));
        caseFacts.put("activeBrkFenceRetained", brkActive);
        caseFacts.put("retainedDropFence", dropActive);
        caseFacts.put("brkReconcileFencePresent", reconcile);
        caseFacts.put("deletedDefsCount", dbDefsDeletedCount);
    }

    private Set<Long> probeAnchorSeqs() {
        Set<Long> out = new TreeSet<>();
        Matcher m = ANCHOR_FILE_NAME.matcher(probeRawText == null ? "" : probeRawText);
        while (m.find()) {
            try { out.add(Long.parseLong(m.group(1))); } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    // ------------------------------------------------------------------ report / evidence

    private Map<String, Object> reportObject(boolean allPassed) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", REPORT_SCHEMA);
        report.put("caseId", caseId);
        report.put("runId", runId);
        report.put("runExecutionId", runExecutionId);
        report.put("configProfileId", configProfileId);
        report.put("sealedRestoreSetId", sealedRestoreSetId);
        List<Object> checkObjs = new ArrayList<>();
        for (CheckRec c : checks) {
            Map<String, Object> co = new LinkedHashMap<>();
            co.put("id", c.id);
            co.put("passed", c.passed);
            co.put("detail", c.detail);
            co.put("observed", sanitizeObserved(c.observed));
            checkObjs.add(co);
        }
        report.put("checks", checkObjs);
        report.put("passed", allPassed);
        report.put("allPassed", allPassed);
        report.put("checkCount", (long) checks.size());
        report.put("failedCount", failedCount());
        return report;
    }

    private Map<String, Object> evidenceObject(boolean allPassed) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("schema", EVIDENCE_SCHEMA);
        ev.put("caseId", caseId);
        ev.put("runId", runId);
        ev.put("runExecutionId", runExecutionId);
        ev.put("configProfileId", configProfileId);
        ev.put("sealedRestoreSetId", sealedRestoreSetId);
        ev.put("sourceRunExecutionId", sourceRunExecutionId);
        ev.put("passed", allPassed);
        ev.put("allPassed", allPassed);
        ev.put("verifiedAtUtc", Instant.now().toString());
        ev.put("checkCount", (long) checks.size());
        ev.put("failedCount", failedCount());
        List<String> failedIds = new ArrayList<>();
        for (CheckRec c : checks) {
            if (!c.passed) {
                failedIds.add(c.id);
            }
        }
        ev.put("failedCheckIds", failedIds);

        Map<String, Object> manifests = new LinkedHashMap<>();
        manifests.put("baseManifestSha256", baseManifestSha256);
        manifests.put("initManifestSha256", initManifestSha256);
        manifests.put("sourceManifestSha256", sourceManifestSha256);
        manifests.put("p1ProofSha256", p1ProofSha256);
        manifests.put("layer1BeforeSha256", layer1BeforeSha256.isBlank()
                ? shaOrEmpty(layer1BeforePath) : layer1BeforeSha256);
        manifests.put("layer1AfterSha256", layer1AfterSha256.isBlank()
                ? shaOrEmpty(layer1AfterPath) : layer1AfterSha256);
        manifests.put("baseManifest", relDisplay(baseManifestPath));
        manifests.put("initManifest", relDisplay(initManifestPath));
        manifests.put("sourceManifest", relDisplay(sourceManifestPath));
        ev.put("layerManifests", manifests);

        Map<String, Object> source = new LinkedHashMap<>();
        source.put("sourceImageDir", relDisplay(sourceImageDir));
        source.put("manifestFileCount", (long) sourceFiles.size());
        source.put("verifiedAtStartCount", sourceFilesVerifiedStart);
        source.put("manifestShaUnchangedFinal", sourceManifestSha256.equals(shaOrEmpty(sourceManifestPath)));
        ev.put("source", source);

        ev.put("tools", toolFacts == null ? new LinkedHashMap<>() : sanitizeObserved(toolFacts));

        List<Object> wireSummaries = new ArrayList<>();
        for (Map<String, Object> w : wireJsons) {
            Map<String, Object> s = new LinkedHashMap<>();
            if (w == null) {
                s.put("parseable", false);
            } else {
                s.put("parseable", true);
                s.put("mode", Objects.requireNonNullElse(firstStringField(w, "mode", "clientMode"), ""));
                s.put("username", Objects.requireNonNullElse(stringField(w, "username"), ""));
                s.put("completed", Objects.requireNonNullElse(boolField(w, "completed"), Boolean.FALSE));
                s.put("errorsEmpty", errorsEmpty(w));
                s.put("negotiatedCaps", new ArrayList<>(collectCaps(w)));
            }
            wireSummaries.add(s);
        }
        ev.put("wireReports", wireSummaries);

        Map<String, Object> probeSummary = new LinkedHashMap<>();
        if (probeJson == null) {
            probeSummary.put("parseable", false);
        } else {
            List<Object> pc = listField(probeJson, "checks");
            long pcFailed = 0L;
            if (pc != null) {
                for (Object o : pc) {
                    Map<String, Object> c = asObject(o);
                    if (c == null || !Boolean.TRUE.equals(firstBoolField(c, "passed", "ok"))) {
                        pcFailed++;
                    }
                }
            }
            probeSummary.put("parseable", true);
            probeSummary.put("ok", Objects.requireNonNullElse(boolField(probeJson, "ok"), Boolean.FALSE));
            probeSummary.put("checkCount", pc == null ? -1L : (long) pc.size());
            probeSummary.put("failedCheckCount", pcFailed);
        }
        ev.put("probe", probeSummary);

        Map<String, Object> contractSummary = new LinkedHashMap<>();
        if (contractReportPath == null) {
            contractSummary.put("supplied", false);
        } else if (contractJson == null) {
            contractSummary.put("supplied", true);
            contractSummary.put("parseable", false);
        } else {
            contractSummary.put("supplied", true);
            contractSummary.put("parseable", true);
            contractSummary.put("schema", Objects.requireNonNullElse(stringField(contractJson, "schema"), ""));
            contractSummary.put("allPassed", Objects.requireNonNullElse(firstBoolField(contractJson, "allPassed", "passed"), Boolean.FALSE));
            contractSummary.put("failedCount", Objects.requireNonNullElse(longField(contractJson, "failedCount"), -1L));
            contractSummary.put("sha256", shaOrEmpty(contractReportPath));
        }
        ev.put("contract", contractSummary);

        Map<String, Object> logs = new LinkedHashMap<>();
        logs.put("paperOutLog", relDisplay(paperOutLogPath));
        logs.put("paperLatestLog", relDisplay(paperLatestLogPath));
        logs.put("paperOutSha256", shaOrEmpty(paperOutLogPath));
        logs.put("paperLatestSha256", shaOrEmpty(paperLatestLogPath));
        logs.put("gatesPassedLine", GATES_PASSED.matcher(paperLogText).find());
        logs.put("probeReadyLine", paperLogText.contains("FUGU_P2_PROBE_READY case=" + caseId));
        logs.put("paperDone", paperLogText.contains("Done ("));
        logs.put("startupHaltedPresent", paperLogText.contains("startup HALTED"));
        ev.put("paperLogs", logs);

        Map<String, Object> db = new LinkedHashMap<>();
        db.put("liveDbPath", liveDbPath == null ? "" : relDisplay(liveDbPath));
        db.put("liveDbSha256", liveDbSha256);
        db.put("liveDbSize", liveDbSize);
        db.put("liveDbWalSidecarPresent", liveDbWalPresent);
        db.put("liveDbShmSidecarPresent", liveDbShmPresent);
        db.put("loadedViaThrowawayCopy", dbLoaded);
        db.put("tableCount", dbSchemaTableCount);
        db.put("indexCount", dbSchemaIndexCount);
        db.put("triggerCount", dbSchemaTriggerCount);
        db.put("checkpointCount", dbCheckpointCount);
        db.put("walLineCount", (long) walEntries.size());
        db.put("walSha256", walSha256);
        db.put("mirrorSha256", mirrorSha256);
        db.put("tableCounts", new LinkedHashMap<>(dbTableCounts));
        List<Object> snaps = new ArrayList<>();
        for (Map.Entry<Long, Path> e : snapshotFilesBySeq.entrySet()) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("seq", e.getKey());
            s.put("path", relDisplay(e.getValue()));
            s.put("sha256", shaOrEmpty(e.getValue()));
            s.put("referencedByWal", referencedBases.contains(e.getKey()));
            s.put("walReferencedSha256", snapshotShaByBase.getOrDefault(e.getKey(), ""));
            snaps.add(s);
        }
        db.put("snapshots", snaps);
        db.put("missingReferencedSnapshotSeqs", new ArrayList<>(missingReferenced));
        db.put("orphanSnapshotSeqs", new ArrayList<>(orphanSnapshotSeqs));
        db.put("sourceWalLineCount", sourceWalLineCount);
        db.put("sourceWalSha256", sourceWalSha256);
        db.put("sourceMirrorSha256", sourceMirrorSha256);
        db.put("sourceDbCheckpointCount", sourceDbCheckpointCount);
        ev.put("database", db);

        Map<String, Object> eff = new LinkedHashMap<>();
        eff.put("sha256", shaOrEmpty(effectiveConfigPath));
        eff.put("advertiseChunkSplit", effectiveJson == null ? "missing"
                : String.valueOf(findBool(effectiveJson, "advertiseChunkSplit", "advertise-chunk-split", "advertise_chunk_split")));
        eff.put("maxPlayers", effectiveJson == null ? "missing"
                : String.valueOf(findLong(effectiveJson, "maxPlayers", "max-players", "max_players")));
        ev.put("effectiveConfig", eff);

        Map<String, Object> secrets = new LinkedHashMap<>();
        secrets.put("secretFree", findCheck("secrets-no-leak") != null && findCheck("secrets-no-leak").passed);
        secrets.put("liveConfigSecretValuesCheckedInternally", (long) secretValues.size());
        secrets.put("excludedByDesign", "plugins/FuguCore/config.yml, plugins/FuguBlocks/config.yml, runtime/*.secret");
        ev.put("secrets", secrets);

        ev.put("caseDiskFacts", sanitizeObserved(caseFacts == null ? new LinkedHashMap<>() : caseFacts));
        ev.put("outputs", Map.of(
                "report", relDisplay(outReport),
                "evidence", relDisplay(outEvidence),
                "outputEscapedWorkDir", outputEscaped));
        return ev;
    }

    private Map<String, Object> sanitizeObserved(Map<String, Object> observed) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : observed.entrySet()) {
            out.put(e.getKey(), sanitizeValue(e.getValue()));
        }
        return out;
    }

    private Object sanitizeValue(Object v) {
        if (v instanceof String s) {
            return sanitize(s);
        }
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> map = asObject(m);
            return map == null ? sanitize(String.valueOf(v)) : sanitizeObserved(map);
        }
        if (v instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            int limit = Math.min(list.size(), 64);
            for (int i = 0; i < limit; i++) {
                out.add(sanitizeValue(list.get(i)));
            }
            if (list.size() > limit) {
                out.add("...(" + (list.size() - limit) + " more)");
            }
            return out;
        }
        return v;
    }

    // ------------------------------------------------------------------ db helpers

    private interface RowMapper {
        void accept(Map<String, Object> row) throws SQLException;
    }

    private static List<Map<String, Object>> queryRows(Connection conn, String sql, Object... params)
            throws SQLException {
        List<Map<String, Object>> out = new ArrayList<>();
        java.sql.PreparedStatement ps = conn.prepareStatement(sql);
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
        try (ps; ResultSet rs = ps.executeQuery()) {
            ResultSetMetaData md = rs.getMetaData();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int c = 1; c <= md.getColumnCount(); c++) {
                    row.put(md.getColumnLabel(c).toLowerCase(Locale.ROOT), rs.getObject(c));
                }
                out.add(row);
            }
        }
        return out;
    }

    private static long queryLong(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1L;
        }
    }

    private static String strVal(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static long numVal(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v instanceof String s) {
            try { return Long.parseLong(s.trim()); } catch (NumberFormatException ignored) { return 0L; }
        }
        return 0L;
    }

    // ------------------------------------------------------------------ generic helpers

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        if (!(value instanceof Map<?, ?>)) {
            return null;
        }
        return (Map<String, Object>) value;
    }

    private static String stringField(Map<String, Object> obj, String field) {
        if (obj == null) {
            return null;
        }
        Object v = obj.get(field);
        return v instanceof String s ? s : null;
    }

    private static String firstStringField(Map<String, Object> obj, String... fields) {
        if (obj == null) {
            return null;
        }
        for (String f : fields) {
            String v = stringField(obj, f);
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    private static Long longField(Map<String, Object> obj, String field) {
        if (obj == null) {
            return null;
        }
        Object v = obj.get(field);
        if (v instanceof Long l) {
            return l;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        return null;
    }

    private static Long firstLongField(Map<String, Object> obj, String... fields) {
        if (obj == null) {
            return null;
        }
        for (String f : fields) {
            Long v = longField(obj, f);
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    private static Long firstLongFieldByAliases(Map<String, Object> obj, String... fields) {
        return firstLongField(obj, fields);
    }

    private static Boolean boolField(Map<String, Object> obj, String field) {
        if (obj == null) {
            return null;
        }
        Object v = obj.get(field);
        return v instanceof Boolean b ? b : null;
    }

    private static Boolean firstBoolField(Map<String, Object> obj, String... fields) {
        if (obj == null) {
            return null;
        }
        for (String f : fields) {
            Boolean v = boolField(obj, f);
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> listField(Map<String, Object> obj, String field) {
        if (obj == null) {
            return null;
        }
        Object v = obj.get(field);
        return v instanceof List<?> ? (List<Object>) v : null;
    }

    private static boolean emptyListField(Map<String, Object> obj, String field) {
        List<Object> l = listField(obj, field);
        return l != null && l.isEmpty();
    }

    private static Object findValue(Object root, String... keys) {
        Set<String> wanted = new HashSet<>();
        for (String k : keys) {
            wanted.add(k.toLowerCase(Locale.ROOT));
        }
        Object[] hit = new Object[1];
        findValueRec(root, wanted, hit, 0);
        return hit[0];
    }

    private static void findValueRec(Object node, Set<String> wanted, Object[] hit, int depth) {
        if (hit[0] != null || depth > 14 || node == null) {
            return;
        }
        if (node instanceof Map<?, ?> m) {
            Map<String, Object> map = asObject(m);
            if (map == null) {
                return;
            }
            for (Map.Entry<String, Object> e : map.entrySet()) {
                if (wanted.contains(e.getKey().toLowerCase(Locale.ROOT)) && e.getValue() != null) {
                    hit[0] = e.getValue();
                    return;
                }
            }
            for (Object v : map.values()) {
                findValueRec(v, wanted, hit, depth + 1);
                if (hit[0] != null) {
                    return;
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object v : list) {
                findValueRec(v, wanted, hit, depth + 1);
                if (hit[0] != null) {
                    return;
                }
            }
        }
    }

    private static String stringValueByExactKey(Object root, String key) {
        Object v = findValue(root, key);
        return v instanceof String s ? s : null;
    }

    private static Boolean findBool(Object root, String... keys) {
        Object v = findValue(root, keys);
        return v instanceof Boolean b ? b : null;
    }

    private static Long findLong(Object root, String... keys) {
        Object v = findValue(root, keys);
        if (v instanceof Long l) {
            return l;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        return null;
    }

    private static List<Object> firstListByKeys(Object root, String... keys) {
        Object v = findValue(root, keys);
        if (v instanceof List<?> list) {
            @SuppressWarnings("unchecked")
            List<Object> cast = (List<Object>) list;
            return cast;
        }
        return null;
    }

    private static String findStringByKeyFragments(Object root, List<String> mustContainAll, List<String> anyContain) {
        String[] hit = new String[1];
        findStringFragRec(root, mustContainAll, anyContain, hit, 0);
        return hit[0];
    }

    private static void findStringFragRec(Object node, List<String> must, List<String> any,
                                          String[] hit, int depth) {
        if (hit[0] != null || depth > 14 || node == null) {
            return;
        }
        if (node instanceof Map<?, ?> m) {
            Map<String, Object> map = asObject(m);
            if (map == null) {
                return;
            }
            for (Map.Entry<String, Object> e : map.entrySet()) {
                String k = e.getKey().toLowerCase(Locale.ROOT);
                boolean allMust = must.stream().allMatch(f -> k.contains(f.toLowerCase(Locale.ROOT)));
                boolean anyOk = any.isEmpty()
                        || any.stream().anyMatch(f -> k.contains(f.toLowerCase(Locale.ROOT)));
                if (allMust && anyOk && e.getValue() instanceof String s && !s.isBlank()) {
                    hit[0] = s;
                    return;
                }
            }
            for (Object v : map.values()) {
                findStringFragRec(v, must, any, hit, depth + 1);
                if (hit[0] != null) {
                    return;
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object v : list) {
                findStringFragRec(v, must, any, hit, depth + 1);
                if (hit[0] != null) {
                    return;
                }
            }
        }
    }

    private static Long findLongByKeyFragments(Object root, List<String> mustContainAny, List<String> anyContain) {
        Long[] hit = new Long[1];
        findLongFragRec(root, mustContainAny, anyContain, hit, 0);
        return hit[0];
    }

    private static void findLongFragRec(Object node, List<String> must, List<String> any,
                                        Long[] hit, int depth) {
        if (hit[0] != null || depth > 14 || node == null) {
            return;
        }
        if (node instanceof Map<?, ?> m) {
            Map<String, Object> map = asObject(m);
            if (map == null) {
                return;
            }
            for (Map.Entry<String, Object> e : map.entrySet()) {
                String k = e.getKey().toLowerCase(Locale.ROOT);
                boolean mustOk = must.isEmpty()
                        || must.stream().anyMatch(f -> k.contains(f.toLowerCase(Locale.ROOT)));
                boolean anyOk = any.isEmpty()
                        || any.stream().anyMatch(f -> k.contains(f.toLowerCase(Locale.ROOT)));
                if (mustOk && anyOk && e.getValue() instanceof Number n) {
                    hit[0] = n.longValue();
                    return;
                }
            }
            for (Object v : map.values()) {
                findLongFragRec(v, must, any, hit, depth + 1);
                if (hit[0] != null) {
                    return;
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object v : list) {
                findLongFragRec(v, must, any, hit, depth + 1);
                if (hit[0] != null) {
                    return;
                }
            }
        }
    }

    private static List<String> findStringsByKeyFragments(Object root, List<String> mustContainAll, List<String> anyContain) {
        List<String> out = new ArrayList<>();
        findStringsRec(root, mustContainAll, anyContain, out, 0);
        return out;
    }

    private static void findStringsRec(Object node, List<String> must, List<String> any,
                                       List<String> out, int depth) {
        if (depth > 14 || node == null || out.size() > 64) {
            return;
        }
        if (node instanceof Map<?, ?> m) {
            Map<String, Object> map = asObject(m);
            if (map == null) {
                return;
            }
            for (Map.Entry<String, Object> e : map.entrySet()) {
                String k = e.getKey().toLowerCase(Locale.ROOT);
                boolean allMust = must.stream().allMatch(f -> k.contains(f.toLowerCase(Locale.ROOT)));
                boolean anyOk = any.isEmpty()
                        || any.stream().anyMatch(f -> k.contains(f.toLowerCase(Locale.ROOT)));
                if (allMust && anyOk && e.getValue() instanceof String s && !s.isBlank()) {
                    out.add(s);
                }
            }
            for (Object v : map.values()) {
                findStringsRec(v, must, any, out, depth + 1);
            }
        } else if (node instanceof List<?> list) {
            for (Object v : list) {
                findStringsRec(v, must, any, out, depth + 1);
            }
        }
    }

    private static void collectHex64(Object node, Set<String> out) {
        if (node == null) {
            return;
        }
        if (node instanceof String s && HEX64.matcher(s.trim().toLowerCase(Locale.ROOT)).matches()) {
            out.add(s.trim().toLowerCase(Locale.ROOT));
        } else if (node instanceof Map<?, ?> m) {
            Map<String, Object> map = asObject(m);
            if (map != null) {
                for (Object v : map.values()) {
                    collectHex64(v, out);
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object v : list) {
                collectHex64(v, out);
            }
        }
    }

    private static boolean isLoopbackText(String addr) {
        String a = addr.strip().toLowerCase(Locale.ROOT);
        return a.equals("127.0.0.1") || a.equals("::1") || a.equals("localhost")
                || a.startsWith("127.") || a.equals("[::1]");
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    private String shaOrEmpty(Path p) {
        if (p == null || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(p)) {
            return "";
        }
        try {
            return sha256Hex(p);
        } catch (IOException ignored) {
            return "";
        }
    }

    private static boolean isSymlink(Path p) {
        return p != null && Files.isSymbolicLink(p);
    }

    private String relDisplay(Path p) {
        if (p == null) {
            return "";
        }
        Path abs = p.toAbsolutePath().normalize();
        if (isInsideCi(runDir, abs)) {
            Path rel = runDir.relativize(abs);
            return rel.toString().replace('\\', '/');
        }
        return abs.getFileName() == null ? "" : abs.getFileName().toString();
    }

    private String sanitize(String s) {
        if (s == null) {
            return "";
        }
        String out = s;
        for (String secret : secretValues) {
            if (!secret.isBlank()) {
                out = out.replace(secret, "[redacted]");
            }
        }
        out = out.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ');
        if (out.length() > 500) {
            out = out.substring(0, 500) + "...";
        }
        return out;
    }

    private static String sanitizeStatic(String s) {
        if (s == null) {
            return "";
        }
        String out = s.replace('\n', ' ').replace('\r', ' ');
        return out.length() > 500 ? out.substring(0, 500) : out;
    }

    private static String recomputeConfigProfileId(Map<String, String> byName) {
        String canonical = new TreeMap<>(byName).entrySet().stream()
                .map(e -> e.getKey() + ":" + e.getValue())
                .reduce((a, b) -> a + "\n" + b).orElse("");
        return sha256Hex(canonical.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String sha256Hex(Path path) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    md.update(buf, 0, n);
                }
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static boolean isInsideCi(Path parent, Path child) {
        String p = parent.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
        String c = child.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
        if (c.equals(p)) {
            return true;
        }
        String prefix = p.endsWith("\\") || p.endsWith("/") ? p : p + "\\";
        return c.startsWith(prefix) || c.startsWith(p + "/");
    }

    private static boolean samePathCi(Path a, Path b) {
        if (a == null || b == null) {
            return false;
        }
        return a.toAbsolutePath().normalize().toString()
                .equalsIgnoreCase(b.toAbsolutePath().normalize().toString());
    }

    private static void writeTextAtomic(Path target, String text) throws IOException {
        Path abs = target.toAbsolutePath().normalize();
        Path parent = abs.getParent();
        if (parent == null) {
            parent = Path.of(".").toAbsolutePath();
        }
        Files.createDirectories(parent);
        if (Files.isSymbolicLink(abs)) {
            Files.delete(abs);
        }
        Path tmp = parent.resolve(abs.getFileName().toString() + ".tmp-" + java.util.UUID.randomUUID());
        try {
            Files.write(tmp, text.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
            try {
                Files.move(tmp, abs, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // Temp cleanup failure must not mask the write result.
            }
        }
    }

    private static void deleteTreeQuietly(Path root) {
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) { }
            });
        } catch (IOException | RuntimeException ignored) { }
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) { }
    }
}
