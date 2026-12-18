package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Blaze;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.PiglinBrute;
import org.bukkit.entity.Player;
import org.bukkit.entity.Stray;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.Chunk;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Wolf;
import org.bukkit.entity.Zombie;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link RaidBossArchetype} and {@link RaidBossService}. */
final class RaidBossServiceTest {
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
            throw new UnsupportedOperationException();
        }
    }

    private static final class MockBossState {
        UUID uuid = UUID.randomUUID();
        final Set<String> tags = new HashSet<>();
        final PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
        final Map<Attribute, Double> attrBases = new HashMap<>();
        Location location;
        double health = 20.0;
        boolean valid = true;
        boolean dead = false;
        boolean persistent = true;
        boolean ai = true;
        boolean gravity = true;
        boolean removed = false;
        int teleportCount = 0;
        double absorption = 0.0;
        final LivingEntity entity;

        MockBossState(Class<? extends LivingEntity> iface, Location initialLoc) {
            this.location = initialLoc;
            this.attrBases.put(Attribute.MAX_HEALTH, 20.0);
            this.attrBases.put(Attribute.ATTACK_DAMAGE, 5.0);
            this.attrBases.put(Attribute.KNOCKBACK_RESISTANCE, 0.0);
            EntityEquipment eq =
                    BukkitServerTestSupport.proxy(EntityEquipment.class, (m, a) -> null);
            this.entity =
                    iface.cast(
                            Proxy.newProxyInstance(
                                    iface.getClassLoader(),
                                    new Class<?>[] {iface},
                                    (proxy, method, args) -> {
                                        String name = method.getName();
                                        return switch (name) {
                                            case "getUniqueId" -> uuid;
                                            case "getScoreboardTags" -> tags;
                                            case "addScoreboardTag" -> tags.add((String) args[0]);
                                            case "getPersistentDataContainer" -> pdc;
                                            case "getWorld" -> location.getWorld();
                                            case "getLocation" -> location;
                                            case "teleport" -> {
                                                if (args.length > 0 && args[0] instanceof Location l) {
                                                    location = l.clone();
                                                    teleportCount++;
                                                }
                                                yield true;
                                            }
                                            case "getAttribute" -> {
                                                Attribute attr = (Attribute) args[0];
                                                yield attr == null ? null : attrProxy(attr);
                                            }
                                            case "getHealth" -> health;
                                            case "setHealth" -> {
                                                health = ((Number) args[0]).doubleValue();
                                                yield null;
                                            }
                                            case "getAbsorptionAmount" -> absorption;
                                            case "setAbsorptionAmount" -> {
                                                absorption = ((Number) args[0]).doubleValue();
                                                yield null;
                                            }
                                            case "isValid" -> valid && !removed;
                                            case "isDead" -> dead;
                                            case "setPersistent" -> {
                                                persistent = (Boolean) args[0];
                                                yield null;
                                            }
                                            case "isPersistent" -> persistent;
                                            case "setAI" -> {
                                                ai = (Boolean) args[0];
                                                yield null;
                                            }
                                            case "hasAI" -> ai;
                                            case "setGravity" -> {
                                                gravity = (Boolean) args[0];
                                                yield null;
                                            }
                                            case "remove" -> {
                                                removed = true;
                                                valid = false;
                                                yield null;
                                            }
                                            case "getEquipment" -> eq;
                                            case "toString" -> "MockBoss[" + iface.getSimpleName() + "]";
                                            case "hashCode" -> System.identityHashCode(proxy);
                                            case "equals" -> proxy == args[0];
                                            default -> defaultZero(method.getReturnType());
                                        };
                                    }));
        }

        private AttributeInstance attrProxy(Attribute attr) {
            return BukkitServerTestSupport.proxy(
                    AttributeInstance.class,
                    (m, a) ->
                            switch (m.getName()) {
                                case "getAttribute" -> attr;
                                case "getBaseValue", "getValue" -> attrBases.getOrDefault(attr, 0.0);
                                case "setBaseValue" -> {
                                    attrBases.put(attr, ((Number) a[0]).doubleValue());
                                    yield null;
                                }
                                default -> null;
                            });
        }
    }

    /** Mutable-location player for boss-damage gate tests. */
    private static final class GatePlayer {
        final UUID uuid;
        Location location;
        final Player player;

        GatePlayer(UUID uuid, Location location) {
            this.uuid = uuid;
            this.location = location.clone();
            this.player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> uuid;
                                        case "getName" -> "gateTester";
                                        case "isOnline" -> true;
                                        case "isDead" -> false;
                                        case "getLocation" -> GatePlayer.this.location.clone();
                                        case "getWorld" -> GatePlayer.this.location.getWorld();
                                        default -> null;
                                    });
        }
    }

    /** Boss mock whose MAX_HEALTH attribute clamps at the Paper 1024 physical cap. */
    private static final class ClampBossState {
        final UUID uuid = UUID.randomUUID();
        final Set<String> tags = new HashSet<>();
        final PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
        final Map<Attribute, Double> attrBases = new HashMap<>();
        Location location;
        double health = 20.0;
        double absorption = 0.0;
        boolean valid = true;
        boolean dead = false;
        final LivingEntity entity;

        ClampBossState(Class<? extends LivingEntity> iface, Location loc) {
            this.location = loc;
            this.attrBases.put(Attribute.MAX_HEALTH, 20.0);
            this.attrBases.put(Attribute.ATTACK_DAMAGE, 5.0);
            this.attrBases.put(Attribute.KNOCKBACK_RESISTANCE, 0.0);
            EntityEquipment eq = BukkitServerTestSupport.proxy(EntityEquipment.class, (m, a) -> null);
            this.entity =
                    iface.cast(
                            Proxy.newProxyInstance(
                                    iface.getClassLoader(),
                                    new Class<?>[] {iface},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getUniqueId" -> uuid;
                                                case "getScoreboardTags" -> tags;
                                                case "addScoreboardTag" -> tags.add((String) args[0]);
                                                case "getPersistentDataContainer" -> pdc;
                                                case "getWorld" -> location.getWorld();
                                                case "getLocation" -> location;
                                                case "teleport" -> {
                                                    if (args.length > 0 && args[0] instanceof Location l) {
                                                        location = l.clone();
                                                    }
                                                    yield true;
                                                }
                                                case "getAttribute" -> {
                                                    Attribute attr = (Attribute) args[0];
                                                    yield attr == null ? null : attrProxy(attr);
                                                }
                                                case "getHealth" -> health;
                                                case "setHealth" -> {
                                                    double h = ((Number) args[0]).doubleValue();
                                                    double cap = Math.min(1024.0, attrBases.getOrDefault(Attribute.MAX_HEALTH, 20.0));
                                                    if (h < 0.0 || h > cap) {
                                                        throw new IllegalArgumentException(
                                                                "Health value (" + h + ") must be between 0 and " + cap);
                                                    }
                                                    health = h;
                                                    yield null;
                                                }
                                                case "getAbsorptionAmount" -> absorption;
                                                case "isValid" -> valid;
                                                case "isDead" -> dead;
                                                case "remove" -> {
                                                    valid = false;
                                                    yield null;
                                                }
                                                case "getEquipment" -> eq;
                                                case "toString" -> "ClampBoss[" + iface.getSimpleName() + "]";
                                                case "hashCode" -> System.identityHashCode(proxy);
                                                case "equals" -> proxy == args[0];
                                                default -> defaultZero(method.getReturnType());
                                            }));
        }

        private AttributeInstance attrProxy(Attribute attr) {
            return BukkitServerTestSupport.proxy(
                    AttributeInstance.class,
                    (m, a) ->
                            switch (m.getName()) {
                                case "getAttribute" -> attr;
                                case "getBaseValue" -> attrBases.getOrDefault(attr, 0.0);
                                case "getValue" -> {
                                    double base = attrBases.getOrDefault(attr, 0.0);
                                    yield attr == Attribute.MAX_HEALTH ? Math.min(1024.0, base) : base;
                                }
                                case "setBaseValue" -> {
                                    attrBases.put(attr, ((Number) a[0]).doubleValue());
                                    yield null;
                                }
                                default -> null;
                            });
        }
    }

    private static Object defaultZero(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0;
        if (type == float.class) return 0.0f;
        return null;
    }

    @Test
    @SuppressWarnings("unchecked")
    void bossSpawningMechanicsLeashContributorsAndCleanupWorkAcrossAllTiers() {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        List<MockBossState> spawned = new ArrayList<>();
        AtomicReference<World> worldRef = new AtomicReference<>();
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "fugu_raid";
                                    case "getPlayers" -> List.of();
                                    case "getEntities" -> {
                                        List<Entity> out = new ArrayList<>();
                                        for (MockBossState s : spawned) {
                                            if (!s.removed) out.add(s.entity);
                                        }
                                        yield out;
                                    }
                                    case "spawn" -> {
                                        Location loc = (Location) a[0];
                                        Class<? extends LivingEntity> cls = (Class<? extends LivingEntity>) a[1];
                                        Class<? extends LivingEntity> iface =
                                                cls == Blaze.class
                                                        ? Blaze.class
                                                        : (cls == PiglinBrute.class
                                                                ? PiglinBrute.class
                                                                : (cls == Stray.class
                                                                        ? Stray.class
                                                                        : WitherSkeleton.class));
                                        MockBossState state = new MockBossState(iface, loc);
                                        for (Object arg : a) {
                                            if (arg instanceof java.util.function.Consumer c) {
                                                c.accept(state.entity);
                                            }
                                        }
                                        spawned.add(state);
                                        yield state.entity;
                                    }
                                    default -> null;
                                });
        worldRef.set(world);

        Server testServer =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getWorld".equals(m.getName()) && a.length > 0 && "fugu_raid".equals(a[0])) {
                                return world;
                            }
                            if ("getEntity".equals(m.getName()) && a.length > 0 && a[0] instanceof UUID id) {
                                for (MockBossState s : spawned) {
                                    if (s.uuid.equals(id) && !s.removed) return s.entity;
                                }
                                return null;
                            }
                            try {
                                return m.invoke(delegate, a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        Server prev = BukkitServerTestSupport.install(testServer);
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidBossService service = new RaidBossService(plugin, config);
        RaidBuildPlan plan =
                RaidModuleSynthesizer.synthesize(
                        3, 4, 3, 8, 25, 256, 63, 9, 42L, null, 12, 2);

        try {
            // 1. Tier 1 Iron Warden in 2-player party -> 2000 * 1.55 = 3100 HP, tags, leash
            assertTrue(service.spawnBossForRun(world, plan, "R-t1", RaidTier.TIER_1, 2));
            MockBossState warden = spawned.get(0);
            assertTrue(RaidBossService.isOwnedBoss(warden.entity));
            assertEquals(3100.0, warden.attrBases.get(Attribute.MAX_HEALTH), 1e-9);
            assertEquals(3100.0, service.bossMaxHp(), 1e-9);

            // Leash back inside arena if wandered outside
            Location farOutside = warden.location.clone().add(50.0, 0.0, 0.0);
            warden.location = farOutside;
            service.tickBossStep(warden.entity, System.nanoTime());
            assertEquals(1, warden.teleportCount, "boss outside arena must leash back to bossSpawn");
            assertTrue(service.isInsideArena(warden.location));

            // Contributor threshold >= 1% of maxHp (31.0 damage)
            UUID pBig = UUID.randomUUID();
            UUID pMid = UUID.randomUUID();
            UUID pTiny = UUID.randomUUID();
            Player playerBig =
                    BukkitServerTestSupport.proxy(
                            Player.class, (m, a) -> "getUniqueId".equals(m.getName()) ? pBig : null);
            DamageSource dummySource =
                    BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
            EntityDamageByEntityEvent hit =
                    new EntityDamageByEntityEvent(
                            playerBig,
                            warden.entity,
                            EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                            dummySource,
                            500.0);
            service.onEntityDamageByEntityMonitor(hit);
            service.recordPlayerDamage(pMid, 31.0);
            service.recordPlayerDamage(pTiny, 30.9);
            assertEquals(List.of(pBig, pMid), service.eligibleContributors());

            // Boss death drops tagged items & purges cleanly
            List<ItemStack> drops = new ArrayList<>();
            EntityDeathEvent deathEvent = new EntityDeathEvent(warden.entity, dummySource, drops, 99);
            service.onEntityDeath(deathEvent);
            assertFalse(service.isBossActive());
            assertTrue(service.isBossDefeated());
            assertEquals(0, deathEvent.getDroppedExp());
            assertFalse(drops.isEmpty());
            assertTrue(drops.stream().allMatch(s -> RaidLootTag.isCurrentRunLoot(s, "R-t1")));
            spawned.clear();

            // 2. Tier 2 Arch Lich pillars (50% DR -> 4s +35% break window)
            assertTrue(service.spawnBossForRun(world, plan, "R-t2", RaidTier.TIER_2, 1));
            MockBossState lich = spawned.get(0);
            lich.health = service.bossMaxHp() * 0.60;
            long t0 = 1_000_000_000L;
            service.tickBossStep(lich.entity, t0);
            assertTrue(service.activePillarCount() > 0, "<=66% HP must spawn pillars");
            assertEquals(0.50, service.currentDamageMultiplier(t0), 1e-9);
            List<MockBossState> pillars =
                    spawned.stream().filter(s -> RaidBossService.isOwnedPillar(s.entity)).toList();
            assertFalse(pillars.isEmpty());
            assertFalse(pillars.get(0).ai, "pillar Blaze must have AI=false");
            for (MockBossState p : pillars) {
                service.onEntityDeath(
                        new EntityDeathEvent(
                                p.entity,
                                dummySource,
                                new ArrayList<>()));
            }
            long afterDestroy = System.nanoTime();
            assertEquals(0, service.activePillarCount());
            assertEquals(1.35, service.currentDamageMultiplier(afterDestroy + 1_000_000_000L), 1e-9);
            assertEquals(
                    1.00,
                    service.currentDamageMultiplier(
                            afterDestroy + RaidBossService.BREAK_WINDOW_NANOS + 500_000_000L),
                    1e-9);
            spawned.clear();

            // 3. Tier 3 Forge Titan Phase 2 <=50% HP + overheat 1.4x window + minion summon
            assertTrue(service.spawnBossForRun(world, plan, "R-t3", RaidTier.TIER_3, 1));
            MockBossState titan = spawned.get(0);
            titan.health = service.bossMaxHp() * 0.45;
            service.tickBossStep(titan.entity, afterDestroy);
            assertEquals(2, service.bossPhase());
            assertEquals(1.40, service.currentDamageMultiplier(afterDestroy + 500_000_000L), 1e-9);
            assertTrue(spawned.size() > 1, "phase 2 must summon guards");
            service.purgeOwnedEntities(world);
            assertEquals(0, service.activePillarCount());
            assertFalse(service.isBossActive());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void wave2aRegressionsChunkTicketsDamageCapPetNecroAttributionFriendlyFireAndMinionPurge() {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        List<MockBossState> spawned = new ArrayList<>();
        Set<Long> activeTickets = new HashSet<>();
        List<Long> addedTickets = new ArrayList<>();
        List<Long> removedTickets = new ArrayList<>();
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "fugu_raid";
                                    case "getPlayers" -> List.of();
                                    case "addPluginChunkTicket" -> {
                                        long k = (((long) (Integer) a[0]) << 32) | (((Integer) a[1]) & 0xFFFFFFFFL);
                                        activeTickets.add(k);
                                        addedTickets.add(k);
                                        yield true;
                                    }
                                    case "removePluginChunkTicket" -> {
                                        long k = (((long) (Integer) a[0]) << 32) | (((Integer) a[1]) & 0xFFFFFFFFL);
                                        activeTickets.remove(k);
                                        removedTickets.add(k);
                                        yield true;
                                    }
                                    case "getEntities" -> {
                                        List<Entity> out = new ArrayList<>();
                                        for (MockBossState s : spawned) {
                                            if (!s.removed) out.add(s.entity);
                                        }
                                        yield out;
                                    }
                                    case "spawn" -> {
                                        Location loc = (Location) a[0];
                                        Class<? extends LivingEntity> cls = (Class<? extends LivingEntity>) a[1];
                                        Class<? extends LivingEntity> iface =
                                                cls == Blaze.class
                                                        ? Blaze.class
                                                        : (cls == PiglinBrute.class
                                                                ? PiglinBrute.class
                                                                : (cls == Stray.class
                                                                        ? Stray.class
                                                                        : WitherSkeleton.class));
                                        MockBossState state = new MockBossState(iface, loc);
                                        for (Object arg : a) {
                                            if (arg instanceof java.util.function.Consumer c) {
                                                c.accept(state.entity);
                                            }
                                        }
                                        spawned.add(state);
                                        yield state.entity;
                                    }
                                    default -> null;
                                });

        Server testServer =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getWorld".equals(m.getName()) && a.length > 0 && "fugu_raid".equals(a[0])) {
                                return world;
                            }
                            if ("getEntity".equals(m.getName()) && a.length > 0 && a[0] instanceof UUID id) {
                                for (MockBossState s : spawned) {
                                    if (s.uuid.equals(id) && !s.removed) return s.entity;
                                }
                                return null;
                            }
                            try {
                                return m.invoke(delegate, a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        Server prev = BukkitServerTestSupport.install(testServer);
        JavaPlugin plugin =
                TestPluginSupport.enabledPlugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidBossService service = new RaidBossService(plugin, config);
        RaidBuildPlan plan =
                RaidModuleSynthesizer.synthesize(
                        3, 4, 3, 8, 25, 256, 63, 9, 99L, null, 12, 2);

        try {
            // P1-1: Chunk tickets acquired on boss spawn.
            assertTrue(service.spawnBossForRun(world, plan, "R-patrol", RaidTier.TIER_3, 1));
            assertTrue(service.ticketedChunkCount() > 0);
            assertFalse(addedTickets.isEmpty());
            assertEquals(service.ticketedChunkCount(), activeTickets.size());

            MockBossState boss = spawned.get(0);
            DamageSource dummySource = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);

            // P1-2: Strict activeBossUuid check (stale boss with different UUID ignored).
            MockBossState staleBoss = new MockBossState(PiglinBrute.class, boss.location);
            RaidBossService.configureBoss(staleBoss.entity, RaidBossArchetype.IRON_WARDEN, "R-old", 2000.0, 14.0);
            UUID staleAttackerId = UUID.randomUUID();
            Player staleAttacker =
                    BukkitServerTestSupport.proxy(
                            Player.class, (m, a) -> "getUniqueId".equals(m.getName()) ? staleAttackerId : null);
            service.onEntityDamageByEntityMonitor(
                    new EntityDamageByEntityEvent(
                            staleAttacker, staleBoss.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 500.0));
            assertEquals(0.0, service.playerDamage(staleAttackerId), 1e-9);

            // P1-2: Remaining HP + absorption clamp prevents <1% overkill breakthrough (8000 HP -> 1% = 80 HP).
            UUID pOverkill = UUID.randomUUID();
            Player playerOverkill =
                    BukkitServerTestSupport.proxy(
                            Player.class, (m, a) -> "getUniqueId".equals(m.getName()) ? pOverkill : null);
            boss.health = 50.0;
            boss.absorption = 10.0;
            service.onEntityDamageByEntityMonitor(
                    new EntityDamageByEntityEvent(
                            playerOverkill, boss.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 999.0));
            assertEquals(60.0, service.playerDamage(pOverkill), 1e-9, "damage must clamp to remaining health + absorption");
            assertFalse(service.eligibleContributors().contains(pOverkill), "60 < 80 threshold");

            // P1-2: Pet (Tameable) & fugu-combat Necro Minion attribution.
            boss.health = 8000.0;
            boss.absorption = 0.0;
            UUID pPetOwner = UUID.randomUUID();
            UUID pNecroOwner = UUID.randomUUID();
            Wolf pet =
                    BukkitServerTestSupport.proxy(
                            Wolf.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "isTamed" -> true;
                                        case "getOwnerUniqueId" -> pPetOwner;
                                        default -> null;
                                    });
            PersistentDataContainer minionPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            minionPdc.set(
                    Objects.requireNonNull(NamespacedKey.fromString("fugucombat:necro_minion_owner")),
                    org.bukkit.persistence.PersistentDataType.STRING,
                    pNecroOwner.toString());
            Zombie necroMinion =
                    BukkitServerTestSupport.proxy(
                            Zombie.class,
                            (m, a) -> "getPersistentDataContainer".equals(m.getName()) ? minionPdc : null);
            service.onEntityDamageByEntityMonitor(
                    new EntityDamageByEntityEvent(
                            pet, boss.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 120.0));
            service.onEntityDamageByEntityMonitor(
                    new EntityDamageByEntityEvent(
                            necroMinion, boss.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 150.0));
            assertTrue(service.eligibleContributors().contains(pPetOwner));
            assertTrue(service.eligibleContributors().contains(pNecroOwner));

            // P1-3: Trigger Forge Titan Phase 2 to spawn summoned guards and verify FF blocking + full purge.
            boss.health = service.bossMaxHp() * 0.45;
            service.tickBossStep(boss.entity, System.nanoTime());
            List<MockBossState> guards =
                    spawned.stream().filter(s -> !s.uuid.equals(boss.uuid)).toList();
            assertFalse(guards.isEmpty());
            EntityDamageByEntityEvent ffEvent =
                    new EntityDamageByEntityEvent(
                            boss.entity, guards.get(0).entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 20.0);
            service.onEntityDamageByEntityLowest(ffEvent);
            assertTrue(ffEvent.isCancelled(), "boss must not damage owned raid guards");

            // P1-1 & P1-3: purgeOwnedEntities removes summoned minions and releases chunk tickets.
            int purged = service.purgeOwnedEntities(world);
            assertTrue(purged >= 1 + guards.size());
            assertTrue(guards.stream().allMatch(g -> g.removed), "summoned guards must be removed");
            assertEquals(0, service.ticketedChunkCount());
            assertTrue(activeTickets.isEmpty());
            assertFalse(removedTickets.isEmpty());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void p13BossDropsApplyRunLootMultiplierInsteadOfFixedOne(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        List<MockBossState> spawned = new ArrayList<>();
        AtomicReference<UUID> nextSpawnUuid = new AtomicReference<>(null);
        World world = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
            case "getName" -> "fugu_raid";
            case "getPlayers" -> List.of();
            case "getEntities" -> List.of();
            case "spawn" -> {
                Location loc = (Location) a[0];
                Class<? extends LivingEntity> cls = (Class<? extends LivingEntity>) a[1];
                MockBossState state = new MockBossState(cls == WitherSkeleton.class ? WitherSkeleton.class : Stray.class, loc);
                if (nextSpawnUuid.get() != null) {
                    state.uuid = nextSpawnUuid.get();
                }
                for (Object arg : a) {
                    if (arg instanceof java.util.function.Consumer c) {
                        c.accept(state.entity);
                    }
                }
                spawned.add(state);
                yield state.entity;
            }
            default -> null;
        });
        Server server = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getEntity" -> null;
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(server);
        JavaPlugin plugin = TestPluginSupport.plugin(new TestFileConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidRunService runService = new RaidRunService(
                plugin, config, worldService,
                new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                new RaidRecoveryStore(tempDir.resolve("pending.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        RaidBuildPlan plan = RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 25, 256, 63, 9, 42L, null, 12, 2);

        try {
            // Find a boss UUID where mult=1.0 produces only 1 boss artifact on Tier 3 (rng.nextInt(100) >= 60)
            String testRunId = "R-boss-mult";
            UUID chosenUuid = null;
            for (int i = 1; i <= 50; i++) {
                UUID candidate = new UUID(i, 999L);
                long s = RaidTreasureGenerator.mix64(candidate.getMostSignificantBits() ^ ((long) testRunId.hashCode() << 32));
                if (RaidArtifactCatalog.rollBossArtifacts(RaidTier.TIER_3, s, 1.0).size() == 1) {
                    chosenUuid = candidate;
                    break;
                }
            }
            assertNotNull(chosenUuid, "deterministic UUID with 1 boss artifact at mult=1.0 must exist");

            // Bind runService with FRENZY + ELITE_SURGE mutators -> lootBonusMultiplier() == 1.45 (>= 1.25 guarantees 2 artifacts)
            java.lang.reflect.Field mf = RaidRunService.class.getDeclaredField("activeMutators");
            mf.setAccessible(true);
            mf.set(runService, List.of(RaidMutator.FRENZY, RaidMutator.ELITE_SURGE));
            assertTrue(runService.lootBonusMultiplier() >= 1.25);

            RaidBossService bossService = new RaidBossService(plugin, config);
            bossService.bindRunService(runService);
            nextSpawnUuid.set(chosenUuid);
            assertTrue(bossService.spawnBossForRun(world, plan, testRunId, RaidTier.TIER_3, 1));
            MockBossState bossState = spawned.get(0);

            DamageSource dummySource = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
            List<ItemStack> drops = new ArrayList<>();
            bossService.onEntityDeath(new EntityDeathEvent(bossState.entity, dummySource, drops, 0));

            long artifactDrops = drops.stream().filter(s -> RaidArtifactItems.readAnyArtifactValueMinor(s) > 0L).count();
            assertEquals(2L, artifactDrops, "boss drops must apply runService.lootBonusMultiplier() for bonus artifact");
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void r2p11BossTomeOverflowHeldInRunLostOnDeathAndUntaggedOnExtract(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        World[] overworldHolder = new World[1];
        World overworld = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
            case "getName" -> "world";
            case "getSpawnLocation" -> new Location(overworldHolder[0], 0, 64, 0);
            default -> null;
        });
        overworldHolder[0] = overworld;
        World raidWorld = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
            case "getName" -> "fugu_raid";
            case "getSpawnLocation" -> new Location(null, 8, 64, 8);
            case "getEntities", "getEntitiesByClass", "getPlayers" -> List.of();
            default -> null;
        });
        UUID p1Id = UUID.fromString("00000000-0000-0000-0000-000000000011");
        ItemStack[] storage = new ItemStack[36];
        ItemStack[] armor = new ItemStack[4];
        AtomicReference<ItemStack> offHand = new AtomicReference<>(null);
        java.util.concurrent.atomic.AtomicBoolean inRaid = new java.util.concurrent.atomic.AtomicBoolean(true);
        List<String> messages = new ArrayList<>();
        org.bukkit.inventory.Inventory emptyTop =
                BukkitServerTestSupport.proxy(org.bukkit.inventory.Inventory.class, (m, a) -> switch (m.getName()) {
                    case "getType" -> org.bukkit.event.inventory.InventoryType.CRAFTING;
                    case "getSize" -> 0;
                    default -> null;
                });
        org.bukkit.inventory.InventoryView view =
                BukkitServerTestSupport.proxy(org.bukkit.inventory.InventoryView.class, (m, a) -> switch (m.getName()) {
                    case "getTopInventory" -> emptyTop;
                    default -> null;
                });
        org.bukkit.inventory.PlayerInventory inv = BukkitServerTestSupport.proxy(
                org.bukkit.inventory.PlayerInventory.class,
                (m, a) -> switch (m.getName()) {
                    case "getStorageContents" -> storage.clone();
                    case "getArmorContents" -> armor.clone();
                    case "getItemInOffHand" -> offHand.get();
                    case "getItemInMainHand" -> storage[0];
                    case "setItem" -> { storage[(Integer) a[0]] = (ItemStack) a[1]; yield null; }
                    case "setHelmet" -> { armor[3] = (ItemStack) a[0]; yield null; }
                    case "setChestplate" -> { armor[2] = (ItemStack) a[0]; yield null; }
                    case "setLeggings" -> { armor[1] = (ItemStack) a[0]; yield null; }
                    case "setBoots" -> { armor[0] = (ItemStack) a[0]; yield null; }
                    case "setItemInOffHand" -> { offHand.set((ItemStack) a[0]); yield null; }
                    case "addItem" -> {
                        ItemStack[] items = (ItemStack[]) a[0];
                        Map<Integer, ItemStack> overflow = new HashMap<>();
                        for (int k = 0; k < items.length; k++) {
                            ItemStack item = items[k];
                            boolean placed = false;
                            for (int i = 0; i < storage.length; i++) {
                                if (storage[i] == null || storage[i].getType().isAir()) {
                                    storage[i] = item;
                                    placed = true;
                                    break;
                                }
                            }
                            if (!placed) overflow.put(k, item);
                        }
                        yield overflow;
                    }
                    default -> null;
                });
        Player p1 = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> p1Id;
            case "getName" -> "bossHunter";
            case "isOnline" -> true;
            case "isDead" -> false;
            case "getWorld" -> inRaid.get() ? raidWorld : overworld;
            case "getLocation" -> new Location(inRaid.get() ? raidWorld : overworld, 8, 64, 8);
            case "getInventory" -> inv;
            case "getOpenInventory" -> view;
            case "getActivePotionEffects" -> List.of();
            case "getFoodLevel" -> 20;
            case "getSaturation" -> 5.0f;
            case "setItemOnCursor", "closeInventory", "saveData", "setLevel", "setExp", "setTotalExperience", "setHealth", "setFoodLevel", "setSaturation", "setFireTicks", "setFreezeTicks", "setRemainingAir", "setFallDistance", "removePotionEffect" -> null;
            case "sendMessage" -> { if (a.length > 0 && a[0] instanceof String s) messages.add(s); yield null; }
            case "teleport", "teleportAsync" -> { inRaid.set(false); yield m.getName().equals("teleport") ? true : java.util.concurrent.CompletableFuture.completedFuture(true); }
            default -> null;
        });
        Server server = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getPlayer" -> p1Id.equals(a[0]) ? p1 : null;
            case "getWorld" -> "fugu_raid".equals(a[0]) ? raidWorld : ("world".equals(a[0]) ? overworld : null);
            case "getWorlds" -> List.of(overworld, raidWorld);
            case "getOnlinePlayers" -> List.of(p1);
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(server);
        JavaPlugin plugin = TestPluginSupport.plugin(new TestFileConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        List<String> mailedB64 = new ArrayList<>();
        List<String> mailedKeys = new ArrayList<>();
        List<ItemStack> mailedCleanItems = new ArrayList<>();
        java.nio.file.Path recoveryPath = tempDir.resolve("pending.yml");
        RaidRunService runService = new RaidRunService(
                plugin,
                config,
                worldService,
                new RaidMailboxFallback(
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        (pid, key, b64, count) -> {
                            mailedKeys.add(key);
                            mailedB64.add(b64);
                            return RaidMailboxFallback.DeliveryOutcome.DELIVERED;
                        },
                        mailedCleanItems::add),
                new RaidRecoveryStore(recoveryPath, RaidLootTagVanillaTest.PaperRuntime.silentLogger()));

        try {
            java.lang.reflect.Field sf = RaidRunService.class.getDeclaredField("session");
            sf.setAccessible(true);
            RaidRunSession session = (RaidRunSession) sf.get(runService);

            // (a) Full inventory boss defeat -> held in run -> settleDeath discards completely (0 tomes, 0 mail, 0 recovery)
            for (int i = 0; i < storage.length; i++) {
                storage[i] = new ItemStack(org.bukkit.Material.STONE, 1);
            }
            session.beginStarting("run-death", 1L, 1L, RaidTier.TIER_3);
            session.activate(1_000_000_000L, 600);
            session.addParticipant(p1Id);
            runService.onBossDefeated(RaidTier.TIER_3, List.of(p1Id));

            assertTrue(messages.stream().anyMatch(m -> m.contains("ラン内一時保管")),
                    "boss overflow must notify in-run temporary hold instead of immediate mail");
            assertTrue(mailedB64.isEmpty(), "active raid boss overflow must NOT immediately mail");
            assertTrue(new RaidRecoveryStore(recoveryPath, RaidLootTagVanillaTest.PaperRuntime.silentLogger()).load().isEmpty(),
                    "active raid boss overflow must NOT persist into RaidRecoveryStore before extract");

            runService.settleDeath(p1);
            for (ItemStack slot : storage) {
                assertFalse(RaidSealedTomeItems.isSealedTome(slot), "death must discard held boss tome");
            }
            assertTrue(mailedB64.isEmpty(), "death must NEVER mail held boss tome");

            // (b-1) Full inventory boss defeat -> settleExtract with room freed/available -> receives untagged clean tome in inventory
            inRaid.set(true);
            session.tryBeginFinishing();
            session.finishToIdle();
            messages.clear();
            for (int i = 0; i < storage.length; i++) {
                storage[i] = new ItemStack(org.bukkit.Material.STONE, 1);
            }
            session.beginStarting("run-extract-inv", 2L, 2L, RaidTier.TIER_3);
            session.activate(1_000_000_000L, 600);
            session.addParticipant(p1Id);
            runService.onBossDefeated(RaidTier.TIER_3, List.of(p1Id));
            // Player drops 1 stone before extracting so direct inventory delivery succeeds
            storage[0] = null;
            runService.settleExtract(p1, new RaidExtractPoint(RaidExtractPoint.PRIMARY_ID, 0, 8, 64, 8, new RaidCell(0, 0)));
            ItemStack extractedDirect = storage[0];
            assertNotNull(extractedDirect, "extract must deliver held boss tome into free inventory slot");
            assertTrue(RaidSealedTomeItems.isSealedTome(extractedDirect));
            assertEquals(3, RaidSealedTomeItems.sealedTier(extractedDirect));
            assertTrue(RaidSealedTomeItems.isFromBoss(extractedDirect));
            assertFalse(RaidLootTag.isRaidLoot(extractedDirect), "extracted boss tome must strip raid_loot tag");
            assertEquals(null, RaidLootTag.runId(extractedDirect));

            // (b-2) Full inventory boss defeat -> settleExtract still full -> delivered via mailbox with raid_loot stripped
            inRaid.set(true);
            session.tryBeginFinishing();
            session.finishToIdle();
            mailedB64.clear();
            mailedKeys.clear();
            for (int i = 0; i < storage.length; i++) {
                storage[i] = new ItemStack(org.bukkit.Material.STONE, 1);
            }
            session.beginStarting("run-extract-mail", 3L, 3L, RaidTier.TIER_3);
            session.activate(1_000_000_000L, 600);
            session.addParticipant(p1Id);
            runService.onBossDefeated(RaidTier.TIER_3, List.of(p1Id));
            runService.settleExtract(p1, new RaidExtractPoint(RaidExtractPoint.PRIMARY_ID, 0, 8, 64, 8, new RaidCell(0, 0)));
            assertEquals(1, mailedB64.size(), "full extract overflow must deliver held boss tome via mailboxFallback");
            assertTrue(mailedKeys.get(0).startsWith("raid:boss_tome:run-extract-mail:"));
            assertEquals(1, mailedCleanItems.size());
            ItemStack mailedTome = mailedCleanItems.get(0);
            assertNotNull(mailedTome);
            assertTrue(RaidSealedTomeItems.isSealedTome(mailedTome));
            assertEquals(3, RaidSealedTomeItems.sealedTier(mailedTome));
            assertTrue(RaidSealedTomeItems.isFromBoss(mailedTome));
            assertFalse(RaidLootTag.isRaidLoot(mailedTome), "mailbox boss tome must NEVER carry raid_loot tag");
            assertEquals(null, RaidLootTag.runId(mailedTome));
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void clampedPaperMaxHealthAt1024SupportsT1PartyBossAndT3FourPlayerBossWithVirtualHpPhaseAndContributors() {
        final double spigotCap = 1024.0;
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        class ClampingEntityState {
            final UUID uuid = UUID.randomUUID();
            final Set<String> tags = new HashSet<>();
            final PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
            final Map<Attribute, Double> attrBases = new HashMap<>();
            Location location;
            double health = 20.0;
            boolean valid = true;
            boolean dead = false;
            boolean removed = false;
            final LivingEntity entity;

            ClampingEntityState(Class<? extends LivingEntity> iface, Location loc) {
                this.location = loc;
                this.attrBases.put(Attribute.MAX_HEALTH, 20.0);
                this.attrBases.put(Attribute.ATTACK_DAMAGE, 5.0);
                this.attrBases.put(Attribute.KNOCKBACK_RESISTANCE, 0.0);
                EntityEquipment eq = BukkitServerTestSupport.proxy(EntityEquipment.class, (m, a) -> null);
                this.entity = iface.cast(Proxy.newProxyInstance(
                        iface.getClassLoader(),
                        new Class<?>[] {iface},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "getUniqueId" -> uuid;
                            case "getScoreboardTags" -> tags;
                            case "addScoreboardTag" -> tags.add((String) args[0]);
                            case "getPersistentDataContainer" -> pdc;
                            case "getWorld" -> location.getWorld();
                            case "getLocation" -> location;
                            case "isValid" -> valid && !removed;
                            case "isDead" -> dead;
                            case "remove" -> { removed = true; valid = false; yield null; }
                            case "getEquipment" -> eq;
                            case "getAttribute" -> {
                                Attribute attr = (Attribute) args[0];
                                yield attr == null ? null : BukkitServerTestSupport.proxy(AttributeInstance.class, (am, aa) -> switch (am.getName()) {
                                    case "getAttribute" -> attr;
                                    case "getBaseValue" -> attrBases.getOrDefault(attr, 0.0);
                                    case "getValue" -> {
                                        double base = attrBases.getOrDefault(attr, 0.0);
                                        yield attr == Attribute.MAX_HEALTH ? Math.min(spigotCap, base) : base;
                                    }
                                    case "setBaseValue" -> {
                                        attrBases.put(attr, ((Number) aa[0]).doubleValue());
                                        yield null;
                                    }
                                    default -> null;
                                });
                            }
                            case "getHealth" -> health;
                            case "setHealth" -> {
                                double h = ((Number) args[0]).doubleValue();
                                double cap = Math.min(spigotCap, attrBases.getOrDefault(Attribute.MAX_HEALTH, 20.0));
                                if (h < 0.0 || h > cap) {
                                    throw new IllegalArgumentException("Health value (" + h + ") must be between 0 and " + cap);
                                }
                                health = h;
                                yield null;
                            }
                            case "getAbsorptionAmount" -> 0.0;
                            default -> defaultZero(method.getReturnType());
                        }));
            }
        }

        List<ClampingEntityState> spawned = new ArrayList<>();
        World world = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
            case "getName" -> "fugu_raid";
            case "getPlayers", "getEntities", "getEntitiesByClass" -> List.of();
            case "spawn" -> {
                Location loc = (Location) a[0];
                Class<? extends LivingEntity> cls = (Class<? extends LivingEntity>) a[1];
                Class<? extends LivingEntity> iface = cls == Blaze.class ? Blaze.class
                        : (cls == PiglinBrute.class ? PiglinBrute.class
                        : (cls == Stray.class ? Stray.class : WitherSkeleton.class));
                ClampingEntityState st = new ClampingEntityState(iface, loc);
                for (Object arg : a) {
                    if (arg instanceof java.util.function.Consumer c) {
                        c.accept(st.entity);
                    }
                }
                spawned.add(st);
                yield st.entity;
            }
            default -> null;
        });
        Server testServer = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getWorld" -> "fugu_raid".equals(a[0]) ? world : null;
            case "getEntity" -> {
                UUID id = (UUID) a[0];
                yield spawned.stream().filter(s -> s.uuid.equals(id) && !s.removed).map(s -> s.entity).findFirst().orElse(null);
            }
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(testServer);
        JavaPlugin plugin = TestPluginSupport.plugin(new TestFileConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidBossService service = new RaidBossService(plugin, config);
        RaidBuildPlan plan = RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 25, 256, 63, 9, 42L, null, 12, 2);

        try {
            // 1. Tier 1 Iron Warden in 2-player party: desired 3100.0 clamped by Spigot to 1024.0
            assertTrue(service.spawnBossForRun(world, plan, "R-clamp-t1", RaidTier.TIER_1, 2));
            ClampingEntityState warden = spawned.get(0);
            assertEquals(1024.0, warden.health, 1e-9);
            assertEquals(1024.0, service.activeBossPhysicalMaxHp(), 1e-9);
            assertEquals(3100.0, service.activeBossMaxHp(), 1e-9);
            assertEquals(3100.0, service.activeBossHp(), 1e-9);
            assertEquals(1024.0 / 3100.0, service.hpScale(), 1e-9);

            UUID pBig = UUID.randomUUID();
            UUID pMin = UUID.randomUUID();
            UUID pLow = UUID.randomUUID();
            Player big = BukkitServerTestSupport.proxy(Player.class, (m, a) -> "getUniqueId".equals(m.getName()) ? pBig : null);
            Player min = BukkitServerTestSupport.proxy(Player.class, (m, a) -> "getUniqueId".equals(m.getName()) ? pMin : null);
            Player low = BukkitServerTestSupport.proxy(Player.class, (m, a) -> "getUniqueId".equals(m.getName()) ? pLow : null);
            DamageSource dummySource = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);

            // Hit of 1550.0 virtual damage -> scaled physical damage == 512.0, virtual HP becomes 1550.0
            EntityDamageByEntityEvent bigHit = new EntityDamageByEntityEvent(
                    big, warden.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 1550.0);
            service.onEntityDamage(bigHit);
            assertEquals(512.0, bigHit.getDamage(), 1e-6);
            service.onEntityDamageByEntityMonitor(bigHit);
            warden.health = Math.max(0.0, warden.health - bigHit.getFinalDamage());
            assertEquals(1550.0, service.activeBossHp(), 1e-6);
            assertEquals(1550.0, service.playerDamage(pBig), 1e-6);

            // Contributor threshold 1% of 3100.0 = 31.0 (unscaled damage recorded in ledger)
            EntityDamageByEntityEvent minHit = new EntityDamageByEntityEvent(
                    min, warden.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 31.0);
            service.onEntityDamage(minHit);
            service.onEntityDamageByEntityMonitor(minHit);
            warden.health = Math.max(0.0, warden.health - minHit.getFinalDamage());

            EntityDamageByEntityEvent lowHit = new EntityDamageByEntityEvent(
                    low, warden.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 30.9);
            service.onEntityDamage(lowHit);
            service.onEntityDamageByEntityMonitor(lowHit);
            warden.health = Math.max(0.0, warden.health - lowHit.getFinalDamage());
            assertEquals(List.of(pBig, pMin), service.eligibleContributors());

            // Lethal virtual damage guarantees >= remaining physical HP so entity cannot stay alive on 0.0001 HP
            double remVirtual = service.activeBossHp();
            EntityDamageByEntityEvent killHit = new EntityDamageByEntityEvent(
                    big, warden.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, remVirtual);
            service.onEntityDamage(killHit);
            assertTrue(killHit.getDamage() >= warden.health, "lethal scaled blow must cover full remaining physical HP");

            spawned.clear();

            // 2. Tier 3 Forge Titan in 4-player party: desired 21200.0 clamped to 1024.0, Phase 2 triggers at 50% virtual HP
            assertTrue(service.spawnBossForRun(world, plan, "R-clamp-t3", RaidTier.TIER_3, 4));
            ClampingEntityState titan = spawned.get(0);
            assertEquals(1024.0, titan.health, 1e-9);
            assertEquals(21200.0, service.activeBossMaxHp(), 1e-9);
            assertEquals(21200.0, service.activeBossHp(), 1e-9);

            titan.health = 512.0; // exact 50% physical == 10600.0 virtual
            assertEquals(10600.0, service.activeBossHp(), 1e-6);
            long t0 = System.nanoTime();
            service.tickBossStep(titan.entity, t0);
            assertEquals(2, service.bossPhase(), "Phase 2 must trigger at 50% virtual HP even when physically clamped at 1024");

            // Overheat 1.4x multiplier + hpScale
            EntityDamageByEntityEvent heatHit = new EntityDamageByEntityEvent(
                    big, titan.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 100.0);
            service.onEntityDamage(heatHit);
            assertEquals(140.0 * (1024.0 / 21200.0), heatHit.getDamage(), 1e-6);
            service.onEntityDamageByEntityMonitor(heatHit);
            assertEquals(140.0, service.playerDamage(pBig), 1e-6);
        } finally {
            service.shutdown(world);
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void pillarUnloadVsConfirmedDisappearanceVsRegularBreakAndReleaseOnPurgeShutdown() {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        List<MockBossState> spawned = new ArrayList<>();
        Set<Long> activeTickets = new HashSet<>();
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "fugu_raid";
                                    case "getPlayers" -> List.of();
                                    case "addPluginChunkTicket" -> {
                                        activeTickets.add(
                                                (((long) (Integer) a[0]) << 32)
                                                        | (((Integer) a[1]) & 0xFFFFFFFFL));
                                        yield true;
                                    }
                                    case "removePluginChunkTicket" -> {
                                        activeTickets.remove(
                                                (((long) (Integer) a[0]) << 32)
                                                        | (((Integer) a[1]) & 0xFFFFFFFFL));
                                        yield true;
                                    }
                                    case "getEntities" -> {
                                        List<Entity> out = new ArrayList<>();
                                        for (MockBossState s : spawned) {
                                            if (!s.removed) out.add(s.entity);
                                        }
                                        yield out;
                                    }
                                    case "spawn" -> {
                                        Location loc = (Location) a[0];
                                        Class<? extends LivingEntity> cls = (Class<? extends LivingEntity>) a[1];
                                        Class<? extends LivingEntity> iface =
                                                cls == Blaze.class
                                                        ? Blaze.class
                                                        : (cls == PiglinBrute.class
                                                                ? PiglinBrute.class
                                                                : (cls == Stray.class
                                                                        ? Stray.class
                                                                        : WitherSkeleton.class));
                                        MockBossState state = new MockBossState(iface, loc);
                                        for (Object arg : a) {
                                            if (arg instanceof java.util.function.Consumer c) {
                                                c.accept(state.entity);
                                            }
                                        }
                                        spawned.add(state);
                                        yield state.entity;
                                    }
                                    default -> null;
                                });
        Server testServer =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getWorld".equals(m.getName()) && a.length > 0 && "fugu_raid".equals(a[0])) {
                                return world;
                            }
                            if ("getEntity".equals(m.getName()) && a.length > 0 && a[0] instanceof UUID id) {
                                for (MockBossState s : spawned) {
                                    if (s.uuid.equals(id) && !s.removed) return s.entity;
                                }
                                return null;
                            }
                            try {
                                return m.invoke(delegate, a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        Server prev = BukkitServerTestSupport.install(testServer);
        JavaPlugin plugin =
                TestPluginSupport.enabledPlugin(
                        new TestFileConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidBossService service = new RaidBossService(plugin, new RaidConfig(plugin));
        RaidBuildPlan plan =
                RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 25, 256, 63, 9, 42L, null, 12, 2);
        Chunk chunk = BukkitServerTestSupport.proxy(Chunk.class, (m, a) -> "getWorld".equals(m.getName()) ? world : null);
        DamageSource dummySource = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
        try {
            // --- Temporary unload vs confirmed disappearance ---
            assertTrue(service.spawnBossForRun(world, plan, "R-pillar", RaidTier.TIER_2, 1));
            MockBossState lich = spawned.get(0);
            assertTrue(lich.persistent, "boss must persist for the active run");
            lich.health = service.bossMaxHp() * 0.60;
            long t0 = System.nanoTime();
            service.tickBossStep(lich.entity, t0);
            List<MockBossState> pillars =
                    spawned.stream().filter(s -> RaidBossService.isOwnedPillar(s.entity)).toList();
            assertEquals(2, pillars.size());
            assertTrue(pillars.stream().allMatch(p -> p.persistent), "pillars must persist for the active run");
            assertEquals(0.50, service.currentDamageMultiplier(t0 + 1_000_000_000L), 1e-9);

            MockBossState p1 = pillars.get(0);
            MockBossState p2 = pillars.get(1);
            // Chunk unload: tracked as temporarily unloaded, reduction retained, no break window.
            service.onEntityRemove(new EntityRemoveEvent(p1.entity, EntityRemoveEvent.Cause.UNLOAD));
            p1.removed = true; // simulate the unloaded (not loaded) state
            assertTrue(service.isPillarTemporarilyUnloaded(p1.uuid));
            assertEquals(1, service.activePillarCount());
            assertEquals(2, service.trackedPillarCount(), "unloaded pillar must stay tracked");
            assertEquals(0.50, service.currentDamageMultiplier(t0 + 1_000_000_000L), 1e-9);
            service.tickBossStep(lich.entity, t0 + 2_000_000_000L);
            assertEquals(2, service.trackedPillarCount(), "self-repair must not confirm an unloaded pillar gone");

            // Reload: re-registers uniquely (duplicate load is a no-op).
            p1.removed = false;
            service.onEntitiesLoad(new EntitiesLoadEvent(chunk, List.of(p1.entity)));
            service.onEntitiesLoad(new EntitiesLoadEvent(chunk, List.of(p1.entity)));
            assertFalse(service.isPillarTemporarilyUnloaded(p1.uuid));
            assertEquals(2, service.activePillarCount());
            assertEquals(2, service.trackedPillarCount());

            // Confirmed non-death disappearance of p1: untracked, reduction remains for p2.
            service.onEntityRemove(new EntityRemoveEvent(p1.entity, EntityRemoveEvent.Cause.DESPAWN));
            assertEquals(1, service.trackedPillarCount());
            assertEquals(0.50, service.currentDamageMultiplier(t0 + 2_000_000_000L), 1e-9);

            // Silent disappearance of p2 (no event): self-repair releases the reduction
            // without granting the break window.
            p2.removed = true;
            long now = System.nanoTime();
            assertEquals(1.0, service.currentDamageMultiplier(now), 1e-9, "confirmed disappearance must release 50% DR");
            assertEquals(1.0, service.currentDamageMultiplier(now + 500_000_000L), 1e-9, "no break window on disappearance");
            assertEquals(0, service.trackedPillarCount());

            // --- Regular destruction keeps the break window ---
            spawned.clear();
            assertTrue(service.spawnBossForRun(world, plan, "R-pillar-break", RaidTier.TIER_2, 1));
            MockBossState lich2 = spawned.get(0);
            lich2.health = service.bossMaxHp() * 0.60;
            service.tickBossStep(lich2.entity, System.nanoTime());
            List<MockBossState> pillars2 =
                    spawned.stream().filter(s -> RaidBossService.isOwnedPillar(s.entity)).toList();
            assertEquals(2, pillars2.size());
            for (MockBossState p : pillars2) {
                service.onEntityDeath(new EntityDeathEvent(p.entity, dummySource, new ArrayList<>()));
            }
            long afterDestroy = System.nanoTime();
            assertEquals(0, service.trackedPillarCount());
            assertEquals(1.35, service.currentDamageMultiplier(afterDestroy + 1_000_000_000L), 1e-9, "regular destruction must keep break window");

            // --- Release on purge (run end/abort) and on shutdown (plugin disable) ---
            spawned.clear();
            assertTrue(service.spawnBossForRun(world, plan, "R-pillar-purge", RaidTier.TIER_2, 1));
            assertTrue(service.ticketedChunkCount() > 0);
            MockBossState lich3 = spawned.get(0);
            lich3.health = service.bossMaxHp() * 0.60;
            service.tickBossStep(lich3.entity, System.nanoTime());
            assertTrue(service.trackedPillarCount() > 0);
            service.purgeOwnedEntities(world);
            assertEquals(0, service.trackedPillarCount());
            assertEquals(0, service.activePillarCount());
            assertEquals(0, service.ticketedChunkCount());
            assertTrue(activeTickets.isEmpty());

            spawned.clear();
            assertTrue(service.spawnBossForRun(world, plan, "R-pillar-shutdown", RaidTier.TIER_2, 1));
            MockBossState lich4 = spawned.get(0);
            lich4.health = service.bossMaxHp() * 0.60;
            service.tickBossStep(lich4.entity, System.nanoTime());
            assertTrue(service.trackedPillarCount() > 0);
            service.shutdown(world);
            assertEquals(0, service.trackedPillarCount());
            assertEquals(0, service.ticketedChunkCount());
            assertFalse(service.isBossActive());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void virtualHpConversionUsesFinalDamageAndLethalBlowFiresOnce() {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        List<ClampBossState> spawned = new ArrayList<>();
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "fugu_raid";
                                    case "getPlayers", "getEntities", "getEntitiesByClass" -> List.of();
                                    case "spawn" -> {
                                        Location loc = (Location) a[0];
                                        Class<? extends LivingEntity> cls = (Class<? extends LivingEntity>) a[1];
                                        Class<? extends LivingEntity> iface =
                                                cls == Blaze.class
                                                        ? Blaze.class
                                                        : (cls == PiglinBrute.class
                                                                ? PiglinBrute.class
                                                                : (cls == Stray.class
                                                                        ? Stray.class
                                                                        : WitherSkeleton.class));
                                        ClampBossState st = new ClampBossState(iface, loc);
                                        for (Object arg : a) {
                                            if (arg instanceof java.util.function.Consumer c) {
                                                c.accept(st.entity);
                                            }
                                        }
                                        spawned.add(st);
                                        yield st.entity;
                                    }
                                    default -> null;
                                });
        Server testServer =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getWorld".equals(m.getName()) && a.length > 0 && "fugu_raid".equals(a[0])) {
                                return world;
                            }
                            if ("getEntity".equals(m.getName()) && a.length > 0 && a[0] instanceof UUID id) {
                                return spawned.stream()
                                        .filter(s -> s.uuid.equals(id) && s.valid)
                                        .map(s -> s.entity)
                                        .findFirst()
                                        .orElse(null);
                            }
                            try {
                                return m.invoke(delegate, a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        Server prev = BukkitServerTestSupport.install(testServer);
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidBossService service = new RaidBossService(plugin, new RaidConfig(plugin));
        RaidBuildPlan plan =
                RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 25, 256, 63, 9, 42L, null, 12, 2);
        DamageSource dummySource = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
        try {
            assertTrue(service.spawnBossForRun(world, plan, "R-virt", RaidTier.TIER_1, 2));
            ClampBossState boss = spawned.get(0);
            double scale = service.hpScale();
            assertEquals(1024.0 / 3100.0, scale, 1e-9);
            assertEquals(1024.0, boss.health, 1e-9);

            UUID pArmored = UUID.randomUUID();
            UUID pSameFinal = UUID.randomUUID();
            UUID pNakedRaw = UUID.randomUUID();
            UUID pLethal = UUID.randomUUID();
            Player armoredPlayer = BukkitServerTestSupport.proxy(Player.class, (m, a) -> "getUniqueId".equals(m.getName()) ? pArmored : null);
            Player sameFinalPlayer = BukkitServerTestSupport.proxy(Player.class, (m, a) -> "getUniqueId".equals(m.getName()) ? pSameFinal : null);
            Player nakedPlayer = BukkitServerTestSupport.proxy(Player.class, (m, a) -> "getUniqueId".equals(m.getName()) ? pNakedRaw : null);
            Player lethalPlayer = BukkitServerTestSupport.proxy(Player.class, (m, a) -> "getUniqueId".equals(m.getName()) ? pLethal : null);

            // Armored: raw BASE 100 with ARMOR -60 -> final 40. Scaling must be final-based:
            // desired final 40*scale, BASE shifted by the delta (armor absolute kept).
            Map<EntityDamageEvent.DamageModifier, Double> armoredMods = new HashMap<>();
            armoredMods.put(EntityDamageEvent.DamageModifier.BASE, 100.0);
            armoredMods.put(EntityDamageEvent.DamageModifier.ARMOR, -60.0);
            Map<EntityDamageEvent.DamageModifier, com.google.common.base.Function<? super Double, Double>> armoredFns = new HashMap<>();
            armoredFns.put(EntityDamageEvent.DamageModifier.BASE, x -> x);
            armoredFns.put(EntityDamageEvent.DamageModifier.ARMOR, x -> -0.6 * x);
            EntityDamageByEntityEvent armoredHit =
                    new EntityDamageByEntityEvent(
                            armoredPlayer, boss.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, armoredMods, armoredFns);
            assertEquals(40.0, armoredHit.getFinalDamage(), 1e-9);
            service.onEntityDamage(armoredHit);
            assertEquals(40.0 * scale, armoredHit.getFinalDamage(), 1e-6, "scaled final must derive from post-armor final");
            assertEquals(100.0 - 40.0 + 40.0 * scale, armoredHit.getDamage(), 1e-6);
            service.onEntityDamageByEntityMonitor(armoredHit);
            assertEquals(40.0, service.playerDamage(pArmored), 1e-6);
            boss.health -= armoredHit.getFinalDamage();

            // Same final (40) unarmored must yield the same virtual decrease (40).
            EntityDamageByEntityEvent sameFinalHit =
                    new EntityDamageByEntityEvent(
                            sameFinalPlayer, boss.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 40.0);
            service.onEntityDamage(sameFinalHit);
            service.onEntityDamageByEntityMonitor(sameFinalHit);
            assertEquals(40.0, service.playerDamage(pSameFinal), 1e-6, "same final damage must give same virtual damage");
            boss.health -= sameFinalHit.getFinalDamage();

            // Same raw (100) unarmored must deal more virtual damage: armor reduction survives.
            EntityDamageByEntityEvent nakedHit =
                    new EntityDamageByEntityEvent(
                            nakedPlayer, boss.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 100.0);
            service.onEntityDamage(nakedHit);
            service.onEntityDamageByEntityMonitor(nakedHit);
            assertEquals(100.0, service.playerDamage(pNakedRaw), 1e-6, "armor reduction must survive scaling");
            assertTrue(service.playerDamage(pArmored) < service.playerDamage(pNakedRaw));
            boss.health -= nakedHit.getFinalDamage();

            // Lethal: remaining physical == 40*scale (remaining virtual 40). An armored final
            // of exactly 40 is lethal; the raised final must cover remaining physical health
            // despite armor, and the ledger clamps to the remaining virtual 40 exactly once.
            boss.health = 40.0 * scale;
            // Fresh modifier map: the event constructor retains the map and damage scaling
            // mutates BASE in place, which would corrupt a reused map.
            Map<EntityDamageEvent.DamageModifier, Double> lethalMods = new HashMap<>();
            lethalMods.put(EntityDamageEvent.DamageModifier.BASE, 100.0);
            lethalMods.put(EntityDamageEvent.DamageModifier.ARMOR, -60.0);
            EntityDamageByEntityEvent lethalHit =
                    new EntityDamageByEntityEvent(
                            lethalPlayer, boss.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, lethalMods, armoredFns);
            service.onEntityDamage(lethalHit);
            assertEquals(40.0 * scale + 1.0, lethalHit.getFinalDamage(), 1e-6, "lethal final must cover remaining physical HP");
            assertTrue(lethalHit.getFinalDamage() > boss.health);
            service.onEntityDamageByEntityMonitor(lethalHit);
            assertEquals(40.0, service.playerDamage(pLethal), 1e-6, "lethal credit clamps to remaining virtual HP");
            boss.health = 0.0;
            service.onEntityDamageByEntityMonitor(lethalHit);
            assertEquals(40.0, service.playerDamage(pLethal), 1e-6, "lethal credit must fire only once");
        } finally {
            service.shutdown(world);
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void bossDamageGateRequiresSameRunParticipantInsideArenaOutsideSafeZone(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        List<MockBossState> spawned = new ArrayList<>();
        Map<UUID, Player> playersById = new HashMap<>();
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "fugu_raid";
                                    case "getPlayers" -> List.of();
                                    case "getEntities" -> {
                                        List<Entity> out = new ArrayList<>();
                                        for (MockBossState s : spawned) {
                                            if (!s.removed) out.add(s.entity);
                                        }
                                        yield out;
                                    }
                                    case "spawn" -> {
                                        Location loc = (Location) a[0];
                                        Class<? extends LivingEntity> cls = (Class<? extends LivingEntity>) a[1];
                                        Class<? extends LivingEntity> iface =
                                                cls == Blaze.class
                                                        ? Blaze.class
                                                        : (cls == PiglinBrute.class
                                                                ? PiglinBrute.class
                                                                : (cls == Stray.class
                                                                        ? Stray.class
                                                                        : WitherSkeleton.class));
                                        MockBossState state = new MockBossState(iface, loc);
                                        for (Object arg : a) {
                                            if (arg instanceof java.util.function.Consumer c) {
                                                c.accept(state.entity);
                                            }
                                        }
                                        spawned.add(state);
                                        yield state.entity;
                                    }
                                    default -> null;
                                });
        Server testServer =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getWorld".equals(m.getName()) && a.length > 0 && "fugu_raid".equals(a[0])) {
                                return world;
                            }
                            if ("getEntity".equals(m.getName()) && a.length > 0 && a[0] instanceof UUID id) {
                                for (MockBossState s : spawned) {
                                    if (s.uuid.equals(id) && !s.removed) return s.entity;
                                }
                                return null;
                            }
                            if ("getPlayer".equals(m.getName()) && a.length > 0 && a[0] instanceof UUID id) {
                                return playersById.get(id);
                            }
                            try {
                                return m.invoke(delegate, a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        Server prev = BukkitServerTestSupport.install(testServer);
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidRunService runService =
                new RaidRunService(
                        plugin,
                        config,
                        worldService,
                        new RaidMailboxFallback(
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        new RaidRecoveryStore(tempDir.resolve("pending.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        RaidBossService service = new RaidBossService(plugin, config);
        service.bindRunService(runService);
        RaidBuildPlan plan =
                RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 25, 256, 63, 9, 42L, null, 12, 2);
        DamageSource dummySource = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
        try {
            RaidBossSpawn sp = plan.bossSpawn();
            Location center = new Location(world, sp.centerX(), sp.centerY(), sp.centerZ());
            GatePlayer participant = new GatePlayer(UUID.randomUUID(), center.clone().add(2.0, 0.0, 0.0));
            GatePlayer outsider = new GatePlayer(UUID.randomUUID(), center.clone().add(2.0, 0.0, 0.0));
            playersById.put(participant.uuid, participant.player);
            playersById.put(outsider.uuid, outsider.player);

            RaidRunSession session = runService.sessionForTest();
            session.beginStarting("R-gate", 1L, 1L, RaidTier.TIER_1);
            session.activate(System.nanoTime(), 900);
            session.addParticipant(participant.uuid);

            assertTrue(service.spawnBossForRun(world, plan, "R-gate", RaidTier.TIER_1, 1));
            assertTrue(service.isInsideArena(participant.location), "fixture location must be inside the arena");
            MockBossState boss = spawned.get(0);

            java.util.function.Function<Entity, Boolean> cancelled =
                    damager -> {
                        EntityDamageByEntityEvent ev =
                                new EntityDamageByEntityEvent(
                                        damager, boss.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 10.0);
                        service.onEntityDamageByEntityLowest(ev);
                        return ev.isCancelled();
                    };

            // Participant inside arena: allowed, and MONITOR records the damage.
            EntityDamageByEntityEvent allowedHit =
                    new EntityDamageByEntityEvent(
                            participant.player, boss.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 10.0);
            service.onEntityDamageByEntityLowest(allowedHit);
            assertFalse(allowedHit.isCancelled(), "same-run participant inside arena must damage the boss");
            service.onEntityDamage(allowedHit);
            service.onEntityDamageByEntityMonitor(allowedHit);
            assertEquals(10.0, service.playerDamage(participant.uuid), 1e-9);

            // Outside arena: denied. Back inside: allowed again.
            participant.location = center.clone().add(60.0, 0.0, 0.0);
            assertTrue(cancelled.apply(participant.player), "attack from outside the arena must be denied");
            participant.location = center.clone().add(2.0, 0.0, 0.0);
            assertFalse(cancelled.apply(participant.player));

            // Safe zone (even inside arena bounds): protection wins.
            java.lang.reflect.Field safeField = RaidBossService.class.getDeclaredField("safeZones");
            safeField.setAccessible(true);
            int bx = center.getBlockX();
            int by = center.getBlockY();
            int bz = center.getBlockZ();
            safeField.set(
                    service,
                    List.of(new RaidMobService.SafeZoneBox(bx - 3, bx + 3, by - 3, by + 3, bz - 3, bz + 3)));
            assertTrue(cancelled.apply(participant.player), "attack from a safe zone must be denied");
            safeField.set(service, List.of());
            assertFalse(cancelled.apply(participant.player));

            // Non-participant inside arena: denied (different/no run).
            assertTrue(cancelled.apply(outsider.player), "non-participant must be denied");

            // Stale boss from another run: denied even for a participant inside the arena.
            MockBossState staleBoss = new MockBossState(PiglinBrute.class, center.clone());
            RaidBossService.configureBoss(staleBoss.entity, RaidBossArchetype.IRON_WARDEN, "R-other", 2000.0, 14.0);
            EntityDamageByEntityEvent staleHit =
                    new EntityDamageByEntityEvent(
                            participant.player, staleBoss.entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySource, 10.0);
            service.onEntityDamageByEntityLowest(staleHit);
            assertTrue(staleHit.isCancelled(), "boss of another run must be denied");

            // Projectile attributed to the participant shooter: same criteria on shooter position.
            org.bukkit.entity.Projectile projectile =
                    BukkitServerTestSupport.proxy(
                            org.bukkit.entity.Projectile.class,
                            (m, a) -> "getShooter".equals(m.getName()) ? participant.player : null);
            assertFalse(cancelled.apply(projectile), "projectile from participant inside arena must be allowed");
            participant.location = center.clone().add(60.0, 0.0, 0.0);
            assertTrue(cancelled.apply(projectile), "projectile shot from outside the arena must be denied");
            participant.location = center.clone().add(2.0, 0.0, 0.0);

            // Tamed wolf attributed to the owner: owner's position governs, not the wolf's.
            Wolf wolf =
                    BukkitServerTestSupport.proxy(
                            Wolf.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> UUID.randomUUID();
                                        case "isTamed" -> true;
                                        case "getOwnerUniqueId" -> participant.uuid;
                                        case "getLocation" -> center.clone();
                                        default -> null;
                                    });
            assertFalse(cancelled.apply(wolf), "owned pet of a participant inside arena must be allowed");
            participant.location = center.clone().add(60.0, 0.0, 0.0);
            assertTrue(cancelled.apply(wolf), "owned pet attack commanded from outside must be denied");
            participant.location = center.clone().add(2.0, 0.0, 0.0);

            // Owner Player unresolvable (offline): indirect attacks are denied even though
            // the wolf/projectile entity itself is inside the arena (no location fallback).
            org.bukkit.entity.Projectile wolfProjectile =
                    BukkitServerTestSupport.proxy(
                            org.bukkit.entity.Projectile.class,
                            (m, a) -> "getShooter".equals(m.getName()) ? wolf : null);
            playersById.remove(participant.uuid);
            assertTrue(cancelled.apply(wolf), "pet attack with unresolvable owner must be denied");
            assertTrue(cancelled.apply(wolfProjectile), "projectile from owned pet with unresolvable owner must be denied");
            playersById.put(participant.uuid, participant.player);
            assertFalse(cancelled.apply(wolf), "pet attack must be allowed again once the owner resolves");

            // Unattributable damager inside the arena: denied.
            Zombie zombie =
                    BukkitServerTestSupport.proxy(
                            Zombie.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> UUID.randomUUID();
                                        case "getLocation" -> center.clone();
                                        case "getPersistentDataContainer" -> RaidLootTagVanillaTest.PaperRuntime.newPdc();
                                        default -> null;
                                    });
            assertTrue(cancelled.apply(zombie), "unattributable attack must be denied");
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    /** Recording BetterModel bridge for reload attach assertions. */
    private static final class RecordingBridge implements RaidBetterModel.Bridge {
        final List<UUID> attachBossIds = new ArrayList<>();

        @Override public boolean available() { return true; }
        @Override public void attach(org.bukkit.plugin.Plugin plugin, LivingEntity boss, String modelId, float scale) {
            attachBossIds.add(boss.getUniqueId());
        }
        @Override public void play(org.bukkit.plugin.Plugin plugin, LivingEntity boss, String modelId, String clip, boolean holdLast) {}
        @Override public void stop(LivingEntity boss, String clip) {}
        @Override public void snap(LivingEntity boss) {}
        @Override public void resync(LivingEntity boss) {}
        @Override public void detach(UUID bossId) {}
    }

    @Test
    @SuppressWarnings("unchecked")
    void bossReloadRestartsAiAndModelAttachAndOrphanedPillarIsRemovedOnLoad() {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        List<MockBossState> spawned = new ArrayList<>();
        List<Runnable> timerTasks = new ArrayList<>();
        List<Runnable> laterTasks = new ArrayList<>();
        org.bukkit.scheduler.BukkitTask dummyTask =
                BukkitServerTestSupport.proxy(org.bukkit.scheduler.BukkitTask.class, (m, a) -> null);
        org.bukkit.scheduler.BukkitScheduler scheduler =
                BukkitServerTestSupport.proxy(
                        org.bukkit.scheduler.BukkitScheduler.class,
                        (m, a) -> {
                            if ("runTaskTimer".equals(m.getName()) && a != null && a.length >= 2 && a[1] instanceof Runnable r) {
                                timerTasks.add(r);
                                return dummyTask;
                            }
                            if ("runTaskLater".equals(m.getName()) && a != null && a.length >= 2 && a[1] instanceof Runnable r) {
                                laterTasks.add(r);
                                return dummyTask;
                            }
                            return null;
                        });
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "fugu_raid";
                                    case "getPlayers" -> List.of();
                                    case "getEntities" -> {
                                        List<Entity> out = new ArrayList<>();
                                        for (MockBossState s : spawned) {
                                            if (!s.removed) out.add(s.entity);
                                        }
                                        yield out;
                                    }
                                    case "spawn" -> {
                                        Location loc = (Location) a[0];
                                        Class<? extends LivingEntity> cls = (Class<? extends LivingEntity>) a[1];
                                        Class<? extends LivingEntity> iface =
                                                cls == Blaze.class
                                                        ? Blaze.class
                                                        : (cls == PiglinBrute.class
                                                                ? PiglinBrute.class
                                                                : (cls == Stray.class
                                                                        ? Stray.class
                                                                        : WitherSkeleton.class));
                                        MockBossState state = new MockBossState(iface, loc);
                                        for (Object arg : a) {
                                            if (arg instanceof java.util.function.Consumer c) {
                                                c.accept(state.entity);
                                            }
                                        }
                                        spawned.add(state);
                                        yield state.entity;
                                    }
                                    default -> null;
                                });
        Server testServer =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getScheduler".equals(m.getName())) return scheduler;
                            if ("getWorld".equals(m.getName()) && a.length > 0 && "fugu_raid".equals(a[0])) {
                                return world;
                            }
                            if ("getEntity".equals(m.getName()) && a.length > 0 && a[0] instanceof UUID id) {
                                for (MockBossState s : spawned) {
                                    if (s.uuid.equals(id) && !s.removed) return s.entity;
                                }
                                return null;
                            }
                            try {
                                return m.invoke(delegate, a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        Server prev = BukkitServerTestSupport.install(testServer);
        JavaPlugin plugin =
                TestPluginSupport.enabledPlugin(
                        new TestFileConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidBossService service = new RaidBossService(plugin, new RaidConfig(plugin));
        RecordingBridge bridge = new RecordingBridge();
        service.bindModelBridge(bridge);
        RaidBuildPlan plan =
                RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 25, 256, 63, 9, 42L, null, 12, 2);
        Chunk chunk = BukkitServerTestSupport.proxy(Chunk.class, (m, a) -> "getWorld".equals(m.getName()) ? world : null);
        DamageSource dummySource = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
        try {
            // --- Boss transient unload -> reload restarts AI task and re-attaches model ---
            assertTrue(service.spawnBossForRun(world, plan, "R-reload", RaidTier.TIER_1, 1));
            MockBossState warden = spawned.get(0);
            // Drain spawn-time scheduled work (initial model attach) to set baselines.
            for (Runnable r : List.copyOf(laterTasks)) r.run();
            laterTasks.clear();
            timerTasks.clear();
            assertEquals(List.of(warden.uuid), bridge.attachBossIds, "spawn must attach the model once");

            service.onEntityRemove(new EntityRemoveEvent(warden.entity, EntityRemoveEvent.Cause.UNLOAD));
            warden.removed = true; // simulate chunk unloaded: not resolvable, instance invalid
            assertTrue(service.isBossActive(), "boss must stay active across a transient unload");

            warden.removed = false; // chunk loads again
            service.onEntitiesLoad(new EntitiesLoadEvent(chunk, List.of(warden.entity)));
            assertTrue(service.isBossActive());
            assertFalse(timerTasks.isEmpty(), "AI task must be restarted (idempotently) on boss reload");
            assertFalse(laterTasks.isEmpty(), "model attach must be rescheduled on boss reload");
            for (Runnable r : List.copyOf(laterTasks)) r.run();
            assertEquals(2, bridge.attachBossIds.size(), "model must be re-attached on boss reload");
            assertEquals(warden.uuid, bridge.attachBossIds.get(1));

            // --- Pillar unloaded at boss death becomes an orphan removed on reload ---
            spawned.clear();
            assertTrue(service.spawnBossForRun(world, plan, "R-orphan", RaidTier.TIER_2, 1));
            MockBossState lich = spawned.get(0);
            lich.health = service.bossMaxHp() * 0.60;
            service.tickBossStep(lich.entity, System.nanoTime());
            List<MockBossState> pillars =
                    spawned.stream().filter(s -> RaidBossService.isOwnedPillar(s.entity)).toList();
            assertEquals(2, pillars.size());
            MockBossState p1 = pillars.get(0);
            MockBossState p2 = pillars.get(1);
            service.onEntityRemove(new EntityRemoveEvent(p1.entity, EntityRemoveEvent.Cause.UNLOAD));
            p1.removed = true; // p1's chunk is unloaded at death time
            assertTrue(service.isPillarTemporarilyUnloaded(p1.uuid));

            service.onEntityDeath(new EntityDeathEvent(lich.entity, dummySource, new ArrayList<>()));
            assertTrue(p2.removed, "loaded pillar must be despawned at boss death");
            assertTrue(service.isPillarOrphaned(p1.uuid), "unloaded pillar must be retained as an orphan for load-time cleanup");
            assertEquals(0, service.trackedPillarCount(), "orphan must not keep the 50% reduction tracked");

            p1.removed = false; // p1's chunk loads again after the boss died
            service.onEntitiesLoad(new EntitiesLoadEvent(chunk, List.of(p1.entity)));
            assertTrue(p1.removed, "orphaned pillar must be removed when its chunk loads");
            assertFalse(service.isPillarOrphaned(p1.uuid));
        } finally {
            service.shutdown(world);
            BukkitServerTestSupport.restore(prev);
        }
    }
}
