package dev.fugu.raid;

import dev.fugu.raid.actionbar.RaidActionBarCompat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AbstractSkeleton;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.PiglinAbstract;
import org.bukkit.entity.Pillager;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Raider;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.entity.Vindicator;
import org.bukkit.entity.Zombie;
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
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.LingeringPotionSplashEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.scheduler.BukkitTask;

/**
 * Main-thread-only P5 raid mob lifecycle service and Bukkit event listener.
 *
 * <p>Manages strict tag+PDC ownership (P0-05), {@link CreatureSpawnEvent.SpawnReason#CUSTOM}
 * spawning for all 11 catalog archetypes (P1-07), sunburn/friendly-fire/projectile hygiene
 * (P1-06/P1-07), active-run-only kill loot drops with double-payout prevention (P0-06/P1-08),
 * safe-zone target &amp; intrusion blocking (P1-09), and idempotent owned-entity cleanup including
 * chunk-reload sweeps (P0-05/P1-08).
 */
public final class RaidMobService implements Listener {
    public static final String RAID_MOB_TAG = "fugu_raid_mob";
    public static final String RAID_ELITE_TAG = "fugu_raid_elite";
    public static final NamespacedKey MOB_RUN_ID_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:raid_mob_run_id"));
    public static final NamespacedKey MOB_ARCHETYPE_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:raid_mob_archetype"));
    public static final NamespacedKey ZERO_WEAPON_DAMAGE_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:raid_weapon_zero_damage"));
    public static final NamespacedKey MOB_HP_SCALE_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:raid_mob_hp_scale"));
    static final double DEFAULT_SPIGOT_MAX_HEALTH = 1024.0;

    public static final int MAX_REINFORCEMENTS_PER_RUN = 6;
    public static final int REINFORCEMENTS_PER_ALARM = 2;
    private static final long ALARM_BANNER_DURATION_NANOS = 10_000_000_000L;
    private static final long CASTER_PULSE_COOLDOWN_NANOS = 6_000_000_000L;
    private static final long SAFE_ZONE_CHECK_PERIOD_TICKS = 10L;

    /** Inclusive block-coordinate bounding box covering one safe room slot (room + stubs). */
    public record SafeZoneBox(int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        public boolean contains(int blockX, int blockY, int blockZ) {
            return blockX >= minX
                    && blockX <= maxX
                    && blockY >= minY
                    && blockY <= maxY
                    && blockZ >= minZ
                    && blockZ <= maxZ;
        }

        public boolean contains(Location location) {
            if (location == null) {
                return false;
            }
            return contains(location.getBlockX(), location.getBlockY(), location.getBlockZ());
        }
    }

    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final Map<UUID, Location> homeLocations = new ConcurrentHashMap<>();
    private final Set<UUID> trackedMobs = ConcurrentHashMap.newKeySet();
    private final Set<UUID> paidMobUuids = ConcurrentHashMap.newKeySet();
    private final Set<Long> ticketedChunks = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> alarmEngagedAtNanos = new ConcurrentHashMap<>();
    private final Set<UUID> alarmTriggeredMobs = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> casterCooldownUntilNanos = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> lastPlayerAttackerByMob = new ConcurrentHashMap<>();
    private final AtomicInteger reinforcementCount = new AtomicInteger(0);
    private final AtomicLong dropSeq = new AtomicLong(0L);

    private volatile RaidRunService runService;
    private volatile RaidDownedService downedService;
    private volatile RaidMvpTracker mvpTracker;
    private volatile java.util.function.Predicate<UUID> smokeStealthPredicate;
    private volatile World activeWorld;
    private volatile String activeSpawnRunId;
    private volatile RaidTier activeTier;
    private volatile int activePartySize = 1;
    private volatile double bonusAttackMultiplier = 1.0;
    private volatile boolean frenzyMutatorActive;
    private volatile boolean eliteSurgeMutatorActive;
    private volatile boolean bloodMoonMutatorActive;
    private volatile boolean glassCannonMutatorActive;
    private volatile long alarmActiveUntilNanos;
    private volatile List<SafeZoneBox> safeZones = List.of();
    /** Safe-zone box -> owning cell (parallel to {@link #safeZones}); used for per-EXIT release. */
    private volatile Map<SafeZoneBox, RaidCell> safeZoneCells = Map.of();
    /**
     * B-230 §3.2: primary-extraction attempts by EXIT cell. While a cell has at least one
     * attempt, mob targeting/damage/intruder-return protection for that EXIT cell only is
     * suspended; other safe zones (and PvP, handled elsewhere) are unaffected.
     */
    private final Map<RaidCell, java.util.Set<UUID>> primaryExtractAttemptsByCell =
            new ConcurrentHashMap<>();
    private volatile int plannedCount;
    private volatile boolean dropsAllowed;
    private volatile BukkitTask safeZoneTask;

    public RaidMobService(JavaPlugin plugin, RaidConfig config) {
        this(plugin, config, null);
    }

    public RaidMobService(JavaPlugin plugin, RaidConfig config, RaidRunService runService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.runService = runService;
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

    public void clearTargetIfTargeting(UUID playerId, Location center, double radius) {
        if (playerId == null || center == null) {
            return;
        }
        World world = resolveRaidWorld(activeWorld);
        if (world == null) {
            return;
        }
        double r2 = radius * radius;
        List<LivingEntity> entities = world.getLivingEntities();
        if (entities == null || entities.isEmpty()) {
            return;
        }
        for (LivingEntity entity : List.copyOf(entities)) {
            if (entity instanceof Mob mob
                    && isOwnedRaidMob(entity)
                    && mob.isValid()
                    && !mob.isDead()) {
                LivingEntity target = mob.getTarget();
                Location mLoc = mob.getLocation();
                if (target != null
                        && playerId.equals(target.getUniqueId())
                        && mLoc != null
                        && mLoc.getWorld() != null
                        && mLoc.getWorld().equals(center.getWorld())
                        && mLoc.distanceSquared(center) <= r2) {
                    mob.setTarget(null);
                }
            }
        }
    }

    /**
     * Returns {@code true} only when {@code entity} carries BOTH the {@code fugu_raid_mob}
     * scoreboard tag AND non-blank {@code fugu_raid:raid_mob_run_id} +
     * {@code fugu_raid:raid_mob_archetype} PDC keys (P0-05).
     */
    public static boolean isOwnedRaidMob(Entity entity) {
        if (entity == null || entity instanceof Player || entity instanceof ArmorStand) {
            return false;
        }
        Set<String> tags = entity.getScoreboardTags();
        if (tags == null || !tags.contains(RAID_MOB_TAG)) {
            return false;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        String runId = pdc.get(MOB_RUN_ID_KEY, PersistentDataType.STRING);
        String archetypeId = pdc.get(MOB_ARCHETYPE_KEY, PersistentDataType.STRING);
        return runId != null
                && !runId.isBlank()
                && archetypeId != null
                && !archetypeId.isBlank();
    }

    /** Returns {@code true} only when {@code entity} is a projectile tagged with a raid runId. */
    public static boolean isOwnedProjectile(Entity entity) {
        if (!(entity instanceof Projectile)) {
            return false;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        String runId = pdc.get(MOB_RUN_ID_KEY, PersistentDataType.STRING);
        return runId != null && !runId.isBlank();
    }

    /**
     * Returns {@code true} only when {@code entity} is an {@link AreaEffectCloud} or
     * {@link ExperienceOrb} carrying a non-blank {@code fugu_raid:raid_mob_run_id} PDC tag
     * (P1-06). Untagged clouds and XP orbs are never considered raid-owned.
     */
    public static boolean isOwnedCloudOrOrb(Entity entity) {
        if (!(entity instanceof AreaEffectCloud || entity instanceof ExperienceOrb)) {
            return false;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        String runId = pdc.get(MOB_RUN_ID_KEY, PersistentDataType.STRING);
        return runId != null && !runId.isBlank();
    }

    /** Returns {@code true} if the ground {@link Item} carries player self-drop PDC metadata. */
    public static boolean isPendingSelfDrop(Item itemEntity) {
        return RaidLootTag.isSelfDrop(itemEntity);
    }

    public static String mobRunId(Entity entity) {
        if (entity == null) {
            return null;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        return pdc == null ? null : pdc.get(MOB_RUN_ID_KEY, PersistentDataType.STRING);
    }

    public static RaidMobArchetype mobArchetype(Entity entity) {
        if (entity == null) {
            return null;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc == null) {
            return null;
        }
        String id = pdc.get(MOB_ARCHETYPE_KEY, PersistentDataType.STRING);
        return RaidMobArchetype.fromId(id);
    }

    /**
     * Computes safe-zone bounding boxes for all {@code ENTRANCE}, {@code ELEVATOR}, {@code EXIT},
     * and {@code SECONDARY_EXIT} cells across the full slot volume
     * {@code [ox..ox+S-1, floorY..floorY+height+1, oz..oz+S-1]} (P1-09).
     */
    public static List<SafeZoneBox> computeSafeZones(
            RaidLayout layout, int floorY, int interiorHeight) {
        if (layout == null) {
            return List.of();
        }
        int stride = layout.cellStride();
        int sepX = layout.floorSeparationX();
        int minY = floorY;
        int maxY = floorY + Math.max(0, interiorHeight) + 1;
        List<SafeZoneBox> boxes = new ArrayList<>();
        for (RaidCell cell : layout.cells()) {
            if (!isSafeRoomType(layout.type(cell))) {
                continue;
            }
            int ox = RaidCoordinates.slotOriginX(cell.floor(), cell.x(), stride, sepX);
            int oz = RaidCoordinates.slotOriginZ(cell.z(), stride);
            boxes.add(new SafeZoneBox(ox, ox + stride - 1, minY, maxY, oz, oz + stride - 1));
        }
        return List.copyOf(boxes);
    }

    public static List<SafeZoneBox> computeSafeZones(RaidLayout layout, RaidBuildPlan plan) {
        if (layout == null || plan == null) {
            return List.of();
        }
        RaidBuildBounds moduleBounds = plan.moduleBounds();
        int minY = moduleBounds.minY();
        int interiorHeight = Math.max(0, moduleBounds.maxY() - minY - 1);
        return computeSafeZones(layout, minY, interiorHeight);
    }

    public static boolean isSafeRoomType(RaidModuleType type) {
        return type == RaidModuleType.ENTRANCE
                || type == RaidModuleType.ELEVATOR
                || type == RaidModuleType.EXIT
                || type == RaidModuleType.SECONDARY_EXIT;
    }

    /**
     * Spawns all planned P5 mobs for an active run ({@code allowDrops = true}) on the main thread.
     */
    public int spawnPlannedMobs(
            World world, RaidLayout layout, RaidBuildPlan plan, String runId) {
        return spawnPlannedMobs(world, layout, plan, runId, true);
    }

    /**
     * Spawns all planned P5 mobs on the main thread using {@link CreatureSpawnEvent.SpawnReason#CUSTOM}.
     *
     * <p>Clears prior run tracking, computes safe-zone boxes, spawns each planned non-safe mob,
     * stores its home location, and starts the 10-tick safe-zone enforcement task.
     */
    public int spawnPlannedMobs(
            World world,
            RaidLayout layout,
            RaidBuildPlan plan,
            String runId,
            boolean allowDrops) {
        return spawnPlannedMobs(world, layout, plan, runId, allowDrops, null, 1);
    }

    public int spawnPlannedMobs(
            World world,
            RaidLayout layout,
            RaidBuildPlan plan,
            String runId,
            boolean allowDrops,
            RaidTier tier,
            int partySize) {
        return spawnPlannedMobs(
                world,
                layout,
                plan,
                runId,
                allowDrops,
                tier,
                partySize,
                this.frenzyMutatorActive,
                this.eliteSurgeMutatorActive);
    }

    public int spawnPlannedMobs(
            World world,
            RaidLayout layout,
            RaidBuildPlan plan,
            String runId,
            boolean allowDrops,
            RaidTier tier,
            int partySize,
            boolean frenzyActive,
            boolean eliteSurgeActive) {
        return spawnPlannedMobs(
                world,
                layout,
                plan,
                runId,
                allowDrops,
                tier,
                partySize,
                frenzyActive,
                eliteSurgeActive,
                this.bloodMoonMutatorActive,
                this.glassCannonMutatorActive);
    }

    public int spawnPlannedMobs(
            World world,
            RaidLayout layout,
            RaidBuildPlan plan,
            String runId,
            boolean allowDrops,
            RaidTier tier,
            int partySize,
            boolean frenzyActive,
            boolean eliteSurgeActive,
            boolean bloodMoonActive,
            boolean glassCannonActive) {
        if (world == null || layout == null || plan == null || runId == null || runId.isBlank()) {
            return 0;
        }
        stopSafeZoneTask();
        purgeOwnedEntities(world, false);
        this.frenzyMutatorActive = frenzyActive;
        this.eliteSurgeMutatorActive = eliteSurgeActive;
        this.bloodMoonMutatorActive = bloodMoonActive;
        this.glassCannonMutatorActive = glassCannonActive;

        List<SafeZoneBox> computedZones = computeSafeZones(layout, plan);
        this.safeZones = computedZones;
        // Parallel box->cell mapping in the same filtered-cell order as computeSafeZones.
        Map<SafeZoneBox, RaidCell> zoneCells = new LinkedHashMap<>();
        List<RaidCell> safeCells = new ArrayList<>();
        for (RaidCell cell : layout.cells()) {
            if (isSafeRoomType(layout.type(cell))) {
                safeCells.add(cell);
            }
        }
        for (int i = 0; i < Math.min(computedZones.size(), safeCells.size()); i++) {
            zoneCells.put(computedZones.get(i), safeCells.get(i));
        }
        this.safeZoneCells = zoneCells;
        this.activeWorld = world;
        this.activeSpawnRunId = runId;
        this.activeTier = tier;
        this.activePartySize = Math.max(1, partySize);
        this.plannedCount = plan.mobSpawns().size();
        this.dropsAllowed = allowDrops;
        clearRoleTracking();

        int spawned = 0;
        Set<Integer> surgeFloorPromoted = new java.util.HashSet<>();
        double initialExtraMult =
                (frenzyMutatorActive ? 1.15 : 1.0)
                        * (bloodMoonMutatorActive ? RaidMutator.BLOOD_MOON_ATK_MULTIPLIER : 1.0)
                        * bonusAttackMultiplier;
        boolean applyFrenzySpeed = frenzyMutatorActive;
        for (RaidMobSpec spec : plan.mobSpawns()) {
            if (spec == null || isInSafeZoneCoords(computedZones, spec.x(), spec.y(), spec.z())) {
                continue;
            }
            RaidMobArchetype archetype = spec.archetype();
            if (eliteSurgeMutatorActive
                    && !archetype.elite()
                    && surgeFloorPromoted.add(spec.floor())) {
                RaidFloorTheme theme = RaidFloorTheme.forFloor(spec.floor(), layout.floorCount());
                if (theme == RaidFloorTheme.ABYSS_SANCTUM || (tier == RaidTier.TIER_4 && spec.floor() >= layout.floorCount() - 1)) {
                    archetype = RaidMobArchetype.ELITE_ABYSS_REAPER;
                } else if (theme == RaidFloorTheme.VAULT_FORGE || tier == RaidTier.TIER_3 || spec.floor() >= layout.floorCount() - 1) {
                    archetype = RaidMobArchetype.ELITE_FORGE_CHAMPION;
                } else {
                    archetype = RaidMobArchetype.ELITE_VAULT_KNIGHT;
                }
            }
            Class<? extends Entity> rawClass = archetype.entityType().getEntityClass();
            if (rawClass == null || !LivingEntity.class.isAssignableFrom(rawClass)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Class<? extends LivingEntity> entityClass = (Class<? extends LivingEntity>) rawClass;
            Location spawnLoc = new Location(world, spec.x() + 0.5, spec.y(), spec.z() + 0.5);
            acquireChunkTicket(world, Math.floorDiv(spec.x(), 16), Math.floorDiv(spec.z(), 16));
            try {
                int effectivePartySize = Math.max(1, partySize);
                RaidMobArchetype finalArchetype = archetype;
                LivingEntity entity =
                        world.spawn(
                                spawnLoc,
                                entityClass,
                                CreatureSpawnEvent.SpawnReason.CUSTOM,
                                spawnedEntity -> {
                                    configureMob(
                                            spawnedEntity,
                                            finalArchetype,
                                            runId,
                                            tier,
                                            effectivePartySize,
                                            initialExtraMult);
                                    if (applyFrenzySpeed) {
                                        applyFrenzyEffect(spawnedEntity);
                                    }
                                });
                if (entity != null && entity.isValid() && !entity.isDead()) {
                    UUID mobUuid = entity.getUniqueId();
                    trackedMobs.add(mobUuid);
                    homeLocations.put(mobUuid, spawnLoc.clone());
                    spawned++;
                }
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "Failed to spawn raid mob "
                                        + archetype.id()
                                        + " at "
                                        + spec.x()
                                        + ","
                                        + spec.y()
                                        + ","
                                        + spec.z(),
                                ex);
            }
        }
        startSafeZoneTask(world);
        return spawned;
    }

    /** Applies all required P1-07 / Catalog 5.1 attributes, safety flags, tags, PDC, and gear. */
    static void configureMob(LivingEntity entity, RaidMobArchetype archetype, String runId) {
        configureMob(entity, archetype, runId, null, 1);
    }

    static void configureMob(
            LivingEntity entity,
            RaidMobArchetype archetype,
            String runId,
            RaidTier tier,
            int partySize) {
        configureMob(entity, archetype, runId, tier, partySize, 1.0);
    }

    static void configureMob(
            LivingEntity entity,
            RaidMobArchetype archetype,
            String runId,
            RaidTier tier,
            int partySize,
            double extraAttackMultiplier) {
        Objects.requireNonNull(entity, "entity");
        Objects.requireNonNull(archetype, "archetype");
        Objects.requireNonNull(runId, "runId");

        entity.addScoreboardTag(RAID_MOB_TAG);
        if (archetype.elite()) {
            entity.addScoreboardTag(RAID_ELITE_TAG);
        }

        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc != null) {
            pdc.set(MOB_RUN_ID_KEY, PersistentDataType.STRING, runId);
            pdc.set(MOB_ARCHETYPE_KEY, PersistentDataType.STRING, archetype.id());
        }

        entity.customName(Component.text(archetype.jaName()));
        entity.setCustomNameVisible(archetype.elite());
        entity.setCanPickupItems(false);
        entity.setPersistent(false);
        entity.setRemoveWhenFarAway(false);

        if (archetype.nonBaby() && entity instanceof Ageable ageable) {
            ageable.setAdult();
        }
        if (entity instanceof Zombie zombie) {
            if (archetype.nonBaby()) {
                zombie.setAdult();
            }
            zombie.setCanBreakDoors(false);
            if (archetype.preventSunburn()) {
                zombie.setShouldBurnInDay(false);
            }
        }
        if (entity instanceof AbstractSkeleton skeleton && archetype.preventSunburn()) {
            skeleton.setShouldBurnInDay(false);
        }
        if (archetype.immuneToZombification() && entity instanceof PiglinAbstract piglin) {
            piglin.setImmuneToZombification(true);
        }
        if (archetype.raiderNonPatrol() && entity instanceof Raider raider) {
            raider.setPatrolLeader(false);
            raider.setCanJoinRaid(false);
            raider.setPatrolTarget(null);
        }
        if (entity instanceof Vindicator vindicator) {
            vindicator.setJohnny(false);
        }
        if (entity instanceof Pillager pillager && pillager.getInventory() != null) {
            pillager.getInventory().clear();
        }
        if (entity instanceof Mob mob) {
            mob.setLootTable(null);
            mob.clearActivePotionEffects();
        }

        double effectiveHp =
                tier == null
                        ? archetype.maxHp()
                        : RaidDifficultyMath.mobMaxHp(archetype, tier, partySize);
        double baseScaledAtk =
                tier == null
                        ? archetype.attackDamage()
                        : RaidDifficultyMath.mobAttackDamage(archetype, tier, partySize);
        double effectiveAtk =
                baseScaledAtk * (Double.isFinite(extraAttackMultiplier) && extraAttackMultiplier > 0.0 ? extraAttackMultiplier : 1.0);

        double physicalMaxHp = applyClampedMaxHealth(entity, effectiveHp);
        if (pdc != null) {
            if (effectiveHp > physicalMaxHp && physicalMaxHp > 0.0) {
                pdc.set(MOB_HP_SCALE_KEY, PersistentDataType.DOUBLE, physicalMaxHp / effectiveHp);
            } else {
                pdc.remove(MOB_HP_SCALE_KEY);
            }
        }

        AttributeInstance attackAttr = entity.getAttribute(Attribute.ATTACK_DAMAGE);
        if (attackAttr != null) {
            attackAttr.setBaseValue(effectiveAtk);
        }

        double kbRes = archetype.role().knockbackResistance();
        if (kbRes > 0.0) {
            AttributeInstance kbAttr = entity.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
            if (kbAttr != null) {
                kbAttr.setBaseValue(kbRes);
            }
        }

        EntityEquipment equipment = entity.getEquipment();
        if (equipment != null) {
            equipment.clear();
            equipment.setHelmet(
                    archetype.helmet() != null ? new ItemStack(archetype.helmet()) : null);
            equipment.setChestplate(
                    archetype.chestplate() != null ? new ItemStack(archetype.chestplate()) : null);
            equipment.setLeggings(
                    archetype.leggings() != null ? new ItemStack(archetype.leggings()) : null);
            equipment.setBoots(
                    archetype.boots() != null ? new ItemStack(archetype.boots()) : null);
            equipment.setItemInMainHand(buildMainHandWeapon(archetype.mainHand()));
            equipment.setItemInOffHand(null);

            equipment.setHelmetDropChance(0.0f);
            equipment.setChestplateDropChance(0.0f);
            equipment.setLeggingsDropChance(0.0f);
            equipment.setBootsDropChance(0.0f);
            equipment.setItemInMainHandDropChance(0.0f);
            equipment.setItemInOffHandDropChance(0.0f);
        }
    }

    /**
     * Builds the main-hand weapon item, neutralizing extra vanilla melee attack-damage modifiers
     * via Paper 26.2 {@link AttributeModifier} + {@link EquipmentSlotGroup#MAINHAND} so the mob's
     * table {@code AttackDamage} base value is reproduced without double-counting.
     */
    static ItemStack buildMainHandWeapon(Material mainHand) {
        if (mainHand == null) {
            return null;
        }
        ItemStack weapon = new ItemStack(mainHand);
        if (isMeleeWeapon(mainHand)) {
            ItemMeta meta = weapon.getItemMeta();
            if (meta != null) {
                meta.addAttributeModifier(
                        Attribute.ATTACK_DAMAGE,
                        new AttributeModifier(
                                ZERO_WEAPON_DAMAGE_KEY,
                                0.0,
                                AttributeModifier.Operation.ADD_NUMBER,
                                EquipmentSlotGroup.MAINHAND));
                weapon.setItemMeta(meta);
            }
        }
        return weapon;
    }

    static boolean isMeleeWeapon(Material material) {
        if (material == null) {
            return false;
        }
        String name = material.name();
        return name.endsWith("_SWORD") || name.endsWith("_AXE");
    }

    public int plannedCount() {
        return plannedCount;
    }

    public void setPlannedCount(int plannedCount) {
        this.plannedCount = Math.max(0, plannedCount);
    }

    public int aliveCount() {
        World world = resolveRaidWorld(activeWorld);
        if (world == null) {
            return 0;
        }
        List<LivingEntity> entities = world.getLivingEntities();
        if (entities == null || entities.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (LivingEntity entity : entities) {
            if (isOwnedRaidMob(entity) && entity.isValid() && !entity.isDead()) {
                count++;
            }
        }
        return count;
    }

    public List<SafeZoneBox> safeZones() {
        return safeZones;
    }

    public Map<UUID, Location> homeLocations() {
        return Collections.unmodifiableMap(homeLocations);
    }

    public boolean isDropsAllowed() {
        return dropsAllowed;
    }

    /** Step 1 of P0-05 shutdown/end sequence: immediately halt any new mob kill drops. */
    public void stopNewDrops() {
        dropsAllowed = false;
    }

    /**
     * Idempotent owned-entity purge scoped strictly to {@code fugu_raid}-owned entities (P0-05 /
     * P1-06 / P1-08).
     *
     * <p>Removes only:
     * <ol>
     *   <li>Owned raid mobs ({@link #isOwnedRaidMob(Entity)} — tag + PDC required).</li>
     *   <li>Owned projectiles carrying {@code fugu_raid:raid_mob_run_id} PDC.</li>
     *   <li>Ground {@link Item} entities with {@code raid_loot} PDC that are NOT player
     *       {@code self_drop} items. Player {@code self_drop} items are NEVER deleted here
     *       regardless of {@code purgePendingSelfDrops}; only {@link RaidRunService}'s dedicated
     *       self-drop recovery removes an entity after proving inventory return or crash-atomic
     *       recovery persistence (P0-05).</li>
     *   <li>Owned {@link AreaEffectCloud} and {@link ExperienceOrb} entities carrying
     *       {@code fugu_raid:raid_mob_run_id} PDC ({@link #isOwnedCloudOrOrb(Entity)} — P1-06).</li>
     * </ol>
     *
     * <p>Never removes foreign plugin sentinel mobs, armor stands, untagged clouds/XP orbs,
     * untagged foreign items, or player self-drops.
     */
    public boolean isAlarmActive() {
        return System.nanoTime() < alarmActiveUntilNanos;
    }

    public int reinforcementCount() {
        return reinforcementCount.get();
    }

    static boolean shouldTriggerAlarm(
            RaidMobRole role,
            boolean alive,
            long engagedAtNanos,
            long nowNanos,
            boolean alreadyTriggered,
            int currentReinforcements,
            int maxReinforcements) {
        return role == RaidMobRole.ALARM_SCOUT
                && alive
                && engagedAtNanos > 0L
                && !alreadyTriggered
                && currentReinforcements < maxReinforcements
                && (nowNanos - engagedAtNanos) >= role.alarmDelayNanos();
    }

    public void setRunMutators(boolean frenzy, boolean eliteSurge) {
        setRunMutators(frenzy, eliteSurge, false, false);
    }

    public void setRunMutators(
            boolean frenzy, boolean eliteSurge, boolean bloodMoon, boolean glassCannon) {
        this.frenzyMutatorActive = frenzy;
        this.eliteSurgeMutatorActive = eliteSurge;
        this.bloodMoonMutatorActive = bloodMoon;
        this.glassCannonMutatorActive = glassCannon;
    }

    public void triggerExternalAlarm(long durationNanos) {
        if (durationNanos > 0L) {
            long target = System.nanoTime() + durationNanos;
            if (target > alarmActiveUntilNanos) {
                alarmActiveUntilNanos = target;
            }
        }
    }

    public void applyBonusAttackMultiplier(double multiplier) {
        if (!Double.isFinite(multiplier) || multiplier <= 0.0) {
            return;
        }
        double prev = this.bonusAttackMultiplier;
        this.bonusAttackMultiplier = multiplier;
        double ratio = prev > 0.0 ? (multiplier / prev) : multiplier;
        World world = resolveRaidWorld(activeWorld);
        if (world == null || Math.abs(ratio - 1.0) < 1e-6) {
            return;
        }
        for (LivingEntity entity : List.copyOf(world.getLivingEntities())) {
            if (isOwnedRaidMob(entity) && entity.isValid() && !entity.isDead()) {
                AttributeInstance atk = entity.getAttribute(Attribute.ATTACK_DAMAGE);
                if (atk != null) {
                    atk.setBaseValue(atk.getBaseValue() * ratio);
                }
            }
        }
    }

    public LivingEntity spawnDynamicMob(
            World world,
            Location spawnLoc,
            RaidMobArchetype archetype,
            String runId,
            RaidTier tier,
            int partySize) {
        if (world == null || spawnLoc == null || archetype == null || runId == null || runId.isBlank()) {
            return null;
        }
        Class<? extends Entity> rawClass = archetype.entityType().getEntityClass();
        if (rawClass == null || !LivingEntity.class.isAssignableFrom(rawClass)) {
            return null;
        }
        @SuppressWarnings("unchecked")
        Class<? extends LivingEntity> entityClass = (Class<? extends LivingEntity>) rawClass;
        int effectiveParty = Math.max(1, partySize);
        double extraMult =
                (frenzyMutatorActive ? 1.15 : 1.0)
                        * (bloodMoonMutatorActive ? RaidMutator.BLOOD_MOON_ATK_MULTIPLIER : 1.0)
                        * bonusAttackMultiplier;
        boolean applySpeed = frenzyMutatorActive;
        if (this.activeWorld == null) {
            this.activeWorld = world;
        }
        acquireChunkTicket(world, Math.floorDiv(spawnLoc.getBlockX(), 16), Math.floorDiv(spawnLoc.getBlockZ(), 16));
        try {
            LivingEntity spawned =
                    world.spawn(
                            spawnLoc,
                            entityClass,
                            CreatureSpawnEvent.SpawnReason.CUSTOM,
                            e -> {
                                configureMob(e, archetype, runId, tier, effectiveParty, extraMult);
                                if (applySpeed) {
                                    applyFrenzyEffect(e);
                                }
                            });
            if (spawned != null && spawned.isValid() && !spawned.isDead()) {
                trackedMobs.add(spawned.getUniqueId());
                if (!isProtectedFromMobs(spawnLoc)) {
                    homeLocations.put(spawned.getUniqueId(), spawnLoc.clone());
                }
            }
            return spawned;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed spawning dynamic raid mob", ex);
            return null;
        }
    }

    private static void applyFrenzyEffect(LivingEntity entity) {
        if (entity == null) {
            return;
        }
        try {
            entity.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 999_999, 0, true, false));
        } catch (RuntimeException | LinkageError ignored) {
            // Mock safety: frenzy speed is best-effort only.
        }
    }

    private void clearRoleTracking() {
        clearPrimaryExtractSafeZoneReleases();
        homeLocations.clear();
        trackedMobs.clear();
        paidMobUuids.clear();
        alarmEngagedAtNanos.clear();
        alarmTriggeredMobs.clear();
        casterCooldownUntilNanos.clear();
        lastPlayerAttackerByMob.clear();
        reinforcementCount.set(0);
        alarmActiveUntilNanos = 0L;
    }

    public int purgeOwnedEntities(World world, boolean purgePendingSelfDrops) {
        stopSafeZoneTask();
        activeSpawnRunId = null;
        activeTier = null;
        activePartySize = 1;
        bonusAttackMultiplier = 1.0;
        frenzyMutatorActive = false;
        eliteSurgeMutatorActive = false;
        bloodMoonMutatorActive = false;
        glassCannonMutatorActive = false;
        clearRoleTracking();

        World targetWorld = resolveRaidWorld(world);
        if (targetWorld == null) {
            ticketedChunks.clear();
            return 0;
        }
        List<Entity> rawEntities = targetWorld.getEntities();
        if (rawEntities == null || rawEntities.isEmpty()) {
            releaseChunkTickets(targetWorld);
            return 0;
        }
        List<Entity> snapshot = new ArrayList<>(rawEntities);
        int removed = 0;

        // Pass 1 (P0-05 step 3): owned raid mobs
        for (Entity entity : snapshot) {
            if (isOwnedRaidMob(entity)) {
                entity.remove();
                removed++;
            }
        }

        // Pass 2 (P0-05 step 4 / P1-06): owned projectiles, raid_loot items (never self_drop),
        // and owned AreaEffectCloud / ExperienceOrb (PDC runId required)
        for (Entity entity : snapshot) {
            if (entity == null || isOwnedRaidMob(entity)) {
                continue;
            }
            if (isOwnedProjectile(entity)) {
                entity.remove();
                removed++;
            } else if (entity instanceof Item item) {
                if (isPendingSelfDrop(item)) {
                    continue;
                }
                ItemStack stack = item.getItemStack();
                if (RaidLootTag.isRaidLoot(stack)) {
                    item.remove();
                    removed++;
                }
            } else if (isOwnedCloudOrOrb(entity)) {
                entity.remove();
                removed++;
            }
        }
        releaseChunkTickets(targetWorld);
        return removed;
    }

    /**
     * Enforces safe-zone boundaries against intruding owned raid mobs: clears targets and returns
     * intruders to their recorded home location, or removes them if no valid home exists (P1-09).
     */
    public int enforceSafeZones(World world) {
        World targetWorld = resolveRaidWorld(world);
        List<SafeZoneBox> zones = this.safeZones;
        if (targetWorld == null || zones.isEmpty()) {
            return 0;
        }
        List<LivingEntity> entities = targetWorld.getLivingEntities();
        if (entities == null || entities.isEmpty()) {
            return 0;
        }
        int handled = 0;
        for (LivingEntity entity : List.copyOf(entities)) {
            if (!isOwnedRaidMob(entity) || !entity.isValid() || entity.isDead()) {
                continue;
            }
            if (entity instanceof Mob mob) {
                LivingEntity currentTarget = mob.getTarget();
                if (currentTarget != null
                        && (isAnyOwnedHostile(currentTarget)
                                || RaidEncounterService.isOwnedPeddler(currentTarget)
                                || (currentTarget instanceof Player tp
                                        && (isProtectedFromMobs(tp.getLocation())
                                                || (downedService != null && downedService.isDowned(tp.getUniqueId()))
                                                || (smokeStealthPredicate != null && smokeStealthPredicate.test(tp.getUniqueId())))))) {
                    mob.setTarget(null);
                }
            }
            if (isProtectedFromMobs(entity.getLocation())) {
                if (entity instanceof Mob mob) {
                    mob.setTarget(null);
                }
                Location home = homeLocations.get(entity.getUniqueId());
                if (home != null && home.getWorld() != null && !isInSafeZone(home)) {
                    entity.teleport(home);
                } else {
                    entity.remove();
                    trackedMobs.remove(entity.getUniqueId());
                    homeLocations.remove(entity.getUniqueId());
                }
                handled++;
            }
        }
        return handled;
    }

    public boolean isInSafeZone(Location location) {
        if (location == null) {
            return false;
        }
        if (location.getWorld() != null
                && !config.worldName().equals(location.getWorld().getName())) {
            return false;
        }
        return isInSafeZoneCoords(
                safeZones, location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    public boolean isInSafeZone(int blockX, int blockY, int blockZ) {
        return isInSafeZoneCoords(safeZones, blockX, blockY, blockZ);
    }

    // ------------------------------------------------------------------
    // B-230 §3.2: per-EXIT primary-extraction safe-zone release (mobs only)
    // ------------------------------------------------------------------

    /**
     * Records an active primary-extraction attempt by {@code playerId} at {@code point}.
     * Idempotent per player/point: repeated ticks do not inflate the reference count.
     * Secondary points never release protection.
     */
    public void acquirePrimaryExtractSafeZoneRelease(RaidExtractPoint point, UUID playerId) {
        if (point == null || point.isSecondary() || playerId == null || point.cell() == null) {
            return;
        }
        primaryExtractAttemptsByCell
                .computeIfAbsent(point.cell(), ignored -> ConcurrentHashMap.newKeySet())
                .add(playerId);
    }

    /** Releases one player's attempt at {@code point}; the EXIT re-protects at zero attempts. */
    public void releasePrimaryExtractSafeZoneRelease(RaidExtractPoint point, UUID playerId) {
        if (point == null || playerId == null || point.cell() == null) {
            return;
        }
        java.util.Set<UUID> attempts = primaryExtractAttemptsByCell.get(point.cell());
        if (attempts != null) {
            attempts.remove(playerId);
            if (attempts.isEmpty()) {
                primaryExtractAttemptsByCell.remove(point.cell(), attempts);
            }
        }
    }

    /** Releases every attempt by {@code playerId} (leave/death/quit paths where point is unknown). */
    public void releasePrimaryExtractSafeZoneRelease(UUID playerId) {
        if (playerId == null) {
            return;
        }
        for (RaidCell cell : List.copyOf(primaryExtractAttemptsByCell.keySet())) {
            java.util.Set<UUID> attempts = primaryExtractAttemptsByCell.get(cell);
            if (attempts != null) {
                attempts.remove(playerId);
                if (attempts.isEmpty()) {
                    primaryExtractAttemptsByCell.remove(cell, attempts);
                }
            }
        }
    }

    public boolean isExitSafeZoneReleased(RaidExtractPoint point) {
        if (point == null || point.cell() == null) {
            return false;
        }
        java.util.Set<UUID> attempts = primaryExtractAttemptsByCell.get(point.cell());
        return attempts != null && !attempts.isEmpty();
    }

    public boolean isExitSafeZoneReleasedForCell(RaidCell cell) {
        if (cell == null) {
            return false;
        }
        java.util.Set<UUID> attempts = primaryExtractAttemptsByCell.get(cell);
        return attempts != null && !attempts.isEmpty();
    }

    public int primaryExtractAttemptCount(RaidCell cell) {
        if (cell == null) {
            return 0;
        }
        java.util.Set<UUID> attempts = primaryExtractAttemptsByCell.get(cell);
        return attempts == null ? 0 : attempts.size();
    }

    public void clearPrimaryExtractSafeZoneReleases() {
        primaryExtractAttemptsByCell.clear();
    }

    /** True when {@code location} lies in a safe-zone box whose EXIT cell is currently released. */
    public boolean isInReleasedPrimaryExitZone(Location location) {
        if (location == null || primaryExtractAttemptsByCell.isEmpty()) {
            return false;
        }
        int bx = location.getBlockX();
        int by = location.getBlockY();
        int bz = location.getBlockZ();
        for (SafeZoneBox box : safeZones) {
            if (box.contains(bx, by, bz)) {
                RaidCell cell = safeZoneCells.get(box);
                if (cell != null && isExitSafeZoneReleasedForCell(cell)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Mob-protection predicate: inside a safe zone AND not in a released EXIT cell. Used only
     * for raid-mob targeting, mob-inflicted damage and intruder return; the generic
     * {@link #isInSafeZone(Location)} semantics (other callers) are unchanged.
     */
    public boolean isProtectedFromMobs(Location location) {
        return isInSafeZone(location) && !isInReleasedPrimaryExitZone(location);
    }

    /** Removes one tracked owned mob (if present) and clears all of its tracking entries. */
    public boolean removeTrackedMob(UUID mobUuid) {
        if (mobUuid == null) {
            return false;
        }
        boolean removed = false;
        World world = resolveRaidWorld(activeWorld);
        if (world != null) {
            try {
                Entity found = null;
                java.util.Collection<Entity> entities = world.getEntities();
                if (entities != null) {
                    for (Entity candidate : entities) {
                        if (mobUuid.equals(candidate.getUniqueId())) {
                            found = candidate;
                            break;
                        }
                    }
                }
                if (found == null) {
                    found = world.getEntity(mobUuid);
                }
                if (found != null && isOwnedRaidMob(found) && found.isValid() && !found.isDead()) {
                    found.remove();
                    removed = true;
                }
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(Level.FINE, "Failed removing tracked raid mob " + mobUuid, ex);
            }
        }
        untrackMob(mobUuid);
        return removed;
    }

    private void untrackMob(UUID mobUuid) {
        trackedMobs.remove(mobUuid);
        homeLocations.remove(mobUuid);
        paidMobUuids.remove(mobUuid);
        alarmEngagedAtNanos.remove(mobUuid);
        alarmTriggeredMobs.remove(mobUuid);
        casterCooldownUntilNanos.remove(mobUuid);
        lastPlayerAttackerByMob.remove(mobUuid);
    }

    public void shutdown(World world) {
        stopNewDrops();
        stopSafeZoneTask();
        purgeOwnedEntities(world, false);
        safeZones = List.of();
        safeZoneCells = Map.of();
        clearPrimaryExtractSafeZoneReleases();
        activeWorld = null;
        plannedCount = 0;
    }

    // ------------------------------------------------------------------ Event Handlers

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityCombust(EntityCombustEvent event) {
        if (event instanceof EntityCombustByBlockEvent
                || event instanceof EntityCombustByEntityEvent) {
            return;
        }
        if (isOwnedRaidMob(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        Entity victim = event.getEntity();
        Entity damager = event.getDamager();
        Entity attacker = resolveAttacker(damager);
        if (!isAnyOwnedHostile(attacker)
                && !isOwnedProjectile(damager)
                && !isOwnedCloudOrOrb(damager)) {
            return;
        }
        if (isAnyOwnedHostile(victim)) {
            event.setCancelled(true);
            return;
        }
        if (victim instanceof Player && isProtectedFromMobs(victim.getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityTarget(EntityTargetLivingEntityEvent event) {
        if (!isOwnedRaidMob(event.getEntity())) {
            return;
        }
        LivingEntity target = event.getTarget();
        if (target == null) {
            return;
        }
        if (isAnyOwnedHostile(target) || RaidEncounterService.isOwnedPeddler(target)) {
            event.setCancelled(true);
            event.setTarget(null);
            return;
        }
        if (target instanceof Player playerTarget) {
            if (isProtectedFromMobs(playerTarget.getLocation())
                    || (downedService != null && downedService.isDowned(playerTarget.getUniqueId()))
                    || (smokeStealthPredicate != null && smokeStealthPredicate.test(playerTarget.getUniqueId()))) {
                event.setCancelled(true);
                event.setTarget(null);
                return;
            }
        }
        if (target instanceof Player) {
            RaidMobArchetype archetype = mobArchetype(event.getEntity());
            if (archetype != null && archetype.role() == RaidMobRole.ALARM_SCOUT) {
                alarmEngagedAtNanos.putIfAbsent(event.getEntity().getUniqueId(), System.nanoTime());
            }
        }
    }

    static double applyClampedMaxHealth(LivingEntity entity, double desiredHp) {
        double safeDesired = Double.isFinite(desiredHp) && desiredHp > 0.0 ? desiredHp : 1.0;
        AttributeInstance maxHealthAttr = entity.getAttribute(Attribute.MAX_HEALTH);
        double physicalMax;
        if (maxHealthAttr != null) {
            maxHealthAttr.setBaseValue(safeDesired);
            double reported = maxHealthAttr.getValue();
            if (Double.isFinite(reported) && reported > 0.0) {
                physicalMax = Math.min(safeDesired, reported);
            } else {
                physicalMax = Math.min(safeDesired, DEFAULT_SPIGOT_MAX_HEALTH);
            }
        } else {
            physicalMax = Math.min(safeDesired, DEFAULT_SPIGOT_MAX_HEALTH);
        }
        try {
            entity.setHealth(physicalMax);
        } catch (IllegalArgumentException ex) {
            physicalMax = Math.min(physicalMax, DEFAULT_SPIGOT_MAX_HEALTH);
            try {
                entity.setHealth(physicalMax);
            } catch (IllegalArgumentException ex2) {
                double attrCap =
                        maxHealthAttr != null
                                        && Double.isFinite(maxHealthAttr.getValue())
                                        && maxHealthAttr.getValue() > 0.0
                                ? maxHealthAttr.getValue()
                                : 20.0;
                physicalMax = Math.min(safeDesired, Math.min(attrCap, 20.0));
                entity.setHealth(physicalMax);
            }
        }
        return physicalMax;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamageByEntityHigh(EntityDamageByEntityEvent event) {
        if (!glassCannonMutatorActive) {
            return;
        }
        Entity victim = event.getEntity();
        Entity attacker = resolveAttacker(event.getDamager());
        if (victim instanceof Player
                && isOwnedRaidMob(attacker)
                && !RaidBossService.isOwnedBoss(attacker)) {
            event.setDamage(event.getDamage() * RaidMutator.GLASS_CANNON_DAMAGE_MULTIPLIER);
        }
    }

    /**
     * B-230 G7-M40-07 (mob side): virtual-HP conversion uses the post-armor FINAL damage
     * (same contract as {@link RaidBossService#onEntityDamage}), so armor reduction is not
     * cancelled by scaling. The lethal blow is judged on the virtual amount.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageEvent event) {
        Entity victim = event.getEntity();
        if (!(victim instanceof LivingEntity living) || !isOwnedRaidMob(victim)) {
            return;
        }
        Set<String> tags = victim.getScoreboardTags();
        if (tags != null && tags.contains(RaidBossService.RAID_BOSS_TAG)) {
            return;
        }
        double finalDamage = event.getFinalDamage();
        if (!Double.isFinite(finalDamage) || finalDamage <= 0.0) {
            return;
        }
        double multiplier =
                glassCannonMutatorActive ? RaidMutator.GLASS_CANNON_DAMAGE_MULTIPLIER : 1.0;
        PersistentDataContainer pdc = victim.getPersistentDataContainer();
        Double scale = pdc != null ? pdc.get(MOB_HP_SCALE_KEY, PersistentDataType.DOUBLE) : null;
        boolean scaled = scale != null && Double.isFinite(scale) && scale > 0.0 && scale < 1.0;
        double virtualDamage = finalDamage * multiplier;
        double desiredFinal = scaled ? virtualDamage * scale : virtualDamage;
        if (scaled) {
            double absorption =
                    Double.isFinite(living.getAbsorptionAmount())
                            ? Math.max(0.0, living.getAbsorptionAmount())
                            : 0.0;
            double remPhys = Math.max(0.0, living.getHealth()) + absorption;
            double remVirtual = remPhys / scale;
            if (virtualDamage >= remVirtual - 1e-4) {
                desiredFinal = Math.max(desiredFinal, remPhys + 1.0);
            }
        }
        if (Math.abs(desiredFinal - finalDamage) > 1e-12) {
            RaidBossService.applyDesiredFinalDamage(event, desiredFinal);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDamageByEntityMonitor(EntityDamageByEntityEvent event) {
        if (event.getFinalDamage() <= 0.0) {
            return;
        }
        Entity victim = event.getEntity();
        Entity attacker = resolveAttacker(event.getDamager());
        if (isOwnedRaidMob(victim)) {
            if (attacker instanceof Player) {
                RaidMobArchetype victimType = mobArchetype(victim);
                if (victimType != null && victimType.role() == RaidMobRole.ALARM_SCOUT) {
                    alarmEngagedAtNanos.putIfAbsent(victim.getUniqueId(), System.nanoTime());
                }
            }
            RaidMvpTracker tracker = this.mvpTracker;
            if (tracker != null && !RaidBossService.isOwnedBoss(victim)) {
                UUID attackerId = RaidBossService.resolvePlayerAttackerUuid(event.getDamager());
                if (attackerId != null) {
                    lastPlayerAttackerByMob.put(victim.getUniqueId(), attackerId);
                    double rawFinal = event.getFinalDamage();
                    if (victim instanceof LivingEntity living && Double.isFinite(living.getHealth())) {
                        double rem = Math.max(0.0, living.getHealth())
                                + (Double.isFinite(living.getAbsorptionAmount()) ? Math.max(0.0, living.getAbsorptionAmount()) : 0.0);
                        if (rem > 0.0) {
                            rawFinal = Math.min(rawFinal, rem);
                        }
                    }
                    PersistentDataContainer pdc = victim.getPersistentDataContainer();
                    Double scale = pdc != null ? pdc.get(MOB_HP_SCALE_KEY, PersistentDataType.DOUBLE) : null;
                    double virtualDmg =
                            (scale != null && Double.isFinite(scale) && scale > 0.0 && scale < 1.0)
                                    ? (rawFinal / scale)
                                    : rawFinal;
                    Player ap = Bukkit.getServer() != null ? Bukkit.getPlayer(attackerId) : null;
                    tracker.recordDamage(
                            attackerId,
                            ap != null ? ap.getName() : RaidLobbyService.resolvePlayerName(attackerId),
                            virtualDmg);
                }
            }
        }
        if (isOwnedRaidMob(attacker)
                && victim instanceof Player playerVictim
                && !isProtectedFromMobs(playerVictim.getLocation())) {
            RaidMobArchetype attackerType = mobArchetype(attacker);
            if (attackerType != null && attackerType.role() == RaidMobRole.CASTER) {
                applyCasterDebuff(playerVictim, attackerType);
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        Projectile projectile = event.getEntity();
        ProjectileSource shooter = projectile.getShooter();
        if (!(shooter instanceof Entity shooterEntity) || !isOwnedRaidMob(shooterEntity)) {
            return;
        }
        String runId = mobRunId(shooterEntity);
        if (runId != null && !runId.isBlank()) {
            PersistentDataContainer pdc = projectile.getPersistentDataContainer();
            if (pdc != null) {
                pdc.set(MOB_RUN_ID_KEY, PersistentDataType.STRING, runId);
            }
        }
        if (projectile instanceof AbstractArrow arrow) {
            arrow.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onProjectileHit(ProjectileHitEvent event) {
        Projectile projectile = event.getEntity();
        if (projectile instanceof AbstractArrow && isOwnedProjectile(projectile)) {
            projectile.remove();
        }
    }

    /**
     * Tags {@link AreaEffectCloud} entities spawned from lingering potions thrown by owned raid
     * mobs or owned projectiles so cleanup obeys strict ownership boundaries (P1-06).
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onLingeringPotionSplash(LingeringPotionSplashEvent event) {
        ThrownPotion potion = event.getEntity();
        AreaEffectCloud cloud = event.getAreaEffectCloud();
        if (potion == null || cloud == null) {
            return;
        }
        String runId = resolveOwnedSourceRunId(potion, potion.getShooter());
        if (runId != null) {
            tagOwnedRunId(cloud, runId);
        }
    }

    /**
     * Tags {@link AreaEffectCloud} entities whose {@link AreaEffectCloud#getSource()} is an owned
     * raid mob or owned projectile upon spawn (P1-06).
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntitySpawn(EntitySpawnEvent event) {
        if (!(event.getEntity() instanceof AreaEffectCloud cloud)) {
            return;
        }
        String runId = resolveOwnedSourceRunId(null, cloud.getSource());
        if (runId != null) {
            tagOwnedRunId(cloud, runId);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntityDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (!isOwnedRaidMob(entity)) {
            return;
        }
        event.getDrops().clear();
        event.setDroppedExp(0);

        UUID mobUuid = entity.getUniqueId();
        trackedMobs.remove(mobUuid);
        homeLocations.remove(mobUuid);
        alarmEngagedAtNanos.remove(mobUuid);
        casterCooldownUntilNanos.remove(mobUuid);

        if (!paidMobUuids.add(mobUuid)) {
            return;
        }
        UUID lastAttackerId = lastPlayerAttackerByMob.remove(mobUuid);
        RaidMvpTracker tracker = this.mvpTracker;
        if (tracker != null && !RaidBossService.isOwnedBoss(entity)) {
            Player killer = entity.getKiller();
            if (killer != null) {
                tracker.recordKill(killer.getUniqueId(), killer.getName());
            } else if (lastAttackerId != null) {
                Player resolved = Bukkit.getServer() != null ? Bukkit.getPlayer(lastAttackerId) : null;
                tracker.recordKill(
                        lastAttackerId,
                        resolved != null ? resolved.getName() : RaidLobbyService.resolvePlayerName(lastAttackerId));
            }
        }
        if (!dropsAllowed) {
            return;
        }
        String activeRunId = activeRunIdOrNull();
        if (activeRunId == null) {
            return;
        }
        String mobRun = mobRunId(entity);
        if (!activeRunId.equals(mobRun)) {
            return;
        }
        RaidMobArchetype archetype = mobArchetype(entity);
        if (archetype == null) {
            return;
        }
        long dropSeed =
                RaidTreasureGenerator.mix64(
                        mobUuid.getMostSignificantBits()
                                ^ mobUuid.getLeastSignificantBits()
                                ^ ((long) activeRunId.hashCode() << 32)
                                ^ dropSeq.incrementAndGet());
        if (activeTier != null) {
            event.getDrops().addAll(
                    RaidWave4LootPopulator.rollTieredMobDrops(
                            archetype, activeTier, activeRunId, dropSeed));
        } else {
            List<RaidTreasureGenerator.LootStack> rolled =
                    RaidTreasureGenerator.rollMobDrop(archetype, dropSeed);
            for (RaidTreasureGenerator.LootStack loot : rolled) {
                ItemStack stack = new ItemStack(loot.material(), loot.amount());
                if (RaidLootTag.markActiveRun(stack, activeRunId)) {
                    event.getDrops().add(stack);
                }
            }
        }
        if (archetype.elite()) {
            int tierNum =
                    activeTier == null
                            ? 1
                            : switch (activeTier) {
                                case TIER_1 -> 1;
                                case TIER_2 -> 2;
                                case TIER_3 -> 3;
                                case TIER_4 -> 4;
                            };
            ItemStack key = RaidGimmickService.createRaidKey(activeRunId, tierNum);
            if (key != null) {
                event.getDrops().add(key);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        World world = event.getWorld();
        if (world == null || !config.worldName().equals(world.getName())) {
            return;
        }
        String activeRunId = activeRunIdOrNull();
        String expectedMobRunId = activeRunId != null ? activeRunId : activeSpawnRunId;
        List<Entity> loaded = event.getEntities();
        if (loaded == null || loaded.isEmpty()) {
            return;
        }
        for (Entity entity : List.copyOf(loaded)) {
            if (entity == null) {
                continue;
            }
            if (isOwnedRaidMob(entity)) {
                if (expectedMobRunId == null || !expectedMobRunId.equals(mobRunId(entity))) {
                    entity.remove();
                }
            } else if (isOwnedProjectile(entity)) {
                String projRunId = mobRunId(entity);
                if (expectedMobRunId == null || !expectedMobRunId.equals(projRunId)) {
                    entity.remove();
                }
            } else if (entity instanceof Item item) {
                ItemStack stack = item.getItemStack();
                if (RaidLootTag.isRaidLoot(stack) && !isPendingSelfDrop(item)) {
                    if (activeRunId == null || !RaidLootTag.isCurrentRunLoot(stack, activeRunId)) {
                        item.remove();
                    }
                }
            } else if (isOwnedCloudOrOrb(entity)) {
                String entityRunId = mobRunId(entity);
                if (expectedMobRunId == null || !expectedMobRunId.equals(entityRunId)) {
                    entity.remove();
                }
            }
        }
    }

    // ------------------------------------------------------------------ Helpers

    private String activeRunIdOrNull() {
        RaidRunService active = this.runService;
        if (active == null || !active.isRunActive()) {
            return null;
        }
        String runId = active.activeRunId();
        return (runId == null || runId.isBlank()) ? null : runId;
    }

    private World resolveRaidWorld(World candidate) {
        if (candidate != null) {
            return candidate;
        }
        if (activeWorld != null) {
            return activeWorld;
        }
        return Bukkit.getServer() != null ? Bukkit.getWorld(config.worldName()) : null;
    }

    private void startSafeZoneTask(World world) {
        stopSafeZoneTask();
        if (world == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        try {
            safeZoneTask =
                    Bukkit.getScheduler()
                            .runTaskTimer(
                                    plugin,
                                    () -> {
                                        World target = this.activeWorld;
                                        if (target == null || safeZones.isEmpty()) {
                                            stopSafeZoneTask();
                                            return;
                                        }
                                        enforceSafeZones(target);
                                        tickRoleMechanics(target);
                                    },
                                    SAFE_ZONE_CHECK_PERIOD_TICKS,
                                    SAFE_ZONE_CHECK_PERIOD_TICKS);
        } catch (IllegalPluginAccessException ignored) {
            // Plugin disabled during startup/shutdown race
        }
    }

    private void stopSafeZoneTask() {
        BukkitTask existing = safeZoneTask;
        safeZoneTask = null;
        if (existing != null) {
            existing.cancel();
        }
    }

    private void acquireChunkTicket(World world, int chunkX, int chunkZ) {
        if (world == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        long chunkKey = (((long) chunkX) << 32) | (chunkZ & 0xFFFFFFFFL);
        if (!ticketedChunks.add(chunkKey)) {
            return;
        }
        try {
            world.addPluginChunkTicket(chunkX, chunkZ, plugin);
        } catch (RuntimeException ignored) {
            ticketedChunks.remove(chunkKey);
        }
    }

    private void releaseChunkTickets(World world) {
        if (world == null) {
            ticketedChunks.clear();
            return;
        }
        if (ticketedChunks.isEmpty()) {
            return;
        }
        List<Long> toRelease = new ArrayList<>(ticketedChunks);
        ticketedChunks.clear();
        if (Bukkit.getServer() == null) {
            return;
        }
        for (long key : toRelease) {
            int cx = (int) (key >> 32);
            int cz = (int) key;
            try {
                world.removePluginChunkTicket(cx, cz, plugin);
            } catch (RuntimeException ignored) {
                // Best effort release during shutdown or test doubles
            }
        }
    }

    static boolean isAnyOwnedHostile(Entity entity) {
        return isOwnedRaidMob(entity)
                || RaidBossService.isOwnedBossEntity(entity)
                || RaidEncounterService.isOwnedMiniboss(entity);
    }

    private static boolean isInSafeZoneCoords(
            List<SafeZoneBox> zones, int blockX, int blockY, int blockZ) {
        if (zones == null || zones.isEmpty()) {
            return false;
        }
        for (int i = 0; i < zones.size(); i++) {
            if (zones.get(i).contains(blockX, blockY, blockZ)) {
                return true;
            }
        }
        return false;
    }

    private static Entity resolveAttacker(Entity damager) {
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

    private static String resolveOwnedSourceRunId(Entity directEntity, ProjectileSource source) {
        if (directEntity != null
                && (isOwnedProjectile(directEntity) || isOwnedRaidMob(directEntity))) {
            String runId = mobRunId(directEntity);
            if (runId != null && !runId.isBlank()) {
                return runId;
            }
        }
        if (source instanceof Entity sourceEntity
                && (isOwnedRaidMob(sourceEntity) || isOwnedProjectile(sourceEntity))) {
            String runId = mobRunId(sourceEntity);
            if (runId != null && !runId.isBlank()) {
                return runId;
            }
        }
        return null;
    }

    void tickRoleMechanics(World world) {
        String runId = activeRunIdOrNull();
        if (world == null || runId == null) {
            return;
        }
        List<LivingEntity> entities = world.getLivingEntities();
        if (entities == null || entities.isEmpty()) {
            return;
        }
        long now = System.nanoTime();
        for (LivingEntity entity : List.copyOf(entities)) {
            if (!isOwnedRaidMob(entity) || !entity.isValid() || entity.isDead()) {
                continue;
            }
            RaidMobArchetype archetype = mobArchetype(entity);
            if (archetype == null) {
                continue;
            }
            UUID mobId = entity.getUniqueId();
            if (archetype.role() == RaidMobRole.ALARM_SCOUT) {
                Long engagedAt = alarmEngagedAtNanos.get(mobId);
                if (engagedAt != null
                        && shouldTriggerAlarm(
                                archetype.role(),
                                true,
                                engagedAt,
                                now,
                                alarmTriggeredMobs.contains(mobId),
                                reinforcementCount.get(),
                                MAX_REINFORCEMENTS_PER_RUN)) {
                    if (alarmTriggeredMobs.add(mobId)) {
                        triggerAlarmReinforcements(world, entity, runId, now);
                    }
                }
            } else if (archetype.role() == RaidMobRole.CASTER && entity instanceof Mob mob) {
                LivingEntity target = mob.getTarget();
                long cdUntil = casterCooldownUntilNanos.getOrDefault(mobId, 0L);
                if (now >= cdUntil
                        && target instanceof Player targetPlayer
                        && targetPlayer.isOnline()
                        && !targetPlayer.isDead()
                        && targetPlayer.getWorld() != null
                        && world.equals(targetPlayer.getWorld())
                        && !isProtectedFromMobs(targetPlayer.getLocation())
                        && targetPlayer.getLocation().distanceSquared(entity.getLocation()) <= 100.0) {
                    casterCooldownUntilNanos.put(mobId, now + CASTER_PULSE_COOLDOWN_NANOS);
                    applyCasterDebuff(targetPlayer, archetype);
                }
            }
        }
    }

    private void triggerAlarmReinforcements(
            World world, LivingEntity scout, String runId, long nowNanos) {
        Location loc = scout.getLocation();
        if (loc == null) {
            return;
        }
        RaidMobArchetype guardType = reinforcementArchetypeFor(activeTier);
        Class<? extends Entity> rawClass = guardType.entityType().getEntityClass();
        if (rawClass == null || !LivingEntity.class.isAssignableFrom(rawClass)) {
            return;
        }
        @SuppressWarnings("unchecked")
        Class<? extends LivingEntity> entityClass = (Class<? extends LivingEntity>) rawClass;
        RaidTier tier = this.activeTier;
        int partySize = Math.max(1, this.activePartySize);
        int spawnedHere = 0;
        for (int i = 0; i < REINFORCEMENTS_PER_ALARM; i++) {
            if (reinforcementCount.get() >= MAX_REINFORCEMENTS_PER_RUN) {
                break;
            }
            double offsetX = (i == 0 ? 1.5 : -1.5);
            Location spawnLoc = loc.clone().add(offsetX, 0.0, 0.0);
            // B-230 patrol P2-4: use the mob-protection predicate so reinforcements are not
            // bounced out of an EXIT cell whose protection is released for primary extraction.
            if (isProtectedFromMobs(spawnLoc)) {
                spawnLoc = loc.clone();
            }
            if (isProtectedFromMobs(spawnLoc)) {
                continue;
            }
            try {
                double atkMult =
                        (frenzyMutatorActive ? 1.15 : 1.0)
                                * (bloodMoonMutatorActive ? RaidMutator.BLOOD_MOON_ATK_MULTIPLIER : 1.0)
                                * Math.max(0.5, bonusAttackMultiplier);
                LivingEntity summoned =
                        world.spawn(
                                spawnLoc,
                                entityClass,
                                CreatureSpawnEvent.SpawnReason.CUSTOM,
                                spawned -> {
                                    configureMob(spawned, guardType, runId, tier, partySize, atkMult);
                                    if (frenzyMutatorActive) {
                                        try {
                                            spawned.addPotionEffect(
                                                    new PotionEffect(
                                                            PotionEffectType.SPEED, 999_999, 0, true, false));
                                        } catch (RuntimeException | LinkageError ignored) {
                                            // Best-effort frenzy speed on reinforcement spawn.
                                        }
                                    }
                                });
                if (summoned != null && summoned.isValid() && !summoned.isDead()) {
                    trackedMobs.add(summoned.getUniqueId());
                    homeLocations.put(summoned.getUniqueId(), spawnLoc.clone());
                    reinforcementCount.incrementAndGet();
                    spawnedHere++;
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Failed spawning alarm reinforcement", ex);
            }
        }
        if (spawnedHere > 0) {
            alarmActiveUntilNanos = nowNanos + ALARM_BANNER_DURATION_NANOS;
            for (Player player : world.getPlayers()) {
                if (player != null && player.isOnline()) {
                    RaidActionBarCompat.show("FuguRaid", player, Component.text("[警報] 斥候が増援を要請！", NamedTextColor.RED));
                }
            }
        }
    }

    private static RaidMobArchetype reinforcementArchetypeFor(RaidTier tier) {
        if (tier == RaidTier.TIER_4) {
            return RaidMobArchetype.ABYSS_VOID_STALKER;
        }
        if (tier == RaidTier.TIER_3) {
            return RaidMobArchetype.VAULT_PIGLIN_BRUTE;
        }
        if (tier == RaidTier.TIER_2) {
            return RaidMobArchetype.ARCHIVE_HUSK;
        }
        return RaidMobArchetype.FACILITY_GUARD_ZOMBIE;
    }

    private static void applyCasterDebuff(Player player, RaidMobArchetype casterType) {
        if (player == null) {
            return;
        }
        try {
            player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 60, 0, true, true));
            player.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 60, 0, true, true));
            if (casterType == RaidMobArchetype.VAULT_WITHER_SKELETON
                    || casterType == RaidMobArchetype.ABYSS_VOID_STALKER) {
                player.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, 40, 0, true, true));
            }
            if (casterType == RaidMobArchetype.ABYSS_VOID_STALKER) {
                player.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 40, 0, true, true));
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Mocked player/registry safety: caster debuff is best-effort only.
        }
    }

    private static void tagOwnedRunId(Entity entity, String runId) {
        if (entity == null || runId == null || runId.isBlank()) {
            return;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc != null) {
            pdc.set(MOB_RUN_ID_KEY, PersistentDataType.STRING, runId);
        }
    }
}
