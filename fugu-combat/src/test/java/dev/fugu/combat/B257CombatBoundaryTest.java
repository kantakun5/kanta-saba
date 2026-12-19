package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.junit.jupiter.api.Test;

/**
 * B-257 regression tests for fugu-combat: B222-D182 (necromancer minion cross-world follow /
 * orphan cleanup) and B222-D184 (training-dummy placement in protected worlds / exactly-once
 * compensation after confirmed consumption).
 */
final class B257CombatBoundaryTest {

    // -------------------------------------------------------------------------------------------------
    // B222-D182: necro minions must never follow the owner into another world (e.g. fugu_raid);
    // they retreat instead, and untracked tagged leftovers are swept on chunk load.
    // -------------------------------------------------------------------------------------------------

    @Test
    void minionCrossWorldFollowIsRefusedInBothDirections() {
        World overworld = worldProxy("world");
        World raid = worldProxy("fugu_raid");
        World nether = worldProxy("world_nether");

        // Owner entered the raid world: a minion left behind must retreat, never warp after them.
        assertTrue(NecroMinionManager.shouldDespawnForCrossWorld(overworld, raid));
        // Minion somehow in the raid world while the owner is outside: retreat as well.
        assertTrue(NecroMinionManager.shouldDespawnForCrossWorld(raid, overworld));
        // Any world change (not only raid) retreats: follow-teleport across worlds is banned.
        assertTrue(NecroMinionManager.shouldDespawnForCrossWorld(overworld, nether));
        // Fail-closed: an unknown world on either side also retreats.
        assertTrue(NecroMinionManager.shouldDespawnForCrossWorld(null, overworld));
        assertTrue(NecroMinionManager.shouldDespawnForCrossWorld(overworld, null));
        assertTrue(NecroMinionManager.shouldDespawnForCrossWorld(null, null));
        // Same world: normal following/tracking continues.
        assertFalse(NecroMinionManager.shouldDespawnForCrossWorld(overworld, overworld));
        assertTrue(NecroMinionManager.isSameWorldForFollow(raid, raid));
        assertFalse(NecroMinionManager.isSameWorldForFollow(raid, overworld));
    }

    @Test
    void minionSpawnIsAllowedOnlyInTheOwnersOwnWorld() {
        World overworld = worldProxy("world");
        World raid = worldProxy("fugu_raid");

        assertTrue(NecroMinionManager.canSpawnMinionInWorld(overworld, overworld));
        assertFalse(NecroMinionManager.canSpawnMinionInWorld(overworld, raid));
        assertFalse(NecroMinionManager.canSpawnMinionInWorld(raid, overworld));
        assertFalse(NecroMinionManager.canSpawnMinionInWorld(null, overworld));
        assertFalse(NecroMinionManager.canSpawnMinionInWorld(overworld, null));
    }

    @Test
    void orphanMinionSweepRemovesOnlyUntrackedTaggedEntities() {
        UUID trackedId = UUID.randomUUID();
        AtomicBoolean trackedRemoved = new AtomicBoolean(false);
        AtomicBoolean orphanRemoved = new AtomicBoolean(false);
        AtomicBoolean plainRemoved = new AtomicBoolean(false);

        Entity tracked = entityProxy(trackedId, Set.of(NecroMinionManager.TAG_MINION), trackedRemoved);
        Entity orphan = entityProxy(UUID.randomUUID(), Set.of(NecroMinionManager.TAG_MINION), orphanRemoved);
        Entity plain = entityProxy(UUID.randomUUID(), Set.of(), plainRemoved);

        int removed =
                NecroMinionManager.removeOrphanMinions(
                        List.of(tracked, orphan, plain), entityId -> entityId.equals(trackedId));

        assertEquals(1, removed);
        assertFalse(trackedRemoved.get(), "tracked minions must survive the sweep");
        assertTrue(orphanRemoved.get(), "untracked tagged minion (orphan) must be removed");
        assertFalse(plainRemoved.get(), "non-minion entities must never be removed");
        // Null-tolerant by contract (defensive against odd event payloads).
        assertEquals(0, NecroMinionManager.removeOrphanMinions(null, id -> false));
        assertFalse(NecroMinionManager.isOrphanMinion(null, id -> false));
    }

    // -------------------------------------------------------------------------------------------------
    // B222-D184: dummy placement is refused in protected worlds before any consumption, allowed
    // on normal ground, and compensated exactly once only after confirmed consumption.
    // -------------------------------------------------------------------------------------------------

    @Test
    void protectedDummyWorldsAreRefusedAndGroundIsAllowed() {
        assertTrue(TrainingDummyService.isProtectedDummyWorld("fugu_raid"));
        assertTrue(TrainingDummyService.isProtectedDummyWorld("fugu_raid_3"));
        assertTrue(TrainingDummyService.isProtectedDummyWorld("FUGU_RAID"));
        assertTrue(TrainingDummyService.isProtectedDummyWorld("fugu_hunt_arena"));
        assertFalse(TrainingDummyService.isProtectedDummyWorld("world"));
        assertFalse(TrainingDummyService.isProtectedDummyWorld("world_nether"));
        // Unknown world fails closed.
        assertTrue(TrainingDummyService.isProtectedDummyWorld(null));
        assertTrue(TrainingDummyService.isProtectedDummyWorld("  "));
    }

    @Test
    void dummyPlacementGateRequiresSameKnownUnprotectedWorld() {
        // Ground control: same normal world is allowed.
        assertTrue(TrainingDummyService.isDummyPlacementAllowed("world", "world"));
        // Protected world: refused even when player and spawn agree.
        assertFalse(TrainingDummyService.isDummyPlacementAllowed("fugu_raid", "fugu_raid"));
        assertFalse(TrainingDummyService.isDummyPlacementAllowed("fugu_raid_2", "fugu_raid_2"));
        // Cross-world (player moved between click and placement): refused.
        assertFalse(TrainingDummyService.isDummyPlacementAllowed("world", "fugu_raid"));
        assertFalse(TrainingDummyService.isDummyPlacementAllowed("fugu_raid", "world"));
        // Unknown side: fail closed.
        assertFalse(TrainingDummyService.isDummyPlacementAllowed(null, "world"));
        assertFalse(TrainingDummyService.isDummyPlacementAllowed("world", null));
        assertFalse(TrainingDummyService.isDummyPlacementAllowed(null, null));
    }

    @Test
    void dummyCompensationRunsOnceAndOnlyAfterConfirmedConsumption() {
        AtomicInteger returns = new AtomicInteger(0);

        // Never consumed: no return at all (prevents duplicating an unconsumed item).
        TrainingDummyService.DummyPlacementConsumption unconsumed =
                new TrainingDummyService.DummyPlacementConsumption();
        assertFalse(unconsumed.compensateOnce(returns::incrementAndGet));
        assertEquals(0, returns.get());
        assertFalse(unconsumed.isCompensated());

        // Confirmed consumption, then interruption: exactly one return, retries are no-ops.
        TrainingDummyService.DummyPlacementConsumption consumed =
                new TrainingDummyService.DummyPlacementConsumption();
        consumed.markConsumed();
        assertTrue(consumed.isConsumed());
        assertTrue(consumed.compensateOnce(returns::incrementAndGet));
        assertEquals(1, returns.get());
        assertTrue(consumed.isCompensated());
        assertFalse(consumed.compensateOnce(returns::incrementAndGet));
        assertFalse(consumed.compensateOnce(returns::incrementAndGet));
        assertEquals(1, returns.get(), "compensation must happen exactly once");
    }

    private static World worldProxy(String name) {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getName" -> name;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "toString" -> "WorldProxy[" + name + "]";
                                    default -> null;
                                });
    }

    private static Entity entityProxy(UUID id, Set<String> tags, AtomicBoolean removedFlag) {
        return (Entity)
                Proxy.newProxyInstance(
                        Entity.class.getClassLoader(),
                        new Class<?>[] {Entity.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getUniqueId" -> {
                                    return id;
                                }
                                case "getScoreboardTags" -> {
                                    return tags;
                                }
                                case "remove" -> {
                                    removedFlag.set(true);
                                    return null;
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                case "hashCode" -> {
                                    return System.identityHashCode(proxy);
                                }
                                case "toString" -> {
                                    return "EntityProxy[" + id + "]";
                                }
                                default -> {
                                    return null;
                                }
                            }
                        });
    }
}
