package dev.fugu.blocks.harness.p2maint.verifier;

import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.StartupClassifier;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.model.StartupClassificationReport;
import dev.fugu.blocks.vm.BlockScriptVm;
import dev.fugu.blocks.vm.JdbcBreakScriptAuditRepository;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator;
import dev.fugu.blocks.vm.VmPulsePort;
import dev.fugu.blocks.vm.VmWorldPort;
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
import java.sql.PreparedStatement;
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
import java.util.stream.Stream;

/**
 * Lane V independent verifier for B-233b P2-MAINT cases (plan
 * B-233b-P2-MAINT-RUN sections 2.3/3/4, lane PM-B).
 *
 * <p>Runs after {@code P2MaintTool} has stopped, against one isolated work
 * dir. Tool-reported PASS words are never trusted: the verifier re-reads the
 * final {@code blocks.db} from a fresh read-only inspection copy, re-reads
 * the external anchor WAL/mirror/snapshots/restore manifests, re-runs the
 * production {@link ExternalWalStore#verifyExternalSelfConsistency()} and
 * {@link StartupClassifier}, re-hashes layer-1/proof/source-manifest files,
 * and (case P2M-08) re-executes the negative controls on its own copies
 * under {@code verifier-negative/}. The work dir's final state is never
 * mutated: all scratch work lives under {@code verifier-tmp/} and
 * {@code verifier-negative/}. Outputs are UTF-8 without BOM via temp file +
 * atomic rename. Missing or malformed inputs become FAIL checks, never
 * crashes.
 */
public final class P2MaintVerifier {

    private static final String REPORT_SCHEMA = "b233b-p2-maint-verification-report/v1";
    private static final String EVIDENCE_SCHEMA = "b233b-p2-maint-evidence/v1";
    private static final String TOOL_RESULT_SCHEMA = "b233b-p2-maint-result/v1";
    private static final String LAYER1_SCHEMA = "b233b-p2-maint-layer1/v1";
    private static final String TOOLS_SCHEMA = "b233b-p2-maint-tools/v1";
    private static final String BASE_MANIFEST_SCHEMA = "b233b-layer1-base-manifest/v1";
    private static final List<String> PAPER_ONLY_CHECK_IDS = List.of(
            "RENDERED_CONFIGS_PAPER_ONLY", "SERVER_PROPERTIES_HARDENED");
    private static final Pattern LISTENING_STRING = Pattern.compile(
            "^(127\\.0\\.0\\.1|\\[::1\\]|::1):(\\d+)$");
    private static final String EXPECTED_CONFIG_PROFILE_ID =
            "2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98";
    private static final String EXPECTED_SEALED_RESTORE_SET_ID =
            "sealed-8ef40dd34703eb74d42a2910f7834f03";
    private static final String EXPECTED_SOURCE_MANIFEST_SHA256 =
            "119b53bf6ef9eb5e46683dfeb31db9ccd0f736816b3c318a210e03a25b7edc00";
    private static final String EXPECTED_P1_PROOF_SHA256 =
            "46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2";
    private static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern CASE_PREFIX = Pattern.compile("^(P2M-\\d{2})\\b");
    private static final Set<Long> FORBIDDEN_PORTS = Set.of(8787L, 28895L, 25565L,
            1123L, 1124L, 1125L, 25575L, 25576L, 25577L);
    private static final List<String> RUNTIME_REQUIRED_KEYS = List.of(
            "caseId", "runId", "paperStarted", "paperExitCode", "dedicatedLoopbackPort",
            "forbiddenPortsAccessed", "sharedGateway8787Accesses", "realAi28895Accesses",
            "externalEgressConnections", "listenersAfterStop", "authlibLoopbackPinned",
            "unifiedResourcePackEnabled", "ownedProcessesStopped", "allOwnedProcessesStopped",
            "cleanPaperStop", "layer1Immutable", "note",
            "portsFreed", "dedicatedPortFreedAfterStop", "nonLoopbackListeners",
            "paperListeningPorts", "netstatEvidenceKind", "netstatSampledRowCount");
    private static final List<String> PAPER_FATAL_PATTERNS = List.of(
            "Encountered an unexpected exception", "Exception in server tick loop",
            "OutOfMemoryError", "Failed to start the minecraft server", "Could not load plugin");
    private static final Map<String, List<String>> REQUIRED_TOOL_IDS = requiredToolIds();
    private static final Pattern[] SECRET_SHAPES = {
            Pattern.compile("(?i)bearer\\s+\\S+"),
            Pattern.compile("(?i)authorization\\s*[:=]"),
            Pattern.compile("(?i)api[-_]?key\\s*[:=]\\s*\\S+"),
            Pattern.compile("(?i)https?://[^\\s\"']*webhook[^\\s\"']*"),
            Pattern.compile("(?i)(?<![a-z0-9])sk-[a-z0-9_-]{8,}"),
            Pattern.compile("(?i)password\\s*[:=]\\s*\\S+")};

    private static Map<String, List<String>> requiredToolIds() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        List<String> common = List.of("BASELINE_B1_IDENTITY", "EXTERNAL_WAL_SELF_CONSISTENT",
                "LOCAL_EXTERNAL_ROWS_MATCH", "STARTUP_CLASSIFIER_EXPECTED");
        m.put("P2M-01", join(common, "B1A_CLASSIFY_READONLY", "B1A_PLAN_SHAPE", "B1A_CLOSE_RESULT",
                "B1A_TWO_PHASE_RECORDED", "B1A_OLD_DROP_FENCE_PRESERVED",
                "B1A_STEP3_RESIDUAL_DROP_FENCE", "B1A_CLEAN_VARIANT_NORMAL_START"));
        m.put("P2M-02", join(common, "B1B_CLASSIFY_READONLY", "B1B_MISMATCH_REJECTED_ZERO_WRITE",
                "B1B_PLAN_INHERITS_ID", "B1B_CLOSE_RESULT", "B1B_TWO_PHASE_RECORDED",
                "B1B_OLD_DROP_FENCE_PRESERVED", "B1B_SCOPE_FALSE_KEEPS_FENCE_ACTIVE"));
        m.put("P2M-03", join(common, "B1C_CLASSIFY_READONLY", "B1C_MISMATCH_REJECTED_ZERO_WRITE",
                "B1C_PLAN_INHERITS_OLD_ID", "B1C_CLOSE_RESULT_SAME_ID", "B1C_NO_NEW_ID_ANYWHERE",
                "B1C_TWO_PHASE_RECORDED"));
        m.put("P2M-04", join(common, "B2_CLASSIFY_READONLY", "B2_MISMATCH_REJECTED_ZERO_WRITE",
                "B2_PLAN_INHERITS_OLD_ID", "B2_CLOSE_RESULT", "B2_TWO_PHASE_RECORDED",
                "B2_SCOPE_FALSE_KEEPS_FENCE_ACTIVE"));
        m.put("P2M-05", join(common, "C_CLASSIFY_READONLY", "C_MISMATCH_REJECTED_ZERO_WRITE",
                "C_PLAN_INHERITS_OLD_ID", "C_CLOSE_RESULT_UNKNOWN_PARTIAL", "C_FENCE_STAYS_ACTIVE",
                "C_TWO_PHASE_RECORDED", "C_LOGICAL_DELETE_STILL_BLOCKED",
                "C_STEP3_RESIDUAL_UNRESOLVED"));
        m.put("P2M-06", join(common, "CONTINUATION_SAME_ID_ALLOWED", "CONTINUATION_NO_NEW_ID_CREATED",
                "CONTINUATION_TERMINAL_REEXEC_REJECTED_ZERO_WRITE",
                "CONTINUATION_NEW_ID_APPROVAL_REJECTED", "CONTINUATION_COMPLETED_B1A_REEXEC_REJECTED"));
        m.put("P2M-07", join(common, "REJECT_PLACEMENT_GEN_MISMATCH", "REJECT_B1A_NONNULL_PREV",
                "REJECT_B1B_NULL_WRONG_PREV", "REJECT_B1C_WRONG_PREV", "REJECT_B2_WRONG_PREV",
                "REJECT_C_WRONG_PREV", "REJECT_MULTIPLE_PRES_BLOCKED", "REJECT_FOREIGN_PRE_BLOCKED",
                "REJECT_BLOCKING_BRK_FENCE_BLOCKED", "REJECT_BLOCKING_RECONCILE_FENCE_BLOCKED",
                "REJECT_APPROVAL_INVALID_INPUT", "REJECT_ALL_ZERO_WRITE"));
        m.put("P2M-08", join(common, "RESTORE_MULTI_SEAL_TWO_ROWS", "RESTORE_SURVIVING_INTERVALS_MATCH",
                "RESTORE_LOCAL_EXTERNAL_24COL", "RESTORE_MANIFEST_AND_SNAPSHOT_BINDINGS",
                "RESTORE_CLASSIFIER_NORMAL_START", "NEG_NON_MONOTONIC_SECOND_SEAL",
                "NEG_RESTORED_FROM_OUT_OF_RANGE", "NEG_PAST_SEAL_MANIFEST_SNAPSHOT_TAMPER",
                "NEG_WAL_HISTORY_ROLLBACK", "NEG_LIVE_22TABLE_DRIFT_STEP1B"));
        m.put("P2M-09", join(common, "STALE_PROOF_FIELDS_V0", "RESTORE_SEAL1_RECORDED",
                "STALE_PROOF_MISMATCH_RESTOREGEN1", "OFFLINE_CLASSIFIER_NORMAL_START",
                "OLD_PROOF_FILE_UNCHANGED_SHA"));
        m.put("P2M-10", join(common, "CONTROL_PROOF_FIELDS_V0_MATCH", "OFFLINE_CLASSIFIER_NORMAL_START"));
        return Map.copyOf(m);
    }

    private static List<String> join(List<String> base, String... extra) {
        List<String> out = new ArrayList<>(base);
        out.addAll(List.of(extra));
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------ model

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

    private record AuditRow(String placementId, long placementGen, String scriptBoundaryId,
                            String fireStatus, String reasonCode, String blockDefId) {}

    private record FenceRow(String fenceId, String resourceKey, String ownerKind, String ownerId,
                            String orderId, String fenceKind, String boundBoundaryId,
                            String fenceState, long stepGen) {}

    private record LayerEnt(String sha256, long size) {}

    private final Map<String, String> opts;
    private final String caseId;
    private final String caseNorm;
    private final Path workDir;
    private final Path sourceManifestPath;
    private final Path p1ProofArgPath;
    private final Path outReport;
    private final Path outEvidence;
    private final boolean outputEscaped;

    private final List<CheckRec> checks = new ArrayList<>();
    private final List<Map<String, Object>> negativeControls = new ArrayList<>();
    private final List<Map<String, Object>> skippedChecks = new ArrayList<>();

    private Map<String, Object> toolResult;
    private Map<String, Object> initJson;
    private Map<String, Object> runtimeObs;
    private Map<String, Object> toolsJson;
    private Map<String, Object> layer1BeforeJson;
    private Map<String, Object> layer1AfterJson;
    private Map<String, Object> sourceManifestJson;
    private Map<String, Object> p1ProofJson;
    private final List<String> parseFailures = new ArrayList<>();

    private boolean dbLoaded;
    private String dbError = "";
    private Path dbCopyPath;
    private final List<AuditRow> audits = new ArrayList<>();
    private final List<FenceRow> fences = new ArrayList<>();
    private final Map<String, String> dropStatusByPlacement = new LinkedHashMap<>();
    private final List<CanonicalStateDigest.AnchorCheckpoint> localCheckpoints = new ArrayList<>();
    private long unresolvedAuditCountForP1Def = -1L;

    private ExternalWalStore.VerificationReport walVerify;
    private final List<ExternalWalStore.WalEntry> walEntries = new ArrayList<>();
    private final List<Map<String, Object>> walRawEntries = new ArrayList<>();
    private final List<String> walRawLines = new ArrayList<>();
    private String walLoadError = "";
    private Path anchorDir;

    private StartupClassificationReport classifierReport;
    private String classifierError = "";

    private final Map<String, Object> runtimeSummary = new LinkedHashMap<>();
    private final Map<String, LayerEnt> sourceFileMap = new LinkedHashMap<>();
    private Map<String, Object> workBaseManifestJson;
    private final Map<String, String> workArtifactPins = new LinkedHashMap<>();

    private P2MaintVerifier(Map<String, String> opts, boolean escaped, Path outReport, Path outEvidence) {
        this.opts = opts;
        this.outputEscaped = escaped;
        this.outReport = outReport;
        this.outEvidence = outEvidence;
        this.caseId = Objects.requireNonNullElse(opts.get("--case"), "").strip();
        this.caseNorm = normalizeCase(this.caseId);
        this.workDir = Path.of(opts.get("--work-dir")).toAbsolutePath().normalize();
        this.sourceManifestPath = resolveInput(opts.get("--source-manifest"));
        this.p1ProofArgPath = resolveInput(opts.get("--p1-proof"));
        this.anchorDir = workDir.resolve("external-anchor");
    }

    private static String normalizeCase(String caseId) {
        if (caseId == null) {
            return "";
        }
        Matcher m = CASE_PREFIX.matcher(caseId.strip().toUpperCase(Locale.ROOT));
        return m.find() ? m.group(1) : "";
    }

    public static void main(String[] args) {
        int exit;
        try {
            exit = run733(args);
        } catch (UsageException ex) {
            System.err.println("P2MaintVerifier usage error: " + ex.getMessage());
            exit = 2;
        } catch (Throwable ex) {
            System.err.println("P2MaintVerifier fatal: " + ex.toString());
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
        List<String> required = List.of("--case", "--work-dir", "--run-id", "--run-execution-id",
                "--source-manifest", "--p1-proof", "--out-report", "--out-evidence");
        for (String req : required) {
            if (!opts.containsKey(req) || opts.get(req).isBlank()) {
                tryWriteUsageReport(args, req + " is required");
                throw new UsageException(req + " is required");
            }
        }
        Path workDir = Path.of(opts.get("--work-dir")).toAbsolutePath().normalize();
        boolean[] escaped = {false};
        Path outReport = resolveOut(workDir, opts.get("--out-report"), "p2-maint-verification-report.json", escaped);
        Path outEvidence = resolveOut(workDir, opts.get("--out-evidence"), "run-evidence.json", escaped);
        P2MaintVerifier verifier = new P2MaintVerifier(opts, escaped[0], outReport, outEvidence);
        return verifier.execute();
    }

    private static Map<String, String> parseArgs(String[] args) {
        Set<String> known = Set.of("--case", "--work-dir", "--run-id", "--run-execution-id",
                "--source-manifest", "--p1-proof", "--out-report", "--out-evidence");
        Map<String, String> opts = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--help") || arg.equals("-h")) {
                System.out.println("usage: P2MaintVerifier --case <CaseId> --work-dir <WorkDir>"
                        + " --run-id <RunId> --run-execution-id <runExecutionId>"
                        + " --source-manifest <B1 manifest path> --p1-proof <p1-preflight-proof.json path>"
                        + " --out-report <report path> --out-evidence <evidence path>");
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
            String workDirArg = null;
            String outArg = null;
            String caseArg = "";
            String runIdArg = "";
            String runExecArg = "";
            for (int i = 0; i + 1 < args.length; i++) {
                if (args[i].equals("--work-dir")) {
                    workDirArg = args[i + 1];
                } else if (args[i].equals("--out-report")) {
                    outArg = args[i + 1];
                } else if (args[i].equals("--case")) {
                    caseArg = args[i + 1];
                } else if (args[i].equals("--run-id")) {
                    runIdArg = args[i + 1];
                } else if (args[i].equals("--run-execution-id")) {
                    runExecArg = args[i + 1];
                }
            }
            if (workDirArg == null || workDirArg.isBlank()) {
                return;
            }
            Path workDir = Path.of(workDirArg).toAbsolutePath().normalize();
            boolean[] escaped = {false};
            Path out = resolveOut(workDir, outArg, "p2-maint-verification-report.json", escaped);
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("id", "usage");
            check.put("passed", false);
            check.put("detail", sanitizeStatic(message));
            check.put("observed", new LinkedHashMap<>());
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", REPORT_SCHEMA);
            report.put("caseId", caseArg);
            report.put("runId", runIdArg);
            report.put("runExecutionId", runExecArg);
            report.put("configProfileId", EXPECTED_CONFIG_PROFILE_ID);
            report.put("sealedRestoreSetId", EXPECTED_SEALED_RESTORE_SET_ID);
            report.put("toolResultOk", false);
            report.put("toolRequiredIdsPresent", false);
            report.put("checks", List.of(check));
            report.put("checksPassed", 0L);
            report.put("failedCount", 1L);
            report.put("allPassed", false);
            report.put("verdict", "FAIL");
            report.put("negativeControls", List.of());
            report.put("skippedChecks", List.of());
            report.put("skippedCheckCount", 0L);
            report.put("requiredCheckIds", List.of());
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
        Path underWork = workDir.resolve(candidate).normalize();
        if (Files.exists(underWork, LinkOption.NOFOLLOW_LINKS)) {
            return underWork;
        }
        Path underCwd = candidate.toAbsolutePath().normalize();
        return Files.exists(underCwd, LinkOption.NOFOLLOW_LINKS) ? underCwd : underWork;
    }

    private static Path resolveOut(Path workDir, String value, String defaultName, boolean[] escaped) {
        Path candidate = value == null ? workDir.resolve(defaultName) : Path.of(value);
        if (!candidate.isAbsolute()) {
            candidate = workDir.resolve(candidate);
        }
        candidate = candidate.toAbsolutePath().normalize();
        if (!isInsideCi(workDir, candidate) || samePathCi(workDir, candidate)) {
            escaped[0] = true;
            String name = candidate.getFileName() == null ? defaultName : candidate.getFileName().toString();
            return workDir.resolve(name).normalize();
        }
        return candidate;
    }

    private boolean isPaperCase() {
        return "P2M-09".equals(caseNorm) || "P2M-10".equals(caseNorm);
    }

    // ------------------------------------------------------------------ driver

    private int execute() {
        loadInputs();

        Map<String, Object> outMeasured = new LinkedHashMap<>();
        boolean outSymlink = Files.isSymbolicLink(outReport) || Files.isSymbolicLink(outEvidence);
        outMeasured.put("outputEscapedWorkDir", outputEscaped);
        outMeasured.put("outputIsSymlink", outSymlink);
        addCheck("OUTPUTS_INSIDE_WORKDIR", !outputEscaped && !outSymlink,
                !outputEscaped && !outSymlink
                        ? "report/evidence outputs resolve inside the work dir and are not symlinks"
                        : "an output path escaped the work dir or is a symlink (remapped inside)",
                outMeasured);

        runSection("inputs", this::checkInputsPresent);
        runSection("source-manifest", this::checkSourceManifestSha);
        runSection("base-manifest", this::checkBaseManifest);
        runSection("p1-proof", this::checkP1Proofs);
        runSection("run-init", this::checkRunInitManifest);
        runSection("run-id-unique", this::checkRunIdCaseUnique);
        runSection("tool-result", this::checkToolResult);
        runSection("layer1", this::checkLayer1);
        runSection("tools-inventory", this::checkToolsInventory);
        runSection("runtime-observations", this::checkRuntimeObservations);
        runSection("unified-pack-config", this::checkUnifiedPackConfig);
        runSection("rendered-configs", this::checkRenderedConfigs);
        runSection("db-load", this::loadDbCopy);
        runSection("local-maxlive-canonical", this::checkLocalMaxliveCanonicalMatch);
        runSection("wal-verify", this::checkExternalWal);
        runSection("seq1-sealed", this::checkSeq1Sealed);
        runSection("classifier", this::runClassifierMain);
        runSection("case-specific", this::checkCaseSpecific);
        runSection("paper-logs", this::checkPaperLogs);
        runSection("server-properties", this::checkServerProperties);
        runSection("negative-controls", this::runNegativeControlsSection);
        runSection("source-final", this::checkSourceUnchangedFinal);
        runSection("hygiene", this::checkHygiene);

        boolean allPassed = !checks.isEmpty() && checks.stream().allMatch(c -> c.passed);
        Map<String, Object> report = reportObject(allPassed);
        String reportText = MiniJson.write(report);
        Map<String, Object> evidence = evidenceObject(allPassed);
        String evidenceText = MiniJson.write(evidence);
        // Pre-write scan of the serialized outputs themselves: no secret-shaped
        // substrings and no BOM may reach disk. The scan result is itself a
        // check, so the outputs are rebuilt once to include it, then re-scanned;
        // a rescan hit forces FAIL even if every executed check passed.
        long scanHits = secretShapeHitCount(reportText) + secretShapeHitCount(evidenceText);
        boolean bomHit = hasBomText(reportText) || hasBomText(evidenceText);
        addCheck("OUTPUT_JSON_SECRET_SCAN", scanHits == 0 && !bomHit,
                scanHits == 0 && !bomHit
                        ? "serialized report/evidence JSON scanned before writing: no secret-shaped substrings and no UTF-8 BOM"
                        : "serialized report/evidence JSON contains a secret-shaped substring or a BOM before writing (values never emitted)",
                obsOf("secretShapeHitCount", scanHits,
                        "bomPresent", bomHit,
                        "scannedReportAndEvidence", true));
        allPassed = !checks.isEmpty() && checks.stream().allMatch(c -> c.passed)
                && scanHits == 0 && !bomHit;
        report = reportObject(allPassed);
        reportText = MiniJson.write(report);
        evidence = evidenceObject(allPassed);
        evidenceText = MiniJson.write(evidence);
        long rescanHits = secretShapeHitCount(reportText) + secretShapeHitCount(evidenceText);
        boolean rescanBom = hasBomText(reportText) || hasBomText(evidenceText);
        boolean outputScanOk = rescanHits == 0 && !rescanBom;
        if (!outputScanOk) {
            allPassed = false;
            report = reportObject(false);
            reportText = MiniJson.write(report);
            evidence = evidenceObject(false);
            evidenceText = MiniJson.write(evidence);
        }

        boolean writeOk = true;
        try {
            writeTextAtomic(outReport, reportText);
        } catch (IOException ex) {
            writeOk = false;
            System.err.println("P2MaintVerifier report write failed: " + sanitizeStatic(ex.getMessage()));
        }
        try {
            writeTextAtomic(outEvidence, evidenceText);
        } catch (IOException ex) {
            writeOk = false;
            System.err.println("P2MaintVerifier evidence write failed: " + sanitizeStatic(ex.getMessage()));
        }
        long failed = failedCount();
        if (allPassed && outputScanOk && failed == 0 && writeOk) {
            System.out.println("P2M_VERIFIER_VERDICT PASS");
            return 0;
        }
        for (CheckRec c : checks) {
            if (!c.passed) {
                System.out.println("FAIL " + c.id + " :: " + c.detail);
            }
        }
        System.out.println("P2M_VERIFIER_VERDICT FAIL");
        return 1;
    }

    private long failedCount() {
        return checks.stream().filter(c -> !c.passed).count();
    }

    @FunctionalInterface
    private interface Section {
        void run() throws Exception;
    }

    private void runSection(String label, Section section) {
        try {
            section.run();
        } catch (Throwable ex) {
            addCheck(label.toUpperCase(Locale.ROOT).replace('-', '_') + "_SECTION_ERROR", false,
                    sanitize(label + " section aborted: " + ex.getMessage()), Map.of());
        }
    }

    private void addCheck(String id, boolean passed, String detail, Map<String, Object> observed) {
        checks.add(new CheckRec(id, passed, sanitize(detail),
                observed == null ? new LinkedHashMap<>() : observed));
    }

    private void addNegative(String id, boolean passed, String detail, Map<String, Object> observed) {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("id", id);
        rec.put("passed", passed);
        rec.put("detail", sanitize(detail));
        rec.put("observed", observed == null ? new LinkedHashMap<>() : observed);
        negativeControls.add(rec);
    }

    private void registerSkipped(String id) {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("id", id);
        rec.put("reason", "paper-only-not-applicable");
        skippedChecks.add(rec);
    }

    private static long secretShapeHitCount(String text) {
        if (text == null) {
            return 0;
        }
        long hits = 0;
        for (Pattern shape : SECRET_SHAPES) {
            if (shape.matcher(text).find()) {
                hits++;
            }
        }
        return hits;
    }

    private static boolean hasBomText(String text) {
        return text != null && !text.isEmpty() && text.charAt(0) == '\uFEFF';
    }

    // ------------------------------------------------------------------ loading

    private Path workFile(String name) {
        return workDir.resolve(name);
    }

    private void loadInputs() {
        toolResult = readJsonObjectOrNull(workFile("p2-maint-result.json"), "tool-result");
        initJson = readJsonObjectOrNull(workFile("run-init-manifest.json"), "run-init-manifest");
        runtimeObs = readJsonObjectOrNull(workFile("runtime-observations.json"), "runtime-observations");
        toolsJson = readJsonObjectOrNull(workFile("p2-maint-tools.json"), "p2-maint-tools");
        layer1BeforeJson = readJsonObjectOrNull(workFile("layer1-before.json"), "layer1-before");
        layer1AfterJson = readJsonObjectOrNull(workFile("layer1-after.json"), "layer1-after");
        sourceManifestJson = readJsonObjectOrNull(sourceManifestPath, "source-manifest");
        p1ProofJson = readJsonObjectOrNull(p1ProofArgPath, "p1-proof-arg");
    }

    private Map<String, Object> readJsonObjectOrNull(Path path, String label) {
        String text = readTextOrNull(path);
        if (text == null) {
            parseFailures.add(label + ":unreadable-or-missing");
            return null;
        }
        try {
            return MiniJson.parseObject(text);
        } catch (RuntimeException ex) {
            parseFailures.add(label + ":" + sanitizeStatic(ex.getMessage()));
            return null;
        }
    }

    private String readTextOrNull(Path path) {
        if (path == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(path)) {
            return null;
        }
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private Path dbPath() {
        return workDir.resolve("blocks-db/blocks.db");
    }

    // ------------------------------------------------------------------ checks

    private void checkInputsPresent() {
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Path> required = new LinkedHashMap<>();
        required.put("toolResult", workFile("p2-maint-result.json"));
        required.put("runInitManifest", workFile("run-init-manifest.json"));
        required.put("layer1Before", workFile("layer1-before.json"));
        required.put("layer1After", workFile("layer1-after.json"));
        required.put("toolsInventory", workFile("p2-maint-tools.json"));
        required.put("runtimeObservations", workFile("runtime-observations.json"));
        required.put("blocksDb", dbPath());
        required.put("externalAnchorDir", anchorDir);
        required.put("workdirP1Proof", workFile("p1-preflight-proof.json"));
        required.put("sourceManifestArg", sourceManifestPath);
        required.put("p1ProofArg", p1ProofArgPath);
        long problems = 0;
        for (Map.Entry<String, Path> e : required.entrySet()) {
            Path p = e.getValue();
            boolean okPath = p != null && Files.exists(p, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(p);
            m.put(e.getKey() + "Present", okPath);
            if (!okPath) {
                problems++;
            }
        }
        boolean caseKnown = REQUIRED_TOOL_IDS.containsKey(caseNorm);
        m.put("caseId", caseId);
        m.put("caseNorm", caseNorm);
        m.put("caseKnown", caseKnown);
        m.put("jsonParseFailures", sanitize(String.join(";", parseFailures)));
        boolean ok = problems == 0 && caseKnown && parseFailures.isEmpty();
        addCheck("INPUTS_PRESENT_AND_CASE_KNOWN", ok,
                ok ? "all runner/tool inputs exist as non-symlink files and strict-parse; case id is one of P2M-01..10"
                        : "an input is missing/symlink/unparseable, or the case id is unknown",
                m);
    }

    private Path sourceDir() {
        Path parent = sourceManifestPath == null ? null : sourceManifestPath.toAbsolutePath().normalize().getParent();
        return parent == null ? workDir : parent;
    }

    private void checkSourceManifestSha() {
        String sha = shaOrEmpty(sourceManifestPath);
        String schema = sourceManifestJson == null ? null : stringField(sourceManifestJson, "schema");
        String profile = sourceManifestJson == null ? null : stringField(sourceManifestJson, "profile");
        String cfg = sourceManifestJson == null ? null : stringField(sourceManifestJson, "configProfileId");
        String sealed = sourceManifestJson == null ? null : stringField(sourceManifestJson, "sealedRestoreSetId");
        boolean shaOk = EXPECTED_SOURCE_MANIFEST_SHA256.equals(sha);
        boolean fieldsOk = sourceManifestJson != null
                && "b233b-seeded-baseline-b1-manifest/v1".equals(schema)
                && "BASELINE-EXISTING-ANCHOR".equals(profile)
                && EXPECTED_CONFIG_PROFILE_ID.equals(cfg)
                && EXPECTED_SEALED_RESTORE_SET_ID.equals(sealed);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sourceManifestSha256", sha);
        m.put("expectedSourceManifestSha256", EXPECTED_SOURCE_MANIFEST_SHA256);
        m.put("schema", schema == null ? "" : schema);
        m.put("profile", profile == null ? "" : profile);
        m.put("configProfileId", cfg == null ? "" : cfg);
        m.put("sealedRestoreSetId", sealed == null ? "" : sealed);
        // Strict: every files[] entry in the source baseline dir + key hashes.
        long fileCount = -1;
        long verified = 0;
        long problems = 0;
        List<String> problemNotes = new ArrayList<>();
        sourceFileMap.clear();
        if (sourceManifestJson != null) {
            List<Object> files = listField(sourceManifestJson, "files");
            fileCount = files == null ? -1 : files.size();
            if (files != null) {
                for (Object item : files) {
                    Map<String, Object> e = asObject(item);
                    String rel = e == null ? null : stringField(e, "path");
                    Long size = e == null ? null : longField(e, "size");
                    String fsha = e == null ? null : stringField(e, "sha256");
                    if (rel == null || size == null || fsha == null || !HEX64.matcher(fsha).matches()) {
                        problems++;
                        problemNotes.add("malformed-entry");
                        continue;
                    }
                    String norm = normalizeRel(rel);
                    sourceFileMap.put(norm, new LayerEnt(fsha, size));
                    Path resolved = sourceDir().resolve(norm.replace('/', '\\')).toAbsolutePath().normalize();
                    if (!isInsideCi(sourceDir(), resolved)
                            || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                            || Files.isSymbolicLink(resolved)) {
                        problems++;
                        problemNotes.add(norm + ":missing-or-symlink");
                        continue;
                    }
                    try {
                        if (Files.size(resolved) != size.longValue()
                                || !sha256Hex(resolved).equals(fsha)) {
                            problems++;
                            problemNotes.add(norm + ":size-or-sha");
                            continue;
                        }
                    } catch (IOException ex) {
                        problems++;
                        problemNotes.add(norm + ":unreadable");
                        continue;
                    }
                    verified++;
                }
            }
            Map<String, String> keyFiles = new LinkedHashMap<>();
            keyFiles.put("blocksDbSha256", "blocks-db/blocks.db");
            keyFiles.put("blocksInspectionCopySha256", "inspection/blocks-inspection-copy.db");
            keyFiles.put("coreDbSha256", "plugins/FuguCore/fugu-core.db");
            keyFiles.put("coreInspectionCopySha256", "inspection/fugu-core-inspection.db");
            keyFiles.put("anchorWalSha256", "external-anchor/external-anchor.wal.jsonl");
            keyFiles.put("anchorMirrorSha256", "external-anchor/external-anchor.json");
            for (Map.Entry<String, String> kf : keyFiles.entrySet()) {
                String recorded = stringField(sourceManifestJson, kf.getKey());
                if (recorded == null || !HEX64.matcher(recorded).matches()) {
                    problems++;
                    problemNotes.add(kf.getKey() + ":missing-or-malformed");
                    continue;
                }
                Path f = sourceDir().resolve(kf.getValue().replace('/', '\\'));
                if (!shaOrEmpty(f).equals(recorded)) {
                    problems++;
                    problemNotes.add(kf.getKey() + ":mismatch");
                }
            }
            List<Object> snaps = listField(sourceManifestJson, "inventorySnapshots");
            if (snaps != null) {
                for (Object item : snaps) {
                    Map<String, Object> e = asObject(item);
                    String rel = e == null ? null : stringField(e, "path");
                    String ssha = e == null ? null : stringField(e, "sha256");
                    if (rel == null || ssha == null
                            || !shaOrEmpty(sourceDir().resolve(normalizeRel(rel).replace('/', '\\')))
                                    .equals(ssha)) {
                        problems++;
                        problemNotes.add("inventorySnapshot:mismatch");
                    }
                }
            }
        }
        boolean filesOk = fileCount > 0 && verified == fileCount && problems == 0;
        m.put("sourceFileCount", fileCount);
        m.put("sourceFilesVerified", verified);
        m.put("sourceProblemCount", problems);
        m.put("sourceProblems", problemNotes.stream().limit(20).toList());
        addCheck("SOURCE_MANIFEST_SHA", shaOk && fieldsOk && filesOk,
                shaOk && fieldsOk && filesOk
                        ? "passed --source-manifest hashes to 119b53bf..., strict-parses as the sealed B1 manifest (schema/profile/configProfileId/sealedRestoreSetId pinned), and every files[] entry plus the key-hash fields (blocks/core DBs, inspection copies, anchor WAL/mirror, snapshots) verify in the source baseline dir"
                        : "source manifest SHA/schema/profile/config/sealed mismatch, or a source-baseline file or key hash fails verification (see observed)",
                m);
    }

    private void checkSourceUnchangedFinal() {
        long verified = 0;
        long problems = 0;
        List<String> notes = new ArrayList<>();
        String manifestShaNow = shaOrEmpty(sourceManifestPath);
        boolean manifestSame = EXPECTED_SOURCE_MANIFEST_SHA256.equals(manifestShaNow);
        if (!manifestSame) {
            problems++;
        }
        for (Map.Entry<String, LayerEnt> e : sourceFileMap.entrySet()) {
            Path resolved = sourceDir().resolve(e.getKey().replace('/', '\\')).toAbsolutePath().normalize();
            boolean okFile = Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(resolved);
            if (okFile) {
                try {
                    okFile = Files.size(resolved) == e.getValue().size()
                            && sha256Hex(resolved).equals(e.getValue().sha256());
                } catch (IOException ex) {
                    okFile = false;
                }
            }
            if (okFile) {
                verified++;
            } else {
                problems++;
                if (notes.size() < 10) {
                    notes.add(e.getKey());
                }
            }
        }
        boolean ok = problems == 0 && !sourceFileMap.isEmpty()
                && verified == sourceFileMap.size();
        addCheck("SOURCE_FILES_UNCHANGED_FINAL", ok,
                ok ? "the sealed source manifest and every files[] entry in the source baseline dir are byte-identical after the run (source image untouched)"
                        : "a source-baseline file changed during the run (or the source file list could not be established)",
                obsOf("manifestShaUnchanged", manifestSame,
                        "reverifiedCount", verified,
                        "sourceFileCount", (long) sourceFileMap.size(),
                        "problemCount", problems,
                        "problems", notes));
    }

    private void checkBaseManifest() {
        Path bmPath = workFile("base-manifest.json");
        workBaseManifestJson = readJsonObjectOrNull(bmPath, "workdir-base-manifest");
        Map<String, Object> m = new LinkedHashMap<>();
        Set<String> expectedNames = Set.of("paper", "fuguCore", "fuguBlocks", "vaultUnlocked",
                "blockgenWorker", "mediaGateway", "mockAi", "preflightProbe", "coreConfigTemplate",
                "fuguBlocksConfigTemplate", "serverPropertiesTemplate", "paperGlobalConfigTemplate",
                "vaultConfigTemplate", "bStatsConfigTemplate", "fastStatsConfigTemplate",
                "paperRuntimeManifest");
        workArtifactPins.clear();
        Map<String, String> entryPaths = new LinkedHashMap<>();
        boolean schemaOk = false;
        boolean namesOk = false;
        boolean cfgOk = false;
        boolean sourceBmOk = false;
        boolean sourcePinsOk = false;
        long problems = 0;
        List<String> notes = new ArrayList<>();
        if (workBaseManifestJson != null) {
            schemaOk = "b233b-layer1-base-manifest/v1"
                    .equals(stringField(workBaseManifestJson, "schema"));
            List<Object> artifacts = listField(workBaseManifestJson, "artifacts");
            if (artifacts != null) {
                for (Object item : artifacts) {
                    Map<String, Object> e = asObject(item);
                    String name = e == null ? null : stringField(e, "name");
                    String sha = e == null ? null : stringField(e, "sha256");
                    String path = e == null ? null : stringField(e, "path");
                    if (name == null || sha == null || !HEX64.matcher(sha).matches()) {
                        problems++;
                        notes.add("malformed-artifact-entry");
                        continue;
                    }
                    if (workArtifactPins.put(name, sha) != null) {
                        problems++;
                        notes.add("duplicate:" + name);
                    }
                    if (path != null) {
                        entryPaths.put(name, path);
                    }
                }
            }
            namesOk = workArtifactPins.keySet().equals(expectedNames);
            String recomputed = recomputeConfigProfileId(workArtifactPins);
            String manifestCfg = stringField(workBaseManifestJson, "configProfileId");
            String sourceCfg = sourceManifestJson == null ? null
                    : stringField(sourceManifestJson, "configProfileId");
            cfgOk = EXPECTED_CONFIG_PROFILE_ID.equals(recomputed)
                    && EXPECTED_CONFIG_PROFILE_ID.equals(manifestCfg)
                    && EXPECTED_CONFIG_PROFILE_ID.equals(sourceCfg);
            m.put("recomputedConfigProfileId", recomputed);
            m.put("manifestConfigProfileId", manifestCfg == null ? "" : manifestCfg);
            // Source base-manifest pins are mandatory: missing/unparseable source
            // base-manifest.json fails outright (never skipped), and all 16
            // source pins must equal the WorkDir fresh pins exactly.
            Map<String, Object> srcBm = readJsonObjectOrNull(
                    sourceDir().resolve("base-manifest.json"), "source-base-manifest");
            Map<String, String> sourcePins = new LinkedHashMap<>();
            if (srcBm == null) {
                problems++;
                notes.add("source-base-manifest-missing-or-unparseable");
            } else {
                sourceBmOk = BASE_MANIFEST_SCHEMA.equals(stringField(srcBm, "schema"));
                if (!sourceBmOk) {
                    problems++;
                    notes.add("source-base-manifest-schema-mismatch");
                }
                List<Object> srcArts = listField(srcBm, "artifacts");
                if (srcArts == null) {
                    problems++;
                    notes.add("source-base-manifest-artifacts-missing");
                } else {
                    for (Object item : srcArts) {
                        Map<String, Object> e = asObject(item);
                        String name = e == null ? null : stringField(e, "name");
                        String sha = e == null ? null : stringField(e, "sha256");
                        if (name == null || sha == null || !HEX64.matcher(sha).matches()) {
                            problems++;
                            notes.add("source-malformed-artifact-entry");
                            continue;
                        }
                        if (sourcePins.put(name, sha) != null) {
                            problems++;
                            notes.add("source-duplicate-artifact:" + name);
                        }
                    }
                }
                sourcePinsOk = sourceBmOk
                        && sourcePins.keySet().equals(expectedNames)
                        && sourcePins.equals(workArtifactPins);
                if (!sourcePinsOk && sourceBmOk) {
                    notes.add("source-pins-differ-from-workdir-pins");
                    for (String name : expectedNames) {
                        if (!Objects.equals(sourcePins.get(name), workArtifactPins.get(name))) {
                            notes.add("source-pin-mismatch:" + name);
                        }
                    }
                }
                m.put("sourceBaseManifestPresent", true);
            }
            m.put("sourceBaseManifestOk", sourceBmOk);
            m.put("sourcePinsExact16MatchWorkdir", sourcePinsOk);
            m.put("sourceArtifactCount", (long) sourcePins.size());
            // Resolve each of the 16 artifacts strictly inside the WorkDir
            // (entry paths pointing outside are rejected, never followed) and
            // hash-check every one against its pin.
            for (String name : expectedNames) {
                String pin = workArtifactPins.get(name);
                if (pin == null) {
                    problems++;
                    notes.add(name + ":pin-missing");
                    continue;
                }
                Path resolved = resolveArtifactPath(name, entryPaths.get(name), notes);
                if (resolved == null) {
                    problems++;
                    notes.add(name + ":unresolved");
                    continue;
                }
                if (!shaOrEmpty(resolved).equals(pin)) {
                    problems++;
                    notes.add(name + ":sha-mismatch");
                }
            }
            // Paper cases additionally pin the root paper.jar actually loaded;
            // the three plugins/*.jar files Paper loads must hash to their pins.
            if (isPaperCase()) {
                boolean rootPaperOk = shaOrEmpty(workDir.resolve("paper.jar"))
                        .equals(workArtifactPins.get("paper"));
                m.put("rootPaperJarPinOk", rootPaperOk);
                if (!rootPaperOk) {
                    problems++;
                    notes.add("root-paper.jar-pin-mismatch");
                }
            }
            boolean pluginPinsOk = true;
            for (String[] pj : List.of(
                    new String[] {"fuguCore", "plugins/FuguCore-0.1.0-S3.jar"},
                    new String[] {"fuguBlocks", "plugins/FuguBlocks-0.1.0-BLOCKS.jar"},
                    new String[] {"vaultUnlocked", "plugins/VaultUnlocked-2.20.2.jar"})) {
                boolean oneOk = shaOrEmpty(workDir.resolve(pj[1].replace('/', '\\')))
                        .equals(workArtifactPins.get(pj[0]));
                m.put("pluginJarPinOk:" + pj[1], oneOk);
                if (!oneOk) {
                    pluginPinsOk = false;
                    problems++;
                    notes.add("plugin-jar-pin-mismatch:" + pj[1]);
                }
            }
            m.put("pluginJarsPinOk", pluginPinsOk);
        }
        // Plugins jar restriction (independent of manifest parse above).
        Set<String> allowedJars = Set.of("VaultUnlocked-2.20.2.jar",
                "FuguCore-0.1.0-S3.jar", "FuguBlocks-0.1.0-BLOCKS.jar");
        Set<String> pluginJars = new TreeSet<>();
        Path pluginsDir = workDir.resolve("plugins");
        if (Files.isDirectory(pluginsDir, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> stream = Files.list(pluginsDir)) {
                for (Path p : stream.toList()) {
                    String fn = p.getFileName().toString();
                    if (fn.toLowerCase(Locale.ROOT).endsWith(".jar")
                            && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        pluginJars.add(fn);
                    }
                }
            } catch (IOException ignored) {
                // recorded below as empty set
            }
        }
        boolean jarsOk = pluginJars.equals(allowedJars);
        boolean ok = workBaseManifestJson != null && schemaOk && namesOk && cfgOk
                && sourceBmOk && sourcePinsOk && problems == 0 && jarsOk;
        m.put("schemaOk", schemaOk);
        m.put("artifactCount", (long) workArtifactPins.size());
        m.put("namesExact16", namesOk);
        m.put("configProfileOk", cfgOk);
        m.put("problemCount", problems);
        m.put("problems", notes.stream().limit(20).toList());
        m.put("pluginsJars", pluginJars.stream().toList());
        m.put("pluginsJarsOk", jarsOk);
        addCheck("BASE_MANIFEST_CONFIG_PROFILE", ok,
                ok ? "WorkDir base-manifest.json (b233b-layer1-base-manifest/v1) pins exactly the 16 expected artifacts; ordinal name:sha256 recomputes to configProfileId 2117a089... matching manifest and source manifest; every resolved WorkDir artifact hashes to its pin (source pins agree); plugins/ contains only the three allowed jars"
                        : "WorkDir base-manifest missing/wrong schema, artifact name set or recomputed configProfileId mismatch, an artifact file is unresolved or sha-mismatched, or plugins/ contains unexpected jars",
                m);
    }

    private static List<String> knownArtifactPaths(String name) {
        return switch (name) {
            case "paper" -> List.of("artifacts/paper.jar", "paper.jar");
            case "fuguCore" -> List.of("artifacts/FuguCore-0.1.0-S3.jar",
                    "plugins/FuguCore-0.1.0-S3.jar");
            case "fuguBlocks" -> List.of("artifacts/FuguBlocks-0.1.0-BLOCKS.jar",
                    "plugins/FuguBlocks-0.1.0-BLOCKS.jar");
            case "vaultUnlocked" -> List.of("artifacts/VaultUnlocked-2.20.2.jar",
                    "plugins/VaultUnlocked-2.20.2.jar");
            case "blockgenWorker" -> List.of("artifacts/FuguBlockGenWorker-0.1.0-S9.jar");
            case "mediaGateway" -> List.of("artifacts/FuguMediaGateway-0.1.0-S9.jar");
            case "mockAi" -> List.of("artifacts/FuguBlocks-test-harness.jar");
            case "preflightProbe" -> List.of("artifacts/FuguBlocks-preflight-probe.jar");
            case "coreConfigTemplate" -> List.of("templates/FuguCore-config.yml");
            case "fuguBlocksConfigTemplate" -> List.of("templates/FuguBlocks-config.yml");
            case "serverPropertiesTemplate" -> List.of("templates/server.properties");
            case "paperGlobalConfigTemplate" -> List.of("templates/paper-global.yml");
            case "vaultConfigTemplate" -> List.of("templates/Vault-config.yml");
            case "bStatsConfigTemplate" -> List.of("templates/bStats-config.yml");
            case "fastStatsConfigTemplate" -> List.of("templates/faststats-config.properties");
            case "paperRuntimeManifest" -> List.of("artifacts/paper-runtime-manifest.json");
            default -> List.of();
        };
    }

    /**
     * Resolves one base-manifest artifact strictly inside the WorkDir. An
     * absolute entry path inside the source baseline is remapped to the same
     * relative location under the WorkDir; any other outside path (including
     * a path pointing at the source image itself) is rejected and recorded,
     * never followed. Known artifacts/templates locations are then tried.
     */
    private Path resolveArtifactPath(String name, String entryPath, List<String> notes) {
        List<Path> candidates = new ArrayList<>();
        if (entryPath != null && !entryPath.isBlank()) {
            Path ep = Path.of(entryPath);
            if (ep.isAbsolute()) {
                Path abs = ep.toAbsolutePath().normalize();
                if (isInsideCi(workDir, abs)) {
                    candidates.add(abs);
                } else if (isInsideCi(sourceDir(), abs)) {
                    candidates.add(workDir.resolve(sourceDir().relativize(abs)).normalize());
                } else {
                    notes.add(name + ":outside-workdir-path-rejected");
                }
            } else {
                Path rel = workDir.resolve(ep).normalize();
                if (isInsideCi(workDir, rel)) {
                    candidates.add(rel);
                } else {
                    notes.add(name + ":outside-workdir-path-rejected");
                }
            }
        }
        for (String rel : knownArtifactPaths(name)) {
            candidates.add(workDir.resolve(rel.replace('/', '\\')).normalize());
        }
        Set<String> seen = new HashSet<>();
        for (Path c : candidates) {
            if (!seen.add(c.toString().toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (!isInsideCi(workDir, c)) {
                continue;
            }
            if (Files.isRegularFile(c, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(c)) {
                return c;
            }
        }
        return null;
    }

    private static String recomputeConfigProfileId(Map<String, String> byName) {
        String canonical = new TreeMap<>(byName).entrySet().stream()
                .map(e -> e.getKey() + ":" + e.getValue())
                .reduce((a, b) -> a + "\n" + b).orElse("");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private void checkP1Proofs() {
        String argSha = shaOrEmpty(p1ProofArgPath);
        Path workProof = workFile("p1-preflight-proof.json");
        String workSha = shaOrEmpty(workProof);
        Map<String, Object> workJson = readJsonObjectOrNull(workProof, "p1-proof-workdir");
        Long issuedGen = workJson == null ? null : longField(workJson, "issuedRestoreGen");
        Long minValid = workJson == null ? null : longField(workJson, "minValidRestoreAnchorSeq");
        String issuedSet = workJson == null ? null : stringField(workJson, "issuedRestoreSetId");
        String proofCfg = workJson == null ? null : stringField(workJson, "configProfileId");
        String proofSchema = workJson == null ? null : stringField(workJson, "schema");
        String proofProfile = workJson == null ? null : stringField(workJson, "profile");
        String proofResult = workJson == null ? null : stringField(workJson, "result");
        Boolean proofPassed = workJson == null ? null : boolField(workJson, "passed");
        Boolean proofAllPassed = workJson == null ? null : boolField(workJson, "allPassed");
        boolean fieldsOk = workJson != null
                && "b233b-p1-preflight-proof/v1".equals(proofSchema)
                && "P1-PREFLIGHT".equals(proofProfile)
                && EXPECTED_CONFIG_PROFILE_ID.equals(proofCfg)
                && "PASS".equals(proofResult)
                && Boolean.TRUE.equals(proofPassed)
                && Boolean.TRUE.equals(proofAllPassed)
                && Objects.equals(issuedGen, 0L)
                && Objects.equals(minValid, 0L);
        boolean ok = EXPECTED_P1_PROOF_SHA256.equals(argSha)
                && EXPECTED_P1_PROOF_SHA256.equals(workSha)
                && fieldsOk;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("p1ProofArgSha256", argSha);
        m.put("workdirP1ProofSha256", workSha);
        m.put("expectedP1ProofSha256", EXPECTED_P1_PROOF_SHA256);
        m.put("issuedRestoreGen", issuedGen == null ? "missing" : issuedGen);
        m.put("minValidRestoreAnchorSeq", minValid == null ? "missing" : minValid);
        m.put("issuedRestoreSetId", issuedSet == null ? "" : issuedSet);
        m.put("configProfileId", proofCfg == null ? "" : proofCfg);
        m.put("schema", proofSchema == null ? "" : proofSchema);
        m.put("profile", proofProfile == null ? "" : proofProfile);
        m.put("result", proofResult == null ? "" : proofResult);
        m.put("passed", proofPassed == null ? "missing" : proofPassed);
        m.put("allPassed", proofAllPassed == null ? "missing" : proofAllPassed);
        m.put("strictFieldsOk", fieldsOk);
        addCheck("P1_PROOF_SHA_UNCHANGED", ok,
                ok ? "both the passed --p1-proof and workdir p1-preflight-proof.json hash to 46b086fa... (proof file byte-unchanged even in P2M-09/10)"
                        : "the passed or workdir P1 proof SHA-256 differs from 46b086fa...",
                m);
    }

    private void checkRunInitManifest() {
        String runId = opts.get("--run-id");
        String runExec = opts.get("--run-execution-id");
        String profile = initJson == null ? null : stringField(initJson, "profile");
        String initCase = initJson == null ? null : stringField(initJson, "caseId");
        String initRun = initJson == null ? null : stringField(initJson, "runId");
        String initRunExec = initJson == null ? null : stringField(initJson, "runExecutionId");
        String initMode = initJson == null ? null : stringField(initJson, "initMode");
        String sealed = initJson == null ? null : stringField(initJson, "sealedRestoreSetId");
        String cfg = initJson == null ? null : stringField(initJson, "configProfileId");
        String srcSha = initJson == null ? null : stringField(initJson, "sourceManifestSha256");
        boolean formOk = runExec != null && runId != null && runExec.equals("runexec-" + runId);
        boolean notP2 = runExec != null && !runExec.startsWith("runexec-run-20261218-p2-");
        boolean caseOk = initCase != null && (initCase.equals(caseId)
                || normalizeCase(initCase).equals(caseNorm));
        boolean ok = initJson != null && "P2-MAINT".equals(profile) && caseOk
                && runId.equals(initRun) && runExec.equals(initRunExec) && formOk && notP2
                && "EXISTING_HISTORY".equals(initMode)
                && EXPECTED_SEALED_RESTORE_SET_ID.equals(sealed)
                && EXPECTED_CONFIG_PROFILE_ID.equals(cfg)
                && EXPECTED_SOURCE_MANIFEST_SHA256.equals(srcSha);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("profile", profile == null ? "" : profile);
        m.put("caseId", initCase == null ? "" : initCase);
        m.put("runId", initRun == null ? "" : initRun);
        m.put("runExecutionId", initRunExec == null ? "" : initRunExec);
        m.put("expectedRunExecutionId", "runexec-" + runId);
        m.put("initMode", initMode == null ? "" : initMode);
        m.put("sealedRestoreSetId", sealed == null ? "" : sealed);
        m.put("configProfileId", cfg == null ? "" : cfg);
        m.put("sourceManifestSha256", srcSha == null ? "" : srcSha);
        addCheck("RUN_INIT_MANIFEST", ok,
                ok ? "profile P2-MAINT, case/run match CLI, runExecutionId=runexec-<RunId> (not a P2 id), EXISTING_HISTORY, sealed/config/source SHA pinned"
                        : "run-init manifest profile/case/run/runExecutionId/initMode/sealed/config/sourceSHA mismatch",
                m);
    }

    private void checkRunIdCaseUnique() {
        Map<String, Object> m = new LinkedHashMap<>();
        Path parent = workDir.getParent();
        String ownName = workDir.getFileName() == null ? "" : workDir.getFileName().toString();
        List<String> entryNames = new ArrayList<>();
        List<String> unexpected = new ArrayList<>();
        boolean listingOk = false;
        String listingError = "";
        if (parent == null) {
            listingError = "work dir has no parent run directory";
        } else {
            m.put("parentDirName", parent.getFileName() == null ? "" : parent.getFileName().toString());
            try (Stream<Path> stream = Files.list(parent)) {
                for (Path entry : stream.toList()) {
                    String name = entry.getFileName() == null ? "" : entry.getFileName().toString();
                    entryNames.add(name);
                    if (!name.equalsIgnoreCase(ownName)) {
                        unexpected.add(name);
                    }
                }
                listingOk = true;
            } catch (IOException | RuntimeException ex) {
                listingError = sanitizeStatic(ex.getMessage());
            }
        }
        boolean ownPresent = entryNames.stream().anyMatch(n -> n.equalsIgnoreCase(ownName))
                && Files.isDirectory(workDir, LinkOption.NOFOLLOW_LINKS);
        boolean ok = listingOk && ownPresent && unexpected.isEmpty() && parent != null;
        m.put("listingOk", listingOk);
        if (!listingError.isBlank()) {
            m.put("listingError", listingError);
        }
        m.put("ownCaseDirName", ownName);
        m.put("parentEntryCount", (long) entryNames.size());
        m.put("parentEntries", entryNames.stream().sorted(String.CASE_INSENSITIVE_ORDER).limit(20).toList());
        m.put("unexpectedParentEntries", unexpected.stream().limit(20).toList());
        m.put("ownCaseDirPresent", ownPresent);
        addCheck("RUN_ID_CASE_UNIQUE", ok,
                ok ? "the run parent directory contains exactly this case directory and nothing else (any other file or directory entry, or a failed parent listing, fails here; sibling manifests are never consulted)"
                        : "the run parent directory listing failed, the own case directory is absent, or the parent contains entries other than this case directory",
                m);
    }

    private void checkToolResult() {
        List<String> requiredIds = REQUIRED_TOOL_IDS.getOrDefault(caseNorm, List.of());
        Map<String, Boolean> byId = new LinkedHashMap<>();
        boolean schemaOk = false;
        boolean okFlag = false;
        boolean identityOk = false;
        boolean errorAbsent = true;
        List<String> missing = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        List<String> duplicateIds = new ArrayList<>();
        if (toolResult != null) {
            schemaOk = TOOL_RESULT_SCHEMA.equals(stringField(toolResult, "schema"));
            okFlag = Boolean.TRUE.equals(boolField(toolResult, "ok"));
            Object err = toolResult.get("error");
            errorAbsent = err == null || (err instanceof String s && s.isBlank());
            String tc = stringField(toolResult, "caseId");
            String tr = stringField(toolResult, "runId");
            String tre = stringField(toolResult, "runExecutionId");
            identityOk = tc != null && (tc.equals(caseId) || normalizeCase(tc).equals(caseNorm))
                    && Objects.equals(opts.get("--run-id"), tr)
                    && Objects.equals(opts.get("--run-execution-id"), tre);
            List<Object> checkList = listField(toolResult, "checks");
            if (checkList != null) {
                for (Object item : checkList) {
                    Map<String, Object> c = asObject(item);
                    String id = c == null ? null : stringField(c, "id");
                    Boolean passed = c == null ? null : boolField(c, "passed");
                    if (id != null) {
                        if (byId.containsKey(id) && !duplicateIds.contains(id)) {
                            duplicateIds.add(id);
                        }
                        byId.put(id, Boolean.TRUE.equals(passed));
                    }
                }
            }
            for (String req : requiredIds) {
                if (!byId.containsKey(req)) {
                    missing.add(req);
                } else if (!Boolean.TRUE.equals(byId.get(req))) {
                    failed.add(req);
                }
            }
        } else {
            missing.addAll(requiredIds);
        }
        boolean ok = toolResult != null && schemaOk && okFlag && identityOk && errorAbsent
                && missing.isEmpty() && failed.isEmpty() && duplicateIds.isEmpty();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schema", toolResult == null ? "" : Objects.toString(stringField(toolResult, "schema"), ""));
        m.put("ok", okFlag);
        m.put("identityMatchesCli", identityOk);
        m.put("errorAbsent", errorAbsent);
        m.put("requiredCheckIdCount", (long) requiredIds.size());
        m.put("missingRequiredIds", missing);
        m.put("failedRequiredIds", failed);
        m.put("duplicateCheckIds", duplicateIds);
        addCheck("TOOL_RESULT_REQUIRED_CHECKS", ok,
                ok ? "tool result ok=true, identity bound to CLI case/run/runExecutionId, no error, no duplicate check ids, and every required check id for this case is present and passed exactly once"
                        : "tool result missing/not-ok/identity mismatch/error present, duplicate check ids present, or required check ids missing or failed (see observed)",
                m);
    }

    /**
     * Strict layer-1 snapshot parse: one list key is consumed (`files`
     * preferred, then legacy aliases), every entry must carry a safe relative
     * path, a hex64 sha256 and a numeric size &gt;= 0, and duplicate paths are
     * recorded as structure problems (never silently overwritten).
     */
    private Map<String, LayerEnt> parseLayerSnapshot(Map<String, Object> root, String label,
                                                     List<String> problems) {
        Map<String, LayerEnt> out = new LinkedHashMap<>();
        if (root == null) {
            problems.add(label + ":missing");
            return out;
        }
        Object chosen = null;
        for (String key : List.of("files", "entries", "items", "layer1Files", "fileHashes")) {
            if (root.containsKey(key)) {
                chosen = root.get(key);
                break;
            }
        }
        if (chosen instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> e = asObject(item);
                if (e == null) {
                    problems.add(label + ":malformed-entry");
                    continue;
                }
                String rel = firstStringField(e, "path", "relativePath", "rel", "name", "file");
                String sha = firstStringField(e, "sha256", "sha", "hash");
                Long size = strictSizeField(e, "size", "length", "bytes");
                if (rel == null || sha == null || !HEX64.matcher(sha).matches() || size == null) {
                    problems.add(label + ":malformed-entry");
                    continue;
                }
                String norm = normalizeRel(rel);
                if (!isSafeRelativePath(norm)) {
                    problems.add(label + ":unsafe-path:" + norm);
                    continue;
                }
                if (out.containsKey(norm)) {
                    problems.add(label + ":duplicate-path:" + norm);
                    continue;
                }
                out.put(norm, new LayerEnt(sha, size));
            }
            return out;
        }
        if (chosen instanceof Map<?, ?> map) {
            Map<String, Object> mm = asObject(map);
            if (mm == null) {
                problems.add(label + ":malformed-map");
                return out;
            }
            for (Map.Entry<String, Object> e : mm.entrySet()) {
                Map<String, Object> em = asObject(e.getValue());
                String sha = em == null ? null : firstStringField(em, "sha256", "sha", "hash");
                Long size = em == null ? null : strictSizeField(em, "size", "length", "bytes");
                String norm = normalizeRel(e.getKey());
                if (sha == null || !HEX64.matcher(sha).matches() || size == null
                        || !isSafeRelativePath(norm)) {
                    problems.add(label + ":malformed-entry:" + norm);
                    continue;
                }
                if (out.containsKey(norm)) {
                    problems.add(label + ":duplicate-path:" + norm);
                    continue;
                }
                out.put(norm, new LayerEnt(sha, size));
            }
            return out;
        }
        problems.add(label + ":no-files-list");
        return out;
    }

    private static Long strictSizeField(Map<String, Object> obj, String... fields) {
        Object v = null;
        String foundField = null;
        for (String f : fields) {
            if (obj.containsKey(f)) {
                v = obj.get(f);
                foundField = f;
                break;
            }
        }
        if (foundField == null || v == null) {
            return null;
        }
        if (v instanceof Long l) {
            return l >= 0 ? l : null;
        }
        if (v instanceof Number n) {
            double d = n.doubleValue();
            if (d < 0 || d != Math.floor(d) || d > Long.MAX_VALUE) {
                return null;
            }
            return n.longValue();
        }
        return null;
    }

    private static boolean isSafeRelativePath(String norm) {
        if (norm == null || norm.isBlank() || norm.startsWith("/") || norm.startsWith("\\")) {
            return false;
        }
        if (norm.length() >= 2 && Character.isLetter(norm.charAt(0)) && norm.charAt(1) == ':') {
            return false;
        }
        for (String seg : norm.split("/")) {
            if (seg.isEmpty() || seg.equals("..") || seg.equals(".")) {
                return false;
            }
        }
        return true;
    }

    private boolean layer1IdentityOk(Map<String, Object> root) {
        if (root == null) {
            return false;
        }
        if (root.containsKey("caseId")) {
            String c = stringField(root, "caseId");
            if (c == null || !(c.equals(caseId) || normalizeCase(c).equals(caseNorm))) {
                return false;
            }
        }
        if (root.containsKey("runId") && !Objects.equals(opts.get("--run-id"), stringField(root, "runId"))) {
            return false;
        }
        return !root.containsKey("runExecutionId")
                || Objects.equals(opts.get("--run-execution-id"), stringField(root, "runExecutionId"));
    }

    private void checkLayer1() throws IOException {
        List<String> structureProblems = new ArrayList<>();
        Map<String, LayerEnt> before = parseLayerSnapshot(layer1BeforeJson, "before", structureProblems);
        Map<String, LayerEnt> after = parseLayerSnapshot(layer1AfterJson, "after", structureProblems);
        boolean schemaOk = layer1BeforeJson != null && layer1AfterJson != null
                && LAYER1_SCHEMA.equals(stringField(layer1BeforeJson, "schema"))
                && LAYER1_SCHEMA.equals(stringField(layer1AfterJson, "schema"));
        boolean identityOk = layer1IdentityOk(layer1BeforeJson) && layer1IdentityOk(layer1AfterJson);
        boolean identical = !before.isEmpty() && before.equals(after);
        long verified = 0;
        long problems = 0;
        List<String> problemPaths = new ArrayList<>();
        for (Map.Entry<String, LayerEnt> e : after.entrySet()) {
            Path resolved = workDir.resolve(e.getKey().replace('/', '\\')).toAbsolutePath().normalize();
            if (!isInsideCi(workDir, resolved) || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(resolved)) {
                problems++;
                problemPaths.add(e.getKey() + ":missing-or-symlink");
                continue;
            }
            if (Files.size(resolved) != e.getValue().size()) {
                problems++;
                problemPaths.add(e.getKey() + ":size");
                continue;
            }
            if (!sha256Hex(resolved).equals(e.getValue().sha256())) {
                problems++;
                problemPaths.add(e.getKey() + ":sha256");
                continue;
            }
            verified++;
        }
        List<String> requiredLayer1 = List.of(
                "artifacts/FuguBlockGenWorker-0.1.0-S9.jar",
                "artifacts/FuguBlocks-0.1.0-BLOCKS.jar",
                "artifacts/FuguBlocks-preflight-probe.jar",
                "artifacts/FuguBlocks-test-harness.jar",
                "artifacts/FuguCore-0.1.0-S3.jar",
                "artifacts/FuguMediaGateway-0.1.0-S9.jar",
                "artifacts/VaultUnlocked-2.20.2.jar",
                "artifacts/paper-runtime-manifest.json",
                "artifacts/paper.jar",
                "templates/FuguBlocks-config.yml",
                "templates/FuguCore-config.yml",
                "templates/Vault-config.yml",
                "templates/bStats-config.yml",
                "templates/faststats-config.properties",
                "templates/paper-global.yml",
                "templates/server.properties",
                "plugins/FuguCore/config.yml",
                "plugins/FuguBlocks/config.yml",
                "p1-preflight-proof.json",
                "upstream-drain-attestation.json",
                "controller/desired-state.json",
                "plugins/FuguCore-0.1.0-S3.jar",
                "plugins/FuguBlocks-0.1.0-BLOCKS.jar",
                "plugins/VaultUnlocked-2.20.2.jar");
        List<String> missingRequired = new ArrayList<>();
        for (String req : requiredLayer1) {
            if (!after.containsKey(req)) {
                missingRequired.add(req);
            }
        }
        if (isPaperCase() && !after.containsKey("paper.jar")) {
            missingRequired.add("paper.jar");
        }
        boolean ok = schemaOk && identityOk && structureProblems.isEmpty()
                && identical && problems == 0 && verified == after.size() && !after.isEmpty()
                && missingRequired.isEmpty();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemaOk", schemaOk);
        m.put("identityOk", identityOk);
        m.put("structureProblems", structureProblems.stream().limit(20).toList());
        m.put("missingRequiredLayer1Entries", missingRequired);
        m.put("beforeEntryCount", (long) before.size());
        m.put("afterEntryCount", (long) after.size());
        m.put("beforeAfterIdentical", identical);
        m.put("recomputedVerifiedCount", verified);
        m.put("problemCount", problems);
        m.put("problems", problemPaths.stream().limit(20).toList());
        addCheck("LAYER1_BEFORE_AFTER_AND_RECOMPUTE", ok,
                ok ? "layer1-before/after strictly parse (schema b233b-p2-maint-layer1/v1, identity fields bound to the CLI when present, no duplicate or malformed entries, numeric sizes) and enumerate identical entries including all 9 artifacts, 7 templates, 5 singles and 3 plugin jars (plus root paper.jar for Paper cases); every listed file recomputes to the recorded SHA-256/size in the work dir (no symlinks)"
                        : "layer1 before/after missing, wrong schema/identity, duplicate or malformed entries, differ, miss required entries, or a listed file is missing/symlink/size-or-sha mismatched",
                m);
    }

    private void checkToolsInventory() {
        Map<String, Object> m = new LinkedHashMap<>();
        if (toolsJson == null || toolsJson.isEmpty()) {
            m.put("parsed", false);
            addCheck("TOOLS_INVENTORY_SHA", false,
                    "p2-maint-tools.json missing, malformed or empty (fail-closed)", m);
            return;
        }
        boolean schemaOk = TOOLS_SCHEMA.equals(stringField(toolsJson, "schema"));
        String tc = stringField(toolsJson, "caseId");
        String tr = stringField(toolsJson, "runId");
        String tre = stringField(toolsJson, "runExecutionId");
        boolean identityOk = tc != null && (tc.equals(caseId) || normalizeCase(tc).equals(caseNorm))
                && Objects.equals(opts.get("--run-id"), tr)
                && Objects.equals(opts.get("--run-execution-id"), tre);
        // Consume exactly one list key: `files` preferred, legacy aliases only
        // as fallback. The whole document is never walked recursively, so a
        // duplicated alias list cannot double-count entries.
        String chosenKey = null;
        Object chosen = null;
        for (String key : List.of("files", "entries", "items", "toolFiles", "fileHashes", "tools")) {
            if (toolsJson.containsKey(key)) {
                chosen = toolsJson.get(key);
                chosenKey = key;
                break;
            }
        }
        Map<String, String> shaByKey = new LinkedHashMap<>();
        Map<String, String> displayByKey = new LinkedHashMap<>();
        long rawCount = 0;
        long malformed = 0;
        long duplicateSameSha = 0;
        long duplicateConflict = 0;
        List<String> conflictPaths = new ArrayList<>();
        if (chosen instanceof List<?> list) {
            for (Object item : list) {
                rawCount++;
                Map<String, Object> e = asObject(item);
                String path = e == null ? null
                        : firstStringField(e, "path", "file", "source", "classFile", "output", "name");
                String sha = e == null ? null
                        : firstStringField(e, "sha256", "sha", "hash", "digest");
                if (path == null || sha == null || !HEX64.matcher(sha).matches()
                        || !looksPathLike(path)) {
                    malformed++;
                    continue;
                }
                String key = toolPathKey(path);
                String existing = shaByKey.get(key);
                if (existing == null) {
                    shaByKey.put(key, sha);
                    displayByKey.put(key, path);
                } else if (existing.equals(sha)) {
                    duplicateSameSha++;
                } else {
                    duplicateConflict++;
                    if (conflictPaths.size() < 10) {
                        conflictPaths.add(path);
                    }
                }
            }
        } else if (chosen instanceof Map<?, ?> map) {
            Map<String, Object> mm = asObject(map);
            if (mm == null) {
                malformed++;
            } else {
                for (Map.Entry<String, Object> e : mm.entrySet()) {
                    rawCount++;
                    String path = e.getKey();
                    String sha = e.getValue() instanceof String s ? s : null;
                    if (sha == null) {
                        Map<String, Object> em = asObject(e.getValue());
                        sha = em == null ? null : firstStringField(em, "sha256", "sha", "hash", "digest");
                    }
                    if (path == null || sha == null || !HEX64.matcher(sha).matches()
                            || !looksPathLike(path)) {
                        malformed++;
                        continue;
                    }
                    String key = toolPathKey(path);
                    shaByKey.putIfAbsent(key, sha);
                    displayByKey.putIfAbsent(key, path);
                }
            }
        } else {
            malformed++;
        }
        long checked = 0;
        long mismatched = 0;
        long unresolved = 0;
        List<String> notes = new ArrayList<>();
        Set<String> goodBasenames = new HashSet<>();
        for (Map.Entry<String, String> e : shaByKey.entrySet()) {
            String display = displayByKey.get(e.getKey());
            Path resolved = resolveToolPath(display);
            if (resolved == null) {
                unresolved++;
                continue;
            }
            checked++;
            String actual = shaOrEmpty(resolved);
            if (!actual.equals(e.getValue())) {
                mismatched++;
                if (notes.size() < 10) {
                    notes.add(display);
                }
            } else {
                goodBasenames.add(toolBasename(display));
            }
        }
        List<String> mandatory = List.of("P2MaintTool.java", "P2MaintVerifier.java", "MiniJson.java",
                "run-p2-maint.ps1", "README.md", "P2MaintTool.class", "P2MaintVerifier.class");
        List<String> missingMandatory = new ArrayList<>();
        for (String name : mandatory) {
            if (!goodBasenames.contains(name)) {
                missingMandatory.add(name);
            }
        }
        boolean ok = schemaOk && identityOk && chosenKey != null && malformed == 0
                && duplicateConflict == 0 && unresolved == 0 && checked > 0
                && mismatched == 0 && missingMandatory.isEmpty();
        m.put("parsed", true);
        m.put("schema", Objects.toString(stringField(toolsJson, "schema"), ""));
        m.put("schemaOk", schemaOk);
        m.put("identityOk", identityOk);
        m.put("chosenListKey", chosenKey == null ? "" : chosenKey);
        m.put("rawEntryCount", rawCount);
        m.put("duplicateSameShaCount", duplicateSameSha);
        m.put("duplicateConflictingPathCount", duplicateConflict);
        m.put("duplicateConflictingPaths", conflictPaths);
        m.put("malformedEntryCount", malformed);
        m.put("shaEntryCount", (long) shaByKey.size());
        m.put("resolvedAndCheckedCount", checked);
        m.put("mismatchedCount", mismatched);
        m.put("unresolvedPathCount", unresolved);
        m.put("mismatchedPaths", notes);
        m.put("missingMandatoryEntries", missingMandatory);
        addCheck("TOOLS_INVENTORY_SHA", ok,
                ok ? "p2-maint-tools.json has schema b233b-p2-maint-tools/v1 with caseId/runId/runExecutionId bound to the CLI; its single files list dedupes cleanly by path (no conflicting duplicate sha), every entry resolves and recomputes to the recorded SHA-256, and the mandatory P2MaintTool/P2MaintVerifier/MiniJson sources, runner, README and both compiled main classes are present and verified"
                        : "tools inventory schema/identity mismatch, no single files list, malformed or conflicting-duplicate entries, an unresolved or sha-mismatched entry, or a mandatory tool entry is absent/unverified (see observed)",
                m);
    }

    private static String toolPathKey(String path) {
        try {
            Path p = Path.of(path);
            if (p.isAbsolute()) {
                return p.toAbsolutePath().normalize().toString().replace('\\', '/')
                        .toLowerCase(Locale.ROOT);
            }
        } catch (RuntimeException ignored) {
            // fall through to lexical normalization
        }
        return normalizeRel(path).toLowerCase(Locale.ROOT);
    }

    private static String toolBasename(String path) {
        String s = path.strip().replace('\\', '/');
        int idx = s.lastIndexOf('/');
        return idx < 0 ? s : s.substring(idx + 1);
    }

    private static boolean looksPathLike(String s) {
        String lower = s.toLowerCase(Locale.ROOT);
        return s.contains("/") || s.contains("\\") || lower.endsWith(".java")
                || lower.endsWith(".class") || lower.endsWith(".jar") || lower.endsWith(".json")
                || lower.endsWith(".ps1");
    }

    private Path resolveToolPath(String rel) {
        Path candidate = Path.of(rel);
        List<Path> tries = new ArrayList<>();
        if (candidate.isAbsolute()) {
            tries.add(candidate.normalize());
        } else {
            tries.add(workDir.resolve(rel).normalize());
            tries.add(candidate.toAbsolutePath().normalize());
            tries.add(workDir.getParent() == null ? candidate.toAbsolutePath().normalize()
                    : workDir.getParent().resolve(rel).normalize());
        }
        for (Path p : tries) {
            if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(p)) {
                return p;
            }
        }
        return null;
    }

    private void checkRuntimeObservations() {
        Map<String, Object> m = new LinkedHashMap<>();
        runtimeSummary.putAll(summarizeRuntime(runtimeObs));
        if (runtimeObs == null) {
            m.putAll(runtimeSummary);
            addCheck("RUNTIME_OBSERVATIONS_ISOLATION", false,
                    "runtime-observations.json missing or unparseable", m);
            return;
        }
        List<String> missingKeys = new ArrayList<>();
        for (String k : RUNTIME_REQUIRED_KEYS) {
            if (!runtimeObs.containsKey(k)) {
                missingKeys.add(k);
            }
        }
        boolean paper = isPaperCase();
        Boolean paperStarted = boolField(runtimeObs, "paperStarted");
        boolean paperFlagOk = paperStarted != null && paperStarted.booleanValue() == paper;
        boolean forbiddenOk = isEmptyListOrZero(runtimeObs.get("forbiddenPortsAccessed"));
        Long gw = longField(runtimeObs, "sharedGateway8787Accesses");
        Long ai = longField(runtimeObs, "realAi28895Accesses");
        Long egress = longField(runtimeObs, "externalEgressConnections");
        boolean countsOk = gw != null && gw == 0L && ai != null && ai == 0L
                && egress != null && egress == 0L;
        boolean listenersOk = isEmptyListOrZero(runtimeObs.get("listenersAfterStop"));
        Boolean authlib = boolField(runtimeObs, "authlibLoopbackPinned");
        boolean authlibOk = paper ? Boolean.TRUE.equals(authlib)
                : (authlib == null || Boolean.TRUE.equals(authlib));
        Boolean unified = boolField(runtimeObs, "unifiedResourcePackEnabled");
        boolean unifiedOk = Boolean.FALSE.equals(unified);
        Boolean allStopped = boolField(runtimeObs, "allOwnedProcessesStopped");
        boolean ownedOk = ownedProcessesStoppedOk(runtimeObs.get("ownedProcessesStopped"), paper);
        boolean stoppedOk = ownedOk && Boolean.TRUE.equals(allStopped);
        Boolean cleanStop = boolField(runtimeObs, "cleanPaperStop");
        Long exitCode = longField(runtimeObs, "paperExitCode");
        boolean stopOk;
        if (paper) {
            stopOk = Boolean.TRUE.equals(cleanStop) && exitCode != null && exitCode == 0L;
        } else {
            // Offline runner: no Paper was started, so cleanPaperStop is
            // vacuous (null/false/true all acceptable) as long as
            // paperStarted is explicitly false and there is no exit code.
            stopOk = Boolean.FALSE.equals(paperStarted) && exitCode == null;
        }
        boolean portsFreedOk = Boolean.TRUE.equals(boolField(runtimeObs, "portsFreed"));
        Boolean dedFreed = boolField(runtimeObs, "dedicatedPortFreedAfterStop");
        boolean dedFreedOk = !paper || Boolean.TRUE.equals(dedFreed);
        boolean nonLoopbackOk = isEmptyListOrZero(runtimeObs.get("nonLoopbackListeners"));
        boolean forbiddenListenersOk = runtimeObs.containsKey("forbiddenPortListeners")
                && isEmptyListOrZero(runtimeObs.get("forbiddenPortListeners"));
        boolean unexpectedListenersOk = !runtimeObs.containsKey("unexpectedPaperListeners")
                || isEmptyListOrZero(runtimeObs.get("unexpectedPaperListeners"));
        boolean listeningOk = !paper || paperListeningPortsOk(runtimeObs.get("paperListeningPorts"),
                longField(runtimeObs, "dedicatedLoopbackPort"));
        String netstatKind = stringField(runtimeObs, "netstatEvidenceKind");
        Long netstatRows = longField(runtimeObs, "netstatSampledRowCount");
        boolean netstatOk = paper
                ? (netstatKind != null && !netstatKind.isBlank() && netstatRows != null && netstatRows > 0)
                : "system-sample-no-owned-process".equals(netstatKind)
                        && netstatRows != null && netstatRows > 0;
        Boolean layer1Imm = boolField(runtimeObs, "layer1Immutable");
        boolean layer1Ok = Boolean.TRUE.equals(layer1Imm);
        Long dedPort = longField(runtimeObs, "dedicatedLoopbackPort");
        boolean portOk;
        if (paper) {
            portOk = dedPort != null && dedPort > 0 && dedPort < 65536
                    && !FORBIDDEN_PORTS.contains(dedPort);
        } else {
            portOk = dedPort == null || dedPort == 0L || !FORBIDDEN_PORTS.contains(dedPort);
        }
        String obsCase = stringField(runtimeObs, "caseId");
        String obsRun = stringField(runtimeObs, "runId");
        String obsExec = stringField(runtimeObs, "runExecutionId");
        boolean identityOk = obsCase != null && (obsCase.equals(caseId)
                || normalizeCase(obsCase).equals(caseNorm))
                && obsRun != null && obsRun.equals(opts.get("--run-id"))
                && (obsExec == null || obsExec.equals(opts.get("--run-execution-id")));
        boolean ok = missingKeys.isEmpty() && paperFlagOk && forbiddenOk && countsOk
                && listenersOk && authlibOk && unifiedOk && stoppedOk && stopOk && layer1Ok
                && portOk && identityOk && portsFreedOk && dedFreedOk && nonLoopbackOk
                && forbiddenListenersOk && unexpectedListenersOk && listeningOk && netstatOk;
        m.putAll(runtimeSummary);
        m.put("missingRequiredKeys", missingKeys);
        m.put("paperStartedExpectationOk", paperFlagOk);
        m.put("forbiddenPortsEmptyOk", forbiddenOk);
        m.put("zeroAccessCountsOk", countsOk);
        m.put("listenersAfterStopEmptyOk", listenersOk);
        m.put("authlibPinnedOk", authlibOk);
        m.put("unifiedPackDisabledOk", unifiedOk);
        m.put("ownedProcessesStoppedOk", stoppedOk);
        m.put("cleanStopOk", stopOk);
        m.put("layer1ImmutableOk", layer1Ok);
        m.put("dedicatedPortOk", portOk);
        m.put("identityOk", identityOk);
        m.put("portsFreedOk", portsFreedOk);
        m.put("dedicatedPortFreedOk", dedFreedOk);
        m.put("nonLoopbackListenersEmptyOk", nonLoopbackOk);
        m.put("forbiddenPortListenersEmptyOk", forbiddenListenersOk);
        m.put("unexpectedPaperListenersEmptyOk", unexpectedListenersOk);
        m.put("unexpectedPaperListenersPresent", runtimeObs.containsKey("unexpectedPaperListeners"));
        m.put("paperListeningPortsOk", listeningOk);
        m.put("netstatEvidenceOk", netstatOk);
        m.put("netstatEvidenceKind", netstatKind == null ? "" : netstatKind);
        m.put("netstatSampledRowCount", netstatRows == null ? "missing" : netstatRows);
        addCheck("RUNTIME_OBSERVATIONS_ISOLATION", ok,
                ok ? "runner runtime observations carry every required key: paperStarted only for P2M-09/10, forbidden/shared/AI accesses and egress all zero, no listeners after stop, authlib pinned, unified pack disabled, owned processes stopped"
                        : "runtime observations miss required keys or contradict isolation expectations (see observed flags)",
                m);
    }

    private static boolean ownedProcessesStoppedOk(Object value, boolean paper) {
        if (value instanceof Boolean b) {
            // Offline requires an empty list (or JSON true); Boolean false is a
            // hard reject in both modes, never a vacuous pass.
            return b.booleanValue();
        }
        if (value instanceof Number n) {
            return paper ? n.longValue() > 0 : n.longValue() == 0;
        }
        if (value instanceof List<?> list) {
            if (!paper) {
                return list.isEmpty();
            }
            if (list.isEmpty()) {
                return false;
            }
            for (Object item : list) {
                if (item instanceof Number) {
                    continue;
                }
                if (item instanceof Boolean b) {
                    if (!b.booleanValue()) {
                        return false;
                    }
                    continue;
                }
                if (item instanceof String s) {
                    if (s.isBlank()) {
                        return false;
                    }
                    continue;
                }
                Map<String, Object> mm = asObject(item);
                if (mm == null) {
                    return false;
                }
                Boolean stopped = boolField(mm, "stopped");
                String status = firstStringField(mm, "status", "state", "result");
                boolean itemOk = Boolean.TRUE.equals(stopped)
                        || (status != null && (status.toLowerCase(Locale.ROOT).contains("stop")
                                || status.toLowerCase(Locale.ROOT).contains("exit")));
                if (!itemOk) {
                    return false;
                }
            }
            return true;
        }
        return !paper && value == null;
    }

    /**
     * Strict Paper listener rule: at least one entry, and EVERY entry must be
     * a loopback listener (127.0.0.1 or ::1) on exactly the dedicated port.
     * One extra or non-loopback entry fails the whole check; bare numbers or
     * bare port strings (which cannot prove loopback) also fail.
     */
    private static boolean paperListeningPortsOk(Object value, Long dedicatedPort) {
        if (dedicatedPort == null || !(value instanceof List<?> list) || list.isEmpty()) {
            return false;
        }
        for (Object item : list) {
            Long port;
            String addr;
            Map<String, Object> mm = asObject(item);
            if (mm != null) {
                port = firstLongField(mm, "port", "localPort");
                addr = firstStringField(mm, "address", "ip", "host", "localAddress");
            } else if (item instanceof String s) {
                Matcher matcher = LISTENING_STRING.matcher(s.strip());
                if (!matcher.matches()) {
                    return false;
                }
                addr = matcher.group(1);
                try {
                    port = Long.parseLong(matcher.group(2));
                } catch (NumberFormatException ex) {
                    return false;
                }
            } else {
                return false;
            }
            boolean loopback = "127.0.0.1".equals(addr) || "::1".equals(addr) || "[::1]".equals(addr);
            if (port == null || port.longValue() != dedicatedPort.longValue() || !loopback) {
                return false;
            }
        }
        return true;
    }

    private Map<String, Object> summarizeRuntime(Map<String, Object> obs) {
        Map<String, Object> s = new LinkedHashMap<>();
        if (obs == null) {
            return s;
        }
        for (String k : RUNTIME_REQUIRED_KEYS) {
            Object v = obs.get(k);
            if (v instanceof String || v instanceof Number || v instanceof Boolean) {
                s.put(k, v);
            } else if (v instanceof List<?> list) {
                s.put(k + "Count", (long) list.size());
            } else if (v == null) {
                s.put(k, "null-or-absent");
            } else {
                s.put(k, "present");
            }
        }
        return s;
    }

    private static boolean isEmptyListOrZero(Object v) {
        if (v instanceof List<?> list) {
            return list.isEmpty();
        }
        if (v instanceof Number n) {
            return n.longValue() == 0L;
        }
        return false;
    }

    private void checkUnifiedPackConfig() {
        Path coreCfg = workDir.resolve("plugins/FuguCore/config.yml");
        Path blocksCfg = workDir.resolve("plugins/FuguBlocks/config.yml");
        String core = readTextOrNull(coreCfg);
        String blocks = readTextOrNull(blocksCfg);
        Pattern enabledTrue = Pattern.compile(
                "(?is)unified-resource-pack.{0,120}?enabled:\\s*true");
        Pattern enabledFalse = Pattern.compile(
                "(?is)unified-resource-pack.{0,120}?enabled:\\s*false");
        boolean trueFound = (core != null && enabledTrue.matcher(core).find())
                || (blocks != null && enabledTrue.matcher(blocks).find());
        boolean falseFound = (core != null && enabledFalse.matcher(core).find())
                || (blocks != null && enabledFalse.matcher(blocks).find());
        Boolean obsUnified = runtimeObs == null ? null
                : boolField(runtimeObs, "unifiedResourcePackEnabled");
        boolean ok = !trueFound && (falseFound || Boolean.FALSE.equals(obsUnified));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("coreConfigPresent", core != null);
        m.put("blocksConfigPresent", blocks != null);
        m.put("unifiedEnabledFalseInConfig", falseFound);
        m.put("unifiedEnabledTrueInConfig", trueFound);
        m.put("runtimeObsUnifiedResourcePackEnabled",
                obsUnified == null ? "missing" : obsUnified);
        addCheck("UNIFIED_RESOURCE_PACK_DISABLED_CONFIG", ok,
                ok ? "no live config enables the unified resource pack (enabled:false found in a plugin config or runner observations pin it false)"
                        : "a live config enables unified-resource-pack, or neither config nor observations prove it disabled",
                m);
    }

    private void checkRenderedConfigs() {
        Map<String, Object> m = new LinkedHashMap<>();
        if (!isPaperCase()) {
            registerSkipped("RENDERED_CONFIGS_PAPER_ONLY");
            return;
        }
        String runExec = opts.getOrDefault("--run-execution-id", "");
        String cfg = readTextOrNull(workDir.resolve("plugins/FuguBlocks/config.yml"));
        String workDirSlash = workDir.toString().replace('\\', '/');
        String sourceSlash = sourceDir().toString().replace('\\', '/');
        boolean runExecOk = cfg != null && cfg.contains("run-execution-id:") && cfg.contains(runExec);
        boolean sealedOk = cfg != null && cfg.contains(EXPECTED_SEALED_RESTORE_SET_ID);
        boolean noPlaceholder = cfg != null && !cfg.contains("${");
        boolean containsWorkDir = cfg != null && cfg.replace('\\', '/').contains(workDirSlash);
        boolean noSourcePath = cfg != null && !cfg.replace('\\', '/').contains(sourceSlash);
        m.put("configRunExecutionIdOk", runExecOk);
        m.put("configSealedRestoreSetIdOk", sealedOk);
        m.put("configNoPlaceholdersOk", noPlaceholder);
        m.put("configContainsWorkDirOk", containsWorkDir);
        m.put("configExcludesSourceDirOk", noSourcePath);
        // Drain attestation: strict fields + independent proofSha256 recompute.
        Map<String, Object> att = readJsonObjectOrNull(
                workFile("upstream-drain-attestation.json"), "drain-attestation");
        boolean attOk = false;
        boolean proofOk = false;
        String recomputedProof = "";
        if (att != null) {
            Long epoch = longField(att, "controlEpoch");
            Long admissionGen = longField(att, "admissionGen");
            Long issued = longField(att, "issuedEpochSec");
            Long expires = longField(att, "expiresEpochSec");
            attOk = "deploy-s3-paper-26.2-87".equals(stringField(att, "deploymentId"))
                    && Objects.equals(epoch, 1L)
                    && EXPECTED_CONFIG_PROFILE_ID.equals(stringField(att, "configProfileId"))
                    && runExec.equals(stringField(att, "runExecutionId"))
                    && "seeded-baseline-controller".equals(stringField(att, "upstreamControllerId"))
                    && "DRAINED".equals(stringField(att, "drainState"))
                    && Boolean.TRUE.equals(boolField(att, "allReceiversDrained"))
                    && Boolean.TRUE.equals(boolField(att, "blocksAdmissionClosed"))
                    && Objects.equals(admissionGen, 0L)
                    && issued != null && expires != null && expires > issued;
            String canonical = "upstream-drain-attestation-v1|"
                    + Objects.toString(stringField(att, "attestationId"), "") + "|"
                    + Objects.toString(stringField(att, "deploymentId"), "") + "|"
                    + Objects.toString(epoch, "") + "|"
                    + Objects.toString(stringField(att, "configProfileId"), "") + "|"
                    + Objects.toString(stringField(att, "runExecutionId"), "") + "|"
                    + Objects.toString(stringField(att, "upstreamControllerId"), "") + "|"
                    + Objects.toString(stringField(att, "drainState"), "") + "|"
                    + Objects.toString(boolField(att, "allReceiversDrained"), "") + "|"
                    + Objects.toString(boolField(att, "blocksAdmissionClosed"), "") + "|"
                    + Objects.toString(admissionGen, "") + "|"
                    + Objects.toString(issued, "") + "|"
                    + Objects.toString(expires, "");
            try {
                recomputedProof = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(canonical.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException ignored) {
                recomputedProof = "";
            }
            proofOk = recomputedProof.equals(stringField(att, "proofSha256"));
            m.put("attestationDeploymentId", Objects.toString(stringField(att, "deploymentId"), ""));
            m.put("attestationRunExecutionId", Objects.toString(stringField(att, "runExecutionId"), ""));
            m.put("attestationIssuedEpochSec", issued == null ? "missing" : issued);
            m.put("attestationExpiresEpochSec", expires == null ? "missing" : expires);
        }
        m.put("attestationFieldsOk", attOk);
        m.put("attestationProofShaOk", proofOk);
        m.put("recomputedProofSha256", recomputedProof);
        boolean ok = runExecOk && sealedOk && noPlaceholder && containsWorkDir && noSourcePath
                && attOk && proofOk;
        addCheck("RENDERED_CONFIGS_PAPER_ONLY", ok,
                ok ? "live FuguBlocks config is rendered for this run (CLI run-execution-id, sealed restore set, WorkDir paths, no ${} placeholders, no source-baseline paths) and the drain attestation strictly matches with an independently recomputed proofSha256"
                        : "rendered live config or drain attestation deviates (run-execution-id/sealed/paths/placeholders/attestation fields/proofSha256)",
                m);
    }

    private void checkSeq1Sealed() {
        String localSet = "";
        for (var cp : localCheckpoints) {
            if (cp.anchorSeq() == 1L) {
                localSet = Objects.toString(cp.restoreSetId(), "");
                break;
            }
        }
        String walSet = "";
        Map<String, Object> seq1 = rawBySeq(1L);
        if (seq1 != null) {
            walSet = Objects.toString(stringField(seq1, "restoreSetId"), "");
        }
        boolean ok = EXPECTED_SEALED_RESTORE_SET_ID.equals(localSet)
                && EXPECTED_SEALED_RESTORE_SET_ID.equals(walSet);
        addCheck("SEQ1_SEALED_RESTORE_SET", ok,
                ok ? "seq1 restore_set_id equals the sealed baseline id in both the local checkpoint and the external WAL entry"
                        : "seq1 restore_set_id deviates from the sealed baseline id in local DB or WAL",
                obsOf("localSeq1RestoreSetId", localSet,
                        "walSeq1RestoreSetId", walSet,
                        "expectedSealedRestoreSetId", EXPECTED_SEALED_RESTORE_SET_ID));
    }

    private CanonicalStateDigest.AnchorCheckpoint maxLocalCheckpoint() {
        CanonicalStateDigest.AnchorCheckpoint max = null;
        for (var cp : localCheckpoints) {
            if (max == null || cp.anchorSeq() > max.anchorSeq()) {
                max = cp;
            }
        }
        return max;
    }

    private void checkLocalMaxliveCanonicalMatch() {
        Map<String, Object> m = new LinkedHashMap<>();
        var maxCp = maxLocalCheckpoint();
        String stored = maxCp == null ? null : maxCp.canonicalStateDigest();
        String recomputed = "";
        String error = "";
        m.put("canonicalTableCount", (long) CanonicalStateDigest.CANONICAL_TABLES.size());
        m.put("dbCopyLoaded", dbLoaded);
        if (maxCp != null) {
            m.put("maxLocalSeq", maxCp.anchorSeq());
            m.put("maxLocalBoundaryId", Objects.toString(maxCp.boundaryId(), ""));
            m.put("maxLocalBoundaryPhase", Objects.toString(maxCp.boundaryPhase(), ""));
            m.put("storedCanonicalStateDigest", Objects.toString(stored, ""));
        } else {
            m.put("maxLocalSeq", -1L);
            m.put("storedCanonicalStateDigest", "");
        }
        if (!dbLoaded || dbCopyPath == null
                || !Files.isRegularFile(dbCopyPath, LinkOption.NOFOLLOW_LINKS)) {
            error = "verifier-tmp DB copy unavailable (loadDbCopy failed)";
        } else {
            try (Connection conn = openInspectionCopy(dbCopyPath)) {
                recomputed = CanonicalStateDigest.computeCanonicalStateDigest(conn);
            } catch (Exception ex) {
                error = sanitizeStatic(ex.getMessage());
            }
        }
        m.put("recomputedCanonicalStateDigest", recomputed);
        if (!error.isBlank()) {
            m.put("error", error);
        }
        boolean ok = error.isBlank() && stored != null && !stored.isBlank()
                && stored.equals(recomputed);
        m.put("match", ok);
        addCheck("LOCAL_MAXLIVE_CANONICAL_MATCH", ok,
                ok ? "final local max checkpoint canonical_state_digest equals production CanonicalStateDigest.computeCanonicalStateDigest recomputed over the 22 canonical tables of the final DB (verifier-tmp read-only inspection copy; final WorkDir DB never opened writable or mutated)"
                        : "final local max checkpoint canonical_state_digest does not equal the production digest recomputed over the final DB copy's 22 canonical tables (or the copy/recompute failed; see observed)",
                m);
    }

    // ------------------------------------------------------------------ DB copy

    private void loadDbCopy() throws Exception {
        Path orig = dbPath();
        Map<String, Object> m = new LinkedHashMap<>();
        Path tmpDir = workDir.resolve("verifier-tmp/main");
        Files.createDirectories(tmpDir);
        dbCopyPath = tmpDir.resolve("blocks.db");
        if (!Files.isRegularFile(orig, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(orig)) {
            dbLoaded = false;
            dbError = "blocks-db/blocks.db missing or symlink";
            m.put("loaded", false);
            m.put("error", dbError);
            addCheck("DB_COPY_LOADED", false, "final blocks.db missing or symlink: " + dbError, m);
            return;
        }
        m.put("originalSha256", sha256Hex(orig));
        m.put("originalSize", Files.size(orig));
        copyDbSet(orig, dbCopyPath);
        try (Connection conn = openInspectionCopy(dbCopyPath)) {
            audits.clear();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT placement_id, placement_gen, script_boundary_id, fire_status,"
                                 + " reason_code, block_def_id FROM break_script_audit"
                                 + " ORDER BY placement_id, placement_gen")) {
                while (rs.next()) {
                    audits.add(new AuditRow(rs.getString(1), rs.getLong(2), rs.getString(3),
                            rs.getString(4), rs.getString(5), rs.getString(6)));
                }
            }
            fences.clear();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT fence_id, resource_key, owner_kind, owner_id, order_id, fence_kind,"
                                 + " bound_boundary_id, fence_state, step_gen"
                                 + " FROM operation_fences ORDER BY fence_id")) {
                while (rs.next()) {
                    fences.add(new FenceRow(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                            rs.getString(8), rs.getLong(9)));
                }
            }
            dropStatusByPlacement.clear();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT placement_id, placement_gen, status FROM drop_ledger")) {
                while (rs.next()) {
                    dropStatusByPlacement.put(rs.getString(1) + ":" + rs.getLong(2), rs.getString(3));
                }
            }
            localCheckpoints.clear();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT anchor_seq, wal_line_seq, boundary_id, boundary_step_seq,"
                                 + " boundary_phase, boundary_outcome, boundary_domain,"
                                 + " boundary_ref_id, deployment_id, control_epoch, restore_set_id,"
                                 + " restore_manifest_sha256, supersedes_restore_set_id,"
                                 + " supersedes_anchor_seq, restored_from_local_seq, schema_version,"
                                 + " canonical_state_digest, event_chain_digest, prev_chain_digest,"
                                 + " core_independent_digest, world_independent_digest,"
                                 + " players_independent_digest, gateway_independent_digest,"
                                 + " created_epoch_ms FROM integrity_checkpoints ORDER BY anchor_seq")) {
                while (rs.next()) {
                    localCheckpoints.add(CanonicalStateDigest.AnchorCheckpoint.fromResultSet(rs));
                }
            }
            AuditRow p1 = auditFor("p1");
            if (p1 != null && p1.blockDefId() != null) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT COUNT(*) FROM break_script_audit WHERE block_def_id = ?"
                                + " AND fire_status IN ('PENDING','BOUNDARY_RESERVED','EXECUTING',"
                                + "'UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY')")) {
                    ps.setString(1, p1.blockDefId());
                    try (ResultSet rs = ps.executeQuery()) {
                        unresolvedAuditCountForP1Def = rs.next() ? rs.getLong(1) : 0L;
                    }
                }
            }
            dbLoaded = true;
        } catch (Exception ex) {
            dbLoaded = false;
            dbError = sanitizeStatic(ex.getMessage());
        }
        m.put("loaded", dbLoaded);
        m.put("auditRowCount", (long) audits.size());
        m.put("fenceRowCount", (long) fences.size());
        m.put("localCheckpointCount", (long) localCheckpoints.size());
        m.put("copySha256AfterOpen", shaOrEmpty(dbCopyPath));
        if (!dbLoaded) {
            m.put("error", dbError);
        }
        addCheck("DB_COPY_LOADED", dbLoaded,
                dbLoaded ? "final blocks.db copied to verifier-tmp/main and opened read-only via the production inspection-copy route; audit/fence/drop/checkpoint rows read"
                        : "could not open the inspection copy of blocks.db read-only: " + dbError,
                m);
    }

    private void copyDbSet(Path orig, Path copy) throws IOException {
        Files.copy(orig, copy, StandardCopyOption.REPLACE_EXISTING);
        for (String suffix : List.of("-wal", "-shm")) {
            Path side = orig.resolveSibling(orig.getFileName() + suffix);
            Path copySide = copy.resolveSibling(copy.getFileName() + suffix);
            if (Files.isRegularFile(side, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(side)) {
                Files.copy(side, copySide, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.deleteIfExists(copySide);
            }
        }
    }

    private Connection openInspectionCopy(Path copyDb) throws SQLException, IOException {
        SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                "p2maint-verifier-" + caseNorm + "-" + System.nanoTime(),
                "gen-" + opts.getOrDefault("--run-id", "run"),
                copyDb, dbPath());
        return SqliteReadOnlyOpener.openInspectionCopy(bound);
    }

    // ------------------------------------------------------------------ WAL

    private void checkExternalWal() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        Path wal = anchorDir.resolve(ExternalWalStore.WAL_FILE_NAME);
        Path mirror = anchorDir.resolve(ExternalWalStore.MIRROR_FILE_NAME);
        walRawLines.clear();
        walRawEntries.clear();
        walEntries.clear();
        walLoadError = "";
        long rawParseErrors = 0;
        if (Files.isRegularFile(wal, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(wal)) {
            String text = Files.readString(wal, StandardCharsets.UTF_8);
            for (String line : text.split("\n", -1)) {
                String trimmed = line.strip();
                if (trimmed.isEmpty()) {
                    continue;
                }
                walRawLines.add(trimmed);
                try {
                    walRawEntries.add(MiniJson.parseObject(trimmed));
                } catch (RuntimeException ex) {
                    rawParseErrors++;
                }
            }
        } else {
            walLoadError = "external-anchor WAL missing or symlink";
        }
        ExternalWalStore store = new ExternalWalStore(anchorDir);
        try {
            walVerify = store.verifyExternalSelfConsistency();
            walEntries.addAll(walVerify.entries());
        } catch (Throwable ex) {
            walLoadError = sanitizeStatic(ex.getMessage());
        }
        boolean verifyOk = walVerify != null && walVerify.ok();
        List<String> problems = walVerify == null ? List.of() : walVerify.problems();
        m.put("walLineCount", (long) walRawLines.size());
        m.put("rawParsedCount", (long) walRawEntries.size());
        m.put("rawParseErrors", rawParseErrors);
        m.put("productionVerifyOk", verifyOk);
        m.put("productionProblems", problems.stream().limit(20).toList());
        m.put("restoreSealCount", walVerify == null ? -1L : (long) walVerify.restoreSeals().size());
        m.put("unreferencedSnapshotSeqs",
                walVerify == null ? List.of() : walVerify.unreferencedSnapshotSeqs().stream().map(String::valueOf).toList());
        if (!walLoadError.isBlank()) {
            m.put("loadError", walLoadError);
        }
        addCheck("EXTERNAL_WAL_SELF_CONSISTENT", verifyOk && rawParseErrors == 0 && !walRawLines.isEmpty(),
                verifyOk && rawParseErrors == 0 && !walRawLines.isEmpty()
                        ? "production ExternalWalStore.verifyExternalSelfConsistency() re-run on the workdir external-anchor passes (chain, snapshots, mirror, seal chain)"
                        : "production verifyExternalSelfConsistency() fails, WAL unreadable, or a raw WAL line does not strict-parse (see observed problems)",
                m);

        // Chain + mirror, independently from raw lines.
        Map<String, Object> cm = new LinkedHashMap<>();
        boolean chainOk = true;
        String chainDetail = "";
        if (walRawEntries.size() != walRawLines.size() || walRawEntries.isEmpty()) {
            chainOk = false;
            chainDetail = "raw WAL entries incomplete";
        } else {
            for (int i = 0; i < walRawEntries.size(); i++) {
                Map<String, Object> e = walRawEntries.get(i);
                Long seq = longField(e, "anchorSeq");
                if (seq == null || seq != i + 1L) {
                    chainOk = false;
                    chainDetail = "anchorSeq not contiguous from 1 at index " + i;
                    break;
                }
                String prev = stringField(e, "prevChainDigest");
                if (i == 0) {
                    String genesis = CanonicalStateDigest.genesisChainDigest(
                            stringField(e, "deploymentId"), stringField(e, "restoreSetId"));
                    if (!genesis.equals(prev)) {
                        chainOk = false;
                        chainDetail = "genesis prevChainDigest mismatch at seq=1";
                        break;
                    }
                } else if (!Objects.equals(prev,
                        stringField(walRawEntries.get(i - 1), "eventChainDigest"))) {
                    chainOk = false;
                    chainDetail = "prevChainDigest link mismatch at seq=" + seq;
                    break;
                }
            }
        }
        boolean mirrorOk = false;
        try {
            var mirrorEntry = store.readMirrorEntry();
            mirrorOk = mirrorEntry.isPresent() && !walEntries.isEmpty()
                    && mirrorEntry.get().storedEquals(walEntries.get(walEntries.size() - 1));
        } catch (Throwable ignored) {
            mirrorOk = false;
        }
        boolean mirrorRawEq = false;
        String mirrorText = readTextOrNull(mirror);
        if (mirrorText != null && !walRawLines.isEmpty()) {
            mirrorRawEq = mirrorText.strip().equals(walRawLines.get(walRawLines.size() - 1));
        }
        cm.put("prevChainLinksOk", chainOk);
        cm.put("chainProblem", chainDetail);
        cm.put("mirrorStoredEqualsLastWal", mirrorOk);
        cm.put("mirrorRawEqualsLastWalLine", mirrorRawEq);
        addCheck("WAL_CHAIN_AND_MIRROR", chainOk && mirrorOk,
                chainOk && mirrorOk
                        ? "raw WAL prevChainDigest links verify (genesis + each prev = previous eventChainDigest) and the production mirror entry storedEquals the last WAL entry"
                        : "WAL chain link mismatch or mirror does not equal the last WAL line: " + chainDetail,
                cm);

        // Local vs external stored-24 equality over surviving seqs.
        Map<String, Object> lm = new LinkedHashMap<>();
        boolean localExternalOk = false;
        long matched = 0;
        long mismatched = 0;
        if (dbLoaded && !walEntries.isEmpty()) {
            Map<Long, CanonicalStateDigest.AnchorCheckpoint> extBySeq = new TreeMap<>();
            for (var entry : walEntries) {
                extBySeq.put(entry.checkpoint().anchorSeq(), entry.checkpoint());
            }
            // Expected surviving set derived independently from raw seals.
            Set<Long> expectedSeqs = expectedSurvivingSeqsFromRaw();
            Set<Long> localSeqs = new TreeSet<>();
            for (var cp : localCheckpoints) {
                localSeqs.add(cp.anchorSeq());
                var remote = extBySeq.get(cp.anchorSeq());
                if (remote != null && cp.storedEquals(remote)) {
                    matched++;
                } else {
                    mismatched++;
                }
            }
            localExternalOk = mismatched == 0 && !localSeqs.isEmpty()
                    && (expectedSeqs == null || expectedSeqs.equals(localSeqs));
            lm.put("expectedSurvivingSeqs",
                    expectedSeqs == null ? "unparseable" : expectedSeqs.stream().map(String::valueOf).toList());
            lm.put("localSeqs", localSeqs.stream().map(String::valueOf).toList());
            lm.put("matched24Count", matched);
            lm.put("mismatched24Count", mismatched);
        } else {
            lm.put("note", "db or wal entries unavailable");
        }
        addCheck("LOCAL_EXTERNAL_24COL_MATCH", localExternalOk,
                localExternalOk ? "every local integrity_checkpoints row storedEquals the external WAL entry of the same seq, and the local seq set equals the seal-derived surviving interval set"
                        : "local/external stored-24 mismatch, or local seq set differs from the expected surviving intervals",
                lm);

        // Referenced snapshots independently.
        Map<String, Object> sm = new LinkedHashMap<>();
        boolean snapshotsOk = !walEntries.isEmpty();
        long snapProblems = 0;
        long snapChecked = 0;
        List<String> snapNotes = new ArrayList<>();
        if (!walEntries.isEmpty()) {
            Map<Long, Set<String>> shaByBase = new TreeMap<>();
            Map<Long, ExternalWalStore.WalEntry> entryBySeq = new HashMap<>();
            for (var entry : walEntries) {
                entryBySeq.put(entry.checkpoint().anchorSeq(), entry);
                shaByBase.computeIfAbsent(entry.inventoryBaseAnchorSeq(), k -> new HashSet<>())
                        .add(entry.inventorySnapshotManifestSha256());
            }
            for (Map.Entry<Long, Set<String>> e : shaByBase.entrySet()) {
                long base = e.getKey();
                snapChecked++;
                Path snapFile = store.snapshotPath(base);
                if (!Files.isRegularFile(snapFile, LinkOption.NOFOLLOW_LINKS)
                        || Files.isSymbolicLink(snapFile)) {
                    snapProblems++;
                    snapNotes.add("missing base=" + base);
                    continue;
                }
                String fileSha;
                try {
                    fileSha = sha256Hex(snapFile);
                } catch (IOException ex) {
                    snapProblems++;
                    snapNotes.add("unreadable base=" + base);
                    continue;
                }
                if (e.getValue().size() != 1 || !e.getValue().contains(fileSha)) {
                    snapProblems++;
                    snapNotes.add("file-sha-mismatch base=" + base);
                    continue;
                }
                try {
                    var snapshot = ExternalWalStore.parseSnapshotBytes(Files.readAllBytes(snapFile));
                    var issuing = entryBySeq.get(base);
                    boolean identityOk = issuing != null
                            && snapshot.anchorSeq() == base
                            && snapshot.restoreSetId().equals(issuing.checkpoint().restoreSetId())
                            && snapshot.restoreGen() == issuing.restoreGen()
                            && ExternalWalStore.snapshotManifestSha256(snapshot).equals(fileSha);
                    Map<IndependentEvidenceArea, String> digests =
                            ExternalWalStore.computeDigests(snapshot.records());
                    boolean digestsOk = issuing != null
                            && digests.get(IndependentEvidenceArea.CORE)
                                    .equals(issuing.checkpoint().coreIndependentDigest())
                            && digests.get(IndependentEvidenceArea.WORLD)
                                    .equals(issuing.checkpoint().worldIndependentDigest())
                            && digests.get(IndependentEvidenceArea.PLAYERS)
                                    .equals(issuing.checkpoint().playersIndependentDigest())
                            && digests.get(IndependentEvidenceArea.GATEWAY)
                                    .equals(issuing.checkpoint().gatewayIndependentDigest());
                    if (!identityOk || !digestsOk) {
                        snapProblems++;
                        snapNotes.add("identity-or-digest-mismatch base=" + base);
                    }
                } catch (RuntimeException ex) {
                    snapProblems++;
                    snapNotes.add("parse-failed base=" + base);
                }
            }
            snapshotsOk = snapProblems == 0 && snapChecked > 0;
        }
        sm.put("referencedBaseCount", snapChecked);
        sm.put("problems", snapNotes.stream().limit(20).toList());
        addCheck("REFERENCED_SNAPSHOTS_OK", snapshotsOk,
                snapshotsOk ? "every snapshot referenced by the WAL exists, its file SHA-256 equals the referencing entries' inventorySnapshotManifestSha256, and its parsed records recompute to the issuing entry's four independent digests"
                        : "a referenced snapshot is missing, sha-mismatched, or its records do not recompute to the issuing entry digests",
                sm);
    }

    private Set<Long> expectedSurvivingSeqsFromRaw() {
        if (walRawEntries.isEmpty()) {
            return null;
        }
        try {
            List<long[]> intervals = new ArrayList<>();
            long start = 1L;
            for (Map<String, Object> e : walRawEntries) {
                if ("RESTORE_SEAL".equals(stringField(e, "boundaryPhase"))) {
                    Long r = longField(e, "restoredFromLocalSeq");
                    Long s = longField(e, "anchorSeq");
                    if (r == null || s == null) {
                        return null;
                    }
                    intervals.add(new long[] {start, r});
                    start = s;
                }
            }
            Long maxSeq = longField(walRawEntries.get(walRawEntries.size() - 1), "anchorSeq");
            if (maxSeq == null) {
                return null;
            }
            intervals.add(new long[] {start, maxSeq});
            Set<Long> out = new TreeSet<>();
            for (long[] iv : intervals) {
                for (long seq = iv[0]; seq <= iv[1]; seq++) {
                    out.add(seq);
                }
            }
            return out;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    // ------------------------------------------------------------------ classifier

    private StartupClassificationReport runClassifier(Path dbCopy, Path anchor) {
        ExternalWalStore store = new ExternalWalStore(anchor);
        StartupClassifier classifier = StartupClassifier.withExpectedIdentity(
                store, "deploy-s3-paper-26.2-87", 1L);
        SqliteReadOnlyOpener.InspectionCopySet bound;
        try {
            bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                    "p2maint-verifier-cls-" + System.nanoTime(),
                    "gen-" + opts.getOrDefault("--run-id", "run"),
                    dbCopy, dbPathInAnchor(anchor));
        } catch (IOException ex) {
            throw new IllegalStateException("cannot bind inspection copy: " + ex.getMessage(), ex);
        }
        return classifier.classify(
                StartupClassifier.BlocksDbAccess.inspectionCopy(dbCopy, bound),
                StartupClassifier.Step4Inputs.allReadable());
    }

    private Path dbPathInAnchor(Path anchor) {
        // The bound set's sourceDbPath is only snapshot-compared across the
        // open; point it at the workdir DB for the main anchor, else null-ish
        // sibling convention is irrelevant because we pass dbPath() anyway.
        return dbPath();
    }

    private void runClassifierMain() {
        Map<String, Object> m = new LinkedHashMap<>();
        if (dbCopyPath == null || !Files.isRegularFile(dbCopyPath, LinkOption.NOFOLLOW_LINKS)) {
            classifierError = "no db copy available";
            m.put("ran", false);
            m.put("error", classifierError);
            addCheck("STARTUP_CLASSIFIER_RERUN", false,
                    "production StartupClassifier could not be re-run: " + classifierError, m);
            return;
        }
        try {
            classifierReport = runClassifier(dbCopyPath, anchorDir);
        } catch (Throwable ex) {
            classifierError = sanitizeStatic(ex.getMessage());
        }
        if (classifierReport == null) {
            m.put("ran", false);
            m.put("error", classifierError);
            addCheck("STARTUP_CLASSIFIER_RERUN", false,
                    "production StartupClassifier re-run threw: " + classifierError, m);
            return;
        }
        m.put("ran", true);
        m.put("primaryHaltCode", classifierReport.primaryHaltCode().name());
        m.put("haltCode", classifierReport.primaryHaltCode().haltCode());
        m.put("normalStart", classifierReport.isNormalStart());
        m.put("observedReasons", classifierReport.observedReasons().stream().limit(40).toList());
        m.put("unresolvedReconciliation",
                classifierReport.unresolvedReconciliation().stream().limit(40).toList());
        m.put("unobservableChecks",
                classifierReport.unobservableChecks().stream().limit(20).toList());
        addCheck("STARTUP_CLASSIFIER_RERUN", true,
                "production StartupClassifier re-run on the read-only DB copy + workdir external anchor completed (verdict asserted by the case-specific check)",
                m);
    }

    private boolean classifierIsNormal() {
        return classifierReport != null && classifierReport.isNormalStart();
    }

    private boolean classifierIsResidualOnly() {
        if (classifierReport == null) {
            return false;
        }
        if (classifierReport.primaryHaltCode() != HaltCode.RESIDUAL_UNFINISHED) {
            return false;
        }
        for (String reason : classifierReport.observedReasons()) {
            if (reason.contains("Step1a") || reason.contains("Step1b") || reason.contains("Step2")) {
                return false;
            }
        }
        return true;
    }

    private String classifierText() {
        if (classifierReport == null) {
            return "";
        }
        return String.join("\n", classifierReport.observedReasons()) + "\n"
                + String.join("\n", classifierReport.unresolvedReconciliation()) + "\n"
                + classifierReport.primaryHaltCode().haltCode();
    }

    // ------------------------------------------------------------------ DB helpers

    private AuditRow auditFor(String placement) {
        for (AuditRow a : audits) {
            if (a.placementId().equals(placement) && a.placementGen() == 1L) {
                return a;
            }
        }
        return null;
    }

    private List<FenceRow> fencesForResource(String resource) {
        List<FenceRow> out = new ArrayList<>();
        for (FenceRow f : fences) {
            if (f.resourceKey().equals(resource)) {
                out.add(f);
            }
        }
        return out;
    }

    private List<CanonicalStateDigest.AnchorCheckpoint> checkpointsFor(String boundaryId) {
        List<CanonicalStateDigest.AnchorCheckpoint> out = new ArrayList<>();
        for (var cp : localCheckpoints) {
            if (Objects.equals(cp.boundaryId(), boundaryId)) {
                out.add(cp);
            }
        }
        return out;
    }

    private CanonicalStateDigest.AnchorCheckpoint findCheckpoint(String boundaryId, String phase) {
        for (var cp : checkpointsFor(boundaryId)) {
            if (phase.equals(cp.boundaryPhase())) {
                return cp;
            }
        }
        return null;
    }

    private boolean checkpointPairOk(String boundaryId, String committedOutcome) {
        if (checkpointsFor(boundaryId).size() != 2) {
            return false;
        }
        var pre = findCheckpoint(boundaryId, "PRE_BOUNDARY");
        var committed = findCheckpoint(boundaryId, "COMMITTED_BOUNDARY");
        if (pre == null || committed == null) {
            return false;
        }
        return pre.boundaryStepSeq() == 1L && pre.boundaryOutcome() == null
                && "BREAK_SCRIPT".equals(pre.boundaryDomain())
                && committed.boundaryStepSeq() == pre.boundaryStepSeq() + 1L
                && Objects.equals(committedOutcome, committed.boundaryOutcome())
                && "BREAK_SCRIPT".equals(committed.boundaryDomain())
                && pre.anchorSeq() < committed.anchorSeq()
                && pre.canonicalStateDigest() != null
                && !pre.canonicalStateDigest().equals(committed.canonicalStateDigest());
    }

    private boolean anyDbTextContains(String needle) {
        for (AuditRow a : audits) {
            if (contains(a.scriptBoundaryId(), needle) || contains(a.reasonCode(), needle)
                    || contains(a.placementId(), needle)) {
                return true;
            }
        }
        for (FenceRow f : fences) {
            if (contains(f.fenceId(), needle) || contains(f.resourceKey(), needle)
                    || contains(f.boundBoundaryId(), needle)) {
                return true;
            }
        }
        for (var cp : localCheckpoints) {
            if (contains(cp.boundaryId(), needle) || contains(cp.boundaryRefId(), needle)) {
                return true;
            }
        }
        return false;
    }

    private boolean anyWalTextContains(String needle) {
        for (String line : walRawLines) {
            if (line.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean contains(String haystack, String needle) {
        return haystack != null && haystack.contains(needle);
    }

    private static String nvl(String s) {
        return s == null ? "<null>" : s;
    }

    private void addSeqSetCheck(String caseLabel, Set<Long> expected) {
        Set<Long> actual = new TreeSet<>();
        for (var cp : localCheckpoints) {
            actual.add(cp.anchorSeq());
        }
        boolean ok = actual.equals(expected);
        addCheck("CASE_" + caseLabel + "_LOCAL_CHECKPOINT_SET", ok,
                ok ? "local integrity_checkpoints seq set is exactly " + expected
                        : "local integrity_checkpoints seq set deviates from the exact expected set " + expected,
                obsOf("expectedSeqs", expected.stream().map(String::valueOf).toList(),
                        "actualSeqs", actual.stream().map(String::valueOf).toList()));
    }

    private Map<String, Object> obsOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    // ------------------------------------------------------------------ case specifics

    private void checkCaseSpecific() {
        if (!dbLoaded) {
            addCheck("CASE_SPECIFIC_DB_FACTS", false,
                    "case-specific DB facts cannot be verified because the DB copy did not load", Map.of());
            return;
        }
        switch (caseNorm) {
            case "P2M-01" -> case01();
            case "P2M-02" -> case02();
            case "P2M-03" -> case03();
            case "P2M-04" -> case04();
            case "P2M-05" -> case05();
            case "P2M-06" -> case06();
            case "P2M-07" -> case07();
            case "P2M-08" -> case08();
            case "P2M-09" -> case09();
            case "P2M-10" -> case10();
            default -> addCheck("CASE_SPECIFIC_DB_FACTS", false,
                    "unknown case id: cannot assert case-specific disk facts", Map.of("caseNorm", caseNorm));
        }
    }

    private void case01() {
        addSeqSetCheck("P2M01", Set.of(1L, 2L, 3L, 4L, 5L));
        AuditRow p1 = auditFor("p1");
        AuditRow p2 = auditFor("p2");
        String boundary = p1 == null ? null : p1.scriptBoundaryId();
        List<FenceRow> dropFences = fencesForResource("drop:p1:1");
        List<FenceRow> brkFences = fencesForResource("brk:p1:1");
        boolean p1Ok = p1 != null
                && "ABORTED_NO_REPLAY_PRE_EXEC".equals(p1.fireStatus())
                && boundary != null && boundary.startsWith("brk-maint-close:p1:1:")
                && p1.reasonCode() != null
                && p1.reasonCode().contains("prev_status=PENDING")
                && p1.reasonCode().contains("prev_script_boundary_id=NULL")
                && p1.reasonCode().contains("drop_status=")
                && p1.reasonCode().contains("|maintBatch=")
                && dropFences.size() == 1
                && "ACTIVE".equals(dropFences.get(0).fenceState())
                && dropFences.get(0).boundBoundaryId() != null
                && !dropFences.get(0).boundBoundaryId().isBlank()
                && brkFences.size() == 1
                && "COMMITTED_AWAITING_ANCHOR".equals(brkFences.get(0).fenceState())
                && boundary.equals(brkFences.get(0).boundBoundaryId());
        addCheck("CASE_P2M01_P1_BOUNDARY_AND_FENCES", p1Ok,
                p1Ok ? "p1 audit ABORTED_NO_REPLAY_PRE_EXEC on a new brk-maint-close:p1:1:<batch> boundary with maint reason stamps; old drop fence ACTIVE bound to the seeded drop id; new brk fence COMMITTED_AWAITING_ANCHOR bound to the new boundary"
                        : "p1 audit/fence facts deviate from the B1a close expectations",
                obsOf("p1Audit", p1 == null ? "missing" : p1.fireStatus() + "@" + boundary,
                        "p1Reason", p1 == null ? "" : sanitize(p1.reasonCode()),
                        "dropFences", dropFences.stream().map(FenceRow::fenceId).toList(),
                        "brkFences", brkFences.stream().map(f -> f.fenceId() + ":" + f.fenceState()).toList(),
                        "dropStatusP1", Objects.toString(dropStatusByPlacement.get("p1:1"), "missing")));
        boolean pairOk = boundary != null
                && checkpointPairOk(boundary, "MAINT_ABORTED_NO_REPLAY_PRE_EXEC");
        var pre = boundary == null ? null : findCheckpoint(boundary, "PRE_BOUNDARY");
        var com = boundary == null ? null : findCheckpoint(boundary, "COMMITTED_BOUNDARY");
        addCheck("CASE_P2M01_P1_TWO_PHASE_CHECKPOINTS", pairOk,
                pairOk ? "p1 boundary has PRE_BOUNDARY step1 (null outcome, BREAK_SCRIPT) then COMMITTED_BOUNDARY step2 outcome MAINT_ABORTED_NO_REPLAY_PRE_EXEC in the local DB (external copies proven by LOCAL_EXTERNAL_24COL_MATCH)"
                        : "p1 boundary PRE/COMMITTED checkpoint pair missing or malformed",
                obsOf("preSeq", pre == null ? "missing" : pre.anchorSeq(),
                        "committedSeq", com == null ? "missing" : com.anchorSeq()));
        boolean p2Ok = p2 != null
                && "ABORTED_NO_REPLAY_PRE_EXEC".equals(p2.fireStatus())
                && p2.scriptBoundaryId() != null
                && p2.scriptBoundaryId().startsWith("brk-maint-close:p2:1:")
                && checkpointPairOk(p2.scriptBoundaryId(), "MAINT_ABORTED_NO_REPLAY_PRE_EXEC")
                && fencesForResource("brk:p2:1").stream()
                        .noneMatch(f -> "ACTIVE".equals(f.fenceState()))
                && fencesForResource("drop:p2:1").stream()
                        .noneMatch(f -> "ACTIVE".equals(f.fenceState()))
                && fencesForResource("brk-reconcile:p2:1").stream()
                        .noneMatch(f -> "ACTIVE".equals(f.fenceState()));
        addCheck("CASE_P2M01_P2_CLEAN_VARIANT", p2Ok,
                p2Ok ? "clean p2 variant closed ABORTED with its own PRE/COMMITTED pair and no ACTIVE/residual p2 fence or audit blocking start"
                        : "clean p2 variant facts deviate (audit, checkpoint pair, or residual p2 fence)",
                obsOf("p2Audit", p2 == null ? "missing" : p2.fireStatus() + "@" + p2.scriptBoundaryId()));
        boolean clsOk = classifierIsResidualOnly() && classifierText().contains("fence-drop-p1");
        addCheck("CASE_P2M01_CLASSIFIER_STEP3_DROP_ONLY", clsOk,
                clsOk ? "StartupClassifier HALT-RESIDUAL-UNFINISHED solely from the preserved old drop fence (unresolved references fence-drop-p1); no Step1a/1b/2 reasons"
                        : "StartupClassifier verdict is not Step3-residual-only due to the old drop fence",
                obsOf("primaryHaltCode", classifierReport == null ? "none" : classifierReport.primaryHaltCode().name(),
                        "unresolved", classifierReport == null ? List.of()
                                : classifierReport.unresolvedReconciliation().stream().limit(20).toList()));
    }

    private void case02() {
        addSeqSetCheck("P2M02", Set.of(1L, 2L, 3L, 4L, 5L));
        AuditRow p1 = auditFor("p1");
        AuditRow p2 = auditFor("p2");
        List<FenceRow> reconcile = fencesForResource("brk-reconcile:p1:1");
        List<FenceRow> dropFences = fencesForResource("drop:p1:1");
        boolean p1Ok = p1 != null
                && "ABORTED_NO_REPLAY_PRE_EXEC".equals(p1.fireStatus())
                && "brk-close:p1:1:a1".equals(p1.scriptBoundaryId())
                && p1.reasonCode() != null && p1.reasonCode().contains("|maintBatch=")
                && reconcile.size() == 1
                && "COMMITTED_AWAITING_ANCHOR".equals(reconcile.get(0).fenceState())
                && "brk-close:p1:1:a1".equals(reconcile.get(0).boundBoundaryId())
                && dropFences.size() == 1 && "ACTIVE".equals(dropFences.get(0).fenceState());
        addCheck("CASE_P2M02_P1_INHERITED_CLOSE", p1Ok,
                p1Ok ? "p1 audit ABORTED on the inherited brk-close:p1:1:a1 with maint stamps; reconcile fence COMMITTED_AWAITING_ANCHOR; old drop fence still ACTIVE"
                        : "p1 B1b inherited close facts deviate",
                obsOf("p1Audit", p1 == null ? "missing" : p1.fireStatus() + "@" + p1.scriptBoundaryId(),
                        "p1Reason", p1 == null ? "" : sanitize(p1.reasonCode())));
        boolean pairOk = checkpointPairOk("brk-close:p1:1:a1", "MAINT_ABORTED_NO_REPLAY_PRE_EXEC");
        addCheck("CASE_P2M02_P1_TWO_PHASE", pairOk,
                pairOk ? "brk-close:p1:1:a1 has the seeded PRE step1 plus COMMITTED step2 outcome MAINT_ABORTED_NO_REPLAY_PRE_EXEC (BREAK_SCRIPT)"
                        : "brk-close:p1:1:a1 PRE/COMMITTED pair missing or malformed",
                obsOf("checkpointCountForBoundary",
                        (long) checkpointsFor("brk-close:p1:1:a1").size()));
        boolean noNew = !anyDbTextContains("brk-maint-close:p1:1:")
                && !anyWalTextContains("brk-maint-close:p1:1:");
        addCheck("CASE_P2M02_NO_NEW_BOUNDARY_ID", noNew,
                noNew ? "no new brk-maint-close:p1 boundary id was created anywhere (DB or WAL); the pre-existing brk-close id was inherited"
                        : "a new brk-maint-close:p1 boundary id appears despite B1b inheritance",
                obsOf("needleSearched", "brk-maint-close:p1:1:"));
        List<FenceRow> p2Reconcile = fencesForResource("brk-reconcile:p2:1");
        boolean p2Ok = p2 != null
                && "ABORTED_NO_REPLAY_PRE_EXEC".equals(p2.fireStatus())
                && p2.scriptBoundaryId() != null
                && p2.scriptBoundaryId().startsWith("brk-close:p2:1:")
                && checkpointPairOk(p2.scriptBoundaryId(), "MAINT_ABORTED_NO_REPLAY_PRE_EXEC")
                && p2Reconcile.size() == 1 && "ACTIVE".equals(p2Reconcile.get(0).fenceState());
        Set<String> boundaryIds02 = new TreeSet<>();
        for (var cp : localCheckpoints) {
            if (cp.anchorSeq() > 1L) {
                boundaryIds02.add(cp.boundaryId());
            }
        }
        boolean noOther02 = boundaryIds02.equals(
                Set.of("brk-close:p1:1:a1", "brk-close:p2:1:a1"));
        addCheck("CASE_P2M02_NO_OTHER_BOUNDARY_IDS", noOther02,
                noOther02 ? "post-seq1 checkpoint boundary ids are exactly brk-close:p1:1:a1 and brk-close:p2:1:a1 (2 rows each), no other boundary ids"
                        : "post-seq1 checkpoint boundary id set deviates from the two inherited brk-close ids",
                obsOf("boundaryIds", boundaryIds02.stream().toList()));
        addCheck("CASE_P2M02_P2_SCOPE_FALSE_FENCE_ACTIVE", p2Ok,
                p2Ok ? "p2 (release=false) audit terminated on its inherited brk-close id with its own PRE+COMMITTED pair (exactly 2 rows) while the reconcile fence stays ACTIVE (scope-outside maintenance does not release the fence)"
                        : "p2 scope-false variant facts deviate",
                obsOf("p2Audit", p2 == null ? "missing" : p2.fireStatus() + "@" + p2.scriptBoundaryId(),
                        "p2ReconcileState", p2Reconcile.isEmpty() ? "missing"
                                : p2Reconcile.get(0).fenceState()));
        boolean clsOk = classifierIsResidualOnly();
        addCheck("CASE_P2M02_CLASSIFIER_STEP3_ONLY", clsOk,
                clsOk ? "StartupClassifier HALT-RESIDUAL-UNFINISHED from residual fences only; no Step1a/1b/2 reasons"
                        : "StartupClassifier verdict is not Step3-residual-only",
                obsOf("primaryHaltCode", classifierReport == null ? "none" : classifierReport.primaryHaltCode().name(),
                        "unresolved", classifierReport == null ? List.of()
                                : classifierReport.unresolvedReconciliation().stream().limit(20).toList()));
    }

    private void case03() {
        addSeqSetCheck("P2M03", Set.of(1L, 2L, 3L));
        AuditRow p1 = auditFor("p1");
        List<FenceRow> brk = fencesForResource("brk:p1:1");
        boolean p1Ok = p1 != null
                && "ABORTED_NO_REPLAY_PRE_EXEC".equals(p1.fireStatus())
                && "brk-maint-close:p1:1:m0".equals(p1.scriptBoundaryId())
                && p1.reasonCode() != null
                && p1.reasonCode().contains("prev_script_boundary_id=brk-maint-close:p1:1:m0")
                && p1.reasonCode().contains("maintBatch=m1")
                && brk.size() == 1
                && "COMMITTED_AWAITING_ANCHOR".equals(brk.get(0).fenceState())
                && "brk-maint-close:p1:1:m0".equals(brk.get(0).boundBoundaryId());
        addCheck("CASE_P2M03_P1_SAME_ID_CLOSE", p1Ok,
                p1Ok ? "p1 audit ABORTED on the inherited brk-maint-close:p1:1:m0 with prev-id + maintBatch=m1 stamps; brk fence COMMITTED_AWAITING_ANCHOR bound to m0"
                        : "p1 B1c same-id close facts deviate",
                obsOf("p1Audit", p1 == null ? "missing" : p1.fireStatus() + "@" + p1.scriptBoundaryId(),
                        "p1Reason", p1 == null ? "" : sanitize(p1.reasonCode())));
        boolean pairOk = checkpointPairOk("brk-maint-close:p1:1:m0", "MAINT_ABORTED_NO_REPLAY_PRE_EXEC");
        addCheck("CASE_P2M03_TWO_PHASE", pairOk,
                pairOk ? "m0 boundary has seeded PRE step1 + COMMITTED step2 outcome MAINT_ABORTED_NO_REPLAY_PRE_EXEC (BREAK_SCRIPT)"
                        : "m0 PRE/COMMITTED pair missing or malformed",
                obsOf("checkpointCountForBoundary",
                        (long) checkpointsFor("brk-maint-close:p1:1:m0").size()));
        boolean noNew = !anyDbTextContains("brk-maint-close:p1:1:m1")
                && !anyWalTextContains("brk-maint-close:p1:1:m1");
        addCheck("CASE_P2M03_NO_NEW_ID_ANYWHERE", noNew,
                noNew ? "the would-be new id brk-maint-close:p1:1:m1 appears nowhere in DB tables/fences or the WAL"
                        : "the new id brk-maint-close:p1:1:m1 was created somewhere",
                obsOf("needleSearched", "brk-maint-close:p1:1:m1"));
        addCheck("CASE_P2M03_CLASSIFIER_NORMAL_START", classifierIsNormal(),
                classifierIsNormal() ? "StartupClassifier NORMAL_START after the B1c same-id close"
                        : "StartupClassifier is not NORMAL_START for the completed B1c case",
                obsOf("primaryHaltCode", classifierReport == null ? "none" : classifierReport.primaryHaltCode().name(),
                        "observedReasons", classifierReport == null ? List.of()
                                : classifierReport.observedReasons().stream().limit(20).toList()));
    }

    private void case04() {
        addSeqSetCheck("P2M04", Set.of(1L, 2L, 3L, 4L, 5L));
        AuditRow p1 = auditFor("p1");
        AuditRow p2 = auditFor("p2");
        List<FenceRow> brk1 = fencesForResource("brk:p1:1");
        boolean p1Ok = p1 != null
                && "ABORTED_NO_REPLAY_PRE_EXEC".equals(p1.fireStatus())
                && "brk-vm:p1:1:a1".equals(p1.scriptBoundaryId())
                && brk1.size() == 1
                && "COMMITTED_AWAITING_ANCHOR".equals(brk1.get(0).fenceState())
                && "brk-vm:p1:1:a1".equals(brk1.get(0).boundBoundaryId());
        addCheck("CASE_P2M04_P1_INHERITED_CLOSE", p1Ok,
                p1Ok ? "p1 audit ABORTED on inherited brk-vm:p1:1:a1; brk fence COMMITTED_AWAITING_ANCHOR bound to the same id"
                        : "p1 B2 inherited close facts deviate",
                obsOf("p1Audit", p1 == null ? "missing" : p1.fireStatus() + "@" + p1.scriptBoundaryId()));
        boolean pairOk = checkpointPairOk("brk-vm:p1:1:a1", "MAINT_ABORTED_NO_REPLAY_PRE_EXEC");
        addCheck("CASE_P2M04_P1_TWO_PHASE", pairOk,
                pairOk ? "brk-vm:p1:1:a1 has seeded PRE step1 + COMMITTED step2 MAINT_ABORTED_NO_REPLAY_PRE_EXEC"
                        : "brk-vm:p1:1:a1 PRE/COMMITTED pair missing or malformed",
                obsOf("checkpointCountForBoundary", (long) checkpointsFor("brk-vm:p1:1:a1").size()));
        Set<String> auditBoundaries = new TreeSet<>();
        for (AuditRow a : audits) {
            if (a.scriptBoundaryId() != null) {
                auditBoundaries.add(a.scriptBoundaryId());
            }
        }
        boolean noNew = auditBoundaries.stream().allMatch(b ->
                b.equals("brk-vm:p1:1:a1") || b.equals("brk-vm:p2:1:a1"))
                && checkpointsFor("brk-vm:p1:1:a1").stream()
                        .allMatch(cp -> cp.boundaryId().equals("brk-vm:p1:1:a1"));
        addCheck("CASE_P2M04_NO_NEW_BOUNDARY_ID", noNew,
                noNew ? "audit boundary ids are exactly the seeded brk-vm ids; no new boundary id was created for p1"
                        : "an unexpected audit boundary id exists",
                obsOf("auditBoundaryIds", auditBoundaries.stream().limit(20).toList()));
        List<FenceRow> brk2 = fencesForResource("brk:p2:1");
        boolean p2Ok = p2 != null
                && "ABORTED_NO_REPLAY_PRE_EXEC".equals(p2.fireStatus())
                && "brk-vm:p2:1:a1".equals(p2.scriptBoundaryId())
                && checkpointPairOk("brk-vm:p2:1:a1", "MAINT_ABORTED_NO_REPLAY_PRE_EXEC")
                && brk2.size() == 1 && "ACTIVE".equals(brk2.get(0).fenceState());
        addCheck("CASE_P2M04_P2_SCOPE_FALSE_FENCE_ACTIVE", p2Ok,
                p2Ok ? "p2 (release=false) audit terminated on brk-vm:p2:1:a1 with its own PRE+COMMITTED pair (exactly 2 rows) while its brk fence stays ACTIVE"
                        : "p2 scope-false variant facts deviate",
                obsOf("p2Audit", p2 == null ? "missing" : p2.fireStatus() + "@" + p2.scriptBoundaryId()));
        String p2FenceId = brk2.isEmpty() ? "" : brk2.get(0).fenceId();
        boolean clsOk = classifierIsResidualOnly()
                && (p2FenceId.isBlank() || classifierText().contains(p2FenceId));
        addCheck("CASE_P2M04_CLASSIFIER_P2_FENCE_RESIDUAL_ONLY", clsOk,
                clsOk ? "StartupClassifier HALT-RESIDUAL-UNFINISHED due solely to the still-ACTIVE p2 brk fence (p1 clean); no Step1a/1b/2 reasons"
                        : "StartupClassifier verdict is not the expected p2-fence-only Step3 residual",
                obsOf("primaryHaltCode", classifierReport == null ? "none" : classifierReport.primaryHaltCode().name(),
                        "p2FenceId", p2FenceId,
                        "unresolved", classifierReport == null ? List.of()
                                : classifierReport.unresolvedReconciliation().stream().limit(20).toList()));
    }

    private void case05() {
        addSeqSetCheck("P2M05", Set.of(1L, 2L, 3L));
        AuditRow p1 = auditFor("p1");
        List<FenceRow> brk = fencesForResource("brk:p1:1");
        boolean p1Ok = p1 != null
                && "UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY".equals(p1.fireStatus())
                && "brk-vm:p1:1:a1".equals(p1.scriptBoundaryId())
                && p1.reasonCode() != null && p1.reasonCode().contains("|maintBatch=")
                && brk.size() == 1 && "ACTIVE".equals(brk.get(0).fenceState())
                && "brk-vm:p1:1:a1".equals(brk.get(0).boundBoundaryId());
        addCheck("CASE_P2M05_P1_UNKNOWN_PARTIAL_FENCE_ACTIVE", p1Ok,
                p1Ok ? "p1 audit UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY on the inherited id with maint stamps; brk fence stays ACTIVE (never awaiting-anchor)"
                        : "p1 C-case facts deviate (status/id/reason/fence)",
                obsOf("p1Audit", p1 == null ? "missing" : p1.fireStatus() + "@" + p1.scriptBoundaryId(),
                        "p1Reason", p1 == null ? "" : sanitize(p1.reasonCode()),
                        "fenceState", brk.isEmpty() ? "missing" : brk.get(0).fenceState()));
        var pre = findCheckpoint("brk-vm:p1:1:a1", "PRE_BOUNDARY");
        var com = findCheckpoint("brk-vm:p1:1:a1", "COMMITTED_BOUNDARY");
        boolean pairOk = pre != null && com != null
                && pre.boundaryStepSeq() == 1L && pre.boundaryOutcome() == null
                && "BREAK_SCRIPT".equals(pre.boundaryDomain())
                && com.boundaryStepSeq() == pre.boundaryStepSeq() + 1L
                && "MAINT_UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY".equals(com.boundaryOutcome())
                && "BREAK_SCRIPT".equals(com.boundaryDomain())
                && pre.anchorSeq() < com.anchorSeq()
                && pre.canonicalStateDigest() != null
                && !pre.canonicalStateDigest().equals(com.canonicalStateDigest());
        addCheck("CASE_P2M05_TWO_PHASE_UNKNOWN", pairOk,
                pairOk ? "PRE step1 (earlier anchorSeq, pre-close canonical digest) + COMMITTED step(prevMax+1) outcome MAINT_UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY (later anchorSeq, different post-close canonical digest) recorded for brk-vm:p1:1:a1"
                        : "C-case PRE/COMMITTED pair missing or malformed",
                obsOf("preStep", pre == null ? "missing" : pre.boundaryStepSeq(),
                        "committedStep", com == null ? "missing" : com.boundaryStepSeq(),
                        "preSeq", pre == null ? "missing" : pre.anchorSeq(),
                        "committedSeq", com == null ? "missing" : com.anchorSeq(),
                        "canonicalDigestDiffers", pre != null && com != null
                                && pre.canonicalStateDigest() != null
                                && !pre.canonicalStateDigest().equals(com.canonicalStateDigest()),
                        "committedOutcome", com == null ? "" : Objects.toString(com.boundaryOutcome(), "")));
        String fenceId = brk.isEmpty() ? "" : brk.get(0).fenceId();
        boolean clsOk = classifierIsResidualOnly()
                && classifierText().contains("break_script_audit");
        addCheck("CASE_P2M05_CLASSIFIER_STEP3_UNRESOLVED", clsOk,
                clsOk ? "StartupClassifier HALT-RESIDUAL-UNFINISHED listing break_script_audit (and the ACTIVE fence) as unresolved; no Step1a/1b/2"
                        : "StartupClassifier verdict is not the expected Step3 unresolved halt mentioning break_script_audit",
                obsOf("primaryHaltCode", classifierReport == null ? "none" : classifierReport.primaryHaltCode().name(),
                        "fenceId", fenceId,
                        "unresolved", classifierReport == null ? List.of()
                                : classifierReport.unresolvedReconciliation().stream().limit(20).toList()));
        boolean deleteBlocked = unresolvedAuditCountForP1Def >= 1
                && brk.stream().anyMatch(f -> "ACTIVE".equals(f.fenceState()));
        long prodUnresolved = -1L;
        boolean prodBlocked = false;
        boolean prodCond5 = true;
        long prodUnresolvedBreakCount = -1L;
        String prodError = "";
        String defId = p1 != null && p1.blockDefId() != null && !p1.blockDefId().isBlank()
                ? p1.blockDefId() : "def1";
        try (Connection conn = openInspectionCopy(dbCopyPath)) {
            prodUnresolved = new JdbcBreakScriptAuditRepository()
                    .countUnresolvedForDef(conn, defId);
            var del = ShortFenceGate.checkLogicalDeleteSixConditions(
                    conn, defId, "del-op-p2m05", "del:p1:1:a1", null);
            prodCond5 = del.condition5NoUnresolvedBreakScripts();
            prodUnresolvedBreakCount = del.unresolvedBreakCount();
            prodBlocked = !del.allowed() && !prodCond5 && prodUnresolvedBreakCount >= 1;
        } catch (Exception ex) {
            prodError = sanitizeStatic(ex.getMessage());
        }
        boolean deleteOk = deleteBlocked && prodBlocked && prodUnresolved >= 1;
        addCheck("CASE_P2M05_LOGICAL_DELETE_STILL_BLOCKED", deleteOk,
                deleteOk ? "definition logical delete remains blocked: SQL unresolved count >=1, production JdbcBreakScriptAuditRepository.countUnresolvedForDef >= 1, production ShortFenceGate six-conditions check denied with condition5 false (unresolvedBreakCount>=1), and the related fence is still ACTIVE"
                        : "logical-delete blocking facts absent (SQL/production unresolved count, six-conditions condition5, or ACTIVE fence)",
                obsOf("unresolvedAuditCountForDef", unresolvedAuditCountForP1Def,
                        "productionCountUnresolvedForDef", prodUnresolved,
                        "productionSixConditionsBlocked", prodBlocked,
                        "productionCondition5", prodCond5,
                        "productionUnresolvedBreakCount", prodUnresolvedBreakCount,
                        "productionError", prodError,
                        "blockDefId", defId));
    }

    private void case06() {
        addSeqSetCheck("P2M06", Set.of(1L, 2L, 3L, 4L, 5L, 6L));
        AuditRow p1 = auditFor("p1");
        AuditRow p2 = auditFor("p2");
        AuditRow p3 = auditFor("p3");
        boolean p1Ok = p1 != null
                && "ABORTED_NO_REPLAY_PRE_EXEC".equals(p1.fireStatus())
                && "brk-maint-close:p1:1:m0".equals(p1.scriptBoundaryId())
                && p1.reasonCode() != null && p1.reasonCode().contains("maintBatch=m1")
                && checkpointPairOk("brk-maint-close:p1:1:m0", "MAINT_ABORTED_NO_REPLAY_PRE_EXEC")
                && !anyDbTextContains("brk-maint-close:p1:1:m1")
                && !anyWalTextContains("brk-maint-close:p1:1:m1");
        addCheck("CASE_P2M06_P1_CONTINUATION_SAME_ID", p1Ok,
                p1Ok ? "p1 B1c continuation closed on the same m0 id (PRE+COMMITTED pair) with maintBatch=m1 stamp; the m1 id was never created in DB or WAL"
                        : "p1 continuation facts deviate (must complete on m0, create no m1 id)",
                obsOf("p1Audit", p1 == null ? "missing" : p1.fireStatus() + "@" + p1.scriptBoundaryId()));
        var p2Pres = checkpointsFor("brk-maint-close:p2:1:m0");
        boolean p2Ok = p2 != null
                && "PENDING".equals(p2.fireStatus())
                && p2.scriptBoundaryId() == null
                && p2Pres.size() == 1
                && "PRE_BOUNDARY".equals(p2Pres.get(0).boundaryPhase())
                && p2Pres.get(0).boundaryStepSeq() == 1L
                && p2Pres.get(0).boundaryOutcome() == null
                && findCheckpoint("brk-maint-close:p2:1:m0", "COMMITTED_BOUNDARY") == null
                && !anyDbTextContains("brk-maint-close:p2:1:m1")
                && !anyWalTextContains("brk-maint-close:p2:1:m1");
        addCheck("CASE_P2M06_P2_NEW_ID_APPROVAL_REJECTED", p2Ok,
                p2Ok ? "p2 remains PENDING with NULL boundary and exactly one PRE-only row for brk-maint-close:p2:1:m0 (no COMMITTED); the new-id (m1) approval was rejected with zero writes and no m1 boundary/fence exists"
                        : "p2 was mutated by the rejected new-id approval (status/boundary/PRE-only row count)",
                obsOf("p2Audit", p2 == null ? "missing" : p2.fireStatus() + "@" + p2.scriptBoundaryId()));
        boolean p3Ok = p3 != null
                && "ABORTED_NO_REPLAY_PRE_EXEC".equals(p3.fireStatus())
                && p3.scriptBoundaryId() != null
                && p3.scriptBoundaryId().startsWith("brk-maint-close:p3:1:")
                && checkpointPairOk(p3.scriptBoundaryId(), "MAINT_ABORTED_NO_REPLAY_PRE_EXEC");
        addCheck("CASE_P2M06_P3_COMPLETED_B1A_TERMINAL", p3Ok,
                p3Ok ? "p3 B1a boundary completed terminally with its own PRE+COMMITTED pair; re-execution attempts created no extra rows (local/external counts proven equal by the common WAL checks)"
                        : "p3 completed-boundary facts deviate",
                obsOf("p3Audit", p3 == null ? "missing" : p3.fireStatus() + "@" + p3.scriptBoundaryId(),
                        "localCheckpointCount", (long) localCheckpoints.size(),
                        "walEntryCount", (long) walEntries.size()));
        boolean clsOk = classifierIsResidualOnly() && classifierText().contains("p2:1");
        addCheck("CASE_P2M06_CLASSIFIER_P2_RESIDUAL_ONLY", clsOk,
                clsOk ? "StartupClassifier HALT-RESIDUAL-UNFINISHED due only to the untouched p2 residual (pending audit/fence); no Step1a/1b/2"
                        : "StartupClassifier verdict is not the expected p2-residual-only Step3 halt",
                obsOf("primaryHaltCode", classifierReport == null ? "none" : classifierReport.primaryHaltCode().name(),
                        "unresolved", classifierReport == null ? List.of()
                                : classifierReport.unresolvedReconciliation().stream().limit(20).toList()));
    }

    private void case07() {
        addSeqSetCheck("P2M07", Set.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L));
        Map<String, String> expectedStatus = new LinkedHashMap<>();
        expectedStatus.put("p1", "PENDING");
        expectedStatus.put("p2", "PENDING");
        expectedStatus.put("p3", "PENDING");
        expectedStatus.put("p4", "BOUNDARY_RESERVED");
        expectedStatus.put("p5", "EXECUTING");
        expectedStatus.put("p6", "PENDING");
        expectedStatus.put("p7", "PENDING");
        expectedStatus.put("p8", "PENDING");
        expectedStatus.put("p9", "PENDING");
        Map<String, Object> statusObs = new LinkedHashMap<>();
        boolean statusesOk = true;
        for (Map.Entry<String, String> e : expectedStatus.entrySet()) {
            AuditRow a = auditFor(e.getKey());
            statusObs.put(e.getKey(), a == null ? "missing" : a.fireStatus());
            if (a == null || !e.getValue().equals(a.fireStatus())) {
                statusesOk = false;
            }
        }
        addCheck("CASE_P2M07_SEED_STATUSES_UNCHANGED", statusesOk,
                statusesOk ? "p1..p9 audits remain at their seeded fire statuses (p4 BOUNDARY_RESERVED, p5 EXECUTING, rest PENDING): every rejected close wrote zero rows"
                        : "a seeded audit status changed (or a placement is missing)",
                statusObs);
        Map<String, String> expectedBoundary = new LinkedHashMap<>();
        expectedBoundary.put("p1", "");
        expectedBoundary.put("p2", "");
        expectedBoundary.put("p3", "");
        expectedBoundary.put("p4", "brk-vm:p4:1:a1");
        expectedBoundary.put("p5", "brk-vm:p5:1:a1");
        expectedBoundary.put("p6", "");
        expectedBoundary.put("p7", "");
        expectedBoundary.put("p8", "");
        expectedBoundary.put("p9", "");
        boolean boundariesOk = true;
        boolean reasonsOk = true;
        Map<String, Object> bObs = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : expectedBoundary.entrySet()) {
            AuditRow a = auditFor(e.getKey());
            String actual = a == null || a.scriptBoundaryId() == null ? "" : a.scriptBoundaryId();
            bObs.put(e.getKey(), actual.isBlank() ? "(null)" : actual);
            if (!e.getValue().equals(actual)) {
                boundariesOk = false;
            }
            if (a != null && (a.reasonCode() == null || a.reasonCode().contains("|maintBatch=")
                    || a.reasonCode().contains("MAINT_"))) {
                reasonsOk = false;
            }
        }
        addCheck("CASE_P2M07_BOUNDARY_IDS_UNCHANGED", boundariesOk && reasonsOk,
                boundariesOk && reasonsOk
                        ? "script_boundary_id values remain the seeded ones (only p4/p5 carry their brk-vm ids) and no reason_code carries maintenance stamps: all rejections were zero-write"
                        : "a script_boundary_id or reason_code changed despite the rejections",
                bObs);
        boolean fencesOk = true;
        Map<String, Object> fObs = new LinkedHashMap<>();
        String[][] expectedFences = {
                {"brk-reconcile:p2:1"}, {"brk:p3:1"}, {"brk:p4:1"}, {"brk:p5:1"},
                {"brk:p8:1"}, {"brk-reconcile:p9:1"}};
        for (String[] ef : expectedFences) {
            List<FenceRow> fs = fencesForResource(ef[0]);
            boolean active = fs.stream().anyMatch(f -> "ACTIVE".equals(f.fenceState()));
            fObs.put(ef[0], fs.isEmpty() ? "missing" : fs.get(0).fenceState());
            if (!active) {
                fencesOk = false;
            }
        }
        addCheck("CASE_P2M07_SEEDED_FENCES_STILL_ACTIVE", fencesOk,
                fencesOk ? "every seeded blocking fence (p2 reconcile, p3/p4/p5/p8 brk, p9 reconcile) is still ACTIVE and untouched"
                        : "a seeded fence is missing or no longer ACTIVE",
                fObs);
        List<String> expectedFencesExact = List.of(
                        "fence:brk-close:p2:1:a1|brk-reconcile:p2:1|BREAK_SCRIPT|p2|<null>|OP_SHORT_TERM|brk-close:p2:1:a1|ACTIVE|0",
                        "fence:brk-maint-close:p3:1:m0|brk:p3:1|BREAK_SCRIPT|p3|<null>|OP_SHORT_TERM|brk-maint-close:p3:1:m0|ACTIVE|0",
                        "fence:brk-reconcile:p9:1:x|brk-reconcile:p9:1|BREAK_SCRIPT|p9|<null>|OP_SHORT_TERM|brk-reconcile:p9:1:x|ACTIVE|0",
                        "fence:brk-vm:p4:1:a1|brk:p4:1|BREAK_SCRIPT|p4|<null>|OP_SHORT_TERM|brk-vm:p4:1:a1|ACTIVE|0",
                        "fence:brk-vm:p5:1:a1|brk:p5:1|BREAK_SCRIPT|p5|<null>|OP_SHORT_TERM|brk-vm:p5:1:a1|ACTIVE|0",
                        "fence:brk:p8:1:x|brk:p8:1|BREAK_SCRIPT|p8|<null>|OP_SHORT_TERM|brk:p8:1:x|ACTIVE|0",
                        "fence:drp:p2:1:a1|drop:p2:1|DROP|p2|<null>|OP_SHORT_TERM|drp:p2:1:a1|ACTIVE|0")
                .stream().sorted().toList();
        List<String> actualFencesExact = fences.stream()
                .map(f -> String.join("|",
                        nvl(f.fenceId()), nvl(f.resourceKey()), nvl(f.ownerKind()), nvl(f.ownerId()),
                        f.orderId() == null ? "<null>" : f.orderId(), nvl(f.fenceKind()),
                        nvl(f.boundBoundaryId()), nvl(f.fenceState()), String.valueOf(f.stepGen())))
                .sorted().toList();
        boolean fenceSetExactOk = actualFencesExact.size() == 7
                && actualFencesExact.equals(expectedFencesExact);
        addCheck("CASE_P2M07_FENCE_SET_EXACT", fenceSetExactOk,
                fenceSetExactOk ? "operation_fences contains EXACTLY the 7 seeded rows (fence_id/resource_key/owner_kind/owner_id/order_id/fence_kind/bound_boundary_id/fence_state/step_gen), no extras, all ACTIVE OP_SHORT_TERM step_gen=0 with null order_id"
                        : "operation_fences deviates from the exact 7 seeded rows (extra, missing, or mutated fence fields)",
                obsOf("expectedFenceCount", 7L,
                        "actualFenceCount", (long) actualFencesExact.size(),
                        "expectedFences", expectedFencesExact,
                        "actualFences", actualFencesExact));
        Set<String> expectedPreIds = Set.of(
                "brk-close:p2:1:a1", "brk-maint-close:p3:1:m0", "brk-vm:p4:1:a1",
                "brk-vm:p5:1:a1", "brk-maint-close:p6:1:m0", "brk-close:p6:1:a1", "brk:p7:1:x");
        Set<String> actualPreIds = new TreeSet<>();
        boolean preShapeOk = true;
        boolean anyCommitted = false;
        for (var cp : localCheckpoints) {
            if (cp.anchorSeq() == 1L) {
                continue;
            }
            if ("COMMITTED_BOUNDARY".equals(cp.boundaryPhase())) {
                anyCommitted = true;
            }
            if ("PRE_BOUNDARY".equals(cp.boundaryPhase())) {
                actualPreIds.add(cp.boundaryId());
                if (cp.boundaryStepSeq() != 1L || cp.boundaryOutcome() != null
                        || !"BREAK_SCRIPT".equals(cp.boundaryDomain())) {
                    preShapeOk = false;
                }
            }
        }
        boolean preSetOk = actualPreIds.equals(expectedPreIds) && preShapeOk && !anyCommitted;
        addCheck("CASE_P2M07_PRE_SET_EXACT", preSetOk,
                preSetOk ? "post-seq1 checkpoints are exactly the 7 seeded PRE_BOUNDARY rows {brk-close:p2:1:a1, brk-maint-close:p3:1:m0, brk-vm:p4:1:a1, brk-vm:p5:1:a1, brk-maint-close:p6:1:m0, brk-close:p6:1:a1, brk:p7:1:x} (step1, null outcome, BREAK_SCRIPT) with no COMMITTED rows anywhere"
                        : "checkpoint PRE set/shape deviates from the exact seeded set, or a COMMITTED row exists",
                obsOf("expectedPreIds", expectedPreIds.stream().sorted().toList(),
                        "actualPreIds", actualPreIds.stream().toList(),
                        "anyCommitted", anyCommitted,
                        "preShapeOk", preShapeOk));
        boolean seededPresOk = findCheckpoint("brk-close:p2:1:a1", "PRE_BOUNDARY") != null
                && findCheckpoint("brk-maint-close:p3:1:m0", "PRE_BOUNDARY") != null
                && findCheckpoint("brk-vm:p4:1:a1", "PRE_BOUNDARY") != null
                && findCheckpoint("brk-vm:p5:1:a1", "PRE_BOUNDARY") != null;
        boolean clsOk = classifierIsResidualOnly();
        addCheck("CASE_P2M07_CLASSIFIER_STEP3_ONLY", seededPresOk && clsOk,
                seededPresOk && clsOk
                        ? "seeded PRE checkpoints for p2..p5 remain present with no COMMITTED additions, and StartupClassifier stops at Step3 residual only (no Step1a/1b/2)"
                        : "seeded PREs altered, or the classifier verdict is not Step3-residual-only",
                obsOf("primaryHaltCode", classifierReport == null ? "none" : classifierReport.primaryHaltCode().name(),
                        "seededPresPresent", seededPresOk));
        case07Reexecution();
    }

    /** No-op world port for verifier-side coordinator re-execution (classify only). */
    private static final class VerifierNoopWorld implements VmWorldPort {
        @Override public boolean isChunkLoaded(String w, int x, int z) { return false; }
        @Override public boolean isWithinWorldBorder(String w, double x, double z) { return false; }
        @Override public boolean isActorAliveOnline(String a) { return false; }
        @Override public boolean isDay(String w) { return false; }
        @Override public boolean isRedstonePowered(String w, int x, int y, int z) { return false; }
        @Override public boolean hasPlayerWithinRadius(String w, double x, double y, double z, int r) {
            return false;
        }
        @Override public TeleportSafetyEvidence probeTeleport(
                String actor, String actorWorld, TeleportDestination dest, double distance) {
            return new TeleportSafetyEvidence(actorWorld, dest.worldUuid(), dest.worldUuid(),
                    dest.x(), dest.y(), dest.z(), 0.0, false, false, false, false, false, false);
        }
        @Override public void sendMessage(String a, String m) { }
        @Override public void playSound(String w, double x, double y, double z, String s) { }
        @Override public void spawnParticle(String w, double x, double y, double z, String s) { }
        @Override public void applyEffect(String a, String e, int amp, int dur) { }
        @Override public void launchActor(String a, double speed) { }
        @Override public void teleportActor(String a, TeleportDestination d) { }
        @Override public void glowCell(String w, int x, int y, int z, int t) { }
        @Override public boolean requestBreakSelf(String w, int x, int y, int z, String a) {
            return false;
        }
    }

    /** No-op pulse port for verifier-side coordinator re-execution (classify only). */
    private static final class VerifierNoopPulse implements VmPulsePort {
        @Override public java.util.Optional<ActivePulse> findActivePulse(
                String w, int x, int y, int z, String pid, long gen) {
            return java.util.Optional.empty();
        }
        @Override public PulseResult requestStart(PulseRequest r) {
            return PulseResult.rejected(PulseOutcome.REJECTED_CONFLICT, "verifier-noop-port");
        }
        @Override public PulseResult requestExtend(PulseRequest r) {
            return PulseResult.rejected(PulseOutcome.REJECTED_CONFLICT, "verifier-noop-port");
        }
        @Override public PulseResult requestRestore(PulseRequest r) {
            return PulseResult.rejected(PulseOutcome.REJECTED_CONFLICT, "verifier-noop-port");
        }
    }

    private void case07Reexecution() {
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        boolean classifyOk = true;
        String error = "";
        try {
            Path dir = workDir.resolve("verifier-tmp/case07-reexec");
            Files.createDirectories(dir);
            Path copyDb = dir.resolve("blocks.db");
            copyDbSet(dbPath(), copyDb);
            try (BlocksDatabase db = BlocksDatabase.open(copyDb)) {
                OnBreakScriptCoordinator coordinator = new OnBreakScriptCoordinator(
                        db, new JdbcBreakScriptAuditRepository(db),
                        new BlockScriptVm(new VerifierNoopWorld(), new VerifierNoopPulse()));
                Connection conn = db.connection();
                for (String placement : List.of("p6", "p7", "p8", "p9")) {
                    var rc = coordinator.classifyResidual(conn, placement, 1L);
                    kinds.put(placement, rc.caseKind().name());
                    if (rc.caseKind() != OnBreakScriptCoordinator.QuiescentCase.BLOCKED) {
                        classifyOk = false;
                    }
                }
            }
        } catch (Exception ex) {
            classifyOk = false;
            error = sanitizeStatic(ex.getMessage());
        }
        boolean blankRejected = approvalRejected("", 1L);
        boolean colonRejected = approvalRejected("m:1", 1L);
        boolean genRejected = approvalRejected("m1", 0L);
        boolean ok = classifyOk && blankRejected && colonRejected && genRejected;
        m.put("classifyKinds", kinds);
        m.put("blankMaintBatchRejected", blankRejected);
        m.put("colonMaintBatchRejected", colonRejected);
        m.put("genZeroRejected", genRejected);
        m.put("error", error);
        addCheck("CASE_P2M07_REEXECUTION_CLASSIFY_AND_APPROVAL", ok,
                ok ? "independent re-execution on a fresh DB copy: production classifyResidual returns BLOCKED for p6..p9, and QuiescentApproval rejects blank/colon maintBatchId and gen<1 with IllegalArgumentException"
                        : "verifier re-execution deviates (classifyResidual kinds, approval validation, or an exception)",
                m);
    }

    private static boolean approvalRejected(String maintBatchId, long gen) {
        try {
            new OnBreakScriptCoordinator.QuiescentApproval("p1", gen, maintBatchId, null, true);
            return false;
        } catch (IllegalArgumentException ex) {
            return true;
        }
    }

    private void case08() {
        boolean walCountOk = walRawEntries.size() == 7;
        List<Long> seqs = new ArrayList<>();
        for (Map<String, Object> e : walRawEntries) {
            Long s = longField(e, "anchorSeq");
            seqs.add(s == null ? -1L : s);
        }
        addCheck("CASE_P2M08_WAL_SEVEN_LINES", walCountOk && seqs.equals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L)),
                walCountOk ? "final WAL has exactly 7 lines with anchorSeq 1..7"
                        : "final WAL line count/seqs deviate from 7 lines 1..7",
                obsOf("walLineCount", (long) walRawLines.size(),
                        "anchorSeqs", seqs.stream().map(String::valueOf).toList()));
        Map<String, Object> seal4 = rawBySeq(4L);
        Map<String, Object> seal6 = rawBySeq(6L);
        Map<String, Object> row3 = rawBySeq(3L);
        Map<String, Object> row5 = rawBySeq(5L);
        boolean seal4Ok = seal4 != null
                && "RESTORE_SEAL".equals(stringField(seal4, "boundaryPhase"))
                && Objects.equals(longField(seal4, "restoreGen"), 1L)
                && "maint-restored-1".equals(stringField(seal4, "restoreSetId"))
                && row3 != null && Objects.equals(stringField(seal4, "supersedesRestoreSetId"),
                        stringField(row3, "restoreSetId"))
                && Objects.equals(longField(seal4, "supersedesAnchorSeq"), 3L)
                && Objects.equals(longField(seal4, "restoredFromLocalSeq"), 2L);
        addCheck("CASE_P2M08_SEAL1_FIELDS", seal4Ok,
                seal4Ok ? "seq4 RESTORE_SEAL: restoreGen=1, set maint-restored-1, supersedes the seq3 row's restoreSetId at anchorSeq 3, restoredFromLocalSeq=2"
                        : "seq4 seal fields deviate from the first RESTORE_SEAL expectations",
                obsOf("boundaryPhase", seal4 == null ? "missing" : Objects.toString(stringField(seal4, "boundaryPhase"), ""),
                        "restoreGen", seal4 == null ? "missing" : longField(seal4, "restoreGen"),
                        "restoreSetId", seal4 == null ? "" : Objects.toString(stringField(seal4, "restoreSetId"), ""),
                        "supersedesRestoreSetId", seal4 == null ? "" : Objects.toString(stringField(seal4, "supersedesRestoreSetId"), ""),
                        "supersedesAnchorSeq", seal4 == null ? "missing" : longField(seal4, "supersedesAnchorSeq"),
                        "restoredFromLocalSeq", seal4 == null ? "missing" : longField(seal4, "restoredFromLocalSeq")));
        boolean seal6Ok = seal6 != null
                && "RESTORE_SEAL".equals(stringField(seal6, "boundaryPhase"))
                && Objects.equals(longField(seal6, "restoreGen"), 2L)
                && "maint-restored-2".equals(stringField(seal6, "restoreSetId"))
                && row5 != null && Objects.equals(stringField(seal6, "supersedesRestoreSetId"),
                        stringField(row5, "restoreSetId"))
                && Objects.equals(longField(seal6, "supersedesAnchorSeq"), 5L)
                && Objects.equals(longField(seal6, "restoredFromLocalSeq"), 4L);
        addCheck("CASE_P2M08_SEAL2_FIELDS", seal6Ok,
                seal6Ok ? "seq6 RESTORE_SEAL: restoreGen=2, set maint-restored-2, supersedes the seq5 row's restoreSetId at anchorSeq 5, restoredFromLocalSeq=4 (s1<=r2<=s2-1)"
                        : "seq6 seal fields deviate from the second RESTORE_SEAL expectations",
                obsOf("boundaryPhase", seal6 == null ? "missing" : Objects.toString(stringField(seal6, "boundaryPhase"), ""),
                        "restoreGen", seal6 == null ? "missing" : longField(seal6, "restoreGen"),
                        "restoreSetId", seal6 == null ? "" : Objects.toString(stringField(seal6, "restoreSetId"), ""),
                        "supersedesRestoreSetId", seal6 == null ? "" : Objects.toString(stringField(seal6, "supersedesRestoreSetId"), ""),
                        "supersedesAnchorSeq", seal6 == null ? "missing" : longField(seal6, "supersedesAnchorSeq"),
                        "restoredFromLocalSeq", seal6 == null ? "missing" : longField(seal6, "restoredFromLocalSeq")));
        Set<Long> localSeqs = new TreeSet<>();
        for (var cp : localCheckpoints) {
            localSeqs.add(cp.anchorSeq());
        }
        boolean localOk = localSeqs.equals(Set.of(1L, 2L, 4L, 6L, 7L));
        addCheck("CASE_P2M08_LOCAL_SURVIVING_SEQS", localOk,
                localOk ? "local integrity_checkpoints seqs are exactly {1,2,4,6,7} (discarded intervals [3..3] and [5..5] removed)"
                        : "local checkpoint seq set deviates from {1,2,4,6,7}",
                obsOf("localSeqs", localSeqs.stream().map(String::valueOf).toList()));
        boolean bindingsOk = true;
        List<String> bindingNotes = new ArrayList<>();
        for (Map<String, Object> seal : List.of(seal4, seal6)) {
            if (seal == null) {
                bindingsOk = false;
                continue;
            }
            String setId = stringField(seal, "restoreSetId");
            String manifestSha = stringField(seal, "restoreManifestSha256");
            Long seq = longField(seal, "anchorSeq");
            Path manifest = anchorDir.resolve("restore-manifest-" + setId + ".json");
            Path snapshot = anchorDir.resolve("inventory-snapshots/anchor-" + seq + ".json");
            if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(manifest)) {
                bindingsOk = false;
                bindingNotes.add("manifest missing " + setId);
            } else if (!shaOrEmpty(manifest).equals(manifestSha)) {
                bindingsOk = false;
                bindingNotes.add("manifest sha mismatch " + setId);
            }
            if (!Files.isRegularFile(snapshot, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(snapshot)) {
                bindingsOk = false;
                bindingNotes.add("snapshot missing seq=" + seq);
            } else if (!shaOrEmpty(snapshot).equals(stringField(seal, "inventorySnapshotManifestSha256"))) {
                bindingsOk = false;
                bindingNotes.add("snapshot sha mismatch seq=" + seq);
            }
        }
        addCheck("CASE_P2M08_MANIFEST_SNAPSHOT_BINDINGS", bindingsOk,
                bindingsOk ? "restore-manifest-maint-restored-1/2.json exist and hash to the seals' restoreManifestSha256; anchor-4/anchor-6 snapshots exist and hash to the issuing rows' inventorySnapshotManifestSha256"
                        : "a seal manifest or snapshot is missing or sha-mismatched",
                obsOf("problems", bindingNotes));
        Map<String, Object> row5x = rawBySeq(5L);
        Map<String, Object> row7x = rawBySeq(7L);
        String snap4Sha = shaOrEmpty(anchorDir.resolve("inventory-snapshots/anchor-4.json"));
        String snap6Sha = shaOrEmpty(anchorDir.resolve("inventory-snapshots/anchor-6.json"));
        boolean baseRefsOk = row5x != null && row7x != null
                && Objects.equals(longField(row5x, "inventoryBaseAnchorSeq"), 4L)
                && snap4Sha.equals(stringField(row5x, "inventorySnapshotManifestSha256"))
                && Objects.equals(longField(row7x, "inventoryBaseAnchorSeq"), 6L)
                && snap6Sha.equals(stringField(row7x, "inventorySnapshotManifestSha256"));
        addCheck("CASE_P2M08_POST_SEAL_BASE_REFERENCES", baseRefsOk,
                baseRefsOk ? "post-seal rows reference the issuing seal snapshots: seq5 inventoryBaseAnchorSeq=4 with SHA of anchor-4.json; seq7 inventoryBaseAnchorSeq=6 with SHA of anchor-6.json"
                        : "post-seal inventory base references deviate (seq5->4 / seq7->6 snapshot SHAs)",
                obsOf("seq5Base", row5x == null ? "missing" : longField(row5x, "inventoryBaseAnchorSeq"),
                        "seq5SnapshotShaMatches", row5x != null
                                && snap4Sha.equals(stringField(row5x, "inventorySnapshotManifestSha256")),
                        "seq7Base", row7x == null ? "missing" : longField(row7x, "inventoryBaseAnchorSeq"),
                        "seq7SnapshotShaMatches", row7x != null
                                && snap6Sha.equals(stringField(row7x, "inventorySnapshotManifestSha256"))));
        addCheck("CASE_P2M08_CLASSIFIER_NORMAL_START", classifierIsNormal(),
                classifierIsNormal() ? "StartupClassifier NORMAL_START on the multi-seal final state (maxLocal 7 > last seal 6)"
                        : "StartupClassifier is not NORMAL_START for the multi-seal case",
                obsOf("primaryHaltCode", classifierReport == null ? "none" : classifierReport.primaryHaltCode().name(),
                        "observedReasons", classifierReport == null ? List.of()
                                : classifierReport.observedReasons().stream().limit(20).toList()));
    }

    private Map<String, Object> rawBySeq(long seq) {
        for (Map<String, Object> e : walRawEntries) {
            if (Objects.equals(longField(e, "anchorSeq"), seq)) {
                return e;
            }
        }
        return null;
    }

    private void checkInspectionCopyByteEqual(String checkId) {
        Path inspectionCopy = workDir.resolve("inspection/blocks-inspection-copy.db");
        String inspectionSha = shaOrEmpty(inspectionCopy);
        String liveSha = shaOrEmpty(dbPath());
        boolean present = Files.isRegularFile(inspectionCopy, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(inspectionCopy);
        boolean ok = present && !inspectionSha.isEmpty() && inspectionSha.equals(liveSha);
        addCheck(checkId, ok,
                ok ? "inspection/blocks-inspection-copy.db is byte-identical to blocks-db/blocks.db after the run (SHA-256 equal)"
                        : "inspection copy missing/symlink or its SHA-256 differs from the live blocks.db SHA-256",
                obsOf("inspectionCopySha256", inspectionSha,
                        "liveBlocksDbSha256", liveSha,
                        "byteEqual", ok));
    }

    private void case09() {
        checkInspectionCopyByteEqual("CASE_P2M09_INSPECTION_COPY_BYTE_EQUAL");
        Map<String, Object> seal2 = rawBySeq(2L);
        boolean sealOk = walRawEntries.size() == 2 && seal2 != null
                && "RESTORE_SEAL".equals(stringField(seal2, "boundaryPhase"))
                && Objects.equals(longField(seal2, "restoreGen"), 1L)
                && "maint-restored-1".equals(stringField(seal2, "restoreSetId"))
                && EXPECTED_SEALED_RESTORE_SET_ID.equals(stringField(seal2, "supersedesRestoreSetId"))
                && Objects.equals(longField(seal2, "supersedesAnchorSeq"), 1L)
                && Objects.equals(longField(seal2, "restoredFromLocalSeq"), 1L);
        addCheck("CASE_P2M09_SEAL1_RECORDED", sealOk,
                sealOk ? "WAL has 2 lines; seq2 is RESTORE_SEAL restoreGen=1 set maint-restored-1 superseding the sealed baseline at anchorSeq 1, restoredFromLocalSeq=1"
                        : "seq2 RESTORE_SEAL fields deviate",
                obsOf("walLineCount", (long) walRawLines.size(),
                        "restoreSetId", seal2 == null ? "" : Objects.toString(stringField(seal2, "restoreSetId"), ""),
                        "supersedesRestoreSetId", seal2 == null ? "" : Objects.toString(stringField(seal2, "supersedesRestoreSetId"), ""),
                        "restoredFromLocalSeq", seal2 == null ? "missing" : longField(seal2, "restoredFromLocalSeq")));
        boolean bindingsOk = false;
        if (seal2 != null) {
            Path manifest = anchorDir.resolve("restore-manifest-maint-restored-1.json");
            Path snapshot = anchorDir.resolve("inventory-snapshots/anchor-2.json");
            bindingsOk = Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)
                    && shaOrEmpty(manifest).equals(stringField(seal2, "restoreManifestSha256"))
                    && Files.isRegularFile(snapshot, LinkOption.NOFOLLOW_LINKS)
                    && shaOrEmpty(snapshot).equals(stringField(seal2, "inventorySnapshotManifestSha256"));
        }
        addCheck("CASE_P2M09_MANIFEST_SNAPSHOT_BINDINGS", bindingsOk,
                bindingsOk ? "restore-manifest-maint-restored-1.json and anchor-2 snapshot exist and hash to the seq2 seal fields"
                        : "seq2 seal manifest/snapshot missing or sha-mismatched",
                obsOf("manifestPresent", Files.isRegularFile(
                                anchorDir.resolve("restore-manifest-maint-restored-1.json"),
                                LinkOption.NOFOLLOW_LINKS),
                        "snapshotPresent", Files.isRegularFile(
                                anchorDir.resolve("inventory-snapshots/anchor-2.json"),
                                LinkOption.NOFOLLOW_LINKS)));
        Set<Long> localSeqs = new TreeSet<>();
        for (var cp : localCheckpoints) {
            localSeqs.add(cp.anchorSeq());
        }
        boolean localOk = localSeqs.equals(Set.of(1L, 2L));
        addCheck("CASE_P2M09_LOCAL_SEQS", localOk,
                localOk ? "local checkpoint seqs are exactly {1,2}"
                        : "local checkpoint seqs deviate from {1,2}",
                obsOf("localSeqs", localSeqs.stream().map(String::valueOf).toList()));
        addCheck("CASE_P2M09_CLASSIFIER_NORMAL_START", classifierIsNormal(),
                classifierIsNormal() ? "offline StartupClassifier NORMAL_START on the restored state (staleness is a preflight-proof property, not a classifier halt)"
                        : "StartupClassifier is not NORMAL_START offline for P2M-09",
                obsOf("primaryHaltCode", classifierReport == null ? "none" : classifierReport.primaryHaltCode().name()));
        Long currentGen = null;
        try {
            currentGen = new ExternalWalStore(anchorDir).currentRestoreGen();
        } catch (Exception ignored) {
            currentGen = null;
        }
        Map<String, Object> workProof = readJsonObjectOrNull(
                workFile("p1-preflight-proof.json"), "p1-proof-workdir-09");
        Long issuedGen = workProof == null ? null : longField(workProof, "issuedRestoreGen");
        Long minValid = workProof == null ? null : longField(workProof, "minValidRestoreAnchorSeq");
        String issuedSet = workProof == null ? null : stringField(workProof, "issuedRestoreSetId");
        Long latestSealSeq = null;
        String latestSealSetId = "";
        for (Map<String, Object> e : walRawEntries) {
            if ("RESTORE_SEAL".equals(stringField(e, "boundaryPhase"))) {
                Long seq = longField(e, "anchorSeq");
                if (seq != null && (latestSealSeq == null || seq > latestSealSeq)) {
                    latestSealSeq = seq;
                    latestSealSetId = Objects.toString(stringField(e, "restoreSetId"), "");
                }
            }
        }
        boolean staleOk = Objects.equals(issuedGen, 0L) && Objects.equals(minValid, 0L)
                && Objects.equals(currentGen, 1L)
                && issuedGen != null && currentGen != null && issuedGen.longValue() != currentGen.longValue()
                && minValid != null && latestSealSeq != null
                && minValid.longValue() < latestSealSeq.longValue()
                && "maint-restored-1".equals(latestSealSetId)
                && !latestSealSetId.equals(Objects.toString(issuedSet, ""));
        addCheck("CASE_P2M09_STALE_PROOF_MISMATCH", staleOk,
                staleOk ? "unchanged proof (issuedRestoreGen=0, minValidRestoreAnchorSeq=0, issuedRestoreSetId=" + issuedSet
                                + ") is stale after the seal: issuedRestoreGen != currentRestoreGen=1, minValidRestoreAnchorSeq < latest seal seq, and issuedRestoreSetId != latest restoreSetId maint-restored-1"
                        : "proof generation fields do not exhibit the expected staleness (issuedGen vs currentGen, minValid vs latest seal seq, issued set vs latest restore set)",
                obsOf("issuedRestoreGen", issuedGen == null ? "missing" : issuedGen,
                        "minValidRestoreAnchorSeq", minValid == null ? "missing" : minValid,
                        "issuedRestoreSetId", Objects.toString(issuedSet, ""),
                        "currentRestoreGen", currentGen == null ? "unavailable" : currentGen,
                        "latestRestoreSealSeq", latestSealSeq == null ? "missing" : latestSealSeq,
                        "latestRestoreSetId", latestSealSetId,
                        "proofSha256", shaOrEmpty(workFile("p1-preflight-proof.json"))));
    }

    private void case10() {
        checkInspectionCopyByteEqual("CASE_P2M10_INSPECTION_COPY_BYTE_EQUAL");
        boolean walOk = walRawEntries.size() == 1 && rawBySeq(1L) != null
                && "INIT_EMPTY".equals(stringField(rawBySeq(1L), "boundaryPhase"))
                && Objects.equals(longField(rawBySeq(1L), "restoreGen"), 0L)
                && EXPECTED_SEALED_RESTORE_SET_ID.equals(stringField(rawBySeq(1L), "restoreSetId"));
        addCheck("CASE_P2M10_WAL_UNCHANGED_INIT_ONLY", walOk,
                walOk ? "external WAL is the single untouched seq1 INIT_EMPTY row (restoreGen=0, sealed baseline set)"
                        : "external WAL deviates from the single INIT_EMPTY seq1 control state",
                obsOf("walLineCount", (long) walRawLines.size(),
                        "phase", rawBySeq(1L) == null ? "missing"
                                : Objects.toString(stringField(rawBySeq(1L), "boundaryPhase"), "")));
        Set<Long> localSeqs = new TreeSet<>();
        for (var cp : localCheckpoints) {
            localSeqs.add(cp.anchorSeq());
        }
        boolean localOk = localSeqs.equals(Set.of(1L));
        addCheck("CASE_P2M10_LOCAL_SEQ1_ONLY", localOk,
                localOk ? "local checkpoints are exactly {1}"
                        : "local checkpoint seqs deviate from {1}",
                obsOf("localSeqs", localSeqs.stream().map(String::valueOf).toList()));
        Long currentGen = null;
        try {
            currentGen = new ExternalWalStore(anchorDir).currentRestoreGen();
        } catch (Exception ignored) {
            currentGen = null;
        }
        Map<String, Object> workProof = readJsonObjectOrNull(
                workFile("p1-preflight-proof.json"), "p1-proof-workdir-10");
        Long issuedGen = workProof == null ? null : longField(workProof, "issuedRestoreGen");
        Long minValid = workProof == null ? null : longField(workProof, "minValidRestoreAnchorSeq");
        long restoreSealCount = walRawEntries.stream()
                .filter(e -> "RESTORE_SEAL".equals(stringField(e, "boundaryPhase"))).count();
        boolean proofOk = Objects.equals(issuedGen, 0L) && Objects.equals(minValid, 0L)
                && Objects.equals(currentGen, 0L) && restoreSealCount == 0;
        addCheck("CASE_P2M10_PROOF_FIELDS_MATCH_V0", proofOk,
                proofOk ? "proof issuedRestoreGen=0/minValidRestoreAnchorSeq=0 match currentRestoreGen=0 and the WAL carries no RESTORE_SEAL rows: the same proof file remains valid in the control case"
                        : "proof generation fields do not match the v0 control expectation, or restore seals exist",
                obsOf("issuedRestoreGen", issuedGen == null ? "missing" : issuedGen,
                        "minValidRestoreAnchorSeq", minValid == null ? "missing" : minValid,
                        "currentRestoreGen", currentGen == null ? "unavailable" : currentGen,
                        "restoreSealCount", restoreSealCount));
        addCheck("CASE_P2M10_CLASSIFIER_NORMAL_START", classifierIsNormal(),
                classifierIsNormal() ? "StartupClassifier NORMAL_START on the untouched B1 control state"
                        : "StartupClassifier is not NORMAL_START for the P2M-10 control case",
                obsOf("primaryHaltCode", classifierReport == null ? "none" : classifierReport.primaryHaltCode().name()));
    }

    // ------------------------------------------------------------------ paper logs

    private void checkPaperLogs() {
        Path outLog = workFile("paper.out.log");
        Path errLog = workFile("paper.err.log");
        String outText = readTextOrNull(outLog);
        String errText = readTextOrNull(errLog);
        if (!isPaperCase()) {
            boolean outAbsent = !Files.exists(outLog, LinkOption.NOFOLLOW_LINKS);
            boolean errAbsent = !Files.exists(errLog, LinkOption.NOFOLLOW_LINKS);
            boolean latestAbsent = !Files.exists(workFile("paper-latest.log"), LinkOption.NOFOLLOW_LINKS);
            boolean logsLatestAbsent = !Files.exists(workDir.resolve("logs/latest.log"),
                    LinkOption.NOFOLLOW_LINKS);
            boolean allAbsent = outAbsent && errAbsent && latestAbsent && logsLatestAbsent;
            addCheck("PAPER_LOGS_OFFLINE_ABSENT", allAbsent,
                    allAbsent ? "offline case: no Paper was started and logs/latest.log, paper.out.log, paper.err.log and paper-latest.log are all absent"
                            : "offline case unexpectedly produced a Paper log file (all four log paths must be absent)",
                    obsOf("paperOutPresent", !outAbsent,
                            "paperErrPresent", !errAbsent,
                            "paperLatestPresent", !latestAbsent,
                            "logsLatestPresent", !logsLatestAbsent));
            return;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        String combined = (outText == null ? "" : outText) + "\n" + (errText == null ? "" : errText);
        List<Long> passedRanks = gatePassedRanksInOrder(combined);
        m.put("gatePassedRanksInOrder", passedRanks.stream().map(String::valueOf).toList());
        m.put("outLogPresent", outText != null && !outText.isBlank());
        m.put("errLogPresent", errText != null && !errText.isBlank());
        boolean outOk = outText != null;
        boolean outSequenceOk = outText != null && paperGateSequenceOk(outText);
        m.put("outLogSequenceOk", outSequenceOk);
        m.put("paperLatestPresent", Files.exists(workFile("paper-latest.log"), LinkOption.NOFOLLOW_LINKS));
        m.put("logsLatestPresent", Files.exists(workDir.resolve("logs/latest.log"), LinkOption.NOFOLLOW_LINKS));
        List<String> fatalFound = PAPER_FATAL_PATTERNS.stream()
                .filter(combined::contains).toList();
        boolean fatalOk = fatalFound.isEmpty();
        m.put("fatalPatternsFound", fatalFound);
        boolean stopOk = combined.contains("Stopping server") || combined.contains("Stopping the server");
        m.put("cleanStopLinePresent", stopOk);
        m.put("fatalStackMarkersPresent",
                combined.contains("Exception in thread") || combined.contains("FATAL"));
        if ("P2M-09".equals(caseNorm)) {
            int idxFail = combined.indexOf("GATE_FAILED rank=6");
            boolean orderOk = passedRanks.equals(List.of(1L, 2L, 3L, 4L, 5L));
            boolean positionsOk = orderOk
                    && combined.indexOf("GATE_PASSED rank=1") < combined.indexOf("GATE_PASSED rank=2")
                    && combined.indexOf("GATE_PASSED rank=2") < combined.indexOf("GATE_PASSED rank=3")
                    && combined.indexOf("GATE_PASSED rank=3") < combined.indexOf("GATE_PASSED rank=4")
                    && combined.indexOf("GATE_PASSED rank=4") < combined.indexOf("GATE_PASSED rank=5")
                    && combined.indexOf("GATE_PASSED rank=5") < idxFail;
            boolean codesOk = combined.contains("GATE_FAILED rank=6 code=GATE_INNER_PREFLIGHT_UNPROVED")
                    && !combined.contains("GATE_PASSED rank=6")
                    && !combined.contains("GATE_PASSED rank=7")
                    && !combined.contains("[FuguBlocks] enabled: gates 1..7")
                    && combined.contains("startup HALTED")
                    && combined.contains("GATE_INNER_PREFLIGHT_UNPROVED");
            boolean onceOk = countOccurrences(combined, "GATE_PASSED rank=1") == 1
                    && countOccurrences(combined, "GATE_PASSED rank=2") == 1
                    && countOccurrences(combined, "GATE_PASSED rank=3") == 1
                    && countOccurrences(combined, "GATE_PASSED rank=4") == 1
                    && countOccurrences(combined, "GATE_PASSED rank=5") == 1;
            boolean ok = outOk && outSequenceOk && positionsOk && codesOk && onceOk && stopOk && fatalOk;
            m.put("gateFailedIndex", idxFail);
            addCheck("PAPER_LOG_STALE_PROOF_RANK6_HALT", ok,
                    ok ? "paper.out.log shows GATE_PASSED rank=1..5 once each in order, then GATE_FAILED rank=6 code=GATE_INNER_PREFLIGHT_UNPROVED, startup HALTED, no rank6/7 pass, no enabled line, then a clean stop"
                            : "paper log does not exhibit the rank1-5 pass -> rank6 GATE_INNER_PREFLIGHT_UNPROVED halt sequence",
                    m);
        } else {
            Pattern enabled = Pattern.compile(
                    "\\[FuguBlocks\\] enabled: gates 1\\.\\.7 passed=\\[1, 2, 3, 4, 5, 6, 7\\] mapSpiRegistered=false");
            long enabledCount = enabled.matcher(combined).results().count();
            boolean orderOk = passedRanks.equals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L));
            boolean noBad = !combined.contains("GATE_FAILED")
                    && !combined.contains("startup HALTED")
                    && !combined.contains("GATE_INNER_PREFLIGHT_UNPROVED");
            boolean ok = outOk && outSequenceOk && orderOk && enabledCount == 1 && noBad && stopOk && fatalOk;
            m.put("enabledLineCount", enabledCount);
            addCheck("PAPER_LOG_CONTROL_GATES_ENABLED", ok,
                    ok ? "paper.out.log shows GATE_PASSED rank=1..7 in order and exactly one '[FuguBlocks] enabled: gates 1..7 passed=[1, 2, 3, 4, 5, 6, 7] mapSpiRegistered=false' line, no GATE_FAILED/HALTED, then a clean stop"
                            : "paper log does not exhibit the rank1-7 pass + single enabled-line control sequence",
                    m);
        }
        String latestText = readTextOrNull(workFile("paper-latest.log"));
        boolean latestSequenceOk = latestText != null && paperGateSequenceOk(latestText);
        String logsLatestText = readTextOrNull(workDir.resolve("logs/latest.log"));
        boolean logsLatestSequenceOk = logsLatestText != null && paperGateSequenceOk(logsLatestText);
        boolean latestOk = latestSequenceOk && logsLatestSequenceOk;
        addCheck("PAPER_LATEST_LOG_SEQUENCE", latestOk,
                latestOk ? "paper-latest.log AND logs/latest.log both exist and carry the same valid gate sequence (09: rank1-5 passed before single rank6 GATE_INNER_PREFLIGHT_UNPROVED then HALTED / 10: rank1-7 passed with the single enabled line), with no fatal patterns in either"
                        : "paper-latest.log or logs/latest.log missing, or either gate sequence/fatal-pattern content deviates (both logs are required for Paper cases)",
                obsOf("paperLatestPresent", latestText != null && !latestText.isBlank(),
                        "paperLatestSequenceOk", latestSequenceOk,
                        "logsLatestPresent", logsLatestText != null && !logsLatestText.isBlank(),
                        "logsLatestSequenceOk", logsLatestSequenceOk));
    }

    private boolean paperGateSequenceOk(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        if (PAPER_FATAL_PATTERNS.stream().anyMatch(text::contains)) {
            return false;
        }
        List<Long> ranks = gatePassedRanksInOrder(text);
        if ("P2M-09".equals(caseNorm)) {
            int idxFail = text.indexOf("GATE_FAILED rank=6");
            return ranks.equals(List.of(1L, 2L, 3L, 4L, 5L)) && idxFail > 0
                    && text.indexOf("GATE_PASSED rank=1") < text.indexOf("GATE_PASSED rank=2")
                    && text.indexOf("GATE_PASSED rank=2") < text.indexOf("GATE_PASSED rank=3")
                    && text.indexOf("GATE_PASSED rank=3") < text.indexOf("GATE_PASSED rank=4")
                    && text.indexOf("GATE_PASSED rank=4") < text.indexOf("GATE_PASSED rank=5")
                    && text.indexOf("GATE_PASSED rank=5") < idxFail
                    && text.indexOf("GATE_FAILED rank=6 code=GATE_INNER_PREFLIGHT_UNPROVED") > idxFail - 1
                    && countOccurrences(text, "GATE_FAILED rank=6") == 1
                    && !text.contains("GATE_PASSED rank=6")
                    && !text.contains("GATE_PASSED rank=7")
                    && !text.contains("[FuguBlocks] enabled: gates 1..7")
                    && text.contains("startup HALTED")
                    && text.indexOf("startup HALTED") > idxFail;
        }
        Pattern enabled = Pattern.compile(
                "\\[FuguBlocks\\] enabled: gates 1\\.\\.7 passed=\\[1, 2, 3, 4, 5, 6, 7\\] mapSpiRegistered=false");
        return ranks.equals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L))
                && enabled.matcher(text).results().count() == 1
                && !text.contains("GATE_FAILED")
                && !text.contains("startup HALTED")
                && !text.contains("GATE_INNER_PREFLIGHT_UNPROVED");
    }

    private void checkServerProperties() {
        Map<String, Object> m = new LinkedHashMap<>();
        if (!isPaperCase()) {
            registerSkipped("SERVER_PROPERTIES_HARDENED");
            return;
        }
        String text = readTextOrNull(workFile("server.properties"));
        Map<String, String> props = new LinkedHashMap<>();
        if (text != null) {
            for (String line : text.split("\n", -1)) {
                String t = line.strip();
                if (t.isEmpty() || t.startsWith("#")) {
                    continue;
                }
                int eq = t.indexOf('=');
                if (eq > 0) {
                    props.put(t.substring(0, eq).strip(), t.substring(eq + 1).strip());
                }
            }
        }
        Long dedPort = runtimeObs == null ? null : longField(runtimeObs, "dedicatedLoopbackPort");
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("server-port", dedPort == null ? "missing-dedicated-port" : String.valueOf(dedPort));
        expected.put("server-ip", "127.0.0.1");
        expected.put("online-mode", "false");
        expected.put("white-list", "true");
        expected.put("max-players", "1");
        expected.put("network-compression-threshold", "-1");
        expected.put("enable-query", "false");
        expected.put("enable-rcon", "false");
        expected.put("enforce-whitelist", "true");
        List<String> mismatches = new ArrayList<>();
        for (Map.Entry<String, String> e : expected.entrySet()) {
            String actual = props.get(e.getKey());
            m.put("prop:" + e.getKey(), actual == null ? "missing" : actual);
            if (!e.getValue().equals(actual)) {
                mismatches.add(e.getKey() + "=" + actual + " expected=" + e.getValue());
            }
        }
        boolean ok = text != null && mismatches.isEmpty();
        m.put("mismatches", mismatches);
        addCheck("SERVER_PROPERTIES_HARDENED", ok,
                ok ? "WorkDir server.properties pins the dedicated loopback port (127.0.0.1), online-mode=false, white-list=true, max-players=1, network-compression-threshold=-1, enable-query=false, enable-rcon=false, enforce-whitelist=true"
                        : "server.properties missing or hardening keys deviate (see mismatches)",
                m);
    }

    private static List<Long> gatePassedRanksInOrder(String text) {
        List<Long> out = new ArrayList<>();
        Matcher matcher = Pattern.compile("GATE_PASSED rank=(\\d+)").matcher(text);
        while (matcher.find()) {
            out.add(Long.parseLong(matcher.group(1)));
        }
        return out;
    }

    private static long countOccurrences(String text, String needle) {
        long count = 0;
        int idx = 0;
        while (true) {
            int found = text.indexOf(needle, idx);
            if (found < 0) {
                return count;
            }
            count++;
            idx = found + needle.length();
        }
    }

    // ------------------------------------------------------------------ negatives (P2M-08)

    private void runNegativeControlsSection() throws Exception {
        if (!"P2M-08".equals(caseNorm)) {
            return;
        }
        Path negRoot = workDir.resolve("verifier-negative");
        deleteTreeQuietly(negRoot);
        Files.createDirectories(negRoot);

        // (a) second seal restoredFrom lowered below s1 -> NON_MONOTONIC
        runWalNegative(negRoot, "a-nonmonotonic",
                lines -> {
                    Map<String, Object> e6 = MiniJson.parseObject(lines.get(5));
                    e6.put("restoredFromLocalSeq", 3L);
                    lines.set(5, MiniJson.writeCompact(e6));
                },
                List.of("RESTORE_SEAL_NON_MONOTONIC", "NON_MONOTONIC"),
                "NEG_NON_MONOTONIC_SECOND_SEAL");
        // (b) restoredFrom beyond s-1 -> NON_MONOTONIC (out of range)
        runWalNegative(negRoot, "b-outofrange",
                lines -> {
                    Map<String, Object> e6 = MiniJson.parseObject(lines.get(5));
                    e6.put("restoredFromLocalSeq", 6L);
                    lines.set(5, MiniJson.writeCompact(e6));
                },
                List.of("RESTORE_SEAL_NON_MONOTONIC", "NON_MONOTONIC"),
                "NEG_RESTORED_FROM_OUT_OF_RANGE");
        // (c1) past-seal restore manifest tamper
        {
            Path dst = negRoot.resolve("c1-manifest-tamper/external-anchor");
            copyAnchor(dst);
            Path manifest = dst.resolve("restore-manifest-maint-restored-1.json");
            boolean ok = false;
            List<String> problems = List.of();
            String tamperedSha = "";
            try {
                String text = Files.readString(manifest, StandardCharsets.UTF_8);
                Files.writeString(manifest, text + " ", StandardCharsets.UTF_8,
                        StandardOpenOption.TRUNCATE_EXISTING);
                tamperedSha = shaOrEmpty(manifest);
                var report = new ExternalWalStore(dst).verifyExternalSelfConsistency();
                problems = report.problems();
                ok = !report.ok() && problems.stream().anyMatch(p ->
                        p.contains("RESTORE_MANIFEST_SHA_MISMATCH") || p.contains("RESTORE_MANIFEST"));
            } catch (Exception ex) {
                problems = List.of(sanitizeStatic(ex.getMessage()));
            }
            addNegative("NEG_PAST_SEAL_MANIFEST_TAMPER", ok,
                    ok ? "tampering the past seal's restore manifest (anchor seq4) is rejected by verifyExternalSelfConsistency with RESTORE_MANIFEST_SHA_MISMATCH"
                            : "manifest tamper was not rejected with a restore-manifest problem",
                    obsOf("problems", problems.stream().limit(20).toList(),
                            "tamperedManifestSha256", tamperedSha));
        }
        // (c2) past-seal snapshot tamper
        {
            Path dst = negRoot.resolve("c2-snapshot-tamper/external-anchor");
            copyAnchor(dst);
            Path snapshot = dst.resolve("inventory-snapshots/anchor-4.json");
            boolean ok = false;
            List<String> problems = List.of();
            try {
                byte[] bytes = Files.readAllBytes(snapshot);
                byte[] tampered = new byte[bytes.length + 1];
                System.arraycopy(bytes, 0, tampered, 0, bytes.length);
                tampered[bytes.length] = ' ';
                Files.write(snapshot, tampered);
                var report = new ExternalWalStore(dst).verifyExternalSelfConsistency();
                problems = report.problems();
                ok = !report.ok() && problems.stream().anyMatch(p ->
                        p.contains("SNAPSHOT_MANIFEST_SHA_MISMATCH"));
            } catch (Exception ex) {
                problems = List.of(sanitizeStatic(ex.getMessage()));
            }
            addNegative("NEG_PAST_SEAL_SNAPSHOT_TAMPER", ok,
                    ok ? "tampering the past seal's snapshot bytes (anchor-4) is rejected with SNAPSHOT_MANIFEST_SHA_MISMATCH"
                            : "snapshot tamper was not rejected with SNAPSHOT_MANIFEST_SHA_MISMATCH",
                    obsOf("problems", problems.stream().limit(20).toList()));
        }
        // (d) WAL history rollback: drop the last line, mirror left stale
        {
            Path dst = negRoot.resolve("d-wal-rollback/external-anchor");
            copyAnchor(dst);
            boolean ok = false;
            List<String> problems = List.of();
            try {
                Path wal = dst.resolve(ExternalWalStore.WAL_FILE_NAME);
                List<String> lines = new ArrayList<>(Files.readAllLines(wal, StandardCharsets.UTF_8));
                lines.removeIf(String::isBlank);
                if (!lines.isEmpty()) {
                    lines.remove(lines.size() - 1);
                }
                Files.writeString(wal, String.join("\n", lines) + "\n", StandardCharsets.UTF_8,
                        StandardOpenOption.TRUNCATE_EXISTING);
                var report = new ExternalWalStore(dst).verifyExternalSelfConsistency();
                problems = report.problems();
                ok = !report.ok() && problems.stream().anyMatch(p ->
                        p.contains("MIRROR_MISMATCH_WITH_LAST_WAL_LINE") || p.contains("WAL_UNREADABLE")
                                || p.contains("MIRROR"));
            } catch (Exception ex) {
                problems = List.of(sanitizeStatic(ex.getMessage()));
            }
            addNegative("NEG_WAL_HISTORY_ROLLBACK", ok,
                    ok ? "truncating the last WAL line (history rollback, stale mirror) is rejected by verifyExternalSelfConsistency"
                            : "WAL truncation was not rejected",
                    obsOf("problems", problems.stream().limit(20).toList()));
        }
        // (e) live 22-table drift -> Step1b LOCAL_DB_DIGEST_MISMATCH
        runLiveDriftNegative(negRoot);
        // (f) supersedes tampering on the second seal (anchor seq + set id)
        {
            boolean okAnchor = false;
            boolean okSet = false;
            List<String> problemsAnchor = List.of();
            List<String> problemsSet = List.of();
            try {
                problemsAnchor = verifyMutatedWalCopy(negRoot, "f1-supersedes-anchor",
                        lines -> {
                            Map<String, Object> e6 = MiniJson.parseObject(lines.get(5));
                            e6.put("supersedesAnchorSeq", 4L);
                            lines.set(5, MiniJson.writeCompact(e6));
                        });
                okAnchor = problemsAnchor.stream()
                        .anyMatch(p -> p.contains("RESTORE_SEAL_SUPERSEDES_MISMATCH"));
            } catch (Exception ex) {
                problemsAnchor = List.of(sanitizeStatic(ex.getMessage()));
            }
            try {
                problemsSet = verifyMutatedWalCopy(negRoot, "f2-supersedes-set",
                        lines -> {
                            Map<String, Object> e6 = MiniJson.parseObject(lines.get(5));
                            e6.put("supersedesRestoreSetId", "bogus-set");
                            lines.set(5, MiniJson.writeCompact(e6));
                        });
                okSet = problemsSet.stream()
                        .anyMatch(p -> p.contains("RESTORE_SEAL_SUPERSEDED_SET_MISMATCH"));
            } catch (Exception ex) {
                problemsSet = List.of(sanitizeStatic(ex.getMessage()));
            }
            addNegative("NEG_SUPERSEDES_MISMATCH", okAnchor && okSet,
                    okAnchor && okSet
                            ? "tampering seq6 supersedesAnchorSeq is rejected with RESTORE_SEAL_SUPERSEDES_MISMATCH and tampering supersedesRestoreSetId with RESTORE_SEAL_SUPERSEDED_SET_MISMATCH"
                            : "supersedes tampering was not rejected with the expected seal problems",
                    obsOf("supersedesAnchorProblems", problemsAnchor.stream().limit(20).toList(),
                            "supersedesSetProblems", problemsSet.stream().limit(20).toList()));
        }
        // (g) tampered seal artifacts (WAL untouched) -> classifier Step1a halt
        {
            boolean okManifest = false;
            boolean okSnapshot = false;
            String manifestPrimary = "";
            String snapshotPrimary = "";
            List<String> manifestReasons = List.of();
            List<String> snapshotReasons = List.of();
            try {
                Path dst = negRoot.resolve("g1-manifest-step1a/external-anchor");
                copyAnchor(dst);
                Path manifest = dst.resolve("restore-manifest-maint-restored-1.json");
                String text = Files.readString(manifest, StandardCharsets.UTF_8);
                Files.writeString(manifest, text + " ", StandardCharsets.UTF_8,
                        StandardOpenOption.TRUNCATE_EXISTING);
                var report = runClassifier(dbCopyPath, dst);
                manifestPrimary = report.primaryHaltCode().name();
                manifestReasons = report.observedReasons();
                okManifest = report.primaryHaltCode() == HaltCode.WAL_CORRUPT_OR_MIRROR_MISMATCH
                        && manifestReasons.stream().anyMatch(r -> r.contains("Step1a"));
            } catch (Exception ex) {
                manifestReasons = List.of(sanitizeStatic(ex.getMessage()));
            }
            try {
                Path dst = negRoot.resolve("g2-snapshot-step1a/external-anchor");
                copyAnchor(dst);
                Path snapshot = dst.resolve("inventory-snapshots/anchor-4.json");
                byte[] bytes = Files.readAllBytes(snapshot);
                byte[] tampered = new byte[bytes.length + 1];
                System.arraycopy(bytes, 0, tampered, 0, bytes.length);
                tampered[bytes.length] = ' ';
                Files.write(snapshot, tampered);
                var report = runClassifier(dbCopyPath, dst);
                snapshotPrimary = report.primaryHaltCode().name();
                snapshotReasons = report.observedReasons();
                okSnapshot = report.primaryHaltCode() == HaltCode.WAL_CORRUPT_OR_MIRROR_MISMATCH
                        && snapshotReasons.stream().anyMatch(r -> r.contains("Step1a"));
            } catch (Exception ex) {
                snapshotReasons = List.of(sanitizeStatic(ex.getMessage()));
            }
            addNegative("NEG_TAMPERED_SEAL_STEP1A_CLASSIFIER", okManifest && okSnapshot,
                    okManifest && okSnapshot
                            ? "with the WAL untouched, a tampered past-seal restore manifest or snapshot makes StartupClassifier halt WAL_CORRUPT_OR_MIRROR_MISMATCH at Step1a (never Step2/3 fallback)"
                            : "tampered seal artifacts did not produce the expected Step1a classifier halt",
                    obsOf("manifestPrimaryHaltCode", manifestPrimary,
                            "manifestReasons", manifestReasons.stream().limit(20).toList(),
                            "snapshotPrimaryHaltCode", snapshotPrimary,
                            "snapshotReasons", snapshotReasons.stream().limit(20).toList()));
        }

        boolean allOk = negativeControls.stream().allMatch(n -> Boolean.TRUE.equals(n.get("passed")))
                && negativeControls.size() >= 8;
        addCheck("NEGATIVE_CONTROLS_REEXECUTED", allOk,
                allOk ? "all verifier-side negative controls on copies under verifier-negative/ are rejected as expected (non-monotonic seals, manifest/snapshot tamper, WAL rollback, live digest drift Step1b)"
                        : "at least one verifier-side negative control was not rejected as expected (see negativeControls)",
                obsOf("negativeControlCount", (long) negativeControls.size(),
                        "failedNegativeControls", negativeControls.stream()
                                .filter(n -> !Boolean.TRUE.equals(n.get("passed")))
                                .map(n -> String.valueOf(n.get("id"))).toList()));
    }

    @FunctionalInterface
    private interface WalLineMutator {
        void mutate(List<String> lines) throws Exception;
    }

    private void runWalNegative(Path negRoot, String name, WalLineMutator mutator,
                                List<String> expectedSubstrings, String controlId) throws Exception {
        Path dst = negRoot.resolve(name + "/external-anchor");
        copyAnchor(dst);
        boolean ok = false;
        List<String> problems = List.of();
        try {
            Path wal = dst.resolve(ExternalWalStore.WAL_FILE_NAME);
            List<String> lines = new ArrayList<>();
            for (String line : Files.readAllLines(wal, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) {
                    lines.add(line.strip());
                }
            }
            mutator.mutate(lines);
            Files.writeString(wal, String.join("\n", lines) + "\n", StandardCharsets.UTF_8,
                        StandardOpenOption.TRUNCATE_EXISTING);
            // Keep the mirror equal to the (mutated) last line so the seal
            // problem is isolated.
            Files.writeString(dst.resolve(ExternalWalStore.MIRROR_FILE_NAME),
                    lines.get(lines.size() - 1) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING);
            var report = new ExternalWalStore(dst).verifyExternalSelfConsistency();
            problems = report.problems();
            String joined = String.join("\n", problems);
            ok = !report.ok() && expectedSubstrings.stream().anyMatch(joined::contains);
        } catch (Exception ex) {
            problems = List.of(sanitizeStatic(ex.getMessage()));
        }
        addNegative(controlId, ok,
                ok ? "mutated WAL copy (" + name + ") is rejected by verifyExternalSelfConsistency with the expected problem code"
                        : "mutated WAL copy (" + name + ") was not rejected with an expected problem code",
                obsOf("problems", problems.stream().limit(20).toList()));
    }

    private List<String> verifyMutatedWalCopy(Path negRoot, String name, WalLineMutator mutator)
            throws Exception {
        Path dst = negRoot.resolve(name + "/external-anchor");
        copyAnchor(dst);
        Path wal = dst.resolve(ExternalWalStore.WAL_FILE_NAME);
        List<String> lines = new ArrayList<>();
        for (String line : Files.readAllLines(wal, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                lines.add(line.strip());
            }
        }
        mutator.mutate(lines);
        Files.writeString(wal, String.join("\n", lines) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING);
        Files.writeString(dst.resolve(ExternalWalStore.MIRROR_FILE_NAME),
                lines.get(lines.size() - 1) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING);
        return new ExternalWalStore(dst).verifyExternalSelfConsistency().problems();
    }

    private void copyAnchor(Path dst) throws IOException {
        deleteTreeQuietly(dst);
        Files.createDirectories(dst.getParent());
        try (Stream<Path> walk = Files.walk(anchorDir)) {
            for (Path src : walk.toList()) {
                Path target = dst.resolve(anchorDir.relativize(src).toString());
                if (Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(target);
                } else if (Files.isRegularFile(src, LinkOption.NOFOLLOW_LINKS)) {
                    Files.copy(src, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private void runLiveDriftNegative(Path negRoot) throws Exception {
        Path dir = negRoot.resolve("e-live-drift");
        Files.createDirectories(dir);
        Path copyDb = dir.resolve("blocks.db");
        copyDbSet(dbPath(), copyDb);
        String mutation = "";
        boolean mutated = false;
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + copyDb)) {
            // Preferred mutation: a RELEASED fence row (canonical table
            // operation_fences) with no accompanying checkpoint.
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT INTO operation_fences"
                        + " (fence_id, resource_key, owner_kind, owner_id, order_id, fence_kind,"
                        + " bound_boundary_id, fence_state, step_gen) VALUES"
                        + " ('verifier-neg-e-fence', 'def:verifier-neg', 'WORLD_PHYSICAL',"
                        + " 'verifier-neg', NULL, 'OP_SHORT_TERM', 'verifier-neg-boundary',"
                        + " 'RELEASED', 0)");
                mutation = "insert-released-operation_fences-row";
                mutated = true;
            } catch (SQLException ex) {
                // Fall through to a generic canonical-table mutation.
                mutation = "insert-failed:" + sanitizeStatic(ex.getMessage());
            }
            if (!mutated) {
                mutated = mutateAnyCanonicalRow(conn);
                if (mutated) {
                    mutation = "generic-canonical-row-update";
                }
            }
        }
        boolean ok = false;
        String primary = "";
        List<String> observedReasons = List.of();
        if (mutated) {
            try {
                StartupClassificationReport report = runClassifier(copyDb, anchorDir);
                primary = report.primaryHaltCode().name();
                observedReasons = report.observedReasons();
                ok = report.primaryHaltCode() == HaltCode.LOCAL_DB_DIGEST_MISMATCH
                        && observedReasons.stream().anyMatch(r -> r.contains("Step1b"));
            } catch (Throwable ex) {
                observedReasons = List.of(sanitizeStatic(ex.getMessage()));
            }
        }
        addNegative("NEG_LIVE_22TABLE_DRIFT_STEP1B", ok,
                ok ? "mutating a live canonical (22-table) row without a checkpoint makes StartupClassifier halt Step1b LOCAL_DB_DIGEST_MISMATCH instead of falling back to a past seal"
                        : "live-table drift was not classified as Step1b LOCAL_DB_DIGEST_MISMATCH",
                obsOf("mutation", mutation,
                        "primaryHaltCode", primary,
                        "observedReasons", observedReasons.stream().limit(20).toList()));
    }

    private boolean mutateAnyCanonicalRow(Connection conn) throws SQLException {
        for (String table : CanonicalStateDigest.CANONICAL_TABLES) {
            try (Statement st = conn.createStatement()) {
                String pkCol = null;
                try (ResultSet cols = st.executeQuery("PRAGMA table_info(" + table + ")")) {
                    while (cols.next()) {
                        if (cols.getInt("pk") > 0 && "TEXT".equalsIgnoreCase(cols.getString("type"))) {
                            pkCol = cols.getString("name");
                            break;
                        }
                    }
                }
                if (pkCol == null) {
                    continue;
                }
                String pkValue = null;
                try (ResultSet rs = st.executeQuery("SELECT " + pkCol + " FROM " + table + " LIMIT 1")) {
                    if (rs.next()) {
                        pkValue = rs.getString(1);
                    }
                }
                if (pkValue == null) {
                    continue;
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM " + table + " WHERE " + pkCol + " = ?")) {
                    ps.setString(1, pkValue);
                    if (ps.executeUpdate() == 1) {
                        return true;
                    }
                }
            } catch (SQLException ignored) {
                // try the next canonical table
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ hygiene

    private void checkHygiene() throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        long symlinkCount = 0;
        long bomCount = 0;
        long secretHits = 0;
        List<String> notes = new ArrayList<>();
        // Scan ONLY this run's produced evidence deliverables. The work dir
        // is a copy of the B1 sealed run dir and inherits stale run files
        // (base-manifest.json, supervisor-report.json, ...) that may carry a
        // BOM from the old run; those are not deliverables and are excluded.
        Set<String> evidenceRootNames = Set.of(
                "base-manifest.json", "upstream-drain-attestation.json",
                "run-init-manifest.json", "layer1-before.json", "layer1-after.json",
                "p2-maint-tools.json", "p2-maint-result.json",
                "p2-maint-verification-report.json", "run-evidence.json",
                "runtime-observations.json", "runner.log", "p2-maint-tool.log",
                "p2-maint-verifier.log", "p2-maint-tool-compile.log",
                "p2-maint-verifier-compile.log", "paper.out.log", "paper.err.log",
                "paper-latest.log");
        List<Path> scanPaths = new ArrayList<>();
        for (String name : evidenceRootNames) {
            Path p = workDir.resolve(name);
            if (Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
                scanPaths.add(p);
            }
        }
        if (Files.isDirectory(anchorDir, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> walk = Files.walk(anchorDir)) {
                for (Path p : walk.toList()) {
                    if (!p.equals(anchorDir)) {
                        scanPaths.add(p);
                    }
                }
            }
        }
        Path latestLog = workDir.resolve("logs/latest.log");
        if (Files.exists(latestLog, LinkOption.NOFOLLOW_LINKS)) {
            scanPaths.add(latestLog);
        }
        for (Path p : scanPaths) {
            Path rel = workDir.relativize(p);
            if (Files.isSymbolicLink(p)) {
                symlinkCount++;
                if (notes.size() < 10) {
                    notes.add("symlink:" + rel);
                }
                continue;
            }
            if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
            boolean textLike = name.endsWith(".json") || name.endsWith(".log")
                    || name.endsWith(".yml") || name.endsWith(".yaml")
                    || name.endsWith(".txt") || name.endsWith(".jsonl");
            if (!textLike) {
                continue;
            }
            byte[] head;
            try (InputStream in = Files.newInputStream(p)) {
                head = in.readNBytes(3);
            }
            if (head.length >= 3 && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB
                    && (head[2] & 0xFF) == 0xBF) {
                bomCount++;
                if (notes.size() < 10) {
                    notes.add("bom:" + rel);
                }
            }
            String text = readTextOrNull(p);
            if (text != null) {
                for (Pattern shape : SECRET_SHAPES) {
                    if (shape.matcher(text).find()) {
                        secretHits++;
                        if (notes.size() < 10) {
                            notes.add("secret-shape:" + rel);
                        }
                        break;
                    }
                }
            }
        }
        boolean ok = symlinkCount == 0 && bomCount == 0 && secretHits == 0;
        m.put("scannedPathCount", (long) scanPaths.size());
        m.put("symlinkCount", symlinkCount);
        m.put("bomFileCount", bomCount);
        m.put("secretShapeHitCount", secretHits);
        m.put("notes", notes);
        addCheck("HYGIENE_NO_SYMLINK_BOM_SECRET", ok,
                ok ? "no symlinks in the evidence areas, no UTF-8 BOM in JSON/log/config text files, and no credential-shaped strings (Bearer/Authorization/api-key/webhook/password/secret-token shapes)"
                        : "evidence hygiene violation: symlink, BOM, or credential-shaped material found (paths only, values never emitted)",
                m);
    }

    // ------------------------------------------------------------------ reports

    private boolean toolResultOk() {
        for (CheckRec c : checks) {
            if (c.id.equals("TOOL_RESULT_REQUIRED_CHECKS")) {
                return c.passed;
            }
        }
        return false;
    }

    private Map<String, Object> reportObject(boolean allPassed) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", REPORT_SCHEMA);
        report.put("caseId", caseId);
        report.put("runId", opts.getOrDefault("--run-id", ""));
        report.put("runExecutionId", opts.getOrDefault("--run-execution-id", ""));
        report.put("configProfileId", EXPECTED_CONFIG_PROFILE_ID);
        report.put("sealedRestoreSetId", EXPECTED_SEALED_RESTORE_SET_ID);
        report.put("toolResultOk", toolResultOk());
        report.put("toolRequiredIdsPresent", toolResultOk());
        List<Object> checkObjs = new ArrayList<>();
        long passed = 0;
        for (CheckRec c : checks) {
            Map<String, Object> co = new LinkedHashMap<>();
            co.put("id", c.id);
            co.put("passed", c.passed);
            co.put("observed", c.observed);
            co.put("detail", c.detail);
            checkObjs.add(co);
            if (c.passed) {
                passed++;
            }
        }
        report.put("checks", checkObjs);
        report.put("checksPassed", passed);
        report.put("failedCount", (long) checks.size() - passed);
        report.put("allPassed", allPassed);
        report.put("verdict", allPassed ? "PASS" : "FAIL");
        report.put("skippedChecks", skippedChecks);
        report.put("skippedCheckCount", (long) skippedChecks.size());
        report.put("requiredCheckIds", REQUIRED_TOOL_IDS.getOrDefault(caseNorm, List.of()));
        report.put("negativeControls", negativeControls);
        // Local seq1 restore-set pin (independent of manifest assertions).
        String seq1RestoreSet = "";
        for (var cp : localCheckpoints) {
            if (cp.anchorSeq() == 1L) {
                seq1RestoreSet = Objects.toString(cp.restoreSetId(), "");
                break;
            }
        }
        report.put("localSeq1RestoreSetId", seq1RestoreSet);
        return report;
    }

    private Map<String, Object> evidenceObject(boolean allPassed) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("schema", EVIDENCE_SCHEMA);
        ev.put("caseId", caseId);
        ev.put("runId", opts.getOrDefault("--run-id", ""));
        ev.put("runExecutionId", opts.getOrDefault("--run-execution-id", ""));
        ev.put("profile", "P2-MAINT");
        ev.put("configProfileId", EXPECTED_CONFIG_PROFILE_ID);
        ev.put("sealedRestoreSetId", EXPECTED_SEALED_RESTORE_SET_ID);
        ev.put("sourceManifestSha256", shaOrEmpty(sourceManifestPath));
        ev.put("p1ProofSha256", shaOrEmpty(workFile("p1-preflight-proof.json")));
        boolean layer1Ok = false;
        for (CheckRec c : checks) {
            if (c.id.equals("LAYER1_BEFORE_AFTER_AND_RECOMPUTE")) {
                layer1Ok = c.passed;
            }
        }
        ev.put("layer1Immutable", layer1Ok);
        ev.put("toolResultOk", toolResultOk());
        ev.put("verifierVerdict", allPassed ? "PASS" : "FAIL");
        long passed = checks.stream().filter(c -> c.passed).count();
        ev.put("checksPassed", passed);
        ev.put("failedCount", (long) checks.size() - passed);
        ev.put("skippedChecks", skippedChecks);
        ev.put("skippedCheckCount", (long) skippedChecks.size());
        ev.put("failedCheckIds", checks.stream().filter(c -> !c.passed).map(c -> c.id).toList());
        Map<String, Object> negSummary = new LinkedHashMap<>();
        for (Map<String, Object> n : negativeControls) {
            negSummary.put(String.valueOf(n.get("id")), Boolean.TRUE.equals(n.get("passed")));
        }
        ev.put("negativeControls", negSummary);
        ev.put("runtimeObservationsSummary", runtimeSummary);
        ev.put("generatedAtUtc", Instant.now().toString());
        ev.put("note", "Independent P2-MAINT verifier (Lane PM-B): tool checks re-derived from disk DB/WAL/logs; "
                + "negative controls re-executed on copies under verifier-negative/ (P2M-08 only).");
        return ev;
    }

    // ------------------------------------------------------------------ json helpers

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object v) {
        return v instanceof Map<?, ?> ? (Map<String, Object>) v : null;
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
            if (v != null && !v.isBlank()) {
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

    private static Boolean boolField(Map<String, Object> obj, String field) {
        if (obj == null) {
            return null;
        }
        Object v = obj.get(field);
        return v instanceof Boolean b ? b : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> listField(Map<String, Object> obj, String field) {
        if (obj == null) {
            return null;
        }
        Object v = obj.get(field);
        return v instanceof List<?> ? (List<Object>) v : null;
    }

    private static String normalizeRel(String rel) {
        String s = rel.strip().replace('\\', '/');
        while (s.startsWith("./")) {
            s = s.substring(2);
        }
        return s;
    }

    private String sanitize(String s) {
        if (s == null) {
            return "";
        }
        String out = s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ');
        return out.length() > 500 ? out.substring(0, 500) + "..." : out;
    }

    private static String sanitizeStatic(String s) {
        if (s == null) {
            return "";
        }
        String out = s.replace('\n', ' ').replace('\r', ' ');
        return out.length() > 500 ? out.substring(0, 500) : out;
    }

    private static String shaOrEmpty(Path p) {
        if (p == null || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(p)) {
            return "";
        }
        try {
            return sha256Hex(p);
        } catch (IOException ignored) {
            return "";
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
                md.update(buf, 0, n);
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
        try (Stream<Path> stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) { }
            });
        } catch (IOException | RuntimeException ignored) { }
    }
}
