package dev.fugu.qol.feature.b243ce2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.skill.LifeSkillService;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

/** EnderChest progression: explorer-level box thresholds, monotonic session grants, sync hooks. */
class B243ce2EnderchestProgressionGuardTest {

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

    static Player fakePlayer(UUID id) {
        return (Player) Proxy.newProxyInstance(
                B243ce2EnderchestProgressionGuardTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getName" -> "fugubot3";
                    case "isOnline" -> true;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static World fakeWorld() {
        UUID id = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(
                B243ce2EnderchestProgressionGuardTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "world";
                    case "getUID" -> id;
                    default -> defaultValue(method.getReturnType());
                });
    }

    static Block fakeBlock(World world, Material type) {
        return (Block) Proxy.newProxyInstance(
                B243ce2EnderchestProgressionGuardTest.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> type;
                    case "getWorld" -> world;
                    case "getLocation" -> new Location(world, 0, 64, 0);
                    case "getX" -> 0;
                    case "getY" -> 64;
                    case "getZ" -> 0;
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
        final int[] level = {1};
        boolean throwOnLevel;
        final FakeFactory factory = new FakeFactory();
        final B243ce2TransientPermMask mask = new B243ce2TransientPermMask(factory);
        final B243ce2EnderchestProgressionGuard guard = new B243ce2EnderchestProgressionGuard(
                mask,
                playerId -> {
                    if (throwOnLevel) {
                        throw new IllegalStateException("life boom");
                    }
                    return level[0];
                });
        final UUID id = UUID.randomUUID();
        final Player player = fakePlayer(id);
    }

    // ---------- pure thresholds ----------

    @Test
    void explorerLevelThresholdsAreExact() {
        assertEquals(1, B243ce2EnderchestProgressionGuard.boxesForExplorerLevel(1));
        assertEquals(1, B243ce2EnderchestProgressionGuard.boxesForExplorerLevel(29));
        assertEquals(2, B243ce2EnderchestProgressionGuard.boxesForExplorerLevel(30));
        assertEquals(2, B243ce2EnderchestProgressionGuard.boxesForExplorerLevel(59));
        assertEquals(3, B243ce2EnderchestProgressionGuard.boxesForExplorerLevel(60));
        assertEquals(3, B243ce2EnderchestProgressionGuard.boxesForExplorerLevel(99));
        assertEquals(4, B243ce2EnderchestProgressionGuard.boxesForExplorerLevel(100));
        assertEquals(4, B243ce2EnderchestProgressionGuard.boxesForExplorerLevel(150));
        assertEquals(1, B243ce2EnderchestProgressionGuard.boxesForExplorerLevel(0));
        assertEquals(1, B243ce2EnderchestProgressionGuard.boxesForExplorerLevel(-1));

        assertTrue(B243ce2EnderchestProgressionGuard.permissionNodesForBoxes(1).isEmpty());
        assertEquals(
                List.of("enderchest.boxes.2"),
                B243ce2EnderchestProgressionGuard.permissionNodesForBoxes(2));
        assertEquals(
                List.of("enderchest.boxes.2", "enderchest.boxes.3"),
                B243ce2EnderchestProgressionGuard.permissionNodesForBoxes(3));
        assertEquals(
                List.of("enderchest.boxes.2", "enderchest.boxes.3", "enderchest.boxes.4"),
                B243ce2EnderchestProgressionGuard.permissionNodesForBoxes(4));
    }

    @Test
    void lifeBridgeResolvesExplorerLevelAndAbsentService() {
        UUID id = UUID.randomUUID();
        assertEquals(-1, B243ce2LifeBridgeHelper.resolveLevel(null, id));
        assertEquals(-1, B243ce2LifeBridgeHelper.resolveLevel(LifeSkillService.NOOP, null));

        LifeSkillService fake = new LifeSkillService() {
            @Override
            public int getJobLevel(UUID playerId, LifeJobKey job) {
                return job == LifeJobKey.EXPLORER ? 77 : 5;
            }
        };
        assertEquals(77, B243ce2LifeBridgeHelper.resolveLevel(fake, id));
        assertEquals(1, B243ce2LifeBridgeHelper.resolveLevel(LifeSkillService.NOOP, id),
                "NOOP provider reports level 1");
    }

    // ---------- sync behaviour ----------

    @Test
    void syncGrantsCumulativeTrueNodesOnly() {
        Fixture fixture = new Fixture();
        fixture.level[0] = 29;
        assertEquals(1, fixture.guard.syncPlayer(fixture.player));
        assertTrue(fixture.factory.handles.isEmpty(), "baseline box needs no node");

        fixture.level[0] = 30;
        assertEquals(2, fixture.guard.syncPlayer(fixture.player));
        assertEquals(Map.of("enderchest.boxes.2", true), fixture.factory.handles.get(0).permissions);

        fixture.level[0] = 100;
        assertEquals(4, fixture.guard.syncPlayer(fixture.player));
        assertEquals(
                Map.of("enderchest.boxes.2", true, "enderchest.boxes.3", true, "enderchest.boxes.4", true),
                fixture.factory.handles.get(0).permissions);
        for (Boolean value : fixture.factory.handles.get(0).permissions.values()) {
            assertTrue(value, "grants are additive true only (LuckPerms coexistence)");
        }
    }

    @Test
    void grantsAreMonotonicWithinSession() {
        Fixture fixture = new Fixture();
        fixture.level[0] = 60;
        assertEquals(3, fixture.guard.syncPlayer(fixture.player));

        fixture.level[0] = 1;
        assertEquals(3, fixture.guard.syncPlayer(fixture.player), "level drop must not revoke");
        assertEquals(3, fixture.guard.grantedBoxes(fixture.id));
        assertTrue(fixture.factory.handles.get(0).permissions.containsKey("enderchest.boxes.3"));

        fixture.level[0] = -1;
        assertEquals(3, fixture.guard.syncPlayer(fixture.player), "unregistered service keeps grants");

        fixture.throwOnLevel = true;
        assertEquals(3, fixture.guard.syncPlayer(fixture.player), "lookup failure keeps grants");
    }

    @Test
    void syncFailureForFreshPlayerDegradesToBaseline() {
        Fixture fixture = new Fixture();
        fixture.throwOnLevel = true;
        assertEquals(1, fixture.guard.syncPlayer(fixture.player));
        assertEquals(1, fixture.guard.grantedBoxes(fixture.id));
        assertTrue(fixture.factory.handles.isEmpty());
        assertEquals(1, fixture.guard.syncPlayer(null));
        assertEquals(1, fixture.guard.grantedBoxes(null));
    }

    // ---------- sync hooks ----------

    @Test
    void joinAndEnderChestInteractSyncButOtherBlocksDoNot() {
        Fixture fixture = new Fixture();
        fixture.level[0] = 30;
        fixture.guard.onPlayerJoin(new PlayerJoinEvent(fixture.player, Component.text("join")));
        assertEquals(2, fixture.guard.grantedBoxes(fixture.id));

        Fixture fixture2 = new Fixture();
        fixture2.level[0] = 60;
        World world = fakeWorld();
        fixture2.guard.onPlayerInteract(new PlayerInteractEvent(
                fixture2.player,
                Action.RIGHT_CLICK_BLOCK,
                null,
                fakeBlock(world, Material.STONE),
                BlockFace.NORTH,
                EquipmentSlot.HAND));
        assertEquals(1, fixture2.guard.grantedBoxes(fixture2.id), "non-ender-chest blocks do not sync");

        fixture2.guard.onPlayerInteract(new PlayerInteractEvent(
                fixture2.player,
                Action.RIGHT_CLICK_BLOCK,
                null,
                fakeBlock(world, Material.ENDER_CHEST),
                BlockFace.NORTH,
                EquipmentSlot.HAND));
        assertEquals(3, fixture2.guard.grantedBoxes(fixture2.id));
    }

    @Test
    void enderCommandLabelsAreRecognised() {
        assertTrue(B243ce2EnderchestProgressionGuard.isEnderChestCommandLabel("ec"));
        assertTrue(B243ce2EnderchestProgressionGuard.isEnderChestCommandLabel("enderchest"));
        assertTrue(B243ce2EnderchestProgressionGuard.isEnderChestCommandLabel("enderchest:ec"));
        assertTrue(B243ce2EnderchestProgressionGuard.isEnderChestCommandLabel("enderchest:enderchest"));
        assertFalse(B243ce2EnderchestProgressionGuard.isEnderChestCommandLabel("menu"));
        assertFalse(B243ce2EnderchestProgressionGuard.isEnderChestCommandLabel(null));
    }

    @Test
    void quitReleasesSessionAndCleanupClearsCache() {
        Fixture fixture = new Fixture();
        fixture.level[0] = 100;
        fixture.guard.syncPlayer(fixture.player);
        assertEquals(4, fixture.guard.grantedBoxes(fixture.id));

        fixture.guard.onPlayerQuit(new PlayerQuitEvent(fixture.player, Component.text("quit")));
        assertTrue(fixture.factory.handles.get(0).removed);
        assertEquals(1, fixture.guard.grantedBoxes(fixture.id), "cache resets after quit");

        // Rejoin re-syncs from the live level.
        assertEquals(4, fixture.guard.syncPlayer(fixture.player));
        fixture.guard.cleanup();
        assertEquals(1, fixture.guard.grantedBoxes(fixture.id));
        assertEquals(0, fixture.mask.size());
    }
}
