package dev.fugu.tv.furniture;

import com.destroystokyo.paper.event.player.PlayerRecipeBookClickEvent;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.config.StartupRecoveryPhase;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvFurnitureGeometry;
import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.db.TvDbWriter;
import dev.fugu.tv.purchase.TvPurchaseService;
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockCookEvent;
import org.bukkit.event.block.BlockDispenseArmorEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.inventory.BrewerInventory;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceBurnEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.event.inventory.SmithItemEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Furniture placement/pickup orchestration and the full Paper 26.2 barrier table.
 * Natural PlayerInteractEvent is the only placement entry (no synthetic place/break
 * events). Pickup CAS fixes the completed source PLACE row; entities are removed
 * only on an exact PDC 4-tuple match; spatial locks stay registered until the
 * return-mail COMPLETED commit deletes installation + locks in one transaction.
 * Coexistence guarantee scope: the isolated 6-JAR configuration only.
 */
public final class TvFurnitureManager implements Listener {

    public static final NamespacedKey KEY_LAST_CONSUME_EVIDENCE =
            new NamespacedKey("fugu_tv", "last_consume_evidence");
    public static final NamespacedKey KEY_TRADER_EQUIPMENT =
            new NamespacedKey("fugu", "trader_equipment");
    private static final Set<UUID> EMPTY = Set.of();

    public record ActiveTv(String tvId, String ownerUuid, UUID worldUuid,
            TvFurnitureGeometry.BlockPos origin, TvSizeType sizeType, TvMountType mountType,
            TvFacing facing, long generation, String placementToken, String state) {}

    public record WatchTarget(String tvId, UUID worldUuid, double x, double y, double z) {}

    public interface ProtectionCapturer {
        TvProtectionAuthSnapshot.CaptureResult capture(Player actor, Block block);
    }

    private final JavaPlugin plugin;
    private final TvItems items;
    private final TvSpatialLockIndex index;
    private final PendingCellBarrier pending;
    private final Supplier<TvDatabase> dbSupplier;
    private final TvDbWriter writer;
    private final ExecutorService evidenceIo;
    private final ExecutorService coreIo;
    private final DispatchGate gate;
    private final Supplier<StartupRecoveryPhase> phaseSupplier;
    private final Supplier<TvPluginConfig> configSupplier;
    private final String bootInstanceId;
    private final ProtectionCapturer protection;
    private final TvPlayerdataSaveVerifier verifier = new TvPlayerdataSaveVerifier();

    private final Map<UUID, Set<String>> liveOpsByActor = new ConcurrentHashMap<>();
    /** DispatchGate active-op sequence per furniture opId (registered at live start, removed at confirmed terminal). */
    private final Map<String, Long> gateOpSeqByOpId = new ConcurrentHashMap<>();
    private final Map<UUID, String> connectionByPlayer = new ConcurrentHashMap<>();
    private final Map<String, List<UUID>> entitiesByTv = new ConcurrentHashMap<>();
    private final Map<UUID, WatchTarget> watchTargets = new ConcurrentHashMap<>();
    private final Set<UUID> moveEdgeFired = ConcurrentHashMap.newKeySet();
    private volatile List<ActiveTv> activeInstallations = List.of();
    private volatile Consumer<UUID> leaseInvalidator = uuid -> {};
    private volatile java.util.function.Function<String, TvPurchaseService.PurchaseOutcome> pickupDispatcher;
    private volatile Supplier<TvPurchaseService.AuthContext> pickupAuthSupplier;
    private volatile Supplier<dev.fugu.contracts.control.ControlContext> adoptedContextSupplier;
    private volatile Supplier<Path> primaryWorldFolderSupplier =
            () -> Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().getFirst().getWorldFolder().toPath();
    private volatile BooleanSupplier verifyCompiledSupplier = () -> false;
    private final AtomicBoolean respawnInFlight = new AtomicBoolean(false);

    public TvFurnitureManager(JavaPlugin plugin, TvItems items, TvSpatialLockIndex index,
            PendingCellBarrier pending, Supplier<TvDatabase> dbSupplier, TvDbWriter writer,
            ExecutorService evidenceIo, ExecutorService coreIo, DispatchGate gate,
            Supplier<StartupRecoveryPhase> phaseSupplier, Supplier<TvPluginConfig> configSupplier,
            String bootInstanceId, ProtectionCapturer protection) {
        this.plugin = plugin;
        this.items = items;
        this.index = index;
        this.pending = pending;
        this.dbSupplier = dbSupplier;
        this.writer = writer;
        this.evidenceIo = evidenceIo;
        this.coreIo = coreIo;
        this.gate = gate;
        this.phaseSupplier = phaseSupplier;
        this.configSupplier = configSupplier;
        this.bootInstanceId = bootInstanceId;
        this.protection = protection;
    }

    public void setLeaseInvalidator(Consumer<UUID> invalidator) {
        this.leaseInvalidator = invalidator == null ? uuid -> {} : invalidator;
    }

    public void setPickupDispatcher(
            java.util.function.Function<String, TvPurchaseService.PurchaseOutcome> dispatcher,
            Supplier<TvPurchaseService.AuthContext> authSupplier,
            Supplier<dev.fugu.contracts.control.ControlContext> adoptedSupplier) {
        this.pickupDispatcher = dispatcher;
        this.pickupAuthSupplier = authSupplier;
        this.adoptedContextSupplier = adoptedSupplier;
    }

    public void setPrimaryWorldFolderSupplier(Supplier<Path> supplier) {
        if (supplier != null) {
            this.primaryWorldFolderSupplier = supplier;
        }
    }

    public void setActiveInstallations(List<ActiveTv> installations) {
        this.activeInstallations = installations == null ? List.of() : List.copyOf(installations);
    }

    public void setVerifyCompiledSupplier(BooleanSupplier supplier) {
        if (supplier != null) {
            this.verifyCompiledSupplier = supplier;
        }
    }

    /** Snapshot of the in-memory active-installation registry (main-thread maintained). */
    public List<ActiveTv> activeInstallations() {
        return activeInstallations;
    }

    /** Insert-or-replace one registry entry; called on placement completion / pickup start. */
    public void upsertActiveInstallation(ActiveTv entry) {
        if (entry == null || entry.tvId() == null) {
            return;
        }
        List<ActiveTv> next = new ArrayList<>(activeInstallations.size() + 1);
        boolean replaced = false;
        for (ActiveTv cur : activeInstallations) {
            if (cur.tvId().equals(entry.tvId())) {
                next.add(entry);
                replaced = true;
            } else {
                next.add(cur);
            }
        }
        if (!replaced) {
            next.add(entry);
        }
        activeInstallations = List.copyOf(next);
    }

    /** Replace only the lifecycle state (ACTIVE -> REMOVING / ISOLATED) of one registry entry. */
    public void markActiveInstallationState(String tvId, String state) {
        if (tvId == null || state == null) {
            return;
        }
        List<ActiveTv> next = new ArrayList<>(activeInstallations.size());
        for (ActiveTv cur : activeInstallations) {
            if (cur.tvId().equals(tvId)) {
                next.add(new ActiveTv(cur.tvId(), cur.ownerUuid(), cur.worldUuid(), cur.origin(),
                        cur.sizeType(), cur.mountType(), cur.facing(), cur.generation(),
                        cur.placementToken(), state));
            } else {
                next.add(cur);
            }
        }
        activeInstallations = List.copyOf(next);
    }

    public void removeActiveInstallation(String tvId) {
        if (tvId == null) {
            return;
        }
        List<ActiveTv> next = new ArrayList<>(activeInstallations.size());
        for (ActiveTv cur : activeInstallations) {
            if (!cur.tvId().equals(tvId)) {
                next.add(cur);
            }
        }
        activeInstallations = List.copyOf(next);
    }

    public String connectionIdOf(UUID player) {
        return connectionByPlayer.get(player);
    }

    public boolean isFenceB(UUID playerUuid) {
        Set<String> ops = liveOpsByActor.get(playerUuid);
        return ops != null && !ops.isEmpty();
    }

    public boolean isFenceBOp(UUID playerUuid, String opId) {
        Set<String> ops = liveOpsByActor.get(playerUuid);
        if (ops == null) {
            return false;
        }
        for (String op : ops) {
            if (!op.equals(opId)) {
                return true;
            }
        }
        return false;
    }

    private void registerLive(UUID actor, String opId) {
        if (opId != null) {
            registerGateOp(opId);
        }
        if (actor != null) {
            liveOpsByActor.computeIfAbsent(actor, k -> ConcurrentHashMap.newKeySet()).add(opId);
        }
    }

    /** Registers the op in DispatchGate.activeOps so drain convergence and evidence A count it. */
    private void registerGateOp(String opId) {
        if (gate == null || opId == null) {
            return;
        }
        gateOpSeqByOpId.computeIfAbsent(opId, id -> gate.registerActiveOp("furniture:" + id));
    }

    /** Removes the DispatchGate registration; call only after the terminal DB state is read back/confirmed. */
    private void unregisterGateOp(String opId) {
        if (gate == null || opId == null) {
            return;
        }
        Long seq = gateOpSeqByOpId.remove(opId);
        if (seq != null) {
            gate.removeActiveOp(seq);
        }
    }

    private void clearLive(UUID actor, String opId) {
        // Gate registration is released here: every caller reaches clearLive only after
        // the op's terminal/isolated DB state was confirmed (or the op definitively
        // aborted before any DB reservation), which keeps trackedActiveOpsRemaining exact.
        unregisterGateOp(opId);
        if (actor == null) {
            return;
        }
        Set<String> ops = liveOpsByActor.get(actor);
        if (ops != null) {
            ops.remove(opId);
            if (ops.isEmpty()) {
                liveOpsByActor.remove(actor);
            }
        }
    }

    /** Fixed protection caps (independent of config): 5ms per adapter / 15ms total. */
    private static final long PROTECTION_ADAPTER_CAP_MICROS = 5_000L;
    private static final long PROTECTION_TOTAL_CAP_MICROS = 15_000L;

    /**
     * Shared final-protection check for placement and pickup: the fresh capture must
     * be allowed, respect the fixed 5ms/15ms caps, be fresh, and (when a before
     * snapshot exists) digest-match the before snapshot which must itself be fresh.
     */
    private boolean protectionFreshAndMatching(TvProtectionAuthSnapshot.CaptureResult fresh,
            TvProtectionAuthSnapshot before, long nowMonoMs) {
        if (fresh == null || !fresh.allowed() || fresh.snapshot() == null) {
            return false;
        }
        TvProtectionAuthSnapshot snap = fresh.snapshot();
        if (snap.adapterMaxMicros() > PROTECTION_ADAPTER_CAP_MICROS
                || snap.totalMaxMicros() > PROTECTION_TOTAL_CAP_MICROS) {
            return false;
        }
        if (!snap.isFresh(nowMonoMs)) {
            return false;
        }
        if (before != null && (!before.isFresh(nowMonoMs) || !before.digestMatches(snap))) {
            return false;
        }
        return true;
    }

    private static long nowMonoMs() {
        return System.nanoTime() / 1_000_000L;
    }

    /**
     * Marks a PLACE op CONSUME_UNCONFIRMED without touching the write-once
     * {@code before_marker_state} column (state + save-state only), then releases
     * the local fence B only after the DB transition is confirmed by read-back.
     */
    private void markConsumeUnconfirmed(Player player, String opId) {
        TvDatabase db = dbSupplier.get();
        if (db == null || writer == null) {
            return;
        }
        try {
            writer.submit(() -> {
                boolean confirmed = false;
                try {
                    db.execute("UPDATE tv_furniture_ops SET state='CONSUME_UNCONFIRMED', "
                            + "consume_save_state='UNCONFIRMED', row_version=row_version+1, updated_at_ms=? "
                            + "WHERE op_id=? AND state IN ('RESERVED','CONSUME_INTENT')",
                            System.currentTimeMillis(), opId);
                    List<Map<String, Object>> rows = db.query(
                            "SELECT state FROM tv_furniture_ops WHERE op_id=?", opId);
                    confirmed = !rows.isEmpty()
                            && "CONSUME_UNCONFIRMED".equals(String.valueOf(rows.get(0).get("state")));
                } catch (Exception ignored) {
                    confirmed = false;
                }
                boolean releaseFence = confirmed;
                runOnMain(() -> {
                    if (releaseFence) {
                        clearLive(player == null ? null : player.getUniqueId(), opId);
                    }
                });
                return null;
            });
        } catch (RejectedExecutionException ignored) {
            // Keep fence B + pending barrier (DB outcome unknown); startup reconciliation isolates.
        }
    }

    public void registerWatchTarget(UUID player, WatchTarget target) {
        if (target != null) {
            watchTargets.put(player, target);
            moveEdgeFired.remove(player);
        }
    }

    public void clearWatchTarget(UUID player) {
        watchTargets.remove(player);
        moveEdgeFired.remove(player);
    }

    // ---------------- placement ----------------

    private static final class PlaceContext {
        Player player;
        String opId;
        String tvId;
        TvFurnitureSpec spec;
        TvMountType mount;
        TvFacing facing;
        TvFurnitureGeometry.BlockPos origin;
        List<TvSpatialLockIndex.CellKey> occupied;
        List<TvSpatialLockIndex.CellKey> support;
        int slot;
        String placementToken;
        String traderEquipment;
        String equipmentTag;
        Byte placeItemByte;
        String itemFingerprint;
        String authDigest;
        TvProtectionAuthSnapshot authSnapshot;
        UUID worldUuid;
        String originChannel;
        String connectionId;
        long generation = 1L;
        String fenceSeqIgnored;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPlayerInteract(PlayerInteractEvent event) {
        boolean preDeniedByOther = event.useItemInHand() == org.bukkit.event.Event.Result.DENY
                || event.useInteractedBlock() == org.bukkit.event.Event.Result.DENY;
        Player player = event.getPlayer();
        org.bukkit.inventory.ItemStack hand = event.getItem();
        boolean handTv = TvItems.isAnyTvItem(hand);
        if (handTv || (event.getHand() == EquipmentSlot.OFF_HAND
                && TvItems.isAnyTvItem(player.getInventory().getItemInOffHand()))) {
            event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        }
        Block clicked = event.getClickedBlock();
        if (clicked != null) {
            Material type = clicked.getType();
            boolean shelf = isWoodenShelf(type);
            // Input-block DENY is scoped to TV-relevant players only (TV item in either
            // hand or fence B); unrelated players use these blocks normally.
            boolean tvHeld = handTv
                    || TvItems.isAnyTvItem(player.getInventory().getItemInMainHand())
                    || TvItems.isAnyTvItem(player.getInventory().getItemInOffHand());
            if (TvBarrierPolicy.inputBlockShouldDeny(type.name(), tvHeld, isFenceB(player.getUniqueId()))) {
                event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
            }
            if (TvBarrierPolicy.shelfInteractionShouldDeny(shelf, hotbarHasTv(player), isFenceB(player.getUniqueId()))) {
                event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
            }
        }
        if (preDeniedByOther || !handTv || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || clicked == null) {
            return;
        }
        tryBeginPlace(player, clicked, event.getBlockFace(), hand, player.getInventory().getHeldItemSlot());
    }

    private boolean isWoodenShelf(Material type) {
        try {
            return Tag.WOODEN_SHELVES.isTagged(type);
        } catch (Throwable e) {
            return type.name().endsWith("_SHELF");
        }
    }

    private boolean hotbarHasTv(Player player) {
        for (int i = 0; i < 9; i++) {
            if (TvItems.isAnyTvItem(player.getInventory().getItem(i))) {
                return true;
            }
        }
        return false;
    }

    private void tryBeginPlace(Player player, Block clicked, BlockFace face,
            org.bukkit.inventory.ItemStack hand, int slot) {
        TvPluginConfig cfg = configSupplier.get();
        if (phaseSupplier.get() != StartupRecoveryPhase.READY_NORMAL || cfg == null
                || !gate.canAcceptNewWork(bootInstanceId) || gate.mutationsPaused()) {
            message(player, "TV は現在設置を受け付けていません");
            return;
        }
        if (cfg.worldDisallowed(clicked.getWorld().getName()) || !cfg.worldApproved(clicked.getWorld().getName())) {
            message(player, "このワールドでは設置できません");
            return;
        }
        if (face == BlockFace.DOWN) {
            return;
        }
        TvMountType mount = face == BlockFace.UP ? TvMountType.STAND : TvMountType.WALL;
        String equipmentTag = TvItems.equipmentTagOf(hand);
        TvFurnitureSpec spec = TvFurnitureSpec.fromSkuId(equipmentTag).orElse(null);
        String token = TvItems.placementTokenOf(hand);
        String traderEquipment = traderEquipmentOf(hand);
        Byte placeItemByte = placeItemByteOf(hand);
        if (spec == null || token == null || !spec.supportsMount(mount)) {
            return;
        }
        double reach = player.getLocation().distance(clicked.getLocation().add(0.5, 0.5, 0.5));
        if (reach > cfg.maxReachBlocks()) {
            return;
        }
        TvFacing facing = mount == TvMountType.WALL && isHorizontal(face)
                ? TvFacing.valueOf(face.name())
                : TvFacing.fromLookDirection(player.getLocation().getDirection().getX(),
                        player.getLocation().getDirection().getZ());
        Block originBlock = clicked.getRelative(face);
        TvFurnitureGeometry.BlockPos origin = new TvFurnitureGeometry.BlockPos(
                originBlock.getX(), originBlock.getY(), originBlock.getZ());
        List<TvFurnitureGeometry.BlockPos> occupiedPos = TvFurnitureGeometry.footprint(origin, facing, spec.sizeType(), mount);
        List<TvFurnitureGeometry.BlockPos> supportPos = TvFurnitureGeometry.supportBlocks(origin, facing, spec.sizeType(), mount);
        for (TvFurnitureGeometry.BlockPos p : occupiedPos) {
            if (!originBlock.getWorld().getBlockAt(p.x(), p.y(), p.z()).isEmpty()) {
                return;
            }
        }
        for (TvFurnitureGeometry.BlockPos p : supportPos) {
            if (originBlock.getWorld().getBlockAt(p.x(), p.y(), p.z()).isEmpty()) {
                return;
            }
        }
        // Initial capture is taken at the origin block (clicked.getRelative(face)), never
        // at the clicked block: the final re-authorization captures the same origin, so
        // digestMatches holds exactly when the clicked block differs from the origin.
        TvProtectionAuthSnapshot.CaptureResult auth = protection == null ? null
                : protection.capture(player, originBlock);
        if (auth == null || !auth.allowed()) {
            message(player, "保護ポリシーにより設置できません");
            return;
        }
        UUID worldUuid = clicked.getWorld().getUID();
        List<TvSpatialLockIndex.CellKey> occ = occupiedPos.stream()
                .map(p -> TvSpatialLockIndex.CellKey.occupied(worldUuid, p.x(), p.y(), p.z())).toList();
        List<TvSpatialLockIndex.CellKey> sup = supportPos.stream()
                .map(p -> TvSpatialLockIndex.CellKey.support(worldUuid, p.x(), p.y(), p.z())).toList();
        PlaceContext ctx = new PlaceContext();
        ctx.player = player;
        ctx.opId = UUID.randomUUID().toString();
        ctx.tvId = UUID.randomUUID().toString();
        ctx.spec = spec;
        ctx.mount = mount;
        ctx.facing = facing;
        ctx.origin = origin;
        ctx.occupied = occ;
        ctx.support = sup;
        ctx.slot = slot;
        ctx.placementToken = token;
        ctx.traderEquipment = traderEquipment;
        ctx.equipmentTag = equipmentTag;
        ctx.placeItemByte = placeItemByte;
        ctx.itemFingerprint = TvItems.fingerprint(hand);
        ctx.connectionId = connectionByPlayer.get(player.getUniqueId());
        ctx.authDigest = auth.snapshot().authDigest();
        ctx.authSnapshot = auth.snapshot();
        ctx.worldUuid = worldUuid;
        List<TvSpatialLockIndex.CellKey> allCells = new ArrayList<>(occ);
        allCells.addAll(sup);
        if (index.hasAnyProtected(allCells)) {
            message(player, "設置セルが保護されています");
            return;
        }
        if (!pending.tryRegister(ctx.opId, allCells)) {
            message(player, "設置セルが競合しています");
            return;
        }
        registerLive(player.getUniqueId(), ctx.opId);
        TvDatabase db = dbSupplier.get();
        if (db == null || db.isReadOnly()) {
            pending.release(ctx.opId);
            clearLive(player.getUniqueId(), ctx.opId);
            return;
        }
        String owner = player.getUniqueId().toString();
        writer.submit(() -> {
            boolean explicitSuccess = false;
            boolean unknown = false;
            try {
                if (db.hasIsolatedFence(owner, bootInstanceId)
                        || db.hasLiveInFlightFence(owner, bootInstanceId, ctx.opId)) {
                    explicitSuccess = false;
                } else {
                    long activeCount = db.queryLong(
                            "SELECT COUNT(DISTINCT tv_id) FROM tv_installations WHERE owner_uuid=? AND state='ACTIVE'", owner);
                    int limit = player.hasPermission("fugu.tv.admin") ? cfg.adminMaxTvs() : cfg.playerMaxTvs();
                    String originChannel = resolveOriginChannel(db, token, ctx.traderEquipment,
                            ctx.equipmentTag, ctx.placeItemByte, ctx.placementToken);
                    if (originChannel != null && activeCount < limit) {
                        ctx.originChannel = originChannel;
                        // Single writer transaction: fence_seq + RESERVED op + all cell locks atomically.
                        db.inTransaction(() -> {
                            long fenceSeq = db.nextFenceSeq();
                            long now = System.currentTimeMillis();
                            db.execute("INSERT INTO tv_furniture_ops(op_id, tv_id, op_type, origin_channel, process_boot_id, "
                                    + "fence_seq, actor_type, actor_id, actor_uuid, owner_uuid, placement_token, "
                                    + "item_fingerprint, protection_auth_digest, cas_delivery_reservations, "
                                    + "delivery_attempt_state, size_type, mount_type, world, world_uuid, "
                                    + "installation_generation, x, y, z, facing, before_state, state, row_version, "
                                    + "created_at_ms, updated_at_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,0,'NONE',?,?,?,?,?,?,?,?,?,?,"
                                    + "'RESERVED',1,?,?)",
                                    ctx.opId, ctx.tvId, "PLACE", originChannel, bootInstanceId, fenceSeq,
                                    "PLAYER", player.getName(), owner, owner, token, ctx.itemFingerprint, ctx.authDigest,
                                    spec.sizeType().name(), mount.name(), clicked.getWorld().getName(), worldUuid.toString(),
                                    1L, origin.x(), origin.y(), origin.z(), facing.name(),
                                    clicked.getType().name(), now, now);
                            for (TvSpatialLockIndex.CellKey c : occ) {
                                db.execute("INSERT INTO tv_spatial_locks(world_uuid,x,y,z,lock_kind,tv_id,op_id) "
                                        + "VALUES(?,?,?,?,?,?,?)", worldUuid.toString(), c.x(), c.y(), c.z(),
                                        "OCCUPIED", ctx.tvId, ctx.opId);
                            }
                            for (TvSpatialLockIndex.CellKey c : sup) {
                                db.execute("INSERT INTO tv_spatial_locks(world_uuid,x,y,z,lock_kind,tv_id,op_id) "
                                        + "VALUES(?,?,?,?,?,?,?)", worldUuid.toString(), c.x(), c.y(), c.z(),
                                        "SUPPORT", ctx.tvId, ctx.opId);
                            }
                            return null;
                        });
                        explicitSuccess = true;
                    }
                }
            } catch (Exception e) {
                unknown = true;
            }
            boolean success = explicitSuccess;
            boolean isUnknown = unknown;
            runOnMain(() -> {
                if (success) {
                    pending.promote(ctx.opId);
                    index.register(ctx.tvId, occ, sup);
                    continueConsume(player, ctx);
                } else if (isUnknown) {
                    // CAS/IO unknown: keep PendingCellBarrier + fence B; read-only reconciliation only.
                    plugin.getLogger().warning("TV place reserve unknown outcome op=" + ctx.opId);
                } else {
                    pending.release(ctx.opId);
                    clearLive(player.getUniqueId(), ctx.opId);
                    message(player, "設置を予約できませんでした");
                }
            });
            return null;
        });
    }

    /**
     * Pure issuance-source decision shared with {@link #resolveOriginChannel}:
     * exactly one eligible delivered/completed source wins; more than one is
     * ambiguous and yields null. With no eligible source, the B-238 general
     * fallback ({@code GENERAL_ORDER}) applies only when there is no existing
     * source row at all for the token (no {@code tv_orders} row and no
     * pickup-return row in any state), the B-238 signature matches, and this
     * is not the verify JAR. Any existing-but-unresolved source row blocks
     * the fallback (null), as does a signature mismatch.
     */
    static String resolveOriginChannelDecision(boolean hadAnyOrderRow, List<String> deliveredOrders,
            boolean hadAnyReturnRow, List<String> completedReturns,
            boolean generalSignatureMatch, boolean verifyCompiled) {
        List<String> delivered = deliveredOrders == null ? List.of() : deliveredOrders;
        List<String> completed = completedReturns == null ? List.of() : completedReturns;
        int total = delivered.size() + completed.size();
        if (total > 1) {
            return null;
        }
        if (total == 1) {
            return delivered.isEmpty() ? completed.get(0) : delivered.get(0);
        }
        if (hadAnyOrderRow || hadAnyReturnRow) {
            return null;
        }
        if (verifyCompiled || !generalSignatureMatch) {
            return null;
        }
        return "GENERAL_ORDER";
    }

    private boolean isVerifyCompiled() {
        BooleanSupplier supplier = verifyCompiledSupplier;
        return supplier != null && supplier.getAsBoolean();
    }

    /**
     * Strict single issuance-source resolution: exactly one eligible source row
     * (DELIVERED order or COMPLETED pickup-return) whose token is still unused
     * (no non-rolled-back PLACE op and no live installation carries it). Any
     * ambiguity, wrong state or prior use yields null (placement refused).
     * The B-238 {@code GENERAL_ORDER} fallback applies only when no source row
     * for the token exists at all, the signature matches, and this is not the
     * verify JAR; it is then consumed by this first placement under the same
     * unused-token check. Ambiguous or unresolved existing rows never fall back.
     */
    String resolveOriginChannel(TvDatabase db, String token, String traderEquipment,
            String equipmentTag, Byte placeItemByte, String placementToken) throws Exception {
        List<Map<String, Object>> orders = db.query(
                "SELECT origin_channel, state, confirmed_terminal_state FROM tv_orders WHERE issued_token=?", token);
        boolean hadAnyOrderRow = !orders.isEmpty();
        List<String> deliveredOrders = new ArrayList<>();
        for (Map<String, Object> order : orders) {
            if ("DELIVERED".equals(String.valueOf(order.get("state")))
                    && "DELIVERED".equals(String.valueOf(order.get("confirmed_terminal_state")))) {
                deliveredOrders.add(String.valueOf(order.get("origin_channel")));
            }
        }
        List<Map<String, Object>> returnRows = db.query(
                "SELECT origin_channel, state, confirmed_terminal_state FROM tv_furniture_ops WHERE issued_token=? "
                        + "AND op_type IN ('PICKUP','ADMIN_REMOVE_RETURN')", token);
        boolean hadAnyReturnRow = !returnRows.isEmpty();
        List<String> completedReturns = new ArrayList<>();
        for (Map<String, Object> ret : returnRows) {
            if ("COMPLETED".equals(String.valueOf(ret.get("state")))
                    && "COMPLETED".equals(String.valueOf(ret.get("confirmed_terminal_state")))) {
                completedReturns.add(String.valueOf(ret.get("origin_channel")));
            }
        }
        boolean generalSignatureMatch = matchesB238TvGeneralSignature(traderEquipment, equipmentTag,
                placeItemByte, placementToken, token);
        String resolved = resolveOriginChannelDecision(hadAnyOrderRow, deliveredOrders,
                hadAnyReturnRow, completedReturns, generalSignatureMatch, isVerifyCompiled());
        if (resolved == null) {
            return null;
        }
        long usedPlaces = db.queryLong(
                "SELECT COUNT(*) FROM tv_furniture_ops WHERE op_type='PLACE' AND placement_token=? "
                        + "AND (confirmed_terminal_state IS NULL OR confirmed_terminal_state<>'ROLLED_BACK')", token);
        if (usedPlaces > 0) {
            return null;
        }
        long usedInstallations = db.queryLong(
                "SELECT COUNT(*) FROM tv_installations WHERE placement_token=?", token);
        if (usedInstallations > 0) {
            return null;
        }
        return resolved;
    }

    /**
     * Pure B-238 TV general-order signature check: the {@code fugu:trader_equipment}
     * stable key must be one of the three TV keys, {@code fugu_tv:equipment_tag} must
     * be that key's SKU, {@code fugu_tv:place_item} BYTE must be 1, and the
     * placement token must equal the expected token, be non-empty and parse as a
     * UUID. Any missing/mismatched field yields false (placement refused).
     */
    static boolean matchesB238TvGeneralSignature(String traderEquipment, String equipmentTag,
            Byte placeItem, String placementToken, String expectedToken) {
        if (traderEquipment == null || equipmentTag == null || placeItem == null
                || placementToken == null || placementToken.isEmpty()
                || expectedToken == null || expectedToken.isEmpty()
                || !placementToken.equals(expectedToken)
                || placeItem.byteValue() != (byte) 1) {
            return false;
        }
        String expectedSku = switch (traderEquipment) {
            case "EQ:fugu-tv:tv_small_1x1" -> TvFurnitureSpec.SMALL_1X1.skuId();
            case "EQ:fugu-tv:tv_wide_3x2" -> TvFurnitureSpec.WIDE_3X2.skuId();
            case "EQ:fugu-tv:tv_theater_4x3" -> TvFurnitureSpec.THEATER_4X3.skuId();
            default -> null;
        };
        if (expectedSku == null || !expectedSku.equals(equipmentTag)) {
            return false;
        }
        try {
            UUID.fromString(placementToken);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Safe {@code fugu:trader_equipment} STRING read; type mismatch/absent yields null. */
    private static String traderEquipmentOf(org.bukkit.inventory.ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        try {
            return meta.getPersistentDataContainer().get(KEY_TRADER_EQUIPMENT, PersistentDataType.STRING);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Safe {@code fugu_tv:place_item} BYTE read; type mismatch/absent yields null. */
    private static Byte placeItemByteOf(org.bukkit.inventory.ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        try {
            return meta.getPersistentDataContainer().get(TvItems.KEY_PLACE_ITEM, PersistentDataType.BYTE);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void continueConsume(Player player, PlaceContext ctx) {
        Path worldFolder = primaryWorldFolderSupplier.get();
        if (worldFolder == null || !player.isOnline() || player.isDead()) {
            isolatePlaceUnknown(player, ctx, "WORLD_FOLDER_OR_PLAYER");
            return;
        }
        player.saveData();
        try {
            evidenceIo.submit(() -> {
            Path dat = TvPlayerdataSaveVerifier.resolvePrimaryDat(worldFolder, player.getUniqueId());
            TvPlayerdataSaveVerifier.DatSnapshot before = verifier.readDat(dat, ctx.placementToken);
            String latestMarker = null;
            boolean hasHistory = false;
            try {
                TvDatabase db = dbSupplier.get();
                if (db != null) {
                    List<Map<String, Object>> rows = db.query(
                            "SELECT consume_evidence_json, consume_seq, op_id, placement_token, "
                                    + "installation_generation, save_nonce FROM tv_furniture_ops WHERE actor_uuid=? "
                                    + "AND op_type='PLACE' AND consume_evidence_json IS NOT NULL ORDER BY consume_seq DESC LIMIT 1",
                            player.getUniqueId().toString());
                    if (!rows.isEmpty()) {
                        hasHistory = true;
                        Map<String, Object> r = rows.get(0);
                        latestMarker = TvPlayerdataSaveVerifier.formatMarker(
                                String.valueOf(r.get("op_id")), String.valueOf(r.get("placement_token")),
                                ((Number) r.get("installation_generation")).longValue(),
                                ((Number) r.get("consume_seq")).longValue(), String.valueOf(r.get("save_nonce")));
                    }
                }
            } catch (Exception ignored) {
                latestMarker = null;
            }
            TvPlayerdataSaveVerifier.MarkerState state = verifier.evaluateBefore(before, latestMarker, hasHistory);
            boolean tokenOk = before.readable() && before.targetTokenCount() == 1
                    && state != TvPlayerdataSaveVerifier.MarkerState.UNKNOWN_OR_MISMATCH;
            runOnMain(() -> {
                if (!tokenOk || !sameHandItem(player, ctx)) {
                    isolatePlaceUnknown(player, ctx, "BEFORE_DAT_" + state);
                    return;
                }
                String nonce = UUID.randomUUID().toString();
                writer.submit(() -> {
                    long seq = nextConsumeSeq(player.getUniqueId().toString());
                    boolean applied = false;
                    try {
                        TvDatabase db = dbSupplier.get();
                        applied = db.execute("UPDATE tv_furniture_ops SET state='CONSUME_INTENT', consume_slot=?, "
                                + "before_marker_state=?, before_marker_value=?, consume_seq=?, save_nonce=?, "
                                + "row_version=row_version+1, updated_at_ms=? WHERE op_id=? AND state='RESERVED'",
                                ctx.slot, state.name(), before.markerValue(), seq, nonce,
                                System.currentTimeMillis(), ctx.opId) == 1;
                    } catch (Exception e) {
                        applied = false;
                    }
                    boolean ok = applied;
                    runOnMain(() -> {
                        if (!ok) {
                            isolatePlaceUnknown(player, ctx, "CONSUME_INTENT_CAS");
                            return;
                        }
                        consumeItemAndVerify(player, ctx, before, nonce, seq);
                    });
                    return null;
                });
            });
            return;
            });
        } catch (RejectedExecutionException e) {
            isolatePlaceUnknown(player, ctx, "EVIDENCE_IO_REJECTED");
        }
    }

    private long nextConsumeSeq(String actorUuid) {
        try {
            TvDatabase db = dbSupplier.get();
            return db.queryLong("SELECT COALESCE(MAX(consume_seq),0)+1 FROM tv_furniture_ops "
                    + "WHERE actor_uuid=? AND consume_seq IS NOT NULL", actorUuid);
        } catch (Exception e) {
            return 1L;
        }
    }

    private boolean sameHandItem(Player player, PlaceContext ctx) {
        org.bukkit.inventory.ItemStack cur = player.getInventory().getItem(ctx.slot);
        return TvItems.isAnyTvItem(cur) && ctx.placementToken.equals(TvItems.placementTokenOf(cur))
                && cur.getAmount() == 1;
    }

    private void consumeItemAndVerify(Player player, PlaceContext ctx,
            TvPlayerdataSaveVerifier.DatSnapshot before, String nonce, long seq) {
        if (!player.isOnline() || player.isDead() || !sameHandItem(player, ctx)
                || !ctx.itemFingerprint.equals(TvItems.fingerprint(player.getInventory().getItem(ctx.slot)))
                || (ctx.connectionId != null
                        && !ctx.connectionId.equals(connectionByPlayer.get(player.getUniqueId())))
                || isFenceBOp(player.getUniqueId(), ctx.opId)) {
            isolatePlaceUnknown(player, ctx, "PRE_CONSUME_REAUTH");
            return;
        }
        // Step 6 (immediately before consuming the item): fresh protection capture at
        // the origin plus space/support re-check. Any failure isolates without consuming.
        TvProtectionAuthSnapshot.CaptureResult step6Auth = null;
        boolean step6SpaceOk = true;
        try {
            step6Auth = protection == null ? null
                    : protection.capture(player, player.getWorld().getBlockAt(
                            ctx.origin.x(), ctx.origin.y(), ctx.origin.z()));
            for (TvFurnitureGeometry.BlockPos p : TvFurnitureGeometry.footprint(
                    ctx.origin, ctx.facing, ctx.spec.sizeType(), ctx.mount)) {
                if (!player.getWorld().getBlockAt(p.x(), p.y(), p.z()).isEmpty()) {
                    step6SpaceOk = false;
                    break;
                }
            }
            if (step6SpaceOk) {
                for (TvFurnitureGeometry.BlockPos p : TvFurnitureGeometry.supportBlocks(
                        ctx.origin, ctx.facing, ctx.spec.sizeType(), ctx.mount)) {
                    if (player.getWorld().getBlockAt(p.x(), p.y(), p.z()).isEmpty()) {
                        step6SpaceOk = false;
                        break;
                    }
                }
            }
        } catch (RuntimeException e) {
            step6SpaceOk = false;
        }
        if (!step6SpaceOk || !protectionFreshAndMatching(step6Auth, ctx.authSnapshot, nowMonoMs())) {
            isolatePlaceUnknown(player, ctx, "STEP6_PROTECTION_OR_SPACE");
            return;
        }
        org.bukkit.inventory.ItemStack cur = player.getInventory().getItem(ctx.slot);
        if (cur.getAmount() <= 1) {
            player.getInventory().setItem(ctx.slot, null);
        } else {
            cur.setAmount(cur.getAmount() - 1);
            player.getInventory().setItem(ctx.slot, cur);
        }
        String marker = TvPlayerdataSaveVerifier.formatMarker(ctx.opId, ctx.placementToken, ctx.generation, seq, nonce);
        player.getPersistentDataContainer().set(KEY_LAST_CONSUME_EVIDENCE, PersistentDataType.STRING, marker);
        player.saveData();
        Path worldFolder = primaryWorldFolderSupplier.get();
        try {
            evidenceIo.submit(() -> {
            Path dat = TvPlayerdataSaveVerifier.resolvePrimaryDat(worldFolder, player.getUniqueId());
            TvPlayerdataSaveVerifier.DatSnapshot after = verifier.readDat(dat, ctx.placementToken);
            TvPlayerdataSaveVerifier.ConsumeEvidence evidence = verifier.verifyAfter(
                    player.getUniqueId(), ctx.opId, ctx.placementToken, ctx.generation, seq, nonce,
                    ctx.slot, before, after,
                    before.markerValue() == null && after.targetTokenCount() == 0
                            ? TvPlayerdataSaveVerifier.MarkerState.INITIAL_ABSENT
                            : TvPlayerdataSaveVerifier.MarkerState.KNOWN_MATCH);
            runOnMain(() -> {
                writer.submit(() -> {
                    boolean applied = false;
                    try {
                        TvDatabase db = dbSupplier.get();
                        if (evidence.verified()) {
                            String json = "{\"marker\":\"" + marker + "\",\"beforeSha256\":\"" + evidence.beforeSha256()
                                    + "\",\"afterSha256\":\"" + evidence.afterSha256() + "\"}";
                            applied = db.execute("UPDATE tv_furniture_ops SET state='CONSUME_CONFIRMED', "
                                    + "consume_save_state='CONFIRMED', consume_evidence_json=?, "
                                    + "row_version=row_version+1, updated_at_ms=? WHERE op_id=? AND state='CONSUME_INTENT'",
                                    json, System.currentTimeMillis(), ctx.opId) == 1;
                        } else {
                            // Write-once before_marker_state is never rewritten here:
                            // state + save-state only (trigger would abort otherwise).
                            applied = db.execute("UPDATE tv_furniture_ops SET state='CONSUME_UNCONFIRMED', "
                                    + "consume_save_state='UNCONFIRMED', "
                                    + "row_version=row_version+1, updated_at_ms=? WHERE op_id=? AND state='CONSUME_INTENT'",
                                    System.currentTimeMillis(), ctx.opId) == 1;
                        }
                    } catch (Exception e) {
                        applied = false;
                    }
                    boolean verified = evidence.verified();
                    boolean dbApplied = applied;
                    runOnMain(() -> {
                        if (!verified) {
                            // Release local fence B only after the DB transition is confirmed.
                            if (dbApplied) {
                                clearLive(player.getUniqueId(), ctx.opId);
                            }
                            return;
                        }
                        if (!dbApplied) {
                            // DB outcome unknown: keep fence/locks (no release, no activation).
                            return;
                        }
                        activateAndSpawn(player, ctx);
                    });
                    return null;
                });
            });
            return;
            });
        } catch (RejectedExecutionException e) {
            markConsumeUnconfirmed(player, ctx.opId);
        }
    }

    private void activateAndSpawn(Player player, PlaceContext ctx) {
        writer.submit(() -> {
            // Writer-head drain re-check (design 3.2 transition table): once DRAINING (or
            // mutations paused) begins, a CONSUME_CONFIRMED/ACTIVATED placement must not
            // register an installation or spawn entities; it isolates in place instead.
            if (gate.lifecycleState() != dev.fugu.tv.config.LifecycleState.RUNNING
                    || gate.mutationsPaused()) {
                boolean confirmed = false;
                try {
                    TvDatabase db = dbSupplier.get();
                    long now = System.currentTimeMillis();
                    db.inTransaction(() -> {
                        db.execute("UPDATE tv_furniture_ops SET state='CONFLICT_ISOLATED', "
                                + "conflict_detail_json='DRAINING_BEFORE_SPAWN', row_version=row_version+1, "
                                + "updated_at_ms=? WHERE op_id=? AND state='CONSUME_CONFIRMED'",
                                now, ctx.opId);
                        db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, "
                                + "updated_at_ms=? WHERE tv_id=?", now, ctx.tvId);
                        return null;
                    });
                    List<Map<String, Object>> rows = db.query(
                            "SELECT state FROM tv_furniture_ops WHERE op_id=?", ctx.opId);
                    confirmed = !rows.isEmpty()
                            && "CONFLICT_ISOLATED".equals(String.valueOf(rows.get(0).get("state")));
                } catch (Exception ignored) {
                    confirmed = false;
                }
                boolean releaseFence = confirmed;
                runOnMain(() -> {
                    if (releaseFence) {
                        markActiveInstallationState(ctx.tvId, "ISOLATED");
                        clearLive(player.getUniqueId(), ctx.opId);
                    }
                });
                return null;
            }
            boolean applied = false;
            boolean fenceAOk = false;
            try {
                TvDatabase db = dbSupplier.get();
                fenceAOk = !db.hasIsolatedFence(player.getUniqueId().toString(), bootInstanceId);
                long now = System.currentTimeMillis();
                // Single writer transaction: CONSUME_CONFIRMED -> ACTIVATED + installation INSERT.
                applied = db.inTransaction(() -> {
                    int updated = db.execute("UPDATE tv_furniture_ops SET state='ACTIVATED', row_version=row_version+1, "
                            + "updated_at_ms=? WHERE op_id=? AND state='CONSUME_CONFIRMED'",
                            now, ctx.opId);
                    if (updated != 1) {
                        throw new java.sql.SQLException("activate CAS missed");
                    }
                    db.execute("INSERT INTO tv_installations(tv_id, source_place_op_id, placement_token, "
                            + "origin_channel, size_type, mount_type, owner_uuid, owner_name, world, world_uuid, "
                            + "installation_generation, state, row_version, x, y, z, facing, permission_mode, "
                            + "play_state, created_at_ms, updated_at_ms) VALUES(?,?,?,?,?,?,?,?,?,?,1,'ACTIVE',1,"
                            + "?,?,?,?, 'OWNER_ONLY','IDLE',?,?)",
                            ctx.tvId, ctx.opId, ctx.placementToken, ctx.originChannel, ctx.spec.sizeType().name(),
                            ctx.mount.name(), player.getUniqueId().toString(), player.getName(),
                            player.getWorld().getName(), player.getWorld().getUID().toString(),
                            ctx.origin.x(), ctx.origin.y(), ctx.origin.z(), ctx.facing.name(), now, now);
                    return true;
                });
            } catch (Exception e) {
                applied = false;
            }
            boolean ok = applied;
            boolean fenceOk = fenceAOk;
            runOnMain(() -> {
                if (!ok) {
                    // Activation DB outcome unknown: keep fence B (no release).
                    plugin.getLogger().warning("TV activation unknown outcome op=" + ctx.opId);
                    return;
                }
                // Final main-thread re-authorization immediately before spawning (fresh, never reused).
                TvProtectionAuthSnapshot.CaptureResult auth = protection == null ? null
                        : protection.capture(player, player.getWorld().getBlockAt(
                                ctx.origin.x(), ctx.origin.y(), ctx.origin.z()));
                boolean spaceOk = true;
                try {
                    for (TvFurnitureGeometry.BlockPos p : TvFurnitureGeometry.footprint(
                            ctx.origin, ctx.facing, ctx.spec.sizeType(), ctx.mount)) {
                        if (!player.getWorld().getBlockAt(p.x(), p.y(), p.z()).isEmpty()) {
                            spaceOk = false;
                            break;
                        }
                    }
                    if (spaceOk) {
                        for (TvFurnitureGeometry.BlockPos p : TvFurnitureGeometry.supportBlocks(
                                ctx.origin, ctx.facing, ctx.spec.sizeType(), ctx.mount)) {
                            if (player.getWorld().getBlockAt(p.x(), p.y(), p.z()).isEmpty()) {
                                spaceOk = false;
                                break;
                            }
                        }
                    }
                } catch (RuntimeException e) {
                    spaceOk = false;
                }
                boolean finalOk = player.isOnline() && !player.isDead()
                        && gate.lifecycleState() == dev.fugu.tv.config.LifecycleState.RUNNING
                        && !gate.mutationsPaused()
                        && fenceOk
                        && (ctx.connectionId == null
                                || ctx.connectionId.equals(connectionByPlayer.get(player.getUniqueId())))
                        && (ctx.worldUuid == null || ctx.worldUuid.equals(player.getWorld().getUID()))
                        && protectionFreshAndMatching(auth, ctx.authSnapshot, nowMonoMs())
                        && spaceOk
                        && !isFenceBOp(player.getUniqueId(), ctx.opId);
                Set<String> partials = Set.of();
                if (finalOk) {
                    try {
                        partials = spawnTvEntities(player.getWorld(), ctx.spec, ctx.mount, ctx.facing, ctx.origin,
                                ctx.tvId, ctx.generation, ctx.placementToken);
                        finalOk = !partials.isEmpty();
                    } catch (RuntimeException e) {
                        finalOk = false;
                    }
                }
                boolean spawned = finalOk;
                writer.submit(() -> {
                    boolean confirmed = false;
                    try {
                        TvDatabase db = dbSupplier.get();
                        long now = System.currentTimeMillis();
                        db.inTransaction(() -> {
                            if (spawned) {
                                db.execute("UPDATE tv_furniture_ops SET state='COMPLETED', "
                                        + "confirmed_terminal_state='COMPLETED', row_version=row_version+1, "
                                        + "updated_at_ms=? WHERE op_id=? AND state='ACTIVATED'", now, ctx.opId);
                            } else {
                                db.execute("UPDATE tv_furniture_ops SET state='CONFLICT_ISOLATED', "
                                        + "conflict_detail_json='FINAL_REAUTH_OR_SPAWN_FAILED', row_version=row_version+1, "
                                        + "updated_at_ms=? WHERE op_id=?", now, ctx.opId);
                                db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, "
                                        + "updated_at_ms=? WHERE tv_id=?", now, ctx.tvId);
                            }
                            return null;
                        });
                        confirmed = true;
                    } catch (Exception ignored) {
                        // CAS unknown: keep fence/locks, reconcile by read-only query only.
                    }
                    boolean commitConfirmed = confirmed;
                    runOnMain(() -> {
                        if (!commitConfirmed) {
                            return;
                        }
                        clearLive(player.getUniqueId(), ctx.opId);
                        if (spawned) {
                            upsertActiveInstallation(new ActiveTv(ctx.tvId, player.getUniqueId().toString(),
                                    ctx.worldUuid, ctx.origin, ctx.spec.sizeType(), ctx.mount, ctx.facing,
                                    ctx.generation, ctx.placementToken, "ACTIVE"));
                        } else {
                            markActiveInstallationState(ctx.tvId, "ISOLATED");
                        }
                    });
                    return null;
                });
                if (!spawned) {
                    runOnMain(() -> removeTrackedEntitiesStrict(ctx.tvId, ctx.generation, ctx.placementToken));
                }
            });
            return null;
        });
    }

    private void isolatePlaceUnknown(Player player, PlaceContext ctx, String reason) {
        // State + save-state only (before_marker_state untouched); fence B is
        // released inside markConsumeUnconfirmed only after DB confirmation.
        markConsumeUnconfirmed(player, ctx.opId);
    }

    /** Spawns setPersistent(false) ItemDisplay parts carrying the exact PDC 4-tuple. */
    public Set<String> spawnTvEntities(World world, TvFurnitureSpec spec, TvMountType mount, TvFacing facing,
            TvFurnitureGeometry.BlockPos origin, String tvId, long generation, String placementToken) {
        Set<String> spawned = new HashSet<>();
        List<UUID> ids = new ArrayList<>();
        try {
            for (TvFurnitureGeometry.PartSpec part : TvFurnitureGeometry.parts(spec.sizeType(), mount)) {
                TvFurnitureGeometry.Vec3 local = TvFurnitureGeometry.localToWorld(origin, facing,
                        part.right(), part.up(), part.normal());
                Location loc = new Location(world, local.x(), local.y(), local.z(),
                        TvFurnitureGeometry.itemDisplayYawDegrees(facing), 0.0f);
                org.bukkit.inventory.ItemStack displayStack = new org.bukkit.inventory.ItemStack(Material.POLISHED_BLACKSTONE_SLAB, 1);
                ItemMeta meta = displayStack.getItemMeta();
                if (meta != null) {
                    meta.setItemModel(NamespacedKey.fromString(part.partId()));
                    displayStack.setItemMeta(meta);
                }
                ItemDisplay entity = world.spawn(loc, ItemDisplay.class, e -> {
                    e.setPersistent(false);
                    e.setItemStack(displayStack);
                    var pdc = e.getPersistentDataContainer();
                    pdc.set(TvItems.KEY_TV_ID, PersistentDataType.STRING, tvId);
                    pdc.set(TvItems.KEY_INSTALLATION_GENERATION, PersistentDataType.INTEGER, (int) generation);
                    pdc.set(TvItems.KEY_PLACEMENT_TOKEN, PersistentDataType.STRING, placementToken);
                    pdc.set(TvItems.KEY_BOOT_INSTANCE_ID, PersistentDataType.STRING, bootInstanceId);
                });
                ids.add(entity.getUniqueId());
                spawned.add(entity.getUniqueId().toString());
            }
            int expectedParts = TvFurnitureGeometry.parts(spec.sizeType(), mount).size();
            if (spawned.size() != expectedParts) {
                throw new IllegalStateException("partial TV spawn: " + spawned.size() + "/" + expectedParts);
            }
        } catch (RuntimeException e) {
            // Partial generation: remove only entities whose exact PDC 4-tuple matches this TV.
            for (UUID id : ids) {
                Entity entity = Bukkit.getEntity(id);
                if (entity != null && entityMatchesSource(entity, tvId, generation, placementToken)) {
                    entity.remove();
                }
            }
            entitiesByTv.remove(tvId);
            throw e;
        }
        entitiesByTv.put(tvId, ids);
        return spawned;
    }

    /** Exact source-installation PDC 4-tuple match used before pickup entity removal. */
    public static boolean matchesSourcePdcValues(String tvId, long generation, String sourceToken, String bootId,
            String actualTvId, Long actualGeneration, String actualToken, String actualBootId) {
        return java.util.Objects.equals(tvId, actualTvId)
                && generation == (actualGeneration == null ? -1L : actualGeneration)
                && java.util.Objects.equals(sourceToken, actualToken)
                && java.util.Objects.equals(bootId, actualBootId);
    }

    public boolean entityMatchesSource(Entity entity, String tvId, long generation, String sourceToken) {
        if (entity == null) {
            return false;
        }
        var pdc = entity.getPersistentDataContainer();
        String aTv = pdc.get(TvItems.KEY_TV_ID, PersistentDataType.STRING);
        Integer aGen = pdc.get(TvItems.KEY_INSTALLATION_GENERATION, PersistentDataType.INTEGER);
        String aToken = pdc.get(TvItems.KEY_PLACEMENT_TOKEN, PersistentDataType.STRING);
        String aBoot = pdc.get(TvItems.KEY_BOOT_INSTANCE_ID, PersistentDataType.STRING);
        return matchesSourcePdcValues(tvId, generation, sourceToken, bootInstanceId,
                aTv, aGen == null ? null : aGen.longValue(), aToken, aBoot);
    }

    public void removeTrackedEntities(String tvId) {
        List<UUID> ids = entitiesByTv.remove(tvId);
        if (ids == null) {
            return;
        }
        for (UUID id : ids) {
            Entity e = Bukkit.getEntity(id);
            if (e != null && tvId.equals(e.getPersistentDataContainer().get(
                    TvItems.KEY_TV_ID, PersistentDataType.STRING))) {
                e.remove();
            }
        }
    }

    /** Removes tracked entities only on exact PDC 4-tuple match (partial-spawn cleanup). */
    public void removeTrackedEntitiesStrict(String tvId, long generation, String sourceToken) {
        List<UUID> ids = entitiesByTv.remove(tvId);
        if (ids == null) {
            return;
        }
        for (UUID id : ids) {
            Entity e = Bukkit.getEntity(id);
            if (e != null && entityMatchesSource(e, tvId, generation, sourceToken)) {
                e.remove();
            }
        }
    }

    public List<UUID> trackedEntities(String tvId) {
        return List.copyOf(entitiesByTv.getOrDefault(tvId, List.of()));
    }

    // ---------------- pickup ----------------

    public boolean tryPickup(Player actor, String tvId, boolean adminRemove) {
        if (actor == null) {
            return false;
        }
        return startPickup(actor, tvId, adminRemove, false);
    }

    /**
     * Console admin-remove entry for Lane B3-Code ({@code /tv admin remove}):
     * the {@code --no-return} variant is physically sealed in Wave 2A and always
     * refused without any DB write; the return variant runs the same
     * ADMIN_REMOVE_RETURN flow with a CONSOLE actor (actor_uuid NULL) and mails
     * the return item to the owner (recipient = installations.owner_uuid).
     */
    public boolean tryAdminRemoveByConsole(String tvId, boolean noReturn) {
        if (noReturn || tvId == null || tvId.isBlank()) {
            return false;
        }
        if (phaseSupplier.get() != StartupRecoveryPhase.READY_NORMAL) {
            return false;
        }
        if (!gate.canAcceptNewWork(bootInstanceId) || gate.dbClosingOrClosed()
                || gate.lifecycleState() != dev.fugu.tv.config.LifecycleState.RUNNING) {
            return false;
        }
        if (!Bukkit.isPrimaryThread()) {
            runOnMain(() -> startPickup(null, tvId, true, true));
            return true;
        }
        return startPickup(null, tvId, true, true);
    }

    private boolean startPickup(Player actor, String tvId, boolean adminRemove, boolean consoleActor) {
        // ---- pickup start gate head (main thread; nothing is removed before it passes) ----
        if (phaseSupplier.get() != StartupRecoveryPhase.READY_NORMAL || tvId == null || tvId.isBlank()) {
            return false;
        }
        if (!gate.canAcceptNewWork(bootInstanceId) || gate.mutationsPaused() || gate.dbClosingOrClosed()
                || gate.lifecycleState() != dev.fugu.tv.config.LifecycleState.RUNNING) {
            return false;
        }
        UUID actorUuid = consoleActor ? null : actor.getUniqueId();
        String actorUuidStr = actorUuid == null ? null : actorUuid.toString();
        if (!consoleActor) {
            if (actor == null || !actor.isOnline() || actor.isDead()) {
                return false;
            }
            if (isFenceB(actorUuid)) {
                return false;
            }
            if (!adminRemove && !hasFreeNormalSlot(actor)) {
                message(actor, "インベントリに空きがありません");
                return false;
            }
        }
        TvDatabase db = dbSupplier.get();
        if (db == null || db.isReadOnly() || pickupDispatcher == null || adoptedContextSupplier == null) {
            return false;
        }
        // The main-thread start gate above judged only synchronously obtained values
        // (connection id, fence-B presence, free normal slot). Core status and the
        // verify gate are evaluated off-main in the prep task below (tv-core-io),
        // never synchronously on the Paper main thread.
        String pickupOpId = UUID.randomUUID().toString();
        String issuedToken = UUID.randomUUID().toString();
        String connectionId = consoleActor ? null : connectionByPlayer.get(actorUuid);
        UUID actorWorldUuid = null;
        double actorX = 0.0d;
        double actorY = 0.0d;
        double actorZ = 0.0d;
        if (!consoleActor && actor.getLocation() != null && actor.getLocation().getWorld() != null) {
            actorWorldUuid = actor.getLocation().getWorld().getUID();
            actorX = actor.getLocation().getX();
            actorY = actor.getLocation().getY();
            actorZ = actor.getLocation().getZ();
        }
        registerLive(actorUuid, pickupOpId);
        final UUID capturedActorUuid = actorUuid;
        final String capturedActorUuidStr = actorUuidStr;
        final String capturedConnectionId = connectionId;
        final UUID capturedActorWorldUuid = actorWorldUuid;
        final double capturedActorX = actorX;
        final double capturedActorY = actorY;
        final double capturedActorZ = actorZ;
        final String capturedPickupOpId = pickupOpId;
        java.util.function.Consumer<Runnable> submitPrep =
                coreIo != null ? task -> coreIo.submit(task) : task -> writer.submit(task);
        try {
            submitPrep.accept(() -> {
            dev.fugu.contracts.control.ControlContext prepAdopted = null;
            boolean prepVerifyOk = false;
            try {
                prepAdopted = adoptedContextSupplier.get();
                if (pickupAuthSupplier != null) {
                    TvPurchaseService.AuthContext authSnap = pickupAuthSupplier.get();
                    prepVerifyOk = authSnap != null && authSnap.gateValidMain();
                }
            } catch (Throwable ignored) {
                prepAdopted = null;
            }
            final dev.fugu.contracts.control.ControlContext adopted = prepAdopted;
            final boolean capturedVerifyGateOk = prepVerifyOk;
            if (adopted == null) {
                runOnMain(() -> {
                    clearLive(capturedActorUuid, capturedPickupOpId);
                    message(actor, "回収を開始できませんでした");
                });
                return;
            }
            writer.submit(() -> {
            PickupStart start = new PickupStart();
            start.opId = pickupOpId;
            start.tvId = tvId;
            start.consoleActor = consoleActor;
            start.adminRemove = adminRemove;
            start.actorUuidStr = capturedActorUuidStr;
            start.actorIdStr = consoleActor ? "CONSOLE" : actor.getName();
            start.connectionId = capturedConnectionId;
            start.actorWorldUuid = capturedActorWorldUuid;
            start.actorX = capturedActorX;
            start.actorY = capturedActorY;
            start.actorZ = capturedActorZ;
            start.verifyGateOk = capturedVerifyGateOk;
            try {
                List<Map<String, Object>> rows = db.query("SELECT * FROM tv_installations WHERE tv_id=?", tvId);
                if (rows.isEmpty()) {
                    start.ok = false;
                } else {
                    Map<String, Object> inst = rows.get(0);
                    start.installation = inst;
                    String sourcePlace = String.valueOf(inst.get("source_place_op_id"));
                    String sourceToken = String.valueOf(inst.get("placement_token"));
                    long generation = ((Number) inst.get("installation_generation")).longValue();
                    String owner = String.valueOf(inst.get("owner_uuid"));
                    start.sourcePlaceOpId = sourcePlace;
                    start.sourceToken = sourceToken;
                    start.generation = generation;
                    start.ownerUuid = owner;
                    String originChannel = String.valueOf(inst.get("origin_channel"));
                    start.originChannel = originChannel;
                    // Origin/deployment gate: general JAR never destroys VERIFY_ORDER items;
                    // verify JAR requires a fresh valid verify gate (main) + adopted context.
                    boolean originOk = true;
                    if ("VERIFY_ORDER".equals(originChannel)) {
                        if (!verifyCompiledSupplier.getAsBoolean()) {
                            originOk = false;
                        } else if (!start.verifyGateOk) {
                            originOk = false;
                        }
                    }
                    boolean ownerFenceA = db.hasIsolatedFence(owner, bootInstanceId);
                    boolean actorFenceA = capturedActorUuidStr != null
                            && db.hasIsolatedFence(capturedActorUuidStr, bootInstanceId);
                    boolean ownerLive = db.hasLiveInFlightFence(owner, bootInstanceId, pickupOpId);
                    boolean actorLive = capturedActorUuidStr != null
                            && db.hasLiveInFlightFence(capturedActorUuidStr, bootInstanceId, pickupOpId);
                    start.fenceAOk = !ownerFenceA && !actorFenceA;
                    start.liveFenceBOk = !ownerLive && !actorLive;
                    boolean fencesOk = start.fenceAOk && start.liveFenceBOk;
                    List<Map<String, Object>> sourceRows = db.query(
                            "SELECT * FROM tv_furniture_ops WHERE op_id=? AND op_type='PLACE' AND state='COMPLETED' "
                                    + "AND confirmed_terminal_state='COMPLETED' AND consume_evidence_json IS NOT NULL "
                                    + "AND tv_id=? AND placement_token=? AND installation_generation=?",
                            sourcePlace, tvId, sourceToken, generation);
                    List<Map<String, Object>> lockRows = db.query(
                            "SELECT * FROM tv_spatial_locks WHERE tv_id=? AND op_id=?", tvId, sourcePlace);
                    TvSizeType size = TvSizeType.valueOf(String.valueOf(inst.get("size_type")));
                    TvMountType mount = TvMountType.valueOf(String.valueOf(inst.get("mount_type")));
                    TvFacing facing = TvFacing.valueOf(String.valueOf(inst.get("facing")));
                    TvFurnitureGeometry.BlockPos origin = new TvFurnitureGeometry.BlockPos(
                            ((Number) inst.get("x")).intValue(), ((Number) inst.get("y")).intValue(),
                            ((Number) inst.get("z")).intValue());
                    // Exact cell-lock set equality: every expected OCCUPIED/SUPPORT cell with
                    // the source op_id, and no extra rows.
                    String worldUuidStr = String.valueOf(inst.get("world_uuid"));
                    Set<String> expectedLocks = new HashSet<>();
                    for (TvFurnitureGeometry.BlockPos p : TvFurnitureGeometry.footprint(origin, facing, size, mount)) {
                        expectedLocks.add(worldUuidStr + "|" + p.x() + "|" + p.y() + "|" + p.z()
                                + "|OCCUPIED|" + tvId + "|" + sourcePlace);
                    }
                    for (TvFurnitureGeometry.BlockPos p : TvFurnitureGeometry.supportBlocks(origin, facing, size, mount)) {
                        expectedLocks.add(worldUuidStr + "|" + p.x() + "|" + p.y() + "|" + p.z()
                                + "|SUPPORT|" + tvId + "|" + sourcePlace);
                    }
                    Set<String> actualLocks = new HashSet<>();
                    for (Map<String, Object> lock : lockRows) {
                        actualLocks.add(String.valueOf(lock.get("world_uuid")) + "|"
                                + ((Number) lock.get("x")).intValue() + "|"
                                + ((Number) lock.get("y")).intValue() + "|"
                                + ((Number) lock.get("z")).intValue() + "|"
                                + String.valueOf(lock.get("lock_kind")) + "|"
                                + String.valueOf(lock.get("tv_id")) + "|"
                                + String.valueOf(lock.get("op_id")));
                    }
                    boolean locksOk = expectedLocks.equals(actualLocks);
                    // Distance gate for player (non-admin) pickup: same world, within 12m of origin.
                    boolean distanceOk = true;
                    if (!consoleActor && !adminRemove) {
                        double dx = capturedActorX - (origin.x() + 0.5d);
                        double dy = capturedActorY - (origin.y() + 0.5d);
                        double dz = capturedActorZ - (origin.z() + 0.5d);
                        distanceOk = capturedActorWorldUuid != null
                                && capturedActorWorldUuid.toString().equals(worldUuidStr)
                                && (dx * dx + dy * dy + dz * dz) <= 144.0d;
                    }
                    boolean actorOk = adminRemove
                            || (capturedActorUuidStr != null && capturedActorUuidStr.equals(owner));
                    if (originOk && fencesOk && distanceOk && !sourceRows.isEmpty() && locksOk && actorOk
                            && "ACTIVE".equals(String.valueOf(inst.get("state")))) {
                        // Phase 1 (writer, read-only validation): capture snapshot for main-thread
                        // return-item construction. Insert happens in phase 2 after the real
                        // return ItemStack (fingerprint/b64/payload) exists.
                        start.sizeType = size;
                        start.mountType = mount;
                        start.facing = facing;
                        start.origin = origin;
                        start.instVer = ((Number) inst.get("row_version")).longValue();
                        start.ok = true;
                    }
                }
            } catch (Exception e) {
                start.ok = false;
                start.unknown = true;
            }
            boolean ok = start.ok;
            boolean unknown = start.unknown;
            runOnMain(() -> {
                if (!ok) {
                    if (!unknown) {
                        clearLive(capturedActorUuid, pickupOpId);
                    }
                    message(actor, "回収を開始できませんでした");
                    return;
                }
                // Build the real return item on the main thread, then phase-2 writer insert.
                org.bukkit.inventory.ItemStack returnStack = items.create(
                        start.sizeType.spec(), issuedToken);
                start.returnB64 = Base64.getEncoder().encodeToString(returnStack.serializeAsBytes());
                start.fingerprint = TvItems.fingerprint(returnStack);
                start.payloadJson = "{\"id\":\"" + start.sizeType.skuId() + "\",\"count\":1,"
                        + "\"item_b64\":\"" + start.returnB64 + "\"}";
                if (!TvPurchaseService.preverifyPayload(start.payloadJson, start.sizeType.spec(), issuedToken)) {
                    clearLive(capturedActorUuid, pickupOpId);
                    message(actor, "返却品の検証に失敗しました");
                    return;
                }
                start.deliveryIdem = UUID.randomUUID().toString();
                writer.submit(() -> {
                    boolean inserted = false;
                    try {
                        TvDatabase db2 = dbSupplier.get();
                        start.fenceAOk = !db2.hasIsolatedFence(start.ownerUuid, bootInstanceId)
                                && (capturedActorUuidStr == null
                                        || !db2.hasIsolatedFence(capturedActorUuidStr, bootInstanceId));
                        start.liveFenceBOk = !db2.hasLiveInFlightFence(start.ownerUuid, bootInstanceId, pickupOpId)
                                && (capturedActorUuidStr == null
                                        || !db2.hasLiveInFlightFence(capturedActorUuidStr, bootInstanceId, pickupOpId));
                        if (start.fenceAOk && start.liveFenceBOk) {
                            long now = System.currentTimeMillis();
                            Map<String, Object> inst = start.installation;
                            // Single writer transaction: pickup op INSERT + installation ACTIVE->REMOVING CAS.
                            db2.inTransaction(() -> {
                                long fenceSeq = db2.nextFenceSeq();
                                start.fenceSeq = fenceSeq;
                                db2.execute("INSERT INTO tv_furniture_ops(op_id, tv_id, op_type, origin_channel, "
                                        + "process_boot_id, fence_seq, actor_type, actor_id, actor_uuid, owner_uuid, "
                                        + "source_place_op_id, source_placement_token, issued_token, item_fingerprint, "
                                        + "reserved_deployment_id, reserved_control_epoch, cas_delivery_reservations, "
                                        + "delivery_attempt_state, size_type, mount_type, world, world_uuid, "
                                        + "installation_generation, x, y, z, facing, before_state, return_recipient_uuid, "
                                        + "return_item_b64, return_payload_json, return_currency_id, return_amount_minor, "
                                        + "delivery_type, delivery_idem_key, state, row_version, created_at_ms, updated_at_ms) "
                                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,0,'NONE',?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,"
                                        + "'INTENT_RECORDED',1,?,?)",
                                        pickupOpId, tvId, adminRemove ? "ADMIN_REMOVE_RETURN" : "PICKUP",
                                        String.valueOf(inst.get("origin_channel")), bootInstanceId, fenceSeq,
                                        consoleActor ? "CONSOLE" : "PLAYER", start.actorIdStr, capturedActorUuidStr,
                                        start.ownerUuid,
                                        start.sourcePlaceOpId, start.sourceToken, issuedToken, start.fingerprint,
                                        adopted.deploymentId().value(), adopted.controlEpoch(),
                                        start.sizeType.name(), start.mountType.name(),
                                        String.valueOf(inst.get("world")), String.valueOf(inst.get("world_uuid")),
                                        start.generation, start.origin.x(), start.origin.y(), start.origin.z(),
                                        start.facing.name(), "ACTIVE", start.ownerUuid,
                                        start.returnB64, start.payloadJson,
                                        "fugu_coin", 0L, "item", start.deliveryIdem, now, now);
                                int updated = db2.execute("UPDATE tv_installations SET state='REMOVING', "
                                        + "row_version=row_version+1, updated_at_ms=? WHERE tv_id=? AND state='ACTIVE' "
                                        + "AND row_version=?", now, tvId, start.instVer);
                                if (updated != 1) {
                                    throw new java.sql.SQLException("pickup start CAS missed");
                                }
                                return null;
                            });
                            inserted = true;
                        }
                    } catch (Exception e) {
                        inserted = false;
                    }
                    boolean done = inserted;
                    runOnMain(() -> {
                        if (!done) {
                            clearLive(capturedActorUuid, pickupOpId);
                            message(actor, "回収を開始できませんでした");
                            return;
                        }
                        markActiveInstallationState(tvId, "REMOVING");
                        finalizePickupRemoval(actor, start);
                    });
                    return null;
                });
            });
            return null;
            });
            });
        } catch (RejectedExecutionException e) {
            clearLive(capturedActorUuid, capturedPickupOpId);
        }
        return true;
    }

    // Mutable holder crossing writer -> main for one pickup start.
    private static final class PickupStart {
        boolean ok;
        boolean unknown;
        boolean consoleActor;
        boolean adminRemove;
        boolean verifyGateOk;
        boolean fenceAOk;
        boolean liveFenceBOk;
        String opId;
        String tvId;
        String sourcePlaceOpId;
        String sourceToken;
        String ownerUuid;
        String originChannel;
        String actorUuidStr;
        String actorIdStr;
        String connectionId;
        UUID actorWorldUuid;
        double actorX;
        double actorY;
        double actorZ;
        long generation;
        long fenceSeq;
        String payloadJson;
        String returnB64;
        String fingerprint;
        String deliveryIdem;
        TvSizeType sizeType;
        TvMountType mountType;
        TvFacing facing;
        TvFurnitureGeometry.BlockPos origin;
        long instVer;
        Map<String, Object> installation;
    }

    /**
     * Design 3.2 drain terminal for a not-yet-dispatched pickup: no entity removal
     * and no Core reservation/send; the op isolates as DELIVERY_NOT_SENT_ISOLATED
     * (delivery_attempt_state stays NONE, cas stays 0) with its installation ISOLATED.
     * The gate registration is released only after the isolated state is read back.
     */
    private void isolatePickupNotSent(PickupStart start, UUID actorUuid, String detail) {
        writer.submit(() -> {
            boolean confirmed = false;
            try {
                TvDatabase db = dbSupplier.get();
                db.inTransaction(() -> {
                    db.execute("UPDATE tv_furniture_ops SET state='DELIVERY_NOT_SENT_ISOLATED', "
                            + "conflict_detail_json=?, row_version=row_version+1, updated_at_ms=? "
                            + "WHERE op_id=? AND state IN ('INTENT_RECORDED','WORLD_UPDATED')",
                            detail, System.currentTimeMillis(), start.opId);
                    db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, "
                            + "updated_at_ms=? WHERE tv_id=? AND state='REMOVING'",
                            System.currentTimeMillis(), start.tvId);
                    return null;
                });
                List<Map<String, Object>> rows = db.query(
                        "SELECT state FROM tv_furniture_ops WHERE op_id=?", start.opId);
                confirmed = !rows.isEmpty()
                        && "DELIVERY_NOT_SENT_ISOLATED".equals(String.valueOf(rows.get(0).get("state")));
            } catch (Exception ignored) {
                confirmed = false;
            }
            boolean releaseFence = confirmed;
            runOnMain(() -> {
                if (releaseFence) {
                    markActiveInstallationState(start.tvId, "ISOLATED");
                    clearLive(actorUuid, start.opId);
                }
            });
            return null;
        });
    }

    private void finalizePickupRemoval(Player actor, PickupStart start) {
        boolean console = start.consoleActor;
        UUID actorUuid = start.actorUuidStr == null ? null : UUID.fromString(start.actorUuidStr);
        // Final re-authorization immediately before entity removal (shared checks with placement).
        TvProtectionAuthSnapshot.CaptureResult auth = null;
        if (!console && actor != null) {
            Block originBlock = actor.getWorld().getBlockAt(start.origin.x(), start.origin.y(), start.origin.z());
            auth = protection == null ? null : protection.capture(actor, originBlock);
        }
        boolean playerOk = console || (actor != null && actor.isOnline() && !actor.isDead());
        boolean spaceOk = console || start.adminRemove || (actor != null && hasFreeNormalSlot(actor));
        boolean connectionOk = console || start.connectionId == null
                || (actor != null && start.connectionId.equals(connectionByPlayer.get(actor.getUniqueId())));
        boolean authOk = console
                ? gate.canAcceptNewWork(bootInstanceId)
                        && gate.lifecycleState() == dev.fugu.tv.config.LifecycleState.RUNNING
                : protectionFreshAndMatching(auth, null, nowMonoMs());
        boolean fenceOk = start.fenceAOk && start.liveFenceBOk;
        // Drain re-check immediately before entity removal: DRAINING/paused must not
        // remove entities or dispatch mail (3.2 table: DELIVERY_NOT_SENT_ISOLATED).
        boolean gateRunning = gate.lifecycleState() == dev.fugu.tv.config.LifecycleState.RUNNING
                && !gate.mutationsPaused();
        if (!gateRunning) {
            isolatePickupNotSent(start, actorUuid, "DRAINING_BEFORE_REMOVAL");
            return;
        }
        List<UUID> matched = new ArrayList<>();
        for (UUID id : trackedEntities(start.tvId)) {
            Entity e = Bukkit.getEntity(id);
            if (e != null && entityMatchesSource(e, start.tvId, start.generation, start.sourceToken)) {
                matched.add(id);
            }
        }
        if (!playerOk || !spaceOk || !connectionOk || !authOk || !fenceOk || matched.isEmpty()) {
            writer.submit(() -> {
                boolean confirmed = false;
                try {
                    TvDatabase db = dbSupplier.get();
                    db.inTransaction(() -> {
                        db.execute("UPDATE tv_furniture_ops SET state='CONFLICT_ISOLATED', "
                                + "conflict_detail_json='PICKUP_FINAL_REAUTH_FAILED', row_version=row_version+1, "
                                + "updated_at_ms=? WHERE op_id=?", System.currentTimeMillis(), start.opId);
                        db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, "
                                + "updated_at_ms=? WHERE tv_id=?", System.currentTimeMillis(), start.tvId);
                        return null;
                    });
                    confirmed = true;
                } catch (Exception ignored) {}
                boolean releaseFence = confirmed;
                runOnMain(() -> {
                    if (releaseFence) {
                        markActiveInstallationState(start.tvId, "ISOLATED");
                        clearLive(actorUuid, start.opId);
                    }
                });
                return null;
            });
            return;
        }
        for (UUID id : matched) {
            Entity e = Bukkit.getEntity(id);
            if (e != null) {
                e.remove();
            }
        }
        entitiesByTv.remove(start.tvId);
        writer.submit(() -> {
            boolean applied = false;
            try {
                TvDatabase db = dbSupplier.get();
                applied = db.execute("UPDATE tv_furniture_ops SET state='WORLD_UPDATED', "
                        + "row_version=row_version+1, updated_at_ms=? WHERE op_id=? AND state='INTENT_RECORDED'",
                        System.currentTimeMillis(), start.opId) == 1;
            } catch (Exception e) {
                applied = false;
            }
            boolean ok = applied;
            runOnMain(() -> {
                if (!ok) {
                    // DB outcome unknown: keep fence B (no release, no dispatch).
                    plugin.getLogger().warning("TV pickup WORLD_UPDATED unknown outcome op=" + start.opId);
                    return;
                }
                // Drain re-check before dispatch: WORLD_UPDATED but not yet reserved
                // isolates as DELIVERY_NOT_SENT_ISOLATED with no Core send (3.2 table).
                if (gate.lifecycleState() != dev.fugu.tv.config.LifecycleState.RUNNING
                        || gate.mutationsPaused()) {
                    isolatePickupNotSent(start, actorUuid, "DRAINING_BEFORE_DISPATCH");
                    return;
                }
                // Spatial locks + REMOVING installation stay registered until the return COMPLETED commit.
                if (coreIo != null) {
                    try {
                        coreIo.submit(() -> {
                            TvPurchaseService.PurchaseOutcome outcome = pickupDispatcher.apply(start.opId);
                            runOnMain(() -> {
                                if (outcome != null && "COMPLETED".equals(outcome.state())) {
                                    index.unregister(start.tvId);
                                    removeActiveInstallation(start.tvId);
                                } else {
                                    markActiveInstallationState(start.tvId, "ISOLATED");
                                }
                                clearLive(actorUuid, start.opId);
                            });
                            return;
                        });
                    } catch (RejectedExecutionException e) {
                        // Dispatch never submitted: the op stays WORLD_UPDATED (non-terminal),
                        // so fence B and the DispatchGate registration are kept (startup
                        // reconciliation isolates it); never released without a terminal.
                        plugin.getLogger().warning("TV pickup dispatch rejected op=" + start.opId);
                    }
                } else {
                    // No core-io executor: dispatch cannot happen, keep fence/registration.
                    plugin.getLogger().warning("TV pickup dispatch unavailable op=" + start.opId);
                }
            });
            return null;
        });
    }

    public boolean hasFreeNormalSlot(Player player) {
        org.bukkit.inventory.ItemStack[] storage = player.getInventory().getStorageContents();
        for (org.bukkit.inventory.ItemStack s : storage) {
            if (s == null || s.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    // ---------------- cursor rescue ----------------

    public boolean rescueCursorItem(Player player) {
        if (player == null) {
            return false;
        }
        org.bukkit.inventory.ItemStack cursor = player.getItemOnCursor();
        if (!TvItems.isAnyTvItem(cursor)) {
            return false;
        }
        org.bukkit.inventory.ItemStack rescued = cursor.clone();
        player.setItemOnCursor(null);
        var leftover = player.getInventory().addItem(rescued.clone());
        if (leftover.isEmpty()) {
            return true;
        }
        // Full: swap one non-TV normal item out and drop only that non-TV item.
        for (int i = 0; i < player.getInventory().getStorageContents().length; i++) {
            org.bukkit.inventory.ItemStack slotItem = player.getInventory().getItem(i);
            if (slotItem != null && !slotItem.isEmpty() && !TvItems.isAnyTvItem(slotItem)) {
                player.getInventory().setItem(i, rescued);
                player.getWorld().dropItemNaturally(player.getLocation(), slotItem.clone());
                return true;
            }
        }
        // No swappable non-TV slot: keep the TV item on the cursor rather than dropping it.
        player.setItemOnCursor(rescued);
        return false;
    }

    // ---------------- barrier events ----------------

    private boolean containsTv(Collection<org.bukkit.inventory.ItemStack> stacks) {
        if (stacks == null) {
            return false;
        }
        for (org.bukkit.inventory.ItemStack s : stacks) {
            if (TvItems.isAnyTvItem(s)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsTv(org.bukkit.inventory.ItemStack[] stacks) {
        if (stacks == null) {
            return false;
        }
        for (org.bukkit.inventory.ItemStack s : stacks) {
            if (TvItems.isAnyTvItem(s)) {
                return true;
            }
        }
        return false;
    }

    private boolean bundleCombo(Object... stacks) {
        boolean bundle = false;
        boolean tv = false;
        for (Object o : stacks) {
            if (o instanceof Collection<?> col) {
                for (Object item : col) {
                    if (item instanceof org.bukkit.inventory.ItemStack s) {
                        bundle |= TvItems.isBundle(s);
                        tv |= TvItems.isAnyTvItem(s);
                    }
                }
            } else if (o instanceof org.bukkit.inventory.ItemStack s) {
                bundle |= TvItems.isBundle(s);
                tv |= TvItems.isAnyTvItem(s);
            }
        }
        return bundle && tv;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (TvItems.isAnyTvItem(event.getItemInHand()) || isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBlockMultiPlace(BlockMultiPlaceEvent event) {
        if (TvItems.isAnyTvItem(event.getItemInHand())) {
            event.setCancelled(true);
            return;
        }
        for (org.bukkit.block.BlockState state : event.getReplacedBlockStates()) {
            if (isProtectedBlock(state.getBlock())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    private boolean isProtectedBlock(Block block) {
        if (block == null) {
            return false;
        }
        TvPluginConfig cfg = configSupplier.get();
        boolean targetWorld = cfg != null && cfg.worldProtectionPolicies().containsKey(block.getWorld().getName());
        if (phaseSupplier.get() == StartupRecoveryPhase.BOOTING_LOCKED && targetWorld) {
            return true;
        }
        TvSpatialLockIndex.CellKey occ = TvSpatialLockIndex.CellKey.occupied(
                block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        TvSpatialLockIndex.CellKey sup = TvSpatialLockIndex.CellKey.support(
                block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        return index.isProtected(occ) || pending.isBlocked(occ) || pending.isBlocked(sup);
    }

    private void cancelIfProtected(org.bukkit.event.Cancellable event, Block block) {
        if (isProtectedBlock(block)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        cancelIfProtected(event, event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        cancelIfProtected(event, event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        cancelIfProtected(event, event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        cancelIfProtected(event, event.getBlock());
        cancelIfProtected(event, event.getToBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPhysics(BlockPhysicsEvent event) {
        cancelIfProtected(event, event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        cancelIfProtected(event, event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
            return;
        }
        if (event.getBlocks().stream().anyMatch(this::isProtectedBlock)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
            return;
        }
        if (event.getBlocks().stream().anyMatch(this::isProtectedBlock)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::isProtectedBlock);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::isProtectedBlock);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBucketEmpty(org.bukkit.event.player.PlayerBucketEmptyEvent event) {
        cancelIfProtected(event, event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBucketFill(org.bukkit.event.player.PlayerBucketFillEvent event) {
        cancelIfProtected(event, event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        if (containsTv(event.getInventory().getMatrix()) || TvItems.isAnyTvItem(event.getInventory().getResult())) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        if (containsTv(event.getInventory().getContents())) {
            event.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareSmithing(PrepareSmithingEvent event) {
        if (containsTv(event.getInventory().getContents())) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareGrindstone(PrepareGrindstoneEvent event) {
        if (containsTv(event.getInventory().getContents())) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCraftItem(CraftItemEvent event) {
        if (containsTv(event.getInventory().getMatrix()) || TvItems.isAnyTvItem(event.getRecipe().getResult())
                || TvItems.isAnyTvItem(event.getCurrentItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSmithItem(SmithItemEvent event) {
        if (containsTv(event.getInventory().getContents()) || TvItems.isAnyTvItem(event.getCurrentItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        org.bukkit.inventory.ItemStack current = event.getCurrentItem();
        org.bukkit.inventory.ItemStack cursor = event.getCursor();
        org.bukkit.inventory.ItemStack hotbar = null;
        if (event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() >= 0 && event.getHotbarButton() < 9) {
            hotbar = player.getInventory().getItem(event.getHotbarButton());
        }
        org.bukkit.inventory.ItemStack offhand = event.getClick() == ClickType.SWAP_OFFHAND
                ? player.getInventory().getItemInOffHand() : null;
        boolean anyTv = TvItems.isAnyTvItem(current) || TvItems.isAnyTvItem(cursor)
                || TvItems.isAnyTvItem(hotbar) || TvItems.isAnyTvItem(offhand);
        boolean combo = TvBarrierPolicy.isBundleAction(event.getAction())
                || bundleCombo(current, cursor, hotbar, offhand)
                || (isBundleTagged(current) && anyTv) || (isBundleTagged(cursor) && anyTv);
        Inventory top = event.getView().getTopInventory();
        boolean externalTop = top.getType() != InventoryType.CRAFTING && top.getType() != InventoryType.PLAYER;
        boolean inTopCrafting = event.getClickedInventory() == top && top.getType() == InventoryType.CRAFTING;
        boolean drop = event.getClick() == ClickType.DROP || event.getClick() == ClickType.CONTROL_DROP
                || event.getClick() == ClickType.WINDOW_BORDER_LEFT || event.getClick() == ClickType.WINDOW_BORDER_RIGHT
                || event.getAction() == InventoryAction.DROP_ALL_CURSOR || event.getAction() == InventoryAction.DROP_ONE_CURSOR
                || event.getAction() == InventoryAction.DROP_ALL_SLOT || event.getAction() == InventoryAction.DROP_ONE_SLOT;
        if (TvBarrierPolicy.clickShouldCancel(isFenceB(player.getUniqueId()), externalTop, anyTv, combo, inTopCrafting, drop)) {
            event.setCancelled(true);
        }
    }

    private boolean isBundleTagged(org.bukkit.inventory.ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        try {
            return Tag.ITEMS_BUNDLES.isTagged(stack.getType());
        } catch (Throwable e) {
            return TvItems.isBundle(stack);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        boolean anyTv = TvItems.isAnyTvItem(event.getOldCursor()) || TvItems.isAnyTvItem(event.getCursor())
                || containsTv(event.getNewItems().values());
        boolean combo = bundleCombo(event.getOldCursor(), event.getCursor(), event.getNewItems().values());
        Inventory top = event.getView().getTopInventory();
        boolean externalTop = top.getType() != InventoryType.CRAFTING && top.getType() != InventoryType.PLAYER;
        boolean touchesTop = event.getRawSlots().stream().anyMatch(s -> s < top.getSize());
        if (TvBarrierPolicy.dragShouldCancel(isFenceB(player.getUniqueId()), externalTop, anyTv, combo,
                touchesTop && !externalTop)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSwapHand(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        if (isFenceB(player.getUniqueId())
                || TvItems.isAnyTvItem(player.getInventory().getItemInMainHand())
                || TvItems.isAnyTvItem(player.getInventory().getItemInOffHand())) {
            // Freeze only when a TV item / fence-B operation is involved (plain swaps stay legal).
            if (isFenceB(player.getUniqueId()) || TvItems.isAnyTvItem(event.getOffHandItem())
                    || TvItems.isAnyTvItem(event.getMainHandItem())) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRecipeBookClick(PlayerRecipeBookClickEvent event) {
        Player player = event.getPlayer();
        boolean possesses = containsTv(player.getInventory().getStorageContents())
                || TvItems.isAnyTvItem(player.getItemOnCursor());
        if (TvBarrierPolicy.recipeBookShouldCancel(isFenceB(player.getUniqueId()), possesses)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player player) {
            rescueCursorItem(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryMove(InventoryMoveItemEvent event) {
        if (TvItems.isAnyTvItem(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryPickup(InventoryPickupItemEvent event) {
        if (TvItems.isAnyTvItem(event.getItem().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBlockDispense(BlockDispenseEvent event) {
        if (TvItems.isAnyTvItem(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBlockDispenseArmor(BlockDispenseArmorEvent event) {
        if (TvItems.isAnyTvItem(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onFurnaceSmelt(FurnaceSmeltEvent event) {
        if (TvItems.isAnyTvItem(event.getSource()) || TvItems.isAnyTvItem(event.getResult())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onFurnaceBurn(FurnaceBurnEvent event) {
        if (TvItems.isAnyTvItem(event.getFuel())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCrafterCraft(CrafterCraftEvent event) {
        if (TvItems.isAnyTvItem(event.getResult())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBlockCook(BlockCookEvent event) {
        if (TvItems.isAnyTvItem(event.getSource()) || TvItems.isAnyTvItem(event.getResult())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBrew(BrewEvent event) {
        BrewerInventory contents = event.getContents();
        boolean tv = contents != null && containsTv(contents.getContents());
        if (tv) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onItemConsume(PlayerItemConsumeEvent event) {
        if (TvItems.isAnyTvItem(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDropItem(org.bukkit.event.player.PlayerDropItemEvent event) {
        if (TvItems.isAnyTvItem(event.getItemDrop().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onEntityPickup(EntityPickupItemEvent event) {
        if (TvItems.isAnyTvItem(event.getItem().getItemStack())) {
            event.setCancelled(true);
            return;
        }
        if (event.getEntity() instanceof Player player
                && TvBarrierPolicy.groundPickupShouldCancel(TvItems.isAnyTvItem(player.getItemOnCursor()),
                        hasFreeNormalSlot(player))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        boolean handTv = TvItems.isAnyTvItem(player.getInventory().getItemInMainHand());
        boolean offTv = TvItems.isAnyTvItem(player.getInventory().getItemInOffHand());
        if (TvBarrierPolicy.entityHandoffShouldCancel(isFenceB(player.getUniqueId()), handTv, offTv, false)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteractAtEntity(PlayerInteractAtEntityEvent event) {
        Player player = event.getPlayer();
        boolean handTv = TvItems.isAnyTvItem(player.getInventory().getItemInMainHand());
        boolean offTv = TvItems.isAnyTvItem(player.getInventory().getItemInOffHand());
        if (TvBarrierPolicy.entityHandoffShouldCancel(isFenceB(player.getUniqueId()), handTv, offTv, false)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        if (TvItems.isAnyTvItem(event.getPlayerItem()) || TvItems.isAnyTvItem(event.getArmorStandItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onItemFrameChange(PlayerItemFrameChangeEvent event) {
        if (TvItems.isAnyTvItem(event.getItemStack())) {
            event.setCancelled(true);
        }
    }

    // ---------------- connection / death / move / chunk ----------------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        connectionByPlayer.put(event.getPlayer().getUniqueId(), UUID.randomUUID().toString());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuitCursor(PlayerQuitEvent event) {
        rescueCursorItem(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        leaseInvalidator.accept(id);
        connectionByPlayer.remove(id);
        clearWatchTarget(id);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onKick(PlayerKickEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        leaseInvalidator.accept(id);
        connectionByPlayer.remove(id);
        clearWatchTarget(id);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        // Isolated-6-JAR scope only: deaths in this configuration keep TV items via this handler.
        List<org.bukkit.inventory.ItemStack> tvDrops = new ArrayList<>();
        event.getDrops().removeIf(s -> {
            if (TvItems.isAnyTvItem(s)) {
                tvDrops.add(s.clone());
                return true;
            }
            return false;
        });
        org.bukkit.inventory.ItemStack cursor = player.getItemOnCursor();
        boolean cursorTv = TvItems.isAnyTvItem(cursor);
        org.bukkit.inventory.ItemStack cursorClone = cursorTv ? cursor.clone() : null;
        if (cursorClone != null) {
            player.setItemOnCursor(null);
        }
        if (!event.getKeepInventory()) {
            // Both drop-origin and cursor-origin TV items are evacuated via items-to-keep.
            event.getItemsToKeep().addAll(tvDrops);
            if (cursorClone != null) {
                event.getItemsToKeep().add(cursorClone);
            }
        } else {
            // Keep-inventory: inventory TV items stay in the inventory (never re-added,
            // which would duplicate them); only the cursor item is evacuated into a
            // normal slot (full inventory: swap one non-TV slot, drop only that item).
            if (cursorClone != null) {
                var leftover = player.getInventory().addItem(cursorClone);
                for (org.bukkit.inventory.ItemStack left : leftover.values()) {
                    evacuateLeftoverTvItem(player, left);
                }
            }
        }
        leaseInvalidator.accept(player.getUniqueId());
    }

    /** Places a leftover TV item into a normal slot, swapping out one non-TV item if needed. */
    private void evacuateLeftoverTvItem(Player player, org.bukkit.inventory.ItemStack rescued) {
        for (int i = 0; i < player.getInventory().getStorageContents().length; i++) {
            org.bukkit.inventory.ItemStack slotItem = player.getInventory().getItem(i);
            if (slotItem != null && !slotItem.isEmpty() && !TvItems.isAnyTvItem(slotItem)) {
                player.getInventory().setItem(i, rescued);
                player.getWorld().dropItemNaturally(player.getLocation(), slotItem.clone());
                return;
            }
        }
        player.setItemOnCursor(rescued);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        leaseInvalidator.accept(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        considerMoveInvalidation(event.getPlayer(), event.getTo());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to == null) {
            return;
        }
        boolean realChange = from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ();
        if (!realChange) {
            return;
        }
        considerMoveInvalidation(event.getPlayer(), to);
    }

    private void considerMoveInvalidation(Player player, Location to) {
        WatchTarget target = watchTargets.get(player.getUniqueId());
        if (target == null || to == null || moveEdgeFired.contains(player.getUniqueId())) {
            return;
        }
        boolean differentWorld = !target.worldUuid().equals(to.getWorld().getUID());
        double dx = to.getX() - target.x();
        double dy = to.getY() - target.y();
        double dz = to.getZ() - target.z();
        boolean outOfRange = differentWorld || (dx * dx + dy * dy + dz * dz) > 144.0d;
        if (outOfRange && moveEdgeFired.add(player.getUniqueId())) {
            leaseInvalidator.accept(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        // Spatial locks (DB + index) and active-installation registry stay; only the
        // in-memory entity tracking for entities in the unloading chunk is discarded
        // (non-persistent displays do not survive unload), so respawnMissing can
        // rebuild them on the next chunk load.
        Set<UUID> chunkIds = new HashSet<>();
        try {
            for (Entity entity : event.getChunk().getEntities()) {
                chunkIds.add(entity.getUniqueId());
            }
        } catch (RuntimeException ignored) {
            return;
        }
        if (chunkIds.isEmpty()) {
            return;
        }
        for (Map.Entry<String, List<UUID>> entry : entitiesByTv.entrySet()) {
            entry.getValue().removeAll(chunkIds);
            if (entry.getValue().isEmpty()) {
                entitiesByTv.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        sweepStaleEntities(event.getWorld().getEntities());
        respawnMissing();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        sweepStaleEntities(event.getEntities());
        respawnMissing();
    }

    /** Removes old-boot orphan TV entities; returns count removed. */
    public int sweepStaleEntities(Collection<Entity> entities) {
        int removed = 0;
        if (entities == null) {
            return 0;
        }
        for (Entity e : entities) {
            var pdc = e.getPersistentDataContainer();
            String boot = pdc.get(TvItems.KEY_BOOT_INSTANCE_ID, PersistentDataType.STRING);
            String tv = pdc.get(TvItems.KEY_TV_ID, PersistentDataType.STRING);
            if (tv != null && boot != null && !bootInstanceId.equals(boot)) {
                e.remove();
                removed++;
            }
        }
        return removed;
    }

    /**
     * Rebuilds missing display entities for ACTIVE installations whose owner has no
     * fence A (no U_old / I_classified furniture rows). The fence check runs on the
     * writer thread; spawning itself happens back on the main thread.
     */
    public void respawnMissing() {
        // READY_NORMAL only: the READY_READONLY restart-check must never spawn or
        // remove entities.
        if (phaseSupplier.get() != StartupRecoveryPhase.READY_NORMAL) {
            return;
        }
        if (!gate.canAcceptNewWork(bootInstanceId) || gate.mutationsPaused()) {
            return;
        }
        TvDatabase db = dbSupplier.get();
        if (db == null || writer == null) {
            return;
        }
        List<ActiveTv> candidates = new ArrayList<>();
        for (ActiveTv tv : activeInstallations) {
            if ("ACTIVE".equals(tv.state()) && !entitiesByTv.containsKey(tv.tvId())) {
                candidates.add(tv);
            }
        }
        if (candidates.isEmpty() || !respawnInFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            writer.submit(() -> {
                List<ActiveTv> eligible = new ArrayList<>();
                for (ActiveTv tv : candidates) {
                    try {
                        if (!db.hasIsolatedFence(tv.ownerUuid(), bootInstanceId)
                                && !db.hasLiveInFlightFence(tv.ownerUuid(), bootInstanceId, null)) {
                            eligible.add(tv);
                        }
                    } catch (Exception ignored) {
                        // fence unknown: skip this round (retried on next load event)
                    }
                }
                runOnMain(() -> {
                    respawnInFlight.set(false);
                    for (ActiveTv tv : eligible) {
                        // Main-thread spawn-time re-check of the freshest state: phase,
                        // drain gate, missing-entity state and in-flight fence B.
                        if (phaseSupplier.get() != StartupRecoveryPhase.READY_NORMAL
                                || !gate.canAcceptNewWork(bootInstanceId) || gate.mutationsPaused()) {
                            continue;
                        }
                        UUID ownerUuid = null;
                        try {
                            ownerUuid = UUID.fromString(tv.ownerUuid());
                        } catch (RuntimeException ignored) {
                            ownerUuid = null;
                        }
                        if (ownerUuid != null && isFenceB(ownerUuid)) {
                            continue;
                        }
                        if (!"ACTIVE".equals(tv.state()) || entitiesByTv.containsKey(tv.tvId())) {
                            continue;
                        }
                        World world = Bukkit.getWorld(tv.worldUuid());
                        if (world == null) {
                            continue;
                        }
                        try {
                            spawnTvEntities(world, tv.sizeType().spec(), tv.mountType(), tv.facing(), tv.origin(),
                                    tv.tvId(), tv.generation(), tv.placementToken());
                        } catch (RuntimeException ignored) {
                            // chunk/world not ready; next load event retries
                        }
                    }
                });
                return null;
            });
        } catch (RejectedExecutionException e) {
            respawnInFlight.set(false);
        }
    }

    private boolean isHorizontal(BlockFace face) {
        return face == BlockFace.NORTH || face == BlockFace.SOUTH || face == BlockFace.EAST || face == BlockFace.WEST;
    }

    private void message(Player player, String text) {
        if (player != null && player.isOnline()) {
            player.sendMessage(text);
        }
    }

    private void runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    // Callbacks used by plugin wiring (kept package-visible for B3 lease integration).
    public void invalidateActorLocal(UUID playerUuid) {
        if (playerUuid != null) {
            connectionByPlayer.remove(playerUuid);
            clearWatchTarget(playerUuid);
        }
    }

    public Set<UUID> actorsWithLiveOps() {
        return Set.copyOf(liveOpsByActor.keySet());
    }

    public Map<UUID, String> connectionSnapshot() {
        return Map.copyOf(connectionByPlayer);
    }
}
