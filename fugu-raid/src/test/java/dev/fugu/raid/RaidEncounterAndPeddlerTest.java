package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.raid.RaidGimmickService.BlockPos;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Chest;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.PiglinBrute;
import org.bukkit.entity.Player;
import org.bukkit.entity.WanderingTrader;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for B-173 {@link RaidEncounterService} and {@link RaidPeddlerGui}. */
final class RaidEncounterAndPeddlerTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000501");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    @Test
    void peddlerGuiMatchesOffersAndSelectsCheapestEligibleCurrentRunArtifact() {
        assertEquals(4, RaidPeddlerGui.OFFERS.size());
        ItemStack[] guiSlots = new ItemStack[RaidPeddlerGui.GUI_SIZE];
        Inventory guiInv =
                BukkitServerTestSupport.proxy(
                        Inventory.class,
                        (m, a) -> switch (m.getName()) {
                            case "getSize" -> guiSlots.length;
                            case "setItem" -> {
                                guiSlots[(Integer) a[0]] = (ItemStack) a[1];
                                yield null;
                            }
                            case "getItem" -> guiSlots[(Integer) a[0]];
                            default -> null;
                        });
        RaidPeddlerGui.populateInventory(guiInv, Map.of(
                RaidPeddlerGui.OFFER_TACTICAL_PACK, 2,
                RaidPeddlerGui.OFFER_SONAR_SYRINGE, 2,
                RaidPeddlerGui.OFFER_RAID_KEY, 1,
                RaidPeddlerGui.OFFER_PARTY_BUFF, 1));
        assertEquals(RaidPeddlerGui.OFFER_TACTICAL_PACK, RaidPeddlerGui.readOfferAction(guiSlots[RaidPeddlerGui.SLOT_OFFER_TACTICAL_PACK]));
        assertEquals(RaidPeddlerGui.OFFER_SONAR_SYRINGE, RaidPeddlerGui.readOfferAction(guiSlots[RaidPeddlerGui.SLOT_OFFER_SONAR_SYRINGE]));
        assertEquals(RaidPeddlerGui.OFFER_RAID_KEY, RaidPeddlerGui.readOfferAction(guiSlots[RaidPeddlerGui.SLOT_OFFER_RAID_KEY]));
        assertEquals(RaidPeddlerGui.OFFER_PARTY_BUFF, RaidPeddlerGui.readOfferAction(guiSlots[RaidPeddlerGui.SLOT_OFFER_PARTY_BUFF]));
        assertEquals("close", RaidPeddlerGui.readOfferAction(guiSlots[RaidPeddlerGui.SLOT_CLOSE]));

        SplittableRandom rng = new SplittableRandom(11L);
        ItemStack extracted = RaidArtifactItems.createArtifact(RaidArtifactCatalog.rollArtifact(4, rng), "run-A");
        RaidLootTag.clearToVanilla(extracted);
        ItemStack foreignRun = RaidArtifactItems.createArtifact(RaidArtifactCatalog.rollArtifact(3, rng), "run-OLD");
        ItemStack expensive = RaidArtifactItems.createArtifact(RaidArtifactCatalog.rollArtifact(5, rng), "run-A");
        ItemStack cheap = RaidArtifactItems.createArtifact(RaidArtifactCatalog.rollArtifact(2, rng), "run-A");
        ItemStack[] storage = new ItemStack[36];
        storage[0] = extracted;
        storage[1] = foreignRun;
        storage[2] = expensive;
        storage[3] = cheap;

        int picked =
                RaidPeddlerGui.findCheapestEligibleArtifactSlot(
                        storage, null, "run-A", 1_000L * 100L);
        assertEquals(3, picked, "must pick cheapest qualifying current-run unextracted artifact");

        int noneForHighThreshold =
                RaidPeddlerGui.findCheapestEligibleArtifactSlot(
                        storage, null, "run-A", 100_000L * 100L);
        assertEquals(Integer.MIN_VALUE, noneForHighThreshold);
    }

    @Test
    void mimicRollDistributionMatchesThirtyFivePercentRate() {
        SplittableRandom rng = new SplittableRandom(999L);
        int mimics = 0;
        int trials = 10_000;
        for (int i = 0; i < trials; i++) {
            if (RaidEncounterService.rollIsMimic(rng)) {
                mimics++;
            }
        }
        double rate = mimics / (double) trials;
        assertTrue(rate > 0.32 && rate < 0.38, "mimic rate should be ~35%, got " + rate);
    }

    @Test
    void encounterLifecycleCoversPeddlerBarterGoldenChestsMimicAndAbyssHunter(@TempDir Path tempDir) {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            JavaPlugin plugin =
                    TestPluginSupport.plugin(
                            new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            RaidConfig config = new RaidConfig(plugin);
            RaidMobService mobService = new RaidMobService(plugin, config);
            RaidWorldService ws = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L), mobService);
            RaidRunService rs =
                    new RaidRunService(
                            plugin,
                            config,
                            ws,
                            new RaidMailboxFallback(
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                    (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                            new RaidRecoveryStore(
                                    tempDir.resolve("pending.yml"),
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger()),
                            mobService);
            RaidEncounterService enc = new RaidEncounterService(plugin, config, ws, mobService);
            RaidMvpTracker mvp = new RaidMvpTracker();
            enc.bindRunService(rs);
            enc.bindMvpTracker(mvp);
            rs.bindEncounterService(enc);
            rs.bindMvpTracker(mvp);

            Map<UUID, Entity> entities = new HashMap<>();
            AtomicReference<World> worldRef = new AtomicReference<>();
            AttributeInstance maxHpAttr =
                    BukkitServerTestSupport.proxy(
                            AttributeInstance.class,
                            (m, a) -> switch (m.getName()) {
                                case "getValue", "getBaseValue" -> 1024.0;
                                default -> null;
                            });
            World raidWorld =
                    BukkitServerTestSupport.proxy(
                            World.class,
                            (m, a) -> switch (m.getName()) {
                                case "getName" -> "fugu_raid";
                                case "getPlayers" -> List.of();
                                case "getEntities" -> new ArrayList<>(entities.values());
                                case "spawn" -> {
                                    Location loc = (Location) a[0];
                                    Class<?> cls = (Class<?>) a[1];
                                    @SuppressWarnings("unchecked")
                                    java.util.function.Consumer<Entity> cfg =
                                            (java.util.function.Consumer<Entity>) a[a.length - 1];
                                    UUID eid = UUID.randomUUID();
                                    Set<String> tags = new HashSet<>();
                                    PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
                                    Class<?> iface =
                                            cls == WanderingTrader.class
                                                    ? WanderingTrader.class
                                                    : (cls == PiglinBrute.class ? PiglinBrute.class : WitherSkeleton.class);
                                    Object ent =
                                            BukkitServerTestSupport.proxy(
                                                    iface,
                                                    (em, ea) -> switch (em.getName()) {
                                                        case "getUniqueId" -> eid;
                                                        case "isValid" -> true;
                                                        case "isDead" -> false;
                                                        case "getWorld" -> worldRef.get();
                                                        case "getLocation" -> loc.clone();
                                                        case "getScoreboardTags" -> tags;
                                                        case "addScoreboardTag" -> tags.add((String) ea[0]);
                                                        case "getPersistentDataContainer" -> pdc;
                                                        case "getAttribute" -> ea[0] == Attribute.MAX_HEALTH ? maxHpAttr : null;
                                                        case "remove" -> {
                                                            entities.remove(eid);
                                                            yield null;
                                                        }
                                                        default -> null;
                                                    });
                                    if (cfg != null) cfg.accept((Entity) ent);
                                    entities.put(eid, (Entity) ent);
                                    yield ent;
                                }
                                default -> null;
                            });
            worldRef.set(raidWorld);

            RaidBuildPlan plan =
                    RaidModuleSynthesizer.synthesize(
                            3, 4, 3, 8, 25, 256, 63, 4, 7777L, null, 12, 1);

            // Start with TREASURE_FEVER -> 2 golden chests + 1 Wandering Peddler
            enc.startRun(
                    raidWorld,
                    plan,
                    "R-enc",
                    RaidTier.TIER_3,
                    2,
                    7777L,
                    null,
                    List.of(RaidMutator.TREASURE_FEVER));
            assertNotNull(enc.peddlerCell());
            assertEquals(2, enc.goldenChests().size(), "TREASURE_FEVER must mark 2 golden chests");
            assertEquals(1, entities.values().stream().filter(RaidEncounterService::isOwnedPeddler).count());

            // Without TREASURE_FEVER -> 1 golden chest
            enc.startRun(
                    raidWorld,
                    plan,
                    "R-enc2",
                    RaidTier.TIER_3,
                    2,
                    7777L,
                    null,
                    List.of(RaidMutator.BLOOD_MOON));
            assertEquals(1, enc.goldenChests().size(), "normal run must mark 1 golden chest");

            // Activate run session via reflection so handlePeddlerOffer & Abyss Hunter see active run
            ItemStack[] storage = new ItemStack[36];
            storage[0] = RaidArtifactItems.createArtifact(RaidArtifactCatalog.rollArtifact(3, new SplittableRandom(1L)), "R-enc2");
            PlayerInventory pinv =
                    BukkitServerTestSupport.proxy(
                            PlayerInventory.class,
                            (m, a) -> switch (m.getName()) {
                                case "getStorageContents" -> storage.clone();
                                case "getItem" -> storage[(Integer) a[0]];
                                case "setItem" -> {
                                    storage[(Integer) a[0]] = (ItemStack) a[1];
                                    yield null;
                                }
                                case "addItem" -> {
                                    ItemStack[] items = (ItemStack[]) a[0];
                                    Map<Integer, ItemStack> left = new HashMap<>();
                                    for (int k = 0; k < items.length; k++) {
                                        boolean placed = false;
                                        for (int i = 0; i < storage.length; i++) {
                                            if (storage[i] == null) {
                                                storage[i] = items[k];
                                                placed = true;
                                                break;
                                            }
                                        }
                                        if (!placed) left.put(k, items[k]);
                                    }
                                    yield left;
                                }
                                default -> null;
                            });
            Location nearPeddler = enc.peddlerLocation();
            Player player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) -> switch (m.getName()) {
                                case "getUniqueId" -> P1;
                                case "getName" -> "traderHero";
                                case "isOnline" -> true;
                                case "isDead" -> false;
                                case "getWorld" -> raidWorld;
                                case "getLocation" -> nearPeddler.clone();
                                case "getInventory" -> pinv;
                                default -> null;
                            });
            Server srv =
                    BukkitServerTestSupport.server(
                            (m, a) -> switch (m.getName()) {
                                case "getPlayer" -> P1.equals(a[0]) ? player : null;
                                case "getOnlinePlayers" -> List.of(player);
                                default -> {
                                    try {
                                        yield m.invoke(RaidLootTagVanillaTest.PaperRuntime.defaultServer(), a);
                                    } catch (Exception ex) {
                                        yield null;
                                    }
                                }
                            });
            BukkitServerTestSupport.install(srv);

            // Put session into ACTIVE with P1 participant
            var sf = RaidRunService.class.getDeclaredField("session");
            sf.setAccessible(true);
            RaidRunSession sess = (RaidRunSession) sf.get(rs);
            sess.beginStarting("R-enc2", 7777L, 1L, RaidTier.TIER_3);
            sess.activate(System.nanoTime(), 1_500);
            sess.addParticipant(P1);

            // Buy Raid Key (stock 1 -> 0), artifact consumed atomically
            assertTrue(enc.handlePeddlerOffer(player, RaidPeddlerGui.OFFER_RAID_KEY, "R-enc2"));
            assertEquals(0, enc.peddlerStockSnapshot().get(RaidPeddlerGui.OFFER_RAID_KEY));
            assertTrue(RaidGimmickService.isCurrentRunKey(storage[0], "R-enc2"), "Raid Key must be granted into freed slot");
            // Second buy must fail (out of stock)
            storage[1] = RaidArtifactItems.createArtifact(RaidArtifactCatalog.rollArtifact(3, new SplittableRandom(2L)), "R-enc2");
            assertFalse(enc.handlePeddlerOffer(player, RaidPeddlerGui.OFFER_RAID_KEY, "R-enc2"));
            assertNotNull(storage[1], "rejected barter must not consume artifact");

            // Abyss Hunter: blocked at threat 59, spawns once at threat 60, grants +0.20 loot bonus on death
            assertFalse(enc.maybeSpawnAbyssHunter(raidWorld, plan.layout(), List.of(P1), 59, System.nanoTime()));
            assertTrue(enc.maybeSpawnAbyssHunter(raidWorld, plan.layout(), List.of(P1), 60, System.nanoTime()));
            assertFalse(enc.maybeSpawnAbyssHunter(raidWorld, plan.layout(), List.of(P1), 80, System.nanoTime()), "max 1 per run");

            LivingEntity hunter =
                    (LivingEntity)
                            entities.values().stream()
                                    .filter(e -> RaidEncounterService.KIND_ABYSS_HUNTER.equals(RaidEncounterService.encounterKind(e)))
                                    .findFirst()
                                    .orElseThrow();
            List<ItemStack> drops = new ArrayList<>();
            DamageSource dummySrc = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
            EntityDeathEvent deathEv =
                    new EntityDeathEvent(hunter, dummySrc, drops, 10);
            enc.onEntityDeath(deathEv);
            assertEquals(0.20, enc.lootBonusMultiplier(), 1e-9, "Abyss Hunter kill must grant +20% loot bonus");
            assertEquals(0, deathEv.getDroppedExp());
            assertTrue(drops.stream().anyMatch(RaidGimmickService::isRaidKey), "Abyss Hunter must drop Raid Key");
            assertTrue(drops.stream().anyMatch(RaidTacticalItems::isTacticalItem), "Abyss Hunter must drop tactical item");
            assertTrue(drops.stream().anyMatch(s -> RaidArtifactItems.readAnyArtifactValueMinor(s) > 0L), "Abyss Hunter must drop artifact");

            // P0-1 regression: RaidSessionGuardListener must permit Peddler interact & GUI open
            RaidSessionGuardListener guard = new RaidSessionGuardListener(config, ws, rs);
            WanderingTrader peddlerEntity =
                    (WanderingTrader)
                            entities.values().stream()
                                    .filter(RaidEncounterService::isOwnedPeddler)
                                    .findFirst()
                                    .orElseThrow();
            org.bukkit.event.player.PlayerInteractEntityEvent peddlerClick =
                    new org.bukkit.event.player.PlayerInteractEntityEvent(player, peddlerEntity);
            guard.onPlayerInteractEntity(peddlerClick);
            assertFalse(peddlerClick.isCancelled(), "RaidSessionGuardListener must not block owned Peddler right-click");

            RaidPeddlerHolder peddlerHolder = new RaidPeddlerHolder(P1, "R-enc2");
            Inventory peddlerInv =
                    BukkitServerTestSupport.proxy(
                            Inventory.class,
                            (m, a) -> switch (m.getName()) {
                                case "getHolder" -> peddlerHolder;
                                case "getSize" -> RaidPeddlerGui.GUI_SIZE;
                                case "getType" -> org.bukkit.event.inventory.InventoryType.CHEST;
                                default -> null;
                            });
            org.bukkit.inventory.InventoryView peddlerView =
                    BukkitServerTestSupport.proxy(
                            org.bukkit.inventory.InventoryView.class,
                            (m, a) -> switch (m.getName()) {
                                case "getTopInventory" -> peddlerInv;
                                case "getBottomInventory" -> pinv;
                                case "getPlayer" -> player;
                                default -> null;
                            });
            org.bukkit.event.inventory.InventoryOpenEvent peddlerOpen =
                    new org.bukkit.event.inventory.InventoryOpenEvent(peddlerView);
            guard.onInventoryOpen(peddlerOpen);
            assertFalse(peddlerOpen.isCancelled(), "RaidSessionGuardListener must allow RaidPeddlerHolder GUI open");

            // Golden Chest Jackpot & Mimic explicit tests (P1-1 / P1-2)
            Map<BlockPos, RaidEncounterService.GoldenChestState> goldenMap =
                    new HashMap<>(enc.goldenChests());
            assertFalse(goldenMap.isEmpty());
            RaidEncounterService.GoldenChestState gcState = goldenMap.values().iterator().next();
            ItemStack[] chestSlots = new ItemStack[27];
            chestSlots[0] = RaidGimmickService.createRaidKey("R-enc2", 3);
            Inventory chestInv =
                    BukkitServerTestSupport.proxy(
                            Inventory.class,
                            (m, a) -> switch (m.getName()) {
                                case "getSize" -> chestSlots.length;
                                case "getContents" -> chestSlots.clone();
                                case "firstEmpty" -> {
                                    int idx = -1;
                                    for (int i = 0; i < chestSlots.length; i++) {
                                        if (chestSlots[i] == null) {
                                            idx = i;
                                            break;
                                        }
                                    }
                                    yield idx;
                                }
                                case "getItem" -> chestSlots[(Integer) a[0]];
                                case "setItem" -> {
                                    chestSlots[(Integer) a[0]] = (ItemStack) a[1];
                                    yield null;
                                }
                                case "clear" -> {
                                    java.util.Arrays.fill(chestSlots, null);
                                    yield null;
                                }
                                default -> null;
                            });
            Location gcLoc = new Location(raidWorld, gcState.pos().x(), gcState.pos().y(), gcState.pos().z());
            Chest gcBlock =
                    BukkitServerTestSupport.proxy(
                            Chest.class,
                            (m, a) -> switch (m.getName()) {
                                case "getWorld" -> raidWorld;
                                case "getLocation" -> gcLoc.clone();
                                case "getBlockInventory" -> chestInv;
                                case "update" -> true;
                                default -> null;
                            });
            boolean triggeredMimic = enc.handleGoldenChestOpen(player, gcBlock, gcState.pos());
            assertEquals(gcState.isMimic(), triggeredMimic);
            assertTrue(gcState.isOpened());
            if (triggeredMimic) {
                assertNull(chestSlots[0], "Mimic must clear chest inventory");
                assertTrue(
                        entities.values().stream()
                                .anyMatch(e -> RaidEncounterService.KIND_MIMIC.equals(RaidEncounterService.encounterKind(e))),
                        "Mimic PiglinBrute must spawn");
            } else {
                assertTrue(
                        java.util.Arrays.stream(chestSlots)
                                .anyMatch(s -> RaidArtifactItems.readAnyArtifactValueMinor(s) > 0L),
                        "Jackpot must insert high-tier artifact");
                assertTrue(
                        java.util.Arrays.stream(chestSlots)
                                .anyMatch(RaidTacticalItems::isTacticalItem),
                        "Jackpot must insert tactical item");
            }
            // Second open must be a no-op
            assertFalse(enc.handleGoldenChestOpen(player, gcBlock, gcState.pos()));

            // Purge cleans up all owned entities & resets bonus
            enc.purgeOwnedEntities(raidWorld);
            assertEquals(0, entities.size());
            assertEquals(0.0, enc.lootBonusMultiplier(), 1e-9);
            ws.shutdown();
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void minibossPersistenceUnloadReloadConfirmedRemovalGateAndRelease(@TempDir Path tempDir) throws Exception {
        final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000502");
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            JavaPlugin plugin =
                    TestPluginSupport.enabledPlugin(
                            new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            RaidConfig config = new RaidConfig(plugin);
            RaidMobService mobService = new RaidMobService(plugin, config);
            RaidWorldService ws = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L), mobService);
            RaidRunService rs =
                    new RaidRunService(
                            plugin,
                            config,
                            ws,
                            new RaidMailboxFallback(
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                    (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                            new RaidRecoveryStore(tempDir.resolve("pending2.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()),
                            mobService);
            RaidEncounterService enc = new RaidEncounterService(plugin, config, ws, mobService);
            enc.bindRunService(rs);
            rs.bindEncounterService(enc);

            Map<UUID, Entity> entities = new HashMap<>();
            Map<UUID, Boolean> persistentFlags = new HashMap<>();
            AtomicReference<World> worldRef = new AtomicReference<>();
            AttributeInstance maxHpAttr =
                    BukkitServerTestSupport.proxy(AttributeInstance.class, (m, a) -> switch (m.getName()) {
                        case "getValue", "getBaseValue" -> 1024.0;
                        default -> null;
                    });
            World raidWorld =
                    BukkitServerTestSupport.proxy(
                            World.class,
                            (m, a) -> switch (m.getName()) {
                                case "getName" -> "fugu_raid";
                                case "getPlayers" -> List.of();
                                case "getEntities" -> new ArrayList<>(entities.values());
                                case "spawn" -> {
                                    Location loc = (Location) a[0];
                                    Class<?> cls = (Class<? extends Entity>) a[1];
                                    @SuppressWarnings("unchecked")
                                    java.util.function.Consumer<Entity> cfg =
                                            (java.util.function.Consumer<Entity>) a[a.length - 1];
                                    UUID eid = UUID.randomUUID();
                                    Set<String> tags = new HashSet<>();
                                    PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
                                    Class<?> iface =
                                            cls == WanderingTrader.class
                                                    ? WanderingTrader.class
                                                    : (cls == PiglinBrute.class ? PiglinBrute.class : WitherSkeleton.class);
                                    Object ent =
                                            BukkitServerTestSupport.proxy(
                                                    iface,
                                                    (em, ea) -> switch (em.getName()) {
                                                        case "getUniqueId" -> eid;
                                                        case "isValid" -> true;
                                                        case "isDead" -> false;
                                                        case "getWorld" -> worldRef.get();
                                                        case "getLocation" -> loc.clone();
                                                        case "getScoreboardTags" -> tags;
                                                        case "addScoreboardTag" -> tags.add((String) ea[0]);
                                                        case "getPersistentDataContainer" -> pdc;
                                                        case "getAttribute" -> ea[0] == Attribute.MAX_HEALTH ? maxHpAttr : null;
                                                        case "setPersistent" -> {
                                                            persistentFlags.put(eid, (Boolean) ea[0]);
                                                            yield null;
                                                        }
                                                        case "isPersistent" -> persistentFlags.getOrDefault(eid, true);
                                                        case "remove" -> {
                                                            entities.remove(eid);
                                                            yield null;
                                                        }
                                                        default -> null;
                                                    });
                                    if (cfg != null) cfg.accept((Entity) ent);
                                    entities.put(eid, (Entity) ent);
                                    yield ent;
                                }
                                default -> null;
                            });
            worldRef.set(raidWorld);

            AtomicReference<Location> playerLocRef = new AtomicReference<>();
            Player player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) -> switch (m.getName()) {
                                case "getUniqueId" -> P1;
                                case "getName" -> "hunterHero";
                                case "isOnline" -> true;
                                case "isDead" -> false;
                                case "getWorld" -> raidWorld;
                                case "getLocation" -> playerLocRef.get() != null ? playerLocRef.get().clone() : null;
                                default -> null;
                            });
            AtomicReference<Location> outsiderLocRef = new AtomicReference<>();
            Player outsider =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) -> switch (m.getName()) {
                                case "getUniqueId" -> P2;
                                case "getName" -> "outsider";
                                case "isOnline" -> true;
                                case "isDead" -> false;
                                case "getWorld" -> raidWorld;
                                case "getLocation" -> outsiderLocRef.get() != null ? outsiderLocRef.get().clone() : null;
                                default -> null;
                            });
            Server srv =
                    BukkitServerTestSupport.server(
                            (m, a) -> switch (m.getName()) {
                                case "getPlayer" -> P1.equals(a[0]) ? player : (P2.equals(a[0]) ? outsider : null);
                                case "getEntity" -> a.length > 0 && a[0] instanceof UUID id ? entities.get(id) : null;
                                case "getOnlinePlayers" -> List.of(player);
                                case "getWorld" -> raidWorld;
                                default -> {
                                    try {
                                        yield m.invoke(RaidLootTagVanillaTest.PaperRuntime.defaultServer(), a);
                                    } catch (Exception ex) {
                                        yield null;
                                    }
                                }
                            });
            BukkitServerTestSupport.install(srv);

            RaidBuildPlan plan =
                    RaidModuleSynthesizer.synthesize(3, 4, 3, 8, 25, 256, 63, 4, 7777L, null, 12, 1);
            RaidRunSession sess = rs.sessionForTest();
            sess.beginStarting("R-enc3", 7777L, 1L, RaidTier.TIER_3);
            sess.activate(System.nanoTime(), 1_500);
            sess.addParticipant(P1);

            enc.startRun(raidWorld, plan, "R-enc3", RaidTier.TIER_3, 2, 7777L, null, List.of());
            playerLocRef.set(enc.peddlerLocation());
            outsiderLocRef.set(enc.peddlerLocation());
            assertTrue(enc.maybeSpawnAbyssHunter(raidWorld, plan.layout(), List.of(P1), 60, System.nanoTime()));
            Entity hunter =
                    entities.values().stream()
                            .filter(e -> RaidEncounterService.KIND_ABYSS_HUNTER.equals(RaidEncounterService.encounterKind(e)))
                            .findFirst()
                            .orElseThrow();
            UUID hunterUuid = hunter.getUniqueId();
            Entity peddler =
                    entities.values().stream().filter(RaidEncounterService::isOwnedPeddler).findFirst().orElseThrow();
            assertEquals(Boolean.TRUE, persistentFlags.get(hunterUuid), "miniboss must persist during the active run");
            assertEquals(Boolean.TRUE, persistentFlags.get(peddler.getUniqueId()), "peddler must persist during the active run");
            assertEquals(1, enc.activeMinibossCount());
            assertTrue(enc.ticketedChunkCount() > 0, "encounter chunks must be ticketed during the run");

            DamageSource dummySrc = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
            java.util.function.Function<Entity, Boolean> cancelledBy =
                    damager -> {
                        EntityDamageByEntityEvent ev =
                                new EntityDamageByEntityEvent(
                                        damager, hunter, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySrc, 10.0);
                        enc.onEntityDamageByEntityLowest(ev);
                        return ev.isCancelled();
                    };
            assertFalse(cancelledBy.apply(player), "active participant outside safe zones must damage the miniboss");
            assertTrue(cancelledBy.apply(outsider), "non-participant must be denied");

            var safeField = RaidEncounterService.class.getDeclaredField("safeZones");
            safeField.setAccessible(true);
            Object originalZones = safeField.get(enc);
            Location pl = playerLocRef.get();
            safeField.set(
                    enc,
                    List.of(
                            new RaidMobService.SafeZoneBox(
                                    pl.getBlockX() - 3, pl.getBlockX() + 3,
                                    pl.getBlockY() - 3, pl.getBlockY() + 3,
                                    pl.getBlockZ() - 3, pl.getBlockZ() + 3)));
            assertTrue(cancelledBy.apply(player), "attack from a safe zone must be denied");
            safeField.set(enc, originalZones);
            assertFalse(cancelledBy.apply(player));

            Entity zombie =
                    BukkitServerTestSupport.proxy(
                            org.bukkit.entity.Zombie.class,
                            (m, a) -> switch (m.getName()) {
                                case "getUniqueId" -> UUID.randomUUID();
                                case "getLocation" -> pl.clone();
                                case "getPersistentDataContainer" -> RaidLootTagVanillaTest.PaperRuntime.newPdc();
                                default -> null;
                            });
            assertTrue(cancelledBy.apply(zombie), "unattributable attack must be denied");

            // Owned pet: judged by the owner Player's position. When the owner cannot be
            // resolved to a located Player, the attack is denied even though the wolf
            // itself stands at a valid (non-safe) location.
            Entity wolf =
                    BukkitServerTestSupport.proxy(
                            org.bukkit.entity.Wolf.class,
                            (m, a) -> switch (m.getName()) {
                                case "getUniqueId" -> UUID.randomUUID();
                                case "isTamed" -> true;
                                case "getOwnerUniqueId" -> P1;
                                case "getLocation" -> pl.clone();
                                default -> null;
                            });
            assertFalse(cancelledBy.apply(wolf), "owned pet of a located participant owner must be allowed");
            playerLocRef.set(null);
            assertTrue(
                    cancelledBy.apply(wolf),
                    "pet attack with unresolvable owner location must be denied (no pet-location fallback)");
            playerLocRef.set(pl);
            assertFalse(cancelledBy.apply(wolf), "pet attack must be allowed again once the owner location resolves");

            // Transient unload: tracked, tick does not drop it; reload re-registers uniquely.
            enc.onEntityRemove(new EntityRemoveEvent(hunter, EntityRemoveEvent.Cause.UNLOAD));
            entities.remove(hunterUuid);
            enc.tickEncounters(raidWorld);
            assertTrue(enc.isMinibossTemporarilyUnloaded(hunterUuid));
            assertEquals(1, enc.activeMinibossCount(), "temporarily unloaded miniboss must stay tracked");
            Chunk chunk = BukkitServerTestSupport.proxy(Chunk.class, (m, a) -> "getWorld".equals(m.getName()) ? raidWorld : null);
            entities.put(hunterUuid, hunter);
            enc.onEntitiesLoad(new EntitiesLoadEvent(chunk, List.of(hunter)));
            enc.onEntitiesLoad(new EntitiesLoadEvent(chunk, List.of(hunter)));
            assertFalse(enc.isMinibossTemporarilyUnloaded(hunterUuid));
            assertEquals(1, enc.activeMinibossCount(), "reload must re-register exactly once");

            // Confirmed non-death disappearance untracks it.
            enc.onEntityRemove(new EntityRemoveEvent(hunter, EntityRemoveEvent.Cause.DESPAWN));
            assertEquals(0, enc.activeMinibossCount());

            // Purge (run end/abort path) releases tracking and tickets.
            enc.startRun(raidWorld, plan, "R-enc4", RaidTier.TIER_3, 2, 8888L, null, List.of());
            playerLocRef.set(enc.peddlerLocation());
            assertTrue(enc.maybeSpawnAbyssHunter(raidWorld, plan.layout(), List.of(P1), 60, System.nanoTime()));
            assertEquals(1, enc.activeMinibossCount());
            assertTrue(enc.ticketedChunkCount() > 0);
            enc.purgeOwnedEntities(raidWorld);
            assertEquals(0, enc.activeMinibossCount());
            assertEquals(0, enc.ticketedChunkCount());
            assertEquals(0, entities.values().stream().filter(RaidEncounterService::isOwnedEncounterEntity).count());

            // Shutdown (plugin disable path) releases tracking and tickets.
            enc.startRun(raidWorld, plan, "R-enc5", RaidTier.TIER_3, 2, 9999L, null, List.of());
            playerLocRef.set(enc.peddlerLocation());
            assertTrue(enc.maybeSpawnAbyssHunter(raidWorld, plan.layout(), List.of(P1), 60, System.nanoTime()));
            assertEquals(1, enc.activeMinibossCount());
            enc.shutdown(raidWorld);
            assertEquals(0, enc.activeMinibossCount());
            assertEquals(0, enc.ticketedChunkCount());

            ws.shutdown();
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }
}
