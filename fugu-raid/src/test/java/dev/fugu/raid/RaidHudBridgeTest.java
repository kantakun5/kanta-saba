package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.boss.BossBar;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for {@link RaidHudBridge} boss banner gating and {@link RaidRunService} BossBar suppression. */
final class RaidHudBridgeTest {
    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    @Test
    void bossActiveIsFalseOnLowerFloorsAndTrueOnlyOnTopFloor(@TempDir Path tempDir) throws Exception {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        World raidWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) -> "getName".equals(m.getName()) ? "fugu_raid" : null);
        UUID p1Id = UUID.fromString("00000000-0000-0000-0000-000000000201");
        RaidLayout layout = RaidLayoutGenerator.generate(3, 4, 2, 8, 25, 256, 12345L);
        RaidCell entrance = layout.entrance();
        RaidCell bossCell = layout.bossArenaCell();
        assertNotNull(bossCell);
        assertEquals(0, entrance.floor());
        assertEquals(1, bossCell.floor());

        Location floor1Loc =
                new Location(
                        raidWorld,
                        RaidCoordinates.cellCenterX(entrance, layout.cellStride(), layout.floorSeparationX()),
                        RaidCoordinates.playerFeetY(63),
                        RaidCoordinates.cellCenterZ(entrance, layout.cellStride()));
        Location floor2Loc =
                new Location(
                        raidWorld,
                        RaidCoordinates.cellCenterX(bossCell, layout.cellStride(), layout.floorSeparationX()),
                        RaidCoordinates.playerFeetY(63),
                        RaidCoordinates.cellCenterZ(bossCell, layout.cellStride()));
        AtomicReference<Location> currentLoc = new AtomicReference<>(floor1Loc);

        ItemStack[] storage = new ItemStack[36];
        PlayerInventory inv =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getStorageContents" -> storage;
                                    case "getItemInOffHand" -> null;
                                    default -> null;
                                });
        Player p1 =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> p1Id;
                                    case "getName" -> "floorTester";
                                    case "isOnline" -> true;
                                    case "getWorld" -> raidWorld;
                                    case "getLocation" -> currentLoc.get();
                                    case "getInventory" -> inv;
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
                        new YamlConfiguration(),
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

        // Configure worldService layout and builtFloorSeparationX so floorAtX detects floor 0 vs floor 1 cleanly
        setField(worldService, "layout", layout);
        setField(worldService, "builtFloorSeparationX", layout.floorSeparationX());

        // Activate bossService state as an active Iron Warden without needing full world.spawn
        setField(bossService, "bossActive", true);
        setField(bossService, "bossDefeated", false);
        setField(bossService, "activeArchetype", RaidBossArchetype.IRON_WARDEN);
        setField(bossService, "bossMaxHp", 2000.0);
        setField(bossService, "activeBossVirtualMaxHp", 2000.0);
        setField(bossService, "bossCurrentHp", 2000.0);
        setField(bossService, "bossPhase", 1);

        RaidHudBridge bridge = new RaidHudBridge(plugin, worldService, runService, null, bossService);
        try {
            // 1F (floorIndex = 0): boss not yet encountered -> bossActive must be false and boss fields zeroed
            currentLoc.set(floor1Loc);
            RaidHudWireCodec.Snapshot floor1Snap =
                    bridge.buildActiveSnapshot(p1, List.of(p1Id), layout, System.nanoTime());
            assertEquals(0, floor1Snap.floorIndex());
            assertEquals(2, floor1Snap.floorCount());
            assertFalse(floor1Snap.bossActive(), "1F must not show bossActive before reaching top floor");
            assertEquals("", floor1Snap.bossName());
            assertEquals(0.0, floor1Snap.bossHp(), 1e-6);
            assertEquals(0.0, floor1Snap.bossMaxHp(), 1e-6);
            assertEquals(0, floor1Snap.bossPhase());

            // 2F (floorIndex = 1 == floorCount - 1): bossActive must be true with full metadata
            currentLoc.set(floor2Loc);
            RaidHudWireCodec.Snapshot floor2Snap =
                    bridge.buildActiveSnapshot(p1, List.of(p1Id), layout, System.nanoTime());
            assertEquals(1, floor2Snap.floorIndex());
            assertTrue(floor2Snap.bossActive(), "top floor must report bossActive=true");
            assertEquals(RaidBossArchetype.IRON_WARDEN.displayName(), floor2Snap.bossName());
            assertEquals(2000.0, floor2Snap.bossHp(), 1e-6);
            assertEquals(2000.0, floor2Snap.bossMaxHp(), 1e-6);
            assertEquals(1, floor2Snap.bossPhase());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void companionSubscribersReceiveNoVanillaBossBarWhileVanillaPlayersKeepBossBar(@TempDir Path tempDir)
            throws Exception {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        UUID companionId = UUID.fromString("00000000-0000-0000-0000-000000000301");
        UUID vanillaId = UUID.fromString("00000000-0000-0000-0000-000000000302");

        List<Player> barPlayers = new ArrayList<>();
        AtomicInteger createCalls = new AtomicInteger();
        AtomicInteger removeAllCalls = new AtomicInteger();
        BossBar mockBar =
                BukkitServerTestSupport.proxy(
                        BossBar.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "addPlayer" -> {
                                        if (a.length > 0 && a[0] instanceof Player p && !barPlayers.contains(p)) {
                                            barPlayers.add(p);
                                        }
                                        yield null;
                                    }
                                    case "getPlayers" -> List.copyOf(barPlayers);
                                    case "removeAll" -> {
                                        removeAllCalls.incrementAndGet();
                                        barPlayers.clear();
                                        yield null;
                                    }
                                    default -> null;
                                });

        Server testServer =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("createBossBar".equals(m.getName())) {
                                createCalls.incrementAndGet();
                                return mockBar;
                            }
                            try {
                                return m.invoke(delegate, a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        Server prev = BukkitServerTestSupport.install(testServer);

        AtomicReference<Set<String>> companionChannels =
                new AtomicReference<>(Set.of(RaidHudWireCodec.CHANNEL));
        Player companionPlayer =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> companionId;
                                    case "getName" -> "companionUser";
                                    case "getListeningPluginChannels" -> companionChannels.get();
                                    default -> null;
                                });
        Player vanillaPlayer =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> vanillaId;
                                    case "getName" -> "vanillaUser";
                                    case "getListeningPluginChannels" -> Set.of();
                                    default -> null;
                                });

        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new YamlConfiguration(),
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

        try {
            Field sf = RaidRunService.class.getDeclaredField("session");
            sf.setAccessible(true);
            RaidRunSession session = (RaidRunSession) sf.get(runService);
            session.beginStarting("R-bossbar", 1L, 1L, RaidTier.TIER_1);
            session.activate(1_000_000_000L, 900);

            Field barsField = RaidRunService.class.getDeclaredField("bossBars");
            barsField.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<UUID, BossBar> bossBars = (Map<UUID, BossBar>) barsField.get(runService);

            // Companion subscriber: no BossBar created or retained
            runService.showOrUpdateBossBar(companionPlayer, 840L);
            assertFalse(bossBars.containsKey(companionId), "Companion subscriber must not get vanilla BossBar");
            assertEquals(0, createCalls.get());

            // Vanilla player: receives vanilla BossBar
            runService.showOrUpdateBossBar(vanillaPlayer, 840L);
            assertTrue(bossBars.containsKey(vanillaId), "Vanilla player must keep vanilla BossBar");
            assertEquals(1, createCalls.get());
            assertTrue(barPlayers.contains(vanillaPlayer));

            // If companion started without channel and later subscribed, existing bar must be removed
            companionChannels.set(Set.of());
            runService.showOrUpdateBossBar(companionPlayer, 830L);
            assertTrue(bossBars.containsKey(companionId));
            companionChannels.set(Set.of(RaidHudWireCodec.CHANNEL));
            runService.showOrUpdateBossBar(companionPlayer, 825L);
            assertFalse(bossBars.containsKey(companionId), "Subscribing must remove existing BossBar");
            assertEquals(1, removeAllCalls.get());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
