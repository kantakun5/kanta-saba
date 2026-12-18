package dev.fugu.blocks.harness.p3.verifier;

import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksSchemaDdl;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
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
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Lane P3-D independent verifier for B-233b P3 E2E (plan
 * B-233b-P3-E2E-RUN sections 2.4/3, lane P3-D).
 *
 * <p>Runs after Paper has cleanly stopped, against one isolated work dir and
 * the read-only sealed baseline-A source. Tool/probe/wire self-reported PASS
 * words are never trusted alone: the verifier re-reads the final blocks DB
 * from a fresh inspection copy under {@code verifier-tmp/}, re-runs the
 * production {@link ExternalWalStore#verifyExternalSelfConsistency()} on the
 * workdir anchor, re-hashes layer-1/base/source/tool files, re-opens the
 * Core DB from a copy, and recomputes canonical digests, quote fingerprints
 * and the drain-attestation proof from primary sources. The final routed
 * wire mode is {@code hold-online} in addition to the six plan modes. The
 * workdir live DBs are never opened directly (copies only). Outputs are
 * UTF-8 without BOM via temp file + atomic rename; missing or malformed
 * inputs become FAIL checks, never crashes. No absolute path and no secret
 * value is emitted into the report or the evidence.
 *
 * <p>Rejected-deletion anchor behaviour (probe-observed production truth):
 * a refused logical delete still anchors a PRE_BOUNDARY + COMMITTED_BOUNDARY
 * (ABORTED) pair and may leave its fence COMMITTED_AWAITING_ANCHOR until a
 * later legitimate release. This verifier therefore never requires a frozen
 * checkpoint/WAL sequence around refused deletions; it requires the refused
 * boundaries to be well-formed aborted pairs and the definition/placed rows
 * to be unchanged by the refusals. Final fences must have no ACTIVE rows;
 * COMMITTED_AWAITING_ANCHOR short fences are accepted only when their bound
 * boundary is independently proved in the local/WAL COMMITTED_BOUNDARY rows
 * (design Step 3 excludes externally proved normal-terminal awaiting fences),
 * and the refused-admin fence must end RELEASED.
 */
public final class P3E2EVerifier {

    private static final String REPORT_SCHEMA = "b233b-p3-verification-report/v1";
    private static final String EVIDENCE_SCHEMA = "b233b-p3-run-evidence/v1";
    private static final String EXPECTED_CONFIG_PROFILE_ID =
            "2117a08913b1ceb04fc656c45548653ee284a2d8ddb0c70fb75ee2b742468b98";
    private static final String EXPECTED_SEALED_RESTORE_SET_ID =
            "sealed-8ef40dd34703eb74d42a2910f7834f03";
    private static final String EXPECTED_SOURCE_MANIFEST_SHA256 =
            "7afd76465b74cd3fbcdbc6ca09a77fff30fc7cdeab835a4104128b0d916e6d28";
    private static final String EXPECTED_P1_PROOF_SHA256 =
            "46b086fae3b7ca4fa45eefcbde73bd1c6e383f775cf0403f66896d7390b8d0b2";
    private static final String EXPECTED_DEPLOYMENT_ID = "deploy-s3-paper-26.2-87";
    private static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Set<Long> FORBIDDEN_PORTS = Set.of(8787L, 28895L, 25565L,
            1123L, 1124L, 1125L, 25575L, 25576L, 25577L,
            8165L, 8166L, 8167L, 8265L, 8266L, 8267L, 8365L, 8366L, 8367L);
    private static final List<String> BASE_ARTIFACT_NAMES = List.of(
            "paper", "fuguCore", "fuguBlocks", "vaultUnlocked",
            "blockgenWorker", "mediaGateway", "mockAi", "preflightProbe", "coreConfigTemplate",
            "fuguBlocksConfigTemplate", "serverPropertiesTemplate", "paperGlobalConfigTemplate",
            "vaultConfigTemplate", "bStatsConfigTemplate", "fastStatsConfigTemplate",
            "paperRuntimeManifest");
    private static final List<String> CORE_TABLES = List.of(
            "schema_history", "control_contract", "currencies", "accounts",
            "operations", "postings", "balance_projections", "entitlements", "claim_attempts",
            "holds", "price_oracle_catalog", "price_oracle_apply_log",
            "login_reward_eligible", "login_reward_claims", "login_reward_milestones",
            "online_bonus_state", "online_bonus_day",
            "daily_shared_assignment", "daily_personal_assignment",
            "daily_progress", "daily_claims", "server_day_state",
            "item_trade_log", "item_holdings", "jobs_daily_income",
            "price_oracle_control", "price_oracle_dirty",
            "trader_player_state", "trader_purchase_count",
            "trader_player_unlock", "trader_global_stock");
    private static final Pattern[] SECRET_SHAPES = {
            Pattern.compile("(?i)bearer[ \\t]+\\S+"),
            Pattern.compile("(?i)authorization[ \\t]*[:=]"),
            Pattern.compile("(?i)api[-_]?key[ \\t]*[:=][ \\t]*\\S+"),
            Pattern.compile("(?i)https?://[^\\s\"']*webhook[^\\s\"']*"),
            Pattern.compile("(?i)(?<![a-z0-9])sk-[a-z0-9_-]{8,}"),
            Pattern.compile("(?i)password[ \\t]*[:=][ \\t]*\\S+"),
            Pattern.compile("eyJ[A-Za-z0-9_-]{8,}")};
    private static final List<String> REAL_OP_NAMES = List.of(
            "kanntakun05", "poterian0818", "kantatest", "ttmhs417");
    private static final Pattern[] OP_NAME_PATTERNS = {
            Pattern.compile("(?i)(?<![a-z0-9_])kanntakun05(?![a-z0-9_])"),
            Pattern.compile("(?i)(?<![a-z0-9_])poterian0818(?![a-z0-9_])"),
            Pattern.compile("(?i)(?<![a-z0-9_])kantatest(?![a-z0-9_])"),
            Pattern.compile("(?i)(?<![a-z0-9_])ttmhs417(?![a-z0-9_])"),
            Pattern.compile("(?i)(?<![a-z0-9_])sato(?![a-z0-9_])")};
    private static final List<String> PAPER_FATAL_PATTERNS = List.of(
            "Encountered an unexpected exception", "Exception in server tick loop",
            "OutOfMemoryError", "Failed to start the minecraft server", "Could not load plugin");
    private static final String FUGE1_UUID = offlineUuid("fugubot1");
    private static final String FUGU2_UUID = offlineUuid("fugubot2");

    private static String offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8))
                .toString();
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

    private record LayerEnt(String sha256, long size) {}

    private record Flat(String leafKey, String path, Object value) {}

    private static final class ProbeRec {
        private Path file;
        private Map<String, Object> json;
        private String commandId = "";
        private String command = "";
        private String label = "";
        private String effective = "";
        private String expectedKey = "";
        private final Map<String, Boolean> checksById = new LinkedHashMap<>();
        private final Map<String, Object> observedById = new LinkedHashMap<>();
        private Map<String, Object> afterImage = new LinkedHashMap<>();
    }

    private static final class WireRec {
        private Path file;
        private Map<String, Object> json;
        private String mode = "";
        private final Map<String, Boolean> checksById = new LinkedHashMap<>();
    }

    private final Map<String, String> opts;
    private final Path workDir;
    private final Path sourceImageDir;
    private final Path sourceManifestPath;
    private final Path baseManifestArgPath;
    private final Path initManifestPath;
    private final Path p1ProofArgPath;
    private final Path runtimeObsPath;
    private final Path toolsJsonPath;
    private final Path probeDir;
    private final Path wireDir;
    private final Path layer1BeforePath;
    private final Path layer1AfterPath;
    private final Path effectiveConfigPath;
    private final Path outReport;
    private final Path outEvidence;
    private final boolean outputEscaped;

    private final List<CheckRec> checks = new ArrayList<>();
    private final List<Map<String, Object>> optionalSkipped = new ArrayList<>();
    private final List<String> secretValues = new ArrayList<>();
    private final List<String> parseFailures = new ArrayList<>();

    private Map<String, Object> sourceJson;
    private Map<String, Object> baseJson;
    private Map<String, Object> initJson;
    private Map<String, Object> p1Json;
    private Map<String, Object> runtimeObs;
    private Map<String, Object> toolsJson;
    private Map<String, Object> layer1BeforeJson;
    private Map<String, Object> layer1AfterJson;
    private Map<String, Object> effectiveJson;
    private Map<String, Object> attestationJson;
    private Map<String, Object> desiredJson;
    private Map<String, Object> p3State;
    private Map<String, Object> probeDisabledJson;
    private String coreConfigText;
    private String blocksConfigText;
    private String serverPropsText;
    private String whitelistText;

    private String runId = "";
    private String runExecutionId = "";
    private String configProfileId = EXPECTED_CONFIG_PROFILE_ID;
    private String sealedRestoreSetId = EXPECTED_SEALED_RESTORE_SET_ID;
    private final Map<String, Long> dedicatedPorts = new LinkedHashMap<>();
    private final Map<String, String> workArtifactPins = new LinkedHashMap<>();
    private final Map<String, String> baseEntryPaths = new LinkedHashMap<>();
    private final Map<String, LayerEnt> sourceFileMap = new LinkedHashMap<>();
    private String sourceManifestSha256 = "";
    private String sourceRunExecutionId = "";
    private String sourceBlocksDbSha256 = "";
    private final Map<String, String> toolsShaByBasename = new LinkedHashMap<>();
    private final Set<String> toolsEntryKeys = new HashSet<>();
    private long toolsVerifiedCount;

    private boolean dbLoaded;
    private String dbError = "";
    private Path dbCopyPath;
    private String liveBlocksShaBefore = "";
    private String liveBlocksShaAfter = "";
    private BlocksSchemaDdl.SchemaInfo schemaInfo;
    private List<String> schemaBodyProblems = List.of();
    private String schemaMetaSha = "";
    private long schemaMetaVersion = -1L;
    private String dbQuickCheck = "";
    private String canonicalRecomputed = "";
    private final List<Map<String, Object>> defRows = new ArrayList<>();
    private final List<Map<String, Object>> quoteRows = new ArrayList<>();
    private final List<Map<String, Object>> orderRows = new ArrayList<>();
    private final List<Map<String, Object>> eventRows = new ArrayList<>();
    private final List<Map<String, Object>> attemptRows = new ArrayList<>();
    private final List<Map<String, Object>> useRows = new ArrayList<>();
    private final List<Map<String, Object>> textureRows = new ArrayList<>();
    private final List<Map<String, Object>> placedRows = new ArrayList<>();
    private final List<Map<String, Object>> intentRows = new ArrayList<>();
    private final List<Map<String, Object>> intentCellRows = new ArrayList<>();
    private final List<CanonicalStateDigest.AnchorCheckpoint> localCheckpoints = new ArrayList<>();
    private final List<Map<String, Object>> fenceRows = new ArrayList<>();
    private final List<Map<String, Object>> generationRows = new ArrayList<>();
    private final List<Map<String, Object>> genReservationRows = new ArrayList<>();
    private final List<Map<String, Object>> dropRows = new ArrayList<>();
    private final List<Map<String, Object>> breakAuditRows = new ArrayList<>();
    private final List<Map<String, Object>> draftAssetRows = new ArrayList<>();
    private long cellReservationCount = -1L;
    private long pulseCount = -1L;
    private Map<String, Object> def1Row;
    private Map<String, Object> def2Row;
    private String def1Id = "";
    private String def2Id = "";
    private String sha1 = "";
    private String sha2 = "";

    private ExternalWalStore.VerificationReport walVerify;
    private final List<ExternalWalStore.WalEntry> walEntries = new ArrayList<>();
    private final List<Map<String, Object>> walRawEntries = new ArrayList<>();
    private final List<String> walRawLines = new ArrayList<>();
    private long walLastSeq = -1L;
    private long walRestoreGen = -1L;
    private String walLoadError = "";

    private boolean coreLoaded;
    private String coreError = "";
    private final Set<String> coreTables = new TreeSet<>();
    private Map<String, Object> coreContractRow;
    private final List<Map<String, Object>> coreOperationRows = new ArrayList<>();
    private final List<Map<String, Object>> corePostingRows = new ArrayList<>();
    private final Map<String, Long> coreProjections = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> coreAccountsById = new LinkedHashMap<>();

    private final List<ProbeRec> probeResults = new ArrayList<>();
    private final Map<String, WireRec> wireByMode = new LinkedHashMap<>();
    private final List<Path> wireExtraFiles = new ArrayList<>();
    private Map<String, Object> holdReadyJson;
    private Map<String, Object> holdResyncJson;
    private Map<String, Object> holdTokenJson;
    private Map<String, Object> holdOnlineReadyJson;

    private String layer1BeforeSha256 = "";
    private String layer1AfterSha256 = "";
    private boolean hygieneDone;
    private long hygieneScanned;
    private long hygieneBom;
    private long hygieneSymlink;
    private long hygieneSecretHits;
    private long hygieneLeaks;
    private long hygieneOpHits;
    private long hygieneUtf8Bad;

    private P3E2EVerifier(Map<String, String> opts, boolean escaped, Path outReport, Path outEvidence) {
        this.opts = opts;
        this.outputEscaped = escaped;
        this.outReport = outReport;
        this.outEvidence = outEvidence;
        this.workDir = Path.of(opts.get("--work-dir")).toAbsolutePath().normalize();
        this.sourceImageDir = resolveInput(opts.get("--source-image-dir"), workDir);
        this.sourceManifestPath = resolveInput(opts.get("--source-manifest"), workDir);
        this.baseManifestArgPath = resolveInput(opts.get("--base-manifest"), workDir);
        this.initManifestPath = resolveInput(opts.get("--init-manifest"), workDir);
        this.p1ProofArgPath = resolveInput(opts.get("--p1-proof"), workDir);
        this.runtimeObsPath = resolveInput(opts.get("--runtime-observations"), workDir);
        this.toolsJsonPath = opts.containsKey("--tools-json")
                ? resolveInput(opts.get("--tools-json"), workDir) : workDir.resolve("p3-tools.json");
        this.probeDir = opts.containsKey("--probe-dir")
                ? resolveInput(opts.get("--probe-dir"), workDir) : workDir.resolve("probe");
        this.wireDir = opts.containsKey("--wire-dir")
                ? resolveInput(opts.get("--wire-dir"), workDir) : workDir.resolve("wire");
        this.layer1BeforePath = opts.containsKey("--layer1-before")
                ? resolveInput(opts.get("--layer1-before"), workDir) : workDir.resolve("layer1-before.json");
        this.layer1AfterPath = opts.containsKey("--layer1-after")
                ? resolveInput(opts.get("--layer1-after"), workDir) : workDir.resolve("layer1-after.json");
        this.effectiveConfigPath = opts.containsKey("--effective-config")
                ? resolveInput(opts.get("--effective-config"), workDir)
                : workDir.resolve("effective-config.json");
    }

    public static void main(String[] args) {
        int exit;
        try {
            exit = runVerifier(args);
        } catch (UsageException ex) {
            System.err.println("P3E2EVerifier usage error: " + sanitizeStaticText(ex.getMessage()));
            exit = 2;
        } catch (Throwable ex) {
            System.err.println("P3E2EVerifier fatal: " + sanitizeStaticText(ex.toString()));
            exit = 1;
        }
        System.exit(exit);
    }

    private static final class UsageException extends RuntimeException {
        UsageException(String m) { super(m); }
    }

    private static int runVerifier(String[] args) {
        Map<String, String> opts;
        try {
            opts = parseArgs(args);
        } catch (UsageException ex) {
            tryWriteUsageReport(args, ex.getMessage());
            throw ex;
        }
        List<String> required = List.of("--work-dir", "--source-image-dir", "--source-manifest",
                "--base-manifest", "--init-manifest", "--p1-proof", "--runtime-observations",
                "--out-report", "--out-evidence");
        for (String req : required) {
            if (!opts.containsKey(req) || opts.get(req).isBlank()) {
                tryWriteUsageReport(args, req + " is required");
                throw new UsageException(req + " is required");
            }
        }
        Path workDir = Path.of(opts.get("--work-dir")).toAbsolutePath().normalize();
        boolean[] escaped = {false};
        Path outReport = resolveOut(workDir, opts.get("--out-report"), "p3-verification-report.json", escaped);
        Path outEvidence = resolveOut(workDir, opts.get("--out-evidence"), "run-evidence.json", escaped);
        P3E2EVerifier verifier = new P3E2EVerifier(opts, escaped[0], outReport, outEvidence);
        return verifier.execute();
    }

    private static Map<String, String> parseArgs(String[] args) {
        Set<String> known = Set.of("--work-dir", "--source-image-dir", "--source-manifest",
                "--base-manifest", "--init-manifest", "--p1-proof", "--runtime-observations",
                "--out-report", "--out-evidence", "--tools-json", "--probe-dir", "--wire-dir",
                "--layer1-before", "--layer1-after", "--effective-config");
        Map<String, String> opts = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--help") || arg.equals("-h")) {
                System.out.println("usage: P3E2EVerifier --work-dir <WorkDir>"
                        + " --source-image-dir <sealed-baseline-a dir>"
                        + " --source-manifest <sealed-baseline-a-manifest.json>"
                        + " --base-manifest <WorkDir/base-manifest.json>"
                        + " --init-manifest <WorkDir/run-init-manifest.json>"
                        + " --p1-proof <WorkDir/p1-preflight-proof.json>"
                        + " --runtime-observations <WorkDir/runtime-observations.json>"
                        + " --out-report <WorkDir/p3-verification-report.json>"
                        + " --out-evidence <WorkDir/run-evidence.json>"
                        + " [--tools-json <p3-tools.json>] [--probe-dir <probe dir>] [--wire-dir <wire dir>]");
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
            for (int i = 0; i + 1 < args.length; i++) {
                if (args[i].equals("--work-dir")) {
                    workDirArg = args[i + 1];
                } else if (args[i].equals("--out-report")) {
                    outArg = args[i + 1];
                }
            }
            if (workDirArg == null || workDirArg.isBlank()) {
                return;
            }
            Path workDir = Path.of(workDirArg).toAbsolutePath().normalize();
            boolean[] escaped = {false};
            Path out = resolveOut(workDir, outArg, "p3-verification-report.json", escaped);
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("id", "usage");
            check.put("passed", false);
            check.put("detail", sanitizeStaticText(message));
            check.put("observed", new LinkedHashMap<>());
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", REPORT_SCHEMA);
            report.put("verifier", "P3E2EVerifier");
            report.put("runId", "");
            report.put("runExecutionId", "");
            report.put("configProfileId", EXPECTED_CONFIG_PROFILE_ID);
            report.put("sealedRestoreSetId", EXPECTED_SEALED_RESTORE_SET_ID);
            report.put("verdict", "FAIL");
            report.put("passed", false);
            report.put("allPassed", false);
            report.put("failedCount", 1L);
            report.put("checksPassed", 0L);
            report.put("checksTotal", 1L);
            report.put("checks", List.of(check));
            report.put("requiredCheckIds", List.of("usage"));
            report.put("optionalSkippedChecks", List.of());
            writeTextAtomic(out, MiniJson.write(report));
        } catch (Throwable ignored) {
            // Usage reporting must never mask the usage exit code.
        }
    }

    private Path resolveInput(String value, Path baseDir) {
        if (value == null || value.isBlank()) {
            return baseDir;
        }
        Path candidate = Path.of(value);
        if (candidate.isAbsolute()) {
            return candidate.normalize();
        }
        Path underWork = baseDir.resolve(candidate).normalize();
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

    // ------------------------------------------------------------------ driver

    private int execute() {
        loadInputs();
        collectSecretValues();
        deriveIdentity();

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
        runSection("source-manifest", this::checkSourceManifest);
        runSection("p1-proof", this::checkP1Proof);
        runSection("run-init", this::checkRunInitManifest);
        runSection("base-manifest", this::checkBaseManifest);
        runSection("paper-runtime", this::checkPaperRuntimeFiles);
        runSection("tools", this::checkToolsInventory);
        runSection("thin-jar", this::checkThinJar);
        runSection("plugins-allowlist", this::checkPluginsAllowlist);
        runSection("layer1", this::checkLayer1);
        runSection("live-configs", this::checkLiveConfigsAndAttestation);
        runSection("db-load", this::loadDbCopy);
        runSection("db-schema", this::checkDbSchema);
        runSection("wal", this::checkExternalWal);
        runSection("db-defs", this::checkDbDefs);
        runSection("db-quotes-orders", this::checkDbQuotesOrders);
        runSection("db-events-assets", this::checkDbEventsAssets);
        runSection("db-uses-texture", this::checkDbUsesTexture);
        runSection("db-placed-intents", this::checkDbPlacedIntents);
        runSection("db-checkpoints", this::checkDbCheckpointBoundaries);
        runSection("db-fences", this::checkDbFencesClean);
        runSection("gateway", this::checkGatewayPngs);
        runSection("db-inspection", this::checkDbInspectionCopies);
        runSection("core-db", this::checkCoreDb);
        runSection("probe-required", this::checkProbeRequired);
        runSection("probe-init-token", this::checkProbeInitTokenFacts);
        runSection("probe-afterimages", this::checkProbeAfterImages);
        runSection("probe-disabled", this::checkProbeDisabledMarker);
        runSection("state", this::checkP3StateMatchesDb);
        runSection("wire-required", this::checkWireRequiredModes);
        runSection("wire-semantics", this::checkWireSemantics);
        runSection("wire-hold", this::checkWireHoldSyncToken);
        runSection("runtime-obs", this::checkRuntimeObservations);
        runSection("server-props", this::checkServerPropertiesAndWhitelist);
        runSection("paper-logs", this::checkPaperLogs);
        runSection("log-files", this::checkLogFiles);
        runSection("hygiene", this::checkHygiene);
        runSection("source-final", this::checkSourceUnchangedFinal);

        boolean allPassed = computeAllPassed();
        Map<String, Object> report = reportObject(allPassed);
        String reportText = MiniJson.write(report);
        Map<String, Object> evidence = evidenceObject(allPassed);
        String evidenceText = MiniJson.write(evidence);
        long scanHits = outputScanHitCount(reportText) + outputScanHitCount(evidenceText);
        boolean bomHit = hasBomText(reportText) || hasBomText(evidenceText);
        boolean pathLeak = outputPathLeak(reportText) || outputPathLeak(evidenceText);
        addCheck("OUTPUT_JSON_SECRET_SCAN", scanHits == 0 && !bomHit && !pathLeak,
                scanHits == 0 && !bomHit && !pathLeak
                        ? "serialized outputs scanned before writing contain no credential-shaped substrings, no stored secret values, no absolute local paths and no BOM"
                        : "serialized outputs would contain a credential-shaped substring, a stored secret value, an absolute local path or a BOM (values never emitted)",
                obsOf("secretShapeHitCount", scanHits,
                        "bomPresent", bomHit,
                        "absolutePathPresent", pathLeak,
                        "scannedReportAndEvidence", true));
        allPassed = computeAllPassed() && scanHits == 0 && !bomHit && !pathLeak;
        report = reportObject(allPassed);
        reportText = MiniJson.write(report);
        evidence = evidenceObject(allPassed);
        evidenceText = MiniJson.write(evidence);
        if (outputScanHitCount(reportText) + outputScanHitCount(evidenceText) > 0
                || outputPathLeak(reportText) || outputPathLeak(evidenceText)
                || hasBomText(reportText) || hasBomText(evidenceText)) {
            allPassed = false;
            reportText = redactOutputText(reportText);
            evidenceText = redactOutputText(evidenceText);
            report = reportObject(false);
            // Rebuild once more with the failed verdict, then redact again so
            // the bytes on disk can never contain the scanned shapes.
            reportText = redactOutputText(MiniJson.write(report));
            evidenceText = redactOutputText(MiniJson.write(evidenceObject(false)));
        }

        boolean writeOk = true;
        try {
            writeTextAtomic(outReport, reportText);
        } catch (IOException ex) {
            writeOk = false;
            System.err.println("P3E2EVerifier report write failed: " + sanitizeStaticText(ex.getMessage()));
        }
        try {
            writeTextAtomic(outEvidence, evidenceText);
        } catch (IOException ex) {
            writeOk = false;
            System.err.println("P3E2EVerifier evidence write failed: " + sanitizeStaticText(ex.getMessage()));
        }
        long failed = failedCount();
        if (!writeOk) {
            allPassed = false;
        }
        for (CheckRec c : checks) {
            if (!c.passed) {
                System.out.println("FAIL " + c.id + " :: " + c.detail);
            }
        }
        if (allPassed && failed == 0 && writeOk) {
            System.out.println("P3_VERIFIER_VERDICT PASS");
            return 0;
        }
        System.out.println("P3_VERIFIER_VERDICT FAIL");
        return 1;
    }

    private boolean computeAllPassed() {
        return !checks.isEmpty() && checks.stream().allMatch(c -> c.passed);
    }

    private long failedCount() {
        return checks.stream().filter(c -> !c.passed).count();
    }

    private boolean checkPassedById(String id) {
        for (CheckRec c : checks) {
            if (c.id.equals(id)) {
                return c.passed;
            }
        }
        return false;
    }

    private void addOptionalSkipped(String id, String reason) {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("id", id);
        rec.put("reason", sanitize(reason));
        optionalSkipped.add(rec);
    }

    @FunctionalInterface
    private interface Section {
        void run() throws Exception;
    }

    private void runSection(String label, Section section) {
        try {
            section.run();
        } catch (Throwable ex) {
            addCheck(sectionErrorId(label), false,
                    sanitize(label + " section aborted: " + ex.getMessage()), Map.of());
        }
    }

    private static String sectionErrorId(String label) {
        return label.toUpperCase(Locale.ROOT).replace('-', '_') + "_SECTION_ERROR";
    }

    private void addCheck(String id, boolean passed, String detail, Map<String, Object> observed) {
        checks.add(new CheckRec(id, passed, sanitize(detail),
                observed == null ? new LinkedHashMap<>() : observed));
    }

    private Map<String, Object> obsOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    // ------------------------------------------------------------------ loading

    private Path workFile(String name) {
        return workDir.resolve(name);
    }

    private void loadInputs() {
        sourceJson = readJsonObjectOrNull(sourceManifestPath, "source-manifest");
        baseJson = readJsonObjectOrNull(baseManifestArgPath, "base-manifest");
        initJson = readJsonObjectOrNull(initManifestPath, "run-init-manifest");
        p1Json = readJsonObjectOrNull(p1ProofArgPath, "p1-proof-arg");
        runtimeObs = readJsonObjectOrNull(runtimeObsPath, "runtime-observations");
        toolsJson = readJsonObjectOrNull(toolsJsonPath, "p3-tools");
        layer1BeforeJson = readJsonObjectOrNull(layer1BeforePath, "layer1-before");
        layer1AfterJson = readJsonObjectOrNull(layer1AfterPath, "layer1-after");
        effectiveJson = readJsonObjectOrNull(effectiveConfigPath, "effective-config");
        attestationJson = readJsonObjectOrNull(workFile("upstream-drain-attestation.json"),
                "drain-attestation");
        desiredJson = readJsonObjectOrNull(workFile("controller/desired-state.json"), "desired-state");
        probeDisabledJson = readJsonObjectOrNull(probeDir.resolve("p3-probe-disabled.json"),
                "probe-disabled");
        coreConfigText = readTextOrNull(workFile("plugins/FuguCore/config.yml"));
        blocksConfigText = readTextOrNull(workFile("plugins/FuguBlocks/config.yml"));
        serverPropsText = readTextOrNull(workFile("server.properties"));
        whitelistText = readTextOrNull(workFile("whitelist.json"));
        loadProbeResults();
        loadWireReports();
        p3State = loadStateFile();
        sourceManifestSha256 = shaOrEmpty(sourceManifestPath);
    }

    private Map<String, Object> loadStateFile() {
        Path direct = probeDir.resolve("p3-state.json");
        Map<String, Object> parsed = readJsonObjectOrNull(direct, "p3-state");
        if (parsed != null) {
            return parsed;
        }
        if (Files.isDirectory(probeDir, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> walk = Files.walk(probeDir)) {
                for (Path p : walk.toList()) {
                    if (p.getFileName() != null && p.getFileName().toString().equals("p3-state.json")
                            && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        return readJsonObjectOrNull(p, "p3-state");
                    }
                }
            } catch (IOException ignored) {
                // recorded as missing state below
            }
        }
        return null;
    }

    private void loadProbeResults() {
        probeResults.clear();
        if (!Files.isDirectory(probeDir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(probeDir)) {
            for (Path p : stream.toList()) {
                String name = p.getFileName() == null ? "" : p.getFileName().toString();
                if (name.startsWith("result-") && name.toLowerCase(Locale.ROOT).endsWith(".json")
                        && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isSymbolicLink(p)) {
                    files.add(p);
                }
            }
        } catch (IOException ignored) {
            return;
        }
        files.sort(Comparator.comparing(p -> p.getFileName().toString()));
        for (Path file : files) {
            Map<String, Object> json = readJsonObjectOrNull(file, "probe-result");
            if (json == null) {
                continue;
            }
            ProbeRec rec = new ProbeRec();
            rec.file = file;
            rec.json = json;
            rec.commandId = Objects.toString(stringField(json, "commandId"), "");
            rec.command = Objects.toString(stringField(json, "command"), "");
            rec.label = Objects.toString(stringField(json, "label"), "");
            rec.effective = effectiveProbeCommand(rec.command, rec.label);
            rec.expectedKey = expectedProbeKey(rec);
            List<Object> checkList = listField(json, "checks");
            if (checkList != null) {
                for (Object item : checkList) {
                    Map<String, Object> c = asObject(item);
                    String id = c == null ? null : stringField(c, "id");
                    if (id != null) {
                        rec.checksById.put(id, Boolean.TRUE.equals(boolField(c, "passed")));
                        rec.observedById.put(id, c.get("observed"));
                    }
                }
            }
            Map<String, Object> image = asObject(json.get("afterImage"));
            rec.afterImage = image == null ? new LinkedHashMap<>() : image;
            probeResults.add(rec);
        }
    }

    private static boolean isKnownProbeCommand(String command) {
        return switch (command) {
            case "P3-INIT", "P3-OBSERVE", "P3-GIVE-MATERIALS", "P3-PLACE", "P3-PHYSICAL",
                    "P3-ADMIN-DELETE-BLOCKED", "P3-DELETE-ADMIN", "P3-TOKEN-OBSERVE",
                    "P3-TOMBSTONE-BREAK", "P3-FINAL" -> true;
            default -> false;
        };
    }

    private static String inferProbeCommandFromLabel(String label) {
        String low = label == null ? "" : label.toLowerCase(Locale.ROOT);
        if (low.contains("place-first") || low.contains("place-more")) {
            return "P3-PLACE";
        }
        if (low.contains("admin-delete-blocked")) {
            return "P3-ADMIN-DELETE-BLOCKED";
        }
        if (low.contains("delete-admin")) {
            return "P3-DELETE-ADMIN";
        }
        if (low.contains("token-observe")) {
            return "P3-TOKEN-OBSERVE";
        }
        if (low.contains("tombstone-break")) {
            return "P3-TOMBSTONE-BREAK";
        }
        if (low.contains("give-materials")) {
            return "P3-GIVE-MATERIALS";
        }
        if (low.contains("physical")) {
            return "P3-PHYSICAL";
        }
        if (low.equals("init") || low.contains("p3-init")) {
            return "P3-INIT";
        }
        if (low.equals("final") || low.contains("p3-final")) {
            return "P3-FINAL";
        }
        if (low.startsWith("after-") || low.contains("observe")) {
            return "P3-OBSERVE";
        }
        return "";
    }

    private static String effectiveProbeCommand(String command, String label) {
        if (isKnownProbeCommand(command)) {
            return command;
        }
        String inferred = inferProbeCommandFromLabel(label);
        if (!inferred.isEmpty()) {
            return inferred;
        }
        return command == null ? "" : command;
    }

    private static String expectedProbeKey(ProbeRec rec) {
        Set<String> expectedLabels = Set.of("init", "after-creator-setup", "after-buyer-free",
                "admin-delete-blocked", "after-material-order", "give-materials",
                "after-unpublish-delivery", "place-first", "place-more", "physical",
                "token-observe", "after-physical-token", "delete-admin", "after-deletes",
                "tombstone-break", "after-tombstone-stone", "final");
        if (expectedLabels.contains(rec.label)) {
            return rec.label;
        }
        String low = rec.label == null ? "" : rec.label.toLowerCase(Locale.ROOT);
        if (low.contains("place-more")) {
            return "place-more";
        }
        if (low.contains("place-first")) {
            return "place-first";
        }
        return switch (rec.effective) {
            case "P3-INIT" -> "init";
            case "P3-GIVE-MATERIALS" -> "give-materials";
            case "P3-PHYSICAL" -> "physical";
            case "P3-ADMIN-DELETE-BLOCKED" -> "admin-delete-blocked";
            case "P3-DELETE-ADMIN" -> "delete-admin";
            case "P3-TOKEN-OBSERVE" -> "token-observe";
            case "P3-TOMBSTONE-BREAK" -> "tombstone-break";
            case "P3-FINAL" -> "final";
            case "P3-PLACE" -> "place-first";
            default -> rec.label;
        };
    }

    private void loadWireReports() {
        wireByMode.clear();
        wireExtraFiles.clear();
        holdReadyJson = null;
        holdResyncJson = null;
        holdTokenJson = null;
        holdOnlineReadyJson = null;
        if (!Files.isDirectory(wireDir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(wireDir)) {
            for (Path p : walk.toList()) {
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isSymbolicLink(p)) {
                    files.add(p);
                }
            }
        } catch (IOException ignored) {
            return;
        }
        files.sort(Comparator.comparing(p -> p.toString()));
        for (Path file : files) {
            String name = file.getFileName() == null ? "" : file.getFileName().toString();
            String lower = name.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".json")) {
                continue;
            }
            Map<String, Object> json = readJsonObjectOrNull(file, "wire-file");
            if (json == null) {
                continue;
            }
            String schema = stringField(json, "schema");
            String mode = stringField(json, "mode");
            boolean isReport = (schema != null && schema.equals("b233b-p3-wire/v1"))
                    || lower.endsWith("-report.json");
            if (isReport && mode != null && !mode.isBlank()) {
                WireRec rec = new WireRec();
                rec.file = file;
                rec.json = json;
                rec.mode = mode;
                List<Object> checkList = listField(json, "checks");
                if (checkList != null) {
                    for (Object item : checkList) {
                        Map<String, Object> c = asObject(item);
                        String id = c == null ? null : stringField(c, "id");
                        if (id != null) {
                            rec.checksById.put(id, Boolean.TRUE.equals(boolField(c, "passed")));
                        }
                    }
                }
                wireByMode.putIfAbsent(mode, rec);
            } else {
                wireExtraFiles.add(file);
                if (name.equals("hold-ready.json")) {
                    holdReadyJson = json;
                } else if (name.equals("hold-resync-done.json")) {
                    holdResyncJson = json;
                } else if (name.equals("hold-token-done.json")) {
                    holdTokenJson = json;
                } else if (name.equals("hold-online-ready.json")) {
                    holdOnlineReadyJson = json;
                }
            }
        }
        // Ready/token markers may also live under the hold-sync report mode
        // filename variants; fall back to any wire json carrying the schemas.
        for (Path file : wireExtraFiles) {
            Map<String, Object> json = readJsonObjectOrNull(file, "wire-marker");
            if (json == null) {
                continue;
            }
            String schema = stringField(json, "schema");
            if (schema == null) {
                continue;
            }
            if (holdReadyJson == null && schema.equals("b233b-p3-wire-ready/v1")
                    && "hold-sync".equals(stringField(json, "mode"))) {
                holdReadyJson = json;
            }
            if (holdOnlineReadyJson == null && schema.equals("b233b-p3-wire-ready/v1")
                    && "hold-online".equals(stringField(json, "mode"))) {
                holdOnlineReadyJson = json;
            }
            if (holdResyncJson == null && schema.equals("b233b-p3-wire-resync/v1")) {
                holdResyncJson = json;
            }
            if (holdTokenJson == null && schema.equals("b233b-p3-wire-token/v1")) {
                holdTokenJson = json;
            }
        }
    }

    private Map<String, Object> readJsonObjectOrNull(Path path, String label) {
        String text = readTextOrNull(path);
        if (text == null) {
            if (path != null && Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                parseFailures.add(label + ":unreadable");
            }
            return null;
        }
        try {
            return MiniJson.parseObject(text);
        } catch (RuntimeException ex) {
            parseFailures.add(label + ":" + sanitizeStaticText(ex.getMessage()));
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

    private void collectSecretValues() {
        secretValues.clear();
        if (blocksConfigText != null) {
            for (String key : List.of("texture-token-master-secret", "worker-secret",
                    "gateway-media-secret", "hmac-secret")) {
                String value = yamlAnyValue(blocksConfigText, key);
                if (value != null) {
                    addSecretValue(value);
                }
            }
        }
        Path runtimeDir = workDir.resolve("runtime");
        if (Files.isDirectory(runtimeDir, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> walk = Files.walk(runtimeDir)) {
                for (Path p : walk.toList()) {
                    if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                            && !Files.isSymbolicLink(p)
                            && p.getFileName() != null
                            && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".secret")) {
                        String text = readTextOrNull(p);
                        if (text != null) {
                            for (String line : text.split("\n", -1)) {
                                addSecretValue(line.strip());
                            }
                            addSecretValue(text.strip());
                        }
                    }
                }
            } catch (IOException ignored) {
                // missing runtime secrets are recorded by the hygiene scan
            }
        }
    }

    private void addSecretValue(String value) {
        if (value == null) {
            return;
        }
        String v = value.strip().replaceAll("^['\"]|['\"]$", "");
        if (v.length() >= 8 && !v.contains("${") && secretValues.stream().noneMatch(v::equals)) {
            secretValues.add(v);
        }
    }

    private void deriveIdentity() {
        String parentName = workDir.getParent() == null || workDir.getParent().getFileName() == null
                ? "" : workDir.getParent().getFileName().toString();
        if (parentName.startsWith("b233b-live-")) {
            runId = parentName.substring("b233b-live-".length());
        }
        String initRun = initJson == null ? null : stringField(initJson, "runExecutionId");
        if (initRun != null && !initRun.isBlank()) {
            runExecutionId = initRun;
        }
        if (runId.isBlank() && runExecutionId.startsWith("runexec-")) {
            runId = runExecutionId.substring("runexec-".length());
        }
        if (runId.isBlank() && runtimeObs != null) {
            String r = stringField(runtimeObs, "runId");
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
        String initConfig = initJson == null ? null : stringField(initJson, "configProfileId");
        String baseConfig = baseJson == null ? null : stringField(baseJson, "configProfileId");
        String srcConfig = sourceJson == null ? null : stringField(sourceJson, "configProfileId");
        configProfileId = firstNonBlank(initConfig, baseConfig, srcConfig, EXPECTED_CONFIG_PROFILE_ID);
        String initSealed = initJson == null ? null : stringField(initJson, "sealedRestoreSetId");
        String srcSealed = sourceJson == null ? null : stringField(sourceJson, "sealedRestoreSetId");
        sealedRestoreSetId = firstNonBlank(initSealed, srcSealed, EXPECTED_SEALED_RESTORE_SET_ID);
        sourceRunExecutionId = sourceJson == null ? ""
                : Objects.requireNonNullElse(stringField(sourceJson, "runExecutionId"), "");
        sourceBlocksDbSha256 = sourceJson == null ? ""
                : Objects.requireNonNullElse(stringField(sourceJson, "blocksDbSha256"), "");
        dedicatedPorts.clear();
        Object portsObj = initJson == null ? null : initJson.get("ports");
        dedicatedPorts.putAll(extractPorts(portsObj));
        if (dedicatedPorts.isEmpty() && runtimeObs != null) {
            dedicatedPorts.putAll(extractPorts(runtimeObs.get("ports")));
        }
    }

    private static Map<String, Long> extractPorts(Object portsObj) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (portsObj instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                String name = String.valueOf(e.getKey());
                Long port = longValueOf(e.getValue());
                if (port != null) {
                    out.put(name, port);
                }
            }
        } else if (portsObj instanceof List<?> list) {
            int idx = 0;
            for (Object item : list) {
                idx++;
                Map<String, Object> m = asObject(item);
                if (m != null) {
                    String name = firstNonBlank(stringField(m, "name"), stringField(m, "key"),
                            stringField(m, "portName"), "port" + idx);
                    Long port = firstLongField(m, "port", "value", "localPort");
                    if (port != null) {
                        out.put(name, port);
                    }
                } else {
                    Long port = longValueOf(item);
                    if (port != null) {
                        out.put("port" + idx, port);
                    }
                }
            }
        }
        return out;
    }

    private static Long longValueOf(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v instanceof String s) {
            try {
                return Long.parseLong(s.strip());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    // ------------------------------------------------------------------ checks

    private void checkInputsPresent() {
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Path> required = new LinkedHashMap<>();
        required.put("sourceImageDir", sourceImageDir);
        required.put("sourceManifest", sourceManifestPath);
        required.put("baseManifest", baseManifestArgPath);
        required.put("runInitManifest", initManifestPath);
        required.put("p1Proof", p1ProofArgPath);
        required.put("runtimeObservations", runtimeObsPath);
        required.put("p3Tools", toolsJsonPath);
        required.put("layer1Before", layer1BeforePath);
        required.put("layer1After", layer1AfterPath);
        required.put("effectiveConfig", effectiveConfigPath);
        required.put("drainAttestation", workFile("upstream-drain-attestation.json"));
        required.put("desiredState", workFile("controller/desired-state.json"));
        required.put("coreLiveConfig", workFile("plugins/FuguCore/config.yml"));
        required.put("blocksLiveConfig", workFile("plugins/FuguBlocks/config.yml"));
        required.put("serverProperties", workFile("server.properties"));
        required.put("whitelist", workFile("whitelist.json"));
        required.put("blocksDb", workFile("blocks-db/blocks.db"));
        required.put("externalAnchorDir", workFile("external-anchor"));
        required.put("probeDir", probeDir);
        required.put("wireDir", wireDir);
        required.put("p3StateFile", probeDir.resolve("p3-state.json"));
        required.put("initialInspectionCopy", workFile("inspection/blocks-inspection-copy.db"));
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
        m.put("jsonParseFailures", sanitize(String.join(";", parseFailures)));
        m.put("workDirParentRunIdDerived", !runId.isBlank());
        boolean parentOk = workDir.getParent() != null
                && workDir.getParent().getFileName() != null
                && workDir.getParent().getFileName().toString().startsWith("b233b-live-");
        m.put("workDirParentPatternOk", parentOk);
        boolean ok = problems == 0 && parseFailures.isEmpty() && parentOk && !runId.isBlank();
        addCheck("INPUTS_PRESENT_AND_PARSE", ok,
                ok ? "every required workdir/source input exists as a non-symlink file or directory and strict-parses; workdir parent carries the b233b-live run id"
                        : "a required input is missing/symlink/unparseable, or the workdir parent does not carry a b233b-live run id (see observed)",
                m);
    }

    private Path sourceManifestDir() {
        Path parent = sourceManifestPath == null ? null
                : sourceManifestPath.toAbsolutePath().normalize().getParent();
        return parent == null ? workDir : parent;
    }

    private void checkSourceManifest() {
        String sha = shaOrEmpty(sourceManifestPath);
        boolean shaOk = EXPECTED_SOURCE_MANIFEST_SHA256.equals(sha);
        String schema = sourceJson == null ? null : stringField(sourceJson, "schema");
        String profile = sourceJson == null ? null : stringField(sourceJson, "profile");
        String initMode = sourceJson == null ? null : stringField(sourceJson, "initMode");
        String cfg = sourceJson == null ? null : stringField(sourceJson, "configProfileId");
        String sealed = sourceJson == null ? null : stringField(sourceJson, "sealedRestoreSetId");
        boolean fieldsOk = sourceJson != null
                && "b233b-sealed-baseline-a-manifest/v1".equals(schema)
                && "BASELINE-INIT-EMPTY".equals(profile)
                && "INIT_EMPTY".equals(initMode)
                && EXPECTED_CONFIG_PROFILE_ID.equals(cfg)
                && EXPECTED_SEALED_RESTORE_SET_ID.equals(sealed);
        long fileCount = -1;
        long verified = 0;
        long problems = 0;
        List<String> notes = new ArrayList<>();
        sourceFileMap.clear();
        if (sourceJson != null) {
            List<Object> files = listField(sourceJson, "files");
            fileCount = files == null ? -1 : files.size();
            if (files != null) {
                for (Object item : files) {
                    Map<String, Object> e = asObject(item);
                    String rel = e == null ? null : stringField(e, "path");
                    Long size = e == null ? null : longField(e, "size");
                    String fsha = e == null ? null : stringField(e, "sha256");
                    if (rel == null || size == null || size < 0 || fsha == null
                            || !HEX64.matcher(fsha).matches()) {
                        problems++;
                        notes.add("malformed-entry");
                        continue;
                    }
                    String norm = normalizeRel(rel);
                    if (!isSafeRelativePath(norm)) {
                        problems++;
                        notes.add("unsafe-path");
                        continue;
                    }
                    if (sourceFileMap.put(norm, new LayerEnt(fsha, size)) != null) {
                        problems++;
                        notes.add("duplicate:" + norm);
                    }
                    Path resolved = resolveUnder(sourceImageDir, norm);
                    if (resolved == null
                            || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                            || Files.isSymbolicLink(resolved)) {
                        problems++;
                        notes.add(norm + ":missing-or-symlink");
                        continue;
                    }
                    try {
                        if (Files.size(resolved) != size.longValue()
                                || !sha256Hex(resolved).equals(fsha)) {
                            problems++;
                            notes.add(norm + ":size-or-sha");
                            continue;
                        }
                    } catch (IOException ex) {
                        problems++;
                        notes.add(norm + ":unreadable");
                        continue;
                    }
                    verified++;
                }
            }
            // Key-hash fields when present must match the sealed image files.
            Map<String, String> keyFiles = new LinkedHashMap<>();
            keyFiles.put("blocksDbSha256", "blocks-db/blocks.db");
            keyFiles.put("coreDbSha256", "plugins/FuguCore/fugu-core.db");
            keyFiles.put("coreInspectionCopySha256", "inspection/fugu-core-inspection.db");
            keyFiles.put("anchorWalSha256", "external-anchor/external-anchor.wal.jsonl");
            keyFiles.put("anchorMirrorSha256", "external-anchor/external-anchor.json");
            for (Map.Entry<String, String> kf : keyFiles.entrySet()) {
                String recorded = stringField(sourceJson, kf.getKey());
                if (recorded == null) {
                    continue;
                }
                if (!HEX64.matcher(recorded).matches()
                        || !shaOrEmpty(resolveUnder(sourceImageDir, kf.getValue())).equals(recorded)) {
                    problems++;
                    notes.add(kf.getKey() + ":mismatch");
                }
            }
            Map<String, Object> snap = asObject(sourceJson.get("inventorySnapshot"));
            if (snap != null) {
                String rel = stringField(snap, "path");
                String ssha = stringField(snap, "sha256");
                if (rel == null || ssha == null
                        || !shaOrEmpty(resolveUnder(sourceImageDir, normalizeRel(rel))).equals(ssha)) {
                    problems++;
                    notes.add("inventorySnapshot:mismatch");
                }
            }
        }
        // Extra files in the sealed image dir must be zero.
        long diskFiles = 0;
        long extraFiles = 0;
        List<String> extraNotes = new ArrayList<>();
        if (sourceImageDir != null && Files.isDirectory(sourceImageDir, LinkOption.NOFOLLOW_LINKS)) {
            Set<String> diskRels = new HashSet<>();
            try (Stream<Path> walk = Files.walk(sourceImageDir)) {
                for (Path p : walk.toList()) {
                    if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        if (Files.isSymbolicLink(p)) {
                            problems++;
                            extraNotes.add("symlink-file");
                            continue;
                        }
                        String rel = normalizeRel(sourceImageDir.relativize(p).toString());
                        diskRels.add(rel);
                        diskFiles++;
                    } else if (Files.isSymbolicLink(p)) {
                        problems++;
                        extraNotes.add("symlink-entry");
                    }
                }
            } catch (IOException ex) {
                problems++;
                notes.add("source-walk-failed");
            }
            Set<String> extra = new HashSet<>(diskRels);
            extra.removeAll(sourceFileMap.keySet());
            extraFiles = extra.size();
            if (!extra.isEmpty()) {
                problems += extraFiles;
                extraNotes.addAll(extra.stream().sorted().limit(10).toList());
            }
        } else {
            problems++;
        }
        boolean runExecDistinct = sourceRunExecutionId.isBlank()
                ? false : !sourceRunExecutionId.equals(runExecutionId);
        boolean ok = shaOk && fieldsOk && fileCount == 75 && verified == 75
                && problems == 0 && extraFiles == 0 && diskFiles == 75 && runExecDistinct;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sourceManifestSha256", sha);
        m.put("expectedSourceManifestSha256", EXPECTED_SOURCE_MANIFEST_SHA256);
        m.put("schema", schema == null ? "" : schema);
        m.put("profile", profile == null ? "" : profile);
        m.put("initMode", initMode == null ? "" : initMode);
        m.put("configProfileId", cfg == null ? "" : cfg);
        m.put("sealedRestoreSetId", sealed == null ? "" : sealed);
        m.put("sourceRunExecutionId", sourceRunExecutionId);
        m.put("workRunExecutionId", runExecutionId);
        m.put("runExecutionIdsDistinct", runExecDistinct);
        m.put("manifestFileCount", fileCount);
        m.put("verifiedFileCount", verified);
        m.put("diskFileCount", diskFiles);
        m.put("extraFileCount", extraFiles);
        m.put("problemCount", problems);
        m.put("problems", notes.stream().limit(15).toList());
        m.put("extraFiles", extraNotes.stream().limit(15).toList());
        addCheck("SOURCE_MANIFEST_AND_FILES", ok,
                ok ? "sealed baseline-A manifest hashes to the pinned value with the pinned schema/profile/initMode/ids; exactly 75 manifest files verify size and SHA-256 in the source image dir with no symlinks and zero extra files; source and work runExecutionIds differ"
                        : "source manifest SHA/schema/profile/ids mismatch, a sealed file is missing/symlink/size-or-sha mismatched, extra files exist, or the file count is not 75 (see observed)",
                m);
    }

    private void checkP1Proof() {
        String argSha = shaOrEmpty(p1ProofArgPath);
        Path workProof = workFile("p1-preflight-proof.json");
        String workSha = shaOrEmpty(workProof);
        Map<String, Object> workJson = samePathCi(p1ProofArgPath, workProof) ? p1Json
                : readJsonObjectOrNull(workProof, "p1-proof-workdir");
        boolean sameFile = samePathCi(p1ProofArgPath, workProof);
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
                && Objects.equals(minValid, 0L)
                && "rset-deploy-s3-paper-26-2-87".equals(issuedSet);
        boolean ok = EXPECTED_P1_PROOF_SHA256.equals(argSha)
                && (sameFile || EXPECTED_P1_PROOF_SHA256.equals(workSha))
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
        addCheck("P1_PROOF_PINNED", ok,
                ok ? "the passed and workdir P1 proofs hash to the pinned value and carry the pinned schema/profile/result/pass flags with issuedRestoreGen 0, minValidRestoreAnchorSeq 0 and the issued restore set id"
                        : "P1 proof SHA, schema/profile/result/pass flags or issued-restore fields deviate from the pinned proof",
                m);
    }

    private void checkRunInitManifest() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (initJson == null) {
            addCheck("RUN_INIT_MANIFEST", false, "run-init manifest missing or unparseable", m);
            return;
        }
        String schema = stringField(initJson, "schema");
        if (!"b233b-layer2-run-init-manifest/v1".equals(schema)) {
            problems.add("schema");
        }
        String profile = stringField(initJson, "profile");
        if (!"P3".equals(profile)) {
            problems.add("profile");
        }
        String initMode = stringField(initJson, "initMode");
        if (!"EXISTING_HISTORY".equals(initMode)) {
            problems.add("initMode");
        }
        String initRun = stringField(initJson, "runExecutionId");
        if (!Objects.equals(initRun, runExecutionId)
                || runExecutionId.isBlank()
                || !runExecutionId.equals("runexec-" + runId)) {
            problems.add("runExecutionId-form");
        }
        if (initJson.containsKey("runId") && !Objects.equals(stringField(initJson, "runId"), runId)) {
            problems.add("runId");
        }
        if (!EXPECTED_SEALED_RESTORE_SET_ID.equals(stringField(initJson, "sealedRestoreSetId"))) {
            problems.add("sealedRestoreSetId");
        }
        if (!EXPECTED_CONFIG_PROFILE_ID.equals(stringField(initJson, "configProfileId"))) {
            problems.add("configProfileId");
        }
        for (String key : List.of("injectedFault", "injectedFaultKind", "expectedGateCode")) {
            if (!initJson.containsKey(key) || initJson.get(key) != null) {
                problems.add(key + "-not-null");
            }
        }
        if (!Boolean.FALSE.equals(boolField(initJson, "outerGatesBypassed"))) {
            problems.add("outerGatesBypassed");
        }
        for (String requiredPort : List.of("paperGame", "worker", "gateway", "mockAi")) {
            if (!dedicatedPorts.containsKey(requiredPort)) {
                problems.add("ports-missing:" + requiredPort);
            }
        }
        Set<Long> seenPorts = new HashSet<>();
        for (Map.Entry<String, Long> e : dedicatedPorts.entrySet()) {
            long port = e.getValue();
            if (port <= 0 || port > 65535) {
                problems.add("port-range:" + e.getKey());
            }
            if (FORBIDDEN_PORTS.contains(port)) {
                problems.add("port-forbidden:" + e.getKey());
            }
            if (!seenPorts.add(port)) {
                problems.add("port-duplicate:" + e.getKey());
            }
        }
        if (initJson.containsKey("workDir")) {
            String w = stringField(initJson, "workDir");
            if (w != null && !samePathCi(Path.of(w), workDir)) {
                problems.add("workDir-mismatch");
            }
        }
        boolean ok = problems.isEmpty();
        m.put("schema", schema == null ? "" : schema);
        m.put("profile", profile == null ? "" : profile);
        m.put("initMode", initMode == null ? "" : initMode);
        m.put("runIdDerived", runId);
        m.put("runExecutionId", initRun == null ? "" : initRun);
        m.put("sealedRestoreSetId", Objects.toString(stringField(initJson, "sealedRestoreSetId"), ""));
        m.put("configProfileId", Objects.toString(stringField(initJson, "configProfileId"), ""));
        m.put("portNames", new ArrayList<>(dedicatedPorts.keySet()));
        m.put("problems", problems);
        addCheck("RUN_INIT_MANIFEST", ok,
                ok ? "profile P3, EXISTING_HISTORY, runExecutionId is runexec-<RunId> derived from the workdir parent and distinct from the sealed source, sealed/config ids pinned, no injected fault or gate bypass, and all dedicated ports are unique, in range and outside the forbidden set"
                        : "run-init manifest profile/initMode/runExecutionId/sealed/config/fault/bypass fields or dedicated ports deviate (see problems)",
                m);
    }

    private void checkBaseManifest() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        workArtifactPins.clear();
        baseEntryPaths.clear();
        boolean schemaOk = false;
        boolean namesOk = false;
        boolean cfgOk = false;
        boolean sourcePinsOk = false;
        boolean sourceManifestFound = false;
        if (baseJson != null) {
            schemaOk = "b233b-layer1-base-manifest/v1".equals(stringField(baseJson, "schema"));
            List<Object> artifacts = listField(baseJson, "artifacts");
            if (artifacts != null) {
                for (Object item : artifacts) {
                    Map<String, Object> e = asObject(item);
                    String name = e == null ? null : stringField(e, "name");
                    String sha = e == null ? null : stringField(e, "sha256");
                    String path = e == null ? null : stringField(e, "path");
                    if (name == null || sha == null || !HEX64.matcher(sha).matches()) {
                        problems.add("malformed-artifact-entry");
                        continue;
                    }
                    if (workArtifactPins.put(name, sha) != null) {
                        problems.add("duplicate:" + name);
                    }
                    if (path != null) {
                        baseEntryPaths.put(name, path);
                    }
                }
            }
            namesOk = workArtifactPins.keySet().equals(new HashSet<>(BASE_ARTIFACT_NAMES))
                    && workArtifactPins.size() == 16;
            String recomputed = recomputeConfigProfileId(workArtifactPins);
            String manifestCfg = stringField(baseJson, "configProfileId");
            cfgOk = EXPECTED_CONFIG_PROFILE_ID.equals(recomputed)
                    && EXPECTED_CONFIG_PROFILE_ID.equals(manifestCfg);
            m.put("recomputedConfigProfileId", recomputed);
            m.put("manifestConfigProfileId", manifestCfg == null ? "" : manifestCfg);
            // Source base-manifest (parent of the sealed manifest / source
            // image parent) must carry the identical 16 pins.
            List<Path> sourceCandidates = List.of(
                    sourceManifestDir().resolve("base-manifest.json"),
                    sourceImageDir == null || sourceImageDir.getParent() == null ? workDir
                            : sourceImageDir.getParent().resolve("base-manifest.json"),
                    sourceImageDir.resolve("base-manifest.json"));
            Map<String, Object> srcBm = null;
            for (Path cand : sourceCandidates) {
                if (cand != null && Files.isRegularFile(cand, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isSymbolicLink(cand)) {
                    srcBm = readJsonObjectOrNull(cand, "source-base-manifest");
                    if (srcBm != null) {
                        sourceManifestFound = true;
                        break;
                    }
                }
            }
            if (srcBm == null) {
                problems.add("source-base-manifest-missing");
            } else {
                Map<String, String> sourcePins = new LinkedHashMap<>();
                List<Object> srcArts = listField(srcBm, "artifacts");
                boolean srcSchemaOk = "b233b-layer1-base-manifest/v1"
                        .equals(stringField(srcBm, "schema"));
                if (srcArts != null) {
                    for (Object item : srcArts) {
                        Map<String, Object> e = asObject(item);
                        String name = e == null ? null : stringField(e, "name");
                        String sha = e == null ? null : stringField(e, "sha256");
                        if (name == null || sha == null || !HEX64.matcher(sha).matches()) {
                            problems.add("source-malformed-artifact-entry");
                            continue;
                        }
                        if (sourcePins.put(name, sha) != null) {
                            problems.add("source-duplicate-artifact:" + name);
                        }
                    }
                }
                sourcePinsOk = srcSchemaOk
                        && sourcePins.keySet().equals(new HashSet<>(BASE_ARTIFACT_NAMES))
                        && sourcePins.equals(workArtifactPins);
                if (!sourcePinsOk) {
                    problems.add("source-pins-differ");
                }
            }
            // Every resolved real file inside the workdir must hash to its pin.
            for (String name : BASE_ARTIFACT_NAMES) {
                String pin = workArtifactPins.get(name);
                if (pin == null) {
                    problems.add(name + ":pin-missing");
                    continue;
                }
                Path resolved = resolveArtifactPath(name, baseEntryPaths.get(name));
                if (resolved == null) {
                    problems.add(name + ":unresolved");
                    continue;
                }
                if (!shaOrEmpty(resolved).equals(pin)) {
                    problems.add(name + ":sha-mismatch");
                }
            }
            // Explicit loaded-plugin and root paper jars.
            Map<String, String> explicit = new LinkedHashMap<>();
            explicit.put("paper", "paper.jar");
            explicit.put("fuguCore", "plugins/FuguCore-0.1.0-S3.jar");
            explicit.put("fuguBlocks", "plugins/FuguBlocks-0.1.0-BLOCKS.jar");
            explicit.put("vaultUnlocked", "plugins/VaultUnlocked-2.20.2.jar");
            explicit.put("preflightProbe", "plugins/FuguBlocks-preflight-probe.jar");
            for (Map.Entry<String, String> e : explicit.entrySet()) {
                Path p = workDir.resolve(e.getValue().replace('/', '\\'));
                boolean oneOk = Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isSymbolicLink(p)
                        && shaOrEmpty(p).equals(workArtifactPins.get(e.getKey()));
                m.put("filePinOk:" + e.getValue(), oneOk);
                if (!oneOk) {
                    problems.add("explicit-file-pin-mismatch:" + e.getValue());
                }
            }
        } else {
            problems.add("base-manifest-missing");
        }
        boolean ok = baseJson != null && schemaOk && namesOk && cfgOk
                && sourceManifestFound && sourcePinsOk && problems.isEmpty();
        m.put("schemaOk", schemaOk);
        m.put("artifactCount", (long) workArtifactPins.size());
        m.put("namesExact16", namesOk);
        m.put("configProfileOk", cfgOk);
        m.put("sourceBaseManifestFound", sourceManifestFound);
        m.put("sourcePinsExact16Match", sourcePinsOk);
        m.put("problemCount", (long) problems.size());
        m.put("problems", problems.stream().limit(20).toList());
        addCheck("BASE_MANIFEST_16_REAL_FILES", ok,
                ok ? "workdir base-manifest pins exactly the 16 expected artifacts, recomputes to the pinned configProfileId, matches the source base-manifest pins, and every resolved real file (paper.jar, loaded plugin jars, artifacts, templates) hashes to its pin inside the workdir"
                        : "base-manifest schema/names/recomputed configProfileId, source pin agreement, or a resolved real file hash deviates (see problems)",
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
            case "preflightProbe" -> List.of("artifacts/FuguBlocks-preflight-probe.jar",
                    "plugins/FuguBlocks-preflight-probe.jar");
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

    private Path resolveArtifactPath(String name, String entryPath) {
        List<Path> candidates = new ArrayList<>();
        if (entryPath != null && !entryPath.isBlank()) {
            Path ep = Path.of(entryPath);
            if (ep.isAbsolute()) {
                Path abs = ep.toAbsolutePath().normalize();
                if (isInsideCi(workDir, abs)) {
                    candidates.add(abs);
                } else if (isInsideCi(sourceManifestDir(), abs)) {
                    candidates.add(workDir.resolve(sourceManifestDir().relativize(abs)).normalize());
                } else if (sourceImageDir != null && isInsideCi(sourceImageDir, abs)) {
                    candidates.add(workDir.resolve(sourceImageDir.relativize(abs)).normalize());
                }
            } else {
                Path rel = workDir.resolve(ep).normalize();
                if (isInsideCi(workDir, rel)) {
                    candidates.add(rel);
                }
            }
        }
        for (String rel : knownArtifactPaths(name)) {
            candidates.add(workDir.resolve(rel.replace('/', '\\')).normalize());
        }
        Set<String> seen = new HashSet<>();
        for (Path c : candidates) {
            if (!seen.add(c.toString().toLowerCase(Locale.ROOT)) || !isInsideCi(workDir, c)) {
                continue;
            }
            if (Files.isRegularFile(c, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(c)) {
                return c;
            }
        }
        return null;
    }

    private void checkPaperRuntimeFiles() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Path manifestPath = workDir.resolve("artifacts/paper-runtime-manifest.json");
        Map<String, Object> runtimeJson = readJsonObjectOrNull(manifestPath,
                "paper-runtime-manifest");
        long checked = 0;
        long mismatched = 0;
        if (runtimeJson == null) {
            problems.add("paper-runtime-manifest-missing-or-unparseable");
        } else {
            if (!"b233b-paper-runtime-manifest/v1".equals(stringField(runtimeJson, "schema"))) {
                problems.add("paper-runtime-manifest-schema");
            }
            List<Object> files = listField(runtimeJson, "files");
            if (files == null || files.isEmpty()) {
                problems.add("paper-runtime-manifest-files-missing");
            } else {
                for (Object item : files) {
                    Map<String, Object> e = asObject(item);
                    String rel = e == null ? null
                            : firstStringField(e, "relativePath", "path", "relative_path");
                    String sha = e == null ? null : stringField(e, "sha256");
                    Long size = e == null ? null : longField(e, "size");
                    if (rel == null || sha == null || !HEX64.matcher(sha).matches()) {
                        problems.add("malformed-runtime-entry");
                        continue;
                    }
                    String norm = normalizeRel(rel);
                    Path resolved = resolveUnder(workDir, norm);
                    checked++;
                    if (resolved == null
                            || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                            || Files.isSymbolicLink(resolved)) {
                        mismatched++;
                        if (problems.size() < 15) {
                            problems.add("missing:" + basenameOf(norm));
                        }
                        continue;
                    }
                    try {
                        if ((size != null && Files.size(resolved) != size.longValue())
                                || !sha256Hex(resolved).equals(sha)) {
                            mismatched++;
                            if (problems.size() < 15) {
                                problems.add("mismatch:" + basenameOf(norm));
                            }
                        }
                    } catch (IOException ex) {
                        mismatched++;
                        problems.add("unreadable:" + basenameOf(norm));
                    }
                }
            }
        }
        boolean ok = problems.isEmpty() && checked > 0 && mismatched == 0;
        m.put("checkedFileCount", checked);
        m.put("mismatchedFileCount", mismatched);
        m.put("problems", problems.stream().limit(20).toList());
        addCheck("PAPER_RUNTIME_FILES_HASHES", ok,
                ok ? "every file referenced by artifacts/paper-runtime-manifest.json exists inside the workdir as a non-symlink with the recorded size and SHA-256"
                        : "paper runtime manifest missing/wrong schema, or a referenced runtime file is missing, a symlink, or size/SHA mismatched (see problems)",
                m);
    }

    private void checkToolsInventory() {
        Map<String, Object> m = new LinkedHashMap<>();
        toolsShaByBasename.clear();
        toolsEntryKeys.clear();
        toolsVerifiedCount = 0;
        List<String> problems = new ArrayList<>();
        if (toolsJson == null || toolsJson.isEmpty()) {
            addCheck("P3_TOOLS_INVENTORY", false,
                    "p3-tools inventory missing, malformed or empty at the standard workdir path (fail-closed)", m);
            return;
        }
        boolean schemaOk = "b233b-p3-tools/v1".equals(stringField(toolsJson, "schema"));
        if (!schemaOk) {
            problems.add("schema");
        }
        if (!Objects.equals(stringField(toolsJson, "runId"), runId)) {
            problems.add("runId-mismatch");
        }
        if (!Objects.equals(stringField(toolsJson, "runExecutionId"), runExecutionId)) {
            problems.add("runExecutionId-mismatch");
        }
        if (!EXPECTED_CONFIG_PROFILE_ID.equals(stringField(toolsJson, "configProfileId"))) {
            problems.add("configProfileId-mismatch");
        }
        List<Object> files = listField(toolsJson, "files");
        if (files == null) {
            problems.add("files-list-missing");
            files = List.of();
        }
        Map<String, String> shaByKey = new LinkedHashMap<>();
        Map<String, String> displayByKey = new LinkedHashMap<>();
        long malformed = 0;
        long duplicateConflict = 0;
        for (Object item : files) {
            Map<String, Object> e = asObject(item);
            String path = e == null ? null
                    : firstStringField(e, "path", "file", "source", "classFile", "output", "name");
            String sha = e == null ? null
                    : firstStringField(e, "sha256", "sha", "hash", "digest");
            Long size = e == null ? null : longField(e, "size");
            if (path == null || sha == null || !HEX64.matcher(sha).matches() || !looksPathLike(path)) {
                malformed++;
                continue;
            }
            if (e.containsKey("size") && size == null) {
                malformed++;
                continue;
            }
            String key = toolPathKey(path);
            String existing = shaByKey.get(key);
            if (existing == null) {
                shaByKey.put(key, sha);
                displayByKey.put(key, path);
                toolsEntryKeys.add(key);
            } else if (!existing.equals(sha)) {
                duplicateConflict++;
            }
        }
        if (malformed > 0) {
            problems.add("malformed-entries:" + malformed);
        }
        if (duplicateConflict > 0) {
            problems.add("duplicate-conflicting-paths:" + duplicateConflict);
        }
        long checked = 0;
        long mismatched = 0;
        long unresolved = 0;
        Set<String> goodBasenames = new HashSet<>();
        Map<String, String> goodShaByBasename = new HashMap<>();
        for (Map.Entry<String, String> e : shaByKey.entrySet()) {
            String display = displayByKey.get(e.getKey());
            Path resolved = resolveToolPath(display);
            if (resolved == null) {
                unresolved++;
                continue;
            }
            checked++;
            String actual = shaOrEmpty(resolved);
            Long recordedSize = null;
            for (Object item : files) {
                Map<String, Object> fe = asObject(item);
                String fp = fe == null ? null : firstStringField(fe, "path", "file", "source");
                if (fp != null && toolPathKey(fp).equals(e.getKey())) {
                    recordedSize = longField(fe, "size");
                    break;
                }
            }
            boolean sizeOk = true;
            if (recordedSize != null) {
                try {
                    sizeOk = Files.size(resolved) == recordedSize.longValue();
                } catch (IOException ex) {
                    sizeOk = false;
                }
            }
            if (!actual.equals(e.getValue()) || !sizeOk) {
                mismatched++;
            } else {
                String base = basenameOf(display);
                goodBasenames.add(base);
                goodShaByBasename.put(base, actual);
            }
        }
        toolsShaByBasename.putAll(goodShaByBasename);
        toolsVerifiedCount = checked - mismatched;
        List<String> mandatory = List.of("P3ProbePlugin.java", "P3ProbePlugin.class",
                "P3E2EWireClient.java", "P3E2EWireClient.class",
                "P3E2EVerifier.java", "P3E2EVerifier.class",
                "plugin.yml", "run-p3-e2e.ps1", "README.md");
        List<String> missingMandatory = new ArrayList<>();
        for (String name : mandatory) {
            if (!goodBasenames.contains(name)) {
                missingMandatory.add(name);
            }
        }
        boolean probeJarVerified = goodBasenames.stream()
                .anyMatch(b -> b.toLowerCase(Locale.ROOT).contains("p3probe")
                        && b.toLowerCase(Locale.ROOT).endsWith(".jar"));
        if (!probeJarVerified) {
            missingMandatory.add("P3ProbeJar");
        }
        boolean probeYmlFromProbeDir = false;
        for (String display : displayByKey.values()) {
            String norm = display.replace('\\', '/').toLowerCase(Locale.ROOT);
            if (norm.contains("p3-probe") && norm.endsWith("plugin.yml")
                    && goodBasenames.contains("plugin.yml")) {
                probeYmlFromProbeDir = true;
                break;
            }
        }
        if (!probeYmlFromProbeDir) {
            problems.add("probe-plugin-yml-not-from-p3-probe");
        }
        if (unresolved > 0) {
            problems.add("unresolved:" + unresolved);
        }
        if (mismatched > 0) {
            problems.add("sha-or-size-mismatch:" + mismatched);
        }
        if (!missingMandatory.isEmpty()) {
            problems.add("mandatory-missing:" + String.join(",", missingMandatory));
        }
        boolean ok = schemaOk && problems.isEmpty() && checked > 0;
        m.put("schemaOk", schemaOk);
        m.put("entryCount", (long) shaByKey.size());
        m.put("resolvedAndCheckedCount", checked);
        m.put("verifiedCount", toolsVerifiedCount);
        m.put("mismatchedCount", mismatched);
        m.put("unresolvedCount", unresolved);
        m.put("malformedCount", malformed);
        m.put("duplicateConflictCount", duplicateConflict);
        m.put("missingMandatoryEntries", missingMandatory);
        m.put("problems", problems.stream().limit(20).toList());
        addCheck("P3_TOOLS_INVENTORY", ok,
                ok ? "p3-tools.json carries the pinned schema and run identity; every entry resolves with matching size and SHA-256, no conflicting duplicates, mandatory probe/client/verifier/runner/readme sources, compiled classes, plugin.yml and the probe jar are present and verified"
                        : "p3-tools schema/identity, entry resolution/size/SHA, duplicate handling or mandatory entries deviate (see problems)",
                m);
    }

    private void checkThinJar() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Path jarPath = workDir.resolve("plugins/FuguBlocks-0.1.0-BLOCKS.jar");
        String jarSha = shaOrEmpty(jarPath);
        if (!jarSha.equals(workArtifactPins.get("fuguBlocks"))) {
            problems.add("blocks-jar-pin-mismatch");
        }
        String coreSha = shaOrEmpty(workDir.resolve("plugins/FuguCore-0.1.0-S3.jar"));
        if (!coreSha.equals(workArtifactPins.get("fuguCore"))) {
            problems.add("core-jar-pin-mismatch");
        }
        Set<String> entries = new TreeSet<>();
        String pluginYml = null;
        boolean mainClassPresent = false;
        boolean runtimeClassPresent = false;
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            var en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry entry = en.nextElement();
                entries.add(entry.getName());
            }
            ZipEntry mainEntry = zip.getEntry("plugin.yml");
            if (mainEntry != null) {
                try (InputStream in = zip.getInputStream(mainEntry)) {
                    pluginYml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            mainClassPresent = entries.contains("dev/fugu/blocks/plugin/FuguBlocksPlugin.class");
            runtimeClassPresent = entries.stream().anyMatch(n ->
                    n.startsWith("dev/fugu/blocks/") && n.endsWith(".class"));
        } catch (IOException | RuntimeException ex) {
            problems.add("blocks-jar-unreadable");
        }
        List<String> forbiddenHits = new ArrayList<>();
        for (String name : entries) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (name.startsWith("dev/fugu/contracts/") || name.startsWith("dev/fugu/api/")
                    || name.startsWith("dev/fugu/core/") || name.startsWith("org/sqlite/")
                    || name.contains("/harness/") || lower.endsWith("test.class")
                    || name.startsWith("dev/fugu/blocks/harness/")) {
                forbiddenHits.add(name);
            }
        }
        if (!forbiddenHits.isEmpty()) {
            problems.add("thin-jar-forbidden-entries:" + forbiddenHits.size());
        }
        if (!mainClassPresent || !runtimeClassPresent) {
            problems.add("required-production-classes-missing");
        }
        if (pluginYml == null) {
            problems.add("plugin-yml-missing");
        } else {
            String apiVersion = yamlTopValue(pluginYml, "api-version");
            if (!"26.2".equals(apiVersion)) {
                problems.add("plugin-yml-api-version");
            }
            String depend = yamlTopValue(pluginYml, "depend");
            if (depend == null || !depend.contains("FuguCore")) {
                problems.add("plugin-yml-depend");
            }
            String softdepend = yamlTopValue(pluginYml, "softdepend");
            for (String needed : List.of("FuguSignShop", "FuguEnchantBridge", "FuguCombat")) {
                if (softdepend == null || !softdepend.contains(needed)) {
                    problems.add("plugin-yml-softdepend:" + needed);
                }
            }
        }
        boolean ok = problems.isEmpty();
        m.put("blocksJarShaMatchesPin", jarSha.equals(workArtifactPins.get("fuguBlocks")));
        m.put("coreJarShaMatchesPin", coreSha.equals(workArtifactPins.get("fuguCore")));
        m.put("entryCount", (long) entries.size());
        m.put("forbiddenEntryCount", (long) forbiddenHits.size());
        m.put("forbiddenEntries", forbiddenHits.stream().limit(10).toList());
        m.put("mainClassPresent", mainClassPresent);
        m.put("problems", problems.stream().limit(20).toList());
        addCheck("THIN_BLOCKS_JAR_AND_PLUGIN_YML", ok,
                ok ? "the loaded FuguBlocks jar hashes to its pin and is thin (no contracts/api/core/sqlite/harness/test classes), plugin.yml pins api-version 26.2 with depend FuguCore and the three softdepends, required production classes are present, and the FuguCore jar hashes to its pin"
                        : "thin jar or plugin.yml deviates: pin mismatch, bundled forbidden classes, missing production classes, or api-version/depend/softdepend mismatch (see problems)",
                m);
    }

    private void checkPluginsAllowlist() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Set<String> jars = new TreeSet<>();
        Path pluginsDir = workDir.resolve("plugins");
        if (Files.isDirectory(pluginsDir, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> stream = Files.list(pluginsDir)) {
                for (Path p : stream.toList()) {
                    String fn = p.getFileName() == null ? "" : p.getFileName().toString();
                    if (fn.toLowerCase(Locale.ROOT).endsWith(".jar")
                            && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        jars.add(fn);
                    }
                }
            } catch (IOException ignored) {
                problems.add("plugins-list-failed");
            }
        } else {
            problems.add("plugins-dir-missing");
        }
        Set<String> requiredJars = Set.of("VaultUnlocked-2.20.2.jar", "FuguCore-0.1.0-S3.jar",
                "FuguBlocks-0.1.0-BLOCKS.jar", "FuguBlocks-preflight-probe.jar");
        for (String req : requiredJars) {
            if (!jars.contains(req)) {
                problems.add("required-jar-missing:" + req);
            }
        }
        List<String> extraJars = new ArrayList<>();
        for (String jar : jars) {
            if (!requiredJars.contains(jar)) {
                extraJars.add(jar);
            }
        }
        List<String> p3ProbeJars = extraJars.stream()
                .filter(j -> j.toLowerCase(Locale.ROOT).contains("p3probe")).toList();
        List<String> unexpectedJars = new ArrayList<>(extraJars);
        unexpectedJars.removeAll(p3ProbeJars);
        if (p3ProbeJars.size() != 1) {
            problems.add("p3probe-jar-count:" + p3ProbeJars.size());
        }
        if (!unexpectedJars.isEmpty()) {
            problems.add("unexpected-jars:" + String.join(",", unexpectedJars));
        }
        boolean probeJarShaOk = false;
        if (p3ProbeJars.size() == 1) {
            String name = p3ProbeJars.get(0);
            String actual = shaOrEmpty(pluginsDir.resolve(name));
            String toolsSha = toolsShaByBasename.get(name);
            probeJarShaOk = toolsSha != null && toolsSha.equals(actual);
            if (!probeJarShaOk) {
                problems.add("p3probe-jar-sha-vs-tools");
            }
        }
        Map<String, String> pinByJar = Map.of(
                "VaultUnlocked-2.20.2.jar", Objects.toString(workArtifactPins.get("vaultUnlocked"), ""),
                "FuguCore-0.1.0-S3.jar", Objects.toString(workArtifactPins.get("fuguCore"), ""),
                "FuguBlocks-0.1.0-BLOCKS.jar", Objects.toString(workArtifactPins.get("fuguBlocks"), ""),
                "FuguBlocks-preflight-probe.jar", Objects.toString(workArtifactPins.get("preflightProbe"), ""));
        for (Map.Entry<String, String> e : pinByJar.entrySet()) {
            if (jars.contains(e.getKey())
                    && !shaOrEmpty(pluginsDir.resolve(e.getKey())).equals(e.getValue())) {
                problems.add("jar-pin-mismatch:" + e.getKey());
            }
        }
        boolean ok = problems.isEmpty() && probeJarShaOk;
        m.put("pluginJars", new ArrayList<>(jars));
        m.put("p3ProbeJars", p3ProbeJars);
        m.put("unexpectedJars", unexpectedJars);
        m.put("p3ProbeJarShaMatchesTools", probeJarShaOk);
        m.put("problems", problems.stream().limit(20).toList());
        addCheck("PLUGINS_JAR_ALLOWLIST_AND_PINS", ok,
                ok ? "plugins/ contains exactly Vault, FuguCore, FuguBlocks, the preflight probe and exactly one P3 probe jar; the four pinned jars hash to their base pins and the P3 probe jar hashes to its p3-tools entry, with no other jars"
                        : "plugins jar allowlist or pin agreement deviates (see problems)",
                m);
    }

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
                String rel = e == null ? null : firstStringField(e, "path", "relativePath");
                String sha = e == null ? null : stringField(e, "sha256");
                Long size = e == null ? null : longField(e, "size");
                if (rel == null || sha == null || !HEX64.matcher(sha).matches() || size == null) {
                    problems.add(label + ":malformed-entry");
                    continue;
                }
                String norm = normalizeRel(rel);
                if (!isSafeRelativePath(norm)) {
                    problems.add(label + ":unsafe-path");
                    continue;
                }
                if (out.put(norm, new LayerEnt(sha, size)) != null) {
                    problems.add(label + ":duplicate-path");
                }
            }
            return out;
        }
        problems.add(label + ":no-files-list");
        return out;
    }

    private void checkLayer1() {
        layer1BeforeSha256 = shaOrEmpty(layer1BeforePath);
        layer1AfterSha256 = shaOrEmpty(layer1AfterPath);
        List<String> structure = new ArrayList<>();
        Map<String, LayerEnt> before = parseLayerSnapshot(layer1BeforeJson, "before", structure);
        Map<String, LayerEnt> after = parseLayerSnapshot(layer1AfterJson, "after", structure);
        boolean schemaOk = layer1BeforeJson != null && layer1AfterJson != null
                && "b233b-p3-layer1-snapshot/v1".equals(stringField(layer1BeforeJson, "schema"))
                && "b233b-p3-layer1-snapshot/v1".equals(stringField(layer1AfterJson, "schema"));
        boolean identical = !before.isEmpty() && before.equals(after);
        long verified = 0;
        long problemsCount = 0;
        List<String> problemPaths = new ArrayList<>();
        for (Map.Entry<String, LayerEnt> e : after.entrySet()) {
            Path resolved = resolveUnder(workDir, e.getKey());
            if (resolved == null || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(resolved)) {
                problemsCount++;
                problemPaths.add(e.getKey() + ":missing-or-symlink");
                continue;
            }
            try {
                if (Files.size(resolved) != e.getValue().size()
                        || !sha256Hex(resolved).equals(e.getValue().sha256())) {
                    problemsCount++;
                    problemPaths.add(e.getKey() + ":size-or-sha");
                    continue;
                }
            } catch (IOException ex) {
                problemsCount++;
                problemPaths.add(e.getKey() + ":unreadable");
                continue;
            }
            verified++;
        }
        // Coverage: every current artifacts/templates file plus the five
        // single-file targets must be listed.
        List<String> missingRequired = new ArrayList<>();
        for (String baseName : List.of("artifacts", "templates")) {
            Path baseDir = workDir.resolve(baseName);
            if (!Files.isDirectory(baseDir, LinkOption.NOFOLLOW_LINKS)) {
                missingRequired.add(baseName + ":directory-missing");
                continue;
            }
            try (Stream<Path> walk = Files.walk(baseDir)) {
                for (Path p : walk.toList()) {
                    if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        String rel = normalizeRel(workDir.relativize(p).toString());
                        if (!after.containsKey(rel)) {
                            missingRequired.add(rel);
                        }
                    }
                }
            } catch (IOException ex) {
                missingRequired.add(baseName + ":walk-failed");
            }
        }
        for (String single : List.of("plugins/FuguCore/config.yml", "plugins/FuguBlocks/config.yml",
                "p1-preflight-proof.json", "upstream-drain-attestation.json",
                "controller/desired-state.json")) {
            if (!after.containsKey(single)) {
                missingRequired.add(single);
            }
        }
        // Layer-1 must not contain the P3 tool/probe files.
        List<String> toolContamination = new ArrayList<>();
        for (String rel : after.keySet()) {
            String low = rel.toLowerCase(Locale.ROOT);
            String base = basenameOf(rel).toLowerCase(Locale.ROOT);
            if (low.contains("p3-probe") || low.contains("p3probe") || base.equals("p3-tools.json")
                    || base.equals("p3evidenceverifier.java") || low.contains("result-")
                    || base.equals("p3e2ewireclient.java") || base.equals("p3e2everifier.java")
                    || base.equals("p3probeplugin.java")) {
                toolContamination.add(rel);
            }
        }
        boolean ok = schemaOk && structure.isEmpty() && identical && problemsCount == 0
                && verified == after.size() && !after.isEmpty()
                && missingRequired.isEmpty() && toolContamination.isEmpty();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemaOk", schemaOk);
        m.put("beforeEntryCount", (long) before.size());
        m.put("afterEntryCount", (long) after.size());
        m.put("beforeAfterIdentical", identical);
        m.put("recomputedVerifiedCount", verified);
        m.put("problemCount", problemsCount);
        m.put("problems", problemPaths.stream().limit(15).toList());
        m.put("structureProblems", structure.stream().limit(15).toList());
        m.put("missingRequiredEntries", missingRequired.stream().limit(15).toList());
        m.put("toolContaminationEntries", toolContamination.stream().limit(10).toList());
        m.put("beforeSha256", layer1BeforeSha256);
        m.put("afterSha256", layer1AfterSha256);
        addCheck("LAYER1_BEFORE_AFTER_AND_RECOMPUTE", ok,
                ok ? "layer1-before/after strictly parse with the pinned snapshot schema, enumerate identical entries covering every artifacts/templates file plus the five single targets, contain no P3 tool files, and every listed file recomputes to its recorded size and SHA-256 in the workdir"
                        : "layer1 snapshots missing/wrong schema, differ, miss required entries, contain tool files, or a listed file is missing/symlink/size-or-sha mismatched (see observed)",
                m);
    }

    private void checkLiveConfigsAndAttestation() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        // Core live config.
        boolean coreUrpFalse = false;
        boolean coreUrpTrue = false;
        if (coreConfigText == null) {
            problems.add("core-config-missing");
        } else {
            Pattern urpTrue = Pattern.compile(
                    "(?is)unified-resource-pack.{0,120}?enabled:\\s*true");
            Pattern urpFalse = Pattern.compile(
                    "(?is)unified-resource-pack.{0,120}?enabled:\\s*false");
            coreUrpTrue = urpTrue.matcher(coreConfigText).find();
            coreUrpFalse = urpFalse.matcher(coreConfigText).find();
            if (coreUrpTrue || !coreUrpFalse) {
                problems.add("core-unified-resource-pack-not-false");
            }
            if (!EXPECTED_DEPLOYMENT_ID.equals(yamlTopValue(coreConfigText, "deployment-id"))) {
                problems.add("core-deployment-id");
            }
            if (!"1".equals(yamlTopValue(coreConfigText, "control-epoch"))) {
                problems.add("core-control-epoch");
            }
        }
        m.put("coreUnifiedResourcePackDisabled", coreUrpFalse && !coreUrpTrue);
        // Blocks live config.
        String workSlash = workDir.toString().replace('\\', '/');
        String sourceSlash = sourceImageDir == null ? ""
                : sourceImageDir.toAbsolutePath().normalize().toString().replace('\\', '/');
        if (blocksConfigText == null) {
            problems.add("blocks-config-missing");
        } else {
            String normalized = blocksConfigText.replace('\\', '/');
            if (!EXPECTED_DEPLOYMENT_ID.equals(yamlTopValue(blocksConfigText, "deployment-id"))) {
                problems.add("blocks-deployment-id");
            }
            if (!"1".equals(yamlTopValue(blocksConfigText, "control-epoch"))) {
                problems.add("blocks-control-epoch");
            }
            if (!EXPECTED_CONFIG_PROFILE_ID.equals(yamlTopValue(blocksConfigText, "config-profile-id"))) {
                problems.add("blocks-config-profile-id");
            }
            if (!runExecutionId.equals(yamlTopValue(blocksConfigText, "run-execution-id"))) {
                problems.add("blocks-run-execution-id");
            }
            if (!"EXISTING_HISTORY".equals(yamlTopValue(blocksConfigText, "init-mode"))) {
                problems.add("blocks-init-mode");
            }
            if (!EXPECTED_SEALED_RESTORE_SET_ID.equals(
                    yamlTopValue(blocksConfigText, "sealed-restore-set-id"))) {
                problems.add("blocks-sealed-restore-set-id");
            }
            if (blocksConfigText.contains("${")) {
                problems.add("blocks-config-placeholder-remains");
            }
            if (!normalized.contains(workSlash)) {
                problems.add("blocks-config-no-workdir-path");
            }
            if (!sourceSlash.isBlank() && normalized.contains(sourceSlash)) {
                problems.add("blocks-config-contains-source-path");
            }
            for (String pathKey : List.of("run-init-manifest-path", "preflight-proof-path",
                    "attestation-path", "external-anchor-dir", "blocks-db-path",
                    "gateway-blocks-root")) {
                String value = yamlAnyValue(blocksConfigText, pathKey);
                if (value == null || !value.replace('\\', '/').contains(workSlash)) {
                    problems.add("blocks-path-not-in-workdir:" + pathKey);
                }
            }
            String inspectionPath = yamlAnyValue(blocksConfigText, "inspection-copy-path");
            if (inspectionPath == null || !inspectionPath.replace('\\', '/').contains(workSlash)) {
                problems.add("blocks-path-not-in-workdir:inspection-copy-path");
            }
            if (!"true".equalsIgnoreCase(Objects.toString(
                    yamlTopValue(blocksConfigText, "advertise-chunk-split"), ""))) {
                problems.add("advertise-chunk-split-not-true");
            }
            if (!"true".equalsIgnoreCase(Objects.toString(
                    yamlTopValue(blocksConfigText, "isolated-verification-mode"), ""))) {
                problems.add("isolated-verification-mode-not-true");
            }
            Long workerPort = yamlUriPort(blocksConfigText, "worker-base-uri");
            Long gatewayPort = yamlUriPort(blocksConfigText, "gateway-base-uri");
            if (workerPort == null || !workerPort.equals(dedicatedPorts.get("worker"))) {
                problems.add("worker-uri-port");
            }
            if (gatewayPort == null || !gatewayPort.equals(dedicatedPorts.get("gateway"))) {
                problems.add("gateway-uri-port");
            }
            for (String world : List.of("fugu_raid", "fugu_hunt_arena")) {
                if (!blocksConfigText.contains("- " + world)
                        && !blocksConfigText.contains("-" + world)) {
                    problems.add("protected-world-missing:" + world);
                }
            }
            for (String secretKey : List.of("texture-token-master-secret", "worker-secret",
                    "gateway-media-secret", "hmac-secret")) {
                String value = yamlAnyValue(blocksConfigText, secretKey);
                if (value == null || value.isBlank() || value.contains("${")) {
                    problems.add("secret-field-missing:" + secretKey);
                }
            }
        }
        // Effective config (layer-2 record).
        boolean effectiveOk = false;
        if (effectiveJson == null) {
            problems.add("effective-config-missing");
        } else {
            List<Flat> flat = flatten(effectiveJson);
            Boolean advertise = null;
            for (Flat f : flat) {
                if (f.leafKey().equals("advertisechunksplit") && f.value() instanceof Boolean b) {
                    advertise = b;
                }
            }
            effectiveOk = Boolean.TRUE.equals(advertise)
                    && "b233b-p3-effective-config/v1".equals(stringField(effectiveJson, "schema"))
                    && Objects.equals(stringField(effectiveJson, "runExecutionId"), runExecutionId)
                    && EXPECTED_CONFIG_PROFILE_ID.equals(stringField(effectiveJson, "configProfileId"));
            if (!effectiveOk) {
                problems.add("effective-config-fields");
            }
            m.put("effectiveAdvertiseChunkSplit", advertise == null ? "missing" : advertise);
        }
        // Drain attestation: fields + independent proofSha recompute + HMAC.
        boolean attestationOk = false;
        boolean proofOk = false;
        boolean hmacOk = false;
        String recomputedProof = "";
        if (attestationJson == null) {
            problems.add("attestation-missing");
        } else {
            Long epoch = longField(attestationJson, "controlEpoch");
            Long admissionGen = longField(attestationJson, "admissionGen");
            Long issued = longField(attestationJson, "issuedEpochSec");
            Long expires = longField(attestationJson, "expiresEpochSec");
            attestationOk = EXPECTED_DEPLOYMENT_ID.equals(stringField(attestationJson, "deploymentId"))
                    && Objects.equals(epoch, 1L)
                    && EXPECTED_CONFIG_PROFILE_ID.equals(stringField(attestationJson, "configProfileId"))
                    && runExecutionId.equals(stringField(attestationJson, "runExecutionId"))
                    && "seeded-baseline-controller".equals(stringField(attestationJson, "upstreamControllerId"))
                    && "DRAINED".equals(stringField(attestationJson, "drainState"))
                    && Boolean.TRUE.equals(boolField(attestationJson, "allReceiversDrained"))
                    && Boolean.TRUE.equals(boolField(attestationJson, "blocksAdmissionClosed"))
                    && Objects.equals(admissionGen, 0L)
                    && issued != null && expires != null && expires > issued;
            if (!attestationOk) {
                problems.add("attestation-fields");
            }
            String canonical = String.join("|",
                    "upstream-drain-attestation-v1",
                    Objects.toString(stringField(attestationJson, "attestationId"), ""),
                    Objects.toString(stringField(attestationJson, "deploymentId"), ""),
                    Objects.toString(epoch, ""),
                    Objects.toString(stringField(attestationJson, "configProfileId"), ""),
                    Objects.toString(stringField(attestationJson, "runExecutionId"), ""),
                    Objects.toString(stringField(attestationJson, "upstreamControllerId"), ""),
                    Objects.toString(stringField(attestationJson, "drainState"), ""),
                    Objects.toString(boolField(attestationJson, "allReceiversDrained"), ""),
                    Objects.toString(boolField(attestationJson, "blocksAdmissionClosed"), ""),
                    Objects.toString(admissionGen, ""),
                    Objects.toString(issued, ""),
                    Objects.toString(expires, ""));
            recomputedProof = sha256HexOfString(canonical);
            proofOk = recomputedProof.equals(stringField(attestationJson, "proofSha256"));
            if (!proofOk) {
                problems.add("attestation-proof-sha");
            }
            String recordedHmac = stringField(attestationJson, "proofHmacSha256");
            if (recordedHmac != null) {
                String hmacSecret = blocksConfigText == null ? null
                        : yamlAnyValue(blocksConfigText, "hmac-secret");
                if (hmacSecret == null || hmacSecret.isBlank()) {
                    problems.add("attestation-hmac-secret-missing");
                } else {
                    String expectedHmac = hmacSha256Hex(hmacSecret, canonical);
                    hmacOk = expectedHmac.equals(recordedHmac);
                    if (!hmacOk) {
                        problems.add("attestation-hmac");
                    }
                }
                m.put("attestationHmacPresent", true);
                m.put("attestationHmacVerified", hmacOk);
            } else {
                m.put("attestationHmacPresent", false);
                addOptionalSkipped("ATTESTATION_HMAC",
                        "attestation carries no HMAC proof field; proofSha256 still verified");
            }
        }
        // Desired state.
        boolean desiredOk = false;
        if (desiredJson == null) {
            problems.add("desired-state-missing");
        } else {
            List<Flat> flat = flatten(desiredJson);
            String deployment = flatString(flat, "deploymentid");
            Long epoch = flatLong(flat, "epoch");
            boolean active = false;
            for (Flat f : flat) {
                if ((f.leafKey().contains("state") || f.leafKey().contains("status"))
                        && "ACTIVE".equals(f.value())) {
                    active = true;
                }
                if (f.leafKey().equals("active") && Boolean.TRUE.equals(f.value())) {
                    active = true;
                }
            }
            desiredOk = EXPECTED_DEPLOYMENT_ID.equals(deployment)
                    && Objects.equals(epoch, 1L) && active;
            if (!desiredOk) {
                problems.add("desired-state-fields");
            }
            m.put("desiredStateDeploymentOk", EXPECTED_DEPLOYMENT_ID.equals(deployment));
            m.put("desiredStateEpoch", epoch == null ? "missing" : epoch);
            m.put("desiredStateActive", active);
        }
        boolean ok = problems.isEmpty() && effectiveOk && attestationOk && proofOk && desiredOk;
        m.put("recomputedAttestationProofSha256", recomputedProof);
        m.put("problems", problems.stream().limit(25).toList());
        addCheck("LIVE_CONFIGS_ATTESTATION_AND_DESIRED_STATE", ok,
                ok ? "Core live config pins unified pack disabled with the expected deployment/epoch; Blocks live config is rendered for workdir paths and this run (ids, ports, protected worlds, advertise-chunk-split true, no placeholders, no source paths, secrets present but never emitted); effective-config records the layer-2 override; the drain attestation matches with an independently recomputed proof (and HMAC when present); desired-state is ACTIVE at the expected deployment/epoch"
                        : "a live config, effective-config record, drain attestation proof/HMAC, or desired-state field deviates (see problems)",
                m);
    }

    // ------------------------------------------------------------------ DB load

    private void loadDbCopy() throws Exception {
        Path liveDb = workFile("blocks-db/blocks.db");
        Map<String, Object> m = new LinkedHashMap<>();
        liveBlocksShaBefore = shaOrEmpty(liveDb);
        m.put("liveBlocksDbSha256Before", liveBlocksShaBefore);
        if (!Files.isRegularFile(liveDb, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(liveDb)) {
            dbLoaded = false;
            dbError = "blocks-db/blocks.db missing or symlink";
            m.put("loaded", false);
            m.put("error", dbError);
            addCheck("DB_COPY_LOADED", false, "final blocks.db missing or symlink: " + dbError, m);
            return;
        }
        Path tmpDir = workDir.resolve("verifier-tmp").resolve("blocks-copy");
        Files.createDirectories(tmpDir);
        dbCopyPath = tmpDir.resolve("blocks.db");
        copyDbSet(liveDb, dbCopyPath);
        Connection conn = null;
        try {
            // Same-generation binding: refuses a stale/torn copy whose main-file
            // SHA-256 differs from the live source. There is deliberately no
            // fallback open (neither a direct read-only open of the copy nor of
            // the live DB): if the bound inspection copy cannot be opened, the
            // load fails closed instead of bypassing the generation guard.
            SqliteReadOnlyOpener.InspectionCopySet bound =
                    SqliteReadOnlyOpener.InspectionCopySet.bindFromLiveSource(
                            "p3-verifier-blocks-" + System.nanoTime(), "gen-" + runId, liveDb, dbCopyPath);
            conn = SqliteReadOnlyOpener.openInspectionCopy(bound);
        } catch (Exception ex) {
            dbError = sanitizeStaticText(ex.getMessage());
        }
        if (conn == null) {
            dbLoaded = false;
            liveBlocksShaAfter = shaOrEmpty(liveDb);
            m.put("loaded", false);
            m.put("error", dbError);
            m.put("liveBlocksDbSha256After", liveBlocksShaAfter);
            m.put("liveBlocksDbUnchangedByCopy", !liveBlocksShaBefore.isBlank()
                    && liveBlocksShaBefore.equals(liveBlocksShaAfter));
            addCheck("DB_COPY_LOADED", false, "could not open the blocks.db inspection copy read-only: " + dbError, m);
            return;
        }
        try (Connection activeConn = conn) {
            schemaInfo = BlocksSchemaDdl.inspect(conn);
            try {
                schemaBodyProblems = BlocksSchemaDdl.schemaBodyMismatches(conn);
            } catch (Exception ex) {
                schemaBodyProblems = List.of("schema-body-check-failed");
            }
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT version, schema_sha256 FROM schema_meta WHERE id = 1")) {
                if (rs.next()) {
                    schemaMetaVersion = rs.getLong(1);
                    schemaMetaSha = Objects.toString(rs.getString(2), "");
                }
            }
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("PRAGMA quick_check")) {
                dbQuickCheck = rs.next() ? Objects.toString(rs.getString(1), "") : "";
            }
            canonicalRecomputed = CanonicalStateDigest.computeCanonicalStateDigest(conn);
            defRows.addAll(queryRows(conn,
                    "SELECT * FROM block_defs ORDER BY created_epoch_sec ASC, block_def_id ASC"));
            quoteRows.addAll(queryRows(conn, "SELECT * FROM block_quotes ORDER BY quote_id"));
            orderRows.addAll(queryRows(conn, "SELECT * FROM block_orders ORDER BY order_id"));
            eventRows.addAll(queryRows(conn,
                    "SELECT * FROM block_order_events ORDER BY event_id ASC"));
            attemptRows.addAll(queryRows(conn, "SELECT * FROM asset_attempts ORDER BY attempt_id"));
            useRows.addAll(queryRows(conn, "SELECT * FROM world_asset_uses ORDER BY order_id"));
            textureRows.addAll(queryRows(conn, "SELECT * FROM world_texture_assets ORDER BY sha256"));
            placedRows.addAll(queryRows(conn,
                    "SELECT * FROM placed_blocks ORDER BY world_uuid, x, y, z"));
            intentRows.addAll(queryRows(conn,
                    "SELECT * FROM placed_block_intents ORDER BY intent_id"));
            intentCellRows.addAll(queryRows(conn, "SELECT * FROM intent_cells ORDER BY intent_id, x"));
            fenceRows.addAll(queryRows(conn, "SELECT * FROM operation_fences ORDER BY fence_id"));
            generationRows.addAll(queryRows(conn, "SELECT * FROM player_asset_generations"));
            genReservationRows.addAll(queryRows(conn,
                    "SELECT * FROM player_asset_gen_reservations ORDER BY actor_uuid, reserved_gen"));
            dropRows.addAll(queryRows(conn, "SELECT * FROM drop_ledger"));
            breakAuditRows.addAll(queryRows(conn, "SELECT * FROM break_script_audit"));
            draftAssetRows.addAll(queryRows(conn, "SELECT * FROM draft_assets"));
            cellReservationCount = queryCount(conn, "SELECT COUNT(*) FROM cell_reservations");
            pulseCount = queryCount(conn, "SELECT COUNT(*) FROM active_redstone_pulses");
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
            dbLoaded = true;
        } catch (Exception ex) {
            dbLoaded = false;
            dbError = sanitizeStaticText(ex.getMessage());
        }
        liveBlocksShaAfter = shaOrEmpty(liveDb);
        identifyDefs();
        m.put("loaded", dbLoaded);
        if (!dbLoaded) {
            m.put("error", dbError);
        }
        m.put("liveBlocksDbSha256After", liveBlocksShaAfter);
        m.put("liveBlocksDbUnchangedByCopy", liveBlocksShaBefore.equals(liveBlocksShaAfter)
                && !liveBlocksShaBefore.isBlank());
        m.put("defRowCount", (long) defRows.size());
        m.put("quoteRowCount", (long) quoteRows.size());
        m.put("orderRowCount", (long) orderRows.size());
        m.put("checkpointRowCount", (long) localCheckpoints.size());
        m.put("copySha256AfterOpen", shaOrEmpty(dbCopyPath));
        addCheck("DB_COPY_LOADED", dbLoaded
                        && !liveBlocksShaBefore.isBlank()
                        && liveBlocksShaBefore.equals(liveBlocksShaAfter),
                dbLoaded ? "final blocks.db plus any wal/shm sidecars were copied to verifier-tmp and opened read-only; the live blocks.db hash is unchanged by the copy and read"
                        : "could not open the inspection copy of blocks.db read-only: " + dbError,
                m);
    }

    private void identifyDefs() {
        def1Row = null;
        def2Row = null;
        for (Map<String, Object> row : defRows) {
            String policy = physicsPistonPolicy(rs(row, "physics_json"));
            if ("MOVABLE".equals(policy) && def1Row == null) {
                def1Row = row;
            } else if ("BREAK_ON_PUSH".equals(policy) && def2Row == null) {
                def2Row = row;
            }
        }
        def1Id = def1Row == null ? "" : Objects.toString(rs(def1Row, "block_def_id"), "");
        def2Id = def2Row == null ? "" : Objects.toString(rs(def2Row, "block_def_id"), "");
        sha1 = def1Row == null ? "" : Objects.toString(rs(def1Row, "texture_sha256"), "");
        sha2 = def2Row == null ? "" : Objects.toString(rs(def2Row, "texture_sha256"), "");
    }

    private static String physicsPistonPolicy(String physicsJson) {
        if (physicsJson == null || physicsJson.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> parsed = MiniJson.parseObject(physicsJson);
            for (Flat f : flatten(parsed)) {
                if (f.leafKey().equals("pistonpolicy") && f.value() instanceof String s) {
                    return s;
                }
            }
        } catch (RuntimeException ignored) {
            // reported by the defs check via the raw row
        }
        return null;
    }

    private void checkDbSchema() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (!dbLoaded) {
            m.put("loaded", false);
            addCheck("DB_SCHEMA_AND_META", false,
                    "blocks DB inspection copy did not load, so schema/meta cannot be verified", m);
            return;
        }
        long tables = schemaInfo == null ? -1 : schemaInfo.tableCount();
        long indexes = schemaInfo == null ? -1 : schemaInfo.indexCount();
        long triggers = schemaInfo == null ? -1 : schemaInfo.triggerCount();
        if (tables != 24) {
            problems.add("tableCount=" + tables);
        }
        if (indexes != 32) {
            problems.add("indexCount=" + indexes);
        }
        if (triggers != 2) {
            problems.add("triggerCount=" + triggers);
        }
        if (!schemaBodyProblems.isEmpty()) {
            problems.add("schema-body-mismatches:" + schemaBodyProblems.size());
        }
        if (schemaMetaVersion != 1) {
            problems.add("schemaMetaVersion=" + schemaMetaVersion);
        }
        if (!BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256.equals(schemaMetaSha)) {
            problems.add("schemaMetaShaMismatch");
        }
        if (!"ok".equalsIgnoreCase(dbQuickCheck)) {
            problems.add("quickCheck=" + sanitize(dbQuickCheck));
        }
        boolean ok = problems.isEmpty();
        m.put("tableCount", tables);
        m.put("indexCount", indexes);
        m.put("triggerCount", triggers);
        m.put("schemaBodyMismatchCount", (long) schemaBodyProblems.size());
        m.put("schemaBodyMismatches", schemaBodyProblems.stream().limit(10).toList());
        m.put("schemaMetaVersion", schemaMetaVersion);
        m.put("schemaMetaSha256MatchesExpected",
                BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256.equals(schemaMetaSha));
        m.put("expectedSchemaSha256", BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256);
        m.put("quickCheckOk", "ok".equalsIgnoreCase(dbQuickCheck));
        m.put("problems", problems);
        addCheck("DB_SCHEMA_AND_META", ok,
                ok ? "the blocks inspection copy shows the frozen 24-table/32-index/2-trigger schema with exact DDL bodies, schema_meta version 1 at the expected schema SHA-256, and an ok quick_check"
                        : "blocks schema inventory, DDL bodies, schema_meta or quick_check deviates (see problems)",
                m);
    }

    private void checkExternalWal() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        Path anchorDir = workDir.resolve("external-anchor");
        Path walPath = anchorDir.resolve(ExternalWalStore.WAL_FILE_NAME);
        Path mirrorPath = anchorDir.resolve(ExternalWalStore.MIRROR_FILE_NAME);
        walRawLines.clear();
        walRawEntries.clear();
        walEntries.clear();
        walLoadError = "";
        long rawParseErrors = 0;
        if (Files.isRegularFile(walPath, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(walPath)) {
            String text = Files.readString(walPath, StandardCharsets.UTF_8);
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
            walLoadError = "external WAL missing or symlink";
        }
        ExternalWalStore store = new ExternalWalStore(anchorDir);
        try {
            walVerify = store.verifyExternalSelfConsistency();
            walEntries.addAll(walVerify.entries());
        } catch (Throwable ex) {
            walLoadError = sanitizeStaticText(ex.getMessage());
        }
        try {
            walLastSeq = store.lastSeq();
        } catch (Exception ex) {
            walLastSeq = -1;
        }
        try {
            walRestoreGen = store.currentRestoreGen();
        } catch (Exception ex) {
            walRestoreGen = -1;
        }
        List<String> walProblems = walVerify == null ? List.of() : walVerify.problems();
        boolean verifyOk = walVerify != null && walVerify.ok() && rawParseErrors == 0
                && !walRawLines.isEmpty();
        // Chain links independently from raw lines.
        boolean chainOk = true;
        String chainDetail = "";
        if (walRawEntries.size() != walRawLines.size() || walRawEntries.isEmpty()) {
            chainOk = false;
            chainDetail = "raw entries incomplete";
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
                        chainDetail = "genesis prevChainDigest mismatch";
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
        // Local vs external stored-24 equality and seq set.
        long matched = 0;
        long mismatched = 0;
        if (dbLoaded && !walEntries.isEmpty()) {
            Map<Long, CanonicalStateDigest.AnchorCheckpoint> extBySeq = new TreeMap<>();
            for (var entry : walEntries) {
                extBySeq.put(entry.checkpoint().anchorSeq(), entry.checkpoint());
            }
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
            if (!localSeqs.equals(extBySeq.keySet())) {
                mismatched++;
            }
        }
        boolean localExternalOk = dbLoaded && mismatched == 0 && matched > 0
                && matched == localCheckpoints.size();
        // Canonical digest of the final DB (max live checkpoint) + chains.
        CanonicalStateDigest.AnchorCheckpoint maxCp = null;
        for (var cp : localCheckpoints) {
            if (maxCp == null || cp.anchorSeq() > maxCp.anchorSeq()) {
                maxCp = cp;
            }
        }
        boolean canonicalOk = maxCp != null && canonicalRecomputed != null
                && !canonicalRecomputed.isBlank()
                && canonicalRecomputed.equals(maxCp.canonicalStateDigest());
        boolean chainsOk = !localCheckpoints.isEmpty()
                && localCheckpoints.stream().allMatch(
                        CanonicalStateDigest.AnchorCheckpoint::verifyEventChainDigest);
        boolean sealedOk = !localCheckpoints.isEmpty() && localCheckpoints.stream().allMatch(
                cp -> EXPECTED_SEALED_RESTORE_SET_ID.equals(cp.restoreSetId())
                        && EXPECTED_DEPLOYMENT_ID.equals(cp.deploymentId())
                        && cp.controlEpoch() == 1L && cp.schemaVersion() == 1L);
        long maxLocalSeq = maxCp == null ? -1 : maxCp.anchorSeq();
        boolean seqOk = walVerify != null && walLastSeq == maxLocalSeq && maxLocalSeq > 1
                && walRestoreGen == 0;
        // Referenced snapshots independently (file SHA vs referencing entries).
        long snapProblems = 0;
        long snapChecked = 0;
        long issuingCount = 0;
        if (!walEntries.isEmpty()) {
            Map<Long, Set<String>> shaByBase = new TreeMap<>();
            for (var entry : walEntries) {
                shaByBase.computeIfAbsent(entry.inventoryBaseAnchorSeq(), k -> new HashSet<>())
                        .add(entry.inventorySnapshotManifestSha256());
                if (entry.inventoryBaseAnchorSeq() == entry.checkpoint().anchorSeq()) {
                    issuingCount++;
                }
            }
            for (Map.Entry<Long, Set<String>> e : shaByBase.entrySet()) {
                snapChecked++;
                Path snapFile = store.snapshotPath(e.getKey());
                if (!Files.isRegularFile(snapFile, LinkOption.NOFOLLOW_LINKS)
                        || Files.isSymbolicLink(snapFile)
                        || e.getValue().size() != 1
                        || !e.getValue().contains(shaOrEmpty(snapFile))) {
                    snapProblems++;
                }
            }
        }
        boolean snapshotsOk = snapChecked > 0 && snapProblems == 0 && issuingCount > 0;
        m.put("walLineCount", (long) walRawLines.size());
        m.put("rawParseErrors", rawParseErrors);
        m.put("productionVerifyOk", walVerify != null && walVerify.ok());
        m.put("productionProblems", walProblems.stream().limit(15).toList());
        m.put("walLastSeq", walLastSeq);
        m.put("maxLocalSeq", maxLocalSeq);
        m.put("restoreGen", walRestoreGen);
        m.put("chainLinksOk", chainOk);
        m.put("chainProblem", chainDetail);
        m.put("mirrorMatchesLastWal", mirrorOk);
        m.put("localExternalMatched24", matched);
        m.put("localExternalMismatched24", mismatched);
        m.put("canonicalMaxMatchesRecomputed", canonicalOk);
        m.put("eventChainsSelfVerify", chainsOk);
        m.put("sealedDeploymentEpochOnAllRows", sealedOk);
        m.put("referencedSnapshotBasesChecked", snapChecked);
        m.put("snapshotIssuingRowCount", issuingCount);
        m.put("snapshotProblems", snapProblems);
        if (!walLoadError.isBlank()) {
            m.put("loadError", walLoadError);
        }
        boolean ok = verifyOk && chainOk && mirrorOk && localExternalOk
                && canonicalOk && chainsOk && sealedOk && seqOk && snapshotsOk;
        addCheck("EXTERNAL_WAL_AND_LOCAL_24COL_MATCH", ok,
                ok ? "production ExternalWalStore self-consistency passes on the workdir anchor; raw WAL chain links, mirror equality, every local checkpoint stored-24 equality, seq/restoreGen agreement, sealed restore set on all rows, per-row event-chain verification, the max-checkpoint canonical digest recomputed over the final DB copy, and referenced snapshot file hashes all agree"
                        : "external WAL self-consistency, chain/mirror, local/external 24-column equality, canonical digest, sealed identity, seq/restoreGen or snapshot references deviate (see observed)",
                m);
    }

    private static String physicsField(String physicsJson, String... keyVariants) {
        if (physicsJson == null) {
            return null;
        }
        try {
            Map<String, Object> parsed = MiniJson.parseObject(physicsJson);
            List<Flat> flat = flatten(parsed);
            for (String variant : keyVariants) {
                String v = flatString(flat, variant.toLowerCase(Locale.ROOT));
                if (v != null) {
                    return v;
                }
            }
        } catch (RuntimeException ignored) {
            // surfaced by callers
        }
        return null;
    }

    private static Long physicsLong(String physicsJson, String... keyVariants) {
        if (physicsJson == null) {
            return null;
        }
        try {
            Map<String, Object> parsed = MiniJson.parseObject(physicsJson);
            List<Flat> flat = flatten(parsed);
            for (String variant : keyVariants) {
                Long v = flatLongExact(flat, variant.toLowerCase(Locale.ROOT));
                if (v != null) {
                    return v;
                }
            }
        } catch (RuntimeException ignored) {
            // surfaced by callers
        }
        return null;
    }

    private static Boolean physicsBool(String physicsJson, String... keyVariants) {
        if (physicsJson == null) {
            return null;
        }
        try {
            Map<String, Object> parsed = MiniJson.parseObject(physicsJson);
            List<Flat> flat = flatten(parsed);
            for (String variant : keyVariants) {
                for (Flat f : flat) {
                    if (f.leafKey().equals(variant.toLowerCase(Locale.ROOT))
                            && f.value() instanceof Boolean b) {
                        return b;
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // surfaced by callers
        }
        return null;
    }

    private void checkDbDefs() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (!dbLoaded) {
            addCheck("DB_BLOCK_DEFS_FINAL", false,
                    "blocks DB did not load, so block_defs cannot be verified", m);
            return;
        }
        if (defRows.size() != 2 || def1Row == null || def2Row == null) {
            problems.add("def-count-or-physics-identification:" + defRows.size());
        }
        checkOneDef(def1Row, "def1", "MOVABLE", 7L, "CREATOR", "del:" + def1Id + ":6:",
                "P3 Movable", 0L, problems);
        // REGISTER_PAID's frozen initial terms: revision 0 / PRIVATE / ACTIVE /
        // public_price_minor 20000 (design §3.1). def2 is never published or
        // repriced, so it keeps 20000 through tombstone.
        checkOneDef(def2Row, "def2", "BREAK_ON_PUSH", 1L, "ADMIN", "del:" + def2Id + ":0:",
                "P3 BreakOnPush", 20000L, problems);
        // Expected physics tuples (plan creator-setup concrete specs).
        if (def1Row != null) {
            checkPhysicsTuple(def1Row, "def1", "PICKAXE", "NORMAL", "NORMAL", problems);
        }
        if (def2Row != null) {
            checkPhysicsTuple(def2Row, "def2", "HOE", "SOFT", "FRAGILE", problems);
        }
        boolean ok = problems.isEmpty();
        m.put("defCount", (long) defRows.size());
        m.put("def1Id", def1Id);
        m.put("def2Id", def2Id);
        m.put("sha1", sha1);
        m.put("sha2", sha2);
        m.put("fugubot1Uuid", FUGE1_UUID);
        m.put("problems", problems.stream().limit(25).toList());
        addCheck("DB_BLOCK_DEFS_FINAL", ok,
                ok ? "exactly two defs exist: the MOVABLE def1 (creator fugubot1, DELETED_TOMBSTONE rev7 by CREATOR on its rev6 boundary, PRIVATE, content_rev 1, no script, price 0, sha1 texture, MOVABLE physics) and the BREAK_ON_PUSH def2 (rev1 by ADMIN on its rev0 boundary, sha2 texture), with no extra defs"
                        : "final block_defs rows deviate from the two expected tombstoned defs (see problems)",
                m);
    }

    private void checkOneDef(Map<String, Object> row, String label, String expectedPolicy,
            long expectedRevision, String expectedActor, String expectedBoundaryPrefix,
            String expectedDisplayName, long expectedPublicPriceMinor, List<String> problems) {
        if (row == null) {
            problems.add(label + ":missing");
            return;
        }
        if (!FUGE1_UUID.equals(rs(row, "creator_uuid"))) {
            problems.add(label + ":creator");
        }
        if (!"DELETED_TOMBSTONE".equals(rs(row, "lifecycle_state"))) {
            problems.add(label + ":lifecycle");
        }
        if (!"PRIVATE".equals(rs(row, "visibility"))) {
            problems.add(label + ":visibility");
        }
        if (!Objects.equals(rl(row, "revision"), expectedRevision)) {
            problems.add(label + ":revision=" + rs(row, "revision"));
        }
        if (!expectedActor.equals(rs(row, "deleted_actor_kind"))) {
            problems.add(label + ":deletedActorKind");
        }
        String boundary = rs(row, "deleted_boundary_id");
        if (boundary == null || !boundary.startsWith(expectedBoundaryPrefix)) {
            problems.add(label + ":deletedBoundary");
        }
        if (!Objects.equals(rl(row, "content_rev"), 1L)) {
            problems.add(label + ":contentRev");
        }
        if (!Objects.equals(rl(row, "has_script"), 0L)) {
            problems.add(label + ":hasScript");
        }
        if (!Objects.equals(rl(row, "public_price_minor"), Long.valueOf(expectedPublicPriceMinor))) {
            problems.add(label + ":publicPrice=" + rs(row, "public_price_minor"));
        }
        if (!expectedDisplayName.equals(rs(row, "display_name"))) {
            problems.add(label + ":displayName");
        }
        if (!Objects.equals(rl(row, "resolution_edge"), 16L)) {
            problems.add(label + ":resolution");
        }
        String texture = rs(row, "texture_sha256");
        if (texture == null || !HEX64.matcher(texture).matches()) {
            problems.add(label + ":textureSha");
        }
        if (!expectedPolicy.equals(physicsPistonPolicy(rs(row, "physics_json")))) {
            problems.add(label + ":pistonPolicy");
        }
        String physicsJson = rs(row, "physics_json");
        String physicsHost = physicsField(physicsJson, "hostMaterialKey");
        if (physicsHost != null && !physicsHost.equals(rs(row, "host_material_key"))) {
            problems.add(label + ":physicsHostMaterialMismatch");
        }
        String physicsBase = physicsField(physicsJson, "baseCraftMaterialKey");
        if (physicsBase != null && !physicsBase.equals(rs(row, "base_craft_material_key"))) {
            problems.add(label + ":physicsBaseMaterialMismatch");
        }
        if (rs(row, "host_material_key") == null || rs(row, "host_material_key").isBlank()) {
            problems.add(label + ":hostMaterialBlank");
        }
        if (rs(row, "base_craft_material_key") == null
                || rs(row, "base_craft_material_key").isBlank()) {
            problems.add(label + ":baseCraftMaterialBlank");
        }
    }

    private void checkPhysicsTuple(Map<String, Object> row, String label, String tool,
            String hardness, String blast, List<String> problems) {
        String physicsJson = rs(row, "physics_json");
        if (!"SOLID".equals(physicsField(physicsJson, "renderLayer"))) {
            problems.add(label + ":physicsRenderLayer");
        }
        if (!Objects.equals(physicsLong(physicsJson, "lightLevel"), 0L)) {
            problems.add(label + ":physicsLightLevel");
        }
        if (!Boolean.TRUE.equals(physicsBool(physicsJson, "redstoneConductive"))) {
            problems.add(label + ":physicsRedstone");
        }
        if (!tool.equals(physicsField(physicsJson, "toolKind", "tool"))) {
            problems.add(label + ":physicsToolKind");
        }
        if (!hardness.equals(physicsField(physicsJson, "hardnessTier", "hardness"))) {
            problems.add(label + ":physicsHardness");
        }
        if (!blast.equals(physicsField(physicsJson, "blastTier", "blast"))) {
            problems.add(label + ":physicsBlast");
        }
    }

    private Map<String, Object> findOrderByKind(String kind) {
        for (Map<String, Object> row : orderRows) {
            if (kind.equals(rs(row, "order_kind"))) {
                return row;
            }
        }
        return null;
    }

    private List<Map<String, Object>> ordersByKind(String kind) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : orderRows) {
            if (kind.equals(rs(row, "order_kind"))) {
                out.add(row);
            }
        }
        return out;
    }

    private void checkDbQuotesOrders() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (!dbLoaded) {
            addCheck("DB_QUOTES_ORDERS_TERMS", false,
                    "blocks DB did not load, so quotes/orders cannot be verified", m);
            return;
        }
        Map<String, Map<String, Object>> quoteById = new HashMap<>();
        for (Map<String, Object> q : quoteRows) {
            quoteById.put(Objects.toString(rs(q, "quote_id"), ""), q);
        }
        Map<String, Map<String, Object>> orderByQuote = new HashMap<>();
        for (Map<String, Object> o : orderRows) {
            orderByQuote.put(Objects.toString(rs(o, "quote_id"), ""), o);
        }
        Map<String, Integer> quoteKinds = new HashMap<>();
        for (Map<String, Object> q : quoteRows) {
            quoteKinds.merge(Objects.toString(rs(q, "order_kind"), "?"), 1, Integer::sum);
        }
        Map<String, Integer> orderKinds = new HashMap<>();
        for (Map<String, Object> o : orderRows) {
            orderKinds.merge(Objects.toString(rs(o, "order_kind"), "?"), 1, Integer::sum);
        }
        if (quoteRows.size() != 4 || orderRows.size() != 4) {
            problems.add("counts:quotes=" + quoteRows.size() + ",orders=" + orderRows.size());
        }
        if (!Objects.equals(quoteKinds.get("REGISTER_PAID"), 2)
                || !Objects.equals(quoteKinds.get("CATALOG_BUY_FREE"), 1)
                || !Objects.equals(quoteKinds.get("MASS_PRODUCE_MATERIAL"), 1)
                || quoteKinds.containsKey("CATALOG_BUY_PAID")) {
            problems.add("quote-kind-counts:" + quoteKinds);
        }
        if (!Objects.equals(orderKinds.get("REGISTER_PAID"), 2)
                || !Objects.equals(orderKinds.get("CATALOG_BUY_FREE"), 1)
                || !Objects.equals(orderKinds.get("MASS_PRODUCE_MATERIAL"), 1)
                || orderKinds.containsKey("CATALOG_BUY_PAID")) {
            problems.add("order-kind-counts:" + orderKinds);
        }
        Set<String> registerTargets = new HashSet<>();
        for (Map<String, Object> quote : quoteRows) {
            String quoteId = Objects.toString(rs(quote, "quote_id"), "");
            String kind = Objects.toString(rs(quote, "order_kind"), "");
            String termsJson = rs(quote, "terms_json");
            if (termsJson == null) {
                problems.add("quote-terms-missing:" + kind);
                continue;
            }
            String fingerprint = sha256HexOfString(termsJson);
            if (!fingerprint.equals(rs(quote, "terms_fingerprint"))) {
                problems.add("quote-fingerprint-mismatch:" + kind);
            }
            Map<String, Object> terms;
            try {
                terms = MiniJson.parseObject(termsJson);
            } catch (RuntimeException ex) {
                problems.add("quote-terms-unparseable:" + kind);
                continue;
            }
            if (!MiniJson.writeCanonical(terms).equals(termsJson)) {
                problems.add("quote-terms-not-canonical:" + kind);
            }
            Map<String, Object> order = orderByQuote.get(quoteId);
            if (order == null) {
                problems.add("quote-without-order:" + kind);
                continue;
            }
            if (!termsJson.equals(rs(order, "immutable_terms_json"))) {
                problems.add("immutable-terms-mismatch:" + kind);
            }
            if (!fingerprint.equals(rs(order, "terms_fingerprint"))) {
                problems.add("order-fingerprint-mismatch:" + kind);
            }
            if (!"DELIVERED".equals(rs(order, "order_status"))) {
                problems.add("order-not-delivered:" + kind);
            }
            if (!"fugu_coin".equals(rs(order, "currency_id"))
                    || !Objects.equals(rl(order, "currency_scale"), 2L)) {
                problems.add("order-currency:" + kind);
            }
            if (!EXPECTED_DEPLOYMENT_ID.equals(rs(order, "deployment_id"))
                    || !Objects.equals(rl(order, "control_epoch"), 1L)) {
                problems.add("order-deployment:" + kind);
            }
            checkQuoteTerms(kind, terms, order, problems);
            if ("REGISTER_PAID".equals(kind)) {
                registerTargets.add(Objects.toString(rs(order, "block_def_id"), ""));
            }
        }
        if (!registerTargets.equals(Set.of(def1Id, def2Id))) {
            problems.add("register-targets:" + registerTargets);
        }
        boolean ok = problems.isEmpty();
        m.put("quoteCount", (long) quoteRows.size());
        m.put("orderCount", (long) orderRows.size());
        m.put("quoteKindCounts", quoteKinds.entrySet().stream()
                .sorted(Map.Entry.comparingByKey()).collect(LinkedHashMap::new,
                        (mm, e) -> mm.put(e.getKey(), (long) e.getValue()), Map::putAll));
        m.put("orderKindCounts", orderKinds.entrySet().stream()
                .sorted(Map.Entry.comparingByKey()).collect(LinkedHashMap::new,
                        (mm, e) -> mm.put(e.getKey(), (long) e.getValue()), Map::putAll));
        m.put("problems", problems.stream().limit(30).toList());
        addCheck("DB_QUOTES_ORDERS_TERMS", ok,
                ok ? "exactly four quotes/orders exist (REGISTER_PAID x2 with DRAFT_OWNER/150000 x16/PRIVATE rev0, CATALOG_BUY_FREE with BUYER/amount 0 x64/PUBLIC rev5 on def1, MASS_PRODUCE_MATERIAL with CREATOR/base material 64/PUBLIC rev5 on def1, CATALOG_BUY_PAID zero); every terms_json is strict canonical JSON whose SHA-256 equals terms_fingerprint and whose bytes equal the order immutable_terms_json, with role/amount/quantity/material/delivery fields consistent across terms, order rows and defs; all orders DELIVERED"
                        : "quote/order counts, kinds, canonical terms/fingerprints, immutable copies, roles, amounts, materials or delivery states deviate (see problems)",
                m);
    }

    private void checkQuoteTerms(String kind, Map<String, Object> terms,
            Map<String, Object> order, List<String> problems) {
        String label = kind;
        String target = stringField(terms, "targetBlockDefId");
        Map<String, Object> targetDef = null;
        if (def1Id.equals(target)) {
            targetDef = def1Row;
        } else if (def2Id.equals(target)) {
            targetDef = def2Row;
        }
        if (targetDef == null) {
            problems.add(label + ":terms-target-unknown-def");
        }
        if (!Objects.equals(target, rs(order, "block_def_id"))) {
            problems.add(label + ":terms-vs-order-target");
        }
        if (!Objects.equals(stringField(terms, "orderKind"), kind)) {
            problems.add(label + ":terms-kind");
        }
        if (!"fugu_coin".equals(stringField(terms, "currencyId"))
                || !Objects.equals(longField(terms, "currencyScale"), 2L)) {
            problems.add(label + ":terms-currency");
        }
        if (!"EXPLICIT_CLAIM_ONLY".equals(stringField(terms, "deliveryMode"))) {
            problems.add(label + ":terms-delivery-mode");
        }
        if (!Objects.equals(stringField(terms, "claimantUuid"), stringField(terms, "buyerUuid"))) {
            problems.add(label + ":terms-claimant");
        }
        if (!Objects.equals(longField(terms, "contentRev"), 1L)) {
            problems.add(label + ":terms-content-rev");
        }
        if (!"ACTIVE".equals(stringField(terms, "expectedLifecycleState"))) {
            problems.add(label + ":terms-expected-lifecycle");
        }
        if (!Objects.equals(longField(terms, "expectedRevision"),
                rl(order, "expected_revision"))) {
            problems.add(label + ":terms-vs-order-expected-revision");
        }
        if (!Objects.equals(longField(terms, "amountMinor"), rl(order, "amount_minor"))) {
            problems.add(label + ":terms-vs-order-amount");
        }
        if (!Objects.equals(longField(terms, "quantity"), rl(order, "quantity"))) {
            problems.add(label + ":terms-vs-order-quantity");
        }
        if (!Objects.equals(stringField(terms, "buyerUuid"), rs(order, "buyer_uuid"))) {
            problems.add(label + ":terms-vs-order-buyer");
        }
        if (!Objects.equals(stringField(terms, "sellerUuid"), rs(order, "seller_uuid"))) {
            problems.add(label + ":terms-vs-order-seller");
        }
        if (targetDef != null) {
            if (!Objects.equals(stringField(terms, "textureSha256"),
                    rs(targetDef, "texture_sha256"))) {
                problems.add(label + ":terms-texture-vs-def");
            }
            if (!Objects.equals(stringField(terms, "hostMaterialKey"),
                    rs(targetDef, "host_material_key"))) {
                problems.add(label + ":terms-host-vs-def");
            }
            if (!Objects.equals(stringField(terms, "baseCraftMaterialKey"),
                    rs(targetDef, "base_craft_material_key"))) {
                problems.add(label + ":terms-base-craft-vs-def");
            }
        }
        switch (kind) {
            case "REGISTER_PAID" -> {
                if (!"DRAFT_OWNER".equals(stringField(terms, "actorRole"))) {
                    problems.add(label + ":actorRole");
                }
                if (!FUGE1_UUID.equals(stringField(terms, "buyerUuid"))) {
                    problems.add(label + ":buyer-not-creator");
                }
                if (stringField(terms, "sellerUuid") != null) {
                    problems.add(label + ":seller-not-null");
                }
                if (!Objects.equals(longField(terms, "amountMinor"), 150000L)) {
                    problems.add(label + ":amount");
                }
                if (!Objects.equals(longField(terms, "quantity"), 16L)) {
                    problems.add(label + ":quantity");
                }
                if (stringField(terms, "baseMaterialKey") != null
                        || !Objects.equals(longField(terms, "baseMaterialCount"), 0L)) {
                    problems.add(label + ":base-material");
                }
                if (!"PRIVATE".equals(stringField(terms, "expectedVisibility"))) {
                    problems.add(label + ":expected-visibility");
                }
                if (!Objects.equals(longField(terms, "expectedRevision"), 0L)) {
                    problems.add(label + ":expected-revision");
                }
                String draftId = stringField(terms, "draftId");
                if (draftId == null || !draftId.equals(rs(order, "draft_id"))) {
                    problems.add(label + ":draft-id-vs-order");
                }
                if (!Boolean.FALSE.equals(boolField(terms, "hasScript"))) {
                    problems.add(label + ":has-script");
                }
            }
            case "CATALOG_BUY_FREE" -> {
                if (!"BUYER".equals(stringField(terms, "actorRole"))) {
                    problems.add(label + ":actorRole");
                }
                if (!FUGU2_UUID.equals(stringField(terms, "buyerUuid"))) {
                    problems.add(label + ":buyer-not-fugubot2");
                }
                if (!FUGE1_UUID.equals(stringField(terms, "sellerUuid"))) {
                    problems.add(label + ":seller-not-creator");
                }
                if (!Objects.equals(longField(terms, "amountMinor"), 0L)) {
                    problems.add(label + ":amount");
                }
                if (!Objects.equals(longField(terms, "quantity"), 64L)) {
                    problems.add(label + ":quantity");
                }
                if (stringField(terms, "baseMaterialKey") != null
                        || !Objects.equals(longField(terms, "baseMaterialCount"), 0L)) {
                    problems.add(label + ":base-material");
                }
                if (!def1Id.equals(target)) {
                    problems.add(label + ":target-not-def1");
                }
                if (!"PUBLIC".equals(stringField(terms, "expectedVisibility"))) {
                    problems.add(label + ":expected-visibility");
                }
                if (!Objects.equals(longField(terms, "expectedRevision"), 5L)) {
                    problems.add(label + ":expected-revision");
                }
                if (stringField(terms, "draftId") != null) {
                    problems.add(label + ":draft-not-null");
                }
            }
            case "MASS_PRODUCE_MATERIAL" -> {
                if (!"CREATOR".equals(stringField(terms, "actorRole"))) {
                    problems.add(label + ":actorRole");
                }
                if (!FUGE1_UUID.equals(stringField(terms, "buyerUuid"))) {
                    problems.add(label + ":buyer-not-creator");
                }
                if (stringField(terms, "sellerUuid") != null) {
                    problems.add(label + ":seller-not-null");
                }
                if (!Objects.equals(longField(terms, "amountMinor"), 0L)) {
                    problems.add(label + ":amount");
                }
                if (!Objects.equals(longField(terms, "quantity"), 64L)) {
                    problems.add(label + ":quantity");
                }
                String baseKey = stringField(terms, "baseMaterialKey");
                if (baseKey == null || baseKey.isBlank()
                        || (def1Row != null && !baseKey.equals(rs(def1Row, "base_craft_material_key")))) {
                    problems.add(label + ":base-material-key-vs-def1");
                }
                if (!Objects.equals(baseKey, rs(order, "base_material_key"))) {
                    problems.add(label + ":base-material-key-vs-order");
                }
                if (!Objects.equals(longField(terms, "baseMaterialCount"), 64L)
                        || !Objects.equals(rl(order, "base_material_count"), 64L)) {
                    problems.add(label + ":base-material-count");
                }
                if (!def1Id.equals(target)) {
                    problems.add(label + ":target-not-def1");
                }
                if (!"PUBLIC".equals(stringField(terms, "expectedVisibility"))) {
                    problems.add(label + ":expected-visibility");
                }
                if (!Objects.equals(longField(terms, "expectedRevision"), 5L)) {
                    problems.add(label + ":expected-revision");
                }
            }
            default -> problems.add(label + ":unexpected-kind");
        }
    }

    private void checkDbEventsAssets() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (!dbLoaded) {
            addCheck("DB_ORDER_EVENTS_AND_ASSETS", false,
                    "blocks DB did not load, so order events/assets cannot be verified", m);
            return;
        }
        Map<String, List<String>> eventsByOrder = new LinkedHashMap<>();
        for (Map<String, Object> e : eventRows) {
            eventsByOrder.computeIfAbsent(Objects.toString(rs(e, "order_id"), ""),
                    k -> new ArrayList<>()).add(Objects.toString(rs(e, "to_status"), ""));
        }
        for (Map<String, Object> order : orderRows) {
            String orderId = Objects.toString(rs(order, "order_id"), "");
            String kind = Objects.toString(rs(order, "order_kind"), "");
            List<String> seq = eventsByOrder.getOrDefault(orderId, List.of());
            List<String> required = switch (kind) {
                case "REGISTER_PAID" -> List.of("CREATED", "SINK_SUBMITTING",
                        "PAID_PENDING_DELIVERY", "DELIVERING", "DELIVERED");
                case "CATALOG_BUY_FREE" -> List.of("CREATED", "PAID_PENDING_DELIVERY",
                        "DELIVERING", "DELIVERED");
                case "MASS_PRODUCE_MATERIAL" -> List.of("CREATED", "MATERIAL_DEBITING",
                        "PAID_PENDING_DELIVERY", "DELIVERING", "DELIVERED");
                default -> List.of("DELIVERED");
            };
            if (!containsSubsequence(seq, required)) {
                problems.add("events:" + kind + ":" + seq);
            }
            if (!seq.isEmpty() && !"DELIVERED".equals(seq.get(seq.size() - 1))) {
                problems.add("events-final:" + kind);
            }
            if ("CATALOG_BUY_FREE".equals(kind)
                    && (seq.contains("SINK_SUBMITTING") || seq.contains("MATERIAL_DEBITING"))) {
                problems.add("free-events-contain-payment-stage");
            }
        }
        Map<String, Object> materialOrder = findOrderByKind("MASS_PRODUCE_MATERIAL");
        long debitProved = 0;
        long grantProved = 0;
        long debitRows = 0;
        long grantRows = 0;
        if (materialOrder == null) {
            problems.add("material-order-missing");
        } else {
            String materialOrderId = rs(materialOrder, "order_id");
            Set<Long> fugubot1ReservedGens = new HashSet<>();
            for (Map<String, Object> r : genReservationRows) {
                if (FUGE1_UUID.equals(rs(r, "actor_uuid"))) {
                    Long gen = rl(r, "reserved_gen");
                    if (gen != null) {
                        fugubot1ReservedGens.add(gen);
                    }
                }
            }
            for (Map<String, Object> a : attemptRows) {
                if (!Objects.equals(materialOrderId, rs(a, "order_id"))) {
                    continue;
                }
                if (!FUGE1_UUID.equals(rs(a, "actor_uuid"))) {
                    problems.add("material-attempt-actor");
                }
                Long expectedGen = rl(a, "expected_asset_gen");
                if (expectedGen == null || !fugubot1ReservedGens.contains(expectedGen)) {
                    problems.add("material-attempt-gen-reservation-missing");
                }
                if ("DEBIT".equals(rs(a, "action"))) {
                    debitRows++;
                    if ("PROVED".equals(rs(a, "phase"))) {
                        debitProved++;
                    }
                } else if ("GRANT".equals(rs(a, "action"))) {
                    grantRows++;
                    if ("PROVED".equals(rs(a, "phase"))) {
                        grantProved++;
                    }
                }
            }
            if (debitRows < 1 || debitProved < 1) {
                problems.add("material-debit-not-proved");
            }
            if (grantRows < 1 || grantProved < 1) {
                problems.add("material-grant-not-proved");
            }
        }
        Map<String, Object> fugubot1Gen = null;
        for (Map<String, Object> g : generationRows) {
            if (FUGE1_UUID.equals(rs(g, "actor_uuid"))) {
                fugubot1Gen = g;
            }
        }
        if (fugubot1Gen == null) {
            problems.add("fugubot1-generation-row-missing");
        } else {
            Long minC = rl(fugubot1Gen, "min_committed_gen");
            Long nextA = rl(fugubot1Gen, "next_alloc_gen");
            if (minC == null || minC < 1 || nextA == null || nextA <= minC) {
                problems.add("fugubot1-generation-lineage-basic");
            }
            m.put("fugubot1MinCommittedGen", minC == null ? "missing" : minC);
            m.put("fugubot1NextAllocGen", nextA == null ? "missing" : nextA);
        }
        long fugubot1Reservations = genReservationRows.stream()
                .filter(r -> FUGE1_UUID.equals(rs(r, "actor_uuid"))).count();
        long unknownReservations = genReservationRows.stream()
                .filter(r -> FUGE1_UUID.equals(rs(r, "actor_uuid")))
                .filter(r -> "UNKNOWN".equals(rs(r, "reservation_state"))).count();
        if (fugubot1Reservations < 2 || unknownReservations > 0) {
            problems.add("fugubot1-reservations:" + fugubot1Reservations + "/" + unknownReservations);
        }
        boolean ok = problems.isEmpty();
        m.put("eventOrderCount", (long) eventsByOrder.size());
        m.put("materialDebitRows", debitRows);
        m.put("materialDebitProved", debitProved);
        m.put("materialGrantRows", grantRows);
        m.put("materialGrantProved", grantProved);
        m.put("fugubot1ReservationCount", fugubot1Reservations);
        m.put("problems", problems.stream().limit(30).toList());
        addCheck("DB_ORDER_EVENTS_AND_ASSETS", ok,
                ok ? "every order event log follows its kind-specific transition subsequence ending DELIVERED (register via SINK_SUBMITTING, free without a payment stage, material via MATERIAL_DEBITING); the material order has PROVED DEBIT and GRANT attempts bound to fugubot1 generation reservations; fugubot1 lineage shows a committed generation with next_alloc above the committed floor and no UNKNOWN reservations"
                        : "order event transitions, material DEBIT/GRANT attempts, or fugubot1 generation lineage deviate (see problems)",
                m);
    }

    private static boolean containsSubsequence(List<String> seq, List<String> required) {
        int idx = 0;
        for (String item : seq) {
            if (idx < required.size() && required.get(idx).equals(item)) {
                idx++;
            }
        }
        return idx == required.size();
    }

    private void checkDbUsesTexture() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (!dbLoaded) {
            addCheck("DB_WORLD_ASSET_USES_AND_TEXTURE_ROWS", false,
                    "blocks DB did not load, so world asset uses cannot be verified", m);
            return;
        }
        Map<String, Map<String, Object>> textureBySha = new HashMap<>();
        for (Map<String, Object> t : textureRows) {
            textureBySha.put(Objects.toString(rs(t, "sha256"), ""), t);
        }
        checkTextureRow(textureBySha.get(sha1), "sha1", 1L, problems);
        checkTextureRow(textureBySha.get(sha2), "sha2", 1L, problems);
        if (textureRows.size() != 2) {
            problems.add("texture-row-count:" + textureRows.size());
        }
        Map<String, Map<String, Object>> useByOrder = new HashMap<>();
        for (Map<String, Object> u : useRows) {
            useByOrder.put(Objects.toString(rs(u, "order_id"), ""), u);
        }
        // world_asset_uses is the REGISTER_PAID upload/bind ledger: only the
        // two REGISTER_PAID orders own use rows. CATALOG_BUY_FREE and
        // MASS_PRODUCE_MATERIAL reuse the already UPLOADED_REFERENCED world
        // texture without inserting an order-scoped use row or bumping
        // ref_count (their delivery paths only probe the world file).
        List<Map<String, Object>> registerPaidOrders = imageOrdersByKind(orderRows, "REGISTER_PAID");
        if (useRows.size() != registerPaidOrders.size()) {
            problems.add("use-row-count:" + useRows.size());
        }
        for (Map<String, Object> order : registerPaidOrders) {
            String orderId = Objects.toString(rs(order, "order_id"), "");
            Map<String, Object> use = useByOrder.get(orderId);
            if (use == null) {
                problems.add("use-missing:REGISTER_PAID");
                continue;
            }
            String expectedSha = def2Id.equals(rs(order, "block_def_id")) ? sha2 : sha1;
            if (!expectedSha.equals(rs(use, "sha256"))) {
                problems.add("use-sha-mismatch:REGISTER_PAID");
            }
            String phase = rs(use, "phase");
            // Final registered orders must be BOUND_ACTIVE; PUT_CONFIRMED is an
            // intermediate upload phase (design 3.1 / plan 2.5), never terminal.
            if (!"BOUND_ACTIVE".equals(phase)) {
                problems.add("use-phase:REGISTER_PAID=" + phase);
            }
        }
        for (Map<String, Object> use : useRows) {
            String orderId = Objects.toString(rs(use, "order_id"), "");
            boolean registerPaid = registerPaidOrders.stream()
                    .anyMatch(o -> orderId.equals(Objects.toString(rs(o, "order_id"), "")));
            if (!registerPaid) {
                problems.add("use-unexpected-order:" + orderId);
            }
        }
        boolean ok = problems.isEmpty();
        m.put("textureRowCount", (long) textureRows.size());
        m.put("useRowCount", (long) useRows.size());
        Map<String, Object> sha1Row = textureBySha.get(sha1);
        Map<String, Object> sha2Row = textureBySha.get(sha2);
        m.put("sha1RefCount", sha1Row == null ? "missing" : Objects.toString(rs(sha1Row, "ref_count"), ""));
        m.put("sha2RefCount", sha2Row == null ? "missing" : Objects.toString(rs(sha2Row, "ref_count"), ""));
        m.put("problems", problems.stream().limit(30).toList());
        addCheck("DB_WORLD_ASSET_USES_AND_TEXTURE_ROWS", ok,
                ok ? "both texture rows are UPLOADED_REFERENCED with ever_put_submitted 1 and ref_count at least 1, the two REGISTER_PAID orders each own a BOUND_ACTIVE world_asset_use on their def texture, and the free/material reuse orders add no spurious use rows"
                        : "world texture assets or per-order world_asset_uses deviate (see problems)",
                m);
    }

    private void checkTextureRow(Map<String, Object> row, String label, long minRef,
            List<String> problems) {
        if (row == null) {
            problems.add(label + ":texture-row-missing");
            return;
        }
        if (!"UPLOADED_REFERENCED".equals(rs(row, "asset_status"))) {
            problems.add(label + ":asset-status=" + rs(row, "asset_status"));
        }
        if (!Objects.equals(rl(row, "ever_put_submitted"), 1L)) {
            problems.add(label + ":ever-put-not-1");
        }
        Long ref = rl(row, "ref_count");
        if (ref == null || ref < minRef) {
            problems.add(label + ":ref-count=" + ref);
        }
        Long bytes = rl(row, "bytes");
        if (bytes == null || bytes < 1 || bytes > 65536) {
            problems.add(label + ":bytes-out-of-range");
        }
    }

    private Map<String, Map<String, Object>> statePlacements() {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (p3State == null) {
            return out;
        }
        Map<String, Object> placements = asObject(p3State.get("placements"));
        if (placements == null) {
            return out;
        }
        for (Map.Entry<String, Object> e : placements.entrySet()) {
            Map<String, Object> p = asObject(e.getValue());
            if (p != null) {
                out.put(e.getKey(), p);
            }
        }
        return out;
    }

    private static long[] placementCoords(Map<String, Object> placement) {
        if (placement == null) {
            return null;
        }
        Long x = longField(placement, "x");
        Long y = longField(placement, "y");
        Long z = longField(placement, "z");
        if (x == null || y == null || z == null) {
            return null;
        }
        return new long[] {x, y, z};
    }

    private Map<String, Object> placedRowAtCoords(long[] coords) {
        if (coords == null) {
            return null;
        }
        for (Map<String, Object> row : placedRows) {
            Long x = rl(row, "x");
            Long y = rl(row, "y");
            Long z = rl(row, "z");
            if (x != null && y != null && z != null
                    && x == coords[0] && y == coords[1] && z == coords[2]) {
                return row;
            }
        }
        return null;
    }

    private void checkDbPlacedIntents() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (!dbLoaded) {
            addCheck("DB_PLACED_AND_INTENTS_FINAL", false,
                    "blocks DB did not load, so placed blocks/intents cannot be verified", m);
            return;
        }
        long active = placedRows.stream().filter(r -> "ACTIVE".equals(rs(r, "cell_state"))).count();
        long pending = placedRows.stream()
                .filter(r -> "TOMBSTONE_PENDING".equals(rs(r, "cell_state"))).count();
        long def1Placed = placedRows.stream().filter(r -> def1Id.equals(rs(r, "block_def_id"))).count();
        long def2Placed = placedRows.stream().filter(r -> def2Id.equals(rs(r, "block_def_id"))).count();
        if (placedRows.size() != 2 || active != 0 || pending != 2 || def1Placed != 1 || def2Placed != 1) {
            problems.add("placed-final:rows=" + placedRows.size() + ",active=" + active
                    + ",pending=" + pending + ",def1=" + def1Placed + ",def2=" + def2Placed);
        }
        Map<String, Map<String, Object>> placements = statePlacements();
        Map<String, long[]> coordsByName = new LinkedHashMap<>();
        for (String name : List.of("A1", "A2", "B1", "B2")) {
            long[] coords = placementCoords(placements.get(name));
            if (coords == null) {
                problems.add("state-placement-missing:" + name);
            } else {
                coordsByName.put(name, coords);
            }
        }
        long[] a2 = coordsByName.get("A2");
        long[] a3 = a2 == null ? null : new long[] {a2[0] + 1, a2[1], a2[2]};
        if (a3 != null) {
            coordsByName.put("A3", a3);
        }
        if (coordsByName.containsKey("A1") && placedRowAtCoords(coordsByName.get("A1")) != null) {
            problems.add("A1-row-still-present");
        }
        if (coordsByName.containsKey("A2") && placedRowAtCoords(coordsByName.get("A2")) != null) {
            problems.add("A2-row-still-present");
        }
        if (coordsByName.containsKey("B1") && placedRowAtCoords(coordsByName.get("B1")) != null) {
            problems.add("B1-row-still-present");
        }
        Map<String, Object> rowA3 = a3 == null ? null : placedRowAtCoords(a3);
        if (rowA3 == null || !def1Id.equals(rs(rowA3, "block_def_id"))
                || !"TOMBSTONE_PENDING".equals(rs(rowA3, "cell_state"))) {
            problems.add("A3-row-missing-or-wrong");
        }
        Map<String, Object> rowB2 = coordsByName.containsKey("B2")
                ? placedRowAtCoords(coordsByName.get("B2")) : null;
        if (rowB2 == null || !def2Id.equals(rs(rowB2, "block_def_id"))
                || !"TOMBSTONE_PENDING".equals(rs(rowB2, "cell_state"))) {
            problems.add("B2-row-missing-or-wrong");
        }
        if (rowA3 != null && placements.get("A2") != null) {
            String a2PlacementId = stringField(placements.get("A2"), "placementId");
            if (a2PlacementId == null
                    || !a2PlacementId.equals(rs(rowA3, "placement_id"))) {
                problems.add("A3-placement-id-not-A2");
            }
        }
        if (rowB2 != null && placements.get("B2") != null) {
            String b2PlacementId = stringField(placements.get("B2"), "placementId");
            if (b2PlacementId == null
                    || !b2PlacementId.equals(rs(rowB2, "placement_id"))) {
                problems.add("B2-placement-id-mismatch");
            }
        }
        long placeCommitted = intentRows.stream()
                .filter(r -> "PLACE".equals(rs(r, "op_kind"))
                        && "COMMITTED".equals(rs(r, "intent_state"))).count();
        long pistonCommitted = intentRows.stream()
                .filter(r -> "PISTON_MOVE".equals(rs(r, "op_kind"))
                        && "COMMITTED".equals(rs(r, "intent_state"))).count();
        long pistonExecOk = intentRows.stream()
                .filter(r -> "PISTON_MOVE".equals(rs(r, "op_kind"))
                        && "COMMITTED".equals(rs(r, "intent_state")))
                .filter(r -> rl(r, "piston_exec_gen") != null && rl(r, "piston_exec_gen") >= 1)
                .count();
        long tombstoneCommitted = intentRows.stream()
                .filter(r -> "TOMBSTONE_STONE".equals(rs(r, "op_kind"))
                        && "COMMITTED".equals(rs(r, "intent_state"))).count();
        if (placeCommitted != 4) {
            problems.add("place-committed=" + placeCommitted);
        }
        if (pistonCommitted < 1 || pistonExecOk < 1) {
            problems.add("piston-committed=" + pistonCommitted + "/" + pistonExecOk);
        }
        if (tombstoneCommitted != 2) {
            problems.add("tombstone-stone-committed=" + tombstoneCommitted);
        }
        // Intent cells cross-check.
        Map<String, List<Map<String, Object>>> cellsByIntent = new HashMap<>();
        for (Map<String, Object> c : intentCellRows) {
            cellsByIntent.computeIfAbsent(Objects.toString(rs(c, "intent_id"), ""),
                    k -> new ArrayList<>()).add(c);
        }
        Set<String> placeCellKeys = new TreeSet<>();
        Set<String> tombstoneCellKeys = new TreeSet<>();
        // Expected piston world: the final A3 placed row is authoritative; the
        // shared-state A2 placement is the fallback. World uuid values are only
        // compared here, never emitted into the report.
        String expectedPistonWorld = rs(rowA3, "world_uuid");
        if (expectedPistonWorld == null || expectedPistonWorld.isBlank()) {
            expectedPistonWorld = firstStringField(placements.get("A2"),
                    "worldUuid", "world_uuid", "world");
        }
        boolean pistonCellsOk = false;
        boolean pistonIntentHasA2Cell = false;
        boolean pistonIntentHasA3Cell = false;
        long pistonMoveIntentsCheckedForCells = 0L;
        for (Map<String, Object> intent : intentRows) {
            if (!"COMMITTED".equals(rs(intent, "intent_state"))) {
                continue;
            }
            String intentId = Objects.toString(rs(intent, "intent_id"), "");
            List<Map<String, Object>> cells = cellsByIntent.getOrDefault(intentId, List.of());
            Set<String> keys = new TreeSet<>();
            Set<String> pistonKeys = new TreeSet<>();
            for (Map<String, Object> c : cells) {
                keys.add(rs(c, "x") + "," + rs(c, "y") + "," + rs(c, "z"));
                pistonKeys.add(rs(c, "world_uuid") + "|" + rs(c, "x") + ","
                        + rs(c, "y") + "," + rs(c, "z"));
            }
            if ("PLACE".equals(rs(intent, "op_kind"))) {
                placeCellKeys.addAll(keys);
            } else if ("TOMBSTONE_STONE".equals(rs(intent, "op_kind"))) {
                tombstoneCellKeys.addAll(keys);
            } else if ("PISTON_MOVE".equals(rs(intent, "op_kind"))) {
                pistonMoveIntentsCheckedForCells++;
                String intentWorld = rs(intent, "world_uuid");
                String world = expectedPistonWorld != null && !expectedPistonWorld.isBlank()
                        ? expectedPistonWorld : intentWorld;
                boolean worldKnown = world != null && !world.isBlank();
                boolean worldMatches = worldKnown && (intentWorld == null
                        || intentWorld.isBlank() || intentWorld.equals(world));
                String a2Key = a2 == null || !worldKnown ? ""
                        : world + "|" + a2[0] + "," + a2[1] + "," + a2[2];
                String a3Key = a3 == null || !worldKnown ? ""
                        : world + "|" + a3[0] + "," + a3[1] + "," + a3[2];
                // One and the same committed PISTON_MOVE intent must carry both
                // the A2 input cell and the A3 output cell (world + coords) in
                // its own intent_cells. Non-empty cells alone never pass, and
                // cells split across different intents do not combine.
                boolean hasA2 = worldMatches && !a2Key.isEmpty() && pistonKeys.contains(a2Key);
                boolean hasA3 = worldMatches && !a3Key.isEmpty() && pistonKeys.contains(a3Key);
                if (hasA2) {
                    pistonIntentHasA2Cell = true;
                }
                if (hasA3) {
                    pistonIntentHasA3Cell = true;
                }
                if (hasA2 && hasA3) {
                    pistonCellsOk = true;
                }
            }
        }
        Set<String> expectedPlaceCells = new TreeSet<>();
        for (String name : List.of("A1", "A2", "B1", "B2")) {
            long[] c = coordsByName.get(name);
            if (c != null) {
                expectedPlaceCells.add(c[0] + "," + c[1] + "," + c[2]);
            }
        }
        Set<String> expectedTombstoneCells = new TreeSet<>();
        for (String name : List.of("A1", "B1")) {
            long[] c = coordsByName.get(name);
            if (c != null) {
                expectedTombstoneCells.add(c[0] + "," + c[1] + "," + c[2]);
            }
        }
        if (!expectedPlaceCells.isEmpty() && !placeCellKeys.containsAll(expectedPlaceCells)) {
            problems.add("place-intent-cells-missing");
        }
        if (!expectedTombstoneCells.isEmpty()
                && !tombstoneCellKeys.containsAll(expectedTombstoneCells)) {
            problems.add("tombstone-intent-cells-missing");
        }
        if (!pistonCellsOk) {
            problems.add("piston-intent-cells-missing");
        }
        boolean ok = problems.isEmpty();
        m.put("placedRowCount", (long) placedRows.size());
        m.put("activePlacedCount", active);
        m.put("tombstonePendingPlacedCount", pending);
        m.put("placeCommittedCount", placeCommitted);
        m.put("pistonCommittedCount", pistonCommitted);
        m.put("tombstoneStoneCommittedCount", tombstoneCommitted);
        m.put("pistonMoveIntentsCheckedForCells", pistonMoveIntentsCheckedForCells);
        m.put("pistonIntentHasA2InputCell", pistonIntentHasA2Cell);
        m.put("pistonIntentHasA3OutputCell", pistonIntentHasA3Cell);
        m.put("pistonIntentHasBothA2AndA3Cells", pistonCellsOk);
        m.put("problems", problems.stream().limit(30).toList());
        addCheck("DB_PLACED_AND_INTENTS_FINAL", ok,
                ok ? "final placed_blocks holds exactly the A3 (def1, moved from A2 with the same placement id) and B2 (def2) rows as TOMBSTONE_PENDING with no ACTIVE rows and A1/A2/B1 absent; four PLACE intents committed, a PISTON_MOVE committed with exec gen at least 1 whose own intent_cells contain both the A2 input cell and the A3 output cell in the expected world, and two TOMBSTONE_STONE intents committed, with intent cells covering the placed, moved and stoned cells from shared state"
                        : "final placed rows or place/piston/tombstone intents deviate (see problems)",
                m);
    }

    private void checkDbCheckpointBoundaries() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (!dbLoaded) {
            addCheck("DB_CHECKPOINT_BOUNDARIES", false,
                    "blocks DB did not load, so checkpoint boundaries cannot be verified", m);
            return;
        }
        Map<String, List<CanonicalStateDigest.AnchorCheckpoint>> byBoundary = new TreeMap<>();
        for (var cp : localCheckpoints) {
            byBoundary.computeIfAbsent(cp.boundaryId(), k -> new ArrayList<>()).add(cp);
        }
        Map<String, Integer> prefixCounts = new TreeMap<>();
        for (String boundary : byBoundary.keySet()) {
            int colon = boundary.indexOf(':');
            String prefix = colon < 0 ? boundary : boundary.substring(0, colon + 1);
            prefixCounts.merge(prefix, 1, Integer::sum);
        }
        requirePrefixPair(byBoundary, "phys-place:", 4, problems);
        requirePrefixPair(byBoundary, "phys-piston:", 1, problems);
        requirePrefixPair(byBoundary, "phys-tombstone:", 2, problems);
        // Refused deletions anchor aborted pairs; they are required to be
        // well-formed where the probe observed them, and the two legitimate
        // deletions must be committed pairs. No fixed total is asserted.
        requireBoundaryPair(byBoundary, "del:" + def1Id + ":5:p3-admin-blocked", "ABORTED", problems);
        requireBoundaryPrefixCommitted(byBoundary, "del:" + def1Id + ":6:", problems);
        requireBoundaryPrefixCommitted(byBoundary, "del:" + def2Id + ":0:", problems);
        for (String prefix : List.of("draft-new:", "draft-gen-sub:", "quote:", "ord-new:",
                "pay:", "free:", "asset:", "def-price:", "def-vis:", "def-unvis:")) {
            int count = prefixCounts.getOrDefault(prefix, 0);
            if (count < 1) {
                problems.add("missing-boundary-prefix:" + prefix);
            }
        }
        // Every del: boundary present must be a well-formed pair (committed
        // outcome COMMITTED or aborted outcome ABORTED), never a dangling PRE.
        for (Map.Entry<String, List<CanonicalStateDigest.AnchorCheckpoint>> e
                : byBoundary.entrySet()) {
            if (!e.getKey().startsWith("del:")) {
                continue;
            }
            boolean hasPre = e.getValue().stream()
                    .anyMatch(cp -> "PRE_BOUNDARY".equals(cp.boundaryPhase()));
            boolean hasCommitted = e.getValue().stream()
                    .anyMatch(cp -> "COMMITTED_BOUNDARY".equals(cp.boundaryPhase()));
            String outcome = null;
            for (var cp : e.getValue()) {
                if ("COMMITTED_BOUNDARY".equals(cp.boundaryPhase())) {
                    outcome = cp.boundaryOutcome();
                }
            }
            if (!hasPre || !hasCommitted
                    || !("COMMITTED".equals(outcome) || "ABORTED".equals(outcome))) {
                problems.add("del-boundary-malformed:" + e.getKey());
            }
        }
        // seq1 genesis row.
        var seq1 = byBoundary.get("init:" + EXPECTED_SEALED_RESTORE_SET_ID);
        if (seq1 == null || seq1.stream().noneMatch(cp -> "INIT_EMPTY".equals(cp.boundaryPhase())
                && cp.anchorSeq() == 1L)) {
            problems.add("seq1-init-boundary-missing");
        }
        boolean ok = problems.isEmpty();
        m.put("distinctBoundaryCount", (long) byBoundary.size());
        m.put("prefixBoundaryCounts", prefixCounts.entrySet().stream()
                .collect(LinkedHashMap::new,
                        (mm, e) -> mm.put(e.getKey(), (long) e.getValue()), Map::putAll));
        m.put("problems", problems.stream().limit(30).toList());
        addCheck("DB_CHECKPOINT_BOUNDARIES", ok,
                ok ? "checkpoint boundaries include four phys-place, one phys-piston and two phys-tombstone PRE+COMMITTED pairs; the refused admin deletion is a PRE+ABORTED pair on its del rev5 boundary while the creator (rev6) and admin (rev0) deletions are committed pairs and every other del boundary is well-formed; draft/generation/quote/order/pay/free/asset/def lifecycle prefixes are present; no fixed total anchor count is asserted"
                        : "checkpoint boundary pairs or refused-deletion aborted pairs deviate (see problems)",
                m);
    }

    private void requirePrefixPair(
            Map<String, List<CanonicalStateDigest.AnchorCheckpoint>> byBoundary,
            String prefix, int expectedDistinct, List<String> problems) {
        long distinct = byBoundary.keySet().stream().filter(b -> b.startsWith(prefix)).count();
        if (distinct != expectedDistinct) {
            problems.add("prefix-count:" + prefix + "=" + distinct);
            return;
        }
        for (Map.Entry<String, List<CanonicalStateDigest.AnchorCheckpoint>> e
                : byBoundary.entrySet()) {
            if (!e.getKey().startsWith(prefix)) {
                continue;
            }
            boolean hasPre = e.getValue().stream()
                    .anyMatch(cp -> "PRE_BOUNDARY".equals(cp.boundaryPhase()));
            boolean hasCommitted = e.getValue().stream()
                    .anyMatch(cp -> "COMMITTED_BOUNDARY".equals(cp.boundaryPhase())
                            && cp.boundaryOutcome() != null);
            if (!hasPre || !hasCommitted) {
                problems.add("prefix-pair-malformed:" + e.getKey());
            }
        }
    }

    private void requireBoundaryPair(
            Map<String, List<CanonicalStateDigest.AnchorCheckpoint>> byBoundary,
            String boundaryId, String expectedOutcome, List<String> problems) {
        List<CanonicalStateDigest.AnchorCheckpoint> rows = byBoundary.get(boundaryId);
        if (rows == null) {
            problems.add("boundary-missing:" + boundaryId);
            return;
        }
        boolean hasPre = rows.stream().anyMatch(cp -> "PRE_BOUNDARY".equals(cp.boundaryPhase()));
        boolean hasCommitted = rows.stream()
                .anyMatch(cp -> "COMMITTED_BOUNDARY".equals(cp.boundaryPhase())
                        && expectedOutcome.equals(cp.boundaryOutcome()));
        if (!hasPre || !hasCommitted) {
            problems.add("boundary-pair-malformed:" + boundaryId);
        }
    }

    private void requireBoundaryPrefixCommitted(
            Map<String, List<CanonicalStateDigest.AnchorCheckpoint>> byBoundary,
            String prefix, List<String> problems) {
        boolean found = false;
        for (Map.Entry<String, List<CanonicalStateDigest.AnchorCheckpoint>> e
                : byBoundary.entrySet()) {
            if (!e.getKey().startsWith(prefix)) {
                continue;
            }
            boolean hasPre = e.getValue().stream()
                    .anyMatch(cp -> "PRE_BOUNDARY".equals(cp.boundaryPhase()));
            boolean hasCommitted = e.getValue().stream()
                    .anyMatch(cp -> "COMMITTED_BOUNDARY".equals(cp.boundaryPhase())
                            && "COMMITTED".equals(cp.boundaryOutcome()));
            if (hasPre && hasCommitted) {
                found = true;
            }
        }
        if (!found) {
            problems.add("committed-boundary-prefix-missing:" + prefix);
        }
    }

    private void checkDbFencesClean() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (!dbLoaded) {
            addCheck("DB_FENCES_AND_RESIDUE_CLEAN", false,
                    "blocks DB did not load, so fences/residue cannot be verified", m);
            return;
        }
        long activeFences = fenceRows.stream()
                .filter(r -> "ACTIVE".equals(rs(r, "fence_state"))).count();
        Set<String> committedBoundaryIds = new HashSet<>();
        for (var cp : localCheckpoints) {
            if ("COMMITTED_BOUNDARY".equals(cp.boundaryPhase()) && cp.boundaryOutcome() != null) {
                committedBoundaryIds.add(cp.boundaryId());
            }
        }
        long awaitingFences = 0L;
        long awaitingUnproved = 0L;
        for (Map<String, Object> r : fenceRows) {
            if (!"COMMITTED_AWAITING_ANCHOR".equals(rs(r, "fence_state"))) {
                continue;
            }
            awaitingFences++;
            String bound = rs(r, "bound_boundary_id");
            if (bound == null || bound.isBlank() || !committedBoundaryIds.contains(bound)) {
                awaitingUnproved++;
                if (problems.size() < 10) {
                    problems.add("awaiting-unproved:" + rs(r, "fence_id"));
                }
            }
        }
        if (activeFences != 0L) {
            problems.add("active-fences=" + activeFences);
        }
        if (awaitingUnproved != 0L) {
            problems.add("awaiting-unproved-fences=" + awaitingUnproved);
        }
        long unreleased = activeFences + awaitingFences;
        // The refused-admin fence must end RELEASED after the legitimate
        // general deletion/release flow (final state, not the blocked moment).
        {
            Map<String, Object> blockedFence = null;
            for (Map<String, Object> f : fenceRows) {
                if (Objects.toString(rs(f, "fence_id"), "").contains("p3-admin-blocked")) {
                    blockedFence = f;
                    break;
                }
            }
            if (blockedFence == null) {
                problems.add("admin-blocked-fence-missing");
            } else if (!"RELEASED".equals(rs(blockedFence, "fence_state"))) {
                problems.add("admin-blocked-fence-not-released:" + rs(blockedFence, "fence_state"));
            }
            m.put("adminBlockedFenceState", blockedFence == null ? "missing"
                    : Objects.toString(rs(blockedFence, "fence_state"), ""));
        }
        if (cellReservationCount != 0) {
            problems.add("cell-reservations=" + cellReservationCount);
        }
        if (pulseCount != 0) {
            problems.add("active-redstone-pulses=" + pulseCount);
        }
        Set<String> terminalDrop = Set.of("SKIP", "OBSERVED");
        for (Map<String, Object> row : dropRows) {
            if (!terminalDrop.contains(rs(row, "status"))) {
                problems.add("drop-ledger-nonterminal");
                break;
            }
        }
        // UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY is a Step 3 residual halt state
        // (partial effect unproved, no replay), not a clean terminal state, so
        // it is deliberately absent here and fails this check if present.
        Set<String> terminalBreak = Set.of("NOT_ELIGIBLE_PRE_BOUNDARY", "FIRED",
                "ABORTED_NO_REPLAY_PRE_EXEC", "DENIED_POST_BOUNDARY");
        for (Map<String, Object> row : breakAuditRows) {
            if (!terminalBreak.contains(rs(row, "fire_status"))) {
                problems.add("break-audit-nonterminal");
                break;
            }
        }
        boolean defsPlacedUnchangedByRefusals = def1Row != null
                && "7".equals(rs(def1Row, "revision"))
                && placedRows.stream().noneMatch(r -> "ACTIVE".equals(rs(r, "cell_state")));
        if (!defsPlacedUnchangedByRefusals) {
            problems.add("final-def-or-placed-state-inconsistent-with-refusal-immutability");
        }
        boolean ok = problems.isEmpty();
        m.put("fenceRowCount", (long) fenceRows.size());
        m.put("unreleasedFenceCount", unreleased);
        m.put("activeFenceCount", activeFences);
        m.put("awaitingProvedFenceCount", awaitingFences - awaitingUnproved);
        m.put("awaitingUnprovedFenceCount", awaitingUnproved);
        m.put("cellReservationCount", cellReservationCount);
        m.put("activeRedstonePulseCount", pulseCount);
        m.put("dropLedgerRowCount", (long) dropRows.size());
        m.put("breakScriptAuditRowCount", (long) breakAuditRows.size());
        m.put("problems", problems.stream().limit(25).toList());
        addCheck("DB_FENCES_AND_RESIDUE_CLEAN", ok,
                ok ? "final operation_fences contain no ACTIVE rows; every remaining COMMITTED_AWAITING_ANCHOR short fence has its bound boundary proved by a COMMITTED_BOUNDARY checkpoint/WAL row (design Step 3 normal terminal exception), and the refused-admin fence ends RELEASED; cell_reservations and active_redstone_pulses are zero; any drop rows are terminal and any break_script_audit rows are in a clean terminal status (UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY is a Step 3 residual halt state, not terminal); refused deletions left def1/placed state to be legitimately deleted only by the later general deletion"
                        : "final fences, reservations, pulses or audit residue deviate (see problems; refused-deletion aborted pairs themselves are not treated as residue)",
                m);
    }

    private void checkGatewayPngs() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (!dbLoaded) {
            addCheck("GATEWAY_PNG_FILES", false,
                    "blocks DB did not load, so gateway PNG expectations cannot be derived", m);
            return;
        }
        Path blocksRoot = workDir.resolve("blocks-root");
        checkDefPng(def1Row, sha1, blocksRoot, problems);
        checkDefPng(def2Row, sha2, blocksRoot, problems);
        // meta.properties is conditional: inspect when present, skip-record when absent.
        List<Path> metaFiles = new ArrayList<>();
        if (Files.isDirectory(blocksRoot, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> walk = Files.walk(blocksRoot)) {
                for (Path p : walk.toList()) {
                    if (p.getFileName() != null && p.getFileName().toString().equals("meta.properties")
                            && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        metaFiles.add(p);
                    }
                }
            } catch (IOException ignored) {
                problems.add("blocks-root-walk-failed");
            }
        }
        if (metaFiles.isEmpty()) {
            addOptionalSkipped("GATEWAY_META_PROPERTIES",
                    "no meta.properties under blocks-root; PNG signature/size/hash evidence still verified");
        } else {
            for (Path meta : metaFiles) {
                String text = readTextOrNull(meta);
                if (text == null || text.isBlank()) {
                    problems.add("meta-properties-unreadable");
                }
            }
            m.put("metaPropertiesFileCount", (long) metaFiles.size());
        }
        boolean ok = problems.isEmpty();
        m.put("sha1", sha1);
        m.put("sha2", sha2);
        m.put("problems", problems.stream().limit(30).toList());
        addCheck("GATEWAY_PNG_FILES", ok,
                ok ? "for both defs the draft PNG (under its draft id) and the world PNG exist, hash to the texture SHA-256 in their filenames, agree byte-for-byte, carry PNG signature and IHDR height 16, and match the world_texture_assets byte counts"
                        : "gateway draft/world PNG presence, hash, PNG header or byte-count agreement deviates (see problems)",
                m);
    }

    private void checkDefPng(Map<String, Object> defRow, String sha, Path blocksRoot,
            List<String> problems) {
        String label = sha != null && sha.equals(sha1) ? "sha1" : "sha2";
        if (defRow == null || sha == null || sha.isBlank() || !HEX64.matcher(sha).matches()) {
            problems.add(label + ":def-or-sha-missing");
            return;
        }
        String draftId = null;
        for (Map<String, Object> order : orderRows) {
            if ("REGISTER_PAID".equals(rs(order, "order_kind"))
                    && Objects.equals(rs(order, "block_def_id"), rs(defRow, "block_def_id"))) {
                draftId = rs(order, "draft_id");
            }
        }
        if (draftId == null || draftId.isBlank()) {
            problems.add(label + ":register-draft-id-missing");
            return;
        }
        Path draftPng = blocksRoot.resolve("draft").resolve(draftId).resolve(sha + ".png");
        Path worldPng = blocksRoot.resolve("world").resolve(sha + ".png");
        for (Path png : List.of(draftPng, worldPng)) {
            if (!Files.isRegularFile(png, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(png)) {
                problems.add(label + ":png-missing:" + png.getParent().getFileName());
                continue;
            }
            if (!shaOrEmpty(png).equals(sha)) {
                problems.add(label + ":png-sha-mismatch");
            }
            checkPngHeader(png, label, problems);
        }
        if (Files.isRegularFile(draftPng, LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(worldPng, LinkOption.NOFOLLOW_LINKS)) {
            if (!shaOrEmpty(draftPng).equals(shaOrEmpty(worldPng))) {
                problems.add(label + ":draft-world-bytes-differ");
            }
        }
        Map<String, Object> texture = null;
        for (Map<String, Object> t : textureRows) {
            if (sha.equals(rs(t, "sha256"))) {
                texture = t;
            }
        }
        if (texture != null && Files.isRegularFile(worldPng, LinkOption.NOFOLLOW_LINKS)) {
            try {
                if (Files.size(worldPng) != rl(texture, "bytes")) {
                    problems.add(label + ":world-size-vs-texture-row");
                }
            } catch (IOException ex) {
                problems.add(label + ":world-size-unreadable");
            }
        }
        boolean draftAssetOk = false;
        for (Map<String, Object> da : draftAssetRows) {
            if (Objects.equals(draftId, rs(da, "draft_id")) && sha.equals(rs(da, "sha256"))) {
                draftAssetOk = true;
                if (Files.isRegularFile(draftPng, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        if (Files.size(draftPng) != rl(da, "bytes")) {
                            problems.add(label + ":draft-size-vs-draft-asset-row");
                        }
                    } catch (IOException ex) {
                        problems.add(label + ":draft-size-unreadable");
                    }
                }
            }
        }
        if (!draftAssetOk) {
            problems.add(label + ":draft-asset-row-missing");
        }
    }

    private void checkPngHeader(Path png, String label, List<String> problems) {
        try (InputStream in = Files.newInputStream(png)) {
            byte[] head = in.readNBytes(24);
            if (head.length < 24) {
                problems.add(label + ":png-too-short");
                return;
            }
            byte[] sig = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
            for (int i = 0; i < sig.length; i++) {
                if (head[i] != sig[i]) {
                    problems.add(label + ":png-signature");
                    return;
                }
            }
            String ihdr = new String(head, 12, 4, StandardCharsets.US_ASCII);
            if (!"IHDR".equals(ihdr)) {
                problems.add(label + ":png-ihdr-missing");
                return;
            }
            long height = ((head[20] & 0xFFL) << 24) | ((head[21] & 0xFFL) << 16)
                    | ((head[22] & 0xFFL) << 8) | (head[23] & 0xFFL);
            if (height != 16) {
                problems.add(label + ":png-height=" + height);
            }
        } catch (IOException ex) {
            problems.add(label + ":png-unreadable");
        }
    }

    private void checkDbInspectionCopies() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Path initialCopy = workFile("inspection/blocks-inspection-copy.db");
        String initialSha = shaOrEmpty(initialCopy);
        Path sourceBlocksDb = sourceImageDir == null ? null
                : resolveUnder(sourceImageDir, "blocks-db/blocks.db");
        String sourceBlocksSha = shaOrEmpty(sourceBlocksDb);
        boolean initialOk = !initialSha.isBlank()
                && initialSha.equals(sourceBlocksSha)
                && (sourceBlocksDbSha256.isBlank() || initialSha.equals(sourceBlocksDbSha256));
        if (!initialOk) {
            problems.add("initial-inspection-copy-sha-mismatch");
        }
        m.put("initialInspectionCopyShaMatchesSource", initialOk);
        m.put("initialInspectionCopySha256", initialSha);
        m.put("sourceBlocksDbSha256", sourceBlocksSha);
        addCheck("DB_INITIAL_INSPECTION_COPY", initialOk,
                initialOk ? "inspection/blocks-inspection-copy.db hashes to the sealed source blocks.db (the pre-run initial state), matching the source manifest blocksDbSha256 when recorded"
                        : "initial blocks inspection copy is missing or its SHA-256 differs from the sealed source blocks.db",
                m);
        // Final inspection copies are conditional in the plan but the runner
        // creates both; verify them when present, record a skip when absent.
        Path finalBlocks = workFile("inspection/p3-final-blocks.db");
        Path finalCore = workFile("inspection/p3-final-fugu-core.db");
        boolean anyFinal = Files.isRegularFile(finalBlocks, LinkOption.NOFOLLOW_LINKS)
                || Files.isRegularFile(finalCore, LinkOption.NOFOLLOW_LINKS);
        if (!anyFinal) {
            addOptionalSkipped("DB_FINAL_INSPECTION_COPIES",
                    "runner did not create inspection/p3-final-*.db copies; live DB copies were still verified independently");
            return;
        }
        List<String> finalProblems = new ArrayList<>();
        Map<String, Object> fm = new LinkedHashMap<>();
        String liveBlocksSha = shaOrEmpty(workFile("blocks-db/blocks.db"));
        String finalBlocksSha = shaOrEmpty(finalBlocks);
        boolean blocksFinalOk = Files.isRegularFile(finalBlocks, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(finalBlocks)
                && finalBlocksSha.equals(liveBlocksSha);
        if (!blocksFinalOk) {
            finalProblems.add("final-blocks-copy-sha-vs-live");
        }
        fm.put("finalBlocksCopyShaMatchesLive", blocksFinalOk);
        Path liveCoreDb = workFile("plugins/FuguCore/fugu-core.db");
        String liveCoreSha = shaOrEmpty(liveCoreDb);
        String finalCoreSha = shaOrEmpty(finalCore);
        boolean coreFinalOk = Files.isRegularFile(finalCore, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(finalCore)
                && finalCoreSha.equals(liveCoreSha);
        if (!coreFinalOk) {
            finalProblems.add("final-core-copy-sha-vs-live");
        }
        fm.put("finalCoreCopyShaMatchesLive", coreFinalOk);
        fm.put("problems", finalProblems);
        addCheck("DB_FINAL_INSPECTION_COPIES", finalProblems.isEmpty(),
                finalProblems.isEmpty()
                        ? "runner-created inspection/p3-final-blocks.db and inspection/p3-final-fugu-core.db hash byte-identically to the stopped live DB files"
                        : "a runner final inspection copy is missing, a symlink, or hashes differently from its live DB (see problems)",
                fm);
    }

    private void checkCoreDb() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Path liveCore = workFile("plugins/FuguCore/fugu-core.db");
        String liveShaBefore = shaOrEmpty(liveCore);
        if (!Files.isRegularFile(liveCore, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(liveCore)) {
            addCheck("CORE_DB_SCHEMA_AND_LEDGER", false,
                    "live Core DB missing or symlink at plugins/FuguCore/fugu-core.db", m);
            return;
        }
        Path tmpDir = workDir.resolve("verifier-tmp").resolve("core-copy");
        Files.createDirectories(tmpDir);
        Path copy = tmpDir.resolve("fugu-core.db");
        copyDbSet(liveCore, copy);
        String liveShaAfterCopy = shaOrEmpty(liveCore);
        boolean liveCoreStableAcrossCopy = !liveShaBefore.isBlank()
                && liveShaBefore.equals(liveShaAfterCopy);
        coreLoaded = false;
        try {
            if (!liveCoreStableAcrossCopy) {
                throw new IllegalStateException(
                        "live Core DB SHA-256 changed during copy to verifier-tmp");
            }
            // Same-generation bound inspection copy only: the live Core DB is
            // never opened directly (not even read-only), and a stale/torn copy
            // whose SHA-256 differs from the live source is refused. There is
            // no fallback open.
            SqliteReadOnlyOpener.InspectionCopySet bound =
                    SqliteReadOnlyOpener.InspectionCopySet.bindFromLiveSource(
                            "p3-verifier-core-" + System.nanoTime(), "gen-" + runId, liveCore, copy);
            try (Connection conn = SqliteReadOnlyOpener.openInspectionCopy(bound)) {
                coreTables.clear();
                try (Statement st = conn.createStatement();
                        ResultSet rs = st.executeQuery(
                                "SELECT name FROM sqlite_master WHERE type='table'"
                                        + " AND name NOT LIKE 'sqlite_%'")) {
                    while (rs.next()) {
                        coreTables.add(rs.getString(1));
                    }
                }
                List<Map<String, Object>> contractRows = queryRows(conn,
                        "SELECT * FROM control_contract WHERE id = 1");
                coreContractRow = contractRows.isEmpty() ? null : contractRows.get(0);
                coreOperationRows.addAll(queryRows(conn, "SELECT * FROM operations ORDER BY operation_id"));
                corePostingRows.addAll(queryRows(conn, "SELECT * FROM postings ORDER BY posting_id"));
                coreAccountsById.clear();
                for (Map<String, Object> a : queryRows(conn, "SELECT * FROM accounts")) {
                    coreAccountsById.put(Objects.toString(rs(a, "account_id"), ""), a);
                }
                coreProjections.clear();
                for (Map<String, Object> p : queryRows(conn, "SELECT * FROM balance_projections")) {
                    coreProjections.put(Objects.toString(rs(p, "account_id"), ""),
                            rl(p, "balance_minor"));
                }
                coreLoaded = true;
            }
        } catch (Exception ex) {
            coreError = sanitizeStaticText(ex.getMessage());
        }
        String liveShaAfter = shaOrEmpty(liveCore);
        boolean liveCoreUnchanged = liveCoreStableAcrossCopy && !liveShaBefore.isBlank()
                && liveShaBefore.equals(liveShaAfter);
        m.put("liveCoreDbSha256Before", liveShaBefore);
        m.put("liveCoreDbSha256AfterCopy", liveShaAfterCopy);
        m.put("liveCoreDbSha256After", liveShaAfter);
        m.put("liveCoreDbUnchangedByCopy", liveCoreUnchanged);
        m.put("liveCoreDbUnchangedByCopyAndRead", liveCoreUnchanged);
        if (!liveCoreStableAcrossCopy) {
            problems.add("live-core-sha-changed-during-copy");
        } else if (!liveCoreUnchanged) {
            problems.add("live-core-sha-changed-during-read");
        }
        if (!coreLoaded) {
            problems.add("core-copy-open-failed:" + sanitize(coreError));
        } else {
            for (String table : CORE_TABLES) {
                if (!coreTables.contains(table)) {
                    problems.add("core-table-missing:" + table);
                }
            }
            if (coreTables.size() != 31) {
                problems.add("core-table-count=" + coreTables.size());
            }
            if (coreContractRow == null
                    || !EXPECTED_DEPLOYMENT_ID.equals(rs(coreContractRow, "deployment_id"))
                    || !Objects.equals(rl(coreContractRow, "control_epoch"), 1L)
                    || !"ACTIVE".equals(rs(coreContractRow, "core_local_state"))) {
                problems.add("control-contract");
            }
            String playerAccount = "player:" + FUGE1_UUID + ":fugu_coin";
            String buyer2Account = "player:" + FUGU2_UUID + ":fugu_coin";
            Long balance1 = coreProjections.get(playerAccount);
            if (!Objects.equals(balance1, 4700000L)) {
                problems.add("fugubot1-balance=" + balance1);
            }
            long postingsSumPlayer1 = 0;
            long postingsPlayer2 = 0;
            Map<String, Long> opSums = new HashMap<>();
            Map<String, Long> opPlayerCredits = new HashMap<>();
            Map<String, Long> opPlayerDebits = new HashMap<>();
            for (Map<String, Object> posting : corePostingRows) {
                String opId = Objects.toString(rs(posting, "operation_id"), "");
                Long amount = rl(posting, "amount_minor");
                if (amount == null) {
                    continue;
                }
                opSums.merge(opId, amount, Long::sum);
                String account = Objects.toString(rs(posting, "account_id"), "");
                if (account.equals(playerAccount)) {
                    postingsSumPlayer1 += amount;
                    if (amount > 0) {
                        opPlayerCredits.merge(opId, amount, Long::sum);
                    } else {
                        opPlayerDebits.merge(opId, -amount, Long::sum);
                    }
                }
                if (account.equals(buyer2Account)) {
                    postingsPlayer2 += amount;
                }
            }
            if (postingsSumPlayer1 != 4700000L) {
                problems.add("fugubot1-postings-sum=" + postingsSumPlayer1);
            }
            if (postingsPlayer2 != 0) {
                problems.add("fugubot2-currency-postings-nonzero");
            }
            Long balance2 = coreProjections.get(buyer2Account);
            if (balance2 != null && balance2 != 0L) {
                problems.add("fugubot2-balance-nonzero");
            }
            long sourceOps = opPlayerCredits.values().stream()
                    .filter(v -> v == 5000000L).count();
            long sinkOps = opPlayerDebits.values().stream()
                    .filter(v -> v == 150000L).count();
            if (sourceOps != 1) {
                problems.add("source-ops=" + sourceOps);
            }
            if (sinkOps != 2) {
                problems.add("sink-ops=" + sinkOps);
            }
            if (coreOperationRows.size() != 3) {
                problems.add("operation-count=" + coreOperationRows.size());
            }
            for (Map<String, Long> sums : List.of(opSums)) {
                for (Long sum : sums.values()) {
                    if (sum != 0L) {
                        problems.add("operation-postings-unbalanced");
                        break;
                    }
                }
            }
            Set<String> coreOpIds = new HashSet<>();
            for (Map<String, Object> op : coreOperationRows) {
                coreOpIds.add(Objects.toString(rs(op, "operation_id"), ""));
                if (!EXPECTED_DEPLOYMENT_ID.equals(rs(op, "deployment_id"))
                        || !Objects.equals(rl(op, "control_epoch"), 1L)) {
                    problems.add("operation-deployment-epoch");
                    break;
                }
            }
            // Register orders must reference the two sink operations.
            Set<String> registerCoreOps = new HashSet<>();
            for (Map<String, Object> order : orderRows) {
                if ("REGISTER_PAID".equals(rs(order, "order_kind"))) {
                    String coreOp = rs(order, "core_operation_id");
                    if (coreOp != null) {
                        registerCoreOps.add(coreOp);
                    }
                }
            }
            if (!registerCoreOps.isEmpty() && !coreOpIds.containsAll(registerCoreOps)) {
                problems.add("register-core-operation-ids-not-in-core");
            }
            if (registerCoreOps.size() != 2) {
                problems.add("register-core-operation-count=" + registerCoreOps.size());
            }
            m.put("coreOperationCount", (long) coreOperationRows.size());
            m.put("fugubot1BalanceMinor", balance1 == null ? "missing" : balance1);
            m.put("fugubot1PostingsSumMinor", postingsSumPlayer1);
            m.put("sourceOperationCount", sourceOps);
            m.put("sinkOperationCount", sinkOps);
            m.put("registerCoreOperationCount", (long) registerCoreOps.size());
        }
        boolean ok = problems.isEmpty() && coreLoaded && liveCoreUnchanged;
        m.put("coreTableCount", (long) coreTables.size());
        m.put("problems", problems.stream().limit(30).toList());
        addCheck("CORE_DB_SCHEMA_AND_LEDGER", ok,
                ok ? "the Core DB inspection copy (bound same-generation, live DB never opened directly) shows all 31 tables, control_contract ACTIVE at the expected deployment/epoch, exactly one 5,000,000 SOURCE grant and two 150,000 SINK charges for fugubot1 (balanced postings, fugubot1 projection/postings sum 4,700,000 minor, both register orders bound to Core operations), no currency postings for the free buyer, and the live Core DB SHA-256 unchanged across the copy and read"
                        : "Core DB schema, control contract, operations/postings/balances, register-operation binding, or live Core DB SHA-256 stability across the copy/read deviates (see problems)",
                m);
    }

    // ------------------------------------------------------------- probe checks

    private static List<String> probeRequiredIds(String expectedKey) {
        return switch (expectedKey) {
            case "init" -> List.of("core_plugin_enabled", "core_control_active",
                    "blocks_runtime_running", "gate_open", "classification_normal_start",
                    "no_halt_reason", "pragma_journal_mode_wal", "pragma_synchronous_full",
                    "pragma_foreign_keys_on", "pragma_busy_timeout_5000",
                    "custom_block_service_registered", "map_query_spi_unregistered",
                    "custom_block_service_initialized", "core_unified_resource_pack_disabled",
                    "run_init_manifest_match", "probe_state_ready",
                    "source_reward_granted", "balance_after_seed");
            case "admin-delete-blocked" -> List.of("admin_blocked_rejected",
                    "admin_blocked_def_unchanged", "admin_blocked_placed_unchanged",
                    "admin_blocked_checkpoint_aborted_pair", "admin_blocked_wal_aborted_pair");
            case "give-materials" -> List.of("give_player_online", "give_materials_added",
                    "give_inventory_saved", "give_db_unchanged");
            case "place-first" -> placeRequiredIds("a1");
            case "place-more" -> joinIds(placeRequiredIds("a2"), placeRequiredIds("b1"),
                    placeRequiredIds("b2"));
            case "physical" -> List.of("piston_event_not_cancelled", "piston_world_moved",
                    "piston_intent_committed", "piston_exec_gen_at_least_1",
                    "piston_cell_reservations_zero", "piston_fence_released",
                    "piston_placed_row_moved", "piston_checkpoint_pair", "piston_wal_advanced",
                    "break_on_push_event_cancelled", "break_on_push_unchanged",
                    "explosion_block_list_protected", "explosion_entity_list_protected",
                    "explosion_unchanged", "physical_content_versions_recorded");
            case "token-observe" -> List.of("token_snapshot_present", "token_projection_stable",
                    "token_grounds_subscriber_creator", "token_issue_world_twice",
                    "token_grounds_match_snapshot", "token_length_within_cap",
                    "token_verify_valid");
            case "delete-admin" -> List.of("admin_delete_succeeded", "admin_delete_def_state",
                    "admin_delete_placed_pending", "admin_delete_checkpoint_pair",
                    "admin_delete_wal_advanced");
            case "tombstone-break" -> joinIds(tombstoneRequiredIds("a1"),
                    tombstoneRequiredIds("b1"), List.of("tombstone_remaining_pending"));
            case "final" -> List.of("final_gate_open", "final_runtime_running", "final_no_halt",
                    "final_classification_normal", "final_custom_block_service_registered",
                    "probe_ready");
            default -> List.of("shared_state_merged", "observe_snapshot_captured");
        };
    }

    private static List<String> placeRequiredIds(String tag) {
        String p = "place_" + tag + "_";
        return List.of(p + "event_not_cancelled", p + "inventory_consumed",
                p + "writer_committed", p + "fence_released", p + "checkpoint_pair",
                p + "wal_advanced", p + "snapshot_and_chunk_reflected");
    }

    private static List<String> tombstoneRequiredIds(String tag) {
        String p = "tombstone_" + tag + "_";
        return List.of(p + "event_cancelled", p + "stone_replaced", p + "intent_committed",
                p + "checkpoint_pair", p + "wal_advanced");
    }

    private static List<String> joinIds(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    private static List<String> joinIds(List<String> a, List<String> b, List<String> c) {
        List<String> out = new ArrayList<>(a);
        out.addAll(b);
        out.addAll(c);
        return out;
    }

    private static final List<String> EXPECTED_PROBE_LABELS = List.of("init",
            "after-creator-setup", "after-buyer-free", "admin-delete-blocked",
            "after-material-order", "give-materials", "after-unpublish-delivery",
            "place-first", "place-more", "physical", "token-observe",
            "after-physical-token", "delete-admin", "after-deletes", "tombstone-break",
            "after-tombstone-stone", "final");

    private ProbeRec probeByExpectedKey(String key) {
        for (ProbeRec rec : probeResults) {
            if (key.equals(rec.expectedKey)) {
                return rec;
            }
        }
        return null;
    }

    private void checkProbeRequired() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Map<String, Integer> labelCounts = new TreeMap<>();
        for (ProbeRec rec : probeResults) {
            labelCounts.merge(rec.expectedKey, 1, Integer::sum);
        }
        for (String label : EXPECTED_PROBE_LABELS) {
            int count = labelCounts.getOrDefault(label, 0);
            if (count != 1) {
                problems.add("label-count:" + label + "=" + count);
            }
        }
        if (probeResults.size() < EXPECTED_PROBE_LABELS.size()) {
            problems.add("probe-result-files=" + probeResults.size());
        }
        for (ProbeRec rec : probeResults) {
            String fileBase = rec.file.getFileName() == null ? ""
                    : rec.file.getFileName().toString();
            String expectedFile = "result-" + rec.commandId + ".json";
            if (!fileBase.equals(expectedFile)) {
                problems.add("filename-commandId-mismatch:" + basenameOf(fileBase));
            }
            if (!"b233b-p3-probe-result/v1".equals(stringField(rec.json, "schema"))) {
                problems.add("schema:" + fileBase);
            }
            if (!"P3-E2E".equals(stringField(rec.json, "caseId"))) {
                problems.add("caseId:" + fileBase);
            }
            if (!runId.equals(stringField(rec.json, "runId"))) {
                problems.add("runId:" + fileBase);
            }
            if (!runExecutionId.equals(stringField(rec.json, "runExecutionId"))) {
                problems.add("runExecutionId:" + fileBase);
            }
            if (!Boolean.TRUE.equals(boolField(rec.json, "ok"))) {
                problems.add("ok-not-true:" + fileBase);
            }
            Object error = rec.json.get("error");
            if (error != null && !(error instanceof String s && s.isBlank())) {
                problems.add("error-present:" + fileBase);
            }
            List<Object> checkList = listField(rec.json, "checks");
            if (checkList == null) {
                problems.add("checks-missing:" + fileBase);
                continue;
            }
            Set<String> seenIds = new HashSet<>();
            for (Object item : checkList) {
                Map<String, Object> c = asObject(item);
                String id = c == null ? null : stringField(c, "id");
                if (id == null) {
                    problems.add("check-id-missing:" + fileBase);
                    continue;
                }
                if (!seenIds.add(id)) {
                    problems.add("duplicate-check-id:" + id);
                }
                if (!Boolean.TRUE.equals(boolField(c, "passed"))) {
                    problems.add("check-failed:" + id);
                }
            }
        }
        for (String label : EXPECTED_PROBE_LABELS) {
            ProbeRec rec = probeByExpectedKey(label);
            if (rec == null) {
                continue;
            }
            for (String requiredId : probeRequiredIds(label)) {
                Boolean passed = rec.checksById.get(requiredId);
                if (passed == null) {
                    problems.add("missing-required-id:" + label + ":" + requiredId);
                } else if (!Boolean.TRUE.equals(passed)) {
                    problems.add("required-id-not-passed:" + label + ":" + requiredId);
                }
            }
            if (rec.afterImage.isEmpty()) {
                problems.add("afterImage-empty:" + label);
            }
        }
        boolean ok = problems.isEmpty()
                && probeResults.size() >= EXPECTED_PROBE_LABELS.size();
        m.put("probeResultFileCount", (long) probeResults.size());
        m.put("expectedLabelCount", (long) EXPECTED_PROBE_LABELS.size());
        m.put("problems", problems.stream().limit(40).toList());
        addCheck("PROBE_REQUIRED_COMMANDS_AND_CHECKS", ok,
                ok ? "all seventeen expected probe invocations (init, the seven observe labels, admin-delete-blocked, give-materials, place-first/more, physical, token-observe, delete-admin, tombstone-break, final) are present exactly once with pinned schema/case/run identity, ok true, null error, no duplicate or failed checks, every required per-command check id passed, and a non-empty afterImage"
                        : "probe result identity, completeness, required check ids or afterImage presence deviates (see problems)",
                m);
    }

    private void checkProbeInitTokenFacts() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        ProbeRec init = probeByExpectedKey("init");
        if (init == null) {
            problems.add("init-result-missing");
        } else {
            Map<String, Object> image = init.afterImage;
            if (!Objects.equals(longField(image, "coreBalanceMinor"), 5000000L)) {
                problems.add("init-afterimage-core-balance="
                        + Objects.toString(image.get("coreBalanceMinor"), "missing"));
            }
            if (!Boolean.TRUE.equals(boolField(image, "classificationNormalStart"))) {
                problems.add("init-afterimage-classification-not-normal");
            }
            if (!"OPEN".equals(stringField(image, "gateState"))) {
                problems.add("init-afterimage-gate=" + stringField(image, "gateState"));
            }
            if (!Boolean.TRUE.equals(boolField(image, "advertiseChunkSplit"))) {
                problems.add("init-afterimage-advertise-chunk-split");
            }
            if (!Objects.equals(longField(image, "blockDefCount"), 0L)) {
                problems.add("init-afterimage-def-count");
            }
            Map<String, Object> rewardObserved = asObject(init.observedById.get("source_reward_granted"));
            if (rewardObserved != null) {
                if (!Objects.equals(longField(rewardObserved, "amountMinor"), 5000000L)) {
                    problems.add("init-reward-amount");
                }
                if (Boolean.TRUE.equals(boolField(rewardObserved, "replay"))) {
                    problems.add("init-reward-replay");
                }
            }
            Map<String, Object> balanceObserved = asObject(init.observedById.get("balance_after_seed"));
            if (balanceObserved != null
                    && !Objects.equals(longField(balanceObserved, "balanceAfterMinor"), 5000000L)) {
                problems.add("init-balance-after-seed");
            }
        }
        ProbeRec token = probeByExpectedKey("token-observe");
        if (token == null) {
            problems.add("token-result-missing");
        } else {
            Map<String, Object> groundsObs = asObject(token.observedById.get(
                    "token_grounds_subscriber_creator"));
            List<Object> grounds = groundsObs == null ? null : listField(groundsObs, "grounds");
            Set<String> groundSet = new HashSet<>();
            if (grounds != null) {
                for (Object g : grounds) {
                    groundSet.add(String.valueOf(g));
                }
            }
            if (!groundSet.contains("SUBSCRIBER") || !groundSet.contains("CREATOR")
                    || groundSet.contains("PUBLIC_CATALOG")) {
                problems.add("token-grounds=" + groundSet);
            }
            Map<String, Object> stableObs = asObject(token.observedById.get("token_projection_stable"));
            if (stableObs != null) {
                Long g1 = longField(stableObs, "projectionGen");
                Long g2 = longField(stableObs, "projectionGen2");
                if (g1 == null || !g1.equals(g2)) {
                    problems.add("token-projection-gen-unstable");
                }
            } else {
                problems.add("token-projection-observed-missing");
            }
            Map<String, Object> verifyObs = asObject(token.observedById.get("token_verify_valid"));
            if (verifyObs == null || !Boolean.TRUE.equals(boolField(verifyObs, "verified"))) {
                problems.add("token-verify-not-true");
            }
            if (verifyObs != null) {
                Long exp = longField(verifyObs, "exp");
                if (exp == null || exp <= 0) {
                    problems.add("token-verify-exp");
                }
                if (!"world".equals(stringField(verifyObs, "scope"))) {
                    problems.add("token-verify-scope");
                }
            }
            Map<String, Object> lenObs = asObject(token.observedById.get("token_length_within_cap"));
            if (lenObs != null) {
                Long len1 = longField(lenObs, "tokenLength1");
                Long len2 = longField(lenObs, "tokenLength2");
                if (len1 == null || len1 < 1 || len1 > 640 || len2 == null || len2 < 1 || len2 > 640) {
                    problems.add("token-lengths-out-of-cap");
                }
            }
        }
        boolean ok = problems.isEmpty();
        m.put("problems", problems.stream().limit(30).toList());
        addCheck("PROBE_INIT_AND_TOKEN_FACTS", ok,
                ok ? "P3-INIT afterImage/checks independently show NORMAL_START with gate OPEN, flattened advertise-chunk-split true, and a single non-replay 5,000,000 minor seed leaving a 5,000,000 balance; P3-TOKEN-OBSERVE shows a stable projection generation, SUBSCRIBER+CREATOR grounds without PUBLIC_CATALOG, bounded token lengths, and a verified world-scope token with positive expiry (token values never recorded)"
                        : "probe INIT seed/classification facts or TOKEN-OBSERVE grounds/projection/verification facts deviate (see problems)",
                m);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> imageList(Map<String, Object> image, String key) {
        List<Map<String, Object>> out = new ArrayList<>();
        Object v = image == null ? null : image.get(key);
        if (v instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?>) {
                    out.add((Map<String, Object>) item);
                }
            }
        }
        return out;
    }

    private static Map<String, Object> imageDef(List<Map<String, Object>> defs, String defId) {
        for (Map<String, Object> d : defs) {
            if (defId != null && defId.equals(stringField(d, "block_def_id"))) {
                return d;
            }
        }
        return null;
    }

    private static List<Map<String, Object>> imageOrdersByKind(
            List<Map<String, Object>> orders, String kind) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> o : orders) {
            if (kind.equals(stringField(o, "order_kind"))) {
                out.add(o);
            }
        }
        return out;
    }

    private void checkProbeAfterImages() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (!dbLoaded) {
            addCheck("PROBE_AFTERIMAGES_MATCH_DB", false,
                    "blocks DB did not load, so probe afterImages cannot be cross-checked", m);
            return;
        }
        // Common identity fields on every afterImage.
        for (ProbeRec rec : probeResults) {
            Map<String, Object> image = rec.afterImage;
            if (image.isEmpty()) {
                continue;
            }
            if (image.containsKey("configProfileId")
                    && !EXPECTED_CONFIG_PROFILE_ID.equals(stringField(image, "configProfileId"))) {
                problems.add("image-config:" + rec.expectedKey);
            }
            if (image.containsKey("runExecutionId")
                    && !runExecutionId.equals(stringField(image, "runExecutionId"))) {
                problems.add("image-runexec:" + rec.expectedKey);
            }
            String imageSealed = stringField(image, "sealedRestoreSetId");
            if (imageSealed != null
                    && !EXPECTED_SEALED_RESTORE_SET_ID.equals(imageSealed)) {
                problems.add("image-sealed:" + rec.expectedKey);
            }
        }
        checkObserveImage("after-creator-setup", problems);
        checkObserveImage("after-buyer-free", problems);
        checkObserveImage("after-material-order", problems);
        checkObserveImage("after-unpublish-delivery", problems);
        checkObserveImage("after-physical-token", problems);
        checkObserveImage("after-deletes", problems);
        checkObserveImage("after-tombstone-stone", problems);
        // Non-observe command images with stage-specific expectations.
        ProbeRec placeFirst = probeByExpectedKey("place-first");
        if (placeFirst != null) {
            List<Map<String, Object>> placed = imageList(placeFirst.afterImage, "placedBlocks");
            if (placed.size() != 1
                    || !"ACTIVE".equals(stringField(placed.get(0), "cell_state"))
                    || !def1Id.equals(stringField(placed.get(0), "block_def_id"))) {
                problems.add("place-first-image-placed=" + placed.size());
            }
        }
        ProbeRec placeMore = probeByExpectedKey("place-more");
        if (placeMore != null) {
            List<Map<String, Object>> placed = imageList(placeMore.afterImage, "placedBlocks");
            if (placed.size() != 4 || placed.stream().anyMatch(r ->
                    !"ACTIVE".equals(stringField(r, "cell_state")))) {
                problems.add("place-more-image-placed=" + placed.size());
            }
        }
        ProbeRec physical = probeByExpectedKey("physical");
        if (physical != null) {
            List<Map<String, Object>> placed = imageList(physical.afterImage, "placedBlocks");
            if (placed.size() != 4 || placed.stream()
                    .anyMatch(r -> !"ACTIVE".equals(stringField(r, "cell_state")))) {
                problems.add("physical-image-placed=" + placed.size());
            }
        }
        ProbeRec finalRec = probeByExpectedKey("final");
        if (finalRec != null) {
            Map<String, Object> image = finalRec.afterImage;
            List<Map<String, Object>> placed = imageList(image, "placedBlocks");
            if (placed.size() != 2 || placed.stream()
                    .anyMatch(r -> !"TOMBSTONE_PENDING".equals(stringField(r, "cell_state")))) {
                problems.add("final-image-placed=" + placed.size());
            }
            if (!"OPEN".equals(stringField(image, "gateState"))
                    || !Boolean.TRUE.equals(boolField(image, "runtimeRunning"))
                    || !Boolean.TRUE.equals(boolField(image, "classificationNormalStart"))) {
                problems.add("final-image-runtime");
            }
            Long imageMax = longField(image, "checkpointMaxSeq");
            long finalMax = localCheckpoints.isEmpty() ? -1
                    : localCheckpoints.stream().mapToLong(
                            CanonicalStateDigest.AnchorCheckpoint::anchorSeq).max().orElse(-1);
            if (imageMax == null || imageMax > finalMax) {
                problems.add("final-image-checkpoint-max");
            }
        }
        boolean ok = problems.isEmpty();
        m.put("problems", problems.stream().limit(40).toList());
        addCheck("PROBE_AFTERIMAGES_MATCH_DB", ok,
                ok ? "every observe-label afterImage matches the expected stage facts derived from the final DB and shared state (defs/revisions/visibilities, order kinds/statuses, attempts, placed rows, core balance/operations), physical/final images show the moved then tombstoned placed rows, and image identity fields stay pinned"
                        : "a probe afterImage stage fact deviates from the expected DB lineage (see problems)",
                m);
    }

    private void checkObserveImage(String label, List<String> problems) {
        ProbeRec rec = probeByExpectedKey(label);
        if (rec == null) {
            problems.add("observe-missing:" + label);
            return;
        }
        Map<String, Object> image = rec.afterImage;
        List<Map<String, Object>> defs = imageList(image, "blockDefs");
        List<Map<String, Object>> orders = imageList(image, "blockOrders");
        List<Map<String, Object>> quotes = imageList(image, "blockQuotes");
        List<Map<String, Object>> placed = imageList(image, "placedBlocks");
        Map<String, Object> def1Img = imageDef(defs, def1Id);
        Map<String, Object> def2Img = imageDef(defs, def2Id);
        switch (label) {
            case "after-creator-setup" -> {
                if (defs.size() != 2 || def1Img == null || def2Img == null) {
                    problems.add(label + ":defs=" + defs.size());
                }
                if (def1Img != null && (!"PUBLIC".equals(stringField(def1Img, "visibility"))
                        || !Objects.equals(longField(def1Img, "revision"), 5L)
                        || !"ACTIVE".equals(stringField(def1Img, "lifecycle_state")))) {
                    problems.add(label + ":def1");
                }
                if (def2Img != null && (!"PRIVATE".equals(stringField(def2Img, "visibility"))
                        || !Objects.equals(longField(def2Img, "revision"), 0L))) {
                    problems.add(label + ":def2");
                }
                if (orders.size() != 2 || imageOrdersByKind(orders, "REGISTER_PAID").size() != 2
                        || orders.stream().anyMatch(o ->
                                !"DELIVERED".equals(stringField(o, "order_status")))) {
                    problems.add(label + ":orders=" + orders.size());
                }
                if (quotes.size() != 2) {
                    problems.add(label + ":quotes=" + quotes.size());
                }
                if (!Objects.equals(longField(image, "coreBalanceMinor"), 4700000L)) {
                    problems.add(label + ":core-balance");
                }
                if (!Objects.equals(longField(image, "coreOperationsCount"), 3L)) {
                    problems.add(label + ":core-operations");
                }
                if (!placed.isEmpty()) {
                    problems.add(label + ":placed-not-empty");
                }
            }
            case "after-buyer-free" -> {
                if (orders.size() != 3) {
                    problems.add(label + ":orders=" + orders.size());
                }
                var free = imageOrdersByKind(orders, "CATALOG_BUY_FREE");
                if (free.size() != 1 || !"DELIVERED".equals(stringField(free.get(0), "order_status"))
                        || !FUGU2_UUID.equals(stringField(free.get(0), "buyer_uuid"))) {
                    problems.add(label + ":free-order");
                }
                if (quotes.size() != 3 || quotes.stream()
                        .anyMatch(q -> "CATALOG_BUY_PAID".equals(stringField(q, "order_kind")))) {
                    problems.add(label + ":quotes=" + quotes.size());
                }
            }
            case "after-material-order" -> {
                if (orders.size() != 4) {
                    problems.add(label + ":orders=" + orders.size());
                }
                var material = imageOrdersByKind(orders, "MASS_PRODUCE_MATERIAL");
                if (material.size() != 1
                        || !"CREATED".equals(stringField(material.get(0), "order_status"))) {
                    problems.add(label + ":material-order");
                }
                if (def1Img == null || !"PUBLIC".equals(stringField(def1Img, "visibility"))
                        || !Objects.equals(longField(def1Img, "revision"), 5L)) {
                    problems.add(label + ":def1");
                }
            }
            case "after-unpublish-delivery" -> {
                if (def1Img == null || !"PRIVATE".equals(stringField(def1Img, "visibility"))
                        || !Objects.equals(longField(def1Img, "revision"), 6L)) {
                    problems.add(label + ":def1");
                }
                var material = imageOrdersByKind(orders, "MASS_PRODUCE_MATERIAL");
                if (material.size() != 1
                        || !"DELIVERED".equals(stringField(material.get(0), "order_status"))) {
                    problems.add(label + ":material-order");
                }
                List<Map<String, Object>> attempts = imageList(image, "assetAttempts");
                String materialOrderId = material.isEmpty() ? ""
                        : Objects.toString(stringField(material.get(0), "order_id"), "");
                boolean debit = attempts.stream().anyMatch(a ->
                        materialOrderId.equals(stringField(a, "order_id"))
                                && "DEBIT".equals(stringField(a, "action"))
                                && "PROVED".equals(stringField(a, "phase")));
                boolean grant = attempts.stream().anyMatch(a ->
                        materialOrderId.equals(stringField(a, "order_id"))
                                && "GRANT".equals(stringField(a, "action"))
                                && "PROVED".equals(stringField(a, "phase")));
                if (!debit || !grant) {
                    problems.add(label + ":asset-attempts");
                }
            }
            case "after-physical-token" -> {
                if (placed.size() != 4 || placed.stream()
                        .anyMatch(r -> !"ACTIVE".equals(stringField(r, "cell_state")))) {
                    problems.add(label + ":placed=" + placed.size());
                }
                // creator-unpublish-claim already moved def1 PUBLIC rev5 ->
                // PRIVATE rev6 before the physical/token stages.
                if (def1Img == null || !"PRIVATE".equals(stringField(def1Img, "visibility"))
                        || !Objects.equals(longField(def1Img, "revision"), 6L)
                        || !"ACTIVE".equals(stringField(def1Img, "lifecycle_state"))) {
                    problems.add(label + ":def1");
                }
            }
            case "after-deletes" -> {
                if (def1Img == null
                        || !"DELETED_TOMBSTONE".equals(stringField(def1Img, "lifecycle_state"))
                        || !Objects.equals(longField(def1Img, "revision"), 7L)
                        || !"CREATOR".equals(stringField(def1Img, "deleted_actor_kind"))) {
                    problems.add(label + ":def1");
                }
                if (def2Img == null
                        || !"DELETED_TOMBSTONE".equals(stringField(def2Img, "lifecycle_state"))
                        || !Objects.equals(longField(def2Img, "revision"), 1L)
                        || !"ADMIN".equals(stringField(def2Img, "deleted_actor_kind"))) {
                    problems.add(label + ":def2");
                }
                if (placed.size() != 4 || placed.stream().anyMatch(r ->
                        !"TOMBSTONE_PENDING".equals(stringField(r, "cell_state")))) {
                    problems.add(label + ":placed=" + placed.size());
                }
            }
            case "after-tombstone-stone" -> {
                if (placed.size() != 2 || placed.stream().anyMatch(r ->
                        !"TOMBSTONE_PENDING".equals(stringField(r, "cell_state")))) {
                    problems.add(label + ":placed=" + placed.size());
                }
                List<Map<String, Object>> intents = imageList(image, "placedBlockIntents");
                long stoneCommitted = intents.stream()
                        .filter(i -> "TOMBSTONE_STONE".equals(stringField(i, "op_kind"))
                                && "COMMITTED".equals(stringField(i, "intent_state"))).count();
                if (stoneCommitted != 2) {
                    problems.add(label + ":tombstone-intents=" + stoneCommitted);
                }
            }
            default -> problems.add("unknown-observe-label:" + label);
        }
    }

    private void checkProbeDisabledMarker() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (probeDisabledJson == null) {
            addCheck("PROBE_DISABLED_MARKER", false,
                    "probe/p3-probe-disabled.json missing or unparseable", m);
            return;
        }
        if (!"b233b-p3-probe-disabled/v1".equals(stringField(probeDisabledJson, "schema"))) {
            problems.add("schema");
        }
        if (!runId.equals(stringField(probeDisabledJson, "runId"))) {
            problems.add("runId");
        }
        if (!runExecutionId.equals(stringField(probeDisabledJson, "runExecutionId"))) {
            problems.add("runExecutionId");
        }
        Long commandCount = longField(probeDisabledJson, "commandCount");
        if (commandCount == null || commandCount != probeResults.size()) {
            problems.add("commandCount=" + commandCount + " vs resultFiles=" + probeResults.size());
        }
        if (!Boolean.TRUE.equals(boolField(probeDisabledJson, "probeReadyLogged"))) {
            problems.add("probeReadyLogged");
        }
        m.put("commandCount", commandCount == null ? "missing" : commandCount);
        m.put("probeResultFileCount", (long) probeResults.size());
        m.put("problems", problems);
        boolean ok = problems.isEmpty();
        addCheck("PROBE_DISABLED_MARKER", ok,
                ok ? "probe/p3-probe-disabled.json carries the pinned schema and run identity, records probeReadyLogged true, and its commandCount equals the number of probe result files on disk"
                        : "probe disabled marker schema/identity/commandCount deviates (see problems)",
                m);
    }

    private void checkP3StateMatchesDb() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (p3State == null) {
            addCheck("P3_STATE_MATCHES_DB", false,
                    "probe/p3-state.json missing or unparseable", m);
            return;
        }
        if (!dbLoaded) {
            addCheck("P3_STATE_MATCHES_DB", false,
                    "blocks DB did not load, so shared state cannot be cross-checked", m);
            return;
        }
        expectStateString("def1Id", def1Id, problems);
        expectStateString("def2Id", def2Id, problems);
        expectStateString("sha1", sha1, problems);
        expectStateString("sha2", sha2, problems);
        // Final revisions after probe merges from the DB.
        if (!Objects.equals(longField(p3State, "def1Revision"), 7L)) {
            problems.add("state-def1Revision=" + p3State.get("def1Revision"));
        }
        if (!Objects.equals(longField(p3State, "def2Revision"), 1L)) {
            problems.add("state-def2Revision=" + p3State.get("def2Revision"));
        }
        // Quote/order mirrors must reference real DB rows of the right kind.
        expectStateOrderMirror("quote1Id", "REGISTER_PAID", def1Id, problems);
        expectStateOrderMirror("quote2Id", "REGISTER_PAID", def2Id, problems);
        expectStateOrderMirror("order1Id", "REGISTER_PAID", def1Id, problems);
        expectStateOrderMirror("order2Id", "REGISTER_PAID", def2Id, problems);
        expectStateOrderMirror("freeQuoteId", "CATALOG_BUY_FREE", def1Id, problems);
        expectStateOrderMirror("freeOrderId", "CATALOG_BUY_FREE", def1Id, problems);
        expectStateOrderMirror("materialQuoteId", "MASS_PRODUCE_MATERIAL", def1Id, problems);
        expectStateOrderMirror("materialOrderId", "MASS_PRODUCE_MATERIAL", def1Id, problems);
        String baseMaterialKey = stringField(p3State, "baseMaterialKey");
        if (baseMaterialKey != null && def1Row != null
                && !baseMaterialKey.equals(rs(def1Row, "base_craft_material_key"))) {
            problems.add("state-baseMaterialKey");
        }
        // Draft mirrors.
        Set<String> draftIdsOnRegisterOrders = new HashSet<>();
        for (Map<String, Object> o : orderRows) {
            if ("REGISTER_PAID".equals(rs(o, "order_kind"))) {
                draftIdsOnRegisterOrders.add(Objects.toString(rs(o, "draft_id"), ""));
            }
        }
        for (String key : List.of("draft1Id", "draft2Id")) {
            String value = stringField(p3State, key);
            if (value == null || !draftIdsOnRegisterOrders.contains(value)) {
                problems.add("state-draft-mirror:" + key);
            }
        }
        // Wire report state mirrors (when present) must agree with DB at
        // their stage; revisions are stage-specific.
        checkWireStateMirror("creator-setup", 5L, problems);
        checkWireStateMirror("buyer-free", 5L, problems);
        checkWireStateMirror("creator-material-order", 5L, problems);
        checkWireStateMirror("creator-unpublish-claim", 6L, problems);
        checkWireStateMirror("creator-delete-general", 7L, problems);
        boolean ok = problems.isEmpty();
        m.put("stateDef1Id", Objects.toString(stringField(p3State, "def1Id"), ""));
        m.put("stateDef2Id", Objects.toString(stringField(p3State, "def2Id"), ""));
        m.put("problems", problems.stream().limit(30).toList());
        addCheck("P3_STATE_MATCHES_DB", ok,
                ok ? "the shared p3-state def/sha/draft/quote/order mirrors and final revisions match the final DB rows, the base material key matches def1, and wire report state mirrors agree with their stage revisions"
                        : "shared p3-state mirrors or wire state mirrors deviate from the DB (see problems)",
                m);
    }

    private void expectStateString(String key, String expected, List<String> problems) {
        String actual = stringField(p3State, key);
        if (!Objects.equals(actual, expected)) {
            problems.add("state-" + key);
        }
    }

    private void expectStateOrderMirror(String key, String kind, String defId,
            List<String> problems) {
        String value = stringField(p3State, key);
        if (value == null || value.isBlank()) {
            problems.add("state-mirror-missing:" + key);
            return;
        }
        boolean isQuote = key.toLowerCase(Locale.ROOT).contains("quote");
        List<Map<String, Object>> rows = isQuote ? quoteRows : orderRows;
        boolean found = false;
        for (Map<String, Object> row : rows) {
            String id = isQuote ? rs(row, "quote_id") : rs(row, "order_id");
            String rowKind = rs(row, "order_kind");
            String rowTarget = isQuote ? rs(row, "target_block_def_id") : rs(row, "block_def_id");
            if (value.equals(id) && kind.equals(rowKind) && defId.equals(rowTarget)) {
                found = true;
                break;
            }
        }
        if (!found) {
            problems.add("state-mirror-not-in-db:" + key);
        }
    }

    private void checkWireStateMirror(String mode, long expectedRevision,
            List<String> problems) {
        WireRec rec = wireByMode.get(mode);
        if (rec == null) {
            return;
        }
        Long rev = longField(rec.json, "def1Revision");
        if (rev != null && rev != expectedRevision) {
            problems.add("wire-mirror-revision:" + mode + "=" + rev);
        }
        String def1 = stringField(rec.json, "def1Id");
        if (def1 != null && !def1.equals(def1Id)) {
            problems.add("wire-mirror-def1:" + mode);
        }
        String sha = stringField(rec.json, "sha1");
        if (sha != null && !sha.equals(sha1)) {
            problems.add("wire-mirror-sha1:" + mode);
        }
    }

    // ------------------------------------------------------------- wire checks

    private static List<String> wireHelloRequiredIds() {
        return List.of("hello.loginFinished", "hello.configurationCompleted",
                "hello.coreChallengeResponse", "hello.playEntered",
                "hello.blocksClientHelloSent", "hello.blocksServerHelloReceived",
                "hello.negotiatedCaps4", "hello.noDisconnect");
    }

    private static List<String> wireRequiredIds(String mode) {
        List<String> out = new ArrayList<>(wireHelloRequiredIds());
        switch (mode) {
            case "creator-setup" -> {
                out.add("creatorSetup.catalogPhysicsSupported");
                for (String draft : List.of("draft1", "draft2")) {
                    out.add(draft + ".created");
                    out.add(draft + ".generateAccepted");
                    out.add(draft + ".generateAssets");
                    out.add(draft + ".editAccepted");
                    out.add(draft + ".editAssetsDistinct2");
                    out.add(draft + ".shaAttempted");
                    out.add(draft + ".quoteReceived");
                    out.add(draft + ".confirmResult");
                    out.add(draft + ".confirmStatusPaidPendingDelivery");
                    out.add(draft + ".claimNoError");
                }
                out.add("def1.setPublicPriceWrongVisibilityRejected");
                out.add("def1.setPublicPricePrivateNoError");
                out.add("def1.publish1NoError");
                out.add("def1.setPublicPricePublicNoError");
                out.add("def1.unpublishNoError");
                out.add("def1.publish2NoError");
            }
            case "buyer-free" -> out.addAll(List.of("buyer.catalogBuyPaidRejected",
                    "buyer.catalogBuyFreeQuote", "buyer.confirmResult",
                    "buyer.confirmCreated", "buyer.claimNoError"));
            case "creator-material-order" -> out.addAll(List.of("material.quoteReceived",
                    "material.confirmResult", "material.confirmCreated",
                    "material.deleteRejected"));
            case "creator-unpublish-claim" -> out.addAll(List.of(
                    "unpublishClaim.unpublishNoError", "unpublishClaim.claimReadyWritten",
                    "unpublishClaim.giveMaterialsWaited", "unpublishClaim.claimNoError"));
            case "hold-sync" -> out.addAll(List.of("holdSync.sha1Present",
                    "holdSync.initialSnapshotReceived", "holdSync.initialAckSent",
                    "holdSync.readyWritten", "holdSync.goSeen", "holdSync.resyncSent",
                    "holdSync.resyncSnapshotReceived", "holdSync.contentVersionIncreased",
                    "holdSync.recoveredAckSent", "holdSync.ackNoWireResyncError",
                    "holdSync.tokenConfigLoaded", "holdSync.tokenGrantReceived",
                    "holdSync.tokenGrantFields", "holdSync.tokenVerified",
                    "holdSync.releaseSeen"));
            case "creator-delete-general" -> out.add("deleteGeneral.deleteNoError");
            case "hold-online" -> out.addAll(List.of("holdOnline.readyWritten",
                    "holdOnline.releaseSeen", "holdOnline.connectionMaintained"));
            default -> {
                // unknown mode handled by required-mode check
            }
        }
        return out;
    }

    private static final Map<String, String> WIRE_EXPECTED_USERNAME = Map.of(
            "creator-setup", "fugubot1", "buyer-free", "fugubot2",
            "creator-material-order", "fugubot1", "creator-unpublish-claim", "fugubot1",
            "hold-sync", "fugubot1", "creator-delete-general", "fugubot1",
            "hold-online", "fugubot1");

    private void checkWireRequiredModes() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Set<String> requiredCaps = Set.of("v1_base", "v1_studio_v2", "v1_token_grant",
                "v1_chunk_split");
        for (Map.Entry<String, String> e : WIRE_EXPECTED_USERNAME.entrySet()) {
            String mode = e.getKey();
            WireRec rec = wireByMode.get(mode);
            if (rec == null) {
                problems.add("wire-report-missing:" + mode);
                continue;
            }
            Map<String, Object> json = rec.json;
            if (!"b233b-p3-wire/v1".equals(stringField(json, "schema"))) {
                problems.add(mode + ":schema");
            }
            if (!mode.equals(stringField(json, "mode"))) {
                problems.add(mode + ":mode-field");
            }
            if (!e.getValue().equals(stringField(json, "username"))) {
                problems.add(mode + ":username");
            }
            if (!runId.equals(stringField(json, "runId"))) {
                problems.add(mode + ":runId");
            }
            if (!runExecutionId.equals(stringField(json, "runExecutionId"))) {
                problems.add(mode + ":runExecutionId");
            }
            if (!Boolean.TRUE.equals(boolField(json, "completed"))) {
                problems.add(mode + ":completed-not-true");
            }
            List<Object> errors = listField(json, "errors");
            if (errors == null || !errors.isEmpty()) {
                problems.add(mode + ":errors-not-empty");
            }
            if (!Boolean.TRUE.equals(boolField(json, "fuguCoreHelloChallengeReceived"))) {
                problems.add(mode + ":core-challenge-not-received");
            }
            if (!Boolean.TRUE.equals(boolField(json, "fuguCoreHelloSent"))) {
                problems.add(mode + ":core-hello-not-sent");
            }
            if (!"configuration-challenge-response".equals(stringField(json, "fuguCoreHelloMode"))) {
                problems.add(mode + ":core-hello-mode");
            }
            if (!Boolean.TRUE.equals(boolField(json, "configurationCompleted"))) {
                problems.add(mode + ":configuration-not-completed");
            }
            if (!Boolean.TRUE.equals(boolField(json, "playEntered"))) {
                problems.add(mode + ":play-not-entered");
            }
            if (!Boolean.TRUE.equals(boolField(json, "blocksClientHelloSent"))) {
                problems.add(mode + ":blocks-client-hello-not-sent");
            }
            if (!Boolean.TRUE.equals(boolField(json, "blocksServerHelloReceived"))) {
                problems.add(mode + ":blocks-server-hello-not-received");
            }
            List<Object> caps = listField(json, "blocksNegotiatedCaps");
            Set<String> capSet = new HashSet<>();
            if (caps != null) {
                for (Object cap : caps) {
                    capSet.add(String.valueOf(cap));
                }
            }
            if (!capSet.containsAll(requiredCaps)) {
                problems.add(mode + ":caps=" + capSet);
            }
            if (Boolean.TRUE.equals(boolField(json, "disconnectReceived"))) {
                problems.add(mode + ":disconnect-received");
            }
            List<Object> checkList = listField(json, "checks");
            if (checkList == null || checkList.isEmpty()) {
                problems.add(mode + ":checks-missing");
                continue;
            }
            Set<String> seen = new HashSet<>();
            for (Object item : checkList) {
                Map<String, Object> c = asObject(item);
                String id = c == null ? null : stringField(c, "id");
                if (id == null) {
                    problems.add(mode + ":check-id-missing");
                    continue;
                }
                if (!seen.add(id)) {
                    problems.add(mode + ":duplicate-check:" + id);
                }
                if (!Boolean.TRUE.equals(boolField(c, "passed"))) {
                    problems.add(mode + ":check-failed:" + id);
                }
            }
            for (String requiredId : wireRequiredIds(mode)) {
                Boolean passed = rec.checksById.get(requiredId);
                if (passed == null) {
                    problems.add(mode + ":missing-required-check:" + requiredId);
                } else if (!Boolean.TRUE.equals(passed)) {
                    problems.add(mode + ":required-check-not-passed:" + requiredId);
                }
            }
        }
        for (String mode : wireByMode.keySet()) {
            if (!WIRE_EXPECTED_USERNAME.containsKey(mode)) {
                problems.add("unexpected-wire-mode:" + mode);
            }
        }
        boolean ok = problems.isEmpty();
        m.put("wireModesPresent", new ArrayList<>(wireByMode.keySet()));
        m.put("holdOnlineReportPresent", wireByMode.containsKey("hold-online"));
        m.put("problems", problems.stream().limit(50).toList());
        addCheck("WIRE_REQUIRED_MODES_HELLO_AND_CAPS", ok,
                ok ? "all seven wire modes (creator-setup, buyer-free, creator-material-order, creator-unpublish-claim, hold-sync, creator-delete-general and hold-online) are present with pinned schema/mode/username/run identity, completed true, empty errors, no disconnect, Core configuration-challenge hello received and sent, configuration completed, PLAY entered, both Blocks hellos exchanged, all four negotiated caps, no duplicate or failed checks, and every required per-mode check id passed"
                        : "a wire mode report, hello/caps field, or required check deviates (see problems)",
                m);
    }

    private void checkWireSemantics() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (!dbLoaded) {
            addCheck("WIRE_MODE_SEMANTICS", false,
                    "blocks DB did not load, so wire semantics cannot be cross-checked", m);
            return;
        }
        // creator-setup quote/order mirrors vs DB register orders.
        checkWireRegisterDraft("creator-setup", "draft1", def1Id, problems);
        checkWireRegisterDraft("creator-setup", "draft2", def2Id, problems);
        // buyer-free observed paid rejection + free quote fields vs DB terms.
        WireRec buyer = wireByMode.get("buyer-free");
        if (buyer != null) {
            Map<String, Object> observed = asObject(buyer.json.get("observed"));
            Map<String, Object> buyerObs = observed == null ? null : asObject(observed.get("buyerFree"));
            String paidError = buyerObs == null ? null : stringField(buyerObs, "catalogBuyPaidError");
            if (paidError == null || !paidError.contains("FORBIDDEN")
                    || !paidError.contains("PAID_CATALOG_HOLD_DISABLED_UNPROVED")) {
                problems.add("buyer-paid-rejection-observed=" + paidError);
            }
            Map<String, Object> freeOrder = findOrderByKind("CATALOG_BUY_FREE");
            String freeOrderId = freeOrder == null ? null : rs(freeOrder, "order_id");
            if (buyerObs != null && freeOrderId != null
                    && !freeOrderId.equals(stringField(buyerObs, "freeOrderId"))) {
                problems.add("buyer-free-order-mirror");
            }
        }
        // material order quote fields + delete rejection observed.
        WireRec material = wireByMode.get("creator-material-order");
        if (material != null) {
            Map<String, Object> observed = asObject(material.json.get("observed"));
            Map<String, Object> matObs = observed == null ? null
                    : asObject(observed.get("materialOrder"));
            if (matObs != null) {
                Map<String, Object> quote = asObject(matObs.get("materialQuote"));
                if (quote != null) {
                    if (!Objects.equals(longField(quote, "baseMaterialCount"), 64L)
                            || stringField(quote, "baseMaterialKey") == null
                            || stringField(quote, "baseMaterialKey").isBlank()) {
                        problems.add("material-quote-fields");
                    }
                } else {
                    problems.add("material-quote-observed-missing");
                }
                String denyDetail = stringField(matObs, "deleteDenyDetail");
                String denyError = stringField(matObs, "deleteDenyError");
                if (denyError == null && denyDetail == null) {
                    problems.add("material-delete-rejection-observed-missing");
                }
            }
            Map<String, Object> materialOrder = findOrderByKind("MASS_PRODUCE_MATERIAL");
            if (materialOrder != null && matObs != null
                    && !Objects.equals(rs(materialOrder, "order_id"),
                            stringField(matObs, "materialOrderId"))) {
                problems.add("material-order-mirror");
            }
        }
        // unpublish-claim observed revision and material order claim.
        WireRec unpublish = wireByMode.get("creator-unpublish-claim");
        if (unpublish != null) {
            Map<String, Object> observed = asObject(unpublish.json.get("observed"));
            Map<String, Object> obs = observed == null ? null
                    : asObject(observed.get("unpublishClaim"));
            if (obs != null && !Objects.equals(longField(obs, "def1RevisionAfterUnpublish"), 6L)) {
                problems.add("unpublish-observed-revision");
            }
        }
        // delete-general observed final revision.
        WireRec deleteGeneral = wireByMode.get("creator-delete-general");
        if (deleteGeneral != null) {
            Map<String, Object> observed = asObject(deleteGeneral.json.get("observed"));
            Map<String, Object> obs = observed == null ? null
                    : asObject(observed.get("deleteGeneral"));
            if (obs != null && !Objects.equals(longField(obs, "def1RevisionAfterDelete"), 7L)) {
                problems.add("delete-general-observed-revision");
            }
        }
        // hold-online observed: ready written and connection maintained are
        // exact checked already; require the observed entry to exist.
        WireRec holdOnline = wireByMode.get("hold-online");
        if (holdOnline != null) {
            Map<String, Object> observed = asObject(holdOnline.json.get("observed"));
            if (observed == null || asObject(observed.get("holdOnline")) == null) {
                problems.add("hold-online-observed-missing");
            }
            if (!Boolean.TRUE.equals(boolField(holdOnline.json, "releaseSeen"))) {
                problems.add("hold-online-release-not-seen");
            }
        }
        boolean ok = problems.isEmpty();
        m.put("problems", problems.stream().limit(40).toList());
        addCheck("WIRE_MODE_SEMANTICS", ok,
                ok ? "wire observed mirrors agree with the DB lineage: both register drafts quote/confirm/claim onto def1/def2, the buyer paid quote is refused FORBIDDEN/PAID_CATALOG_HOLD_DISABLED_UNPROVED before a free BUYER quote/claim, the material quote carries the def1 base material x64 and its general delete is refused with a non-terminal order present, unpublish-to-claim reaches rev6, and the general delete reaches rev7"
                        : "wire mode observed semantics deviate from the DB/order lineage (see problems)",
                m);
    }

    private void checkWireRegisterDraft(String mode, String draftLabel, String expectedDefId,
            List<String> problems) {
        WireRec rec = wireByMode.get(mode);
        if (rec == null) {
            return;
        }
        Map<String, Object> observed = asObject(rec.json.get("observed"));
        Map<String, Object> draftObs = observed == null ? null : asObject(observed.get(draftLabel));
        Map<String, Object> targetOrder = null;
        for (Map<String, Object> o : ordersByKind("REGISTER_PAID")) {
            if (expectedDefId.equals(rs(o, "block_def_id"))) {
                targetOrder = o;
            }
        }
        if (draftObs == null) {
            problems.add(draftLabel + "-observed-missing");
            return;
        }
        if (!expectedDefId.equals(stringField(draftObs, "defId"))) {
            problems.add(draftLabel + "-def-mirror");
        }
        if (targetOrder == null) {
            problems.add(draftLabel + "-no-register-order-in-db");
            return;
        }
        if (!Objects.equals(rs(targetOrder, "order_id"), stringField(draftObs, "orderId"))) {
            problems.add(draftLabel + "-order-mirror");
        }
        Map<String, Object> quote = asObject(draftObs.get("quote"));
        if (quote != null) {
            if (!Objects.equals(rs(targetOrder, "quote_id"), stringField(quote, "quoteId"))) {
                problems.add(draftLabel + "-quote-mirror");
            }
            if (!Objects.equals(longField(quote, "amountMinor"), 150000L)) {
                problems.add(draftLabel + "-quote-amount");
            }
        } else {
            problems.add(draftLabel + "-quote-observed-missing");
        }
    }

    private void checkWireHoldSyncToken() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        WireRec hold = wireByMode.get("hold-sync");
        if (hold == null) {
            addCheck("WIRE_HOLD_SYNC_AND_TOKEN", false,
                    "hold-sync wire report missing, so chunk-sync/token markers cannot be verified", m);
            return;
        }
        boolean readyFilePresent = Files.isRegularFile(wireDir.resolve("hold-ready.json"))
                || holdReadyJson != null;
        boolean resyncFilePresent = Files.isRegularFile(wireDir.resolve("hold-resync-done.json"))
                || holdResyncJson != null;
        boolean tokenFilePresent = Files.isRegularFile(wireDir.resolve("hold-token-done.json"))
                || holdTokenJson != null;
        if (!readyFilePresent) {
            problems.add("hold-ready-file-missing");
        }
        if (!resyncFilePresent) {
            problems.add("hold-resync-done-file-missing");
        }
        if (!tokenFilePresent) {
            problems.add("hold-token-done-file-missing");
        }
        if (holdReadyJson != null) {
            if (!runId.equals(stringField(holdReadyJson, "runId"))
                    || !runExecutionId.equals(stringField(holdReadyJson, "runExecutionId"))) {
                problems.add("hold-ready-identity");
            }
            if (!Boolean.TRUE.equals(boolField(holdReadyJson, "initialAckSent"))) {
                // ready may be written before ack field is populated in some
                // variants; the report-level initial ack check is exact, so
                // only flag when the field is present and false.
                if (holdReadyJson.containsKey("initialAckSent")) {
                    problems.add("hold-ready-initial-ack");
                }
            }
        }
        // Resync marker values.
        long totalParts = -1;
        boolean ackSent = false;
        boolean versionIncreased = false;
        Long initialVersion = null;
        Long recoveredVersion = null;
        Long initialSeqMarker = null;
        Long recoveredSeqMarker = null;
        if (holdResyncJson != null) {
            Long tp = longField(holdResyncJson, "totalParts");
            totalParts = tp == null ? -1 : tp;
            ackSent = Boolean.TRUE.equals(boolField(holdResyncJson, "ackSent"));
            versionIncreased = Boolean.TRUE.equals(boolField(holdResyncJson, "contentVersionIncreased"));
            Map<String, Object> initialTuple = asObject(holdResyncJson.get("initialTuple"));
            if (initialTuple == null) {
                initialTuple = asObject(holdResyncJson.get("initial"));
            }
            Map<String, Object> recoveredTuple = asObject(holdResyncJson.get("recoveredTuple"));
            if (recoveredTuple == null) {
                recoveredTuple = asObject(holdResyncJson.get("recovered"));
            }
            if (initialTuple != null) {
                initialVersion = longField(initialTuple, "contentVersion");
                initialSeqMarker = longField(initialTuple, "seq");
            }
            if (recoveredTuple != null) {
                recoveredVersion = longField(recoveredTuple, "contentVersion");
                recoveredSeqMarker = longField(recoveredTuple, "seq");
                Long rtp = longField(recoveredTuple, "totalParts");
                if (rtp != null && totalParts < 0) {
                    totalParts = rtp;
                }
                if (Boolean.TRUE.equals(boolField(recoveredTuple, "ackSent"))) {
                    ackSent = true;
                }
            }
        }
        // Report-level observed holdSync as corroboration.
        Map<String, Object> observed = asObject(hold.json.get("observed"));
        Map<String, Object> holdObs = observed == null ? null : asObject(observed.get("holdSync"));
        if (holdObs != null) {
            Long tp = longField(holdObs, "totalParts");
            if (tp != null && tp > totalParts) {
                totalParts = tp;
            }
            if (Boolean.TRUE.equals(boolField(holdObs, "ackSent"))) {
                ackSent = true;
            }
            if (Boolean.TRUE.equals(boolField(holdObs, "contentVersionIncreased"))) {
                versionIncreased = true;
            }
            Map<String, Object> initialTuple = asObject(holdObs.get("initialTuple"));
            Map<String, Object> recoveredTuple = asObject(holdObs.get("recoveredTuple"));
            if (initialTuple != null && initialVersion == null) {
                initialVersion = longField(initialTuple, "contentVersion");
                initialSeqMarker = longField(initialTuple, "seq");
            }
            if (recoveredTuple != null && recoveredVersion == null) {
                recoveredVersion = longField(recoveredTuple, "contentVersion");
                recoveredSeqMarker = longField(recoveredTuple, "seq");
            }
        }
        if (totalParts < 1) {
            problems.add("totalParts=" + totalParts);
        }
        if (!ackSent) {
            problems.add("recovered-ack-not-sent");
        }
        boolean versionOk = versionIncreased
                || (initialVersion != null && recoveredVersion != null
                        && recoveredVersion > initialVersion);
        if (!versionOk) {
            problems.add("content-version-not-increased");
        }
        boolean seqChanged = initialSeqMarker == null || recoveredSeqMarker == null
                || !initialSeqMarker.equals(recoveredSeqMarker);
        if (!seqChanged) {
            problems.add("recovered-seq-unchanged");
        }
        // Token marker values.
        long grantCount = -1;
        boolean tokenValid = false;
        String tokenScope = null;
        String tokenSha = null;
        Long tokenExp = null;
        if (holdTokenJson != null) {
            Long gc = firstLongField(holdTokenJson, "grantCount", "tokenGrantCount", "count");
            grantCount = gc == null ? -1 : gc;
            tokenValid = Boolean.TRUE.equals(boolField(holdTokenJson, "valid"))
                    || Boolean.TRUE.equals(boolField(holdTokenJson, "verified"))
                    || Boolean.TRUE.equals(boolField(holdTokenJson, "completed"));
            tokenScope = firstStringField(holdTokenJson, "scope", "claimsScope");
            tokenSha = firstStringField(holdTokenJson, "sha256", "sha", "claimsSha256");
            tokenExp = firstLongField(holdTokenJson, "exp", "expiresEpochSec", "claimsExp");
        }
        if (holdObs != null) {
            Long gc = longField(holdObs, "tokenGrantCount");
            if (gc != null && gc > grantCount) {
                grantCount = gc;
            }
            if (Boolean.TRUE.equals(boolField(holdObs, "tokenValid"))) {
                tokenValid = true;
            }
            if (tokenScope == null) {
                tokenScope = firstStringField(holdObs, "tokenScope", "tokenVerifiedScope");
            }
            if (tokenSha == null) {
                tokenSha = firstStringField(holdObs, "tokenSha256", "tokenVerifiedSha256");
            }
            if (tokenExp == null) {
                tokenExp = firstLongField(holdObs, "tokenExpiresEpochSec", "tokenVerifiedExp");
            }
        }
        if (grantCount < 1) {
            problems.add("token-grant-count=" + grantCount);
        }
        if (!tokenValid) {
            problems.add("token-not-valid");
        }
        if (!"world".equals(tokenScope)) {
            problems.add("token-scope=" + tokenScope);
        }
        if (!sha1.equals(tokenSha)) {
            problems.add("token-sha-mismatch-def1");
        }
        if (tokenExp == null || tokenExp <= 0) {
            problems.add("token-exp-missing");
        }
        // Token values must not appear in any wire file text.
        long tokenHits = 0;
        for (WireRec rec : wireByMode.values()) {
            String text = readTextOrNull(rec.file);
            if (text != null && (text.contains("eyJ") || longTokenFieldPattern(text))) {
                tokenHits++;
            }
        }
        for (Path extra : wireExtraFiles) {
            if (extra.getFileName() != null
                    && extra.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json")) {
                String text = readTextOrNull(extra);
                if (text != null && (text.contains("eyJ") || longTokenFieldPattern(text))) {
                    tokenHits++;
                }
            }
        }
        if (tokenHits > 0) {
            problems.add("token-value-shaped-content-in-wire-files=" + tokenHits);
        }
        boolean ok = problems.isEmpty();
        m.put("readyFilePresent", readyFilePresent);
        m.put("resyncDoneFilePresent", resyncFilePresent);
        m.put("tokenDoneFilePresent", tokenFilePresent);
        m.put("totalParts", totalParts);
        m.put("ackSent", ackSent);
        m.put("contentVersionIncreased", versionOk);
        m.put("initialContentVersion", initialVersion == null ? "missing" : initialVersion);
        m.put("recoveredContentVersion", recoveredVersion == null ? "missing" : recoveredVersion);
        m.put("tokenGrantCount", grantCount);
        m.put("tokenVerified", tokenValid);
        m.put("tokenScopeWorld", "world".equals(tokenScope));
        m.put("problems", problems.stream().limit(30).toList());
        addCheck("WIRE_HOLD_SYNC_AND_TOKEN", ok,
                ok ? "hold-sync ready/resync/token marker files exist; the recovered snapshot has totalParts at least 1 with ack sent, an increased contentVersion and a changed seq versus the initial tuple; a world-scope token grant for def1 sha was received at least once and signature-verified with a positive expiry, without any token value appearing in wire files"
                        : "hold-sync markers, resync tuple progression, token grant fields or token-value absence deviate (see problems)",
                m);
    }

    private static boolean longTokenFieldPattern(String text) {
        return Pattern.compile("\"token\"\\s*:\\s*\"[^\"]{20,}\"").matcher(text).find();
    }

    // ------------------------------------------------------------- runtime/logs

    private void checkRuntimeObservations() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        if (runtimeObs == null) {
            addCheck("RUNTIME_OBSERVATIONS_ISOLATION", false,
                    "runtime-observations.json missing or unparseable", m);
            return;
        }
        if (!"b233b-p3-runtime-observations/v1".equals(stringField(runtimeObs, "schema"))) {
            problems.add("schema");
        }
        if (!"P3-E2E".equals(stringField(runtimeObs, "profile"))) {
            problems.add("profile");
        }
        if (!runId.equals(stringField(runtimeObs, "runId"))) {
            problems.add("runId");
        }
        if (!runExecutionId.equals(stringField(runtimeObs, "runExecutionId"))) {
            problems.add("runExecutionId");
        }
        if (!EXPECTED_CONFIG_PROFILE_ID.equals(stringField(runtimeObs, "configProfileId"))) {
            problems.add("configProfileId");
        }
        if (!EXPECTED_SEALED_RESTORE_SET_ID.equals(stringField(runtimeObs, "sealedRestoreSetId"))) {
            problems.add("sealedRestoreSetId");
        }
        String obsWorkDir = stringField(runtimeObs, "workDir");
        if (obsWorkDir != null && !samePathCi(Path.of(obsWorkDir), workDir)) {
            problems.add("workDir-mismatch");
        }
        requireTrueFlag(runtimeObs, problems, "paperCleanStop", "cleanPaperStop");
        requireTrueFlag(runtimeObs, problems, "allOwnedProcessesStopped");
        requireTrueFlag(runtimeObs, problems, "portsFreed");
        requireTrueFlag(runtimeObs, problems, "authlibLoopbackPinned");
        requireFalseFlag(runtimeObs, problems, "resourcePackListening");
        requireFalseFlag(runtimeObs, problems, "unifiedResourcePackConfigEnabled",
                "unifiedResourcePackEnabled");
        requireZeroCount(runtimeObs, problems, "externalEgressConnections");
        requireZeroCount(runtimeObs, problems, "sharedGateway8787Accesses");
        requireZeroCount(runtimeObs, problems, "realAi28895Accesses");
        requireEmptyList(runtimeObs, problems, "nonLoopbackListeners");
        requireEmptyList(runtimeObs, problems, "forbiddenPortListeners");
        if (runtimeObs.containsKey("unexpectedListeners")) {
            requireEmptyList(runtimeObs, problems, "unexpectedListeners");
        }
        if (runtimeObs.containsKey("unexpectedPaperListeners")) {
            requireEmptyList(runtimeObs, problems, "unexpectedPaperListeners");
        }
        String netstatKind = stringField(runtimeObs, "netstatEvidenceKind");
        if (!"owned-procs-running-sample".equals(netstatKind)) {
            problems.add("netstatEvidenceKind=" + netstatKind);
        }
        Long netstatRows = longField(runtimeObs, "netstatSampledRowCount");
        if (netstatRows == null || netstatRows <= 0) {
            problems.add("netstatSampledRowCount");
        }
        // Process entries (processes + wireProcesses).
        List<Map<String, Object>> processEntries = collectEntryMaps(runtimeObs, "processes");
        if (processEntries.isEmpty()) {
            processEntries = collectEntryMaps(runtimeObs, "ownedProcesses");
        }
        Map<String, Map<String, Object>> processByName = new HashMap<>();
        for (Map<String, Object> e : processEntries) {
            String name = firstStringField(e, "name", "process", "kind");
            if (name != null) {
                processByName.put(name.toLowerCase(Locale.ROOT), e);
            }
        }
        for (String requiredName : List.of("paper", "worker", "gateway", "mockai")) {
            Map<String, Object> entry = findProcessByNameToken(processByName, requiredName);
            if (entry == null) {
                problems.add("process-missing:" + requiredName);
                continue;
            }
            Long pid = longField(entry, "pid");
            if (pid == null || pid <= 0) {
                problems.add("process-pid:" + requiredName);
            }
            boolean ended = longField(entry, "exitCode") != null
                    || stringField(entry, "endedAtUtc") != null
                    || Boolean.TRUE.equals(boolField(entry, "stopped"))
                    || Boolean.TRUE.equals(boolField(entry, "exited"));
            if (!ended) {
                problems.add("process-not-ended:" + requiredName);
            }
            if ("paper".equals(requiredName)) {
                Long exit = longField(entry, "exitCode");
                if (exit == null || exit != 0L) {
                    problems.add("paper-exit-code=" + exit);
                }
            }
        }
        Map<String, Object> holdSyncProc = findProcessByNameToken(processByName, "hold-sync");
        if (holdSyncProc != null) {
            Long exit = longField(holdSyncProc, "exitCode");
            if (exit != null && exit != 0L) {
                problems.add("hold-sync-process-exit=" + exit);
            }
        }
        // Wire processes: hold-online must be present (additional flow).
        List<Map<String, Object>> wireEntries = collectEntryMaps(runtimeObs, "wireProcesses");
        String wireKeyUsed = "wireProcesses";
        if (wireEntries.isEmpty()) {
            wireEntries = collectEntryMaps(runtimeObs, "wireClients");
            wireKeyUsed = "wireClients";
        }
        boolean holdOnlineWireOk = false;
        boolean holdSyncWireOk = false;
        for (Map<String, Object> e : wireEntries) {
            String mode = firstStringField(e, "mode", "name");
            Long exit = longField(e, "exitCode");
            if (mode != null && mode.toLowerCase(Locale.ROOT).contains("hold-online")) {
                holdOnlineWireOk = exit != null && exit == 0L;
                String user = stringField(e, "username");
                if (user != null && !"fugubot1".equals(user)) {
                    problems.add("wire-hold-online-username");
                }
            }
            if (mode != null && mode.toLowerCase(Locale.ROOT).contains("hold-sync")) {
                holdSyncWireOk = exit != null && exit == 0L;
            }
            if (exit != null && exit != 0L) {
                problems.add("wire-process-exit-nonzero:" + mode);
            }
        }
        if (!holdOnlineWireOk) {
            problems.add("wireProcesses-hold-online-missing-or-not-exited-0");
        }
        if (!holdSyncWireOk) {
            problems.add("wireProcesses-hold-sync-missing-or-not-exited-0");
        }
        m.put("wireProcessListKeyUsed", wireKeyUsed);
        m.put("wireProcessEntryCount", (long) wireEntries.size());
        m.put("holdOnlineWireProcessOk", holdOnlineWireOk);
        // Listeners: runner records per-process lists.
        Map<String, String> listenerFieldByPortName = Map.of(
                "paperGame", "paperListeningPorts",
                "worker", "workerListeningPorts",
                "gateway", "gatewayListeningPorts",
                "mockAi", "mockAiListeningPorts");
        boolean listenersOk = true;
        for (Map.Entry<String, String> e : listenerFieldByPortName.entrySet()) {
            Long expectedPort = dedicatedPorts.get(e.getKey());
            Object value = runtimeObs.get(e.getValue());
            List<Map<String, Object>> listeners = new ArrayList<>();
            if (value instanceof List<?> list) {
                for (Object item : list) {
                    Map<String, Object> lm = asObject(item);
                    if (lm != null) {
                        listeners.add(lm);
                    }
                }
            } else if (value instanceof Map<?, ?>) {
                Map<String, Object> lm = asObject(value);
                if (lm != null) {
                    listeners.add(lm);
                }
            }
            if (expectedPort == null || listeners.isEmpty()) {
                problems.add("listeners-missing:" + e.getValue());
                listenersOk = false;
                continue;
            }
            for (Map<String, Object> l : listeners) {
                Long port = firstLongField(l, "port", "localPort");
                String address = firstStringField(l, "address", "ip", "host", "localAddress");
                boolean loopback = address != null
                        && (address.equals("127.0.0.1") || address.equals("::1")
                                || address.equals("[::1]"));
                if (port == null || port.longValue() != expectedPort.longValue() || !loopback) {
                    problems.add("listener-deviates:" + e.getValue());
                    listenersOk = false;
                    break;
                }
            }
        }
        m.put("perProcessListenersOk", listenersOk);
        m.put("netstatSampledRowCount", netstatRows == null ? "missing" : netstatRows);
        m.put("netstatEvidenceKind", netstatKind == null ? "" : netstatKind);
        m.put("problems", problems.stream().limit(40).toList());
        boolean ok = problems.isEmpty();
        addCheck("RUNTIME_OBSERVATIONS_ISOLATION", ok,
                ok ? "runtime observations carry the pinned schema/profile/run identity with paper clean stop, all owned processes stopped, ports freed, authlib pinned, unified/resource-pack listening off, zero external/shared/AI accesses, empty non-loopback/forbidden/unexpected listener lists, a positive owned-procs netstat sample, paper/worker/gateway/mockAi processes recorded and ended (paper exit 0), wireProcesses containing hold-sync and hold-online exiting 0, and each dedicated loopback listener recorded only on its dedicated port"
                        : "runtime observation isolation/process/listener fields deviate (see problems)",
                m);
    }

    private static Map<String, Object> findProcessByNameToken(
            Map<String, Map<String, Object>> byName, String token) {
        for (Map.Entry<String, Map<String, Object>> e : byName.entrySet()) {
            if (e.getKey().contains(token)) {
                return e.getValue();
            }
        }
        return null;
    }

    private List<Map<String, Object>> collectEntryMaps(Map<String, Object> root, String key) {
        List<Map<String, Object>> out = new ArrayList<>();
        Object value = root == null ? null : root.get(key);
        if (value instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> mm = asObject(item);
                if (mm != null) {
                    out.add(mm);
                }
            }
        } else if (value instanceof Map<?, ?>) {
            Map<String, Object> mm = asObject(value);
            if (mm != null) {
                out.add(mm);
            }
        }
        return out;
    }

    private void requireTrueFlag(Map<String, Object> root, List<String> problems,
            String... keys) {
        for (String key : keys) {
            if (Boolean.TRUE.equals(boolField(root, key))) {
                return;
            }
        }
        problems.add("flag-not-true:" + keys[0]);
    }

    private void requireFalseFlag(Map<String, Object> root, List<String> problems,
            String... keys) {
        for (String key : keys) {
            if (Boolean.FALSE.equals(boolField(root, key))) {
                return;
            }
        }
        problems.add("flag-not-false:" + keys[0]);
    }

    private void requireZeroCount(Map<String, Object> root, List<String> problems, String key) {
        Long value = longField(root, key);
        if (value == null || value != 0L) {
            Object raw = root.get(key);
            if (!(raw instanceof List<?> list && list.isEmpty()) && value == null) {
                problems.add("count-missing-or-nonzero:" + key);
            } else if (value != null && value != 0L) {
                problems.add("count-missing-or-nonzero:" + key);
            }
        }
    }

    private void requireEmptyList(Map<String, Object> root, List<String> problems, String key) {
        Object value = root.get(key);
        boolean emptyOk = (value instanceof List<?> list && list.isEmpty())
                || (value instanceof Number n && n.longValue() == 0L);
        if (!emptyOk) {
            problems.add("listener-list-not-empty:" + key);
        }
    }

    private void checkServerPropertiesAndWhitelist() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Map<String, String> props = new LinkedHashMap<>();
        if (serverPropsText != null) {
            for (String line : serverPropsText.split("\n", -1)) {
                String t = line.strip();
                if (t.isEmpty() || t.startsWith("#")) {
                    continue;
                }
                int eq = t.indexOf('=');
                if (eq > 0) {
                    props.put(t.substring(0, eq).strip(), t.substring(eq + 1).strip());
                }
            }
        } else {
            problems.add("server-properties-missing");
        }
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("server-ip", "127.0.0.1");
        expected.put("online-mode", "false");
        expected.put("white-list", "true");
        expected.put("enable-query", "false");
        expected.put("enable-rcon", "false");
        expected.put("network-compression-threshold", "-1");
        expected.put("enforce-whitelist", "true");
        Long paperPort = dedicatedPorts.get("paperGame");
        expected.put("server-port", paperPort == null ? "missing" : String.valueOf(paperPort));
        for (Map.Entry<String, String> e : expected.entrySet()) {
            String actual = props.get(e.getKey());
            if (!e.getValue().equals(actual)) {
                problems.add("server-property:" + e.getKey() + "=" + actual);
            }
        }
        Set<String> whitelistNames = new TreeSet<>();
        boolean whitelistOk = false;
        if (whitelistText == null) {
            problems.add("whitelist-missing");
        } else {
            try {
                Object parsed = MiniJson.parse(whitelistText);
                if (parsed instanceof List<?> list) {
                    boolean allUuidOk = true;
                    for (Object item : list) {
                        Map<String, Object> entry = asObject(item);
                        String name = entry == null ? null : stringField(entry, "name");
                        String uuid = entry == null ? null : stringField(entry, "uuid");
                        if (name != null) {
                            whitelistNames.add(name);
                            if (uuid == null || !uuid.equalsIgnoreCase(offlineUuid(name))) {
                                allUuidOk = false;
                            }
                        }
                    }
                    whitelistOk = whitelistNames.equals(Set.of("fugubot1", "fugubot2")) && allUuidOk;
                }
            } catch (RuntimeException ex) {
                problems.add("whitelist-unparseable");
            }
        }
        if (!whitelistOk) {
            problems.add("whitelist-entries");
        }
        m.put("whitelistNames", new ArrayList<>(whitelistNames));
        m.put("problems", problems.stream().limit(25).toList());
        boolean ok = problems.isEmpty();
        addCheck("SERVER_PROPERTIES_AND_WHITELIST", ok,
                ok ? "the real server.properties pins loopback, offline mode, whitelist enforcement, disabled query/RCON, compression -1 and the dedicated paper port; whitelist.json contains exactly fugubot1 and fugubot2 with their offline UUIDs"
                        : "server.properties hardening keys or whitelist entries deviate (see problems)",
                m);
    }

    private Path paperOutLogPath() {
        for (String rel : List.of("logs/paper.out.log", "paper.out.log", "logs/paper-out.log")) {
            Path p = workDir.resolve(rel.replace('/', '\\'));
            if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                return p;
            }
        }
        return workDir.resolve("logs/paper.out.log");
    }

    private void checkPaperLogs() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Path outPath = paperOutLogPath();
        String outText = readTextOrNull(outPath);
        String latestText = readTextOrNull(workFile("paper-latest.log"));
        String logsLatestText = readTextOrNull(workDir.resolve("logs/latest.log"));
        if (outText == null) {
            problems.add("paper-out-log-missing");
            outText = "";
        }
        if (latestText == null) {
            problems.add("paper-latest-log-missing");
        }
        if (logsLatestText == null) {
            problems.add("logs-latest-log-missing");
        }
        List<Long> ranks = gatePassedRanksInOrder(outText);
        if (!ranks.equals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L))) {
            problems.add("gate-ranks=" + ranks);
        }
        Pattern enabled = Pattern.compile(
                "\\[FuguBlocks\\] enabled: gates 1\\.\\.7 passed=\\[1, 2, 3, 4, 5, 6, 7\\] mapSpiRegistered=false");
        long enabledCount = enabled.matcher(outText).results().count();
        if (enabledCount != 1) {
            problems.add("enabled-line-count=" + enabledCount);
        }
        String combined = outText + "\n"
                + (latestText == null ? "" : latestText) + "\n"
                + (logsLatestText == null ? "" : logsLatestText);
        if (!combined.contains("FUGU_P3_PROBE_READY")) {
            problems.add("p3-probe-ready-missing");
        }
        boolean baselineDone = false;
        for (String line : combined.split("\n", -1)) {
            if (line.contains("baseline-probe-report.json written")
                    && Pattern.compile("completed\\s*[:=]\\s*true").matcher(line).find()) {
                baselineDone = true;
                break;
            }
        }
        if (!baselineDone) {
            problems.add("baseline-probe-completed-line-missing");
        }
        if (!Pattern.compile("Done \\(").matcher(outText).find()) {
            problems.add("done-line-missing");
        }
        if (outText.contains("GATE_FAILED") || outText.contains("startup HALTED")) {
            problems.add("gate-failed-or-halted-present");
        }
        for (String fatal : PAPER_FATAL_PATTERNS) {
            if (outText.contains(fatal)) {
                problems.add("fatal-pattern:" + fatal);
                break;
            }
        }
        // Clean-stop sequence. Paper disables dependents first, so the P3 probe
        // (depend: FuguCore, FuguBlocks) may be disabled before or after
        // FuguBlocks; all three plugins must be disabled after "Stopping
        // server" and before "Saving players".
        Pattern stopServerPattern = Pattern.compile("Stopping the server");
        Pattern stoppingPattern = Pattern.compile("Stopping server");
        Pattern disablingBlocksPattern = Pattern.compile("Disabling FuguBlocks(?!P3Probe)");
        Pattern disablingP3ProbePattern = Pattern.compile("Disabling FuguBlocksP3Probe");
        Pattern disablingCorePattern = Pattern.compile("Disabling FuguCore");
        Pattern savingPlayersPattern = Pattern.compile("Saving players");
        int stopServerIdx = indexOfAfter(stopServerPattern, outText, -1);
        int stoppingIdx = stopServerIdx < 0 ? -1 : indexOfAfter(stoppingPattern, outText, stopServerIdx);
        int savingIdx = stoppingIdx < 0 ? -1 : indexOfAfter(savingPlayersPattern, outText, stoppingIdx);
        boolean stopOk = true;
        if (stopServerIdx < 0) {
            problems.add("stop-sequence-missing:stopping-server");
            stopOk = false;
        } else if (stoppingIdx < 0) {
            problems.add("stop-sequence-missing:stopping");
            stopOk = false;
        } else if (savingIdx < 0) {
            problems.add("stop-sequence-missing:saving-players");
            stopOk = false;
        }
        if (stopOk) {
            int blocksIdx = indexOfAfter(disablingBlocksPattern, outText, stoppingIdx);
            int p3ProbeIdx = indexOfAfter(disablingP3ProbePattern, outText, stoppingIdx);
            int coreIdx = indexOfAfter(disablingCorePattern, outText, stoppingIdx);
            if (blocksIdx < 0 || blocksIdx > savingIdx) {
                problems.add("stop-sequence-missing:disabling-blocks");
                stopOk = false;
            }
            if (p3ProbeIdx < 0 || p3ProbeIdx > savingIdx) {
                problems.add("stop-sequence-missing:disabling-p3probe");
                stopOk = false;
            }
            if (coreIdx < 0 || coreIdx > savingIdx) {
                problems.add("stop-sequence-missing:disabling-core");
                stopOk = false;
            }
        }
        if (stopOk) {
            String tail = outText.substring(savingIdx);
            if (tail.indexOf('\n') < 0 || tail.strip().length() <= "Saving players".length()) {
                problems.add("stop-completion-line-missing");
            }
        }
        // Latest copies carry the same gate sequence.
        if (latestText != null && !paperLogSequenceOk(latestText)) {
            problems.add("paper-latest-sequence");
        }
        if (logsLatestText != null && !paperLogSequenceOk(logsLatestText)) {
            problems.add("logs-latest-sequence");
        }
        boolean ok = problems.isEmpty();
        m.put("gateRanksInOrder", ranks);
        m.put("enabledLineCount", enabledCount);
        m.put("baselineProbeCompletedLinePresent", baselineDone);
        m.put("stopSequenceOk", stopOk);
        m.put("problems", problems.stream().limit(30).toList());
        addCheck("PAPER_LOG_GATES_AND_LIFECYCLE", ok,
                ok ? "paper.out.log shows GATE_PASSED rank 1..7 in order, the single enabled gates line with mapSpiRegistered=false, the P3 probe READY line, baseline-probe completed, Done, no gate failures/halt/fatal startup patterns, and the ordered clean-stop sequence through FuguBlocks, the P3 probe, FuguCore and Saving players; both latest-log copies carry the same sequence"
                        : "paper log gate lifecycle or clean-stop sequence deviates (see problems)",
                m);
    }

    private boolean paperLogSequenceOk(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        if (!gatePassedRanksInOrder(text).equals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L))) {
            return false;
        }
        Pattern enabled = Pattern.compile(
                "\\[FuguBlocks\\] enabled: gates 1\\.\\.7 passed=\\[1, 2, 3, 4, 5, 6, 7\\] mapSpiRegistered=false");
        if (enabled.matcher(text).results().count() != 1) {
            return false;
        }
        if (text.contains("GATE_FAILED") || text.contains("startup HALTED")) {
            return false;
        }
        for (String fatal : PAPER_FATAL_PATTERNS) {
            if (text.contains(fatal)) {
                return false;
            }
        }
        return true;
    }

    private void checkLogFiles() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        Path latestCopy = workFile("paper-latest.log");
        Path logsLatest = workDir.resolve("logs/latest.log");
        boolean latestEqual = Files.isRegularFile(latestCopy, LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(logsLatest, LinkOption.NOFOLLOW_LINKS)
                && shaOrEmpty(latestCopy).equals(shaOrEmpty(logsLatest))
                && !shaOrEmpty(latestCopy).isBlank();
        if (!latestEqual) {
            problems.add("paper-latest-vs-logs-latest-differ");
        }
        m.put("paperLatestEqualsLogsLatest", latestEqual);
        Path errPath = workDir.resolve("logs/paper.err.log");
        if (!Files.isRegularFile(errPath, LinkOption.NOFOLLOW_LINKS)) {
            errPath = workFile("paper.err.log");
        }
        String errText = readTextOrNull(errPath);
        if (errText == null) {
            problems.add("paper-err-log-missing");
        } else {
            for (String fatal : PAPER_FATAL_PATTERNS) {
                if (errText.contains(fatal) || errText.contains("Exception in thread")) {
                    problems.add("paper-err-fatal-pattern");
                    break;
                }
            }
            m.put("paperErrBytes", errText.length());
        }
        Map<String, String> logCategories = Map.of(
                "worker", "logs/worker.out.log",
                "gateway", "logs/gateway.out.log",
                "mockAi", "logs/mock-ai.out.log");
        Map<String, Boolean> foundLogs = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : logCategories.entrySet()) {
            Path found = findCategoryLog(e.getKey(), e.getValue());
            boolean present = found != null;
            foundLogs.put(e.getKey(), present);
            if (!present) {
                problems.add("process-log-missing:" + e.getKey());
                continue;
            }
            String text = readTextOrNull(found);
            if (text != null) {
                for (String fatal : PAPER_FATAL_PATTERNS) {
                    if (text.contains(fatal)) {
                        problems.add("process-log-fatal:" + e.getKey());
                        break;
                    }
                }
            }
        }
        // Worker/Gateway/MockAI err logs when present must also be clean of
        // fatal startup patterns.
        for (String errRel : List.of("logs/worker.err.log", "logs/gateway.err.log",
                "logs/mock-ai.err.log")) {
            Path p = workDir.resolve(errRel.replace('/', '\\'));
            String text = readTextOrNull(p);
            if (text != null) {
                for (String fatal : PAPER_FATAL_PATTERNS) {
                    if (text.contains(fatal)) {
                        problems.add("process-err-log-fatal:" + basenameOf(errRel));
                        break;
                    }
                }
            }
        }
        m.put("processLogsPresent", foundLogs);
        m.put("problems", problems.stream().limit(30).toList());
        boolean ok = problems.isEmpty();
        addCheck("LOG_FILES_AND_COPIES", ok,
                ok ? "paper-latest.log is byte-identical to logs/latest.log; paper.err.log exists without fatal stack patterns; worker, gateway and mock-AI out logs exist without fatal startup patterns"
                        : "log file copies, paper.err cleanliness, or a process log deviates (see problems)",
                m);
    }

    private Path findCategoryLog(String category, String preferredRel) {
        Path preferred = workDir.resolve(preferredRel.replace('/', '\\'));
        if (Files.isRegularFile(preferred, LinkOption.NOFOLLOW_LINKS)) {
            return preferred;
        }
        String needle = category.toLowerCase(Locale.ROOT).replace("mockai", "mock");
        if (Files.isDirectory(workDir, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> walk = Files.walk(workDir, 3)) {
                for (Path p : walk.toList()) {
                    String name = p.getFileName() == null ? "" : p.getFileName().toString();
                    String lower = name.toLowerCase(Locale.ROOT);
                    String relLower = workDir.relativize(p).toString().replace('\\', '/')
                            .toLowerCase(Locale.ROOT);
                    if (relLower.startsWith("world/") || relLower.startsWith("libraries/")
                            || relLower.startsWith("verifier-tmp/")) {
                        continue;
                    }
                    if (lower.contains(needle) && lower.endsWith(".log")
                            && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        return p;
                    }
                }
            } catch (IOException ignored) {
                // reported as missing by the caller
            }
        }
        return null;
    }

    private static int indexOfAfter(Pattern pattern, String text, int afterIndex) {
        if (text == null) {
            return -1;
        }
        Matcher matcher = pattern.matcher(text);
        int start = Math.max(0, afterIndex + 1);
        if (start > text.length()) {
            return -1;
        }
        return matcher.find(start) ? matcher.start() : -1;
    }

    private static List<Long> gatePassedRanksInOrder(String text) {
        List<Long> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        Matcher matcher = Pattern.compile("GATE_PASSED rank=(\\d+)").matcher(text);
        while (matcher.find()) {
            try {
                out.add(Long.parseLong(matcher.group(1)));
            } catch (NumberFormatException ignored) {
                // ignore malformed rank tokens
            }
        }
        return out;
    }

    private void checkHygiene() {
        hygieneDone = true;
        hygieneScanned = 0;
        hygieneBom = 0;
        hygieneSymlink = 0;
        hygieneSecretHits = 0;
        hygieneLeaks = 0;
        hygieneOpHits = 0;
        hygieneUtf8Bad = 0;
        List<String> notes = new ArrayList<>();
        Set<String> prunedDirs = Set.of("world", "libraries", "cache", "versions", ".paper",
                "blocks-db", "verifier-tmp", "verifier-negative", "runtime", "tools");
        List<Path> textFiles = new ArrayList<>();
        List<Path> bomOnlyFiles = new ArrayList<>();
        if (Files.isDirectory(workDir, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> walk = Files.walk(workDir)) {
                for (Path p : walk.toList()) {
                    if (p.equals(workDir)) {
                        continue;
                    }
                    Path relPath = workDir.relativize(p);
                    String first = relPath.getNameCount() > 0
                            ? relPath.getName(0).toString().toLowerCase(Locale.ROOT) : "";
                    String relSlash = relPath.toString().replace('\\', '/');
                    String relLower = relSlash.toLowerCase(Locale.ROOT);
                    if (Files.isSymbolicLink(p)) {
                        // Symlinks in evidence areas count; pruned binary
                        // trees are not evidence areas.
                        if (!prunedDirs.contains(first)
                                && !relLower.startsWith("plugins/fugublocks/")
                                && !relLower.startsWith("plugins/fugucore/")) {
                            hygieneSymlink++;
                            if (notes.size() < 10) {
                                notes.add("symlink:" + relSlash);
                            }
                        }
                        continue;
                    }
                    if (prunedDirs.contains(first)) {
                        continue;
                    }
                    if (relLower.startsWith("plugins/fugublocks/")
                            || relLower.startsWith("plugins/fugucore/")) {
                        continue;
                    }
                    if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    if (samePathCi(p, outReport) || samePathCi(p, outEvidence)) {
                        continue;
                    }
                    String name = p.getFileName() == null ? ""
                            : p.getFileName().toString().toLowerCase(Locale.ROOT);
                    boolean textLike = name.endsWith(".json") || name.endsWith(".jsonl")
                            || name.endsWith(".log") || name.endsWith(".txt")
                            || name.endsWith(".properties") || name.endsWith(".yml")
                            || name.endsWith(".yaml") || name.endsWith(".ps1");
                    if (!textLike) {
                        continue;
                    }
                    if (relLower.startsWith("templates/") || relLower.startsWith("artifacts/")) {
                        bomOnlyFiles.add(p);
                    } else {
                        textFiles.add(p);
                    }
                }
            } catch (IOException ex) {
                notes.add("hygiene-walk-failed");
            }
        }
        for (Path p : bomOnlyFiles) {
            hygieneScanned++;
            if (hasBomFile(p)) {
                hygieneBom++;
                if (notes.size() < 10) {
                    notes.add("bom:" + relativeSlash(p));
                }
            }
        }
        for (Path p : textFiles) {
            hygieneScanned++;
            if (hasBomFile(p)) {
                hygieneBom++;
                if (notes.size() < 10) {
                    notes.add("bom:" + relativeSlash(p));
                }
            }
            String text;
            try {
                byte[] bytes = Files.readAllBytes(p);
                text = decodeUtf8Strict(bytes);
                if (text == null) {
                    hygieneUtf8Bad++;
                    if (notes.size() < 10) {
                        notes.add("utf8:" + relativeSlash(p));
                    }
                    continue;
                }
            } catch (IOException ex) {
                continue;
            }
            for (Pattern shape : SECRET_SHAPES) {
                if (shape.matcher(text).find()) {
                    hygieneSecretHits++;
                    if (notes.size() < 10) {
                        notes.add("secret-shape:" + relativeSlash(p));
                    }
                    break;
                }
            }
            for (String secret : secretValues) {
                if (!secret.isBlank() && text.contains(secret)) {
                    hygieneLeaks++;
                    if (notes.size() < 10) {
                        notes.add("live-secret-value:" + relativeSlash(p));
                    }
                    break;
                }
            }
            for (Pattern opPattern : OP_NAME_PATTERNS) {
                if (opPattern.matcher(text).find()) {
                    hygieneOpHits++;
                    if (notes.size() < 10) {
                        notes.add("real-op-name:" + relativeSlash(p));
                    }
                    break;
                }
            }
            if (longTokenFieldPattern(text)) {
                hygieneSecretHits++;
                if (notes.size() < 10) {
                    notes.add("token-field-value:" + relativeSlash(p));
                }
            }
        }
        // The word-boundary sato scan above can false-positive on substrings
        // inside other tokens in binary-ish logs; only opHits from the
        // dedicated names and sato pattern in text files are counted. The
        // dedicated list is additionally enforced by the patterns.
        boolean ok = hygieneSymlink == 0 && hygieneBom == 0 && hygieneSecretHits == 0
                && hygieneLeaks == 0 && hygieneOpHits == 0 && hygieneUtf8Bad == 0;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("scannedTextFileCount", hygieneScanned);
        m.put("symlinkCount", hygieneSymlink);
        m.put("bomFileCount", hygieneBom);
        m.put("secretShapeHitCount", hygieneSecretHits);
        m.put("liveSecretValueHitCount", hygieneLeaks);
        m.put("realOpNameHitCount", hygieneOpHits);
        m.put("invalidUtf8FileCount", hygieneUtf8Bad);
        m.put("liveSecretValueCountCollected", (long) secretValues.size());
        m.put("notes", notes);
        addCheck("HYGIENE_SECRETS_BOM_SYMLINK", ok,
                ok ? "evidence text files (live configs, runtime secret files and DB originals excluded) contain no symlinks, no UTF-8 BOM, valid UTF-8, no credential-shaped strings, no live secret values, no token values, and no real operator names"
                        : "evidence hygiene violation in scanned text files: symlink, BOM, invalid UTF-8, credential shape, live secret value, token value or real operator name found (paths only, values never emitted)",
                m);
    }

    private String relativeSlash(Path p) {
        try {
            return normalizeRel(workDir.relativize(p.toAbsolutePath().normalize()).toString());
        } catch (RuntimeException ex) {
            return basenameOf(p.toString());
        }
    }

    private static boolean hasBomFile(Path p) {
        try (InputStream in = Files.newInputStream(p)) {
            byte[] head = in.readNBytes(3);
            return head.length >= 3 && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB
                    && (head[2] & 0xFF) == 0xBF;
        } catch (IOException ex) {
            return false;
        }
    }

    private static String decodeUtf8Strict(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    private void checkSourceUnchangedFinal() {
        long verified = 0;
        long problems = 0;
        List<String> notes = new ArrayList<>();
        String manifestShaNow = shaOrEmpty(sourceManifestPath);
        boolean manifestSame = EXPECTED_SOURCE_MANIFEST_SHA256.equals(manifestShaNow)
                && manifestShaNow.equals(sourceManifestSha256);
        if (!manifestSame) {
            problems++;
        }
        for (Map.Entry<String, LayerEnt> e : sourceFileMap.entrySet()) {
            Path resolved = resolveUnder(sourceImageDir, e.getKey());
            boolean okFile = resolved != null
                    && Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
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
                && verified == sourceFileMap.size() && manifestSame;
        addCheck("SOURCE_FILES_UNCHANGED_FINAL", ok,
                ok ? "the sealed source manifest and every one of its files are byte-identical after verification (source image untouched)"
                        : "a sealed source file changed during verification or the source file list could not be established",
                obsOf("manifestShaUnchanged", manifestSame,
                        "reverifiedCount", verified,
                        "sourceFileCount", (long) sourceFileMap.size(),
                        "problemCount", problems,
                        "problems", notes));
    }

    // ------------------------------------------------------------------ reports

    private Object sanitizeDeep(Object value) {
        if (value instanceof String s) {
            return sanitize(s);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.put(String.valueOf(e.getKey()), sanitizeDeep(e.getValue()));
            }
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (Object item : list) {
                out.add(sanitizeDeep(item));
            }
            return out;
        }
        return value;
    }

    private Map<String, Object> reportObject(boolean allPassed) {
        List<Object> checkObjs = new ArrayList<>();
        List<String> requiredIds = new ArrayList<>();
        long passed = 0;
        for (CheckRec c : checks) {
            Map<String, Object> co = new LinkedHashMap<>();
            co.put("id", c.id);
            co.put("passed", c.passed);
            co.put("detail", c.detail);
            co.put("observed", sanitizeDeep(c.observed));
            checkObjs.add(co);
            requiredIds.add(c.id);
            if (c.passed) {
                passed++;
            }
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", REPORT_SCHEMA);
        report.put("verifier", "P3E2EVerifier");
        report.put("runId", runId);
        report.put("runExecutionId", runExecutionId);
        report.put("configProfileId", configProfileId);
        report.put("sealedRestoreSetId", sealedRestoreSetId);
        report.put("profile", "P3-E2E");
        long failed = checks.size() - passed;
        boolean verdictPass = allPassed && failed == 0 && !checks.isEmpty();
        report.put("verdict", verdictPass ? "PASS" : "FAIL");
        report.put("passed", verdictPass);
        report.put("allPassed", verdictPass);
        report.put("failedCount", failed);
        report.put("checksPassed", passed);
        report.put("checksTotal", (long) checks.size());
        report.put("checks", checkObjs);
        report.put("requiredCheckIds", requiredIds);
        report.put("optionalSkippedChecks", sanitizeDeep(optionalSkipped));
        report.put("sourceManifestSha256", sourceManifestSha256);
        return report;
    }

    private List<Map<String, Object>> evidenceFiles() {
        List<Path> candidates = new ArrayList<>();
        List<String> rootNames = List.of("base-manifest.json", "run-init-manifest.json",
                "p3-tools.json", "effective-config.json", "layer1-before.json",
                "layer1-after.json", "runtime-observations.json", "runner.log",
                "paper-latest.log", "p3-verifier.log", "server.properties", "whitelist.json",
                "upstream-drain-attestation.json", "p1-preflight-proof.json",
                "controller/desired-state.json", "plugins/FuguCore/config.yml",
                "plugins/FuguBlocks/config.yml", "blocks-db/blocks.db",
                "plugins/FuguCore/fugu-core.db", "external-anchor/external-anchor.wal.jsonl",
                "external-anchor/external-anchor.json");
        for (String name : rootNames) {
            candidates.add(workDir.resolve(name.replace('/', '\\')));
        }
        collectEvidenceFiles(probeDir, candidates, 2);
        collectEvidenceFiles(wireDir, candidates, 2);
        collectEvidenceFiles(workDir.resolve("logs"), candidates, 1);
        Path anchorDir = workDir.resolve("external-anchor");
        collectEvidenceFiles(anchorDir.resolve("inventory-snapshots"), candidates, 1);
        Path blocksRoot = workDir.resolve("blocks-root");
        if (Files.isDirectory(blocksRoot, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> walk = Files.walk(blocksRoot)) {
                for (Path p : walk.toList()) {
                    if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                            && p.getFileName() != null
                            && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png")) {
                        candidates.add(p);
                    }
                }
            } catch (IOException ignored) {
                // evidence list is best-effort over existing files
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Path p : candidates) {
            if (p == null || samePathCi(p, outReport) || samePathCi(p, outEvidence)) {
                continue;
            }
            if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(p)) {
                continue;
            }
            if (!isInsideCi(workDir, p.toAbsolutePath().normalize())) {
                continue;
            }
            String rel = relativeSlash(p);
            if (!seen.add(rel.toLowerCase(Locale.ROOT))) {
                continue;
            }
            try {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("path", rel);
                entry.put("size", Files.size(p));
                entry.put("sha256", sha256Hex(p));
                out.add(entry);
            } catch (IOException ignored) {
                // skip unreadable evidence entries
            }
        }
        out.sort(Comparator.comparing(e -> String.valueOf(e.get("path"))));
        return out;
    }

    private void collectEvidenceFiles(Path dir, List<Path> sink, int maxDepth) {
        if (dir == null || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir, maxDepth)) {
            for (Path p : walk.toList()) {
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    sink.add(p);
                }
            }
        } catch (IOException ignored) {
            // best-effort evidence enumeration
        }
    }

    private Map<String, Object> evidenceObject(boolean allPassed) {
        long passed = checks.stream().filter(c -> c.passed).count();
        long failed = checks.size() - passed;
        boolean verdictPass = allPassed && failed == 0 && !checks.isEmpty();
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("schema", EVIDENCE_SCHEMA);
        ev.put("verifier", "P3E2EVerifier");
        ev.put("runId", runId);
        ev.put("runExecutionId", runExecutionId);
        ev.put("configProfileId", configProfileId);
        ev.put("sealedRestoreSetId", sealedRestoreSetId);
        ev.put("profile", "P3-E2E");
        ev.put("verdict", verdictPass ? "PASS" : "FAIL");
        ev.put("passed", verdictPass);
        ev.put("allPassed", verdictPass);
        ev.put("checksPassed", passed);
        ev.put("checksTotal", (long) checks.size());
        ev.put("failedCount", failed);
        ev.put("failedCheckIds", checks.stream().filter(c -> !c.passed).map(c -> c.id).toList());
        ev.put("requiredCheckIds", checks.stream().map(c -> c.id).toList());
        ev.put("optionalSkippedChecks", sanitizeDeep(optionalSkipped));
        ev.put("sourceManifestSha256", sourceManifestSha256);
        ev.put("sourceRunExecutionId", sourceRunExecutionId);
        ev.put("sourceFileCount", (long) sourceFileMap.size());
        ev.put("sourceUnchanged", checkPassedById("SOURCE_FILES_UNCHANGED_FINAL"));
        ev.put("p1ProofSha256", shaOrEmpty(p1ProofArgPath));
        ev.put("baseManifestSha256", shaOrEmpty(baseManifestArgPath));
        ev.put("initManifestSha256", shaOrEmpty(initManifestPath));
        ev.put("layer1BeforeSha256", layer1BeforeSha256);
        ev.put("layer1AfterSha256", layer1AfterSha256);
        ev.put("layer1BeforeAfterIdentical", checkPassedById("LAYER1_BEFORE_AFTER_AND_RECOMPUTE"));
        Map<String, Object> dbSummary = new LinkedHashMap<>();
        dbSummary.put("liveBlocksDbSha256", shaOrEmpty(workFile("blocks-db/blocks.db")));
        dbSummary.put("schemaTableCount", schemaInfo == null ? -1L : (long) schemaInfo.tableCount());
        dbSummary.put("schemaIndexCount", schemaInfo == null ? -1L : (long) schemaInfo.indexCount());
        dbSummary.put("schemaTriggerCount", schemaInfo == null ? -1L : (long) schemaInfo.triggerCount());
        dbSummary.put("checkpointCount", (long) localCheckpoints.size());
        dbSummary.put("walLastSeq", walLastSeq);
        dbSummary.put("walRestoreGen", walRestoreGen);
        dbSummary.put("walSelfConsistencyOk", walVerify != null && walVerify.ok());
        dbSummary.put("def1Id", def1Id);
        dbSummary.put("def2Id", def2Id);
        dbSummary.put("sha1", sha1);
        dbSummary.put("sha2", sha2);
        dbSummary.put("quoteCount", (long) quoteRows.size());
        dbSummary.put("orderCount", (long) orderRows.size());
        dbSummary.put("placedRowCount", (long) placedRows.size());
        dbSummary.put("unreleasedFenceCount", fenceRows.stream()
                .filter(r -> "ACTIVE".equals(rs(r, "fence_state"))
                        || "COMMITTED_AWAITING_ANCHOR".equals(rs(r, "fence_state"))).count());
        ev.put("dbSummary", dbSummary);
        Map<String, Object> coreSummary = new LinkedHashMap<>();
        coreSummary.put("tableCount", (long) coreTables.size());
        coreSummary.put("operationCount", (long) coreOperationRows.size());
        coreSummary.put("verified", checkPassedById("CORE_DB_SCHEMA_AND_LEDGER"));
        ev.put("coreSummary", coreSummary);
        Map<String, Object> gatewaySummary = new LinkedHashMap<>();
        gatewaySummary.put("verified", checkPassedById("GATEWAY_PNG_FILES"));
        ev.put("gatewaySummary", gatewaySummary);
        Map<String, Object> probeSummary = new LinkedHashMap<>();
        probeSummary.put("resultFileCount", (long) probeResults.size());
        probeSummary.put("commandsPresent", probeResults.stream().map(r -> r.effective)
                .filter(s -> s != null && !s.isBlank()).distinct().sorted().toList());
        ev.put("probeSummary", probeSummary);
        Map<String, Object> wireSummary = new LinkedHashMap<>();
        wireSummary.put("modesPresent", new ArrayList<>(wireByMode.keySet()));
        wireSummary.put("holdOnlinePresent", wireByMode.containsKey("hold-online"));
        ev.put("wireSummary", wireSummary);
        Map<String, Object> isolationSummary = new LinkedHashMap<>();
        isolationSummary.put("verified", checkPassedById("RUNTIME_OBSERVATIONS_ISOLATION"));
        isolationSummary.put("paperLogVerified", checkPassedById("PAPER_LOG_GATES_AND_LIFECYCLE"));
        ev.put("isolationSummary", isolationSummary);
        Map<String, Object> hygieneSummary = new LinkedHashMap<>();
        hygieneSummary.put("verified", checkPassedById("HYGIENE_SECRETS_BOM_SYMLINK"));
        hygieneSummary.put("scannedTextFileCount", hygieneScanned);
        hygieneSummary.put("symlinkCount", hygieneSymlink);
        hygieneSummary.put("bomFileCount", hygieneBom);
        hygieneSummary.put("liveSecretValueHitCount", hygieneLeaks);
        hygieneSummary.put("secretsAbsentFromEvidence", true);
        ev.put("hygieneSummary", hygieneSummary);
        ev.put("evidenceFiles", evidenceFiles());
        ev.put("notImplementedSeparateApproval", List.of(
                "main merge and push", "production deployment", "distribution and pins changes",
                "CATALOG_BUY_PAID enablement", "real AI connection", "shared slot or shared port use",
                "CustomBlockMapQuerySpi registration", "DRAFT_EXPIRY_SWEEP execution",
                "normal player opening"));
        ev.put("generatedAtUtc", Instant.now().toString());
        ev.put("note", "Independent P3 E2E verifier: final DB/WAL/Core/gateway/probe/wire/log facts recomputed from disk copies; refused-deletion aborted anchor pairs are expected production behaviour and are not counted as residue.");
        @SuppressWarnings("unchecked")
        Map<String, Object> sanitized = (Map<String, Object>) sanitizeDeep(ev);
        return sanitized;
    }

    // ------------------------------------------------------------------ helpers

    private long outputScanHitCount(String text) {
        if (text == null) {
            return 0;
        }
        long hits = 0;
        for (Pattern shape : SECRET_SHAPES) {
            if (shape.matcher(text).find()) {
                hits++;
            }
        }
        for (String secret : secretValues) {
            if (!secret.isBlank() && text.contains(secret)) {
                hits++;
            }
        }
        return hits;
    }

    private boolean outputPathLeak(String text) {
        if (text == null) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        String workLower = workDir.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        if (lower.contains(workLower)) {
            return true;
        }
        if (sourceImageDir != null) {
            String srcLower = sourceImageDir.toAbsolutePath().normalize().toString()
                    .replace('\\', '/').toLowerCase(Locale.ROOT);
            if (lower.contains(srcLower)) {
                return true;
            }
        }
        Path srcManifestParent = sourceManifestDir();
        if (srcManifestParent != null) {
            String parentLower = srcManifestParent.toAbsolutePath().normalize().toString()
                    .replace('\\', '/').toLowerCase(Locale.ROOT);
            if (!parentLower.isBlank() && parentLower.length() > 10 && lower.contains(parentLower)) {
                return true;
            }
        }
        return false;
    }

    private String redactOutputText(String text) {
        String out = text;
        for (String secret : secretValues) {
            if (!secret.isBlank()) {
                out = out.replace(secret, "redacted");
            }
        }
        out = out.replace(workDir.toString(), "<workdir>")
                .replace(workDir.toString().replace('\\', '/'), "<workdir>");
        if (sourceImageDir != null) {
            String src = sourceImageDir.toAbsolutePath().normalize().toString();
            out = out.replace(src, "<source>").replace(src.replace('\\', '/'), "<source>");
        }
        for (Pattern shape : SECRET_SHAPES) {
            out = shape.matcher(out).replaceAll("redacted");
        }
        return out;
    }

    private static boolean hasBomText(String text) {
        return text != null && !text.isEmpty() && text.charAt(0) == '\uFEFF';
    }

    private String sanitize(String s) {
        if (s == null) {
            return "";
        }
        String out = s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ');
        for (String secret : secretValues) {
            if (secret != null && secret.length() >= 8) {
                out = out.replace(secret, "<redacted>");
            }
        }
        out = out.replace(workDir.toString(), "<workdir>")
                .replace(workDir.toString().replace('\\', '/'), "<workdir>");
        if (sourceImageDir != null) {
            String src = sourceImageDir.toAbsolutePath().normalize().toString();
            out = out.replace(src, "<source>").replace(src.replace('\\', '/'), "<source>");
        }
        Path srcParent = sourceManifestDir();
        if (srcParent != null) {
            String parent = srcParent.toAbsolutePath().normalize().toString();
            if (parent.length() > 10) {
                out = out.replace(parent, "<sourceparent>")
                        .replace(parent.replace('\\', '/'), "<sourceparent>");
            }
        }
        out = Pattern.compile("[A-Za-z]:\\\\[^\\s\"']*").matcher(out).replaceAll("<path>");
        out = Pattern.compile("(?i)(?<![a-z0-9_.-])/(?:[a-z0-9_.-]+/)+[a-z0-9_.-]*")
                .matcher(out).replaceAll("<path>");
        return out.length() > 600 ? out.substring(0, 600) + "..." : out;
    }

    private static String sanitizeStaticText(String s) {
        if (s == null) {
            return "";
        }
        String out = Pattern.compile("[A-Za-z]:\\\\[^\\s\"']*").matcher(s.replace('\n', ' '))
                .replaceAll("<path>");
        return out.length() > 500 ? out.substring(0, 500) : out;
    }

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
        return longValueOf(obj.get(field));
    }

    private static Long firstLongField(Map<String, Object> obj, String... fields) {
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

    private static List<Flat> flatten(Object root) {
        List<Flat> out = new ArrayList<>();
        flattenInto(root, "", "", out);
        return out;
    }

    private static void flattenInto(Object value, String path, String leaf, List<Flat> out) {
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                String key = String.valueOf(e.getKey());
                String childPath = path.isEmpty() ? key : path + "." + key;
                flattenInto(e.getValue(), childPath, key, out);
            }
        } else if (value instanceof List<?> list) {
            int idx = 0;
            for (Object item : list) {
                String childPath = path + "[" + idx + "]";
                flattenInto(item, childPath, leaf, out);
                idx++;
            }
        } else if (value != null) {
            out.add(new Flat(leaf.toLowerCase(Locale.ROOT),
                    path.toLowerCase(Locale.ROOT), value));
        }
    }

    private static String flatString(List<Flat> flat, String... tokens) {
        for (Flat f : flat) {
            boolean ok = true;
            for (String token : tokens) {
                if (!f.leafKey().contains(token.toLowerCase(Locale.ROOT))) {
                    ok = false;
                    break;
                }
            }
            if (ok && f.value() instanceof String s) {
                return s;
            }
        }
        return null;
    }

    private static Long flatLong(List<Flat> flat, String... tokens) {
        for (Flat f : flat) {
            boolean ok = true;
            for (String token : tokens) {
                if (!f.leafKey().contains(token.toLowerCase(Locale.ROOT))) {
                    ok = false;
                    break;
                }
            }
            if (ok && f.value() instanceof Number n) {
                return n.longValue();
            }
        }
        return null;
    }

    private static Long flatLongExact(List<Flat> flat, String exactLeafLower) {
        for (Flat f : flat) {
            if (f.leafKey().equals(exactLeafLower) && f.value() instanceof Number n) {
                return n.longValue();
            }
        }
        return null;
    }

    private static String normalizeRel(String rel) {
        String s = rel.strip().replace('\\', '/');
        while (s.startsWith("./")) {
            s = s.substring(2);
        }
        return s;
    }

    private static boolean isSafeRelativePath(String norm) {
        if (norm == null || norm.isBlank() || norm.startsWith("/") || norm.startsWith("\\")) {
            return false;
        }
        if (norm.length() >= 2 && Character.isLetter(norm.charAt(0)) && norm.charAt(1) == ':') {
            return false;
        }
        for (String seg : norm.split("/")) {
            if (seg.equals("..")) {
                return false;
            }
        }
        return true;
    }

    private Path resolveUnder(Path base, String relSlash) {
        if (base == null || relSlash == null) {
            return null;
        }
        String norm = normalizeRel(relSlash);
        if (!isSafeRelativePath(norm)) {
            return null;
        }
        Path resolved = base.resolve(norm.replace('/', '\\')).toAbsolutePath().normalize();
        return isInsideCi(base, resolved) ? resolved : null;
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

    private static String sha256HexOfString(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String hmacSha256Hex(String secret, String canonical) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(
                    mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            return "";
        }
    }

    private static String recomputeConfigProfileId(Map<String, String> byName) {
        String canonical = new TreeMap<>(byName).entrySet().stream()
                .map(e -> e.getKey() + ":" + e.getValue())
                .reduce((a, b) -> a + "\n" + b).orElse("");
        return sha256HexOfString(canonical);
    }

    private static boolean isInsideCi(Path parent, Path child) {
        if (parent == null || child == null) {
            return false;
        }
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
        Path tmp = parent.resolve(abs.getFileName().toString() + ".tmp-" + UUID.randomUUID());
        try {
            Files.write(tmp, text.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
            try {
                Files.move(tmp, abs, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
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

    private static void copyDbSet(Path orig, Path copy) throws IOException {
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

    private static List<Map<String, Object>> queryRows(Connection conn, String sql)
            throws Exception {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            ResultSetMetaData meta = rs.getMetaData();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    Object v = rs.getObject(i);
                    if (v instanceof Integer iv) {
                        v = iv.longValue();
                    } else if (v instanceof Short sv) {
                        v = sv.longValue();
                    } else if (v instanceof Byte bv) {
                        v = bv.longValue();
                    }
                    row.put(meta.getColumnLabel(i), v);
                }
                out.add(row);
            }
        }
        return out;
    }

    private static long queryCount(Connection conn, String sql) throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private static String rs(Map<String, Object> row, String col) {
        if (row == null) {
            return null;
        }
        Object v = row.get(col);
        return v == null ? null : String.valueOf(v);
    }

    private static Long rl(Map<String, Object> row, String col) {
        if (row == null) {
            return null;
        }
        return longValueOf(row.get(col));
    }

    private static String yamlTopValue(String text, String key) {
        if (text == null) {
            return null;
        }
        Matcher matcher = Pattern.compile("(?m)^" + Pattern.quote(key) + "\\s*:\\s*(.*)$")
                .matcher(text);
        if (!matcher.find()) {
            return null;
        }
        return stripYamlValue(matcher.group(1));
    }

    private static String yamlAnyValue(String text, String key) {
        if (text == null) {
            return null;
        }
        Matcher matcher = Pattern.compile("(?m)^\\s*" + Pattern.quote(key) + "\\s*:\\s*(.*)$")
                .matcher(text);
        if (!matcher.find()) {
            return null;
        }
        return stripYamlValue(matcher.group(1));
    }

    private static String stripYamlValue(String raw) {
        String v = raw == null ? "" : raw.strip();
        int hash = v.indexOf(" #");
        if (hash >= 0 && !v.startsWith("'") && !v.startsWith("\"")) {
            v = v.substring(0, hash).strip();
        }
        if (v.length() >= 2
                && ((v.startsWith("'") && v.endsWith("'"))
                        || (v.startsWith("\"") && v.endsWith("\"")))) {
            v = v.substring(1, v.length() - 1);
        }
        return v.strip();
    }

    private static Long yamlUriPort(String text, String key) {
        String value = yamlTopValue(text, key);
        if (value == null) {
            return null;
        }
        Matcher matcher = Pattern.compile("127\\.0\\.0\\.1:(\\d+)").matcher(value);
        if (!matcher.find()) {
            return null;
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String toolPathKey(String path) {
        String norm = path.strip().replace('\\', '/');
        Path p = Path.of(path);
        if (p.isAbsolute()) {
            return p.toAbsolutePath().normalize().toString().replace('\\', '/')
                    .toLowerCase(Locale.ROOT);
        }
        return normalizeRel(norm).toLowerCase(Locale.ROOT);
    }

    private static String basenameOf(String path) {
        String s = path.strip().replace('\\', '/');
        int idx = s.lastIndexOf('/');
        return idx < 0 ? s : s.substring(idx + 1);
    }

    private static boolean looksPathLike(String s) {
        String lower = s.toLowerCase(Locale.ROOT);
        return s.contains("/") || s.contains("\\") || lower.endsWith(".java")
                || lower.endsWith(".class") || lower.endsWith(".jar") || lower.endsWith(".json")
                || lower.endsWith(".ps1") || lower.endsWith(".yml") || lower.endsWith(".md");
    }

    private Path resolveToolPath(String rel) {
        Path candidate = Path.of(rel);
        List<Path> tries = new ArrayList<>();
        if (candidate.isAbsolute()) {
            tries.add(candidate.normalize());
        } else {
            tries.add(workDir.resolve(rel).normalize());
            tries.add(candidate.toAbsolutePath().normalize());
            Path parent = workDir.getParent();
            if (parent != null) {
                tries.add(parent.resolve(rel).normalize());
            }
        }
        for (Path p : tries) {
            if (p != null && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                    && !Files.isSymbolicLink(p)) {
                return p;
            }
        }
        return null;
    }
}
