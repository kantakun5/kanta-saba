package dev.fugu.qol.feature.b243c3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Minecart;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.event.vehicle.VehicleUpdateEvent;
import org.junit.jupiter.api.Test;

/** MinecartTrains guard: 8-cart cap, loop/branch rejection, rollback, orphan detach. */
class B243c3MinecartTrainsGuardTest {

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

    /** Minecart proxy backed by an explicit PDC map (coupler value inspection included). */
    static final class FakeCart {
        final UUID id = UUID.randomUUID();
        final Map<NamespacedKey, Object> pdcData = new HashMap<>();
        final World world;

        FakeCart(World world) {
            this.world = world;
        }

        Minecart asMinecart() {
            PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                    B243c3MinecartTrainsGuardTest.class.getClassLoader(),
                    new Class<?>[] {PersistentDataContainer.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "get" -> args == null ? null : pdcData.get(args[0]);
                        case "set" -> {
                            pdcData.put((NamespacedKey) args[0], args[2]);
                            yield null;
                        }
                        case "remove" -> {
                            pdcData.remove(args[0]);
                            yield null;
                        }
                        case "has" -> args != null && pdcData.containsKey(args[0]);
                        case "getKeys" -> Set.copyOf(pdcData.keySet());
                        default -> defaultValue(method.getReturnType());
                    });
            return (Minecart) Proxy.newProxyInstance(
                    B243c3MinecartTrainsGuardTest.class.getClassLoader(),
                    new Class<?>[] {Minecart.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getPersistentDataContainer" -> pdc;
                        case "getWorld" -> world;
                        case "isValid" -> true;
                        case "getLocation" -> new Location(world, 0, 64, 0);
                        default -> defaultValue(method.getReturnType());
                    });
        }

        static final NamespacedKey COUPLER = B243c3MinecartTrainsGuard.COUPLER_KEY;

        String coupler() {
            Object value = pdcData.get(COUPLER);
            return value instanceof String text ? text : null;
        }

        void setCoupler(String value) {
            if (value == null) {
                pdcData.remove(COUPLER);
            } else {
                pdcData.put(COUPLER, value);
            }
        }
    }

    static World fakeWorld() {
        UUID id = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(
                B243c3MinecartTrainsGuardTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "world";
                    case "getUID" -> id;
                    default -> defaultValue(method.getReturnType());
                });
    }

    // ---------- pure graph ----------

    @Test
    void loopDetectionFollowsParentChain() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        Map<UUID, UUID> cycle = Map.of(a, b, b, c, c, a);
        assertTrue(B243c3MinecartTrainsGuard.hasLoop(cycle, a), "A -> B -> C -> A is a loop");
        assertTrue(B243c3MinecartTrainsGuard.hasLoop(cycle, b));
        Map<UUID, UUID> chain = Map.of(a, b, b, c);
        assertFalse(B243c3MinecartTrainsGuard.hasLoop(chain, a));
        assertFalse(B243c3MinecartTrainsGuard.hasLoop(chain, c));
        assertTrue(B243c3MinecartTrainsGuard.hasLoop(Map.of(a, a), a), "self-loop");
        assertFalse(B243c3MinecartTrainsGuard.hasLoop(null, a));
        assertFalse(B243c3MinecartTrainsGuard.hasLoop(chain, null));
        assertFalse(B243c3MinecartTrainsGuard.hasLoop(Map.of(), a));
    }

    @Test
    void branchDetectionFindsSecondChildOfSameParent() {
        UUID parent = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        Map<UUID, UUID> graph = Map.of(first, parent, second, parent);
        assertTrue(B243c3MinecartTrainsGuard.hasBranch(graph, second, parent));
        assertTrue(B243c3MinecartTrainsGuard.hasBranch(graph, first, parent));
        // Only one child pointing at the parent: no branch.
        assertFalse(B243c3MinecartTrainsGuard.hasBranch(Map.of(first, parent), first, parent));
        // Different parents: no branch.
        UUID otherParent = UUID.randomUUID();
        assertFalse(B243c3MinecartTrainsGuard.hasBranch(
                Map.of(first, parent, second, otherParent), second, otherParent));
        assertFalse(B243c3MinecartTrainsGuard.hasBranch(null, first, parent));
        assertFalse(B243c3MinecartTrainsGuard.hasBranch(graph, first, null));
    }

    static Map<UUID, UUID> chainGraph(int carts) {
        List<UUID> ids = new java.util.ArrayList<>();
        for (int i = 0; i < carts; i++) {
            ids.add(UUID.randomUUID());
        }
        Map<UUID, UUID> graph = new HashMap<>();
        for (int i = 1; i < ids.size(); i++) {
            graph.put(ids.get(i), ids.get(i - 1));
        }
        return graph;
    }

    static Set<UUID> allIdsOf(Map<UUID, UUID> graph, UUID seedExtra) {
        Set<UUID> ids = new HashSet<>(graph.keySet());
        ids.addAll(graph.values());
        if (seedExtra != null) {
            ids.add(seedExtra);
        }
        return ids;
    }

    @Test
    void eightCarsAllowedNineRefused() {
        assertEquals(8, B243c3MinecartTrainsGuard.MAX_TRAIN_CARTS);
        Map<UUID, UUID> eight = chainGraph(8);
        UUID head8 = eight.keySet().stream()
                .filter(id -> !eight.containsValue(id))
                .findFirst()
                .orElseThrow();
        int size8 = B243c3MinecartTrainsGuard.componentSize(eight, allIdsOf(eight, null), head8);
        assertEquals(8, size8);
        assertFalse(B243c3MinecartTrainsGuard.exceedsTrainCap(size8), "8 cars exactly is allowed");

        Map<UUID, UUID> nine = chainGraph(9);
        UUID head9 = nine.keySet().stream()
                .filter(id -> !nine.containsValue(id))
                .findFirst()
                .orElseThrow();
        int size9 = B243c3MinecartTrainsGuard.componentSize(nine, allIdsOf(nine, null), head9);
        assertEquals(9, size9);
        assertTrue(B243c3MinecartTrainsGuard.exceedsTrainCap(size9), "9th car is refused");

        assertFalse(B243c3MinecartTrainsGuard.exceedsTrainCap(8));
        assertTrue(B243c3MinecartTrainsGuard.exceedsTrainCap(9));
        assertEquals(0, B243c3MinecartTrainsGuard.componentSize(eight, Set.of(), null));
        assertEquals(1, B243c3MinecartTrainsGuard.componentSize(Map.of(), Set.of(), UUID.randomUUID()));
    }

    @Test
    void componentSizeIgnoresDisconnectedTrains() {
        Map<UUID, UUID> graph = new HashMap<>();
        UUID a1 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        UUID a3 = UUID.randomUUID();
        UUID b1 = UUID.randomUUID();
        UUID b2 = UUID.randomUUID();
        UUID b3 = UUID.randomUUID();
        UUID b4 = UUID.randomUUID();
        UUID b5 = UUID.randomUUID();
        graph.put(a2, a1);
        graph.put(a3, a2);
        graph.put(b2, b1);
        graph.put(b3, b2);
        graph.put(b4, b3);
        graph.put(b5, b4);
        Set<UUID> all = Set.of(a1, a2, a3, b1, b2, b3, b4, b5);
        assertEquals(3, B243c3MinecartTrainsGuard.componentSize(graph, all, a1));
        assertEquals(5, B243c3MinecartTrainsGuard.componentSize(graph, all, b5));
        assertFalse(B243c3MinecartTrainsGuard.exceedsTrainCap(
                B243c3MinecartTrainsGuard.componentSize(graph, all, a3)));
    }

    @Test
    void couplerChangeDetection() {
        assertFalse(B243c3MinecartTrainsGuard.couplerChanged(null, null));
        assertFalse(B243c3MinecartTrainsGuard.couplerChanged("", null));
        assertFalse(B243c3MinecartTrainsGuard.couplerChanged("abc", "abc"));
        assertFalse(B243c3MinecartTrainsGuard.couplerChanged(" abc ", "abc"));
        assertTrue(B243c3MinecartTrainsGuard.couplerChanged(null, "abc"));
        assertTrue(B243c3MinecartTrainsGuard.couplerChanged("abc", null));
        assertTrue(B243c3MinecartTrainsGuard.couplerChanged("abc", "def"));
    }

    @Test
    void orphanDetachRuleMatrix() {
        assertFalse(B243c3MinecartTrainsGuard.shouldDetachCoupler(true, true, true, true, true));
        assertTrue(B243c3MinecartTrainsGuard.shouldDetachCoupler(false, true, true, true, true));
        assertTrue(B243c3MinecartTrainsGuard.shouldDetachCoupler(true, false, false, false, false));
        assertTrue(B243c3MinecartTrainsGuard.shouldDetachCoupler(true, true, false, true, true));
        assertTrue(B243c3MinecartTrainsGuard.shouldDetachCoupler(true, true, true, false, true));
        assertTrue(B243c3MinecartTrainsGuard.shouldDetachCoupler(true, true, true, true, false));
    }

    // ---------- coupler PDC rollback / detach (live, proxied cart) ----------

    @Test
    void rollbackRestoresSnapshotOrRemovesBrokenLink() {
        World world = fakeWorld();
        FakeCart cart = new FakeCart(world);
        Minecart minecart = cart.asMinecart();
        UUID badParent = UUID.randomUUID();
        UUID goodParent = UUID.randomUUID();

        // Snapshot absent -> the bad link written by the plugin is removed again.
        cart.setCoupler(badParent.toString());
        assertEquals(badParent.toString(), B243c3MinecartTrainsGuard.readCoupler(minecart));
        B243c3MinecartTrainsGuard.rollbackCoupler(minecart, null);
        assertEquals(null, cart.coupler());

        // Previously coupled snapshot is restored when the new link is refused.
        cart.setCoupler(badParent.toString());
        B243c3MinecartTrainsGuard.rollbackCoupler(minecart, goodParent.toString());
        assertEquals(goodParent.toString(), cart.coupler());

        // Broken snapshots (self-link / unparseable) are removed instead of restored.
        B243c3MinecartTrainsGuard.rollbackCoupler(minecart, cart.id.toString());
        assertEquals(null, cart.coupler());
        cart.setCoupler(badParent.toString());
        B243c3MinecartTrainsGuard.rollbackCoupler(minecart, "not-a-uuid");
        assertEquals(null, cart.coupler());
    }

    @Test
    void vehicleMoveDetachesCouplerWhoseParentIsGone() {
        World world = fakeWorld();
        FakeCart cart = new FakeCart(world);
        cart.setCoupler(UUID.randomUUID().toString());
        Minecart minecart = cart.asMinecart();
        Location loc = new Location(world, 0, 64, 0);
        VehicleMoveEvent event = new VehicleMoveEvent(minecart, loc, loc);
        B243c3MinecartTrainsGuard guard = new B243c3MinecartTrainsGuard(
                B243c3ProtectionLookupTest.lookupReturning(
                        dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict.UNOWNED));
        guard.onVehicleMove(event);
        assertEquals(null, cart.coupler(), "orphaned coupler is removed before MinecartTrains sees it");
    }

    @Test
    void vehicleMoveDetachesUnparseableCouplerAndLeavesCleanCartAlone() {
        World world = fakeWorld();
        Location loc = new Location(world, 0, 64, 0);
        B243c3MinecartTrainsGuard guard = new B243c3MinecartTrainsGuard(
                B243c3ProtectionLookupTest.lookupReturning(
                        dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict.UNOWNED));

        FakeCart broken = new FakeCart(world);
        broken.setCoupler("junk-value");
        guard.onVehicleMove(new VehicleMoveEvent(broken.asMinecart(), loc, loc));
        assertEquals(null, broken.coupler());

        FakeCart clean = new FakeCart(world);
        guard.onVehicleMove(new VehicleMoveEvent(clean.asMinecart(), loc, loc));
        assertEquals(null, clean.coupler());
    }

    @Test
    void vehicleUpdateDetachesOrphanAndUnparseableCouplers() {
        World world = fakeWorld();
        B243c3MinecartTrainsGuard guard = new B243c3MinecartTrainsGuard(
                B243c3ProtectionLookupTest.lookupReturning(
                        dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict.UNOWNED));

        FakeCart orphan = new FakeCart(world);
        orphan.setCoupler(UUID.randomUUID().toString());
        guard.onVehicleUpdate(new VehicleUpdateEvent(orphan.asMinecart()));
        assertEquals(null, orphan.coupler(), "orphaned coupler is removed on vehicle update too");

        FakeCart broken = new FakeCart(world);
        broken.setCoupler("junk-value");
        guard.onVehicleUpdate(new VehicleUpdateEvent(broken.asMinecart()));
        assertEquals(null, broken.coupler(), "unparseable coupler is removed on vehicle update");

        FakeCart clean = new FakeCart(world);
        guard.onVehicleUpdate(new VehicleUpdateEvent(clean.asMinecart()));
        assertEquals(null, clean.coupler(), "a cart without a coupler is left alone");
    }
}
