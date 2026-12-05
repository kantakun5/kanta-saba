package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CoinflipServiceTest {
    @TempDir File tempDir;

    @Test
    void formatsMaxStakeAndWinLineInMajorCoins() {
        assertEquals("上限超過 (最大=10000.00)", CoinflipService.formatMaxStakeError(1_000_000L, 2));
        assertEquals("コイントス結果: Taro の勝ち（金額=1.50 / 手数料 0%）", CoinflipService.formatWinLine("Taro", 150L, 2));
    }

    @Test
    void classifiesAllFourPairSettlementOutcomes() {
        assertEquals(CoinflipService.PairOutcome.COMPLETE, CoinflipService.classifyPairOutcome(true, true));
        assertEquals(
                CoinflipService.PairOutcome.RETRY_WINNER_RELEASE,
                CoinflipService.classifyPairOutcome(true, false));
        assertEquals(
                CoinflipService.PairOutcome.ABORT_LOSER_HOLD,
                CoinflipService.classifyPairOutcome(false, true));
        assertEquals(
                CoinflipService.PairOutcome.ABORT_BOTH_HOLDS,
                CoinflipService.classifyPairOutcome(false, false));
    }

    @Test
    void winnerReleaseRetryRecoversAfterLoserCaptured() {
        TestHarness h = newHarness();
        RecordingCurrency currency = new RecordingCurrency();
        currency.releaseOutcomes.add(CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL));
        currency.releaseOutcomes.add(CurrencyService.PostingResult.released(new OperationId("c-op"), false));

        CoinflipService.Settle settle =
                CoinflipService.settleDualHold(
                                currency,
                                h.ctx,
                                h.gate,
                                "cf-1",
                                new OperationId("c-op"),
                                new OperationId("t-op"),
                                true,
                                h.logger)
                        .join();

        assertTrue(settle.ok());
        assertTrue(settle.challengerWins());
        assertEquals(
                List.of("capture:t-op", "release:c-op", "release:c-op"),
                currency.calls);
        assertEquals(List.of("cf-1-rel", "cf-1-rel"), currency.releaseKeys);
        assertEquals(10_000L, h.book.wagered(h.challenger.toString(), h.day));
        assertEquals(10_000L, h.book.wagered(h.target.toString(), h.day));
    }

    @Test
    void failedLoserCaptureAbortsMatchAndReleasesLoserHoldAndVoidsWagers() {
        TestHarness h = newHarness();
        RecordingCurrency currency = new RecordingCurrency();
        currency.captureOutcomes.add(CurrencyService.PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));

        CoinflipService.Settle settle =
                CoinflipService.settleDualHold(
                                currency,
                                h.ctx,
                                h.gate,
                                "cf-2",
                                new OperationId("c-op"),
                                new OperationId("t-op"),
                                true,
                                h.logger)
                        .join();

        assertFalse(settle.ok());
        assertTrue(settle.message().contains("双方返却"));
        // c-op (winner) released normally; t-op (loser) capture failed -> aborted by release(t-op)
        assertEquals(
                List.of("capture:t-op", "release:c-op", "release:t-op"),
                currency.calls);
        // Both daily wager reservations voided cleanly
        assertEquals(0L, h.book.wagered(h.challenger.toString(), h.day));
        assertEquals(0L, h.book.wagered(h.target.toString(), h.day));
    }

    @Test
    void failedLoserCaptureWithFailedAbortReleaseReportsPendingRecoveryAndKeepsLoserWager() {
        TestHarness h = newHarness();
        RecordingCurrency currency = new RecordingCurrency();
        currency.captureOutcomes.add(CurrencyService.PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
        currency.releaseOutcomes.add(CurrencyService.PostingResult.released(new OperationId("c-op"), false));
        currency.releaseOutcomes.add(CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL));

        CoinflipService.Settle settle =
                CoinflipService.settleDualHold(
                                currency,
                                h.ctx,
                                h.gate,
                                "cf-2b",
                                new OperationId("c-op"),
                                new OperationId("t-op"),
                                true,
                                h.logger)
                        .join();

        assertFalse(settle.ok());
        assertFalse(settle.message().contains("双方返却"));
        assertTrue(settle.message().contains("再ログインまたは運営確認で復旧"));
        assertEquals(0L, h.book.wagered(h.challenger.toString(), h.day));
        assertEquals(10_000L, h.book.wagered(h.target.toString(), h.day));
    }

    @Test
    void dualFailureAttemptsToReleaseBothHoldsAndVoidsBothWagers() {
        TestHarness h = newHarness();
        RecordingCurrency currency = new RecordingCurrency();
        currency.captureOutcomes.add(CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL));
        currency.releaseOutcomes.add(CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL));
        // Recovery releases succeed
        currency.releaseOutcomes.add(CurrencyService.PostingResult.released(new OperationId("c-op"), false));
        currency.releaseOutcomes.add(CurrencyService.PostingResult.released(new OperationId("t-op"), false));

        CoinflipService.Settle settle =
                CoinflipService.settleDualHold(
                                currency,
                                h.ctx,
                                h.gate,
                                "cf-3",
                                new OperationId("c-op"),
                                new OperationId("t-op"),
                                false,
                                h.logger)
                        .join();

        assertFalse(settle.ok());
        assertEquals(0L, h.book.wagered(h.challenger.toString(), h.day));
        assertEquals(0L, h.book.wagered(h.target.toString(), h.day));
    }

    private TestHarness newHarness() {
        Logger logger = Logger.getLogger("coinflip-test");
        File file = new File(tempDir, UUID.randomUUID() + ".yml");
        CasinoWagerBook book = new CasinoWagerBook(file, logger);
        Instant now = Instant.parse("2026-10-17T12:00:00Z");
        String day = CasinoDay.dayKey(now);
        CasinoWagerGate gate =
                new CasinoWagerGate(
                        book,
                        new CasinoWagerGate.JobsGrossSource() {
                            @Override
                            public String dayKey(Instant instant) {
                                return day;
                            }

                            @Override
                            public long grossMinor(String playerId, String dayKey) {
                                return 0L;
                            }
                        },
                        new CasinoWagerGate.LimitSettings() {
                            @Override
                            public long minCoins() {
                                return 1000L;
                            }

                            @Override
                            public int scale() {
                                return 2;
                            }

                            @Override
                            public double jobsRatio() {
                                return 1.0D;
                            }
                        },
                        () -> now);
        UUID challenger = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID target = UUID.fromString("22222222-2222-2222-2222-222222222222");
        CasinoWagerGate.Attempt cAttempt = gate.begin(challenger, 10_000L);
        CasinoWagerGate.Attempt tAttempt = gate.begin(target, 10_000L);
        gate.attach(cAttempt, "c-op");
        gate.attach(tAttempt, "t-op");
        return new TestHarness(
                new ControlContext(new DeploymentId("test-deploy"), 1L),
                book,
                gate,
                logger,
                challenger,
                target,
                day);
    }

    private record TestHarness(
            ControlContext ctx,
            CasinoWagerBook book,
            CasinoWagerGate gate,
            Logger logger,
            UUID challenger,
            UUID target,
            String day) {}

    private static final class RecordingCurrency implements CurrencyService {
        final List<String> calls = new ArrayList<>();
        final List<String> releaseKeys = new ArrayList<>();
        final List<PostingResult> captureOutcomes = new ArrayList<>();
        final List<PostingResult> releaseOutcomes = new ArrayList<>();

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.error(FuguErrorCode.INTERNAL);
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            return PostingResult.error(FuguErrorCode.INTERNAL);
        }

        @Override
        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
            calls.add("capture:" + request.holdOperationId().value());
            PostingResult next =
                    captureOutcomes.isEmpty()
                            ? PostingResult.committed(request.holdOperationId(), false)
                            : captureOutcomes.remove(0);
            return CompletableFuture.completedFuture(next);
        }

        @Override
        public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
            calls.add("release:" + request.holdOperationId().value());
            releaseKeys.add(request.idempotencyKey().value());
            PostingResult next =
                    releaseOutcomes.isEmpty()
                            ? PostingResult.released(request.holdOperationId(), false)
                            : releaseOutcomes.remove(0);
            return CompletableFuture.completedFuture(next);
        }
    }
}
