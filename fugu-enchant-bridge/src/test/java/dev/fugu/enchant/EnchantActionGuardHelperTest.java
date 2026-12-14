package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.DeployedPluginInventory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class EnchantActionGuardHelperTest {
    @Test
    void tokenizeHandlesQuotedPathsWithSpaces() {
        List<String> tokens =
                EnchantActionGuardHelper.tokenizeCommandLine(
                        "java -jar \"C:\\server dir\\paper.jar\" --add-plugin=\"C:\\my plugins\\x.jar\"");
        assertNotNull(tokens);
        assertTrue(tokens.contains("C:\\server dir\\paper.jar"), tokens::toString);
        assertTrue(
                tokens.stream().anyMatch(t -> t.contains("my plugins")), tokens::toString);
    }

    @Test
    void tokenizeRejectsUnclosedQuote() {
        assertNull(EnchantActionGuardHelper.tokenizeCommandLine("java \"unterminated"));
    }

    @Test
    void tokenizeCollapsesBackslashesBeforeQuotes() {
        // 2n backslashes before a quote -> n literal backslashes + delimiter.
        List<String> tokens =
                EnchantActionGuardHelper.tokenizeCommandLine("a\\\\\"b c\"");
        assertNotNull(tokens);
        // Paired backslashes collapse to one literal; the quote opens a quoted region, so the
        // space inside stays part of the same token.
        assertEquals(1, tokens.size());
        assertEquals("a\\b c", tokens.get(0));
    }

    @Test
    void extractAddPluginArgsKnownAndUnknownForms(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("extra.jar");
        Files.write(jar, new byte[] {1});

        DeployedPluginInventory.AddPluginArgs known =
                EnchantActionGuardHelper.extractAddPluginArgs(
                        List.of("paper.jar", "--add-plugin", jar.toString()));
        assertTrue(known.known());
        assertEquals(1, known.paths().size());

        // Terminator stops option parsing.
        DeployedPluginInventory.AddPluginArgs afterTerminator =
                EnchantActionGuardHelper.extractAddPluginArgs(
                        List.of("paper.jar", "--", "--add-plugin", jar.toString()));
        assertTrue(afterTerminator.known());
        assertTrue(afterTerminator.paths().isEmpty());

        // Nonexistent extracted path -> unknown (never NOT_INSTALLED).
        DeployedPluginInventory.AddPluginArgs missing =
                EnchantActionGuardHelper.extractAddPluginArgs(
                        List.of("paper.jar", "--add-plugin=" + dir.resolve("nope.jar")));
        assertFalse(missing.known());

        // Empty --add-plugin= value -> unknown.
        DeployedPluginInventory.AddPluginArgs emptyValue =
                EnchantActionGuardHelper.extractAddPluginArgs(List.of("paper.jar", "--add-plugin="));
        assertFalse(emptyValue.known());

        // Missing value -> unknown.
        DeployedPluginInventory.AddPluginArgs missingValue =
                EnchantActionGuardHelper.extractAddPluginArgs(List.of("paper.jar", "-P"));
        assertFalse(missingValue.known());
    }

    @Test
    void classifyDeployedIsFailClosed(@TempDir Path dir) throws Exception {
        DeployedPluginInventory emptyKnown = DeployedPluginInventory.scan(dir, List.of(), true);
        assertEquals(
                EnchantActionGuardHelper.DeployedState.NOT_DEPLOYED,
                EnchantActionGuardHelper.classifyDeployed(emptyKnown, "FuguQoL", false));
        assertEquals(
                EnchantActionGuardHelper.DeployedState.LOADED,
                EnchantActionGuardHelper.classifyDeployed(emptyKnown, "FuguQoL", true));

        DeployedPluginInventory unknownArgs = DeployedPluginInventory.scan(null, List.of(), false);
        assertEquals(
                EnchantActionGuardHelper.DeployedState.UNKNOWN,
                EnchantActionGuardHelper.classifyDeployed(unknownArgs, "FuguQoL", false));
    }

    @Test
    void spiMatrixJsonUsesCanonicalObjectShape(@TempDir Path dir) {
        DeployedPluginInventory inventory = DeployedPluginInventory.scan(dir, List.of(), true);
        EnchantActionGuardHelper helper =
                new EnchantActionGuardHelper(
                        () -> inventory, contract -> List.of(), name -> null, "FuguEnchantBridge");
        String json = helper.spiMatrixJson();
        assertTrue(json.contains("\"contract\":\"ProtectedBlockQuerySpi\""), json);
        assertTrue(json.contains("\"contract\":\"PlayerActionGuardSpi\""), json);
        assertTrue(json.contains("\"contract\":\"EnchantDurabilityQuerySpi\""), json);
        assertTrue(json.contains("\"state\":\"NOT_INSTALLED\""), json);
        assertTrue(json.contains("\"provider\":\"\""), json);
        assertTrue(json.contains("\"reg_gen\":0"), json);
        assertTrue(json.contains("\"load_gen\":0"), json);
        assertFalse(json.contains("provider_id"), json);
        // 13 protected-block + 8 action-guard + 1 enchant-durability records.
        long entries = json.chars().filter(ch -> ch == '{').count();
        assertEquals(22, entries, json);
    }

    @Test
    void deployedButNotLoadedIsNeverNotInstalled(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("FakeQoL.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry("plugin.yml"));
            zip.write("name: FakeQoL\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        DeployedPluginInventory inventory = DeployedPluginInventory.scan(dir, List.of(), true);
        assertTrue(inventory.isDeployed("fakeqol"));
        assertEquals(
                EnchantActionGuardHelper.DeployedState.DEPLOYED_NOT_LOADED,
                EnchantActionGuardHelper.classifyDeployed(inventory, "FakeQoL", false));
        assertEquals(
                EnchantActionGuardHelper.DeployedState.LOADED,
                EnchantActionGuardHelper.classifyDeployed(inventory, "FakeQoL", true));
    }
}
