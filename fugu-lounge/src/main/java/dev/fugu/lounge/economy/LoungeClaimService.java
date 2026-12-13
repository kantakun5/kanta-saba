package dev.fugu.lounge.economy;

import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.ClaimRecord;
import dev.fugu.lounge.db.LoungeDatabase.ClaimSourceKind;
import dev.fugu.lounge.db.LoungeDatabase.ClaimState;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.LoungeEconomy.PayOutcome;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * Furniture purchase / pickup 受取権 (claim entitlement) service (B-228a §1.4).
 *
 * <p>Contract: a charge is issued only after an {@code INTENT} claim is durably committed
 * (WAL + synchronous=FULL) and only while the DB financial gate is open. After a confirmed
 * charge exactly one successor survives for the same operation id: an idempotent
 * {@code ENTITLED} claim, or a CAS-guarded {@code REFUND_PENDING -&gt; REFUNDED} (PURCHASE +
 * ENTITLED only). Inventory-full / offline / crash keeps {@code ENTITLED}; delivery is
 * CAS-guarded ({@code ENTITLED -&gt; DELIVERING}), mutually exclusive per operation, and runs
 * the {@link ItemDeliverer} on the configured delivery executor (never the DB thread).
 * {@code UNKNOWN_RETRYABLE} is re-polled with exponential backoff capped at 60s and never
 * discarded by attempt count.
 */
public final class LoungeClaimService {
    public static final long MAX_BACKOFF_MS = 60_000L;

    /** Delivery port implemented by the installation layer (inventory space + item grant). */
    public interface ItemDeliverer {
        enum DeliveryOutcome {
            GIVEN,
            ALREADY_GIVEN,
            NO_SPACE
        }

        boolean hasSpace(UUID playerUuid);

        /** Must be idempotent per {@code opId}: a repeat call after a crash returns ALREADY_GIVEN. */
        DeliveryOutcome deliver(UUID playerUuid, LoungeType loungeType, UUID opId, String payload);
    }

    public record ClaimOutcome(
            UUID opId,
            ClaimState state,
            boolean settled,
            PayOutcome outcome,
            String detail) {
        public ClaimOutcome {
            Objects.requireNonNull(opId, "opId");
            state = state == null ? ClaimState.INTENT : state;
            outcome = outcome == null ? PayOutcome.UNKNOWN_RETRYABLE : outcome;
            detail = detail == null ? "" : detail;
        }

        public boolean isEntitled() {
            return state == ClaimState.ENTITLED || state == ClaimState.DELIVERING;
        }

        public boolean isDelivered() {
            return state == ClaimState.DELIVERED;
        }

        public boolean isRefunded() {
            return state == ClaimState.REFUNDED;
        }
    }

    private final LoungeDatabase db;
    private final Ledger ledger;
    private final Executor deliveryExecutor;
    private final Set<UUID> inFlightDeliveries = ConcurrentHashMap.newKeySet();

    public LoungeClaimService(LoungeDatabase db, Ledger ledger) {
        this(db, ledger, Runnable::run);
    }

    /**
     * @param deliveryExecutor executor for {@link ItemDeliverer} calls (Bukkit main thread in
     *                         production); delivery never runs on the DB thread unless the
     *                         supplied executor itself runs inline.
     */
    public LoungeClaimService(LoungeDatabase db, Ledger ledger, Executor deliveryExecutor) {
        this.db = Objects.requireNonNull(db, "db");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.deliveryExecutor = deliveryExecutor == null ? Runnable::run : deliveryExecutor;
    }

    public static String claimIdFor(UUID opId) {
        return "claim-" + Objects.requireNonNull(opId, "opId");
    }

    /** Exponential backoff (1s, 2s, 4s, ... capped at 60s); never gives up by count. */
    public static long backoffMs(int attempts) {
        int shift = Math.min(6, Math.max(0, attempts));
        return Math.min(MAX_BACKOFF_MS, 1_000L << shift);
    }

    private boolean gateClosed() {
        return !db.isAcceptingFinancialOps();
    }

    private static ClaimOutcome gateOutcome(UUID opId, ClaimState state) {
        return new ClaimOutcome(opId, state, false, PayOutcome.SERVICE_UNAVAILABLE, "financial-gate-closed");
    }

    /**
     * Purchase flow: durable INTENT -&gt; sink charge -&gt; ENTITLED (or REFUND_PENDING via
     * {@link #beginRefund}). Re-calling with the same {@code opId} resumes idempotently and
     * never re-charges a different amount (ledger idempotency key is {@code lng-<opId>-claim-charge}).
     */
    public CompletableFuture<ClaimOutcome> purchase(
            UUID opId, UUID playerUuid, LoungeType loungeType, long priceMinor, long nowMs) {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        if (gateClosed()) {
            return CompletableFuture.completedFuture(gateOutcome(opId, ClaimState.INTENT));
        }
        ClaimRecord intent = new ClaimRecord(
                claimIdFor(opId), opId, playerUuid, loungeType, ClaimSourceKind.PURCHASE,
                ClaimState.INTENT, Math.max(0L, priceMinor), loungeType == null ? "" : loungeType.name(),
                0, nowMs, nowMs, nowMs);
        return db.callAsync(() -> db.insertClaimIfAbsent(intent))
                .thenCompose(inserted -> resumeCharge(opId, nowMs))
                .exceptionally(ex -> new ClaimOutcome(opId, ClaimState.INTENT, false,
                        PayOutcome.SERVICE_UNAVAILABLE, "db:" + rootKind(ex)));
    }

    /** Registers a PICKUP entitlement intent before the world item is removed (crash-safe pickup). */
    public CompletableFuture<ClaimOutcome> registerPickupIntent(
            UUID opId, UUID playerUuid, LoungeType loungeType, String payload, long nowMs) {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        if (gateClosed()) {
            return CompletableFuture.completedFuture(gateOutcome(opId, ClaimState.INTENT));
        }
        ClaimRecord intent = new ClaimRecord(
                claimIdFor(opId), opId, playerUuid, loungeType, ClaimSourceKind.PICKUP,
                ClaimState.INTENT, 0L, payload == null ? "" : payload, 0, nowMs, nowMs, nowMs);
        return db.callAsync(() -> {
                    db.insertClaimIfAbsent(intent);
                    return db.findClaimByOpId(opId).orElse(intent);
                })
                .thenApply(rec -> new ClaimOutcome(opId, rec.state(), rec.state().isTerminal(),
                        PayOutcome.OK, "pickup-intent"))
                .exceptionally(ex -> new ClaimOutcome(opId, ClaimState.INTENT, false,
                        PayOutcome.SERVICE_UNAVAILABLE, "db:" + rootKind(ex)));
    }

    /** Confirms a pickup: durable INTENT -&gt; ENTITLED once removal from the world is decided. */
    public CompletableFuture<ClaimOutcome> confirmPickupEntitled(UUID opId, long nowMs) {
        Objects.requireNonNull(opId, "opId");
        if (gateClosed()) {
            return CompletableFuture.completedFuture(gateOutcome(opId, ClaimState.INTENT));
        }
        return db.callAsync(() -> db.compareAndTransitionClaimState(
                        opId, Set.of(ClaimState.INTENT), ClaimState.ENTITLED, nowMs))
                .thenCompose(moved -> moved
                        ? CompletableFuture.completedFuture(new ClaimOutcome(
                                opId, ClaimState.ENTITLED, false, PayOutcome.OK, "entitled"))
                        : reloadOutcome(opId, ClaimState.INTENT, "transition-failed"))
                .exceptionally(ex -> new ClaimOutcome(opId, ClaimState.INTENT, false,
                        PayOutcome.SERVICE_UNAVAILABLE, "db:" + rootKind(ex)));
    }

    /** Ownership match for a claim operation (used before any delivery/refund decision). */
    public boolean claimBelongsTo(UUID opId, UUID playerUuid) {
        if (opId == null || playerUuid == null) {
            return false;
        }
        try {
            return db.findClaimByOpId(opId)
                    .filter(rec -> rec.playerUuid().equals(playerUuid))
                    .map(rec -> rec.state() == ClaimState.ENTITLED || rec.state() == ClaimState.DELIVERING)
                    .orElse(false);
        } catch (IOException ex) {
            return false;
        }
    }

    public CompletableFuture<ClaimOutcome> findOutcome(UUID opId) {
        Objects.requireNonNull(opId, "opId");
        return db.callAsync(() -> db.findClaimByOpId(opId))
                .thenApply(found -> found
                        .map(rec -> new ClaimOutcome(opId, rec.state(), rec.state().isTerminal(),
                                PayOutcome.OK, rec.sourceKind().name()))
                        .orElse(new ClaimOutcome(opId, ClaimState.INTENT, false,
                                PayOutcome.REJECTED_DEFINITE, "not-found")))
                .exceptionally(ex -> new ClaimOutcome(opId, ClaimState.INTENT, false,
                        PayOutcome.SERVICE_UNAVAILABLE, "db:" + rootKind(ex)));
    }

    /**
     * Durably persists REFUND_PENDING first (CAS {@code ENTITLED -&gt; REFUND_PENDING}, PURCHASE
     * only), then issues the source refund. {@code INTENT} / {@code DELIVERING} /
     * {@code DELIVERED} / {@code REFUNDED} / PICKUP claims are explicitly rejected so furniture
     * cannot be both kept and refunded. An existing {@code REFUND_PENDING} is resumed.
     */
    public CompletableFuture<ClaimOutcome> beginRefund(UUID opId, long nowMs) {
        Objects.requireNonNull(opId, "opId");
        if (gateClosed()) {
            return CompletableFuture.completedFuture(gateOutcome(opId, ClaimState.REFUND_PENDING));
        }
        return db.callAsync(() -> db.findClaimByOpId(opId))
                .thenCompose(found -> {
                    if (found.isEmpty()) {
                        return CompletableFuture.completedFuture(new ClaimOutcome(
                                opId, ClaimState.INTENT, false,
                                PayOutcome.REJECTED_DEFINITE, "not-found"));
                    }
                    ClaimRecord rec = found.get();
                    if (rec.sourceKind() != ClaimSourceKind.PURCHASE) {
                        return CompletableFuture.completedFuture(new ClaimOutcome(
                                opId, rec.state(), false,
                                PayOutcome.REJECTED_DEFINITE, "refund-not-purchase"));
                    }
                    if (rec.state() == ClaimState.REFUND_PENDING) {
                        return resumeRefund(rec, nowMs);
                    }
                    if (rec.state() != ClaimState.ENTITLED) {
                        return CompletableFuture.completedFuture(new ClaimOutcome(
                                opId, rec.state(), false,
                                PayOutcome.REJECTED_DEFINITE, "refund-not-allowed:" + rec.state()));
                    }
                    return db.callAsync(() -> db.compareAndTransitionClaimState(
                                    opId, Set.of(ClaimState.ENTITLED), ClaimState.REFUND_PENDING, nowMs))
                            .thenCompose(moved -> {
                                if (!moved) {
                                    return reloadOutcome(opId, rec.state(), "refund-cas-failed");
                                }
                                ClaimRecord pending = new ClaimRecord(
                                        rec.claimId(), rec.opId(), rec.playerUuid(), rec.loungeType(),
                                        rec.sourceKind(), ClaimState.REFUND_PENDING, rec.amountMinor(),
                                        rec.payload(), rec.attempts(), rec.nextRetryMs(),
                                        rec.createdAtMs(), nowMs);
                                return resumeRefund(pending, nowMs);
                            });
                })
                .exceptionally(ex -> new ClaimOutcome(opId, ClaimState.REFUND_PENDING, false,
                        PayOutcome.SERVICE_UNAVAILABLE, "db:" + rootKind(ex)));
    }

    /**
     * Delivers an ENTITLED claim only when the inventory has space. Full/offline keeps ENTITLED;
     * the item is never dropped at the feet and deleted. Concurrent calls for the same operation
     * are mutually exclusive, and fresh delivery requires the ENTITLED-&gt;DELIVERING CAS.
     */
    public CompletableFuture<ClaimOutcome> deliverPending(UUID opId, ItemDeliverer deliverer, long nowMs) {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(deliverer, "deliverer");
        if (gateClosed()) {
            return CompletableFuture.completedFuture(gateOutcome(opId, ClaimState.ENTITLED));
        }
        if (!inFlightDeliveries.add(opId)) {
            return CompletableFuture.completedFuture(new ClaimOutcome(
                    opId, ClaimState.DELIVERING, false, PayOutcome.UNKNOWN_RETRYABLE, "delivery-in-flight"));
        }
        try {
            return doDeliverPending(opId, deliverer, nowMs)
                    .whenComplete((result, ex) -> inFlightDeliveries.remove(opId));
        } catch (RuntimeException ex) {
            inFlightDeliveries.remove(opId);
            throw ex;
        }
    }

    private CompletableFuture<ClaimOutcome> doDeliverPending(UUID opId, ItemDeliverer deliverer, long nowMs) {
        return db.callAsync(() -> db.findClaimByOpId(opId))
                .thenCompose(found -> {
                    if (found.isEmpty()) {
                        return CompletableFuture.completedFuture(new ClaimOutcome(
                                opId, ClaimState.INTENT, false, PayOutcome.REJECTED_DEFINITE, "not-found"));
                    }
                    ClaimRecord rec = found.get();
                    if (rec.state() == ClaimState.DELIVERED || rec.state() == ClaimState.REFUNDED) {
                        return CompletableFuture.completedFuture(new ClaimOutcome(
                                opId, rec.state(), true, PayOutcome.OK, "terminal"));
                    }
                    if (rec.state() != ClaimState.ENTITLED && rec.state() != ClaimState.DELIVERING) {
                        return CompletableFuture.completedFuture(new ClaimOutcome(
                                opId, rec.state(), false, PayOutcome.UNKNOWN_RETRYABLE, "not-entitled"));
                    }
                    if (rec.state() == ClaimState.DELIVERING) {
                        // Crash recovery: skip the space pre-check so an already-granted final
                        // slot converges via ALREADY_GIVEN; a genuinely ungranted + full case
                        // still falls back safely through deliverAndMark's NO_SPACE branch.
                        return deliverAndMark(rec, deliverer, nowMs);
                    }
                    // Space check and grant run on the delivery executor, never the DB thread.
                    return CompletableFuture.supplyAsync(
                                    () -> deliverer.hasSpace(rec.playerUuid()), deliveryExecutor)
                            .thenCompose(hasSpace -> {
                                if (!hasSpace) {
                                    return CompletableFuture.completedFuture(new ClaimOutcome(
                                            opId, rec.state(), false, PayOutcome.OK, "no-space"));
                                }
                                return db.callAsync(() -> db.compareAndTransitionClaimState(
                                                opId, Set.of(ClaimState.ENTITLED), ClaimState.DELIVERING, nowMs))
                                        .thenCompose(moved -> moved
                                                ? deliverAndMark(rec, deliverer, nowMs)
                                                : reloadOutcome(opId, rec.state(), "delivering-cas-failed"));
                            });
                })
                .exceptionally(ex -> new ClaimOutcome(opId, ClaimState.DELIVERING, false,
                        PayOutcome.SERVICE_UNAVAILABLE, "db:" + rootKind(ex)));
    }

    private CompletableFuture<ClaimOutcome> deliverAndMark(
            ClaimRecord rec, ItemDeliverer deliverer, long nowMs) {
        UUID opId = rec.opId();
        return CompletableFuture.supplyAsync(
                        () -> deliverer.deliver(rec.playerUuid(), rec.loungeType(), opId, rec.payload()),
                        deliveryExecutor)
                .thenCompose(outcome -> {
                    if (outcome == ItemDeliverer.DeliveryOutcome.NO_SPACE) {
                        return db.callAsync(() -> db.compareAndTransitionClaimState(
                                        opId, Set.of(ClaimState.DELIVERING), ClaimState.ENTITLED, nowMs))
                                .thenApply(moved -> new ClaimOutcome(opId, ClaimState.ENTITLED,
                                        false, PayOutcome.OK, "no-space"));
                    }
                    return db.callAsync(() -> db.compareAndTransitionClaimState(
                                    opId, Set.of(ClaimState.DELIVERING), ClaimState.DELIVERED, nowMs))
                            .thenCompose(moved -> moved
                                    ? CompletableFuture.completedFuture(new ClaimOutcome(
                                            opId, ClaimState.DELIVERED, true, PayOutcome.OK, outcome.name()))
                                    : reloadOutcome(opId, ClaimState.DELIVERING, "delivered-cas-failed"));
                });
    }

    /** Delivers every ENTITLED claim of one player (login / space-freed hook), strictly in claim order. */
    public CompletableFuture<List<ClaimOutcome>> deliverAllEntitled(
            UUID playerUuid, ItemDeliverer deliverer, long nowMs) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(deliverer, "deliverer");
        if (gateClosed()) {
            return CompletableFuture.completedFuture(List.of());
        }
        return db.callAsync(() -> db.listClaimsByPlayer(playerUuid))
                .thenCompose(all -> {
                    List<ClaimRecord> pending = new ArrayList<>();
                    for (ClaimRecord rec : all) {
                        if (rec.state() == ClaimState.ENTITLED || rec.state() == ClaimState.DELIVERING) {
                            pending.add(rec);
                        }
                    }
                    return deliverSequentially(pending, 0, deliverer, nowMs, new ArrayList<>());
                });
    }

    private CompletableFuture<List<ClaimOutcome>> deliverSequentially(
            List<ClaimRecord> pending, int index, ItemDeliverer deliverer, long nowMs,
            List<ClaimOutcome> acc) {
        if (index >= pending.size()) {
            return CompletableFuture.completedFuture(acc);
        }
        return deliverPending(pending.get(index).opId(), deliverer, nowMs)
                .thenCompose(outcome -> {
                    acc.add(outcome);
                    return deliverSequentially(pending, index + 1, deliverer, nowMs, acc);
                });
    }

    /**
     * Retries due charge/refund claims and resumes stuck DELIVERING deliveries. UNKNOWN_RETRYABLE
     * outcomes keep their claim row with an exponentially backed-off {@code nextRetryMs}
     * (max 60s) — there is no discard-by-count path. When a deliverer is supplied, ENTITLED and
     * DELIVERING claims are also attempted. A closed financial gate skips everything (empty list).
     */
    public CompletableFuture<List<ClaimOutcome>> retryDueClaims(long nowMs, ItemDeliverer deliverer) {
        if (gateClosed()) {
            return CompletableFuture.completedFuture(List.of());
        }
        return db.callAsync(() -> db.listDueClaims(nowMs))
                .thenCompose(due -> {
                    List<CompletableFuture<ClaimOutcome>> futures = new ArrayList<>();
                    for (ClaimRecord rec : due) {
                        if (rec.state() == ClaimState.INTENT && rec.sourceKind() == ClaimSourceKind.PURCHASE) {
                            futures.add(resumeCharge(rec.opId(), nowMs));
                        } else if (rec.state() == ClaimState.REFUND_PENDING) {
                            futures.add(resumeRefund(rec, nowMs));
                        } else if (rec.state() == ClaimState.DELIVERING && deliverer != null) {
                            futures.add(deliverPending(rec.opId(), deliverer, nowMs));
                        }
                    }
                    CompletableFuture<List<ClaimOutcome>> chargesDone =
                            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                                    .thenApply(ignored -> futures.stream().map(f -> f.join()).toList());
                    if (deliverer == null) {
                        return chargesDone;
                    }
                    return chargesDone.thenCompose(list -> db.callAsync(() -> db.listClaimsByState(ClaimState.ENTITLED))
                            .thenCompose(entitled -> {
                                List<CompletableFuture<ClaimOutcome>> deliverFutures = new ArrayList<>();
                                for (ClaimRecord rec : entitled) {
                                    deliverFutures.add(deliverPending(rec.opId(), deliverer, nowMs));
                                }
                                return CompletableFuture.allOf(deliverFutures.toArray(CompletableFuture[]::new))
                                        .thenApply(ignored -> {
                                            List<ClaimOutcome> merged = new ArrayList<>(list);
                                            deliverFutures.forEach(f -> merged.add(f.join()));
                                            return merged;
                                        });
                            }));
                })
                .exceptionally(ex -> List.of(new ClaimOutcome(
                        new UUID(0L, 0L), ClaimState.INTENT, false,
                        PayOutcome.SERVICE_UNAVAILABLE, "db:" + rootKind(ex))));
    }

    private CompletableFuture<ClaimOutcome> resumeCharge(UUID opId, long nowMs) {
        return db.callAsync(() -> db.findClaimByOpId(opId))
                .thenCompose(found -> {
                    if (found.isEmpty()) {
                        return CompletableFuture.completedFuture(new ClaimOutcome(
                                opId, ClaimState.INTENT, false, PayOutcome.REJECTED_DEFINITE, "not-found"));
                    }
                    ClaimRecord rec = found.get();
                    if (rec.state() == ClaimState.ENTITLED || rec.state() == ClaimState.DELIVERING
                            || rec.state() == ClaimState.DELIVERED) {
                        return CompletableFuture.completedFuture(new ClaimOutcome(
                                opId, rec.state(), rec.state().isTerminal(), PayOutcome.OK, "already-charged"));
                    }
                    if (rec.state() == ClaimState.REFUND_PENDING) {
                        return resumeRefund(rec, nowMs);
                    }
                    if (rec.state() == ClaimState.REFUNDED) {
                        return CompletableFuture.completedFuture(new ClaimOutcome(
                                opId, rec.state(), true, PayOutcome.OK, "refunded"));
                    }
                    return ledger.sinkCharge(opId, "claim-charge", rec.playerUuid(), rec.amountMinor())
                            .thenCompose(pay -> {
                                if (pay.ok()) {
                                    return db.callAsync(() -> db.compareAndTransitionClaimState(
                                                    opId, Set.of(ClaimState.INTENT), ClaimState.ENTITLED, nowMs))
                                            .thenCompose(moved -> moved
                                                    ? CompletableFuture.completedFuture(new ClaimOutcome(
                                                            opId, ClaimState.ENTITLED, false,
                                                            PayOutcome.OK, "charged"))
                                                    : reloadOutcome(opId, rec.state(), "entitled-transition-failed"));
                                }
                                if (pay.outcome() == PayOutcome.REJECTED_DEFINITE) {
                                    return db.callAsync(() -> db.deleteClaim(opId))
                                            .thenApply(deleted -> new ClaimOutcome(opId, ClaimState.INTENT,
                                                    false, PayOutcome.REJECTED_DEFINITE, "charge-rejected"));
                                }
                                return bumpAndPending(rec, nowMs, pay)
                                        .thenApply(bumped -> new ClaimOutcome(opId, ClaimState.INTENT,
                                                false, pay.outcome(), "charge-unknown-retry"));
                            });
                })
                .exceptionally(ex -> new ClaimOutcome(opId, ClaimState.INTENT, false,
                        PayOutcome.SERVICE_UNAVAILABLE, "db:" + rootKind(ex)));
    }

    private CompletableFuture<ClaimOutcome> resumeRefund(ClaimRecord rec, long nowMs) {
        UUID opId = rec.opId();
        return ledger.sourceRefund(opId, "claim-refund", rec.playerUuid(), rec.amountMinor())
                .thenCompose(pay -> {
                    if (pay.ok()) {
                        return db.callAsync(() -> db.compareAndTransitionClaimState(
                                        opId, Set.of(ClaimState.REFUND_PENDING), ClaimState.REFUNDED, nowMs))
                                .thenCompose(moved -> moved
                                        ? CompletableFuture.completedFuture(new ClaimOutcome(
                                                opId, ClaimState.REFUNDED, true, PayOutcome.OK, "refunded"))
                                        : reloadOutcome(opId, ClaimState.REFUND_PENDING, "refunded-transition-failed"));
                    }
                    if (pay.outcome() == PayOutcome.REJECTED_DEFINITE) {
                        // Definite refusal: keep REFUND_PENDING visible for operators; never silently drop.
                        return bumpAndPending(rec, nowMs, pay)
                                .thenApply(bumped -> new ClaimOutcome(opId, ClaimState.REFUND_PENDING,
                                        false, PayOutcome.REJECTED_DEFINITE, "refund-rejected"));
                    }
                    return bumpAndPending(rec, nowMs, pay)
                            .thenApply(bumped -> new ClaimOutcome(opId, ClaimState.REFUND_PENDING,
                                    false, pay.outcome(), "refund-unknown-retry"));
                })
                .exceptionally(ex -> new ClaimOutcome(opId, ClaimState.REFUND_PENDING, false,
                        PayOutcome.SERVICE_UNAVAILABLE, "db:" + rootKind(ex)));
    }

    private CompletableFuture<ClaimOutcome> reloadOutcome(UUID opId, ClaimState fallback, String detail) {
        return db.callAsync(() -> db.findClaimByOpId(opId))
                .thenApply(found -> found
                        .map(rec -> new ClaimOutcome(opId, rec.state(), rec.state().isTerminal(),
                                rec.state().isTerminal() ? PayOutcome.OK : PayOutcome.REJECTED_DEFINITE, detail))
                        .orElse(new ClaimOutcome(opId, fallback, false,
                                PayOutcome.REJECTED_DEFINITE, detail)))
                .exceptionally(ex -> new ClaimOutcome(opId, fallback, false,
                        PayOutcome.SERVICE_UNAVAILABLE, "db:" + rootKind(ex)));
    }

    private CompletableFuture<Boolean> bumpAndPending(ClaimRecord rec, long nowMs, Pay pay) {
        int nextAttempts = rec.attempts() + 1;
        long nextRetry = nowMs + backoffMs(nextAttempts);
        return db.callAsync(() -> db.bumpClaimRetry(rec.opId(), nextAttempts, nextRetry, nowMs))
                .exceptionally(ex -> false);
    }

    private static String rootKind(Throwable ex) {
        Throwable cursor = ex;
        while (cursor.getCause() != null) {
            cursor = cursor.getCause();
        }
        return cursor.getClass().getSimpleName();
    }
}
