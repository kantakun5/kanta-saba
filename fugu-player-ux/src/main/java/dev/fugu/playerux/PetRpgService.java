package dev.fugu.playerux;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Axolotl;
import org.bukkit.entity.Cat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.Hoglin;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Parrot;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Shulker;
import org.bukkit.entity.Sittable;
import org.bukkit.entity.Slime;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.TropicalFish;
import org.bukkit.entity.Wolf;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityTameEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.projectiles.ProjectileSource;

/**
 * Core B-169/B-183 runtime RPG service: contract taming, Bond Lv1-20, 7-species passives, behavior AI,
 * B-160 combat affixes, Soul Sanctuary & shard revive, remote call, treat feeding, and TP follow.
 */
public final class PetRpgService implements Listener {
    public record ActionResult(boolean success, String message) {}

    private static final NamespacedKey GACHA_PRIZE_KEY = NamespacedKey.fromString("fugu:gacha_prize");

    private final JavaPlugin plugin;
    private final PetGearSettings gearSettings;
    private final PetRpgSettings settings;
    private final PetGearKeys keys;
    private final PetGearStore gearStore;
    private final PetRegistryStore registryStore;
    private final PetVisualService visualService;

    private final Map<UUID, Long> callCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> reviveCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> catAlertCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> axolotlRegenCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> parrotLastHealAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> allayLastAbsorbAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> tropicalFishLastHealAt = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> lastPetDamager = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPetDamagedAt = new ConcurrentHashMap<>();
    private final Set<UUID> deathProcessed = ConcurrentHashMap.newKeySet();
    private final Set<UUID> activeBleedTick = ConcurrentHashMap.newKeySet();
    private final Map<UUID, UUID> lastRevivedPetByOwner = new ConcurrentHashMap<>();
    private java.util.function.Consumer<UUID> ownerUpdateListener;
    private PetGearGui petGearGui;

    private int rpgTaskId = -1;
    private int visualTaskId = -1;

    public PetRpgService(
            JavaPlugin plugin,
            PetGearSettings gearSettings,
            PetRpgSettings settings,
            PetGearKeys keys,
            PetGearStore gearStore,
            PetRegistryStore registryStore,
            PetVisualService visualService) {
        this.plugin = plugin;
        this.gearSettings = gearSettings;
        this.settings = settings;
        this.keys = keys;
        this.gearStore = gearStore;
        this.registryStore = registryStore;
        this.visualService = visualService;
    }

    public PetRpgSettings settings() {
        return settings;
    }

    public PetRegistryStore registry() {
        return registryStore;
    }

    public PetVisualService visuals() {
        return visualService;
    }

    JavaPlugin plugin() {
        return plugin;
    }

    PetGearStore gearStore() {
        return gearStore;
    }

    void setOwnerUpdateListener(java.util.function.Consumer<UUID> listener) {
        this.ownerUpdateListener = listener;
    }

    void setPetGearGui(PetGearGui petGearGui) {
        this.petGearGui = petGearGui;
    }

    boolean isBleedTick(UUID victimId) {
        return victimId != null && activeBleedTick.contains(victimId);
    }

    UUID lastRevivedPetId(UUID ownerId) {
        return ownerId == null ? null : lastRevivedPetByOwner.get(ownerId);
    }

    private void notifyOwnerUpdated(UUID ownerId) {
        var listener = ownerUpdateListener;
        if (listener != null && ownerId != null) {
            listener.accept(ownerId);
        }
    }

    public void start() {
        visualService.setBackpackDismountListener(ownerId -> {
            registryStore.saveAsync();
            notifyOwnerUpdated(ownerId);
        });
        syncLoadedPets();
        if (rpgTaskId < 0 && plugin.isEnabled()) {
            rpgTaskId = Bukkit.getScheduler().runTaskTimer(plugin, this::tickRpg, 10L, 10L).getTaskId();
        }
        if (visualTaskId < 0 && plugin.isEnabled()) {
            visualTaskId =
                    Bukkit.getScheduler().runTaskTimer(plugin, visualService::tickVisuals, 2L, 2L).getTaskId();
        }
    }

    public void shutdown() {
        visualService.setBackpackDismountListener(null);
        if (rpgTaskId >= 0) {
            Bukkit.getScheduler().cancelTask(rpgTaskId);
            rpgTaskId = -1;
        }
        if (visualTaskId >= 0) {
            Bukkit.getScheduler().cancelTask(visualTaskId);
            visualTaskId = -1;
        }
        visualService.clearAll();
        registryStore.saveSync();
    }

    public void syncLoadedPets() {
        for (World world : Bukkit.getWorlds()) {
            visualService.sweepOrphanedDisplays(world);
            for (LivingEntity living : world.getLivingEntities()) {
                if (!PetSpecies.isSupportedPet(living.getType())) {
                    continue;
                }
                UUID ownerId = resolveOwner(living);
                if (ownerId == null) {
                    continue;
                }
                visualService.recoverOrphanedBackpack(living);
                PetRecord record = ensureRegistered(living, ownerId);
                if (record != null) {
                    syncEntityAttributes(living, record, safeReadGear(living));
                }
                if (living instanceof Wolf wolf) {
                    visualService.syncWolfFromStore(wolf);
                }
            }
        }
    }

    public boolean isPet(Entity entity) {
        if (entity == null || !PetSpecies.isSupportedPet(entity.getType())) {
            return false;
        }
        return resolveOwner(entity) != null;
    }

    public UUID resolveOwner(Entity entity) {
        return PetOwnership.resolveOwner(entity, keys.petOwner);
    }

    public boolean isOwnedBy(Entity entity, UUID actorId) {
        return PetOwnership.isOwnedBy(entity, actorId, keys.petOwner);
    }

    public PetRecord ensureRegistered(Entity entity, UUID ownerId) {
        if (!(entity instanceof LivingEntity living) || ownerId == null || !PetSpecies.isSupportedPet(entity.getType())) {
            return null;
        }
        PetRecord existing = registryStore.getPet(entity.getUniqueId());
        if (existing != null) {
            updateLiveSnapshot(living, existing);
            return existing;
        }
        String petIdPdc = entity.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING);
        UUID storedId = parseUuid(petIdPdc);
        if (storedId != null && !storedId.equals(entity.getUniqueId())) {
            PetRecord rebound = registryStore.replacePetId(storedId, entity.getUniqueId());
            if (rebound != null) {
                entity.getPersistentDataContainer().set(keys.petId, PersistentDataType.STRING, entity.getUniqueId().toString());
                updateLiveSnapshot(living, rebound);
                return rebound;
            }
        }
        if (registryStore.totalCount(ownerId) >= settings.maxPetsPerPlayer()) {
            return null;
        }
        Location loc = living.getLocation();
        double maxHp = maxHealthOf(living);
        PetRecord created =
                PetRecord.createNew(
                        living.getUniqueId(),
                        ownerId,
                        living.getType(),
                        displayNameOf(living),
                        loc.getWorld() != null ? loc.getWorld().getName() : "world",
                        loc.getX(),
                        loc.getY(),
                        loc.getZ(),
                        living.getHealth(),
                        maxHp,
                        PetRecord.captureAppearance(living));
        created.setSitting(living instanceof Sittable s && s.isSitting());
        living.getPersistentDataContainer().set(keys.petId, PersistentDataType.STRING, living.getUniqueId().toString());
        registryStore.putPet(created);
        registryStore.saveAsync();
        return created;
    }

    public void syncEntityAttributes(LivingEntity pet, PetRecord record, ItemStack[] gear) {
        if (pet == null || !pet.isValid() || pet.isDead()) {
            return;
        }
        int bondLevel = record == null ? 1 : record.bondLevel();
        double hpMult = settings.enabled()
                ? PetRpgMath.bondHpMultiplier(bondLevel, settings.bondMaxLevel(), settings.bondMaxHpBonus())
                : 0.0d;
        double speedMult = settings.enabled()
                ? PetRpgMath.bondSpeedMultiplier(bondLevel, settings.bondMaxLevel(), settings.bondMaxSpeedBonus())
                : 0.0d;
        ItemStack head = piece(gear, PetGearSlot.HEAD);
        ItemStack chest = piece(gear, PetGearSlot.CHEST);
        ItemStack legs = piece(gear, PetGearSlot.LEGS);
        boolean applyAffix = settings.enabled() && gearSettings.enabled();
        int affixHpPct = applyAffix
                ? PetAffixBody.totalHealthPercent(
                        PetGearItems.affixBody(head),
                        PetGearItems.affixBody(chest),
                        PetGearItems.affixBody(legs))
                : 0;
        int affixKbPct = applyAffix
                ? PetAffixBody.totalKnockbackPercent(
                        PetGearItems.affixBody(head),
                        PetGearItems.affixBody(chest),
                        PetGearItems.affixBody(legs))
                : 0;

        double oldMax = maxHealthOf(pet);
        double oldHp = pet.getHealth();
        boolean wasFull = oldHp >= oldMax - 0.01d;

        setModifier(pet, Attribute.MAX_HEALTH, keys.bondHealthMod, hpMult, AttributeModifier.Operation.ADD_SCALAR);
        setModifier(
                pet,
                Attribute.MAX_HEALTH,
                keys.affixHealthMod,
                affixHpPct / 100.0d,
                AttributeModifier.Operation.ADD_SCALAR);
        setModifier(
                pet,
                Attribute.MOVEMENT_SPEED,
                keys.bondSpeedMod,
                speedMult,
                AttributeModifier.Operation.ADD_SCALAR);
        setModifier(
                pet,
                Attribute.KNOCKBACK_RESISTANCE,
                keys.affixKbMod,
                Math.min(1.0d, affixKbPct / 100.0d),
                AttributeModifier.Operation.ADD_NUMBER);

        double newMax = maxHealthOf(pet);
        if (wasFull && newMax > oldMax) {
            pet.setHealth(newMax);
        } else if (pet.getHealth() > newMax) {
            pet.setHealth(newMax);
        }
        if (record != null) {
            record.setLastMaxHp(newMax);
            record.setLastHp(pet.getHealth());
        }
    }

    public int remainingCallCooldownSec(UUID ownerId) {
        return remainingSeconds(callCooldownUntil.get(ownerId));
    }

    public int remainingReviveCooldownSec(UUID ownerId) {
        return remainingSeconds(reviveCooldownUntil.get(ownerId));
    }

    public int remainingTreatCooldownSec(PetRecord record) {
        if (record == null || record.lastTreatAtMs() <= 0L) {
            return 0;
        }
        long until = record.lastTreatAtMs() + settings.treatCooldownSeconds() * 1000L;
        return remainingSeconds(until);
    }

    public ActionResult setBehavior(Player owner, UUID petId, PetBehaviorMode mode) {
        if (owner == null || petId == null || mode == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        record.setBehavior(mode);
        if (!record.inSoul()) {
            Entity entity = Bukkit.getEntity(petId);
            if (entity instanceof Sittable sittable) {
                if (mode == PetBehaviorMode.STAY) {
                    sittable.setSitting(true);
                    record.setSitting(true);
                } else if (sittable.isSitting() && !record.backpack()) {
                    sittable.setSitting(false);
                    record.setSitting(false);
                }
            }
            if ((mode == PetBehaviorMode.PASSIVE || mode == PetBehaviorMode.STAY) && entity instanceof Mob mob) {
                mob.setTarget(null);
                if (mob instanceof Wolf wolf) {
                    wolf.setAngry(false);
                }
            }
        }
        registryStore.saveAsync();
        return new ActionResult(true, record.name() + " の行動を「" + mode.japaneseLabel() + "」に変更しました");
    }

    public ActionResult toggleSit(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "魂の控え中のペットはおすわり切替できません");
        }
        Entity entity = Bukkit.getEntity(petId);
        if (!(entity instanceof Sittable sittable) || !entity.isValid() || entity.isDead() || !isNear(owner, entity)) {
            return new ActionResult(false, "このペットはおすわり切替に対応していないか近くにいません（24m以内）");
        }
        if (visualService.isInBackpack(entity)) {
            visualService.stopBackpackByPet(petId);
        }
        boolean next = !sittable.isSitting();
        sittable.setSitting(next);
        record.setSitting(next);
        if (next && entity instanceof Mob mob) {
            mob.setTarget(null);
        }
        registryStore.saveAsync();
        return new ActionResult(true, record.name() + (next ? " を待機（おすわり）させました" : " を立ち上がらせました"));
    }

    public ActionResult callPet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.inSoul()) {
            return new ActionResult(false, "魂の控えにいるため呼び寄せできません（蘇生してください）");
        }
        int rem = remainingCallCooldownSec(owner.getUniqueId());
        if (rem > 0) {
            return new ActionResult(false, "呼び寄せクールダウン中です（あと " + rem + " 秒）");
        }
        Entity entity = findOrLoadLivePet(record);
        if (!(entity instanceof LivingEntity living) || living.isDead() || !living.isValid()) {
            return new ActionResult(false, "ペットの現在地から個体を見つけられませんでした");
        }
        if (visualService.isInBackpack(living)) {
            visualService.stopBackpackByPet(petId);
        }
        if (living.getVehicle() != null) {
            living.leaveVehicle();
        }
        if (living instanceof Sittable sittable) {
            sittable.setSitting(false);
            record.setSitting(false);
        }
        if (record.behavior() == PetBehaviorMode.STAY) {
            record.setBehavior(PetBehaviorMode.DEFENSIVE);
        }
        Location safeDest = safeLocationNear(owner.getLocation());
        living.teleport(safeDest);
        living.setFallDistance(0.0f);
        updateLiveSnapshot(living, record);
        syncEntityAttributes(living, record, safeReadGear(living));
        if (living instanceof Wolf wolf) {
            visualService.syncWolfFromStore(wolf);
        }
        callCooldownUntil.put(owner.getUniqueId(), System.currentTimeMillis() + settings.callCooldownSeconds() * 1000L);
        registryStore.saveAsync();
        return new ActionResult(true, record.name() + " を呼び寄せました");
    }

    public ActionResult carryPet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "抱っこできるペットが見つかりません");
        }
        Entity pet = Bukkit.getEntity(petId);
        if (pet == null || !pet.isValid() || pet.isDead() || !isNear(owner, pet)) {
            return new ActionResult(false, "ペットが近くにいません（24m以内／呼び寄せ後に実行してください）");
        }
        if (owner.getPassengers().contains(pet)) {
            owner.removePassenger(pet);
            return new ActionResult(true, record.name() + " を下ろしました");
        }
        if (visualService.isInBackpack(pet) || visualService.backpackPetOf(owner.getUniqueId()) != null) {
            visualService.stopBackpack(owner);
        }
        if (!owner.getPassengers().isEmpty()) {
            return new ActionResult(false, "すでに別のペットを抱っこしています（Shift+F で下ろせます）");
        }
        if (!owner.getWorld().equals(pet.getWorld()) || (pet.getVehicle() != null && pet.getVehicle() != owner)) {
            return new ActionResult(false, "抱っこできませんでした");
        }
        if (pet instanceof Sittable sittable && sittable.isSitting()) {
            sittable.setSitting(false);
            record.setSitting(false);
        }
        if (!owner.addPassenger(pet)) {
            return new ActionResult(false, "抱っこできませんでした");
        }
        return new ActionResult(true, record.name() + " を抱っこしました（Shift+F で下ろす）");
    }

    public ActionResult backpackPet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (!settings.backpackEnabled()) {
            return new ActionResult(false, "ペットリュック機能は現在無効です");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "リュックに載せられるペットが見つかりません");
        }
        if (!PetSpecies.isBackpackEligible(record.species())) {
            return new ActionResult(false, "このペットはリュックに対応していません");
        }
        Entity pet = Bukkit.getEntity(petId);
        if (pet == null || !pet.isValid() || pet.isDead() || !isNear(owner, pet)) {
            return new ActionResult(false, "ペットが近くにいません（24m以内／呼び寄せ後に実行してください）");
        }
        if (visualService.isInBackpack(pet) && owner.getUniqueId().equals(visualService.backpackOwnerOf(petId))) {
            visualService.stopBackpack(owner);
            registryStore.saveAsync();
            return new ActionResult(true, record.name() + " をリュックから下ろしました");
        }
        if (!visualService.startBackpack(owner, pet)) {
            return new ActionResult(false, "リュックへの装着に失敗しました");
        }
        registryStore.saveAsync();
        return new ActionResult(true, record.name() + " を背中リュックに装着しました（Shift+F で下ろす）");
    }

    public ActionResult dismountAll(Player owner) {
        if (owner == null) {
            return new ActionResult(false, "");
        }
        boolean any = false;
        if (!owner.getPassengers().isEmpty()) {
            for (Entity passenger : List.copyOf(owner.getPassengers())) {
                owner.removePassenger(passenger);
                any = true;
            }
        }
        if (visualService.stopBackpack(owner)) {
            any = true;
        }
        if (!any) {
            return new ActionResult(false, "抱っこ・リュック中のペットはいません");
        }
        registryStore.saveAsync();
        return new ActionResult(true, "ペットを下ろしました");
    }

    public ActionResult feedTreat(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "おやつをあげられるペットが見つかりません");
        }
        Entity entity = Bukkit.getEntity(petId);
        if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead() || !isNear(owner, living)) {
            return new ActionResult(false, "ペットが近くにいません（24m以内／呼び寄せ後に実行してください）");
        }
        int rem = remainingTreatCooldownSec(record);
        if (rem > 0) {
            return new ActionResult(false, "おやつクールダウン中です（あと " + rem + " 秒）");
        }
        if (!consumeMatchingTreat(owner, record.species())) {
            return new ActionResult(false, "好物のおやつ（" + PetSpecies.treatHint(record.species()) + "）が所持品にありません");
        }
        applyTreatEffect(owner, living, record);
        return new ActionResult(
                true,
                record.name() + " におやつを与えた！（絆XP +25 / 現在 Lv." + record.bondLevel() + "）");
    }

    public ActionResult revivePet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (!settings.soulSanctuaryEnabled()) {
            return new ActionResult(false, "魂の控え蘇生は現在無効です");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || !record.inSoul()) {
            return new ActionResult(false, "魂の控えに該当ペットが見つかりません");
        }
        int rem = remainingReviveCooldownSec(owner.getUniqueId());
        if (rem > 0) {
            return new ActionResult(false, "蘇生クールダウン中です（あと " + rem + " 秒）");
        }
        Location spawnLoc = safeLocationNear(owner.getLocation());
        World world = spawnLoc != null ? spawnLoc.getWorld() : null;
        if (world == null) {
            return new ActionResult(false, "ワールドの取得に失敗しました");
        }
        if (PetReviveShard.countInInventory(owner.getInventory(), keys.reviveShard) < 1) {
            return new ActionResult(false, "「魂の結晶」が 1 個必要です");
        }
        Entity spawned = null;
        try {
            spawned = world.spawnEntity(spawnLoc, record.species());
        } catch (RuntimeException ex) {
            spawned = null;
        }
        if (!(spawned instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
            if (spawned != null && spawned.isValid()) {
                spawned.remove();
            }
            return new ActionResult(false, "ペットの召喚に失敗しました（この場所では召喚できません）");
        }
        if (!PetReviveShard.consumeOne(owner.getInventory(), keys.reviveShard)) {
            living.remove();
            return new ActionResult(false, "「魂の結晶」が 1 個必要です");
        }
        if (living instanceof Tameable tameable) {
            tameable.setTamed(true);
            tameable.setOwner(owner);
        }
        if (living instanceof Fox fox) {
            fox.setFirstTrustedPlayer(owner);
        }
        if (PetSpecies.isContractPet(record.species())) {
            living.getPersistentDataContainer().set(keys.petOwner, PersistentDataType.STRING, owner.getUniqueId().toString());
        }
        if (living instanceof Allay allay) {
            allay.setCanDuplicate(false);
        }
        if (living instanceof Mob mob) {
            mob.setRemoveWhenFarAway(false);
        }
        living.getPersistentDataContainer().set(keys.petId, PersistentDataType.STRING, living.getUniqueId().toString());
        PetRecord.applyAppearance(living, record.appearance());
        if (record.name() != null
                && !record.name().isBlank()
                && !record.name().equals(PetSpecies.speciesDisplayName(record.species()))) {
            living.customName(Component.text(record.name()));
        }
        ItemStack[] gear = record.decodeSoulGearItems();
        if (hasAnyGear(gear)) {
            gearStore.write(living, gear);
        }
        record.clearSoulGear();
        record.setInSoul(false);
        record.setSitting(false);
        record.setBackpack(false);
        record.setDiedAtMs(0L);
        registryStore.replacePetId(petId, living.getUniqueId());
        syncEntityAttributes(living, record, gear);
        living.setHealth(maxHealthOf(living));
        updateLiveSnapshot(living, record);
        if (living instanceof Wolf wolf) {
            visualService.syncWolfFromStore(wolf);
        } else if (living instanceof Fox fox) {
            PetGearFox.sync(fox, piece(gear, PetGearSlot.WEAPON), keys.visual, false);
        }
        reviveCooldownUntil.put(owner.getUniqueId(), System.currentTimeMillis() + settings.reviveCooldownSeconds() * 1000L);
        lastRevivedPetByOwner.put(owner.getUniqueId(), living.getUniqueId());
        registryStore.saveSync();
        world.spawnParticle(Particle.TOTEM_OF_UNDYING, spawnLoc.clone().add(0, 0.8, 0), 20, 0.4, 0.4, 0.4, 0.1);
        world.playSound(spawnLoc, Sound.ITEM_TOTEM_USE, 0.6f, 1.3f);
        return new ActionResult(true, record.name() + " が「魂の結晶」で完全蘇生しました！");
    }

    public ActionResult reclaimSoulGear(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || !record.inSoul()) {
            return new ActionResult(false, "魂の控えに該当ペットが見つかりません");
        }
        if (!record.hasSoulGear()) {
            return new ActionResult(false, "回収できる装備が預けられていません");
        }
        ItemStack[] gear = record.decodeSoulGearItems();
        // Clear soul gear BEFORE giving/dropping items so a crash cannot duplicate gear.
        record.clearSoulGear();
        registryStore.saveSync();
        int count = giveOrDropGear(owner, gear);
        return new ActionResult(true, record.name() + " の保管装備 " + count + " 個を無料で回収しました");
    }

    public ActionResult releasePet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.inSoul()) {
            ItemStack[] gear = record.decodeSoulGearItems();
            record.clearSoulGear();
            registryStore.removePet(petId);
            registryStore.saveSync();
            int returned = giveOrDropGear(owner, gear);
            String extra = returned > 0 ? "（保管装備 " + returned + " 個を返却）" : "";
            return new ActionResult(true, record.name() + " の魂を手放しました" + extra);
        }
        Entity entity = findOrLoadLivePet(record);
        if (!(entity instanceof LivingEntity living) || entity.isDead() || !entity.isValid()) {
            return new ActionResult(false, "ペットの現在地から個体を見つけられなかったため手放せませんでした");
        }
        if (petGearGui != null) {
            PetGearGui.Holder holder = petGearGui.session(petId);
            if (holder != null) {
                holder.suppressSave = true;
                if (holder.inventory() != null) {
                    petGearGui.clearGear(holder.inventory());
                }
                Player viewer = Bukkit.getPlayer(holder.playerId());
                if (viewer != null && viewer.getOpenInventory().getTopInventory().getHolder() == holder) {
                    viewer.closeInventory();
                }
                petGearGui.endSession(petId);
            }
        }
        if (visualService.isInBackpack(living)) {
            visualService.stopBackpackByPet(petId);
        }
        if (owner.getPassengers().contains(living)) {
            owner.removePassenger(living);
        }
        if (living instanceof Wolf) {
            visualService.removeWolfDisplay(petId);
        }
        if (living instanceof Fox fox) {
            PetGearFox.sync(fox, null, keys.visual, false);
        }
        List<ItemStack> gear = gearStore.takeAll(living);
        giveOrDropList(owner, gear);
        living.getPersistentDataContainer().remove(keys.petOwner);
        living.getPersistentDataContainer().remove(keys.petId);
        if (living instanceof Tameable tameable) {
            tameable.setTamed(false);
            tameable.setOwner(null);
        }
        if (living instanceof Fox fox) {
            fox.setFirstTrustedPlayer(null);
            fox.setSecondTrustedPlayer(null);
        }
        clearB169Modifiers(living);
        registryStore.removePet(petId);
        registryStore.saveSync();
        return new ActionResult(true, record.name() + " を手放しました");
    }

    public List<LivingEntity> detachCarriedPetsForTeleport(Player player) {
        if (player == null) {
            return List.of();
        }
        List<LivingEntity> detached = new ArrayList<>();
        for (Entity passenger : List.copyOf(player.getPassengers())) {
            if (passenger instanceof LivingEntity living && isOwnedBy(living, player.getUniqueId())) {
                player.removePassenger(living);
                detached.add(living);
            }
        }
        return detached;
    }

    public void remountCarriedPets(Player player, List<LivingEntity> carried) {
        if (player == null || !player.isOnline() || carried == null || carried.isEmpty()) {
            return;
        }
        for (LivingEntity pet : carried) {
            if (pet != null && pet.isValid() && !pet.isDead() && player.getWorld().equals(pet.getWorld())) {
                player.addPassenger(pet);
            }
        }
    }

    public void bringPetsOnTeleport(Player player, Location from, Location to) {
        bringPetsOnTeleport(player, from, to, List.of());
    }

    public void bringPetsOnTeleport(
            Player player, Location from, Location to, List<LivingEntity> detachedCarried) {
        if (player == null || !player.isOnline() || to == null || to.getWorld() == null) {
            return;
        }
        Set<UUID> moved = new HashSet<>();
        if (detachedCarried != null) {
            for (LivingEntity pet : detachedCarried) {
                if (pet == null || !pet.isValid() || pet.isDead()) {
                    continue;
                }
                Location dest = safeLocationNear(to);
                pet.teleport(dest);
                pet.setFallDistance(0.0f);
                player.addPassenger(pet);
                PetRecord rec = ensureRegistered(pet, player.getUniqueId());
                if (rec != null) {
                    updateLiveSnapshot(pet, rec);
                }
                if (pet instanceof Wolf wolf) {
                    visualService.syncWolfFromStore(wolf);
                }
                moved.add(pet.getUniqueId());
            }
        }
        // 1. Backpack pet follows player immediately
        UUID backpackId = visualService.backpackPetOf(player.getUniqueId());
        if (backpackId != null) {
            visualService.teleportBackpackOnPlayerMove(player, to);
            moved.add(backpackId);
        }
        // 2. Carried passengers (if still mounted or ejected near origin)
        for (Entity passenger : List.copyOf(player.getPassengers())) {
            if (moved.contains(passenger.getUniqueId())) {
                continue;
            }
            if (isOwnedBy(passenger, player.getUniqueId())) {
                player.removePassenger(passenger);
                Location dest = safeLocationNear(to);
                passenger.teleport(dest);
                passenger.setFallDistance(0.0f);
                player.addPassenger(passenger);
                moved.add(passenger.getUniqueId());
            }
        }
        if (from == null || from.getWorld() == null) {
            return;
        }
        double radius = settings.tpFollowRadius();
        double radiusSq = radius * radius;
        for (PetRecord record : registryStore.petsOf(player.getUniqueId())) {
            if (record.inSoul() || record.behavior() == PetBehaviorMode.STAY || moved.contains(record.petId())) {
                continue;
            }
            Entity entity = Bukkit.getEntity(record.petId());
            if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                continue;
            }
            if (living instanceof Sittable sittable && sittable.isSitting()) {
                continue;
            }
            if (!from.getWorld().equals(living.getWorld())) {
                continue;
            }
            if (living.getLocation().distanceSquared(from) > radiusSq) {
                continue;
            }
            Location dest = safeLocationNear(to);
            living.teleport(dest);
            living.setFallDistance(0.0f);
            updateLiveSnapshot(living, record);
            if (living instanceof Wolf wolf) {
                visualService.syncWolfFromStore(wolf);
            }
            moved.add(living.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        Entity clicked = event.getRightClicked();
        ItemStack hand = player.getInventory().getItemInMainHand();

        // Contract taming: Shift + RightClick on untamed Allay or Axolotl
        if (player.isSneaking() && PetSpecies.isContractPet(clicked.getType()) && !PetOwnership.isOwnedByAnyone(clicked, keys.petOwner)) {
            if (tryContractTame(player, clicked, hand)) {
                event.setCancelled(true);
            }
            return;
        }

        if (!isOwnedBy(clicked, player.getUniqueId()) || !(clicked instanceof LivingEntity living)) {
            return;
        }
        PetRecord record = ensureRegistered(living, player.getUniqueId());
        if (record == null) {
            return;
        }
        // Treat feeding: non-sneak right click holding matching treat material
        if (!player.isSneaking() && hand != null && !hand.isEmpty()
                && PetSpecies.isTreatMaterial(clicked.getType(), hand.getType())) {
            event.setCancelled(true);
            int rem = remainingTreatCooldownSec(record);
            if (rem <= 0) {
                consumeTreatInHand(player, hand);
                applyTreatEffect(player, living, record);
                player.sendMessage(PetGearTexts.plain(
                        record.name() + " におやつをあげた！（絆XP +25 / Lv." + record.bondLevel() + "）",
                        NamedTextColor.GREEN));
            } else {
                player.sendMessage(PetGearTexts.plain(
                        "おやつクールダウン中です（あと " + rem + " 秒）",
                        NamedTextColor.YELLOW));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityTame(EntityTameEvent event) {
        if (event.getOwner() == null || !PetSpecies.isSupportedPet(event.getEntity().getType())) {
            return;
        }
        UUID ownerId = event.getOwner().getUniqueId();
        PluginTasks.runSync(plugin, () -> {
            LivingEntity entity = event.getEntity();
            if (!entity.isValid() || entity.isDead()) {
                return;
            }
            PetRecord record = ensureRegistered(entity, ownerId);
            if (record != null) {
                syncEntityAttributes(entity, record, safeReadGear(entity));
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityTarget(EntityTargetLivingEntityEvent event) {
        Entity entity = event.getEntity();
        if (!isPet(entity)) {
            return;
        }
        UUID ownerId = resolveOwner(entity);
        PetRecord record = ownerId != null ? ensureRegistered(entity, ownerId) : null;
        if (visualService.isInBackpack(entity) || entity.getVehicle() instanceof Player) {
            event.setCancelled(true);
            return;
        }
        if (record != null && (record.behavior() == PetBehaviorMode.PASSIVE || record.behavior() == PetBehaviorMode.STAY)) {
            event.setCancelled(true);
            return;
        }
        LivingEntity target = event.getTarget();
        if (target == null) {
            return;
        }
        if (settings.friendlyFireProtect() && isAlliedEntity(ownerId, target)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFriendlyFireOrRestrainedAttack(EntityDamageByEntityEvent event) {
        if (!settings.enabled()) {
            return;
        }
        Entity victim = event.getEntity();
        Entity rawDamager = event.getDamager();
        Player playerAttacker = resolvePlayerDamager(rawDamager);
        if (settings.friendlyFireProtect() && playerAttacker != null && isOwnedBy(victim, playerAttacker.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (isPet(rawDamager)) {
            if (visualService.isInBackpack(rawDamager) || rawDamager.getVehicle() instanceof Player) {
                event.setCancelled(true);
                return;
            }
            UUID petOwner = resolveOwner(rawDamager);
            if (settings.friendlyFireProtect() && isAlliedEntity(petOwner, victim)) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPetAttackRpg(EntityDamageByEntityEvent event) {
        if (!settings.enabled() || event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) {
            return;
        }
        if (!(event.getDamager() instanceof LivingEntity pet) || !isPet(pet)) {
            return;
        }
        UUID ownerId = resolveOwner(pet);
        PetRecord record = ensureRegistered(pet, ownerId);
        if (record == null) {
            return;
        }
        if (activeBleedTick.contains(event.getEntity().getUniqueId())) {
            return;
        }
        double dmg = event.getDamage();
        int bondLevel = record.bondLevel();
        int rank = PetRpgMath.passiveRank(bondLevel);
        // 1. Bond ATK multiplier
        double bondAtk = PetRpgMath.bondAtkMultiplier(bondLevel, settings.bondMaxLevel(), settings.bondMaxAtkBonus());
        if (bondAtk > 0.0d) {
            dmg *= (1.0d + bondAtk);
        }
        // 2. Species offensive passives
        if (pet.getType() == EntityType.WOLF && rank >= 1) {
            int allies = countNearbyAlliedWolves(pet, ownerId, 10.0d);
            double pack = PetRpgMath.wolfPackMultiplier(rank, allies);
            if (pack > 0.0d) {
                dmg *= (1.0d + pack);
            }
            double bleedChance = PetRpgMath.wolfBleedChance(rank);
            if (event.getEntity() instanceof LivingEntity victim
                    && ThreadLocalRandom.current().nextDouble() < bleedChance) {
                scheduleBleed(pet, victim, PetRpgMath.wolfBleedDamagePerSec(rank), PetRpgMath.wolfBleedDurationSeconds());
            }
        } else if (pet.getType() == EntityType.FOX && rank >= 1) {
            if (ThreadLocalRandom.current().nextDouble() < PetRpgMath.foxCritChance(rank)) {
                dmg *= PetRpgMath.foxCritMultiplier();
                pet.getWorld().spawnParticle(Particle.CRIT, event.getEntity().getLocation().add(0, 0.8, 0), 8, 0.25, 0.25, 0.25, 0.05);
            }
        } else if (pet.getType() == EntityType.AXOLOTL && rank >= 1 && isInWaterOrRain(pet)) {
            dmg *= (1.0d + PetRpgMath.axolotlWaterAtkBonus(rank));
        }
        // 3. B-160 weapon crit affix (1.35x) if species can hold weapon
        if (gearSettings.enabled() && PetSpecies.canHoldWeapon(pet.getType())) {
            ItemStack weapon = gearStore.readWeapon(pet);
            int critPct = PetAffixBody.critPercent(PetGearItems.affixBody(weapon));
            if (PetGearCombat.affixCritProcs(critPct, ThreadLocalRandom.current().nextDouble())) {
                dmg = PetGearCombat.applyAffixCrit(dmg);
                pet.getWorld().spawnParticle(Particle.ENCHANTED_HIT, event.getEntity().getLocation().add(0, 0.9, 0), 10, 0.25, 0.25, 0.25, 0.1);
            }
        }
        event.setDamage(dmg);
        lastPetDamager.put(event.getEntity().getUniqueId(), pet.getUniqueId());
        lastPetDamagedAt.put(event.getEntity().getUniqueId(), System.currentTimeMillis());
        grantBondXp(ownerId, pet, record, 10);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBackpackPetDamage(EntityDamageEvent event) {
        if (visualService.isInBackpack(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDamaged(EntityDamageEvent event) {
        if (!settings.enabled()) {
            return;
        }
        Entity victim = event.getEntity();
        // Owner hurt -> Cat alert aura & Axolotl combat regen
        if (victim instanceof Player player) {
            triggerOwnerHurtPassives(player);
            return;
        }
        if (!(victim instanceof LivingEntity pet) || !isPet(pet)) {
            return;
        }
        UUID ownerId = resolveOwner(pet);
        PetRecord record = ensureRegistered(pet, ownerId);
        if (record == null) {
            return;
        }
        int rank = PetRpgMath.passiveRank(record.bondLevel());
        if (rank <= 0) {
            return;
        }
        if (pet.getType() == EntityType.FOX
                && event.getCause() != EntityDamageEvent.DamageCause.VOID
                && event.getCause() != EntityDamageEvent.DamageCause.KILL
                && event.getCause() != EntityDamageEvent.DamageCause.SUICIDE) {
            if (ThreadLocalRandom.current().nextDouble() < PetRpgMath.foxDodgeChance(rank)) {
                event.setCancelled(true);
                pet.getWorld().spawnParticle(Particle.CLOUD, pet.getLocation().add(0, 0.5, 0), 6, 0.2, 0.2, 0.2, 0.02);
                return;
            }
        }
        if (pet.getType() == EntityType.AXOLOTL
                && !PetGearCombat.affixDefenseExcluded(event.getCause())
                && isInWaterOrRain(pet)) {
            double dr = PetRpgMath.axolotlWaterDamageReduction(rank);
            event.setDamage(Math.max(0.0d, event.getDamage() * (1.0d - dr)));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDeath(EntityDeathEvent event) {
        LivingEntity victim = event.getEntity();
        if (isPet(victim)) {
            handlePetDeath(event);
            return;
        }
        handleMobDeathRewards(event);
    }

    /**
     * Captures pet state and non-vanishing gear into Soul Sanctuary on death and strips world drops.
     * Safe to invoke from both {@link PetRpgService} and {@link PetGearListener} (idempotent per death).
     */
    public boolean handlePetDeath(EntityDeathEvent event) {
        if (event == null || !settings.soulSanctuaryEnabled()) {
            return false;
        }
        LivingEntity pet = event.getEntity();
        if (!isPet(pet)) {
            return false;
        }
        UUID petId = pet.getUniqueId();
        if (deathProcessed.contains(petId)) {
            return true;
        }
        UUID ownerId = resolveOwner(pet);
        if (ownerId == null) {
            return false;
        }
        PetRecord record = ensureRegistered(pet, ownerId);
        if (record == null) {
            // Even if player exceeded cap, still avoid losing gear if registered
            return false;
        }
        if (!deathProcessed.add(petId)) {
            return true;
        }
        if (visualService.isInBackpack(pet)) {
            visualService.stopBackpackByPet(petId);
        }
        if (pet instanceof Wolf) {
            visualService.removeWolfDisplay(petId);
        }
        ItemStack[] rawGear = safeReadGear(pet);
        ItemStack[] preserved = new ItemStack[PetRecord.GEAR_SLOTS];
        List<ItemStack> rawList = new ArrayList<>();
        for (int i = 0; i < PetRecord.GEAR_SLOTS; i++) {
            ItemStack piece = rawGear[i];
            if (piece == null || piece.isEmpty()) {
                continue;
            }
            rawList.add(piece);
            if (!PetGearListener.hasVanishingCurse(piece)) {
                preserved[i] = piece.clone();
            }
        }
        if (pet instanceof Fox fox) {
            PetGearFox.removeReleasedCopies(event.getDrops(), rawList, keys.visual);
            PetGearFox.sync(fox, null, keys.visual, false);
        } else {
            PetGearFox.removeReleasedCopies(event.getDrops(), rawList, keys.visual);
        }
        gearStore.clear(pet);

        Location loc = pet.getLocation();
        record.setInSoul(true);
        record.setSitting(false);
        record.setBackpack(false);
        record.setDiedAtMs(System.currentTimeMillis());
        record.setLastHp(0.0d);
        record.setLastMaxHp(maxHealthOf(pet));
        record.setLastLocation(
                loc.getWorld() != null ? loc.getWorld().getName() : record.lastWorld(),
                loc.getX(),
                loc.getY(),
                loc.getZ());
        record.setName(displayNameOf(pet));
        boolean wasDemo = "true".equalsIgnoreCase(record.appearance().get("demo"));
        Map<String, String> capturedAppearance = PetRecord.captureAppearance(pet);
        if (wasDemo) {
            capturedAppearance.put("demo", "true");
        }
        record.replaceAppearance(capturedAppearance);
        record.setSoulGearItems(preserved);
        registryStore.saveSync();

        Player owner = Bukkit.getPlayer(ownerId);
        if (owner != null && owner.isOnline()) {
            owner.sendMessage(PetGearTexts.plain(
                    record.name() + " が倒れた。魂の控えに保護されました（/pet の「魂の控え」から蘇生・装備回収可能）",
                    NamedTextColor.YELLOW));
        }
        notifyOwnerUpdated(ownerId);
        return true;
    }

    @EventHandler
    public void onEntityRemove(EntityRemoveEvent event) {
        Entity entity = event.getEntity();
        UUID id = entity.getUniqueId();
        if (event.getCause() == EntityRemoveEvent.Cause.DEATH) {
            deathProcessed.remove(id);
        }
        if (visualService.isTeleportingBackpackPet(id)) {
            return;
        }
        if (entity instanceof Wolf) {
            visualService.removeWolfDisplay(id);
        }
        if (visualService.isInBackpack(entity)) {
            visualService.stopBackpackByPet(id, entity);
        }
    }

    @EventHandler
    public void onEntityAdd(EntityAddToWorldEvent event) {
        Entity entity = event.getEntity();
        if (visualService.isWeaponDisplay(entity) || visualService.isBackpackDisplay(entity)) {
            if (visualService.isBackpackDisplay(entity)) {
                String rawPetId = entity.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING);
                UUID petId = parseUuid(rawPetId);
                if (visualService.isSpawningBackpackPet(petId)) {
                    return;
                }
            }
            visualService.sweepOrphanedDisplays(entity.getWorld());
            return;
        }
        if (!(entity instanceof LivingEntity living) || !isPet(living)) {
            return;
        }
        UUID ownerId = resolveOwner(living);
        visualService.recoverOrphanedBackpack(living);
        PetRecord record = ensureRegistered(living, ownerId);
        if (record != null) {
            syncEntityAttributes(living, record, safeReadGear(living));
        }
        if (living instanceof Wolf wolf) {
            visualService.syncWolfFromStore(wolf);
        }
    }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent event) {
        for (Entity entity : event.getChunk().getEntities()) {
            if (entity instanceof Wolf) {
                visualService.removeWolfDisplay(entity.getUniqueId());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        Location to = event.getTo();
        if (to != null && to.getWorld() != null && visualService.backpackPetOf(player.getUniqueId()) != null) {
            visualService.teleportBackpackOnPlayerMove(player, to);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (visualService.stopBackpack(player)) {
            registryStore.saveAsync();
            notifyOwnerUpdated(player.getUniqueId());
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (visualService.stopBackpack(event.getPlayer())) {
            registryStore.saveAsync();
        }
    }

    private void tickRpg() {
        if (!settings.enabled()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (Player owner : Bukkit.getOnlinePlayers()) {
            UUID ownerId = owner.getUniqueId();
            List<PetRecord> pets = registryStore.petsOf(ownerId);
            for (PetRecord record : pets) {
                if (record.inSoul()) {
                    continue;
                }
                Entity entity = Bukkit.getEntity(record.petId());
                if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                    continue;
                }
                updateLiveSnapshot(living, record);
                enforceBehaviorAi(owner, living, record);
                runPeriodicSpeciesPassive(owner, living, record, now);
            }
        }
    }

    private void enforceBehaviorAi(Player owner, LivingEntity pet, PetRecord record) {
        if (visualService.isInBackpack(pet) || pet.getVehicle() instanceof Player) {
            if (pet instanceof Mob mob && mob.getTarget() != null) {
                mob.setTarget(null);
            }
            return;
        }
        switch (record.behavior()) {
            case PASSIVE -> {
                if (pet instanceof Mob mob && mob.getTarget() != null) {
                    mob.setTarget(null);
                }
                if (pet instanceof Wolf wolf && wolf.isAngry()) {
                    wolf.setAngry(false);
                }
            }
            case STAY -> {
                if (pet instanceof Sittable sittable && !sittable.isSitting()) {
                    sittable.setSitting(true);
                    record.setSitting(true);
                }
                if (pet instanceof Mob mob && mob.getTarget() != null) {
                    mob.setTarget(null);
                }
            }
            case DEFENSIVE -> {
                if (pet instanceof Mob mob && mob.getTarget() != null && isAlliedEntity(owner.getUniqueId(), mob.getTarget())) {
                    mob.setTarget(null);
                }
            }
            case AGGRESSIVE -> {
                if (!(pet instanceof Mob mob)) {
                    return;
                }
                if (mob instanceof Sittable sittable && sittable.isSitting()) {
                    return;
                }
                if (mob.getTarget() != null && isAlliedEntity(owner.getUniqueId(), mob.getTarget())) {
                    mob.setTarget(null);
                }
                if (mob.getTarget() == null && canActivelyAggro(pet.getType())) {
                    LivingEntity nearest = findNearestHostile(pet, owner.getUniqueId(), 12.0d);
                    if (nearest != null) {
                        mob.setTarget(nearest);
                    }
                }
            }
        }
    }

    private void runPeriodicSpeciesPassive(Player owner, LivingEntity pet, PetRecord record, long now) {
        if (pet instanceof Axolotl axolotl) {
            // Axolotl dehydration protection on land
            axolotl.setRemainingAir(axolotl.getMaximumAir());
        } else if (pet instanceof TropicalFish fish) {
            fish.setRemainingAir(fish.getMaximumAir());
        }
        int rank = PetRpgMath.passiveRank(record.bondLevel());
        if (rank <= 0) {
            return;
        }
        switch (pet.getType()) {
            case PARROT -> {
                long last = parrotLastHealAt.getOrDefault(pet.getUniqueId(), 0L);
                if (now - last >= PetRpgMath.parrotHealIntervalMs()) {
                    parrotLastHealAt.put(pet.getUniqueId(), now);
                    applyParrotHeal(owner, pet, PetRpgMath.parrotHealAmount(rank));
                }
            }
            case ALLAY -> {
                if (!(pet instanceof Sittable s && s.isSitting()) && pet.getVehicle() == null) {
                    collectDropsForOwner(owner, pet, PetRpgMath.allayMagnetRadius(rank));
                }
                long last = allayLastAbsorbAt.getOrDefault(pet.getUniqueId(), 0L);
                if (now - last >= PetRpgMath.allayAbsorptionIntervalMs()) {
                    allayLastAbsorbAt.put(pet.getUniqueId(), now);
                    double cap = PetRpgMath.allayAbsorptionHp(rank);
                    if (cap > 0.0d
                            && !owner.isDead()
                            && owner.getWorld().equals(pet.getWorld())
                            && owner.getLocation().distanceSquared(pet.getLocation()) <= 256.0d) {
                        applyAllayAbsorption(owner, cap);
                    }
                }
            }
            case FOX -> {
                if ((!(pet instanceof Fox fox && fox.isSitting()) || visualService.isInBackpack(pet))
                        && owner.getWorld().equals(pet.getWorld())
                        && owner.getLocation().distanceSquared(pet.getLocation()) <= 256.0d) {
                    owner.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 40, 0, true, false, true));
                }
            }
            case AXOLOTL -> {
                if (owner.getWorld().equals(pet.getWorld())
                        && owner.getLocation().distanceSquared(pet.getLocation()) <= 256.0d
                        && isInWaterOrRain(owner)) {
                    owner.addPotionEffect(new PotionEffect(PotionEffectType.WATER_BREATHING, 60, 0, true, false, true));
                }
            }
            case TROPICAL_FISH -> {
                double radius = PetRpgMath.tropicalFishHealRadius();
                if (owner.getWorld().equals(pet.getWorld())
                        && owner.getLocation().distanceSquared(pet.getLocation()) <= radius * radius) {
                    if (isInWaterOrRain(owner) || visualService.isInBackpack(pet)) {
                        owner.addPotionEffect(new PotionEffect(
                                PotionEffectType.WATER_BREATHING,
                                PetRpgMath.tropicalFishWaterBreathingTicks(),
                                0,
                                true,
                                false,
                                true));
                    }
                    long last = tropicalFishLastHealAt.getOrDefault(pet.getUniqueId(), 0L);
                    if (now - last >= PetRpgMath.tropicalFishHealIntervalMs()) {
                        tropicalFishLastHealAt.put(pet.getUniqueId(), now);
                        healEntity(owner, PetRpgMath.tropicalFishHealAmount(rank));
                    }
                }
            }
            default -> {}
        }
    }

    private void triggerOwnerHurtPassives(Player owner) {
        long now = System.currentTimeMillis();
        for (PetRecord record : registryStore.petsOf(owner.getUniqueId())) {
            if (record.inSoul()) {
                continue;
            }
            int rank = PetRpgMath.passiveRank(record.bondLevel());
            if (rank <= 0) {
                continue;
            }
            Entity entity = Bukkit.getEntity(record.petId());
            if (!(entity instanceof LivingEntity pet) || !pet.isValid() || pet.isDead()) {
                continue;
            }
            if (!pet.getWorld().equals(owner.getWorld())
                    || pet.getLocation().distanceSquared(owner.getLocation()) > 256.0d) {
                continue;
            }
            if (pet.getType() == EntityType.CAT) {
                long until = catAlertCooldownUntil.getOrDefault(owner.getUniqueId(), 0L);
                if (now >= until) {
                    catAlertCooldownUntil.put(owner.getUniqueId(), now + PetRpgMath.catAlertCooldownMs());
                    owner.addPotionEffect(
                            new PotionEffect(
                                    PotionEffectType.SPEED,
                                    PetRpgMath.catAlertSpeedTicks(),
                                    0,
                                    true,
                                    true,
                                    true));
                }
            } else if (pet.getType() == EntityType.AXOLOTL) {
                long until = axolotlRegenCooldownUntil.getOrDefault(owner.getUniqueId(), 0L);
                if (now >= until) {
                    axolotlRegenCooldownUntil.put(owner.getUniqueId(), now + PetRpgMath.axolotlCombatRegenCooldownMs());
                    owner.addPotionEffect(
                            new PotionEffect(
                                    PotionEffectType.REGENERATION,
                                    PetRpgMath.axolotlCombatRegenTicks(),
                                    0,
                                    true,
                                    true,
                                    true));
                }
            }
        }
    }

    private void handleMobDeathRewards(EntityDeathEvent event) {
        LivingEntity victim = event.getEntity();
        if (victim instanceof Player) {
            return;
        }
        UUID victimId = victim.getUniqueId();
        UUID killerPetId = null;
        Long touchedAt = lastPetDamagedAt.remove(victimId);
        if (touchedAt != null && System.currentTimeMillis() - touchedAt <= 10_000L) {
            killerPetId = lastPetDamager.remove(victimId);
        } else {
            lastPetDamager.remove(victimId);
        }
        Player killerPlayer = victim.getKiller();
        if (killerPetId != null) {
            Entity petEntity = Bukkit.getEntity(killerPetId);
            if (petEntity instanceof LivingEntity pet && isPet(pet)) {
                UUID ownerId = resolveOwner(pet);
                PetRecord rec = registryStore.getPet(killerPetId);
                if (rec != null && ownerId != null) {
                    int xp = PetReviveShard.isGuaranteedDropEntity(victim) ? 30 : 20;
                    grantBondXp(ownerId, pet, rec, xp);
                }
                if (killerPlayer == null && ownerId != null) {
                    killerPlayer = Bukkit.getPlayer(ownerId);
                }
            }
        }
        boolean hostileOrBoss = !victim.getScoreboardTags().contains("fugu_combat_minion")
                && (isHostileMob(victim) || PetReviveShard.isGuaranteedDropEntity(victim));
        if (killerPlayer != null && hostileOrBoss) {
            // Owner near-kill Bond XP +8 to nearby active pets & Cat passives
            int bestCatRank = 0;
            for (PetRecord record : registryStore.petsOf(killerPlayer.getUniqueId())) {
                if (record.inSoul()) {
                    continue;
                }
                Entity entity = Bukkit.getEntity(record.petId());
                if (!(entity instanceof LivingEntity pet) || !pet.isValid() || pet.isDead()) {
                    continue;
                }
                if (pet instanceof Sittable s && s.isSitting() && !visualService.isInBackpack(pet)) {
                    continue;
                }
                if (!pet.getWorld().equals(victim.getWorld())
                        || pet.getLocation().distanceSquared(victim.getLocation()) > 256.0d) {
                    continue;
                }
                if (killerPetId == null || !killerPetId.equals(pet.getUniqueId())) {
                    grantBondXp(killerPlayer.getUniqueId(), pet, record, 8);
                }
                if (pet.getType() == EntityType.CAT) {
                    bestCatRank = Math.max(bestCatRank, PetRpgMath.passiveRank(record.bondLevel()));
                }
            }
            if (bestCatRank >= 1 && event.getDroppedExp() > 0) {
                int boosted = (int) Math.round(event.getDroppedExp() * (1.0d + PetRpgMath.catXpBonus(bestCatRank)));
                event.setDroppedExp(Math.max(event.getDroppedExp(), boosted));
            }
            if (bestCatRank >= 1 && !event.getDrops().isEmpty()
                    && ThreadLocalRandom.current().nextDouble() < PetRpgMath.catDropLuckChance(bestCatRank)) {
                addCatLuckDrop(event.getDrops());
            }
            boolean guaranteed = PetReviveShard.isGuaranteedDropEntity(victim);
            int looting = PetGearItems.enchantLevel(
                    killerPlayer.getInventory().getItemInMainHand(), Enchantment.LOOTING);
            if (PetReviveShard.shouldDrop(
                    guaranteed, looting, settings, ThreadLocalRandom.current().nextDouble())) {
                event.getDrops().add(PetReviveShard.create(keys.reviveShard, 1));
            }
        }
    }

    private void addCatLuckDrop(List<ItemStack> drops) {
        List<ItemStack> candidates = new ArrayList<>();
        for (ItemStack drop : drops) {
            if (drop == null || drop.isEmpty()) {
                continue;
            }
            if (PetReviveShard.isShard(drop, keys.reviveShard)) {
                continue;
            }
            if (GACHA_PRIZE_KEY != null && drop.hasItemMeta() && drop.getItemMeta() != null
                    && drop.getItemMeta().getPersistentDataContainer().has(GACHA_PRIZE_KEY)) {
                continue;
            }
            candidates.add(drop);
        }
        if (candidates.isEmpty()) {
            return;
        }
        ItemStack pick = candidates.get(ThreadLocalRandom.current().nextInt(candidates.size())).clone();
        pick.setAmount(1);
        drops.add(pick);
    }

    boolean tryContractTame(Player player, Entity entity, ItemStack hand) {
        if (hand == null || hand.isEmpty()) {
            return false;
        }
        EntityType type = entity.getType();
        if (!PetSpecies.isContractTameMaterial(type, hand.getType())) {
            return false;
        }
        if (!player.hasPermission("fugu.pet.use")) {
            player.sendMessage(PetGearTexts.plain("権限がありません (fugu.pet.use)", NamedTextColor.RED));
            return true;
        }
        if (registryStore.totalCount(player.getUniqueId()) >= settings.maxPetsPerPlayer()) {
            player.sendMessage(PetGearTexts.plain(
                    "ペットの登録上限（" + settings.maxPetsPerPlayer() + "匹）に達しています",
                    NamedTextColor.RED));
            return true;
        }
        if (player.getGameMode() != GameMode.CREATIVE) {
            if (hand.getType() == Material.TROPICAL_FISH_BUCKET) {
                if (hand.getAmount() <= 1) {
                    player.getInventory().setItemInMainHand(new ItemStack(Material.WATER_BUCKET));
                } else {
                    hand.setAmount(hand.getAmount() - 1);
                    Map<Integer, ItemStack> left = player.getInventory().addItem(new ItemStack(Material.WATER_BUCKET));
                    for (ItemStack extra : left.values()) {
                        player.getWorld().dropItemNaturally(player.getLocation(), extra);
                    }
                }
            } else {
                consumeOneInHand(player, hand);
            }
        }
        entity.getPersistentDataContainer().set(
                keys.petOwner, PersistentDataType.STRING, player.getUniqueId().toString());
        entity.getPersistentDataContainer().set(
                keys.petId, PersistentDataType.STRING, entity.getUniqueId().toString());
        if (entity instanceof Allay allay) {
            allay.setCanDuplicate(false);
        }
        if (entity instanceof Mob mob) {
            mob.setRemoveWhenFarAway(false);
        }
        PetRecord record = ensureRegistered(entity, player.getUniqueId());
        if (record != null && entity instanceof LivingEntity living) {
            syncEntityAttributes(living, record, safeReadGear(living));
        }
        entity.getWorld().spawnParticle(Particle.HEART, entity.getLocation().add(0, 0.7, 0), 8, 0.3, 0.3, 0.3, 0.05);
        entity.getWorld().playSound(entity.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.4f);
        player.sendMessage(PetGearTexts.plain(
                PetSpecies.speciesDisplayName(type) + " と契約しました！（Shift+素手右クリックで管理画面）",
                NamedTextColor.AQUA));
        notifyOwnerUpdated(player.getUniqueId());
        return true;
    }

    private void applyTreatEffect(Player owner, LivingEntity living, PetRecord record) {
        record.setLastTreatAtMs(System.currentTimeMillis());
        double maxHp = maxHealthOf(living);
        living.setHealth(Math.min(maxHp, living.getHealth() + maxHp * 0.30d));
        grantBondXp(owner.getUniqueId(), living, record, 25);
        living.getWorld().spawnParticle(Particle.HEART, living.getLocation().add(0, 0.7, 0), 6, 0.25, 0.25, 0.25, 0.05);
        living.getWorld().playSound(living.getLocation(), Sound.ENTITY_GENERIC_EAT, 0.8f, 1.2f);
    }

    ActionResult grantAdminBondXp(Player owner, int xp) {
        if (owner == null || xp <= 0) {
            return new ActionResult(false, "有効な経験値量を指定してください");
        }
        LivingEntity nearest = null;
        PetRecord nearestRecord = null;
        double bestDistSq = Double.MAX_VALUE;
        for (PetRecord rec : registryStore.petsOf(owner.getUniqueId())) {
            if (rec.inSoul()) {
                continue;
            }
            Entity entity = Bukkit.getEntity(rec.petId());
            if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                continue;
            }
            if (!living.getWorld().equals(owner.getWorld())) {
                continue;
            }
            double d2 = living.getLocation().distanceSquared(owner.getLocation());
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                nearest = living;
                nearestRecord = rec;
            }
        }
        if (nearest == null || nearestRecord == null) {
            return new ActionResult(false, "同じワールドに呼び出し済みのペットが見つかりません");
        }
        grantBondXp(owner.getUniqueId(), nearest, nearestRecord, xp);
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(
                true,
                nearestRecord.name()
                        + " に絆XP +" + xp + " を付与しました（現在 Lv." + nearestRecord.bondLevel() + "）");
    }

    private void grantBondXp(UUID ownerId, LivingEntity pet, PetRecord record, int xp) {
        if (record == null || xp <= 0) {
            return;
        }
        PetRpgMath.BondProgress next =
                PetRpgMath.addBondXp(record.bondLevel(), record.bondXp(), xp, settings.bondMaxLevel());
        record.setBondLevel(next.level());
        record.setBondXp(next.xp());
        if (next.leveledUp()) {
            syncEntityAttributes(pet, record, safeReadGear(pet));
            pet.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, pet.getLocation().add(0, 0.8, 0), 12, 0.35, 0.35, 0.35, 0.05);
            Player owner = Bukkit.getPlayer(ownerId);
            if (owner != null && owner.isOnline()) {
                owner.sendMessage(PetGearTexts.plain(
                        record.name() + " の絆レベルが Lv." + next.level() + " に上がった！",
                        NamedTextColor.GOLD));
            }
        }
        registryStore.saveAsync();
        notifyOwnerUpdated(ownerId);
    }

    private void scheduleBleed(LivingEntity source, LivingEntity victim, double damagePerSec, int seconds) {
        if (victim == null || damagePerSec <= 0.0d || seconds <= 0) {
            return;
        }
        UUID victimId = victim.getUniqueId();
        for (int i = 1; i <= seconds; i++) {
            PluginTasks.runLater(plugin, () -> {
                if (!victim.isValid() || victim.isDead()) {
                    return;
                }
                activeBleedTick.add(victimId);
                try {
                    if (source != null && source.isValid()) {
                        victim.damage(damagePerSec, source);
                    } else {
                        victim.damage(damagePerSec);
                    }
                    victim.getWorld().spawnParticle(Particle.DAMAGE_INDICATOR, victim.getLocation().add(0, 0.7, 0), 4, 0.2, 0.2, 0.2, 0.05);
                } finally {
                    activeBleedTick.remove(victimId);
                }
            }, i * 20L);
        }
    }

    private void applyParrotHeal(Player owner, LivingEntity parrot, double amount) {
        if (amount <= 0.0d) {
            return;
        }
        double radius = PetRpgMath.parrotHealRadius();
        double radiusSq = radius * radius;
        World world = parrot.getWorld();
        if (owner.getWorld().equals(world) && owner.getLocation().distanceSquared(parrot.getLocation()) <= radiusSq) {
            healEntity(owner, amount);
        }
        for (Entity nearby : world.getNearbyEntities(parrot.getLocation(), radius, radius, radius)) {
            if (nearby instanceof LivingEntity living && isOwnedBy(living, owner.getUniqueId())) {
                healEntity(living, amount);
            }
        }
    }

    private void collectDropsForOwner(Player owner, LivingEntity allay, double radius) {
        if (radius <= 0.0d
                || owner.isDead()
                || owner.getGameMode() == GameMode.SPECTATOR
                || !owner.getWorld().equals(allay.getWorld())) {
            return;
        }
        if (owner.getLocation().distanceSquared(allay.getLocation()) > 1024.0d) {
            return;
        }
        for (Entity entity : allay.getWorld().getNearbyEntities(allay.getLocation(), radius, radius, radius)) {
            if (!(entity instanceof Item item) || !item.isValid() || item.isDead()) {
                continue;
            }
            if (!item.canPlayerPickup() || item.getPickupDelay() > 15) {
                continue;
            }
            UUID itemOwner = item.getOwner();
            if (itemOwner != null && !owner.getUniqueId().equals(itemOwner)) {
                continue;
            }
            ItemStack stack = item.getItemStack();
            if (stack == null || stack.isEmpty() || PetGearFox.isVisual(stack, keys.visual)) {
                continue;
            }
            Map<Integer, ItemStack> left = owner.getInventory().addItem(stack.clone());
            if (left.isEmpty()) {
                item.remove();
            } else {
                ItemStack remaining = left.values().iterator().next();
                if (remaining.getAmount() < stack.getAmount()) {
                    item.setItemStack(remaining);
                }
            }
        }
    }

    private int countNearbyAlliedWolves(LivingEntity wolf, UUID ownerId, double radius) {
        if (ownerId == null) {
            return 0;
        }
        int count = 0;
        for (Entity nearby : wolf.getNearbyEntities(radius, radius, radius)) {
            if (nearby instanceof Wolf && !nearby.getUniqueId().equals(wolf.getUniqueId()) && isOwnedBy(nearby, ownerId)) {
                count++;
            }
        }
        return count;
    }

    private LivingEntity findNearestHostile(LivingEntity pet, UUID ownerId, double radius) {
        LivingEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        Location origin = pet.getLocation();
        for (Entity nearby : pet.getNearbyEntities(radius, radius, radius)) {
            if (!(nearby instanceof Monster monster) || !monster.isValid() || monster.isDead()) {
                continue;
            }
            if (monster.getScoreboardTags().contains("fugu_combat_minion") || isAlliedEntity(ownerId, monster)) {
                continue;
            }
            double distSq = monster.getLocation().distanceSquared(origin);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = monster;
            }
        }
        return best;
    }

    private boolean isAlliedEntity(UUID ownerId, Entity target) {
        if (ownerId == null || target == null) {
            return false;
        }
        if (ownerId.equals(target.getUniqueId()) || target.getScoreboardTags().contains("fugu_combat_minion")) {
            return true;
        }
        return isOwnedBy(target, ownerId);
    }

    private Entity findOrLoadLivePet(PetRecord record) {
        Entity direct = Bukkit.getEntity(record.petId());
        if (direct != null) {
            return direct;
        }
        World world = Bukkit.getWorld(record.lastWorld());
        if (world == null) {
            return null;
        }
        int chunkX = ((int) Math.floor(record.lastX())) >> 4;
        int chunkZ = ((int) Math.floor(record.lastZ())) >> 4;
        Chunk chunk = world.getChunkAt(chunkX, chunkZ);
        if (!chunk.isLoaded()) {
            chunk.load();
        }
        Entity afterLoad = Bukkit.getEntity(record.petId());
        if (afterLoad != null) {
            return afterLoad;
        }
        // Fallback search within the loaded chunk by petId PDC (strict UUID match; never spawns duplicate)
        for (Entity entity : chunk.getEntities()) {
            String pdcId = entity.getPersistentDataContainer().get(keys.petId, PersistentDataType.STRING);
            if (record.petId().toString().equals(pdcId)) {
                return entity;
            }
        }
        return null;
    }

    private PetRecord ownedRecord(UUID ownerId, UUID petId) {
        PetRecord record = registryStore.getPet(petId);
        if (record == null || !ownerId.equals(record.ownerId())) {
            return null;
        }
        return record;
    }

    private void updateLiveSnapshot(LivingEntity living, PetRecord record) {
        Location loc = living.getLocation();
        record.setLastLocation(
                loc.getWorld() != null ? loc.getWorld().getName() : record.lastWorld(),
                loc.getX(),
                loc.getY(),
                loc.getZ());
        record.setLastMaxHp(maxHealthOf(living));
        record.setLastHp(living.getHealth());
        record.setName(displayNameOf(living));
        if (living instanceof Sittable s) {
            record.setSitting(s.isSitting());
        }
        record.setBackpack(visualService.isInBackpack(living));
    }

    private ItemStack[] safeReadGear(Entity entity) {
        try {
            return gearStore.read(entity);
        } catch (RuntimeException ex) {
            return new ItemStack[PetGearSlot.values().length];
        }
    }

    private void clearB169Modifiers(LivingEntity pet) {
        removeModifier(pet, Attribute.MAX_HEALTH, keys.bondHealthMod);
        removeModifier(pet, Attribute.MAX_HEALTH, keys.affixHealthMod);
        removeModifier(pet, Attribute.MOVEMENT_SPEED, keys.bondSpeedMod);
        removeModifier(pet, Attribute.KNOCKBACK_RESISTANCE, keys.affixKbMod);
        double max = maxHealthOf(pet);
        if (pet.getHealth() > max) {
            pet.setHealth(max);
        }
    }

    private static void setModifier(
            LivingEntity entity,
            Attribute attribute,
            NamespacedKey key,
            double amount,
            AttributeModifier.Operation op) {
        AttributeInstance instance = entity.getAttribute(attribute);
        if (instance == null) {
            return;
        }
        instance.removeModifier(key);
        if (Double.isFinite(amount) && amount > 0.0d) {
            instance.addTransientModifier(new AttributeModifier(key, amount, op, EquipmentSlotGroup.ANY));
        }
    }

    private static void removeModifier(LivingEntity entity, Attribute attribute, NamespacedKey key) {
        AttributeInstance instance = entity.getAttribute(attribute);
        if (instance != null) {
            instance.removeModifier(key);
        }
    }

    private static double maxHealthOf(LivingEntity living) {
        AttributeInstance inst = living.getAttribute(Attribute.MAX_HEALTH);
        return inst == null ? 20.0d : Math.max(1.0d, inst.getValue());
    }

    private static void healEntity(LivingEntity living, double amount) {
        if (living == null || !living.isValid() || living.isDead() || amount <= 0.0d) {
            return;
        }
        double max = maxHealthOf(living);
        living.setHealth(Math.min(max, living.getHealth() + amount));
    }

    private static boolean canActivelyAggro(EntityType type) {
        return type == EntityType.WOLF || type == EntityType.CAT || type == EntityType.FOX || type == EntityType.AXOLOTL;
    }

    private static boolean isInWaterOrRain(LivingEntity entity) {
        if (entity.isInWater()) {
            return true;
        }
        World world = entity.getWorld();
        if (!world.hasStorm()) {
            return false;
        }
        Location loc = entity.getLocation();
        int highest = world.getHighestBlockYAt(loc.getBlockX(), loc.getBlockZ());
        return loc.getBlockY() >= highest;
    }

    private static Location safeLocationNear(Location center) {
        if (center == null || center.getWorld() == null) {
            return center;
        }
        World world = center.getWorld();
        int bx = center.getBlockX();
        int by = center.getBlockY();
        int bz = center.getBlockZ();
        int[][] offsets = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, -1}, {1, -1}, {-1, 1}};
        for (int[] off : offsets) {
            for (int dy = 1; dy >= -2; dy--) {
                Block feet = world.getBlockAt(bx + off[0], by + dy, bz + off[1]);
                Block head = world.getBlockAt(bx + off[0], by + dy + 1, bz + off[1]);
                Block ground = world.getBlockAt(bx + off[0], by + dy - 1, bz + off[1]);
                if (feet.isPassable() && head.isPassable() && !feet.isLiquid() && ground.getType().isSolid()) {
                    return new Location(world, bx + off[0] + 0.5d, by + dy, bz + off[1] + 0.5d, center.getYaw(), 0.0f);
                }
            }
        }
        return center.clone();
    }

    private static boolean isNear(Player owner, Entity pet) {
        return owner != null
                && pet != null
                && owner.getWorld().equals(pet.getWorld())
                && owner.getLocation().distanceSquared(pet.getLocation()) <= 24.0d * 24.0d;
    }

    static boolean isHostileMob(LivingEntity victim) {
        return victim instanceof Monster
                || victim instanceof Slime
                || victim instanceof Phantom
                || victim instanceof Ghast
                || victim instanceof Shulker
                || victim instanceof Hoglin;
    }

    static void applyAllayAbsorption(Player owner, double cap) {
        if (owner == null || cap <= 0.0d) {
            return;
        }
        double before = Math.max(0.0d, owner.getAbsorptionAmount());
        int neededAmp = Math.max(0, (int) Math.ceil(cap / 4.0d) - 1);
        PotionEffect existing = owner.getPotionEffect(PotionEffectType.ABSORPTION);
        if (existing != null && existing.getAmplifier() > neededAmp) {
            return;
        }
        if (existing == null || existing.getAmplifier() < neededAmp || existing.getDuration() < 60) {
            owner.addPotionEffect(
                    new PotionEffect(PotionEffectType.ABSORPTION, 260, neededAmp, true, false, true));
        }
        double maxForAmp = (neededAmp + 1) * 4.0d;
        double targetAmount = Math.min(maxForAmp, Math.max(before, Math.min(cap, maxForAmp)));
        owner.setAbsorptionAmount(targetAmount);
    }

    private static boolean consumeMatchingTreat(Player player, EntityType species) {
        for (int i = 0; i < player.getInventory().getSize(); i++) {
            ItemStack item = player.getInventory().getItem(i);
            if (item == null || item.isEmpty()) {
                continue;
            }
            if (!PetSpecies.isTreatMaterial(species, item.getType())) {
                continue;
            }
            if (player.getGameMode() == GameMode.CREATIVE) {
                return true;
            }
            if (item.getType() == Material.TROPICAL_FISH_BUCKET) {
                if (item.getAmount() <= 1) {
                    player.getInventory().setItem(i, new ItemStack(Material.WATER_BUCKET));
                } else {
                    item.setAmount(item.getAmount() - 1);
                    giveOrDropList(player, List.of(new ItemStack(Material.WATER_BUCKET)));
                }
                return true;
            }
            if (item.getAmount() <= 1) {
                player.getInventory().setItem(i, null);
            } else {
                item.setAmount(item.getAmount() - 1);
            }
            return true;
        }
        return false;
    }

    private static void consumeTreatInHand(Player player, ItemStack hand) {
        if (player.getGameMode() == GameMode.CREATIVE || hand == null || hand.isEmpty()) {
            return;
        }
        if (hand.getType() == Material.TROPICAL_FISH_BUCKET) {
            if (hand.getAmount() <= 1) {
                player.getInventory().setItemInMainHand(new ItemStack(Material.WATER_BUCKET));
            } else {
                hand.setAmount(hand.getAmount() - 1);
                giveOrDropList(player, List.of(new ItemStack(Material.WATER_BUCKET)));
            }
            return;
        }
        consumeOneInHand(player, hand);
    }

    private static void consumeOneInHand(Player player, ItemStack hand) {
        if (player.getGameMode() == GameMode.CREATIVE || hand == null || hand.isEmpty()) {
            return;
        }
        if (hand.getAmount() <= 1) {
            player.getInventory().setItemInMainHand(null);
        } else {
            hand.setAmount(hand.getAmount() - 1);
        }
    }

    private static int giveOrDropGear(Player owner, ItemStack[] gear) {
        List<ItemStack> items = new ArrayList<>();
        if (gear != null) {
            for (ItemStack stack : gear) {
                if (stack != null && !stack.isEmpty()) {
                    items.add(stack);
                }
            }
        }
        return giveOrDropList(owner, items);
    }

    private static int giveOrDropList(Player owner, Collection<ItemStack> items) {
        int count = 0;
        for (ItemStack stack : items) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            count++;
            HashMap<Integer, ItemStack> left = owner.getInventory().addItem(stack.clone());
            for (ItemStack extra : left.values()) {
                owner.getWorld().dropItemNaturally(owner.getLocation(), extra);
            }
        }
        return count;
    }

    private static boolean hasAnyGear(ItemStack[] gear) {
        if (gear == null) {
            return false;
        }
        for (ItemStack stack : gear) {
            if (stack != null && !stack.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static ItemStack piece(ItemStack[] gear, PetGearSlot slot) {
        if (gear == null || slot.ordinal() >= gear.length) {
            return null;
        }
        ItemStack stack = gear[slot.ordinal()];
        return (stack == null || stack.isEmpty()) ? null : stack;
    }

    private static Player resolvePlayerDamager(Entity damager) {
        if (damager instanceof Player p) {
            return p;
        }
        if (damager instanceof Projectile proj) {
            ProjectileSource shooter = proj.getShooter();
            if (shooter instanceof Player p) {
                return p;
            }
        }
        return null;
    }

    private static String displayNameOf(Entity entity) {
        Component custom = entity.customName();
        if (custom != null) {
            String plain = PlainTextComponentSerializer.plainText().serialize(custom).trim();
            if (!plain.isEmpty()) {
                return plain;
            }
        }
        return PetSpecies.speciesDisplayName(entity.getType());
    }

    private static int remainingSeconds(Long untilMs) {
        if (untilMs == null) {
            return 0;
        }
        long diff = untilMs - System.currentTimeMillis();
        if (diff <= 0L) {
            return 0;
        }
        return (int) Math.ceil(diff / 1000.0d);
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
