package dev.fugu.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W2-G fugu-jobs-bridge fixes (BUG-044, BUG-045, BUG-046). */
final class JobsWave2SafetyTest {
    private static final UUID PLAYER = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Test
    void bug044ReconcileBeforeFlushDoesNotDoublePay() {
        JobsPayAccumulator acc = new JobsPayAccumulator();
        // Simulate flushInterval > reconcileDelay: action added to pending, batch reconciles first.
        acc.add(PLAYER, "alice", 100L);

        // Batch pays 100 and consumes matching pending so later flush pays 0.
        assertEquals(100L, acc.remainderAfterBatch(PLAYER, 100L));
        assertTrue(acc.drainPending().isEmpty(), "Later flush must not double-pay already reconciled pending");
    }

    @Test
    void bug044ReconcileWithPartialPendingAndExtraPendingStaysExact() {
        JobsPayAccumulator acc = new JobsPayAccumulator();
        // 100 from batch 1 + 25 from next action already queued in pending
        acc.add(PLAYER, "alice", 125L);
        assertEquals(100L, acc.remainderAfterBatch(PLAYER, 100L));
        var drained = acc.drainPending();
        assertEquals(1, drained.size());
        assertEquals(25L, drained.get(0).minor());
        // Batch 2 of 25 sees credited=25 -> remainder 0.
        assertEquals(0L, acc.remainderAfterBatch(PLAYER, 25L));
    }

    @Test
    void bug045MarkFailedRevertsCreditAndPendingLedgerPersistsPayRetry(@TempDir Path dir) {
        JobsPayAccumulator acc = new JobsPayAccumulator();
        acc.add(PLAYER, "alice", 50L);
        acc.drainPending();
        assertEquals(50L, acc.markFailed(PLAYER, 50L));
        assertEquals(50L, acc.remainderAfterBatch(PLAYER, 50L));

        File file = dir.resolve("jobs-pending.yml").toFile();
        Logger logger = Logger.getLogger("jobs-test");
        JobsPendingLedger ledger = new JobsPendingLedger(file, logger);
        JobsPendingLedger.PendingPay pay =
                new JobsPendingLedger.PendingPay(
                        "op-1", PLAYER, "alice", 500L, "jobs_pay:idem-1", "op-1");
        assertTrue(ledger.savePay(pay));

        JobsPendingLedger reloaded = new JobsPendingLedger(file, logger);
        assertEquals(1, reloaded.listPays().size());
        assertEquals("jobs_pay:idem-1", reloaded.listPays().get(0).idemKey());
        reloaded.removePay("op-1");
        assertTrue(new JobsPendingLedger(file, logger).listPays().isEmpty());
    }

    @Test
    void bug046PendingLedgerPersistsIncompleteTaxLegsAndDeletesWhenComplete(@TempDir Path dir) {
        File file = dir.resolve("jobs-pending.yml").toFile();
        Logger logger = Logger.getLogger("jobs-test");
        JobsPendingLedger ledger = new JobsPendingLedger(file, logger);
        JobsPendingLedger.PendingTax partial =
                new JobsPendingLedger.PendingTax(
                        "tax-1",
                        PLAYER,
                        "alice",
                        250L,
                        250L,
                        "jobs_tax_treasury:idem-1",
                        "jobs_tax_burn:idem-1",
                        true,
                        false);
        assertFalse(partial.complete());
        assertTrue(ledger.saveTax(partial));

        JobsPendingLedger reloaded = new JobsPendingLedger(file, logger);
        assertEquals(1, reloaded.listTaxes().size());
        JobsPendingLedger.PendingTax loaded = reloaded.listTaxes().get(0);
        assertTrue(loaded.treasuryDone());
        assertFalse(loaded.burnDone());
        assertEquals("jobs_tax_burn:idem-1", loaded.burnIdemKey());

        // Saving completed tax automatically clears record.
        assertTrue(
                reloaded.saveTax(
                        new JobsPendingLedger.PendingTax(
                                "tax-1",
                                PLAYER,
                                "alice",
                                250L,
                                250L,
                                "jobs_tax_treasury:idem-1",
                                "jobs_tax_burn:idem-1",
                                true,
                                true)));
        assertTrue(new JobsPendingLedger(file, logger).listTaxes().isEmpty());
    }

    @Test
    void bug046TaxPendingSurvivesCrashAfterGrossAndResumesOnlyTax(@TempDir Path dir) {
        File file = dir.resolve("jobs-pending.txt").toFile();
        Logger logger = Logger.getLogger("jobs-test");
        JobsPendingLedger ledger = new JobsPendingLedger(file, logger);
        JobsTaxSettlement settlement = new JobsTaxSettlement(ledger, logger);

        JobsPendingLedger.PendingPay pay =
                new JobsPendingLedger.PendingPay(
                        "op-46-a", PLAYER, "alice", 600L, "jobs_pay:idem-46-a", "op-46-a");
        assertTrue(ledger.savePay(pay));
        JobsPendingLedger.PendingTax tax =
                new JobsPendingLedger.PendingTax(
                        "op-46-a",
                        PLAYER,
                        "alice",
                        300L,
                        300L,
                        "jobs_tax_treasury:idem-46-a",
                        "jobs_tax_burn:idem-46-a",
                        false,
                        false);

        // The gross payout succeeded. The tax row must be durable before the first tax leg.
        assertTrue(settlement.beginAfterGross(pay.id(), tax));

        // Crash right here, before treasury/burn: restart from disk.
        JobsPendingLedger reloaded = new JobsPendingLedger(file, logger);
        assertTrue(reloaded.listPays().isEmpty(), "gross pay must be gone so it cannot be re-granted");
        assertEquals(1, reloaded.listTaxes().size(), "unpaid tax must be resent after restart");
        JobsPendingLedger.PendingTax restored = reloaded.listTaxes().get(0);
        assertEquals("op-46-a", restored.id());
        assertFalse(restored.treasuryDone());
        assertFalse(restored.burnDone());
        assertEquals("jobs_tax_treasury:idem-46-a", restored.treasuryIdemKey());
        assertEquals("jobs_tax_burn:idem-46-a", restored.burnIdemKey());
    }

    @Test
    void bug046TreasuryPaidCrashBeforeBurnResumesOnlyBurn(@TempDir Path dir) {
        File file = dir.resolve("jobs-pending.txt").toFile();
        Logger logger = Logger.getLogger("jobs-test");
        JobsPendingLedger ledger = new JobsPendingLedger(file, logger);
        JobsPendingLedger.PendingTax tax =
                new JobsPendingLedger.PendingTax(
                        "op-46-b",
                        PLAYER,
                        "alice",
                        250L,
                        250L,
                        "jobs_tax_treasury:idem-46-b",
                        "jobs_tax_burn:idem-46-b",
                        false,
                        false);
        assertTrue(ledger.saveTax(tax));

        // Treasury leg completed and its progress was persisted before the crash.
        JobsTaxSettlement firstPass = new JobsTaxSettlement(ledger, logger);
        AtomicInteger flakyBurnCalls = new AtomicInteger();
        var interrupted =
                firstPass
                        .split(
                                ledger.listTaxes().get(0),
                                () -> CompletableFuture.completedFuture(true),
                                () -> {
                                    flakyBurnCalls.incrementAndGet();
                                    return CompletableFuture.completedFuture(false);
                                })
                        .join();
        assertFalse(interrupted.allOk());
        assertEquals(1, flakyBurnCalls.get());

        // Restart: treasury is recorded as done, so only the burn leg may run.
        JobsPendingLedger reloaded = new JobsPendingLedger(file, logger);
        assertEquals(1, reloaded.listTaxes().size());
        assertTrue(reloaded.listTaxes().get(0).treasuryDone());
        assertFalse(reloaded.listTaxes().get(0).burnDone());

        JobsTaxSettlement secondPass = new JobsTaxSettlement(reloaded, logger);
        JobsPendingLedger.PendingTax durable = reloaded.listTaxes().get(0);
        AtomicInteger treasuryCalls = new AtomicInteger();
        AtomicInteger burnCalls = new AtomicInteger();
        List<String> burnKeys = new ArrayList<>();
        var resumed =
                secondPass
                        .split(
                                durable,
                                () -> {
                                    treasuryCalls.incrementAndGet();
                                    return CompletableFuture.completedFuture(false);
                                },
                                () -> {
                                    burnCalls.incrementAndGet();
                                    burnKeys.add(durable.burnIdemKey());
                                    return CompletableFuture.completedFuture(true);
                                })
                        .join();
        assertEquals(0, treasuryCalls.get(), "treasury already paid must never run again");
        assertEquals(1, burnCalls.get());
        assertEquals(List.of("jobs_tax_burn:idem-46-b"), burnKeys);
        assertTrue(resumed.allOk());
        assertTrue(new JobsPendingLedger(file, logger).listTaxes().isEmpty());
    }

    @Test
    void bug046BurnPaidCrashBeforeDeleteConvergesIdempotently(@TempDir Path dir) throws Exception {
        File file = dir.resolve("jobs-pending.txt").toFile();
        Logger logger = Logger.getLogger("jobs-test");
        JobsPendingLedger ledger = new JobsPendingLedger(file, logger);
        JobsPendingLedger.PendingTax tax =
                new JobsPendingLedger.PendingTax(
                        "op-46-c",
                        PLAYER,
                        "alice",
                        200L,
                        200L,
                        "jobs_tax_treasury:idem-46-c",
                        "jobs_tax_burn:idem-46-c",
                        false,
                        false);
        assertTrue(ledger.saveTax(tax));

        // Both legs reach Core, then the file replace fails before the row can be deleted
        // (crash-after-add). The durable row must stay releasable with the same idempotency keys.
        Path tmp = file.toPath().resolveSibling(file.getName() + ".tmp");
        Files.createDirectories(tmp);
        JobsTaxSettlement failing = new JobsTaxSettlement(ledger, logger);
        AtomicInteger treasuryLegs = new AtomicInteger();
        AtomicInteger burnLegs = new AtomicInteger();
        var crashed =
                failing
                        .split(
                                ledger.listTaxes().get(0),
                                () -> {
                                    treasuryLegs.incrementAndGet();
                                    return CompletableFuture.completedFuture(true);
                                },
                                () -> {
                                    burnLegs.incrementAndGet();
                                    return CompletableFuture.completedFuture(true);
                                })
                        .join();
        assertEquals(1, treasuryLegs.get());
        assertEquals(1, burnLegs.get());
        assertFalse(crashed.converged(), "row deletion must fail while storage is broken");

        Files.delete(tmp);

        // Restart: the durable row still exists and re-running the legs is idempotent.
        JobsPendingLedger restarted = new JobsPendingLedger(file, logger);
        assertEquals(1, restarted.listTaxes().size());
        JobsPendingLedger.PendingTax durable = restarted.listTaxes().get(0);
        assertEquals("jobs_tax_treasury:idem-46-c", durable.treasuryIdemKey());
        assertEquals("jobs_tax_burn:idem-46-c", durable.burnIdemKey());

        JobsTaxSettlement healed = new JobsTaxSettlement(restarted, logger);
        List<String> replayedKeys = new ArrayList<>();
        var converged =
                healed
                        .split(
                                durable,
                                () -> {
                                    replayedKeys.add(durable.treasuryIdemKey());
                                    return CompletableFuture.completedFuture(true);
                                },
                                () -> {
                                    replayedKeys.add(durable.burnIdemKey());
                                    return CompletableFuture.completedFuture(true);
                                })
                        .join();
        assertEquals(
                List.of("jobs_tax_treasury:idem-46-c", "jobs_tax_burn:idem-46-c"),
                replayedKeys,
                "resume must reuse the original idempotency keys (Core replays, no double charge)");
        assertTrue(converged.allOk());
        assertTrue(new JobsPendingLedger(file, logger).listTaxes().isEmpty());
    }
}
