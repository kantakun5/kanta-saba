package dev.fugu.tv.purchase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class TvTraderPurchaseBridgeTest {

    static final UUID PLAYER = UUID.fromString("44444444-4444-4444-4444-444444444444");
    static final String SMALL = "fugu_tv:tv_small_1x1";
    static final String WIDE = "fugu_tv:tv_wide_3x2";
    static final String THEATER = "fugu_tv:tv_theater_4x3";
    static final ControlContext CTX = new ControlContext(new DeploymentId("dep-test"), 3L);
    static final String QUOTE_SECRET = "quote-secret-123";
    static final String ORDER_SECRET = "order-secret-999";

    static final class FakeEquipment implements TraderEquipmentService {
        final List<TraderEquipmentService.EquipmentQuoteRequest> quoteRequests = new CopyOnWriteArrayList<>();
        final List<TraderEquipmentService.EquipmentPurchaseRequest> purchaseRequests = new CopyOnWriteArrayList<>();
        TraderEquipmentService.EquipmentQuoteResult quoteOverride;
        TraderEquipmentService.EquipmentPurchaseResult purchaseOverride;
        RuntimeException quoteThrow;
        RuntimeException purchaseThrow;
        boolean quoteExceptional;
        boolean purchaseExceptional;
        String purchaseOutcome = "COMPLETED";
        long catalogGeneration = 42L;
        boolean manualQuotes;
        final List<CompletableFuture<TraderEquipmentService.EquipmentQuoteResult>> pendingQuotes =
                new CopyOnWriteArrayList<>();

        @Override
        public CompletableFuture<TraderEquipmentService.EquipmentQuoteResult> createEquipmentQuoteAsync(
                TraderEquipmentService.EquipmentQuoteRequest req) {
            quoteRequests.add(req);
            if (manualQuotes) {
                var pending = new CompletableFuture<TraderEquipmentService.EquipmentQuoteResult>();
                pendingQuotes.add(pending);
                return pending;
            }
            if (quoteThrow != null) {
                throw quoteThrow;
            }
            if (quoteExceptional) {
                return CompletableFuture.failedFuture(new IllegalStateException("boom-secret"));
            }
            if (quoteOverride != null) {
                return CompletableFuture.completedFuture(quoteOverride);
            }
            long price = switch (req.stableKey()) {
                case "EQ:fugu-tv:tv_wide_3x2" -> 1_500_000L;
                case "EQ:fugu-tv:tv_theater_4x3" -> 3_000_000L;
                default -> 500_000L;
            };
            return CompletableFuture.completedFuture(TraderEquipmentService.EquipmentQuoteResult.ok(
                    QUOTE_SECRET, price, catalogGeneration, 7L, req.viewEpoch(), "2099-01-01T00:00:00Z"));
        }

        @Override
        public CompletableFuture<TraderEquipmentService.EquipmentPurchaseResult> commitEquipmentPurchaseAsync(
                TraderEquipmentService.EquipmentPurchaseRequest req) {
            purchaseRequests.add(req);
            if (purchaseThrow != null) {
                throw purchaseThrow;
            }
            if (purchaseExceptional) {
                return CompletableFuture.failedFuture(new IllegalStateException("boom-secret"));
            }
            if (purchaseOverride != null) {
                return CompletableFuture.completedFuture(purchaseOverride);
            }
            return CompletableFuture.completedFuture(TraderEquipmentService.EquipmentPurchaseResult.ok(
                    ORDER_SECRET, "core-op-secret-777", "ent-secret-555", purchaseOutcome));
        }
    }

    static final class FakeAuth implements OperationAuthorizationService {
        volatile OptionalLong epoch = OptionalLong.of(11L);
        volatile boolean throwing;

        @Override
        public OptionalLong currentConnectionEpoch(UUID playerId) {
            if (throwing) {
                throw new IllegalStateException("auth-secret-boom");
            }
            return epoch;
        }
    }

    record Harness(TvTraderPurchaseBridge bridge, FakeEquipment equip, FakeAuth auth, AtomicLong clock,
                   AtomicReference<TvPluginConfig> config, AtomicReference<Optional<ControlContext>> ctx,
                   AtomicReference<TraderEquipmentService> equipService,
                   AtomicReference<OperationAuthorizationService> authService,
                   AtomicBoolean verifyCompiled, AtomicReference<BooleanSupplier> verifySupplier,
                   AtomicReference<BooleanSupplier> operationalSupplier) {}

    static Harness newHarness() {
        var equip = new FakeEquipment();
        var auth = new FakeAuth();
        var clock = new AtomicLong(1_000_000L);
        var config = new AtomicReference<>(TvPluginConfig.builder()
                .feature(TvPluginConfig.Feature.PURCHASE, true)
                .quoteTtlMs(60_000L)
                .build());
        var ctx = new AtomicReference<Optional<ControlContext>>(Optional.of(CTX));
        var equipService = new AtomicReference<TraderEquipmentService>(equip);
        var authService = new AtomicReference<OperationAuthorizationService>(auth);
        var verifyCompiled = new AtomicBoolean(false);
        var verifySupplier = new AtomicReference<BooleanSupplier>(verifyCompiled::get);
        var operationalSupplier = new AtomicReference<BooleanSupplier>(() -> true);
        var bridge = new TvTraderPurchaseBridge(config::get, () -> verifySupplier.get().getAsBoolean(),
                () -> operationalSupplier.get().getAsBoolean(), ctx::get,
                equipService::get, authService::get, clock::get);
        return new Harness(bridge, equip, auth, clock, config, ctx, equipService, authService,
                verifyCompiled, verifySupplier, operationalSupplier);
    }

    static TvTraderPurchaseBridge.PurchaseReply reply(CompletableFuture<TvTraderPurchaseBridge.PurchaseReply> f)
            throws Exception {
        return f.get(5, TimeUnit.SECONDS);
    }

    static void assertRejected(TvTraderPurchaseBridge.PurchaseReply r, TvRejectionCode code, String detail) {
        assertFalse(r.accepted());
        assertEquals(code, r.rejectionCodeOrNull());
        assertEquals(detail, r.detailOrEmpty());
    }

    static void assertWireSafe(TvTraderPurchaseBridge.PurchaseReply r) {
        assertTrue(r.detailOrEmpty().chars().allMatch(c -> c < 128), r.detailOrEmpty());
        assertTrue(r.detailOrEmpty().getBytes(StandardCharsets.UTF_8).length <= 256, r.detailOrEmpty());
        assertFalse(r.detailOrEmpty().contains("://"), r.detailOrEmpty());
        assertFalse(r.detailOrEmpty().contains(QUOTE_SECRET), r.detailOrEmpty());
        assertFalse(r.detailOrEmpty().contains(ORDER_SECRET), r.detailOrEmpty());
        assertFalse(r.detailOrEmpty().contains("core-op-secret"), r.detailOrEmpty());
        assertFalse(r.detailOrEmpty().contains("ent-secret"), r.detailOrEmpty());
    }

    static TvRejectionCode expectedMap(EquipmentRejectReason reason) {
        return switch (reason) {
            case CONTRACT_VERSION_MISMATCH, SERVER_CONTRACT_UNSUPPORTED, PURCHASES_DISABLED ->
                    TvRejectionCode.UNSUPPORTED_COMMAND;
            case QUOTE_REQUIRED_OR_EXPIRED, PRICE_OR_GENERATION_MISMATCH, EXISTING_ORDER_CONFLICT ->
                    TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED;
            case OPTION_ARG_MISMATCH -> TvRejectionCode.INVALID_FRAME;
            case TRADER_LOCKED, INELIGIBLE_OWNERSHIP_LIMIT, INSUFFICIENT_FUNDS ->
                    TvRejectionCode.PERMISSION_DENIED;
        };
    }

    @Test
    void quoteThenSubmitSuccessHoldsServerSideQuote() throws Exception {
        var h = newHarness();
        var quote = reply(h.bridge().requestQuote(PLAYER, "req-quote-1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        assertTrue(quote.accepted());
        assertNull(quote.rejectionCodeOrNull());
        assertEquals("equipment:QUOTE_ISSUED", quote.detailOrEmpty());
        assertEquals("QUOTE_ISSUED", quote.outcomeCodeOrNull());
        assertWireSafe(quote);

        assertEquals(1, h.equip().quoteRequests.size());
        var qr = h.equip().quoteRequests.get(0);
        assertEquals(PLAYER, qr.playerId());
        assertEquals("fugu-tv", qr.providerId());
        assertEquals("EQ:fugu-tv:tv_small_1x1", qr.stableKey());
        assertEquals("", qr.optionArg());
        assertEquals("tv", qr.surfaceId());
        assertEquals(11L, qr.connectionEpoch());
        assertEquals(1L, qr.viewEpoch());
        assertEquals(CTX, qr.controlContext());

        var submit = reply(h.bridge().submitOrder(PLAYER, "req-quote-1", "order-abc",
                SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        assertTrue(submit.accepted());
        assertNull(submit.rejectionCodeOrNull());
        assertEquals("equipment:COMPLETED", submit.detailOrEmpty());
        assertEquals("COMPLETED", submit.outcomeCodeOrNull());
        assertWireSafe(submit);

        assertEquals(1, h.equip().purchaseRequests.size());
        var pr = h.equip().purchaseRequests.get(0);
        assertEquals(PLAYER, pr.playerId());
        assertEquals(QUOTE_SECRET, pr.quoteId()); // real quoteId stays server-side
        assertEquals("tv:order-abc", pr.orderOpId());
        assertEquals("", pr.optionArg());
        assertEquals("tv", pr.surfaceId());
        assertEquals(500_000L, pr.expectedPriceMinor());
        assertEquals(42L, pr.catalogGeneration());
        assertEquals(1L, pr.viewEpoch());
        assertEquals(11L, pr.connectionEpoch());
        assertEquals(CTX, pr.controlContext());
    }

    @Test
    void stableKeysForAllSkus() throws Exception {
        var h = newHarness();
        reply(h.bridge().requestQuote(PLAYER, "q-wide", WIDE, 1, "fugu_coin", 2, 1_500_000L, "tv-menu"));
        reply(h.bridge().requestQuote(PLAYER, "q-theater", THEATER, 1, "fugu_coin", 2, 3_000_000L, "tv"));
        assertEquals("EQ:fugu-tv:tv_wide_3x2", h.equip().quoteRequests.get(0).stableKey());
        assertEquals("EQ:fugu-tv:tv_theater_4x3", h.equip().quoteRequests.get(1).stableKey());
        assertEquals("tv-menu", h.equip().quoteRequests.get(0).surfaceId());
    }

    @Test
    void viewEpochMonotonicAndSurvivesClearPlayer() throws Exception {
        var h = newHarness();
        reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        reply(h.bridge().requestQuote(PLAYER, "q2", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        assertEquals(1L, h.equip().quoteRequests.get(0).viewEpoch());
        assertEquals(2L, h.equip().quoteRequests.get(1).viewEpoch());

        h.bridge().clearPlayer(PLAYER);
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q2", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:quote_required");

        reply(h.bridge().requestQuote(PLAYER, "q3", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        assertEquals(3L, h.equip().quoteRequests.get(2).viewEpoch());

        h.bridge().clearPlayer(null); // null-safe, no throw
        h.bridge().clearPlayer(UUID.randomUUID()); // unknown player: no throw
    }

    @Test
    void sameStableOrderIdResendAllowedDifferentRejected() throws Exception {
        var h = newHarness();
        reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        assertTrue(reply(h.bridge().submitOrder(PLAYER, "q1", "order-a", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")).accepted());
        assertTrue(reply(h.bridge().submitOrder(PLAYER, "q1", "order-a", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")).accepted());
        assertEquals(2, h.equip().purchaseRequests.size());
        assertEquals("tv:order-a", h.equip().purchaseRequests.get(0).orderOpId());
        assertEquals("tv:order-a", h.equip().purchaseRequests.get(1).orderOpId());

        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "order-b", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:EXISTING_ORDER_CONFLICT");
        assertEquals(2, h.equip().purchaseRequests.size());
    }

    @Test
    void expiredQuoteDiscardedAndTtlCappedAt60s() throws Exception {
        var h = newHarness();
        h.config().set(TvPluginConfig.builder()
                .feature(TvPluginConfig.Feature.PURCHASE, true).quoteTtlMs(120_000L).build());
        reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        h.clock().addAndGet(60_000L); // exactly at the capped expiry: now >= expiresAtMs
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:QUOTE_REQUIRED_OR_EXPIRED");
        // Held quote was discarded: a retry now reports the missing quote token.
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:quote_required");
        assertEquals(0, h.equip().purchaseRequests.size());
    }

    @Test
    void purchaseDisabledGeneralAndVerifyJar() throws Exception {
        var h = newHarness();
        h.config().set(TvPluginConfig.builder().build()); // PURCHASE raw OFF
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");

        var verifyJar = newHarness();
        verifyJar.verifyCompiled().set(true); // verify JAR: PURCHASE always OFF even if raw ON
        assertRejected(reply(verifyJar.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
        assertEquals(0, verifyJar.equip().quoteRequests.size());
    }

    @Test
    void validationSkuQuantityCurrencyAndPrice() throws Exception {
        var h = newHarness();
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", "fugu_tv:nope", 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:unknown_sku");
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", null, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:unknown_sku");
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 2, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.INVALID_FRAME, "tv:quantity_must_be_1");
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "euro", 2, 500_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:PRICE_OR_GENERATION_MISMATCH");
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 3, 500_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:PRICE_OR_GENERATION_MISMATCH");
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 499_999L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:PRICE_OR_GENERATION_MISMATCH");
        assertEquals(0, h.equip().quoteRequests.size());

        // Submit-side mirrors of the same checks against the held quote.
        reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", WIDE, 1, "fugu_coin", 2, 1_500_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:PRICE_OR_GENERATION_MISMATCH");
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 2, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.INVALID_FRAME, "tv:quantity_must_be_1");
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_001L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:PRICE_OR_GENERATION_MISMATCH");
        assertEquals(0, h.equip().purchaseRequests.size());
    }

    @Test
    void quoteRequiredWhenAbsentOrTokenMismatch() throws Exception {
        var h = newHarness();
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "nope", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:quote_required");
        reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "wrong-token", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:quote_required");
        assertEquals(0, h.equip().purchaseRequests.size());
    }

    @Test
    void controlContextUnavailableFailsClosed() throws Exception {
        var h = newHarness();
        h.ctx().set(Optional.empty());
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.PERMISSION_DENIED, "tv:control_context_unavailable");

        var h2 = newHarness();
        reply(h2.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        h2.ctx().set(Optional.empty());
        assertRejected(reply(h2.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.PERMISSION_DENIED, "tv:control_context_unavailable");
        assertEquals(0, h2.equip().purchaseRequests.size());
    }

    @Test
    void connectionEpochUnavailableFailsClosed() throws Exception {
        var empty = newHarness();
        empty.auth().epoch = OptionalLong.empty();
        assertRejected(reply(empty.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.PERMISSION_DENIED, "tv:connection_epoch_unavailable");

        var nullService = newHarness();
        nullService.authService().set(null);
        assertRejected(reply(nullService.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.PERMISSION_DENIED, "tv:connection_epoch_unavailable");

        var throwing = newHarness();
        throwing.auth().throwing = true;
        assertRejected(reply(throwing.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.PERMISSION_DENIED, "tv:connection_epoch_unavailable");
    }

    @Test
    void connectionEpochChangedOnSubmitRejected() throws Exception {
        var h = newHarness();
        reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        h.auth().epoch = OptionalLong.of(12L);
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:connection_epoch_changed");
        assertEquals(0, h.equip().purchaseRequests.size());
    }

    @Test
    void equipmentServiceUnavailableFailsClosed() throws Exception {
        var h = newHarness();
        h.equipService().set(null);
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.PERMISSION_DENIED, "tv:trader_service_unavailable");

        var h2 = newHarness();
        reply(h2.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        h2.equipService().set(null);
        assertRejected(reply(h2.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.PERMISSION_DENIED, "tv:trader_service_unavailable");
    }

    @Test
    void allTenRejectReasonsMapOnQuote() throws Exception {
        assertEquals(10, EquipmentRejectReason.values().length);
        for (EquipmentRejectReason reason : EquipmentRejectReason.values()) {
            var h = newHarness();
            h.equip().quoteOverride = TraderEquipmentService.EquipmentQuoteResult.rejected(reason, 0L, 0L, 0L, 1L);
            var r = reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
            assertRejected(r, expectedMap(reason), "equipment:" + reason.name());
            assertWireSafe(r);
            // A rejected quote holds nothing for submit.
            assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                    TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:quote_required");
        }
    }

    @Test
    void allTenRejectReasonsMapOnPurchaseAndAreRecorded() throws Exception {
        for (EquipmentRejectReason reason : EquipmentRejectReason.values()) {
            var h = newHarness();
            reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
            h.equip().purchaseOverride = TraderEquipmentService.EquipmentPurchaseResult.rejected(reason, "REJECTED_X");
            var r = reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
            assertRejected(r, expectedMap(reason), "equipment:" + reason.name());
            assertWireSafe(r);
            var queried = reply(h.bridge().queryOrderStatus(PLAYER, "o1"));
            assertRejected(queried, expectedMap(reason), "equipment:" + reason.name());
        }
    }

    @Test
    void futureFailuresBecomeInternalErrorWithoutLeak() throws Exception {
        var h = newHarness();
        h.equip().quoteExceptional = true;
        var r = reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        assertRejected(r, TvRejectionCode.PERMISSION_DENIED, "tv:internal_error");
        assertFalse(r.detailOrEmpty().contains("boom"));
        assertWireSafe(r);

        var throwing = newHarness();
        throwing.equip().quoteThrow = new IllegalStateException("sync-secret");
        assertRejected(reply(throwing.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.PERMISSION_DENIED, "tv:internal_error");

        var purchase = newHarness();
        reply(purchase.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        purchase.equip().purchaseExceptional = true;
        assertRejected(reply(purchase.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.PERMISSION_DENIED, "tv:internal_error");
        // An internal error is not recorded as an order verdict.
        assertRejected(reply(purchase.bridge().queryOrderStatus(PLAYER, "o1")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:ORDER_STATUS_UNAVAILABLE");
    }

    @Test
    void outcomeSanitizedAndDetailTruncated() throws Exception {
        assertEquals("UNKNOWN", TvTraderPurchaseBridge.sanitizeOutcome(null));
        assertEquals("UNKNOWN", TvTraderPurchaseBridge.sanitizeOutcome(""));
        assertEquals("UNKNOWN", TvTraderPurchaseBridge.sanitizeOutcome("-://!-"));
        assertEquals("ABC123_X", TvTraderPurchaseBridge.sanitizeOutcome("abc-123_x!"));
        assertEquals("COMPLETED", TvTraderPurchaseBridge.sanitizeOutcome("completed"));

        var h = newHarness();
        h.equip().purchaseOutcome = "A".repeat(400);
        reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        var r = reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        assertTrue(r.accepted());
        assertWireSafe(r);
        assertTrue(r.detailOrEmpty().startsWith("equipment:AAAA"));
    }

    @Test
    void queryOrderStatusSuccessRejectUnknownAndCleared() throws Exception {
        var h = newHarness();
        assertRejected(reply(h.bridge().queryOrderStatus(PLAYER, "never")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:ORDER_STATUS_UNAVAILABLE");
        assertRejected(reply(h.bridge().queryOrderStatus(null, null)),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:ORDER_STATUS_UNAVAILABLE");

        reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        reply(h.bridge().submitOrder(PLAYER, "q1", "o-ok", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        var ok = reply(h.bridge().queryOrderStatus(PLAYER, "o-ok"));
        assertTrue(ok.accepted());
        assertEquals("equipment:COMPLETED", ok.detailOrEmpty());
        assertWireSafe(ok);

        h.bridge().clearPlayer(PLAYER);
        assertRejected(reply(h.bridge().queryOrderStatus(PLAYER, "o-ok")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:ORDER_STATUS_UNAVAILABLE");
    }

    @Test
    void operationalGateOffDisablesAllPurchaseMethods() throws Exception {
        var h = newHarness();
        h.operationalSupplier().set(() -> false);
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
        assertRejected(reply(h.bridge().queryOrderStatus(PLAYER, "o1")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
        assertEquals(0, h.equip().quoteRequests.size());

        var throwing = newHarness();
        throwing.operationalSupplier().set(() -> { throw new IllegalStateException("gate-secret"); });
        assertRejected(reply(throwing.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");

        // A null operational supplier is a disabled gate, never an open one.
        var nullGate = new TvTraderPurchaseBridge(() -> TvPluginConfig.builder()
                        .feature(TvPluginConfig.Feature.PURCHASE, true).build(),
                () -> false, null, () -> Optional.of(CTX), () -> new FakeEquipment(),
                () -> new FakeAuth(), () -> 1_000_000L);
        assertRejected(reply(nullGate.requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
        assertRejected(reply(nullGate.queryOrderStatus(PLAYER, "o1")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
    }

    @Test
    void verifySupplierNullOrThrowingNeverOpensAsGeneralJar() throws Exception {
        var throwing = newHarness();
        throwing.verifySupplier().set(() -> { throw new IllegalStateException("verify-secret"); });
        assertRejected(reply(throwing.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
        assertRejected(reply(throwing.bridge().queryOrderStatus(PLAYER, "o1")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
        assertEquals(0, throwing.equip().quoteRequests.size());

        var nullVerify = new TvTraderPurchaseBridge(() -> TvPluginConfig.builder()
                        .feature(TvPluginConfig.Feature.PURCHASE, true).build(),
                null, () -> true, () -> Optional.of(CTX), () -> new FakeEquipment(),
                () -> new FakeAuth(), () -> 1_000_000L);
        assertRejected(reply(nullVerify.requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
        assertRejected(reply(nullVerify.submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
        assertRejected(reply(nullVerify.queryOrderStatus(PLAYER, "o1")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
    }

    @Test
    void nonCanonicalClientScalesRejectedEvenWhenPriceMatchesThatScale() throws Exception {
        var h = newHarness();
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 0, 5_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:PRICE_OR_GENERATION_MISMATCH");
        assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 3, 5_000_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:PRICE_OR_GENERATION_MISMATCH");
        assertEquals(0, h.equip().quoteRequests.size());

        reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv"));
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 3, 5_000_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:PRICE_OR_GENERATION_MISMATCH");
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 0, 5_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:PRICE_OR_GENERATION_MISMATCH");
        assertEquals(0, h.equip().purchaseRequests.size());
    }

    @Test
    void nonCanonicalConfigCurrencyDisablesPurchase() throws Exception {
        var badId = newHarness();
        badId.config().set(TvPluginConfig.builder().currencyId("euro")
                .feature(TvPluginConfig.Feature.PURCHASE, true).build());
        assertRejected(reply(badId.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");

        var badScale = newHarness();
        badScale.config().set(TvPluginConfig.builder().currencyScale(3)
                .feature(TvPluginConfig.Feature.PURCHASE, true).build());
        assertRejected(reply(badScale.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.UNSUPPORTED_COMMAND, "tv:purchase_disabled");
        assertEquals(0, badScale.equip().quoteRequests.size());
    }

    @Test
    void quoteResultPriceMustMatchCanonicalAndIsNeverHeldOtherwise() throws Exception {
        for (long badPrice : new long[]{0L, 499_999L, 500_001L, 5_000L}) {
            var h = newHarness();
            h.equip().quoteOverride = TraderEquipmentService.EquipmentQuoteResult.ok(
                    QUOTE_SECRET, badPrice, 42L, 7L, 1L, "2099-01-01T00:00:00Z");
            assertRejected(reply(h.bridge().requestQuote(PLAYER, "q1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                    TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "equipment:PRICE_OR_GENERATION_MISMATCH");
            assertRejected(reply(h.bridge().submitOrder(PLAYER, "q1", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                    TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:quote_required");
            assertEquals(0, h.equip().purchaseRequests.size());
        }
    }

    @Test
    void invalidQuoteRequestIdRejected() throws Exception {
        var h = newHarness();
        for (String bad : new String[]{null, "", "   "}) {
            assertRejected(reply(h.bridge().requestQuote(PLAYER, bad, SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                    TvRejectionCode.INVALID_FRAME, "tv:invalid_request");
        }
        assertEquals(0, h.equip().quoteRequests.size());
    }

    @Test
    void detailIsPrintableAsciiOnly() {
        String out = TvTraderPurchaseBridge.detail(
                "equipment:OK-" + "あ".repeat(80) + "://secret-\n\t" + "B".repeat(400));
        assertTrue(out.chars().allMatch(c -> c >= 0x20 && c < 0x7f), out);
        assertTrue(out.getBytes(StandardCharsets.UTF_8).length <= 256);
        assertFalse(out.contains("://"));
        assertTrue(out.startsWith("equipment:OK-"));
        assertEquals("", TvTraderPurchaseBridge.detail(null));
    }

    @Test
    void lateQuoteCompletionDoesNotOverwriteNewerHeldQuote() throws Exception {
        var h = newHarness();
        h.equip().manualQuotes = true;
        var f1 = h.bridge().requestQuote(PLAYER, "q-old", SMALL, 1, "fugu_coin", 2, 500_000L, "tv");
        var f2 = h.bridge().requestQuote(PLAYER, "q-new", SMALL, 1, "fugu_coin", 2, 500_000L, "tv");
        assertEquals(2, h.equip().pendingQuotes.size());
        // Newer quote (viewEpoch 2) completes first and is held.
        h.equip().pendingQuotes.get(1).complete(TraderEquipmentService.EquipmentQuoteResult.ok(
                "quote-new-secret", 500_000L, 42L, 7L, 2L, "2099-01-01T00:00:00Z"));
        assertTrue(reply(f2).accepted());
        // Older quote (viewEpoch 1) completes late: accepted as a quote call, but must not replace held.
        h.equip().pendingQuotes.get(0).complete(TraderEquipmentService.EquipmentQuoteResult.ok(
                "quote-old-secret", 500_000L, 42L, 7L, 1L, "2099-01-01T00:00:00Z"));
        assertTrue(reply(f1).accepted());
        assertRejected(reply(h.bridge().submitOrder(PLAYER, "q-old", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")),
                TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, "tv:quote_required");
        assertTrue(reply(h.bridge().submitOrder(PLAYER, "q-new", "o1", SMALL, 1, "fugu_coin", 2, 500_000L, "tv")).accepted());
        assertEquals("quote-new-secret", h.equip().purchaseRequests.get(0).quoteId());
    }

    // ---------------- TvTraderUnlockBridge async (same-file coverage) ----------------

    static class FakeTraderState implements TraderStateService {
        volatile boolean syncUnlocked;
        volatile boolean syncThrowing;
        volatile CompletableFuture<Boolean> asyncResult;
        volatile RuntimeException asyncThrow;

        @Override public TraderStateService.State get(PlayerId playerId, String traderId) {
            return new TraderStateService.State(0, null, null, null);
        }
        @Override public int addReputation(PlayerId playerId, String traderId, int delta, Instant nowUtc) { return 0; }
        @Override public boolean completeDelivery(PlayerId playerId, String traderId, String periodId,
                String orderKey, Instant nowUtc) { return false; }
        @Override public int purchased(PlayerId playerId, String traderId, String itemKey, String periodId) { return 0; }
        @Override public boolean tryRecordPurchase(PlayerId playerId, String traderId, String itemKey,
                String periodId, int limit, Instant nowUtc) { return false; }
        @Override public void reset(PlayerId playerId, String traderId) {}
        @Override public boolean isUnlocked(PlayerId playerId, String traderId) {
            if (syncThrowing) {
                throw new IllegalStateException("sync-secret");
            }
            return syncUnlocked;
        }
        @Override public CompletableFuture<Boolean> isUnlockedAsync(PlayerId playerId, String traderId) {
            if (asyncThrow != null) {
                throw asyncThrow;
            }
            return asyncResult;
        }
    }

    public static final class FakeVillagerPlugin {
        public Map<String, Object> traders() { return Map.of("blocks", new Object()); }
    }

    @Test
    void unlockBridgeAsyncNormalizesAndFallsBack() throws Exception {
        // Async happy path + null/exceptional completion normalization.
        var state = new FakeTraderState();
        var bridge = new TvTraderUnlockBridge(() -> state, FakeVillagerPlugin::new);
        state.asyncResult = CompletableFuture.completedFuture(true);
        assertTrue(bridge.isBlocksUnlockedAsync(PLAYER).get(5, TimeUnit.SECONDS));
        state.asyncResult = CompletableFuture.completedFuture(false);
        assertFalse(bridge.isBlocksUnlockedAsync(PLAYER).get(5, TimeUnit.SECONDS));
        state.asyncResult = null;
        assertFalse(bridge.isBlocksUnlockedAsync(PLAYER).get(5, TimeUnit.SECONDS));
        state.asyncResult = CompletableFuture.failedFuture(new IllegalStateException("db-secret"));
        assertFalse(bridge.isBlocksUnlockedAsync(PLAYER).get(5, TimeUnit.SECONDS));

        // Default async implementations throw UnsupportedOperationException synchronously:
        // fall back to the synchronous check off the calling thread.
        var syncOnly = new FakeTraderState() {
            @Override public CompletableFuture<Boolean> isUnlockedAsync(PlayerId playerId, String traderId) {
                throw new UnsupportedOperationException("isUnlockedAsync");
            }
        };
        syncOnly.syncUnlocked = true;
        var fallbackBridge = new TvTraderUnlockBridge(() -> syncOnly, FakeVillagerPlugin::new);
        assertTrue(fallbackBridge.isBlocksUnlockedAsync(PLAYER).get(5, TimeUnit.SECONDS));
        syncOnly.syncUnlocked = false;
        assertFalse(fallbackBridge.isBlocksUnlockedAsync(PLAYER).get(5, TimeUnit.SECONDS));
        // A throwing synchronous fallback read normalizes to false instead of completing exceptionally.
        syncOnly.syncThrowing = true;
        assertFalse(fallbackBridge.isBlocksUnlockedAsync(PLAYER).get(5, TimeUnit.SECONDS));
        syncOnly.syncThrowing = false;
        // Villager-presence precheck runs once on the calling thread; the off-thread
        // fallback must not re-fetch the Bukkit plugin (supplier consulted exactly once).
        var pluginCalls = new AtomicInteger(0);
        var countingBridge = new TvTraderUnlockBridge(() -> syncOnly, () -> {
            pluginCalls.incrementAndGet();
            return new FakeVillagerPlugin();
        });
        syncOnly.syncUnlocked = true;
        assertTrue(countingBridge.isBlocksUnlockedAsync(PLAYER).get(5, TimeUnit.SECONDS));
        assertEquals(1, pluginCalls.get());

        // Fail-closed guards.
        assertFalse(bridge.isBlocksUnlockedAsync(null).get(5, TimeUnit.SECONDS));
        var absentPlugin = new TvTraderUnlockBridge(() -> state, () -> null);
        assertFalse(absentPlugin.isBlocksUnlockedAsync(PLAYER).get(5, TimeUnit.SECONDS));
        var nullService = new TvTraderUnlockBridge(() -> null, FakeVillagerPlugin::new);
        assertFalse(nullService.isBlocksUnlockedAsync(PLAYER).get(5, TimeUnit.SECONDS));
        state.asyncThrow = new IllegalStateException("async-secret");
        assertFalse(bridge.isBlocksUnlockedAsync(PLAYER).get(5, TimeUnit.SECONDS));
    }
}
