package dev.fugu.qol.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.DeployedPluginInventory;
import dev.fugu.api.qol.DurabilitySnapshot;
import dev.fugu.api.qol.EnchantDurabilityQuerySpi;
import dev.fugu.api.qol.HandKind;
import dev.fugu.api.qol.InteractInputClaimService;
import dev.fugu.api.qol.MeleeDerivedReach;
import dev.fugu.api.qol.MendingMetricsSnapshot;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.qol.FuguQolPlugin;
import dev.fugu.qol.feature.concrete.ConcreteMixerPorts;
import dev.fugu.qol.feature.dragon.DragonCorePort;
import dev.fugu.qol.feature.loader.FuelChunkLoaderService;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Wave 1b-2 SPI wiring verification (no live server): the 6-layer verification of
 * {@link CoreSpiBridge}, the deterministic 22-record matrix, the own loader protection SPI,
 * the {@code InteractInputClaimService} delegation, the real {@link CoreDragonPort} mapping
 * and the Profile S isolation of {@code FuguQolPlugin} / {@link SpiPortHolder}.
 */
class CoreSpiBridgeTest {

    @TempDir Path tempDir;

    private static final AtomicInteger DIR_SEQ = new AtomicInteger();

    // ---- fakes ----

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

    static class FakeBlockSpi implements ProtectedBlockQuerySpi {
        final String plugin;
        BlockOwnershipQueryResult blockResult = BlockOwnershipQueryResult.provenUnowned("fake");
        BlockOwnershipQueryResult entityResult = BlockOwnershipQueryResult.provenUnowned("fake");
        boolean ready = true;
        boolean explicit = false;
        long loadGen = 1L;
        long regGen = 1L;
        int blockCalls;
        int entityCalls;

        FakeBlockSpi(String plugin) {
            this.plugin = plugin;
        }

        @Override public String providerId() { return "fake-" + plugin; }
        @Override public String pluginName() { return plugin; }
        @Override public long registrationGeneration() { return regGen; }
        @Override public long loadGeneration() { return loadGen; }
        @Override public boolean isReady() { return ready; }
        @Override public boolean isExplicitlyDisabled() { return explicit; }

        @Override
        public BlockOwnershipQueryResult queryBlock(UUID worldId, int x, int y, int z) {
            blockCalls++;
            return blockResult;
        }

        @Override
        public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
            entityCalls++;
            return entityResult;
        }
    }

    static class FakeGuardSpi implements PlayerActionGuardSpi {
        final String plugin;
        ActionGuardDecision action = ActionGuardDecision.ALLOWED;
        RespawnRightDecision respawn = RespawnRightDecision.NOT_OVERRIDDEN;
        RetaliationExposure retaliation = RetaliationExposure.NONE;
        boolean ready = true;
        boolean explicit = false;
        long loadGen = 1L;
        RespawnContext lastContext;
        UUID lastPlayer;
        ActionKind lastAction;

        FakeGuardSpi(String plugin) {
            this.plugin = plugin;
        }

        @Override public String providerId() { return "fake-guard-" + plugin; }
        @Override public String pluginName() { return plugin; }
        @Override public long registrationGeneration() { return 1L; }
        @Override public long loadGeneration() { return loadGen; }
        @Override public boolean isReady() { return ready; }
        @Override public boolean isExplicitlyDisabled() { return explicit; }

        @Override
        public ActionGuardDecision evaluateAction(UUID playerId, ActionKind actionKind, UUID worldId) {
            lastPlayer = playerId;
            lastAction = actionKind;
            return action;
        }

        @Override
        public RespawnRightDecision evaluateRespawnRight(UUID playerId, RespawnContext context) {
            lastPlayer = playerId;
            lastContext = context;
            return respawn;
        }

        @Override
        public RetaliationExposure inspectDamageRetaliation(UUID entityOrPlayerId) {
            return retaliation;
        }
    }

    static class FakeDurabilitySpi implements EnchantDurabilityQuerySpi {
        DurabilitySnapshot slot = DurabilitySnapshot.known(50, 100);
        MeleeDerivedReach reach = MeleeDerivedReach.known(2, 3.5, 1, 4.5, false, 0);
        RetaliationExposure thorns = RetaliationExposure.NONE;
        MendingMetricsSnapshot metrics =
                new MendingMetricsSnapshot(10L, 7L, 1L, 2L, 42L, 3, 1.5, 9.5, 2.5, 8.5, 3.5, 7.5, true);
        boolean ready = true;
        long loadGen = 1L;

        @Override public String providerId() { return "fake-durability"; }
        @Override public String pluginName() { return "FuguEnchantBridge"; }
        @Override public long registrationGeneration() { return 1L; }
        @Override public long loadGeneration() { return loadGen; }
        @Override public boolean isReady() { return ready; }
        @Override public DurabilitySnapshot inspectPlayerSlot(UUID playerId, int invSlot) { return slot; }
        @Override public MeleeDerivedReach inspectMeleeDerivedReach(UUID attackerId) { return reach; }
        @Override public RetaliationExposure hasThornsReflection(UUID attackerId) { return thorns; }
        @Override public MendingMetricsSnapshot mendingMetrics() { return metrics; }
    }

    static final class FakeRegistrations implements CoreSpiBridge.RegistrationSource {
        final Map<Class<?>, List<RegisteredServiceProvider<?>>> byContract = new HashMap<>();

        @Override
        public List<RegisteredServiceProvider<?>> registrations(Class<?> contract) {
            return List.copyOf(byContract.getOrDefault(contract, List.of()));
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public boolean register(Class<?> contract, Object provider, Plugin owner) {
            List<RegisteredServiceProvider<?>> list =
                    byContract.computeIfAbsent(contract, ignored -> new ArrayList<>());
            list.removeIf(reg -> reg.getProvider() == provider);
            list.add(new RegisteredServiceProvider(contract, provider, ServicePriority.Normal, owner));
            return true;
        }

        @Override
        public void unregister(Class<?> contract, Object provider) {
            List<RegisteredServiceProvider<?>> list = byContract.get(contract);
            if (list != null) {
                list.removeIf(reg -> reg.getProvider() == provider);
            }
        }

        void addProvider(Object provider, Plugin owner) {
            if (provider instanceof ProtectedBlockQuerySpi) {
                register(ProtectedBlockQuerySpi.class, provider, owner);
            } else if (provider instanceof PlayerActionGuardSpi) {
                register(PlayerActionGuardSpi.class, provider, owner);
            } else if (provider instanceof EnchantDurabilityQuerySpi) {
                register(EnchantDurabilityQuerySpi.class, provider, owner);
            }
        }

        int count(Class<?> contract) {
            return byContract.getOrDefault(contract, List.of()).size();
        }
    }

    static final class FakeWorldGuardProbe implements WorldGuardProbe {
        boolean healthy = true;
        final Map<String, WorldGuardProbe.CellResult> cells = new HashMap<>();
        final Set<UUID> useRegionsFalseWorlds = new HashSet<>();
        WorldGuardProbe.CellResult defaultResult = WorldGuardProbe.CellResult.unowned();
        int healthyCalls;
        int queryCalls;

        @Override
        public boolean isHealthy(Plugin wg) {
            healthyCalls++;
            return wg != null && wg.isEnabled() && healthy;
        }

        @Override
        public WorldGuardProbe.CellResult queryCell(Plugin wg, UUID worldId, int x, int y, int z) {
            queryCalls++;
            if (worldId != null && useRegionsFalseWorlds.contains(worldId)) {
                // Mirrors the reflective probe for regions.enable: false boss worlds.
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

    static final class Fixture {
        final Map<String, Plugin> plugins = new HashMap<>();
        final FakeRegistrations registrations = new FakeRegistrations();
        final AtomicBoolean trusted = new AtomicBoolean(true);
        final Set<String> unloadedChunks = new HashSet<>();
        final UUID worldId = UUID.randomUUID();
        final UUID entityId = UUID.randomUUID();
        int[] entityCell = new int[] {0, 64, 0};
        final List<FuelChunkLoaderService.LoaderRow> loaderRows = new ArrayList<>();
        final QolOwnProtectionSpi ownSpi;
        final CoreSpiBridge bridge;
        DragonCorePort dragon = DragonCorePort.failClosed();

        Fixture(Path pluginsDir, boolean argsKnown, DragonCorePort dragonPort) {
            this(pluginsDir, argsKnown, dragonPort, WorldGuardProbe.reflective());
        }

        Fixture(Path pluginsDir, boolean argsKnown, DragonCorePort dragonPort, WorldGuardProbe probe) {
            DeployedPluginInventory inventory =
                    DeployedPluginInventory.scan(pluginsDir, List.of(), argsKnown);
            this.ownSpi = new QolOwnProtectionSpi(
                    () -> loaderRows,
                    (world, cx, cz) -> !unloadedChunks.contains(cx + "," + cz),
                    (world, entity) -> entityCell);
            this.dragon = dragonPort == null ? dragon : dragonPort;
            DragonCorePort dragonRef = this.dragon;
            this.bridge = new CoreSpiBridge(
                    name -> plugins.get(name),
                    registrations,
                    (reg, owner) -> trusted.get(),
                    (world, cx, cz) -> !unloadedChunks.contains(cx + "," + cz),
                    (world, entity) -> entityCell,
                    () -> inventory,
                    ownSpi,
                    () -> dragonRef,
                    probe);
            bridge.sync();
        }

        Plugin addPlugin(String displayName) {
            return addPlugin(displayName, true);
        }

        Plugin addPlugin(String displayName, boolean enabled) {
            Plugin plugin = stubPlugin(displayName, enabled);
            plugins.put(displayName, plugin);
            return plugin;
        }

        void addProvider(Object provider, String displayName) {
            registrations.addProvider(provider, addPlugin(displayName));
        }
    }

    private Path newPluginsDir() throws Exception {
        Path dir = tempDir.resolve("plugins-" + DIR_SEQ.incrementAndGet());
        Files.createDirectories(dir);
        return dir;
    }

    private Fixture newFixture() throws Exception {
        return new Fixture(newPluginsDir(), true, null);
    }

    private Fixture newFixture(WorldGuardProbe probe) throws Exception {
        return new Fixture(newPluginsDir(), true, null, probe);
    }

    private Fixture newFixture(Path pluginsDir, WorldGuardProbe probe) throws Exception {
        return new Fixture(pluginsDir, true, null, probe);
    }

    private static Path writePluginJar(Path dir, String fileName, String pluginName) throws Exception {
        Path jar = dir.resolve(fileName);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new ZipEntry("paper-plugin.yml"));
            out.write(("name: " + pluginName + "\n").getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return jar;
    }

    private static FuelChunkLoaderService.LoaderRow loaderRow(UUID worldId, int x, int y, int z, String status) {
        return new FuelChunkLoaderService.LoaderRow(
                UUID.randomUUID().toString(),
                UUID.randomUUID(),
                worldId,
                "world",
                x >> 4,
                z >> 4,
                x,
                y,
                z,
                status,
                1000L,
                1L,
                1L,
                null,
                null,
                0L,
                0L);
    }

    /** Extracts a string field from a spi_matrix JSON object entry. */
    private static String jsonField(String entry, String key) {
        String needle = "\"" + key + "\":\"";
        int start = entry.indexOf(needle);
        if (start < 0) {
            return null;
        }
        start += needle.length();
        int end = entry.indexOf('"', start);
        return end < 0 ? null : entry.substring(start, end);
    }

    private static String matrixStatus(List<String> entries, String contract, String plugin) {
        for (String entry : entries) {
            if (contract.equals(jsonField(entry, "contract")) && plugin.equals(jsonField(entry, "plugin"))) {
                return jsonField(entry, "state");
            }
        }
        return null;
    }

    private static String matrixEntry(List<String> entries, String contract, String plugin) {
        for (String entry : entries) {
            if (contract.equals(jsonField(entry, "contract")) && plugin.equals(jsonField(entry, "plugin"))) {
                return entry;
            }
        }
        return null;
    }

    // ---- matrix ----

    @Test
    void matrixHas22DeterministicRecords() throws Exception {
        Fixture fixture = newFixture();
        fixture.addPlugin("FuguQoL");
        assertTrue(fixture.bridge.registerOwnSpi());

        List<String> entries = fixture.bridge.spiMatrixEntries();
        assertEquals(22, entries.size(), entries.toString());
        assertEquals(
                List.of(
                        "FuguCombat", "FuguCooking", "FuguEnchantBridge", "FuguFishing", "FuguGacha",
                        "FuguJukebox", "FuguLounge", "FuguMarket", "FuguPotions", "FuguQoL", "FuguRaid",
                        "FuguRpg", "FuguSignShop"),
                entries.subList(0, 13).stream().map(e -> jsonField(e, "plugin")).toList());
        assertEquals(
                List.of(
                        "FuguCombat", "FuguCooking", "FuguEnchantBridge", "FuguFishing", "FuguLounge",
                        "FuguPotions", "FuguRaid", "FuguRpg"),
                entries.subList(13, 21).stream().map(e -> jsonField(e, "plugin")).toList());
        assertEquals("FuguEnchantBridge", jsonField(entries.get(21), "plugin"));
        for (String entry : entries.subList(0, 13)) {
            assertEquals("ProtectedBlockQuerySpi", jsonField(entry, "contract"), entry);
            assertTrue(entry.startsWith("{\"contract\":"), entry);
            assertTrue(entry.contains("\"reg_gen\":") && entry.contains("\"load_gen\":") && entry.contains("\"reason\":"), entry);
        }
        assertTrue(
                fixture.bridge.spiMatrixJson().startsWith("[{\"contract\":\"ProtectedBlockQuerySpi\""),
                fixture.bridge.spiMatrixJson());
        assertEquals("REGISTERED_NOT_READY", matrixStatus(entries, "ProtectedBlockQuerySpi", "FuguQoL"));
        assertEquals("NOT_INSTALLED", matrixStatus(entries, "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals("NOT_INSTALLED", matrixStatus(entries, "EnchantDurabilityQuerySpi", "FuguEnchantBridge"));

        fixture.ownSpi.markReady();
        List<String> ready = fixture.bridge.spiMatrixEntries();
        assertEquals("REGISTERED_READY", matrixStatus(ready, "ProtectedBlockQuerySpi", "FuguQoL"));
        assertTrue(ready.toString().contains("\"load_gen\":1"), ready.toString());
    }

    @Test
    void syncAdvancesSpiDirectoryVersion() throws Exception {
        Fixture fixture = newFixture();
        long before = fixture.bridge.spiDirectoryVersion();
        fixture.bridge.sync();
        assertEquals(before + 1, fixture.bridge.spiDirectoryVersion());
        fixture.bridge.sync();
        assertEquals(before + 2, fixture.bridge.spiDirectoryVersion());
    }

    // ---- layer 2: duplicate / trust / ready / explicit-disabled ----

    @Test
    void duplicateRegistrationIsRejected() throws Exception {
        Fixture fixture = newFixture();
        Plugin combat = fixture.addPlugin("FuguCombat");
        fixture.registrations.addProvider(new FakeBlockSpi("FuguCombat"), combat);
        fixture.registrations.addProvider(new FakeBlockSpi("FuguCombat"), combat);

        assertEquals(
                "REGISTERED_DUPLICATE",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());
    }

    @Test
    void untrustedProviderIsRejected() throws Exception {
        Fixture fixture = newFixture();
        fixture.trusted.set(false);
        fixture.addProvider(new FakeBlockSpi("FuguCombat"), "FuguCombat");

        assertEquals(
                "REGISTERED_UNTRUSTED",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());
    }

    @Test
    void notReadyIsUnknownAndExplicitDisabledIsNormalNonOwner() throws Exception {
        Fixture fixture = newFixture();
        FakeBlockSpi combat = new FakeBlockSpi("FuguCombat");
        combat.ready = false;
        fixture.addProvider(combat, "FuguCombat");

        List<String> notReadyEntries = fixture.bridge.spiMatrixEntries();
        assertEquals(
                "REGISTERED_NOT_READY",
                matrixStatus(notReadyEntries, "ProtectedBlockQuerySpi", "FuguCombat"));
        String notReadyEntry = matrixEntry(notReadyEntries, "ProtectedBlockQuerySpi", "FuguCombat");
        assertTrue(
                notReadyEntry.contains("\"provider\":\"fake-FuguCombat\"")
                        && notReadyEntry.contains("\"reg_gen\":1")
                        && notReadyEntry.contains("\"load_gen\":1"),
                "UNKNOWN diag rows must keep provider/generation evidence: " + notReadyEntry);
        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());

        combat.explicit = true;
        assertEquals(
                "REGISTERED_EXPLICIT_DISABLED",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind(),
                "explicitly disabled registration is a normal non-owner");
    }

    // ---- layer 1: inventory collation ----

    @Test
    void deployedButNotLoadedFailsClosed() throws Exception {
        Path dir = newPluginsDir();
        writePluginJar(dir, "FuguCombat.jar", "FuguCombat");
        Fixture fixture = new Fixture(dir, true, null);

        assertEquals(
                "DEPLOYED_NOT_LOADED",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());
    }

    @Test
    void unreadableJarsFailClosedForEverything() throws Exception {
        Path dir = newPluginsDir();
        Files.write(dir.resolve("broken.jar"), new byte[] {1, 2, 3, 4});
        Fixture fixture = new Fixture(dir, true, null);

        List<String> entries = fixture.bridge.spiMatrixEntries();
        assertEquals(22, entries.size());
        assertEquals(
                "UNKNOWN_UNREADABLE_JARS",
                matrixStatus(entries, "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());
    }

    @Test
    void unknownAddPluginArgsNeverAssertNotInstalled() throws Exception {
        Fixture fixture = new Fixture(newPluginsDir(), false, null);

        assertEquals(
                "UNKNOWN_ARGS_UNKNOWN",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());
    }

    // ---- layer 6: unintegrated plugins ----

    @Test
    void unintegratedPluginLoadedFailsClosed() throws Exception {
        Fixture fixture = newFixture();
        fixture.addProvider(new FakeBlockSpi("FuguCombat"), "FuguCombat");
        fixture.addPlugin("WorldGuard");

        assertEquals(
                "UNKNOWN_UNINTEGRATED_PRESENT",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());
        assertEquals(
                ActionGuardDecision.UNKNOWN,
                fixture.bridge.evaluateAction(UUID.randomUUID(), ActionKind.GENERIC_QOL, fixture.worldId));
    }

    // ---- B-243c-1 Q4-3: WorldEdit/WorldGuard reflective integration ----

    @Test
    void healthyWorldEditAndWorldGuardIntegrateAndAnswerCells() throws Exception {
        var probe = new FakeWorldGuardProbe();
        Fixture fixture = newFixture(probe);
        fixture.addProvider(new FakeBlockSpi("FuguCombat"), "FuguCombat");
        fixture.addPlugin("WorldEdit");
        fixture.addPlugin("WorldGuard");

        // Healthy loaded WE/WG must not trip Layer 6: the ready Fugu provider resolves.
        assertEquals(
                "REGISTERED_READY",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
        assertFalse(fixture.bridge.isUnintegratedPresent());

        // Free cell: Fugu SPI proven-unowned + WG UNOWNED.
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());

        // WG-protected cell: OWNED("WorldGuard", regionId).
        probe.put(fixture.worldId, 0, 64, 0, WorldGuardProbe.CellResult.owned("spawn"));
        BlockOwnershipQueryResult owned = fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0);
        assertEquals(OwnershipKind.OWNED, owned.kind());
        assertEquals("WorldGuard", owned.ownerPlugin());
        assertEquals("spawn", owned.reason());

        // useRegions == false world (fugu_raid/fugu_hunt_arena shape): PROVEN_UNOWNED.
        UUID bossWorld = UUID.randomUUID();
        probe.useRegionsFalseWorlds.add(bossWorld);
        probe.put(bossWorld, 0, 64, 0, WorldGuardProbe.CellResult.owned("should-not-win"));
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                fixture.bridge.queryBlock(bossWorld, 0, 64, 0).kind());

        // WG probe UNKNOWN: fail-closed UNKNOWN.
        probe.put(fixture.worldId, 5, 64, 5, WorldGuardProbe.CellResult.unknown("boom"));
        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryBlock(fixture.worldId, 5, 64, 5).kind());

        // Entity path resolves the entity cell through the same WG query.
        probe.put(fixture.worldId, 0, 64, 0, WorldGuardProbe.CellResult.owned("town"));
        BlockOwnershipQueryResult entity =
                fixture.bridge.queryEntity(fixture.worldId, fixture.entityId);
        assertEquals(OwnershipKind.OWNED, entity.kind());
        assertEquals("WorldGuard", entity.ownerPlugin());
        assertTrue(probe.queryCalls > 0);
    }

    @Test
    void healthyWorldGuardFoundByNormalizedNameAlsoIntegrates() throws Exception {
        var probe = new FakeWorldGuardProbe();
        Fixture fixture = newFixture(probe);
        fixture.addProvider(new FakeBlockSpi("FuguCombat"), "FuguCombat");
        // Registered under the normalized names: the bridge must try both spellings.
        fixture.plugins.put("worldedit", stubPlugin("worldedit", true));
        fixture.plugins.put("worldguard", stubPlugin("worldguard", true));

        assertEquals(
                "REGISTERED_READY",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());
    }

    @Test
    void deployedOnlyWorldEditWorldGuardJarFailsClosed() throws Exception {
        Path dir = newPluginsDir();
        writePluginJar(dir, "WorldEdit.jar", "WorldEdit");
        writePluginJar(dir, "WorldGuard.jar", "WorldGuard");
        // Even a healthy probe cannot integrate a merely-deployed (not loaded) plugin.
        Fixture fixture = newFixture(dir, new FakeWorldGuardProbe());
        fixture.addProvider(new FakeBlockSpi("FuguCombat"), "FuguCombat");

        assertEquals(
                "UNKNOWN_UNINTEGRATED_PRESENT",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());
        assertEquals(
                ActionGuardDecision.UNKNOWN,
                fixture.bridge.evaluateAction(UUID.randomUUID(), ActionKind.GENERIC_QOL, fixture.worldId));
    }

    @Test
    void unhealthyOrDisabledWorldGuardStillFailsClosed() throws Exception {
        // Probe-unhealthy loaded WorldGuard (e.g. platform not initialised): UNKNOWN.
        var unhealthy = new FakeWorldGuardProbe();
        unhealthy.healthy = false;
        Fixture fixture = newFixture(unhealthy);
        fixture.addProvider(new FakeBlockSpi("FuguCombat"), "FuguCombat");
        fixture.addPlugin("WorldGuard");
        assertEquals(
                "UNKNOWN_UNINTEGRATED_PRESENT",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());

        // Disabled loaded WorldEdit: UNKNOWN.
        Fixture disabledWe = newFixture(new FakeWorldGuardProbe());
        disabledWe.addProvider(new FakeBlockSpi("FuguCombat"), "FuguCombat");
        disabledWe.addPlugin("WorldEdit", false);
        assertEquals(
                "UNKNOWN_UNINTEGRATED_PRESENT",
                matrixStatus(disabledWe.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));

        // Other unintegrated plugins still block unconditionally.
        Fixture fawe = newFixture(new FakeWorldGuardProbe());
        fawe.addProvider(new FakeBlockSpi("FuguCombat"), "FuguCombat");
        fawe.addPlugin("FastAsyncWorldEdit");
        fawe.addPlugin("WorldEdit");
        fawe.addPlugin("WorldGuard");
        assertEquals(
                "UNKNOWN_UNINTEGRATED_PRESENT",
                matrixStatus(fawe.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
    }

    @Test
    void enabledWorldEditAloneIntegratesWithoutWorldGuardQuery() throws Exception {
        var probe = new FakeWorldGuardProbe();
        Fixture fixture = newFixture(probe);
        fixture.addProvider(new FakeBlockSpi("FuguCombat"), "FuguCombat");
        fixture.addPlugin("WorldEdit");

        assertEquals(
                "REGISTERED_READY",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguCombat"));
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());
        assertEquals(0, probe.queryCalls, "no WorldGuard deployed/loaded: no cell query runs");
    }

    @Test
    void realWorldGuardJarSignaturesWhenPresent() throws Exception {
        Path wgJar = findArtifactJar("worldguard-bukkit-7.0.19.jar");
        Path weJar = findArtifactJar("worldedit-bukkit-7.4.6.jar");
        if (wgJar == null || weJar == null) {
            // Additive check only: the fake-probe tests above always run regardless.
            return;
        }
        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(
                new java.net.URL[] {wgJar.toUri().toURL(), weJar.toUri().toURL()},
                getClass().getClassLoader())) {
            Class<?> wg = Class.forName("com.sk89q.worldguard.WorldGuard", false, loader);
            assertNotNull(wg.getMethod("getInstance"));
            assertNotNull(wg.getMethod("getPlatform"));
            Class<?> platform =
                    Class.forName("com.sk89q.worldguard.internal.platform.WorldGuardPlatform", false, loader);
            assertNotNull(platform.getMethod("getGlobalStateManager"));
            assertNotNull(platform.getMethod("getRegionContainer"));
            Class<?> flags = Class.forName("com.sk89q.worldguard.protection.flags.Flags", false, loader);
            for (String field : List.of("PASSTHROUGH", "BUILD", "BLOCK_BREAK", "BLOCK_PLACE")) {
                assertNotNull(flags.getField(field), field);
            }
            Class<?> flag = Class.forName("com.sk89q.worldguard.protection.flags.Flag", false, loader);
            assertNotNull(flag);
            Class<?> state = Class.forName(
                    "com.sk89q.worldguard.protection.flags.StateFlag$State", false, loader);
            assertNotNull(state.getField("ALLOW"));
            assertNotNull(state.getField("DENY"));
            Class<?> world = Class.forName("com.sk89q.worldedit.world.World", false, loader);
            Class<?> cfgManager =
                    Class.forName("com.sk89q.worldguard.config.ConfigurationManager", false, loader);
            assertNotNull(cfgManager.getMethod("get", world));
            Class<?> worldCfg =
                    Class.forName("com.sk89q.worldguard.config.WorldConfiguration", false, loader);
            assertEquals(boolean.class, worldCfg.getField("useRegions").getType());
            Class<?> regionContainer =
                    Class.forName("com.sk89q.worldguard.protection.regions.RegionContainer", false, loader);
            assertNotNull(regionContainer.getMethod("get", world));
            Class<?> bv3 = Class.forName("com.sk89q.worldedit.math.BlockVector3", false, loader);
            assertNotNull(bv3.getMethod("at", int.class, int.class, int.class));
            Class<?> adapter =
                    Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter", false, loader);
            assertNotNull(adapter.getMethod("adapt", org.bukkit.World.class));
            Class<?> regionManager = Class.forName(
                    "com.sk89q.worldguard.protection.managers.RegionManager", false, loader);
            assertNotNull(regionManager.getMethod("getRegion", String.class));
            assertNotNull(regionManager.getMethod("getApplicableRegions", bv3));
        }
    }

    private static Path findArtifactJar(String fileName) {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int i = 0; i < 5 && dir != null; i++) {
            Path candidate =
                    dir.resolve("distribution").resolve("artifacts").resolve("b243c").resolve(fileName);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        return null;
    }

    // ---- layer 5: chunk pre-check ----

    @Test
    void unloadedNeighbourChunkFailsClosedWithoutAskingProviders() throws Exception {
        Fixture fixture = newFixture();
        FakeBlockSpi combat = new FakeBlockSpi("FuguCombat");
        fixture.addProvider(combat, "FuguCombat");
        fixture.unloadedChunks.add("1,0");

        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryBlock(fixture.worldId, 15, 64, 0).kind(),
                "support cell in unloaded chunk 1 must fail closed");
        assertEquals(0, combat.blockCalls, "providers are never asked for unloaded chunks");
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0).kind());
        assertEquals(1, combat.blockCalls);
    }

    // ---- aggregation ----

    @Test
    void aggregationReturnsFirstDecisiveOwnedAndEntityVerdicts() throws Exception {
        Fixture fixture = newFixture();
        fixture.addProvider(new FakeBlockSpi("FuguCombat"), "FuguCombat");
        FakeBlockSpi cooking = new FakeBlockSpi("FuguCooking");
        cooking.blockResult = BlockOwnershipQueryResult.owned("FuguCooking", "pot");
        cooking.entityResult = BlockOwnershipQueryResult.owned("FuguCooking", "pot-entity");
        fixture.addProvider(cooking, "FuguCooking");

        BlockOwnershipQueryResult block = fixture.bridge.queryBlock(fixture.worldId, 0, 64, 0);
        assertEquals(OwnershipKind.OWNED, block.kind());
        assertEquals("FuguCooking", block.ownerPlugin());

        BlockOwnershipQueryResult entity = fixture.bridge.queryEntity(fixture.worldId, fixture.entityId);
        assertEquals(OwnershipKind.OWNED, entity.kind());
        assertEquals("FuguCooking", entity.ownerPlugin());

        fixture.entityCell = null;
        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.bridge.queryEntity(fixture.worldId, fixture.entityId).kind(),
                "unresolved entity cell fails closed");
    }

    @Test
    void guardRespawnAndRetaliationAggregation() throws Exception {
        Fixture fixture = newFixture();
        FakeGuardSpi combat = new FakeGuardSpi("FuguCombat");
        FakeGuardSpi enchant = new FakeGuardSpi("FuguEnchantBridge");
        fixture.addProvider(combat, "FuguCombat");
        fixture.addProvider(enchant, "FuguEnchantBridge");
        UUID player = UUID.randomUUID();

        assertEquals(
                ActionGuardDecision.ALLOWED,
                fixture.bridge.evaluateAction(player, ActionKind.GENERIC_QOL, fixture.worldId));
        combat.action = ActionGuardDecision.DENIED;
        assertEquals(
                ActionGuardDecision.DENIED,
                fixture.bridge.evaluateAction(player, ActionKind.GENERIC_QOL, fixture.worldId));

        UUID deathWorld = UUID.randomUUID();
        UUID respawnWorld = UUID.randomUUID();
        RespawnContext context = new RespawnContext(deathWorld, 1, 2, 3, respawnWorld, true, false);
        assertEquals(
                RespawnRightDecision.NOT_OVERRIDDEN,
                fixture.bridge.evaluateRespawnRight(player, context));
        assertEquals(respawnWorld, combat.lastContext.respawnWorldId());
        assertEquals(deathWorld, combat.lastContext.deathWorldId());
        assertTrue(combat.lastContext.bedSpawn());
        enchant.respawn = RespawnRightDecision.WILL_OVERRIDE;
        assertEquals(
                RespawnRightDecision.WILL_OVERRIDE,
                fixture.bridge.evaluateRespawnRight(player, context));

        assertEquals(RetaliationExposure.NONE, fixture.bridge.inspectDamageRetaliation(player));
        enchant.retaliation = RetaliationExposure.ACTIVE;
        assertEquals(RetaliationExposure.ACTIVE, fixture.bridge.inspectDamageRetaliation(player));
    }

    @Test
    void durabilityQueriesAndMendingFragment() throws Exception {
        Fixture fixture = newFixture();
        FakeDurabilitySpi durability = new FakeDurabilitySpi();
        fixture.addProvider(durability, "FuguEnchantBridge");
        // The real FuguEnchantBridge also registers its guard contract (allowed here).
        fixture.addProvider(new FakeGuardSpi("FuguEnchantBridge"), "FuguEnchantBridge");
        UUID player = UUID.randomUUID();

        DurabilitySnapshot slot = fixture.bridge.inspectPlayerSlot(player, 0);
        assertTrue(slot.known() && slot.damageable());
        assertEquals(0.5, slot.remainingRatio(), 1e-9);

        MeleeDerivedReach reach = fixture.bridge.inspectMeleeDerivedReach(player);
        assertTrue(reach.known());
        assertEquals(3.5, reach.sweepingRadiusMeters(), 1e-9);
        assertEquals(4.5, reach.piercingMeters(), 1e-9);
        assertFalse(fixture.bridge.isPrimaryAttackExcluded(player));

        durability.thorns = RetaliationExposure.ACTIVE;
        assertEquals(RetaliationExposure.ACTIVE, fixture.bridge.hasThornsReflection(player));

        assertEquals(42L, fixture.bridge.mendingMetrics().txCount());
        String fragment = fixture.bridge.mendingMetricsFragment();
        assertTrue(fragment.contains("\"mending_tx_count\":42"), fragment);
        assertTrue(fragment.contains("\"mending_db_healthy\":true"), fragment);
        assertTrue(fragment.contains("\"mending_dat_save_write_p95_ms\":2.500"), fragment);

        durability.reach = MeleeDerivedReach.known(2, 3.5, 1, 4.5, true, 0);
        assertTrue(
                fixture.bridge.isPrimaryAttackExcluded(player),
                "channeling reach excludes the primary attack");
    }

    // ---- own loader protection SPI ----

    @Test
    void ownLoaderSpiProtectsLoaderCellsAndSupports() throws Exception {
        Fixture fixture = newFixture();
        fixture.loaderRows.add(loaderRow(fixture.worldId, 1, 64, 2, "ACTIVE"));
        fixture.loaderRows.add(loaderRow(fixture.worldId, 20, 64, 2, "OUT_OF_FUEL"));
        fixture.loaderRows.add(loaderRow(fixture.worldId, 40, 64, 2, "REVIEW_REQUIRED"));
        fixture.loaderRows.add(loaderRow(fixture.worldId, 5, 64, 5, "REMOVED"));

        assertEquals(
                OwnershipKind.UNKNOWN,
                fixture.ownSpi.queryBlock(fixture.worldId, 1, 64, 2).kind(),
                "not ready before priming");

        fixture.ownSpi.markReady();
        assertEquals(
                OwnershipKind.OWNED,
                fixture.ownSpi.queryBlock(fixture.worldId, 1, 64, 2).kind());
        assertEquals(
                OwnershipKind.OWNED,
                fixture.ownSpi.queryBlock(fixture.worldId, 1, 65, 2).kind(),
                "6-face support cell");
        assertEquals("FuguQoL", fixture.ownSpi.queryBlock(fixture.worldId, 1, 64, 2).ownerPlugin());
        assertEquals(
                OwnershipKind.OWNED,
                fixture.ownSpi.queryBlock(fixture.worldId, 20, 64, 2).kind(),
                "OUT_OF_FUEL rows are indexed by Stage B priming and must stay protected");
        assertEquals(
                OwnershipKind.OWNED,
                fixture.ownSpi.queryBlock(fixture.worldId, 40, 64, 2).kind(),
                "REVIEW_REQUIRED rows are indexed by Stage B priming and must stay protected");
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                fixture.ownSpi.queryBlock(fixture.worldId, 3, 64, 2).kind());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                fixture.ownSpi.queryBlock(fixture.worldId, 5, 64, 5).kind(),
                "REMOVED loaders protect nothing");
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                fixture.ownSpi.queryEntity(fixture.worldId, fixture.entityId).kind());
    }

    @Test
    void ownSpiRegistrationUnregistersPreviousInstanceFirst() throws Exception {
        Fixture fixture = newFixture();
        fixture.addPlugin("FuguQoL");

        assertTrue(fixture.bridge.registerOwnSpi());
        assertEquals(1, fixture.registrations.count(ProtectedBlockQuerySpi.class));
        long generationAfterFirst = fixture.ownSpi.registrationGeneration();

        assertTrue(fixture.bridge.registerOwnSpi());
        assertEquals(
                1,
                fixture.registrations.count(ProtectedBlockQuerySpi.class),
                "re-registration must unregister the old instance first");
        assertTrue(fixture.ownSpi.registrationGeneration() > generationAfterFirst);

        assertTrue(fixture.bridge.unregisterOwnSpi());
        assertEquals(0, fixture.registrations.count(ProtectedBlockQuerySpi.class));
        assertFalse(fixture.bridge.ownSpiRegistered());
        assertEquals(
                "REGISTERED_MISSING",
                matrixStatus(fixture.bridge.spiMatrixEntries(), "ProtectedBlockQuerySpi", "FuguQoL"));
    }

    // ---- input claim delegation ----

    @Test
    void inputClaimDelegationAndClearPlayer() throws Exception {
        Fixture fixture = newFixture();
        SpiPortHolder.Bundle bundle = fixture.bridge.portBundle();
        UUID player = UUID.randomUUID();
        long tick = 987_654_321L;

        bundle.concrete().inputClaim().claimEntityInteract(player, tick);
        assertTrue(
                InteractInputClaimService.shared().isEntityInteractClaimed(player, tick, HandKind.MAIN_HAND));

        bundle.clearPlayerClaims().accept(player);
        assertFalse(
                InteractInputClaimService.shared().isEntityInteractClaimed(player, tick, HandKind.MAIN_HAND));
    }

    // ---- dragon economy adapter ----

    static final class FakeControl implements ControlPlaneService {
        StatusResult result;

        @Override
        public AdoptResult adoptContract(AdoptRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public StatusResult status() {
            return result;
        }
    }

    static final class FakeCurrency implements CurrencyService {
        volatile PostingRequest captured;
        volatile PostingResult result;

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.error(FuguErrorCode.INTERNAL);
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            captured = request;
            return result;
        }

        @Override
        public CompletableFuture<PostingResult> postSourceRewardAsync(PostingRequest request) {
            captured = request;
            return CompletableFuture.completedFuture(result);
        }
    }

    @Test
    void dragonAdapterMapsRealCoreServicesAndFailsClosed() throws Exception {
        UUID player = UUID.randomUUID();
        FakeControl control = new FakeControl();
        control.result = new ControlPlaneService.StatusResult(
                FuguErrorCode.OK,
                CoreLocalState.ACTIVE,
                Optional.of(new ControlContext(new DeploymentId("dep-1"), 7L)));
        FakeCurrency currency = new FakeCurrency();
        currency.result = CurrencyService.PostingResult.committed(new OperationId("op-9"), false);

        CoreDragonPort adapter = new CoreDragonPort(() -> control, () -> currency);
        DragonCorePort.ControlStatus status = adapter.status();
        assertTrue(status.dispatchable(), status.toString());
        assertEquals("dep-1", status.context().orElseThrow().deploymentId());
        assertEquals(7L, status.context().orElseThrow().controlEpoch());

        DragonCorePort.PostingRequest request = new DragonCorePort.PostingRequest(
                "idem-1",
                player,
                "player:" + player + ":fugu_coin",
                300_000L,
                new DragonCorePort.CoreControlContext("dep-1", 7L),
                "fuguqol.dragon_dmg.rank_1",
                "attempt-1");
        DragonCorePort.PostingResponse response = adapter.postSourceRewardAsync(request).get();
        assertEquals("OK", response.errorCode());
        assertEquals(Optional.of("op-9"), response.operationId());
        assertEquals(Optional.of("COMMITTED"), response.status());

        CurrencyService.PostingRequest captured = currency.captured;
        assertNotNull(captured);
        assertEquals("idem-1", captured.idempotencyKey().value());
        assertEquals(player.toString(), captured.playerId().value());
        assertEquals("player:" + player + ":fugu_coin", captured.sinkAccountId().value());
        assertEquals("fugu_coin", captured.amount().currencyId().value());
        assertEquals(300_000L, captured.amount().amountMinor());
        assertEquals("dep-1", captured.controlContext().deploymentId().value());
        assertEquals(7L, captured.controlContext().controlEpoch());

        control.result = new ControlPlaneService.StatusResult(
                FuguErrorCode.MAINTENANCE_REQUIRED, CoreLocalState.MAINTENANCE, Optional.empty());
        assertFalse(adapter.status().dispatchable());

        CoreDragonPort absent = new CoreDragonPort(() -> null, () -> null);
        assertFalse(absent.status().dispatchable());
        assertEquals("CORE_UNAVAILABLE", absent.status().errorCode());
        assertThrows(
                ExecutionException.class,
                () -> absent.postSourceRewardAsync(request).get());
    }

    // ---- holder: Profile S isolation + dynamic swap ----

    @Test
    void holderIsFailClosedThenStandaloneVanillaThenInstalledDynamically() throws Exception {
        DragonCorePort activeDragon = new DragonCorePort() {
            @Override
            public ControlStatus status() {
                return ControlStatus.active(new CoreControlContext("dep-9", 3L));
            }

            @Override
            public CompletableFuture<PostingResponse> postSourceRewardAsync(PostingRequest request) {
                return CompletableFuture.completedFuture(PostingResponse.committed("op-holder"));
            }
        };
        Fixture fixture = new Fixture(newPluginsDir(), true, activeDragon);
        FakeBlockSpi combat = new FakeBlockSpi("FuguCombat");
        combat.blockResult = BlockOwnershipQueryResult.owned("FuguCombat", "dummy");
        fixture.addProvider(combat, "FuguCombat");
        fixture.addProvider(new FakeGuardSpi("FuguCombat"), "FuguCombat");

        SpiPortHolder holder = new SpiPortHolder(ConcreteMixerPorts.BagContentsPort.unavailable());
        var light = holder.lightPorts();
        UUID player = UUID.randomUUID();

        // Fail-closed default (no bundle, not proven standalone).
        assertEquals(dev.fugu.qol.feature.light.LightQolPorts.GuardVerdict.UNKNOWN, light.guard().inspect(player));
        assertEquals(
                dev.fugu.qol.feature.light.LightQolPorts.ProtectionVerdict.UNKNOWN,
                light.protection().queryBlock(fixture.worldId, 0, 64, 0));
        assertTrue(light.combatExclusion().isPrimaryAttackExcluded(player));
        assertFalse(holder.dragonCorePort().status().dispatchable());
        assertTrue(holder.spiMatrixEntries().isEmpty());
        assertEquals("", holder.mendingFragment());

        // Proven Profile S: vacuous-allowed + vanilla retreat, dragon stays fail-closed.
        holder.setStandaloneVanilla(true);
        assertEquals(dev.fugu.qol.feature.light.LightQolPorts.GuardVerdict.ALLOWED, light.guard().inspect(player));
        assertEquals(
                dev.fugu.qol.feature.light.LightQolPorts.ProtectionVerdict.PROVEN_UNOWNED,
                light.protection().queryBlock(fixture.worldId, 0, 64, 0));
        assertEquals(
                dev.fugu.qol.feature.light.LightQolPorts.GuardVerdict.ALLOWED,
                light.respawn().inspectRespawnAllowed(player));
        assertEquals(
                dev.fugu.qol.feature.light.LightQolPorts.TriState.NO,
                light.retaliation().inspectDamageRetaliation(player));
        assertFalse(light.combatExclusion().isPrimaryAttackExcluded(player));
        assertEquals(
                dev.fugu.qol.feature.light.LightQolPorts.DurabilityPort.InspectionState.UNKNOWN,
                light.durability().inspectPlayerSlot(player, 0).state(),
                "no live player in tests: vanilla inspection fails closed");
        assertFalse(holder.dragonCorePort().status().dispatchable(), "Q-16 stays UNPAID_CORE_INACTIVE in Profile S");

        // Stage B install swaps the same delegating ports to the real SPI answers.
        holder.install(fixture.bridge.portBundle(), fixture.bridge);
        assertEquals(
                dev.fugu.qol.feature.light.LightQolPorts.ProtectionVerdict.OWNED,
                light.protection().queryBlock(fixture.worldId, 0, 64, 0));
        assertTrue(holder.dragonCorePort().status().dispatchable());
        assertEquals(22, holder.spiMatrixEntries().size());

        holder.clearInstalled();
        assertEquals(
                dev.fugu.qol.feature.light.LightQolPorts.ProtectionVerdict.UNKNOWN,
                light.protection().queryBlock(fixture.worldId, 0, 64, 0));
        assertFalse(holder.dragonCorePort().status().dispatchable());
    }

    @Test
    void holderUnregistersPreviousOwnSpiOnReinstallAndClearAndKeepsPrimedState() {
        SpiPortHolder holder = new SpiPortHolder(ConcreteMixerPorts.BagContentsPort.unavailable());
        var emptyBundle =
                new SpiPortHolder.Bundle(null, null, null, null, null, null, null, null, null);
        java.util.concurrent.atomic.AtomicInteger firstUnregister = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger secondUnregister = new java.util.concurrent.atomic.AtomicInteger();

        holder.install(emptyBundle, new Object(), firstUnregister::incrementAndGet);
        assertEquals(0, firstUnregister.get());
        holder.install(emptyBundle, new Object(), secondUnregister::incrementAndGet);
        assertEquals(1, firstUnregister.get(), "reinstall must unregister the previous own SPI first");
        assertEquals(0, secondUnregister.get());

        holder.markOwnSpiPrimed();
        assertTrue(holder.isOwnSpiPrimed());
        holder.clearInstalled();
        assertEquals(1, secondUnregister.get(), "clearInstalled must unregister the installed own SPI first");
        assertFalse(holder.isInstalled());
        assertTrue(holder.isOwnSpiPrimed(), "primed state survives reinstalls within this JVM");
    }

    @Test
    void pluginAndHolderExposeNoSpiTypes() {
        assertNoApiTypes(FuguQolPlugin.class);
        assertNoApiTypes(SpiPortHolder.class);
        assertNoApiTypes(SpiPortHolder.Bundle.class);
        assertNoApiTypes(QolSpiInstaller.class);
    }

    private static void assertNoApiTypes(Class<?> type) {
        List<String> offenders = new ArrayList<>();
        for (Class<?> cursor = type; cursor != null && cursor != Object.class; cursor = cursor.getSuperclass()) {
            if (cursor.getName().startsWith("dev.fugu.api.") || cursor.getName().startsWith("dev.fugu.core.")) {
                offenders.add("type:" + cursor.getName());
            }
            for (Class<?> iface : cursor.getInterfaces()) {
                if (iface.getName().startsWith("dev.fugu.api.")) {
                    offenders.add("interface:" + iface.getName());
                }
            }
            for (Field field : cursor.getDeclaredFields()) {
                String name = field.getType().getName();
                if (name.startsWith("dev.fugu.api.") || name.startsWith("dev.fugu.core.")
                        || name.startsWith("dev.fugu.bags.")) {
                    offenders.add(cursor.getSimpleName() + "." + field.getName() + ":" + name);
                }
            }
            for (Method method : cursor.getDeclaredMethods()) {
                if (Modifier.isStatic(method.getModifiers()) && !cursor.equals(type)) {
                    continue;
                }
                List<String> names = new ArrayList<>();
                names.add(method.getReturnType().getName());
                for (Class<?> param : method.getParameterTypes()) {
                    names.add(param.getName());
                }
                for (String name : names) {
                    if (name.startsWith("dev.fugu.api.") || name.startsWith("dev.fugu.core.")
                            || name.startsWith("dev.fugu.bags.")) {
                        offenders.add(cursor.getSimpleName() + "." + method.getName() + ":" + name);
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(), type.getName() + " must not expose SPI types: " + offenders);
    }
}
