package dev.fugu.gacha;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.OperationStatus;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * B-279 D-5 startup auto-resume (design §3.3/§3.6), S2 wiring side.
 *
 * <p>Phase 1 (before {@code runStartupRecovery}): every {@code PENDING_CHARGE} row is looked up
 * through the read-only Core API ({@code lookupSinkChargeAsync}) under ONE service-wide
 * deadline (first lookup start + the configured budget, 3s by default; B-01): each wait is
 * capped at the remaining time and, once the deadline passes, no further Core lookup is
 * enqueued — the row falls back to {@code UNKNOWN_FREEZE} immediately.
 * The verdict maps to the Wave-0 ledger transitions: FOUND+COMMITTED -&gt;
 * {@code CHARGE_CONFIRMED_PENDING_FULFILL} (charge_op_id recorded), NOT_FOUND -&gt;
 * {@code UNKNOWN_FREEZE} (Fix-5: NOT_FOUND freezing, never auto-rejected), PAYLOAD_MISMATCH -&gt; {@code LEDGER_CONTRADICTION_FROZEN},
 * and UNSUPPORTED/ERROR/timeout/non-COMMITTED FOUND -&gt; {@code UNKNOWN_FREEZE} (left in place so
 * stage3a applies the legacy {@code CHARGE_UNKNOWN_FROZEN} freeze). The same lookup is also
 * exposed as {@link GachaLedgerDb.RecoveryHooks#lookupPendingCharge} and consulted by
 * {@code runStartupRecovery} before stage3a; decisions are cached per attempt for this service's
 * lifetime so the Core lookup runs at most once per attempt.
 *
 * <p>Phase 2 (after startup recovery, once {@code GachaPullService} exists): charge-confirmed
 * attempts without a business-completion row are handed to the S1 refulfill entry point
 * ({@code GachaPullService.refulfillPaymentAttemptFromRecovery}). The S1 side re-checks the
 * completion row inside its fulfillment TX (double-fulfill prevention); a failure here leaves the
 * frozen state untouched. {@code CHARGE_UNKNOWN_FROZEN}, refund residues, contradiction freezes
 * and delivery-unknown rows are never touched by either phase.
 */
public final class GachaRecoveryService {

    /**
     * Default TOTAL budget for all Core lookups of this service (design §3.6: startup impact at
     * most 3 seconds overall, shared by Phase 1 and the {@code RecoveryHooks} fallback path).
     */
    public static final Duration DEFAULT_LOOKUP_TIMEOUT = Duration.ofSeconds(3);
    /** Phase-1 row cap; anything beyond keeps the legacy freeze (fail-closed). */
    public static final int MAX_PENDING_CHARGE_LOOKUPS = 1000;
    /** Phase-2 row cap per startup. */
    public static final int MAX_REFULFILL_ATTEMPTS = 1000;

    /**
     * Refulfill callback supplied by the plugin (S1 {@code GachaPullService} entry point).
     * Returns {@code true} only when the attempt was actually fulfilled by this call (B-09);
     * {@code false} means not fulfilled / not a target (the frozen state is kept).
     */
    @FunctionalInterface
    public interface AttemptRefulfiller {
        boolean refulfill(String attemptId);
    }

    /**
     * Phase-1 outcome counts (log/visibility only). {@code lookedUp} counts the rows actually
     * enqueued to Core within the shared deadline during this phase and {@code deadlineExceeded}
     * counts the rows short-circuited to {@code UNKNOWN_FREEZE} without any Core call (B-01).
     */
    public record LookupPhaseReport(
            int scanned,
            int confirmed,
            int rejected,
            int contradiction,
            int unknownFrozen,
            int lookedUp,
            int deadlineExceeded) {}

    private final GachaLedgerDb ledger;
    private final Function<CurrencyService.ChargeLookupRequest, CompletableFuture<CurrencyService.ChargeLookupResult>>
            lookupFunction;
    /** Total budget for every lookup of this service (single shared deadline; B-01). */
    private final Duration lookupTimeout;
    private final LongSupplier nanoClock;
    private final Logger logger;
    private final ConcurrentHashMap<String, GachaLedgerDb.PendingChargeDecision> decisionCache =
            new ConcurrentHashMap<>();
    /** Shared deadline (nanoClock domain); {@code Long.MIN_VALUE} = not yet initialized. */
    private final AtomicLong deadlineNanos = new AtomicLong(Long.MIN_VALUE);
    private final AtomicInteger lookupsEnqueued = new AtomicInteger();
    private final AtomicInteger deadlineExceededCount = new AtomicInteger();
    private final AtomicBoolean deadlineExceededLogged = new AtomicBoolean();

    /**
     * Production constructor: resolves {@link CurrencyService} lazily per lookup (a missing
     * registration yields the fail-closed UNSUPPORTED verdict, never an exception).
     */
    public GachaRecoveryService(
            GachaLedgerDb ledger, Supplier<CurrencyService> currencySupplier, Logger logger) {
        this(
                ledger,
                request -> {
                    CurrencyService currency = currencySupplier == null ? null : currencySupplier.get();
                    if (currency == null) {
                        return CompletableFuture.completedFuture(
                                CurrencyService.ChargeLookupResult.unsupported());
                    }
                    return currency.lookupSinkChargeAsync(request);
                },
                DEFAULT_LOOKUP_TIMEOUT,
                logger);
    }

    /** Test/embedding constructor with an explicit lookup function and total timeout budget. */
    GachaRecoveryService(
            GachaLedgerDb ledger,
            Function<CurrencyService.ChargeLookupRequest, CompletableFuture<CurrencyService.ChargeLookupResult>>
                    lookupFunction,
            Duration lookupTimeout,
            Logger logger) {
        this(ledger, lookupFunction, lookupTimeout, logger, System::nanoTime);
    }

    /**
     * Test constructor with an injectable nano clock so deadline behavior is deterministic:
     * {@code lookupTimeout} is the TOTAL budget measured from the first Core lookup onwards.
     */
    GachaRecoveryService(
            GachaLedgerDb ledger,
            Function<CurrencyService.ChargeLookupRequest, CompletableFuture<CurrencyService.ChargeLookupResult>>
                    lookupFunction,
            Duration lookupTimeout,
            Logger logger,
            LongSupplier nanoClock) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.lookupFunction = Objects.requireNonNull(lookupFunction, "lookupFunction");
        this.lookupTimeout =
                lookupTimeout == null || lookupTimeout.isNegative() || lookupTimeout.isZero()
                        ? DEFAULT_LOOKUP_TIMEOUT
                        : lookupTimeout;
        this.nanoClock = nanoClock == null ? System::nanoTime : nanoClock;
        this.logger = logger == null ? Logger.getLogger("dev.fugu.gacha.recovery") : logger;
    }

    /**
     * B-01: the single deadline shared by Phase 1 and the {@code RecoveryHooks} path, lazily
     * fixed at the first Core lookup ({@code now + total budget}). Both entry points funnel
     * through {@link #lookupPendingCharge}, so they always observe the same deadline.
     */
    private long ensureDeadlineNanos() {
        while (true) {
            long current = deadlineNanos.get();
            if (current != Long.MIN_VALUE) {
                return current;
            }
            long candidate = nanoClock.getAsLong() + lookupTimeout.toNanos();
            if (deadlineNanos.compareAndSet(Long.MIN_VALUE, candidate)) {
                return candidate;
            }
        }
    }

    /** Remaining Core-lookup budget in nanoseconds (may be negative once the deadline passes). */
    private long remainingNanos() {
        return ensureDeadlineNanos() - nanoClock.getAsLong();
    }

    /** Hook view of this service for {@code GachaLedgerDb.runStartupRecovery(RecoveryHooks)}. */
    public GachaLedgerDb.RecoveryHooks asRecoveryHooks() {
        return new GachaLedgerDb.RecoveryHooks() {
            @Override
            public GachaLedgerDb.PendingChargeDecision lookupPendingCharge(
                    GachaLedgerDb.PaymentAttemptRow row) {
                return GachaRecoveryService.this.lookupPendingCharge(row);
            }
        };
    }

    /**
     * {@link GachaLedgerDb.RecoveryHooks#lookupPendingCharge} implementation: one read-only Core
     * lookup for one {@code PENDING_CHARGE} row. Never throws; every failure path is the
     * fail-closed {@code UNKNOWN_FREEZE} verdict.
     */
    public GachaLedgerDb.PendingChargeDecision lookupPendingCharge(GachaLedgerDb.PaymentAttemptRow row) {
        if (row == null || row.attemptId() == null || row.attemptId().isBlank()) {
            return GachaLedgerDb.PendingChargeDecision.unknownFreeze();
        }
        GachaLedgerDb.PendingChargeDecision cached = decisionCache.get(row.attemptId());
        if (cached != null) {
            return cached;
        }
        GachaLedgerDb.PendingChargeDecision decision = computeDecision(row);
        decisionCache.put(row.attemptId(), decision);
        return decision;
    }

    private GachaLedgerDb.PendingChargeDecision computeDecision(GachaLedgerDb.PaymentAttemptRow row) {
        String idemKey = row.chargeIdemKey();
        if (idemKey == null || idemKey.isBlank() || row.playerUuid() == null || row.playerUuid().isBlank()) {
            logger.warning(
                    "gacha recovery: pending-charge row lacks idempotency key/player attempt="
                            + row.attemptId()
                            + " (keeping CHARGE_UNKNOWN_FROZEN)");
            return GachaLedgerDb.PendingChargeDecision.unknownFreeze();
        }
        // Fix-5 (D-5): a blank currencyId can never form a valid ChargeLookupRequest (the
        // request contract requires a non-empty currencyId); freeze unknown instead of throwing.
        if (row.currencyId() == null || row.currencyId().isBlank()) {
            logger.warning(
                    "gacha recovery: pending-charge row lacks currencyId attempt="
                            + row.attemptId()
                            + " (keeping CHARGE_UNKNOWN_FROZEN)");
            return GachaLedgerDb.PendingChargeDecision.unknownFreeze();
        }
        String reason = resolveChargeReason(row);
        if (reason == null) {
            return GachaLedgerDb.PendingChargeDecision.unknownFreeze();
        }
        CurrencyService.ChargeLookupRequest request =
                new CurrencyService.ChargeLookupRequest(
                        new IdempotencyKey(idemKey),
                        new PlayerId(row.playerUuid()),
                        row.currencyId(),
                        extractSinkAccountId(row),
                        row.amountMinor(),
                        reason);
        // B-01: one service-wide deadline. Past it, do not enqueue any Core lookup at all;
        // the row keeps the legacy CHARGE_UNKNOWN_FROZEN outcome via UNKNOWN_FREEZE.
        long remainingNanos = remainingNanos();
        if (remainingNanos <= 0L) {
            deadlineExceededCount.incrementAndGet();
            if (deadlineExceededLogged.compareAndSet(false, true)) {
                logger.warning(
                        "gacha recovery: core lookup deadline ("
                                + lookupTimeout
                                + " total) exceeded; remaining pending-charge rows freeze without a Core lookup");
            }
            return GachaLedgerDb.PendingChargeDecision.unknownFreeze();
        }
        CurrencyService.ChargeLookupResult result;
        try {
            CompletableFuture<CurrencyService.ChargeLookupResult> future = lookupFunction.apply(request);
            if (future == null) {
                return GachaLedgerDb.PendingChargeDecision.unknownFreeze();
            }
            lookupsEnqueued.incrementAndGet();
            result = future.get(remainingNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            logger.warning(
                    "gacha recovery: core charge lookup timed out attempt=" + row.attemptId());
            return GachaLedgerDb.PendingChargeDecision.unknownFreeze();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            logger.warning(
                    "gacha recovery: core charge lookup interrupted attempt=" + row.attemptId());
            return GachaLedgerDb.PendingChargeDecision.unknownFreeze();
        } catch (ExecutionException ex) {
            logger.log(
                    Level.WARNING,
                    "gacha recovery: core charge lookup failed attempt=" + row.attemptId(),
                    ex.getCause());
            return GachaLedgerDb.PendingChargeDecision.unknownFreeze();
        } catch (RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "gacha recovery: core charge lookup threw attempt=" + row.attemptId(),
                    ex);
            return GachaLedgerDb.PendingChargeDecision.unknownFreeze();
        }
        return decisionForResult(result);
    }

    /**
     * Pure verdict mapping (design §3.6): only FOUND+COMMITTED confirms; every other outcome
     * (including FOUND with a non-COMMITTED or absent status) freezes unknown.
     */
    static GachaLedgerDb.PendingChargeDecision decisionForResult(CurrencyService.ChargeLookupResult result) {
        if (result == null || result.status() == null) {
            return GachaLedgerDb.PendingChargeDecision.unknownFreeze();
        }
        return switch (result.status()) {
            case FOUND -> {
                boolean committed =
                        result.operationStatus().isPresent()
                                && result.operationStatus().get() == OperationStatus.COMMITTED;
                if (!committed) {
                    yield GachaLedgerDb.PendingChargeDecision.unknownFreeze();
                }
                String opId = result.operationId().map(op -> op.value()).orElse("");
                String status =
                        result.operationStatus().map(Enum::name).orElse(OperationStatus.COMMITTED.name());
                yield GachaLedgerDb.PendingChargeDecision.confirmedCommitted(opId, status);
            }
            // Fix-5 (D-5): NOT_FOUND only proves the charge was absent at lookup time; without
            // proof it was never charged, the row freezes unknown (stage3a CHARGE_UNKNOWN_FROZEN).
            case NOT_FOUND -> GachaLedgerDb.PendingChargeDecision.unknownFreeze();
            case PAYLOAD_MISMATCH -> GachaLedgerDb.PendingChargeDecision.payloadMismatch();
            case UNSUPPORTED, ERROR -> GachaLedgerDb.PendingChargeDecision.unknownFreeze();
        };
    }

    private String resolveChargeReason(GachaLedgerDb.PaymentAttemptRow row) {
        String stored = row.chargeCoreReason();
        if (stored != null && !stored.isBlank()) {
            return stored;
        }
        try {
            return GachaPaymentPolicy.chargeReason(row.actionKind());
        } catch (IllegalArgumentException ex) {
            logger.warning(
                    "gacha recovery: cannot derive charge reason attempt="
                            + row.attemptId()
                            + " actionKind="
                            + row.actionKind());
            return null;
        }
    }

    /**
     * Sink account from the ledger row: the charge expected-legs JSON records the sink leg
     * ({@code system:sink}); fall back to that literal when the column carries no account.
     */
    static String extractSinkAccountId(GachaLedgerDb.PaymentAttemptRow row) {
        String legs = row.chargeExpectedLegsJson();
        String marker = "\"account\":\"";
        String found = null;
        if (legs != null) {
            int idx = 0;
            while (true) {
                int at = legs.indexOf(marker, idx);
                if (at < 0) {
                    break;
                }
                int start = at + marker.length();
                int end = legs.indexOf('"', start);
                if (end <= start) {
                    break;
                }
                found = legs.substring(start, end);
                idx = end + 1;
            }
        }
        return found == null || found.isBlank() ? "system:sink" : found;
    }

    /**
     * Phase 1: look up every {@code PENDING_CHARGE} row and apply the Wave-0 ledger transitions.
     * Returns counts for the startup log; unknown verdicts stay {@code PENDING_CHARGE} here and
     * are frozen by the following {@code runStartupRecovery} stage3a.
     */
    public LookupPhaseReport runPendingChargeLookupPhase() {
        List<GachaLedgerDb.PaymentAttemptRow> rows;
        try {
            rows = ledger.listPendingChargeAttempts(MAX_PENDING_CHARGE_LOOKUPS);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "gacha recovery: pending-charge list failed", ex);
            return new LookupPhaseReport(0, 0, 0, 0, 0, 0, 0);
        }
        int lookupsBefore = lookupsEnqueued.get();
        int deadlineBefore = deadlineExceededCount.get();
        int confirmed = 0;
        int rejected = 0;
        int contradiction = 0;
        int unknown = 0;
        for (GachaLedgerDb.PaymentAttemptRow row : rows) {
            GachaLedgerDb.PendingChargeDecision decision = lookupPendingCharge(row);
            boolean applied;
            try {
                applied =
                        switch (decision.outcome()) {
                            case CONFIRMED_COMMITTED ->
                                    ledger.markPendingChargeConfirmed(
                                            row.attemptId(), decision.chargeOpId(), decision.chargeStatus());
                            // Fix-5 (D-5): NOT_FOUND never transitions here; the row stays
                            // PENDING_CHARGE for stage3a's CHARGE_UNKNOWN_FROZEN freeze.
                            case NOT_FOUND -> false;
                            case PAYLOAD_MISMATCH -> ledger.markPendingChargeContradiction(row.attemptId());
                            case UNKNOWN_FREEZE -> false;
                        };
            } catch (RuntimeException ex) {
                logger.log(
                        Level.WARNING,
                        "gacha recovery: pending-charge transition failed attempt=" + row.attemptId(),
                        ex);
                applied = false;
            }
            switch (decision.outcome()) {
                case CONFIRMED_COMMITTED -> {
                    if (applied) {
                        confirmed++;
                    } else {
                        unknown++;
                    }
                }
                case NOT_FOUND -> {
                    if (applied) {
                        rejected++;
                    } else {
                        unknown++;
                    }
                }
                case PAYLOAD_MISMATCH -> {
                    if (applied) {
                        contradiction++;
                    } else {
                        unknown++;
                    }
                }
                case UNKNOWN_FREEZE -> unknown++;
            }
        }
        LookupPhaseReport report =
                new LookupPhaseReport(
                        rows.size(),
                        confirmed,
                        rejected,
                        contradiction,
                        unknown,
                        lookupsEnqueued.get() - lookupsBefore,
                        deadlineExceededCount.get() - deadlineBefore);
        logger.info("gacha recovery: pending-charge lookup phase " + report);
        return report;
    }

    /**
     * Phase 2: refulfill charge-confirmed attempts that have no business-completion row yet.
     * Rows with a completion row are skipped here (stage3a already froze those as contradictions
     * when they were {@code CHARGE_CONFIRMED_PENDING_FULFILL} residue); the S1 refulfill entry
     * point re-checks completion inside its own TX as the double-fulfill guard. A throwing
     * attempt is logged and left frozen; it never stops the remaining attempts.
     *
     * @return number of attempts the callback actually fulfilled (returned {@code true}; B-09)
     */
    public int refulfillConfirmedAttempts(AttemptRefulfiller refulfiller) {
        Objects.requireNonNull(refulfiller, "refulfiller");
        List<GachaLedgerDb.PaymentAttemptRow> candidates;
        try {
            candidates = ledger.listChargeConfirmedAttempts(MAX_REFULFILL_ATTEMPTS);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "gacha recovery: charge-confirmed list failed", ex);
            return 0;
        }
        int succeeded = 0;
        int returnedFalse = 0;
        int skippedCompleted = 0;
        int skippedEvidence = 0;
        int failed = 0;
        List<String> targetIds = new ArrayList<>();
        Map<String, String> states = new LinkedHashMap<>();
        for (GachaLedgerDb.PaymentAttemptRow row : candidates) {
            // Fix-5 (D-5): only rows with full charge evidence are auto-refulfilled —
            // CHARGE_CONFIRMED_UNFULFILLED_FROZEN with a recorded COMMITTED charge operation
            // and an allow-listed action kind; everything else keeps its frozen state.
            if (!GachaLedgerDb.isRefulfillEvidenceSufficient(row)) {
                skippedEvidence++;
                continue;
            }
            boolean completed;
            try {
                completed = ledger.hasBusinessCompletion(row);
            } catch (RuntimeException ex) {
                logger.log(
                        Level.WARNING,
                        "gacha recovery: completion check failed attempt=" + row.attemptId(),
                        ex);
                failed++;
                continue;
            }
            if (completed) {
                skippedCompleted++;
                continue;
            }
            targetIds.add(row.attemptId());
            states.put(row.attemptId(), row.state());
        }
        for (String attemptId : targetIds) {
            try {
                boolean fulfilled = refulfiller.refulfill(attemptId);
                if (fulfilled) {
                    succeeded++;
                } else {
                    returnedFalse++;
                }
                logger.info(
                        "gacha recovery: refulfill "
                                + (fulfilled ? "succeeded" : "not fulfilled (frozen state kept)")
                                + " attempt="
                                + attemptId
                                + " fromState="
                                + states.getOrDefault(attemptId, ""));
            } catch (RuntimeException ex) {
                failed++;
                logger.log(
                        Level.WARNING,
                        "gacha recovery: refulfill failed attempt=" + attemptId + " (frozen state kept)",
                        ex);
            }
        }
        logger.info(
                "gacha recovery: refulfill phase candidates="
                        + candidates.size()
                        + " succeeded="
                        + succeeded
                        + " returnedFalse="
                        + returnedFalse
                        + " skippedCompleted="
                        + skippedCompleted
                        + " skippedEvidence="
                        + skippedEvidence
                        + " failed="
                        + failed);
        return succeeded;
    }
}
