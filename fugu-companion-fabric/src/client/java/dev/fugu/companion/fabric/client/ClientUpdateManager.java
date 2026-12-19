package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.update.ClientChannel;
import dev.fugu.companion.client.update.SelfUpdatePlan;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Drives the detached helper JVM: writes {@code job.properties}, polls
 * {@code state.properties}, shows HUD/chat progress, runs the 5 second countdown and,
 * only at countdown completion, hands the in-memory launch info to the helper over
 * stdin. Launch values (above all the access token) are never written to disk or logs.
 */
final class ClientUpdateManager {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    static final long COUNTDOWN_MS = 5000L;
    private static final long POLL_MS = 250L;
    private static final long HELPER_RETRY_BASE_MS = 500L;
    private static final long HELPER_RETRY_MAX_MS = 5_000L;
    private static final int MAX_PHASE_RESTARTS = 6;
    private static final int MAX_TOTAL_RESTARTS = 24;
    private static final Object LOCK = new Object();

    private static Process helperProcess;
    private static Path helperJarPath;
    private static SelfUpdatePlan.Plan activePlan;
    private static Path updateDirPath;
    private static Path stateFilePath;
    private static Path jobFilePath;
    private static Path logFilePath;
    private static Path modJarPath;
    private static Path gameDirPath;
    private static String pageUrlText = ClientChannel.DEFAULT_PAGE_URL;
    private static volatile String phase = "";
    private static volatile long downloadedBytes;
    private static volatile long totalBytes;
    private static volatile String stateMessage = "";
    private static boolean readyAnnounced;
    private static boolean errorAnnounced;
    private static boolean countdownActive;
    private static long countdownEndMs;
    private static int lastCountdownSecond = -1;
    private static boolean stopRequested;
    private static long lastPollMs;
    private static long lastHelperLaunchMs;
    private static int phaseRestartAttempts;
    private static int totalHelperRestarts;
    private static String restartBaselinePhase = "";
    private static long nextHelperRetryAtMs;
    private static volatile long beginEpochMs;
    private static boolean rejoinSent;
    private static boolean rejoinSendFailed;
    private static boolean helperGiveUp;
    private static volatile String sessionLockWrittenFor = "";
    private static volatile Path sessionLockFile;
    private static boolean sessionHookRegistered;

    private ClientUpdateManager() {}

    // ---- session lock ----

    static void writeSessionLock(Minecraft client) {
        try {
            if (client == null || client.gameDirectory == null) {
                return;
            }
            writeSessionLock(client.gameDirectory.toPath());
        } catch (Throwable t) {
            LOG.debug("session lock skipped: {}", t.getClass().getSimpleName());
        }
    }

    static void writeSessionLock(Path gameDir) {
        try {
            long pid = ProcessHandle.current().pid();
            Path sessions = updatesBase(gameDir).resolve("sessions");
            Files.createDirectories(sessions);
            Path file = sessions.resolve(pid + ".lock");
            Properties p = new Properties();
            p.setProperty("pid", Long.toString(pid));
            p.setProperty("gameDir", gameDir.toAbsolutePath().normalize().toString());
            try (OutputStream out = Files.newOutputStream(file)) {
                p.store(out, "fugu companion session");
            }
            sessionLockFile = file;
            sessionLockWrittenFor = gameDir.toAbsolutePath().normalize().toString();
            registerSessionHookOnce();
        } catch (Throwable t) {
            LOG.debug("session lock skipped: {}", t.getClass().getSimpleName());
        }
    }

    /**
     * Writes the session lock on the first client tick (before any JOIN), closing the
     * startup window where a detached helper could apply jars under this process.
     * No-op once written for this gameDir.
     */
    static void ensureSessionLock(Minecraft client) {
        try {
            if (client == null || client.gameDirectory == null) {
                return;
            }
            String gameDir = client.gameDirectory.toPath().toAbsolutePath().normalize().toString();
            if (gameDir.equals(sessionLockWrittenFor)) {
                return;
            }
            writeSessionLock(client.gameDirectory.toPath());
        } catch (Throwable t) {
            LOG.debug("session lock (tick) skipped: {}", t.getClass().getSimpleName());
        }
    }

    private static void registerSessionHookOnce() {
        synchronized (LOCK) {
            if (sessionHookRegistered) {
                return;
            }
            sessionHookRegistered = true;
        }
        try {
            Runtime.getRuntime()
                    .addShutdownHook(
                            new Thread(
                                    () -> {
                                        Path file = sessionLockFile;
                                        if (file != null) {
                                            try {
                                                Files.deleteIfExists(file);
                                            } catch (Throwable ignored) {
                                                // best effort
                                            }
                                        }
                                    },
                                    "fugu-session-lock-cleanup"));
        } catch (Throwable ignored) {
            // best effort
        }
    }

    static Path updatesBase(Path gameDir) {
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            return Path.of(localAppData.trim(), "FuguClient", "updates");
        }
        return gameDir.resolve("config").resolve("fugu-companion").resolve("updates");
    }

    static Path logsDirFor(Path updatesBase) {
        Path parent = updatesBase.getParent();
        return parent == null ? updatesBase.resolve("logs") : parent.resolve("logs");
    }

    static String sanitizeVersionDir(String version) {
        if (version == null || version.isBlank()) {
            return "_";
        }
        String cleaned = version.trim().replaceAll("[^A-Za-z0-9._+\\-]", "_");
        if (cleaned.isEmpty() || cleaned.equals(".") || cleaned.equals("..")) {
            return "_";
        }
        return cleaned;
    }

    // ---- begin / helper launch ----

    static boolean begin(
            Minecraft client,
            SelfUpdatePlan.Plan plan,
            String pageUrl,
            Path gameDir,
            Path modJar,
            BooleanSupplier stillCurrent) {
        if (plan == null || gameDir == null || modJar == null || !Files.isRegularFile(modJar)) {
            return false;
        }
        synchronized (LOCK) {
            Path base = updatesBase(gameDir);
            Path versionDir = base.resolve(sanitizeVersionDir(plan.targetVersion()));
            Path logsDir = logsDirFor(base);
            String stamp = Long.toString(System.currentTimeMillis());
            Path logFile = logsDir.resolve("update-helper-" + stamp + ".log");
            boolean sameTarget =
                    activePlan != null && plan.targetVersion().equals(activePlan.targetVersion());
            if (sameTarget && isHelperAliveLocked()) {
                pageUrlText = blankToDefault(pageUrl);
                readyAnnounced = false;
                errorAnnounced = false;
                return true;
            }
            pageUrlText = blankToDefault(pageUrl);
            beginEpochMs = System.currentTimeMillis();
            try {
                Files.createDirectories(versionDir);
                Files.createDirectories(logsDir);
                Files.createDirectories(base.resolve("sessions"));
            } catch (IOException ex) {
                LOG.warn("update dirs failed: {}", ex.getClass().getSimpleName());
                announceStartFailureLocked(client, stillCurrent);
                return true;
            }
            cleanupStaleHelperCopies(versionDir.resolve("helper"));
            writeSessionLock(gameDir);
            if (activePlan != null
                    && !plan.targetVersion().equals(activePlan.targetVersion())
                    && isHelperAliveLocked()) {
                // Target changed mid-session: stop the old helper first so it cannot
                // apply a different version after the new helper takes over.
                terminateHelperLocked();
                if (updateDirPath != null) {
                    cleanupStaleHelperCopies(updateDirPath.resolve("helper"));
                }
            }
            activePlan = plan;
            updateDirPath = versionDir;
            stateFilePath = versionDir.resolve("state.properties");
            jobFilePath = versionDir.resolve("job.properties");
            logFilePath = logFile;
            helperJarPath = null;
            modJarPath = modJar.toAbsolutePath().normalize();
            gameDirPath = gameDir.toAbsolutePath().normalize();
            pageUrlText = blankToDefault(pageUrl);
            phase = "";
            downloadedBytes = 0;
            totalBytes = 0;
            stateMessage = "";
            readyAnnounced = false;
            errorAnnounced = false;
            countdownActive = false;
            stopRequested = false;
            lastPollMs = beginEpochMs;
            phaseRestartAttempts = 0;
            totalHelperRestarts = 0;
            restartBaselinePhase = "";
            nextHelperRetryAtMs = 0;
            rejoinSent = false;
            rejoinSendFailed = false;
            helperGiveUp = false;
            // Invalidate any stale state from a previous session/helper before relaunch.
            try {
                Files.deleteIfExists(stateFilePath);
            } catch (IOException ex) {
                LOG.debug("stale state delete skipped: {}", ex.getClass().getSimpleName());
            }

            Optional<Path> fabricOld = Optional.empty();
            if (plan.fabricApi().isPresent()) {
                Path modsDir = modJarPath.getParent();
                fabricOld = findExistingFabricApiJar(modsDir, plan.fabricApi().get());
            }
            Properties job =
                    buildJobProperties(
                            modJarPath,
                            gameDirPath,
                            versionDir,
                            stateFilePath,
                            logFile,
                            ProcessHandle.current().pid(),
                            parentStartEpochMs(),
                            plan,
                            fabricOld);
            try (OutputStream out = Files.newOutputStream(jobFilePath)) {
                job.store(out, "fugu companion self-update job");
            } catch (IOException ex) {
                LOG.warn("job write failed: {}", ex.getClass().getSimpleName());
                announceStartFailureLocked(client, stillCurrent);
                return true;
            }
            boolean launched = launchHelperLocked();
            if (!launched) {
                announceStartFailureLocked(client, stillCurrent);
                return true;
            }
            CompanionHudState.get()
                    .setClientUpdateNotice(
                            ClientUpdateMessages.downloading(
                                    plan.currentVersion(), plan.targetVersion(), 0, 0));
            String discovered =
                    ClientUpdateMessages.discoveredChat(plan.currentVersion(), plan.targetVersion());
            client.execute(
                    () -> {
                        if (stillCurrent != null && !stillCurrent.getAsBoolean()) {
                            return;
                        }
                        tell(client, Component.literal(discovered));
                    });
            return true;
        }
    }

    private static void announceStartFailureLocked(Minecraft client, BooleanSupplier stillCurrent) {
        phase = "error";
        errorAnnounced = true;
        CompanionHudState.get().setClientUpdateNotice(ClientUpdateMessages.downloadError());
        if (client != null) {
            client.execute(
                    () -> {
                        if (stillCurrent != null && !stillCurrent.getAsBoolean()) {
                            return;
                        }
                        tell(
                                client,
                                pageLinkComponent(
                                        ClientUpdateMessages.helperFailedChat(), pageUrlText));
                    });
        }
    }

    static Properties buildJobProperties(
            Path modJar,
            Path gameDir,
            Path updateDir,
            Path stateFile,
            Path logFile,
            long parentPid,
            String parentStartEpochMs,
            SelfUpdatePlan.Plan plan,
            Optional<Path> fabricOldJar) {
        Properties p = new Properties();
        p.setProperty("version", plan.targetVersion());
        p.setProperty("updateDir", abs(updateDir));
        p.setProperty("stateFile", abs(stateFile));
        p.setProperty("logFile", abs(logFile));
        p.setProperty("parentPid", Long.toString(parentPid));
        p.setProperty("parentStartEpochMs", parentStartEpochMs == null ? "" : parentStartEpochMs);
        p.setProperty("gameDir", abs(gameDir));
        Path modsDir = modJar == null ? null : modJar.toAbsolutePath().normalize().getParent();
        p.setProperty("modsDir", modsDir == null ? "" : modsDir.toString());

        List<SelfUpdatePlan.Patch> patches = new ArrayList<>();
        List<String> oldPaths = new ArrayList<>();
        patches.add(plan.companion());
        oldPaths.add(modJar == null ? "" : abs(modJar));
        if (plan.fabricApi().isPresent()) {
            SelfUpdatePlan.Patch fabric = plan.fabricApi().get();
            String oldPath = "";
            boolean sameAsExisting = false;
            if (fabricOldJar != null && fabricOldJar.isPresent() && Files.isRegularFile(fabricOldJar.get())) {
                oldPath = abs(fabricOldJar.get());
                try {
                    sameAsExisting = fabric.sha256().equalsIgnoreCase(sha256Hex(fabricOldJar.get()));
                } catch (IOException ignored) {
                    sameAsExisting = false;
                }
            }
            if (!sameAsExisting) {
                patches.add(fabric);
                oldPaths.add(oldPath);
            }
        }
        p.setProperty("patchCount", Integer.toString(patches.size()));
        for (int i = 0; i < patches.size(); i++) {
            SelfUpdatePlan.Patch patch = patches.get(i);
            String prefix = "patch." + i + ".";
            p.setProperty(prefix + "oldPath", oldPaths.get(i));
            p.setProperty(prefix + "filename", patch.filename());
            p.setProperty(prefix + "url", patch.url());
            p.setProperty(prefix + "sha256", patch.sha256());
            p.setProperty(prefix + "sizeBytes", Long.toString(patch.sizeBytes()));
        }
        return p;
    }

    static Optional<Path> findExistingFabricApiJar(Path modsDir, SelfUpdatePlan.Patch fabricPatch) {
        if (modsDir == null || !Files.isDirectory(modsDir)) {
            return Optional.empty();
        }
        if (fabricPatch != null && !fabricPatch.filename().isBlank()) {
            Path preferred = modsDir.resolve(fabricPatch.filename());
            if (Files.isRegularFile(preferred)) {
                return Optional.of(preferred);
            }
        }
        try (Stream<Path> stream = Files.list(modsDir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(
                            path -> {
                                String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                                return name.startsWith("fabric-api-") && name.endsWith(".jar");
                            })
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .findFirst();
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    static String sha256Hex(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (Exception ex) {
            throw new IOException("sha256 unavailable");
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
        StringBuilder sb = new StringBuilder(64);
        for (byte b : digest.digest()) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static String parentStartEpochMs() {
        try {
            Optional<Instant> start = ProcessHandle.current().info().startInstant();
            return start.map(it -> Long.toString(it.toEpochMilli())).orElse("");
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean launchHelperLocked() {
        if (isHelperAliveLocked()) {
            return true;
        }
        // The running mod jar itself must never be the helper classpath: on Windows
        // the helper could not move/replace a jar that is open in this process.
        Optional<Path> helperJar = prepareHelperJar(modJarPath, updateDirPath);
        if (helperJar.isEmpty()) {
            LOG.warn("update helper jar copy failed");
            helperProcess = null;
            return false;
        }
        helperJarPath = helperJar.get();
        Path javaExe = helperJavaExe();
        List<String> command = new ArrayList<>(5);
        command.add(javaExe.toString());
        command.add("-cp");
        command.add(helperJar.get().toString());
        command.add("dev.fugu.companion.fabric.update.CompanionUpdateHelper");
        command.add(jobFilePath.toString());
        ProcessBuilder builder = new ProcessBuilder(command);
        if (updateDirPath != null) {
            builder.directory(updateDirPath.toFile());
        }
        builder.redirectErrorStream(true);
        if (logFilePath != null) {
            builder.redirectOutput(ProcessBuilder.Redirect.appendTo(logFilePath.toFile()));
        }
        try {
            helperProcess = builder.start();
            lastHelperLaunchMs = System.currentTimeMillis();
            nextHelperRetryAtMs = lastHelperLaunchMs + HELPER_RETRY_BASE_MS;
            return true;
        } catch (Exception ex) {
            LOG.warn("update helper launch failed: {}", ex.getClass().getSimpleName());
            helperProcess = null;
            return false;
        }
    }

    /**
     * Copies the running mod jar to {@code updateDir/helper/FuguCompanion-helper-<guid>.jar}
     * (via a {@code .part} file with a size check, then a move) so the helper runs from
     * its own copy and never opens the live mod jar. Stale copies are cleaned first.
     */
    static Optional<Path> prepareHelperJar(Path modJar, Path updateDir) {
        try {
            if (modJar == null || updateDir == null || !Files.isRegularFile(modJar)) {
                return Optional.empty();
            }
            Path helperDir = updateDir.resolve("helper");
            Files.createDirectories(helperDir);
            cleanupStaleHelperCopies(helperDir);
            String name = "FuguCompanion-helper-" + UUID.randomUUID() + ".jar";
            Path target = helperDir.resolve(name);
            Path part = helperDir.resolve(name + ".part");
            try {
                Files.copy(modJar, part, StandardCopyOption.REPLACE_EXISTING);
                if (Files.size(modJar) != Files.size(part)) {
                    try {
                        Files.deleteIfExists(part);
                    } catch (Throwable ignored) {
                        // best effort
                    }
                    return Optional.empty();
                }
                try {
                    Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Throwable t) {
                try {
                    Files.deleteIfExists(part);
                } catch (Throwable ignored) {
                    // best effort
                }
                LOG.debug("helper jar copy skipped: {}", t.getClass().getSimpleName());
                return Optional.empty();
            }
            return Files.isRegularFile(target) ? Optional.of(target) : Optional.empty();
        } catch (Throwable t) {
            LOG.debug("helper jar copy skipped: {}", t.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** Best-effort removal of old helper copies; files still in use are simply left. */
    static void cleanupStaleHelperCopies(Path helperDir) {
        if (helperDir == null || !Files.isDirectory(helperDir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(helperDir)) {
            stream
                    .filter(Files::isRegularFile)
                    .filter(
                            path -> {
                                String name = path.getFileName().toString();
                                return name.startsWith("FuguCompanion-helper-");
                            })
                    .forEach(
                            path -> {
                                try {
                                    Files.deleteIfExists(path);
                                } catch (Throwable ignored) {
                                    // in use by a live helper: skip
                                }
                            });
        } catch (Throwable ignored) {
            // best effort
        }
    }

    private static void terminateHelperLocked() {
        Process old = helperProcess;
        helperProcess = null;
        terminateProcess(old, 500L);
    }

    /** Closes stdin, sends destroy, then destroyForcibly after a short grace period. */
    static boolean terminateProcess(Process process, long graceMs) {
        if (process == null) {
            return true;
        }
        try {
            process.getOutputStream().close();
        } catch (Throwable ignored) {
            // best effort
        }
        if (!process.isAlive()) {
            return true;
        }
        try {
            process.destroy();
        } catch (Throwable ignored) {
            // fall through to forcible termination
        }
        boolean exited = false;
        try {
            exited = process.waitFor(Math.max(0L, graceMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
            // fall through
        }
        if (!exited && process.isAlive()) {
            try {
                process.destroyForcibly();
            } catch (Throwable ignored) {
                // best effort
            }
            try {
                exited = process.waitFor(500L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (Throwable ignored) {
                // best effort
            }
        }
        return !process.isAlive();
    }

    /** javaw first so no console window flashes; falls back to java.exe / java. */
    static Path helperJavaExe() {
        Path bin = Path.of(System.getProperty("java.home", ""), "bin");
        Path javaw = bin.resolve("javaw.exe");
        if (Files.isRegularFile(javaw)) {
            return javaw;
        }
        Path javaExe = bin.resolve("java.exe");
        if (Files.isRegularFile(javaExe)) {
            return javaExe;
        }
        Path unixJavaw = bin.resolve("javaw");
        if (Files.isRegularFile(unixJavaw)) {
            return unixJavaw;
        }
        Path unixJava = bin.resolve("java");
        if (Files.isRegularFile(unixJava)) {
            return unixJava;
        }
        return javaw;
    }

    // ---- tick / state polling ----

    static boolean isActive() {
        synchronized (LOCK) {
            return activePlan != null;
        }
    }

    static void tick(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            synchronized (LOCK) {
                tickLocked(client);
            }
        } catch (Throwable t) {
            LOG.debug("update tick skipped: {}", t.getClass().getSimpleName());
        }
    }

    private static void tickLocked(Minecraft client) {
        ensureSessionLock(client);
        if (stopRequested) {
            stopRequested = false;
            client.stop();
            return;
        }
        if (activePlan == null) {
            return;
        }
        pollStateLocked();
        if (countdownActive) {
            tickCountdownLocked(client);
            return;
        }
        updateHudLocked(client);
        announceStateLocked(client);
        maybeRestartHelperLocked();
    }

    private static void pollStateLocked() {
        long now = System.currentTimeMillis();
        if (now - lastPollMs < POLL_MS) {
            return;
        }
        lastPollMs = now;
        if (helperGiveUp) {
            return;
        }
        if (stateFilePath == null || !Files.isRegularFile(stateFilePath)) {
            return;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(stateFilePath)) {
            p.load(in);
        } catch (Exception ex) {
            return;
        }
        String stateVersion = p.getProperty("version", "").trim();
        String newPhase = p.getProperty("phase", "").trim();
        long updatedAt = parseLongOr(p.getProperty("updatedAtEpochMs"), 0L);
        String target = activePlan == null ? "" : activePlan.targetVersion();
        if (!ClientUpdateMessages.isAdoptableState(
                stateVersion, target, newPhase, updatedAt, beginEpochMs)) {
            return;
        }
        if (!newPhase.equals(restartBaselinePhase)) {
            // Phase transition (not download progress) re-baselines the per-phase cap.
            restartBaselinePhase = newPhase;
            phaseRestartAttempts = 0;
        }
        phase = newPhase;
        downloadedBytes = parseLongOr(p.getProperty("downloadedBytes"), downloadedBytes);
        totalBytes = parseLongOr(p.getProperty("totalBytes"), totalBytes);
        stateMessage = p.getProperty("message", "").trim();
    }

    private static void updateHudLocked(Minecraft client) {
        if (activePlan == null || client.getCurrentServer() == null) {
            return;
        }
        String hud;
        switch (phase) {
            case "ready":
            case "applying":
            case "applied":
            case "launching":
            case "fallback_launcher":
                hud = ClientUpdateMessages.ready(activePlan.targetVersion());
                break;
            case "error":
                hud = ClientUpdateMessages.downloadError();
                break;
            default:
                hud =
                        ClientUpdateMessages.downloading(
                                activePlan.currentVersion(),
                                activePlan.targetVersion(),
                                downloadedBytes,
                                totalBytes);
                break;
        }
        CompanionHudState.get().setClientUpdateNotice(hud);
    }

    private static void announceStateLocked(Minecraft client) {
        if (client.player == null || client.getCurrentServer() == null) {
            return;
        }
        if ("ready".equals(phase) && !readyAnnounced) {
            readyAnnounced = true;
            tell(client, readyComponent(activePlan.targetVersion()));
        } else if ("error".equals(phase) && !errorAnnounced) {
            errorAnnounced = true;
            tell(
                    client,
                    pageLinkComponent(ClientUpdateMessages.downloadFailedChat(), pageUrlText));
        }
    }

    private static void maybeRestartHelperLocked() {
        if (activePlan == null || countdownActive || stopRequested || rejoinSent || rejoinSendFailed) {
            return;
        }
        if (isHelperAliveLocked()) {
            return;
        }
        // Terminal/deferred phases: ready means the helper handed off to the next game
        // start, launching/fallback means it is relaunching the game. An early exit
        // before any adopted state (e.g. helper.lock busy, exit code 4) leaves phase
        // ""/downloading and is restartable below.
        if ("ready".equals(phase)
                || "error".equals(phase)
                || "applied".equals(phase)
                || "launching".equals(phase)
                || "fallback_launcher".equals(phase)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now < nextHelperRetryAtMs) {
            return;
        }
        if (jobFilePath == null || !Files.isRegularFile(jobFilePath)) {
            return;
        }
        if (phaseRestartAttempts >= MAX_PHASE_RESTARTS || totalHelperRestarts >= MAX_TOTAL_RESTARTS) {
            phase = "error";
            helperGiveUp = true;
            return;
        }
        phaseRestartAttempts++;
        totalHelperRestarts++;
        // Parent pid in the job file belongs to this same process; relaunch as-is.
        if (!launchHelperLocked()) {
            phase = "error";
            helperGiveUp = true;
        } else {
            long backoff = Math.min(HELPER_RETRY_BASE_MS << Math.min(phaseRestartAttempts, 4), HELPER_RETRY_MAX_MS);
            nextHelperRetryAtMs = System.currentTimeMillis() + backoff;
        }
    }

    static void onDisconnect() {
        synchronized (LOCK) {
            countdownActive = false;
            // A REJOIN already sent must still stop the client on the next tick,
            // even when the disconnect lands first.
            if (!rejoinSent) {
                stopRequested = false;
            }
            readyAnnounced = false;
            errorAnnounced = false;
            lastCountdownSecond = -1;
        }
        CompanionHudState.get().setClientUpdateNotice("");
    }

    // ---- countdown ----

    static boolean handleClickCommand(Minecraft client, String command) {
        ClientUpdateMessages.ClickAction action;
        try {
            action = ClientUpdateMessages.parseClickCommand(command);
        } catch (Throwable t) {
            return false;
        }
        if (action == ClientUpdateMessages.ClickAction.NONE) {
            return false;
        }
        // Recognized update commands are always swallowed, even on failure,
        // so they can never be sent to the server.
        try {
            if (client == null) {
                return true;
            }
            if (!client.isSameThread()) {
                ClickActionHolder holder = new ClickActionHolder(action);
                client.execute(() -> applyClick(client, holder.action));
                return true;
            }
            applyClick(client, action);
        } catch (Throwable t) {
            LOG.debug("update click handling skipped: {}", t.getClass().getSimpleName());
        }
        return true;
    }

    private static void applyClick(Minecraft client, ClientUpdateMessages.ClickAction action) {
        if (action == ClientUpdateMessages.ClickAction.START) {
            startCountdown(client);
        } else if (action == ClientUpdateMessages.ClickAction.CANCEL) {
            cancelCountdown(client, true);
        }
    }

    private record ClickActionHolder(ClientUpdateMessages.ClickAction action) {}

    static void startCountdown(Minecraft client) {
        synchronized (LOCK) {
            startCountdownLocked(client);
        }
    }

    private static void startCountdownLocked(Minecraft client) {
        if (activePlan == null) {
            if (client != null && client.player != null) {
                tell(client, Component.literal(ClientUpdateMessages.notReadyChat()));
            }
            return;
        }
        if (countdownActive) {
            return;
        }
        if (rejoinSent || rejoinSendFailed) {
            if (client != null && client.player != null) {
                tell(client, Component.literal(ClientUpdateMessages.cannotStartChat()));
            }
            return;
        }
        if (!isHelperAliveLocked() || !"ready".equals(phase)) {
            if (client != null && client.player != null) {
                tell(client, Component.literal(ClientUpdateMessages.notReadyChat()));
            }
            return;
        }
        countdownActive = true;
        countdownEndMs = System.currentTimeMillis() + COUNTDOWN_MS;
        lastCountdownSecond = (int) Math.ceil(COUNTDOWN_MS / 1000.0);
        CompanionHudState.get()
                .setClientUpdateNotice(ClientUpdateMessages.countdown(lastCountdownSecond));
        if (client != null && client.player != null) {
            tell(client, countdownComponent());
        }
    }

    static void cancelCountdown(Minecraft client, boolean announce) {
        synchronized (LOCK) {
            if (!countdownActive) {
                return;
            }
            countdownActive = false;
            lastCountdownSecond = -1;
            if (client != null && client.getCurrentServer() != null && activePlan != null) {
                CompanionHudState.get()
                        .setClientUpdateNotice(ClientUpdateMessages.ready(activePlan.targetVersion()));
            }
            if (announce && client != null && client.player != null) {
                tell(client, Component.literal(ClientUpdateMessages.cancelledChat()));
            }
        }
    }

    private static void tickCountdownLocked(Minecraft client) {
        long remainingMs = countdownEndMs - System.currentTimeMillis();
        int seconds = (int) Math.ceil(Math.max(0L, remainingMs) / 1000.0);
        if (seconds != lastCountdownSecond) {
            lastCountdownSecond = seconds;
            CompanionHudState.get().setClientUpdateNotice(ClientUpdateMessages.countdown(seconds));
        }
        if (remainingMs <= 0) {
            finishCountdownLocked(client);
        }
    }

    private static void finishCountdownLocked(Minecraft client) {
        countdownActive = false;
        lastCountdownSecond = -1;
        if (rejoinSent) {
            // One-shot: never resend. stopRequested fires client.stop() next tick.
            return;
        }
        boolean conditionsOk =
                activePlan != null
                        && !rejoinSendFailed
                        && client.getCurrentServer() != null
                        && isHelperAliveLocked()
                        && "ready".equals(phase);
        if (!conditionsOk) {
            if (client.player != null) {
                tell(client, Component.literal(ClientUpdateMessages.cannotStartChat()));
            }
            if ("ready".equals(phase) && activePlan != null) {
                CompanionHudState.get()
                        .setClientUpdateNotice(ClientUpdateMessages.ready(activePlan.targetVersion()));
            }
            return;
        }
        Optional<LaunchInfo> launch = captureLaunch(client);
        if (launch.isEmpty()) {
            LOG.warn("self-update relaunch unavailable (launch info incomplete)");
            CompanionHudState.get().setClientUpdateNotice(ClientUpdateMessages.downloadError());
            if (client.player != null) {
                tell(
                        client,
                        pageLinkComponent(
                                ClientUpdateMessages.relaunchUnavailableChat(), pageUrlText));
            }
            return;
        }
        Process process = helperProcess;
        if (process == null || !process.isAlive()) {
            if (client.player != null) {
                tell(client, Component.literal(ClientUpdateMessages.cannotStartChat()));
            }
            return;
        }
        LaunchInfo info = launch.get();
        Optional<String> resolvedServerName =
                ClientUpdateMessages.validateRejoin(
                        info.server(),
                        info.serverName(),
                        info.javaExe(),
                        info.workingDir(),
                        info.mainClass(),
                        info.classpath(),
                        info.jvmArgs(),
                        info.gameArgs());
        if (resolvedServerName.isEmpty()) {
            LOG.warn("self-update relaunch unavailable (launch info invalid)");
            CompanionHudState.get().setClientUpdateNotice(ClientUpdateMessages.downloadError());
            if (client.player != null) {
                tell(
                        client,
                        pageLinkComponent(
                                ClientUpdateMessages.relaunchUnavailableChat(), pageUrlText));
            }
            return;
        }
        String block =
                ClientUpdateMessages.buildRejoinBlock(
                        info.server(),
                        resolvedServerName.get(),
                        info.javaExe(),
                        info.workingDir(),
                        info.mainClass(),
                        info.classpath(),
                        info.jvmArgs(),
                        info.gameArgs());
        OutputStream out;
        try {
            out = process.getOutputStream();
            out.write(block.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Throwable ex) {
            LOG.warn("rejoin send failed: {}", ex.getClass().getSimpleName());
            // Never resend to this helper (a partial block may have reached it) and
            // never stop the client. Discard the broken helper handle; a fresh
            // begin() on the next join launches a new helper.
            rejoinSendFailed = true;
            helperGiveUp = true;
            phase = "error";
            errorAnnounced = true;
            helperProcess = null;
            CompanionHudState.get().setClientUpdateNotice(ClientUpdateMessages.downloadError());
            if (client.player != null) {
                tell(client, Component.literal(ClientUpdateMessages.cannotStartChat()));
            }
            return;
        }
        rejoinSent = true;
        try {
            out.close();
        } catch (Throwable ignored) {
            // Block already flushed; closing is best-effort.
        }
        if (client.player != null) {
            tell(client, Component.literal(ClientUpdateMessages.startingChat()));
        }
        stopRequested = true;
    }

    private static boolean isHelperAliveLocked() {
        return helperProcess != null && helperProcess.isAlive();
    }

    // ---- launch capture (countdown completion only) ----

    private record LaunchInfo(
            String server,
            String serverName,
            String javaExe,
            String workingDir,
            String mainClass,
            String classpath,
            List<String> jvmArgs,
            List<String> gameArgs) {
        @Override
        public String toString() {
            // Deliberately excludes classpath/gameArgs (they carry the access token).
            return "LaunchInfo[mainClass=" + mainClass + "]";
        }
    }

    static Optional<LaunchInfo> captureLaunch(Minecraft client) {
        try {
            if (FabricLoader.getInstance().isDevelopmentEnvironment()) {
                return Optional.empty();
            }
            User user = client.getUser();
            if (user == null
                    || isBlank(user.getName())
                    || isBlank(user.getAccessToken())
                    || user.getProfileId() == null) {
                return Optional.empty();
            }
            String launchedVersion = client.getLaunchedVersion();
            if (isBlank(launchedVersion)) {
                return Optional.empty();
            }
            if (client.gameDirectory == null) {
                return Optional.empty();
            }
            Path gameDir = client.gameDirectory.toPath().toAbsolutePath().normalize();
            Path javaExe = relaunchJavaExe();
            if (javaExe == null) {
                return Optional.empty();
            }
            Path modsDir =
                    modJarPath != null && modJarPath.getParent() != null
                            ? modJarPath.getParent()
                            : gameDir.resolve("mods");
            String classpath =
                    ClientUpdateMessages.filterClasspathFromModsDir(
                            System.getProperty("java.class.path", ""), modsDir);
            if (classpath.isBlank()) {
                return Optional.empty();
            }
            List<String> jvmArgs =
                    ClientUpdateMessages.filterJvmArgs(
                            ManagementFactory.getRuntimeMXBean().getInputArguments());
            String mainClass =
                    ClientUpdateMessages.resolveMainClass(System.getProperty("sun.java.command", ""));
            var server = client.getCurrentServer();
            if (server == null || isBlank(server.ip)) {
                return Optional.empty();
            }
            String serverAddress = server.ip.trim();
            String serverName = isBlank(server.name) ? serverAddress : server.name.trim();

            List<String> gameArgs = new ArrayList<>();
            gameArgs.add("--username");
            gameArgs.add(user.getName());
            gameArgs.add("--version");
            gameArgs.add(launchedVersion.trim());
            gameArgs.add("--gameDir");
            gameArgs.add(gameDir.toString());
            Optional<Path> mcRoot = findMinecraftRoot(gameDir);
            if (mcRoot.isPresent()) {
                gameArgs.add("--assetsDir");
                gameArgs.add(mcRoot.get().resolve("assets").toString());
                String mcVersion = ClientUpdateMessages.resolveMinecraftVersion(launchedVersion);
                String assetIndex = resolveAssetIndexId(mcRoot.get(), mcVersion);
                if (!assetIndex.isBlank()) {
                    gameArgs.add("--assetIndex");
                    gameArgs.add(assetIndex);
                }
            }
            gameArgs.add("--uuid");
            gameArgs.add(user.getProfileId().toString());
            gameArgs.add("--accessToken");
            gameArgs.add(user.getAccessToken());
            user.getClientId().filter(v -> !v.isBlank()).ifPresent(v -> {
                gameArgs.add("--clientId");
                gameArgs.add(v);
            });
            user.getXuid().filter(v -> !v.isBlank()).ifPresent(v -> {
                gameArgs.add("--xuid");
                gameArgs.add(v);
            });
            gameArgs.add("--versionType");
            gameArgs.add("release");

            return Optional.of(
                    new LaunchInfo(
                            serverAddress,
                            serverName,
                            javaExe.toAbsolutePath().normalize().toString(),
                            gameDir.toString(),
                            mainClass,
                            classpath,
                            jvmArgs,
                            List.copyOf(gameArgs)));
        } catch (Throwable t) {
            LOG.debug("launch capture skipped: {}", t.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static Path relaunchJavaExe() {
        Path bin = Path.of(System.getProperty("java.home", ""), "bin");
        Path javaw = bin.resolve("javaw.exe");
        if (Files.isRegularFile(javaw)) {
            return javaw;
        }
        Path java = bin.resolve("java.exe");
        if (Files.isRegularFile(java)) {
            return java;
        }
        Path unixJavaw = bin.resolve("javaw");
        if (Files.isRegularFile(unixJavaw)) {
            return unixJavaw;
        }
        Path unixJava = bin.resolve("java");
        return Files.isRegularFile(unixJava) ? unixJava : null;
    }

    static Optional<Path> findMinecraftRoot(Path gameDir) {
        List<Path> candidates = new ArrayList<>();
        if (gameDir != null) {
            candidates.add(gameDir);
            Path parent = gameDir.getParent();
            if (parent != null) {
                candidates.add(parent);
            }
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            candidates.add(Path.of(appData.trim(), ".minecraft"));
        }
        for (Path candidate : candidates) {
            try {
                if (Files.isDirectory(candidate.resolve("assets"))
                        && Files.isDirectory(candidate.resolve("versions"))) {
                    return Optional.of(candidate);
                }
            } catch (Throwable ignored) {
                // keep scanning
            }
        }
        return Optional.empty();
    }

    static String resolveAssetIndexId(Path mcRoot, String mcVersion) {
        if (mcRoot == null || mcVersion == null || mcVersion.isBlank()) {
            return "";
        }
        try {
            Path versionsDir = mcRoot.resolve("versions");
            Path exact = versionsDir.resolve(mcVersion).resolve(mcVersion + ".json");
            String fromExact = readAssetIndex(exact);
            if (!fromExact.isEmpty()) {
                return fromExact;
            }
            if (!Files.isDirectory(versionsDir)) {
                return "";
            }
            List<Path> dirs = new ArrayList<>();
            try (Stream<Path> stream = Files.list(versionsDir)) {
                stream.filter(Files::isDirectory).forEach(dirs::add);
            }
            dirs.sort(Comparator.comparing(path -> path.getFileName().toString()));
            // Exact version dir only, plus same-prefix fabric-loader style dirs
            // (e.g. "fabric-loader-0.19.3-26.2" for mcVersion "26.2"). No guessing
            // from an unrelated single versions directory.
            for (Path dir : dirs) {
                String name = dir.getFileName().toString();
                if (name.equals(mcVersion)
                        || name.endsWith("-" + mcVersion)
                        || name.startsWith(mcVersion + "-")) {
                    String found = readAssetIndex(dir.resolve(name + ".json"));
                    if (!found.isEmpty()) {
                        return found;
                    }
                }
            }
        } catch (Throwable ignored) {
            return "";
        }
        return "";
    }

    private static String readAssetIndex(Path versionJson) {
        try {
            if (versionJson == null || !Files.isRegularFile(versionJson)) {
                return "";
            }
            return ClientUpdateMessages.extractAssetIndexId(Files.readString(versionJson, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return "";
        }
    }

    // ---- chat components ----

    static Component readyComponent(String targetVersion) {
        Component link =
                Component.literal(ClientUpdateMessages.START_LABEL)
                        .withStyle(
                                Style.EMPTY
                                        .withColor(ChatFormatting.AQUA)
                                        .withUnderlined(true)
                                        .withClickEvent(
                                                new ClickEvent.RunCommand(
                                                        ClientUpdateMessages.START_COMMAND))
                                        .withHoverEvent(
                                                new HoverEvent.ShowText(
                                                        Component.literal(
                                                                ClientUpdateMessages.readyHover(
                                                                        targetVersion)))));
        return Component.literal(ClientUpdateMessages.readyChatPrefix(targetVersion)).append(link);
    }

    static Component countdownComponent() {
        Component link =
                Component.literal(ClientUpdateMessages.CANCEL_LABEL)
                        .withStyle(
                                Style.EMPTY
                                        .withColor(ChatFormatting.RED)
                                        .withUnderlined(true)
                                        .withClickEvent(
                                                new ClickEvent.RunCommand(
                                                        ClientUpdateMessages.CANCEL_COMMAND))
                                        .withHoverEvent(
                                                new HoverEvent.ShowText(
                                                        Component.literal(
                                                                ClientUpdateMessages.countdownHover()))));
        return Component.literal(ClientUpdateMessages.countdownChatPrefix()).append(link);
    }

    static Component pageLinkComponent(String prefix, String pageUrl) {
        String url = blankToDefault(pageUrl);
        Component text = Component.literal(prefix + url);
        try {
            java.net.URI uri = java.net.URI.create(url);
            String scheme = uri.getScheme();
            if (scheme != null && (scheme.equalsIgnoreCase("https") || scheme.equalsIgnoreCase("http"))) {
                return Component.literal(prefix)
                        .append(
                                Component.literal(url)
                                        .withStyle(
                                                Style.EMPTY
                                                        .withColor(ChatFormatting.AQUA)
                                                        .withUnderlined(true)
                                                        .withClickEvent(new ClickEvent.OpenUrl(uri))));
            }
        } catch (Throwable ignored) {
            // fall through to plain text
        }
        return text;
    }

    private static void tell(Minecraft client, Component msg) {
        if (client != null && client.player != null) {
            client.player.sendSystemMessage(msg);
        }
    }

    private static long parseLongOr(String raw, long fallback) {
        if (raw == null) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String blankToDefault(String value) {
        return value == null || value.isBlank() ? ClientChannel.DEFAULT_PAGE_URL : value.trim();
    }

    private static String abs(Path path) {
        return path == null ? "" : path.toAbsolutePath().normalize().toString();
    }
}
