package dev.fugu.qol.feature.concrete;

import dev.fugu.qol.feature.concrete.ConcreteMixerPorts.ProtectionVerdict;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.ItemDespawnEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Bukkit wiring for Q-10 (§3.1 Q-10): right-click cauldron ({@code HIGHEST}), thrown-powder
 * registration ({@code MONITOR}) + 1-tick landing poll over tracked entities only, LOWEST hold
 * protection, restart flag re-application on {@code EntitiesLoadEvent(MONITOR)}, and the
 * {@code NORMAL}/{@code MONITOR} pickup-channel observation. The commander registers this
 * listener and schedules {@link #tickTrackedLanding()} every tick.
 */
public final class ConcreteMixerListener implements Listener {

    public static final NamespacedKey QOL_OP_ID_KEY =
            java.util.Objects.requireNonNull(NamespacedKey.fromString("fuguqol:last_qol_op_id"));
    public static final NamespacedKey QOL_OP_GEN_KEY =
            java.util.Objects.requireNonNull(NamespacedKey.fromString("fuguqol:last_qol_op_gen"));

    private record PendingPickup(
            String opId, UUID playerUuid, int beforeAmount, Map<String, Long> bagBefore, String resultMaterial, long resultBefore) {}

    private final Plugin plugin;
    private final ConcreteMixerService service;
    private final ConcreteMixerPorts.Ports ports;
    private final ConcreteMixerService.DatVerificationPort datPort;
    private final Function<UUID, UUID> sessionSupplier;
    private volatile ApplyStartedRegistry applyStartedRegistry;
    private final AtomicLong opSequence = new AtomicLong(1_000_000L);
    private final AtomicLong sourceGenSequence = new AtomicLong(1L);
    private final Map<String, PendingPickup> pendingPickups = new ConcurrentHashMap<>();
    /** Ops whose LIVE_APPLIED transition is durable in memory (shutdown hold-release set). */
    private final Set<String> liveAppliedOps = ConcurrentHashMap.newKeySet();
    /** Ops quarantined or rolled back in memory (terminal; shutdown hold-release set). */
    private final Set<String> terminalOps = ConcurrentHashMap.newKeySet();

    public ConcreteMixerListener(
            Plugin plugin,
            ConcreteMixerService service,
            ConcreteMixerPorts.Ports ports,
            ConcreteMixerService.DatVerificationPort datPort) {
        this(plugin, service, ports, datPort, null, null);
    }

    public ConcreteMixerListener(Plugin plugin, ConcreteMixerService service, ConcreteMixerPorts.Ports ports) {
        this(plugin, service, ports, null, null, null);
    }

    /**
     * Session-bound constructor: {@code sessionSupplier} resolves the <em>real login session
     * UUID</em> for a player (never the player UUID itself). Reservations record it as
     * {@code session_id} and every post-DB-response apply re-verifies it before any
     * {@code .dat} verification. A {@code null} supplier (or a {@code null} resolution) fails
     * closed: no reservation is made.
     */
    public ConcreteMixerListener(
            Plugin plugin,
            ConcreteMixerService service,
            ConcreteMixerPorts.Ports ports,
            ConcreteMixerService.DatVerificationPort datPort,
            Function<UUID, UUID> sessionSupplier) {
        this(plugin, service, ports, datPort, sessionSupplier, null);
    }

    /** Full constructor: login-session binding plus {@link ApplyStartedRegistry} wiring. */
    public ConcreteMixerListener(
            Plugin plugin,
            ConcreteMixerService service,
            ConcreteMixerPorts.Ports ports,
            ConcreteMixerService.DatVerificationPort datPort,
            Function<UUID, UUID> sessionSupplier,
            ApplyStartedRegistry applyStartedRegistry) {
        this.plugin = plugin;
        this.service = java.util.Objects.requireNonNull(service, "service");
        this.ports = ports == null ? ConcreteMixerPorts.Ports.failClosed() : ports;
        this.datPort = datPort == null ? (player, material) -> new ConcreteMixerService.DatResult(false, 0, false) : datPort;
        this.sessionSupplier = sessionSupplier;
        this.applyStartedRegistry = applyStartedRegistry;
    }

    /** Late-wires the shared apply-started registry (Fix-B alternative to the constructor). */
    public void setApplyStartedRegistry(ApplyStartedRegistry applyStartedRegistry) {
        this.applyStartedRegistry = applyStartedRegistry;
    }

    public ApplyStartedRegistry applyStartedRegistry() {
        return applyStartedRegistry;
    }

    /** Current real login session for {@code playerUuid}, or {@code null} when unbound/unknown. */
    UUID currentSessionId(UUID playerUuid) {
        if (sessionSupplier == null || playerUuid == null) {
            return null;
        }
        try {
            return sessionSupplier.apply(playerUuid);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** True only when both session ids are present and equal (null never matches). */
    public static boolean sessionMatches(UUID opSessionId, UUID currentSessionId) {
        return opSessionId != null && opSessionId.equals(currentSessionId);
    }

    /** Marks the irreversible physical apply as started (Step 2c blind-rollback guard). */
    void beginApply(String opId) {
        ApplyStartedRegistry registry = applyStartedRegistry;
        if (registry != null) {
            registry.markApplyStarted(opId);
        }
    }

    /** Clears the apply-started mark; call ONLY after the durable transition succeeded. */
    void completeApplyDurable(String opId) {
        ApplyStartedRegistry registry = applyStartedRegistry;
        if (registry != null) {
            registry.clearApplyStarted(opId);
        }
    }

    private void quarantineAndTrack(String opId, String note) {
        if (opId != null) {
            terminalOps.add(opId);
        }
        service.store().quarantineTx(opId, note, System.currentTimeMillis());
    }

    private void rollbackThrowInTracked(String opId) {
        if (opId != null) {
            terminalOps.add(opId);
        }
        service.store().rollbackThrowInTx(opId, System.currentTimeMillis());
    }

    // ---- right-click ----

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onRightClickCauldron(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Block clicked = event.getClickedBlock();
        Player player = event.getPlayer();
        if (clicked == null || player == null || !player.isOnline()) {
            return;
        }
        if (clicked.getType() != Material.WATER_CAULDRON) {
            return;
        }
        ItemStack held = event.getItem();
        if (held == null || held.isEmpty() || !ConcretePowder.isConcretePowder(held.getType().name())) {
            return;
        }
        int level = ConcretePowder.waterLevelOf(clicked.getBlockData().getAsString());
        if (level < 1) {
            return;
        }
        String resultMaterial = ConcretePowder.resultMaterialFor(held.getType().name()).orElse(null);
        if (resultMaterial == null) {
            return;
        }
        int totalPowder = totalCount(player, held.getType().name());
        int capacity = inventoryCapacity(player, resultMaterial);
        String opId = UUID.randomUUID().toString();
        long opGen = opSequence.incrementAndGet();
        var plan =
                service.planRightClick(
                        clicked.getWorld().getUID(),
                        clicked.getWorld().getName(),
                        clicked.getX(),
                        clicked.getY(),
                        clicked.getZ(),
                        player.getUniqueId(),
                        held.getType().name(),
                        totalPowder,
                        clicked.getBlockData().getAsString(),
                        capacity,
                        opId,
                        opGen);
        if (plan.isEmpty()) {
            return;
        }
        // Bind the real login session BEFORE cancelling vanilla / reserving. An unbound
        // session fails closed with the vanilla interaction completely untouched.
        UUID opSessionId = currentSessionId(player.getUniqueId());
        if (opSessionId == null) {
            return;
        }
        // Only a fully gated plan may cancel vanilla behaviour.
        event.setCancelled(true);
        String worldFolderRelpath = worldFolderRelpath(clicked.getWorld());
        String resultDropUuid = plan.get().dropPlan().dropped() > 0 ? UUID.randomUUID().toString() : null;
        var reservation =
                service.reserveRightClick(
                        clicked.getWorld().getUID(),
                        clicked.getWorld().getName(),
                        clicked.getX(),
                        clicked.getY(),
                        clicked.getZ(),
                        player.getUniqueId(),
                        opSessionId.toString(),
                        held.getType().name(),
                        totalPowder,
                        clicked.getBlockData().getAsString(),
                        capacity,
                        opId,
                        opGen,
                        1L,
                        worldFolderRelpath,
                        resultDropUuid,
                        System.currentTimeMillis());
        reservation.whenComplete(
                (planned, ex) -> {
                    if (ex != null || planned == null || planned.isEmpty()) {
                        runOnMain(() -> quarantineAndTrack(opId, "right-click reservation failed"));
                        return;
                    }
                    runOnMain(() -> applyRightClick(player, clicked, plan.get(), resultDropUuid, opSessionId));
                });
    }

    private void applyRightClick(Player player, Block clicked, ConcreteMixerService.RightClickPlan plan, String resultDropUuid, UUID opSessionId) {
        // ---- DB-response re-authorization on the main thread (fresh gates, zero mutation on mismatch) ----
        if (player == null || !player.isOnline() || player.isDead() || clicked == null) {
            quarantineAndTrack(plan.opId(), "player offline/dead before right-click apply");
            return;
        }
        if (plan.playerUuid() != null && !plan.playerUuid().equals(player.getUniqueId())) {
            quarantineAndTrack(plan.opId(), "actor mismatch before right-click apply");
            return;
        }
        // Login-session binding: the session that reserved this op must still be current.
        if (!sessionMatches(opSessionId, currentSessionId(player.getUniqueId()))) {
            quarantineAndTrack(plan.opId(), "login session changed before right-click apply");
            return;
        }
        if (clicked.getType() != Material.WATER_CAULDRON) {
            quarantineAndTrack(plan.opId(), "cauldron changed before apply");
            return;
        }
        int levelNow = ConcretePowder.waterLevelOf(clicked.getBlockData().getAsString());
        if (levelNow != plan.beforeWaterLevel() || levelNow < 1) {
            quarantineAndTrack(plan.opId(), "water level changed before apply");
            return;
        }
        if (service.checkGates(clicked.getWorld().getUID(), clicked.getWorld().getName(),
                clicked.getX(), clicked.getY(), clicked.getZ(), player.getUniqueId()).isPresent()) {
            quarantineAndTrack(plan.opId(), "gate re-check failed before right-click apply");
            return;
        }
        int totalNow = totalCount(player, plan.sourceMaterial());
        if (totalNow < plan.dropPlan().consumed()) {
            quarantineAndTrack(plan.opId(), "insufficient powder on re-check before apply");
            return;
        }
        if (inventoryCapacity(player, plan.resultMaterial()) < plan.dropPlan().invAdded()) {
            quarantineAndTrack(plan.opId(), "inventory capacity changed before apply");
            return;
        }
        // Absolute-count baselines captured at op start (after DB response, before ANY
        // mutation): .dat must afterwards read powderBefore-consumed / resultBefore+invAdded.
        long powderBefore = totalNow;
        long resultBefore = totalCount(player, plan.resultMaterial());
        // ---- op stamp BEFORE any world/inventory mutation (dat verification requires it) ----
        player.getPersistentDataContainer().set(QOL_OP_ID_KEY, PersistentDataType.STRING, plan.opId());
        player.getPersistentDataContainer().set(QOL_OP_GEN_KEY, PersistentDataType.LONG, plan.opGen());
        // Irreversible physical apply starts here (powder consumption): guard blind rollback.
        beginApply(plan.opId());
        // consume powder from storage slots + offhand (single-count); verify the exact removed count
        int actualRemoved = removeMaterial(player, plan.sourceMaterial(), plan.dropPlan().consumed());
        if (actualRemoved != plan.dropPlan().consumed()) {
            quarantineAndTrack(plan.opId(),
                    "powder removal mismatch removed=" + actualRemoved + " expected=" + plan.dropPlan().consumed());
            return;
        }
        // water level -1
        setWaterLevel(clicked, plan.afterWaterLevel());
        // add concrete to inventory; verify the exact added count (no silent full-inventory loss)
        int addNow = plan.dropPlan().invAdded();
        int actualAdded = addNow > 0 ? addToInventory(player, plan.resultMaterial(), addNow) : 0;
        int droppedCount = plan.dropPlan().dropped();
        boolean countMismatch = actualAdded != addNow;
        if (countMismatch) {
            droppedCount += Math.max(0, addNow - actualAdded);
        }
        Item resultEntity = null;
        String realDropUuid = null;
        if (droppedCount > 0) {
            Location feet = player.getLocation();
            ItemStack dropStack = new ItemStack(Material.matchMaterial(plan.resultMaterial()), droppedCount);
            resultEntity = clicked.getWorld().dropItemNaturally(feet, dropStack);
            // Capture the real spawned UUID HERE on the main thread. The writer-thread
            // callback must never call Bukkit Entity methods (see updateRealDropUuidThenRelease).
            realDropUuid = resultEntity.getUniqueId().toString();
            ConcreteHoldPdc.setHoldOpId(resultEntity, plan.opId());
            ConcreteHoldPdc.setTrackOpId(resultEntity, plan.opId());
            ConcreteHoldPdc.applyHoldFlags(resultEntity, player.getUniqueId());
        }
        playSplashEffects(clicked.getLocation(), player);
        if (countMismatch) {
            quarantineAndTrack(plan.opId(),
                    "inventory add mismatch added=" + actualAdded + " expected=" + addNow + "; shortfall held as drop");
            return;
        }
        // Session re-verification immediately before .dat verification.
        if (!sessionMatches(opSessionId, currentSessionId(player.getUniqueId()))) {
            quarantineAndTrack(plan.opId(), "login session changed before .dat verification");
            return;
        }
        // .dat verification with op binding against ABSOLUTE counts (no previous-verified
        // baseline): stamp + powder=result powderBefore-consumed, result=resultBefore+invAdded.
        long expectedPowderCount = ConcreteMixerService.expectedPowderCountAfter(powderBefore, plan.dropPlan().consumed());
        long expectedResultCount = ConcreteMixerService.expectedResultCountAfter(resultBefore, plan.dropPlan().invAdded());
        var dat = datPort.verifyMixAbsolute(player.getUniqueId(), plan.resultMaterial(), plan.opId(), plan.opGen(),
                plan.sourceMaterial(), powderBefore, resultBefore, expectedPowderCount, expectedResultCount);
        if (dat == null || !dat.ok() || !dat.stampOk()) {
            quarantineAndTrack(plan.opId(), "right-click .dat verification unavailable/failed");
            return;
        }
        Item held = resultEntity;
        String heldRealDropUuid = realDropUuid;
        // Durable LIVE_APPLIED first (awaited); release the hold only when it commits.
        service.store().markLiveAppliedTx(plan.opId(), "PENDING", "RELEASED_TO_WORLD", System.currentTimeMillis())
                .whenComplete(
                        (rows, ex) -> {
                            if (ex != null || rows == null || rows != 1) {
                                runOnMain(() -> quarantineAndTrack(plan.opId(), "LIVE_APPLIED durability failed"));
                                return;
                            }
                            liveAppliedOps.add(plan.opId());
                            completeApplyDurable(plan.opId());
                            updateRealDropUuidThenRelease(plan.opId(), heldRealDropUuid, held,
                                    "right-click real drop uuid update failed");
                        });
    }

    /**
     * Persists the real spawned {@code Item} UUID (1 TX), then releases the hold on the main thread.
     * Any failure leaves the drop held and quarantines the op (never releases unproven).
     *
     * <p>Thread contract: {@code realDropUuid} is captured on the main thread at spawn time and
     * only the plain {@code String} crosses into the writer callback. The {@code whenComplete}
     * body below must never call Bukkit Entity methods — {@code resultEntity} is touched
     * exclusively inside the {@code runOnMain} release step.
     */
    private void updateRealDropUuidThenRelease(String opId, String realDropUuid, Item resultEntity, String failNote) {
        if (resultEntity == null || realDropUuid == null) {
            return;
        }
        service.store().updateResultDropEntityUuidTx(opId, realDropUuid, System.currentTimeMillis())
                .whenComplete(
                        (rows, ex) -> {
                            if (ex != null || rows == null || rows != 1) {
                                runOnMain(() -> quarantineAndTrack(opId, failNote));
                                return;
                            }
                            runOnMain(
                                    () -> {
                                        if (resultEntity.isValid()) {
                                            ConcreteHoldPdc.releaseHold(resultEntity);
                                        }
                                    });
                        });
    }

    // ---- throw-in registration + 1 tick landing poll ----

    /**
     * Pure event-time gate for throw-in tracking: online thrower + concrete-powder material only.
     *
     * <p>Intentionally excludes {@code Item.isValid()}: Paper fires {@code PlayerDropItemEvent}
     * BEFORE {@code Level.addFreshEntity(itemEntity)}, so {@code Entity.valid} is still
     * {@code false} when this MONITOR listener runs — gating on {@code isValid()} here would
     * always reject and throw-in conversion would never register (B-243a Gate 3 regression).
     * Validity is re-checked from the next tick by {@link #tickTrackedLanding()} via
     * {@code Bukkit.getEntity(uuid)}, {@code instanceof Item}, {@code isValid()} /
     * {@code isDead()} (invalid entries are removed there).
     */
    static boolean shouldTrackDropOnEvent(String materialName, boolean playerOnline) {
        return playerOnline && ConcretePowder.isConcretePowder(materialName);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDrop(PlayerDropItemEvent event) {
        Player player = event.getPlayer();
        Item dropped = event.getItemDrop();
        // Do NOT gate on dropped.isValid() here: Paper fires PlayerDropItemEvent BEFORE
        // Level.addFreshEntity(itemEntity), so Entity.valid is still false at MONITOR time
        // and isValid() would always reject (B-243a Gate 3 throw-in regression). Register now
        // at event time; tickTrackedLanding() re-validates from the next tick via
        // Bukkit.getEntity(uuid), instanceof Item, isValid()/isDead() and removes the entry
        // if it never became valid. See shouldTrackDropOnEvent(...).
        if (player == null || dropped == null || !player.isOnline()) {
            return;
        }
        ItemStack stack = dropped.getItemStack();
        if (stack == null || stack.isEmpty()
                || !shouldTrackDropOnEvent(stack.getType().name(), player.isOnline())) {
            return;
        }
        long gen = sourceGenSequence.incrementAndGet();
        service.trackedThrownPowders()
                .register(
                        new TrackedThrownPowders.Entry(
                                player.getUniqueId(), dropped.getUniqueId(), gen, currentTick()));
    }

    /** Called every tick by the commander; polls tracked entities only (never a world scan). */
    public void tickTrackedLanding() {
        long tick = currentTick();
        service.trackedThrownPowders().pruneExpired(tick);
        for (TrackedThrownPowders.Entry entry : service.trackedThrownPowders().snapshot()) {
            Entity entity = Bukkit.getEntity(entry.itemEntityUuid());
            if (!(entity instanceof Item item) || !item.isValid() || item.isDead()) {
                service.trackedThrownPowders().remove(entry.itemEntityUuid());
                continue;
            }
            Player thrower = Bukkit.getPlayer(entry.throwerUuid());
            if (thrower == null || !thrower.isOnline() || thrower.isDead()) {
                service.trackedThrownPowders().remove(entry.itemEntityUuid());
                continue;
            }
            Block below = item.getLocation().clone().add(0, -0.1, 0).getBlock();
            if (below.getType() != Material.WATER_CAULDRON) {
                continue;
            }
            service.trackedThrownPowders().remove(entry.itemEntityUuid());
            tryThrowIn(thrower, item, below, entry);
        }
    }

    private void tryThrowIn(Player thrower, Item sourceItem, Block cauldron, TrackedThrownPowders.Entry entry) {
        ItemStack stack = sourceItem.getItemStack();
        if (stack == null || stack.isEmpty()) {
            return;
        }
        String material = stack.getType().name();
        int beforeCount = stack.getAmount();
        int level = ConcretePowder.waterLevelOf(cauldron.getBlockData().getAsString());
        if (level < 1 || !ConcretePowder.isConcretePowder(material)) {
            return;
        }
        String opId = UUID.randomUUID().toString();
        long opGen = opSequence.incrementAndGet();
        var plan =
                service.planThrowIn(
                        cauldron.getWorld().getUID(),
                        cauldron.getWorld().getName(),
                        cauldron.getX(),
                        cauldron.getY(),
                        cauldron.getZ(),
                        thrower.getUniqueId(),
                        material,
                        beforeCount,
                        cauldron.getBlockData().getAsString(),
                        opId,
                        opGen);
        if (plan.isEmpty()) {
            return;
        }
        // Bind the real login session before reserving (unbound = fail closed, untouched).
        UUID opSessionId = currentSessionId(thrower.getUniqueId());
        if (opSessionId == null) {
            return;
        }
        String resultDropUuid = UUID.randomUUID().toString();
        var reservation =
                service.reserveThrowIn(
                        thrower.getUniqueId(),
                        opSessionId.toString(),
                        sourceItem.getUniqueId(),
                        entry.sourceGen(),
                        cauldron.getWorld().getUID(),
                        cauldron.getWorld().getName(),
                        cauldron.getX(),
                        cauldron.getY(),
                        cauldron.getZ(),
                        material,
                        beforeCount,
                        cauldron.getBlockData().getAsString(),
                        opId,
                        opGen,
                        1L,
                        worldFolderRelpath(cauldron.getWorld()),
                        resultDropUuid,
                        System.currentTimeMillis());
        reservation.whenComplete(
                (planned, ex) -> {
                    if (ex != null || planned == null || planned.isEmpty()) {
                        runOnMain(() -> ConcreteHoldPdc.unlockSourceDrop(sourceItem));
                        return;
                    }
                    runOnMain(() -> applyThrowIn(thrower, sourceItem, cauldron, planned.get(), opSessionId));
                });
    }

    private void applyThrowIn(Player thrower, Item sourceItem, Block cauldron, ConcreteMixerService.ThrowInPlanResult plan, UUID opSessionId) {
        // ---- DB-response re-authorization on the main thread (zero mutation on mismatch) ----
        if (thrower == null || !thrower.isOnline() || thrower.isDead()
                || !sourceItem.isValid() || cauldron.getType() != Material.WATER_CAULDRON) {
            rollbackThrowInTracked(plan.opId());
            if (sourceItem != null && sourceItem.isValid()) {
                ConcreteHoldPdc.unlockSourceDrop(sourceItem);
            }
            return;
        }
        if (plan.playerUuid() != null && !plan.playerUuid().equals(thrower.getUniqueId())) {
            rollbackThrowInTracked(plan.opId());
            ConcreteHoldPdc.unlockSourceDrop(sourceItem);
            return;
        }
        // Login-session binding: the session that reserved this op must still be current.
        if (!sessionMatches(opSessionId, currentSessionId(thrower.getUniqueId()))) {
            rollbackThrowInTracked(plan.opId());
            ConcreteHoldPdc.unlockSourceDrop(sourceItem);
            return;
        }
        ItemStack stack = sourceItem.getItemStack();
        if (stack == null || stack.isEmpty() || stack.getAmount() != plan.sourceBeforeCount()
                || !ConcretePowder.bareMaterial(stack.getType().name()).equalsIgnoreCase(plan.sourceMaterial())) {
            rollbackThrowInTracked(plan.opId());
            ConcreteHoldPdc.unlockSourceDrop(sourceItem);
            return;
        }
        int levelNow = ConcretePowder.waterLevelOf(cauldron.getBlockData().getAsString());
        if (levelNow != plan.beforeWaterLevel() || levelNow < 1) {
            rollbackThrowInTracked(plan.opId());
            ConcreteHoldPdc.unlockSourceDrop(sourceItem);
            return;
        }
        if (service.checkGates(cauldron.getWorld().getUID(), cauldron.getWorld().getName(),
                cauldron.getX(), cauldron.getY(), cauldron.getZ(), thrower.getUniqueId()).isPresent()) {
            rollbackThrowInTracked(plan.opId());
            ConcreteHoldPdc.unlockSourceDrop(sourceItem);
            return;
        }
        // Throw-in is NOT_APPLICABLE by the canonical plan: NO player PDC stamp and NO .dat
        // verification. The physical apply below goes straight to markThrowInLiveAppliedTx.
        // Irreversible physical apply starts here (water/source/result mutation).
        beginApply(plan.opId());
        setWaterLevel(cauldron, plan.afterWaterLevel());
        int remaining = plan.plan().remainingOnSourceEntity();
        if (remaining <= 0) {
            sourceItem.remove();
        } else {
            ItemStack rest = stack.clone();
            rest.setAmount(remaining);
            sourceItem.setItemStack(rest);
        }
        ItemStack resultStack =
                new ItemStack(Material.matchMaterial(plan.resultMaterial()), plan.plan().consumed());
        Item result = cauldron.getWorld().dropItemNaturally(cauldron.getLocation().clone().add(0.5, 1.0, 0.5), resultStack);
        // Capture the real spawned UUID HERE on the main thread (writer callback stays clean).
        String realDropUuid = result.getUniqueId().toString();
        ConcreteHoldPdc.setHoldOpId(result, plan.opId());
        ConcreteHoldPdc.setTrackOpId(result, plan.opId());
        ConcreteHoldPdc.applyHoldFlags(result, thrower.getUniqueId());
        playSplashEffects(cauldron.getLocation(), thrower);
        // Durable LIVE_APPLIED (awaited) + real drop UUID (1 TX) before any release.
        service.store()
                .markThrowInLiveAppliedTx(plan.opId(), "RELEASED_TO_WORLD", System.currentTimeMillis())
                .whenComplete(
                        (rows, ex) -> {
                            if (ex != null || rows == null || rows != 1) {
                                runOnMain(() -> quarantineAndTrack(plan.opId(), "throw-in LIVE_APPLIED durability failed"));
                                return;
                            }
                            liveAppliedOps.add(plan.opId());
                            completeApplyDurable(plan.opId());
                            updateRealDropUuidThenRelease(plan.opId(), realDropUuid, result,
                                    "throw-in real drop uuid update failed");
                        });
    }

    // ---- merge / death invalidation ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemMerge(ItemMergeEvent event) {
        Item source = event.getEntity();
        Item target = event.getTarget();
        if (source != null && target != null) {
            service.trackedThrownPowders().invalidateOnMerge(source.getUniqueId(), target.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (event.getEntity() != null) {
            service.trackedThrownPowders().invalidateThrower(event.getEntity().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityRemoveTracked(EntityRemoveEvent event) {
        Entity entity = event.getEntity();
        if (entity == null) {
            return;
        }
        if (!(entity instanceof Item item)) {
            return;
        }
        // Tracked throw-ins: removal invalidates tracking (allay path is handled below).
        if (ConcreteHoldPdc.holdOpId(item).isEmpty() && ConcreteHoldPdc.trackOpId(item).isEmpty()) {
            service.trackedThrownPowders().remove(item.getUniqueId());
            return;
        }
        // Natural despawn / burn-off (non-PLUGIN cause): record REMOVED_EXTERNAL (CAS from RELEASED).
        if (event.getCause() != EntityRemoveEvent.Cause.PLUGIN) {
            var track = ConcreteHoldPdc.trackOpId(item).or(() -> ConcreteHoldPdc.holdOpId(item));
            if (track.isPresent()) {
                service.store().updateDropStateTx(track.get(), "RELEASED_TO_WORLD", "REMOVED_EXTERNAL", System.currentTimeMillis());
            }
            service.trackedThrownPowders().remove(item.getUniqueId());
        }
    }

    // ---- LOWEST hold protection ----

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onHoldPickup(EntityPickupItemEvent event) {
        if (isHeld(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onHoldMerge(ItemMergeEvent event) {
        if (isHeld(event.getEntity()) || isHeld(event.getTarget())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onHoldDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Item item && isHeld(item)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onHoldCombust(EntityCombustEvent event) {
        if (event.getEntity() instanceof Item item && isHeld(item)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onHoldDespawn(ItemDespawnEvent event) {
        if (isHeld(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    private static boolean isHeld(Item item) {
        return item != null && ConcreteHoldPdc.holdOpId(item).isPresent();
    }

    // ---- restart re-application ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) {
            if (entity instanceof Item item) {
                reapplyOne(item);
            }
        }
    }

    /**
     * True only when the DB row proves the hold must be released at startup: a terminal
     * {@code qol_ops} status ({@code COMMITTED} / {@code FAILED_ROLLED_BACK} /
     * {@code REVIEW_REQUIRED} / resolved / superseded) or an already-released/externally
     * removed drop state. {@code HOLDING_UNPERSISTED} under {@code APPLYING}/{@code LIVE_APPLIED}
     * (unconfirmed) keeps the hold. Pure predicate, unit-tested.
     */
    public static boolean shouldReleaseHoldForDbState(String dropState, String qolStatus) {
        if (qolStatus != null) {
            switch (qolStatus) {
                case "COMMITTED", "FAILED_ROLLED_BACK", "REVIEW_REQUIRED", "RESOLVED_MANUAL",
                        "SUPERSEDED_BY_NEWER_OP", "SUPERSEDED_BY_EXTERNAL_MUTATION_PENDING_SAVE" -> {
                    return true;
                }
                default -> {
                    // fall through to the drop-state check
                }
            }
        }
        if (dropState == null) {
            return false;
        }
        switch (dropState) {
            case "RELEASED_TO_WORLD", "PICKED_UP_OBSERVED", "REMOVED_EXTERNAL", "NONE",
                    "UNCONFIRMED_QUARANTINED" -> {
                return true;
            }
            default -> {
                return false; // HOLDING_UNPERSISTED (unconfirmed) keeps the hold
            }
        }
    }

    /** True only when a held drop's op is in the in-memory durable/terminal tracked set. */
    public static boolean shouldReleaseHoldOnShutdown(String holdOpId, Set<String> trackedOps) {
        return holdOpId != null && trackedOps != null && trackedOps.contains(holdOpId);
    }

    /**
     * Shutdown convergence (Step 2c release, main thread only): releases the hold PDC and lock
     * flags of every currently-loaded held drop whose op this session knows to be durably
     * {@code LIVE_APPLIED}, terminally quarantined, or rolled back — never drops still
     * {@code HOLDING_UNPERSISTED}-unconfirmed. Returns the number of holds released.
     */
    public int reconcileAndReleaseHoldsOnShutdown() {
        Set<String> tracked = new HashSet<>();
        tracked.addAll(liveAppliedOps);
        tracked.addAll(terminalOps);
        int released = 0;
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (!(entity instanceof Item item)) {
                    continue;
                }
                var holdOpId = ConcreteHoldPdc.holdOpId(item);
                if (holdOpId.isPresent() && shouldReleaseHoldOnShutdown(holdOpId.get(), tracked)) {
                    ConcreteHoldPdc.releaseHold(item);
                    released++;
                }
            }
        }
        return released;
    }

    /**
     * Stage B startup reconciliation (once, at intake open): every already-loaded held drop's
     * {@code opId} is asynchronously checked against the DB. Drops bound to terminal/released
     * ops have their hold released (pickable again); only unconfirmed
     * {@code HOLDING_UNPERSISTED} ops keep the hold (flags re-applied). DB failures keep the
     * hold (fail-closed). Returns the number of held items found (reconciliation is async).
     */
    public int reapplyAllLoadedHolds() {
        int found = 0;
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (!(entity instanceof Item item) || !isHeld(item)) {
                    continue;
                }
                found++;
                String opId = ConcreteHoldPdc.holdOpId(item).orElse(null);
                if (opId == null) {
                    continue;
                }
                service.store().loadMixOp(opId).whenComplete(
                        (loaded, ex) -> {
                            boolean release =
                                    ex == null
                                            && loaded != null
                                            && loaded.isPresent()
                                            && shouldReleaseHoldForDbState(
                                                    loaded.get().dropState(), loaded.get().qolStatus());
                            runOnMain(
                                    () -> {
                                        if (!item.isValid()) {
                                            return;
                                        }
                                        if (!ConcreteHoldPdc.holdOpId(item).equals(Optional.of(opId))) {
                                            return;
                                        }
                                        if (release) {
                                            ConcreteHoldPdc.releaseHold(item);
                                        } else {
                                            UUID owner = null;
                                            try {
                                                owner = item.getOwner();
                                            } catch (Throwable ignored) {
                                                owner = null;
                                            }
                                            ConcreteHoldPdc.reapplyHoldFlagsIfHeld(item, owner);
                                        }
                                    });
                        });
            }
        }
        return found;
    }

    private boolean reapplyOne(Item item) {
        if (!isHeld(item)) {
            return false;
        }
        UUID owner = null;
        try {
            owner = item.getOwner();
        } catch (Throwable ignored) {
            owner = null;
        }
        ConcreteHoldPdc.reapplyHoldFlagsIfHeld(item, owner);
        return true;
    }

    // ---- pickup channel observation (NORMAL before / MONITOR after) ----

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = false)
    public void onPickupBefore(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player) || event.getItem() == null) {
            return;
        }
        Item item = event.getItem();
        // Hold PDC present = still holding (LOWEST cancels the pickup): never observe, never quarantine.
        if (ConcreteHoldPdc.holdOpId(item).isPresent()) {
            return;
        }
        var opId = ConcreteHoldPdc.trackOpId(item);
        if (opId.isEmpty()) {
            return;
        }
        String resultMaterial = item.getItemStack() == null ? "" : item.getItemStack().getType().getKey().toString();
        var bags = ports.bags().snapshotMaterialCounts(player.getUniqueId(), resultMaterial);
        // Absolute-count baseline: the recipient's all-slot result total BEFORE this pickup.
        long resultBefore = totalCount(player, resultMaterial);
        pendingPickups.put(
                pendingKey(item.getUniqueId(), player.getUniqueId()),
                new PendingPickup(
                        opId.get(),
                        player.getUniqueId(),
                        item.getItemStack() == null ? 0 : item.getItemStack().getAmount(),
                        bags.orElse(null),
                        resultMaterial,
                        resultBefore));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPickupAfter(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player) || event.getItem() == null) {
            return;
        }
        Item item = event.getItem();
        PendingPickup pending = pendingPickups.remove(pendingKey(item.getUniqueId(), player.getUniqueId()));
        if (pending == null) {
            return;
        }
        int remaining = event.getRemaining();
        int delta = Math.max(0, pending.beforeAmount() - remaining);
        if (delta <= 0) {
            return; // no observed pickup: no event append, no quarantine
        }
        if (event.isCancelled()) {
            var bagsAfter = ports.bags().snapshotMaterialCounts(player.getUniqueId(), pending.resultMaterial());
            if (bagsAfter.isEmpty()) {
                var decision =
                        ConcretePickupClassifier.classifyPickup(
                                true, delta, pending.bagBefore(), null, false, 0, false);
                service.store()
                        .appendDropEventTx(
                                pending.opId(),
                                delta,
                                player.getUniqueId().toString(),
                                decision.bagDeltasJson(),
                                decision.channel(),
                                decision.recipientSaveState(),
                                System.currentTimeMillis());
                service.store().quarantineTx(pending.opId(), "bag pickup unproven (service unavailable)", System.currentTimeMillis());
                return;
            }
            var decision =
                    ConcretePickupClassifier.classifyPickup(
                            true, delta, pending.bagBefore(), bagsAfter.get(), true, 0, false);
            service.store()
                    .appendDropEventTx(
                            pending.opId(),
                            delta,
                            player.getUniqueId().toString(),
                            decision.bagDeltasJson(),
                            decision.channel(),
                            decision.recipientSaveState(),
                            System.currentTimeMillis());
            if (decision.channel() == ConcretePickupClassifier.Channel.ENTITY_REMOVED_UNKNOWN) {
                service.store().quarantineTx(pending.opId(), "bag pickup delta mismatch", System.currentTimeMillis());
            }
        } else if (delta > 0) {
            // Absolute-count contract: .dat must read resultBefore + delta (no baseline reuse).
            long expectedAfter = ConcreteMixerService.expectedPickupCountAfter(pending.resultBefore(), delta);
            var dat = datPort.verifyPickupAbsolute(
                    player.getUniqueId(), pending.resultMaterial(), pending.opId(), pending.resultBefore(), expectedAfter);
            boolean datProven = dat != null && dat.ok();
            var decision =
                    ConcretePickupClassifier.classifyPickup(
                            false,
                            delta,
                            pending.bagBefore(),
                            null,
                            false,
                            dat == null ? 0 : dat.delta(),
                            datProven);
            service.store()
                    .appendDropEventTx(
                            pending.opId(),
                            delta,
                            player.getUniqueId().toString(),
                            decision.bagDeltasJson(),
                            decision.channel(),
                            decision.recipientSaveState(),
                            System.currentTimeMillis());
            if (decision.channel() == ConcretePickupClassifier.Channel.ENTITY_REMOVED_UNKNOWN) {
                service.store().quarantineTx(pending.opId(), "vanilla pickup dat unproven", System.currentTimeMillis());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityRemoveAllay(EntityRemoveEvent event) {
        Entity entity = event.getEntity();
        if (!(entity instanceof Item item)) {
            return;
        }
        var track = ConcreteHoldPdc.trackOpId(item);
        if (track.isEmpty()) {
            return;
        }
        boolean pluginCause = event.getCause() == EntityRemoveEvent.Cause.PLUGIN;
        UUID owner = null;
        try {
            owner = item.getOwner();
        } catch (Throwable ignored) {
            owner = null;
        }
        // Bukkit.getEntity(uuid) == null alone is never proof; the owner .dat must prove the delta.
        if (pluginCause && owner != null) {
            String resultMaterial = item.getItemStack() == null ? "" : item.getItemStack().getType().getKey().toString();
            int amount = item.getItemStack() == null ? 0 : item.getItemStack().getAmount();
            // Absolute-count contract: expected .dat total = live post-removal total (the
            // owner inventory already reflects the removal); before = after - amount.
            Player ownerPlayer = Bukkit.getPlayer(owner);
            long expectedAfter = ownerPlayer == null ? -1L : totalCount(ownerPlayer, resultMaterial);
            long resultBefore = expectedAfter < 0 ? -1L : expectedAfter - amount;
            var dat = expectedAfter < 0
                    ? new ConcreteMixerService.DatResult(false, 0L, false)
                    : datPort.verifyPickupAbsolute(owner, resultMaterial, track.get(), resultBefore, expectedAfter);
            var decision =
                    ConcretePickupClassifier.classifyAllayRemoval(
                            true, true, amount, dat == null ? 0 : dat.delta(), dat != null && dat.ok());
            service.store()
                    .appendDropEventTx(
                            track.get(),
                            amount,
                            owner.toString(),
                            decision.bagDeltasJson(),
                            decision.channel(),
                            decision.recipientSaveState(),
                            System.currentTimeMillis());
            if (decision.channel() == ConcretePickupClassifier.Channel.ENTITY_REMOVED_UNKNOWN) {
                service.store().quarantineTx(track.get(), "allay removal unproven", System.currentTimeMillis());
            }
        } else if (!pluginCause) {
            // natural despawn / burn-off
            service.store().updateDropStateTx(track.get(), "RELEASED_TO_WORLD", "REMOVED_EXTERNAL", System.currentTimeMillis());
        }
    }

    // ---- helpers ----

    private static String pendingKey(UUID itemUuid, UUID playerUuid) {
        return itemUuid + "|" + playerUuid;
    }

    private long currentTick() {
        try {
            return Bukkit.getServer().getCurrentTick();
        } catch (Throwable ex) {
            return 0L;
        }
    }

    private void runOnMain(Runnable task) {
        if (plugin == null) {
            task.run();
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    private static String worldFolderRelpath(World world) {
        try {
            var container = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
            var folder = world.getWorldFolder().toPath().toAbsolutePath().normalize();
            if (folder.startsWith(container)) {
                return container.relativize(folder).toString().replace('\\', '/');
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return world.getName();
    }

    private static void setWaterLevel(Block block, int level) {
        if (block.getBlockData() instanceof Levelled levelled) {
            BlockData clone = levelled.clone();
            ((Levelled) clone).setLevel(Math.max(0, Math.min(3, level)));
            block.setBlockData(clone, false);
        }
    }

    private static void playSplashEffects(Location loc, Player player) {
        try {
            loc.getWorld().playSound(loc, Sound.BLOCK_FIRE_EXTINGUISH, 0.6f, 1.0f);
        } catch (Throwable ignored) {
            // cosmetic only
        }
        try {
            loc.getWorld().spawnParticle(org.bukkit.Particle.SPLASH, loc.clone().add(0.5, 1.0, 0.5), 12);
        } catch (Throwable ignored) {
            // cosmetic only
        }
    }

    /**
     * Single-count total: storage contents + offhand. {@code getContents()} already includes the
     * offhand (slot 40) on Paper, so adding the offhand on top of it double-counted.
     */
    static int totalCount(Player player, String materialName) {
        int total = 0;
        String want = ConcretePowder.bareMaterial(materialName);
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack != null && !stack.isEmpty() && ConcretePowder.bareMaterial(stack.getType().name()).equalsIgnoreCase(want)) {
                total += stack.getAmount();
            }
        }
        ItemStack off = player.getInventory().getItemInOffHand();
        if (off != null && !off.isEmpty() && ConcretePowder.bareMaterial(off.getType().name()).equalsIgnoreCase(want)) {
            total += off.getAmount();
        }
        return total;
    }

    static int inventoryCapacity(Player player, String resultMaterialName) {
        String want = ConcretePowder.bareMaterial(resultMaterialName);
        int cap = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.isEmpty()) {
                cap += 64;
            } else if (ConcretePowder.bareMaterial(stack.getType().name()).equalsIgnoreCase(want)) {
                cap += Math.max(0, 64 - stack.getAmount());
            }
        }
        return cap;
    }

    /** Removes up to {@code count} from storage slots then the offhand; returns the ACTUAL removed count. */
    static int removeMaterial(Player player, String materialName, int count) {
        if (count <= 0) {
            return 0;
        }
        String want = ConcretePowder.bareMaterial(materialName);
        int remaining = count;
        int removed = 0;
        ItemStack[] storage = player.getInventory().getStorageContents();
        for (int i = 0; i < storage.length && remaining > 0; i++) {
            ItemStack stack = storage[i];
            if (stack != null && !stack.isEmpty() && ConcretePowder.bareMaterial(stack.getType().name()).equalsIgnoreCase(want)) {
                int take = Math.min(remaining, stack.getAmount());
                stack.setAmount(stack.getAmount() - take);
                player.getInventory().setItem(i, stack.getAmount() <= 0 ? null : stack);
                remaining -= take;
                removed += take;
            }
        }
        if (remaining > 0) {
            ItemStack off = player.getInventory().getItemInOffHand();
            if (off != null && !off.isEmpty() && ConcretePowder.bareMaterial(off.getType().name()).equalsIgnoreCase(want)) {
                int take = Math.min(remaining, off.getAmount());
                off.setAmount(off.getAmount() - take);
                player.getInventory().setItemInOffHand(off.getAmount() <= 0 ? null : off);
                remaining -= take;
                removed += take;
            }
        }
        return removed;
    }

    /** Adds up to {@code count} to the inventory; returns the ACTUAL added count (leftover is reported, never lost silently). */
    static int addToInventory(Player player, String resultMaterialName, int count) {
        Material material = Material.matchMaterial(resultMaterialName);
        if (material == null || count <= 0) {
            return 0;
        }
        int remaining = count;
        int addedTotal = 0;
        while (remaining > 0) {
            int amount = Math.min(64, remaining);
            var leftover = player.getInventory().addItem(new ItemStack(material, amount));
            int added = amount;
            for (ItemStack left : leftover.values()) {
                added -= left.getAmount();
            }
            if (added <= 0) {
                break;
            }
            remaining -= added;
            addedTotal += added;
        }
        return addedTotal;
    }

    public ProtectionVerdict protectionProbe(UUID worldUuid, int x, int y, int z) {
        return ports.protection().queryBlock(worldUuid, x, y, z);
    }
}
