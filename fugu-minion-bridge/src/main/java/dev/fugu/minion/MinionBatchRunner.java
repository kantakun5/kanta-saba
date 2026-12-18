package dev.fugu.minion;

import com.artillexstudios.axminions.api.AxMinionsAPI;
import com.artillexstudios.axminions.api.minions.Minion;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.delivery.WorldChunkSaveVerifier;
import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Sells linked-chest contents through the Fugu ledger (B-238 design §7.3, journal v2).
 *
 * <p>One batch covers exactly one chest. Order, so a crash can neither keep the items and pay nor
 * pay without durable removal: {@code PREPARING} journal (fsync) → remove → {@code
 * REMOVED_UNVERIFIED} → {@link WorldChunkSaveVerifier} disk {@code .mca} read-back proof → {@code
 * REMOVED_CONFIRMED} + {@code save_proof_id} → {@code postSourceRewardAsync} → {@code
 * PAID_PENDING_CLEANUP} → durable trade log rows → owner book → only then journal deletion. A
 * live-inventory match alone never pays. Payment failure/unknown is reconciled through {@link
 * OperationService#inspectOperationByIdempotencyKeyAsync}; the {@code ABORT_EXISTING_CONTRACT}
 * tombstone is written only where the design allows (Core absent + originals proven still on
 * disk). Temporary I/O holds the entry for idempotent retry; contradictions, fingerprint
 * mismatches and missing proofs persist it as {@code QUARANTINED}. {@code PREPARING} /
 * {@code REMOVED_UNVERIFIED} / {@code QUARANTINED} entries are never auto-driven.
 */
final class MinionBatchRunner {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private static final long ABORT_TOKEN_TTL_MS = 30_000L;

    private final JavaPlugin plugin;
    private final Logger logger;
    private final OwnerBook book;
    private final java.nio.file.Path bookFile;
    private final SellJournal journal;
    private final int intervalMinutes;
    private final long capCoins;
    private final String fallbackCurrencyId;
    private final Set<String> paying = ConcurrentHashMap.newKeySet();

    private final Supplier<PrincipalHandle> principalSupplier;
    private final OperationAuthorizationService wiredAuthorization;
    private final OperationService wiredOperations;
    private final WorldChunkSaveVerifier wiredVerifier;
    private final MinionTradeLog wiredTradeLog;
    private MinionTradeLog fallbackTradeLog;

    MinionBatchRunner(
            JavaPlugin plugin,
            OwnerBook book,
            java.nio.file.Path bookFile,
            SellJournal journal,
            int intervalMinutes,
            long capCoins,
            String fallbackCurrencyId) {
        this(plugin, book, bookFile, journal, intervalMinutes, capCoins, fallbackCurrencyId,
                null, null, null, null, null);
    }

    MinionBatchRunner(
            JavaPlugin plugin,
            OwnerBook book,
            java.nio.file.Path bookFile,
            SellJournal journal,
            int intervalMinutes,
            long capCoins,
            String fallbackCurrencyId,
            Supplier<PrincipalHandle> principalSupplier,
            OperationAuthorizationService authorizationService,
            OperationService operationService,
            WorldChunkSaveVerifier chunkSaveVerifier,
            MinionTradeLog tradeLog) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.book = book;
        this.bookFile = bookFile;
        this.journal = journal;
        this.intervalMinutes = intervalMinutes;
        this.capCoins = capCoins;
        this.fallbackCurrencyId = fallbackCurrencyId;
        this.principalSupplier = principalSupplier;
        this.wiredAuthorization = authorizationService;
        this.wiredOperations = operationService;
        this.wiredVerifier = chunkSaveVerifier;
        this.wiredTradeLog = tradeLog;
    }

    void recover() {
        retryPending();
    }

    void runScheduled() {
        retryPending();
        sellNew();
    }

    String runNow() {
        int retried = retryPending();
        String fresh = sellNew();
        if (retried > 0) {
            return MinionTexts.started();
        }
        return fresh;
    }

    // ---------------------------------------------------------------------------------------------
    // Recovery of durable journal entries (restart / scheduled retry)
    // ---------------------------------------------------------------------------------------------

    private int retryPending() {
        Ledger ledger = ledger();
        if (ledger == null) {
            return 0;
        }
        int started = 0;
        for (SellJournal.Pending pending : journal.load()) {
            if (!paying.add(pending.operationId())) {
                continue;
            }
            switch (pending.state()) {
                case QUARANTINED -> paying.remove(pending.operationId());
                case PREPARING -> {
                    // Never removal-proven: no payment, no restore, no mail — quarantine only.
                    journal.markQuarantined(pending, "PREPARING_AT_RESTART");
                    paying.remove(pending.operationId());
                }
                case REMOVED_UNVERIFIED -> {
                    // Removed (maybe) but never disk-proven: quarantine only.
                    journal.markQuarantined(pending, "REMOVED_UNVERIFIED_AT_RESTART");
                    paying.remove(pending.operationId());
                }
                case REMOVED_CONFIRMED, PAID_PENDING_CLEANUP -> {
                    started++;
                    recoverConfirmed(pending, ledger);
                }
            }
        }
        return started;
    }

    private void recoverConfirmed(SellJournal.Pending pending, Ledger ledger) {
        String opId = pending.operationId();
        if (!pending.hasConfirmedProof()
                || pending.worldName().isBlank()
                || pending.chestPos().isBlank()
                || pending.slots().isEmpty()
                || pending.afterSlotFingerprints().isEmpty()) {
            quarantine(pending, "PROOF_MISSING");
            paying.remove(opId);
            return;
        }
        inspectOperation(
                pending,
                ledger,
                (inspection, error) -> {
                    if (error instanceof IllegalArgumentException) {
                        quarantine(pending, "BAD_CONTRACT");
                        paying.remove(opId);
                        return;
                    }
                    if (inspection == null || error != null) {
                        // Lookup unavailable is temporary: hold the entry untouched for retry.
                        logger.warning("minion sell recovery inspect unavailable op=" + opId);
                        paying.remove(opId);
                        return;
                    }
                    switch (inspection.ledgerStatus()) {
                        case LOOKUP_UNAVAILABLE -> paying.remove(opId);
                        case CONTRADICTORY_OR_CORRUPT -> {
                            quarantine(pending, "CORE_CONTRADICTORY");
                            paying.remove(opId);
                        }
                        case COMMITTED_VERIFIED -> verifyDiskImage(
                                pending, pending.afterSlotFingerprints(), (afterOk, proof) -> {
                                    RecoveryAction action =
                                            classifyRecovery(
                                                    pending,
                                                    inspection.ledgerStatus(),
                                                    Boolean.TRUE.equals(afterOk),
                                                    false);
                                    if (afterOk == null) {
                                        paying.remove(opId); // HOLD: verifier/world unavailable.
                                    } else if (action == RecoveryAction.CLEANUP_AFTER_PAYMENT) {
                                        SellJournal.Pending paid =
                                                pending.withState(
                                                        SellJournal.State.PAID_PENDING_CLEANUP, "NONE");
                                        if (!journal.write(paid)) {
                                            logger.warning(
                                                    "minion sell paid-state write failed op=" + opId);
                                        }
                                        cleanupAfterPayment(paid, null, ledger);
                                    } else {
                                        quarantine(pending, "PROOF_MISMATCH");
                                        paying.remove(opId);
                                    }
                                });
                        case ABSENT_STILL_POSSIBLE -> verifyDiskImage(
                                pending, pending.afterSlotFingerprints(), (afterOk, proof) -> {
                                    if (afterOk == null) {
                                        paying.remove(opId);
                                    } else if (Boolean.TRUE.equals(afterOk)) {
                                        // Removal proven, Core never committed: idempotent resend.
                                        sendPayment(pending, ledger, null);
                                    } else {
                                        verifyDiskImage(
                                                pending, pending.beforeSlotFingerprints(), (beforeOk, beforeProof) -> {
                                                    RecoveryAction action =
                                                            classifyRecovery(
                                                                    pending,
                                                                    inspection.ledgerStatus(),
                                                                    false,
                                                                    Boolean.TRUE.equals(beforeOk));
                                                    if (beforeOk == null) {
                                                        paying.remove(opId);
                                                    } else if (action == RecoveryAction.ABORT_THEN_DELETE) {
                                                        abortTombstone(pending, ledger);
                                                    } else {
                                                        quarantine(pending, "FINGERPRINT_MISMATCH");
                                                        paying.remove(opId);
                                                    }
                                                });
                                    }
                                });
                        case ABORTED_FENCED -> verifyDiskImage(
                                pending, pending.beforeSlotFingerprints(), (beforeOk, proof) -> {
                                    RecoveryAction action =
                                            classifyRecovery(
                                                    pending,
                                                    inspection.ledgerStatus(),
                                                    false,
                                                    Boolean.TRUE.equals(beforeOk));
                                    if (beforeOk == null) {
                                        paying.remove(opId);
                                    } else if (action == RecoveryAction.DELETE_FENCED_WITH_ITEMS_PRESENT) {
                                        // Fenced with the items provably still in the chest:
                                        // terminal, nothing to pay or restore.
                                        journal.delete(opId);
                                        logger.info("minion sell fenced-intact op=" + opId);
                                        paying.remove(opId);
                                    } else {
                                        quarantine(pending, "CORE_FENCED_AFTER_REMOVAL");
                                        paying.remove(opId);
                                    }
                                });
                    }
                });
    }

    /**
     * Writes the canonical {@code ABORTED_FENCED} tombstone for a batch whose Core row is absent
     * and whose originals are proven still on disk, then deletes the journal. Every other abort
     * outcome holds (temporary) or quarantines (contradiction) without deleting evidence.
     */
    private void abortTombstone(SellJournal.Pending pending, Ledger ledger) {
        String opId = pending.operationId();
        OperationAuthorizationService authorization = authorizationService();
        OperationService operations = operationService();
        PrincipalHandle principal = principal();
        if (authorization == null || operations == null || principal == null) {
            logger.warning("minion sell abort unavailable (Core wiring) op=" + opId);
            paying.remove(opId);
            return;
        }
        ExpectedOperationContract contract;
        try {
            contract = minionContract(pending);
        } catch (IllegalArgumentException ex) {
            quarantine(pending, "BAD_CONTRACT");
            paying.remove(opId);
            return;
        }
        dev.fugu.api.operation.AuthorizedOperationToken token;
        try {
            token =
                    authorization.issueAuthorizedOperationToken(
                            principal,
                            OperationAuthScope.ABORT_EXISTING_CONTRACT,
                            contract,
                            null,
                            0L,
                            0L,
                            ABORT_TOKEN_TTL_MS);
        } catch (RuntimeException | LinkageError ex) {
            logger.log(Level.WARNING, "minion sell abort token refused op=" + opId, ex);
            paying.remove(opId);
            return;
        }
        CompletableFuture<OperationService.OperationExecutionResult> future;
        try {
            future =
                    operations.abortUncommittedOperationAsync(
                            new OperationService.AbortOperationRequest(contract, token, ledger.context));
        } catch (RuntimeException | LinkageError ex) {
            logger.log(Level.WARNING, "minion sell abort submit failed op=" + opId, ex);
            paying.remove(opId);
            return;
        }
        if (future == null) {
            paying.remove(opId);
            return;
        }
        future.whenComplete(
                (result, error) -> {
                    if (!runOnMain(
                            () -> {
                                boolean handedOff = false;
                                try {
                                    if (error != null || result == null) {
                                        logger.warning("minion sell abort unknown op=" + opId);
                                        return;
                                    }
                                    switch (result.status()) {
                                        case ABORTED_FENCED -> {
                                            journal.delete(opId);
                                            logger.info("minion sell aborted-fenced op=" + opId);
                                        }
                                        case COMMITTED_VERIFIED -> {
                                            SellJournal.Pending paid =
                                                    pending.withState(
                                                            SellJournal.State.PAID_PENDING_CLEANUP, "NONE");
                                            if (!journal.write(paid)) {
                                                logger.warning(
                                                        "minion sell paid-state write failed op=" + opId);
                                            }
                                            handedOff = true;
                                            cleanupAfterPayment(paid, null, ledger);
                                        }
                                        case CONTRADICTORY_OR_CORRUPT, IDEMPOTENCY_CONFLICT ->
                                                quarantine(pending, "CORE_CONTRADICTORY");
                                        case VALIDATION_FAILED -> quarantine(pending, "ABORT_REJECTED");
                                        default -> logger.warning(
                                                "minion sell abort held op=" + opId + " status=" + result.status());
                                    }
                                } finally {
                                    if (!handedOff) {
                                        paying.remove(opId);
                                    }
                                }
                            })) {
                        paying.remove(opId);
                    }
                });
    }

    // ---------------------------------------------------------------------------------------------
    // Fresh sales
    // ---------------------------------------------------------------------------------------------

    private String sellNew() {
        Ledger ledger = ledger();
        if (ledger == null) {
            return MinionTexts.noEconomy();
        }
        MinionPriceMath.ShopRates rates = ShopRatesReader.rates(plugin);
        if (rates == null) {
            return MinionTexts.invalidScale();
        }
        String day = MinionDay.dayKey(Instant.now());
        Set<UUID> pendingOwners = new HashSet<>();
        Map<UUID, Long> reserved = new HashMap<>();
        for (SellJournal.Pending pending : journal.load()) {
            pendingOwners.add(pending.owner());
            if (day.equals(pending.dayKey())) {
                long already = reserved.getOrDefault(pending.owner(), 0L);
                try {
                    reserved.put(pending.owner(), Math.addExact(already, pending.amountMinor()));
                } catch (ArithmeticException ex) {
                    reserved.put(pending.owner(), Long.MAX_VALUE);
                }
            }
        }
        Map<UUID, List<Slot>> scanned;
        try {
            scanned = scan(rates);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "minion scan failed", ex);
            return MinionTexts.nothing();
        }
        boolean sawCap = false;
        int started = 0;
        for (Map.Entry<UUID, List<Slot>> entry : scanned.entrySet()) {
            UUID owner = entry.getKey();
            if (pendingOwners.contains(owner)) {
                continue;
            }
            List<Slot> slots = entry.getValue();
            if (slots.isEmpty()) {
                continue;
            }
            long room;
            try {
                room =
                        MinionPriceMath.roomMinor(
                                capCoins, rates.scale(), book.spent(owner, day), reserved.getOrDefault(owner, 0L));
            } catch (ArithmeticException ex) {
                sawCap = true;
                continue;
            }
            if (room < 1L) {
                sawCap = true;
                continue;
            }
            // One batch = one chest block entity (the save proof binds a single chest
            // position/chunk; a double chest is therefore sold as two half batches).
            LinkedHashMap<String, List<Slot>> byChest = new LinkedHashMap<>();
            for (Slot slot : slots) {
                String groupKey = chestKey(slot.inventory, slot.dropAt) + "|" + blockKey(slot.batchChest);
                byChest.computeIfAbsent(groupKey, k -> new ArrayList<>()).add(slot);
            }
            for (List<Slot> chestSlots : byChest.values()) {
                if (room < 1L) {
                    sawCap = true;
                    break;
                }
                ArrayList<MinionSellPlanner.Pile> piles = new ArrayList<>();
                HashMap<String, Slot> byId = new HashMap<>();
                for (Slot slot : chestSlots) {
                    piles.add(new MinionSellPlanner.Pile(slot.id, slot.materialKey, slot.unitMinor, slot.amount));
                    byId.put(slot.id, slot);
                }
                MinionSellPlanner.Plan plan = MinionSellPlanner.plan(piles, room);
                if (plan.empty()) {
                    sawCap = true;
                    continue;
                }
                if (removeAndPay(owner, day, plan, byId, ledger)) {
                    started++;
                    room -= plan.totalMinor();
                }
            }
        }
        if (started > 0) {
            return MinionTexts.started();
        }
        if (sawCap) {
            return MinionTexts.capped();
        }
        return MinionTexts.nothing();
    }

    private boolean removeAndPay(
            UUID owner,
            String day,
            MinionSellPlanner.Plan plan,
            Map<String, Slot> byId,
            Ledger ledger) {
        long sum = 0L;
        try {
            for (MinionSellPlanner.Take take : plan.takes()) {
                sum = Math.addExact(sum, take.minor());
            }
        } catch (ArithmeticException ex) {
            return false;
        }
        if (sum != plan.totalMinor() || sum < 1L) {
            return false;
        }
        // Snapshot every taken slot BEFORE removal (Phase 1/2): material, count and canonical
        // before/after fingerprints. Nothing is mutated yet, so any failure here is a clean skip.
        Location chestLoc = null;
        ArrayList<SellJournal.SlotEvidence> evidence = new ArrayList<>();
        try {
            for (MinionSellPlanner.Take take : plan.takes()) {
                Slot slot = byId.get(take.id());
                if (slot == null) {
                    return false;
                }
                if (chestLoc == null) {
                    chestLoc = slot.batchChest;
                }
                ItemStack current = slot.inventory.getItem(slot.index);
                if (current == null
                        || current.getType().isAir()
                        || current.getAmount() < take.count()
                        || !current.getType().getKey().toString().equals(take.materialKey())
                        || MinionStackRules.skip(current)) {
                    return false;
                }
                evidence.add(
                        new SellJournal.SlotEvidence(
                                slot.batchSlot,
                                current.getType().getKey().toString(),
                                current.getAmount(),
                                slotFingerprintOf(slot.batchSlot, current),
                                predictedAfterFingerprint(slot.batchSlot, current, take.count())));
            }
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "minion sell snapshot failed owner=" + owner, ex);
            return false;
        }
        if (chestLoc == null
                || chestLoc.getWorld() == null
                || !chestLoc.getWorld().isChunkLoaded(chestLoc.getBlockX() >> 4, chestLoc.getBlockZ() >> 4)) {
            return false;
        }
        try {
            if (!(chestLoc.getBlock().getState() instanceof Container)) {
                return false;
            }
        } catch (RuntimeException ex) {
            return false;
        }
        String opId = "minion-sell-" + UUID.randomUUID();
        HashMap<String, Long> bonusBySlotId = new HashMap<>();
        for (Map.Entry<String, Slot> entry : byId.entrySet()) {
            bonusBySlotId.put(entry.getKey(), entry.getValue().enchantBonusMinor);
        }
        List<SellJournal.Sale> sales = filterOracleEligibleSales(plan, bonusBySlotId);
        SellJournal.Pending pending =
                new SellJournal.Pending(
                        opId,
                        owner,
                        day,
                        plan.totalMinor(),
                        ledger.currencyId(),
                        sales,
                        SellJournal.State.PREPARING,
                        SellJournal.NO_PROOF,
                        chestLoc.getWorld().getName(),
                        chestLoc.getBlockX() >> 4,
                        chestLoc.getBlockZ() >> 4,
                        chestPosOf(chestLoc),
                        evidence,
                        SellJournal.REASON_NONE);
        if (!journal.write(pending)) {
            // PREPARING could not be made durable: nothing was removed, nothing will be paid.
            logger.warning("minion sell PREPARING write failed owner=" + owner);
            return false;
        }
        if (!paying.add(opId)) {
            return true;
        }
        // Phase 3: same-tick re-verified removal (takeFrom re-checks material and amount).
        ArrayList<Taken> taken = new ArrayList<>();
        boolean removed = true;
        try {
            for (MinionSellPlanner.Take take : plan.takes()) {
                Slot slot = byId.get(take.id());
                if (slot == null || !takeFrom(slot, take, taken)) {
                    removed = false;
                    break;
                }
            }
        } catch (RuntimeException ex) {
            removed = false;
            logger.log(Level.WARNING, "minion sell remove failed owner=" + owner, ex);
        }
        if (!removed) {
            if (undoPreserving(taken)) {
                journal.delete(opId);
            } else {
                journal.markQuarantined(pending, "RESTORE_FAILED");
                logger.warning("minion sell restore incomplete; quarantined op=" + opId);
            }
            paying.remove(opId);
            return false;
        }
        SellJournal.Pending unverified =
                pending.withState(SellJournal.State.REMOVED_UNVERIFIED, SellJournal.REASON_NONE);
        if (!journal.write(unverified)) {
            journal.markQuarantined(unverified, "WRITE_FAILED");
            logger.warning("minion sell REMOVED_UNVERIFIED write failed; quarantined op=" + opId);
            paying.remove(opId);
            return true;
        }
        requestSaveProof(unverified, ledger, plan);
        return true;
    }

    /** Phase 3 proof: disk {@code .mca} read-back via the shared verifier, then payment. */
    private void requestSaveProof(
            SellJournal.Pending pending, Ledger ledger, MinionSellPlanner.Plan plan) {
        String opId = pending.operationId();
        verifyDiskImage(
                pending,
                pending.afterSlotFingerprints(),
                (proofOk, proof) -> {
                    if (Boolean.TRUE.equals(proofOk)) {
                        // verifyDiskImage already matched op/world/chunk/position and the
                        // after-image fingerprint digest; persist its proof id.
                        if (proof == null || !SellJournal.isSaveProofId(proof.saveProofId())) {
                            quarantine(pending, "PROOF_MISSING");
                            paying.remove(opId);
                            return;
                        }
                        SellJournal.Pending confirmed =
                                pending.withState(
                                        SellJournal.State.REMOVED_CONFIRMED,
                                        proof.saveProofId(),
                                        SellJournal.REASON_NONE);
                        if (!journal.write(confirmed)) {
                            journal.markQuarantined(confirmed, "WRITE_FAILED");
                            logger.warning("minion sell REMOVED_CONFIRMED write failed op=" + opId);
                            paying.remove(opId);
                            return;
                        }
                        sendPayment(confirmed, ledger, plan);
                    } else if (Boolean.FALSE.equals(proofOk)) {
                        quarantine(pending, "PROOF_MISMATCH");
                        paying.remove(opId);
                    } else {
                        // Verifier/world unavailable right now: stay REMOVED_UNVERIFIED. The
                        // next recovery pass quarantines it rather than ever paying unproven.
                        logger.warning("minion sell save proof unavailable op=" + opId);
                        paying.remove(opId);
                    }
                });
    }

    // ---------------------------------------------------------------------------------------------
    // Core payment + reconciliation
    // ---------------------------------------------------------------------------------------------

    private void sendPayment(
            SellJournal.Pending pending, Ledger ledger, MinionSellPlanner.Plan plan) {
        String opId = pending.operationId();
        CurrencyId currencyId;
        try {
            currencyId = new CurrencyId(pending.currencyId());
        } catch (RuntimeException ex) {
            logger.warning("minion sell bad currency op=" + opId);
            handlePostFailure(pending, ledger, plan, null, ex);
            return;
        }
        CompletableFuture<CurrencyService.PostingResult> future;
        try {
            future =
                    ledger.currency.postSourceRewardAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(opId),
                                    new PlayerId(pending.owner().toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, pending.amountMinor()),
                                    ledger.context,
                                    "minion_sell"));
        } catch (RuntimeException | LinkageError ex) {
            handlePostFailure(pending, ledger, plan, null, ex);
            return;
        }
        if (future == null) {
            handlePostFailure(pending, ledger, plan, null, new IllegalStateException("null posting future"));
            return;
        }
        future.whenComplete(
                (result, error) -> {
                    if (!runOnMain(
                            () -> {
                                if (error == null && result != null && result.errorCode() == FuguErrorCode.OK) {
                                    onPaid(pending, ledger, plan, result);
                                } else {
                                    handlePostFailure(pending, ledger, plan, result, error);
                                }
                            })) {
                        paying.remove(opId);
                    }
                });
    }

    private void onPaid(
            SellJournal.Pending pending,
            Ledger ledger,
            MinionSellPlanner.Plan plan,
            CurrencyService.PostingResult result) {
        SellJournal.Pending paid =
                pending.withState(SellJournal.State.PAID_PENDING_CLEANUP, SellJournal.REASON_NONE);
        if (!journal.write(paid)) {
            // Disk still says REMOVED_CONFIRMED; recovery re-derives COMMITTED via inspect and
            // re-enters cleanup. Proceeding in-memory is safe (all cleanup steps idempotent).
            logger.warning("minion sell PAID_PENDING_CLEANUP write failed op=" + pending.operationId());
        }
        logger.info(
                "minion_sell owner="
                        + pending.owner()
                        + " minor="
                        + pending.amountMinor()
                        + " op="
                        + pending.operationId()
                        + " replay="
                        + result.replay());
        cleanupAfterPayment(paid, plan, ledger);
    }

    /**
     * Payment failed or its outcome is unknown: reconcile against the Core ledger before any
     * further action. Committed → cleanup; fenced after proven removal → quarantine; absent with
     * proven removal → hold for idempotent resend at recovery; lookup failure → hold.
     */
    private void handlePostFailure(
            SellJournal.Pending pending,
            Ledger ledger,
            MinionSellPlanner.Plan plan,
            CurrencyService.PostingResult result,
            Throwable error) {
        String opId = pending.operationId();
        logger.warning(
                "minion_sell failed owner="
                        + pending.owner()
                        + " op="
                        + opId
                        + " code="
                        + (result == null ? "error" : result.errorCode())
                        + (error == null ? "" : " err=" + error.getMessage()));
        inspectOperation(
                pending,
                ledger,
                (inspection, inspectError) -> {
                    boolean handedOff = false;
                    try {
                        if (inspectError instanceof IllegalArgumentException) {
                            quarantine(pending, "BAD_CONTRACT");
                            return;
                        }
                        if (inspection == null || inspectError != null) {
                            return; // HOLD: journal stays REMOVED_CONFIRMED for recovery resend.
                        }
                        // Removal was disk-proven this session (afterProofConfirmed = true).
                        RecoveryAction action =
                                classifyRecovery(pending, inspection.ledgerStatus(), true, false);
                        switch (action) {
                            case CLEANUP_AFTER_PAYMENT -> {
                                SellJournal.Pending paid =
                                        pending.withState(
                                                SellJournal.State.PAID_PENDING_CLEANUP, "NONE");
                                if (!journal.write(paid)) {
                                    logger.warning(
                                            "minion sell PAID_PENDING_CLEANUP write failed op=" + opId);
                                }
                                handedOff = true;
                                cleanupAfterPayment(paid, plan, ledger);
                            }
                            case QUARANTINE -> quarantine(
                                    pending,
                                    inspection.ledgerStatus()
                                                    == OperationInspectionResult.OperationLedgerStatus
                                                            .ABORTED_FENCED
                                            ? "CORE_FENCED_AFTER_REMOVAL"
                                            : "CORE_CONTRADICTORY");
                            default -> {
                                // ABSENT_STILL_POSSIBLE (resend deferred to recovery) /
                                // LOOKUP_UNAVAILABLE: hold without deleting or re-paying here.
                            }
                        }
                    } finally {
                        if (!handedOff) {
                            paying.remove(opId);
                        }
                    }
                });
    }

    private void inspectOperation(
            SellJournal.Pending pending,
            Ledger ledger,
            BiConsumer<OperationInspectionResult, Throwable> onMain) {
        String opId = pending.operationId();
        OperationService operations = operationService();
        if (operations == null) {
            onMain.accept(null, null);
            return;
        }
        ExpectedOperationContract contract;
        try {
            contract = minionContract(pending);
        } catch (IllegalArgumentException ex) {
            onMain.accept(null, ex);
            return;
        }
        CompletableFuture<OperationInspectionResult> future;
        try {
            future =
                    operations.inspectOperationByIdempotencyKeyAsync(
                            new OperationService.OperationInspectionRequest(contract, ledger.context));
        } catch (RuntimeException | LinkageError ex) {
            onMain.accept(null, ex);
            return;
        }
        if (future == null) {
            onMain.accept(null, null);
            return;
        }
        future.whenComplete(
                (inspection, error) -> {
                    if (!runOnMain(() -> onMain.accept(inspection, error))) {
                        logger.warning("minion sell inspect callback dropped op=" + opId);
                        paying.remove(opId);
                    }
                });
    }

    // ---------------------------------------------------------------------------------------------
    // Post-payment cleanup: trade log -> owner book -> journal deletion (all-points match)
    // ---------------------------------------------------------------------------------------------

    private void cleanupAfterPayment(
            SellJournal.Pending pending, MinionSellPlanner.Plan plan, Ledger ledger) {
        String opId = pending.operationId();
        boolean wasCounted = book.counted(pending.owner(), pending.dayKey(), opId);
        if (book.tradeLogged(opId) || pending.sales().isEmpty()) {
            finishBookStep(pending, plan, ledger, wasCounted);
            return;
        }
        MinionTradeLog tradeLog = tradeLog();
        ArrayList<CompletableFuture<Boolean>> futures = new ArrayList<>();
        for (int i = 0; i < pending.sales().size(); i++) {
            futures.add(tradeLog.recordDurableAsync(opId, i, pending.sales().get(i)));
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .whenComplete(
                        (ignored, error) -> {
                            if (!runOnMain(
                                    () -> {
                                        boolean allTrue = error == null;
                                        if (allTrue) {
                                            for (CompletableFuture<Boolean> f : futures) {
                                                Boolean value =
                                                        f.isCompletedExceptionally() || f.isCancelled()
                                                                ? null
                                                                : f.join();
                                                if (!Boolean.TRUE.equals(value)) {
                                                    allTrue = false;
                                                    break;
                                                }
                                            }
                                        }
                                        if (!allTrue) {
                                            // recordDurableAsync collapses SQL/fingerprint/validation
                                            // failures to false; the batch stays PAID_PENDING_CLEANUP
                                            // (preserved evidence, idempotent retry at recovery)
                                            // instead of being deleted or double-paid.
                                            logger.warning(
                                                    "minion sell trade log not durable; holding op=" + opId);
                                            paying.remove(opId);
                                            return;
                                        }
                                        finishBookStep(pending, plan, ledger, wasCounted);
                                    })) {
                                paying.remove(opId);
                            }
                        });
    }

    private void finishBookStep(
            SellJournal.Pending pending, MinionSellPlanner.Plan plan, Ledger ledger, boolean wasCounted) {
        String opId = pending.operationId();
        try {
            boolean marked =
                    book.addSpentAndMarkTradeLogged(
                            pending.owner(), pending.dayKey(), opId, pending.amountMinor());
            if (!marked) {
                logger.warning("minion sell owner book marker refused op=" + opId);
                return;
            }
            if (!book.save(bookFile)) {
                logger.warning("minion sell owner book not saved; holding op=" + opId);
                return;
            }
            journal.delete(opId);
            if (wasCounted) {
                return;
            }
            var player = Bukkit.getPlayer(pending.owner());
            if (player == null || !player.isOnline()) {
                return;
            }
            String coins = MinionPriceMath.formatMinor(pending.amountMinor(), ledger.scale);
            if (plan != null && !plan.empty()) {
                player.sendMessage(
                        MinionTexts.summary(
                                intervalMinutes,
                                itemName(plan.primaryMaterial()),
                                plan.moreThanOneKind(),
                                coins));
            } else {
                player.sendMessage(MinionTexts.arrived(coins));
            }
        } finally {
            paying.remove(opId);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Disk save-proof verification (shared WorldChunkSaveVerifier)
    // ---------------------------------------------------------------------------------------------

    /**
     * Verifies one disk image (before or after fingerprints) for this batch. The callback runs on
     * the main thread with {@code true} (exact read-back match), {@code false} (chunk read but
     * image mismatch), or {@code null} (verifier/world unavailable — temporary hold); the matched
     * {@link WorldChunkSaveVerifier.SaveProof} is passed along (null unless {@code true}).
     */
    private void verifyDiskImage(
            SellJournal.Pending pending,
            Map<Integer, String> imageBySlot,
            BiConsumer<Boolean, WorldChunkSaveVerifier.SaveProof> onMain) {
        String opId = pending.operationId();
        WorldChunkSaveVerifier verifier = chunkVerifier();
        if (verifier == null || imageBySlot == null || imageBySlot.isEmpty()) {
            onMain.accept(null, null);
            return;
        }
        World world;
        try {
            world = Bukkit.getWorld(pending.worldName());
        } catch (RuntimeException ex) {
            onMain.accept(null, null);
            return;
        }
        if (world == null) {
            onMain.accept(null, null);
            return;
        }
        try {
            if (!world.isChunkLoaded(pending.chunkX(), pending.chunkZ())) {
                world.getChunkAt(pending.chunkX(), pending.chunkZ());
            }
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "minion sell chunk load failed op=" + opId, ex);
            onMain.accept(null, null);
            return;
        }
        WorldChunkSaveVerifier.ChunkSaveRequest request;
        try {
            request =
                    new WorldChunkSaveVerifier.ChunkSaveRequest(
                            opId,
                            pending.worldName(),
                            pending.chunkX(),
                            pending.chunkZ(),
                            pending.chestPos(),
                            imageBySlot);
        } catch (RuntimeException ex) {
            onMain.accept(Boolean.FALSE, null);
            return;
        }
        String expectedImageSha = Sha256.hexOfUtf8(canonicalFingerprintsString(imageBySlot));
        CompletableFuture<Optional<WorldChunkSaveVerifier.SaveProof>> future;
        try {
            future = verifier.verifyChunkSaveAsync(request);
        } catch (RuntimeException | LinkageError ex) {
            logger.log(Level.WARNING, "minion sell save verify submit failed op=" + opId, ex);
            onMain.accept(null, null);
            return;
        }
        if (future == null) {
            onMain.accept(null, null);
            return;
        }
        future.whenComplete(
                (proofOpt, error) -> {
                    if (!runOnMain(
                            () -> {
                                if (error != null || proofOpt == null) {
                                    onMain.accept(null, null);
                                    return;
                                }
                                if (proofOpt.isEmpty()) {
                                    onMain.accept(Boolean.FALSE, null);
                                    return;
                                }
                                WorldChunkSaveVerifier.SaveProof proof = proofOpt.get();
                                boolean matches =
                                        opId.equals(proof.opId())
                                                && pending.worldName().equals(proof.worldName())
                                                && pending.chunkX() == proof.chunkX()
                                                && pending.chunkZ() == proof.chunkZ()
                                                && pending.chestPos().equals(proof.chestPos())
                                                && expectedImageSha.equals(
                                                        proof.afterSlotFingerprintsSha256())
                                                && SellJournal.isSaveProofId(proof.saveProofId());
                                onMain.accept(matches, matches ? proof : null);
                            })) {
                        paying.remove(opId);
                    }
                });
    }

    private void quarantine(SellJournal.Pending pending, String reasonCode) {
        journal.markQuarantined(pending, reasonCode);
        logger.warning(
                "minion sell quarantined op=" + pending.operationId() + " reason=" + reasonCode);
    }

    // ---------------------------------------------------------------------------------------------
    // Removal helpers
    // ---------------------------------------------------------------------------------------------

    private boolean takeFrom(Slot slot, MinionSellPlanner.Take take, List<Taken> taken) {
        ItemStack stack = slot.inventory.getItem(slot.index);
        if (stack == null || stack.getType().isAir() || stack.getAmount() < take.count()) {
            return false;
        }
        if (!stack.getType().getKey().toString().equals(take.materialKey())) {
            return false;
        }
        ItemStack removed = stack.clone();
        removed.setAmount(take.count());
        int left = stack.getAmount() - take.count();
        if (left <= 0) {
            slot.inventory.setItem(slot.index, null);
        } else {
            stack.setAmount(left);
            slot.inventory.setItem(slot.index, stack);
        }
        taken.add(new Taken(slot.inventory, slot.index, slot.dropAt, removed));
        return true;
    }

    /**
     * Restores taken stacks to their exact slots (pre-payment failure only). Leftovers go to any
     * empty slot in the same inventory — never to the ground. Returns false when anything could
     * not be placed back (caller quarantines the batch).
     */
    private boolean undoPreserving(List<Taken> taken) {
        boolean allPlaced = true;
        for (int i = taken.size() - 1; i >= 0; i--) {
            Taken item = taken.get(i);
            try {
                ItemStack now = item.inventory.getItem(item.index);
                if (now == null || now.getType().isAir()) {
                    item.inventory.setItem(item.index, item.stack);
                    continue;
                }
                Map<Integer, ItemStack> leftover = item.inventory.addItem(item.stack);
                for (ItemStack rest : leftover.values()) {
                    if (!placeInEmptySlot(item.inventory, rest)) {
                        allPlaced = false;
                        logger.warning(
                                "minion sell restore leftover held material="
                                        + rest.getType()
                                        + " amount="
                                        + rest.getAmount());
                    }
                }
            } catch (RuntimeException ex) {
                allPlaced = false;
                logger.log(Level.WARNING, "minion sell restore failed", ex);
            }
        }
        return allPlaced;
    }

    private boolean placeInEmptySlot(Inventory inventory, ItemStack stack) {
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack current = inventory.getItem(i);
            if (current == null || current.getType().isAir()) {
                inventory.setItem(i, stack);
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------------------------------------
    // Scan
    // ---------------------------------------------------------------------------------------------

    private Map<UUID, List<Slot>> scan(MinionPriceMath.ShopRates rates) {
        AxMinionsAPI api = AxMinionsAPI.getINSTANCE();
        if (api == null || api.getMinions() == null) {
            return Map.of();
        }
        HashMap<UUID, List<Slot>> byOwner = new HashMap<>();
        HashSet<String> seenChests = new HashSet<>();
        ArrayList<Minion> minions = new ArrayList<>();
        for (Minion minion : api.getMinions()) {
            if (minion != null) {
                minions.add(minion);
            }
        }
        for (Minion minion : minions) {
            try {
                scanOne(minion, rates, byOwner, seenChests);
            } catch (RuntimeException ex) {
                logger.log(Level.FINE, "minion scan skipped", ex);
            }
        }
        return byOwner;
    }

    private void scanOne(
            Minion minion,
            MinionPriceMath.ShopRates rates,
            Map<UUID, List<Slot>> byOwner,
            Set<String> seenChests) {
        if (minion.getType() == null || "seller".equalsIgnoreCase(minion.getType().getName())) {
            return;
        }
        UUID owner = minion.getOwnerUUID();
        if (owner == null || !book.enabled(owner)) {
            return;
        }
        Location chest = minion.getLinkedChest();
        Inventory inventory = minion.getLinkedInventory();
        if (chest == null || chest.getWorld() == null || inventory == null) {
            return;
        }
        // Design §7.3 Phase 1: only a loaded chunk backed by a real Container is ever processed;
        // unloaded chunks and detached/virtual inventories are skipped entirely.
        if (!chest.getWorld().isChunkLoaded(chest.getBlockX() >> 4, chest.getBlockZ() >> 4)) {
            return;
        }
        if (!(chest.getBlock().getState() instanceof Container)) {
            return;
        }
        String chestKey = chestKey(inventory, chest);
        if (!seenChests.add(chestKey)) {
            return;
        }
        List<Slot> slots = byOwner.computeIfAbsent(owner, id -> new ArrayList<>());
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack == null || MinionStackRules.skip(stack)) {
                continue;
            }
            String materialKey = stack.getType().getKey().toString();
            boolean zeroEnchantBonus =
                    MinionStackRules.isGachaPrizeItem(stack) || MinionStackRules.isTraderBought(stack);
            int[] enchantLevels =
                    zeroEnchantBonus ? new int[0] : MinionStackRules.enchantLevelList(stack);
            long enchantBonusMinor =
                    zeroEnchantBonus
                            ? 0L
                            : MinionPriceMath.enchantBonusMinor(
                                    enchantLevels,
                                    rates.enchantBase(),
                                    rates.enchantCapMajor(),
                                    rates.scale());
            long unit =
                    MinionPriceMath.unitSellMinor(
                            rates, oracleMajor(materialKey), enchantLevels, zeroEnchantBonus);
            if (unit < 1L) {
                continue;
            }
            // The disk verifier proves one block entity at a time: for a double chest the
            // combined index maps to (half block entity, half-local slot 0..26).
            int batchSlot = i;
            Location batchChest = chest;
            DoubleChestInventory dci = doubleChestInventory(inventory);
            if (dci != null && inventory.getSize() > 27) {
                if (i < 27) {
                    Location left = sideLocation(dci.getLeftSide());
                    if (left != null) {
                        batchChest = left;
                    }
                } else {
                    Location right = sideLocation(dci.getRightSide());
                    if (right != null) {
                        batchChest = right;
                    }
                    batchSlot = i - 27;
                }
            }
            slots.add(
                    new Slot(
                            chestKey + "|" + i,
                            inventory,
                            i,
                            chest,
                            batchSlot,
                            batchChest,
                            materialKey,
                            unit,
                            enchantBonusMinor,
                            stack.getAmount()));
        }
    }

    private Double oracleMajor(String materialKey) {
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle == null) {
            return null;
        }
        return oracle.getQuote(materialKey).map(PriceOracleService.Quote::price).orElse(null);
    }

    private Ledger ledger() {
        CurrencyService currency = Bukkit.getServicesManager().load(CurrencyService.class);
        ControlPlaneService plane = Bukkit.getServicesManager().load(ControlPlaneService.class);
        if (currency == null || plane == null) {
            return null;
        }
        ControlPlaneService.StatusResult status = plane.status();
        if (status.localState() != CoreLocalState.ACTIVE || status.adoptedContext().isEmpty()) {
            return null;
        }
        MinionPriceMath.ShopRates rates = ShopRatesReader.rates(plugin);
        int scale = rates == null ? 2 : rates.scale();
        String currencyId = ShopRatesReader.currencyId(plugin, fallbackCurrencyId);
        return new Ledger(currency, status.adoptedContext().get(), scale, currencyId);
    }

    private Component itemName(String materialKey) {
        Material material = Material.matchMaterial(materialKey);
        if (material == null) {
            return Component.text(materialKey);
        }
        return Component.translatable(material.translationKey());
    }

    // ---------------------------------------------------------------------------------------------
    // Service wiring helpers (wired at enable; ServicesManager fallback for late registration)
    // ---------------------------------------------------------------------------------------------

    private PrincipalHandle principal() {
        if (principalSupplier == null) {
            return null;
        }
        try {
            return principalSupplier.get();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private OperationAuthorizationService authorizationService() {
        if (wiredAuthorization != null) {
            return wiredAuthorization;
        }
        return loadService(OperationAuthorizationService.class);
    }

    private OperationService operationService() {
        if (wiredOperations != null) {
            return wiredOperations;
        }
        return loadService(OperationService.class);
    }

    private WorldChunkSaveVerifier chunkVerifier() {
        if (wiredVerifier != null) {
            return wiredVerifier;
        }
        return loadService(WorldChunkSaveVerifier.class);
    }

    private MinionTradeLog tradeLog() {
        if (wiredTradeLog != null) {
            return wiredTradeLog;
        }
        if (fallbackTradeLog == null) {
            fallbackTradeLog = new MinionTradeLog(plugin, loadService(ItemTradeLogService.class));
        }
        return fallbackTradeLog;
    }

    private <T> T loadService(Class<T> type) {
        try {
            return Bukkit.getServicesManager().load(type);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private boolean runOnMain(Runnable runnable) {
        try {
            if (!plugin.isEnabled()) {
                logger.warning("minion sell callback while disabled");
                return false;
            }
            Bukkit.getScheduler().runTask(plugin, runnable);
            return true;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "minion sell callback schedule failed", ex);
            return false;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Pure decision / fingerprint helpers (unit-tested without a server)
    // ---------------------------------------------------------------------------------------------

    /** Recovery verdicts for a disk-confirmed batch (design §7.3 recovery table). */
    enum RecoveryAction {
        SKIP_NOT_DRIVABLE,
        CLEANUP_AFTER_PAYMENT,
        RESEND_PAYMENT,
        ABORT_THEN_DELETE,
        DELETE_FENCED_WITH_ITEMS_PRESENT,
        QUARANTINE,
        HOLD
    }

    static RecoveryAction classifyRecovery(
            SellJournal.Pending pending,
            OperationInspectionResult.OperationLedgerStatus ledgerStatus,
            boolean afterProofConfirmed,
            boolean beforeImageConfirmed) {
        if (pending == null
                || pending.state() == SellJournal.State.PREPARING
                || pending.state() == SellJournal.State.REMOVED_UNVERIFIED
                || pending.state() == SellJournal.State.QUARANTINED) {
            return RecoveryAction.SKIP_NOT_DRIVABLE;
        }
        if (ledgerStatus == null) {
            return RecoveryAction.HOLD;
        }
        return switch (ledgerStatus) {
            case COMMITTED_VERIFIED -> pending.hasConfirmedProof() && afterProofConfirmed
                    ? RecoveryAction.CLEANUP_AFTER_PAYMENT
                    : RecoveryAction.QUARANTINE;
            case ABORTED_FENCED -> beforeImageConfirmed
                    ? RecoveryAction.DELETE_FENCED_WITH_ITEMS_PRESENT
                    : RecoveryAction.QUARANTINE;
            case ABSENT_STILL_POSSIBLE -> beforeImageConfirmed
                    ? RecoveryAction.ABORT_THEN_DELETE
                    : afterProofConfirmed ? RecoveryAction.RESEND_PAYMENT : RecoveryAction.QUARANTINE;
            case CONTRADICTORY_OR_CORRUPT -> RecoveryAction.QUARANTINE;
            case LOOKUP_UNAVAILABLE -> RecoveryAction.HOLD;
        };
    }

    static ExpectedOperationContract minionContract(SellJournal.Pending pending) {
        Objects.requireNonNull(pending, "pending");
        return ExpectedOperationContract.minionSellSource(
                pending.operationId(),
                pending.owner().toString(),
                pending.currencyId(),
                pending.amountMinor());
    }

    static boolean isSaveProofId(String value) {
        return SellJournal.isSaveProofId(value);
    }

    static String chestPosOf(Location loc) {
        return loc.getBlockX() + "," + loc.getBlockY() + "," + loc.getBlockZ();
    }

    /** Canonical {@code slot=fp;slot=fp} string (slots ascending), verifier-compatible. */
    static String canonicalFingerprintsString(Map<Integer, String> fingerprintsBySlot) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, String> entry : new TreeMap<>(fingerprintsBySlot).entrySet()) {
            if (sb.length() > 0) {
                sb.append(';');
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }

    /**
     * Canonical slot fingerprint hex — the exact tuple {@code CanonicalSlotFingerprint} hashes on
     * the live side, replicated here because {@code fugu-minion-bridge} must not depend on {@code
     * fugu-core-plugin}. Field names/values mirror the Core tuple byte-for-byte.
     */
    static String slotFingerprintHex(
            int slot,
            String materialKey,
            int amount,
            String claimAttemptId,
            String traderEquipmentKey,
            String boardSize,
            String boardInstrument,
            String dummyOriginId,
            String customPdcSha256) {
        Map<String, Object> tuple = new LinkedHashMap<>();
        tuple.put("slot", (long) slot);
        tuple.put("material", materialKey == null ? "" : materialKey);
        tuple.put("amount", (long) amount);
        tuple.put("claim_attempt_id", claimAttemptId == null ? "" : claimAttemptId);
        tuple.put("trader_equipment", traderEquipmentKey == null ? "" : traderEquipmentKey);
        tuple.put("board_size", boardSize == null ? "" : boardSize);
        tuple.put("board_instrument", boardInstrument == null ? "" : boardInstrument);
        tuple.put("dummy_origin_id", dummyOriginId == null ? "" : dummyOriginId);
        tuple.put(
                "custom_pdc_sha256",
                customPdcSha256 == null ? Sha256.hexOfUtf8("") : customPdcSha256);
        return Sha256.hexOfUtf8(CanonicalJson.encode(tuple));
    }

    static String emptySlotFingerprint(int slot) {
        return slotFingerprintHex(slot, "", 0, "", "", "", "", "", Sha256.hexOfUtf8(""));
    }

    static String slotFingerprintOf(int slot, ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return emptySlotFingerprint(slot);
        }
        Map<String, String> pdcStrings = Map.of();
        String customPdcSha = Sha256.hexOfUtf8("");
        ItemMeta meta = null;
        try {
            meta = stack.getItemMeta();
        } catch (RuntimeException ignored) {
            meta = null;
        }
        if (meta != null) {
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdcStrings = snapshotStrings(pdc);
            customPdcSha = customPdcFingerprintSha256(snapshotScalars(pdc));
        }
        return slotFingerprintHex(
                slot,
                stack.getType().getKey().toString(),
                stack.getAmount(),
                pdcStrings.getOrDefault("fugu:claim_attempt_id", ""),
                pdcStrings.getOrDefault("fugu:trader_equipment", ""),
                pdcStrings.getOrDefault("fugumarket:board_item_size", ""),
                pdcStrings.getOrDefault("fugumarket:board_item_instrument", ""),
                pdcStrings.getOrDefault("fugucombat:dummy_origin_id", ""),
                customPdcSha);
    }

    static String predictedAfterFingerprint(int slot, ItemStack before, int takenCount) {
        if (before == null || before.getType().isAir() || takenCount >= before.getAmount()) {
            return emptySlotFingerprint(slot);
        }
        ItemStack after = before.clone();
        after.setAmount(before.getAmount() - takenCount);
        return slotFingerprintOf(slot, after);
    }

    private static Map<String, String> snapshotStrings(PersistentDataContainer pdc) {
        Map<String, String> out = new LinkedHashMap<>();
        if (pdc == null) {
            return out;
        }
        try {
            for (org.bukkit.NamespacedKey key : pdc.getKeys()) {
                String value = getStringOrNull(pdc, key);
                if (value != null) {
                    out.put(key.toString(), value);
                }
            }
        } catch (RuntimeException ignored) {
            return out;
        }
        return out;
    }

    private static Map<String, String> snapshotScalars(PersistentDataContainer pdc) {
        Map<String, String> out = new LinkedHashMap<>();
        if (pdc == null) {
            return out;
        }
        try {
            for (org.bukkit.NamespacedKey key : pdc.getKeys()) {
                String value = readScalarString(pdc, key);
                if (value != null) {
                    out.put(key.toString(), value);
                }
            }
        } catch (RuntimeException ignored) {
            return out;
        }
        return out;
    }

    private static String getStringOrNull(PersistentDataContainer pdc, org.bukkit.NamespacedKey key) {
        try {
            return pdc.get(key, PersistentDataType.STRING);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String readScalarString(PersistentDataContainer pdc, org.bukkit.NamespacedKey key) {
        String s = getStringOrNull(pdc, key);
        if (s != null) {
            return s;
        }
        Byte b = (Byte) getTypedOrNull(pdc, key, PersistentDataType.BYTE);
        if (b != null) {
            return Byte.toString(b);
        }
        Integer i = (Integer) getTypedOrNull(pdc, key, PersistentDataType.INTEGER);
        if (i != null) {
            return Integer.toString(i);
        }
        Long l = (Long) getTypedOrNull(pdc, key, PersistentDataType.LONG);
        if (l != null) {
            return Long.toString(l);
        }
        Double d = (Double) getTypedOrNull(pdc, key, PersistentDataType.DOUBLE);
        if (d != null) {
            return Double.toString(d);
        }
        Float f = (Float) getTypedOrNull(pdc, key, PersistentDataType.FLOAT);
        if (f != null) {
            return Float.toString(f);
        }
        Short sh = (Short) getTypedOrNull(pdc, key, PersistentDataType.SHORT);
        if (sh != null) {
            return Short.toString(sh);
        }
        return key.getKey().toLowerCase(java.util.Locale.ROOT);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object getTypedOrNull(
            PersistentDataContainer pdc, org.bukkit.NamespacedKey key, PersistentDataType type) {
        try {
            return pdc.get(key, type);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String customPdcFingerprintSha256(Map<String, String> scalarByNamespacedKey) {
        if (scalarByNamespacedKey == null || scalarByNamespacedKey.isEmpty()) {
            return Sha256.hexOfUtf8("");
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : new TreeMap<>(scalarByNamespacedKey).entrySet()) {
            sb.append(entry.getKey()).append('=').append(entry.getValue() == null ? "" : entry.getValue()).append('\n');
        }
        return Sha256.hexOfUtf8(sb.toString());
    }

    // ---------------------------------------------------------------------------------------------
    // Chest identity + planner helpers (unchanged behaviour)
    // ---------------------------------------------------------------------------------------------

    static String chestKey(Inventory inventory, Location chest) {
        if (inventory != null) {
            try {
                DoubleChestInventory dci = doubleChestInventory(inventory);
                if (dci != null) {
                    Location left = sideLocation(dci.getLeftSide());
                    Location right = sideLocation(dci.getRightSide());
                    if (left != null && right != null) {
                        String a = blockKey(left);
                        String b = blockKey(right);
                        return a.compareTo(b) <= 0 ? a + "&" + b : b + "&" + a;
                    }
                    if (left != null) {
                        return blockKey(left);
                    }
                    if (right != null) {
                        return blockKey(right);
                    }
                }
            } catch (RuntimeException ignored) {
                // Fall back to the linked block coordinate if a half-unloaded double chest throws.
            }
        }
        return blockKey(chest);
    }

    private static DoubleChestInventory doubleChestInventory(Inventory inventory) {
        if (inventory instanceof DoubleChestInventory dci) {
            return dci;
        }
        InventoryHolder holder = inventory.getHolder(false);
        if (holder instanceof DoubleChest dc && dc.getInventory() instanceof DoubleChestInventory dci) {
            return dci;
        }
        return null;
    }

    private static Location sideLocation(Inventory side) {
        if (side == null) {
            return null;
        }
        try {
            Location direct = side.getLocation();
            if (direct != null && direct.getWorld() != null) {
                return direct;
            }
        } catch (RuntimeException ignored) {
            // Try holder below.
        }
        try {
            return holderLocation(side.getHolder(false));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Location holderLocation(InventoryHolder holder) {
        Location loc = null;
        if (holder instanceof BlockState state) {
            loc = state.getLocation();
        } else if (holder != null && holder.getInventory() != null) {
            loc = holder.getInventory().getLocation();
        }
        return loc != null && loc.getWorld() != null ? loc : null;
    }

    private static String blockKey(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return "unknown|0|0|0";
        }
        return loc.getWorld().getUID()
                + "|"
                + loc.getBlockX()
                + "|"
                + loc.getBlockY()
                + "|"
                + loc.getBlockZ();
    }

    static boolean shouldRecordTradeLog(long enchantBonusMinor) {
        return enchantBonusMinor <= 0L;
    }

    static List<SellJournal.Sale> filterOracleEligibleSales(
            MinionSellPlanner.Plan plan, Map<String, Long> enchantBonusBySlotId) {
        if (plan == null || plan.empty()) {
            return List.of();
        }
        ArrayList<SellJournal.Sale> sales = new ArrayList<>();
        for (MinionSellPlanner.Take take : plan.takes()) {
            long bonus =
                    enchantBonusBySlotId == null
                            ? 0L
                            : enchantBonusBySlotId.getOrDefault(take.id(), 0L);
            if (shouldRecordTradeLog(bonus)) {
                sales.add(new SellJournal.Sale(take.materialKey(), take.count(), take.minor()));
            }
        }
        return sales;
    }

    private record Slot(
            String id,
            Inventory inventory,
            int index,
            Location dropAt,
            int batchSlot,
            Location batchChest,
            String materialKey,
            long unitMinor,
            long enchantBonusMinor,
            int amount) {}

    private record Taken(Inventory inventory, int index, Location dropAt, ItemStack stack) {}

    private record Ledger(CurrencyService currency, ControlContext context, int scale, String currencyId) {}
}
