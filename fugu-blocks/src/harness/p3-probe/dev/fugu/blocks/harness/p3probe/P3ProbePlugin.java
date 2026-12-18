package dev.fugu.blocks.harness.p3probe;

import dev.fugu.api.currency.CurrencyService;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-233b P3 E2E probe plugin (Lane V, runtime-compiled, isolated only).
 *
 * <p>Opens no listening port. A single daemon poller (200 ms) watches
 * {@code <probe.dir>/command.properties} ({@code commandId}, {@code caseId},
 * {@code label}), executes each new command exactly once against the live
 * FuguBlocks instance, and writes {@code <probe.dir>/result-<commandId>.json}
 * (schema {@code b233b-p3-probe-result/v1}, UTF-8 without BOM, temp file +
 * atomic rename). {@code onDisable} atomically writes
 * {@code p3-probe-disabled.json}. Command dispatch is tolerant about which
 * property carries the command token ({@code command}/{@code caseId}/
 * {@code label}/{@code commandId}), because the runner wires may encode the
 * token in any of them; the derived command is always echoed in the result.
 */
public final class P3ProbePlugin extends JavaPlugin {

    private static final long POLL_INTERVAL_MS = 200L;
    private static final List<String> COMMAND_TOKENS = List.of(
            "P3-ADMIN-DELETE-BLOCKED", "P3-GIVE-MATERIALS", "P3-TOKEN-OBSERVE",
            "P3-TOMBSTONE-BREAK", "P3-DELETE-ADMIN", "P3-PHYSICAL", "P3-OBSERVE",
            "P3-PLACE", "P3-FINAL", "P3-INIT");

    private volatile boolean running;
    private volatile Thread poller;
    private volatile P3Support.Live live;
    private volatile Path probeDirPath;
    private volatile P3CoreCopyRefresher coreCopyRefresher;
    private volatile RegisteredServiceProvider<CurrencyService> replacedCoreCurrencyProvider;
    private final Set<String> handledCommandIds = ConcurrentHashMap.newKeySet();
    private final AtomicInteger commandCount = new AtomicInteger(0);
    private final ThreadLocal<Boolean> worldSaveFlushActive = ThreadLocal.withInitial(() -> Boolean.FALSE);

    @Override
    public void onEnable() {
        String probeDirValue = System.getProperty(P3Support.PROP_PROBE_DIR);
        if (probeDirValue == null || probeDirValue.isBlank()) {
            getLogger().severe("[FuguBlocksP3Probe] FUGU_P3_PROBE_DISABLED reason=missing-"
                    + P3Support.PROP_PROBE_DIR);
            return;
        }
        Path probeDir = Path.of(probeDirValue).toAbsolutePath().normalize();
        probeDirPath = probeDir;
        try {
            Files.createDirectories(probeDir);
            Path shared = probeDir.resolve(P3Support.SHARED_STATE_FILE);
            Path own = probeDir.resolve(P3Support.PROBE_STATE_FILE);
            if (!Files.isRegularFile(shared) && !Files.isRegularFile(own)) {
                P3Support.writeJsonAtomic(shared, new LinkedHashMap<>());
                P3Support.writeJsonAtomic(own, new LinkedHashMap<>());
            }
        } catch (IOException ex) {
            getLogger().severe("[FuguBlocksP3Probe] FUGU_P3_PROBE_DISABLED reason=probe-dir-"
                    + "uncreatable: " + ex.getMessage());
            return;
        }
        installCoreCopyRefresher();
        Bukkit.getPluginManager().registerEvents(new PlayerJoinDataInitializer(), this);
        running = true;
        Thread thread = new Thread(() -> pollLoop(probeDir), "fugu-p3-probe-command-poller");
        thread.setDaemon(true);
        poller = thread;
        thread.start();
        getLogger().info("[FuguBlocksP3Probe] FUGU_P3_PROBE_READY runId="
                + P3Support.trimToNull(System.getProperty(P3Support.PROP_RUN_ID))
                + " runExecutionId="
                + P3Support.trimToNull(System.getProperty(P3Support.PROP_RUN_EXECUTION_ID)));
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
        // Capture the refresher snapshot BEFORE uninstall clears the static
        // active instance; reading the statics after uninstall would always
        // report installed=false with zero counts in the disabled marker.
        boolean refresherInstalled = P3CoreCopyRefresher.isInstalled();
        int refreshSuccessCount = P3CoreCopyRefresher.refreshSuccessCount();
        int refreshFailureCount = P3CoreCopyRefresher.refreshFailureCount();
        uninstallCoreCopyRefresher();
        Path dir = probeDirPath;
        if (dir == null) {
            String value = System.getProperty(P3Support.PROP_PROBE_DIR);
            dir = value == null || value.isBlank() ? null
                    : Path.of(value).toAbsolutePath().normalize();
        }
        if (dir != null) {
            try {
                Files.createDirectories(dir);
                Map<String, Object> marker = new LinkedHashMap<>();
                marker.put("schema", "b233b-p3-probe-disabled/v1");
                marker.put("runId", runIdValue(null));
                marker.put("runExecutionId", runExecutionIdValue(null));
                marker.put("commandCount", Long.valueOf(commandCount.get()));
                marker.put("disabledAtUtc", Instant.now().toString());
                marker.put("probeReadyLogged", Boolean.TRUE);
                marker.put("coreCopyRefresherInstalled",
                        Boolean.valueOf(refresherInstalled));
                marker.put("coreCopyRefreshCount",
                        Integer.valueOf(refreshSuccessCount));
                marker.put("coreCopyRefreshFailures",
                        Integer.valueOf(refreshFailureCount));
                P3Support.writeJsonAtomic(dir.resolve("p3-probe-disabled.json"), marker);
            } catch (Exception ex) {
                getLogger().warning("[FuguBlocksP3Probe] disabled marker write failed: "
                        + ex.getMessage());
            }
        }
    }

    private final class PlayerJoinDataInitializer implements Listener {
        @EventHandler
        public void onPlayerJoin(PlayerJoinEvent event) {
            Player player = event.getPlayer();
            try {
                // Fresh bots have no .dat until the first save; flush the normal
                // Paper player-data image so the approved Phase-1 probe can read
                // a READABLE_CLEAN_NO_CUSTOM_MARKERS file on first claim.
                player.saveData();
                getLogger().info("[FuguBlocksP3Probe] player data flushed on join player="
                        + player.getName() + " uuid=" + player.getUniqueId());
            } catch (Throwable ex) {
                getLogger().warning("[FuguBlocksP3Probe] player data flush on join failed player="
                        + player.getName() + ": " + P3Support.err(ex));
            }
        }

        @EventHandler
        public void onWorldSave(WorldSaveEvent event) {
            if (Boolean.TRUE.equals(worldSaveFlushActive.get())) {
                return;
            }
            // Bukkit World.save() passes flush=false to Paper's ServerLevel.save,
            // so the production writer's world.save() can return while region
            // writes are still running asynchronously. Force the synchronous
            // flush path (save(true)) inside the save event, before the outer
            // save continues, so the on-disk .mca matches the in-memory chunk
            // before the production .mca proof and anchor publish read it.
            worldSaveFlushActive.set(Boolean.TRUE);
            try {
                event.getWorld().save(true);
                getLogger().info("[FuguBlocksP3Probe] world save flush forced save(true) world="
                        + event.getWorld().getName());
            } catch (Throwable ex) {
                getLogger().warning("[FuguBlocksP3Probe] world save flush failed: "
                        + P3Support.err(ex));
            } finally {
                worldSaveFlushActive.set(Boolean.FALSE);
            }
        }
    }

    private void installCoreCopyRefresher() {
        try {
            String liveValue = System.getProperty("fugu.core.live.db");
            String copyValue = System.getProperty("fugu.core.inspection.copy");
            if (liveValue == null || liveValue.isBlank()
                    || copyValue == null || copyValue.isBlank()) {
                getLogger().warning("[FuguBlocksP3Probe] core copy refresher skipped: "
                        + "fugu.core.live.db/fugu.core.inspection.copy missing");
                return;
            }
            RegisteredServiceProvider<CurrencyService> existing =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            if (existing == null || existing.getProvider() == null) {
                getLogger().warning("[FuguBlocksP3Probe] core copy refresher skipped: "
                        + "CurrencyService provider missing");
                return;
            }
            CurrencyService original = existing.getProvider();
            if (original instanceof P3CoreCopyRefresher) {
                return;
            }
            Path livePath = Path.of(liveValue).toAbsolutePath().normalize();
            Path copyPath = Path.of(copyValue).toAbsolutePath().normalize();
            P3CoreCopyRefresher wrapper = new P3CoreCopyRefresher(original, livePath, copyPath,
                    message -> getLogger().info("[FuguBlocksP3Probe] " + message));
            Bukkit.getServicesManager().unregister(CurrencyService.class, original);
            Bukkit.getServicesManager().register(
                    CurrencyService.class, wrapper, this, ServicePriority.Highest);
            coreCopyRefresher = wrapper;
            replacedCoreCurrencyProvider = existing;
            P3CoreCopyRefresher.setActive(wrapper);
            getLogger().info("[FuguBlocksP3Probe] Core approved inspection copy producer installed "
                    + "(delegates to real FuguCore CurrencyService)");
        } catch (Throwable ex) {
            getLogger().warning("[FuguBlocksP3Probe] core copy refresher install failed: "
                    + P3Support.err(ex));
        }
    }

    private void uninstallCoreCopyRefresher() {
        P3CoreCopyRefresher wrapper = coreCopyRefresher;
        RegisteredServiceProvider<CurrencyService> previous = replacedCoreCurrencyProvider;
        coreCopyRefresher = null;
        replacedCoreCurrencyProvider = null;
        if (wrapper != null) {
            try {
                Bukkit.getServicesManager().unregister(CurrencyService.class, wrapper);
            } catch (Throwable ignored) {
                // Best-effort restore during shutdown.
            }
            if (P3CoreCopyRefresher.active() == wrapper) {
                P3CoreCopyRefresher.setActive(null);
            }
        }
        // onDisable path: never leave a stale static active refresher behind
        // (paranoia for the wrapper==null case where active was set elsewhere).
        if (coreCopyRefresher == null) {
            P3CoreCopyRefresher.setActive(null);
        }
        if (previous != null && previous.getProvider() != null) {
            try {
                Plugin providerPlugin = previous.getPlugin();
                if (providerPlugin != null) {
                    Bukkit.getServicesManager().register(
                            CurrencyService.class, previous.getProvider(), providerPlugin,
                            previous.getPriority());
                }
            } catch (Throwable ignored) {
                // Shutdown ordering may already have unregistered the original.
            }
        }
    }

    private void pollLoop(Path probeDir) {
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                pollOnce(probeDir);
            } catch (Throwable ex) {
                getLogger().warning("[FuguBlocksP3Probe] poll iteration failed: "
                        + P3Support.err(ex));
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
            getLogger().warning("[FuguBlocksP3Probe] command.properties unreadable: "
                    + ex.getMessage());
            return;
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (String name : props.stringPropertyNames()) {
            values.put(name, props.getProperty(name));
        }
        String commandId = P3Support.trimToNull(values.get("commandId"));
        if (commandId == null || handledCommandIds.contains(commandId)) {
            return;
        }
        Path resultFile = probeDir.resolve("result-" + sanitizeFileToken(commandId) + ".json");
        if (Files.isRegularFile(resultFile)) {
            handledCommandIds.add(commandId);
            return;
        }
        if (!handledCommandIds.add(commandId)) {
            return;
        }
        commandCount.incrementAndGet();
        Map<String, Object> result = executeCommand(values, commandId);
        try {
            P3Support.writeJsonAtomic(resultFile, result);
            getLogger().info("[FuguBlocksP3Probe] result written commandId=" + commandId
                    + " command=" + result.get("command") + " ok=" + result.get("ok"));
        } catch (IOException ex) {
            getLogger().severe("[FuguBlocksP3Probe] failed to write result commandId=" + commandId
                    + ": " + ex.getMessage());
        }
    }

    private Map<String, Object> executeCommand(Map<String, String> values, String commandId) {
        P3Support.Checks checks = new P3Support.Checks();
        String error = null;
        String command = deriveCommand(values);
        String label = P3Support.trimToNull(values.get("label"));
        String sublabel = deriveSublabel(values, label);
        Map<String, Object> afterImage = new LinkedHashMap<>();
        P3Support.Live ctx = null;
        try {
            ctx = liveContext();
            if (command == null) {
                checks.add("unknown_command", false, P3Support.obs(
                        "caseId", values.get("caseId"), "label", label,
                        "commandId", commandId, "supported", COMMAND_TOKENS));
            } else {
                Map<String, Object> image = dispatch(ctx, command, sublabel, label, values, checks);
                if (image != null) {
                    afterImage = image;
                }
                if (checks.items.isEmpty()) {
                    checks.add("handler_produced_no_checks", false,
                            P3Support.obs("command", command));
                }
            }
        } catch (Throwable ex) {
            error = P3Support.err(ex);
            checks.add("handler_exception", false,
                    P3Support.obs("command", command, "exception", P3Support.err(ex)));
            getLogger().warning("[FuguBlocksP3Probe] handler failed command=" + command
                    + " commandId=" + commandId + ": " + error);
        }
        if (afterImage.isEmpty() && ctx != null) {
            try {
                afterImage = P3Support.afterImage(ctx, label == null ? command : label, Map.of());
            } catch (Throwable ignored) {
                // The exception/error fields still describe the failure.
            }
        }
        boolean ok = error == null && checks.allPassed();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", "b233b-p3-probe-result/v1");
        result.put("commandId", commandId);
        String caseId = P3Support.trimToNull(values.get("caseId"));
        result.put("caseId", caseId == null ? "P3-E2E" : caseId);
        result.put("command", command == null ? "unknown" : command);
        result.put("runId", runIdValue(values));
        result.put("runExecutionId", runExecutionIdValue(values));
        result.put("label", label == null ? (command == null ? "unknown" : command) : label);
        result.put("ok", Boolean.valueOf(ok));
        List<Object> checkMaps = new ArrayList<>();
        for (P3Support.Checks.Check check : checks.items) {
            checkMaps.add(check.toMap());
        }
        result.put("checks", checkMaps);
        result.put("error", error);
        result.put("afterImage", afterImage);
        return result;
    }

    private Map<String, Object> dispatch(P3Support.Live ctx, String command, String sublabel,
            String label, Map<String, String> values, P3Support.Checks checks) throws Exception {
        return switch (command) {
            case "P3-INIT" -> P3Cases.p3Init(ctx, checks, label, values);
            case "P3-OBSERVE" -> P3Cases.p3Observe(ctx, checks, label);
            case "P3-GIVE-MATERIALS" -> P3Cases.p3GiveMaterials(ctx, checks, label);
            case "P3-PLACE" -> P3Cases.p3Place(ctx, checks, sublabel, label);
            case "P3-PHYSICAL" -> P3Cases.p3Physical(ctx, checks, label);
            case "P3-ADMIN-DELETE-BLOCKED" -> P3CasesAdmin.p3AdminDeleteBlocked(ctx, checks, label);
            case "P3-DELETE-ADMIN" -> P3CasesAdmin.p3DeleteAdmin(ctx, checks, label);
            case "P3-TOKEN-OBSERVE" -> P3CasesAdmin.p3TokenObserve(ctx, checks, label);
            case "P3-TOMBSTONE-BREAK" -> P3CasesAdmin.p3TombstoneBreak(ctx, checks, label);
            case "P3-FINAL" -> P3CasesAdmin.p3Final(ctx, checks, label);
            default -> {
                checks.add("unknown_command", false,
                        P3Support.obs("command", command, "supported", COMMAND_TOKENS));
                yield P3Support.afterImage(ctx, label, Map.of());
            }
        };
    }

    private P3Support.Live liveContext() throws Exception {
        P3Support.Live ctx = live;
        if (ctx == null) {
            ctx = P3Support.loadLive(this);
            live = ctx;
        }
        return ctx;
    }

    private String runIdValue(Map<String, String> values) {
        String fromSys = P3Support.trimToNull(System.getProperty(P3Support.PROP_RUN_ID));
        if (fromSys != null) {
            return fromSys;
        }
        if (values != null) {
            String fromProps = P3Support.trimToNull(values.get("runId"));
            if (fromProps != null) {
                return fromProps;
            }
        }
        return "unknown";
    }

    private String runExecutionIdValue(Map<String, String> values) {
        String fromSys =
                P3Support.trimToNull(System.getProperty(P3Support.PROP_RUN_EXECUTION_ID));
        if (fromSys != null) {
            return fromSys;
        }
        if (values != null) {
            String fromProps = P3Support.trimToNull(values.get("runExecutionId"));
            if (fromProps != null) {
                return fromProps;
            }
        }
        P3Support.Live ctx = live;
        if (ctx != null && ctx.config != null && ctx.config.runExecutionId() != null) {
            return ctx.config.runExecutionId();
        }
        return "unknown";
    }

    static String deriveCommand(Map<String, String> values) {
        for (String key : new String[] {"command", "case", "action", "op", "mode", "caseId"}) {
            String token = findToken(values.get(key));
            if (token != null) {
                return token;
            }
        }
        String label = values.get("label");
        String labelToken = findToken(label);
        if (labelToken != null) {
            return labelToken;
        }
        if (label != null) {
            String lowered = label.toLowerCase(Locale.ROOT);
            if (lowered.startsWith("after-")) {
                return "P3-OBSERVE";
            }
            if (lowered.contains("place-first") || lowered.contains("place-more")) {
                return "P3-PLACE";
            }
        }
        String fromId = findToken(values.get("commandId"));
        if (fromId != null) {
            return fromId;
        }
        // Last resort: any property value carrying a known token.
        for (String value : values.values()) {
            String token = findToken(value);
            if (token != null) {
                return token;
            }
        }
        // Bare-suffix fallback (label="init"/"physical"/... with opaque ids).
        String suffixHaystack = ((label == null ? "" : label) + " "
                + values.getOrDefault("caseId", "")).toUpperCase(Locale.ROOT).replace('_', '-');
        String[][] suffixes = {
                {"ADMIN-DELETE-BLOCKED", "P3-ADMIN-DELETE-BLOCKED"},
                {"GIVE-MATERIALS", "P3-GIVE-MATERIALS"},
                {"TOKEN-OBSERVE", "P3-TOKEN-OBSERVE"},
                {"TOMBSTONE-BREAK", "P3-TOMBSTONE-BREAK"},
                {"DELETE-ADMIN", "P3-DELETE-ADMIN"},
                {"PHYSICAL", "P3-PHYSICAL"},
                {"OBSERVE", "P3-OBSERVE"},
                {"PLACE", "P3-PLACE"},
                {"FINAL", "P3-FINAL"},
                {"INIT", "P3-INIT"},
        };
        for (String[] suffix : suffixes) {
            if (suffixHaystack.contains(suffix[0])) {
                return suffix[1];
            }
        }
        return null;
    }

    private static String findToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('_', '-');
        for (String token : COMMAND_TOKENS) {
            if (normalized.contains(token)) {
                return token;
            }
        }
        return null;
    }

    static String deriveSublabel(Map<String, String> values, String label) {
        List<String> haystacks = new ArrayList<>();
        haystacks.add(label);
        haystacks.add(values.get("sublabel"));
        haystacks.add(values.get("place"));
        haystacks.add(values.get("phase"));
        for (String value : haystacks) {
            if (value == null) {
                continue;
            }
            String lowered = value.toLowerCase(Locale.ROOT);
            if (lowered.contains("place-more")) {
                return "place-more";
            }
            if (lowered.contains("place-first")) {
                return "place-first";
            }
        }
        return null;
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
