package dev.fugu.qol.feature.b243ce2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.junit.jupiter.api.Test;

/** Command &amp; sign guard: WE display gating, SignManager/FuguSignShop protection, OpenInv OP-only. */
class B243ce2CommandAndSignGuardTest {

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

    static World fakeWorld(String name) {
        UUID id = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(
                B243ce2CommandAndSignGuardTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getUID" -> id;
                    default -> defaultValue(method.getReturnType());
                });
    }

    static Block fakeBlock(World world, int x, int y, int z, Material type) {
        return (Block) Proxy.newProxyInstance(
                B243ce2CommandAndSignGuardTest.class.getClassLoader(),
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

    static final class FakePlayerState {
        final UUID id = UUID.randomUUID();
        boolean op;
        Location location;
        Block targetBlock;
        final Set<String> permissions = new LinkedHashSet<>();
        final List<String> messages = new ArrayList<>();

        Player asPlayer() {
            return (Player) Proxy.newProxyInstance(
                    B243ce2CommandAndSignGuardTest.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getName" -> "fugubot1";
                        case "isOp" -> op;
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
        final World world = fakeWorld("world");
        final FakeClassifier classifier = new FakeClassifier();
        final B243ce2FacilityProbe probe = new B243ce2FacilityProbe(classifier, () -> null);
        final FakeFactory weFactory = new FakeFactory();
        final FakeFactory signFactory = new FakeFactory();
        final B243ce2CommandAndSignGuard guard = new B243ce2CommandAndSignGuard(
                probe,
                new B243ce2TransientPermMask(weFactory),
                new B243ce2TransientPermMask(signFactory));

        FakePlayerState player(boolean op) {
            FakePlayerState state = new FakePlayerState();
            state.op = op;
            state.location = new Location(world, 0, 64, 0);
            return state;
        }
    }

    // ---------- WE display ----------

    @Test
    void worldEditDisplayNodeListIsExact() {
        assertEquals(12, B243ce2CommandAndSignGuard.WE_DISPLAY_NODES.size());
        assertEquals(List.of(
                "worldeditdisplay.use",
                "worldeditdisplay.use.settings",
                "worldeditdisplay.use.share",
                "worldeditdisplay.use.share.invite",
                "worldeditdisplay.use.share.accept",
                "worldeditdisplay.use.share.revoke",
                "worldeditdisplay.use.share.unwatch",
                "worldeditdisplay.use.share.list",
                "worldeditdisplay.use.view.list",
                "worldeditdisplay.use.view.label",
                "worldeditdisplay.use.view.label.defaultenable",
                "worldeditdisplay.render.auto-enable"),
                B243ce2CommandAndSignGuard.WE_DISPLAY_NODES);
        for (String node : B243ce2CommandAndSignGuard.WE_DISPLAY_NODES) {
            assertFalse(node.endsWith(".admin"), node);
        }
    }

    @Test
    void canUseWorldEditDisplayMatrix() {
        Fixture fixture = new Fixture();
        assertFalse(B243ce2CommandAndSignGuard.canUseWorldEditDisplay(null));
        assertFalse(B243ce2CommandAndSignGuard.canUseWorldEditDisplay(fixture.player(false).asPlayer()));
        assertTrue(B243ce2CommandAndSignGuard.canUseWorldEditDisplay(fixture.player(true).asPlayer()));

        for (String permission : List.of(
                "worldeditdisplay.admin", "worldedit.*", "worldedit.selection.pos", "worldedit.wand")) {
            FakePlayerState state = fixture.player(false);
            state.permissions.add(permission);
            assertTrue(B243ce2CommandAndSignGuard.canUseWorldEditDisplay(state.asPlayer()), permission);
        }

        FakePlayerState displayOnly = fixture.player(false);
        displayOnly.permissions.add("worldeditdisplay.use");
        assertFalse(B243ce2CommandAndSignGuard.canUseWorldEditDisplay(displayOnly.asPlayer()),
                "a bare use node never grants WE display");
    }

    @Test
    void syncMasksNonHoldersAndReleasesHolders() {
        Fixture fixture = new Fixture();
        FakePlayerState state = fixture.player(false);
        Player player = state.asPlayer();

        assertFalse(fixture.guard.syncWorldEditDisplay(player));
        assertEquals(1, fixture.weFactory.handles.size());
        FakeHandle handle = fixture.weFactory.handles.get(0);
        assertEquals(B243ce2CommandAndSignGuard.WE_DISPLAY_NODES.size(), handle.permissions.size());
        for (String node : B243ce2CommandAndSignGuard.WE_DISPLAY_NODES) {
            assertEquals(Boolean.FALSE, handle.permissions.get(node), node);
        }

        state.permissions.add("worldedit.wand");
        assertTrue(fixture.guard.syncWorldEditDisplay(player));
        assertTrue(handle.removed, "granting WE access releases the mask attachment");

        fixture.guard.onPlayerJoin(new PlayerJoinEvent(
                fixture.player(false).asPlayer(), Component.text("join")));
        assertEquals(2, fixture.weFactory.handles.size(), "join sync masks fresh non-holders");
    }

    // ---------- labels & gates ----------

    @Test
    void commandLabelSets() {
        for (String label : List.of("wedisplay", "worldeditdisplay", "wedisplayreload", "worldeditdisplay:reload")) {
            assertTrue(B243ce2CommandAndSignGuard.isWorldEditDisplayCommandLabel(label), label);
        }
        assertFalse(B243ce2CommandAndSignGuard.isWorldEditDisplayCommandLabel("menu"));
        assertFalse(B243ce2CommandAndSignGuard.isWorldEditDisplayCommandLabel(null));

        assertTrue(B243ce2CommandAndSignGuard.isSignManagerCommandLabel("sign"));
        assertTrue(B243ce2CommandAndSignGuard.isSignManagerCommandLabel("signmanager:sign"));
        assertFalse(B243ce2CommandAndSignGuard.isSignManagerCommandLabel("signshop"));
        assertFalse(B243ce2CommandAndSignGuard.isSignManagerCommandLabel(null));

        for (String label : List.of("openinv", "opinv", "invsee", "inv", "invec", "offlineinv", "offlineec", "openinv:foo")) {
            assertTrue(B243ce2CommandAndSignGuard.isOpenInvCommandLabel(label), label);
        }
        assertFalse(B243ce2CommandAndSignGuard.isOpenInvCommandLabel("openinvx"));
        assertFalse(B243ce2CommandAndSignGuard.isOpenInvCommandLabel("inventory"));
        assertFalse(B243ce2CommandAndSignGuard.isOpenInvCommandLabel(null));
    }

    @Test
    void signAndOpenInvGatesAreOpOnlyWithAdminEscapeHatches() {
        Fixture fixture = new Fixture();
        assertFalse(B243ce2CommandAndSignGuard.canUseSignCommand(null));
        assertFalse(B243ce2CommandAndSignGuard.canUseSignCommand(fixture.player(false).asPlayer()));
        assertTrue(B243ce2CommandAndSignGuard.canUseSignCommand(fixture.player(true).asPlayer()));
        FakePlayerState signAdmin = fixture.player(false);
        signAdmin.permissions.add("signmanager.command.sign.admin");
        assertTrue(B243ce2CommandAndSignGuard.canUseSignCommand(signAdmin.asPlayer()));

        assertFalse(B243ce2CommandAndSignGuard.canUseOpenInv(null));
        assertFalse(B243ce2CommandAndSignGuard.canUseOpenInv(fixture.player(false).asPlayer()));
        assertTrue(B243ce2CommandAndSignGuard.canUseOpenInv(fixture.player(true).asPlayer()));
        FakePlayerState openAdmin = fixture.player(false);
        openAdmin.permissions.add("openinv.admin");
        assertTrue(B243ce2CommandAndSignGuard.canUseOpenInv(openAdmin.asPlayer()));
        FakePlayerState selfOnly = fixture.player(false);
        selfOnly.permissions.add("openinv.self");
        assertFalse(B243ce2CommandAndSignGuard.canUseOpenInv(selfOnly.asPlayer()),
                "openinv.self default:true must never open other inventories");
    }

    // ---------- protected sign edit / click ----------

    @Test
    void protectedSignEditUsesVerdictRule() {
        Fixture fixture = new Fixture();
        Block sign = fakeBlock(fixture.world, 4, 64, 0, Material.OAK_SIGN);
        Player actor = fixture.player(true).asPlayer();
        assertFalse(fixture.guard.isProtectedForSignEdit(sign, actor));

        fixture.classifier.at("world", 4, 64, 0, Verdict.OWNED_BY_SELF);
        assertTrue(fixture.guard.isProtectedForSignEdit(sign, actor),
                "even the shop owner cannot SignManager-edit a shop sign");
        fixture.classifier.at("world", 4, 64, 0, Verdict.UNKNOWN);
        assertTrue(fixture.guard.isProtectedForSignEdit(sign, actor));
        fixture.classifier.at("world", 4, 64, 0, Verdict.OWNED_BY_SYSTEM);
        assertTrue(fixture.guard.isProtectedForSignEdit(sign, actor));

        assertFalse(fixture.guard.isProtectedForSignEdit(null, actor));
        assertTrue(B243ce2CommandAndSignGuard.isSignMaterial(Material.OAK_WALL_SIGN));
        assertTrue(B243ce2CommandAndSignGuard.isSignMaterial(Material.SPRUCE_HANGING_SIGN));
        assertFalse(B243ce2CommandAndSignGuard.isSignMaterial(Material.STONE));
        assertFalse(B243ce2CommandAndSignGuard.isSignMaterial(null));
    }

    @Test
    void protectedSignClickMasksSignManagerButNeverCancels() {
        Fixture fixture = new Fixture();
        fixture.classifier.at("world", 4, 64, 0, Verdict.OWNED_BY_OTHER);
        FakePlayerState state = fixture.player(false);
        Player player = state.asPlayer();
        Block sign = fakeBlock(fixture.world, 4, 64, 0, Material.OAK_SIGN);

        PlayerInteractEvent event = new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_BLOCK, null, sign, BlockFace.NORTH, EquipmentSlot.HAND);
        fixture.guard.onPlayerInteractSignMask(event);
        assertFalse(event.isCancelled(), "SignShop clicks must keep flowing");
        assertEquals(
                Map.of("signmanager.sign.click", false),
                fixture.signFactory.handles.get(0).permissions);

        fixture.guard.onPlayerInteractRelease(event);
        assertTrue(fixture.signFactory.handles.get(0).removed);

        // Unowned sign and protected non-sign blocks are not masked.
        Fixture fixture2 = new Fixture();
        Block plainSign = fakeBlock(fixture2.world, 4, 64, 0, Material.OAK_SIGN);
        fixture2.guard.onPlayerInteractSignMask(new PlayerInteractEvent(
                fixture2.player(false).asPlayer(),
                Action.RIGHT_CLICK_BLOCK, null, plainSign, BlockFace.NORTH, EquipmentSlot.HAND));
        assertTrue(fixture2.signFactory.handles.isEmpty());

        fixture2.classifier.at("world", 5, 64, 0, Verdict.OWNED_BY_SYSTEM);
        Block stone = fakeBlock(fixture2.world, 5, 64, 0, Material.STONE);
        fixture2.guard.onPlayerInteractSignMask(new PlayerInteractEvent(
                fixture2.player(false).asPlayer(),
                Action.RIGHT_CLICK_BLOCK, null, stone, BlockFace.NORTH, EquipmentSlot.HAND));
        assertTrue(fixture2.signFactory.handles.isEmpty());
    }

    @Test
    void quitAndCleanupReleaseBothMasks() {
        Fixture fixture = new Fixture();
        fixture.classifier.at("world", 4, 64, 0, Verdict.OWNED_BY_OTHER);
        FakePlayerState state = fixture.player(false);
        Player player = state.asPlayer();
        fixture.guard.syncWorldEditDisplay(player);
        Block sign = fakeBlock(fixture.world, 4, 64, 0, Material.OAK_SIGN);
        fixture.guard.onPlayerInteractSignMask(new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_BLOCK, null, sign, BlockFace.NORTH, EquipmentSlot.HAND));
        assertEquals(1, fixture.weFactory.handles.size());
        assertEquals(1, fixture.signFactory.handles.size());

        fixture.guard.onPlayerQuit(new PlayerQuitEvent(player, Component.text("quit")));
        assertTrue(fixture.weFactory.handles.get(0).removed);
        assertTrue(fixture.signFactory.handles.get(0).removed);

        fixture.guard.cleanup();
        fixture.guard.cleanup();
    }
}
