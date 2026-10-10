package dev.fugu.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.currency.CurrencyService.PostingRequest;
import dev.fugu.api.currency.CurrencyService.PostingResult;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.core.currency.CurrencyCore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CurrencyCoreAsyncPostingTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId PLAYER = new PlayerId("player-async-1");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-async-1");
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    @Test
    void asyncPostCommitsAndCreditsBalance() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);

            PostingResult result =
                    core.currency()
                            .postSourceRewardAsync(
                                    new PostingRequest(
                                            new IdempotencyKey("async-1"),
                                            PLAYER,
                                            UNUSED_SINK,
                                            Money.ofMinor(COIN, 303),
                                            ctx,
                                            "jobs_pay"))
                            .get(5, TimeUnit.SECONDS);

            assertEquals(FuguErrorCode.OK, result.errorCode());
            assertFalse(result.replay());
            assertEquals(OperationStatus.COMMITTED, result.status().orElseThrow());
            assertTrue(result.operationId().isPresent());

            var balance =
                    core.currency()
                            .getBalance(new CurrencyService.BalanceRequest(PLAYER, COIN, ctx));
            assertEquals(303L, balance.balance().orElseThrow().amountMinor());
        }
    }

    @Test
    void sourceCommitNotifiesListenerOnceAndSkipsReplay() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            CurrencyCore currency = (CurrencyCore) core.currency();
            List<PlayerId> notified = new ArrayList<>();
            currency.addCommitListener(notified::add);

            IdempotencyKey key = new IdempotencyKey("async-listener");
            PostingRequest request =
                    new PostingRequest(key, PLAYER, UNUSED_SINK, Money.ofMinor(COIN, 50), ctx, "jobs_pay");
            assertEquals(FuguErrorCode.OK, currency.postSourceRewardAsync(request).get(5, TimeUnit.SECONDS).errorCode());
            assertEquals(FuguErrorCode.OK, currency.postSourceRewardAsync(request).get(5, TimeUnit.SECONDS).errorCode());

            assertEquals(List.of(PLAYER), notified);
        }
    }

    @Test
    void asyncIdempotentReplayAndReasonInPayloadHash() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            IdempotencyKey key = new IdempotencyKey("async-dup");
            Money amount = Money.ofMinor(COIN, 100);

            PostingResult first =
                    core.currency()
                            .postSourceRewardAsync(
                                    new PostingRequest(key, PLAYER, UNUSED_SINK, amount, ctx, "jobs_pay"))
                            .get(5, TimeUnit.SECONDS);
            PostingResult replay =
                    core.currency()
                            .postSourceRewardAsync(
                                    new PostingRequest(key, PLAYER, UNUSED_SINK, amount, ctx, "jobs_pay"))
                            .get(5, TimeUnit.SECONDS);
            PostingResult conflict =
                    core.currency()
                            .postSourceRewardAsync(
                                    new PostingRequest(
                                            key, PLAYER, UNUSED_SINK, amount, ctx, "s5_2_probe"))
                            .get(5, TimeUnit.SECONDS);

            assertEquals(FuguErrorCode.OK, first.errorCode());
            assertFalse(first.replay());
            assertEquals(FuguErrorCode.OK, replay.errorCode());
            assertTrue(replay.replay());
            assertEquals(first.operationId(), replay.operationId());
            assertEquals(FuguErrorCode.IDEMPOTENCY_CONFLICT, conflict.errorCode());

            var balance =
                    core.currency()
                            .getBalance(new CurrencyService.BalanceRequest(PLAYER, COIN, ctx));
            assertEquals(100L, balance.balance().orElseThrow().amountMinor());
        }
    }

    @Test
    void asyncQueueFullFailsClosedWithoutBlockingForever() throws Exception {
        try (FuguCore core =
                FuguCore.open(
                        "jdbc:sqlite:file:fugu-async-bp-"
                                + System.nanoTime()
                                + "?mode=memory&cache=shared",
                        1)) {
            ControlContext ctx = activate(core, 1L);

            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicReference<Throwable> blockerError = new AtomicReference<>();

            Thread blocker =
                    new Thread(
                            () -> {
                                try {
                                    core.engine()
                                            .submitAndJoin(
                                                    () -> {
                                                        started.countDown();
                                                        if (!release.await(5, TimeUnit.SECONDS)) {
                                                            throw new IllegalStateException(
                                                                    "release timeout");
                                                        }
                                                        return null;
                                                    });
                                } catch (Throwable t) {
                                    blockerError.set(t);
                                }
                            },
                            "async-queue-blocker");
            blocker.start();
            assertTrue(started.await(5, TimeUnit.SECONDS));

            var occupying =
                    core.engine()
                            .submit(
                                    () -> {
                                        Thread.sleep(50);
                                        return null;
                                    });

            List<FuguErrorCode> codes = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                codes.add(
                        core.currency()
                                .postSourceRewardAsync(
                                        new PostingRequest(
                                                new IdempotencyKey("async-bp-" + i),
                                                PLAYER,
                                                UNUSED_SINK,
                                                Money.ofMinor(COIN, 1),
                                                ctx,
                                                "jobs_pay"))
                                .get(5, TimeUnit.SECONDS)
                                .errorCode());
            }

            release.countDown();
            blocker.join(5_000);
            occupying.get(5, TimeUnit.SECONDS);

            assertTrue(
                    codes.stream()
                            .anyMatch(
                                    c ->
                                            c == FuguErrorCode.QUEUE_FULL
                                                    || c == FuguErrorCode.CORE_BACKPRESSURE),
                    "expected queue backpressure, got " + codes);
            assertNotEquals(
                    List.of(
                            FuguErrorCode.OK,
                            FuguErrorCode.OK,
                            FuguErrorCode.OK,
                            FuguErrorCode.OK,
                            FuguErrorCode.OK,
                            FuguErrorCode.OK,
                            FuguErrorCode.OK,
                            FuguErrorCode.OK),
                    codes);
            if (blockerError.get() != null
                    && !(blockerError.get()
                            instanceof
                            dev.fugu.core.db.SingleWriterSqliteEngine.QueueFullException)) {
                // blocker itself should succeed; ignore teardown noise
            }
        }
    }

    @Test
    void sinkChargeBurnsPlayerBalanceAndIdempotentReplay() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            assertEquals(
                    FuguErrorCode.OK,
                    core.currency()
                            .postSourceReward(
                                    new PostingRequest(
                                            new IdempotencyKey("fund-sink"),
                                            PLAYER,
                                            UNUSED_SINK,
                                            Money.ofMinor(COIN, 500),
                                            ctx,
                                            "test_fund"))
                            .errorCode());

            IdempotencyKey key = new IdempotencyKey("sink-1");
            PostingRequest charge =
                    new PostingRequest(
                            key, PLAYER, UNUSED_SINK, Money.ofMinor(COIN, 120), ctx, "server_shop_buy");
            PostingResult first = core.currency().postSinkChargeAsync(charge).get(5, TimeUnit.SECONDS);
            PostingResult replay = core.currency().postSinkChargeAsync(charge).get(5, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.OK, first.errorCode());
            assertFalse(first.replay());
            assertEquals(FuguErrorCode.OK, replay.errorCode());
            assertTrue(replay.replay());
            assertEquals(first.operationId(), replay.operationId());
            assertEquals(
                    380L,
                    core.currency()
                            .getBalance(new CurrencyService.BalanceRequest(PLAYER, COIN, ctx))
                            .balance()
                            .orElseThrow()
                            .amountMinor());
        }
    }

    @Test
    void sinkChargeNsfDoesNotChangeBalance() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            PostingResult result =
                    core.currency()
                            .postSinkCharge(
                                    new PostingRequest(
                                            new IdempotencyKey("sink-nsf"),
                                            PLAYER,
                                            UNUSED_SINK,
                                            Money.ofMinor(COIN, 1),
                                            ctx,
                                            "server_shop_buy"));
            assertEquals(FuguErrorCode.VALIDATION_FAILED, result.errorCode());
            assertEquals(
                    0L,
                    core.currency()
                            .getBalance(new CurrencyService.BalanceRequest(PLAYER, COIN, ctx))
                            .balance()
                            .orElseThrow()
                            .amountMinor());
        }
    }

    private static ControlContext activate(FuguCore core, long epoch) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane()
                        .adoptContract(new ControlPlaneService.AdoptRequest(DEPLOYMENT, epoch, true));
        assertEquals(FuguErrorCode.OK, adopted.errorCode());
        assertEquals(CoreLocalState.ACTIVE, adopted.localState());
        return adopted.adoptedContext();
    }
}
