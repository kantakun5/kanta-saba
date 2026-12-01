package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Regression tests for Cycle 2B (fugu-raid Wave 2 & Wave 3 fixes). */
final class RaidSafetyWave23RegressionTest {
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
    void bug067EffectiveExtractSlotKeyAdvancesOnlyAfterConfirmedDelivery() {
        assertEquals("cursor", RaidRunService.effectiveExtractSlotKey("cursor", 0));
        assertEquals("cursor_r1", RaidRunService.effectiveExtractSlotKey("cursor", 1));
        assertEquals("cursor_r2", RaidRunService.effectiveExtractSlotKey("cursor", 2));
    }

    @Test
    void bug120BuildGuardBlocksExplosionsAndPistonsDuringPlacing() throws Exception {
        Method entityExplode =
                RaidBuildGuardListener.class.getMethod("onEntityExplode", EntityExplodeEvent.class);
        Method blockExplode =
                RaidBuildGuardListener.class.getMethod("onBlockExplode", BlockExplodeEvent.class);
        Method pistonExt =
                RaidBuildGuardListener.class.getMethod(
                        "onPistonExtend", BlockPistonExtendEvent.class);
        Method pistonRet =
                RaidBuildGuardListener.class.getMethod(
                        "onPistonRetract", BlockPistonRetractEvent.class);
        assertEquals(EventPriority.HIGHEST, entityExplode.getAnnotation(EventHandler.class).priority());
        assertEquals(EventPriority.HIGHEST, blockExplode.getAnnotation(EventHandler.class).priority());
        assertEquals(EventPriority.HIGHEST, pistonExt.getAnnotation(EventHandler.class).priority());
        assertEquals(EventPriority.HIGHEST, pistonRet.getAnnotation(EventHandler.class).priority());

        Server previous =
                BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidElevatorService("fugu_raid", 1000L));
        RaidBuildGuardListener listener = new RaidBuildGuardListener(worldService);
        try {
            World raidWorld = world("fugu_raid");
            World overworld = world("world");
            Block raidBlock = block(raidWorld, Material.STONE);
            Block overworldBlock = block(overworld, Material.STONE);
            BlockState raidState = BukkitServerTestSupport.proxy(BlockState.class, (m, a) -> null);
            Entity tnt = BukkitServerTestSupport.proxy(Entity.class, (m, a) -> null);

            setField(worldService, "state", RaidBuildState.PLACING);

            EntityExplodeEvent entityExp =
                    new EntityExplodeEvent(
                            tnt,
                            new Location(raidWorld, 0, 64, 0),
                            new ArrayList<>(List.of(raidBlock)),
                            4.0f,
                            ExplosionResult.DESTROY);
            listener.onEntityExplode(entityExp);
            assertTrue(entityExp.isCancelled(), "EntityExplodeEvent in fugu_raid during PLACING");
            assertTrue(entityExp.blockList().isEmpty());

            BlockExplodeEvent blockExp =
                    new BlockExplodeEvent(
                            raidBlock,
                            raidState,
                            new ArrayList<>(List.of(raidBlock)),
                            4.0f,
                            ExplosionResult.DESTROY);
            listener.onBlockExplode(blockExp);
            assertTrue(blockExp.isCancelled(), "BlockExplodeEvent in fugu_raid during PLACING");
            assertTrue(blockExp.blockList().isEmpty());

            BlockPistonExtendEvent extend =
                    new BlockPistonExtendEvent(
                            raidBlock, new ArrayList<>(List.of(raidBlock)), BlockFace.NORTH);
            listener.onPistonExtend(extend);
            assertTrue(extend.isCancelled(), "PistonExtend in fugu_raid during PLACING");

            BlockPistonRetractEvent retract =
                    new BlockPistonRetractEvent(
                            raidBlock, new ArrayList<>(List.of(raidBlock)), BlockFace.NORTH);
            listener.onPistonRetract(retract);
            assertTrue(retract.isCancelled(), "PistonRetract in fugu_raid during PLACING");

            // Overworld events during PLACING are unaffected.
            EntityExplodeEvent overworldExp =
                    new EntityExplodeEvent(
                            tnt,
                            new Location(overworld, 0, 64, 0),
                            new ArrayList<>(List.of(overworldBlock)),
                            4.0f,
                            ExplosionResult.DESTROY);
            listener.onEntityExplode(overworldExp);
            assertFalse(overworldExp.isCancelled());
            assertEquals(1, overworldExp.blockList().size());

            // Outside PLACING, fugu_raid events are not cancelled by BuildGuard.
            setField(worldService, "state", RaidBuildState.READY);
            BlockPistonExtendEvent readyExtend =
                    new BlockPistonExtendEvent(
                            raidBlock, new ArrayList<>(List.of(raidBlock)), BlockFace.NORTH);
            listener.onPistonExtend(readyExtend);
            assertFalse(readyExtend.isCancelled());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void bug119NonAdminCannotSpamRaidTestOrSeedToRebuildOrSupersede() throws Exception {
        World raidWorld = world("fugu_raid");
        AtomicInteger teleports = new AtomicInteger();
        Server server =
                RaidLootTagVanillaTest.PaperRuntime.serverWith(
                        (method, args) -> {
                            if ("getWorld".equals(method.getName())
                                    && args.length == 1
                                    && "fugu_raid".equals(args[0])) {
                                return raidWorld;
                            }
                            return null;
                        });
        Server previous = BukkitServerTestSupport.install(server);
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidElevatorService("fugu_raid", 1000L));
        RaidCommand command = new RaidCommand(worldService);
        Command bukkitCmd =
                new Command("raid") {
                    @Override
                    public boolean execute(
                            org.bukkit.command.CommandSender sender,
                            String label,
                            String[] args) {
                        return true;
                    }
                };

        UUID nonAdminId = UUID.fromString("00000000-0000-0000-0000-0000000000f1");
        List<String> messages = new ArrayList<>();
        Player nonAdmin =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> nonAdminId;
                                    case "getWorld" -> world("world");
                                    case "getLocation" -> new Location(world("world"), 0, 64, 0);
                                    case "hasPermission" -> {
                                        String perm = args.length > 0 ? String.valueOf(args[0]) : "";
                                        yield "fugu.raid.use".equals(perm);
                                    }
                                    case "teleport" -> {
                                        teleports.incrementAndGet();
                                        yield true;
                                    }
                                    case "sendMessage" -> {
                                        if (args.length > 0 && args[0] instanceof String msg) {
                                            messages.add(msg);
                                        }
                                        yield null;
                                    }
                                    default -> null;
                                });

        try {
            // 1. IDLE state: spamming /raid, /raid test, and /raid test <seed> must never rebuild.
            for (int i = 0; i < 5; i++) {
                assertTrue(command.onCommand(nonAdmin, bukkitCmd, "raid", new String[0]));
                assertTrue(command.onCommand(nonAdmin, bukkitCmd, "raid", new String[] {"test"}));
                assertTrue(
                        command.onCommand(
                                nonAdmin,
                                bukkitCmd,
                                "raid",
                                new String[] {"test", String.valueOf(1000 + i)}));
            }
            assertEquals(0L, worldService.activeGenerationId(), "non-admin must never trigger rebuild");
            assertEquals(0, teleports.get());
            assertEquals(15, messages.size());

            // 2. SYNTHESIZING state: spamming /raid test and /raid test <seed> must not supersede.
            setField(worldService, "state", RaidBuildState.SYNTHESIZING);
            setField(worldService, "activeGenerationId", 42L);
            setField(worldService, "buildingSeed", 777L);
            messages.clear();
            for (int i = 0; i < 3; i++) {
                assertTrue(command.onCommand(nonAdmin, bukkitCmd, "raid", new String[] {"test"}));
                assertTrue(
                        command.onCommand(
                                nonAdmin,
                                bukkitCmd,
                                "raid",
                                new String[] {"test", String.valueOf(2000 + i)}));
            }
            assertEquals(42L, worldService.activeGenerationId());
            assertEquals(6, messages.size());

            // 3. READY + built: /raid test (no seed) is join-only; /raid test <seed> stays denied.
            setField(worldService, "state", RaidBuildState.READY);
            setField(worldService, "built", true);
            setField(worldService, "layout", RaidLayoutGenerator.generate(2, 2, 777L));
            messages.clear();
            assertTrue(command.onCommand(nonAdmin, bukkitCmd, "raid", new String[] {"test"}));
            assertEquals(1, teleports.get(), "ready layout allows join-only without rebuild");
            assertEquals(42L, worldService.activeGenerationId());

            for (int i = 0; i < 3; i++) {
                assertTrue(
                        command.onCommand(
                                nonAdmin, bukkitCmd, "raid", new String[] {"test", "99999"}));
            }
            assertEquals(1, teleports.get(), "seeded /raid test must stay denied even when READY");
            assertEquals(42L, worldService.activeGenerationId());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void bug122PreflightSplitsAcrossTicksWithinBudget() {
        List<RaidBlockEdit> edits = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            edits.add(new RaidBlockEdit(i, 64, 0, Material.STONE, null));
        }
        RaidLayout layout = RaidLayoutGenerator.generate(2, 2, 1L);
        RaidBuildBounds bounds = RaidBuildBounds.forLayout(2, 2, 16, 64, 4);
        RaidBuildPlan plan =
                new RaidBuildPlan(layout, bounds, bounds, edits, List.of(), 2, 10_000_000L, 20_000_000L);
        AtomicInteger preflightCalls = new AtomicInteger();
        AtomicInteger appliedBlocks = new AtomicInteger();
        AtomicLong fakeClock = new AtomicLong(0L);
        RaidBlockApplier applier =
                new RaidBlockApplier() {
                    @Override
                    public void preflightBlockData(List<RaidBlockEdit> chunk) {
                        preflightCalls.incrementAndGet();
                        // Each 256-edit preflight chunk consumes 4ms > 3ms budget
                        fakeClock.addAndGet(4_000_000L);
                    }

                    @Override
                    public boolean applyBlock(int x, int y, int z, Material material) {
                        appliedBlocks.incrementAndGet();
                        return true;
                    }

                    @Override
                    public boolean applyChest(RaidChestSpec chest) {
                        return true;
                    }
                };
        RaidBlockBatcher batcher = new RaidBlockBatcher(plan, applier, 3_000_000L, 500, fakeClock::get);
        // Tick 1 runs only 1 preflight chunk (256 edits) and stops before applying any block!
        assertFalse(batcher.stepTick());
        assertEquals(1, preflightCalls.get());
        assertEquals(0, appliedBlocks.get());

        // Finish remaining preflight + placement ticks cleanly.
        int guard = 0;
        while (!batcher.stepTick() && guard++ < 50) {}
        assertTrue(batcher.isComplete());
        assertEquals(3, preflightCalls.get());
        assertEquals(600, appliedBlocks.get());
    }

    @Test
    void bug123ElevatorRejectsFireLavaWaterAndHazards() {
        assertFalse(RaidElevatorService.isSafeLandingMaterial(Material.FIRE));
        assertFalse(RaidElevatorService.isSafeLandingMaterial(Material.SOUL_FIRE));
        assertFalse(RaidElevatorService.isSafeLandingMaterial(Material.LAVA));
        assertFalse(RaidElevatorService.isSafeLandingMaterial(Material.WATER));
        assertFalse(RaidElevatorService.isSafeLandingMaterial(Material.CAMPFIRE));
        assertFalse(RaidElevatorService.isSafeLandingMaterial(Material.WITHER_ROSE));
        assertFalse(RaidElevatorService.isSafeLandingMaterial(Material.POWDER_SNOW));
        assertFalse(RaidElevatorService.isSafeLandingMaterial(Material.COBWEB));
        assertTrue(RaidElevatorService.isSafeLandingMaterial(Material.AIR));
        assertTrue(RaidElevatorService.isSafeLandingMaterial(Material.CAVE_AIR));
    }

    private static World world(String name) {
        org.bukkit.WorldBorder border =
                BukkitServerTestSupport.proxy(org.bukkit.WorldBorder.class, (m, a) -> null);
        return BukkitServerTestSupport.proxy(
                World.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getName" -> name;
                            case "getMinHeight" -> -64;
                            case "getMaxHeight" -> 320;
                            case "setGameRule" -> true;
                            case "getWorldBorder" -> border;
                            default -> null;
                        });
    }

    private static Block block(World world, Material type) {
        return BukkitServerTestSupport.proxy(
                Block.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getWorld" -> world;
                            case "getType" -> type;
                            default -> null;
                        });
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
