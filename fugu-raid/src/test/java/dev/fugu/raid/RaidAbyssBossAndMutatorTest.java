package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Blaze;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for B-173 Tier 4 Abyss boss, 8 mutators, T5 Zan compat, FRH1 compat, and 4-Tier GUI/Stats. */
final class RaidAbyssBossAndMutatorTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000401");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    @Test
    void tier4MutatorsSelectTwoToThreeDistinctAndComputeModifiersAccurately() {
        Set<RaidMutator> seen = EnumSet.noneOf(RaidMutator.class);
        for (long seed = 1L; seed <= 80L; seed++) {
            List<RaidMutator> picked = RaidMutator.selectForRun(RaidTier.TIER_4, seed);
            assertEquals(picked, RaidMutator.selectForRun(RaidTier.TIER_4, seed));
            assertTrue(picked.size() >= 2 && picked.size() <= 3, "T4 must select 2..3 mutators");
            assertEquals(picked.size(), new HashSet<>(picked).size(), "mutators must be distinct");
            seen.addAll(picked);
        }
        assertEquals(8, seen.size(), "all 8 mutators must be reachable on T4");

        assertEquals(1_440, RaidMutator.effectiveDurationSeconds(1_800, List.of(RaidMutator.TIME_WARP)));
        assertEquals(1_800, RaidMutator.effectiveDurationSeconds(1_800, List.of(RaidMutator.BLOOD_MOON)));
        assertEquals(1.25, RaidMutator.bloodMoonAttackMultiplier(List.of(RaidMutator.BLOOD_MOON)), 1e-9);
        assertEquals(1.0, RaidMutator.bloodMoonAttackMultiplier(List.of(RaidMutator.FRENZY)), 1e-9);
        assertTrue(RaidMutator.hasGlassCannon(List.of(RaidMutator.GLASS_CANNON)));
        assertFalse(RaidMutator.hasGlassCannon(List.of(RaidMutator.TREASURE_FEVER)));
        assertTrue(RaidMutator.hasTreasureFever(List.of(RaidMutator.TREASURE_FEVER)));
        assertEquals(0.25, RaidMutator.BLOOD_MOON.lootBonus(), 1e-9);
        assertEquals(0.20, RaidMutator.TREASURE_FEVER.lootBonus(), 1e-9);
        assertEquals(0.30, RaidMutator.TIME_WARP.lootBonus(), 1e-9);
        assertEquals(0.25, RaidMutator.GLASS_CANNON.lootBonus(), 1e-9);
    }

    @Test
    void tier5AbyssalArtifactsKeepZanCompatTier4AndDisplayTier5() {
        List<RaidArtifactCatalog.ArtifactSpec> t5Specs = RaidArtifactCatalog.specsForTier(5);
        assertEquals(5, t5Specs.size());
        for (RaidArtifactCatalog.ArtifactSpec spec : t5Specs) {
            assertTrue(spec.minCoins() >= 22_000L && spec.maxCoins() <= 38_000L, spec.id());
        }
        RaidArtifactCatalog.RolledArtifact rolled =
                RaidArtifactCatalog.rollArtifact(5, new SplittableRandom(777L));
        ItemStack stack = RaidArtifactItems.createArtifact(rolled, "run-t4");
        PersistentDataContainer pdc = stack.getItemMeta().getPersistentDataContainer();
        assertEquals(
                4,
                pdc.get(RaidArtifactItems.ARTIFACT_TIER_KEY, PersistentDataType.INTEGER),
                "Zan compat wire key artifact_tier must be clamped to 4");
        assertEquals(
                5,
                pdc.get(RaidArtifactItems.ARTIFACT_DISPLAY_TIER_KEY, PersistentDataType.INTEGER),
                "artifact_display_tier must retain true tier 5");
        assertEquals(5, RaidArtifactItems.readArtifactTier(stack));
        assertEquals(rolled.valueMinor(), RaidArtifactItems.readCurrentRunArtifactValueMinor(stack, "run-t4"));
        assertEquals(0L, RaidArtifactItems.appraiseExtractedUnitMinor(stack));

        RaidLootTag.clearToVanilla(stack);
        assertEquals(rolled.valueMinor(), RaidArtifactItems.appraiseExtractedUnitMinor(stack));
        assertEquals(5, RaidArtifactItems.readArtifactTier(stack));
        String loreText =
                stack.getItemMeta().lore().stream()
                        .map(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()::serialize)
                        .reduce("", (a, b) -> a + " " + b);
        assertTrue(loreText.contains("Tier V (深淵級遺物)"), "Lore must show Tier V label: " + loreText);
    }

    @Test
    void tier4BossArchetypeScalingCombatBonusAndVoidSovereignPhase2Mechanics() {
        assertEquals(RaidBossArchetype.VOID_SOVEREIGN, RaidBossArchetype.forTier(RaidTier.TIER_4));
        assertEquals(EntityType.WITHER_SKELETON, RaidBossArchetype.VOID_SOVEREIGN.entityType());
        assertEquals(13_000.0, RaidDifficultyMath.bossMaxHp(RaidTier.TIER_4, 1), 1e-6);
        assertEquals(1_800L, RaidCombatSoftDep.extractionCombatXp(RaidTier.TIER_4));
        assertEquals(6, RaidCombatSoftDep.extractionProofs(RaidTier.TIER_4));

        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            JavaPlugin plugin =
                    TestPluginSupport.plugin(
                            new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            RaidConfig config = new RaidConfig(plugin);
            RaidBossService bossService = new RaidBossService(plugin, config);

            RaidBuildPlan plan =
                    RaidModuleSynthesizer.synthesize(
                            3, 4, 4, 8, 25, 256, 63, 4, 4242L, null, 12, 1);
            RaidBossSpawn bossSpawn = plan.bossSpawn();
            assertNotNull(bossSpawn);

            Map<UUID, Entity> worldEntities = new HashMap<>();
            List<Player> players = new java.util.ArrayList<>();
            AtomicReference<Double> bossHp = new AtomicReference<>(1024.0);
            AtomicReference<Double> bossAtk = new AtomicReference<>(34.0);
            AtomicReference<Location> bossLocRef = new AtomicReference<>();
            UUID bossId = UUID.randomUUID();
            Set<String> bossTags = new HashSet<>();
            PersistentDataContainer bossPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();

            AttributeInstance maxHpAttr =
                    BukkitServerTestSupport.proxy(
                            AttributeInstance.class,
                            (m, a) -> switch (m.getName()) {
                                case "getValue", "getBaseValue" -> 1024.0;
                                default -> null;
                            });
            AttributeInstance atkAttr =
                    BukkitServerTestSupport.proxy(
                            AttributeInstance.class,
                            (m, a) -> switch (m.getName()) {
                                case "getValue", "getBaseValue" -> bossAtk.get();
                                case "setBaseValue" -> {
                                    bossAtk.set((Double) a[0]);
                                    yield null;
                                }
                                default -> null;
                            });

            AtomicReference<World> worldRef = new AtomicReference<>();
            World world =
                    BukkitServerTestSupport.proxy(
                            World.class,
                            (m, a) -> switch (m.getName()) {
                                case "getName" -> "fugu_raid";
                                case "getPlayers" -> players;
                                case "getEntities" -> new java.util.ArrayList<>(worldEntities.values());
                                case "spawn" -> {
                                    Location loc = (Location) a[0];
                                    Class<?> cls = (Class<?>) a[1];
                                    @SuppressWarnings("unchecked")
                                    java.util.function.Consumer<Entity> cfg =
                                            (java.util.function.Consumer<Entity>) a[a.length - 1];
                                    if (cls == WitherSkeleton.class && !worldEntities.containsKey(bossId)) {
                                        bossLocRef.set(loc.clone());
                                        WitherSkeleton ws =
                                                BukkitServerTestSupport.proxy(
                                                        WitherSkeleton.class,
                                                        (bm, ba) -> switch (bm.getName()) {
                                                            case "getUniqueId" -> bossId;
                                                            case "isValid" -> true;
                                                            case "isDead" -> false;
                                                            case "getWorld" -> worldRef.get();
                                                            case "getLocation" -> bossLocRef.get().clone();
                                                            case "teleport" -> {
                                                                bossLocRef.set(((Location) ba[0]).clone());
                                                                yield true;
                                                            }
                                                            case "getHealth" -> bossHp.get();
                                                            case "setHealth" -> {
                                                                bossHp.set((Double) ba[0]);
                                                                yield null;
                                                            }
                                                            case "getAbsorptionAmount" -> 0.0;
                                                            case "getAttribute" ->
                                                                    ba[0] == Attribute.MAX_HEALTH
                                                                            ? maxHpAttr
                                                                            : (ba[0] == Attribute.ATTACK_DAMAGE ? atkAttr : null);
                                                            case "getScoreboardTags" -> bossTags;
                                                            case "addScoreboardTag" -> bossTags.add((String) ba[0]);
                                                            case "getPersistentDataContainer" -> bossPdc;
                                                            case "remove" -> {
                                                                worldEntities.remove(bossId);
                                                                yield null;
                                                            }
                                                            default -> null;
                                                        });
                                        if (cfg != null) cfg.accept(ws);
                                        worldEntities.put(bossId, ws);
                                        yield ws;
                                    }
                                    UUID childId = UUID.randomUUID();
                                    Set<String> childTags = new HashSet<>();
                                    PersistentDataContainer childPdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
                                    Class<?> iface = cls == Blaze.class ? Blaze.class : LivingEntity.class;
                                    Object child =
                                            BukkitServerTestSupport.proxy(
                                                    iface,
                                                    (cm, ca) -> switch (cm.getName()) {
                                                        case "getUniqueId" -> childId;
                                                        case "isValid" -> true;
                                                        case "isDead" -> false;
                                                        case "getWorld" -> worldRef.get();
                                                        case "getLocation" -> loc.clone();
                                                        case "getScoreboardTags" -> childTags;
                                                        case "addScoreboardTag" -> childTags.add((String) ca[0]);
                                                        case "getPersistentDataContainer" -> childPdc;
                                                        case "getAttribute" ->
                                                                ca[0] == Attribute.MAX_HEALTH ? maxHpAttr : null;
                                                        case "remove" -> {
                                                            worldEntities.remove(childId);
                                                            yield null;
                                                        }
                                                        default -> null;
                                                    });
                                    if (cfg != null) cfg.accept((Entity) child);
                                    worldEntities.put(childId, (Entity) child);
                                    yield child;
                                }
                                default -> null;
                            });
            worldRef.set(world);

            assertTrue(
                    bossService.spawnBossForRun(
                            world, plan, "R-t4", RaidTier.TIER_4, 1, true, true));
            double expectedBaseAtk =
                    RaidDifficultyMath.bossAttackDamage(RaidTier.TIER_4, 1)
                            * RaidMutator.BLOOD_MOON_ATK_MULTIPLIER;
            assertEquals(expectedBaseAtk, bossAtk.get(), 1e-6, "BLOOD_MOON must scale boss ATK by 1.25x");

            // Drop boss below 60% HP and tick -> Phase 2 triggers, spawns 2 abyss pillars + 2 guards, ATK x1.20
            bossHp.set(1024.0 * 0.55);
            LivingEntity bossEntity = (LivingEntity) worldEntities.get(bossId);
            long t0 = 100_000_000_000L;
            bossService.tickBossStep(bossEntity, t0);
            assertEquals(2, bossService.bossPhase());
            assertEquals(2, bossService.activePillarCount(), "Phase 2 must spawn 2 abyss crystal pillars");
            assertEquals(0.50, bossService.currentDamageMultiplier(t0), 1e-9, "50% DR while pillars alive");
            assertEquals(expectedBaseAtk * 1.20, bossAtk.get(), 1e-6, "Phase 2 must boost ATK by 1.20x");

            // Destroy both pillars -> 5s 1.45x break window!
            List<UUID> pillarIds =
                    worldEntities.values().stream()
                            .filter(RaidBossService::isOwnedPillar)
                            .map(Entity::getUniqueId)
                            .toList();
            assertEquals(2, pillarIds.size());
            bossService.onPillarDestroyed(pillarIds.get(0), t0 + 1_000_000_000L);
            assertEquals(0.50, bossService.currentDamageMultiplier(t0 + 1_000_000_000L), 1e-9);
            bossService.onPillarDestroyed(pillarIds.get(1), t0 + 2_000_000_000L);
            assertEquals(1.45, bossService.currentDamageMultiplier(t0 + 6_500_000_000L), 1e-9, "5s break window 1.45x");
            assertEquals(1.0, bossService.currentDamageMultiplier(t0 + 7_500_000_000L), 1e-9, "break window expires after 5s");

            // GLASS_CANNON multiplies boss outgoing hit by 1.35x
            Player arenaPlayer =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (pm, pa) -> switch (pm.getName()) {
                                case "getUniqueId" -> P1;
                                case "getName" -> "abyssHero";
                                case "isOnline" -> true;
                                case "isDead" -> false;
                                case "getWorld" -> world;
                                case "getLocation" -> new Location(world, bossSpawn.centerX() + 3.0, bossSpawn.centerY(), bossSpawn.centerZ(), 0f, 0f);
                                case "setVelocity" -> null;
                                default -> null;
                            });
            players.add(arenaPlayer);
            @SuppressWarnings("removal")
            EntityDamageByEntityEvent outgoing =
                    new EntityDamageByEntityEvent(
                            bossEntity,
                            arenaPlayer,
                            EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                            BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null),
                            20.0);
            bossService.onEntityDamageByEntityHigh(outgoing);
            assertEquals(27.0, outgoing.getDamage(), 1e-6, "GLASS_CANNON must boost boss outgoing damage by 1.35x");

            bossService.purgeOwnedEntities(world);
            assertEquals(0, worldEntities.size());
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void lobbyGuiStatsStoreAndHudWireStayCompatibleWithTier4(@TempDir Path tempDir) {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            RaidStatsStore store =
                    new RaidStatsStore(
                            tempDir.resolve("stats.yml"),
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            store.load();
            long now = 1_700_000_000_000L;
            store.recordEntryCooldown(P1, "hero", RaidTier.TIER_4, now);
            assertEquals(2_700L, store.cooldownRemainingSeconds(P1, RaidTier.TIER_4, now));
            store.recordExtraction(P1, "hero", RaidTier.TIER_4, 980, 145_000L);

            RaidStatsStore reloaded =
                    new RaidStatsStore(
                            tempDir.resolve("stats.yml"),
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            reloaded.load();
            assertEquals(980, reloaded.snapshot(P1).fastestClearSec(RaidTier.TIER_4));
            assertEquals(2_700L, reloaded.cooldownRemainingSeconds(P1, RaidTier.TIER_4, now));
            assertTrue(reloaded.clearCooldowns(P1));
            assertEquals(0L, reloaded.cooldownRemainingSeconds(P1, RaidTier.TIER_4, now));

            // 4-Tier Lobby GUI slots
            JavaPlugin plugin =
                    TestPluginSupport.plugin(
                            new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            RaidConfig config = new RaidConfig(plugin);
            RaidWorldService ws = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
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
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
            RaidLobbyService lobbySvc = new RaidLobbyService();
            RaidLobbyGui gui = new RaidLobbyGui(lobbySvc, rs);
            gui.bindWave4Services(reloaded, null);
            ItemStack[] slots = new ItemStack[RaidLobbyGui.GUI_SIZE];
            Inventory inv =
                    BukkitServerTestSupport.proxy(
                            Inventory.class,
                            (m, a) -> switch (m.getName()) {
                                case "getSize" -> slots.length;
                                case "setItem" -> {
                                    slots[(Integer) a[0]] = (ItemStack) a[1];
                                    yield null;
                                }
                                case "getItem" -> slots[(Integer) a[0]];
                                default -> null;
                            });
            gui.populateInventory(P1, inv);
            assertEquals("tier:TIER_1", RaidLobbyGui.readAction(slots[RaidLobbyGui.SLOT_TIER_1]));
            assertEquals("tier:TIER_2", RaidLobbyGui.readAction(slots[RaidLobbyGui.SLOT_TIER_2]));
            assertEquals("tier:TIER_3", RaidLobbyGui.readAction(slots[RaidLobbyGui.SLOT_TIER_3]));
            assertEquals("tier:TIER_4", RaidLobbyGui.readAction(slots[RaidLobbyGui.SLOT_TIER_4]));
            assertEquals(Material.NETHER_STAR, slots[RaidLobbyGui.SLOT_TIER_4].getType());

            // FRH1 v1 wire codec roundtrip for Tier 4 (wire tier=3, floorCount=4, floorIndex=3)
            RaidHudWireCodec.Snapshot snap4 =
                    new RaidHudWireCodec.Snapshot(
                            true,
                            3,
                            RaidTier.TIER_4.displayName(),
                            1_440,
                            1_800,
                            3,
                            4,
                            "4F 深淵聖域",
                            "BOSS_ARENA",
                            145_000L,
                            5,
                            2,
                            75,
                            "血月の狂乱 / 諸刃の極意",
                            RaidHudWireCodec.EXTRACT_NONE,
                            0,
                            0,
                            false,
                            true,
                            RaidTier.TIER_4.bossName(),
                            9_000.0,
                            13_000.0,
                            2,
                            false,
                            0,
                            List.of(),
                            3,
                            4,
                            1,
                            1,
                            List.of());
            byte[] encoded = RaidHudWireCodec.encode(snap4);
            RaidHudWireCodec.Snapshot decoded = RaidHudWireCodec.decode(encoded);
            assertEquals(3, decoded.tier());
            assertEquals("Tier 4 深淵", decoded.tierName());
            assertEquals(4, decoded.floorCount());
            assertEquals("4F 深淵聖域", decoded.floorThemeName());
            ws.shutdown();
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }
}
