package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.raid.RaidRunService.RespawnOverrideDecision;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-243a Wave 1a local layer: recovery-store generation and Q-17 raid respawn pre-check. */
final class RaidB243aLocalLayerTest {
    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    private static final class TestFileConfiguration extends FileConfiguration {
        @Override
        public String saveToString() {
            return "";
        }

        @Override
        public void loadFromString(String contents) {
            throw new UnsupportedOperationException("read-only test configuration");
        }
    }

    @Test
    void recoveryStoreGenerationAndLoadedSuccessfullyTrackLoadOutcome(@TempDir Path tempDir)
            throws Exception {
        Path file = tempDir.resolve("pending-recoveries.yml");
        RaidRecoveryStore store =
                new RaidRecoveryStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());

        assertEquals(0L, store.loadGeneration());
        assertFalse(store.loadedSuccessfully());

        assertTrue(store.load().isEmpty(), "missing file loads as a successful empty store");
        assertEquals(1L, store.loadGeneration());
        assertTrue(store.loadedSuccessfully());

        assertTrue(store.load().isEmpty());
        assertEquals(2L, store.loadGeneration(), "each successful load increments the generation");

        Files.writeString(file, "players: [broken", StandardCharsets.UTF_8);
        assertTrue(store.load().isEmpty());
        assertFalse(store.loadedSuccessfully(), "corrupt load must not report success");
        assertEquals(0L, store.loadGeneration(), "a failed load must reset the generation to 0");
    }

    @Test
    void recoveryStoreEmptyOrBlankFileIsCorruptWithGenerationZero(@TempDir Path tempDir)
            throws Exception {
        Path emptyFile = tempDir.resolve("empty.yml");
        RaidRecoveryStore emptyStore =
                new RaidRecoveryStore(emptyFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        assertTrue(emptyStore.load().isEmpty(), "missing file loads as a successful empty store");
        assertEquals(1L, emptyStore.loadGeneration());
        assertTrue(emptyStore.loadedSuccessfully());
        assertFalse(emptyStore.isDegraded(), "missing-file load explicitly clears degraded state");

        Files.write(emptyFile, new byte[0]);
        assertTrue(emptyStore.load().isEmpty());
        assertFalse(emptyStore.loadedSuccessfully(), "a 0-byte truncated file is corrupt, not success");
        assertEquals(0L, emptyStore.loadGeneration());
        assertNotNullQuarantined(emptyStore);

        Path blankFile = tempDir.resolve("blank.yml");
        RaidRecoveryStore blankStore =
                new RaidRecoveryStore(blankFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        blankStore.load();
        Files.writeString(blankFile, "  \n\t \n", StandardCharsets.UTF_8);
        assertTrue(blankStore.load().isEmpty());
        // Merged semantics: whitespace-only content is a normal empty store (main B-230
        // EMPTY_NORMAL); only a zero-length file (above) stays corrupt-quarantined.
        assertTrue(blankStore.loadedSuccessfully(), "a whitespace-only file loads as normal empty");
        assertEquals(2L, blankStore.loadGeneration());
        assertFalse(blankStore.isDegraded());
    }

    private static void assertNotNullQuarantined(RaidRecoveryStore store) {
        assertTrue(store.lastQuarantinedPath() != null, "corrupt file must be quarantined");
    }

    @Test
    void runServicePureReadsReflectPendingAndStoreState(@TempDir Path tempDir) throws Exception {
        UUID pendingId = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, pendingId)) {
            assertTrue(fixture.runService.hasPendingRecovery(pendingId));
            assertFalse(fixture.runService.hasPendingRecovery(UUID.randomUUID()));
            assertFalse(fixture.runService.hasPendingRecovery(null));
            assertTrue(fixture.runService.isRecoveryStoreLoaded());
            assertEquals(1L, fixture.runService.recoveryLoadGeneration());
            assertEquals(
                    fixture.recoveryStore.loadGeneration(),
                    fixture.runService.recoveryLoadGeneration());
        }
    }

    @Test
    void willOverrideRespawnUnknownWhenPlayerOrUuidNull(@TempDir Path tempDir) throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, null)) {
            World overworld = world("world");
            assertEquals(
                    RespawnOverrideDecision.UNKNOWN,
                    fixture.runService.willOverrideRespawn(uuid, null, overworld, overworld));
            assertEquals(
                    RespawnOverrideDecision.UNKNOWN,
                    fixture.runService.willOverrideRespawn(
                            null, fakePlayer(uuid, emptyStorage(), null), overworld, overworld));
        }
    }

    @Test
    void willOverrideRespawnUnknownWhenUuidMismatchesPlayer(@TempDir Path tempDir) throws Exception {
        UUID uuid = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, null)) {
            World overworld = world("world");
            Player mismatched = fakePlayer(other, emptyStorage(), null);
            assertEquals(
                    RespawnOverrideDecision.UNKNOWN,
                    fixture.runService.willOverrideRespawn(uuid, mismatched, overworld, overworld),
                    "uuid not equal to player.getUniqueId() must be UNKNOWN");
        }
    }

    @Test
    void willOverrideRespawnUnknownWhenCapturedExceptionThrown(@TempDir Path tempDir) throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, null)) {
            World overworld = world("world");
            Player throwing =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (method, args) -> {
                                if ("getUniqueId".equals(method.getName())) {
                                    throw new IllegalStateException("unique id unavailable");
                                }
                                return null;
                            });
            assertEquals(
                    RespawnOverrideDecision.UNKNOWN,
                    fixture.runService.willOverrideRespawn(uuid, throwing, overworld, overworld),
                    "a captured RuntimeException must be UNKNOWN");
        }
    }

    @Test
    void willOverrideRespawnUnknownWhenRecoveryStoreCorrupt(@TempDir Path tempDir) throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, null)) {
            World overworld = world("world");
            assertTrue(fixture.runService.isRecoveryStoreLoaded());
            Path file = tempDir.resolve("pending-recoveries.yml");
            Files.write(file, new byte[0]);
            assertTrue(fixture.recoveryStore.load().isEmpty());
            assertFalse(fixture.recoveryStore.loadedSuccessfully());
            assertEquals(0L, fixture.recoveryStore.loadGeneration());
            Player player = fakePlayer(uuid, emptyStorage(), null);
            assertEquals(
                    RespawnOverrideDecision.UNKNOWN,
                    fixture.runService.willOverrideRespawn(uuid, player, overworld, overworld),
                    "condition (1): corrupt store (not loaded) must be UNKNOWN");
        }
    }

    @Test
    void willOverrideRespawnDeniedForPendingRecovery(@TempDir Path tempDir) throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, uuid)) {
            World overworld = world("world");
            Player player = fakePlayer(uuid, emptyStorage(), null);
            assertEquals(
                    RespawnOverrideDecision.DENIED,
                    fixture.runService.willOverrideRespawn(uuid, player, overworld, overworld));
            assertTrue(
                    fixture.runService.hasPendingRecovery(uuid),
                    "pure read must not consume the pending recovery");
        }
    }

    @Test
    void willOverrideRespawnDeniedForSavedReturnLocationWithoutConsumingIt(@TempDir Path tempDir)
            throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, null)) {
            World overworld = world("world");
            lifecycleOf(fixture.worldService)
                    .saveReturnIfAbsent(uuid, new Location(overworld, 1.0, 64.0, 1.0));
            assertTrue(fixture.worldService.hasReturnLocation(uuid));
            assertFalse(fixture.worldService.hasReturnLocation(UUID.randomUUID()));
            assertFalse(fixture.worldService.hasReturnLocation(null));

            Player player = fakePlayer(uuid, emptyStorage(), null);
            assertEquals(
                    RespawnOverrideDecision.DENIED,
                    fixture.runService.willOverrideRespawn(uuid, player, overworld, overworld));
            assertTrue(
                    fixture.worldService.hasReturnLocation(uuid),
                    "pure read must not consume the saved return location");
            assertEquals(
                    RespawnOverrideDecision.DENIED,
                    fixture.runService.willOverrideRespawn(uuid, player, overworld, overworld));
        }
    }

    @Test
    void willOverrideRespawnDeniedForParticipantAndRaidWorlds(@TempDir Path tempDir) throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, null)) {
            World overworld = world("world");
            World raidWorld = world("fugu_raid");
            Player player = fakePlayer(uuid, emptyStorage(), null);

            RaidRunSession session = fixture.runService.sessionForTest();
            assertTrue(session.beginStarting("run-b243a", 1L, 1L));
            assertTrue(session.activate(1200));
            assertTrue(session.addParticipant(uuid));
            assertEquals(
                    RespawnOverrideDecision.DENIED,
                    fixture.runService.willOverrideRespawn(uuid, player, overworld, overworld),
                    "active participant (condition 5)");
        }

        UUID other = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, null)) {
            World overworld = world("world");
            World raidWorld = world("fugu_raid");
            Player player = fakePlayer(other, emptyStorage(), null);
            assertEquals(
                    RespawnOverrideDecision.DENIED,
                    fixture.runService.willOverrideRespawn(other, player, raidWorld, overworld),
                    "raid respawn world (condition 5)");
            assertEquals(
                    RespawnOverrideDecision.DENIED,
                    fixture.runService.willOverrideRespawn(other, player, overworld, raidWorld),
                    "raid death world (condition 5)");
        }
    }

    @Test
    void willOverrideRespawnDeniedWhilePlacingIntoRaidWorld(@TempDir Path tempDir) throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, null)) {
            setPlacing(fixture.worldService);
            World overworld = world("world");
            World raidWorld = world("fugu_raid");
            Player player = fakePlayer(uuid, emptyStorage(), null);
            assertEquals(
                    RespawnOverrideDecision.DENIED,
                    fixture.runService.willOverrideRespawn(uuid, player, raidWorld, overworld),
                    "placing into the raid world (condition 2)");
        }
    }

    @Test
    void willOverrideRespawnDeniedWhenRecoveryStripWouldOverflow(@TempDir Path tempDir) throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, null)) {
            World overworld = world("world");
            ItemStack[] storage = new ItemStack[36];
            Arrays.fill(storage, new ItemStack(Material.DIAMOND, 64));
            ItemStack cursor = new ItemStack(Material.DIAMOND, 1);
            Player player = fakePlayer(uuid, storage, cursor);

            assertEquals(
                    RespawnOverrideDecision.DENIED,
                    fixture.runService.willOverrideRespawn(uuid, player, overworld, overworld),
                    "cursor self-item would overflow storage (condition 6)");
            assertEquals(1, cursor.getAmount(), "pure read must not mutate the cursor stack");
            assertEquals(64, storage[0].getAmount(), "pure read must not mutate storage stacks");
            assertFalse(fixture.runService.hasPendingRecovery(uuid));
        }
    }

    @Test
    void willOverrideRespawnAllowedForEmptyOverworldPlayerAndIsSideEffectFree(@TempDir Path tempDir)
            throws Exception {
        UUID uuid = UUID.randomUUID();
        try (Fixture fixture = new Fixture(tempDir, null)) {
            World overworld = world("world");
            Player player = fakePlayer(uuid, emptyStorage(), null);

            assertEquals(
                    RespawnOverrideDecision.ALLOWED,
                    fixture.runService.willOverrideRespawn(uuid, player, overworld, overworld));
            assertEquals(
                    RespawnOverrideDecision.ALLOWED,
                    fixture.runService.willOverrideRespawn(uuid, player, overworld, overworld),
                    "repeated pure reads stay allowed");
            assertFalse(fixture.runService.hasPendingRecovery(uuid));
            assertFalse(fixture.worldService.hasReturnLocation(uuid));
            assertFalse(fixture.runService.sessionForTest().isParticipant(uuid));
        }
    }

    private static ItemStack[] emptyStorage() {
        return new ItemStack[36];
    }

    private static World world(String name) {
        return BukkitServerTestSupport.proxy(
                World.class, (method, args) -> "getName".equals(method.getName()) ? name : null);
    }

    private static Player fakePlayer(UUID uuid, ItemStack[] storage, ItemStack cursor) {
        Inventory topInventory =
                BukkitServerTestSupport.proxy(
                        Inventory.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getType" -> InventoryType.CRAFTING;
                                    case "getSize" -> 5;
                                    default -> null;
                                });
        InventoryView openView =
                BukkitServerTestSupport.proxy(
                        InventoryView.class,
                        (method, args) -> "getTopInventory".equals(method.getName()) ? topInventory : null);
        PlayerInventory inventory =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getStorageContents" -> storage;
                                    case "getItem" ->
                                            args.length > 0 && args[0] instanceof Number slot
                                                    && slot.intValue() >= 0
                                                    && slot.intValue() < storage.length
                                                    ? storage[slot.intValue()]
                                                    : null;
                                    default -> null;
                                });
        return BukkitServerTestSupport.proxy(
                Player.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getUniqueId" -> uuid;
                            case "getName" -> "fugubot1";
                            case "getInventory" -> inventory;
                            case "getItemOnCursor" -> cursor;
                            case "getOpenInventory" -> openView;
                            default -> null;
                        });
    }

    @SuppressWarnings("unchecked")
    private static RaidBuildLifecycle<Location> lifecycleOf(RaidWorldService worldService) {
        try {
            Field field = RaidWorldService.class.getDeclaredField("lifecycle");
            field.setAccessible(true);
            return (RaidBuildLifecycle<Location>) field.get(worldService);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Unable to access RaidWorldService.lifecycle", ex);
        }
    }

    private static void setPlacing(RaidWorldService worldService) {
        try {
            Field field = RaidWorldService.class.getDeclaredField("state");
            field.setAccessible(true);
            field.set(worldService, RaidBuildState.PLACING);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Unable to set RaidWorldService.state", ex);
        }
    }

    private static RaidRecoveryStore.StoredRecoveryEntry entry(UUID uuid) {
        return new RaidRecoveryStore.StoredRecoveryEntry(
                uuid,
                "world",
                0.0,
                64.0,
                0.0,
                0.0f,
                0.0f,
                "recovery",
                List.of(
                        new RaidRecoveryStore.StoredPendingItem(
                                "raid:b243a:" + uuid, "QUJD", 1, false, true, 0)));
    }

    private static final class Fixture implements AutoCloseable {
        private final Server previous;
        private final RaidWorldService worldService;
        private final RaidRunService runService;
        private final RaidRecoveryStore recoveryStore;

        Fixture(Path tempDir, UUID pendingFor) {
            RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
            previous =
                    BukkitServerTestSupport.install(
                            RaidLootTagVanillaTest.PaperRuntime.defaultServer());
            JavaPlugin plugin =
                    TestPluginSupport.plugin(
                            new TestFileConfiguration(),
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            RaidConfig config = new RaidConfig(plugin);
            RaidLiftService elevator = new RaidLiftService("fugu_raid", 1000L);
            worldService = new RaidWorldService(plugin, config, elevator);
            RaidMailboxFallback mailbox =
                    new RaidMailboxFallback(
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                            (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
            recoveryStore =
                    new RaidRecoveryStore(
                            tempDir.resolve("pending-recoveries.yml"),
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            if (pendingFor != null) {
                if (!recoveryStore.save(Map.of(pendingFor, entry(pendingFor)))) {
                    throw new IllegalStateException("Unable to seed pending recovery");
                }
            }
            runService = new RaidRunService(plugin, config, worldService, mailbox, recoveryStore);
        }

        @Override
        public void close() {
            worldService.shutdown();
            BukkitServerTestSupport.restore(previous);
        }
    }
}
