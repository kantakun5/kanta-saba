package dev.fugu.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.admission.AdmissionService;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import dev.fugu.core.migration.MigrationRunner;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Regression tests for W1-E / W2-A fugu-core-paper fixes (BUG-005, BUG-011, BUG-012, BUG-062,
 * BUG-111, BUG-135, BUG-136, BUG-137, BUG-139, BUG-141).
 */
final class CoreWave12SafetyTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000c1");
    private static final DeploymentId DEPLOY = new DeploymentId("deploy-core-wave2");

    @Test
    void bug005QuarantinedClaimReusesSameAttemptIdAndNeverCreatesDuplicateAttempt() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            OperationService.OperationResult reward =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("bug005-r1"),
                                            PLAYER,
                                            Money.ofMinor(COIN, 0L),
                                            "item",
                                            "{\"id\":\"minecraft:diamond\"}",
                                            ctx));
            EntitlementId eid = new EntitlementId(reward.entitlementId().orElseThrow());

            DeliveryService.ClaimResult first =
                    core.delivery().startClaim(new DeliveryService.StartClaimRequest(PLAYER, eid, ctx));
            ClaimAttemptId attempt1 = first.claimAttemptId().orElseThrow();

            // Save barrier missed -> QUARANTINED.
            DeliveryService.ClaimResult q =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            PLAYER, eid, attempt1, ctx, true, false));
            assertEquals(ClaimStatus.QUARANTINED, q.claimStatus().orElseThrow());

            // Next startClaim MUST return the exact same quarantined attemptId, not a brand new one.
            DeliveryService.ClaimResult second =
                    core.delivery().startClaim(new DeliveryService.StartClaimRequest(PLAYER, eid, ctx));
            assertEquals(FuguErrorCode.OK, second.errorCode());
            assertEquals(attempt1, second.claimAttemptId().orElseThrow());
            assertEquals(ClaimStatus.QUARANTINED, second.claimStatus().orElseThrow());

            // Completing the same resumed attempt succeeds once.
            DeliveryService.ClaimResult done =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            PLAYER, eid, attempt1, ctx, true, true));
            assertEquals(ClaimStatus.CLAIMED, done.claimStatus().orElseThrow());
            assertEquals(EntitlementStatus.FULFILLED, done.entitlementStatus().orElseThrow());
        }
    }

    @Test
    void bug011BalanceOverflowIsRejectedAndRolledBackCleanly() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            AccountId sink = new AccountId("unused:sink");
            long nearMax = Long.MAX_VALUE - 50L;
            CurrencyService.PostingResult r1 =
                    core.currency()
                            .postSourceReward(
                                    new CurrencyService.PostingRequest(
                                            new IdempotencyKey("ovf-1"),
                                            PLAYER,
                                            sink,
                                            Money.ofMinor(COIN, nearMax),
                                            ctx,
                                            "seed"));
            assertEquals(FuguErrorCode.OK, r1.errorCode());

            // Adding 100 overflows Long.MAX_VALUE -> rejected as INVALID_ARGUMENT with rollback.
            CurrencyService.PostingResult r2 =
                    core.currency()
                            .postSourceReward(
                                    new CurrencyService.PostingRequest(
                                            new IdempotencyKey("ovf-2"),
                                            PLAYER,
                                            sink,
                                            Money.ofMinor(COIN, 100L),
                                            ctx,
                                            "overflow"));
            assertEquals(FuguErrorCode.INVALID_ARGUMENT, r2.errorCode());

            // Balance remains intact at nearMax.
            var bal =
                    core.currency()
                            .getBalance(new CurrencyService.BalanceRequest(PLAYER, COIN, ctx));
            assertEquals(nearMax, bal.balance().orElseThrow().amountMinor());
        }
    }

    @Test
    void bug012EngineCloseDrainsQueuedTasksWithoutHangingFutures(@TempDir Path dir) throws Exception {
        SingleWriterSqliteEngine engine =
                new SingleWriterSqliteEngine("jdbc:sqlite:" + dir.resolve("drain.db"), 64);
        List<CompletableFuture<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            int idx = i;
            futures.add(engine.submit(() -> idx));
        }
        engine.close();
        for (int i = 0; i < futures.size(); i++) {
            assertEquals(i, futures.get(i).get(5, TimeUnit.SECONDS));
        }
        // Submissions after close complete exceptionally immediately.
        CompletableFuture<Integer> after = engine.submit(() -> 99);
        assertTrue(after.isCompletedExceptionally());
    }

    @Test
    void bug135And136AtomicControlPlaneAndAdmissionSnapshot() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core, 1L);
            AdmissionService.AdmissionResult active =
                    core.admission().admit(new AdmissionService.AdmissionRequest("reward", ctx));
            assertEquals(FuguErrorCode.OK, active.errorCode());

            // Switching to MAINTENANCE updates desired+local atomically.
            ControlPlaneService.AdoptResult maint =
                    core.controlPlane()
                            .adoptContract(new ControlPlaneService.AdoptRequest(DEPLOY, 2L, false));
            assertEquals(FuguErrorCode.OK, maint.errorCode());
            AdmissionService.AdmissionResult rejected =
                    core.admission()
                            .admit(
                                    new AdmissionService.AdmissionRequest(
                                            "reward", maint.adoptedContext()));
            assertEquals(FuguErrorCode.ADMISSION_REJECTED, rejected.errorCode());
        }
    }

    @Test
    void bug111DailyChallengeProgressDoesNotOverflowInt() {
        try (FuguCore core = FuguCore.openInMemory()) {
            Instant now = Instant.now();
            core.dailyChallenge().ensureAssignments("2026-12-01", PLAYER.value(), "test-secret", now);
            var day = core.dailyChallenge().loadDay("2026-12-01", PLAYER.value());
            int target = day.shared().targetN();
            var after =
                    core.dailyChallenge()
                            .addProgress(
                                    "2026-12-01",
                                    PLAYER.value(),
                                    dev.fugu.core.reward.DailyChallengeCore.SLOT_SHARED,
                                    Integer.MAX_VALUE,
                                    target,
                                    now);
            assertEquals(target, after.progress());
        }
    }

    @Test
    void bug062And137And141PriceOracleRejectsReplayAndInvalidTargets() {
        try (FuguCore core = FuguCore.openInMemory()) {
            PriceOracleService oracle = core.priceOracle();
            // Invalid targetId with quotes/backslash rejected (BUG-141).
            var bad =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "prop-bad",
                                    DEPLOY.value(),
                                    "test",
                                    List.of(new PriceOracleService.PriceChange("bad\"id\\x", 10.0, 10.1))));
            assertFalse(bad.ok());
            assertEquals("BAD_TARGET", bad.code());

            double live = oracle.getQuote("minecraft:diamond").orElseThrow().price();
            double next = Math.round(live * 1.01 * 100.0) / 100.0;
            var first =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "prop-unique-1",
                                    DEPLOY.value(),
                                    "test",
                                    List.of(new PriceOracleService.PriceChange("minecraft:diamond", live, next))));
            assertTrue(first.ok());
            assertEquals(next, oracle.getQuote("minecraft:diamond").orElseThrow().price());

            // Replaying same (deploymentId, proposalId) is persistently rejected (BUG-062).
            var replay =
                    oracle.apply(
                            new PriceOracleService.ApplyRequest(
                                    "prop-unique-1",
                                    DEPLOY.value(),
                                    "test",
                                    List.of(new PriceOracleService.PriceChange("minecraft:diamond", next, next))));
            assertFalse(replay.ok());
            assertEquals("DUPLICATE_PROPOSAL", replay.code());
        }
    }

    @Test
    void bug139MigrationSplitterHandlesQuotesCommentsAndTriggers() throws Exception {
        String sql =
                "-- comment with ; inside\n"
                        + "CREATE TABLE t (id INTEGER PRIMARY KEY, a TEXT DEFAULT 'x;y');\n"
                        + "CREATE TABLE log (msg TEXT);\n"
                        + "/* block ; comment */\n"
                        + "CREATE TRIGGER trg AFTER INSERT ON t\n"
                        + "BEGIN-- inline comment BEGIN CASE END;\n"
                        + "  /* block comment END; CASE; BEGIN; */\n"
                        + "  INSERT INTO log VALUES (\n"
                        + "    CASE\n"
                        + "      WHEN NEW.a = 'END' THEN 'BEGIN;END'\n"
                        + "      ELSE CASE WHEN NEW.a = 'x' THEN 'CASE END;' ELSE 'OTHER' END\n"
                        + "    END\n"
                        + "  );\n"
                        + "  UPDATE t SET a = 'END;done' WHERE id = NEW.id;\n"
                        + "END;\n"
                        + "INSERT INTO t (a) VALUES ('x');";
        List<String> stmts = MigrationRunner.splitStatements(sql);
        assertEquals(4, stmts.size());
        assertTrue(stmts.get(0).startsWith("CREATE TABLE t"));
        assertTrue(stmts.get(1).startsWith("CREATE TABLE log"));
        assertTrue(stmts.get(2).startsWith("CREATE TRIGGER trg"));
        assertTrue(stmts.get(2).endsWith("END"));
        assertTrue(stmts.get(3).startsWith("INSERT INTO t"));

        // Verify the split statements execute cleanly on real SQLite and the trigger fires.
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite::memory:");
                java.sql.Statement st = conn.createStatement()) {
            for (String stmt : stmts) {
                st.execute(stmt);
            }
            try (java.sql.ResultSet rs = st.executeQuery("SELECT msg FROM log")) {
                assertTrue(rs.next());
                assertEquals("CASE END;", rs.getString(1));
            }
        }
    }

    private static ControlContext activate(FuguCore core, long epoch) {
        ControlPlaneService.AdoptResult res =
                core.controlPlane()
                        .adoptContract(new ControlPlaneService.AdoptRequest(DEPLOY, epoch, true));
        assertEquals(FuguErrorCode.OK, res.errorCode());
        return res.adoptedContext();
    }
}
