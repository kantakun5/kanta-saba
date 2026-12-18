package dev.fugu.tv.purchase;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.config.RecoveryClassifier;
import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.db.TvDbWriter;
import dev.fugu.tv.furniture.TvItems;
import java.sql.SQLException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.bukkit.inventory.ItemStack;

/**
 * Verify purchase / verify funding / pickup-return delivery orchestration.
 *
 * <p>v11 audit separations honored here: (1) an order row creation is distinct
 * from a dispatch reservation (CAS) and from the bridge API entry (counters are
 * incremented only inside TvEconomyBridge at actual entry, never on grant);
 * (2) dispatch-grant precedes, but does not imply, an API call; (3) a DELIVERED
 * order means only that the mailbox entitlement right was created/committed by
 * Core, never that the recipient has claimed it. Auto-resend and auto-refund are
 * physically sealed in Wave 2A. First-seen {@code replay=true} is always isolated.
 */
public final class TvPurchaseService {

    public enum CallKind { CHARGE, FUND, PURCHASE_MAIL, PICKUP_MAIL }

    public enum ErrorClass { NORMAL, PRE_REJECT, CONFLICT, INDETERMINATE }

    private static final Set<FuguErrorCode> PRE_REJECT = Set.of(
            FuguErrorCode.INVALID_ARGUMENT, FuguErrorCode.VALIDATION_FAILED, FuguErrorCode.UNAUTHENTICATED,
            FuguErrorCode.PERMISSION_DENIED, FuguErrorCode.NOT_FOUND, FuguErrorCode.STALE_CONTROL_EPOCH,
            FuguErrorCode.ADMISSION_REJECTED, FuguErrorCode.QUEUE_FULL, FuguErrorCode.CORE_BACKPRESSURE,
            FuguErrorCode.MAINTENANCE_REQUIRED, FuguErrorCode.SCHEMA_REJECTED, FuguErrorCode.UNKNOWN_SCHEMA,
            FuguErrorCode.POLICY_MISSING, FuguErrorCode.PREFLIGHT_FAILED);

    private static final Set<FuguErrorCode> CONFLICT = Set.of(
            FuguErrorCode.ALREADY_EXISTS, FuguErrorCode.IDEMPOTENCY_CONFLICT, FuguErrorCode.INVARIANT_VIOLATION);

    /** Full 20-constant classification (design section 4.2 table). */
    public static ErrorClass classify(FuguErrorCode code) {
        if (code == null) {
            return ErrorClass.INDETERMINATE;
        }
        if (code == FuguErrorCode.OK) {
            return ErrorClass.NORMAL;
        }
        if (code == FuguErrorCode.COMMIT_UNKNOWN || code == FuguErrorCode.INTERNAL) {
            return ErrorClass.INDETERMINATE;
        }
        if (CONFLICT.contains(code)) {
            return ErrorClass.CONFLICT;
        }
        // Remaining 14 constants are the confirmed pre-rejects.
        return ErrorClass.PRE_REJECT;
    }

    /** Per-kind terminal/isolated state for a given error class (design section 4.2 table). */
    public static String stateFor(CallKind kind, ErrorClass ec) {
        return switch (kind) {
            case CHARGE -> switch (ec) {
                case NORMAL -> "CHARGED_DELIVERY_PENDING";
                case PRE_REJECT -> "REJECTED";
                case CONFLICT -> "CONFLICT_ISOLATED";
                case INDETERMINATE -> "CHARGE_INDETERMINATE_ISOLATED";
            };
            case FUND -> switch (ec) {
                case NORMAL -> "FUND_COMMITTED";
                case PRE_REJECT -> "FUND_FAILED";
                case CONFLICT, INDETERMINATE -> "FUND_INDETERMINATE";
            };
            case PURCHASE_MAIL -> switch (ec) {
                case NORMAL -> "DELIVERED";
                case PRE_REJECT -> "MAIL_PENDING_ISOLATED";
                case CONFLICT -> "CONFLICT_ISOLATED";
                case INDETERMINATE -> "MAIL_PENDING_ISOLATED";
            };
            case PICKUP_MAIL -> switch (ec) {
                case NORMAL -> "COMPLETED";
                case PRE_REJECT -> "DELIVERY_PENDING_ISOLATED";
                case CONFLICT -> "CONFLICT_ISOLATED";
                case INDETERMINATE -> "DELIVERY_PENDING_ISOLATED";
            };
        };
    }

    /** Snapshot for one of the 4 authorization points (fresh checks; never reused across points). */
    public record AuthContext(
            boolean online, boolean connectionMatches, boolean gateValidMain,
            boolean controlActive, boolean currencyMatches, boolean traderUnlocked,
            long balanceMinor, long requiredMinor, int freeSlots,
            boolean catalogMatches, boolean quoteNotExpired,
            String adoptedDeploymentId, long adoptedControlEpoch,
            String reservedDeploymentId, long reservedControlEpoch,
            UUID recipientUuid, long deliveryAmountMinor, boolean payloadPreverified) {

        public static Builder builder() {
            return new Builder();
        }

        public static final class Builder {
            // Every default is fail-closed: an AuthContext only passes a check when the
            // caller explicitly established each fresh condition for this dispatch.
            private boolean online;
            private boolean connectionMatches;
            private boolean gateValidMain;
            private boolean controlActive;
            private boolean currencyMatches;
            private boolean traderUnlocked;
            private long balanceMinor;
            private long requiredMinor;
            private int freeSlots;
            private boolean catalogMatches;
            private boolean quoteNotExpired;
            private String adoptedDeploymentId;
            private long adoptedControlEpoch;
            private String reservedDeploymentId;
            private long reservedControlEpoch;
            private UUID recipientUuid;
            private long deliveryAmountMinor;
            private boolean payloadPreverified;

            public Builder online(boolean v) { online = v; return this; }
            public Builder connectionMatches(boolean v) { connectionMatches = v; return this; }
            public Builder gateValidMain(boolean v) { gateValidMain = v; return this; }
            public Builder controlActive(boolean v) { controlActive = v; return this; }
            public Builder currencyMatches(boolean v) { currencyMatches = v; return this; }
            public Builder traderUnlocked(boolean v) { traderUnlocked = v; return this; }
            public Builder balanceMinor(long v) { balanceMinor = v; return this; }
            public Builder requiredMinor(long v) { requiredMinor = v; return this; }
            public Builder freeSlots(int v) { freeSlots = v; return this; }
            public Builder catalogMatches(boolean v) { catalogMatches = v; return this; }
            public Builder quoteNotExpired(boolean v) { quoteNotExpired = v; return this; }
            public Builder adopted(String dep, long epoch) { adoptedDeploymentId = dep; adoptedControlEpoch = epoch; return this; }
            public Builder reserved(String dep, long epoch) { reservedDeploymentId = dep; reservedControlEpoch = epoch; return this; }
            public Builder recipientUuid(UUID v) { recipientUuid = v; return this; }
            public Builder deliveryAmountMinor(long v) { deliveryAmountMinor = v; return this; }
            public Builder payloadPreverified(boolean v) { payloadPreverified = v; return this; }
            public AuthContext build() {
                return new AuthContext(online, connectionMatches, gateValidMain, controlActive, currencyMatches,
                        traderUnlocked, balanceMinor, requiredMinor, freeSlots, catalogMatches, quoteNotExpired,
                        adoptedDeploymentId, adoptedControlEpoch, reservedDeploymentId, reservedControlEpoch,
                        recipientUuid, deliveryAmountMinor, payloadPreverified);
            }
        }

        public boolean adoptedEqualsReserved() {
            return adoptedDeploymentId != null && !adoptedDeploymentId.isBlank()
                    && java.util.Objects.equals(adoptedDeploymentId, reservedDeploymentId)
                    && adoptedControlEpoch == reservedControlEpoch;
        }
    }

    /** Point 1: quote issuance. */
    public static boolean quoteCheck(AuthContext a) {
        return a != null && a.online() && a.connectionMatches() && a.gateValidMain() && a.controlActive()
                && a.currencyMatches() && a.traderUnlocked() && a.balanceMinor() >= a.requiredMinor()
                && a.freeSlots() >= 1 && a.catalogMatches();
    }

    /** Point 2: order reservation (adds TTL + adopted context + payload preverify + delivery amount). */
    public static boolean reserveCheck(AuthContext a) {
        return quoteCheck(a) && a.quoteNotExpired() && a.adoptedEqualsReserved()
                && a.payloadPreverified() && a.deliveryAmountMinor() == 0L;
    }

    /** Point 3: just before charge CAS (fresh recheck; adopted must equal reserved). */
    public static boolean chargePreCheck(AuthContext a) {
        return reserveCheck(a);
    }

    /** Point 4: just before mail CAS (gate/context/recipient/amount; balance & slot are forecast-only here). */
    public static boolean mailPreCheck(AuthContext a) {
        return a != null && a.gateValidMain() && a.controlActive() && a.adoptedEqualsReserved()
                && a.recipientUuid() != null && a.deliveryAmountMinor() == 0L && a.currencyMatches();
    }

    /**
     * Pickup-return gate is origin-scoped and JAR-independent: the ephemeral
     * verify gate is required for every {@code VERIFY_ORDER} row, whichever JAR
     * dispatches it. A general-JAR dispatch of a {@code VERIFY_ORDER} row has no
     * verify extension, so {@code gateValidMain} stays false and the pickup
     * fails closed. {@code GENERAL_ORDER} returns are judged by the dispatch
     * gate plus Control context ({@code adopted == reserved}) alone. The
     * {@code verifyCompiled} parameter is retained for call-site compatibility
     * and deliberately ignored. Purchase mail keeps the always-required verify
     * gate via {@link #mailPreCheck}.
     */
    public static boolean pickupVerifyGateRequired(String originChannel, boolean verifyCompiled) {
        return "VERIFY_ORDER".equals(originChannel);
    }

    /** Pickup point-4 check: verify gate conditional on origin/JAR (see above). */
    public static boolean pickupMailPreCheck(AuthContext a, String originChannel, boolean verifyCompiled) {
        if (a == null) {
            return false;
        }
        boolean verifyGateOk = !pickupVerifyGateRequired(originChannel, verifyCompiled) || a.gateValidMain();
        return verifyGateOk && a.controlActive() && a.adoptedEqualsReserved()
                && a.recipientUuid() != null && a.deliveryAmountMinor() == 0L && a.currencyMatches();
    }

    public record PurchaseOutcome(String state, String detail, boolean singletonRejected) {}

    public record OrderDraft(
            String stableOrderId, String processBootId, String buyerUuid, String recipientUuid,
            String quoteRequestId, String submitRequestId, String skuId, long unitPriceMinor,
            String catalogGeneration, String termsFingerprint, String quoteId, long quoteExpiresAtMs,
            String chargeIdemKey, String deliveryIdemKey, String refundIdemKey,
            String reservedDeploymentId, long reservedControlEpoch, String chargeReason, String refundReason,
            String deliveryPayloadJson, String issuedToken, String originChannel, String deliveryMode,
            long createdAtMs) {}

    public record FundDraft(
            String processBootId, String fundKey, String outerRunId, String stage, String playerUuid,
            String idempotencyKey, String reservedDeploymentId, long reservedControlEpoch, long createdAtMs) {}

    @FunctionalInterface
    public interface GateChecker {
        boolean validMainFresh();
    }

    /**
     * Delivery-payload verification seam. The production default delegates to the
     * strict {@link #preverifyPayload(String, TvFurnitureSpec, String)} (item_b64
     * mandatory decode/PDC/re-encode checks); unit tests in this package inject a
     * fake because ItemStack cannot be bootstrapped without a Paper server.
     */
    @FunctionalInterface
    public interface PayloadVerifier {
        boolean verify(String payloadJson, TvFurnitureSpec spec, String issuedToken);
    }

    /** Bounded wait for every writer-queue submission (main/admin paths included). */
    public static final long WRITER_TIMEOUT_MS = 5_000L;

    private final TvDatabase db;
    private final TvDbWriter writer;
    private final DispatchGate gate;
    private final TvEconomyBridge bridge;
    private final GateChecker gateChecker;
    private final long coreTimeoutMs;
    private final PayloadVerifier payloadVerifier;

    public TvPurchaseService(TvDatabase db, TvDbWriter writer, DispatchGate gate,
            TvEconomyBridge bridge, GateChecker gateChecker) {
        this(db, writer, gate, bridge, gateChecker, 5_000L);
    }

    public TvPurchaseService(TvDatabase db, TvDbWriter writer, DispatchGate gate,
            TvEconomyBridge bridge, GateChecker gateChecker, long coreTimeoutMs) {
        this(db, writer, gate, bridge, gateChecker, coreTimeoutMs, TvPurchaseService::preverifyPayload);
    }

    public TvPurchaseService(TvDatabase db, TvDbWriter writer, DispatchGate gate,
            TvEconomyBridge bridge, GateChecker gateChecker, long coreTimeoutMs,
            PayloadVerifier payloadVerifier) {
        this.db = db;
        this.writer = writer;
        this.gate = gate;
        this.bridge = bridge;
        this.gateChecker = gateChecker;
        this.coreTimeoutMs = coreTimeoutMs;
        this.payloadVerifier = payloadVerifier == null ? TvPurchaseService::preverifyPayload : payloadVerifier;
    }

    private <T> T onWriter(java.util.concurrent.Callable<T> task) {
        java.util.concurrent.Future<T> future;
        try {
            future = writer.submit(task);
        } catch (RuntimeException e) {
            throw new RuntimeException("db writer rejected", e);
        }
        try {
            return future.get(WRITER_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new RuntimeException("db writer timeout after " + WRITER_TIMEOUT_MS + "ms", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("db writer interrupted", e);
        } catch (Exception e) {
            throw new RuntimeException("db writer failed", e);
        }
    }

    private Map<String, Object> loadOrder(String stableOrderId) {
        return onWriter(() -> {
            List<Map<String, Object>> rows = db.query(
                    "SELECT * FROM tv_orders WHERE stable_order_id=?", stableOrderId);
            return rows.isEmpty() ? null : rows.get(0);
        });
    }

    private static String str(Map<String, Object> row, String col) {
        Object v = row == null ? null : row.get(col);
        return v == null ? null : String.valueOf(v);
    }

    private static long lng(Map<String, Object> row, String col) {
        Object v = row == null ? null : row.get(col);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static UUID parseUuidOrNull(String s) {
        if (s == null) {
            return null;
        }
        try {
            return UUID.fromString(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Legacy one-argument overload kept only for compile compatibility with the
     * not-yet-migrated B3-Code caller. It delegates through a fail-closed default
     * {@link AuthContext} (all builder defaults false) and a refusing gate checker,
     * so it never inserts a row; Fix-B3-Code migrates the caller to the 3-argument API.
     */
    public PurchaseOutcome reserveOrder(OrderDraft d) {
        return reserveOrder(d, AuthContext.builder().build(), () -> false);
    }

    /**
     * Point-2 reservation insert (formal API): creates the CHARGE_NOT_SUBMITTED row
     * only (no CAS, no API entry). Immediately before INSERT it mandatorily runs
     * {@link #reserveCheck(AuthContext)} (fresh point-2 auth), the fresh main-gate
     * checker, recipient agreement and strict payload preverification
     * ({@code item_b64} decode / non-Air / amount==1 / PDC / re-encode). Any failure
     * inserts nothing (no row, no reservation, no API entry).
     */
    public PurchaseOutcome reserveOrder(OrderDraft d, AuthContext auth, GateChecker reserveGateChecker) {
        if (d == null) {
            return new PurchaseOutcome("REJECTED", "NULL_DRAFT", false);
        }
        if (!reserveCheck(auth)) {
            return new PurchaseOutcome("REJECTED", "AUTH_PRECHECK_FAILED", false);
        }
        if (reserveGateChecker == null || !reserveGateChecker.validMainFresh()) {
            return new PurchaseOutcome("REJECTED", "GATE_PRECHECK_FAILED", false);
        }
        UUID draftRecipient = parseUuidOrNull(d.recipientUuid());
        if (draftRecipient == null || !draftRecipient.equals(auth.recipientUuid())) {
            return new PurchaseOutcome("REJECTED", "RECIPIENT_MISMATCH", false);
        }
        TvFurnitureSpec spec = TvFurnitureSpec.fromSkuId(d.skuId()).orElse(null);
        if (spec == null || !payloadVerifier.verify(d.deliveryPayloadJson(), spec, d.issuedToken())) {
            return new PurchaseOutcome("REJECTED", "PAYLOAD_PREVERIFY_FAILED", false);
        }
        return onWriter(() -> {
            // Writer-head recheck: closes the tiny race between the pre-checks
            // above and this queued task actually running. A drain that began
            // in between inserts no reservation row at all.
            if (gate != null && (gate.lifecycleState() != dev.fugu.tv.config.LifecycleState.RUNNING
                    || gate.mutationsPaused())) {
                return new PurchaseOutcome("REJECTED", "DRAINING", false);
            }
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("stable_order_id", d.stableOrderId());
            v.put("process_boot_id", d.processBootId());
            v.put("buyer_uuid", d.buyerUuid());
            v.put("recipient_uuid", d.recipientUuid());
            v.put("quote_request_id", d.quoteRequestId());
            v.put("submit_request_id", d.submitRequestId());
            v.put("provider_id", TvFurnitureSpec.PROVIDER_ID);
            v.put("trader_id", TvFurnitureSpec.ASSIGNED_TRADER_ID);
            v.put("sku_id", d.skuId());
            v.put("quantity", 1);
            v.put("currency_id", "fugu_coin");
            v.put("currency_scale", 2);
            v.put("unit_price_minor", d.unitPriceMinor());
            v.put("delivery_currency_id", "fugu_coin");
            v.put("delivery_amount_minor", 0L);
            v.put("catalog_generation", d.catalogGeneration());
            v.put("terms_fingerprint", d.termsFingerprint());
            v.put("quote_id", d.quoteId());
            v.put("quote_expires_at_ms", d.quoteExpiresAtMs());
            v.put("charge_idem_key", d.chargeIdemKey());
            v.put("delivery_idem_key", d.deliveryIdemKey());
            v.put("refund_idem_key", d.refundIdemKey());
            v.put("reserved_deployment_id", d.reservedDeploymentId());
            v.put("reserved_control_epoch", d.reservedControlEpoch());
            v.put("charge_submitted_deployment_id", null);
            v.put("charge_submitted_control_epoch", null);
            v.put("delivery_submitted_deployment_id", null);
            v.put("delivery_submitted_control_epoch", null);
            v.put("charge_reason", d.chargeReason());
            v.put("refund_reason", d.refundReason());
            v.put("delivery_payload_json", d.deliveryPayloadJson());
            v.put("issued_token", d.issuedToken());
            v.put("delivery_type", "item");
            v.put("origin_channel", d.originChannel());
            v.put("row_version", 1L);
            v.put("attempt_epoch", 0L);
            v.put("cas_charge_reservations", 0);
            v.put("cas_delivery_reservations", 0);
            v.put("charge_attempt_state", "NONE");
            v.put("delivery_attempt_state", "NONE");
            v.put("refund_attempt_state", "NONE");
            v.put("state", "CHARGE_NOT_SUBMITTED");
            v.put("confirmed_terminal_state", null);
            v.put("conflict_detail_json", null);
            v.put("delivery_mode", d.deliveryMode());
            v.put("ledger_op_id", null);
            v.put("delivery_op_id", null);
            v.put("entitlement_id", null);
            v.put("refund_op_id", null);
            v.put("reject_reason", null);
            v.put("created_at_ms", d.createdAtMs());
            v.put("updated_at_ms", d.createdAtMs());
            String cols = String.join(",", TvDatabase.ORDER_COLUMNS);
            String marks = TvDatabase.placeholders(TvDatabase.ORDER_COLUMNS.size());
            Object[] params = TvDatabase.ORDER_COLUMNS.stream().map(v::get).toArray();
            db.execute("INSERT INTO tv_orders(" + cols + ") VALUES(" + marks + ")", params);
            return new PurchaseOutcome("CHARGE_NOT_SUBMITTED", "", false);
        });
    }

    /**
     * Point-3 charge execution. Pre-CAS failure rejects the existing row without a
     * reservation; post-CAS dispatch denial keeps cas=1 (never rolled back).
     */
    public PurchaseOutcome chargeOrder(String stableOrderId, AuthContext fresh, boolean actorInvalidated,
            ControlContext ctx) {
        Map<String, Object> row = loadOrder(stableOrderId);
        if (row == null) {
            return new PurchaseOutcome("NOT_FOUND", stableOrderId, false);
        }
        if (!"CHARGE_NOT_SUBMITTED".equals(str(row, "state"))) {
            return new PurchaseOutcome(str(row, "state"), "not-chargeable", false);
        }
        long ver = lng(row, "row_version");
        if (!chargePreCheck(fresh)) {
            boolean applied = onWriter(() -> db.execute(
                    "UPDATE tv_orders SET state='REJECTED', confirmed_terminal_state='REJECTED', "
                            + "reject_reason='AUTH_PRECHECK_FAILED', row_version=row_version+1, updated_at_ms=? "
                            + "WHERE stable_order_id=? AND state='CHARGE_NOT_SUBMITTED' AND row_version=?",
                    System.currentTimeMillis(), stableOrderId, ver) == 1);
            return new PurchaseOutcome(applied ? "REJECTED" : "CONFLICT_ISOLATED", "AUTH_PRECHECK_FAILED", false);
        }
        boolean reserved = onWriter(() -> db.execute(
                "UPDATE tv_orders SET state='CHARGE_SUBMITTED', cas_charge_reservations=1, "
                        + "charge_attempt_state='SUBMITTED', charge_submitted_deployment_id=reserved_deployment_id, "
                        + "charge_submitted_control_epoch=reserved_control_epoch, row_version=row_version+1, updated_at_ms=? "
                        + "WHERE stable_order_id=? AND state='CHARGE_NOT_SUBMITTED' AND row_version=?",
                System.currentTimeMillis(), stableOrderId, ver) == 1);
        if (!reserved) {
            return new PurchaseOutcome("CONFLICT_ISOLATED", "CAS_UNKNOWN", false);
        }
        boolean preLock = fresh.gateValidMain() && gateChecker != null && gateChecker.validMainFresh();
        var acquisition = gate.acquireDispatchWithRegistration(
                preLock, actorInvalidated, "charge:" + stableOrderId);
        if (acquisition.decision() == DispatchGate.DispatchDecision.NOT_GRANTED_NON_SENT) {
            onWriter(() -> db.execute(
                    "UPDATE tv_orders SET state='REJECTED', confirmed_terminal_state='REJECTED', "
                            + "reject_reason='DISPATCH_ABORTED_BEFORE_CALL', row_version=row_version+1, updated_at_ms=? "
                            + "WHERE stable_order_id=? AND state='CHARGE_SUBMITTED'",
                    System.currentTimeMillis(), stableOrderId));
            return new PurchaseOutcome("REJECTED", "DISPATCH_ABORTED_BEFORE_CALL", false);
        }
        long seq = acquisition.seq();
        boolean dbConfirmed = false;
        try {
            CurrencyService.PostingRequest req = new CurrencyService.PostingRequest(
                    new IdempotencyKey(str(row, "charge_idem_key")),
                    new PlayerId(str(row, "buyer_uuid")),
                    new AccountId("system:sink"),
                    Money.ofMinor(new CurrencyId("fugu_coin"), lng(row, "unit_price_minor")),
                    ctx, str(row, "charge_reason"));
            CurrencyService.PostingResult result = bridge.chargeSink(req, coreTimeoutMs);
            PurchaseOutcome outcome = applyChargeResult(stableOrderId, result, str(row, "ledger_op_id"));
            // The definite Core response (including CHARGE_INDETERMINATE_ISOLATED) was
            // persisted by applyChargeResult, so the unresolved entry must be removed.
            dbConfirmed = true;
            return outcome;
        } catch (RuntimeException e) {
            try {
                PurchaseOutcome outcome = applyIndeterminateCharge(stableOrderId);
                dbConfirmed = true;
                return outcome;
            } catch (RuntimeException dbWriteFailure) {
                // DB write itself is unknown: keep the unresolved entry (shutdown stays blocked).
                return new PurchaseOutcome("CHARGE_INDETERMINATE_ISOLATED", "DB_WRITE_UNKNOWN", false);
            }
        } finally {
            if (dbConfirmed) {
                gate.removeUnresolvedCoreCall(seq);
            }
            gate.removeActiveOp(seq);
        }
    }

    private PurchaseOutcome applyChargeResult(String id, CurrencyService.PostingResult result, String storedLedger) {
        if (result == null) {
            return applyIndeterminateCharge(id);
        }
        ErrorClass ec = classify(result.errorCode());
        boolean firstSeenReplay = result.replay() && storedLedger == null;
        if (ec == ErrorClass.NORMAL) {
            if (firstSeenReplay || result.operationId().isEmpty()
                    || result.status().isEmpty() || result.status().get() != OperationStatus.COMMITTED) {
                return onWriter(() -> {
                    db.execute("UPDATE tv_orders SET state='CHARGE_INDETERMINATE_ISOLATED', "
                            + "charge_attempt_state='INDETERMINATE_EVER', conflict_detail_json='UNCORROBORATED_REPLAY', "
                            + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=? AND state='CHARGE_SUBMITTED'",
                            System.currentTimeMillis(), id);
                    return new PurchaseOutcome("CHARGE_INDETERMINATE_ISOLATED", "UNCORROBORATED_REPLAY", false);
                });
            }
            String ledger = result.operationId().get().value();
            boolean applied = onWriter(() -> db.execute(
                    "UPDATE tv_orders SET state='CHARGED_DELIVERY_PENDING', ledger_op_id=?, "
                            + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=? AND state='CHARGE_SUBMITTED'",
                    ledger, System.currentTimeMillis(), id) == 1);
            return new PurchaseOutcome(applied ? "CHARGED_DELIVERY_PENDING" : "CONFLICT_ISOLATED", ledger, false);
        }
        return onWriter(() -> {
            String target = stateFor(CallKind.CHARGE, ec);
            if (target.equals("REJECTED")) {
                db.execute("UPDATE tv_orders SET state='REJECTED', confirmed_terminal_state='REJECTED', reject_reason=?, "
                        + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=? AND state='CHARGE_SUBMITTED'",
                        String.valueOf(result.errorCode()), System.currentTimeMillis(), id);
            } else {
                db.execute("UPDATE tv_orders SET state=?, charge_attempt_state='INDETERMINATE_EVER', conflict_detail_json=?, "
                        + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=? AND state='CHARGE_SUBMITTED'",
                        target, String.valueOf(result.errorCode()), System.currentTimeMillis(), id);
            }
            return new PurchaseOutcome(target, String.valueOf(result.errorCode()), false);
        });
    }

    private PurchaseOutcome applyIndeterminateCharge(String id) {
        return onWriter(() -> {
            db.execute("UPDATE tv_orders SET state='CHARGE_INDETERMINATE_ISOLATED', "
                    + "charge_attempt_state='INDETERMINATE_EVER', conflict_detail_json='INDETERMINATE', "
                    + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=?",
                    System.currentTimeMillis(), id);
            return new PurchaseOutcome("CHARGE_INDETERMINATE_ISOLATED", "INDETERMINATE", false);
        });
    }

    /** Point-4 purchase mail execution. DELIVERED establishes the mailbox right only. */
    public PurchaseOutcome deliverPurchaseMail(String stableOrderId, AuthContext fresh, boolean actorInvalidated,
            ControlContext ctx) {
        Map<String, Object> row = loadOrder(stableOrderId);
        if (row == null) {
            return new PurchaseOutcome("NOT_FOUND", stableOrderId, false);
        }
        if (!"CHARGED_DELIVERY_PENDING".equals(str(row, "state"))) {
            return new PurchaseOutcome(str(row, "state"), "not-deliverable", false);
        }
        long ver = lng(row, "row_version");
        if (!mailPreCheck(fresh) || str(row, "delivery_amount_minor") == null
                || lng(row, "delivery_amount_minor") != 0L
                || !str(row, "recipient_uuid").equals(String.valueOf(fresh.recipientUuid()))) {
            boolean applied = onWriter(() -> db.execute(
                    "UPDATE tv_orders SET state='MAIL_NOT_SENT_ISOLATED', conflict_detail_json='AUTH_PRECHECK_FAILED', "
                            + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=? "
                            + "AND state='CHARGED_DELIVERY_PENDING' AND row_version=?",
                    System.currentTimeMillis(), stableOrderId, ver) == 1);
            return new PurchaseOutcome(applied ? "MAIL_NOT_SENT_ISOLATED" : "CONFLICT_ISOLATED", "AUTH_PRECHECK_FAILED", false);
        }
        boolean reserved = onWriter(() -> db.execute(
                "UPDATE tv_orders SET state='DELIVERY_SUBMITTED', cas_delivery_reservations=1, "
                        + "delivery_attempt_state='SUBMITTED', delivery_submitted_deployment_id=reserved_deployment_id, "
                        + "delivery_submitted_control_epoch=reserved_control_epoch, row_version=row_version+1, updated_at_ms=? "
                        + "WHERE stable_order_id=? AND state='CHARGED_DELIVERY_PENDING' AND row_version=?",
                System.currentTimeMillis(), stableOrderId, ver) == 1);
        if (!reserved) {
            return new PurchaseOutcome("CONFLICT_ISOLATED", "CAS_UNKNOWN", false);
        }
        boolean preLock = fresh.gateValidMain() && gateChecker != null && gateChecker.validMainFresh();
        var acquisition = gate.acquireDispatchWithRegistration(preLock, actorInvalidated,
                "mail:" + stableOrderId);
        if (acquisition.decision() == DispatchGate.DispatchDecision.NOT_GRANTED_NON_SENT) {
            onWriter(() -> db.execute(
                    "UPDATE tv_orders SET state='MAIL_PENDING_ISOLATED', conflict_detail_json='DISPATCH_ABORTED_BEFORE_CALL_NOT_SENT', "
                            + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=? AND state='DELIVERY_SUBMITTED'",
                    System.currentTimeMillis(), stableOrderId));
            return new PurchaseOutcome("MAIL_PENDING_ISOLATED", "DISPATCH_ABORTED_BEFORE_CALL_NOT_SENT", false);
        }
        long seq = acquisition.seq();
        boolean dbConfirmed = false;
        try {
            OperationService.RewardOperationRequest req = new OperationService.RewardOperationRequest(
                    new IdempotencyKey(str(row, "delivery_idem_key")),
                    new PlayerId(str(row, "recipient_uuid")),
                    Money.ofMinor(new CurrencyId("fugu_coin"), 0L),
                    "item", str(row, "delivery_payload_json"), ctx);
            OperationService.OperationResult result = bridge.executeRewardMail(req);
            PurchaseOutcome outcome = applyMailResult(stableOrderId, result, str(row, "delivery_op_id"), false);
            // Definite response persisted (DELIVERED / isolated / conflict): unresolved must be removed.
            dbConfirmed = true;
            return outcome;
        } catch (RuntimeException e) {
            try {
                onWriter(() -> db.execute("UPDATE tv_orders SET state='MAIL_PENDING_ISOLATED', "
                        + "delivery_attempt_state='INDETERMINATE_EVER', conflict_detail_json='INDETERMINATE', "
                        + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=?",
                        System.currentTimeMillis(), stableOrderId));
                dbConfirmed = true;
                return new PurchaseOutcome("MAIL_PENDING_ISOLATED", "INDETERMINATE", false);
            } catch (RuntimeException dbWriteFailure) {
                return new PurchaseOutcome("MAIL_PENDING_ISOLATED", "DB_WRITE_UNKNOWN", false);
            }
        } finally {
            if (dbConfirmed) {
                gate.removeUnresolvedCoreCall(seq);
            }
            gate.removeActiveOp(seq);
        }
    }

    private PurchaseOutcome applyMailResult(String id, OperationService.OperationResult result,
            String storedDeliveryOp, boolean pickup) {
        if (result == null) {
            String target = pickup ? "DELIVERY_PENDING_ISOLATED" : "MAIL_PENDING_ISOLATED";
            return onWriter(() -> {
                db.execute("UPDATE tv_orders SET state=?, delivery_attempt_state='INDETERMINATE_EVER', "
                        + "conflict_detail_json='INDETERMINATE', row_version=row_version+1, updated_at_ms=? "
                        + "WHERE stable_order_id=? AND state='DELIVERY_SUBMITTED'",
                        target, System.currentTimeMillis(), id);
                return new PurchaseOutcome(target, "INDETERMINATE", false);
            });
        }
        ErrorClass ec = classify(result.errorCode());
        boolean firstSeenReplay = result.replay() && storedDeliveryOp == null;
        if (ec == ErrorClass.NORMAL && !firstSeenReplay && result.operationId().isPresent()
                && result.entitlementId().isPresent()
                && result.status().isPresent() && result.status().get() == OperationStatus.COMMITTED) {
            String deliveryOp = result.operationId().get().value();
            String entitlement = result.entitlementId().get();
            return onWriter(() -> {
                if (pickup) {
                    throw new IllegalStateException("pickup uses deliverPickupMail");
                }
                db.execute("UPDATE tv_orders SET state='DELIVERED', confirmed_terminal_state='DELIVERED', "
                        + "delivery_op_id=?, entitlement_id=?, row_version=row_version+1, updated_at_ms=? "
                        + "WHERE stable_order_id=? AND state='DELIVERY_SUBMITTED'",
                        deliveryOp, entitlement, System.currentTimeMillis(), id);
                return new PurchaseOutcome("DELIVERED", deliveryOp, false);
            });
        }
        return onWriter(() -> {
            String target = stateFor(CallKind.PURCHASE_MAIL, ec);
            if (firstSeenReplay) {
                target = "MAIL_PENDING_ISOLATED";
            }
            String detail = firstSeenReplay ? "UNCORROBORATED_REPLAY" : String.valueOf(result.errorCode());
            db.execute("UPDATE tv_orders SET state=?, delivery_attempt_state='INDETERMINATE_EVER', conflict_detail_json=?, "
                    + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=? AND state='DELIVERY_SUBMITTED'",
                    target, detail, System.currentTimeMillis(), id);
            return new PurchaseOutcome(target, detail, false);
        });
    }

    /** Verify funding: singleton_slot=1 insert is the physical one-shot guard (no API entry on rejection). */
    public PurchaseOutcome fundVerify(FundDraft d, AuthContext fresh, boolean actorInvalidated, ControlContext ctx) {
        long now = d.createdAtMs();
        try {
            onWriter(() -> {
                db.execute("INSERT INTO tv_verify_funding_ops(singleton_slot, process_boot_id, fund_key, outer_run_id, "
                        + "stage, player_uuid, reason, currency_id, currency_scale, amount_minor, before_balance_minor, "
                        + "expected_after_balance_minor, after_balance_minor, idempotency_key, reserved_deployment_id, "
                        + "reserved_control_epoch, submitted_deployment_id, submitted_control_epoch, cas_submit_reservations, "
                        + "fund_attempt_state, state, confirmed_terminal_state, row_version, ledger_op_id, "
                        + "conflict_detail_json, created_at_ms, updated_at_ms) VALUES(1,?,?,?,?,?, 'tv_verify_test_fund', "
                        + "'fugu_coin',2,5500000,0,5500000,NULL,?,?,?,NULL,NULL,0,'NONE',"
                        + "'FUND_NOT_SUBMITTED',NULL,1,NULL,NULL,?,?)",
                        d.processBootId(), d.fundKey(), d.outerRunId(), d.stage(), d.playerUuid(),
                        d.idempotencyKey(), d.reservedDeploymentId(), d.reservedControlEpoch(), now, now);
                return null;
            });
        } catch (RuntimeException e) {
            if (isSingletonViolation(e)) {
                return new PurchaseOutcome("FUND_NOT_SUBMITTED", "SINGLETON_EXISTS", true);
            }
            return new PurchaseOutcome("FUND_INDETERMINATE", "FUND_INSERT_FAILED", false);
        }
        if (!fresh.gateValidMain()) {
            onWriter(() -> db.execute("UPDATE tv_verify_funding_ops SET state='FUND_CANCELLED', "
                    + "confirmed_terminal_state='FUND_CANCELLED', row_version=row_version+1, updated_at_ms=? "
                    + "WHERE singleton_slot=1 AND state='FUND_NOT_SUBMITTED'", System.currentTimeMillis()));
            return new PurchaseOutcome("FUND_CANCELLED", "AUTH_PRECHECK_FAILED", false);
        }
        boolean reserved = onWriter(() -> db.execute(
                "UPDATE tv_verify_funding_ops SET state='FUND_SUBMITTED', cas_submit_reservations=1, "
                        + "fund_attempt_state='SUBMITTED', submitted_deployment_id=reserved_deployment_id, "
                        + "submitted_control_epoch=reserved_control_epoch, row_version=row_version+1, updated_at_ms=? "
                        + "WHERE singleton_slot=1 AND state='FUND_NOT_SUBMITTED'",
                System.currentTimeMillis()) == 1);
        if (!reserved) {
            return new PurchaseOutcome("FUND_INDETERMINATE", "CAS_UNKNOWN", false);
        }
        boolean preLock = fresh.gateValidMain() && gateChecker != null && gateChecker.validMainFresh();
        var acquisition = gate.acquireDispatchWithRegistration(preLock, actorInvalidated, "fund");
        if (acquisition.decision() == DispatchGate.DispatchDecision.NOT_GRANTED_NON_SENT) {
            onWriter(() -> db.execute("UPDATE tv_verify_funding_ops SET state='FUND_FAILED', "
                    + "confirmed_terminal_state='FUND_FAILED', conflict_detail_json='DISPATCH_ABORTED_BEFORE_CALL', "
                    + "row_version=row_version+1, updated_at_ms=? WHERE singleton_slot=1 AND state='FUND_SUBMITTED'",
                    System.currentTimeMillis()));
            return new PurchaseOutcome("FUND_FAILED", "DISPATCH_ABORTED_BEFORE_CALL", false);
        }
        long seq = acquisition.seq();
        boolean dbConfirmed = false;
        try {
            PlayerId player = new PlayerId(d.playerUuid());
            CurrencyId coin = new CurrencyId("fugu_coin");
            CurrencyService.BalanceResult before = bridge.getBalance(player, coin, ctx);
            CurrencyService.PostingResult result = bridge.fundSource(new CurrencyService.PostingRequest(
                    new IdempotencyKey(d.idempotencyKey()), player, new AccountId("system:source"),
                    Money.ofMinor(coin, 5_500_000L), ctx, "tv_verify_test_fund"), coreTimeoutMs);
            CurrencyService.BalanceResult after = bridge.getBalance(player, coin, ctx);
            PurchaseOutcome outcome = applyFundResult(result, before, after);
            dbConfirmed = true;
            return outcome;
        } catch (RuntimeException e) {
            try {
                onWriter(() -> db.execute("UPDATE tv_verify_funding_ops SET state='FUND_INDETERMINATE', "
                        + "fund_attempt_state='INDETERMINATE_EVER', conflict_detail_json='INDETERMINATE', "
                        + "row_version=row_version+1, updated_at_ms=? WHERE singleton_slot=1",
                        System.currentTimeMillis()));
                dbConfirmed = true;
                return new PurchaseOutcome("FUND_INDETERMINATE", "INDETERMINATE", false);
            } catch (RuntimeException dbWriteFailure) {
                return new PurchaseOutcome("FUND_INDETERMINATE", "DB_WRITE_UNKNOWN", false);
            }
        } finally {
            if (dbConfirmed) {
                gate.removeUnresolvedCoreCall(seq);
            }
            gate.removeActiveOp(seq);
        }
    }

    /** True only for the physical singleton-slot UNIQUE rejection (other SQL errors are not singleton hits). */
    private static boolean isSingletonViolation(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && message.contains("UNIQUE constraint failed")
                    && message.contains("singleton_slot")) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    private PurchaseOutcome applyFundResult(CurrencyService.PostingResult result,
            CurrencyService.BalanceResult before, CurrencyService.BalanceResult after) {
        if (result == null) {
            return onWriter(() -> {
                db.execute("UPDATE tv_verify_funding_ops SET state='FUND_INDETERMINATE', "
                        + "fund_attempt_state='INDETERMINATE_EVER', conflict_detail_json='INDETERMINATE', "
                        + "row_version=row_version+1, updated_at_ms=? WHERE singleton_slot=1 AND state='FUND_SUBMITTED'",
                        System.currentTimeMillis());
                return new PurchaseOutcome("FUND_INDETERMINATE", "INDETERMINATE", false);
            });
        }
        ErrorClass ec = classify(result.errorCode());
        boolean balancesOk = before != null && after != null
                && before.errorCode() == FuguErrorCode.OK && after.errorCode() == FuguErrorCode.OK
                && before.balance().isPresent() && after.balance().isPresent()
                && before.balance().get().amountMinor() == 0L
                && after.balance().get().amountMinor() == 5_500_000L
                && "fugu_coin".equals(before.balance().get().currencyId().value())
                && "fugu_coin".equals(after.balance().get().currencyId().value());
        if (ec == ErrorClass.NORMAL && !result.replay() && balancesOk && result.operationId().isPresent()
                && result.status().isPresent() && result.status().get() == OperationStatus.COMMITTED) {
            String ledger = result.operationId().get().value();
            onWriter(() -> db.execute("UPDATE tv_verify_funding_ops SET state='FUND_COMMITTED', "
                    + "confirmed_terminal_state='FUND_COMMITTED', ledger_op_id=?, after_balance_minor=5500000, "
                    + "row_version=row_version+1, updated_at_ms=? WHERE singleton_slot=1 AND state='FUND_SUBMITTED'",
                    ledger, System.currentTimeMillis()));
            return new PurchaseOutcome("FUND_COMMITTED", ledger, false);
        }
        return onWriter(() -> {
            String target;
            String detail;
            if (ec == ErrorClass.PRE_REJECT && !result.replay()) {
                target = "FUND_FAILED";
                detail = String.valueOf(result.errorCode());
                db.execute("UPDATE tv_verify_funding_ops SET state='FUND_FAILED', confirmed_terminal_state='FUND_FAILED', "
                        + "conflict_detail_json=?, row_version=row_version+1, updated_at_ms=? WHERE singleton_slot=1",
                        detail, System.currentTimeMillis());
            } else {
                target = "FUND_INDETERMINATE";
                detail = result.replay() ? "UNCORROBORATED_REPLAY" : String.valueOf(result.errorCode());
                db.execute("UPDATE tv_verify_funding_ops SET state='FUND_INDETERMINATE', "
                        + "fund_attempt_state='INDETERMINATE_EVER', conflict_detail_json=?, "
                        + "row_version=row_version+1, updated_at_ms=? WHERE singleton_slot=1", detail, System.currentTimeMillis());
            }
            return new PurchaseOutcome(target, detail, false);
        });
    }

    /** Pickup return mail. Locks/installation are deleted only in the COMPLETED commit transaction. */
    public PurchaseOutcome deliverPickupMail(String pickupOpId, AuthContext fresh, boolean actorInvalidated,
            ControlContext ctx) {
        Map<String, Object> row = onWriter(() -> {
            List<Map<String, Object>> rows = db.query(
                    "SELECT * FROM tv_furniture_ops WHERE op_id=?", pickupOpId);
            return rows.isEmpty() ? null : rows.get(0);
        });
        if (row == null) {
            return new PurchaseOutcome("NOT_FOUND", pickupOpId, false);
        }
        String st = str(row, "state");
        // Pickup mail is dispatched only from WORLD_UPDATED (entities already removed);
        // INTENT_RECORDED rows must never send (removal outcome not yet recorded).
        if (!"WORLD_UPDATED".equals(st)) {
            return new PurchaseOutcome(st, "not-deliverable", false);
        }
        long ver = lng(row, "row_version");
        String tvId = str(row, "tv_id");
        boolean pickupPayloadOk = false;
        try {
            var spec = dev.fugu.tv.core.furniture.TvSizeType.valueOf(str(row, "size_type")).spec();
            pickupPayloadOk = payloadVerifier.verify(str(row, "return_payload_json"), spec, str(row, "issued_token"));
        } catch (RuntimeException ignored) {
            pickupPayloadOk = false;
        }
        boolean recipientOk = fresh != null && fresh.recipientUuid() != null
                && String.valueOf(fresh.recipientUuid()).equals(str(row, "return_recipient_uuid"));
        if (!pickupMailPreCheck(fresh, str(row, "origin_channel"), db.verifyCompiled())
                || !recipientOk || !pickupPayloadOk || lng(row, "return_amount_minor") != 0L) {
            boolean applied;
            try {
                applied = onWriter(() -> db.inTransaction(() -> {
                int updated = db.execute(
                        "UPDATE tv_furniture_ops SET state='DELIVERY_NOT_SENT_ISOLATED', conflict_detail_json='AUTH_PRECHECK_FAILED', "
                                + "row_version=row_version+1, updated_at_ms=? WHERE op_id=? AND row_version=?",
                        System.currentTimeMillis(), pickupOpId, ver);
                if (updated != 1) {
                    throw new SQLException("pickup precheck CAS missed");
                }
                db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, updated_at_ms=? "
                        + "WHERE tv_id=? AND state='REMOVING'", System.currentTimeMillis(), tvId);
                return true;
            }));
            } catch (RuntimeException e) {
                applied = false;
            }
            return new PurchaseOutcome(applied ? "DELIVERY_NOT_SENT_ISOLATED" : "CONFLICT_ISOLATED", "AUTH_PRECHECK_FAILED", false);
        }
        boolean reserved = onWriter(() -> db.execute(
                "UPDATE tv_furniture_ops SET state='DELIVERY_SUBMITTED', cas_delivery_reservations=1, "
                        + "delivery_attempt_state='SUBMITTED', submitted_deployment_id=reserved_deployment_id, "
                        + "submitted_control_epoch=reserved_control_epoch, row_version=row_version+1, updated_at_ms=? "
                        + "WHERE op_id=? AND state='WORLD_UPDATED' AND row_version=?",
                System.currentTimeMillis(), pickupOpId, ver) == 1);
        if (!reserved) {
            return new PurchaseOutcome("CONFLICT_ISOLATED", "CAS_UNKNOWN", false);
        }
        boolean verifyRequired = pickupVerifyGateRequired(str(row, "origin_channel"), db.verifyCompiled());
        boolean preLock = !verifyRequired
                || (fresh.gateValidMain() && gateChecker != null && gateChecker.validMainFresh());
        var acquisition = gate.acquireDispatchWithRegistration(preLock, actorInvalidated,
                "pickup-mail:" + pickupOpId);
        if (acquisition.decision() == DispatchGate.DispatchDecision.NOT_GRANTED_NON_SENT) {
            onWriter(() -> db.inTransaction(() -> {
                db.execute("UPDATE tv_furniture_ops SET state='DELIVERY_PENDING_ISOLATED', "
                        + "conflict_detail_json='DISPATCH_ABORTED_BEFORE_CALL_NOT_SENT', row_version=row_version+1, "
                        + "updated_at_ms=? WHERE op_id=?", System.currentTimeMillis(), pickupOpId);
                db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, updated_at_ms=? "
                        + "WHERE tv_id=? AND state='REMOVING'", System.currentTimeMillis(), tvId);
                return null;
            }));
            return new PurchaseOutcome("DELIVERY_PENDING_ISOLATED", "DISPATCH_ABORTED_BEFORE_CALL_NOT_SENT", false);
        }
        long seq = acquisition.seq();
        boolean dbConfirmed = false;
        try {
            OperationService.RewardOperationRequest req = new OperationService.RewardOperationRequest(
                    new IdempotencyKey(str(row, "delivery_idem_key")),
                    new PlayerId(str(row, "return_recipient_uuid")),
                    Money.ofMinor(new CurrencyId("fugu_coin"), 0L),
                    str(row, "delivery_type") == null ? "item" : str(row, "delivery_type"),
                    str(row, "return_payload_json"), ctx);
            OperationService.OperationResult result = bridge.executeRewardMail(req);
            PurchaseOutcome outcome = applyPickupResult(pickupOpId, tvId, result, str(row, "delivery_op_id"));
            dbConfirmed = true;
            return outcome;
        } catch (RuntimeException e) {
            try {
                // Same single transaction as every other pickup isolate path: op row
                // update and installation ISOLATED commit together (never one alone).
                onWriter(() -> db.inTransaction(() -> {
                    db.execute("UPDATE tv_furniture_ops SET state='DELIVERY_PENDING_ISOLATED', "
                            + "delivery_attempt_state='INDETERMINATE_EVER', conflict_detail_json='INDETERMINATE', "
                            + "row_version=row_version+1, updated_at_ms=? WHERE op_id=?",
                            System.currentTimeMillis(), pickupOpId);
                    db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, updated_at_ms=? "
                            + "WHERE tv_id=? AND state='REMOVING'", System.currentTimeMillis(), tvId);
                    return null;
                }));
                dbConfirmed = true;
                return new PurchaseOutcome("DELIVERY_PENDING_ISOLATED", "INDETERMINATE", false);
            } catch (RuntimeException dbWriteFailure) {
                return new PurchaseOutcome("DELIVERY_PENDING_ISOLATED", "DB_WRITE_UNKNOWN", false);
            }
        } finally {
            if (dbConfirmed) {
                gate.removeUnresolvedCoreCall(seq);
            }
            gate.removeActiveOp(seq);
        }
    }

    private PurchaseOutcome applyPickupResult(String opId, String tvId,
            OperationService.OperationResult result, String storedDeliveryOp) {
        if (result == null) {
            return onWriter(() -> db.inTransaction(() -> {
                db.execute("UPDATE tv_furniture_ops SET state='DELIVERY_PENDING_ISOLATED', "
                        + "delivery_attempt_state='INDETERMINATE_EVER', conflict_detail_json='INDETERMINATE', "
                        + "row_version=row_version+1, updated_at_ms=? WHERE op_id=?",
                        System.currentTimeMillis(), opId);
                db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, updated_at_ms=? "
                        + "WHERE tv_id=? AND state='REMOVING'", System.currentTimeMillis(), tvId);
                return new PurchaseOutcome("DELIVERY_PENDING_ISOLATED", "INDETERMINATE", false);
            }));
        }
        ErrorClass ec = classify(result.errorCode());
        boolean firstSeenReplay = result.replay() && storedDeliveryOp == null;
        boolean ok = ec == ErrorClass.NORMAL && !firstSeenReplay && result.operationId().isPresent()
                && result.entitlementId().isPresent()
                && result.status().isPresent() && result.status().get() == OperationStatus.COMMITTED;
        return onWriter(() -> db.inTransaction(() -> {
            if (ok) {
                db.execute("UPDATE tv_furniture_ops SET state='COMPLETED', confirmed_terminal_state='COMPLETED', "
                        + "delivery_op_id=?, entitlement_id=?, row_version=row_version+1, updated_at_ms=? WHERE op_id=?",
                        result.operationId().get().value(), result.entitlementId().get(),
                        System.currentTimeMillis(), opId);
                db.execute("DELETE FROM tv_installations WHERE tv_id=?", tvId);
                db.execute("DELETE FROM tv_spatial_locks WHERE tv_id=?", tvId);
                return new PurchaseOutcome("COMPLETED", result.operationId().get().value(), false);
            }
            String target = firstSeenReplay ? "DELIVERY_PENDING_ISOLATED" : stateFor(CallKind.PICKUP_MAIL, ec);
            String detail = firstSeenReplay ? "UNCORROBORATED_REPLAY" : String.valueOf(result.errorCode());
            db.execute("UPDATE tv_furniture_ops SET state=?, delivery_attempt_state='INDETERMINATE_EVER', "
                    + "conflict_detail_json=?, row_version=row_version+1, updated_at_ms=? WHERE op_id=?",
                    target, detail, System.currentTimeMillis(), opId);
            db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, updated_at_ms=? "
                    + "WHERE tv_id=? AND state='REMOVING'", System.currentTimeMillis(), tvId);
            return new PurchaseOutcome(target, detail, false);
        }));
    }

    /** Auto-refund is physically sealed in Wave 2A (no bridge entry, counter unchanged). */
    public PurchaseOutcome refundOrderSealed(String stableOrderId) {
        return new PurchaseOutcome(str(loadOrder(stableOrderId), "state"), "AUTO_REFUND_SEALED", false);
    }

    /** Auto-resend is physically sealed in Wave 2A. */
    public PurchaseOutcome resendSealed(String detail) {
        return new PurchaseOutcome("SEALED", "AUTO_RESEND_SEALED:" + detail, false);
    }

    /**
     * Same-contract pre-decryption verification mirroring EntitlementItemPayload
     * semantics without referencing the core-plugin class (constant-pool isolation).
     * Meaning: payload syntax/type/count/PDC agreement only; no atomicity claim
     * about Core receipt, free slots, or external persistence.
     */
    public static boolean preverifyPayload(String payloadJson, TvFurnitureSpec spec, String issuedToken) {
        if (payloadJson == null || payloadJson.isBlank() || spec == null || issuedToken == null) {
            return false;
        }
        String id = extractString(payloadJson, "id");
        if (id == null || id.isBlank() || !spec.skuId().equals(id)) {
            return false;
        }
        boolean countSpecified = payloadJson.contains("\"count\"");
        int count = countSpecified ? extractInt(payloadJson, "count", -1) : 1;
        if (count != 1) {
            return false;
        }
        String itemB64 = extractString(payloadJson, "item_b64");
        if (itemB64 == null || itemB64.isBlank()) {
            // item_b64 is mandatory: syntax-only payloads are never accepted.
            return false;
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(itemB64);
            ItemStack stack = ItemStack.deserializeBytes(bytes);
            if (stack == null || stack.getType().isAir() || stack.getAmount() != 1) {
                return false;
            }
            // resolveDeserializedCount equivalent: count==1 specified requires serialized amount 1.
            if (countSpecified && count == 1 && stack.getAmount() > 1) {
                return false;
            }
            if (!TvItems.isAnyTvItem(stack)) {
                return false;
            }
            if (!spec.skuId().equals(TvItems.equipmentTagOf(stack))
                    || !issuedToken.equals(TvItems.placementTokenOf(stack))) {
                return false;
            }
            String reencoded = Base64.getEncoder().encodeToString(stack.serializeAsBytes());
            return reencoded.equals(itemB64);
        } catch (RuntimeException | Error e) {
            return false;
        }
    }

    private static String extractString(String json, String field) {
        int colon = fieldColon(json, field);
        if (colon < 0) {
            return null;
        }
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) {
            return null;
        }
        int q2 = json.indexOf('"', q1 + 1);
        return q2 < 0 ? null : json.substring(q1 + 1, q2);
    }

    private static int extractInt(String json, String field, int def) {
        int colon = fieldColon(json, field);
        if (colon < 0) {
            return def;
        }
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
            i++;
        }
        int start = i;
        if (i < json.length() && json.charAt(i) == '-') {
            i++;
        }
        while (i < json.length() && Character.isDigit(json.charAt(i))) {
            i++;
        }
        try {
            return Integer.parseInt(json.substring(start, i));
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static int fieldColon(String json, String field) {
        String needle = "\"" + field + "\"";
        int from = 0;
        while (from < json.length()) {
            int i = json.indexOf(needle, from);
            if (i < 0) {
                return -1;
            }
            int c = i + needle.length();
            while (c < json.length() && Character.isWhitespace(json.charAt(c))) {
                c++;
            }
            if (c < json.length() && json.charAt(c) == ':') {
                return c;
            }
            from = i + needle.length();
        }
        return -1;
    }

    /**
     * Startup reclassification of all U_old rows (orders + funding complete;
     * furniture RESERVED decided by the supplied positive-evidence function).
     * Must run on tv-db-writer; executes synchronously on the calling writer task.
     */
    public void reclassifyOldRowsSynchronously(String currentBootId,
            Function<Map<String, Object>, Boolean> reservedEvidenceOk,
            BooleanSupplier stopRequested) throws SQLException {
        // Orders
        for (Map<String, Object> row : db.query(
                "SELECT stable_order_id, state FROM tv_orders WHERE process_boot_id<>?", currentBootId)) {
            if (stopRequested.getAsBoolean()) {
                return;
            }
            String state = str(row, "state");
            if (!RecoveryClassifier.uOldStates(RecoveryClassifier.TABLE_ORDERS).contains(state)) {
                continue;
            }
            RecoveryClassifier.Reclass r = RecoveryClassifier.orderReclass(state);
            String id = str(row, "stable_order_id");
            long nowOrder = System.currentTimeMillis();
            // One transaction per row; conflict_detail_json is written in the SAME update
            // (REFUND_SUBMITTED -> CONFLICT_ISOLATED requires it by CHECK).
            db.inTransaction(() -> {
                switch (state) {
                    case "CHARGE_NOT_SUBMITTED" -> db.execute(
                            "UPDATE tv_orders SET state='REJECTED', confirmed_terminal_state='REJECTED', "
                                    + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=?",
                            nowOrder, id);
                    case "CHARGE_SUBMITTED" -> db.execute(
                            "UPDATE tv_orders SET state='CHARGE_INDETERMINATE_ISOLATED', charge_attempt_state='INDETERMINATE_EVER', "
                                    + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=?",
                            nowOrder, id);
                    case "CHARGED_DELIVERY_PENDING" -> db.execute(
                            "UPDATE tv_orders SET state='MAIL_NOT_SENT_ISOLATED', row_version=row_version+1, updated_at_ms=? "
                                    + "WHERE stable_order_id=?", nowOrder, id);
                    case "DELIVERY_SUBMITTED" -> db.execute(
                            "UPDATE tv_orders SET state='MAIL_PENDING_ISOLATED', delivery_attempt_state='INDETERMINATE_EVER', "
                                    + "row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=?",
                            nowOrder, id);
                    case "REFUND_SUBMITTED" -> db.execute(
                            "UPDATE tv_orders SET state='CONFLICT_ISOLATED', refund_attempt_state='INDETERMINATE_EVER', "
                                    + "conflict_detail_json=?, row_version=row_version+1, updated_at_ms=? WHERE stable_order_id=?",
                            r.conflictDetail(), nowOrder, id);
                    default -> { /* unreachable given contains check */ }
                }
                return null;
            });
        }
        // Funding (verify JAR only; table may not exist in general JAR)
        if (db.verifyCompiled()) {
            for (Map<String, Object> row : db.query(
                    "SELECT singleton_slot, state FROM tv_verify_funding_ops WHERE process_boot_id<>?", currentBootId)) {
                if (stopRequested.getAsBoolean()) {
                    return;
                }
                String state = str(row, "state");
                if ("FUND_NOT_SUBMITTED".equals(state)) {
                    db.execute("UPDATE tv_verify_funding_ops SET state='FUND_CANCELLED', "
                            + "confirmed_terminal_state='FUND_CANCELLED', row_version=row_version+1, updated_at_ms=? "
                            + "WHERE singleton_slot=1", System.currentTimeMillis());
                } else if ("FUND_SUBMITTED".equals(state)) {
                    db.execute("UPDATE tv_verify_funding_ops SET state='FUND_INDETERMINATE', "
                            + "fund_attempt_state='INDETERMINATE_EVER', row_version=row_version+1, updated_at_ms=? "
                            + "WHERE singleton_slot=1", System.currentTimeMillis());
                }
            }
        }
        // Furniture
        for (Map<String, Object> row : db.query(
                "SELECT * FROM tv_furniture_ops WHERE process_boot_id<>?", currentBootId)) {
            if (stopRequested.getAsBoolean()) {
                return;
            }
            String state = str(row, "state");
            if (!RecoveryClassifier.uOldStates(RecoveryClassifier.TABLE_FURNITURE).contains(state)) {
                continue;
            }
            boolean evidence = "RESERVED".equals(state) && reservedEvidenceOk != null
                    && Boolean.TRUE.equals(reservedEvidenceOk.apply(row));
            RecoveryClassifier.Reclass r = RecoveryClassifier.furnitureReclass(state, evidence);
            String opId = str(row, "op_id");
            String tvId = str(row, "tv_id");
            long now = System.currentTimeMillis();
            // One transaction per row: ops transition + lock release / installation isolation atomically.
            db.inTransaction(() -> {
                switch (r.targetState()) {
                    case "ROLLED_BACK" -> {
                        db.execute("UPDATE tv_furniture_ops SET state='ROLLED_BACK', confirmed_terminal_state='ROLLED_BACK', "
                                + "row_version=row_version+1, updated_at_ms=? WHERE op_id=?", now, opId);
                        db.execute("DELETE FROM tv_spatial_locks WHERE op_id=?", opId);
                    }
                    case "CONSUME_UNCONFIRMED" -> db.execute(
                            "UPDATE tv_furniture_ops SET state='CONSUME_UNCONFIRMED', consume_save_state='UNCONFIRMED', "
                                    + "row_version=row_version+1, updated_at_ms=? WHERE op_id=?", now, opId);
                    case "CONFLICT_ISOLATED" -> {
                        db.execute("UPDATE tv_furniture_ops SET state='CONFLICT_ISOLATED', conflict_detail_json=?, "
                                + "row_version=row_version+1, updated_at_ms=? WHERE op_id=?",
                                r.conflictDetail(), now, opId);
                        if (r.isolateInstallation()) {
                            db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, "
                                    + "updated_at_ms=? WHERE tv_id=?", now, tvId);
                        }
                    }
                    case "DELIVERY_NOT_SENT_ISOLATED" -> {
                        db.execute("UPDATE tv_furniture_ops SET state='DELIVERY_NOT_SENT_ISOLATED', "
                                + "row_version=row_version+1, updated_at_ms=? WHERE op_id=?", now, opId);
                        db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, "
                                + "updated_at_ms=? WHERE tv_id=? AND state='REMOVING'", now, tvId);
                    }
                    case "DELIVERY_PENDING_ISOLATED" -> {
                        db.execute("UPDATE tv_furniture_ops SET state='DELIVERY_PENDING_ISOLATED', "
                                + "delivery_attempt_state='INDETERMINATE_EVER', row_version=row_version+1, "
                                + "updated_at_ms=? WHERE op_id=?", now, opId);
                        db.execute("UPDATE tv_installations SET state='ISOLATED', row_version=row_version+1, "
                                + "updated_at_ms=? WHERE tv_id=? AND state='REMOVING'", now, tvId);
                    }
                    default -> { /* no-op */ }
                }
                return null;
            });
        }
    }

    public TvDatabase database() {
        return db;
    }

    public DispatchGate gate() {
        return gate;
    }

    public Optional<UUID> parseUuid(String s) {
        try {
            return Optional.of(UUID.fromString(s));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Persisted CAS reservation totals (second axis; distinct from boot API entries). */
    public Map<String, Long> persistedCasReservations() {
        return onWriter(() -> {
            Map<String, Long> out = new LinkedHashMap<>();
            out.put("charge", db.queryLong("SELECT COALESCE(SUM(cas_charge_reservations),0) FROM tv_orders"));
            out.put("delivery", db.queryLong("SELECT COALESCE(SUM(cas_delivery_reservations),0) FROM tv_orders"));
            out.put("pickupDelivery", db.queryLong(
                    "SELECT COALESCE(SUM(cas_delivery_reservations),0) FROM tv_furniture_ops"));
            if (db.verifyCompiled()) {
                out.put("fund", db.queryLong("SELECT COALESCE(SUM(cas_submit_reservations),0) FROM tv_verify_funding_ops"));
            } else {
                out.put("fund", 0L);
            }
            return out;
        });
    }
}
