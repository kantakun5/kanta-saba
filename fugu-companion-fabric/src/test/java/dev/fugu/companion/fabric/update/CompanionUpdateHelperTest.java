package dev.fugu.companion.fabric.update;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompanionUpdateHelperTest {
    private static final String TOKEN = "DUMMY_TOKEN_SECRET_12345";
    private static final long FIXED_NOW = 1700000000000L;
    private static final byte[] OLD_CONTENT = "old companion jar".getBytes(StandardCharsets.UTF_8);
    private static final byte[] NEW_CONTENT = "new companion jar".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path temp;

    private record Paths(Path gameDir, Path modsDir, Path updateDir, Path stateFile, Path logFile, Path jobFile) {
    }

    private static final class RecordingStarter implements CompanionUpdateHelper.ProcessStarter {
        final List<List<String>> commands = new ArrayList<>();
        final List<Path> workingDirs = new ArrayList<>();
        boolean failFirst;
        boolean failAlways;

        @Override
        public void start(List<String> command, Path workingDir) throws IOException {
            commands.add(List.copyOf(command));
            workingDirs.add(workingDir);
            if (failAlways || (failFirst && commands.size() == 1)) {
                throw new IOException("simulated launch failure");
            }
        }
    }

    private Paths setup(byte[] newContent) throws IOException {
        Path gameDir = temp.resolve("minecraft");
        Path modsDir = gameDir.resolve("mods");
        Files.createDirectories(modsDir);
        Files.write(modsDir.resolve("FuguCompanion-0.1.6-S9.jar"), OLD_CONTENT);
        Path updateDir = temp.resolve("updates/0.1.7-S9");
        Path stateFile = updateDir.resolve("state.properties");
        Path logFile = temp.resolve("logs/update.log");
        Path jobFile = updateDir.resolve("job.properties");
        var properties = UpdateTestSupport.properties(
                "version", "0.1.7-S9",
                "updateDir", updateDir.toString(),
                "stateFile", stateFile.toString(),
                "logFile", logFile.toString(),
                "parentPid", "424242",
                "parentStartEpochMs", "",
                "gameDir", gameDir.toString(),
                "modsDir", modsDir.toString(),
                "patchCount", "1",
                "patch.0.oldPath", modsDir.resolve("FuguCompanion-0.1.6-S9.jar").toString(),
                "patch.0.filename", "FuguCompanion-0.1.7-S9.jar",
                "patch.0.url", "https://www.knt5.com/downloads/FuguCompanion-0.1.7-S9.jar",
                "patch.0.sha256", UpdateTestSupport.sha256Hex(newContent),
                "patch.0.sizeBytes", Integer.toString(newContent.length));
        UpdateTestSupport.writeProperties(jobFile, properties);
        return new Paths(gameDir, modsDir, updateDir, stateFile, logFile, jobFile);
    }

    private CompanionUpdateHelper newHelper(PatchDownloader.Fetcher fetcher,
            CompanionUpdateHelper.ProcessStarter starter, SessionLocks.AliveChecker sessionChecker) {
        return newHelper(fetcher, starter, sessionChecker, 600L);
    }

    private CompanionUpdateHelper newHelper(PatchDownloader.Fetcher fetcher,
            CompanionUpdateHelper.ProcessStarter starter, SessionLocks.AliveChecker sessionChecker,
            long lockWaitTimeoutMs) {
        return new CompanionUpdateHelper(
                fetcher,
                job -> () -> false,
                sessionChecker == null ? pid -> false : sessionChecker,
                starter,
                () -> FIXED_NOW,
                millis -> Thread.sleep(millis),
                500L,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                () -> List.of("fake-launcher.exe"),
                lockWaitTimeoutMs,
                50L);
    }

    private PatchDownloader.Fetcher fetcherFor(byte[] content, int status) {
        return url -> new PatchDownloader.Response(
                status, null, content.length, new ByteArrayInputStream(content));
    }

    private String rejoinStdin(Paths paths) {
        return rejoinStdin(paths, "com.example.Main", "play.example.com:25565");
    }

    private String rejoinStdin(Paths paths, String mainClass, String server) {
        String[][] entries = {
                {"server", server},
                {"serverName", "My Server"},
                {"javaExe", paths.gameDir().resolve("java.exe").toString()},
                {"workingDir", paths.gameDir().toString()},
                {"mainClass", mainClass},
                {"classpath", paths.modsDir().resolve("x.jar").toString()},
                {"jvmArg", "-Xmx2G"},
                {"gameArg", "--username"},
                {"gameArg", "Steve"},
                {"gameArg", "--accessToken"},
                {"gameArg", TOKEN},
        };
        StringBuilder out = new StringBuilder("REJOIN\n");
        for (String[] e : entries) {
            out.append(e[0]).append('=').append(UpdateTestSupport.b64(e[1])).append('\n');
        }
        out.append("END\n");
        return out.toString();
    }

    private static String readText(Path path) throws IOException {
        return Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8) : "";
    }

    @Test
    void appliesUpdateWithoutRejoin() throws IOException {
        Paths paths = setup(NEW_CONTENT);
        RecordingStarter starter = new RecordingStarter();
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 200), starter, null);
        int code = helper.run(paths.jobFile(), new ByteArrayInputStream(new byte[0]));
        assertEquals(0, code);
        assertTrue(starter.commands.isEmpty(), "absent REJOIN must not launch anything");
        assertEquals("applied", UpdateState.read(paths.stateFile()).phase());
        assertArrayEquals(NEW_CONTENT,
                Files.readAllBytes(paths.modsDir().resolve("FuguCompanion-0.1.7-S9.jar")));
        assertFalse(Files.exists(paths.modsDir().resolve("FuguCompanion-0.1.6-S9.jar")));
    }

    @Test
    void relaunchesWithRejoinAndNeverLeaksTokenToFiles() throws IOException {
        Paths paths = setup(NEW_CONTENT);
        RecordingStarter starter = new RecordingStarter();
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 200), starter, null);
        byte[] stdin = rejoinStdin(paths).getBytes(StandardCharsets.UTF_8);
        int code = helper.run(paths.jobFile(), new ByteArrayInputStream(stdin));
        assertEquals(0, code);
        assertEquals("launching", UpdateState.read(paths.stateFile()).phase());
        assertEquals(1, starter.commands.size());
        List<String> command = starter.commands.get(0);
        assertTrue(command.contains("--quickPlayMultiplayer"));
        assertTrue(command.contains("play.example.com:25565"));
        assertTrue(command.contains(TOKEN), "starter receives token only in-memory via command");
        assertEquals(paths.gameDir(), starter.workingDirs.get(0));

        assertFalse(readText(paths.logFile()).contains(TOKEN), "log must not contain token");
        assertFalse(readText(paths.stateFile()).contains(TOKEN), "state must not contain token");
        assertFalse(readText(paths.jobFile()).contains(TOKEN), "job must not contain token");
    }

    @Test
    void fallsBackToLauncherAndAutoJoinWhenDirectLaunchFails() throws IOException {
        Paths paths = setup(NEW_CONTENT);
        RecordingStarter starter = new RecordingStarter();
        starter.failFirst = true;
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 200), starter, null);
        byte[] stdin = rejoinStdin(paths).getBytes(StandardCharsets.UTF_8);
        int code = helper.run(paths.jobFile(), new ByteArrayInputStream(stdin));
        assertEquals(0, code);
        assertEquals("fallback_launcher", UpdateState.read(paths.stateFile()).phase());
        assertEquals(2, starter.commands.size());
        assertEquals(List.of("fake-launcher.exe"), starter.commands.get(1));

        Path autojoin = paths.gameDir().resolve(Path.of("config", "fugu-companion", "autojoin.properties"));
        var props = PropertiesFiles.load(autojoin);
        assertEquals("play.example.com:25565", props.getProperty("server"));
        assertEquals("My Server", props.getProperty("name"));
        assertEquals(Long.toString(FIXED_NOW + 600_000L), props.getProperty("expiresAtEpochMs"));
        assertFalse(readText(paths.logFile()).contains(TOKEN));
        assertFalse(readText(paths.stateFile()).contains(TOKEN));
        assertFalse(readText(autojoin).contains(TOKEN));
    }

    @Test
    void invalidRejoinFallsBackWithAutoJoinWhenServerIsUsable() throws IOException {
        Paths paths = setup(NEW_CONTENT);
        RecordingStarter starter = new RecordingStarter();
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 200), starter, null);
        // mainClass が不正で REJOIN 全体は invalid だが、server は使える
        byte[] stdin = rejoinStdin(paths, "bad class!", "play.example.com:25565")
                .getBytes(StandardCharsets.UTF_8);
        int code = helper.run(paths.jobFile(), new ByteArrayInputStream(stdin));
        assertEquals(0, code);
        assertArrayEquals(NEW_CONTENT,
                Files.readAllBytes(paths.modsDir().resolve("FuguCompanion-0.1.7-S9.jar")));
        assertEquals("fallback_launcher", UpdateState.read(paths.stateFile()).phase());
        assertEquals(1, starter.commands.size(), "only the launcher fallback must be started");
        assertEquals(List.of("fake-launcher.exe"), starter.commands.get(0));

        Path autojoin = paths.gameDir().resolve(Path.of("config", "fugu-companion", "autojoin.properties"));
        var props = PropertiesFiles.load(autojoin);
        assertEquals("play.example.com:25565", props.getProperty("server"));
        assertEquals("My Server", props.getProperty("name"));
        assertFalse(readText(paths.logFile()).contains(TOKEN));
        assertFalse(readText(paths.stateFile()).contains(TOKEN));
        assertFalse(readText(autojoin).contains(TOKEN));
    }

    @Test
    void invalidServerRejoinFallsBackWithoutAutoJoin() throws IOException {
        Paths paths = setup(NEW_CONTENT);
        RecordingStarter starter = new RecordingStarter();
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 200), starter, null);
        byte[] stdin = rejoinStdin(paths, "com.example.Main", "bad host/x")
                .getBytes(StandardCharsets.UTF_8);
        int code = helper.run(paths.jobFile(), new ByteArrayInputStream(stdin));
        assertEquals(0, code);
        assertEquals("fallback_launcher", UpdateState.read(paths.stateFile()).phase());
        assertEquals(1, starter.commands.size());
        assertEquals(List.of("fake-launcher.exe"), starter.commands.get(0));
        Path autojoin = paths.gameDir().resolve(Path.of("config", "fugu-companion", "autojoin.properties"));
        assertFalse(Files.exists(autojoin), "autojoin must be skipped when server is unusable");
        assertFalse(readText(paths.logFile()).contains(TOKEN));
        assertFalse(readText(paths.stateFile()).contains(TOKEN));
    }

    @Test
    void incompleteRejoinFallsBackWithAutoJoinFromServerHint() throws IOException {
        Paths paths = setup(NEW_CONTENT);
        RecordingStarter starter = new RecordingStarter();
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 200), starter, null);
        String incomplete = "REJOIN\nserver=" + UpdateTestSupport.b64("play.example.com:25565") + "\n";
        int code = helper.run(paths.jobFile(),
                new ByteArrayInputStream(incomplete.getBytes(StandardCharsets.UTF_8)));
        assertEquals(0, code);
        assertEquals("fallback_launcher", UpdateState.read(paths.stateFile()).phase());
        assertEquals(1, starter.commands.size());
        assertEquals(List.of("fake-launcher.exe"), starter.commands.get(0));
        Path autojoin = paths.gameDir().resolve(Path.of("config", "fugu-companion", "autojoin.properties"));
        var props = PropertiesFiles.load(autojoin);
        assertEquals("play.example.com:25565", props.getProperty("server"));
        assertEquals("play.example.com:25565", props.getProperty("name"));
    }

    @Test
    void defersWhenOtherLiveSessionExists() throws IOException {
        Paths paths = setup(NEW_CONTENT);
        Path sessions = paths.updateDir().getParent().resolve("sessions");
        Files.createDirectories(sessions);
        UpdateTestSupport.writeProperties(sessions.resolve("98765.lock"),
                UpdateTestSupport.properties(
                        "pid", "98765",
                        "gameDir", paths.gameDir().toString()));
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 200),
                new RecordingStarter(), pid -> pid == 98765L);
        int code = helper.run(paths.jobFile(), new ByteArrayInputStream(new byte[0]));
        assertEquals(0, code);
        UpdateState state = UpdateState.read(paths.stateFile());
        assertEquals("ready", state.phase());
        assertEquals("deferred_by_other_session", state.message());
        assertFalse(Files.exists(paths.modsDir().resolve("FuguCompanion-0.1.7-S9.jar")));
        assertArrayEquals(OLD_CONTENT,
                Files.readAllBytes(paths.modsDir().resolve("FuguCompanion-0.1.6-S9.jar")));
        assertTrue(Files.exists(paths.updateDir().resolve("files/FuguCompanion-0.1.7-S9.jar")));
    }

    @Test
    void returnsExit4WhenHelperLockWaitTimesOut() throws IOException {
        Paths paths = setup(NEW_CONTENT);
        Files.createDirectories(paths.updateDir());
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 200), new RecordingStarter(), null);
        Path lockPath = paths.updateDir().resolve("helper.lock");
        long startedNanos = System.nanoTime();
        try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock held = channel.tryLock()) {
            assertTrue(held != null);
            int code = helper.run(paths.jobFile(), new ByteArrayInputStream(new byte[0]));
            assertEquals(4, code);
        }
        long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
        assertTrue(elapsedMs >= 500L, "should retry until timeout, elapsed=" + elapsedMs);
        assertTrue(readText(paths.logFile()).contains("lock busy"));
        assertFalse(Files.exists(paths.stateFile()), "state must not be overwritten while waiting for lock");
    }

    @Test
    void acquiresHelperLockAfterHolderReleases() throws Exception {
        Paths paths = setup(NEW_CONTENT);
        Files.createDirectories(paths.updateDir());
        Path lockPath = paths.updateDir().resolve("helper.lock");
        final FileChannel channel = FileChannel.open(lockPath,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        final FileLock held = channel.tryLock();
        assertTrue(held != null);
        Thread releaser = new Thread(() -> {
            try {
                Thread.sleep(300L);
                held.release();
                channel.close();
            } catch (Exception ignored) {
                // test releaser is best effort; assertions below verify the outcome
            }
        });
        releaser.start();
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 200),
                new RecordingStarter(), null, 5000L);
        int code = helper.run(paths.jobFile(), new ByteArrayInputStream(new byte[0]));
        releaser.join(5000L);
        assertEquals(0, code);
        assertEquals("applied", UpdateState.read(paths.stateFile()).phase());
    }

    @Test
    void launchedStateWriteFailureDoesNotTriggerFallback() throws IOException {
        Paths paths = setup(NEW_CONTENT);
        List<List<String>> commands = new ArrayList<>();
        CompanionUpdateHelper.ProcessStarter sabotagingStarter = (command, workingDir) -> {
            commands.add(List.copyOf(command));
            // launching state の書込みを必ず失敗させる（stateFile をディレクトリに置換）
            Files.deleteIfExists(paths.stateFile());
            Files.createDirectories(paths.stateFile());
        };
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 200), sabotagingStarter, null);
        byte[] stdin = rejoinStdin(paths).getBytes(StandardCharsets.UTF_8);
        int code = helper.run(paths.jobFile(), new ByteArrayInputStream(stdin));
        assertEquals(0, code);
        assertEquals(1, commands.size(), "fallback must not launch after a successful direct launch");
        assertTrue(readText(paths.logFile()).contains("state_failed"));
        assertFalse(readText(paths.logFile()).contains(TOKEN));
    }

    @Test
    void fallbackBothFailuresWriteErrorPhase() throws IOException {
        Paths paths = setup(NEW_CONTENT);
        // autojoin.properties の置き場所をディレクトリにして書込みを必ず失敗させる
        Files.createDirectories(paths.gameDir().resolve("config/fugu-companion/autojoin.properties"));
        RecordingStarter starter = new RecordingStarter();
        starter.failAlways = true;
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 200), starter, null);
        byte[] stdin = rejoinStdin(paths).getBytes(StandardCharsets.UTF_8);
        int code = helper.run(paths.jobFile(), new ByteArrayInputStream(stdin));
        assertEquals(1, code);
        assertEquals(2, starter.commands.size(), "direct launch and launcher fallback both attempted");
        UpdateState state = UpdateState.read(paths.stateFile());
        assertEquals("error", state.phase());
        assertEquals("fallback_failed", state.message());
        assertFalse(readText(paths.logFile()).contains(TOKEN));
        assertFalse(readText(paths.stateFile()).contains(TOKEN));
    }

    @Test
    void downloadFailureWritesErrorAndLeavesOldJar() throws IOException {
        Paths paths = setup(NEW_CONTENT);
        CompanionUpdateHelper helper = newHelper(fetcherFor(NEW_CONTENT, 404), new RecordingStarter(), null);
        int code = helper.run(paths.jobFile(), new ByteArrayInputStream(new byte[0]));
        assertEquals(1, code);
        UpdateState state = UpdateState.read(paths.stateFile());
        assertEquals("error", state.phase());
        assertEquals("download_failed", state.message());
        assertFalse(Files.exists(paths.modsDir().resolve("FuguCompanion-0.1.7-S9.jar")));
        assertArrayEquals(OLD_CONTENT,
                Files.readAllBytes(paths.modsDir().resolve("FuguCompanion-0.1.6-S9.jar")));
    }

    @Test
    void processHandleProbeMatchesCurrentProcessStart() {
        long pid = ProcessHandle.current().pid();
        Optional<Instant> start = ProcessHandle.current().info().startInstant();
        Assumptions.assumeTrue(start.isPresent());
        long startMs = start.get().toEpochMilli();
        assertTrue(CompanionUpdateHelper.processHandleProbe(pid, startMs).isSameParentAlive());
        assertFalse(CompanionUpdateHelper.processHandleProbe(pid, startMs + 60_000L).isSameParentAlive());
        assertTrue(CompanionUpdateHelper.processHandleProbe(pid, 0L).isSameParentAlive());
        assertFalse(CompanionUpdateHelper.processHandleProbe(Long.MAX_VALUE, 0L).isSameParentAlive());
    }
}
