package dev.fugu.villager;

import dev.fugu.api.entitlement.MailboxItemPayloadVerifier;
import dev.fugu.api.entitlement.VerifiedItemPayload;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.api.trader.TrainingDummyLedgerService;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.PlayerId;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.block.Container;

/**
 * Phase A–E equipment order coordinator (B-238 design §4.2): the {@link TraderEquipmentService}
 * facade registered in the Bukkit {@code ServicesManager}. Dedicated UIs and two-step commands
 * in every provider plugin reach quotes/orders through {@code fugu-core-api} alone.
 *
 * <p>Invariants held here: a quote mints {@code reserved_order_id} before the unit item is built
 * (training-dummy and Fugu TV origins {@code "order:"+orderId} are baked into the verified
 * payload, so quote and order payload hashes are byte-identical for all 24 SKUs); Phase B
 * consumes the quote and inserts the order in one SQLite transaction; Phase C re-verifies
 * unlock/eligibility/ownership
 * and mints {@code CHARGE_NEW_PURCHASE}; Phase D durably fixes {@code CORE_IN_FLIGHT} before the
 * Core 1-TX submission and never rolls back; Phase E recovery claims only
 * {@code SUBMITTING_PREFLIGHT/CORE_IN_FLIGHT/RECONCILING} rows and never touches
 * {@code MANUAL_REVIEW}.
 */
public final class EquipmentOrderCoordinator implements TraderEquipmentService, AutoCloseable {

    public static final String TRAINING_DUMMY_STABLE_KEY = "EQ:fugu-combat:training_dummy";
    /** Fugu TV stable keys (B-234b-2 §2.3): order origin is passed, but no purchase-time cap applies. */
    public static final Set<String> TV_STABLE_KEYS =
            Set.of(
                    "EQ:fugu-tv:tv_small_1x1",
                    "EQ:fugu-tv:tv_wide_3x2",
                    "EQ:fugu-tv:tv_theater_4x3");
    public static final int MAX_DUMMIES_PER_PLAYER = 2;
    public static final long QUOTE_TTL_MS = 60_000L;
    public static final long CHARGE_TOKEN_TTL_MS = 30_000L;
    public static final long ABORT_TOKEN_TTL_MS = 60_000L;
    private static final String ENTITLEMENT_TYPE_ITEM = "item";

    private static final NamespacedKey KEY_DUMMY_ITEM =
            NamespacedKey.fromString("fugucombat:training_dummy_item");
    private static final NamespacedKey KEY_DUMMY_ORIGIN =
            NamespacedKey.fromString("fugucombat:dummy_origin_id");

    private static final List<String> ABORTABLE_FROM_STATES =
            List.of("SUBMITTING_PREFLIGHT", "CORE_IN_FLIGHT", "RECONCILING");

    /** Scans one online player's full inventory tree for training-dummy origin keys. */
    @FunctionalInterface
    public interface DummyOriginInventoryScanner {
        Set<String> scanDummyOrigins(UUID playerId) throws Exception;
    }

    /** Pre-purchase inventory-full check ({@code false} fails Phase C closed). */
    @FunctionalInterface
    public interface InventorySpaceChecker {
        boolean hasSpace(UUID playerId);
    }

    private final EquipmentOrderStore store;
    private final TraderEquipmentRegistry registry;
    private final String currencyId;
    private final Supplier<PrincipalHandle> principalSupplier;
    private final Supplier<TraderStateService> stateSupplier;
    private final Supplier<OperationAuthorizationService> authorizationSupplier;
    private final Supplier<OperationService> operationSupplier;
    private final Supplier<MailboxItemPayloadVerifier> verifierSupplier;
    private final Supplier<TrainingDummyLedgerService> dummyLedgerSupplier;
    private final DummyOriginInventoryScanner inventoryScanner;
    private final InventorySpaceChecker inventorySpaceChecker;
    private final Supplier<ControlContext> controlContextSupplier;
    private final boolean allowAbsentTraderServiceCompat;
    private final BooleanSupplier purchaseAcceptanceStopSupplier;
    private final Logger logger;
    private final long ownerEpoch;
    private final ExecutorService worker;

    /**
     * Production constructor with default reopened acceptance ({@code () -> false}): new quotes
     * and purchases proceed, subject to every other Core/registry/eligibility check. Callers that
     * need the {@code purchases-enabled} emergency stop use the 15-argument constructor below.
     */
    public EquipmentOrderCoordinator(
            EquipmentOrderStore store,
            TraderEquipmentRegistry registry,
            String currencyId,
            Supplier<PrincipalHandle> principalSupplier,
            Supplier<TraderStateService> stateSupplier,
            Supplier<OperationAuthorizationService> authorizationSupplier,
            Supplier<OperationService> operationSupplier,
            Supplier<MailboxItemPayloadVerifier> verifierSupplier,
            Supplier<TrainingDummyLedgerService> dummyLedgerSupplier,
            DummyOriginInventoryScanner inventoryScanner,
            InventorySpaceChecker inventorySpaceChecker,
            Supplier<ControlContext> controlContextSupplier,
            boolean allowAbsentTraderServiceCompat,
            Logger logger) {
        this(
                store,
                registry,
                currencyId,
                principalSupplier,
                stateSupplier,
                authorizationSupplier,
                operationSupplier,
                verifierSupplier,
                dummyLedgerSupplier,
                inventoryScanner,
                inventorySpaceChecker,
                controlContextSupplier,
                allowAbsentTraderServiceCompat,
                logger,
                () -> false);
    }

    /**
     * Production constructor wired to the village-shop emergency stop: {@code
     * purchaseAcceptanceStopSupplier} returning {@code true} refuses new quotes/purchases with
     * {@code PURCHASES_DISABLED} before any store/registry/Core access. A {@code null} supplier
     * or a throwing supplier fails closed ({@code true}). Startup recovery of existing orders is
     * deliberately not gated by this supplier.
     */
    public EquipmentOrderCoordinator(
            EquipmentOrderStore store,
            TraderEquipmentRegistry registry,
            String currencyId,
            Supplier<PrincipalHandle> principalSupplier,
            Supplier<TraderStateService> stateSupplier,
            Supplier<OperationAuthorizationService> authorizationSupplier,
            Supplier<OperationService> operationSupplier,
            Supplier<MailboxItemPayloadVerifier> verifierSupplier,
            Supplier<TrainingDummyLedgerService> dummyLedgerSupplier,
            DummyOriginInventoryScanner inventoryScanner,
            InventorySpaceChecker inventorySpaceChecker,
            Supplier<ControlContext> controlContextSupplier,
            boolean allowAbsentTraderServiceCompat,
            Logger logger,
            BooleanSupplier purchaseAcceptanceStopSupplier) {
        this.store = Objects.requireNonNull(store, "store");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.currencyId = currencyId == null || currencyId.isBlank() ? "fugu_coin" : currencyId;
        this.principalSupplier = principalSupplier;
        this.stateSupplier = stateSupplier;
        this.authorizationSupplier = authorizationSupplier;
        this.operationSupplier = operationSupplier;
        this.verifierSupplier = verifierSupplier;
        this.dummyLedgerSupplier = dummyLedgerSupplier;
        this.inventoryScanner = inventoryScanner;
        this.inventorySpaceChecker = inventorySpaceChecker;
        this.controlContextSupplier = controlContextSupplier;
        this.allowAbsentTraderServiceCompat = allowAbsentTraderServiceCompat;
        this.purchaseAcceptanceStopSupplier = purchaseAcceptanceStopSupplier;
        this.logger = logger == null ? Logger.getLogger(EquipmentOrderCoordinator.class.getName()) : logger;
        long epoch = new java.util.Random().nextLong() & Long.MAX_VALUE;
        this.ownerEpoch = epoch == 0L ? 1L : epoch;
        ThreadFactory factory =
                runnable -> {
                    Thread thread = new Thread(runnable, "equipment-order-worker");
                    thread.setDaemon(true);
                    return thread;
                };
        this.worker = Executors.newSingleThreadExecutor(factory);
    }

    // Test-only seam kept for the existing Phase A-E harness: {@code enforceGateForTest} maps to
    // a constant stop supplier ({@code true} = gate enforced, {@code false} = gate off).
    EquipmentOrderCoordinator(
            EquipmentOrderStore store,
            TraderEquipmentRegistry registry,
            String currencyId,
            Supplier<PrincipalHandle> principalSupplier,
            Supplier<TraderStateService> stateSupplier,
            Supplier<OperationAuthorizationService> authorizationSupplier,
            Supplier<OperationService> operationSupplier,
            Supplier<MailboxItemPayloadVerifier> verifierSupplier,
            Supplier<TrainingDummyLedgerService> dummyLedgerSupplier,
            DummyOriginInventoryScanner inventoryScanner,
            InventorySpaceChecker inventorySpaceChecker,
            Supplier<ControlContext> controlContextSupplier,
            boolean allowAbsentTraderServiceCompat,
            Logger logger,
            boolean enforceGateForTest) {
        this(
                store,
                registry,
                currencyId,
                principalSupplier,
                stateSupplier,
                authorizationSupplier,
                operationSupplier,
                verifierSupplier,
                dummyLedgerSupplier,
                inventoryScanner,
                inventorySpaceChecker,
                controlContextSupplier,
                allowAbsentTraderServiceCompat,
                logger,
                () -> enforceGateForTest);
    }

    /**
     * New-quote/new-purchase acceptance gate (B-309): a {@code null} or throwing supplier fails
     * closed. Existing-order startup recovery ({@link #recoverPendingOnStartupAsync()}) never
     * consults this gate.
     */
    private boolean isPurchaseAcceptanceStopped() {
        BooleanSupplier supplier = purchaseAcceptanceStopSupplier;
        if (supplier == null) {
            return true;
        }
        try {
            return supplier.getAsBoolean();
        } catch (RuntimeException ex) {
            return true;
        }
    }

    @Override
    public void close() {
        worker.shutdownNow();
    }

    public long ownerEpoch() {
        return ownerEpoch;
    }

    /** Strict TV stable-key check (known 3 keys only; no prefix guessing). */
    public static boolean isTvStableKey(String stableKey) {
        return stableKey != null && TV_STABLE_KEYS.contains(stableKey);
    }

    // -------------------------------------------------------------------------------------------------
    // TraderEquipmentService facade
    // -------------------------------------------------------------------------------------------------

    @Override
    public void invalidateCatalogForProvider(String providerId) {
        if (providerId == null || providerId.isBlank()) {
            return;
        }
        // 1) In-memory lock first (synchronous, no DB/Core wait on the caller's thread beyond the
        //    in-memory Core mirror update).
        registry.invalidateLocal(providerId);
        OperationAuthorizationService auth = safeGet(authorizationSupplier);
        PrincipalHandle principal = safeGet(principalSupplier);
        if (auth != null && principal != null) {
            try {
                auth.invalidateProvider(principal, providerId);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "Core provider invalidation failed provider=" + providerId, ex);
            }
        }
        // 2) Durable revoked sweep on the order worker.
        worker.submit(
                () -> {
                    try {
                        store.revokeUnconsumedQuotes(providerId, System.currentTimeMillis());
                    } catch (RuntimeException ex) {
                        logger.log(
                                Level.WARNING,
                                "durable quote revocation sweep failed provider=" + providerId,
                                ex);
                    }
                });
    }

    @Override
    public CompletableFuture<EquipmentQuoteResult> createEquipmentQuoteAsync(EquipmentQuoteRequest req) {
        Objects.requireNonNull(req, "req");
        // B-309: refuse new quotes before worker/store/registry/Core access while purchase
        // acceptance is stopped. Existing-order recovery ({@link #recoverPendingOnStartupAsync})
        // is deliberately not gated.
        if (isPurchaseAcceptanceStopped()) {
            return CompletableFuture.completedFuture(
                    EquipmentQuoteResult.rejected(
                            EquipmentRejectReason.PURCHASES_DISABLED, 0L, 0L, 0L, req.viewEpoch()));
        }
        return CompletableFuture.supplyAsync(() -> doCreateQuote(req), worker);
    }

    @Override
    public CompletableFuture<EquipmentPurchaseResult> commitEquipmentPurchaseAsync(EquipmentPurchaseRequest req) {
        Objects.requireNonNull(req, "req");
        // B-309: refuse new purchases before worker/store/quote-consumption/charge/delivery.
        // No existing quote or order row is read or modified here.
        if (isPurchaseAcceptanceStopped()) {
            return CompletableFuture.completedFuture(
                    EquipmentPurchaseResult.rejected(
                            EquipmentRejectReason.PURCHASES_DISABLED, "PURCHASES_DISABLED"));
        }
        return CompletableFuture.supplyAsync(() -> doCommitPurchase(req), worker);
    }

    @Override
    public CompletableFuture<Set<String>> listInFlightDummyOrderOriginKeysAsync(UUID ownerId) {
        Objects.requireNonNull(ownerId, "ownerId");
        return CompletableFuture.supplyAsync(
                () -> store.listInFlightDummyOrderOriginKeys(ownerId.toString(), TRAINING_DUMMY_STABLE_KEY),
                worker);
    }

    /** Phase E startup recovery (design §4.2-5). MANUAL_REVIEW rows are never claimed. */
    public CompletableFuture<Void> recoverPendingOnStartupAsync() {
        return CompletableFuture.runAsync(
                () -> {
                    ControlContext ctx = safeGet(controlContextSupplier);
                    if (ctx == null) {
                        logger.warning(
                                "equipment order recovery skipped: no active ControlContext (rows left untouched)");
                        return;
                    }
                    for (EquipmentOrderStore.OrderRow row :
                            store.listOrdersByStates(EquipmentOrderStore.RECOVERABLE_ORDER_STATES)) {
                        try {
                            recoverOne(row, ctx);
                        } catch (RuntimeException ex) {
                            logger.log(
                                    Level.WARNING,
                                    "equipment order recovery failed order=" + row.orderId(),
                                    ex);
                        }
                    }
                },
                worker);
    }

    // -------------------------------------------------------------------------------------------------
    // Phase A
    // -------------------------------------------------------------------------------------------------

    private EquipmentQuoteResult doCreateQuote(EquipmentQuoteRequest req) {
        long viewEpoch = req.viewEpoch();
        var snapshotOpt = registry.snapshot(req.providerId());
        if (snapshotOpt.isEmpty()) {
            return EquipmentQuoteResult.rejected(
                    EquipmentRejectReason.PURCHASES_DISABLED,
                    0L,
                    registry.catalogGeneration(req.providerId()),
                    registry.providerEpoch(req.providerId()),
                    viewEpoch);
        }
        TraderEquipmentRegistry.ProviderSnapshot snapshot = snapshotOpt.get();
        TraderEquipmentProvider.EquipmentOffer offer = snapshot.offersByStableKey().get(req.stableKey());
        if (offer == null) {
            return EquipmentQuoteResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH,
                    0L,
                    snapshot.catalogGeneration(),
                    snapshot.providerRegEpoch(),
                    viewEpoch);
        }
        long price = offer.priceMinor();
        if (!offer.instrumentOptionRequired() && !req.optionArg().isEmpty()) {
            return rejectedQuote(
                    EquipmentRejectReason.OPTION_ARG_MISMATCH, price, snapshot, viewEpoch);
        }
        if (price < 1L || price > MAX_EQUIPMENT_PRICE_MINOR || offer.bundleAmount() != 1 || offer.maxOrderQty() != 1) {
            return rejectedQuote(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, price, snapshot, viewEpoch);
        }
        OperationAuthorizationService auth = safeGet(authorizationSupplier);
        if (auth != null) {
            try {
                OptionalLong current = auth.currentConnectionEpoch(req.playerId());
                if (current.isPresent() && current.getAsLong() != req.connectionEpoch()) {
                    return rejectedQuote(
                            EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, price, snapshot, viewEpoch);
                }
            } catch (RuntimeException ignored) {
                // Epoch cross-check is best-effort when the auth service errors; Core re-verifies
                // at TX begin. Absence of the whole service is handled fail-closed at token issue.
            }
        }
        if (!checkUnlocked(req.playerId(), offer.traderId())) {
            return rejectedQuote(EquipmentRejectReason.TRADER_LOCKED, price, snapshot, viewEpoch);
        }
        TraderEquipmentProvider.EligibilityResult eligibility = checkEligibility(snapshot.provider(), req);
        if (eligibility != null && !eligibility.eligible()) {
            return rejectedQuote(
                    eligibility.rejectReasonOrNull() != null
                            ? eligibility.rejectReasonOrNull()
                            : EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT,
                    price,
                    snapshot,
                    viewEpoch);
        }
        boolean dummy = TRAINING_DUMMY_STABLE_KEY.equals(req.stableKey());
        boolean tv = isTvStableKey(req.stableKey());
        if (dummy) {
            Set<String> union = dummyUnionOrNull(req.playerId(), req.controlContext());
            if (union == null || union.size() + 1 > MAX_DUMMIES_PER_PLAYER) {
                return rejectedQuote(
                        EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT, price, snapshot, viewEpoch);
            }
        }

        String reservedOrderId = UUID.randomUUID().toString();
        // TV shares the dummy's order-bound origin (placement token derivation), but unlike the
        // dummy it has no purchase-time ownership-union cap: the 3-TV limit applies at placement.
        String originId = (dummy || tv) ? "order:" + reservedOrderId : "";
        byte[] unitBytes;
        try {
            unitBytes =
                    snapshot
                            .provider()
                            .buildUnitItemBytes(
                                    new TraderEquipmentProvider.BuildUnitItemRequest(
                                            req.stableKey(), req.optionArg(), originId));
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "equipment unit item build failed sku=" + req.stableKey(), ex);
            return rejectedQuote(
                    EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED, price, snapshot, viewEpoch);
        }
        if (unitBytes == null || unitBytes.length < 1 || unitBytes.length > 24_576) {
            return rejectedQuote(
                    EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED, price, snapshot, viewEpoch);
        }
        MailboxItemPayloadVerifier verifier = safeGet(verifierSupplier);
        if (verifier == null) {
            return rejectedQuote(
                    EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED, price, snapshot, viewEpoch);
        }
        VerifiedItemPayload verified;
        try {
            verified =
                    verifier.verifyItem(
                            new MailboxItemPayloadVerifier.ItemVerifyRequest(
                                    req.stableKey(), req.optionArg(), originId, unitBytes));
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "equipment item verification failed sku=" + req.stableKey(), ex);
            return rejectedQuote(
                    EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED, price, snapshot, viewEpoch);
        }
        if (verified == null
                || !req.stableKey().equals(verified.equipmentKey())
                || !req.optionArg().equals(verified.optionArg())) {
            return rejectedQuote(
                    EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED, price, snapshot, viewEpoch);
        }

        long now = System.currentTimeMillis();
        long expiresAt = now + QUOTE_TTL_MS;
        String quoteId = UUID.randomUUID().toString();
        EquipmentOrderStore.QuoteRow row =
                new EquipmentOrderStore.QuoteRow(
                        quoteId,
                        req.playerId().toString(),
                        req.connectionEpoch(),
                        offer.traderId(),
                        req.providerId(),
                        snapshot.providerRegEpoch(),
                        snapshot.catalogGeneration(),
                        viewEpoch,
                        req.stableKey(),
                        req.optionArg(),
                        price,
                        1,
                        1,
                        price,
                        reservedOrderId,
                        verified.canonicalPayloadJson(),
                        verified.payloadSha256(),
                        verified.serverDataVersion(),
                        now,
                        expiresAt,
                        false,
                        null,
                        verified.itemSeal());
        try {
            store.insertQuote(row);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "equipment quote persist failed quote=" + quoteId, ex);
            return rejectedQuote(
                    EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED, price, snapshot, viewEpoch);
        }
        return EquipmentQuoteResult.ok(
                quoteId,
                price,
                snapshot.catalogGeneration(),
                snapshot.providerRegEpoch(),
                viewEpoch,
                Instant.ofEpochMilli(expiresAt).toString());
    }

    private static EquipmentQuoteResult rejectedQuote(
            EquipmentRejectReason reason,
            long price,
            TraderEquipmentRegistry.ProviderSnapshot snapshot,
            long viewEpoch) {
        return EquipmentQuoteResult.rejected(
                reason, price, snapshot.catalogGeneration(), snapshot.providerRegEpoch(), viewEpoch);
    }

    // -------------------------------------------------------------------------------------------------
    // Phase B–D
    // -------------------------------------------------------------------------------------------------

    private EquipmentPurchaseResult doCommitPurchase(EquipmentPurchaseRequest req) {
        String playerUuid = req.playerId().toString();
        // Existing-order inquiry precedes expiry/viewEpoch/provider re-resolution (design §4.2-2).
        Optional<EquipmentOrderStore.OrderRow> existing = store.findOrderByQuoteId(req.quoteId());
        if (existing.isEmpty()) {
            existing = store.findOrderByPlayerAndClientRequest(playerUuid, req.orderOpId());
        }
        if (existing.isPresent()) {
            EquipmentOrderStore.OrderRow row = existing.get();
            boolean matches =
                    row.quoteId().equals(req.quoteId())
                            && row.clientRequestId().equals(req.orderOpId())
                            && row.playerUuid().equals(playerUuid)
                            && row.optionArg().equals(req.optionArg())
                            && row.totalPriceMinor() == req.expectedPriceMinor()
                            && row.catalogGeneration() == req.catalogGeneration()
                            && row.viewEpoch() == req.viewEpoch();
            if (!matches) {
                return EquipmentPurchaseResult.rejected(
                        EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "EXISTING_ORDER_CONFLICT");
            }
            return resultFromExistingOrder(row);
        }

        EquipmentOrderStore.QuoteRow quote;
        try {
            Optional<EquipmentOrderStore.QuoteRow> found = store.findQuote(req.quoteId());
            if (found.isEmpty()) {
                return EquipmentPurchaseResult.rejected(
                        EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED, "QUOTE_REQUIRED_OR_EXPIRED");
            }
            quote = found.get();
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "equipment quote lookup failed quote=" + req.quoteId(), ex);
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED, "QUOTE_REQUIRED_OR_EXPIRED");
        }
        if (!quote.playerUuid().equals(playerUuid)) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, "QUOTE_PLAYER_MISMATCH");
        }
        // A non-terminal order for the same player+SKU+option (MANUAL_REVIEW included) blocks a
        // new order even under a different client request id; the existing row stays untouched.
        if (store.findInFlightOrder(playerUuid, quote.skuKey(), quote.optionArg()).isPresent()) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "EXISTING_ORDER_CONFLICT");
        }
        long now = System.currentTimeMillis();
        if (!quote.isUsableAt(now)) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED,
                    quote.isExpiredAt(now) ? "QUOTE_EXPIRED" : "QUOTE_REQUIRED_OR_EXPIRED");
        }
        if (quote.connectionEpoch() != req.connectionEpoch()) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, "CONNECTION_EPOCH_MISMATCH");
        }
        if (quote.viewEpoch() != req.viewEpoch()) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, "VIEW_EPOCH_MISMATCH");
        }
        if (quote.catalogGeneration() != req.catalogGeneration()) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, "CATALOG_GENERATION_MISMATCH");
        }
        if (quote.totalPriceMinor() != req.expectedPriceMinor()) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, "PRICE_MISMATCH");
        }
        if (!quote.optionArg().equals(req.optionArg())) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.OPTION_ARG_MISMATCH, "OPTION_ARG_MISMATCH");
        }
        Optional<TraderEquipmentRegistry.ProviderSnapshot> snapshotOpt =
                registry.snapshot(quote.providerId());
        if (snapshotOpt.isEmpty()) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.PURCHASES_DISABLED, "PROVIDER_INACTIVE");
        }
        TraderEquipmentRegistry.ProviderSnapshot snapshot = snapshotOpt.get();
        TraderEquipmentProvider.EquipmentOffer offer = snapshot.offersByStableKey().get(quote.skuKey());
        if (offer == null
                || offer.priceMinor() != quote.totalPriceMinor()
                || snapshot.providerRegEpoch() != quote.providerRegEpoch()
                || snapshot.catalogGeneration() != quote.catalogGeneration()) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, "PRICE_OR_GENERATION_MISMATCH");
        }

        // Phase B: consume quote + insert fixed-contract order atomically.
        String orderId = quote.reservedOrderId();
        ExpectedOperationContract contract =
                ExpectedOperationContract.equipmentSinkEntitlement(
                        "eq-ord-" + orderId,
                        playerUuid,
                        currencyId,
                        quote.totalPriceMinor(),
                        ENTITLEMENT_TYPE_ITEM,
                        quote.canonicalPayloadJson(),
                        quote.payloadSha256(),
                        quote.skuKey(),
                        quote.optionArg(),
                        orderId,
                        quote.quoteId());
        EquipmentOrderStore.OrderRow row =
                new EquipmentOrderStore.OrderRow(
                        orderId,
                        quote.quoteId(),
                        req.orderOpId(),
                        playerUuid,
                        quote.traderId(),
                        quote.providerId(),
                        quote.providerRegEpoch(),
                        quote.catalogGeneration(),
                        quote.viewEpoch(),
                        quote.skuKey(),
                        quote.optionArg(),
                        1,
                        1,
                        quote.totalPriceMinor(),
                        contract.idempotencyKey(),
                        quote.canonicalPayloadJson(),
                        quote.payloadSha256(),
                        contract.expectedPayloadHash(),
                        contract.expectedAbortHash(),
                        "SUBMITTING_PREFLIGHT",
                        ownerEpoch,
                        null,
                        null,
                        null,
                        now,
                        now);
        try {
            store.insertOrderWithQuoteConsumption(row, now);
        } catch (RuntimeException ex) {
            Optional<EquipmentOrderStore.OrderRow> raced = store.findOrderByQuoteId(quote.quoteId());
            if (raced.isPresent()) {
                return resultFromExistingOrder(raced.get());
            }
            logger.log(Level.WARNING, "equipment order insert failed order=" + orderId, ex);
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "EXISTING_ORDER_CONFLICT");
        }

        // Phase C: same-contract re-verification before any Core submission.
        EquipmentRejectReason phaseCFail = phaseCRecheck(req, quote, snapshot.provider(), orderId);
        if (phaseCFail != null) {
            return abortAndMap(row, phaseCFail, req.controlContext());
        }
        // Gate-3 P1-5: replay the exact verifier-minted payload (with its HMAC seal persisted at
        // quote time) to Core. A quote without a seal can never be submitted — fence it instead.
        VerifiedItemPayload verified;
        try {
            verified = verifiedFromQuote(quote);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "verified item seal missing for order=" + orderId, ex);
            return abortAndMap(
                    row, EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED, req.controlContext());
        }
        AuthorizedOperationToken token;
        try {
            token =
                    issueToken(
                            OperationAuthScope.CHARGE_NEW_PURCHASE,
                            contract,
                            quote.providerId(),
                            quote.providerRegEpoch(),
                            req.controlContext(),
                            CHARGE_TOKEN_TTL_MS);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "CHARGE_NEW_PURCHASE issuance failed order=" + orderId, ex);
            token = null;
        }
        if (token == null) {
            return abortAndMap(row, EquipmentRejectReason.PURCHASES_DISABLED, req.controlContext());
        }

        // Phase D: durable CORE_IN_FLIGHT first; the order never rolls back to pending afterwards.
        boolean claimed =
                store.transitionOrderState(
                        orderId,
                        ownerEpoch,
                        List.of("SUBMITTING_PREFLIGHT"),
                        "CORE_IN_FLIGHT",
                        null,
                        null,
                        null,
                        System.currentTimeMillis());
        if (!claimed) {
            return store
                    .findOrderById(orderId)
                    .map(this::resultFromExistingOrder)
                    .orElseGet(
                            () ->
                                    EquipmentPurchaseResult.rejected(
                                            EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING"));
        }
        OperationService operations = safeGet(operationSupplier);
        if (operations == null) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING");
        }
        OperationService.OperationExecutionResult exec;
        try {
            exec =
                    operations
                            .executeSinkEntitlementAsync(
                                    new OperationService.SinkEntitlementRequest(
                                            contract, verified, token, req.controlContext()))
                            .get(30, TimeUnit.SECONDS);
        } catch (Exception ex) {
            logger.log(Level.WARNING, "Core sink entitlement submission unresolved order=" + orderId, ex);
            transitionQuietly(orderId, "CORE_IN_FLIGHT", "RECONCILING", null, null, "RECONCILING");
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING");
        }
        if (exec == null) {
            transitionQuietly(orderId, "CORE_IN_FLIGHT", "RECONCILING", null, null, "RECONCILING");
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING");
        }
        return switch (exec.status()) {
            case COMMITTED_VERIFIED -> {
                transitionQuietly(
                        orderId,
                        "CORE_IN_FLIGHT",
                        "COMPLETED",
                        exec.operationIdOrNull(),
                        exec.entitlementIdOrNull(),
                        null);
                yield completedResult(orderId, exec.operationIdOrNull(), exec.entitlementIdOrNull());
            }
            case INSUFFICIENT_FUNDS_FENCED -> {
                transitionQuietly(
                        orderId,
                        "CORE_IN_FLIGHT",
                        "REJECTED_FENCED",
                        exec.operationIdOrNull(),
                        null,
                        EquipmentRejectReason.INSUFFICIENT_FUNDS.name());
                yield EquipmentPurchaseResult.rejected(
                        EquipmentRejectReason.INSUFFICIENT_FUNDS, "INSUFFICIENT_FUNDS_FENCED");
            }
            case ABORTED_FENCED -> {
                transitionQuietly(
                        orderId,
                        "CORE_IN_FLIGHT",
                        "REJECTED_FENCED",
                        exec.operationIdOrNull(),
                        null,
                        EquipmentRejectReason.PURCHASES_DISABLED.name());
                yield EquipmentPurchaseResult.rejected(
                        EquipmentRejectReason.PURCHASES_DISABLED, "ABORTED_FENCED");
            }
            case STOPPED_OR_STALE_BEFORE_TX ->
                    abortAndMap(
                            withState(row, "CORE_IN_FLIGHT"),
                            EquipmentRejectReason.PURCHASES_DISABLED,
                            req.controlContext());
            case CONTRADICTORY_OR_CORRUPT, IDEMPOTENCY_CONFLICT -> {
                transitionQuietly(
                        orderId, "CORE_IN_FLIGHT", "MANUAL_REVIEW", exec.operationIdOrNull(), null,
                        "CONTRADICTORY_OR_CORRUPT");
                yield EquipmentPurchaseResult.rejected(
                        EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "MANUAL_REVIEW");
            }
            default -> {
                transitionQuietly(orderId, "CORE_IN_FLIGHT", "RECONCILING", null, null, "RECONCILING");
                yield EquipmentPurchaseResult.rejected(
                        EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING");
            }
        };
    }

    private EquipmentRejectReason phaseCRecheck(
            EquipmentPurchaseRequest req,
            EquipmentOrderStore.QuoteRow quote,
            TraderEquipmentProvider provider,
            String orderId) {
        if (!checkUnlocked(req.playerId(), quote.traderId())) {
            return EquipmentRejectReason.TRADER_LOCKED;
        }
        TraderEquipmentProvider.EligibilityResult eligibility = checkEligibility(provider, req, quote);
        if (eligibility != null && !eligibility.eligible()) {
            return eligibility.rejectReasonOrNull() != null
                    ? eligibility.rejectReasonOrNull()
                    : EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT;
        }
        if (TRAINING_DUMMY_STABLE_KEY.equals(quote.skuKey())) {
            Set<String> union = dummyUnionOrNull(req.playerId(), req.controlContext());
            if (union == null) {
                return EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT;
            }
            Set<String> withOrder = new HashSet<>(union);
            withOrder.add("order:" + orderId);
            if (withOrder.size() > MAX_DUMMIES_PER_PLAYER) {
                return EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT;
            }
        }
        if (inventorySpaceChecker == null) {
            return EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT;
        }
        boolean hasSpace;
        try {
            hasSpace = inventorySpaceChecker.hasSpace(req.playerId());
        } catch (RuntimeException ex) {
            hasSpace = false;
        }
        if (!hasSpace) {
            return EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT;
        }
        OperationAuthorizationService auth = safeGet(authorizationSupplier);
        if (auth != null) {
            try {
                OptionalLong current = auth.currentConnectionEpoch(req.playerId());
                if (current.isPresent() && current.getAsLong() != req.connectionEpoch()) {
                    return EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH;
                }
            } catch (RuntimeException ignored) {
                // Core re-verifies at TX begin.
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------------------------------
    // Abort tombstone mapping (Phase C failure / STOPPED_OR_STALE / Phase E ABSENT)
    // -------------------------------------------------------------------------------------------------

    private EquipmentPurchaseResult abortAndMap(
            EquipmentOrderStore.OrderRow row,
            EquipmentRejectReason failReason,
            ControlContext ctx) {
        ExpectedOperationContract contract = contractFromOrderRow(row);
        OperationService operations = safeGet(operationSupplier);
        AuthorizedOperationToken token = null;
        if (operations != null) {
            try {
                token =
                        issueToken(
                                OperationAuthScope.ABORT_EXISTING_CONTRACT,
                                contract,
                                row.providerId(),
                                row.providerRegEpoch(),
                                ctx,
                                ABORT_TOKEN_TTL_MS);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "ABORT token issuance failed order=" + row.orderId(), ex);
            }
        }
        if (operations == null || token == null) {
            transitionQuietly(row.orderId(), "ANY_ABORTABLE", "RECONCILING", null, null, "RECONCILING");
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING");
        }
        OperationService.OperationExecutionResult exec;
        try {
            exec =
                    operations
                            .abortUncommittedOperationAsync(
                                    new OperationService.AbortOperationRequest(contract, token, ctx))
                            .get(30, TimeUnit.SECONDS);
        } catch (Exception ex) {
            transitionQuietly(row.orderId(), "ANY_ABORTABLE", "RECONCILING", null, null, "RECONCILING");
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING");
        }
        if (exec == null) {
            transitionQuietly(row.orderId(), "ANY_ABORTABLE", "RECONCILING", null, null, "RECONCILING");
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING");
        }
        return switch (exec.status()) {
            case ABORTED_FENCED -> {
                transitionQuietly(
                        row.orderId(),
                        "ANY_ABORTABLE",
                        "REJECTED_FENCED",
                        exec.operationIdOrNull(),
                        null,
                        failReason.name());
                yield EquipmentPurchaseResult.rejected(failReason, "REJECTED_FENCED");
            }
            case INSUFFICIENT_FUNDS_FENCED -> {
                transitionQuietly(
                        row.orderId(),
                        "ANY_ABORTABLE",
                        "REJECTED_FENCED",
                        exec.operationIdOrNull(),
                        null,
                        EquipmentRejectReason.INSUFFICIENT_FUNDS.name());
                yield EquipmentPurchaseResult.rejected(
                        EquipmentRejectReason.INSUFFICIENT_FUNDS, "INSUFFICIENT_FUNDS_FENCED");
            }
            case COMMITTED_VERIFIED -> {
                transitionQuietly(
                        row.orderId(),
                        "ANY_ABORTABLE",
                        "COMPLETED",
                        exec.operationIdOrNull(),
                        exec.entitlementIdOrNull(),
                        null);
                yield completedResult(row.orderId(), exec.operationIdOrNull(), exec.entitlementIdOrNull());
            }
            case CONTRADICTORY_OR_CORRUPT, IDEMPOTENCY_CONFLICT -> {
                transitionQuietly(
                        row.orderId(),
                        "ANY_ABORTABLE",
                        "MANUAL_REVIEW",
                        exec.operationIdOrNull(),
                        null,
                        "CONTRADICTORY_OR_CORRUPT");
                yield EquipmentPurchaseResult.rejected(
                        EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "MANUAL_REVIEW");
            }
            default -> {
                transitionQuietly(row.orderId(), "ANY_ABORTABLE", "RECONCILING", null, null, "RECONCILING");
                yield EquipmentPurchaseResult.rejected(
                        EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING");
            }
        };
    }

    // -------------------------------------------------------------------------------------------------
    // Phase E recovery
    // -------------------------------------------------------------------------------------------------

    private void recoverOne(EquipmentOrderStore.OrderRow row, ControlContext ctx) {
        if (!store.claimOrderForRecovery(
                row.orderId(), row.ownerEpoch(), ownerEpoch, System.currentTimeMillis())) {
            return;
        }
        Optional<EquipmentOrderStore.OrderRow> claimedOpt = store.findOrderById(row.orderId());
        if (claimedOpt.isEmpty()) {
            return;
        }
        EquipmentOrderStore.OrderRow claimed = claimedOpt.get();
        OperationService operations = safeGet(operationSupplier);
        if (operations == null) {
            return;
        }
        OperationInspectionResult inspection;
        try {
            inspection =
                    operations
                            .inspectOperationByIdempotencyKeyAsync(
                                    new OperationService.OperationInspectionRequest(
                                            contractFromOrderRow(claimed), ctx))
                            .get(30, TimeUnit.SECONDS);
        } catch (Exception ex) {
            logger.log(
                    Level.WARNING,
                    "equipment recovery inspection unresolved order=" + claimed.orderId(),
                    ex);
            return;
        }
        if (inspection == null) {
            return;
        }
        switch (inspection.ledgerStatus()) {
            case COMMITTED_VERIFIED ->
                    transitionQuietly(
                            claimed.orderId(),
                            "RECONCILING",
                            "COMPLETED",
                            inspection.operationIdOrNull(),
                            inspection.entitlementIdOrNull(),
                            null);
            case ABORTED_FENCED ->
                    transitionQuietly(
                            claimed.orderId(),
                            "RECONCILING",
                            "REJECTED_FENCED",
                            inspection.operationIdOrNull(),
                            null,
                            EquipmentRejectReason.PURCHASES_DISABLED.name());
            case ABSENT_STILL_POSSIBLE ->
                    abortAndMap(claimed, EquipmentRejectReason.PURCHASES_DISABLED, ctx);
            case CONTRADICTORY_OR_CORRUPT ->
                    transitionQuietly(
                            claimed.orderId(),
                            "RECONCILING",
                            "MANUAL_REVIEW",
                            inspection.operationIdOrNull(),
                            null,
                            "CONTRADICTORY_OR_CORRUPT");
            case LOOKUP_UNAVAILABLE -> {
                // Hold in RECONCILING for a later recovery pass; never guessed absent.
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------------------------------

    private EquipmentPurchaseResult resultFromExistingOrder(EquipmentOrderStore.OrderRow row) {
        return switch (row.state()) {
            case "COMPLETED" ->
                    completedResult(row.orderId(), row.coreOperationIdOrNull(), row.entitlementIdOrNull());
            case "REJECTED_FENCED" -> EquipmentPurchaseResult.rejected(
                    reasonFromCode(row.reasonCodeOrNull()), "REJECTED_FENCED");
            case "MANUAL_REVIEW" -> EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "MANUAL_REVIEW");
            default -> EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING");
        };
    }

    private static EquipmentPurchaseResult completedResult(
            String orderId, String coreOperationId, String entitlementId) {
        if (coreOperationId == null || entitlementId == null) {
            return EquipmentPurchaseResult.rejected(
                    EquipmentRejectReason.EXISTING_ORDER_CONFLICT, "RECONCILING");
        }
        return EquipmentPurchaseResult.ok(orderId, coreOperationId, entitlementId, "COMPLETED");
    }

    private static EquipmentRejectReason reasonFromCode(String code) {
        if (code != null) {
            try {
                return EquipmentRejectReason.valueOf(code);
            } catch (IllegalArgumentException ignored) {
                // fall through
            }
        }
        return EquipmentRejectReason.EXISTING_ORDER_CONFLICT;
    }

    private void transitionQuietly(
            String orderId,
            String fromState,
            String toState,
            String coreOperationId,
            String entitlementId,
            String reasonCode) {
        List<String> expected =
                "ANY_ABORTABLE".equals(fromState) ? ABORTABLE_FROM_STATES : List.of(fromState);
        try {
            store.transitionOrderState(
                    orderId,
                    ownerEpoch,
                    expected,
                    toState,
                    coreOperationId,
                    entitlementId,
                    reasonCode,
                    System.currentTimeMillis());
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "equipment order transition failed order=" + orderId, ex);
        }
    }

    private static EquipmentOrderStore.OrderRow withState(EquipmentOrderStore.OrderRow row, String state) {
        return new EquipmentOrderStore.OrderRow(
                row.orderId(),
                row.quoteId(),
                row.clientRequestId(),
                row.playerUuid(),
                row.traderId(),
                row.providerId(),
                row.providerRegEpoch(),
                row.catalogGeneration(),
                row.viewEpoch(),
                row.skuKey(),
                row.optionArg(),
                row.quantity(),
                row.bundleAmount(),
                row.totalPriceMinor(),
                row.coreIdempotencyKey(),
                row.canonicalPayloadJson(),
                row.payloadSha256(),
                row.expectedCorePayloadHash(),
                row.expectedCoreAbortHash(),
                state,
                row.ownerEpoch(),
                row.coreOperationIdOrNull(),
                row.entitlementIdOrNull(),
                row.reasonCodeOrNull(),
                row.createdAtMs(),
                row.updatedAtMs());
    }

    private ExpectedOperationContract contractFromOrderRow(EquipmentOrderStore.OrderRow row) {
        return ExpectedOperationContract.equipmentSinkEntitlement(
                row.coreIdempotencyKey(),
                row.playerUuid(),
                currencyId,
                row.totalPriceMinor(),
                ENTITLEMENT_TYPE_ITEM,
                row.canonicalPayloadJson(),
                row.payloadSha256(),
                row.skuKey(),
                row.optionArg(),
                row.orderId(),
                row.quoteId());
    }

    private static VerifiedItemPayload verifiedFromQuote(EquipmentOrderStore.QuoteRow quote) {
        // Gate-3 P1-5: Core re-verifies the HMAC item seal at TX begin (computeItemSeal formula).
        // Only the exact payload minted by MailboxItemPayloadVerifier at Phase A — persisted here
        // at quote issuance — may be replayed. A missing/blank seal fails closed.
        String seal = quote.itemSealOrNull();
        if (seal == null || seal.isBlank()) {
            throw new IllegalStateException(
                    "verified item seal missing for quote=" + quote.quoteId());
        }
        return VerifiedItemPayload.of(
                quote.serverDataVersion(),
                quote.skuKey(),
                quote.optionArg(),
                quote.canonicalPayloadJson(),
                quote.payloadSha256(),
                seal);
    }

    private TraderEquipmentProvider.EligibilityResult checkEligibility(
            TraderEquipmentProvider provider, EquipmentQuoteRequest req) {
        try {
            return provider.checkEligibility(
                    new TraderEquipmentProvider.EligibilityRequest(
                            req.playerId(),
                            req.providerId(),
                            req.stableKey(),
                            req.optionArg(),
                            req.surfaceId()));
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "provider eligibility check failed sku=" + req.stableKey(), ex);
            return TraderEquipmentProvider.EligibilityResult.rejected(
                    EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT, "eligibility check failed");
        }
    }

    private TraderEquipmentProvider.EligibilityResult checkEligibility(
            TraderEquipmentProvider provider, EquipmentPurchaseRequest req, EquipmentOrderStore.QuoteRow quote) {
        try {
            return provider.checkEligibility(
                    new TraderEquipmentProvider.EligibilityRequest(
                            req.playerId(),
                            quote.providerId(),
                            quote.skuKey(),
                            quote.optionArg(),
                            req.surfaceId()));
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "provider eligibility recheck failed sku=" + quote.skuKey(), ex);
            return TraderEquipmentProvider.EligibilityResult.rejected(
                    EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT, "eligibility check failed");
        }
    }

    private boolean checkUnlocked(UUID playerId, String traderId) {
        TraderStateService state = safeGet(stateSupplier);
        if (state == null) {
            return allowAbsentTraderServiceCompat;
        }
        try {
            CompletableFuture<Boolean> future =
                    state.isUnlockedAsync(new PlayerId(playerId.toString()), traderId);
            if (future == null) {
                return allowAbsentTraderServiceCompat;
            }
            Boolean unlocked = future.get(15, TimeUnit.SECONDS);
            return Boolean.TRUE.equals(unlocked);
        } catch (UnsupportedOperationException ex) {
            return allowAbsentTraderServiceCompat;
        } catch (Exception ex) {
            logger.log(Level.WARNING, "unlock check failed trader=" + traderId, ex);
            return false;
        }
    }

    /**
     * Training-dummy ownership union, 案 A (design §2.1): placed ledger + live inventory tree +
     * AVAILABLE Core mail + non-terminal orders. Any unavailable source or a decode failure
     * returns {@code null} (fail closed — never treated as "within limit").
     */
    private Set<String> dummyUnionOrNull(UUID playerId, ControlContext ctx) {
        Set<String> union = new LinkedHashSet<>();
        TrainingDummyLedgerService ledger = safeGet(dummyLedgerSupplier);
        if (ledger == null) {
            return null;
        }
        try {
            TrainingDummyLedgerService.PlacedDummySnapshot placed =
                    ledger.inspectPlacedDummyOriginsAsync(playerId).get(15, TimeUnit.SECONDS);
            if (placed == null || !placed.backfillComplete() || placed.hasPendingTransition()) {
                return null;
            }
            union.addAll(placed.activeOriginKeys());
        } catch (Exception ex) {
            logger.log(Level.WARNING, "placed dummy ledger inspection failed player=" + playerId, ex);
            return null;
        }
        if (inventoryScanner == null) {
            return null;
        }
        try {
            Set<String> scanned = inventoryScanner.scanDummyOrigins(playerId);
            if (scanned == null) {
                return null;
            }
            union.addAll(scanned);
        } catch (Exception ex) {
            logger.log(Level.WARNING, "inventory dummy scan failed player=" + playerId, ex);
            return null;
        }
        MailboxItemPayloadVerifier verifier = safeGet(verifierSupplier);
        if (verifier == null) {
            return null;
        }
        try {
            MailboxItemPayloadVerifier.AvailableDummyOriginsResult mailResult =
                    verifier
                            .inspectAvailableDummyOriginsAsync(
                                    new PlayerId(playerId.toString()), ctx)
                            .get(15, TimeUnit.SECONDS);
            if (mailResult == null || mailResult.decodeFailed()) {
                return null;
            }
            union.addAll(mailResult.activeOriginKeys());
        } catch (Exception ex) {
            logger.log(Level.WARNING, "AVAILABLE dummy mail inspection failed player=" + playerId, ex);
            return null;
        }
        try {
            union.addAll(
                    store.listInFlightDummyOrderOriginKeys(
                            playerId.toString(), TRAINING_DUMMY_STABLE_KEY));
        } catch (RuntimeException ex) {
            return null;
        }
        return Set.copyOf(union);
    }

    /**
     * Mints an operation token bound to the Core-owned epochs sampled through the dedicated
     * getters ({@code currentCoreControlEpoch} / {@code currentProviderEpoch}, Gate-3 correction
     * A). No dummy-issuance probing: the sampled pair is exactly what Core re-verifies at TX
     * begin, and a mismatch surfaces as an issuance failure that fences the order.
     */
    private AuthorizedOperationToken issueToken(
            OperationAuthScope scope,
            ExpectedOperationContract contract,
            String providerIdOrNull,
            long providerEpoch,
            ControlContext ctx,
            long ttlMillis) {
        OperationAuthorizationService auth = safeGet(authorizationSupplier);
        PrincipalHandle principal = safeGet(principalSupplier);
        if (auth == null || principal == null) {
            throw new IllegalStateException("OperationAuthorizationService/principal unavailable");
        }
        long coreEpoch = auth.currentCoreControlEpoch();
        long provEpoch =
                providerIdOrNull == null ? providerEpoch : auth.currentProviderEpoch(providerIdOrNull);
        return auth.issueAuthorizedOperationToken(
                principal, scope, contract, providerIdOrNull, provEpoch, coreEpoch, ttlMillis);
    }

    private static <T> T safeGet(Supplier<T> supplier) {
        if (supplier == null) {
            return null;
        }
        try {
            return supplier.get();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Production inventory scanning (Bukkit-backed; unit tests inject fakes instead)
    // -------------------------------------------------------------------------------------------------

    /**
     * Recursive dummy-origin collection over storage, offhand, cursor, ender chest, and nested
     * container contents (shulker boxes, bundles). Legacy dummies without an origin id fall back
     * to {@code "legacy-item:<path>:<fingerprint>"}.
     */
    public static Set<String> scanPlayerInventoryDummyOrigins(Player player) {
        if (player == null) {
            return null;
        }
        List<ItemStack> roots = new ArrayList<>();
        ItemStack[] storage = player.getInventory().getStorageContents();
        if (storage != null) {
            for (ItemStack stack : storage) {
                roots.add(stack);
            }
        }
        roots.add(player.getInventory().getItemInOffHand());
        try {
            roots.add(player.getItemOnCursor());
        } catch (RuntimeException ignored) {
            // Cursor access is best-effort on some server builds.
        }
        if (player.getEnderChest() != null) {
            ItemStack[] ender = player.getEnderChest().getContents();
            if (ender != null) {
                for (ItemStack stack : ender) {
                    roots.add(stack);
                }
            }
        }
        return collectDummyOriginsRecursive(
                roots,
                EquipmentOrderCoordinator::dummyOriginOfStack,
                EquipmentOrderCoordinator::nestedStacksOf);
    }

    /** Generic recursive collector; {@code originExtractor} returns {@code null} for non-dummies. */
    public static <T> Set<String> collectDummyOriginsRecursive(
            Iterable<T> roots,
            BiFunction<T, String, String> originExtractor,
            Function<T, List<T>> childrenExtractor) {
        Set<String> out = new LinkedHashSet<>();
        if (roots == null) {
            return out;
        }
        record Node<T>(T value, String path, int depth) {}
        Deque<Node<T>> queue = new ArrayDeque<>();
        int rootIndex = 0;
        for (T root : roots) {
            queue.add(new Node<>(root, "root:" + (rootIndex++), 0));
        }
        int visited = 0;
        while (!queue.isEmpty() && visited < 4096) {
            Node<T> node = queue.poll();
            visited++;
            if (node.value() == null) {
                continue;
            }
            String origin = null;
            try {
                origin = originExtractor.apply(node.value(), node.path());
            } catch (RuntimeException ignored) {
                origin = null;
            }
            if (origin != null && !origin.isBlank()) {
                out.add(origin);
            }
            if (node.depth() >= 8 || childrenExtractor == null) {
                continue;
            }
            List<T> children;
            try {
                children = childrenExtractor.apply(node.value());
            } catch (RuntimeException ignored) {
                children = null;
            }
            if (children == null) {
                continue;
            }
            int i = 0;
            for (T child : children) {
                queue.add(new Node<>(child, node.path() + "/" + (i++), node.depth() + 1));
            }
        }
        return Set.copyOf(out);
    }

    private static String dummyOriginOfStack(ItemStack stack, String path) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        Byte marker = meta.getPersistentDataContainer().get(KEY_DUMMY_ITEM, PersistentDataType.BYTE);
        if (marker == null || marker != (byte) 1) {
            return null;
        }
        String origin =
                meta.getPersistentDataContainer().get(KEY_DUMMY_ORIGIN, PersistentDataType.STRING);
        if (origin != null && !origin.isBlank()) {
            return origin;
        }
        String fingerprint;
        try {
            fingerprint =
                    Sha256.hexOfUtf8(
                            stack.getType().getKey()
                                    + "|"
                                    + stack.getAmount()
                                    + "|"
                                    + Base64.getEncoder().encodeToString(stack.serializeAsBytes()));
        } catch (RuntimeException ex) {
            fingerprint = Sha256.hexOfUtf8(stack.getType().getKey() + "|" + stack.getAmount());
        }
        return "legacy-item:" + path + ":" + fingerprint;
    }

    @SuppressWarnings("unchecked")
    private static List<ItemStack> nestedStacksOf(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return List.of();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof BundleMeta bundle) {
            return new ArrayList<>(bundle.getItems());
        }
        if (meta instanceof BlockStateMeta blockStateMeta
                && blockStateMeta.getBlockState() instanceof Container container) {
            List<ItemStack> out = new ArrayList<>();
            ItemStack[] contents = container.getInventory().getContents();
            if (contents != null) {
                for (ItemStack child : contents) {
                    out.add(child);
                }
            }
            return out;
        }
        return List.of();
    }

    /** Conservative pre-purchase space check used by production wiring. */
    public static boolean playerHasInventorySpace(Player player) {
        if (player == null) {
            return false;
        }
        ItemStack[] storage = player.getInventory().getStorageContents();
        if (storage == null) {
            return false;
        }
        for (ItemStack stack : storage) {
            if (stack == null || stack.getType().isAir()) {
                return true;
            }
        }
        return false;
    }
}
