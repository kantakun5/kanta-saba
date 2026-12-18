package dev.fugu.raid;

import dev.fugu.raid.RaidGimmickService.BlockPos;
import dev.fugu.raid.RaidMobService.SafeZoneBox;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;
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
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.entity.AbstractSkeleton;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.PiglinAbstract;
import org.bukkit.entity.PiglinBrute;
import org.bukkit.entity.Player;
import org.bukkit.entity.WanderingTrader;
import org.bukkit.entity.WitherSkeleton;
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
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * Manages B-173 cross-tier dungeon encounter events: Wandering Peddler barter NPC, Cursed Golden
 * Chest (65% Jackpot / 35% Mimic miniboss), and Threat>=60% Abyss Hunter miniboss.
 */
public final class RaidEncounterService implements Listener {
    public static final String ENCOUNTER_ENTITY_TAG = "fugu_raid_encounter";
    public static final String ENCOUNTER_PEDDLER_TAG = "fugu_raid_peddler";
    public static final String ENCOUNTER_MINIBOSS_TAG = "fugu_raid_miniboss";
    public static final NamespacedKey ENCOUNTER_KIND_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:encounter_kind"));
    public static final NamespacedKey MOB_RUN_ID_KEY = RaidMobService.MOB_RUN_ID_KEY;
    public static final NamespacedKey MOB_HP_SCALE_KEY = RaidMobService.MOB_HP_SCALE_KEY;

    public static final String KIND_PEDDLER = "peddler";
    public static final String KIND_MIMIC = "mimic";
    public static final String KIND_ABYSS_HUNTER = "abyss_hunter";
    public static final int MIMIC_CHANCE_PERCENT = 35;
    public static final int ABYSS_HUNTER_THREAT_THRESHOLD = 60;
    public static final double ABYSS_HUNTER_LOOT_BONUS = 0.20;
    public static final double PEDDLER_INTERACT_RANGE_SQ = 64.0;
    private static final String PEDDLER_SIGN_TAG = "encounter_peddler_sign";
    private static final long ENCOUNTER_SEED_SALT = 0x7A4D1E9B2F63C511L;

    public static final class GoldenChestState {
        private final BlockPos pos;
        private final RaidCell cell;
        private final boolean mimic;
        private final String displayTag;
        private final AtomicBoolean opened = new AtomicBoolean(false);

        GoldenChestState(BlockPos pos, RaidCell cell, boolean mimic, String displayTag) {
            this.pos = pos;
            this.cell = cell;
            this.mimic = mimic;
            this.displayTag = displayTag;
        }

        public BlockPos pos() { return pos; }
        public RaidCell cell() { return cell; }
        public boolean isMimic() { return mimic; }
        public String displayTag() { return displayTag; }
        public boolean isOpened() { return opened.get(); }
    }

    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final RaidWorldService worldService;
    private final RaidMobService mobService;
    private final Object peddlerLock = new Object();

    private final Map<String, Integer> peddlerStockByOffer = new ConcurrentHashMap<>();
    private final Map<BlockPos, GoldenChestState> goldenChests = new ConcurrentHashMap<>();
    private final Map<UUID, Location> minibossHomes = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> lastPlayerAttackerByMiniboss = new ConcurrentHashMap<>();
    private final Set<UUID> activeMinibossUuids = ConcurrentHashMap.newKeySet();
    private final Set<UUID> unloadedEncounterUuids = ConcurrentHashMap.newKeySet();
    private final Set<UUID> paidEncounterUuids = ConcurrentHashMap.newKeySet();
    private final Set<Long> encounterTicketedChunks = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean abyssHunterSpawned = new AtomicBoolean(false);

    private volatile RaidRunService runService;
    private volatile RaidDownedService downedService;
    private volatile RaidDecorDisplayService decorService;
    private volatile RaidMvpTracker mvpTracker;
    private volatile java.util.function.Predicate<UUID> smokeStealthPredicate;

    private volatile World activeWorld;
    private volatile String activeRunId;
    private volatile RaidTier activeTier;
    private volatile int activePartySize = 1;
    private volatile long activeSeed;
    private volatile boolean bloodMoonActive;
    private volatile boolean glassCannonActive;
    private volatile List<SafeZoneBox> safeZones = List.of();
    private volatile UUID peddlerUuid;
    private volatile RaidCell peddlerCell;
    private volatile Location peddlerLocation;
    private volatile UUID abyssHunterUuid;
    private volatile double encounterLootBonus;

    public RaidEncounterService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidMobService mobService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.mobService = mobService;
    }

    public void bindRunService(RaidRunService runService) {
        this.runService = runService;
    }

    public void bindDownedService(RaidDownedService downedService) {
        this.downedService = downedService;
    }

    public void bindDecorService(RaidDecorDisplayService decorService) {
        this.decorService = decorService;
    }

    public void bindMvpTracker(RaidMvpTracker mvpTracker) {
        this.mvpTracker = mvpTracker;
    }

    public void bindSmokeStealthPredicate(java.util.function.Predicate<UUID> predicate) {
        this.smokeStealthPredicate = predicate;
    }

    // ------------------------------------------------------------------ Ownership Predicates

    public static boolean isOwnedEncounterEntity(Entity entity) {
        if (entity == null || entity instanceof Player || entity instanceof ArmorStand) {
            return false;
        }
        Set<String> tags = entity.getScoreboardTags();
        if (tags == null || !tags.contains(ENCOUNTER_ENTITY_TAG)) {
            return false;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        String runId = pdc.get(MOB_RUN_ID_KEY, PersistentDataType.STRING);
        String kind = pdc.get(ENCOUNTER_KIND_KEY, PersistentDataType.STRING);
        return runId != null && !runId.isBlank() && kind != null && !kind.isBlank();
    }

    public static boolean isOwnedPeddler(Entity entity) {
        return isOwnedEncounterEntity(entity) && KIND_PEDDLER.equals(encounterKind(entity));
    }

    public static boolean isOwnedMiniboss(Entity entity) {
        if (!isOwnedEncounterEntity(entity)) {
            return false;
        }
        String kind = encounterKind(entity);
        return KIND_MIMIC.equals(kind) || KIND_ABYSS_HUNTER.equals(kind);
    }

    public static String encounterKind(Entity entity) {
        if (entity == null) {
            return null;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        return pdc == null ? null : pdc.get(ENCOUNTER_KIND_KEY, PersistentDataType.STRING);
    }

    public static String encounterRunId(Entity entity) {
        if (entity == null) {
            return null;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        return pdc == null ? null : pdc.get(MOB_RUN_ID_KEY, PersistentDataType.STRING);
    }

    static boolean rollIsMimic(SplittableRandom rng) {
        return rng.nextInt(100) < MIMIC_CHANCE_PERCENT;
    }

    // ------------------------------------------------------------------ Run Lifecycle

    public void startRun(
            World world,
            RaidBuildPlan plan,
            String runId,
            RaidTier tier,
            int partySize,
            long seed,
            RaidGimmickService gimmicks,
            List<RaidMutator> mutators) {
        purgeOwnedEntities(world);
        if (world == null || plan == null || runId == null || runId.isBlank()) {
            return;
        }
        this.activeWorld = world;
        this.activeRunId = runId;
        this.activeTier = tier != null ? tier : RaidTier.TIER_1;
        this.activePartySize = Math.max(1, partySize);
        this.activeSeed = seed;
        this.bloodMoonActive = RaidMutator.bloodMoonAttackMultiplier(mutators) > 1.0;
        this.glassCannonActive = RaidMutator.hasGlassCannon(mutators);
        this.safeZones = RaidMobService.computeSafeZones(plan.layout(), plan);
        this.encounterLootBonus = 0.0;
        this.abyssHunterSpawned.set(false);
        this.abyssHunterUuid = null;

        synchronized (peddlerLock) {
            peddlerStockByOffer.clear();
            for (RaidPeddlerGui.OfferSpec offer : RaidPeddlerGui.OFFERS) {
                peddlerStockByOffer.put(offer.id(), offer.maxStock());
            }
        }

        SplittableRandom rng =
                new SplittableRandom(RaidTreasureGenerator.mix64(seed ^ ENCOUNTER_SEED_SALT));
        planAndSpawnPeddler(world, plan.layout(), gimmicks, runId, rng);
        int goldenCount = RaidMutator.hasTreasureFever(mutators) ? 2 : 1;
        planAndMarkGoldenChests(world, plan, gimmicks, runId, goldenCount, rng);
    }

    public int purgeOwnedEntities(World world) {
        World targetWorld = resolveWorld(world);
        closeAllPeddlerMenus();
        removeEncounterDisplays();
        int removed = 0;
        if (targetWorld != null) {
            List<Entity> entities = targetWorld.getEntities();
            if (entities != null && !entities.isEmpty()) {
                for (Entity entity : List.copyOf(entities)) {
                    if (isOwnedEncounterEntity(entity)) {
                        entity.remove();
                        removed++;
                    }
                }
            }
            releaseChunkTickets(targetWorld);
        } else {
            encounterTicketedChunks.clear();
        }
        clearState();
        return removed;
    }

    public void shutdown(World world) {
        purgeOwnedEntities(world);
    }

    public double lootBonusMultiplier() {
        return encounterLootBonus;
    }

    public RaidCell peddlerCell() {
        return peddlerCell;
    }

    public Location peddlerLocation() {
        return peddlerLocation == null ? null : peddlerLocation.clone();
    }

    public Map<BlockPos, GoldenChestState> goldenChests() {
        return Map.copyOf(goldenChests);
    }

    public boolean isGoldenChest(BlockPos pos) {
        return pos != null && goldenChests.containsKey(pos);
    }

    public boolean isAbyssHunterSpawned() {
        return abyssHunterSpawned.get();
    }

    public int ticketedChunkCount() {
        return encounterTicketedChunks.size();
    }

    int activeMinibossCount() {
        return activeMinibossUuids.size();
    }

    boolean isMinibossTemporarilyUnloaded(UUID minibossUuid) {
        return minibossUuid != null && unloadedEncounterUuids.contains(minibossUuid);
    }

    public Map<String, Integer> peddlerStockSnapshot() {
        synchronized (peddlerLock) {
            return Map.copyOf(peddlerStockByOffer);
        }
    }

    /** Returns active encounter points on {@code floorIndex} for Sonar Compass scanning. */
    public List<Location> activeEncounterLocationsOnFloor(World world, int floorIndex) {
        List<Location> out = new ArrayList<>();
        if (world == null || activeRunId == null) {
            return out;
        }
        Location pLoc = this.peddlerLocation;
        if (pLoc != null
                && peddlerCell != null
                && peddlerCell.floor() == floorIndex
                && hasAnyPeddlerStock()) {
            out.add(pLoc.clone());
        }
        for (GoldenChestState state : goldenChests.values()) {
            if (!state.isOpened() && state.cell() != null && state.cell().floor() == floorIndex) {
                BlockPos pos = state.pos();
                out.add(new Location(world, pos.x() + 0.5, pos.y() + 0.5, pos.z() + 0.5));
            }
        }
        if (Bukkit.getServer() != null) {
            for (UUID mbId : activeMinibossUuids) {
                Entity e = Bukkit.getEntity(mbId);
                if (e instanceof LivingEntity living
                        && living.isValid()
                        && !living.isDead()
                        && living.getLocation() != null
                        && worldService.floorAtX(living.getLocation().getX()) == floorIndex) {
                    out.add(living.getLocation().clone());
                }
            }
        }
        return out;
    }

    public void clearTargetIfTargeting(UUID playerId, Location center, double radius) {
        if (playerId == null || center == null || Bukkit.getServer() == null) {
            return;
        }
        double r2 = radius * radius;
        for (UUID mbId : List.copyOf(activeMinibossUuids)) {
            Entity e = Bukkit.getEntity(mbId);
            if (e instanceof Mob mob && mob.isValid() && !mob.isDead()) {
                LivingEntity target = mob.getTarget();
                Location loc = mob.getLocation();
                if (target != null
                        && playerId.equals(target.getUniqueId())
                        && loc != null
                        && loc.getWorld() != null
                        && loc.getWorld().equals(center.getWorld())
                        && loc.distanceSquared(center) <= r2) {
                    mob.setTarget(null);
                }
            }
        }
    }

    // ------------------------------------------------------------------ Event 1: Peddler

    private void planAndSpawnPeddler(
            World world,
            RaidLayout layout,
            RaidGimmickService gimmicks,
            String runId,
            SplittableRandom rng) {
        if (layout == null) {
            return;
        }
        List<RaidCell> preferred = new ArrayList<>();
        List<RaidCell> fallback = new ArrayList<>();
        RaidCell breakerCell = gimmicks != null ? gimmicks.breakerCell() : null;
        RaidCell altarCell = gimmicks != null ? gimmicks.altarCell() : null;
        RaidCell vaultCell = gimmicks != null ? gimmicks.lockedVaultCell() : null;
        for (RaidCell cell : layout.cells()) {
            RaidModuleType type = layout.type(cell);
            if (RaidMobService.isSafeRoomType(type) || type == RaidModuleType.BOSS_ARENA) {
                continue;
            }
            boolean distinct =
                    !cell.equals(breakerCell)
                            && !cell.equals(altarCell)
                            && !cell.equals(vaultCell);
            if (distinct && (type == RaidModuleType.JUNCTION || type == RaidModuleType.CORRIDOR)) {
                preferred.add(cell);
            } else {
                fallback.add(cell);
            }
        }
        List<RaidCell> pool = !preferred.isEmpty() ? preferred : fallback;
        if (pool.isEmpty()) {
            return;
        }
        RaidCell chosen = pool.get(rng.nextInt(pool.size()));
        this.peddlerCell = chosen;
        int stride = Math.max(1, layout.cellStride());
        int sepX = layout.floorSeparationX();
        double cx = RaidCoordinates.cellCenterX(chosen, stride, sepX);
        double cy = RaidCoordinates.playerFeetY(config.bottomFloorY());
        double cz = RaidCoordinates.cellCenterZ(chosen, stride);
        Location spawnLoc = new Location(world, cx, cy, cz);
        this.peddlerLocation = spawnLoc.clone();

        if (Bukkit.getServer() == null) {
            return;
        }
        acquireChunkTicket(world, Math.floorDiv((int) Math.floor(cx), 16), Math.floorDiv((int) Math.floor(cz), 16));
        try {
            WanderingTrader trader =
                    world.spawn(
                            spawnLoc,
                            WanderingTrader.class,
                            CreatureSpawnEvent.SpawnReason.CUSTOM,
                            t -> {
                                t.addScoreboardTag(ENCOUNTER_ENTITY_TAG);
                                t.addScoreboardTag(ENCOUNTER_PEDDLER_TAG);
                                PersistentDataContainer pdc = t.getPersistentDataContainer();
                                if (pdc != null) {
                                    pdc.set(MOB_RUN_ID_KEY, PersistentDataType.STRING, runId);
                                    pdc.set(ENCOUNTER_KIND_KEY, PersistentDataType.STRING, KIND_PEDDLER);
                                }
                                t.customName(
                                        Component.text("迷宮の行商人", NamedTextColor.GOLD)
                                                .decoration(TextDecoration.BOLD, true));
                                t.setCustomNameVisible(true);
                                t.setAI(false);
                                t.setInvulnerable(true);
                                t.setSilent(true);
                                t.setCollidable(false);
                                t.setCanPickupItems(false);
                                // B-230 G7-M40-06: persist only for the active run (purge removes
                                // it; mismatched-run loads are swept), so a chunk unload cannot
                                // silently despawn the peddler.
                                t.setPersistent(true);
                                t.setRemoveWhenFarAway(false);
                                try {
                                    t.setDespawnDelay(0);
                                } catch (RuntimeException ignored) {}
                            });
            if (trader != null && trader.isValid()) {
                this.peddlerUuid = trader.getUniqueId();
            }
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed spawning Raid Wandering Peddler", ex);
        }
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null) {
            decor.spawnDynamicText(
                    world,
                    runId,
                    PEDDLER_SIGN_TAG,
                    cx,
                    cy + 2.35,
                    cz,
                    "§6§l✦ 迷宮の行商人 ✦\n§e[右クリックで物々交換]",
                    0xB8221808,
                    0.95f);
        }
    }

    /** Executes one atomic barter offer click from {@link RaidPeddlerGui}. */
    public boolean handlePeddlerOffer(Player player, String offerId, String expectedRunId) {
        if (player == null || offerId == null || offerId.isBlank()) {
            return false;
        }
        String runId = this.activeRunId;
        if (runId == null
                || !runId.equals(expectedRunId)
                || runService == null
                || !runService.isRunActive()
                || !runService.isActiveParticipant(player.getUniqueId())
                || !worldService.isInRaid(player)) {
            player.sendMessage("§c稼働中のレイド内でのみ取引できます。");
            return false;
        }
        if (downedService != null && downedService.isDowned(player.getUniqueId())) {
            return false;
        }
        Location pLoc = this.peddlerLocation;
        Location playerLoc = player.getLocation();
        if (pLoc != null
                && (playerLoc == null
                        || playerLoc.getWorld() == null
                        || (pLoc.getWorld() != null && !pLoc.getWorld().equals(playerLoc.getWorld()))
                        || playerLoc.distanceSquared(pLoc) > PEDDLER_INTERACT_RANGE_SQ)) {
            player.sendMessage("§c行商人から離れすぎているため取引できません。");
            player.closeInventory();
            return false;
        }
        RaidPeddlerGui.OfferSpec offer = RaidPeddlerGui.offerById(offerId);
        if (offer == null) {
            return false;
        }
        PlayerInventory inv = player.getInventory();
        if (inv == null) {
            return false;
        }

        long minorPerCoin = runService.minorPerCoin();
        long minValueMinor = offer.minArtifactCoins() * minorPerCoin;
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);

        synchronized (peddlerLock) {
            int remaining = peddlerStockByOffer.getOrDefault(offer.id(), 0);
            if (remaining <= 0) {
                player.sendMessage("§cこの商品は売り切れです。");
                return false;
            }
            ItemStack[] storage = inv.getStorageContents();
            ItemStack offHand = inv.getItemInOffHand();
            int paySlot =
                    RaidPeddlerGui.findCheapestEligibleArtifactSlot(
                            storage, offHand, runId, minValueMinor);
            if (paySlot == Integer.MIN_VALUE) {
                player.sendMessage(
                        "§c未抽出の鑑定お宝（¥"
                                + nf.format(offer.minArtifactCoins())
                                + " 以上）を 1 点所持している必要があります。");
                return false;
            }
            ItemStack payStack = paySlot == -1 ? offHand : storage[paySlot];
            int freeAfterPayment = countEmptySlots(storage) + (paySlot >= 0 && payStack != null && payStack.getAmount() <= 1 ? 1 : 0);
            if (freeAfterPayment < offer.requiredFreeSlots()) {
                player.sendMessage(
                        "§cインベントリの空き枠が不足しています（必要: " + offer.requiredFreeSlots() + "枠）。");
                return false;
            }

            // Deduct payment artifact atomically BEFORE granting reward.
            if (!deductOneAtSlot(inv, paySlot, runId, minValueMinor)) {
                return false;
            }
            peddlerStockByOffer.put(offer.id(), remaining - 1);
        }

        grantPeddlerReward(player, offer, runId);
        refreshAllPeddlerMenus();
        return true;
    }

    private void grantPeddlerReward(Player player, RaidPeddlerGui.OfferSpec offer, String runId) {
        PlayerInventory inv = player.getInventory();
        int tierNum = tierNumber(activeTier);
        switch (offer.id()) {
            case RaidPeddlerGui.OFFER_TACTICAL_PACK -> {
                giveOrDrop(
                        player,
                        inv,
                        RaidTacticalItems.createMedkit(runId),
                        RaidTacticalItems.createMedkit(runId),
                        RaidTacticalItems.createSmokeBomb(runId));
                player.sendMessage("§6[迷宮の行商人] §a応急回復キット ×2 ＋ スモークボム ×1 を受け取りました！");
            }
            case RaidPeddlerGui.OFFER_SONAR_SYRINGE -> {
                giveOrDrop(
                        player,
                        inv,
                        RaidTacticalItems.createSonarCompass(runId),
                        RaidTacticalItems.createReviveSyringe(runId));
                player.sendMessage("§6[迷宮の行商人] §a探知ソナー ×1 ＋ 蘇生注射器 ×1 を受け取りました！");
            }
            case RaidPeddlerGui.OFFER_RAID_KEY -> {
                ItemStack key = RaidGimmickService.createRaidKey(runId, tierNum);
                if (key != null) {
                    giveOrDrop(player, inv, key);
                }
                player.sendMessage("§6[迷宮の行商人] §aレイド鍵 ×1 を受け取りました！");
            }
            case RaidPeddlerGui.OFFER_PARTY_BUFF -> {
                int durationTicks = 180 * 20;
                List<UUID> participants =
                        runService != null
                                ? runService.activeParticipants()
                                : List.of(player.getUniqueId());
                for (UUID id : participants) {
                    Player ally = Bukkit.getServer() != null ? Bukkit.getPlayer(id) : null;
                    if (ally != null
                            && ally.isOnline()
                            && !ally.isDead()
                            && worldService.isInRaid(ally)) {
                        if (runService != null) {
                            runService.markRaidPositiveBuffed(id);
                        }
                        try {
                            ally.addPotionEffect(
                                    new PotionEffect(PotionEffectType.RESISTANCE, durationTicks, 0, true, true));
                            ally.addPotionEffect(
                                    new PotionEffect(PotionEffectType.SPEED, durationTicks, 0, true, true));
                            ally.addPotionEffect(
                                    new PotionEffect(PotionEffectType.STRENGTH, durationTicks, 0, true, true));
                        } catch (RuntimeException ex) {
                            plugin.getLogger()
                                    .log(Level.WARNING, "Failed applying peddler party buff to " + id, ex);
                        }
                        ally.sendActionBar(
                                Component.text(
                                        "行商人の加護: 耐性I・移動速度I・攻撃力I (3分間)！",
                                        NamedTextColor.GOLD));
                    }
                }
                notifyWorldPlayers(
                        player.getWorld(),
                        player.getName() + " が行商人のパーティ戦術バフ（3分間）を起動！",
                        NamedTextColor.GOLD);
            }
            default -> {}
        }
        Location loc = player.getLocation();
        if (loc != null && loc.getWorld() != null) {
            safePlaySound(loc.getWorld(), loc, Sound.ENTITY_VILLAGER_YES, 0.9f, 1.15f);
            try {
                loc.getWorld()
                        .spawnParticle(
                                Particle.HAPPY_VILLAGER,
                                loc.clone().add(0, 1.2, 0),
                                12,
                                0.4,
                                0.4,
                                0.4,
                                0.04);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.FINE, "Peddler reward particle failed", ex);
            }
        }
    }

    // ------------------------------------------------------------------ Event 2: Golden Chest / Mimic

    private void planAndMarkGoldenChests(
            World world,
            RaidBuildPlan plan,
            RaidGimmickService gimmicks,
            String runId,
            int desiredCount,
            SplittableRandom rng) {
        List<RaidChestSpec> lootRoomChests = new ArrayList<>();
        List<RaidChestSpec> otherChests = new ArrayList<>();
        RaidLayout layout = plan.layout();
        for (RaidChestSpec spec : plan.chests()) {
            if (spec == null || spec.lootTier() == null || !spec.lootTier().hasLoot()) {
                continue;
            }
            BlockPos pos = new BlockPos(spec.x(), spec.y(), spec.z());
            if (gimmicks != null && gimmicks.lockedVaultCell() != null && gimmicks.lockedVaultCell().equals(spec.cell())) {
                continue;
            }
            if (chestContainsRaidKey(world, spec)) {
                continue;
            }
            if (layout != null && spec.cell() != null && layout.type(spec.cell()) == RaidModuleType.LOOT) {
                lootRoomChests.add(spec);
            } else {
                otherChests.add(spec);
            }
        }
        shuffleDeterministic(lootRoomChests, rng);
        shuffleDeterministic(otherChests, rng);
        List<RaidChestSpec> candidates = new ArrayList<>(lootRoomChests.size() + otherChests.size());
        candidates.addAll(lootRoomChests);
        candidates.addAll(otherChests);

        Set<RaidCell> usedCells = new java.util.HashSet<>();
        int placed = 0;
        for (RaidChestSpec spec : candidates) {
            if (placed >= desiredCount) {
                break;
            }
            if (spec.cell() != null && !usedCells.add(spec.cell()) && candidates.size() > desiredCount) {
                continue;
            }
            registerGoldenChest(world, spec, runId, rollIsMimic(rng));
            placed++;
        }
        if (placed < desiredCount) {
            for (RaidChestSpec spec : candidates) {
                if (placed >= desiredCount) {
                    break;
                }
                BlockPos pos = new BlockPos(spec.x(), spec.y(), spec.z());
                if (!goldenChests.containsKey(pos)) {
                    registerGoldenChest(world, spec, runId, rollIsMimic(rng));
                    placed++;
                }
            }
        }
    }

    private void registerGoldenChest(
            World world, RaidChestSpec spec, String runId, boolean isMimic) {
        BlockPos pos = new BlockPos(spec.x(), spec.y(), spec.z());
        String tag = "golden_chest_" + pos.x() + "_" + pos.y() + "_" + pos.z();
        goldenChests.put(pos, new GoldenChestState(pos, spec.cell(), isMimic, tag));
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null && world != null) {
            decor.removeDynamicTag(RaidDecorPlan.chestTag(pos.x(), pos.y(), pos.z()));
            decor.spawnDynamicText(
                    world,
                    runId,
                    tag,
                    pos.x() + 0.5,
                    pos.y() + 1.85,
                    pos.z() + 0.5,
                    "§6§l✦ 呪いの黄金箱 ✦\n§e65% 大当たり / 35% ミミック",
                    0xB82B1E04,
                    0.92f);
            decor.spawnDynamicItem(
                    world,
                    runId,
                    tag,
                    pos.x() + 0.5,
                    pos.y() + 1.25,
                    pos.z() + 0.5,
                    Material.GOLD_BLOCK,
                    0.45f,
                    true,
                    0.10f);
        }
    }

    /**
     * Handles the first open of a Cursed Golden Chest.
     *
     * @return {@code true} if the chest triggered a Mimic and the caller MUST cancel opening.
     */
    public boolean handleGoldenChestOpen(Player player, Chest chest, BlockPos pos) {
        if (player == null || chest == null || pos == null || activeRunId == null) {
            return false;
        }
        GoldenChestState state = goldenChests.get(pos);
        if (state == null || !state.opened.compareAndSet(false, true)) {
            return false;
        }
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null) {
            decor.removeDynamicTag(state.displayTag());
        }
        String runId = this.activeRunId;
        SplittableRandom rng =
                new SplittableRandom(
                        RaidTreasureGenerator.mix64(activeSeed ^ pos.hashCode() ^ 0x601DC4E5L));
        int highArtTier = Math.min(5, tierNumber(activeTier) + 1);
        World world = chest.getWorld();
        Location chestLoc = chest.getLocation();

        if (!state.isMimic()) {
            Inventory inv = chest.getBlockInventory();
            if (inv != null) {
                ItemStack jackpotArtifact =
                        RaidArtifactItems.createArtifact(
                                RaidArtifactCatalog.rollArtifact(highArtTier, rng), runId);
                ItemStack tactical = RaidWave4LootPopulator.rollRandomTactical(rng, runId);
                insertOrReplaceTail(inv, jackpotArtifact, inv.getSize() - 1);
                insertOrReplaceTail(inv, tactical, Math.max(0, inv.getSize() - 2));
                chest.update(true, false);
            }
            if (world != null && chestLoc != null) {
                try {
                    world.spawnParticle(
                            Particle.TOTEM_OF_UNDYING,
                            chestLoc.clone().add(0.5, 1.1, 0.5),
                            28,
                            0.5,
                            0.5,
                            0.5,
                            0.12);
                } catch (RuntimeException ex) {
                    plugin.getLogger().log(Level.FINE, "Golden chest jackpot particle failed", ex);
                }
                safePlaySound(world, chestLoc, Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.3f);
                notifyWorldPlayers(
                        world,
                        "[大当たり] " + player.getName() + " が呪いの黄金箱から秘宝を引き当てた！",
                        NamedTextColor.GOLD);
            }
            return false;
        }

        // Mimic triggered: clear chest inventory to prevent double-looting (preserving any Raid Key) and spawn miniboss.
        Inventory inv = chest.getBlockInventory();
        if (inv != null) {
            List<ItemStack> rescuedKeys = new ArrayList<>();
            for (ItemStack slotItem : inv.getContents()) {
                if (RaidGimmickService.isRaidKey(slotItem)) {
                    rescuedKeys.add(slotItem.clone());
                }
            }
            inv.clear();
            chest.update(true, false);
            if (!rescuedKeys.isEmpty() && world != null && chestLoc != null) {
                Location dropLoc = chestLoc.clone().add(0.5, 0.8, 0.5);
                for (ItemStack key : rescuedKeys) {
                    try {
                        world.dropItemNaturally(dropLoc, key);
                    } catch (RuntimeException ex) {
                        plugin.getLogger()
                                .log(
                                        Level.WARNING,
                                        "Failed dropping rescued raid key from mimic chest at " + dropLoc,
                                        ex);
                    }
                }
            }
        }
        Location spawnLoc = resolveMimicSpawnLocation(world, chestLoc, player.getLocation());
        spawnMimic(world, spawnLoc, runId);
        if (world != null && chestLoc != null) {
            try {
                world.spawnParticle(
                        Particle.LAVA,
                        chestLoc.clone().add(0.5, 0.9, 0.5),
                        16,
                        0.4,
                        0.4,
                        0.4,
                        0.05);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.FINE, "Mimic spawn particle failed", ex);
            }
            safePlaySound(world, chestLoc, Sound.ENTITY_WITHER_SPAWN, 0.7f, 1.35f);
            notifyWorldPlayers(
                    world,
                    "[ミミック出現！] " + player.getName() + " が罠を発動！討伐で高ティア遺物確定！",
                    NamedTextColor.RED);
        }
        return true;
    }

    private LivingEntity spawnMimic(World world, Location spawnLoc, String runId) {
        if (world == null || spawnLoc == null || Bukkit.getServer() == null) {
            return null;
        }
        double maxHp = mimicMaxHp(activeTier, activePartySize);
        double atk = mimicAttackDamage(activeTier, activePartySize, bloodMoonActive);
        acquireChunkTicket(
                world,
                Math.floorDiv(spawnLoc.getBlockX(), 16),
                Math.floorDiv(spawnLoc.getBlockZ(), 16));
        try {
            PiglinBrute mimic =
                    world.spawn(
                            spawnLoc,
                            PiglinBrute.class,
                            CreatureSpawnEvent.SpawnReason.CUSTOM,
                            e -> configureMiniboss(
                                    e,
                                    KIND_MIMIC,
                                    "トレジャー・ミミック",
                                    NamedTextColor.GOLD,
                                    runId,
                                    maxHp,
                                    atk,
                                    Material.GOLDEN_HELMET,
                                    Material.GOLDEN_CHESTPLATE,
                                    Material.GOLDEN_LEGGINGS,
                                    Material.GOLDEN_BOOTS,
                                    Material.GOLDEN_AXE));
            if (mimic != null && mimic.isValid() && !mimic.isDead()) {
                activeMinibossUuids.add(mimic.getUniqueId());
                minibossHomes.put(mimic.getUniqueId(), spawnLoc.clone());
            }
            return mimic;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed spawning Treasure Mimic", ex);
            return null;
        }
    }

    // ------------------------------------------------------------------ Event 3: Abyss Hunter

    /**
     * Spawns the Threat>=60% Abyss Hunter miniboss at most once per run near a standing participant
     * in a non-safe, non-boss room.
     */
    public boolean maybeSpawnAbyssHunter(
            World world,
            RaidLayout layout,
            List<UUID> participants,
            int threatPercent,
            long nowNanos) {
        if (world == null
                || layout == null
                || activeRunId == null
                || threatPercent < ABYSS_HUNTER_THREAT_THRESHOLD
                || abyssHunterSpawned.get()) {
            return false;
        }
        if (participants == null || participants.isEmpty() || Bukkit.getServer() == null) {
            return false;
        }
        Player candidate = null;
        Location candidateLoc = null;
        for (UUID id : participants) {
            if (downedService != null && downedService.isDowned(id)) {
                continue;
            }
            Player p = Bukkit.getPlayer(id);
            if (p == null
                    || !p.isOnline()
                    || p.isDead()
                    || !worldService.isInRaid(p)
                    || p.getLocation() == null) {
                continue;
            }
            Location loc = p.getLocation();
            if (isInSafeZone(loc)) {
                continue;
            }
            RaidCell cell = resolveCellAt(layout, loc);
            if (cell == null) {
                continue;
            }
            RaidModuleType type = layout.type(cell);
            if (RaidMobService.isSafeRoomType(type) || type == RaidModuleType.BOSS_ARENA) {
                continue;
            }
            candidate = p;
            candidateLoc = loc;
            break;
        }
        if (candidate == null || candidateLoc == null) {
            return false;
        }
        if (!abyssHunterSpawned.compareAndSet(false, true)) {
            return false;
        }
        Location spawnLoc = resolveHunterSpawnLocation(world, layout, candidateLoc);
        LivingEntity hunter = spawnAbyssHunter(world, spawnLoc, activeRunId);
        if (hunter == null) {
            abyssHunterSpawned.set(false);
            return false;
        }
        this.abyssHunterUuid = hunter.getUniqueId();
        if (mobService != null) {
            mobService.triggerExternalAlarm(10_000_000_000L);
        }
        try {
            world.spawnParticle(
                    Particle.SOUL_FIRE_FLAME,
                    spawnLoc.clone().add(0, 1.2, 0),
                    28,
                    0.7,
                    0.8,
                    0.7,
                    0.05);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "Abyss hunter spawn particle failed", ex);
        }
        safePlaySound(world, spawnLoc, Sound.EVENT_RAID_HORN, 1.0f, 0.8f);
        notifyWorldPlayers(
                world,
                "[乱入警告] 中ボス「深層ハンター」が出現！（討伐で戦利品倍率 +20% ＆ レイド鍵確定）",
                NamedTextColor.DARK_RED);
        return true;
    }

    private LivingEntity spawnAbyssHunter(World world, Location spawnLoc, String runId) {
        if (world == null || spawnLoc == null || Bukkit.getServer() == null) {
            return null;
        }
        double maxHp = abyssHunterMaxHp(activeTier, activePartySize);
        double atk = abyssHunterAttackDamage(activeTier, activePartySize, bloodMoonActive);
        acquireChunkTicket(
                world,
                Math.floorDiv(spawnLoc.getBlockX(), 16),
                Math.floorDiv(spawnLoc.getBlockZ(), 16));
        try {
            WitherSkeleton hunter =
                    world.spawn(
                            spawnLoc,
                            WitherSkeleton.class,
                            CreatureSpawnEvent.SpawnReason.CUSTOM,
                            e -> configureMiniboss(
                                    e,
                                    KIND_ABYSS_HUNTER,
                                    "深層ハンター",
                                    NamedTextColor.DARK_PURPLE,
                                    runId,
                                    maxHp,
                                    atk,
                                    Material.NETHERITE_HELMET,
                                    Material.NETHERITE_CHESTPLATE,
                                    Material.NETHERITE_LEGGINGS,
                                    Material.NETHERITE_BOOTS,
                                    Material.NETHERITE_SWORD));
            if (hunter != null && hunter.isValid() && !hunter.isDead()) {
                activeMinibossUuids.add(hunter.getUniqueId());
                minibossHomes.put(hunter.getUniqueId(), spawnLoc.clone());
            }
            return hunter;
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed spawning Abyss Hunter miniboss", ex);
            return null;
        }
    }

    static double mimicMaxHp(RaidTier tier, int partySize) {
        RaidTier t = tier != null ? tier : RaidTier.TIER_1;
        double base =
                switch (t) {
                    case TIER_1 -> 380.0;
                    case TIER_2 -> 750.0;
                    case TIER_3 -> 1500.0;
                    case TIER_4 -> 2600.0;
                };
        return Math.round(base * RaidDifficultyMath.partyScale(partySize));
    }

    static double mimicAttackDamage(RaidTier tier, int partySize, boolean bloodMoon) {
        RaidTier t = tier != null ? tier : RaidTier.TIER_1;
        double base =
                RaidDifficultyMath.mobAttackDamage(RaidMobArchetype.ELITE_VAULT_KNIGHT, t, partySize)
                        * 0.90;
        return base * (bloodMoon ? RaidMutator.BLOOD_MOON_ATK_MULTIPLIER : 1.0);
    }

    static double abyssHunterMaxHp(RaidTier tier, int partySize) {
        RaidTier t = tier != null ? tier : RaidTier.TIER_1;
        double base =
                switch (t) {
                    case TIER_1 -> 650.0;
                    case TIER_2 -> 1300.0;
                    case TIER_3 -> 2600.0;
                    case TIER_4 -> 4200.0;
                };
        return Math.round(base * RaidDifficultyMath.partyScale(partySize));
    }

    static double abyssHunterAttackDamage(RaidTier tier, int partySize, boolean bloodMoon) {
        RaidTier t = tier != null ? tier : RaidTier.TIER_1;
        double base =
                RaidDifficultyMath.mobAttackDamage(
                                RaidMobArchetype.ELITE_FORGE_CHAMPION, t, partySize)
                        * 1.05;
        return base * (bloodMoon ? RaidMutator.BLOOD_MOON_ATK_MULTIPLIER : 1.0);
    }

    private static void configureMiniboss(
            LivingEntity entity,
            String kind,
            String displayName,
            NamedTextColor color,
            String runId,
            double maxHp,
            double attackDamage,
            Material helmet,
            Material chestplate,
            Material leggings,
            Material boots,
            Material weapon) {
        entity.addScoreboardTag(ENCOUNTER_ENTITY_TAG);
        entity.addScoreboardTag(ENCOUNTER_MINIBOSS_TAG);
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc != null) {
            pdc.set(MOB_RUN_ID_KEY, PersistentDataType.STRING, runId);
            pdc.set(ENCOUNTER_KIND_KEY, PersistentDataType.STRING, kind);
        }
        entity.customName(Component.text(displayName, color).decoration(TextDecoration.BOLD, true));
        entity.setCustomNameVisible(true);
        entity.setCanPickupItems(false);
        // B-230 G7-M40-06: persist only while the run is active (purge/shutdown removes the
        // entity and releases tickets; a mismatched-run load is swept on load), so a chunk
        // unload cannot silently despawn the miniboss.
        entity.setPersistent(true);
        entity.setRemoveWhenFarAway(false);
        if (entity instanceof PiglinAbstract piglin) {
            piglin.setImmuneToZombification(true);
        }
        if (entity instanceof AbstractSkeleton skeleton) {
            skeleton.setShouldBurnInDay(false);
        }
        if (entity instanceof Mob mob) {
            mob.setLootTable(null);
            mob.clearActivePotionEffects();
        }
        double physicalMax = RaidMobService.applyClampedMaxHealth(entity, maxHp);
        if (pdc != null) {
            if (maxHp > physicalMax && physicalMax > 0.0) {
                pdc.set(MOB_HP_SCALE_KEY, PersistentDataType.DOUBLE, physicalMax / maxHp);
            } else {
                pdc.remove(MOB_HP_SCALE_KEY);
            }
        }
        AttributeInstance atkAttr = entity.getAttribute(Attribute.ATTACK_DAMAGE);
        if (atkAttr != null) {
            atkAttr.setBaseValue(attackDamage);
        }
        AttributeInstance kbAttr = entity.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
        if (kbAttr != null) {
            kbAttr.setBaseValue(0.65);
        }
        try {
            entity.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 999_999, 0, true, false));
        } catch (RuntimeException ignored) {}
        EntityEquipment eq = entity.getEquipment();
        if (eq != null) {
            eq.clear();
            eq.setHelmet(helmet != null ? new ItemStack(helmet) : null);
            eq.setChestplate(chestplate != null ? new ItemStack(chestplate) : null);
            eq.setLeggings(leggings != null ? new ItemStack(leggings) : null);
            eq.setBoots(boots != null ? new ItemStack(boots) : null);
            eq.setItemInMainHand(RaidMobService.buildMainHandWeapon(weapon));
            eq.setItemInOffHand(null);
            eq.setHelmetDropChance(0.0f);
            eq.setChestplateDropChance(0.0f);
            eq.setLeggingsDropChance(0.0f);
            eq.setBootsDropChance(0.0f);
            eq.setItemInMainHandDropChance(0.0f);
            eq.setItemInOffHandDropChance(0.0f);
        }
    }

    /** Periodic safe-zone enforcement for encounter minibosses, invoked from {@link RaidRunService}. */
    public void tickEncounters(World world) {
        if (world == null || activeMinibossUuids.isEmpty() || Bukkit.getServer() == null) {
            return;
        }
        for (UUID id : List.copyOf(activeMinibossUuids)) {
            if (unloadedEncounterUuids.contains(id)) {
                // Transient unload: persistent miniboss re-registers on EntitiesLoadEvent.
                continue;
            }
            Entity entity = Bukkit.getEntity(id);
            if (!(entity instanceof LivingEntity living) || !living.isValid() || living.isDead()) {
                activeMinibossUuids.remove(id);
                minibossHomes.remove(id);
                continue;
            }
            if (living instanceof Mob mob) {
                LivingEntity target = mob.getTarget();
                if (target != null
                        && (RaidMobService.isAnyOwnedHostile(target)
                                || isOwnedPeddler(target)
                                || (target instanceof Player tp
                                        && (isInSafeZone(tp.getLocation())
                                                || (downedService != null && downedService.isDowned(tp.getUniqueId()))
                                                || (smokeStealthPredicate != null
                                                        && smokeStealthPredicate.test(tp.getUniqueId())))))) {
                    mob.setTarget(null);
                }
            }
            if (isInSafeZone(living.getLocation())) {
                if (living instanceof Mob mob) {
                    mob.setTarget(null);
                }
                Location home = minibossHomes.get(id);
                if (home != null && home.getWorld() != null && !isInSafeZone(home)) {
                    living.teleport(home);
                }
            }
        }
    }

    // ------------------------------------------------------------------ Bukkit Event Handlers

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        if (!isOwnedPeddler(event.getRightClicked())) {
            return;
        }
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        openPeddlerGuiFor(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerInteractAtEntity(PlayerInteractAtEntityEvent event) {
        if (!isOwnedPeddler(event.getRightClicked())) {
            return;
        }
        event.setCancelled(true);
    }

    private void openPeddlerGuiFor(Player player) {
        if (player == null || activeRunId == null || runService == null || !runService.isRunActive()) {
            return;
        }
        if (!runService.isActiveParticipant(player.getUniqueId()) || !worldService.isInRaid(player)) {
            return;
        }
        if (downedService != null && downedService.isDowned(player.getUniqueId())) {
            return;
        }
        RaidPeddlerGui.open(player, activeRunId, peddlerStockSnapshot());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof RaidPeddlerHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!holder.viewerId().equals(player.getUniqueId())) {
            return;
        }
        ClickType click = event.getClick();
        if (click != ClickType.LEFT && click != ClickType.RIGHT) {
            return;
        }
        if (event.getRawSlot() < 0 || event.getRawSlot() >= top.getSize()) {
            return;
        }
        String action = RaidPeddlerGui.readOfferAction(event.getCurrentItem());
        if (action == null || action.isBlank()) {
            return;
        }
        RaidLobbyGui.clickSound(player);
        if ("close".equals(action)) {
            player.closeInventory();
            return;
        }
        handlePeddlerOffer(player, action, holder.runId());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof RaidPeddlerHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityCombust(EntityCombustEvent event) {
        if (event instanceof EntityCombustByBlockEvent
                || event instanceof EntityCombustByEntityEvent) {
            return;
        }
        if (isOwnedEncounterEntity(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityTarget(EntityTargetLivingEntityEvent event) {
        LivingEntity target = event.getTarget();
        if (isOwnedPeddler(target)) {
            event.setCancelled(true);
            event.setTarget(null);
            return;
        }
        if (!isOwnedEncounterEntity(event.getEntity())) {
            return;
        }
        if (isOwnedPeddler(event.getEntity())) {
            event.setCancelled(true);
            event.setTarget(null);
            return;
        }
        if (target == null) {
            return;
        }
        if (!(target instanceof Player tp)
                || RaidMobService.isAnyOwnedHostile(target)
                || isInSafeZone(tp.getLocation())
                || (downedService != null && downedService.isDowned(tp.getUniqueId()))
                || (smokeStealthPredicate != null && smokeStealthPredicate.test(tp.getUniqueId()))) {
            event.setCancelled(true);
            event.setTarget(null);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityDamageLowest(EntityDamageEvent event) {
        if (isOwnedPeddler(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    /**
     * B-230 §3.2 gate applied to encounter minibosses: only an active participant of the same
     * run attacking from outside every safe zone may damage the miniboss. Attributable
     * indirect attacks (projectile shooter, tamed/owned pets) use the owner's position;
     * unattributable attacks are denied.
     */
    boolean isEncounterDamageAllowed(Entity victim, Entity damager) {
        if (victim == null || damager == null || !isOwnedMiniboss(victim)) {
            return false;
        }
        UUID attackerUuid = RaidBossService.resolvePlayerAttackerUuid(damager);
        if (attackerUuid == null) {
            return false;
        }
        String victimRunId = encounterRunId(victim);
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
        }
        if (downedService != null && downedService.isDowned(attackerUuid)) {
            return false;
        }
        Location attackerLoc = resolveEncounterAttackerLocation(damager, attackerUuid);
        return attackerLoc != null && !isInSafeZone(attackerLoc);
    }

    private Location resolveEncounterAttackerLocation(Entity damager, UUID attackerUuid) {
        Entity direct = RaidBossService.resolveDirectAttackerEntity(damager);
        if (direct instanceof Player player) {
            try {
                Location loc = player.getLocation();
                if (loc != null) {
                    return loc;
                }
            } catch (RuntimeException ignored) {
                // fall through to owner lookup
            }
        }
        if (attackerUuid != null && Bukkit.getServer() != null) {
            try {
                Player owner = Bukkit.getPlayer(attackerUuid);
                if (owner != null) {
                    Location loc = owner.getLocation();
                    if (loc != null) {
                        return loc;
                    }
                }
            } catch (RuntimeException ignored) {
                // fall through to direct entity location
            }
        }
        if (direct != null) {
            try {
                return direct.getLocation();
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityDamageByEntityLowest(EntityDamageByEntityEvent event) {
        Entity victim = event.getEntity();
        Entity attacker = RaidBossService.resolveDirectAttackerEntity(event.getDamager());
        if (isOwnedPeddler(victim) || isOwnedPeddler(attacker)) {
            event.setCancelled(true);
            return;
        }
        if (isOwnedMiniboss(victim) && !isEncounterDamageAllowed(victim, event.getDamager())) {
            event.setCancelled(true);
            return;
        }
        if (isOwnedMiniboss(attacker)) {
            if (RaidMobService.isAnyOwnedHostile(victim)) {
                event.setCancelled(true);
                return;
            }
            if (victim instanceof Player && isInSafeZone(victim.getLocation())) {
                event.setCancelled(true);
            }
        } else if (isOwnedMiniboss(victim) && RaidMobService.isAnyOwnedHostile(attacker)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamageByEntityHigh(EntityDamageByEntityEvent event) {
        if (!glassCannonActive) {
            return;
        }
        Entity victim = event.getEntity();
        Entity attacker = RaidBossService.resolveDirectAttackerEntity(event.getDamager());
        if (victim instanceof Player && isOwnedMiniboss(attacker)) {
            event.setDamage(event.getDamage() * RaidMutator.GLASS_CANNON_DAMAGE_MULTIPLIER);
        }
    }

    /**
     * B-230 G7-M40-07 (miniboss twin of RaidBossService): scale from the post-armor final
     * damage, preserving armor reduction, with the lethal final raised above remaining
     * physical health so armor cannot swallow the finishing blow.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamageHigh(EntityDamageEvent event) {
        Entity victim = event.getEntity();
        if (!(victim instanceof LivingEntity living) || !isOwnedMiniboss(victim)) {
            return;
        }
        double finalDamage = event.getFinalDamage();
        if (!Double.isFinite(finalDamage) || finalDamage <= 0.0) {
            return;
        }
        double virtualDamage = finalDamage;
        if (glassCannonActive) {
            virtualDamage *= RaidMutator.GLASS_CANNON_DAMAGE_MULTIPLIER;
        }
        PersistentDataContainer pdc = victim.getPersistentDataContainer();
        Double scale = pdc != null ? pdc.get(MOB_HP_SCALE_KEY, PersistentDataType.DOUBLE) : null;
        double desiredFinal = virtualDamage;
        if (scale != null && Double.isFinite(scale) && scale > 0.0 && scale < 1.0) {
            desiredFinal = virtualDamage * scale;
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
        if (!isOwnedMiniboss(victim)) {
            return;
        }
        RaidMvpTracker tracker = this.mvpTracker;
        if (tracker == null) {
            return;
        }
        UUID attackerId = RaidBossService.resolvePlayerAttackerUuid(event.getDamager());
        if (attackerId == null) {
            return;
        }
        lastPlayerAttackerByMiniboss.put(victim.getUniqueId(), attackerId);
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
        double virtualDamage =
                (scale != null && Double.isFinite(scale) && scale > 0.0 && scale < 1.0)
                        ? (rawFinal / scale)
                        : rawFinal;
        Player p = Bukkit.getServer() != null ? Bukkit.getPlayer(attackerId) : null;
        tracker.recordDamage(
                attackerId,
                p != null ? p.getName() : RaidLobbyService.resolvePlayerName(attackerId),
                virtualDamage);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntityDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (!isOwnedMiniboss(entity)) {
            return;
        }
        event.getDrops().clear();
        event.setDroppedExp(0);

        UUID id = entity.getUniqueId();
        activeMinibossUuids.remove(id);
        minibossHomes.remove(id);
        if (!paidEncounterUuids.add(id)) {
            return;
        }
        String runId = this.activeRunId;
        if (runId == null || !runId.equals(encounterRunId(entity))) {
            return;
        }
        if (runService == null || !runService.isRunActive()) {
            return;
        }
        UUID lastAttackerId = lastPlayerAttackerByMiniboss.remove(id);
        Player killer = entity.getKiller();
        RaidMvpTracker tracker = this.mvpTracker;
        if (tracker != null) {
            if (killer != null) {
                tracker.recordKill(killer.getUniqueId(), killer.getName());
            } else if (lastAttackerId != null) {
                Player resolved = Bukkit.getServer() != null ? Bukkit.getPlayer(lastAttackerId) : null;
                tracker.recordKill(
                        lastAttackerId,
                        resolved != null ? resolved.getName() : RaidLobbyService.resolvePlayerName(lastAttackerId));
            }
        }

        String kind = encounterKind(entity);
        SplittableRandom rng =
                new SplittableRandom(
                        RaidTreasureGenerator.mix64(
                                id.getMostSignificantBits()
                                        ^ id.getLeastSignificantBits()
                                        ^ activeSeed));
        int tierNum = tierNumber(activeTier);
        int highArtTier = Math.min(5, tierNum + 1);
        event.getDrops()
                .add(
                        RaidArtifactItems.createArtifact(
                                RaidArtifactCatalog.rollArtifact(highArtTier, rng), runId));
        event.getDrops().add(RaidWave4LootPopulator.rollRandomTactical(rng, runId));

        if (KIND_ABYSS_HUNTER.equals(kind)) {
            ItemStack key = RaidGimmickService.createRaidKey(runId, tierNum);
            if (key != null) {
                event.getDrops().add(key);
            }
            encounterLootBonus = Math.round((encounterLootBonus + ABYSS_HUNTER_LOOT_BONUS) * 100.0) / 100.0;
            notifyWorldPlayers(
                    entity.getWorld(),
                    "[深層ハンター討伐！] 戦利品倍率 +20% 獲得 ＆ レイド鍵・高ティア遺物をドロップ！",
                    NamedTextColor.GOLD);
        } else if (KIND_MIMIC.equals(kind)) {
            notifyWorldPlayers(
                    entity.getWorld(),
                    "[ミミック討伐！] 高ティア遺物と戦術物資をドロップ！",
                    NamedTextColor.GOLD);
        }
    }

    /**
     * B-230 G7-M40-06: a chunk unload keeps the (persistent) encounter entity tracked for
     * re-registration on load; any other non-death removal definitively untracks it.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityRemove(EntityRemoveEvent event) {
        Entity entity = event.getEntity();
        if (entity == null || !isOwnedEncounterEntity(entity)) {
            return;
        }
        UUID id = entity.getUniqueId();
        EntityRemoveEvent.Cause cause = event.getCause();
        if (cause == EntityRemoveEvent.Cause.UNLOAD) {
            boolean currentRun =
                    activeRunId == null || activeRunId.equals(encounterRunId(entity));
            if (currentRun) {
                unloadedEncounterUuids.add(id);
            } else {
                unloadedEncounterUuids.remove(id);
            }
            return;
        }
        if (cause == EntityRemoveEvent.Cause.DEATH) {
            return;
        }
        unloadedEncounterUuids.remove(id);
        if (isOwnedMiniboss(entity)) {
            activeMinibossUuids.remove(id);
            minibossHomes.remove(id);
            lastPlayerAttackerByMiniboss.remove(id);
        } else if (isOwnedPeddler(entity) && Objects.equals(peddlerUuid, id)) {
            peddlerUuid = null;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        World world = event.getWorld();
        if (world == null || !config.worldName().equals(world.getName())) {
            return;
        }
        String expectedRunId = this.activeRunId;
        for (Entity entity : List.copyOf(event.getEntities())) {
            if (entity == null || !isOwnedEncounterEntity(entity)) {
                continue;
            }
            UUID id = entity.getUniqueId();
            if (expectedRunId == null || !expectedRunId.equals(encounterRunId(entity))) {
                activeMinibossUuids.remove(id);
                minibossHomes.remove(id);
                lastPlayerAttackerByMiniboss.remove(id);
                unloadedEncounterUuids.remove(id);
                entity.remove();
                continue;
            }
            // Same active run: re-register uniquely (sets/maps keyed by UUID are idempotent).
            unloadedEncounterUuids.remove(id);
            entity.setPersistent(true);
            if (isOwnedMiniboss(entity)) {
                activeMinibossUuids.add(id);
                if (entity.getLocation() != null) {
                    minibossHomes.putIfAbsent(id, entity.getLocation().clone());
                }
            } else if (isOwnedPeddler(entity)) {
                peddlerUuid = id;
            }
        }
    }

    // ------------------------------------------------------------------ Helpers

    private void removeEncounterDisplays() {
        RaidDecorDisplayService decor = this.decorService;
        if (decor == null) {
            return;
        }
        decor.removeDynamicTag(PEDDLER_SIGN_TAG);
        for (GoldenChestState state : goldenChests.values()) {
            decor.removeDynamicTag(state.displayTag());
        }
    }

    private void closeAllPeddlerMenus() {
        if (Bukkit.getServer() == null) {
            return;
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p != null
                    && p.getOpenInventory() != null
                    && p.getOpenInventory().getTopInventory() != null
                    && p.getOpenInventory().getTopInventory().getHolder() instanceof RaidPeddlerHolder) {
                p.closeInventory();
            }
        }
    }

    private void refreshAllPeddlerMenus() {
        if (Bukkit.getServer() == null) {
            return;
        }
        Map<String, Integer> snapshot = peddlerStockSnapshot();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p != null
                    && p.getOpenInventory() != null
                    && p.getOpenInventory().getTopInventory() != null
                    && p.getOpenInventory().getTopInventory().getHolder() instanceof RaidPeddlerHolder) {
                RaidPeddlerGui.populateInventory(p.getOpenInventory().getTopInventory(), snapshot);
            }
        }
    }

    private void clearState() {
        activeWorld = null;
        activeRunId = null;
        activeTier = null;
        activePartySize = 1;
        activeSeed = 0L;
        bloodMoonActive = false;
        glassCannonActive = false;
        safeZones = List.of();
        peddlerUuid = null;
        peddlerCell = null;
        peddlerLocation = null;
        abyssHunterUuid = null;
        encounterLootBonus = 0.0;
        abyssHunterSpawned.set(false);
        goldenChests.clear();
        activeMinibossUuids.clear();
        unloadedEncounterUuids.clear();
        minibossHomes.clear();
        lastPlayerAttackerByMiniboss.clear();
        paidEncounterUuids.clear();
        synchronized (peddlerLock) {
            peddlerStockByOffer.clear();
        }
    }

    private boolean hasAnyPeddlerStock() {
        synchronized (peddlerLock) {
            for (Integer stock : peddlerStockByOffer.values()) {
                if (stock != null && stock > 0) {
                    return true;
                }
            }
            return false;
        }
    }

    private static boolean chestContainsRaidKey(World world, RaidChestSpec spec) {
        if (world == null || spec == null) {
            return false;
        }
        try {
            Block block = world.getBlockAt(spec.x(), spec.y(), spec.z());
            if (block != null && block.getState(false) instanceof Chest chest) {
                Inventory inv = chest.getBlockInventory();
                if (inv != null) {
                    for (ItemStack item : inv.getContents()) {
                        if (RaidGimmickService.isRaidKey(item)) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Mock/unloaded world safety
        }
        return false;
    }

    private void giveOrDrop(Player player, PlayerInventory inv, ItemStack... items) {
        if (inv == null || items == null || items.length == 0) {
            return;
        }
        Map<Integer, ItemStack> leftover = inv.addItem(items);
        if (leftover != null && !leftover.isEmpty() && player != null && player.getLocation() != null && player.getWorld() != null) {
            for (ItemStack extra : leftover.values()) {
                if (extra != null && !extra.getType().isAir()) {
                    try {
                        player.getWorld().dropItemNaturally(player.getLocation(), extra);
                    } catch (RuntimeException ex) {
                        plugin.getLogger()
                                .log(
                                        Level.WARNING,
                                        "Failed dropping peddler reward overflow for "
                                                + player.getName()
                                                + " (item type "
                                                + extra.getType()
                                                + ")",
                                        ex);
                    }
                }
            }
        }
    }

    private boolean isInSafeZone(Location loc) {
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

    private RaidCell resolveCellAt(RaidLayout layout, Location loc) {
        if (layout == null || loc == null) {
            return null;
        }
        int sepX = Math.max(1, layout.floorSeparationX());
        int floor = Math.floorDiv(loc.getBlockX(), sepX);
        if (floor < 0 || floor >= layout.floorCount()) {
            return null;
        }
        int stride = Math.max(1, layout.cellStride());
        int cx =
                Math.floorDiv(
                        loc.getBlockX()
                                - RaidCoordinates.floorOriginX(floor, sepX),
                        stride);
        int cz = Math.floorDiv(loc.getBlockZ(), stride);
        return layout.cellAt(floor, cx, cz);
    }

    private Location resolveMimicSpawnLocation(World world, Location chestLoc, Location playerLoc) {
        if (playerLoc != null && !isInSafeZone(playerLoc)) {
            if (chestLoc != null && chestLoc.getWorld() != null && chestLoc.getWorld().equals(playerLoc.getWorld())) {
                double mx = (chestLoc.getX() + 0.5 + playerLoc.getX()) * 0.5;
                double mz = (chestLoc.getZ() + 0.5 + playerLoc.getZ()) * 0.5;
                Location mid = new Location(world, mx, playerLoc.getY(), mz);
                if (!isInSafeZone(mid)) {
                    return mid;
                }
            }
            return playerLoc.clone();
        }
        return chestLoc != null
                ? chestLoc.clone().add(0.5, 0.2, 0.5)
                : new Location(world, 0.5, RaidCoordinates.playerFeetY(config.bottomFloorY()), 0.5);
    }

    private Location resolveHunterSpawnLocation(World world, RaidLayout layout, Location playerLoc) {
        RaidCell cell = resolveCellAt(layout, playerLoc);
        if (cell != null) {
            int stride = Math.max(1, layout.cellStride());
            int sepX = layout.floorSeparationX();
            Location center =
                    new Location(
                            world,
                            RaidCoordinates.cellCenterX(cell, stride, sepX),
                            RaidCoordinates.playerFeetY(config.bottomFloorY()),
                            RaidCoordinates.cellCenterZ(cell, stride));
            if (!isInSafeZone(center)) {
                return center;
            }
        }
        return playerLoc.clone();
    }

    private void acquireChunkTicket(World world, int chunkX, int chunkZ) {
        if (world == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        long key = (((long) chunkX) << 32) | (chunkZ & 0xFFFFFFFFL);
        if (encounterTicketedChunks.add(key)) {
            try {
                world.addPluginChunkTicket(chunkX, chunkZ, plugin);
            } catch (RuntimeException ex) {
                encounterTicketedChunks.remove(key);
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "Failed to acquire encounter chunk ticket (" + chunkX + "," + chunkZ + ")",
                                ex);
            }
        }
    }

    private void releaseChunkTickets(World world) {
        if (encounterTicketedChunks.isEmpty()) {
            return;
        }
        List<Long> keys = new ArrayList<>(encounterTicketedChunks);
        encounterTicketedChunks.clear();
        if (world == null || Bukkit.getServer() == null) {
            return;
        }
        for (long key : keys) {
            int cx = (int) (key >> 32);
            int cz = (int) key;
            try {
                world.removePluginChunkTicket(cx, cz, plugin);
            } catch (RuntimeException ignored) {}
        }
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

    private static int countEmptySlots(ItemStack[] storage) {
        if (storage == null) {
            return 0;
        }
        int empty = 0;
        for (ItemStack s : storage) {
            if (s == null || s.getType().isAir()) {
                empty++;
            }
        }
        return empty;
    }

    private static boolean deductOneAtSlot(
            PlayerInventory inv, int slot, String runId, long minValueMinor) {
        ItemStack stack = slot == -1 ? inv.getItemInOffHand() : inv.getItem(slot);
        if (RaidArtifactItems.readCurrentRunArtifactValueMinor(stack, runId) < minValueMinor
                || stack == null
                || stack.getAmount() < 1) {
            return false;
        }
        if (stack.getAmount() <= 1) {
            if (slot == -1) {
                inv.setItemInOffHand(null);
            } else {
                inv.setItem(slot, null);
            }
        } else {
            stack.setAmount(stack.getAmount() - 1);
            if (slot == -1) {
                inv.setItemInOffHand(stack);
            } else {
                inv.setItem(slot, stack);
            }
        }
        return true;
    }

    private static void insertOrReplaceTail(Inventory inv, ItemStack item, int fallbackSlot) {
        if (inv == null || item == null) {
            return;
        }
        for (int slot = 0; slot < inv.getSize(); slot++) {
            ItemStack cur = inv.getItem(slot);
            if (cur == null || cur.getType().isAir()) {
                inv.setItem(slot, item);
                return;
            }
        }
        if (fallbackSlot >= 0 && fallbackSlot < inv.getSize()) {
            inv.setItem(fallbackSlot, item);
        }
    }

    private static <T> void shuffleDeterministic(List<T> list, SplittableRandom rng) {
        for (int i = list.size() - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            Collections.swap(list, i, j);
        }
    }

    private static int tierNumber(RaidTier tier) {
        if (tier == null) {
            return 1;
        }
        return switch (tier) {
            case TIER_1 -> 1;
            case TIER_2 -> 2;
            case TIER_3 -> 3;
            case TIER_4 -> 4;
        };
    }

    private void safePlaySound(
            World world, Location loc, Sound sound, float volume, float pitch) {
        if (world == null || loc == null || Bukkit.getServer() == null || Bukkit.getVersion() == null) {
            return;
        }
        try {
            world.playSound(loc, sound, volume, pitch);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "Encounter sound failed: " + sound, ex);
        }
    }

    private static void notifyWorldPlayers(World world, String message, NamedTextColor color) {
        if (world == null) {
            return;
        }
        for (Player p : world.getPlayers()) {
            if (p != null && p.isOnline()) {
                p.sendActionBar(Component.text(message, color));
            }
        }
    }
}
