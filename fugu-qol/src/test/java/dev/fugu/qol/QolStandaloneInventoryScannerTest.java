package dev.fugu.qol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QolStandaloneInventoryScannerTest {

    @TempDir Path tempDir;

    private Path writeJar(Path file, Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        return file;
    }

    @Test
    void scansPaperPreferredThenPluginFallbackAndMarksUnreadable() throws Exception {
        Path plugins = tempDir.resolve("plugins");
        Files.createDirectories(plugins);
        writeJar(
                plugins.resolve("FuguCore.jar"),
                Map.of("plugin.yml", "name: FuguCore\nversion: 1\n".getBytes(StandardCharsets.UTF_8)));
        writeJar(
                plugins.resolve("custom.jar"),
                Map.of(
                        "paper-plugin.yml",
                        "name: Custom\nprovides:\n  - FuguJukebox\n  - FuguBags\n".getBytes(StandardCharsets.UTF_8),
                        "plugin.yml",
                        "name: WrongFallback\n".getBytes(StandardCharsets.UTF_8)));
        Files.writeString(plugins.resolve("broken.jar"), "this is not a zip");
        writeJar(plugins.resolve("nodesc.jar"), Map.of("readme.txt", "hello".getBytes(StandardCharsets.UTF_8)));

        var scanner = new QolStandaloneInventoryScanner();
        var inventory = scanner.scan(plugins, List.of(), true);
        assertTrue(inventory.isDeployed("FuguCore"));
        assertTrue(inventory.isDeployed("fugucore"), "Locale.ROOT normalization");
        assertTrue(inventory.isDeployed("Custom"));
        assertFalse(inventory.isDeployed("WrongFallback"), "paper-plugin.yml must win over plugin.yml");
        assertTrue(inventory.isDeployed("FuguJukebox"), "provides entries are deployed names");
        assertTrue(inventory.isDeployed("fugubags"));
        assertEquals(2, inventory.unreadableJars().size());
        assertTrue(inventory.addPluginArgsKnown());
    }

    @Test
    void missingAddPluginPathMakesArgsUnknown() throws Exception {
        Path plugins = tempDir.resolve("plugins2");
        Files.createDirectories(plugins);
        var scanner = new QolStandaloneInventoryScanner();
        var inventory = scanner.scan(plugins, List.of(tempDir.resolve("does-not-exist.jar")), true);
        assertFalse(inventory.addPluginArgsKnown());
    }

    @Test
    void strictUtf8AndDuplicateNameAreUnreadable() throws Exception {
        Path plugins = tempDir.resolve("plugins3");
        Files.createDirectories(plugins);
        // Invalid UTF-8 bytes in the descriptor.
        writeJar(plugins.resolve("badutf8.jar"), Map.of("plugin.yml", new byte[] {(byte) 0xC3, 0x28, 'n'}));
        writeJar(
                plugins.resolve("dup.jar"),
                Map.of("plugin.yml", "name: Dup\nname: DupAgain\n".getBytes(StandardCharsets.UTF_8)));
        writeJar(
                plugins.resolve("anchor.jar"),
                Map.of("plugin.yml", "name: &x Anchored\n".getBytes(StandardCharsets.UTF_8)));

        var scanner = new QolStandaloneInventoryScanner();
        var inventory = scanner.scan(plugins, List.of(), true);
        assertEquals(3, inventory.unreadableJars().size());
        assertFalse(inventory.isDeployed("Dup"));
    }

    @Test
    void cacheUsesRealPathSizeAndMtime() throws Exception {
        Path plugins = tempDir.resolve("plugins4");
        Files.createDirectories(plugins);
        Path jar = plugins.resolve("Alpha.jar");
        writeJar(jar, Map.of("plugin.yml", "name: Alpha\n".getBytes(StandardCharsets.UTF_8)));
        long size = Files.size(jar);
        FileTime mtime = Files.getLastModifiedTime(jar);

        var scanner = new QolStandaloneInventoryScanner();
        var first = scanner.scan(plugins, List.of(), true);
        assertTrue(first.isDeployed("Alpha"));

        // Overwrite with same-size garbage and restore the exact mtime: cached entry must be reused.
        byte[] garbage = new byte[(int) size];
        java.util.Arrays.fill(garbage, (byte) 'x');
        Files.write(jar, garbage);
        Files.setLastModifiedTime(jar, mtime);
        var second = scanner.scan(plugins, List.of(), true);
        assertTrue(second.isDeployed("Alpha"), "same (realPath,size,mtimeNanos) must hit the cache");

        scanner.clearCache();
        var third = scanner.scan(plugins, List.of(), true);
        assertFalse(third.isDeployed("Alpha"));
        assertEquals(1, third.unreadableJars().size());
    }

    @Test
    void windowsCommandLineTokenizationAndAddPluginExtraction() throws Exception {
        Path spacedDir = tempDir.resolve("dir with spaces");
        Files.createDirectories(spacedDir);
        Path jar = spacedDir.resolve("My Plugin.jar");
        writeJar(jar, Map.of("plugin.yml", "name: Spaced\n".getBytes(StandardCharsets.UTF_8)));

        String commandLine = "java -jar server.jar --add-plugin=\"" + jar + "\"";
        var tokens = QolStandaloneInventoryScanner.tokenizeCommandLine(commandLine);
        assertTrue(tokens.isPresent());
        var extracted = QolStandaloneInventoryScanner.extractAddPluginArgs(tokens.get());
        assertTrue(extracted.known());
        assertEquals(List.of(jar), extracted.paths());

        // Unclosed quote -> unknown.
        assertTrue(QolStandaloneInventoryScanner.tokenizeCommandLine("java \"unclosed").isEmpty());
        // Empty --add-plugin= value -> unknown (never NOT_INSTALLED).
        var empty = QolStandaloneInventoryScanner.extractAddPluginArgs(List.of("--add-plugin="));
        assertFalse(empty.known());
        // '--' terminates option parsing.
        var afterTerminator = QolStandaloneInventoryScanner.extractAddPluginArgs(List.of("--", "--add-plugin", "x.jar"));
        assertTrue(afterTerminator.known());
        assertTrue(afterTerminator.paths().isEmpty());
    }

    @Test
    void standaloneGuardFailsClosedOnUnknownOrDeployed() throws Exception {
        Path plugins = tempDir.resolve("plugins5");
        Files.createDirectories(plugins);
        var scanner = new QolStandaloneInventoryScanner();

        var empty = scanner.scan(plugins, List.of(), true);
        var safe = QolStandaloneGuard.evaluateStatic(empty, List.of("FuguQoL"));
        assertTrue(safe.standaloneSafe(), safe.reason());

        writeJar(plugins.resolve("FuguCore.jar"), Map.of("plugin.yml", "name: FuguCore\n".getBytes(StandardCharsets.UTF_8)));
        var withCore = scanner.scan(plugins, List.of(), true);
        var notSafe = QolStandaloneGuard.evaluateStatic(withCore, List.of("FuguQoL"));
        assertFalse(notSafe.standaloneSafe());
        assertTrue(notSafe.coreDeployedOrLoaded());

        Files.writeString(plugins.resolve("broken2.jar"), "junk");
        var unknown = scanner.scan(plugins, List.of(), true);
        assertFalse(unknown.addPluginArgsKnown() && unknown.unreadableJars().isEmpty());
        var failClosed = QolStandaloneGuard.evaluateStatic(unknown, List.of());
        assertFalse(failClosed.standaloneSafe());
        assertTrue(failClosed.inventoryUnknown());

        // Unknown --add-plugin args alone also fail closed even with an empty folder.
        var unknownArgs =
                QolStandaloneGuard.evaluateStatic(new QolStandaloneInventoryScanner.Inventory(java.util.Set.of(), List.of(), false), List.of());
        assertFalse(unknownArgs.standaloneSafe());
        assertTrue(unknownArgs.inventoryUnknown());
    }

    @Test
    void inventoryNormalizesDeployedNamesAndNullInventoryStillSeesLoadedCore() {
        var inventory =
                new QolStandaloneInventoryScanner.Inventory(java.util.Set.of("FuguCore", " FUGUJukebox ", ""), List.of(), true);
        assertTrue(inventory.deployedNames().contains("fugucore"), "compact constructor lowercases with Locale.ROOT: " + inventory.deployedNames());
        assertTrue(inventory.deployedNames().contains("fugujukebox"));
        assertTrue(inventory.isDeployed("FUGUCORE"));

        var nullInventory = QolStandaloneGuard.evaluateStatic(null, List.of("FuguCore"));
        assertFalse(nullInventory.standaloneSafe());
        assertTrue(nullInventory.inventoryUnknown());
        assertTrue(nullInventory.coreDeployedOrLoaded(), "loaded FuguCore must surface even when inventory is null");
    }

    @Test
    void invalidAddPluginPathBecomesUnknownInsteadOfThrowing() {
        var extracted = QolStandaloneInventoryScanner.extractAddPluginArgs(List.of("--add-plugin=bad\u0000path.jar"));
        assertFalse(extracted.known());
        assertTrue(extracted.paths().isEmpty());
    }

    @Test
    void argfileAttachedAndUnrecognizedFormsBecomeUnknown() {
        // @argfile may hide further --add-plugin options: never assert known.
        assertFalse(QolStandaloneInventoryScanner.extractAddPluginArgs(List.of("@launcher.args")).known());
        // -P<attached> and -P=<path> are not the separated "-P" flag (core parity).
        assertFalse(QolStandaloneInventoryScanner.extractAddPluginArgs(List.of("-Psome.jar")).known());
        assertFalse(QolStandaloneInventoryScanner.extractAddPluginArgs(List.of("-P=some.jar")).known());
        // Unrecognized --add-plugin* spellings fail closed and consume nothing.
        assertFalse(QolStandaloneInventoryScanner.extractAddPluginArgs(List.of("--add-pluginfoo=some.jar")).known());
        assertFalse(QolStandaloneInventoryScanner.extractAddPluginArgs(List.of("--add-pluginsx")).known());
        // Separated flag whose next token looks like another option must not consume it as a path.
        assertFalse(QolStandaloneInventoryScanner.extractAddPluginArgs(List.of("--add-plugin", "--other")).known());
        assertFalse(QolStandaloneInventoryScanner.extractAddPluginArgs(List.of("-P", "@args.txt")).known());
    }

    @Test
    void failedDescriptorReadsAreNotCached() throws Exception {
        Path plugins = tempDir.resolve("plugins-cache-fail");
        Files.createDirectories(plugins);
        Files.write(plugins.resolve("Broken.jar"), new byte[] {1, 2, 3});
        var scanner = new QolStandaloneInventoryScanner();
        var inventory = scanner.scan(plugins, List.of(), true);
        assertEquals(1, inventory.unreadableJars().size());
        assertEquals(0, scanner.cacheSize(), "failed descriptor reads must not be cached (retry next scan)");
    }
}
