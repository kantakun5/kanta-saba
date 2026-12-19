package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.update.ClientChannel;
import dev.fugu.companion.client.update.SelfUpdatePlan;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClientUpdateMessagesTest {
    private static final String DUMMY_TOKEN = "DUMMY-TOKEN-must-never-be-logged";

    @Test
    void hudWordingMatchesSpec() {
        assertEquals(
                "更新 v0.1.6-S9 → v0.1.7-S9 を準備中… 42%",
                ClientUpdateMessages.downloading("0.1.6-S9", "0.1.7-S9", 42, 100));
        assertEquals(
                "更新の準備完了 v0.1.7-S9（チャットで更新）",
                ClientUpdateMessages.ready("0.1.7-S9"));
        assertEquals(
                "更新のダウンロードに失敗（ページを開けます）", ClientUpdateMessages.downloadError());
        assertEquals(
                "更新まで あと 4 秒（中止はチャットの[キャンセル]）",
                ClientUpdateMessages.countdown(4));
        assertEquals(0, ClientUpdateMessages.percent(10, 0));
        assertEquals(100, ClientUpdateMessages.percent(999, 100));
    }

    @Test
    void clickCommandParsingToleratesWhitespace() {
        assertEquals(
                ClientUpdateMessages.ClickAction.START,
                ClientUpdateMessages.parseClickCommand("/fuguupdate start"));
        assertEquals(
                ClientUpdateMessages.ClickAction.CANCEL,
                ClientUpdateMessages.parseClickCommand("  /fuguupdate   cancel  "));
        assertEquals(
                ClientUpdateMessages.ClickAction.NONE,
                ClientUpdateMessages.parseClickCommand("/fuguupdate"));
        assertEquals(
                ClientUpdateMessages.ClickAction.NONE,
                ClientUpdateMessages.parseClickCommand("/say /fuguupdate start"));
        assertEquals(
                ClientUpdateMessages.ClickAction.NONE, ClientUpdateMessages.parseClickCommand(null));
        assertEquals(
                ClientUpdateMessages.ClickAction.NONE, ClientUpdateMessages.parseClickCommand(""));
    }

    @Test
    void probeSwallowsOnlyUpdateClickCommands() {
        assertTrue(ClientUpdateProbe.handleClickCommand(null, "/fuguupdate start"));
        assertTrue(ClientUpdateProbe.handleClickCommand(null, " /fuguupdate cancel "));
        assertFalse(ClientUpdateProbe.handleClickCommand(null, "/home"));
        assertFalse(ClientUpdateProbe.handleClickCommand(null, null));
    }

    @Test
    void rejoinBlockEncodesValuesAndNeverContainsRawToken() {
        List<String> gameArgs =
                List.of("--username", "Steve", "--accessToken", DUMMY_TOKEN, "--versionType", "release");
        String block =
                ClientUpdateMessages.buildRejoinBlock(
                        "play.example.com:25565",
                        "Fugu Server",
                        "C:\\java\\bin\\javaw.exe",
                        "C:\\mc",
                        "net.fabricmc.loader.impl.launch.knot.KnotClient",
                        "C:\\mc\\game.jar",
                        List.of("-Xmx2G"),
                        gameArgs);
        assertFalse(block.contains(DUMMY_TOKEN), "raw token must not appear in encoded output");
        Map<String, String> decoded = decodeBlock(block);
        assertEquals("play.example.com:25565", decoded.get("server"));
        assertEquals("Fugu Server", decoded.get("serverName"));
        assertEquals("C:\\java\\bin\\javaw.exe", decoded.get("javaExe"));
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotClient", decoded.get("mainClass"));
        assertEquals("C:\\mc\\game.jar", decoded.get("classpath"));
        // gameArg values keep order and carry the dummy token only as Base64 payload.
        List<String> decodedGameArgs = decodeValues(block, "gameArg");
        assertEquals(gameArgs, decodedGameArgs);
        assertEquals(List.of("-Xmx2G"), decodeValues(block, "jvmArg"));
        assertTrue(block.startsWith("REJOIN\n"));
        assertTrue(block.trim().endsWith("END"));
    }

    private static Map<String, String> decodeBlock(String block) {
        Map<String, String> out = new TreeMap<>();
        for (String line : block.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0 && !line.equals("REJOIN") && !line.equals("END")) {
                String key = line.substring(0, eq);
                if (!key.equals("gameArg") && !key.equals("jvmArg")) {
                    out.put(
                            key,
                            new String(
                                    Base64.getDecoder().decode(line.substring(eq + 1)),
                                    StandardCharsets.UTF_8));
                }
            }
        }
        return out;
    }

    private static List<String> decodeValues(String block, String wantedKey) {
        List<String> out = new java.util.ArrayList<>();
        for (String line : block.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0 && line.substring(0, eq).equals(wantedKey)) {
                out.add(
                        new String(
                                Base64.getDecoder().decode(line.substring(eq + 1)),
                                StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    @Test
    void jvmArgFilteringDropsClasspathForms() {
        assertEquals(
                List.of("-Xmx2G", "-Dfoo=bar"),
                ClientUpdateMessages.filterJvmArgs(
                        List.of("-Xmx2G", "-cp", "a;b", "-Dfoo=bar", "-classpath", "c", "-jar", "d.jar")));
        assertEquals(
                List.of("-Xmx1G"),
                ClientUpdateMessages.filterJvmArgs(List.of("-cp=zzz", "-Xmx1G")));
        assertEquals(List.of(), ClientUpdateMessages.filterJvmArgs(null));
    }

    @Test
    void mainClassResolutionFallsBackToKnotClient() {
        assertEquals(
                ClientUpdateMessages.DEFAULT_MAIN_CLASS, ClientUpdateMessages.resolveMainClass(""));
        assertEquals(
                ClientUpdateMessages.DEFAULT_MAIN_CLASS, ClientUpdateMessages.resolveMainClass(null));
        assertEquals(
                ClientUpdateMessages.DEFAULT_MAIN_CLASS,
                ClientUpdateMessages.resolveMainClass("C:\\mc\\game.jar --username x"));
        assertEquals(
                "net.fabricmc.loader.impl.launch.knot.KnotClient",
                ClientUpdateMessages.resolveMainClass(
                        "net.fabricmc.loader.impl.launch.knot.KnotClient --foo"));
        assertEquals("com.example.Main", ClientUpdateMessages.resolveMainClass("com.example.Main arg"));
    }

    @Test
    void minecraftVersionAndAssetIndexExtraction() {
        assertEquals(
                "26.2", ClientUpdateMessages.resolveMinecraftVersion("fabric-loader-0.19.3-26.2"));
        assertEquals("26.2", ClientUpdateMessages.resolveMinecraftVersion("26.2"));
        assertEquals("", ClientUpdateMessages.resolveMinecraftVersion("  "));
        assertEquals(
                "26",
                ClientUpdateMessages.extractAssetIndexId(
                        "{\"assetIndex\":{\"id\":\"26\",\"sha1\":\"abc\"}}"));
        assertEquals("", ClientUpdateMessages.extractAssetIndexId("{\"id\":\"x\"}"));
        assertEquals("", ClientUpdateMessages.extractAssetIndexId(null));
    }

    private static SelfUpdatePlan.Plan planWithFabric(String fabricSha) {
        var snap =
                new ClientChannel.Snapshot(
                        "1.0.7",
                        "",
                        ClientChannel.DEFAULT_PAGE_URL,
                        "",
                        "0.1.7-S9",
                        "FuguCompanion-0.1.7-S9.jar",
                        "https://www.knt5.com/downloads/FuguCompanion-0.1.7-S9.jar",
                        "",
                        "a".repeat(64),
                        1000L,
                        "0.156.0+26.2",
                        "fabric-api-0.156.0+26.2.jar",
                        "https://www.knt5.com/downloads/fabric-api-0.156.0+26.2.jar",
                        "",
                        fabricSha,
                        2000L);
        return SelfUpdatePlan.create(snap, "0.1.6-S9").orElseThrow();
    }

    @Test
    void jobPropertiesContractAndFabricSameShaOmission(@TempDir Path dir) throws Exception {
        Path modsDir = Files.createDirectories(dir.resolve("mods"));
        Path modJar = modsDir.resolve("FuguCompanion-0.1.6-S9.jar");
        Files.writeString(modJar, "dummy-mod-jar", StandardCharsets.UTF_8);
        Path fabricJar = modsDir.resolve("fabric-api-0.156.0+26.2.jar");
        Files.writeString(fabricJar, "dummy-fabric-jar", StandardCharsets.UTF_8);
        String fabricSha = ClientUpdateManager.sha256Hex(fabricJar);

        var plan = planWithFabric(fabricSha);
        Properties job =
                ClientUpdateManager.buildJobProperties(
                        modJar,
                        dir,
                        dir.resolve("updates").resolve("0.1.7-S9"),
                        dir.resolve("state.properties"),
                        dir.resolve("update-helper.log"),
                        4242L,
                        "1700000000000",
                        plan,
                        Optional.of(fabricJar));
        assertEquals("0.1.7-S9", job.getProperty("version"));
        assertEquals("4242", job.getProperty("parentPid"));
        assertEquals("1700000000000", job.getProperty("parentStartEpochMs"));
        assertEquals(modsDir.toString(), job.getProperty("modsDir"));
        // Existing Fabric API already matches the manifest SHA: patch is omitted.
        assertEquals("1", job.getProperty("patchCount"));
        assertEquals(modJar.toAbsolutePath().normalize().toString(), job.getProperty("patch.0.oldPath"));
        assertEquals("FuguCompanion-0.1.7-S9.jar", job.getProperty("patch.0.filename"));
        assertEquals("a".repeat(64), job.getProperty("patch.0.sha256"));
        for (String value : job.stringPropertyNames().stream()
                .map(job::getProperty)
                .toList()) {
            assertFalse(value.contains(DUMMY_TOKEN));
        }

        var changedPlan = planWithFabric("b".repeat(64));
        Properties changedJob =
                ClientUpdateManager.buildJobProperties(
                        modJar,
                        dir,
                        dir.resolve("updates").resolve("0.1.7-S9"),
                        dir.resolve("state.properties"),
                        dir.resolve("update-helper.log"),
                        4242L,
                        "",
                        changedPlan,
                        Optional.of(fabricJar));
        assertEquals("2", changedJob.getProperty("patchCount"));
        assertEquals(
                fabricJar.toAbsolutePath().normalize().toString(),
                changedJob.getProperty("patch.1.oldPath"));

        Properties noExistingJob =
                ClientUpdateManager.buildJobProperties(
                        modJar,
                        dir,
                        dir.resolve("updates").resolve("0.1.7-S9"),
                        dir.resolve("state.properties"),
                        dir.resolve("update-helper.log"),
                        4242L,
                        "",
                        changedPlan,
                        Optional.empty());
        assertEquals("2", noExistingJob.getProperty("patchCount"));
        assertEquals("", noExistingJob.getProperty("patch.1.oldPath"));
    }

    @Test
    void staleStateAdoptionGate() {
        long begin = 1_700_000_000_000L;
        assertTrue(
                ClientUpdateMessages.isAdoptableState("0.1.7-S9", "0.1.7-S9", "downloading", begin, begin));
        assertTrue(
                ClientUpdateMessages.isAdoptableState("0.1.7-S9", "0.1.7-S9", "ready", begin + 5, begin));
        assertFalse(
                ClientUpdateMessages.isAdoptableState("0.1.7-S9", "0.1.7-S9", "ready", begin - 1, begin));
        assertFalse(
                ClientUpdateMessages.isAdoptableState("0.1.6-S9", "0.1.7-S9", "ready", begin + 5, begin));
        assertFalse(
                ClientUpdateMessages.isAdoptableState("0.1.7-S9", "0.1.7-S9", "bogus", begin + 5, begin));
        assertFalse(
                ClientUpdateMessages.isAdoptableState(null, "0.1.7-S9", "ready", begin + 5, begin));
        for (String phase : ClientUpdateMessages.KNOWN_PHASES) {
            assertTrue(ClientUpdateMessages.isKnownPhase(phase), phase);
        }
        assertFalse(ClientUpdateMessages.isKnownPhase(""));
        assertFalse(ClientUpdateMessages.isKnownPhase(null));
    }

    @Test
    void sessionUserEligibilityIsPure() {
        assertTrue(ClientUpdateMessages.isUsableSessionUser("Steve", "uuid-1", "token"));
        assertFalse(ClientUpdateMessages.isUsableSessionUser(null, "uuid-1", "token"));
        assertFalse(ClientUpdateMessages.isUsableSessionUser("Steve", null, "token"));
        assertFalse(ClientUpdateMessages.isUsableSessionUser("Steve", "uuid-1", null));
        assertFalse(ClientUpdateMessages.isUsableSessionUser(" ", "uuid-1", "token"));
        assertFalse(ClientUpdateMessages.isUsableSessionUser("Steve", "", "token"));
        assertFalse(ClientUpdateMessages.isUsableSessionUser("Steve", "uuid-1", "  "));
    }

    private static String absJava() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    @Test
    void rejoinValidationMirrorsHelperRules() {
        String abs = absJava();
        String main = "net.fabricmc.loader.impl.launch.knot.KnotClient";
        List<String> jvm = List.of("-Xmx2G");
        List<String> game = List.of("--username", "Steve", "--accessToken", DUMMY_TOKEN);
        assertEquals(
                Optional.of("Fugu Server"),
                ClientUpdateMessages.validateRejoin(
                        "play.example.com:25565", "Fugu Server", abs, abs, main, "C:\\mc.jar", jvm, game));
        // Blank/invalid display names fall back to the server string.
        assertEquals(
                Optional.of("play.example.com:25565"),
                ClientUpdateMessages.validateRejoin(
                        "play.example.com:25565", "  ", abs, abs, main, "cp", jvm, game));
        assertEquals(
                Optional.of("play.example.com"),
                ClientUpdateMessages.validateRejoin(
                        "play.example.com", "x".repeat(300), abs, abs, main, "cp", jvm, game));
        assertEquals(
                Optional.of("play.example.com"),
                ClientUpdateMessages.validateRejoin(
                        "play.example.com", "bad\nname", abs, abs, main, "cp", jvm, game));
        // Server rules.
        assertTrue(
                ClientUpdateMessages.validateRejoin("bad host", "n", abs, abs, main, "cp", jvm, game)
                        .isEmpty());
        assertTrue(
                ClientUpdateMessages.validateRejoin(
                                "a".repeat(256), "n", abs, abs, main, "cp", jvm, game)
                        .isEmpty());
        assertTrue(
                ClientUpdateMessages.validateRejoin("play_example.com", "n", abs, abs, main, "cp", List.of(), List.of())
                        .isPresent());
        // Absolute paths / main class / classpath.
        assertTrue(
                ClientUpdateMessages.validateRejoin(
                                "play.example.com", "n", "java.exe", abs, main, "cp", jvm, game)
                        .isEmpty());
        assertTrue(
                ClientUpdateMessages.validateRejoin(
                                "play.example.com", "n", abs, "relative", main, "cp", jvm, game)
                        .isEmpty());
        assertTrue(
                ClientUpdateMessages.validateRejoin(
                                "play.example.com", "n", abs, abs, "not a class!", "cp", jvm, game)
                        .isEmpty());
        assertTrue(
                ClientUpdateMessages.validateRejoin(
                                "play.example.com", "n", abs, abs, main, "", jvm, game)
                        .isEmpty());
        assertTrue(
                ClientUpdateMessages.validateRejoin(
                                "play.example.com", "n", abs, abs, main, "x".repeat(1_048_577), jvm, game)
                        .isEmpty());
        // Argument caps and control characters.
        assertTrue(
                ClientUpdateMessages.validateRejoin(
                                "play.example.com", "n", abs, abs, main, "cp",
                                java.util.Collections.nCopies(201, "-Xmx1G"), game)
                        .isEmpty());
        assertTrue(
                ClientUpdateMessages.validateRejoin(
                                "play.example.com", "n", abs, abs, main, "cp",
                                List.of("bad\narg"), game)
                        .isEmpty());
        assertTrue(
                ClientUpdateMessages.validateRejoin(
                                "play.example.com", "n", abs, abs, main, "cp",
                                jvm, List.of("--x", "y".repeat(1_048_577)))
                        .isEmpty());
        assertTrue(ClientUpdateProbe.isUpdateClickCommand("/fuguupdate start"));
        assertTrue(ClientUpdateProbe.isUpdateClickCommand(" /fuguupdate cancel "));
        assertFalse(ClientUpdateProbe.isUpdateClickCommand("/fuguupdate bogus"));
        assertFalse(ClientUpdateProbe.isUpdateClickCommand(null));
    }

    @Test
    void helperJarCopyIsSeparateIdenticalAndUnderUpdateDir(@TempDir Path dir) throws Exception {
        Path updateDir = dir.resolve("updates").resolve("0.1.7-S9");
        Path helperDir = Files.createDirectories(updateDir.resolve("helper"));
        Path stale = helperDir.resolve("FuguCompanion-helper-stale.jar");
        Files.writeString(stale, "stale", StandardCharsets.UTF_8);
        Path srcDir = Files.createDirectories(dir.resolve("mods"));
        Path src = srcDir.resolve("FuguCompanion-0.1.6-S9.jar");
        byte[] original = "dummy-jar-bytes-for-helper-copy".getBytes(StandardCharsets.UTF_8);
        Files.write(src, original);

        var copy = ClientUpdateManager.prepareHelperJar(src, updateDir);
        assertTrue(copy.isPresent());
        assertEquals(helperDir, copy.get().getParent());
        assertTrue(copy.get().getFileName().toString().startsWith("FuguCompanion-helper-"));
        assertTrue(copy.get().getFileName().toString().endsWith(".jar"));
        assertFalse(copy.get().equals(src), "helper classpath must not be the live mod jar");
        assertArrayEquals(original, Files.readAllBytes(copy.get()));
        assertArrayEquals(original, Files.readAllBytes(src), "live mod jar must stay untouched");
        assertFalse(Files.exists(stale), "stale helper copies are cleaned");
        assertTrue(ClientUpdateManager.prepareHelperJar(null, updateDir).isEmpty());
        assertTrue(ClientUpdateManager.prepareHelperJar(src, null).isEmpty());
        assertTrue(ClientUpdateManager.prepareHelperJar(dir.resolve("missing.jar"), updateDir).isEmpty());
    }

    @Test
    void helperJavaPrefersJavawWhenPresent() {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path chosen = ClientUpdateManager.helperJavaExe();
        if (Files.isRegularFile(bin.resolve("javaw.exe"))) {
            assertEquals(bin.resolve("javaw.exe"), chosen);
        } else if (Files.isRegularFile(bin.resolve("java.exe"))) {
            assertEquals(bin.resolve("java.exe"), chosen);
        } else {
            assertTrue(chosen.getFileName().toString().startsWith("java"));
        }
    }

    @Test
    void classpathFilterDropsDirectModsEntriesOnly(@TempDir Path dir) {
        Path mods = dir.resolve("mods");
        String sep = java.io.File.pathSeparator;
        String companion = mods.resolve("FuguCompanion-0.1.6-S9.jar").toString();
        String fabricApi = mods.resolve("fabric-api-0.156.0+26.2.jar").toString();
        String other = dir.resolve("lib").resolve("other.jar").toString();
        String nested = mods.resolve("sub").resolve("nested.jar").toString();
        String cp = String.join(sep, companion, other, fabricApi, "relative-entry.jar", nested, "");
        assertEquals(
                String.join(sep, other, "relative-entry.jar", nested),
                ClientUpdateMessages.filterClasspathFromModsDir(cp, mods));
        assertEquals("", ClientUpdateMessages.filterClasspathFromModsDir("", mods));
        assertEquals(cp, ClientUpdateMessages.filterClasspathFromModsDir(cp, null));
    }

    @Test
    void terminateProcessStopsLiveSleeper(@TempDir Path dir) throws Exception {
        Path src = dir.resolve("Sleeper.java");
        Files.writeString(
                src,
                "public class Sleeper { public static void main(String[] a) throws Exception { Thread.sleep(60000); } }",
                StandardCharsets.UTF_8);
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path javaBin = Files.isRegularFile(bin.resolve("java.exe")) ? bin.resolve("java.exe") : bin.resolve("java");
        ProcessBuilder builder = new ProcessBuilder(javaBin.toString(), src.toString());
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process sleeper = builder.start();
        try {
            assertTrue(sleeper.isAlive());
            assertTrue(ClientUpdateManager.terminateProcess(sleeper, 5000));
            assertFalse(sleeper.isAlive());
        } finally {
            sleeper.destroyForcibly();
        }
        assertTrue(ClientUpdateManager.terminateProcess(null, 10));
    }
}
