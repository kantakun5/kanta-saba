package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sittable;
import org.bukkit.entity.Wolf;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Manages non-persistent Wolf mouth weapon {@link ItemDisplay} visuals and sit-able Pet Backpack
 * carrying (mutually exclusive with vanilla passenger Carry; damage/suffocation still apply per D-069).
 */
public final class PetVisualService {
    public static final String WEAPON_DISPLAY_TAG = "fugu_pet_weapon_display";

    private final JavaPlugin plugin;
    private final PetRpgSettings settings;
    private final PetGearKeys keys;
    private final PetGearStore gearStore;
    private final PetRegistryStore registryStore;

    private final Map<UUID, UUID> wolfDisplayIds = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> backpackByOwner = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> ownerByBackpackPet = new ConcurrentHashMap<>();

    public PetVisualService(
            JavaPlugin plugin,
            PetRpgSettings settings,
            PetGearKeys keys,
            PetGearStore gearStore,
            PetRegistryStore registryStore) {
        this.plugin = plugin;
        this.settings = settings;
        this.keys = keys;
        this.gearStore = gearStore;
        this.registryStore = registryStore;
    }

    public void syncWolfWeapon(Wolf wolf, ItemStack weapon) {
        if (wolf == null) {
            return;
        }
        UUID wolfId = wolf.getUniqueId();
        if (!settings.wolfWeaponDisplay()
                || !wolf.isValid()
                || wolf.isDead()
                || weapon == null
                || weapon.isEmpty()) {
            removeWolfDisplay(wolfId);
            return;
        }
        ItemDisplay display = resolveWolfDisplay(wolfId);
        Location snout = wolfSnoutLocation(wolf);
        if (display == null || !display.isValid() || !display.getWorld().equals(snout.getWorld())) {
            removeWolfDisplay(wolfId);
            display = spawnWolfDisplay(wolf, snout, weapon);
            if (display != null) {
                wolfDisplayIds.put(wolfId, display.getUniqueId());
            }
            return;
        }
        ItemStack shown = weapon.clone();
        shown.setAmount(1);
        if (!shown.isSimilar(display.getItemStack())) {
            display.setItemStack(shown);
        }
        display.teleport(snout);
    }

    public void syncWolfFromStore(Wolf wolf) {
        if (wolf == null) {
            return;
        }
        syncWolfWeapon(wolf, gearStore.readWeapon(wolf));
    }

    public void removeWolfDisplay(UUID wolfId) {
        if (wolfId == null) {
            return;
        }
        UUID displayId = wolfDisplayIds.remove(wolfId);
        if (displayId == null) {
            return;
        }
        Entity entity = Bukkit.getEntity(displayId);
        if (entity != null && entity.isValid()) {
            entity.remove();
        }
    }

    public void sweepOrphanedDisplays(World world) {
        if (world == null) {
            return;
        }
        for (ItemDisplay display : world.getEntitiesByClass(ItemDisplay.class)) {
            if (!isWeaponDisplay(display)) {
                continue;
            }
            String rawPetId = display.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING);
            UUID petId = parseUuid(rawPetId);
            if (petId == null) {
                display.remove();
                continue;
            }
            Entity pet = Bukkit.getEntity(petId);
            if (!(pet instanceof Wolf wolf) || !wolf.isValid() || wolf.isDead()) {
                wolfDisplayIds.remove(petId);
                display.remove();
                continue;
            }
            UUID tracked = wolfDisplayIds.get(petId);
            if (tracked != null && !tracked.equals(display.getUniqueId())) {
                display.remove();
            }
        }
    }

    public boolean isWeaponDisplay(Entity entity) {
        if (!(entity instanceof ItemDisplay display)) {
            return false;
        }
        if (display.getScoreboardTags().contains(WEAPON_DISPLAY_TAG)) {
            return true;
        }
        Byte flag = display.getPersistentDataContainer().get(keys.weaponDisplay, PersistentDataType.BYTE);
        return flag != null && flag == (byte) 1;
    }

    public boolean isInBackpack(Entity entity) {
        if (entity == null) {
            return false;
        }
        if (ownerByBackpackPet.containsKey(entity.getUniqueId())) {
            return true;
        }
        Byte flag = entity.getPersistentDataContainer().get(keys.backpackPet, PersistentDataType.BYTE);
        return flag != null && flag == (byte) 1;
    }

    public UUID backpackPetOf(UUID ownerId) {
        return ownerId == null ? null : backpackByOwner.get(ownerId);
    }

    public UUID backpackOwnerOf(UUID petId) {
        return petId == null ? null : ownerByBackpackPet.get(petId);
    }

    public void recoverOrphanedBackpack(org.bukkit.entity.LivingEntity pet) {
        if (pet == null || ownerByBackpackPet.containsKey(pet.getUniqueId())) {
            return;
        }
        Byte flag = pet.getPersistentDataContainer().get(keys.backpackPet, PersistentDataType.BYTE);
        if (flag != null && flag == (byte) 1) {
            releaseBackpackState(pet, null);
            registryStore.saveAsync();
        }
    }

    public boolean startBackpack(Player owner, Entity pet) {
        if (owner == null || pet == null || !settings.backpackEnabled()) {
            return false;
        }
        if (!PetSpecies.isBackpackEligible(pet.getType()) || !pet.isValid() || pet.isDead()) {
            return false;
        }
        // Mutually exclusive with Carry (passengers) and any existing backpack pet.
        if (!owner.getPassengers().isEmpty()) {
            for (Entity passenger : List.copyOf(owner.getPassengers())) {
                owner.removePassenger(passenger);
            }
        }
        if (pet.getVehicle() != null) {
            pet.leaveVehicle();
        }
        UUID existing = backpackByOwner.get(owner.getUniqueId());
        if (existing != null && !existing.equals(pet.getUniqueId())) {
            stopBackpack(owner);
        }
        backpackByOwner.put(owner.getUniqueId(), pet.getUniqueId());
        ownerByBackpackPet.put(pet.getUniqueId(), owner.getUniqueId());
        pet.getPersistentDataContainer().set(keys.backpackPet, PersistentDataType.BYTE, (byte) 1);
        if (pet instanceof Mob mob) {
            mob.setTarget(null);
            mob.setAware(false);
        }
        if (pet instanceof Sittable sittable) {
            sittable.setSitting(true);
        }
        PetRecord record = registryStore.getPet(pet.getUniqueId());
        if (record != null) {
            record.setBackpack(true);
            record.setSitting(true);
        }
        pet.teleport(backpackLocation(owner));
        return true;
    }

    public boolean stopBackpack(Player owner) {
        if (owner == null) {
            return false;
        }
        UUID petId = backpackByOwner.remove(owner.getUniqueId());
        if (petId == null) {
            return false;
        }
        ownerByBackpackPet.remove(petId);
        Entity pet = Bukkit.getEntity(petId);
        releaseBackpackState(pet, owner.getLocation());
        return true;
    }

    public void stopBackpackByPet(UUID petId) {
        if (petId == null) {
            return;
        }
        UUID ownerId = ownerByBackpackPet.remove(petId);
        if (ownerId != null) {
            backpackByOwner.remove(ownerId, petId);
        }
        Entity pet = Bukkit.getEntity(petId);
        Player owner = ownerId == null ? null : Bukkit.getPlayer(ownerId);
        releaseBackpackState(pet, owner != null ? owner.getLocation() : null);
    }

    public void tickVisuals() {
        tickBackpacks();
        tickWolfDisplays();
    }

    public void teleportBackpackOnPlayerMove(Player owner, Location destination) {
        if (owner == null || destination == null || destination.getWorld() == null) {
            return;
        }
        UUID petId = backpackByOwner.get(owner.getUniqueId());
        if (petId == null) {
            return;
        }
        Entity pet = Bukkit.getEntity(petId);
        if (pet == null || !pet.isValid() || pet.isDead()) {
            stopBackpackByPet(petId);
            return;
        }
        Location target = backpackLocationForBase(destination);
        pet.teleport(target);
        pet.setFallDistance(0.0f);
    }

    public void clearAll() {
        for (UUID wolfId : new ArrayList<>(wolfDisplayIds.keySet())) {
            removeWolfDisplay(wolfId);
        }
        for (Map.Entry<UUID, UUID> entry : new ArrayList<>(backpackByOwner.entrySet())) {
            Player owner = Bukkit.getPlayer(entry.getKey());
            Entity pet = Bukkit.getEntity(entry.getValue());
            releaseBackpackState(pet, owner != null ? owner.getLocation() : null);
        }
        backpackByOwner.clear();
        ownerByBackpackPet.clear();
    }

    private void tickBackpacks() {
        Iterator<Map.Entry<UUID, UUID>> it = backpackByOwner.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, UUID> entry = it.next();
            UUID ownerId = entry.getKey();
            UUID petId = entry.getValue();
            Player owner = Bukkit.getPlayer(ownerId);
            Entity pet = Bukkit.getEntity(petId);
            if (owner == null || !owner.isOnline() || owner.isDead() || pet == null || !pet.isValid() || pet.isDead()) {
                it.remove();
                ownerByBackpackPet.remove(petId);
                releaseBackpackState(pet, owner != null && owner.isOnline() ? owner.getLocation() : null);
                continue;
            }
            if (!owner.getPassengers().isEmpty()) {
                it.remove();
                ownerByBackpackPet.remove(petId);
                releaseBackpackState(pet, owner.getLocation());
                continue;
            }
            Location target = backpackLocation(owner);
            if (!pet.getWorld().equals(target.getWorld())
                    || pet.getLocation().distanceSquared(target) > 0.04d) {
                pet.teleport(target);
            }
            pet.setFallDistance(0.0f);
            if (pet instanceof Mob mob && mob.getTarget() != null) {
                mob.setTarget(null);
            }
        }
    }

    private void tickWolfDisplays() {
        if (!settings.wolfWeaponDisplay()) {
            if (!wolfDisplayIds.isEmpty()) {
                for (UUID wolfId : new ArrayList<>(wolfDisplayIds.keySet())) {
                    removeWolfDisplay(wolfId);
                }
            }
            return;
        }
        for (UUID wolfId : new ArrayList<>(wolfDisplayIds.keySet())) {
            Entity entity = Bukkit.getEntity(wolfId);
            if (!(entity instanceof Wolf wolf) || !wolf.isValid() || wolf.isDead()) {
                removeWolfDisplay(wolfId);
                continue;
            }
            ItemStack weapon = gearStore.readWeapon(wolf);
            if (weapon == null || weapon.isEmpty()) {
                removeWolfDisplay(wolfId);
                continue;
            }
            syncWolfWeapon(wolf, weapon);
        }
    }

    private void releaseBackpackState(Entity pet, Location safeLoc) {
        if (pet == null) {
            return;
        }
        pet.getPersistentDataContainer().remove(keys.backpackPet);
        if (pet instanceof Mob mob) {
            mob.setAware(true);
        }
        if (pet instanceof Sittable sittable) {
            sittable.setSitting(false);
        }
        if (safeLoc != null && safeLoc.getWorld() != null && pet.isValid() && !pet.isDead()) {
            pet.teleport(safeLoc);
            pet.setFallDistance(0.0f);
        }
        PetRecord record = registryStore.getPet(pet.getUniqueId());
        if (record != null) {
            record.setBackpack(false);
            record.setSitting(false);
        }
    }

    private ItemDisplay resolveWolfDisplay(UUID wolfId) {
        UUID displayId = wolfDisplayIds.get(wolfId);
        if (displayId == null) {
            return null;
        }
        Entity entity = Bukkit.getEntity(displayId);
        if (entity instanceof ItemDisplay display && display.isValid()) {
            return display;
        }
        return null;
    }

    private ItemDisplay spawnWolfDisplay(Wolf wolf, Location snout, ItemStack weapon) {
        World world = snout.getWorld();
        if (world == null) {
            return null;
        }
        ItemStack shown = weapon.clone();
        shown.setAmount(1);
        return world.spawn(snout, ItemDisplay.class, display -> {
            display.setPersistent(false);
            display.setItemStack(shown);
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.THIRDPERSON_RIGHTHAND);
            display.setTeleportDuration(2);
            display.setViewRange(0.75f);
            display.setTransformation(
                    new Transformation(
                            new Vector3f(0.0f, 0.0f, 0.0f),
                            new AxisAngle4f((float) Math.toRadians(90.0), 1.0f, 0.0f, 0.0f),
                            new Vector3f(0.45f, 0.45f, 0.45f),
                            new AxisAngle4f((float) Math.toRadians(35.0), 0.0f, 0.0f, 1.0f)));
            display.addScoreboardTag(WEAPON_DISPLAY_TAG);
            PersistentDataContainer pdc = display.getPersistentDataContainer();
            pdc.set(keys.weaponDisplay, PersistentDataType.BYTE, (byte) 1);
            pdc.set(keys.petId, PersistentDataType.STRING, wolf.getUniqueId().toString());
        });
    }

    private static Location wolfSnoutLocation(Wolf wolf) {
        Location eye = wolf.getEyeLocation();
        double yawRad = Math.toRadians(eye.getYaw());
        double forwardX = -Math.sin(yawRad) * 0.42d;
        double forwardZ = Math.cos(yawRad) * 0.42d;
        double yOffset = wolf.isSitting() ? -0.18d : -0.14d;
        Location loc = eye.clone().add(forwardX, yOffset, forwardZ);
        loc.setPitch(0.0f);
        return loc;
    }

    private static Location backpackLocation(Player owner) {
        return backpackLocationForBase(owner.getLocation());
    }

    private static Location backpackLocationForBase(Location base) {
        double yawRad = Math.toRadians(base.getYaw());
        double backX = Math.sin(yawRad) * 0.42d;
        double backZ = -Math.cos(yawRad) * 0.42d;
        Location loc = base.clone().add(backX, 0.72d, backZ);
        loc.setPitch(0.0f);
        return loc;
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
