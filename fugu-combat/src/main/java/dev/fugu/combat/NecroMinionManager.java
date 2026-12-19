package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.WeaponPowerMath;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Golem;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Skeleton;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

/** Spawns, tracks, and safely isolates Necromancer undead minions. */
public final class NecroMinionManager implements Listener {
    public static final String TAG_MINION = "fugu_combat_minion";
    public static final int MAX_MINIONS_PER_PLAYER = 4;
    public static final long DEFAULT_LIFETIME_MS = 20_000L;
    public static final long GUARDIAN_LIFETIME_MS = 25_000L;

    private final JavaPlugin plugin;
    private final PlayerCombatStore store;
    private final CombatStatsService statsService;
    private final SkillService skills;
    private final NamespacedKey ownerKey;
    private final Map<UUID, CopyOnWriteArrayList<MinionEntry>> byOwner = new ConcurrentHashMap<>();
    private final Map<UUID, MinionEntry> byEntityId = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> preferredTargetByOwner = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastMinionSoulMs = new ConcurrentHashMap<>();
    private CombatTreeService treeService;
    private BukkitTask ticker;

    public NecroMinionManager(
            JavaPlugin plugin,
            PlayerCombatStore store,
            CombatStatsService statsService,
            SkillService skills) {
        this.plugin = plugin;
        this.store = store;
        this.statsService = statsService;
        this.skills = skills;
        this.ownerKey = new NamespacedKey(plugin, "necro_minion_owner");
    }

    public void setTreeService(CombatTreeService treeService) {
        this.treeService = treeService;
    }

    public int capForOwner(UUID ownerId) {
        if (ownerId == null || treeService == null) {
            return MAX_MINIONS_PER_PLAYER;
        }
        return Math.max(1, treeService.activeModifiers(ownerId).minionCapOverride());
    }

    public void trimToCap(Player owner) {
        if (owner == null) {
            return;
        }
        UUID ownerId = owner.getUniqueId();
        CopyOnWriteArrayList<MinionEntry> list = byOwner.get(ownerId);
        if (list == null || list.isEmpty()) {
            return;
        }
        pruneOwnerList(list);
        int cap = capForOwner(ownerId);
        while (list.size() > cap) {
            MinionEntry oldest = list.remove(0);
            byEntityId.remove(oldest.entityId());
            removeMinionEntity(oldest);
        }
    }

    public void start() {
        cleanupOrphanedMinions();
        if (ticker == null) {
            ticker = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 10L, 10L);
        }
    }

    public void stop() {
        if (ticker != null) {
            ticker.cancel();
            ticker = null;
        }
        despawnAll();
    }

    public LivingEntity spawnMinion(
            Player owner,
            Location loc,
            boolean guardian,
            boolean evolved,
            long lifetimeMs,
            double basePower) {
        return spawnMinion(owner, loc, guardian, evolved, lifetimeMs, basePower, 1.0, 1.0);
    }

    public LivingEntity spawnMinion(
            Player owner,
            Location loc,
            boolean guardian,
            boolean evolved,
            long lifetimeMs,
            double basePower,
            double hpMultiplier,
            double attackMultiplier) {
        return spawnMinionInternal(
                owner, loc, guardian, evolved, false, lifetimeMs, basePower, hpMultiplier, attackMultiplier);
    }

    public LivingEntity spawnFrostGuardian(
            Player owner,
            Location loc,
            boolean evolved,
            long lifetimeMs,
            double basePower,
            double hpMultiplier,
            double attackMultiplier) {
        return spawnMinionInternal(
                owner, loc, true, evolved, true, lifetimeMs, basePower, hpMultiplier, attackMultiplier);
    }

    private LivingEntity spawnMinionInternal(
            Player owner,
            Location loc,
            boolean guardian,
            boolean evolved,
            boolean frostGuardian,
            long lifetimeMs,
            double basePower,
            double hpMultiplier,
            double attackMultiplier) {
        if (owner == null || !owner.isOnline() || loc == null || loc.getWorld() == null) {
            return null;
        }
        // B-257 (B222-D182): never spawn a minion into a world other than the owner's current
        // world (e.g. a session must not smuggle minions into fugu_raid). Unknown owner world
        // is fail-closed. The caller simply gets no minion; nothing is spawned or tracked.
        if (!canSpawnMinionInWorld(owner.getWorld(), loc.getWorld())) {
            return null;
        }
        UUID ownerId = owner.getUniqueId();
        CopyOnWriteArrayList<MinionEntry> list =
                byOwner.computeIfAbsent(ownerId, ignored -> new CopyOnWriteArrayList<>());
        pruneOwnerList(list);
        int ownerCap = capForOwner(ownerId);
        while (list.size() >= ownerCap) {
            MinionEntry oldest = list.remove(0);
            byEntityId.remove(oldest.entityId());
            removeMinionEntity(oldest);
        }

        long now = System.currentTimeMillis();
        long ttl = lifetimeMs > 0L ? lifetimeMs : (guardian ? GUARDIAN_LIFETIME_MS : DEFAULT_LIFETIME_MS);
        Class<? extends Mob> mobClass = (guardian || evolved) ? WitherSkeleton.class : Skeleton.class;
        double effectiveHpMult = Math.max(0.5, hpMultiplier);
        double effectiveAtkMult = Math.max(0.5, attackMultiplier);
        double baseHp = frostGuardian
                ? ((evolved ? 36.0 : 24.0) * 2.5)
                : (guardian ? 60.0 : (evolved ? 36.0 : 24.0));
        LivingEntity spawned =
                loc.getWorld()
                        .spawn(
                                loc,
                                mobClass,
                                created -> {
                                    created.setPersistent(false);
                                    created.setRemoveWhenFarAway(false);
                                    created.setCanPickupItems(false);
                                    if (created instanceof Skeleton skel) {
                                        skel.setShouldBurnInDay(false);
                                    }
                                    created.addScoreboardTag(TAG_MINION);
                                    created.getPersistentDataContainer()
                                            .set(
                                                    ownerKey,
                                                    PersistentDataType.STRING,
                                                    ownerId.toString());
                                    applyMinionName(created, guardian, frostGuardian);

                                    double maxHp = baseHp * effectiveHpMult;
                                    AttributeInstance hpAttr = created.getAttribute(Attribute.MAX_HEALTH);
                                    if (hpAttr != null) {
                                        hpAttr.setBaseValue(maxHp);
                                    }
                                    created.setHealth(maxHp);

                                    EntityEquipment eq = created.getEquipment();
                                    if (eq != null) {
                                        if (frostGuardian) {
                                            eq.setHelmet(new ItemStack(Material.DIAMOND_HELMET));
                                            eq.setChestplate(new ItemStack(Material.DIAMOND_CHESTPLATE));
                                            eq.setItemInMainHand(new ItemStack(Material.DIAMOND_SWORD));
                                        } else if (guardian) {
                                            eq.setHelmet(new ItemStack(Material.DIAMOND_HELMET));
                                            eq.setChestplate(new ItemStack(Material.DIAMOND_CHESTPLATE));
                                            eq.setItemInMainHand(new ItemStack(Material.NETHERITE_SWORD));
                                        } else if (evolved) {
                                            eq.setHelmet(new ItemStack(Material.DIAMOND_HELMET));
                                            eq.setChestplate(new ItemStack(Material.IRON_CHESTPLATE));
                                            eq.setItemInMainHand(new ItemStack(Material.DIAMOND_SWORD));
                                        } else {
                                            eq.setHelmet(new ItemStack(Material.IRON_HELMET));
                                            eq.setChestplate(new ItemStack(Material.IRON_CHESTPLATE));
                                            eq.setItemInMainHand(new ItemStack(Material.IRON_SWORD));
                                        }
                                        eq.setHelmetDropChance(0.0f);
                                        eq.setChestplateDropChance(0.0f);
                                        eq.setItemInMainHandDropChance(0.0f);
                                    }
                                });

        MinionEntry entry =
                new MinionEntry(
                        spawned.getUniqueId(),
                        ownerId,
                        now + ttl,
                        guardian,
                        evolved,
                        frostGuardian,
                        Math.max(WeaponPowerMath.MIN_POWER, basePower),
                        effectiveAtkMult);
        list.add(entry);
        byEntityId.put(spawned.getUniqueId(), entry);

        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (spawned.isValid() && !spawned.isDead()) {
                                applyMinionName(spawned, guardian, frostGuardian);
                            }
                        },
                        2L);

        if (frostGuardian) {
            loc.getWorld().spawnParticle(Particle.SNOWFLAKE, loc.clone().add(0, 1.0, 0), 26, 0.45, 0.6, 0.45, 0.04);
            loc.getWorld().playSound(loc, Sound.BLOCK_GLASS_BREAK, 0.8f, 1.4f);
        }
        loc.getWorld().spawnParticle(Particle.SOUL, loc.clone().add(0, 1.0, 0), 14, 0.35, 0.5, 0.35, 0.03);
        loc.getWorld().playSound(loc, Sound.ENTITY_WITHER_SKELETON_AMBIENT, 0.7f, guardian ? 0.8f : 1.1f);

        LivingEntity target = resolveTarget(owner, loc, 14.0);
        if (target != null && !isProtectedFromMinion(target) && !(target instanceof ArmorStand) && spawned instanceof Mob mob) {
            mob.setTarget(target);
        }
        return spawned;
    }

    private static void applyMinionName(LivingEntity entity, boolean guardian, boolean frostGuardian) {
        if (entity == null) {
            return;
        }
        if (frostGuardian) {
            entity.customName(Component.text("氷霜の死霊守護者", NamedTextColor.AQUA));
        } else {
            entity.customName(
                    Component.text(guardian ? "冥府の守護者" : "死霊従者", NamedTextColor.DARK_PURPLE));
        }
        entity.setCustomNameVisible(true);
    }

    public int activeCount(UUID ownerId) {
        return activeMinions(ownerId).size();
    }

    public List<LivingEntity> activeMinions(UUID ownerId) {
        if (ownerId == null) {
            return List.of();
        }
        CopyOnWriteArrayList<MinionEntry> list = byOwner.get(ownerId);
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        List<LivingEntity> result = new ArrayList<>();
        for (MinionEntry entry : list) {
            if (now >= entry.expiresAtMs()) {
                continue;
            }
            Entity entity = plugin.getServer().getEntity(entry.entityId());
            if (entity instanceof LivingEntity living && living.isValid() && !living.isDead()) {
                result.add(living);
            }
        }
        return result;
    }

    public void directMinionsTo(Player owner, LivingEntity target) {
        if (owner == null
                || target == null
                || !skills.isHostileTarget(owner, target)
                || isProtectedFromMinion(target)) {
            return;
        }
        preferredTargetByOwner.put(owner.getUniqueId(), target.getUniqueId());
        for (LivingEntity minion : activeMinions(owner.getUniqueId())) {
            // B-257 (B222-D182): a minion in another world must not be aimed across worlds.
            if (minion instanceof Mob mob
                    && !(target instanceof ArmorStand)
                    && isSameWorldForFollow(minion.getWorld(), target.getWorld())) {
                mob.setTarget(target);
            }
        }
    }

    public void retargetOwnerTarget(Player owner, LivingEntity target) {
        directMinionsTo(owner, target);
    }

    public void onOwnerDamaged(Player owner, Entity attacker) {
        if (owner == null || !(attacker instanceof LivingEntity living)) {
            return;
        }
        if (!skills.isHostileTarget(owner, living)) {
            return;
        }
        directMinionsTo(owner, living);
    }

    public int healAndEmpowerMinions(UUID ownerId, double healAmount, long empowerMs) {
        if (ownerId == null) {
            return 0;
        }
        long now = System.currentTimeMillis();
        int count = 0;
        for (LivingEntity minion : activeMinions(ownerId)) {
            AttributeInstance maxAttr = minion.getAttribute(Attribute.MAX_HEALTH);
            double maxHp = maxAttr == null ? 24.0 : Math.max(1.0, maxAttr.getValue());
            minion.setHealth(Math.min(maxHp, minion.getHealth() + Math.max(0.0, healAmount)));
            MinionEntry entry = byEntityId.get(minion.getUniqueId());
            if (entry != null && empowerMs > 0L) {
                entry.empoweredUntilMs(Math.max(entry.empoweredUntilMs(), now + empowerMs));
            }
            minion.getWorld()
                    .spawnParticle(
                            Particle.SOUL_FIRE_FLAME,
                            minion.getLocation().add(0, 1.0, 0),
                            10,
                            0.3,
                            0.4,
                            0.3,
                            0.02);
            count++;
        }
        return count;
    }

    public boolean isMinion(Entity entity) {
        if (entity == null) {
            return false;
        }
        return entity.getScoreboardTags().contains(TAG_MINION)
                || byEntityId.containsKey(entity.getUniqueId());
    }

    public void despawnMinion(UUID entityId) {
        if (entityId == null) {
            return;
        }
        MinionEntry entry = byEntityId.remove(entityId);
        if (entry != null) {
            CopyOnWriteArrayList<MinionEntry> list = byOwner.get(entry.ownerId());
            if (list != null) {
                list.remove(entry);
            }
            removeMinionEntity(entry);
        } else {
            Entity entity = plugin.getServer().getEntity(entityId);
            if (entity != null && entity.isValid()) {
                entity.remove();
            }
        }
    }

    public void despawnAll(UUID ownerId) {
        if (ownerId == null) {
            return;
        }
        preferredTargetByOwner.remove(ownerId);
        lastMinionSoulMs.remove(ownerId);
        CopyOnWriteArrayList<MinionEntry> list = byOwner.remove(ownerId);
        if (list == null) {
            return;
        }
        for (MinionEntry entry : list) {
            byEntityId.remove(entry.entityId());
            removeMinionEntity(entry);
        }
    }

    public void despawnAll() {
        preferredTargetByOwner.clear();
        lastMinionSoulMs.clear();
        for (MinionEntry entry : new ArrayList<>(byEntityId.values())) {
            removeMinionEntity(entry);
        }
        byEntityId.clear();
        byOwner.clear();
        cleanupOrphanedMinions();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMinionTarget(EntityTargetLivingEntityEvent event) {
        if (!isMinion(event.getEntity())) {
            return;
        }
        LivingEntity target = event.getTarget();
        if (target == null) {
            return;
        }
        if (isProtectedFromMinion(target)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMinionDamage(EntityDamageByEntityEvent event) {
        Entity damager = event.getDamager();
        Entity shooterEntity = null;
        if (damager instanceof Projectile proj && proj.getShooter() instanceof Entity shooter) {
            shooterEntity = shooter;
        }
        Entity effectiveDamager = shooterEntity != null ? shooterEntity : damager;
        if (isMinion(effectiveDamager)) {
            Entity target = event.getEntity();
            if (isProtectedFromMinion(target)) {
                event.setCancelled(true);
                return;
            }
            MinionEntry entry = byEntityId.get(effectiveDamager.getUniqueId());
            if (entry != null) {
                double mult = (entry.frostGuardian()
                        ? 2.20
                        : (entry.guardian() ? 1.45 : (entry.evolved() ? 1.25 : 1.0))) * entry.attackMultiplier();
                if (System.currentTimeMillis() < entry.empoweredUntilMs()) {
                    mult *= 1.35;
                }
                event.setDamage(Math.max(2.0, event.getDamage() * mult));
                if (entry.frostGuardian() && target instanceof LivingEntity livingTarget) {
                    livingTarget.getWorld().spawnParticle(
                            Particle.SNOWFLAKE, livingTarget.getLocation().add(0, 1.0, 0), 10, 0.3, 0.3, 0.3, 0.03);
                    livingTarget.addPotionEffect(
                            new PotionEffect(PotionEffectType.SLOWNESS, 40, 0, false, true, true));
                }
                if (!target.getScoreboardTags().contains(TrainingDummyService.TAG_DUMMY)
                        && !(target instanceof ArmorStand)
                        && skills.souls() != null) {
                    long now = System.currentTimeMillis();
                    Long prev = lastMinionSoulMs.get(entry.ownerId());
                    if (prev == null || now - prev >= 1_500L) {
                        Player owner = plugin.getServer().getPlayer(entry.ownerId());
                        if (owner != null && owner.isOnline() && !owner.isDead()) {
                            lastMinionSoulMs.put(entry.ownerId(), now);
                            skills.souls().add(owner, 3);
                        }
                    }
                }
            }
            return;
        }

        if (isMinion(event.getEntity())) {
            if (effectiveDamager instanceof Player) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMinionDeath(EntityDeathEvent event) {
        if (!isMinion(event.getEntity())) {
            return;
        }
        event.getDrops().clear();
        event.setDroppedExp(0);
        UUID id = event.getEntity().getUniqueId();
        MinionEntry entry = byEntityId.remove(id);
        if (entry != null) {
            CopyOnWriteArrayList<MinionEntry> list = byOwner.get(entry.ownerId());
            if (list != null) {
                list.remove(entry);
            }
        }
    }

    /**
     * B-257 (B222-D182): when chunks (re)load, minions that are tagged but no longer tracked
     * (e.g. their tracking entry was dropped while the chunk was unloaded, or the owner changed
     * world) are orphans: remove them before they can linger as unkillable, non-expiring
     * leftovers. Tracked minions are untouched.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (event == null || event.getEntities() == null) {
            return;
        }
        removeOrphanMinions(event.getEntities(), entityId -> byEntityId.containsKey(entityId));
    }

    /**
     * B-257 (B222-D182): cross-world follow is forbidden. The moment the owner changes world
     * (to {@code fugu_raid} or anywhere else), all of the owner's minions retreat (despawn)
     * instead of being teleported after the owner. The periodic tick applies the same rule as
     * a safety net for any path that bypasses this event.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        if (event == null || event.getPlayer() == null) {
            return;
        }
        despawnAll(event.getPlayer().getUniqueId());
    }

    /** Fail-closed world identity for follow/spawn decisions: both worlds must be known and equal. */
    static boolean isSameWorldForFollow(World first, World second) {
        return first != null && second != null && first.equals(second);
    }

    /** True when a minion must retreat because its world differs from (or cannot be matched to) the owner's. */
    static boolean shouldDespawnForCrossWorld(World minionWorld, World ownerWorld) {
        return !isSameWorldForFollow(minionWorld, ownerWorld);
    }

    /** Spawn is allowed only in the owner's own current world; unknown worlds fail closed. */
    static boolean canSpawnMinionInWorld(World ownerWorld, World spawnWorld) {
        return isSameWorldForFollow(ownerWorld, spawnWorld);
    }

    /** An orphan is a tagged minion entity that this manager no longer tracks. */
    static boolean isOrphanMinion(Entity entity, Predicate<UUID> isTracked) {
        if (entity == null || isTracked == null) {
            return false;
        }
        Set<String> tags = entity.getScoreboardTags();
        if (tags == null || !tags.contains(TAG_MINION)) {
            return false;
        }
        UUID entityId = entity.getUniqueId();
        return entityId == null || !isTracked.test(entityId);
    }

    /** Removes every orphan minion in {@code entities}; returns how many were removed. */
    static int removeOrphanMinions(Collection<? extends Entity> entities, Predicate<UUID> isTracked) {
        if (entities == null) {
            return 0;
        }
        int removed = 0;
        for (Entity entity : entities) {
            if (isOrphanMinion(entity, isTracked)) {
                entity.remove();
                removed++;
            }
        }
        return removed;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (MinionEntry entry : new ArrayList<>(byEntityId.values())) {
            Entity entity = plugin.getServer().getEntity(entry.entityId());
            if (!(entity instanceof Mob mob) || !mob.isValid() || mob.isDead() || now >= entry.expiresAtMs()) {
                despawnMinion(entry.entityId());
                continue;
            }
            Player owner = plugin.getServer().getPlayer(entry.ownerId());
            if (owner == null || !owner.isOnline() || owner.isDead()) {
                despawnMinion(entry.entityId());
                continue;
            }
            CombatPlayer data = store.get(entry.ownerId());
            if (data == null
                    || data.job() != CombatJob.NECROMANCER
                    || data.mode() != CombatMode.COMBAT) {
                despawnMinion(entry.entityId());
                continue;
            }
            if (mob.customName() == null || !mob.isCustomNameVisible()) {
                applyMinionName(mob, entry.guardian(), entry.frostGuardian());
            }
            if (entry.frostGuardian()) {
                mob.getWorld().spawnParticle(
                        Particle.SNOWFLAKE, mob.getLocation().add(0, 1.1, 0), 4, 0.35, 0.4, 0.35, 0.01);
            }
            World ownerWorld = owner.getWorld();
            if (shouldDespawnForCrossWorld(mob.getWorld(), ownerWorld)) {
                // B-257 (B222-D182): retreat instead of the previous unrestricted cross-world
                // follow-teleport (which could drag minions into fugu_raid / safe worlds).
                // despawnMinion also drops tracking; if the entity's chunk is currently
                // unloaded, onEntitiesLoad removes the persisted leftover when it reloads.
                despawnMinion(entry.entityId());
                continue;
            }

            LivingEntity currentTarget = mob.getTarget();
            if (currentTarget != null
                    && (!skills.isHostileTarget(owner, currentTarget) || isProtectedFromMinion(currentTarget))) {
                mob.setTarget(null);
                currentTarget = null;
            }

            LivingEntity preferred = resolveTarget(owner, mob.getLocation(), 14.0);
            if (preferred instanceof ArmorStand dummy) {
                // Vanilla Mob AI ignores ArmorStands, so drive movement & simulated strikes for TrainingDummy.
                mob.setTarget(null);
                double distSq = mob.getLocation().distanceSquared(dummy.getLocation());
                if (distSq > 6.25) {
                    mob.getPathfinder().moveTo(dummy.getLocation(), 1.2);
                }
                if (distSq <= 9.0 && now - entry.lastDummyAttackMs() >= 1_000L) {
                    entry.lastDummyAttackMs(now);
                    Vector look = dummy.getLocation().toVector().subtract(mob.getLocation().toVector());
                    if (look.lengthSquared() > 1.0e-4) {
                        Location face = mob.getLocation();
                        face.setDirection(look);
                        mob.teleport(face);
                    }
                    mob.swingMainHand();
                    double baseDummy = entry.frostGuardian()
                            ? (entry.evolved() ? 0.80 : 0.65) * 2.20
                            : (entry.guardian() ? 1.10 : (entry.evolved() ? 0.80 : 0.65));
                    double mult = baseDummy * entry.attackMultiplier();
                    if (now < entry.empoweredUntilMs()) {
                        mult *= 1.35;
                    }
                    CombatStats stats = statsService.stats(owner);
                    skills.dealDirectCombatDamage(
                            owner, dummy, entry.basePower(), mult, ElementType.DARK, stats, false);
                }
            } else if (preferred != null && currentTarget == null) {
                mob.setTarget(preferred);
            } else if (preferred == null && mob.getLocation().distanceSquared(owner.getLocation()) > 36.0) {
                if (mob.getLocation().distanceSquared(owner.getLocation()) > 576.0) {
                    mob.teleport(owner.getLocation().add(1.2, 0.0, 1.2));
                } else {
                    mob.getPathfinder().moveTo(owner.getLocation(), 1.15);
                }
            }
        }
    }

    private LivingEntity resolveTarget(Player owner, Location origin, double radius) {
        UUID ownerId = owner.getUniqueId();
        UUID preferredId = preferredTargetByOwner.get(ownerId);
        if (preferredId != null) {
            Entity entity = plugin.getServer().getEntity(preferredId);
            if (entity instanceof LivingEntity living
                    && skills.isHostileTarget(owner, living)
                    && !isProtectedFromMinion(living)
                    && living.getWorld().equals(origin.getWorld())
                    && living.getLocation().distanceSquared(origin) <= (radius + 4.0) * (radius + 4.0)) {
                return living;
            }
            preferredTargetByOwner.remove(ownerId, preferredId);
        }
        LivingEntity nearest = null;
        double bestSq = radius * radius;
        for (LivingEntity candidate : skills.nearbyHostiles(owner, origin, radius)) {
            if (isProtectedFromMinion(candidate)) {
                continue;
            }
            double distSq = candidate.getLocation().distanceSquared(origin);
            if (distSq <= bestSq) {
                bestSq = distSq;
                nearest = candidate;
            }
        }
        return nearest;
    }

    boolean isProtectedFromMinion(Entity target) {
        boolean dummy = target instanceof ArmorStand stand && skills.isDummy(stand);
        return isProtectedMinionTarget(target, isMinion(target), dummy);
    }

    static boolean isProtectedMinionTarget(Entity target, boolean minion, boolean dummy) {
        if (target == null) {
            return true;
        }
        if (target instanceof Player
                || target instanceof AbstractVillager
                || target instanceof Golem
                || minion
                || PetTargetGuard.isProtectedPet(target)) {
            return true;
        }
        if (target instanceof ArmorStand) {
            return !dummy;
        }
        return false;
    }

    private void pruneOwnerList(CopyOnWriteArrayList<MinionEntry> list) {
        long now = System.currentTimeMillis();
        for (MinionEntry entry : new ArrayList<>(list)) {
            Entity e = plugin.getServer().getEntity(entry.entityId());
            if (!(e instanceof LivingEntity living) || !living.isValid() || living.isDead() || now >= entry.expiresAtMs()) {
                list.remove(entry);
                byEntityId.remove(entry.entityId());
                removeMinionEntity(entry);
            }
        }
    }

    private void removeMinionEntity(MinionEntry entry) {
        if (entry == null) {
            return;
        }
        Entity entity = plugin.getServer().getEntity(entry.entityId());
        if (entity != null && entity.isValid()) {
            entity.getWorld()
                    .spawnParticle(
                            Particle.LARGE_SMOKE,
                            entity.getLocation().add(0, 0.9, 0),
                            8,
                            0.25,
                            0.35,
                            0.25,
                            0.02);
            entity.remove();
        }
    }

    private void cleanupOrphanedMinions() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (entity.getScoreboardTags().contains(TAG_MINION)) {
                    entity.remove();
                }
            }
        }
    }

    private static final class MinionEntry {
        private final UUID entityId;
        private final UUID ownerId;
        private final long expiresAtMs;
        private final boolean guardian;
        private final boolean evolved;
        private final boolean frostGuardian;
        private final double basePower;
        private final double attackMultiplier;
        private long lastDummyAttackMs;
        private long empoweredUntilMs;

        private MinionEntry(
                UUID entityId,
                UUID ownerId,
                long expiresAtMs,
                boolean guardian,
                boolean evolved,
                boolean frostGuardian,
                double basePower,
                double attackMultiplier) {
            this.entityId = entityId;
            this.ownerId = ownerId;
            this.expiresAtMs = expiresAtMs;
            this.guardian = guardian;
            this.evolved = evolved;
            this.frostGuardian = frostGuardian;
            this.basePower = basePower;
            this.attackMultiplier = attackMultiplier;
        }

        boolean frostGuardian() {
            return frostGuardian;
        }

        UUID entityId() {
            return entityId;
        }

        UUID ownerId() {
            return ownerId;
        }

        long expiresAtMs() {
            return expiresAtMs;
        }

        boolean guardian() {
            return guardian;
        }

        boolean evolved() {
            return evolved;
        }

        double basePower() {
            return basePower;
        }

        double attackMultiplier() {
            return attackMultiplier;
        }

        long lastDummyAttackMs() {
            return lastDummyAttackMs;
        }

        void lastDummyAttackMs(long lastDummyAttackMs) {
            this.lastDummyAttackMs = lastDummyAttackMs;
        }

        long empoweredUntilMs() {
            return empoweredUntilMs;
        }

        void empoweredUntilMs(long empoweredUntilMs) {
            this.empoweredUntilMs = empoweredUntilMs;
        }
    }
}
