package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EquipmentOrderCoordinatorTest {

    @TempDir Path tempDir;

    private static final ControlContext CTX = new ControlContext(new DeploymentId("test"), 1L);
    private static final long CONN_EPOCH = 42L;

    // ---------------------------------------------------------------------------------------------
    // Fakes
    // ---------------------------------------------------------------------------------------------

    static final class FakeState implements TraderStateService {
        volatile boolean unlocked = true;
        volatile TraderStateService.UnlockTraderResult unlockResult;

        @Override
        public TraderStateService.State get(PlayerId playerId, String traderId) {
            return new TraderStateService.State(0, null, null, null);
        }

        @Override
        public int addReputation(PlayerId playerId, String traderId, int delta, Instant nowUtc) {
            return 0;
        }

        @Override
        public boolean completeDelivery(
                PlayerId playerId, String traderId, String periodId, String orderKey, Instant nowUtc) {
            return false;
        }

        @Override
        public int purchased(PlayerId playerId, String traderId, String itemKey, String periodId) {
            return 0;
        }

        @Override
        public boolean tryRecordPurchase(
                PlayerId playerId,
                String traderId,
                String itemKey,
                String periodId,
                int limit,
                Instant nowUtc) {
            return false;
        }

        @Override
        public void reset(PlayerId playerId, String traderId) {}

        @Override
        public CompletableFuture<Boolean> isUnlockedAsync(PlayerId playerId, String traderId) {
            return CompletableFuture.completedFuture(unlocked);
        }

        @Override
        public CompletableFuture<TraderStateService.UnlockTraderResult> unlockTraderAsync(
                TraderStateService.UnlockTraderRequest req) {
            return CompletableFuture.completedFuture(unlockResult);
        }

        @Override
        public CompletableFuture<Optional<TraderStateService.EncounterCoreResult>> findEncounterResultAsync(
                String encounterId, String expectedRequestFingerprintSha256) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
    }

    static final class FakeAuth implements OperationAuthorizationService {
        volatile long connectionEpoch = CONN_EPOCH;
        volatile long coreControlEpoch = 1L;
        volatile long providerEpoch = 1L;
        volatile AuthorizedOperationToken lastIssued;
        final PrincipalHandle handle = new PrincipalHandle() {};

        @Override
        public PrincipalHandle registerPrincipal(Object pluginInstance) {
            return handle;
        }

        @Override
        public OptionalLong currentConnectionEpoch(UUID playerId) {
            return OptionalLong.of(connectionEpoch);
        }

        @Override
        public long currentCoreControlEpoch() {
            return coreControlEpoch;
        }

        @Override
        public long currentProviderEpoch(String providerId) {
            return providerEpoch;
        }

        @Override
        public void syncNpcAuthority(PrincipalHandle principal, TraderStateService.CoreNpcAuthority authority) {}

        @Override
        public void invalidateProvider(PrincipalHandle principal, String providerId) {}

        @Override
        public AuthorizedOperationToken issueAuthorizedOperationToken(
                PrincipalHandle principal,
                OperationAuthScope scope,
                ExpectedOperationContract contract,
                String providerIdOrNull,
                long expectedProviderEpoch,
                long expectedCoreControlEpoch,
                long ttlMillis) {
            AuthorizedOperationToken token =
                    new AuthorizedOperationToken(
                    scope,
                    contract.kind().name(),
                    contract.idempotencyKey(),
                    contract.playerId(),
                    contract.expectedPayloadHash(),
                    providerIdOrNull,
                    expectedProviderEpoch,
                    expectedCoreControlEpoch,
                    System.currentTimeMillis() + ttlMillis,
                    "test-seal");
            lastIssued = token;
            return token;
        }
    }

    static final class FakeOperations implements OperationService {
        enum ExecMode { COMMITTED, INSUFFICIENT, STOPPED }

        volatile ExecMode execMode = ExecMode.COMMITTED;
        volatile int execCalls = 0;
        volatile OperationInspectionResult.OperationLedgerStatus inspectStatus =
                OperationInspectionResult.OperationLedgerStatus.ABSENT_STILL_POSSIBLE;

        @Override
        public OperationResult executeReward(RewardOperationRequest request) {
            return OperationResult.error(FuguErrorCode.INTERNAL);
        }

        @Override
        public OperationResult getStatus(OperationId operationId) {
            return OperationResult.error(FuguErrorCode.INTERNAL);
        }

        @Override
        public CompletableFuture<OperationExecutionResult> executeSinkEntitlementAsync(
                SinkEntitlementRequest request) {
            execCalls++;
            return CompletableFuture.completedFuture(
                    switch (execMode) {
                        case COMMITTED -> OperationExecutionResult.committed("op-1", "ent-1", false);
                        case INSUFFICIENT -> OperationExecutionResult.insufficientFundsFenced("op-1");
                        case STOPPED -> OperationExecutionResult.stoppedOrStaleBeforeTx();
                    });
        }

        @Override
        public CompletableFuture<OperationExecutionResult> abortUncommittedOperationAsync(
                AbortOperationRequest request) {
            return CompletableFuture.completedFuture(OperationExecutionResult.abortedFenced("op-1", false));
        }

        @Override
        public CompletableFuture<OperationInspectionResult> inspectOperationByIdempotencyKeyAsync(
                OperationInspectionRequest request) {
            OperationInspectionResult result =
                    inspectStatus == OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED
                            ? new OperationInspectionResult(
                                    inspectStatus,
                                    OperationInspectionResult.DeliveryProofStatus.UNCLAIMED_AVAILABLE,
                                    "op-9",
                                    "ent-9",
                                    null,
                                    null)
                            : new OperationInspectionResult(
                                    inspectStatus,
                                    OperationInspectionResult.DeliveryProofStatus.NOT_APPLICABLE,
                                    null,
                                    null,
                                    null,
                                    null);
            return CompletableFuture.completedFuture(result);
        }
    }

    static final class FakeVerifier implements MailboxItemPayloadVerifier {
        volatile MailboxItemPayloadVerifier.AvailableDummyOriginsResult dummyMailResult =
                MailboxItemPayloadVerifier.AvailableDummyOriginsResult.ok(Set.of());

        @Override
        public VerifiedItemPayload verifyItem(ItemVerifyRequest request) {
            String canonical =
                    "{\"id\":\"minecraft:stone\",\"count\":1,\"origin\":\""
                            + request.expectedOriginIdOrEmpty()
                            + "\"}";
            return VerifiedItemPayload.of(
                    3955,
                    request.expectedEquipmentKey(),
                    request.expectedOptionArg(),
                    canonical,
                    Sha256.hexOfUtf8(canonical),
                    "item-seal");
        }

        @Override
        public CompletableFuture<AvailableDummyOriginsResult> inspectAvailableDummyOriginsAsync(
                PlayerId playerId, ControlContext controlContext) {
            return CompletableFuture.completedFuture(dummyMailResult);
        }
    }

    static final class FakeProvider implements TraderEquipmentProvider {
        private final String providerId;
        private final String traderId;
        private final List<EquipmentOffer> offers;
        final AtomicReference<String> lastOrigin = new AtomicReference<>("");

        FakeProvider(String providerId, String traderId, List<EquipmentOffer> offers) {
            this.providerId = providerId;
            this.traderId = traderId;
            this.offers = offers;
        }

        @Override
        public String providerId() {
            return providerId;
        }

        @Override
        public String traderId() {
            return traderId;
        }

        @Override
        public List<EquipmentOffer> catalogOffers() {
            return offers;
        }

        @Override
        public byte[] buildUnitItemBytes(BuildUnitItemRequest request) {
            lastOrigin.set(request.originIdOrEmpty());
            return new byte[] {1, 2, 3};
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Harness
    // ---------------------------------------------------------------------------------------------

    private record Harness(
            EquipmentOrderCoordinator coordinator,
            EquipmentOrderStore store,
            FakeState state,
            FakeAuth auth,
            FakeOperations ops,
            FakeVerifier verifier,
            TrainingDummyLedgerService.PlacedDummySnapshot[] ledgerSnapshot,
            Set<String>[] scannerOrigins,
            boolean[] space) {}

    private enum GateMode {
        TEST_SEAM_OFF,
        PUBLIC_DEFAULT_OPEN,
        SUPPLIER
    }

    private Harness newHarness(List<FakeProvider> providers) {
        // Existing Phase A-E tests run behind the test-only gate-off seam so the internal
        // logic stays exercisable while purchase acceptance is permanently stopped.
        return newHarnessInternal(providers, GateMode.TEST_SEAM_OFF, null);
    }

    private Harness newHarness(List<FakeProvider> providers, boolean gateEnforced) {
        // B-309: gated tests verify the production public 15-arg BooleanSupplier constructor
        // (() -> true = purchases-enabled emergency stop), not the old always-enforced 14-arg.
        return gateEnforced
                ? newHarnessInternal(providers, GateMode.SUPPLIER, () -> true)
                : newHarnessInternal(providers, GateMode.TEST_SEAM_OFF, null);
    }

    private Harness newHarnessWithStopSupplier(
            List<FakeProvider> providers, BooleanSupplier stopSupplier) {
        return newHarnessInternal(providers, GateMode.SUPPLIER, stopSupplier);
    }

    private Harness newHarnessPublicDefault(List<FakeProvider> providers) {
        return newHarnessInternal(providers, GateMode.PUBLIC_DEFAULT_OPEN, null);
    }

    private Harness newHarnessInternal(
            List<FakeProvider> providers, GateMode gateMode, BooleanSupplier stopSupplier) {
        EquipmentOrderStore store =
                new EquipmentOrderStore(tempDir.resolve("equipment-orders.db"));
        TraderEquipmentRegistry registry = new TraderEquipmentRegistry();
        registry.refreshSnapshot(List.copyOf(providers));
        FakeState state = new FakeState();
        FakeAuth auth = new FakeAuth();
        FakeOperations ops = new FakeOperations();
        FakeVerifier verifier = new FakeVerifier();
        var ledgerSnapshot =
                new TrainingDummyLedgerService.PlacedDummySnapshot[] {
                    new TrainingDummyLedgerService.PlacedDummySnapshot(true, false, Set.of())
                };
        @SuppressWarnings("unchecked")
        Set<String>[] scannerOrigins = new Set[] {Set.of()};
        boolean[] space = {true};
        Supplier<PrincipalHandle> principalSupplier = () -> auth.handle;
        Supplier<TraderStateService> stateSupplier = () -> state;
        Supplier<OperationAuthorizationService> authorizationSupplier = () -> auth;
        Supplier<OperationService> operationSupplier = () -> ops;
        Supplier<MailboxItemPayloadVerifier> verifierSupplier = () -> verifier;
        Supplier<TrainingDummyLedgerService> dummyLedgerSupplier =
                () ->
                        new TrainingDummyLedgerService() {
                            @Override
                            public CompletableFuture<
                                            TrainingDummyLedgerService.PlacedDummySnapshot>
                                    inspectPlacedDummyOriginsAsync(UUID playerUuid) {
                                return CompletableFuture.completedFuture(ledgerSnapshot[0]);
                            }
                        };
        EquipmentOrderCoordinator.DummyOriginInventoryScanner inventoryScanner =
                uuid -> scannerOrigins[0];
        EquipmentOrderCoordinator.InventorySpaceChecker inventorySpaceChecker = uuid -> space[0];
        Supplier<ControlContext> controlContextSupplier = () -> CTX;
        EquipmentOrderCoordinator coordinator;
        if (gateMode == GateMode.PUBLIC_DEFAULT_OPEN) {
            // Production default (B-309 reopen): the public 14-arg constructor leaves purchase
            // acceptance open (() -> false).
            coordinator =
                    new EquipmentOrderCoordinator(
                            store,
                            registry,
                            "fugu_coin",
                            principalSupplier,
                            stateSupplier,
                            authorizationSupplier,
                            operationSupplier,
                            verifierSupplier,
                            dummyLedgerSupplier,
                            inventoryScanner,
                            inventorySpaceChecker,
                            controlContextSupplier,
                            false,
                            null);
        } else if (gateMode == GateMode.SUPPLIER) {
            // Production emergency-stop wiring: the public 15-arg BooleanSupplier constructor.
            coordinator =
                    new EquipmentOrderCoordinator(
                            store,
                            registry,
                            "fugu_coin",
                            principalSupplier,
                            stateSupplier,
                            authorizationSupplier,
                            operationSupplier,
                            verifierSupplier,
                            dummyLedgerSupplier,
                            inventoryScanner,
                            inventorySpaceChecker,
                            controlContextSupplier,
                            false,
                            null,
                            stopSupplier);
        } else {
            // Test-only seam: the package-private 15-arg boolean constructor with the gate
            // explicitly off, so existing Phase A-E internal logic stays exercisable.
            coordinator =
                    new EquipmentOrderCoordinator(
                            store,
                            registry,
                            "fugu_coin",
                            principalSupplier,
                            stateSupplier,
                            authorizationSupplier,
                            operationSupplier,
                            verifierSupplier,
                            dummyLedgerSupplier,
                            inventoryScanner,
                            inventorySpaceChecker,
                            controlContextSupplier,
                            false,
                            null,
                            false);
        }
        return new Harness(coordinator, store, state, auth, ops, verifier, ledgerSnapshot, scannerOrigins, space);
    }

    private static FakeProvider loungeProvider() {
        return new FakeProvider(
                "fugu-lounge",
                "blocks",
                List.of(
                        new TraderEquipmentProvider.EquipmentOffer(
                                "EQ:fugu-lounge:billiards",
                                "blocks",
                                "fugu-lounge",
                                150_000L,
                                1,
                                1,
                                "minecraft:dark_oak_slab",
                                "fugu_lounge:billiard_item",
                                false)));
    }

    private static FakeProvider combatProvider() {
        return new FakeProvider(
                "fugu-combat",
                "weapons",
                List.of(
                        new TraderEquipmentProvider.EquipmentOffer(
                                "EQ:fugu-combat:training_dummy",
                                "weapons",
                                "fugu-combat",
                                50_000L,
                                1,
                                1,
                                "minecraft:armor_stand",
                                null,
                                false)));
    }

    private static FakeProvider tvProvider() {
        return new FakeProvider(
                "fugu-tv",
                "blocks",
                List.of(
                        new TraderEquipmentProvider.EquipmentOffer(
                                "EQ:fugu-tv:tv_small_1x1",
                                "blocks",
                                "fugu-tv",
                                500_000L,
                                1,
                                1,
                                "minecraft:polished_blackstone_slab",
                                "fugu_tv:tv_small_1x1",
                                false),
                        new TraderEquipmentProvider.EquipmentOffer(
                                "EQ:fugu-tv:tv_wide_3x2",
                                "blocks",
                                "fugu-tv",
                                1_500_000L,
                                1,
                                1,
                                "minecraft:polished_blackstone_slab",
                                "fugu_tv:tv_wide_3x2",
                                false),
                        new TraderEquipmentProvider.EquipmentOffer(
                                "EQ:fugu-tv:tv_theater_4x3",
                                "blocks",
                                "fugu-tv",
                                3_000_000L,
                                1,
                                1,
                                "minecraft:polished_blackstone_slab",
                                "fugu_tv:tv_theater_4x3",
                                false)));
    }

    private TraderEquipmentService.EquipmentQuoteResult quote(
            EquipmentOrderCoordinator coordinator, UUID player, String providerId, String stableKey) {
        return coordinator
                .createEquipmentQuoteAsync(
                        new TraderEquipmentService.EquipmentQuoteRequest(
                                player, providerId, stableKey, "", "test", CONN_EPOCH, 7L, CTX))
                .join();
    }

    private TraderEquipmentService.EquipmentPurchaseResult commit(
            EquipmentOrderCoordinator coordinator,
            UUID player,
            TraderEquipmentService.EquipmentQuoteResult quote,
            String orderOpId) {
        return coordinator
                .commitEquipmentPurchaseAsync(
                        new TraderEquipmentService.EquipmentPurchaseRequest(
                                player,
                                quote.quoteIdOrNull(),
                                orderOpId,
                                "",
                                "test",
                                quote.priceMinor(),
                                quote.catalogGeneration(),
                                quote.viewEpoch(),
                                CONN_EPOCH,
                                CTX))
                .join();
    }

    // ---------------------------------------------------------------------------------------------
    // Tests
    // ---------------------------------------------------------------------------------------------

    @Test
    void phaseAQuoteThenPhaseBCommitCompletes() {
        Harness h = newHarness(List.of(loungeProvider()));
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            var quote = quote(h.coordinator(), player, "fugu-lounge", "EQ:fugu-lounge:billiards");
            assertTrue(quote.ok(), () -> "quote rejected: " + quote.rejectReasonOrNull());
            var result = commit(h.coordinator(), player, quote, "op-1");
            assertTrue(result.ok(), () -> "commit rejected: " + result.rejectReasonOrNull());
            assertEquals("COMPLETED", result.outcomeCode());
            var order = h.store().findOrderByQuoteId(quote.quoteIdOrNull()).orElseThrow();
            assertEquals("COMPLETED", order.state());
            assertEquals("eq-ord-" + order.orderId(), order.coreIdempotencyKey());
            assertEquals("", order.optionArg());
            // Gate-3 P1-5: the verifier-minted seal is persisted on the quote row.
            assertEquals(
                    "item-seal",
                    h.store().findQuote(quote.quoteIdOrNull()).orElseThrow().itemSealOrNull());
            // Gate-3 P1-4: the charge token binds epochs sampled from the Core getters.
            assertEquals(1L, h.auth().lastIssued.expectedCoreControlEpoch());
            assertEquals(1L, h.auth().lastIssued.expectedProviderEpoch());
        }
    }

    @Test
    void phaseARejectsLockedTrader() {
        Harness h = newHarness(List.of(loungeProvider()));
        var coordinator = h.coordinator();
        try (coordinator) {
            h.state().unlocked = false;
            var quote = quote(h.coordinator(), UUID.randomUUID(), "fugu-lounge", "EQ:fugu-lounge:billiards");
            assertFalse(quote.ok());
            assertEquals(EquipmentRejectReason.TRADER_LOCKED, quote.rejectReasonOrNull());
        }
    }

    @Test
    void commitReplayReturnsExistingOrderAndConflictOnMismatch() {
        Harness h = newHarness(List.of(loungeProvider()));
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            var quote = quote(h.coordinator(), player, "fugu-lounge", "EQ:fugu-lounge:billiards");
            assertTrue(commit(h.coordinator(), player, quote, "op-1").ok());
            var replay = commit(h.coordinator(), player, quote, "op-1");
            assertTrue(replay.ok());
            assertEquals("COMPLETED", replay.outcomeCode());

            var conflict =
                    h.coordinator()
                            .commitEquipmentPurchaseAsync(
                                    new TraderEquipmentService.EquipmentPurchaseRequest(
                                            player,
                                            quote.quoteIdOrNull(),
                                            "op-1",
                                            "tampered",
                                            "test",
                                            quote.priceMinor(),
                                            quote.catalogGeneration(),
                                            quote.viewEpoch(),
                                            CONN_EPOCH,
                                            CTX))
                            .join();
            assertFalse(conflict.ok());
            assertEquals(EquipmentRejectReason.EXISTING_ORDER_CONFLICT, conflict.rejectReasonOrNull());
        }
    }

    @Test
    void insufficientFundsFencesOrder() {
        Harness h = newHarness(List.of(loungeProvider()));
        var coordinator = h.coordinator();
        try (coordinator) {
            h.ops().execMode = FakeOperations.ExecMode.INSUFFICIENT;
            UUID player = UUID.randomUUID();
            var quote = quote(h.coordinator(), player, "fugu-lounge", "EQ:fugu-lounge:billiards");
            var result = commit(h.coordinator(), player, quote, "op-1");
            assertFalse(result.ok());
            assertEquals(EquipmentRejectReason.INSUFFICIENT_FUNDS, result.rejectReasonOrNull());
            assertEquals(
                    "REJECTED_FENCED",
                    h.store().findOrderByQuoteId(quote.quoteIdOrNull()).orElseThrow().state());
        }
    }

    @Test
    void missingItemSealFencesWithoutCoreSubmission() {
        Harness h = newHarness(List.of(loungeProvider()));
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            String quoteId = UUID.randomUUID().toString();
            String orderId = UUID.randomUUID().toString();
            long now = System.currentTimeMillis();
            h.store()
                    .insertQuote(
                            new EquipmentOrderStore.QuoteRow(
                                    quoteId,
                                    player.toString(),
                                    CONN_EPOCH,
                                    "blocks",
                                    "fugu-lounge",
                                    1L,
                                    1L,
                                    7L,
                                    "EQ:fugu-lounge:billiards",
                                    "",
                                    150_000L,
                                    1,
                                    1,
                                    150_000L,
                                    orderId,
                                    "{\"id\":\"minecraft:stone\",\"count\":1}",
                                    "a".repeat(64),
                                    3955,
                                    now,
                                    now + 60_000L,
                                    false,
                                    null,
                                    null));
            var result =
                    h.coordinator()
                            .commitEquipmentPurchaseAsync(
                                    new TraderEquipmentService.EquipmentPurchaseRequest(
                                            player, quoteId, "op-1", "", "test", 150_000L, 1L, 7L,
                                            CONN_EPOCH, CTX))
                            .join();
            assertFalse(result.ok());
            assertEquals(EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED, result.rejectReasonOrNull());
            assertEquals("REJECTED_FENCED", result.outcomeCode());
            assertEquals(0, h.ops().execCalls);
            assertEquals(
                    "REJECTED_FENCED",
                    h.store().findOrderByQuoteId(quoteId).orElseThrow().state());
        }
    }

    @Test
    void phaseCFullInventoryAbortsToFenced() {
        Harness h = newHarness(List.of(loungeProvider()));
        var coordinator = h.coordinator();
        try (coordinator) {
            h.space()[0] = false;
            UUID player = UUID.randomUUID();
            var quote = quote(h.coordinator(), player, "fugu-lounge", "EQ:fugu-lounge:billiards");
            assertTrue(quote.ok());
            var result = commit(h.coordinator(), player, quote, "op-1");
            assertFalse(result.ok());
            assertEquals("REJECTED_FENCED", result.outcomeCode());
            assertEquals(
                    "REJECTED_FENCED",
                    h.store().findOrderByQuoteId(quote.quoteIdOrNull()).orElseThrow().state());
        }
    }

    @Test
    void dummyQuoteBakesReservedOrderOriginAndUnionCapsAtTwo() {
        FakeProvider combat = combatProvider();
        Harness h = newHarness(List.of(combat));
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            var quote =
                    quote(h.coordinator(), player, "fugu-combat", "EQ:fugu-combat:training_dummy");
            assertTrue(quote.ok(), () -> "quote rejected: " + quote.rejectReasonOrNull());
            var result = commit(h.coordinator(), player, quote, "op-1");
            assertTrue(result.ok());
            String expectedOrigin = "order:" + result.orderIdOrNull();
            assertEquals(expectedOrigin, combat.lastOrigin.get());
            var orderRow = h.store().findOrderById(result.orderIdOrNull()).orElseThrow();
            assertTrue(orderRow.canonicalPayloadJson().contains(expectedOrigin));
            var quoteRow = h.store().findQuote(quote.quoteIdOrNull()).orElseThrow();
            assertEquals(quoteRow.canonicalPayloadJson(), orderRow.canonicalPayloadJson());
            assertEquals(quoteRow.payloadSha256(), orderRow.payloadSha256());
        }
    }

    @Test
    void dummyUnionAtCapRejectsQuote() {
        Harness h = newHarness(List.of(combatProvider()));
        var coordinator = h.coordinator();
        try (coordinator) {
            h.ledgerSnapshot()[0] =
                    new TrainingDummyLedgerService.PlacedDummySnapshot(
                            true, false, Set.of("order:placed-1"));
            h.scannerOrigins()[0] = Set.of("legacy-item:root:0:fingerprint");
            var quote =
                    quote(
                            h.coordinator(),
                            UUID.randomUUID(),
                            "fugu-combat",
                            "EQ:fugu-combat:training_dummy");
            assertFalse(quote.ok());
            assertEquals(EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT, quote.rejectReasonOrNull());
        }
    }

    @Test
    void dummyMailDecodeFailureFailsClosed() {
        Harness h = newHarness(List.of(combatProvider()));
        var coordinator = h.coordinator();
        try (coordinator) {
            h.verifier().dummyMailResult =
                    MailboxItemPayloadVerifier.AvailableDummyOriginsResult.decodeFailed("bad payload");
            var quote =
                    quote(
                            h.coordinator(),
                            UUID.randomUUID(),
                            "fugu-combat",
                            "EQ:fugu-combat:training_dummy");
            assertFalse(quote.ok());
            assertEquals(EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT, quote.rejectReasonOrNull());
        }
    }

    @Test
    void tvQuoteBakesReservedOrderOriginWithoutDummyUnionCheck() {
        FakeProvider tv = tvProvider();
        Harness h = newHarness(List.of(tv));
        var coordinator = h.coordinator();
        try (coordinator) {
            // Poison every dummy-union source: if TV were (wrongly) union-checked, Phase A/C
            // would fail closed — TV has no purchase-time cap (limit applies at placement).
            h.ledgerSnapshot()[0] =
                    new TrainingDummyLedgerService.PlacedDummySnapshot(
                            true, false, Set.of("order:placed-1", "order:placed-2"));
            h.scannerOrigins()[0] = Set.of("legacy-item:root:0:fingerprint");
            h.verifier().dummyMailResult =
                    MailboxItemPayloadVerifier.AvailableDummyOriginsResult.decodeFailed("bad payload");

            assertEquals(3, EquipmentOrderCoordinator.TV_STABLE_KEYS.size());
            assertTrue(EquipmentOrderCoordinator.isTvStableKey("EQ:fugu-tv:tv_small_1x1"));
            assertFalse(EquipmentOrderCoordinator.isTvStableKey("EQ:fugu-tv:tv_55x1"));
            assertFalse(EquipmentOrderCoordinator.isTvStableKey("EQ:fugu-lounge:billiards"));

            UUID player = UUID.randomUUID();
            var quote = quote(h.coordinator(), player, "fugu-tv", "EQ:fugu-tv:tv_small_1x1");
            assertTrue(quote.ok(), () -> "quote rejected: " + quote.rejectReasonOrNull());
            assertEquals(
                    "order:"
                            + h.store().findQuote(quote.quoteIdOrNull()).orElseThrow().reservedOrderId(),
                    tv.lastOrigin.get());
            var result = commit(h.coordinator(), player, quote, "op-tv-1");
            assertTrue(result.ok(), () -> "commit rejected: " + result.rejectReasonOrNull());
            assertEquals("COMPLETED", result.outcomeCode());
            assertEquals("order:" + result.orderIdOrNull(), tv.lastOrigin.get());
            var orderRow = h.store().findOrderById(result.orderIdOrNull()).orElseThrow();
            assertTrue(orderRow.canonicalPayloadJson().contains("order:" + result.orderIdOrNull()));

            // The other two TV sizes also receive an order-bound origin at quote time.
            for (String stableKey :
                    List.of("EQ:fugu-tv:tv_wide_3x2", "EQ:fugu-tv:tv_theater_4x3")) {
                var tvQuote = quote(h.coordinator(), player, "fugu-tv", stableKey);
                assertTrue(tvQuote.ok(), () -> stableKey + " rejected: " + tvQuote.rejectReasonOrNull());
                assertEquals(
                        "order:"
                                + h.store()
                                        .findQuote(tvQuote.quoteIdOrNull())
                                        .orElseThrow()
                                        .reservedOrderId(),
                        tv.lastOrigin.get());
            }
        }
    }

    @Test
    void nonDummyNonTvQuoteKeepsEmptyOrigin() {
        FakeProvider lounge = loungeProvider();
        Harness h = newHarness(List.of(lounge));
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            var quote = quote(h.coordinator(), player, "fugu-lounge", "EQ:fugu-lounge:billiards");
            assertTrue(quote.ok(), () -> "quote rejected: " + quote.rejectReasonOrNull());
            assertEquals("", lounge.lastOrigin.get());
            var result = commit(h.coordinator(), player, quote, "op-lounge-1");
            assertTrue(result.ok());
            assertEquals("", lounge.lastOrigin.get());
        }
    }

    @Test
    void recoveryCompletesCommittedAndNeverTouchesManualReview() {
        Harness h = newHarness(List.of(loungeProvider()));
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            // Order 1: CORE_IN_FLIGHT with a foreign owner epoch -> recovery claims & completes.
            var quote1 = quote(h.coordinator(), player, "fugu-lounge", "EQ:fugu-lounge:billiards");
            String order1 = h.store().findQuote(quote1.quoteIdOrNull()).orElseThrow().reservedOrderId();
            h.store()
                    .insertOrderWithQuoteConsumption(
                            manualOrder(order1, quote1.quoteIdOrNull(), player, "CORE_IN_FLIGHT", 999L),
                            System.currentTimeMillis());
            // Order 2 (different SKU slot is impossible — same SKU manual row would block order1's
            // insert via the in-flight index, so use a lounge darts quote row directly).
            String order2 = UUID.randomUUID().toString();
            String quote2 = UUID.randomUUID().toString();
            long now = System.currentTimeMillis();
            h.store()
                    .insertQuote(
                            new EquipmentOrderStore.QuoteRow(
                                    quote2,
                                    player.toString(),
                                    CONN_EPOCH,
                                    "blocks",
                                    "fugu-lounge",
                                    1L,
                                    1L,
                                    7L,
                                    "EQ:fugu-lounge:darts",
                                    "",
                                    500_000L,
                                    1,
                                    1,
                                    500_000L,
                                    order2,
                                    "{}",
                                    "a".repeat(64),
                                    3955,
                                    now,
                                    now + 60_000L,
                                    false,
                                    now,
                                    "test-item-seal"));
            h.store()
                    .insertOrder(
                            manualOrder(
                                    order2,
                                    quote2,
                                    player,
                                    "MANUAL_REVIEW",
                                    999L,
                                    "EQ:fugu-lounge:darts",
                                    500_000L));

            h.ops().inspectStatus =
                    OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED;
            h.coordinator().recoverPendingOnStartupAsync().join();

            var recovered = h.store().findOrderById(order1).orElseThrow();
            assertEquals("COMPLETED", recovered.state());
            assertEquals("op-9", recovered.coreOperationIdOrNull());
            var manual = h.store().findOrderById(order2).orElseThrow();
            assertEquals("MANUAL_REVIEW", manual.state());
            assertEquals(999L, manual.ownerEpoch());
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 受付ba5b2cabc: purchase-acceptance gate on the shared equipment service
    // ---------------------------------------------------------------------------------------------

    @Test
    void gatedQuoteIsRejectedBeforeAnySideEffect() throws Exception {
        FakeProvider combat = combatProvider();
        // gateEnforced=true -> production public 15-arg BooleanSupplier constructor
        // (() -> true, purchases-enabled emergency stop): verifies the gate on the
        // production path, not the test-only boolean seam.
        Harness h = newHarness(List.of(combat), true);
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            long quotesBefore = countTableRows(h.store(), "equipment_quotes");
            long ordersBefore = countTableRows(h.store(), "equipment_orders");
            var quote =
                    quote(h.coordinator(), player, "fugu-combat", "EQ:fugu-combat:training_dummy");
            assertFalse(quote.ok());
            assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, quote.rejectReasonOrNull());
            assertNull(quote.quoteIdOrNull());
            assertEquals(0L, quote.priceMinor());
            assertEquals(7L, quote.viewEpoch());
            assertEquals(
                    "",
                    combat.lastOrigin.get(),
                    "no provider item build may run behind the gate");
            assertEquals(quotesBefore, countTableRows(h.store(), "equipment_quotes"));
            assertEquals(ordersBefore, countTableRows(h.store(), "equipment_orders"));
            assertNull(h.auth().lastIssued, "no auth token may be issued behind the gate");
            assertEquals(0, h.ops().execCalls);
        }
    }

    @Test
    void gatedCommitIsRejectedAndPreservesQuoteAndExistingOrder() throws Exception {
        // gateEnforced=true -> production public 15-arg BooleanSupplier constructor
        // (() -> true, purchases-enabled emergency stop): verifies the gate on the
        // production path, not the test-only boolean seam.
        Harness h = newHarness(List.of(loungeProvider()), true);
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            // A valid, unconsumed, sealed quote planted directly in the store.
            String quoteId = UUID.randomUUID().toString();
            insertDirectQuote(
                    h.store(), quoteId, UUID.randomUUID().toString(), player,
                    "EQ:fugu-lounge:billiards", 150_000L);
            // An existing MANUAL_REVIEW order (different SKU slot) with its consumed quote.
            String existingQuoteId = UUID.randomUUID().toString();
            String existingOrderId = UUID.randomUUID().toString();
            insertDirectQuote(
                    h.store(), existingQuoteId, existingOrderId, player,
                    "EQ:fugu-lounge:darts", 500_000L);
            h.store()
                    .insertOrderWithQuoteConsumption(
                            manualOrder(
                                    existingOrderId,
                                    existingQuoteId,
                                    player,
                                    "MANUAL_REVIEW",
                                    999L,
                                    "EQ:fugu-lounge:darts",
                                    500_000L),
                            System.currentTimeMillis());
            var existingOrderBefore = h.store().findOrderById(existingOrderId).orElseThrow();
            var existingQuoteBefore = h.store().findQuote(existingQuoteId).orElseThrow();
            long ordersBefore = countTableRows(h.store(), "equipment_orders");

            // Valid quoteId: gate refuses before consumption/order/charge/delivery.
            var result =
                    h.coordinator()
                            .commitEquipmentPurchaseAsync(
                                    new TraderEquipmentService.EquipmentPurchaseRequest(
                                            player,
                                            quoteId,
                                            "op-gated-1",
                                            "",
                                            "test",
                                            150_000L,
                                            1L,
                                            7L,
                                            CONN_EPOCH,
                                            CTX))
                            .join();
            assertFalse(result.ok());
            assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, result.rejectReasonOrNull());
            assertEquals("PURCHASES_DISABLED", result.outcomeCode());
            assertNull(result.orderIdOrNull());

            // Unknown quoteId: same gate refusal (never QUOTE_REQUIRED_OR_EXPIRED).
            var bogus =
                    h.coordinator()
                            .commitEquipmentPurchaseAsync(
                                    new TraderEquipmentService.EquipmentPurchaseRequest(
                                            player, "nonexistent-quote", "op-gated-2", "", "test",
                                            150_000L, 1L, 7L, CONN_EPOCH, CTX))
                            .join();
            assertFalse(bogus.ok());
            assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, bogus.rejectReasonOrNull());
            assertEquals("PURCHASES_DISABLED", bogus.outcomeCode());

            // Existing order's quoteId: gate refuses before replay lookup; row stays untouched.
            var replay =
                    h.coordinator()
                            .commitEquipmentPurchaseAsync(
                                    new TraderEquipmentService.EquipmentPurchaseRequest(
                                            player,
                                            existingQuoteId,
                                            "client-" + existingOrderId,
                                            "",
                                            "test",
                                            500_000L,
                                            1L,
                                            7L,
                                            CONN_EPOCH,
                                            CTX))
                            .join();
            assertFalse(replay.ok());
            assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, replay.rejectReasonOrNull());

            var quoteAfter = h.store().findQuote(quoteId).orElseThrow();
            assertNull(quoteAfter.consumedAtMsOrNull(), "valid quote must stay unconsumed");
            assertFalse(quoteAfter.revoked());
            assertTrue(h.store().findOrderByQuoteId(quoteId).isEmpty());
            assertEquals(ordersBefore, countTableRows(h.store(), "equipment_orders"));
            assertEquals(
                    existingOrderBefore, h.store().findOrderById(existingOrderId).orElseThrow());
            assertEquals(existingQuoteBefore, h.store().findQuote(existingQuoteId).orElseThrow());
            assertNull(h.auth().lastIssued, "no auth token may be issued behind the gate");
            assertEquals(0, h.ops().execCalls);
        }
    }

    @Test
    void gatedRecoveryStillCompletesAndNeverTouchesManualReview() {
        // gateEnforced=true -> production public 15-arg BooleanSupplier constructor
        // (() -> true, purchases-enabled emergency stop): verifies the gate on the
        // production path, not the test-only boolean seam.
        Harness h = newHarness(List.of(loungeProvider()), true);
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            String quote1 = UUID.randomUUID().toString();
            String order1 = UUID.randomUUID().toString();
            insertDirectQuote(
                    h.store(), quote1, order1, player, "EQ:fugu-lounge:billiards", 150_000L);
            h.store()
                    .insertOrderWithQuoteConsumption(
                            manualOrder(order1, quote1, player, "CORE_IN_FLIGHT", 999L),
                            System.currentTimeMillis());
            String quote2 = UUID.randomUUID().toString();
            String order2 = UUID.randomUUID().toString();
            insertDirectQuote(
                    h.store(), quote2, order2, player, "EQ:fugu-lounge:darts", 500_000L);
            h.store()
                    .insertOrder(
                            manualOrder(
                                    order2,
                                    quote2,
                                    player,
                                    "MANUAL_REVIEW",
                                    999L,
                                    "EQ:fugu-lounge:darts",
                                    500_000L));
            var manualBefore = h.store().findOrderById(order2).orElseThrow();

            h.ops().inspectStatus =
                    OperationInspectionResult.OperationLedgerStatus.COMMITTED_VERIFIED;
            h.coordinator().recoverPendingOnStartupAsync().join();

            var recovered = h.store().findOrderById(order1).orElseThrow();
            assertEquals("COMPLETED", recovered.state());
            assertEquals("op-9", recovered.coreOperationIdOrNull());
            assertEquals(manualBefore, h.store().findOrderById(order2).orElseThrow());
        }
    }

    @Test
    void public14ConstructorDefaultsToReopenAndCompletesQuoteAndPurchase() {
        // B-309: the public 14-arg constructor defaults to reopened acceptance (() -> false),
        // so a quote and its commit complete on the production path.
        Harness h = newHarnessPublicDefault(List.of(loungeProvider()));
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            var quote = quote(h.coordinator(), player, "fugu-lounge", "EQ:fugu-lounge:billiards");
            assertTrue(
                    quote.ok(),
                    () -> "public 14-arg quote must reopen: " + quote.rejectReasonOrNull());
            var result = commit(h.coordinator(), player, quote, "op-public-default-1");
            assertTrue(
                    result.ok(),
                    () -> "public 14-arg commit must reopen: " + result.rejectReasonOrNull());
            assertEquals("COMPLETED", result.outcomeCode());
        }
    }

    @Test
    void throwingStopSupplierFailsClosedWithoutSideEffects() throws Exception {
        // B-309: a throwing purchaseAcceptanceStopSupplier fails closed (PURCHASES_DISABLED)
        // before any quote row, item build, token issuance, or Core execution.
        Harness h =
                newHarnessWithStopSupplier(
                        List.of(loungeProvider()),
                        () -> {
                            throw new IllegalStateException("stop supplier failure");
                        });
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            long quotesBefore = countTableRows(h.store(), "equipment_quotes");
            long ordersBefore = countTableRows(h.store(), "equipment_orders");
            var quote = quote(h.coordinator(), player, "fugu-lounge", "EQ:fugu-lounge:billiards");
            assertFalse(quote.ok());
            assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, quote.rejectReasonOrNull());
            assertEquals(quotesBefore, countTableRows(h.store(), "equipment_quotes"));
            assertEquals(ordersBefore, countTableRows(h.store(), "equipment_orders"));
            assertNull(h.auth().lastIssued);
            assertEquals(0, h.ops().execCalls);
        }
    }

    @Test
    void nullStopSupplierFailsClosed() {
        // B-309: a null purchaseAcceptanceStopSupplier fails closed on the public 15-arg path.
        Harness h = newHarnessWithStopSupplier(List.of(loungeProvider()), null);
        var coordinator = h.coordinator();
        try (coordinator) {
            UUID player = UUID.randomUUID();
            var quote = quote(h.coordinator(), player, "fugu-lounge", "EQ:fugu-lounge:billiards");
            assertFalse(quote.ok());
            assertEquals(EquipmentRejectReason.PURCHASES_DISABLED, quote.rejectReasonOrNull());
            assertEquals(0, h.ops().execCalls);
        }
    }

    @Test
    void genericRecursiveCollectorWalksNestedContainers() {
        // Tokens stand in for ItemStacks: root:a contains b (dummy, origin o-1) and c (container
        // holding d, a dummy without explicit origin -> legacy fallback via extractor).
        record Node(String name, List<Node> children, String origin) {}
        Node d = new Node("d", List.of(), "");
        Node c = new Node("c", List.of(d), null);
        Node b = new Node("b", List.of(), "o-1");
        Node a = new Node("a", List.of(b, c), null);
        Set<String> origins =
                EquipmentOrderCoordinator.collectDummyOriginsRecursive(
                        List.of(a),
                        (node, path) -> {
                            if (node.origin() != null && !node.origin().isBlank()) {
                                return node.origin();
                            }
                            return "d".equals(node.name()) ? "legacy-item:" + path + ":fp" : null;
                        },
                        Node::children);
        assertEquals(2, origins.size());
        assertTrue(origins.contains("o-1"));
        assertTrue(origins.stream().anyMatch(o -> o.startsWith("legacy-item:")));
    }

    private static long countTableRows(EquipmentOrderStore store, String table) throws Exception {
        // {@code table} is always a fixed literal at the call sites below.
        try (Connection conn =
                        DriverManager.getConnection(
                                "jdbc:sqlite:" + store.dbFile().toAbsolutePath());
                Statement statement = conn.createStatement();
                ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            assertTrue(rs.next());
            return rs.getLong(1);
        }
    }

    private static void insertDirectQuote(
            EquipmentOrderStore store,
            String quoteId,
            String orderId,
            UUID player,
            String skuKey,
            long priceMinor) {
        long now = System.currentTimeMillis();
        store.insertQuote(
                new EquipmentOrderStore.QuoteRow(
                        quoteId,
                        player.toString(),
                        CONN_EPOCH,
                        "blocks",
                        "fugu-lounge",
                        1L,
                        1L,
                        7L,
                        skuKey,
                        "",
                        priceMinor,
                        1,
                        1,
                        priceMinor,
                        orderId,
                        "{\"id\":\"minecraft:stone\",\"count\":1}",
                        "a".repeat(64),
                        3955,
                        now,
                        now + 60_000L,
                        false,
                        null,
                        "test-item-seal"));
    }

    private EquipmentOrderStore.OrderRow manualOrder(
            String orderId, String quoteId, UUID player, String state, long ownerEpoch) {
        return manualOrder(orderId, quoteId, player, state, ownerEpoch, "EQ:fugu-lounge:billiards", 150_000L);
    }

    private EquipmentOrderStore.OrderRow manualOrder(
            String orderId,
            String quoteId,
            UUID player,
            String state,
            long ownerEpoch,
            String skuKey,
            long priceMinor) {
        long now = System.currentTimeMillis();
        return new EquipmentOrderStore.OrderRow(
                orderId,
                quoteId,
                "client-" + orderId,
                player.toString(),
                "blocks",
                "fugu-lounge",
                1L,
                1L,
                7L,
                skuKey,
                "",
                1,
                1,
                priceMinor,
                "eq-ord-" + orderId,
                "{\"id\":\"minecraft:stone\",\"count\":1}",
                "a".repeat(64),
                "b".repeat(64),
                "c".repeat(64),
                state,
                ownerEpoch,
                null,
                null,
                null,
                now,
                now);
    }
}
