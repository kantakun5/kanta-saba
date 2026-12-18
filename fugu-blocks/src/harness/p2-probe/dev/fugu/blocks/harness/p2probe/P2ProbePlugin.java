package dev.fugu.blocks.harness.p2probe;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-233b P2 runtime probe plugin (Lane V, layer-1 external, runtime-compiled).
 *
 * <p>On enable it starts a single daemon command-poller thread (no new
 * listening port). The runner writes {@code <probe.dir>/command.properties}
 * atomically; the poller (200 ms interval) detects each new {@code commandId}
 * exactly once, runs the matching case handler against the live FuguBlocks
 * instance, and writes {@code <probe.dir>/result-<commandId>.json} (UTF-8
 * without BOM, temp file then atomic rename). Successful startup always logs
 * {@code [FuguBlocksP2Probe] FUGU_P2_PROBE_READY case=<CaseId>} to the Paper
 * log. Handler failures are reported as {@code ok=false} results, never thrown
 * out of the poller.
 */
public final class P2ProbePlugin extends JavaPlugin {

    public static final String PROP_PROBE_DIR = "fugu.p2.probe.dir";
    public static final String PROP_CASE_ID = "fugu.p2.case.id";
    public static final String PROP_RUN_EXECUTION_ID = "fugu.p2.run.execution.id";
    private static final long POLL_INTERVAL_MS = 200L;

    private volatile boolean running;
    private volatile Thread poller;
    private volatile ProbeSupport.Live live;
    private final Set<String> handledCommandIds = ConcurrentHashMap.newKeySet();

    @Override
    public void onEnable() {
        String probeDirValue = System.getProperty(PROP_PROBE_DIR);
        String caseId = System.getProperty(PROP_CASE_ID, "unknown");
        if (probeDirValue == null || probeDirValue.isBlank()) {
            getLogger().severe("[FuguBlocksP2Probe] FUGU_P2_PROBE_DISABLED reason=missing-"
                    + PROP_PROBE_DIR);
            return;
        }
        Path probeDir = Path.of(probeDirValue).toAbsolutePath().normalize();
        try {
            Files.createDirectories(probeDir);
        } catch (IOException ex) {
            getLogger().severe("[FuguBlocksP2Probe] FUGU_P2_PROBE_DISABLED reason=probe-dir-"
                    + "uncreatable: " + ex.getMessage());
            return;
        }
        running = true;
        Thread thread = new Thread(() -> pollLoop(probeDir), "fugu-p2-probe-command-poller");
        thread.setDaemon(true);
        poller = thread;
        thread.start();
        getLogger().info("[FuguBlocksP2Probe] FUGU_P2_PROBE_READY case=" + caseId);
    }

    @Override
    public void onDisable() {
        running = false;
        Thread thread = poller;
        poller = null;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(2_000L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void pollLoop(Path probeDir) {
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                pollOnce(probeDir);
            } catch (Throwable ex) {
                getLogger().warning("[FuguBlocksP2Probe] poll iteration failed: "
                        + ProbeSupport.err(ex));
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void pollOnce(Path probeDir) {
        Path commandFile = probeDir.resolve("command.properties");
        if (!Files.isRegularFile(commandFile)) {
            return;
        }
        Properties props;
        try {
            props = loadProperties(commandFile);
        } catch (IOException ex) {
            getLogger().warning("[FuguBlocksP2Probe] command.properties unreadable: "
                    + ex.getMessage());
            return;
        }
        String commandId = trimToNull(props.getProperty("commandId"));
        if (commandId == null || handledCommandIds.contains(commandId)) {
            return;
        }
        Path resultFile = probeDir.resolve("result-" + sanitizeFileToken(commandId) + ".json");
        if (Files.isRegularFile(resultFile)) {
            handledCommandIds.add(commandId);
            return;
        }
        // Reserve the id before running so a concurrent/duplicate poll can
        // never execute the same command twice.
        if (!handledCommandIds.add(commandId)) {
            return;
        }
        String caseId = trimToNull(props.getProperty("caseId"));
        if (caseId == null) {
            caseId = trimToNull(System.getProperty(PROP_CASE_ID));
        }
        String runExecutionId = trimToNull(System.getProperty(PROP_RUN_EXECUTION_ID));
        if (runExecutionId == null) {
            runExecutionId = trimToNull(props.getProperty("runId"));
        }
        if (runExecutionId == null) {
            runExecutionId = "unknown";
        }
        Map<String, Object> result = executeCommand(caseId, commandId, runExecutionId);
        try {
            writeResult(resultFile, result);
            getLogger().info("[FuguBlocksP2Probe] result written commandId=" + commandId
                    + " case=" + caseId + " ok=" + result.get("ok"));
        } catch (IOException ex) {
            getLogger().severe("[FuguBlocksP2Probe] failed to write result commandId=" + commandId
                    + ": " + ex.getMessage());
        }
    }

    private Map<String, Object> executeCommand(String caseId, String commandId, String runExecutionId) {
        ProbeSupport.Checks checks = new ProbeSupport.Checks();
        String error = null;
        try {
            if (caseId == null || caseId.isBlank()) {
                throw new IllegalStateException("caseId missing in command.properties and "
                        + "system property " + PROP_CASE_ID);
            }
            ProbeSupport.Live ctx = liveContext();
            dispatch(ctx, caseId, checks);
            if (checks.items.isEmpty()) {
                checks.add("handler_produced_no_checks", false,
                        ProbeSupport.obs("caseId", caseId));
            }
        } catch (Throwable ex) {
            error = ProbeSupport.err(ex);
            checks.add("handler_exception", false,
                    ProbeSupport.obs("exception", ProbeSupport.err(ex)));
            getLogger().warning("[FuguBlocksP2Probe] handler failed case=" + caseId
                    + " commandId=" + commandId + ": " + error);
        }
        boolean ok = error == null && checks.allPassed();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", "b233b-p2-probe-result/v1");
        result.put("commandId", commandId);
        result.put("caseId", caseId == null ? "unknown" : caseId);
        result.put("runExecutionId", runExecutionId);
        result.put("ok", Boolean.valueOf(ok));
        List<Object> checkMaps = new java.util.ArrayList<>();
        for (ProbeSupport.Checks.Check check : checks.items) {
            checkMaps.add(check.toMap());
        }
        result.put("checks", checkMaps);
        result.put("error", error);
        return result;
    }

    private ProbeSupport.Live liveContext() throws Exception {
        ProbeSupport.Live ctx = live;
        if (ctx == null) {
            ctx = ProbeSupport.loadLive(this);
            live = ctx;
        }
        return ctx;
    }

    private void dispatch(ProbeSupport.Live ctx, String caseId, ProbeSupport.Checks checks)
            throws Exception {
        switch (caseId) {
            case "P2-01-ANCHOR" -> CasesAnchor.p2_01Anchor(ctx, checks);
            case "P2-01B-ANCHOR-ORPHAN" -> CasesAnchor.p2_01bAnchorOrphan(ctx, checks);
            case "P2-02-BASE-GUARD" -> CasesAnchor.p2_02BaseGuard(ctx, checks);
            case "P2-03-RUNTIME-GATE" -> CasesGate.p2_03RuntimeGate(ctx, checks);
            case "P2-06-PHYSICAL" -> CasesPhysical.p2_06Physical(ctx, checks);
            case "P2-07-FAILURE-CLASSES" -> CasesPhysical.p2_07FailureClasses(ctx, checks);
            case "P2-07B-LOCAL-UNKNOWN" -> CasesPhysical.p2_07bLocalUnknown(ctx, checks);
            case "P2-08-PLAYER-R01" -> CasesPlayer.p2_08PlayerR01(ctx, checks);
            case "P2-09-BREAK-R04" -> CasesPhysical.p2_09BreakR04(ctx, checks);
            case "P2-N01-CHUNK-SYNC" -> CasesChunk.p2N01ChunkSync(ctx, checks);
            case "P2-CONTRACT" -> CasesChunk.p2Contract(ctx, checks);
            default -> checks.add("unknown_case_id", false,
                    ProbeSupport.obs("caseId", caseId, "supported",
                            List.of("P2-01-ANCHOR", "P2-01B-ANCHOR-ORPHAN", "P2-02-BASE-GUARD",
                                    "P2-03-RUNTIME-GATE", "P2-06-PHYSICAL", "P2-07-FAILURE-CLASSES",
                                    "P2-07B-LOCAL-UNKNOWN", "P2-08-PLAYER-R01", "P2-09-BREAK-R04",
                                    "P2-N01-CHUNK-SYNC", "P2-CONTRACT")));
        }
    }

    private static Properties loadProperties(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException ex) {
            text = new String(bytes, Charset.forName("ISO-8859-1"));
        }
        Properties props = new Properties();
        try (java.io.Reader reader = new java.io.StringReader(text)) {
            props.load(reader);
        }
        return props;
    }

    private static void writeResult(Path target, Map<String, Object> result) throws IOException {
        Path dir = target.toAbsolutePath().normalize().getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        byte[] bytes = ProbeSupport.Json.encode(result).getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.createTempFile(dir, "result-", ".tmp");
        boolean moved = false;
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** Result file names use the command id verbatim when it is a safe token. */
    private static String sanitizeFileToken(String commandId) {
        StringBuilder sb = new StringBuilder(commandId.length());
        for (int i = 0; i < commandId.length(); i++) {
            char c = commandId.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.';
            sb.append(ok ? c : '_');
        }
        String token = sb.toString();
        return token.isBlank() ? "command" : token;
    }
}
