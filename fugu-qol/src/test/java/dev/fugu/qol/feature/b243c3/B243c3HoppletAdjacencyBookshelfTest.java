package dev.fugu.qol.feature.b243c3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.junit.jupiter.api.Test;

/** Hopplet filter cap, protected-container adjacency, hopper-minecart placement, Bookshelf. */
class B243c3HoppletAdjacencyBookshelfTest {

    // ---------- dummy events ----------

    abstract static class DummyEvent extends Event implements Cancellable {
        private static final HandlerList HANDLERS = new HandlerList();
        private boolean cancelled;

        @Override
        public void setCancelled(boolean cancel) {
            this.cancelled = cancel;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }
    }

    static final class DummyFilterTarget {
        private final Location location;

        DummyFilterTarget(Location location) {
            this.location = location;
        }

        public Location location() {
            return location;
        }
    }

    static final class DummyFilterEvent extends DummyEvent {
        private final Player player;
        private final DummyFilterTarget target;
        private final String raw;

        DummyFilterEvent(Player player, Location location, String raw) {
            this.player = player;
            this.target = new DummyFilterTarget(location);
            this.raw = raw;
        }

        public Player player() {
            return player;
        }

        public DummyFilterTarget target() {
            return target;
        }

        public String raw() {
            return raw;
        }
    }

    static final class DummyBookshelfEvent extends DummyEvent {
        private final Player player;
        private final Block block;
        private final Location location;

        DummyBookshelfEvent(Player player, Block block, Location location) {
            this.player = player;
            this.block = block;
            this.location = location;
        }

        public Player getPlayer() {
            return player;
        }

        public Block getBlock() {
            return block;
        }

        public Location getLocation() {
            return location;
        }
    }

    // ---------- fakes ----------

    static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == float.class) {
            return 0f;
        }
        return null;
    }

    static World fakeWorld(String name) {
        UUID id = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(
                B243c3HoppletAdjacencyBookshelfTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getUID" -> id;
                    case "getBlockAt" -> args == null ? null : fakeBlock((int) args[0], (int) args[1], (int) args[2], name);
                    default -> defaultValue(method.getReturnType());
                });
    }

    static Block fakeBlock(int x, int y, int z, String worldName) {
        Location loc = new Location(fakeWorld(worldName), x, y, z);
        return (Block) Proxy.newProxyInstance(
                B243c3HoppletAdjacencyBookshelfTest.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> Material.CHEST;
                    case "getLocation" -> loc;
                    case "getWorld" -> loc.getWorld();
                    case "getX" -> x;
                    case "getY" -> y;
                    case "getZ" -> z;
                    default -> defaultValue(method.getReturnType());
                });
    }

    static Location fakeLocation(String worldName) {
        return new Location(fakeWorld(worldName), 10, 64, 10);
    }

    static final class FakePlayerState {
        boolean op;
        final Location location;
        final List<String> messages = new ArrayList<>();

        FakePlayerState(Location location) {
            this.location = location;
        }

        Player asPlayer() {
            UUID id = UUID.randomUUID();
            return (Player) Proxy.newProxyInstance(
                    B243c3HoppletAdjacencyBookshelfTest.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "isOp" -> op;
                        case "getLocation" -> location;
                        case "getWorld" -> location == null ? null : location.getWorld();
                        case "hasPermission" -> false;
                        case "sendMessage" -> {
                            if (args != null && args.length > 0 && args[0] instanceof String text) {
                                messages.add(text);
                            }
                            yield null;
                        }
                        default -> defaultValue(method.getReturnType());
                    });
        }
    }

    static B243c3ProtectionLookup lookupReturning(Verdict verdict) {
        return new B243c3ProtectionLookup(
                new B243c3ProtectionLookup.SpiBackend() {
                    @Override
                    public boolean actionRestricted(UUID playerId, UUID worldId) {
                        return false;
                    }

                    @Override
                    public Verdict blockVerdict(
                            UUID worldId, int x, int y, int z, Block block, UUID actorId, boolean signShopAdmin) {
                        return verdict;
                    }
                },
                () -> null);
    }

    // ---------- Hopplet pure ----------

    @Test
    void filterLengthBoundary256Allowed257Refused() {
        assertEquals(256, B243c3HoppletBookshelfGuard.MAX_FILTER_LENGTH);
        assertFalse(B243c3HoppletBookshelfGuard.exceedsFilterLimit(null));
        assertFalse(B243c3HoppletBookshelfGuard.exceedsFilterLimit(""));
        assertFalse(B243c3HoppletBookshelfGuard.exceedsFilterLimit("x".repeat(255)));
        assertFalse(B243c3HoppletBookshelfGuard.exceedsFilterLimit("x".repeat(256)));
        assertTrue(B243c3HoppletBookshelfGuard.exceedsFilterLimit("x".repeat(257)));
        assertTrue(B243c3HoppletBookshelfGuard.exceedsFilterLimit(new char[300]));
        assertFalse(B243c3HoppletBookshelfGuard.decideFilterEditCancelled("x".repeat(256), false));
        assertTrue(B243c3HoppletBookshelfGuard.decideFilterEditCancelled("x".repeat(257), false));
        assertTrue(B243c3HoppletBookshelfGuard.decideFilterEditCancelled("minecraft:stone", true));
    }

    @Test
    void hoppletDynamicEventHonoursLengthAndProtectedArea() {
        Location loc = fakeLocation("world");
        FakePlayerState state = new FakePlayerState(loc);
        Player player = state.asPlayer();
        B243c3HoppletBookshelfGuard guard = new B243c3HoppletBookshelfGuard(lookupReturning(Verdict.UNOWNED));

        DummyFilterEvent ok = new DummyFilterEvent(player, loc, "x".repeat(256));
        guard.handlePreFilterEdit(ok);
        assertFalse(ok.isCancelled());

        DummyFilterEvent tooLong = new DummyFilterEvent(player, loc, "x".repeat(257));
        guard.handlePreFilterEdit(tooLong);
        assertTrue(tooLong.isCancelled());

        Location arena = fakeLocation("fugu_raid");
        DummyFilterEvent arenaEdit = new DummyFilterEvent(player, arena, "short");
        guard.handlePreFilterEdit(arenaEdit);
        assertTrue(arenaEdit.isCancelled(), "arena filter edits are refused");
    }

    // ---------- adjacency pure ----------

    @Test
    void guardedPlaceMaterialsAndNeighbourCoordinates() {
        assertTrue(B243c3AdjacencyGuard.isGuardedPlaceMaterial(Material.HOPPER));
        assertTrue(B243c3AdjacencyGuard.isGuardedPlaceMaterial(Material.DROPPER));
        assertTrue(B243c3AdjacencyGuard.isGuardedPlaceMaterial(Material.RAIL));
        assertTrue(B243c3AdjacencyGuard.isGuardedPlaceMaterial(Material.POWERED_RAIL));
        assertTrue(B243c3AdjacencyGuard.isGuardedPlaceMaterial(Material.DETECTOR_RAIL));
        assertTrue(B243c3AdjacencyGuard.isGuardedPlaceMaterial(Material.ACTIVATOR_RAIL));
        assertFalse(B243c3AdjacencyGuard.isGuardedPlaceMaterial(Material.CHEST));
        assertFalse(B243c3AdjacencyGuard.isGuardedPlaceMaterial(Material.STONE));
        assertFalse(B243c3AdjacencyGuard.isGuardedPlaceMaterial(Material.SPAWNER));
        assertFalse(B243c3AdjacencyGuard.isGuardedPlaceMaterial(null));

        List<int[]> neighbours = B243c3AdjacencyGuard.selfAndNeighbours(10, 64, 10);
        assertEquals(7, neighbours.size());
        assertTrue(neighbours.stream().anyMatch(c -> c[0] == 10 && c[1] == 64 && c[2] == 10));
        assertTrue(neighbours.stream().anyMatch(c -> c[0] == 10 && c[1] == 65 && c[2] == 10));
        assertTrue(neighbours.stream().anyMatch(c -> c[0] == 10 && c[1] == 63 && c[2] == 10));
        assertTrue(neighbours.stream().anyMatch(c -> c[0] == 11 && c[1] == 64 && c[2] == 10));
        assertTrue(neighbours.stream().anyMatch(c -> c[0] == 9 && c[1] == 64 && c[2] == 10));
        assertTrue(neighbours.stream().anyMatch(c -> c[0] == 10 && c[1] == 64 && c[2] == 11));
        assertTrue(neighbours.stream().anyMatch(c -> c[0] == 10 && c[1] == 64 && c[2] == 9));

        List<int[]> minecartCoords = B243c3AdjacencyGuard.minecartCheckCoords(10, 64, 10);
        assertEquals(2, minecartCoords.size());
        assertTrue(minecartCoords.stream().anyMatch(c -> c[0] == 10 && c[1] == 64 && c[2] == 10));
        assertTrue(minecartCoords.stream().anyMatch(c -> c[0] == 10 && c[1] == 65 && c[2] == 10));

        assertTrue(B243c3AdjacencyGuard.isRailMaterial(Material.RAIL));
        assertTrue(B243c3AdjacencyGuard.isRailMaterial(Material.POWERED_RAIL));
        assertFalse(B243c3AdjacencyGuard.isRailMaterial(Material.STONE));
    }

    @Test
    void anyBlockingVerdictsIncludeOtherSystemUnknownArenaButNotSelf() {
        assertFalse(B243c3AdjacencyGuard.anyBlocking(List.of()));
        assertFalse(B243c3AdjacencyGuard.anyBlocking(null));
        assertFalse(B243c3AdjacencyGuard.anyBlocking(List.of(Verdict.UNOWNED, Verdict.OWNED_BY_SELF)));
        assertTrue(B243c3AdjacencyGuard.anyBlocking(List.of(Verdict.UNOWNED, Verdict.OWNED_BY_OTHER)));
        assertTrue(B243c3AdjacencyGuard.anyBlocking(List.of(Verdict.OWNED_BY_SYSTEM)));
        assertTrue(B243c3AdjacencyGuard.anyBlocking(List.of(Verdict.UNKNOWN)));
        assertTrue(B243c3AdjacencyGuard.anyBlocking(List.of(Verdict.PROTECTED_ARENA_WORLD)));
        assertTrue(B243c3AdjacencyGuard.anyBlocking(List.of(Verdict.ACTION_RESTRICTED)));
    }

    // ---------- adjacency live (BlockPlaceEvent; ItemStack construction needs a live server) ----------

    static Block fakeTypedBlock(Location loc, Material type) {
        return (Block) Proxy.newProxyInstance(
                B243c3HoppletAdjacencyBookshelfTest.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> type;
                    case "getLocation" -> loc;
                    case "getWorld" -> loc.getWorld();
                    case "getX" -> loc.getBlockX();
                    case "getY" -> loc.getBlockY();
                    case "getZ" -> loc.getBlockZ();
                    default -> defaultValue(method.getReturnType());
                });
    }

    static org.bukkit.block.BlockState fakeBlockState(Material type) {
        return (org.bukkit.block.BlockState) Proxy.newProxyInstance(
                B243c3HoppletAdjacencyBookshelfTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.block.BlockState.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> type;
                    default -> defaultValue(method.getReturnType());
                });
    }

    @Test
    void hopperPlacementNextToProtectedChestIsRefusedOwnChestAllowed() {
        Location loc = fakeLocation("world");
        Block placed = fakeTypedBlock(loc, Material.HOPPER);
        Block against = fakeTypedBlock(loc, Material.STONE);

        FakePlayerState nonOp = new FakePlayerState(loc);
        org.bukkit.event.block.BlockPlaceEvent refused = new org.bukkit.event.block.BlockPlaceEvent(
                placed, fakeBlockState(Material.AIR), against, null, nonOp.asPlayer(), true);
        new B243c3AdjacencyGuard(lookupReturning(Verdict.OWNED_BY_OTHER)).onBlockPlace(refused);
        assertTrue(refused.isCancelled(), "hopper next to someone else's protected chest is refused");
        assertEquals(List.of(B243c3AdjacencyGuard.MSG_ADJACENT_PROTECTED), nonOp.messages);

        FakePlayerState selfState = new FakePlayerState(loc);
        org.bukkit.event.block.BlockPlaceEvent allowed = new org.bukkit.event.block.BlockPlaceEvent(
                placed, fakeBlockState(Material.AIR), against, null, selfState.asPlayer(), true);
        new B243c3AdjacencyGuard(lookupReturning(Verdict.OWNED_BY_SELF)).onBlockPlace(allowed);
        assertFalse(allowed.isCancelled(), "own SignShop chest neighbour placement stays allowed");

        FakePlayerState opState = new FakePlayerState(loc);
        opState.op = true;
        org.bukkit.event.block.BlockPlaceEvent opEvent = new org.bukkit.event.block.BlockPlaceEvent(
                placed, fakeBlockState(Material.AIR), against, null, opState.asPlayer(), true);
        new B243c3AdjacencyGuard(lookupReturning(Verdict.OWNED_BY_OTHER)).onBlockPlace(opEvent);
        assertFalse(opEvent.isCancelled(), "adjacency guard is non-OP only");

        FakePlayerState plainState = new FakePlayerState(loc);
        org.bukkit.event.block.BlockPlaceEvent plainEvent = new org.bukkit.event.block.BlockPlaceEvent(
                placed, fakeBlockState(Material.AIR), against, null, plainState.asPlayer(), true);
        new B243c3AdjacencyGuard(lookupReturning(Verdict.UNOWNED)).onBlockPlace(plainEvent);
        assertFalse(plainEvent.isCancelled(), "unowned neighbours never block");
    }

    // ---------- Bookshelf ----------

    @Test
    void bookshelfOpenBlockedInProtectedAreaAllowedElsewhere() {
        Location loc = fakeLocation("world");
        FakePlayerState state = new FakePlayerState(loc);
        Player player = state.asPlayer();
        Block block = fakeBlock(10, 64, 10, "world");

        DummyBookshelfEvent ok = new DummyBookshelfEvent(player, block, loc);
        new B243c3HoppletBookshelfGuard(lookupReturning(Verdict.UNOWNED)).handlePlayerOpenBookshelf(ok);
        assertFalse(ok.isCancelled());

        DummyBookshelfEvent otherOwned = new DummyBookshelfEvent(player, block, loc);
        new B243c3HoppletBookshelfGuard(lookupReturning(Verdict.OWNED_BY_OTHER)).handlePlayerOpenBookshelf(otherOwned);
        assertTrue(otherOwned.isCancelled());

        Location arena = fakeLocation("fugu_hunt_arena");
        FakePlayerState opState = new FakePlayerState(arena);
        opState.op = true;
        DummyBookshelfEvent arenaOpen = new DummyBookshelfEvent(opState.asPlayer(), block, arena);
        new B243c3HoppletBookshelfGuard(lookupReturning(Verdict.UNOWNED)).handlePlayerOpenBookshelf(arenaOpen);
        assertTrue(arenaOpen.isCancelled(), "arena bookshelf opening is refused even for OP");

        assertFalse(B243c3HoppletBookshelfGuard.decideBookshelfOpenCancelled(false));
        assertTrue(B243c3HoppletBookshelfGuard.decideBookshelfOpenCancelled(true));
    }

    @Test
    void railMaterialSetIsExactlyTheFourRailTypes() {
        Set<Material> rails = Set.of(
                Material.RAIL, Material.POWERED_RAIL, Material.DETECTOR_RAIL, Material.ACTIVATOR_RAIL);
        for (Material rail : rails) {
            assertTrue(B243c3AdjacencyGuard.isRailMaterial(rail), rail.name());
        }
        assertEquals(4, rails.size());
    }
}
