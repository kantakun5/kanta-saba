package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.life.payout.LifePayoutDispatcher;

/**
 * Payout gateway mapping (Slice 1 leg semantics, Slice 2A two-leg synthesis):
 * committed / retryable / permanent per leg, treasury-leg addressing, and
 * Bukkit-free fake Core currency.
 */
class BukkitLifeCurrencyGatewayTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String TREASURY_PLAYER = "00000000-0000-0000-0000-000000000001";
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
        static final Object NULL_FUTURE = new Object();

        final List<CurrencyService.PostingRequest> requests = new ArrayList<>();
        /** PostingResult | CompletableFuture&lt;PostingResult&gt; | RuntimeException | NULL_FUTURE */
        final Queue<Object> script = new ArrayDeque<>();
        int asyncCalls;

        CurrencyService.PostingRequest lastRequest() {
            return requests.get(requests.size() - 1);
        }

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
            requests.add(request);
            Object next = script.poll();
            if (next instanceof RuntimeException failure) {
                throw failure;
            }
            if (next == NULL_FUTURE) {
                return null;
            }
            if (next instanceof CompletableFuture<?> future) {
                @SuppressWarnings("unchecked")
                CompletableFuture<CurrencyService.PostingResult> typed =
                        (CompletableFuture<CurrencyService.PostingResult>) future;
                return typed;
            }
            if (next instanceof CurrencyService.PostingResult result) {
                return CompletableFuture.completedFuture(result);
            }
            return CompletableFuture.completedFuture(
                    CurrencyService.PostingResult.committed(new OperationId("op-1"), false));
        }
    }

    private static FakeLedger readyLedger(FakeCurrency currency) {
        FakeLedger ledger = new FakeLedger();
        ledger.currency = Optional.of(currency);
        ledger.context = Optional.of(CONTEXT);
        return ledger;
    }

    private static BukkitLifeCurrencyGateway readyGateway(FakeCurrency currency) {
        return new BukkitLifeCurrencyGateway(null, "fugu_coin", readyLedger(currency));
    }

    private static CurrencyService.PostingResult committed(String operationId) {
        return CurrencyService.PostingResult.committed(new OperationId(operationId), false);
    }

    private static CurrencyService.PostingResult committedWithoutOperation() {
        return new CurrencyService.PostingResult(FuguErrorCode.OK, Optional.empty(),
                Optional.of(OperationStatus.COMMITTED), false);
    }

    private static CurrencyService.PostingResult permanent(String operationId) {
        return new CurrencyService.PostingResult(FuguErrorCode.INVALID_ARGUMENT,
                Optional.of(new OperationId(operationId)), Optional.empty(), false);
    }

    private static LifePayoutDispatcher.GatewayReply send(BukkitLifeCurrencyGateway gateway) {
        return send(gateway, 250L, 0L);
    }

    private static LifePayoutDispatcher.GatewayReply send(BukkitLifeCurrencyGateway gateway,
                                                          long netMinor, long treasuryMinor) {
        return gateway.sendReward("key-1", PLAYER, netMinor, treasuryMinor,
                "quest_claim", "biz-1").join();
    }

    @Test
    void committedResultMapsToCommittedWithOperationIdAndExpectedRequest() {
        FakeCurrency currency = new FakeCurrency();
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        assertTrue(gateway.isReady());
        LifePayoutDispatcher.GatewayReply reply = send(gateway);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.COMMITTED, reply.outcome());
        assertEquals("op-1", reply.operationId());
        // treasuryMinor == 0: exactly one (player) leg is issued.
        assertEquals(1, currency.asyncCalls);
        CurrencyService.PostingRequest request = currency.lastRequest();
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
        currency.script.add(CurrencyService.PostingResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        LifePayoutDispatcher.GatewayReply reply = send(gateway);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, reply.outcome());
        assertNull(reply.operationId());
    }

    @Test
    void commitUnknownResultMapsToRetryableUnknown() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(CurrencyService.PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, send(gateway).outcome());
    }

    @Test
    void invalidArgumentMapsToPermanentRejected() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(CurrencyService.PostingResult.error(FuguErrorCode.INVALID_ARGUMENT));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        LifePayoutDispatcher.GatewayReply reply = send(gateway);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.PERMANENT_REJECTED, reply.outcome());
    }

    @Test
    void failedFutureMapsToRetryableUnknown() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(CompletableFuture.failedFuture(
                new IllegalStateException("connection lost")));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, send(gateway).outcome());
    }

    @Test
    void throwingAsyncCallMapsToRetryableUnknownWithoutThrowing() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(new IllegalStateException("core unavailable"));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, send(gateway).outcome());
    }

    @Test
    void nullFutureMapsToRetryableUnknown() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(FakeCurrency.NULL_FUTURE);
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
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
    void nullBlankAndNegativeArgumentsStayRetryableWithoutThrowing() {
        FakeCurrency currency = new FakeCurrency();
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN,
                gateway.sendReward(null, PLAYER, 10L, 0L, "quest_claim", "biz-1").join().outcome());
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN,
                gateway.sendReward("  ", PLAYER, 10L, 0L, "quest_claim", "biz-1").join().outcome());
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN,
                gateway.sendReward("key-1", null, 10L, 0L, "quest_claim", "biz-1").join().outcome());
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN,
                gateway.sendReward("key-1", PLAYER, -1L, 0L, "quest_claim", "biz-1").join().outcome());
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN,
                gateway.sendReward("key-1", PLAYER, 0L, -5L, "quest_claim", "biz-1").join().outcome());
        assertEquals(0, currency.asyncCalls);
    }

    @Test
    void bothZeroAmountsCommitWithoutAnyCall() {
        FakeCurrency currency = new FakeCurrency();
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        LifePayoutDispatcher.GatewayReply reply = send(gateway, 0L, 0L);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.COMMITTED, reply.outcome());
        assertNull(reply.operationId());
        assertEquals(0, currency.asyncCalls);
    }

    @Test
    void bothLegsCommitWithExpectedRequestsAndPlayerOperationWins() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(committed("op-player"));
        currency.script.add(committed("op-treasury"));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        LifePayoutDispatcher.GatewayReply reply = send(gateway, 250L, 125L);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.COMMITTED, reply.outcome());
        assertEquals("op-player", reply.operationId());
        assertEquals(2, currency.asyncCalls);
        CurrencyService.PostingRequest player = currency.requests.get(0);
        assertEquals("fugu-life:key-1", player.idempotencyKey().value());
        assertEquals(PLAYER.toString(), player.playerId().value());
        assertEquals("unused:sink", player.sinkAccountId().value());
        assertEquals("fugu_coin", player.amount().currencyId().value());
        assertEquals(250L, player.amount().amountMinor());
        assertEquals(CONTEXT, player.controlContext());
        assertEquals("fugu_life_payout:quest_claim", player.reason());
        CurrencyService.PostingRequest treasury = currency.requests.get(1);
        assertEquals("fugu-life:key-1:treasury", treasury.idempotencyKey().value());
        assertEquals(TREASURY_PLAYER, treasury.playerId().value());
        assertEquals("unused:sink", treasury.sinkAccountId().value());
        assertEquals("fugu_coin", treasury.amount().currencyId().value());
        assertEquals(125L, treasury.amount().amountMinor());
        assertEquals(CONTEXT, treasury.controlContext());
        assertEquals("fugu_life_tax_treasury", treasury.reason());
    }

    @Test
    void committedWithoutPlayerOperationFallsBackToTreasuryOperation() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(committedWithoutOperation());
        currency.script.add(committed("op-treasury"));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        LifePayoutDispatcher.GatewayReply reply = send(gateway, 250L, 125L);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.COMMITTED, reply.outcome());
        assertEquals("op-treasury", reply.operationId());
    }

    @Test
    void zeroNetSendsOnlyTreasuryLeg() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(committed("op-treasury"));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        LifePayoutDispatcher.GatewayReply reply = send(gateway, 0L, 125L);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.COMMITTED, reply.outcome());
        assertEquals("op-treasury", reply.operationId());
        assertEquals(1, currency.asyncCalls);
        CurrencyService.PostingRequest request = currency.lastRequest();
        assertEquals("fugu-life:key-1:treasury", request.idempotencyKey().value());
        assertEquals(TREASURY_PLAYER, request.playerId().value());
        assertEquals(125L, request.amount().amountMinor());
        assertEquals("fugu_life_tax_treasury", request.reason());
    }

    @Test
    void playerPermanentRejectionDominatesWithPlayerOperation() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(permanent("op-player-bad"));
        currency.script.add(committed("op-treasury"));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        LifePayoutDispatcher.GatewayReply reply = send(gateway, 250L, 125L);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.PERMANENT_REJECTED, reply.outcome());
        assertEquals("op-player-bad", reply.operationId());
        assertEquals(2, currency.asyncCalls);
    }

    @Test
    void treasuryPermanentRejectionDominatesWithTreasuryOperation() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(committed("op-player"));
        currency.script.add(permanent("op-treasury-bad"));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        LifePayoutDispatcher.GatewayReply reply = send(gateway, 250L, 125L);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.PERMANENT_REJECTED, reply.outcome());
        assertEquals("op-treasury-bad", reply.operationId());
        assertEquals(2, currency.asyncCalls);
    }

    @Test
    void retryableTreasuryLegDominatesCommittedPlayerLeg() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(committed("op-player"));
        currency.script.add(CurrencyService.PostingResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        LifePayoutDispatcher.GatewayReply reply = send(gateway, 250L, 125L);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN, reply.outcome());
        assertNull(reply.operationId());
    }

    @Test
    void commitUnknownTreasuryLegDominatesCommittedPlayerLeg() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(committed("op-player"));
        currency.script.add(CurrencyService.PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN,
                send(gateway, 250L, 125L).outcome());
    }

    @Test
    void throwingTreasuryLegStaysRetryableAndPlayerLegStillIssued() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(committed("op-player"));
        currency.script.add(new IllegalStateException("core unavailable"));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN,
                send(gateway, 250L, 125L).outcome());
        assertEquals(2, currency.asyncCalls);
        assertEquals(2, currency.requests.size());
    }

    @Test
    void failedTreasuryFutureStaysRetryable() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(committed("op-player"));
        currency.script.add(CompletableFuture.failedFuture(
                new IllegalStateException("connection lost")));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN,
                send(gateway, 250L, 125L).outcome());
    }

    @Test
    void nullTreasuryFutureStaysRetryable() {
        FakeCurrency currency = new FakeCurrency();
        currency.script.add(committed("op-player"));
        currency.script.add(FakeCurrency.NULL_FUTURE);
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        assertEquals(LifePayoutDispatcher.GatewayOutcome.RETRYABLE_UNKNOWN,
                send(gateway, 250L, 125L).outcome());
    }

    @Test
    void asyncPlayerLegCompletesSynthesisOnlyAfterBothLegsFinish() {
        FakeCurrency currency = new FakeCurrency();
        CompletableFuture<CurrencyService.PostingResult> pendingPlayer =
                new CompletableFuture<>();
        currency.script.add(pendingPlayer);
        currency.script.add(committed("op-treasury"));
        BukkitLifeCurrencyGateway gateway = readyGateway(currency);
        CompletableFuture<LifePayoutDispatcher.GatewayReply> combined =
                gateway.sendReward("key-1", PLAYER, 250L, 125L, "quest_claim", "biz-1");
        // Both legs are issued up front; synthesis waits for the pending leg.
        assertEquals(2, currency.asyncCalls);
        assertFalse(combined.isDone());
        pendingPlayer.complete(committed("op-player"));
        LifePayoutDispatcher.GatewayReply reply = combined.join();
        assertEquals(LifePayoutDispatcher.GatewayOutcome.COMMITTED, reply.outcome());
        assertEquals("op-player", reply.operationId());
    }
}
