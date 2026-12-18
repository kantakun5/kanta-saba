package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.life.payout.LifePayoutDispatcher;

/** Slice 1 payout gateway mapping: committed / retryable / permanent, Bukkit-free. */
class BukkitLifeCurrencyGatewayTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final ControlContext CONTEXT =
            new ControlContext(new DeploymentId("test-deployment"), 1L);

    private static final class FakeLedger implements BukkitLifeCurrencyGateway.LedgerGateway {
        Optional<CurrencyService> currency = Optional.empty();
        Optional<ControlContext> context = Optional.empty();
        boolean throwOnCurrency;
        boolean throwOnContext;

        @Override
        public Optional<CurrencyService> currencyService() {
            if (throwOnCurrency) {
                throw new IllegalStateException("ledger down");
            }
            return currency;
        }

        @Override
        public Optional<ControlContext> activeControlContext() {
            if (throwOnContext) {
                throw new IllegalStateException("control down");
            }
            return context;
        }
    }

    private static final class FakeCurrency implements CurrencyService {
        CurrencyService.PostingRequest lastRequest;
        int asyncCalls;
        CurrencyService.PostingResult nextResult =
                CurrencyService.PostingResult.committed(new OperationId("op-1"), false);
        CompletableFuture<CurrencyService.PostingResult> nextFuture;
        boolean throwOnAsync;
        boolean returnNullFuture;

        @Override
        public CurrencyService.BalanceResult getBalance(CurrencyService.BalanceRequest request) {
            return CurrencyService.BalanceResult.error(FuguErrorCode.OK);
        }

        @Override
        public CurrencyService.PostingResult postSourceReward(
                CurrencyService.PostingRequest request) {
            throw new UnsupportedOperationException("async entry point only");
        }

        @Override
        public CompletableFuture<CurrencyService.PostingResult> postSourceRewardAsync(
                CurrencyService.PostingRequest request) {
            asyncCalls++;
            lastRequest = request;
            if (throwOnAsync) {
                throw new IllegalStateException("core unavailable");
            }
            if (returnNullFuture) {
                return null;
            }
            return nextFuture != null ? nextFuture : CompletableFuture.completedFuture(nextResult);
        }
    }

    private static FakeLedger readyLedger(FakeCurrency currency) {
        FakeLedger ledger = new FakeLedger();
        ledger.currency = Optional.of(currency);
        ledger.context = Optional.of(CONTEXT);
        return ledger;
    }

    private static LifePayoutDispatcher.GatewayReply send(BukkitLifeCurrencyGateway gateway) {
        return gateway.sendReward("key-1", PLAYER, 250L, "quest_claim", "biz-1").join();
    }

    @Test
    void committedResultMapsToCommittedWithOperationIdAndExpectedRequest() {
        FakeCurrency currency = new FakeCurrency();
        BukkitLifeCurrencyGateway gateway =
                new BukkitLifeCurrencyGateway(null, "fugu_coin", readyLedger(currency));
        assertTrue(gateway.isReady());
        LifePayoutDispatcher.GatewayReply reply = send(gateway);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.COMMITTED, reply.outcome());
        assertEquals("op-1", reply.operationId());
        assertEquals(1, currency.asyncCalls);
        CurrencyService.PostingRequest request = currency.lastRequest;
        assertEquals("fugu-life:key-1", request.idempotencyKey().value());
        assertEquals(PLAYER.toString(), request.playerId().value());
        assertEquals("unused:sink", request.sinkAccountId().value());
        assertEquals("fugu_coin", request.amount().currencyId().value());
        assertEquals(250L, request.amount().amountMinor());
        assertEquals(CONTEXT, request.controlContext());
        assertEquals("fugu_life_payout:quest_claim", request.reason());
    }

    @Test
    void transientErrorResultsMapToRetryableUnknown() {
        FakeCurrency currency = new FakeCurrency();
        currency.nextResult = CurrencyService.PostingResult.error(FuguErrorCode.MAINTENANCE_REQUIRED);
        BukkitLifeCurrencyGateway gateway =
                new BukkitLifeCurrencyGateway(null, "fugu_coin", readyLedger(currency));
        LifePayoutDispatcher.GatewayReply reply = send(gateway);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, reply.outcome());
        assertNull(reply.operationId());
    }

    @Test
    void commitUnknownResultMapsToRetryableUnknown() {
        FakeCurrency currency = new FakeCurrency();
        currency.nextResult = CurrencyService.PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN);
        BukkitLifeCurrencyGateway gateway =
                new BukkitLifeCurrencyGateway(null, "fugu_coin", readyLedger(currency));
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, send(gateway).outcome());
    }

    @Test
    void invalidArgumentMapsToPermanentRejected() {
        FakeCurrency currency = new FakeCurrency();
        currency.nextResult = CurrencyService.PostingResult.error(FuguErrorCode.INVALID_ARGUMENT);
        BukkitLifeCurrencyGateway gateway =
                new BukkitLifeCurrencyGateway(null, "fugu_coin", readyLedger(currency));
        LifePayoutDispatcher.GatewayReply reply = send(gateway);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.PERMANENT_REJECTED, reply.outcome());
    }

    @Test
    void failedFutureMapsToRetryableUnknown() {
        FakeCurrency currency = new FakeCurrency();
        currency.nextFuture = CompletableFuture.failedFuture(
                new IllegalStateException("connection lost"));
        BukkitLifeCurrencyGateway gateway =
                new BukkitLifeCurrencyGateway(null, "fugu_coin", readyLedger(currency));
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, send(gateway).outcome());
    }

    @Test
    void throwingAsyncCallMapsToRetryableUnknownWithoutThrowing() {
        FakeCurrency currency = new FakeCurrency();
        currency.throwOnAsync = true;
        BukkitLifeCurrencyGateway gateway =
                new BukkitLifeCurrencyGateway(null, "fugu_coin", readyLedger(currency));
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, send(gateway).outcome());
    }

    @Test
    void nullFutureMapsToRetryableUnknown() {
        FakeCurrency currency = new FakeCurrency();
        currency.returnNullFuture = true;
        BukkitLifeCurrencyGateway gateway =
                new BukkitLifeCurrencyGateway(null, "fugu_coin", readyLedger(currency));
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, send(gateway).outcome());
    }

    @Test
    void notReadyLedgerShortCircuitsWithoutCallingCurrency() {
        FakeCurrency currency = new FakeCurrency();
        FakeLedger ledger = new FakeLedger();
        ledger.currency = Optional.of(currency);
        ledger.context = Optional.empty();
        BukkitLifeCurrencyGateway gateway =
                new BukkitLifeCurrencyGateway(null, "fugu_coin", ledger);
        assertFalse(gateway.isReady());
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, send(gateway).outcome());
        assertEquals(0, currency.asyncCalls);
    }

    @Test
    void throwingLedgerIsNeverReadyAndSendStaysRetryable() {
        FakeLedger ledger = new FakeLedger();
        ledger.throwOnCurrency = true;
        BukkitLifeCurrencyGateway gateway =
                new BukkitLifeCurrencyGateway(null, "fugu_coin", ledger);
        assertFalse(gateway.isReady());
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, send(gateway).outcome());
        FakeLedger contextDown = readyLedger(new FakeCurrency());
        contextDown.throwOnContext = true;
        BukkitLifeCurrencyGateway second =
                new BukkitLifeCurrencyGateway(null, "fugu_coin", contextDown);
        assertFalse(second.isReady());
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, send(second).outcome());
    }

    @Test
    void nullArgumentsStayRetryableWithoutThrowing() {
        FakeCurrency currency = new FakeCurrency();
        BukkitLifeCurrencyGateway gateway =
                new BukkitLifeCurrencyGateway(null, "fugu_coin", readyLedger(currency));
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN,
                gateway.sendReward(null, PLAYER, 10L, "quest_claim", "biz-1").join().outcome());
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN,
                gateway.sendReward("key-1", null, 10L, "quest_claim", "biz-1").join().outcome());
        assertEquals(0, currency.asyncCalls);
    }
}
