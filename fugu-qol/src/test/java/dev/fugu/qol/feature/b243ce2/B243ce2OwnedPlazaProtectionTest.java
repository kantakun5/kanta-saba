package dev.fugu.qol.feature.b243ce2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup;
import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.PlazaOwnershipState;
import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

/**
 * Owned adventure-plaza ({@code fugu_hub}) protection for the B-243c-e2 guards: only a
 * world whose UID the classifier proves owned is treated as a protected dedicated world.
 * A merely name-matched {@code fugu_hub} twin with another UID is never blocked.
 *
 * <p>The classifier fake mirrors the live {@code B243c3ProtectionLookup} contract
 * ({@code isProtectedDedicatedWorld} = arena name OR owned-plaza UID, and owned UIDs classify
 * as {@link Verdict#PROTECTED_ARENA_WORLD}); the lookup side itself is covered by
 * {@code B243c3ProtectionLookupTest}.
 */
class B243ce2OwnedPlazaProtectionTest {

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
        final Set<UUID> ownedPlazaWorlds = new LinkedHashSet<>();
        final Set<UUID> restricted = new LinkedHashSet<>();
        Verdict defaultVerdict = Verdict.UNOWNED;
        boolean worldGuardDenied;

        @Override
        public Verdict classify(Location location, Player actor) {
            if (location == null || location.getWorld() == null) {
                return Verdict.UNKNOWN;
            }
            if (isProtectedDedicatedWorld(location.getWorld())) {
                return Verdict.PROTECTED_ARENA_WORLD;
            }
            return defaultVerdict;
        }

        @Override
        public boolean isPlayerActionRestricted(Player player) {
            return player != null && restricted.contains(player.getUniqueId());
        }

        @Override
        public boolean isWorldGuardBuildDenied(Player player, Location location) {
            return worldGuardDenied;
        }

        @Override
        public boolean isProtectedDedicatedWorld(World world) {
            if (world == null) {
                return false;
            }
            if (B243ce2FacilityProbe.isArenaWorldName(B243ce2FacilityProbe.safeWorldName(world))) {
                return true;
            }
            UUID uid;
            try {
                uid = world.getUID();
            } catch (RuntimeException ex) {
                return false;
            }
            return uid != null && ownedPlazaWorlds.contains(uid);
        }
    }

    /** Minimal classifier with only the original three methods (inherits the default rule). */
    static final class MinimalClassifier implements B243ce2FacilityProbe.Classifier {
        @Override
        public Verdict classify(Location location, Player actor) {
            return Verdict.UNOWNED;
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

    static B243ce2FacilityProbe.Classifier throwingClassifier(boolean linkage) {
        return new B243ce2FacilityProbe.Classifier() {
            @Override
            public Verdict classify(Location location, Player actor) {
                return Verdict.UNOWNED;
            }

            @Override
            public boolean isPlayerActionRestricted(Player player) {
                return false;
            }

            @Override
            public boolean isWorldGuardBuildDenied(Player player, Location location) {
                return false;
            }

            @Override
            public boolean isProtectedDedicatedWorld(World world) {
                if (linkage) {
                    throw new LinkageError("plaza spi missing");
                }
                throw new IllegalStateException("plaza backend boom");
            }
        };
    }

    /**
     * Mutable {@code SpiBackend} handler backed by a dynamic proxy: the backend interface and the
     * lookup constructor are package-private in {@code b243c3}, so the real-delegation test
     * (P3-4) reaches them reflectively from this package.
     */
    static final class MutablePlazaBackendHandler implements java.lang.reflect.InvocationHandler {
        final Set<UUID> owned = new LinkedHashSet<>();
        boolean throwing;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("isOwnedPlazaWorld".equals(name)) {
                return ownedAnswer(args);
            }
            if ("queryPlazaWorld".equals(name)) {
                return ownedAnswer(args)
                        ? PlazaOwnershipState.OWNED
                        : PlazaOwnershipState.UNOWNED;
            }
            if ("actionRestricted".equals(name)) {
                return false;
            }
            if ("blockVerdict".equals(name)) {
                return Verdict.UNOWNED;
            }
            return defaultValue(method.getReturnType());
        }

        private boolean ownedAnswer(Object[] args) {
            if (throwing) {
                throw new IllegalStateException("plaza spi stopped");
            }
            UUID id = args != null && args.length > 0 && args[0] instanceof UUID uuid ? uuid : null;
            return id != null && owned.contains(id);
        }
    }

    /** Builds a real {@link B243c3ProtectionLookup} over the given mutable backend handler. */
    static B243c3ProtectionLookup realLookup(MutablePlazaBackendHandler handler) throws Exception {
        Class<?> backendType = Class.forName("dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup$SpiBackend");
        Object backend = Proxy.newProxyInstance(
                B243ce2OwnedPlazaProtectionTest.class.getClassLoader(),
                new Class<?>[] {backendType},
                handler);
        Constructor<B243c3ProtectionLookup> ctor =
                B243c3ProtectionLookup.class.getDeclaredConstructor(backendType, Supplier.class);
        ctor.setAccessible(true);
        return ctor.newInstance(backend, (Supplier<org.bukkit.plugin.PluginManager>) () -> null);
    }

    static final class FakeWorldState {
        final String name;
        final UUID id;
        final Map<String, Block> blocks = new HashMap<>();
        boolean allChunksLoaded;
        World proxy;

        FakeWorldState(String name) {
            this(name, UUID.randomUUID());
        }

        FakeWorldState(String name, UUID id) {
            this.name = name;
            this.id = id;
        }

        World asWorld() {
            if (proxy == null) {
                proxy = (World) Proxy.newProxyInstance(
                        B243ce2OwnedPlazaProtectionTest.class.getClassLoader(),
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
                            case "isChunkLoaded" -> allChunksLoaded;
                            case "hashCode" -> System.identityHashCode(p);
                            case "equals" -> p == args[0];
                            default -> defaultValue(method.getReturnType());
                        });
            }
            return proxy;
        }

        Block addBlock(int x, int y, int z, Material type) {
            Block block = fakeBlock(asWorld(), x, y, z, type);
            blocks.put(coordKey(name, x, y, z), block);
            return block;
        }
    }

    static Block fakeBlock(World world, int x, int y, int z, Material type) {
        return (Block) Proxy.newProxyInstance(
                B243ce2OwnedPlazaProtectionTest.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getX" -> x;
                    case "getY" -> y;
                    case "getZ" -> z;
                    case "getType" -> type;
                    case "getWorld" -> world;
                    case "getLocation" -> new Location(world, x, y, z);
                    case "getRelative" -> null;
                    case "getBlockData" -> null;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static Container fakeBlockStateHolder(Block block) {
        return (Container) Proxy.newProxyInstance(
                B243ce2OwnedPlazaProtectionTest.class.getClassLoader(),
                new Class<?>[] {Container.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getBlock" -> block;
                    case "getType" -> block.getType();
                    case "getLocation" -> block.getLocation();
                    case "getX" -> block.getX();
                    case "getY" -> block.getY();
                    case "getZ" -> block.getZ();
                    case "getWorld" -> block.getWorld();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static final class CustomHolder implements InventoryHolder {
        @Override
        public Inventory getInventory() {
            return null;
        }
    }

    static Inventory fakeInventory(InventoryHolder holder, int size) {
        return (Inventory) Proxy.newProxyInstance(
                B243ce2OwnedPlazaProtectionTest.class.getClassLoader(),
                new Class<?>[] {Inventory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHolder" -> holder;
                    // Null type: never touch InventoryType enum constants in headless tests.
                    case "getType" -> null;
                    case "getSize" -> size;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static InventoryView fakeView(Player player, Inventory top, Inventory bottom) {
        return (InventoryView) Proxy.newProxyInstance(
                B243ce2OwnedPlazaProtectionTest.class.getClassLoader(),
                new Class<?>[] {InventoryView.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getTopInventory" -> top;
                    case "getBottomInventory" -> bottom;
                    case "getPlayer" -> player;
                    case "getInventory" -> {
                        int raw = ((Number) args[0]).intValue();
                        yield raw < top.getSize() ? top : bottom;
                    }
                    case "convertSlot" -> {
                        int raw = ((Number) args[0]).intValue();
                        yield raw < top.getSize() ? raw : raw - top.getSize();
                    }
                    case "countSlots" -> top.getSize() + bottom.getSize();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static final class FakePlayerState {
        final UUID id = UUID.randomUUID();
        boolean op;
        boolean sneaking;
        Location location;
        Block targetBlock;
        final Set<String> permissions = new LinkedHashSet<>();
        final List<String> messages = new java.util.ArrayList<>();

        Player asPlayer() {
            return (Player) Proxy.newProxyInstance(
                    B243ce2OwnedPlazaProtectionTest.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getName" -> "fugubot1";
                        case "getType" -> EntityType.PLAYER;
                        case "isOp" -> op;
                        case "isSneaking" -> sneaking;
                        case "getLocation" -> location;
                        case "getWorld" -> location == null ? null : location.getWorld();
                        case "isOnline" -> true;
                        case "hasPermission" -> args != null && args.length > 0
                                && permissions.contains(String.valueOf(args[0]));
                        case "getTargetBlockExact" -> targetBlock;
                        case "sendMessage" -> {
                            if (args != null && args.length > 0 && args[0] instanceof String text) {
                                messages.add(text);
                            }
                            yield null;
                        }
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> defaultValue(method.getReturnType());
                    });
        }
    }

    static Entity fakeLivingEntity(EntityType type, Location location) {
        UUID id = UUID.randomUUID();
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                B243ce2OwnedPlazaProtectionTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKeys" -> Set.of();
                    case "get" -> null;
                    case "has" -> false;
                    default -> defaultValue(method.getReturnType());
                });
        return (Entity) Proxy.newProxyInstance(
                B243ce2OwnedPlazaProtectionTest.class.getClassLoader(),
                new Class<?>[] {LivingEntity.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getType" -> type;
                    case "getLocation" -> location;
                    case "getWorld" -> location == null ? null : location.getWorld();
                    case "getPersistentDataContainer" -> pdc;
                    case "getScoreboardTags" -> Set.of();
                    case "isInvulnerable" -> false;
                    case "hasAI" -> true;
                    case "isValid" -> true;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static org.bukkit.damage.DamageSource fakeDamageSource() {
        return (org.bukkit.damage.DamageSource) Proxy.newProxyInstance(
                B243ce2OwnedPlazaProtectionTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.damage.DamageSource.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "FakeDamageSource";
                    default -> defaultValue(method.getReturnType());
                });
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
        final List<FakeHandle> handles = new java.util.ArrayList<>();

        @Override
        public B243ce2TransientPermMask.AttachmentHandle attach(Player player) {
            FakeHandle handle = new FakeHandle();
            handles.add(handle);
            return handle;
        }
    }

    static final class Fixture {
        final UUID ownedWorldId = UUID.randomUUID();
        final UUID unownedWorldId = UUID.randomUUID();
        final FakeWorldState ownedState = new FakeWorldState("fugu_hub", ownedWorldId);
        final FakeWorldState unownedState = new FakeWorldState("fugu_hub", unownedWorldId);
        final FakeClassifier classifier = new FakeClassifier();
        final B243ce2FacilityProbe probe;
        final FakeFactory carryFactory = new FakeFactory();
        final FakeFactory sorterFactory = new FakeFactory();
        final FakeFactory doorsFactory = new FakeFactory();
        boolean syntheticStack;
        final B243ce2SimpleCarryOnGuard carryGuard;
        final B243ce2ChestSorterGuard sorterGuard;
        final B243ce2BigDoorsGuard doorsGuard;

        Fixture() {
            classifier.ownedPlazaWorlds.add(ownedWorldId);
            probe = new B243ce2FacilityProbe(classifier, () -> null);
            carryGuard = new B243ce2SimpleCarryOnGuard(
                    probe, new B243ce2TransientPermMask(carryFactory), () -> syntheticStack);
            sorterGuard = new B243ce2ChestSorterGuard(
                    probe, new B243ce2TransientPermMask(sorterFactory));
            // BigDoors disabled in this fixture so the command handler creates no session handle.
            doorsGuard = new B243ce2BigDoorsGuard(
                    probe, new B243ce2TransientPermMask(doorsFactory), () -> false);
        }

        FakePlayerState playerIn(FakeWorldState state, boolean op, boolean sneaking) {
            FakePlayerState player = new FakePlayerState();
            player.op = op;
            player.sneaking = sneaking;
            player.location = new Location(state.asWorld(), 0, 64, 0);
            return player;
        }

        FakeDoor validDoor(FakeWorldState state) {
            World world = state.asWorld();
            state.addBlock(0, 64, 0, Material.STONE);
            state.addBlock(1, 64, 0, Material.STONE);
            FakeDoor door = new FakeDoor();
            door.world = world;
            door.blockCount = 2;
            door.minimum = new Location(world, 0, 64, 0);
            door.maximum = new Location(world, 1, 64, 0);
            door.engine = state.addBlock(5, 64, 5, Material.STONE);
            door.powerBlockLoc = state.addBlock(6, 64, 6, Material.STONE);
            return door;
        }

        Inventory worldContainer(Block block) {
            return fakeInventory(fakeBlockStateHolder(block), 27);
        }
    }

    // ---------- probe ----------

    @Test
    void ownedPlazaUidIsArenaWorldButUnownedNameTwinIsNot() {
        Fixture fixture = new Fixture();
        World owned = fixture.ownedState.asWorld();
        World unowned = fixture.unownedState.asWorld();

        assertFalse(B243ce2FacilityProbe.isArenaWorldName("fugu_hub"),
                "the plaza name alone must never be an arena name");
        assertTrue(fixture.probe.isArenaWorld(owned));
        assertFalse(fixture.probe.isArenaWorld(unowned));
        assertTrue(fixture.probe.isArenaWorld(new Location(owned, 0, 64, 0)));
        assertFalse(fixture.probe.isArenaWorld(new Location(unowned, 0, 64, 0)));
        assertFalse(fixture.probe.isArenaWorld((World) null));
        assertFalse(fixture.probe.isArenaWorld((Location) null));

        World arena = new FakeWorldState("fugu_raid").asWorld();
        assertTrue(fixture.probe.isArenaWorld(arena));
        assertTrue(fixture.probe.isArenaWorld(new Location(arena, 0, 64, 0)));

        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                fixture.probe.classify(new Location(owned, 0, 64, 0), null));
        assertEquals(
                Verdict.UNOWNED,
                fixture.probe.classify(new Location(unowned, 0, 64, 0), null));
    }

    @Test
    void carryBlockedEntityAndBlockCoverOwnedPlazaFarmStockAndPlayer() {
        Fixture fixture = new Fixture();
        Location ownedLoc = new Location(fixture.ownedState.asWorld(), 1, 64, 1);
        Location unownedLoc = new Location(fixture.unownedState.asWorld(), 1, 64, 1);
        Player op = fixture.playerIn(fixture.ownedState, true, false).asPlayer();

        for (EntityType type : List.of(EntityType.ALLAY, EntityType.AXOLOTL, EntityType.TROPICAL_FISH)) {
            assertTrue(fixture.probe.isCarryBlockedEntity(op, fakeLivingEntity(type, ownedLoc)), type.name());
            assertFalse(
                    fixture.probe.isCarryBlockedEntity(op, fakeLivingEntity(type, unownedLoc)), type.name());
        }

        FakePlayerState ownedTarget = fixture.playerIn(fixture.ownedState, false, false);
        assertTrue(fixture.probe.isCarryBlockedEntity(op, ownedTarget.asPlayer()),
                "carrying a player in the owned plaza is blocked");
        FakePlayerState unownedTarget = fixture.playerIn(fixture.unownedState, false, false);
        assertFalse(fixture.probe.isCarryBlockedEntity(op, unownedTarget.asPlayer()));

        for (Material material : List.of(Material.CHEST, Material.FURNACE, Material.STONE)) {
            Block ownedBlock = fixture.ownedState.addBlock(3, 64, 3, material);
            assertTrue(fixture.probe.isCarryOrDoorBlockedBlock(ownedBlock, op), material.name());
            Block unownedBlock = fixture.unownedState.addBlock(3, 64, 3, material);
            assertFalse(fixture.probe.isCarryOrDoorBlockedBlock(unownedBlock, op), material.name());
        }
    }

    @Test
    void classifierFailureFailsClosedAndDefaultClassifierKeepsArenaNameRule() {
        World normal = new FakeWorldState("world").asWorld();
        assertTrue(new B243ce2FacilityProbe(throwingClassifier(true), () -> null).isArenaWorld(normal),
                "LinkageError from the dedicated-world check fails closed");
        assertTrue(new B243ce2FacilityProbe(throwingClassifier(false), () -> null).isArenaWorld(normal),
                "RuntimeException from the dedicated-world check fails closed");

        B243ce2FacilityProbe minimal = new B243ce2FacilityProbe(new MinimalClassifier(), () -> null);
        assertTrue(minimal.isArenaWorld(new FakeWorldState("fugu_hunt_arena").asWorld()));
        assertFalse(minimal.isArenaWorld(normal));
        assertFalse(minimal.isArenaWorld(new FakeWorldState("fugu_hub").asWorld()),
                "the default classifier rule protects by arena name only, never by plaza name");
        assertFalse(new B243ce2FacilityProbe(new MinimalClassifier(), () -> null).isArenaWorld((World) null));
    }

    // ---------- BigDoors ----------

    @Test
    void bigDoorsCommandAndToggleBlockedOnlyInOwnedPlaza() {
        Fixture fixture = new Fixture();

        FakePlayerState ownedPlayer = fixture.playerIn(fixture.ownedState, false, false);
        PlayerCommandPreprocessEvent ownedCmd = new PlayerCommandPreprocessEvent(
                ownedPlayer.asPlayer(), "/bd create", Set.of(ownedPlayer.asPlayer()));
        fixture.doorsGuard.onPlayerCommand(ownedCmd);
        assertTrue(ownedCmd.isCancelled());
        assertEquals(List.of(B243ce2BigDoorsGuard.MSG_ARENA_DOOR), ownedPlayer.messages);

        FakePlayerState unownedPlayer = fixture.playerIn(fixture.unownedState, false, false);
        PlayerCommandPreprocessEvent unownedCmd = new PlayerCommandPreprocessEvent(
                unownedPlayer.asPlayer(), "/bd create", Set.of(unownedPlayer.asPlayer()));
        fixture.doorsGuard.onPlayerCommand(unownedCmd);
        assertFalse(unownedCmd.isCancelled());
        assertTrue(unownedPlayer.messages.isEmpty());
        assertTrue(fixture.doorsFactory.handles.isEmpty());

        FakeDoor ownedDoor = fixture.validDoor(fixture.ownedState);
        assertTrue(fixture.doorsGuard.shouldCancelDoor(ownedDoor));
        FakeToggleEvent ownedToggle = new FakeToggleEvent(ownedDoor);
        assertTrue(fixture.doorsGuard.handleDoorTogglePrepare(ownedToggle));
        assertTrue(ownedToggle.isCancelled());

        FakeDoor unownedDoor = fixture.validDoor(fixture.unownedState);
        assertFalse(fixture.doorsGuard.shouldCancelDoor(unownedDoor),
                "an otherwise valid door in an unowned name-twin world passes");
        FakeToggleEvent unownedToggle = new FakeToggleEvent(unownedDoor);
        assertFalse(fixture.doorsGuard.handleDoorTogglePrepare(unownedToggle));
        assertFalse(unownedToggle.isCancelled());
    }

    // ---------- SimpleCarryOn ----------

    @Test
    void simpleCarryOnMasksBlocksEntitiesAndPlayersInOwnedPlazaIncludingOpBypass() {
        // Block interact (OP + bypass holder): pickup blocks/spawners and bypass are masked.
        Fixture blockFixture = new Fixture();
        FakePlayerState opBlock = blockFixture.playerIn(blockFixture.ownedState, true, true);
        opBlock.permissions.add("simplecarryon.bypass");
        Block chest = blockFixture.ownedState.addBlock(0, 64, 0, Material.CHEST);
        PlayerInteractEvent blockEvent = new PlayerInteractEvent(
                opBlock.asPlayer(), Action.RIGHT_CLICK_BLOCK, null, chest, BlockFace.NORTH, EquipmentSlot.HAND);
        blockFixture.carryGuard.onPlayerInteractBlockMask(blockEvent);
        assertEquals(1, blockFixture.carryFactory.handles.size());
        assertEquals(
                Map.of(
                        "simplecarryon.pickup.blocks", false,
                        "simplecarryon.pickup.spawners", false,
                        "simplecarryon.bypass", false),
                blockFixture.carryFactory.handles.get(0).permissions);
        assertFalse(blockEvent.isCancelled(), "the guard masks permissions, never cancels the interact");
        blockFixture.carryGuard.onPlayerInteractRelease(blockEvent);
        assertTrue(blockFixture.carryFactory.handles.get(0).removed);

        // Entity interact: farm allay / axolotl in the owned plaza.
        for (EntityType type : List.of(EntityType.ALLAY, EntityType.AXOLOTL)) {
            Fixture entityFixture = new Fixture();
            FakePlayerState actor = entityFixture.playerIn(entityFixture.ownedState, true, true);
            Location loc = new Location(entityFixture.ownedState.asWorld(), 1, 64, 1);
            PlayerInteractEntityEvent entityEvent = new PlayerInteractEntityEvent(
                    actor.asPlayer(), fakeLivingEntity(type, loc), EquipmentSlot.HAND);
            entityFixture.carryGuard.onPlayerInteractEntityMask(entityEvent);
            assertEquals(1, entityFixture.carryFactory.handles.size(), type.name());
            assertEquals(
                    Map.of(
                            "simplecarryon.pickup.entities", false,
                            "simplecarryon.pickup.hostile", false,
                            "simplecarryon.bypass", false),
                    entityFixture.carryFactory.handles.get(0).permissions,
                    type.name());
        }

        // Player carry interact: target player in the owned plaza.
        Fixture playerFixture = new Fixture();
        FakePlayerState actor = playerFixture.playerIn(playerFixture.ownedState, true, true);
        FakePlayerState target = playerFixture.playerIn(playerFixture.ownedState, false, false);
        playerFixture.carryGuard.onPlayerInteractEntityMask(
                new PlayerInteractEntityEvent(actor.asPlayer(), target.asPlayer(), EquipmentSlot.HAND));
        assertEquals(1, playerFixture.carryFactory.handles.size());
        assertEquals(
                Map.of("simplecarryon.pickup.players", false, "simplecarryon.bypass", false),
                playerFixture.carryFactory.handles.get(0).permissions);

        // Synthetic SimpleCarryOn-originated break / damage also fail closed via the probe.
        Fixture synthetic = new Fixture();
        synthetic.syntheticStack = true;
        Player syntheticActor = synthetic.playerIn(synthetic.ownedState, true, false).asPlayer();
        Block ownedChest = synthetic.ownedState.addBlock(2, 64, 2, Material.CHEST);
        BlockBreakEvent breakEvent = new BlockBreakEvent(ownedChest, syntheticActor);
        synthetic.carryGuard.onSyntheticBlockBreak(breakEvent);
        assertTrue(breakEvent.isCancelled());
        Location ownedLoc = new Location(synthetic.ownedState.asWorld(), 1, 64, 1);
        EntityDamageByEntityEvent damageEvent = new EntityDamageByEntityEvent(
                syntheticActor, fakeLivingEntity(EntityType.ALLAY, ownedLoc),
                DamageCause.ENTITY_ATTACK, fakeDamageSource(), 0.0);
        synthetic.carryGuard.onSyntheticEntityDamage(damageEvent);
        assertTrue(damageEvent.isCancelled());
    }

    @Test
    void simpleCarryOnNeverMasksInUnownedNameTwinWorld() {
        Fixture fixture = new Fixture();
        FakePlayerState op = fixture.playerIn(fixture.unownedState, true, true);
        op.permissions.add("simplecarryon.bypass");
        Player player = op.asPlayer();

        Block chest = fixture.unownedState.addBlock(0, 64, 0, Material.CHEST);
        fixture.carryGuard.onPlayerInteractBlockMask(new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_BLOCK, null, chest, BlockFace.NORTH, EquipmentSlot.HAND));
        assertTrue(fixture.carryFactory.handles.isEmpty(), "unowned plaza chest must not be masked");

        Location loc = new Location(fixture.unownedState.asWorld(), 1, 64, 1);
        fixture.carryGuard.onPlayerInteractEntityMask(new PlayerInteractEntityEvent(
                player, fakeLivingEntity(EntityType.ALLAY, loc), EquipmentSlot.HAND));
        assertTrue(fixture.carryFactory.handles.isEmpty(), "unowned plaza allay must not be masked");

        FakePlayerState target = fixture.playerIn(fixture.unownedState, false, false);
        fixture.carryGuard.onPlayerInteractEntityMask(
                new PlayerInteractEntityEvent(player, target.asPlayer(), EquipmentSlot.HAND));
        assertTrue(fixture.carryFactory.handles.isEmpty(), "unowned plaza player must not be masked");

        fixture.syntheticStack = true;
        BlockBreakEvent breakEvent = new BlockBreakEvent(chest, player);
        fixture.carryGuard.onSyntheticBlockBreak(breakEvent);
        assertFalse(breakEvent.isCancelled());
    }

    // ---------- ChestSorter ----------

    @Test
    void chestSorterBlocksOwnedPlazaContainersAndCoordinatesButNotSelfInventory() {
        Fixture fixture = new Fixture();
        Block ownedChest = fixture.ownedState.addBlock(0, 64, 0, Material.CHEST);
        Block unownedChest = fixture.unownedState.addBlock(0, 64, 0, Material.CHEST);
        FakePlayerState ownedPlayer = fixture.playerIn(fixture.ownedState, false, false);
        FakePlayerState unownedPlayer = fixture.playerIn(fixture.unownedState, false, false);

        assertTrue(fixture.sorterGuard.isSortBlockedContainerBlock(
                ownedChest, ownedPlayer.asPlayer()));
        assertTrue(fixture.sorterGuard.isSortBlockedContainerBlock(
                fixture.worldContainer(ownedChest), ownedPlayer.asPlayer()));
        assertFalse(fixture.sorterGuard.isSortBlockedContainerBlock(
                unownedChest, unownedPlayer.asPlayer()));
        assertFalse(fixture.sorterGuard.isSortBlockedContainerBlock(
                fixture.worldContainer(unownedChest), unownedPlayer.asPlayer()));

        // Middle-click on the owned plaza chest is masked; on the unowned twin it is not.
        Inventory bottom = fakeInventory(new CustomHolder(), 36);
        InventoryClickEvent ownedClick = new InventoryClickEvent(
                fakeView(ownedPlayer.asPlayer(), fixture.worldContainer(ownedChest), bottom),
                InventoryType.SlotType.CONTAINER, 0, ClickType.MIDDLE, InventoryAction.NOTHING);
        fixture.sorterGuard.onInventoryClickMask(ownedClick);
        assertEquals(1, fixture.sorterFactory.handles.size());
        assertEquals(
                Map.of("chestsorter.middleclick.sort", false),
                fixture.sorterFactory.handles.get(0).permissions);
        assertFalse(ownedClick.isCancelled());
        fixture.sorterGuard.onInventoryClickRelease(ownedClick);
        assertTrue(fixture.sorterFactory.handles.get(0).removed);

        Fixture unownedFixture = new Fixture();
        Block twinChest = unownedFixture.unownedState.addBlock(0, 64, 0, Material.CHEST);
        FakePlayerState twinPlayer = unownedFixture.playerIn(unownedFixture.unownedState, false, false);
        InventoryClickEvent unownedClick = new InventoryClickEvent(
                fakeView(twinPlayer.asPlayer(), unownedFixture.worldContainer(twinChest), bottom),
                InventoryType.SlotType.CONTAINER, 0, ClickType.MIDDLE, InventoryAction.NOTHING);
        unownedFixture.sorterGuard.onInventoryClickMask(unownedClick);
        assertTrue(unownedFixture.sorterFactory.handles.isEmpty());
        assertFalse(unownedClick.isCancelled());

        // /sc coordinates and look-at sort are blocked in the owned plaza (OP included).
        fixture.ownedState.allChunksLoaded = true;
        fixture.ownedState.addBlock(1, 64, 0, Material.CHEST);
        FakePlayerState opOwned = fixture.playerIn(fixture.ownedState, true, false);
        B243ce2ChestSorterGuard.SortCommandDecision coordBlocked =
                fixture.sorterGuard.decideSortCommand(opOwned.asPlayer(), new String[] {"1", "64", "0"});
        assertTrue(coordBlocked.cancel());
        assertEquals(B243ce2ChestSorterGuard.MSG_COORD_BLOCKED, coordBlocked.message());

        ownedPlayer.targetBlock = ownedChest;
        B243ce2ChestSorterGuard.SortCommandDecision lookBlocked =
                fixture.sorterGuard.decideSortCommand(ownedPlayer.asPlayer(), new String[0]);
        assertTrue(lookBlocked.cancel());
        assertEquals(B243ce2ChestSorterGuard.MSG_LOOK_BLOCKED, lookBlocked.message());

        // The same coordinate sort in the unowned twin world is allowed.
        fixture.unownedState.allChunksLoaded = true;
        fixture.unownedState.addBlock(1, 64, 0, Material.CHEST);
        assertFalse(fixture.sorterGuard.decideSortCommand(
                unownedPlayer.asPlayer(), new String[] {"1", "64", "0"}).cancel());

        // Self-inventory sorting is untouched: /sp is not a sort-container command,
        // the player's own inventory is not a world container, and looking at nothing
        // in the owned plaza does not block the command decision.
        assertFalse(B243ce2ChestSorterGuard.isSortContainerCommandLabel("sp"));
        assertFalse(B243ce2ChestSorterGuard.isSortContainerCommandLabel("sortplayer"));
        assertFalse(B243ce2ChestSorterGuard.isSortableWorldContainer(
                fakeView(ownedPlayer.asPlayer(), fixture.worldContainer(ownedChest), bottom), bottom));
        ownedPlayer.targetBlock = null;
        assertFalse(fixture.sorterGuard.decideSortCommand(ownedPlayer.asPlayer(), new String[0]).cancel());

        PlayerCommandPreprocessEvent sortPlayerCmd = new PlayerCommandPreprocessEvent(
                ownedPlayer.asPlayer(), "/sp", Set.of(ownedPlayer.asPlayer()));
        fixture.sorterGuard.onSortCommand(sortPlayerCmd);
        assertFalse(sortPlayerCmd.isCancelled(), "/sp (sort player) must never be cancelled here");
        assertTrue(ownedPlayer.messages.isEmpty());
    }

    // ---------- SignManager (patrol B P2) ----------

    @Test
    void signManagerBlocksEditAndMasksClickOnlyInOwnedPlaza() {
        Fixture fixture = new Fixture();
        FakeFactory weFactory = new FakeFactory();
        FakeFactory signFactory = new FakeFactory();
        B243ce2CommandAndSignGuard signGuard = new B243ce2CommandAndSignGuard(
                fixture.probe,
                new B243ce2TransientPermMask(weFactory),
                new B243ce2TransientPermMask(signFactory));

        // OP looking at an OAK_SIGN in the owned plaza: /sign is cancelled with MSG_SIGN_PROTECTED.
        Block ownedSign = fixture.ownedState.addBlock(0, 64, 0, Material.OAK_SIGN);
        FakePlayerState opOwned = fixture.playerIn(fixture.ownedState, true, false);
        opOwned.targetBlock = ownedSign;
        Player opOwnedPlayer = opOwned.asPlayer();
        PlayerCommandPreprocessEvent ownedCmd = new PlayerCommandPreprocessEvent(
                opOwnedPlayer, "/sign set 1 test", Set.of(opOwnedPlayer));
        signGuard.onPlayerCommand(ownedCmd);
        assertTrue(ownedCmd.isCancelled());
        assertEquals(List.of(B243ce2CommandAndSignGuard.MSG_SIGN_PROTECTED), opOwned.messages);

        // Same-named unowned twin: the OP /sign command is not intercepted.
        Block unownedSign = fixture.unownedState.addBlock(0, 64, 0, Material.OAK_SIGN);
        FakePlayerState opUnowned = fixture.playerIn(fixture.unownedState, true, false);
        opUnowned.targetBlock = unownedSign;
        Player opUnownedPlayer = opUnowned.asPlayer();
        PlayerCommandPreprocessEvent unownedCmd = new PlayerCommandPreprocessEvent(
                opUnownedPlayer, "/sign set 1 test", Set.of(opUnownedPlayer));
        signGuard.onPlayerCommand(unownedCmd);
        assertFalse(unownedCmd.isCancelled());
        assertTrue(opUnowned.messages.isEmpty());

        // Right-click on the owned sign: event itself is never cancelled, sign click is masked.
        PlayerInteractEvent ownedClick = new PlayerInteractEvent(
                opOwnedPlayer, Action.RIGHT_CLICK_BLOCK, null, ownedSign, BlockFace.NORTH, EquipmentSlot.HAND);
        signGuard.onPlayerInteractSignMask(ownedClick);
        assertFalse(ownedClick.isCancelled(), "the sign click flow must keep flowing");
        assertEquals(1, signFactory.handles.size());
        assertEquals(
                Map.of("signmanager.sign.click", false),
                signFactory.handles.get(0).permissions);
        signGuard.onPlayerInteractRelease(ownedClick);
        assertTrue(signFactory.handles.get(0).removed);

        // Unowned twin sign click: no mask is attached.
        PlayerInteractEvent unownedClick = new PlayerInteractEvent(
                opUnownedPlayer, Action.RIGHT_CLICK_BLOCK, null, unownedSign, BlockFace.NORTH, EquipmentSlot.HAND);
        signGuard.onPlayerInteractSignMask(unownedClick);
        assertFalse(unownedClick.isCancelled());
        assertEquals(1, signFactory.handles.size(), "unowned twin sign must not be masked");
    }

    // ---------- BigDoors enabled (patrol B P3-1) ----------

    @Test
    void bigDoorsEnabledGuardStillCancelsOwnedPlazaCommands() {
        Fixture fixture = new Fixture();
        FakeFactory enabledFactory = new FakeFactory();
        B243ce2BigDoorsGuard enabledGuard = new B243ce2BigDoorsGuard(
                fixture.probe, new B243ce2TransientPermMask(enabledFactory), () -> true);

        // Enabled guard in the owned plaza: /bd create is cancelled (BigDoors never runs the
        // closedoor creation, so no door handle/session is created on its side). The guard's own
        // session grant handle is attached before the arena check (existing guard order).
        FakePlayerState ownedPlayer = fixture.playerIn(fixture.ownedState, false, false);
        Player owned = ownedPlayer.asPlayer();
        PlayerCommandPreprocessEvent ownedCmd = new PlayerCommandPreprocessEvent(
                owned, "/bd create", Set.of(owned));
        enabledGuard.onPlayerCommand(ownedCmd);
        assertTrue(ownedCmd.isCancelled());
        assertEquals(List.of(B243ce2BigDoorsGuard.MSG_ARENA_DOOR), ownedPlayer.messages);
        assertEquals(1, enabledFactory.handles.size(), "enabled guard exercised the session grant path");
        assertEquals(
                Boolean.TRUE,
                enabledFactory.handles.get(0).permissions.get("bigdoors.user.base"));

        // Unowned same-named twin: not cancelled.
        FakePlayerState unownedPlayer = fixture.playerIn(fixture.unownedState, false, false);
        Player unowned = unownedPlayer.asPlayer();
        PlayerCommandPreprocessEvent unownedCmd = new PlayerCommandPreprocessEvent(
                unowned, "/bd create", Set.of(unowned));
        enabledGuard.onPlayerCommand(unownedCmd);
        assertFalse(unownedCmd.isCancelled());
        assertTrue(unownedPlayer.messages.isEmpty());

        FakeDoor ownedDoor = fixture.validDoor(fixture.ownedState);
        assertTrue(enabledGuard.shouldCancelDoor(ownedDoor));
        FakeDoor unownedDoor = fixture.validDoor(fixture.unownedState);
        assertFalse(enabledGuard.shouldCancelDoor(unownedDoor));
    }

    // ---------- real B243c3ProtectionLookup delegation (patrol B P3-4) ----------

    @Test
    void realLookupDelegationProtectsOwnedUidAndLatchesAfterSpiStops() throws Exception {
        UUID ownedUid = UUID.randomUUID();
        UUID otherUid = UUID.randomUUID();
        MutablePlazaBackendHandler backend = new MutablePlazaBackendHandler();
        backend.owned.add(ownedUid);
        B243c3ProtectionLookup realLookup = realLookup(backend);
        B243ce2FacilityProbe realProbe = new B243ce2FacilityProbe(realLookup, () -> null);

        World ownedWorld = new FakeWorldState("fugu_hub", ownedUid).asWorld();
        World otherWorld = new FakeWorldState("fugu_hub", otherUid).asWorld();
        assertTrue(realProbe.isArenaWorld(ownedWorld));
        assertFalse(realProbe.isArenaWorld(otherWorld));
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                realProbe.classify(new Location(ownedWorld, 0, 64, 0), null));
        assertEquals(
                Verdict.UNOWNED,
                realProbe.classify(new Location(otherWorld, 0, 64, 0), null));

        // SPI stops (throws): the once-proven owned UID stays protected via the latch,
        // a never-owned UID is UNKNOWN (fail-closed), never UNOWNED.
        backend.throwing = true;
        assertTrue(realProbe.isArenaWorld(ownedWorld), "known owned UID stays protected after SPI stops");
        assertEquals(
                Verdict.PROTECTED_ARENA_WORLD,
                realProbe.classify(new Location(ownedWorld, 0, 64, 0), null));
        assertFalse(realProbe.isArenaWorld(otherWorld));
        assertEquals(
                Verdict.UNKNOWN,
                realProbe.classify(new Location(otherWorld, 0, 64, 0), null));
    }
}
