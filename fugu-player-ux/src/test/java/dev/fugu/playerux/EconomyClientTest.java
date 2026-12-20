package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EconomyClientTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final ControlContext CTX =
            new ControlContext(new DeploymentId("test"), 1L);

    @Test
    void sinkChargePostsDirectSinkAndRejectsInvalidAmount() throws Exception {
        RecordingCurrency currency = new RecordingCurrency();
        UUID player = UUID.randomUUID();
        assertTrue(
                EconomyClient.postSinkCharge(
                                currency, CTX, COIN, player, 250_000L, "rtp", "k1", null)
                        .get());
        assertEquals(1, currency.sinkCalls.get());
        assertEquals(0, currency.holdCalls.get());
        assertEquals("rtp", currency.lastSinkRequest.reason());
        assertEquals(EconomyClient.UNUSED_SINK, currency.lastSinkRequest.sinkAccountId());
        assertEquals(250_000L, currency.lastSinkRequest.amount().amountMinor());

        assertFalse(
                EconomyClient.postSinkCharge(
                                currency, CTX, COIN, player, 0L, "rtp", "k2", null)
                        .get());
        assertEquals(1, currency.sinkCalls.get());

        currency.sinkResult = CompletableFuture.completedFuture(CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
        assertFalse(
                EconomyClient.postSinkCharge(
                                currency, CTX, COIN, player, 100L, "mirror", "k3", null)
                        .get());
    }

    @Test
    void refundPostsSourceRewardAndLogsWarningOnFailure() throws Exception {
        RecordingCurrency currency = new RecordingCurrency();
        UUID player = UUID.randomUUID();
        List<LogRecord> logs = new ArrayList<>();
        Logger logger = captureLogger(logs);

        assertTrue(
                EconomyClient.postSourceReward(
                                currency, CTX, COIN, player, 150_000L, "mirror_refund", "r1", logger)
                        .get());
        assertEquals(1, currency.sourceCalls.get());
        assertEquals("mirror_refund", currency.lastSourceRequest.reason());
        assertTrue(logs.isEmpty());

        currency.sourceResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.error(FuguErrorCode.QUEUE_FULL));
        assertFalse(
                EconomyClient.postSourceReward(
                                currency, CTX, COIN, player, 150_000L, "mirror_refund", "r2", logger)
                        .get());
        assertEquals(1, logs.size());
        assertEquals(Level.WARNING, logs.get(0).getLevel());

        currency.throwOnSource = true;
        assertFalse(
                EconomyClient.postSourceReward(
                                currency, CTX, COIN, player, 150_000L, "rtp_refund", "r3", logger)
                        .get());
        assertEquals(2, logs.size());
        assertEquals(Level.WARNING, logs.get(1).getLevel());
    }

    @Test
    void holdAndCaptureSafeReleasesHoldWheneverCaptureFailsOrThrows() throws Exception {
        UUID payer = UUID.randomUUID();
        UUID payee = UUID.randomUUID();
        Logger logger = captureLogger(new ArrayList<>());

        // Capture returns error -> releaseHoldAsync MUST be called
        RecordingCurrency capError = new RecordingCurrency();
        capError.captureResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL));
        assertFalse(
                EconomyClient.holdAndCaptureSafe(
                                capError, CTX, COIN, payer, payee, 1000L, "test", "h1", logger)
                        .get());
        assertEquals(1, capError.holdCalls.get());
        assertEquals(1, capError.captureCalls.get());
        assertEquals(1, capError.releaseCalls.get());
        assertEquals(capError.heldOpId, capError.lastReleasedOpId);

        // Capture fails asynchronously -> releaseHoldAsync MUST be called
        RecordingCurrency capAsyncFail = new RecordingCurrency();
        capAsyncFail.captureResult = CompletableFuture.failedFuture(new IllegalStateException("db"));
        assertFalse(
                EconomyClient.holdAndCaptureSafe(
                                capAsyncFail, CTX, COIN, payer, payee, 1000L, "test", "h2", logger)
                        .get());
        assertEquals(1, capAsyncFail.releaseCalls.get());

        // Capture throws synchronously -> releaseHoldAsync MUST be called
        RecordingCurrency capSyncThrow = new RecordingCurrency();
        capSyncThrow.throwOnCapture = true;
        assertFalse(
                EconomyClient.holdAndCaptureSafe(
                                capSyncThrow, CTX, COIN, payer, payee, 1000L, "test", "h3", logger)
                        .get());
        assertEquals(1, capSyncThrow.releaseCalls.get());

        // Capture succeeds -> releaseHoldAsync NOT called
        RecordingCurrency capOk = new RecordingCurrency();
        assertTrue(
                EconomyClient.holdAndCaptureSafe(
                                capOk, CTX, COIN, payer, payee, 1000L, "test", "h4", logger)
                        .get());
        assertEquals(1, capOk.captureCalls.get());
        assertEquals(0, capOk.releaseCalls.get());
    }

    @Test
    void postChargeDecisionsTriggerRefundOnAbnormalStates() {
        assertEquals(
                RtpService.PostChargeOutcome.FAILED_CHARGE,
                RtpService.decidePostCharge(false, true, false, false, true, true));
        assertEquals(
                RtpService.PostChargeOutcome.REFUND_OFFLINE,
                RtpService.decidePostCharge(true, false, false, false, true, true));
        assertEquals(
                RtpService.PostChargeOutcome.REFUND_DEAD,
                RtpService.decidePostCharge(true, true, true, false, true, true));
        assertEquals(
                RtpService.PostChargeOutcome.REFUND_COMBAT,
                RtpService.decidePostCharge(true, true, false, true, true, true));
        assertEquals(
                RtpService.PostChargeOutcome.REFUND_WRONG_WORLD,
                RtpService.decidePostCharge(true, true, false, false, false, true));
        assertEquals(
                RtpService.PostChargeOutcome.REFUND_NO_SAFE_SPOT,
                RtpService.decidePostCharge(true, true, false, false, true, false));
        assertEquals(
                RtpService.PostChargeOutcome.TELEPORT,
                RtpService.decidePostCharge(true, true, false, false, true, true));

        assertEquals(
                MirrorService.PostChargeOutcome.REFUND_OFFLINE,
                MirrorService.decidePostCharge(true, false, false, false, false, true));
        assertEquals(
                MirrorService.PostChargeOutcome.REFUND_DEAD,
                MirrorService.decidePostCharge(true, true, true, false, false, true));
        assertEquals(
                MirrorService.PostChargeOutcome.REFUND_COMBAT,
                MirrorService.decidePostCharge(true, true, false, true, false, true));
        assertEquals(
                MirrorService.PostChargeOutcome.REFUND_MOVED,
                MirrorService.decidePostCharge(true, true, false, false, true, true));
        assertEquals(
                MirrorService.PostChargeOutcome.REFUND_NO_HOME,
                MirrorService.decidePostCharge(true, true, false, false, false, false));
        assertEquals(
                MirrorService.PostChargeOutcome.TELEPORT,
                MirrorService.decidePostCharge(true, true, false, false, false, true));

        assertEquals(
                DeathKeepService.PostChargeDecision.FAILED_NO_REFUND,
                DeathKeepService.decidePostCharge(false, true, true, true));
        assertEquals(
                DeathKeepService.PostChargeDecision.REFUND_EXPIRED,
                DeathKeepService.decidePostCharge(true, false, true, false));
        assertEquals(
                DeathKeepService.PostChargeDecision.REFUND_PLAYER_UNAVAILABLE,
                DeathKeepService.decidePostCharge(true, true, false, false));
        assertEquals(
                DeathKeepService.PostChargeDecision.REFUND_ALREADY_SETTLED,
                DeathKeepService.decidePostCharge(true, true, true, false));
        assertEquals(
                DeathKeepService.PostChargeDecision.DELIVER,
                DeathKeepService.decidePostCharge(true, true, true, true));
    }

    // Rationale (expectation retained): the 4-arg handleChargeCompletion is the PRE-STOP legacy
    // path — a charge completing while the plugin is disabled but economy.stop() was never
    // called still auto-refunds. Production chargeSinkAsync now routes through the
    // stopped-aware overload, and onDisable always calls stop() first (Dot audit 4482520f).
    @Test
    void chargeCompletionTriggersShutdownRefundWhenPluginDisabledAndClassifiesCost() {
        AtomicInteger deliveries = new AtomicInteger();
        AtomicInteger refunds = new AtomicInteger();

        EconomyClient.handleChargeCompletion(
                true, true, deliveries::incrementAndGet, refunds::incrementAndGet);
        assertEquals(1, deliveries.get());
        assertEquals(0, refunds.get());

        EconomyClient.handleChargeCompletion(
                false, true, deliveries::incrementAndGet, refunds::incrementAndGet);
        assertEquals(1, deliveries.get());
        assertEquals(1, refunds.get());

        EconomyClient.handleChargeCompletion(
                false, false, deliveries::incrementAndGet, refunds::incrementAndGet);
        assertEquals(1, deliveries.get());
        assertEquals(1, refunds.get());

        assertEquals(EconomyClient.CostPolicy.NEGATIVE_INVALID, EconomyClient.classifyCost(-1L));
        assertEquals(EconomyClient.CostPolicy.FREE, EconomyClient.classifyCost(0L));
        assertEquals(EconomyClient.CostPolicy.PAID, EconomyClient.classifyCost(250_000L));
    }

    @Test
    void stoppedChargeCompletionDropsDeliveryShutdownRefundAndCallback() {
        // In-flight charge completing after stop(): neither the main-thread delivery nor the
        // shutdown refund runs — only the fixed-reason drop hook (production: fixed log line).
        AtomicInteger deliveries = new AtomicInteger();
        AtomicInteger refunds = new AtomicInteger();
        AtomicInteger drops = new AtomicInteger();

        EconomyClient.handleChargeCompletion(
                true, false, true, deliveries::incrementAndGet, refunds::incrementAndGet, drops::incrementAndGet);
        assertEquals(1, drops.get());
        assertEquals(0, deliveries.get());
        assertEquals(0, refunds.get(), "no shutdown refund may be sent after stop");

        EconomyClient.handleChargeCompletion(
                true, true, true, deliveries::incrementAndGet, refunds::incrementAndGet, drops::incrementAndGet);
        assertEquals(2, drops.get());
        assertEquals(0, deliveries.get());
        assertEquals(0, refunds.get());

        EconomyClient.handleChargeCompletion(
                true, false, false, deliveries::incrementAndGet, refunds::incrementAndGet, drops::incrementAndGet);
        assertEquals(3, drops.get());
        assertEquals(0, deliveries.get());
        assertEquals(0, refunds.get());

        // Pre-stop regression through the stopped-aware overload: enabled delivers, disabled
        // successful charge still auto-refunds (legacy semantics above), and no drop fires.
        EconomyClient.handleChargeCompletion(
                false, true, true, deliveries::incrementAndGet, refunds::incrementAndGet, drops::incrementAndGet);
        assertEquals(1, deliveries.get());
        assertEquals(0, refunds.get());
        assertEquals(3, drops.get());

        EconomyClient.handleChargeCompletion(
                false, false, true, deliveries::incrementAndGet, refunds::incrementAndGet, drops::incrementAndGet);
        assertEquals(1, deliveries.get());
        assertEquals(1, refunds.get());
        assertEquals(3, drops.get());
    }

    @Test
    void economyStopClosesChargeAndRefundDispatch() throws Exception {
        // P2: identifiable evidence through the functional seam. A fake CurrencyService is
        // supplied as the active economy and plugin-enabled / main-thread delivery are
        // controlled, so the counters below count real postSinkChargeAsync /
        // postSourceRewardAsync arrivals. Removing either stopped check changes a counter
        // (pre-stop 1 would become post-stop 2), so this test cannot pass vacuously.
        assertTrue(EconomyClient.shouldDispatchCharge(false));
        assertFalse(EconomyClient.shouldDispatchCharge(true));
        assertTrue(EconomyClient.shouldDispatchRefund(false));
        assertFalse(EconomyClient.shouldDispatchRefund(true));

        UUID player = UUID.randomUUID();

        // Pre-stop regression with no active economy: refund resolves false without any
        // dispatch, and the charge entry calls back false without posting.
        RecordingCurrency noEcoCurrency = new RecordingCurrency();
        EconomyClient noEcoClient =
                seamClientWithoutEconomy(new AtomicBoolean(true), captureLogger(new ArrayList<>()));
        assertFalse(noEcoClient.refundSinkAsync(player, 1_000L, "pet_awaken_s3", "k0").get());
        assertEquals(0, noEcoCurrency.sourceCalls.get());
        AtomicInteger noEcoCallbacks = new AtomicInteger();
        AtomicBoolean noEcoCharged = new AtomicBoolean(true);
        noEcoClient.chargeSinkAsync(
                player,
                1_000L,
                "pet_awaken_s3",
                "k0",
                charged -> {
                    noEcoCallbacks.incrementAndGet();
                    noEcoCharged.set(charged);
                });
        assertEquals(1, noEcoCallbacks.get(), "enabled plugin with no active economy calls back");
        assertFalse(noEcoCharged.get(), "no-economy charge calls back false");
        assertEquals(0, noEcoCurrency.sinkCalls.get(), "no active economy means no sink posting");

        RecordingCurrency currency = new RecordingCurrency();
        AtomicBoolean pluginEnabled = new AtomicBoolean(true);
        List<LogRecord> logs = new ArrayList<>();
        EconomyClient client = seamClient(currency, pluginEnabled, captureLogger(logs));
        assertFalse(client.isStopped());

        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(false);
        // Pre-stop charge: reaches the fake postSinkChargeAsync exactly once, callbacks true.
        client.chargeSinkAsync(
                player,
                1_000L,
                "pet_awaken_s3",
                "k1",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                });
        assertEquals(1, currency.sinkCalls.get(), "pre-stop charge must reach postSinkChargeAsync");
        assertEquals(1, callbacks.get());
        assertTrue(lastCharged.get());
        assertEquals("pet_awaken_s3", currency.lastSinkRequest.reason());
        assertEquals(1_000L, currency.lastSinkRequest.amount().amountMinor());
        assertEquals(0, currency.sourceCalls.get());

        // Pre-stop refund: reaches the fake postSourceRewardAsync exactly once.
        assertTrue(client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "k2").get());
        assertEquals(1, currency.sourceCalls.get(), "pre-stop refund must reach postSourceRewardAsync");
        assertEquals("pet_awaken_refund", currency.lastSourceRequest.reason());

        client.stop();
        assertTrue(client.isStopped());

        client.chargeSinkAsync(
                player,
                1_000L,
                "pet_awaken_s3",
                "k3",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                });
        assertEquals(
                1,
                currency.sinkCalls.get(),
                "charge after stop must add 0 postSinkChargeAsync calls (total stays at the pre-stop 1)");
        assertEquals(1, callbacks.get(), "charge after stop must not call back");

        client.chargeAsync(
                player, null, 1_000L, "pet_awaken_s3", "k4", charged -> callbacks.incrementAndGet());
        assertEquals(1, currency.sinkCalls.get(), "legacy chargeAsync delegates to the stopped gate");
        assertEquals(1, callbacks.get(), "legacy chargeAsync after stop must not call back");

        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "k5").get(),
                "refund after stop resolves false");
        assertEquals(
                1,
                currency.sourceCalls.get(),
                "refund after stop must add 0 postSourceRewardAsync calls (total stays at the pre-stop 1)");

        // Stopped drops use fixed log lines with no player material attached.
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.STOPPED_REFUND_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.STOPPED_CHARGE_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().noneMatch(r -> r.getMessage() != null && r.getMessage().contains(player.toString())),
                "stopped drop logs must not contain the player UUID");

        client.stop();
        assertTrue(client.isStopped(), "stop() is idempotent");
        assertFalse(client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "k6").get());
        assertEquals(1, currency.sourceCalls.get(), "dispatch stays closed after idempotent stop");
    }

    @Test
    void inFlightChargeCompletingAfterStopDispatchesNoShutdownRefundOrCallback() {
        UUID player = UUID.randomUUID();

        // Scenario A: plugin stays enabled, stop() lands while the charge is in flight.
        // Removing the stopped gate in the completion handler would deliver the callback
        // (enabled branch) — both counters staying at their pre-completion values proves it.
        {
            RecordingCurrency currency = new RecordingCurrency();
            CompletableFuture<CurrencyService.PostingResult> pending = new CompletableFuture<>();
            currency.sinkResult = pending;
            List<LogRecord> logs = new ArrayList<>();
            EconomyClient client =
                    seamClient(currency, new AtomicBoolean(true), captureLogger(logs));
            AtomicInteger callbacks = new AtomicInteger();
            client.chargeSinkAsync(
                    player, 1_000L, "pet_awaken_s3", "inflight-a", charged -> callbacks.incrementAndGet());
            assertEquals(1, currency.sinkCalls.get(), "the single pre-stop charge dispatch");
            assertEquals(0, callbacks.get(), "charge callback is still in flight");

            client.stop();
            pending.complete(
                    CurrencyService.PostingResult.committed(new OperationId("op-inflight-a"), false));

            assertEquals(0, callbacks.get(), "in-flight completion after stop must not call back");
            assertEquals(
                    0,
                    currency.sourceCalls.get(),
                    "in-flight completion after stop must not dispatch a shutdown refund to postSourceRewardAsync");
            assertTrue(
                    logs.stream().anyMatch(r -> EconomyClient.STOPPED_CHARGE_DROP_LOG.equals(r.getMessage())));
            assertTrue(
                    logs.stream().noneMatch(
                            r -> r.getMessage() != null && r.getMessage().contains(player.toString())),
                    "stopped completion log must not contain the player UUID");
        }

        // Scenario B (legacy distinction): plugin disabled after dispatch but stop() was never
        // called — the successful charge completion DOES dispatch exactly one shutdown refund
        // through postSourceRewardAsync. This proves scenario A's 0 is the stopped gate at
        // work, not a dead dispatch path. The legacy log carries fixed reason + count only.
        {
            RecordingCurrency currency = new RecordingCurrency();
            CompletableFuture<CurrencyService.PostingResult> pending = new CompletableFuture<>();
            currency.sinkResult = pending;
            AtomicBoolean pluginEnabled = new AtomicBoolean(true);
            List<LogRecord> logs = new ArrayList<>();
            EconomyClient client = seamClient(currency, pluginEnabled, captureLogger(logs));
            AtomicInteger callbacks = new AtomicInteger();
            client.chargeSinkAsync(
                    player, 1_000L, "pet_awaken_s3", "inflight-b", charged -> callbacks.incrementAndGet());
            assertEquals(1, currency.sinkCalls.get(), "the single pre-stop charge dispatch");

            pluginEnabled.set(false);
            assertFalse(client.isStopped(), "legacy path: disabled but never stopped");
            pending.complete(
                    CurrencyService.PostingResult.committed(new OperationId("op-inflight-b"), false));

            assertEquals(0, callbacks.get(), "disabled completion delivers no callback (legacy)");
            assertEquals(
                    1,
                    currency.sourceCalls.get(),
                    "legacy disabled completion must dispatch exactly one shutdown refund");
            assertEquals("pet_awaken_s3_shutdown_refund", currency.lastSourceRequest.reason());
            assertEquals(1_000L, currency.lastSourceRequest.amount().amountMinor());

            var shutdownLogs =
                    logs.stream()
                            .filter(r -> r.getMessage() != null
                                    && r.getMessage().startsWith(EconomyClient.SHUTDOWN_REFUND_LOG))
                            .toList();
            assertEquals(1, shutdownLogs.size());
            String message = shutdownLogs.get(0).getMessage();
            assertEquals(EconomyClient.SHUTDOWN_REFUND_LOG + " count=1", message);
            assertFalse(message.contains(player.toString()), "legacy log must not contain the player UUID");
            assertFalse(message.contains("1000"), "legacy log must not contain the minor amount");
            assertFalse(message.contains("pet_awaken_s3"), "legacy log must not contain reason material");
        }
    }

    // ---------- Dot audit 5cbcc32f: stop/gate/post adjudicated in one dispatch-lock boundary ----------

    @Test
    void stopWaitsForChargePostStartedInsideDispatchLockThenBlocksNewPosts() throws Exception {
        // The fake sink post blocks on a latch while EconomyClient holds DISPATCH_BOUNDARY (the
        // irreversible post start). stop() on another thread must not return until the latch is
        // released — proving stop completion and post start are serialized on the same boundary.
        // Removing the lock from stop() or from the post would let stopReturned reach 1 early.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        currency.sinkEnteredLatch = new CountDownLatch(1);
        currency.sinkReleaseLatch = new CountDownLatch(1);
        List<LogRecord> logs = Collections.synchronizedList(new ArrayList<>());
        EconomyClient client = seamClient(currency, new AtomicBoolean(true), captureLogger(logs));
        AtomicInteger gateEvaluations = new AtomicInteger();
        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);

        Thread dispatch =
                new Thread(
                        () ->
                                client.chargeSinkAsync(
                                        player,
                                        1_000L,
                                        "pet_awaken_s3",
                                        "boundary-charge",
                                        charged -> {
                                            callbacks.incrementAndGet();
                                            lastCharged.set(charged);
                                        },
                                        () -> {
                                            gateEvaluations.incrementAndGet();
                                            return true;
                                        }),
                        "charge-dispatch");
        dispatch.setDaemon(true);
        AtomicInteger stopReturned = new AtomicInteger();
        Thread stopper =
                new Thread(
                        () -> {
                            client.stop();
                            stopReturned.incrementAndGet();
                        },
                        "economy-stop");
        stopper.setDaemon(true);
        try {
            dispatch.start();
            assertTrue(
                    currency.sinkEnteredLatch.await(5, TimeUnit.SECONDS),
                    "charge post must start inside the dispatch boundary");
            stopper.start();
            Thread.sleep(250L);
            assertEquals(
                    0,
                    stopReturned.get(),
                    "stop() must not complete while a charge post is starting inside DISPATCH_BOUNDARY");
            assertTrue(stopper.isAlive(), "stop() must be waiting on the dispatch boundary");
            currency.sinkReleaseLatch.countDown();
            dispatch.join(5_000L);
            stopper.join(5_000L);
            assertFalse(dispatch.isAlive(), "dispatch thread must finish after latch release");
            assertFalse(stopper.isAlive(), "stop() must finish once the boundary is released");
        } finally {
            currency.sinkReleaseLatch.countDown();
        }

        assertEquals(1, stopReturned.get());
        assertTrue(client.isStopped());
        assertEquals(
                1, currency.sinkCalls.get(), "only the charge started before stop may post");
        assertEquals(1, gateEvaluations.get(), "gate is evaluated once, inside the boundary");

        // After stop has completed, zero new posts may start (gated charge reports undelivered).
        int callbacksBefore = callbacks.get();
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "boundary-charge-after-stop",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(1, currency.sinkCalls.get(), "no charge post may start after stop completed");
        assertEquals(callbacksBefore + 1, callbacks.get(), "gated post-stop charge reports undelivered");
        assertFalse(lastCharged.get(), "gated post-stop charge reports false, never a proven charge");
        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "boundary-refund-after-stop", () -> true)
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "no refund post may start after stop completed");
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.STOPPED_CHARGE_DROP_LOG.equals(r.getMessage())),
                "post-stop attempts log the fixed stopped reason only");
    }

    @Test
    void stopWaitsForRefundPostStartedInsideDispatchLock() throws Exception {
        // Refund counterpart of the charge boundary test: the source-reward post blocks inside
        // DISPATCH_BOUNDARY, stop() waits, and after stop completes no new charge or refund posts.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        currency.sourceEnteredLatch = new CountDownLatch(1);
        currency.sourceReleaseLatch = new CountDownLatch(1);
        EconomyClient client =
                seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
        AtomicInteger gateEvaluations = new AtomicInteger();
        AtomicReference<CompletableFuture<Boolean>> refundFuture = new AtomicReference<>();

        Thread dispatch =
                new Thread(
                        () ->
                                refundFuture.set(
                                        client.refundSinkAsync(
                                                player,
                                                1_000L,
                                                "pet_awaken_refund",
                                                "boundary-refund",
                                                () -> {
                                                    gateEvaluations.incrementAndGet();
                                                    return true;
                                                })),
                        "refund-dispatch");
        dispatch.setDaemon(true);
        AtomicInteger stopReturned = new AtomicInteger();
        Thread stopper =
                new Thread(
                        () -> {
                            client.stop();
                            stopReturned.incrementAndGet();
                        },
                        "economy-stop-refund");
        stopper.setDaemon(true);
        try {
            dispatch.start();
            assertTrue(
                    currency.sourceEnteredLatch.await(5, TimeUnit.SECONDS),
                    "refund post must start inside the dispatch boundary");
            stopper.start();
            Thread.sleep(250L);
            assertEquals(
                    0,
                    stopReturned.get(),
                    "stop() must not complete while a refund post is starting inside DISPATCH_BOUNDARY");
            currency.sourceReleaseLatch.countDown();
            dispatch.join(5_000L);
            stopper.join(5_000L);
            assertFalse(dispatch.isAlive());
            assertFalse(stopper.isAlive());
        } finally {
            currency.sourceReleaseLatch.countDown();
        }

        assertEquals(1, stopReturned.get());
        assertEquals(1, currency.sourceCalls.get(), "only the refund started before stop may post");
        assertEquals(1, gateEvaluations.get());
        assertNotNull(refundFuture.get());
        assertTrue(refundFuture.get().get(), "the pre-stop refund post completes normally");

        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "boundary-refund-after-stop", () -> true)
                        .get());
        assertEquals(1, currency.sourceCalls.get(), "no refund post may start after stop completed");
        AtomicInteger callbacks = new AtomicInteger();
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "boundary-charge-after-stop",
                charged -> callbacks.incrementAndGet(), () -> true);
        assertEquals(0, currency.sinkCalls.get(), "no charge post may start after stop completed");
    }

    @Test
    void dispatchGateRejectionPostsNothingForChargeAndRefund() throws Exception {
        // Gate adjudicated at the dispatch boundary: rejection means zero irreversible posts.
        // The gated charge reports undelivered=false (never a proven no-charge denial) and the
        // gated refund resolves false; both logs are fixed-reason only, without player material.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        List<LogRecord> logs = new ArrayList<>();
        EconomyClient client = seamClient(currency, new AtomicBoolean(true), captureLogger(logs));
        AtomicInteger gateEvaluations = new AtomicInteger();
        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);

        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "gate-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> {
                    gateEvaluations.incrementAndGet();
                    return false;
                });
        assertEquals(0, currency.sinkCalls.get(), "gate-rejected charge must post nothing");
        assertEquals(1, gateEvaluations.get(), "gate must be evaluated at the boundary");
        assertEquals(1, callbacks.get());
        assertFalse(lastCharged.get(), "gate-rejected charge reports undelivered=false");

        assertFalse(
                client.refundSinkAsync(
                                player, 1_000L, "pet_awaken_refund", "gate-refund",
                                () -> {
                                    gateEvaluations.incrementAndGet();
                                    return false;
                                })
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "gate-rejected refund must post nothing");
        assertEquals(2, gateEvaluations.get());

        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.DISPATCH_GATE_CHARGE_DROP_LOG.equals(r.getMessage())),
                "charge gate rejection uses the fixed log line");
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.DISPATCH_GATE_REFUND_DROP_LOG.equals(r.getMessage())),
                "refund gate rejection uses the fixed log line");
        assertTrue(
                logs.stream().noneMatch(r -> r.getMessage() != null && r.getMessage().contains(player.toString())),
                "gate rejection logs must not contain the player UUID");

        // A throwing gate fails closed: still zero posts.
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "gate-charge-throws",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> {
                    throw new IllegalStateException("gate boom");
                });
        assertEquals(0, currency.sinkCalls.get(), "throwing gate must fail closed for charge");
        assertFalse(lastCharged.get());
        assertFalse(
                client.refundSinkAsync(
                                player, 1_000L, "pet_awaken_refund", "gate-refund-throws",
                                () -> {
                                    throw new IllegalStateException("gate boom");
                                })
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "throwing gate must fail closed for refund");

        // Gate-allowed regression: exactly one post each side.
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "gate-charge-ok",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(1, currency.sinkCalls.get());
        assertTrue(lastCharged.get());
        assertTrue(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "gate-refund-ok", () -> true).get());
        assertEquals(1, currency.sourceCalls.get());
    }

    @Test
    void chargeCallbackRunsOutsideDispatchLockSoStopInsideCallbackDoesNotDeadlock() throws Exception {
        // The completion callback must run outside DISPATCH_BOUNDARY: a callback that starts stop()
        // on another thread and joins it would deadlock (join timeout) if the lock were held
        // during delivery. With the lock released first, stop completes inside the callback.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        EconomyClient client =
                seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
        AtomicBoolean stopCompletedInsideCallback = new AtomicBoolean(false);
        AtomicBoolean callbackCharged = new AtomicBoolean(false);
        AtomicInteger callbacks = new AtomicInteger();

        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "callback-stop",
                charged -> {
                    callbacks.incrementAndGet();
                    callbackCharged.set(Boolean.TRUE.equals(charged));
                    Thread stopper = new Thread(client::stop, "stop-from-callback");
                    stopper.setDaemon(true);
                    stopper.start();
                    try {
                        stopper.join(2_000L);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    stopCompletedInsideCallback.set(!stopper.isAlive());
                },
                () -> true);

        assertEquals(1, callbacks.get());
        assertTrue(callbackCharged.get());
        assertTrue(
                stopCompletedInsideCallback.get(),
                "stop() from inside the callback must complete: callbacks run outside DISPATCH_BOUNDARY");
        assertTrue(client.isStopped());
        assertEquals(1, currency.sinkCalls.get());
        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "after-callback-stop").get());
        assertEquals(0, currency.sourceCalls.get(), "no refund post after stop completed in callback");
    }

    @Test
    void inFlightChargeCompletingAfterStopWithPluginDisabledDispatchesNoShutdownRefund() {
        // Legacy disabled path, stopped before completion: the completion snapshot drops the
        // delivery AND the shutdown refund (which would also re-confirm stopped under the lock).
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        CompletableFuture<CurrencyService.PostingResult> pending = new CompletableFuture<>();
        currency.sinkResult = pending;
        AtomicBoolean pluginEnabled = new AtomicBoolean(true);
        List<LogRecord> logs = new ArrayList<>();
        EconomyClient client = seamClient(currency, pluginEnabled, captureLogger(logs));
        AtomicInteger callbacks = new AtomicInteger();
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "inflight-stopped-disabled", charged -> callbacks.incrementAndGet());
        assertEquals(1, currency.sinkCalls.get());

        pluginEnabled.set(false);
        client.stop();
        pending.complete(CurrencyService.PostingResult.committed(new OperationId("op-inflight-c"), false));

        assertEquals(0, callbacks.get());
        assertEquals(
                0,
                currency.sourceCalls.get(),
                "shutdown refund must be 0 when stop lands before the in-flight completion");
        assertTrue(
                logs.stream().noneMatch(
                        r -> r.getMessage() != null && r.getMessage().startsWith(EconomyClient.SHUTDOWN_REFUND_LOG)),
                "no shutdown-refund log line may be emitted after stop");
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.STOPPED_CHARGE_DROP_LOG.equals(r.getMessage())));
    }

    // ---------- Dot audit P1 (28c98678): unproven serialized handoff disables the gated entries ----------

    @Test
    void unprovenSeamsDefaultFalseAndProductionCapabilityConstantIsProven() {
        // The two-arg seam and the six-arg functional seam both default to false (unproven fake
        // seams). The production EconomyClient(JavaPlugin) constructor cannot be built headless
        // (it requires a real JavaPlugin's config), so it pins its capability to the
        // PRODUCTION_SERIALIZED_HANDOFF_PROVEN constant asserted here — the constant whose basis
        // is the real-Core proof in CurrencyCoreAsyncPostingTest (see the constant's javadoc).
        assertFalse(new EconomyClient(null, COIN).supportsSerializedHandoff());
        assertFalse(
                seamClientWithoutEconomy(new AtomicBoolean(true), captureLogger(new ArrayList<>()))
                        .supportsSerializedHandoff());
        assertFalse(
                seamClientUnproven(
                                new RecordingCurrency(),
                                new AtomicBoolean(true),
                                captureLogger(new ArrayList<>()))
                        .supportsSerializedHandoff());
        assertTrue(
                EconomyClient.PRODUCTION_SERIALIZED_HANDOFF_PROVEN,
                "production constructor asserts the proven serialized-handoff capability");
        assertTrue(
                seamClient(new RecordingCurrency(), new AtomicBoolean(true), captureLogger(new ArrayList<>()))
                        .supportsSerializedHandoff(),
                "proven seam asserts the capability explicitly (see seamClient rationale)");
    }

    @Test
    void unprovenHandoffRejectsGatedChargeRefundAndOutcomeChargeWithZeroPosts() throws Exception {
        // Unproven-seam capability (false; the production constructor asserts the proven
        // constant instead — see PRODUCTION_SERIALIZED_HANDOFF_PROVEN) over a fake currency that
        // would happily post: every serialized-handoff entry must refuse with zero irreversible
        // posts. Removing any
        // one check changes a counter — gated charge would post 1, gated refund would post 1,
        // gated outcome charge would post 1 and deliver a non-EXPLICIT outcome. (The legacy
        // chargeAsync alias is a legacy path since the strict/legacy split and is proven
        // separately in legacyPathsWorkWhenStrictSameGenerationFailsButGatedPathsReject.)
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        List<LogRecord> logs = new ArrayList<>();
        EconomyClient client =
                seamClientUnproven(currency, new AtomicBoolean(true), captureLogger(logs));
        assertFalse(client.supportsSerializedHandoff());

        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        client.chargeSinkAsync(
                player,
                1_000L,
                "pet_awaken_s3",
                "unproven-gated-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(0, currency.sinkCalls.get(), "unproven gated charge must post nothing");
        assertEquals(1, callbacks.get(), "gated charge reports undelivered outside the boundary");
        assertFalse(lastCharged.get(), "unproven gated charge reports false, never a proven charge");

        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "unproven-gated-refund", () -> true)
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "unproven gated refund must post nothing");

        AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "unproven-outcome-charge", outcome::set, () -> true);
        assertEquals(0, currency.sinkCalls.get(), "unproven outcome charge must post nothing");
        assertEquals(
                EconomyClient.ChargeOutcome.EXPLICIT_REJECTED,
                outcome.get(),
                "unproven outcome charge is a proven pre-post rejection");

        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_CHARGE_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_REFUND_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().noneMatch(r -> r.getMessage() != null && r.getMessage().contains(player.toString())),
                "unproven-handoff logs must carry the fixed reason only, never the player UUID");
    }

    @Test
    void capabilityFlippedFalseBeforeEntryRejectsGatedChargeAndRefundAtEntryFastPath()
            throws Exception {
        // Mid-flight loss (Dot audit P1 (5)) at the ENTRY fast path: the client starts proven,
        // but the capability is withdrawn before the call, so the entry fast-path check (before
        // any economy resolution or boundary) rejects with zero posts. The authoritative
        // DISPATCH_BOUNDARY re-check for a flip landing after the fast path is proven separately
        // by capabilityFlippedFalseAfterEntryFastPathRejectsGatedChargeAndRefundInsideBoundary.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        List<LogRecord> logs = new ArrayList<>();
        EconomyClient client = seamClient(currency, new AtomicBoolean(true), captureLogger(logs));
        assertTrue(client.supportsSerializedHandoff());

        client.setSerializedHandoffProvenForTest(false);
        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        client.chargeSinkAsync(
                player,
                1_000L,
                "pet_awaken_s3",
                "flipped-gated-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(0, currency.sinkCalls.get(), "capability lost before dispatch must post no charge");
        assertEquals(1, callbacks.get());
        assertFalse(lastCharged.get(), "flipped-off gated charge reports undelivered=false");

        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "flipped-gated-refund", () -> true)
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "capability lost before dispatch must post no refund");
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_CHARGE_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_REFUND_DROP_LOG.equals(r.getMessage())));

        // Restoring the proven capability (test seam only) resumes exactly-one posts.
        client.setSerializedHandoffProvenForTest(true);
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "restored-gated-charge", charged -> {}, () -> true);
        assertEquals(1, currency.sinkCalls.get(), "proven capability posts exactly once again");
    }

    @Test
    void capabilityFlippedFalseAfterEntryFastPathRejectsGatedChargeAndRefundInsideBoundary()
            throws Exception {
        // Boundary (not entry) adjudication proof: the flipping supplier runs during the
        // authoritative activeEconomy() re-resolution inside synchronized(DISPATCH_BOUNDARY)
        // in chargeSinkGated/refundSinkGated — after the flag-only entry fast-path check has
        // already passed with proven=true. Only the authoritative boundary verification on
        // the boundary-current instance can refuse here: removing it would post exactly one
        // charge and one refund.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        List<LogRecord> logs = new ArrayList<>();

        EconomyClient chargeClient = flippingCapabilityClient(currency, captureLogger(logs));
        assertTrue(chargeClient.supportsSerializedHandoff(), "proven at the entry fast path");
        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        chargeClient.chargeSinkAsync(
                player,
                1_000L,
                "pet_awaken_s3",
                "flipped-inside-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertFalse(
                chargeClient.supportsSerializedHandoff(),
                "supplier flipped the capability during the boundary re-resolution");
        assertEquals(0, currency.sinkCalls.get(), "boundary capability re-check must post no charge");
        assertEquals(1, callbacks.get());
        assertFalse(lastCharged.get(), "boundary-rejected gated charge reports undelivered=false");

        // The strict handoff outcome entry shares the same boundary adjudication (require=true): the
        // supplier flip during the authoritative re-resolution must refuse it with zero posts
        // and an EXPLICIT_REJECTED outcome, exactly like the gated boolean charge above.
        EconomyClient outcomeClient = flippingCapabilityClient(currency, captureLogger(logs));
        assertTrue(outcomeClient.supportsSerializedHandoff(), "proven at the entry fast path");
        AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
        outcomeClient.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "flipped-inside-outcome", outcome::set, () -> true);
        assertFalse(outcomeClient.supportsSerializedHandoff());
        assertEquals(0, currency.sinkCalls.get(), "boundary capability re-check must post no outcome charge");
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());

        EconomyClient refundClient = flippingCapabilityClient(currency, captureLogger(logs));
        assertTrue(refundClient.supportsSerializedHandoff(), "proven at the entry fast path");
        assertFalse(
                refundClient
                        .refundSinkAsync(player, 1_000L, "pet_awaken_refund", "flipped-inside-refund", () -> true)
                        .get());
        assertFalse(
                refundClient.supportsSerializedHandoff(),
                "supplier flipped the capability during the boundary re-resolution");
        assertEquals(0, currency.sourceCalls.get(), "boundary capability re-check must post no refund");

        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_CHARGE_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_REFUND_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().noneMatch(r -> r.getMessage() != null && r.getMessage().contains(player.toString())),
                "boundary rejection logs must carry the fixed reason only, never the player UUID");
    }

    @Test
    void legacyUngatedChargeAndRefundStillPostOnceWhenHandoffUnproven() throws Exception {
        // Contrast for the old 4/5-arg entries (RTP/mirror/death-keep): they never claimed
        // serialized pet-handoff ordering, so on an unproven seam they keep their legacy
        // stopped-only semantics and post exactly once each — unlike the gated pet entries and
        // the gated outcome entry proven above to refuse with zero posts.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        EconomyClient client =
                seamClientUnproven(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
        assertFalse(client.supportsSerializedHandoff());

        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(false);
        client.chargeSinkAsync(
                player,
                1_000L,
                "rtp_travel",
                "legacy-5arg-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                });
        assertEquals(1, currency.sinkCalls.get(), "legacy 5-arg charge posts exactly once when unproven");
        assertEquals(1, callbacks.get());
        assertTrue(lastCharged.get());

        assertTrue(client.refundSinkAsync(player, 1_000L, "rtp_refund", "legacy-4arg-refund").get());
        assertEquals(1, currency.sourceCalls.get(), "legacy 4-arg refund posts exactly once when unproven");
    }

    // ---------- Dot audit P2 (follow-up to e0986325): production must runtime-verify the proven Core adapter ----------

    @Test
    void provenAdapterClassNameMatchesOnlyExactCurrencyCore() {
        // fugu-player-ux does not depend on fugu-core-paper, so the real CurrencyCore class is
        // not on this test classpath and no proven instance can be fabricated here. The true
        // side is therefore covered by CurrencyCoreAsyncPostingTest against real FuguCore +
        // SingleWriterSqliteEngine (Core module: sink/source enqueue irreversibility under a
        // blocked writer and queue-full fail-closed) plus this exact-class-name pin. CurrencyCore
        // is final, so exact-name equality admits no subclass; wrappers/proxies must not match.
        assertTrue(EconomyClient.isProvenAdapterClassName("dev.fugu.core.currency.CurrencyCore"));
        assertFalse(EconomyClient.isProvenAdapterClassName("dev.fugu.core.currency.CurrencyCoreWrapper"));
        assertFalse(EconomyClient.isProvenAdapterClassName("dev.fugu.core.currency.CurrencyCore$Inner"));
        assertFalse(EconomyClient.isProvenAdapterClassName("dev.fugu.playerux.EconomyClientTest$RecordingCurrency"));
        assertFalse(EconomyClient.isProvenAdapterClassName(RecordingCurrency.class.getName()));
        assertFalse(EconomyClient.isProvenAdapterClassName(""));
        assertFalse(EconomyClient.isProvenAdapterClassName(null));
        assertFalse(EconomyClient.isProvenSerializedHandoffAdapter(new RecordingCurrency()));
        assertFalse(EconomyClient.isProvenSerializedHandoffAdapter(null));

        // B-271 capability-version half (isolated pure pin): only the exact approved token
        // passes; null/other/empty versions are unproven. The real CurrencyCore side of this
        // literal is pinned in CurrencyCoreAsyncPostingTest. An approved token on a non-Core
        // fake still never proves the adapter (exact-class half above).
        assertEquals(
                "fugu-core-single-writer-enqueue-v1",
                EconomyClient.REQUIRED_SERIALIZED_HANDOFF_PROOF_VERSION);
        assertTrue(
                EconomyClient.isApprovedSerializedHandoffProofVersion(
                        "fugu-core-single-writer-enqueue-v1"));
        assertFalse(EconomyClient.isApprovedSerializedHandoffProofVersion(null));
        assertFalse(EconomyClient.isApprovedSerializedHandoffProofVersion(""));
        assertFalse(
                EconomyClient.isApprovedSerializedHandoffProofVersion(
                        "fugu-core-single-writer-enqueue-v999"));
        RecordingCurrency approvedTokenFake = new RecordingCurrency();
        approvedTokenFake.handoffProofVersion = "fugu-core-single-writer-enqueue-v1";
        assertFalse(
                EconomyClient.isProvenSerializedHandoffAdapter(approvedTokenFake),
                "approved token alone must not rescue a non-Core fake class");
    }

    @Test
    void requireProvenCoreWithNonCoreFakeRejectsSerializedHandoffEntriesWithZeroPosts() throws Exception {
        // P2: even with the proven flag asserted, a client that requires the proven Core
        // adapter (production setting) must refuse every serialized-handoff entry when the
        // registered currency is a non-Core fake: supportsSerializedHandoff() resolves the
        // active economy and fails closed, the flag-only entry fast path passes, and the
        // authoritative in-boundary re-resolution verifies the boundary-current instance
        // with the same predicate (isSerializedHandoffProvenFor) — posts stay 0. Removing
        // the runtime adapter verification would post exactly once per entry below. Flag loss
        // inside the boundary is separately proven by the flipping tests above.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        List<LogRecord> logs = new ArrayList<>();
        EconomyClient client =
                seamClientRequireProvenCore(
                        currency, new AtomicBoolean(true), captureLogger(logs), true);
        assertFalse(
                client.supportsSerializedHandoff(),
                "non-Core fake must not support serialized handoff even with the proven flag");

        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        client.chargeSinkAsync(
                player,
                1_000L,
                "pet_awaken_s3",
                "p2-gated-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(0, currency.sinkCalls.get(), "non-Core gated charge must post nothing");
        assertEquals(1, callbacks.get(), "gated charge reports undelivered outside the boundary");
        assertFalse(lastCharged.get(), "non-Core gated charge reports false, never a proven charge");

        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "p2-gated-refund", () -> true)
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "non-Core gated refund must post nothing");

        AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "p2-outcome-charge", outcome::set, () -> true);
        assertEquals(0, currency.sinkCalls.get(), "non-Core outcome charge must post nothing");
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());

        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_CHARGE_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_REFUND_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().noneMatch(r -> r.getMessage() != null && r.getMessage().contains(player.toString())),
                "P2 rejection logs must carry the fixed reason only, never the player UUID");

        // Contrast: the old 4/5-arg entries (requireSerializedHandoff=false) are unchanged even
        // on a require-proven-core client — they never claimed serialized pet handoff ordering.
        client.chargeSinkAsync(
                player,
                1_000L,
                "rtp_travel",
                "p2-legacy-5arg-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                });
        assertEquals(1, currency.sinkCalls.get(), "legacy 5-arg charge still posts exactly once");
        assertTrue(lastCharged.get());
        assertTrue(client.refundSinkAsync(player, 1_000L, "rtp_refund", "p2-legacy-4arg-refund").get());
        assertEquals(1, currency.sourceCalls.get(), "legacy 4-arg refund still posts exactly once");
    }

    @Test
    void requireProvenCoreWithUnprovenFlagRejectsSerializedHandoffEntriesWithZeroPosts() throws Exception {
        // require=true cannot rescue an unproven flag: with serializedHandoffProven=false the
        // capability is false and every serialized-handoff entry refuses with zero posts.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        EconomyClient client =
                seamClientRequireProvenCore(
                        currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()), false);
        assertFalse(client.supportsSerializedHandoff());

        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        client.chargeSinkAsync(
                player,
                1_000L,
                "pet_awaken_s3",
                "p2-unproven-gated-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(0, currency.sinkCalls.get(), "unproven-flag gated charge must post nothing");
        assertEquals(1, callbacks.get());
        assertFalse(lastCharged.get());

        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "p2-unproven-gated-refund", () -> true)
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "unproven-flag gated refund must post nothing");

        AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "p2-unproven-outcome-charge", outcome::set, () -> true);
        assertEquals(0, currency.sinkCalls.get(), "unproven-flag outcome charge must post nothing");
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
    }

    @Test
    void requireProvenCoreWithNoActiveEconomyFailsClosed() throws Exception {
        // Core not registered / economy not ACTIVE resolves to no active economy: fail closed.
        UUID player = UUID.randomUUID();
        EconomyClient client =
                seamClientRequireProvenCoreWithoutEconomy(
                        new AtomicBoolean(true), captureLogger(new ArrayList<>()), true);
        assertFalse(client.supportsSerializedHandoff(), "no active economy cannot prove the Core adapter");

        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        client.chargeSinkAsync(
                player,
                1_000L,
                "pet_awaken_s3",
                "p2-noeco-gated-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(1, callbacks.get(), "gated charge with no proven economy reports undelivered");
        assertFalse(lastCharged.get());
        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "p2-noeco-gated-refund", () -> true)
                        .get());
    }

    // ---------- Dot receipt c21813855399: registration provenance (plugin + main class + same classloader) ----------

    @Test
    void provenCoreRegistrationMatchesOnlyExactCoreFromFuguCoreOnSameClassLoader() {
        // Literal pins (not the production constants): exact CurrencyCore class, exact
        // FuguCore plugin name, exact FuguCorePlugin main class and the same classloader
        // must all hold. Class-name equality alone never proves implementation/build
        // identity — source-hash/proof-test matching stays with the verification record.
        assertTrue(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCore",
                        "FuguCore",
                        "dev.fugu.paper.FuguCorePlugin",
                        true));
        // Currency class: wrapper / alias / fake names never pass.
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCoreWrapper",
                        "FuguCore",
                        "dev.fugu.paper.FuguCorePlugin",
                        true));
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "CurrencyCore", "FuguCore", "dev.fugu.paper.FuguCorePlugin", true));
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        RecordingCurrency.class.getName(),
                        "FuguCore",
                        "dev.fugu.paper.FuguCorePlugin",
                        true));
        // Registering plugin name must be exactly FuguCore.
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCore",
                        "FuguCoreWrapper",
                        "dev.fugu.paper.FuguCorePlugin",
                        true));
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCore",
                        "fugucore",
                        "dev.fugu.paper.FuguCorePlugin",
                        true));
        // Registering plugin main class must be exactly FuguCorePlugin.
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCore",
                        "FuguCore",
                        "dev.fugu.paper.FuguCorePluginWrapper",
                        true));
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCore",
                        "FuguCore",
                        "dev.fugu.paper.OtherPlugin",
                        true));
        // Currency and registering plugin must share one classloader (same plugin jar).
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCore",
                        "FuguCore",
                        "dev.fugu.paper.FuguCorePlugin",
                        false));
        // Null / empty in every string position fails closed.
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        null, "FuguCore", "dev.fugu.paper.FuguCorePlugin", true));
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "", "FuguCore", "dev.fugu.paper.FuguCorePlugin", true));
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCore",
                        null,
                        "dev.fugu.paper.FuguCorePlugin",
                        true));
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCore", "", "dev.fugu.paper.FuguCorePlugin", true));
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCore", "FuguCore", null, true));
        assertFalse(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCore", "FuguCore", "", true));
    }

    @Test
    void provenRegistrationTrueButNonCoreFakeStillRejectsSerializedHandoffWithZeroPosts()
            throws Exception {
        // Registration flag true alone is insufficient: with require=true and the proven
        // flag asserted, a resolved ActiveEco carrying provenCoreRegistration=true but a
        // non-Core fake currency still fails the exact-class half of both
        // supportsSerializedHandoff and the boundary predicate (applied to the
        // boundary-current instance), so gated charge, gated refund and gated outcome charge
        // all post 0. Removing the class half of the AND would be caught by this test
        // together with the registration-false test below.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        List<LogRecord> logs = new ArrayList<>();
        EconomyClient client =
                seamClientRequireProvenCoreWithRegistration(
                        currency, new AtomicBoolean(true), captureLogger(logs), true, true);
        assertFalse(
                client.supportsSerializedHandoff(),
                "proven registration flag must not rescue a non-Core currency class");

        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        client.chargeSinkAsync(
                player,
                1_000L,
                "pet_awaken_s3",
                "reg-true-noncore-gated-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(0, currency.sinkCalls.get(), "non-Core gated charge must post nothing");
        assertEquals(1, callbacks.get(), "gated charge reports undelivered=false");
        assertFalse(lastCharged.get(), "non-Core gated charge reports false, never a proven charge");

        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "reg-true-noncore-gated-refund", () -> true)
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "non-Core gated refund must post nothing");

        AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "reg-true-noncore-outcome-charge", outcome::set, () -> true);
        assertEquals(0, currency.sinkCalls.get(), "non-Core outcome charge must post nothing");
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());

        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_CHARGE_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_REFUND_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().noneMatch(r -> r.getMessage() != null && r.getMessage().contains(player.toString())),
                "unproven logs must carry the fixed reason only, never the player UUID");

        // Contrast: the old 4/5-arg entries (requireSerializedHandoff=false) are unchanged.
        client.chargeSinkAsync(
                player, 1_000L, "rtp_travel", "reg-true-noncore-legacy-5arg-charge",
                charged -> lastCharged.set(charged));
        assertEquals(1, currency.sinkCalls.get(), "legacy 5-arg charge still posts exactly once");
        assertTrue(lastCharged.get());
        assertTrue(client.refundSinkAsync(player, 1_000L, "rtp_refund", "reg-true-noncore-legacy-4arg-refund").get());
        assertEquals(1, currency.sourceCalls.get(), "legacy 4-arg refund still posts exactly once");
    }

    @Test
    void unprovenRegistrationRejectsSerializedHandoffWithZeroPosts() throws Exception {
        // Registration-false half of the AND: the two-arg ActiveEco defaults
        // provenCoreRegistration=false and the three-arg constructor preserves an explicit
        // false. The exact-name/same-loader helper inputs pass on their own (asserted
        // below), so the false flag carried by the resolved ActiveEco is an independent
        // gate in supportsSerializedHandoff()/the boundary predicate — the fake's class
        // name independently fails too, and both conditions must hold. With require=true
        // and the proven flag asserted, gated charge/refund and gated outcome charge all post 0.
        RecordingCurrency currency = new RecordingCurrency();
        assertFalse(new EconomyClient.ActiveEco(currency, CTX).provenCoreRegistration());
        assertFalse(new EconomyClient.ActiveEco(currency, CTX, false).provenCoreRegistration());
        assertTrue(new EconomyClient.ActiveEco(currency, CTX, true).provenCoreRegistration());
        assertTrue(
                EconomyClient.isProvenCoreRegistration(
                        "dev.fugu.core.currency.CurrencyCore",
                        "FuguCore",
                        "dev.fugu.paper.FuguCorePlugin",
                        true),
                "exact names on the same classloader pass the helper; the ActiveEco flag is separate");

        UUID player = UUID.randomUUID();
        List<LogRecord> logs = new ArrayList<>();
        EconomyClient client =
                seamClientRequireProvenCoreWithRegistration(
                        currency, new AtomicBoolean(true), captureLogger(logs), true, false);
        assertFalse(
                client.supportsSerializedHandoff(),
                "unproven Core registration must not support serialized handoff");

        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        client.chargeSinkAsync(
                player,
                1_000L,
                "pet_awaken_s3",
                "reg-false-gated-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(0, currency.sinkCalls.get(), "unproven-registration gated charge must post nothing");
        assertEquals(1, callbacks.get(), "gated charge reports undelivered=false");
        assertFalse(lastCharged.get());

        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "reg-false-gated-refund", () -> true)
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "unproven-registration gated refund must post nothing");

        AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "reg-false-outcome-charge", outcome::set, () -> true);
        assertEquals(0, currency.sinkCalls.get(), "unproven-registration outcome charge must post nothing");
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());

        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_CHARGE_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_REFUND_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().noneMatch(r -> r.getMessage() != null && r.getMessage().contains(player.toString())),
                "unproven logs must carry the fixed reason only, never the player UUID");
    }

    @Test
    void requireProvenCoreWithMissingOrWrongProofVersionRejectsSerializedHandoffWithZeroPosts()
            throws Exception {
        // B-271 capability-version half of the runtime gate: with require=true, the proven
        // flag asserted and registration provenance true, a null (interface default) or other
        // serializedHandoffProofVersion must fail closed on every serialized-handoff entry —
        // supportsSerializedHandoff() false and gated charge/refund/outcome charge all
        // post 0. The approved token alone still cannot rescue a non-Core fake class (the
        // exact-class half is pinned in provenAdapterClassNameMatchesOnlyExactCurrencyCore).
        // The old 4/5-arg entries keep their legacy behavior throughout.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        List<LogRecord> logs = new ArrayList<>();
        EconomyClient client =
                seamClientRequireProvenCoreWithRegistration(
                        currency, new AtomicBoolean(true), captureLogger(logs), true, true);

        assertFalse(
                client.supportsSerializedHandoff(),
                "null proof version must not support serialized handoff");
        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "token-null-gated-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(0, currency.sinkCalls.get(), "null-token gated charge must post nothing");
        assertEquals(1, callbacks.get(), "gated charge reports undelivered=false");
        assertFalse(lastCharged.get());
        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "token-null-gated-refund", () -> true)
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "null-token gated refund must post nothing");
        AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "token-null-outcome-charge", outcome::set, () -> true);
        assertEquals(0, currency.sinkCalls.get(), "null-token outcome charge must post nothing");
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());

        currency.handoffProofVersion = "fugu-core-single-writer-enqueue-v999";
        assertFalse(
                client.supportsSerializedHandoff(),
                "other proof version must not support serialized handoff");
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "token-other-gated-charge", charged -> {}, () -> true);
        assertEquals(0, currency.sinkCalls.get(), "other-token gated charge must post nothing");
        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "token-other-gated-refund", () -> true)
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "other-token gated refund must post nothing");

        currency.handoffProofVersion = "fugu-core-single-writer-enqueue-v1";
        assertFalse(
                client.supportsSerializedHandoff(),
                "approved token alone must not rescue a non-Core fake class");
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "token-approved-noncore-gated-charge", charged -> {}, () -> true);
        assertEquals(0, currency.sinkCalls.get(), "approved-token non-Core gated charge must post nothing");
        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "token-approved-noncore-gated-refund", () -> true)
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "approved-token non-Core gated refund must post nothing");

        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_CHARGE_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_REFUND_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().noneMatch(r -> r.getMessage() != null && r.getMessage().contains(player.toString())),
                "unproven logs must carry the fixed reason only, never the player UUID");

        // Contrast: the old 4/5-arg entries (requireSerializedHandoff=false) are unchanged.
        client.chargeSinkAsync(
                player, 1_000L, "rtp_travel", "token-legacy-5arg-charge", charged -> lastCharged.set(charged));
        assertEquals(1, currency.sinkCalls.get(), "legacy 5-arg charge still posts exactly once");
        assertTrue(lastCharged.get());
        assertTrue(client.refundSinkAsync(player, 1_000L, "rtp_refund", "token-legacy-4arg-refund").get());
        assertEquals(1, currency.sourceCalls.get(), "legacy 4-arg refund still posts exactly once");
    }

    @Test
    void registrationSwappedToUnprovenAdapterAfterEntryCheckIsRejectedAtBoundaryWithZeroPosts()
            throws Exception {
        // B-271 current-generation binding (Dot hold 244d64ef): the supplier returns a first
        // adapter on the first resolution (consumed by the pre-dispatch supports check) and a
        // swapped in adapter (other proof version) afterwards. The flag-only entry fast path
        // resolves no provider, so exactly one authoritative re-resolution inside
        // DISPATCH_BOUNDARY adjudicates the swapped instance: registration provenance stays
        // true on both, so rejection comes from the boundary-current adapter verification
        // (exact class + approved token; a fake class can never pass the exact-class half —
        // see the exact-name pin — and the swapped token independently fails). Neither the
        // stolen first provider nor the swapped provider may be posted to.
        UUID player = UUID.randomUUID();
        RecordingCurrency first = new RecordingCurrency();
        first.handoffProofVersion = "fugu-core-single-writer-enqueue-v1";
        RecordingCurrency swapped = new RecordingCurrency();
        swapped.handoffProofVersion = "fugu-core-single-writer-enqueue-v999";
        AtomicInteger resolutions = new AtomicInteger();
        List<LogRecord> logs = new ArrayList<>();
        EconomyClient client =
                new EconomyClient(
                        null,
                        COIN,
                        () ->
                                Optional.of(
                                        new EconomyClient.ActiveEco(
                                                resolutions.incrementAndGet() == 1 ? first : swapped,
                                                CTX,
                                                true)),
                        () -> true,
                        task -> task.run(),
                        captureLogger(logs),
                        true,
                        true);
        assertFalse(
                client.supportsSerializedHandoff(),
                "first resolution consumed here; non-Core fake class fails the exact-class half");

        int beforeChargeResolutions = resolutions.get();
        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "swapped-gated-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(
                beforeChargeResolutions + 1,
                resolutions.get(),
                "exactly one authoritative re-resolution inside DISPATCH_BOUNDARY (flag-only fast path resolves nothing)");
        assertEquals(0, first.sinkCalls.get(), "stolen earlier provider must never be posted to");
        assertEquals(0, swapped.sinkCalls.get(), "boundary-current unproven adapter must post nothing");
        assertEquals(1, callbacks.get(), "boundary-rejected gated charge reports undelivered=false");
        assertFalse(lastCharged.get());

        int beforeRefundResolutions = resolutions.get();
        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "swapped-gated-refund", () -> true)
                        .get());
        assertEquals(
                beforeRefundResolutions + 1,
                resolutions.get(),
                "refund likewise re-resolves exactly once inside the boundary");
        assertEquals(0, first.sourceCalls.get(), "stolen earlier provider must never be posted to");
        assertEquals(0, swapped.sourceCalls.get(), "boundary-current unproven adapter must post nothing");

        // Strict handoff outcome route: the same boundary-current swapped registration is
        // adjudicated exactly once and rejected EXPLICIT_REJECTED with zero posts to either
        // the stolen first provider or the swapped unproven provider.
        int beforeOutcomeResolutions = resolutions.get();
        AtomicReference<EconomyClient.ChargeOutcome> swappedOutcome = new AtomicReference<>();
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "swapped-handoff-outcome-charge", swappedOutcome::set, () -> true);
        assertEquals(
                beforeOutcomeResolutions + 1,
                resolutions.get(),
                "handoff outcome likewise re-resolves exactly once inside the boundary");
        assertEquals(0, first.sinkCalls.get(), "handoff outcome must never post to the stolen provider");
        assertEquals(0, swapped.sinkCalls.get(), "handoff outcome must post nothing to the swapped adapter");
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, swappedOutcome.get());

        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_CHARGE_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_REFUND_DROP_LOG.equals(r.getMessage())));
        assertTrue(
                logs.stream().noneMatch(r -> r.getMessage() != null && r.getMessage().contains(player.toString())),
                "boundary swap rejection logs must carry the fixed reason only, never the player UUID");

        // Same-provider contrast under the proven seam (the real Core class side is pinned in
        // CurrencyCoreAsyncPostingTest): a stable provider still posts exactly once.
        EconomyClient stableClient =
                seamClient(first, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
        stableClient.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "swap-stable-charge", charged -> {}, () -> true);
        assertEquals(1, first.sinkCalls.get(), "same (stable) provider under the proven seam posts exactly once");
    }

    // ---------- B-271 (Dot receipt 2e7a8185): Currency/Control same generation ----------

    @Test
    void sameGenerationCoreRegistrationMatchesOnlySamePluginSameClassLoadersCoreControlUnchangedRefetchAndNonBlankVersion() {
        // Pure truth table (no Bukkit): dummy Object instances stand in for Plugin/provider
        // identities and distinct anonymous ClassLoaders stand in for distinct plugin jars.
        // Every conjunct is flipped independently below, so dropping any one production check
        // (same plugin instance, exact FuguCore name/main, classloader trio, control prefix,
        // non-blank loaded version, unchanged re-fetch) turns a false case true and fails here.
        Object sharedPlugin = new Object();
        Object otherPlugin = new Object();
        ClassLoader sharedLoader = new ClassLoader(null) {};
        ClassLoader otherLoader = new ClassLoader(null) {};
        String coreControl = "dev.fugu.core.control.ControlPlane";

        assertEquals("dev.fugu.core.", EconomyClient.PROVEN_CORE_CONTROL_PROVIDER_CLASS_PREFIX);
        assertTrue(EconomyClient.isProvenCoreControlProviderClassName(coreControl));
        assertFalse(EconomyClient.isProvenCoreControlProviderClassName("dev.fugu.core"));
        assertFalse(EconomyClient.isProvenCoreControlProviderClassName("dev.fugu.core."));
        assertFalse(
                EconomyClient.isProvenCoreControlProviderClassName("dev.fugu.coreevil.ControlPlane"));
        assertFalse(
                EconomyClient.isProvenCoreControlProviderClassName("dev.fugu.playerux.FakeControl"));
        assertFalse(EconomyClient.isProvenCoreControlProviderClassName(""));
        assertFalse(EconomyClient.isProvenCoreControlProviderClassName(null));
        assertTrue(EconomyClient.isNonBlankPluginVersion("26.2-87"));
        assertFalse(EconomyClient.isNonBlankPluginVersion(null));
        assertFalse(EconomyClient.isNonBlankPluginVersion(""));
        assertFalse(EconomyClient.isNonBlankPluginVersion("   "));

        // Direct literal end-to-end pins: all-good passes; exact plugin name/main variants fail.
        assertTrue(
                EconomyClient.isSameGenerationCoreRegistration(
                        sharedPlugin,
                        sharedPlugin,
                        "FuguCore",
                        "dev.fugu.paper.FuguCorePlugin",
                        sharedLoader,
                        sharedLoader,
                        sharedLoader,
                        coreControl,
                        "26.2-87",
                        true));
        assertFalse(
                EconomyClient.isSameGenerationCoreRegistration(
                        sharedPlugin,
                        sharedPlugin,
                        "FuguCoreWrapper",
                        "dev.fugu.paper.FuguCorePlugin",
                        sharedLoader,
                        sharedLoader,
                        sharedLoader,
                        coreControl,
                        "26.2-87",
                        true));
        assertFalse(
                EconomyClient.isSameGenerationCoreRegistration(
                        sharedPlugin,
                        sharedPlugin,
                        null,
                        "dev.fugu.paper.FuguCorePlugin",
                        sharedLoader,
                        sharedLoader,
                        sharedLoader,
                        coreControl,
                        "26.2-87",
                        true));
        assertFalse(
                EconomyClient.isSameGenerationCoreRegistration(
                        sharedPlugin,
                        sharedPlugin,
                        "FuguCore",
                        "dev.fugu.paper.OtherPlugin",
                        sharedLoader,
                        sharedLoader,
                        sharedLoader,
                        coreControl,
                        "26.2-87",
                        true));
        assertFalse(
                EconomyClient.isSameGenerationCoreRegistration(
                        sharedPlugin,
                        sharedPlugin,
                        "FuguCore",
                        null,
                        sharedLoader,
                        sharedLoader,
                        sharedLoader,
                        coreControl,
                        "26.2-87",
                        true));

        // Same plugin instance (identity, not just equal names): distinct/null plugins fail.
        assertTrue(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader,
                        coreControl, "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, otherPlugin, sharedLoader, sharedLoader, sharedLoader,
                        coreControl, "26.2-87", true));
        assertFalse(
                sameGeneration(
                        null, null, sharedLoader, sharedLoader, sharedLoader, coreControl,
                        "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, null, sharedLoader, sharedLoader, sharedLoader, coreControl,
                        "26.2-87", true));

        // Classloader trio: a mismatch in any one position (or a null loader) fails.
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, otherLoader, sharedLoader, sharedLoader,
                        coreControl, "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, otherLoader, sharedLoader,
                        coreControl, "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, otherLoader,
                        coreControl, "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, null, sharedLoader, sharedLoader, coreControl,
                        "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, null, sharedLoader, coreControl,
                        "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, null, coreControl,
                        "26.2-87", true));

        // Control provider must be Core-derived in every mismatch shape.
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader,
                        "dev.fugu.playerux.FakeControl", "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader,
                        "com.example.ControlPlane", "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader,
                        "dev.fugu.coreevil.ControlPlane", "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader,
                        "dev.fugu.core.", "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader, "",
                        "26.2-87", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader, null,
                        "26.2-87", true));

        // Loaded plugin version must be non-blank; re-fetch must be unchanged.
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader,
                        coreControl, null, true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader,
                        coreControl, "", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader,
                        coreControl, "   ", true));
        assertFalse(
                sameGeneration(
                        sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader,
                        coreControl, "26.2-87", false));

        // Re-fetch identity truth table: identical providers/plugins pass, any swap/null fails.
        Object currencyProvider = new Object();
        Object controlProvider = new Object();
        assertTrue(
                EconomyClient.isSameRegistrationGeneration(
                        currencyProvider, controlProvider, sharedPlugin, sharedPlugin,
                        currencyProvider, controlProvider, sharedPlugin, sharedPlugin));
        assertFalse(
                EconomyClient.isSameRegistrationGeneration(
                        currencyProvider, controlProvider, sharedPlugin, sharedPlugin,
                        new Object(), controlProvider, sharedPlugin, sharedPlugin));
        assertFalse(
                EconomyClient.isSameRegistrationGeneration(
                        currencyProvider, controlProvider, sharedPlugin, sharedPlugin,
                        currencyProvider, new Object(), sharedPlugin, sharedPlugin));
        assertFalse(
                EconomyClient.isSameRegistrationGeneration(
                        currencyProvider, controlProvider, sharedPlugin, sharedPlugin,
                        currencyProvider, controlProvider, otherPlugin, sharedPlugin));
        assertFalse(
                EconomyClient.isSameRegistrationGeneration(
                        currencyProvider, controlProvider, sharedPlugin, sharedPlugin,
                        currencyProvider, controlProvider, sharedPlugin, otherPlugin));
        assertFalse(
                EconomyClient.isSameRegistrationGeneration(
                        currencyProvider, controlProvider, sharedPlugin, sharedPlugin,
                        null, controlProvider, sharedPlugin, sharedPlugin));
        assertFalse(
                EconomyClient.isSameRegistrationGeneration(
                        currencyProvider, controlProvider, sharedPlugin, sharedPlugin,
                        currencyProvider, null, sharedPlugin, sharedPlugin));
        assertFalse(
                EconomyClient.isSameRegistrationGeneration(
                        null, controlProvider, sharedPlugin, sharedPlugin,
                        null, controlProvider, sharedPlugin, sharedPlugin));
    }

    @Test
    void sameGenerationMismatchViaSupplierSeamPostsNothingForGatedChargeRefundAndOutcomeCharge()
            throws Exception {
        // Seam-level post-0 proof for the three boundary-current mismatch shapes (different
        // registering plugin, different control classloader, registration replaced on re-fetch).
        // The supplier seam cannot run Bukkit identity checks, so it carries the pure helper's
        // result as ActiveEco.provenCoreRegistration exactly as the production Bukkit path folds
        // it (production mismatch => Optional.empty(), which the boundary likewise adjudicates
        // as unproven with the fixed log). The assertFalse on each precomputed flag keeps this
        // non-vacuous: a helper regression fails here before any posting assertion runs. The
        // approved proof token is set so the token alone cannot rescue a failed generation.
        Object sharedPlugin = new Object();
        Object otherPlugin = new Object();
        ClassLoader sharedLoader = new ClassLoader(null) {};
        ClassLoader otherLoader = new ClassLoader(null) {};
        String coreControl = "dev.fugu.core.control.ControlPlane";
        List<Boolean> mismatchedGenerationFlags =
                List.of(
                        sameGeneration(
                                sharedPlugin, otherPlugin, sharedLoader, sharedLoader, sharedLoader,
                                coreControl, "26.2-87", true),
                        sameGeneration(
                                sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, otherLoader,
                                coreControl, "26.2-87", true),
                        sameGeneration(
                                sharedPlugin, sharedPlugin, sharedLoader, sharedLoader, sharedLoader,
                                coreControl, "26.2-87", false));

        UUID player = UUID.randomUUID();
        for (boolean mismatchedGenerationFlag : mismatchedGenerationFlags) {
            assertFalse(
                    mismatchedGenerationFlag,
                    "precomputed same-generation mismatch must fail the pure helper");
            RecordingCurrency currency = new RecordingCurrency();
            currency.handoffProofVersion = "fugu-core-single-writer-enqueue-v1";
            assertFalse(
                    new EconomyClient.ActiveEco(currency, CTX, mismatchedGenerationFlag)
                            .provenCoreRegistration(),
                    "supplier seam carries the helper-failed generation as proven=false");
            List<LogRecord> logs = new ArrayList<>();
            EconomyClient client =
                    seamClientRequireProvenCoreWithRegistration(
                            currency, new AtomicBoolean(true), captureLogger(logs), true,
                            mismatchedGenerationFlag);
            assertFalse(
                    client.supportsSerializedHandoff(),
                    "same-generation mismatch must not support serialized handoff");

            AtomicInteger callbacks = new AtomicInteger();
            AtomicBoolean lastCharged = new AtomicBoolean(true);
            client.chargeSinkAsync(
                    player, 1_000L, "pet_awaken_s3", "samegen-gated-charge",
                    charged -> {
                        callbacks.incrementAndGet();
                        lastCharged.set(charged);
                    },
                    () -> true);
            assertEquals(0, currency.sinkCalls.get(), "same-generation mismatch gated charge posts 0");
            assertEquals(1, callbacks.get(), "gated charge reports undelivered=false");
            assertFalse(lastCharged.get());

            assertFalse(
                    client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "samegen-gated-refund",
                                    () -> true)
                            .get());
            assertEquals(
                    0, currency.sourceCalls.get(), "same-generation mismatch gated refund posts 0");

            AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
            client.chargeSinkHandoffOutcomeAsync(
                    player, 1_000L, "pet_awaken_s3", "samegen-outcome-charge", outcome::set, () -> true);
            assertEquals(0, currency.sinkCalls.get(), "same-generation mismatch outcome charge posts 0");
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());

            assertTrue(
                    logs.stream()
                            .anyMatch(r -> EconomyClient.UNPROVEN_HANDOFF_CHARGE_DROP_LOG.equals(r.getMessage())));
            assertTrue(
                    logs.stream()
                            .anyMatch(
                                    r -> EconomyClient.UNPROVEN_HANDOFF_REFUND_DROP_LOG.equals(r.getMessage())));
            assertTrue(
                    logs.stream()
                            .noneMatch(r -> r.getMessage() != null && r.getMessage().contains(player.toString())),
                    "same-generation rejection logs must carry the fixed reason only, never the player UUID");
        }
    }

    // ---------- B-271 follow-up: ChargeOutcome three-value API + legacy/strict separation ----------

    @Test
    void chargeOutcomeClassificationTruthTable() throws Exception {
        // Pure classifier over every error code via PostingResult.error(code) (empty status):
        // OK without COMMITTED -> UNKNOWN (malformed error(OK)); only VALIDATION_FAILED /
        // INVALID_ARGUMENT / IDEMPOTENCY_CONFLICT / QUEUE_FULL / STALE_CONTROL_EPOCH ->
        // EXPLICIT_REJECTED; COMMIT_UNKNOWN, INTERNAL and every other code -> UNKNOWN.
        // OK + COMMITTED -> CHARGED is proven by the committed() assertions below.
        for (FuguErrorCode code : FuguErrorCode.values()) {
            EconomyClient.ChargeOutcome expected;
            if (code == FuguErrorCode.OK) {
                expected = EconomyClient.ChargeOutcome.UNKNOWN;
            } else if (code == FuguErrorCode.VALIDATION_FAILED
                    || code == FuguErrorCode.INVALID_ARGUMENT
                    || code == FuguErrorCode.IDEMPOTENCY_CONFLICT
                    || code == FuguErrorCode.QUEUE_FULL
                    || code == FuguErrorCode.STALE_CONTROL_EPOCH) {
                expected = EconomyClient.ChargeOutcome.EXPLICIT_REJECTED;
            } else {
                expected = EconomyClient.ChargeOutcome.UNKNOWN;
            }
            assertEquals(
                    expected,
                    EconomyClient.classifyPostingResult(CurrencyService.PostingResult.error(code), null),
                    "code=" + code);
        }
        assertEquals(
                EconomyClient.ChargeOutcome.CHARGED,
                EconomyClient.classifyPostingResult(
                        CurrencyService.PostingResult.committed(new OperationId("op-ok"), false), null));
        // P3 hardening: OK alone never proves a charge — only OK + COMMITTED does. HELD /
        // RELEASED (and any other non-COMMITTED status, replay or not) and a malformed
        // error(OK) with empty status are UNKNOWN, never CHARGED.
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.classifyPostingResult(
                        CurrencyService.PostingResult.held(new OperationId("op-held"), false), null),
                "held (OK+HELD) must not classify as CHARGED");
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.classifyPostingResult(
                        CurrencyService.PostingResult.released(new OperationId("op-released"), false), null),
                "released (OK+RELEASED) must not classify as CHARGED");
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.classifyPostingResult(
                        CurrencyService.PostingResult.ok(
                                new OperationId("op-ok-held"), OperationStatus.HELD, true),
                        null),
                "ok(op, HELD, replay) must not classify as CHARGED");
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.classifyPostingResult(
                        CurrencyService.PostingResult.ok(
                                new OperationId("op-ok-held2"), OperationStatus.HELD, false),
                        null));
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.classifyPostingResult(
                        CurrencyService.PostingResult.ok(
                                new OperationId("op-ok-released"), OperationStatus.RELEASED, true),
                        null));
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.classifyPostingResult(
                        CurrencyService.PostingResult.error(FuguErrorCode.OK), null),
                "malformed error(OK) (empty status) is UNKNOWN, never CHARGED");
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.classifyPostingResult(null, null));
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.classifyPostingResult(
                        CurrencyService.PostingResult.committed(new OperationId("op-ok"), false),
                        new RuntimeException("boom")));
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.classifyPostingResult(
                        CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED),
                        new RuntimeException("boom")),
                "an exception dominates even an explicit code");

        // Pure completion gate for the outcome path: stopped drops, disabled neither delivers
        // nor (structurally) refunds, enabled delivers.
        AtomicInteger deliveries = new AtomicInteger();
        AtomicInteger drops = new AtomicInteger();
        EconomyClient.handleChargeOutcomeCompletion(
                true, true, EconomyClient.ChargeOutcome.CHARGED, deliveries::incrementAndGet, drops::incrementAndGet);
        assertEquals(1, drops.get());
        assertEquals(0, deliveries.get());
        EconomyClient.handleChargeOutcomeCompletion(
                false, false, EconomyClient.ChargeOutcome.CHARGED, deliveries::incrementAndGet, drops::incrementAndGet);
        assertEquals(0, deliveries.get(), "disabled outcome completion must not deliver");
        assertEquals(1, drops.get(), "disabled (not stopped) outcome completion is not a stopped drop");
        EconomyClient.handleChargeOutcomeCompletion(
                false, true, EconomyClient.ChargeOutcome.UNKNOWN, deliveries::incrementAndGet, drops::incrementAndGet);
        assertEquals(1, deliveries.get());

        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        // Pre-call invalid args / null ctx / unconnected currency: EXPLICIT_REJECTED, zero posts.
        assertEquals(
                EconomyClient.ChargeOutcome.EXPLICIT_REJECTED,
                EconomyClient.postSinkChargeOutcome(null, CTX, COIN, player, 100L, "r", "k", null).get());
        assertEquals(
                EconomyClient.ChargeOutcome.EXPLICIT_REJECTED,
                EconomyClient.postSinkChargeOutcome(currency, null, COIN, player, 100L, "r", "k", null).get());
        assertEquals(
                EconomyClient.ChargeOutcome.EXPLICIT_REJECTED,
                EconomyClient.postSinkChargeOutcome(currency, CTX, null, player, 100L, "r", "k", null).get());
        assertEquals(
                EconomyClient.ChargeOutcome.EXPLICIT_REJECTED,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, null, 100L, "r", "k", null).get());
        assertEquals(
                EconomyClient.ChargeOutcome.EXPLICIT_REJECTED,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, player, 0L, "r", "k", null).get());
        assertEquals(
                EconomyClient.ChargeOutcome.EXPLICIT_REJECTED,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, player, -1L, "r", "k", null).get());
        assertEquals(0, currency.sinkCalls.get(), "pre-call rejections must post nothing");

        // Synchronous exception from the post call itself: UNKNOWN (one attempted call).
        currency.throwOnSink = true;
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, player, 100L, "r", "k", null).get());
        assertEquals(1, currency.sinkCalls.get());
        currency.throwOnSink = false;

        // Null returned future / null result / failed future: UNKNOWN.
        currency.nullSinkFuture = true;
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, player, 100L, "r", "k", null).get());
        assertEquals(2, currency.sinkCalls.get());
        currency.nullSinkFuture = false;
        currency.sinkResult = CompletableFuture.<CurrencyService.PostingResult>completedFuture(null);
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, player, 100L, "r", "k", null).get());
        currency.sinkResult = CompletableFuture.failedFuture(new IllegalStateException("db"));
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, player, 100L, "r", "k", null).get());

        // Explicit vs unknown codes through the post itself.
        currency.sinkResult =
                CompletableFuture.completedFuture(CurrencyService.PostingResult.error(FuguErrorCode.QUEUE_FULL));
        assertEquals(
                EconomyClient.ChargeOutcome.EXPLICIT_REJECTED,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, player, 100L, "r", "k", null).get());
        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, player, 100L, "r", "k", null).get());
        currency.sinkResult =
                CompletableFuture.completedFuture(CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL));
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, player, 100L, "r", "k", null).get());
        // Non-COMMITTED OK through the post itself: UNKNOWN (never CHARGED).
        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.held(new OperationId("op-post-held"), false));
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, player, 100L, "r", "k", null).get());
        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.ok(
                                new OperationId("op-post-ok-held"), OperationStatus.HELD, true));
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.postSinkChargeOutcome(currency, CTX, COIN, player, 100L, "r", "k", null).get());

        // Boolean compatibility of the existing postSinkCharge: CHARGED -> true, else false.
        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.committed(new OperationId("op-bool-ok"), false));
        assertTrue(
                EconomyClient.postSinkCharge(currency, CTX, COIN, player, 100L, "r", "k", null).get());
        currency.sinkResult =
                CompletableFuture.completedFuture(CurrencyService.PostingResult.error(FuguErrorCode.QUEUE_FULL));
        assertFalse(
                EconomyClient.postSinkCharge(currency, CTX, COIN, player, 100L, "r", "k", null).get());
        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        assertFalse(
                EconomyClient.postSinkCharge(currency, CTX, COIN, player, 100L, "r", "k", null).get());
        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.held(new OperationId("op-bool-held"), false));
        assertFalse(
                EconomyClient.postSinkCharge(currency, CTX, COIN, player, 100L, "r", "k", null).get(),
                "held (OK+HELD) is UNKNOWN -> boolean false, never a proven charge");
    }

    @Test
    void gatedOutcomeChargeBoundaryRejectionsPostNothingAndDeliverExplicitRejected() throws Exception {
        UUID player = UUID.randomUUID();

        // Stopped (entry/boundary): zero sink and refund posts, EXPLICIT_REJECTED delivered.
        {
            RecordingCurrency currency = new RecordingCurrency();
            EconomyClient client =
                    seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            client.stop();
            AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
            client.chargeSinkHandoffOutcomeAsync(
                    player, 1_000L, "pet_awaken_s3", "outcome-stopped", outcome::set, () -> true);
            assertEquals(0, currency.sinkCalls.get(), "stopped outcome charge must post nothing");
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
            assertFalse(
                    client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "outcome-stopped-refund", () -> true)
                            .get());
            assertEquals(0, currency.sourceCalls.get(), "stopped gated refund must post nothing");
        }

        // Dispatch-gate denial and throwing gate, adjudicated at the boundary: zero posts.
        {
            RecordingCurrency currency = new RecordingCurrency();
            EconomyClient client =
                    seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            AtomicInteger gateEvals = new AtomicInteger();
            AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
            client.chargeSinkHandoffOutcomeAsync(
                    player, 1_000L, "pet_awaken_s3", "outcome-gate-denied", outcome::set,
                    () -> {
                        gateEvals.incrementAndGet();
                        return false;
                    });
            assertEquals(0, currency.sinkCalls.get(), "gate-denied outcome charge must post nothing");
            assertEquals(1, gateEvals.get(), "gate is evaluated inside the boundary");
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
            outcome.set(null);
            client.chargeSinkHandoffOutcomeAsync(
                    player, 1_000L, "pet_awaken_s3", "outcome-gate-throws", outcome::set,
                    () -> {
                        throw new IllegalStateException("gate boom");
                    });
            assertEquals(0, currency.sinkCalls.get(), "throwing gate must fail closed for outcome charge");
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
            assertFalse(
                    client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "outcome-gate-refund", () -> false)
                            .get());
            assertEquals(0, currency.sourceCalls.get(), "gate-denied gated refund must post nothing");
        }

        // Unproven handoff capability: zero posts, EXPLICIT_REJECTED.
        {
            RecordingCurrency currency = new RecordingCurrency();
            EconomyClient client =
                    seamClientUnproven(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
            client.chargeSinkHandoffOutcomeAsync(
                    player, 1_000L, "pet_awaken_s3", "outcome-unproven", outcome::set, () -> true);
            assertEquals(0, currency.sinkCalls.get(), "unproven outcome charge must post nothing");
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
        }

        // Invalid args on a proven, enabled client: zero posts, EXPLICIT_REJECTED each time.
        {
            RecordingCurrency currency = new RecordingCurrency();
            EconomyClient client =
                    seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
            client.chargeSinkHandoffOutcomeAsync(null, 1_000L, "pet_awaken_s3", "outcome-null-payer", outcome::set, () -> true);
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
            outcome.set(null);
            client.chargeSinkHandoffOutcomeAsync(player, 0L, "pet_awaken_s3", "outcome-zero-amount", outcome::set, () -> true);
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
            assertEquals(0, currency.sinkCalls.get(), "invalid-arg outcome charges must post nothing");
        }

        // No current strict economy (proven flag + require-Core seam, empty supplier): the
        // boundary adjudication rejects with zero posts (there is no fake to count here).
        {
            EconomyClient client =
                    seamClientRequireProvenCoreWithoutEconomy(
                            new AtomicBoolean(true), captureLogger(new ArrayList<>()), true);
            assertFalse(client.supportsSerializedHandoff());
            AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
            client.chargeSinkHandoffOutcomeAsync(
                    player, 1_000L, "pet_awaken_s3", "outcome-no-economy", outcome::set, () -> true);
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
        }
    }

    @Test
    void gatedOutcomeChargeClassifiesPostedResults() throws Exception {
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        EconomyClient client =
                seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
        AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();

        client.chargeSinkHandoffOutcomeAsync(player, 1_000L, "pet_awaken_s3", "outcome-post-ok", outcome::set, () -> true);
        assertEquals(EconomyClient.ChargeOutcome.CHARGED, outcome.get());
        assertEquals(1, currency.sinkCalls.get());

        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
        outcome.set(null);
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "outcome-post-validation", outcome::set, () -> true);
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
        assertEquals(2, currency.sinkCalls.get());

        currency.sinkResult =
                CompletableFuture.completedFuture(CurrencyService.PostingResult.error(FuguErrorCode.QUEUE_FULL));
        outcome.set(null);
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "outcome-post-queue", outcome::set, () -> true);
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
        assertEquals(3, currency.sinkCalls.get());

        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        outcome.set(null);
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "outcome-post-commit-unknown", outcome::set, () -> true);
        assertEquals(EconomyClient.ChargeOutcome.UNKNOWN, outcome.get());
        assertEquals(4, currency.sinkCalls.get());

        currency.sinkResult =
                CompletableFuture.completedFuture(CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL));
        outcome.set(null);
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "outcome-post-internal", outcome::set, () -> true);
        assertEquals(EconomyClient.ChargeOutcome.UNKNOWN, outcome.get());
        assertEquals(5, currency.sinkCalls.get());

        currency.sinkResult = CompletableFuture.failedFuture(new IllegalStateException("db"));
        outcome.set(null);
        client.chargeSinkHandoffOutcomeAsync(
                player, 1_000L, "pet_awaken_s3", "outcome-post-failed-future", outcome::set, () -> true);
        assertEquals(EconomyClient.ChargeOutcome.UNKNOWN, outcome.get());
        assertEquals(6, currency.sinkCalls.get());

        // Boolean gated compatibility on the same classification: UNKNOWN -> false, CHARGED -> true.
        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "outcome-bool-commit-unknown", charged -> lastCharged.set(charged),
                () -> true);
        assertFalse(lastCharged.get(), "gated boolean maps UNKNOWN to false");
        assertEquals(7, currency.sinkCalls.get());
        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.committed(new OperationId("op-bool-ok"), false));
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "outcome-bool-ok", charged -> lastCharged.set(charged), () -> true);
        assertTrue(lastCharged.get(), "gated boolean maps CHARGED to true");
        assertEquals(8, currency.sinkCalls.get());
    }

    @Test
    void handoffResultDistinguishesConfirmedInsufficientOtherExplicitPreDispatchAndUnknown()
            throws Exception {
        // Dot audit f9492460 P2: the detailed Pet result must separate a Core-proven
        // shortage (sink-post VALIDATION_FAILED is the Core's balance<amount code) from
        // every other explicit rejection and from every zero-post boundary refusal.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        EconomyClient client =
                seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
        AtomicReference<EconomyClient.ChargeResult> result = new AtomicReference<>();

        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
        client.chargeSinkHandoffResultAsync(
                player, 1_000L, "pet_awaken_s3", "result-validation", result::set, () -> true);
        assertNotNull(result.get());
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, result.get().outcome());
        assertEquals(
                EconomyClient.ChargeRejectionReason.INSUFFICIENT_FUNDS_CONFIRMED,
                result.get().rejectionReason());
        assertEquals(FuguErrorCode.VALIDATION_FAILED, result.get().errorCode());
        assertTrue(result.get().isConfirmedInsufficientFunds(), "VALIDATION_FAILED sink post is proven NSF");
        assertEquals(1, currency.sinkCalls.get());

        // Other explicit pre-commit codes: proven rejection, never a confirmed shortage.
        for (FuguErrorCode code :
                new FuguErrorCode[] {
                    FuguErrorCode.QUEUE_FULL,
                    FuguErrorCode.STALE_CONTROL_EPOCH,
                    FuguErrorCode.IDEMPOTENCY_CONFLICT,
                    FuguErrorCode.INVALID_ARGUMENT
                }) {
            result.set(null);
            currency.sinkResult =
                    CompletableFuture.completedFuture(CurrencyService.PostingResult.error(code));
            client.chargeSinkHandoffResultAsync(
                    player, 1_000L, "pet_awaken_s3", "result-other-" + code, result::set, () -> true);
            assertNotNull(result.get(), "code=" + code);
            assertEquals(
                    EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, result.get().outcome(), "code=" + code);
            assertEquals(
                    EconomyClient.ChargeRejectionReason.OTHER_EXPLICIT_REJECTION,
                    result.get().rejectionReason(),
                    "code=" + code);
            assertEquals(code, result.get().errorCode());
            assertFalse(
                    result.get().isConfirmedInsufficientFunds(),
                    "code=" + code + " must never read as a proven shortage");
        }
        assertEquals(5, currency.sinkCalls.get());

        // Unknown codes and a non-COMMITTED OK stay UNKNOWN (OK is CHARGED only when COMMITTED).
        for (FuguErrorCode code : new FuguErrorCode[] {FuguErrorCode.COMMIT_UNKNOWN, FuguErrorCode.INTERNAL}) {
            result.set(null);
            currency.sinkResult =
                    CompletableFuture.completedFuture(CurrencyService.PostingResult.error(code));
            client.chargeSinkHandoffResultAsync(
                    player, 1_000L, "pet_awaken_s3", "result-unknown-" + code, result::set, () -> true);
            assertEquals(EconomyClient.ChargeOutcome.UNKNOWN, result.get().outcome(), "code=" + code);
            assertEquals(
                    EconomyClient.ChargeRejectionReason.UNKNOWN, result.get().rejectionReason(), "code=" + code);
            assertFalse(result.get().isConfirmedInsufficientFunds());
        }
        result.set(null);
        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.held(new OperationId("op-result-held"), false));
        client.chargeSinkHandoffResultAsync(
                player, 1_000L, "pet_awaken_s3", "result-held", result::set, () -> true);
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                result.get().outcome(),
                "OK+HELD is UNKNOWN, never CHARGED");
        result.set(null);
        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.committed(new OperationId("op-result-ok"), false));
        client.chargeSinkHandoffResultAsync(
                player, 1_000L, "pet_awaken_s3", "result-ok", result::set, () -> true);
        assertEquals(EconomyClient.ChargeOutcome.CHARGED, result.get().outcome());
        assertEquals(EconomyClient.ChargeRejectionReason.NONE, result.get().rejectionReason());
        assertFalse(result.get().isConfirmedInsufficientFunds());
        assertEquals(9, currency.sinkCalls.get());

        // Pre-dispatch refusals: gate denial and invalid args post nothing and carry no code.
        int postsBefore = currency.sinkCalls.get();
        result.set(null);
        client.chargeSinkHandoffResultAsync(
                player, 1_000L, "pet_awaken_s3", "result-gate-denied", result::set, () -> false);
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, result.get().outcome());
        assertEquals(
                EconomyClient.ChargeRejectionReason.PRE_DISPATCH_REJECTION, result.get().rejectionReason());
        assertEquals(null, result.get().errorCode(), "pre-dispatch refusals carry no Core code");
        assertFalse(result.get().isConfirmedInsufficientFunds());
        result.set(null);
        client.chargeSinkHandoffResultAsync(
                null, 1_000L, "pet_awaken_s3", "result-null-payer", result::set, () -> true);
        assertEquals(
                EconomyClient.ChargeRejectionReason.PRE_DISPATCH_REJECTION, result.get().rejectionReason());
        assertEquals(postsBefore, currency.sinkCalls.get(), "pre-dispatch refusals must post nothing");

        // Stopped and unproven clients: zero posts, PRE_DISPATCH, no shutdown refund.
        {
            RecordingCurrency stoppedCurrency = new RecordingCurrency();
            EconomyClient stoppedClient =
                    seamClient(
                            stoppedCurrency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            stoppedClient.stop();
            result.set(null);
            stoppedClient.chargeSinkHandoffResultAsync(
                    player, 1_000L, "pet_awaken_s3", "result-stopped", result::set, () -> true);
            assertEquals(
                    EconomyClient.ChargeRejectionReason.PRE_DISPATCH_REJECTION,
                    result.get().rejectionReason());
            assertEquals(0, stoppedCurrency.sinkCalls.get());
            assertEquals(0, stoppedCurrency.sourceCalls.get(), "result path sends no shutdown refund");
        }
        {
            RecordingCurrency unprovenCurrency = new RecordingCurrency();
            EconomyClient unprovenClient =
                    seamClientUnproven(
                            unprovenCurrency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            result.set(null);
            unprovenClient.chargeSinkHandoffResultAsync(
                    player, 1_000L, "pet_awaken_s3", "result-unproven", result::set, () -> true);
            assertEquals(
                    EconomyClient.ChargeRejectionReason.PRE_DISPATCH_REJECTION,
                    result.get().rejectionReason());
            assertEquals(0, unprovenCurrency.sinkCalls.get(), "unproven result charge must post nothing");
        }
        {
            // No strict economy (proven flag + require-Core seam, empty supplier).
            EconomyClient noEconomyClient =
                    seamClientRequireProvenCoreWithoutEconomy(
                            new AtomicBoolean(true), captureLogger(new ArrayList<>()), true);
            result.set(null);
            noEconomyClient.chargeSinkHandoffResultAsync(
                    player, 1_000L, "pet_awaken_s3", "result-no-economy", result::set, () -> true);
            assertEquals(
                    EconomyClient.ChargeRejectionReason.PRE_DISPATCH_REJECTION,
                    result.get().rejectionReason(),
                    "registration-not-established is a pre-dispatch refusal, not a shortage");
        }
        {
            // Plugin disabled at entry: no delivery at all (compat), zero posts.
            RecordingCurrency disabledCurrency = new RecordingCurrency();
            EconomyClient disabledClient =
                    seamClient(
                            disabledCurrency, new AtomicBoolean(false), captureLogger(new ArrayList<>()));
            result.set(null);
            disabledClient.chargeSinkHandoffResultAsync(
                    player, 1_000L, "pet_awaken_s3", "result-disabled", result::set, () -> true);
            assertEquals(null, result.get(), "disabled-at-entry result charge delivers nothing");
            assertEquals(0, disabledCurrency.sinkCalls.get());
        }

        // Pure classifier edges: an exception dominates even the NSF code; malformed
        // error(OK) is UNKNOWN; pre-call invalid args are a pre-dispatch explicit rejection.
        var dominated =
                EconomyClient.classifyPostingResultDetailed(
                        CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED),
                        new RuntimeException("boom"));
        assertEquals(EconomyClient.ChargeOutcome.UNKNOWN, dominated.outcome());
        assertFalse(dominated.isConfirmedInsufficientFunds());
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                EconomyClient.classifyPostingResultDetailed(
                                CurrencyService.PostingResult.error(FuguErrorCode.OK), null)
                        .outcome());
        var precall =
                EconomyClient.postSinkChargeResult(null, CTX, COIN, player, 100L, "r", "k", null).get();
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, precall.outcome());
        assertEquals(
                EconomyClient.ChargeRejectionReason.PRE_DISPATCH_REJECTION, precall.rejectionReason());

        // Record normalization is fail-safe: CHARGED drops any shortage claim, a lossy
        // legacy EXPLICIT maps to reason UNKNOWN, and nulls read as UNKNOWN.
        assertEquals(
                EconomyClient.ChargeRejectionReason.NONE,
                new EconomyClient.ChargeResult(
                                EconomyClient.ChargeOutcome.CHARGED,
                                EconomyClient.ChargeRejectionReason.INSUFFICIENT_FUNDS_CONFIRMED,
                                null)
                        .rejectionReason());
        var legacy = EconomyClient.ChargeResult.fromOutcome(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED);
        assertEquals(EconomyClient.ChargeRejectionReason.UNKNOWN, legacy.rejectionReason());
        assertFalse(legacy.isConfirmedInsufficientFunds());
        assertEquals(
                EconomyClient.ChargeOutcome.UNKNOWN,
                new EconomyClient.ChargeResult(null, null, null).outcome());
    }

    @Test
    void gatedChargeAndOutcomeSendNoShutdownRefundWhenPluginDisabledOrStoppedAfterDispatch() {
        UUID player = UUID.randomUUID();

        // Outcome charge completing while disabled (never stopped): no callback, NO shutdown refund.
        {
            RecordingCurrency currency = new RecordingCurrency();
            CompletableFuture<CurrencyService.PostingResult> pending = new CompletableFuture<>();
            currency.sinkResult = pending;
            AtomicBoolean pluginEnabled = new AtomicBoolean(true);
            List<LogRecord> logs = new ArrayList<>();
            EconomyClient client = seamClient(currency, pluginEnabled, captureLogger(logs));
            AtomicInteger callbacks = new AtomicInteger();
            AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
            client.chargeSinkHandoffOutcomeAsync(
                    player, 1_000L, "pet_awaken_s3", "outcome-disabled-completion",
                    o -> {
                        callbacks.incrementAndGet();
                        outcome.set(o);
                    },
                    () -> true);
            assertEquals(1, currency.sinkCalls.get());
            pluginEnabled.set(false);
            assertFalse(client.isStopped(), "disabled but never stopped");
            pending.complete(CurrencyService.PostingResult.committed(new OperationId("op-outcome-disabled"), false));
            assertEquals(0, callbacks.get(), "disabled outcome completion delivers nothing");
            assertTrue(outcome.get() == null);
            assertEquals(
                    0,
                    currency.sourceCalls.get(),
                    "gated outcome path must never send an automatic shutdown refund");
            assertTrue(
                    logs.stream().noneMatch(
                            r -> r.getMessage() != null && r.getMessage().startsWith(EconomyClient.SHUTDOWN_REFUND_LOG)));
        }

        // Outcome charge completing after stop: callback dropped, no shutdown refund.
        {
            RecordingCurrency currency = new RecordingCurrency();
            CompletableFuture<CurrencyService.PostingResult> pending = new CompletableFuture<>();
            currency.sinkResult = pending;
            List<LogRecord> logs = new ArrayList<>();
            EconomyClient client =
                    seamClient(currency, new AtomicBoolean(true), captureLogger(logs));
            AtomicInteger callbacks = new AtomicInteger();
            client.chargeSinkHandoffOutcomeAsync(
                    player, 1_000L, "pet_awaken_s3", "outcome-stopped-completion",
                    o -> callbacks.incrementAndGet(), () -> true);
            assertEquals(1, currency.sinkCalls.get());
            client.stop();
            pending.complete(CurrencyService.PostingResult.committed(new OperationId("op-outcome-stopped"), false));
            assertEquals(0, callbacks.get(), "post-stop outcome completion must be dropped");
            assertEquals(0, currency.sourceCalls.get(), "post-stop outcome completion sends no shutdown refund");
            assertTrue(
                    logs.stream().anyMatch(r -> EconomyClient.STOPPED_CHARGE_DROP_LOG.equals(r.getMessage())));
        }

        // Gated boolean charge completing while disabled: likewise no shutdown refund.
        {
            RecordingCurrency currency = new RecordingCurrency();
            CompletableFuture<CurrencyService.PostingResult> pending = new CompletableFuture<>();
            currency.sinkResult = pending;
            AtomicBoolean pluginEnabled = new AtomicBoolean(true);
            List<LogRecord> logs = new ArrayList<>();
            EconomyClient client = seamClient(currency, pluginEnabled, captureLogger(logs));
            AtomicInteger callbacks = new AtomicInteger();
            client.chargeSinkAsync(
                    player, 1_000L, "pet_awaken_s3", "gated-bool-disabled-completion",
                    charged -> callbacks.incrementAndGet(), () -> true);
            assertEquals(1, currency.sinkCalls.get());
            pluginEnabled.set(false);
            pending.complete(CurrencyService.PostingResult.committed(new OperationId("op-gated-disabled"), false));
            assertEquals(0, callbacks.get());
            assertEquals(
                    0,
                    currency.sourceCalls.get(),
                    "gated boolean path must never send an automatic shutdown refund");
            assertTrue(
                    logs.stream().noneMatch(
                            r -> r.getMessage() != null && r.getMessage().startsWith(EconomyClient.SHUTDOWN_REFUND_LOG)));
        }

        // Legacy contrast (kept): the five-arg legacy charge completing while disabled but
        // never stopped DOES dispatch exactly one shutdown refund.
        {
            RecordingCurrency currency = new RecordingCurrency();
            CompletableFuture<CurrencyService.PostingResult> pending = new CompletableFuture<>();
            currency.sinkResult = pending;
            AtomicBoolean pluginEnabled = new AtomicBoolean(true);
            EconomyClient client =
                    seamClient(currency, pluginEnabled, captureLogger(new ArrayList<>()));
            client.chargeSinkAsync(player, 1_000L, "rtp_travel", "legacy-disabled-completion", charged -> {});
            assertEquals(1, currency.sinkCalls.get());
            pluginEnabled.set(false);
            pending.complete(CurrencyService.PostingResult.committed(new OperationId("op-legacy-disabled"), false));
            assertEquals(
                    1,
                    currency.sourceCalls.get(),
                    "legacy five-arg path keeps its shutdown-refund behaviour");
        }
    }

    @Test
    void legacyPathsWorkWhenStrictSameGenerationFailsButGatedPathsReject() throws Exception {
        // Strict/legacy separation (B-271 follow-up): the supplier seam carries
        // provenCoreRegistration=false (the seam-level shape of a same-generation mismatch;
        // on the production Bukkit path strict resolution returns empty instead) with the
        // approved proof token set, so the token alone cannot rescue the strict gate.
        // supportsSerializedHandoff and every gated entry reject with zero posts, while the
        // legacy entries (balance, five-arg charge, chargeAsync alias, four-arg refund,
        // activeControlContext) keep working under the HEAD registration/status conditions
        // that the supplier seam represents.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        currency.handoffProofVersion = "fugu-core-single-writer-enqueue-v1";
        EconomyClient client =
                seamClientRequireProvenCoreWithRegistration(
                        currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()), true, false);

        assertFalse(client.supportsSerializedHandoff(), "strict same-generation failure rejects the capability");
        assertTrue(client.activeEconomyStrict().isPresent(), "supplier seam returns its ActiveEco as-is (strict)");
        assertFalse(
                client.activeEconomyStrict().get().provenCoreRegistration(),
                "strict seam carries the failed generation as proven=false");

        // Legacy reads work immediately, before any posting.
        assertEquals(Optional.of(CTX), client.activeControlContext(), "legacy activeControlContext works");
        assertEquals(Optional.of(1_000_000L), client.balanceMinor(player), "legacy balanceMinor works");

        // Gated entries reject with zero posts.
        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(true);
        client.chargeSinkAsync(
                player, 1_000L, "pet_awaken_s3", "sep-gated-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> true);
        assertEquals(0, currency.sinkCalls.get(), "strict-failed gated charge posts nothing");
        assertEquals(1, callbacks.get());
        assertFalse(lastCharged.get());

        AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
        client.chargeSinkHandoffOutcomeAsync(player, 1_000L, "pet_awaken_s3", "sep-outcome-charge", outcome::set, () -> true);
        assertEquals(0, currency.sinkCalls.get(), "strict-failed outcome charge posts nothing");
        assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());

        assertFalse(
                client.refundSinkAsync(player, 1_000L, "pet_awaken_refund", "sep-gated-refund", () -> true).get());
        assertEquals(0, currency.sourceCalls.get(), "strict-failed gated refund posts nothing");

        // Legacy postings work exactly once each under the same client.
        client.chargeSinkAsync(
                player, 1_000L, "rtp_travel", "sep-legacy-5arg-charge",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                });
        assertEquals(1, currency.sinkCalls.get(), "legacy five-arg charge still posts exactly once");
        assertTrue(lastCharged.get());

        client.chargeAsync(
                player, null, 1_000L, "rtp_travel", "sep-legacy-chargeasync",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                });
        assertEquals(2, currency.sinkCalls.get(), "legacy chargeAsync alias still posts exactly once (HEAD delegation)");
        assertTrue(lastCharged.get());

        // Legacy-route three-value charge on the same strict-failed client: the legacy
        // outcome route (DeathKeep) does not require serialized-handoff proof, so it posts
        // exactly once and delivers CHARGED where the strict handoff outcome above delivered
        // EXPLICIT_REJECTED with zero posts.
        AtomicReference<EconomyClient.ChargeOutcome> legacyOutcome = new AtomicReference<>();
        client.chargeSinkOutcomeAsync(
                player, 1_000L, "death_keep", "sep-legacy-outcome-charge", legacyOutcome::set, () -> true);
        assertEquals(
                EconomyClient.ChargeOutcome.CHARGED,
                legacyOutcome.get(),
                "legacy outcome route posts under legacy registration conditions");
        assertEquals(3, currency.sinkCalls.get(), "legacy outcome charge posts exactly once");

        assertTrue(
                client.refundSinkAsync(player, 1_000L, "rtp_refund", "sep-legacy-4arg-refund").get());
        assertEquals(1, currency.sourceCalls.get(), "legacy four-arg refund still posts exactly once");

        assertEquals(Optional.of(CTX), client.activeControlContext(), "legacy activeControlContext still works");
        assertEquals(Optional.of(1_000_000L), client.balanceMinor(player), "legacy balanceMinor still works");
        assertFalse(client.supportsSerializedHandoff(), "strict gate stays closed throughout");
    }

    @Test
    void legacyOutcomeChargeTruthTableGateStopInvalidAndNoShutdownRefund() throws Exception {
        // Legacy-route three-value API (DeathKeep): legacy activeEconomy resolution only — the
        // serialized-handoff proven flag and strict registration/class/token proof are NOT
        // required — with the dispatch gate adjudicated inside DISPATCH_BOUNDARY. Proven
        // pre-post rejections (stop, gate, no economy, invalid args) post nothing and deliver
        // EXPLICIT_REJECTED; post-start exception/null/unknown codes deliver UNKNOWN; and a
        // completion landing while disabled or after stop sends NO shutdown refund (unlike the
        // legacy boolean five-arg entry), delivering no callback either.
        UUID player = UUID.randomUUID();

        // Separation on one unproven client: strict handoff refuses (0 posts), legacy posts.
        {
            RecordingCurrency currency = new RecordingCurrency();
            EconomyClient client =
                    seamClientUnproven(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
            client.chargeSinkHandoffOutcomeAsync(
                    player, 1_000L, "pet_awaken_s3", "legacy-sep-handoff", outcome::set, () -> true);
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
            assertEquals(0, currency.sinkCalls.get(), "strict handoff on unproven seam posts nothing");
            outcome.set(null);
            client.chargeSinkOutcomeAsync(
                    player, 1_000L, "death_keep", "legacy-sep-outcome", outcome::set, () -> true);
            assertEquals(
                    EconomyClient.ChargeOutcome.CHARGED,
                    outcome.get(),
                    "legacy outcome ignores the unproven serialized-handoff flag");
            assertEquals(1, currency.sinkCalls.get(), "legacy outcome posts exactly once");
        }

        // Gate denial / throwing gate inside the boundary: zero posts, EXPLICIT_REJECTED.
        {
            RecordingCurrency currency = new RecordingCurrency();
            EconomyClient client =
                    seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            AtomicInteger gateEvals = new AtomicInteger();
            AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
            client.chargeSinkOutcomeAsync(
                    player, 1_000L, "death_keep", "legacy-gate-denied", outcome::set,
                    () -> {
                        gateEvals.incrementAndGet();
                        return false;
                    });
            assertEquals(0, currency.sinkCalls.get(), "gate-denied legacy outcome posts nothing");
            assertEquals(1, gateEvals.get(), "legacy gate is evaluated inside the boundary");
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
            outcome.set(null);
            client.chargeSinkOutcomeAsync(
                    player, 1_000L, "death_keep", "legacy-gate-throws", outcome::set,
                    () -> {
                        throw new IllegalStateException("gate boom");
                    });
            assertEquals(0, currency.sinkCalls.get(), "throwing legacy gate fails closed with zero posts");
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
        }

        // Stopped and invalid / no-economy legacy dispatches: zero posts, EXPLICIT_REJECTED.
        {
            RecordingCurrency currency = new RecordingCurrency();
            EconomyClient client =
                    seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            client.stop();
            AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
            client.chargeSinkOutcomeAsync(
                    player, 1_000L, "death_keep", "legacy-stopped", outcome::set, () -> true);
            assertEquals(0, currency.sinkCalls.get(), "stopped legacy outcome posts nothing");
            assertEquals(0, currency.sourceCalls.get(), "stopped legacy outcome sends no refund");
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());

            RecordingCurrency currency2 = new RecordingCurrency();
            EconomyClient client2 =
                    seamClient(currency2, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            client2.chargeSinkOutcomeAsync(null, 1_000L, "death_keep", "legacy-null-payer", outcome::set, () -> true);
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
            outcome.set(null);
            client2.chargeSinkOutcomeAsync(player, 0L, "death_keep", "legacy-zero", outcome::set, () -> true);
            assertEquals(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED, outcome.get());
            assertEquals(0, currency2.sinkCalls.get(), "invalid-arg legacy outcome posts nothing");

            EconomyClient noEco =
                    seamClientWithoutEconomy(new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            outcome.set(null);
            noEco.chargeSinkOutcomeAsync(
                    player, 1_000L, "death_keep", "legacy-no-economy", outcome::set, () -> true);
            assertEquals(
                    EconomyClient.ChargeOutcome.EXPLICIT_REJECTED,
                    outcome.get(),
                    "no legacy active economy is a proven pre-post rejection");
        }

        // Post-start classification on the legacy route: COMMIT_UNKNOWN and a synchronous
        // post-call throw are UNKNOWN (never a proven rejection), one attempted post each.
        {
            RecordingCurrency currency = new RecordingCurrency();
            currency.sinkResult =
                    CompletableFuture.completedFuture(
                            CurrencyService.PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN));
            EconomyClient client =
                    seamClientUnproven(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            AtomicReference<EconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
            client.chargeSinkOutcomeAsync(
                    player, 1_000L, "death_keep", "legacy-post-commit-unknown", outcome::set, () -> true);
            assertEquals(EconomyClient.ChargeOutcome.UNKNOWN, outcome.get());
            assertEquals(1, currency.sinkCalls.get());
            currency.sinkResult =
                    CompletableFuture.completedFuture(
                            CurrencyService.PostingResult.committed(new OperationId("op-legacy-ok"), false));
            currency.throwOnSink = true;
            outcome.set(null);
            client.chargeSinkOutcomeAsync(
                    player, 1_000L, "death_keep", "legacy-post-sync-throw", outcome::set, () -> true);
            assertEquals(
                    EconomyClient.ChargeOutcome.UNKNOWN,
                    outcome.get(),
                    "synchronous post-call throw on the legacy route is UNKNOWN");
            assertEquals(2, currency.sinkCalls.get(), "the throwing post was attempted exactly once");
        }

        // In-flight legacy outcome completion while disabled (never stopped) or after stop:
        // no callback and NO shutdown refund — the exact opposite of the legacy boolean
        // five-arg entry proven in gatedChargeAndOutcomeSendNoShutdownRefund... contrast.
        {
            RecordingCurrency currency = new RecordingCurrency();
            CompletableFuture<CurrencyService.PostingResult> pending = new CompletableFuture<>();
            currency.sinkResult = pending;
            AtomicBoolean pluginEnabled = new AtomicBoolean(true);
            List<LogRecord> logs = new ArrayList<>();
            EconomyClient client =
                    seamClientUnproven(currency, pluginEnabled, captureLogger(logs));
            AtomicInteger callbacks = new AtomicInteger();
            client.chargeSinkOutcomeAsync(
                    player, 1_000L, "death_keep", "legacy-disabled-completion",
                    o -> callbacks.incrementAndGet(), () -> true);
            assertEquals(1, currency.sinkCalls.get());
            pluginEnabled.set(false);
            assertFalse(client.isStopped(), "disabled but never stopped");
            pending.complete(
                    CurrencyService.PostingResult.committed(new OperationId("op-legacy-disabled"), false));
            assertEquals(0, callbacks.get(), "disabled legacy outcome completion delivers nothing");
            assertEquals(
                    0,
                    currency.sourceCalls.get(),
                    "legacy outcome route must never send an automatic shutdown refund");
            assertTrue(
                    logs.stream().noneMatch(
                            r -> r.getMessage() != null
                                    && r.getMessage().startsWith(EconomyClient.SHUTDOWN_REFUND_LOG)));
        }
        {
            RecordingCurrency currency = new RecordingCurrency();
            CompletableFuture<CurrencyService.PostingResult> pending = new CompletableFuture<>();
            currency.sinkResult = pending;
            EconomyClient client =
                    seamClientUnproven(
                            currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
            AtomicInteger callbacks = new AtomicInteger();
            client.chargeSinkOutcomeAsync(
                    player, 1_000L, "death_keep", "legacy-stopped-completion",
                    o -> callbacks.incrementAndGet(), () -> true);
            assertEquals(1, currency.sinkCalls.get());
            client.stop();
            pending.complete(
                    CurrencyService.PostingResult.committed(new OperationId("op-legacy-stopped"), false));
            assertEquals(0, callbacks.get(), "post-stop legacy outcome completion is dropped");
            assertEquals(0, currency.sourceCalls.get(), "post-stop legacy outcome sends no shutdown refund");
        }
    }

    /** Truth-table shorthand pinning exact plugin name/main while varying the other conjuncts. */
    private static boolean sameGeneration(
            Object currencyPlugin,
            Object controlPlugin,
            ClassLoader currencyLoader,
            ClassLoader pluginLoader,
            ClassLoader controlLoader,
            String controlProviderClassName,
            String pluginVersion,
            boolean registrationsUnchangedOnReFetch) {
        return EconomyClient.isSameGenerationCoreRegistration(
                currencyPlugin,
                controlPlugin,
                EconomyClient.PROVEN_CORE_PLUGIN_NAME,
                EconomyClient.PROVEN_CORE_PLUGIN_MAIN_CLASS_NAME,
                currencyLoader,
                pluginLoader,
                controlLoader,
                controlProviderClassName,
                pluginVersion,
                registrationsUnchangedOnReFetch);
    }

    // ---------- Dot audit 6856449a: generation change vs irreversible post start, one boundary ----------

    @Test
    void generationLoadWaitsForChargePostStartedAtBoundaryThenStaleGatePostsNothing(@TempDir Path dir)
            throws Exception {
        // Direct ordering proof (not a stop-after-the-fact sequence): the fake sink post
        // starts inside DISPATCH_BOUNDARY and blocks on a latch. A PetRegistryStore.load()
        // from another thread must neither return nor advance the generation until that post
        // start completes, and the recorded event order must be post-start -> load-returned.
        // Removing load() or the post from the shared boundary lets loadReturned reach 1
        // (and the generation advance) while the post is still latched.
        UUID player = UUID.randomUUID();
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(store.saveSyncWithResult(), "pets.yml exists before the reload simulation");
        long generationBefore = store.currentGeneration();

        RecordingCurrency currency = new RecordingCurrency();
        currency.sinkEnteredLatch = new CountDownLatch(1);
        currency.sinkReleaseLatch = new CountDownLatch(1);
        EconomyClient client =
                seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
        AtomicInteger callbacks = new AtomicInteger();
        AtomicBoolean lastCharged = new AtomicBoolean(false);

        Thread dispatch =
                new Thread(
                        () ->
                                client.chargeSinkAsync(
                                        player,
                                        1_000L,
                                        "pet_acc_fang_collar",
                                        "gen-boundary-charge",
                                        charged -> {
                                            callbacks.incrementAndGet();
                                            lastCharged.set(charged);
                                        },
                                        () -> true),
                        "gen-boundary-charge-dispatch");
        dispatch.setDaemon(true);
        AtomicInteger loadReturned = new AtomicInteger();
        Thread loader =
                new Thread(
                        () -> {
                            store.load();
                            currency.events.add("load-returned-gen-" + store.currentGeneration());
                            loadReturned.incrementAndGet();
                        },
                        "gen-boundary-load");
        loader.setDaemon(true);
        try {
            dispatch.start();
            assertTrue(
                    currency.sinkEnteredLatch.await(5, TimeUnit.SECONDS),
                    "charge post must start inside the shared boundary");
            loader.start();
            Thread.sleep(250L);
            assertEquals(
                    0,
                    loadReturned.get(),
                    "load() must not return while a charge post is starting inside DISPATCH_BOUNDARY");
            assertEquals(
                    generationBefore,
                    store.currentGeneration(),
                    "generation must not advance while the post start is in flight");
            currency.sinkReleaseLatch.countDown();
            dispatch.join(5_000L);
            loader.join(5_000L);
            assertFalse(dispatch.isAlive());
            assertFalse(loader.isAlive(), "load() must finish once the boundary is released (no deadlock)");
        } finally {
            currency.sinkReleaseLatch.countDown();
        }

        assertEquals(1, loadReturned.get());
        assertEquals(generationBefore + 1, store.currentGeneration());
        assertEquals(1, currency.sinkCalls.get(), "only the charge started before the generation change may post");
        assertEquals(1, callbacks.get());
        assertTrue(lastCharged.get(), "the pre-change charge completes normally");
        int postIndex = currency.events.indexOf("post-sink-started");
        int loadIndex = currency.events.indexOf("load-returned-gen-" + (generationBefore + 1));
        assertTrue(
                postIndex >= 0 && loadIndex > postIndex,
                "event order must be post start -> load generation update: " + currency.events);

        // Reverse order, now that the load has completed first: a stale-generation gate is
        // adjudicated inside the boundary and posts nothing on either side.
        client.chargeSinkAsync(
                player,
                1_000L,
                "pet_acc_fang_collar",
                "gen-boundary-charge-stale",
                charged -> {
                    callbacks.incrementAndGet();
                    lastCharged.set(charged);
                },
                () -> store.currentGeneration() == generationBefore);
        assertEquals(1, currency.sinkCalls.get(), "stale-generation charge gate must post nothing");
        assertFalse(lastCharged.get(), "gate-rejected charge reports undelivered=false");
        assertFalse(
                client.refundSinkAsync(
                                player,
                                1_000L,
                                "pet_acc_refund",
                                "gen-boundary-refund-stale",
                                () -> store.currentGeneration() == generationBefore)
                        .get());
        assertEquals(0, currency.sourceCalls.get(), "stale-generation refund gate must post nothing");
    }

    @Test
    void generationLoadWaitsForRefundPostStartedAtBoundary(@TempDir Path dir) throws Exception {
        // Refund counterpart of the charge proof: the source-reward post starts inside
        // DISPATCH_BOUNDARY, load() waits, and only after release does the generation advance.
        UUID player = UUID.randomUUID();
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(store.saveSyncWithResult(), "pets.yml exists before the reload simulation");
        long generationBefore = store.currentGeneration();

        RecordingCurrency currency = new RecordingCurrency();
        currency.sourceEnteredLatch = new CountDownLatch(1);
        currency.sourceReleaseLatch = new CountDownLatch(1);
        EconomyClient client =
                seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
        AtomicReference<CompletableFuture<Boolean>> refundFuture = new AtomicReference<>();

        Thread dispatch =
                new Thread(
                        () ->
                                refundFuture.set(
                                        client.refundSinkAsync(
                                                player, 1_000L, "pet_acc_refund", "gen-boundary-refund", () -> true)),
                        "gen-boundary-refund-dispatch");
        dispatch.setDaemon(true);
        AtomicInteger loadReturned = new AtomicInteger();
        Thread loader =
                new Thread(
                        () -> {
                            store.load();
                            currency.events.add("load-returned-gen-" + store.currentGeneration());
                            loadReturned.incrementAndGet();
                        },
                        "gen-boundary-refund-load");
        loader.setDaemon(true);
        try {
            dispatch.start();
            assertTrue(
                    currency.sourceEnteredLatch.await(5, TimeUnit.SECONDS),
                    "refund post must start inside the shared boundary");
            loader.start();
            Thread.sleep(250L);
            assertEquals(
                    0,
                    loadReturned.get(),
                    "load() must not return while a refund post is starting inside DISPATCH_BOUNDARY");
            assertEquals(generationBefore, store.currentGeneration());
            currency.sourceReleaseLatch.countDown();
            dispatch.join(5_000L);
            loader.join(5_000L);
            assertFalse(dispatch.isAlive());
            assertFalse(loader.isAlive(), "load() must finish once the boundary is released (no deadlock)");
        } finally {
            currency.sourceReleaseLatch.countDown();
        }

        assertEquals(1, loadReturned.get());
        assertEquals(generationBefore + 1, store.currentGeneration());
        assertEquals(1, currency.sourceCalls.get(), "only the refund started before the generation change may post");
        assertNotNull(refundFuture.get());
        assertTrue(refundFuture.get().get(), "the pre-change refund post completes normally");
        int postIndex = currency.events.indexOf("post-source-started");
        int loadIndex = currency.events.indexOf("load-returned-gen-" + (generationBefore + 1));
        assertTrue(
                postIndex >= 0 && loadIndex > postIndex,
                "event order must be post start -> load generation update: " + currency.events);

        assertFalse(
                client.refundSinkAsync(
                                player,
                                1_000L,
                                "pet_acc_refund",
                                "gen-boundary-refund-stale",
                                () -> store.currentGeneration() == generationBefore)
                        .get());
        assertEquals(1, currency.sourceCalls.get(), "stale-generation refund gate must post nothing");
    }

    @Test
    void stopOnAnotherInstanceWaitsForPostStartedOnFirstInstance() throws Exception {
        // One static boundary for all instances (6856449a): stop() on a second client must
        // wait for a latch-blocked post started by the first client. With a per-instance
        // lock, stopReturned would reach 1 while the post is still latched.
        UUID player = UUID.randomUUID();
        RecordingCurrency currency = new RecordingCurrency();
        currency.sinkEnteredLatch = new CountDownLatch(1);
        currency.sinkReleaseLatch = new CountDownLatch(1);
        EconomyClient first =
                seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
        EconomyClient second =
                seamClient(currency, new AtomicBoolean(true), captureLogger(new ArrayList<>()));
        AtomicInteger callbacks = new AtomicInteger();

        Thread dispatch =
                new Thread(
                        () ->
                                first.chargeSinkAsync(
                                        player,
                                        1_000L,
                                        "pet_acc_fang_collar",
                                        "cross-instance-charge",
                                        charged -> callbacks.incrementAndGet(),
                                        () -> true),
                        "cross-instance-dispatch");
        dispatch.setDaemon(true);
        AtomicInteger stopReturned = new AtomicInteger();
        Thread stopper =
                new Thread(
                        () -> {
                            second.stop();
                            stopReturned.incrementAndGet();
                        },
                        "cross-instance-stop");
        stopper.setDaemon(true);
        try {
            dispatch.start();
            assertTrue(
                    currency.sinkEnteredLatch.await(5, TimeUnit.SECONDS),
                    "charge post must start inside the shared boundary");
            stopper.start();
            Thread.sleep(250L);
            assertEquals(
                    0,
                    stopReturned.get(),
                    "stop() on another instance must wait for the post started at the shared boundary");
            assertFalse(second.isStopped(), "the other instance's stop has not adjudicated yet");
            currency.sinkReleaseLatch.countDown();
            dispatch.join(5_000L);
            stopper.join(5_000L);
            assertFalse(dispatch.isAlive());
            assertFalse(stopper.isAlive(), "stop() must finish once the boundary is released (no deadlock)");
        } finally {
            currency.sinkReleaseLatch.countDown();
        }

        assertEquals(1, stopReturned.get());
        assertTrue(second.isStopped());
        assertFalse(first.isStopped(), "stopped state stays per-instance; only the boundary is shared");
        assertEquals(1, currency.sinkCalls.get());
        assertEquals(1, callbacks.get());

        // The stopped second instance posts nothing; the first instance still dispatches.
        assertFalse(second.refundSinkAsync(player, 1_000L, "pet_acc_refund", "cross-instance-refund").get());
        assertEquals(0, currency.sourceCalls.get(), "stopped second instance must post nothing");
        first.chargeSinkAsync(
                player, 1_000L, "pet_acc_fang_collar", "cross-instance-charge-ok", charged -> {}, () -> true);
        assertEquals(2, currency.sinkCalls.get(), "non-stopped first instance still posts exactly once more");
    }

    private static EconomyClient seamClient(
            RecordingCurrency currency, AtomicBoolean pluginEnabled, Logger logger) {
        // Dot audit P1 rationale: every pre-existing boundary/stop/generation expectation below
        // (exactly-one pre-stop post, zero post-stop posts) is retained unchanged, but the seam
        // now asserts the serialized-handoff capability explicitly — RecordingCurrency completes
        // its (simulated) handoff synchronously at entry while EconomyClient holds
        // DISPATCH_BOUNDARY, which is exactly the proven-adapter behavior these tests simulate
        // and which the production constructor now asserts via PRODUCTION_SERIALIZED_HANDOFF_PROVEN
        // on the basis of the real-Core proof.
        return new EconomyClient(
                null,
                COIN,
                () -> Optional.of(new EconomyClient.ActiveEco(currency, CTX)),
                pluginEnabled::get,
                task -> task.run(),
                logger,
                true);
    }

    private static EconomyClient seamClientUnproven(
            RecordingCurrency currency, AtomicBoolean pluginEnabled, Logger logger) {
        // Six-arg seam: capability defaults to false (unproven fake). The production
        // EconomyClient(JavaPlugin) asserts PRODUCTION_SERIALIZED_HANDOFF_PROVEN instead.
        return new EconomyClient(
                null,
                COIN,
                () -> Optional.of(new EconomyClient.ActiveEco(currency, CTX)),
                pluginEnabled::get,
                task -> task.run(),
                logger);
    }

    private static EconomyClient seamClientRequireProvenCore(
            RecordingCurrency currency, AtomicBoolean pluginEnabled, Logger logger, boolean proven) {
        // Eight-arg P2 seam: requireProvenCoreAdapter=true, as in production. The fake currency
        // is not the exact CurrencyCore class and the two-arg ActiveEco defaults
        // provenCoreRegistration=false, so supportsSerializedHandoff() and every gated entry
        // must fail closed regardless of the proven flag.
        return new EconomyClient(
                null,
                COIN,
                () -> Optional.of(new EconomyClient.ActiveEco(currency, CTX)),
                pluginEnabled::get,
                task -> task.run(),
                logger,
                proven,
                true);
    }

    private static EconomyClient seamClientRequireProvenCoreWithRegistration(
            RecordingCurrency currency,
            AtomicBoolean pluginEnabled,
            Logger logger,
            boolean proven,
            boolean provenCoreRegistration) {
        // Eight-arg seam with an explicit registration-provenance flag on the resolved
        // ActiveEco (three-arg record): isolates each half of the require=true AND —
        // provenance flag true still fails on the non-Core fake class, and provenance
        // false fails even though the proven flag is asserted.
        return new EconomyClient(
                null,
                COIN,
                () ->
                        Optional.of(
                                new EconomyClient.ActiveEco(currency, CTX, provenCoreRegistration)),
                pluginEnabled::get,
                task -> task.run(),
                logger,
                proven,
                true);
    }

    private static EconomyClient seamClientRequireProvenCoreWithoutEconomy(
            AtomicBoolean pluginEnabled, Logger logger, boolean proven) {
        return new EconomyClient(
                null,
                COIN,
                () -> Optional.empty(),
                pluginEnabled::get,
                task -> task.run(),
                logger,
                proven,
                true);
    }

    private static EconomyClient seamClientWithoutEconomy(AtomicBoolean pluginEnabled, Logger logger) {
        return new EconomyClient(
                null,
                COIN,
                () -> Optional.empty(),
                pluginEnabled::get,
                task -> task.run(),
                logger);
    }

    private static EconomyClient flippingCapabilityClient(RecordingCurrency currency, Logger logger) {
        // The active-economy supplier flips the capability to false when it is resolved. In
        // chargeSinkGated/refundSinkGated that resolution is now the authoritative
        // re-resolution inside synchronized(DISPATCH_BOUNDARY) (the entry fast path resolves
        // no provider), so a rejection can only come from the boundary adjudication on the
        // boundary-current instance (see the flipping test above).
        AtomicReference<EconomyClient> self = new AtomicReference<>();
        EconomyClient client =
                new EconomyClient(
                        null,
                        COIN,
                        () -> {
                            EconomyClient current = self.get();
                            if (current != null) {
                                current.setSerializedHandoffProvenForTest(false);
                            }
                            return Optional.of(new EconomyClient.ActiveEco(currency, CTX));
                        },
                        () -> true,
                        task -> task.run(),
                        logger,
                        true);
        self.set(client);
        return client;
    }

    private static Logger captureLogger(List<LogRecord> records) {
        Logger logger = Logger.getLogger("EconomyClientTest-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        logger.addHandler(
                new Handler() {
                    @Override
                    public void publish(LogRecord record) {
                        records.add(record);
                    }

                    @Override
                    public void flush() {}

                    @Override
                    public void close() {}
                });
        return logger;
    }

    private static final class RecordingCurrency implements CurrencyService {
        final OperationId heldOpId = new OperationId("op-held-1");
        final AtomicInteger sinkCalls = new AtomicInteger();
        final AtomicInteger sourceCalls = new AtomicInteger();
        final AtomicInteger holdCalls = new AtomicInteger();
        final AtomicInteger captureCalls = new AtomicInteger();
        final AtomicInteger releaseCalls = new AtomicInteger();
        // Ordered post-start events (6856449a boundary proofs): appended at post entry,
        // before any latch wait, so tests can order post starts against load() returns.
        final List<String> events = Collections.synchronizedList(new ArrayList<>());
        PostingRequest lastSinkRequest;
        PostingRequest lastSourceRequest;
        OperationId lastReleasedOpId;
        boolean throwOnSource;
        boolean throwOnCapture;
        // Score-outcome classification doubles: synchronous sink throw / null returned future.
        boolean throwOnSink;
        boolean nullSinkFuture;
        // Capability proof version reported to the runtime gate; null (default) mirrors the
        // CurrencyService default (unproven). Tests set the approved/other literal explicitly.
        volatile String handoffProofVersion;
        // Dispatch-boundary latches: when set, the fake post counts down {@code *EnteredLatch}
        // and waits on {@code *ReleaseLatch} from inside the post call — i.e. while EconomyClient
        // holds the shared DISPATCH_BOUNDARY — so tests can prove stop()/load() cannot complete
        // mid-dispatch.
        volatile CountDownLatch sinkEnteredLatch;
        volatile CountDownLatch sinkReleaseLatch;
        volatile CountDownLatch sourceEnteredLatch;
        volatile CountDownLatch sourceReleaseLatch;
        CompletableFuture<PostingResult> sinkResult =
                CompletableFuture.completedFuture(
                        PostingResult.committed(new OperationId("op-sink"), false));
        CompletableFuture<PostingResult> sourceResult =
                CompletableFuture.completedFuture(
                        PostingResult.committed(new OperationId("op-src"), false));
        CompletableFuture<PostingResult> captureResult =
                CompletableFuture.completedFuture(
                        PostingResult.committed(new OperationId("op-cap"), false));

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.ok(Money.ofMinor(COIN, 1_000_000L));
        }

        @Override
        public String serializedHandoffProofVersion() {
            return handoffProofVersion;
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletableFuture<PostingResult> postSourceRewardAsync(PostingRequest request) {
            sourceCalls.incrementAndGet();
            lastSourceRequest = request;
            events.add("post-source-started");
            awaitBoundaryLatch(sourceEnteredLatch, sourceReleaseLatch);
            if (throwOnSource) {
                throw new IllegalStateException("sync failure");
            }
            return sourceResult;
        }

        @Override
        public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
            sinkCalls.incrementAndGet();
            lastSinkRequest = request;
            events.add("post-sink-started");
            awaitBoundaryLatch(sinkEnteredLatch, sinkReleaseLatch);
            if (throwOnSink) {
                throw new IllegalStateException("sync sink failure");
            }
            if (nullSinkFuture) {
                return null;
            }
            return sinkResult;
        }

        private static void awaitBoundaryLatch(CountDownLatch entered, CountDownLatch release) {
            if (entered != null) {
                entered.countDown();
            }
            if (release != null) {
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        @Override
        public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
            holdCalls.incrementAndGet();
            return CompletableFuture.completedFuture(PostingResult.held(heldOpId, false));
        }

        @Override
        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
            captureCalls.incrementAndGet();
            if (throwOnCapture) {
                throw new IllegalStateException("sync capture failure");
            }
            return captureResult;
        }

        @Override
        public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
            releaseCalls.incrementAndGet();
            lastReleasedOpId = request.holdOperationId();
            return CompletableFuture.completedFuture(PostingResult.released(heldOpId, false));
        }
    }
}
