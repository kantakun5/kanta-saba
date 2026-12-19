package dev.fugu.playerux;

import dev.fugu.playerux.PetWireCodec.BackAccessoryEntry;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Axolotl;
import org.bukkit.entity.Cat;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Fox;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Parrot;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sittable;
import org.bukkit.entity.TropicalFish;
import org.bukkit.entity.Wolf;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Manages non-persistent Wolf mouth weapon {@link ItemDisplay} visuals and all-species Pet Backpack
 * carrying with safe storage (B-183 3-A), vanilla fallback 3D carriers/aquariums, and FPB1 metadata.
 */
public final class PetVisualService {
    public static final String WEAPON_DISPLAY_TAG = "fugu_pet_weapon_display";

    public record SpeciesColorPalette(int primaryColor, int secondaryColor, int accentColor, String variantKey) {}

    interface RuntimeBridge {
        RuntimeBridge BUKKIT = new RuntimeBridge() {
            @Override
            public Double getBaseScale(LivingEntity entity) {
                AttributeInstance attr = entity.getAttribute(Attribute.SCALE);
                return attr != null ? attr.getBaseValue() : null;
            }

            @Override
            public void setBaseScale(LivingEntity entity, double value) {
                AttributeInstance attr = entity.getAttribute(Attribute.SCALE);
                if (attr != null) {
                    attr.setBaseValue(value);
                }
            }

            @Override
            public Entity entity(UUID id) {
                return Bukkit.getEntity(id);
            }

            @Override
            public Player player(UUID id) {
                return Bukkit.getPlayer(id);
            }

            @Override
            public World world(UUID id) {
                return Bukkit.getWorld(id);
            }

            @Override
            public List<Display> spawnCarrier(
                    World world,
                    Location anchor,
                    UUID petId,
                    EntityType species,
                    PetGearKeys keys,
                    Consumer<Display> preRegister) {
                return PetBackpackCarrierBuilder.spawnCarrier(world, anchor, petId, species, keys, preRegister);
            }
        };

        Double getBaseScale(LivingEntity entity);

        void setBaseScale(LivingEntity entity, double value);

        Entity entity(UUID id);

        Player player(UUID id);

        World world(UUID id);

        List<Display> spawnCarrier(
                World world,
                Location anchor,
                UUID petId,
                EntityType species,
                PetGearKeys keys,
                Consumer<Display> preRegister);
    }

    private final JavaPlugin plugin;
    private final PetRpgSettings settings;
    private final PetGearKeys keys;
    private final PetGearStore gearStore;
    private final PetRegistryStore registryStore;
    private final RuntimeBridge runtimeBridge;

    private final Map<UUID, UUID> wolfDisplayIds = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> backpackByOwner = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> ownerByBackpackPet = new ConcurrentHashMap<>();
    private final Map<UUID, List<Display>> backpackDisplaysByPet = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> lastBackpackWorldByPet = new ConcurrentHashMap<>();
    private final Set<UUID> spawningBackpackPets = ConcurrentHashMap.newKeySet();
    private final Set<UUID> teleportingBackpackPets = ConcurrentHashMap.newKeySet();
    private int backpackTickCounter = 0;
    private volatile Consumer<World> backAccessoryListener;
    private volatile Consumer<UUID> backpackDismountListener;
    private volatile Predicate<UUID> weaponSuppressPredicate;

    public PetVisualService(
            JavaPlugin plugin,
            PetRpgSettings settings,
            PetGearKeys keys,
            PetGearStore gearStore,
            PetRegistryStore registryStore) {
        this(plugin, settings, keys, gearStore, registryStore, RuntimeBridge.BUKKIT);
    }

    PetVisualService(
            JavaPlugin plugin,
            PetRpgSettings settings,
            PetGearKeys keys,
            PetGearStore gearStore,
            PetRegistryStore registryStore,
            RuntimeBridge runtimeBridge) {
        this.plugin = plugin;
        this.settings = settings;
        this.keys = keys;
        this.gearStore = gearStore;
        this.registryStore = registryStore;
        this.runtimeBridge = runtimeBridge == null ? RuntimeBridge.BUKKIT : runtimeBridge;
    }

    void setBackAccessoryListener(Consumer<World> listener) {
        this.backAccessoryListener = listener;
    }

    void setBackpackDismountListener(Consumer<UUID> listener) {
        this.backpackDismountListener = listener;
    }

    void setWeaponSuppressPredicate(Predicate<UUID> predicate) {
        this.weaponSuppressPredicate = predicate;
    }

    private boolean isWeaponSuppressed(UUID petId) {
        Predicate<UUID> pred = this.weaponSuppressPredicate;
        return pred != null && petId != null && pred.test(petId);
    }

    public boolean isSpawningBackpackPet(UUID petId) {
        return petId != null && spawningBackpackPets.contains(petId);
    }

    public boolean isTeleportingBackpackPet(UUID petId) {
        return petId != null && teleportingBackpackPets.contains(petId);
    }

    private void notifyBackpackAutoDismounted(UUID ownerId) {
        Consumer<UUID> listener = this.backpackDismountListener;
        if (listener != null && ownerId != null) {
            listener.accept(ownerId);
        }
    }

    public void notifyBackAccessoryChanged(World world) {
        Consumer<World> listener = this.backAccessoryListener;
        if (listener != null && world != null) {
            listener.accept(world);
        }
    }

    public void syncWolfWeapon(Wolf wolf, ItemStack weapon) {
        if (wolf == null) {
            return;
        }
        UUID wolfId = wolf.getUniqueId();
        if (!settings.wolfWeaponDisplay()
                || !wolf.isValid()
                || wolf.isDead()
                || isInBackpack(wolf)
                || isCarriedByPlayer(wolf)
                || isWeaponSuppressed(wolfId)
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
            if (!(pet instanceof Wolf wolf) || !wolf.isValid() || wolf.isDead() || isInBackpack(wolf) || isCarriedByPlayer(wolf) || isWeaponSuppressed(petId)) {
                wolfDisplayIds.remove(petId);
                display.remove();
                continue;
            }
            UUID tracked = wolfDisplayIds.get(petId);
            if (tracked != null && !tracked.equals(display.getUniqueId())) {
                display.remove();
            }
        }
        for (Display display : world.getEntitiesByClass(Display.class)) {
            if (!isBackpackDisplay(display)) {
                continue;
            }
            String rawPetId = display.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING);
            UUID petId = parseUuid(rawPetId);
            if (petId != null && spawningBackpackPets.contains(petId)) {
                continue;
            }
            if (petId == null || !ownerByBackpackPet.containsKey(petId)) {
                display.remove();
                continue;
            }
            Entity pet = runtimeBridge.entity(petId);
            if (pet == null || !pet.isValid() || pet.isDead()) {
                display.remove();
                continue;
            }
            List<Display> tracked = backpackDisplaysByPet.get(petId);
            if (tracked == null || !containsDisplayUuid(tracked, display.getUniqueId())) {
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

    public boolean isBackpackDisplay(Entity entity) {
        return PetBackpackCarrierBuilder.isBackpackDisplay(entity, keys);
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

    public boolean isCarriedByPlayer(Entity entity) {
        return entity != null && entity.getVehicle() instanceof Player;
    }

    public UUID backpackPetOf(UUID ownerId) {
        return ownerId == null ? null : backpackByOwner.get(ownerId);
    }

    public UUID backpackOwnerOf(UUID petId) {
        return petId == null ? null : ownerByBackpackPet.get(petId);
    }

    public void recoverOrphanedBackpack(LivingEntity pet) {
        if (pet == null || ownerByBackpackPet.containsKey(pet.getUniqueId())) {
            return;
        }
        PersistentDataContainer pdc = pet.getPersistentDataContainer();
        Byte flag = pdc.get(keys.backpackPet, PersistentDataType.BYTE);
        boolean hasBaseScale = pdc.has(keys.backpackBaseScale, PersistentDataType.DOUBLE);
        if ((flag != null && flag == (byte) 1) || hasBaseScale) {
            removeBackpackDisplaysForPet(pet.getUniqueId());
            releaseBackpackState(pet, null);
            registryStore.saveAsync();
        }
    }

    public boolean startBackpack(Player owner, Entity pet) {
        if (owner == null || pet == null || !settings.backpackEnabled()) {
            return false;
        }
        if (BoundaryWorldGuard.isBoundaryBlocked(owner)) {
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
        UUID petId = pet.getUniqueId();
        UUID prevOwner = ownerByBackpackPet.get(petId);
        if (prevOwner != null && !prevOwner.equals(owner.getUniqueId())) {
            stopBackpackByPet(petId, pet);
        }
        UUID existing = backpackByOwner.get(owner.getUniqueId());
        if (existing != null && !existing.equals(petId)) {
            stopBackpack(owner);
        }
        removeBackpackDisplaysForPet(petId);
        backpackByOwner.put(owner.getUniqueId(), petId);
        ownerByBackpackPet.put(petId, owner.getUniqueId());

        PersistentDataContainer pdc = pet.getPersistentDataContainer();
        pdc.set(keys.backpackPet, PersistentDataType.BYTE, (byte) 1);

        if (pet instanceof LivingEntity living) {
            Double baseScale = runtimeBridge.getBaseScale(living);
            if (baseScale != null) {
                if (!pdc.has(keys.backpackBaseScale, PersistentDataType.DOUBLE)) {
                    pdc.set(keys.backpackBaseScale, PersistentDataType.DOUBLE, baseScale);
                }
                runtimeBridge.setBaseScale(living, backpackMiniScale(pet.getType()));
            }
            living.setCollidable(false);
            if (living instanceof Axolotl axolotl) {
                axolotl.setPlayingDead(false);
                axolotl.setRemainingAir(axolotl.getMaximumAir());
            } else if (living.getType() == EntityType.TROPICAL_FISH) {
                living.setRemainingAir(living.getMaximumAir());
            }
        }
        pet.setGravity(false);
        pet.setSilent(true);
        if (pet.getFireTicks() > 0) {
            pet.setFireTicks(0);
        }
        if (pet instanceof Mob mob) {
            mob.setTarget(null);
            mob.setAware(false);
        }
        if (pet instanceof Sittable sittable) {
            sittable.setSitting(true);
        }
        if (pet instanceof Wolf wolf) {
            removeWolfDisplay(petId);
        }

        PetRecord record = registryStore.getPet(petId);
        if (record != null) {
            record.setBackpack(true);
            record.setSitting(true);
        }
        Location anchor = backpackLocation(owner);
        teleportingBackpackPets.add(petId);
        try {
            pet.teleport(anchor);
        } finally {
            teleportingBackpackPets.remove(petId);
        }
        pet.setFallDistance(0.0f);
        spawnCarrierForPet(anchor.getWorld(), anchor, petId, pet.getType());
        if (anchor.getWorld() != null) {
            lastBackpackWorldByPet.put(petId, anchor.getWorld().getUID());
            notifyBackAccessoryChanged(anchor.getWorld());
        }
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
        UUID prevWorldId = lastBackpackWorldByPet.remove(petId);
        removeBackpackDisplaysForPet(petId);
        Entity pet = runtimeBridge.entity(petId);
        releaseBackpackState(pet, owner.getLocation());
        notifyAffectedWorlds(prevWorldId, owner.getWorld(), pet != null ? pet.getWorld() : null);
        return true;
    }

    public void stopBackpackByPet(UUID petId) {
        stopBackpackByPet(petId, null);
    }

    public void stopBackpackByPet(UUID petId, Entity knownEntity) {
        if (petId == null) {
            return;
        }
        UUID ownerId = ownerByBackpackPet.remove(petId);
        if (ownerId != null) {
            backpackByOwner.remove(ownerId, petId);
        }
        UUID prevWorldId = lastBackpackWorldByPet.remove(petId);
        removeBackpackDisplaysForPet(petId);
        Entity pet = knownEntity != null ? knownEntity : runtimeBridge.entity(petId);
        Player owner = ownerId == null ? null : runtimeBridge.player(ownerId);
        releaseBackpackState(pet, owner != null && owner.isOnline() ? owner.getLocation() : null);
        notifyAffectedWorlds(prevWorldId, owner != null ? owner.getWorld() : null, pet != null ? pet.getWorld() : null);
    }

    /**
     * Releases a backpack pet at the boundary without moving it: the pet stays alive at its
     * current (pre-boundary) location with ownership/record intact, instead of being pulled
     * into the protected world.
     */
    public void releaseBackpackForBoundary(UUID petId) {
        if (petId == null) {
            return;
        }
        UUID ownerId = ownerByBackpackPet.remove(petId);
        if (ownerId != null) {
            backpackByOwner.remove(ownerId, petId);
        }
        UUID prevWorldId = lastBackpackWorldByPet.remove(petId);
        teleportingBackpackPets.remove(petId);
        spawningBackpackPets.remove(petId);
        removeBackpackDisplaysForPet(petId);
        Entity pet = runtimeBridge.entity(petId);
        releaseBackpackState(pet, null);
        notifyAffectedWorlds(prevWorldId, null, pet != null ? pet.getWorld() : null);
        notifyBackpackAutoDismounted(ownerId);
    }

    public void tickVisuals() {
        tickBackpacks();
        tickCarriedPets();
        tickWolfDisplays();
    }

    private void tickCarriedPets() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.isOnline() || player.isDead()) {
                continue;
            }
            boolean boundaryBlocked = BoundaryWorldGuard.isBoundaryBlocked(player);
            for (Entity passenger : List.copyOf(player.getPassengers())) {
                if (!(passenger instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                    continue;
                }
                if (!PetSpecies.isSupportedPet(living.getType())) {
                    continue;
                }
                if (boundaryBlocked) {
                    player.removePassenger(living);
                    continue;
                }
                if (living.getFireTicks() > 0) {
                    living.setFireTicks(0);
                }
                if (living instanceof Axolotl axolotl) {
                    axolotl.setPlayingDead(false);
                    axolotl.setRemainingAir(axolotl.getMaximumAir());
                } else if (living.getType() == EntityType.TROPICAL_FISH) {
                    living.setRemainingAir(living.getMaximumAir());
                } else if (living instanceof Wolf) {
                    removeWolfDisplay(living.getUniqueId());
                }
            }
        }
    }

    public void teleportBackpackOnPlayerMove(Player owner, Location destination) {
        if (owner == null || destination == null || destination.getWorld() == null) {
            return;
        }
        UUID petId = backpackByOwner.get(owner.getUniqueId());
        if (petId == null) {
            return;
        }
        if (BoundaryWorldGuard.isBoundaryBlockedForWorld(
                owner, destination.getWorld().getName())) {
            releaseBackpackForBoundary(petId);
            return;
        }
        Entity pet = runtimeBridge.entity(petId);
        if (pet == null || !pet.isValid() || pet.isDead()) {
            stopBackpackByPet(petId, pet);
            return;
        }
        Location target = backpackLocationForBase(destination);
        teleportingBackpackPets.add(petId);
        try {
            pet.teleport(target);
        } finally {
            teleportingBackpackPets.remove(petId);
        }
        if (!ownerByBackpackPet.containsKey(petId)) {
            return;
        }
        Entity fresh = runtimeBridge.entity(petId);
        if (fresh == null || !fresh.isValid() || fresh.isDead()) {
            stopBackpackByPet(petId, pet);
            return;
        }
        fresh.setFallDistance(0.0f);
        syncOrRespawnCarrierDisplays(petId, fresh.getType(), target);
    }

    public void clearAll() {
        for (UUID wolfId : new ArrayList<>(wolfDisplayIds.keySet())) {
            removeWolfDisplay(wolfId);
        }
        Set<World> affectedWorlds = new HashSet<>();
        for (Map.Entry<UUID, UUID> entry : new ArrayList<>(backpackByOwner.entrySet())) {
            Player owner = runtimeBridge.player(entry.getKey());
            UUID petId = entry.getValue();
            Entity pet = runtimeBridge.entity(petId);
            removeBackpackDisplaysForPet(petId);
            releaseBackpackState(pet, owner != null && owner.isOnline() ? owner.getLocation() : null);
            if (owner != null) {
                affectedWorlds.add(owner.getWorld());
            }
            if (pet != null) {
                affectedWorlds.add(pet.getWorld());
            }
        }
        for (UUID petId : new ArrayList<>(backpackDisplaysByPet.keySet())) {
            removeBackpackDisplaysForPet(petId);
        }
        backpackByOwner.clear();
        ownerByBackpackPet.clear();
        backpackDisplaysByPet.clear();
        lastBackpackWorldByPet.clear();
        spawningBackpackPets.clear();
        teleportingBackpackPets.clear();
        for (World world : Bukkit.getWorlds()) {
            sweepOrphanedDisplays(world);
        }
        for (World world : affectedWorlds) {
            notifyBackAccessoryChanged(world);
        }
    }

    public List<BackAccessoryEntry> buildBackAccessoryEntries(World world) {
        if (world == null) {
            return List.of();
        }
        List<BackAccessoryEntry> entries = new ArrayList<>();
        Set<UUID> includedOwners = new HashSet<>();
        if (settings.backpackEnabled()) {
            for (Map.Entry<UUID, UUID> entry : backpackByOwner.entrySet()) {
                Player owner = runtimeBridge.player(entry.getKey());
                if (owner == null || !owner.isOnline() || owner.isDead() || !world.equals(owner.getWorld())) {
                    continue;
                }
                UUID petId = entry.getValue();
                Entity pet = runtimeBridge.entity(petId);
                if (!(pet instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                    continue;
                }
                entries.add(buildEntryForLiving(
                        owner,
                        living,
                        PetBackpackCarrierBuilder.carrierStyleFor(living.getType()),
                        PetBackpackCarrierBuilder.displayUuidStrings(backpackDisplaysByPet.get(petId))));
                includedOwners.add(owner.getUniqueId());
                if (entries.size() >= PetWireCodec.MAX_BACK_ENTRIES) {
                    return List.copyOf(entries);
                }
            }
        }
        // B-207: emit FRONT_CRADLE entries for players cradling owned contract pets via carryPet()
        for (Player owner : world.getPlayers()) {
            if (owner == null
                    || !owner.isOnline()
                    || owner.isDead()
                    || owner.getGameMode() == org.bukkit.GameMode.SPECTATOR
                    || includedOwners.contains(owner.getUniqueId())) {
                continue;
            }
            for (Entity passenger : owner.getPassengers()) {
                if (!(passenger instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                    continue;
                }
                if (!PetSpecies.isSupportedPet(living.getType())) {
                    continue;
                }
                UUID petId = living.getUniqueId();
                PetRecord rec = registryStore != null ? registryStore.getPet(petId) : null;
                boolean owned = (rec != null && owner.getUniqueId().equals(rec.ownerId()))
                        || PetOwnership.isOwnedBy(living, owner.getUniqueId(), keys != null ? keys.petOwner : null);
                if (!owned) {
                    continue;
                }
                entries.add(buildEntryForLiving(owner, living, PetWireCodec.STYLE_FRONT_CRADLE, List.of()));
                includedOwners.add(owner.getUniqueId());
                break;
            }
            if (entries.size() >= PetWireCodec.MAX_BACK_ENTRIES) {
                break;
            }
        }
        return List.copyOf(entries);
    }

    private BackAccessoryEntry buildEntryForLiving(
            Player owner, LivingEntity living, String carrierStyle, List<String> fallbackUuids) {
        UUID petId = living.getUniqueId();
        PetRecord record = registryStore != null ? registryStore.getPet(petId) : null;
        String petName = resolvePetName(living, record);
        int bondLevel = record != null ? record.bondLevel() : 1;
        SpeciesColorPalette palette = resolveColorPalette(living);
        ItemStack[] gear = safeReadGear(living);
        ItemStack head = slotItem(gear, PetGearSlot.HEAD);
        ItemStack weapon = slotItem(gear, PetGearSlot.WEAPON);
        boolean hasHelmet = head != null && !head.isEmpty();
        int helmetColor = hasHelmet ? extractHelmetColor(head) : 0;
        boolean hasWeapon = PetSpecies.canHoldWeapon(living.getType()) && weapon != null && !weapon.isEmpty();
        String weaponMaterial = hasWeapon ? weapon.getType().name() : "";
        return new BackAccessoryEntry(
                owner.getUniqueId().toString(),
                petId.toString(),
                living.getType().name(),
                carrierStyle,
                petName,
                bondLevel,
                palette.primaryColor(),
                palette.secondaryColor(),
                palette.accentColor(),
                palette.variantKey(),
                hasHelmet,
                helmetColor,
                hasWeapon,
                weaponMaterial,
                fallbackUuids);
    }

    private void tickBackpacks() {
        backpackTickCounter++;
        Iterator<Map.Entry<UUID, UUID>> it = backpackByOwner.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, UUID> entry = it.next();
            UUID ownerId = entry.getKey();
            UUID petId = entry.getValue();
            Player owner = runtimeBridge.player(ownerId);
            Entity pet = runtimeBridge.entity(petId);
            if (owner == null || !owner.isOnline() || owner.isDead() || pet == null || !pet.isValid() || pet.isDead()) {
                it.remove();
                ownerByBackpackPet.remove(petId);
                UUID prevWorldId = lastBackpackWorldByPet.remove(petId);
                removeBackpackDisplaysForPet(petId);
                releaseBackpackState(pet, owner != null && owner.isOnline() ? owner.getLocation() : null);
                notifyAffectedWorlds(prevWorldId, owner != null ? owner.getWorld() : null, pet != null ? pet.getWorld() : null);
                notifyBackpackAutoDismounted(ownerId);
                continue;
            }
            if (!owner.getPassengers().isEmpty()) {
                it.remove();
                ownerByBackpackPet.remove(petId);
                UUID prevWorldId = lastBackpackWorldByPet.remove(petId);
                removeBackpackDisplaysForPet(petId);
                releaseBackpackState(pet, owner.getLocation());
                notifyAffectedWorlds(prevWorldId, owner.getWorld(), pet.getWorld());
                notifyBackpackAutoDismounted(ownerId);
                continue;
            }
            if (BoundaryWorldGuard.isBoundaryBlocked(owner)) {
                it.remove();
                ownerByBackpackPet.remove(petId);
                UUID prevWorldId = lastBackpackWorldByPet.remove(petId);
                removeBackpackDisplaysForPet(petId);
                releaseBackpackState(pet, null);
                notifyAffectedWorlds(prevWorldId, null, pet.getWorld());
                notifyBackpackAutoDismounted(ownerId);
                continue;
            }
            Location target = backpackLocation(owner);
            Entity activePet = pet;
            if (!activePet.getWorld().equals(target.getWorld())
                    || activePet.getLocation().distanceSquared(target) > 0.04d) {
                teleportingBackpackPets.add(petId);
                try {
                    activePet.teleport(target);
                } finally {
                    teleportingBackpackPets.remove(petId);
                }
                if (!ownerByBackpackPet.containsKey(petId)) {
                    continue;
                }
                Entity fresh = runtimeBridge.entity(petId);
                if (fresh == null || !fresh.isValid() || fresh.isDead()) {
                    it.remove();
                    ownerByBackpackPet.remove(petId);
                    UUID prevWorldId = lastBackpackWorldByPet.remove(petId);
                    removeBackpackDisplaysForPet(petId);
                    releaseBackpackState(activePet, owner.getLocation());
                    notifyAffectedWorlds(prevWorldId, owner.getWorld(), activePet.getWorld());
                    notifyBackpackAutoDismounted(ownerId);
                    continue;
                }
                activePet = fresh;
            }
            activePet.setFallDistance(0.0f);
            activePet.setGravity(false);
            activePet.setSilent(true);
            if (activePet.getFireTicks() > 0) {
                activePet.setFireTicks(0);
            }
            if (activePet instanceof LivingEntity living) {
                living.setCollidable(false);
                if (living instanceof Axolotl axolotl) {
                    axolotl.setPlayingDead(false);
                    axolotl.setRemainingAir(axolotl.getMaximumAir());
                } else if (living.getType() == EntityType.TROPICAL_FISH) {
                    living.setRemainingAir(living.getMaximumAir());
                }
            }
            if (activePet instanceof Mob mob) {
                if (mob.getTarget() != null) {
                    mob.setTarget(null);
                }
                if (mob.isAware()) {
                    mob.setAware(false);
                }
            }
            if (activePet instanceof Sittable sittable && !sittable.isSitting()) {
                sittable.setSitting(true);
            }
            syncOrRespawnCarrierDisplays(petId, activePet.getType(), target);
            if (PetBackpackCarrierBuilder.isAquariumStyle(activePet.getType()) && (backpackTickCounter % 3) == 0) {
                PetBackpackCarrierBuilder.spawnAquariumBubbles(target);
            }
        }
    }

    private void syncOrRespawnCarrierDisplays(UUID petId, EntityType species, Location target) {
        World targetWorld = target.getWorld();
        if (targetWorld == null) {
            return;
        }
        List<Display> displays = backpackDisplaysByPet.get(petId);
        boolean needsRespawn = displays == null || displays.isEmpty();
        if (!needsRespawn) {
            for (Display d : displays) {
                if (d == null || !d.isValid() || !targetWorld.equals(d.getWorld())) {
                    needsRespawn = true;
                    break;
                }
            }
        }
        if (needsRespawn) {
            UUID prevWorldId = lastBackpackWorldByPet.put(petId, targetWorld.getUID());
            removeBackpackDisplaysForPet(petId);
            spawnCarrierForPet(targetWorld, target, petId, species);
            notifyAffectedWorlds(prevWorldId, targetWorld, null);
        } else {
            PetBackpackCarrierBuilder.teleportDisplays(displays, target);
        }
    }

    private void spawnCarrierForPet(World world, Location anchor, UUID petId, EntityType species) {
        if (world == null || anchor == null || petId == null) {
            return;
        }
        List<Display> tracked = new CopyOnWriteArrayList<>();
        backpackDisplaysByPet.put(petId, tracked);
        spawningBackpackPets.add(petId);
        try {
            runtimeBridge.spawnCarrier(world, anchor, petId, species, keys, tracked::add);
        } finally {
            spawningBackpackPets.remove(petId);
        }
    }

    private void removeBackpackDisplaysForPet(UUID petId) {
        if (petId == null) {
            return;
        }
        List<Display> removed = backpackDisplaysByPet.remove(petId);
        PetBackpackCarrierBuilder.removeDisplays(removed);
    }

    private void notifyAffectedWorlds(UUID prevWorldId, World primary, World secondary) {
        Set<UUID> seen = new HashSet<>();
        if (prevWorldId != null && seen.add(prevWorldId)) {
            World w = runtimeBridge.world(prevWorldId);
            if (w != null) {
                notifyBackAccessoryChanged(w);
            }
        }
        if (primary != null && seen.add(primary.getUID())) {
            notifyBackAccessoryChanged(primary);
        }
        if (secondary != null && seen.add(secondary.getUID())) {
            notifyBackAccessoryChanged(secondary);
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
            if (!(entity instanceof Wolf wolf) || !wolf.isValid() || wolf.isDead() || isInBackpack(wolf)) {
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
        removeBackpackDisplaysForPet(pet.getUniqueId());
        PersistentDataContainer pdc = pet.getPersistentDataContainer();
        Double savedScale = pdc.get(keys.backpackBaseScale, PersistentDataType.DOUBLE);
        double restoredScale = resolveRestoredScale(savedScale);
        pdc.remove(keys.backpackPet);
        pdc.remove(keys.backpackBaseScale);

        pet.setGravity(true);
        pet.setSilent(false);
        if (pet instanceof LivingEntity living) {
            runtimeBridge.setBaseScale(living, restoredScale);
            living.setCollidable(true);
            if (living.getType() == EntityType.AXOLOTL || living.getType() == EntityType.TROPICAL_FISH) {
                living.setRemainingAir(living.getMaximumAir());
            }
        }
        if (pet instanceof Mob mob) {
            mob.setAware(true);
        }
        if (pet instanceof Sittable sittable) {
            sittable.setSitting(false);
        }
        if (safeLoc != null
                && safeLoc.getWorld() != null
                && !BoundaryWorldGuard.isProtectedWorldName(safeLoc.getWorld().getName())
                && pet.isValid()
                && !pet.isDead()) {
            pet.teleport(safeLoc);
            pet.setFallDistance(0.0f);
        }
        PetRecord record = registryStore.getPet(pet.getUniqueId());
        if (record != null) {
            record.setBackpack(false);
            record.setSitting(false);
        }
        if (pet instanceof Wolf wolf && wolf.isValid() && !wolf.isDead()) {
            syncWolfFromStore(wolf);
        }
    }

    public static double backpackMiniScale(EntityType species) {
        if (species == null) {
            return 0.65d;
        }
        return switch (species) {
            case WOLF -> 0.52d;
            case CAT, FOX -> 0.56d;
            case AXOLOTL -> 0.62d;
            case PARROT, ALLAY -> 0.75d;
            case TROPICAL_FISH -> 0.80d;
            default -> 0.65d;
        };
    }

    public static double resolveRestoredScale(Double savedScale) {
        if (savedScale == null || !Double.isFinite(savedScale) || savedScale <= 0.0d) {
            return 1.0d;
        }
        return savedScale;
    }

    public static int helmetRgbForMaterial(Material material, Integer dyedRgb) {
        if (dyedRgb != null) {
            return dyedRgb;
        }
        if (material == null) {
            return 0xD8D8D8;
        }
        return switch (material) {
            case DIAMOND_HELMET -> 0x4AEDD9;
            case GOLDEN_HELMET -> 0xF5D04E;
            case IRON_HELMET -> 0xD8D8D8;
            case NETHERITE_HELMET -> 0x4C444C;
            case CHAINMAIL_HELMET -> 0x9BA2A8;
            case COPPER_HELMET -> 0xD97B54;
            case TURTLE_HELMET -> 0x47A35B;
            default -> 0xD8D8D8;
        };
    }

    public static SpeciesColorPalette paletteForWolfVariant(String keyName, int collarRgb) {
        String key = normalizeVariantKey(keyName, "minecraft:pale");
        return switch (shortKey(key)) {
            case "woods" -> new SpeciesColorPalette(0x7A5739, 0x4E3724, collarRgb, key);
            case "ashen" -> new SpeciesColorPalette(0x8F9BA6, 0x5C6773, collarRgb, key);
            case "black" -> new SpeciesColorPalette(0x2B2B30, 0x4D4D54, collarRgb, key);
            case "chestnut" -> new SpeciesColorPalette(0x5E3E2E, 0x8E644C, collarRgb, key);
            case "rusty" -> new SpeciesColorPalette(0xA8572E, 0x6F381C, collarRgb, key);
            case "spotted" -> new SpeciesColorPalette(0xD9965B, 0x4C3222, collarRgb, key);
            case "striped" -> new SpeciesColorPalette(0xB89B72, 0x4A3A28, collarRgb, key);
            case "snowy" -> new SpeciesColorPalette(0xF2F6F8, 0xC8D4DC, collarRgb, key);
            default -> new SpeciesColorPalette(0xD7D3D0, 0x9C9289, collarRgb, key);
        };
    }

    public static SpeciesColorPalette paletteForCatVariant(String keyName, int collarRgb) {
        String key = normalizeVariantKey(keyName, "minecraft:tabby");
        return switch (shortKey(key)) {
            case "black" -> new SpeciesColorPalette(0x242428, 0xF2F2F2, collarRgb, key);
            case "all_black" -> new SpeciesColorPalette(0x1B1B20, 0x35353C, collarRgb, key);
            case "red" -> new SpeciesColorPalette(0xD87A32, 0xF4C58D, collarRgb, key);
            case "siamese" -> new SpeciesColorPalette(0xE6D7C3, 0x544438, collarRgb, key);
            case "british_shorthair" -> new SpeciesColorPalette(0x9FA4A8, 0xD5D8DB, collarRgb, key);
            case "calico" -> new SpeciesColorPalette(0xF2EDE4, 0xD17B30, collarRgb, key);
            case "persian" -> new SpeciesColorPalette(0xF4E7CE, 0xD8B48A, collarRgb, key);
            case "ragdoll" -> new SpeciesColorPalette(0xF2ECE2, 0x9C8978, collarRgb, key);
            case "white" -> new SpeciesColorPalette(0xF7F7F7, 0xDCDCDC, collarRgb, key);
            case "jellie" -> new SpeciesColorPalette(0x727478, 0xEFEFEF, collarRgb, key);
            default -> new SpeciesColorPalette(0xB87338, 0x6E3F1C, collarRgb, key);
        };
    }

    public static SpeciesColorPalette paletteForFox(Fox.Type type) {
        if (type == Fox.Type.SNOW) {
            return new SpeciesColorPalette(0xF3F7FA, 0xD5E0E8, 0x8AA6B8, "SNOW");
        }
        return new SpeciesColorPalette(0xD96B27, 0xF5EFE6, 0x3A271E, "RED");
    }

    public static SpeciesColorPalette paletteForAxolotl(Axolotl.Variant variant) {
        if (variant == null) {
            return new SpeciesColorPalette(0xF6A6C1, 0xFDE0EC, 0xD94B7D, "LUCY");
        }
        return switch (variant) {
            case WILD -> new SpeciesColorPalette(0x7B5D44, 0xA88869, 0x573E2B, "WILD");
            case GOLD -> new SpeciesColorPalette(0xF5D04E, 0xFCE897, 0xE09B24, "GOLD");
            case CYAN -> new SpeciesColorPalette(0xBFE8EC, 0xE6F9FA, 0xE87A9E, "CYAN");
            case BLUE -> new SpeciesColorPalette(0x4C5FD7, 0x8E9CF0, 0xF2843C, "BLUE");
            case LUCY -> new SpeciesColorPalette(0xF6A6C1, 0xFDE0EC, 0xD94B7D, "LUCY");
        };
    }

    public static SpeciesColorPalette paletteForParrot(Parrot.Variant variant) {
        if (variant == null) {
            return new SpeciesColorPalette(0xD62D2D, 0x2B59C3, 0xF2C94C, "RED");
        }
        return switch (variant) {
            case BLUE -> new SpeciesColorPalette(0x2E6FD8, 0xF2C94C, 0x1F3E7A, "BLUE");
            case GREEN -> new SpeciesColorPalette(0x49B649, 0x2B6FD8, 0xE04848, "GREEN");
            case CYAN -> new SpeciesColorPalette(0x3EC4CF, 0xF2D349, 0x278491, "CYAN");
            case GRAY -> new SpeciesColorPalette(0x9BA1A6, 0xD9DDE0, 0xE8B93C, "GRAY");
            case RED -> new SpeciesColorPalette(0xD62D2D, 0x2B59C3, 0xF2C94C, "RED");
        };
    }

    public static SpeciesColorPalette paletteForAllay() {
        return new SpeciesColorPalette(0x5EE8FF, 0xC7FBFF, 0xB56BFF, "ALLAY");
    }

    public static SpeciesColorPalette paletteForTropicalFish(int bodyRgb, int patternRgb, String patternName) {
        String key = (patternName == null || patternName.isBlank()) ? "KOB" : patternName;
        return new SpeciesColorPalette(bodyRgb, patternRgb, patternRgb, key);
    }

    private static SpeciesColorPalette resolveColorPalette(LivingEntity pet) {
        if (pet instanceof Wolf wolf) {
            String key = "minecraft:pale";
            try {
                NamespacedKey variantKey = RegistryAccess.registryAccess()
                        .getRegistry(RegistryKey.WOLF_VARIANT)
                        .getKey(wolf.getVariant());
                if (variantKey != null) {
                    key = variantKey.toString();
                }
            } catch (RuntimeException ignored) {
            }
            return paletteForWolfVariant(key, wolf.getCollarColor().getColor().asRGB());
        }
        if (pet instanceof Cat cat) {
            String key = "minecraft:tabby";
            try {
                NamespacedKey catKey = RegistryAccess.registryAccess()
                        .getRegistry(RegistryKey.CAT_VARIANT)
                        .getKey(cat.getCatType());
                if (catKey != null) {
                    key = catKey.toString();
                }
            } catch (RuntimeException ignored) {
            }
            return paletteForCatVariant(key, cat.getCollarColor().getColor().asRGB());
        }
        if (pet instanceof Fox fox) {
            return paletteForFox(fox.getFoxType());
        }
        if (pet instanceof Axolotl axolotl) {
            return paletteForAxolotl(axolotl.getVariant());
        }
        if (pet instanceof TropicalFish fish) {
            return paletteForTropicalFish(
                    fish.getBodyColor().getColor().asRGB(),
                    fish.getPatternColor().getColor().asRGB(),
                    fish.getPattern().name());
        }
        if (pet instanceof Parrot parrot) {
            return paletteForParrot(parrot.getVariant());
        }
        return paletteForAllay();
    }

    private static int extractHelmetColor(ItemStack head) {
        Integer dyedRgb = null;
        if (head.hasItemMeta() && head.getItemMeta() instanceof LeatherArmorMeta leatherMeta) {
            dyedRgb = leatherMeta.getColor().asRGB();
        }
        return helmetRgbForMaterial(head.getType(), dyedRgb);
    }

    private ItemStack[] safeReadGear(Entity entity) {
        try {
            return gearStore.read(entity);
        } catch (RuntimeException ex) {
            return new ItemStack[PetGearSlot.values().length];
        }
    }

    private static ItemStack slotItem(ItemStack[] gear, PetGearSlot slot) {
        if (gear == null || slot.ordinal() >= gear.length) {
            return null;
        }
        ItemStack stack = gear[slot.ordinal()];
        return (stack == null || stack.isEmpty()) ? null : stack;
    }

    private static String resolvePetName(LivingEntity pet, PetRecord record) {
        Component custom = pet.customName();
        if (custom != null) {
            String plain = PlainTextComponentSerializer.plainText().serialize(custom).trim();
            if (!plain.isEmpty()) {
                return plain;
            }
        }
        if (record != null && record.name() != null && !record.name().isBlank()) {
            return record.name();
        }
        return PetSpecies.speciesDisplayName(pet.getType());
    }

    private static boolean containsDisplayUuid(List<Display> displays, UUID id) {
        for (Display d : displays) {
            if (d != null && id.equals(d.getUniqueId())) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeVariantKey(String raw, String fallback) {
        return (raw == null || raw.isBlank()) ? fallback : raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String shortKey(String namespaced) {
        int colon = namespaced.indexOf(':');
        return colon >= 0 ? namespaced.substring(colon + 1) : namespaced;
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
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            display.setTeleportDuration(2);
            display.setViewRange(0.75f);
            display.setTransformation(
                    new Transformation(
                            new Vector3f(0.14f, 0.0f, 0.0f),
                            new AxisAngle4f((float) Math.toRadians(68.0), 1.0f, 0.0f, 0.0f),
                            new Vector3f(0.82f, 0.82f, 0.82f),
                            new AxisAngle4f((float) Math.toRadians(-45.0), 0.0f, 0.0f, 1.0f)));
            display.addScoreboardTag(WEAPON_DISPLAY_TAG);
            PersistentDataContainer pdc = display.getPersistentDataContainer();
            pdc.set(keys.weaponDisplay, PersistentDataType.BYTE, (byte) 1);
            pdc.set(keys.petId, PersistentDataType.STRING, wolf.getUniqueId().toString());
        });
    }

    private static Location wolfSnoutLocation(Wolf wolf) {
        Location eye = wolf.getEyeLocation();
        double yawRad = Math.toRadians(eye.getYaw());
        double forwardX = -Math.sin(yawRad) * 0.58d;
        double forwardZ = Math.cos(yawRad) * 0.58d;
        double yOffset = wolf.isSitting() ? -0.14d : -0.12d;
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
