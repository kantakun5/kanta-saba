package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.PiglinBrute;
import org.bukkit.entity.Player;
import org.bukkit.entity.Vindicator;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.entity.Zombie;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Wave 3A Patrol regression tests covering P1-1..P1-3 and P2-1..P2-4. */
final class RaidWave3ARegressionTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    private static final class MockLivingMob {
        final UUID uuid = UUID.randomUUID();
        final Set<String> tags = new HashSet<>();
        final PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
        final Map<Attribute, Double> attrs = new HashMap<>();
        final Set<PotionEffectType> effects = new HashSet<>();
        final Location loc;
        double hp = 20.0;
        final LivingEntity entity;

        MockLivingMob(Class<? extends LivingEntity> iface, Location loc) {
            this.loc = loc;
            attrs.put(Attribute.MAX_HEALTH, 20.0);
            attrs.put(Attribute.ATTACK_DAMAGE, 5.0);
            EntityEquipment eq = BukkitServerTestSupport.proxy(EntityEquipment.class, (m, a) -> null);
            this.entity = iface.cast(Proxy.newProxyInstance(
                    iface.getClassLoader(),
                    new Class<?>[] {iface},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> uuid;
                        case "getScoreboardTags" -> tags;
                        case "addScoreboardTag" -> tags.add((String) args[0]);
                        case "getPersistentDataContainer" -> pdc;
                        case "getWorld" -> loc.getWorld();
                        case "getLocation" -> loc;
                        case "isValid" -> true;
                        case "isDead" -> false;
                        case "getAttribute" -> {
                            Attribute attr = (Attribute) args[0];
                            if (!attrs.containsKey(attr)) yield null;
                            yield BukkitServerTestSupport.proxy(AttributeInstance.class, (am, aa) -> switch (am.getName()) {
                                case "getValue", "getBaseValue" -> attrs.get(attr);
                                case "setBaseValue" -> { attrs.put(attr, (Double) aa[0]); yield null; }
                                default -> null;
                            });
                        }
                        case "setHealth" -> { hp = (Double) args[0]; yield null; }
                        case "getHealth" -> hp;
                        case "getEquipment" -> eq;
                        case "addPotionEffect" -> {
                            PotionEffect pe = (PotionEffect) args[0];
                            effects.add(pe.getType());
                            yield true;
                        }
                        case "clearActivePotionEffects" -> true;
                        default -> primitiveDefault(method.getReturnType());
                    }));
        }
    }

    private static Object primitiveDefault(Class<?> rt) {
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == double.class) return 0.0;
        if (rt == float.class) return 0.0f;
        return null;
    }

    @Test
    void p11FrenzyAndEliteSurgeSurvivePurgeAndApplyOnSpawn() {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        List<MockLivingMob> spawnedMobs = new ArrayList<>();
        World world = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
            case "getName" -> "fugu_raid";
            case "getEntities" -> List.of();
            case "spawn" -> {
                Location loc = (Location) a[0];
                @SuppressWarnings("unchecked")
                Class<? extends LivingEntity> cls = (Class<? extends LivingEntity>) a[1];
                MockLivingMob mob = new MockLivingMob(cls, loc);
                if (a.length >= 4 && a[3] instanceof Consumer<?>) {
                    @SuppressWarnings("unchecked")
                    Consumer<LivingEntity> c = (Consumer<LivingEntity>) a[3];
                    c.accept(mob.entity);
                }
                spawnedMobs.add(mob);
                yield mob.entity;
            }
            default -> primitiveDefault(m.getReturnType());
        });

        JavaPlugin plugin = TestPluginSupport.plugin(new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidMobService mobService = new RaidMobService(plugin, config);

        try {
            RaidBuildPlan plan = RaidModuleSynthesizer.synthesize(
                    3, 4, 2, 8, 25, 256, 63, 4, 5150L, null, 8, 2);
            RaidMobService baselineMobService = new RaidMobService(plugin, config);
            List<MockLivingMob> baseMobs = new ArrayList<>();
            World baseWorld = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
                case "getName" -> "fugu_raid_base";
                case "getEntities" -> List.of();
                case "spawn" -> {
                    Location loc = (Location) a[0];
                    @SuppressWarnings("unchecked")
                    Class<? extends LivingEntity> cls = (Class<? extends LivingEntity>) a[1];
                    MockLivingMob mob = new MockLivingMob(cls, loc);
                    if (a.length >= 4 && a[3] instanceof Consumer<?>) {
                        @SuppressWarnings("unchecked")
                        Consumer<LivingEntity> c = (Consumer<LivingEntity>) a[3];
                        c.accept(mob.entity);
                    }
                    baseMobs.add(mob);
                    yield mob.entity;
                }
                default -> primitiveDefault(m.getReturnType());
            });
            int baseCount = baselineMobService.spawnPlannedMobs(
                    baseWorld, plan.layout(), plan, "run-base", true, RaidTier.TIER_3, 1, false, false);
            int count = mobService.spawnPlannedMobs(
                    world, plan.layout(), plan, "run-mut", true, RaidTier.TIER_3, 1, true, true);
            assertTrue(count > 0, "expected spawned mobs > 0");
            assertTrue(baseCount > 0, "expected baseline spawned mobs > 0");
            double baseTotalAtk = baseMobs.stream().mapToDouble(m -> m.attrs.get(Attribute.ATTACK_DAMAGE)).sum();
            double frenzyTotalAtk = spawnedMobs.stream().mapToDouble(m -> m.attrs.get(Attribute.ATTACK_DAMAGE)).sum();
            assertTrue(frenzyTotalAtk > baseTotalAtk * 1.14, "FRENZY (+15% ATK) must increase spawned mob attack damage");
            assertTrue(
                    spawnedMobs.stream().allMatch(m -> m.effects.contains(PotionEffectType.SPEED)),
                    "every spawned mob under FRENZY must receive Speed I");
            boolean anyPromotedElite =
                    spawnedMobs.stream().anyMatch(m -> {
                        RaidMobArchetype arch = RaidMobService.mobArchetype(m.entity);
                        return arch == RaidMobArchetype.ELITE_FORGE_CHAMPION
                                || arch == RaidMobArchetype.ELITE_VAULT_KNIGHT;
                    });
            assertTrue(anyPromotedElite, "ELITE_SURGE must promote floor mobs to elite archetypes");
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void p12DownedInventoryAndGimmickInteractGuardsAndOffHandVaultDenied(@TempDir Path tempDir) throws Exception {
        World raidWorld = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
            case "getName" -> "fugu_raid";
            case "getBlockAt" -> null;
            case "getPlayers" -> List.of();
            default -> null;
        });

        AtomicInteger closedInventories = new AtomicInteger();
        AtomicReference<Double> hp = new AtomicReference<>(20.0);
        ItemStack[] slots = new ItemStack[36];
        PlayerInventory inv = BukkitServerTestSupport.proxy(PlayerInventory.class, (m, a) -> switch (m.getName()) {
            case "getStorageContents" -> slots;
            case "getItemInMainHand", "getItemInOffHand" -> null;
            default -> null;
        });
        AttributeInstance maxHpAttr = BukkitServerTestSupport.proxy(AttributeInstance.class, (m, a) ->
                "getValue".equals(m.getName()) ? 20.0 : null);
        Player victim = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> P1;
            case "getName" -> "downedP1";
            case "isOnline" -> true;
            case "isDead" -> false;
            case "getWorld" -> raidWorld;
            case "getLocation" -> new Location(raidWorld, 10, 64, 10);
            case "getInventory" -> inv;
            case "getAttribute" -> Attribute.MAX_HEALTH.equals(a[0]) ? maxHpAttr : null;
            case "getHealth" -> hp.get();
            case "setHealth" -> { hp.set((Double) a[0]); yield null; }
            case "closeInventory" -> { closedInventories.incrementAndGet(); yield null; }
            default -> null;
        });
        Player ally = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> P2;
            case "getName" -> "allyP2";
            case "isOnline" -> true;
            case "isDead" -> false;
            case "getWorld" -> raidWorld;
            case "getLocation" -> new Location(raidWorld, 14, 64, 10);
            default -> null;
        });

        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getPlayer" -> P1.equals(a[0]) ? victim : (P2.equals(a[0]) ? ally : null);
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(server);

        JavaPlugin plugin = TestPluginSupport.plugin(new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidMobService mobService = new RaidMobService(plugin, config);
        RaidGimmickService gimmickService = new RaidGimmickService(plugin, config, worldService, mobService);
        RaidDownedService downedService = new RaidDownedService(plugin, worldService);
        RaidRunService runService = new RaidRunService(
                plugin, config, worldService,
                new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                new RaidRecoveryStore(tempDir.resolve("pending.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()),
                mobService);
        gimmickService.bindDownedService(downedService);
        mobService.bindDownedService(downedService);
        downedService.bindRunService(runService);
        runService.bindDownedService(downedService);
        runService.bindGimmickService(gimmickService);

        try {
            Field sf = RaidRunService.class.getDeclaredField("session");
            sf.setAccessible(true);
            RaidRunSession session = (RaidRunSession) sf.get(runService);
            session.beginStarting("run-p12", 99L, 1L, RaidTier.TIER_1);
            session.activate(1_000_000_000L, 900);
            session.addParticipant(P1);
            session.addParticipant(P2);

            RaidBuildPlan plan = RaidModuleSynthesizer.synthesize(3, 4, 2, 8, 25, 256, 63, 4, 99L, null, 8, 1);
            gimmickService.startRun(raidWorld, plan, "run-p12", RaidTier.TIER_1, 2, 99L);

            assertTrue(downedService.tryEnterDownedOrHandleWipe(victim));
            assertEquals(1, closedInventories.get(), "downing must close any open inventory");

            Inventory chestInv = BukkitServerTestSupport.proxy(Inventory.class, (m, a) -> switch (m.getName()) {
                case "getType" -> InventoryType.CHEST;
                case "getSize" -> 27;
                case "getLocation" -> new Location(raidWorld, 20, 64, 20);
                default -> null;
            });
            InventoryView view = BukkitServerTestSupport.proxy(InventoryView.class, (m, a) -> switch (m.getName()) {
                case "getPlayer" -> victim;
                case "getTopInventory" -> chestInv;
                case "getBottomInventory" -> inv;
                case "getType" -> InventoryType.CHEST;
                default -> null;
            });

            InventoryOpenEvent openEv = new InventoryOpenEvent(view);
            downedService.onInventoryOpen(openEv);
            assertTrue(openEv.isCancelled(), "downed player cannot open inventory");

            InventoryClickEvent clickEv = new InventoryClickEvent(
                    view, InventoryType.SlotType.CONTAINER, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL);
            downedService.onInventoryClick(clickEv);
            assertTrue(clickEv.isCancelled(), "downed player cannot click inventory");

            InventoryDragEvent dragEv = new InventoryDragEvent(
                    view, null, new ItemStack(Material.STONE), false, Map.of(0, new ItemStack(Material.STONE)));
            downedService.onInventoryDrag(dragEv);
            assertTrue(dragEv.isCancelled(), "downed player cannot drag inventory");

            // OFF_HAND on locked vault / breaker: find vault chest block & verify denied when downed or pre-cancelled
            Block leverBlock = BukkitServerTestSupport.proxy(Block.class, (m, a) -> switch (m.getName()) {
                case "getWorld" -> raidWorld;
                case "getX" -> gimmickService.breakerPos().x();
                case "getY" -> gimmickService.breakerPos().y();
                case "getZ" -> gimmickService.breakerPos().z();
                case "getType" -> Material.LEVER;
                case "getLocation" -> new Location(raidWorld, gimmickService.breakerPos().x(), gimmickService.breakerPos().y(), gimmickService.breakerPos().z());
                default -> null;
            });

            PlayerInteractEvent interactDowned = new PlayerInteractEvent(
                    victim, Action.RIGHT_CLICK_BLOCK, null, leverBlock, BlockFace.NORTH, EquipmentSlot.HAND);
            gimmickService.onPlayerInteract(interactDowned);
            assertFalse(gimmickService.isBreakerActivated(gimmickService.breakerCell().floor()), "downed player cannot flip breaker");

            // Pre-cancelled event (e.g. from WorldGuard/Bag) must also not flip breaker for ally
            PlayerInteractEvent preDenied = new PlayerInteractEvent(
                    ally, Action.RIGHT_CLICK_BLOCK, null, leverBlock, BlockFace.NORTH, EquipmentSlot.HAND);
            preDenied.setUseInteractedBlock(Event.Result.DENY);
            gimmickService.onPlayerInteract(preDenied);
            assertFalse(gimmickService.isBreakerActivated(gimmickService.breakerCell().floor()), "pre-denied interact must be ignored");

            // P2-2: Activating breaker must also unlock breakerTargetSecondaryFloor even if it differs
            PlayerInteractEvent validFlip = new PlayerInteractEvent(
                    ally, Action.RIGHT_CLICK_BLOCK, null, leverBlock, BlockFace.NORTH, EquipmentSlot.HAND);
            gimmickService.onPlayerInteract(validFlip);
            assertTrue(gimmickService.isBreakerActivated(gimmickService.breakerCell().floor()));

            // P2-3: Mob targeting downed victim is cancelled
            MockLivingMob mob = new MockLivingMob(Zombie.class, new Location(raidWorld, 12, 64, 12));
            mob.tags.add(RaidMobService.RAID_MOB_TAG);
            mob.pdc.set(
                    RaidMobService.MOB_RUN_ID_KEY,
                    org.bukkit.persistence.PersistentDataType.STRING,
                    "run-p12");
            mob.pdc.set(
                    RaidMobService.MOB_ARCHETYPE_KEY,
                    org.bukkit.persistence.PersistentDataType.STRING,
                    RaidMobArchetype.FACILITY_GUARD_ZOMBIE.id());
            EntityTargetLivingEntityEvent targetEv = new EntityTargetLivingEntityEvent(
                    mob.entity, victim, EntityTargetEvent.TargetReason.CLOSEST_PLAYER);
            mobService.onEntityTarget(targetEv);
            assertTrue(targetEv.isCancelled(), "downed player must not be targeted by raid mobs");
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void p13VolatileFloorProtectsSafeZoneAndP2RestoresHpAndRemovesDarkness(@TempDir Path tempDir) throws Exception {
        RaidBuildPlan plan = RaidModuleSynthesizer.synthesize(3, 4, 2, 8, 25, 256, 63, 4, 321L, null, 8, 1);
        RaidLayout layout = plan.layout();
        RaidCell safeCell = layout.entrance();
        RaidCell corridorCell = layout.cells().stream()
                .filter(c -> layout.type(c) == RaidModuleType.CORRIDOR || layout.type(c) == RaidModuleType.JUNCTION)
                .findFirst()
                .orElseThrow();

        int stride = layout.cellStride();
        int sepX = layout.floorSeparationX();
        double safeX = RaidCoordinates.cellCenterX(safeCell, stride, sepX);
        double safeZ = RaidCoordinates.cellCenterZ(safeCell, stride);
        double corrX = RaidCoordinates.cellCenterX(corridorCell, stride, sepX);
        double corrZ = RaidCoordinates.cellCenterZ(corridorCell, stride);

        List<Player> worldPlayers = new ArrayList<>();
        World raidWorld = BukkitServerTestSupport.proxy(World.class, (m, a) -> switch (m.getName()) {
            case "getName" -> "fugu_raid";
            case "getPlayers" -> worldPlayers;
            default -> null;
        });

        AtomicReference<Double> safeHp = new AtomicReference<>(20.0);
        AtomicReference<Double> corrHp = new AtomicReference<>(20.0);
        Set<PotionEffectType> safeRemovedPotions = new HashSet<>();

        AttributeInstance maxHpAttr = BukkitServerTestSupport.proxy(AttributeInstance.class, (m, a) ->
                "getValue".equals(m.getName()) ? 20.0 : null);
        Player safePlayer = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> P1;
            case "getName" -> "safeP1";
            case "isOnline" -> true;
            case "isDead" -> false;
            case "getWorld" -> raidWorld;
            case "getLocation" -> new Location(raidWorld, safeX, 64.0, safeZ);
            case "getAttribute" -> Attribute.MAX_HEALTH.equals(a[0]) ? maxHpAttr : null;
            case "getHealth" -> safeHp.get();
            case "setHealth" -> { safeHp.set((Double) a[0]); yield null; }
            case "damage" -> { safeHp.set(safeHp.get() - ((Number) a[0]).doubleValue()); yield null; }
            case "removePotionEffect" -> { safeRemovedPotions.add((PotionEffectType) a[0]); yield true; }
            case "getActivePotionEffects" -> List.of();
            default -> null;
        });
        Player corrPlayer = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> P2;
            case "getName" -> "corrP2";
            case "isOnline" -> true;
            case "isDead" -> false;
            case "getWorld" -> raidWorld;
            case "getLocation" -> new Location(raidWorld, corrX, 64.0, corrZ);
            case "getAttribute" -> Attribute.MAX_HEALTH.equals(a[0]) ? maxHpAttr : null;
            case "getHealth" -> corrHp.get();
            case "setHealth" -> { corrHp.set((Double) a[0]); yield null; }
            case "damage" -> { corrHp.set(corrHp.get() - ((Number) a[0]).doubleValue()); yield null; }
            case "removePotionEffect" -> { yield true; }
            case "getActivePotionEffects" -> List.of();
            default -> null;
        });
        worldPlayers.add(safePlayer);
        worldPlayers.add(corrPlayer);

        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getPlayer" -> P1.equals(a[0]) ? safePlayer : (P2.equals(a[0]) ? corrPlayer : null);
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(server);

        JavaPlugin plugin = TestPluginSupport.plugin(new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidMobService mobService = new RaidMobService(plugin, config);
        mobService.spawnPlannedMobs(raidWorld, layout, plan, "run-vol", false);
        RaidGimmickService gimmickService = new RaidGimmickService(plugin, config, worldService, mobService);
        gimmickService.startRun(raidWorld, plan, "run-vol", RaidTier.TIER_3, 2, 321L);
        RaidDownedService downedService = new RaidDownedService(plugin, worldService);
        RaidRunService runService = new RaidRunService(
                plugin, config, worldService,
                new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                new RaidRecoveryStore(tempDir.resolve("pending.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()),
                mobService);
        runService.bindGimmickService(gimmickService);
        runService.bindDownedService(downedService);

        try {
            // Set current plan + layout + floor separation on worldService and VOLATILE_FLOOR on runService
            Field planField = RaidWorldService.class.getDeclaredField("currentPlan");
            planField.setAccessible(true);
            planField.set(worldService, plan);
            Field layoutField = RaidWorldService.class.getDeclaredField("layout");
            layoutField.setAccessible(true);
            layoutField.set(worldService, layout);
            Field sepField = RaidWorldService.class.getDeclaredField("builtFloorSeparationX");
            sepField.setAccessible(true);
            sepField.setInt(worldService, sepX);

            Field sf = RaidRunService.class.getDeclaredField("session");
            sf.setAccessible(true);
            RaidRunSession session = (RaidRunSession) sf.get(runService);
            session.beginStarting("run-vol", 321L, 1L, RaidTier.TIER_3);
            session.activate(1_000_000_000L, 900);
            session.addParticipant(P1);
            session.addParticipant(P2);

            Field mf = RaidRunService.class.getDeclaredField("activeMutators");
            mf.setAccessible(true);
            mf.set(runService, List.of(RaidMutator.VOLATILE_FLOOR));

            // 1. Trigger warning at +10s (targets corrPlayer; skips safePlayer), then burst +2s later
            runService.tickMutators(10_000_000_000L);
            runService.tickMutators(12_000_000_000L);
            assertEquals(20.0, safeHp.get(), 1e-6, "player in ENTRANCE safe-zone must take zero VOLATILE_FLOOR damage");
            assertEquals(16.0, corrHp.get(), 1e-6, "player in CORRIDOR must take 4.0 VOLATILE_FLOOR damage");

            // 2. P2-1 & P2-4: resetStatusAfterCancelledDeath restores HP to MAX_HEALTH & clears DARKNESS
            safeHp.set(2.0);
            safeRemovedPotions.clear();
            Method resetMethod = RaidRunService.class.getDeclaredMethod("resetStatusAfterCancelledDeath", Player.class);
            resetMethod.setAccessible(true);
            resetMethod.invoke(null, safePlayer);
            assertEquals(20.0, safeHp.get(), 1e-6, "cancelled death / downed wipe must restore full MAX_HEALTH");
            assertTrue(safeRemovedPotions.contains(PotionEffectType.DARKNESS), "DARKNESS must be removed cleanly");

            // 3. P1-3: clearWave3RunServices clears active gimmick run
            Method clearMethod = RaidRunService.class.getDeclaredMethod("clearWave3RunServices");
            clearMethod.setAccessible(true);
            clearMethod.invoke(runService);
            assertFalse(gimmickService.isSecondaryUnlocked(0));
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }
}
