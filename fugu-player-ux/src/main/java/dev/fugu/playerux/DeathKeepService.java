package dev.fugu.playerux;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Pay + reclaim selected escrow items (D-035).
 *
 * <p>B-271 §8.5 (revised): every payment is a journaled parent operation bound to the escrow
 * store generation, with stage child ops (§8.1). {@code beginPay} fixes both ledger generations,
 * the OPEN row and the selected-items hash (fsynced ACCEPTED → PROCESSING on the parent), then
 * journals a {@code PAY_CHARGE} child (own fixed charge key, durable PROCESSING) before the
 * single charge send. The charge callback revalidates parent/child state, generation, both
 * ledgers and the selection hash on the main thread: only then may delivery start, and delivery
 * is confirmed only from effective movement evidence (inventory/drop results) matched against
 * the escrow close save under the same op — a pre-stamped PDC receipt is never proof. A charge
 * alone never justifies a refund: compensation runs only when the items are confirmed
 * undelivered, through a separate {@code PAY_COMPENSATION} child op (separate fixed key, durable
 * PROCESSING, single send); the refunded message is sent only after that child CONFIRMED and the
 * parent was recorded {@code COMPENSATED}. Any unknown stage holds the parent UNKNOWN with the
 * store held, no reissue and no success claim.
 */
public final class DeathKeepService {
    enum PostChargeDecision {
        FAILED_NO_REFUND,
        REFUND_EXPIRED,
        REFUND_PLAYER_UNAVAILABLE,
        REFUND_ALREADY_SETTLED,
        REFUND_BLOCKED,
        /** Items were already provided (escrow CLOSED by expiry-drop/other op): never refund (P2-5). */
        ALREADY_PROVIDED_NO_REFUND,
        DELIVER
    }

    static final String BLOCKED_MESSAGE = "保管データの読込が不完全なため操作できません";
    static final String HELD_MESSAGE = "保管データが保留中のため操作できません（運営の確認が必要です）";
    static final String BAG_BLOCKED_MESSAGE = "バッグ台帳が利用できないため操作できません";
    static final String REFUND_UNKNOWN_MESSAGE = "返金結果を確認できませんでした（運営の確認まで保留されます）";
    /** Charge-outcome UNKNOWN notice: never claims insufficient balance (no such proof exists). */
    static final String CHARGE_UNKNOWN_MESSAGE = "決済結果を確認できませんでした（運営の確認まで保留されます）";

    private static final NamespacedKey DELIVERY_RECEIPT_KEY =
            NamespacedKey.fromString("fugu_deathkeep:op_id");

    /**
     * Production economy bridge; tests install a fake through {@code economyBridgeForTest}.
     * Charges use the legacy-route three-value outcome ({@code EconomyClient.ChargeOutcome} via
     * {@code chargeSinkOutcomeAsync}): DeathKeep is a non-Pet caller, so it deliberately does
     * not require strict serialized-handoff proof — only {@code CHARGED} may proceed to
     * delivery, {@code EXPLICIT_REJECTED} (provably zero posts) denies, and {@code UNKNOWN}
     * holds the journaled op without denying, delivering or refunding.
     */
    interface EconomyBridge {
        void charge(
                UUID playerId,
                long minor,
                String reason,
                String idemSuffix,
                Consumer<EconomyClient.ChargeOutcome> callback);

        CompletableFuture<Boolean> refund(UUID playerId, long minor, String reason, String idemSuffix);
    }

    /**
     * Effective-delivery evidence (§8.5): only movement the game actually accepted counts —
     * inventory-accepted amounts plus leftover amounts whose ground drop spawned an item entity.
     * {@code effectiveComplete} requires every expected item to be effectively moved.
     */
    record DeliveryOutcome(boolean effectiveComplete, int effectiveItems, int expectedItems) {
        static DeliveryOutcome completeFor(List<ItemStack> items) {
            int expected = expectedItemCount(items);
            return new DeliveryOutcome(true, expected, expected);
        }

        static DeliveryOutcome incomplete(List<ItemStack> items) {
            return new DeliveryOutcome(false, 0, expectedItemCount(items));
        }
    }

    static int expectedItemCount(List<ItemStack> items) {
        int total = 0;
        if (items != null) {
            for (ItemStack stack : items) {
                if (!DeathKeepPricing.isEmpty(stack)) {
                    total += stack.getAmount();
                }
            }
        }
        return total;
    }

    /** Test seam for delivery: returns the effective-movement evidence for the attempt. */
    interface DeliverFn {
        DeliveryOutcome deliver(Player player, List<ItemStack> items, UUID opId);
    }

    private final FuguPlayerUxPlugin plugin;
    private final DeathEscrowStore store;
    private final DeathKeepPricing pricing;
    private final ConcurrentHashMap<UUID, Boolean> paying = new ConcurrentHashMap<>();

    // Package-private test seams (headless: no Bukkit server / plugin instance available).
    volatile EconomyBridge economyBridgeForTest;
    volatile Function<UUID, Player> playerLookupForTest;
    volatile DeliverFn deliverFnForTest;
    volatile java.util.function.BiConsumer<UUID, String> messageSinkForTest;

    public DeathKeepService(FuguPlayerUxPlugin plugin, DeathEscrowStore store, DeathKeepPricing pricing) {
        this.plugin = plugin;
        this.store = store;
        this.pricing = pricing;
    }

    public boolean isPaying(UUID playerId) {
        return paying.containsKey(playerId);
    }

    /** Whether the escrow ledger refuses writes (incomplete load, ops degradation or hold). */
    boolean isWriteBlocked() {
        return store != null && store.isWriteBlocked();
    }

    /** User-facing refusal text for the store's current non-writable reason. */
    static String blockedMessageFor(DeathEscrowStore store) {
        if (store == null) {
            return BLOCKED_MESSAGE;
        }
        if (store.isOpsDegraded()) {
            return "操作記録の読込が不完全なため操作できません";
        }
        if (store.isWriteHeld()) {
            return HELD_MESSAGE;
        }
        return BLOCKED_MESSAGE;
    }

    public boolean beginPay(Player player, DeathEscrow escrow) {
        if (player == null || escrow == null || !player.isOnline() || player.isDead()) {
            return false;
        }
        if (isWriteBlocked()) {
            // Before any paying/escrow mutation or economy charge.
            player.sendMessage(Component.text(blockedMessageFor(store), NamedTextColor.RED));
            return false;
        }
        if (!escrow.isOpen()) {
            player.sendMessage(Component.text(
                    "この escrow は既に処理済みです", NamedTextColor.RED));
            return false;
        }
        if (store.hasUnconfirmedCreate(escrow)) {
            // §8.5 revised: an OPEN whose DEATH_CREATE never CONFIRMED is quarantined — no
            // charge may start for it (listing/payment/collection/expiry all refuse it).
            player.sendMessage(Component.text(HELD_MESSAGE, NamedTextColor.RED));
            return false;
        }
        if (!BagSoftDep.ledgerWritableFor(escrow.items())
                || !BagSoftDep.deathKeepLinkReadyFor(escrow.items())) {
            player.sendMessage(Component.text(BAG_BLOCKED_MESSAGE, NamedTextColor.RED));
            return false;
        }
        UUID playerId = player.getUniqueId();
        if (paying.putIfAbsent(playerId, Boolean.TRUE) != null) {
            player.sendMessage(Component.text("決済処理中です…", NamedTextColor.RED));
            return false;
        }
        if (!escrow.tryStartPaying()) {
            paying.remove(playerId);
            player.sendMessage(Component.text("決済処理中です…", NamedTextColor.RED));
            return false;
        }
        boolean handed = false;
        UUID opId = null;
        UUID chargeChildId = null;
        try {
            DeathEscrow.SelectionSnapshot snapshot = escrow.snapshotSelection();
            List<ItemStack> selected = snapshot.selected();
            List<ItemStack> unselected = snapshot.unselected();
            if (selected.isEmpty()) {
                player.sendMessage(Component.text(
                        "保持するアイテムを選択してください", NamedTextColor.RED));
                return false;
            }
            DeathKeepPricing.SelectionQuote quote = pricing.quoteSelection(selected);
            if (quote.totalMinor() <= 0L) {
                player.sendMessage(Component.text(
                        "料金を計算できません", NamedTextColor.RED));
                return false;
            }
            // Fixed idempotency keys derived once for this operation and journaled at ACCEPTED;
            // the charge below is sent exactly once with the fixed charge key.
            String opSuffix = escrow.escrowId() + "-" + UUID.randomUUID();
            String chargeKey = "deathkeep-charge-" + opSuffix;
            String refundKey = "deathkeep-refund-" + opSuffix;
            String selectedHash = DeathEscrowStore.hashEscrowItems(selected);
            long chargeMinor = quote.totalMinor();
            opId =
                    store.beginOperation(
                            "PAY", escrow.escrowId(), chargeKey, refundKey, selectedHash);
            if (opId == null) {
                player.sendMessage(Component.text(blockedMessageFor(store), NamedTextColor.RED));
                return false;
            }
            if (!store.markOperationProcessing(opId)) {
                store.unknownOperation(opId, "PROCESSING_FAILED");
                player.sendMessage(Component.text(HELD_MESSAGE, NamedTextColor.RED));
                return false;
            }
            if (!store.operationGenerationUnchanged(opId)
                    || !store.isLedgerWritable()
                    || !BagSoftDep.ledgerWritableFor(escrow.items())
                    || !BagSoftDep.deathKeepLinkReadyFor(escrow.items())
                    || !escrow.isOpen()) {
                // No external side effect yet: deny the op and refuse.
                if (!store.denyOperation(opId, "PRECHECK_FAILED")) {
                    store.unknownOperation(opId, "PRECHECK_FAILED");
                }
                player.sendMessage(Component.text(blockedMessageFor(store), NamedTextColor.RED));
                return false;
            }
            // §8.5/§8.1: the charge is its own child op under the PAY parent — durable
            // PROCESSING with its fixed charge key before the single external send.
            chargeChildId =
                    store.beginChildOperation(
                            opId, "PAY_CHARGE", escrow.escrowId(), chargeKey, null, selectedHash);
            if (chargeChildId == null || !store.markOperationProcessing(chargeChildId)) {
                if (chargeChildId != null) {
                    store.unknownOperation(chargeChildId, "PROCESSING_FAILED");
                }
                store.unknownOperation(opId, "CHARGE_BEGIN_FAILED");
                player.sendMessage(Component.text(HELD_MESSAGE, NamedTextColor.RED));
                return false;
            }
            UUID startedOpId = opId;
            if (!handOffCharge(
                    playerId,
                    chargeMinor,
                    "death_keep",
                    chargeKey,
                    startedOpId,
                    chargeChildId,
                    outcome ->
                            handlePostCharge(
                                    playerId,
                                    escrow,
                                    selected,
                                    unselected,
                                    chargeMinor,
                                    startedOpId,
                                    refundKey,
                                    selectedHash,
                                    outcome))) {
                return false;
            }
            handed = true;
            return true;
        } catch (RuntimeException ex) {
            // Charge hand-off may or may not have happened once PROCESSING was journaled:
            // keep parent+charge child UNKNOWN/held instead of guessing or retrying, so
            // neither row is left PROCESSING with an ambiguous external send behind it.
            if (opId != null) {
                if (chargeChildId != null
                        && store.operationState(chargeChildId)
                                == DeathEscrowOperationJournal.State.PROCESSING) {
                    store.unknownOperation(chargeChildId, "CHARGE_UNKNOWN");
                }
                store.unknownOperation(opId, "CHARGE_HANDOFF_FAILED");
                player.sendMessage(Component.text(HELD_MESSAGE, NamedTextColor.RED));
            }
            return false;
        } finally {
            if (!handed) {
                escrow.finishPaying();
                paying.remove(playerId);
            }
        }
    }

    // Package-private (not private) so headless tests can drive the callback revalidation core.
    // Boolean compatibility delegate retained for existing headless tests: true maps to the
    // proven CHARGED outcome and false to EXPLICIT_REJECTED (the pre-three-value tests drove
    // a confirmed non-charge with false). Production charging uses the outcome overload below.
    void handlePostCharge(
            UUID playerId,
            DeathEscrow escrow,
            List<ItemStack> selected,
            List<ItemStack> unselected,
            long chargeMinor,
            UUID opId,
            String refundKey,
            String expectedSelectedHash,
            boolean chargeOk) {
        handlePostCharge(
                playerId,
                escrow,
                selected,
                unselected,
                chargeMinor,
                opId,
                refundKey,
                expectedSelectedHash,
                chargeOk
                        ? EconomyClient.ChargeOutcome.CHARGED
                        : EconomyClient.ChargeOutcome.EXPLICIT_REJECTED);
    }

    /**
     * Three-value post-charge core (B-271): only {@code CHARGED} may confirm the charge child
     * and proceed to delivery/compensation revalidation; {@code EXPLICIT_REJECTED} is a proven
     * zero-post/non-charge result and denies child+parent below; {@code UNKNOWN} (or a
     * misbehaving null) is never DENIED — child+parent are held UNKNOWN with no delivery, no
     * refund and no re-charge, for same-key reconciliation only.
     */
    void handlePostCharge(
            UUID playerId,
            DeathEscrow escrow,
            List<ItemStack> selected,
            List<ItemStack> unselected,
            long chargeMinor,
            UUID opId,
            String refundKey,
            String expectedSelectedHash,
            EconomyClient.ChargeOutcome outcome) {
        boolean chargeOk = outcome == EconomyClient.ChargeOutcome.CHARGED;
        escrow.finishPaying();
        paying.remove(playerId);
        if (opId == null) {
            // Defensive: beginPay always journals before charging. Without an op there is no
            // durable record to confirm against, so never deliver and never claim a refund.
            sendMessage(
                    playerId,
                    chargeOk
                            ? "§c" + HELD_MESSAGE
                            : outcome == EconomyClient.ChargeOutcome.EXPLICIT_REJECTED
                                    ? "§cふぐコインが足りないか、決済に失敗しました"
                                    : "§c" + CHARGE_UNKNOWN_MESSAGE);
            return;
        }
        if (outcome == null || outcome == EconomyClient.ChargeOutcome.UNKNOWN) {
            // UNKNOWN: the charge may or may not have committed. Hold child+parent UNKNOWN —
            // never DENY (a delayed commit would then be re-payable), never deliver, never
            // refund on an unproven charge, and never re-charge.
            try {
                UUID chargeChildId = chargeChildOf(opId);
                if (chargeChildId != null
                        && store.operationState(chargeChildId)
                                == DeathEscrowOperationJournal.State.PROCESSING) {
                    store.unknownOperation(chargeChildId, "CHARGE_UNKNOWN");
                }
            } catch (RuntimeException ignored) {
                // The parent hold below is still attempted; a store failure here must not
                // turn an unknown charge into a denial or a delivery.
            }
            try {
                store.unknownOperation(opId, "CHARGE_UNKNOWN");
            } catch (RuntimeException ignored) {
                // Nothing durable can be recorded right now; the unknown message below still
                // claims no success, and a restart re-derives the hold from PROCESSING rows.
            }
            sendMessage(playerId, "§c" + CHARGE_UNKNOWN_MESSAGE);
            return;
        }
        try {
            if (!chargeOk) {
                // Confirmed non-charge (P1-1): settle the PAY_CHARGE child FIRST. Denying only
                // the parent would leave the child PROCESSING, which a restart converts to
                // UNKNOWN and holds the store forever after a mere insufficient-balance failure.
                UUID chargeChildId = chargeChildOf(opId);
                if (chargeChildId != null && !store.denyOperation(chargeChildId, "CHARGE_FAILED")) {
                    store.unknownOperation(chargeChildId, "CHARGE_DENY_FAILED");
                    store.unknownOperation(opId, "CHARGE_DENY_FAILED");
                    sendMessage(playerId, "§c" + HELD_MESSAGE);
                    return;
                }
                if (!store.denyOperation(opId, "CHARGE_FAILED")) {
                    store.unknownOperation(opId, "CHARGE_DENY_FAILED");
                    sendMessage(playerId, "§c" + HELD_MESSAGE);
                    return;
                }
                sendMessage(playerId, "§cふぐコインが足りないか、決済に失敗しました");
                return;
            }
            // The economy callback confirms the charge effect itself; journal that truth on the
            // charge child op now (a later parent-generation move does not erase it, and the
            // compensation path below relies on this record). No new side effect starts here.
            // P1-1: an unrecorded charge confirmation must stop the flow — delivery or
            // compensation starting on an unjournaled stage would lose its durable evidence.
            UUID chargeChildId = chargeChildOf(opId);
            if (chargeChildId != null && !store.recordStageEffectConfirmed(chargeChildId)) {
                store.unknownOperation(opId, "CHARGE_CONFIRM_FAILED");
                sendMessage(playerId, "§c" + HELD_MESSAGE);
                return;
            }
            // Main-thread callback head: revalidate op, generation, both ledgers, escrow
            // premise and the selection hash before any new side effect.
            Player live = lookupPlayer(playerId);
            boolean playerAvailable = live != null && live.isOnline() && !live.isDead();
            boolean escrowOpen = escrow.isOpen();
            boolean opProcessing =
                    store.operationState(opId) == DeathEscrowOperationJournal.State.PROCESSING;
            boolean generationOk = store.operationGenerationUnchanged(opId);
            boolean ledgerOk = store.isLedgerWritable();
            boolean bagOk =
                    BagSoftDep.ledgerWritableFor(escrow.items())
                            && BagSoftDep.deathKeepLinkReadyFor(escrow.items());
            boolean hashOk =
                    expectedSelectedHash == null
                            || expectedSelectedHash.equals(
                                    DeathEscrowStore.hashEscrowItems(
                                            escrow.snapshotSelection().selected()));
            boolean writeBlocked = !ledgerOk || !opProcessing || !generationOk || !bagOk || !hashOk;
            // When revalidation fails, never settle/give/drop: the confirmed charge is refunded
            // below through the fixed refund key instead.
            // P2-5: compensation is owed only when undelivered is confirmed. A CLOSED escrow was
            // already provided by another path (expiry sweep/drop-all drops, or a completed
            // close) — "not OPEN" alone must not refund it back over the dropped items. An
            // expired-but-still-OPEN-status row (unswept) is NOT provided yet and still refunds.
            boolean alreadyProvided = escrow.status() == DeathEscrow.Status.CLOSED;
            boolean settled =
                    !writeBlocked
                            && escrowOpen
                            && playerAvailable
                            && escrow.trySettle();
            PostChargeDecision decision =
                    decidePostCharge(
                            true, escrowOpen, playerAvailable, settled, writeBlocked, alreadyProvided);
            switch (decision) {
                case ALREADY_PROVIDED_NO_REFUND -> confirmAlreadyProvided(playerId, opId);
                case FAILED_NO_REFUND -> sendMessage(
                        playerId, "§cふぐコインが足りないか、決済に失敗しました");
                case REFUND_EXPIRED, REFUND_PLAYER_UNAVAILABLE, REFUND_ALREADY_SETTLED,
                        REFUND_BLOCKED ->
                        compensateConfirmedCharge(
                                playerId, escrow, chargeMinor, opId, refundKey, decision);
                case DELIVER -> deliverConfirmedCharge(
                        playerId, live, escrow, selected, unselected, chargeMinor, opId);
            }
        } catch (RuntimeException ex) {
            UUID chargeChildId = chargeChildOf(opId);
            if (chargeChildId != null
                    && store.operationState(chargeChildId)
                            == DeathEscrowOperationJournal.State.PROCESSING) {
                store.unknownOperation(chargeChildId, "POST_CHARGE_EXCEPTION");
            }
            store.unknownOperation(opId, "POST_CHARGE_EXCEPTION");
            sendMessage(playerId, "§c" + REFUND_UNKNOWN_MESSAGE);
        }
    }

    /** The {@code PAY_CHARGE} child of a PAY parent (null for parents journaled without one). */
    private UUID chargeChildOf(UUID parentOpId) {
        if (parentOpId == null) {
            return null;
        }
        for (DeathEscrowOperationJournal.OpRecord rec : store.childOperationsOf(parentOpId)) {
            if ("PAY_CHARGE".equals(rec.kind())) {
                return rec.opId();
            }
        }
        return null;
    }

    /**
     * DELIVER: give items (with the opId receipt), close the escrow through the joined confirmed
     * save, then CONFIRMED, then — and only then — the success message. Any failure after the
     * PROCESSING row leaves the op UNKNOWN (no auto re-deliver, no auto refund, no success text).
     */
    private void deliverConfirmedCharge(
            UUID playerId,
            Player live,
            DeathEscrow escrow,
            List<ItemStack> selected,
            List<ItemStack> unselected,
            long chargeMinor,
            UUID opId) {
        DeliveryOutcome delivery;
        try {
            delivery = giveItems(live, selected, opId);
        } catch (RuntimeException ex) {
            store.unknownOperation(opId, "DELIVERY_FAILED");
            sendMessage(playerId, "§c" + HELD_MESSAGE);
            return;
        }
        if (delivery == null || !delivery.effectiveComplete()) {
            // §8.5: partial movement (or a receipt-only/no-op attempt) cannot confirm delivery.
            // Quarantine as UNKNOWN — no escrow close, no auto re-deliver, no auto refund.
            store.unknownOperation(opId, "DELIVERY_PARTIAL");
            sendMessage(playerId, "§c" + HELD_MESSAGE);
            return;
        }
        DeathEscrowStore.DropOutcome<ItemStack> outcome =
                store.closeAfterPaidForOperation(escrow, unselected, opId);
        if (outcome == null) {
            // Already UNKNOWN + held inside the store; delivery may have happened partially.
            sendMessage(playerId, "§c" + HELD_MESSAGE);
            return;
        }
        // P2-4 (recording-only at headless scope): persist the effective-movement evidence
        // (effective/expected counts from inventory-accepted + spawned-drop results, plus the
        // PDC receipt stamped on delivered copies) as the CONFIRMED transition reason so the
        // delivery evidence is restart-traceable. Player-data durability beyond addItem/drop
        // (periodic server save) has no headless seam and is not claimed here.
        if (!store.confirmOperation(
                opId, "DELIVERED_" + delivery.effectiveItems() + "_" + delivery.expectedItems())) {
            store.unknownOperation(opId, "CONFIRM_FAILED");
            sendMessage(playerId, "§c" + HELD_MESSAGE);
            return;
        }
        DeathEscrowStore.notifyCloseAfterPaidOutcome(escrow, unselected, outcome);
        live.closeInventory();
        sendMessage(
                playerId,
                "§a選択した "
                        + selected.size()
                        + " 個を "
                        + pricing.formatMinor(chargeMinor)
                        + " coin で取り戻しました");
    }

    /**
     * Already-provided outcome (P2-5): the confirmed charge bought items that another path has
     * since provided (escrow CLOSED). No refund and no second delivery — confirm the parent
     * (its charge child is already CONFIRMED) or hold UNKNOWN when that record cannot land.
     */
    private void confirmAlreadyProvided(UUID playerId, UUID parentOpId) {
        if (!store.confirmOperation(parentOpId)) {
            store.unknownOperation(parentOpId, "PROVIDED_CONFIRM_FAILED");
            sendMessage(playerId, "§c" + HELD_MESSAGE);
            return;
        }
        sendMessage(playerId, "§e保管アイテムは既に提供済みのため返金はありません");
    }

    /**
     * Compensation for a confirmed charge whose items are confirmed undelivered (this op never
     * entered DELIVER, so no movement happened under it): a separate {@code PAY_COMPENSATION}
     * child op with its own fixed key and durable PROCESSING is sent exactly once (§8.1/§8.5).
     * The refunded message is sent only after the compensation child CONFIRMED and the parent
     * was recorded {@code COMPENSATED}; expiry closing is attempted only after that point and
     * never counts as success before it — and a failed/UNKNOWN expiry close suppresses the
     * success claim (held message) even though the compensation itself stands. False/exception/unknown compensation leaves parent and
     * child UNKNOWN + held with a pending message that never claims a completed refund, and the
     * compensation is never auto-reissued.
     */
    private void compensateConfirmedCharge(
            UUID playerId,
            DeathEscrow escrow,
            long chargeMinor,
            UUID parentOpId,
            String refundKey,
            PostChargeDecision decision) {
        if (escrow.status() == DeathEscrow.Status.CLOSED) {
            // Defense in depth (P2-5): never compensate items that were already provided.
            confirmAlreadyProvided(playerId, parentOpId);
            return;
        }
        String compensationKey = (refundKey == null ? "deathkeep-refund" : refundKey) + "-comp1";
        UUID compChildId =
                store.beginChildOperation(
                        parentOpId,
                        "PAY_COMPENSATION",
                        escrow.escrowId(),
                        null,
                        compensationKey,
                        null);
        if (compChildId == null || !store.markOperationProcessing(compChildId)) {
            if (compChildId != null) {
                store.unknownOperation(compChildId, "PROCESSING_FAILED");
            }
            store.unknownOperation(parentOpId, "COMPENSATION_BEGIN_FAILED");
            sendMessage(playerId, "§c" + REFUND_UNKNOWN_MESSAGE);
            return;
        }
        CompletableFuture<Boolean> refundFuture;
        try {
            refundFuture = refundVia(playerId, chargeMinor, "death_keep_refund", compensationKey);
        } catch (RuntimeException ex) {
            refundFuture = CompletableFuture.completedFuture(false);
        }
        if (refundFuture == null) {
            store.unknownOperation(compChildId, "COMPENSATION_UNKNOWN");
            store.unknownOperation(parentOpId, "COMPENSATION_UNKNOWN");
            sendMessage(playerId, "§c" + REFUND_UNKNOWN_MESSAGE);
            return;
        }
        UUID startedCompChildId = compChildId;
        refundFuture.whenComplete(
                (ok, err) ->
                        runOnMainThread(
                                () -> {
                                    if (err == null && Boolean.TRUE.equals(ok)) {
                                        boolean compConfirmed =
                                                store.recordStageEffectConfirmed(startedCompChildId);
                                        boolean parentCompensated =
                                                compConfirmed
                                                        && store.markOperationCompensated(parentOpId);
                                        if (parentCompensated) {
                                            boolean expiryClosePending = false;
                                            if (decision == PostChargeDecision.REFUND_EXPIRED
                                                    && escrow.status() == DeathEscrow.Status.OPEN) {
                                                // Expiry close is its own confirmed operation,
                                                // attempted only now that compensation CONFIRMED.
                                                // Savant P3: its result is not success evidence —
                                                // on failure/UNKNOWN the expiry close stays
                                                // pending, so no refund-success claim is sent
                                                // (held message only); the confirmed refund truth
                                                // remains journaled as COMPENSATED.
                                                expiryClosePending = !store.dropAllAndClose(escrow);
                                            }
                                            if (expiryClosePending) {
                                                sendMessage(playerId, "§c" + HELD_MESSAGE);
                                            } else {
                                                sendMessage(
                                                        playerId, refundSuccessText(decision));
                                            }
                                        } else {
                                            store.unknownOperation(
                                                    startedCompChildId, "CONFIRM_FAILED");
                                            store.unknownOperation(
                                                    parentOpId, "COMPENSATED_RECORD_FAILED");
                                            sendMessage(playerId, "§c" + HELD_MESSAGE);
                                        }
                                    } else {
                                        store.unknownOperation(
                                                startedCompChildId, "COMPENSATION_UNKNOWN");
                                        store.unknownOperation(
                                                parentOpId, "COMPENSATION_UNKNOWN");
                                        sendMessage(playerId, "§c" + REFUND_UNKNOWN_MESSAGE);
                                    }
                                }));
    }

    private static String refundSuccessText(PostChargeDecision decision) {
        return switch (decision) {
            case REFUND_EXPIRED -> "§e保管期限切れのため決済を全額返金しました";
            case REFUND_PLAYER_UNAVAILABLE -> "§e死亡または状態変化のため決済を全額返金しました";
            case REFUND_ALREADY_SETTLED -> "§e既に処理済みのため決済を全額返金しました";
            case REFUND_BLOCKED -> "§c" + BLOCKED_MESSAGE + "（決済は全額返金しました）";
            default -> "§e決済を全額返金しました";
        };
    }

    static PostChargeDecision decidePostCharge(
            boolean chargeOk,
            boolean escrowOpen,
            boolean playerAvailable,
            boolean settled) {
        return decidePostCharge(chargeOk, escrowOpen, playerAvailable, settled, false);
    }

    static PostChargeDecision decidePostCharge(
            boolean chargeOk,
            boolean escrowOpen,
            boolean playerAvailable,
            boolean settled,
            boolean writeBlocked) {
        return decidePostCharge(
                chargeOk, escrowOpen, playerAvailable, settled, writeBlocked, false);
    }

    /**
     * P2-5 aware overload: {@code alreadyProvided} (escrow CLOSED — items dropped/delivered by
     * another path) outranks every refund route even when the escrow is also expired or the
     * ledger is blocked; only confirmed-undelivered charges are compensated. The shorter
     * overloads delegate with {@code alreadyProvided=false}, preserving their original mapping
     * (expired-but-unswept OPEN rows still refund).
     */
    static PostChargeDecision decidePostCharge(
            boolean chargeOk,
            boolean escrowOpen,
            boolean playerAvailable,
            boolean settled,
            boolean writeBlocked,
            boolean alreadyProvided) {
        if (!chargeOk) {
            return PostChargeDecision.FAILED_NO_REFUND;
        }
        if (alreadyProvided) {
            return PostChargeDecision.ALREADY_PROVIDED_NO_REFUND;
        }
        if (writeBlocked) {
            return PostChargeDecision.REFUND_BLOCKED;
        }
        if (!escrowOpen) {
            return PostChargeDecision.REFUND_EXPIRED;
        }
        if (!playerAvailable) {
            return PostChargeDecision.REFUND_PLAYER_UNAVAILABLE;
        }
        if (!settled) {
            return PostChargeDecision.REFUND_ALREADY_SETTLED;
        }
        return PostChargeDecision.DELIVER;
    }

    /**
     * Moves every stack and reports effective-movement evidence (§8.5): inventory-accepted
     * amounts count from {@code addItem}'s leftover result; leftover amounts count only when the
     * ground drop actually spawned an item entity. Any per-stack failure or unspawned leftover
     * makes the outcome incomplete (partial delivery → UNKNOWN quarantine by the caller).
     */
    private DeliveryOutcome giveItems(Player player, List<ItemStack> items, UUID opId) {
        if (deliverFnForTest != null) {
            DeliveryOutcome outcome = deliverFnForTest.deliver(player, items, opId);
            return outcome == null ? DeliveryOutcome.incomplete(items) : outcome;
        }
        int expected = expectedItemCount(items);
        int effective = 0;
        boolean complete = true;
        for (ItemStack stack : items) {
            if (DeathKeepPricing.isEmpty(stack)) {
                continue;
            }
            int amount = stack.getAmount();
            try {
                ItemStack copy = stack.clone();
                stampDeliveryReceipt(copy, opId);
                Map<Integer, ItemStack> leftover = player.getInventory().addItem(copy);
                int leftoverTotal = 0;
                if (leftover != null) {
                    for (ItemStack rest : leftover.values()) {
                        if (!DeathKeepPricing.isEmpty(rest)) {
                            leftoverTotal += rest.getAmount();
                        }
                    }
                }
                effective += amount - leftoverTotal;
                if (leftover != null) {
                    for (ItemStack rest : leftover.values()) {
                        if (DeathKeepPricing.isEmpty(rest)) {
                            continue;
                        }
                        Item dropped =
                                player.getWorld().dropItemNaturally(player.getLocation(), rest);
                        if (dropped == null) {
                            complete = false;
                        } else {
                            effective += rest.getAmount();
                        }
                    }
                }
            } catch (RuntimeException ex) {
                complete = false;
            }
        }
        return new DeliveryOutcome(complete && effective == expected, effective, expected);
    }

    /**
     * Stamps the delivered copy with the operation id (PDC receipt) on a best-effort basis.
     * Intent/reconciliation marker only — delivery confirmation never relies on this stamp (§8.5:
     * 先書きPDCだけでは確定しない); it uses the addItem/drop results in {@link #giveItems}.
     */
    private static void stampDeliveryReceipt(ItemStack stack, UUID opId) {
        if (stack == null || opId == null || DELIVERY_RECEIPT_KEY == null) {
            return;
        }
        try {
            if (!stack.hasItemMeta()) {
                return;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return;
            }
            meta.getPersistentDataContainer()
                    .set(DELIVERY_RECEIPT_KEY, PersistentDataType.STRING, opId.toString());
            stack.setItemMeta(meta);
        } catch (RuntimeException | LinkageError ignored) {
            // The receipt is reconciliation evidence, not a delivery gate.
        }
    }

    private Player lookupPlayer(UUID playerId) {
        if (playerLookupForTest != null) {
            return playerLookupForTest.apply(playerId);
        }
        try {
            return Bukkit.getPlayer(playerId);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /**
     * Single charge hand-off for an already-PROCESSING charge child (B-271 additional fix):
     * a synchronous dispatch exception leaves the external outcome ambiguous, so both the
     * charge child and the parent are recorded UNKNOWN ({@code CHARGE_UNKNOWN}) and the
     * store is held — never left PROCESSING, never denied, never re-charged. Returns false
     * in that case (the {@code HELD_MESSAGE} has been sent); true only when the dispatch
     * call itself returned (the outcome callback may still run later).
     */
    boolean handOffCharge(
            UUID playerId,
            long minor,
            String reason,
            String idemSuffix,
            UUID parentOpId,
            UUID chargeChildId,
            Consumer<EconomyClient.ChargeOutcome> callback) {
        try {
            chargeVia(playerId, minor, reason, idemSuffix, callback);
            return true;
        } catch (RuntimeException ex) {
            if (chargeChildId != null
                    && store.operationState(chargeChildId)
                            == DeathEscrowOperationJournal.State.PROCESSING) {
                store.unknownOperation(chargeChildId, "CHARGE_UNKNOWN");
            }
            if (parentOpId != null) {
                store.unknownOperation(parentOpId, "CHARGE_UNKNOWN");
            }
            sendMessage(playerId, "§c" + HELD_MESSAGE);
            return false;
        }
    }

    private void chargeVia(
            UUID playerId,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<EconomyClient.ChargeOutcome> callback) {
        EconomyBridge bridge = economyBridgeForTest;
        if (bridge != null) {
            bridge.charge(playerId, minor, reason, idemSuffix, callback);
            return;
        }
        // Legacy route (non-Pet): legacy activeEconomy resolution only, dispatchGate evaluated
        // inside DISPATCH_BOUNDARY (null allows — DeathKeep revalidates generation/selection
        // in the callback before any delivery), and no shutdown refund on disabled/stopped
        // completions (the PAY_CHARGE child/parent journal rows hold UNKNOWN instead).
        plugin.economy().chargeSinkOutcomeAsync(playerId, minor, reason, idemSuffix, callback, null);
    }

    private CompletableFuture<Boolean> refundVia(
            UUID playerId, long minor, String reason, String idemSuffix) {
        EconomyBridge bridge = economyBridgeForTest;
        if (bridge != null) {
            return bridge.refund(playerId, minor, reason, idemSuffix);
        }
        if (plugin == null) {
            return CompletableFuture.completedFuture(false);
        }
        return plugin.economy().refundSinkAsync(playerId, minor, reason, idemSuffix);
    }

    private void runOnMainThread(Runnable task) {
        if (messageSinkForTest != null) {
            task.run();
            return;
        }
        if (plugin == null) {
            task.run();
            return;
        }
        try {
            PluginTasks.runSync(plugin, task);
        } catch (RuntimeException | LinkageError ignored) {
            task.run();
        }
    }

    private void sendMessage(UUID playerId, String message) {
        if (messageSinkForTest != null) {
            messageSinkForTest.accept(playerId, message);
            return;
        }
        if (plugin == null) {
            return;
        }
        try {
            FuguPlayerUxPlugin.syncMessage(plugin, playerId, message);
        } catch (RuntimeException | LinkageError ignored) {
            // Player messaging must never mask the journaled outcome.
        }
    }
}
