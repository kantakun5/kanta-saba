package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import java.io.File;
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
import org.bukkit.entity.Entity;
import org.bukkit.entity.Pose;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for P-019 (strict slot seat binding & spin ownership verification). */
final class SlotSitSecurityTest {
    private static final UUID TREASURY = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @TempDir File tempDir;

    @Test
    void rejectsArbitrarySittingPoseAndForeignArmorStandAndAdjacentMachineSeat() {
        Logger logger = Logger.getLogger("p019-sit-test");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = new YamlConfiguration();
            cfg.set("currency-id", "fugu_coin");
            cfg.set("treasury-player-uuid", TREASURY.toString());
            cfg.set("currency-scale", 2);
            cfg.set("slot-enabled", true);
            cfg.set("slot-gui-enabled", false);

            UUID worldId = UUID.randomUUID();
            World world = GachaTestSupport.stubBlockWorld(worldId, "world");
            server.registerWorld(world);
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());

            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            CasinoWagerBook book = new CasinoWagerBook(new File(tempDir, "casino-wagers.yml"), logger);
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
            SlotMachineStore store = new SlotMachineStore(tempDir, logger);
            SlotMachineManager manager = new SlotMachineManager(plugin, slotService, store);

            // Machine A at (10, 64, 10), Machine B right next to it at (11, 64, 10) (< 2m away!)
            SlotMachineStore.Record recA =
                    new SlotMachineStore.Record(
                            UUID.randomUUID(),
                            worldId,
                            "world",
                            10,
                            64,
                            10,
                            "NORTH",
                            List.of(new SlotMachineStore.PlacedBlock(10, 64, 10, "DARK_OAK_STAIRS")));
            SlotMachineStore.Record recB =
                    new SlotMachineStore.Record(
                            UUID.randomUUID(),
                            worldId,
                            "world",
                            11,
                            64,
                            10,
                            "NORTH",
                            List.of(new SlotMachineStore.PlacedBlock(11, 64, 10, "DARK_OAK_STAIRS")));
            SlotMachineManager.Live liveA =
                    manager.registerLiveForTest(
                            recA,
                            new SlotMachineVisuals(
                                    plugin, recA.id(), new Location(world, 10, 64, 9), BlockFace.NORTH));
            SlotMachineManager.Live liveB =
                    manager.registerLiveForTest(
                            recB,
                            new SlotMachineVisuals(
                                    plugin, recB.id(), new Location(world, 11, 64, 9), BlockFace.NORTH));

            UUID playerId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "Sitter");
            player.world = world;
            player.location = new Location(world, 10.5, 64.2, 10.5);
            server.registerPlayer(player.player);
            currency.setBalance(playerId, 100_000L);

            Block seatA = liveA.seatBlock();
            Block seatB = liveB.seatBlock();

            // 1) Arbitrary Pose.SITTING right on top of seatA without a bound vehicle must be rejected
            player.pose = Pose.SITTING;
            player.vehicle = null;
            assertFalse(manager.sitBridge.isSitting(player.player));
            assertFalse(manager.sitBridge.isSittingOnSeat(player.player, seatA));
            assertNull(manager.liveForSeated(player.player));

            // 2) Foreign/unrelated ArmorStand right next to seatA must be rejected
            player.pose = Pose.STANDING;
            List<Entity> foreignPassengers = new ArrayList<>(List.of(player.player));
            boolean[] foreignValid = new boolean[] {true};
            ArmorStand foreignStand =
                    GachaTestSupport.stubArmorStand(
                            world, new Location(world, 10.5, 64.05, 10.5), foreignPassengers, foreignValid);
            player.vehicle = foreignStand;
            assertFalse(manager.sitBridge.isSitting(player.player));
            assertFalse(manager.sitBridge.isSittingOnSeat(player.player, seatA));
            assertNull(manager.liveForSeated(player.player));

            // Even if occupant was somehow set, launchSpin must reject & vacate without charging Core!
            manager.occupy(player.player, liveA);
            assertFalse(manager.launchSpin(player.player, liveA, 1_000L));
            assertNull(manager.liveByPlayer(player.player));
            assertTrue(currency.holdCalls.isEmpty());

            // 3) Properly seated on Machine A's bound seat: allowed on Machine A, REJECTED on adjacent Machine B (< 2m away!)
            List<Entity> boundPassengers = new ArrayList<>(List.of(player.player));
            boolean[] boundValid = new boolean[] {true};
            ArmorStand boundStand =
                    GachaTestSupport.stubArmorStand(
                            world, new Location(world, 10.5, 64.05, 10.5), boundPassengers, boundValid);
            player.vehicle = boundStand;
            manager.sitBridge.bindFallbackSeatForTest(playerId, boundStand, seatA);
            manager.occupy(player.player, liveA);

            assertTrue(manager.sitBridge.isSitting(player.player));
            assertTrue(manager.sitBridge.isSittingOnSeat(player.player, seatA));
            assertFalse(manager.sitBridge.isSittingOnSeat(player.player, seatB));
            assertEquals(liveA, manager.liveForSeated(player.player));

            // Trying to spin Machine B while seated on Machine A must be rejected!
            assertFalse(manager.launchSpin(player.player, liveB, 1_000L));
            assertTrue(currency.holdCalls.isEmpty());

            // Re-seat on A and verify spin on A passes seat check and hits Core hold!
            player.vehicle = boundStand;
            boundValid[0] = true;
            if (!boundPassengers.contains(player.player)) {
                boundPassengers.add(player.player);
            }
            manager.sitBridge.bindFallbackSeatForTest(playerId, boundStand, seatA);
            manager.occupy(player.player, liveA);
            assertTrue(manager.launchSpin(player.player, liveA, 1_000L));
            assertEquals(1, currency.holdCalls.size());
        }
    }
}
