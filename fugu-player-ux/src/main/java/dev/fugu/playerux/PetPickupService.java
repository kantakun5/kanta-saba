package dev.fugu.playerux;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Tracks upgraded pets via lifecycle events and runs 10-tick auto-pickup (respecting
 * {@code canPlayerPickup()} + {@link EntityPickupItemEvent}) and 40-tick auto-regen.
 */
public final class PetPickupService implements Listener {
    static final long PICKUP_PERIOD_TICKS = 10L;
    static final long REGEN_PERIOD_TICKS = 40L;

    @FunctionalInterface
    interface PickupEventGate {
        boolean allowPickup(Player owner, Item item, int remaining);
    }

    private final JavaPlugin plugin;
    private final PetUpgradeStore upgradeStore;
    private final Function<UUID, Entity> entityLookup;
    private final PickupEventGate pickupEventGate;
    private final Set<UUID> trackedPets = ConcurrentHashMap.newKeySet();
    private int pickupTaskId = -1;
    private int regenTaskId = -1;

    public PetPickupService(JavaPlugin plugin, PetUpgradeStore upgradeStore) {
        this(plugin, upgradeStore, Bukkit::getEntity, PetPickupService::fireBukkitPickupEvent);
    }

    PetPickupService(
            JavaPlugin plugin,
            PetUpgradeStore upgradeStore,
            Function<UUID, Entity> entityLookup,
            PickupEventGate pickupEventGate) {
        this.plugin = plugin;
        this.upgradeStore = upgradeStore;
        this.entityLookup = entityLookup != null ? entityLookup : Bukkit::getEntity;
        this.pickupEventGate =
                pickupEventGate != null ? pickupEventGate : PetPickupService::fireBukkitPickupEvent;
    }

    public void start() {
        stop();
        registerLoadedPets();
        if (!plugin.isEnabled()) {
            return;
        }
        pickupTaskId =
                Bukkit.getScheduler()
                        .runTaskTimer(plugin, this::tickPickup, PICKUP_PERIOD_TICKS, PICKUP_PERIOD_TICKS)
                        .getTaskId();
        regenTaskId =
                Bukkit.getScheduler()
                        .runTaskTimer(plugin, this::tickRegen, REGEN_PERIOD_TICKS, REGEN_PERIOD_TICKS)
                        .getTaskId();
    }

    public void stop() {
        if (pickupTaskId != -1) {
            Bukkit.getScheduler().cancelTask(pickupTaskId);
            pickupTaskId = -1;
        }
        if (regenTaskId != -1) {
            Bukkit.getScheduler().cancelTask(regenTaskId);
            regenTaskId = -1;
        }
    }

    public void registerLoadedPets() {
        for (World world : Bukkit.getWorlds()) {
            if (world == null) {
                continue;
            }
            for (LivingEntity living : world.getEntitiesByClass(LivingEntity.class)) {
                trackPet(living);
            }
        }
    }

    public void trackPet(Entity entity) {
        if (entity instanceof LivingEntity living
                && isSupportedPet(living)
                && upgradeStore.hasAnyUpgrade(living)) {
            trackedPets.add(living.getUniqueId());
        }
    }

    public void untrackPet(UUID petId) {
        if (petId != null) {
            trackedPets.remove(petId);
        }
    }

    public int trackedPetCount() {
        return trackedPets.size();
    }

    public Set<UUID> trackedPetsSnapshot() {
        return Set.copyOf(trackedPets);
    }

    @EventHandler
    public void onEntityAdd(EntityAddToWorldEvent event) {
        trackPet(event.getEntity());
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        for (Entity entity : event.getChunk().getEntities()) {
            trackPet(entity);
        }
    }

    @EventHandler
    public void onEntityDeath(EntityDeathEvent event) {
        untrackPet(event.getEntity().getUniqueId());
    }

    @EventHandler
    public void onEntityRemove(EntityRemoveEvent event) {
        untrackPet(event.getEntity().getUniqueId());
    }

    public void tickPickup() {
        for (UUID petId : List.copyOf(trackedPets)) {
            Entity raw = entityLookup.apply(petId);
            if (!(raw instanceof LivingEntity pet)
                    || !isSupportedPet(pet)
                    || !upgradeStore.hasAnyUpgrade(pet)) {
                trackedPets.remove(petId);
                continue;
            }
            World world = pet.getWorld();
            if (world == null || !PetPickupRules.isWorldEligible(world.getName())) {
                continue;
            }
            int pickupLv = upgradeStore.level(pet, PetUpgradeType.PICKUP);
            if (pickupLv <= 0 || !upgradeStore.isPickupEnabled(pet)) {
                continue;
            }
            Player owner = resolveEligibleOwner(pet, world);
            if (owner == null) {
                continue;
            }
            double radius = upgradeStore.config().pickupRadius(pickupLv);
            if (radius <= 0.0d) {
                continue;
            }
            collectNearby(pet, world, owner, radius);
        }
    }

    public void tickRegen() {
        for (UUID petId : List.copyOf(trackedPets)) {
            Entity raw = entityLookup.apply(petId);
            if (!(raw instanceof LivingEntity pet)
                    || !isSupportedPet(pet)
                    || !upgradeStore.hasAnyUpgrade(pet)) {
                trackedPets.remove(petId);
                continue;
            }
            int regenLv = upgradeStore.level(pet, PetUpgradeType.REGEN);
            if (regenLv <= 0) {
                continue;
            }
            double heal = upgradeStore.config().regenPerCycle(regenLv);
            if (heal <= 0.0d) {
                continue;
            }
            AttributeInstance maxAttr = pet.getAttribute(Attribute.MAX_HEALTH);
            double maxHp = maxAttr != null ? maxAttr.getValue() : 0.0d;
            double curHp = pet.getHealth();
            if (maxHp > 0.0d && curHp > 0.0d && curHp < maxHp) {
                pet.setHealth(Math.min(maxHp, curHp + heal));
            }
        }
    }

    private void collectNearby(LivingEntity pet, World world, Player owner, double radius) {
        Location petLoc = pet.getLocation();
        UUID ownerId = owner.getUniqueId();
        boolean pickedAny = false;
        for (Entity nearby : pet.getNearbyEntities(radius, radius, radius)) {
            if (!(nearby instanceof Item item)) {
                continue;
            }
            if (!PetPickupRules.isWithinPickupRadius(item.getLocation().distanceSquared(petLoc), radius)) {
                continue;
            }
            ItemStack stack = item.getItemStack();
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                continue;
            }
            boolean canPlayerPickup = PetPickupRules.canPlayerPickup(item);
            boolean hasEscrowToken = PetPickupRules.hasEscrowToken(item, stack);
            boolean hasRaidLoot = PetPickupRules.hasRaidLootTag(item, stack);
            if (!PetPickupRules.isItemEntityCollectible(
                    item.isDead(),
                    item.isValid(),
                    item.getPickupDelay(),
                    canPlayerPickup,
                    hasEscrowToken,
                    hasRaidLoot)) {
                continue;
            }
            if (!PetPickupRules.isOwnerAllowed(ownerId, item.getOwner())) {
                continue;
            }
            int remainingEstimate =
                    PetPickupRules.estimateLeftover(owner.getInventory().getStorageContents(), stack);
            if (remainingEstimate >= stack.getAmount()) {
                continue;
            }
            boolean allowed;
            try {
                allowed = pickupEventGate.allowPickup(owner, item, remainingEstimate);
            } catch (RuntimeException ex) {
                allowed = false;
            }
            if (!allowed || item.isDead() || !item.isValid()) {
                continue;
            }
            ItemStack afterEvent = item.getItemStack();
            if (afterEvent == null || afterEvent.getType().isAir() || afterEvent.getAmount() <= 0) {
                continue;
            }
            int originalAmount = afterEvent.getAmount();
            Map<Integer, ItemStack> leftover = owner.getInventory().addItem(afterEvent.clone());
            PetPickupRules.AddOutcome outcome =
                    PetPickupRules.computeRemainingAfterAdd(originalAmount, leftover);
            if (outcome.shouldRemove()) {
                item.remove();
                pickedAny = true;
            } else if (outcome.anyCollected()) {
                ItemStack remaining = afterEvent.clone();
                remaining.setAmount(outcome.remainingAmount());
                item.setItemStack(remaining);
                pickedAny = true;
            }
        }
        if (pickedAny) {
            world.playSound(petLoc, Sound.ENTITY_ITEM_PICKUP, 0.4f, 1.2f);
            world.spawnParticle(
                    Particle.HAPPY_VILLAGER,
                    petLoc.clone().add(0.0d, 0.6d, 0.0d),
                    2,
                    0.25d,
                    0.25d,
                    0.25d,
                    0.0d);
        }
    }

    private static boolean fireBukkitPickupEvent(Player owner, Item item, int remaining) {
        try {
            EntityPickupItemEvent pickupEvent = new EntityPickupItemEvent(owner, item, remaining);
            var server = Bukkit.getServer();
            if (server == null || server.getPluginManager() == null) {
                return false;
            }
            server.getPluginManager().callEvent(pickupEvent);
            return !pickupEvent.isCancelled();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static boolean isSupportedPet(LivingEntity entity) {
        if (entity == null || entity.isDead() || !entity.isValid() || entity instanceof AbstractHorse) {
            return false;
        }
        return PetSpecies.canHaveGear(entity.getType(), entity instanceof Tameable);
    }

    private static Player resolveEligibleOwner(Entity pet, World petWorld) {
        if (pet instanceof Tameable tameable) {
            if (!tameable.isTamed() || tameable.getOwnerUniqueId() == null) {
                return null;
            }
            return eligibleOnlinePlayer(tameable.getOwnerUniqueId(), pet, petWorld);
        }
        if (pet instanceof Fox fox) {
            var first = fox.getFirstTrustedPlayer();
            if (first != null) {
                Player candidate = eligibleOnlinePlayer(first.getUniqueId(), pet, petWorld);
                if (candidate != null) {
                    return candidate;
                }
            }
            var second = fox.getSecondTrustedPlayer();
            if (second != null) {
                return eligibleOnlinePlayer(second.getUniqueId(), pet, petWorld);
            }
        }
        return null;
    }

    private static Player eligibleOnlinePlayer(UUID ownerId, Entity pet, World petWorld) {
        if (ownerId == null) {
            return null;
        }
        Player owner = Bukkit.getPlayer(ownerId);
        if (owner == null || !owner.isOnline() || owner.isDead()) {
            return null;
        }
        if (!petWorld.equals(owner.getWorld())) {
            return null;
        }
        if (!PetPickupRules.isEligibleGameMode(owner.getGameMode())) {
            return null;
        }
        if (!PetPickupRules.isWithinOwnerRange(pet.getLocation().distanceSquared(owner.getLocation()))) {
            return null;
        }
        return owner;
    }
}
