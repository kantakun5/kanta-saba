package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Wire-compatibility and bridge tests for {@link RaidHudWireCodec} and {@link RaidHudBridge}. */
final class RaidHudWireCodecTest {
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
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void inactivePayloadIsSixBytesAndRoundTrips() {
        byte[] encoded = RaidHudWireCodec.encodeInactive();
        assertEquals(6, encoded.length);
        assertArrayEquals(new byte[] {'F', 'R', 'H', '1', 1, 0}, encoded);

        RaidHudWireCodec.Snapshot decoded = RaidHudWireCodec.decode(encoded);
        assertFalse(decoded.active());
        assertArrayEquals(encoded, RaidHudWireCodec.encode(RaidHudWireCodec.Snapshot.inactive()));
    }

    @Test
    void fullActiveSnapshotWithJapaneseUtf4PartyAnd64CellsRoundTripsWithin32KbLimit() {
        List<RaidHudWireCodec.PartyMember> party =
                List.of(
                        new RaidHudWireCodec.PartyMember("勇者ふぐ", 0, 12.5, false, 0),
                        new RaidHudWireCodec.PartyMember("FuguMate2", 1, 45.25, true, 9200),
                        new RaidHudWireCodec.PartyMember("FuguMate3", 2, 120.0, false, 0),
                        new RaidHudWireCodec.PartyMember("FuguMate4", 2, 0.0, false, 0));
        List<RaidHudWireCodec.MapCell> cells = new ArrayList<>(64);
        for (int x = 0; x < 8; x++) {
            for (int z = 0; z < 8; z++) {
                int cellType = (x + z) % (RaidHudWireCodec.CELL_ALTAR + 1);
                int linkMask = (x + z) & RaidHudWireCodec.LINK_ALL_MASK;
                boolean visited = (x + z) % 2 == 0;
                cells.add(new RaidHudWireCodec.MapCell(x, z, cellType, linkMask, visited));
            }
        }
        RaidHudWireCodec.Snapshot original =
                new RaidHudWireCodec.Snapshot(
                        true,
                        3,
                        "Tier 3 深層",
                        842,
                        1500,
                        2,
                        3,
                        "3F 深層金庫",
                        "ボスアリーナ",
                        64500L,
                        32,
                        2,
                        78,
                        "深層変異: 過熱領域",
                        RaidHudWireCodec.EXTRACT_SECONDARY,
                        3400,
                        5000,
                        true,
                        true,
                        "炉心王「フォージ・タイタン」",
                        4125.5,
                        8000.0,
                        2,
                        false,
                        0,
                        party,
                        8,
                        8,
                        3,
                        5,
                        cells);

        byte[] wire = RaidHudWireCodec.encode(original);
        assertTrue(wire.length <= RaidHudWireCodec.MAX_S2C_BYTES);
        assertArrayEquals(wire, RaidHudWireCodec.encode(original));

        RaidHudWireCodec.Snapshot decoded = RaidHudWireCodec.decode(wire);
        assertEquals(original, decoded);
    }

    @Test
    void validationRejectsOversizedStringsTrailingBytesWrongMagicAndBadCellCount() {
        RaidHudWireCodec.Snapshot tooLongName =
                new RaidHudWireCodec.Snapshot(
                        true,
                        1,
                        "A".repeat(RaidHudWireCodec.MAX_STRING_CHARS + 1),
                        10,
                        100,
                        0,
                        2,
                        "1F",
                        "入口",
                        0L,
                        0,
                        0,
                        0,
                        "",
                        0,
                        0,
                        0,
                        false,
                        false,
                        "",
                        0.0,
                        0.0,
                        0,
                        false,
                        0,
                        List.of(),
                        0,
                        0,
                        -1,
                        -1,
                        List.of());
        assertThrows(IllegalArgumentException.class, () -> RaidHudWireCodec.encode(tooLongName));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidHudWireCodec.decode(new byte[] {'B', 'A', 'D', '1', 1, 0}));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidHudWireCodec.decode(new byte[] {'F', 'R', 'H', '1', 2, 0}));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidHudWireCodec.decode(new byte[] {'F', 'R', 'H', '1', 1, 0, 99}));
        assertEquals(128, RaidHudWireCodec.truncateString("B".repeat(200)).length());
        assertEquals(
                RaidHudWireCodec.LINK_NORTH | RaidHudWireCodec.LINK_WEST,
                RaidHudWireCodec.linkMaskForDirections(
                        EnumSet.of(RaidDirection.NORTH, RaidDirection.WEST)));
    }

    @Test
    void hudBridgeTracksVisitedCellsEstimatesLootAndEncodesInactiveOnLeave(@TempDir Path tempDir) {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        World raidWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) -> "getName".equals(m.getName()) ? "fugu_raid" : null);
        UUID p1Id = UUID.fromString("00000000-0000-0000-0000-000000000101");
        RaidLayout layout =
                RaidLayoutGenerator.generate(3, 4, 2, 8, 25, 256, 77L);
        RaidCell entrance = layout.entrance();
        Location p1Loc =
                new Location(
                        raidWorld,
                        RaidCoordinates.cellCenterX(entrance, layout.cellStride(), layout.floorSeparationX()),
                        RaidCoordinates.playerFeetY(63),
                        RaidCoordinates.cellCenterZ(entrance, layout.cellStride()));
        ItemStack diamondLoot = new ItemStack(Material.DIAMOND, 2);
        RaidLootTag.markActiveRun(diamondLoot, "R-hud");
        ItemStack[] storage = new ItemStack[36];
        storage[0] = diamondLoot;
        ItemStack emeraldOffHand = new ItemStack(Material.EMERALD, 1);
        RaidLootTag.markActiveRun(emeraldOffHand, "R-hud");

        PlayerInventory inv =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getStorageContents" -> storage;
                                    case "getItemInOffHand" -> emeraldOffHand;
                                    default -> null;
                                });
        AtomicReference<byte[]> lastSent = new AtomicReference<>();
        Player p1 =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> p1Id;
                                    case "getName" -> "hudPlayer";
                                    case "isOnline" -> true;
                                    case "getWorld" -> raidWorld;
                                    case "getLocation" -> p1Loc;
                                    case "getInventory" -> inv;
                                    case "sendPluginMessage" -> {
                                        if (a.length >= 3 && a[2] instanceof byte[] bytes) {
                                            lastSent.set(bytes);
                                        }
                                        yield null;
                                    }
                                    default -> null;
                                });

        Server testServer =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getPlayer".equals(m.getName()) && a.length > 0 && p1Id.equals(a[0])) {
                                return p1;
                            }
                            try {
                                return m.invoke(delegate, a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        Server prev = BukkitServerTestSupport.install(testServer);
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidRunService runService =
                new RaidRunService(
                        plugin,
                        config,
                        worldService,
                        new RaidMailboxFallback(
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        new RaidRecoveryStore(
                                tempDir.resolve("pending-recoveries.yml"),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        RaidBossService bossService = new RaidBossService(plugin, config);
        RaidHudBridge bridge = new RaidHudBridge(plugin, worldService, runService, null, bossService);

        try {
            RaidHudWireCodec.Snapshot snapshot =
                    bridge.buildActiveSnapshot(p1, List.of(p1Id), layout, System.nanoTime());
            assertTrue(snapshot.active());
            assertEquals(830L, snapshot.estimatedLootCoins(), "2 diamonds (750) + 1 offhand emerald (80)");
            assertEquals(3, snapshot.lootItemCount());
            assertTrue(bridge.visitedCells(p1Id).contains(entrance));

            byte[] wire = RaidHudWireCodec.encode(snapshot);
            RaidHudWireCodec.Snapshot decoded = RaidHudWireCodec.decode(wire);
            assertEquals(snapshot, decoded);

            RaidHudWireCodec.MapCell encodedEntrance =
                    decoded.mapCells().stream()
                            .filter(c -> c.x() == entrance.x() && c.z() == entrance.z())
                            .findFirst()
                            .orElse(null);
            assertNotNull(encodedEntrance);
            assertTrue(encodedEntrance.visited());
            assertEquals(RaidHudWireCodec.CELL_ENTRANCE, encodedEntrance.cellType());

            bridge.sendInactive(p1);
            assertArrayEquals(RaidHudWireCodec.encodeInactive(), lastSent.get());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }
}
