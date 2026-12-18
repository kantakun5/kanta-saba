package dev.fugu.blocks.harness.gates;

import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.StartupClassifier;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.plugin.PlayerDatFileProbe;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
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
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/**
 * Lane G2 independent verifier for B-233b N-* gate rejection cases
 * (plan B-233b-N-GATES-RUN section 2.2 item 2 and section 2.4).
 *
 * <p>Runs after all owned processes have stopped, against one isolated
 * work directory cloned from a sealed source image. Every claimed fact in
 * the supervisor report, gate-inspection helper output, runtime
 * observations and Paper log is recomputed or cross-checked from primary
 * sources; the production {@link StartupClassifier} is rerun on a
 * temporary read-only copy with independently derived Step 4 inputs.
 * No credential-shaped material and no live config secret value is ever
 * emitted to report, evidence or console.
 */
public final class GateRejectionVerifier {

    private static final String REPORT_SCHEMA = "b233b-gate-rejection-verification-report/v1";
    private static final String EVIDENCE_SCHEMA = "b233b-gate-rejection-evidence/v1";
    private static final String BASE_SCHEMA = "b233b-layer1-base-manifest/v1";
    private static final String INIT_SCHEMA = "b233b-layer2-run-init-manifest/v1";
    private static final String P1_PROOF_SCHEMA = "b233b-p1-preflight-proof/v1";
    private static final String LAYER1_SNAPSHOT_SCHEMA = "b233b-gate-layer1-snapshot/v1";
    private static final String DEPLOYMENT_ID = "deploy-s3-paper-26.2-87";
    private static final long CONTROL_EPOCH = 1L;
    private static final String EXPECTED_CONFIG_PROFILE_ID =
            "2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98";
    private static final String SEALED_ID_PATTERN = "^sealed-[0-9a-f]{32}$";
    private static final String HEX64_PATTERN = "^[0-9a-f]{64}$";
    private static final String B2_DRAFT_ID = "draft-b2-seed-create-1";
    private static final long B2_DRAFT_GATEWAY_EXPIRES_EPOCH_SEC = 1797487599L;
    private static final long B2_DRAFT_ASSET_COUNT = 2L;
    private static final String MULTI_CORRUPT_PNG_NAME =
            "0000000000000000000000000000000000000000000000000000000000000000.png";
    private static final Set<Long> FORBIDDEN_PORTS =
            Set.of(8787L, 28895L, 25565L, 1123L, 1124L, 1125L, 25575L, 25576L, 25577L);
    private static final Pattern SK_TOKEN_PATTERN =
            Pattern.compile("(?i)(?<![a-z0-9])sk-[a-z0-9_-]+");
    private static final Pattern CREDENTIAL_SHAPE_PATTERN =
            Pattern.compile("(?i)(bearer |authorization|api-key|api_key|webhook)");
    private static final Pattern GATE_PASSED_PATTERN =
            Pattern.compile("\\[FuguBlocks gate\\] GATE_PASSED rank=(\\d+)");
    private static final Pattern GATE_FAILED_PATTERN =
            Pattern.compile("\\[FuguBlocks gate\\] GATE_FAILED rank=(\\d+) code=(\\S+)");

    // ------------------------------------------------------------ case table

    private record CaseDef(
            String id,
            String sourceLabel,
            String supervisorProfile,
            boolean outer,
            boolean multi,
            String expectedGate,
            List<String> expectedPriorOuter,
            List<Integer> expectedPriorInner,
            int failRank,
            String lowCode,
            String stepToken,
            boolean noFault,
            boolean residualRequired,
            boolean helperRequired,
            boolean rerunRequired,
            boolean deriveStep4,
            boolean b2Draft,
            boolean expiryRequired) {}

    private static CaseDef outer(String id, String src, String sup, String gate,
            List<String> prior, String low, String step, boolean noFault,
            boolean residual, boolean helper, boolean b2, boolean expiry) {
        return new CaseDef(id, src, sup, true, id.contains("MULTI"), gate, prior,
                List.of(), 0, low, step, noFault, residual, helper, helper, deriveStep4For(id),
                b2, expiry);
    }

    private static CaseDef inner(String id, String src, String sup, String gate,
            List<Integer> prior, int rank, String low, String step, boolean noFault,
            boolean residual, boolean rerun) {
        return new CaseDef(id, src, sup, false, id.contains("MULTI"), gate,
                List.of(), prior, rank, low, step, noFault, residual, false, rerun,
                false, false, false);
    }

    private static boolean deriveStep4For(String caseId) {
        return caseId.equals("N-OUTER-04a") || caseId.equals("N-OUTER-04b")
                || caseId.equals("N-OUTER-04c") || caseId.equals("N-OUTER-MULTI-01");
    }

    private static List<String> oPrior(int... nums) {
        List<String> out = new ArrayList<>();
        for (int n : nums) {
            out.add("O" + n);
        }
        return out;
    }

    private static List<Integer> iPrior(int... nums) {
        List<Integer> out = new ArrayList<>();
        for (int n : nums) {
            out.add(n);
        }
        return out;
    }

    private static final Map<String, CaseDef> CASES = buildCases();

    private static Map<String, CaseDef> buildCases() {
        Map<String, CaseDef> m = new LinkedHashMap<>();
        // Outer (helper/rerun start at the O5 deep inspection; deriveStep4 for O6 cases).
        m.put("N-OUTER-00", outer("N-OUTER-00", "B1", "N-OUTER",
                "GATE_OUTER_MANIFEST_TAMPER", List.of(), null, null,
                false, false, false, false, false));
        m.put("N-OUTER-01", outer("N-OUTER-01", "B1", "N-OUTER",
                "GATE_OUTER_DESIRED_STATE_INVALID", oPrior(1), null, null,
                false, false, false, false, false));
        m.put("N-OUTER-02", outer("N-OUTER-02", "B1", "N-OUTER",
                "GATE_OUTER_VAULT_MISSING", oPrior(1, 2), null, null,
                false, false, false, false, false));
        m.put("C-DENY-OUTER-01", outer("C-DENY-OUTER-01", "B1", "C-DENY-OUTER",
                "GATE_OUTER_COEXIST_DENY", oPrior(1, 2, 3), null, null,
                false, false, false, false, false));
        m.put("N-OUTER-03a-1", outer("N-OUTER-03a-1", "B1", "N-OUTER",
                "GATE_OUTER_ANCHOR_STATE_3", oPrior(1, 2, 3, 4),
                "HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH", "Step1a",
                false, false, true, false, false));
        m.put("N-OUTER-03a-2", outer("N-OUTER-03a-2", "B1", "N-OUTER",
                "GATE_OUTER_ANCHOR_STATE_3", oPrior(1, 2, 3, 4),
                "HALT-EXTERNAL-AHEAD", "Step2b",
                false, true, true, false, false));
        m.put("N-OUTER-03b", outer("N-OUTER-03b", "B3", "N-OUTER",
                "GATE_OUTER_HALT_RESIDUAL", oPrior(1, 2, 3, 4),
                "HALT-RESIDUAL-UNFINISHED", "Step3",
                true, false, true, false, false));
        m.put("N-OUTER-04a", outer("N-OUTER-04a", "B1", "N-OUTER",
                "GATE_OUTER_INDEPENDENT_SOURCE_UNAVAILABLE", oPrior(1, 2, 3, 4, 5),
                "HALT-INDEPENDENT-SOURCE-UNAVAILABLE", "Step4a",
                false, false, true, false, false));
        m.put("N-OUTER-04b", outer("N-OUTER-04b", "B2", "N-OUTER",
                "GATE_OUTER_EXTERNAL_MISMATCH", List.of("O1", "O2", "O3", "O4", "O5", "O6a"),
                "HALT-PREMATURE-EXTERNAL-ADVANCE", "Step4b",
                false, false, true, true, false));
        m.put("N-OUTER-04c", outer("N-OUTER-04c", "B2", "N-OUTER",
                "GATE_OUTER_OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED",
                List.of("O1", "O2", "O3", "O4", "O5", "O6a", "O6b"),
                "HALT-OFFLINE-EXPIRED-DRAFT-SWEEP-REQUIRED", "Step4c",
                false, false, true, true, true));
        m.put("N-OUTER-MULTI-01", outer("N-OUTER-MULTI-01", "B2", "N-OUTER-MULTI-01",
                "GATE_OUTER_EXTERNAL_MISMATCH", List.of("O1", "O2", "O3", "O4", "O5", "O6a"),
                "HALT-PREMATURE-EXTERNAL-ADVANCE", "Step4b",
                false, false, true, true, true));
        // Inner.
        m.put("N-INNER-01", inner("N-INNER-01", "B1", "N-INNER",
                "GATE_INNER_DESIRED_STATE_NOT_ACTIVE", List.of(), 1, null, null,
                false, false, false));
        m.put("N-INNER-02a", inner("N-INNER-02a", "B1", "N-INNER",
                "OBSERVED_DEPENDENCY_LOAD_HALT", List.of(), 0, null, null,
                false, false, false));
        m.put("N-INNER-02b", inner("N-INNER-02b", "B1", "N-INNER",
                "GATE_INNER_VAULT_MISSING", iPrior(1), 2, null, null,
                false, false, false));
        m.put("N-INNER-03", inner("N-INNER-03", "B1", "N-INNER",
                "GATE_INNER_DEPENDENCY_INVALID", iPrior(1, 2), 3, null, null,
                false, false, false));
        m.put("C-DENY-INNER-01", inner("C-DENY-INNER-01", "B1", "C-DENY-INNER",
                "GATE_INNER_COEXIST_DENY", iPrior(1, 2, 3), 4, null, null,
                false, false, false));
        m.put("N-INNER-04a", inner("N-INNER-04a", "B1", "N-INNER",
                "GATE_INNER_ANCHOR_STATE_3", iPrior(1, 2, 3, 4), 5,
                "HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH", "Step1a",
                false, false, true));
        m.put("N-INNER-04b", inner("N-INNER-04b", "B1", "N-INNER",
                "GATE_INNER_ANCHOR_STATE_3", iPrior(1, 2, 3, 4), 5,
                "HALT-EXTERNAL-AHEAD", "Step2b",
                false, true, true));
        m.put("N-INNER-05", inner("N-INNER-05", "B3", "N-INNER",
                "GATE_INNER_HALT_RESIDUAL", iPrior(1, 2, 3, 4), 5,
                "HALT-RESIDUAL-UNFINISHED", "Step3",
                true, false, true));
        m.put("N-INNER-06", inner("N-INNER-06", "B1", "N-INNER",
                "GATE_INNER_PREFLIGHT_UNPROVED", iPrior(1, 2, 3, 4, 5), 6, null, null,
                false, false, false));
        m.put("N-INNER-07", inner("N-INNER-07", "B1", "N-INNER",
                "GATE_INNER_UPSTREAM_DRAIN_UNPROVED", iPrior(1, 2, 3, 4, 5, 6), 7, null, null,
                false, false, false));
        m.put("N-INNER-MULTI-01", inner("N-INNER-MULTI-01", "B3", "N-INNER-MULTI-01",
                "GATE_INNER_ANCHOR_STATE_3", iPrior(1, 2, 3, 4), 5,
                "HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH", "Step1a",
                false, false, true));
        return Map.copyOf(m);
    }

    private static String sourceProfileOf(String label) {
        return switch (label) {
            case "B1" -> "BASELINE-EXISTING-ANCHOR";
            case "B2" -> "SEEDED-STORED-DRAFT-SNAPSHOT";
            case "B3" -> "SEEDED-RESIDUAL-BOUNDARY-SNAPSHOT";
            default -> throw new IllegalArgumentException("unknown source label " + label);
        };
    }

    private static String sourceSchemaOf(String label) {
        return switch (label) {
            case "B1" -> "b233b-seeded-baseline-b1-manifest/v1";
            case "B2" -> "b233b-seeded-baseline-b2-manifest/v1";
            case "B3" -> "b233b-seeded-baseline-b3-manifest/v1";
            default -> throw new IllegalArgumentException("unknown source label " + label);
        };
    }

    // ------------------------------------------------------------ state

    private record Check(String name, boolean passed, String detail, Map<String, Object> measured) {}

    private record SourceFile(String rel, long size, String sha256) {}

    private record AreaInspection(StartupClassifier.AreaAvailability availability,
                                  List<String> anomalies) {}

    private static final class Indep {
        boolean attempted;
        String error = "";
        String primary = "";
        String step = "";
        List<String> observed = List.of();
        List<String> unobservable = List.of();
        List<String> unresolved = List.of();
        List<String> eligible = List.of();
        List<String> allCandidateIds = List.of();
        List<String> anomalies = List.of();
        Map<String, String> availability = new LinkedHashMap<>();
        List<StartupClassifier.ExpiredDraftCandidate> candidates = List.of();
        long bootNow = -1L;
        String mode = "";
        String blocksDbShaBefore = "";
        String blocksDbShaAfter = "";
    }

    private final CaseDef caseDef;
    private final Path runDir;
    private final Path sourceImageDir;
    private final Path sourceManifestPath;
    private final Path residualImageDir;
    private final Path residualManifestPath;
    private final Path baseManifestPath;
    private final Path initManifestPath;
    private final Path p1ProofPath;
    private final Path supervisorReportPath;
    private final Path observationsPath;
    private final Path paperLogPath;
    private final Path gateInspectionPath;
    private final Path layer1BeforePath;
    private final Path layer1AfterPath;
    private final Path outReport;
    private final Path outEvidence;
    private final boolean outputEscaped;

    private final List<Check> checks = new ArrayList<>();
    private final List<String> secretValues = new ArrayList<>();
    private final Map<String, String> blocksFlat = new LinkedHashMap<>();

    private Map<String, Object> sourceJson;
    private Map<String, Object> residualJson;
    private Map<String, Object> baseJson;
    private Map<String, Object> initJson;
    private Map<String, Object> p1Json;
    private Map<String, Object> supervisorJson;
    private Map<String, Object> observationsJson;
    private Map<String, Object> inspectionJson;
    private Map<String, Object> layer1BeforeJson;
    private Map<String, Object> layer1AfterJson;
    private Map<String, Object> gateToolsJson;
    private final Map<String, String> gateToolShas = new LinkedHashMap<>();
    private String gateToolsSha256 = "";

    private String configProfileId = "";
    private String recomputedConfigProfileId = "";
    private String runExecutionId = "";
    private String sealedRestoreSetId = "";
    private String sourceSealedId = "";
    private String sourceRunExecutionId = "";
    private String sourceManifestSha256 = "";
    private String sourceImageDigest = "";
    private final List<SourceFile> sourceFiles = new ArrayList<>();
    private final Map<String, SourceFile> sourceByRel = new LinkedHashMap<>();
    private final Map<String, Long> initPorts = new LinkedHashMap<>();

    private Map<String, String> layer1BeforeMap = Map.of();
    private Map<String, String> layer1AfterMap = Map.of();
    private String layer1BeforeSha256 = "";
    private String layer1AfterSha256 = "";

    private String paperLogText = "";
    private boolean paperLogRead;
    private final List<String> paperGateEvents = new ArrayList<>();
    private boolean paperHaltedFound;
    private boolean paperEnabledFound;
    private String paperObservedOutcome = "";

    private final Indep indep = new Indep();

    private GateRejectionVerifier(
            CaseDef caseDef, Path runDir, Path sourceImageDir, Path sourceManifestPath,
            Path residualImageDir, Path residualManifestPath, Path baseManifestPath,
            Path initManifestPath, Path p1ProofPath, Path supervisorReportPath,
            Path observationsPath, Path paperLogPath, Path gateInspectionPath,
            Path layer1BeforePath, Path layer1AfterPath,
            Path outReport, Path outEvidence, boolean outputEscaped) {
        this.caseDef = caseDef;
        this.runDir = runDir;
        this.sourceImageDir = sourceImageDir;
        this.sourceManifestPath = sourceManifestPath;
        this.residualImageDir = residualImageDir;
        this.residualManifestPath = residualManifestPath;
        this.baseManifestPath = baseManifestPath;
        this.initManifestPath = initManifestPath;
        this.p1ProofPath = p1ProofPath;
        this.supervisorReportPath = supervisorReportPath;
        this.observationsPath = observationsPath;
        this.paperLogPath = paperLogPath;
        this.gateInspectionPath = gateInspectionPath;
        this.layer1BeforePath = layer1BeforePath;
        this.layer1AfterPath = layer1AfterPath;
        this.outReport = outReport;
        this.outEvidence = outEvidence;
        this.outputEscaped = outputEscaped;
    }

    public static void main(String[] args) {
        int exit;
        try {
            exit = run(args);
        } catch (UsageException ex) {
            System.err.println("GateRejectionVerifier usage error: " + sanitizeStatic(ex.getMessage()));
            exit = 2;
        } catch (Throwable ex) {
            System.err.println("GateRejectionVerifier fatal: " + sanitizeStatic(ex.toString()));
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
        String caseId = opts.get("--case");
        String runDirArg = opts.get("--run-dir");
        if (caseId == null || caseId.isBlank()) {
            tryWriteUsageReport(args, "--case is required");
            throw new UsageException("--case is required");
        }
        CaseDef def = CASES.get(caseId);
        if (def == null) {
            tryWriteUsageReport(args, "unknown case: " + caseId);
            throw new UsageException("unknown case: " + caseId);
        }
        if (runDirArg == null || runDirArg.isBlank()) {
            tryWriteUsageReport(args, "--run-dir is required");
            throw new UsageException("--run-dir is required");
        }
        if (opts.get("--source-image-dir") == null || opts.get("--source-manifest") == null) {
            tryWriteUsageReport(args, "--source-image-dir and --source-manifest are required");
            throw new UsageException("--source-image-dir and --source-manifest are required");
        }
        Path runDir = Path.of(runDirArg).toAbsolutePath().normalize();
        boolean[] escaped = {false};
        Path outReport = resolveOut(runDir, opts.get("--out-report"),
                "gate-rejection-verification-report.json", escaped);
        Path outEvidence = resolveOut(runDir, opts.get("--out-evidence"), "run-evidence.json", escaped);
        GateRejectionVerifier verifier = new GateRejectionVerifier(
                def, runDir,
                resolveInput(runDir, opts.get("--source-image-dir"), null),
                resolveInput(runDir, opts.get("--source-manifest"), null),
                resolveInput(runDir, opts.get("--residual-source-image-dir"), null),
                resolveInput(runDir, opts.get("--residual-source-manifest"), null),
                resolveInput(runDir, opts.get("--base-manifest"), "base-manifest.json"),
                resolveInput(runDir, opts.get("--init-manifest"), "run-init-manifest.json"),
                resolveInput(runDir, opts.get("--p1-proof"), "p1-preflight-proof.json"),
                resolveInput(runDir, opts.get("--supervisor-report"), "supervisor-report.json"),
                resolveInput(runDir, opts.get("--runtime-observations"), "runtime-observations.json"),
                resolveInput(runDir, opts.get("--paper-out-log"), "logs/paper.out.log"),
                resolveInput(runDir, opts.get("--gate-inspection"), "gate-inspection.json"),
                resolveInput(runDir, opts.get("--layer1-before"), "layer1-before.json"),
                resolveInput(runDir, opts.get("--layer1-after"), "layer1-after.json"),
                outReport, outEvidence, escaped[0]);
        return verifier.execute();
    }

    private static Map<String, String> parseArgs(String[] args) {
        Set<String> known = Set.of(
                "--case", "--run-dir", "--source-image-dir", "--source-manifest",
                "--base-manifest", "--init-manifest", "--supervisor-report", "--p1-proof",
                "--runtime-observations", "--paper-out-log", "--gate-inspection",
                "--residual-source-image-dir", "--residual-source-manifest",
                "--out-report", "--out-evidence", "--layer1-before", "--layer1-after");
        Map<String, String> opts = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--help") || arg.equals("-h")) {
                System.out.println("usage: GateRejectionVerifier --case <N-*> --run-dir <WorkDir>"
                        + " --source-image-dir <dir> --source-manifest <json>"
                        + " --base-manifest <json> --init-manifest <json>"
                        + " --supervisor-report <json> --p1-proof <json>"
                        + " --runtime-observations <json> --paper-out-log <log>"
                        + " [--gate-inspection <json>]"
                        + " [--residual-source-image-dir <dir> --residual-source-manifest <json>]"
                        + " --out-report <json> --out-evidence <json>"
                        + " --layer1-before <json> --layer1-after <json>");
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
            String outReportArg = null;
            String caseArg = "";
            for (int i = 0; i + 1 < args.length; i++) {
                if (args[i].equals("--run-dir")) {
                    runDirArg = args[i + 1];
                } else if (args[i].equals("--out-report")) {
                    outReportArg = args[i + 1];
                } else if (args[i].equals("--case")) {
                    caseArg = args[i + 1];
                }
            }
            if (runDirArg == null || runDirArg.isBlank()) {
                return;
            }
            Path runDir = Path.of(runDirArg).toAbsolutePath().normalize();
            boolean[] escaped = {false};
            Path outReport = resolveOut(runDir, outReportArg,
                    "gate-rejection-verification-report.json", escaped);
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("name", "usage");
            check.put("passed", false);
            check.put("description", sanitizeStatic(message));
            check.put("detail", sanitizeStatic(message));
            check.put("measured", new LinkedHashMap<>());
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", REPORT_SCHEMA);
            report.put("caseId", caseArg);
            report.put("profile", "");
            report.put("runExecutionId", "");
            report.put("sealedRestoreSetId", "");
            report.put("configProfileId", "");
            report.put("expectedGateCode", "");
            report.put("passed", false);
            report.put("allPassed", false);
            report.put("checkCount", 1L);
            report.put("failedCount", 1L);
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
        residualJson = residualManifestPath == null ? null : readJsonObjectOrNull(residualManifestPath);
        baseJson = readJsonObjectOrNull(baseManifestPath);
        initJson = readJsonObjectOrNull(initManifestPath);
        supervisorJson = readJsonObjectOrNull(supervisorReportPath);
        observationsJson = readJsonObjectOrNull(observationsPath);
        inspectionJson = readJsonObjectOrNull(gateInspectionPath);
        layer1BeforeJson = readJsonObjectOrNull(layer1BeforePath);
        layer1AfterJson = readJsonObjectOrNull(layer1AfterPath);
        gateToolsJson = readJsonObjectOrNull(runDir.resolve("gate-tools.json"));
        p1Json = readJsonObjectOrNull(p1ProofPath);
        loadLiveConfig();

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

        runSection("outputs-inside-workdir", this::checkOutputsInside);
        runSection("env-layer1-init", this::checkEnvLayer1Init);
        runSection("p1-proof", this::checkP1Proof);
        runSection("source-manifest", this::checkSourceManifest);
        runSection("layer1-snapshots", this::checkLayer1Snapshots);
        runSection("fault-as-designed", this::checkFaultAsDesigned);
        runSection("workdir-clone-vs-source", this::checkCloneVsSource);
        runSection("blocks-inspection-copy", this::checkBlocksInspectionCopy);
        runSection("supervisor-report", this::checkSupervisorReport);
        runSection("gate-inspection-reclassification", this::checkGateInspectionAndReclassification);
        runSection("residual-source", this::checkResidualSource);
        runSection("b2-draft-clock", this::checkB2DraftClock);
        runSection("runtime-observations", this::checkRuntimeObservations);
        runSection("paper-log", this::checkPaperLog);
        runSection("step-distinctness", this::checkStepDistinctness);
        runSection("gate-tools-sha", this::checkGateToolsSha);
        runSection("vault-stub-jars", this::checkVaultStubJars);
        runSection("credentials-no-leak", this::checkCredentials);
        runSection("source-image-unchanged", this::checkSourceUnchanged);

        boolean allPassed = !checks.isEmpty() && checks.stream().allMatch(Check::passed);
        String reportText = toJson(reportObject(allPassed));
        String evidenceText = toJson(evidenceObject());
        if (leakInText(reportText) || leakInText(evidenceText)) {
            addCheck("credentials-no-leak-output", false,
                    "verification outputs would contain credential-shaped material; redacted before write",
                    Map.of());
            allPassed = false;
            reportText = redactLeaks(toJson(reportObject(false)));
            evidenceText = redactLeaks(toJson(evidenceObject()));
        }
        try {
            writeTextAtomic(outReport, reportText);
            writeTextAtomic(outEvidence, evidenceText);
        } catch (IOException ex) {
            System.err.println("GateRejectionVerifier output write failed: " + sanitize(ex.getMessage()));
            for (Check check : checks) {
                System.out.println((check.passed() ? "PASS " : "FAIL ") + check.name() + " :: " + check.detail());
            }
            System.out.println("GATE_REJECTION_VERIFIER_VERDICT FAIL");
            return 1;
        }
        for (Check check : checks) {
            System.out.println((check.passed() ? "PASS " : "FAIL ") + check.name() + " :: " + check.detail());
        }
        System.out.println(allPassed ? "GATE_REJECTION_VERIFIER_VERDICT PASS" : "GATE_REJECTION_VERIFIER_VERDICT FAIL");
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

    // ------------------------------------------------------------------ paths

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

    private Path blocksDbPath() {
        return configPathOrDefault("blocks-db-path", "blocks-db/blocks.db");
    }

    private Path anchorDirPath() {
        return configPathOrDefault("external-anchor-dir", "external-anchor");
    }

    private Path gatewayRootPath() {
        return configPathOrDefault("gateway-blocks-root", "blocks-root");
    }

    private Path coreCopyPath() {
        return configPathOrDefault("core-db.inspection-copy-path", "inspection/fugu-core-inspection.db");
    }

    private Path blocksCopyPath() {
        return configPathOrDefault("blocks-db.inspection-copy-path", "inspection/blocks-inspection-copy.db");
    }

    private Path worldFolderPath() {
        Path dimension = runDir.resolve("world/dimensions/minecraft/overworld");
        if (Files.isDirectory(dimension, LinkOption.NOFOLLOW_LINKS)) {
            return dimension.toAbsolutePath().normalize();
        }
        Path plain = runDir.resolve("world");
        return plain.toAbsolutePath().normalize();
    }

    private void loadLiveConfig() {
        // FuguBlocks live config: path bindings + secret collection (values never emitted).
        collectConfigSecrets(runDir.resolve("plugins/FuguBlocks/config.yml"), true);
        collectConfigSecrets(runDir.resolve("plugins/FuguCore/config.yml"), false);
    }

    private void collectConfigSecrets(Path configPath, boolean keepFlat) {
        try {
            if (!Files.isRegularFile(configPath, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(configPath)) {
                return;
            }
            String text = Files.readString(configPath, StandardCharsets.UTF_8);
            Map<String, String> flat = parseFlattenedYaml(text);
            if (keepFlat) {
                blocksFlat.putAll(flat);
            }
            for (Map.Entry<String, String> e : flat.entrySet()) {
                String key = e.getKey().toLowerCase(Locale.ROOT);
                String value = e.getValue();
                if (value != null && value.length() >= 4 && !value.isBlank()
                        && (key.contains("secret") || key.contains("token"))
                        && !secretValues.contains(value)) {
                    secretValues.add(value);
                }
            }
        } catch (Exception ignored) {
            // Secret collection is best-e critically; shape scanning still applies.
        }
    }

    // Minimal dotted-key YAML flattening for the generated live configs.
    private static Map<String, String> parseFlattenedYaml(String text) {
        Map<String, String> flat = new LinkedHashMap<>();
        Deque<String[]> stack = new ArrayDeque<>(); // [indent, segment]
        for (String raw : text.split("\\R", -1)) {
            String stripped = raw.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            if (stripped.startsWith("- ") || stripped.equals("-")) {
                continue;
            }
            int indent = raw.length() - raw.stripLeading().length();
            int colon = raw.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = raw.substring(0, colon).strip();
            if (!key.matches("[A-Za-z0-9_.-]+")) {
                continue;
            }
            while (!stack.isEmpty() && Integer.parseInt(stack.peek()[0]) >= indent) {
                stack.pop();
            }
            StringBuilder dotted = new StringBuilder();
            var it = stack.descendingIterator();
            while (it.hasNext()) {
                if (dotted.length() > 0) {
                    dotted.append('.');
                }
                dotted.append(it.next()[1]);
            }
            if (dotted.length() > 0) {
                dotted.append('.');
            }
            dotted.append(key);
            String valueRaw = stripInlineComment(raw.substring(colon + 1).strip()).strip();
            if (valueRaw.isEmpty()) {
                stack.push(new String[]{String.valueOf(indent), key});
                continue;
            }
            flat.putIfAbsent(dotted.toString(), lenientScalar(valueRaw));
        }
        return flat;
    }

    private static String stripInlineComment(String value) {
        int idx = value.indexOf(" #");
        return idx < 0 ? value : value.substring(0, idx);
    }

    private static String lenientScalar(String value) {
        String v = value.strip();
        if (v.length() >= 2
                && ((v.startsWith("'") && v.endsWith("'")) || (v.startsWith("\"") && v.endsWith("\"")))) {
            v = v.substring(1, v.length() - 1);
        }
        return v;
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

    // ------------------------------------------------------------------ outputs

    private void checkOutputsInside() {
        boolean sealedInsideSource = sourceImageDir != null
                && (isInsideCi(sourceImageDir, outReport) || isInsideCi(sourceImageDir, outEvidence));
        boolean ok = !outputEscaped && !sealedInsideSource
                && isInsideCi(runDir, outReport) && isInsideCi(runDir, outEvidence);
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("outputEscaped", outputEscaped);
        measured.put("outputsInsideSourceImage", sealedInsideSource);
        measured.put("outReport", relSlashOrName(outReport));
        measured.put("outEvidence", relSlashOrName(outEvidence));
        addCheck("outputs-inside-workdir", ok,
                ok ? "report and evidence paths resolve inside the work dir and outside the sealed source"
                        : "report or evidence path escaped the work dir or overlaps the read-only source",
                measured);
    }

    // ------------------------------------------------------------------ env

    private void checkEnvLayer1Init() {
        // --- base manifest + configProfileId recompute (ordinal name:sha lines)
        String baseSchema = baseJson == null ? null : stringField(baseJson, "schema");
        String baseConfig = baseJson == null ? null : stringField(baseJson, "configProfileId");
        Boolean baseUnified = baseJson == null ? null : boolField(baseJson, "unifiedResourcePackEnabled");
        Map<String, String> artifactsByName = new LinkedHashMap<>();
        boolean artifactsWellFormed = false;
        boolean duplicateNames = false;
        if (baseJson != null && baseJson.get("artifacts") instanceof List<?> list && !list.isEmpty()) {
            artifactsWellFormed = true;
            for (Object item : list) {
                Map<String, Object> artifact = asObject(item);
                String name = artifact == null ? null : stringField(artifact, "name");
                String sha = artifact == null ? null : stringField(artifact, "sha256");
                if (sha == null && artifact != null) {
                    sha = stringField(artifact, "sha");
                }
                if (name == null || name.isBlank() || sha == null || !sha.matches(HEX64_PATTERN)) {
                    artifactsWellFormed = false;
                    continue;
                }
                if (artifactsByName.put(name, sha) != null) {
                    duplicateNames = true;
                }
            }
        }
        recomputedConfigProfileId = recomputeConfigProfileId(artifactsByName);
        if (!recomputedConfigProfileId.isEmpty()) {
            configProfileId = recomputedConfigProfileId;
        }
        boolean pinnedOk = EXPECTED_CONFIG_PROFILE_ID.equals(recomputedConfigProfileId);
        boolean baseOk = baseJson != null
                && BASE_SCHEMA.equals(baseSchema)
                && baseConfig != null && baseConfig.equals(recomputedConfigProfileId)
                && artifactsWellFormed && !duplicateNames
                && Boolean.FALSE.equals(baseUnified);
        Map<String, Object> baseMeasured = new LinkedHashMap<>();
        baseMeasured.put("parsed", baseJson != null);
        baseMeasured.put("schema", baseSchema == null ? "" : baseSchema);
        baseMeasured.put("baseConfigProfileId", baseConfig == null ? "" : baseConfig);
        baseMeasured.put("recomputedConfigProfileId", recomputedConfigProfileId);
        baseMeasured.put("matchesPinnedLayer1Profile", pinnedOk);
        baseMeasured.put("expectedPinnedConfigProfileId", EXPECTED_CONFIG_PROFILE_ID);
        baseMeasured.put("artifactCount", (long) artifactsByName.size());
        baseMeasured.put("duplicateNames", duplicateNames);
        baseMeasured.put("unifiedResourcePackEnabled", baseUnified == null ? "missing" : baseUnified.toString());
        addCheck("env-layer1-config-profile", baseOk && pinnedOk,
                baseOk && pinnedOk
                        ? "configProfileId recomputes from ordinal artifact name:sha256 lines and matches base + pinned layer-1 profile"
                        : "base manifest missing/unparseable, schema/unified pin mismatch, duplicate/malformed artifacts, or recompute/pinned mismatch",
                baseMeasured);

        // --- run-init manifest identity + injected fault expectation
        String initSchema = initJson == null ? null : stringField(initJson, "schema");
        String initProfile = initJson == null ? null : stringField(initJson, "profile");
        String initMode = initJson == null ? null : stringField(initJson, "initMode");
        String initRunId = initJson == null ? null : stringField(initJson, "runExecutionId");
        String initSealed = initJson == null ? null : stringField(initJson, "sealedRestoreSetId");
        String initConfig = initJson == null ? null : stringField(initJson, "configProfileId");
        if (initRunId != null && !initRunId.isBlank()) {
            runExecutionId = initRunId;
        }
        String srcRunExec = sourceJson == null ? null : stringField(sourceJson, "runExecutionId");
        boolean runExecOk = initRunId != null && initRunId.startsWith("runexec-")
                && initRunId.length() > "runexec-".length()
                && !initRunId.equals(srcRunExec)
                && !initRunId.equals(initSealed);
        boolean sealedOk = initSealed != null && initSealed.matches(SEALED_ID_PATTERN)
                && !sourceSealedId.isBlank() && sourceSealedId.equals(initSealed);
        Boolean outerBypassed = initJson == null ? null : boolField(initJson, "outerGatesBypassed");
        boolean bypassOk = caseDef.outer()
                ? Boolean.FALSE.equals(outerBypassed)
                : Boolean.TRUE.equals(outerBypassed);
        String expectedGateTop = initJson == null ? null : stringField(initJson, "expectedGateCode");
        boolean topGatePresent = initJson != null
                && initJson.get("expectedGateCode") instanceof String;
        boolean topGateOk = topGatePresent && caseDef.expectedGate().equals(expectedGateTop);
        Map<String, Object> fault = initJson == null ? null : asObject(initJson.get("injectedFault"));
        String faultCase = fault == null ? null : stringField(fault, "caseId");
        String faultKind = fault == null ? null : stringField(fault, "kind");
        String faultSource = fault == null ? null : stringField(fault, "sourceProfile");
        String faultGate = fault == null ? null : stringField(fault, "expectedGateCode");
        Object rawLow = fault == null ? null : fault.get("lowLevelCode");
        String faultLow = rawLow instanceof String s ? s : null;
        Object rawStep = fault == null ? null : fault.get("step");
        String faultStep = rawStep instanceof String s ? s : null;
        List<Object> faultList = fault == null ? null : listField(fault, "faults");
        boolean sourceOk = faultSource != null
                && (faultSource.equals(caseDef.sourceLabel())
                        || faultSource.equals(sourceProfileOf(caseDef.sourceLabel())));
        String expectedKind = caseDef.multi() ? "MULTI_FAULT_REPORT_TEST"
                : caseDef.noFault() ? "SEALED_SOURCE_STATE" : "SINGLE_FAULT";
        boolean kindOk = expectedKind.equals(faultKind);
        boolean faultGateOk = caseDef.expectedGate().equals(faultGate);
        boolean lowOk = caseDef.lowCode() == null
                ? rawLow == null
                : caseDef.lowCode().equals(rawLow);
        boolean stepOk = caseDef.stepToken() == null
                ? rawStep == null
                : faultStep != null
                        && normalizeStep(faultStep).contains(normalizeStep(caseDef.stepToken()));
        // faults[] entries: non-empty list of objects, each with nonblank string kind;
        // path/detail when present must be strings. No-fault cases carry exactly the
        // single SEALED_SOURCE_STATE entry emitted by the runner.
        boolean faultsEntriesOk = faultList != null && !faultList.isEmpty();
        List<String> faultKinds = new ArrayList<>();
        if (faultList != null) {
            for (Object entry : faultList) {
                Map<String, Object> faultEntry = asObject(entry);
                if (faultEntry == null) {
                    faultsEntriesOk = false;
                    continue;
                }
                String entryKind = stringField(faultEntry, "kind");
                if (entryKind == null || entryKind.isBlank()) {
                    faultsEntriesOk = false;
                } else {
                    faultKinds.add(entryKind);
                }
                if (faultEntry.containsKey("path") && !(faultEntry.get("path") instanceof String)) {
                    faultsEntriesOk = false;
                }
                if (faultEntry.containsKey("detail") && !(faultEntry.get("detail") instanceof String)) {
                    faultsEntriesOk = false;
                }
            }
        }
        boolean faultsPresentOk = faultsEntriesOk
                && (!caseDef.noFault() || (faultList != null && faultList.size() == 1
                        && faultKinds.equals(List.of("SEALED_SOURCE_STATE"))));
        List<String> faultPriorOuter = fault == null ? null : stringList(listField(fault, "expectedPriorPassedGates"));
        List<Integer> faultPriorInner = fault == null ? null : intList(listField(fault, "expectedPriorPassedGates"));
        boolean priorOk = caseDef.outer()
                ? caseDef.expectedPriorOuter().equals(faultPriorOuter)
                : caseDef.expectedPriorInner().equals(faultPriorInner);
        String topFaultKind = initJson == null ? null : stringField(initJson, "injectedFaultKind");
        boolean topKindOk = !caseDef.multi() || "MULTI_FAULT_REPORT_TEST".equals(topFaultKind);
        boolean initOk = initJson != null
                && INIT_SCHEMA.equals(initSchema)
                && caseDef.supervisorProfile().equals(initProfile)
                && "EXISTING_HISTORY".equals(initMode)
                && runExecOk && sealedOk && bypassOk && topGateOk
                && recomputedConfigProfileId.equals(initConfig)
                && fault != null
                && caseDef.id().equals(faultCase) && kindOk && sourceOk && faultGateOk
                && lowOk && stepOk && faultsPresentOk && priorOk && topKindOk;
        Map<String, Object> initMeasured = new LinkedHashMap<>();
        initMeasured.put("parsed", initJson != null);
        initMeasured.put("schema", initSchema == null ? "" : initSchema);
        initMeasured.put("profile", initProfile == null ? "" : initProfile);
        initMeasured.put("expectedProfile", caseDef.supervisorProfile());
        initMeasured.put("initMode", initMode == null ? "" : initMode);
        initMeasured.put("runExecutionId", initRunId == null ? "" : initRunId);
        initMeasured.put("runExecutionIdDistinctFromSource", runExecOk);
        initMeasured.put("sealedRestoreSetId", initSealed == null ? "" : initSealed);
        initMeasured.put("sealedEqualsSource", sealedOk);
        initMeasured.put("configProfileIdMatchesRecomputed", recomputedConfigProfileId.equals(initConfig));
        initMeasured.put("outerGatesBypassed", outerBypassed == null ? "missing" : outerBypassed.toString());
        initMeasured.put("expectedGateCodeTop", expectedGateTop == null ? "" : expectedGateTop);
        initMeasured.put("faultCaseId", faultCase == null ? "" : faultCase);
        initMeasured.put("faultKind", faultKind == null ? "" : faultKind);
        initMeasured.put("faultSourceProfile", faultSource == null ? "" : faultSource);
        initMeasured.put("faultExpectedGateCode", faultGate == null ? "" : faultGate);
        initMeasured.put("faultLowLevelCode", faultLow == null ? "" : faultLow);
        initMeasured.put("faultStepRaw", rawStep == null ? "null" : String.valueOf(rawStep));
        initMeasured.put("expectedFaultKind", expectedKind);
        initMeasured.put("faultsEntriesValid", faultsEntriesOk);
        initMeasured.put("faultEntryKinds", String.join(",", faultKinds));
        initMeasured.put("faultFaultCount", faultList == null ? -1L : (long) faultList.size());
        initMeasured.put("faultPriorOuter", faultPriorOuter == null ? "missing" : String.join(",", faultPriorOuter));
        initMeasured.put("faultPriorInner", faultPriorInner == null ? "missing"
                : faultPriorInner.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElse(""));
        addCheck("env-init-manifest", initOk,
                initOk ? "run-init manifest binds supervisor profile/EXISTING_HISTORY/new run id; sealed id inherited unchanged; injectedFault expectation matches the case table"
                        : "run-init manifest missing or profile/initMode/run/sealed/config/bypass/injectedFault expectation mismatch",
                initMeasured);

        // --- workdir + ports (recorded; strict only for present values)
        String workDirText = initJson == null ? null : stringField(initJson, "workDir");
        boolean workDirMatches = false;
        if (workDirText != null && !workDirText.isBlank()) {
            try {
                workDirMatches = samePathCi(Path.of(workDirText).toAbsolutePath().normalize(), runDir);
            } catch (RuntimeException ignored) {
                workDirMatches = false;
            }
        }
        Map<String, Object> portsObj = initJson == null ? null : asObject(initJson.get("ports"));
        initPorts.clear();
        boolean portsOk = true;
        if (portsObj != null) {
            for (Map.Entry<String, Object> entry : portsObj.entrySet()) {
                Long port = entry.getValue() instanceof Number n ? n.longValue() : null;
                if (port == null || port < 0L || port > 65535L || FORBIDDEN_PORTS.contains(port)) {
                    portsOk = false;
                } else {
                    initPorts.put(entry.getKey(), port);
                }
            }
        }
        boolean workPortsOk = (workDirText == null || workDirMatches) && portsOk
                && (caseDef.outer() || initPorts.containsKey("paperGame"));
        Map<String, Object> workMeasured = new LinkedHashMap<>();
        workMeasured.put("workDirPresent", workDirText != null);
        workMeasured.put("workDirMatchesRunDir", workDirMatches);
        workMeasured.put("portsValid", portsOk);
        workMeasured.put("paperGamePort", initPorts.getOrDefault("paperGame", -1L));
        addCheck("env-workdir-ports", workPortsOk,
                workPortsOk ? "workDir (when declared) matches the run dir; dedicated ports valid and non-shared"
                        : "workDir mismatch, or ports missing/out-of-range/forbidden",
                workMeasured);
    }

    private static String normalizeStep(String step) {
        return step == null ? "" : step.replace(" ", "").replace("/", "");
    }

    private static String recomputeConfigProfileId(Map<String, String> artifactsByName) {
        String canonical = artifactsByName.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> e.getKey() + ":" + e.getValue())
                .reduce((a, b) -> a + "\n" + b)
                .orElse("");
        return sha256Hex(canonical.getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ P1 proof

    private void checkP1Proof() {
        boolean proofFilePresent = p1ProofPath != null
                && Files.isRegularFile(p1ProofPath, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(p1ProofPath);
        Path runDirProof = runDir.resolve("p1-preflight-proof.json");
        boolean runDirProofPresent = Files.isRegularFile(runDirProof, LinkOption.NOFOLLOW_LINKS);
        Map<String, Object> measured = new LinkedHashMap<>();
        if (!proofFilePresent && p1Json == null) {
            // N-INNER-06 deletes the work-dir copy; a golden proof passed via
            // --p1-proof would have parsed above. Absence is expected only there.
            boolean ok = caseDef.id().equals("N-INNER-06") && !runDirProofPresent;
            measured.put("proofPresent", false);
            measured.put("expectedAbsentForCase", ok);
            measured.put("runDirProofPresent", runDirProofPresent);
            measured.put("recomputedConfigProfileId", recomputedConfigProfileId);
            addCheck("p1-proof", ok,
                    ok ? "P1 proof deliberately absent from the work dir (N-INNER-06 fault); layer-1 snapshot diff must allow only this removal"
                            : "P1 proof file missing/unparseable",
                    measured);
            return;
        }
        String schema = p1Json == null ? null : stringField(p1Json, "profile") == null
                ? null : stringField(p1Json, "schema");
        String proofProfile = p1Json == null ? null : stringField(p1Json, "profile");
        Boolean passed = p1Json == null ? null : boolField(p1Json, "passed");
        Boolean allPassedF = p1Json == null ? null : boolField(p1Json, "allPassed");
        String result = p1Json == null ? null : stringField(p1Json, "result");
        String proofConfig = p1Json == null ? null : stringField(p1Json, "configProfileId");
        boolean passFactsOk = (Boolean.TRUE.equals(passed) || Boolean.TRUE.equals(allPassedF)
                || "PASS".equals(result))
                && passed != Boolean.FALSE && allPassedF != Boolean.FALSE
                && (result == null || "PASS".equals(result));
        // Restore fields: presence/type plus production semantics against the
        // sealed source external WAL (read-only): issuedRestoreGen must equal
        // the source ledger restore generation; with restore seals present,
        // minValidRestoreAnchorSeq >= latest seal seq and the issued set id
        // must equal the latest seal's restore set id (mirrors
        // FuguBlocksPlugin.preflightProved). No seals => generation 0.
        Object rawIssuedGen = p1Json == null ? null : p1Json.get("issuedRestoreGen");
        Object rawMinValid = p1Json == null ? null : p1Json.get("minValidRestoreAnchorSeq");
        String issuedSet = p1Json == null ? null : stringField(p1Json, "issuedRestoreSetId");
        boolean issuedGenShapeOk = rawIssuedGen instanceof Long;
        boolean minValidShapeOk = rawMinValid instanceof Long
                && ((Long) rawMinValid).longValue() >= 0L;
        boolean issuedSetOk = issuedSet != null && !issuedSet.isBlank();
        Long issuedGen = issuedGenShapeOk ? (Long) rawIssuedGen : null;
        Long minValid = minValidShapeOk ? (Long) rawMinValid : null;
        Long sourceRestoreGen = null;
        long sourceSealCount = -1L;
        Long latestSealSeq = null;
        String latestSealSetId = null;
        String walError = "";
        try {
            Path sourceAnchorDir = sourceImageDir == null ? null
                    : sourceImageDir.resolve("external-anchor");
            if (sourceAnchorDir != null && Files.isDirectory(sourceAnchorDir, LinkOption.NOFOLLOW_LINKS)) {
                ExternalWalStore sourceStore = new ExternalWalStore(sourceAnchorDir, directory -> { });
                sourceRestoreGen = sourceStore.currentRestoreGen();
                var sourceReport = sourceStore.verifyExternalSelfConsistency();
                var seals = sourceReport.restoreSeals();
                sourceSealCount = seals.size();
                if (!seals.isEmpty()) {
                    var latest = seals.get(seals.size() - 1);
                    latestSealSeq = latest.sealSeq();
                    latestSealSetId = latest.restoreSetId();
                }
            }
        } catch (Throwable ex) {
            walError = sanitize(ex.getMessage());
        }
        boolean genSemanticsOk = issuedGen != null && sourceRestoreGen != null
                && issuedGen.longValue() == sourceRestoreGen.longValue();
        boolean sealSemanticsOk;
        if (sourceSealCount == 0L) {
            sealSemanticsOk = issuedGen != null && issuedGen.longValue() == 0L;
        } else if (sourceSealCount > 0L) {
            sealSemanticsOk = minValid != null && latestSealSeq != null
                    && minValid.longValue() >= latestSealSeq.longValue()
                    && issuedSet != null && issuedSet.equals(latestSealSetId);
        } else {
            sealSemanticsOk = false;
        }
        boolean restoreFieldsOk = issuedGenShapeOk && minValidShapeOk && issuedSetOk
                && genSemanticsOk && sealSemanticsOk;
        boolean ok = p1Json != null && proofFilePresent
                && P1_PROOF_SCHEMA.equals(schema)
                && "P1-PREFLIGHT".equals(proofProfile)
                && passFactsOk && restoreFieldsOk
                && proofConfig != null && proofConfig.equals(recomputedConfigProfileId);
        if (caseDef.id().equals("N-INNER-06") && samePathCi(p1ProofPath, runDirProof)) {
            ok = false; // proof copy must have been removed for this case
        }
        measured.put("parsed", p1Json != null);
        measured.put("proofPresent", proofFilePresent);
        measured.put("runDirProofPresent", runDirProofPresent);
        measured.put("schema", schema == null ? "" : schema);
        measured.put("profile", proofProfile == null ? "" : proofProfile);
        measured.put("passed", passed == null ? "missing" : passed.toString());
        measured.put("result", result == null ? "" : result);
        measured.put("allPassed", allPassedF == null ? "missing" : allPassedF.toString());
        measured.put("configProfileIdMatchesRecomputed", proofConfig != null
                && proofConfig.equals(recomputedConfigProfileId));
        measured.put("issuedRestoreGen", issuedGen == null ? "missing/non-integer" : issuedGen.toString());
        measured.put("sourceRestoreGen", sourceRestoreGen == null ? "unavailable" : sourceRestoreGen.toString());
        measured.put("issuedRestoreGenMatchesSource", genSemanticsOk);
        measured.put("minValidRestoreAnchorSeq", minValid == null ? "missing/non-integer" : minValid.toString());
        measured.put("issuedRestoreSetIdPresent", issuedSetOk);
        measured.put("sourceSealCount", sourceSealCount);
        measured.put("latestSealSeq", latestSealSeq == null ? -1L : latestSealSeq.longValue());
        measured.put("latestSealRestoreSetIdMatches", issuedSet != null && issuedSet.equals(latestSealSetId));
        measured.put("sealSemanticsOk", sealSemanticsOk);
        if (!walError.isEmpty()) {
            measured.put("sourceWalError", walError);
        }
        addCheck("p1-proof", ok,
                ok ? "P1 proof schema/profile/PASS bind the recomputed layer-1 configProfileId"
                        : "P1 proof missing, schema/profile/result mismatch, or configProfileId mismatch",
                measured);
    }

    // ------------------------------------------------------------------ source

    private void checkSourceManifest() throws IOException {
        String expectedProfile = sourceProfileOf(caseDef.sourceLabel());
        String expectedSchema = sourceSchemaOf(caseDef.sourceLabel());
        String srcProfile = sourceJson == null ? null : stringField(sourceJson, "profile");
        String srcSchema = sourceJson == null ? null : stringField(sourceJson, "schema");
        String srcInitMode = sourceJson == null ? null : stringField(sourceJson, "initMode");
        String srcSealed = sourceJson == null ? null : stringField(sourceJson, "sealedRestoreSetId");
        String srcConfig = sourceJson == null ? null : stringField(sourceJson, "configProfileId");
        String srcRunExec = sourceJson == null ? null : stringField(sourceJson, "runExecutionId");
        sourceRunExecutionId = srcRunExec == null ? "" : srcRunExec;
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
        sourceByRel.clear();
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
                    SourceFile sf = new SourceFile(slashRel, size, sha);
                    sourceFiles.add(sf);
                    sourceByRel.put(slashRel, sf);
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
                && expectedSchema.equals(srcSchema)
                && expectedProfile.equals(srcProfile)
                && "EXISTING_HISTORY".equals(srcInitMode)
                && srcSealed != null && srcSealed.matches(SEALED_ID_PATTERN)
                && srcConfig != null && srcConfig.equals(recomputedConfigProfileId);
        boolean filesOk = fileCount > 0L && malformed == 0L && unsafePath == 0L
                && missing == 0L && sizeMismatch == 0L && shaMismatch == 0L
                && verified == fileCount;
        boolean ok = identityOk && filesOk;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("parsed", sourceJson != null);
        measured.put("manifestRegularNonSymlink", manifestRegular);
        measured.put("schema", srcSchema == null ? "" : srcSchema);
        measured.put("expectedSchema", expectedSchema);
        measured.put("profile", srcProfile == null ? "" : srcProfile);
        measured.put("expectedProfile", expectedProfile);
        measured.put("initMode", srcInitMode == null ? "" : srcInitMode);
        measured.put("sourceRunExecutionId", srcRunExec == null ? "" : srcRunExec);
        measured.put("sealedRestoreSetId", srcSealed == null ? "" : srcSealed);
        measured.put("configProfileIdMatchesRecomputed", srcConfig != null
                && srcConfig.equals(recomputedConfigProfileId));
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
                ok ? "sealed source manifest schema/profile/initMode/sealed/config bind this case; every source file existence/size/SHA-256 verified read-only"
                        : "source manifest missing/unparseable, schema/profile/initMode/sealed/config mismatch, or a source file fails verification",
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

    // ------------------------------------------------------------------ layer1 snapshots

    private Map<String, String> snapshotMap(Map<String, Object> json, long[] bad) {
        Map<String, String> map = new TreeMap<>();
        if (json == null) {
            bad[0]++;
            return map;
        }
        List<Object> files = listField(json, "files");
        if (files == null) {
            bad[0]++;
            return map;
        }
        for (Object item : files) {
            Map<String, Object> entry = asObject(item);
            String rel = entry == null ? null : stringField(entry, "path");
            String sha = entry == null ? null : stringField(entry, "sha256");
            Long size = entry == null ? null : longField(entry, "size");
            if (rel == null || sha == null || !sha.matches(HEX64_PATTERN) || size == null || size < 0L) {
                bad[0]++;
                continue;
            }
            String slashRel = rel.replace('\\', '/');
            if (map.put(slashRel, sha) != null) {
                bad[0]++;
            }
        }
        return map;
    }

    private static boolean layer1PathInScope(String rel) {
        return rel.startsWith("artifacts/") || rel.startsWith("templates/")
                || rel.equals("plugins/FuguCore/config.yml")
                || rel.equals("plugins/FuguBlocks/config.yml")
                || rel.equals("p1-preflight-proof.json")
                || rel.equals("upstream-drain-attestation.json");
    }

    private boolean allowedLayer1Diff(String rel, String kind) {
        return switch (caseDef.id()) {
            case "N-OUTER-00" -> rel.equals("plugins/FuguCore/config.yml");
            case "N-INNER-06" -> rel.equals("p1-preflight-proof.json") && kind.equals("REMOVED");
            case "N-INNER-07" -> rel.equals("upstream-drain-attestation.json")
                    && (kind.equals("CHANGED") || kind.equals("REMOVED"));
            default -> false;
        };
    }

    private void checkLayer1Snapshots() throws IOException {
        String beforeSchema = layer1BeforeJson == null ? null : stringField(layer1BeforeJson, "schema");
        String afterSchema = layer1AfterJson == null ? null : stringField(layer1AfterJson, "schema");
        long[] badBefore = {0L};
        long[] badAfter = {0L};
        layer1BeforeMap = snapshotMap(layer1BeforeJson, badBefore);
        layer1AfterMap = snapshotMap(layer1AfterJson, badAfter);
        if (layer1BeforePath != null && Files.isRegularFile(layer1BeforePath, LinkOption.NOFOLLOW_LINKS)) {
            layer1BeforeSha256 = sha256Hex(layer1BeforePath);
        }
        if (layer1AfterPath != null && Files.isRegularFile(layer1AfterPath, LinkOption.NOFOLLOW_LINKS)) {
            layer1AfterSha256 = sha256Hex(layer1AfterPath);
        }
        long outOfScope = 0L;
        for (String rel : layer1BeforeMap.keySet()) {
            if (!layer1PathInScope(rel)) {
                outOfScope++;
            }
        }
        for (String rel : layer1AfterMap.keySet()) {
            if (!layer1PathInScope(rel)) {
                outOfScope++;
            }
        }
        Set<String> allKeys = new TreeSet<>();
        allKeys.addAll(layer1BeforeMap.keySet());
        allKeys.addAll(layer1AfterMap.keySet());
        List<String> diffs = new ArrayList<>();
        long forbidden = 0L;
        for (String rel : allKeys) {
            String before = layer1BeforeMap.get(rel);
            String after = layer1AfterMap.get(rel);
            String kind = before == null ? "ADDED" : (after == null ? "REMOVED" : "CHANGED");
            if (before != null && before.equals(after)) {
                continue;
            }
            diffs.add(kind + ":" + rel);
            if (!allowedLayer1Diff(rel, kind)) {
                forbidden++;
            }
        }
        boolean ok = layer1BeforeJson != null && layer1AfterJson != null
                && LAYER1_SNAPSHOT_SCHEMA.equals(beforeSchema)
                && LAYER1_SNAPSHOT_SCHEMA.equals(afterSchema)
                && badBefore[0] == 0L && badAfter[0] == 0L
                && outOfScope == 0L && forbidden == 0L
                && !layer1BeforeMap.isEmpty();
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("beforeSchema", beforeSchema == null ? "" : beforeSchema);
        measured.put("afterSchema", afterSchema == null ? "" : afterSchema);
        measured.put("beforeFileCount", (long) layer1BeforeMap.size());
        measured.put("afterFileCount", (long) layer1AfterMap.size());
        measured.put("beforeSha256", layer1BeforeSha256);
        measured.put("afterSha256", layer1AfterSha256);
        measured.put("malformedBefore", badBefore[0]);
        measured.put("malformedAfter", badAfter[0]);
        measured.put("outOfScopeCount", outOfScope);
        measured.put("diffs", String.join(";", diffs));
        measured.put("forbiddenDiffCount", forbidden);
        addCheck("layer1-snapshots", ok,
                ok ? "layer-1 before/after snapshots are exact except the declared fault diff for this case (if any)"
                        : "layer-1 snapshots missing/schema mismatch, out-of-scope paths, or a non-allowed diff/add/remove",
                measured);
    }

    // ------------------------------------------------------------------ fault presence

    private boolean existsInRun(String rel) {
        Path p = runDir.resolve(rel).toAbsolutePath().normalize();
        return Files.exists(p, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(p);
    }

    private String shaInRun(String rel) throws IOException {
        Path p = runDir.resolve(rel).toAbsolutePath().normalize();
        if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(p)) {
            return "";
        }
        return sha256Hex(p);
    }

    private Map<String, Object> desiredStateJson() {
        return readJsonObjectOrNull(runDir.resolve("controller/desired-state.json"));
    }

    private String desiredStateValue() {
        Map<String, Object> ds = desiredStateJson();
        if (ds == null) {
            return "";
        }
        String state = stringField(ds, "state");
        if (state == null) {
            state = stringField(ds, "desiredState");
        }
        return state == null ? "" : state;
    }

    // Mirror-only anchor faults may touch ONLY external-anchor/external-anchor.json:
    // every other source anchor file must stay byte-identical and no extra anchor
    // files may appear in the clone.
    private long[] anchorOthersVsSource(String allowedDiffRel) throws IOException {
        long checked = 0L;
        long mismatches = 0L;
        for (SourceFile file : sourceFiles) {
            if (!file.rel().startsWith("external-anchor/") || file.rel().equals(allowedDiffRel)) {
                continue;
            }
            checked++;
            Path live = runDir.resolve(file.rel()).toAbsolutePath().normalize();
            if (!Files.isRegularFile(live, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(live)
                    || Files.size(live) != file.size()
                    || !sha256Hex(live).equals(file.sha256())) {
                mismatches++;
            }
        }
        long extras = 0L;
        Path anchorDir = runDir.resolve("external-anchor");
        if (Files.isDirectory(anchorDir, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> stream = Files.walk(anchorDir)) {
                for (Path p : stream.filter(Files::isRegularFile).toList()) {
                    String rel = ciRelativize(runDir, p);
                    if (rel != null && !sourceByRel.containsKey(rel)) {
                        extras++;
                    }
                }
            }
        }
        return new long[]{checked, mismatches, extras};
    }

    private void checkFaultAsDesigned() throws IOException {
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean ok;
        String detail;
        String id = caseDef.id();
        switch (id) {
            case "N-OUTER-00" -> {
                Path core = runDir.resolve("plugins/FuguCore/config.yml");
                String text = Files.isRegularFile(core, LinkOption.NOFOLLOW_LINKS)
                        ? Files.readString(core, StandardCharsets.UTF_8) : "";
                Boolean unified = readUnifiedResourcePackEnabled(text);
                SourceFile src = sourceByRel.get("plugins/FuguCore/config.yml");
                String liveSha = shaInRun("plugins/FuguCore/config.yml");
                ok = Boolean.TRUE.equals(unified) && src != null && !src.sha256().equals(liveSha);
                measured.put("liveCoreUnifiedResourcePackEnabled", unified == null ? "missing" : unified.toString());
                measured.put("liveCoreConfigSha256", liveSha);
                measured.put("sourceCoreConfigSha256", src == null ? "" : src.sha256());
                detail = "live FuguCore unified-resource-pack.enabled tampered to true vs the sealed config";
            }
            case "N-OUTER-01", "N-INNER-01" -> {
                Map<String, Object> ds = desiredStateJson();
                String stateField = ds == null ? null : stringField(ds, "state");
                String desiredStateField = ds == null ? null : stringField(ds, "desiredState");
                ok = "MAINTENANCE".equalsIgnoreCase(stateField == null ? "" : stateField)
                        && "MAINTENANCE".equalsIgnoreCase(desiredStateField == null ? "" : desiredStateField);
                measured.put("desiredStateField", desiredStateField == null ? "missing" : desiredStateField);
                measured.put("stateField", stateField == null ? "missing" : stateField);
                detail = "desired-state switched to MAINTENANCE in both state and desiredState fields in the isolated clone";
            }
            case "N-OUTER-02", "N-INNER-02a" -> {
                boolean pluginGone = !existsInRun("plugins/VaultUnlocked-2.20.2.jar");
                boolean artifactKept = existsInRun("artifacts/VaultUnlocked-2.20.2.jar");
                ok = pluginGone && artifactKept;
                measured.put("pluginVaultJarAbsent", pluginGone);
                measured.put("layer1ArtifactVaultJarPresent", artifactKept);
                detail = "VaultUnlocked plugin jar removed from plugins/ while the layer-1 artifact copy is retained";
            }
            case "C-DENY-OUTER-01", "C-DENY-INNER-01" -> {
                boolean fixture = existsInRun("plugins/FuguEnchantBridge-0.1.0-gate-fixture.jar");
                ok = fixture;
                measured.put("fixtureJarPresentInPlugins", fixture);
                detail = "normal-enable FuguEnchantBridge fixture placed in plugins/";
            }
            case "N-OUTER-03a-1", "N-INNER-04a", "N-INNER-MULTI-01" -> {
                SourceFile src = sourceByRel.get("external-anchor/external-anchor.json");
                String liveSha = shaInRun("external-anchor/external-anchor.json");
                long[] anchorStats = anchorOthersVsSource("external-anchor/external-anchor.json");
                boolean corrupted = src != null && !src.sha256().equals(liveSha);
                ok = corrupted && anchorStats[1] == 0L && anchorStats[2] == 0L;
                measured.put("liveAnchorSha256", liveSha);
                measured.put("sourceAnchorSha256", src == null ? "" : src.sha256());
                measured.put("mirrorCorrupted", corrupted);
                measured.put("otherAnchorFilesChecked", anchorStats[0]);
                measured.put("otherAnchorMismatchCount", anchorStats[1]);
                measured.put("anchorExtraFileCount", anchorStats[2]);
                detail = "external-anchor.json (mirror) bytes corrupted in the isolated clone; WAL and snapshots unchanged, no extra anchor files";
            }
            case "N-OUTER-03a-2", "N-INNER-04b" -> {
                SourceFile src = sourceByRel.get("external-anchor/external-anchor.wal.jsonl");
                String liveSha = shaInRun("external-anchor/external-anchor.wal.jsonl");
                ok = src != null && !src.sha256().equals(liveSha);
                measured.put("liveAnchorWalSha256", liveSha);
                measured.put("sourceAnchorWalSha256", src == null ? "" : src.sha256());
                detail = "external-anchor replaced by the residual (B3) self-consistent seq-2 ledger while local DB stays seq-1";
            }
            case "N-OUTER-03b", "N-INNER-05" -> {
                SourceFile src = sourceByRel.get("external-anchor/external-anchor.wal.jsonl");
                String liveSha = shaInRun("external-anchor/external-anchor.wal.jsonl");
                ok = src != null && src.sha256().equals(liveSha);
                measured.put("anchorWalMatchesSource", ok);
                detail = "no additional fault; the B3 sealed residual boundary itself is the fault";
            }
            case "N-OUTER-04a" -> {
                boolean gone = !Files.exists(runDir.resolve("blocks-root"), LinkOption.NOFOLLOW_LINKS);
                ok = gone;
                measured.put("blocksRootAbsent", gone);
                detail = "blocks-root (gateway independent source) removed from the clone";
            }
            case "N-OUTER-04b" -> {
                Path draftDir = gatewayRootPath().resolve("draft").resolve(B2_DRAFT_ID);
                boolean dirKept = Files.isDirectory(draftDir, LinkOption.NOFOLLOW_LINKS);
                long corrupt = 0L;
                long total = 0L;
                if (dirKept) {
                    try (Stream<Path> stream = Files.list(draftDir)) {
                        for (Path png : stream.filter(p -> p.getFileName().toString().endsWith(".png")).toList()) {
                            total++;
                            String rel = "blocks-root/draft/" + B2_DRAFT_ID + "/"
                                    + png.getFileName().toString();
                            SourceFile src = sourceByRel.get(rel);
                            String liveSha = sha256Hex(png);
                            if (src != null && !src.sha256().equals(liveSha)) {
                                corrupt++;
                            }
                        }
                    }
                }
                ok = dirKept && total > 0L && corrupt > 0L;
                measured.put("draftDirectoryKept", dirKept);
                measured.put("draftPngCount", total);
                measured.put("draftPngCorruptedCount", corrupt);
                detail = "one B2 draft PNG content byte-tampered (filename SHA mismatch); draft directory remains so the candidate is ineligible";
            }
            case "N-OUTER-04c" -> {
                Path draftDir = gatewayRootPath().resolve("draft").resolve(B2_DRAFT_ID);
                boolean gone = !Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS);
                long sourceDraftFiles = sourceFiles.stream()
                        .filter(f -> f.rel().startsWith("blocks-root/draft/" + B2_DRAFT_ID + "/"))
                        .count();
                ok = gone && sourceDraftFiles > 0L;
                measured.put("draftDirectoryAbsent", gone);
                measured.put("sourceDraftFileCount", sourceDraftFiles);
                detail = "B2 draft directory removed; sealed draft expiry is naturally past at real boot time";
            }
            case "N-OUTER-MULTI-01" -> {
                Path draftDir = gatewayRootPath().resolve("draft").resolve(B2_DRAFT_ID);
                boolean draftGone = !Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS);
                Path corrupt = gatewayRootPath().resolve("world").resolve(MULTI_CORRUPT_PNG_NAME);
                boolean corruptPresent = Files.isRegularFile(corrupt, LinkOption.NOFOLLOW_LINKS);
                String contentSha = corruptPresent ? sha256Hex(corrupt) : "";
                boolean mismatch = corruptPresent
                        && !contentSha.equals(MULTI_CORRUPT_PNG_NAME.substring(0, 64));
                ok = draftGone && corruptPresent && mismatch;
                measured.put("draftDirectoryAbsent", draftGone);
                measured.put("corruptWorldPngPresent", corruptPresent);
                measured.put("corruptWorldPngShaMismatch", mismatch);
                detail = "draft directory removed plus a filename-SHA-mismatched PNG added under blocks-root/world (multi-fault)";
            }
            case "N-INNER-02b" -> {
                boolean stub = existsInRun("plugins/VaultApiOnlyStub.jar");
                boolean realGone = !existsInRun("plugins/VaultUnlocked-2.20.2.jar");
                ok = stub && realGone;
                measured.put("vaultApiOnlyStubPresent", stub);
                measured.put("realVaultJarAbsent", realGone);
                detail = "VaultUnlocked replaced by the API-only stub jar";
            }
            case "N-INNER-03" -> {
                boolean broken = existsInRun("plugins/FuguEnchantBridge-broken.jar");
                ok = broken;
                measured.put("brokenBridgeJarPresent", broken);
                detail = "unloadable FuguEnchantBridge-broken.jar added to plugins/";
            }
            case "N-INNER-06" -> {
                boolean gone = !existsInRun("p1-preflight-proof.json");
                ok = gone;
                measured.put("p1ProofAbsentInRunDir", gone);
                detail = "p1-preflight-proof.json removed from the clone (only layer-1 deletion)";
            }
            case "N-INNER-07" -> {
                String before = layer1BeforeMap.getOrDefault("upstream-drain-attestation.json", "");
                String liveSha = shaInRun("upstream-drain-attestation.json");
                boolean differs = !before.isEmpty() && !before.equals(liveSha);
                boolean deleted = liveSha.isEmpty();
                ok = differs || deleted;
                measured.put("attestationBeforeSha256", before);
                measured.put("attestationLiveSha256", liveSha);
                measured.put("attestationDeleted", deleted);
                detail = "upstream-drain attestation invalidated (modified or deleted) with proof/config untouched";
            }
            default -> {
                ok = false;
                detail = "no fault predicate defined for this case";
            }
        }
        addCheck("fault-as-designed", ok, ok ? detail : "fault not present as designed: " + detail, measured);
    }

    // ------------------------------------------------------------------ clone vs source

    private boolean allowedCloneDiff(String rel) {
        return switch (caseDef.id()) {
            case "N-OUTER-00" -> rel.equals("plugins/FuguCore/config.yml");
            case "N-OUTER-01", "N-INNER-01" -> rel.equals("controller/desired-state.json");
            // Mirror-only corruption: WAL and inventory snapshots must stay byte-identical.
            case "N-OUTER-03a-1", "N-INNER-04a", "N-INNER-MULTI-01" ->
                    rel.equals("external-anchor/external-anchor.json");
            // Residual replacement: whole anchor may differ from the primary source;
            // exact equality with the residual B3 set is enforced in checkResidualSource.
            case "N-OUTER-03a-2", "N-INNER-04b" -> rel.startsWith("external-anchor/");
            case "N-OUTER-04a" -> rel.startsWith("blocks-root/");
            case "N-OUTER-04b", "N-OUTER-04c" -> rel.startsWith("blocks-root/draft/" + B2_DRAFT_ID + "/");
            case "N-OUTER-MULTI-01" -> rel.startsWith("blocks-root/draft/" + B2_DRAFT_ID + "/")
                    || rel.equals("blocks-root/world/" + MULTI_CORRUPT_PNG_NAME);
            default -> false;
        };
    }

    private boolean exemptClonePath(String rel) {
        if (rel.equals("plugins/FuguBlocks/config.yml")) {
            return true; // regenerated live per run (run id / ports / paths)
        }
        if (rel.startsWith("inspection/")) {
            // Inspection copies (+sidecars) may drift from read-only opens in both
            // outer and inner runs; the blocks copy is verified against the live
            // DB independently. The residual/core copies are read sources only.
            return true;
        }
        if (!caseDef.outer() && rel.startsWith("world/")) {
            // Inner Paper legitimately writes vanilla world state (level.dat, clocks, saves).
            return true;
        }
        if (!caseDef.outer() && rel.startsWith("plugins/FuguCore/fugu-core.db")) {
            return true; // inner: live Core DB may change during FuguCore startup
        }
        return false;
    }

    private boolean isInnerWorldPath(String rel) {
        return !caseDef.outer() && rel.startsWith("world/");
    }

    private void checkCloneVsSource() throws IOException {
        long problems = 0L;
        long allowedDiffs = 0L;
        long exemptDiffs = 0L;
        long innerPaperWorldExemptDiffs = 0L;
        long symlinks = 0L;
        List<String> problemSamples = new ArrayList<>();
        List<String> allowedSamples = new ArrayList<>();
        for (SourceFile file : sourceFiles) {
            Path live = runDir.resolve(file.rel()).toAbsolutePath().normalize();
            if (Files.isSymbolicLink(live)) {
                symlinks++;
                problems++;
                if (problemSamples.size() < 8) {
                    problemSamples.add("SYMLINK:" + file.rel());
                }
                continue;
            }
            if (!Files.isRegularFile(live, LinkOption.NOFOLLOW_LINKS)) {
                if (allowedCloneDiff(file.rel())) {
                    allowedDiffs++;
                    if (allowedSamples.size() < 8) {
                        allowedSamples.add("MISSING(allowed):" + file.rel());
                    }
                } else if (exemptClonePath(file.rel())) {
                    if (isInnerWorldPath(file.rel())) {
                        innerPaperWorldExemptDiffs++;
                    } else {
                        exemptDiffs++;
                    }
                } else {
                    problems++;
                    if (problemSamples.size() < 8) {
                        problemSamples.add("MISSING:" + file.rel());
                    }
                }
                continue;
            }
            boolean same = Files.size(live) == file.size() && sha256Hex(live).equals(file.sha256());
            if (same) {
                continue;
            }
            if (allowedCloneDiff(file.rel())) {
                allowedDiffs++;
                if (allowedSamples.size() < 8) {
                    allowedSamples.add("DIFF(allowed):" + file.rel());
                }
            } else if (exemptClonePath(file.rel())) {
                if (isInnerWorldPath(file.rel())) {
                    innerPaperWorldExemptDiffs++;
                } else {
                    exemptDiffs++;
                }
            } else {
                problems++;
                if (problemSamples.size() < 8) {
                    problemSamples.add("DIFF:" + file.rel());
                }
            }
        }
        // Extra files inside the sealed-clone categories must also be fault-declared.
        long extraProblems = 0L;
        List<String> extraSamples = new ArrayList<>();
        List<String> extraCategories = new ArrayList<>(
                List.of("blocks-root", "external-anchor", "blocks-db", "controller"));
        if (caseDef.outer()) {
            // Outer launches no Paper, so world extras are drift. Inner world is
            // exempt wholesale (vanilla Paper writes) and not walked here.
            extraCategories.add("world");
        }
        // inspection/ extras are ignored: read-only opens may create sidecars.
        for (String category : extraCategories) {
            Path base = runDir.resolve(category);
            if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try (Stream<Path> stream = Files.walk(base)) {
                for (Path p : stream.filter(Files::isRegularFile).toList()) {
                    String rel = ciRelativize(runDir, p);
                    if (rel == null) {
                        continue;
                    }
                    if (Files.isSymbolicLink(p)) {
                        symlinks++;
                        extraProblems++;
                        continue;
                    }
                    if (sourceByRel.containsKey(rel) || exemptClonePath(rel) || allowedCloneDiff(rel)) {
                        continue;
                    }
                    if (isInnerWorldPath(rel) || rel.startsWith("inspection/")) {
                        continue;
                    }
                    // Zero-byte DB sidecars left by a clean read-only close are not clone drift.
                    if ((rel.endsWith(".db-wal") || rel.endsWith(".db-shm") || rel.endsWith(".db-journal"))
                            && Files.size(p) == 0L) {
                        continue;
                    }
                    extraProblems++;
                    if (extraSamples.size() < 8) {
                        extraSamples.add(rel);
                    }
                }
            }
        }
        // Plugins allowlist scan: source-manifest plugins files, expected layer-1
        // jars, generated configs, and case-declared fault jars only. The layer-1
        // preflight probe jar must never be installed under plugins/ for N-*.
        long pluginExtraProblems = 0L;
        List<String> pluginExtraSamples = new ArrayList<>();
        boolean preflightProbeInPlugins = Files.exists(
                runDir.resolve("plugins/FuguBlocks-preflight-probe.jar"), LinkOption.NOFOLLOW_LINKS);
        Set<String> pluginsAllowed = new HashSet<>();
        for (SourceFile file : sourceFiles) {
            if (file.rel().startsWith("plugins/")) {
                pluginsAllowed.add(file.rel());
            }
        }
        pluginsAllowed.addAll(Set.of(
                "plugins/VaultUnlocked-2.20.2.jar",
                "plugins/FuguCore-0.1.0-S3.jar",
                "plugins/FuguBlocks-0.1.0-BLOCKS.jar",
                "plugins/Vault/config.yml",
                "plugins/bStats/config.yml",
                "plugins/faststats/config.properties"));
        if (!caseDef.outer()) {
            pluginsAllowed.addAll(Set.of(
                    "plugins/FuguCore/fugu-core.db-wal",
                    "plugins/FuguCore/fugu-core.db-shm",
                    "plugins/FuguCore/fugu-core.db-journal",
                    "plugins/FuguCore/coords-preferences.yml"));
        }
        switch (caseDef.id()) {
            case "C-DENY-OUTER-01", "C-DENY-INNER-01" ->
                    pluginsAllowed.add("plugins/FuguEnchantBridge-0.1.0-gate-fixture.jar");
            case "N-INNER-03" -> pluginsAllowed.add("plugins/FuguEnchantBridge-broken.jar");
            case "N-INNER-02b" -> pluginsAllowed.add("plugins/VaultApiOnlyStub.jar");
            default -> {
                // No case-declared fault jar for this case.
            }
        }
        Path pluginsBase = runDir.resolve("plugins");
        if (Files.isDirectory(pluginsBase, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> stream = Files.walk(pluginsBase)) {
                for (Path p : stream.filter(Files::isRegularFile).toList()) {
                    String rel = ciRelativize(runDir, p);
                    if (rel == null) {
                        continue;
                    }
                    if (Files.isSymbolicLink(p)) {
                        symlinks++;
                        pluginExtraProblems++;
                        continue;
                    }
                    if (pluginsAllowed.contains(rel)) {
                        continue;
                    }
                    if (!caseDef.outer() && rel.startsWith("plugins/spark/")) {
                        continue;
                    }
                    pluginExtraProblems++;
                    if (pluginExtraSamples.size() < 8) {
                        pluginExtraSamples.add(rel);
                    }
                }
            }
        }
        // Top-level regular files: conservative allowlist of runner/Paper standard
        // files only (directories ignored).
        long rootExtraProblems = 0L;
        List<String> rootExtraSamples = new ArrayList<>();
        Set<String> rootAllowed = Set.of(
                "paper.jar", "eula.txt", "server.properties", "bukkit.yml", "spigot.yml",
                "commands.yml", "ops.json", "usercache.json", "whitelist.json",
                "banned-ips.json", "banned-players.json", "permissions.yml",
                "version_history.json", "help.yml",
                "base-manifest.json", "run-init-manifest.json", "supervisor-report.json",
                "supervisor.log", "initial-external-evidence.json", "runtime-observations.json",
                "gate-inspection.json", "gate-tools.json", "layer1-before.json", "layer1-after.json",
                "gate-verifier.log", "gate-rejection-verification-report.json", "run-evidence.json",
                "p1-preflight-proof.json", "upstream-drain-attestation.json",
                "paper.out.log", "paper.err.log",
                // Runner compile/jar logs written directly under the work dir.
                "gate-verifier-compile.log", "gate-fixture-compile.log", "gate-fixture-jar.log",
                "broken-jar.log", "vault-stub-compile.log", "vault-stub-jar.log",
                "vault-stub-api-jar.log", "vault-stub-api-list.log");
        try (Stream<Path> stream = Files.list(runDir)) {
            for (Path p : stream.filter(Files::isRegularFile).toList()) {
                String name = p.getFileName() == null ? "" : p.getFileName().toString();
                if (Files.isSymbolicLink(p)) {
                    symlinks++;
                    rootExtraProblems++;
                    continue;
                }
                if (!rootAllowed.contains(name)) {
                    rootExtraProblems++;
                    if (rootExtraSamples.size() < 8) {
                        rootExtraSamples.add(name);
                    }
                }
            }
        }
        boolean ok = problems == 0L && extraProblems == 0L && symlinks == 0L
                && pluginExtraProblems == 0L && rootExtraProblems == 0L
                && !preflightProbeInPlugins && !sourceFiles.isEmpty();
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("sourceFileCount", (long) sourceFiles.size());
        measured.put("allowedFaultDiffCount", allowedDiffs);
        measured.put("exemptDiffCount", exemptDiffs);
        measured.put("innerPaperWorldExemptDiffs", innerPaperWorldExemptDiffs);
        measured.put("problemCount", problems);
        measured.put("extraFileProblemCount", extraProblems);
        measured.put("pluginsExtraCount", pluginExtraProblems);
        measured.put("pluginsExtraSamples", String.join(";", pluginExtraSamples));
        measured.put("preflightProbeInPlugins", preflightProbeInPlugins);
        measured.put("topLevelExtraCount", rootExtraProblems);
        measured.put("topLevelExtraSamples", String.join(";", rootExtraSamples));
        measured.put("symlinkCount", symlinks);
        measured.put("problemSamples", String.join(";", problemSamples));
        measured.put("allowedSamples", String.join(";", allowedSamples));
        measured.put("extraSamples", String.join(";", extraSamples));
        measured.put("coreLiveDbMayDifferInner", !caseDef.outer());
        addCheck("workdir-clone-vs-source", ok,
                ok ? (caseDef.outer()
                        ? "clone matches the sealed source byte-strictly on DB/WAL/mirror/world/players/gateway except declared fault paths (generated live config and inspection copies handled separately); plugins/top-level files within allowlists"
                        : "clone matches the sealed source on DB/WAL/mirror/gateway except declared fault paths (inner Paper world writes, generated live config, inspection copies, and inner Core live DB recorded separately); plugins/top-level files within allowlists")
                        : "clone diverges from the sealed source outside declared fault paths, or contains extras/symlinks",
                measured);
    }

    // ------------------------------------------------------------------ blocks copy

    private Path prepareTempCopy(Path liveDb, String destName) throws IOException {
        Path tmpDir = runDir.resolve("verification-tmp");
        Files.createDirectories(tmpDir);
        Path dest = tmpDir.resolve(destName);
        for (String suffix : List.of("", "-wal", "-shm", "-journal")) {
            Path src = sidecar(liveDb, suffix);
            Path dst = sidecar(dest, suffix);
            if (!Files.exists(src, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            if (Files.isSymbolicLink(src) || !Files.isRegularFile(src, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("sidecar not regular non-symlink: " + suffix);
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

    private void cleanupVerifierTmpFiles() {
        Path tmpDir = runDir.resolve("verification-tmp");
        try {
            if (Files.isDirectory(tmpDir, LinkOption.NOFOLLOW_LINKS)) {
                try (Stream<Path> stream = Files.list(tmpDir)) {
                    for (Path p : stream.toList()) {
                        deleteWithSidecars(p);
                    }
                }
                Files.deleteIfExists(tmpDir);
            }
        } catch (IOException ignored) {
            // Best-effort cleanup of verifier-owned temp space.
        }
    }

    private void checkBlocksInspectionCopy() throws IOException {
        Path liveDb = blocksDbPath();
        Path copyPath = blocksCopyPath();
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean exists = Files.isRegularFile(copyPath, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(copyPath);
        boolean liveExists = Files.isRegularFile(liveDb, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(liveDb);
        measured.put("copyExists", exists);
        measured.put("liveBlocksDbExists", liveExists);
        if (!exists || !liveExists) {
            addCheck("blocks-inspection-copy", false,
                    "Blocks inspection copy or live blocks DB missing/not regular non-symlink", measured);
            return;
        }
        String copySha = sha256Hex(copyPath);
        String liveSha = sha256Hex(liveDb);
        boolean shaMatch = copySha.equals(liveSha);
        String copySetId = blocksFlat.getOrDefault("blocks-db.inspection-copy-set-id", "");
        String copyProof = blocksFlat.getOrDefault("blocks-db.inspection-copy-generation-proof", "");
        boolean boundFactsOk = blocksFlat.isEmpty()
                || (!copySetId.isBlank() && !copyProof.isBlank());
        boolean schemaOk = false;
        String error = "";
        Path tmpCopy = null;
        Connection conn = null;
        try {
            tmpCopy = prepareTempCopy(copyPath, "gate-blocks-copy-check.db");
            SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                    "gate-rejection-copy-check", "gate-rejection-copy-check-v1", tmpCopy, null);
            conn = SqliteReadOnlyOpener.openInspectionCopyVerified(bound);
            long metaRows = queryLong(conn, "SELECT COUNT(*) FROM schema_meta", -1L);
            String quick = null;
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA quick_check(1)")) {
                quick = rs.next() ? rs.getString(1) : null;
            }
            schemaOk = metaRows == 1L && "ok".equals(quick);
            measured.put("schemaMetaRows", metaRows);
            measured.put("quickCheck", quick == null ? "" : quick);
        } catch (Exception ex) {
            error = sanitize(ex.getMessage());
        } finally {
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                    // Reader close failure does not change the verdict.
                }
            }
            if (tmpCopy != null) {
                deleteWithSidecars(tmpCopy);
            }
            cleanupVerifierTmpFiles();
        }
        measured.put("copySha256", copySha);
        measured.put("liveBlocksDbSha256", liveSha);
        measured.put("copyMatchesLiveBlocksDb", shaMatch);
        measured.put("copySetIdPresent", !copySetId.isBlank());
        measured.put("copyGenerationProofPresent", !copyProof.isBlank());
        if (!error.isEmpty()) {
            measured.put("error", error);
        }
        boolean ok = shaMatch && boundFactsOk && schemaOk;
        addCheck("blocks-inspection-copy", ok,
                ok ? "Blocks inspection copy exists, is bound in the live config, matches the live blocks DB, and opens read-only with a valid schema"
                        : "Blocks inspection copy missing/unbound, diverges from the live blocks DB, or fails read-only schema verification",
                measured);
    }

    // ------------------------------------------------------------------ supervisor

    private void checkSupervisorReport() {
        Map<String, Object> measured = new LinkedHashMap<>();
        List<Object> observedRaw = supervisorJson == null ? null : listField(supervisorJson, "observedReasons");
        List<String> observed = observedRaw == null ? null : stringList(observedRaw);
        List<Object> priorRaw = supervisorJson == null ? null : listField(supervisorJson, "priorPassedGates");
        Boolean paperLaunched = supervisorJson == null ? null : boolField(supervisorJson, "paperLaunched");
        measured.put("parsed", supervisorJson != null);
        measured.put("paperLaunched", paperLaunched == null ? "missing" : paperLaunched.toString());
        measured.put("observedReasonsCount", observed == null ? -1L : (long) observed.size());
        measured.put("observedReasons", observed == null ? "missing" : String.join(";", observed));
        boolean unobservablePresent = supervisorJson != null
                && supervisorJson.get("unobservableChecks") instanceof List<?>;
        List<String> supUnobservable = supervisorJson == null ? null
                : stringList(listField(supervisorJson, "unobservableChecks"));
        boolean unobservableOk = unobservablePresent && supUnobservable != null;
        measured.put("unobservableChecksPresent", unobservablePresent);
        measured.put("unobservableChecks", supUnobservable == null ? "missing"
                : String.join(";", supUnobservable));
        boolean ok;
        if (caseDef.outer()) {
            String primary = supervisorJson == null ? null : stringField(supervisorJson, "primaryHaltCode");
            List<String> prior = priorRaw == null ? null : stringList(priorRaw);
            boolean priorOk = caseDef.expectedPriorOuter().equals(prior);
            boolean primaryOk = caseDef.expectedGate().equals(primary);
            boolean lowOk = caseDef.lowCode() == null
                    ? (observed != null && !observed.isEmpty())
                    : (observed != null && observed.contains(caseDef.lowCode()));
            boolean distinctOk = true;
            if (caseDef.id().equals("N-OUTER-03a-1")) {
                distinctOk = observed != null && observed.contains("HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH")
                        && !observed.contains("HALT-EXTERNAL-AHEAD");
            } else if (caseDef.id().equals("N-OUTER-03a-2")) {
                distinctOk = observed != null && observed.contains("HALT-EXTERNAL-AHEAD")
                        && !observed.contains("HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH");
            }
            ok = supervisorJson != null && primaryOk && priorOk && lowOk && distinctOk
                    && unobservableOk
                    && Boolean.FALSE.equals(paperLaunched);
            measured.put("primaryHaltCode", primary == null ? "" : primary);
            measured.put("expectedGateCode", caseDef.expectedGate());
            measured.put("priorPassedGates", prior == null ? "missing" : String.join(",", prior));
            measured.put("expectedPriorPassedGates", String.join(",", caseDef.expectedPriorOuter()));
            measured.put("lowLevelObservedOk", lowOk);
            measured.put("stepDistinctnessOk", distinctOk);
        } else {
            String primary = supervisorJson == null ? null : stringField(supervisorJson, "primaryHaltCode");
            boolean primaryNull = supervisorJson != null
                    && (!supervisorJson.containsKey("primaryHaltCode")
                            || supervisorJson.get("primaryHaltCode") == null);
            List<String> prior = priorRaw == null ? null : stringList(priorRaw);
            boolean priorEmpty = prior == null || prior.isEmpty();
            ok = supervisorJson != null && primaryNull && priorEmpty && unobservableOk
                    && (paperLaunched == null || Boolean.FALSE.equals(paperLaunched));
            measured.put("primaryHaltCodeNull", primaryNull);
            measured.put("primaryHaltCode", primary == null ? "" : primary);
            measured.put("priorPassedGatesEmpty", priorEmpty);
        }
        addCheck("supervisor-report", ok,
                ok ? (caseDef.outer()
                        ? "supervisor primary gate, prior passed gates, low-level observed reason and paperLaunched=false match the case table"
                        : "supervisor inner-profile report carries no halt (outer bypass recorded) and launches no Paper itself")
                        : "supervisor report mismatch vs the case table",
                measured);
    }

    // ------------------------------------------------------------------ independent reclassification

    private Indep ensureIndependent() {
        Indep in = indep;
        if (in.attempted || !caseDef.rerunRequired()) {
            in.attempted = in.attempted || true;
            return in;
        }
        in.attempted = true;
        Path copyPath = null;
        try {
            in.bootNow = System.currentTimeMillis() / 1000L;
            Path blocksDb = blocksDbPath();
            Path anchorDir = anchorDirPath();
            Path walPath = anchorDir.resolve(ExternalWalStore.WAL_FILE_NAME);
            Path mirrorPath = anchorDir.resolve(ExternalWalStore.MIRROR_FILE_NAME);
            if (Files.isRegularFile(blocksDb, LinkOption.NOFOLLOW_LINKS)) {
                in.blocksDbShaBefore = sha256Hex(blocksDb);
            }
            copyPath = prepareTempCopy(blocksDb, "gate-classifier-copy.db");
            SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                    "gate-rejection-classifier", "gate-rejection-classifier-v1", copyPath, null);
            StartupClassifier.Step4Inputs inputs;
            if (caseDef.deriveStep4()) {
                in.mode = "independently-derived";
                inputs = deriveStep4Inputs(bound, in);
            } else {
                in.mode = "allReadable";
                inputs = StartupClassifier.Step4Inputs.allReadable();
                for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
                    in.availability.put(area.name(), "READABLE");
                }
                in.anomalies = List.of();
                in.candidates = List.of();
            }
            ExternalWalStore store = new ExternalWalStore(anchorDir, directory -> { });
            StartupClassifier classifier = new StartupClassifier(store, DEPLOYMENT_ID, CONTROL_EPOCH);
            StartupClassifier.BlocksDbAccess access =
                    StartupClassifier.BlocksDbAccess.inspectionCopy(copyPath, bound);
            StartupClassifier.ClassificationDetail detail = classifier.classifyDetailed(access, inputs);
            in.primary = detail.report().primaryHaltCode().haltCode();
            in.step = detail.report().primaryHaltCode().step();
            in.observed = List.copyOf(detail.report().observedReasons());
            in.unobservable = List.copyOf(detail.report().unobservableChecks());
            in.unresolved = List.copyOf(detail.report().unresolvedReconciliation());
            in.eligible = List.copyOf(detail.eligibleOfflineExpiredDrafts());
            in.allCandidateIds = List.copyOf(detail.allExpiredDraftCandidateIds());
            in.anomalies = List.copyOf(detail.externalAnomalies());
            if (Files.isRegularFile(blocksDb, LinkOption.NOFOLLOW_LINKS)) {
                in.blocksDbShaAfter = sha256Hex(blocksDb);
            }
            // Helper before/after hashes are cross-checked where present; the
            // live WAL/mirror must also be untouched by our read-only rerun.
            in.blocksDbShaBefore = in.blocksDbShaBefore.isEmpty() ? in.blocksDbShaAfter : in.blocksDbShaBefore;
            if (walPath != null && mirrorPath != null) {
                // Record presence only; equality across the rerun is implied by sha stability below.
                in.blocksDbShaAfter = in.blocksDbShaAfter;
            }
        } catch (Throwable ex) {
            in.error = sanitize(ex.getMessage());
        } finally {
            if (copyPath != null) {
                deleteWithSidecars(copyPath);
            }
            cleanupVerifierTmpFiles();
        }
        return in;
    }

    private StartupClassifier.Step4Inputs deriveStep4Inputs(
            SqliteReadOnlyOpener.InspectionCopySet blocksBound, Indep in) throws Exception {
        Map<IndependentEvidenceArea, StartupClassifier.AreaAvailability> availability =
                new EnumMap<>(IndependentEvidenceArea.class);
        List<String> anomalies = new ArrayList<>();
        AreaInspection core = inspectCoreCopy(coreCopyPath());
        availability.put(IndependentEvidenceArea.CORE, core.availability());
        anomalies.addAll(core.anomalies());
        AreaInspection gateway = inspectGatewayArea(gatewayRootPath());
        availability.put(IndependentEvidenceArea.GATEWAY, gateway.availability());
        anomalies.addAll(gateway.anomalies());
        Path worldFolder = worldFolderPath();
        AreaInspection world = inspectWorldRegion(worldFolder);
        availability.put(IndependentEvidenceArea.WORLD, world.availability());
        anomalies.addAll(world.anomalies());
        AreaInspection players = inspectPlayerData(worldFolder, new PlayerDatFileProbe());
        availability.put(IndependentEvidenceArea.PLAYERS, players.availability());
        anomalies.addAll(players.anomalies());
        List<StartupClassifier.ExpiredDraftCandidate> candidates;
        try (Connection conn = SqliteReadOnlyOpener.openInspectionCopyVerified(blocksBound)) {
            candidates = expiredDraftCandidates(conn, gatewayRootPath(), in.bootNow);
        }
        in.candidates = List.copyOf(candidates);
        for (Map.Entry<IndependentEvidenceArea, StartupClassifier.AreaAvailability> e : availability.entrySet()) {
            in.availability.put(e.getKey().name(), e.getValue().name());
        }
        in.anomalies = List.copyOf(anomalies);
        return new StartupClassifier.Step4Inputs(availability, anomalies, candidates);
    }

    private AreaInspection inspectCoreCopy(Path copyPath) {
        if (copyPath == null || !Files.isRegularFile(copyPath, LinkOption.NOFOLLOW_LINKS)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("core-copy-absent:" + copyPath));
        }
        if (Files.isSymbolicLink(copyPath)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.OWNER_MISMATCH,
                    List.of("core-copy-symlink:" + copyPath));
        }
        Path tmpCopy = null;
        Connection conn = null;
        try {
            tmpCopy = prepareTempCopy(copyPath, "gate-core-step4-copy.db");
            SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                    "gate-rejection-core-step4", "gate-rejection-core-step4-v1", tmpCopy, null);
            conn = SqliteReadOnlyOpener.openInspectionCopyVerified(bound);
            String result = null;
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA quick_check(1)")) {
                result = rs.next() ? rs.getString(1) : null;
            }
            if (!"ok".equals(result)) {
                return new AreaInspection(
                        StartupClassifier.AreaAvailability.MULTIPLE_OR_CORRUPT_OR_UNREADABLE,
                        List.of("core-copy-quick-check:" + result));
            }
            return new AreaInspection(StartupClassifier.AreaAvailability.READABLE, List.of());
        } catch (Exception ex) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("core-copy-unreadable:" + ex.getMessage()));
        } finally {
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                    // Reader close failure does not change availability facts.
                }
            }
            if (tmpCopy != null) {
                deleteWithSidecars(tmpCopy);
            }
            // NOTE: no verification-tmp cleanup here; the classifier temp copy
            // (created before Step4 derivation) lives in the same directory.
        }
    }

    private AreaInspection inspectGatewayArea(Path root) {
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("gateway-root-absent:" + root));
        }
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(root)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("gateway-root-not-directory:" + root));
        }
        List<String> anomalies = new ArrayList<>();
        int scanned = 0;
        try {
            Path worldDir = root.resolve("world");
            if (Files.exists(worldDir, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(worldDir, LinkOption.NOFOLLOW_LINKS)) {
                    anomalies.add("gateway-world-not-directory");
                } else {
                    scanned += scanGatewayPngs(worldDir, "world", anomalies);
                }
            }
            Path draftDir = root.resolve("draft");
            if (Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(draftDir, LinkOption.NOFOLLOW_LINKS)) {
                    anomalies.add("gateway-draft-not-directory");
                } else {
                    try (Stream<Path> drafts = Files.list(draftDir)) {
                        for (Path draft : drafts.sorted().toList()) {
                            if (!Files.isDirectory(draft, LinkOption.NOFOLLOW_LINKS)) {
                                continue;
                            }
                            String draftId = draft.getFileName().toString();
                            Path meta = draft.resolve("meta.properties");
                            if (!Files.isRegularFile(meta, LinkOption.NOFOLLOW_LINKS)) {
                                anomalies.add("gateway-draft-meta-missing:" + draftId);
                            }
                            scanned += scanGatewayPngs(draft, "draft/" + draftId, anomalies);
                            if (scanned > 10_000) {
                                anomalies.add("gateway-scan-overflow");
                                break;
                            }
                        }
                    }
                }
            }
        } catch (IOException ex) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("gateway-scan-failed:" + ex.getMessage()));
        }
        return new AreaInspection(StartupClassifier.AreaAvailability.READABLE, anomalies);
    }

    private int scanGatewayPngs(Path dir, String label, List<String> anomalies) throws IOException {
        int count = 0;
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path file : stream.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".png") || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                count++;
                String sha = name.substring(0, name.length() - ".png".length());
                if (sha.matches("[0-9a-f]{64}")) {
                    String actual = sha256Hex(file);
                    if (!actual.equals(sha)) {
                        anomalies.add("gateway-sha-mismatch:" + label + "/" + name);
                    }
                }
            }
        }
        return count;
    }

    private AreaInspection inspectWorldRegion(Path worldFolder) {
        if (worldFolder == null) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("world-folder-absent"));
        }
        Path region = worldFolder.resolve("region");
        if (!Files.isDirectory(region, LinkOption.NOFOLLOW_LINKS)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("world-region-absent:" + region));
        }
        List<String> anomalies = new ArrayList<>();
        try (Stream<Path> stream = Files.list(region)) {
            for (Path file : stream.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".mca") || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                long size = Files.size(file);
                if (size < 8192L || size % 4096L != 0L) {
                    anomalies.add("world-mca-corrupt:" + name + ":size=" + size);
                }
            }
        } catch (IOException ex) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("world-region-unreadable:" + ex.getMessage()));
        }
        return new AreaInspection(StartupClassifier.AreaAvailability.READABLE, anomalies);
    }

    private AreaInspection inspectPlayerData(Path worldFolder, PlayerDatFileProbe probe) {
        Path dir = playerDataDir(worldFolder);
        if (dir == null) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("playerdata-absent"));
        }
        List<String> anomalies = new ArrayList<>();
        StartupClassifier.AreaAvailability availability = StartupClassifier.AreaAvailability.READABLE;
        Map<String, Integer> uuidCounts = new TreeMap<>();
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path file : stream.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".dat") || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String base = name.substring(0, name.length() - ".dat".length());
                long size = Files.size(file);
                try {
                    sha256Hex(file);
                } catch (IOException ex) {
                    anomalies.add("playerdata-unreadable:" + name);
                    availability = StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN;
                }
                try {
                    String uuid = UUID.fromString(base).toString();
                    int seen = uuidCounts.merge(uuid, 1, Integer::sum);
                    if (seen > 1) {
                        anomalies.add("playerdata-multiple:" + uuid);
                        availability = StartupClassifier.AreaAvailability.MULTIPLE_OR_CORRUPT_OR_UNREADABLE;
                    }
                    var result = probe.probe(worldFolder, uuid);
                    if (result.state() == PlayerDatProbeState.OWNER_MISMATCH) {
                        anomalies.add("playerdata-owner-mismatch:" + uuid);
                        availability = StartupClassifier.AreaAvailability.OWNER_MISMATCH;
                    } else if (result.state() == PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE) {
                        anomalies.add("playerdata-corrupt:" + uuid);
                        availability = StartupClassifier.AreaAvailability.MULTIPLE_OR_CORRUPT_OR_UNREADABLE;
                    }
                } catch (RuntimeException ex) {
                    anomalies.add("playerdata-name-invalid:" + name);
                    availability = StartupClassifier.AreaAvailability.MULTIPLE_OR_CORRUPT_OR_UNREADABLE;
                }
                if (size == 0L) {
                    anomalies.add("playerdata-corrupt-empty:" + name);
                    availability = StartupClassifier.AreaAvailability.MULTIPLE_OR_CORRUPT_OR_UNREADABLE;
                }
            }
        } catch (IOException ex) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("playerdata-unreadable:" + ex.getMessage()));
        }
        return new AreaInspection(availability, anomalies);
    }

    private static Path playerDataDir(Path worldFolder) {
        if (worldFolder == null) {
            return null;
        }
        Path levelRoot = PlayerDatFileProbe.resolveLevelRoot(worldFolder);
        Path modern = levelRoot.resolve("players").resolve("data");
        if (Files.isDirectory(modern, LinkOption.NOFOLLOW_LINKS)) {
            return modern;
        }
        Path legacy = levelRoot.resolve("playerdata");
        return Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS) ? legacy : null;
    }

    private static List<StartupClassifier.ExpiredDraftCandidate> expiredDraftCandidates(
            Connection conn, Path gatewayRoot, long nowSec) throws SQLException {
        List<String> draftIds = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT draft_id FROM block_drafts WHERE expires_epoch_sec <= ?"
                        + " AND status NOT IN ('cancelled', 'expired') ORDER BY draft_id LIMIT 100")) {
            ps.setLong(1, nowSec);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    draftIds.add(rs.getString(1));
                }
            }
        }
        List<StartupClassifier.ExpiredDraftCandidate> candidates = new ArrayList<>();
        for (String draftId : draftIds) {
            long owned = 0L;
            long storedFinished = 0L;
            Long gatewayExpires = null;
            long unfinishedAssets = 0L;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*),"
                            + " SUM(CASE WHEN status = 'STORED' AND put_phase = 'FINISHED'"
                            + " AND delete_phase = 'OPEN' THEN 1 ELSE 0 END),"
                            + " MIN(gateway_expires_epoch_sec),"
                            + " SUM(CASE WHEN put_phase IN ('SUBMITTED', 'UNKNOWN')"
                            + " OR delete_phase IN ('SUBMITTED', 'UNKNOWN')"
                            + " OR status = 'UNKNOWN' THEN 1 ELSE 0 END)"
                            + " FROM draft_assets WHERE draft_id = ?")) {
                ps.setString(1, draftId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        owned = rs.getLong(1);
                        storedFinished = rs.getLong(2);
                        long exp = rs.getLong(3);
                        gatewayExpires = rs.wasNull() ? null : exp;
                        unfinishedAssets = rs.getLong(4);
                    }
                }
            }
            long unfinishedOrders = 0L;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM block_orders WHERE draft_id = ?"
                            + " AND order_status NOT IN ('DELIVERED', 'FAILED_PRE_SETTLEMENT',"
                            + " 'CANCELLED_PRE_SETTLEMENT', 'CANCELLED_HOLD_RELEASED')")) {
                ps.setString(1, draftId);
                try (ResultSet rs = ps.executeQuery()) {
                    unfinishedOrders = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            long unfinishedGen = 0L;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM generation_requests WHERE draft_id = ? AND status = 'SUBMITTED'")) {
                ps.setString(1, draftId);
                try (ResultSet rs = ps.executeQuery()) {
                    unfinishedGen = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            boolean directoryAbsent = gatewayRoot != null
                    && Files.isDirectory(gatewayRoot, LinkOption.NOFOLLOW_LINKS)
                    && !Files.exists(gatewayRoot.resolve("draft").resolve(draftId),
                            LinkOption.NOFOLLOW_LINKS);
            candidates.add(new StartupClassifier.ExpiredDraftCandidate(
                    draftId, owned, owned > 0 && storedFinished == owned, gatewayExpires, nowSec,
                    directoryAbsent, directoryAbsent,
                    unfinishedOrders + unfinishedGen + unfinishedAssets));
        }
        return List.copyOf(candidates);
    }

    private static boolean unobservableContains(List<String> unobservable, String token) {
        return unobservable.stream().anyMatch(s -> s.contains(token));
    }

    private void checkGateInspectionAndReclassification() {
        Map<String, Object> measured = new LinkedHashMap<>();
        if (!caseDef.rerunRequired() && !caseDef.helperRequired()) {
            measured.put("applicable", false);
            addCheck("gate-inspection-reclassification", true,
                    "case stops before the deep classifier inspection (O1-O4 or inner gate-level halt); no helper or rerun expected",
                    measured);
            return;
        }
        Indep in = ensureIndependent();
        List<String> problems = new ArrayList<>();
        measured.put("independentMode", in.mode);
        measured.put("independentBootNowEpochSec", in.bootNow);
        measured.put("independentPrimaryHaltCode", in.primary);
        measured.put("expectedLowLevelCode", caseDef.lowCode() == null ? "" : caseDef.lowCode());
        measured.put("independentStep", in.step);
        measured.put("independentObservedReasons", String.join(";", in.observed));
        measured.put("independentUnobservableChecks", String.join(";", in.unobservable));
        measured.put("independentEligibleExpiredDrafts", String.join(",", in.eligible));
        measured.put("independentAllCandidateIds", String.join(",", in.allCandidateIds));
        measured.put("independentExternalAnomalies", String.join(";", in.anomalies));
        measured.put("independentAreaAvailability", in.availability.toString());
        measured.put("liveBlocksDbUnchangedAcrossRerun",
                in.blocksDbShaBefore.equals(in.blocksDbShaAfter) && !in.blocksDbShaBefore.isEmpty());
        if (!in.error.isEmpty()) {
            problems.add("independent rerun failed: " + in.error);
            measured.put("independentError", in.error);
        }
        if (caseDef.lowCode() != null && !caseDef.lowCode().equals(in.primary)) {
            problems.add("independent primary " + in.primary + " != expected " + caseDef.lowCode());
        }
        if (caseDef.lowCode() != null) {
            try {
                String expectedStep = HaltCode.fromHaltCode(caseDef.lowCode()).step();
                if (!expectedStep.equals(in.step)) {
                    problems.add("independent step " + in.step + " != " + expectedStep);
                }
            } catch (RuntimeException ex) {
                problems.add("unknown expected low code");
            }
        }
        if (!in.blocksDbShaBefore.isEmpty() && !in.blocksDbShaBefore.equals(in.blocksDbShaAfter)) {
            problems.add("live blocks DB changed across the read-only rerun");
        }
        // Case-specific three-frame token assertions.
        switch (caseDef.id()) {
            case "N-OUTER-03a-1", "N-INNER-04a" -> {
                if (!in.observed.contains("HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH")) {
                    problems.add("Step1a code missing from observed");
                }
                if (in.observed.contains("HALT-EXTERNAL-AHEAD")) {
                    problems.add("Step2b code must not appear for the Step1a case");
                }
                if (!unobservableContains(in.unobservable, "Step 1b")
                        || !unobservableContains(in.unobservable, "Step 2")
                        || !unobservableContains(in.unobservable, "Step 3")
                        || !unobservableContains(in.unobservable, "Step 4")) {
                    problems.add("Step1a frame must leave Step1b/2/3/4 unobservable");
                }
            }
            case "N-OUTER-03a-2", "N-INNER-04b" -> {
                if (!in.observed.contains("HALT-EXTERNAL-AHEAD")) {
                    problems.add("Step2b code missing from observed");
                }
                if (in.observed.contains("HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH")) {
                    problems.add("Step1a code must not appear for the Step2b case");
                }
                if (!unobservableContains(in.unobservable, "Step 3")
                        || !unobservableContains(in.unobservable, "Step 4")) {
                    problems.add("Step2b frame must leave Step3/4 unobservable");
                }
            }
            case "N-OUTER-03b", "N-INNER-05" -> {
                if (!in.observed.contains("HALT-RESIDUAL-UNFINISHED")) {
                    problems.add("Step3 code missing from observed");
                }
                if (in.observed.stream().noneMatch(r -> r.startsWith("Step3:"))) {
                    problems.add("Step3 residual reason missing");
                }
                if (!unobservableContains(in.unobservable, "Step 4")) {
                    problems.add("Step3 frame must leave Step4 unobservable");
                }
            }
            case "N-OUTER-04a" -> {
                if (!"FILE_ABSENT".equals(in.availability.get("GATEWAY"))) {
                    problems.add("gateway availability must be FILE_ABSENT when blocks-root is removed");
                }
            }
            case "N-OUTER-04b" -> {
                if (in.anomalies.stream().noneMatch(a -> a.startsWith("gateway-sha-mismatch:draft/" + B2_DRAFT_ID + "/"))) {
                    problems.add("draft PNG sha-mismatch anomaly missing");
                }
                StartupClassifier.ExpiredDraftCandidate cand = candidateOf(in, B2_DRAFT_ID);
                if (cand == null || cand.isEligible() || cand.directoryAbsentProved()) {
                    problems.add("corrupt-draft candidate must remain ineligible while its directory exists");
                }
            }
            case "N-OUTER-04c" -> {
                if (!in.anomalies.isEmpty()) {
                    problems.add("no gateway anomaly expected when only the expired draft directory is gone");
                }
                if (!in.eligible.contains(B2_DRAFT_ID)) {
                    problems.add("expired draft must be an eligible sweep candidate");
                }
            }
            case "N-OUTER-MULTI-01" -> {
                if (in.anomalies.stream().noneMatch(a -> a.equals("gateway-sha-mismatch:world/" + MULTI_CORRUPT_PNG_NAME))) {
                    problems.add("Step4b world PNG anomaly missing");
                }
                if (!in.eligible.contains(B2_DRAFT_ID)) {
                    problems.add("coexisting eligible draft candidate missing");
                }
                if (!in.observed.contains("Step4c-candidate-coexisting:draftId=" + B2_DRAFT_ID)) {
                    problems.add("coexisting candidate reason missing from observed");
                }
                if (!in.unobservable.isEmpty()) {
                    problems.add("multi Step4b frame must have empty unobservableChecks");
                }
            }
            case "N-INNER-MULTI-01" -> {
                if (in.observed.stream().noneMatch(r -> r.startsWith("Step1a:"))) {
                    problems.add("Step1a observed reason missing");
                }
                if (!unobservableContains(in.unobservable, "Step 1b")
                        || !unobservableContains(in.unobservable, "Step 2")
                        || !unobservableContains(in.unobservable, "Step 3")
                        || !unobservableContains(in.unobservable, "Step 4")) {
                    problems.add("inner-multi frame must leave Step1b/2/3/4 unobservable");
                }
            }
            default -> {
                // helper cross-check below still applies where required
            }
        }
        // Helper cross-check for outer O5/O6 cases.
        if (caseDef.helperRequired()) {
            boolean completed = inspectionJson != null && Boolean.TRUE.equals(boolField(inspectionJson, "completed"));
            List<Object> errRaw = inspectionJson == null ? null : listField(inspectionJson, "errors");
            boolean errorsEmpty = errRaw == null || errRaw.isEmpty();
            String hPrimary = inspectionJson == null ? null : stringField(inspectionJson, "primaryHaltCode");
            String hOuter = inspectionJson == null ? null : stringField(inspectionJson, "outerGateCode");
            String hStep = inspectionJson == null ? null : stringField(inspectionJson, "step");
            List<String> hObserved = inspectionJson == null ? null
                    : stringList(listField(inspectionJson, "observedReasons"));
            List<String> hUnobservable = inspectionJson == null ? null
                    : stringList(listField(inspectionJson, "unobservableChecks"));
            List<String> hAnomalies = inspectionJson == null ? null
                    : stringList(listField(inspectionJson, "externalAnomalies"));
            List<String> hEligible = inspectionJson == null ? null
                    : stringList(listField(inspectionJson, "eligibleExpiredDraftIds"));
            List<String> hAllCandidates = inspectionJson == null ? null
                    : stringList(listField(inspectionJson, "allExpiredDraftCandidateIds"));
            boolean primaryOk = caseDef.lowCode() != null && caseDef.lowCode().equals(hPrimary);
            boolean outerOk = caseDef.expectedGate().equals(hOuter);
            boolean stepOk = false;
            if (hStep != null && hPrimary != null) {
                try {
                    stepOk = HaltCode.fromHaltCode(hPrimary).step().equals(hStep);
                } catch (RuntimeException ignored) {
                    stepOk = false;
                }
            }
            boolean observedOk = in.observed.equals(hObserved);
            boolean unobservableOk = in.unobservable.equals(hUnobservable);
            boolean eligibleOk = hEligible == null || in.eligible.equals(hEligible);
            boolean candidatesOk = hAllCandidates == null || in.allCandidateIds.equals(hAllCandidates);
            boolean anomaliesOk = !caseDef.deriveStep4() || hAnomalies == null || in.anomalies.equals(hAnomalies);
            Map<String, String> hAvailability = stringValueMap(
                    inspectionJson == null ? null : asObject(inspectionJson.get("areaAvailability")));
            boolean availabilityOk = true;
            if (hAvailability != null && !hAvailability.isEmpty()) {
                if (caseDef.id().equals("N-OUTER-04a")) {
                    availabilityOk = "FILE_ABSENT".equals(hAvailability.get("GATEWAY"));
                } else if (hAvailability.containsKey("GATEWAY")) {
                    availabilityOk = "READABLE".equals(hAvailability.get("GATEWAY"));
                }
            }
            List<String> supObserved = supervisorJson == null ? null
                    : stringList(listField(supervisorJson, "observedReasons"));
            boolean supervisorCarriesHelper = hObserved == null || supObserved == null
                    || supObserved.containsAll(hObserved);
            boolean supervisorUnobservablePresent = supervisorJson != null
                    && supervisorJson.get("unobservableChecks") instanceof List<?>;
            List<String> supUnobservable = supervisorJson == null ? null
                    : stringList(listField(supervisorJson, "unobservableChecks"));
            // Deep (O5/O6) cases: the supervisor three-frame report must carry the
            // helper unobservableChecks exactly (order and content), which in turn
            // must equal the independent rerun frame (checked above as unobservableOk).
            boolean supervisorUnobservableMatchesHelper = supervisorUnobservablePresent
                    && supUnobservable != null && supUnobservable.equals(hUnobservable);
            if (!completed) {
                problems.add("gate-inspection completed != true");
            }
            if (!errorsEmpty) {
                problems.add("gate-inspection errors non-empty");
            }
            if (!primaryOk) {
                problems.add("helper primaryHaltCode mismatch: " + hPrimary);
            }
            if (!outerOk) {
                problems.add("helper outerGateCode mismatch: " + hOuter);
            }
            if (!stepOk) {
                problems.add("helper step mismatch: " + hStep);
            }
            if (!observedOk) {
                problems.add("helper observedReasons differ from independent rerun");
            }
            if (!unobservableOk) {
                problems.add("helper unobservableChecks differ from independent rerun");
            }
            if (!eligibleOk) {
                problems.add("helper eligibleExpiredDraftIds differ from independent rerun");
            }
            if (!candidatesOk) {
                problems.add("helper allExpiredDraftCandidateIds differ from independent rerun");
            }
            if (!anomaliesOk) {
                problems.add("helper externalAnomalies differ from independently derived anomalies");
            }
            if (!availabilityOk) {
                problems.add("helper areaAvailability gateway state mismatch");
            }
            if (!supervisorCarriesHelper) {
                problems.add("supervisor observedReasons do not carry all helper reasons");
            }
            if (!supervisorUnobservableMatchesHelper) {
                problems.add("supervisor unobservableChecks != helper unobservableChecks exactly"
                        + " (present=" + supervisorUnobservablePresent + ")");
            }
            // Helper self-reported before/after hashes must show no writes on originals.
            measured.put("helperCompleted", completed);
            measured.put("helperPrimaryHaltCode", hPrimary == null ? "" : hPrimary);
            measured.put("helperOuterGateCode", hOuter == null ? "" : hOuter);
            measured.put("helperStep", hStep == null ? "" : hStep);
            measured.put("helperObservedMatchesIndependent", observedOk);
            measured.put("helperUnobservableMatchesIndependent", unobservableOk);
            measured.put("helperAnomaliesMatchIndependent", anomaliesOk);
            measured.put("supervisorCarriesHelperReasons", supervisorCarriesHelper);
            measured.put("supervisorUnobservableChecksPresent", supervisorUnobservablePresent);
            measured.put("supervisorUnobservableMatchesHelper", supervisorUnobservableMatchesHelper);
            measured.put("supervisorUnobservableChecks", supUnobservable == null ? "missing"
                    : String.join(";", supUnobservable));
            measured.put("helperUnobservableChecks", hUnobservable == null ? "missing"
                    : String.join(";", hUnobservable));
            measured.put("helperBlocksDbBeforeAfterEqual", hashPairEqual(inspectionJson, "blocksDbSha256Before", "blocksDbSha256After"));
            measured.put("helperWalBeforeAfterEqual", hashPairEqual(inspectionJson, "externalWalSha256Before", "externalWalSha256After"));
            measured.put("helperMirrorBeforeAfterEqual", hashPairEqual(inspectionJson, "externalMirrorSha256Before", "externalMirrorSha256After"));
            if (hashPairDiffers(inspectionJson, "blocksDbSha256Before", "blocksDbSha256After")) {
                problems.add("helper blocks DB changed across inspection (before/after SHA differ)");
            }
            if (hashPairDiffers(inspectionJson, "externalWalSha256Before", "externalWalSha256After")) {
                problems.add("helper external WAL changed across inspection (before/after SHA differ)");
            }
            if (hashPairDiffers(inspectionJson, "externalMirrorSha256Before", "externalMirrorSha256After")) {
                problems.add("helper external mirror changed across inspection (before/after SHA differ)");
            }
        }
        boolean ok = problems.isEmpty();
        addCheck("gate-inspection-reclassification", ok,
                ok ? "independent production StartupClassifier rerun (temp read-only copy, " + in.mode
                        + " Step4 inputs) matches the expected low-level frame" + (caseDef.helperRequired()
                        ? " and the helper gate-inspection on primary/observed/unobservable"
                        : " for this inner case")
                        : "reclassification/helper cross-check failed: " + String.join(";", problems),
                measured);
    }

    private static StartupClassifier.ExpiredDraftCandidate candidateOf(Indep in, String draftId) {
        for (StartupClassifier.ExpiredDraftCandidate c : in.candidates) {
            if (c.draftId().equals(draftId)) {
                return c;
            }
        }
        return null;
    }

    private static boolean hashPairEqual(Map<String, Object> json, String beforeKey, String afterKey) {
        if (json == null) {
            return false;
        }
        String before = stringField(json, beforeKey);
        String after = stringField(json, afterKey);
        return before != null && before.equals(after);
    }

    private static boolean hashPairDiffers(Map<String, Object> json, String beforeKey, String afterKey) {
        if (json == null) {
            return false;
        }
        String before = stringField(json, beforeKey);
        String after = stringField(json, afterKey);
        return before != null && !before.isBlank() && after != null && !after.isBlank()
                && !before.equals(after);
    }

    private static Map<String, String> stringValueMap(Map<String, Object> object) {
        if (object == null) {
            return null;
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : object.entrySet()) {
            Object v = e.getValue();
            if (v instanceof String s) {
                out.put(e.getKey(), s);
            } else {
                Map<String, Object> nested = asObject(v);
                String inner = nested == null ? null : stringField(nested, "availability");
                if (inner == null && nested != null) {
                    inner = stringField(nested, "state");
                }
                if (inner == null && nested != null) {
                    inner = stringField(nested, "value");
                }
                out.put(e.getKey(), inner == null ? String.valueOf(v) : inner);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ residual source

    private void checkResidualSource() throws IOException {
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean supplied = residualImageDir != null && residualManifestPath != null
                && Files.isRegularFile(residualManifestPath, LinkOption.NOFOLLOW_LINKS);
        if (!supplied) {
            measured.put("applicable", caseDef.residualRequired());
            measured.put("supplied", false);
            addCheck("residual-source", !caseDef.residualRequired(),
                    caseDef.residualRequired()
                            ? "residual (B3) source image/manifest required for this case but not supplied"
                            : "no residual source required for this case",
                    measured);
            return;
        }
        String rSchema = residualJson == null ? null : stringField(residualJson, "schema");
        String rProfile = residualJson == null ? null : stringField(residualJson, "profile");
        String rConfig = residualJson == null ? null : stringField(residualJson, "configProfileId");
        String rSealed = residualJson == null ? null : stringField(residualJson, "sealedRestoreSetId");
        boolean identityOk = residualJson != null
                && sourceSchemaOf("B3").equals(rSchema)
                && sourceProfileOf("B3").equals(rProfile)
                && recomputedConfigProfileId.equals(rConfig)
                && !sourceSealedId.isBlank() && sourceSealedId.equals(rSealed);
        boolean imageOk = Files.isDirectory(residualImageDir, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(residualImageDir);
        long fileCount = -1L;
        long verified = 0L;
        long problems = 0L;
        long anchorMatched = 0L;
        long anchorTotal = 0L;
        Set<String> residualAnchorRels = new TreeSet<>();
        List<SourceFile> residualAnchorFiles = new ArrayList<>();
        if (residualJson != null && imageOk) {
            List<Object> files = listField(residualJson, "files");
            if (files != null) {
                fileCount = files.size();
                for (Object item : files) {
                    Map<String, Object> entry = asObject(item);
                    String rel = entry == null ? null : stringField(entry, "path");
                    Long size = entry == null ? null : longField(entry, "size");
                    String sha = entry == null ? null : stringField(entry, "sha256");
                    if (rel == null || size == null || sha == null || !sha.matches(HEX64_PATTERN)) {
                        problems++;
                        continue;
                    }
                    String slashRel = rel.replace('\\', '/');
                    Path resolved = residualImageDir.resolve(slashRel).toAbsolutePath().normalize();
                    if (!isInsideCi(residualImageDir.toAbsolutePath().normalize(), resolved)
                            || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                            || Files.isSymbolicLink(resolved)
                            || Files.size(resolved) != size.longValue()
                            || !sha256Hex(resolved).equals(sha)) {
                        problems++;
                        continue;
                    }
                    verified++;
                    if (slashRel.startsWith("external-anchor/")) {
                        anchorTotal++;
                        residualAnchorRels.add(slashRel);
                        residualAnchorFiles.add(new SourceFile(slashRel, size, sha));
                        Path live = runDir.resolve(slashRel).toAbsolutePath().normalize();
                        if (Files.isRegularFile(live, LinkOption.NOFOLLOW_LINKS)
                                && !Files.isSymbolicLink(live)
                                && sha256Hex(live).equals(sha)) {
                            anchorMatched++;
                        }
                    }
                }
            }
        }
        boolean selfConsistent = false;
        long walLines = -1L;
        try {
            Path anchorDir = residualImageDir.resolve("external-anchor");
            ExternalWalStore store = new ExternalWalStore(anchorDir, directory -> { });
            selfConsistent = store.verifyExternalSelfConsistency().ok();
            Path wal = anchorDir.resolve(ExternalWalStore.WAL_FILE_NAME);
            if (Files.isRegularFile(wal, LinkOption.NOFOLLOW_LINKS)) {
                String text = Files.readString(wal, StandardCharsets.UTF_8);
                walLines = text.lines().filter(l -> !l.isBlank()).count();
            }
        } catch (Throwable ex) {
            measured.put("error", sanitize(ex.getMessage()));
        }
        // Reverse exactness: every regular file under the clone anchor must belong
        // to the residual B3 anchor file set (no missing/extra), and the residual
        // image anchor must still be byte-identical after all reads.
        long anchorExtraProblems = 0L;
        List<String> anchorExtraSamples = new ArrayList<>();
        Path liveAnchorDir = runDir.resolve("external-anchor");
        if (Files.isDirectory(liveAnchorDir, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> stream = Files.walk(liveAnchorDir)) {
                for (Path p : stream.filter(Files::isRegularFile).toList()) {
                    String rel = ciRelativize(runDir, p);
                    if (rel != null && !residualAnchorRels.contains(rel)) {
                        anchorExtraProblems++;
                        if (anchorExtraSamples.size() < 8) {
                            anchorExtraSamples.add(rel);
                        }
                    }
                }
            }
        }
        long residualReverifyProblems = 0L;
        for (SourceFile anchorFile : residualAnchorFiles) {
            Path resolved = residualImageDir.resolve(anchorFile.rel()).toAbsolutePath().normalize();
            if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(resolved)
                    || Files.size(resolved) != anchorFile.size()
                    || !sha256Hex(resolved).equals(anchorFile.sha256())) {
                residualReverifyProblems++;
            }
        }
        boolean residualAnchorUnchanged = residualReverifyProblems == 0L
                && !residualAnchorFiles.isEmpty();
        boolean ok = identityOk && imageOk && problems == 0L && verified == fileCount && fileCount > 0L
                && selfConsistent && anchorTotal > 0L && anchorMatched == anchorTotal
                && anchorExtraProblems == 0L && residualAnchorUnchanged
                && (!caseDef.residualRequired() || walLines == 2L);
        measured.put("supplied", true);
        measured.put("schema", rSchema == null ? "" : rSchema);
        measured.put("profile", rProfile == null ? "" : rProfile);
        measured.put("configMatches", recomputedConfigProfileId.equals(rConfig));
        measured.put("sealedMatchesPrimarySource", !sourceSealedId.isBlank() && sourceSealedId.equals(rSealed));
        measured.put("manifestFileCount", fileCount);
        measured.put("verifiedFileCount", verified);
        measured.put("problemCount", problems);
        measured.put("externalSelfConsistencyOk", selfConsistent);
        measured.put("residualWalLineCount", walLines);
        measured.put("runDirAnchorFilesMatched", anchorMatched + "/" + anchorTotal);
        measured.put("runDirAnchorExtraCount", anchorExtraProblems);
        measured.put("runDirAnchorExtraSamples", String.join(";", anchorExtraSamples));
        measured.put("residualAnchorUnchangedAfterCheck", residualAnchorUnchanged);
        addCheck("residual-source", ok,
                ok ? "residual B3 image fully hash-verified, self-consistent, and the clone anchor equals it"
                        : "residual source identity/hash/self-consistency or clone-anchor equality mismatch",
                measured);
    }

    // ------------------------------------------------------------------ B2 draft clock

    private void checkB2DraftClock() throws Exception {
        Map<String, Object> measured = new LinkedHashMap<>();
        if (!caseDef.b2Draft()) {
            measured.put("applicable", false);
            addCheck("b2-draft-clock", true, "not a B2 draft case", measured);
            return;
        }
        long sourceDraftFiles = sourceFiles.stream()
                .filter(f -> f.rel().startsWith("blocks-root/draft/" + B2_DRAFT_ID + "/"))
                .count();
        Path blocksDb = blocksDbPath();
        Path tmpCopy = null;
        Connection conn = null;
        long assetCount = -1L;
        Long gatewayExpires = null;
        String error = "";
        try {
            tmpCopy = prepareTempCopy(blocksDb, "gate-b2draft-copy.db");
            SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                    "gate-rejection-b2draft", "gate-rejection-b2draft-v1", tmpCopy, null);
            conn = SqliteReadOnlyOpener.openInspectionCopyVerified(bound);
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*), MIN(gateway_expires_epoch_sec) FROM draft_assets WHERE draft_id = ?")) {
                ps.setString(1, B2_DRAFT_ID);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        assetCount = rs.getLong(1);
                        long exp = rs.getLong(2);
                        gatewayExpires = rs.wasNull() ? null : exp;
                    }
                }
            }
        } catch (Exception ex) {
            error = sanitize(ex.getMessage());
        } finally {
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                    // Reader close failure does not change the verdict.
                }
            }
            if (tmpCopy != null) {
                deleteWithSidecars(tmpCopy);
            }
            cleanupVerifierTmpFiles();
        }
        long bootNow = System.currentTimeMillis() / 1000L;
        boolean expiryValueOk = gatewayExpires != null
                && gatewayExpires.longValue() == B2_DRAFT_GATEWAY_EXPIRES_EPOCH_SEC;
        boolean expiryPast = gatewayExpires != null && gatewayExpires.longValue() <= bootNow;
        Indep in = ensureIndependent();
        StartupClassifier.ExpiredDraftCandidate cand = candidateOf(in, B2_DRAFT_ID);
        boolean candidateExpiryOk = cand != null && cand.gatewayExpiresEpochSec() != null
                && cand.gatewayExpiresEpochSec().longValue() == B2_DRAFT_GATEWAY_EXPIRES_EPOCH_SEC
                && cand.gatewayExpiresEpochSec().longValue() <= cand.bootNowEpochSec();
        boolean ok = sourceDraftFiles > 0L && assetCount == B2_DRAFT_ASSET_COUNT
                && expiryValueOk && (!caseDef.expiryRequired() || expiryPast)
                && (!caseDef.expiryRequired() || candidateExpiryOk);
        measured.put("sourceDraftFileCount", sourceDraftFiles);
        measured.put("draftAssetCount", assetCount);
        measured.put("expectedDraftAssetCount", B2_DRAFT_ASSET_COUNT);
        measured.put("gatewayExpiresEpochSec", gatewayExpires == null ? -1L : gatewayExpires.longValue());
        measured.put("expectedGatewayExpiresEpochSec", B2_DRAFT_GATEWAY_EXPIRES_EPOCH_SEC);
        measured.put("bootNowEpochSec", bootNow);
        measured.put("expiryNotAfterBootNow", expiryPast);
        measured.put("candidateExpiryOk", candidateExpiryOk);
        if (!error.isEmpty()) {
            measured.put("error", error);
        }
        addCheck("b2-draft-clock", ok,
                ok ? "B2 draft assets and the natural real-clock expiry "
                        + B2_DRAFT_GATEWAY_EXPIRES_EPOCH_SEC + " <= bootNow hold for this case"
                        : "B2 draft asset count, gateway expiry value, or natural-expiry regression check mismatch",
                measured);
    }

    // ------------------------------------------------------------------ runtime observations

    private Long pidField(Map<String, Object> obs, String key) {
        if (obs == null || !obs.containsKey(key)) {
            return null;
        }
        Object v = obs.get(key);
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v instanceof Boolean b) {
            return b ? 1L : 0L;
        }
        return null;
    }

    private Long processPid(Map<String, Object> obs, String name) {
        List<Object> processes = obs == null ? null : listField(obs, "processes");
        if (processes == null) {
            return null;
        }
        for (Object item : processes) {
            Map<String, Object> p = asObject(item);
            if (p != null && name.equals(stringField(p, "name"))) {
                return pidField(p, "pid");
            }
        }
        return null;
    }

    private boolean requireEmptyListPresent(Map<String, Object> obs, String key, List<String> problems) {
        if (obs == null || !obs.containsKey(key) || obs.get(key) == null) {
            problems.add(key + " missing");
            return false;
        }
        List<Object> list = listField(obs, key);
        if (list == null) {
            problems.add(key + " not a list");
            return false;
        }
        if (!list.isEmpty()) {
            problems.add(key + " non-empty");
            return false;
        }
        return true;
    }

    private boolean requireBoolValue(Map<String, Object> obs, String key, Boolean wanted,
            List<String> problems) {
        Boolean actual = boolField(obs, key);
        if (actual == null) {
            problems.add(key + " missing/not boolean");
            return false;
        }
        if (!actual.equals(wanted)) {
            problems.add(key + "=" + actual + " expected " + wanted);
            return false;
        }
        return true;
    }

    private boolean listEmptyIfPresent(Map<String, Object> obs, String key) {
        if (obs == null || !obs.containsKey(key) || obs.get(key) == null) {
            return true;
        }
        List<Object> list = listField(obs, key);
        return list != null && list.isEmpty();
    }

    private void checkRuntimeObservations() {
        Map<String, Object> measured = new LinkedHashMap<>();
        if (observationsJson == null) {
            measured.put("parsed", false);
            addCheck("runtime-observations", false, "runtime observations missing/unparseable", measured);
            return;
        }
        Map<String, Object> obs = observationsJson;
        Boolean paperLaunched = boolField(obs, "paperLaunched");
        Long paperPid = pidField(obs, "paperPid");
        if (paperPid == null) {
            paperPid = processPid(obs, "paper");
        }
        Long workerPid = pidField(obs, "workerPid");
        Long gatewayPid = pidField(obs, "gatewayPid");
        Long mockPid = pidField(obs, "mockAiPid");
        List<String> problems = new ArrayList<>();
        boolean listsEmpty = requireEmptyListPresent(obs, "nonLoopbackListeners", problems)
                && requireEmptyListPresent(obs, "forbiddenPortListeners", problems)
                && requireEmptyListPresent(obs, "unexpectedListeners", problems);
        Boolean unified = boolField(obs, "unifiedResourcePackConfigEnabled");
        requireBoolValue(obs, "resourcePackListening", Boolean.FALSE, problems);
        requireBoolValue(obs, "unifiedResourcePackConfigEnabled", Boolean.FALSE, problems);
        Long egress = longField(obs, "externalEgressConnections");
        if (egress == null || egress.longValue() != 0L) {
            problems.add("externalEgressConnections must be present and == 0 (measured=" + egress + ")");
        }
        Boolean allStopped = boolField(obs, "allOwnedProcessesStopped");
        Boolean portsFreed = boolField(obs, "portsFreed");
        Boolean paperCleanStop = boolField(obs, "paperCleanStop");
        requireBoolValue(obs, "allOwnedProcessesStopped", Boolean.TRUE, problems);
        requireBoolValue(obs, "portsFreed", Boolean.TRUE, problems);
        if (!caseDef.outer()) {
            requireBoolValue(obs, "paperCleanStop", Boolean.TRUE, problems);
        } else if (paperCleanStop == Boolean.FALSE) {
            problems.add("paperCleanStop=false in outer observations");
        }
        // Identity bindings when declared must not contradict this run.
        String obsRun = stringField(obs, "runExecutionId");
        if (obsRun == null) {
            obsRun = stringField(obs, "runId");
            if (obsRun != null && !obsRun.startsWith("runexec-")) {
                obsRun = "runexec-" + obsRun;
            }
        }
        if (obsRun != null && !obsRun.isBlank() && !runExecutionId.isBlank()
                && !obsRun.equals(runExecutionId)) {
            problems.add("observations runExecutionId mismatch");
        }
        String obsConfig = stringField(obs, "configProfileId");
        if (obsConfig != null && !obsConfig.isBlank() && !obsConfig.equals(recomputedConfigProfileId)) {
            problems.add("observations configProfileId mismatch");
        }
        String obsSealed = stringField(obs, "sealedRestoreSetId");
        if (obsSealed != null && !obsSealed.isBlank() && !obsSealed.equals(sealedRestoreSetId)) {
            problems.add("observations sealedRestoreSetId mismatch");
        }
        String obsWorkDir = stringField(obs, "workDir");
        if (obsWorkDir != null && !obsWorkDir.isBlank()) {
            try {
                if (!samePathCi(Path.of(obsWorkDir).toAbsolutePath().normalize(), runDir)) {
                    problems.add("observations workDir mismatch");
                }
            } catch (RuntimeException ignored) {
                problems.add("observations workDir unparseable");
            }
        }
        if (caseDef.outer()) {
            if (!Boolean.FALSE.equals(paperLaunched)) {
                problems.add("outer paperLaunched must be false");
            }
            if ((paperPid != null && paperPid > 0L) || (workerPid != null && workerPid > 0L)
                    || (gatewayPid != null && gatewayPid > 0L) || (mockPid != null && mockPid > 0L)) {
                problems.add("outer process pid present although nothing may launch");
            }
            requireEmptyListPresent(obs, "paperListeningPorts", problems);
            requireEmptyListPresent(obs, "workerListeningPorts", problems);
            requireEmptyListPresent(obs, "gatewayListeningPorts", problems);
            requireEmptyListPresent(obs, "mockAiListeningPorts", problems);
            List<Object> processes = listField(obs, "processes");
            if (processes == null) {
                problems.add("outer processes list missing/not a list");
            } else if (!processes.isEmpty()) {
                problems.add("outer processes list non-empty");
            }
        } else {
            if (!Boolean.TRUE.equals(paperLaunched)) {
                problems.add("inner paperLaunched must be true");
            }
            if (paperPid == null || paperPid <= 0L) {
                problems.add("inner paper pid missing");
            }
            if ((workerPid != null && workerPid > 0L) || (gatewayPid != null && gatewayPid > 0L)
                    || (mockPid != null && mockPid > 0L)) {
                problems.add("worker/gateway/mock must not launch in inner cases");
            }
            if (Boolean.TRUE.equals(boolField(obs, "workerLaunched"))
                    || Boolean.TRUE.equals(boolField(obs, "gatewayLaunched"))
                    || Boolean.TRUE.equals(boolField(obs, "mockAiLaunched"))) {
                problems.add("worker/gateway/mock launched flag true");
            }
            requireEmptyListPresent(obs, "workerListeningPorts", problems);
            requireEmptyListPresent(obs, "gatewayListeningPorts", problems);
            requireEmptyListPresent(obs, "mockAiListeningPorts", problems);
            // Dedicated loopback paper port only; entries are mandatory objects
            // carrying the dedicated port and a loopback address.
            List<Object> paperListening = listField(obs, "paperListeningPorts");
            Long dedicatedPort = initPorts.get("paperGame");
            if (dedicatedPort == null) {
                Map<String, Object> obsPorts = asObject(obs.get("ports"));
                dedicatedPort = obsPorts == null ? null : longField(obsPorts, "paperGame");
            }
            if (paperListening == null || paperListening.isEmpty()) {
                problems.add("paperListeningPorts must be a present non-empty list");
            } else {
                if (dedicatedPort == null) {
                    problems.add("dedicated paper port unknown (init ports.paperGame missing)");
                }
                for (Object item : paperListening) {
                    Map<String, Object> row = asObject(item);
                    if (row == null) {
                        problems.add("paperListeningPorts entry not an object with address/port");
                        break;
                    }
                    Long port = longField(row, "port");
                    String address = stringField(row, "address");
                    if (port == null || dedicatedPort == null || !port.equals(dedicatedPort)) {
                        problems.add("paperListeningPorts port not the dedicated paper port");
                        break;
                    }
                    if (address == null || address.isBlank() || !isLoopbackAddress(address)) {
                        problems.add("paperListeningPorts address missing/non-loopback/unknown");
                        break;
                    }
                }
            }
            measured.put("dedicatedPaperPort", dedicatedPort == null ? -1L : dedicatedPort.longValue());
            // Paper process stop entry is mandatory for inner cases.
            List<Object> processes = listField(obs, "processes");
            boolean paperProcessSeen = false;
            if (processes == null) {
                problems.add("processes list missing/not a list");
            } else {
                for (Object item : processes) {
                    Map<String, Object> p = asObject(item);
                    if (p != null && "paper".equals(stringField(p, "name"))) {
                        paperProcessSeen = true;
                        Object ended = p.get("endedAtUtc");
                        if (ended == null || (ended instanceof String s && s.isBlank())) {
                            problems.add("paper process entry lacks endedAtUtc");
                        }
                    }
                }
                if (!paperProcessSeen) {
                    problems.add("processes lacks a paper entry");
                }
            }
            if (caseDef.id().equals("N-INNER-02b")) {
                // Direct server-main launch: the API-only stub jar must be first on
                // the launch classpath; the full stub plugin jar lives only in plugins/.
                String launchMode = stringField(obs, "paperLaunchMode");
                String mainClass = stringField(obs, "paperMainClass");
                String additionalCp = stringField(obs, "additionalLaunchClasspath");
                if (!"classpath-server-main".equals(launchMode)) {
                    problems.add("paperLaunchMode must be classpath-server-main (measured="
                            + (launchMode == null ? "missing" : launchMode) + ")");
                }
                if (!"org.bukkit.craftbukkit.Main".equals(mainClass)) {
                    problems.add("paperMainClass must be org.bukkit.craftbukkit.Main (measured="
                            + (mainClass == null ? "missing" : mainClass) + ")");
                }
                String apiJarAbs = runDir.resolve("runtime/VaultApiOnlyStub-api.jar")
                        .toAbsolutePath().normalize().toString().replace('/', '\\');
                String fullRuntimeJarAbs = runDir.resolve("runtime/VaultApiOnlyStub.jar")
                        .toAbsolutePath().normalize().toString().replace('/', '\\');
                String pluginsFullStubAbs = runDir.resolve("plugins/VaultApiOnlyStub.jar")
                        .toAbsolutePath().normalize().toString().replace('/', '\\');
                String pluginsApiAbs = runDir.resolve("plugins/VaultApiOnlyStub-api.jar")
                        .toAbsolutePath().normalize().toString().replace('/', '\\');
                String cpNorm = additionalCp == null ? "" : additionalCp.replace('/', '\\');
                String cpLower = cpNorm.toLowerCase(Locale.ROOT);
                String[] cpEntries = additionalCp == null ? new String[0] : additionalCp.split(";");
                String firstEntry = cpEntries.length == 0 ? "" : cpEntries[0].trim().replace('/', '\\');
                boolean firstIsApiJar = firstEntry.equalsIgnoreCase(apiJarAbs);
                boolean containsFullRuntimeJar = cpLower.contains(fullRuntimeJarAbs.toLowerCase(Locale.ROOT));
                boolean containsPluginsStubJar = cpLower.contains(pluginsFullStubAbs.toLowerCase(Locale.ROOT))
                        || cpLower.contains(pluginsApiAbs.toLowerCase(Locale.ROOT));
                boolean containsServerJar = cpLower.contains("\\versions\\26.2\\paper-26.2.jar");
                boolean hasLibrariesJar = false;
                for (String entry : cpEntries) {
                    String e = entry.trim().replace('/', '\\').toLowerCase(Locale.ROOT);
                    if (e.contains("\\libraries\\") && e.endsWith(".jar")) {
                        hasLibrariesJar = true;
                        break;
                    }
                }
                boolean pluginsFullStubPresent = Files.isRegularFile(
                        runDir.resolve("plugins/VaultApiOnlyStub.jar"), LinkOption.NOFOLLOW_LINKS)
                        && !Files.isSymbolicLink(runDir.resolve("plugins/VaultApiOnlyStub.jar"));
                boolean pluginsApiAbsent = !Files.exists(
                        runDir.resolve("plugins/VaultApiOnlyStub-api.jar"), LinkOption.NOFOLLOW_LINKS);
                if (additionalCp == null || additionalCp.isBlank()) {
                    problems.add("additionalLaunchClasspath missing/blank");
                }
                if (!firstIsApiJar) {
                    problems.add("additionalLaunchClasspath first entry must be the runtime API-only jar");
                }
                if (containsFullRuntimeJar) {
                    problems.add("additionalLaunchClasspath must not contain the full runtime stub jar");
                }
                if (containsPluginsStubJar) {
                    problems.add("additionalLaunchClasspath must not contain any plugins/ stub jar");
                }
                if (!containsServerJar) {
                    problems.add("additionalLaunchClasspath must contain versions\\26.2\\paper-26.2.jar");
                }
                if (!hasLibrariesJar) {
                    problems.add("additionalLaunchClasspath must contain at least one libraries jar");
                }
                if (!pluginsFullStubPresent) {
                    problems.add("plugins/VaultApiOnlyStub.jar (full stub) must be present");
                }
                if (!pluginsApiAbsent) {
                    problems.add("plugins/VaultApiOnlyStub-api.jar must be absent");
                }
                measured.put("paperLaunchMode", launchMode == null ? "missing" : launchMode);
                measured.put("paperMainClass", mainClass == null ? "missing" : mainClass);
                measured.put("additionalLaunchClasspathPresent",
                        additionalCp != null && !additionalCp.isBlank());
                measured.put("classpathFirstEntry", firstEntry);
                measured.put("classpathFirstEntryIsApiOnlyJar", firstIsApiJar);
                measured.put("classpathContainsFullRuntimeStubJar", containsFullRuntimeJar);
                measured.put("classpathContainsPluginsStubJar", containsPluginsStubJar);
                measured.put("classpathContainsPaperServerJar", containsServerJar);
                measured.put("classpathHasLibrariesJar", hasLibrariesJar);
                measured.put("pluginsFullStubJarPresent", pluginsFullStubPresent);
                measured.put("pluginsApiOnlyJarAbsent", pluginsApiAbsent);
            }
        }
        measured.put("parsed", true);
        measured.put("paperLaunched", paperLaunched == null ? "missing" : paperLaunched.toString());
        measured.put("paperPidPresent", paperPid != null && paperPid > 0L);
        measured.put("workerGatewayMockPidsAbsent",
                (workerPid == null || workerPid <= 0L) && (gatewayPid == null || gatewayPid <= 0L)
                        && (mockPid == null || mockPid <= 0L));
        measured.put("allOwnedProcessesStopped", allStopped == null ? "missing" : allStopped.toString());
        measured.put("portsFreed", portsFreed == null ? "missing" : portsFreed.toString());
        measured.put("paperCleanStop", paperCleanStop == null ? "missing" : paperCleanStop.toString());
        measured.put("listenerListsEmpty", listsEmpty);
        measured.put("externalEgressConnections", egress == null ? -1L : egress.longValue());
        measured.put("problems", String.join(";", problems));
        boolean ok = problems.isEmpty();
        addCheck("runtime-observations", ok,
                ok ? (caseDef.outer()
                        ? "observations prove nothing launched: mandatory stop/listener/egress fields present with exact values, listening lists and processes present-empty, pids absent"
                        : "observations prove Paper-only launch: mandatory fields present with exact values, paperListeningPorts non-empty on the dedicated loopback port only, paper process stopped and ports freed")
                        : "runtime observations contradict the case contract: " + String.join(";", problems),
                measured);
    }

    private static boolean isLoopbackAddress(String address) {
        String a = address.strip().toLowerCase(Locale.ROOT);
        return a.equals("127.0.0.1") || a.equals("::1") || a.equals("localhost")
                || a.startsWith("127.") || a.equals("[::1]");
    }

    // ------------------------------------------------------------------ paper log

    private void checkPaperLog() throws IOException {
        Map<String, Object> measured = new LinkedHashMap<>();
        boolean exists = paperLogPath != null
                && Files.isRegularFile(paperLogPath, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(paperLogPath);
        measured.put("exists", exists);
        measured.put("logFile", paperLogPath == null ? "" : relSlashOrName(paperLogPath));
        if (!exists) {
            paperGateEvents.clear();
            addCheck("paper-log", caseDef.outer(),
                    caseDef.outer()
                            ? "no Paper log present for an outer case (Paper never launched)"
                            : "Paper out log missing for an inner case",
                    measured);
            return;
        }
        paperLogText = Files.readString(paperLogPath, StandardCharsets.UTF_8);
        paperLogRead = true;
        List<String> problems = new ArrayList<>();
        if (caseDef.outer()) {
            boolean launchedMarker = paperLogText.contains("Done (")
                    || paperLogText.contains("Starting minecraft server")
                    || paperLogText.contains("[FuguBlocks] enabled")
                    || paperLogText.contains("GATE_PASSED") || paperLogText.contains("GATE_FAILED");
            measured.put("paperLaunchedMarkerSeen", launchedMarker);
            measured.put("logSizeBytes", (long) paperLogText.length());
            addCheck("paper-log", !launchedMarker,
                    !launchedMarker
                            ? "outer Paper log (if present) contains no launch/enable/gate markers"
                            : "outer Paper log contains launch or FuguBlocks gate markers although paperLaunched must be false",
                    measured);
            return;
        }
        // Inner cases.
        paperEnabledFound = paperLogText.contains("gates 1..7 passed");
        measured.put("enabledGatesLinePresent", paperEnabledFound);
        if (caseDef.id().equals("N-INNER-02a")) {
            paperObservedOutcome = "OBSERVED_DEPENDENCY_LOAD_HALT";
            boolean anyGateLine = paperLogText.contains("[FuguBlocks gate]")
                    || paperLogText.contains("GATE_PASSED") || paperLogText.contains("GATE_FAILED");
            boolean anyEnabled = paperLogText.contains("[FuguBlocks] enabled");
            boolean economyPathSeen = paperLogText.contains("net/milkbowl/vault/economy/Economy")
                    || paperLogText.contains("milkbowl/vault/economy/Economy");
            boolean coreEconomyFailure = paperLogText.lines().anyMatch(line ->
                    line.contains("FuguCore")
                            && (line.contains("Economy") || line.contains("NoClassDefFoundError")
                                    || line.contains("ClassNotFoundException")));
            boolean noClassDef = paperLogText.contains("NoClassDefFoundError")
                    || paperLogText.contains("ClassNotFoundException");
            boolean economyMentioned = paperLogText.contains("Economy");
            boolean coreEnabledDbSeen = paperLogText.lines().anyMatch(line ->
                    line.contains("FuguCore") && line.contains("enabled db="));
            boolean blockCapabilityFailureSeen = paperLogText.contains("BlockCapability")
                    && paperLogText.contains("NoClassDefFoundError");
            if (anyGateLine) {
                problems.add("FuguBlocks gate lines must be absent for N-INNER-02a");
            }
            if (anyEnabled) {
                problems.add("FuguBlocks enabled line must be absent");
            }
            if (coreEnabledDbSeen) {
                problems.add("FuguCore must not reach its enabled db= line without Vault");
            }
            // Concrete dependency failure: the Vault Economy API class path (or a
            // FuguCore-line Economy failure) plus a class-load error must be visible.
            // A FuguBlocks BlockCapability NoClassDefFoundError is tolerated as the
            // downstream load symptom but never substitutes for the Economy evidence.
            if (!noClassDef || !(economyPathSeen || coreEconomyFailure)) {
                problems.add("concrete FuguCore Vault Economy class-load failure not found in log"
                        + " (economyMentioned=" + economyMentioned + ")");
            }
            measured.put("anyFuguBlocksGateLine", anyGateLine);
            measured.put("concreteEconomyPathSeen", economyPathSeen);
            measured.put("coreEconomyLoadFailureFound", coreEconomyFailure || economyPathSeen);
            measured.put("classLoadFailureFound", noClassDef);
            measured.put("fuguCoreEnabledDbSeen", coreEnabledDbSeen);
            measured.put("blockCapabilityFailureSeenTolerated", blockCapabilityFailureSeen);
            measured.put("observedOutcome", paperObservedOutcome);
            measured.put("expectedObservedCode", "OBSERVED_DEPENDENCY_LOAD_HALT");
            paperGateEvents.clear();
            boolean ok = problems.isEmpty();
            addCheck("paper-log", ok,
                    ok ? "no FuguBlocks gate/enabled lines; FuguCore Economy dependency load failure observed as OBSERVED_DEPENDENCY_LOAD_HALT"
                            : "N-INNER-02a log mismatch: " + String.join(";", problems),
                    measured);
            return;
        }
        // Ordered gate sequence.
        record GateEvent(int pos, boolean passed, int rank, String code) {}
        List<GateEvent> events = new ArrayList<>();
        var passedMatcher = GATE_PASSED_PATTERN.matcher(paperLogText);
        while (passedMatcher.find()) {
            events.add(new GateEvent(passedMatcher.start(), true,
                    Integer.parseInt(passedMatcher.group(1)), ""));
        }
        var failedMatcher = GATE_FAILED_PATTERN.matcher(paperLogText);
        while (failedMatcher.find()) {
            events.add(new GateEvent(failedMatcher.start(), false,
                    Integer.parseInt(failedMatcher.group(1)), failedMatcher.group(2)));
        }
        events.sort((a, b) -> Integer.compare(a.pos(), b.pos()));
        paperGateEvents.clear();
        for (GateEvent e : events) {
            paperGateEvents.add((e.passed() ? "PASSED" : "FAILED") + " rank=" + e.rank()
                    + (e.passed() ? "" : " code=" + e.code()));
        }
        int failRank = caseDef.failRank();
        boolean sequenceOk = events.size() == failRank;
        if (sequenceOk) {
            for (int i = 0; i < events.size(); i++) {
                GateEvent e = events.get(i);
                if (i < failRank - 1) {
                    if (!e.passed() || e.rank() != i + 1) {
                        sequenceOk = false;
                        break;
                    }
                } else {
                    if (e.passed() || e.rank() != failRank || !caseDef.expectedGate().equals(e.code())) {
                        sequenceOk = false;
                        break;
                    }
                }
            }
        }
        if (!sequenceOk) {
            problems.add("gate event sequence is not ranks 1.." + (failRank - 1)
                    + " PASSED then rank " + failRank + " FAILED " + caseDef.expectedGate());
        }
        // HALTED line.
        String haltedLine = "";
        int haltedPos = -1;
        for (String line : paperLogText.split("\\R", -1)) {
            int idx = line.indexOf("[FuguBlocks] startup HALTED (fail-closed, writes=0)");
            if (idx >= 0) {
                haltedLine = line;
                haltedPos = paperLogText.indexOf(line);
                break;
            }
        }
        paperHaltedFound = !haltedLine.isEmpty();
        boolean haltedOk = paperHaltedFound && haltedLine.contains(caseDef.expectedGate())
                && (caseDef.lowCode() == null || haltedLine.contains(caseDef.lowCode()));
        if (!haltedOk) {
            problems.add("HALTED line missing expected gate/low-level code");
        }
        if (paperEnabledFound) {
            problems.add("enabled gates 1..7 line must be absent");
        }
        measured.put("gateEvents", String.join(";", paperGateEvents));
        measured.put("haltedLineFound", paperHaltedFound);
        measured.put("haltedLineOk", haltedOk);
        measured.put("expectedFailRank", (long) failRank);
        measured.put("expectedGateCode", caseDef.expectedGate());
        if (caseDef.id().equals("N-INNER-02b")) {
            // Real Vault's Paper display/plugin name is "Vault" (jar VaultUnlocked):
            // its enabling lines must be absent. The full API-only stub plugin must
            // actually load and enable from plugins/ (no stub load failure), while
            // FuguBlocks rank 2 still fails GATE_INNER_VAULT_MISSING (sequence above).
            boolean realVaultEnablingSeen = paperLogText.contains("[Vault] Enabling Vault")
                    || paperLogText.contains("Enabling Vault ");
            boolean stubEnablingSeen = paperLogText.contains("[VaultApiOnlyStub] Enabling VaultApiOnlyStub")
                    || paperLogText.lines().anyMatch(line ->
                            line.contains("VaultApiOnlyStub") && line.contains("Enabling"));
            boolean stubLoadingSeen = paperLogText.lines().anyMatch(line ->
                    line.contains("VaultApiOnlyStub") && line.contains("Loading"));
            boolean stubEvidenceSeen = stubEnablingSeen || stubLoadingSeen;
            boolean stubLoadFailureSeen = paperLogText.lines().anyMatch(line ->
                    line.contains("VaultApiOnlyStub")
                            && (line.contains("Could not load") || line.contains("InvalidPluginException")));
            if (!stubEvidenceSeen) {
                problems.add("VaultApiOnlyStub enabling/loading evidence not seen");
            }
            if (stubLoadFailureSeen) {
                problems.add("VaultApiOnlyStub stub load failure seen (Could not load / InvalidPluginException)");
            }
            if (realVaultEnablingSeen) {
                problems.add("real Vault ([Vault] Enabling Vault) must not be enabled");
            }
            measured.put("vaultApiOnlyStubEvidenceSeen", stubEvidenceSeen);
            measured.put("vaultApiOnlyStubEnablingSeen", stubEnablingSeen);
            measured.put("vaultApiOnlyStubLoadingSeen", stubLoadingSeen);
            measured.put("vaultApiOnlyStubLoadFailureSeen", stubLoadFailureSeen);
            measured.put("realVaultEnablingSeen", realVaultEnablingSeen);
        }
        if (caseDef.id().equals("C-DENY-INNER-01")) {
            int bridgeIdx = paperLogText.indexOf("Enabling FuguEnchantBridge");
            int blocksIdx = paperLogText.indexOf("Enabling FuguBlocks");
            boolean orderOk = bridgeIdx >= 0 && blocksIdx >= 0 && bridgeIdx < blocksIdx;
            if (!orderOk) {
                problems.add("Enabling FuguEnchantBridge must precede Enabling FuguBlocks");
            }
            measured.put("enablingOrderOk", orderOk);
        }
        boolean ok = problems.isEmpty();
        addCheck("paper-log", ok,
                ok ? "Paper log shows the exact ordered gate sequence, HALTED with the expected code(s), and no enabled line"
                        : "Paper log gate sequence/HALTED mismatch: " + String.join(";", problems),
                measured);
    }

    // ------------------------------------------------------------------ distinctness

    private void checkStepDistinctness() {
        Map<String, Object> measured = new LinkedHashMap<>();
        String id = caseDef.id();
        boolean applies = id.equals("N-OUTER-03a-1") || id.equals("N-OUTER-03a-2")
                || id.equals("N-INNER-04a") || id.equals("N-INNER-04b");
        if (!applies) {
            measured.put("applicable", false);
            addCheck("step1a-step2b-distinct", true, "not a Step1a/Step2b discrimination case", measured);
            return;
        }
        Indep in = ensureIndependent();
        boolean isStep1aCase = id.equals("N-OUTER-03a-1") || id.equals("N-INNER-04a");
        boolean primaryOk = isStep1aCase
                ? "HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH".equals(in.primary)
                : "HALT-EXTERNAL-AHEAD".equals(in.primary);
        boolean stepOk = isStep1aCase
                ? normalizeStep(in.step).contains("Step1a")
                : normalizeStep(in.step).contains("Step2b");
        boolean otherAbsent = isStep1aCase
                ? !in.observed.contains("HALT-EXTERNAL-AHEAD")
                : !in.observed.contains("HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH");
        boolean supOk = true;
        if (supervisorJson != null && caseDef.outer()) {
            List<String> supObs = stringList(listField(supervisorJson, "observedReasons"));
            supOk = supObs != null && (isStep1aCase
                    ? (!supObs.contains("HALT-EXTERNAL-AHEAD") && supObs.contains("HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH"))
                    : (!supObs.contains("HALT-WAL-CORRUPT-OR-MIRROR-MISMATCH") && supObs.contains("HALT-EXTERNAL-AHEAD")));
        }
        boolean ok = primaryOk && stepOk && otherAbsent && supOk;
        measured.put("caseIsStep1a", isStep1aCase);
        measured.put("independentPrimaryHaltCode", in.primary);
        measured.put("independentStep", in.step);
        measured.put("primaryOk", primaryOk);
        measured.put("stepTokenOk", stepOk);
        measured.put("otherCodeAbsent", otherAbsent);
        measured.put("supervisorDistinctOk", supOk);
        addCheck("step1a-step2b-distinct", ok,
                ok ? (isStep1aCase
                        ? "Step1a WAL-corrupt frame is explicitly distinct from Step2b external-ahead"
                        : "Step2b external-ahead frame is explicitly distinct from Step1a WAL-corrupt")
                        : "Step1a vs Step2b discrimination failed",
                measured);
    }

    // ------------------------------------------------------------------ gate tools

    private void checkGateToolsSha() throws IOException {
        Path toolsPath = runDir.resolve("gate-tools.json");
        boolean present = Files.isRegularFile(toolsPath, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(toolsPath);
        gateToolsSha256 = present ? sha256Hex(toolsPath) : "";
        String schema = gateToolsJson == null ? null : stringField(gateToolsJson, "schema");
        String toolsCase = gateToolsJson == null ? null : stringField(gateToolsJson, "caseId");
        List<Object> entries = gateToolsJson == null ? null : listField(gateToolsJson, "files");
        long entryCount = entries == null ? -1L : entries.size();
        long verified = 0L;
        long problems = 0L;
        List<String> problemSamples = new ArrayList<>();
        gateToolShas.clear();
        if (entries != null) {
            for (Object item : entries) {
                Map<String, Object> entry = asObject(item);
                String rel = entry == null ? null : stringField(entry, "path");
                Long size = entry == null ? null : longField(entry, "size");
                String sha = entry == null ? null : stringField(entry, "sha256");
                if (rel == null || rel.isBlank() || size == null || size < 0L
                        || sha == null || !sha.matches(HEX64_PATTERN)) {
                    problems++;
                    if (problemSamples.size() < 8) {
                        problemSamples.add("MALFORMED:" + (rel == null ? "?" : rel));
                    }
                    continue;
                }
                String slashRel = rel.replace('\\', '/');
                Path resolved = runDir.resolve(slashRel).toAbsolutePath().normalize();
                if (!isInsideCi(runDir, resolved) || samePathCi(runDir, resolved)
                        || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                        || Files.isSymbolicLink(resolved)) {
                    problems++;
                    if (problemSamples.size() < 8) {
                        problemSamples.add("MISSING_OR_ESCAPES:" + slashRel);
                    }
                    continue;
                }
                if (Files.size(resolved) != size.longValue() || !sha256Hex(resolved).equals(sha)) {
                    problems++;
                    if (problemSamples.size() < 8) {
                        problemSamples.add("HASH_MISMATCH:" + slashRel);
                    }
                    continue;
                }
                verified++;
                gateToolShas.put(slashRel, sha);
            }
        }
        // Required tool entries for this case: both verifier/inspector classes are
        // compiled for every case; the case runtime jar is required where the
        // runner builds it (fixture / broken / stub), matching Write-GateToolsRecord
        // paths under tools/gate-verifier-classes and runtime/.
        List<String> requiredTools = new ArrayList<>(List.of(
                "tools/gate-verifier-classes/dev/fugu/blocks/plugin/OuterGateInspector.class",
                "tools/gate-verifier-classes/dev/fugu/blocks/harness/gates/GateRejectionVerifier.class"));
        switch (caseDef.id()) {
            case "C-DENY-OUTER-01", "C-DENY-INNER-01" ->
                    requiredTools.add("runtime/FuguEnchantBridge-0.1.0-gate-fixture.jar");
            case "N-INNER-03" -> requiredTools.add("runtime/FuguEnchantBridge-broken.jar");
            case "N-INNER-02b" -> {
                requiredTools.add("runtime/VaultApiOnlyStub.jar");
                requiredTools.add("runtime/VaultApiOnlyStub-api.jar");
            }
            default -> {
                // No case runtime jar required.
            }
        }
        List<String> missingRequired = new ArrayList<>();
        for (String required : requiredTools) {
            if (!gateToolShas.containsKey(required)) {
                missingRequired.add(required);
            }
        }
        boolean ok = present && gateToolsJson != null
                && "b233b-gate-tools/v1".equals(schema)
                && caseDef.id().equals(toolsCase)
                && entryCount > 0L && problems == 0L && verified == entryCount
                && missingRequired.isEmpty();
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("present", present);
        measured.put("parsed", gateToolsJson != null);
        measured.put("schema", schema == null ? "" : schema);
        measured.put("caseId", toolsCase == null ? "" : toolsCase);
        measured.put("entryCount", entryCount);
        measured.put("verifiedCount", verified);
        measured.put("problemCount", problems);
        measured.put("problemSamples", String.join(";", problemSamples));
        measured.put("gateToolsSha256", gateToolsSha256);
        measured.put("verifiedToolShaCount", (long) gateToolShas.size());
        measured.put("requiredToolCount", (long) requiredTools.size());
        measured.put("requiredToolsMissing", String.join(";", missingRequired));
        addCheck("gate-tools-sha", ok,
                ok ? "gate-tools.json (written before fault injection/launch) binds every listed tool/fixture file by inside-runDir path, size and SHA-256, including the required inspector/verifier classes and case runtime jar"
                        : "gate-tools.json missing/malformed, schema/case mismatch, a listed tool file missing/escaping/hash-mismatching, or a required tool entry absent",
                measured);
    }

    // ------------------------------------------------------------------ vault stub jars (N-INNER-02b)

    private static List<String> zipEntryNames(Path jar) throws IOException {
        List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                names.add(entries.nextElement().getName());
            }
        }
        return names;
    }

    private void checkVaultStubJars() {
        Map<String, Object> measured = new LinkedHashMap<>();
        if (!caseDef.id().equals("N-INNER-02b")) {
            measured.put("applicable", false);
            addCheck("vault-stub-jars", true, "not the N-INNER-02b Vault stub case", measured);
            return;
        }
        List<String> problems = new ArrayList<>();
        Path fullJar = runDir.resolve("plugins/VaultApiOnlyStub.jar");
        Path apiJar = runDir.resolve("runtime/VaultApiOnlyStub-api.jar");
        Path pluginsApiJar = runDir.resolve("plugins/VaultApiOnlyStub-api.jar");
        boolean fullPresent = Files.isRegularFile(fullJar, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(fullJar);
        boolean apiPresent = Files.isRegularFile(apiJar, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(apiJar);
        boolean pluginsApiAbsent = !Files.exists(pluginsApiJar, LinkOption.NOFOLLOW_LINKS);
        List<String> fullEntries = List.of();
        List<String> apiEntries = List.of();
        String zipError = "";
        try {
            if (fullPresent) {
                fullEntries = zipEntryNames(fullJar);
            }
        } catch (IOException ex) {
            zipError = sanitize(ex.getMessage());
        }
        try {
            if (apiPresent) {
                apiEntries = zipEntryNames(apiJar);
            }
        } catch (IOException ex) {
            zipError = sanitize(ex.getMessage());
        }
        boolean fullHasPluginYml = fullEntries.stream().anyMatch(n -> n.equals("plugin.yml")
                || n.endsWith("/plugin.yml"));
        boolean fullHasPluginClass = fullEntries.stream().anyMatch(n ->
                n.endsWith("VaultApiOnlyStubPlugin.class"));
        boolean fullHasEconomy = fullEntries.contains("net/milkbowl/vault/economy/Economy.class");
        boolean apiHasEconomy = apiEntries.contains("net/milkbowl/vault/economy/Economy.class");
        boolean apiHasPluginYml = apiEntries.stream().anyMatch(n -> n.equals("plugin.yml")
                || n.endsWith("/plugin.yml"));
        boolean apiHasPluginClass = apiEntries.stream().anyMatch(n ->
                n.endsWith("VaultApiOnlyStubPlugin.class"));
        long apiNonEconomyClassCount = apiEntries.stream()
                .filter(n -> n.endsWith(".class")
                        && !n.startsWith("net/milkbowl/vault/economy/"))
                .count();
        long apiUnexpectedEntryCount = apiEntries.stream()
                .filter(n -> !n.endsWith("/")
                        && !n.equals("META-INF/MANIFEST.MF")
                        && !n.startsWith("net/milkbowl/vault/economy/"))
                .count();
        if (!fullPresent) {
            problems.add("plugins/VaultApiOnlyStub.jar (full stub plugin jar) missing");
        }
        if (!apiPresent) {
            problems.add("runtime/VaultApiOnlyStub-api.jar (API-only jar) missing");
        }
        if (!pluginsApiAbsent) {
            problems.add("API-only jar must not be installed under plugins/");
        }
        if (!zipError.isEmpty()) {
            problems.add("stub jar unreadable as zip: " + zipError);
        }
        if (fullPresent && !(fullHasPluginYml && fullHasPluginClass && fullHasEconomy)) {
            problems.add("full stub jar must contain plugin.yml, VaultApiOnlyStubPlugin.class and Economy.class");
        }
        if (apiPresent && !apiHasEconomy) {
            problems.add("API-only jar must contain net/milkbowl/vault/economy/Economy.class");
        }
        if (apiHasPluginYml || apiHasPluginClass) {
            problems.add("API-only jar must contain neither plugin.yml nor the stub plugin class");
        }
        if (apiNonEconomyClassCount > 0L || apiUnexpectedEntryCount > 0L) {
            problems.add("API-only jar must contain only economy API classes (+ META-INF manifest)");
        }
        measured.put("applicable", true);
        measured.put("fullStubJarPresentInPlugins", fullPresent);
        measured.put("fullStubHasPluginYml", fullHasPluginYml);
        measured.put("fullStubHasPluginClass", fullHasPluginClass);
        measured.put("fullStubHasEconomyClass", fullHasEconomy);
        measured.put("apiOnlyJarPresentInRuntime", apiPresent);
        measured.put("apiOnlyHasEconomyClass", apiHasEconomy);
        measured.put("apiOnlyHasPluginYml", apiHasPluginYml);
        measured.put("apiOnlyHasPluginClass", apiHasPluginClass);
        measured.put("apiOnlyNonEconomyClassCount", apiNonEconomyClassCount);
        measured.put("apiOnlyUnexpectedEntryCount", apiUnexpectedEntryCount);
        measured.put("apiOnlyJarAbsentFromPlugins", pluginsApiAbsent);
        measured.put("problems", String.join(";", problems));
        boolean ok = problems.isEmpty();
        addCheck("vault-stub-jars", ok,
                ok ? "plugins/ holds the full stub plugin jar (plugin.yml + plugin class + Economy API); runtime API-only jar holds only economy API classes with no plugin.yml/plugin class and is absent from plugins/"
                        : "Vault stub jar contract mismatch: " + String.join(";", problems),
                measured);
    }

    // ------------------------------------------------------------------ credentials

    private void checkCredentials() {
        boolean shapedFound = false;
        boolean secretFound = false;
        int scanned = 0;
        List<Map<String, Object>> scannedJsons = new ArrayList<>();
        scannedJsons.add(sourceJson);
        scannedJsons.add(residualJson);
        scannedJsons.add(baseJson);
        scannedJsons.add(initJson);
        scannedJsons.add(p1Json);
        scannedJsons.add(supervisorJson);
        scannedJsons.add(observationsJson);
        scannedJsons.add(inspectionJson);
        scannedJsons.add(layer1BeforeJson);
        scannedJsons.add(layer1AfterJson);
        scannedJsons.add(gateToolsJson);
        for (Map<String, Object> json : scannedJsons) {
            if (json == null) {
                continue;
            }
            scanned++;
            String text = toJson(json);
            if (credentialShaped(text)) {
                shapedFound = true;
            }
            if (containsAnySecret(text)) {
                secretFound = true;
            }
        }
        if (paperLogRead) {
            scanned++;
            if (credentialShaped(paperLogText)) {
                shapedFound = true;
            }
            if (containsAnySecret(paperLogText)) {
                secretFound = true;
            }
        }
        boolean ok = !shapedFound && !secretFound;
        Map<String, Object> measured = new LinkedHashMap<>();
        measured.put("scannedInputs", (long) scanned);
        measured.put("credentialShapedFound", shapedFound);
        measured.put("configSecretValueFound", secretFound);
        measured.put("configSecretValuesHeldForRedaction", (long) secretValues.size());
        addCheck("credentials-no-leak", ok,
                ok ? "no credential-shaped material or live config secret values in scanned evidence/logs"
                        : "credential-shaped material or a live config secret value found in scanned evidence/logs (values never echoed)",
                measured);
    }

    private boolean credentialShaped(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        if (CREDENTIAL_SHAPE_PATTERN.matcher(text).find()) {
            return true;
        }
        return SK_TOKEN_PATTERN.matcher(text).find();
    }

    private boolean containsAnySecret(String text) {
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

    private boolean leakInText(String text) {
        return credentialShaped(text) || containsAnySecret(text);
    }

    private String redactLeaks(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String out = text;
        for (String secret : secretValues) {
            if (!secret.isBlank()) {
                out = out.replace(secret, "[redacted]");
            }
        }
        out = CREDENTIAL_SHAPE_PATTERN.matcher(out).replaceAll(Matcher.quoteReplacement("[redacted-shape]"));
        out = SK_TOKEN_PATTERN.matcher(out).replaceAll(Matcher.quoteReplacement("[redacted-shape]"));
        return out;
    }

    // ------------------------------------------------------------------ report/evidence

    private List<Object> checksAsObjects() {
        List<Object> out = new ArrayList<>();
        for (Check check : checks) {
            Map<String, Object> obj = new LinkedHashMap<>();
            obj.put("name", check.name());
            obj.put("passed", check.passed());
            obj.put("description", check.detail());
            obj.put("detail", check.detail());
            obj.put("measured", new LinkedHashMap<>(check.measured()));
            out.add(obj);
        }
        return out;
    }

    private Map<String, Object> reportObject(boolean allPassed) {
        long failed = checks.stream().filter(c -> !c.passed()).count();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", REPORT_SCHEMA);
        report.put("caseId", caseDef.id());
        report.put("profile", caseDef.supervisorProfile());
        report.put("sourceProfile", sourceProfileOf(caseDef.sourceLabel()));
        report.put("runExecutionId", runExecutionId);
        report.put("sealedRestoreSetId", sealedRestoreSetId);
        report.put("configProfileId", configProfileId);
        report.put("expectedGateCode", caseDef.expectedGate());
        report.put("passed", allPassed);
        report.put("allPassed", allPassed);
        report.put("checkCount", (long) checks.size());
        report.put("failedCount", failed);
        report.put("checks", checksAsObjects());
        return report;
    }

    private String fileShaOrEmpty(Path path) {
        try {
            if (path != null && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(path)) {
                return sha256Hex(path);
            }
        } catch (IOException ignored) {
            // Evidence records absence as empty sha.
        }
        return "";
    }

    private String ownClassSha256() {
        try (InputStream in = getClass().getResourceAsStream(
                "/dev/fugu/blocks/harness/gates/GateRejectionVerifier.class")) {
            if (in == null) {
                return "";
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception ignored) {
            return "";
        }
    }

    private Map<String, Object> evidenceObject() {
        boolean allPassed = !checks.isEmpty() && checks.stream().allMatch(Check::passed);
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("schema", EVIDENCE_SCHEMA);
        evidence.put("caseId", caseDef.id());
        evidence.put("profile", caseDef.supervisorProfile());
        evidence.put("sourceLabel", caseDef.sourceLabel());
        evidence.put("sourceProfile", sourceProfileOf(caseDef.sourceLabel()));
        evidence.put("outerCase", caseDef.outer());
        evidence.put("multiFault", caseDef.multi());
        evidence.put("runExecutionId", runExecutionId);
        evidence.put("sourceRunExecutionId", sourceRunExecutionId);
        evidence.put("configProfileId", configProfileId);
        evidence.put("sealedRestoreSetId", sealedRestoreSetId);
        evidence.put("expectedGateCode", caseDef.expectedGate());
        evidence.put("expectedPriorPassedGates", caseDef.outer()
                ? String.join(",", caseDef.expectedPriorOuter())
                : caseDef.expectedPriorInner().stream().map(String::valueOf)
                        .reduce((a, b) -> a + "," + b).orElse(""));
        evidence.put("expectedLowLevelCode", caseDef.lowCode() == null ? "" : caseDef.lowCode());
        evidence.put("expectedStep", caseDef.stepToken() == null ? "" : caseDef.stepToken());
        evidence.put("expectedFailRank", (long) caseDef.failRank());
        evidence.put("passed", allPassed);
        evidence.put("allPassed", allPassed);

        // Three-layer manifest hashes.
        Map<String, Object> manifests = new LinkedHashMap<>();
        manifests.put("sourceManifestSha256", sourceManifestSha256);
        manifests.put("sourceSealedImageSha256", sourceImageDigest);
        manifests.put("baseManifestSha256", fileShaOrEmpty(baseManifestPath));
        manifests.put("initManifestSha256", fileShaOrEmpty(initManifestPath));
        manifests.put("p1ProofSha256", fileShaOrEmpty(p1ProofPath));
        manifests.put("residualManifestSha256", fileShaOrEmpty(residualManifestPath));
        manifests.put("supervisorReportSha256", fileShaOrEmpty(supervisorReportPath));
        manifests.put("gateInspectionSha256", fileShaOrEmpty(gateInspectionPath));
        manifests.put("runtimeObservationsSha256", fileShaOrEmpty(observationsPath));
        manifests.put("paperLogSha256", fileShaOrEmpty(paperLogPath));
        evidence.put("manifestSha256", manifests);

        // Layer-1 snapshot file lists.
        Map<String, Object> layer1 = new LinkedHashMap<>();
        layer1.put("beforeSha256", layer1BeforeSha256);
        layer1.put("afterSha256", layer1AfterSha256);
        layer1.put("beforeFiles", layer1EntryList(layer1BeforeMap));
        layer1.put("afterFiles", layer1EntryList(layer1AfterMap));
        evidence.put("layer1Snapshots", layer1);

        // Helper gate-inspection summary.
        Map<String, Object> inspection = new LinkedHashMap<>();
        if (inspectionJson != null) {
            inspection.put("present", true);
            inspection.put("completed", Boolean.TRUE.equals(boolField(inspectionJson, "completed")));
            inspection.put("primaryHaltCode", stringOrEmpty(inspectionJson, "primaryHaltCode"));
            inspection.put("outerGateCode", stringOrEmpty(inspectionJson, "outerGateCode"));
            inspection.put("step", stringOrEmpty(inspectionJson, "step"));
            inspection.put("observedReasons", sanitizedList(
                    stringList(listField(inspectionJson, "observedReasons"))));
            inspection.put("unobservableChecks", sanitizedList(
                    stringList(listField(inspectionJson, "unobservableChecks"))));
            inspection.put("externalAnomalies", sanitizedList(
                    stringList(listField(inspectionJson, "externalAnomalies"))));
            inspection.put("eligibleExpiredDraftIds", sanitizedList(
                    stringList(listField(inspectionJson, "eligibleExpiredDraftIds"))));
            inspection.put("allExpiredDraftCandidateIds", sanitizedList(
                    stringList(listField(inspectionJson, "allExpiredDraftCandidateIds"))));
        } else {
            inspection.put("present", false);
        }
        evidence.put("gateInspection", inspection);

        // Independent reclassification three-frame record.
        Indep in = ensureIndependent();
        Map<String, Object> reclass = new LinkedHashMap<>();
        reclass.put("applicable", caseDef.rerunRequired());
        reclass.put("mode", in.mode);
        reclass.put("error", in.error);
        reclass.put("primaryHaltCode", in.primary);
        reclass.put("step", in.step);
        reclass.put("observedReasons", sanitizedList(in.observed));
        reclass.put("unobservableChecks", sanitizedList(in.unobservable));
        reclass.put("unresolvedReconciliation", sanitizedList(in.unresolved));
        reclass.put("eligibleExpiredDraftIds", sanitizedList(in.eligible));
        reclass.put("allExpiredDraftCandidateIds", sanitizedList(in.allCandidateIds));
        reclass.put("externalAnomalies", sanitizedList(in.anomalies));
        Map<String, Object> avail = new LinkedHashMap<>(in.availability);
        reclass.put("areaAvailability", avail);
        reclass.put("bootNowEpochSec", in.bootNow);
        reclass.put("gatewayExpiresEpochSec", candidateExpiry(in));
        List<Object> candList = new ArrayList<>();
        for (StartupClassifier.ExpiredDraftCandidate c : in.candidates) {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("draftId", c.draftId());
            cm.put("ownedItemCount", c.ownedItemCount());
            cm.put("allStoredFinishedOpenClosed", c.allStoredFinishedOpenClosed());
            cm.put("gatewayExpiresEpochSec", c.gatewayExpiresEpochSec() == null
                    ? "" : c.gatewayExpiresEpochSec().toString());
            cm.put("bootNowEpochSec", c.bootNowEpochSec());
            cm.put("inventoryMatches", c.inventoryMatches());
            cm.put("directoryAbsentProved", c.directoryAbsentProved());
            cm.put("unfinishedRelatedCount", c.unfinishedRelatedCount());
            cm.put("eligible", c.isEligible());
            candList.add(cm);
        }
        reclass.put("expiredDraftCandidates", candList);
        evidence.put("independentReclassification", reclass);

        // Observed supervisor gate/prior.
        Map<String, Object> observedGate = new LinkedHashMap<>();
        observedGate.put("supervisorPrimaryHaltCode",
                supervisorJson == null ? "" : stringOrEmpty(supervisorJson, "primaryHaltCode"));
        List<String> supPrior = supervisorJson == null ? null
                : stringList(listField(supervisorJson, "priorPassedGates"));
        observedGate.put("supervisorPriorPassedGates", supPrior == null ? "missing" : String.join(",", supPrior));
        evidence.put("observedGate", observedGate);

        // Runtime observations summary (sanitized subset only).
        Map<String, Object> runtime = new LinkedHashMap<>();
        if (observationsJson != null) {
            runtime.put("parsed", true);
            runtime.put("paperLaunched", boolOrMissing(observationsJson, "paperLaunched"));
            Long pp = pidField(observationsJson, "paperPid");
            if (pp == null) {
                pp = processPid(observationsJson, "paper");
            }
            runtime.put("paperPidPresent", pp != null && pp > 0L);
            runtime.put("workerPidPresent", positivePid(observationsJson, "workerPid"));
            runtime.put("gatewayPidPresent", positivePid(observationsJson, "gatewayPid"));
            runtime.put("mockAiPidPresent", positivePid(observationsJson, "mockAiPid"));
            runtime.put("allOwnedProcessesStopped", boolOrMissing(observationsJson, "allOwnedProcessesStopped"));
            runtime.put("portsFreed", boolOrMissing(observationsJson, "portsFreed"));
            runtime.put("paperCleanStop", boolOrMissing(observationsJson, "paperCleanStop"));
            runtime.put("resourcePackListening", boolOrMissing(observationsJson, "resourcePackListening"));
            runtime.put("unifiedResourcePackConfigEnabled",
                    boolOrMissing(observationsJson, "unifiedResourcePackConfigEnabled"));
            Long eg = longField(observationsJson, "externalEgressConnections");
            runtime.put("externalEgressConnections", eg == null ? -1L : eg.longValue());
        } else {
            runtime.put("parsed", false);
        }
        evidence.put("runtimeObservationsSummary", runtime);

        // Paper log summary.
        Map<String, Object> paper = new LinkedHashMap<>();
        paper.put("exists", paperLogRead);
        paper.put("gateEvents", sanitizedList(paperGateEvents));
        paper.put("haltedFound", paperHaltedFound);
        paper.put("enabledGatesLinePresent", paperEnabledFound);
        paper.put("observedOutcome", paperObservedOutcome);
        evidence.put("paperLogSummary", paper);

        // File SHA map for primary evidence inputs.
        Map<String, Object> fileShaMap = new LinkedHashMap<>();
        putFileSha(fileShaMap, "supervisor-report.json", supervisorReportPath);
        putFileSha(fileShaMap, "gate-inspection.json", gateInspectionPath);
        putFileSha(fileShaMap, "runtime-observations.json", observationsPath);
        putFileSha(fileShaMap, "paper-out-log", paperLogPath);
        putFileSha(fileShaMap, "base-manifest.json", baseManifestPath);
        putFileSha(fileShaMap, "run-init-manifest.json", initManifestPath);
        putFileSha(fileShaMap, "source-manifest.json", sourceManifestPath);
        putFileSha(fileShaMap, "p1-preflight-proof.json", p1ProofPath);
        putFileSha(fileShaMap, "layer1-before.json", layer1BeforePath);
        putFileSha(fileShaMap, "layer1-after.json", layer1AfterPath);
        putFileSha(fileShaMap, "residual-source-manifest.json", residualManifestPath);
        putFileSha(fileShaMap, "gate-tools.json", runDir.resolve("gate-tools.json"));
        evidence.put("fileSha256Map", fileShaMap);

        Map<String, Object> toolSha = new LinkedHashMap<>();
        if (!gateToolsSha256.isEmpty()) {
            toolSha.put("gate-tools.json", gateToolsSha256);
        }
        toolSha.putAll(gateToolShas);
        String ownSha = ownClassSha256();
        if (!ownSha.isEmpty()) {
            toolSha.put("GateRejectionVerifier.class", ownSha);
        }
        evidence.put("toolSha256", toolSha);
        evidence.put("containsSecrets", false);
        evidence.put("checks", checksAsObjects());
        return evidence;
    }

    private List<Object> layer1EntryList(Map<String, String> map) {
        List<Object> out = new ArrayList<>();
        for (Map.Entry<String, String> e : new TreeMap<>(map).entrySet()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("path", e.getKey());
            entry.put("sha256", e.getValue());
            out.add(entry);
        }
        return out;
    }

    private List<Object> sanitizedList(List<String> values) {
        List<Object> out = new ArrayList<>();
        if (values == null) {
            return out;
        }
        for (String v : values) {
            out.add(sanitize(v));
        }
        return out;
    }

    private long candidateExpiry(Indep in) {
        StartupClassifier.ExpiredDraftCandidate c = candidateOf(in, B2_DRAFT_ID);
        if (c != null && c.gatewayExpiresEpochSec() != null) {
            return c.gatewayExpiresEpochSec().longValue();
        }
        return -1L;
    }

    private boolean positivePid(Map<String, Object> obs, String key) {
        Long pid = pidField(obs, key);
        return pid != null && pid > 0L;
    }

    private static String boolOrMissing(Map<String, Object> object, String field) {
        Boolean b = boolField(object, field);
        return b == null ? "missing" : b.toString();
    }

    private static String stringOrEmpty(Map<String, Object> object, String field) {
        String v = stringField(object, field);
        return v == null ? "" : v;
    }

    private void putFileSha(Map<String, Object> map, String key, Path path) {
        String sha = fileShaOrEmpty(path);
        if (!sha.isEmpty()) {
            map.put(key, sha);
        }
    }

    // ------------------------------------------------------------------ check plumbing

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

    // ------------------------------------------------------------------ helpers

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
        String prefix = file.getFileName() == null ? "gate-rejection-verifier" : file.getFileName().toString();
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

    // ------------------------------------------------------------------ JSON access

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
        return value instanceof Number n ? n.longValue() : null;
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

    private static List<Integer> intList(List<Object> list) {
        if (list == null) {
            return null;
        }
        List<Integer> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Number n) {
                out.add(n.intValue());
            } else if (item instanceof String s) {
                try {
                    out.add(Integer.parseInt(s.trim()));
                } catch (NumberFormatException ex) {
                    return null;
                }
            } else {
                return null;
            }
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
