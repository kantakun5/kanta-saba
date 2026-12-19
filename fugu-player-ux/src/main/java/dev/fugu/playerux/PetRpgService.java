package dev.fugu.playerux;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.logging.Level;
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
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityTameEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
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
    private final EconomyClient economy;

    private final Map<UUID, Long> callCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> reviveCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> catAlertCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> axolotlRegenCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> parrotLastHealAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> allayLastAbsorbAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> tropicalFishLastHealAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> supportPulseLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> supportSanctuaryLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> happyRegenLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> starAuraLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> undyingCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> pettingSitSuppressUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPettingFxAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> animalPetCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> vanillaPetTapLastAt = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> vanillaPetTapLastPet = new ConcurrentHashMap<>();
    private final Set<UUID> economyTxInFlight = ConcurrentHashMap.newKeySet();
    private final Map<UUID, UUID> lastPetDamager = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPetDamagedAt = new ConcurrentHashMap<>();
    private final Set<UUID> deathProcessed = ConcurrentHashMap.newKeySet();
    private final Set<UUID> activeBleedTick = ConcurrentHashMap.newKeySet();
    private final Map<UUID, UUID> lastRevivedPetByOwner = new ConcurrentHashMap<>();
    private Consumer<UUID> ownerUpdateListener;
    private QuickPetEmoteListener quickPetEmoteListener;
    private PetGearGui petGearGui;

    private int rpgTaskId = -1;
    private int visualTaskId = -1;

    @FunctionalInterface
    interface QuickPetEmoteListener {
        void onQuickPet(Player owner, LivingEntity pet, boolean washiwashi, boolean happy);
    }

    public PetRpgService(
            JavaPlugin plugin,
            PetGearSettings gearSettings,
            PetRpgSettings settings,
            PetGearKeys keys,
            PetGearStore gearStore,
            PetRegistryStore registryStore,
            PetVisualService visualService) {
        this(plugin, gearSettings, settings, keys, gearStore, registryStore, visualService, null);
    }

    public PetRpgService(
            JavaPlugin plugin,
            PetGearSettings gearSettings,
            PetRpgSettings settings,
            PetGearKeys keys,
            PetGearStore gearStore,
            PetRegistryStore registryStore,
            PetVisualService visualService,
            EconomyClient economy) {
        this.plugin = plugin;
        this.gearSettings = gearSettings;
        this.settings = settings;
        this.keys = keys;
        this.gearStore = gearStore;
        this.registryStore = registryStore;
        this.visualService = visualService;
        this.economy = economy;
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

    void setOwnerUpdateListener(Consumer<UUID> listener) {
        this.ownerUpdateListener = listener;
    }

    void setQuickPetEmoteListener(QuickPetEmoteListener listener) {
        this.quickPetEmoteListener = listener;
    }

    void setPetGearGui(PetGearGui petGearGui) {
        this.petGearGui = petGearGui;
    }

    public int currencyScale() {
        return plugin == null ? 2 : Math.max(0, Math.min(6, plugin.getConfig().getInt("currency-scale", 2)));
    }

    public long balanceCoins(UUID playerId) {
        if (economy == null || playerId == null) {
            return -1L;
        }
        Optional<Long> minorOpt = economy.balanceMinor(playerId);
        if (minorOpt.isEmpty()) {
            return -1L;
        }
        long factor = PetBuildCatalog.coinsToMinor(1L, currencyScale());
        return factor <= 0L ? minorOpt.get() : (minorOpt.get() / factor);
    }

    public void markPettingSitSuppress(UUID playerId, long durationMs) {
        if (playerId != null && durationMs > 0L) {
            pettingSitSuppressUntil.put(playerId, System.currentTimeMillis() + Math.min(5_000L, durationMs));
        }
    }

    public void clearPettingSitSuppress(UUID playerId) {
        if (playerId != null) {
            pettingSitSuppressUntil.remove(playerId);
        }
    }

    public boolean isPettingSitSuppressed(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        Long until = pettingSitSuppressUntil.get(playerId);
        return until != null && until > System.currentTimeMillis();
    }

    /** True ONLY for the 7 contracted pet species owned by {@code playerId} (excludes tamed horses/nautilus). */
    public boolean isOwnedContractPet(Entity entity, UUID playerId) {
        return entity instanceof LivingEntity living
                && PetSpecies.isSupportedPet(living.getType())
                && isOwnedBy(living, playerId);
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
        if (registryStore.activeRegisteredCount(ownerId) >= settings.maxPetsPerPlayer()) {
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
        int baseBondLv = Math.min(settings.bondMaxLevel(), bondLevel);
        double hpMult = settings.enabled()
                ? PetRpgMath.bondHpMultiplier(baseBondLv, settings.bondMaxLevel(), settings.bondMaxHpBonus())
                : 0.0d;
        double speedMult = settings.enabled()
                ? PetRpgMath.bondSpeedMultiplier(baseBondLv, settings.bondMaxLevel(), settings.bondMaxSpeedBonus())
                : 0.0d;
        PetBuildCatalog.EffectiveBonuses bonuses =
                (settings.enabled() && record != null)
                        ? record.effectiveBonuses(System.currentTimeMillis())
                        : null;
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
                Attribute.MAX_HEALTH,
                keys.buildHealthMod,
                bonuses == null ? 0.0d : (bonuses.hpPct() / 100.0d),
                AttributeModifier.Operation.ADD_SCALAR);
        setModifier(
                pet,
                Attribute.MOVEMENT_SPEED,
                keys.bondSpeedMod,
                speedMult,
                AttributeModifier.Operation.ADD_SCALAR);
        setModifier(
                pet,
                Attribute.MOVEMENT_SPEED,
                keys.buildSpeedMod,
                bonuses == null ? 0.0d : (bonuses.speedPct() / 100.0d),
                AttributeModifier.Operation.ADD_SCALAR);
        setModifier(
                pet,
                Attribute.KNOCKBACK_RESISTANCE,
                keys.affixKbMod,
                Math.min(1.0d, affixKbPct / 100.0d),
                AttributeModifier.Operation.ADD_NUMBER);
        setModifier(
                pet,
                Attribute.KNOCKBACK_RESISTANCE,
                keys.buildKbMod,
                bonuses == null ? 0.0d : Math.min(1.0d, bonuses.knockbackPct() / 100.0d),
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

    public int remainingPetCooldownSec(PetRecord record) {
        return remainingPetCooldownSec(record, System.currentTimeMillis());
    }

    public int remainingPetCooldownSec(PetRecord record, long nowMs) {
        if (record == null || record.lastPettedAtMs() <= 0L) {
            return 0;
        }
        PetBuildCatalog.EffectiveBonuses b = record.effectiveBonuses(nowMs);
        int cdSec = Math.max(15, PetBuildCatalog.PETTING_COOLDOWN_SEC - b.pettingCooldownReductionSec());
        long until = record.lastPettedAtMs() + cdSec * 1000L;
        if (until <= nowMs) {
            return 0;
        }
        return (int) Math.ceil((until - nowMs) / 1000.0d);
    }

    public ActionResult archivePet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, record.name() + " はすでに非表示リストに入っています");
        }
        if (record.inSoul()) {
            return new ActionResult(false, "魂の控えにいるペットは非表示にできません");
        }
        Entity live = Bukkit.getEntity(petId);
        if (record.backpack()
                || petId.equals(visualService.backpackPetOf(owner.getUniqueId()))
                || (live != null && (visualService.isInBackpack(live) || owner.getPassengers().contains(live)))) {
            return new ActionResult(false, "抱っこ・リュック中のペットは非表示にできません（Shift+Fで下ろしてください）");
        }
        if (registryStore.archivedCount(owner.getUniqueId()) >= PetBuildCatalog.MAX_ARCHIVED_PETS) {
            return new ActionResult(false, "非表示リストの上限（" + PetBuildCatalog.MAX_ARCHIVED_PETS + "匹）に達しています");
        }
        record.setArchived(true);
        registryStore.saveSync();
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(
                true,
                record.name() + " を一覧から非表示にしました（実体・装備・成長データはそのまま保持されます）");
    }

    public ActionResult unarchivePet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (!record.archived()) {
            return new ActionResult(false, record.name() + " はすでに一覧に表示されています");
        }
        if (registryStore.activeRegisteredCount(owner.getUniqueId()) >= settings.maxPetsPerPlayer()) {
            return new ActionResult(
                    false,
                    "活動一覧の上限（" + settings.maxPetsPerPlayer() + "匹）に達しているため再表示できません");
        }
        record.setArchived(false);
        registryStore.saveSync();
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(true, record.name() + " を一覧に再表示しました");
    }

    public ActionResult performPetting(Player owner, UUID petId, boolean washiwashi, boolean emitEmote) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "なでられるペットが見つかりません");
        }
        Entity entity = Bukkit.getEntity(petId);
        if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead() || !isNear(owner, living)) {
            return new ActionResult(false, "ペットが近くにいません（24m以内／呼び寄せ後に実行してください）");
        }
        long now = System.currentTimeMillis();
        PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(now);
        long happyDurationMs = (PetBuildCatalog.HAPPY_BASE_DURATION_SEC + bonuses.happyDurationBonusSec()) * 1000L;
        record.setHappyUntilMs(Math.max(record.happyUntilMs(), now + happyDurationMs));

        int cdRem = remainingPetCooldownSec(record, now);
        int gainedXp = 0;
        boolean fxAllowed = (now - lastPettingFxAt.getOrDefault(petId, 0L)) >= 2_500L;
        if (cdRem <= 0) {
            record.setLastPettedAtMs(now);
            int baseXp = washiwashi ? PetBuildCatalog.WASHI_PET_XP : PetBuildCatalog.SOFT_PET_XP;
            gainedXp = grantBondXp(owner.getUniqueId(), living, record, baseXp);
            lastPettingFxAt.put(petId, now);
            spawnPettingCelebration(living, washiwashi);
        } else if (fxAllowed) {
            lastPettingFxAt.put(petId, now);
            registryStore.saveAsync();
            notifyOwnerUpdated(owner.getUniqueId());
            spawnPettingCelebration(living, washiwashi);
        }
        syncEntityAttributes(living, record, safeReadGear(living));
        if (emitEmote && quickPetEmoteListener != null) {
            quickPetEmoteListener.onQuickPet(owner, living, washiwashi, true);
        }
        int happyMin = Math.max(1, (int) Math.round((record.happyUntilMs() - now) / 60_000.0d));
        String verb = washiwashi ? "を両手でわしゃわしゃした！" : "を優しくなでた！";
        if (gainedXp > 0) {
            return new ActionResult(
                    true,
                    record.name() + verb + "（絆XP +" + gainedXp + " / ご機嫌 " + happyMin + "分）");
        }
        return new ActionResult(
                true,
                record.name() + verb + "（ご機嫌 " + happyMin + "分更新 / 次XPまであと " + cdRem + "秒）");
    }

    public boolean canPetWildOrMount(LivingEntity living, UUID playerId) {
        if (living == null || playerId == null || !living.isValid() || living.isDead()) {
            return false;
        }
        if (living.isInvisible() || living.isInvulnerable() || living.hasMetadata("NPC")) {
            return false;
        }
        if (!living.getPassengers().isEmpty()) {
            return false;
        }
        EntityType type = living.getType();
        if (!PettableAnimals.isSupportedAnimal(type)) {
            return false;
        }
        if (PettableAnimals.hasProtectedNpcTag(living.getScoreboardTags())) {
            return false;
        }
        if (living instanceof Mob mob && mob.getTarget() != null) {
            return false;
        }
        if (living instanceof Wolf wolf && wolf.isAngry()) {
            return false;
        }
        if (living instanceof org.bukkit.entity.Rabbit rabbit
                && rabbit.getRabbitType() == org.bukkit.entity.Rabbit.Type.THE_KILLER_BUNNY) {
            return false;
        }
        if (living instanceof org.bukkit.entity.Bee bee && bee.getAnger() > 0) {
            return false;
        }
        if (PetSpecies.isSupportedPet(type)
                && PetOwnership.isOwnedByAnyone(living, keys.petOwner)
                && !isOwnedBy(living, playerId)) {
            return false;
        }
        return true;
    }

    public ActionResult performWildOrMountPetting(
            Player player, LivingEntity living, boolean washiwashi, boolean emitEmote) {
        if (player == null || living == null || player.isInsideVehicle()) {
            return new ActionResult(false, "なでられるどうぶつが見つかりません");
        }
        if (!canPetWildOrMount(living, player.getUniqueId())) {
            return new ActionResult(false, "いまはこのどうぶつをなでられません");
        }
        if (!living.getWorld().equals(player.getWorld())) {
            return new ActionResult(false, "どうぶつが近くにいません");
        }
        double maxDistSq = PettableAnimals.maxPetDistanceSquared(living.getWidth(), living.getHeight());
        if (living.getLocation().distanceSquared(player.getLocation()) > maxDistSq) {
            return new ActionResult(false, "もう少し近づいてなでてみてください");
        }
        long now = System.currentTimeMillis();
        UUID entityId = living.getUniqueId();
        long cdUntil = animalPetCooldownUntil.getOrDefault(entityId, 0L);
        boolean cdReady = now >= cdUntil;
        boolean fxAllowed = (now - lastPettingFxAt.getOrDefault(entityId, 0L)) >= 2_500L;
        boolean isMount = PettableAnimals.isRideableMount(living.getType());
        boolean grantedMountBuff = false;
        if (lastPettingFxAt.size() > 512) {
            long fxCutoff = now - 60_000L;
            lastPettingFxAt.entrySet().removeIf(e -> e.getValue() < fxCutoff);
        }
        if (cdReady) {
            if (animalPetCooldownUntil.size() > 512) {
                animalPetCooldownUntil.entrySet().removeIf(e -> e.getValue() <= now);
            }
            animalPetCooldownUntil.put(entityId, now + PettableAnimals.ANIMAL_PET_COOLDOWN_MS);
            lastPettingFxAt.put(entityId, now);
            AttributeInstance maxHpAttr = living.getAttribute(Attribute.MAX_HEALTH);
            double maxHp = maxHpAttr != null ? maxHpAttr.getValue() : 20.0d;
            double healAmt = isMount ? PettableAnimals.MOUNT_HEAL_HP : PettableAnimals.ANIMAL_HEAL_HP;
            living.setHealth(Math.min(maxHp, living.getHealth() + healAmt));
            if (isMount && washiwashi) {
                living.addPotionEffect(
                        new PotionEffect(
                                PotionEffectType.SPEED,
                                PettableAnimals.MOUNT_HAPPY_SPEED_TICKS,
                                0,
                                false,
                                false,
                                true));
                grantedMountBuff = true;
            }
            spawnPettingCelebration(living, washiwashi);
        } else if (fxAllowed) {
            lastPettingFxAt.put(entityId, now);
            spawnPettingCelebration(living, washiwashi);
        }
        if (emitEmote && quickPetEmoteListener != null) {
            quickPetEmoteListener.onQuickPet(player, living, washiwashi, true);
        }
        Component custom = living.customName();
        String label =
                custom != null
                        ? PlainTextComponentSerializer.plainText().serialize(custom).trim()
                        : "";
        if (label.isEmpty()) {
            label = PettableAnimals.displayName(living.getType());
        }
        String verb = washiwashi ? "を両手でわしゃわしゃした！" : "を優しくなでた！";
        if (grantedMountBuff) {
            return new ActionResult(true, label + verb + "（ご機嫌ダッシュ 3分 / HP回復）");
        }
        return new ActionResult(true, label + verb + " ♥");
    }

    public void awakenPetAsync(Player owner, UUID petId, Consumer<ActionResult> onComplete) {
        if (owner == null || !owner.isOnline() || petId == null) {
            onComplete.accept(new ActionResult(false, "ペットが見つかりません"));
            return;
        }
        UUID ownerId = owner.getUniqueId();
        PetRecord record = ownedRecord(ownerId, petId);
        if (record == null || record.inSoul()) {
            onComplete.accept(new ActionResult(false, "対象のペットが見つかりません"));
            return;
        }
        if (record.archived()) {
            onComplete.accept(new ActionResult(false, "非表示中のペットは覚醒できません（一覧に戻してから実行してください）"));
            return;
        }
        int currentStars = record.awakeningStars();
        if (currentStars >= PetBuildCatalog.MAX_AWAKENING_STARS) {
            onComplete.accept(new ActionResult(false, record.name() + " はすでに最大覚醒（★5）です"));
            return;
        }
        int reqLv = PetBuildCatalog.maxLevelForStars(currentStars);
        if (record.bondLevel() < reqLv) {
            onComplete.accept(new ActionResult(false, "覚醒には絆 Lv." + reqLv + " 到達が必要です（現在 Lv." + record.bondLevel() + "）"));
            return;
        }
        int nextStars = currentStars + 1;
        int costShards = PetBuildCatalog.awakenCostShards(nextStars);
        long costCoins = PetBuildCatalog.awakenCostCoins(nextStars);
        int ownedShards = PetReviveShard.countInInventory(owner.getInventory(), keys.reviveShard);
        if (ownedShards < costShards) {
            onComplete.accept(new ActionResult(false, "「魂の結晶」が不足しています（必要: " + costShards + "個 / 所持: " + ownedShards + "個）"));
            return;
        }
        if (economy == null) {
            onComplete.accept(new ActionResult(false, "経済システムに接続できません"));
            return;
        }
        if (!plugin.isEnabled()) {
            onComplete.accept(new ActionResult(false, "サーバー停止中のため処理できません"));
            return;
        }
        if (!economyTxInFlight.add(ownerId)) {
            onComplete.accept(new ActionResult(false, "別の強化処理を実行中です。少しお待ちください"));
            return;
        }
        boolean handed = false;
        try {
            long minor = PetBuildCatalog.coinsToMinor(costCoins, currencyScale());
            String idem = petId + "-s" + nextStars + "-" + UUID.randomUUID().toString().substring(0, 8);
            economy.chargeSinkAsync(ownerId, minor, "pet_awaken_s" + nextStars, idem, charged -> {
                try {
                    if (!Boolean.TRUE.equals(charged)) {
                        String msg = balanceCoins(ownerId) < 0L
                                ? "経済システムに接続できませんでした"
                                : "コインが不足しています（必要: " + formatCoins(costCoins) + " C）";
                        onComplete.accept(new ActionResult(false, msg));
                        return;
                    }
                    Player online = Bukkit.getPlayer(ownerId);
                    PetRecord fresh = ownedRecord(ownerId, petId);
                    boolean validState =
                            online != null
                                    && online.isOnline()
                                    && !online.isDead()
                                    && fresh != null
                                    && !fresh.inSoul()
                                    && !fresh.archived()
                                    && fresh.awakeningStars() == currentStars
                                    && fresh.bondLevel() >= reqLv;
                    if (!validState || !PetReviveShard.consumeMultiple(online.getInventory(), keys.reviveShard, costShards)) {
                        refundAndRefresh(ownerId, minor, "pet_awaken_refund", idem + "-refund");
                        onComplete.accept(new ActionResult(false, "覚醒条件を満たさなくなったためコインを返金しました"));
                        return;
                    }
                    fresh.setAwakeningStars(nextStars);
                    Entity live = Bukkit.getEntity(petId);
                    if (live instanceof LivingEntity living && living.isValid() && !living.isDead()) {
                        syncEntityAttributes(living, fresh, safeReadGear(living));
                        living.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, living.getLocation().add(0, 0.9, 0), 24, 0.4, 0.4, 0.4, 0.12);
                        living.getWorld().playSound(living.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.25f);
                    }
                    registryStore.saveSync();
                    notifyOwnerUpdated(ownerId);
                    String extra = nextStars == 3 ? " / アクセ枠2＆Tier4解放！" : (nextStars == 5 ? " / ★5星オーラ解放！" : "");
                    onComplete.accept(new ActionResult(
                            true,
                            fresh.name() + " が ★" + nextStars + " に覚醒！（上限 Lv." + PetBuildCatalog.maxLevelForStars(nextStars) + extra + "）"));
                } finally {
                    economyTxInFlight.remove(ownerId);
                }
            });
            handed = true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Pet awaken charge dispatch failed", ex);
            onComplete.accept(new ActionResult(false, "経済処理の開始に失敗しました。少し待ってから再試行してください"));
        } finally {
            if (!handed) {
                economyTxInFlight.remove(ownerId);
            }
        }
    }

    public void setBuildPathAsync(
            Player owner, UUID petId, PetBuildCatalog.BuildPath targetPath, Consumer<ActionResult> onComplete) {
        if (owner == null || !owner.isOnline() || petId == null || targetPath == null || targetPath == PetBuildCatalog.BuildPath.NONE) {
            onComplete.accept(new ActionResult(false, "有効なビルド系統を指定してください"));
            return;
        }
        UUID ownerId = owner.getUniqueId();
        PetRecord record = ownedRecord(ownerId, petId);
        if (record == null || record.inSoul()) {
            onComplete.accept(new ActionResult(false, "対象のペットが見つかりません"));
            return;
        }
        if (record.archived()) {
            onComplete.accept(new ActionResult(false, "非表示中のペットはビルド変更できません（一覧に戻してから実行してください）"));
            return;
        }
        if (record.buildPath() == targetPath) {
            onComplete.accept(new ActionResult(false, "すでに「" + targetPath.japaneseLabel() + "」系統です"));
            return;
        }
        if (record.buildPath() == PetBuildCatalog.BuildPath.NONE) {
            record.setBuildPath(targetPath);
            syncLiveById(petId, record);
            registryStore.saveSync();
            notifyOwnerUpdated(ownerId);
            onComplete.accept(new ActionResult(true, record.name() + " のビルド系統を「" + targetPath.japaneseLabel() + "」に設定しました（初回無料）"));
            return;
        }
        if (economy == null || !plugin.isEnabled()) {
            onComplete.accept(new ActionResult(false, "経済システムに接続できません"));
            return;
        }
        if (!economyTxInFlight.add(ownerId)) {
            onComplete.accept(new ActionResult(false, "別の強化処理を実行中です。少しお待ちください"));
            return;
        }
        PetBuildCatalog.BuildPath prevPath = record.buildPath();
        long costCoins = PetBuildCatalog.PATH_SWITCH_COST_COINS;
        boolean handed = false;
        try {
            long minor = PetBuildCatalog.coinsToMinor(costCoins, currencyScale());
            String idem = petId + "-path-" + targetPath.name() + "-" + UUID.randomUUID().toString().substring(0, 8);
            economy.chargeSinkAsync(ownerId, minor, "pet_build_switch", idem, charged -> {
                try {
                    if (!Boolean.TRUE.equals(charged)) {
                        String msg = balanceCoins(ownerId) < 0L
                                ? "経済システムに接続できませんでした"
                                : "コインが不足しています（系統切替: " + formatCoins(costCoins) + " C）";
                        onComplete.accept(new ActionResult(false, msg));
                        return;
                    }
                    Player online = Bukkit.getPlayer(ownerId);
                    PetRecord fresh = ownedRecord(ownerId, petId);
                    if (online == null
                            || !online.isOnline()
                            || online.isDead()
                            || fresh == null
                            || fresh.inSoul()
                            || fresh.archived()
                            || fresh.buildPath() != prevPath) {
                        refundAndRefresh(ownerId, minor, "pet_build_switch_refund", idem + "-refund");
                        onComplete.accept(new ActionResult(false, "状態が変わったため切替コインを返金しました"));
                        return;
                    }
                    fresh.setBuildPath(targetPath);
                    syncLiveById(petId, fresh);
                    registryStore.saveSync();
                    notifyOwnerUpdated(ownerId);
                    onComplete.accept(new ActionResult(
                            true,
                            fresh.name() + " のビルド系統を「" + targetPath.japaneseLabel() + "」へ切り替えました（" + formatCoins(costCoins) + " C）"));
                } finally {
                    economyTxInFlight.remove(ownerId);
                }
            });
            handed = true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Pet build switch charge dispatch failed", ex);
            onComplete.accept(new ActionResult(false, "経済処理の開始に失敗しました。少し待ってから再試行してください"));
        } finally {
            if (!handed) {
                economyTxInFlight.remove(ownerId);
            }
        }
    }

    public ActionResult selectBuildNode(Player owner, UUID petId, PetBuildCatalog.BuildNode node) {
        if (owner == null || petId == null || node == null) {
            return new ActionResult(false, "有効なビルドノードを指定してください");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, "非表示中のペットはノード変更できません（一覧に戻してから実行してください）");
        }
        if (record.buildPath() != node.path()) {
            return new ActionResult(false, "現在のビルド系統（" + record.buildPath().japaneseLabel() + "）と一致しないノードです");
        }
        if (!PetBuildCatalog.isTierUnlocked(node.tierIndex(), record.bondLevel(), record.awakeningStars())) {
            return new ActionResult(false, "解放条件（" + PetBuildCatalog.tierUnlockLabel(node.tierIndex()) + "）を満たしていません");
        }
        record.selectBuildNode(node);
        syncLiveById(petId, record);
        registryStore.saveAsync();
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(true, "ノード「" + node.japaneseLabel() + "」をセットしました（" + node.summary() + "）");
    }

    public void buyAccessoryAsync(
            Player owner, UUID petId, PetBuildCatalog.Accessory accessory, Consumer<ActionResult> onComplete) {
        if (owner == null || !owner.isOnline() || petId == null || accessory == null) {
            onComplete.accept(new ActionResult(false, "有効なアクセサリを指定してください"));
            return;
        }
        UUID ownerId = owner.getUniqueId();
        PetRecord record = ownedRecord(ownerId, petId);
        if (record == null || record.inSoul()) {
            onComplete.accept(new ActionResult(false, "対象のペットが見つかりません"));
            return;
        }
        if (record.archived()) {
            onComplete.accept(new ActionResult(false, "非表示中のペットはアクセサリを購入できません（一覧に戻してから実行してください）"));
            return;
        }
        if (record.ownsAccessory(accessory)) {
            onComplete.accept(new ActionResult(false, "「" + accessory.japaneseLabel() + "」はすでに所持しています"));
            return;
        }
        if (economy == null || !plugin.isEnabled()) {
            onComplete.accept(new ActionResult(false, "経済システムに接続できません"));
            return;
        }
        if (!economyTxInFlight.add(ownerId)) {
            onComplete.accept(new ActionResult(false, "別の強化処理を実行中です。少しお待ちください"));
            return;
        }
        long costCoins = accessory.costCoins();
        boolean handed = false;
        try {
            long minor = PetBuildCatalog.coinsToMinor(costCoins, currencyScale());
            String idem = petId + "-acc-" + accessory.name() + "-" + UUID.randomUUID().toString().substring(0, 8);
            economy.chargeSinkAsync(ownerId, minor, "pet_acc_" + accessory.name().toLowerCase(Locale.ROOT), idem, charged -> {
                try {
                    if (!Boolean.TRUE.equals(charged)) {
                        String msg = balanceCoins(ownerId) < 0L
                                ? "経済システムに接続できませんでした"
                                : "コインが不足しています（必要: " + formatCoins(costCoins) + " C）";
                        onComplete.accept(new ActionResult(false, msg));
                        return;
                    }
                    Player online = Bukkit.getPlayer(ownerId);
                    PetRecord fresh = ownedRecord(ownerId, petId);
                    if (online == null
                            || !online.isOnline()
                            || online.isDead()
                            || fresh == null
                            || fresh.inSoul()
                            || fresh.archived()
                            || fresh.ownsAccessory(accessory)) {
                        refundAndRefresh(ownerId, minor, "pet_acc_refund", idem + "-refund");
                        onComplete.accept(new ActionResult(false, "購入条件を満たさなくなったためコインを返金しました"));
                        return;
                    }
                    fresh.addOwnedAccessory(accessory);
                    boolean autoEquipped = fresh.equipAccessory(accessory);
                    syncLiveById(petId, fresh);
                    registryStore.saveSync();
                    notifyOwnerUpdated(ownerId);
                    String suffix = autoEquipped ? "＆自動装着しました！" : "（空き枠に装着してください）";
                    onComplete.accept(new ActionResult(true, "「" + accessory.japaneseLabel() + "」を購入" + suffix));
                } finally {
                    economyTxInFlight.remove(ownerId);
                }
            });
            handed = true;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Pet accessory charge dispatch failed", ex);
            onComplete.accept(new ActionResult(false, "経済処理の開始に失敗しました。少し待ってから再試行してください"));
        } finally {
            if (!handed) {
                economyTxInFlight.remove(ownerId);
            }
        }
    }

    private void refundAndRefresh(UUID ownerId, long minor, String reason, String idem) {
        if (economy == null) {
            return;
        }
        economy.refundSinkAsync(ownerId, minor, reason, idem).whenComplete((ok, err) -> {
            if (plugin.isEnabled()) {
                PluginTasks.runSync(plugin, () -> notifyOwnerUpdated(ownerId));
            }
        });
    }

    public ActionResult equipAccessory(Player owner, UUID petId, PetBuildCatalog.Accessory accessory) {
        if (owner == null || petId == null || accessory == null) {
            return new ActionResult(false, "アクセサリが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, "非表示中のペットはアクセサリを変更できません（一覧に戻してから実行してください）");
        }
        if (!record.ownsAccessory(accessory)) {
            return new ActionResult(false, "未所持のアクセサリです（先に購入してください）");
        }
        if (record.isAccessoryEquipped(accessory)) {
            return new ActionResult(false, "すでに装着中です");
        }
        int maxSlots = PetBuildCatalog.accessorySlotsUnlocked(record.awakeningStars());
        if (record.equippedAccessories().size() >= maxSlots) {
            String hint = maxSlots < 2 ? "（★3覚醒で2枠目が解放されます）" : "（別のアクセを外してから装着してください）";
            return new ActionResult(false, "アクセサリ枠がいっぱいです " + hint);
        }
        record.equipAccessory(accessory);
        syncLiveById(petId, record);
        registryStore.saveAsync();
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(true, "「" + accessory.japaneseLabel() + "」を装着しました");
    }

    public ActionResult unequipAccessory(Player owner, UUID petId, PetBuildCatalog.Accessory accessory) {
        if (owner == null || petId == null || accessory == null) {
            return new ActionResult(false, "アクセサリが見つかりません");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "対象のペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, "非表示中のペットはアクセサリを変更できません（一覧に戻してから実行してください）");
        }
        if (!record.unequipAccessory(accessory)) {
            return new ActionResult(false, "装着されていません");
        }
        syncLiveById(petId, record);
        registryStore.saveAsync();
        notifyOwnerUpdated(owner.getUniqueId());
        return new ActionResult(true, "「" + accessory.japaneseLabel() + "」を外しました");
    }

    private void syncLiveById(UUID petId, PetRecord record) {
        Entity live = Bukkit.getEntity(petId);
        if (live instanceof LivingEntity living && living.isValid() && !living.isDead()) {
            syncEntityAttributes(living, record, safeReadGear(living));
        }
    }

    private void spawnPettingCelebration(LivingEntity pet, boolean washiwashi) {
        double baseH = Math.max(0.55d, Math.min(2.40d, pet.getHeight() * 0.85d));
        Location loc = pet.getLocation().add(0, baseH, 0);
        World world = pet.getWorld();
        int hearts = washiwashi ? 10 : 5;
        double spread = Math.max(0.35d, Math.min(1.10d, pet.getWidth() * 0.55d));
        world.spawnParticle(Particle.HEART, loc, hearts, spread, 0.30, spread, 0.04);
        if (washiwashi) {
            world.spawnParticle(Particle.HAPPY_VILLAGER, loc, 8, spread + 0.08d, 0.35, spread + 0.08d, 0.05);
        }
        switch (pet.getType()) {
            case WOLF -> {
                world.playSound(loc, Sound.ENTITY_WOLF_AMBIENT, 0.7f, washiwashi ? 1.45f : 1.25f);
                if (washiwashi) {
                    world.playSound(loc, Sound.ENTITY_WOLF_PANT, 0.6f, 1.3f);
                }
            }
            case CAT, OCELOT -> {
                world.playSound(loc, Sound.ENTITY_CAT_PURR, 0.9f, washiwashi ? 1.15f : 1.0f);
                world.playSound(loc, Sound.ENTITY_CAT_PURREOW, 0.55f, 1.2f);
            }
            case FOX -> world.playSound(loc, Sound.ENTITY_FOX_AMBIENT, 0.75f, washiwashi ? 1.4f : 1.2f);
            case PARROT -> {
                world.spawnParticle(Particle.NOTE, loc.clone().add(0, 0.3, 0), washiwashi ? 8 : 4, 0.35, 0.25, 0.35, 0.2);
                world.playSound(loc, Sound.ENTITY_PARROT_AMBIENT, 0.8f, washiwashi ? 1.35f : 1.15f);
            }
            case ALLAY -> {
                world.spawnParticle(Particle.END_ROD, loc, washiwashi ? 10 : 5, 0.35, 0.35, 0.35, 0.04);
                world.playSound(loc, Sound.ENTITY_ALLAY_AMBIENT_WITHOUT_ITEM, 0.8f, washiwashi ? 1.3f : 1.15f);
            }
            case AXOLOTL -> {
                world.spawnParticle(Particle.SPLASH, loc, washiwashi ? 14 : 6, 0.35, 0.25, 0.35, 0.08);
                world.playSound(loc, Sound.ENTITY_AXOLOTL_IDLE_AIR, 0.85f, washiwashi ? 1.3f : 1.1f);
            }
            case TROPICAL_FISH -> {
                world.spawnParticle(Particle.BUBBLE_POP, loc, washiwashi ? 12 : 6, 0.3, 0.25, 0.3, 0.05);
                world.playSound(loc, Sound.ENTITY_TROPICAL_FISH_FLOP, 0.6f, 1.35f);
            }
            case HORSE -> world.playSound(loc, Sound.ENTITY_HORSE_AMBIENT, 0.85f, washiwashi ? 1.22f : 1.05f);
            case DONKEY -> world.playSound(loc, Sound.ENTITY_DONKEY_AMBIENT, 0.8f, washiwashi ? 1.18f : 1.05f);
            case MULE -> world.playSound(loc, Sound.ENTITY_MULE_AMBIENT, 0.8f, washiwashi ? 1.18f : 1.05f);
            case SKELETON_HORSE -> world.playSound(loc, Sound.ENTITY_SKELETON_HORSE_AMBIENT, 0.8f, washiwashi ? 1.2f : 1.05f);
            case ZOMBIE_HORSE -> world.playSound(loc, Sound.ENTITY_ZOMBIE_HORSE_AMBIENT, 0.8f, washiwashi ? 1.2f : 1.05f);
            case CAMEL -> world.playSound(loc, Sound.ENTITY_CAMEL_AMBIENT, 0.85f, washiwashi ? 1.2f : 1.05f);
            case LLAMA, TRADER_LLAMA -> world.playSound(loc, Sound.ENTITY_LLAMA_AMBIENT, 0.8f, washiwashi ? 1.22f : 1.05f);
            case STRIDER -> world.playSound(loc, Sound.ENTITY_STRIDER_HAPPY, 0.85f, washiwashi ? 1.25f : 1.05f);
            case HAPPY_GHAST -> {
                world.spawnParticle(Particle.CLOUD, loc, washiwashi ? 12 : 6, spread, 0.4, spread, 0.03);
                world.playSound(loc, Sound.ENTITY_HAPPY_GHAST_AMBIENT, 0.9f, washiwashi ? 1.2f : 1.05f);
            }
            case PANDA -> world.playSound(
                    loc,
                    washiwashi ? Sound.ENTITY_PANDA_SNEEZE : Sound.ENTITY_PANDA_AMBIENT,
                    0.85f,
                    washiwashi ? 1.15f : 1.05f);
            case RABBIT -> world.playSound(loc, Sound.ENTITY_RABBIT_AMBIENT, 0.85f, washiwashi ? 1.3f : 1.1f);
            case BEE -> {
                world.spawnParticle(Particle.FALLING_NECTAR, loc, washiwashi ? 12 : 6, 0.35, 0.25, 0.35, 0.02);
                world.playSound(loc, Sound.ENTITY_BEE_LOOP, 0.65f, washiwashi ? 1.35f : 1.15f);
            }
            case DOLPHIN -> {
                world.spawnParticle(Particle.SPLASH, loc, washiwashi ? 16 : 8, 0.45, 0.3, 0.45, 0.08);
                world.playSound(loc, Sound.ENTITY_DOLPHIN_PLAY, 0.85f, washiwashi ? 1.25f : 1.08f);
            }
            case ARMADILLO -> world.playSound(loc, Sound.ENTITY_ARMADILLO_AMBIENT, 0.85f, washiwashi ? 1.25f : 1.1f);
            case GOAT -> world.playSound(loc, Sound.ENTITY_GOAT_AMBIENT, 0.8f, washiwashi ? 1.22f : 1.05f);
            case FROG -> {
                world.spawnParticle(Particle.SPLASH, loc, washiwashi ? 10 : 5, 0.3, 0.2, 0.3, 0.05);
                world.playSound(loc, Sound.ENTITY_FROG_AMBIENT, 0.85f, washiwashi ? 1.25f : 1.1f);
            }
            case SNIFFER -> world.playSound(loc, Sound.ENTITY_SNIFFER_HAPPY, 0.9f, washiwashi ? 1.18f : 1.05f);
            case TURTLE -> {
                world.spawnParticle(Particle.SPLASH, loc, washiwashi ? 10 : 5, 0.35, 0.2, 0.35, 0.04);
                world.playSound(loc, Sound.ENTITY_TURTLE_AMBIENT_LAND, 0.8f, washiwashi ? 1.25f : 1.08f);
            }
            case POLAR_BEAR -> world.playSound(loc, Sound.ENTITY_POLAR_BEAR_AMBIENT, 0.8f, washiwashi ? 1.18f : 1.05f);
            case NAUTILUS -> {
                world.spawnParticle(Particle.BUBBLE_POP, loc, washiwashi ? 12 : 6, 0.35, 0.25, 0.35, 0.05);
                world.playSound(loc, Sound.ENTITY_NAUTILUS_AMBIENT, 0.8f, washiwashi ? 1.25f : 1.1f);
            }
            case SHEEP -> world.playSound(loc, Sound.ENTITY_SHEEP_AMBIENT, 0.8f, washiwashi ? 1.22f : 1.05f);
            case COW, MOOSHROOM -> world.playSound(loc, Sound.ENTITY_COW_AMBIENT, 0.8f, washiwashi ? 1.18f : 1.02f);
            case PIG -> world.playSound(loc, Sound.ENTITY_PIG_AMBIENT, 0.8f, washiwashi ? 1.25f : 1.08f);
            case CHICKEN -> world.playSound(loc, Sound.ENTITY_CHICKEN_AMBIENT, 0.8f, washiwashi ? 1.3f : 1.12f);
            default -> world.playSound(loc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.5f, 1.4f);
        }
    }

    private static String formatCoins(long coins) {
        return String.format(java.util.Locale.US, "%,d", coins);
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
        if (BoundaryWorldGuard.isBoundaryBlocked(owner)) {
            return new ActionResult(false, BoundaryWorldGuard.PET_CALL_DENIED);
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
        if (!owner.isOnline() || owner.isDead() || owner.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
            return new ActionResult(false, "現在は抱っこできません");
        }
        if (BoundaryWorldGuard.isBoundaryBlocked(owner)) {
            return new ActionResult(false, BoundaryWorldGuard.PET_CARRY_DENIED);
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "抱っこできるペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, "非表示中のペットは抱っこできません（一覧に戻してから実行してください）");
        }
        Entity pet = Bukkit.getEntity(petId);
        if (pet == null || !pet.isValid() || pet.isDead() || !isNear(owner, pet)) {
            return new ActionResult(false, "ペットが近くにいません（24m以内／呼び寄せ後に実行してください）");
        }
        if (owner.getPassengers().contains(pet)) {
            owner.removePassenger(pet);
            if (pet instanceof Wolf wolf) {
                visualService.syncWolfFromStore(wolf);
            }
            visualService.notifyBackAccessoryChanged(owner.getWorld());
            return new ActionResult(true, record.name() + " を下ろしました");
        }
        if (visualService.isInBackpack(pet) || visualService.backpackPetOf(owner.getUniqueId()) != null) {
            visualService.stopBackpack(owner);
            if (visualService.isInBackpack(pet)) {
                visualService.stopBackpackByPet(petId, pet);
            }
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
        if (pet instanceof Wolf wolf) {
            visualService.removeWolfDisplay(wolf.getUniqueId());
        } else if (pet instanceof Axolotl axolotl) {
            axolotl.setPlayingDead(false);
            axolotl.setRemainingAir(axolotl.getMaximumAir());
        } else if (pet instanceof LivingEntity living && living.getType() == EntityType.TROPICAL_FISH) {
            living.setRemainingAir(living.getMaximumAir());
        }
        if (pet.getFireTicks() > 0) {
            pet.setFireTicks(0);
        }
        playCarryCuddleFx(owner, pet.getType());
        visualService.notifyBackAccessoryChanged(owner.getWorld());
        return new ActionResult(true, record.name() + " を抱っこしました（Shift+F で下ろす）");
    }

    public ActionResult backpackPet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (BoundaryWorldGuard.isBoundaryBlocked(owner)) {
            return new ActionResult(false, BoundaryWorldGuard.PET_BACKPACK_DENIED);
        }
        if (!settings.backpackEnabled()) {
            return new ActionResult(false, "ペットリュック機能は現在無効です");
        }
        PetRecord record = ownedRecord(owner.getUniqueId(), petId);
        if (record == null || record.inSoul()) {
            return new ActionResult(false, "リュックに載せられるペットが見つかりません");
        }
        if (record.archived()) {
            return new ActionResult(false, "非表示中のペットはリュックに載せられません（一覧に戻してから実行してください）");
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
        boolean removedPassenger = false;
        if (!owner.getPassengers().isEmpty()) {
            for (Entity passenger : List.copyOf(owner.getPassengers())) {
                owner.removePassenger(passenger);
                if (passenger instanceof Wolf wolf) {
                    visualService.syncWolfFromStore(wolf);
                }
                any = true;
                removedPassenger = true;
            }
        }
        if (visualService.stopBackpack(owner)) {
            any = true;
        }
        if (!any) {
            return new ActionResult(false, "抱っこ・リュック中のペットはいません");
        }
        if (removedPassenger) {
            visualService.notifyBackAccessoryChanged(owner.getWorld());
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
        int gainedXp = applyTreatEffect(owner, living, record);
        return new ActionResult(
                true,
                record.name() + " におやつを与えた！（絆XP +" + gainedXp + " / 現在 Lv." + record.bondLevel() + "）");
    }

    public ActionResult revivePet(Player owner, UUID petId) {
        if (owner == null || petId == null) {
            return new ActionResult(false, "ペットが見つかりません");
        }
        if (BoundaryWorldGuard.isBoundaryBlocked(owner)) {
            return new ActionResult(false, BoundaryWorldGuard.PET_REVIVE_DENIED);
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
        record.setArchived(false);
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
            clearPetRuntimeTimers(petId);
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
        clearPetRuntimeTimers(petId);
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
        if (BoundaryWorldGuard.isBoundaryBlocked(player)) {
            return;
        }
        boolean remounted = false;
        for (LivingEntity pet : carried) {
            if (pet != null && pet.isValid() && !pet.isDead() && player.getWorld().equals(pet.getWorld())) {
                if (player.addPassenger(pet)) {
                    remounted = true;
                }
            }
        }
        if (remounted) {
            visualService.notifyBackAccessoryChanged(player.getWorld());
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
        if (BoundaryWorldGuard.isBoundaryBlockedForWorld(player, to.getWorld().getName())) {
            UUID backpackId = visualService.backpackPetOf(player.getUniqueId());
            if (backpackId != null) {
                visualService.releaseBackpackForBoundary(backpackId);
            }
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
        if (!moved.isEmpty()) {
            if (from != null && from.getWorld() != null && !from.getWorld().equals(to.getWorld())) {
                visualService.notifyBackAccessoryChanged(from.getWorld());
            }
            visualService.notifyBackAccessoryChanged(to.getWorld());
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

        if (clicked instanceof LivingEntity clickedLiving
                && !player.isSneaking()
                && (hand == null || hand.isEmpty())
                && PettableAnimals.isSupportedAnimal(clickedLiving.getType())) {
            if (isPettingSitSuppressed(player.getUniqueId())) {
                event.setCancelled(true);
                return;
            }
            if (!isOwnedContractPet(clickedLiving, player.getUniqueId())) {
                // Non-Companion vanilla fallback: gentle double-tap on non-rideable animals only (never breaks vanilla mounting)
                boolean hasEmoteChannel =
                        player.getListeningPluginChannels().contains(PetEmoteWireCodec.EMOTE_S2C_CHANNEL);
                if (!hasEmoteChannel
                        && !PettableAnimals.isRideableMount(clickedLiving.getType())
                        && canPetWildOrMount(clickedLiving, player.getUniqueId())) {
                    long now = System.currentTimeMillis();
                    UUID lastPet = vanillaPetTapLastPet.get(player.getUniqueId());
                    long lastAt = vanillaPetTapLastAt.getOrDefault(player.getUniqueId(), 0L);
                    if (clickedLiving.getUniqueId().equals(lastPet) && (now - lastAt) <= 850L) {
                        vanillaPetTapLastAt.remove(player.getUniqueId());
                        vanillaPetTapLastPet.remove(player.getUniqueId());
                        ActionResult res = performWildOrMountPetting(player, clickedLiving, false, true);
                        if (res.success()) {
                            player.sendActionBar(PetGearTexts.plain(res.message(), NamedTextColor.LIGHT_PURPLE));
                        }
                    } else {
                        vanillaPetTapLastAt.put(player.getUniqueId(), now);
                        vanillaPetTapLastPet.put(player.getUniqueId(), clickedLiving.getUniqueId());
                    }
                }
                return;
            }
        }
        if (!isOwnedBy(clicked, player.getUniqueId()) || !(clicked instanceof LivingEntity living)) {
            return;
        }
        PetRecord record = ensureRegistered(living, player.getUniqueId());
        if (record == null) {
            return;
        }
        // Bare-hand non-sneak interaction: suppress sit during Companion hold-petting, or vanilla rapid double-tap fallback
        if (!player.isSneaking() && (hand == null || hand.isEmpty())) {
            if (isPettingSitSuppressed(player.getUniqueId())) {
                event.setCancelled(true);
                return;
            }
            boolean hasEmoteChannel = player.getListeningPluginChannels().contains(PetEmoteWireCodec.EMOTE_S2C_CHANNEL);
            if (!hasEmoteChannel && player.hasPermission("fugu.pet.use")) {
                long now = System.currentTimeMillis();
                UUID lastPet = vanillaPetTapLastPet.get(player.getUniqueId());
                long lastAt = vanillaPetTapLastAt.getOrDefault(player.getUniqueId(), 0L);
                if (living.getUniqueId().equals(lastPet) && (now - lastAt) <= 850L) {
                    vanillaPetTapLastAt.remove(player.getUniqueId());
                    vanillaPetTapLastPet.remove(player.getUniqueId());
                    // Let the 2nd click naturally restore vanilla sit state while triggering petting reward
                    ActionResult res = performPetting(player, living.getUniqueId(), false, true);
                    player.sendMessage(PetGearTexts.plain(res.message(), NamedTextColor.LIGHT_PURPLE));
                } else {
                    vanillaPetTapLastAt.put(player.getUniqueId(), now);
                    vanillaPetTapLastPet.put(player.getUniqueId(), living.getUniqueId());
                }
            }
            return;
        }
        // Treat feeding: non-sneak right click holding matching treat material
        if (!player.isSneaking() && hand != null && !hand.isEmpty()
                && PetSpecies.isTreatMaterial(clicked.getType(), hand.getType())) {
            event.setCancelled(true);
            int rem = remainingTreatCooldownSec(record);
            if (rem <= 0) {
                consumeTreatInHand(player, hand);
                int gainedXp = applyTreatEffect(player, living, record);
                player.sendMessage(PetGearTexts.plain(
                        record.name() + " におやつをあげた！（絆XP +" + gainedXp + " / Lv." + record.bondLevel() + "）",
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
        long now = System.currentTimeMillis();
        double dmg = event.getDamage();
        int bondLevel = record.bondLevel();
        int baseBondLv = Math.min(settings.bondMaxLevel(), bondLevel);
        int rank = PetRpgMath.passiveRank(bondLevel);
        PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(now);
        // 1. Bond + Awakening/Personality/Build/Accessory/Happy ATK multiplier
        double bondAtk = PetRpgMath.bondAtkMultiplier(baseBondLv, settings.bondMaxLevel(), settings.bondMaxAtkBonus());
        double totalAtkMult = bondAtk + (bonuses.atkPct() / 100.0d);
        if (totalAtkMult > 0.0d) {
            dmg *= (1.0d + totalAtkMult);
        }
        // Execute bonus (STR_T3_A) when victim is <= 50% HP
        if (bonuses.executePct() > 0 && event.getEntity() instanceof LivingEntity victimLiving) {
            double victimMax = maxHealthOf(victimLiving);
            if (victimLiving.getHealth() <= victimMax * 0.50d) {
                dmg *= (1.0d + bonuses.executePct() / 100.0d);
            }
        }
        // 2. Species offensive passives (scaled by passiveScaleMult from Happy / Build / Accessory)
        double pScale = bonuses.passiveScaleMult();
        if (pet.getType() == EntityType.WOLF && rank >= 1) {
            int allies = countNearbyAlliedWolves(pet, ownerId, 10.0d);
            double pack = PetRpgMath.wolfPackMultiplier(rank, allies) * pScale;
            if (pack > 0.0d) {
                dmg *= (1.0d + pack);
            }
            double bleedChance = Math.min(0.95d, PetRpgMath.wolfBleedChance(rank) * pScale);
            if (event.getEntity() instanceof LivingEntity victim
                    && ThreadLocalRandom.current().nextDouble() < bleedChance) {
                scheduleBleed(
                        pet,
                        victim,
                        PetRpgMath.wolfBleedDamagePerSec(rank) * pScale,
                        PetRpgMath.wolfBleedDurationSeconds());
            }
        } else if (pet.getType() == EntityType.FOX && rank >= 1) {
            if (ThreadLocalRandom.current().nextDouble() < Math.min(0.95d, PetRpgMath.foxCritChance(rank) * pScale)) {
                dmg *= (PetRpgMath.foxCritMultiplier() + bonuses.critMultiplierBonus());
                pet.getWorld().spawnParticle(Particle.CRIT, event.getEntity().getLocation().add(0, 0.8, 0), 8, 0.25, 0.25, 0.25, 0.05);
            }
        } else if (pet.getType() == EntityType.AXOLOTL && rank >= 1 && isInWaterOrRain(pet)) {
            dmg *= (1.0d + PetRpgMath.axolotlWaterAtkBonus(rank) * pScale);
        }
        // 3. Combined weapon affix + build/personality/accessory crit
        int weaponCritPct = 0;
        if (gearSettings.enabled() && PetSpecies.canHoldWeapon(pet.getType())) {
            ItemStack weapon = gearStore.readWeapon(pet);
            weaponCritPct = PetAffixBody.critPercent(PetGearItems.affixBody(weapon));
        }
        int combinedCritPct = Math.min(90, weaponCritPct + bonuses.critChancePct());
        if (combinedCritPct > 0 && PetGearCombat.affixCritProcs(combinedCritPct, ThreadLocalRandom.current().nextDouble())) {
            dmg = PetGearCombat.applyAffixCrit(dmg, PetGearCombat.AFFIX_CRIT_MULTIPLIER + bonuses.critMultiplierBonus());
            pet.getWorld().spawnParticle(Particle.ENCHANTED_HIT, event.getEntity().getLocation().add(0, 0.9, 0), 10, 0.25, 0.25, 0.25, 0.1);
        }
        event.setDamage(dmg);
        // 4. Lifesteal (STR_T2_A)
        if (bonuses.lifestealPct() > 0 && dmg > 0.0d) {
            healEntity(pet, dmg * (bonuses.lifestealPct() / 100.0d) * bonuses.healScaleMult());
        }
        lastPetDamager.put(event.getEntity().getUniqueId(), pet.getUniqueId());
        lastPetDamagedAt.put(event.getEntity().getUniqueId(), now);
        grantBondXp(ownerId, pet, record, 10);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBackpackPetDamage(EntityDamageEvent event) {
        Entity victim = event.getEntity();
        if (visualService.isInBackpack(victim)) {
            event.setCancelled(true);
            return;
        }
        if (victim instanceof LivingEntity living
                && living.getVehicle() instanceof Player owner
                && isOwnedContractPet(living, owner.getUniqueId())) {
            EntityDamageEvent.DamageCause cause = event.getCause();
            if (cause != EntityDamageEvent.DamageCause.VOID
                    && cause != EntityDamageEvent.DamageCause.KILL
                    && cause != EntityDamageEvent.DamageCause.SUICIDE) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDamaged(EntityDamageEvent event) {
        if (!settings.enabled()) {
            return;
        }
        Entity victim = event.getEntity();
        // Owner hurt -> Cat alert aura, Axolotl combat regen, and Guardian/Support owner damage reduction
        if (victim instanceof Player player) {
            triggerOwnerHurtPassives(player, event);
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
        long now = System.currentTimeMillis();
        int rank = PetRpgMath.passiveRank(record.bondLevel());
        PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(now);
        boolean fatalBypass =
                event.getCause() == EntityDamageEvent.DamageCause.VOID
                        || event.getCause() == EntityDamageEvent.DamageCause.KILL
                        || event.getCause() == EntityDamageEvent.DamageCause.SUICIDE;
        if (!fatalBypass) {
            double dodgeChance = bonuses.dodgeChancePct() / 100.0d;
            if (pet.getType() == EntityType.FOX && rank > 0) {
                dodgeChance = Math.min(0.65d, dodgeChance + PetRpgMath.foxDodgeChance(rank) * bonuses.passiveScaleMult());
            }
            if (dodgeChance > 0.0d && ThreadLocalRandom.current().nextDouble() < dodgeChance) {
                event.setCancelled(true);
                pet.getWorld().spawnParticle(Particle.CLOUD, pet.getLocation().add(0, 0.5, 0), 6, 0.2, 0.2, 0.2, 0.02);
                return;
            }
        }
        if (!PetGearCombat.affixDefenseExcluded(event.getCause())) {
            double totalDr = bonuses.damageReductionPct() / 100.0d;
            if (bonuses.lowHpDamageReductionPct() > 0 && pet.getHealth() <= maxHealthOf(pet) * 0.30d) {
                totalDr += bonuses.lowHpDamageReductionPct() / 100.0d;
            }
            if (pet.getType() == EntityType.AXOLOTL && rank > 0 && isInWaterOrRain(pet)) {
                totalDr += PetRpgMath.axolotlWaterDamageReduction(rank) * bonuses.passiveScaleMult();
            }
            if (totalDr > 0.0d) {
                double capped = Math.min(0.65d, totalDr);
                event.setDamage(Math.max(0.0d, event.getDamage() * (1.0d - capped)));
            }
        }
        // Guardian Thorns reflect (GRD_T2_B)
        if (bonuses.thornsPct() > 0
                && event instanceof EntityDamageByEntityEvent byEntity
                && byEntity.getDamager() instanceof LivingEntity attacker
                && !attacker.getUniqueId().equals(pet.getUniqueId())
                && !isAlliedEntity(ownerId, attacker)
                && !activeBleedTick.contains(pet.getUniqueId())
                && !activeBleedTick.contains(attacker.getUniqueId())) {
            double reflect = Math.min(12.0d, event.getDamage() * (bonuses.thornsPct() / 100.0d));
            if (reflect >= 0.5d) {
                UUID attId = attacker.getUniqueId();
                activeBleedTick.add(attId);
                try {
                    attacker.damage(reflect, pet);
                } finally {
                    activeBleedTick.remove(attId);
                }
            }
        }
        // Guardian Undying fatal save (GRD_T4_B, 120s CD)
        if (!fatalBypass && bonuses.hasUndying() && event.getFinalDamage() >= pet.getHealth()) {
            long cdUntil = undyingCooldownUntil.getOrDefault(pet.getUniqueId(), 0L);
            if (now >= cdUntil) {
                undyingCooldownUntil.put(pet.getUniqueId(), now + PetBuildCatalog.UNDYING_COOLDOWN_MS);
                event.setCancelled(true);
                double savedHp = Math.max(2.0d, maxHealthOf(pet) * 0.25d);
                pet.setHealth(Math.min(maxHealthOf(pet), savedHp));
                pet.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, pet.getLocation().add(0, 0.7, 0), 16, 0.35, 0.35, 0.35, 0.08);
                pet.getWorld().playSound(pet.getLocation(), Sound.ITEM_TOTEM_USE, 0.55f, 1.4f);
            }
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
        if (visualService.isCarriedByPlayer(pet)) {
            World carryWorld = pet.getWorld();
            pet.leaveVehicle();
            visualService.notifyBackAccessoryChanged(carryWorld);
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
        record.setArchived(false);
        record.setSitting(false);
        record.setBackpack(false);
        record.setDiedAtMs(System.currentTimeMillis());
        clearPetRuntimeTimers(petId);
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
        lastPettingFxAt.remove(id);
        animalPetCooldownUntil.remove(id);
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
        if (visualService.isCarriedByPlayer(entity)) {
            World carryWorld = entity.getWorld();
            entity.leaveVehicle();
            visualService.notifyBackAccessoryChanged(carryWorld);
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
        if (player == null || to == null || to.getWorld() == null) {
            return;
        }
        if (BoundaryWorldGuard.isBoundaryBlockedForWorld(player, to.getWorld().getName())) {
            UUID backpackId = visualService.backpackPetOf(player.getUniqueId());
            if (backpackId != null) {
                visualService.releaseBackpackForBoundary(backpackId);
            }
            detachCarriedPetsForTeleport(player);
            return;
        }
        if (visualService.backpackPetOf(player.getUniqueId()) != null) {
            visualService.teleportBackpackOnPlayerMove(player, to);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (player == null || !BoundaryWorldGuard.isBoundaryBlocked(player)) {
            return;
        }
        UUID backpackId = visualService.backpackPetOf(player.getUniqueId());
        if (backpackId != null) {
            visualService.releaseBackpackForBoundary(backpackId);
        }
        detachCarriedPetsForTeleport(player);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDismount(EntityDismountEvent event) {
        if (!(event.getDismounted() instanceof Player player)) {
            return;
        }
        Entity passenger = event.getEntity();
        if (!PetSpecies.isSupportedPet(passenger.getType())) {
            return;
        }
        World world = player.getWorld();
        World passengerWorld = passenger.getWorld();
        UUID passengerId = passenger.getUniqueId();
        PluginTasks.runLater(plugin, () -> {
            Entity live = Bukkit.getEntity(passengerId);
            if (live instanceof Wolf wolf && wolf.isValid() && !wolf.isDead()) {
                visualService.syncWolfFromStore(wolf);
            }
            visualService.notifyBackAccessoryChanged(world);
            if (passengerWorld != null && !passengerWorld.equals(world)) {
                visualService.notifyBackAccessoryChanged(passengerWorld);
            }
        }, 1L);
    }

    private void playCarryCuddleFx(Player owner, EntityType species) {
        if (owner == null || !owner.isOnline() || owner.getWorld() == null) {
            return;
        }
        World world = owner.getWorld();
        Location chest = owner.getLocation().add(0.0, 1.18, 0.0);
        Location halo = owner.getLocation().add(0.0, 2.28, 0.0);
        Sound sound = switch (species) {
            case WOLF -> Sound.ENTITY_WOLF_AMBIENT;
            case CAT -> Sound.ENTITY_CAT_PURR;
            case FOX -> Sound.ENTITY_FOX_AMBIENT;
            case PARROT -> Sound.ENTITY_PARROT_AMBIENT;
            case ALLAY -> Sound.ENTITY_ALLAY_AMBIENT_WITHOUT_ITEM;
            case AXOLOTL -> Sound.ENTITY_AXOLOTL_IDLE_WATER;
            case TROPICAL_FISH -> Sound.ENTITY_FISH_SWIM;
            default -> Sound.ENTITY_EXPERIENCE_ORB_PICKUP;
        };
        world.playSound(chest, sound, 0.55f, 1.20f);
        world.spawnParticle(Particle.HEART, halo, 3, 0.24, 0.08, 0.16, 0.01);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        boolean changed = visualService.stopBackpack(player);
        if (!player.getPassengers().isEmpty()) {
            for (Entity passenger : List.copyOf(player.getPassengers())) {
                if (PetSpecies.isSupportedPet(passenger.getType())) {
                    player.removePassenger(passenger);
                    changed = true;
                }
            }
            visualService.notifyBackAccessoryChanged(player.getWorld());
        }
        if (changed) {
            registryStore.saveAsync();
            notifyOwnerUpdated(player.getUniqueId());
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID pid = player.getUniqueId();
        pettingSitSuppressUntil.remove(pid);
        vanillaPetTapLastAt.remove(pid);
        vanillaPetTapLastPet.remove(pid);
        boolean changed = visualService.stopBackpack(player);
        if (!player.getPassengers().isEmpty()) {
            for (Entity passenger : List.copyOf(player.getPassengers())) {
                if (PetSpecies.isSupportedPet(passenger.getType())) {
                    player.removePassenger(passenger);
                }
            }
            visualService.notifyBackAccessoryChanged(player.getWorld());
        }
        if (changed) {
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

    /**
     * Pure boundary decision for periodic pet benefits: support effects and species passives
     * never apply when either side is in a protected world (unknown worlds fail closed).
     */
    static boolean isPassiveSuppressed(String ownerWorldName, String petWorldName) {
        return BoundaryWorldGuard.isProtectedWorldName(ownerWorldName)
                || BoundaryWorldGuard.isProtectedWorldName(petWorldName);
    }

    private void runPeriodicSpeciesPassive(Player owner, LivingEntity pet, PetRecord record, long now) {
        if (pet instanceof Axolotl axolotl) {
            // Axolotl dehydration protection on land (always active even when archived)
            axolotl.setRemainingAir(axolotl.getMaximumAir());
        } else if (pet instanceof TropicalFish fish) {
            fish.setRemainingAir(fish.getMaximumAir());
        }
        if (record.archived()) {
            // Archived pets stay safely in the world without bypassing active 12-pet aura/passive cap
            return;
        }
        String petWorldName = pet.getWorld() == null ? null : pet.getWorld().getName();
        if (BoundaryWorldGuard.isBoundaryBlocked(owner)
                || isPassiveSuppressed(BoundaryWorldGuard.worldNameOf(owner), petWorldName)) {
            return;
        }
        PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(now);
        boolean happy = record.isHappy(now);
        // Happy buff & GRD_T3_B self-regen + tiny overhead hearts (every 3s)
        if (happy || bonuses.hasSelfRegenBoost()) {
            long lastRegen = happyRegenLastAt.getOrDefault(pet.getUniqueId(), 0L);
            if (now - lastRegen >= 3_000L) {
                happyRegenLastAt.put(pet.getUniqueId(), now);
                double healAmt = ((happy ? (PetBuildCatalog.HAPPY_BASE_REGEN_HP_PER_TICK_CYCLE + bonuses.happyRegenBonusHp()) : 0.0d)
                        + (bonuses.hasSelfRegenBoost() ? 1.0d : 0.0d)) * bonuses.healScaleMult();
                if (healAmt > 0.0d) {
                    healEntity(pet, healAmt);
                }
                if (happy && !visualService.isInBackpack(pet)) {
                    pet.getWorld().spawnParticle(
                            Particle.HEART,
                            pet.getLocation().add(0, pet.getHeight() + 0.35d, 0),
                            1,
                            0.18,
                            0.12,
                            0.18,
                            0.01);
                }
            }
        }
        // ★5 Star Aura sparkles (every 1.5s)
        if (record.awakeningStars() >= PetBuildCatalog.MAX_AWAKENING_STARS && !visualService.isInBackpack(pet)) {
            long lastAura = starAuraLastAt.getOrDefault(pet.getUniqueId(), 0L);
            if (now - lastAura >= 1_500L) {
                starAuraLastAt.put(pet.getUniqueId(), now);
                pet.getWorld().spawnParticle(
                        Particle.END_ROD,
                        pet.getLocation().add(0, pet.getHeight() * 0.7d, 0),
                        3,
                        0.32,
                        0.28,
                        0.32,
                        0.01);
            }
        }
        // Support Build periodic effects (work for all 7 species even before species rank)
        if (!record.archived() && owner.getWorld().equals(pet.getWorld())) {
            double supportRadius = 12.0d + bonuses.rangeBonusBlocks();
            double supportRadiusSq = supportRadius * supportRadius;
            if (owner.getLocation().distanceSquared(pet.getLocation()) <= supportRadiusSq) {
                if (bonuses.hasSupportTailwind()) {
                    owner.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 40, 0, true, false, true));
                }
                if (bonuses.hasSupportPulseHeal()) {
                    long last = supportPulseLastAt.getOrDefault(pet.getUniqueId(), 0L);
                    if (now - last >= 10_000L) {
                        supportPulseLastAt.put(pet.getUniqueId(), now);
                        applyParrotHeal(owner, pet, 2.5d * bonuses.healScaleMult(), supportRadius);
                    }
                }
                if (bonuses.hasSupportSanctuary() && !owner.isDead()) {
                    long last = supportSanctuaryLastAt.getOrDefault(pet.getUniqueId(), 0L);
                    if (now - last >= 12_000L) {
                        supportSanctuaryLastAt.put(pet.getUniqueId(), now);
                        applyAllayAbsorption(owner, 2.0d * bonuses.healScaleMult());
                    }
                }
            }
        }
        int rank = PetRpgMath.passiveRank(record.bondLevel());
        if (rank <= 0) {
            return;
        }
        double pScale = bonuses.passiveScaleMult();
        double hScale = bonuses.healScaleMult();
        switch (pet.getType()) {
            case PARROT -> {
                long last = parrotLastHealAt.getOrDefault(pet.getUniqueId(), 0L);
                if (now - last >= PetRpgMath.parrotHealIntervalMs()) {
                    parrotLastHealAt.put(pet.getUniqueId(), now);
                    applyParrotHeal(
                            owner,
                            pet,
                            PetRpgMath.parrotHealAmount(rank) * pScale * hScale,
                            PetRpgMath.parrotHealRadius() + bonuses.rangeBonusBlocks());
                }
            }
            case ALLAY -> {
                if (!(pet instanceof Sittable s && s.isSitting()) && pet.getVehicle() == null) {
                    collectDropsForOwner(owner, pet, PetRpgMath.allayMagnetRadius(rank) + bonuses.rangeBonusBlocks());
                }
                long last = allayLastAbsorbAt.getOrDefault(pet.getUniqueId(), 0L);
                if (now - last >= PetRpgMath.allayAbsorptionIntervalMs()) {
                    allayLastAbsorbAt.put(pet.getUniqueId(), now);
                    double cap = PetRpgMath.allayAbsorptionHp(rank) * pScale * hScale;
                    double rad = 16.0d + bonuses.rangeBonusBlocks();
                    if (cap > 0.0d
                            && !owner.isDead()
                            && owner.getWorld().equals(pet.getWorld())
                            && owner.getLocation().distanceSquared(pet.getLocation()) <= rad * rad) {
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
                double radius = PetRpgMath.tropicalFishHealRadius() + bonuses.rangeBonusBlocks();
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
                        healEntity(owner, PetRpgMath.tropicalFishHealAmount(rank) * pScale * hScale);
                    }
                }
            }
            default -> {}
        }
    }

    private void triggerOwnerHurtPassives(Player owner, EntityDamageEvent event) {
        long now = System.currentTimeMillis();
        int bestOwnerDrPct = 0;
        for (PetRecord record : registryStore.petsOf(owner.getUniqueId())) {
            if (record.inSoul() || record.archived()) {
                continue;
            }
            Entity entity = Bukkit.getEntity(record.petId());
            if (!(entity instanceof LivingEntity pet) || !pet.isValid() || pet.isDead()) {
                continue;
            }
            if (!pet.getWorld().equals(owner.getWorld())) {
                continue;
            }
            double distSq = pet.getLocation().distanceSquared(owner.getLocation());
            if (distSq <= 144.0d) {
                PetBuildCatalog.EffectiveBonuses b = record.effectiveBonuses(now);
                bestOwnerDrPct = Math.max(bestOwnerDrPct, b.ownerDamageReductionPct());
            }
            int rank = PetRpgMath.passiveRank(record.bondLevel());
            if (rank <= 0 || distSq > 256.0d) {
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
        if (bestOwnerDrPct > 0 && event != null && !PetGearCombat.affixDefenseExcluded(event.getCause())) {
            double capped = Math.min(0.25d, bestOwnerDrPct / 100.0d);
            event.setDamage(Math.max(0.0d, event.getDamage() * (1.0d - capped)));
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
                    PetBuildCatalog.EffectiveBonuses killBonuses = rec.effectiveBonuses(System.currentTimeMillis());
                    if (killBonuses.hasKillHeal()) {
                        double killHeal = 3.0d * killBonuses.healScaleMult();
                        healEntity(pet, killHeal);
                        Player ownerP = Bukkit.getPlayer(ownerId);
                        if (ownerP != null && ownerP.isOnline() && ownerP.getWorld().equals(pet.getWorld())
                                && ownerP.getLocation().distanceSquared(pet.getLocation()) <= 256.0d) {
                            healEntity(ownerP, killHeal);
                        }
                    }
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
            long now = System.currentTimeMillis();
            double bestXpBonus = 0.0d;
            double bestDropLuck = 0.0d;
            for (PetRecord record : registryStore.petsOf(killerPlayer.getUniqueId())) {
                if (record.inSoul() || record.archived()) {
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
                PetBuildCatalog.EffectiveBonuses b = record.effectiveBonuses(now);
                double xpBonus = b.killXpBonusPct() / 100.0d;
                double luckBonus = b.dropLuckBonusPct() / 100.0d;
                if (pet.getType() == EntityType.CAT) {
                    int rank = PetRpgMath.passiveRank(record.bondLevel());
                    if (rank >= 1) {
                        xpBonus += PetRpgMath.catXpBonus(rank) * b.passiveScaleMult();
                        luckBonus += PetRpgMath.catDropLuckChance(rank) * b.passiveScaleMult();
                    }
                }
                bestXpBonus = Math.max(bestXpBonus, xpBonus);
                bestDropLuck = Math.max(bestDropLuck, luckBonus);
            }
            if (bestXpBonus > 0.0d && event.getDroppedExp() > 0) {
                int boosted = (int) Math.round(event.getDroppedExp() * (1.0d + Math.min(1.5d, bestXpBonus)));
                event.setDroppedExp(Math.max(event.getDroppedExp(), boosted));
            }
            if (bestDropLuck > 0.0d && !event.getDrops().isEmpty()
                    && ThreadLocalRandom.current().nextDouble() < Math.min(0.65d, bestDropLuck)) {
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
        if (registryStore.activeRegisteredCount(player.getUniqueId()) >= settings.maxPetsPerPlayer()) {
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

    private int applyTreatEffect(Player owner, LivingEntity living, PetRecord record) {
        record.setLastTreatAtMs(System.currentTimeMillis());
        double maxHp = maxHealthOf(living);
        living.setHealth(Math.min(maxHp, living.getHealth() + maxHp * 0.30d));
        int gainedXp = grantBondXp(owner.getUniqueId(), living, record, 25);
        living.getWorld().spawnParticle(Particle.HEART, living.getLocation().add(0, 0.7, 0), 6, 0.25, 0.25, 0.25, 0.05);
        living.getWorld().playSound(living.getLocation(), Sound.ENTITY_GENERIC_EAT, 0.8f, 1.2f);
        return gainedXp;
    }

    private void clearPetRuntimeTimers(UUID petId) {
        if (petId == null) {
            return;
        }
        catAlertCooldownUntil.remove(petId);
        axolotlRegenCooldownUntil.remove(petId);
        parrotLastHealAt.remove(petId);
        allayLastAbsorbAt.remove(petId);
        tropicalFishLastHealAt.remove(petId);
        supportPulseLastAt.remove(petId);
        supportSanctuaryLastAt.remove(petId);
        happyRegenLastAt.remove(petId);
        starAuraLastAt.remove(petId);
        undyingCooldownUntil.remove(petId);
        lastPettingFxAt.remove(petId);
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

    private int grantBondXp(UUID ownerId, LivingEntity pet, PetRecord record, int xp) {
        if (record == null || xp <= 0) {
            return 0;
        }
        PetBuildCatalog.EffectiveBonuses bonuses = record.effectiveBonuses(System.currentTimeMillis());
        int adjustedXp = Math.max(1, (int) Math.round(xp * bonuses.bondXpMult()));
        int effectiveMaxLv = record.effectiveMaxLevel(settings.bondMaxLevel());
        PetRpgMath.BondProgress next =
                PetBuildCatalog.addAwakenedBondXp(record.bondLevel(), record.bondXp(), adjustedXp, effectiveMaxLv);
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
        return adjustedXp;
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

    private void applyParrotHeal(Player owner, LivingEntity parrot, double amount, double radius) {
        if (amount <= 0.0d || radius <= 0.0d) {
            return;
        }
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

    /**
     * Raid settlement/self-drop PDC keys that must never be auto-collected: collecting them
     * directly would bypass the raid pickup guard that stamps or rejects the drop.
     */
    private static final Set<String> AUTO_COLLECT_BLOCKED_PDC_KEYS =
            Set.of(
                    "fugu_raid:raid_loot",
                    "fugu_raid:raid_run_id",
                    "fugu_raid:raid_drop_owner",
                    "fugu_raid:raid_drop_run_id");

    /**
     * Pure auto-collect decision (B-257 / G5-M18-03). Null key sets mean "ownership/protection
     * could not be confirmed" and fail closed; an empty set means a plain vanilla drop.
     */
    static boolean isAutoCollectAllowed(
            String worldName,
            UUID ownerId,
            UUID itemOwnerId,
            UUID itemThrowerId,
            boolean canPlayerPickup,
            int pickupDelay,
            Set<String> stackPdcKeys,
            Set<String> entityPdcKeys) {
        if (ownerId == null || BoundaryWorldGuard.isProtectedWorldName(worldName)) {
            return false;
        }
        if (!canPlayerPickup || pickupDelay > 15) {
            return false;
        }
        if (itemOwnerId != null && !ownerId.equals(itemOwnerId)) {
            return false;
        }
        if (itemThrowerId != null && !ownerId.equals(itemThrowerId)) {
            return false;
        }
        if (stackPdcKeys == null || entityPdcKeys == null) {
            return false;
        }
        for (String key : stackPdcKeys) {
            if (AUTO_COLLECT_BLOCKED_PDC_KEYS.contains(key)) {
                return false;
            }
        }
        for (String key : entityPdcKeys) {
            if (AUTO_COLLECT_BLOCKED_PDC_KEYS.contains(key)) {
                return false;
            }
        }
        return true;
    }

    private static Set<String> pdcKeyStrings(org.bukkit.persistence.PersistentDataContainer pdc) {
        if (pdc == null) {
            return null;
        }
        try {
            Set<String> keys = new HashSet<>();
            for (NamespacedKey key : pdc.getKeys()) {
                if (key != null) {
                    keys.add(key.toString());
                }
            }
            return keys;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private void collectDropsForOwner(Player owner, LivingEntity allay, double radius) {
        if (owner == null
                || allay == null
                || radius <= 0.0d
                || owner.isDead()
                || owner.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        if (BoundaryWorldGuard.isBoundaryBlocked(owner)) {
            return;
        }
        String ownerWorld = BoundaryWorldGuard.worldNameOf(owner);
        String allayWorld = allay.getWorld() == null ? null : allay.getWorld().getName();
        if (ownerWorld == null || !ownerWorld.equals(allayWorld)) {
            return;
        }
        if (owner.getLocation().distanceSquared(allay.getLocation()) > 1024.0d) {
            return;
        }
        for (Entity entity : allay.getWorld().getNearbyEntities(allay.getLocation(), radius, radius, radius)) {
            if (!(entity instanceof Item item) || !item.isValid() || item.isDead()) {
                continue;
            }
            ItemStack stack = item.getItemStack();
            if (stack == null || stack.isEmpty() || PetGearFox.isVisual(stack, keys.visual)) {
                continue;
            }
            Set<String> stackPdcKeys =
                    stack.hasItemMeta()
                            ? pdcKeyStrings(
                                    stack.getItemMeta() == null
                                            ? null
                                            : stack.getItemMeta().getPersistentDataContainer())
                            : Set.of();
            Set<String> entityPdcKeys = pdcKeyStrings(item.getPersistentDataContainer());
            if (!isAutoCollectAllowed(
                    ownerWorld,
                    owner.getUniqueId(),
                    item.getOwner(),
                    item.getThrower(),
                    item.canPlayerPickup(),
                    item.getPickupDelay(),
                    stackPdcKeys,
                    entityPdcKeys)) {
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
        removeModifier(pet, Attribute.MAX_HEALTH, keys.buildHealthMod);
        removeModifier(pet, Attribute.MOVEMENT_SPEED, keys.bondSpeedMod);
        removeModifier(pet, Attribute.MOVEMENT_SPEED, keys.buildSpeedMod);
        removeModifier(pet, Attribute.KNOCKBACK_RESISTANCE, keys.affixKbMod);
        removeModifier(pet, Attribute.KNOCKBACK_RESISTANCE, keys.buildKbMod);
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
