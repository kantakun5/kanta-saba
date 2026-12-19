package dev.fugu.raid;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossHitContext;
import dev.fugu.api.combat.BossStanceRegistry;
import dev.fugu.api.combat.BossStanceTracker.GainResult;
import dev.fugu.api.combat.BossStanceTuning;
import dev.fugu.raid.RaidMobService.SafeZoneBox;
import dev.fugu.raid.actionbar.RaidActionBarCompat;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AnimalTamer;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.AbstractSkeleton;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Blaze;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.PiglinAbstract;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityCombustByBlockEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

/**
 * Manages Tier 1-3 raid bosses, arena leashing, special combat mechanics, and contributor damage
 * ledgers for Fugu Raid Reborn (Wave 2A).
 */
public final class RaidBossService implements Listener {
    public static final String RAID_BOSS_TAG = "fugu_raid_boss";
    public static final String BOSS_PILLAR_TAG = "fugu_raid_boss_pillar";
    public static final String RAID_MOB_TAG = RaidMobService.RAID_MOB_TAG;
    public static final NamespacedKey MOB_RUN_ID_KEY = RaidMobService.MOB_RUN_ID_KEY;
    public static final NamespacedKey BOSS_ARCHETYPE_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:raid_boss_archetype"));
    public static final NamespacedKey NECRO_MINION_OWNER_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugucombat:necro_minion_owner"));
    public static final NamespacedKey NECRO_MINION_OWNER_LEGACY_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu-combat:necro_minion_owner"));

    public static final double MIN_CONTRIBUTION_RATIO = 0.01;
    public static final long BREAK_WINDOW_NANOS = 4_000_000_000L;
    public static final long VOID_BREAK_WINDOW_NANOS = 5_000_000_000L;
    public static final long OVERHEAT_WINDOW_NANOS = 4_000_000_000L;
    private static final long TICK_PERIOD_TICKS = 5L;
    private static final long TELEGRAPH_TICK_PERIOD_TICKS = 2L;
    private static final long WARDEN_SLAM_COOLDOWN_NANOS = 6_000_000_000L;
    private static final long LICH_CURSE_COOLDOWN_NANOS = 5_000_000_000L;
    private static final long TITAN_SLAM_COOLDOWN_NANOS = 6_000_000_000L;
    private static final long TITAN_OVERHEAT_COOLDOWN_NANOS = 10_000_000_000L;
    private static final long VOID_BLINK_COOLDOWN_NANOS = 7_000_000_000L;
    private static final long VOID_PULL_COOLDOWN_NANOS = 11_000_000_000L;
    static final double WARDEN_SLAM_RADIUS = 7.5;
    static final double LICH_CURSE_RADIUS = 8.5;
    static final double TITAN_SLAM_RADIUS = 6.5;
    static final double TITAN_OVERHEAT_RADIUS = 8.5;
    static final double VOID_BLINK_HALF_WIDTH = 1.8;
    static final double VOID_BLINK_IMPACT_RADIUS = 3.5;
    static final double VOID_PULL_RADIUS = 10.5;
    static final long MELEE_CLIP_COOLDOWN_NANOS = 900_000_000L;
    private static final long DEATH_DETACH_DELAY_TICKS = 40L;

    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final Map<UUID, Double> bossDamageByPlayer = new ConcurrentHashMap<>();
    private final Set<UUID> activePillarUuids = ConcurrentHashMap.newKeySet();
    private final Map<UUID, WeakReference<LivingEntity>> activePillarRefs = new ConcurrentHashMap<>();
    private final Set<UUID> unloadedPillarUuids = ConcurrentHashMap.newKeySet();
    private final Set<UUID> orphanedPillarUuids = ConcurrentHashMap.newKeySet();
    private final Set<UUID> summonedMinionUuids = ConcurrentHashMap.newKeySet();
    private final Set<UUID> unloadedMinionUuids = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean bossTemporarilyUnloaded = new AtomicBoolean(false);
    private final Set<Long> bossTicketedChunks = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean rewardPaid = new AtomicBoolean(false);

    private volatile RaidRunService runService;
    private volatile RaidDownedService downedService;
    private volatile RaidMvpTracker mvpTracker;
    private volatile java.util.function.Predicate<UUID> smokeStealthPredicate;
    private volatile java.util.function.BiConsumer<RaidTier, List<UUID>> bossDefeatRewardHook;
    private volatile World activeWorld;
    private volatile String activeRunId;
    private volatile RaidTier activeTier;
    private volatile int activePartySize = 1;
    private volatile RaidBossArchetype activeArchetype;
    private volatile UUID activeBossUuid;
    private volatile UUID lastBossPlayerAttacker;
    private volatile Location bossSpawnLocation;
    private volatile double arenaHalfExtent = 10.0;
    private volatile double arenaMinX = Double.NEGATIVE_INFINITY;
    private volatile double arenaMaxX = Double.POSITIVE_INFINITY;
    private volatile double arenaMinZ = Double.NEGATIVE_INFINITY;
    private volatile double arenaMaxZ = Double.POSITIVE_INFINITY;
    private volatile List<SafeZoneBox> safeZones = List.of();
    private volatile double bossMaxHp;
    private volatile double activeBossVirtualMaxHp;
    private volatile double activeBossPhysicalMaxHp;
    private volatile double hpScale = 1.0;
    private volatile double bossCurrentHp;
    private volatile int bossPhase = 1;
    private volatile boolean bossActive;
    private volatile boolean bossDefeated;
    private volatile boolean pillar66Triggered;
    private volatile boolean pillar33Triggered;
    private volatile boolean phase2Triggered;
    private volatile long breakWindowUntilNanos;
    private volatile long overheatUntilNanos;
    private volatile long lastAbilityNanos;
    private volatile long lastTitanSlamNanos;
    private volatile long lastVoidBlinkNanos;
    private volatile long lastVoidPullNanos;
    private volatile boolean frenzyMutatorActive;
    private volatile boolean bloodMoonMutatorActive;
    private volatile boolean glassCannonMutatorActive;
    private volatile BukkitTask aiTask;
    private volatile BukkitTask telegraphTask;
    private volatile ActiveTelegraph activeTelegraph;
    private volatile RaidBetterModel.Bridge modelBridge;
    private volatile WeakReference<LivingEntity> activeBossRef;
    private volatile long meleeSuppressedUntilWallNanos;
    private volatile boolean suppressingAbilityDamageClip;
    private volatile long telegraphImpactNowNanos;
    private volatile java.util.function.Predicate<UUID> bossAttackParticipantPredicate;
    private volatile RaidBossStanceBridge stanceBridge;

    /** In-flight delayed heavy attack telegraph with dodgeable ground AoE. */
    static final class ActiveTelegraph {
        final LivingEntity boss;
        final String clip;
        final int windupTicks;
        final long startNanos;
        final long impactAtNanos;
        final RaidGroundAoE.Handle aoe;
        final java.util.function.DoubleConsumer onWindupProgress;
        final java.util.function.Consumer<LivingEntity> onImpact;
        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicBoolean movementRestored = new AtomicBoolean(false);
        volatile boolean schedulerDriven;
        volatile int elapsedTicks;

        ActiveTelegraph(
                LivingEntity boss,
                String clip,
                int windupTicks,
                long startNanos,
                RaidGroundAoE.Handle aoe,
                java.util.function.DoubleConsumer onWindupProgress,
                java.util.function.Consumer<LivingEntity> onImpact) {
            this.boss = boss;
            this.clip = clip;
            this.windupTicks = windupTicks;
            this.startNanos = startNanos;
            this.impactAtNanos = startNanos + RaidBossTelegraphMath.ticksToNanos(windupTicks);
            this.aoe = aoe;
            this.onWindupProgress = onWindupProgress;
            this.onImpact = onImpact;
        }
    }

    public RaidBossService(JavaPlugin plugin, RaidConfig config) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.stanceBridge = new RaidBossStanceBridge(safeStanceTuning());
    }

    void bindModelBridge(RaidBetterModel.Bridge bridge) {
        this.modelBridge = bridge;
    }

    public void bindRunService(RaidRunService runService) {
        this.runService = runService;
    }

    public void bindDownedService(RaidDownedService downedService) {
        this.downedService = downedService;
    }

    public void bindMvpTracker(RaidMvpTracker mvpTracker) {
        this.mvpTracker = mvpTracker;
    }

    public void bindSmokeStealthPredicate(java.util.function.Predicate<UUID> predicate) {
        this.smokeStealthPredicate = predicate;
    }

    /**
     * Fallback participant check for the boss-damage gate, used only when no {@link
     * RaidRunService} is bound (unit tests / headless harnesses). Production wiring binds the run
     * service, whose {@code isActiveParticipant} check takes precedence.
     */
    void bindBossAttackParticipantPredicate(java.util.function.Predicate<UUID> predicate) {
        this.bossAttackParticipantPredicate = predicate;
    }

    public void setRunMutators(boolean bloodMoon, boolean glassCannon) {
        setRunMutators(this.frenzyMutatorActive, bloodMoon, glassCannon);
    }

    public void setRunMutators(boolean frenzy, boolean bloodMoon, boolean glassCannon) {
        this.frenzyMutatorActive = frenzy;
        this.bloodMoonMutatorActive = bloodMoon;
        this.glassCannonMutatorActive = glassCannon;
    }

    public void clearTargetIfTargeting(UUID playerId, Location center, double radius) {
        if (playerId == null || center == null || Bukkit.getServer() == null) {
            return;
        }
        double r2 = radius * radius;
        if (activeBossUuid != null) {
            clearSingleMobTarget(activeBossUuid, playerId, center, r2);
        }
        for (UUID minionId : List.copyOf(summonedMinionUuids)) {
            clearSingleMobTarget(minionId, playerId, center, r2);
        }
    }

    private static void clearSingleMobTarget(
            UUID entityId, UUID playerId, Location center, double radiusSq) {
        Entity e = Bukkit.getEntity(entityId);
        if (e instanceof Mob mob && mob.isValid() && !mob.isDead()) {
            LivingEntity target = mob.getTarget();
            Location loc = mob.getLocation();
            if (target != null
                    && playerId.equals(target.getUniqueId())
                    && loc != null
                    && loc.getWorld() != null
                    && loc.getWorld().equals(center.getWorld())
                    && loc.distanceSquared(center) <= radiusSq) {
                mob.setTarget(null);
            }
        }
    }

    public void bindBossDefeatRewardHook(
            java.util.function.BiConsumer<RaidTier, List<UUID>> hook) {
        this.bossDefeatRewardHook = hook;
    }

    public static boolean isOwnedBoss(Entity entity) {
        return hasOwnership(entity, RAID_BOSS_TAG);
    }

    public static boolean isOwnedPillar(Entity entity) {
        return hasOwnership(entity, BOSS_PILLAR_TAG);
    }

    public static boolean isOwnedBossEntity(Entity entity) {
        return isOwnedBoss(entity) || isOwnedPillar(entity);
    }

    private static boolean hasOwnership(Entity entity, String requiredTag) {
        if (entity == null || entity instanceof Player || entity instanceof ArmorStand) {
            return false;
        }
        Set<String> tags = entity.getScoreboardTags();
        if (tags == null || !tags.contains(requiredTag) || !tags.contains(RAID_MOB_TAG)) {
            return false;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        String runId = pdc.get(MOB_RUN_ID_KEY, PersistentDataType.STRING);
        String archetypeId = pdc.get(BOSS_ARCHETYPE_KEY, PersistentDataType.STRING);
        return runId != null
                && !runId.isBlank()
                && archetypeId != null
                && !archetypeId.isBlank();
    }

    public static String bossRunId(Entity entity) {
        if (entity == null) {
            return null;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        return pdc == null ? null : pdc.get(MOB_RUN_ID_KEY, PersistentDataType.STRING);
    }

    public static RaidBossArchetype bossArchetype(Entity entity) {
        if (entity == null) {
            return null;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc == null) {
            return null;
        }
        return RaidBossArchetype.fromId(pdc.get(BOSS_ARCHETYPE_KEY, PersistentDataType.STRING));
    }

    /**
     * Spawns the tier boss at {@link RaidBuildPlan#bossSpawn()} using {@link
     * CreatureSpawnEvent.SpawnReason#CUSTOM}.
     */
    public boolean spawnBossForRun(
            World world, RaidBuildPlan plan, String runId, RaidTier tier, int partySize) {
        return spawnBossForRun(
                world,
                plan,
                runId,
                tier,
                partySize,
                this.bloodMoonMutatorActive,
                this.glassCannonMutatorActive);
    }

    public boolean spawnBossForRun(
            World world,
            RaidBuildPlan plan,
            String runId,
            RaidTier tier,
            int partySize,
            boolean bloodMoon,
            boolean glassCannon) {
        if (world == null
                || plan == null
                || plan.bossSpawn() == null
                || runId == null
                || runId.isBlank()) {
            return false;
        }
        boolean keepFrenzy = this.frenzyMutatorActive;
        purgeOwnedEntities(world);
        this.frenzyMutatorActive = keepFrenzy;
        this.bloodMoonMutatorActive = bloodMoon;
        this.glassCannonMutatorActive = glassCannon;

        RaidTier effectiveTier = tier != null ? tier : RaidTier.TIER_1;
        RaidBossArchetype archetype = RaidBossArchetype.forTier(effectiveTier);
        int effectivePartySize = Math.max(1, partySize);
        double maxHp = RaidDifficultyMath.bossMaxHp(effectiveTier, effectivePartySize);
        double attackDamage =
                RaidDifficultyMath.bossAttackDamage(effectiveTier, effectivePartySize)
                        * (keepFrenzy ? 1.15 : 1.0)
                        * (bloodMoon ? RaidMutator.BLOOD_MOON_ATK_MULTIPLIER : 1.0);

        RaidBossSpawn spawn = plan.bossSpawn();
        Location spawnLoc =
                new Location(world, spawn.centerX(), spawn.centerY(), spawn.centerZ());

        Class<? extends Entity> rawClass = archetype.entityType().getEntityClass();
        if (rawClass == null || !LivingEntity.class.isAssignableFrom(rawClass)) {
            return false;
        }
        @SuppressWarnings("unchecked")
        Class<? extends LivingEntity> entityClass = (Class<? extends LivingEntity>) rawClass;

        this.activeWorld = world;
        this.activeRunId = runId;
        this.activeTier = effectiveTier;
        this.activePartySize = effectivePartySize;
        this.activeArchetype = archetype;
        this.bossSpawnLocation = spawnLoc.clone();
        int stride = Math.max(1, plan.layout().cellStride());
        RaidCell bossCell = plan.bossArenaCell();
        RaidRoomSize bossRoomSize = bossCell != null ? plan.layout().roomSize(bossCell) : null;
        if (bossCell != null && bossRoomSize != null) {
            int ox = RaidCoordinates.slotOriginX(bossCell.floor(), bossCell.x(), stride, plan.layout().floorSeparationX());
            int oz = RaidCoordinates.slotOriginZ(bossCell.z(), stride);
            int roomMinX = ox + Math.max(0, (stride - bossRoomSize.width()) / 2);
            int roomMinZ = oz + Math.max(0, (stride - bossRoomSize.depth()) / 2);
            this.arenaMinX = roomMinX + 1.0;
            this.arenaMaxX = roomMinX + bossRoomSize.width() - 1.0;
            this.arenaMinZ = roomMinZ + 1.0;
            this.arenaMaxZ = roomMinZ + bossRoomSize.depth() - 1.0;
            this.arenaHalfExtent = Math.max(6.0, Math.min(bossRoomSize.width(), bossRoomSize.depth()) * 0.5 - 1.0);
        } else {
            this.arenaHalfExtent = Math.max(8.0, stride * 0.5 - 1.0);
            this.arenaMinX = spawnLoc.getX() - this.arenaHalfExtent;
            this.arenaMaxX = spawnLoc.getX() + this.arenaHalfExtent;
            this.arenaMinZ = spawnLoc.getZ() - this.arenaHalfExtent;
            this.arenaMaxZ = spawnLoc.getZ() + this.arenaHalfExtent;
        }
        this.safeZones = RaidMobService.computeSafeZones(plan.layout(), plan);
        this.activeBossVirtualMaxHp = maxHp;
        this.activeBossPhysicalMaxHp = Math.min(maxHp, RaidMobService.DEFAULT_SPIGOT_MAX_HEALTH);
        this.hpScale = maxHp > this.activeBossPhysicalMaxHp ? (this.activeBossPhysicalMaxHp / maxHp) : 1.0;
        this.bossMaxHp = maxHp;
        this.bossCurrentHp = maxHp;
        this.bossPhase = 1;
        this.bossActive = true;
        this.bossDefeated = false;
        this.pillar66Triggered = false;
        this.pillar33Triggered = false;
        this.phase2Triggered = false;
        this.breakWindowUntilNanos = 0L;
        this.overheatUntilNanos = 0L;
        long spawnNow = System.nanoTime();
        this.lastAbilityNanos = spawnNow;
        this.lastTitanSlamNanos = spawnNow;
        this.lastVoidBlinkNanos = spawnNow;
        this.lastVoidPullNanos = spawnNow;
        // B-275: 新しいボス出現ごとに共通体勢ブリッジを作り直す（config チューニング反映）。
        this.stanceBridge = new RaidBossStanceBridge(safeStanceTuning());
        this.stanceBridge.reset(spawnNow / 1_000_000L);
        this.rewardPaid.set(false);
        this.bossDamageByPlayer.clear();
        this.activePillarUuids.clear();
        this.activePillarRefs.clear();
        this.unloadedPillarUuids.clear();
        this.orphanedPillarUuids.clear();
        this.summonedMinionUuids.clear();
        this.unloadedMinionUuids.clear();
        this.bossTemporarilyUnloaded.set(false);

        acquireArenaChunkTickets(world, plan, spawn, this.arenaHalfExtent);
        try {
            double[] physicalMaxBox = new double[] {maxHp};
            LivingEntity spawned =
                    world.spawn(
                            spawnLoc,
                            entityClass,
                            CreatureSpawnEvent.SpawnReason.CUSTOM,
                            entity -> physicalMaxBox[0] = configureBoss(entity, archetype, runId, maxHp, attackDamage));
            if (spawned == null || !spawned.isValid() || spawned.isDead()) {
                releaseBossChunkTickets(world);
                clearState();
                return false;
            }
            AttributeInstance attr = spawned.getAttribute(Attribute.MAX_HEALTH);
            double physicalMaxHp =
                    (attr != null && Double.isFinite(attr.getValue()) && attr.getValue() > 0.0)
                            ? Math.min(physicalMaxBox[0], attr.getValue())
                            : physicalMaxBox[0];
            this.activeBossVirtualMaxHp = maxHp;
            this.activeBossPhysicalMaxHp = physicalMaxHp;
            this.hpScale = (maxHp > physicalMaxHp && physicalMaxHp > 0.0) ? (physicalMaxHp / maxHp) : 1.0;
            this.bossMaxHp = maxHp;
            this.bossCurrentHp = physicalToVirtualHp(spawned.getHealth());
            this.activeBossUuid = spawned.getUniqueId();
            this.activeBossRef = new WeakReference<>(spawned);
            this.meleeSuppressedUntilWallNanos = 0L;
            publishStanceView(spawnNow);
            scheduleBossModelAttach(spawned, archetype);
            startAiTask();
            return true;
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "Failed spawning raid boss " + archetype.id(), ex);
            releaseBossChunkTickets(world);
            clearState();
            return false;
        }
    }

    static double configureBoss(
            LivingEntity entity,
            RaidBossArchetype archetype,
            String runId,
            double maxHp,
            double attackDamage) {
        Objects.requireNonNull(entity, "entity");
        Objects.requireNonNull(archetype, "archetype");
        Objects.requireNonNull(runId, "runId");

        entity.addScoreboardTag(RAID_MOB_TAG);
        entity.addScoreboardTag(RAID_BOSS_TAG);
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc != null) {
            pdc.set(MOB_RUN_ID_KEY, PersistentDataType.STRING, runId);
            pdc.set(BOSS_ARCHETYPE_KEY, PersistentDataType.STRING, archetype.id());
        }

        entity.customName(Component.text(archetype.displayName(), NamedTextColor.GOLD));
        entity.setCustomNameVisible(true);
        entity.setCanPickupItems(false);
        // B-230 G7-M40-06: persistent only while the run is active (purge/shutdown removes the
        // entity and releases tickets; a mismatched-run load after restart is swept on load).
        // Chunk tickets alone are not relied upon, so a transient unload cannot silently
        // despawn the boss.
        entity.setPersistent(true);
        entity.setRemoveWhenFarAway(false);

        if (archetype.immuneToZombification() && entity instanceof PiglinAbstract piglin) {
            piglin.setImmuneToZombification(true);
        }
        if (archetype.preventSunburn() && entity instanceof AbstractSkeleton skeleton) {
            skeleton.setShouldBurnInDay(false);
        }
        if (entity instanceof Mob mob) {
            mob.setLootTable(null);
            mob.clearActivePotionEffects();
        }

        double physicalMaxHp = RaidMobService.applyClampedMaxHealth(entity, maxHp);

        AttributeInstance atkAttr = entity.getAttribute(Attribute.ATTACK_DAMAGE);
        if (atkAttr != null) {
            atkAttr.setBaseValue(attackDamage);
        }
        AttributeInstance kbAttr = entity.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
        if (kbAttr != null) {
            kbAttr.setBaseValue(0.85);
        }

        EntityEquipment eq = entity.getEquipment();
        if (eq != null) {
            eq.clear();
            eq.setHelmet(archetype.helmet() != null ? new ItemStack(archetype.helmet()) : null);
            eq.setChestplate(
                    archetype.chestplate() != null ? new ItemStack(archetype.chestplate()) : null);
            eq.setLeggings(
                    archetype.leggings() != null ? new ItemStack(archetype.leggings()) : null);
            eq.setBoots(archetype.boots() != null ? new ItemStack(archetype.boots()) : null);
            eq.setItemInMainHand(RaidMobService.buildMainHandWeapon(archetype.mainHand()));
            eq.setItemInOffHand(null);
            eq.setHelmetDropChance(0.0f);
            eq.setChestplateDropChance(0.0f);
            eq.setLeggingsDropChance(0.0f);
            eq.setBootsDropChance(0.0f);
            eq.setItemInMainHandDropChance(0.0f);
            eq.setItemInOffHandDropChance(0.0f);
        }
        return physicalMaxHp;
    }

    /** Idempotently purges owned boss, pillar, and boss-summoned entities in {@code world}. */
    public int purgeOwnedEntities(World world) {
        stopAiTask();
        cancelActiveTelegraph();
        String runIdToClear = this.activeRunId;
        if (runIdToClear != null && !runIdToClear.isBlank()) {
            RaidGroundAoE.clearRun(runIdToClear);
            RaidBossFx.clearRun(runIdToClear);
        }
        UUID trackedBossId = this.activeBossUuid;
        if (trackedBossId != null) {
            modelBridge().detach(trackedBossId);
        }
        World targetWorld = resolveWorld(world);
        Set<UUID> trackedMinions = Set.copyOf(summonedMinionUuids);
        int removed = despawnTrackedMinions(targetWorld);
        if (targetWorld != null) {
            List<Entity> entities = targetWorld.getEntities();
            if (entities != null && !entities.isEmpty()) {
                for (Entity entity : List.copyOf(entities)) {
                    if (entity == null) {
                        continue;
                    }
                    if (isOwnedBossEntity(entity)
                            || trackedMinions.contains(entity.getUniqueId())
                            || RaidGroundAoE.isTelegraphDisplay(entity)
                            || RaidBossFx.isVfxDisplay(entity)) {
                        if (isOwnedBoss(entity) && !Objects.equals(entity.getUniqueId(), trackedBossId)) {
                            modelBridge().detach(entity.getUniqueId());
                        }
                        entity.remove();
                        removed++;
                    }
                }
            }
            releaseBossChunkTickets(targetWorld);
        } else {
            bossTicketedChunks.clear();
        }
        clearState();
        return removed;
    }

    public int ticketedChunkCount() {
        return bossTicketedChunks.size();
    }

    public void shutdown(World world) {
        purgeOwnedEntities(world);
        RaidGroundAoE.clearAll();
        RaidBossFx.clearAll();
    }

    // ------------------------------------------------------------------ Pure-Java Helpers & Queries

    public boolean isBossActive() {
        return bossActive && !bossDefeated;
    }

    public boolean isBossDefeated() {
        return bossDefeated;
    }

    public String bossDisplayName() {
        RaidBossArchetype arch = activeArchetype;
        return arch == null ? "" : arch.displayName();
    }

    public double bossHp() {
        return activeBossHp();
    }

    public double bossMaxHp() {
        return activeBossMaxHp();
    }

    public double activeBossHp() {
        if (bossActive && !bossDefeated) {
            UUID id = activeBossUuid;
            if (id != null && Bukkit.getServer() != null) {
                try {
                    Entity e = Bukkit.getEntity(id);
                    if (e instanceof LivingEntity living) {
                        if (!living.isValid() || living.isDead()) {
                            return 0.0;
                        }
                        return physicalToVirtualHp(living.getHealth());
                    }
                } catch (RuntimeException ignored) {
                    // Fallback to cached virtual HP if server mock lacks getEntity
                }
            }
        }
        return bossCurrentHp;
    }

    public double activeBossMaxHp() {
        return activeBossVirtualMaxHp > 0.0 ? activeBossVirtualMaxHp : bossMaxHp;
    }

    double activeBossPhysicalMaxHp() {
        return activeBossPhysicalMaxHp;
    }

    double hpScale() {
        return hpScale;
    }

    public int bossPhase() {
        return bossPhase;
    }

    public int activePillarCount() {
        reconcilePillars();
        return activePillarUuids.size();
    }

    /** Tracked pillars including temporarily unloaded (saved, will reload) ones. */
    int trackedPillarCount() {
        reconcilePillars();
        return activePillarUuids.size() + unloadedPillarUuids.size();
    }

    boolean isPillarTemporarilyUnloaded(UUID pillarUuid) {
        return pillarUuid != null && unloadedPillarUuids.contains(pillarUuid);
    }

    boolean isPillarOrphaned(UUID pillarUuid) {
        return pillarUuid != null && orphanedPillarUuids.contains(pillarUuid);
    }

    private boolean hasTrackedPillars() {
        return !activePillarUuids.isEmpty() || !unloadedPillarUuids.isEmpty();
    }

    private void registerPillar(UUID pillarUuid, LivingEntity entity) {
        if (pillarUuid == null) {
            return;
        }
        activePillarUuids.add(pillarUuid);
        unloadedPillarUuids.remove(pillarUuid);
        if (entity != null) {
            activePillarRefs.put(pillarUuid, new WeakReference<>(entity));
        }
    }

    private boolean untrackPillar(UUID pillarUuid) {
        if (pillarUuid == null) {
            return false;
        }
        boolean removed = activePillarUuids.remove(pillarUuid);
        removed |= unloadedPillarUuids.remove(pillarUuid);
        removed |= orphanedPillarUuids.remove(pillarUuid);
        removed |= activePillarRefs.remove(pillarUuid) != null;
        return removed;
    }

    private static Entity safeGetEntity(UUID id) {
        if (id == null || Bukkit.getServer() == null) {
            return null;
        }
        try {
            return Bukkit.getEntity(id);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isLiveInstance(Entity entity, UUID expectedId) {
        if (!(entity instanceof LivingEntity living) || living.isDead() || !living.isValid()) {
            return false;
        }
        try {
            return expectedId == null || expectedId.equals(living.getUniqueId());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Self-repair sweep (B-230 G7-M40-06): a tracked, loaded pillar that is neither resolvable
     * via the server nor alive through its weak reference, and is not marked temporarily
     * unloaded, has definitively disappeared without a death event. Untrack it so the 50%
     * damage reduction is released (no break window). Temporarily unloaded pillars are kept:
     * they persist in the saved chunk and re-register on {@code EntitiesLoadEvent}.
     */
    void reconcilePillars() {
        if (activePillarUuids.isEmpty()) {
            return;
        }
        for (UUID pillarId : List.copyOf(activePillarUuids)) {
            if (unloadedPillarUuids.contains(pillarId)) {
                continue;
            }
            Entity loaded = safeGetEntity(pillarId);
            if (isLiveInstance(loaded, pillarId)) {
                if (loaded instanceof LivingEntity living) {
                    activePillarRefs.put(pillarId, new WeakReference<>(living));
                }
                continue;
            }
            WeakReference<LivingEntity> ref = activePillarRefs.get(pillarId);
            LivingEntity cached = ref != null ? ref.get() : null;
            if (isLiveInstance(cached, pillarId)) {
                continue;
            }
            untrackPillar(pillarId);
        }
    }

    /** Non-death confirmed disappearance: release the 50% reduction without a break window. */
    void onPillarDisappeared(UUID pillarUuid) {
        untrackPillar(pillarUuid);
    }

    public double currentDamageMultiplier() {
        return currentDamageMultiplier(System.nanoTime());
    }

    double currentDamageMultiplier(long nowNanos) {
        reconcilePillars();
        if (activeArchetype == RaidBossArchetype.ARCH_LICH) {
            if (hasTrackedPillars()) {
                return 0.50;
            }
            if (nowNanos < breakWindowUntilNanos) {
                return 1.35;
            }
        }
        if (activeArchetype == RaidBossArchetype.FORGE_TITAN && nowNanos < overheatUntilNanos) {
            return 1.40;
        }
        if (activeArchetype == RaidBossArchetype.VOID_SOVEREIGN) {
            if (hasTrackedPillars()) {
                return 0.50;
            }
            if (nowNanos < breakWindowUntilNanos) {
                return 1.45;
            }
        }
        return 1.0;
    }

    // ------------------------------------------------------------------ B-275 Boss Stance (common gauge + archetype deepening)

    private BossStanceTuning safeStanceTuning() {
        try {
            BossStanceTuning tuning = config != null ? config.stanceTuning() : null;
            return tuning != null ? tuning : BossStanceTuning.defaults();
        } catch (RuntimeException ignored) {
            return BossStanceTuning.defaults();
        }
    }

    private RaidBossStanceBridge stanceBridge() {
        RaidBossStanceBridge bridge = this.stanceBridge;
        if (bridge == null) {
            bridge = new RaidBossStanceBridge(safeStanceTuning());
            this.stanceBridge = bridge;
        }
        return bridge;
    }

    private static long stanceMonoMs(long nowNanos) {
        return nowNanos / 1_000_000L;
    }

    /**
     * 既存ブレイク窓／過熱中か（B-275 §2.3）。{@link #currentDamageMultiplier(long)} と同じ
     * 境界で判定する。封印中（柱あり）の 0.50 倍期間は既存ブレイク窓ではないため対象外。
     */
    private boolean isExistingBreakWindowActive(long nowNanos) {
        RaidBossArchetype arch = activeArchetype;
        if (arch == RaidBossArchetype.ARCH_LICH) {
            return nowNanos < breakWindowUntilNanos;
        }
        if (arch == RaidBossArchetype.FORGE_TITAN) {
            return nowNanos < breakWindowUntilNanos || nowNanos < overheatUntilNanos;
        }
        if (arch == RaidBossArchetype.VOID_SOVEREIGN) {
            return nowNanos < breakWindowUntilNanos;
        }
        return false;
    }

    /**
     * 既存ブレイク窓／ウォーデンのシールドブレイク窓を共通トラッカーの外部凍結へ同期する。
     * 凍結中は共通蓄積が止まり、部位破壊（柱破壊）のみゲージへ加算される（コア追補）。
     */
    private void syncStanceExternalWindow(long nowNanos) {
        long monoMs = stanceMonoMs(nowNanos);
        boolean external = isExistingBreakWindowActive(nowNanos);
        if (!external
                && activeArchetype == RaidBossArchetype.IRON_WARDEN
                && stanceBridge().wardenShield().isShieldBreakActive(monoMs)) {
            external = true;
        }
        stanceBridge().setExternalBreakWindow(external, monoMs);
    }

    /** 現在の体勢ビューをレジストリへ公開する（ボス・ブリッジが揃う場合のみ）。 */
    private void publishStanceView(long nowNanos) {
        UUID bossId = activeBossUuid;
        RaidBossArchetype arch = activeArchetype;
        if (bossId == null || arch == null) {
            return;
        }
        BossStanceRegistry.publish(
                bossId,
                stanceBridge()
                        .snapshot(
                                arch.bossId(),
                                arch.weakness(),
                                stanceMonoMs(nowNanos),
                                nowNanos));
    }

    /**
     * 蓄積結果の後処理。どの蓄積でもビューを公開し、崩し開始時は既存通知ヘルパで知らせる
     * （新規 actionbar 直書きはしない）。
     *
     * <p>進行中テレグラフは取消せずそのまま解決させる（B-275 §2.2「進行中テレグラフは
     * そのまま解決」）。スタン演出はテレグラフのクリップを上書きしないよう、テレグラフが
     *無いときだけ再生する。新規攻撃スケジュールの停止は {@code tickBossStep} 側で行う。</p>
     */
    private void handleStanceGainResult(GainResult result, long nowNanos) {
        publishStanceView(nowNanos);
        if (result == null || !result.breakStarted()) {
            return;
        }
        if (activeTelegraph == null) {
            LivingEntity boss = resolveActiveBossEntity();
            RaidBossArchetype arch = activeArchetype;
            if (boss != null && arch != null) {
                playAbilityClip(boss, arch, RaidBossArchetype.CLIP_STUN, false);
            }
        }
        World world = activeWorld;
        if (world != null) {
            notifyArenaPlayers(world, "体勢崩し！3秒間 被ダメ1.5倍！", NamedTextColor.GOLD);
        }
    }

    /**
     * B-275 §3.3-8: ジャスト回避シグナル入口。攻撃元がアクティブボスと一致したときのみ
     * 共通ゲージへ +12（既定）を蓄積する。プレイヤー側 dedup は発火側の責務。
     */
    public void onBossStanceJustDodge(UUID playerId, UUID sourceEntityId) {
        applyStanceSignal(sourceEntityId, true);
    }

    /** B-275 §3.3-5: カウンターシグナル入口。攻撃元一致時のみ +12（既定）を蓄積する。 */
    public void onBossStanceCounter(UUID playerId, UUID sourceEntityId) {
        applyStanceSignal(sourceEntityId, false);
    }

    private void applyStanceSignal(UUID sourceEntityId, boolean justDodge) {
        if (sourceEntityId == null
                || activeBossUuid == null
                || !sourceEntityId.equals(activeBossUuid)
                || !isBossActive()) {
            return;
        }
        long nowNanos = System.nanoTime();
        syncStanceExternalWindow(nowNanos);
        long monoMs = stanceMonoMs(nowNanos);
        GainResult result =
                justDodge
                        ? stanceBridge().applyJustDodge(monoMs)
                        : stanceBridge().applyCounter(monoMs);
        handleStanceGainResult(result, nowNanos);
    }

    /**
     * MONITOR の確定ヒットに対する体勢蓄積と固有深化（B-275 §2.2・§2.5・§3.3-7）。
     * アーク・リッチの詠唱中断 → ウォーデンのシールド進行 → 共通蓄積の順に 1 回だけ処理する。
     *
     * <p>攻撃者の帰属は記録（貢献度ダメージ）と同一の {@link #resolvePlayerAttackerUuid}
     * 方針に従う（直接攻撃は本人、投射物・テイム済みペット・召喚体は帰属オーナーのプレイヤー、
     * 帰属不能な攻撃は蓄積しない）。ウォーデンのシールド進行を共通蓄積より先に判定し、
     * シールドブレイク開始時は共通トラッカーを凍結してから蓄積するため、同一ヒットで
     * 共通崩しとシールドブレイクが同時発動することはない。逆に共通崩し中はシールド進行
     * 自体をスキップし、双方向で重複を防ぐ。</p>
     */
    private void handleBossStanceHit(
            Entity victim, Entity damager, UUID attackerUuid, double effectiveDamage) {
        RaidBossArchetype arch = activeArchetype;
        if (arch == null) {
            return;
        }
        long nowNanos = System.nanoTime();
        long monoMs = stanceMonoMs(nowNanos);
        RaidBossStanceBridge bridge = stanceBridge();
        syncStanceExternalWindow(nowNanos);
        BossElement element = BossHitContext.current();
        BossElement weakness = arch.weakness();
        boolean weaknessHit = weakness != null && element == weakness;

        if (arch == RaidBossArchetype.ARCH_LICH && isArchLichCastActive()) {
            if (bridge.lichCast().addDamage(effectiveDamage)) {
                cancelActiveTelegraph();
                if (activeWorld != null) {
                    notifyArenaPlayers(
                            activeWorld, "呪縛詠唱を中断！", NamedTextColor.LIGHT_PURPLE);
                }
            }
        }

        // ウォーデン: シールド進行を共通蓄積より先に判定する。共通崩し中は進行させず、
        // シールドブレイクが始まったら凍結して同一ヒットの共通蓄積・共通崩しを防ぐ。
        if (arch == RaidBossArchetype.IRON_WARDEN
                && bridge.wardenShield().isStanceActive(monoMs)
                && !bridge.isBroken(monoMs)) {
            handleWardenShieldHit(victim, damager, attackerUuid, weaknessHit, monoMs, nowNanos);
        }

        double hitMultiplier = 1.0;
        if (arch == RaidBossArchetype.VOID_SOVEREIGN && weaknessHit) {
            hitMultiplier = bridge.voidPunish().multiplierForHit(true, monoMs);
        }
        GainResult result = bridge.applyHit(weaknessHit, hitMultiplier, monoMs);
        handleStanceGainResult(result, nowNanos);
    }

    private boolean isArchLichCastActive() {
        ActiveTelegraph current = this.activeTelegraph;
        return current != null
                && !current.finished.get()
                && RaidBossArchetype.CLIP_CAST.equals(current.clip);
    }

    /** ウォーデンの鉄壁シールド進行。弱点ヒットを優先し、両条件でも +40 のみ加算する。 */
    private void handleWardenShieldHit(
            Entity victim,
            Entity damager,
            UUID attackerUuid,
            boolean weaknessHit,
            long monoMs,
            long nowNanos) {
        boolean front;
        if (weaknessHit) {
            // 弱点判定は位置に依らず +40。正面フラグは弱点側で消費されない。
            front = true;
        } else {
            Boolean resolvedFront = resolveWardenFront(victim, damager, attackerUuid);
            if (resolvedFront == null) {
                return;
            }
            front = resolvedFront;
        }
        var shieldResult = stanceBridge().wardenShield().onHit(front, weaknessHit, monoMs);
        if (shieldResult.shieldBreakStarted()) {
            // 共通蓄積より先に凍結する（呼び出し側の applyHit はこの凍結でブロックされる）。
            syncStanceExternalWindow(nowNanos);
            publishStanceView(nowNanos);
            if (activeTelegraph == null) {
                LivingEntity boss =
                        victim instanceof LivingEntity living ? living : resolveActiveBossEntity();
                RaidBossArchetype arch = activeArchetype;
                if (boss != null && arch != null) {
                    playAbilityClip(boss, arch, RaidBossArchetype.CLIP_STUN, false);
                }
            }
            if (activeWorld != null) {
                notifyArenaPlayers(
                        activeWorld,
                        "鉄壁シールドブレイク！2秒間 被ダメ1.5倍！",
                        NamedTextColor.GOLD);
            }
        }
    }

    /**
     * ボスの水平向きと攻撃者方向から正面ヒットかを判定する。判定不能な場合は {@code null}。
     */
    private Boolean resolveWardenFront(Entity victim, Entity damager, UUID attackerUuid) {
        if (victim == null || damager == null || attackerUuid == null) {
            return null;
        }
        try {
            Location bossLoc = victim.getLocation();
            Location attackerLoc = resolveAttackerLocation(damager, attackerUuid);
            if (bossLoc == null
                    || attackerLoc == null
                    || !Objects.equals(bossLoc.getWorld(), attackerLoc.getWorld())) {
                return null;
            }
            Vector dir = bossLoc.getDirection();
            if (dir == null) {
                return null;
            }
            return RaidWardenGeometry.isFrontHit(
                    dir.getX(),
                    dir.getZ(),
                    attackerLoc.getX() - bossLoc.getX(),
                    attackerLoc.getZ() - bossLoc.getZ());
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Records damage dealt by a player for contributor accounting. */
    public void recordPlayerDamage(UUID playerId, double damage) {
        if (playerId == null || !Double.isFinite(damage) || damage <= 0.0) {
            return;
        }
        bossDamageByPlayer.merge(playerId, damage, Double::sum);
    }

    public double playerDamage(UUID playerId) {
        return playerId == null ? 0.0 : bossDamageByPlayer.getOrDefault(playerId, 0.0);
    }

    /**
     * Returns player UUIDs whose cumulative boss damage is at least 1.0% of {@link #bossMaxHp()},
     * sorted by descending damage.
     */
    public List<UUID> eligibleContributors() {
        double threshold = Math.max(1.0, bossMaxHp * MIN_CONTRIBUTION_RATIO);
        List<Map.Entry<UUID, Double>> eligible = new ArrayList<>();
        for (Map.Entry<UUID, Double> entry : bossDamageByPlayer.entrySet()) {
            if (entry.getValue() != null && entry.getValue() >= threshold) {
                eligible.add(entry);
            }
        }
        eligible.sort(
                Comparator.<Map.Entry<UUID, Double>>comparingDouble(Map.Entry::getValue)
                        .reversed()
                        .thenComparing(entry -> entry.getKey().toString()));
        List<UUID> out = new ArrayList<>(eligible.size());
        for (Map.Entry<UUID, Double> entry : eligible) {
            out.add(entry.getKey());
        }
        return List.copyOf(out);
    }

    boolean isInsideArena(Location loc) {
        Location center = bossSpawnLocation;
        if (loc == null || center == null) {
            return false;
        }
        if (loc.getWorld() != null
                && center.getWorld() != null
                && !loc.getWorld().equals(center.getWorld())) {
            return false;
        }
        double dy = Math.abs(loc.getY() - center.getY());
        if (dy > 7.0) {
            return false;
        }
        if (Double.isFinite(arenaMinX) && Double.isFinite(arenaMaxX)
                && Double.isFinite(arenaMinZ) && Double.isFinite(arenaMaxZ)) {
            if (loc.getX() < arenaMinX || loc.getX() > arenaMaxX
                    || loc.getZ() < arenaMinZ || loc.getZ() > arenaMaxZ) {
                return false;
            }
        } else {
            double dx = Math.abs(loc.getX() - center.getX());
            double dz = Math.abs(loc.getZ() - center.getZ());
            if (dx > arenaHalfExtent || dz > arenaHalfExtent) {
                return false;
            }
        }
        for (int i = 0; i < safeZones.size(); i++) {
            if (safeZones.get(i).contains(loc)) {
                return false;
            }
        }
        return true;
    }

    boolean isSafeBossPlacement(World world, Location loc) {
        if (!isInsideArena(loc)) {
            return false;
        }
        if (Double.isFinite(arenaMinX) && Double.isFinite(arenaMaxX)
                && Double.isFinite(arenaMinZ) && Double.isFinite(arenaMaxZ)) {
            double inset = 0.6;
            if (loc.getX() < arenaMinX + inset || loc.getX() > arenaMaxX - inset
                    || loc.getZ() < arenaMinZ + inset || loc.getZ() > arenaMaxZ - inset) {
                return false;
            }
        }
        if (world != null) {
            try {
                int bx = loc.getBlockX();
                int by = loc.getBlockY();
                int bz = loc.getBlockZ();
                var floor = world.getBlockAt(bx, by - 1, bz);
                var feet = world.getBlockAt(bx, by, bz);
                var body = world.getBlockAt(bx, by + 1, bz);
                var head = world.getBlockAt(bx, by + 2, bz);
                if (feet != null && body != null && head != null && floor != null) {
                    if (!feet.isPassable() || !body.isPassable() || !head.isPassable() || floor.isPassable()) {
                        return false;
                    }
                }
            } catch (RuntimeException ignored) {
                // Headless mock world safety
            }
        }
        return true;
    }

    /** Evaluates state transitions and returns whether a new mechanic action should execute. */
    void tickBossStep(LivingEntity boss, long nowNanos) {
        tickBossStep(boss, nowNanos, false);
    }

    private void tickBossStep(LivingEntity boss, long nowNanos, boolean fromAiScheduler) {
        if (boss == null || !boss.isValid() || boss.isDead() || !bossActive) {
            cancelActiveTelegraph();
            if (bossActive && !bossDefeated && (boss == null || !boss.isValid() || boss.isDead())) {
                UUID vanishedId = boss != null ? boss.getUniqueId() : activeBossUuid;
                if (vanishedId != null) {
                    modelBridge().detach(vanishedId);
                }
            }
            return;
        }
        this.bossCurrentHp = physicalToVirtualHp(boss.getHealth());
        reconcilePillars();

        // B-275: 体勢の外部凍結同期・ウォーデン鉄壁周期・ビュー公開を毎 tick 行う
        // （テレグラフ進行中でも周期と公開は維持する）。
        if (activeArchetype == RaidBossArchetype.IRON_WARDEN) {
            // 被ダメ経路が先に refresh して構えが始まっていても通知を取りこぼさないよう、
            // TickResult ではなく未消費フラグを消費して警告する。
            stanceBridge().wardenShield().tick(stanceMonoMs(nowNanos));
            if (stanceBridge().wardenShield().consumeStanceStartNotice()) {
                World wardenWorld = boss.getWorld();
                if (wardenWorld != null) {
                    notifyArenaTelegraphWarning(
                            wardenWorld, "⚠ 鉄壁構え！背面か雷属性でシールドを崩せ！");
                }
            }
        }
        syncStanceExternalWindow(nowNanos);
        publishStanceView(nowNanos);

        Location bossLoc = boss.getLocation();
        Location home = bossSpawnLocation;
        if (home != null && !isInsideArena(bossLoc)) {
            cancelActiveTelegraph();
            if (boss instanceof Mob mob) {
                mob.setTarget(null);
            }
            modelBridge().snap(boss);
            boss.teleport(home);
            modelBridge().resync(boss);
            return;
        }
        if (boss instanceof Mob mob) {
            LivingEntity target = mob.getTarget();
            if (target != null
                    && (!isInsideArena(target.getLocation())
                            || (target instanceof Player tp
                                    && ((downedService != null && downedService.isDowned(tp.getUniqueId()))
                                            || (smokeStealthPredicate != null
                                                    && smokeStealthPredicate.test(tp.getUniqueId())))))) {
                mob.setTarget(null);
            }
        }
        enforceSummonedMinionsInArena(home);

        // Advance or resolve any in-flight heavy telegraph (strictly 1 active telegraph per boss).
        // When the 2-tick live telegraphTask is driving progress (schedulerDriven=true, or live
        // aiTask while telegraphTask is scheduled), tickBossStep must never mutate progress or
        // trigger early wall-clock completion.
        ActiveTelegraph current = this.activeTelegraph;
        if (current != null) {
            if (current.finished.get()) {
                this.activeTelegraph = null;
            } else if (current.schedulerDriven || (fromAiScheduler && this.telegraphTask != null)) {
                return;
            } else if (nowNanos >= current.impactAtNanos) {
                completeTelegraph(current, boss, nowNanos);
                if (nowNanos - current.impactAtNanos < 1_000_000_000L) {
                    return;
                }
            } else {
                long span = Math.max(1L, current.impactAtNanos - current.startNanos);
                double progress =
                        Math.max(0.0, Math.min(1.0, (double) (nowNanos - current.startNanos) / span));
                current.aoe.updateProgress(progress);
                current.onWindupProgress.accept(progress);
                return;
            }
        }

        double hpRatio = bossMaxHp > 0.0 ? (bossCurrentHp / bossMaxHp) : 1.0;
        RaidBossArchetype arch = activeArchetype;
        World world = boss.getWorld();
        if (arch == null || world == null) {
            return;
        }

        // B-275: 共通崩し中は新規のボス攻撃スケジュールを停止する
        // （進行中テレグラフ・柱 reconcile・HP 更新は上記で維持済み）。
        if (stanceBridge().isBroken(stanceMonoMs(nowNanos))) {
            return;
        }

        switch (arch) {
            case IRON_WARDEN -> tickWarden(world, boss, bossLoc, nowNanos);
            case ARCH_LICH -> tickArchLich(world, boss, bossLoc, hpRatio, nowNanos);
            case FORGE_TITAN -> tickForgeTitan(world, boss, bossLoc, hpRatio, nowNanos);
            case VOID_SOVEREIGN -> tickVoidSovereign(world, boss, bossLoc, hpRatio, nowNanos);
        }
    }

    boolean hasActiveTelegraph() {
        ActiveTelegraph current = this.activeTelegraph;
        return current != null && !current.finished.get();
    }

    ActiveTelegraph activeTelegraph() {
        return this.activeTelegraph;
    }

    int resolveWindupTicks(boolean fastSkill) {
        return RaidBossTelegraphMath.resolveWindupTicks(
                this.config, this.activeTier, fastSkill, this.frenzyMutatorActive);
    }

    void onPillarDestroyed(UUID pillarUuid, long nowNanos) {
        if (pillarUuid == null) {
            return;
        }
        boolean removed = untrackPillar(pillarUuid);
        if (removed && !hasTrackedPillars() && isBossActive()) {
            cancelActiveTelegraph();
            boolean isVoid = activeArchetype == RaidBossArchetype.VOID_SOVEREIGN;
            breakWindowUntilNanos = nowNanos + (isVoid ? VOID_BREAK_WINDOW_NANOS : BREAK_WINDOW_NANOS);
            LivingEntity activeBoss = resolveActiveBossEntity();
            if (activeBoss != null && activeArchetype != null) {
                playAbilityClip(activeBoss, activeArchetype, RaidBossArchetype.CLIP_STUN, false);
            }
            World w = activeWorld;
            if (w != null) {
                notifyArenaPlayers(
                        w,
                        isVoid
                                ? "深淵水晶柱を破壊！5秒間ボスへのダメージ +45%！"
                                : "封印柱を破壊！4秒間ボスへのダメージ +35%！",
                        isVoid ? NamedTextColor.LIGHT_PURPLE : NamedTextColor.GREEN);
            }
            // B-275 §2.3: 既存窓が開く瞬間に部位破壊 +25 をゲージへ加算する。
            // 凍結中はコア追補により加算のみ行い崩しは発動しない（解除後の初回有効打で遅延発動）。
            syncStanceExternalWindow(nowNanos);
            GainResult partBreakResult =
                    stanceBridge().applyPartBreak(stanceMonoMs(nowNanos));
            handleStanceGainResult(partBreakResult, nowNanos);
        }
    }

    private void tickWarden(World world, LivingEntity boss, Location bossLoc, long nowNanos) {
        if (bossLoc == null || nowNanos - lastAbilityNanos < WARDEN_SLAM_COOLDOWN_NANOS) {
            return;
        }
        List<Player> targets = arenaPlayersNear(world, bossLoc, WARDEN_SLAM_RADIUS);
        if (targets.isEmpty()) {
            return;
        }
        lastAbilityNanos = nowNanos;
        int windupTicks = resolveWindupTicks(false);
        String runId = this.activeRunId;
        Player primary = nearestPlayer(targets, bossLoc);
        Location anchor = snapToArenaGround(bossLoc);
        RaidGroundAoE.Handle aoe =
                RaidGroundAoE.spawnCircle(world, runId, anchor, WARDEN_SLAM_RADIUS);
        notifyArenaTelegraphWarning(
                world, "⚠ アイアン・ウォーデンが衝撃波を溜めている！赤い範囲から退避せよ！");
        startTelegraph(
                boss,
                RaidBossArchetype.IRON_WARDEN,
                RaidBossArchetype.CLIP_SLAM,
                windupTicks,
                nowNanos,
                primary != null ? primary.getLocation() : null,
                aoe,
                progress -> RaidBossFx.wardenShockwaveWindup(world, anchor, WARDEN_SLAM_RADIUS, progress),
                liveBoss -> {
                    double slamDamage = Math.max(4.0, effectiveBossAttackDamage() * 0.7);
                    RaidBossFx.wardenShockwaveImpact(
                            plugin, world, runId, anchor, WARDEN_SLAM_RADIUS);
                    List<Player> hitTargets = arenaPlayersInside(world, aoe);
                    suppressingAbilityDamageClip = true;
                    try {
                        for (Player target : hitTargets) {
                            target.damage(slamDamage, liveBoss);
                            Location tLoc = target.getLocation();
                            if (tLoc != null) {
                                Vector push =
                                        tLoc.toVector()
                                                .subtract(anchor.toVector())
                                                .setY(0)
                                                .normalize();
                                if (Double.isFinite(push.getX()) && Double.isFinite(push.getZ())) {
                                    target.setVelocity(push.multiply(0.65).setY(0.32));
                                }
                            }
                            RaidActionBarCompat.show("FuguRaid", target,
                                    Component.text(
                                            "⚠ アイアン・ウォーデンの衝撃波！",
                                            NamedTextColor.YELLOW,
                                            TextDecoration.BOLD));
                        }
                    } finally {
                        suppressingAbilityDamageClip = false;
                    }
                });
    }

    private void tickArchLich(
            World world, LivingEntity boss, Location bossLoc, double hpRatio, long nowNanos) {
        if (!pillar66Triggered && hpRatio <= 0.66 && !hasTrackedPillars()) {
            pillar66Triggered = true;
            lastAbilityNanos = nowNanos;
            spawnPillars(world, bossLoc);
            playAbilityClip(boss, RaidBossArchetype.ARCH_LICH, RaidBossArchetype.CLIP_SUMMON, false);
            return;
        } else if (!pillar33Triggered && hpRatio <= 0.33 && !hasTrackedPillars()) {
            pillar33Triggered = true;
            lastAbilityNanos = nowNanos;
            spawnPillars(world, bossLoc);
            playAbilityClip(boss, RaidBossArchetype.ARCH_LICH, RaidBossArchetype.CLIP_SUMMON, false);
            return;
        }
        if (bossLoc != null && !activePillarUuids.isEmpty()) {
            RaidBossFx.archLichPillarTether(world, bossLoc, activePillarLocations());
        }
        if (bossLoc == null || nowNanos - lastAbilityNanos < LICH_CURSE_COOLDOWN_NANOS) {
            return;
        }
        List<Player> targets = arenaPlayersNear(world, bossLoc, LICH_CURSE_RADIUS);
        if (targets.isEmpty()) {
            return;
        }
        lastAbilityNanos = nowNanos;
        int windupTicks = resolveWindupTicks(false);
        String runId = this.activeRunId;
        Player primary = nearestPlayer(targets, bossLoc);
        Location anchor = snapToArenaGround(bossLoc);
        RaidGroundAoE.Handle aoe =
                RaidGroundAoE.spawnCircle(world, runId, anchor, LICH_CURSE_RADIUS);
        notifyArenaTelegraphWarning(
                world, "⚠ アーク・リッチの呪縛詠唱！赤い範囲から退避せよ！");
        startTelegraph(
                boss,
                RaidBossArchetype.ARCH_LICH,
                RaidBossArchetype.CLIP_CAST,
                windupTicks,
                nowNanos,
                primary != null ? primary.getLocation() : null,
                aoe,
                progress ->
                        RaidBossFx.archLichCurseWindup(
                                world, anchor, LICH_CURSE_RADIUS, progress, activePillarLocations()),
                liveBoss -> {
                    double curseDamage = Math.max(4.5, effectiveBossAttackDamage() * 0.60);
                    RaidBossFx.archLichCurseImpact(
                            plugin, world, runId, anchor, LICH_CURSE_RADIUS);
                    List<Player> hitTargets = arenaPlayersInside(world, aoe);
                    suppressingAbilityDamageClip = true;
                    try {
                        for (Player target : hitTargets) {
                            target.damage(curseDamage, liveBoss);
                            try {
                                target.addPotionEffect(
                                        new PotionEffect(PotionEffectType.SLOWNESS, 50, 0, true, true));
                                target.addPotionEffect(
                                        new PotionEffect(PotionEffectType.WEAKNESS, 50, 0, true, true));
                            } catch (RuntimeException ignored) {
                                // Safe in test doubles
                            }
                            RaidActionBarCompat.show("FuguRaid", target,
                                    Component.text(
                                            "⚠ アーク・リッチの呪縛爆発！",
                                            NamedTextColor.LIGHT_PURPLE,
                                            TextDecoration.BOLD));
                        }
                    } finally {
                        suppressingAbilityDamageClip = false;
                    }
                });
    }

    private void tickForgeTitan(
            World world, LivingEntity boss, Location bossLoc, double hpRatio, long nowNanos) {
        if (!phase2Triggered && hpRatio <= 0.50) {
            phase2Triggered = true;
            bossPhase = 2;
            overheatUntilNanos = nowNanos + OVERHEAT_WINDOW_NANOS;
            lastAbilityNanos = nowNanos;
            lastTitanSlamNanos = nowNanos;
            playAbilityClip(boss, RaidBossArchetype.FORGE_TITAN, RaidBossArchetype.CLIP_OVERHEAT, false);
            AttributeInstance atkAttr = boss.getAttribute(Attribute.ATTACK_DAMAGE);
            if (atkAttr != null) {
                atkAttr.setBaseValue(atkAttr.getBaseValue() * 1.15);
            }
            spawnPhase2Minions(world, bossLoc);
            if (bossLoc != null) {
                RaidBossFx.forgeTitanOverheatImpact(
                        plugin, world, activeRunId, bossLoc, TITAN_OVERHEAT_RADIUS);
            }
            notifyArenaPlayers(
                    world,
                    "フォージ・タイタン Phase 2！炉心過熱（4秒間被ダメ1.4倍）！",
                    NamedTextColor.GOLD);
            return;
        }
        if (bossLoc == null) {
            return;
        }
        // Phase 2 Overheat Burst (r=8.5, T3 windup 22t) takes priority when off cooldown.
        if (bossPhase >= 2 && nowNanos - lastAbilityNanos >= TITAN_OVERHEAT_COOLDOWN_NANOS) {
            List<Player> targets = arenaPlayersNear(world, bossLoc, 9.0);
            if (!targets.isEmpty()) {
                int windupTicks = resolveWindupTicks(false);
                lastAbilityNanos = nowNanos;
                // B-230: overheat is granted only on actual impact (see onImpact below), never
                // during the windup and not at all if the telegraph is cancelled.
                String runId = this.activeRunId;
                Player primary = nearestPlayer(targets, bossLoc);
                Location anchor = snapToArenaGround(bossLoc);
                RaidGroundAoE.Handle aoe =
                        RaidGroundAoE.spawnCircle(world, runId, anchor, TITAN_OVERHEAT_RADIUS);
                notifyArenaTelegraphWarning(
                        world, "⚠ フォージ・タイタン炉心臨界！赤い範囲から退避せよ！");
                startTelegraph(
                        boss,
                        RaidBossArchetype.FORGE_TITAN,
                        RaidBossArchetype.CLIP_OVERHEAT,
                        windupTicks,
                        nowNanos,
                        primary != null ? primary.getLocation() : null,
                        aoe,
                        progress ->
                                RaidBossFx.forgeTitanOverheatWindup(
                                        world, anchor, TITAN_OVERHEAT_RADIUS, progress),
                        liveBoss -> {
                            overheatUntilNanos = telegraphImpactNowNanos + OVERHEAT_WINDOW_NANOS;
                            double burstDamage = Math.max(5.5, effectiveBossAttackDamage() * 0.75);
                            RaidBossFx.forgeTitanOverheatImpact(
                                    plugin, world, runId, anchor, TITAN_OVERHEAT_RADIUS);
                            List<Player> hitTargets = arenaPlayersInside(world, aoe);
                            suppressingAbilityDamageClip = true;
                            try {
                                for (Player target : hitTargets) {
                                    target.damage(burstDamage, liveBoss);
                                    try {
                                        target.setFireTicks(Math.max(target.getFireTicks(), 60));
                                    } catch (RuntimeException ignored) {
                                        // Safe in test doubles
                                    }
                                    Location tLoc = target.getLocation();
                                    if (tLoc != null) {
                                        Vector push =
                                                tLoc.toVector()
                                                        .subtract(anchor.toVector())
                                                        .setY(0)
                                                        .normalize();
                                        if (Double.isFinite(push.getX())
                                                && Double.isFinite(push.getZ())) {
                                            target.setVelocity(push.multiply(0.55).setY(0.26));
                                        }
                                    }
                                }
                            } finally {
                                suppressingAbilityDamageClip = false;
                            }
                            notifyArenaPlayers(
                                    world,
                                    "フォージ・タイタンが炉心開放（4秒間 1.4x ダメージ好機）！",
                                    NamedTextColor.YELLOW);
                        });
                return;
            }
        }

        // Active heavy skill: Molten Hammer Slam (r=6.5, T3 windup 22t) in Phase 1 & Phase 2.
        if (nowNanos - lastTitanSlamNanos >= TITAN_SLAM_COOLDOWN_NANOS) {
            List<Player> targets = arenaPlayersNear(world, bossLoc, 10.0);
            if (!targets.isEmpty()) {
                Player primary = nearestPlayer(targets, bossLoc);
                Location slamCenter =
                        snapToArenaGround(
                                computeTitanSlamCenter(
                                        bossLoc, primary != null ? primary.getLocation() : null));
                int windupTicks = resolveWindupTicks(false);
                lastTitanSlamNanos = nowNanos;
                String runId = this.activeRunId;
                RaidGroundAoE.Handle aoe =
                        RaidGroundAoE.spawnCircle(world, runId, slamCenter, TITAN_SLAM_RADIUS);
                notifyArenaTelegraphWarning(
                        world, "⚠ フォージ・タイタンの溶岩強打！赤い範囲から退避せよ！");
                startTelegraph(
                        boss,
                        RaidBossArchetype.FORGE_TITAN,
                        RaidBossArchetype.CLIP_SLAM,
                        windupTicks,
                        nowNanos,
                        slamCenter,
                        aoe,
                        progress ->
                                RaidBossFx.forgeTitanSlamWindup(
                                        world, slamCenter, TITAN_SLAM_RADIUS, progress),
                        liveBoss -> {
                            double slamDamage = Math.max(6.0, effectiveBossAttackDamage() * 0.85);
                            RaidBossFx.forgeTitanSlamImpact(
                                    plugin, world, runId, slamCenter, TITAN_SLAM_RADIUS);
                            List<Player> hitTargets = arenaPlayersInside(world, aoe);
                            suppressingAbilityDamageClip = true;
                            try {
                                for (Player target : hitTargets) {
                                    target.damage(slamDamage, liveBoss);
                                    Location tLoc = target.getLocation();
                                    if (tLoc != null) {
                                        Vector push =
                                                tLoc.toVector()
                                                        .subtract(slamCenter.toVector())
                                                        .setY(0)
                                                        .normalize();
                                        if (Double.isFinite(push.getX())
                                                && Double.isFinite(push.getZ())) {
                                            target.setVelocity(push.multiply(0.60).setY(0.30));
                                        }
                                    }
                                    RaidActionBarCompat.show("FuguRaid", target,
                                            Component.text(
                                                    "⚠ 溶岩ハンマー強打！",
                                                    NamedTextColor.GOLD,
                                                    TextDecoration.BOLD));
                                }
                            } finally {
                                suppressingAbilityDamageClip = false;
                            }
                        });
            }
        }
    }

    private double effectiveBossAttackDamage() {
        double base = RaidDifficultyMath.bossAttackDamage(activeTier, activePartySize);
        if (frenzyMutatorActive) {
            base *= 1.15;
        }
        if (bloodMoonMutatorActive) {
            base *= RaidMutator.BLOOD_MOON_ATK_MULTIPLIER;
        }
        if (activeArchetype == RaidBossArchetype.VOID_SOVEREIGN && bossPhase >= 2) {
            base *= 1.20;
        }
        // B-230: Titan Phase 2 multiplies the ATTACK_DAMAGE attribute by 1.15 for melee; skill
        // damage derives from this method, so apply the same factor once here (mirrors Void).
        if (activeArchetype == RaidBossArchetype.FORGE_TITAN && bossPhase >= 2) {
            base *= 1.15;
        }
        return base;
    }

    private void tickVoidSovereign(
            World world, LivingEntity boss, Location bossLoc, double hpRatio, long nowNanos) {
        if (!phase2Triggered && hpRatio <= 0.60) {
            phase2Triggered = true;
            bossPhase = 2;
            playAbilityClip(boss, RaidBossArchetype.VOID_SOVEREIGN, RaidBossArchetype.CLIP_PHASE2, false);
            AttributeInstance atkAttr = boss.getAttribute(Attribute.ATTACK_DAMAGE);
            if (atkAttr != null) {
                atkAttr.setBaseValue(atkAttr.getBaseValue() * 1.20);
            }
            Location anchor = bossSpawnLocation != null ? bossSpawnLocation : bossLoc;
            spawnAbyssPillars(world, anchor);
            spawnVoidPhase2Minions(world, anchor);
            if (bossLoc != null) {
                RaidBossFx.voidSovereignPhase2Nova(plugin, world, activeRunId, bossLoc);
            }
            notifyArenaPlayers(
                    world,
                    "ヴォイド・ソヴリン Phase 2！深淵水晶柱を破壊し5秒間の弱点解放を狙え！",
                    NamedTextColor.DARK_PURPLE);
            return;
        }

        if (bossLoc != null && nowNanos - lastVoidBlinkNanos >= VOID_BLINK_COOLDOWN_NANOS) {
            List<Player> targets = arenaPlayersNear(world, bossLoc, 14.0);
            if (!targets.isEmpty()) {
                lastVoidBlinkNanos = nowNanos;
                Player victim = nearestPlayerDeterministic(targets, bossLoc);
                Location vLoc = victim.getLocation();
                Location lockedDest = snapToArenaGround(computeVoidBlinkDest(world, bossLoc, vLoc));
                Location lockedOrigin = snapToArenaGround(bossLoc);
                int windupTicks = resolveWindupTicks(true);
                String runId = this.activeRunId;
                RaidGroundAoE.Handle aoe =
                        RaidGroundAoE.spawnLineAndCircle(
                                world,
                                runId,
                                lockedOrigin,
                                lockedDest,
                                VOID_BLINK_HALF_WIDTH,
                                VOID_BLINK_IMPACT_RADIUS);
                notifyArenaTelegraphWarning(
                        world, "⚠ ヴォイド・ソヴリンの虚空テレポ斬り！赤い軌跡から退避せよ！");
                startTelegraph(
                        boss,
                        RaidBossArchetype.VOID_SOVEREIGN,
                        RaidBossArchetype.CLIP_BLINK_SLASH,
                        windupTicks,
                        nowNanos,
                        lockedDest,
                        aoe,
                        progress ->
                                RaidBossFx.voidSovereignBlinkSlashWindup(
                                        world,
                                        lockedOrigin,
                                        lockedDest,
                                        VOID_BLINK_HALF_WIDTH,
                                        progress),
                        liveBoss -> {
                            Location dest =
                                    isSafeBossPlacement(world, lockedDest)
                                            ? lockedDest
                                            : (bossSpawnLocation != null
                                                    ? bossSpawnLocation.clone()
                                                    : liveBoss.getLocation());
                            if (dest != null) {
                                modelBridge().snap(liveBoss);
                                liveBoss.teleport(dest);
                                modelBridge().resync(liveBoss);
                            }
                            RaidBossFx.voidSovereignBlinkSlashImpact(
                                    plugin,
                                    world,
                                    runId,
                                    lockedOrigin,
                                    dest != null ? dest : lockedDest,
                                    VOID_BLINK_IMPACT_RADIUS);
                            double slashDmg = Math.max(6.0, effectiveBossAttackDamage() * 0.85);
                            List<Player> hitTargets = arenaPlayersInside(world, aoe);
                            suppressingAbilityDamageClip = true;
                            try {
                                for (Player target : hitTargets) {
                                    target.damage(slashDmg, liveBoss);
                                    try {
                                        target.addPotionEffect(
                                                new PotionEffect(
                                                        PotionEffectType.DARKNESS, 40, 0, true, true));
                                    } catch (RuntimeException ignored) {
                                        // Safe in test doubles
                                    }
                                    RaidActionBarCompat.show("FuguRaid", target,
                                            Component.text(
                                                    "⚠ ヴォイド・ソヴリンの虚空テレポ斬り！",
                                                    NamedTextColor.YELLOW,
                                                    TextDecoration.BOLD));
                                }
                            } finally {
                                suppressingAbilityDamageClip = false;
                            }
                        });
                return;
            }
        }

        if (bossLoc != null && nowNanos - lastVoidPullNanos >= VOID_PULL_COOLDOWN_NANOS) {
            List<Player> targets = arenaPlayersNear(world, bossLoc, 11.0);
            if (!targets.isEmpty()) {
                lastVoidPullNanos = nowNanos;
                int windupTicks = resolveWindupTicks(false);
                String runId = this.activeRunId;
                Player primary = nearestPlayer(targets, bossLoc);
                Location anchor = snapToArenaGround(bossLoc);
                RaidGroundAoE.Handle aoe =
                        RaidGroundAoE.spawnCircle(world, runId, anchor, VOID_PULL_RADIUS);
                notifyArenaTelegraphWarning(
                        world, "⚠ 重力引き寄せパルス詠唱！赤い範囲外へ離脱せよ！");
                startTelegraph(
                        boss,
                        RaidBossArchetype.VOID_SOVEREIGN,
                        RaidBossArchetype.CLIP_VOID_PULL,
                        windupTicks,
                        nowNanos,
                        primary != null ? primary.getLocation() : null,
                        aoe,
                        progress ->
                                RaidBossFx.voidSovereignVoidPullWindup(
                                        world, anchor, VOID_PULL_RADIUS, progress),
                        liveBoss -> {
                            double pulseDmg = Math.max(4.5, effectiveBossAttackDamage() * 0.55);
                            RaidBossFx.voidSovereignVoidPullImpact(
                                    plugin, world, runId, anchor, VOID_PULL_RADIUS);
                            List<Player> hitTargets = arenaPlayersInside(world, aoe);
                            suppressingAbilityDamageClip = true;
                            try {
                                for (Player target : hitTargets) {
                                    Location tLoc = target.getLocation();
                                    if (tLoc != null) {
                                        Vector pull =
                                                anchor.toVector().subtract(tLoc.toVector()).setY(0);
                                        double dist = pull.length();
                                        if (dist > 0.5) {
                                            double strength =
                                                    Math.min(0.55, Math.max(0.22, dist * 0.12));
                                            Vector vel =
                                                    pull.normalize().multiply(strength).setY(0.18);
                                            if (Double.isFinite(vel.getX())
                                                    && Double.isFinite(vel.getZ())) {
                                                target.setVelocity(vel);
                                            }
                                        }
                                    }
                                    target.damage(pulseDmg, liveBoss);
                                    RaidActionBarCompat.show("FuguRaid", target,
                                            Component.text(
                                                    "⚠ 重力引き寄せパルス！中心から離脱せよ！",
                                                    NamedTextColor.LIGHT_PURPLE,
                                                    TextDecoration.BOLD));
                                }
                            } finally {
                                suppressingAbilityDamageClip = false;
                            }
                        });
            }
        }
    }

    private void spawnAbyssPillars(World world, Location center) {
        String runId = activeRunId;
        RaidBossArchetype arch = activeArchetype;
        if (world == null || center == null || runId == null || arch == null) {
            return;
        }
        double pillarHp = Math.round(110.0 * RaidDifficultyMath.partyScale(activePartySize));
        double[][] offsets = {{3.5, 0.0}, {-3.5, 0.0}};
        for (double[] offset : offsets) {
            Location loc = center.clone().add(offset[0], 0.0, offset[1]);
            if (!isSafeBossPlacement(world, loc)) {
                loc = center.clone();
            }
            try {
                Blaze pillar =
                        world.spawn(
                                loc,
                                Blaze.class,
                                CreatureSpawnEvent.SpawnReason.CUSTOM,
                                b -> {
                                    b.addScoreboardTag(RAID_MOB_TAG);
                                    b.addScoreboardTag(BOSS_PILLAR_TAG);
                                    PersistentDataContainer pdc = b.getPersistentDataContainer();
                                    if (pdc != null) {
                                        pdc.set(MOB_RUN_ID_KEY, PersistentDataType.STRING, runId);
                                        pdc.set(BOSS_ARCHETYPE_KEY, PersistentDataType.STRING, arch.id());
                                    }
                                    b.customName(Component.text("深淵水晶柱", NamedTextColor.DARK_PURPLE));
                                    b.setCustomNameVisible(true);
                                    b.setAI(false);
                                    b.setGravity(false);
                                    b.setCanPickupItems(false);
                                    b.setPersistent(true);
                                    b.setRemoveWhenFarAway(false);
                                    b.setLootTable(null);
                                    RaidMobService.applyClampedMaxHealth(b, pillarHp);
                                });
                if (pillar != null && pillar.isValid() && !pillar.isDead()) {
                    registerPillar(pillar.getUniqueId(), pillar);
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed spawning Void Sovereign pillar", ex);
            }
        }
    }

    private void spawnVoidPhase2Minions(World world, Location center) {
        String runId = activeRunId;
        if (world == null || center == null || runId == null) {
            return;
        }
        Class<? extends Entity> rawClass =
                RaidMobArchetype.ABYSS_VOID_STALKER.entityType().getEntityClass();
        if (rawClass == null || !LivingEntity.class.isAssignableFrom(rawClass)) {
            return;
        }
        @SuppressWarnings("unchecked")
        Class<? extends LivingEntity> entityClass = (Class<? extends LivingEntity>) rawClass;
        RaidTier tier = this.activeTier;
        int partySize = this.activePartySize;
        double atkMult =
                (frenzyMutatorActive ? 1.15 : 1.0)
                        * (bloodMoonMutatorActive ? RaidMutator.BLOOD_MOON_ATK_MULTIPLIER : 1.0);
        double[][] offsets = {{2.5, 2.5}, {-2.5, -2.5}};
        for (double[] offset : offsets) {
            Location loc = center.clone().add(offset[0], 0.0, offset[1]);
            if (!isSafeBossPlacement(world, loc)) {
                loc = center.clone();
            }
            try {
                LivingEntity minion =
                        world.spawn(
                                loc,
                                entityClass,
                                CreatureSpawnEvent.SpawnReason.CUSTOM,
                                entity -> RaidMobService.configureMob(
                                        entity,
                                        RaidMobArchetype.ABYSS_VOID_STALKER,
                                        runId,
                                        tier,
                                        partySize,
                                        atkMult));
                if (minion != null && minion.isValid() && !minion.isDead()) {
                    minion.setPersistent(true);
                    summonedMinionUuids.add(minion.getUniqueId());
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed spawning Void Sovereign minion", ex);
            }
        }
    }

    private void spawnPillars(World world, Location center) {
        String runId = activeRunId;
        RaidBossArchetype arch = activeArchetype;
        if (world == null || center == null || runId == null || arch == null) {
            return;
        }
        double pillarHp = Math.round(60.0 * RaidDifficultyMath.partyScale(activePartySize));
        Location anchor = bossSpawnLocation != null ? bossSpawnLocation : center;
        double[][] offsets = {{3.0, 0.0}, {-3.0, 0.0}};
        for (double[] offset : offsets) {
            Location loc = anchor.clone().add(offset[0], 0.0, offset[1]);
            if (!isSafeBossPlacement(world, loc)) {
                loc = anchor.clone();
            }
            try {
                Blaze pillar =
                        world.spawn(
                                loc,
                                Blaze.class,
                                CreatureSpawnEvent.SpawnReason.CUSTOM,
                                b -> {
                                    b.addScoreboardTag(RAID_MOB_TAG);
                                    b.addScoreboardTag(BOSS_PILLAR_TAG);
                                    PersistentDataContainer pdc = b.getPersistentDataContainer();
                                    if (pdc != null) {
                                        pdc.set(MOB_RUN_ID_KEY, PersistentDataType.STRING, runId);
                                        pdc.set(
                                                BOSS_ARCHETYPE_KEY,
                                                PersistentDataType.STRING,
                                                arch.id());
                                    }
                                    b.customName(Component.text("アーク封印柱", NamedTextColor.LIGHT_PURPLE));
                                    b.setCustomNameVisible(true);
                                    b.setAI(false);
                                    b.setGravity(false);
                                    b.setCanPickupItems(false);
                                    b.setPersistent(true);
                                    b.setRemoveWhenFarAway(false);
                                    b.setLootTable(null);
                                    RaidMobService.applyClampedMaxHealth(b, pillarHp);
                                });
                if (pillar != null && pillar.isValid() && !pillar.isDead()) {
                    registerPillar(pillar.getUniqueId(), pillar);
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed spawning Arch Lich pillar", ex);
            }
        }
        if (!activePillarUuids.isEmpty()) {
            RaidBossFx.archLichPillarTether(world, center, activePillarLocations());
            notifyArenaPlayers(
                    world,
                    "アーク封印柱が出現！破壊するまでボスの被ダメージ 50%軽減！",
                    NamedTextColor.LIGHT_PURPLE);
        }
    }

    private void spawnPhase2Minions(World world, Location center) {
        String runId = activeRunId;
        if (world == null || center == null || runId == null) {
            return;
        }
        Class<? extends Entity> rawClass =
                RaidMobArchetype.VAULT_WITHER_SKELETON.entityType().getEntityClass();
        if (rawClass == null || !LivingEntity.class.isAssignableFrom(rawClass)) {
            return;
        }
        @SuppressWarnings("unchecked")
        Class<? extends LivingEntity> entityClass = (Class<? extends LivingEntity>) rawClass;
        RaidTier tier = this.activeTier;
        int partySize = this.activePartySize;
        double atkMult =
                (frenzyMutatorActive ? 1.15 : 1.0)
                        * (bloodMoonMutatorActive ? RaidMutator.BLOOD_MOON_ATK_MULTIPLIER : 1.0);
        Location anchor = bossSpawnLocation != null ? bossSpawnLocation : center;
        double[][] offsets = {{2.5, 2.0}, {-2.5, -2.0}};
        for (double[] offset : offsets) {
            Location loc = anchor.clone().add(offset[0], 0.0, offset[1]);
            if (!isSafeBossPlacement(world, loc)) {
                loc = anchor.clone();
            }
            try {
                LivingEntity minion =
                        world.spawn(
                                loc,
                                entityClass,
                                CreatureSpawnEvent.SpawnReason.CUSTOM,
                                entity -> {
                                    RaidMobService.configureMob(
                                            entity,
                                            RaidMobArchetype.VAULT_WITHER_SKELETON,
                                            runId,
                                            tier,
                                            partySize,
                                            atkMult);
                                });
                if (minion != null && minion.isValid() && !minion.isDead()) {
                    minion.setPersistent(true);
                    summonedMinionUuids.add(minion.getUniqueId());
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed spawning Forge Titan minion", ex);
            }
        }
    }

    // ------------------------------------------------------------------ Event Handlers

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityCombust(EntityCombustEvent event) {
        if (event instanceof EntityCombustByBlockEvent
                || event instanceof EntityCombustByEntityEvent) {
            return;
        }
        if (isOwnedBossEntity(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityTarget(EntityTargetLivingEntityEvent event) {
        if (!isOwnedBossEntity(event.getEntity())) {
            return;
        }
        if (isOwnedPillar(event.getEntity())) {
            event.setCancelled(true);
            event.setTarget(null);
            return;
        }
        LivingEntity target = event.getTarget();
        if (target == null) {
            return;
        }
        if (!(target instanceof Player targetPlayer)
                || RaidMobService.isAnyOwnedHostile(target)
                || !isInsideArena(target.getLocation())
                || (downedService != null && downedService.isDowned(targetPlayer.getUniqueId()))
                || (smokeStealthPredicate != null && smokeStealthPredicate.test(targetPlayer.getUniqueId()))) {
            event.setCancelled(true);
            event.setTarget(null);
        }
    }

    /**
     * B-230 §3.2 one-sided-attack gate: boss/pillar damage is allowed only from an active
     * participant of the same run standing inside the arena and outside every safe zone.
     * Indirect attacks whose owner/shooter can be attributed are judged by the owner's
     * position; unattributable attacks are denied. Protection wins over any later handler
     * because cancellation happens at LOWEST and downstream handlers ignore cancelled events.
     */
    boolean isBossDamageAllowed(Entity victim, Entity damager) {
        if (victim == null || damager == null || !isOwnedBossEntity(victim)) {
            return false;
        }
        UUID attackerUuid = resolvePlayerAttackerUuid(damager);
        if (attackerUuid == null) {
            return false;
        }
        String victimRunId = bossRunId(victim);
        if (victimRunId == null || victimRunId.isBlank()) {
            return false;
        }
        if (activeRunId != null && !activeRunId.equals(victimRunId)) {
            return false;
        }
        RaidRunService rs = this.runService;
        if (rs != null) {
            if (!rs.isRunActive()) {
                return false;
            }
            String rsRunId = rs.activeRunId();
            if (rsRunId != null && !rsRunId.equals(victimRunId)) {
                return false;
            }
            if (!rs.isActiveParticipant(attackerUuid)) {
                return false;
            }
        } else if (bossAttackParticipantPredicate != null
                && !bossAttackParticipantPredicate.test(attackerUuid)) {
            return false;
        }
        if (downedService != null && downedService.isDowned(attackerUuid)) {
            return false;
        }
        Location attackerLoc = resolveAttackerLocation(damager, attackerUuid);
        if (attackerLoc == null || isInSafeZone(attackerLoc) || !isInsideArena(attackerLoc)) {
            return false;
        }
        return true;
    }

    /**
     * B-230 §3.2: direct player attacks use the player's own location. Every indirect attack
     * (projectile dispatched by a non-player, tamed/owned pet, owned minion) is judged by the
     * attributable owner's position, so the owner {@link Player} must resolve; when it cannot
     * (offline/unresolvable), the attack is unattributable and denied (null) rather than
     * falling back to the pet/projectile entity's own location.
     */
    private Location resolveAttackerLocation(Entity damager, UUID attackerUuid) {
        Entity direct = resolveDirectAttackerEntity(damager);
        if (direct instanceof Player player) {
            try {
                return player.getLocation();
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        if (attackerUuid == null || Bukkit.getServer() == null) {
            return null;
        }
        try {
            Player owner = Bukkit.getPlayer(attackerUuid);
            return owner != null ? owner.getLocation() : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    boolean isInSafeZone(Location loc) {
        if (loc == null) {
            return false;
        }
        List<SafeZoneBox> zones = this.safeZones;
        for (int i = 0; i < zones.size(); i++) {
            if (zones.get(i).contains(loc)) {
                return true;
            }
        }
        return false;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityDamageByEntityLowest(EntityDamageByEntityEvent event) {
        Entity victim = event.getEntity();
        Entity damager = event.getDamager();
        if (isOwnedBossEntity(victim) && !isBossDamageAllowed(victim, damager)) {
            event.setCancelled(true);
            return;
        }
        Entity attacker = resolveDirectAttackerEntity(damager);
        boolean bossSideAttacker =
                isOwnedBossEntity(attacker)
                        || summonedMinionUuids.contains(attacker != null ? attacker.getUniqueId() : null);
        boolean bossSideVictim =
                isOwnedBossEntity(victim)
                        || summonedMinionUuids.contains(victim != null ? victim.getUniqueId() : null);
        if (bossSideAttacker && RaidMobService.isAnyOwnedHostile(victim)) {
            event.setCancelled(true);
            return;
        }
        if (bossSideVictim && RaidMobService.isAnyOwnedHostile(attacker)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamageByEntityHigh(EntityDamageByEntityEvent event) {
        if (!glassCannonMutatorActive) {
            return;
        }
        Entity victim = event.getEntity();
        Entity attacker = resolveDirectAttackerEntity(event.getDamager());
        if (victim instanceof Player && isOwnedBoss(attacker)) {
            event.setDamage(event.getDamage() * RaidMutator.GLASS_CANNON_DAMAGE_MULTIPLIER);
        }
    }

    /**
     * B-230 G7-M40-07: virtual-HP conversion is based on the post-armor final damage
     * ({@link EntityDamageEvent#getFinalDamage()}), not the pre-armor base damage. The same
     * final damage always yields the same virtual decrease, and armor reduction survives
     * scaling (same raw hit vs an armored boss still deals less). The lethal blow is judged
     * on that virtual amount and its final damage is raised to cover the remaining physical
     * health, so armor cannot swallow the finishing blow.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageEvent event) {
        UUID uuid = event.getEntity().getUniqueId();
        if (!Objects.equals(uuid, activeBossUuid)) {
            return;
        }
        double finalDamage = event.getFinalDamage();
        if (!Double.isFinite(finalDamage) || finalDamage <= 0.0) {
            return;
        }
        long nowNanos = System.nanoTime();
        double existingMultiplier = currentDamageMultiplier(nowNanos);
        double multiplier = existingMultiplier;
        long monoMs = stanceMonoMs(nowNanos);
        boolean wardenShieldBreak =
                activeArchetype == RaidBossArchetype.IRON_WARDEN
                        && stanceBridge().wardenShield().isShieldBreakActive(monoMs);
        if (existingMultiplier == 1.0) {
            // B-275 §3.3-6: 既存倍率 1.0 の通常時のみ共通崩し／シールドブレイクを適用する。
            // 既存倍率（0.50/1.35/1.40/1.45）のときは重複乗算しない。
            double stanceMultiplier =
                    wardenShieldBreak ? 1.0 : stanceBridge().damageMultiplier(monoMs);
            multiplier =
                    RaidBossStanceBridge.resolveBossDamageMultiplier(
                            existingMultiplier, stanceMultiplier, wardenShieldBreak);
        }
        if (activeArchetype == RaidBossArchetype.IRON_WARDEN
                && event instanceof EntityDamageByEntityEvent byEntity
                && stanceBridge().wardenShield().isStanceActive(monoMs)) {
            // B-275 §2.5: 鉄壁構え中の正面ヒットは既存倍率・共通倍率とは独立に -50%。
            UUID attackerUuid = resolvePlayerAttackerUuid(byEntity.getDamager());
            Boolean front =
                    attackerUuid == null
                            ? null
                            : resolveWardenFront(
                                    event.getEntity(), byEntity.getDamager(), attackerUuid);
            if (Boolean.TRUE.equals(front)) {
                multiplier *= 0.5;
            }
        }
        if (glassCannonMutatorActive) {
            multiplier *= RaidMutator.GLASS_CANNON_DAMAGE_MULTIPLIER;
        }
        double scale = this.hpScale;
        boolean scaled = scale > 0.0 && scale < 1.0;
        double virtualDamage = finalDamage * multiplier;
        double desiredFinal = scaled ? virtualDamage * scale : virtualDamage;
        if (scaled && event.getEntity() instanceof LivingEntity living) {
            double remPhys = remainingPhysicalHealth(living);
            double remVirtual = remPhys / scale;
            if (virtualDamage >= remVirtual - 1e-4) {
                desiredFinal = Math.max(desiredFinal, remPhys + 1.0);
            }
        }
        if (Math.abs(desiredFinal - finalDamage) > 1e-12) {
            applyDesiredFinalDamage(event, desiredFinal);
        }
    }

    /**
     * Sets the event so {@link EntityDamageEvent#getFinalDamage()} becomes {@code desiredFinal}
     * by shifting only the BASE modifier by the delta. Other modifiers (armor, enchantments,
     * resistance) keep their absolute values, so their reduction is neither cancelled nor
     * applied twice. Falls back to a proportional {@code setDamage} if BASE is not applicable.
     */
    static void applyDesiredFinalDamage(EntityDamageEvent event, double desiredFinal) {
        double base = event.getDamage();
        double fin = event.getFinalDamage();
        double newBase = base + (desiredFinal - fin);
        try {
            event.setDamage(EntityDamageEvent.DamageModifier.BASE, Math.max(0.0, newBase));
        } catch (RuntimeException ignored) {
            double ratio = fin > 0.0 ? desiredFinal / fin : 0.0;
            event.setDamage(Math.max(0.0, base * ratio));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDamageByEntityMonitor(EntityDamageByEntityEvent event) {
        Entity victim = event.getEntity();
        Entity damager = event.getDamager();
        if (!suppressingAbilityDamageClip
                && event.getDamage() > 0.0
                && damager instanceof LivingEntity attackerLiving
                && Objects.equals(attackerLiving.getUniqueId(), activeBossUuid)
                && !Objects.equals(victim.getUniqueId(), activeBossUuid)) {
            maybePlayBossMeleeClip(attackerLiving, System.nanoTime());
        }
        if (event.getFinalDamage() <= 0.0) {
            return;
        }
        if (!Objects.equals(victim.getUniqueId(), activeBossUuid)) {
            return;
        }
        UUID attackerUuid = resolvePlayerAttackerUuid(event.getDamager());
        if (attackerUuid == null) {
            return;
        }
        this.lastBossPlayerAttacker = attackerUuid;
        double rawPhysicalFinal = event.getFinalDamage();
        double scale = this.hpScale;
        double rawVirtual =
                (scale > 0.0 && scale < 1.0)
                        ? (rawPhysicalFinal / scale)
                        : rawPhysicalFinal;
        double effectiveDamage = clampDamageToRemainingVirtualHealth(victim, rawVirtual);
        if (effectiveDamage > 0.0) {
            recordPlayerDamage(attackerUuid, effectiveDamage);
            RaidMvpTracker tracker = this.mvpTracker;
            if (tracker != null) {
                Player attackerPlayer = Bukkit.getServer() != null ? Bukkit.getPlayer(attackerUuid) : null;
                tracker.recordDamage(
                        attackerUuid,
                        attackerPlayer != null ? attackerPlayer.getName() : RaidLobbyService.resolvePlayerName(attackerUuid),
                        effectiveDamage);
            }
            // B-275 §3.3-7: 確定したプレイヤー由来ダメージで体勢を 1 回だけ蓄積する
            // （HIGH の倍率適用の後・記録と同一ヒットで二重計上しない）。
            handleBossStanceHit(victim, event.getDamager(), attackerUuid, effectiveDamage);
        }
        if (victim instanceof LivingEntity living) {
            double physRem = Double.isFinite(living.getHealth()) ? Math.max(0.0, living.getHealth()) : 0.0;
            double afterPhys = Math.max(0.0, physRem - Math.min(physRem, rawPhysicalFinal));
            this.bossCurrentHp = physicalToVirtualHp(afterPhys);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntityDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (isOwnedPillar(entity)) {
            event.getDrops().clear();
            event.setDroppedExp(0);
            onPillarDestroyed(entity.getUniqueId(), System.nanoTime());
            return;
        }
        if (!isOwnedBoss(entity)) {
            return;
        }
        event.getDrops().clear();
        event.setDroppedExp(0);

        if (!Objects.equals(entity.getUniqueId(), activeBossUuid)) {
            modelBridge().detach(entity.getUniqueId());
            return;
        }
        if (!rewardPaid.compareAndSet(false, true)) {
            return;
        }
        bossActive = false;
        bossDefeated = true;
        bossCurrentHp = 0.0;
        BossStanceRegistry.remove(entity.getUniqueId());
        cancelActiveTelegraph();
        if (activeRunId != null && !activeRunId.isBlank()) {
            RaidGroundAoE.clearRun(activeRunId);
        }
        RaidBossArchetype defeatedArch = activeArchetype;
        if (defeatedArch != null) {
            modelBridge().stop(entity, "idle");
            modelBridge().stop(entity, "walk");
            playAbilityClip(entity, defeatedArch, RaidBossArchetype.CLIP_DEATH, true);
        }
        scheduleBossModelDetach(entity.getUniqueId(), DEATH_DETACH_DELAY_TICKS);
        stopAiTask();
        despawnActivePillars(entity.getWorld());
        despawnSummonedMinions(entity.getWorld());
        Player killer = entity.getKiller();
        UUID fallbackKillerId = this.lastBossPlayerAttacker;
        RaidMvpTracker tracker = this.mvpTracker;
        if (tracker != null) {
            if (killer != null) {
                tracker.recordKill(killer.getUniqueId(), killer.getName());
            } else if (fallbackKillerId != null) {
                Player resolved = Bukkit.getServer() != null ? Bukkit.getPlayer(fallbackKillerId) : null;
                tracker.recordKill(
                        fallbackKillerId,
                        resolved != null ? resolved.getName() : RaidLobbyService.resolvePlayerName(fallbackKillerId));
            }
        }

        String runId = activeRunId;
        RaidBossArchetype arch = activeArchetype;
        if (runId != null && !runId.isBlank() && arch != null) {
            long seed =
                    RaidTreasureGenerator.mix64(
                            entity.getUniqueId().getMostSignificantBits()
                                    ^ ((long) runId.hashCode() << 32));
            double lootMult = runService != null ? runService.lootBonusMultiplier() : 1.0;
            RaidWave4LootPopulator.populateBossDrops(
                    event.getDrops(), arch.tier(), runId, seed, lootMult);
            List<UUID> contributors = eligibleContributors();
            var hook = this.bossDefeatRewardHook;
            if (hook != null) {
                try {
                    hook.accept(arch.tier(), contributors);
                } catch (RuntimeException ex) {
                    plugin.getLogger().log(Level.WARNING, "Boss defeat reward hook failed", ex);
                }
            }
            World w = entity.getWorld();
            if (w != null) {
                notifyRaidWorldPlayers(
                        w,
                        arch.displayName()
                                + " を討伐しました！（報酬対象者: "
                                + contributors.size()
                                + "人）",
                        NamedTextColor.GOLD);
            }
        }
    }

    /**
     * B-230 G7-M40-06: distinguishes a chunk unload (entity persists in the saved chunk and
     * re-registers on load) from a confirmed non-death disappearance (releases the pillar
     * damage reduction without a break window). Deaths are handled by {@link #onEntityDeath}
     * with the break window, so {@code DEATH} removals are left to that path.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityRemove(EntityRemoveEvent event) {
        Entity entity = event.getEntity();
        if (entity == null) {
            return;
        }
        UUID id = entity.getUniqueId();
        EntityRemoveEvent.Cause cause = event.getCause();
        if (activePillarUuids.contains(id)
                || unloadedPillarUuids.contains(id)
                || activePillarRefs.containsKey(id)
                || isOwnedPillar(entity)) {
            if (cause == EntityRemoveEvent.Cause.UNLOAD) {
                activePillarUuids.remove(id);
                activePillarRefs.remove(id);
                if ((activeRunId == null || activeRunId.equals(bossRunId(entity)))
                        && isBossActive()) {
                    unloadedPillarUuids.add(id);
                } else {
                    unloadedPillarUuids.remove(id);
                }
            } else if (cause == EntityRemoveEvent.Cause.DEATH) {
                // onEntityDeath owns the break-window transition; nothing to do here.
            } else {
                onPillarDisappeared(id);
            }
            return;
        }
        if (Objects.equals(id, activeBossUuid)) {
            if (cause == EntityRemoveEvent.Cause.UNLOAD) {
                bossTemporarilyUnloaded.set(true);
            } else if (cause != EntityRemoveEvent.Cause.DEATH) {
                bossTemporarilyUnloaded.set(false);
            }
            return;
        }
        if (summonedMinionUuids.contains(id) || unloadedMinionUuids.contains(id)) {
            if (cause == EntityRemoveEvent.Cause.UNLOAD) {
                summonedMinionUuids.remove(id);
                unloadedMinionUuids.add(id);
            } else if (cause != EntityRemoveEvent.Cause.DEATH) {
                summonedMinionUuids.remove(id);
                unloadedMinionUuids.remove(id);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        World world = event.getWorld();
        if (world == null || !config.worldName().equals(world.getName())) {
            return;
        }
        String expectedRunId = activeRunId;
        List<Entity> loaded = List.copyOf(event.getEntities());
        for (Entity entity : loaded) {
            if (entity == null) {
                continue;
            }
            UUID loadedId = entity.getUniqueId();
            if (summonedMinionUuids.contains(loadedId) || unloadedMinionUuids.contains(loadedId)) {
                // Re-register a summoned minion returning from a transient unload (unique by UUID).
                summonedMinionUuids.add(loadedId);
                unloadedMinionUuids.remove(loadedId);
                continue;
            }
            if (isOwnedBossEntity(entity)) {
                if (expectedRunId == null || !expectedRunId.equals(bossRunId(entity))) {
                    if (isOwnedBoss(entity)) {
                        modelBridge().detach(loadedId);
                    }
                    untrackPillar(loadedId);
                    entity.remove();
                } else if (isOwnedPillar(entity)) {
                    if (orphanedPillarUuids.contains(loadedId)) {
                        // Pillar was unloaded when the boss died/was despawned: remove the
                        // orphan now that its chunk loaded instead of leaving it behind.
                        orphanedPillarUuids.remove(loadedId);
                        entity.remove();
                    } else if (entity instanceof LivingEntity living && isBossActive()) {
                        living.setPersistent(true);
                        registerPillar(loadedId, living);
                    } else {
                        // Boss no longer active (defeated/ended): a returning pillar is an
                        // orphan and must not be left in the world.
                        entity.remove();
                    }
                } else if (entity instanceof LivingEntity livingBoss) {
                    if (activeBossUuid == null || Objects.equals(activeBossUuid, loadedId)) {
                        boolean wasUnloaded = bossTemporarilyUnloaded.getAndSet(false);
                        boolean wasUntrackedBoss = activeBossUuid == null;
                        activeBossUuid = loadedId;
                        activeBossRef = new WeakReference<>(livingBoss);
                        if (!bossDefeated) {
                            bossActive = true;
                            if (wasUnloaded || wasUntrackedBoss || aiTask == null) {
                                // Resume AI (idempotent restart) and re-attach the model so a
                                // transient unload does not leave the boss inert/unmodelled.
                                startAiTask();
                                if (activeArchetype != null) {
                                    scheduleBossModelAttach(livingBoss, activeArchetype);
                                }
                            }
                        }
                    } else {
                        // Duplicate boss for the same run: tracking stays unique to activeBossUuid.
                        modelBridge().detach(loadedId);
                        entity.remove();
                    }
                }
            }
        }
        RaidGroundAoE.sweepOrphans(loaded, expectedRunId);
        RaidBossFx.sweepOrphans(loaded, expectedRunId);
    }

    // ------------------------------------------------------------------ Internal Helpers

    private void startAiTask() {
        stopAiTask();
        World w = activeWorld;
        if (w == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        var scheduler = Bukkit.getScheduler();
        if (scheduler == null) {
            return;
        }
        try {
            aiTask =
                    scheduler
                            .runTaskTimer(
                                    plugin,
                                    () -> {
                                        World targetWorld = this.activeWorld;
                                        UUID bossId = this.activeBossUuid;
                                        if (targetWorld == null || bossId == null || !isBossActive()) {
                                            cancelActiveTelegraph();
                                            stopAiTask();
                                            return;
                                        }
                                        Entity found = Bukkit.getEntity(bossId);
                                        if (!(found instanceof LivingEntity living)
                                                || !living.isValid()
                                                || living.isDead()) {
                                            if (bossTemporarilyUnloaded.get()) {
                                                // Transient chunk unload: the persistent boss
                                                // re-registers on EntitiesLoadEvent.
                                                return;
                                            }
                                            bossActive = false;
                                            cancelActiveTelegraph();
                                            modelBridge().detach(bossId);
                                            stopAiTask();
                                            return;
                                        }
                                        tickBossStep(living, System.nanoTime(), true);
                                    },
                                    TICK_PERIOD_TICKS,
                                    TICK_PERIOD_TICKS);
        } catch (IllegalPluginAccessException ignored) {
            // Plugin disabled during shutdown race
        }
    }

    private void stopAiTask() {
        BukkitTask existing = aiTask;
        aiTask = null;
        if (existing != null) {
            existing.cancel();
        }
    }

    private void startTelegraph(
            LivingEntity boss,
            RaidBossArchetype archetype,
            String clip,
            int windupTicks,
            long startNanos,
            Location faceTarget,
            RaidGroundAoE.Handle aoe,
            java.util.function.DoubleConsumer onWindupProgress,
            java.util.function.Consumer<LivingEntity> onImpact) {
        cancelActiveTelegraph();
        int safeWindup = Math.max(1, windupTicks);
        ActiveTelegraph telegraph =
                new ActiveTelegraph(
                        boss, clip, safeWindup, startNanos, aoe, onWindupProgress, onImpact);
        this.activeTelegraph = telegraph;
        // B-275: アーク・リッチ呪縛詠唱の開始時に中断用累積ダメージをリセットする。
        if (archetype == RaidBossArchetype.ARCH_LICH
                && RaidBossArchetype.CLIP_CAST.equals(clip)) {
            stanceBridge().lichCast().beginCast(activeBossMaxHp());
        }
        faceBossToward(boss, faceTarget);
        freezeBossCast(boss, true);
        long nowWallNanos = System.nanoTime();
        playAbilityClip(boss, archetype, clip, false, nowWallNanos);
        long windupSuppressUntil =
                nowWallNanos
                        + Math.max(
                                abilityClipDurationNanos(clip),
                                RaidBossTelegraphMath.ticksToNanos(safeWindup));
        if (windupSuppressUntil > this.meleeSuppressedUntilWallNanos) {
            this.meleeSuppressedUntilWallNanos = windupSuppressUntil;
        }
        aoe.updateProgress(0.0);
        onWindupProgress.accept(0.0);

        if (!plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        var scheduler = Bukkit.getScheduler();
        if (scheduler == null) {
            return;
        }
        try {
            telegraphTask =
                    scheduler.runTaskTimer(
                            plugin,
                            () -> {
                                if (this.activeTelegraph != telegraph || telegraph.finished.get()) {
                                    stopTelegraphTask();
                                    return;
                                }
                                telegraph.schedulerDriven = true;
                                LivingEntity liveBoss = resolveActiveBossEntity();
                                if (liveBoss == null
                                        || !liveBoss.isValid()
                                        || liveBoss.isDead()
                                        || !isBossActive()) {
                                    cancelActiveTelegraph();
                                    return;
                                }
                                int elapsed =
                                        (telegraph.elapsedTicks += (int) TELEGRAPH_TICK_PERIOD_TICKS);
                                double progress =
                                        Math.min(1.0, (double) elapsed / Math.max(1, telegraph.windupTicks));
                                telegraph.aoe.updateProgress(progress);
                                telegraph.onWindupProgress.accept(progress);
                                if (elapsed >= telegraph.windupTicks) {
                                    completeTelegraph(telegraph, liveBoss);
                                }
                            },
                            TELEGRAPH_TICK_PERIOD_TICKS,
                            TELEGRAPH_TICK_PERIOD_TICKS);
        } catch (IllegalPluginAccessException ignored) {
            // Plugin disabled during shutdown race
        }
    }

    private void completeTelegraph(ActiveTelegraph telegraph, LivingEntity boss) {
        completeTelegraph(telegraph, boss, System.nanoTime());
    }

    private void completeTelegraph(ActiveTelegraph telegraph, LivingEntity boss, long impactNowNanos) {
        if (telegraph == null || !telegraph.finished.compareAndSet(false, true)) {
            return;
        }
        // Lets impact lambdas (e.g. Titan overheat) use the completing tick's clock domain,
        // which is the scheduler wall clock in production and the tick time in tests.
        this.telegraphImpactNowNanos = impactNowNanos;
        if (this.activeTelegraph == telegraph) {
            this.activeTelegraph = null;
        }
        stopTelegraphTask();
        try {
            if (boss != null && boss.isValid() && !boss.isDead() && isBossActive()) {
                telegraph.onImpact.accept(boss);
            }
        } finally {
            restoreBossCastFreeze(telegraph, boss);
            telegraph.aoe.clear();
        }
        // B-275: アーク・リッチ呪縛が解決したら中断用累積を破棄する。
        if (stanceBridge != null
                && activeArchetype == RaidBossArchetype.ARCH_LICH
                && RaidBossArchetype.CLIP_CAST.equals(telegraph.clip)) {
            stanceBridge.lichCast().endCast();
        }
        // B-275: ヴォイドのテレポ斬り／重力パルス解決後に短い反撃窓を開く。
        if (activeArchetype == RaidBossArchetype.VOID_SOVEREIGN
                && (RaidBossArchetype.CLIP_BLINK_SLASH.equals(telegraph.clip)
                        || RaidBossArchetype.CLIP_VOID_PULL.equals(telegraph.clip))) {
            stanceBridge().voidPunish().onTelegraphResolved(stanceMonoMs(impactNowNanos));
        }
    }

    void cancelActiveTelegraph() {
        // B-275: 詠唱が取消されたら中断用累積も破棄する（解決時は complete 側で破棄される）。
        if (stanceBridge != null) {
            stanceBridge.lichCast().endCast();
        }
        stopTelegraphTask();
        ActiveTelegraph current = this.activeTelegraph;
        this.activeTelegraph = null;
        if (current != null) {
            current.finished.set(true);
            restoreBossCastFreeze(current, resolveActiveBossEntity());
            current.aoe.clear();
        }
    }

    /** Mirror of HuntBossKit.freezeCast: halt boss pursuit so locked red AoE stays anchored. */
    private static void freezeBossCast(LivingEntity boss, boolean freeze) {
        if (boss == null) {
            return;
        }
        try {
            if (freeze && boss instanceof Mob mob) {
                try {
                    var pathfinder = mob.getPathfinder();
                    if (pathfinder != null) {
                        pathfinder.stopPathfinding();
                    }
                } catch (RuntimeException ignored) {
                    // Safe in headless test doubles
                }
            }
            boss.setAI(!freeze);
            if (freeze) {
                Vector v = boss.getVelocity();
                double vy = (v != null && Double.isFinite(v.getY())) ? v.getY() : 0.0;
                boss.setVelocity(new Vector(0.0, vy, 0.0));
            }
        } catch (RuntimeException ignored) {
            // Safe in headless test doubles
        }
    }

    private static void restoreBossCastFreeze(
            ActiveTelegraph telegraph, LivingEntity fallbackBoss) {
        if (telegraph == null || !telegraph.movementRestored.compareAndSet(false, true)) {
            return;
        }
        LivingEntity target = telegraph.boss != null ? telegraph.boss : fallbackBoss;
        freezeBossCast(target, false);
    }

    private static void faceBossToward(LivingEntity boss, Location target) {
        if (boss == null || target == null) {
            return;
        }
        try {
            Location bossLoc = boss.getLocation();
            if (bossLoc == null) {
                return;
            }
            Vector dir = target.toVector().subtract(bossLoc.toVector()).setY(0.0);
            if (dir.lengthSquared() < 1.0e-6) {
                return;
            }
            Location oriented = bossLoc.clone().setDirection(dir);
            boss.setRotation(oriented.getYaw(), 0f);
        } catch (RuntimeException ignored) {
            // Safe in headless test doubles
        }
    }

    private Location snapToArenaGround(Location raw) {
        if (raw == null) {
            return null;
        }
        Location snapped = raw.clone();
        double fallbackY = snapped.getY();
        Location spawn = this.bossSpawnLocation;
        if (spawn != null && Math.abs(snapped.getY() - spawn.getY()) <= 1.5) {
            fallbackY = spawn.getY();
        }
        snapped.setY(RaidGroundAoE.resolveGroundY(snapped, fallbackY));
        return snapped;
    }

    private void stopTelegraphTask() {
        BukkitTask existing = telegraphTask;
        telegraphTask = null;
        if (existing != null) {
            try {
                existing.cancel();
            } catch (RuntimeException ignored) {
                // Ignore cancel failure on test double
            }
        }
    }

    private Location computeTitanSlamCenter(Location bossLoc, Location targetLoc) {
        if (targetLoc == null) {
            return bossLoc.clone();
        }
        double dx = targetLoc.getX() - bossLoc.getX();
        double dz = targetLoc.getZ() - bossLoc.getZ();
        double dist = Math.hypot(dx, dz);
        double step = Math.min(4.5, dist);
        Location candidate =
                dist > 1e-4
                        ? new Location(
                                bossLoc.getWorld(),
                                bossLoc.getX() + (dx / dist) * step,
                                bossLoc.getY(),
                                bossLoc.getZ() + (dz / dist) * step)
                        : bossLoc.clone();
        return isInsideArena(candidate) ? candidate : bossLoc.clone();
    }

    private Location computeVoidBlinkDest(World world, Location bossLoc, Location victimLoc) {
        if (victimLoc == null) {
            return bossSpawnLocation != null ? bossSpawnLocation.clone() : bossLoc.clone();
        }
        Vector dir = victimLoc.getDirection();
        Vector backDir = dir != null ? dir.clone().setY(0) : new Vector(1.4, 0, 0);
        if (backDir.lengthSquared() > 1e-4) {
            backDir.normalize().multiply(-1.6);
        } else {
            backDir = new Vector(1.4, 0, 0);
        }
        Location blink = victimLoc.clone().add(backDir);
        blink.setY(
                bossSpawnLocation != null
                        ? bossSpawnLocation.getY()
                        : (bossLoc != null ? bossLoc.getY() : victimLoc.getY()));
        if (isSafeBossPlacement(world, blink)) {
            return blink;
        }
        Location victimFeet = victimLoc.clone();
        victimFeet.setY(blink.getY());
        if (isSafeBossPlacement(world, victimFeet)) {
            return victimFeet;
        }
        return bossSpawnLocation != null ? bossSpawnLocation.clone() : bossLoc.clone();
    }

    /**
     * Nearest player by squared distance; equal distances break ties by UUID order so the
     * choice is deterministic regardless of world player iteration order (B-230 Void blink).
     */
    static Player nearestPlayerDeterministic(List<Player> players, Location origin) {
        if (players == null || origin == null) {
            return null;
        }
        Player best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (Player p : players) {
            if (p == null || p.getLocation() == null || p.getUniqueId() == null) {
                continue;
            }
            double d2 = p.getLocation().distanceSquared(origin);
            if (best == null
                    || d2 < bestDistSq - 1e-9
                    || (Math.abs(d2 - bestDistSq) <= 1e-9
                            && p.getUniqueId().compareTo(best.getUniqueId()) < 0)) {
                best = p;
                bestDistSq = d2;
            }
        }
        return best;
    }

    private static Player nearestPlayer(List<Player> players, Location origin) {
        Player best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (Player p : players) {
            if (p == null || p.getLocation() == null) {
                continue;
            }
            double d2 = p.getLocation().distanceSquared(origin);
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                best = p;
            }
        }
        return best;
    }

    private List<Location> activePillarLocations() {
        reconcilePillars();
        if (activePillarUuids.isEmpty() || Bukkit.getServer() == null) {
            return List.of();
        }
        List<Location> locs = new ArrayList<>(activePillarUuids.size());
        for (UUID id : List.copyOf(activePillarUuids)) {
            try {
                Entity e = Bukkit.getEntity(id);
                if (e != null && e.isValid() && !e.isDead() && e.getLocation() != null) {
                    locs.add(e.getLocation().clone());
                }
            } catch (RuntimeException ignored) {
                // Headless mock server safety
            }
        }
        return locs;
    }

    private List<Player> arenaPlayersInside(World world, RaidGroundAoE.Handle aoe) {
        if (world == null || aoe == null) {
            return List.of();
        }
        List<Player> players = world.getPlayers();
        if (players == null || players.isEmpty()) {
            return List.of();
        }
        List<Player> out = new ArrayList<>();
        for (Player p : players) {
            if (p != null
                    && p.isOnline()
                    && !p.isDead()
                    && (downedService == null || !downedService.isDowned(p.getUniqueId()))
                    && (smokeStealthPredicate == null || !smokeStealthPredicate.test(p.getUniqueId()))
                    && isInsideArena(p.getLocation())
                    && aoe.contains(p.getLocation())) {
                out.add(p);
            }
        }
        return out;
    }

    private void despawnActivePillars(World world) {
        Set<UUID> wereUnloaded = new java.util.HashSet<>(unloadedPillarUuids);
        if (world == null) {
            activePillarUuids.clear();
            activePillarRefs.clear();
            unloadedPillarUuids.clear();
            orphanedPillarUuids.addAll(wereUnloaded);
            return;
        }
        Set<UUID> tracked = new java.util.HashSet<>(activePillarUuids);
        tracked.addAll(unloadedPillarUuids);
        for (UUID pillarId : tracked) {
            Entity e = safeGetEntity(pillarId);
            if (e != null) {
                e.remove();
            } else if (wereUnloaded.contains(pillarId)) {
                // Unloaded at despawn time: the persistent pillar survives in the saved
                // chunk. Retain its UUID as an orphan so the load handler removes it on
                // reload instead of leaving it in the world forever.
                orphanedPillarUuids.add(pillarId);
            }
        }
        activePillarUuids.clear();
        activePillarRefs.clear();
        unloadedPillarUuids.clear();
    }

    private void enforceSummonedMinionsInArena(Location home) {
        if (summonedMinionUuids.isEmpty() || Bukkit.getServer() == null) {
            return;
        }
        for (UUID minionId : List.copyOf(summonedMinionUuids)) {
            if (unloadedMinionUuids.contains(minionId)) {
                continue;
            }
            Entity e = Bukkit.getEntity(minionId);
            if (!(e instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                summonedMinionUuids.remove(minionId);
                continue;
            }
            if (home != null && !isInsideArena(living.getLocation())) {
                if (living instanceof Mob mob) {
                    mob.setTarget(null);
                }
                living.teleport(home);
                continue;
            }
            if (living instanceof Mob mob) {
                LivingEntity target = mob.getTarget();
                if (target != null
                        && (!isInsideArena(target.getLocation())
                                || (target instanceof Player tp
                                        && ((downedService != null && downedService.isDowned(tp.getUniqueId()))
                                                || (smokeStealthPredicate != null
                                                        && smokeStealthPredicate.test(tp.getUniqueId())))))) {
                    mob.setTarget(null);
                }
            }
        }
    }

    private void despawnSummonedMinions(World world) {
        if (world == null || Bukkit.getServer() == null) {
            summonedMinionUuids.clear();
            unloadedMinionUuids.clear();
            return;
        }
        Set<UUID> tracked = new java.util.HashSet<>(summonedMinionUuids);
        tracked.addAll(unloadedMinionUuids);
        for (UUID minionId : tracked) {
            Entity e = safeGetEntity(minionId);
            if (e != null) {
                e.remove();
            }
        }
        summonedMinionUuids.clear();
        unloadedMinionUuids.clear();
    }

    private RaidBetterModel.Bridge modelBridge() {
        RaidBetterModel.Bridge custom = this.modelBridge;
        return custom != null ? custom : RaidBetterModel.bridge();
    }

    private void scheduleBossModelAttach(LivingEntity boss, RaidBossArchetype archetype) {
        if (boss == null || archetype == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        var scheduler = Bukkit.getScheduler();
        if (scheduler == null) {
            return;
        }
        UUID bossId = boss.getUniqueId();
        try {
            scheduler.runTaskLater(
                    plugin,
                    () -> {
                        if (boss.isValid()
                                && !boss.isDead()
                                && Objects.equals(this.activeBossUuid, bossId)) {
                            modelBridge()
                                    .attach(plugin, boss, archetype.modelId(), archetype.modelScale());
                        }
                    },
                    1L);
        } catch (IllegalPluginAccessException ignored) {
            // Plugin disabled during shutdown race
        }
    }

    private void scheduleBossModelDetach(UUID bossId, long delayTicks) {
        if (bossId == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        var scheduler = Bukkit.getScheduler();
        if (scheduler == null) {
            return;
        }
        try {
            scheduler.runTaskLater(plugin, () -> modelBridge().detach(bossId), Math.max(1L, delayTicks));
        } catch (IllegalPluginAccessException ignored) {
            // Plugin disabled during shutdown race
        }
    }

    private LivingEntity resolveActiveBossEntity() {
        UUID id = this.activeBossUuid;
        if (id == null) {
            return null;
        }
        if (Bukkit.getServer() != null) {
            try {
                Entity found = Bukkit.getEntity(id);
                if (found instanceof LivingEntity living && living.isValid() && !living.isDead()) {
                    return living;
                }
            } catch (RuntimeException ignored) {
                // Headless mock server safety
            }
        }
        WeakReference<LivingEntity> ref = this.activeBossRef;
        LivingEntity cached = ref != null ? ref.get() : null;
        if (cached != null
                && Objects.equals(cached.getUniqueId(), id)
                && cached.isValid()
                && !cached.isDead()) {
            return cached;
        }
        return null;
    }

    static long abilityClipDurationNanos(String clip) {
        if (clip == null) {
            return MELEE_CLIP_COOLDOWN_NANOS;
        }
        return switch (clip) {
            case RaidBossArchetype.CLIP_OVERHEAT,
                    RaidBossArchetype.CLIP_PHASE2,
                    RaidBossArchetype.CLIP_DEATH -> 2_000_000_000L;
            case RaidBossArchetype.CLIP_SUMMON, RaidBossArchetype.CLIP_STUN -> 1_800_000_000L;
            case RaidBossArchetype.CLIP_VOID_PULL -> 1_600_000_000L;
            case RaidBossArchetype.CLIP_SLAM -> 1_500_000_000L;
            case RaidBossArchetype.CLIP_CAST -> 1_300_000_000L;
            case RaidBossArchetype.CLIP_BLINK_SLASH -> 1_200_000_000L;
            default -> MELEE_CLIP_COOLDOWN_NANOS;
        };
    }

    private void playAbilityClip(
            LivingEntity boss, RaidBossArchetype archetype, String clip, boolean holdLast) {
        playAbilityClip(boss, archetype, clip, holdLast, System.nanoTime());
    }

    void playAbilityClip(
            LivingEntity boss,
            RaidBossArchetype archetype,
            String clip,
            boolean holdLast,
            long nowWallNanos) {
        if (boss == null || archetype == null || clip == null || clip.isBlank()) {
            return;
        }
        long lockUntil = nowWallNanos + abilityClipDurationNanos(clip);
        if (lockUntil > this.meleeSuppressedUntilWallNanos) {
            this.meleeSuppressedUntilWallNanos = lockUntil;
        }
        modelBridge().play(plugin, boss, archetype.modelId(), clip, holdLast);
    }

    long meleeSuppressedUntilWallNanos() {
        return this.meleeSuppressedUntilWallNanos;
    }

    void maybePlayBossMeleeClip(LivingEntity boss, long nowNanos) {
        RaidBossArchetype arch = this.activeArchetype;
        if (boss == null || arch == null || !isBossActive() || hasActiveTelegraph()) {
            return;
        }
        if (nowNanos < this.meleeSuppressedUntilWallNanos) {
            return;
        }
        this.meleeSuppressedUntilWallNanos = nowNanos + MELEE_CLIP_COOLDOWN_NANOS;
        modelBridge().play(plugin, boss, arch.modelId(), arch.meleeAttackClip(), false);
    }

    private void clearState() {
        // B-275: ボス消失時は体勢ビューをレジストリから必ず除去する。
        if (activeBossUuid != null) {
            BossStanceRegistry.remove(activeBossUuid);
        }
        if (stanceBridge != null) {
            stanceBridge.reset(System.nanoTime() / 1_000_000L);
        }
        activeBossUuid = null;
        activeBossRef = null;
        meleeSuppressedUntilWallNanos = 0L;
        suppressingAbilityDamageClip = false;
        lastBossPlayerAttacker = null;
        activeWorld = null;
        activeRunId = null;
        activeTier = null;
        activePartySize = 1;
        activeArchetype = null;
        bossSpawnLocation = null;
        arenaMinX = Double.NEGATIVE_INFINITY;
        arenaMaxX = Double.POSITIVE_INFINITY;
        arenaMinZ = Double.NEGATIVE_INFINITY;
        arenaMaxZ = Double.POSITIVE_INFINITY;
        frenzyMutatorActive = false;
        safeZones = List.of();
        bossMaxHp = 0.0;
        activeBossVirtualMaxHp = 0.0;
        activeBossPhysicalMaxHp = 0.0;
        hpScale = 1.0;
        bossCurrentHp = 0.0;
        bossPhase = 1;
        bossActive = false;
        bossDefeated = false;
        pillar66Triggered = false;
        pillar33Triggered = false;
        phase2Triggered = false;
        breakWindowUntilNanos = 0L;
        overheatUntilNanos = 0L;
        lastTitanSlamNanos = 0L;
        lastVoidBlinkNanos = 0L;
        lastVoidPullNanos = 0L;
        activeTelegraph = null;
        bloodMoonMutatorActive = false;
        glassCannonMutatorActive = false;
        rewardPaid.set(false);
        bossDamageByPlayer.clear();
        activePillarUuids.clear();
        activePillarRefs.clear();
        unloadedPillarUuids.clear();
        orphanedPillarUuids.clear();
        summonedMinionUuids.clear();
        unloadedMinionUuids.clear();
        bossTemporarilyUnloaded.set(false);
        telegraphImpactNowNanos = 0L;
    }

    private World resolveWorld(World candidate) {
        if (candidate != null) {
            return candidate;
        }
        if (activeWorld != null) {
            return activeWorld;
        }
        return Bukkit.getServer() != null ? Bukkit.getWorld(config.worldName()) : null;
    }

    private List<Player> arenaPlayersNear(World world, Location center, double radius) {
        if (world == null || center == null) {
            return List.of();
        }
        double r2 = radius * radius;
        List<Player> out = new ArrayList<>();
        for (Player p : world.getPlayers()) {
            if (p != null
                    && p.isOnline()
                    && !p.isDead()
                    && (downedService == null || !downedService.isDowned(p.getUniqueId()))
                    && (smokeStealthPredicate == null || !smokeStealthPredicate.test(p.getUniqueId()))
                    && isInsideArena(p.getLocation())
                    && p.getLocation().distanceSquared(center) <= r2) {
                out.add(p);
            }
        }
        return out;
    }

    private void acquireArenaChunkTickets(
            World world, RaidBuildPlan plan, RaidBossSpawn spawn, double halfExtent) {
        if (world == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        int minCx;
        int maxCx;
        int minCz;
        int maxCz;
        if (plan != null && plan.bossArenaCell() != null) {
            RaidLayout layout = plan.layout();
            RaidCell cell = plan.bossArenaCell();
            int stride = Math.max(1, layout.cellStride());
            int ox = RaidCoordinates.slotOriginX(cell.floor(), cell.x(), stride, layout.floorSeparationX());
            int oz = RaidCoordinates.slotOriginZ(cell.z(), stride);
            minCx = Math.floorDiv(ox, 16);
            maxCx = Math.floorDiv(ox + stride - 1, 16);
            minCz = Math.floorDiv(oz, 16);
            maxCz = Math.floorDiv(oz + stride - 1, 16);
        } else {
            minCx = Math.floorDiv((int) Math.floor(spawn.centerX() - halfExtent), 16);
            maxCx = Math.floorDiv((int) Math.floor(spawn.centerX() + halfExtent), 16);
            minCz = Math.floorDiv((int) Math.floor(spawn.centerZ() - halfExtent), 16);
            maxCz = Math.floorDiv((int) Math.floor(spawn.centerZ() + halfExtent), 16);
        }
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                long key = (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
                if (bossTicketedChunks.add(key)) {
                    try {
                        world.addPluginChunkTicket(cx, cz, plugin);
                    } catch (RuntimeException ex) {
                        bossTicketedChunks.remove(key);
                        plugin.getLogger()
                                .log(
                                        Level.WARNING,
                                        "Failed to acquire boss arena chunk ticket (" + cx + "," + cz + ")",
                                        ex);
                    }
                }
            }
        }
    }

    private void releaseBossChunkTickets(World world) {
        if (bossTicketedChunks.isEmpty()) {
            return;
        }
        List<Long> keys = new ArrayList<>(bossTicketedChunks);
        bossTicketedChunks.clear();
        if (world == null || Bukkit.getServer() == null) {
            return;
        }
        for (long key : keys) {
            int cx = (int) (key >> 32);
            int cz = (int) key;
            try {
                world.removePluginChunkTicket(cx, cz, plugin);
            } catch (RuntimeException ignored) {
                // Best effort release in tests/shutdown
            }
        }
    }

    private int despawnTrackedMinions(World world) {
        if (summonedMinionUuids.isEmpty() && unloadedMinionUuids.isEmpty()) {
            return 0;
        }
        List<UUID> ids = new ArrayList<>(summonedMinionUuids);
        ids.addAll(unloadedMinionUuids);
        int removed = 0;
        if (world != null && Bukkit.getServer() != null) {
            for (UUID id : ids) {
                Entity e = Bukkit.getEntity(id);
                if (e != null) {
                    e.remove();
                    removed++;
                }
            }
        }
        summonedMinionUuids.clear();
        unloadedMinionUuids.clear();
        return removed;
    }

    private void notifyArenaPlayers(World world, String message, NamedTextColor color) {
        if (world == null) {
            return;
        }
        for (Player p : world.getPlayers()) {
            if (p != null && p.isOnline() && isInsideArena(p.getLocation())) {
                RaidActionBarCompat.show("FuguRaid", p, Component.text(message, color));
            }
        }
    }

    /**
     * High-contrast bold yellow warning on action bar so heavy-attack alerts remain sharp and
     * legible even when viewed directly over translucent crimson ground AoE decals.
     */
    private void notifyArenaTelegraphWarning(World world, String message) {
        if (world == null) {
            return;
        }
        Component banner = Component.text(message, NamedTextColor.YELLOW, TextDecoration.BOLD);
        for (Player p : world.getPlayers()) {
            if (p != null && p.isOnline() && isInsideArena(p.getLocation())) {
                RaidActionBarCompat.show("FuguRaid", p, banner);
            }
        }
    }

    private static void notifyRaidWorldPlayers(World world, String message, NamedTextColor color) {
        if (world == null) {
            return;
        }
        for (Player p : world.getPlayers()) {
            if (p != null && p.isOnline()) {
                RaidActionBarCompat.show("FuguRaid", p, Component.text(message, color));
            }
        }
    }

    private double physicalToVirtualHp(double physicalHp) {
        if (!Double.isFinite(physicalHp) || physicalHp <= 0.0) {
            return 0.0;
        }
        double vMax = this.activeBossVirtualMaxHp > 0.0 ? this.activeBossVirtualMaxHp : this.bossMaxHp;
        double pMax = this.activeBossPhysicalMaxHp;
        if (vMax <= 0.0) {
            return Math.max(0.0, physicalHp);
        }
        if (pMax <= 0.0 || pMax >= vMax) {
            return Math.min(vMax, Math.max(0.0, physicalHp));
        }
        return Math.min(vMax, Math.max(0.0, (physicalHp / pMax) * vMax));
    }

    private static double remainingPhysicalHealth(LivingEntity living) {
        double hp = Double.isFinite(living.getHealth()) ? Math.max(0.0, living.getHealth()) : 0.0;
        double absorption =
                Double.isFinite(living.getAbsorptionAmount())
                        ? Math.max(0.0, living.getAbsorptionAmount())
                        : 0.0;
        return hp + absorption;
    }

    private double clampDamageToRemainingVirtualHealth(Entity victim, double rawVirtualDamage) {
        if (!Double.isFinite(rawVirtualDamage) || rawVirtualDamage <= 0.0) {
            return 0.0;
        }
        if (!(victim instanceof LivingEntity living)) {
            return rawVirtualDamage;
        }
        double scale = this.hpScale;
        double remPhys = remainingPhysicalHealth(living);
        double remVirtual = (scale > 0.0 && scale < 1.0) ? (remPhys / scale) : remPhys;
        return Math.min(rawVirtualDamage, remVirtual);
    }

    static double clampDamageToRemainingHealth(Entity victim, double rawDamage) {
        if (!Double.isFinite(rawDamage) || rawDamage <= 0.0) {
            return 0.0;
        }
        if (!(victim instanceof LivingEntity living)) {
            return rawDamage;
        }
        double hp = Double.isFinite(living.getHealth()) ? Math.max(0.0, living.getHealth()) : 0.0;
        double absorption =
                Double.isFinite(living.getAbsorptionAmount())
                        ? Math.max(0.0, living.getAbsorptionAmount())
                        : 0.0;
        return Math.min(rawDamage, hp + absorption);
    }

    static UUID resolvePlayerAttackerUuid(Entity damager) {
        if (damager == null) {
            return null;
        }
        Entity sourceEntity = resolveDirectAttackerEntity(damager);
        if (sourceEntity == null) {
            return null;
        }
        if (sourceEntity instanceof Player player) {
            return player.getUniqueId();
        }
        if (sourceEntity instanceof Tameable tameable && tameable.isTamed()) {
            UUID ownerUuid = tameable.getOwnerUniqueId();
            if (ownerUuid != null) {
                return ownerUuid;
            }
            AnimalTamer owner = tameable.getOwner();
            if (owner != null) {
                return owner.getUniqueId();
            }
        }
        PersistentDataContainer pdc = sourceEntity.getPersistentDataContainer();
        if (pdc != null) {
            String raw = pdc.get(NECRO_MINION_OWNER_KEY, PersistentDataType.STRING);
            if (raw == null || raw.isBlank()) {
                raw = pdc.get(NECRO_MINION_OWNER_LEGACY_KEY, PersistentDataType.STRING);
            }
            if (raw != null && !raw.isBlank()) {
                try {
                    return UUID.fromString(raw.trim());
                } catch (IllegalArgumentException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    static Entity resolveDirectAttackerEntity(Entity damager) {
        if (damager instanceof Projectile projectile) {
            ProjectileSource shooter = projectile.getShooter();
            if (shooter instanceof Entity shooterEntity) {
                return shooterEntity;
            }
        } else if (damager instanceof AreaEffectCloud cloud) {
            ProjectileSource source = cloud.getSource();
            if (source instanceof Entity sourceEntity) {
                return sourceEntity;
            }
        }
        return damager;
    }
}
