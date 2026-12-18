package dev.fugu.blocks.anchor;

import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.plugin.PlayerDatFileProbe;
import dev.fugu.blocks.verify.CoreSchemaVerifier;
import dev.fugu.blocks.world.RegionMcaFileReader;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Pure-Java INIT_EMPTY (fresh-empty) eligibility for B-233b BASELINE-INIT-EMPTY
 * (plan 6.1): proves, read-only, that this run may take the one-off fresh genesis
 * path instead of the existing-history classification. Writes nothing.
 *
 * <p>Order is fail-closed and deliberate: existing-history markers (Blocks DB /
 * sidecars, external WAL/mirror) are checked first and short-circuit to
 * {@code fallbackToExistingHistory=true} — a run with any existing anchor/DB must
 * return to the normal read-only classification and must never fresh-initialize.
 * Only with no such markers are the layer-2 manifest, the empty external-anchor
 * and gateway areas, every world folder's {@code .mca} custom markers, every
 * player {@code .dat}, and the Core inspection copy (layer A/B via
 * {@link CoreSchemaVerifier#verifyInitialEmpty}) all required to pass. Any single
 * shortfall is recorded as an {@code INIT_EMPTY_*} problem and makes the run
 * ineligible (the plugin lane then halts; it never falls through to genesis).
 */
public final class InitialEmptyEligibility {
    private InitialEmptyEligibility() {}

    /** Eligibility inputs bound from plugin config + the real disk areas. */
    public record Inputs(
            Path runInitManifestPath,
            Path blocksDbPath,
            Path externalAnchorDir,
            Path gatewayBlocksRoot,
            List<Path> worldFolders,
            Path playersDataDir,
            Path coreInspectionCopyPath,
            String coreCopySetId,
            String coreCopyGenerationProof,
            String deploymentId,
            long controlEpoch,
            String configProfileId,
            String runExecutionId,
            String sealedRestoreSetId) {
        public Inputs {
            // Keep null elements visible to evaluation (a null world folder is a
            // recorded problem, not a construction-time NPE).
            worldFolders = worldFolders == null
                    ? List.of()
                    : java.util.Collections.unmodifiableList(new ArrayList<>(worldFolders));
        }
    }

    /** Eligibility verdict: eligible, fallback-to-existing-history, problems, facts. */
    public record Result(
            boolean eligible,
            boolean fallbackToExistingHistory,
            List<String> problems,
            Map<String, String> facts) {
        public Result {
            problems = problems == null ? List.of() : List.copyOf(problems);
            if (facts == null) {
                facts = Map.of();
            } else {
                facts = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(facts));
            }
        }
    }

    private static final java.util.regex.Pattern SEALED_RESTORE_SET_ID_PATTERN =
            java.util.regex.Pattern.compile("^sealed-[0-9a-f]{32}$");

    /** Evaluates INIT_EMPTY eligibility. Never writes; never throws for disk/JSON problems. */
    public static Result evaluate(Inputs inputs) {
        List<String> problems = new ArrayList<>();
        Map<String, String> facts = new LinkedHashMap<>();
        if (inputs == null) {
            problems.add("INIT_EMPTY_INPUTS_MISSING");
            return new Result(false, false, problems, facts);
        }

        // --- 1. Existing-history fallback markers FIRST (short-circuit). ---
        List<String> fallbackMarkers = fallbackMarkers(inputs);
        if (!fallbackMarkers.isEmpty()) {
            facts.put("fallbackMarkers", String.join(",", fallbackMarkers));
            for (String marker : fallbackMarkers) {
                problems.add("INIT_EMPTY_FALLBACK_EXISTING_HISTORY:" + marker);
            }
            return new Result(false, true, problems, facts);
        }
        facts.put("fallbackMarkers", "");

        // --- 2. Layer-2 run-init manifest (strict JSON, exact bindings). ---
        checkManifest(inputs, problems, facts);

        // --- 3. Blocks DB path absent (fallback above already excludes real files). ---
        if (inputs.blocksDbPath() == null) {
            problems.add("INIT_EMPTY_BLOCKS_DB_PATH_MISSING");
        } else {
            facts.put("blocksDbAbsent", String.valueOf(!existsNoFollow(inputs.blocksDbPath())));
        }

        // --- 4. External anchor dir absent or an empty directory. ---
        checkExternalAnchorDir(inputs, problems, facts);

        // --- 5. Gateway blocks root: non-symlink directory, zero regular files. ---
        checkGatewayRoot(inputs, problems, facts);

        // --- 6. Every world folder exists and carries zero fugu_blocks: markers. ---
        checkWorldFolders(inputs, problems, facts);

        // --- 7. Player data: absent dir, or every .dat clean/owner-matched. ---
        checkPlayerData(inputs, problems, facts);

        // --- 8. Core inspection copy: bound copy set + INIT_EMPTY layer A/B pass. ---
        checkCoreCopy(inputs, problems, facts);

        boolean eligible = problems.isEmpty();
        facts.put("eligible", String.valueOf(eligible));
        facts.put("problemCount", String.valueOf(problems.size()));
        return new Result(eligible, false, problems, facts);
    }

    // ------------------------------------------------------------------ fallback

    private static List<String> fallbackMarkers(Inputs inputs) {
        List<String> markers = new ArrayList<>();
        Path blocksDbPath = inputs.blocksDbPath();
        if (blocksDbPath != null) {
            if (existsNoFollow(blocksDbPath)) {
                markers.add("blocks-db");
            }
            if (existsNoFollow(SqliteReadOnlyOpener.sidecar(blocksDbPath, "-wal"))) {
                markers.add("blocks-db-wal");
            }
            if (existsNoFollow(SqliteReadOnlyOpener.sidecar(blocksDbPath, "-shm"))) {
                markers.add("blocks-db-shm");
            }
        }
        Path externalAnchorDir = inputs.externalAnchorDir();
        if (externalAnchorDir != null) {
            if (existsNoFollow(externalAnchorDir.resolve(ExternalWalStore.WAL_FILE_NAME))) {
                markers.add("external-anchor-wal");
            }
            if (existsNoFollow(externalAnchorDir.resolve(ExternalWalStore.MIRROR_FILE_NAME))) {
                markers.add("external-anchor-mirror");
            }
        }
        return markers;
    }

    private static boolean existsNoFollow(Path path) {
        return path != null
                && (Files.exists(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path));
    }

    // ------------------------------------------------------------------ manifest

    private static void checkManifest(Inputs inputs, List<String> problems, Map<String, String> facts) {
        Path manifestPath = inputs.runInitManifestPath();
        if (manifestPath == null) {
            problems.add("INIT_EMPTY_MANIFEST_PATH_MISSING");
            return;
        }
        if (Files.isSymbolicLink(manifestPath)
                || !Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS)) {
            problems.add("INIT_EMPTY_MANIFEST_NOT_REGULAR_OR_SYMLINK:" + manifestPath);
            return;
        }
        String text;
        try {
            text = Files.readString(manifestPath, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ex) {
            problems.add("INIT_EMPTY_MANIFEST_UNREADABLE:" + ex.getMessage());
            return;
        }
        // PS 5.1 supervisor writes the manifest with a UTF-8 BOM; the strict parser rejects it.
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        Object parsed;
        try {
            // Strict JSON: duplicate keys, trailing data and floats are rejected here.
            parsed = BlockWireProtocol.parseStrictJson(text);
        } catch (RuntimeException ex) {
            problems.add("INIT_EMPTY_MANIFEST_INVALID_JSON:" + ex.getMessage());
            return;
        }
        if (!(parsed instanceof Map<?, ?> raw)) {
            problems.add("INIT_EMPTY_MANIFEST_NOT_OBJECT");
            return;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = (Map<String, Object>) raw;
        facts.put("manifestSchema", String.valueOf(manifest.get("schema")));
        expectString(manifest, "schema", "b233b-layer2-run-init-manifest/v1",
                "INIT_EMPTY_MANIFEST_SCHEMA", problems);
        expectString(manifest, "profile", "BASELINE-INIT-EMPTY",
                "INIT_EMPTY_MANIFEST_PROFILE", problems);
        expectString(manifest, "initMode", "INIT_EMPTY",
                "INIT_EMPTY_MANIFEST_INIT_MODE", problems);
        expectString(manifest, "configProfileId", inputs.configProfileId(),
                "INIT_EMPTY_MANIFEST_CONFIG_PROFILE_ID", problems);
        expectString(manifest, "runExecutionId", inputs.runExecutionId(),
                "INIT_EMPTY_MANIFEST_RUN_EXECUTION_ID", problems);
        expectString(manifest, "sealedRestoreSetId", inputs.sealedRestoreSetId(),
                "INIT_EMPTY_MANIFEST_SEALED_RESTORE_SET_ID", problems);
        Object sealed = manifest.get("sealedRestoreSetId");
        if (sealed instanceof String sealedText
                && !SEALED_RESTORE_SET_ID_PATTERN.matcher(sealedText).matches()) {
            problems.add("INIT_EMPTY_MANIFEST_SEALED_RESTORE_SET_ID_FORMAT");
        }
        if (!manifest.containsKey("injectedFault")) {
            problems.add("INIT_EMPTY_MANIFEST_INJECTED_FAULT_MISSING");
        } else if (manifest.get("injectedFault") != null) {
            problems.add("INIT_EMPTY_MANIFEST_INJECTED_FAULT_NOT_NULL");
        }
        if (!manifest.containsKey("injectedFaultKind")) {
            problems.add("INIT_EMPTY_MANIFEST_INJECTED_FAULT_KIND_MISSING");
        } else if (manifest.get("injectedFaultKind") != null) {
            problems.add("INIT_EMPTY_MANIFEST_INJECTED_FAULT_KIND_NOT_NULL");
        }
        if (!manifest.containsKey("outerGatesBypassed")) {
            problems.add("INIT_EMPTY_MANIFEST_OUTER_GATES_BYPASSED_MISSING");
        } else if (!(manifest.get("outerGatesBypassed") instanceof Boolean bypassed)) {
            problems.add("INIT_EMPTY_MANIFEST_OUTER_GATES_BYPASSED_TYPE");
        } else if (bypassed.booleanValue()) {
            problems.add("INIT_EMPTY_MANIFEST_OUTER_GATES_BYPASSED_NOT_FALSE");
        }
    }

    private static void expectString(
            Map<String, Object> manifest, String key, String expected, String label,
            List<String> problems) {
        if (!manifest.containsKey(key)) {
            problems.add(label + "_MISSING");
            return;
        }
        Object value = manifest.get(key);
        if (!(value instanceof String text)) {
            problems.add(label + "_TYPE");
            return;
        }
        if (expected == null || !expected.equals(text)) {
            problems.add(label + "_MISMATCH");
        }
    }

    // ------------------------------------------------------------------ areas

    private static void checkExternalAnchorDir(Inputs inputs, List<String> problems, Map<String, String> facts) {
        Path dir = inputs.externalAnchorDir();
        if (dir == null) {
            problems.add("INIT_EMPTY_EXTERNAL_ANCHOR_DIR_MISSING");
            facts.put("externalAnchorDirAbsent", "false");
            return;
        }
        if (Files.isSymbolicLink(dir)) {
            problems.add("INIT_EMPTY_EXTERNAL_ANCHOR_DIR_SYMLINK:" + dir);
            facts.put("externalAnchorDirAbsent", "false");
            return;
        }
        if (!existsNoFollow(dir)) {
            facts.put("externalAnchorDirAbsent", "true");
            return;
        }
        facts.put("externalAnchorDirAbsent", "false");
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            problems.add("INIT_EMPTY_EXTERNAL_ANCHOR_DIR_NOT_DIRECTORY:" + dir);
            return;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> entries = stream.sorted(Comparator.naturalOrder()).toList();
            facts.put("externalAnchorEntryCount", String.valueOf(entries.size()));
            if (!entries.isEmpty()) {
                problems.add("INIT_EMPTY_EXTERNAL_ANCHOR_DIR_NOT_EMPTY:" + dir
                        + " first=" + entries.get(0).getFileName());
            }
        } catch (IOException | RuntimeException ex) {
            problems.add("INIT_EMPTY_EXTERNAL_ANCHOR_DIR_UNREADABLE:" + ex.getMessage());
        }
    }

    private static void checkGatewayRoot(Inputs inputs, List<String> problems, Map<String, String> facts) {
        Path root = inputs.gatewayBlocksRoot();
        if (root == null) {
            problems.add("INIT_EMPTY_GATEWAY_ROOT_MISSING");
            facts.put("gatewayRegularFileCount", "0");
            return;
        }
        if (Files.isSymbolicLink(root)) {
            problems.add("INIT_EMPTY_GATEWAY_ROOT_SYMLINK:" + root);
            facts.put("gatewayRegularFileCount", "0");
            return;
        }
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            problems.add("INIT_EMPTY_GATEWAY_ROOT_NOT_DIRECTORY:" + root);
            facts.put("gatewayRegularFileCount", "0");
            return;
        }
        int regularFiles = 0;
        int symlinks = 0;
        String firstRegular = null;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.naturalOrder()).toList()) {
                if (path.equals(root)) {
                    continue;
                }
                if (Files.isSymbolicLink(path)) {
                    symlinks++;
                    problems.add("INIT_EMPTY_GATEWAY_SYMLINK:" + relativize(root, path));
                } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    regularFiles++;
                    if (firstRegular == null) {
                        firstRegular = relativize(root, path);
                    }
                } else if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    problems.add("INIT_EMPTY_GATEWAY_NOT_REGULAR:" + relativize(root, path));
                }
            }
        } catch (IOException | RuntimeException ex) {
            problems.add("INIT_EMPTY_GATEWAY_UNREADABLE:" + ex.getMessage());
        }
        facts.put("gatewayRegularFileCount", String.valueOf(regularFiles));
        facts.put("gatewaySymlinkCount", String.valueOf(symlinks));
        if (regularFiles > 0) {
            problems.add("INIT_EMPTY_GATEWAY_NOT_EMPTY:count=" + regularFiles + " first=" + firstRegular);
        }
    }

    private static String relativize(Path root, Path path) {
        try {
            return root.relativize(path).toString().replace('\\', '/');
        } catch (RuntimeException ex) {
            return path.toString();
        }
    }

    private static void checkWorldFolders(Inputs inputs, List<String> problems, Map<String, String> facts) {
        List<Path> worldFolders = inputs.worldFolders();
        if (worldFolders == null || worldFolders.isEmpty()) {
            problems.add("INIT_EMPTY_WORLD_FOLDERS_MISSING");
            facts.put("worldChunkCount", "0");
            facts.put("worldMarkerCount", "0");
            return;
        }
        int totalChunks = 0;
        int totalMarkers = 0;
        for (int i = 0; i < worldFolders.size(); i++) {
            Path worldFolder = worldFolders.get(i);
            if (worldFolder == null) {
                problems.add("INIT_EMPTY_WORLD_FOLDER_NULL:index=" + i);
                continue;
            }
            if (!Files.isDirectory(worldFolder, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(worldFolder)) {
                problems.add("INIT_EMPTY_WORLD_FOLDER_NOT_DIRECTORY:" + worldFolder);
                continue;
            }
            RegionMcaFileReader.CustomMarkerScan scan =
                    RegionMcaFileReader.scanCustomMarkers(worldFolder);
            totalChunks += scan.chunkCount();
            totalMarkers += scan.markerCount();
            if (!scan.readable()) {
                problems.add("INIT_EMPTY_WORLD_MCA_UNREADABLE:" + worldFolder + ":"
                        + (scan.error() != null ? scan.error() : "unreadable"));
            } else if (scan.markerCount() > 0) {
                problems.add("INIT_EMPTY_WORLD_CUSTOM_MARKERS:" + worldFolder
                        + ":count=" + scan.markerCount());
            }
        }
        facts.put("worldChunkCount", String.valueOf(totalChunks));
        facts.put("worldMarkerCount", String.valueOf(totalMarkers));
        facts.put("worldFolderCount", String.valueOf(worldFolders.size()));
    }

    private static void checkPlayerData(Inputs inputs, List<String> problems, Map<String, String> facts) {
        Path dir = inputs.playersDataDir();
        facts.put("playerDataFileCount", "0");
        facts.put("playerDataCleanCount", "0");
        if (dir == null || !existsNoFollow(dir)) {
            facts.put("playerDataDirAbsent", "true");
            return;
        }
        facts.put("playerDataDirAbsent", "false");
        if (Files.isSymbolicLink(dir)) {
            problems.add("INIT_EMPTY_PLAYERDATA_SYMLINK:" + dir);
            return;
        }
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            problems.add("INIT_EMPTY_PLAYERDATA_NOT_DIRECTORY:" + dir);
            return;
        }
        List<Path> entries;
        try (Stream<Path> stream = Files.list(dir)) {
            entries = stream.sorted(Comparator.naturalOrder()).toList();
        } catch (IOException | RuntimeException ex) {
            problems.add("INIT_EMPTY_PLAYERDATA_UNREADABLE:" + ex.getMessage());
            return;
        }
        Path levelRoot = levelRootForPlayerDataDir(dir);
        PlayerDatFileProbe probe = new PlayerDatFileProbe();
        int datFiles = 0;
        int clean = 0;
        for (Path entry : entries) {
            String name = entry.getFileName() == null ? "" : entry.getFileName().toString();
            if (!name.endsWith(".dat")) {
                continue;
            }
            datFiles++;
            if (Files.isSymbolicLink(entry)) {
                problems.add("INIT_EMPTY_PLAYERDATA_SYMLINK:" + name);
                continue;
            }
            if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                problems.add("INIT_EMPTY_PLAYERDATA_NOT_REGULAR:" + name);
                continue;
            }
            String base = name.substring(0, name.length() - ".dat".length());
            UUID uuid;
            try {
                uuid = UUID.fromString(base);
            } catch (RuntimeException ex) {
                problems.add("INIT_EMPTY_PLAYERDATA_NAME_INVALID:" + name);
                continue;
            }
            PlayerDatFileProbe.Probe result = probe.probe(levelRoot, uuid.toString());
            if (result.state() != PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS) {
                problems.add("INIT_EMPTY_PLAYERDATA_NOT_CLEAN:" + uuid + "=" + result.state());
            } else if (result.file() == null
                    || !result.file().toAbsolutePath().normalize()
                            .equals(entry.toAbsolutePath().normalize())) {
                problems.add("INIT_EMPTY_PLAYERDATA_FILE_MISMATCH:" + name);
            } else {
                clean++;
            }
        }
        facts.put("playerDataFileCount", String.valueOf(datFiles));
        facts.put("playerDataCleanCount", String.valueOf(clean));
    }

    /**
     * Level root that makes {@link PlayerDatFileProbe#probe} resolve this directory:
     * {@code <level>/players/data} -> level, {@code <level>/playerdata} -> level.
     * Any other shape falls back to the parent (probe then fails closed as not clean).
     */
    private static Path levelRootForPlayerDataDir(Path playersDataDir) {
        Path normalized = playersDataDir.normalize();
        Path fileName = normalized.getFileName();
        Path parent = normalized.getParent();
        if (fileName != null && parent != null && "data".equals(fileName.toString())
                && parent.getFileName() != null && "players".equals(parent.getFileName().toString())) {
            Path level = parent.getParent();
            return level == null ? normalized : level;
        }
        if (fileName != null && parent != null && "playerdata".equals(fileName.toString())) {
            return parent;
        }
        return parent == null ? normalized : parent;
    }

    private static void checkCoreCopy(Inputs inputs, List<String> problems, Map<String, String> facts) {
        Path copyPath = inputs.coreInspectionCopyPath();
        facts.put("coreCopyVerified", "false");
        if (copyPath == null) {
            problems.add("INIT_EMPTY_CORE_COPY_PATH_MISSING");
            return;
        }
        if (inputs.coreCopySetId() == null || inputs.coreCopySetId().isBlank()
                || inputs.coreCopyGenerationProof() == null
                || inputs.coreCopyGenerationProof().isBlank()) {
            problems.add("INIT_EMPTY_CORE_COPY_SET_UNBOUND");
            return;
        }
        if (Files.isSymbolicLink(copyPath)
                || !Files.isRegularFile(copyPath, LinkOption.NOFOLLOW_LINKS)) {
            problems.add("INIT_EMPTY_CORE_COPY_NOT_REGULAR_OR_SYMLINK:" + copyPath);
            return;
        }
        SqliteReadOnlyOpener.InspectionCopySet bound;
        try {
            bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                    inputs.coreCopySetId(), inputs.coreCopyGenerationProof(), copyPath, null);
        } catch (IOException | RuntimeException ex) {
            problems.add("INIT_EMPTY_CORE_COPY_BIND_FAILED:" + ex.getMessage());
            return;
        }
        CoreSchemaVerifier.VerificationResult verified;
        try {
            verified = CoreSchemaVerifier.verifyInitialEmpty(
                    copyPath, bound,
                    new CoreSchemaVerifier.ExpectedControl(inputs.deploymentId(), inputs.controlEpoch()));
        } catch (Exception ex) {
            // SQLException from opening the copy, or any runtime failure: fail closed.
            problems.add("INIT_EMPTY_CORE_VERIFY_UNREADABLE:" + ex.getMessage());
            return;
        }
        if (!verified.passed()) {
            for (String problem : verified.problems()) {
                problems.add("INIT_EMPTY_CORE_VERIFY_FAILED:" + problem);
            }
            if (verified.problems().isEmpty()) {
                problems.add("INIT_EMPTY_CORE_VERIFY_FAILED:unknown");
            }
            return;
        }
        facts.put("coreCopyVerified", "true");
        facts.put("coreTableCount", String.valueOf(verified.tableCounts().size()));
    }
}
