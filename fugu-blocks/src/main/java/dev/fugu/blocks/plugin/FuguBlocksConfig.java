package dev.fugu.blocks.plugin;

import dev.fugu.blocks.client.LoopbackGuard;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Strict {@code config.yml} loader for FuguBlocks (B-233b design 1.2/6.2 layer-1
 * fixed binding): every key below is required and validated fail-closed — a
 * missing key, a non-loopback Worker/Gateway URI, a non-isolated verification
 * mode, or any contradiction aborts startup before a single write. Unknown
 * keys are rejected so a typo can never silently widen the binding.
 *
 * <p>The loader is pure Java over a flat dotted-key map (the Paper adapter
 * flattens {@code FileConfiguration} into that shape), keeping the whole
 * startup contract unit-testable without a server. Secrets are never logged
 * by this class.
 */
public final class FuguBlocksConfig {

    public static final String KEY_DEPLOYMENT_ID = "deployment-id";
    public static final String KEY_CONTROL_EPOCH = "control-epoch";
    public static final String KEY_CONFIG_PROFILE_ID = "config-profile-id";
    public static final String KEY_RUN_EXECUTION_ID = "run-execution-id";
    public static final String KEY_UPSTREAM_CONTROLLER_ID = "upstream-drain-controller.id";
    public static final String KEY_UPSTREAM_ATTESTATION_PATH = "upstream-drain-controller.attestation-path";
    /** Optional HMAC secret file for the rank-7 attestation; exactly one of file/inline may be set. */
    public static final String KEY_UPSTREAM_HMAC_SECRET_FILE = "upstream-drain-controller.hmac-secret-file";
    /** Optional inline HMAC secret (prefer the secret-file form; never logged). */
    public static final String KEY_UPSTREAM_HMAC_SECRET = "upstream-drain-controller.hmac-secret";
    public static final String KEY_PREFLIGHT_PROOF_PATH = "preflight-proof-path";
    public static final String KEY_EXTERNAL_ANCHOR_DIR = "external-anchor-dir";
    public static final String KEY_BLOCKS_DB_PATH = "blocks-db-path";
    public static final String KEY_BLOCKS_COPY_SET_ID = "blocks-db.inspection-copy-set-id";
    public static final String KEY_BLOCKS_COPY_GENERATION_PROOF = "blocks-db.inspection-copy-generation-proof";
    public static final String KEY_BLOCKS_COPY_PATH = "blocks-db.inspection-copy-path";
    public static final String KEY_CORE_COPY_SET_ID = "core-db.inspection-copy-set-id";
    public static final String KEY_CORE_COPY_GENERATION_PROOF = "core-db.inspection-copy-generation-proof";
    public static final String KEY_CORE_COPY_PATH = "core-db.inspection-copy-path";
    /** Optional live Core DB path enabling same-generation live-vs-copy binding for the Core copy set. */
    public static final String KEY_CORE_DB_PATH = "core-db.db-path";
    public static final String KEY_GATEWAY_BLOCKS_ROOT = "gateway-blocks-root";
    public static final String KEY_WORKER_BASE_URI = "worker-base-uri";
    public static final String KEY_GATEWAY_BASE_URI = "gateway-base-uri";
    public static final String KEY_ISOLATED_VERIFICATION_MODE = "isolated-verification-mode";
    public static final String KEY_ADVERTISE_CHUNK_SPLIT = "advertise-chunk-split";
    public static final String KEY_PROTECTED_WORLDS = "protected-worlds";
    public static final String KEY_TEXTURE_TOKEN_SECRET = "texture-token-master-secret";
    public static final String KEY_WORKER_SECRET = "worker-secret";
    public static final String KEY_GATEWAY_SECRET = "gateway-media-secret";
    /** Optional init mode (B-233b BASELINE-INIT-EMPTY): absent means EXISTING_HISTORY. */
    public static final String KEY_INIT_MODE = "init-mode";
    /** Sealed restore-set id minted for the one-off INIT_EMPTY genesis (required in INIT_EMPTY). */
    public static final String KEY_SEALED_RESTORE_SET_ID = "sealed-restore-set-id";
    /** Layer-2 run-init manifest path bound to the INIT_EMPTY run (required in INIT_EMPTY). */
    public static final String KEY_RUN_INIT_MANIFEST_PATH = "run-init-manifest-path";

    /** Startup history mode: existing anchor history, or the one-off fresh-empty genesis. */
    public enum InitMode {
        EXISTING_HISTORY,
        INIT_EMPTY
    }

    /** The exact key set accepted by {@link #load(Map)}; anything else is rejected. */
    public static final List<String> KNOWN_KEYS = List.of(
            KEY_DEPLOYMENT_ID, KEY_CONTROL_EPOCH, KEY_CONFIG_PROFILE_ID, KEY_RUN_EXECUTION_ID,
            KEY_UPSTREAM_CONTROLLER_ID, KEY_UPSTREAM_ATTESTATION_PATH, KEY_UPSTREAM_HMAC_SECRET_FILE,
            KEY_UPSTREAM_HMAC_SECRET, KEY_PREFLIGHT_PROOF_PATH,
            KEY_EXTERNAL_ANCHOR_DIR, KEY_BLOCKS_DB_PATH, KEY_BLOCKS_COPY_SET_ID,
            KEY_BLOCKS_COPY_GENERATION_PROOF, KEY_BLOCKS_COPY_PATH, KEY_CORE_COPY_SET_ID,
            KEY_CORE_COPY_GENERATION_PROOF, KEY_CORE_COPY_PATH, KEY_CORE_DB_PATH, KEY_GATEWAY_BLOCKS_ROOT,
            KEY_WORKER_BASE_URI, KEY_GATEWAY_BASE_URI, KEY_ISOLATED_VERIFICATION_MODE,
            KEY_ADVERTISE_CHUNK_SPLIT, KEY_PROTECTED_WORLDS, KEY_TEXTURE_TOKEN_SECRET,
            KEY_WORKER_SECRET, KEY_GATEWAY_SECRET,
            KEY_INIT_MODE, KEY_SEALED_RESTORE_SET_ID, KEY_RUN_INIT_MANIFEST_PATH);

    private final String deploymentId;
    private final long controlEpoch;
    private final String configProfileId;
    private final String runExecutionId;
    private final String upstreamControllerId;
    private final Path upstreamDrainAttestationPath;
    private final Path preflightProofPath;
    private final Path externalAnchorDir;
    private final Path blocksDbPath;
    private final SqliteReadOnlyOpener.InspectionCopySet blocksInspectionCopySet;
    private final SqliteReadOnlyOpener.InspectionCopySet coreInspectionCopySet;
    private final Path gatewayBlocksRoot;
    private final URI workerBaseUri;
    private final URI gatewayBaseUri;
    private final boolean isolatedVerificationMode;
    private final boolean advertiseChunkSplit;
    private final List<String> protectedWorlds;
    private final String textureTokenMasterSecret;
    private final String workerSecret;
    private final String gatewayMediaSecret;
    private final Path coreDbPath;
    private final byte[] upstreamDrainHmacSecret;
    private final InitMode initMode;
    private final String sealedRestoreSetId;
    private final Path runInitManifestPath;

    private FuguBlocksConfig(
            String deploymentId, long controlEpoch, String configProfileId, String runExecutionId,
            String upstreamControllerId, Path upstreamDrainAttestationPath, Path preflightProofPath,
            Path externalAnchorDir, Path blocksDbPath,
            SqliteReadOnlyOpener.InspectionCopySet blocksInspectionCopySet,
            SqliteReadOnlyOpener.InspectionCopySet coreInspectionCopySet,
            Path gatewayBlocksRoot, URI workerBaseUri, URI gatewayBaseUri,
            boolean isolatedVerificationMode, boolean advertiseChunkSplit,
            List<String> protectedWorlds, String textureTokenMasterSecret,
            String workerSecret, String gatewayMediaSecret, Path coreDbPath,
            byte[] upstreamDrainHmacSecret, InitMode initMode,
            String sealedRestoreSetId, Path runInitManifestPath) {
        this.deploymentId = deploymentId;
        this.controlEpoch = controlEpoch;
        this.configProfileId = configProfileId;
        this.runExecutionId = runExecutionId;
        this.upstreamControllerId = upstreamControllerId;
        this.upstreamDrainAttestationPath = upstreamDrainAttestationPath;
        this.preflightProofPath = preflightProofPath;
        this.externalAnchorDir = externalAnchorDir;
        this.blocksDbPath = blocksDbPath;
        this.blocksInspectionCopySet = blocksInspectionCopySet;
        this.coreInspectionCopySet = coreInspectionCopySet;
        this.gatewayBlocksRoot = gatewayBlocksRoot;
        this.workerBaseUri = workerBaseUri;
        this.gatewayBaseUri = gatewayBaseUri;
        this.isolatedVerificationMode = isolatedVerificationMode;
        this.advertiseChunkSplit = advertiseChunkSplit;
        this.protectedWorlds = protectedWorlds;
        this.textureTokenMasterSecret = textureTokenMasterSecret;
        this.workerSecret = workerSecret;
        this.gatewayMediaSecret = gatewayMediaSecret;
        this.coreDbPath = coreDbPath;
        this.upstreamDrainHmacSecret = upstreamDrainHmacSecret == null
                ? null : upstreamDrainHmacSecret.clone();
        this.initMode = initMode == null ? InitMode.EXISTING_HISTORY : initMode;
        this.sealedRestoreSetId = sealedRestoreSetId;
        this.runInitManifestPath = runInitManifestPath;
    }

    /**
     * Loads and strictly validates the flattened configuration.
     *
     * @throws IllegalArgumentException on any missing/unknown key, non-loopback
     *         endpoint, non-isolated mode, or contradictory path binding
     *         (fail-closed: the caller must not start the runtime)
     */
    public static FuguBlocksConfig load(Map<String, String> flat) {
        Objects.requireNonNull(flat, "flat config");
        for (String key : flat.keySet()) {
            if (!KNOWN_KEYS.contains(key)) {
                throw new IllegalArgumentException("unknown FuguBlocks config key: " + key);
            }
        }
        String deploymentId = requireToken(flat, KEY_DEPLOYMENT_ID);
        String configProfileId = requireToken(flat, KEY_CONFIG_PROFILE_ID);
        String runExecutionId = requireToken(flat, KEY_RUN_EXECUTION_ID);
        String upstreamControllerId = requireToken(flat, KEY_UPSTREAM_CONTROLLER_ID);
        long controlEpoch = requireNonNegativeLong(flat, KEY_CONTROL_EPOCH);
        Path attestationPath = requirePath(flat, KEY_UPSTREAM_ATTESTATION_PATH);
        Path preflightProofPath = requirePath(flat, KEY_PREFLIGHT_PROOF_PATH);
        Path externalAnchorDir = requirePath(flat, KEY_EXTERNAL_ANCHOR_DIR);
        Path blocksDbPath = requirePath(flat, KEY_BLOCKS_DB_PATH);
        Path gatewayBlocksRoot = requirePath(flat, KEY_GATEWAY_BLOCKS_ROOT);

        // B-233b BASELINE-INIT-EMPTY: init-mode defaults to EXISTING_HISTORY; INIT_EMPTY
        // additionally requires the sealed restore-set id + run-init manifest path.
        InitMode initMode = parseInitMode(flat);
        String sealedRestoreSetId = parseSealedRestoreSetId(flat, initMode);
        Path runInitManifestPath = parseRunInitManifestPath(flat, initMode);

        // Blocks inspection copy: required as before in EXISTING_HISTORY; in INIT_EMPTY the
        // fresh path never classification-reads an existing Blocks DB, so all three keys may
        // be absent (partial presence still fails closed below).
        SqliteReadOnlyOpener.InspectionCopySet blocksCopy = copySetBlocks(
                flat, blocksDbPath, initMode);
        Path coreCopyPath = requirePath(flat, KEY_CORE_COPY_PATH);
        SqliteReadOnlyOpener.InspectionCopySet coreCopy = copySet(
                flat, KEY_CORE_COPY_SET_ID, KEY_CORE_COPY_GENERATION_PROOF, KEY_CORE_COPY_PATH, null);
        if (samePath(coreCopyPath, blocksDbPath)) {
            throw new IllegalArgumentException(
                    "core inspection copy must not be the Blocks DB original: " + coreCopyPath);
        }
        if (blocksCopy != null && samePath(blocksCopy.dbPath(), blocksDbPath)) {
            throw new IllegalArgumentException(
                    "Blocks inspection copy must not be the Blocks DB original: " + blocksCopy.dbPath());
        }
        if (samePath(externalAnchorDir, blocksDbPath.getParent())) {
            throw new IllegalArgumentException(
                    "external-anchor-dir must not be the Blocks DB directory (sidecar isolation)");
        }

        URI workerUri = requireLoopbackUri(flat, KEY_WORKER_BASE_URI);
        URI gatewayUri = requireLoopbackUri(flat, KEY_GATEWAY_BASE_URI);
        if (workerUri.equals(gatewayUri)) {
            throw new IllegalArgumentException("worker/gateway base URIs must differ (isolated ports)");
        }
        boolean isolated = requireBoolean(flat, KEY_ISOLATED_VERIFICATION_MODE);
        if (!isolated) {
            // Wave 2 opens no configuration with existing assets (design 1.2 A / APR-21):
            // only the disposable isolated verification profile may ever start.
            throw new IllegalArgumentException(
                    "isolated-verification-mode must be true in Wave 2 (existing-asset configs never open)");
        }
        boolean advertiseSplit = optBoolean(flat, KEY_ADVERTISE_CHUNK_SPLIT, false);
        List<String> protectedWorlds = parseProtectedWorlds(flat.get(KEY_PROTECTED_WORLDS));
        String secret = requireToken(flat, KEY_TEXTURE_TOKEN_SECRET);
        String workerSecret = requireToken(flat, KEY_WORKER_SECRET);
        String gatewaySecret = requireToken(flat, KEY_GATEWAY_SECRET);
        Path coreDbPath = optPath(flat, KEY_CORE_DB_PATH);
        byte[] hmacSecret = loadUpstreamHmacSecret(flat);

        return new FuguBlocksConfig(
                deploymentId, controlEpoch, configProfileId, runExecutionId, upstreamControllerId,
                attestationPath, preflightProofPath, externalAnchorDir, blocksDbPath,
                blocksCopy, coreCopy, gatewayBlocksRoot, workerUri, gatewayUri,
                isolated, advertiseSplit, protectedWorlds, secret, workerSecret, gatewaySecret,
                coreDbPath, hmacSecret, initMode, sealedRestoreSetId, runInitManifestPath);
    }

    private static SqliteReadOnlyOpener.InspectionCopySet copySet(
            Map<String, String> flat, String idKey, String proofKey, String pathKey, Path sourceDbPath) {
        String setId = requireToken(flat, idKey);
        String generationProof = requireToken(flat, proofKey);
        Path copyPath = requirePath(flat, pathKey);
        return sourceDbPath == null
                ? new SqliteReadOnlyOpener.InspectionCopySet(setId, generationProof, copyPath)
                : new SqliteReadOnlyOpener.InspectionCopySet(setId, generationProof, copyPath, sourceDbPath);
    }

    private static final java.util.regex.Pattern SEALED_RESTORE_SET_ID_PATTERN =
            java.util.regex.Pattern.compile("^sealed-[0-9a-f]{32}$");

    private static InitMode parseInitMode(Map<String, String> flat) {
        if (!flat.containsKey(KEY_INIT_MODE)) {
            return InitMode.EXISTING_HISTORY;
        }
        String value = flat.get(KEY_INIT_MODE);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("FuguBlocks config key must be a non-blank token: " + KEY_INIT_MODE);
        }
        String token = value.strip();
        if (InitMode.EXISTING_HISTORY.name().equals(token)) {
            return InitMode.EXISTING_HISTORY;
        }
        if (InitMode.INIT_EMPTY.name().equals(token)) {
            return InitMode.INIT_EMPTY;
        }
        throw new IllegalArgumentException(
                "FuguBlocks config key must be EXISTING_HISTORY or INIT_EMPTY: " + KEY_INIT_MODE);
    }

    private static String parseSealedRestoreSetId(Map<String, String> flat, InitMode initMode) {
        if (!flat.containsKey(KEY_SEALED_RESTORE_SET_ID)) {
            if (initMode == InitMode.INIT_EMPTY) {
                throw new IllegalArgumentException(
                        "FuguBlocks config key must be present in INIT_EMPTY: " + KEY_SEALED_RESTORE_SET_ID);
            }
            return null;
        }
        // Present in either mode: validated as a strict token plus the sealed form.
        String value = requireToken(flat, KEY_SEALED_RESTORE_SET_ID);
        if (!SEALED_RESTORE_SET_ID_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException(
                    "FuguBlocks config key must match ^sealed-[0-9a-f]{32}$: " + KEY_SEALED_RESTORE_SET_ID);
        }
        return value;
    }

    private static Path parseRunInitManifestPath(Map<String, String> flat, InitMode initMode) {
        if (!flat.containsKey(KEY_RUN_INIT_MANIFEST_PATH)) {
            if (initMode == InitMode.INIT_EMPTY) {
                throw new IllegalArgumentException(
                        "FuguBlocks config key must be present in INIT_EMPTY: " + KEY_RUN_INIT_MANIFEST_PATH);
            }
            return null;
        }
        return requirePath(flat, KEY_RUN_INIT_MANIFEST_PATH);
    }

    /**
     * Blocks inspection copy set: mandatory triple in EXISTING_HISTORY; in INIT_EMPTY the
     * whole triple may be absent (the fresh path never opens an existing Blocks DB for
     * classification), but a partial triple is a config error, never a silent half-binding.
     */
    private static SqliteReadOnlyOpener.InspectionCopySet copySetBlocks(
            Map<String, String> flat, Path blocksDbPath, InitMode initMode) {
        if (initMode != InitMode.INIT_EMPTY) {
            return copySet(flat, KEY_BLOCKS_COPY_SET_ID, KEY_BLOCKS_COPY_GENERATION_PROOF,
                    KEY_BLOCKS_COPY_PATH, blocksDbPath);
        }
        boolean anyPresent = flat.containsKey(KEY_BLOCKS_COPY_SET_ID)
                || flat.containsKey(KEY_BLOCKS_COPY_GENERATION_PROOF)
                || flat.containsKey(KEY_BLOCKS_COPY_PATH);
        if (!anyPresent) {
            return null;
        }
        return copySet(flat, KEY_BLOCKS_COPY_SET_ID, KEY_BLOCKS_COPY_GENERATION_PROOF,
                KEY_BLOCKS_COPY_PATH, blocksDbPath);
    }

    private static Path optPath(Map<String, String> flat, String key) {
        String value = flat.get(key);
        if (value == null || value.isBlank()) {
            return null;
        }
        return Path.of(value.strip());
    }

    /**
     * Loads the rank-7 HMAC secret from the secret file (preferred) or the inline
     * config token. Exactly one form may be configured; a configured-but-unreadable
     * secret file fails closed here. The secret bytes are never logged.
     */
    private static byte[] loadUpstreamHmacSecret(Map<String, String> flat) {
        Path secretFile = optPath(flat, KEY_UPSTREAM_HMAC_SECRET_FILE);
        String inline = flat.get(KEY_UPSTREAM_HMAC_SECRET);
        boolean hasInline = inline != null && !inline.isBlank();
        if (secretFile != null && hasInline) {
            throw new IllegalArgumentException(
                    "configure exactly one upstream HMAC secret form (secret file xor inline): "
                            + KEY_UPSTREAM_HMAC_SECRET_FILE + " / " + KEY_UPSTREAM_HMAC_SECRET);
        }
        if (secretFile != null) {
            byte[] raw;
            try {
                raw = Files.readAllBytes(secretFile);
            } catch (IOException ex) {
                throw new IllegalArgumentException(
                        "upstream HMAC secret file unreadable: " + KEY_UPSTREAM_HMAC_SECRET_FILE, ex);
            }
            String text = new String(raw, StandardCharsets.UTF_8).strip();
            if (text.isEmpty()) {
                throw new IllegalArgumentException("upstream HMAC secret file is empty");
            }
            return text.getBytes(StandardCharsets.UTF_8);
        }
        if (hasInline) {
            return inline.strip().getBytes(StandardCharsets.UTF_8);
        }
        return null;
    }

    private static boolean samePath(Path a, Path b) {
        return a != null && b != null && a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
    }

    private static String requireToken(Map<String, String> flat, String key) {
        String value = flat.get(key);
        if (value == null || value.isBlank() || value.contains("|") || value.contains("\n")) {
            throw new IllegalArgumentException("FuguBlocks config key must be a non-blank token without '|': " + key);
        }
        return value.strip();
    }

    private static Path requirePath(Map<String, String> flat, String key) {
        String value = flat.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("FuguBlocks config key must be a non-blank path: " + key);
        }
        return Path.of(value.strip());
    }

    private static long requireNonNegativeLong(Map<String, String> flat, String key) {
        String value = flat.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("FuguBlocks config key must be present: " + key);
        }
        try {
            long parsed = Long.parseLong(value.strip());
            if (parsed < 0) {
                throw new IllegalArgumentException("FuguBlocks config key must be >= 0: " + key);
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("FuguBlocks config key must be an integer: " + key, ex);
        }
    }

    private static URI requireLoopbackUri(Map<String, String> flat, String key) {
        String value = flat.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("FuguBlocks config key must be present: " + key);
        }
        URI uri;
        try {
            uri = URI.create(value.strip());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("FuguBlocks config loopback URI is malformed: " + key, ex);
        }
        // LoopbackGuard rejects hostnames, user-info and non-http(s) schemes fail-closed.
        return LoopbackGuard.requireLoopback(uri);
    }

    private static boolean requireBoolean(Map<String, String> flat, String key) {
        String value = flat.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("FuguBlocks config key must be present: " + key);
        }
        return parseBoolean(value, key);
    }

    private static boolean optBoolean(Map<String, String> flat, String key, boolean fallback) {
        String value = flat.get(key);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return parseBoolean(value, key);
    }

    private static boolean parseBoolean(String value, String key) {
        String normalized = value.strip().toLowerCase(java.util.Locale.ROOT);
        if ("true".equals(normalized)) {
            return true;
        }
        if ("false".equals(normalized)) {
            return false;
        }
        throw new IllegalArgumentException("FuguBlocks config key must be true/false: " + key);
    }

    /** Frozen default protected worlds: config may only expand this set, never shrink it. */
    public static final List<String> DEFAULT_PROTECTED_WORLDS = List.of("fugu_raid", "fugu_hunt_arena");

    private static List<String> parseProtectedWorlds(String raw) {
        // Merge-only: the two frozen defaults always survive, configured
        // worlds are appended (deduplicated). A config that lists only its
        // own worlds can never un-protect a default world (expand-only).
        List<String> worlds = new ArrayList<>(DEFAULT_PROTECTED_WORLDS);
        if (raw != null) {
            for (String part : raw.split(",")) {
                String world = part.strip();
                if (!world.isEmpty() && !worlds.contains(world)) {
                    worlds.add(world);
                }
            }
        }
        return List.copyOf(worlds);
    }

    // ----- accessors -----

    /** Init mode (EXISTING_HISTORY when {@code init-mode} is absent). */
    public InitMode initMode() { return initMode; }

    /** Sealed restore-set id for the INIT_EMPTY genesis; empty when not configured. */
    public Optional<String> sealedRestoreSetId() { return Optional.ofNullable(sealedRestoreSetId); }

    /** Layer-2 run-init manifest path for INIT_EMPTY eligibility; empty when not configured. */
    public Optional<Path> runInitManifestPath() { return Optional.ofNullable(runInitManifestPath); }

    public String deploymentId() { return deploymentId; }
    public long controlEpoch() { return controlEpoch; }
    public String configProfileId() { return configProfileId; }
    public String runExecutionId() { return runExecutionId; }
    public String upstreamControllerId() { return upstreamControllerId; }
    public Path upstreamDrainAttestationPath() { return upstreamDrainAttestationPath; }
    public Path preflightProofPath() { return preflightProofPath; }
    public Path externalAnchorDir() { return externalAnchorDir; }
    public Path blocksDbPath() { return blocksDbPath; }
    /**
     * Blocks inspection copy set, or null only in INIT_EMPTY when the three
     * blocks-db inspection-copy keys were omitted. Callers that need a real set
     * must use {@link #boundBlocksInspectionCopySet()} / {@link #blocksDbAccess()},
     * which fail closed in that case.
     */
    public SqliteReadOnlyOpener.InspectionCopySet blocksInspectionCopySet() { return blocksInspectionCopySet; }
    public SqliteReadOnlyOpener.InspectionCopySet coreInspectionCopySet() { return coreInspectionCopySet; }
    public Path gatewayBlocksRoot() { return gatewayBlocksRoot; }
    public URI workerBaseUri() { return workerBaseUri; }
    public URI gatewayBaseUri() { return gatewayBaseUri; }
    public boolean isolatedVerificationMode() { return isolatedVerificationMode; }
    public boolean advertiseChunkSplit() { return advertiseChunkSplit; }
    public List<String> protectedWorlds() { return protectedWorlds; }
    /** Token master secret; callers must never log this value. */
    public String textureTokenMasterSecret() { return textureTokenMasterSecret; }
    /** Worker loopback secret; callers must never log this value. */
    public String workerSecret() { return workerSecret; }
    /** Gateway media secret; callers must never log this value. */
    public String gatewayMediaSecret() { return gatewayMediaSecret; }

    /** Live Core DB path when configured (enables live-vs-copy binding); empty otherwise. */
    public Optional<Path> coreDbPath() {
        return Optional.ofNullable(coreDbPath);
    }

    /**
     * Rank-7 HMAC secret bytes (defensive copy), or null when neither secret form
     * was configured. Callers must never log the returned bytes; a null secret
     * fails the rank-7 attestation closed in the plugin lane.
     */
    public byte[] upstreamDrainHmacSecret() {
        return upstreamDrainHmacSecret == null ? null : upstreamDrainHmacSecret.clone();
    }

    public boolean hasUpstreamDrainHmacSecret() {
        return upstreamDrainHmacSecret != null && upstreamDrainHmacSecret.length > 0;
    }

    /**
     * Blocks copy set bound from the live source (P1-7): refuses unless the live
     * Blocks DB and the inspection copy are byte-identical at bind time.
     */
    public SqliteReadOnlyOpener.InspectionCopySet boundBlocksInspectionCopySet() throws IOException {
        if (blocksInspectionCopySet == null) {
            throw new IOException("Blocks inspection copy is not configured in INIT_EMPTY mode "
                    + "(fail-closed: no existing-history classification access)");
        }
        return SqliteReadOnlyOpener.InspectionCopySet.bindFromLiveSource(
                blocksInspectionCopySet.inspectionCopySetId(),
                blocksInspectionCopySet.sourceGenerationProof(),
                blocksDbPath, blocksInspectionCopySet.dbPath());
    }

    /**
     * Core copy set bound for startup use (P1-7): from the live source when a
     * Core DB path is configured, otherwise bound to the copy file's own
     * identity + SHA-256 (never the legacy unbound set).
     */
    public SqliteReadOnlyOpener.InspectionCopySet boundCoreInspectionCopySet() throws IOException {
        if (coreDbPath != null) {
            return SqliteReadOnlyOpener.InspectionCopySet.bindFromLiveSource(
                    coreInspectionCopySet.inspectionCopySetId(),
                    coreInspectionCopySet.sourceGenerationProof(),
                    coreDbPath, coreInspectionCopySet.dbPath());
        }
        return SqliteReadOnlyOpener.InspectionCopySet.bind(
                coreInspectionCopySet.inspectionCopySetId(),
                coreInspectionCopySet.sourceGenerationProof(),
                coreInspectionCopySet.dbPath(), null);
    }

    /** Core copy set bound to the copy file alone (runtime evidence reads; no live-source hashing). */
    public SqliteReadOnlyOpener.InspectionCopySet boundCoreCopyOnlySet() throws IOException {
        return SqliteReadOnlyOpener.InspectionCopySet.bind(
                coreInspectionCopySet.inspectionCopySetId(),
                coreInspectionCopySet.sourceGenerationProof(),
                coreInspectionCopySet.dbPath(), null);
    }

    /**
     * Startup-classification access route over the bound Blocks inspection copy
     * set. Binding failure is fail-closed (the classifier caller halts).
     */
    public dev.fugu.blocks.anchor.StartupClassifier.BlocksDbAccess blocksDbAccess() {
        if (blocksInspectionCopySet == null) {
            throw new IllegalStateException("Blocks inspection copy is not configured in INIT_EMPTY mode "
                    + "(fail-closed: existing-history classification requires a bound inspection copy)");
        }
        try {
            return dev.fugu.blocks.anchor.StartupClassifier.BlocksDbAccess.inspectionCopy(
                    blocksDbPath, boundBlocksInspectionCopySet());
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Blocks inspection copy binding failed (fail-closed): " + ex.getMessage(), ex);
        }
    }
}
