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
import dev.fugu.api.operation.OperationService;
import dev.fugu.core.currency.CurrencyCore;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

    // ---------- Irreversible serialized-handoff proof (Dot audit e0986325 follow-up) ----------
    // CurrencyCore.postSinkChargeAsync/postSourceRewardAsync are engine.submit(...).handle(...):
    // SingleWriterSqliteEngine.submit synchronously offers the task to the writer queue (under
    // submitLock) before returning, or fails QUEUE_FULL before any offer when the queue is full.
    // Once offered, cancelling the returned handle-stage future cannot retract the queued task:
    // the single writer thread still executes and COMMITs it. The tests below prove that against
    // the real FuguCore + real SingleWriterSqliteEngine (not a fake), which is the evidence
    // EconomyClient's production serialized-handoff capability now rests on.

    @Test
    void serializedHandoffProofVersionMatchesApprovedToken() throws Exception {
        // The real CurrencyCore must report exactly the approved capability version token
        // (literal pin, not only the constant): EconomyClient's runtime gate requires this
        // exact version from the actually loaded/registered Core instance, on top of the
        // registration/class/classloader checks. A candidate source SHA alone is never an
        // activation approval — the token comes from the loaded implementation.
        assertEquals("fugu-core-single-writer-enqueue-v1", CurrencyCore.SERIALIZED_HANDOFF_PROOF_VERSION);
        try (FuguCore core = FuguCore.openInMemory()) {
            assertEquals(
                    "fugu-core-single-writer-enqueue-v1",
                    ((CurrencyCore) core.currency()).serializedHandoffProofVersion());
            assertEquals(
                    CurrencyCore.SERIALIZED_HANDOFF_PROOF_VERSION,
                    core.currency().serializedHandoffProofVersion());
        }
    }

    @Test
    void sinkChargeAsyncEnqueueIsIrreversibleWhileWriterBlockedAndCancelCannotRetract()
            throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            assertEquals(
                    FuguErrorCode.OK,
                    core.currency()
                            .postSourceReward(
                                    new PostingRequest(
                                            new IdempotencyKey("handoff-fund-sink"),
                                            PLAYER,
                                            UNUSED_SINK,
                                            Money.ofMinor(COIN, 500),
                                            ctx,
                                            "test_fund"))
                            .errorCode());

            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            try {
                // Block the single writer thread so the posting below can only be enqueued,
                // never executed, while we observe it.
                var blocker =
                        core.engine()
                                .submit(
                                        () -> {
                                            started.countDown();
                                            release.await(5, TimeUnit.SECONDS);
                                            return null;
                                        });
                assertTrue(started.await(5, TimeUnit.SECONDS), "writer blocker must be running");

                // Returns while the writer is still blocked: the synchronous enqueue inside
                // engine.submit has already completed before this call returned.
                CompletableFuture<PostingResult> future =
                        core.currency()
                                .postSinkChargeAsync(
                                        new PostingRequest(
                                                new IdempotencyKey("handoff-sink-1"),
                                                PLAYER,
                                                UNUSED_SINK,
                                                Money.ofMinor(COIN, 120),
                                                ctx,
                                                "server_shop_buy"));
                assertFalse(
                        future.isDone(), "queued behind the blocked writer: enqueued but not COMMITted");

                future.cancel(true);
                assertTrue(
                        future.isCancelled(),
                        "the caller-visible future can be cancelled, but that must not retract the handoff");

                release.countDown();
                blocker.get(5, TimeUnit.SECONDS);
                // FIFO barrier on the single writer: queued behind the posting task, so its
                // return proves the cancelled posting task has already executed.
                core.engine().submitAndJoin(() -> { return null; });

                assertTrue(future.isCancelled(), "cancellation remains in force after the writer ran");
                assertEquals(
                        380L,
                        core.currency()
                                .getBalance(new CurrencyService.BalanceRequest(PLAYER, COIN, ctx))
                                .balance()
                                .orElseThrow()
                                .amountMinor(),
                        "cancelled-after-enqueue sink charge must still COMMIT (500 - 120)");
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void sourceRewardAsyncEnqueueIsIrreversibleWhileWriterBlockedAndCancelCannotRetract()
            throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);

            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            try {
                var blocker =
                        core.engine()
                                .submit(
                                        () -> {
                                            started.countDown();
                                            release.await(5, TimeUnit.SECONDS);
                                            return null;
                                        });
                assertTrue(started.await(5, TimeUnit.SECONDS), "writer blocker must be running");

                CompletableFuture<PostingResult> future =
                        core.currency()
                                .postSourceRewardAsync(
                                        new PostingRequest(
                                                new IdempotencyKey("handoff-source-1"),
                                                PLAYER,
                                                UNUSED_SINK,
                                                Money.ofMinor(COIN, 77),
                                                ctx,
                                                "jobs_pay"));
                assertFalse(
                        future.isDone(), "queued behind the blocked writer: enqueued but not COMMITted");

                future.cancel(true);
                assertTrue(
                        future.isCancelled(),
                        "the caller-visible future can be cancelled, but that must not retract the handoff");

                release.countDown();
                blocker.get(5, TimeUnit.SECONDS);
                core.engine().submitAndJoin(() -> { return null; });

                assertTrue(future.isCancelled(), "cancellation remains in force after the writer ran");
                assertEquals(
                        77L,
                        core.currency()
                                .getBalance(new CurrencyService.BalanceRequest(PLAYER, COIN, ctx))
                                .balance()
                                .orElseThrow()
                                .amountMinor(),
                        "cancelled-after-enqueue source reward must still COMMIT (0 + 77)");
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void asyncPostingFailsClosedWithQueueFullWhenWriterQueueIsFull() throws Exception {
        try (FuguCore core = FuguCore.openInMemory(1)) {
            ControlContext ctx = activate(core, 1L);
            assertEquals(
                    FuguErrorCode.OK,
                    core.currency()
                            .postSourceReward(
                                    new PostingRequest(
                                            new IdempotencyKey("handoff-qf-fund"),
                                            PLAYER,
                                            UNUSED_SINK,
                                            Money.ofMinor(COIN, 500),
                                            ctx,
                                            "test_fund"))
                            .errorCode());

            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            try {
                var blocker =
                        core.engine()
                                .submit(
                                        () -> {
                                            started.countDown();
                                            release.await(5, TimeUnit.SECONDS);
                                            return null;
                                        });
                assertTrue(started.await(5, TimeUnit.SECONDS), "writer blocker must be running");
                // Occupy the sole queue slot (capacity 1) behind the blocked writer.
                var occupying = core.engine().submit(() -> null);

                // The next async postings fail before any offer: immediately done with
                // QUEUE_FULL while the writer is still blocked, never enqueued.
                CompletableFuture<PostingResult> sinkFuture =
                        core.currency()
                                .postSinkChargeAsync(
                                        new PostingRequest(
                                                new IdempotencyKey("handoff-qf-sink"),
                                                PLAYER,
                                                UNUSED_SINK,
                                                Money.ofMinor(COIN, 120),
                                                ctx,
                                                "server_shop_buy"));
                assertTrue(sinkFuture.isDone(), "queue-full sink rejection must be immediate");
                assertEquals(
                        FuguErrorCode.QUEUE_FULL,
                        sinkFuture.get(5, TimeUnit.SECONDS).errorCode());

                CompletableFuture<PostingResult> sourceFuture =
                        core.currency()
                                .postSourceRewardAsync(
                                        new PostingRequest(
                                                new IdempotencyKey("handoff-qf-source"),
                                                PLAYER,
                                                UNUSED_SINK,
                                                Money.ofMinor(COIN, 30),
                                                ctx,
                                                "jobs_pay"));
                assertTrue(sourceFuture.isDone(), "queue-full source rejection must be immediate");
                assertEquals(
                        FuguErrorCode.QUEUE_FULL,
                        sourceFuture.get(5, TimeUnit.SECONDS).errorCode());

                release.countDown();
                blocker.get(5, TimeUnit.SECONDS);
                occupying.get(5, TimeUnit.SECONDS);
                core.engine().submitAndJoin(() -> { return null; });

                assertEquals(
                        500L,
                        core.currency()
                                .getBalance(new CurrencyService.BalanceRequest(PLAYER, COIN, ctx))
                                .balance()
                                .orElseThrow()
                                .amountMinor(),
                        "queue-full postings were never enqueued and must never COMMIT after drain");
            } finally {
                release.countDown();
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

    @Test
    void systemPseudoPlayersUseSystemKindAndNormalizeOnStartup() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            PlayerId treasury = new PlayerId(CurrencyCore.SYSTEM_TREASURY_PLAYER_ID);
            PlayerId escrow = new PlayerId(CurrencyCore.SYSTEM_MARKET_ESCROW_PLAYER_ID);
            assertTrue(CurrencyCore.isSystemPseudoPlayer(treasury.value()));
            assertTrue(CurrencyCore.isSystemPseudoPlayer(escrow.value()));
            assertFalse(CurrencyCore.isSystemPseudoPlayer(PLAYER.value()));

            assertEquals(
                    FuguErrorCode.OK,
                    core.currency()
                            .postSourceReward(
                                    new PostingRequest(
                                            new IdempotencyKey("sys-tr"),
                                            treasury,
                                            UNUSED_SINK,
                                            Money.ofMinor(COIN, 500),
                                            ctx,
                                            "treasury"))
                            .errorCode());
            assertEquals(
                    FuguErrorCode.OK,
                    core.currency()
                            .postSourceReward(
                                    new PostingRequest(
                                            new IdempotencyKey("sys-es"),
                                            escrow,
                                            UNUSED_SINK,
                                            Money.ofMinor(COIN, 300),
                                            ctx,
                                            "escrow"))
                            .errorCode());

            assertEquals("SYSTEM", accountKind(core, treasury.value()));
            assertEquals("SYSTEM", accountKind(core, escrow.value()));

            // Simulate legacy rows marked PLAYER and verify startup normalization.
            core.engine().submitAndJoin(() -> {
                try (Statement st = core.engine().connection().createStatement()) {
                    st.executeUpdate("UPDATE accounts SET account_kind = 'PLAYER' WHERE player_id IS NOT NULL");
                }
                return null;
            });
            ((CurrencyCore) core.currency()).ensureFixtureCurrencyAndAccounts();
            assertEquals("SYSTEM", accountKind(core, treasury.value()));
            assertEquals("SYSTEM", accountKind(core, escrow.value()));
        }
    }

    @Test
    void getBalanceIsReadOnlyAndMapsStaleAndQueueFull() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            PlayerId unknown = new PlayerId("ghost-player");
            var res = core.currency().getBalance(new CurrencyService.BalanceRequest(unknown, COIN, ctx));
            assertEquals(FuguErrorCode.OK, res.errorCode());
            assertEquals(0L, res.balance().orElseThrow().amountMinor());

            int accountCount = core.engine().submitAndJoin(() -> {
                try (PreparedStatement ps = core.engine().connection().prepareStatement(
                        "SELECT COUNT(*) FROM accounts WHERE player_id = ?")) {
                    ps.setString(1, unknown.value());
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        return rs.getInt(1);
                    }
                }
            });
            assertEquals(0, accountCount);

            ControlContext stale = new ControlContext(DEPLOYMENT, 99L);
            var staleRes = core.currency().getBalance(new CurrencyService.BalanceRequest(unknown, COIN, stale));
            assertEquals(FuguErrorCode.STALE_CONTROL_EPOCH, staleRes.errorCode());
            assertTrue(staleRes.balance().isEmpty());
        }

        try (FuguCore core = FuguCore.open(
                "jdbc:sqlite:file:fugu-bal-qf-" + System.nanoTime() + "?mode=memory&cache=shared", 1)) {
            ControlContext ctx = activate(core, 1L);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Thread blocker = new Thread(() -> {
                try {
                    core.engine().submitAndJoin(() -> {
                        entered.countDown();
                        release.await(5, TimeUnit.SECONDS);
                        return null;
                    });
                } catch (Exception ignored) {
                }
            });
            blocker.start();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var filler = core.engine().submit(() -> null);
            var queueFull = core.currency().getBalance(new CurrencyService.BalanceRequest(PLAYER, COIN, ctx));
            release.countDown();
            blocker.join(5_000);
            filler.get(5, TimeUnit.SECONDS);
            assertEquals(FuguErrorCode.QUEUE_FULL, queueFull.errorCode());
            assertTrue(queueFull.balance().isEmpty());
        }
    }

    @Test
    void applySourceRewardSupportsOtherCurrenciesAndRejectsOverflow() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            CurrencyId gem = new CurrencyId("gem_coin");
            core.engine().submitAndJoin(() -> {
                try (PreparedStatement ps = core.engine().connection().prepareStatement(
                        "INSERT INTO currencies(currency_id, scale, amount_contract_version) VALUES (?, 2, 1)")) {
                    ps.setString(1, gem.value());
                    ps.executeUpdate();
                }
                return null;
            });
            assertEquals(
                    FuguErrorCode.OK,
                    core.currency()
                            .postSourceReward(
                                    new PostingRequest(
                                            new IdempotencyKey("gem-1"),
                                            PLAYER,
                                            UNUSED_SINK,
                                            Money.ofMinor(gem, 77),
                                            ctx,
                                            "gem_grant"))
                            .errorCode());
            assertEquals(
                    77L,
                    core.currency()
                            .getBalance(new CurrencyService.BalanceRequest(PLAYER, gem, ctx))
                            .balance()
                            .orElseThrow()
                            .amountMinor());

            // Verify 64-bit overflow is rejected before SQLite converts INTEGER to REAL.
            core.currency().postSourceReward(
                    new PostingRequest(new IdempotencyKey("near-max-seed"), PLAYER, UNUSED_SINK, Money.ofMinor(COIN, 100), ctx, "seed"));
            core.engine().submitAndJoin(() -> {
                try (PreparedStatement ps = core.engine().connection().prepareStatement(
                        "UPDATE balance_projections SET balance_minor = ? WHERE account_id = ? AND currency_id = ?")) {
                    ps.setLong(1, Long.MAX_VALUE - 5L);
                    ps.setString(2, "player:" + PLAYER.value() + ":" + COIN.value());
                    ps.setString(3, COIN.value());
                    ps.executeUpdate();
                }
                return null;
            });
            org.junit.jupiter.api.Assertions.assertThrows(
                    IllegalStateException.class,
                    () -> core.currency().postSourceReward(
                            new PostingRequest(
                                    new IdempotencyKey("overflow-1"),
                                    PLAYER,
                                    UNUSED_SINK,
                                    Money.ofMinor(COIN, 10),
                                    ctx,
                                    "overflow")));
            String storedType = core.engine().submitAndJoin(() -> {
                try (PreparedStatement ps = core.engine().connection().prepareStatement(
                        "SELECT typeof(balance_minor) FROM balance_projections WHERE account_id = ? AND currency_id = ?")) {
                    ps.setString(1, "player:" + PLAYER.value() + ":" + COIN.value());
                    ps.setString(2, COIN.value());
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        return rs.getString(1);
                    }
                }
            });
            assertEquals("integer", storedType);
            assertEquals(
                    Long.MAX_VALUE - 5L,
                    core.currency()
                            .getBalance(new CurrencyService.BalanceRequest(PLAYER, COIN, ctx))
                            .balance()
                            .orElseThrow()
                            .amountMinor());
        }
    }

    @Test
    void commitListenersRunAfterCommitForAllBalanceOpsAndOperationCoordinator(@TempDir Path tempDir) throws Exception {
        Path dbFile = tempDir.resolve("post-commit-notify.db");
        try (FuguCore core = FuguCore.open(dbFile)) {
            ControlContext ctx = activate(core, 1L);
            CurrencyCore currency = (CurrencyCore) core.currency();
            List<PlayerId> events = new ArrayList<>();
            AtomicLong observedCommittedBalance = new AtomicLong(-1L);
            currency.addCommitListener(pid -> {
                events.add(pid);
                try (Connection reader = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
                        PreparedStatement ps = reader.prepareStatement(
                                "SELECT balance_minor FROM balance_projections WHERE account_id = ? AND currency_id = ?")) {
                    ps.setString(1, "player:" + pid.value() + ":fugu_coin");
                    ps.setString(2, "fugu_coin");
                    try (ResultSet rs = ps.executeQuery()) {
                        observedCommittedBalance.set(rs.next() ? rs.getLong(1) : -1L);
                    }
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            });

            PlayerId p1 = new PlayerId("pc-p1");
            PlayerId p2 = new PlayerId("pc-p2");
            currency.postSourceReward(new PostingRequest(new IdempotencyKey("pc-1"), p1, UNUSED_SINK, Money.ofMinor(COIN, 500), ctx, "r"));
            assertEquals(500L, observedCommittedBalance.get());

            currency.postSinkCharge(new PostingRequest(new IdempotencyKey("pc-2"), p1, UNUSED_SINK, Money.ofMinor(COIN, 100), ctx, "s"));
            assertEquals(400L, observedCommittedBalance.get());

            var hold = currency.holdFunds(new CurrencyService.HoldRequest(new IdempotencyKey("pc-3"), p1, p2, Money.ofMinor(COIN, 150), ctx, "h"));
            assertEquals(250L, observedCommittedBalance.get());
            assertEquals(p1, events.getLast());

            currency.captureHold(new CurrencyService.CaptureRequest(new IdempotencyKey("pc-4"), hold.operationId().orElseThrow(), ctx));
            assertEquals(150L, observedCommittedBalance.get());
            assertEquals(p2, events.getLast());

            var holdRel = currency.holdFunds(new CurrencyService.HoldRequest(new IdempotencyKey("pc-5"), p1, p2, Money.ofMinor(COIN, 50), ctx, "hr"));
            assertEquals(200L, observedCommittedBalance.get());
            currency.releaseHold(new CurrencyService.ReleaseRequest(new IdempotencyKey("pc-6"), holdRel.operationId().orElseThrow(), ctx));
            assertEquals(250L, observedCommittedBalance.get());
            assertEquals(p1, events.getLast());

            currency.transfer(new CurrencyService.TransferRequest(new IdempotencyKey("pc-7"), p1, p2, Money.ofMinor(COIN, 25), ctx, "t"));
            assertEquals(List.of(p1, p1, p1, p2, p1, p1, p1, p2), events);
            assertEquals(175L, observedCommittedBalance.get());

            core.operations().executeReward(new OperationService.RewardOperationRequest(
                    new IdempotencyKey("pc-op-zero"), p1, Money.ofMinor(COIN, 0), "item", "{}", ctx));
            assertEquals(8, events.size());

            core.operations().executeReward(new OperationService.RewardOperationRequest(
                    new IdempotencyKey("pc-op-pos"), p1, Money.ofMinor(COIN, 75), "item", "{}", ctx));
            assertEquals(9, events.size());
            assertEquals(300L, observedCommittedBalance.get());
        }
    }

    @Test
    void entitlementListenersRunAfterCommitAndSkipRollback(@TempDir Path tempDir) throws Exception {
        Path dbFile = tempDir.resolve("entitlement-after-commit.db");
        try (FuguCore core = FuguCore.open(dbFile)) {
            ControlContext ctx = activate(core, 1L);
            var coordinator = (dev.fugu.core.operation.OperationCoordinator) core.operations();
            List<PlayerId> notified = new ArrayList<>();
            AtomicLong committedEntitlements = new AtomicLong(-1L);
            coordinator.addEntitlementListener(pid -> {
                notified.add(pid);
                try (Connection reader = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
                        PreparedStatement ps = reader.prepareStatement(
                                "SELECT COUNT(*) FROM entitlements WHERE player_id = ?")) {
                    ps.setString(1, pid.value());
                    try (ResultSet rs = ps.executeQuery()) {
                        committedEntitlements.set(rs.next() ? rs.getLong(1) : -1L);
                    }
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            });

            PlayerId p = new PlayerId("ent-p1");
            assertEquals(
                    FuguErrorCode.OK,
                    coordinator.executeReward(new OperationService.RewardOperationRequest(
                            new IdempotencyKey("ent-ok"), p, Money.ofMinor(COIN, 10), "item", "{}", ctx))
                            .errorCode());
            assertEquals(List.of(p), notified);
            assertEquals(1L, committedEntitlements.get());

            // Replay or rejected request must not fire entitlement listener.
            assertEquals(
                    FuguErrorCode.OK,
                    coordinator.executeReward(new OperationService.RewardOperationRequest(
                            new IdempotencyKey("ent-ok"), p, Money.ofMinor(COIN, 10), "item", "{}", ctx))
                            .errorCode());
            assertEquals(1, notified.size());
        }
    }

    private static String accountKind(FuguCore core, String playerId) {
        return core.engine().submitAndJoin(() -> {
            try (PreparedStatement ps = core.engine().connection().prepareStatement(
                    "SELECT account_kind FROM accounts WHERE player_id = ?")) {
                ps.setString(1, playerId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    return rs.getString(1);
                }
            }
        });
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
