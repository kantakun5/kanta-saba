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
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

/** SimpleCarryOn guard: LOW masking, MONITOR release, synthetic stack-trace defence. */
class B243ce2SimpleCarryOnGuardTest {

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
        final Set<UUID> restricted = new LinkedHashSet<>();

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
            return player != null && restricted.contains(player.getUniqueId());
        }

        @Override
        public boolean isWorldGuardBuildDenied(Player player, Location location) {
            return false;
        }
    }

    static World fakeWorld(String name, UUID id) {
        return (World) Proxy.newProxyInstance(
                B243ce2SimpleCarryOnGuardTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getUID" -> id;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    static Block fakeBlock(World world, int x, int y, int z, Material type) {
        return (Block) Proxy.newProxyInstance(
                B243ce2SimpleCarryOnGuardTest.class.getClassLoader(),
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

    static BlockState fakeBlockState(World world, int x, int y, int z, Material type) {
        Block block = fakeBlock(world, x, y, z, type);
        return (BlockState) Proxy.newProxyInstance(
                B243ce2SimpleCarryOnGuardTest.class.getClassLoader(),
                new Class<?>[] {BlockState.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getBlock" -> block;
                    case "getType" -> type;
                    case "getLocation" -> new Location(world, x, y, z);
                    case "getX" -> x;
                    case "getY" -> y;
                    case "getZ" -> z;
                    case "getWorld" -> world;
                    default -> defaultValue(method.getReturnType());
                });
    }

    /**
     * Headless-safe DamageSource proxy: the 4-arg EntityDamageByEntityEvent constructor builds
     * a real DamageSource via DamageType/RegistryAccess, which cannot initialize without a
     * server, so tests pass this proxy through the 5-arg constructor instead.
     */
    static org.bukkit.damage.DamageSource fakeDamageSource() {
        return (org.bukkit.damage.DamageSource) Proxy.newProxyInstance(
                B243ce2SimpleCarryOnGuardTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.damage.DamageSource.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "FakeDamageSource";
                    default -> defaultValue(method.getReturnType());
                });
    }

    static final class FakePlayerState {
        final UUID id = UUID.randomUUID();
        boolean op;
        boolean sneaking;
        Location location;

        Player asPlayer() {
            return (Player) Proxy.newProxyInstance(
                    B243ce2SimpleCarryOnGuardTest.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getName" -> "fugubot2";
                        case "isOp" -> op;
                        case "isSneaking" -> sneaking;
                        case "getLocation" -> location;
                        case "getWorld" -> location == null ? null : location.getWorld();
                        case "isOnline" -> true;
                        case "hasPermission" -> false;
                        case "sendMessage" -> null;
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> defaultValue(method.getReturnType());
                    });
        }
    }

    static Entity fakeEntity(EntityType type, Location location) {
        UUID id = UUID.randomUUID();
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                B243ce2SimpleCarryOnGuardTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKeys" -> Set.of();
                    case "get" -> null;
                    case "has" -> false;
                    default -> defaultValue(method.getReturnType());
                });
        return (Entity) Proxy.newProxyInstance(
                B243ce2SimpleCarryOnGuardTest.class.getClassLoader(),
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
        final World world = fakeWorld("world", UUID.randomUUID());
        final FakeClassifier classifier = new FakeClassifier();
        final B243ce2FacilityProbe probe = new B243ce2FacilityProbe(classifier, () -> null);
        final FakeFactory factory = new FakeFactory();
        final B243ce2TransientPermMask mask = new B243ce2TransientPermMask(factory);
        boolean syntheticStack;

        B243ce2SimpleCarryOnGuard guard() {
            return new B243ce2SimpleCarryOnGuard(probe, mask, () -> syntheticStack);
        }

        FakePlayerState player(boolean op, boolean sneaking) {
            FakePlayerState state = new FakePlayerState();
            state.op = op;
            state.sneaking = sneaking;
            state.location = new Location(world, 0, 64, 0);
            return state;
        }

        FakeHandle onlyHandle() {
            assertEquals(1, factory.handles.size());
            return factory.handles.get(0);
        }
    }

    // ---------- block interact masking ----------

    @Test
    void sneakRightClickOnProtectedBlockMasksAndMonitorReleases() {
        Fixture fixture = new Fixture();
        B243ce2SimpleCarryOnGuard guard = fixture.guard();
        FakePlayerState state = fixture.player(true, true);
        Player player = state.asPlayer();
        Block spawner = fakeBlock(fixture.world, 0, 64, 0, Material.SPAWNER);

        PlayerInteractEvent event = new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_BLOCK, null, spawner, BlockFace.NORTH, EquipmentSlot.HAND);
        guard.onPlayerInteractBlockMask(event);

        FakeHandle handle = fixture.onlyHandle();
        assertEquals(
                Map.of(
                        "simplecarryon.pickup.blocks", false,
                        "simplecarryon.pickup.spawners", false,
                        "simplecarryon.bypass", false),
                handle.permissions);
        assertFalse(event.isCancelled(), "guard masks permissions, never cancels the interact");

        guard.onPlayerInteractRelease(event);
        assertTrue(handle.removed);
        assertFalse(fixture.mask.isAttached(state.id));
    }

    @Test
    void nonSneakingAndUnownedBlocksAreNotMasked() {
        Fixture fixture = new Fixture();
        B243ce2SimpleCarryOnGuard guard = fixture.guard();
        Block spawner = fakeBlock(fixture.world, 0, 64, 0, Material.SPAWNER);
        Block stone = fakeBlock(fixture.world, 1, 64, 0, Material.STONE);

        guard.onPlayerInteractBlockMask(new PlayerInteractEvent(
                fixture.player(false, false).asPlayer(),
                Action.RIGHT_CLICK_BLOCK, null, spawner, BlockFace.NORTH, EquipmentSlot.HAND));
        assertTrue(fixture.factory.handles.isEmpty(), "non-sneaking right-click must not be masked");

        guard.onPlayerInteractBlockMask(new PlayerInteractEvent(
                fixture.player(false, true).asPlayer(),
                Action.RIGHT_CLICK_BLOCK, null, stone, BlockFace.NORTH, EquipmentSlot.HAND));
        assertTrue(fixture.factory.handles.isEmpty(), "unowned stone must not be masked");

        guard.onPlayerInteractBlockMask(new PlayerInteractEvent(
                fixture.player(false, true).asPlayer(),
                Action.RIGHT_CLICK_BLOCK, null, null, BlockFace.NORTH, EquipmentSlot.HAND));
        assertTrue(fixture.factory.handles.isEmpty());
    }

    @Test
    void ownedBySelfChestInteractIsMaskedForOwnerAndOp() {
        Fixture fixture = new Fixture();
        fixture.classifier.at("world", 2, 64, 0, Verdict.OWNED_BY_SELF);
        B243ce2SimpleCarryOnGuard guard = fixture.guard();
        Block chest = fakeBlock(fixture.world, 2, 64, 0, Material.CHEST);

        guard.onPlayerInteractBlockMask(new PlayerInteractEvent(
                fixture.player(true, true).asPlayer(),
                Action.RIGHT_CLICK_BLOCK, null, chest, BlockFace.NORTH, EquipmentSlot.HAND));
        assertEquals(
                Set.of("simplecarryon.pickup.blocks", "simplecarryon.pickup.spawners", "simplecarryon.bypass"),
                fixture.mask.attachedNodes(fixture.factory.handles.isEmpty() ? null : null) == null
                        ? Set.of()
                        : fixture.onlyHandle().permissions.keySet());
    }

    // ---------- entity interact masking ----------

    @Test
    void protectedEntityInteractMasksEntityNodes() {
        Fixture fixture = new Fixture();
        B243ce2SimpleCarryOnGuard guard = fixture.guard();
        FakePlayerState state = fixture.player(false, true);
        Player player = state.asPlayer();
        Location loc = new Location(fixture.world, 0, 64, 0);
        Entity villager = fakeEntity(EntityType.VILLAGER, loc);

        PlayerInteractEntityEvent event =
                new PlayerInteractEntityEvent(player, villager, EquipmentSlot.HAND);
        guard.onPlayerInteractEntityMask(event);
        assertEquals(
                Map.of(
                        "simplecarryon.pickup.entities", false,
                        "simplecarryon.pickup.hostile", false,
                        "simplecarryon.bypass", false),
                fixture.onlyHandle().permissions);

        guard.onPlayerInteractEntityRelease(event);
        assertTrue(fixture.onlyHandle().removed);
    }

    @Test
    void plainAnimalAndNonSneakingEntityAreNotMasked() {
        Fixture fixture = new Fixture();
        B243ce2SimpleCarryOnGuard guard = fixture.guard();
        Location loc = new Location(fixture.world, 0, 64, 0);
        Entity cow = fakeEntity(EntityType.COW, loc);

        guard.onPlayerInteractEntityMask(new PlayerInteractEntityEvent(
                fixture.player(false, true).asPlayer(), cow, EquipmentSlot.HAND));
        assertTrue(fixture.factory.handles.isEmpty());

        Entity villager = fakeEntity(EntityType.VILLAGER, loc);
        guard.onPlayerInteractEntityMask(new PlayerInteractEntityEvent(
                fixture.player(false, false).asPlayer(), villager, EquipmentSlot.HAND));
        assertTrue(fixture.factory.handles.isEmpty(), "non-sneaking must not mask");
    }

    @Test
    void playerTargetInArenaOrRestrictedMasksPlayerNodes() {
        Fixture fixture = new Fixture();
        B243ce2SimpleCarryOnGuard guard = fixture.guard();
        FakePlayerState actor = fixture.player(false, true);

        World arena = fakeWorld("fugu_raid", UUID.randomUUID());
        FakePlayerState arenaTarget = new FakePlayerState();
        arenaTarget.location = new Location(arena, 0, 64, 0);
        guard.onPlayerInteractEntityMask(new PlayerInteractEntityEvent(
                actor.asPlayer(), arenaTarget.asPlayer(), EquipmentSlot.HAND));
        assertEquals(
                Map.of("simplecarryon.pickup.players", false, "simplecarryon.bypass", false),
                fixture.onlyHandle().permissions);
        guard.onPlayerInteractEntityRelease(new PlayerInteractEntityEvent(
                actor.asPlayer(), arenaTarget.asPlayer(), EquipmentSlot.HAND));

        // Restricted actor in a normal world.
        Fixture fixture2 = new Fixture();
        FakePlayerState restrictedActor = fixture2.player(false, true);
        fixture2.classifier.restricted.add(restrictedActor.id);
        FakePlayerState normalTarget = fixture2.player(false, false);
        fixture2.guard().onPlayerInteractEntityMask(new PlayerInteractEntityEvent(
                restrictedActor.asPlayer(), normalTarget.asPlayer(), EquipmentSlot.HAND));
        assertEquals(
                Map.of("simplecarryon.pickup.players", false, "simplecarryon.bypass", false),
                fixture2.onlyHandle().permissions);
    }

    // ---------- synthetic stack guard ----------

    @Test
    void stackContainsSimpleCarryOnMatchesOnlyPluginFrames() {
        assertTrue(B243ce2SimpleCarryOnGuard.stackContainsSimpleCarryOn(
                new String[] {"java.lang.Thread", "de.vexo.simplecarryon.BlockCarrier"}));
        assertFalse(B243ce2SimpleCarryOnGuard.stackContainsSimpleCarryOn(
                new String[] {"org.bukkit.event.Event", "de.example.Other"}));
        assertFalse(B243ce2SimpleCarryOnGuard.stackContainsSimpleCarryOn((String[]) null));
        assertTrue(B243ce2SimpleCarryOnGuard.stackContainsSimpleCarryOn(List.of(
                "de.vexo.simplecarryon.entity.EntityCarrier")));
        assertTrue(B243ce2SimpleCarryOnGuard.stackContainsSimpleCarryOn(new StackTraceElement[] {
            new StackTraceElement("de.vexo.simplecarryon.BlockCarrier", "pickup", "BlockCarrier.java", 42)
        }));
        assertFalse(B243ce2SimpleCarryOnGuard.stackContainsSimpleCarryOn(new StackTraceElement[] {
            new StackTraceElement("org.bukkit.Bukkit", "callEvent", "Bukkit.java", 1)
        }));
    }

    @Test
    void syntheticBlockBreakAndPlaceAreCancelledOnlyFromSimpleCarryOnStack() {
        Fixture fixture = new Fixture();
        B243ce2SimpleCarryOnGuard guard = fixture.guard();
        FakePlayerState state = fixture.player(true, false);
        Player player = state.asPlayer();
        Block spawner = fakeBlock(fixture.world, 0, 64, 0, Material.SPAWNER);
        Block stone = fakeBlock(fixture.world, 1, 64, 0, Material.STONE);

        fixture.syntheticStack = true;
        BlockBreakEvent breakProtected = new BlockBreakEvent(spawner, player);
        guard.onSyntheticBlockBreak(breakProtected);
        assertTrue(breakProtected.isCancelled());

        BlockBreakEvent breakPlain = new BlockBreakEvent(stone, player);
        guard.onSyntheticBlockBreak(breakPlain);
        assertFalse(breakPlain.isCancelled());

        BlockPlaceEvent placeProtected = new BlockPlaceEvent(
                spawner,
                fakeBlockState(fixture.world, 0, 64, 0, Material.AIR),
                stone,
                null,
                player,
                true,
                EquipmentSlot.HAND);
        guard.onSyntheticBlockPlace(placeProtected);
        assertTrue(placeProtected.isCancelled());

        fixture.syntheticStack = false;
        BlockBreakEvent normalBreak = new BlockBreakEvent(spawner, player);
        guard.onSyntheticBlockBreak(normalBreak);
        assertFalse(normalBreak.isCancelled(), "genuine player breaks are handled elsewhere");
    }

    @Test
    void syntheticEntityDamageIsCancelledForProtectedEntitiesOnly() {
        Fixture fixture = new Fixture();
        B243ce2SimpleCarryOnGuard guard = fixture.guard();
        Player player = fixture.player(false, false).asPlayer();
        Location loc = new Location(fixture.world, 0, 64, 0);
        fixture.syntheticStack = true;

        EntityDamageByEntityEvent protectedHit = new EntityDamageByEntityEvent(
                player, fakeEntity(EntityType.VILLAGER, loc), DamageCause.ENTITY_ATTACK, fakeDamageSource(), 0.0);
        guard.onSyntheticEntityDamage(protectedHit);
        assertTrue(protectedHit.isCancelled());

        EntityDamageByEntityEvent plainHit = new EntityDamageByEntityEvent(
                player, fakeEntity(EntityType.COW, loc), DamageCause.ENTITY_ATTACK, fakeDamageSource(), 0.0);
        guard.onSyntheticEntityDamage(plainHit);
        assertFalse(plainHit.isCancelled());

        fixture.syntheticStack = false;
        EntityDamageByEntityEvent genuineHit = new EntityDamageByEntityEvent(
                player, fakeEntity(EntityType.VILLAGER, loc), DamageCause.ENTITY_ATTACK, fakeDamageSource(), 1.0);
        guard.onSyntheticEntityDamage(genuineHit);
        assertFalse(genuineHit.isCancelled());
    }

    @Test
    void quitReleasesMaskAndCleanupIsIdempotent() {
        Fixture fixture = new Fixture();
        B243ce2SimpleCarryOnGuard guard = fixture.guard();
        FakePlayerState state = fixture.player(false, true);
        Player player = state.asPlayer();
        Block spawner = fakeBlock(fixture.world, 0, 64, 0, Material.SPAWNER);
        guard.onPlayerInteractBlockMask(new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_BLOCK, null, spawner, BlockFace.NORTH, EquipmentSlot.HAND));
        assertTrue(fixture.mask.isAttached(state.id));

        guard.onPlayerQuit(new PlayerQuitEvent(player, Component.text("quit")));
        assertTrue(fixture.onlyHandle().removed);
        assertFalse(fixture.mask.isAttached(state.id));

        guard.cleanup();
        guard.cleanup();
    }
}
