package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.DeployedPluginInventory;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.bukkit.plugin.Plugin;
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

    // ---- B-243c-1 Q4-3: WorldEdit/WorldGuard reflective integration ----

    static Plugin stubPlugin(String name, boolean enabled) {
        return (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getName":
                            return name;
                        case "isEnabled":
                            return enabled;
                        case "getLogger":
                            return Logger.getLogger("stub-" + name);
                        case "equals":
                            return proxy == args[0];
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "toString":
                            return "StubPlugin(" + name + ")";
                        default:
                            Class<?> rt = method.getReturnType();
                            if (rt == boolean.class) {
                                return false;
                            }
                            if (rt == int.class) {
                                return 0;
                            }
                            if (rt == long.class) {
                                return 0L;
                            }
                            if (rt == float.class) {
                                return 0f;
                            }
                            if (rt == double.class) {
                                return 0d;
                            }
                            return null;
                    }
                });
    }

    static final class FakeWorldGuardProbe implements WorldGuardProbe {
        boolean healthy = true;
        final Map<String, WorldGuardProbe.CellResult> cells = new HashMap<>();
        final Set<UUID> useRegionsFalseWorlds = new HashSet<>();
        WorldGuardProbe.CellResult defaultResult = WorldGuardProbe.CellResult.unowned();
        int queryCalls;

        @Override
        public boolean isHealthy(Plugin wg) {
            return wg != null && wg.isEnabled() && healthy;
        }

        @Override
        public WorldGuardProbe.CellResult queryCell(Plugin wg, UUID worldId, int x, int y, int z) {
            queryCalls++;
            if (worldId != null && useRegionsFalseWorlds.contains(worldId)) {
                return WorldGuardProbe.CellResult.unowned();
            }
            return cells.getOrDefault(key(worldId, x, y, z), defaultResult);
        }

        void put(UUID worldId, int x, int y, int z, WorldGuardProbe.CellResult result) {
            cells.put(key(worldId, x, y, z), result);
        }

        static String key(UUID worldId, int x, int y, int z) {
            return worldId + ":" + x + ":" + y + ":" + z;
        }
    }

    private static EnchantActionGuardHelper newHelper(
            DeployedPluginInventory inventory, Map<String, Plugin> plugins, WorldGuardProbe probe) {
        return new EnchantActionGuardHelper(
                () -> inventory, contract -> List.of(), name -> plugins.get(name), "FuguEnchantBridge", probe);
    }

    private static void writePluginJar(Path dir, String fileName, String pluginName) throws Exception {
        Path jar = dir.resolve(fileName);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry("plugin.yml"));
            zip.write(("name: " + pluginName + "\n").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    @Test
    void healthyWorldEditWorldGuardAllowsMendingAndAnswersCells(@TempDir Path dir) {
        DeployedPluginInventory inventory = DeployedPluginInventory.scan(dir, List.of(), true);
        var probe = new FakeWorldGuardProbe();
        Map<String, Plugin> plugins = new HashMap<>();
        plugins.put("WorldEdit", stubPlugin("WorldEdit", true));
        plugins.put("WorldGuard", stubPlugin("WorldGuard", true));
        EnchantActionGuardHelper helper = newHelper(inventory, plugins, probe);
        UUID worldId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();

        assertFalse(helper.hasUnintegratedDeployed());
        assertEquals(
                EnchantActionGuardHelper.GuardVerdict.ALLOWED,
                helper.evaluateBetterMendingGuards(playerId, worldId));
        assertEquals(
                EnchantActionGuardHelper.BlockVerdict.UNOWNED,
                helper.aggregateProtectedBlock(worldId, 0, 64, 0));

        probe.put(worldId, 0, 64, 0, WorldGuardProbe.CellResult.owned("spawn"));
        assertEquals(
                EnchantActionGuardHelper.BlockVerdict.OWNED,
                helper.aggregateProtectedBlock(worldId, 0, 64, 0));

        UUID bossWorld = UUID.randomUUID();
        probe.useRegionsFalseWorlds.add(bossWorld);
        assertEquals(
                EnchantActionGuardHelper.BlockVerdict.UNOWNED,
                helper.aggregateProtectedBlock(bossWorld, 0, 64, 0),
                "useRegions == false worlds delegate to the Fugu SPI (UNOWNED here)");

        probe.put(worldId, 5, 64, 5, WorldGuardProbe.CellResult.unknown("boom"));
        assertEquals(
                EnchantActionGuardHelper.BlockVerdict.UNKNOWN,
                helper.aggregateProtectedBlock(worldId, 5, 64, 5));
    }

    @Test
    void healthyWorldGuardFoundByNormalizedNameIntegrates(@TempDir Path dir) {
        DeployedPluginInventory inventory = DeployedPluginInventory.scan(dir, List.of(), true);
        Map<String, Plugin> plugins = new HashMap<>();
        plugins.put("worldedit", stubPlugin("worldedit", true));
        plugins.put("worldguard", stubPlugin("worldguard", true));
        EnchantActionGuardHelper helper =
                newHelper(inventory, plugins, new FakeWorldGuardProbe());
        assertFalse(helper.hasUnintegratedDeployed());
        assertEquals(
                EnchantActionGuardHelper.GuardVerdict.ALLOWED,
                helper.evaluateBetterMendingGuards(UUID.randomUUID(), UUID.randomUUID()));
    }

    @Test
    void enabledWorldEditAloneIntegratesWithoutWorldGuardQuery(@TempDir Path dir) {
        DeployedPluginInventory inventory = DeployedPluginInventory.scan(dir, List.of(), true);
        var probe = new FakeWorldGuardProbe();
        Map<String, Plugin> plugins = Map.of("WorldEdit", stubPlugin("WorldEdit", true));
        EnchantActionGuardHelper helper = newHelper(inventory, plugins, probe);
        assertFalse(helper.hasUnintegratedDeployed());
        assertEquals(
                EnchantActionGuardHelper.GuardVerdict.ALLOWED,
                helper.evaluateBetterMendingGuards(UUID.randomUUID(), UUID.randomUUID()));
        assertEquals(
                EnchantActionGuardHelper.BlockVerdict.UNOWNED,
                helper.aggregateProtectedBlock(UUID.randomUUID(), 0, 64, 0));
        assertEquals(0, probe.queryCalls, "no WorldGuard: no cell query runs");
    }

    @Test
    void unhealthyDisabledOrDeployedOnlyWorldGuardFailsClosed(@TempDir Path dir) throws Exception {
        UUID worldId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();

        // Loaded but probe-unhealthy WorldGuard (plain stub / uninitialised platform).
        var unhealthy = new FakeWorldGuardProbe();
        unhealthy.healthy = false;
        Map<String, Plugin> unhealthyPlugins = new HashMap<>();
        unhealthyPlugins.put("WorldEdit", stubPlugin("WorldEdit", true));
        unhealthyPlugins.put("WorldGuard", stubPlugin("WorldGuard", true));
        EnchantActionGuardHelper unhealthyHelper =
                newHelper(DeployedPluginInventory.scan(dir, List.of(), true), unhealthyPlugins, unhealthy);
        assertTrue(unhealthyHelper.hasUnintegratedDeployed());
        assertEquals(
                EnchantActionGuardHelper.GuardVerdict.UNKNOWN,
                unhealthyHelper.evaluateBetterMendingGuards(playerId, worldId));
        assertEquals(
                EnchantActionGuardHelper.BlockVerdict.UNKNOWN,
                unhealthyHelper.aggregateProtectedBlock(worldId, 0, 64, 0));

        // Disabled loaded WorldEdit.
        Map<String, Plugin> disabledPlugins =
                Map.of("WorldEdit", stubPlugin("WorldEdit", false));
        EnchantActionGuardHelper disabledHelper = newHelper(
                DeployedPluginInventory.scan(dir, List.of(), true),
                disabledPlugins,
                new FakeWorldGuardProbe());
        assertTrue(disabledHelper.hasUnintegratedDeployed());
        assertEquals(
                EnchantActionGuardHelper.GuardVerdict.UNKNOWN,
                disabledHelper.evaluateBetterMendingGuards(playerId, worldId));

        // Deployed JARs only (not loaded): Fail-Closed even with a healthy probe.
        writePluginJar(dir, "WorldEdit.jar", "WorldEdit");
        writePluginJar(dir, "WorldGuard.jar", "WorldGuard");
        DeployedPluginInventory deployedOnly = DeployedPluginInventory.scan(dir, List.of(), true);
        assertTrue(deployedOnly.isDeployed("worldguard"));
        assertTrue(deployedOnly.isDeployed("worldedit"));
        EnchantActionGuardHelper deployedHelper =
                newHelper(deployedOnly, Map.of(), new FakeWorldGuardProbe());
        assertTrue(deployedHelper.hasUnintegratedDeployed());
        assertEquals(
                EnchantActionGuardHelper.GuardVerdict.UNKNOWN,
                deployedHelper.evaluateBetterMendingGuards(playerId, worldId));
        assertEquals(
                EnchantActionGuardHelper.BlockVerdict.UNKNOWN,
                deployedHelper.aggregateProtectedBlock(worldId, 0, 64, 0));
    }

    @Test
    void otherUnintegratedPluginsStillFailClosedWithHealthyWorldGuard(@TempDir Path dir) {
        DeployedPluginInventory inventory = DeployedPluginInventory.scan(dir, List.of(), true);
        Map<String, Plugin> plugins = new HashMap<>();
        plugins.put("WorldEdit", stubPlugin("WorldEdit", true));
        plugins.put("WorldGuard", stubPlugin("WorldGuard", true));
        plugins.put("FastAsyncWorldEdit", stubPlugin("FastAsyncWorldEdit", true));
        EnchantActionGuardHelper helper =
                newHelper(inventory, plugins, new FakeWorldGuardProbe());
        assertTrue(helper.hasUnintegratedDeployed());
        assertEquals(
                EnchantActionGuardHelper.GuardVerdict.UNKNOWN,
                helper.evaluateBetterMendingGuards(UUID.randomUUID(), UUID.randomUUID()));
        assertEquals(
                EnchantActionGuardHelper.BlockVerdict.UNKNOWN,
                helper.aggregateProtectedBlock(UUID.randomUUID(), 0, 64, 0));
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
