package dev.fugu.enchant;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.zip.GZIPInputStream;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLevelChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * E-01 BetterMending (B-243a section 2.1): sneak + main-hand right-click repairs a damaged
 * Mending item with XP, through an isolated-copy simulation, a durable {@code mending_ops}
 * reservation, full re-read validation (including an unchanged {@code playerMutationSeq} for the
 * whole window), live apply, and a same-tick player {@code .dat} verification.
 *
 * <p>No {@code dev.fugu.api.qol.*} type appears in any signature here; the claim service is
 * reached only through {@link EnchantInputClaimAdapter} and SPI guards through {@link
 * EnchantActionGuardHelper}, both invoked under call-site {@code catch (LinkageError)}.
 */
public final class BetterMendingListener implements Listener {
    public static final String PERMISSION = "fugu.enchant.bettermending";

    /** Suppression window shared with EnchantLoreListener (Step 1 start .. post-Step-4 tick end). */
    record ApplyingWindow(String opId, int invSlot, String beforeFp, String afterFp, long expireTick) {}

    private static final class PendingOp {
        String opId;
        UUID playerId;
        UUID sessionId;
        int beforeSlot;
        String beforeFp;
        String expectedAfterFp;
        long beforeXp;
        long expectedAfterXp;
        long opGen;
        long reserveSeq;
        long reserveBootGen;
        long reserveShutdownGen;
        long reserveConfigGen;
        long reserveSpiDirVer;
        int unbreakingSoft;
        long repair;
        boolean needsNormalization;
        int projectedDamage;
        int projectedMaxDamage;
        boolean refreshAllowed;
        AtomicBoolean applyStarted;
        String clickedWorldId;
        int clickedX;
        int clickedY;
        int clickedZ;
        boolean clickedBlockAction;
        long reserveTick;
        volatile boolean terminal;
    }

    private final JavaPlugin plugin;
    private final EnchantBridgeConfig config;
    private final EnchantLoreService loreService;
    private final MendingOpsStore store;
    private final dev.fugu.enchant.forge.ForgeSessionService forgeSessions;
    private final dev.fugu.enchant.forge.ForgeWorldStage forgeStage;
    private final EnchantActionGuardHelper guardHelper;
    private final LongSupplier configGenSupplier;
    private final AtomicLong sequence = new AtomicLong(0L);
    private final AtomicLong shutdownGen = new AtomicLong(0L);
    private final ConcurrentHashMap<UUID, Long> mutationSeq = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, UUID> sessionByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, ApplyingWindow> applyingByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> lastOpTick = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> lastOpMs = new ConcurrentHashMap<>();
    private final Set<String> inFlightOps = ConcurrentHashMap.newKeySet();
    private volatile boolean intakeFrozen = false;
    private ExecutorService datExecutor;

    public BetterMendingListener(
            JavaPlugin plugin,
            EnchantBridgeConfig config,
            EnchantLoreService loreService,
            MendingOpsStore store,
            dev.fugu.enchant.forge.ForgeSessionService forgeSessions,
            dev.fugu.enchant.forge.ForgeWorldStage forgeStage,
            EnchantActionGuardHelper guardHelper,
            LongSupplier configGenSupplier) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.loreService = loreService;
        this.store = store;
        this.forgeSessions = forgeSessions;
        this.forgeStage = forgeStage;
        this.guardHelper = guardHelper;
        this.configGenSupplier = configGenSupplier != null ? configGenSupplier : () -> 0L;
    }

    public void start() {
        // Bounded queue: a stalled verify must never grow memory or block intake; overflow
        // rejects fast and the op is quarantined by the caller.
        datExecutor =
                new java.util.concurrent.ThreadPoolExecutor(
                        1,
                        1,
                        0L,
                        TimeUnit.MILLISECONDS,
                        new java.util.concurrent.ArrayBlockingQueue<>(16),
                        runnable -> {
                            Thread t = new Thread(runnable, "fugu-mending-dat-verify");
                            t.setDaemon(true);
                            return t;
                        });
        for (Player online : plugin.getServer().getOnlinePlayers()) {
            sessionByPlayer.putIfAbsent(online.getUniqueId(), UUID.randomUUID());
            mutationSeq.putIfAbsent(online.getUniqueId(), 0L);
        }
    }

    public void stop() {
        intakeFrozen = true;
        shutdownGen.incrementAndGet();
        ExecutorService exec = datExecutor;
        if (exec != null) {
            exec.shutdownNow();
            datExecutor = null;
        }
        applyingByPlayer.clear();
        inFlightOps.clear();
    }

    /** Increments the player's mutation sequence (called by EnchantLoreListener on rewrites). */
    public void notifyExternalItemMutation(UUID playerId) {
        if (playerId != null) {
            bumpSeq(playerId);
        }
    }

    /** True while {@code (player, invSlot, itemFp)} is the protected applying target. */
    public boolean isApplyingTarget(UUID playerId, int invSlot, String itemFp) {
        if (playerId == null || itemFp == null) {
            return false;
        }
        ApplyingWindow window = applyingByPlayer.get(playerId);
        return window != null
                && currentTick() <= window.expireTick()
                && window.invSlot() == invSlot
                && (window.beforeFp().equals(itemFp) || window.afterFp().equals(itemFp));
    }

    private long currentTick() {
        try {
            return Bukkit.getCurrentTick();
        } catch (Throwable e) {
            return 0L;
        }
    }

    private long seqOf(UUID playerId) {
        return mutationSeq.getOrDefault(playerId, 0L);
    }

    private long bumpSeq(UUID playerId) {
        return mutationSeq.merge(playerId, 1L, Long::sum);
    }

    // ------------------------------------------------------------ mutation sequence tracking

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onJoin(PlayerJoinEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        sessionByPlayer.put(id, UUID.randomUUID());
        mutationSeq.put(id, 0L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        try {
            EnchantInputClaimAdapter.clearPlayer(id);
        } catch (LinkageError ignored) {
            // adapter already isolates; defensive
        }
        sessionByPlayer.remove(id);
        mutationSeq.remove(id);
        lastOpTick.remove(id);
        lastOpMs.remove(id);
        applyingByPlayer.remove(id);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onHeld(PlayerItemHeldEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            bumpSeq(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) {
            bumpSeq(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onDrop(PlayerDropItemEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player) {
            bumpSeq(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onConsume(PlayerItemConsumeEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onExpChange(PlayerExpChangeEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onLevelChange(PlayerLevelChangeEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onItemDamage(PlayerItemDamageEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onItemMend(PlayerItemMendEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onTeleport(PlayerTeleportEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onDeath(PlayerDeathEvent event) {
        bumpSeq(event.getEntity().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onRespawn(PlayerRespawnEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onCommandPreprocess(PlayerCommandPreprocessEvent event) {
        bumpSeq(event.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------ main interact flow

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (player == null || !intakeAllowed()) {
            return;
        }
        if (!config.enabled() || !config.betterMendingEnabled() || !config.additionalFeaturesAllowed()) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND || !player.isSneaking()) {
            return;
        }
        Action action = event.getAction();
        boolean blockAction = action == Action.RIGHT_CLICK_BLOCK;
        if (!blockAction && action != Action.RIGHT_CLICK_AIR) {
            return;
        }
        GameMode mode = player.getGameMode();
        if (mode == GameMode.SPECTATOR || mode == GameMode.CREATIVE) {
            return;
        }
        if (!player.isOnline() || player.isDead()) {
            return;
        }
        try {
            if (!player.hasPermission(PERMISSION)) {
                return;
            }
        } catch (RuntimeException e) {
            return;
        }
        long x = config.betterMendingXpPerClick();
        long r = config.betterMendingRepairPerXp();
        if (x <= 0L || r <= 0L) {
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand == null || hand.getType().isAir() || hand.getType() == Material.ENCHANTED_BOOK) {
            return;
        }
        if (hand.getType().isBlock()) {
            return;
        }
        if (EnchantLevels.level(hand, Enchantment.MENDING) <= 0) {
            return;
        }
        if (EnchantPdcIntegrityValidator.isExcludedRepairOnlyItem(hand)) {
            return;
        }
        int unbreakingSoft =
                EnchantHands.soft(
                        EnchantLevels.level(hand, Enchantment.UNBREAKING),
                        config.softCap(Enchantment.UNBREAKING));
        int bindingSoft =
                EnchantHands.soft(
                        EnchantLevels.level(hand, Enchantment.BINDING_CURSE),
                        config.softCap(Enchantment.BINDING_CURSE));
        int infinitySoft =
                EnchantHands.soft(
                        EnchantLevels.level(hand, Enchantment.INFINITY),
                        config.softCap(Enchantment.INFINITY));
        if (!EnchantPdcIntegrityValidator.validate(hand, plugin, unbreakingSoft, bindingSoft, infinitySoft)
                .ok()) {
            return;
        }
        UnbreakingDurability.DurabilityInspection inspection =
                UnbreakingDurability.inspectReadOnly(hand, unbreakingSoft, plugin);
        if (!inspection.damageable()
                || inspection.projectedDamage() <= 0
                || inspection.projectedMaxDamage() <= 0
                || inspection.projectedDamage() > inspection.projectedMaxDamage()) {
            return;
        }
        long calculated;
        try {
            calculated = player.calculateTotalExperiencePoints();
        } catch (RuntimeException e) {
            return;
        }
        long points = ExperienceMath.fromLevelAndProgress(player.getLevel(), player.getExp());
        if (points != calculated || points <= 0L) {
            return;
        }
        long d = inspection.projectedDamage();
        long need = (d + r - 1L) / r;
        long used = Math.min(x, Math.min(points, need));
        long repair = Math.min(d, used * r);
        if (used <= 0L || repair <= 0L) {
            return;
        }
        long tick = currentTick();
        UUID playerId = player.getUniqueId();
        if (store.hasUnresolvedReviewRequired(playerId)) {
            return;
        }
        // Input ownership history (isolated adapter; any failure fails closed).
        try {
            boolean claimed =
                    EnchantInputClaimAdapter.isEntityInteractClaimed(playerId, tick)
                            || (blockAction
                                    ? isBlockClaimed(player, event, tick)
                                    : EnchantInputClaimAdapter.isRightClickAirClaimed(playerId, tick));
            if (claimed) {
                return;
            }
        } catch (LinkageError | RuntimeException e) {
            return;
        }
        if (forgeSessions != null && forgeSessions.isForgeBusy(playerId)) {
            return;
        }
        if (guardHelper != null) {
            EnchantActionGuardHelper.GuardVerdict verdict;
            try {
                verdict = guardHelper.evaluateBetterMendingGuards(playerId, player.getWorld().getUID());
            } catch (LinkageError e) {
                return;
            }
            if (verdict != EnchantActionGuardHelper.GuardVerdict.ALLOWED) {
                return;
            }
        } else {
            return;
        }
        if (action == Action.RIGHT_CLICK_AIR) {
            if (event.useItemInHand() == Event.Result.DENY) {
                return;
            }
        } else if (isBlockInteractionBlocked(event, player)) {
            return;
        }
        ApplyingWindow activeWindow = applyingByPlayer.get(playerId);
        if (activeWindow != null && tick > activeWindow.expireTick()) {
            applyingByPlayer.remove(playerId, activeWindow);
            activeWindow = null;
        }
        if (activeWindow != null || lastOpTick.getOrDefault(playerId, -1L) == tick) {
            return;
        }
        long cooldown = config.betterMendingCooldownMillis();
        long nowMs = System.currentTimeMillis();
        if (cooldown > 0L && nowMs - lastOpMs.getOrDefault(playerId, Long.MIN_VALUE / 2L) < cooldown) {
            return;
        }
        boolean managed = loreService != null && loreService.hasManagedBridgeDisplay(hand);
        boolean refreshAllowed = unbreakingSoft > 0 || managed;
        // Isolated-copy simulation: the original stack is never touched here.
        ItemStack sim = hand.clone();
        applyRepair(sim, inspection, unbreakingSoft, repair, refreshAllowed);
        EnchantPdcIntegrityValidator.NormalizedItemRecord beforeRecord =
                EnchantPdcIntegrityValidator.recordOf(hand);
        EnchantPdcIntegrityValidator.NormalizedItemRecord simRecord =
                EnchantPdcIntegrityValidator.recordOf(sim);
        int expectedAfterDamage = expectedAfterDamage(inspection, repair);
        if (simRecord.damage() != expectedAfterDamage) {
            return;
        }
        List<String> diff =
                EnchantPdcIntegrityValidator.diffViolations(
                        beforeRecord,
                        simRecord,
                        new EnchantPdcIntegrityValidator.DiffContext(
                                inspection.needsNormalization(),
                                inspection.projectedDamage(),
                                repair,
                                refreshAllowed,
                                inspection.projectedMaxDamage(),
                                unbreakingSoft > 0));
        if (!diff.isEmpty()) {
            plugin.getLogger().fine("BetterMending sim rejected: " + diff);
            return;
        }
        PendingOp pending = new PendingOp();
        pending.opId = UUID.randomUUID().toString();
        pending.playerId = playerId;
        pending.sessionId = sessionByPlayer.computeIfAbsent(playerId, ignored -> UUID.randomUUID());
        pending.beforeSlot = player.getInventory().getHeldItemSlot();
        pending.beforeFp = beforeRecord.fingerprintCore();
        pending.expectedAfterFp = simRecord.fingerprintCore();
        pending.beforeXp = points;
        pending.expectedAfterXp = points - used;
        pending.opGen = sequence.incrementAndGet();
        pending.reserveSeq = seqOf(playerId);
        pending.reserveBootGen = store.bootGen();
        pending.reserveShutdownGen = shutdownGen.get();
        pending.reserveConfigGen = configGenSupplier.getAsLong();
        pending.reserveSpiDirVer = guardHelper.spiDirectoryVersion();
        pending.unbreakingSoft = unbreakingSoft;
        pending.repair = repair;
        pending.needsNormalization = inspection.needsNormalization();
        pending.projectedDamage = inspection.projectedDamage();
        pending.projectedMaxDamage = inspection.projectedMaxDamage();
        pending.refreshAllowed = refreshAllowed;
        pending.applyStarted = new AtomicBoolean(false);
        pending.reserveTick = tick;
        pending.clickedBlockAction = blockAction;
        if (blockAction && event.getClickedBlock() != null) {
            Block clicked = event.getClickedBlock();
            pending.clickedWorldId = clicked.getWorld().getUID().toString();
            pending.clickedX = clicked.getX();
            pending.clickedY = clicked.getY();
            pending.clickedZ = clicked.getZ();
        }
        if (!inFlightOps.add(pending.opId)) {
            return;
        }
        applyingByPlayer.put(
                playerId,
                new ApplyingWindow(
                        pending.opId,
                        pending.beforeSlot,
                        pending.beforeFp,
                        pending.expectedAfterFp,
                        tick + 400L));
        store.registerApplyStarted(pending.opId, pending.applyStarted);
        lastOpTick.put(playerId, tick);
        lastOpMs.put(playerId, nowMs);
        event.setCancelled(true);
        event.setUseItemInHand(Event.Result.DENY);
        event.setUseInteractedBlock(Event.Result.DENY);
        MendingOpsStore.ReserveRequest request =
                new MendingOpsStore.ReserveRequest(
                        pending.opId,
                        playerId,
                        pending.sessionId.toString(),
                        pending.reserveBootGen,
                        pending.opGen,
                        pending.beforeSlot,
                        pending.beforeFp,
                        pending.expectedAfterFp,
                        pending.beforeXp,
                        pending.expectedAfterXp,
                        System.currentTimeMillis());
        CompletableFuture<Boolean> reserved;
        try {
            reserved = store.reserve(request);
        } catch (RuntimeException e) {
            cleanupPending(pending, false);
            return;
        }
        reserved.whenComplete(
                (ok, error) -> {
                    if (error != null || !Boolean.TRUE.equals(ok)) {
                        runMain(() -> cleanupPending(pending, false));
                        return;
                    }
                    runMain(() -> step2RevalidateAndApply(pending));
                });
    }

    private boolean intakeAllowed() {
        return !intakeFrozen && store != null && store.isIntakeOpen();
    }

    private boolean isBlockClaimed(Player player, PlayerInteractEvent event, long tick) {
        Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return true;
        }
        return EnchantInputClaimAdapter.isRightClickBlockClaimed(
                player.getUniqueId(),
                tick,
                clicked.getWorld().getUID(),
                clicked.getX(),
                clicked.getY(),
                clicked.getZ());
    }

    private boolean isBlockInteractionBlocked(PlayerInteractEvent event, Player player) {
        if (event.useInteractedBlock() == Event.Result.DENY
                || event.useItemInHand() == Event.Result.DENY) {
            return true;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return true;
        }
        Material type = clicked.getType();
        if (type.isInteractable()) {
            return true;
        }
        if (!allChunksLoaded(clicked)) {
            return true;
        }
        if (forgeStage != null && forgeStage.isAnvilOrSupport(clicked)) {
            return true;
        }
        if (forgeSessions != null && forgeSessions.isAnvilChargingOrActive(clicked)) {
            return true;
        }
        if (guardHelper != null) {
            EnchantActionGuardHelper.BlockVerdict verdict;
            try {
                verdict =
                        guardHelper.aggregateProtectedBlock(
                                clicked.getWorld().getUID(), clicked.getX(), clicked.getY(), clicked.getZ());
            } catch (LinkageError e) {
                return true;
            }
            if (verdict != EnchantActionGuardHelper.BlockVerdict.UNOWNED) {
                return true;
            }
        }
        return false;
    }

    private static boolean allChunksLoaded(Block center) {
        World world = center.getWorld();
        // Target cell + 6 face neighbours.
        int[][] cells = {
            {center.getX(), center.getY(), center.getZ()},
            {center.getX() + 1, center.getY(), center.getZ()},
            {center.getX() - 1, center.getY(), center.getZ()},
            {center.getX(), center.getY() + 1, center.getZ()},
            {center.getX(), center.getY() - 1, center.getZ()},
            {center.getX(), center.getY(), center.getZ() + 1},
            {center.getX(), center.getY(), center.getZ() - 1}
        };
        for (int[] cell : cells) {
            int cx = Math.floorDiv(cell[0], 16);
            int cz = Math.floorDiv(cell[2], 16);
            if (!world.isChunkLoaded(cx, cz)) {
                return false;
            }
        }
        return true;
    }

    private static int expectedAfterDamage(UnbreakingDurability.DurabilityInspection inspection, long repair) {
        if (inspection.needsNormalization()) {
            return inspection.projectedDamage() - (int) repair;
        }
        return inspection.rawDamage() - (int) repair;
    }

    /** Mutates {@code stack} exactly as the simulation prescribes (clone or live stack). */
    private void applyRepair(
            ItemStack stack,
            UnbreakingDurability.DurabilityInspection inspection,
            int unbreakingSoft,
            long repair,
            boolean refreshAllowed) {
        if (inspection.needsNormalization()) {
            UnbreakingDurability.apply(stack, unbreakingSoft, plugin);
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof Damageable damageable) {
            damageable.setDamage(expectedAfterDamage(inspection, repair));
            stack.setItemMeta(meta);
        }
        if (refreshAllowed && loreService != null) {
            loreService.refreshDisplayOnly(stack);
        }
    }

    // ------------------------------------------------------------ Step 2 + 3 (main thread)

    private void step2RevalidateAndApply(PendingOp pending) {
        try {
            step2RevalidateAndApplyInner(pending);
        } catch (Throwable e) {
            plugin.getLogger().warning("BetterMending step2/3 failed unexpectedly: " + e);
            if (!pending.terminal) {
                if (pending.applyStarted != null && pending.applyStarted.get()) {
                    reviewPending(pending, "step2_unexpected_error_after_apply", true);
                } else {
                    rollbackPending(pending, "step2_unexpected_error");
                }
            }
        } finally {
            if (!pending.terminal && inFlightOps.contains(pending.opId)) {
                // Terminal-state guarantee: an op must never be left in-flight without a verdict.
                if (pending.applyStarted != null && pending.applyStarted.get()) {
                    reviewPending(pending, "step2_abnormal_exit_after_apply", true);
                } else {
                    rollbackPending(pending, "step2_abnormal_exit");
                }
            }
        }
    }

    private void step2RevalidateAndApplyInner(PendingOp pending) {
        Player player = Bukkit.getPlayer(pending.playerId);
        if (player == null || !revalidateStep2(player, pending)) {
            rollbackPending(pending, "step2_revalidation_failed");
            return;
        }
        ItemStack live = player.getInventory().getItemInMainHand();
        ItemStack beforeClone = live.clone();
        UnbreakingDurability.DurabilityInspection inspection =
                UnbreakingDurability.inspectReadOnly(live, pending.unbreakingSoft, plugin);
        pending.applyStarted.set(true);
        applyRepair(live, inspection, pending.unbreakingSoft, pending.repair, pending.refreshAllowed);
        stampPlayerPdc(player, pending);
        ExperienceMath.LevelProgress after =
                ExperienceMath.toLevelAndProgress(pending.expectedAfterXp);
        player.setLevel(after.level());
        player.setExp((float) after.progress());
        // Live re-read verification.
        ItemStack reread = player.getInventory().getItemInMainHand();
        String liveFp = EnchantPdcIntegrityValidator.fingerprintCore(reread);
        long liveXp = ExperienceMath.fromLevelAndProgress(player.getLevel(), player.getExp());
        if (!pending.expectedAfterFp.equals(liveFp) || liveXp != pending.expectedAfterXp) {
            // Roll back on the main thread and re-verify the restored state.
            player.getInventory().setItem(pending.beforeSlot, beforeClone);
            ExperienceMath.LevelProgress restore =
                    ExperienceMath.toLevelAndProgress(pending.beforeXp);
            player.setLevel(restore.level());
            player.setExp((float) restore.progress());
            clearPlayerPdc(player);
            String restoredFp =
                    EnchantPdcIntegrityValidator.fingerprintCore(
                            player.getInventory().getItem(pending.beforeSlot));
            long restoredXp =
                    ExperienceMath.fromLevelAndProgress(player.getLevel(), player.getExp());
            if (pending.beforeFp.equals(restoredFp) && restoredXp == pending.beforeXp) {
                // Original state provably restored: terminal rollback despite applyStarted.
                forceRollbackPending(pending, "live_verify_failed_restored");
            } else {
                reviewPending(pending, "live_verify_failed_unrestored", true);
            }
            return;
        }
        store.updateLiveApplied(pending.opId, liveFp);
        // Hand-off to the asynchronous Step 4 stage: its completion paths are terminal, so the
        // step2 finally-guard must not force a verdict while verification is in flight.
        pending.terminal = true;
        step4VerifyDat(player, pending);
    }

    private boolean revalidateStep2(Player player, PendingOp pending) {
        if (!player.isOnline() || player.isDead()) {
            return false;
        }
        UUID currentSession = sessionByPlayer.get(player.getUniqueId());
        if (currentSession == null || !currentSession.equals(pending.sessionId)) {
            return false;
        }
        if (!intakeAllowed()
                || store.bootGen() != pending.reserveBootGen
                || shutdownGen.get() != pending.reserveShutdownGen) {
            return false;
        }
        if (!config.enabled()
                || !config.betterMendingEnabled()
                || !config.additionalFeaturesAllowed()
                || configGenSupplier.getAsLong() != pending.reserveConfigGen) {
            return false;
        }
        GameMode mode = player.getGameMode();
        if (mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR) {
            return false;
        }
        try {
            if (!player.hasPermission(PERMISSION)) {
                return false;
            }
        } catch (RuntimeException e) {
            return false;
        }
        if (seqOf(player.getUniqueId()) != pending.reserveSeq) {
            return false;
        }
        if (store.hasUnresolvedReviewRequired(player.getUniqueId())) {
            return false;
        }
        // Input-ownership re-check against the reserve tick (fail-closed on any adapter failure).
        try {
            boolean claimed =
                    EnchantInputClaimAdapter.isEntityInteractClaimed(
                                    player.getUniqueId(), pending.reserveTick)
                            || (pending.clickedBlockAction
                                    ? EnchantInputClaimAdapter.isRightClickBlockClaimed(
                                            player.getUniqueId(),
                                            pending.reserveTick,
                                            UUID.fromString(pending.clickedWorldId),
                                            pending.clickedX,
                                            pending.clickedY,
                                            pending.clickedZ)
                                    : EnchantInputClaimAdapter.isRightClickAirClaimed(
                                            player.getUniqueId(), pending.reserveTick));
            if (claimed) {
                return false;
            }
        } catch (LinkageError | RuntimeException e) {
            return false;
        }
        if (player.getInventory().getHeldItemSlot() != pending.beforeSlot) {
            return false;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand == null || !pending.beforeFp.equals(EnchantPdcIntegrityValidator.fingerprintCore(hand))) {
            return false;
        }
        long points = ExperienceMath.fromLevelAndProgress(player.getLevel(), player.getExp());
        long calculated;
        try {
            calculated = player.calculateTotalExperiencePoints();
        } catch (RuntimeException e) {
            return false;
        }
        if (points != pending.beforeXp || calculated != pending.beforeXp) {
            return false;
        }
        UnbreakingDurability.DurabilityInspection inspection =
                UnbreakingDurability.inspectReadOnly(hand, pending.unbreakingSoft, plugin);
        ItemStack sim = hand.clone();
        applyRepair(sim, inspection, pending.unbreakingSoft, pending.repair, pending.refreshAllowed);
        if (!pending.expectedAfterFp.equals(EnchantPdcIntegrityValidator.fingerprintCore(sim))) {
            return false;
        }
        if (forgeSessions != null && forgeSessions.isForgeBusy(player.getUniqueId())) {
            return false;
        }
        if (pending.clickedBlockAction) {
            UUID worldId = null;
            int bx = pending.clickedX;
            int by = pending.clickedY;
            int bz = pending.clickedZ;
            try {
                worldId = UUID.fromString(pending.clickedWorldId);
            } catch (RuntimeException e) {
                return false;
            }
            World world = Bukkit.getWorld(worldId);
            if (world == null || !allChunksLoaded(world.getBlockAt(bx, by, bz))) {
                return false;
            }
            Block clicked = world.getBlockAt(bx, by, bz);
            if (clicked.getType().isInteractable()
                    || (forgeStage != null && forgeStage.isAnvilOrSupport(clicked))
                    || (forgeSessions != null && forgeSessions.isAnvilChargingOrActive(clicked))) {
                return false;
            }
            if (guardHelper != null) {
                try {
                    // Fresh SPI directory snapshot: every provider must re-prove UNOWNED/ALLOWED.
                    if (guardHelper.aggregateProtectedBlock(worldId, bx, by, bz)
                            != EnchantActionGuardHelper.BlockVerdict.UNOWNED) {
                        return false;
                    }
                    if (guardHelper.evaluateBetterMendingGuards(player.getUniqueId(), worldId)
                            != EnchantActionGuardHelper.GuardVerdict.ALLOWED) {
                        return false;
                    }
                } catch (LinkageError e) {
                    return false;
                }
            }
        } else if (guardHelper != null) {
            try {
                if (guardHelper.evaluateBetterMendingGuards(
                                player.getUniqueId(), player.getWorld().getUID())
                        != EnchantActionGuardHelper.GuardVerdict.ALLOWED) {
                    return false;
                }
            } catch (LinkageError e) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------ Step 4 (.dat verification)

    private void step4VerifyDat(Player player, PendingOp pending) {
        byte[] snapshot;
        try {
            long saveStart = System.nanoTime();
            player.saveData();
            store.recordDatSaveWriteMs((System.nanoTime() - saveStart) / 1_000_000.0);
            long readStart = System.nanoTime();
            Path dat = resolvePlayerDat(plugin, player);
            snapshot = Files.readAllBytes(dat);
            store.recordDatSnapshotReadMs((System.nanoTime() - readStart) / 1_000_000.0);
        } catch (Exception e) {
            store.recordDatSnapshotReadMs(0.0);
            reviewPending(pending, "dat_capture_failed:" + e.getMessage(), true);
            return;
        }
        ExecutorService exec = datExecutor;
        if (exec == null) {
            reviewPending(pending, "dat_verify_executor_unavailable", true);
            return;
        }
        java.util.concurrent.Future<PlayerDatReader.DatVerification> submitted;
        try {
            submitted =
                    exec.submit(
                            () ->
                                    PlayerDatReader.verify(
                                            snapshot,
                                            pending.beforeSlot,
                                            pending.expectedAfterXp,
                                            pending.expectedAfterFp,
                                            pending.opId,
                                            pending.opGen));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            reviewPending(pending, "dat_verify_queue_full", true);
            return;
        }
        // Bridge the submitted future with a hard timeout/cancel so a stalled parse frees the slot.
        CompletableFuture<PlayerDatReader.DatVerification> verification = new CompletableFuture<>();
        CompletableFuture.runAsync(
                () -> {
                    try {
                        verification.complete(submitted.get(10, TimeUnit.SECONDS));
                    } catch (java.util.concurrent.TimeoutException te) {
                        submitted.cancel(true);
                        verification.completeExceptionally(te);
                    } catch (Throwable e) {
                        verification.completeExceptionally(e);
                    }
                });
        verification
                .whenComplete(
                        (result, error) -> {
                            runMain(
                                    () -> {
                                        if (error != null || result == null || !result.ok()) {
                                            String reason =
                                                    error != null
                                                            ? "dat_verify_failed:" + error
                                                            : "dat_verify_failed:"
                                                                    + (result == null ? "null" : result.reason());
                                            reviewPending(pending, reason, true);
                                        } else {
                                            pending.terminal = true;
                                            inFlightOps.remove(pending.opId);
                                            store.unregisterApplyStarted(pending.opId);
                                            scheduleWindowClear(pending);
                                            store.updateCommitted(pending.opId);
                                        }
                                    });
                        });
    }

    private void rollbackPending(PendingOp pending, String note) {
        if (pending.applyStarted != null && pending.applyStarted.get()) {
            reviewPending(pending, note + "_after_apply_started", false);
            return;
        }
        forceRollbackPending(pending, note);
    }

    /**
     * Terminal rollback without the apply-started guard. Only for paths that provably restored
     * (or never touched) the live state, so {@code FAILED_ROLLED_BACK/NOT_APPLICABLE} is honest.
     */
    private void forceRollbackPending(PendingOp pending, String note) {
        pending.terminal = true;
        inFlightOps.remove(pending.opId);
        store.unregisterApplyStarted(pending.opId);
        scheduleWindowClear(pending);
        store.updateRolledBack(pending.opId, note);
    }

    private void reviewPending(PendingOp pending, String note, boolean datFailed) {
        pending.terminal = true;
        inFlightOps.remove(pending.opId);
        store.unregisterApplyStarted(pending.opId);
        scheduleWindowClear(pending);
        store.updateReviewRequired(pending.opId, note, datFailed);
    }

    private void cleanupPending(PendingOp pending, boolean reserved) {
        pending.terminal = true;
        inFlightOps.remove(pending.opId);
        applyingByPlayer.remove(pending.playerId);
        store.unregisterApplyStarted(pending.opId);
    }

    private void scheduleWindowClear(PendingOp pending) {
        // Window lasts until the end of the next tick after Step 4 / abort (spec section 2.1).
        try {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> applyingByPlayer.remove(pending.playerId),
                            1L);
        } catch (RuntimeException e) {
            applyingByPlayer.remove(pending.playerId);
        }
    }

    private void stampPlayerPdc(Player player, PendingOp pending) {
        var pdc = player.getPersistentDataContainer();
        pdc.set(
                new NamespacedKey(plugin, "last_mending_op_id"),
                PersistentDataType.STRING,
                pending.opId);
        pdc.set(
                new NamespacedKey(plugin, "last_mending_op_gen"),
                PersistentDataType.LONG,
                pending.opGen);
    }

    private void clearPlayerPdc(Player player) {
        var pdc = player.getPersistentDataContainer();
        pdc.remove(new NamespacedKey(plugin, "last_mending_op_id"));
        pdc.remove(new NamespacedKey(plugin, "last_mending_op_gen"));
    }

    private void runMain(Runnable task) {
        try {
            if (Bukkit.isPrimaryThread()) {
                task.run();
            } else {
                plugin.getServer().getScheduler().runTask(plugin, task);
            }
        } catch (RuntimeException e) {
            plugin.getLogger().warning("BetterMending main-thread dispatch failed: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ player .dat path resolution

    static Path resolveLevelRoot(Path worldFolder) {
        Path p = worldFolder.toAbsolutePath().normalize();
        for (int i = 0; i < 8 && p != null; i++) {
            if (Files.isDirectory(p.resolve("players")) || Files.isRegularFile(p.resolve("level.dat"))) {
                return p;
            }
            p = p.getParent();
        }
        return worldFolder.toAbsolutePath().normalize();
    }

    static Path resolvePlayerDat(JavaPlugin plugin, Player player) {
        World primary = null;
        if (plugin.getServer() != null && !plugin.getServer().getWorlds().isEmpty()) {
            primary = plugin.getServer().getWorlds().getFirst();
        }
        if (primary == null) {
            primary = player.getWorld();
        }
        Path levelRoot = resolveLevelRoot(primary.getWorldFolder().toPath());
        Path modern = levelRoot.resolve("players").resolve("data").resolve(player.getUniqueId() + ".dat");
        if (Files.isRegularFile(modern) || Files.isDirectory(levelRoot.resolve("players"))) {
            return modern;
        }
        return levelRoot.resolve("playerdata").resolve(player.getUniqueId() + ".dat");
    }

    // ------------------------------------------------------------ pure-Java GZIP NBT .dat verifier

    static final class PlayerDatReader {
        private PlayerDatReader() {}

        record DatVerification(boolean ok, String reason, long totalXp, String itemFingerprintCore) {}

        private record NbtValue(int type, Object value) {}

        private record NbtList(int elementType, List<NbtValue> values) {}

        private static DatVerification fail(String reason) {
            return new DatVerification(false, reason, 0L, "");
        }

        static DatVerification verify(
                byte[] gzipBytes,
                int expectedSlot,
                long expectedTotalXp,
                String expectedItemFp,
                String expectedOpId,
                long expectedOpGen) {
            try {
                Map<String, NbtValue> root = readRoot(gzipBytes);
                NbtValue dataVersion = root.get("DataVersion");
                if (dataVersion == null || dataVersion.type() != 3) {
                    return fail("DataVersion missing/not TAG_Int");
                }
                Integer xpLevel = asInt(root.get("XpLevel"));
                Float xpP = asFloat(root.get("XpP"));
                if (xpLevel == null || xpP == null) {
                    return fail("XpLevel/XpP missing or wrong type");
                }
                long total =
                        ExperienceMath.totalToReachLevel(xpLevel)
                                + Math.round((double) xpP * (double) ExperienceMath.xpToNextLevel(xpLevel));
                if (total != expectedTotalXp) {
                    return fail("xp mismatch total=" + total + " expected=" + expectedTotalXp);
                }
                NbtValue inventory = root.get("Inventory");
                if (inventory == null || inventory.type() != 9) {
                    return fail("Inventory missing/not TAG_List");
                }
                NbtList items = (NbtList) inventory.value();
                Map<String, NbtValue> slotItem = null;
                for (NbtValue item : items.values()) {
                    if (item.type() != 10) {
                        continue;
                    }
                    @SuppressWarnings("unchecked")
                    Map<String, NbtValue> itemMap = (Map<String, NbtValue>) item.value();
                    // Real Paper .dat Inventory Slot is TAG_Byte; TAG_Int is strictly rejected
                    // (same convention as fugu-qol PlayerDatVerifier).
                    NbtValue slotTag = itemMap.get("Slot");
                    if (slotTag != null && slotTag.type() != 1) {
                        return fail("Inventory Slot not TAG_Byte");
                    }
                    Integer slot = slotTag == null ? null : (int) asByte(slotTag);
                    if (slot != null && slot == expectedSlot) {
                        slotItem = itemMap;
                        break;
                    }
                }
                if (slotItem == null) {
                    return fail("slot item not found: " + expectedSlot);
                }
                String fingerprint = fingerprintFromNbtItem(slotItem);
                if (!expectedItemFp.equals(fingerprint)) {
                    return fail("item fingerprint mismatch");
                }
                NbtValue bukkitValues = root.get("BukkitValues");
                if (bukkitValues == null || bukkitValues.type() != 10) {
                    return fail("BukkitValues missing");
                }
                @SuppressWarnings("unchecked")
                Map<String, NbtValue> pdc = (Map<String, NbtValue>) bukkitValues.value();
                String opId = asString(pdc.get("fuguenchantbridge:last_mending_op_id"));
                Long opGen = asLong(pdc.get("fuguenchantbridge:last_mending_op_gen"));
                if (!Objects.equals(expectedOpId, opId) || opGen == null || opGen != expectedOpGen) {
                    return fail("player PDC stamp mismatch");
                }
                return new DatVerification(true, "", total, fingerprint);
            } catch (Exception e) {
                return fail("parse failed: " + e.getMessage());
            }
        }

        private static String fingerprintFromNbtItem(Map<String, NbtValue> item) {
            String id = asString(item.get("id"));
            if (id == null) {
                id = "";
            }
            Integer count = asInt(item.get("count"));
            int damage = 0;
            Integer maxDamageCustom = null;
            Map<String, Integer> enchants = new TreeMap<>();
            Map<String, Integer> stored = new TreeMap<>();
            String customName = "";
            List<String> lore = new ArrayList<>();
            Map<String, String> pdc = new TreeMap<>();
            boolean unbreakable = false;
            if (item.get("components") instanceof NbtValue components && components.type() == 10) {
                @SuppressWarnings("unchecked")
                Map<String, NbtValue> comp = (Map<String, NbtValue>) components.value();
                Integer dmg = asInt(comp.get("minecraft:damage"));
                if (dmg != null) {
                    damage = dmg;
                }
                maxDamageCustom = asInt(comp.get("minecraft:max_damage"));
                readEnchantLevels(comp.get("minecraft:enchantments"), enchants);
                readEnchantLevels(comp.get("minecraft:stored_enchantments"), stored);
                NbtValue customNameValue = comp.get("minecraft:custom_name");
                if (customNameValue != null && customNameValue.type() == 8) {
                    String nameText = asString(customNameValue);
                    if (nameText != null) {
                        // Legacy JSON string only when it starts with '{' or '['; Paper 26.2
                        // TAG_String elements are literal text otherwise (kept as-is).
                        customName =
                                isJsonComponentString(nameText)
                                        ? extractPlainText(nameText)
                                        : nameText;
                    }
                } else if (customNameValue != null
                        && (customNameValue.type() == 10 || customNameValue.type() == 9)) {
                    // Paper 26.2 .dat: custom_name is a TextComponent NBT compound tree.
                    customName = plainTextFromNbtValue(customNameValue);
                }
                if (comp.get("minecraft:lore") instanceof NbtValue loreValue && loreValue.type() == 9) {
                    NbtList loreList = (NbtList) loreValue.value();
                    for (NbtValue line : loreList.values()) {
                        if (line == null) {
                            continue;
                        }
                        if (line.type() == 8) {
                            String text = asString(line);
                            if (text != null) {
                                if (isJsonComponentString(text)) {
                                    // Legacy form: JSON string element.
                                    lore.add(
                                            EnchantPdcIntegrityValidator.encodeLoreLine(
                                                    extractPlainText(text), extractInsertion(text)));
                                } else {
                                    // Paper 26.2: TAG_String lore elements are literal text
                                    // (quotes etc. retained verbatim), with no insertion.
                                    lore.add(
                                            EnchantPdcIntegrityValidator.encodeLoreLine(text, ""));
                                }
                            }
                        } else if (line.type() == 10 || line.type() == 9) {
                            // Paper 26.2 .dat: TAG_Compound (or nested list) TextComponent element.
                            lore.add(
                                    EnchantPdcIntegrityValidator.encodeLoreLine(
                                            plainTextFromNbtValue(line), insertionFromNbtValue(line)));
                        }
                    }
                }
                NbtValue unbreakableValue = comp.get("minecraft:unbreakable");
                if (unbreakableValue != null) {
                    unbreakable = unbreakableValue.type() != 1 || asByte(unbreakableValue) != 0;
                }
                if (comp.get("minecraft:custom_data") instanceof NbtValue customData
                        && customData.type() == 10) {
                    @SuppressWarnings("unchecked")
                    Map<String, NbtValue> custom = (Map<String, NbtValue>) customData.value();
                    if (custom.get("PublicBukkitValues") instanceof NbtValue publicValues
                            && publicValues.type() == 10) {
                        @SuppressWarnings("unchecked")
                        Map<String, NbtValue> values = (Map<String, NbtValue>) publicValues.value();
                        for (Map.Entry<String, NbtValue> e : values.entrySet()) {
                            String encoded = encodeNbtPdcValue(e.getValue());
                            if (encoded != null) {
                                pdc.put(e.getKey(), encoded);
                            }
                        }
                    }
                }
            }
            EnchantPdcIntegrityValidator.NormalizedItemRecord nbtRec =
                    EnchantPdcIntegrityValidator.recordFromDatComponents(
                            id,
                            count == null ? 1 : count,
                            damage,
                            maxDamageCustom,
                            enchants,
                            stored,
                            customName,
                            lore,
                            pdc,
                            unbreakable);
            return nbtRec.fingerprintCore();
        }

        private static void readEnchantLevels(NbtValue enchantments, Map<String, Integer> out) {
            if (enchantments == null || enchantments.type() != 10) {
                return;
            }
            @SuppressWarnings("unchecked")
            Map<String, NbtValue> ench = (Map<String, NbtValue>) enchantments.value();
            for (Map.Entry<String, NbtValue> e : ench.entrySet()) {
                if ("levels".equals(e.getKey())
                        && e.getValue() != null
                        && e.getValue().type() == 10) {
                    // Legacy form: {"levels": {"minecraft:mending": 1}, ...}
                    @SuppressWarnings("unchecked")
                    Map<String, NbtValue> levelMap = (Map<String, NbtValue>) e.getValue().value();
                    for (Map.Entry<String, NbtValue> levelEntry : levelMap.entrySet()) {
                        Integer level = asInt(levelEntry.getValue());
                        if (level != null) {
                            out.put(levelEntry.getKey(), level);
                        }
                    }
                } else {
                    // Paper 26.2 .dat form: {"minecraft:mending": 1} (direct map, no levels).
                    Integer level = asInt(e.getValue());
                    if (level != null) {
                        out.put(e.getKey(), level);
                    }
                }
            }
        }

        private static String encodeNbtPdcValue(NbtValue value) {
            if (value == null) {
                return null;
            }
            return switch (value.type()) {
                case 1 -> "BYTE:" + ((Byte) value.value()).intValue();
                case 2 -> "SHORT:" + ((Short) value.value()).intValue();
                case 3 -> "INTEGER:" + value.value();
                case 4 -> "LONG:" + value.value();
                case 5 -> "FLOAT:" + value.value();
                case 6 -> "DOUBLE:" + value.value();
                case 7 -> "BYTE_ARRAY:" + Base64.getEncoder().encodeToString((byte[]) value.value());
                case 8 -> "STRING:" + value.value();
                case 11 -> "INTEGER_ARRAY:" + java.util.Arrays.toString((int[]) value.value());
                case 12 -> "LONG_ARRAY:" + java.util.Arrays.toString((long[]) value.value());
                default -> null;
            };
        }

        // ---- typed accessors ----

        private static Integer asInt(NbtValue v) {
            return v != null && v.type() == 3 ? (Integer) v.value() : null;
        }

        private static Long asLong(NbtValue v) {
            return v != null && v.type() == 4 ? (Long) v.value() : null;
        }

        private static Float asFloat(NbtValue v) {
            return v != null && v.type() == 5 ? (Float) v.value() : null;
        }

        private static String asString(NbtValue v) {
            return v != null && v.type() == 8 ? (String) v.value() : null;
        }

        private static byte asByte(NbtValue v) {
            return v != null && v.type() == 1 ? (Byte) v.value() : 0;
        }

        // ---- NBT parser (bounded) ----

        private static Map<String, NbtValue> readRoot(byte[] gzipBytes) throws IOException {
            if (gzipBytes == null || gzipBytes.length == 0) {
                throw new IOException("empty .dat snapshot");
            }
            byte[] raw;
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(gzipBytes))) {
                raw = in.readNBytes(64 * 1024 * 1024 + 1);
            }
            if (raw.length > 64 * 1024 * 1024) {
                throw new IOException(".dat snapshot too large");
            }
            DataInputStream din = new DataInputStream(new ByteArrayInputStream(raw));
            int rootType = din.readUnsignedByte();
            if (rootType != 10) {
                throw new IOException("NBT root is not a compound");
            }
            din.readUTF();
            @SuppressWarnings("unchecked")
            Map<String, NbtValue> root = (Map<String, NbtValue>) readPayload(din, 10, 0).value();
            return root;
        }

        private static NbtValue readPayload(DataInputStream din, int type, int depth) throws IOException {
            if (depth > 64) {
                throw new IOException("NBT nesting too deep");
            }
            return switch (type) {
                case 1 -> new NbtValue(1, din.readByte());
                case 2 -> new NbtValue(2, din.readShort());
                case 3 -> new NbtValue(3, din.readInt());
                case 4 -> new NbtValue(4, din.readLong());
                case 5 -> new NbtValue(5, din.readFloat());
                case 6 -> new NbtValue(6, din.readDouble());
                case 7 -> {
                    int len = din.readInt();
                    if (len < 0 || len > 16 * 1024 * 1024) {
                        throw new IOException("bad byte-array length");
                    }
                    byte[] bytes = new byte[len];
                    din.readFully(bytes);
                    yield new NbtValue(7, bytes);
                }
                case 8 -> new NbtValue(8, din.readUTF());
                case 9 -> {
                    int elementType = din.readUnsignedByte();
                    int len = din.readInt();
                    if (len < 0 || len > 1_048_576) {
                        throw new IOException("bad list length");
                    }
                    List<NbtValue> values = new ArrayList<>(Math.min(len, 1024));
                    for (int i = 0; i < len; i++) {
                        values.add(readPayload(din, elementType, depth + 1));
                    }
                    yield new NbtValue(9, new NbtList(elementType, values));
                }
                case 10 -> {
                    Map<String, NbtValue> map = new LinkedHashMap<>();
                    while (true) {
                        int childType = din.readUnsignedByte();
                        if (childType == 0) {
                            break;
                        }
                        String name = din.readUTF();
                        map.put(name, readPayload(din, childType, depth + 1));
                    }
                    yield new NbtValue(10, map);
                }
                case 11 -> {
                    int len = din.readInt();
                    if (len < 0 || len > 16 * 1024 * 1024) {
                        throw new IOException("bad int-array length");
                    }
                    int[] ints = new int[len];
                    for (int i = 0; i < len; i++) {
                        ints[i] = din.readInt();
                    }
                    yield new NbtValue(11, ints);
                }
                case 12 -> {
                    int len = din.readInt();
                    if (len < 0 || len > 16 * 1024 * 1024) {
                        throw new IOException("bad long-array length");
                    }
                    long[] longs = new long[len];
                    for (int i = 0; i < len; i++) {
                        longs[i] = din.readLong();
                    }
                    yield new NbtValue(12, longs);
                }
                default -> throw new IOException("unknown NBT tag type " + type);
            };
        }

        // ---- NBT text-component extraction (Paper 26.2 .dat compound form) ----
        // Mirrors collectText/extractInsertion below on the NBT compound tree: a "text" string
        // wins, otherwise the "translate" key string, with "extra" (and nested lists) recursed
        // in order; the root "insertion" string matches live Component.insertion().

        /**
         * True only for legacy JSON component strings (trimmed text starting with '{' or '[').
         * Paper 26.2 TAG_String lore/custom_name elements are literal text otherwise, so they
         * must not be JSON-parsed (a quoted literal keeps its quotes, matching live plain text).
         */
        private static boolean isJsonComponentString(String text) {
            if (text == null) {
                return false;
            }
            String trimmed = text.trim();
            return trimmed.startsWith("{") || trimmed.startsWith("[");
        }

        private static String plainTextFromNbtValue(NbtValue value) {
            StringBuilder sb = new StringBuilder();
            collectTextFromNbt(value, sb);
            return sb.toString();
        }

        private static String insertionFromNbtValue(NbtValue value) {
            if (value != null && value.type() == 10) {
                @SuppressWarnings("unchecked")
                Map<String, NbtValue> map = (Map<String, NbtValue>) value.value();
                String insertion = asString(map.get("insertion"));
                return insertion != null ? insertion : "";
            }
            return "";
        }

        private static void collectTextFromNbt(NbtValue node, StringBuilder sb) {
            if (node == null) {
                return;
            }
            if (node.type() == 8) {
                String text = asString(node);
                if (text != null) {
                    sb.append(text);
                }
            } else if (node.type() == 9) {
                NbtList list = (NbtList) node.value();
                for (NbtValue child : list.values()) {
                    collectTextFromNbt(child, sb);
                }
            } else if (node.type() == 10) {
                @SuppressWarnings("unchecked")
                Map<String, NbtValue> map = (Map<String, NbtValue>) node.value();
                NbtValue text = map.get("text");
                if (text != null && text.type() == 8) {
                    String s = asString(text);
                    if (s != null) {
                        sb.append(s);
                    }
                } else if (text != null && (text.type() == 10 || text.type() == 9)) {
                    collectTextFromNbt(text, sb);
                } else {
                    String translate = asString(map.get("translate"));
                    if (translate != null) {
                        sb.append(translate);
                    }
                }
                NbtValue extra = map.get("extra");
                if (extra != null) {
                    collectTextFromNbt(extra, sb);
                }
            }
        }

        // ---- minimal JSON text-component extraction (plain text + insertion) ----

        static String extractPlainText(String json) {
            Object parsed = parseJson(json);
            StringBuilder sb = new StringBuilder();
            collectText(parsed, sb);
            return sb.toString();
        }

        static String extractInsertion(String json) {
            Object parsed = parseJson(json);
            if (parsed instanceof Map<?, ?> map) {
                Object insertion = map.get("insertion");
                return insertion instanceof String s ? s : "";
            }
            return "";
        }

        private static void collectText(Object node, StringBuilder sb) {
            if (node instanceof String s) {
                sb.append(s);
            } else if (node instanceof List<?> list) {
                for (Object child : list) {
                    collectText(child, sb);
                }
            } else if (node instanceof Map<?, ?> map) {
                Object text = map.get("text");
                if (text instanceof String s) {
                    sb.append(s);
                } else if (!(text instanceof Map) && !(text instanceof List)) {
                    Object translate = map.get("translate");
                    if (translate instanceof String t) {
                        sb.append(t);
                    }
                }
                if (text instanceof Map || text instanceof List) {
                    collectText(text, sb);
                }
                Object extra = map.get("extra");
                if (extra != null) {
                    collectText(extra, sb);
                }
            }
        }

        private static Object parseJson(String json) {
            if (json == null) {
                return null;
            }
            int[] pos = {0};
            try {
                Object value = parseValue(json, pos);
                return value;
            } catch (RuntimeException e) {
                return null;
            }
        }

        private static Object parseValue(String s, int[] pos) {
            skipWs(s, pos);
            if (pos[0] >= s.length()) {
                throw new IllegalArgumentException("eof");
            }
            char c = s.charAt(pos[0]);
            return switch (c) {
                case '{' -> parseObject(s, pos);
                case '[' -> parseArray(s, pos);
                case '"' -> parseString(s, pos);
                case 't' -> {
                    expect(s, pos, "true");
                    yield Boolean.TRUE;
                }
                case 'f' -> {
                    expect(s, pos, "false");
                    yield Boolean.FALSE;
                }
                case 'n' -> {
                    expect(s, pos, "null");
                    yield null;
                }
                default -> parseNumber(s, pos);
            };
        }

        private static Map<String, Object> parseObject(String s, int[] pos) {
            pos[0]++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs(s, pos);
            if (pos[0] < s.length() && s.charAt(pos[0]) == '}') {
                pos[0]++;
                return map;
            }
            while (true) {
                skipWs(s, pos);
                String key = parseString(s, pos);
                skipWs(s, pos);
                if (pos[0] >= s.length() || s.charAt(pos[0]) != ':') {
                    throw new IllegalArgumentException("expected :");
                }
                pos[0]++;
                Object value = parseValue(s, pos);
                map.put(key, value);
                skipWs(s, pos);
                if (pos[0] >= s.length()) {
                    throw new IllegalArgumentException("eof in object");
                }
                char c = s.charAt(pos[0]++);
                if (c == '}') {
                    return map;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("expected , or }");
                }
            }
        }

        private static List<Object> parseArray(String s, int[] pos) {
            pos[0]++;
            List<Object> list = new ArrayList<>();
            skipWs(s, pos);
            if (pos[0] < s.length() && s.charAt(pos[0]) == ']') {
                pos[0]++;
                return list;
            }
            while (true) {
                list.add(parseValue(s, pos));
                skipWs(s, pos);
                if (pos[0] >= s.length()) {
                    throw new IllegalArgumentException("eof in array");
                }
                char c = s.charAt(pos[0]++);
                if (c == ']') {
                    return list;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("expected , or ]");
                }
            }
        }

        private static String parseString(String s, int[] pos) {
            if (s.charAt(pos[0]) != '"') {
                throw new IllegalArgumentException("expected string");
            }
            pos[0]++;
            StringBuilder sb = new StringBuilder();
            while (pos[0] < s.length()) {
                char c = s.charAt(pos[0]++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos[0] >= s.length()) {
                        break;
                    }
                    char esc = s.charAt(pos[0]++);
                    switch (esc) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos[0] + 4 > s.length()) {
                                throw new IllegalArgumentException("bad unicode escape");
                            }
                            sb.append((char) Integer.parseInt(s.substring(pos[0], pos[0] + 4), 16));
                            pos[0] += 4;
                        }
                        default -> sb.append(esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private static Object parseNumber(String s, int[] pos) {
            int start = pos[0];
            while (pos[0] < s.length() && "-+0123456789.eE".indexOf(s.charAt(pos[0])) >= 0) {
                pos[0]++;
            }
            if (start == pos[0]) {
                throw new IllegalArgumentException("bad value");
            }
            return s.substring(start, pos[0]);
        }

        private static void expect(String s, int[] pos, String literal) {
            if (!s.startsWith(literal, pos[0])) {
                throw new IllegalArgumentException("expected " + literal);
            }
            pos[0] += literal.length();
        }

        private static void skipWs(String s, int[] pos) {
            while (pos[0] < s.length()) {
                char c = s.charAt(pos[0]);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                    pos[0]++;
                } else {
                    break;
                }
            }
        }
    }
}
