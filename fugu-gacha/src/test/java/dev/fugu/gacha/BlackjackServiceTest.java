package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import java.io.File;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlackjackServiceTest {
    @Test
    void requireOkRejectsNonOkAndNullPostingResults() {
        CompletableFuture<Void> okFuture =
                BlackjackService.requireOk(
                        CompletableFuture.completedFuture(
                                CurrencyService.PostingResult.released(new OperationId("op-1"), false)),
                        "bj-release");
        okFuture.join();

        CompletableFuture<Void> failed =
                BlackjackService.requireOk(
                        CompletableFuture.completedFuture(
                                CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED)),
                        "bj-win-transfer");
        CompletionException ex = assertThrows(CompletionException.class, failed::join);
        assertTrue(ex.getCause().getMessage().contains("VALIDATION_FAILED"));

        CompletableFuture<Void> nullResult =
                BlackjackService.requireOk(CompletableFuture.completedFuture(null), "bj-capture");
        assertThrows(CompletionException.class, nullResult::join);
    }

    @Test
    void recognizesAllBlackjackHoldReasonsAndExcludesOtherGames() {
        assertTrue(BlackjackService.isBlackjackHoldReason("blackjack"));
        assertTrue(BlackjackService.isBlackjackHoldReason("blackjack_insurance"));
        assertTrue(BlackjackService.isBlackjackHoldReason("blackjack_double"));
        assertFalse(BlackjackService.isBlackjackHoldReason("slot"));
        assertFalse(BlackjackService.isBlackjackHoldReason("coinflip"));
        assertFalse(BlackjackService.isBlackjackHoldReason(null));
    }

    @Test
    void computesWinTransferInMinor() {
        assertEquals(15_000L, BlackjackService.winTransferMinor(BlackjackMath.Outcome.PLAYER_BJ, 10_000L));
        assertEquals(10_000L, BlackjackService.winTransferMinor(BlackjackMath.Outcome.PLAYER_WIN, 10_000L));
        assertEquals(10_000L, BlackjackService.winTransferMinor(BlackjackMath.Outcome.DEALER_BUST, 10_000L));
        assertEquals(0L, BlackjackService.winTransferMinor(BlackjackMath.Outcome.PUSH, 10_000L));
        assertEquals(0L, BlackjackService.winTransferMinor(BlackjackMath.Outcome.PLAYER_BUST, 10_000L));
    }

    @Test
    void dealBlocksWhileOrphanReleaseInFlightUntilLastHoldSettles(@TempDir File tempDir) {
        assertEquals(
                BlackjackService.DealBlockReason.SESSION_ACTIVE,
                BlackjackService.checkDealBlock(true, true));
        assertEquals(
                BlackjackService.DealBlockReason.ORPHAN_SCAN_ACTIVE,
                BlackjackService.checkDealBlock(false, true));
        assertEquals(
                BlackjackService.DealBlockReason.NONE,
                BlackjackService.checkDealBlock(false, false));

        Logger logger = Logger.getLogger("bj-test");
        Instant now = Instant.parse("2026-10-17T12:00:00Z");
        String day = CasinoDay.dayKey(now);
        CasinoWagerBook book = new CasinoWagerBook(new File(tempDir, "bj-wager.yml"), logger);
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
                                return 1_000L;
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
        UUID playerId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        CasinoWagerGate.Attempt a1 = gate.begin(playerId, 10_000L);
        gate.attach(a1, "bj-op-1");
        CasinoWagerGate.Attempt a2 = gate.begin(playerId, 10_000L);
        gate.attach(a2, "bj-op-2");

        Map<String, CompletableFuture<CurrencyService.PostingResult>> pending =
                new HashMap<>();
        pending.put("bj-op-1", new CompletableFuture<>());
        pending.put("bj-op-2", new CompletableFuture<>());
        CurrencyService currency =
                new CurrencyService() {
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
                        return pending.get(request.holdOperationId().value());
                    }
                };
        Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
        inFlight.add(playerId);
        CurrencyId cid = new CurrencyId("fugu_coin");
        PlayerId pid = new PlayerId(playerId.toString());
        PlayerId sid = new PlayerId("00000000-0000-0000-0000-000000000001");
        List<CurrencyService.OpenHold> orphans =
                List.of(
                        new CurrencyService.OpenHold(
                                new OperationId("bj-op-1"), pid, sid, Money.ofMinor(cid, 10_000L), "blackjack"),
                        new CurrencyService.OpenHold(
                                new OperationId("bj-op-2"), pid, sid, Money.ofMinor(cid, 10_000L), "blackjack_double"));

        CompletableFuture<Void> all =
                BlackjackService.releaseOrphanHoldsAsync(
                        currency,
                        new ControlContext(new DeploymentId("test-deploy"), 1L),
                        gate,
                        playerId,
                        orphans,
                        inFlight,
                        hold -> {},
                        logger);
        assertTrue(inFlight.contains(playerId));

        pending.get("bj-op-1")
                .complete(CurrencyService.PostingResult.released(new OperationId("bj-op-1"), false));
        assertTrue(inFlight.contains(playerId));
        assertEquals(10_000L, book.wagered(playerId.toString(), day));

        pending.get("bj-op-2")
                .complete(CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL));
        all.join();
        assertFalse(inFlight.contains(playerId));
        assertEquals(10_000L, book.wagered(playerId.toString(), day));
    }

    @Test
    void shouldRunUiOnMainRejectsOffMainExecutionWhenPluginDisabled() {
        assertTrue(BlackjackService.shouldRunUiOnMain(true, true));
        assertTrue(BlackjackService.shouldRunUiOnMain(true, false));
        assertTrue(BlackjackService.shouldRunUiOnMain(false, true));
        assertFalse(BlackjackService.shouldRunUiOnMain(false, false));
    }
}
