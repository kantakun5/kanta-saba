package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Blaze;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.PiglinBrute;
import org.bukkit.entity.Player;
import org.bukkit.entity.Stray;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Unit tests for B-190 Lane 3: RaidBetterModel reflection bridge, archetype contract, and motion cues. */
final class RaidBetterModelAndMotionTest {
    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    record AttachCall(UUID bossId, String modelId, float scale) {}

    record PlayCall(UUID bossId, String modelId, String clip, boolean holdLast) {}

    private static final class RecordingBridge implements RaidBetterModel.Bridge {
        final List<AttachCall> attaches = new ArrayList<>();
        final List<PlayCall> plays = new ArrayList<>();
        final List<String> timeline = new ArrayList<>();
        final List<UUID> detaches = new ArrayList<>();

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public void attach(Plugin plugin, LivingEntity boss, String modelId, float scale) {
            attaches.add(new AttachCall(boss.getUniqueId(), modelId, scale));
            timeline.add("attach:" + modelId);
        }

        @Override
        public void play(
                Plugin plugin, LivingEntity boss, String modelId, String clip, boolean holdLast) {
            plays.add(new PlayCall(boss.getUniqueId(), modelId, clip, holdLast));
            timeline.add("play:" + modelId + ":" + clip + ":" + holdLast);
        }

        @Override
        public void stop(LivingEntity boss, String clip) {
            timeline.add("stop:" + clip);
        }

        @Override
        public void snap(LivingEntity boss) {
            timeline.add("snap");
        }

        @Override
        public void resync(LivingEntity boss) {
            timeline.add("resync");
        }

        @Override
        public void detach(UUID bossId) {
            detaches.add(bossId);
            timeline.add("detach:" + bossId);
        }
    }

    @Test
    void allFourArchetypesExposeExpectedModelIdScaleAndB190Clips() {
        assertEquals("raid_iron_warden", RaidBossArchetype.IRON_WARDEN.modelId());
        assertEquals(1.35f, RaidBossArchetype.IRON_WARDEN.modelScale(), 1e-6f);
        assertEquals("attack", RaidBossArchetype.IRON_WARDEN.meleeAttackClip());

        assertEquals("raid_arch_lich", RaidBossArchetype.ARCH_LICH.modelId());
        assertEquals(1.25f, RaidBossArchetype.ARCH_LICH.modelScale(), 1e-6f);
        assertEquals("cast", RaidBossArchetype.ARCH_LICH.meleeAttackClip());

        assertEquals("raid_forge_titan", RaidBossArchetype.FORGE_TITAN.modelId());
        assertEquals(1.50f, RaidBossArchetype.FORGE_TITAN.modelScale(), 1e-6f);
        assertEquals("slam", RaidBossArchetype.FORGE_TITAN.meleeAttackClip());

        assertEquals("raid_void_sovereign", RaidBossArchetype.VOID_SOVEREIGN.modelId());
        assertEquals(1.45f, RaidBossArchetype.VOID_SOVEREIGN.modelScale(), 1e-6f);
        assertEquals("blink_slash", RaidBossArchetype.VOID_SOVEREIGN.meleeAttackClip());

        for (RaidBossArchetype arch : RaidBossArchetype.values()) {
            assertFalse(arch.modelId().isBlank(), arch.name());
            assertTrue(arch.modelScale() > 0.0f, arch.name());
        }

        assertEquals(
                List.of(
                        "attack",
                        "slam",
                        "cast",
                        "summon",
                        "overheat",
                        "blink_slash",
                        "void_pull",
                        "phase2",
                        "stun",
                        "death"),
                RaidBossArchetype.allAbilityClips());
    }

    @Test
    void allArchetypeClipsExistInDistributionBbmodelAssets() throws IOException {
        Path modelsDir = Path.of("../distribution/configs/bettermodel/models").normalize();
        if (!Files.isDirectory(modelsDir)) {
            modelsDir = Path.of("distribution/configs/bettermodel/models").normalize();
        }
        assertTrue(
                Files.isDirectory(modelsDir),
                "BetterModel models directory must exist: " + modelsDir.toAbsolutePath());

        for (RaidBossArchetype arch : RaidBossArchetype.values()) {
            Path bbmodel = modelsDir.resolve(arch.modelId() + ".bbmodel");
            assertTrue(
                    Files.isRegularFile(bbmodel),
                    "Missing .bbmodel for " + arch.name() + ": " + bbmodel.toAbsolutePath());

            JsonObject root =
                    JsonParser.parseString(Files.readString(bbmodel, StandardCharsets.UTF_8))
                            .getAsJsonObject();
            JsonArray animations = root.getAsJsonArray("animations");
            assertTrue(
                    animations != null && !animations.isEmpty(),
                    arch.modelId() + " must declare animations");

            Set<String> presentClips = new LinkedHashSet<>();
            for (JsonElement elem : animations) {
                if (elem.isJsonObject() && elem.getAsJsonObject().has("name")) {
                    presentClips.add(elem.getAsJsonObject().get("name").getAsString());
                }
            }

            Set<String> requiredClips = new LinkedHashSet<>();
            requiredClips.add("idle");
            requiredClips.add("walk");
            requiredClips.add(arch.meleeAttackClip());
            requiredClips.add(RaidBossArchetype.CLIP_STUN);
            requiredClips.add(RaidBossArchetype.CLIP_DEATH);
            switch (arch) {
                case IRON_WARDEN -> {
                    requiredClips.add(RaidBossArchetype.CLIP_ATTACK);
                    requiredClips.add(RaidBossArchetype.CLIP_SLAM);
                }
                case ARCH_LICH -> {
                    requiredClips.add(RaidBossArchetype.CLIP_CAST);
                    requiredClips.add(RaidBossArchetype.CLIP_SUMMON);
                }
                case FORGE_TITAN -> {
                    requiredClips.add(RaidBossArchetype.CLIP_SLAM);
                    requiredClips.add(RaidBossArchetype.CLIP_OVERHEAT);
                }
                case VOID_SOVEREIGN -> {
                    requiredClips.add(RaidBossArchetype.CLIP_BLINK_SLASH);
                    requiredClips.add(RaidBossArchetype.CLIP_VOID_PULL);
                    requiredClips.add(RaidBossArchetype.CLIP_PHASE2);
                }
            }

            for (String clip : requiredClips) {
                assertTrue(
                        presentClips.contains(clip),
                        arch.modelId()
                                + ".bbmodel missing required clip '" + clip
                                + "' (present: " + presentClips + ")");
            }
        }
    }

    @Test
    void raidBetterModelGracefullyNoOpsWhenServerNullOrBetterModelMissing() {
        RaidBetterModel.resetBridge();
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        LivingEntity dummyBoss =
                BukkitServerTestSupport.proxy(
                        LivingEntity.class, (m, a) -> "getUniqueId".equals(m.getName()) ? UUID.randomUUID() : null);

        Server prev = BukkitServerTestSupport.install(null);
        try {
            assertFalse(RaidBetterModel.available());
            assertDoesNotThrow(() -> RaidBetterModel.attach(plugin, dummyBoss, RaidBossArchetype.IRON_WARDEN));
            assertDoesNotThrow(() -> RaidBetterModel.play(plugin, dummyBoss, RaidBossArchetype.IRON_WARDEN, "slam", false));
            assertDoesNotThrow(() -> RaidBetterModel.stop(dummyBoss, "slam"));
            assertDoesNotThrow(() -> RaidBetterModel.snap(dummyBoss));
            assertDoesNotThrow(() -> RaidBetterModel.resync(dummyBoss));
            assertDoesNotThrow(() -> RaidBetterModel.detach(dummyBoss.getUniqueId()));
        } finally {
            BukkitServerTestSupport.restore(prev);
        }

        PluginManager noBmPm =
                BukkitServerTestSupport.proxy(PluginManager.class, (m, a) -> false);
        Server serverNoBm =
                BukkitServerTestSupport.server(
                        (m, a) -> "getPluginManager".equals(m.getName()) ? noBmPm : null);
        Server prev2 = BukkitServerTestSupport.install(serverNoBm);
        try {
            assertFalse(RaidBetterModel.available());
            assertDoesNotThrow(() -> RaidBetterModel.attach(plugin, dummyBoss, RaidBossArchetype.VOID_SOVEREIGN));
            assertDoesNotThrow(() -> RaidBetterModel.play(plugin, dummyBoss, RaidBossArchetype.VOID_SOVEREIGN, "death", true));
            assertDoesNotThrow(() -> RaidBetterModel.snap(dummyBoss));
            assertDoesNotThrow(() -> RaidBetterModel.resync(dummyBoss));
            assertDoesNotThrow(() -> RaidBetterModel.detach(dummyBoss.getUniqueId()));
        } finally {
            BukkitServerTestSupport.restore(prev2);
        }
    }

    private static final class MockBoss {
        final UUID uuid = UUID.randomUUID();
        final Set<String> tags = new HashSet<>();
        final PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
        final Map<Attribute, Double> attrs = new HashMap<>();
        final List<String> timeline;
        Location loc;
        double health = 100.0;
        boolean valid = true;
        boolean dead = false;
        final LivingEntity entity;

        MockBoss(Class<? extends LivingEntity> iface, Location initial, List<String> timeline) {
            this.loc = initial.clone();
            this.timeline = timeline;
            this.attrs.put(Attribute.MAX_HEALTH, 100.0);
            this.attrs.put(Attribute.ATTACK_DAMAGE, 10.0);
            this.attrs.put(Attribute.KNOCKBACK_RESISTANCE, 0.0);
            EntityEquipment eq = BukkitServerTestSupport.proxy(EntityEquipment.class, (m, a) -> null);
            this.entity =
                    iface.cast(
                            Proxy.newProxyInstance(
                                    iface.getClassLoader(),
                                    new Class<?>[] {iface},
                                    (proxy, m, a) -> switch (m.getName()) {
                                        case "getUniqueId" -> uuid;
                                        case "getScoreboardTags" -> tags;
                                        case "addScoreboardTag" -> tags.add((String) a[0]);
                                        case "getPersistentDataContainer" -> pdc;
                                        case "getWorld" -> loc.getWorld();
                                        case "getLocation" -> loc.clone();
                                        case "teleport" -> {
                                            if (a != null && a.length > 0 && a[0] instanceof Location target) {
                                                loc = target.clone();
                                                timeline.add("teleport");
                                            }
                                            yield true;
                                        }
                                        case "getAttribute" -> {
                                            Attribute attr = (Attribute) a[0];
                                            yield attr == null
                                                    ? null
                                                    : BukkitServerTestSupport.proxy(
                                                            AttributeInstance.class,
                                                            (am, aa) -> switch (am.getName()) {
                                                                case "getAttribute" -> attr;
                                                                case "getBaseValue", "getValue" -> attrs.getOrDefault(attr, 0.0);
                                                                case "setBaseValue" -> {
                                                                    attrs.put(attr, ((Number) aa[0]).doubleValue());
                                                                    yield null;
                                                                }
                                                                default -> null;
                                                            });
                                        }
                                        case "getHealth" -> health;
                                        case "setHealth" -> {
                                            health = ((Number) a[0]).doubleValue();
                                            yield null;
                                        }
                                        case "isValid" -> valid;
                                        case "isDead" -> dead;
                                        case "remove" -> {
                                            valid = false;
                                            yield null;
                                        }
                                        case "getEquipment" -> eq;
                                        case "toString" -> "MockBoss[" + iface.getSimpleName() + "]";
                                        case "hashCode" -> System.identityHashCode(proxy);
                                        case "equals" -> proxy == a[0];
                                        default -> defaultZero(m.getReturnType());
                                    }));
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

    private static Player arenaPlayer(World world, Location loc) {
        UUID id = UUID.randomUUID();
        return BukkitServerTestSupport.proxy(
                Player.class,
                (m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> id;
                    case "getName" -> "Tester";
                    case "isOnline" -> true;
                    case "isDead" -> false;
                    case "getWorld" -> world;
                    case "getLocation" -> loc.clone();
                    default -> null;
                });
    }

    private static final class TestHarness implements AutoCloseable {
        final RecordingBridge bridge = new RecordingBridge();
        final List<MockBoss> spawned = new ArrayList<>();
        final List<Player> players = new ArrayList<>();
        final List<Runnable> delayedTasks = new ArrayList<>();
        final World world;
        final JavaPlugin plugin;
        final RaidBossService service;
        final RaidBuildPlan plan;
        private final Server previousServer;

        @SuppressWarnings("unchecked")
        TestHarness() {
            Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
            AtomicReference<World> worldRef = new AtomicReference<>();
            this.world =
                    BukkitServerTestSupport.proxy(
                            World.class,
                            (m, a) -> switch (m.getName()) {
                                case "getName" -> "fugu_raid";
                                case "getPlayers" -> players;
                                case "getEntities" -> {
                                    List<Entity> out = new ArrayList<>();
                                    for (MockBoss b : spawned) {
                                        if (b.valid) out.add(b.entity);
                                    }
                                    yield out;
                                }
                                case "spawn" -> {
                                    Location loc = (Location) a[0];
                                    Class<? extends LivingEntity> cls = (Class<? extends LivingEntity>) a[1];
                                    Class<? extends LivingEntity> iface =
                                            cls == Blaze.class ? Blaze.class
                                                    : (cls == PiglinBrute.class ? PiglinBrute.class
                                                            : (cls == Stray.class ? Stray.class : WitherSkeleton.class));
                                    MockBoss boss = new MockBoss(iface, loc, bridge.timeline);
                                    for (Object arg : a) {
                                        if (arg instanceof java.util.function.Consumer c) c.accept(boss.entity);
                                    }
                                    spawned.add(boss);
                                    yield boss.entity;
                                }
                                default -> null;
                            });
            worldRef.set(this.world);
            BukkitTask dummyTask = BukkitServerTestSupport.proxy(BukkitTask.class, (m, a) -> null);
            BukkitScheduler scheduler =
                    BukkitServerTestSupport.proxy(
                            BukkitScheduler.class,
                            (m, a) -> {
                                if ("runTaskLater".equals(m.getName()) && a.length >= 2 && a[1] instanceof Runnable r) {
                                    delayedTasks.add(r);
                                    return dummyTask;
                                }
                                if ("runTaskTimer".equals(m.getName())) {
                                    return dummyTask;
                                }
                                return null;
                            });
            Server server =
                    BukkitServerTestSupport.server(
                            (m, a) -> {
                                if ("getScheduler".equals(m.getName())) return scheduler;
                                if ("getWorld".equals(m.getName()) && a.length > 0 && "fugu_raid".equals(a[0])) return world;
                                if ("getEntity".equals(m.getName()) && a.length > 0 && a[0] instanceof UUID id) {
                                    for (MockBoss b : spawned) {
                                        if (b.uuid.equals(id) && b.valid) return b.entity;
                                    }
                                    return null;
                                }
                                try {
                                    return m.invoke(delegate, a);
                                } catch (Exception ex) {
                                    return null;
                                }
                            });
            this.previousServer = BukkitServerTestSupport.install(server);
            this.plugin =
                    TestPluginSupport.enabledPlugin(
                            new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            this.service = new RaidBossService(plugin, new RaidConfig(plugin));
            this.service.bindModelBridge(bridge);
            this.plan =
                    RaidModuleSynthesizer.synthesize(
                            3, 4, 4, 8, 25, 256, 63, 4, 4242L, null, 12, 1);
        }

        void runDelayedTasks() {
            List<Runnable> copy = List.copyOf(delayedTasks);
            delayedTasks.clear();
            for (Runnable r : copy) r.run();
        }

        @Override
        public void close() {
            BukkitServerTestSupport.restore(previousServer);
        }
    }

    @Test
    void wardenLichAndForgeTitanDispatchExpectedAttachAbilityMeleeAndStunClips() {
        try (TestHarness h = new TestHarness()) {
            RaidBossSpawn sp = h.plan.bossSpawn();
            Location near = new Location(h.world, sp.centerX() + 2.0, sp.centerY(), sp.centerZ());
            Player p = arenaPlayer(h.world, near);
            h.players.add(p);
            DamageSource dummySrc = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
            long t0 = System.nanoTime() + 100_000_000_000L;

            // 1. Iron Warden: next-tick attach, melee attack rate-limit, slam ability
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-w", RaidTier.TIER_1, 1));
            MockBoss warden = h.spawned.get(0);
            assertTrue(h.bridge.attaches.isEmpty(), "attach must be deferred to next tick");
            h.runDelayedTasks();
            assertEquals(1, h.bridge.attaches.size());
            assertEquals(new AttachCall(warden.uuid, "raid_iron_warden", 1.35f), h.bridge.attaches.get(0));

            h.service.maybePlayBossMeleeClip(warden.entity, 10_000_000_000L);
            h.service.maybePlayBossMeleeClip(warden.entity, 10_500_000_000L); // < 900ms rate-limited
            h.service.maybePlayBossMeleeClip(warden.entity, 11_000_000_000L); // >= 900ms allowed
            assertEquals(
                    List.of(
                            new PlayCall(warden.uuid, "raid_iron_warden", "attack", false),
                            new PlayCall(warden.uuid, "raid_iron_warden", "attack", false)),
                    h.bridge.plays);
            h.bridge.plays.clear();

            h.service.tickBossStep(warden.entity, t0);
            assertEquals(
                    List.of(new PlayCall(warden.uuid, "raid_iron_warden", "slam", false)),
                    h.bridge.plays);

            // 2. Arch Lich: summon at 66%, cast curse, stun when pillars destroyed
            h.spawned.clear();
            h.bridge.plays.clear();
            h.bridge.attaches.clear();
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-l", RaidTier.TIER_2, 1));
            MockBoss lich = h.spawned.get(0);
            h.runDelayedTasks();
            assertEquals(new AttachCall(lich.uuid, "raid_arch_lich", 1.25f), h.bridge.attaches.get(0));
            assertTrue(h.bridge.detaches.contains(warden.uuid), "respawn purge detaches previous boss");

            lich.health = lich.attrs.get(Attribute.MAX_HEALTH) * 0.60;
            h.service.tickBossStep(lich.entity, t0);
            assertEquals(
                    List.of(new PlayCall(lich.uuid, "raid_arch_lich", "summon", false)),
                    h.bridge.plays,
                    "P1-5: summon tick must not be overwritten by same-tick cast");
            h.bridge.plays.clear();

            h.service.tickBossStep(lich.entity, t0 + 6_000_000_000L);
            assertEquals(
                    List.of(new PlayCall(lich.uuid, "raid_arch_lich", "cast", false)),
                    h.bridge.plays,
                    "cast fires cleanly after summon cooldown");
            h.bridge.plays.clear();

            List<UUID> pillars =
                    h.spawned.stream()
                            .filter(b -> RaidBossService.isOwnedPillar(b.entity))
                            .map(b -> b.uuid)
                            .toList();
            assertEquals(2, pillars.size());
            h.service.onPillarDestroyed(pillars.get(0), t0 + 1_000_000_000L);
            assertTrue(h.bridge.plays.isEmpty(), "stun waits until all pillars are broken");
            h.service.onPillarDestroyed(pillars.get(1), t0 + 2_000_000_000L);
            assertEquals(
                    List.of(new PlayCall(lich.uuid, "raid_arch_lich", "stun", false)),
                    h.bridge.plays);

            // 3. Forge Titan: melee slam + Phase 2 overheat + periodic overheat
            h.spawned.clear();
            h.bridge.plays.clear();
            h.bridge.attaches.clear();
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-t", RaidTier.TIER_3, 1));
            MockBoss titan = h.spawned.get(0);
            h.runDelayedTasks();
            assertEquals(new AttachCall(titan.uuid, "raid_forge_titan", 1.50f), h.bridge.attaches.get(0));

            @SuppressWarnings("removal")
            EntityDamageByEntityEvent titanHit =
                    new EntityDamageByEntityEvent(
                            titan.entity, p, EntityDamageEvent.DamageCause.ENTITY_ATTACK, dummySrc, 12.0);
            h.service.onEntityDamageByEntityMonitor(titanHit);
            assertEquals(
                    List.of(new PlayCall(titan.uuid, "raid_forge_titan", "slam", false)),
                    h.bridge.plays);
            h.bridge.plays.clear();

            titan.health = titan.attrs.get(Attribute.MAX_HEALTH) * 0.45;
            h.service.tickBossStep(titan.entity, t0);
            assertEquals(
                    List.of(new PlayCall(titan.uuid, "raid_forge_titan", "overheat", false)),
                    h.bridge.plays);
            h.bridge.plays.clear();

            h.service.tickBossStep(titan.entity, t0 + 11_000_000_000L);
            assertEquals(
                    List.of(new PlayCall(titan.uuid, "raid_forge_titan", "overheat", false)),
                    h.bridge.plays);
        }
    }

    @Test
    void voidSovereignDispatchesPhase2BlinkSnapResyncPullDeathHoldLastAndShutdownDetach() {
        try (TestHarness h = new TestHarness()) {
            RaidBossSpawn sp = h.plan.bossSpawn();
            Location near = new Location(h.world, sp.centerX() + 3.0, sp.centerY(), sp.centerZ());
            Player p = arenaPlayer(h.world, near);
            h.players.add(p);
            DamageSource dummySrc = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
            long t0 = System.nanoTime() + 100_000_000_000L;

            // Verify invalid boss before next-tick attach is skipped
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-inv", RaidTier.TIER_4, 1));
            h.spawned.get(0).valid = false;
            h.runDelayedTasks();
            assertTrue(h.bridge.attaches.isEmpty(), "invalid boss must skip BetterModel attach");

            h.spawned.clear();
            h.bridge.attaches.clear();
            h.bridge.plays.clear();
            h.bridge.timeline.clear();
            h.bridge.detaches.clear();

            // Real Void Sovereign run
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-v", RaidTier.TIER_4, 1));
            MockBoss voidBoss = h.spawned.get(0);
            h.runDelayedTasks();
            assertEquals(new AttachCall(voidBoss.uuid, "raid_void_sovereign", 1.45f), h.bridge.attaches.get(0));

            // Phase 2 trigger + abyss pillars
            voidBoss.health = voidBoss.attrs.get(Attribute.MAX_HEALTH) * 0.55;
            h.service.tickBossStep(voidBoss.entity, t0);
            assertEquals(
                    List.of(new PlayCall(voidBoss.uuid, "raid_void_sovereign", "phase2", false)),
                    h.bridge.plays);

            // Blink slash (B-197): windup plays blink_slash, then 16t impact executes snap -> teleport -> resync
            h.bridge.plays.clear();
            h.bridge.timeline.clear();
            h.service.tickBossStep(voidBoss.entity, t0 + 8_000_000_000L);
            assertEquals(
                    List.of("play:raid_void_sovereign:blink_slash:false"),
                    h.bridge.timeline);
            h.service.tickBossStep(
                    voidBoss.entity,
                    t0 + 8_000_000_000L + RaidBossTelegraphMath.ticksToNanos(16));
            assertEquals(
                    List.of("play:raid_void_sovereign:blink_slash:false", "snap", "teleport", "resync"),
                    h.bridge.timeline);

            // Gravity pull pulse: void_pull (blink on cooldown, pull ready)
            h.bridge.plays.clear();
            h.service.tickBossStep(voidBoss.entity, t0 + 12_000_000_000L);
            assertEquals(
                    List.of(new PlayCall(voidBoss.uuid, "raid_void_sovereign", "void_pull", false)),
                    h.bridge.plays);

            // Death plays death with holdLast=true, schedules cleanup detach, and shutdown detaches
            h.bridge.plays.clear();
            h.bridge.detaches.clear();
            List<ItemStack> drops = new ArrayList<>();
            h.service.onEntityDeath(new EntityDeathEvent(voidBoss.entity, dummySrc, drops, 50));
            assertEquals(
                    List.of(new PlayCall(voidBoss.uuid, "raid_void_sovereign", "death", true)),
                    h.bridge.plays);
            assertFalse(h.delayedTasks.isEmpty(), "death must schedule delayed cleanup detach");

            h.service.shutdown(h.world);
            assertTrue(h.bridge.detaches.contains(voidBoss.uuid), "shutdown must detach active boss");
        }
    }

    @Test
    void patrolR1RegressionsDeathStopsLocomotionOrphanAndVanishDetachAndAbilityWindow() {
        try (TestHarness h = new TestHarness()) {
            RaidBossSpawn sp = h.plan.bossSpawn();
            Location bossLoc = new Location(h.world, sp.centerX(), sp.centerY(), sp.centerZ());
            DamageSource dummySrc = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);

            // P2-5: ability clip duration suppresses melee hits for full 2.0s overheat window
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-p2", RaidTier.TIER_3, 1));
            MockBoss titan = h.spawned.get(0);
            h.bridge.plays.clear();
            long baseWall = 50_000_000_000L;
            h.service.playAbilityClip(
                    titan.entity, RaidBossArchetype.FORGE_TITAN, RaidBossArchetype.CLIP_OVERHEAT, false, baseWall);
            h.service.maybePlayBossMeleeClip(titan.entity, baseWall + 1_000_000_000L); // +1.0s suppressed
            h.service.maybePlayBossMeleeClip(titan.entity, baseWall + 1_900_000_000L); // +1.9s suppressed
            assertEquals(
                    List.of(new PlayCall(titan.uuid, "raid_forge_titan", "overheat", false)),
                    h.bridge.plays,
                    "melee must not interrupt 2.0s overheat clip");
            h.service.maybePlayBossMeleeClip(titan.entity, baseWall + 2_000_000_000L); // +2.0s allowed
            assertEquals(
                    List.of(
                            new PlayCall(titan.uuid, "raid_forge_titan", "overheat", false),
                            new PlayCall(titan.uuid, "raid_forge_titan", "slam", false)),
                    h.bridge.plays);

            // P1-6: orphan owned boss death detaches orphan immediately without disturbing active boss
            MockBoss orphan = new MockBoss(PiglinBrute.class, bossLoc, h.bridge.timeline);
            RaidBossService.configureBoss(orphan.entity, RaidBossArchetype.IRON_WARDEN, "R-old", 100.0, 10.0);
            h.bridge.detaches.clear();
            h.service.onEntityDeath(new EntityDeathEvent(orphan.entity, dummySrc, new ArrayList<>(), 10));
            assertEquals(List.of(orphan.uuid), h.bridge.detaches);
            assertTrue(h.service.isBossActive());

            // P1-6: active boss death stops idle & walk before playing death(holdLast=true)
            h.bridge.timeline.clear();
            h.service.onEntityDeath(new EntityDeathEvent(titan.entity, dummySrc, new ArrayList<>(), 10));
            assertEquals(
                    List.of("stop:idle", "stop:walk", "play:raid_forge_titan:death:true"),
                    h.bridge.timeline);

            // P1-6: silently vanished/invalid active boss triggers immediate detach in tickBossStep
            h.spawned.clear();
            h.bridge.detaches.clear();
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-vanish", RaidTier.TIER_1, 1));
            MockBoss vanished = h.spawned.get(0);
            h.bridge.detaches.clear();
            vanished.valid = false;
            h.service.tickBossStep(vanished.entity, System.nanoTime());
            assertEquals(List.of(vanished.uuid), h.bridge.detaches);

            // P1-6: ReflectionBridge safely no-ops on invalid/dead boss entities
            vanished.dead = true;
            assertDoesNotThrow(() -> RaidBetterModel.REFLECTION_BRIDGE.attach(h.plugin, vanished.entity, "raid_iron_warden", 1.35f));
            assertDoesNotThrow(() -> RaidBetterModel.REFLECTION_BRIDGE.play(h.plugin, vanished.entity, "raid_iron_warden", "slam", false));
            assertDoesNotThrow(() -> RaidBetterModel.REFLECTION_BRIDGE.snap(vanished.entity));
            assertDoesNotThrow(() -> RaidBetterModel.REFLECTION_BRIDGE.resync(vanished.entity));
        }
    }
}
