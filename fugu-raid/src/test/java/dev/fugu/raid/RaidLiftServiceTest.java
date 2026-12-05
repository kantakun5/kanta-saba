package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Unit tests for the right-click 2.0s dedicated lift pad service. */
final class RaidLiftServiceTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }
    private static final RaidElevatorGraph.BlockKey F0 = new RaidElevatorGraph.BlockKey(12, 64, 12);
    private static final RaidElevatorGraph.BlockKey F1 = new RaidElevatorGraph.BlockKey(268, 64, 12);
    private static final RaidElevatorGraph.BlockKey F2 = new RaidElevatorGraph.BlockKey(524, 64, 12);

    @Test
    void noJumpOrSneakEventHandlersExist() {
        for (Method m : RaidLiftService.class.getMethods()) {
            if (!m.isAnnotationPresent(EventHandler.class)) {
                continue;
            }
            for (Class<?> param : m.getParameterTypes()) {
                assertFalse(
                        param.getName().contains("PlayerJumpEvent"),
                        "Jump event handler must not exist on RaidLiftService");
                assertFalse(
                        param.getName().contains("PlayerToggleSneakEvent"),
                        "ToggleSneak event handler must not exist on RaidLiftService");
            }
        }
    }

    @Test
    void directionSelectionRespectsTopBottomAndMiddleShiftRule() {
        RaidLiftService lift = new RaidLiftService("fugu_raid", 1000L);
        lift.link(new RaidElevatorLinkSpec(0, 12, 64, 12, 1, 268, 64, 12));
        lift.link(new RaidElevatorLinkSpec(1, 268, 64, 12, 2, 524, 64, 12));

        // Bottom floor: only up possible regardless of sneak.
        assertEquals(Boolean.TRUE, lift.resolveDirection(F0, false));
        assertEquals(Boolean.TRUE, lift.resolveDirection(F0, true));

        // Top floor: only down possible regardless of sneak.
        assertEquals(Boolean.FALSE, lift.resolveDirection(F2, false));
        assertEquals(Boolean.FALSE, lift.resolveDirection(F2, true));

        // Middle floor: normal right-click = up, shift+right-click = down.
        assertEquals(Boolean.TRUE, lift.resolveDirection(F1, false));
        assertEquals(Boolean.FALSE, lift.resolveDirection(F1, true));

        assertNull(lift.resolveDirection(new RaidElevatorGraph.BlockKey(99, 64, 99), false));
    }

    @Test
    void monotonicTwoSecondChargeCompletesAtExactlyTwoSecondsAndHonorsCooldown() {
        AtomicLong clock = new AtomicLong(10_000_000_000L);
        RaidLiftService lift = new RaidLiftService("fugu_raid", 1000L, clock::get);
        lift.link(new RaidElevatorLinkSpec(0, 12, 64, 12, 1, 268, 64, 12));
        lift.link(new RaidElevatorLinkSpec(1, 268, 64, 12, 2, 524, 64, 12));

        // Start middle floor DOWN charge with shift=true.
        RaidLiftService.ActiveCharge charge =
                lift.tryBeginCharge(PLAYER, F1, true, 268.5, 64.0, 12.5, "run-1");
        assertNotNull(charge);
        assertFalse(charge.up());
        assertEquals(0, charge.destination().targetFloor());
        assertTrue(lift.isCharging(PLAYER));

        // Just before 2.0s: still charging.
        clock.set(10_000_000_000L + 1_999_999_999L);
        RaidLiftService.ChargeStepResult almost =
                lift.evaluateChargeStep(charge, true, true, 268.5, 64.0, 12.5, "run-1", true);
        assertEquals(RaidLiftService.ChargeStepStatus.CHARGING, almost.status());
        assertTrue(almost.progress() > 0.99 && almost.progress() < 1.0);

        // Exactly 2.0s (2,000,000,000 ns): ready!
        clock.set(10_000_000_000L + 2_000_000_000L);
        RaidLiftService.ChargeStepResult ready =
                lift.evaluateChargeStep(charge, true, true, 268.5, 64.0, 12.5, "run-1", true);
        assertEquals(RaidLiftService.ChargeStepStatus.READY, ready.status());
        assertEquals(1.0, ready.progress(), 1e-9);

        // Record 1s cooldown and verify blocking until 1s elapses.
        lift.cancelCharge(PLAYER);
        lift.recordCooldown(PLAYER);
        assertTrue(lift.isCooldownActive(PLAYER));
        assertNull(lift.tryBeginCharge(PLAYER, F1, false, 268.5, 64.0, 12.5, "run-1"));

        clock.addAndGet(999_999_999L);
        assertTrue(lift.isCooldownActive(PLAYER));

        clock.addAndGet(1L);
        assertFalse(lift.isCooldownActive(PLAYER));
        assertNotNull(lift.tryBeginCharge(PLAYER, F1, false, 268.5, 64.0, 12.5, "run-1"));
    }

    @Test
    void movementBeyondTwoPointFiveMetersDeathLeaveAndRunEndCancelCharge() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        RaidLiftService lift = new RaidLiftService("fugu_raid", 1000L, clock::get);
        lift.link(new RaidElevatorLinkSpec(0, 12, 64, 12, 1, 268, 64, 12));

        RaidLiftService.ActiveCharge charge =
                lift.tryBeginCharge(PLAYER, F0, false, 12.5, 64.0, 12.5, "run-1");
        assertNotNull(charge);

        // Within 2.5m (dx=2.4): continues charging.
        clock.addAndGet(500_000_000L);
        assertEquals(
                RaidLiftService.ChargeStepStatus.CHARGING,
                lift.evaluateChargeStep(charge, true, true, 12.5 + 2.4, 64.0, 12.5, "run-1", true)
                        .status());

        // Beyond 2.5m (dx=2.6): cancelled by distance.
        assertEquals(
                RaidLiftService.ChargeStepStatus.CANCELLED_DISTANCE,
                lift.evaluateChargeStep(charge, true, true, 12.5 + 2.6, 64.0, 12.5, "run-1", true)
                        .status());

        // Death / offline / leaving raid world / run mismatch / non-participant: cancelled by state.
        assertEquals(
                RaidLiftService.ChargeStepStatus.CANCELLED_STATE,
                lift.evaluateChargeStep(charge, false, true, 12.5, 64.0, 12.5, "run-1", true)
                        .status());
        assertEquals(
                RaidLiftService.ChargeStepStatus.CANCELLED_STATE,
                lift.evaluateChargeStep(charge, true, false, 12.5, 64.0, 12.5, "run-1", true)
                        .status());
        assertEquals(
                RaidLiftService.ChargeStepStatus.CANCELLED_STATE,
                lift.evaluateChargeStep(charge, true, true, 12.5, 64.0, 12.5, "run-2", true)
                        .status());
        assertEquals(
                RaidLiftService.ChargeStepStatus.CANCELLED_STATE,
                lift.evaluateChargeStep(charge, true, true, 12.5, 64.0, 12.5, "run-1", false)
                        .status());

        lift.cancelAllChargesForRunEnd();
        assertFalse(lift.isCharging(PLAYER));
    }

    @Test
    void destinationSafetyRequiresButtonAndTwoSafeAirHeadroomBlocks() {
        Block button = block(Material.POLISHED_BLACKSTONE_BUTTON, true, false);
        Block air = block(Material.AIR, true, false);
        Block lava = block(Material.LAVA, true, true);
        Block stone = block(Material.STONE, false, false);
        Block wrongBase = block(Material.DAYLIGHT_DETECTOR, true, false);

        assertTrue(RaidLiftService.isSafeDestination(button, air, air));
        assertFalse(RaidLiftService.isSafeDestination(wrongBase, air, air));
        assertFalse(RaidLiftService.isSafeDestination(button, lava, air));
        assertFalse(RaidLiftService.isSafeDestination(button, air, stone));
        assertFalse(RaidLiftService.isSafeDestination(null, air, air));

        // P2-3: Block below landing button must be solid non-hazardous support.
        Block copperSupport = block(Material.COPPER_BLOCK, false, false);
        Block buttonWithAirBelow = blockWithSupport(Material.POLISHED_BLACKSTONE_BUTTON, air);
        Block buttonWithLavaBelow = blockWithSupport(Material.POLISHED_BLACKSTONE_BUTTON, lava);
        Block buttonWithCopperBelow = blockWithSupport(Material.POLISHED_BLACKSTONE_BUTTON, copperSupport);
        assertFalse(RaidLiftService.isSafeDestination(buttonWithAirBelow, air, air));
        assertFalse(RaidLiftService.isSafeDestination(buttonWithLavaBelow, air, air));
        assertTrue(RaidLiftService.isSafeDestination(buttonWithCopperBelow, air, air));
    }

    @Test
    void offHandClickIsCancelledWithoutChargingAndRepeatClickDoesNotResetCharge() {
        AtomicLong clock = new AtomicLong(5_000_000_000L);
        RaidLiftService lift = new RaidLiftService("fugu_raid", 1000L, clock::get);
        lift.link(new RaidElevatorLinkSpec(0, 12, 64, 12, 1, 268, 64, 12));

        World raidWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) -> "getName".equals(m.getName()) ? "fugu_raid" : null);
        Block padBlock = blockAt(raidWorld, Material.POLISHED_BLACKSTONE_BUTTON, F0.x(), F0.y(), F0.z());
        AtomicInteger actionBarCount = new AtomicInteger();
        Location playerLoc = new Location(null, F0.x() + 0.5, F0.y(), F0.z() + 0.5);
        Player player =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> PLAYER;
                                    case "getLocation" -> playerLoc;
                                    case "isSneaking" -> false;
                                    case "sendActionBar" -> {
                                        actionBarCount.incrementAndGet();
                                        yield null;
                                    }
                                    default -> null;
                                });

        // P1-3: OFF_HAND click on lift pad must be denied without starting a charge.
        PlayerInteractEvent offHand =
                new PlayerInteractEvent(
                        player, Action.RIGHT_CLICK_BLOCK, null, padBlock, BlockFace.UP, EquipmentSlot.OFF_HAND);
        lift.onPlayerInteract(offHand);
        assertEquals(Event.Result.DENY, offHand.useInteractedBlock());
        assertEquals(Event.Result.DENY, offHand.useItemInHand());
        assertFalse(lift.isCharging(PLAYER));
        assertEquals(0, actionBarCount.get());

        // MAIN_HAND starts charge cleanly.
        PlayerInteractEvent mainHand =
                new PlayerInteractEvent(
                        player, Action.RIGHT_CLICK_BLOCK, null, padBlock, BlockFace.UP, EquipmentSlot.HAND);
        lift.onPlayerInteract(mainHand);
        assertEquals(Event.Result.DENY, mainHand.useInteractedBlock());
        assertTrue(lift.isCharging(PLAYER));
        RaidLiftService.ActiveCharge started = lift.activeCharge(PLAYER);
        assertNotNull(started);
        assertEquals(1, actionBarCount.get());

        // P2-2: Repeat right-click on same pad & direction must not flash 0.0% ActionBar or reset startNanos.
        clock.addAndGet(500_000_000L);
        PlayerInteractEvent repeatClick =
                new PlayerInteractEvent(
                        player, Action.RIGHT_CLICK_BLOCK, null, padBlock, BlockFace.UP, EquipmentSlot.HAND);
        lift.onPlayerInteract(repeatClick);
        assertEquals(Event.Result.DENY, repeatClick.useInteractedBlock());
        assertEquals(started.startNanos(), lift.activeCharge(PLAYER).startNanos());
        assertEquals(1, actionBarCount.get());
    }

    @Test
    void companionSubscriberDoesNotReceiveDuplicateLiftChargingActionBar() {
        AtomicLong clock = new AtomicLong(5_000_000_000L);
        RaidLiftService lift = new RaidLiftService("fugu_raid", 1000L, clock::get);
        lift.link(new RaidElevatorLinkSpec(0, 12, 64, 12, 1, 268, 64, 12));

        World raidWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) -> "getName".equals(m.getName()) ? "fugu_raid" : null);
        Block padBlock = blockAt(raidWorld, Material.POLISHED_BLACKSTONE_BUTTON, F0.x(), F0.y(), F0.z());
        AtomicInteger actionBarCount = new AtomicInteger();
        Location playerLoc = new Location(null, F0.x() + 0.5, F0.y(), F0.z() + 0.5);
        Player companionPlayer =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> PLAYER;
                                    case "getLocation" -> playerLoc;
                                    case "isSneaking" -> false;
                                    case "getListeningPluginChannels" -> Set.of(RaidHudWireCodec.CHANNEL);
                                    case "sendActionBar" -> {
                                        actionBarCount.incrementAndGet();
                                        yield null;
                                    }
                                    default -> null;
                                });

        PlayerInteractEvent mainHand =
                new PlayerInteractEvent(
                        companionPlayer, Action.RIGHT_CLICK_BLOCK, null, padBlock, BlockFace.UP, EquipmentSlot.HAND);
        lift.onPlayerInteract(mainHand);
        assertTrue(lift.isCharging(PLAYER));
        assertEquals(0, actionBarCount.get(), "Companion HUD subscribers must not get ASCII lift ActionBar");
    }

    private static Block block(Material type, boolean passable, boolean liquid) {
        return BukkitServerTestSupport.proxy(
                Block.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getType" -> type;
                            case "isPassable" -> passable;
                            case "isLiquid" -> liquid;
                            default -> null;
                        });
    }

    private static Block blockWithSupport(Material type, Block support) {
        return BukkitServerTestSupport.proxy(
                Block.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getType" -> type;
                            case "getRelative" ->
                                    args.length > 0 && args[0] == BlockFace.DOWN ? support : null;
                            default -> null;
                        });
    }

    private static Block blockAt(World world, Material type, int x, int y, int z) {
        return BukkitServerTestSupport.proxy(
                Block.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getWorld" -> world;
                            case "getType" -> type;
                            case "getX" -> x;
                            case "getY" -> y;
                            case "getZ" -> z;
                            default -> null;
                        });
    }
}
