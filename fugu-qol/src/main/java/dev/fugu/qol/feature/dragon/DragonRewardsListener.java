package dev.fugu.qol.feature.dragon;

import dev.fugu.qol.QolConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.boss.DragonBattle;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EnderDragonChangePhaseEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.projectiles.ProjectileSource;

/**
 * Bukkit wiring for Q-16 (§4.4): two-step origin proof ({@code CreatureSpawnEvent} provisional →
 * next-tick confirmation), per-tick-end settlement pump ({@link #tickEnd()} — the commander
 * schedules it every tick), independent {@code total_healing} via {@code EntityRegainHealthEvent},
 * end-crystal 10 HP attribution through the settlement's same-tick crystal buffer, strict
 * 4-condition {@code Phase.DYING} entry with next-tick re-confirmation, sitting-death settlement,
 * and death/removal finalisation into the {@link DragonRewardsService} (perturbation inspection +
 * FROZEN payout dispatch). Excluded worlds, feature OFF, or closed intake skip every handler.
 */
public final class DragonRewardsListener implements Listener {

    private static final class Tracked {
        final String encounterId;
        final UUID dragonUuid;
        final UUID worldUuid;
        final DragonSettlement settlement;
        EnderDragon dragonRef;
        boolean originConfirmed;
        boolean finalized;
        long persistedHitSeq;
        /** Last hit version handed to the DB writer per hit_seq (append sent, or attribution UPDATE sent). */
        final Map<Long, DragonSettlement.HitRecord> sentHitBySeq = new ConcurrentHashMap<>();
        long dyingEnteredTick = Long.MIN_VALUE;

        Tracked(String encounterId, UUID dragonUuid, UUID worldUuid, DragonSettlement settlement, EnderDragon dragonRef) {
            this.encounterId = encounterId;
            this.dragonUuid = dragonUuid;
            this.worldUuid = worldUuid;
            this.settlement = settlement;
            this.dragonRef = dragonRef;
        }
    }

    private final Plugin plugin;
    private final DragonRewardsService service;
    private final Supplier<QolConfig> configSupplier;
    private final BooleanSupplier featureEnabled;
    private final BooleanSupplier intakeOpen;
    private final LongSupplier bootGenSupplier;
    private final Logger logger;

    /** End crystals spawn with 10 HP; the Bukkit {@code EnderCrystal} API exposes no health getter. */
    static final double CRYSTAL_FULL_HP = 10.0;

    private final Map<UUID, Tracked> byDragon = new ConcurrentHashMap<>();
    private final Map<UUID, Double> crystalRemainingHpByCrystal = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> crystalDestroyerByCrystal = new ConcurrentHashMap<>();
    private final Map<UUID, String> crystalEncounterByCrystal = new ConcurrentHashMap<>();
    private final Map<UUID, Long> dyingEnteredTickByDragon = new ConcurrentHashMap<>();

    public DragonRewardsListener(
            Plugin plugin,
            DragonRewardsService service,
            Supplier<QolConfig> configSupplier,
            BooleanSupplier featureEnabled,
            BooleanSupplier intakeOpen,
            LongSupplier bootGenSupplier) {
        this.plugin = plugin;
        this.service = Objects.requireNonNull(service, "service");
        this.configSupplier = configSupplier != null ? configSupplier : QolConfig::allDisabled;
        this.featureEnabled = featureEnabled != null ? featureEnabled : () -> config().featureEnabled(QolConfig.Feature.Q16_DRAGON_DMG);
        this.intakeOpen = intakeOpen != null ? intakeOpen : () -> false;
        this.bootGenSupplier = bootGenSupplier != null ? bootGenSupplier : () -> 0L;
        this.logger = plugin != null ? plugin.getLogger() : Logger.getLogger(DragonRewardsListener.class.getName());
    }

    /** Backwards-compatible snapshot constructor; prefer the {@code Supplier<QolConfig>} form. */
    public DragonRewardsListener(
            Plugin plugin,
            DragonRewardsService service,
            QolConfig config,
            BooleanSupplier featureEnabled,
            BooleanSupplier intakeOpen,
            LongSupplier bootGenSupplier) {
        this(plugin, service, config == null ? null : (Supplier<QolConfig>) () -> config,
                featureEnabled, intakeOpen, bootGenSupplier);
    }

    public DragonRewardsListener(Plugin plugin, DragonRewardsService service, QolConfig config, BooleanSupplier intakeOpen) {
        this(plugin, service, config, null, intakeOpen, null);
    }

    public DragonRewardsListener(Plugin plugin, DragonRewardsService service, Supplier<QolConfig> configSupplier, BooleanSupplier intakeOpen) {
        this(plugin, service, configSupplier, null, intakeOpen, null);
    }

    /** Fail-closed convenience: intake stays closed until the commander supplies the real gate. */
    public DragonRewardsListener(Plugin plugin, DragonRewardsService service, QolConfig config) {
        this(plugin, service, config, null, () -> false, null);
    }

    public DragonRewardsListener(Plugin plugin, DragonRewardsService service, Supplier<QolConfig> configSupplier) {
        this(plugin, service, configSupplier, null, () -> false, null);
    }

    private QolConfig config() {
        QolConfig current = null;
        try {
            current = configSupplier.get();
        } catch (Throwable ignored) {
            current = null;
        }
        return current == null ? QolConfig.allDisabled() : current;
    }

    public boolean isFeatureEnabled() {
        try {
            return featureEnabled.getAsBoolean();
        } catch (Throwable ex) {
            return false;
        }
    }

    private boolean gatesOpen(Entity entity) {
        if (!isFeatureEnabled() || !intakeOpen.getAsBoolean() || entity == null) {
            return false;
        }
        World worldRef = entity.getWorld();
        return worldRef != null && !config().isWorldExcluded(worldRef.getName());
    }

    // ---- origin (two-step) ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        if (event == null || !(event.getEntity() instanceof EnderDragon dragon)) {
            return;
        }
        double maxHealth = maxHealthOf(dragon);
        boolean freshFullHp = dragon.getHealth() >= maxHealth - DragonSettlement.EPS;
        // No synchronous isMainBattleDragon gate: Paper 26.2 sets battle.dragonUUID only
        // after this spawn event fires, so that check always fails here and the real battle
        // dragon would never be tracked. Provisional tracking is limited to DEFAULT spawns
        // at full HP with gates open; confirmOrigin (next tick) re-checks valid / alive /
        // main-battle identity before the durable origin flag is decided.
        if (!shouldProvisionallyTrackSpawn(event.getSpawnReason(), gatesOpen(dragon), freshFullHp)) {
            return;
        }
        Tracked tracked = provisionalTracked(dragon, maxHealth);
        // Next-tick origin confirmation (step 2): valid, alive, still the battle dragon.
        // Must be deferred past this event's tick (runNextTick, not runOnMain): Paper sets
        // battle.dragonUUID only after spawn-event delivery returns, so a same-tick confirm
        // would permanently record origin_verified=0.
        runNextTick(() -> confirmOrigin(tracked));
    }

    private Tracked provisionalTracked(EnderDragon dragon, double maxHealth) {
        UUID dragonUuid = dragon.getUniqueId();
        Tracked existing = byDragon.get(dragonUuid);
        if (existing != null) {
            existing.dragonRef = dragon;
            return existing;
        }
        String encounterId = UUID.randomUUID().toString();
        long nowMs = System.currentTimeMillis();
        DragonSettlement settlement = new DragonSettlement(
                encounterId, dragonUuid, dragon.getWorld().getUID(), bootGenSupplier.getAsLong(), maxHealth, maxHealth, nowMs);
        Tracked tracked = new Tracked(encounterId, dragonUuid, dragon.getWorld().getUID(), settlement, dragon);
        byDragon.put(dragonUuid, tracked);
        return tracked;
    }

    private void confirmOrigin(Tracked tracked) {
        if (tracked.originConfirmed || tracked.finalized) {
            return;
        }
        EnderDragon dragon = tracked.dragonRef;
        boolean confirmed = dragon != null
                && dragon.isValid()
                && !dragon.isDead()
                && isMainBattleDragon(dragon, true);
        tracked.originConfirmed = confirmed;
        long nowMs = System.currentTimeMillis();
        // Durable row first (origin flag is final here); buffered hits/crystals flush after it
        // through the single writer queue, so finalize later sees gapless durable rows.
        service.createEncounter(
                        tracked.encounterId,
                        tracked.dragonUuid,
                        tracked.worldUuid,
                        tracked.settlement.bootGen(),
                        confirmed,
                        !confirmed,
                        tracked.settlement.initialHp(),
                        tracked.settlement.startedMs())
                .whenComplete(
                        (v, ex) -> {
                            if (ex != null) {
                                logger.log(Level.WARNING, "ドラゴン遭遇の永続化に失敗しました: " + tracked.encounterId, ex);
                                return;
                            }
                            flushSettledHits(tracked);
                            for (DragonSettlement.CrystalRecord crystal : tracked.settlement.crystals()) {
                                appendCrystal(tracked, crystal);
                            }
                            service.persistTrackingTotals(tracked.encounterId, tracked.settlement, nowMs);
                        });
    }

    /**
     * Adopts dragons that already exist when the listener starts (pre-plugin dragons):
     * {@code origin_verified = 0}, {@code tracking_gap = 1} — they can only finalize INCOMPLETE.
     * The commander calls this at Stage B after registering the listener.
     */
    public void adoptExistingDragons() {
        if (!isFeatureEnabled() || !intakeOpen.getAsBoolean()) {
            return;
        }
        try {
            for (World worldRef : Bukkit.getWorlds()) {
                if (config().isWorldExcluded(worldRef.getName()) || worldRef.getEnvironment() != World.Environment.THE_END) {
                    continue;
                }
                DragonBattle battle = worldRef.getEnderDragonBattle();
                if (battle == null || battle.getEnderDragon() == null) {
                    continue;
                }
                adoptDragon(battle.getEnderDragon());
            }
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "既存ドラゴンの拾い上げに失敗しました", ex);
        }
    }

    private void adoptDragon(EnderDragon dragon) {
        if (dragon == null || byDragon.containsKey(dragon.getUniqueId()) || !isMainBattleDragon(dragon, false)) {
            return;
        }
        double maxHealth = maxHealthOf(dragon);
        Tracked tracked = provisionalTracked(dragon, maxHealth);
        tracked.originConfirmed = true; // adopted rows are created directly with origin_verified=0
        service.createEncounter(
                        tracked.encounterId,
                        tracked.dragonUuid,
                        tracked.worldUuid,
                        tracked.settlement.bootGen(),
                        false,
                        true,
                        tracked.settlement.initialHp(),
                        tracked.settlement.startedMs())
                .whenComplete(
                        (v, ex) -> {
                            if (ex != null) {
                                logger.log(Level.WARNING, "既存ドラゴン遭遇の永続化に失敗しました", ex);
                            }
                        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (event == null || event.getEntities() == null || !isFeatureEnabled() || !intakeOpen.getAsBoolean()) {
            return;
        }
        for (Entity entity : event.getEntities()) {
            if (!(entity instanceof EnderDragon dragon) || !gatesOpen(dragon)) {
                continue;
            }
            Tracked tracked = byDragon.get(dragon.getUniqueId());
            if (tracked == null) {
                adoptDragon(dragon);
            } else if (!tracked.finalized) {
                tracked.dragonRef = dragon;
                applyReloadGap(tracked, dragon);
            }
        }
    }

    private void applyReloadGap(Tracked tracked, EnderDragon dragon) {
        double liveTotal = Math.max(0.0, dragon.getHealth() + dragon.getAbsorptionAmount());
        double settled = tracked.settlement.settledAccountingHp();
        if (settled - liveTotal > DragonSettlement.EPS) {
            tracked.settlement.addUnexplainedDrop(settled - liveTotal);
        }
    }

    // ---- damage / healing / crystals ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        if (event == null || event.getEntity() == null) {
            return;
        }
        Entity victim = event.getEntity();
        if (victim instanceof EnderDragon dragon) {
            handleDragonDamage(event, dragon);
        } else if (victim instanceof EnderCrystal crystal) {
            handleCrystalDamage(event, crystal);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event == null || event instanceof EntityDamageByEntityEvent || event.getEntity() == null) {
            return; // by-entity cases are handled above (no double buffering)
        }
        Entity victim = event.getEntity();
        if (victim instanceof EnderDragon dragon) {
            handleDragonDamage(event, dragon);
        } else if (victim instanceof EnderCrystal crystal) {
            // Non-entity crystal damage: same lethal tracking, unknown attribution.
            Tracked tracked = trackedInWorld(crystal.getWorld());
            if (tracked != null && gatesOpen(crystal)) {
                double remainingBefore =
                        crystalRemainingHpByCrystal.getOrDefault(crystal.getUniqueId(), CRYSTAL_FULL_HP);
                if (!isLethalCrystalHit(remainingBefore, 0.0, event.getFinalDamage())) {
                    crystalRemainingHpByCrystal.put(
                            crystal.getUniqueId(), Math.max(0.0, remainingBefore - Math.max(0.0, event.getFinalDamage())));
                } else {
                    crystalRemainingHpByCrystal.remove(crystal.getUniqueId());
                    recordCrystal(tracked, crystal.getUniqueId(), null);
                }
            }
        }
    }

    /**
     * Pre-damage accounting totals at {@code MONITOR} priority: Bukkit has not applied the damage
     * yet, so the live HP/absorption read in the handler is the <em>before</em> side.
     * {@code beforeTotal = currentHp + absorption},
     * {@code afterTotal = max(0, beforeTotal - finalDamage)} (absorption included on both sides).
     */
    static double damageBeforeTotal(double currentHp, double absorptionBefore) {
        return Math.max(0.0, currentHp + Math.max(0.0, absorptionBefore));
    }

    static double damageAfterTotal(double beforeTotal, double finalDamage) {
        return Math.max(0.0, beforeTotal - Math.max(0.0, finalDamage));
    }

    /** Absorption remaining after a hit of {@code finalDamage} lands on {@code absorptionBefore}. */
    static double absorptionAfterDamage(double absorptionBefore, double finalDamage) {
        return Math.max(0.0, Math.max(0.0, absorptionBefore) - Math.max(0.0, finalDamage));
    }

    /** Post-heal HP derived from the pre-heal live HP seen at {@code MONITOR} (damage/heal not yet applied). */
    static double regainAfterHp(double healthBefore, double healAmount, double maxHealth) {
        double cap = Double.isFinite(maxHealth) && maxHealth > 0.0 ? maxHealth : Double.POSITIVE_INFINITY;
        return Math.max(0.0, Math.min(cap, Math.max(0.0, healthBefore) + Math.max(0.0, healAmount)));
    }

    /** Crystal lethal check at {@code MONITOR}: the hit kills iff {@code finalDamage >= currentTotal - ε}. */
    static boolean isLethalCrystalHit(double currentHp, double absorptionBefore, double finalDamage) {
        return Math.max(0.0, finalDamage) >= damageBeforeTotal(currentHp, absorptionBefore) - DragonSettlement.EPS;
    }

    /**
     * Synchronous spawn gate for provisional tracking (pure). Only {@code DEFAULT} spawns
     * (fight creation) with gates open at fresh full HP are provisionally tracked; summoned
     * or placed dragons never are. Main-battle identity is deliberately not required here —
     * Paper sets {@code battle.dragonUUID} only after the spawn event — and is decided by
     * the next-tick {@link #confirmOrigin} instead.
     */
    static boolean shouldProvisionallyTrackSpawn(
            CreatureSpawnEvent.SpawnReason reason, boolean gatesOpen, boolean freshFullHp) {
        return reason == CreatureSpawnEvent.SpawnReason.DEFAULT && gatesOpen && freshFullHp;
    }

    private void handleDragonDamage(EntityDamageEvent event, EnderDragon dragon) {
        if (!gatesOpen(dragon)) {
            return;
        }
        Tracked tracked = byDragon.get(dragon.getUniqueId());
        if (tracked == null || tracked.finalized) {
            return;
        }
        tracked.dragonRef = dragon;
        UUID actor = null;
        if (event instanceof EntityDamageByEntityEvent byEntity) {
            actor = resolveDamager(byEntity.getDamager());
            // A null actor here is resolved by the settlement against its same-tick crystal
            // buffer (crystal feedback/explosion attribution, 10 HP of effective drop).
        }
        // MONITOR: live HP/absorption are still the PRE-damage values (damage applies after dispatch).
        double finalDamage = Math.max(0.0, event.getFinalDamage());
        double beforeTotal = damageBeforeTotal(dragon.getHealth(), safeAbsorption(dragon));
        double afterTotal = damageAfterTotal(beforeTotal, finalDamage);
        double absorptionAfter = absorptionAfterDamage(safeAbsorption(dragon), finalDamage);
        tracked.settlement.bufferDamage(
                actor,
                event.getFinalDamage(),
                beforeTotal,
                afterTotal,
                absorptionAfter,
                currentTick(),
                event,
                event.getCause() == null ? "" : event.getCause().name());
    }

    private void handleCrystalDamage(EntityDamageByEntityEvent event, EnderCrystal crystal) {
        if (!gatesOpen(crystal)) {
            return;
        }
        Tracked tracked = trackedInWorld(crystal.getWorld());
        if (tracked == null) {
            return;
        }
        UUID destroyer = resolveDamager(event.getDamager());
        // Remember the latest damager for chain attribution even on non-lethal hits (the lethal
        // hit or the removal event may come from a different event shape later in the tick).
        if (destroyer != null) {
            crystalDestroyerByCrystal.put(crystal.getUniqueId(), destroyer);
        }
        crystalEncounterByCrystal.put(crystal.getUniqueId(), tracked.encounterId);
        // Lethal judgement: EnderCrystal exposes no HP getter, so remaining HP (spawn 10.0) is
        // tracked across hits. A non-lethal hit only deducts; the lethal hit records the break.
        double remainingBefore = crystalRemainingHpByCrystal.getOrDefault(crystal.getUniqueId(), CRYSTAL_FULL_HP);
        if (!isLethalCrystalHit(remainingBefore, 0.0, event.getFinalDamage())) {
            crystalRemainingHpByCrystal.put(
                    crystal.getUniqueId(), Math.max(0.0, remainingBefore - Math.max(0.0, event.getFinalDamage())));
            return;
        }
        crystalRemainingHpByCrystal.remove(crystal.getUniqueId());
        recordCrystal(tracked, crystal.getUniqueId(), destroyer);
    }

    private void recordCrystal(Tracked tracked, UUID crystalUuid, UUID destroyerOrNull) {
        UUID effectiveDestroyer = destroyerOrNull != null ? destroyerOrNull : crystalDestroyerByCrystal.get(crystalUuid);
        long tick = currentTick();
        if (tracked.settlement.recordCrystalBreak(crystalUuid, effectiveDestroyer, tick)) {
            // Chain attribution: a same-tick unknown hit buffered before this break (explosion
            // feedback arriving first) is rewritten to the crystal destroyer.
            tracked.settlement.retroactivelyAttributeCrystal(crystalUuid, effectiveDestroyer, tick);
            flushSettledHits(tracked);
            DragonSettlement.CrystalRecord record =
                    tracked.settlement.crystals().stream()
                            .filter(c -> c.crystalUuid().equals(crystalUuid))
                            .findFirst()
                            .orElse(null);
            if (record != null) {
                appendCrystal(tracked, record);
            }
        }
    }

    private void appendCrystal(Tracked tracked, DragonSettlement.CrystalRecord crystal) {
        if (!tracked.originConfirmed) {
            return; // flushed wholesale once the encounter row exists (confirmOrigin)
        }
        service.appendCrystal(tracked.encounterId, crystal)
                .whenComplete(
                        (v, ex) -> {
                            if (ex != null) {
                                logger.log(Level.WARNING, "エンドクリスタル破壊の永続化に失敗しました: " + tracked.encounterId, ex);
                            }
                        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRegainHealth(EntityRegainHealthEvent event) {
        if (event == null || !(event.getEntity() instanceof EnderDragon dragon) || !gatesOpen(dragon)) {
            return;
        }
        Tracked tracked = byDragon.get(dragon.getUniqueId());
        if (tracked == null || tracked.finalized) {
            return;
        }
        tracked.dragonRef = dragon;
        // Independent total_healing: at MONITOR the live HP is still PRE-heal, so derive the
        // post-heal HP from it (heal applies after dispatch), never read it as already healed.
        // The settlement settles the pending hit first and advances settledAccountingHp by the
        // applied heal, so tick-end can never double-count it.
        double afterHp = regainAfterHp(dragon.getHealth(), event.getAmount(), maxHealthOf(dragon));
        tracked.settlement.onRegainHealth(event.getAmount(), afterHp, safeAbsorption(dragon));
        flushSettledHits(tracked);
        if (tracked.originConfirmed) {
            service.persistTrackingTotals(tracked.encounterId, tracked.settlement, System.currentTimeMillis());
        }
    }

    // ---- Phase.DYING (strict 4 conditions inside the settlement) ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDragonChangePhase(EnderDragonChangePhaseEvent event) {
        if (event == null || event.getEntity() == null || !gatesOpen(event.getEntity())) {
            return;
        }
        if (event.getNewPhase() != EnderDragon.Phase.DYING) {
            return;
        }
        EnderDragon dragon = event.getEntity();
        Tracked tracked = byDragon.get(dragon.getUniqueId());
        if (tracked == null || tracked.finalized) {
            return;
        }
        tracked.dragonRef = dragon;
        Object lastDamageCauseRef = dragon.getLastDamageCause();
        boolean pendingConfirm = tracked.settlement.enterDying(currentTick(), dragon.getHealth(), lastDamageCauseRef);
        if (pendingConfirm) {
            tracked.dyingEnteredTick = currentTick();
            dyingEnteredTickByDragon.put(dragon.getUniqueId(), currentTick());
        }
    }

    // ---- death / removal ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        if (event == null || !(event.getEntity() instanceof EnderDragon dragon) || !gatesOpen(dragon)) {
            return;
        }
        Tracked tracked = byDragon.get(dragon.getUniqueId());
        if (tracked == null) {
            return;
        }
        tracked.dragonRef = dragon;
        finalizeFromDeath(tracked, Math.max(0.0, dragon.getHealth()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityRemove(EntityRemoveEvent event) {
        if (event == null || event.getEntity() == null) {
            return;
        }
        Entity entity = event.getEntity();
        if (entity instanceof EnderCrystal crystal) {
            if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
                return;
            }
            String encounterId = crystalEncounterByCrystal.get(crystal.getUniqueId());
            Tracked tracked = encounterId == null ? trackedInWorld(crystal.getWorld()) : trackedByEncounter(encounterId);
            if (tracked != null && gatesOpen(crystal)) {
                UUID destroyer = crystalDestroyerByCrystal.get(crystal.getUniqueId());
                recordCrystal(tracked, crystal.getUniqueId(), destroyer);
            }
            crystalDestroyerByCrystal.remove(crystal.getUniqueId());
            crystalEncounterByCrystal.remove(crystal.getUniqueId());
            crystalRemainingHpByCrystal.remove(crystal.getUniqueId());
            return;
        }
        if (entity instanceof EnderDragon dragon) {
            if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
                return; // tracked settlement survives unload; EntitiesLoad applies the reload gap
            }
            if (!gatesOpen(dragon)) {
                return; // same gate as every other handler: feature OFF / intake closed / excluded world
            }
            Tracked tracked = byDragon.get(dragon.getUniqueId());
            if (tracked != null && !tracked.finalized) {
                // Plugin removal without a death event: settle as death so nothing is lost.
                finalizeFromDeath(tracked, 0.0);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        // Crystal explosion confirmation: crystals in the blast that belong to the tracked
        // battle record an unknown-attribution break unless a destroyer was already recorded.
        if (event == null || event.blockList() == null || event.getLocation() == null || event.getLocation().getWorld() == null) {
            return;
        }
        Tracked tracked = trackedInWorld(event.getLocation().getWorld());
        if (tracked == null || !gatesOpen(event.getEntity())) {
            return;
        }
        // The exploding entity itself: only crystal explosions carry break attribution.
        if (event.getEntity() instanceof EnderCrystal crystal) {
            UUID destroyer = crystalDestroyerByCrystal.get(crystal.getUniqueId());
            recordCrystal(tracked, crystal.getUniqueId(), destroyer);
        }
    }

    private void finalizeFromDeath(Tracked tracked, double liveHpAfterDeath) {
        if (tracked.finalized) {
            return;
        }
        tracked.finalized = true;
        tracked.settlement.onDeath(currentTick(), liveHpAfterDeath);
        if (!tracked.originConfirmed) {
            confirmOrigin(tracked);
        }
        flushSettledHits(tracked);
        long nowMs = System.currentTimeMillis();
        service.persistTrackingTotals(tracked.encounterId, tracked.settlement, nowMs)
                .whenComplete(
                        (v, ex) -> {
                            service.finalizeEncounter(
                                            tracked.encounterId,
                                            tracked.settlement,
                                            tracked.worldUuid,
                                            tracked.settlement.bootGen(),
                                            System.currentTimeMillis())
                                    .thenCompose(
                                            result -> Boolean.TRUE.equals(result.frozen())
                                                    ? service.createPayoutsAndDispatch(tracked.encounterId, System.currentTimeMillis())
                                                    : java.util.concurrent.CompletableFuture.completedFuture(null))
                                    .whenComplete(
                                            (dispatch, dispatchEx) -> {
                                                if (dispatchEx != null) {
                                                    logger.log(Level.WARNING, "ドラゴン精算/報酬振分に失敗しました: " + tracked.encounterId, dispatchEx);
                                                }
                                                byDragon.remove(tracked.dragonUuid, tracked);
                                                dyingEnteredTickByDragon.remove(tracked.dragonUuid);
                                            });
                        });
    }

    // ---- tick-end pump (commander schedules every tick) ----

    /**
     * Tick-end settlement for every tracked dragon: next-tick DYING re-confirmation first, then
     * {@code settleTickEnd} (suppressed while dying), durable hit flush and totals persistence.
     * Safe to call when intake is closed (tracked encounters simply do not advance).
     */
    public void tickEnd() {
        if (!isFeatureEnabled() || !intakeOpen.getAsBoolean()) {
            return;
        }
        long tick = currentTick();
        for (Tracked tracked : new ArrayList<>(byDragon.values())) {
            if (tracked.finalized) {
                continue;
            }
            EnderDragon dragon = tracked.dragonRef;
            if (dragon == null) {
                continue;
            }
            // DYING re-confirmation strictly on a later tick than the phase event.
            Long enteredTick = dyingEnteredTickByDragon.get(tracked.dragonUuid);
            if (enteredTick != null && tick > enteredTick.longValue()) {
                boolean actualDying = false;
                try {
                    actualDying = dragon.isValid() && dragon.getPhase() == EnderDragon.Phase.DYING;
                } catch (Throwable ignored) {
                    actualDying = false;
                }
                tracked.settlement.confirmDying(actualDying);
                dyingEnteredTickByDragon.remove(tracked.dragonUuid);
                tracked.dyingEnteredTick = Long.MIN_VALUE;
            }
            if (!dragon.isValid() || dragon.isDead()) {
                continue;
            }
            tracked.settlement.settleTickEnd(dragon.getHealth(), safeAbsorption(dragon));
            flushSettledHits(tracked);
            if (tracked.originConfirmed) {
                service.persistTrackingTotals(tracked.encounterId, tracked.settlement, System.currentTimeMillis())
                        .whenComplete(
                                (v, ex) -> {
                                    if (ex != null) {
                                        logger.log(Level.WARNING, "ドラゴン精算合計の永続化に失敗しました: " + tracked.encounterId, ex);
                                    }
                                });
            }
        }
    }

    private void flushSettledHits(Tracked tracked) {
        if (!tracked.originConfirmed) {
            return;
        }
        for (DragonSettlement.HitRecord hit : tracked.settlement.hits()) {
            DragonSettlement.HitRecord sent = tracked.sentHitBySeq.get(hit.hitSeq());
            if (sent == null) {
                // First time this seq is handed to the writer: append carries the current
                // attribution (a retroactive rewrite before the first flush needs no UPDATE).
                tracked.sentHitBySeq.put(hit.hitSeq(), hit);
                if (hit.hitSeq() > tracked.persistedHitSeq) {
                    tracked.persistedHitSeq = hit.hitSeq();
                }
                service.appendHit(hit)
                        .whenComplete(
                                (v, ex) -> {
                                    if (ex != null) {
                                        logger.log(Level.WARNING, "ドラゴンダメージ明細の永続化に失敗しました: " + tracked.encounterId, ex);
                                    }
                                });
            } else if (!sameDurableAttribution(sent, hit)) {
                // Retroactive crystal attribution rewrote an already-appended hit (e.g. a
                // regain/tick-end flush persisted it UNKNOWN earlier in the same tick):
                // UPDATE the durable row. Writer FIFO keeps append -> update ordering, and
                // finalize re-verifies every row against the settlement before FROZEN.
                tracked.sentHitBySeq.put(hit.hitSeq(), hit);
                service.updateHitAttribution(hit)
                        .whenComplete(
                                (v, ex) -> {
                                    if (ex != null) {
                                        logger.log(Level.WARNING, "ドラゴンダメージ明細の遡及帰属の永続化に失敗しました: " + tracked.encounterId, ex);
                                    }
                                });
            }
        }
    }

    private static boolean sameDurableAttribution(DragonSettlement.HitRecord a, DragonSettlement.HitRecord b) {
        return Objects.equals(a.actorUuid(), b.actorUuid())
                && a.kind() == b.kind()
                && Math.abs(a.effectiveHpDrop() - b.effectiveHpDrop()) <= DragonSettlement.EPS;
    }

    // ---- helpers ----

    private Tracked trackedInWorld(World worldRef) {
        if (worldRef == null) {
            return null;
        }
        for (Tracked tracked : byDragon.values()) {
            if (tracked.worldUuid.equals(worldRef.getUID()) && !tracked.finalized) {
                return tracked;
            }
        }
        return null;
    }

    private Tracked trackedByEncounter(String encounterId) {
        for (Tracked tracked : byDragon.values()) {
            if (tracked.encounterId.equals(encounterId)) {
                return tracked;
            }
        }
        return null;
    }

    private boolean isMainBattleDragon(EnderDragon dragon, boolean requireRespawnNone) {
        try {
            World worldRef = dragon.getWorld();
            if (worldRef == null || worldRef.getEnvironment() != World.Environment.THE_END) {
                return false;
            }
            DragonBattle battle = dragon.getDragonBattle();
            if (battle == null) {
                battle = worldRef.getEnderDragonBattle();
            }
            if (battle == null || battle.getEnderDragon() == null) {
                return false;
            }
            if (!battle.getEnderDragon().getUniqueId().equals(dragon.getUniqueId())) {
                return false;
            }
            return !requireRespawnNone || battle.getRespawnPhase() == DragonBattle.RespawnPhase.NONE;
        } catch (Throwable ex) {
            return false;
        }
    }

    /**
     * Damage-source resolution (§4.4): direct player, projectile shooter player, primed-TNT
     * source player. Anything else (including end crystals) returns {@code null} and is resolved
     * by the settlement's crystal buffer / unknown bucket.
     */
    static UUID resolveDamager(Entity damager) {
        if (damager instanceof Player player) {
            return player.getUniqueId();
        }
        if (damager instanceof Projectile projectile) {
            ProjectileSource shooter = projectile.getShooter();
            if (shooter instanceof Player player) {
                return player.getUniqueId();
            }
            if (shooter instanceof Entity entity) {
                return resolveDamager(entity);
            }
            return null;
        }
        if (damager instanceof TNTPrimed tnt) {
            Entity source = tnt.getSource();
            if (source instanceof Player player) {
                return player.getUniqueId();
            }
            return source == null ? null : resolveDamager(source);
        }
        if (damager instanceof Tameable tameable && tameable.getOwner() instanceof Player player) {
            return player.getUniqueId();
        }
        return null;
    }

    private static double maxHealthOf(LivingEntity entity) {
        try {
            var attribute = entity.getAttribute(Attribute.MAX_HEALTH);
            if (attribute != null) {
                return attribute.getValue();
            }
        } catch (Throwable ignored) {
            // fall through to getMaxHealth
        }
        try {
            return entity.getMaxHealth();
        } catch (Throwable ignored) {
            return Math.max(1.0, entity.getHealth());
        }
    }

    private static double safeAbsorption(LivingEntity entity) {
        try {
            return Math.max(0.0, entity.getAbsorptionAmount());
        } catch (Throwable ex) {
            return 0.0;
        }
    }

    private long currentTick() {
        try {
            return Bukkit.getServer().getCurrentTick();
        } catch (Throwable ex) {
            return 0L;
        }
    }

    private void runOnMain(Runnable task) {
        if (plugin == null || Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    /**
     * Schedules {@code task} for the NEXT tick unconditionally (unlike {@link #runOnMain},
     * which runs inline on the primary thread). Used for spawn origin confirmation: Paper
     * records {@code battle.dragonUUID} only after the spawn event returns, so confirming
     * in the same tick would permanently {@code origin_verified=0}. The plugin-less
     * fallback (unit tests) runs inline; scheduling failures fail closed (logged, dropped).
     */
    private void runNextTick(Runnable task) {
        if (plugin == null) {
            task.run();
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "次tick実行の予約に失敗しました", ex);
        }
    }

    /** Diagnostics for tests/the commander: currently tracked dragon UUIDs. */
    public java.util.Set<UUID> trackedDragonUuids() {
        return java.util.Set.copyOf(byDragon.keySet());
    }
}
