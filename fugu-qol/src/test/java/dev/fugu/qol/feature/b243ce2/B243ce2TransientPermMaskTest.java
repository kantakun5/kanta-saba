package dev.fugu.qol.feature.b243ce2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/** Transient/session PermissionAttachment mask: reuse, cumulative nodes, release, cleanup. */
class B243ce2TransientPermMaskTest {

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
                B243ce2TransientPermMaskTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getName" -> "fugubot1";
                    case "isOnline" -> true;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "FakePlayer[fugubot1]";
                    default -> defaultValue(method.getReturnType());
                });
    }

    static final class FakeHandle implements B243ce2TransientPermMask.AttachmentHandle {
        final Map<String, Boolean> permissions = new LinkedHashMap<>();
        boolean removed;
        int removeCalls;

        @Override
        public void setPermission(String node, boolean value) {
            permissions.put(node, value);
        }

        @Override
        public void remove() {
            removed = true;
            removeCalls++;
        }
    }

    static final class FakeFactory implements B243ce2TransientPermMask.AttachmentFactory {
        final List<FakeHandle> handles = new ArrayList<>();
        boolean returnNull;
        boolean throwOnAttach;

        @Override
        public B243ce2TransientPermMask.AttachmentHandle attach(Player player) {
            if (throwOnAttach) {
                throw new IllegalStateException("attach boom");
            }
            if (returnNull) {
                return null;
            }
            FakeHandle handle = new FakeHandle();
            handles.add(handle);
            return handle;
        }
    }

    @Test
    void maskFalseReusesOneAttachmentAndAccumulatesNodes() {
        FakeFactory factory = new FakeFactory();
        B243ce2TransientPermMask mask = new B243ce2TransientPermMask(factory);
        UUID id = UUID.randomUUID();
        Player player = fakePlayer(id);

        assertTrue(mask.maskFalse(player, List.of("simplecarryon.pickup.blocks", "simplecarryon.bypass")));
        assertTrue(mask.maskFalse(player, "chestsorter.middleclick.sort"));

        assertEquals(1, factory.handles.size(), "second mask must reuse the same attachment");
        assertEquals(
                Map.of(
                        "simplecarryon.pickup.blocks", false,
                        "simplecarryon.bypass", false,
                        "chestsorter.middleclick.sort", false),
                factory.handles.get(0).permissions);
        assertTrue(mask.isAttached(id));
        assertEquals(1, mask.size());
        assertEquals(
                Set.of("simplecarryon.pickup.blocks", "simplecarryon.bypass", "chestsorter.middleclick.sort"),
                mask.attachedNodes(id));
    }

    @Test
    void grantTrueSetsTrueCumulatively() {
        FakeFactory factory = new FakeFactory();
        B243ce2TransientPermMask mask = new B243ce2TransientPermMask(factory);
        Player player = fakePlayer(UUID.randomUUID());

        assertTrue(mask.grantTrue(player, List.of("enderchest.boxes.2")));
        assertTrue(mask.grantTrue(player, List.of("enderchest.boxes.3", "enderchest.boxes.4")));

        assertEquals(1, factory.handles.size());
        assertEquals(
                Map.of("enderchest.boxes.2", true, "enderchest.boxes.3", true, "enderchest.boxes.4", true),
                factory.handles.get(0).permissions);
    }

    @Test
    void releaseRemovesAttachmentAndIsIdempotent() {
        FakeFactory factory = new FakeFactory();
        B243ce2TransientPermMask mask = new B243ce2TransientPermMask(factory);
        UUID id = UUID.randomUUID();
        Player player = fakePlayer(id);
        mask.maskFalse(player, "a.node");

        mask.release(player);
        assertTrue(factory.handles.get(0).removed);
        assertEquals(1, factory.handles.get(0).removeCalls);
        assertFalse(mask.isAttached(id));
        assertTrue(mask.attachedNodes(id).isEmpty());
        assertEquals(0, mask.size());

        // Second release (e.g. MONITOR + quit) is a no-op, not an error.
        mask.release(player);
        mask.release(id);
        assertEquals(1, factory.handles.get(0).removeCalls);
    }

    @Test
    void releaseByUuidSupportsQuitPathAndCleanupReleasesEveryone() {
        FakeFactory factory = new FakeFactory();
        B243ce2TransientPermMask mask = new B243ce2TransientPermMask(factory);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        mask.maskFalse(fakePlayer(first), "x.node");
        mask.grantTrue(fakePlayer(second), "y.node");
        assertEquals(2, mask.size());

        mask.release(first);
        assertEquals(1, mask.size());
        assertFalse(factory.handles.get(0).removed == false);
        assertFalse(factory.handles.get(1).removed);

        mask.cleanup();
        assertEquals(0, mask.size());
        assertTrue(factory.handles.get(1).removed);

        // Cleanup with nothing attached (shutdown after quit) stays silent.
        mask.cleanup();
        mask.release((Player) null);
        mask.release((UUID) null);
        assertFalse(mask.isAttached(null));
        assertTrue(mask.attachedNodes(null).isEmpty());
    }

    @Test
    void invalidInputsAndFactoryFailuresNeverAttach() {
        FakeFactory factory = new FakeFactory();
        B243ce2TransientPermMask mask = new B243ce2TransientPermMask(factory);
        Player player = fakePlayer(UUID.randomUUID());

        assertFalse(mask.maskFalse(null, List.of("a.node")));
        assertFalse(mask.maskFalse(player, List.<String>of()));
        assertFalse(mask.maskFalse(player, " ", null));
        assertFalse(mask.grantTrue(player, (List<String>) null));
        assertEquals(0, factory.handles.size());
        assertEquals(0, mask.size());

        factory.returnNull = true;
        assertFalse(mask.maskFalse(player, "a.node"));
        assertEquals(0, mask.size());

        factory.returnNull = false;
        factory.throwOnAttach = true;
        assertFalse(mask.maskFalse(player, "a.node"));
        assertEquals(0, mask.size());
        assertTrue(factory.handles.isEmpty());
    }

    @Test
    void blankNodesAreTrimmedAndSkippedAndNodesAreStripped() {
        FakeFactory factory = new FakeFactory();
        B243ce2TransientPermMask mask = new B243ce2TransientPermMask(factory);
        Player player = fakePlayer(UUID.randomUUID());

        assertTrue(mask.maskFalse(player, List.of("  a.node  ", "", "b.node")));
        assertEquals(Map.of("a.node", false, "b.node", false), factory.handles.get(0).permissions);
        assertEquals(Set.of("a.node", "b.node"), mask.attachedNodes(player.getUniqueId()));
    }
}
