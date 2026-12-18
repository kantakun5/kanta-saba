package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClaimReceiptJournalTest {
    @TempDir Path temp;

    private static final String DEPLOYMENT = "dep-journal-test";
    private static final int SCHEMA = 15;

    private record Layout(
            Path deploymentRoot,
            Path dataFolder,
            Path dbFile,
            ClaimProofAnchorStore anchorStore,
            ExternalRestoreLedgerStore ledgerStore) {}

    private Layout layout() {
        Path deploymentRoot = temp.resolve("deployment");
        Path dataFolder = deploymentRoot.resolve("data");
        return new Layout(
                deploymentRoot,
                dataFolder,
                dataFolder.resolve("claim-proofs.db"),
                new ClaimProofAnchorStore(dataFolder.resolve("claim-proofs-anchor.json")),
                new ExternalRestoreLedgerStore(temp.resolve("external").resolve("restore-ledger.jsonl")));
    }

    private ClaimReceiptJournal journal(Layout layout) {
        return new ClaimReceiptJournal(
                layout.dbFile(), layout.anchorStore(), layout.ledgerStore(),
                layout.dataFolder(), layout.deploymentRoot());
    }

    private static ClaimProofJournalReader.ClaimProofRecord record(String stage) {
        return new ClaimProofJournalReader.ClaimProofRecord(
                new ClaimAttemptId("claim-1"),
                new EntitlementId("ent-1"),
                "op-1",
                "00000000-0000-0000-0000-0000000000f1",
                "a".repeat(64),
                6L,
                "e".repeat(64),
                stage,
                "cp-1",
                "b".repeat(64));
    }

    @Test
    void freshStartupInitializesAnchorMetaAndLedgerPair() throws Exception {
        Layout layout = layout();
        try (var journal = journal(layout)) {
            var verification = journal.verifyRestoreLedgerOnStartup(DEPLOYMENT, SCHEMA, "1".repeat(64), 0L);
            assertTrue(verification.ok(), () -> String.valueOf(verification.detailOrNull()));
            var anchor = layout.anchorStore().read().orElseThrow();
            assertTrue(anchor.selfHashValid());
            assertEquals(1L, anchor.anchorGeneration());
            var meta = journal.readMeta().orElseThrow();
            assertEquals(DEPLOYMENT, meta.deploymentId());
            assertEquals(anchor.anchorGeneration(), meta.anchorGeneration());
            assertEquals(anchor.restoreCheckpointId(), meta.restoreCheckpointId());

            List<ExternalRestoreLedgerStore.LedgerEntry> entries = layout.ledgerStore().readVerifiedEntries();
            assertEquals(2, entries.size());
            assertEquals(ExternalRestoreLedgerStore.ENTRY_TYPE_RESTORE, entries.get(0).entryType());
            assertEquals(ExternalRestoreLedgerStore.ENTRY_TYPE_BOOT_CONFIRMED, entries.get(1).entryType());

            var cached = journal.cachedVerification(DEPLOYMENT, SCHEMA).orElseThrow();
            assertEquals(anchor.restoreCheckpointId(), cached.restoreCheckpointIdOrNull());
            assertEquals(
                    ClaimProofJournalReader.datasetFingerprintSha256(
                            DEPLOYMENT, 1L, 1L, anchor.restoreCheckpointId(), SCHEMA),
                    journal.currentDatasetFingerprint(DEPLOYMENT, SCHEMA).orElseThrow());
            // Per-claim verification is memory-only and rejects ops regressions.
            assertTrue(journal.verifyRestoreLedgerForClaim(DEPLOYMENT, SCHEMA, 0L).ok());
            assertFalse(journal.verifyRestoreLedgerForClaim(DEPLOYMENT, SCHEMA, -1L).ok());
        }
    }

    @Test
    void normalRestartAppendsBootConfirmedAndOpsRegressionFailsClosed() throws Exception {
        Layout layout = layout();
        try (var journal = journal(layout)) {
            assertTrue(journal.verifyRestoreLedgerOnStartup(DEPLOYMENT, SCHEMA, "1".repeat(64), 3L).ok());
        }
        try (var journal2 = journal(layout)) {
            var verification = journal2.verifyRestoreLedgerOnStartup(DEPLOYMENT, SCHEMA, "9".repeat(64), 5L);
            assertTrue(verification.ok(), () -> String.valueOf(verification.detailOrNull()));
            assertEquals(5L, verification.minCoreOperationsCount());
            assertEquals(3, layout.ledgerStore().readVerifiedEntries().size());
        }
        try (var journal3 = journal(layout)) {
            var verification = journal3.verifyRestoreLedgerOnStartup(DEPLOYMENT, SCHEMA, "9".repeat(64), 2L);
            assertFalse(verification.ok());
        }
    }

    @Test
    void restoreEntryRequiresExactPreOpenHash() throws Exception {
        Layout layout = layout();
        try (var journal = journal(layout)) {
            assertTrue(journal.verifyRestoreLedgerOnStartup(DEPLOYMENT, SCHEMA, "1".repeat(64), 4L).ok());
        }
        var anchor = layout.anchorStore().read().orElseThrow();
        var latest = layout.ledgerStore().latestEntry().orElseThrow();
        layout.ledgerStore().appendRestore(
                DEPLOYMENT, latest.restoreLedgerGeneration() + 1L, anchor.restoreCheckpointId(),
                anchor.anchorGeneration(), SCHEMA, 4L, "c".repeat(64), "d".repeat(64), "test-wrapper");
        try (var journal2 = journal(layout)) {
            assertFalse(journal2.verifyRestoreLedgerOnStartup(DEPLOYMENT, SCHEMA, "e".repeat(64), 4L).ok());
        }
        try (var journal3 = journal(layout)) {
            assertTrue(journal3.verifyRestoreLedgerOnStartup(DEPLOYMENT, SCHEMA, "c".repeat(64), 4L).ok());
        }
    }

    @Test
    void anchorTamperAndLedgerChainBreakFailClosed() throws Exception {
        Layout layout = layout();
        try (var journal = journal(layout)) {
            assertTrue(journal.verifyRestoreLedgerOnStartup(DEPLOYMENT, SCHEMA, "1".repeat(64), 0L).ok());
        }
        String anchorJson = Files.readString(layout.anchorStore().anchorFile());
        Files.writeString(
                layout.anchorStore().anchorFile(),
                anchorJson.replace("anchor_generation\":1", "anchor_generation\":9"));
        try (var journal2 = journal(layout)) {
            assertFalse(journal2.verifyRestoreLedgerOnStartup(DEPLOYMENT, SCHEMA, "1".repeat(64), 0L).ok());
        }
        // A broken ledger hash chain is likewise rejected on read.
        String ledgerText = Files.readString(layout.ledgerStore().ledgerFile());
        Files.writeString(
                layout.ledgerStore().ledgerFile(),
                ledgerText.replaceFirst("\"entry_seq\":1", "\"entry_seq\":7"));
        assertThrows(Exception.class, () -> layout.ledgerStore().readVerifiedEntries());
    }

    @Test
    void misplacedLedgerInsideDeploymentFailsClosed() throws Exception {
        Path deploymentRoot = temp.resolve("deployment");
        Path dataFolder = deploymentRoot.resolve("data");
        var anchor = new ClaimProofAnchorStore(dataFolder.resolve("claim-proofs-anchor.json"));
        var insideLedger = new ExternalRestoreLedgerStore(
                deploymentRoot.resolve("restore-ledger.jsonl"));
        try (var journal = new ClaimReceiptJournal(
                dataFolder.resolve("claim-proofs.db"), anchor, insideLedger, dataFolder, deploymentRoot)) {
            var verification = journal.verifyRestoreLedgerOnStartup(DEPLOYMENT, SCHEMA, "1".repeat(64), 0L);
            assertFalse(verification.ok());
            assertTrue(verification.detailOrNull().contains("outside"));
        }
        assertTrue(ExternalRestoreLedgerStore.isExternalPath(
                temp.resolve("external").resolve("ledger.jsonl"), dataFolder, deploymentRoot));
    }

    @Test
    void stagePromotePruneLifecycleUsesCasAndPrunedHash() throws Exception {
        Layout layout = layout();
        try (var journal = journal(layout)) {
            assertTrue(journal.verifyRestoreLedgerOnStartup(DEPLOYMENT, SCHEMA, "1".repeat(64), 0L).ok());
            var proven = record(ClaimReceiptJournal.STAGE_PROVEN_PENDING_CORE);
            assertTrue(journal.stageProvenPendingCore(proven));
            assertTrue(journal.stageProvenPendingCore(proven)); // idempotent identical re-stage
            var lookedUp = journal.lookupProofAsync(new ClaimAttemptId("claim-1"))
                    .get(10, TimeUnit.SECONDS).orElseThrow();
            assertEquals(ClaimReceiptJournal.STAGE_PROVEN_PENDING_CORE, lookedUp.stage());

            assertFalse(journal.promoteCoreConfirmed("claim-1", "f".repeat(64)));
            assertFalse(journal.markPruned("claim-1", "e".repeat(64)));
            assertTrue(journal.promoteCoreConfirmed("claim-1", "e".repeat(64)));
            assertTrue(journal.promoteCoreConfirmed("claim-1", "e".repeat(64))); // idempotent
            assertThrows(IllegalArgumentException.class, () -> journal.markPruned("claim-1", "short"));
            assertTrue(journal.markPruned("claim-1", "9".repeat(64)));
            assertFalse(journal.markPruned("claim-1", "9".repeat(64)));
            assertEquals("9".repeat(64), journal.prunedDatSha256("claim-1").orElseThrow());
            assertEquals(
                    ClaimReceiptJournal.STAGE_PRUNED,
                    journal.findByAttempt("claim-1").orElseThrow().stage());
            assertEquals(1, journal.findByEntitlement("ent-1").size());
            assertEquals(1, journal.findByPlayer(proven.playerUuid()).size());
        }
    }

    @Test
    void anchorReinitializationBumpsGenerationMonotonically() throws Exception {
        Layout layout = layout();
        var first = layout.anchorStore().initialize(DEPLOYMENT, null, null);
        var second = layout.anchorStore().initialize(DEPLOYMENT, null, "2026-12-14T00:00:00Z");
        assertEquals(1L, first.anchorGeneration());
        assertEquals(2L, second.anchorGeneration());
        assertFalse(first.restoreCheckpointId().equals(second.restoreCheckpointId()));
        assertTrue(second.selfHashValid());
    }
}
