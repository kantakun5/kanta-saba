package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/** B-243a Wave 1b-2: RaidQolQueryBridge tri-state mapping + Q-17 respawn-right adaptation. */
class RaidQolQueryBridgeTest {

    private static final UUID RAID_WORLD_ID = UUID.randomUUID();
    private static final UUID OVERWORLD_ID = UUID.randomUUID();

    @Test
    void metadataAndExplicitlyDisabledBridge() {
        RaidQolQueryBridge disabled = new RaidQolQueryBridge(null, null, true, 4L);
        assertEquals("FuguRaid", disabled.pluginName());
        assertTrue(disabled.isExplicitlyDisabled());
        assertFalse(disabled.isReady());
        assertEquals(0L, disabled.loadGeneration());
        assertEquals(4L, disabled.registrationGeneration());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                disabled.queryBlock(RAID_WORLD_ID, 0, 64, 0).kind());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                disabled.queryEntity(RAID_WORLD_ID, UUID.randomUUID()).kind());
        assertEquals(
                ActionGuardDecision.ALLOWED,
                disabled.evaluateAction(UUID.randomUUID(), ActionKind.GENERIC_QOL, RAID_WORLD_ID));
        assertEquals(
                RespawnRightDecision.NOT_OVERRIDDEN,
                disabled.evaluateRespawnRight(
                        UUID.randomUUID(),
                        new RespawnContext(RAID_WORLD_ID, 0, 64, 0, OVERWORLD_ID, false, false)));
        assertEquals(
                RetaliationExposure.NONE,
                disabled.inspectDamageRetaliation(UUID.randomUUID()));
    }

    @Test
    void queryBlockRaidWorldOwnedOutsideUnownedUnloadedUnknown() {
        Fixture fixture = new Fixture();
        fixture.worlds.add(RAID_WORLD_ID, "fugu_raid");
        fixture.worlds.add(OVERWORLD_ID, "world");
        RaidQolQueryBridge bridge = fixture.bridge();

        assertTrue(bridge.isReady());
        assertEquals(1L, bridge.loadGeneration());
        assertEquals(OwnershipKind.OWNED, bridge.queryBlock(RAID_WORLD_ID, 10, 64, 10).kind());
        assertEquals("FuguRaid", bridge.queryBlock(RAID_WORLD_ID, 10, 64, 10).ownerPlugin());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED, bridge.queryBlock(OVERWORLD_ID, 10, 64, 10).kind());

        fixture.worlds.loadedChunks.clear();
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(RAID_WORLD_ID, 10, 64, 10).kind());
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(null, 10, 64, 10).kind());
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryBlock(UUID.randomUUID(), 10, 64, 10).kind());
    }

    @Test
    void queryEntityInRaidWorldOwnedOutsideUnownedUnresolvedUnknown() {
        Fixture fixture = new Fixture();
        fixture.worlds.add(RAID_WORLD_ID, "fugu_raid");
        fixture.worlds.add(OVERWORLD_ID, "world");
        UUID inRaid = UUID.randomUUID();
        UUID inOverworld = UUID.randomUUID();
        fixture.entities.put(inRaid, fakeEntity(inRaid, fixture.worlds.byId(RAID_WORLD_ID)));
        fixture.entities.put(
                inOverworld, fakeEntity(inOverworld, fixture.worlds.byId(OVERWORLD_ID)));
        RaidQolQueryBridge bridge = fixture.bridge();

        assertEquals(OwnershipKind.OWNED, bridge.queryEntity(RAID_WORLD_ID, inRaid).kind());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                bridge.queryEntity(OVERWORLD_ID, inOverworld).kind(),
                "loaded entity outside raid world must be PROVEN_UNOWNED");
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryEntity(RAID_WORLD_ID, UUID.randomUUID()).kind());
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryEntity(RAID_WORLD_ID, null).kind());
    }

    @Test
    void notReadyBridgeIsUnknownEverywhere() {
        Fixture fixture = new Fixture();
        fixture.recoveryLoaded = false;
        fixture.loadGeneration = 0L;
        fixture.worlds.add(RAID_WORLD_ID, "fugu_raid");
        RaidQolQueryBridge bridge = fixture.bridge();
        UUID playerId = UUID.randomUUID();

        assertFalse(bridge.isReady());
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(RAID_WORLD_ID, 0, 64, 0).kind());
        assertEquals(
                OwnershipKind.UNKNOWN, bridge.queryEntity(RAID_WORLD_ID, playerId).kind());
        assertEquals(
                ActionGuardDecision.UNKNOWN,
                bridge.evaluateAction(playerId, ActionKind.GENERIC_QOL, RAID_WORLD_ID));
        assertEquals(
                RespawnRightDecision.UNKNOWN,
                bridge.evaluateRespawnRight(
                        playerId, new RespawnContext(RAID_WORLD_ID, 0, 64, 0, false, false)));
        assertEquals(RetaliationExposure.UNKNOWN, bridge.inspectDamageRetaliation(playerId));
    }

    @Test
    void evaluateActionDeniesRaidWorldAndParticipants() {
        Fixture fixture = new Fixture();
        fixture.worlds.add(RAID_WORLD_ID, "fugu_raid");
        fixture.worlds.add(OVERWORLD_ID, "world");
        UUID participant = UUID.randomUUID();
        fixture.participants.add(participant);
        RaidQolQueryBridge bridge = fixture.bridge();

        assertEquals(
                ActionGuardDecision.DENIED,
                bridge.evaluateAction(participant, ActionKind.GENERIC_QOL, RAID_WORLD_ID));
        assertEquals(
                ActionGuardDecision.DENIED,
                bridge.evaluateAction(participant, ActionKind.GENERIC_QOL, OVERWORLD_ID),
                "active participant is denied anywhere");
        assertEquals(
                ActionGuardDecision.ALLOWED,
                bridge.evaluateAction(UUID.randomUUID(), ActionKind.GENERIC_QOL, OVERWORLD_ID));
        assertEquals(
                ActionGuardDecision.UNKNOWN,
                bridge.evaluateAction(participant, ActionKind.GENERIC_QOL, UUID.randomUUID()),
                "unresolvable world must be UNKNOWN");
        assertEquals(
                ActionGuardDecision.UNKNOWN, bridge.evaluateAction(null, ActionKind.GENERIC_QOL, null));
    }

    @Test
    void evaluateRespawnRightMapsLocalSevenConditionDecision() {
        Fixture fixture = new Fixture();
        fixture.worlds.add(RAID_WORLD_ID, "fugu_raid");
        fixture.worlds.add(OVERWORLD_ID, "world");
        UUID playerId = UUID.randomUUID();
        fixture.players.put(playerId, fakePlayer(playerId));
        RaidQolQueryBridge bridge = fixture.bridge();
        RespawnContext context =
                new RespawnContext(OVERWORLD_ID, 1, 64, 1, OVERWORLD_ID, false, false);

        fixture.decision = RaidRunService.RespawnOverrideDecision.ALLOWED;
        assertEquals(
                RespawnRightDecision.NOT_OVERRIDDEN,
                bridge.evaluateRespawnRight(playerId, context),
                "local ALLOWED (no override) maps to NOT_OVERRIDDEN");
        fixture.decision = RaidRunService.RespawnOverrideDecision.DENIED;
        assertEquals(
                RespawnRightDecision.WILL_OVERRIDE,
                bridge.evaluateRespawnRight(playerId, context),
                "local DENIED (raid protection applies) maps to WILL_OVERRIDE");
        fixture.decision = RaidRunService.RespawnOverrideDecision.UNKNOWN;
        assertEquals(
                RespawnRightDecision.UNKNOWN, bridge.evaluateRespawnRight(playerId, context));

        // Respawn world id present but unresolvable -> UNKNOWN (fail-closed).
        fixture.decision = RaidRunService.RespawnOverrideDecision.ALLOWED;
        RespawnContext unknownWorld =
                new RespawnContext(OVERWORLD_ID, 1, 64, 1, UUID.randomUUID(), false, false);
        assertEquals(
                RespawnRightDecision.UNKNOWN,
                bridge.evaluateRespawnRight(playerId, unknownWorld));
        // Player offline/unresolved -> UNKNOWN.
        assertEquals(
                RespawnRightDecision.UNKNOWN,
                bridge.evaluateRespawnRight(UUID.randomUUID(), context));
        assertEquals(RespawnRightDecision.UNKNOWN, bridge.evaluateRespawnRight(playerId, null));
        assertEquals(
                RetaliationExposure.NONE, bridge.inspectDamageRetaliation(playerId));
    }

    private static Entity fakeEntity(UUID id, World world) {
        return (Entity)
                Proxy.newProxyInstance(
                        Entity.class.getClassLoader(),
                        new Class<?>[] {Entity.class},
                        (proxy, method, args) -> {
                            if ("getUniqueId".equals(method.getName())) {
                                return id;
                            }
                            if ("getWorld".equals(method.getName())) {
                                return world;
                            }
                            return defaultReturn(method.getReturnType());
                        });
    }

    private static Player fakePlayer(UUID id) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                "getUniqueId".equals(method.getName()) ? id : defaultReturn(method.getReturnType()));
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }

    private static final class Fixture {
        private final FakeWorlds worlds = new FakeWorlds();
        private final Map<UUID, Entity> entities = new ConcurrentHashMap<>();
        private final Map<UUID, Player> players = new ConcurrentHashMap<>();
        private final Set<UUID> participants = new HashSet<>();
        private boolean recoveryLoaded = true;
        private long loadGeneration = 1L;
        private RaidRunService.RespawnOverrideDecision decision =
                RaidRunService.RespawnOverrideDecision.ALLOWED;
        private UUID seenRespawnWorldId;
        private UUID seenDeathWorldId;

        RaidQolQueryBridge bridge() {
            return new RaidQolQueryBridge(
                    () -> loadGeneration,
                    () -> recoveryLoaded,
                    world -> world != null && "fugu_raid".equals(world.getName()),
                    participants::contains,
                    (playerId, player, respawnWorld, deathWorld) -> {
                        seenRespawnWorldId = respawnWorld == null ? null : respawnWorld.getUID();
                        seenDeathWorldId = deathWorld == null ? null : deathWorld.getUID();
                        return decision;
                    },
                    1L,
                    false,
                    worlds::byId,
                    (world, cx, cz) -> worlds.isLoaded(world, cx, cz),
                    entities::get,
                    players::get);
        }
    }

    private static final class FakeWorlds {
        private final Map<UUID, World> worlds = new ConcurrentHashMap<>();
        private final Set<String> loadedChunks = new HashSet<>();

        void add(UUID id, String name) {
            World world =
                    (World)
                            Proxy.newProxyInstance(
                                    World.class.getClassLoader(),
                                    new Class<?>[] {World.class},
                                    (proxy, method, args) -> {
                                        if ("getName".equals(method.getName())) {
                                            return name;
                                        }
                                        if ("getUID".equals(method.getName())) {
                                            return id;
                                        }
                                        return defaultReturn(method.getReturnType());
                                    });
            worlds.put(id, world);
            loadedChunks.add(name + "|0|0");
        }

        World byId(UUID id) {
            return id == null ? null : worlds.get(id);
        }

        boolean isLoaded(World world, int cx, int cz) {
            return loadedChunks.contains(world.getName() + "|" + cx + "|" + cz);
        }
    }
}
