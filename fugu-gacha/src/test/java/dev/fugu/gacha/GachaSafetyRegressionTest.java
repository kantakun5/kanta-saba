package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for Cycle 2D & P-024 (real slot listener protection and vacate behavior). */
final class GachaSafetyRegressionTest {
    private static final UUID TREASURY = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void bug076TicketShopStoreAtomicSavePersistsAndReloads(@TempDir Path dir) {
        Logger logger = Logger.getLogger("test");
        GachaTicketShopStore store = new GachaTicketShopStore(dir.toFile(), logger);
        UUID player = UUID.randomUUID();
        assertTrue(store.recordPurchaseAtomic(player, "2026-12-01", 3));
        assertEquals(3, store.boughtToday(player, "2026-12-01"));

        GachaTicketShopStore reloaded = new GachaTicketShopStore(dir.toFile(), logger);
        assertEquals(3, reloaded.boughtToday(player, "2026-12-01"));
    }

    @Test
    void bug075WagerBookAtomicSavePersists(@TempDir Path dir) {
        Logger logger = Logger.getLogger("test");
        CasinoWagerBook book = new CasinoWagerBook(new File(dir.toFile(), "wagers.yml"), logger);
        assertTrue(book.tryReserve("p1", "2026-12-01", 500L, 1000L).isPresent());
        assertTrue(book.saveAtomic());
    }

    @Test
    void bug116BoatsAndMinecartsAreNotSlotSeats() {
        Boat boat =
                (Boat)
                        Proxy.newProxyInstance(
                                GachaSafetyRegressionTest.class.getClassLoader(),
                                new Class<?>[] {Boat.class},
                                (p, m, a) -> null);
        Minecart cart =
                (Minecart)
                        Proxy.newProxyInstance(
                                GachaSafetyRegressionTest.class.getClassLoader(),
                                new Class<?>[] {Minecart.class},
                                (p, m, a) -> null);
        assertTrue(SlotSitBridge.isNonSeatVehicle(boat));
        assertTrue(SlotSitBridge.isNonSeatVehicle(cart));
        assertFalse(SlotSitBridge.isNonSeatVehicle(null));
    }

    @Test
    void bug117And118SlotListenerProtectsPistonsBurnAndVacatesOnDeathDismountTeleport()
            throws Exception {
        Method pe = SlotMachineListener.class.getMethod("onPistonExtend", BlockPistonExtendEvent.class);
        Method pr = SlotMachineListener.class.getMethod("onPistonRetract", BlockPistonRetractEvent.class);
        Method bb = SlotMachineListener.class.getMethod("onBlockBurn", BlockBurnEvent.class);
        Method death = SlotMachineListener.class.getMethod("onDeath", PlayerDeathEvent.class);
        Method dismount = SlotMachineListener.class.getMethod("onDismount", EntityDismountEvent.class);
        Method tp = SlotMachineListener.class.getMethod("onTeleport", PlayerTeleportEvent.class);
        assertTrue(pe.getAnnotation(EventHandler.class).ignoreCancelled());
        assertTrue(pr.getAnnotation(EventHandler.class).ignoreCancelled());
        assertTrue(bb.getAnnotation(EventHandler.class).ignoreCancelled());
        assertTrue(death.getAnnotation(EventHandler.class).ignoreCancelled());
        assertTrue(dismount.getAnnotation(EventHandler.class).ignoreCancelled());
        assertTrue(tp.getAnnotation(EventHandler.class).ignoreCancelled());
    }

    @Test
    void p024SlotListenerCancelsProtectedPistonAndBurnAndVacatesOnRealDeathDismountTeleport(
            @TempDir Path dir) {
        Logger logger = Logger.getLogger("p024-slot-listener");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = new YamlConfiguration();
            cfg.set("currency-id", "fugu_coin");
            cfg.set("treasury-player-uuid", TREASURY.toString());
            cfg.set("currency-scale", 2);
            cfg.set("slot-enabled", true);

            UUID worldId = UUID.randomUUID();
            World world = GachaTestSupport.stubBlockWorld(worldId, "world");
            World otherWorld = GachaTestSupport.stubBlockWorld(UUID.randomUUID(), "nether");
            server.registerWorld(world);
            server.registerWorld(otherWorld);
            Plugin plugin = GachaTestSupport.stubPlugin(dir.toFile(), cfg, server.server());

            CasinoWagerBook book = new CasinoWagerBook(new File(dir.toFile(), "casino-wagers.yml"), logger);
            CasinoWagerGate gate =
                    new CasinoWagerGate(
                            book,
                            new CasinoWagerGate.JobsGrossSource() {
                                @Override
                                public String dayKey(Instant instant) {
                                    return CasinoDay.dayKey(instant);
                                }

                                @Override
                                public long grossMinor(String playerId, String dayKey) {
                                    return 0L;
                                }
                            },
                            new CasinoWagerGate.LimitSettings() {
                                @Override
                                public long minCoins() {
                                    return 1000L;
                                }

                                @Override
                                public int scale() {
                                    return 2;
                                }

                                @Override
                                public double jobsRatio() {
                                    return 1.0;
                                }
                            },
                            Instant::now);

            SlotService slotService = new SlotService(plugin, null, null, gate);
            SlotMachineStore store = new SlotMachineStore(dir.toFile(), logger);
            SlotMachineManager manager = new SlotMachineManager(plugin, slotService, store);
            SlotMachineListener listener = new SlotMachineListener(manager);

            SlotMachineStore.Record record =
                    new SlotMachineStore.Record(
                            UUID.randomUUID(),
                            worldId,
                            "world",
                            20,
                            64,
                            20,
                            "NORTH",
                            List.of(
                                    new SlotMachineStore.PlacedBlock(20, 64, 20, "DARK_OAK_STAIRS"),
                                    new SlotMachineStore.PlacedBlock(20, 64, 19, "JUKEBOX")));
            SlotMachineManager.Live live =
                    manager.registerLiveForTest(
                            record,
                            new SlotMachineVisuals(
                                    plugin, record.id(), new Location(world, 20, 64, 19), BlockFace.NORTH));

            Block seatBlock = live.seatBlock();
            Block machineBlock = GachaTestSupport.stubBlock(world, 20, 64, 19);
            Block pistonBlock = GachaTestSupport.stubBlock(world, 18, 64, 20);
            Block fireBlock = GachaTestSupport.stubBlock(world, 20, 65, 20);
            Block unprotectedBlock = GachaTestSupport.stubBlock(world, 99, 64, 99);

            // Real piston extend / retract / burn handler checks
            BlockPistonExtendEvent extendProtected =
                    new BlockPistonExtendEvent(pistonBlock, List.of(seatBlock), BlockFace.EAST);
            listener.onPistonExtend(extendProtected);
            assertTrue(extendProtected.isCancelled());

            BlockPistonExtendEvent extendOutside =
                    new BlockPistonExtendEvent(pistonBlock, List.of(unprotectedBlock), BlockFace.EAST);
            listener.onPistonExtend(extendOutside);
            assertFalse(extendOutside.isCancelled());

            BlockPistonRetractEvent retractProtected =
                    new BlockPistonRetractEvent(pistonBlock, List.of(machineBlock), BlockFace.WEST);
            listener.onPistonRetract(retractProtected);
            assertTrue(retractProtected.isCancelled());

            BlockBurnEvent burnProtected = new BlockBurnEvent(seatBlock, fireBlock);
            listener.onBlockBurn(burnProtected);
            assertTrue(burnProtected.isCancelled());

            BlockBurnEvent burnOutside = new BlockBurnEvent(unprotectedBlock, fireBlock);
            listener.onBlockBurn(burnOutside);
            assertFalse(burnOutside.isCancelled());

            // Real death / dismount / teleport vacate checks
            UUID playerId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "Slotter");
            player.world = world;
            player.location = new Location(world, 20.5, 64.2, 20.5);
            server.registerPlayer(player.player);

            boolean[] standValid = new boolean[] {true};
            List<Entity> passengers = new ArrayList<>(List.of(player.player));
            ArmorStand stand =
                    GachaTestSupport.stubArmorStand(
                            world, new Location(world, 20.5, 64.05, 20.5), passengers, standValid);
            player.vehicle = stand;
            manager.sitBridge.bindFallbackSeatForTest(playerId, stand, seatBlock);
            manager.occupy(player.player, live);
            assertEquals(live, manager.liveByPlayer(player.player));

            // 1) Death vacates and removes stand
            PlayerDeathEvent deathEvent =
                    new PlayerDeathEvent(player.player, null, new ArrayList<>(), 0, "died");
            listener.onDeath(deathEvent);
            assertNull(manager.liveByPlayer(player.player));
            assertNull(live.occupant);
            assertFalse(standValid[0]);

            // 2) Dismount vacates
            standValid[0] = true;
            passengers.clear();
            passengers.add(player.player);
            player.vehicle = stand;
            manager.sitBridge.bindFallbackSeatForTest(playerId, stand, seatBlock);
            manager.occupy(player.player, live);
            EntityDismountEvent dismountEvent = new EntityDismountEvent(player.player, stand);
            listener.onDismount(dismountEvent);
            assertNull(manager.liveByPlayer(player.player));
            assertNull(live.occupant);

            // 3) Teleport on seat stays occupied; far away or cross-world vacates
            standValid[0] = true;
            passengers.clear();
            passengers.add(player.player);
            player.vehicle = stand;
            manager.sitBridge.bindFallbackSeatForTest(playerId, stand, seatBlock);
            manager.occupy(player.player, live);
            listener.onTeleport(
                    new PlayerTeleportEvent(
                            player.player,
                            player.location,
                            new Location(world, 20.6, 64.2, 20.5),
                            PlayerTeleportEvent.TeleportCause.PLUGIN));
            assertEquals(live, manager.liveByPlayer(player.player));

            listener.onTeleport(
                    new PlayerTeleportEvent(
                            player.player,
                            player.location,
                            new Location(world, 30.0, 64.0, 20.0),
                            PlayerTeleportEvent.TeleportCause.COMMAND));
            assertNull(manager.liveByPlayer(player.player));
            assertNull(live.occupant);

            // Cross-world teleport also vacates
            standValid[0] = true;
            passengers.clear();
            passengers.add(player.player);
            player.vehicle = stand;
            manager.sitBridge.bindFallbackSeatForTest(playerId, stand, seatBlock);
            manager.occupy(player.player, live);
            listener.onTeleport(
                    new PlayerTeleportEvent(
                            player.player,
                            player.location,
                            new Location(otherWorld, 20.5, 64.2, 20.5),
                            PlayerTeleportEvent.TeleportCause.NETHER_PORTAL));
            assertNull(manager.liveByPlayer(player.player));
            assertNull(live.occupant);
        }
    }
}
