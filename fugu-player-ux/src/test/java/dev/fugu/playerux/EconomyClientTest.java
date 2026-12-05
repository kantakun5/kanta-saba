package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.money.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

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
        PostingRequest lastSinkRequest;
        PostingRequest lastSourceRequest;
        OperationId lastReleasedOpId;
        boolean throwOnSource;
        boolean throwOnCapture;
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
        public PostingResult postSourceReward(PostingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletableFuture<PostingResult> postSourceRewardAsync(PostingRequest request) {
            sourceCalls.incrementAndGet();
            lastSourceRequest = request;
            if (throwOnSource) {
                throw new IllegalStateException("sync failure");
            }
            return sourceResult;
        }

        @Override
        public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
            sinkCalls.incrementAndGet();
            lastSinkRequest = request;
            return sinkResult;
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
