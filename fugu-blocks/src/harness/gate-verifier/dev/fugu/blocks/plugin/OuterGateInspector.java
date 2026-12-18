package dev.fugu.blocks.plugin;

import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.StartupClassifier;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.model.StartupClassificationReport;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Lane V outer-gate inspector for B-233b N-* gate rejection tests (plan
 * B-233b-N-GATES-RUN section 2.2 item 1).
 *
 * <p>Runs the production {@link StartupClassifier#classifyDetailed} against a
 * temporary bound inspection copy of {@code blocks-db/blocks.db} with real
 * Step-4 inputs mirroring {@code FuguBlocksPlugin.computeStep4Inputs} exactly
 * (Core copy, Gateway area, world region, player data, expired-draft
 * candidates on the inspection copy). The production Step-4 helpers are
 * package-private statics of {@code FuguBlocksPlugin}; this class stays in
 * package {@code dev.fugu.blocks.plugin} and invokes them reflectively
 * because the Lane V compile classpath is the production Blocks jar + FuguCore
 * jar + sqlite-jdbc jar only (the same classpath as the seeded-baseline
 * verifier compile), which does not contain the Paper API supertypes of
 * {@code FuguBlocksPlugin} ({@code JavaPlugin} / {@code PluginMessageListener})
 * that a direct compile-time reference would require. At run time the
 * supplied classpath must therefore also carry the Paper API/runtime
 * libraries so the production plugin class can be loaded. The original DB,
 * the external WAL/mirror and every other live file are only read;
 * before/after SHA-256 values are recorded and self-checked. The temporary
 * copy is deleted on exit. The clock is always the real clock
 * ({@code System.currentTimeMillis()/1000}).
 *
 * <p>Output: canonical compact UTF-8 (no BOM) JSON, schema
 * {@code b233b-outer-gate-inspection/v1}. Exit 0 when the classification
 * completed (regardless of the halt found); exit 1 when the inspection
 * itself failed after writing a {@code completed=false} report; exit 2 for
 * argument or output-write failures.
 */
public final class OuterGateInspector {

    private static final String SCHEMA = "b233b-outer-gate-inspection/v1";
    private static final String COPY_SET_ID = "b233b-outer-gate-inspector";
    private static final String COPY_SET_PROOF = "b233b-outer-gate-inspection/v1";

    private OuterGateInspector() {
    }

    public static void main(String[] args) {
        int exit = run(args);
        if (exit != 0) {
            System.exit(exit);
        }
    }

    private static int run(String[] args) {
        Map<String, String> opts = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String flag = args[i];
            if (!flag.startsWith("--") || i + 1 >= args.length) {
                System.err.println("OUTER_GATE_INSPECTION_FAILED bad argument: " + flag);
                return 2;
            }
            switch (flag) {
                case "--work-dir", "--out", "--deployment-id", "--control-epoch" -> {
                    if (opts.put(flag, args[++i]) != null) {
                        System.err.println("OUTER_GATE_INSPECTION_FAILED duplicate argument: " + flag);
                        return 2;
                    }
                }
                default -> {
                    System.err.println("OUTER_GATE_INSPECTION_FAILED unknown argument: " + flag);
                    return 2;
                }
            }
        }
        String workDirText = opts.get("--work-dir");
        String outText = opts.get("--out");
        String deploymentId = opts.get("--deployment-id");
        String controlEpochText = opts.get("--control-epoch");
        if (isBlank(workDirText) || isBlank(outText) || isBlank(deploymentId) || isBlank(controlEpochText)) {
            System.err.println("OUTER_GATE_INSPECTION_FAILED missing required --work-dir/--out/--deployment-id/--control-epoch");
            return 2;
        }
        final long controlEpoch;
        try {
            controlEpoch = Long.parseLong(controlEpochText.trim());
        } catch (NumberFormatException ex) {
            System.err.println("OUTER_GATE_INSPECTION_FAILED --control-epoch is not an integer: " + controlEpochText);
            return 2;
        }

        Path workDir = Path.of(workDirText).toAbsolutePath().normalize();
        Path out = Path.of(outText).toAbsolutePath().normalize();
        Path blocksDb = workDir.resolve(Path.of("blocks-db", "blocks.db"));
        Path anchorDir = workDir.resolve("external-anchor");
        Path wal = anchorDir.resolve(ExternalWalStore.WAL_FILE_NAME);
        Path mirror = anchorDir.resolve(ExternalWalStore.MIRROR_FILE_NAME);
        Path coreCopy = workDir.resolve(Path.of("inspection", "fugu-core-inspection.db"));
        Path gatewayRoot = workDir.resolve("blocks-root");
        Path worldFolder = workDir.resolve(Path.of("world", "dimensions", "minecraft", "overworld"));

        List<String> errors = new ArrayList<>();
        String blocksBefore = shaOrNull(blocksDb, errors, "blocksDbSha256Before");
        String walBefore = shaOrNull(wal, errors, "externalWalSha256Before");
        String mirrorBefore = shaOrNull(mirror, errors, "externalMirrorSha256Before");

        StartupClassifier.ClassificationDetail detail = null;
        StartupClassifier.Step4Inputs step4Inputs = null;
        List<StartupClassifier.ExpiredDraftCandidate> candidates = List.of();
        boolean completed = false;

        Path tmpDir = null;
        Path copyPath = null;
        try {
            if (Files.isSymbolicLink(blocksDb)
                    || !Files.isRegularFile(blocksDb, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException(
                        "blocks-db/blocks.db missing or not a regular non-symlink file: " + blocksDb);
            }
            tmpDir = Files.createTempDirectory("b233b-outer-gate-inspector-");
            copyPath = tmpDir.resolve("blocks-inspection-copy.db");
            copyWithSidecars(blocksDb, copyPath);
            SqliteReadOnlyOpener.InspectionCopySet bound = SqliteReadOnlyOpener.InspectionCopySet.bind(
                    COPY_SET_ID, COPY_SET_PROOF, copyPath, blocksDb);

            // Real Step-4 inputs, mirroring FuguBlocksPlugin.computeStep4Inputs.
            // Package-private production helpers are invoked reflectively (see
            // class docs): the Lane V compile classpath has no Paper API.
            long nowSec = System.currentTimeMillis() / 1000L;
            Map<IndependentEvidenceArea, StartupClassifier.AreaAvailability> availability =
                    new EnumMap<>(IndependentEvidenceArea.class);
            List<String> anomalies = new ArrayList<>();
            Class<?> pluginClass = Class.forName("dev.fugu.blocks.plugin.FuguBlocksPlugin");
            AreaData core = invokeAreaInspection(
                    requiredMethod(pluginClass, "inspectCoreCopy", Path.class), coreCopy);
            availability.put(IndependentEvidenceArea.CORE, core.availability());
            anomalies.addAll(core.anomalies());
            AreaData gateway = invokeAreaInspection(
                    requiredMethod(pluginClass, "inspectGatewayArea", Path.class), gatewayRoot);
            availability.put(IndependentEvidenceArea.GATEWAY, gateway.availability());
            anomalies.addAll(gateway.anomalies());
            AreaData world = invokeAreaInspection(
                    requiredMethod(pluginClass, "inspectWorldRegion", Path.class), worldFolder);
            availability.put(IndependentEvidenceArea.WORLD, world.availability());
            anomalies.addAll(world.anomalies());
            AreaData players = invokeAreaInspection(
                    requiredMethod(pluginClass, "inspectPlayerData", Path.class, PlayerDatFileProbe.class),
                    worldFolder, new PlayerDatFileProbe());
            availability.put(IndependentEvidenceArea.PLAYERS, players.availability());
            anomalies.addAll(players.anomalies());
            try (Connection conn = SqliteReadOnlyOpener.openInspectionCopy(bound)) {
                Method expiredMethod = requiredMethod(pluginClass, "expiredDraftCandidates",
                        Connection.class, Path.class, long.class);
                @SuppressWarnings("unchecked")
                List<StartupClassifier.ExpiredDraftCandidate> found =
                        (List<StartupClassifier.ExpiredDraftCandidate>) invokeUnwrapped(
                                expiredMethod, conn, gatewayRoot, nowSec);
                candidates = found == null ? List.of() : found;
            } catch (Exception ex) {
                // Production computeStep4Inputs swallows this the same way
                // (empty candidate list); the classifier still decides on
                // Steps 0-3, so the inspection can complete. Recorded here.
                errors.add("expired-draft-candidates-failed:" + message(ex));
                candidates = List.of();
            }
            step4Inputs = new StartupClassifier.Step4Inputs(availability, anomalies, candidates);

            ExternalWalStore walStore = new ExternalWalStore(anchorDir, directory -> { });
            StartupClassifier classifier = new StartupClassifier(walStore, deploymentId, controlEpoch);
            detail = classifier.classifyDetailed(
                    StartupClassifier.BlocksDbAccess.inspectionCopy(blocksDb, bound), step4Inputs);
            completed = detail != null;
        } catch (Throwable ex) {
            errors.add("outer-gate-inspection-failed:" + ex.getClass().getSimpleName() + ":" + message(ex));
            completed = false;
        } finally {
            deleteWithSidecars(copyPath);
            if (tmpDir != null) {
                try {
                    Files.deleteIfExists(tmpDir);
                } catch (IOException ignored) {
                    // Best-effort cleanup of inspector-owned temp space.
                }
            }
        }

        String blocksAfter = shaOrNull(blocksDb, errors, "blocksDbSha256After");
        String walAfter = shaOrNull(wal, errors, "externalWalSha256After");
        String mirrorAfter = shaOrNull(mirror, errors, "externalMirrorSha256After");
        if (!Objects.equals(blocksBefore, blocksAfter)) {
            errors.add("original-changed-across-inspection:blocksDb");
            completed = false;
        }
        if (!Objects.equals(walBefore, walAfter)) {
            errors.add("original-changed-across-inspection:externalWal");
            completed = false;
        }
        if (!Objects.equals(mirrorBefore, mirrorAfter)) {
            errors.add("original-changed-across-inspection:externalMirror");
            completed = false;
        }
        if (detail == null) {
            completed = false;
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", SCHEMA);
        root.put("completed", completed);
        root.put("errors", List.copyOf(errors));
        HaltCode primary = detail == null ? null : detail.report().primaryHaltCode();
        root.put("primaryHaltCode", primary == null ? null : primary.haltCode());
        root.put("outerGateCode", primary == null ? null : primary.outerGateCode());
        root.put("step", primary == null ? null : primary.step());
        StartupClassificationReport report = detail == null ? null : detail.report();
        root.put("observedReasons", report == null ? List.of() : report.observedReasons());
        root.put("unobservableChecks", report == null ? List.of() : report.unobservableChecks());
        root.put("unresolvedReconciliation", report == null ? List.of() : report.unresolvedReconciliation());
        Map<String, Object> areaAvailability = new LinkedHashMap<>();
        if (step4Inputs != null) {
            for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
                StartupClassifier.AreaAvailability state = step4Inputs.areaAvailability().get(area);
                areaAvailability.put(area.name(), state == null ? null : state.name());
            }
        }
        root.put("areaAvailability", areaAvailability);
        root.put("externalAnomalies", detail == null ? List.of() : detail.externalAnomalies());
        List<Object> candidateObjects = new ArrayList<>();
        for (StartupClassifier.ExpiredDraftCandidate candidate : candidates) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("draftId", candidate.draftId());
            item.put("ownedItemCount", candidate.ownedItemCount());
            item.put("allStoredFinishedOpenClosed", candidate.allStoredFinishedOpenClosed());
            item.put("gatewayExpiresEpochSec", candidate.gatewayExpiresEpochSec());
            item.put("bootNowEpochSec", candidate.bootNowEpochSec());
            item.put("inventoryMatches", candidate.inventoryMatches());
            item.put("directoryAbsentProved", candidate.directoryAbsentProved());
            item.put("unfinishedRelatedCount", candidate.unfinishedRelatedCount());
            item.put("eligible", candidate.isEligible());
            candidateObjects.add(item);
        }
        root.put("expiredDraftCandidates", candidateObjects);
        root.put("eligibleExpiredDraftIds", detail == null ? List.of() : detail.eligibleOfflineExpiredDrafts());
        root.put("allExpiredDraftCandidateIds", detail == null ? List.of() : detail.allExpiredDraftCandidateIds());
        root.put("blocksDbSha256Before", blocksBefore);
        root.put("blocksDbSha256After", blocksAfter);
        root.put("externalWalSha256Before", walBefore);
        root.put("externalWalSha256After", walAfter);
        root.put("externalMirrorSha256Before", mirrorBefore);
        root.put("externalMirrorSha256After", mirrorAfter);

        try {
            writeTextAtomic(out, toJson(root));
        } catch (IOException ex) {
            System.err.println("OUTER_GATE_INSPECTION_FAILED cannot write out: " + message(ex));
            return 2;
        }
        System.out.println("OUTER_GATE_INSPECTION completed=" + completed
                + " primaryHaltCode=" + (primary == null ? "null" : primary.haltCode())
                + " step=" + (primary == null ? "null" : primary.step()));
        return completed ? 0 : 1;
    }

    /** Availability + anomalies extracted from a production AreaInspection. */
    private record AreaData(StartupClassifier.AreaAvailability availability, List<String> anomalies) {
    }

    private static Method requiredMethod(Class<?> owner, String name, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        Method method = owner.getDeclaredMethod(name, parameterTypes);
        method.setAccessible(true);
        return method;
    }

    private static Object invokeUnwrapped(Method method, Object... args) throws Exception {
        try {
            return method.invoke(null, args);
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw ex;
        }
    }

    private static AreaData invokeAreaInspection(Method method, Object... args) throws Exception {
        Object inspection = invokeUnwrapped(method, args);
        if (inspection == null) {
            throw new IllegalStateException("production Step4 helper returned null: " + method.getName());
        }
        return new AreaData(
                (StartupClassifier.AreaAvailability) accessor(inspection, "availability"),
                accessorStringList(inspection, "anomalies"));
    }

    private static Object accessor(Object target, String name) throws Exception {
        Method method = requiredMethod(target.getClass(), name);
        try {
            return method.invoke(target);
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw ex;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> accessorStringList(Object target, String name) throws Exception {
        Object value = accessor(target, name);
        if (value == null) {
            return List.of();
        }
        return (List<String>) value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String message(Throwable ex) {
        String text = ex.getMessage();
        if (text == null || text.isBlank()) {
            return ex.getClass().getSimpleName();
        }
        return text.replace('\n', ' ').replace('\r', ' ');
    }

    /** SHA-256 of a regular non-symlink file, or null when absent/not regular. */
    private static String shaOrNull(Path path, List<String> errors, String label) {
        try {
            if (Files.isSymbolicLink(path)) {
                errors.add(label + "-symlink:" + path);
                return null;
            }
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            return SqliteReadOnlyOpener.sha256Hex(path);
        } catch (Exception ex) {
            errors.add(label + "-failed:" + message(ex));
            return null;
        }
    }

    /** Byte-copies the DB plus any present sidecars of the same generation. */
    private static void copyWithSidecars(Path sourceDb, Path copyDb) throws IOException {
        for (String suffix : List.of("", "-wal", "-shm", "-journal")) {
            Path src = sourceDb.resolveSibling(sourceDb.getFileName() + suffix);
            Path dst = copyDb.resolveSibling(copyDb.getFileName() + suffix);
            if (Files.isSymbolicLink(src)) {
                throw new IllegalStateException("blocks sidecar is a symlink: " + suffix);
            }
            if (!Files.exists(src, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            if (!Files.isRegularFile(src, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("blocks sidecar not a regular file: " + suffix);
            }
            Files.copy(src, dst);
        }
    }

    private static void deleteWithSidecars(Path dbPath) {
        if (dbPath == null) {
            return;
        }
        for (String suffix : List.of("", "-wal", "-shm", "-journal")) {
            try {
                Files.deleteIfExists(dbPath.resolveSibling(dbPath.getFileName() + suffix));
            } catch (IOException ignored) {
                // Best-effort cleanup of inspector-owned temp space.
            }
        }
    }

    private static void writeTextAtomic(Path file, String content) throws IOException {
        Path parent = file.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path dir = parent == null ? Path.of(".").toAbsolutePath().normalize() : parent;
        String prefix = file.getFileName() == null ? "outer-gate-inspection" : file.getFileName().toString();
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

    // ------------------------------------------------------------------ JSON

    private static String toJson(Object value) {
        StringBuilder out = new StringBuilder();
        writeJsonValue(out, value);
        out.append('\n');
        return out.toString();
    }

    private static void writeJsonValue(StringBuilder out, Object value) {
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
                writeJsonValue(out, entry.getValue());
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
                writeJsonValue(out, item);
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
}
