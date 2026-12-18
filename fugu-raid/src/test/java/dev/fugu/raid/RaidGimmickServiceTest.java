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
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.CaveSpider;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.PiglinBrute;
import org.bukkit.entity.Player;
import org.bukkit.entity.Skeleton;
import org.bukkit.entity.Stray;
import org.bukkit.entity.Vindicator;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Unit tests for Wave 3A {@link RaidGimmickService} (vault, breaker, altar, ambush, raid keys). */
final class RaidGimmickServiceTest {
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

    private static final class MockMob {
        final UUID uuid = UUID.randomUUID();
        final Set<String> tags = new HashSet<>();
        final PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
        final Map<Attribute, Double> attrs = new HashMap<>();
        final Location loc;
        double hp = 20.0;
        boolean valid = true;
        boolean dead = false;
        final LivingEntity entity;

        MockMob(Class<? extends LivingEntity> iface, Location loc) {
            this.loc = loc;
            attrs.put(Attribute.MAX_HEALTH, 20.0);
            attrs.put(Attribute.ATTACK_DAMAGE, 5.0);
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
                                                case "getWorld" -> loc.getWorld();
                                                case "getLocation" -> loc;
                                                case "getAttribute" -> attr((Attribute) args[0]);
                                                case "getHealth" -> hp;
                                                case "setHealth" -> {
                                                    hp = ((Number) args[0]).doubleValue();
                                                    yield null;
                                                }
                                                case "isValid" -> valid && !dead;
                                                case "isDead" -> dead;
                                                case "getEquipment" -> eq;
                                                case "toString" -> "MockMob";
                                                case "hashCode" -> System.identityHashCode(proxy);
                                                case "equals" -> proxy == args[0];
                                                default -> zero(method.getReturnType());
                                            }));
        }

        private AttributeInstance attr(Attribute a) {
            if (a == null) return null;
            return BukkitServerTestSupport.proxy(
                    AttributeInstance.class,
                    (m, args) ->
                            switch (m.getName()) {
                                case "getAttribute" -> a;
                                case "getBaseValue", "getValue" -> attrs.getOrDefault(a, 0.0);
                                case "setBaseValue" -> {
                                    attrs.put(a, ((Number) args[0]).doubleValue());
                                    yield null;
                                }
                                default -> null;
                            });
        }
    }

    private static Object zero(Class<?> t) {
        if (!t.isPrimitive() || t == void.class) return null;
        if (t == boolean.class) return false;
        if (t == int.class) return 0;
        if (t == long.class) return 0L;
        if (t == double.class) return 0.0;
        return null;
    }

    @Test
    @SuppressWarnings("unchecked")
    void deterministicGimmickPlacementKeyUnlockBreakerAltarCurseAndAmbushClearWorkEndToEnd() {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        List<MockMob> spawnedMobs = new ArrayList<>();
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "fugu_raid";
                                    case "getPlayers" -> List.of();
                                    case "getLivingEntities" -> {
                                        List<LivingEntity> out = new ArrayList<>();
                                        for (MockMob mob : spawnedMobs) out.add(mob.entity);
                                        yield out;
                                    }
                                    case "spawn" -> {
                                        Location loc = (Location) a[0];
                                        Class<? extends LivingEntity> raw =
                                                (Class<? extends LivingEntity>) a[1];
                                        Class<? extends LivingEntity> iface =
                                                raw == Skeleton.class
                                                        ? Skeleton.class
                                                        : (raw == CaveSpider.class
                                                                ? CaveSpider.class
                                                                : (raw == Stray.class
                                                                        ? Stray.class
                                                                        : (raw == Vindicator.class
                                                                                ? Vindicator.class
                                                                                : (raw == WitherSkeleton.class
                                                                                        ? WitherSkeleton.class
                                                                                        : (raw == PiglinBrute.class
                                                                                                ? PiglinBrute.class
                                                                                                : Zombie.class)))));
                                        MockMob mob = new MockMob(iface, loc);
                                        for (Object arg : a) {
                                            if (arg instanceof java.util.function.Consumer c) {
                                                c.accept(mob.entity);
                                            }
                                        }
                                        spawnedMobs.add(mob);
                                        yield mob.entity;
                                    }
                                    default -> null;
                                });

        Server testServer =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getWorld".equals(m.getName()) && a.length > 0 && "fugu_raid".equals(a[0])) {
                                return world;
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
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidMobService mobService = new RaidMobService(plugin, config);
        RaidGimmickService gimmicks = new RaidGimmickService(plugin, config, worldService, mobService);
        RaidBuildPlan plan =
                RaidModuleSynthesizer.synthesize(
                        3, 4, 3, 8, 25, 256, 63, 9, 12345L, null, 12, 2);

        try {
            gimmicks.startRun(world, plan, "R-gimmick", RaidTier.TIER_2, 2, 12345L);
            assertNotNull(gimmicks.lockedVaultCell());
            assertNotNull(gimmicks.breakerCell());
            assertNotNull(gimmicks.altarCell());
            assertNotNull(gimmicks.ambushCell());

            // Minimap cell types reflect locked vault (9) and altar (10).
            assertEquals(
                    RaidHudWireCodec.CELL_VAULT_LOCKED,
                    gimmicks.minimapCellType(gimmicks.lockedVaultCell(), RaidModuleType.LOOT));
            assertEquals(
                    RaidHudWireCodec.CELL_ALTAR,
                    gimmicks.minimapCellType(gimmicks.altarCell(), RaidModuleType.JUNCTION));

            // Player with 0 keys vs 1 key in offhand.
            ItemStack[] storage = new ItemStack[36];
            ItemStack[] offHandHolder = new ItemStack[1];
            PlayerInventory inv =
                    BukkitServerTestSupport.proxy(
                            PlayerInventory.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getStorageContents" -> storage;
                                        case "setItem" -> {
                                            storage[(Integer) a[0]] = (ItemStack) a[1];
                                            yield null;
                                        }
                                        case "getItemInOffHand" -> offHandHolder[0];
                                        case "setItemInOffHand" -> {
                                            offHandHolder[0] = (ItemStack) a[0];
                                            yield null;
                                        }
                                        default -> null;
                                    });
            UUID playerId = UUID.randomUUID();
            Player player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> playerId;
                                        case "getName" -> "seeker";
                                        case "getWorld" -> world;
                                        case "getInventory" -> inv;
                                        default -> null;
                                    });

            RaidChestSpec vaultSpec =
                    plan.chests().stream()
                            .filter(c -> gimmicks.lockedVaultCell().equals(c.cell()))
                            .findFirst()
                            .orElseThrow();
            Block vaultChestBlock = blockAt(world, Material.CHEST, vaultSpec.x(), vaultSpec.y(), vaultSpec.z());
            assertTrue(gimmicks.isLockedVaultChest(vaultChestBlock));
            assertFalse(gimmicks.tryUnlockVaultWithPlayerKey(player, vaultChestBlock), "must fail without key");
            assertFalse(gimmicks.isVaultUnlocked());

            // Give key in offhand -> counts 1, consumes 1 to unlock vault -> minimap flips to CELL_LOOT (4).
            ItemStack raidKey = RaidGimmickService.createRaidKey("R-gimmick", 2);
            assertTrue(RaidGimmickService.isRaidKey(raidKey));
            assertTrue(RaidLootTag.isCurrentRunLoot(raidKey, "R-gimmick"));
            offHandHolder[0] = raidKey;
            assertEquals(1, RaidGimmickService.countKeys(player, "R-gimmick"));
            // B-230 G7-M40-08: entering the secondary zone (canAccess check) must not
            // consume the key, so the top-floor locked vault remains unlockable.
            assertFalse(gimmicks.canAccessSecondaryExtract(gimmicks.breakerCell().floor(), player));
            assertEquals(
                    1,
                    RaidGimmickService.countKeys(player, "R-gimmick"),
                    "zone pass must not consume the raid key");
            assertTrue(gimmicks.tryUnlockVaultWithPlayerKey(player, vaultChestBlock));
            assertTrue(gimmicks.isVaultUnlocked());
            assertEquals(0, RaidGimmickService.countKeys(player, "R-gimmick"));
            assertEquals(
                    RaidHudWireCodec.CELL_LOOT,
                    gimmicks.minimapCellType(gimmicks.lockedVaultCell(), RaidModuleType.LOOT));

            // Breaker unlocks secondary extract on that floor.
            int breakerFloor = gimmicks.breakerCell().floor();
            assertFalse(gimmicks.isSecondaryUnlocked(breakerFloor));
            assertFalse(gimmicks.canAccessSecondaryExtract(breakerFloor, player));
            Block breakerBlock =
                    blockAt(
                            world,
                            Material.LEVER,
                            gimmicks.breakerPos().x(),
                            gimmicks.breakerPos().y(),
                            gimmicks.breakerPos().z());
            assertTrue(gimmicks.handleInteractBlock(player, breakerBlock));
            assertTrue(gimmicks.isBreakerActivated(breakerFloor));
            assertTrue(gimmicks.canAccessSecondaryExtract(breakerFloor, player));
            // B-230: prop blocks sit on the floor (floorY+1), not floating at floorY+2.
            assertEquals(config.bottomFloorY() + 1, gimmicks.breakerPos().y());

            // B-230 G7-M40-08: right-click confirmation API consumes exactly one key on a
            // still-locked floor (the non-breaker floor), zone standing alone consumes none.
            int otherFloor = breakerFloor == 0 ? 1 : 0;
            ItemStack raidKey2 = RaidGimmickService.createRaidKey("R-gimmick", 2);
            offHandHolder[0] = raidKey2;
            assertFalse(gimmicks.isSecondaryUnlocked(otherFloor));
            assertFalse(gimmicks.canAccessSecondaryExtract(otherFloor, player));
            assertEquals(1, RaidGimmickService.countKeys(player, "R-gimmick"));
            assertTrue(gimmicks.unlockSecondaryExtractWithPlayerKey(otherFloor, player));
            assertTrue(gimmicks.isSecondaryUnlocked(otherFloor));
            assertEquals(0, RaidGimmickService.countKeys(player, "R-gimmick"));
            assertTrue(
                    gimmicks.unlockSecondaryExtractWithPlayerKey(otherFloor, player),
                    "already-unlocked floor consumes nothing");

            // Altar triggers once: threat +30, loot +0.35, and 2nd click does not double-grant.
            Block altarBlock =
                    blockAt(
                            world,
                            Material.CRYING_OBSIDIAN,
                            gimmicks.altarPos().x(),
                            gimmicks.altarPos().y(),
                            gimmicks.altarPos().z());
            assertTrue(gimmicks.handleInteractBlock(player, altarBlock));
            assertTrue(gimmicks.isGreedCurseActive());
            assertEquals(30, gimmicks.threatBonus());
            assertEquals(0.35, gimmicks.lootBonusMultiplier(), 1e-9);
            gimmicks.handleInteractBlock(player, altarBlock);
            assertEquals(0.35, gimmicks.lootBonusMultiplier(), 1e-9, "altar triggers only once per run");

            // Ambush triggers on entering ambushCell -> spawns 3 mobs -> clearing grants +0.15.
            gimmicks.onPlayerAtCell(world, gimmicks.ambushCell(), player);
            assertTrue(gimmicks.isAmbushTriggered());
            assertEquals(RaidGimmickService.AMBUSH_MOB_COUNT, gimmicks.activeAmbushMobCount());
            assertEquals(3, spawnedMobs.size());
            DamageSource dummySource = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
            for (MockMob mob : spawnedMobs) {
                gimmicks.onEntityDeath(new EntityDeathEvent(mob.entity, dummySource, new ArrayList<>()));
            }
            assertEquals(0, gimmicks.activeAmbushMobCount());
            assertTrue(gimmicks.isAmbushCleared());
            assertEquals(0.50, gimmicks.lootBonusMultiplier(), 1e-9, "0.35 altar + 0.15 ambush");
        } finally {
            gimmicks.resetAndClearWorldBlocks();
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    private static Block blockAt(World world, Material type, int x, int y, int z) {
        return BukkitServerTestSupport.proxy(
                Block.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getWorld" -> world;
                            case "getType" -> type;
                            case "getX" -> x;
                            case "getY" -> y;
                            case "getZ" -> z;
                            case "getLocation" -> new Location(world, x, y, z);
                            default -> null;
                        });
    }
}
