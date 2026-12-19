package dev.fugu.api.qol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DeployedPluginInventoryTest {

    @TempDir Path tempDir;

    @BeforeEach
    void clearCache() {
        DeployedPluginInventory.clearScanCache();
    }

    private static Path writeJar(Path file, Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return file;
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void paperPreferredPluginFallbackProvidesAndUnreadableJars() throws Exception {
        Path plugins = tempDir.resolve("plugins");
        Files.createDirectories(plugins);
        writeJar(plugins.resolve("FuguCore.jar"), Map.of("plugin.yml", utf8("name: FuguCore\n")));
        Path custom =
                writeJar(
                        plugins.resolve("custom.jar"),
                        Map.of(
                                "paper-plugin.yml",
                                utf8("name: Custom\nprovides:\n  - FuguJukebox\n  - FuguBags\n"),
                                "plugin.yml",
                                utf8("name: WrongFallback\n")));
        Files.writeString(plugins.resolve("broken.jar"), "this is not a zip");
        writeJar(plugins.resolve("nodesc.jar"), Map.of("readme.txt", utf8("hello")));

        var inventory = DeployedPluginInventory.scan(plugins, List.of(), true);

        assertTrue(inventory.isDeployed("FuguCore"));
        assertTrue(inventory.isDeployed("fugucore"));
        assertTrue(inventory.isDeployed(" FUGUCORE "), "Locale.ROOT normalization with strip");
        assertTrue(inventory.isDeployed("Custom"));
        assertFalse(inventory.isDeployed("WrongFallback"), "paper-plugin.yml must win");
        assertTrue(inventory.isDeployed("FuguJukebox"), "provides entries are deployed names");
        assertTrue(inventory.isDeployed("fugubags"));
        assertTrue(inventory.deployedNames().contains("custom"));
        assertFalse(inventory.deployedNames().contains("Custom"), "deployedNames are lower-cased");
        assertEquals(Optional.of(custom), inventory.jarPathFor("CUSTOM"));
        assertEquals(Optional.of(custom), inventory.jarPathFor("fugujukebox"));
        assertTrue(inventory.jarPathFor("NoSuchPlugin").isEmpty());
        assertEquals(2, inventory.unreadableJars().size());
        assertTrue(
                inventory.unreadableJars().stream()
                        .map(p -> p.getFileName().toString())
                        .sorted()
                        .toList()
                        .equals(List.of("broken.jar", "nodesc.jar")));
        assertTrue(inventory.addPluginArgsKnown());
        assertTrue(inventory.hasUnreadableJars());
    }

    @Test
    void inlineProvidesQuotedNameCommentAndBomAreAccepted() throws Exception {
        Path plugins = tempDir.resolve("plugins-inline");
        Files.createDirectories(plugins);
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] body = utf8("# leading comment\n\nname: \"InlinePlug\" # trailing comment\nprovides: [Alpha, 'Beta']\n");
        byte[] descriptor = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, descriptor, 0, bom.length);
        System.arraycopy(body, 0, descriptor, bom.length, body.length);
        writeJar(plugins.resolve("inline.jar"), Map.of("plugin.yml", descriptor));

        var inventory = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertTrue(inventory.isDeployed("inlineplug"));
        assertTrue(inventory.isDeployed("ALPHA"));
        assertTrue(inventory.isDeployed("beta"));
        assertTrue(inventory.unreadableJars().isEmpty(), inventory.unreadableJars().toString());

        var direct =
                DeployedPluginInventory.parseStrictSubsetYaml(
                        "\uFEFF# c\nname: Direct\nprovides:\n- FlushDash\n");
        assertTrue(direct.isPresent());
        assertEquals("direct", direct.get().name());
        assertEquals(List.of("flushdash"), direct.get().provides());
    }

    @Test
    void strictSubsetParserRejectsOutOfSubsetForms() {
        List<String> rejected =
                List.of(
                        "name: &anchor Anchored\n",
                        "name: *alias\n",
                        "name: |\n  block\n",
                        "name: >\n  folded\n",
                        "? name\n: Explicit\n",
                        "---\nname: DocStart\n",
                        "--- name: DocStart\n",
                        "name: First\nname: Second\n",
                        "name:\n",
                        "name:   \n",
                        "name: Foo\n  nested: bar\n",
                        "name: Foo\nversion: 1\n",
                        "name: Foo\nprovides:\n",
                        "name: Foo\nprovides: [One]\nprovides: [Two]\n",
                        "name: Foo\nprovides:\n  - &anchor Item\n",
                        "name: \"unterminated\n",
                        "name: Foo\nprovides:\n\t- TabItem\n",
                        "provides: [Only]\n",
                        "name: Foo\nprovides: notalist\n",
                        "name: Foo\nprovides: [One,]\n");
        for (String input : rejected) {
            assertTrue(
                    DeployedPluginInventory.parseStrictSubsetYaml(input).isEmpty(),
                    "must reject: " + input.replace("\n", "\\n"));
        }
        assertTrue(DeployedPluginInventory.parseStrictSubsetYaml(null).isEmpty());
        assertTrue(DeployedPluginInventory.parseStrictSubsetYaml("").isEmpty());
        assertTrue(DeployedPluginInventory.parseStrictSubsetYaml("name: 'Quoted Name'\n").isPresent());
        assertTrue(DeployedPluginInventory.parseStrictSubsetYaml("name: Foo\nprovides: []\n").isPresent());
    }

    @Test
    void invalidUtf8AndBrokenJarsAreUnreadable() throws Exception {
        Path plugins = tempDir.resolve("plugins-bad");
        Files.createDirectories(plugins);
        writeJar(plugins.resolve("badutf8.jar"), Map.of("plugin.yml", new byte[] {(byte) 0xC3, 0x28, 'n'}));
        writeJar(plugins.resolve("dup.jar"), Map.of("plugin.yml", utf8("name: Dup\nname: DupAgain\n")));
        writeJar(plugins.resolve("anchor.jar"), Map.of("plugin.yml", utf8("name: &x Anchored\n")));

        var inventory = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertEquals(3, inventory.unreadableJars().size(), inventory.unreadableJars().toString());
        assertFalse(inventory.isDeployed("Dup"));
        assertFalse(inventory.isDeployed("Anchored"));
    }

    @Test
    void cacheHitsOnSameStatsAndReloadsAfterMtimeChange() throws Exception {
        Path plugins = tempDir.resolve("plugins-cache");
        Files.createDirectories(plugins);
        Path jar = plugins.resolve("Alpha.jar");
        writeJar(jar, Map.of("plugin.yml", utf8("name: Alpha\n")));
        long size = Files.size(jar);
        FileTime mtime = Files.getLastModifiedTime(jar);

        var first = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertTrue(first.isDeployed("Alpha"));
        assertTrue(DeployedPluginInventory.scanCacheSize() >= 1);

        byte[] garbage = new byte[(int) size];
        Arrays.fill(garbage, (byte) 'x');
        Files.write(jar, garbage);
        Files.setLastModifiedTime(jar, mtime);
        var second = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertTrue(second.isDeployed("Alpha"), "same (realPath,size,mtimeNanos) must hit the cache");

        Files.setLastModifiedTime(jar, FileTime.from(Instant.ofEpochMilli(mtime.toMillis() + 10_000L)));
        var third = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertFalse(third.isDeployed("Alpha"), "mtime change must invalidate the cache entry");
        assertEquals(1, third.unreadableJars().size());

        writeJar(jar, Map.of("plugin.yml", utf8("name: Gamma\n")));
        Files.setLastModifiedTime(jar, FileTime.from(Instant.ofEpochMilli(mtime.toMillis() + 20_000L)));
        var fourth = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertTrue(fourth.isDeployed("Gamma"));
    }

    @Test
    void injectedParserHandlesRealDescriptorsThatStrictParserRejects() throws Exception {
        Path plugins = tempDir.resolve("plugins-injected");
        Files.createDirectories(plugins);
        writeJar(
                plugins.resolve("real.jar"),
                Map.of("plugin.yml", utf8("name: Whatever\nversion: 1\nmain: com.example.Main\n")));

        var injected =
                DeployedPluginInventory.scan(
                        plugins,
                        List.of(),
                        true,
                        text ->
                                text.contains("name:")
                                        ? Optional.of(
                                                new DeployedPluginInventory.PluginDescriptorMeta(
                                                        "InjectedPlug", List.of("ProvidedAlias")))
                                        : Optional.empty());
        assertTrue(injected.isDeployed("injectedplug"));
        assertTrue(injected.isDeployed("providedalias"));

        DeployedPluginInventory.clearScanCache();
        var strict = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertFalse(strict.isDeployed("injectedplug"));
        assertEquals(1, strict.unreadableJars().size());
    }

    @Test
    void missingAddPluginPathForcesArgsUnknownAndExistingExtraJarIsScanned() throws Exception {
        Path plugins = tempDir.resolve("plugins-empty");
        Files.createDirectories(plugins);
        Path missing = tempDir.resolve("does-not-exist.jar");

        var missingInventory = DeployedPluginInventory.scan(plugins, List.of(missing), true);
        assertFalse(missingInventory.addPluginArgsKnown());
        assertTrue(missingInventory.unreadableJars().contains(missing));

        Path extra = writeJar(tempDir.resolve("extra.jar"), Map.of("plugin.yml", utf8("name: ExtraPlug\n")));
        var withExtra = DeployedPluginInventory.scan(plugins, List.of(extra), true);
        assertTrue(withExtra.isDeployed("extraplug"));
        assertTrue(withExtra.addPluginArgsKnown());
        assertEquals(Optional.of(extra), withExtra.jarPathFor("ExtraPlug"));
    }

    @Test
    void threeRouteExtractionPrefersArgumentsThenCommandLineThenSunJavaCommand() throws Exception {
        Path spacedDir = tempDir.resolve("dir with spaces");
        Files.createDirectories(spacedDir);
        Path jar = writeJar(spacedDir.resolve("My Plugin.jar"), Map.of("plugin.yml", utf8("name: Spaced\n")));
        Path other = writeJar(tempDir.resolve("other.jar"), Map.of("plugin.yml", utf8("name: Other\n")));

        var fromArgs =
                DeployedPluginInventory.extractAddPluginArgs(
                        new String[] {"java", "-jar", "server.jar", "--add-plugin", jar.toString()},
                        "java --add-plugin=" + other,
                        "server.jar --add-plugin=" + other);
        assertTrue(fromArgs.known());
        assertEquals(List.of(jar), fromArgs.paths(), "arguments() route must win");

        var fromCommandLine =
                DeployedPluginInventory.extractAddPluginArgs(
                        null, "java -jar server.jar --add-plugin=\"" + jar + "\"", "server.jar --add-plugin=" + other);
        assertTrue(fromCommandLine.known());
        assertEquals(List.of(jar), fromCommandLine.paths());

        var fromSun =
                DeployedPluginInventory.extractAddPluginArgs(
                        null, null, "server.jar --add-plugin=" + other);
        assertTrue(fromSun.known());
        assertEquals(List.of(other), fromSun.paths());

        var forms =
                DeployedPluginInventory.extractAddPluginArgs(
                        new String[] {
                            "-P", jar.toString(), "--add-plugins=" + other.toString()
                        },
                        null,
                        null);
        assertTrue(forms.known());
        assertEquals(List.of(jar, other), forms.paths());

        var list = DeployedPluginInventory.extractAddPluginArgs(List.of("--add-plugin=" + jar));
        assertTrue(list.known());
        assertEquals(List.of(jar), list.paths());
    }

    @Test
    void commandLineTokenizationFollowsCommandLineToArgvWQuoteAndBackslashRules() {
        assertEquals(
                Optional.of(List.of("a b", "c")),
                DeployedPluginInventory.tokenizeCommandLine("\"a b\" c"));
        // Odd backslashes before a quote: the quote is literal.
        assertEquals(
                Optional.of(List.of("a\"b", "c")),
                DeployedPluginInventory.tokenizeCommandLine("a\\\"b c"));
        // Even backslashes before a closing quote: half the backslashes, quote toggles.
        assertEquals(
                Optional.of(List.of("a\\")),
                DeployedPluginInventory.tokenizeCommandLine("\"a\\\\\""));
        // Escaped quote inside a quoted token.
        assertEquals(
                Optional.of(List.of("a\"b")),
                DeployedPluginInventory.tokenizeCommandLine("\"a\\\"b\""));
        // Backslashes not before a quote are literal (Windows path separators).
        assertEquals(
                Optional.of(List.of("C:\\plugins\\x.jar")),
                DeployedPluginInventory.tokenizeCommandLine("\"C:\\plugins\\x.jar\""));
        assertTrue(DeployedPluginInventory.tokenizeCommandLine("java \"unclosed").isEmpty());
        assertTrue(DeployedPluginInventory.tokenizeCommandLine(null).isEmpty());
    }

    @Test
    void extractionFailsClosedOnUnclosedQuoteEmptyValueInvalidPathAndMissingPath() throws Exception {
        Path realJar = writeJar(tempDir.resolve("real.jar"), Map.of("plugin.yml", utf8("name: Real\n")));

        var unclosedWins =
                DeployedPluginInventory.extractAddPluginArgs(
                        null, "java \"unclosed", "server.jar --add-plugin=" + realJar);
        assertFalse(unclosedWins.known(), "unclosed quote must fail closed immediately");
        assertTrue(unclosedWins.paths().isEmpty());

        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(new String[] {"--add-plugin="}, null, null).known());
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(new String[] {"--add-plugin"}, null, null).known());
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(new String[] {"-P", ""}, null, null).known());
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(new String[] {"--add-plugins="}, null, null)
                        .known());

        var invalid = DeployedPluginInventory.extractAddPluginArgs(new String[] {"--add-plugin=bad\u0000path.jar"}, null, null);
        assertFalse(invalid.known());
        assertTrue(invalid.paths().isEmpty());

        Path missing = tempDir.resolve("missing.jar");
        var missingResult =
                DeployedPluginInventory.extractAddPluginArgs(
                        new String[] {"--add-plugin", missing.toString()}, null, null);
        assertFalse(missingResult.known());

        var allNull = DeployedPluginInventory.extractAddPluginArgs(null, null, null);
        assertFalse(allNull.known());
        assertTrue(allNull.paths().isEmpty());
        assertFalse(DeployedPluginInventory.extractAddPluginArgs(null, "  ", "").known());
    }

    @Test
    void terminatorAndSpaceSplitPathsBehaveFailClosed() throws Exception {
        Path missing = tempDir.resolve("dir with spaces").resolve("extra.jar");

        var afterTerminator =
                DeployedPluginInventory.extractAddPluginArgs(
                        new String[] {"--", "--add-plugin", missing.toString()}, null, null);
        assertTrue(afterTerminator.known());
        assertTrue(afterTerminator.paths().isEmpty());

        var spaceSplit =
                DeployedPluginInventory.extractAddPluginArgs(
                        null, null, "paper.jar --add-plugin=" + missing);
        assertFalse(spaceSplit.known(), "a space-split nonexistent path must fail closed");

        var quotedSpaced =
                DeployedPluginInventory.extractAddPluginArgs(
                        null,
                        "java -jar paper.jar --add-plugin=\"" + missing.getParent() + "\"",
                        null);
        assertFalse(quotedSpaced.known(), "quoted but nonexistent spaced path must fail closed");
    }

    @Test
    void descriptorMetaNormalizesAndFreezesValues() {
        var meta =
                new DeployedPluginInventory.PluginDescriptorMeta(
                        " FuguCore ", Arrays.asList(" FuguBags ", null, " "));
        assertEquals("fugucore", meta.name());
        assertEquals(List.of("fugubags"), meta.provides());
        assertThrows(UnsupportedOperationException.class, () -> meta.provides().add("x"));
    }

    @Test
    void strictAndInjectedParsersDoNotContaminateEachOtherWithoutClearingCache() throws Exception {
        Path plugins = tempDir.resolve("plugins-cross-parser");
        Files.createDirectories(plugins);
        writeJar(
                plugins.resolve("real.jar"),
                Map.of("plugin.yml", utf8("name: Whatever\nversion: 1\nmain: com.example.Main\n")));
        Function<String, Optional<DeployedPluginInventory.PluginDescriptorMeta>> injected =
                text ->
                        Optional.of(
                                new DeployedPluginInventory.PluginDescriptorMeta(
                                        "InjectedPlug", List.of("ProvidedAlias")));

        // Strict first (rejects version/main), then injected: no clearScanCache() in between.
        var strictFirst = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertFalse(strictFirst.isDeployed("injectedplug"));
        assertEquals(1, strictFirst.unreadableJars().size());

        var injectedSecond = DeployedPluginInventory.scan(plugins, List.of(), true, injected);
        assertTrue(injectedSecond.isDeployed("injectedplug"), "injected parser must not see strict result");
        assertTrue(injectedSecond.isDeployed("providedalias"));

        // Injected again (same parser instance may hit its own cache entry) ...
        var injectedAgain = DeployedPluginInventory.scan(plugins, List.of(), true, injected);
        assertTrue(injectedAgain.isDeployed("injectedplug"));

        // ... then strict again: must not see the injected result either.
        var strictAgain = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertFalse(strictAgain.isDeployed("injectedplug"), "strict parser must not see injected result");
        assertFalse(strictAgain.isDeployed("providedalias"));
        assertEquals(1, strictAgain.unreadableJars().size());
    }

    @Test
    void transientIoFailureIsNotCachedAndRecoveredJarIsSeenWithSameStats() throws Exception {
        Path plugins = tempDir.resolve("plugins-recover");
        Files.createDirectories(plugins);
        Path jar = plugins.resolve("flaky.jar");
        Path validSource =
                writeJar(
                        tempDir.resolve("valid-source.jar"),
                        Map.of("plugin.yml", utf8("name: Recovered\n")));
        byte[] validBytes = Files.readAllBytes(validSource);
        byte[] garbage = new byte[validBytes.length];
        Arrays.fill(garbage, (byte) 'x');
        Files.write(jar, garbage);
        long size = Files.size(jar);
        FileTime mtime = Files.getLastModifiedTime(jar);

        var broken = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertFalse(broken.isDeployed("Recovered"));
        assertEquals(1, broken.unreadableJars().size());

        // Repair the file in place, keeping size + mtime identical: only a non-cached failure
        // can now be re-read successfully.
        Files.write(jar, validBytes);
        Files.setLastModifiedTime(jar, mtime);
        assertEquals(size, Files.size(jar));

        var recovered = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertTrue(recovered.isDeployed("Recovered"), "failed scans must not be cached");
        assertTrue(recovered.unreadableJars().isEmpty());
    }

    @Test
    void parserExceptionFailureIsNotCachedAndRetryWithSameParserSucceeds() throws Exception {
        Path plugins = tempDir.resolve("plugins-flaky-parser");
        Files.createDirectories(plugins);
        writeJar(plugins.resolve("plug.jar"), Map.of("plugin.yml", utf8("name: FlakyPlug\n")));
        int[] calls = {0};
        Function<String, Optional<DeployedPluginInventory.PluginDescriptorMeta>> flaky =
                text -> {
                    calls[0]++;
                    if (calls[0] == 1) {
                        throw new IllegalStateException("transient parser failure");
                    }
                    return Optional.of(new DeployedPluginInventory.PluginDescriptorMeta("FlakyPlug", List.of()));
                };

        var first = DeployedPluginInventory.scan(plugins, List.of(), true, flaky);
        assertFalse(first.isDeployed("flakyplug"));
        assertEquals(1, first.unreadableJars().size());

        var second = DeployedPluginInventory.scan(plugins, List.of(), true, flaky);
        assertTrue(second.isDeployed("flakyplug"), "parser failures must not be cached");
        assertTrue(calls[0] >= 2, "retry must actually re-invoke the parser");
    }

    @Test
    void nullPluginsDirFailsClosed() throws Exception {
        var nullOnly = DeployedPluginInventory.scan(null, List.of(), true);
        assertFalse(nullOnly.addPluginArgsKnown(), "null pluginsDir must force argsKnown=false");
        assertTrue(nullOnly.deployedNames().isEmpty());

        Path extra = writeJar(tempDir.resolve("extra-null-dir.jar"), Map.of("plugin.yml", utf8("name: ExtraPlug\n")));
        var withExtra = DeployedPluginInventory.scan(null, List.of(extra), true);
        assertFalse(withExtra.addPluginArgsKnown());
        assertTrue(withExtra.isDeployed("extraplug"));
    }

    @Test
    void descriptorOver256KiBIsUnreadable() throws Exception {
        Path plugins = tempDir.resolve("plugins-too-big");
        Files.createDirectories(plugins);
        String big = "name: TooBig\n# " + "x".repeat(256 * 1024 + 64) + "\n";
        writeJar(plugins.resolve("big.jar"), Map.of("plugin.yml", utf8(big)));

        var inventory = DeployedPluginInventory.scan(plugins, List.of(), true);
        assertFalse(inventory.isDeployed("toobig"), "oversized descriptors must be rejected");
        assertEquals(1, inventory.unreadableJars().size());
    }

    @Test
    void extractionFailsClosedOnEqualsPFormArgfileOptionLikeNextTokenAndBlankSeparators()
            throws Exception {
        Path jar = writeJar(tempDir.resolve("a.jar"), Map.of("plugin.yml", utf8("name: A\n")));
        Path other = writeJar(tempDir.resolve("b.jar"), Map.of("plugin.yml", utf8("name: B\n")));

        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(List.of("-P=" + jar)).known(),
                "-P=<path> must fail closed");
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(List.of("-P" + jar)).known(),
                "-P<path> must fail closed");
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(List.of("--add-pluginXYZ=" + jar)).known(),
                "unrecognized --add-plugin* must fail closed");
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(List.of("@" + tempDir.resolve("args.txt")))
                        .known(),
                "@argfile must fail closed");

        var nextIsTerminator =
                DeployedPluginInventory.extractAddPluginArgs(List.of("-P", "--", jar.toString()));
        assertFalse(nextIsTerminator.known(), "separated flag followed by -- must not consume it");
        assertTrue(nextIsTerminator.paths().isEmpty());
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(
                                List.of("--add-plugin", "--other-flag"))
                        .known(),
                "separated flag followed by an option-like token must fail closed");
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(List.of("-P", "-something.jar")).known());

        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(List.of("--add-plugin=" + jar + ";"))
                        .known(),
                "trailing empty separator element must fail closed");
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(List.of("--add-plugin=;" + jar)).known());
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(
                                List.of("--add-plugin=" + jar + ";;" + other))
                        .known(),
                "blank separator element must fail closed");
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(
                                List.of("--add-plugin=" + jar + "," + other + ","))
                        .known());

        Path notJar = tempDir.resolve("readme.txt");
        Files.writeString(notJar, "not a jar");
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(List.of("--add-plugin=" + notJar)).known(),
                "non-.jar add-plugin paths must fail closed");
        assertFalse(
                DeployedPluginInventory.extractAddPluginArgs(List.of("--add-plugin=" + tempDir)).known(),
                "directory add-plugin paths must fail closed");

        var validSeparated =
                DeployedPluginInventory.extractAddPluginArgs(
                        List.of("--add-plugin=" + jar + ";" + other));
        assertTrue(validSeparated.known());
        assertEquals(List.of(jar, other), validSeparated.paths());
    }

    @Test
    void strictSubsetParserRejectsColonTabEscapePlainNullBoolAndAnchors() {
        List<String> rejected =
                List.of(
                        "name:Foo\n",
                        "name: Foo\nprovides:[One]\n",
                        "name: Foo\nprovides:\n  \t- Item\n",
                        " \tname: Foo\n",
                        "name: \"Bad\\u0041\"\n",
                        "name: \"Bad\\x41\"\n",
                        "name: \"Bad\\B\"\n",
                        "name: null\n",
                        "name: Null\n",
                        "name: ~\n",
                        "name: true\n",
                        "name: FALSE\n",
                        "name: Foo\nprovides: [null]\n",
                        "name: Foo\nprovides:\n  - true\n",
                        "name: Foo &anchor\n",
                        "name: Foo *alias\n",
                        "name: Foo&anchor\n",
                        "name: Foo\nprovides: [One &anchor]\n");
        for (String input : rejected) {
            assertTrue(
                    DeployedPluginInventory.parseStrictSubsetYaml(input).isEmpty(),
                    "must reject: " + input.replace("\n", "\\n"));
        }
        // Allowed double-quote escapes still parse.
        assertTrue(
                DeployedPluginInventory.parseStrictSubsetYaml("name: \"A\\tB\"\n").isPresent());
        assertTrue(
                DeployedPluginInventory.parseStrictSubsetYaml("name: \"A\\\\B\"\n").isPresent());
    }
}
