package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityCombustByBlockEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.LingeringPotionSplashEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.projectiles.ProjectileSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * P5 Patrol Round 2 runtime contract tests for {@link RaidMobService} (P0-05, P0-06, P1-06..P1-09):
 * 11-archetype spawning, friendly-fire/sunburn/projectile hygiene, active-run-only kill drops with
 * double-payout prevention, 4-room safe-zone protection + intruder return, and owned-only purge.
 */
final class RaidMobServiceTest {
    private static final int FLOOR_Y = 63;
    private static final int INTERIOR_HEIGHT = 4;
    private static final int STRIDE = 16;
    private static final int FLOOR_SEP_X = 256;

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    private static final class TestFileConfiguration extends FileConfiguration {
        @Override
        public String saveToString() {
            return "";
        }

        @Override
        public void loadFromString(String contents) {
            throw new UnsupportedOperationException("read-only test configuration");
        }
    }

    private static final class EquipmentState {
        private ItemStack helmet;
        private ItemStack chestplate;
        private ItemStack leggings;
        private ItemStack boots;
        private ItemStack mainHand;
        private ItemStack offHand;
        private float helmetDropChance = 1.0f;
        private float chestplateDropChance = 1.0f;
        private float leggingsDropChance = 1.0f;
        private float bootsDropChance = 1.0f;
        private float mainHandDropChance = 1.0f;
        private float offHandDropChance = 1.0f;
        private boolean cleared;
    }

    private static final class MobState {
        private final UUID uuid = UUID.randomUUID();
        private final World world;
        private Location location;
        private boolean valid = true;
        private boolean dead;
        private boolean removed;
        private final Set<String> tags = new LinkedHashSet<>();
        private final PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
        private Component customName;
        private boolean customNameVisible;
        private boolean canPickupItems = true;
        private boolean persistent = true;
        private boolean removeWhenFarAway = true;
        private boolean adultSet;
        private boolean canBreakDoors = true;
        private boolean shouldBurnInDay = true;
        private boolean immuneToZombification;
        private boolean patrolLeader = true;
        private boolean canJoinRaid = true;
        private boolean patrolTargetCleared;
        private boolean johnny = true;
        private boolean pillagerInventoryCleared;
        private boolean lootTableCleared;
        private boolean potionEffectsCleared;
        private final Map<Attribute, Double> attributeBases = new HashMap<>();
        private double health;
        private LivingEntity target;
        private final List<Location> teleports = new ArrayList<>();
        private final EquipmentState equipmentState = new EquipmentState();
        private final EntityEquipment equipmentProxy = createEquipmentProxy(equipmentState);

        private MobState(World world, Location location) {
            this.world = world;
            this.location = location.clone();
        }
    }

    private static EntityEquipment createEquipmentProxy(EquipmentState state) {
        return BukkitServerTestSupport.proxy(
                EntityEquipment.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "clear" -> {
                                state.cleared = true;
                                state.helmet = null;
                                state.chestplate = null;
                                state.leggings = null;
                                state.boots = null;
                                state.mainHand = null;
                                state.offHand = null;
                                yield null;
                            }
                            case "setHelmet" -> {
                                state.helmet = (ItemStack) args[0];
                                yield null;
                            }
                            case "getHelmet" -> state.helmet;
                            case "setChestplate" -> {
                                state.chestplate = (ItemStack) args[0];
                                yield null;
                            }
                            case "getChestplate" -> state.chestplate;
                            case "setLeggings" -> {
                                state.leggings = (ItemStack) args[0];
                                yield null;
                            }
                            case "getLeggings" -> state.leggings;
                            case "setBoots" -> {
                                state.boots = (ItemStack) args[0];
                                yield null;
                            }
                            case "getBoots" -> state.boots;
                            case "setItemInMainHand" -> {
                                state.mainHand = (ItemStack) args[0];
                                yield null;
                            }
                            case "getItemInMainHand" -> state.mainHand;
                            case "setItemInOffHand" -> {
                                state.offHand = (ItemStack) args[0];
                                yield null;
                            }
                            case "getItemInOffHand" -> state.offHand;
                            case "setHelmetDropChance" -> {
                                state.helmetDropChance = ((Number) args[0]).floatValue();
                                yield null;
                            }
                            case "getHelmetDropChance" -> state.helmetDropChance;
                            case "setChestplateDropChance" -> {
                                state.chestplateDropChance = ((Number) args[0]).floatValue();
                                yield null;
                            }
                            case "getChestplateDropChance" -> state.chestplateDropChance;
                            case "setLeggingsDropChance" -> {
                                state.leggingsDropChance = ((Number) args[0]).floatValue();
                                yield null;
                            }
                            case "getLeggingsDropChance" -> state.leggingsDropChance;
                            case "setBootsDropChance" -> {
                                state.bootsDropChance = ((Number) args[0]).floatValue();
                                yield null;
                            }
                            case "getBootsDropChance" -> state.bootsDropChance;
                            case "setItemInMainHandDropChance" -> {
                                state.mainHandDropChance = ((Number) args[0]).floatValue();
                                yield null;
                            }
                            case "getItemInMainHandDropChance" -> state.mainHandDropChance;
                            case "setItemInOffHandDropChance" -> {
                                state.offHandDropChance = ((Number) args[0]).floatValue();
                                yield null;
                            }
                            case "getItemInOffHandDropChance" -> state.offHandDropChance;
                            default -> null;
                        });
    }

    private record MockMob(LivingEntity entity, MobState state) {}

    private static MockMob createMockMob(
            Class<? extends LivingEntity> entityClass, World world, Location location) {
        MobState state = new MobState(world, location);
        Inventory pillagerInv =
                BukkitServerTestSupport.proxy(
                        Inventory.class,
                        (m, a) -> {
                            if ("clear".equals(m.getName())) {
                                state.pillagerInventoryCleared = true;
                            }
                            return null;
                        });
        LivingEntity entity =
                BukkitServerTestSupport.proxy(
                        entityClass,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> state.uuid;
                                    case "getWorld" -> state.world;
                                    case "getLocation" -> state.location.clone();
                                    case "isValid" -> state.valid;
                                    case "isDead" -> state.dead;
                                    case "remove" -> {
                                        state.removed = true;
                                        state.valid = false;
                                        yield null;
                                    }
                                    case "addScoreboardTag" -> state.tags.add((String) args[0]);
                                    case "getScoreboardTags" -> state.tags;
                                    case "getPersistentDataContainer" -> state.pdc;
                                    case "customName" -> {
                                        if (args.length == 1) {
                                            state.customName = (Component) args[0];
                                            yield null;
                                        }
                                        yield state.customName;
                                    }
                                    case "setCustomNameVisible" -> {
                                        state.customNameVisible = (Boolean) args[0];
                                        yield null;
                                    }
                                    case "isCustomNameVisible" -> state.customNameVisible;
                                    case "setCanPickupItems" -> {
                                        state.canPickupItems = (Boolean) args[0];
                                        yield null;
                                    }
                                    case "getCanPickupItems" -> state.canPickupItems;
                                    case "setPersistent" -> {
                                        state.persistent = (Boolean) args[0];
                                        yield null;
                                    }
                                    case "isPersistent" -> state.persistent;
                                    case "setRemoveWhenFarAway" -> {
                                        state.removeWhenFarAway = (Boolean) args[0];
                                        yield null;
                                    }
                                    case "getRemoveWhenFarAway" -> state.removeWhenFarAway;
                                    case "setAdult" -> {
                                        state.adultSet = true;
                                        yield null;
                                    }
                                    case "setCanBreakDoors" -> {
                                        state.canBreakDoors = (Boolean) args[0];
                                        yield null;
                                    }
                                    case "setShouldBurnInDay" -> {
                                        state.shouldBurnInDay = (Boolean) args[0];
                                        yield null;
                                    }
                                    case "setImmuneToZombification" -> {
                                        state.immuneToZombification = (Boolean) args[0];
                                        yield null;
                                    }
                                    case "setPatrolLeader" -> {
                                        state.patrolLeader = (Boolean) args[0];
                                        yield null;
                                    }
                                    case "setCanJoinRaid" -> {
                                        state.canJoinRaid = (Boolean) args[0];
                                        yield null;
                                    }
                                    case "setPatrolTarget" -> {
                                        if (args[0] == null) {
                                            state.patrolTargetCleared = true;
                                        }
                                        yield null;
                                    }
                                    case "setJohnny" -> {
                                        state.johnny = (Boolean) args[0];
                                        yield null;
                                    }
                                    case "getInventory" -> pillagerInv;
                                    case "setLootTable" -> {
                                        if (args[0] == null) {
                                            state.lootTableCleared = true;
                                        }
                                        yield null;
                                    }
                                    case "clearActivePotionEffects" -> {
                                        state.potionEffectsCleared = true;
                                        yield null;
                                    }
                                    case "getAttribute" -> {
                                        Attribute attr = (Attribute) args[0];
                                        yield BukkitServerTestSupport.proxy(
                                                AttributeInstance.class,
                                                (am, aa) ->
                                                        switch (am.getName()) {
                                                            case "getAttribute" -> attr;
                                                            case "setBaseValue" -> {
                                                                state.attributeBases.put(
                                                                        attr,
                                                                        ((Number) aa[0])
                                                                                .doubleValue());
                                                                yield null;
                                                            }
                                                            case "getBaseValue", "getValue" ->
                                                                    state.attributeBases
                                                                            .getOrDefault(
                                                                                    attr, 0.0);
                                                            default -> null;
                                                        });
                                    }
                                    case "setHealth" -> {
                                        state.health = ((Number) args[0]).doubleValue();
                                        yield null;
                                    }
                                    case "getHealth" -> state.health;
                                    case "getEquipment" -> state.equipmentProxy;
                                    case "getTarget" -> state.target;
                                    case "setTarget" -> {
                                        state.target = (LivingEntity) args[0];
                                        yield null;
                                    }
                                    case "teleport" -> {
                                        Location dest = (Location) args[0];
                                        state.teleports.add(dest.clone());
                                        state.location = dest.clone();
                                        yield true;
                                    }
                                    default -> null;
                                });
        return new MockMob(entity, state);
    }

    private record SpawnRecord(CreatureSpawnEvent.SpawnReason reason, MockMob mob) {}

    private record MockWorld(
            World world,
            List<Entity> entities,
            List<LivingEntity> livingEntities,
            List<SpawnRecord> spawns) {}

    @SuppressWarnings("unchecked")
    private static MockWorld createMockWorld(String name) {
        List<Entity> entities = new ArrayList<>();
        List<LivingEntity> livingEntities = new ArrayList<>();
        List<SpawnRecord> spawns = new ArrayList<>();
        AtomicReference<World> selfRef = new AtomicReference<>();
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getName" -> name;
                                    case "getEntities" -> entities;
                                    case "getLivingEntities" -> livingEntities;
                                    case "getPlayers" -> List.of();
                                    case "getEntitiesByClass" -> List.of();
                                    case "spawn" -> {
                                        Location loc = (Location) args[0];
                                        Class<? extends LivingEntity> clazz =
                                                (Class<? extends LivingEntity>) args[1];
                                        CreatureSpawnEvent.SpawnReason reason;
                                        Consumer<LivingEntity> consumer;
                                        if (args[2] instanceof CreatureSpawnEvent.SpawnReason r) {
                                            reason = r;
                                            consumer = (Consumer<LivingEntity>) args[3];
                                        } else {
                                            consumer = (Consumer<LivingEntity>) args[2];
                                            reason = (CreatureSpawnEvent.SpawnReason) args[3];
                                        }
                                        MockMob created = createMockMob(clazz, selfRef.get(), loc);
                                        if (consumer != null) {
                                            consumer.accept(created.entity());
                                        }
                                        spawns.add(new SpawnRecord(reason, created));
                                        entities.add(created.entity());
                                        livingEntities.add(created.entity());
                                        yield created.entity();
                                    }
                                    default -> null;
                                });
        selfRef.set(world);
        return new MockWorld(world, entities, livingEntities, spawns);
    }

    private static DamageSource damageSource() {
        return BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
    }

    /**
     * Deterministic 2-floor layout containing all four safe room types (ENTRANCE, ELEVATOR, EXIT,
     * SECONDARY_EXIT) plus combat LOOT cells at exact known coordinates.
     */
    private static RaidLayout layoutWithAllSafeRoomTypes() {
        RaidCell entrance = new RaidCell(0, 0, 0);
        RaidCell secondaryExit = new RaidCell(0, 1, 0);
        RaidCell combatFloor0 = new RaidCell(0, 0, 1);
        RaidCell elevatorFloor0 = new RaidCell(0, 1, 1);

        RaidCell combatFloor1 = new RaidCell(1, 0, 0);
        RaidCell lootFloor1 = new RaidCell(1, 1, 0);
        RaidCell exit = new RaidCell(1, 0, 1);
        RaidCell elevatorFloor1 = new RaidCell(1, 1, 1);

        List<RaidCell> cells =
                List.of(
                        entrance,
                        secondaryExit,
                        combatFloor0,
                        elevatorFloor0,
                        combatFloor1,
                        lootFloor1,
                        exit,
                        elevatorFloor1);
        Map<RaidCell, Set<RaidDirection>> connections = new LinkedHashMap<>();
        for (RaidCell cell : cells) {
            connections.put(cell, Set.of());
        }
        Map<RaidCell, RaidModuleType> types = new LinkedHashMap<>();
        types.put(entrance, RaidModuleType.ENTRANCE);
        types.put(secondaryExit, RaidModuleType.SECONDARY_EXIT);
        types.put(combatFloor0, RaidModuleType.LOOT);
        types.put(elevatorFloor0, RaidModuleType.ELEVATOR);
        types.put(combatFloor1, RaidModuleType.CORRIDOR);
        types.put(lootFloor1, RaidModuleType.LOOT);
        types.put(exit, RaidModuleType.EXIT);
        types.put(elevatorFloor1, RaidModuleType.ELEVATOR);

        Map<RaidCell, RaidRoomSize> sizes = new LinkedHashMap<>();
        RaidRoomSize roomSize = new RaidRoomSize(STRIDE, STRIDE);
        for (RaidCell cell : cells) {
            sizes.put(cell, roomSize);
        }
        return new RaidLayout(
                2,
                2,
                2,
                STRIDE,
                STRIDE,
                FLOOR_SEP_X,
                777L,
                entrance,
                exit,
                cells,
                connections,
                types,
                sizes,
                List.of(elevatorFloor0, elevatorFloor1));
    }

    private static RaidBuildPlan buildPlan(RaidLayout layout, List<RaidMobSpec> mobSpawns) {
        RaidBuildBounds moduleBounds =
                new RaidBuildBounds(
                        0, FLOOR_SEP_X + 2 * STRIDE - 1, FLOOR_Y, FLOOR_Y + INTERIOR_HEIGHT + 1, 0, 2 * STRIDE - 1);
        return new RaidBuildPlan(
                layout,
                moduleBounds,
                moduleBounds,
                List.of(moduleBounds),
                List.of(moduleBounds),
                List.of(moduleBounds),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                mobSpawns,
                Set.of(),
                1,
                0L,
                0L);
    }

    private static Location cellCenter(World world, RaidCell cell) {
        int ox = RaidCoordinates.slotOriginX(cell.floor(), cell.x(), STRIDE, FLOOR_SEP_X);
        int oz = RaidCoordinates.slotOriginZ(cell.z(), STRIDE);
        return new Location(world, ox + STRIDE / 2.0, FLOOR_Y + 1, oz + STRIDE / 2.0);
    }

    private static RaidRunSession sessionOf(RaidRunService runService) {
        try {
            Field field = RaidRunService.class.getDeclaredField("session");
            field.setAccessible(true);
            return (RaidRunSession) field.get(runService);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Unable to access RaidRunService.session", ex);
        }
    }

    private record ServiceFixture(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidRunService runService,
            RaidMobService mobService,
            MockWorld raidWorld,
            Server previousServer) {
        void close() {
            worldService.shutdown();
            BukkitServerTestSupport.restore(previousServer);
        }
    }

    private static ServiceFixture createFixture(Path tempDir) {
        Server previous =
                BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidMobService mobService = new RaidMobService(plugin, config);
        RaidLiftService elevator = new RaidLiftService("fugu_raid", 1000L);
        RaidWorldService worldService = new RaidWorldService(plugin, config, elevator, mobService);
        RaidMailboxFallback mailbox =
                new RaidMailboxFallback(
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        RaidRecoveryStore recoveryStore =
                new RaidRecoveryStore(
                        tempDir.resolve("pending-recoveries.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidRunService runService =
                new RaidRunService(plugin, config, worldService, mailbox, recoveryStore, mobService);
        MockWorld raidWorld = createMockWorld("fugu_raid");
        return new ServiceFixture(
                plugin, config, worldService, runService, mobService, raidWorld, previous);
    }

    // ------------------------------------------------------------ 11 archetypes spawn (P0-05 / P1-07)

    @Test
    void spawnPlannedMobsConfiguresAllElevenArchetypesWithCustomReasonTagsPdcFlagsAndDropChances(
            @TempDir Path tempDir) {
        ServiceFixture fixture = createFixture(tempDir);
        try {
            RaidLayout layout = layoutWithAllSafeRoomTypes();
            RaidCell combatCell = new RaidCell(0, 0, 1);
            int ox = RaidCoordinates.slotOriginX(combatCell.floor(), combatCell.x(), STRIDE, FLOOR_SEP_X);
            int oz = RaidCoordinates.slotOriginZ(combatCell.z(), STRIDE);

            List<RaidMobSpec> specs = new ArrayList<>();
            RaidMobArchetype[] archetypes = RaidMobArchetype.values();
            assertEquals(16, archetypes.length);
            for (int i = 0; i < archetypes.length; i++) {
                specs.add(
                        new RaidMobSpec(
                                ox + 2 + (i % 6),
                                FLOOR_Y + 1,
                                oz + 2 + (i / 6),
                                combatCell.floor(),
                                combatCell.x(),
                                combatCell.z(),
                                i,
                                archetypes[i]));
            }
            // Extra spec inside ENTRANCE safe zone must be skipped.
            specs.add(
                    new RaidMobSpec(
                            4, FLOOR_Y + 1, 4, 0, 0, 0, 99, RaidMobArchetype.FACILITY_GUARD_ZOMBIE));

            RaidBuildPlan plan = buildPlan(layout, specs);
            int spawned =
                    fixture.mobService()
                            .spawnPlannedMobs(fixture.raidWorld().world(), layout, plan, "R5-all11", true);
            assertEquals(16, spawned, "all 16 combat archetypes spawn; safe-zone spec is skipped");
            assertEquals(16, fixture.raidWorld().spawns().size());

            Map<RaidMobArchetype, MobState> byArchetype = new EnumMap<>(RaidMobArchetype.class);
            for (SpawnRecord record : fixture.raidWorld().spawns()) {
                assertEquals(
                        CreatureSpawnEvent.SpawnReason.CUSTOM,
                        record.reason(),
                        "every raid mob must spawn with SpawnReason.CUSTOM");
                LivingEntity entity = record.mob().entity();
                MobState state = record.mob().state();
                RaidMobArchetype archetype = RaidMobService.mobArchetype(entity);
                assertNotNull(archetype);
                byArchetype.put(archetype, state);

                assertTrue(RaidMobService.isOwnedRaidMob(entity));
                assertTrue(state.tags.contains(RaidMobService.RAID_MOB_TAG));
                assertEquals(
                        archetype.elite(),
                        state.tags.contains(RaidMobService.RAID_ELITE_TAG),
                        archetype + " elite tag mismatch");
                assertEquals(archetype.elite(), state.customNameVisible);
                assertEquals(Component.text(archetype.jaName()), state.customName);
                assertEquals("R5-all11", RaidMobService.mobRunId(entity));
                assertFalse(state.canPickupItems, archetype + " canPickupItems must be false");
                assertFalse(state.persistent, archetype + " persistent must be false");
                assertFalse(state.removeWhenFarAway, archetype + " removeWhenFarAway must be false");
                assertEquals(archetype.maxHp(), state.attributeBases.get(Attribute.MAX_HEALTH), 1e-9);
                assertEquals(archetype.maxHp(), state.health, 1e-9);
                assertEquals(
                        archetype.attackDamage(),
                        state.attributeBases.get(Attribute.ATTACK_DAMAGE),
                        1e-9);
                assertTrue(state.lootTableCleared);
                assertTrue(state.potionEffectsCleared);

                // All 6 equipment drop chances must be 0.0f.
                EquipmentState eq = state.equipmentState;
                assertTrue(eq.cleared);
                assertEquals(0.0f, eq.helmetDropChance);
                assertEquals(0.0f, eq.chestplateDropChance);
                assertEquals(0.0f, eq.leggingsDropChance);
                assertEquals(0.0f, eq.bootsDropChance);
                assertEquals(0.0f, eq.mainHandDropChance);
                assertEquals(0.0f, eq.offHandDropChance);
                assertNull(eq.offHand);
                if (archetype.mainHand() != null) {
                    assertNotNull(eq.mainHand);
                    assertEquals(archetype.mainHand(), eq.mainHand.getType());
                    if (RaidMobService.isMeleeWeapon(archetype.mainHand())) {
                        Collection<AttributeModifier> mods =
                                eq.mainHand.getItemMeta().getAttributeModifiers(Attribute.ATTACK_DAMAGE);
                        assertNotNull(mods);
                        assertTrue(
                                mods.stream()
                                        .anyMatch(
                                                mod ->
                                                        RaidMobService.ZERO_WEAPON_DAMAGE_KEY.equals(
                                                                mod.getKey())));
                    }
                } else {
                    assertNull(eq.mainHand);
                }

                if (archetype.nonBaby()) {
                    assertTrue(state.adultSet, archetype + " must enforce setAdult()");
                    assertFalse(state.canBreakDoors);
                }
                if (archetype.preventSunburn()) {
                    assertFalse(state.shouldBurnInDay, archetype + " must prevent sunburn");
                }
                if (archetype.immuneToZombification()) {
                    assertTrue(
                            state.immuneToZombification,
                            archetype + " Piglin must setImmuneToZombification(true)");
                }
                if (archetype.raiderNonPatrol()) {
                    assertFalse(state.patrolLeader, archetype + " Raider must setPatrolLeader(false)");
                    assertFalse(state.canJoinRaid, archetype + " Raider must setCanJoinRaid(false)");
                    assertTrue(state.patrolTargetCleared);
                }
                assertTrue(fixture.mobService().homeLocations().containsKey(state.uuid));
            }
            assertEquals(16, byArchetype.size(), "all 16 distinct archetypes must be verified");
            assertTrue(byArchetype.get(RaidMobArchetype.VAULT_PIGLIN_BRUTE).immuneToZombification);
            assertTrue(byArchetype.get(RaidMobArchetype.ELITE_FORGE_CHAMPION).immuneToZombification);
            assertFalse(byArchetype.get(RaidMobArchetype.ARCHIVE_PILLAGER).patrolLeader);
            assertFalse(byArchetype.get(RaidMobArchetype.ARCHIVE_PILLAGER).canJoinRaid);
            assertTrue(byArchetype.get(RaidMobArchetype.ARCHIVE_PILLAGER).pillagerInventoryCleared);
            assertFalse(byArchetype.get(RaidMobArchetype.VAULT_VINDICATOR).patrolLeader);
            assertFalse(byArchetype.get(RaidMobArchetype.VAULT_VINDICATOR).canJoinRaid);
            assertFalse(byArchetype.get(RaidMobArchetype.VAULT_VINDICATOR).johnny);
        } finally {
            fixture.close();
        }
    }

    // ------------------------------------------------------------ Friendly-fire, sunburn, projectiles (P1-06 / P1-07)

    @Test
    void friendlyFireDirectAndArrowTargetSunburnAndProjectileCleanupWork(@TempDir Path tempDir) {
        ServiceFixture fixture = createFixture(tempDir);
        try {
            Location loc = new Location(fixture.raidWorld().world(), 8, FLOOR_Y + 1, 24);
            MockMob skeleton = createMockMob(org.bukkit.entity.Skeleton.class, fixture.raidWorld().world(), loc);
            MockMob zombie = createMockMob(Zombie.class, fixture.raidWorld().world(), loc);
            RaidMobService.configureMob(
                    skeleton.entity(), RaidMobArchetype.FACILITY_MINER_SKELETON, "R5-ff");
            RaidMobService.configureMob(
                    zombie.entity(), RaidMobArchetype.FACILITY_GUARD_ZOMBIE, "R5-ff");

            // 1. Direct mob-on-mob damage -> cancelled
            EntityDamageByEntityEvent melee =
                    new EntityDamageByEntityEvent(
                            zombie.entity(),
                            skeleton.entity(),
                            EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                            damageSource(),
                            4.0);
            fixture.mobService().onEntityDamageByEntity(melee);
            assertTrue(melee.isCancelled());

            // 2. Projectile launch tags arrow with runId PDC & DISALLOWED pickup
            PersistentDataContainer arrowPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            AtomicReference<AbstractArrow.PickupStatus> pickupStatus = new AtomicReference<>();
            AtomicBoolean arrowRemoved = new AtomicBoolean();
            AbstractArrow ownedArrow =
                    BukkitServerTestSupport.proxy(
                            AbstractArrow.class,
                            (method, args) ->
                                    switch (method.getName()) {
                                        case "getShooter" -> (ProjectileSource) skeleton.entity();
                                        case "getPersistentDataContainer" -> arrowPdc;
                                        case "setPickupStatus" -> {
                                            pickupStatus.set((AbstractArrow.PickupStatus) args[0]);
                                            yield null;
                                        }
                                        case "getPickupStatus" -> pickupStatus.get();
                                        case "remove" -> {
                                            arrowRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            fixture.mobService().onProjectileLaunch(new ProjectileLaunchEvent(ownedArrow));
            assertTrue(RaidMobService.isOwnedProjectile(ownedArrow));
            assertEquals("R5-ff", RaidMobService.mobRunId(ownedArrow));
            assertEquals(AbstractArrow.PickupStatus.DISALLOWED, pickupStatus.get());

            // 3. Arrow mob-on-mob damage -> cancelled
            EntityDamageByEntityEvent arrowHitMob =
                    new EntityDamageByEntityEvent(
                            ownedArrow,
                            zombie.entity(),
                            EntityDamageEvent.DamageCause.PROJECTILE,
                            damageSource(),
                            3.0);
            fixture.mobService().onEntityDamageByEntity(arrowHitMob);
            assertTrue(arrowHitMob.isCancelled());

            // 4. Mob-on-mob targeting -> cancelled & target cleared
            EntityTargetLivingEntityEvent mobTargetMob =
                    new EntityTargetLivingEntityEvent(
                            zombie.entity(),
                            skeleton.entity(),
                            EntityTargetEvent.TargetReason.CLOSEST_ENTITY);
            fixture.mobService().onEntityTarget(mobTargetMob);
            assertTrue(mobTargetMob.isCancelled());
            assertNull(mobTargetMob.getTarget());

            // 5. Sunlight combustion cancelled; block/entity fire still allowed
            EntityCombustEvent sunburn = new EntityCombustEvent(zombie.entity(), 8.0f);
            fixture.mobService().onEntityCombust(sunburn);
            assertTrue(sunburn.isCancelled());

            Block fireBlock = BukkitServerTestSupport.proxy(Block.class, (m, a) -> null);
            EntityCombustByBlockEvent blockBurn =
                    new EntityCombustByBlockEvent(fireBlock, zombie.entity(), 5.0f);
            fixture.mobService().onEntityCombust(blockBurn);
            assertFalse(blockBurn.isCancelled());

            Player player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) -> "getWorld".equals(m.getName()) ? fixture.raidWorld().world() : null);
            EntityCombustByEntityEvent playerFireAspect =
                    new EntityCombustByEntityEvent(player, zombie.entity(), 5.0f);
            fixture.mobService().onEntityCombust(playerFireAspect);
            assertFalse(playerFireAspect.isCancelled());

            // 6. Owned AbstractArrow removed on ProjectileHitEvent; foreign arrow untouched
            fixture.mobService().onProjectileHit(new ProjectileHitEvent(ownedArrow));
            assertTrue(arrowRemoved.get());

            AtomicBoolean foreignArrowRemoved = new AtomicBoolean();
            PersistentDataContainer emptyPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            AbstractArrow foreignArrow =
                    BukkitServerTestSupport.proxy(
                            AbstractArrow.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getPersistentDataContainer" -> emptyPdc;
                                        case "remove" -> {
                                            foreignArrowRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            fixture.mobService().onProjectileHit(new ProjectileHitEvent(foreignArrow));
            assertFalse(foreignArrowRemoved.get());
        } finally {
            fixture.close();
        }
    }

    // ------------------------------------------------------------ EntityDeathEvent drops (P0-06 / P1-08)

    @Test
    void entityDeathDropsTaggedLootOncePerActiveRunAndSuppressesStaleInactiveAndStopped(
            @TempDir Path tempDir) {
        ServiceFixture fixture = createFixture(tempDir);
        try {
            RaidLayout layout = layoutWithAllSafeRoomTypes();
            RaidCell combatCell = new RaidCell(0, 0, 1);
            int ox = RaidCoordinates.slotOriginX(combatCell.floor(), combatCell.x(), STRIDE, FLOOR_SEP_X);
            int oz = RaidCoordinates.slotOriginZ(combatCell.z(), STRIDE);
            RaidBuildPlan plan =
                    buildPlan(
                            layout,
                            List.of(
                                    new RaidMobSpec(
                                            ox + 4,
                                            FLOOR_Y + 1,
                                            oz + 4,
                                            0,
                                            0,
                                            1,
                                            0,
                                            RaidMobArchetype.ELITE_VAULT_KNIGHT),
                                    new RaidMobSpec(
                                            ox + 6,
                                            FLOOR_Y + 1,
                                            oz + 4,
                                            0,
                                            0,
                                            1,
                                            1,
                                            RaidMobArchetype.FACILITY_GUARD_ZOMBIE)));
            assertEquals(
                    2,
                    fixture.mobService()
                            .spawnPlannedMobs(fixture.raidWorld().world(), layout, plan, "R5-live", true));
            LivingEntity knight = fixture.raidWorld().spawns().get(0).mob().entity();
            LivingEntity guard = fixture.raidWorld().spawns().get(1).mob().entity();

            RaidRunSession session = sessionOf(fixture.runService());
            session.beginStarting("R5-live", 1L, 1L);
            session.activate(1200);

            // 1. Active matching mob death -> vanilla drops cleared, XP=0, tagged P5 loot generated
            List<ItemStack> firstDrops = new ArrayList<>();
            firstDrops.add(new ItemStack(Material.BONE, 3));
            EntityDeathEvent firstDeath = new EntityDeathEvent(knight, damageSource(), firstDrops, 25);
            fixture.mobService().onEntityDeath(firstDeath);
            assertEquals(0, firstDeath.getDroppedExp());
            assertFalse(firstDrops.isEmpty(), "active-run kill must produce guaranteed treasure drop");
            assertTrue(
                    firstDrops.stream().noneMatch(s -> s.getType() == Material.BONE),
                    "vanilla drops must be cleared");
            assertTrue(
                    firstDrops.stream().anyMatch(s -> s.getType() == Material.DIAMOND),
                    "ELITE_VAULT_KNIGHT guaranteed DIAMOND drop must be present");
            for (ItemStack drop : firstDrops) {
                assertTrue(RaidLootTag.isRaidLoot(drop));
                assertTrue(RaidLootTag.isCurrentRunLoot(drop, "R5-live"));
            }

            // 2. Duplicate death for the exact same mob UUID -> 0 drops (double-payout prevention)
            List<ItemStack> duplicateDrops = new ArrayList<>();
            duplicateDrops.add(new ItemStack(Material.BONE, 1));
            EntityDeathEvent duplicateDeath =
                    new EntityDeathEvent(knight, damageSource(), duplicateDrops, 15);
            fixture.mobService().onEntityDeath(duplicateDeath);
            assertTrue(duplicateDrops.isEmpty(), "second death for same UUID must pay out 0");
            assertEquals(0, duplicateDeath.getDroppedExp());

            // 3. Stale runId mob dies during active run -> 0 drops
            MockMob staleMob =
                    createMockMob(
                            Zombie.class,
                            fixture.raidWorld().world(),
                            new Location(fixture.raidWorld().world(), ox + 5, FLOOR_Y + 1, oz + 5));
            RaidMobService.configureMob(
                    staleMob.entity(), RaidMobArchetype.FACILITY_GUARD_ZOMBIE, "R4-old");
            List<ItemStack> staleDrops = new ArrayList<>();
            staleDrops.add(new ItemStack(Material.ROTTEN_FLESH, 2));
            EntityDeathEvent staleDeath =
                    new EntityDeathEvent(staleMob.entity(), damageSource(), staleDrops, 10);
            fixture.mobService().onEntityDeath(staleDeath);
            assertTrue(staleDrops.isEmpty(), "stale runId mob must drop 0 raid items");
            assertEquals(0, staleDeath.getDroppedExp());

            // 4. After stopNewDrops() while run is still active -> 0 drops
            fixture.mobService().stopNewDrops();
            List<ItemStack> stoppedDrops = new ArrayList<>();
            stoppedDrops.add(new ItemStack(Material.ROTTEN_FLESH, 1));
            EntityDeathEvent stoppedDeath =
                    new EntityDeathEvent(guard, damageSource(), stoppedDrops, 10);
            fixture.mobService().onEntityDeath(stoppedDeath);
            assertTrue(stoppedDrops.isEmpty(), "drops after stopNewDrops() must be 0");
            assertEquals(0, stoppedDeath.getDroppedExp());

            // 5. Inactive run (IDLE) even when dropsAllowed=true -> 0 drops
            session.tryBeginFinishing();
            session.finishToIdle();
            fixture.mobService()
                    .spawnPlannedMobs(
                            fixture.raidWorld().world(),
                            layout,
                            buildPlan(
                                    layout,
                                    List.of(
                                            new RaidMobSpec(
                                                    ox + 3,
                                                    FLOOR_Y + 1,
                                                    oz + 3,
                                                    0,
                                                    0,
                                                    1,
                                                    0,
                                                    RaidMobArchetype.FACILITY_GUARD_ZOMBIE))),
                            "R5-idle-check",
                            true);
            LivingEntity idleMob =
                    fixture.raidWorld().spawns().get(fixture.raidWorld().spawns().size() - 1).mob().entity();
            List<ItemStack> idleDrops = new ArrayList<>();
            idleDrops.add(new ItemStack(Material.ROTTEN_FLESH, 1));
            EntityDeathEvent idleDeath = new EntityDeathEvent(idleMob, damageSource(), idleDrops, 10);
            fixture.mobService().onEntityDeath(idleDeath);
            assertTrue(idleDrops.isEmpty(), "inactive run must produce 0 raid drops");
            assertEquals(0, idleDeath.getDroppedExp());

            // 6. Non-owned vanilla mob death -> untouched
            MockMob foreignMob =
                    createMockMob(
                            Zombie.class,
                            fixture.raidWorld().world(),
                            new Location(fixture.raidWorld().world(), ox + 2, FLOOR_Y + 1, oz + 2));
            List<ItemStack> foreignDrops = new ArrayList<>();
            foreignDrops.add(new ItemStack(Material.ROTTEN_FLESH, 2));
            EntityDeathEvent foreignDeath =
                    new EntityDeathEvent(foreignMob.entity(), damageSource(), foreignDrops, 7);
            fixture.mobService().onEntityDeath(foreignDeath);
            assertEquals(1, foreignDrops.size());
            assertEquals(7, foreignDeath.getDroppedExp());
        } finally {
            fixture.close();
        }
    }

    // ------------------------------------------------------------ Safe zones (P1-09)

    @Test
    void safeZonesBlockTargetAndAttackAcrossAllFourRoomTypesAndReturnIntruderToHome(
            @TempDir Path tempDir) {
        ServiceFixture fixture = createFixture(tempDir);
        try {
            RaidLayout layout = layoutWithAllSafeRoomTypes();
            RaidCell combatCell = new RaidCell(0, 0, 1);
            int combatX = RaidCoordinates.slotOriginX(0, 0, STRIDE, FLOOR_SEP_X) + 8;
            int combatZ = RaidCoordinates.slotOriginZ(1, STRIDE) + 8;
            RaidBuildPlan plan =
                    buildPlan(
                            layout,
                            List.of(
                                    new RaidMobSpec(
                                            combatX,
                                            FLOOR_Y + 1,
                                            combatZ,
                                            0,
                                            0,
                                            1,
                                            0,
                                            RaidMobArchetype.VAULT_WITHER_SKELETON)));
            assertEquals(
                    1,
                    fixture.mobService()
                            .spawnPlannedMobs(fixture.raidWorld().world(), layout, plan, "R5-safe", true));
            MockMob mob = fixture.raidWorld().spawns().get(0).mob();
            Location expectedHome = new Location(fixture.raidWorld().world(), combatX + 0.5, FLOOR_Y + 1, combatZ + 0.5);

            assertEquals(5, fixture.mobService().safeZones().size(), "ENTRANCE + 2 ELEVATOR + EXIT + SECONDARY_EXIT");

            List<RaidCell> safeCells =
                    List.of(
                            new RaidCell(0, 0, 0), // ENTRANCE
                            new RaidCell(0, 1, 1), // ELEVATOR
                            new RaidCell(1, 0, 1), // EXIT
                            new RaidCell(0, 1, 0)); // SECONDARY_EXIT
            for (RaidCell safeCell : safeCells) {
                Location safeLoc = cellCenter(fixture.raidWorld().world(), safeCell);
                assertTrue(
                        fixture.mobService().isInSafeZone(safeLoc),
                        layout.type(safeCell) + " must be inside safe zones");
                Player safePlayer =
                        BukkitServerTestSupport.proxy(
                                Player.class,
                                (m, a) ->
                                        switch (m.getName()) {
                                            case "getWorld" -> fixture.raidWorld().world();
                                            case "getLocation" -> safeLoc.clone();
                                            default -> null;
                                        });

                EntityTargetLivingEntityEvent targetEvent =
                        new EntityTargetLivingEntityEvent(
                                mob.entity(), safePlayer, EntityTargetEvent.TargetReason.CLOSEST_PLAYER);
                fixture.mobService().onEntityTarget(targetEvent);
                assertTrue(
                        targetEvent.isCancelled(),
                        layout.type(safeCell) + " must cancel mob targeting");
                assertNull(targetEvent.getTarget());

                EntityDamageByEntityEvent attackEvent =
                        new EntityDamageByEntityEvent(
                                mob.entity(),
                                safePlayer,
                                EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                                damageSource(),
                                9.0);
                fixture.mobService().onEntityDamageByEntity(attackEvent);
                assertTrue(
                        attackEvent.isCancelled(),
                        layout.type(safeCell) + " must cancel mob attack");
            }

            // Combat room player is NOT protected by safe zone.
            Location combatLoc = cellCenter(fixture.raidWorld().world(), combatCell);
            assertFalse(fixture.mobService().isInSafeZone(combatLoc));
            Player combatPlayer =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getWorld" -> fixture.raidWorld().world();
                                        case "getLocation" -> combatLoc.clone();
                                        default -> null;
                                    });
            EntityTargetLivingEntityEvent combatTarget =
                    new EntityTargetLivingEntityEvent(
                            mob.entity(), combatPlayer, EntityTargetEvent.TargetReason.CLOSEST_PLAYER);
            fixture.mobService().onEntityTarget(combatTarget);
            assertFalse(combatTarget.isCancelled());

            // Move mob inside ENTRANCE safe zone and run enforceSafeZones -> returned to home location.
            Location entranceLoc = cellCenter(fixture.raidWorld().world(), new RaidCell(0, 0, 0));
            mob.state().location = entranceLoc.clone();
            mob.state().target = combatPlayer;
            int handled = fixture.mobService().enforceSafeZones(fixture.raidWorld().world());
            assertEquals(1, handled);
            assertNull(mob.state().target, "intruder target must be cleared");
            assertFalse(mob.state().removed, "intruder with valid home must be teleported, not removed");
            assertEquals(1, mob.state().teleports.size());
            assertEquals(expectedHome, mob.state().teleports.get(0));
            assertEquals(expectedHome, mob.state().location);
        } finally {
            fixture.close();
        }
    }

    // ------------------------------------------------------------ Owned-only purge (P0-05 / P1-08)

    @Test
    void purgeOwnedEntitiesRemovesOwnedOnlyAndPreservesSentinelsArmorStandsAndPendingSelfDrops(
            @TempDir Path tempDir) {
        ServiceFixture fixture = createFixture(tempDir);
        try {
            World world = fixture.raidWorld().world();
            Location loc = new Location(world, 20, FLOOR_Y + 1, 20);

            // 1. Owned raid mob (tag + runId + archetype PDC) -> REMOVED
            MockMob ownedMob = createMockMob(Zombie.class, world, loc);
            RaidMobService.configureMob(
                    ownedMob.entity(), RaidMobArchetype.FACILITY_GUARD_ZOMBIE, "R5-purge");

            // 2. Owned projectile (runId PDC) -> REMOVED
            PersistentDataContainer ownedArrowPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            ownedArrowPdc.set(RaidMobService.MOB_RUN_ID_KEY, PersistentDataType.STRING, "R5-purge");
            AtomicBoolean ownedArrowRemoved = new AtomicBoolean();
            AbstractArrow ownedArrow =
                    BukkitServerTestSupport.proxy(
                            AbstractArrow.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getPersistentDataContainer" -> ownedArrowPdc;
                                        case "remove" -> {
                                            ownedArrowRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });

            // 3. Raid loot item on ground -> REMOVED
            ItemStack raidLootStack = RaidLootTag.mark(new ItemStack(Material.GOLD_INGOT, 3), "R5-purge");
            AtomicBoolean raidLootRemoved = new AtomicBoolean();
            PersistentDataContainer raidLootItemPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            Item raidLootItem =
                    BukkitServerTestSupport.proxy(
                            Item.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getItemStack" -> raidLootStack;
                                        case "getPersistentDataContainer" -> raidLootItemPdc;
                                        case "remove" -> {
                                            raidLootRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });

            // 4a. Owned AreaEffectCloud & ExperienceOrb (with MOB_RUN_ID_KEY PDC) -> REMOVED (P1-06)
            PersistentDataContainer ownedCloudPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            ownedCloudPdc.set(RaidMobService.MOB_RUN_ID_KEY, PersistentDataType.STRING, "R5-purge");
            AtomicBoolean ownedCloudRemoved = new AtomicBoolean();
            AreaEffectCloud ownedCloud =
                    BukkitServerTestSupport.proxy(
                            AreaEffectCloud.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getPersistentDataContainer" -> ownedCloudPdc;
                                        case "remove" -> {
                                            ownedCloudRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            PersistentDataContainer ownedOrbPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            ownedOrbPdc.set(RaidMobService.MOB_RUN_ID_KEY, PersistentDataType.STRING, "R5-purge");
            AtomicBoolean ownedOrbRemoved = new AtomicBoolean();
            ExperienceOrb ownedOrb =
                    BukkitServerTestSupport.proxy(
                            ExperienceOrb.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getPersistentDataContainer" -> ownedOrbPdc;
                                        case "remove" -> {
                                            ownedOrbRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });

            // 4b. Untagged sentinel AreaEffectCloud & ExperienceOrb (empty PDC) -> SURVIVE (P1-06)
            PersistentDataContainer sentinelCloudPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            AtomicBoolean sentinelCloudRemoved = new AtomicBoolean();
            AreaEffectCloud sentinelCloud =
                    BukkitServerTestSupport.proxy(
                            AreaEffectCloud.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getPersistentDataContainer" -> sentinelCloudPdc;
                                        case "remove" -> {
                                            sentinelCloudRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            PersistentDataContainer sentinelOrbPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            AtomicBoolean sentinelOrbRemoved = new AtomicBoolean();
            ExperienceOrb sentinelOrb =
                    BukkitServerTestSupport.proxy(
                            ExperienceOrb.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getPersistentDataContainer" -> sentinelOrbPdc;
                                        case "remove" -> {
                                            sentinelOrbRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });

            // 5. Foreign plugin sentinel mob (untagged) -> SURVIVES
            MockMob foreignSentinel = createMockMob(Zombie.class, world, loc);

            // 6. Partial-tag sentinel mob (tag only, missing PDC) -> SURVIVES
            MockMob tagOnlySentinel = createMockMob(Zombie.class, world, loc);
            tagOnlySentinel.state().tags.add(RaidMobService.RAID_MOB_TAG);

            // 7. ArmorStand (even with tag + PDC) -> SURVIVES
            Set<String> standTags = new LinkedHashSet<>(Set.of(RaidMobService.RAID_MOB_TAG));
            PersistentDataContainer standPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            standPdc.set(RaidMobService.MOB_RUN_ID_KEY, PersistentDataType.STRING, "R5-purge");
            standPdc.set(
                    RaidMobService.MOB_ARCHETYPE_KEY,
                    PersistentDataType.STRING,
                    RaidMobArchetype.FACILITY_GUARD_ZOMBIE.id());
            AtomicBoolean standRemoved = new AtomicBoolean();
            ArmorStand armorStand =
                    BukkitServerTestSupport.proxy(
                            ArmorStand.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getScoreboardTags" -> standTags;
                                        case "getPersistentDataContainer" -> standPdc;
                                        case "remove" -> {
                                            standRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });

            // 8. Pending player self_drop ground item -> SURVIVES when purgePendingSelfDrops=false
            ItemStack selfOwnedSword = new ItemStack(Material.DIAMOND_SWORD, 1);
            PersistentDataContainer selfDropPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            AtomicBoolean selfDropRemoved = new AtomicBoolean();
            Item selfDropItem =
                    BukkitServerTestSupport.proxy(
                            Item.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getItemStack" -> selfOwnedSword;
                                        case "getPersistentDataContainer" -> selfDropPdc;
                                        case "remove" -> {
                                            selfDropRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            RaidLootTag.markSelfDrop(
                    selfDropItem,
                    UUID.fromString("00000000-0000-0000-0000-0000000000b1"),
                    "R5-purge");

            // 9. Foreign untagged ground item -> SURVIVES
            ItemStack foreignStack = new ItemStack(Material.APPLE, 1);
            PersistentDataContainer foreignItemPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            AtomicBoolean foreignItemRemoved = new AtomicBoolean();
            Item foreignItem =
                    BukkitServerTestSupport.proxy(
                            Item.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getItemStack" -> foreignStack;
                                        case "getPersistentDataContainer" -> foreignItemPdc;
                                        case "remove" -> {
                                            foreignItemRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });

            fixture.raidWorld()
                    .entities()
                    .addAll(
                            List.of(
                                    ownedMob.entity(),
                                    ownedArrow,
                                    raidLootItem,
                                    ownedCloud,
                                    ownedOrb,
                                    sentinelCloud,
                                    sentinelOrb,
                                    foreignSentinel.entity(),
                                    tagOnlySentinel.entity(),
                                    armorStand,
                                    selfDropItem,
                                    foreignItem));

            int removed = fixture.mobService().purgeOwnedEntities(world, false);
            assertEquals(
                    5,
                    removed,
                    "only owned mob, owned projectile, raid_loot, owned cloud, and owned xp orb removed");
            assertTrue(ownedMob.state().removed);
            assertTrue(ownedArrowRemoved.get());
            assertTrue(raidLootRemoved.get());
            assertTrue(ownedCloudRemoved.get(), "owned PDC-tagged AreaEffectCloud must be removed");
            assertTrue(ownedOrbRemoved.get(), "owned PDC-tagged ExperienceOrb must be removed");

            assertFalse(sentinelCloudRemoved.get(), "untagged sentinel AreaEffectCloud must survive (P1-06)");
            assertFalse(sentinelOrbRemoved.get(), "untagged sentinel ExperienceOrb must survive (P1-06)");
            assertFalse(foreignSentinel.state().removed, "foreign sentinel mob must survive");
            assertFalse(tagOnlySentinel.state().removed, "partial-tag sentinel mob must survive");
            assertFalse(standRemoved.get(), "ArmorStand must survive");
            assertFalse(
                    selfDropRemoved.get(),
                    "pending self_drop must survive when purgePendingSelfDrops=false");
            assertFalse(foreignItemRemoved.get(), "foreign untagged ground item must survive");

            // P0-05: purgeOwnedEntities MUST NEVER remove unrecovered self_drop even when purgePendingSelfDrops=true.
            fixture.raidWorld().entities().clear();
            fixture.raidWorld()
                    .entities()
                    .addAll(
                            List.of(
                                    foreignSentinel.entity(),
                                    armorStand,
                                    sentinelCloud,
                                    sentinelOrb,
                                    selfDropItem,
                                    foreignItem));
            assertEquals(0, fixture.mobService().purgeOwnedEntities(world, true));
            assertFalse(
                    selfDropRemoved.get(),
                    "purgeOwnedEntities must never delete unrecovered self_drop (P0-05)");
            assertFalse(sentinelCloudRemoved.get());
            assertFalse(sentinelOrbRemoved.get());
            assertFalse(foreignSentinel.state().removed);
            assertFalse(standRemoved.get());
            assertFalse(foreignItemRemoved.get());

            // Chunk reload sweep (EntitiesLoadEvent) sweeps stale owned mob/cloud/orb while sparing
            // untagged sentinel cloud/orb, foreign sentinel mob, armor stand, and self_drop.
            MockMob staleChunkMob = createMockMob(Zombie.class, world, loc);
            RaidMobService.configureMob(
                    staleChunkMob.entity(), RaidMobArchetype.ARCHIVE_HUSK, "R4-stale-chunk");
            PersistentDataContainer staleCloudPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            staleCloudPdc.set(RaidMobService.MOB_RUN_ID_KEY, PersistentDataType.STRING, "R4-stale-chunk");
            AtomicBoolean staleCloudRemoved = new AtomicBoolean();
            AreaEffectCloud staleOwnedCloud =
                    BukkitServerTestSupport.proxy(
                            AreaEffectCloud.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getPersistentDataContainer" -> staleCloudPdc;
                                        case "remove" -> {
                                            staleCloudRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            Chunk chunk =
                    BukkitServerTestSupport.proxy(
                            Chunk.class,
                            (m, a) -> "getWorld".equals(m.getName()) ? world : null);
            fixture.mobService()
                    .onEntitiesLoad(
                            new EntitiesLoadEvent(
                                    chunk,
                                    List.of(
                                            staleChunkMob.entity(),
                                            staleOwnedCloud,
                                            sentinelCloud,
                                            sentinelOrb,
                                            foreignSentinel.entity(),
                                            armorStand,
                                            selfDropItem)));
            assertTrue(staleChunkMob.state().removed);
            assertTrue(staleCloudRemoved.get());
            assertFalse(sentinelCloudRemoved.get(), "untagged sentinel cloud must survive EntitiesLoadEvent");
            assertFalse(sentinelOrbRemoved.get(), "untagged sentinel orb must survive EntitiesLoadEvent");
            assertFalse(foreignSentinel.state().removed);
            assertFalse(standRemoved.get());
            assertFalse(selfDropRemoved.get());
        } finally {
            fixture.close();
        }
    }

    @Test
    void cloudOwnershipTaggingOnlyMarksCloudsFromOwnedRaidMobsOrProjectiles(@TempDir Path tempDir) {
        ServiceFixture fixture = createFixture(tempDir);
        try {
            World world = fixture.raidWorld().world();
            Location loc = new Location(world, 20, FLOOR_Y + 1, 20);
            MockMob ownedMob = createMockMob(Zombie.class, world, loc);
            RaidMobService.configureMob(
                    ownedMob.entity(), RaidMobArchetype.ARCHIVE_STRAY, "R5-cloud");
            MockMob foreignMob = createMockMob(Zombie.class, world, loc);

            // 1. AreaEffectCloud spawned with owned raid mob source -> tagged with runId PDC
            PersistentDataContainer mobCloudPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            AreaEffectCloud mobCloud =
                    BukkitServerTestSupport.proxy(
                            AreaEffectCloud.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getSource" -> (ProjectileSource) ownedMob.entity();
                                        case "getPersistentDataContainer" -> mobCloudPdc;
                                        case "getLocation" -> loc;
                                        default -> null;
                                    });
            fixture.mobService().onEntitySpawn(new EntitySpawnEvent(mobCloud));
            assertTrue(RaidMobService.isOwnedCloudOrOrb(mobCloud));
            assertEquals("R5-cloud", RaidMobService.mobRunId(mobCloud));

            // 2. AreaEffectCloud spawned from foreign mob -> remains untagged (not owned)
            PersistentDataContainer foreignCloudPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            AreaEffectCloud foreignCloud =
                    BukkitServerTestSupport.proxy(
                            AreaEffectCloud.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getSource" -> (ProjectileSource) foreignMob.entity();
                                        case "getPersistentDataContainer" -> foreignCloudPdc;
                                        case "getLocation" -> loc;
                                        default -> null;
                                    });
            fixture.mobService().onEntitySpawn(new EntitySpawnEvent(foreignCloud));
            assertFalse(RaidMobService.isOwnedCloudOrOrb(foreignCloud));
            assertNull(RaidMobService.mobRunId(foreignCloud));

            // 3. LingeringPotionSplashEvent from owned projectile -> cloud tagged with runId PDC
            PersistentDataContainer ownedPotionPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            ownedPotionPdc.set(RaidMobService.MOB_RUN_ID_KEY, PersistentDataType.STRING, "R5-cloud");
            ThrownPotion ownedPotion =
                    BukkitServerTestSupport.proxy(
                            ThrownPotion.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getPersistentDataContainer" -> ownedPotionPdc;
                                        case "getShooter" -> (ProjectileSource) ownedMob.entity();
                                        default -> null;
                                    });
            PersistentDataContainer splashCloudPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            AreaEffectCloud splashCloud =
                    BukkitServerTestSupport.proxy(
                            AreaEffectCloud.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getPersistentDataContainer" -> splashCloudPdc;
                                        default -> null;
                                    });
            fixture.mobService()
                    .onLingeringPotionSplash(
                            new LingeringPotionSplashEvent(ownedPotion, null, null, null, splashCloud));
            assertTrue(RaidMobService.isOwnedCloudOrOrb(splashCloud));
            assertEquals("R5-cloud", RaidMobService.mobRunId(splashCloud));
        } finally {
            fixture.close();
        }
    }

    // ------------------------------------------------------------ P1-08 startup sweep & /raid test leave cleanup

    @Test
    void onEnableStartupSweepRemovesAlreadyLoadedResidualsWithoutWaitingForChunkLoad(
            @TempDir Path tempDir) {
        MockWorld raidWorld = createMockWorld("fugu_raid");
        Server previous =
                BukkitServerTestSupport.install(
                        RaidLootTagVanillaTest.PaperRuntime.serverWith(
                                (method, args) ->
                                        "getWorld".equals(method.getName())
                                                        && "fugu_raid".equals(args[0])
                                                ? raidWorld.world()
                                                : null));
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidMobService mobService = new RaidMobService(plugin, config);
        RaidLiftService elevator = new RaidLiftService("fugu_raid", 1000L);
        RaidWorldService worldService = new RaidWorldService(plugin, config, elevator, mobService);
        try {
            Location loc = new Location(raidWorld.world(), 12, FLOOR_Y + 1, 12);
            MockMob residualMob = createMockMob(Zombie.class, raidWorld.world(), loc);
            RaidMobService.configureMob(
                    residualMob.entity(), RaidMobArchetype.VAULT_VINDICATOR, "R4-pre-restart");
            PersistentDataContainer residualArrowPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            residualArrowPdc.set(
                    RaidMobService.MOB_RUN_ID_KEY, PersistentDataType.STRING, "R4-pre-restart");
            AtomicBoolean residualArrowRemoved = new AtomicBoolean();
            AbstractArrow residualArrow =
                    BukkitServerTestSupport.proxy(
                            AbstractArrow.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getPersistentDataContainer" -> residualArrowPdc;
                                        case "remove" -> {
                                            residualArrowRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            ItemStack residualLoot = RaidLootTag.mark(new ItemStack(Material.EMERALD, 2), "R4-pre-restart");
            AtomicBoolean residualLootRemoved = new AtomicBoolean();
            PersistentDataContainer residualLootPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            Item residualLootItem =
                    BukkitServerTestSupport.proxy(
                            Item.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getItemStack" -> residualLoot;
                                        case "getPersistentDataContainer" -> residualLootPdc;
                                        case "remove" -> {
                                            residualLootRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            MockMob foreignSentinel = createMockMob(Zombie.class, raidWorld.world(), loc);
            PersistentDataContainer sentinelOrbPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            AtomicBoolean sentinelOrbRemoved = new AtomicBoolean();
            ExperienceOrb sentinelOrb =
                    BukkitServerTestSupport.proxy(
                            ExperienceOrb.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getPersistentDataContainer" -> sentinelOrbPdc;
                                        case "remove" -> {
                                            sentinelOrbRemoved.set(true);
                                            yield null;
                                        }
                                        default -> null;
                                    });
            raidWorld
                    .entities()
                    .addAll(
                            List.of(
                                    residualMob.entity(),
                                    residualArrow,
                                    residualLootItem,
                                    foreignSentinel.entity(),
                                    sentinelOrb));

            int swept = FuguRaidPlugin.sweepResidualOnEnable(worldService, mobService);
            assertEquals(3, swept, "startup sweep must remove owned mob, projectile, and raid_loot");
            assertFalse(mobService.isDropsAllowed());
            assertTrue(residualMob.state().removed);
            assertTrue(residualArrowRemoved.get());
            assertTrue(residualLootRemoved.get());
            assertFalse(foreignSentinel.state().removed, "foreign sentinel mob must survive startup sweep");
            assertFalse(sentinelOrbRemoved.get(), "untagged sentinel orb must survive startup sweep");
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void raidTestLeavePurgesOwnedTestMobsWhenLastTestPlayerLeavesAndPreservesSentinels(
            @TempDir Path tempDir) {
        MockWorld raidWorld = createMockWorld("fugu_raid");
        AtomicReference<World> overworldRef = new AtomicReference<>();
        World overworldWithSpawn =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "world";
                                    case "getSpawnLocation" ->
                                            new Location(overworldRef.get(), 0, 64, 0);
                                    default -> null;
                                });
        overworldRef.set(overworldWithSpawn);

        UUID aliceId = UUID.fromString("00000000-0000-0000-0000-0000000001a1");
        UUID bobId = UUID.fromString("00000000-0000-0000-0000-0000000001b2");
        AtomicReference<World> aliceWorld = new AtomicReference<>(raidWorld.world());
        AtomicReference<World> bobWorld = new AtomicReference<>(raidWorld.world());
        Player alice =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> aliceId;
                                    case "getWorld" -> aliceWorld.get();
                                    case "teleport" -> {
                                        Location dest = (Location) a[0];
                                        aliceWorld.set(dest.getWorld());
                                        yield true;
                                    }
                                    default -> null;
                                });
        Player bob =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> bobId;
                                    case "getWorld" -> bobWorld.get();
                                    case "teleport" -> {
                                        Location dest = (Location) a[0];
                                        bobWorld.set(dest.getWorld());
                                        yield true;
                                    }
                                    default -> null;
                                });
        List<Player> onlinePlayers = new ArrayList<>(List.of(alice, bob));
        Server previous =
                BukkitServerTestSupport.install(
                        RaidLootTagVanillaTest.PaperRuntime.serverWith(
                                (method, args) ->
                                        switch (method.getName()) {
                                            case "getWorld" ->
                                                    "fugu_raid".equals(args[0])
                                                            ? raidWorld.world()
                                                            : overworldWithSpawn;
                                            case "getWorlds" ->
                                                    List.of(overworldWithSpawn, raidWorld.world());
                                            case "getOnlinePlayers" -> onlinePlayers;
                                            default -> null;
                                        }));
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidMobService mobService = new RaidMobService(plugin, config);
        RaidLiftService elevator = new RaidLiftService("fugu_raid", 1000L);
        RaidWorldService worldService = new RaidWorldService(plugin, config, elevator, mobService);
        RaidMailboxFallback mailbox =
                new RaidMailboxFallback(
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE);
        RaidRecoveryStore store =
                new RaidRecoveryStore(
                        tempDir.resolve("pending-recoveries.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidRunService runService =
                new RaidRunService(plugin, config, worldService, mailbox, store, mobService);
        try {
            Location mobLoc = new Location(raidWorld.world(), 16, FLOOR_Y + 1, 16);
            MockMob testMob = createMockMob(Zombie.class, raidWorld.world(), mobLoc);
            RaidMobService.configureMob(
                    testMob.entity(), RaidMobArchetype.FACILITY_GUARD_ZOMBIE, "test-1");
            MockMob foreignSentinel = createMockMob(Zombie.class, raidWorld.world(), mobLoc);
            raidWorld.entities().addAll(List.of(testMob.entity(), foreignSentinel.entity()));

            // Alice leaves while Bob is still in /raid test -> test mob stays alive for Bob.
            worldService.leave(alice);
            assertEquals(overworldWithSpawn, aliceWorld.get());
            assertFalse(testMob.state().removed, "test mob must remain while another test player is in fugu_raid");

            // Bob leaves -> 0 players remain and run is IDLE -> owned test mob purged, sentinel survives.
            worldService.leave(bob);
            assertEquals(overworldWithSpawn, bobWorld.get());
            assertTrue(testMob.state().removed, "owned test mob must be purged when last /raid test player leaves (P1-08)");
            assertFalse(foreignSentinel.state().removed, "foreign sentinel must survive test leave sweep");
            assertFalse(runService.isRunActive());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void clampedPaperMaxHealthAt1024ScalesHighTierEliteDamageSafely(@TempDir Path tempDir) {
        final double spigotCap = 1024.0;
        double expectedHp = RaidDifficultyMath.mobMaxHp(RaidMobArchetype.ELITE_FORGE_CHAMPION, RaidTier.TIER_3, 4);
        assertTrue(expectedHp > spigotCap, "Tier 3 4-player ELITE_FORGE_CHAMPION HP must exceed 1024 for this test");

        ServiceFixture fixture = createFixture(tempDir);
        try {
            World world = fixture.raidWorld().world();
            Location loc = new Location(world, 20, FLOOR_Y + 1, 20);
            PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            Map<Attribute, Double> bases = new HashMap<>();
            double[] hpBox = new double[] {20.0};
            Set<String> tags = new java.util.HashSet<>();
            EntityEquipment eq = BukkitServerTestSupport.proxy(EntityEquipment.class, (m, a) -> null);
            LivingEntity clampedElite = BukkitServerTestSupport.proxy(org.bukkit.entity.PiglinBrute.class, (m, a) -> switch (m.getName()) {
                case "getUniqueId" -> UUID.randomUUID();
                case "getScoreboardTags" -> tags;
                case "addScoreboardTag" -> tags.add((String) a[0]);
                case "getPersistentDataContainer" -> pdc;
                case "getWorld" -> world;
                case "getLocation" -> loc;
                case "getEquipment" -> eq;
                case "getAttribute" -> {
                    Attribute attr = (Attribute) a[0];
                    yield attr == null ? null : BukkitServerTestSupport.proxy(AttributeInstance.class, (am, aa) -> switch (am.getName()) {
                        case "getAttribute" -> attr;
                        case "setBaseValue" -> { bases.put(attr, ((Number) aa[0]).doubleValue()); yield null; }
                        case "getBaseValue" -> bases.getOrDefault(attr, 0.0);
                        case "getValue" -> {
                            double b = bases.getOrDefault(attr, 0.0);
                            yield attr == Attribute.MAX_HEALTH ? Math.min(spigotCap, b) : b;
                        }
                        default -> null;
                    });
                }
                case "getHealth" -> hpBox[0];
                case "setHealth" -> {
                    double h = ((Number) a[0]).doubleValue();
                    double cap = Math.min(spigotCap, bases.getOrDefault(Attribute.MAX_HEALTH, 20.0));
                    if (h < 0.0 || h > cap) {
                        throw new IllegalArgumentException("Health value (" + h + ") must be between 0 and " + cap);
                    }
                    hpBox[0] = h;
                    yield null;
                }
                case "getAbsorptionAmount" -> 0.0;
                default -> null;
            });

            RaidMobService.configureMob(
                    clampedElite, RaidMobArchetype.ELITE_FORGE_CHAMPION, "R-elite-clamp", RaidTier.TIER_3, 4);
            assertEquals(spigotCap, hpBox[0], 1e-9);
            double scale = pdc.get(RaidMobService.MOB_HP_SCALE_KEY, PersistentDataType.DOUBLE);
            assertEquals(spigotCap / expectedHp, scale, 1e-9);

            EntityDamageEvent hit = new EntityDamageEvent(clampedElite, EntityDamageEvent.DamageCause.ENTITY_ATTACK, damageSource(), 100.0);
            fixture.mobService().onEntityDamage(hit);
            assertEquals(100.0 * scale, hit.getDamage(), 1e-6);

            // Boss entities with fugu_raid_boss tag must be skipped by RaidMobService to prevent double-scaling
            tags.add(RaidBossService.RAID_BOSS_TAG);
            EntityDamageEvent bossTaggedHit = new EntityDamageEvent(clampedElite, EntityDamageEvent.DamageCause.ENTITY_ATTACK, damageSource(), 100.0);
            fixture.mobService().onEntityDamage(bossTaggedHit);
            assertEquals(100.0, bossTaggedHit.getDamage(), 1e-9);
        } finally {
            fixture.close();
        }
    }

    // ------------------------------------------------------------ B-230 §3.2 released EXIT zone

    private static Player mockPlayerAt(UUID uuid, String name, World world, Location loc) {
        return BukkitServerTestSupport.proxy(
                Player.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getUniqueId" -> uuid;
                            case "getName" -> name;
                            case "getWorld" -> world;
                            case "getLocation" -> loc.clone();
                            case "isOnline" -> true;
                            case "isDead" -> false;
                            default -> null;
                        });
    }

    @Test
    void primaryExtractReleasesOnlyItsExitSafeZoneUntilLastAttemptEnds(@TempDir Path tempDir) {
        ServiceFixture fixture = createFixture(tempDir);
        try {
            RaidLayout layout = layoutWithAllSafeRoomTypes();
            RaidCell exitCell = new RaidCell(1, 0, 1);
            RaidCell entranceCell = new RaidCell(0, 0, 0);
            Location exitLoc = cellCenter(fixture.raidWorld().world(), exitCell);
            Location entranceLoc = cellCenter(fixture.raidWorld().world(), entranceCell);
            // Spawn one combat mob on floor 0 (also computes safe zones incl. EXIT/ENTRANCE).
            int combatX = RaidCoordinates.slotOriginX(0, 0, STRIDE, FLOOR_SEP_X) + 8;
            int combatZ = RaidCoordinates.slotOriginZ(1, STRIDE) + 8;
            RaidBuildPlan plan =
                    buildPlan(
                            layout,
                            List.of(
                                    new RaidMobSpec(
                                            combatX,
                                            FLOOR_Y + 1,
                                            combatZ,
                                            0,
                                            0,
                                            1,
                                            0,
                                            RaidMobArchetype.VAULT_WITHER_SKELETON)));
            assertEquals(
                    1,
                    fixture.mobService()
                            .spawnPlannedMobs(fixture.raidWorld().world(), layout, plan, "R-exit-release", true));
            LivingEntity mob = fixture.raidWorld().spawns().get(0).mob().entity();
            MobState mobState = fixture.raidWorld().spawns().get(0).mob().state();

            UUID p1 = UUID.randomUUID();
            UUID p2 = UUID.randomUUID();
            Player player1 = mockPlayerAt(p1, "Extractor1", fixture.raidWorld().world(), exitLoc);
            RaidExtractPoint primary =
                    new RaidExtractPoint(
                            "primary",
                            exitCell.floor(),
                            exitLoc.getBlockX(),
                            FLOOR_Y + 1,
                            exitLoc.getBlockZ(),
                            exitCell);
            RaidExtractPoint secondary =
                    new RaidExtractPoint(
                            "secondary",
                            entranceCell.floor(),
                            entranceLoc.getBlockX(),
                            FLOOR_Y + 1,
                            entranceLoc.getBlockZ(),
                            entranceCell);

            // Before any attempt: EXIT cell protects (target + damage cancelled, intruder returned).
            assertTrue(fixture.mobService().isInSafeZone(exitLoc));
            assertTrue(fixture.mobService().isProtectedFromMobs(exitLoc));
            EntityTargetLivingEntityEvent targetBefore =
                    new EntityTargetLivingEntityEvent(mob, player1, EntityTargetEvent.TargetReason.CLOSEST_ENTITY);
            fixture.mobService().onEntityTarget(targetBefore);
            assertTrue(targetBefore.isCancelled(), "mob must not target inside a protected EXIT");

            // Two overlapping attempts at the same EXIT.
            fixture.mobService().acquirePrimaryExtractSafeZoneRelease(primary, p1);
            fixture.mobService().acquirePrimaryExtractSafeZoneRelease(primary, p2);
            // Secondary acquire must never release anything.
            fixture.mobService().acquirePrimaryExtractSafeZoneRelease(secondary, p1);
            assertFalse(fixture.mobService().isExitSafeZoneReleased(secondary));
            assertTrue(fixture.mobService().isExitSafeZoneReleased(primary));
            assertEquals(2, fixture.mobService().primaryExtractAttemptCount(exitCell));
            assertFalse(
                    fixture.mobService().isProtectedFromMobs(exitLoc),
                    "released EXIT no longer protects from mobs");
            assertTrue(
                    fixture.mobService().isProtectedFromMobs(entranceLoc),
                    "other safe zones (ENTRANCE) stay protected");
            // Generic safe-zone semantics unchanged for non-mob callers.
            assertTrue(fixture.mobService().isInSafeZone(exitLoc));

            EntityTargetLivingEntityEvent targetAfter =
                    new EntityTargetLivingEntityEvent(mob, player1, EntityTargetEvent.TargetReason.CLOSEST_ENTITY);
            fixture.mobService().onEntityTarget(targetAfter);
            assertFalse(targetAfter.isCancelled(), "mob may target during released primary extraction");

            EntityDamageByEntityEvent hitMob =
                    new EntityDamageByEntityEvent(
                            mob, player1, EntityDamageEvent.DamageCause.ENTITY_ATTACK, damageSource(), 4.0);
            fixture.mobService().onEntityDamageByEntity(hitMob);
            assertFalse(hitMob.isCancelled(), "mob may damage during released primary extraction");

            // Intruder return is suspended while released: move mob into the EXIT cell.
            mobState.location = exitLoc.clone();
            assertEquals(0, fixture.mobService().enforceSafeZones(fixture.raidWorld().world()));

            // First attempt ends: still released (reference counted per EXIT).
            fixture.mobService().releasePrimaryExtractSafeZoneRelease(primary, p1);
            assertTrue(fixture.mobService().isExitSafeZoneReleased(primary));
            assertFalse(fixture.mobService().isProtectedFromMobs(exitLoc));

            // Last attempt ends: protection immediately restored, intruder handled again.
            fixture.mobService().releasePrimaryExtractSafeZoneRelease(primary, p2);
            assertFalse(fixture.mobService().isExitSafeZoneReleased(primary));
            assertTrue(fixture.mobService().isProtectedFromMobs(exitLoc));
            EntityDamageByEntityEvent hitMob2 =
                    new EntityDamageByEntityEvent(
                            mob, player1, EntityDamageEvent.DamageCause.ENTITY_ATTACK, damageSource(), 4.0);
            fixture.mobService().onEntityDamageByEntity(hitMob2);
            assertTrue(hitMob2.isCancelled(), "damage protection restored after last attempt");
            assertEquals(1, fixture.mobService().enforceSafeZones(fixture.raidWorld().world()));
        } finally {
            fixture.close();
        }
    }

    @Test
    void defenseWavesSpawnPerAttemptNearExitAndCleanupOnAttemptEnd(@TempDir Path tempDir) {
        ServiceFixture fixture = createFixture(tempDir);
        try {
            RaidLayout layout = layoutWithAllSafeRoomTypes();
            RaidCell exitCell = new RaidCell(1, 0, 1);
            Location exitLoc = cellCenter(fixture.raidWorld().world(), exitCell);
            RaidExtractPoint primary =
                    new RaidExtractPoint(
                            "primary",
                            exitCell.floor(),
                            exitLoc.getBlockX(),
                            FLOOR_Y + 1,
                            exitLoc.getBlockZ(),
                            exitCell);

            // Spawn locations stay inside the EXIT cell near the lodestone (not a neighbor center).
            for (int i = 0; i < 5; i++) {
                Location loc =
                        fixture.runService().resolveDefenseWaveSpawnLocation(
                                fixture.raidWorld().world(), layout, primary, i);
                assertNotNull(loc);
                assertEquals(RaidCoordinates.playerFeetY(FLOOR_Y), loc.getY(), 1e-9);
                double dx = loc.getX() - primary.centerX();
                double dz = loc.getZ() - primary.centerZ();
                assertTrue(Math.sqrt(dx * dx + dz * dz) <= 5.0, "wave spawn must be near the EXIT lodestone");
                int ox = RaidCoordinates.slotOriginX(1, 0, STRIDE, FLOOR_SEP_X);
                int oz = RaidCoordinates.slotOriginZ(1, STRIDE);
                assertTrue(loc.getBlockX() >= ox && loc.getBlockX() < ox + STRIDE);
                assertTrue(loc.getBlockZ() >= oz && loc.getBlockZ() < oz + STRIDE);
            }

            RaidRunSession session = sessionOf(fixture.runService());
            assertTrue(session.beginStarting("R-defense-waves", 7L, 7L, RaidTier.TIER_1));
            assertTrue(session.activate(10_000_000_000L, 600));
            UUID a = UUID.randomUUID();
            UUID b = UUID.randomUUID();
            assertTrue(session.addParticipant(a));
            assertTrue(session.addParticipant(b));
            Player pa = mockPlayerAt(a, "DefA", fixture.raidWorld().world(), exitLoc);
            Player pb = mockPlayerAt(b, "DefB", fixture.raidWorld().world(), exitLoc);
            long t0 = 100_000_000_000L;

            // Attempt A: wave1 at 2s (2 mobs), no repeat at 2s, wave2 at 8s (3 mobs).
            fixture.runService().handlePrimaryDefenseTick(pa, new RaidExtractionTracker.Update(RaidExtractionTracker.Status.IN_PROGRESS, primary, 0, 15), t0);
            assertEquals(0, fixture.raidWorld().spawns().size());
            fixture.runService().handlePrimaryDefenseTick(pa, new RaidExtractionTracker.Update(RaidExtractionTracker.Status.IN_PROGRESS, primary, 2, 13), t0 + 2_000_000_000L);
            assertEquals(2, fixture.raidWorld().spawns().size());
            fixture.runService().handlePrimaryDefenseTick(pa, new RaidExtractionTracker.Update(RaidExtractionTracker.Status.IN_PROGRESS, primary, 2, 13), t0 + 2_500_000_000L);
            assertEquals(2, fixture.raidWorld().spawns().size(), "wave1 must fire once per attempt");
            fixture.runService().handlePrimaryDefenseTick(pa, new RaidExtractionTracker.Update(RaidExtractionTracker.Status.IN_PROGRESS, primary, 8, 7), t0 + 8_000_000_000L);
            assertEquals(5, fixture.raidWorld().spawns().size(), "wave2 adds 3 more for this attempt");
            // B-230 patrol P2-4: wave2 indices continue (2,3,4) instead of reusing wave1
            // offsets (0,1) — no wave2 spawn may share wave1's exact block position.
            {
                java.util.Set<String> wave1Blocks = new java.util.HashSet<>();
                for (int i = 0; i < 2; i++) {
                    Location l = fixture.raidWorld().spawns().get(i).mob().state().location;
                    wave1Blocks.add(l.getBlockX() + "," + l.getBlockZ());
                }
                for (int i = 2; i < 5; i++) {
                    Location l = fixture.raidWorld().spawns().get(i).mob().state().location;
                    assertFalse(
                            wave1Blocks.contains(l.getBlockX() + "," + l.getBlockZ()),
                            "wave2 spawn " + i + " must not reuse a wave1 position");
                }
            }

            // Attempt B gets its own waves (old run-wide 6-cap is gone).
            fixture.runService().handlePrimaryDefenseTick(pb, new RaidExtractionTracker.Update(RaidExtractionTracker.Status.IN_PROGRESS, primary, 8, 7), t0 + 9_000_000_000L);
            assertEquals(10, fixture.raidWorld().spawns().size());

            // Ending attempt A removes only A's mobs; B's attempt/mobs survive.
            fixture.runService().endPrimaryDefenseAttempt(a);
            for (int i = 0; i < 5; i++) {
                assertTrue(fixture.raidWorld().spawns().get(i).mob().state().removed, "attempt A mob " + i + " cleaned");
            }
            for (int i = 5; i < 10; i++) {
                assertFalse(fixture.raidWorld().spawns().get(i).mob().state().removed, "attempt B mob " + i + " survives");
            }
            assertNotNull(fixture.runService().primaryDefenseAttemptForTest(b));
            fixture.runService().endPrimaryDefenseAttempt(b);
            assertNull(fixture.runService().primaryDefenseAttemptForTest(b));
        } finally {
            fixture.close();
        }
    }

    @Test
    void mobHpScaleUsesFinalDamageSoArmorReductionSurvives(@TempDir Path tempDir) {
        ServiceFixture fixture = createFixture(tempDir);
        try {
            MockMob mob =
                    createMockMob(
                            Zombie.class,
                            fixture.raidWorld().world(),
                            new Location(fixture.raidWorld().world(), 8, FLOOR_Y + 1, 24));
            RaidMobService.configureMob(mob.entity(), RaidMobArchetype.FACILITY_GUARD_ZOMBIE, "R-hpscale");
            mob.state().pdc.set(RaidMobService.MOB_HP_SCALE_KEY, PersistentDataType.DOUBLE, 0.5);
            mob.entity().setHealth(50.0);

            // No armor: raw 20 -> final 20 -> virtual 20 -> physical 10.
            EntityDamageEvent plain =
                    new EntityDamageEvent(mob.entity(), EntityDamageEvent.DamageCause.ENTITY_ATTACK, damageSource(), 20.0);
            fixture.mobService().onEntityDamage(plain);
            assertEquals(10.0, plain.getFinalDamage(), 1e-9);
            assertEquals(10.0, plain.getDamage(), 1e-9);

            // Same raw 20 with -10 armor modifier: final 10 -> virtual 10 -> physical 5.
            // Armor reduction is preserved (BASE stays 15), not cancelled by scaling.
            Player attacker =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) -> "getUniqueId".equals(m.getName()) ? UUID.randomUUID() : null);
            Map<EntityDamageEvent.DamageModifier, Double> armoredMods = new HashMap<>();
            armoredMods.put(EntityDamageEvent.DamageModifier.BASE, 20.0);
            armoredMods.put(EntityDamageEvent.DamageModifier.ARMOR, -10.0);
            Map<EntityDamageEvent.DamageModifier, com.google.common.base.Function<? super Double, Double>>
                    armoredFns = new HashMap<>();
            armoredFns.put(EntityDamageEvent.DamageModifier.BASE, x -> x);
            armoredFns.put(EntityDamageEvent.DamageModifier.ARMOR, x -> -0.5 * x);
            EntityDamageEvent armored =
                    new EntityDamageByEntityEvent(
                            attacker,
                            mob.entity(),
                            EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                            damageSource(),
                            armoredMods,
                            armoredFns);
            assertEquals(10.0, armored.getFinalDamage(), 1e-9);
            fixture.mobService().onEntityDamage(armored);
            assertEquals(5.0, armored.getFinalDamage(), 1e-9, "same final damage = same virtual decrease");
            assertEquals(15.0, armored.getDamage(), 1e-9, "armor modifier must survive scaling");

            // Lethal blow: remaining physical 4 (virtual 8); final 10 (virtual 10) must kill.
            mob.entity().setHealth(4.0);
            EntityDamageEvent lethal =
                    new EntityDamageEvent(mob.entity(), EntityDamageEvent.DamageCause.ENTITY_ATTACK, damageSource(), 10.0);
            fixture.mobService().onEntityDamage(lethal);
            assertTrue(lethal.getFinalDamage() >= 5.0, "lethal final damage must cover remaining physical HP");
        } finally {
            fixture.close();
        }
    }

    @Test
    void alarmReinforcementsSpawnInsideReleasedExitZone(@TempDir Path tempDir) throws Exception {
        ServiceFixture fixture = createFixture(tempDir);
        try {
            RaidLayout layout = layoutWithAllSafeRoomTypes();
            RaidCell exitCell = new RaidCell(1, 0, 1);
            Location exitLoc = cellCenter(fixture.raidWorld().world(), exitCell);
            int combatX = RaidCoordinates.slotOriginX(0, 0, STRIDE, FLOOR_SEP_X) + 8;
            int combatZ = RaidCoordinates.slotOriginZ(1, STRIDE) + 8;
            RaidBuildPlan plan =
                    buildPlan(
                            layout,
                            List.of(
                                    new RaidMobSpec(
                                            combatX,
                                            FLOOR_Y + 1,
                                            combatZ,
                                            0,
                                            0,
                                            1,
                                            0,
                                            RaidMobArchetype.VAULT_WITHER_SKELETON)));
            assertEquals(
                    1,
                    fixture.mobService()
                            .spawnPlannedMobs(
                                    fixture.raidWorld().world(), layout, plan, "R-alarm-release", true,
                                    RaidTier.TIER_1, 1));
            UUID extractor = UUID.randomUUID();
            RaidExtractPoint primary =
                    new RaidExtractPoint(
                            "primary",
                            exitCell.floor(),
                            exitLoc.getBlockX(),
                            FLOOR_Y + 1,
                            exitLoc.getBlockZ(),
                            exitCell);
            fixture.mobService().acquirePrimaryExtractSafeZoneRelease(primary, extractor);
            assertTrue(fixture.mobService().isInSafeZone(exitLoc));
            assertFalse(fixture.mobService().isProtectedFromMobs(exitLoc));

            MockMob scout =
                    createMockMob(Zombie.class, fixture.raidWorld().world(), exitLoc.clone());
            RaidMobService.configureMob(
                    scout.entity(), RaidMobArchetype.FACILITY_GUARD_ZOMBIE, "R-alarm-release");
            int spawnsBefore = fixture.raidWorld().spawns().size();
            var trigger =
                    RaidMobService.class.getDeclaredMethod(
                            "triggerAlarmReinforcements", World.class, LivingEntity.class, String.class, long.class);
            trigger.setAccessible(true);
            trigger.invoke(
                    fixture.mobService(),
                    fixture.raidWorld().world(),
                    scout.entity(),
                    "R-alarm-release",
                    System.nanoTime());
            assertEquals(
                    spawnsBefore + RaidMobService.REINFORCEMENTS_PER_ALARM,
                    fixture.raidWorld().spawns().size(),
                    "reinforcements must spawn inside a released EXIT (mob-protection predicate)");
            assertEquals(RaidMobService.REINFORCEMENTS_PER_ALARM, fixture.mobService().reinforcementCount());
        } finally {
            fixture.close();
        }
    }
}
