package dev.fugu.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.currency.CurrencyService.CaptureRequest;
import dev.fugu.api.currency.CurrencyService.HoldRequest;
import dev.fugu.api.currency.CurrencyService.PostingRequest;
import dev.fugu.api.currency.CurrencyService.PostingResult;
import dev.fugu.api.currency.CurrencyService.ReleaseRequest;
import dev.fugu.api.currency.CurrencyService.TransferRequest;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.OperationStatus;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class CurrencyCoreTradeTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId BUYER = new PlayerId("buyer-1");
    private static final PlayerId SELLER = new PlayerId("seller-1");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-trade-1");
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    @Test
    void holdCaptureMovesFundsBuyerToSeller() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, BUYER, 1_000L, ctx);

            PostingResult held =
                    core.currency()
                            .holdFunds(
                                    new HoldRequest(
                                            new IdempotencyKey("hold-1"),
                                            BUYER,
                                            SELLER,
                                            Money.ofMinor(COIN, 250),
                                            ctx,
                                            "shop_buy"));
            assertEquals(FuguErrorCode.OK, held.errorCode());
            assertEquals(OperationStatus.HELD, held.status().orElseThrow());
            assertEquals(750L, balance(core, BUYER, ctx));
            assertEquals(0L, balance(core, SELLER, ctx));

            OperationId holdOp = held.operationId().orElseThrow();
            PostingResult captured =
                    core.currency()
                            .captureHold(new CaptureRequest(new IdempotencyKey("cap-1"), holdOp, ctx));
            assertEquals(FuguErrorCode.OK, captured.errorCode());
            assertEquals(OperationStatus.COMMITTED, captured.status().orElseThrow());
            assertFalse(captured.replay());
            assertEquals(750L, balance(core, BUYER, ctx));
            assertEquals(250L, balance(core, SELLER, ctx));

            PostingResult replay =
                    core.currency()
                            .captureHold(new CaptureRequest(new IdempotencyKey("cap-1"), holdOp, ctx));
            assertTrue(replay.replay());
            assertEquals(250L, balance(core, SELLER, ctx));
        }
    }

    @Test
    void holdReleaseReturnsFundsToBuyer() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, BUYER, 500L, ctx);

            PostingResult held =
                    core.currency()
                            .holdFunds(
                                    new HoldRequest(
                                            new IdempotencyKey("hold-rel"),
                                            BUYER,
                                            SELLER,
                                            Money.ofMinor(COIN, 200),
                                            ctx,
                                            "cancel"));
            OperationId holdOp = held.operationId().orElseThrow();
            assertEquals(300L, balance(core, BUYER, ctx));

            PostingResult released =
                    core.currency()
                            .releaseHold(new ReleaseRequest(new IdempotencyKey("rel-1"), holdOp, ctx));
            assertEquals(FuguErrorCode.OK, released.errorCode());
            assertEquals(OperationStatus.RELEASED, released.status().orElseThrow());
            assertEquals(500L, balance(core, BUYER, ctx));
            assertEquals(0L, balance(core, SELLER, ctx));
        }
    }

    @Test
    void transferImmediatePeerMove() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, BUYER, 400L, ctx);

            PostingResult moved =
                    core.currency()
                            .transfer(
                                    new TransferRequest(
                                            new IdempotencyKey("xfer-1"),
                                            BUYER,
                                            SELLER,
                                            Money.ofMinor(COIN, 150),
                                            ctx,
                                            "peer"));
            assertEquals(FuguErrorCode.OK, moved.errorCode());
            assertEquals(OperationStatus.COMMITTED, moved.status().orElseThrow());
            assertEquals(250L, balance(core, BUYER, ctx));
            assertEquals(150L, balance(core, SELLER, ctx));

            PostingResult replay =
                    core.currency()
                            .transfer(
                                    new TransferRequest(
                                            new IdempotencyKey("xfer-1"),
                                            BUYER,
                                            SELLER,
                                            Money.ofMinor(COIN, 150),
                                            ctx,
                                            "peer"));
            assertTrue(replay.replay());
            assertEquals(250L, balance(core, BUYER, ctx));
        }
    }

    @Test
    void holdInsufficientFundsFailsClosed() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, BUYER, 50L, ctx);

            PostingResult held =
                    core.currency()
                            .holdFunds(
                                    new HoldRequest(
                                            new IdempotencyKey("hold-nsf"),
                                            BUYER,
                                            SELLER,
                                            Money.ofMinor(COIN, 100),
                                            ctx,
                                            "shop_buy"));
            assertEquals(FuguErrorCode.VALIDATION_FAILED, held.errorCode());
            assertEquals(50L, balance(core, BUYER, ctx));
        }
    }

    @Test
    void holdIdempotentReplayAndConflict() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, BUYER, 1_000L, ctx);
            IdempotencyKey key = new IdempotencyKey("hold-dup");
            Money amount = Money.ofMinor(COIN, 100);

            PostingResult first =
                    core.currency()
                            .holdFunds(new HoldRequest(key, BUYER, SELLER, amount, ctx, "shop_buy"));
            PostingResult replay =
                    core.currency()
                            .holdFunds(new HoldRequest(key, BUYER, SELLER, amount, ctx, "shop_buy"));
            PostingResult conflict =
                    core.currency()
                            .holdFunds(new HoldRequest(key, BUYER, SELLER, amount, ctx, "other"));

            assertFalse(first.replay());
            assertTrue(replay.replay());
            assertEquals(first.operationId(), replay.operationId());
            assertEquals(FuguErrorCode.IDEMPOTENCY_CONFLICT, conflict.errorCode());
            assertEquals(900L, balance(core, BUYER, ctx));
        }
    }

    @Test
    void staleEpochRejectsHold() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, BUYER, 100L, ctx);
            ControlContext stale = new ControlContext(ctx.deploymentId(), 99L);

            PostingResult held =
                    core.currency()
                            .holdFunds(
                                    new HoldRequest(
                                            new IdempotencyKey("hold-stale"),
                                            BUYER,
                                            SELLER,
                                            Money.ofMinor(COIN, 10),
                                            stale,
                                            "shop_buy"));
            assertEquals(FuguErrorCode.STALE_CONTROL_EPOCH, held.errorCode());
            assertEquals(100L, balance(core, BUYER, ctx));
        }
    }

    @Test
    void asyncHoldCaptureRoundTrip() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, BUYER, 300L, ctx);

            PostingResult held =
                    core.currency()
                            .holdFundsAsync(
                                    new HoldRequest(
                                            new IdempotencyKey("async-hold"),
                                            BUYER,
                                            SELLER,
                                            Money.ofMinor(COIN, 120),
                                            ctx,
                                            "shop_buy"))
                            .get(5, TimeUnit.SECONDS);
            assertEquals(OperationStatus.HELD, held.status().orElseThrow());

            PostingResult captured =
                    core.currency()
                            .captureHoldAsync(
                                    new CaptureRequest(
                                            new IdempotencyKey("async-cap"),
                                            held.operationId().orElseThrow(),
                                            ctx))
                            .get(5, TimeUnit.SECONDS);
            assertEquals(OperationStatus.COMMITTED, captured.status().orElseThrow());
            assertEquals(180L, balance(core, BUYER, ctx));
            assertEquals(120L, balance(core, SELLER, ctx));
        }
    }

    @Test
    void cannotCaptureThenRelease() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            fund(core, BUYER, 200L, ctx);
            OperationId holdOp =
                    core.currency()
                            .holdFunds(
                                    new HoldRequest(
                                            new IdempotencyKey("hold-once"),
                                            BUYER,
                                            SELLER,
                                            Money.ofMinor(COIN, 50),
                                            ctx,
                                            "shop_buy"))
                            .operationId()
                            .orElseThrow();
            assertEquals(
                    FuguErrorCode.OK,
                    core.currency()
                            .captureHold(new CaptureRequest(new IdempotencyKey("cap-once"), holdOp, ctx))
                            .errorCode());
            assertEquals(
                    FuguErrorCode.VALIDATION_FAILED,
                    core.currency()
                            .releaseHold(new ReleaseRequest(new IdempotencyKey("rel-late"), holdOp, ctx))
                            .errorCode());
        }
    }

    private static void fund(FuguCore core, PlayerId player, long minor, ControlContext ctx) {
        PostingResult result =
                core.currency()
                        .postSourceReward(
                                new PostingRequest(
                                        new IdempotencyKey("fund-" + player.value() + "-" + minor),
                                        player,
                                        UNUSED_SINK,
                                        Money.ofMinor(COIN, minor),
                                        ctx,
                                        "test_fund"));
        assertEquals(FuguErrorCode.OK, result.errorCode());
    }

    private static long balance(FuguCore core, PlayerId player, ControlContext ctx) {
        return core.currency()
                .getBalance(new CurrencyService.BalanceRequest(player, COIN, ctx))
                .balance()
                .orElseThrow()
                .amountMinor();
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
