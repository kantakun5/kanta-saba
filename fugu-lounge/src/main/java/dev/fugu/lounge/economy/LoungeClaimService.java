package dev.fugu.lounge.economy;

import dev.fugu.api.entitlement.VerifiedItemPayload;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.api.operation.OperationService;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.ClaimRecord;
import dev.fugu.lounge.db.LoungeDatabase.ClaimSourceKind;
import dev.fugu.lounge.db.LoungeDatabase.ClaimState;
import dev.fugu.lounge.db.LoungeDatabase.LegacyQuarantineRecord;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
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
 * Furniture pickup 受取権 (claim entitlement) service, plus the B-238 legacy {@code PURCHASE}
 * migration gate (design §8.2).
 *
 * <p>Since B-238, a legacy {@code PURCHASE} charge/refund/delivery is never issued automatically:
 * {@link #purchase} and {@link #beginRefund} are fail-closed, {@link #retryDueClaims} and
 * {@link #deliverAllEntitled} skip {@code PURCHASE} rows entirely, and {@link #deliverPending}
 * refuses them. Pre-existing {@code PURCHASE} rows are resolved only by {@link
 * #evaluateLegacyPurchaseGateAsync} (tombstone / delivered-proof / already-migrated archive, or
 * quarantine into {@code lounge_claims_legacy_quarantine} with the live row untouched) and by the
 * administrator-only explicit migration {@link #migrateLegacyPurchaseEntitlementAsync}. New
 * purchases go through {@code TraderEquipmentService} (quote + commit) into Core mail instead.
 *
 * <p>{@code PICKUP} entitlements keep the full pre-B-238 contract: durable {@code INTENT} first,
 * CAS-guarded delivery on the configured delivery executor (never the DB thread), and
 * inventory-full / offline keeps {@code ENTITLED} for later delivery.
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

    /**
     * Core-facing port for the legacy gate / explicit migration (design §8.2). Implemented by
     * {@code FuguLoungePlugin} over {@code fugu-core-api} services; tests substitute a fake. Every
     * method fails closed (failed future / exception / {@code false}) when Core is unavailable —
     * callers then quarantine and keep the gate closed instead of guessing.
     */
    public interface LegacyCorePort {
        CompletableFuture<OperationInspectionResult> inspect(ExpectedOperationContract contract);

        CompletableFuture<OperationService.OperationExecutionResult> abort(
                ExpectedOperationContract contract, AuthorizedOperationToken token);

        CompletableFuture<OperationService.OperationExecutionResult> executeMigration(
                ExpectedOperationContract migrationContract,
                ExpectedOperationContract expectedSink,
                ExpectedOperationContract expectedRefund,
                VerifiedItemPayload verifiedItem,
                AuthorizedOperationToken token);

        /** Issues a sealed token for {@code scope} bound to {@code contract} (never a charge token). */
        AuthorizedOperationToken issueToken(OperationAuthScope scope, ExpectedOperationContract contract);

        /** Builds and Core-verifies the canonical unit item for one legacy type (with trader tag). */
        VerifiedItemPayload verifyMigrationItem(LoungeType type);

        /**
         * True only when the authoritative offline {@code .dat} snapshot proves the item carrying
         * {@code fugu_lounge:claim_op_id == opId} was already delivered to this player.
         */
        CompletableFuture<Boolean> snapshotProvesDelivered(UUID playerUuid, UUID opId);
    }

    /** Per-scan counts from {@link #evaluateLegacyPurchaseGateAsync}. */
    public record LegacyGateReport(
            int scanned,
            int archivedDelivered,
            int archivedRefunded,
            int tombstonedIntent,
            int quarantined,
            boolean gateOpen) {}

    /** Verdict of one explicit administrator migration ({@code --evidence-id} required). */
    public record LegacyMigrationOutcome(
            UUID opId,
            boolean ok,
            String detail,
            String operationIdOrNull,
            String entitlementIdOrNull) {
        public LegacyMigrationOutcome {
            Objects.requireNonNull(opId, "opId");
            detail = detail == null ? "" : detail;
        }
    }

    private final LoungeDatabase db;
    private final Ledger ledger;
    private final Executor deliveryExecutor;
    private final Set<UUID> inFlightDeliveries = ConcurrentHashMap.newKeySet();
    private volatile LegacyCorePort legacyCorePort;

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

    /** Wires the Core port used by the legacy gate and explicit migration (null = fail closed). */
    public void setLegacyCorePort(LegacyCorePort legacyCorePort) {
        this.legacyCorePort = legacyCorePort;
    }

    public LegacyCorePort legacyCorePort() {
        return legacyCorePort;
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
     * Legacy PURCHASE entry point — permanently disabled since B-238 (design §8.2). New purchases
     * are issued only through {@code TraderEquipmentService} quote/commit into Core mail, after
     * the legacy migration gate has cleared. This method never inserts a claim row and never
     * charges, regardless of the DB financial gate.
     */
    public CompletableFuture<ClaimOutcome> purchase(
            UUID opId, UUID playerUuid, LoungeType loungeType, long priceMinor, long nowMs) {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        return CompletableFuture.completedFuture(new ClaimOutcome(
                opId, ClaimState.INTENT, false, PayOutcome.REJECTED_DEFINITE,
                "legacy-purchase-disabled"));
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
     * Legacy refund issuer — permanently disabled since B-238 (design §8.2). Pre-existing
     * {@code REFUND_PENDING} rows are resolved only by the gate scan (archive {@code REFUNDED}
     * iff the Core refund contract is {@code COMMITTED_VERIFIED}, otherwise quarantine); no new
     * refund is ever issued from {@code lounge_claims}.
     */
    public CompletableFuture<ClaimOutcome> beginRefund(UUID opId, long nowMs) {
        Objects.requireNonNull(opId, "opId");
        return CompletableFuture.completedFuture(new ClaimOutcome(
                opId, ClaimState.REFUND_PENDING, false, PayOutcome.REJECTED_DEFINITE,
                "legacy-refund-disabled"));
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
                    if (rec.sourceKind() == ClaimSourceKind.PURCHASE) {
                        // B-238 §8.2: legacy PURCHASE rows are never auto-delivered again
                        // (ENTITLED alone does not prove undelivered). Gate/migration only.
                        return CompletableFuture.completedFuture(new ClaimOutcome(
                                opId, rec.state(), false, PayOutcome.REJECTED_DEFINITE,
                                "legacy-purchase-delivery-disabled"));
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

    /**
     * Delivers every ENTITLED {@code PICKUP} claim of one player (login / space-freed hook),
     * strictly in claim order. Legacy {@code PURCHASE} rows are skipped unconditionally.
     */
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
                        if (rec.sourceKind() == ClaimSourceKind.PICKUP
                                && (rec.state() == ClaimState.ENTITLED
                                        || rec.state() == ClaimState.DELIVERING)) {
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
     * Retries only {@code PICKUP} deliveries: stuck {@code DELIVERING} pickups resume, and when a
     * deliverer is supplied every ENTITLED pickup is attempted. Legacy {@code PURCHASE} rows
     * ({@code INTENT} / {@code REFUND_PENDING} / {@code ENTITLED} / {@code DELIVERING}) are never
     * charged, refunded, or delivered here — the migration gate owns them (design §8.2). A closed
     * financial gate skips everything (empty list).
     */
    public CompletableFuture<List<ClaimOutcome>> retryDueClaims(long nowMs, ItemDeliverer deliverer) {
        if (gateClosed()) {
            return CompletableFuture.completedFuture(List.of());
        }
        return db.callAsync(() -> db.listDueClaims(nowMs))
                .thenCompose(due -> {
                    List<CompletableFuture<ClaimOutcome>> futures = new ArrayList<>();
                    for (ClaimRecord rec : due) {
                        if (rec.state() == ClaimState.DELIVERING
                                && rec.sourceKind() == ClaimSourceKind.PICKUP
                                && deliverer != null) {
                            futures.add(deliverPending(rec.opId(), deliverer, nowMs));
                        }
                    }
                    CompletableFuture<List<ClaimOutcome>> stuckDone =
                            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                                    .thenApply(ignored -> futures.stream().map(f -> f.join()).toList());
                    if (deliverer == null) {
                        return stuckDone;
                    }
                    return stuckDone.thenCompose(list -> db.callAsync(() -> db.listClaimsByState(ClaimState.ENTITLED))
                            .thenCompose(entitled -> {
                                List<CompletableFuture<ClaimOutcome>> deliverFutures = new ArrayList<>();
                                for (ClaimRecord rec : entitled) {
                                    if (rec.sourceKind() == ClaimSourceKind.PICKUP) {
                                        deliverFutures.add(deliverPending(rec.opId(), deliverer, nowMs));
                                    }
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

    // ---------------------------------------------------------------------------------------------
    // B-238 legacy PURCHASE migration gate + explicit migration (design §8.2)
    // ---------------------------------------------------------------------------------------------

    /** Legacy sink contract for one old purchase charge ({@code lng-<opId>-claim-charge}). */
    public static ExpectedOperationContract legacySinkContract(
            UUID opId, UUID playerUuid, String currencyId, long amountMinor) {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        return ExpectedOperationContract.legacyLoungeSink(
                "lng-" + opId + "-claim-charge",
                playerUuid.toString(),
                currencyId == null || currencyId.isBlank() ? LoungeConfigCurrencyFallback.FALLBACK : currencyId,
                amountMinor,
                LoungeEconomy.REASON);
    }

    /** Legacy refund contract for one old purchase ({@code lng-<opId>-claim-refund}). */
    public static ExpectedOperationContract legacyRefundContract(
            UUID opId, UUID playerUuid, String currencyId, long amountMinor) {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        return ExpectedOperationContract.legacySourceRefund(
                "lng-" + opId + "-claim-refund",
                playerUuid.toString(),
                currencyId == null || currencyId.isBlank() ? LoungeConfigCurrencyFallback.FALLBACK : currencyId,
                amountMinor,
                LoungeEconomy.REASON);
    }

    /** Migration contract for one old purchase ({@code lng-mig-<opId>}, 0 charge / 0 legs). */
    public static ExpectedOperationContract legacyMigrationContract(
            UUID opId, UUID playerUuid, VerifiedItemPayload verified) {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(verified, "verified");
        return ExpectedOperationContract.legacyLoungeMigrationEntitlement(
                "lng-mig-" + opId,
                playerUuid.toString(),
                "item",
                verified.canonicalPayloadJson(),
                verified.payloadSha256(),
                opId.toString());
    }

    private String currencyId() {
        try {
            String currency = ledger == null ? null : ledger.currencyId();
            return currency == null || currency.isBlank()
                    ? LoungeConfigCurrencyFallback.FALLBACK
                    : currency;
        } catch (RuntimeException ex) {
            return LoungeConfigCurrencyFallback.FALLBACK;
        }
    }

    /** Tiny holder so the fallback currency id has one literal definition site. */
    private static final class LoungeConfigCurrencyFallback {
        static final String FALLBACK = "fugu_coin";

        private LoungeConfigCurrencyFallback() {}
    }

    /**
     * Runs the legacy {@code PURCHASE} cutover gate (design §8.2) over every non-terminal
     * {@code PURCHASE} row, sequentially. {@code PICKUP} rows are never touched. No new Core mail
     * is ever created here: rows are either archived (tombstoned INTENT, snapshot-proven or
     * already-migrated ENTITLED/DELIVERING, Core-verified REFUNDED) or quarantined into the
     * separate table with the live row left byte-for-byte unchanged. The returned
     * {@code gateOpen} is recomputed from the DB after the scan (zero open purchases AND zero
     * unresolved quarantine rows); re-running the scan is idempotent and re-evaluates previously
     * quarantined rows still live in {@code lounge_claims}.
     */
    public CompletableFuture<LegacyGateReport> evaluateLegacyPurchaseGateAsync(long nowMs) {
        return db.callAsync(() -> db.listClaimsBySourceKind(ClaimSourceKind.PURCHASE))
                .thenCompose(all -> {
                    List<ClaimRecord> open = new ArrayList<>();
                    for (ClaimRecord rec : all) {
                        if (!rec.state().isTerminal()) {
                            open.add(rec);
                        }
                    }
                    int[] counts = new int[5]; // scanned, delivered, refunded, tombstoned, quarantined
                    return processGateRows(open, 0, nowMs, counts)
                            .thenCompose(ignored -> db.callAsync(() -> db.isLegacyPurchaseGateClear())
                                    .thenApply(clear -> new LegacyGateReport(
                                            counts[0], counts[1], counts[2], counts[3], counts[4], clear)));
                })
                .exceptionally(ex -> new LegacyGateReport(0, 0, 0, 0, 0, false));
    }

    private CompletableFuture<Void> processGateRows(
            List<ClaimRecord> rows, int index, long nowMs, int[] counts) {
        if (index >= rows.size()) {
            return CompletableFuture.completedFuture(null);
        }
        ClaimRecord rec = rows.get(index);
        counts[0]++;
        return processGateRow(rec, nowMs, counts)
                .handle((ignored, err) -> null)
                .thenCompose(ignored -> processGateRows(rows, index + 1, nowMs, counts));
    }

    private CompletableFuture<Void> processGateRow(ClaimRecord rec, long nowMs, int[] counts) {
        return switch (rec.state()) {
            case INTENT -> processIntentRow(rec, nowMs, counts);
            case ENTITLED, DELIVERING -> processEntitledRow(rec, nowMs, counts);
            case REFUND_PENDING -> processRefundPendingRow(rec, nowMs, counts);
            case DELIVERED, REFUNDED -> CompletableFuture.completedFuture(null);
        };
    }

    private CompletableFuture<Void> processIntentRow(ClaimRecord rec, long nowMs, int[] counts) {
        LegacyCorePort port = legacyCorePort;
        if (port == null) {
            return quarantineRow(rec, "LEGACY_INTENT_LOOKUP_UNAVAILABLE", "core-port-unavailable", nowMs, counts);
        }
        ExpectedOperationContract sink;
        try {
            sink = legacySinkContract(rec.opId(), rec.playerUuid(), currencyId(), rec.amountMinor());
        } catch (RuntimeException ex) {
            return quarantineRow(rec, "LEGACY_INTENT_BAD_CONTRACT", rootKind(ex), nowMs, counts);
        }
        CompletableFuture<OperationInspectionResult> inspection;
        try {
            inspection = port.inspect(sink);
        } catch (RuntimeException ex) {
            return quarantineRow(rec, "LEGACY_INTENT_LOOKUP_UNAVAILABLE", rootKind(ex), nowMs, counts);
        }
        if (inspection == null) {
            return quarantineRow(rec, "LEGACY_INTENT_LOOKUP_UNAVAILABLE", "null-inspection", nowMs, counts);
        }
        return inspection.handle((result, err) -> {
                    if (err != null || result == null) {
                        return "quarantine:LEGACY_INTENT_LOOKUP_UNAVAILABLE";
                    }
                    return switch (result.ledgerStatus()) {
                        case ABSENT_STILL_POSSIBLE -> "abort";
                        case ABORTED_FENCED -> "archive-intent-tombstoned";
                        case COMMITTED_VERIFIED -> "quarantine:LEGACY_INTENT_CHARGED";
                        case CONTRADICTORY_OR_CORRUPT -> "quarantine:LEGACY_INTENT_CONTRADICTORY";
                        case LOOKUP_UNAVAILABLE -> "quarantine:LEGACY_INTENT_LOOKUP_UNAVAILABLE";
                    };
                })
                .thenCompose(action -> {
                    if (action.startsWith("quarantine:")) {
                        return quarantineRow(
                                rec, action.substring("quarantine:".length()), "intent-inspect", nowMs, counts);
                    }
                    if ("archive-intent-tombstoned".equals(action)) {
                        return archiveRow(rec, null, "intent-already-tombstoned", nowMs, counts, 3);
                    }
                    AuthorizedOperationToken token;
                    try {
                        token = port.issueToken(OperationAuthScope.ABORT_EXISTING_CONTRACT, sink);
                    } catch (RuntimeException ex) {
                        return quarantineRow(rec, "LEGACY_INTENT_ABORT_UNRESOLVED", rootKind(ex), nowMs, counts);
                    }
                    CompletableFuture<OperationService.OperationExecutionResult> abortFuture;
                    try {
                        abortFuture = port.abort(sink, token);
                    } catch (RuntimeException ex) {
                        return quarantineRow(rec, "LEGACY_INTENT_ABORT_UNRESOLVED", rootKind(ex), nowMs, counts);
                    }
                    if (abortFuture == null) {
                        return quarantineRow(rec, "LEGACY_INTENT_ABORT_UNRESOLVED", "null-abort", nowMs, counts);
                    }
                    return abortFuture.handle((result, abortErr) -> {
                                if (abortErr == null && result != null
                                        && result.status()
                                                == OperationService.OperationExecutionStatus.ABORTED_FENCED) {
                                    return "archived";
                                }
                                if (abortErr == null && result != null
                                        && result.status()
                                                == OperationService.OperationExecutionStatus.COMMITTED_VERIFIED) {
                                    return "quarantine:LEGACY_INTENT_CHARGED_ON_ABORT";
                                }
                                return "quarantine:LEGACY_INTENT_ABORT_UNRESOLVED";
                            })
                            .thenCompose(outcome -> outcome.startsWith("quarantine:")
                                    ? quarantineRow(
                                            rec, outcome.substring("quarantine:".length()), "intent-abort", nowMs, counts)
                                    : archiveRow(rec, null, "intent-tombstoned-aborted-fenced", nowMs, counts, 3));
                });
    }

    private CompletableFuture<Void> processEntitledRow(ClaimRecord rec, long nowMs, int[] counts) {
        LegacyCorePort port = legacyCorePort;
        String unprovenReason = rec.state() == ClaimState.DELIVERING
                ? "LEGACY_DELIVERING_UNPROVEN"
                : "LEGACY_ENTITLED_UNPROVEN";
        if (port == null) {
            return quarantineRow(rec, unprovenReason, "core-port-unavailable", nowMs, counts);
        }
        CompletableFuture<Boolean> snapshotProof;
        try {
            snapshotProof = port.snapshotProvesDelivered(rec.playerUuid(), rec.opId());
        } catch (RuntimeException ex) {
            snapshotProof = CompletableFuture.completedFuture(false);
        }
        if (snapshotProof == null) {
            snapshotProof = CompletableFuture.completedFuture(false);
        }
        return snapshotProof.handle((proved, err) -> Boolean.TRUE.equals(proved) && err == null)
                .thenCompose(proved -> {
                    if (proved) {
                        return archiveRow(rec, ClaimState.DELIVERED, "snapshot-claim-op-id-proof", nowMs, counts, 1);
                    }
                    return migrationAlreadyCommitted(rec, port)
                            .thenCompose(already -> already
                                    ? archiveRow(rec, ClaimState.DELIVERED, "migration-already-committed", nowMs, counts, 1)
                                    : quarantineRow(rec, unprovenReason, "no-delivery-proof", nowMs, counts));
                });
    }

    /** True iff a {@code lng-mig-<opId>} entitlement contract is already COMMITTED_VERIFIED in Core. */
    private CompletableFuture<Boolean> migrationAlreadyCommitted(ClaimRecord rec, LegacyCorePort port) {
        if (rec.loungeType() == null) {
            return CompletableFuture.completedFuture(false);
        }
        ExpectedOperationContract migration;
        try {
            VerifiedItemPayload verified = port.verifyMigrationItem(rec.loungeType());
            if (verified == null) {
                return CompletableFuture.completedFuture(false);
            }
            migration = legacyMigrationContract(rec.opId(), rec.playerUuid(), verified);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(false);
        }
        CompletableFuture<OperationInspectionResult> inspection;
        try {
            inspection = port.inspect(migration);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(false);
        }
        if (inspection == null) {
            return CompletableFuture.completedFuture(false);
        }
        return inspection.handle((result, err) -> err == null && result != null
                && result.ledgerStatus() == OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED);
    }

    private CompletableFuture<Void> processRefundPendingRow(ClaimRecord rec, long nowMs, int[] counts) {
        LegacyCorePort port = legacyCorePort;
        if (port == null) {
            return quarantineRow(rec, "LEGACY_REFUND_PENDING_UNPROVEN", "core-port-unavailable", nowMs, counts);
        }
        ExpectedOperationContract refund;
        try {
            refund = legacyRefundContract(rec.opId(), rec.playerUuid(), currencyId(), rec.amountMinor());
        } catch (RuntimeException ex) {
            return quarantineRow(rec, "LEGACY_REFUND_PENDING_UNPROVEN", "bad-contract:" + rootKind(ex), nowMs, counts);
        }
        CompletableFuture<OperationInspectionResult> inspection;
        try {
            inspection = port.inspect(refund);
        } catch (RuntimeException ex) {
            return quarantineRow(rec, "LEGACY_REFUND_PENDING_UNPROVEN", rootKind(ex), nowMs, counts);
        }
        if (inspection == null) {
            return quarantineRow(rec, "LEGACY_REFUND_PENDING_UNPROVEN", "null-inspection", nowMs, counts);
        }
        return inspection.handle((result, err) -> {
                    if (err == null && result != null
                            && result.ledgerStatus()
                                    == OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED) {
                        return "archive";
                    }
                    String status = result == null ? "null" : result.ledgerStatus().name();
                    return "quarantine:" + status;
                })
                .thenCompose(outcome -> outcome.startsWith("quarantine:")
                        ? quarantineRow(
                                rec, "LEGACY_REFUND_PENDING_UNPROVEN", outcome.substring("quarantine:".length()), nowMs, counts)
                        : archiveRow(rec, ClaimState.REFUNDED, "refund-committed-verified", nowMs, counts, 2));
    }

    private CompletableFuture<Void> quarantineRow(
            ClaimRecord rec, String reasonCode, String notes, long nowMs, int[] counts) {
        LegacyQuarantineRecord quarantine = new LegacyQuarantineRecord(
                rec.opId(), reasonCode, legacyNotes(rec, notes), nowMs);
        return db.callAsync(() -> db.quarantineLegacyClaim(quarantine))
                .thenApply(inserted -> {
                    counts[4]++;
                    return null;
                })
                .handle((ignored, ex) -> null);
    }

    private CompletableFuture<Void> archiveRow(
            ClaimRecord rec,
            ClaimState terminalStateOrNull,
            String archiveReason,
            long nowMs,
            int[] counts,
            int countIndex) {
        return db.callAsync(() -> db.archiveAndDeleteClaim(
                        rec.opId(), terminalStateOrNull, archiveReason, nowMs))
                .thenApply(archived -> {
                    if (archived) {
                        counts[countIndex]++;
                    } else {
                        counts[4]++;
                    }
                    return null;
                })
                .handle((ignored, ex) -> null);
    }

    private static String legacyNotes(ClaimRecord rec, String extra) {
        String type = rec.loungeType() == null ? "unknown" : rec.loungeType().name();
        String safeExtra = extra == null ? "" : extra;
        return "state=" + rec.state().name() + " type=" + type + " amountMinor=" + rec.amountMinor()
                + (safeExtra.isEmpty() ? "" : " detail=" + safeExtra);
    }

    /**
     * Explicit administrator migration of one already-paid legacy purchase into Core mail
     * (design §8.2/§3.1-3). Requires {@code confirmUndelivered} plus a non-blank {@code evidenceId}
     * (the command's mandatory {@code --evidence-id}); both are re-validated here so no caller can
     * bypass them. On Core {@code COMMITTED_VERIFIED} the live row is archived as {@code DELIVERED}
     * and its quarantine row deleted in the same DB TX; on any other outcome the row is untouched.
     * Re-running after a crash between Core commit and archive is idempotent (Core replay).
     */
    public CompletableFuture<LegacyMigrationOutcome> migrateLegacyPurchaseEntitlementAsync(
            UUID opId, String evidenceId, boolean confirmUndelivered, long nowMs) {
        Objects.requireNonNull(opId, "opId");
        if (evidenceId == null || evidenceId.isBlank()) {
            return CompletableFuture.completedFuture(
                    new LegacyMigrationOutcome(opId, false, "evidence-id-required", null, null));
        }
        if (!confirmUndelivered) {
            return CompletableFuture.completedFuture(
                    new LegacyMigrationOutcome(opId, false, "confirm-undelivered-required", null, null));
        }
        LegacyCorePort port = legacyCorePort;
        if (port == null) {
            return CompletableFuture.completedFuture(
                    new LegacyMigrationOutcome(opId, false, "core-port-unavailable", null, null));
        }
        return db.callAsync(() -> db.findClaimByOpId(opId))
                .thenCompose(found -> {
                    if (found.isEmpty()) {
                        return db.callAsync(() -> db.findArchivedClaim(opId))
                                .thenApply(archived -> archived.isPresent()
                                        ? new LegacyMigrationOutcome(opId, true, "already-archived", null, null)
                                        : new LegacyMigrationOutcome(opId, false, "claim-not-found", null, null));
                    }
                    ClaimRecord rec = found.get();
                    if (rec.sourceKind() != ClaimSourceKind.PURCHASE) {
                        return CompletableFuture.completedFuture(new LegacyMigrationOutcome(
                                opId, false, "not-purchase", null, null));
                    }
                    if (rec.state() == ClaimState.DELIVERED || rec.state() == ClaimState.REFUNDED) {
                        return CompletableFuture.completedFuture(new LegacyMigrationOutcome(
                                opId, false, "already-terminal:" + rec.state().name(), null, null));
                    }
                    if (rec.loungeType() == null) {
                        return CompletableFuture.completedFuture(new LegacyMigrationOutcome(
                                opId, false, "type-unknown", null, null));
                    }
                    VerifiedItemPayload verified;
                    try {
                        verified = port.verifyMigrationItem(rec.loungeType());
                    } catch (RuntimeException ex) {
                        return CompletableFuture.completedFuture(new LegacyMigrationOutcome(
                                opId, false, "verify-failed:" + rootKind(ex), null, null));
                    }
                    if (verified == null) {
                        return CompletableFuture.completedFuture(new LegacyMigrationOutcome(
                                opId, false, "verify-failed:null", null, null));
                    }
                    String currency = currencyId();
                    ExpectedOperationContract migration;
                    ExpectedOperationContract sink;
                    ExpectedOperationContract refund;
                    try {
                        migration = legacyMigrationContract(opId, rec.playerUuid(), verified);
                        sink = legacySinkContract(opId, rec.playerUuid(), currency, rec.amountMinor());
                        refund = legacyRefundContract(opId, rec.playerUuid(), currency, rec.amountMinor());
                    } catch (RuntimeException ex) {
                        return CompletableFuture.completedFuture(new LegacyMigrationOutcome(
                                opId, false, "bad-contract:" + rootKind(ex), null, null));
                    }
                    AuthorizedOperationToken token;
                    try {
                        token = port.issueToken(OperationAuthScope.LEGACY_MIGRATION_ENTITLEMENT, migration);
                    } catch (RuntimeException ex) {
                        return CompletableFuture.completedFuture(new LegacyMigrationOutcome(
                                opId, false, "token-refused:" + rootKind(ex), null, null));
                    }
                    if (token == null || token.scope() != OperationAuthScope.LEGACY_MIGRATION_ENTITLEMENT) {
                        return CompletableFuture.completedFuture(new LegacyMigrationOutcome(
                                opId, false, "token-refused:bad-scope", null, null));
                    }
                    CompletableFuture<OperationService.OperationExecutionResult> execution;
                    try {
                        execution = port.executeMigration(migration, sink, refund, verified, token);
                    } catch (RuntimeException ex) {
                        return CompletableFuture.completedFuture(new LegacyMigrationOutcome(
                                opId, false, "execute-failed:" + rootKind(ex), null, null));
                    }
                    if (execution == null) {
                        return CompletableFuture.completedFuture(new LegacyMigrationOutcome(
                                opId, false, "execute-failed:null", null, null));
                    }
                    return execution.handle((result, err) -> {
                                if (err != null || result == null) {
                                    return new LegacyMigrationOutcome(
                                            opId, false, "execute-failed:" + rootKind(err), null, null);
                                }
                                if (result.status() != OperationService.OperationExecutionStatus.COMMITTED_VERIFIED) {
                                    return new LegacyMigrationOutcome(
                                            opId, false, "core:" + result.status().name(),
                                            result.operationIdOrNull(), result.entitlementIdOrNull());
                                }
                                return new LegacyMigrationOutcome(
                                        opId, true, "core-committed",
                                        result.operationIdOrNull(), result.entitlementIdOrNull());
                            })
                            .thenCompose(preliminary -> {
                                if (!preliminary.ok()) {
                                    return CompletableFuture.completedFuture(preliminary);
                                }
                                String reason = "migrated-evidence:" + evidenceId.trim();
                                return db.callAsync(() -> db.archiveAndDeleteClaim(
                                                opId, ClaimState.DELIVERED, reason, nowMs))
                                        .thenApply(archived -> archived
                                                ? new LegacyMigrationOutcome(
                                                        opId, true, "migrated",
                                                        preliminary.operationIdOrNull(),
                                                        preliminary.entitlementIdOrNull())
                                                : new LegacyMigrationOutcome(
                                                        opId, false, "archive-failed",
                                                        preliminary.operationIdOrNull(),
                                                        preliminary.entitlementIdOrNull()));
                            });
                })
                .exceptionally(ex -> new LegacyMigrationOutcome(
                        opId, false, "db:" + rootKind(ex), null, null));
    }

    private static String rootKind(Throwable ex) {
        Throwable cursor = ex;
        while (cursor.getCause() != null) {
            cursor = cursor.getCause();
        }
        return cursor.getClass().getSimpleName();
    }
}
