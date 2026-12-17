package dev.fugu.tv.purchase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.ItemTradeVolume;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.db.TvDbWriter;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TvPurchaseServiceTest {

    @TempDir
    Path temp;

    // ---------- fakes ----------

    static final class FakeCurrency implements CurrencyService {
        volatile CurrencyService.PostingResult chargeResult;
        volatile CurrencyService.PostingResult fundResult;
        final AtomicInteger balanceCalls = new AtomicInteger();
        volatile long balanceBefore = 0L;
        volatile long balanceAfter = 5_500_000L;

        @Override
        public CurrencyService.BalanceResult getBalance(CurrencyService.BalanceRequest request) {
            int call = balanceCalls.incrementAndGet();
            long amount = call <= 1 ? balanceBefore : balanceAfter;
            var money = dev.fugu.contracts.money.Money.ofMinor(request.currencyId(), amount);
            return CurrencyService.BalanceResult.ok(money);
        }

        @Override
        public CurrencyService.PostingResult postSourceReward(CurrencyService.PostingRequest request) {
            return fundResult;
        }

        @Override
        public CompletableFuture<CurrencyService.PostingResult> postSourceRewardAsync(
                CurrencyService.PostingRequest request) {
            return CompletableFuture.completedFuture(fundResult);
        }

        @Override
        public CompletableFuture<CurrencyService.PostingResult> postSinkChargeAsync(
                CurrencyService.PostingRequest request) {
            return CompletableFuture.completedFuture(chargeResult);
        }
    }

    static final class FakeOperation implements OperationService {
        volatile OperationService.OperationResult result;

        @Override
        public OperationService.OperationResult executeReward(OperationService.RewardOperationRequest request) {
            return result;
        }

        @Override
        public OperationService.OperationResult getStatus(OperationId operationId) {
            return OperationService.OperationResult.error(FuguErrorCode.NOT_FOUND);
        }
    }

    static final class FakeControl implements ControlPlaneService {
        static final ControlContext CTX = new ControlContext(new DeploymentId("dep-1"), 1L);

        @Override
        public AdoptResult adoptContract(AdoptRequest request) {
            return AdoptResult.ok(CTX, CoreLocalState.ACTIVE);
        }

        @Override
        public StatusResult status() {
            return new StatusResult(FuguErrorCode.OK, CoreLocalState.ACTIVE, Optional.of(CTX));
        }
    }

    static final class FakeTrader implements TraderStateService {
        volatile boolean unlocked = true;

        @Override public State get(PlayerId playerId, String traderId) { return new State(0, null, null, null); }
        @Override public int addReputation(PlayerId p, String t, int d, Instant n) { return 0; }
        @Override public boolean completeDelivery(PlayerId p, String t, String per, String ok, Instant n) { return true; }
        @Override public int purchased(PlayerId p, String t, String item, String per) { return 0; }
        @Override public boolean tryRecordPurchase(PlayerId p, String t, String item, String per, int limit, Instant n) { return true; }
        @Override public void reset(PlayerId p, String t) {}
        @Override public boolean isUnlocked(PlayerId p, String t) { return unlocked; }
    }

    static final class FakeEntitlement implements EntitlementService {
        @Override
        public MailboxResult listMailbox(MailboxRequest request) {
            return MailboxResult.ok(List.of());
        }
    }

    static final class FakeTradeLog implements ItemTradeLogService {
        @Override public void record(String targetId, String channel, String direction, int quantity, long amountMinor) {}
        @Override public List<ItemTradeVolume> volumeBetween(Instant fromInclusive, Instant toExclusive) { return List.of(); }
    }

    public static final class FakeCorePlugin {
        public String currencyId() { return "fugu_coin"; }
        public int currencyScale() { return 2; }
    }

    public static final class FakeVillagerPlugin {
        public Map<String, Object> traders() { return Map.of("blocks", new Object()); }
    }

    public static final class FakeVillagerPluginEmpty {
        public Map<String, Object> traders() { return Map.of(); }
    }

    /** TraderCatalog-shaped fake: non-Map holder whose get(String) returns Optional. */
    public static final class FakeTraderCatalogLike {
        public Optional<Object> get(String id) {
            return "blocks".equals(id) ? Optional.of(new Object()) : Optional.empty();
        }
    }

    public static final class FakeVillagerPluginCatalog {
        public FakeTraderCatalogLike traders() { return new FakeTraderCatalogLike(); }
    }

    public static final class FakeTraderCatalogEmpty {
        public Optional<Object> get(String id) { return Optional.empty(); }
    }

    public static final class FakeVillagerPluginCatalogEmpty {
        public FakeTraderCatalogEmpty traders() { return new FakeTraderCatalogEmpty(); }
    }

    public static final class FakeTraderCatalogThrowing {
        public Optional<Object> get(String id) { throw new IllegalStateException("boom"); }
    }

    public static final class FakeVillagerPluginCatalogThrowing {
        public FakeTraderCatalogThrowing traders() { return new FakeTraderCatalogThrowing(); }
    }

    /** Plain (non-Optional) get(String) catalog variant. */
    public static final class FakeTraderCatalogPlain {
        public Object get(String id) { return "blocks".equals(id) ? new Object() : null; }
    }

    public static final class FakeVillagerPluginCatalogPlain {
        public FakeTraderCatalogPlain traders() { return new FakeTraderCatalogPlain(); }
    }

    private record Fixture(TvDatabase db, TvDbWriter writer, DispatchGate gate,
            FakeCurrency currency, FakeOperation operation, TvEconomyBridge bridge,
            TvPurchaseService service, ControlContext ctx) {}

    private Fixture newFixture(String name) throws Exception {
        Path file = temp.resolve(name + ".db");
        TvDatabase db = TvDatabase.openRw(file, true);
        TvDbWriter writer = new TvDbWriter();
        DispatchGate gate = new DispatchGate("boot-test");
        var currency = new FakeCurrency();
        var operation = new FakeOperation();
        var trader = new FakeTrader();
        var bridge = new TvEconomyBridge(
                () -> new TvEconomyBridge.Services(currency, operation, new FakeEntitlement(),
                        new FakeControl(), trader, new FakeTradeLog()),
                FakeCorePlugin::new);
        // Test seam: ItemStack cannot be bootstrapped without a Paper server, so the
        // fake verifier accepts payloads carrying Base64(issuedToken) in item_b64.
        // Production constructors keep the strict preverifyPayload default.
        var service = new TvPurchaseService(db, writer, gate, bridge, () -> true, 5_000L,
                (payloadJson, spec, token) -> payloadJson != null && token != null
                        && payloadJson.contains(java.util.Base64.getEncoder()
                                .encodeToString(token.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        return new Fixture(db, writer, gate, currency, operation, bridge, service, FakeControl.CTX);
    }

    static final UUID BUYER = UUID.fromString("11111111-1111-1111-1111-111111111111");

    static String payloadFor(String token) {
        return "{\"id\":\"fugu_tv:tv_small_1x1\",\"count\":1,\"item_b64\":\""
                + java.util.Base64.getEncoder()
                        .encodeToString(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "\"}";
    }

    private TvPurchaseService.OrderDraft draft(String id, String token) {
        return new TvPurchaseService.OrderDraft(id, "boot-test", BUYER.toString(), BUYER.toString(), "q1", "s1",
                "fugu_tv:tv_small_1x1", 500_000L, "b234b-v1", "fp1", "quote-" + id,
                System.currentTimeMillis() + 60_000L, "charge-" + id, "delivery-" + id, "refund-" + id,
                "dep-1", 1L, "tv_purchase", "tv_refund",
                payloadFor(token), token, "VERIFY_ORDER", "mailbox",
                System.currentTimeMillis());
    }

    private TvPurchaseService.AuthContext.Builder okBuilder(UUID recipient) {
        return TvPurchaseService.AuthContext.builder()
                .online(true).connectionMatches(true).gateValidMain(true).controlActive(true)
                .currencyMatches(true).traderUnlocked(true).balanceMinor(10_000_000L).requiredMinor(500_000L)
                .freeSlots(1).catalogMatches(true).quoteNotExpired(true)
                .adopted("dep-1", 1L).reserved("dep-1", 1L).recipientUuid(recipient)
                .deliveryAmountMinor(0L).payloadPreverified(true);
    }

    private TvPurchaseService.AuthContext okAuth(UUID recipient) {
        return okBuilder(recipient).build();
    }

    private TvPurchaseService.AuthContext authOk(UUID recipient) {
        return okAuth(recipient);
    }

    private static long count(TvDatabase db, String sql) throws Exception {
        return db.queryLong(sql);
    }

    // ---------- classification ----------

    @Test
    void errorClassificationAllTwenty() {
        int normal = 0;
        int pre = 0;
        int conflict = 0;
        int indet = 0;
        for (FuguErrorCode code : FuguErrorCode.values()) {
            switch (TvPurchaseService.classify(code)) {
                case NORMAL -> normal++;
                case PRE_REJECT -> pre++;
                case CONFLICT -> conflict++;
                case INDETERMINATE -> indet++;
            }
        }
        assertEquals(20, FuguErrorCode.values().length);
        assertEquals(1, normal);
        assertEquals(14, pre);
        assertEquals(3, conflict);
        assertEquals(2, indet);
        assertEquals(TvPurchaseService.ErrorClass.INDETERMINATE, TvPurchaseService.classify(FuguErrorCode.COMMIT_UNKNOWN));
        assertEquals(TvPurchaseService.ErrorClass.INDETERMINATE, TvPurchaseService.classify(FuguErrorCode.INTERNAL));
        assertEquals("REJECTED", TvPurchaseService.stateFor(TvPurchaseService.CallKind.CHARGE,
                TvPurchaseService.ErrorClass.PRE_REJECT));
        assertEquals("MAIL_PENDING_ISOLATED", TvPurchaseService.stateFor(TvPurchaseService.CallKind.PURCHASE_MAIL,
                TvPurchaseService.ErrorClass.PRE_REJECT));
        assertEquals("FUND_FAILED", TvPurchaseService.stateFor(TvPurchaseService.CallKind.FUND,
                TvPurchaseService.ErrorClass.PRE_REJECT));
        assertEquals("DELIVERY_PENDING_ISOLATED", TvPurchaseService.stateFor(TvPurchaseService.CallKind.PICKUP_MAIL,
                TvPurchaseService.ErrorClass.INDETERMINATE));
        assertEquals("CONFLICT_ISOLATED", TvPurchaseService.stateFor(TvPurchaseService.CallKind.CHARGE,
                TvPurchaseService.ErrorClass.CONFLICT));
    }

    @Test
    void authFourPoints() {
        var ok = okAuth(UUID.randomUUID());
        assertTrue(TvPurchaseService.quoteCheck(ok));
        assertTrue(TvPurchaseService.reserveCheck(ok));
        assertTrue(TvPurchaseService.chargePreCheck(ok));
        assertTrue(TvPurchaseService.mailPreCheck(ok));
        assertFalse(TvPurchaseService.quoteCheck(okBuilder(UUID.randomUUID()).gateValidMain(false).build()));
        assertFalse(TvPurchaseService.quoteCheck(okBuilder(UUID.randomUUID()).balanceMinor(1).build()));
        assertFalse(TvPurchaseService.quoteCheck(okBuilder(UUID.randomUUID()).freeSlots(0).build()));
        assertFalse(TvPurchaseService.reserveCheck(okBuilder(UUID.randomUUID()).payloadPreverified(false).build()));
        assertFalse(TvPurchaseService.reserveCheck(okBuilder(UUID.randomUUID()).quoteNotExpired(false).build()));
        assertFalse(TvPurchaseService.chargePreCheck(okBuilder(UUID.randomUUID()).adopted("dep-2", 1L).build()));
        assertFalse(TvPurchaseService.mailPreCheck(okBuilder(UUID.randomUUID()).deliveryAmountMinor(5L).build()));
        assertFalse(TvPurchaseService.mailPreCheck(okBuilder(UUID.randomUUID()).recipientUuid(null).build()));
    }

    @Test
    void authBuilderDefaultsFailClosed() {
        var def = TvPurchaseService.AuthContext.builder().build();
        assertFalse(TvPurchaseService.quoteCheck(def));
        assertFalse(TvPurchaseService.reserveCheck(def));
        assertFalse(TvPurchaseService.chargePreCheck(def));
        assertFalse(TvPurchaseService.mailPreCheck(def));
        assertFalse(def.online());
        assertFalse(def.gateValidMain());
        assertFalse(def.payloadPreverified());
        assertEquals(0, def.freeSlots());
        assertEquals(null, def.recipientUuid());
    }

    @Test
    void payloadPreverifyRequiresItemB64() {
        var spec = TvFurnitureSpec.SMALL_1X1;
        // Syntax-only payloads (no item_b64) are rejected even when id/count match.
        assertFalse(TvPurchaseService.preverifyPayload(
                "{\"id\":\"fugu_tv:tv_small_1x1\",\"count\":1}", spec, "tok"));
        assertFalse(TvPurchaseService.preverifyPayload(
                "{\"id\":\"fugu_tv:tv_wide_3x2\",\"count\":1}", spec, "tok"));
        assertFalse(TvPurchaseService.preverifyPayload(
                "{\"id\":\"fugu_tv:tv_small_1x1\",\"count\":2}", spec, "tok"));
        assertFalse(TvPurchaseService.preverifyPayload(
                "{\"id\":\"fugu_tv:tv_small_1x1\",\"count\":1,\"item_b64\":\"!!!\"}", spec, "tok"));
        assertFalse(TvPurchaseService.preverifyPayload(
                "{\"id\":\"fugu_tv:tv_wide_3x2\",\"count\":1,\"item_b64\":\"AAAA\"}", spec, "tok"));
        assertFalse(TvPurchaseService.preverifyPayload(null, spec, "tok"));
    }

    @Test
    void bridgesReflectionIsolation() {
        var trader = new FakeTrader();
        var unlocked = new TvTraderUnlockBridge(() -> trader, FakeVillagerPlugin::new);
        assertTrue(unlocked.isBlocksUnlocked(UUID.randomUUID()));
        var empty = new TvTraderUnlockBridge(() -> trader, FakeVillagerPluginEmpty::new);
        assertFalse(empty.isBlocksUnlocked(UUID.randomUUID()));
        var absent = new TvTraderUnlockBridge(() -> trader, () -> null);
        assertFalse(absent.isBlocksUnlocked(UUID.randomUUID()));
        trader.unlocked = false;
        assertFalse(unlocked.isBlocksUnlocked(UUID.randomUUID()));
    }

    @Test
    void traderCatalogLikeBridge() {
        var trader = new FakeTrader();
        var catalog = new TvTraderUnlockBridge(() -> trader, FakeVillagerPluginCatalog::new);
        assertTrue(catalog.villagerBridgeBlocksPresent());
        assertTrue(catalog.isBlocksUnlocked(UUID.randomUUID()));
        var catalogEmpty = new TvTraderUnlockBridge(() -> trader, FakeVillagerPluginCatalogEmpty::new);
        assertFalse(catalogEmpty.villagerBridgeBlocksPresent());
        assertFalse(catalogEmpty.isBlocksUnlocked(UUID.randomUUID()));
        var catalogThrowing = new TvTraderUnlockBridge(() -> trader, FakeVillagerPluginCatalogThrowing::new);
        assertFalse(catalogThrowing.villagerBridgeBlocksPresent());
        assertFalse(catalogThrowing.isBlocksUnlocked(UUID.randomUUID()));
        var plain = new TvTraderUnlockBridge(() -> trader, FakeVillagerPluginCatalogPlain::new);
        assertTrue(plain.villagerBridgeBlocksPresent());
        assertTrue(plain.isBlocksUnlocked(UUID.randomUUID()));
        trader.unlocked = false;
        assertTrue(plain.villagerBridgeBlocksPresent());
        assertFalse(plain.isBlocksUnlocked(UUID.randomUUID()));
    }

    // ---------- charge / mail flows ----------

    @Test
    void chargeSuccessThenMailDeliver() throws Exception {
        Fixture f = newFixture("flow1");
        try {
            f.currency().chargeResult = CurrencyService.PostingResult.committed(new OperationId("ledger-1"), false);
            f.operation().result = OperationService.OperationResult.ok(
                    new OperationId("delivery-1"), OperationStatus.COMMITTED, "ent-1", false);
            UUID buyer = UUID.fromString("11111111-1111-1111-1111-111111111111");
            // buyer_uuid stored as string; auth recipient only matters for mail point.
            var draft = new TvPurchaseService.OrderDraft("order-1", "boot-test",
                    buyer.toString(), buyer.toString(), "q1", "s1", "fugu_tv:tv_small_1x1", 500_000L,
                    "b234b-v1", "fp1", "quote-1", System.currentTimeMillis() + 60_000L,
                    "charge-1", "delivery-1-key", "refund-1", "dep-1", 1L, "tv_purchase", "tv_refund",
                    payloadFor("tok-1"), "tok-1", "VERIFY_ORDER", "mailbox",
                    System.currentTimeMillis());
            var reserved = f.service().reserveOrder(draft, okAuth(buyer), () -> true);
            assertEquals("CHARGE_NOT_SUBMITTED", reserved.state());
            var auth = okAuth(buyer);
            var charge = f.service().chargeOrder("order-1", auth, false, f.ctx());
            assertEquals("CHARGED_DELIVERY_PENDING", charge.state());
            assertEquals(1, f.bridge().chargeApiInvocations());
            assertEquals(1L, f.service().persistedCasReservations().get("charge"));

            var mail = f.service().deliverPurchaseMail("order-1", auth, false, f.ctx());
            assertEquals("DELIVERED", mail.state());
            assertEquals(1, f.bridge().rewardMailApiInvocations());
            var rows = f.db().query("SELECT state, confirmed_terminal_state, delivery_op_id FROM tv_orders "
                    + "WHERE stable_order_id='order-1'");
            assertEquals("DELIVERED", String.valueOf(rows.get(0).get("state")));
            assertEquals("DELIVERED", String.valueOf(rows.get(0).get("confirmed_terminal_state")));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void chargePrecheckFailDistinguishesRowFromReservation() throws Exception {
        Fixture f = newFixture("flow2");
        try {
            assertEquals("CHARGE_NOT_SUBMITTED",
                    f.service().reserveOrder(draft("order-2", "tok-2"), okAuth(BUYER), () -> true).state());
            long beforeCalls = f.bridge().chargeApiInvocations();
            var auth = okBuilder(BUYER).gateValidMain(false).build();
            var outcome = f.service().chargeOrder("order-2", auth, false, f.ctx());
            assertEquals("REJECTED", outcome.state());
            assertEquals(beforeCalls, f.bridge().chargeApiInvocations());
            var rows = f.db().query("SELECT cas_charge_reservations, charge_attempt_state, "
                    + "charge_submitted_deployment_id FROM tv_orders WHERE stable_order_id='order-2'");
            assertEquals(0L, ((Number) rows.get(0).get("cas_charge_reservations")).longValue());
            assertEquals("NONE", String.valueOf(rows.get(0).get("charge_attempt_state")));
            assertEquals(null, rows.get(0).get("charge_submitted_deployment_id"));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void dispatchAbortedKeepsReservationCounterZero() throws Exception {
        Fixture f = newFixture("flow3");
        try {
            assertEquals("CHARGE_NOT_SUBMITTED",
                    f.service().reserveOrder(draft("order-3", "tok-3"), okAuth(BUYER), () -> true).state());
            f.gate().setMutationsPaused(true);
            long beforeCalls = f.bridge().chargeApiInvocations();
            var outcome = f.service().chargeOrder("order-3", okAuth(BUYER), false, f.ctx());
            assertEquals("REJECTED", outcome.state());
            assertEquals("DISPATCH_ABORTED_BEFORE_CALL", outcome.detail());
            assertEquals(beforeCalls, f.bridge().chargeApiInvocations());
            var rows = f.db().query("SELECT cas_charge_reservations, reject_reason FROM tv_orders "
                    + "WHERE stable_order_id='order-3'");
            assertEquals(1L, ((Number) rows.get(0).get("cas_charge_reservations")).longValue());
            assertEquals("DISPATCH_ABORTED_BEFORE_CALL", String.valueOf(rows.get(0).get("reject_reason")));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void firstSeenReplayAndUnknownIsolateNeverReject() throws Exception {
        Fixture f = newFixture("flow4");
        try {
            f.currency().chargeResult = CurrencyService.PostingResult.committed(new OperationId("ledger-x"), true);
            assertEquals("CHARGE_NOT_SUBMITTED",
                    f.service().reserveOrder(draft("order-4", "tok-4"), okAuth(BUYER), () -> true).state());
            var replay = f.service().chargeOrder("order-4", okAuth(BUYER), false, f.ctx());
            assertEquals("CHARGE_INDETERMINATE_ISOLATED", replay.state());
            // DB-confirmed indeterminate response must release the unresolved Core-call entry.
            assertEquals(0, f.gate().unresolvedCoreCallsRemaining());
            var rows = f.db().query("SELECT ledger_op_id, charge_attempt_state FROM tv_orders "
                    + "WHERE stable_order_id='order-4'");
            assertEquals(null, rows.get(0).get("ledger_op_id"));
            assertEquals("INDETERMINATE_EVER", String.valueOf(rows.get(0).get("charge_attempt_state")));

            f.currency().chargeResult = CurrencyService.PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN);
            assertEquals("CHARGE_NOT_SUBMITTED",
                    f.service().reserveOrder(draft("order-5", "tok-5"), okAuth(BUYER), () -> true).state());
            var unknown = f.service().chargeOrder("order-5", okAuth(BUYER), false, f.ctx());
            assertEquals("CHARGE_INDETERMINATE_ISOLATED", unknown.state());
            assertEquals(0, f.gate().unresolvedCoreCallsRemaining());

            f.currency().chargeResult = CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
            assertEquals("CHARGE_NOT_SUBMITTED",
                    f.service().reserveOrder(draft("order-6", "tok-6"), okAuth(BUYER), () -> true).state());
            var rejected = f.service().chargeOrder("order-6", okAuth(BUYER), false, f.ctx());
            assertEquals("REJECTED", rejected.state());
            assertEquals(0, f.gate().unresolvedCoreCallsRemaining());
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void mailPrecheckFailureIsMailNotSentWithZeroApiCalls() throws Exception {
        Fixture f = newFixture("flow5");
        try {
            f.currency().chargeResult = CurrencyService.PostingResult.committed(new OperationId("ledger-5"), false);
            UUID other = UUID.fromString("22222222-2222-2222-2222-222222222222");
            assertEquals("CHARGE_NOT_SUBMITTED",
                    f.service().reserveOrder(draft("order-7", "tok-7"), okAuth(BUYER), () -> true).state());
            var charged = f.service().chargeOrder("order-7", okAuth(BUYER), false, f.ctx());
            assertEquals("CHARGED_DELIVERY_PENDING", charged.state());
            long beforeMail = f.bridge().rewardMailApiInvocations();
            // Recipient mismatch against the persisted row -> MAIL_NOT_SENT_ISOLATED, zero mail API calls.
            var mail = f.service().deliverPurchaseMail("order-7", okAuth(other), false, f.ctx());
            assertEquals("MAIL_NOT_SENT_ISOLATED", mail.state());
            assertEquals(beforeMail, f.bridge().rewardMailApiInvocations());
            var rows = f.db().query("SELECT cas_delivery_reservations, delivery_attempt_state FROM tv_orders "
                    + "WHERE stable_order_id='order-7'");
            assertEquals(0L, ((Number) rows.get(0).get("cas_delivery_reservations")).longValue());
            assertEquals("NONE", String.valueOf(rows.get(0).get("delivery_attempt_state")));
            // Sealed refund/resend never call bridge.
            long chargeBefore = f.bridge().chargeApiInvocations();
            f.service().refundOrderSealed("order-7");
            f.service().resendSealed("x");
            assertEquals(chargeBefore, f.bridge().chargeApiInvocations());
            assertEquals(0, f.bridge().refundApiInvocations());
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void fundingSingletonOneShot() throws Exception {
        Fixture f = newFixture("flow6");
        try {
            f.currency().fundResult = CurrencyService.PostingResult.committed(new OperationId("fund-ledger-1"), false);
            var fund = new TvPurchaseService.FundDraft("boot-test", "fund-key-1", "run-1", "verify-run1",
                    "11111111-1111-1111-1111-111111111111", "fund-idem-1", "dep-1", 1L, System.currentTimeMillis());
            var first = f.service().fundVerify(fund,
                    TvPurchaseService.AuthContext.builder().gateValidMain(true).build(), false, f.ctx());
            assertEquals("FUND_COMMITTED", first.state());
            assertEquals(1, f.bridge().fundApiInvocations());
            long persistedBefore = f.service().persistedCasReservations().get("fund");
            var secondDraft = new TvPurchaseService.FundDraft("boot-test", "fund-key-2", "run-1", "verify-run1",
                    "11111111-1111-1111-1111-111111111111", "fund-idem-2", "dep-1", 1L, System.currentTimeMillis());
            var second = f.service().fundVerify(secondDraft,
                    TvPurchaseService.AuthContext.builder().gateValidMain(true).build(), false, f.ctx());
            assertTrue(second.singletonRejected());
            assertEquals(1, f.bridge().fundApiInvocations());
            assertEquals(persistedBefore, f.service().persistedCasReservations().get("fund"));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    private static final String OWNER_UUID = "33333333-3333-3333-3333-333333333333";

    private Fixture newFixtureGeneral(String name) throws Exception {
        Path file = temp.resolve(name + ".db");
        TvDatabase db = TvDatabase.openRw(file, false);
        TvDbWriter writer = new TvDbWriter();
        DispatchGate gate = new DispatchGate("boot-test");
        var currency = new FakeCurrency();
        var operation = new FakeOperation();
        var trader = new FakeTrader();
        var bridge = new TvEconomyBridge(
                () -> new TvEconomyBridge.Services(currency, operation, new FakeEntitlement(),
                        new FakeControl(), trader, new FakeTradeLog()),
                FakeCorePlugin::new);
        // General JAR: no verify extension exists, so the gate checker always refuses.
        var service = new TvPurchaseService(db, writer, gate, bridge, () -> false, 5_000L,
                (payloadJson, spec, token) -> payloadJson != null && token != null
                        && payloadJson.contains(java.util.Base64.getEncoder()
                                .encodeToString(token.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        return new Fixture(db, writer, gate, currency, operation, bridge, service, FakeControl.CTX);
    }

    private void insertPickupFixture(Fixture f, String pickupState) throws Exception {
        insertPickupFixture(f, pickupState, "VERIFY_ORDER");
    }

    private void insertPickupFixture(Fixture f, String pickupState, String origin) throws Exception {
        f.db().execute("INSERT INTO tv_furniture_ops(op_id,tv_id,op_type,origin_channel,process_boot_id,"
                + "fence_seq,actor_type,actor_id,actor_uuid,owner_uuid,placement_token,item_fingerprint,"
                + "protection_auth_digest,before_marker_state,before_marker_value,consume_seq,save_nonce,"
                + "consume_evidence_json,cas_delivery_reservations,delivery_attempt_state,size_type,mount_type,"
                + "world,world_uuid,installation_generation,x,y,z,facing,state,confirmed_terminal_state,"
                + "row_version,created_at_ms,updated_at_ms) VALUES('place-1','tv-1','PLACE','" + origin + "',"
                + "'boot-old',1,'PLAYER','Steve','" + OWNER_UUID + "','" + OWNER_UUID + "','ptok-1','fp','dg','KNOWN_MATCH','m',1,"
                + "'n1','{}',0,'NONE','SMALL_1X1','STAND','world','00000000-0000-0000-0000-000000000001',1,"
                + "0,64,0,'SOUTH','COMPLETED','COMPLETED',1,1000,1000)");
        f.db().execute("INSERT INTO tv_installations(tv_id,source_place_op_id,placement_token,origin_channel,"
                + "size_type,mount_type,owner_uuid,owner_name,world,world_uuid,installation_generation,state,"
                + "row_version,x,y,z,facing,permission_mode,play_state,created_at_ms,updated_at_ms) VALUES"
                + "('tv-1','place-1','ptok-1','" + origin + "','SMALL_1X1','STAND','" + OWNER_UUID + "','Steve','world',"
                + "'00000000-0000-0000-0000-000000000001',1,'REMOVING',2,0,64,0,'SOUTH','OWNER_ONLY','IDLE',1000,1000)");
        f.db().execute("INSERT INTO tv_spatial_locks(world_uuid,x,y,z,lock_kind,tv_id,op_id) VALUES"
                + "('00000000-0000-0000-0000-000000000001',0,64,0,'OCCUPIED','tv-1','place-1'),"
                + "('00000000-0000-0000-0000-000000000001',0,63,0,'SUPPORT','tv-1','place-1')");
        f.db().execute("INSERT INTO tv_furniture_ops(op_id,tv_id,op_type,origin_channel,process_boot_id,"
                + "fence_seq,actor_type,actor_id,actor_uuid,owner_uuid,source_place_op_id,"
                + "source_placement_token,issued_token,item_fingerprint,reserved_deployment_id,"
                + "reserved_control_epoch,cas_delivery_reservations,delivery_attempt_state,size_type,"
                + "mount_type,world,world_uuid,installation_generation,x,y,z,facing,before_state,"
                + "return_recipient_uuid,return_item_b64,return_payload_json,return_currency_id,"
                + "return_amount_minor,delivery_type,delivery_idem_key,state,row_version,created_at_ms,"
                + "updated_at_ms) VALUES('pickup-1','tv-1','PICKUP','" + origin + "','boot-test',2,'PLAYER',"
                + "'Steve','" + OWNER_UUID + "','" + OWNER_UUID + "','place-1','ptok-1','ret-1','fp','dep-1',1,0,'NONE',"
                + "'SMALL_1X1','STAND','world','00000000-0000-0000-0000-000000000001',1,0,64,0,'SOUTH',"
                + "'ACTIVE','" + OWNER_UUID + "','AA==','" + payloadFor("ret-1").replace("'", "''") + "',"
                + "'fugu_coin',0,'item','idem-pickup-1','" + pickupState + "',1,1000,1000)");
    }

    @Test
    void pickupMailCompletesAndDeletesInstallation() throws Exception {
        Fixture f = newFixture("flow7");
        try {
            insertPickupFixture(f, "WORLD_UPDATED");
            f.operation().result = OperationService.OperationResult.ok(
                    new OperationId("pickup-delivery-1"), OperationStatus.COMMITTED, "pickup-ent-1", false);
            var auth = okAuth(UUID.fromString(OWNER_UUID));
            var outcome = f.service().deliverPickupMail("pickup-1", auth, false, f.ctx());
            assertEquals("COMPLETED", outcome.state());
            assertEquals(0L, count(f.db(), "SELECT COUNT(*) FROM tv_installations WHERE tv_id='tv-1'"));
            assertEquals(0L, count(f.db(), "SELECT COUNT(*) FROM tv_spatial_locks WHERE tv_id='tv-1'"));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void adoptedEqualsReservedRequiresNonBlankDeploymentId() {
        UUID recipient = UUID.randomUUID();
        var blank = okBuilder(recipient).adopted("  ", 1L).reserved("  ", 1L).build();
        assertFalse(blank.adoptedEqualsReserved());
        assertFalse(TvPurchaseService.reserveCheck(blank));
        assertFalse(TvPurchaseService.mailPreCheck(blank));
        assertFalse(TvPurchaseService.pickupMailPreCheck(blank, "GENERAL_ORDER", false));
        var nullDep = TvPurchaseService.AuthContext.builder().build();
        assertFalse(nullDep.adoptedEqualsReserved());
        // Pickup gate scoping is origin-only and JAR-independent: GENERAL_ORDER
        // needs no verify gate in either JAR, while VERIFY_ORDER always requires
        // gateValidMain — including in the general JAR (verifyCompiled=false),
        // where gateValidMain stays false and the pickup fails closed.
        var noGate = okBuilder(recipient).gateValidMain(false).build();
        assertTrue(TvPurchaseService.pickupMailPreCheck(noGate, "GENERAL_ORDER", true));
        assertTrue(TvPurchaseService.pickupMailPreCheck(noGate, "GENERAL_ORDER", false));
        assertFalse(TvPurchaseService.pickupMailPreCheck(noGate, "VERIFY_ORDER", true));
        assertFalse(TvPurchaseService.pickupMailPreCheck(noGate, "VERIFY_ORDER", false));
        assertTrue(TvPurchaseService.pickupVerifyGateRequired("VERIFY_ORDER", true));
        assertTrue(TvPurchaseService.pickupVerifyGateRequired("VERIFY_ORDER", false));
        assertFalse(TvPurchaseService.pickupVerifyGateRequired("GENERAL_ORDER", true));
        assertFalse(TvPurchaseService.pickupVerifyGateRequired("GENERAL_ORDER", false));
        assertFalse(TvPurchaseService.pickupVerifyGateRequired(null, true));
        assertTrue(TvPurchaseService.pickupMailPreCheck(okAuth(recipient), "VERIFY_ORDER", true));
        assertTrue(TvPurchaseService.pickupMailPreCheck(okAuth(recipient), "VERIFY_ORDER", false));
        assertFalse(TvPurchaseService.mailPreCheck(noGate));
    }

    @Test
    void generalJarPickupCompletesWithoutVerifyGate() throws Exception {
        Fixture f = newFixtureGeneral("flow-general-pickup");
        try {
            insertPickupFixture(f, "WORLD_UPDATED", "GENERAL_ORDER");
            f.operation().result = OperationService.OperationResult.ok(
                    new OperationId("general-pickup-delivery-1"), OperationStatus.COMMITTED, "general-ent-1", false);
            // gateValidMain=false (no verify extension in the general JAR); Control +
            // adopted==reserved + DispatchGate alone carry the dispatch.
            var auth = okBuilder(UUID.fromString(OWNER_UUID)).gateValidMain(false).build();
            var outcome = f.service().deliverPickupMail("pickup-1", auth, false, f.ctx());
            assertEquals("COMPLETED", outcome.state());
            assertEquals(1, f.bridge().rewardMailApiInvocations());
            assertEquals(0L, count(f.db(), "SELECT COUNT(*) FROM tv_installations WHERE tv_id='tv-1'"));
            assertEquals(0L, count(f.db(), "SELECT COUNT(*) FROM tv_spatial_locks WHERE tv_id='tv-1'"));
            assertEquals(0, f.gate().activeOpsRemaining());
            assertEquals(0, f.gate().unresolvedCoreCallsRemaining());
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void generalJarVerifyOrderPickupFailsClosedWithoutVerifyGate() throws Exception {
        Fixture f = newFixtureGeneral("flow-general-verify-pickup-gate");
        try {
            insertPickupFixture(f, "WORLD_UPDATED", "VERIFY_ORDER");
            long beforeMail = f.bridge().rewardMailApiInvocations();
            // General JAR x VERIFY_ORDER: gateValidMain=false (no verify extension)
            // and the origin-scoped rule still demands the verify gate, so the
            // pickup fails closed without any mail API entry.
            var auth = okBuilder(UUID.fromString(OWNER_UUID)).gateValidMain(false).build();
            var outcome = f.service().deliverPickupMail("pickup-1", auth, false, f.ctx());
            assertEquals("DELIVERY_NOT_SENT_ISOLATED", outcome.state());
            assertEquals(beforeMail, f.bridge().rewardMailApiInvocations());
            var inst = f.db().query("SELECT state FROM tv_installations WHERE tv_id='tv-1'");
            assertEquals("ISOLATED", String.valueOf(inst.get(0).get("state")));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void verifyOrderPickupStillRequiresVerifyGate() throws Exception {
        Fixture f = newFixture("flow-verify-pickup-gate");
        try {
            insertPickupFixture(f, "WORLD_UPDATED", "VERIFY_ORDER");
            long beforeMail = f.bridge().rewardMailApiInvocations();
            var auth = okBuilder(UUID.fromString(OWNER_UUID)).gateValidMain(false).build();
            var outcome = f.service().deliverPickupMail("pickup-1", auth, false, f.ctx());
            assertEquals("DELIVERY_NOT_SENT_ISOLATED", outcome.state());
            assertEquals(beforeMail, f.bridge().rewardMailApiInvocations());
            var inst = f.db().query("SELECT state FROM tv_installations WHERE tv_id='tv-1'");
            assertEquals("ISOLATED", String.valueOf(inst.get(0).get("state")));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void startupReclassificationOrdersAndFunding() throws Exception {
        Fixture f = newFixture("flow8");
        try {
            assertEquals("CHARGE_NOT_SUBMITTED",
                    f.service().reserveOrder(draft("old-order", "tok-old"), okAuth(BUYER), () -> true).state());
            f.db().execute("UPDATE tv_orders SET state='CHARGE_SUBMITTED', cas_charge_reservations=1, "
                    + "charge_attempt_state='SUBMITTED', charge_submitted_deployment_id='dep-1', "
                    + "charge_submitted_control_epoch=1 WHERE stable_order_id='old-order'");
            f.db().execute("INSERT INTO tv_verify_funding_ops(singleton_slot,process_boot_id,fund_key,outer_run_id,"
                    + "stage,player_uuid,reason,currency_id,currency_scale,amount_minor,before_balance_minor,"
                    + "expected_after_balance_minor,idempotency_key,reserved_deployment_id,reserved_control_epoch,"
                    + "cas_submit_reservations,fund_attempt_state,state,row_version,created_at_ms,updated_at_ms) "
                    + "VALUES(1,'boot-old','fk','run','verify-run1','p1','tv_verify_test_fund','fugu_coin',2,"
                    + "5500000,0,5500000,'ik','dep-1',1,0,'NONE','FUND_NOT_SUBMITTED',1,1000,1000)");
            f.service().reclassifyOldRowsSynchronously("boot-new", row -> false, () -> false);
            var order = f.db().query("SELECT state FROM tv_orders WHERE stable_order_id='old-order'");
            assertEquals("CHARGE_INDETERMINATE_ISOLATED", String.valueOf(order.get(0).get("state")));
            var fund = f.db().query("SELECT state, confirmed_terminal_state FROM tv_verify_funding_ops");
            assertEquals("FUND_CANCELLED", String.valueOf(fund.get(0).get("state")));
            assertEquals("FUND_CANCELLED", String.valueOf(fund.get(0).get("confirmed_terminal_state")));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void reserveOrderGatesInsertNothingOnFailure() throws Exception {
        Fixture f = newFixture("flow9");
        try {
            // Fail-closed builder default auth: legacy 1-arg overload never inserts.
            var legacy = f.service().reserveOrder(draft("legacy-order", "tok-legacy"));
            assertEquals("REJECTED", legacy.state());
            assertEquals(0L, count(f.db(), "SELECT COUNT(*) FROM tv_orders WHERE stable_order_id='legacy-order'"));
            // Explicit auth but refusing gate checker.
            var gated = f.service().reserveOrder(draft("gated-order", "tok-gated"), okAuth(BUYER), () -> false);
            assertEquals("REJECTED", gated.state());
            assertEquals(0L, count(f.db(), "SELECT COUNT(*) FROM tv_orders WHERE stable_order_id='gated-order'"));
            // Payload without the fake-verifier token marker.
            var badDraft = new TvPurchaseService.OrderDraft("bad-payload", "boot-test", BUYER.toString(),
                    BUYER.toString(), "q1", "s1", "fugu_tv:tv_small_1x1", 500_000L, "b234b-v1", "fp1",
                    "quote-bad", System.currentTimeMillis() + 60_000L, "charge-bad", "delivery-bad",
                    "refund-bad", "dep-1", 1L, "tv_purchase", "tv_refund",
                    "{\"id\":\"fugu_tv:tv_small_1x1\",\"count\":1}", "tok-bad", "VERIFY_ORDER", "mailbox",
                    System.currentTimeMillis());
            var badPayload = f.service().reserveOrder(badDraft, okAuth(BUYER), () -> true);
            assertEquals("REJECTED", badPayload.state());
            assertEquals("PAYLOAD_PREVERIFY_FAILED", badPayload.detail());
            assertEquals(0L, count(f.db(), "SELECT COUNT(*) FROM tv_orders WHERE stable_order_id='bad-payload'"));
            // Recipient mismatch between auth and draft.
            var mismatched = f.service().reserveOrder(draft("recip-order", "tok-recip"),
                    okAuth(UUID.randomUUID()), () -> true);
            assertEquals("REJECTED", mismatched.state());
            assertEquals(0L, count(f.db(), "SELECT COUNT(*) FROM tv_orders WHERE stable_order_id='recip-order'"));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void reserveOrderAfterBeginDrainRejectsDrainingAndInsertsNothing() throws Exception {
        Fixture f = newFixture("flow-draining-reserve");
        try {
            // All point-2 pre-checks pass, but the gate has entered DRAINING:
            // the writer-head recheck must refuse before any INSERT.
            assertTrue(f.gate().beginDrain());
            var outcome = f.service().reserveOrder(draft("draining-order", "tok-draining"), okAuth(BUYER), () -> true);
            assertEquals("REJECTED", outcome.state());
            assertEquals("DRAINING", outcome.detail());
            assertFalse(outcome.singletonRejected());
            assertEquals(0L, count(f.db(), "SELECT COUNT(*) FROM tv_orders"));
            assertEquals(0L, count(f.db(), "SELECT COUNT(*) FROM tv_orders WHERE stable_order_id='draining-order'"));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void refundSubmittedReclassSetsConflictDetail() throws Exception {
        Fixture f = newFixture("flow10");
        try {
            assertEquals("CHARGE_NOT_SUBMITTED",
                    f.service().reserveOrder(draft("refund-order", "tok-refund"), okAuth(BUYER), () -> true).state());
            f.db().execute("UPDATE tv_orders SET state='REFUND_SUBMITTED', charge_attempt_state='SUBMITTED', "
                    + "cas_charge_reservations=1, charge_submitted_deployment_id='dep-1', "
                    + "charge_submitted_control_epoch=1, ledger_op_id='ledger-r', refund_attempt_state='SUBMITTED' "
                    + "WHERE stable_order_id='refund-order'");
            f.service().reclassifyOldRowsSynchronously("boot-new", row -> false, () -> false);
            var rows = f.db().query("SELECT state, conflict_detail_json FROM tv_orders "
                    + "WHERE stable_order_id='refund-order'");
            assertEquals("CONFLICT_ISOLATED", String.valueOf(rows.get(0).get("state")));
            assertEquals("CRASH_AFTER_REFUND_SUBMITTED", String.valueOf(rows.get(0).get("conflict_detail_json")));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void pickupMailOnlyFromWorldUpdatedAndRecipientRechecked() throws Exception {
        Fixture f = newFixture("flow11");
        try {
            insertPickupFixture(f, "INTENT_RECORDED");
            long beforeMail = f.bridge().rewardMailApiInvocations();
            var notYet = f.service().deliverPickupMail("pickup-1",
                    okAuth(UUID.fromString(OWNER_UUID)), false, f.ctx());
            assertEquals("INTENT_RECORDED", notYet.state());
            assertEquals("not-deliverable", notYet.detail());
            assertEquals(beforeMail, f.bridge().rewardMailApiInvocations());

            f.db().execute("UPDATE tv_furniture_ops SET state='WORLD_UPDATED' WHERE op_id='pickup-1'");
            var mismatched = f.service().deliverPickupMail("pickup-1",
                    okAuth(UUID.randomUUID()), false, f.ctx());
            assertEquals("DELIVERY_NOT_SENT_ISOLATED", mismatched.state());
            assertEquals(beforeMail, f.bridge().rewardMailApiInvocations());
            var inst = f.db().query("SELECT state FROM tv_installations WHERE tv_id='tv-1'");
            assertEquals("ISOLATED", String.valueOf(inst.get(0).get("state")));
        } finally {
            f.db().close();
            f.writer().close();
        }
    }

    @Test
    void fundInsertSqlErrorIsNotSingletonRejection() throws Exception {
        Fixture f = newFixture("flow12");
        try {
            f.db().execute("DROP TABLE tv_verify_funding_ops");
            var fund = new TvPurchaseService.FundDraft("boot-test", "fund-key-x", "run-1", "verify-run1",
                    BUYER.toString(), "fund-idem-x", "dep-1", 1L, System.currentTimeMillis());
            var outcome = f.service().fundVerify(fund,
                    TvPurchaseService.AuthContext.builder().gateValidMain(true).build(), false, f.ctx());
            assertFalse(outcome.singletonRejected());
            assertEquals("FUND_INDETERMINATE", outcome.state());
            assertEquals("FUND_INSERT_FAILED", outcome.detail());
        } finally {
            f.db().close();
            f.writer().close();
        }
    }
}
