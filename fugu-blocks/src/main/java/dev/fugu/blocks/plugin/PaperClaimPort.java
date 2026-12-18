package dev.fugu.blocks.plugin;

import dev.fugu.blocks.anchor.GatewayDiskFileProbe;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.PlayerLineageStore;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.GatewayDiskProbeEvidence;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.order.DeliveryGrantService;
import dev.fugu.blocks.order.OrderQuoteService;
import dev.fugu.blocks.order.OrderRejectedException;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;

/**
 * Real explicit-claim port (B-233b design 3.3): a {@code claim_order} drives
 * {@link DeliveryGrantService} end-to-end — {@code CATALOG_BUY_FREE}
 * confirmation against a real Gateway disk probe, {@code MASS_PRODUCE_MATERIAL}
 * DEBIT then GRANT, and GRANT for every paid order — with a real
 * {@link PlayerDatFileProbe} supplying the phase-1 state and the
 * marker-level {@code preEffectAbsenceProved} for the PREPARED
 * {@code NO_EFFECT} close. Inventory effects happen only between the
 * SUBMITTED transition and the post-save probe; any unproved post-submit
 * state quarantines as UNKNOWN, never as NO_EFFECT. A second claim after
 * DELIVERED is an idempotent no-op (no second grant), and an in-flight
 * attempt refuses {@code PLAYER_IN_FLIGHT}.
 */
public final class PaperClaimPort implements DbStudioActionPort.ClaimPort {

    private static final String NS = "fugu_blocks";

    /** Marshals Bukkit inventory/save calls onto the Paper main thread (writer-lane callers block here, never vice-versa). */
    @FunctionalInterface
    public interface MainThreadDispatcher {
        void runOnMain(Runnable task);
    }

    private final Supplier<BlocksDatabase> databaseSupplier;
    private final DeliveryGrantService delivery;
    private final RuntimeExecutionGate gate;
    private final Supplier<Path> gatewayBlocksRootSupplier;
    private final Supplier<Path> primaryWorldFolderSupplier;
    private final LongSupplier nowEpochMs;
    private final Consumer<String> log;
    private final DbStudioActionPort.AnchorPublishPort anchorPort;
    private final MainThreadDispatcher mainDispatcher;
    private final PlayerDatFileProbe datProbe = new PlayerDatFileProbe();
    private final AtomicLong stepSequence = new AtomicLong(0L);
    private final AtomicBoolean stepSequenceSeeded = new AtomicBoolean(false);

    public PaperClaimPort(
            Supplier<BlocksDatabase> databaseSupplier,
            DeliveryGrantService delivery,
            RuntimeExecutionGate gate,
            Supplier<Path> gatewayBlocksRootSupplier,
            Supplier<Path> primaryWorldFolderSupplier,
            LongSupplier nowEpochMs,
            Consumer<String> log,
            DbStudioActionPort.AnchorPublishPort anchorPort,
            MainThreadDispatcher mainDispatcher) {
        this.databaseSupplier = Objects.requireNonNull(databaseSupplier, "databaseSupplier");
        this.delivery = Objects.requireNonNull(delivery, "delivery");
        this.gate = Objects.requireNonNull(gate, "gate");
        this.gatewayBlocksRootSupplier = Objects.requireNonNull(gatewayBlocksRootSupplier, "gatewayBlocksRootSupplier");
        this.primaryWorldFolderSupplier = Objects.requireNonNull(primaryWorldFolderSupplier, "primaryWorldFolderSupplier");
        this.nowEpochMs = Objects.requireNonNull(nowEpochMs, "nowEpochMs");
        this.log = log == null ? message -> {} : log;
        this.anchorPort = Objects.requireNonNull(anchorPort, "anchorPort");
        this.mainDispatcher = Objects.requireNonNull(mainDispatcher, "mainDispatcher");
    }

    private void requireGateOpen() {
        if (gate.state() != dev.fugu.blocks.model.GateState.OPEN) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
    }

    /**
     * Round 7: raises {@code stepSequence} once from the durable maxima
     * ({@code integrity_checkpoints.anchor_seq}, {@code operation_fences.step_gen})
     * so a restarted instance never rewinds a persisted fence generation. The
     * read runs directly on the writer connection under the DB lock (never a
     * nested transaction, and always before the anchored transaction that
     * consumes the step); an unreadable DB carries the seeding over to the
     * next attempt.
     */
    private void ensureStepSequenceSeeded(BlocksDatabase db) {
        if (db == null || stepSequenceSeeded.get()) {
            return;
        }
        try {
            long dbMax;
            synchronized (db) {
                try (PreparedStatement ps = db.connection().prepareStatement(
                        "SELECT MAX(v) FROM (SELECT COALESCE(MAX(anchor_seq), 0) AS v"
                                + " FROM integrity_checkpoints"
                                + " UNION ALL SELECT COALESCE(MAX(step_gen), 0) AS v FROM operation_fences)");
                     ResultSet rs = ps.executeQuery()) {
                    dbMax = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            if (dbMax > 0L) {
                stepSequence.accumulateAndGet(dbMax, Math::max);
            }
            stepSequenceSeeded.set(true);
        } catch (SQLException | RuntimeException ex) {
            // Carry over to the next attempt instead of freezing rewound.
        }
    }

    /**
     * P1-4: independent external-WAL proof for a prior awaiting fence. True
     * only when the fence's bound boundary has a durable COMMITTED_BOUNDARY
     * entry in the external WAL (strict re-read via the anchor port); the
     * local fence state alone never passes {@code true}.
     */
    boolean previousFenceExternallyCommitted(BlocksDatabase db, String resourceKey) {
        // N-7: read the awaiting fence in its own short transaction, end that
        // transaction, and only then take the external-WAL proof. The WAL
        // check must never run while a DB transaction is held (the WAL index
        // is memory-only in WalAnchorPublisher, but the proof step stays
        // outside the transaction by construction); the single-writer lane
        // serializes writers, so the fence fact cannot change between steps.
        String awaitingBoundary = inTx(db, conn -> ShortFenceGate.findBlockingShortTerm(conn, resourceKey)
                .filter(fence -> ShortFenceGate.STATE_AWAITING.equals(fence.fenceState()))
                .map(ShortFenceGate.Fence::boundBoundaryId)
                .orElse(null));
        return awaitingBoundary != null && anchorPort.isExternallyCommitted(awaitingBoundary);
    }

    /** Anchored claim boundary: checkpoint INSERT in the mutation tx, WAL publish after commit (halt on failure). */
    private <T> T anchoredTx(
            BlocksDatabase db, String boundaryId, long stepSeq, String phase, String outcome,
            String domain, String refId, TxWork<T> work) {
        requireGateOpen();
        anchorPort.ensureInitialized();
        var permit = anchorPort.grantPublishPermit(boundaryId, phase, domain);
        if (permit == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        AtomicReference<dev.fugu.blocks.codec.CanonicalStateDigest.AnchorCheckpoint> cpRef =
                new AtomicReference<>();
        T result;
        try {
            result = inTx(db, conn -> {
                T r = work.run(conn);
                var cp = anchorPort.nextCheckpoint(conn, boundaryId, stepSeq, phase, outcome, domain, refId);
                DbStudioActionPort.insertCheckpoint(conn, cp);
                cpRef.set(cp);
                return r;
            });
        } catch (RuntimeException ex) {
            gate.withdrawUnused(permit);
            throw ex;
        }
        anchorPort.publishCheckpoint(cpRef.get(), permit);
        return result;
    }

    private void runOnMain(Runnable task) {
        callOnMain(() -> {
            task.run();
            return null;
        });
    }

    private <T> T callOnMain(Supplier<T> call) {
        boolean primary;
        try {
            primary = Bukkit.isPrimaryThread();
        } catch (Throwable ex) {
            primary = true; // no server bound (unit tests): direct execution is the only option
        }
        if (primary) {
            return call.get();
        }
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        mainDispatcher.runOnMain(() -> {
            try {
                value.set(call.get());
            } catch (Throwable ex) {
                failure.set(ex);
            } finally {
                done.countDown();
            }
        });
        boolean completed;
        try {
            completed = done.await(30L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("main-thread claim segment interrupted", ex);
        }
        if (!completed) {
            throw new IllegalStateException("main-thread claim segment timed out");
        }
        Throwable error = failure.get();
        if (error instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (error != null) {
            throw new IllegalStateException("main-thread claim segment failed", error);
        }
        return value.get();
    }

    private record OrderFacts(
            String orderId, String orderKind, String orderStatus, String buyerUuid,
            String blockDefId, int quantity) {}

    private record DefFacts(
            String hostMaterialKey, String baseCraftMaterialKey, String textureSha256,
            String creatorUuid, long contentRev, long resolutionEdge) {}

    @Override
    public void claim(String playerUuid, String orderId, String requestId) {
        requireGateOpen();
        BlocksDatabase db = requireDatabase();
        OrderFacts order = readOrder(db, orderId);
        if (!order.buyerUuid().equals(playerUuid)) {
            throw new OrderRejectedException(CustomBlockErrorCode.FORBIDDEN, null);
        }
        if ("DELIVERED".equals(order.orderStatus())) {
            return; // idempotent re-claim: never a second grant
        }
        if ("CATALOG_BUY_FREE".equals(order.orderKind()) && "CREATED".equals(order.orderStatus())) {
            confirmFreePurchase(db, order, requestId);
            order = readOrder(db, orderId);
            if ("DELIVERED".equals(order.orderStatus())) {
                return;
            }
        }
        if ("MASS_PRODUCE_MATERIAL".equals(order.orderKind()) && "CREATED".equals(order.orderStatus())) {
            DefFacts def = readDef(db, order.blockDefId());
            boolean debitProved = performAttempt(db, order, def, DeliveryGrantService.OP_DEBIT, requestId);
            if (!debitProved) {
                return; // NO_EFFECT closed the debit (CANCELLED_PRE_SETTLEMENT)
            }
            order = readOrder(db, orderId);
        }
        if (!"PAID_PENDING_DELIVERY".equals(order.orderStatus())) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        DefFacts def = readDef(db, order.blockDefId());
        performAttempt(db, order, def, DeliveryGrantService.OP_GRANT, requestId);
    }

    // ------------------------------------------------------------ free purchase

    private void confirmFreePurchase(BlocksDatabase db, OrderFacts order, String requestId) {
        DefFacts def = readDef(db, order.blockDefId());
        Path root = gatewayBlocksRootSupplier.get();
        GatewayDiskProbeState probeState;
        String diskSha = null;
        long diskHeight = 0;
        if (root == null) {
            probeState = GatewayDiskProbeState.UNREADABLE_UNKNOWN;
        } else {
            GatewayDiskProbeEvidence evidence = GatewayDiskFileProbe.world(root, def.textureSha256()).observe();
            probeState = evidence.state();
            diskSha = evidence.diskSha256();
            diskHeight = evidence.pngHeight();
        }
        if (probeState.requiresClass0Halt()) {
            gate.triggerHalt("CLAIM_FREE_GATEWAY_UNREADABLE:" + order.orderId());
            throw new OrderRejectedException(
                    CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
        }
        boolean verified = probeState == GatewayDiskProbeState.PRESENT_VERIFIED
                && def.textureSha256().equals(diskSha)
                && diskHeight == def.resolutionEdge();
        if (!verified) {
            throw new OrderRejectedException(
                    CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, OrderQuoteService.DETAIL_WORLD_ASSET_UNPROVED);
        }
        String attemptTag = Sha256.hexOfUtf8(order.orderId() + "|" + requestId).substring(0, 24);
        String freeBoundary = "free:" + order.orderId() + ":" + attemptTag;
        boolean previousProved = previousFenceExternallyCommitted(db, "order:" + order.orderId());
        ensureStepSequenceSeeded(db);
        anchoredTx(db, freeBoundary, 1L, "PRE_BOUNDARY", null, "ORDER_PAYMENT", order.orderId(),
                conn -> null);
        anchoredTx(db, freeBoundary, 2L, "COMMITTED_BOUNDARY", "COMMITTED", "ORDER_PAYMENT",
                order.orderId(), conn -> {
            delivery.confirmFreePurchase(conn, new DeliveryGrantService.FreePurchaseCommand(
                    order.orderId(), order.buyerUuid(),
                    "fence-free-short-" + attemptTag, "fence-free-long-" + attemptTag,
                    freeBoundary,
                    stepSequence.incrementAndGet(), true, previousProved, nowSec()));
            return null;
        });
    }

    // ------------------------------------------------------------ one attempt

    /** Runs one DEBIT/GRANT attempt; returns true only when PROVED. */
    private boolean performAttempt(
            BlocksDatabase db, OrderFacts order, DefFacts def, String op, String requestId) {
        String actor = order.buyerUuid();
        refuseInFlight(db, order.orderId(), op);
        String attemptId = attemptIdFor(db, order.orderId(), op, requestId);
        String boundaryId = "asset:" + attemptId;
        String fenceId = "fence-" + attemptId;
        String saveNonce = "nonce-" + attemptId;
        String receiptKey = order.orderId() + ":" + attemptId;

        Player player = callOnMain(() -> onlinePlayer(actor));
        Path worldFolder = player != null
                ? callOnMain(() -> player.getWorld().getWorldFolder().toPath())
                : primaryWorldFolderSupplier.get();
        if (worldFolder == null) {
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, null);
        }
        PlayerDatFileProbe.Probe before = datProbe.probe(worldFolder, actor);
        long prevCommitted = readMinCommittedGen(db, actor);
        String liveVer = before.fileSha256() != null
                ? before.fileSha256()
                : Sha256.hexOfUtf8("absent:" + actor + ":" + attemptId);
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("op", op);
        plan.put("orderId", order.orderId());
        plan.put("attemptId", attemptId);
        plan.put("blockDefId", order.blockDefId());
        plan.put("quantity", (long) order.quantity());
        plan.put("probeState", before.state().name());
        String planJson = CanonicalJson.encode(plan);
        Map<String, Object> afterPlan = new LinkedHashMap<>(plan);
        afterPlan.put("receiptKey", receiptKey);
        String afterJson = CanonicalJson.encode(afterPlan);

        // P1-4: previousShortFenceExternallyCommitted is an independent WAL
        // proof, never the local COMMITTED_AWAITING_ANCHOR state alone.
        boolean previousProved = previousFenceExternallyCommitted(db, "order:" + order.orderId());
        ensureStepSequenceSeeded(db);
        DeliveryGrantService.BeginResult begin = anchoredTx(db, boundaryId, 1L,
                "PRE_BOUNDARY", null, "ASSET_INVENTORY", order.orderId(), conn ->
            delivery.beginAttempt(conn, new DeliveryGrantService.BeginCommand(
                    attemptId, boundaryId, fenceId, order.orderId(), actor, op, "paper-claim",
                    saveNonce, receiptKey, liveVer, planJson, afterJson, before.state(),
                    stepSequence.incrementAndGet(), nowSec(), nowMs(), previousProved)));

        String preFailure = callOnMain(() -> preEffectFailure(player, def, op, order));
        if (preFailure != null) {
            PlayerDatFileProbe.Probe after = datProbe.probe(worldFolder, actor);
            boolean proved = PlayerDatFileProbe.preEffectAbsenceProved(before, after, saveNonce, receiptKey);
            if (proved) {
                anchoredTx(db, boundaryId, 2L, "COMMITTED_BOUNDARY", "ABORTED_PRE_SUBMIT_NO_EFFECT",
                        "ASSET_INVENTORY", order.orderId(), conn -> {
                    delivery.closeNoEffectPrepared(conn, new DeliveryGrantService.NoEffectCommand(
                            order.orderId(), attemptId, boundaryId, fenceId, actor, op,
                            after.state(), true, nowSec(), nowMs()));
                    return null;
                });
                return false;
            }
            markUnknownQuietly(db, order.orderId(), attemptId, boundaryId, actor, op, preFailure, 2L);
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, preFailure);
        }

        anchoredTx(db, boundaryId, 2L, "INTERMEDIATE_UPDATE", null, "ASSET_INVENTORY",
                order.orderId(), conn -> {
            delivery.submitAttempt(conn, attemptId, nowMs());
            return null;
        });
        try {
            runOnMain(() -> {
                applyInventoryEffect(player, def, op, order);
                stampMarkers(player, op, begin, prevCommitted, saveNonce, receiptKey);
                player.saveData();
            });
        } catch (RuntimeException ex) {
            markUnknownQuietly(db, order.orderId(), attemptId, boundaryId, actor, op,
                    "post-submit-effect-failed", 3L);
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    "post-submit-effect-failed");
        }
        PlayerDatFileProbe.Probe after = datProbe.probe(worldFolder, actor);
        String expectedMarker = "v1|" + begin.reservedGen() + "|" + prevCommitted
                + "|" + begin.lineageFingerprint();
        boolean provedAfter = after.state() == dev.fugu.blocks.model.PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS
                && after.fileSha256() != null
                && after.containsText(saveNonce)
                && after.containsText(receiptKey)
                && expectedMarker.equals(after.assetGenMarker());
        if (!provedAfter) {
            markUnknownQuietly(db, order.orderId(), attemptId, boundaryId, actor, op,
                    "post-save-dat-unproved", 3L);
            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    "post-save-dat-unproved");
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("probeState", after.state().name());
        evidence.put("fileSha256", after.fileSha256());
        evidence.put("saveNonce", saveNonce);
        evidence.put("receiptKey", receiptKey);
        evidence.put("assetGenMarker", after.assetGenMarker());
        String evidenceJson = CanonicalJson.encode(evidence);
        anchoredTx(db, boundaryId, 3L, "COMMITTED_BOUNDARY", "COMMITTED", "ASSET_INVENTORY",
                order.orderId(), conn -> {
            delivery.proveAttempt(conn, new DeliveryGrantService.ProveCommand(
                    attemptId, boundaryId, fenceId, order.orderId(), actor, op,
                    evidenceJson, after.fileSha256(), nowSec(), nowMs()));
            return null;
        });
        return true;
    }

    private String preEffectFailure(Player player, DefFacts def, String op, OrderFacts order) {
        if (player == null || !player.isOnline()) {
            return "player-offline";
        }
        if (DeliveryGrantService.OP_GRANT.equals(op)) {
            ItemStack template = templateItem(def, order.blockDefId());
            if (template == null) {
                return "host-material-unknown";
            }
            if (!canFit(player.getInventory(), template, order.quantity())) {
                return "inventory-full";
            }
            return null;
        }
        Material base = Material.matchMaterial(def.baseCraftMaterialKey());
        if (base == null) {
            return "base-material-unknown";
        }
        return countMaterial(player.getInventory(), base) >= 64 ? null : "base-material-insufficient";
    }

    private void applyInventoryEffect(Player player, DefFacts def, String op, OrderFacts order) {
        if (DeliveryGrantService.OP_GRANT.equals(op)) {
            ItemStack template = templateItem(def, order.blockDefId());
            if (template == null) {
                throw new IllegalStateException("host material unknown: " + def.hostMaterialKey());
            }
            int remaining = order.quantity();
            int max = Math.max(1, template.getMaxStackSize());
            while (remaining > 0) {
                int chunk = Math.min(max, remaining);
                ItemStack stack = template.clone();
                stack.setAmount(chunk);
                Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
                if (!leftover.isEmpty()) {
                    throw new IllegalStateException("grant did not fit after pre-check");
                }
                remaining -= chunk;
            }
            return;
        }
        Material base = Material.matchMaterial(def.baseCraftMaterialKey());
        if (base == null || !consumeMaterial(player.getInventory(), base, 64)) {
            throw new IllegalStateException("base material consume failed after pre-check");
        }
    }

    private void stampMarkers(
            Player player, String op, DeliveryGrantService.BeginResult begin,
            long prevCommitted, String saveNonce, String receiptKey) {
        var pdc = player.getPersistentDataContainer();
        String marker = "v1|" + begin.reservedGen() + "|" + prevCommitted
                + "|" + begin.lineageFingerprint();
        pdc.set(key("asset_gen_v1"), PersistentDataType.STRING, marker);
        pdc.set(key("save_barrier_nonce"), PersistentDataType.STRING, saveNonce);
        String settledKey = DeliveryGrantService.OP_GRANT.equals(op)
                ? "settled_receipts" : "settled_material_debits";
        String existing = pdc.get(key(settledKey), PersistentDataType.STRING);
        pdc.set(key(settledKey), PersistentDataType.STRING,
                existing == null || existing.isEmpty() ? receiptKey : existing + "," + receiptKey);
    }

    private ItemStack templateItem(DefFacts def, String blockDefId) {
        Material material = Material.matchMaterial(def.hostMaterialKey());
        if (material == null || material.isAir()) {
            return null;
        }
        ItemStack stack = new ItemStack(material, 1);
        var meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        meta.getPersistentDataContainer().set(
                key("block_def_id"), PersistentDataType.STRING, blockDefId);
        meta.getPersistentDataContainer().set(
                key("block_rev"), PersistentDataType.INTEGER, (int) def.contentRev());
        meta.getPersistentDataContainer().set(
                key("creator_uuid"), PersistentDataType.STRING, def.creatorUuid());
        stack.setItemMeta(meta);
        return stack;
    }

    private boolean canFit(PlayerInventory inventory, ItemStack template, int quantity) {
        int remaining = quantity;
        int max = Math.max(1, template.getMaxStackSize());
        for (ItemStack slot : inventory.getStorageContents()) {
            if (remaining <= 0) {
                return true;
            }
            if (slot == null || slot.getType().isAir()) {
                remaining -= Math.min(max, remaining);
            } else if (slot.isSimilar(template)) {
                remaining -= Math.min(max - slot.getAmount(), remaining);
            }
        }
        return remaining <= 0;
    }

    private static int countMaterial(PlayerInventory inventory, Material material) {
        int total = 0;
        for (ItemStack slot : inventory.getStorageContents()) {
            if (slot != null && slot.getType() == material) {
                total += slot.getAmount();
            }
        }
        return total;
    }

    private static boolean consumeMaterial(PlayerInventory inventory, Material material, int quantity) {
        if (countMaterial(inventory, material) < quantity) {
            return false;
        }
        int remaining = quantity;
        ItemStack[] contents = inventory.getStorageContents();
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack slot = contents[i];
            if (slot == null || slot.getType() != material) {
                continue;
            }
            int take = Math.min(slot.getAmount(), remaining);
            slot.setAmount(slot.getAmount() - take);
            if (slot.getAmount() <= 0) {
                contents[i] = null;
            }
            remaining -= take;
        }
        inventory.setStorageContents(contents);
        return remaining == 0;
    }

    private static NamespacedKey key(String path) {
        NamespacedKey key = NamespacedKey.fromString(NS + ":" + path);
        if (key == null) {
            throw new IllegalStateException("invalid PDC key: " + NS + ":" + path);
        }
        return key;
    }

    // ------------------------------------------------------------ DB helpers

    private BlocksDatabase requireDatabase() {
        BlocksDatabase db = databaseSupplier.get();
        if (db == null) {
            throw new IllegalStateException("blocks DB not promoted");
        }
        return db;
    }

    private OrderFacts readOrder(BlocksDatabase db, String orderId) {
        try {
            synchronized (db) {
                Connection conn = db.connection();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT order_kind, order_status, buyer_uuid, block_def_id, quantity"
                                + " FROM block_orders WHERE order_id = ?")) {
                    ps.setString(1, orderId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null);
                        }
                        return new OrderFacts(orderId, rs.getString(1), rs.getString(2),
                                rs.getString(3), rs.getString(4), rs.getInt(5));
                    }
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("order read failed: " + orderId, ex);
        }
    }

    private DefFacts readDef(BlocksDatabase db, String blockDefId) {
        try {
            synchronized (db) {
                Connection conn = db.connection();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT host_material_key, base_craft_material_key, texture_sha256,"
                                + " creator_uuid, content_rev, resolution_edge"
                                + " FROM block_defs WHERE block_def_id = ?")) {
                    ps.setString(1, blockDefId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new OrderRejectedException(CustomBlockErrorCode.BLOCK_NOT_FOUND, null);
                        }
                        return new DefFacts(rs.getString(1), rs.getString(2), rs.getString(3),
                                rs.getString(4), rs.getLong(5), rs.getLong(6));
                    }
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("definition read failed: " + blockDefId, ex);
        }
    }

    private long readMinCommittedGen(BlocksDatabase db, String actor) {
        return inTx(db, conn -> PlayerLineageStore.findGeneration(conn, actor)
                .map(g -> g.minCommittedGen()).orElse(0L));
    }

    private void refuseInFlight(BlocksDatabase db, String orderId, String op) {
        long count = inTx(db, conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM asset_attempts WHERE order_id = ? AND action = ?"
                            + " AND phase IN ('PREPARED', 'SUBMITTED')")) {
                ps.setString(1, orderId);
                ps.setString(2, op);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            }
        });
        if (count > 0) {
            throw new OrderRejectedException(CustomBlockErrorCode.PLAYER_IN_FLIGHT, null);
        }
    }

    private String attemptIdFor(BlocksDatabase db, String orderId, String op, String requestId) {
        long existing = inTx(db, conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM asset_attempts WHERE order_id = ? AND action = ?")) {
                ps.setString(1, orderId);
                ps.setString(2, op);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            }
        });
        String suffix = Sha256.hexOfUtf8(orderId + "|" + requestId + "|" + existing).substring(0, 28);
        return "att-" + op.toLowerCase(java.util.Locale.ROOT) + "-" + suffix;
    }

    private void markUnknownQuietly(
            BlocksDatabase db, String orderId, String attemptId, String boundaryId,
            String actor, String op, String reason, long stepSeq) {
        try {
            anchoredTx(db, boundaryId, stepSeq, "INTERMEDIATE_UPDATE", null, "ASSET_INVENTORY",
                    orderId, conn -> {
                delivery.markUnknownAttempt(conn, new DeliveryGrantService.UnknownCommand(
                        orderId, attemptId, boundaryId, actor, op, reason, nowSec(), nowMs()));
                return null;
            });
        } catch (RuntimeException ex) {
            log.accept("claim UNKNOWN quarantine failed order=" + orderId
                    + " attempt=" + attemptId + ": " + ex.getMessage());
        }
    }

    private Player onlinePlayer(String uuid) {
        try {
            Player player = Bukkit.getPlayer(UUID.fromString(uuid));
            return player != null && player.isOnline() ? player : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    @FunctionalInterface
    private interface TxWork<T> {
        T run(Connection connection) throws Exception;
    }

    private <T> T inTx(BlocksDatabase db, TxWork<T> work) {
        try {
            return db.inImmediateTransaction(work::run);
        } catch (OrderRejectedException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw new IllegalStateException("claim transaction failed", ex);
        }
    }

    private long nowSec() {
        return nowEpochMs.getAsLong() / 1000L;
    }

    private long nowMs() {
        return nowEpochMs.getAsLong();
    }
}
