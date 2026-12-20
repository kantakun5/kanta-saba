package dev.fugu.enchant.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.enchant.EnchantBridgeConfig;
import dev.fugu.enchant.EnchantLoreService;
import dev.fugu.enchant.forge.ForgeWireCodec.ActionKind;
import dev.fugu.enchant.forge.ForgeWireCodec.DecodedAction;
import dev.fugu.enchant.forge.ForgeWireCodec.SnapshotPayload;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

/**
 * B-237 Wave B: {@link ForgeSessionService#tryOpenFromCurrentAnvilContainer} contract.
 *
 * <p>This module has no Mockito/MockBukkit (see {@code ExternalMiningVisualCompatTest}), so
 * Bukkit interfaces are hand-written {@link Proxy} fakes and the final collaborators
 * ({@link JavaPlugin}, {@link EnchantLoreService}, {@link ForgeEconomyBridge},
 * {@link ForgeWorldStage}) are {@code Unsafe.allocateInstance} shells with only the fields the
 * open path touches injected. The allocated plugin reports {@code isEnabled() == false}, which
 * makes the economy balance refresh a no-op, and the allocated world stage holds empty busy
 * maps until a test deliberately marks a session busy.
 */
final class ForgeOpenCurrentAnvilTest {
    private static final String ANVIL_KEY = "2,64,1";
    private static final String GUIDANCE_UNCONFIRMED = "現在開いている金床を確認できません";

    // ------------------------------------------------------------------ wire codec

    @Test
    void openCurrentAnvilWireIdRoundTripsAndExistingIdsAreUnchanged() throws Exception {
        assertEquals(ActionKind.SELECT_BASE, ActionKind.fromWireId(1));
        assertEquals(ActionKind.SELECT_MATERIAL, ActionKind.fromWireId(2));
        assertEquals(ActionKind.CLEAR_BASE, ActionKind.fromWireId(3));
        assertEquals(ActionKind.CLEAR_MATERIAL, ActionKind.fromWireId(4));
        assertEquals(ActionKind.TOGGLE_ENCHANT, ActionKind.fromWireId(5));
        assertEquals(ActionKind.SELECT_ALL, ActionKind.fromWireId(6));
        assertEquals(ActionKind.CLEAR_SELECTION, ActionKind.fromWireId(7));
        assertEquals(ActionKind.START_FORGE, ActionKind.fromWireId(8));
        assertEquals(ActionKind.RESET_PREP, ActionKind.fromWireId(9));
        assertEquals(ActionKind.OPEN_CLASSIC, ActionKind.fromWireId(10));
        assertEquals(ActionKind.CLOSE, ActionKind.fromWireId(11));
        assertNull(ActionKind.fromWireId(0));
        assertNull(ActionKind.fromWireId(13));

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeInt(ForgeWireCodec.C2S_MAGIC);
        out.writeByte(ForgeWireCodec.VERSION);
        out.writeByte(12); // OPEN_CURRENT_ANVIL
        out.writeInt(0);
        out.writeShort(0);
        out.flush();

        Optional<DecodedAction> act = ForgeWireCodec.decodeAction(baos.toByteArray());
        assertTrue(act.isPresent());
        assertEquals(ActionKind.OPEN_CURRENT_ANVIL, act.get().kind());
        assertEquals(12, wireIdOf(ActionKind.OPEN_CURRENT_ANVIL));
        assertEquals(0, act.get().intParam());
        assertEquals("", act.get().strParam());
    }

    private static int wireIdOf(ActionKind kind) throws Exception {
        Field f = ActionKind.class.getDeclaredField("wireId");
        f.setAccessible(true);
        return f.getInt(kind);
    }

    @Test
    void forgeCommandTabCompletesOpenCurrent() throws Exception {
        Harness h = new Harness();
        ForgeCommand command =
                new ForgeCommand(h.service, new ForgeCompanionBridge(allocate(DummyJavaPlugin.class), h.service));

        assertEquals(
                List.of("open-current"),
                command.onTabComplete(null, null, "forge", new String[] {"open-"}));
    }

    // ------------------------------------------------------------------ success paths

    @Test
    void companionSuccessClosesOpenAnvilBeforePushingSnapshotAtThatAnvil() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("world");
        FakePlayerState player = h.newPlayer(
                world, new Location(world.proxy, 0.5, 64, 0.5), anvilTopAt(world, 2, 64, 1));

        assertTrue(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));

        assertEquals(1, player.closeCount);
        assertEquals(1, h.companionPushes.size());
        SnapshotPayload snap = h.companionPushes.get(0);
        assertEquals("world", snap.anvilWorld());
        assertEquals(2, snap.anvilX());
        assertEquals(64, snap.anvilY());
        assertEquals(1, snap.anvilZ());
        assertTrue(
                player.closeOrder >= 0 && player.closeOrder < h.companionPushOrder,
                "closeInventory must run before the snapshot push");
        assertTrue(h.classicPushes.isEmpty());
        assertTrue(player.messages.isEmpty());
    }

    @Test
    void nearbyDifferentAnvilAtFeetIsIgnoredInFavorOfOpenAnvil() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("world");
        world.blockTypes.put("0,64,0", Material.ANVIL); // nearer anvil at the player's feet
        FakePlayerState player = h.newPlayer(
                world, new Location(world.proxy, 0.5, 64, 0.5), anvilTopAt(world, 2, 64, 1));

        assertTrue(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));

        assertEquals(1, h.companionPushes.size());
        SnapshotPayload snap = h.companionPushes.get(0);
        assertEquals(2, snap.anvilX(), "must open at the currently open anvil, not the nearer one");
        assertEquals(64, snap.anvilY());
        assertEquals(1, snap.anvilZ());
        assertTrue(world.blockQueries.contains(ANVIL_KEY));
        assertFalse(
                world.blockQueries.contains("0,64,0"),
                "the feet anvil must never be resolved: " + world.blockQueries);
    }

    @Test
    void classicPreferenceOpensClassicAtSameAnvilWithoutRewritingPreference() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("world");
        FakePlayerState player = h.newPlayer(
                world, new Location(world.proxy, 0.5, 64, 0.5), anvilTopAt(world, 2, 64, 1));
        assertTrue(h.service.toggleClassicPreference(player.id));

        assertTrue(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));

        assertEquals(0, player.closeCount, "classic route delegates container swap to openInventory");
        assertEquals(1, h.classicPushes.size());
        SnapshotPayload snap = h.classicPushes.get(0);
        assertEquals(2, snap.anvilX());
        assertEquals(64, snap.anvilY());
        assertEquals(1, snap.anvilZ());
        assertTrue(h.companionPushes.isEmpty());
        assertTrue(h.service.prefersClassic(player.id), "classic preference must not be rewritten");
    }

    @Test
    void companionUnsupportedFallsBackToClassicAtSameAnvil() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("world");
        FakePlayerState player = h.newPlayer(
                world, new Location(world.proxy, 0.5, 64, 0.5), anvilTopAt(world, 2, 64, 1));

        assertTrue(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, false));

        assertEquals(0, player.closeCount);
        assertEquals(1, h.classicPushes.size());
        assertEquals(2, h.classicPushes.get(0).anvilX());
        assertEquals(1, h.classicPushes.get(0).anvilZ());
        assertFalse(h.service.prefersClassic(player.id));
    }

    // ------------------------------------------------------------------ rejections

    @Test
    void rejectsWhenTopInventoryIsNotAnAnvil() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("world");
        Location loc = new Location(world.proxy, 2, 64, 1);
        FakePlayerState player = h.newPlayer(world, new Location(world.proxy, 0.5, 64, 0.5), chestTopAt(loc));

        assertFalse(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));
        assertRejected(h, player, GUIDANCE_UNCONFIRMED);
    }

    @Test
    void rejectsWhenAnvilInventoryLocationIsNull() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("world");
        FakePlayerState player = h.newPlayer(
                world, new Location(world.proxy, 0.5, 64, 0.5), fakeAnvilTop(null));

        assertFalse(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));
        assertRejected(h, player, GUIDANCE_UNCONFIRMED);
    }

    @Test
    void rejectsWhenOpenAnvilIsInDifferentWorld() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("world");
        FakeWorldState otherWorld = new FakeWorldState("world_nether");
        otherWorld.create();
        otherWorld.blockTypes.put(ANVIL_KEY, Material.ANVIL);
        FakePlayerState player = h.newPlayer(
                world,
                new Location(world.proxy, 0.5, 64, 0.5),
                fakeAnvilTop(new Location(otherWorld.proxy, 2, 64, 1)));

        assertFalse(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));
        assertRejected(h, player, GUIDANCE_UNCONFIRMED);
    }

    @Test
    void rejectsInForbiddenRaidWorld() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("fugu_raid_1");
        FakePlayerState player = h.newPlayer(
                world, new Location(world.proxy, 0.5, 64, 0.5), anvilTopAt(world, 2, 64, 1));

        assertFalse(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));
        assertRejected(h, player, "このワールドでは鍛造できません");
    }

    @Test
    void rejectsWhenAnvilBlockNoLongerExists() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = new FakeWorldState("world"); // no anvil block registered at 2,64,1
        world.create();
        FakePlayerState player = h.newPlayer(
                world, new Location(world.proxy, 0.5, 64, 0.5), anvilTopAt(world, 2, 64, 1));

        assertFalse(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));
        assertRejected(h, player, GUIDANCE_UNCONFIRMED);
    }

    @Test
    void rejectsWhenPlayerIsTooFarFromOpenAnvil() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("world");
        // 8.0m from the anvil centre (2.5, 64.5, 1.5): beyond the 6.5m reach.
        FakePlayerState player = h.newPlayer(
                world, new Location(world.proxy, 10.5, 64.5, 1.5), anvilTopAt(world, 2, 64, 1));

        assertFalse(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));
        assertRejected(h, player, "金床から離れすぎています");
    }

    @Test
    void rejectsWhenPlayerForgeIsBusy() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("world");
        FakePlayerState player = h.newPlayer(
                world, new Location(world.proxy, 0.5, 64, 0.5), anvilTopAt(world, 2, 64, 1));
        h.service.openAtAnvil(player.proxy, fakeBlock(world, 2, 64, 1), false);
        ForgeSessionService.SessionState st = h.service.sessionOf(player.id);
        assertNotNull(st);
        st.chargingInFlight = true;
        h.resetCapture(player);

        assertFalse(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));
        assertRejected(h, player, "現在鍛造が進行中です");
    }

    @Test
    void rejectsWhenTargetAnvilIsBusyForAnotherPlayer() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("world");
        FakePlayerState other = h.newPlayer(
                world, new Location(world.proxy, 0.5, 64, 0.5), anvilTopAt(world, 2, 64, 1));
        h.service.openAtAnvil(other.proxy, fakeBlock(world, 2, 64, 1), false);
        ForgeSessionService.SessionState otherSt = h.service.sessionOf(other.id);
        assertNotNull(otherSt);
        otherSt.chargingInFlight = true;

        FakePlayerState player = h.newPlayer(
                world, new Location(world.proxy, 0.5, 64, 0.5), anvilTopAt(world, 2, 64, 1));
        h.resetCapture(player, other);

        assertFalse(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));
        assertRejected(h, player, "この金床は現在鍛造中です");
    }

    @Test
    void rejectsWhenForgePermissionExplicitlyDenied() throws Exception {
        Harness h = new Harness();
        FakeWorldState world = worldWithAnvil("world");
        FakePlayerState player = h.newPlayer(
                world, new Location(world.proxy, 0.5, 64, 0.5), anvilTopAt(world, 2, 64, 1));
        player.permissionSet = true;
        player.permissionGranted = false;

        assertFalse(h.service.tryOpenFromCurrentAnvilContainer(player.proxy, true));
        assertRejected(h, player, "鍛造を開く権限がありません");
    }

    // ------------------------------------------------------------------ helpers

    private static void assertRejected(Harness h, FakePlayerState player, String messagePart) {
        assertEquals(0, player.closeCount, "closeInventory must not be called on rejection");
        assertTrue(h.companionPushes.isEmpty(), "no companion snapshot must be pushed: " + player.messages);
        assertTrue(h.classicPushes.isEmpty(), "no classic snapshot must be pushed");
        assertTrue(
                player.messages.stream().anyMatch(m -> m.contains(messagePart)),
                "expected guidance containing '" + messagePart + "' but got " + player.messages);
    }

    private static FakeWorldState worldWithAnvil(String name) {
        FakeWorldState world = new FakeWorldState(name);
        world.create();
        world.blockTypes.put(ANVIL_KEY, Material.ANVIL);
        return world;
    }

    private static AnvilInventory anvilTopAt(FakeWorldState world, int x, int y, int z) {
        return fakeAnvilTop(new Location(world.proxy, x, y, z));
    }

    private static AnvilInventory fakeAnvilTop(Location loc) {
        return (AnvilInventory)
                Proxy.newProxyInstance(
                        AnvilInventory.class.getClassLoader(),
                        new Class<?>[] {AnvilInventory.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getLocation":
                                    return loc;
                                case "equals":
                                    return proxy == args[0];
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "toString":
                                    return "FakeAnvilInventory";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static Inventory chestTopAt(Location loc) {
        return (Inventory)
                Proxy.newProxyInstance(
                        Inventory.class.getClassLoader(),
                        new Class<?>[] {Inventory.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getLocation":
                                    return loc;
                                case "equals":
                                    return proxy == args[0];
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "toString":
                                    return "FakeChestInventory";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static Block fakeBlock(FakeWorldState world, int x, int y, int z) {
        return (Block)
                Proxy.newProxyInstance(
                        Block.class.getClassLoader(),
                        new Class<?>[] {Block.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getWorld":
                                    return world.proxy;
                                case "getX":
                                    return x;
                                case "getY":
                                    return y;
                                case "getZ":
                                    return z;
                                case "getType":
                                    return world.materialAt(x, y, z);
                                case "getLocation":
                                    return new Location(world.proxy, x, y, z);
                                case "getRelative":
                                    if (args.length == 3) {
                                        return fakeBlock(
                                                world,
                                                x + (Integer) args[0],
                                                y + (Integer) args[1],
                                                z + (Integer) args[2]);
                                    }
                                    BlockFace face = (BlockFace) args[0];
                                    int distance = (Integer) args[1];
                                    return fakeBlock(
                                            world,
                                            x + face.getModX() * distance,
                                            y + face.getModY() * distance,
                                            z + face.getModZ() * distance);
                                case "equals":
                                    return proxy == args[0];
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "toString":
                                    return "FakeBlock(" + x + "," + y + "," + z + ")";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static Object defaultValue(Class<?> type) {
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

    private static final sun.misc.Unsafe UNSAFE = loadUnsafe();

    private static sun.misc.Unsafe loadUnsafe() {
        try {
            Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (sun.misc.Unsafe) field.get(null);
        } catch (Exception e) {
            throw new AssertionError("Sun Unsafe unavailable", e);
        }
    }

    private static <T> T allocate(Class<T> type) {
        try {
            return type.cast(UNSAFE.allocateInstance(type));
        } catch (Exception e) {
            throw new AssertionError("allocateInstance failed for " + type, e);
        }
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        UNSAFE.putObject(target, UNSAFE.objectFieldOffset(field), value);
    }

    private static final class FakeWorldState {
        final String name;
        final Map<String, Material> blockTypes = new HashMap<>();
        final List<String> blockQueries = new ArrayList<>();
        World proxy;

        FakeWorldState(String name) {
            this.name = name;
        }

        static String key(int x, int y, int z) {
            return x + "," + y + "," + z;
        }

        Material materialAt(int x, int y, int z) {
            return blockTypes.getOrDefault(key(x, y, z), Material.AIR);
        }

        World create() {
            InvocationHandler handler =
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getName":
                                return name;
                            case "getBlockAt":
                                if (args.length == 3) {
                                    int gx = (Integer) args[0];
                                    int gy = (Integer) args[1];
                                    int gz = (Integer) args[2];
                                    blockQueries.add(key(gx, gy, gz));
                                    return fakeBlock(this, gx, gy, gz);
                                }
                                Location loc = (Location) args[0];
                                if (loc == null) {
                                    return null;
                                }
                                blockQueries.add(key(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ()));
                                return fakeBlock(this, loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
                            case "equals":
                                return proxy == args[0];
                            case "hashCode":
                                return System.identityHashCode(proxy);
                            case "toString":
                                return "FakeWorld(" + name + ")";
                            default:
                                return defaultValue(method.getReturnType());
                        }
                    };
            this.proxy =
                    (World)
                            Proxy.newProxyInstance(
                                    World.class.getClassLoader(), new Class<?>[] {World.class}, handler);
            return this.proxy;
        }
    }

    private static final class FakePlayerState {
        final UUID id = UUID.randomUUID();
        final AtomicInteger seq;
        FakeWorldState world;
        Location location;
        Inventory top;
        boolean permissionSet;
        boolean permissionGranted = true;
        int closeCount;
        int closeOrder = -1;
        final List<String> messages = new ArrayList<>();
        Player proxy;

        FakePlayerState(AtomicInteger seq) {
            this.seq = seq;
        }

        Player create() {
            PlayerInventory inventory =
                    (PlayerInventory)
                            Proxy.newProxyInstance(
                                    PlayerInventory.class.getClassLoader(),
                                    new Class<?>[] {PlayerInventory.class},
                                    (proxy, method, args) -> defaultValue(method.getReturnType()));
            InventoryView view =
                    (InventoryView)
                            Proxy.newProxyInstance(
                                    InventoryView.class.getClassLoader(),
                                    new Class<?>[] {InventoryView.class},
                                    (proxy, method, args) -> {
                                        switch (method.getName()) {
                                            case "getTopInventory":
                                                return top;
                                            case "getBottomInventory":
                                                return inventory;
                                            case "equals":
                                                return proxy == args[0];
                                            case "hashCode":
                                                return System.identityHashCode(proxy);
                                            default:
                                                return defaultValue(method.getReturnType());
                                        }
                                    });
            InvocationHandler handler =
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getUniqueId":
                                return id;
                            case "isOnline":
                                return true;
                            case "isDead":
                                return false;
                            case "getGameMode":
                                return GameMode.SURVIVAL;
                            case "getWorld":
                                return world.proxy;
                            case "getLocation":
                                return location;
                            case "getOpenInventory":
                                return view;
                            case "getInventory":
                                return inventory;
                            case "getLevel":
                                return 0;
                            case "getName":
                                return "FakePlayer";
                            case "closeInventory":
                                closeCount++;
                                closeOrder = seq.getAndIncrement();
                                return null;
                            case "sendMessage":
                                Object arg = args == null || args.length == 0 ? null : args[0];
                                messages.add(
                                        arg instanceof Component c
                                                ? PlainTextComponentSerializer.plainText().serialize(c)
                                                : String.valueOf(arg));
                                return null;
                            case "isPermissionSet":
                                return permissionSet;
                            case "hasPermission":
                                return permissionGranted;
                            case "equals":
                                return proxy == args[0];
                            case "hashCode":
                                return System.identityHashCode(proxy);
                            case "toString":
                                return "FakePlayer";
                            default:
                                return defaultValue(method.getReturnType());
                        }
                    };
            this.proxy =
                    (Player)
                            Proxy.newProxyInstance(
                                    Player.class.getClassLoader(), new Class<?>[] {Player.class}, handler);
            return this.proxy;
        }
    }

    /** Concrete shell: Unsafe.allocateInstance cannot allocate the abstract JavaPlugin itself. */
    private static final class DummyJavaPlugin extends JavaPlugin {}

    private static final class Harness {
        final ForgeSessionService service;
        final List<SnapshotPayload> companionPushes = new ArrayList<>();
        final List<SnapshotPayload> classicPushes = new ArrayList<>();
        final AtomicInteger seq = new AtomicInteger();
        int companionPushOrder = -1;

        Harness() throws Exception {
            JavaPlugin plugin = allocate(DummyJavaPlugin.class);
            EnchantBridgeConfig config = new EnchantBridgeConfig(new YamlConfiguration());
            EnchantLoreService lore = allocate(EnchantLoreService.class);
            ForgeEconomyBridge economy = allocate(ForgeEconomyBridge.class);
            setField(economy, "plugin", plugin);
            ForgeWorldStage stage = allocate(ForgeWorldStage.class);
            setField(stage, "plugin", plugin);
            setField(stage, "byAnvil", new ConcurrentHashMap<>());
            setField(stage, "byPlayer", new ConcurrentHashMap<>());
            this.service = new ForgeSessionService(plugin, config, lore, economy, stage);
            service.setSnapshotPusher(
                    (player, snap) -> {
                        companionPushes.add(snap);
                        companionPushOrder = seq.getAndIncrement();
                    });
            service.setClassicGuiUpdater((player, snap) -> classicPushes.add(snap));
        }

        FakePlayerState newPlayer(FakeWorldState world, Location location, Inventory top) {
            FakePlayerState state = new FakePlayerState(seq);
            state.world = world;
            state.location = location;
            state.top = top;
            state.create();
            return state;
        }

        void resetCapture(FakePlayerState... players) {
            companionPushes.clear();
            classicPushes.clear();
            companionPushOrder = -1;
            for (FakePlayerState player : players) {
                player.closeCount = 0;
                player.closeOrder = -1;
                player.messages.clear();
            }
        }
    }
}
