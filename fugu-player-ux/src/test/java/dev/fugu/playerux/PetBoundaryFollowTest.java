package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Wolf;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.potion.PotionEffect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-257 patrol-A regression coverage: backpack/carried pets must not follow their owner into a
 * protected world, and periodic support/species benefits must stay off there, while normal
 * world behaviour (including cross-world backpack follow) is unchanged (G5-M18-03).
 */
class PetBoundaryFollowTest {

    private static Object defaultReturn(Class<?> type) {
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
        if (type == double.class) {
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    private static World worldProxy(String name, UUID uid) {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> name;
                                    case "getUID" -> uid;
                                    case "equals" -> p == a[0];
                                    case "hashCode" -> System.identityHashCode(p);
                                    case "getEnvironment" -> World.Environment.NORMAL;
                                    default -> defaultReturn(m.getReturnType());
                                });
    }

    @SuppressWarnings("unchecked")
    private static PersistentDataContainer pdcProxy(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "set" -> {
                                        store.put((NamespacedKey) args[0], args[2]);
                                        yield null;
                                    }
                                    case "get" -> store.get((NamespacedKey) args[0]);
                                    case "has" -> store.containsKey((NamespacedKey) args[0]);
                                    case "remove" -> {
                                        store.remove((NamespacedKey) args[0]);
                                        yield null;
                                    }
                                    case "getKeys" -> Set.copyOf(store.keySet());
                                    case "isEmpty" -> store.isEmpty();
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    /** Minimal visual-service fixture: overworld owner + wolf pet, raid/nether world proxies. */
    private static final class Fixture {
        final PetGearKeys keys = new PetGearKeys("fuguplayerux");
        final PetGearStore gearStore = new PetGearStore(null, keys);
        final PetRegistryStore registry;
        final Map<UUID, Double> scales = new HashMap<>();
        final Map<UUID, Entity> entities = new HashMap<>();
        final Map<UUID, Player> players = new HashMap<>();
        final Map<UUID, World> worlds = new HashMap<>();
        final World overworld = worldProxy("world", UUID.randomUUID());
        final World raid = worldProxy("fugu_raid", UUID.randomUUID());
        final World nether = worldProxy("world_nether", UUID.randomUUID());
        final AtomicReference<World> ownerWorld = new AtomicReference<>(overworld);
        final UUID ownerId = UUID.randomUUID();
        final UUID wolfId = UUID.randomUUID();
        final Map<NamespacedKey, Object> wolfPdcMap = new HashMap<>();
        final PersistentDataContainer wolfPdc = pdcProxy(wolfPdcMap);
        final List<Location> wolfTeleports = new ArrayList<>();
        final boolean[] gravity = {true};
        final boolean[] silent = {false};
        final boolean[] aware = {true};
        final boolean[] sitting = {false};
        final Player owner;
        final Wolf wolf;
        final PetRecord record;
        final PetVisualService visual;

        Fixture(Path tempDir) {
            registry = new PetRegistryStore(tempDir.resolve("pets.yml"));
            worlds.put(overworld.getUID(), overworld);
            worlds.put(raid.getUID(), raid);
            worlds.put(nether.getUID(), nether);
            scales.put(wolfId, 1.25d);
            record =
                    PetRecord.createNew(
                            wolfId,
                            ownerId,
                            EntityType.WOLF,
                            "ポチ",
                            "world",
                            0,
                            64,
                            0,
                            20.0d,
                            20.0d,
                            Map.of());
            registry.putPet(record);

            PetVisualService.RuntimeBridge bridge =
                    new PetVisualService.RuntimeBridge() {
                        @Override
                        public Double getBaseScale(LivingEntity entity) {
                            return scales.getOrDefault(entity.getUniqueId(), 1.0d);
                        }

                        @Override
                        public void setBaseScale(LivingEntity entity, double value) {
                            scales.put(entity.getUniqueId(), value);
                        }

                        @Override
                        public Entity entity(UUID id) {
                            return entities.get(id);
                        }

                        @Override
                        public Player player(UUID id) {
                            return players.get(id);
                        }

                        @Override
                        public World world(UUID id) {
                            return worlds.get(id);
                        }

                        @Override
                        public List<Display> spawnCarrier(
                                World w,
                                Location anchor,
                                UUID petId,
                                EntityType species,
                                PetGearKeys k,
                                Consumer<Display> preRegister) {
                            return List.of();
                        }
                    };
            visual =
                    new PetVisualService(
                            null, PetRpgSettings.defaults(), keys, gearStore, registry, bridge);

            owner =
                    (Player)
                            Proxy.newProxyInstance(
                                    Player.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (p, m, a) ->
                                            switch (m.getName()) {
                                                case "getUniqueId" -> ownerId;
                                                case "isOnline" -> true;
                                                case "isDead" -> false;
                                                case "getWorld" -> ownerWorld.get();
                                                case "getLocation" ->
                                                        new Location(ownerWorld.get(), 10, 64, 10);
                                                case "getPassengers" -> List.of();
                                                case "getName" -> "Tester";
                                                default -> defaultReturn(m.getReturnType());
                                            });
            players.put(ownerId, owner);

            wolf =
                    (Wolf)
                            Proxy.newProxyInstance(
                                    Wolf.class.getClassLoader(),
                                    new Class<?>[] {Wolf.class, org.bukkit.entity.Sittable.class},
                                    (p, m, a) -> {
                                        switch (m.getName()) {
                                            case "getUniqueId":
                                                return wolfId;
                                            case "getType":
                                                return EntityType.WOLF;
                                            case "isValid":
                                                return true;
                                            case "isDead":
                                                return false;
                                            case "getWorld":
                                                return overworld;
                                            case "getLocation":
                                                return new Location(overworld, 10, 64, 10);
                                            case "teleport":
                                                wolfTeleports.add((Location) a[0]);
                                                return true;
                                            case "getPersistentDataContainer":
                                                return wolfPdc;
                                            case "setGravity":
                                                gravity[0] = (boolean) a[0];
                                                return null;
                                            case "setSilent":
                                                silent[0] = (boolean) a[0];
                                                return null;
                                            case "setCollidable":
                                                return null;
                                            case "setAware":
                                                aware[0] = (boolean) a[0];
                                                return null;
                                            case "isAware":
                                                return aware[0];
                                            case "setSitting":
                                                sitting[0] = (boolean) a[0];
                                                return null;
                                            case "isSitting":
                                                return sitting[0];
                                            case "getFireTicks":
                                                return 0;
                                            default:
                                                return defaultReturn(m.getReturnType());
                                        }
                                    });
            entities.put(wolfId, wolf);
        }
    }

    @Test
    void destinationGuardBlocksProtectedWorldsOnly(@TempDir Path tempDir) {
        Fixture fx = new Fixture(tempDir);
        assertTrue(BoundaryWorldGuard.isBoundaryBlockedForWorld(fx.owner, "fugu_raid"));
        assertTrue(BoundaryWorldGuard.isBoundaryBlockedForWorld(fx.owner, "fugu_hunt_arena"));
        assertTrue(BoundaryWorldGuard.isBoundaryBlockedForWorld(fx.owner, null));
        assertFalse(BoundaryWorldGuard.isBoundaryBlockedForWorld(fx.owner, "world"));
        assertFalse(BoundaryWorldGuard.isBoundaryBlockedForWorld(fx.owner, "world_nether"));
        assertTrue(BoundaryWorldGuard.isBoundaryBlockedForWorld(null, "world"));
    }

    @Test
    void backpackTeleportIntoRaidReleasesWithoutPullingPetIntoRaid(@TempDir Path tempDir) {
        Fixture fx = new Fixture(tempDir);
        assertTrue(fx.visual.startBackpack(fx.owner, fx.wolf));
        assertTrue(fx.visual.isInBackpack(fx.wolf));
        fx.wolfTeleports.clear();

        fx.visual.teleportBackpackOnPlayerMove(
                fx.owner, new Location(fx.raid, 0, 64, 0));

        assertFalse(fx.visual.isInBackpack(fx.wolf));
        assertNull(fx.visual.backpackPetOf(fx.ownerId));
        assertTrue(
                fx.wolfTeleports.isEmpty(),
                "the pet must stay at its origin, never teleport into the raid: " + fx.wolfTeleports);
        assertFalse(fx.wolfPdcMap.containsKey(fx.keys.backpackPet));
        assertEquals(1.25d, fx.scales.get(fx.wolfId), 1.0e-9, "original scale restored");
        assertTrue(fx.gravity[0]);
        assertTrue(fx.aware[0]);
        assertFalse(fx.record.backpack());
        assertNotNull(fx.registry.getPet(fx.wolfId), "ownership/record must be preserved");
    }

    @Test
    void backpackTeleportWithinNormalWorldsStillFollows(@TempDir Path tempDir) {
        Fixture fx = new Fixture(tempDir);
        assertTrue(fx.visual.startBackpack(fx.owner, fx.wolf));
        fx.wolfTeleports.clear();

        fx.visual.teleportBackpackOnPlayerMove(fx.owner, new Location(fx.overworld, 50, 64, 50));
        assertTrue(fx.visual.isInBackpack(fx.wolf));
        assertEquals(1, fx.wolfTeleports.size());

        fx.visual.teleportBackpackOnPlayerMove(fx.owner, new Location(fx.nether, 50, 64, 50));
        assertTrue(fx.visual.isInBackpack(fx.wolf), "nether travel must keep the backpack pet");
        assertEquals("world_nether", fx.wolfTeleports.get(fx.wolfTeleports.size() - 1).getWorld().getName());
    }

    @Test
    void backpackTickReleasesWhenOwnerIsInProtectedWorld(@TempDir Path tempDir) throws Exception {
        Fixture fx = new Fixture(tempDir);
        assertTrue(fx.visual.startBackpack(fx.owner, fx.wolf));
        fx.wolfTeleports.clear();
        fx.ownerWorld.set(fx.raid);

        Method tick = PetVisualService.class.getDeclaredMethod("tickBackpacks");
        tick.setAccessible(true);
        tick.invoke(fx.visual);

        assertFalse(fx.visual.isInBackpack(fx.wolf));
        assertNull(fx.visual.backpackPetOf(fx.ownerId));
        assertTrue(fx.wolfTeleports.isEmpty(), "tick must not pull the pet into the raid");
        assertFalse(fx.record.backpack());
        assertNotNull(fx.registry.getPet(fx.wolfId));
    }

    @Test
    void startBackpackDeniedInProtectedWorld(@TempDir Path tempDir) {
        Fixture fx = new Fixture(tempDir);
        fx.ownerWorld.set(fx.raid);
        assertFalse(fx.visual.startBackpack(fx.owner, fx.wolf));
        assertFalse(fx.visual.isInBackpack(fx.wolf));
    }

    @Test
    void bringPetsOnTeleportIntoRaidLeavesPetsBehind(@TempDir Path tempDir) {
        Fixture fx = new Fixture(tempDir);
        PetRpgService service =
                new PetRpgService(null, null, null, null, null, null, fx.visual);
        List<Location> petTeleports = new ArrayList<>();
        LivingEntity detached =
                (LivingEntity)
                        Proxy.newProxyInstance(
                                LivingEntity.class.getClassLoader(),
                                new Class<?>[] {LivingEntity.class},
                                (p, m, a) -> {
                                    switch (m.getName()) {
                                        case "getUniqueId":
                                            return fx.wolfId;
                                        case "isValid":
                                            return true;
                                        case "isDead":
                                            return false;
                                        case "getWorld":
                                            return fx.overworld;
                                        case "teleport":
                                            petTeleports.add((Location) a[0]);
                                            return true;
                                        default:
                                            return defaultReturn(m.getReturnType());
                                    }
                                });

        service.bringPetsOnTeleport(
                fx.owner,
                new Location(fx.overworld, 10, 64, 10),
                new Location(fx.raid, 0, 64, 0),
                List.of(detached));

        assertTrue(petTeleports.isEmpty(), "detached carried pets must not follow into raid");
    }

    @Test
    void carryAndBackpackActionsDeniedInProtectedWorld(@TempDir Path tempDir) {
        Fixture fx = new Fixture(tempDir);
        fx.ownerWorld.set(fx.raid);
        PetRpgService service = new PetRpgService(null, null, null, null, null, null, fx.visual);

        PetRpgService.ActionResult carry = service.carryPet(fx.owner, fx.wolfId);
        assertFalse(carry.success());
        assertEquals(BoundaryWorldGuard.PET_CARRY_DENIED, carry.message());

        PetRpgService.ActionResult backpack = service.backpackPet(fx.owner, fx.wolfId);
        assertFalse(backpack.success());
        assertEquals(BoundaryWorldGuard.PET_BACKPACK_DENIED, backpack.message());
    }

    private static LivingEntity foxProxy(UUID petId, World world) {
        return (LivingEntity)
                Proxy.newProxyInstance(
                        LivingEntity.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class},
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> petId;
                                    case "getType" -> EntityType.FOX;
                                    case "isValid" -> true;
                                    case "isDead" -> false;
                                    case "getWorld" -> world;
                                    case "getLocation" -> new Location(world, 10, 64, 10);
                                    default -> defaultReturn(m.getReturnType());
                                });
    }

    private static Player potionRecordingOwner(
            UUID ownerId, World world, List<PotionEffect> potions) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (p, m, a) -> {
                            switch (m.getName()) {
                                case "getUniqueId":
                                    return ownerId;
                                case "isOnline":
                                    return true;
                                case "isDead":
                                    return false;
                                case "getWorld":
                                    return world;
                                case "getLocation":
                                    return new Location(world, 10, 64, 10);
                                case "addPotionEffect":
                                    potions.add((PotionEffect) a[0]);
                                    return true;
                                case "getName":
                                    return "Tester";
                                default:
                                    return defaultReturn(m.getReturnType());
                            }
                        });
    }

    private static void invokeSpeciesPassive(Player owner, LivingEntity pet, PetRecord record)
            throws Exception {
        PetRpgService service = new PetRpgService(null, null, null, null, null, null, null);
        Method method =
                PetRpgService.class.getDeclaredMethod(
                        "runPeriodicSpeciesPassive",
                        Player.class,
                        LivingEntity.class,
                        PetRecord.class,
                        long.class);
        method.setAccessible(true);
        method.invoke(service, owner, pet, record, System.currentTimeMillis());
    }

    @Test
    void speciesPassiveAppliesOverworldButNotInProtectedWorlds() throws Exception {
        World overworld = worldProxy("world", UUID.randomUUID());
        World raid = worldProxy("fugu_raid", UUID.randomUUID());
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();

        assertTrue(PetRpgService.isPassiveSuppressed("fugu_raid", "world"));
        assertTrue(PetRpgService.isPassiveSuppressed("world", "fugu_hunt_arena"));
        assertTrue(PetRpgService.isPassiveSuppressed(null, "world"));
        assertFalse(PetRpgService.isPassiveSuppressed("world", "world"));
        assertFalse(PetRpgService.isPassiveSuppressed("world", "world_nether"));

        PetRecord record =
                PetRecord.createNew(
                        petId, ownerId, EntityType.FOX, "キツネ", "world", 10, 64, 10, 20.0d, 20.0d,
                        Map.of());
        record.setBondLevel(20);

        // The overworld-positive path is covered by the pure decision assertions above plus
        // the unchanged post-gate code: exercising it here would initialise
        // PotionEffectType, which needs a live Paper registry unavailable in unit tests.
        // The raid invocations below prove the gate returns before any passive effect.
        List<PotionEffect> raidPotions = new ArrayList<>();
        invokeSpeciesPassive(
                potionRecordingOwner(ownerId, raid, raidPotions), foxProxy(petId, raid), record);
        assertTrue(raidPotions.isEmpty(), "no species passive may apply inside the raid");

        List<PotionEffect> petInRaidPotions = new ArrayList<>();
        invokeSpeciesPassive(
                potionRecordingOwner(ownerId, overworld, petInRaidPotions),
                foxProxy(petId, raid),
                record);
        assertTrue(petInRaidPotions.isEmpty(), "no passive when only the pet is in the raid");
    }
}
