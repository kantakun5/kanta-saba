package dev.fugu.potions.alchemy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AlchemyRegionGuardTest {
    @AfterEach
    void probingClearedAfterEachTest() {
        assertFalse(AlchemyRegionGuard.isProbing(), "probing ThreadLocal must not leak between tests");
    }

    @Test
    void forbiddenWorldsRejectHuntAndRaidPrefixesOnly() {
        assertTrue(AlchemyRegionGuard.isForbiddenWorld("fugu_hunt_arena"));
        assertTrue(AlchemyRegionGuard.isForbiddenWorld("fugu_hunt"));
        assertTrue(AlchemyRegionGuard.isForbiddenWorld("fugu_hunt_01"));
        assertTrue(AlchemyRegionGuard.isForbiddenWorld("FUGU_HUNT_ARENA"));
        assertTrue(AlchemyRegionGuard.isForbiddenWorld(" fugu_hunt "));
        assertTrue(AlchemyRegionGuard.isForbiddenWorld("fugu_raid"));
        assertTrue(AlchemyRegionGuard.isForbiddenWorld("fugu_raid_t1"));
        assertTrue(AlchemyRegionGuard.isForbiddenWorld("Fugu_Raid_2"));
        assertFalse(AlchemyRegionGuard.isForbiddenWorld("world"));
        assertFalse(AlchemyRegionGuard.isForbiddenWorld("world_nether"));
        assertFalse(AlchemyRegionGuard.isForbiddenWorld("world_the_end"));
        assertFalse(AlchemyRegionGuard.isForbiddenWorld(""));
        assertFalse(AlchemyRegionGuard.isForbiddenWorld("   "));
        assertFalse(AlchemyRegionGuard.isForbiddenWorld(null));

        // Existing raid check keeps its previous behaviour.
        assertTrue(AlchemyCauldronManager.isRaidWorld(makeWorld("fugu_raid_t1").world()));
        assertFalse(AlchemyCauldronManager.isRaidWorld(makeWorld("fugu_hunt_arena").world()));
        assertFalse(AlchemyCauldronManager.isRaidWorld(makeWorld("world").world()));
        assertFalse(AlchemyCauldronManager.isRaidWorld(null));
    }

    @Test
    void probingThreadLocalSetsInsideRunProbeAndAlwaysClears() {
        assertFalse(AlchemyRegionGuard.isProbing());
        AlchemyRegionGuard.runProbe(() -> assertTrue(AlchemyRegionGuard.isProbing()));
        assertFalse(AlchemyRegionGuard.isProbing());

        assertThrows(RuntimeException.class, () -> AlchemyRegionGuard.runProbe(() -> {
            assertTrue(AlchemyRegionGuard.isProbing());
            throw new RuntimeException("probe failure");
        }));
        assertFalse(AlchemyRegionGuard.isProbing(), "finally must remove the ThreadLocal even on exception");
    }

    @Test
    void canPlaceRejectsForbiddenWorldsEvenHeadlessAndAllowsProbingReentry() {
        WorldFixture normal = makeWorld("world");
        WorldFixture hunt = makeWorld("fugu_hunt_arena");
        ItemStack held = stack(Material.CAULDRON);
        PlayerFixture playerFx = makePlayer(normal.world(), held);
        Block normalTarget = normal.world().getBlockAt(0, 65, 0);
        Block huntTarget = hunt.world().getBlockAt(0, 65, 0);
        Block against = normal.world().getBlockAt(0, 64, 0);

        assertFalse(AlchemyRegionGuard.canPlace(null, null, null, null, EquipmentSlot.HAND));
        assertFalse(AlchemyRegionGuard.canPlace(null, null, null, null));
        assertFalse(AlchemyRegionGuard.canPlace(
                playerFx.player(), huntTarget, against, held, EquipmentSlot.HAND));

        AlchemyRegionGuard.runProbe(() -> {
            assertTrue(AlchemyRegionGuard.isProbing());
            // Forbidden-world rejection happens before the re-entry allowance (fail-closed).
            assertFalse(AlchemyRegionGuard.canPlace(
                    playerFx.player(), huntTarget, against, held, EquipmentSlot.HAND));
            // Re-entry from within a synthetic-event listener: the outer probe already decides.
            assertTrue(AlchemyRegionGuard.canPlace(
                    playerFx.player(), normalTarget, against, held, EquipmentSlot.HAND));
            assertTrue(AlchemyRegionGuard.canPlaceAll(
                    playerFx.player(), List.of(normalTarget), against, held, EquipmentSlot.HAND));
            assertFalse(AlchemyRegionGuard.canPlaceAll(
                    playerFx.player(), List.of(normalTarget, huntTarget), against, held, EquipmentSlot.HAND));
        });

        assertFalse(AlchemyRegionGuard.canPlaceAll(
                playerFx.player(), List.of(), against, held, EquipmentSlot.HAND));
        assertFalse(AlchemyRegionGuard.canPlaceAll(
                null, List.of(normalTarget), against, held, EquipmentSlot.HAND));
        assertFalse(AlchemyRegionGuard.canPlaceAll(
                playerFx.player(), List.of(normalTarget), null, held, EquipmentSlot.HAND));
    }

    @Test
    void listenerIgnoresProbingEventsButCancelsOrdinaryCauldronPlacement(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir);
        try {
            ItemStack cauldronItem = stack(Material.CAULDRON);
            Block target = fx.normal.world().getBlockAt(0, 65, 0);
            Block against = fx.normal.world().getBlockAt(0, 64, 0);

            BlockPlaceEvent probingEvent = new BlockPlaceEvent(
                    target, target.getState(), against, cauldronItem, fx.player(), true, EquipmentSlot.HAND);
            AlchemyRegionGuard.runProbe(() -> fx.listener().onBlockPlace(probingEvent));
            assertFalse(probingEvent.isCancelled(), "synthetic probe events must pass through our own listener");
            assertFalse(AlchemyRegionGuard.isProbing());

            BlockPlaceEvent ordinaryEvent = new BlockPlaceEvent(
                    target, target.getState(), against, cauldronItem, fx.player(), true, EquipmentSlot.HAND);
            fx.listener().onBlockPlace(ordinaryEvent);
            assertTrue(ordinaryEvent.isCancelled(), "ordinary cauldron-item placement must still be cancelled");

            BlockPlaceEvent otherItemEvent = new BlockPlaceEvent(
                    target, target.getState(), against, stack(Material.STONE), fx.player(), true, EquipmentSlot.HAND);
            fx.listener().onBlockPlace(otherItemEvent);
            assertFalse(otherItemEvent.isCancelled(), "plain blocks in an empty store keep the previous behaviour");
        } finally {
            fx.close();
        }
    }

    @Test
    void tryPlaceFurnaceRejectsHuntWorldWithoutBarrierStoreOrConsumption(@TempDir Path dir) throws Exception {
        Fixture fx = newFixture(dir);
        try {
            WorldFixture hunt = makeWorld("fugu_hunt_arena");
            ItemStack held = stack(Material.CAULDRON);
            PlayerFixture playerFx = makePlayer(hunt.world(), held);
            Block clicked = hunt.world().getBlockAt(0, 64, 0);
            AtomicInteger probeCalls = new AtomicInteger();
            fx.manager().setFurnacePlacementProbeForTest((player, targets, support, item, hand) -> {
                probeCalls.incrementAndGet();
                return true;
            });

            assertTrue(fx.manager().tryPlaceFurnace(playerFx.player(), clicked, BlockFace.UP, EquipmentSlot.HAND));
            assertEquals(List.of(), hunt.setTypeLog(), "no BARRIER may be written in a forbidden world");
            assertEquals(0, fx.cauldronStore().countByOwner(playerFx.uuid()));
            assertEquals(0, playerFx.mainHandSets().get(), "the furnace item must not be consumed");
            assertEquals(0, probeCalls.get(), "world rejection happens before any placement probe");
            assertEquals(
                    List.of("ハントコロシアムでは禁断の錬金炉を設置できません"), playerFx.messages());
        } finally {
            fx.close();
        }
    }

    @Test
    void footprintBarrierGateIsAllOrNothingWhenProbeDenies(@TempDir Path dir) throws Exception {
        // The full tryPlaceFurnace path cannot run headlessly (space validation calls
        // Material.isSolid(), which needs the Paper registry bootstrap that unit tests lack),
        // so the probe -> BARRIER gate it delegates to is verified directly here. In
        // tryPlaceFurnace this gate sits before the store registration and item consumption,
        // hence a denial writes no BARRIER, registers no furnace and consumes nothing.
        Fixture fx = newFixture(dir);
        try {
            ItemStack held = stack(Material.CAULDRON);
            PlayerFixture playerFx = makePlayer(fx.normal.world(), held);
            Block clicked = fx.normal.world().getBlockAt(0, 64, 0);
            AlchemyFurnaceGeometry.BlockPos origin = new AlchemyFurnaceGeometry.BlockPos(0, 65, 0);
            List<Block> targets = new ArrayList<>();
            for (AlchemyFurnaceGeometry.BlockPos bp
                    : AlchemyFurnaceGeometry.footprint(origin, AlchemyFurnaceGeometry.Facing.NORTH)) {
                targets.add(fx.normal.world().getBlockAt(bp.x(), bp.y(), bp.z()));
            }
            assertEquals(4, targets.size());

            List<List<Block>> capturedTargets = new ArrayList<>();
            List<Block> capturedSupport = new ArrayList<>();
            List<ItemStack> capturedItem = new ArrayList<>();
            List<EquipmentSlot> capturedHand = new ArrayList<>();
            fx.manager().setFurnacePlacementProbeForTest((player, t, support, item, hand) -> {
                capturedTargets.add(new ArrayList<>(t));
                capturedSupport.add(support);
                capturedItem.add(item);
                capturedHand.add(hand);
                return false;
            });

            assertFalse(fx.manager().placeFurnaceFootprintBarriers(
                    playerFx.player(), targets, clicked, held, EquipmentSlot.HAND));
            assertEquals(List.of(), fx.normal.setTypeLog(), "denial must not write any BARRIER (or other block)");
            assertEquals(0, fx.cauldronStore().countByOwner(playerFx.uuid()));
            assertEquals(0, playerFx.mainHandSets().get());

            assertEquals(1, capturedTargets.size(), "the footprint probe must run exactly once");
            assertEquals(targets, capturedTargets.get(0), "all four footprint blocks must be probed");
            Set<String> coords = new HashSet<>();
            Set<Integer> xs = new HashSet<>();
            Set<Integer> zs = new HashSet<>();
            for (Block target : capturedTargets.get(0)) {
                assertEquals(65, target.getY());
                coords.add(target.getX() + "," + target.getZ());
                xs.add(target.getX());
                zs.add(target.getZ());
            }
            assertEquals(4, coords.size());
            assertEquals(Set.of(2), Set.of(xs.size()), "footprint spans two x columns");
            assertEquals(Set.of(2), Set.of(zs.size()), "footprint spans two z columns");
            assertSame(clicked, capturedSupport.get(0), "againstBlock is the clicked support block");
            assertSame(held, capturedItem.get(0), "the held furnace item is probed");
            assertEquals(EquipmentSlot.HAND, capturedHand.get(0));

            // When every block is allowed, exactly the four probed blocks become BARRIER.
            fx.manager().setFurnacePlacementProbeForTest((player, t, support, item, hand) -> true);
            assertTrue(fx.manager().placeFurnaceFootprintBarriers(
                    playerFx.player(), targets, clicked, held, EquipmentSlot.HAND));
            assertEquals(4, fx.normal.setTypeLog().size());
            for (String placed : fx.normal.setTypeLog()) {
                assertTrue(placed.startsWith("BARRIER@"), placed);
            }
        } finally {
            fx.close();
        }
    }

    // ---- fixtures -------------------------------------------------------

    private record Fixture(
            AlchemyCauldronManager manager,
            AlchemyCauldronListener listener,
            AlchemyCauldronStore cauldronStore,
            AlchemyProgressStore progressStore,
            WorldFixture normal,
            Player player,
            UUID playerUuid) {
        void close() {
            cauldronStore.shutdown();
            progressStore.shutdown();
        }
    }

    private Fixture newFixture(Path dir) throws Exception {
        Logger logger = Logger.getLogger("AlchemyRegionGuardTest");
        AlchemyProgressStore progressStore = new AlchemyProgressStore(dir.resolve("alchemy-progress.yml"), logger);
        progressStore.load();
        AlchemyCauldronStore cauldronStore = new AlchemyCauldronStore(dir.resolve("alchemy-cauldrons.yml"), logger);
        cauldronStore.load();
        AlchemyHost host = makeHost();
        AlchemyCauldronManager manager = new AlchemyCauldronManager(host, progressStore, cauldronStore);
        AlchemyCauldronListener listener = new AlchemyCauldronListener(host, manager, null);
        WorldFixture normal = makeWorld("world");
        ItemStack held = stack(Material.CAULDRON);
        PlayerFixture playerFx = makePlayer(normal.world(), held);
        return new Fixture(manager, listener, cauldronStore, progressStore, normal, playerFx.player(), playerFx.uuid());
    }

    private record WorldFixture(World world, List<String> setTypeLog) {}

    private record PlayerFixture(
            Player player, UUID uuid, List<String> messages, List<String> actionBars, AtomicInteger mainHandSets) {}

    private static WorldFixture makeWorld(String name) {
        List<String> setTypeLog = new ArrayList<>();
        World[] self = new World[1];
        World world = proxy(World.class, (p, method, args) -> {
            switch (method.getName()) {
                case "getName":
                    return name;
                case "getMinHeight":
                    return -64;
                case "getMaxHeight":
                    return 320;
                case "getBlockAt": {
                    int x = 0;
                    int y = 0;
                    int z = 0;
                    if (args[0] instanceof Integer xi) {
                        x = xi;
                        y = (Integer) args[1];
                        z = (Integer) args[2];
                    } else if (args[0] instanceof Location loc) {
                        x = loc.getBlockX();
                        y = loc.getBlockY();
                        z = loc.getBlockZ();
                    }
                    return makeBlock(self[0], x, y, z, setTypeLog);
                }
                case "getNearbyEntities":
                    return List.of();
                case "toString":
                    return "WorldProxy[" + name + "]";
                case "hashCode":
                    return System.identityHashCode(p);
                case "equals":
                    return p == args[0];
                default:
                    return defaultReturn(method.getReturnType());
            }
        });
        self[0] = world;
        return new WorldFixture(world, setTypeLog);
    }

    private static Block makeBlock(World world, int x, int y, int z, List<String> setTypeLog) {
        // Test fixtures click a support block at y=64: y<=64 behaves as a solid floor,
        // the placement space above it (y>64) behaves as clear air.
        Material type = y <= 64 ? Material.STONE : Material.AIR;
        return proxy(Block.class, (p, method, args) -> {
            switch (method.getName()) {
                case "getWorld":
                    return world;
                case "getX":
                    return x;
                case "getY":
                    return y;
                case "getZ":
                    return z;
                case "getType":
                    return type;
                case "getState":
                    return proxy(BlockState.class, (sp, sm, sa) -> defaultReturn(sm.getReturnType()));
                case "isPassable":
                case "isEmpty":
                case "isReplaceable":
                    return type == Material.AIR;
                case "isLiquid":
                    return false;
                case "setType":
                    if (args != null && args.length > 0 && args[0] instanceof Material mat) {
                        setTypeLog.add(mat.name() + "@" + x + "," + y + "," + z);
                    }
                    return true;
                case "toString":
                    return "BlockProxy[" + x + "," + y + "," + z + "]";
                case "hashCode":
                    return System.identityHashCode(p);
                case "equals":
                    return p == args[0];
                default:
                    return defaultReturn(method.getReturnType());
            }
        });
    }

    private static PlayerFixture makePlayer(World world, ItemStack mainHand) {
        UUID uuid = UUID.randomUUID();
        List<String> messages = new ArrayList<>();
        List<String> actionBars = new ArrayList<>();
        AtomicInteger mainHandSets = new AtomicInteger();
        PlayerInventory inventory = proxy(PlayerInventory.class, (p, method, args) -> {
            switch (method.getName()) {
                case "getItemInMainHand":
                case "getItemInOffHand":
                    return mainHand;
                case "setItemInMainHand":
                    mainHandSets.incrementAndGet();
                    return null;
                case "getStorageContents":
                    return new ItemStack[0];
                case "getContents":
                    return List.of(mainHand);
                default:
                    return defaultReturn(method.getReturnType());
            }
        });
        Player player = proxy(Player.class, (p, method, args) -> {
            switch (method.getName()) {
                case "getWorld":
                    return world;
                case "getUniqueId":
                    return uuid;
                case "getName":
                    return "Tester";
                case "getInventory":
                    return inventory;
                case "getLocation":
                    return new Location(world, 0, 66, 0);
                case "getGameMode":
                    return GameMode.SURVIVAL;
                case "sendMessage":
                    if (args != null && args.length > 0 && args[0] instanceof Component c) {
                        messages.add(PlainTextComponentSerializer.plainText().serialize(c));
                    }
                    return null;
                case "sendActionBar":
                    if (args != null && args.length > 0 && args[0] instanceof Component c) {
                        actionBars.add(PlainTextComponentSerializer.plainText().serialize(c));
                    }
                    return null;
                case "toString":
                    return "PlayerProxy[Tester]";
                case "hashCode":
                    return System.identityHashCode(p);
                case "equals":
                    return p == args[0];
                default:
                    return defaultReturn(method.getReturnType());
            }
        });
        return new PlayerFixture(player, uuid, messages, actionBars, mainHandSets);
    }

    private static AlchemyHost makeHost() {
        return proxy(AlchemyHost.class, (p, method, args) -> {
            switch (method.getName()) {
                case "isAlchemyCauldronItem":
                    return args != null && args[0] instanceof ItemStack item && item.getType() == Material.CAULDRON;
                case "chatComponent":
                    return Component.text((String) args[0]);
                case "maxFurnacesPerPlayer":
                    return 8;
                case "toString":
                    return "AlchemyHostProxy";
                case "hashCode":
                    return System.identityHashCode(p);
                case "equals":
                    return p == args[0];
                default:
                    return defaultReturn(method.getReturnType());
            }
        });
    }

    private static ItemStack stack(Material type) {
        return new ItemStack() {
            @Override
            public Material getType() {
                return type;
            }

            @Override
            public int getAmount() {
                return 1;
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> iface, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[] {iface}, handler);
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
