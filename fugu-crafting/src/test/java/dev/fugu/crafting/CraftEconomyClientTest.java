package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.money.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class CraftEconomyClientTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final ControlContext CTX = new ControlContext(new DeploymentId("test"), 1L);

    @Test
    void classifyResultCoversAllOutcomes() {
        assertEquals(
                CraftEconomyClient.ChargeOutcome.FAILED,
                CraftEconomyClient.classifyResult(null));
        assertEquals(
                CraftEconomyClient.ChargeOutcome.CHARGED,
                CraftEconomyClient.classifyResult(
                        CurrencyService.PostingResult.committed(new OperationId("op-1"), false)));
        assertEquals(
                CraftEconomyClient.ChargeOutcome.INSUFFICIENT_FUNDS,
                CraftEconomyClient.classifyResult(
                        CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED)));
        assertEquals(
                CraftEconomyClient.ChargeOutcome.CORE_INACTIVE,
                CraftEconomyClient.classifyResult(
                        CurrencyService.PostingResult.error(FuguErrorCode.MAINTENANCE_REQUIRED)));
        assertEquals(
                CraftEconomyClient.ChargeOutcome.CORE_INACTIVE,
                CraftEconomyClient.classifyResult(
                        CurrencyService.PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH)));
        assertEquals(
                CraftEconomyClient.ChargeOutcome.CORE_INACTIVE,
                CraftEconomyClient.classifyResult(
                        CurrencyService.PostingResult.error(FuguErrorCode.ADMISSION_REJECTED)));
        assertEquals(
                CraftEconomyClient.ChargeOutcome.FAILED,
                CraftEconomyClient.classifyResult(
                        CurrencyService.PostingResult.error(FuguErrorCode.QUEUE_FULL)));
        assertEquals(
                CraftEconomyClient.ChargeOutcome.FAILED,
                CraftEconomyClient.classifyResult(
                        CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL)));
        assertEquals(
                CraftEconomyClient.ChargeOutcome.FAILED,
                CraftEconomyClient.classifyResult(
                        CurrencyService.PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN)));
    }

    @Test
    void postSinkChargeHandlesSuccessNsfExceptionsAndInvalidArgs() throws Exception {
        RecordingCurrency currency = new RecordingCurrency();
        UUID player = UUID.randomUUID();
        List<LogRecord> logs = new ArrayList<>();
        Logger logger = captureLogger(logs);

        assertEquals(
                CraftEconomyClient.ChargeOutcome.CHARGED,
                CraftEconomyClient.postSinkCharge(
                                currency, CTX, COIN, player, 50_000L, "reroll_full", "k1", logger)
                        .get());
        assertEquals(1, currency.sinkCalls.get());
        assertEquals("reroll_full", currency.lastSinkRequest.reason());
        assertEquals(CraftEconomyClient.UNUSED_SINK, currency.lastSinkRequest.sinkAccountId());
        assertEquals(50_000L, currency.lastSinkRequest.amount().amountMinor());

        // Invalid amount or null args short-circuit without calling CurrencyService
        assertEquals(
                CraftEconomyClient.ChargeOutcome.FAILED,
                CraftEconomyClient.postSinkCharge(
                                currency, CTX, COIN, player, 0L, "reroll_full", "k2", logger)
                        .get());
        assertEquals(
                CraftEconomyClient.ChargeOutcome.FAILED,
                CraftEconomyClient.postSinkCharge(
                                currency, CTX, COIN, null, 50_000L, "reroll_full", "k3", logger)
                        .get());
        assertEquals(1, currency.sinkCalls.get());

        // NSF
        currency.sinkResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
        assertEquals(
                CraftEconomyClient.ChargeOutcome.INSUFFICIENT_FUNDS,
                CraftEconomyClient.postSinkCharge(
                                currency, CTX, COIN, player, 50_000L, "reroll_full", "k4", logger)
                        .get());

        // Async failure
        currency.sinkResult = CompletableFuture.failedFuture(new IllegalStateException("async err"));
        assertEquals(
                CraftEconomyClient.ChargeOutcome.FAILED,
                CraftEconomyClient.postSinkCharge(
                                currency, CTX, COIN, player, 50_000L, "reroll_full", "k5", logger)
                        .get());

        // Synchronous exception
        currency.throwOnSink = true;
        assertEquals(
                CraftEconomyClient.ChargeOutcome.FAILED,
                CraftEconomyClient.postSinkCharge(
                                currency, CTX, COIN, player, 50_000L, "reroll_full", "k6", logger)
                        .get());
        assertEquals(2, logs.size());
        assertEquals(Level.WARNING, logs.get(0).getLevel());
        assertEquals(Level.WARNING, logs.get(1).getLevel());
    }

    @Test
    void handleChargeCompletionRefundsOnlyWhenDisabledAndCharged() {
        AtomicInteger deliveries = new AtomicInteger();
        AtomicInteger refunds = new AtomicInteger();

        CraftEconomyClient.handleChargeCompletion(
                true,
                CraftEconomyClient.ChargeOutcome.CHARGED,
                deliveries::incrementAndGet,
                refunds::incrementAndGet);
        assertEquals(1, deliveries.get());
        assertEquals(0, refunds.get());

        CraftEconomyClient.handleChargeCompletion(
                false,
                CraftEconomyClient.ChargeOutcome.CHARGED,
                deliveries::incrementAndGet,
                refunds::incrementAndGet);
        assertEquals(1, deliveries.get());
        assertEquals(1, refunds.get());

        CraftEconomyClient.handleChargeCompletion(
                false,
                CraftEconomyClient.ChargeOutcome.INSUFFICIENT_FUNDS,
                deliveries::incrementAndGet,
                refunds::incrementAndGet);
        CraftEconomyClient.handleChargeCompletion(
                false,
                CraftEconomyClient.ChargeOutcome.CORE_INACTIVE,
                deliveries::incrementAndGet,
                refunds::incrementAndGet);
        CraftEconomyClient.handleChargeCompletion(
                false,
                CraftEconomyClient.ChargeOutcome.FAILED,
                deliveries::incrementAndGet,
                refunds::incrementAndGet);
        CraftEconomyClient.handleChargeCompletion(
                false, null, deliveries::incrementAndGet, refunds::incrementAndGet);
        assertEquals(1, deliveries.get());
        assertEquals(1, refunds.get());
    }

    @Test
    void postSourceRewardHandlesValidAndInvalidInputs() throws Exception {
        RecordingCurrency currency = new RecordingCurrency();
        UUID player = UUID.randomUUID();
        List<LogRecord> logs = new ArrayList<>();
        Logger logger = captureLogger(logs);

        assertTrue(
                CraftEconomyClient.postSourceReward(
                                currency, CTX, COIN, player, 50_000L, "reroll_refund", "r1", logger)
                        .get());
        assertEquals(1, currency.sourceCalls.get());
        assertEquals("reroll_refund", currency.lastSourceRequest.reason());
        assertEquals(50_000L, currency.lastSourceRequest.amount().amountMinor());
        assertTrue(logs.isEmpty());

        // Invalid args
        assertFalse(
                CraftEconomyClient.postSourceReward(
                                currency, CTX, COIN, player, 0L, "reroll_refund", "r2", logger)
                        .get());
        assertFalse(
                CraftEconomyClient.postSourceReward(
                                null, CTX, COIN, player, 50_000L, "reroll_refund", "r3", logger)
                        .get());
        assertEquals(1, currency.sourceCalls.get());
        assertEquals(2, logs.size());

        // Non-OK code
        currency.sourceResult =
                CompletableFuture.completedFuture(
                        CurrencyService.PostingResult.error(FuguErrorCode.QUEUE_FULL));
        assertFalse(
                CraftEconomyClient.postSourceReward(
                                currency, CTX, COIN, player, 50_000L, "reroll_refund", "r4", logger)
                        .get());
        assertEquals(3, logs.size());

        // Sync exception
        currency.throwOnSource = true;
        assertFalse(
                CraftEconomyClient.postSourceReward(
                                currency, CTX, COIN, player, 50_000L, "reroll_refund", "r5", logger)
                        .get());
        assertEquals(4, logs.size());
    }

    @Test
    void buildIdemKeySanitizesSegments() {
        UUID player = UUID.fromString("11111111-2222-3333-4444-555555555555");
        assertEquals(
                "reroll_full-11111111-2222-3333-4444-555555555555-seq-1",
                CraftEconomyClient.buildIdemKey("reroll_full", player, "seq-1"));

        String sanitized = CraftEconomyClient.buildIdemKey(" reroll / full:v2 ", player, " s 1 ");
        assertEquals("reroll___full_v2-11111111-2222-3333-4444-555555555555-s_1", sanitized);
        assertEquals(sanitized, new IdempotencyKey(sanitized).value());

        String fallback = CraftEconomyClient.buildIdemKey("   ", null, null);
        assertTrue(fallback.startsWith("craft_reroll-unknown-"));
        assertFalse(fallback.endsWith("-"));
        assertEquals(fallback, new IdempotencyKey(fallback).value());
    }

    @Test
    void noopEconomyIsSafeWhenFuguCoreIsAbsent() throws Exception {
        CraftEconomy noop = CraftEconomy.noop();
        UUID player = UUID.randomUUID();
        assertFalse(noop.isAvailable());
        assertEquals(Optional.empty(), noop.balanceMinor(player));
        AtomicReference<CraftEconomyClient.ChargeOutcome> outcome = new AtomicReference<>();
        noop.chargeSinkAsync(player, 10_000L, "reroll", "k", outcome::set);
        assertEquals(CraftEconomyClient.ChargeOutcome.CORE_INACTIVE, outcome.get());
        assertFalse(noop.refundSinkAsync(player, 10_000L, "refund", "k").get());
    }

    private static Logger captureLogger(List<LogRecord> records) {
        Logger logger = Logger.getLogger("CraftEconomyClientTest-" + UUID.randomUUID());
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
        final AtomicInteger sinkCalls = new AtomicInteger();
        final AtomicInteger sourceCalls = new AtomicInteger();
        PostingRequest lastSinkRequest;
        PostingRequest lastSourceRequest;
        boolean throwOnSink;
        boolean throwOnSource;
        CompletableFuture<PostingResult> sinkResult =
                CompletableFuture.completedFuture(
                        PostingResult.committed(new OperationId("op-sink"), false));
        CompletableFuture<PostingResult> sourceResult =
                CompletableFuture.completedFuture(
                        PostingResult.committed(new OperationId("op-src"), false));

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
                throw new IllegalStateException("sync source failure");
            }
            return sourceResult;
        }

        @Override
        public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
            sinkCalls.incrementAndGet();
            lastSinkRequest = request;
            if (throwOnSink) {
                throw new IllegalStateException("sync sink failure");
            }
            return sinkResult;
        }
    }
}
