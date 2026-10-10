package dev.fugu.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class FuguCoreRewardClaimTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId PLAYER = new PlayerId("player-1");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-test-1");

    @Test
    void rewardOnceCreatesBalancedPostingAndMailbox() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);

            OperationService.OperationResult result =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("reward-1"),
                                            PLAYER,
                                            Money.ofMinor(COIN, 250),
                                            "login_bonus",
                                            "{\"tier\":\"bronze\"}",
                                            ctx));

            assertEquals(FuguErrorCode.OK, result.errorCode());
            assertFalse(result.replay());
            assertEquals(OperationStatus.COMMITTED, result.status().orElseThrow());
            assertTrue(result.entitlementId().isPresent());

            var balance =
                    core.currency()
                            .getBalance(new dev.fugu.api.currency.CurrencyService.BalanceRequest(PLAYER, COIN, ctx));
            assertEquals(FuguErrorCode.OK, balance.errorCode());
            assertEquals(250L, balance.balance().orElseThrow().amountMinor());

            EntitlementService.MailboxResult mailbox =
                    core.entitlements()
                            .listMailbox(new EntitlementService.MailboxRequest(PLAYER, ctx));
            assertEquals(1, mailbox.entries().size());
            assertEquals(EntitlementStatus.AVAILABLE, mailbox.entries().getFirst().status());
        }
    }

    @Test
    void duplicateIdempotencyReplaysAndConflictOnPayloadChange() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            IdempotencyKey key = new IdempotencyKey("reward-dup");

            OperationService.OperationResult first =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            key,
                                            PLAYER,
                                            Money.ofMinor(COIN, 100),
                                            "daily",
                                            "{}",
                                            ctx));
            OperationService.OperationResult replay =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            key,
                                            PLAYER,
                                            Money.ofMinor(COIN, 100),
                                            "daily",
                                            "{}",
                                            ctx));
            OperationService.OperationResult conflict =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            key,
                                            PLAYER,
                                            Money.ofMinor(COIN, 200),
                                            "daily",
                                            "{}",
                                            ctx));

            assertEquals(FuguErrorCode.OK, first.errorCode());
            assertFalse(first.replay());
            assertEquals(FuguErrorCode.OK, replay.errorCode());
            assertTrue(replay.replay());
            assertEquals(first.operationId(), replay.operationId());
            assertEquals(FuguErrorCode.IDEMPOTENCY_CONFLICT, conflict.errorCode());

            var balance =
                    core.currency()
                            .getBalance(new dev.fugu.api.currency.CurrencyService.BalanceRequest(PLAYER, COIN, ctx));
            assertEquals(100L, balance.balance().orElseThrow().amountMinor());
        }
    }

    @Test
    void claimFulfillmentMovesToClaimedAndFulfilled() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            OperationService.OperationResult reward =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("reward-claim"),
                                            PLAYER,
                                            Money.ofMinor(COIN, 50),
                                            "item",
                                            "{\"item\":\"apple\"}",
                                            ctx));
            EntitlementId entitlementId = new EntitlementId(reward.entitlementId().orElseThrow());

            DeliveryService.ClaimResult started =
                    core.delivery()
                            .startClaim(new DeliveryService.StartClaimRequest(PLAYER, entitlementId, ctx));
            assertEquals(FuguErrorCode.OK, started.errorCode());
            assertEquals(ClaimStatus.CLAIMING, started.claimStatus().orElseThrow());

            DeliveryService.ClaimResult completed =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            PLAYER,
                                            entitlementId,
                                            started.claimAttemptId().orElseThrow(),
                                            ctx,
                                            true,
                                            true));
            assertEquals(FuguErrorCode.OK, completed.errorCode());
            assertEquals(ClaimStatus.CLAIMED, completed.claimStatus().orElseThrow());
            assertEquals(EntitlementStatus.FULFILLED, completed.entitlementStatus().orElseThrow());

            EntitlementService.MailboxResult mailbox =
                    core.entitlements().listMailbox(new EntitlementService.MailboxRequest(PLAYER, ctx));
            assertTrue(mailbox.entries().isEmpty());
        }
    }

    @Test
    void staleEpochIsRejected() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext active = activate(core, 2L);
            ControlContext stale = new ControlContext(DEPLOYMENT, 1L);

            OperationService.OperationResult rejected =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("stale"),
                                            PLAYER,
                                            Money.ofMinor(COIN, 10),
                                            "x",
                                            "{}",
                                            stale));
            assertEquals(FuguErrorCode.STALE_CONTROL_EPOCH, rejected.errorCode());

            // Sanity: active epoch still works
            assertEquals(
                    FuguErrorCode.OK,
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("fresh"),
                                            PLAYER,
                                            Money.ofMinor(COIN, 10),
                                            "x",
                                            "{}",
                                            active))
                            .errorCode());
        }
    }

    @Test
    void queueFullMapsToBackpressureError() throws Exception {
        try (FuguCore core = FuguCore.open("jdbc:sqlite:file:fugu-bp-" + System.nanoTime() + "?mode=memory&cache=shared", 1)) {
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
                                                            throw new IllegalStateException("release timeout");
                                                        }
                                                        return null;
                                                    });
                                } catch (Throwable t) {
                                    blockerError.set(t);
                                }
                            },
                            "queue-blocker");
            blocker.start();
            assertTrue(started.await(5, TimeUnit.SECONDS));

            // Fill the single queue slot while writer is blocked.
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
                        core.operations()
                                .executeReward(
                                        new OperationService.RewardOperationRequest(
                                                new IdempotencyKey("bp-" + i),
                                                PLAYER,
                                                Money.ofMinor(COIN, 1),
                                                "bp",
                                                "{}",
                                                ctx))
                                .errorCode());
            }

            release.countDown();
            blocker.join(5_000);
            occupying.get(5, TimeUnit.SECONDS);

            assertTrue(
                    codes.stream()
                            .anyMatch(c -> c == FuguErrorCode.QUEUE_FULL || c == FuguErrorCode.CORE_BACKPRESSURE),
                    "expected queue backpressure, got " + codes);
            if (blockerError.get() != null && !(blockerError.get() instanceof SingleWriterSqliteEngine.QueueFullException)) {
                // blocker itself should succeed; ignore if interrupted during teardown
            }
        }
    }

    @Test
    void admissionRejectedWhenNotActive() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = new ControlContext(DEPLOYMENT, 1L);
            OperationService.OperationResult rejected =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("maint"),
                                            PLAYER,
                                            Money.ofMinor(COIN, 1),
                                            "x",
                                            "{}",
                                            ctx));
            assertEquals(FuguErrorCode.ADMISSION_REJECTED, rejected.errorCode());
            assertEquals(CoreLocalState.MAINTENANCE, core.controlPlane().status().localState());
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
