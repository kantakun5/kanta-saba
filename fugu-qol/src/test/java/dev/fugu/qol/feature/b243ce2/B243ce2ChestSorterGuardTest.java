package dev.fugu.qol.feature.b243ce2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

/** ChestSorter guard: sortable-container rule, protected containers, /sc coordinates. */
class B243ce2ChestSorterGuardTest {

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
        boolean worldGuardDenied;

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
            return worldGuardDenied;
        }
    }

    static final class FakeWorldState {
        final String name;
        final UUID id = UUID.randomUUID();
        final Map<String, Block> blocks = new HashMap<>();
        final Set<String> loadedChunks = new HashSet<>();
        boolean allChunksLoaded;
        World proxy;

        FakeWorldState(String name) {
            this.name = name;
        }

        World asWorld() {
            if (proxy == null) {
                proxy = (World) Proxy.newProxyInstance(
                        B243ce2ChestSorterGuardTest.class.getClassLoader(),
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
                            case "isChunkLoaded" -> allChunksLoaded
                                    || loadedChunks.contains(args[0] + "," + args[1]);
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

        void loadChunkAround(int x, int z) {
            loadedChunks.add((x >> 4) + "," + (z >> 4));
        }
    }

    static Block fakeBlock(World world, int x, int y, int z, Material type) {
        return (Block) Proxy.newProxyInstance(
                B243ce2ChestSorterGuardTest.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getX" -> x;
                    case "getY" -> y;
                    case "getZ" -> z;
                    case "getType" -> type;
                    case "getWorld" -> world;
                    case "getLocation" -> new Location(world, x, y, z);
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static Container fakeBlockStateHolder(Block block) {
        return (Container) Proxy.newProxyInstance(
                B243ce2ChestSorterGuardTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.block.Container.class},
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
                B243ce2ChestSorterGuardTest.class.getClassLoader(),
                new Class<?>[] {Inventory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHolder" -> holder;
                    // Null type: never touch InventoryType enum constants in headless tests;
                    // type-name rules are covered by isSortableInventoryTypeName pure checks.
                    case "getType" -> null;
                    case "getSize" -> size;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static InventoryView fakeView(Player player, Inventory top, Inventory bottom) {
        return (InventoryView) Proxy.newProxyInstance(
                B243ce2ChestSorterGuardTest.class.getClassLoader(),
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
        final List<String> messages = new ArrayList<>();

        Player asPlayer() {
            return (Player) Proxy.newProxyInstance(
                    B243ce2ChestSorterGuardTest.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getName" -> "fugubot1";
                        case "isOp" -> op;
                        case "isSneaking" -> sneaking;
                        case "getLocation" -> location;
                        case "getWorld" -> location == null ? null : location.getWorld();
                        case "isOnline" -> true;
                        case "hasPermission" -> false;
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

    static Plugin fakePlugin(String name, boolean enabled) {
        return (Plugin) Proxy.newProxyInstance(
                B243ce2ChestSorterGuardTest.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> enabled;
                    default -> defaultValue(method.getReturnType());
                });
    }

    static PluginManager fakePluginManager(Map<String, Plugin> plugins) {
        return (PluginManager) Proxy.newProxyInstance(
                B243ce2ChestSorterGuardTest.class.getClassLoader(),
                new Class<?>[] {PluginManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPlugin" -> plugins.get(String.valueOf(args[0]));
                    default -> defaultValue(method.getReturnType());
                });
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
        final B243ce2ChestSorterGuard guard = new B243ce2ChestSorterGuard(probe, mask);

        FakePlayerState player(boolean op) {
            FakePlayerState state = new FakePlayerState();
            state.op = op;
            state.location = new Location(worldState.asWorld(), 0, 64, 0);
            return state;
        }

        Inventory worldChest(Block block) {
            return fakeInventory(fakeBlockStateHolder(block), 27);
        }
    }

    /** Builds a real DoubleChest-backed inventory pair (mirrors the SignShop test fake). */
    static Inventory doubleChestInventory(Fixture fixture, Block left, Block right) {
        Inventory leftInv = fakeInventory(fakeBlockStateHolder(left), 54);
        Inventory rightInv = fakeInventory(fakeBlockStateHolder(right), 54);
        DoubleChest[] dcBox = new DoubleChest[1];
        DoubleChestInventory doubleInv = (DoubleChestInventory) Proxy.newProxyInstance(
                B243ce2ChestSorterGuardTest.class.getClassLoader(),
                new Class<?>[] {DoubleChestInventory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getLeftSide" -> leftInv;
                    case "getRightSide" -> rightInv;
                    case "getHolder" -> dcBox[0];
                    case "getType" -> null;
                    case "getSize" -> 54;
                    default -> defaultValue(method.getReturnType());
                });
        dcBox[0] = new DoubleChest(doubleInv);
        return doubleInv;
    }

    // ---------- sortable rule ----------

    @Test
    void sortableRequiresBothHoldersWorldBlocksAndContainerType() {
        Fixture fixture = new Fixture();
        Block chest = fixture.worldState.addBlock(0, 64, 0, Material.CHEST);
        Inventory top = fixture.worldChest(chest);
        Inventory bottom = fakeInventory(new CustomHolder(), 36);
        FakePlayerState state = fixture.player(false);
        Player player = state.asPlayer();
        InventoryView view = fakeView(player, top, bottom);

        assertTrue(B243ce2ChestSorterGuard.isSortableWorldContainer(view, top));
        assertFalse(B243ce2ChestSorterGuard.isSortableWorldContainer(view, bottom),
                "custom GUI / player inventory clicks are never sortable");

        Inventory customTop = fakeInventory(new CustomHolder(), 27);
        assertFalse(B243ce2ChestSorterGuard.isSortableWorldContainer(
                fakeView(player, customTop, bottom), customTop));

        Inventory nullHolder = fakeInventory(null, 27);
        assertFalse(B243ce2ChestSorterGuard.isSortableWorldContainer(view, nullHolder));

        // Furnace holder (Material.FURNACE block state) is never a sortable storage container.
        Block furnaceBlock = fixture.worldState.addBlock(10, 64, 0, Material.FURNACE);
        Inventory furnace = fakeInventory(fakeBlockStateHolder(furnaceBlock), 3);
        assertFalse(B243ce2ChestSorterGuard.isSortableWorldContainer(
                fakeView(player, furnace, bottom), furnace));
        assertFalse(B243ce2ChestSorterGuard.isSortableInventoryTypeName("FURNACE"));
        assertFalse(B243ce2ChestSorterGuard.isSortableStorageMaterial(Material.FURNACE));

        // Barrel / shulker box / dispenser / dropper holders are sortable storage.
        int coordX = 20;
        for (Material material : List.of(
                Material.BARREL, Material.SHULKER_BOX, Material.DISPENSER, Material.DROPPER)) {
            Block storageBlock = fixture.worldState.addBlock(coordX++, 64, 0, material);
            Inventory container = fakeInventory(fakeBlockStateHolder(storageBlock), 9);
            assertTrue(
                    B243ce2ChestSorterGuard.isSortableWorldContainer(
                            fakeView(player, container, bottom), container),
                    material.name());
            assertTrue(B243ce2ChestSorterGuard.isSortableStorageMaterial(material), material.name());
        }
        assertTrue(B243ce2ChestSorterGuard.isSortableInventoryTypeName("BARREL"));
        assertTrue(B243ce2ChestSorterGuard.isSortableInventoryTypeName("CHEST"));
        assertTrue(B243ce2ChestSorterGuard.isSortableInventoryTypeName("SHULKER_BOX"));
        assertTrue(B243ce2ChestSorterGuard.isSortableInventoryTypeName("DISPENSER"));
        assertTrue(B243ce2ChestSorterGuard.isSortableInventoryTypeName("DROPPER"));
        assertFalse(B243ce2ChestSorterGuard.isSortableInventoryTypeName("PLAYER"));
        assertFalse(B243ce2ChestSorterGuard.isSortableInventoryTypeName(null));

        assertFalse(B243ce2ChestSorterGuard.isSortableWorldContainer(null, top));
        assertFalse(B243ce2ChestSorterGuard.isSortableWorldContainer(view, null));
        assertFalse(B243ce2ChestSorterGuard.isSortableWorldContainer(
                fakeView(player, null, bottom), top));
        assertTrue(B243ce2ChestSorterGuard.isWorldContainerHolder(fakeBlockStateHolder(chest)));
        assertFalse(B243ce2ChestSorterGuard.isWorldContainerHolder(new CustomHolder()));
        assertFalse(B243ce2ChestSorterGuard.isWorldContainerHolder(null));
    }

    @Test
    void doubleChestIsSortableAndBothHalvesAreChecked() {
        Fixture fixture = new Fixture();
        Block left = fixture.worldState.addBlock(0, 64, 0, Material.CHEST);
        Block right = fixture.worldState.addBlock(1, 64, 0, Material.CHEST);
        Inventory doubleInv = doubleChestInventory(fixture, left, right);
        Inventory bottom = fakeInventory(new CustomHolder(), 36);
        FakePlayerState state = fixture.player(false);

        assertTrue(doubleInv.getHolder() instanceof DoubleChest);
        assertTrue(B243ce2ChestSorterGuard.isSortableWorldContainer(
                fakeView(state.asPlayer(), doubleInv, bottom), doubleInv));

        List<Block> blocks = B243ce2ChestSorterGuard.containerBlocksOf(doubleInv);
        assertEquals(2, blocks.size(), "double chest contributes both halves: " + blocks);

        assertFalse(fixture.guard.isSortBlockedContainerBlock(doubleInv, state.asPlayer()));
        fixture.classifier.at("world", 1, 64, 0, Verdict.OWNED_BY_OTHER);
        assertTrue(fixture.guard.isSortBlockedContainerBlock(doubleInv, state.asPlayer()),
                "one protected half blocks sorting the whole double chest");
    }

    // ---------- blocked verdicts ----------

    @Test
    void sortBlockedVerdictsExcludeSelfAndUnowned() {
        Fixture fixture = new Fixture();
        Block chest = fixture.worldState.addBlock(0, 64, 0, Material.CHEST);
        Player op = fixture.player(true).asPlayer();

        for (Verdict verdict : List.of(
                Verdict.PROTECTED_ARENA_WORLD,
                Verdict.ACTION_RESTRICTED,
                Verdict.UNKNOWN,
                Verdict.OWNED_BY_OTHER,
                Verdict.OWNED_BY_SYSTEM)) {
            assertTrue(B243ce2ChestSorterGuard.isSortBlockedVerdict(verdict), verdict.name());
            fixture.classifier.defaultVerdict = verdict;
            assertTrue(fixture.guard.isSortBlockedContainerBlock(chest, op), verdict.name());
        }
        assertFalse(B243ce2ChestSorterGuard.isSortBlockedVerdict(Verdict.OWNED_BY_SELF));
        assertFalse(B243ce2ChestSorterGuard.isSortBlockedVerdict(Verdict.UNOWNED));
        assertTrue(B243ce2ChestSorterGuard.isSortBlockedVerdict(null));

        fixture.classifier.defaultVerdict = Verdict.OWNED_BY_SELF;
        assertFalse(fixture.guard.isSortBlockedContainerBlock(chest, op),
                "the owner's own SignShop chest stays sortable");
        fixture.classifier.defaultVerdict = Verdict.UNOWNED;
        assertFalse(fixture.guard.isSortBlockedContainerBlock(chest, op));
        assertTrue(fixture.guard.isSortBlockedContainerBlock((Block) null, op));
    }

    @Test
    void worldGuardAndTvCellsBlockSorting() {
        Fixture fixture = new Fixture();
        Block chest = fixture.worldState.addBlock(0, 64, 0, Material.CHEST);
        fixture.classifier.worldGuardDenied = true;
        assertTrue(fixture.guard.isSortBlockedContainerBlock(
                chest, fixture.player(false).asPlayer()));
        assertFalse(fixture.guard.isSortBlockedContainerBlock(
                chest, fixture.player(true).asPlayer()));

        // Enabled FuguTv with an unreadable spatial index fails closed for the probe.
        B243ce2FacilityProbe tvProbe = new B243ce2FacilityProbe(
                fixture.classifier,
                () -> fakePluginManager(Map.of("FuguTv", fakePlugin("FuguTv", true))));
        fixture.classifier.worldGuardDenied = false;
        B243ce2ChestSorterGuard tvGuard = new B243ce2ChestSorterGuard(tvProbe, fixture.mask);
        assertTrue(tvGuard.isSortBlockedContainerBlock(chest, fixture.player(false).asPlayer()));
    }

    // ---------- click / interact masking ----------

    @Test
    void middleClickMaskedOnlyForCustomGuiOrProtectedContainers() {
        Fixture fixture = new Fixture();
        Block chest = fixture.worldState.addBlock(0, 64, 0, Material.CHEST);
        Inventory top = fixture.worldChest(chest);
        Inventory bottom = fakeInventory(new CustomHolder(), 36);
        FakePlayerState state = fixture.player(false);
        Player player = state.asPlayer();

        InventoryClickEvent unownedClick = new InventoryClickEvent(
                fakeView(player, top, bottom),
                InventoryType.SlotType.CONTAINER, 0, ClickType.MIDDLE, InventoryAction.NOTHING);
        fixture.guard.onInventoryClickMask(unownedClick);
        assertTrue(fixture.factory.handles.isEmpty(), "plain unowned chest middle-click stays sortable");
        assertFalse(unownedClick.isCancelled());

        fixture.classifier.at("world", 0, 64, 0, Verdict.OWNED_BY_OTHER);
        InventoryClickEvent protectedClick = new InventoryClickEvent(
                fakeView(player, top, bottom),
                InventoryType.SlotType.CONTAINER, 0, ClickType.MIDDLE, InventoryAction.NOTHING);
        fixture.guard.onInventoryClickMask(protectedClick);
        assertEquals(1, fixture.factory.handles.size());
        assertEquals(
                Map.of("chestsorter.middleclick.sort", false),
                fixture.factory.handles.get(0).permissions);
        assertFalse(protectedClick.isCancelled(), "masking must not cancel the click event");

        fixture.guard.onInventoryClickRelease(protectedClick);
        assertTrue(fixture.factory.handles.get(0).removed);

        // Custom GUI top inventory: middle-click in the bottom inventory is masked too.
        Fixture fixture2 = new Fixture();
        Inventory customTop = fakeInventory(new CustomHolder(), 54);
        Inventory bottom2 = fakeInventory(new CustomHolder(), 36);
        FakePlayerState state2 = fixture2.player(false);
        InventoryClickEvent guiClick = new InventoryClickEvent(
                fakeView(state2.asPlayer(), customTop, bottom2),
                InventoryType.SlotType.CONTAINER, 54, ClickType.MIDDLE, InventoryAction.NOTHING);
        fixture2.guard.onInventoryClickMask(guiClick);
        assertEquals(1, fixture2.factory.handles.size());

        // Non-middle clicks never mask.
        Fixture fixture3 = new Fixture();
        Block chest3 = fixture3.worldState.addBlock(0, 64, 0, Material.CHEST);
        Inventory top3 = fixture3.worldChest(chest3);
        InventoryClickEvent leftClick = new InventoryClickEvent(
                fakeView(fixture3.player(false).asPlayer(), top3, bottom),
                InventoryType.SlotType.CONTAINER, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        fixture3.guard.onInventoryClickMask(leftClick);
        assertTrue(fixture3.factory.handles.isEmpty());
    }

    @Test
    void sneakLeftClickMasksSneakSortAndMonitorReleases() {
        Fixture fixture = new Fixture();
        Block chest = fixture.worldState.addBlock(0, 64, 0, Material.CHEST);
        FakePlayerState sneaking = fixture.player(false);
        sneaking.sneaking = true;

        PlayerInteractEvent event = new PlayerInteractEvent(
                sneaking.asPlayer(), Action.LEFT_CLICK_BLOCK, null, chest, BlockFace.NORTH, EquipmentSlot.HAND);
        fixture.guard.onPlayerInteractMask(event);
        assertEquals(
                Map.of("chestsorter.sneak.sort", false),
                fixture.factory.handles.get(0).permissions);

        fixture.guard.onPlayerInteractRelease(event);
        assertTrue(fixture.factory.handles.get(0).removed);

        FakePlayerState walking = fixture.player(false);
        fixture.guard.onPlayerInteractMask(new PlayerInteractEvent(
                walking.asPlayer(), Action.LEFT_CLICK_BLOCK, null, chest, BlockFace.NORTH, EquipmentSlot.HAND));
        assertEquals(1, fixture.factory.handles.size(), "non-sneaking left-click must not mask");
    }

    // ---------- /sc command ----------

    @Test
    void commandLabelAndCoordinateParsing() {
        assertEquals("sortcontainer", B243ce2ChestSorterGuard.commandLabel("/sortcontainer"));
        assertEquals("sc", B243ce2ChestSorterGuard.commandLabel("/SC 1 2 3"));
        assertEquals("chestsorter:sc", B243ce2ChestSorterGuard.commandLabel("/chestsorter:sc"));
        assertEquals("menu", B243ce2ChestSorterGuard.commandLabel("/menu"));
        assertEquals("", B243ce2ChestSorterGuard.commandLabel(null));
        assertEquals("", B243ce2ChestSorterGuard.commandLabel("/"));

        assertTrue(B243ce2ChestSorterGuard.isSortContainerCommandLabel("sortcontainer"));
        assertTrue(B243ce2ChestSorterGuard.isSortContainerCommandLabel("sc"));
        assertTrue(B243ce2ChestSorterGuard.isSortContainerCommandLabel("chestsorter:sortcontainer"));
        assertTrue(B243ce2ChestSorterGuard.isSortContainerCommandLabel("chestsorter:sc"));
        assertFalse(B243ce2ChestSorterGuard.isSortContainerCommandLabel("menu"));
        assertFalse(B243ce2ChestSorterGuard.isSortContainerCommandLabel(null));

        assertEquals(5, B243ce2ChestSorterGuard.resolveCoordinateToken("5", 100));
        assertEquals(100, B243ce2ChestSorterGuard.resolveCoordinateToken("~", 100));
        assertEquals(105, B243ce2ChestSorterGuard.resolveCoordinateToken("~5", 100));
        assertEquals(98, B243ce2ChestSorterGuard.resolveCoordinateToken("~-2", 100));
        assertNull(B243ce2ChestSorterGuard.resolveCoordinateToken("abc", 100));
        assertNull(B243ce2ChestSorterGuard.resolveCoordinateToken("", 100));
        assertNull(B243ce2ChestSorterGuard.resolveCoordinateToken("~x", 100));

        int[] resolved = B243ce2ChestSorterGuard.resolveCoordinates(new String[] {"~1", "64", "-3"}, 10, 60, 10);
        assertEquals(11, resolved[0]);
        assertEquals(64, resolved[1]);
        assertEquals(-3, resolved[2]);
        assertNull(B243ce2ChestSorterGuard.resolveCoordinates(new String[] {"1", "2"}, 0, 0, 0));
        assertNull(B243ce2ChestSorterGuard.resolveCoordinates(new String[] {"1", "x", "3"}, 0, 0, 0));
        assertNull(B243ce2ChestSorterGuard.resolveCoordinates(null, 0, 0, 0));
    }

    @Test
    void lookAtSortDecisionBlocksProtectedTargetOnly() {
        Fixture fixture = new Fixture();
        Block chest = fixture.worldState.addBlock(3, 64, 0, Material.CHEST);
        FakePlayerState state = fixture.player(false);
        state.targetBlock = chest;

        assertFalse(fixture.guard.decideSortCommand(state.asPlayer(), new String[0]).cancel());

        fixture.classifier.at("world", 3, 64, 0, Verdict.OWNED_BY_SYSTEM);
        B243ce2ChestSorterGuard.SortCommandDecision blocked =
                fixture.guard.decideSortCommand(state.asPlayer(), new String[0]);
        assertTrue(blocked.cancel());
        assertEquals(B243ce2ChestSorterGuard.MSG_LOOK_BLOCKED, blocked.message());

        state.targetBlock = null;
        assertFalse(fixture.guard.decideSortCommand(state.asPlayer(), new String[0]).cancel(),
                "no target block: the plugin's own no-target handling applies");
    }

    @Test
    void coordinateSortFailsClosedOnParseArenaChunkDistanceAndProtection() {
        Fixture fixture = new Fixture();
        fixture.worldState.allChunksLoaded = true;
        fixture.worldState.addBlock(4, 64, 0, Material.CHEST);
        fixture.worldState.addBlock(8, 64, 0, Material.CHEST);
        fixture.worldState.addBlock(9, 64, 0, Material.CHEST);
        FakePlayerState state = fixture.player(false);
        Player player = state.asPlayer();

        assertFalse(fixture.guard.decideSortCommand(player, new String[] {"4", "64", "0"}).cancel());
        assertFalse(fixture.guard.decideSortCommand(player, new String[] {"~4", "~", "~"}).cancel());
        assertTrue(fixture.guard.decideSortCommand(player, new String[] {"a", "64", "0"}).cancel());
        assertTrue(fixture.guard.decideSortCommand(player, new String[] {"1", "2"}).cancel());

        // Distance: exactly 8 allowed, 9 blocked for non-OP; OP exempt.
        assertFalse(fixture.guard.decideSortCommand(player, new String[] {"8", "64", "0"}).cancel());
        B243ce2ChestSorterGuard.SortCommandDecision far =
                fixture.guard.decideSortCommand(player, new String[] {"9", "64", "0"});
        assertTrue(far.cancel());
        assertEquals(B243ce2ChestSorterGuard.MSG_COORD_BLOCKED, far.message());
        FakePlayerState op = fixture.player(true);
        assertFalse(fixture.guard.decideSortCommand(op.asPlayer(), new String[] {"9", "64", "0"}).cancel());

        // Unloaded chunk must not be force-loaded and fails closed.
        Fixture unloaded = new Fixture();
        unloaded.worldState.addBlock(4, 64, 0, Material.CHEST);
        assertTrue(unloaded.guard.decideSortCommand(
                unloaded.player(false).asPlayer(), new String[] {"4", "64", "0"}).cancel());

        // Protected coordinate.
        fixture.classifier.at("world", 4, 64, 0, Verdict.OWNED_BY_OTHER);
        assertTrue(fixture.guard.decideSortCommand(player, new String[] {"4", "64", "0"}).cancel());

        // Arena world.
        FakeWorldState arenaState = new FakeWorldState("fugu_hunt_arena");
        arenaState.allChunksLoaded = true;
        arenaState.addBlock(1, 64, 0, Material.CHEST);
        FakeClassifier arenaClassifier = new FakeClassifier();
        B243ce2ChestSorterGuard arenaGuard = new B243ce2ChestSorterGuard(
                new B243ce2FacilityProbe(arenaClassifier, () -> null), fixture.mask);
        FakePlayerState arenaPlayer = new FakePlayerState();
        arenaPlayer.location = new Location(arenaState.asWorld(), 0, 64, 0);
        assertTrue(arenaGuard.decideSortCommand(
                arenaPlayer.asPlayer(), new String[] {"1", "64", "0"}).cancel());
    }
}
