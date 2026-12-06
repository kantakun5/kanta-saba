package dev.fugu.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TradeSettlementAndStorageTest {
    @TempDir Path temp;

    private static final ControlContext CTX = new ControlContext(new DeploymentId("dep-test"), 1L);
    private static final UUID TREASURY = UUID.fromString(TaxSplit.DEFAULT_TREASURY_UUID);

    @Test
    void taxPercentClampAndAttemptKeysAndOpenPolicy() {
        assertEquals(0, TradeLogic.clampTaxPercent(-10));
        assertEquals(100, TradeLogic.clampTaxPercent(250));
        assertEquals(2, TradeLogic.clampTaxPercent(2));
        assertEquals(Long.MAX_VALUE, TradeLogic.taxMinor(Long.MAX_VALUE, 100));

        UUID sid = UUID.randomUUID();
        String k1 = TradeLogic.idempotencyKey(sid, 1L, "hold-left-net");
        String k2 = TradeLogic.idempotencyKey(sid, 2L, "hold-left-net");
        assertNotEquals(k1, k2);
        assertTrue(k1.contains("-a1-"));
        assertTrue(k2.contains("-a2-"));

        assertEquals(
                TradeLogic.OpenAction.OPEN_NOW,
                TradeLogic.decideTradeStart(false, true, false, false, false, false, false, "CRAFTING"));
        assertEquals(
                TradeLogic.OpenAction.SEND_INVITE,
                TradeLogic.decideTradeStart(false, true, false, false, false, false, false, "CHEST"));
        assertEquals(
                TradeLogic.OpenAction.REJECT_DEAD_TARGET,
                TradeLogic.decideTradeStart(false, true, true, false, false, false, false, "CRAFTING"));
        assertEquals(
                TradeLogic.OpenAction.REJECT_DEAD_SELF,
                TradeLogic.decideTradeStart(true, true, false, false, false, false, false, "CRAFTING"));
        assertEquals(
                TradeLogic.OpenAction.REJECT_COOLDOWN,
                TradeLogic.decideTradeStart(false, true, false, false, false, false, true, "CRAFTING"));
    }

    @Test
    void recoveryDecisionsAndCoreActiveRequirement() {
        assertEquals(
                TradeLogic.RecoveryAction.MIGRATE_CAPTURED_TO_PENDING,
                TradeLogic.decideRecovery(TradeSession.Phase.CAPTURED, true, true, true, true));
        assertEquals(
                TradeLogic.RecoveryAction.RESUME_SETTLE,
                TradeLogic.decideRecovery(TradeSession.Phase.PARTIAL_CAPTURED, true, false, true, true));
        assertEquals(
                TradeLogic.RecoveryAction.RESUME_SETTLE,
                TradeLogic.decideRecovery(TradeSession.Phase.SETTLING, false, false, true, true));
        assertEquals(
                TradeLogic.RecoveryAction.ROLLBACK_AND_CANCEL,
                TradeLogic.decideRecovery(TradeSession.Phase.SETTLING, false, false, true, false));

        assertTrue(
                TradeLogic.recoveryRequiresCoreActive(
                        TradeSession.Phase.SETTLING, false, false, false, 0, 0, 0, 0));
        assertTrue(
                TradeLogic.recoveryRequiresCoreActive(
                        TradeSession.Phase.PARTIAL_CAPTURED, false, false, false, 0, 0, 0, 0));
        assertFalse(
                TradeLogic.recoveryRequiresCoreActive(
                        TradeSession.Phase.CAPTURED, false, true, true, 10, 10, 0, 0));
    }

    @Test
    void rightTaxHoldFailureRollsBackAllLeftHoldsWithoutTaxCollection() {
        Logger logger = Logger.getLogger("TradeTest");
        FakeCurrencyService currency = new FakeCurrencyService();
        UUID left = UUID.randomUUID();
        UUID right = UUID.randomUUID();
        currency.balances.put(left, 10_000L);
        currency.balances.put(right, 9_800L); // short of 10_000 needed for net+tax

        TradePersistence persistence = new TradePersistence(temp.toFile(), logger);
        TradeEconomy economy =
                new TradeEconomy(
                        logger, "fugu_coin", 2, 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AtomicReference<String> aborted = new AtomicReference<>();
        TradeSettlementEngine engine =
                new TradeSettlementEngine(
                        economy, Runnable::run, Runnable::run, logger, port(persistence, aborted, null, null));

        TradeSession session = new TradeSession(UUID.randomUUID(), left, "L", right, "R");
        session.setCoins(left, 10_000L);
        session.setCoins(right, 10_000L);
        session.beginSettleAttempt(2, CTX.controlEpoch());
        persistence.save(session);

        assertFalse(engine.run(session, CTX, false).join());
        assertEquals(TradeSession.Phase.OFFERING, session.phase());
        assertNotNull(aborted.get());
        assertEquals(0, currency.sinkCalls);
        assertEquals(0, currency.captureCalls);
        assertTrue(currency.openHolds.isEmpty(), "all holds must be rolled back");
        assertEquals(10_000L, currency.balances.get(left));
        assertEquals(9_800L, currency.balances.get(right));
    }

    @Test
    void rightTaxFailureAfterLeftTaxSuccessRefundsLeftTaxAndReleasesAllHolds() {
        Logger logger = Logger.getLogger("TradeTest");
        UUID left = UUID.randomUUID();
        UUID right = UUID.randomUUID();
        FakeCurrencyService currency =
                new FakeCurrencyService() {
                    @Override
                    public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
                        if (request.playerId().value().equals(right.toString())) {
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
                        }
                        return super.postSinkChargeAsync(request);
                    }
                };
        currency.balances.put(left, 10_000L);
        currency.balances.put(right, 10_000L);
        currency.balances.put(TREASURY, 0L);

        TradePersistence persistence = new TradePersistence(temp.toFile(), logger);
        TradeEconomy economy =
                new TradeEconomy(
                        logger, "fugu_coin", 2, 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AtomicReference<String> aborted = new AtomicReference<>();
        TradeSettlementEngine engine =
                new TradeSettlementEngine(
                        economy, Runnable::run, Runnable::run, logger, port(persistence, aborted, null, null));

        TradeSession session = new TradeSession(UUID.randomUUID(), left, "L", right, "R");
        session.setCoins(left, 10_000L);
        session.setCoins(right, 10_000L);
        session.beginSettleAttempt(2, CTX.controlEpoch());
        persistence.save(session);

        assertFalse(engine.run(session, CTX, false).join());
        assertEquals(TradeSession.Phase.OFFERING, session.phase());
        assertNotNull(aborted.get());
        assertTrue(currency.openHolds.isEmpty());
        assertEquals(10_000L, currency.balances.get(left), "left tax must be refunded");
        assertEquals(10_000L, currency.balances.get(right));
        assertEquals(0L, currency.balances.get(TREASURY), "treasury must not keep failed trade tax");

        // Retrying a second attempt uses a2 keys and succeeds when sink recovers
        FakeCurrencyService cleanCurrency = new FakeCurrencyService();
        cleanCurrency.balances.putAll(currency.balances);
        TradeSettlementEngine cleanEngine =
                new TradeSettlementEngine(
                        new TradeEconomy(
                                logger,
                                "fugu_coin",
                                2,
                                50,
                                TREASURY,
                                () -> Optional.of(cleanCurrency),
                                () -> Optional.of(CTX)),
                        Runnable::run,
                        Runnable::run,
                        logger,
                        port(persistence, new AtomicReference<>(), null, null));
        long attempt2 = session.beginSettleAttempt(2, CTX.controlEpoch());
        assertEquals(2L, attempt2);
        assertTrue(cleanEngine.run(session, CTX, false).join());
    }

    @Test
    void zeroTaxSettlementTransfersFullAmountWithZeroTreasuryAndZeroSink() {
        Logger logger = Logger.getLogger("TradeZeroTaxTest");
        FakeCurrencyService currency = new FakeCurrencyService();
        UUID left = UUID.randomUUID();
        UUID right = UUID.randomUUID();
        currency.balances.put(left, 10_000L);
        currency.balances.put(right, 5_000L);
        currency.balances.put(TREASURY, 0L);

        TradePersistence persistence = new TradePersistence(temp.toFile(), logger);
        TradeEconomy economy =
                new TradeEconomy(
                        logger, "fugu_coin", 2, 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AtomicReference<TradeLogic.SettlePlan> capturedPlan = new AtomicReference<>();
        TradeSettlementEngine engine =
                new TradeSettlementEngine(
                        economy, Runnable::run, Runnable::run, logger, port(persistence, new AtomicReference<>(), null, capturedPlan));

        TradeSession session = new TradeSession(UUID.randomUUID(), left, "L", right, "R");
        session.setCoins(left, 10_000L);
        session.setCoins(right, 0L);
        session.beginSettleAttempt(TradeLogic.DEFAULT_TAX_PERCENT, CTX.controlEpoch());
        persistence.save(session);

        assertTrue(engine.run(session, CTX, false).join());
        assertNotNull(capturedPlan.get());
        assertEquals(0L, capturedPlan.get().leftTax());
        assertEquals(10_000L, capturedPlan.get().leftNet());
        assertEquals(0L, currency.balances.get(left));
        assertEquals(15_000L, currency.balances.get(right));
        assertEquals(0L, currency.balances.get(TREASURY));
        assertEquals(0, currency.sinkCalls);
        assertTrue(currency.openHolds.isEmpty());
    }

    @Test
    void partialCapturePreservesStateAndResumesWithoutDoubleCharge() {
        Logger logger = Logger.getLogger("TradeTest");
        UUID left = UUID.randomUUID();
        UUID right = UUID.randomUUID();
        FakeCurrencyService currency =
                new FakeCurrencyService() {
                    boolean failRightCap = true;

                    @Override
                    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                        if (failRightCap && request.idempotencyKey().value().endsWith("-cap-right")) {
                            failRightCap = false;
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
                        }
                        return super.captureHoldAsync(request);
                    }
                };
        currency.balances.put(left, 10_000L);
        currency.balances.put(right, 5_000L);
        currency.balances.put(TREASURY, 0L);

        TradePersistence persistence = new TradePersistence(temp.toFile(), logger);
        TradeEconomy economy =
                new TradeEconomy(
                        logger, "fugu_coin", 2, 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AtomicReference<String> partialMsg = new AtomicReference<>();
        AtomicReference<TradeLogic.SettlePlan> capturedPlan = new AtomicReference<>();
        TradeSettlementEngine engine =
                new TradeSettlementEngine(
                        economy,
                        Runnable::run,
                        Runnable::run,
                        logger,
                        port(persistence, new AtomicReference<>(), partialMsg, capturedPlan));

        TradeSession session = new TradeSession(UUID.randomUUID(), left, "L", right, "R");
        session.setCoins(left, 10_000L);
        session.setCoins(right, 5_000L);
        session.beginSettleAttempt(2, CTX.controlEpoch());
        persistence.save(session);

        assertFalse(engine.run(session, CTX, false).join());
        assertEquals(TradeSession.Phase.PARTIAL_CAPTURED, session.phase());
        assertFalse(TradeLogic.canCancel(session.phase()));
        assertTrue(session.leftCaptured());
        assertFalse(session.rightCaptured());
        assertNotNull(partialMsg.get());
        assertNull(capturedPlan.get());

        // Reload from persistence to simulate restart, then resume to completion
        TradePersistence reloadedStore = new TradePersistence(temp.toFile(), logger);
        List<TradeSession> loaded = reloadedStore.loadAll();
        assertEquals(1, loaded.size());
        TradeSession resumed = loaded.get(0);
        assertEquals(TradeSession.Phase.PARTIAL_CAPTURED, resumed.phase());
        assertTrue(resumed.leftCaptured());
        assertFalse(resumed.rightCaptured());

        assertTrue(engine.run(resumed, CTX, true).join());
        assertNotNull(capturedPlan.get());
        // Left: -10000 + 4900 = 4900; Right: -5000 + 9800 = 9800; Treasury: 100 + 50 = 150
        assertEquals(4_900L, currency.balances.get(left));
        assertEquals(9_800L, currency.balances.get(right));
        assertEquals(150L, currency.balances.get(TREASURY));
    }

    @Test
    void pendingStorePersistsBeforeDeliveryAndAtomicSavePreservesCorrupt() throws Exception {
        Logger logger = Logger.getLogger("TradePendingTest");
        TradePendingStore store = new TradePendingStore(temp.toFile(), logger);
        UUID player = UUID.randomUUID();
        assertTrue(store.enqueueRawBatch(Map.of(player, List.of("itemA", "itemB"))));
        assertEquals(2, store.size(player));

        Path pendingFile = temp.resolve("pending-items.yml");
        assertTrue(Files.exists(pendingFile));
        assertFalse(Files.exists(temp.resolve("pending-items.yml.tmp")));

        // Verify file on disk is cleared BEFORE delivery callback executes, and leftover re-enqueues
        int delivered =
                store.deliverRaw(
                        player,
                        items -> {
                            try {
                                String diskDuringCallback = Files.readString(pendingFile, StandardCharsets.UTF_8);
                                assertFalse(diskDuringCallback.contains("itemA"));
                            } catch (Exception ex) {
                                throw new RuntimeException(ex);
                            }
                            assertEquals(List.of("itemA", "itemB"), items);
                            return new TradePendingStore.DeliverOutcome(1, List.of("itemB"));
                        });
        assertEquals(1, delivered);
        assertEquals(List.of("itemB"), store.encodedSnapshot(player));

        // Corrupt file is preserved rather than silently lost
        Files.writeString(pendingFile, "bad:\n  - [unclosed\n", StandardCharsets.UTF_8);
        TradePendingStore reloaded = new TradePendingStore(temp.toFile(), logger);
        assertEquals(0, reloaded.size(player));
        try (var list = Files.list(temp)) {
            assertTrue(list.anyMatch(p -> p.getFileName().toString().startsWith("pending-items.yml.corrupt-")));
        }
    }

    @Test
    void bagPdcDetectedDirectlyWithoutPluginRunning() {
        PersistentDataContainerView bagPdc = pdcWith("fugu:bag_instance");
        PersistentDataContainerView plainPdc = pdcWith("other:key");
        assertTrue(BagSoftDep.hasBagPdc(bagPdc));
        assertFalse(BagSoftDep.hasBagPdc(plainPdc));
        assertFalse(BagSoftDep.hasBagPdc((PersistentDataContainerView) null));
    }

    @Test
    void deferredBootRecoveryPreservesPersistedSessionUntilCoreActive() {
        Logger logger = Logger.getLogger("TradeBootDeferTest");
        TradePersistence store = new TradePersistence(temp.toFile(), logger);
        UUID left = UUID.randomUUID();
        UUID right = UUID.randomUUID();
        TradeSession session = new TradeSession(UUID.randomUUID(), left, "L", right, "R");
        session.setCoins(left, 5_000L);
        session.setCoins(right, 3_000L);
        session.beginSettleAttempt(2, CTX.controlEpoch());
        assertTrue(store.save(session));

        // Core inactive during boot: recovery requires Core ACTIVE, so session stays in sessions.yml
        TradePersistence bootReload = new TradePersistence(temp.toFile(), logger);
        List<TradeSession> reloaded = bootReload.loadAll();
        assertEquals(1, reloaded.size());
        TradeSession pendingBoot = reloaded.get(0);
        assertEquals(TradeSession.Phase.SETTLING, pendingBoot.phase());
        assertTrue(
                TradeLogic.recoveryRequiresCoreActive(
                        pendingBoot.phase(),
                        pendingBoot.hasAnyHold(),
                        pendingBoot.leftTaxDone(),
                        pendingBoot.rightTaxDone(),
                        pendingBoot.leftTaxTreasuryPaid(),
                        pendingBoot.leftTaxBurned(),
                        pendingBoot.rightTaxTreasuryPaid(),
                        pendingBoot.rightTaxBurned()));
        assertEquals(1, bootReload.loadAll().size(), "sessions.yml must not be deleted while deferred");
    }

    @Test
    void oneSidedCoinTradeCrashBeforeLeftCapturedSaveNeverMisRollsBackCapturedHold() {
        Logger logger = Logger.getLogger("TradeOneSideTest");
        UUID left = UUID.randomUUID();
        UUID right = UUID.randomUUID();
        AtomicReference<TradeSession> sessionRef = new AtomicReference<>();
        FakeCurrencyService currency =
                new FakeCurrencyService() {
                    boolean simulatedCrash = true;

                    @Override
                    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                        CompletableFuture<PostingResult> res = super.captureHoldAsync(request);
                        if (simulatedCrash && request.idempotencyKey().value().endsWith("-cap-left")) {
                            simulatedCrash = false;
                            // Simulate transient failure right after cap-left commits in SQLite (before leftCaptured saves)
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
                        }
                        return res;
                    }
                };
        currency.balances.put(left, 10_000L);
        currency.balances.put(right, 0L);
        currency.balances.put(TREASURY, 0L);

        TradePersistence persistence = new TradePersistence(temp.toFile(), logger);
        FakeOperationService ops = new FakeOperationService(currency);
        TradeEconomy economy =
                new TradeEconomy(
                        logger,
                        "fugu_coin",
                        2,
                        50,
                        TREASURY,
                        () -> Optional.of(currency),
                        () -> Optional.of(CTX),
                        () -> Optional.of(ops));
        TradeSettlementEngine engine =
                new TradeSettlementEngine(
                        economy,
                        Runnable::run,
                        Runnable::run,
                        logger,
                        port(persistence, new AtomicReference<>(), new AtomicReference<>(), new AtomicReference<>()));

        TradeSession session = new TradeSession(UUID.randomUUID(), left, "L", right, "R");
        session.setCoins(left, 10_000L);
        session.setCoins(right, 0L); // One-sided coin trade like tax.mjs!
        session.beginSettleAttempt(2, CTX.controlEpoch());
        persistence.save(session);
        sessionRef.set(session);

        assertFalse(engine.run(session, CTX, false).join());
        // Both 0-tax rightTaxDone and capturePhaseStarted must be persisted before Step 3 capture ran
        assertTrue(session.leftTaxDone());
        assertTrue(session.rightTaxDone());
        assertTrue(session.capturePhaseStarted());
        assertFalse(currency.openHolds.containsKey(session.leftHoldOp()));
        assertFalse(
                economy.isHoldConfirmedReleased("hold-1"),
                "COMMITTED hold absent from openHolds must NEVER be classified as RELEASED");

        // Reload from disk (simulating reboot crash): must RESUME_SETTLE, NEVER ROLLBACK_AND_CANCEL
        TradeSession reloaded = new TradePersistence(temp.toFile(), logger).loadAll().get(0);
        assertTrue(reloaded.capturePhaseStarted());
        assertEquals(
                TradeLogic.RecoveryAction.RESUME_SETTLE,
                TradeLogic.decideRecovery(
                        reloaded.phase(),
                        reloaded.leftCaptured(),
                        reloaded.rightCaptured(),
                        reloaded.leftTaxDone(),
                        reloaded.rightTaxDone(),
                        reloaded.capturePhaseStarted()));
        // Verify even with missing leftTaxDone/rightTaxDone flags, capturePhaseStarted forces RESUME_SETTLE
        assertEquals(
                TradeLogic.RecoveryAction.RESUME_SETTLE,
                TradeLogic.decideRecovery(
                        TradeSession.Phase.SETTLING, false, false, true, false, true));

        AtomicReference<TradeLogic.SettlePlan> planRef = new AtomicReference<>();
        TradeSettlementEngine resumeEngine =
                new TradeSettlementEngine(
                        economy, Runnable::run, Runnable::run, logger, port(persistence, new AtomicReference<>(), null, planRef));
        assertTrue(resumeEngine.run(reloaded, CTX, true).join());
        assertNotNull(planRef.get());
        assertEquals(9_800L, currency.balances.get(right));
        assertEquals(100L, currency.balances.get(TREASURY));
    }

    @Test
    void pendingStoreFitSelectorSkipsFullInventoryAndRestoresOnException() throws Exception {
        Logger logger = Logger.getLogger("TradePendingFitTest");
        // Pure virtual slot-fit check: 1 slot with 32 gems (max 64) + 1 empty slot
        record StackSpec(String kind, int amount, int max) {}
        StackSpec[] storage = new StackSpec[] {new StackSpec("gem", 32, 64), null};
        List<StackSpec> queue =
                List.of(
                        new StackSpec("gem", 40, 64), // fits: 32 in slot0 + 8 in slot1
                        new StackSpec("sword", 1, 1), // does NOT fit: both slots occupied
                        new StackSpec("gem", 20, 64)); // fits: 20 into remaining 56 space in slot1
        List<Integer> picked =
                TradeLogic.selectFittableIndices(
                        storage,
                        queue,
                        s -> s == null || s.amount() <= 0,
                        (a, b) -> a != null && b != null && a.kind().equals(b.kind()),
                        StackSpec::amount,
                        StackSpec::max);
        assertEquals(List.of(0, 2), picked);
        assertEquals(
                List.of(),
                TradeLogic.selectFittableIndices(
                        new StackSpec[] {new StackSpec("sword", 1, 1)},
                        List.of(new StackSpec("gem", 1, 64)),
                        s -> s == null,
                        (a, b) -> a.kind().equals(b.kind()),
                        StackSpec::amount,
                        StackSpec::max));

        TradePendingStore store = new TradePendingStore(temp.toFile(), logger);
        UUID player = UUID.randomUUID();
        assertTrue(store.enqueueRawBatch(Map.of(player, List.of("item1", "item2"))));
        Path file = temp.resolve("pending-items.yml");
        String initialDisk = Files.readString(file, StandardCharsets.UTF_8);

        // Empty selection must NOT touch pending-items.yml on disk at all
        int zero =
                store.deliverSelectedRaw(
                        player,
                        items -> List.of(),
                        items -> {
                            throw new AssertionError("deliverFn must not run when nothing fits");
                        });
        assertEquals(0, zero);
        assertEquals(initialDisk, Files.readString(file, StandardCharsets.UTF_8));

        // RuntimeException inside deliverFn must restore removed items safely to disk
        int failed =
                store.deliverSelectedRaw(
                        player,
                        items -> List.of(0),
                        items -> {
                            throw new IllegalStateException("simulated inventory failure");
                        });
        assertEquals(0, failed);
        assertEquals(List.of("item1", "item2"), store.encodedSnapshot(player));
        assertTrue(Files.readString(file, StandardCharsets.UTF_8).contains("item1"));
    }

    @Test
    void rollbackReleasesStuckTreasuryHoldAndPreservesBootCancelIntentAcrossRetries() {
        Logger logger = Logger.getLogger("TradeTreasuryRollbackTest");
        UUID left = UUID.randomUUID();
        UUID right = UUID.randomUUID();
        FakeCurrencyService currency =
                new FakeCurrencyService() {
                    boolean failRightTax = true;

                    @Override
                    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                        if (request.idempotencyKey().value().contains("-treasury-left-cap")) {
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
                        }
                        return super.captureHoldAsync(request);
                    }

                    @Override
                    public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
                        if (request.idempotencyKey().value().contains("-treasury-left-rel")) {
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
                        }
                        return super.releaseHoldAsync(request);
                    }

                    @Override
                    public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
                        if (failRightTax && request.playerId().value().equals(right.toString())) {
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
                        }
                        return super.postSinkChargeAsync(request);
                    }
                };
        currency.balances.put(left, 10_000L);
        currency.balances.put(right, 10_000L);
        currency.balances.put(TREASURY, 0L);

        TradePersistence persistence = new TradePersistence(temp.toFile(), logger);
        FakeOperationService ops = new FakeOperationService(currency);
        TradeEconomy economy =
                new TradeEconomy(
                        logger,
                        "fugu_coin",
                        2,
                        50,
                        TREASURY,
                        () -> Optional.of(currency),
                        () -> Optional.of(CTX),
                        () -> Optional.of(ops));
        AtomicReference<String> aborted = new AtomicReference<>();
        TradeSettlementEngine engine =
                new TradeSettlementEngine(economy, Runnable::run, Runnable::run, logger, port(persistence, aborted, null, null));

        TradeSession session = new TradeSession(UUID.randomUUID(), left, "L", right, "R");
        session.setCoins(left, 10_000L);
        session.setCoins(right, 10_000L);
        session.beginSettleAttempt(2, CTX.controlEpoch());
        persistence.save(session);

        assertFalse(engine.run(session, CTX, false).join());
        // Stuck left treasury hold must also be released on rollback, leaving 0 open holds & full left balance!
        assertTrue(currency.openHolds.isEmpty(), "all holds including stuck treasury hold must be released");
        assertEquals(10_000L, currency.balances.get(left));
        assertEquals(10_000L, currency.balances.get(right));

        // Also verify bootCancel intent survives a failed release retry
        TradeSession rebootSession = new TradeSession(UUID.randomUUID(), left, "L", right, "R");
        rebootSession.setCoins(left, 1_000L);
        rebootSession.beginSettleAttempt(2, CTX.controlEpoch());
        rebootSession.setRollbackPending(true);
        rebootSession.setCancelAfterRollback(true);
        AtomicReference<String> bootCancelledMsg = new AtomicReference<>();
        TradeSettlementEngine bootEngine =
                new TradeSettlementEngine(economy, Runnable::run, Runnable::run, logger, port(persistence, bootCancelledMsg, null, null));
        assertTrue(bootEngine.run(rebootSession, CTX, false).join());
        assertEquals("中断された精算のロールバック", bootCancelledMsg.get());
    }

    private static TradeSettlementEngine.Port port(
            TradePersistence persistence,
            AtomicReference<String> aborted,
            AtomicReference<String> partial,
            AtomicReference<TradeLogic.SettlePlan> captured) {
        return new TradeSettlementEngine.Port() {
            @Override
            public void save(TradeSession session) {
                persistence.save(session);
            }

            @Override
            public void onCaptured(TradeSession session, TradeLogic.SettlePlan plan) {
                session.setPhase(TradeSession.Phase.CAPTURED);
                persistence.save(session);
                if (captured != null) {
                    captured.set(plan);
                }
            }

            @Override
            public void onAbortedToOffering(TradeSession session, String reason) {
                if (aborted != null) {
                    aborted.set(reason);
                }
            }

            @Override
            public void onBootCancelled(TradeSession session, String reason) {
                if (aborted != null) {
                    aborted.set(reason);
                }
                persistence.remove(session.id());
            }

            @Override
            public void onPartialCaptured(TradeSession session, String reason) {
                if (partial != null) {
                    partial.set(reason);
                }
            }

            @Override
            public void onRetryNeeded(TradeSession session, String reason) {}
        };
    }

    private static PersistentDataContainerView pdcWith(String... keys) {
        Set<String> set = Set.of(keys);
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            if ("has".equals(method.getName()) && args != null && args.length >= 1 && args[0] instanceof NamespacedKey nk) {
                                return set.contains(nk.asString());
                            }
                            return false;
                        });
    }

    private static final class FakeOperationService implements OperationService {
        private final FakeCurrencyService currency;

        FakeOperationService(FakeCurrencyService currency) {
            this.currency = currency;
        }

        @Override
        public OperationResult executeReward(RewardOperationRequest request) {
            return OperationResult.error(FuguErrorCode.INVALID_ARGUMENT);
        }

        @Override
        public OperationResult getStatus(OperationId operationId) {
            OperationStatus st = currency.statuses.get(operationId.value());
            if (st == null) {
                return OperationResult.error(FuguErrorCode.NOT_FOUND);
            }
            return OperationResult.ok(operationId, st, null, false);
        }
    }

    private static class FakeCurrencyService implements CurrencyService {
        final Map<UUID, Long> balances = new HashMap<>();
        final Map<String, HoldRecord> openHolds = new HashMap<>();
        final Map<String, OperationStatus> statuses = new HashMap<>();
        final Map<String, PostingResult> idemCache = new HashMap<>();
        final AtomicInteger seq = new AtomicInteger(1);
        int sinkCalls;
        int captureCalls;

        record HoldRecord(UUID buyer, UUID seller, long amount) {}

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            UUID id = UUID.fromString(request.playerId().value());
            return BalanceResult.ok(Money.ofMinor(request.currencyId(), balances.getOrDefault(id, 0L)));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            UUID id = UUID.fromString(request.playerId().value());
            balances.merge(id, request.amount().amountMinor(), Long::sum);
            return PostingResult.committed(new OperationId("src-" + seq.getAndIncrement()), false);
        }

        @Override
        public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
            sinkCalls++;
            String key = request.idempotencyKey().value();
            if (idemCache.containsKey(key)) {
                return CompletableFuture.completedFuture(idemCache.get(key));
            }
            UUID id = UUID.fromString(request.playerId().value());
            long bal = balances.getOrDefault(id, 0L);
            long amt = request.amount().amountMinor();
            if (bal < amt) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(id, bal - amt);
            PostingResult res = PostingResult.committed(new OperationId("sink-" + seq.getAndIncrement()), false);
            idemCache.put(key, res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
            UUID from = UUID.fromString(request.fromPlayerId().value());
            UUID to = UUID.fromString(request.toPlayerId().value());
            long amt = request.amount().amountMinor();
            long bal = balances.getOrDefault(from, 0L);
            if (bal < amt) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(from, bal - amt);
            balances.merge(to, amt, Long::sum);
            return CompletableFuture.completedFuture(PostingResult.committed(new OperationId("xfer-" + seq.getAndIncrement()), false));
        }

        @Override
        public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
            String key = request.idempotencyKey().value();
            if (idemCache.containsKey(key)) {
                return CompletableFuture.completedFuture(idemCache.get(key));
            }
            UUID buyer = UUID.fromString(request.buyerId().value());
            UUID seller = UUID.fromString(request.sellerId().value());
            long amt = request.amount().amountMinor();
            long bal = balances.getOrDefault(buyer, 0L);
            if (bal < amt) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(buyer, bal - amt);
            OperationId op = new OperationId("hold-" + seq.getAndIncrement());
            openHolds.put(op.value(), new HoldRecord(buyer, seller, amt));
            statuses.put(op.value(), OperationStatus.HELD);
            PostingResult res = PostingResult.held(op, false);
            idemCache.put(key, res);
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
            captureCalls++;
            String op = request.holdOperationId().value();
            HoldRecord rec = openHolds.get(op);
            if (rec == null) {
                if (statuses.get(op) == OperationStatus.COMMITTED) {
                    return CompletableFuture.completedFuture(
                            PostingResult.committed(request.holdOperationId(), true));
                }
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            openHolds.remove(op);
            statuses.put(op, OperationStatus.COMMITTED);
            balances.merge(rec.seller(), rec.amount(), Long::sum);
            return CompletableFuture.completedFuture(PostingResult.committed(request.holdOperationId(), false));
        }

        @Override
        public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
            String op = request.holdOperationId().value();
            HoldRecord rec = openHolds.remove(op);
            if (rec == null) {
                if (statuses.get(op) == OperationStatus.RELEASED) {
                    return CompletableFuture.completedFuture(
                            PostingResult.released(request.holdOperationId(), true));
                }
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            statuses.put(op, OperationStatus.RELEASED);
            balances.merge(rec.buyer(), rec.amount(), Long::sum);
            return CompletableFuture.completedFuture(PostingResult.released(request.holdOperationId(), false));
        }

        @Override
        public List<OpenHold> listOpenHolds(PlayerId buyerId, ControlContext controlContext) {
            List<OpenHold> out = new ArrayList<>();
            for (Map.Entry<String, HoldRecord> e : openHolds.entrySet()) {
                if (e.getValue().buyer().toString().equals(buyerId.value())) {
                    out.add(
                            new OpenHold(
                                    new OperationId(e.getKey()),
                                    buyerId,
                                    new PlayerId(e.getValue().seller().toString()),
                                    Money.ofMinor(new CurrencyId("fugu_coin"), e.getValue().amount()),
                                    TradeEconomy.REASON));
                }
            }
            return out;
        }
    }
}
