package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Regression for the targeted-run WAL residue failures: a read-only validation open of a WAL
 * database leaves an empty {@code -wal}/{@code -shm} pair behind, and {@code initializeNew}
 * used to call {@code openExisting} (strict sidecar-absence proof) with that residue still
 * present, failing every initialization. Normal initialization must now leave no sidecars,
 * consecutive read-only opens must not strand residue for the next strict open, and a
 * pre-existing non-empty WAL must still fail closed untouched.
 */
class VillagerPurchaseJournalInitWalCleanupTest {

    @TempDir Path tempDir;

    private Path dbPath() {
        return tempDir.resolve("purchase-orders.db");
    }

    private static Path writeValidApproval(Path db) throws Exception {
        Path approval = VillagerPurchaseJournal.initApprovalFileFor(db);
        if (approval.getParent() != null) {
            Files.createDirectories(approval.getParent());
        }
        Files.writeString(
                approval,
                VillagerPurchaseJournal.formatInitApproval(db, UUID.randomUUID().toString()),
                StandardCharsets.UTF_8);
        return approval;
    }

    private static VillagerPurchaseJournal.OrderRecord prepared(
            String orderId, String playerUuid, String chargeKey, long createdAtMs) {
        return new VillagerPurchaseJournal.OrderRecord(
                orderId,
                playerUuid,
                "fixed",
                "trader-a:item-1",
                500L,
                chargeKey,
                chargeKey + "-refund-0",
                null,
                VillagerPurchaseJournal.State.PREPARED,
                "",
                createdAtMs,
                createdAtMs,
                null,
                "",
                VillagerPurchaseJournal.MaterialReturnState.NONE);
    }

    private static void assertNoSidecars(Path db, String when) {
        assertFalse(
                Files.exists(VillagerPurchaseJournal.walFileFor(db)), "no -wal sidecar " + when);
        assertFalse(
                Files.exists(VillagerPurchaseJournal.shmFileFor(db)), "no -shm sidecar " + when);
    }

    @Test
    void normalInitializationLeavesNoWalOrShmAndJournalIsUsable() throws Exception {
        Path db = dbPath();
        Path approval = writeValidApproval(db);

        VillagerPurchaseJournal journal = VillagerPurchaseJournal.initializeNew(db, approval);

        assertNoSidecars(db, "immediately after initializeNew returns");
        assertFalse(Files.exists(approval), "init approval consumed on success");
        assertTrue(Files.exists(db), "journal DB created");
        assertTrue(
                Files.exists(VillagerPurchaseJournal.initConsumptionLedgerFileFor(db)),
                "consumption ledger recorded");

        journal.createPrepared(
                prepared("order-wal-cleanup", UUID.randomUUID().toString(), "charge-wal-cleanup", 1_000L));
        journal.close();

        VillagerPurchaseJournal reopened = VillagerPurchaseJournal.openExisting(db);
        assertEquals("order-wal-cleanup", reopened.listPending().get(0).orderId());
        reopened.close();
        assertNoSidecars(db, "after reopen and pending read");
    }

    @Test
    void consecutiveOpenExistingWithoutOperationsLeavesNoSidecars() throws Exception {
        Path db = dbPath();
        VillagerPurchaseJournal journal =
                VillagerPurchaseJournal.initializeNew(db, writeValidApproval(db));
        journal.close();
        assertNoSidecars(db, "after initialization");

        VillagerPurchaseJournal first = VillagerPurchaseJournal.openExisting(db);
        first.close();
        assertNoSidecars(db, "after first openExisting with no journal operation");

        VillagerPurchaseJournal second = VillagerPurchaseJournal.openExisting(db);
        second.close();
        assertNoSidecars(db, "after second consecutive openExisting");
    }

    @Test
    void preExistingNonEmptyWalStillFailsClosedAndIsPreserved() throws Exception {
        Path db = dbPath();
        VillagerPurchaseJournal journal =
                VillagerPurchaseJournal.initializeNew(db, writeValidApproval(db));
        journal.close();
        assertNoSidecars(db, "precondition before planting a stray WAL");

        Path wal = VillagerPurchaseJournal.walFileFor(db);
        byte[] strayBytes = "isolated-wal".getBytes(StandardCharsets.UTF_8);
        Files.write(wal, strayBytes);

        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                "a pre-existing non-empty WAL is still refused at entry, never recovered");
        assertArrayEquals(strayBytes, Files.readAllBytes(wal), "stray WAL bytes untouched");
        assertFalse(
                Files.exists(VillagerPurchaseJournal.shmFileFor(db)),
                "failed entry validation created no shm sidecar");
    }
}
