package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class SlotServiceTest {
    @Test
    void enforcesMinStakeAndFormatsErrors() {
        assertEquals(10_000L, SlotService.clampDefaultStake(100L, 10_000L));
        assertEquals(20_000L, SlotService.clampDefaultStake(20_000L, 10_000L));

        assertEquals("金額が不正です", SlotService.validateStake(0L, 10_000L, 1_000_000L, 2));
        assertEquals("最低賭け金は 100.00 コインです", SlotService.validateStake(5_000L, 10_000L, 1_000_000L, 2));
        assertEquals("上限超過 最大=10000.00", SlotService.validateStake(1_000_001L, 10_000L, 1_000_000L, 2));
        assertNull(SlotService.validateStake(10_000L, 10_000L, 1_000_000L, 2));
    }

    @Test
    void classifiesHoldFailureDistinctFromPostReleaseWinTransferFailure() {
        assertEquals(SlotService.SettlementView.OK, SlotService.classifySettlement(true, true, null));
        assertEquals(
                SlotService.SettlementView.HOLD_FAILED,
                SlotService.classifySettlement(true, false, new IllegalStateException("release err")));
        assertEquals(
                SlotService.SettlementView.WIN_TRANSFER_FAILED,
                SlotService.classifySettlement(true, true, new IllegalStateException("treasury nsf")));
        assertEquals(
                SlotService.SettlementView.HOLD_FAILED,
                SlotService.classifySettlement(false, false, new IllegalStateException("capture err")));
    }

    @Test
    void retryHoldReusesExactInitialIdempotencyKeyAndDbChainCompletesWithoutScheduler() {
        RecordingCurrency currency = new RecordingCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("test-deploy"), 1L);
        CurrencyId currencyId = new CurrencyId("fugu_coin");
        UUID treasury = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID player = UUID.fromString("11111111-1111-1111-1111-111111111111");

        OperationId winOp = new OperationId("slot-op-win");
        AtomicBoolean winHoldSettled = new AtomicBoolean(false);
        SlotService.buildSettleChain(
                        currency, ctx, currencyId, treasury, player, winOp, true, 20_000L, winHoldSettled)
                .join();
        assertTrue(winHoldSettled.get());
        SlotService.executeRetryHold(currency, ctx, winOp, true, Logger.getLogger("slot-test")).join();

        OperationId loseOp = new OperationId("slot-op-lose");
        AtomicBoolean loseHoldSettled = new AtomicBoolean(false);
        SlotService.buildSettleChain(
                        currency, ctx, currencyId, treasury, player, loseOp, false, 0L, loseHoldSettled)
                .join();
        assertTrue(loseHoldSettled.get());
        SlotService.executeRetryHold(currency, ctx, loseOp, false, Logger.getLogger("slot-test")).join();

        assertEquals("slot-rel-slot-op-win", SlotService.holdSettleKey(winOp, true));
        assertEquals("slot-cap-slot-op-lose", SlotService.holdSettleKey(loseOp, false));
        assertEquals(List.of("slot-rel-slot-op-win", "slot-rel-slot-op-win"), currency.releaseKeys);
        assertEquals(List.of("slot-cap-slot-op-lose", "slot-cap-slot-op-lose"), currency.captureKeys);
    }

    @Test
    void shouldRunUiOnMainNeverRunsAsyncUiWhenPluginDisabled() {
        assertTrue(SlotService.shouldRunUiOnMain(true, true));
        assertTrue(SlotService.shouldRunUiOnMain(true, false));
        assertTrue(SlotService.shouldRunUiOnMain(false, true));
        assertFalse(SlotService.shouldRunUiOnMain(false, false));
    }

    private static final class RecordingCurrency implements CurrencyService {
        final List<String> releaseKeys = new ArrayList<>();
        final List<String> captureKeys = new ArrayList<>();

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.error(FuguErrorCode.INTERNAL);
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            return PostingResult.error(FuguErrorCode.INTERNAL);
        }

        @Override
        public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
            releaseKeys.add(request.idempotencyKey().value());
            return CompletableFuture.completedFuture(PostingResult.released(request.holdOperationId(), false));
        }

        @Override
        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
            captureKeys.add(request.idempotencyKey().value());
            return CompletableFuture.completedFuture(PostingResult.committed(request.holdOperationId(), false));
        }

        @Override
        public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
            return CompletableFuture.completedFuture(PostingResult.committed(new OperationId("win-tx"), false));
        }
    }
}
