package dev.fugu.qol.feature.b243ce2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

/** BigDoors guard: user-node grants, 128/512 caps, protected-region door cancellation. */
class B243ce2BigDoorsGuardTest {

    // ---------- fakes ----------

    static Object defaultValue(Class<?> type) {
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

    static String coordKey(String worldName, int x, int y, int z) {
        return worldName + ":" + x + "," + y + "," + z;
    }

    static final class FakeClassifier implements B243ce2FacilityProbe.Classifier {
        final Map<String, Verdict> byCoord = new HashMap<>();
        Verdict defaultVerdict = Verdict.UNOWNED;

        FakeClassifier at(String worldName, int x, int y, int z, Verdict verdict) {
            byCoord.put(coordKey(worldName, x, y, z), verdict);
            return this;
        }

        @Override
        public Verdict classify(Location location, Player actor) {
            if (location == null || location.getWorld() == null) {
                return Verdict.UNKNOWN;
            }
            String worldName = location.getWorld().getName();
            if (B243ce2FacilityProbe.isArenaWorldName(worldName)) {
                return Verdict.PROTECTED_ARENA_WORLD;
            }
            return byCoord.getOrDefault(
                    coordKey(worldName, location.getBlockX(), location.getBlockY(), location.getBlockZ()),
                    defaultVerdict);
        }

        @Override
        public boolean isPlayerActionRestricted(Player player) {
            return false;
        }

        @Override
        public boolean isWorldGuardBuildDenied(Player player, Location location) {
            return false;
        }
    }

    static final class FakeWorldState {
        final String name;
        final UUID id = UUID.randomUUID();
        final Map<String, Block> blocks = new HashMap<>();
        World proxy;

        FakeWorldState(String name) {
            this.name = name;
        }

        World asWorld() {
            if (proxy == null) {
                proxy = (World) Proxy.newProxyInstance(
                        B243ce2BigDoorsGuardTest.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (p, method, args) -> switch (method.getName()) {
                            case "getName" -> name;
                            case "getUID" -> id;
                            case "getBlockAt" -> {
                                int bx;
                                int by;
                                int bz;
                                if (args != null && args.length == 1 && args[0] instanceof Location loc) {
                                    bx = loc.getBlockX();
                                    by = loc.getBlockY();
                                    bz = loc.getBlockZ();
                                } else {
                                    bx = ((Number) args[0]).intValue();
                                    by = ((Number) args[1]).intValue();
                                    bz = ((Number) args[2]).intValue();
                                }
                                yield blocks.get(coordKey(name, bx, by, bz));
                            }
                            case "hashCode" -> System.identityHashCode(p);
                            case "equals" -> p == args[0];
                            default -> defaultValue(method.getReturnType());
                        });
            }
            return proxy;
        }

        Block addBlock(int x, int y, int z, Material type) {
            Block block = fakeBlock(this, x, y, z, type);
            blocks.put(coordKey(name, x, y, z), block);
            return block;
        }
    }

    static Block fakeBlock(FakeWorldState state, int x, int y, int z, Material type) {
        return (Block) Proxy.newProxyInstance(
                B243ce2BigDoorsGuardTest.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getX" -> x;
                    case "getY" -> y;
                    case "getZ" -> z;
                    case "getType" -> type;
                    case "getWorld" -> state.asWorld();
                    case "getLocation" -> new Location(state.asWorld(), x, y, z);
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static final class FakePlayerState {
        final UUID id = UUID.randomUUID();
        Location location;

        Player asPlayer() {
            return (Player) Proxy.newProxyInstance(
                    B243ce2BigDoorsGuardTest.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getName" -> "fugubot1";
                        case "getLocation" -> location;
                        case "getWorld" -> location == null ? null : location.getWorld();
                        case "isOnline" -> true;
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> defaultValue(method.getReturnType());
                    });
        }
    }

    public static final class FakeDoor {
        World world;
        int blockCount;
        Object minimum;
        Object maximum;
        Object engine;
        Object powerBlockLoc;

        public World getWorld() {
            return world;
        }

        public int getBlockCount() {
            return blockCount;
        }

        public Object getMinimum() {
            return minimum;
        }

        public Object getMaximum() {
            return maximum;
        }

        public Object getEngine() {
            return engine;
        }

        public Object getPowerBlockLoc() {
            return powerBlockLoc;
        }
    }

    public static final class FakeToggleEvent {
        final Object door;
        boolean cancelled;

        public FakeToggleEvent(Object door) {
            this.door = door;
        }

        public Object getDoor() {
            return door;
        }

        public void setCancelled(boolean cancel) {
            this.cancelled = cancel;
        }

        public boolean isCancelled() {
            return cancelled;
        }
    }

    static final class FakeHandle implements B243ce2TransientPermMask.AttachmentHandle {
        final Map<String, Boolean> permissions = new LinkedHashMap<>();
        boolean removed;

        @Override
        public void setPermission(String node, boolean value) {
            permissions.put(node, value);
        }

        @Override
        public void remove() {
            removed = true;
        }
    }

    static final class FakeFactory implements B243ce2TransientPermMask.AttachmentFactory {
        final List<FakeHandle> handles = new ArrayList<>();

        @Override
        public B243ce2TransientPermMask.AttachmentHandle attach(Player player) {
            FakeHandle handle = new FakeHandle();
            handles.add(handle);
            return handle;
        }
    }

    static final class Fixture {
        final FakeWorldState worldState = new FakeWorldState("world");
        final FakeClassifier classifier = new FakeClassifier();
        final B243ce2FacilityProbe probe = new B243ce2FacilityProbe(classifier, () -> null);
        final FakeFactory factory = new FakeFactory();
        final B243ce2TransientPermMask mask = new B243ce2TransientPermMask(factory);
        boolean enabled = true;
        final B243ce2BigDoorsGuard guard =
                new B243ce2BigDoorsGuard(probe, mask, () -> enabled);

        FakeDoor validDoor() {
            World world = worldState.asWorld();
            worldState.addBlock(0, 64, 0, Material.STONE);
            worldState.addBlock(1, 64, 0, Material.STONE);
            FakeDoor door = new FakeDoor();
            door.world = world;
            door.blockCount = 2;
            door.minimum = new Location(world, 0, 64, 0);
            door.maximum = new Location(world, 1, 64, 0);
            door.engine = worldState.addBlock(5, 64, 5, Material.STONE);
            door.powerBlockLoc = worldState.addBlock(6, 64, 6, Material.STONE);
            return door;
        }
    }

    // ---------- pure rules ----------

    @Test
    void userPermissionSetIsExactAndNeverAdmin() {
        assertEquals(22, B243ce2BigDoorsGuard.USER_PERMISSIONS.size());
        for (String node : B243ce2BigDoorsGuard.USER_PERMISSIONS) {
            assertTrue(node.startsWith("bigdoors.user."), node);
            assertFalse(node.contains("admin"), node);
            assertFalse(node.startsWith("bigdoorsdebug"), node);
        }
        assertEquals(Set.of(
                "bigdoors.user.base",
                "bigdoors.user.gui",
                "bigdoors.user.createdoor.bigdoor",
                "bigdoors.user.createdoor.drawbridge",
                "bigdoors.user.createdoor.portcullis",
                "bigdoors.user.createdoor.slidingdoor",
                "bigdoors.user.toggledoor",
                "bigdoors.user.toggle",
                "bigdoors.user.deletedoor",
                "bigdoors.user.delete",
                "bigdoors.user.doorinfo",
                "bigdoors.user.info",
                "bigdoors.user.listdoors",
                "bigdoors.user.inspectpowerblock",
                "bigdoors.user.relocatepowerblock",
                "bigdoors.user.setautoclosetime",
                "bigdoors.user.setclosetime",
                "bigdoors.user.setblockstomove",
                "bigdoors.user.lock",
                "bigdoors.user.addowner",
                "bigdoors.user.removeowner",
                "bigdoors.user.receivenotifications"),
                Set.copyOf(B243ce2BigDoorsGuard.USER_PERMISSIONS));
    }

    @Test
    void blockAndVolumeCapBoundaries() {
        assertFalse(B243ce2BigDoorsGuard.exceedsBlockCap(128));
        assertTrue(B243ce2BigDoorsGuard.exceedsBlockCap(129));

        assertEquals(512L, B243ce2BigDoorsGuard.volumeOf(new int[] {0, 0, 0}, new int[] {7, 7, 7}));
        assertFalse(B243ce2BigDoorsGuard.exceedsVolumeCap(new int[] {0, 0, 0}, new int[] {7, 7, 7}));
        assertEquals(513L, B243ce2BigDoorsGuard.volumeOf(new int[] {0, 0, 0}, new int[] {512, 0, 0}));
        assertTrue(B243ce2BigDoorsGuard.exceedsVolumeCap(new int[] {0, 0, 0}, new int[] {512, 0, 0}));
        assertTrue(B243ce2BigDoorsGuard.exceedsVolumeCap(null, new int[] {0, 0, 0}));
        // Reversed corners still measure the same box.
        assertEquals(8L, B243ce2BigDoorsGuard.volumeOf(new int[] {1, 1, 1}, new int[] {0, 0, 0}));

        assertTrue(B243ce2BigDoorsGuard.isBigDoorsCommandLabel("bigdoor"));
        assertTrue(B243ce2BigDoorsGuard.isBigDoorsCommandLabel("bigdoors"));
        assertTrue(B243ce2BigDoorsGuard.isBigDoorsCommandLabel("bd"));
        assertTrue(B243ce2BigDoorsGuard.isBigDoorsCommandLabel("bigdoors:bigdoor"));
        assertFalse(B243ce2BigDoorsGuard.isBigDoorsCommandLabel("menu"));
        assertFalse(B243ce2BigDoorsGuard.isBigDoorsCommandLabel("bigdoors:unknown"));
        assertFalse(B243ce2BigDoorsGuard.isBigDoorsCommandLabel(null));
    }

    @Test
    void coordsOfHandlesLocationBlockVectorAndNull() {
        Fixture fixture = new Fixture();
        World world = fixture.worldState.asWorld();
        Block block = fixture.worldState.addBlock(3, 64, -2, Material.STONE);
        assertEquals(3, B243ce2BigDoorsGuard.coordsOf(new Location(world, 3, 64, -2))[0]);
        assertEquals(64, B243ce2BigDoorsGuard.coordsOf(block)[1]);
        assertEquals(-2, B243ce2BigDoorsGuard.coordsOf(block)[2]);
        assertEquals(1, B243ce2BigDoorsGuard.coordsOf(new Vector(1, 2, 3))[0]);
        assertEquals(3, B243ce2BigDoorsGuard.coordsOf(new Vector(1, 2, 3))[2]);
        assertTrue(B243ce2BigDoorsGuard.coordsOf(null) == null);
        assertTrue(B243ce2BigDoorsGuard.coordsOf(new Object()) == null);
    }

    // ---------- door verdict ----------

    @Test
    void validDoorPassesAndOversizedOrArenaDoorsCancel() {
        Fixture fixture = new Fixture();
        FakeDoor door = fixture.validDoor();
        assertFalse(fixture.guard.shouldCancelDoor(door));

        door.blockCount = 128;
        assertFalse(fixture.guard.shouldCancelDoor(door), "128 blocks is exactly at the cap");
        door.blockCount = 129;
        assertTrue(fixture.guard.shouldCancelDoor(door), "129 blocks exceeds the cap");
        door.blockCount = 2;

        FakeDoor huge = fixture.validDoor();
        huge.maximum = new Location(fixture.worldState.asWorld(), 20, 84, 20);
        assertTrue(fixture.guard.shouldCancelDoor(huge), "volume over 512");

        FakeDoor missingMin = fixture.validDoor();
        missingMin.minimum = null;
        assertTrue(fixture.guard.shouldCancelDoor(missingMin), "unreadable corners fail closed");

        FakeDoor missingEngine = fixture.validDoor();
        missingEngine.engine = null;
        assertTrue(fixture.guard.shouldCancelDoor(missingEngine), "unreadable engine fails closed");

        assertTrue(fixture.guard.shouldCancelDoor(null));

        FakeWorldState arenaState = new FakeWorldState("fugu_raid");
        FakeDoor arenaDoor = new FakeDoor();
        arenaDoor.world = arenaState.asWorld();
        arenaDoor.blockCount = 1;
        arenaDoor.minimum = new Location(arenaState.asWorld(), 0, 64, 0);
        arenaDoor.maximum = new Location(arenaState.asWorld(), 0, 64, 0);
        assertTrue(fixture.guard.shouldCancelDoor(arenaDoor), "arena worlds always cancel");
    }

    @Test
    void protectedRegionEngineAndPowerBlocksCancelDoor() {
        Fixture fixture = new Fixture();
        FakeDoor door = fixture.validDoor();
        fixture.classifier.at("world", 1, 64, 0, Verdict.OWNED_BY_SYSTEM);
        assertTrue(fixture.guard.shouldCancelDoor(door), "protected block inside the door region");

        Fixture fixture2 = new Fixture();
        FakeDoor engineDoor = fixture2.validDoor();
        fixture2.classifier.at("world", 5, 64, 5, Verdict.OWNED_BY_OTHER);
        assertTrue(fixture2.guard.shouldCancelDoor(engineDoor), "protected engine block");

        Fixture fixture3 = new Fixture();
        FakeDoor powerDoor = fixture3.validDoor();
        fixture3.classifier.at("world", 6, 64, 6, Verdict.OWNED_BY_SELF);
        assertTrue(fixture3.guard.shouldCancelDoor(powerDoor), "protected power block");
    }

    @Test
    void togglePrepareHandlerCancelsEventOnlyWhenDoorIsBlocked() {
        Fixture fixture = new Fixture();
        FakeToggleEvent okEvent = new FakeToggleEvent(fixture.validDoor());
        assertFalse(fixture.guard.handleDoorTogglePrepare(okEvent));
        assertFalse(okEvent.isCancelled());

        FakeDoor bad = fixture.validDoor();
        bad.blockCount = 500;
        FakeToggleEvent badEvent = new FakeToggleEvent(bad);
        assertTrue(fixture.guard.handleDoorTogglePrepare(badEvent));
        assertTrue(badEvent.isCancelled());

        FakeToggleEvent nullDoorEvent = new FakeToggleEvent(null);
        assertTrue(fixture.guard.handleDoorTogglePrepare(nullDoorEvent));
        assertTrue(nullDoorEvent.isCancelled());
    }

    // ---------- session grants ----------

    @Test
    void grantsUserPermissionsOnlyWhenBigDoorsEnabled() {
        Fixture fixture = new Fixture();
        FakePlayerState state = new FakePlayerState();
        state.location = new Location(fixture.worldState.asWorld(), 0, 64, 0);
        Player player = state.asPlayer();

        fixture.enabled = false;
        assertFalse(fixture.guard.grantUserPermissions(player));
        assertTrue(fixture.factory.handles.isEmpty());

        fixture.enabled = true;
        assertTrue(fixture.guard.grantUserPermissions(player));
        FakeHandle handle = fixture.factory.handles.get(0);
        assertEquals(B243ce2BigDoorsGuard.USER_PERMISSIONS.size(), handle.permissions.size());
        for (String node : B243ce2BigDoorsGuard.USER_PERMISSIONS) {
            assertEquals(Boolean.TRUE, handle.permissions.get(node), node);
        }

        fixture.guard.onPlayerQuit(new PlayerQuitEvent(player, Component.text("quit")));
        assertTrue(handle.removed);
    }

    @Test
    void joinGrantsAndCleanupReleases() {
        Fixture fixture = new Fixture();
        FakePlayerState state = new FakePlayerState();
        state.location = new Location(fixture.worldState.asWorld(), 0, 64, 0);
        Player player = state.asPlayer();

        fixture.guard.onPlayerJoin(new PlayerJoinEvent(player, Component.text("join")));
        assertEquals(1, fixture.factory.handles.size());
        assertEquals(
                B243ce2BigDoorsGuard.USER_PERMISSIONS.size(),
                fixture.factory.handles.get(0).permissions.size());

        fixture.guard.cleanup();
        assertTrue(fixture.factory.handles.get(0).removed);
        assertEquals(0, fixture.mask.size());
    }
}
