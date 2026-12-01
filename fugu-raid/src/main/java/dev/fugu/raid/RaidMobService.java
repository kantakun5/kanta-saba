package dev.fugu.raid;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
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
    private final AtomicLong dropSeq = new AtomicLong(0L);

    private volatile RaidRunService runService;
    private volatile World activeWorld;
    private volatile String activeSpawnRunId;
    private volatile List<SafeZoneBox> safeZones = List.of();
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
        if (world == null || layout == null || plan == null || runId == null || runId.isBlank()) {
            return 0;
        }
        stopSafeZoneTask();
        purgeOwnedEntities(world, false);

        List<SafeZoneBox> computedZones = computeSafeZones(layout, plan);
        this.safeZones = computedZones;
        this.activeWorld = world;
        this.activeSpawnRunId = runId;
        this.plannedCount = plan.mobSpawns().size();
        this.dropsAllowed = allowDrops;
        this.homeLocations.clear();
        this.trackedMobs.clear();
        this.paidMobUuids.clear();

        int spawned = 0;
        for (RaidMobSpec spec : plan.mobSpawns()) {
            if (spec == null || isInSafeZoneCoords(computedZones, spec.x(), spec.y(), spec.z())) {
                continue;
            }
            RaidMobArchetype archetype = spec.archetype();
            Class<? extends Entity> rawClass = archetype.entityType().getEntityClass();
            if (rawClass == null || !LivingEntity.class.isAssignableFrom(rawClass)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Class<? extends LivingEntity> entityClass = (Class<? extends LivingEntity>) rawClass;
            Location spawnLoc = new Location(world, spec.x() + 0.5, spec.y(), spec.z() + 0.5);
            acquireChunkTicket(world, Math.floorDiv(spec.x(), 16), Math.floorDiv(spec.z(), 16));
            try {
                LivingEntity entity =
                        world.spawn(
                                spawnLoc,
                                entityClass,
                                CreatureSpawnEvent.SpawnReason.CUSTOM,
                                spawnedEntity -> configureMob(spawnedEntity, archetype, runId));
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

        AttributeInstance maxHealthAttr = entity.getAttribute(Attribute.MAX_HEALTH);
        if (maxHealthAttr != null) {
            maxHealthAttr.setBaseValue(archetype.maxHp());
        }
        entity.setHealth(archetype.maxHp());

        AttributeInstance attackAttr = entity.getAttribute(Attribute.ATTACK_DAMAGE);
        if (attackAttr != null) {
            attackAttr.setBaseValue(archetype.attackDamage());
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
    public int purgeOwnedEntities(World world, boolean purgePendingSelfDrops) {
        stopSafeZoneTask();
        activeSpawnRunId = null;
        trackedMobs.clear();
        homeLocations.clear();
        paidMobUuids.clear();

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
                        && (isOwnedRaidMob(currentTarget)
                                || (currentTarget instanceof Player
                                        && isInSafeZone(currentTarget.getLocation())))) {
                    mob.setTarget(null);
                }
            }
            if (isInSafeZone(entity.getLocation())) {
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

    public void shutdown(World world) {
        stopNewDrops();
        stopSafeZoneTask();
        purgeOwnedEntities(world, false);
        safeZones = List.of();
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
        if (!isOwnedRaidMob(attacker)
                && !isOwnedProjectile(damager)
                && !isOwnedCloudOrOrb(damager)) {
            return;
        }
        if (isOwnedRaidMob(victim)) {
            event.setCancelled(true);
            return;
        }
        if (victim instanceof Player && isInSafeZone(victim.getLocation())) {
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
        if (isOwnedRaidMob(target)) {
            event.setCancelled(true);
            event.setTarget(null);
            return;
        }
        if (target instanceof Player && isInSafeZone(target.getLocation())) {
            event.setCancelled(true);
            event.setTarget(null);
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

        if (!paidMobUuids.add(mobUuid)) {
            return;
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
        List<RaidTreasureGenerator.LootStack> rolled =
                RaidTreasureGenerator.rollMobDrop(archetype, dropSeed);
        for (RaidTreasureGenerator.LootStack loot : rolled) {
            ItemStack stack = new ItemStack(loot.material(), loot.amount());
            if (RaidLootTag.markActiveRun(stack, activeRunId)) {
                event.getDrops().add(stack);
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
        boolean hadTickets = !ticketedChunks.isEmpty();
        ticketedChunks.clear();
        if (!hadTickets || Bukkit.getServer() == null) {
            return;
        }
        try {
            world.removePluginChunkTickets(plugin);
        } catch (RuntimeException ignored) {
            // Best effort release during shutdown or test doubles
        }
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
