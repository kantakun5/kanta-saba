package dev.fugu.tv.purchase;

import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * B-238 purchase delegation for the general-sale path (B-234b-2 Wave 2B, plan section 2.5).
 *
 * <p>The FTC1 wire never carries the real B-238 quoteId/orderId: the server keeps at most one
 * live quote per player in memory, keyed by the client's {@code RequestQuote.requestId}
 * (the {@code quoteToken}), and replies contain only the mapped rejection code plus a
 * sanitized {@code "equipment:..."} detail. Client-declared catalog generation, terms
 * fingerprint and quote expiry are never trusted; the held quote values are authoritative.
 * Every unavailable dependency fails closed.
 */
public final class TvTraderPurchaseBridge {

    /** Common reply shared by the FTC1 wire and the {@code /menu} hub. */
    public record PurchaseReply(boolean accepted, TvRejectionCode rejectionCodeOrNull,
                                String detailOrEmpty, String outcomeCodeOrNull) {}

    /** B-238 provider id (plan section 2.2; identical to {@code TvEquipmentProvider.PROVIDER_ID}). */
    private static final String PROVIDER_ID = "fugu-tv";

    private static final long MAX_QUOTE_TTL_MS = 60_000L;
    private static final int MAX_DETAIL_BYTES = 256;

    private final Supplier<TvPluginConfig> configSupplier;
    private final BooleanSupplier verifyCompiledSupplier;
    private final BooleanSupplier operationalGateSupplier;
    private final Supplier<Optional<ControlContext>> controlContextSupplier;
    private final Supplier<TraderEquipmentService> equipmentServiceSupplier;
    private final Supplier<OperationAuthorizationService> authorizationServiceSupplier;
    private final LongSupplier clockMs;

    private final ConcurrentHashMap<UUID, PlayerState> players = new ConcurrentHashMap<>();

    /** Per-player memory: the view-epoch counter survives {@link #clearPlayer} by design. */
    private static final class PlayerState {
        final AtomicLong viewEpochCounter = new AtomicLong(0L);
        /** Bumped by clearPlayer so in-flight quote/submit completions cannot resurrect cleared state. */
        final AtomicLong clearGeneration = new AtomicLong(0L);
        final ConcurrentHashMap<String, PurchaseReply> orderStatuses = new ConcurrentHashMap<>();
        final Object lock = new Object();
        volatile HeldQuote held;
    }

    private static final class HeldQuote {
        final String quoteRequestId;
        final String quoteId;
        final String skuId;
        final String stableKey;
        final long priceMinor;
        final long catalogGeneration;
        final long viewEpoch;
        final long connectionEpoch;
        final long expiresAtMs;
        volatile String lastOrderOpId;

        HeldQuote(String quoteRequestId, String quoteId, String skuId, String stableKey,
                long priceMinor, long catalogGeneration, long viewEpoch, long connectionEpoch,
                long expiresAtMs) {
            this.quoteRequestId = quoteRequestId;
            this.quoteId = quoteId;
            this.skuId = skuId;
            this.stableKey = stableKey;
            this.priceMinor = priceMinor;
            this.catalogGeneration = catalogGeneration;
            this.viewEpoch = viewEpoch;
            this.connectionEpoch = connectionEpoch;
            this.expiresAtMs = expiresAtMs;
        }
    }

    public TvTraderPurchaseBridge(
            Supplier<TvPluginConfig> configSupplier,
            BooleanSupplier verifyCompiledSupplier,
            BooleanSupplier operationalGateSupplier,
            Supplier<Optional<ControlContext>> controlContextSupplier,
            Supplier<TraderEquipmentService> equipmentServiceSupplier,
            Supplier<OperationAuthorizationService> authorizationServiceSupplier,
            LongSupplier clockMs) {
        this.configSupplier = configSupplier;
        this.verifyCompiledSupplier = verifyCompiledSupplier;
        this.operationalGateSupplier = operationalGateSupplier;
        this.controlContextSupplier = controlContextSupplier;
        this.equipmentServiceSupplier = equipmentServiceSupplier;
        this.authorizationServiceSupplier = authorizationServiceSupplier;
        this.clockMs = clockMs;
    }

    public CompletableFuture<PurchaseReply> requestQuote(UUID playerId, String quoteRequestId,
            String skuId, int quantity, String currencyId, int currencyScale, long unitPriceMinor,
            String surfaceId) {
        TvPluginConfig config = configOrNull();
        if (!purchaseEnabled(config)) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled"));
        }
        if (playerId == null) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.PERMISSION_DENIED, "tv:control_context_unavailable"));
        }
        if (quoteRequestId == null || quoteRequestId.isBlank()) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.INVALID_FRAME, "tv:invalid_request"));
        }
        Optional<TvFurnitureSpec> specOpt = TvFurnitureSpec.fromSkuId(skuId);
        if (specOpt.isEmpty()) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.UNSUPPORTED_COMMAND, "tv:unknown_sku"));
        }
        TvFurnitureSpec spec = specOpt.get();
        if (quantity != 1) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.INVALID_FRAME, "tv:quantity_must_be_1"));
        }
        if (!isCanonicalClientCurrency(currencyId, currencyScale)
                || !TvFurnitureSpec.verifyCurrencyAndPrice(spec, currencyId, currencyScale, quantity, unitPriceMinor)) {
            return CompletableFuture.completedFuture(rejectedForReason(EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH));
        }
        Optional<ControlContext> controlContext = controlContextOrEmpty();
        if (controlContext.isEmpty()) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.PERMISSION_DENIED, "tv:control_context_unavailable"));
        }
        OptionalLong connectionEpoch = connectionEpochOf(playerId);
        if (connectionEpoch.isEmpty()) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.PERMISSION_DENIED, "tv:connection_epoch_unavailable"));
        }
        TraderEquipmentService equipment = equipmentServiceOrNull();
        if (equipment == null) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.PERMISSION_DENIED, "tv:trader_service_unavailable"));
        }
        PlayerState stateAtStart = stateFor(playerId);
        long clearGeneration = stateAtStart.clearGeneration.get();
        long viewEpoch = stateAtStart.viewEpochCounter.incrementAndGet();
        String stableKey = stableKeyFor(spec);
        long ttlMs = Math.min(Math.max(config.quoteTtlMs(), 1L), MAX_QUOTE_TTL_MS);
        CompletableFuture<TraderEquipmentService.EquipmentQuoteResult> future;
        try {
            future = equipment.createEquipmentQuoteAsync(new TraderEquipmentService.EquipmentQuoteRequest(
                    playerId, PROVIDER_ID, stableKey, "", surfaceId == null ? "" : surfaceId,
                    connectionEpoch.getAsLong(), viewEpoch, controlContext.get()));
        } catch (Throwable e) {
            return CompletableFuture.completedFuture(internalError());
        }
        if (future == null) {
            return CompletableFuture.completedFuture(internalError());
        }
        return future.handle((result, err) -> {
            if (err != null || result == null) {
                return internalError();
            }
            try {
                if (result.ok()) {
                    String quoteId = result.quoteIdOrNull();
                    if (quoteId == null || quoteId.isBlank()) {
                        return internalError();
                    }
                    long canonicalPrice = spec.priceMinorForScale(TvFurnitureSpec.DEFAULT_CURRENCY_SCALE);
                    if (result.priceMinor() <= 0L || result.priceMinor() != canonicalPrice) {
                        return rejectedForReason(EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH);
                    }
                    HeldQuote held = new HeldQuote(quoteRequestId, quoteId, spec.skuId(), stableKey,
                            canonicalPrice, result.catalogGeneration(), viewEpoch,
                            connectionEpoch.getAsLong(), nowMs() + ttlMs);
                    PlayerState state = stateFor(playerId);
                    synchronized (state.lock) {
                        if (state.clearGeneration.get() != clearGeneration) {
                            return rejected(TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:quote_required");
                        }
                        // A late completion must never overwrite a newer held quote.
                        if (state.held == null || held.viewEpoch > state.held.viewEpoch) {
                            state.held = held;
                        }
                    }
                    return new PurchaseReply(true, null, detail("equipment:QUOTE_ISSUED"), "QUOTE_ISSUED");
                }
                EquipmentRejectReason reason = result.rejectReasonOrNull();
                if (reason == null) {
                    return internalError();
                }
                return rejectedForReason(reason);
            } catch (Throwable e) {
                return internalError();
            }
        });
    }

    public CompletableFuture<PurchaseReply> submitOrder(UUID playerId, String quoteToken,
            String stableOrderId, String skuId, int quantity, String currencyId, int currencyScale,
            long unitPriceMinor, String surfaceId) {
        TvPluginConfig config = configOrNull();
        if (!purchaseEnabled(config)) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled"));
        }
        if (playerId == null) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.PERMISSION_DENIED, "tv:control_context_unavailable"));
        }
        PlayerState state = players.get(playerId);
        HeldQuote held = state == null ? null : state.held;
        long clearGeneration = state == null ? 0L : state.clearGeneration.get();
        if (held == null || !Objects.equals(held.quoteRequestId, quoteToken)) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:quote_required"));
        }
        if (nowMs() >= held.expiresAtMs) {
            synchronized (state.lock) {
                if (state.held == held) {
                    state.held = null;
                }
            }
            return CompletableFuture.completedFuture(rejectedForReason(EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED));
        }
        Optional<TvFurnitureSpec> specOpt = TvFurnitureSpec.fromSkuId(skuId);
        if (specOpt.isEmpty()) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.UNSUPPORTED_COMMAND, "tv:unknown_sku"));
        }
        TvFurnitureSpec spec = specOpt.get();
        if (quantity != 1) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.INVALID_FRAME, "tv:quantity_must_be_1"));
        }
        if (!isCanonicalClientCurrency(currencyId, currencyScale)
                || !TvFurnitureSpec.verifyCurrencyAndPrice(spec, currencyId, currencyScale, quantity, unitPriceMinor)
                || !spec.skuId().equals(held.skuId) || unitPriceMinor != held.priceMinor) {
            return CompletableFuture.completedFuture(rejectedForReason(EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH));
        }
        if (stableOrderId == null || stableOrderId.isBlank()) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.INVALID_FRAME, "tv:invalid_stable_order_id"));
        }
        String orderOpId = "tv:" + stableOrderId;
        if (held.lastOrderOpId != null && !held.lastOrderOpId.equals(orderOpId)) {
            return CompletableFuture.completedFuture(rejectedForReason(EquipmentRejectReason.EXISTING_ORDER_CONFLICT));
        }
        Optional<ControlContext> controlContext = controlContextOrEmpty();
        if (controlContext.isEmpty()) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.PERMISSION_DENIED, "tv:control_context_unavailable"));
        }
        OptionalLong connectionEpoch = connectionEpochOf(playerId);
        if (connectionEpoch.isEmpty()) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.PERMISSION_DENIED, "tv:connection_epoch_unavailable"));
        }
        if (connectionEpoch.getAsLong() != held.connectionEpoch) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:connection_epoch_changed"));
        }
        TraderEquipmentService equipment = equipmentServiceOrNull();
        if (equipment == null) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.PERMISSION_DENIED, "tv:trader_service_unavailable"));
        }
        // Re-validate under the lock and claim this stable order id atomically, so a
        // concurrent submit with a different stableOrderId cannot slip past the check.
        PurchaseReply early = null;
        synchronized (state.lock) {
            HeldQuote current = state.held;
            if (current == null || current != held || !Objects.equals(current.quoteRequestId, quoteToken)) {
                early = rejected(TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:quote_required");
            } else if (nowMs() >= current.expiresAtMs) {
                state.held = null;
                early = rejectedForReason(EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED);
            } else if (current.lastOrderOpId != null && !current.lastOrderOpId.equals(orderOpId)) {
                early = rejectedForReason(EquipmentRejectReason.EXISTING_ORDER_CONFLICT);
            } else {
                current.lastOrderOpId = orderOpId;
            }
        }
        if (early != null) {
            return CompletableFuture.completedFuture(early);
        }
        CompletableFuture<TraderEquipmentService.EquipmentPurchaseResult> future;
        try {
            future = equipment.commitEquipmentPurchaseAsync(new TraderEquipmentService.EquipmentPurchaseRequest(
                    playerId, held.quoteId, orderOpId, "", surfaceId == null ? "" : surfaceId,
                    held.priceMinor, held.catalogGeneration, held.viewEpoch, held.connectionEpoch,
                    controlContext.get()));
        } catch (Throwable e) {
            return CompletableFuture.completedFuture(internalError());
        }
        if (future == null) {
            return CompletableFuture.completedFuture(internalError());
        }
        return future.handle((result, err) -> {
            if (err != null || result == null) {
                return internalError();
            }
            try {
                PurchaseReply reply;
                if (result.ok()) {
                    String outcome = sanitizeOutcome(result.outcomeCode());
                    reply = new PurchaseReply(true, null, detail("equipment:" + outcome), outcome);
                } else {
                    EquipmentRejectReason reason = result.rejectReasonOrNull();
                    if (reason == null) {
                        return internalError();
                    }
                    reply = rejectedForReason(reason);
                }
                PlayerState current = stateFor(playerId);
                synchronized (current.lock) {
                    if (current.clearGeneration.get() == clearGeneration) {
                        current.orderStatuses.put(stableOrderId, reply);
                    }
                }
                return reply;
            } catch (Throwable e) {
                return internalError();
            }
        });
    }

    public CompletableFuture<PurchaseReply> queryOrderStatus(UUID playerId, String stableOrderId) {
        if (!operationalGateOk()) {
            return CompletableFuture.completedFuture(
                    rejected(TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled"));
        }
        if (playerId != null && stableOrderId != null) {
            PlayerState state = players.get(playerId);
            if (state != null) {
                PurchaseReply recorded = state.orderStatuses.get(stableOrderId);
                if (recorded != null) {
                    return CompletableFuture.completedFuture(recorded);
                }
            }
        }
        return CompletableFuture.completedFuture(rejected(
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:ORDER_STATUS_UNAVAILABLE"));
    }

    /** Drops the held quote and recorded order statuses; the view epoch counter is kept. */
    public void clearPlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        PlayerState state = players.get(playerId);
        if (state == null) {
            return;
        }
        synchronized (state.lock) {
            state.held = null;
            state.clearGeneration.incrementAndGet();
        }
        state.orderStatuses.clear();
    }

    // ---------------- stable key (mirrors TvEquipmentProvider, plan section 2.2) ----------------

    static String stableKeyFor(TvFurnitureSpec spec) {
        return TvEquipmentProvider.stableKeyFor(spec);
    }

    // ---------------- rejection mapping (plan section 2.5) ----------------

    static TvRejectionCode mapReason(EquipmentRejectReason reason) {
        return switch (reason) {
            case CONTRACT_VERSION_MISMATCH, SERVER_CONTRACT_UNSUPPORTED, PURCHASES_DISABLED -> TvRejectionCode.UNSUPPORTED_COMMAND;
            case QUOTE_REQUIRED_OR_EXPIRED, PRICE_OR_GENERATION_MISMATCH, EXISTING_ORDER_CONFLICT -> TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED;
            case OPTION_ARG_MISMATCH -> TvRejectionCode.INVALID_FRAME;
            case TRADER_LOCKED, INELIGIBLE_OWNERSHIP_LIMIT, INSUFFICIENT_FUNDS -> TvRejectionCode.PERMISSION_DENIED;
        };
    }

    private static PurchaseReply rejectedForReason(EquipmentRejectReason reason) {
        return new PurchaseReply(false, mapReason(reason), detail("equipment:" + reason.name()), null);
    }

    private static PurchaseReply rejected(TvRejectionCode code, String detail) {
        return new PurchaseReply(false, code, detail(detail), null);
    }

    private static PurchaseReply internalError() {
        return rejected(TvRejectionCode.PERMISSION_DENIED, "tv:internal_error");
    }

    /** Outcome codes keep only {@code [A-Z0-9_]} (after upper-casing); empty becomes {@code UNKNOWN}. */
    static String sanitizeOutcome(String outcomeCode) {
        if (outcomeCode == null) {
            return "UNKNOWN";
        }
        StringBuilder sb = new StringBuilder(outcomeCode.length());
        for (int i = 0; i < outcomeCode.length(); i++) {
            char c = Character.toUpperCase(outcomeCode.charAt(i));
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
            }
        }
        return sb.isEmpty() ? "UNKNOWN" : sb.toString();
    }

    /**
     * Last-line guarantee for wire-bound detail text: printable ASCII only (so one
     * character is exactly one byte and truncation can never split a code point),
     * at most 256 bytes, and no {@code "://"}.
     */
    static String detail(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.contains("://") ? raw.replace("://", ":") : raw;
        StringBuilder sb = new StringBuilder(Math.min(s.length(), MAX_DETAIL_BYTES));
        for (int i = 0; i < s.length() && sb.length() < MAX_DETAIL_BYTES; i++) {
            char c = s.charAt(i);
            if (c >= 0x20 && c < 0x7f) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // ---------------- fail-closed supplier access ----------------

    private TvPluginConfig configOrNull() {
        try {
            return configSupplier == null ? null : configSupplier.get();
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * Fail-closed operating gate: the operational supplier must resolve to true and
     * the verify-compiled supplier must resolve at all. An unresolvable verify flag
     * never falls back to general-JAR treatment.
     */
    private boolean operationalGateOk() {
        if (!operationalOrFalse()) {
            return false;
        }
        return verifyCompiledOrNull() != null;
    }

    private boolean operationalOrFalse() {
        try {
            return operationalGateSupplier != null && operationalGateSupplier.getAsBoolean();
        } catch (Throwable e) {
            return false;
        }
    }

    private Boolean verifyCompiledOrNull() {
        if (verifyCompiledSupplier == null) {
            return null;
        }
        try {
            return verifyCompiledSupplier.getAsBoolean();
        } catch (Throwable e) {
            return null;
        }
    }

    private boolean purchaseEnabled(TvPluginConfig config) {
        if (config == null || !operationalOrFalse()) {
            return false;
        }
        Boolean verifyCompiled = verifyCompiledOrNull();
        if (verifyCompiled == null) {
            return false;
        }
        try {
            // Config currency must be the canonical fugu_coin / scale 2, fail-closed.
            if (!TvFurnitureSpec.CURRENCY_ID.equals(config.currencyId())
                    || config.currencyScale() != TvFurnitureSpec.DEFAULT_CURRENCY_SCALE) {
                return false;
            }
            return config.effectiveEnabled(TvPluginConfig.Feature.PURCHASE, verifyCompiled);
        } catch (Throwable e) {
            return false;
        }
    }

    /** Client-declared currency must be the canonical id/scale; other scales are never accepted. */
    private static boolean isCanonicalClientCurrency(String currencyId, int currencyScale) {
        return currencyScale == TvFurnitureSpec.DEFAULT_CURRENCY_SCALE
                && TvFurnitureSpec.CURRENCY_ID.equals(currencyId);
    }

    private Optional<ControlContext> controlContextOrEmpty() {
        try {
            Optional<ControlContext> ctx = controlContextSupplier == null ? null : controlContextSupplier.get();
            return ctx == null ? Optional.empty() : ctx;
        } catch (Throwable e) {
            return Optional.empty();
        }
    }

    private OptionalLong connectionEpochOf(UUID playerId) {
        OperationAuthorizationService auth;
        try {
            auth = authorizationServiceSupplier == null ? null : authorizationServiceSupplier.get();
        } catch (Throwable e) {
            return OptionalLong.empty();
        }
        if (auth == null) {
            return OptionalLong.empty();
        }
        try {
            OptionalLong epoch = auth.currentConnectionEpoch(playerId);
            return epoch == null ? OptionalLong.empty() : epoch;
        } catch (Throwable e) {
            return OptionalLong.empty();
        }
    }

    private TraderEquipmentService equipmentServiceOrNull() {
        try {
            return equipmentServiceSupplier == null ? null : equipmentServiceSupplier.get();
        } catch (Throwable e) {
            return null;
        }
    }

    private long nowMs() {
        try {
            return clockMs == null ? System.currentTimeMillis() : clockMs.getAsLong();
        } catch (Throwable e) {
            return System.currentTimeMillis();
        }
    }

    private PlayerState stateFor(UUID playerId) {
        return players.computeIfAbsent(playerId, k -> new PlayerState());
    }
}
