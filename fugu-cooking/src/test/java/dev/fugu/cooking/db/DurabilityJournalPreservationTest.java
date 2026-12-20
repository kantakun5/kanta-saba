package dev.fugu.cooking.db;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.cooking.FuguCookingPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-271 (LCO01, revised §3.2/§7.2): fail-closed preservation for corrupt / unreadable
 * durability journals. A journal that was not read completely must never be compacted over
 * the original file. Appends are allowed only for independent complete lines after proving
 * the stable same file and its exact consumed prefix; resolution markers are refused while
 * the load is incomplete, and every append is refused once the generation is frozen
 * (read failure, short read, disappearance, replacement, shrink, partial tail).
 */
class DurabilityJournalPreservationTest {
    @TempDir
    Path temp;

    private static Path compactTmpSibling(Path journalPath) {
        return journalPath.resolveSibling(journalPath.getFileName() + ".compact.tmp");
    }

    @Test
    void normalJournalCompactsAndRereadsAsBefore() throws Exception {
        Path journalPath = temp.resolve("normal/cooking-durability-journal.jsonl");
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertFalse(journal.isLoadIncomplete());
        assertTrue(journal.appendDeliveryProgress(42L, 3));
        assertTrue(journal.appendDeliveryCompleted(42L));
        assertTrue(journal.appendDeliveryCompleted(43L));
        assertFalse(journal.isLoadIncomplete());
        assertEquals(0, journal.corruptLineCount());
        assertFalse(journal.isReadFailure());

        byte[] before = Files.readAllBytes(journalPath);
        // No active deliveries left: history is dropped, the HIGH_WATER mark is retained.
        assertTrue(journal.compact(Set.of(), Set.of(), Set.of()));
        assertFalse(journal.isLoadIncomplete());

        String compacted = Files.readString(journalPath, StandardCharsets.UTF_8);
        assertTrue(compacted.contains("HIGH_WATER\t43"), compacted);
        assertFalse(compacted.contains("DELIVERY_DONE"), compacted);
        assertTrue(compacted.getBytes(StandardCharsets.UTF_8).length < before.length);

        DurabilityJournal reopened = new DurabilityJournal(journalPath);
        assertFalse(reopened.isLoadIncomplete());
        assertEquals(43L, reopened.maxNumericDeliveryId());
        assertTrue(reopened.readCompletedDeliveryKeys().isEmpty());
    }

    @Test
    void appendReadbackMismatchLeavesAppendUnconfirmedAndMirrorUnadvanced() throws Exception {
        // B-271 P2-1: after force, the actual file is read back (size + SHA-256 + tail
        // bytes) before success is claimed. A same-size in-place tamper between force
        // and readback must leave the append unconfirmed: false returned, the mirror
        // not advanced, and the generation frozen.
        Path journalPath = temp.resolve("readback/journal.jsonl");
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.appendDeliveryProgress(42L, 1));
        journal.setAppendReadbackHookForTest(() -> {
            try {
                byte[] bytes = Files.readAllBytes(journalPath);
                for (int i = bytes.length - 2; i >= 0; i--) {
                    if (bytes[i] >= '0' && bytes[i] <= '9') {
                        bytes[i] = (byte) (bytes[i] == '9' ? '0' : bytes[i] + 1);
                        break;
                    }
                }
                Files.write(journalPath, bytes);
            } catch (java.io.IOException ex) {
                throw new IllegalStateException(ex);
            }
        });
        assertFalse(journal.appendDeliveryProgress(42L, 2),
                "readback mismatch must leave the append unconfirmed");
        assertEquals(1, journal.readDeliveryProgress().get(42L),
                "in-memory mirror must not advance on a readback mismatch");
        assertTrue(journal.isGenerationFrozen(), "readback mismatch freezes the generation");
        assertFalse(journal.verifyDeliveryProgressPersistedOnDisk("42", 2));
        journal.setAppendReadbackHookForTest(null);
    }

    @Test
    void diskVerifyConfirmsProgressAndCompletionAgainstRealFile() throws Exception {
        // B-271 P2-1: delivery progress/completion readback verifies the actual on-disk
        // journal (re-read + size/SHA-256/identity over the consumed prefix), not only
        // the in-memory mirror a same-size rewrite would leave untouched.
        Path journalPath = temp.resolve("disk-verify/journal.jsonl");
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.appendDeliveryProgress(42L, 3));
        assertTrue(journal.appendDeliveryCompleted(42L));
        assertTrue(journal.verifyDeliveryProgressPersistedOnDisk("42", 3));
        assertTrue(journal.verifyDeliveryCompletedPersistedOnDisk("42"));
        assertFalse(journal.verifyDeliveryProgressPersistedOnDisk("42", 4),
                "a count beyond the persisted progress must not verify");
        assertFalse(journal.verifyDeliveryCompletedPersistedOnDisk("43"));

        byte[] bytes = Files.readAllBytes(journalPath);
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == (byte) '3') {
                bytes[i] = (byte) '4';
                break;
            }
        }
        Files.write(journalPath, bytes);
        assertFalse(journal.verifyDeliveryProgressPersistedOnDisk("42", 3),
                "disk verification must detect a same-size rewrite");
    }

    @Test
    void corruptLinesBlockCompactAndKeepOriginalBytesWhileValidLinesStayReadable() throws Exception {
        Path journalPath = temp.resolve("corrupt-mixed/cooking-durability-journal.jsonl");
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.appendDeliveryProgress(42L, 3));
        assertTrue(journal.appendDeliveryCompleted(43L));
        // Unknown type, broken field count, and a non-journal line: all must be skipped.
        Files.writeString(journalPath, "UNKNOWN_TYPE\tfoo\nDELIVERY_PROG\tbroken\n{\"broken\"\n",
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        byte[] before = Files.readAllBytes(journalPath);

        DurabilityJournal reopened = new DurabilityJournal(journalPath);
        assertTrue(reopened.isLoadIncomplete());
        assertEquals(3, reopened.corruptLineCount());
        assertFalse(reopened.isReadFailure());
        assertEquals(3, reopened.readDeliveryProgress().get(42L), "readable lines stay readable");
        assertEquals(Set.of(43L), reopened.readCompletedDeliveryIds());

        assertFalse(reopened.compact(Set.of("43"), Set.of(), Set.of()),
                "compaction must be refused while corrupt lines were skipped");
        assertArrayEquals(before, Files.readAllBytes(journalPath),
                "the original journal bytes must not change");
        assertFalse(Files.exists(compactTmpSibling(journalPath)),
                "no temporary compact file may be left behind");
        assertEquals(Set.of("43"), reopened.readCompletedDeliveryKeys(),
                "a refused compaction must not mutate the in-memory state");
    }

    @Test
    void corruptOnlyJournalBlocksCompactAndKeepsOriginalBytes() throws Exception {
        Path journalPath = temp.resolve("corrupt-only/journal.jsonl");
        Files.createDirectories(journalPath.getParent());
        Files.writeString(journalPath, "GARBAGE\tNaN\tzzz\nUNKNOWN_TYPE\tfoo\n",
                StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(journalPath);

        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.isLoadIncomplete());
        assertEquals(2, journal.corruptLineCount());
        assertTrue(journal.readCompletedDeliveryKeys().isEmpty());
        assertEquals(0, journal.trackedEntryCount());

        assertFalse(journal.compact(Set.of(), Set.of(), Set.of()));
        assertArrayEquals(before, Files.readAllBytes(journalPath));
        assertFalse(Files.exists(compactTmpSibling(journalPath)));
    }

    @Test
    void independentAppendAllowedWithCorruptLinesButResolutionRefused() throws Exception {
        // B-271 §3.2 revised contract: supersedes the earlier "corrupt lines never block
        // appends" expectation. With a completed (newline-closed) corrupt line, identity and
        // the exact consumed prefix can still be proven, so an independent fallback line may
        // be appended; a resolution marker may not (its target state could be hidden).
        Path journalPath = temp.resolve("corrupt-append/journal.jsonl");
        UUID player = UUID.randomUUID();
        long now = 1_700_000_100_000L;
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.appendDeliveryProgress(42L, 1));
        assertTrue(journal.appendDeliveryCompleted(43L));
        Files.writeString(journalPath, "UNKNOWN_TYPE\tfoo\n",
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        DurabilityJournal reopened = new DurabilityJournal(journalPath);
        assertTrue(reopened.isLoadIncomplete());
        assertEquals(1, reopened.corruptLineCount());
        assertFalse(reopened.isGenerationFrozen(),
                "a completed corrupt line alone does not freeze file identity");

        assertFalse(reopened.appendDeliveryCompleted(777L),
                "resolution markers are refused while corrupt lines exist");
        assertFalse(reopened.readCompletedDeliveryKeys().contains("777"),
                "a refused resolution must not pollute memory");
        CookingDatabase.PendingDeliveryRow fallback = new CookingDatabase.PendingDeliveryRow(
                "fallback-1", player.toString(), "custom", "thing", 2, 0L, now);
        assertTrue(reopened.appendPendingDeliveryFallbackBatch(List.of(fallback)),
                "an independent complete line may append after proving the stable prefix");

        String text = Files.readString(journalPath, StandardCharsets.UTF_8);
        assertTrue(text.contains("UNKNOWN_TYPE\tfoo"),
                "appending must never erase the corrupt original lines: " + text);
        assertFalse(text.contains("DELIVERY_DONE\t777"),
                "the refused resolution marker must never reach the file: " + text);

        // Restart equivalent: a fresh instance sees the independent append, not the refused
        // resolution, and still refuses compaction.
        DurabilityJournal restarted = new DurabilityJournal(journalPath);
        assertFalse(restarted.readCompletedDeliveryKeys().contains("777"));
        assertEquals(List.of(fallback), restarted.readPendingDeliveryFallbacks(player));
        assertTrue(restarted.isLoadIncomplete());
        assertEquals(1, restarted.corruptLineCount());

        byte[] before = Files.readAllBytes(journalPath);
        assertFalse(restarted.compact(Set.of("777"), Set.of(), Set.of()));
        assertArrayEquals(before, Files.readAllBytes(journalPath));
    }

    @Test
    void readFailureBlocksCompactAndAppendsAndLeavesPathUntouched() throws Exception {
        // Read-failure equivalent: the journal path is a directory, so stat/read cannot
        // consume it as a journal file.
        Path journalPath = temp.resolve("unreadable/journal-as-directory");
        Files.createDirectories(journalPath);

        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.isReadFailure());
        assertTrue(journal.isLoadIncomplete());
        assertEquals(0, journal.corruptLineCount());

        assertFalse(journal.compact(Set.of(), Set.of(), Set.of()));
        assertFalse(journal.appendDeliveryProgress(1L, 1));
        assertFalse(journal.appendDeliveryCompleted(1L));
        CookingDatabase.PendingDeliveryRow row = new CookingDatabase.PendingDeliveryRow(
                "fallback-read-fail", UUID.randomUUID().toString(), "custom", "thing",
                1, 0L, 1_700_000_200_000L);
        assertFalse(journal.appendPendingDeliveryFallbackBatch(List.of(row)),
                "appends must be refused while a read failure is outstanding");

        assertTrue(Files.isDirectory(journalPath));
        try (Stream<Path> entries = Files.list(journalPath)) {
            assertEquals(0, entries.count(), "nothing may be written into the unreadable path");
        }
        assertFalse(Files.exists(compactTmpSibling(journalPath)));
    }

    @Test
    void cookingDatabaseReopenWithCorruptJournalKeepsJournalBytesUnchanged() throws Exception {
        Path dbPath = temp.resolve("db-preservation/cooking.db");
        Path journalPath = dbPath.toAbsolutePath().getParent()
                .resolve("cooking-durability-journal.jsonl");
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            DurabilityJournal journal = db.durabilityJournal();
            assertEquals(journalPath, journal.journalPath());
            assertTrue(journal.appendDeliveryProgress(42L, 2));
            assertTrue(journal.appendDeliveryCompleted(42L));
        }
        Files.writeString(journalPath, "UNKNOWN_TYPE\tfoo\nDELIVERY_PROG\tbroken\n",
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        byte[] before = Files.readAllBytes(journalPath);

        // Reopen runs the startup compaction path (LCO01 real route) against the corrupt file.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            DurabilityJournal journal = reopened.durabilityJournal();
            assertTrue(journal.isLoadIncomplete(), "startup must notice the corrupt journal");
            assertTrue(journal.readCompletedDeliveryKeys().contains("42"),
                    "valid lines stay readable after reopen");
            assertFalse(reopened.compactDurabilityJournal(),
                    "startup/manual compaction must be refused");
            assertArrayEquals(before, Files.readAllBytes(journalPath),
                    "reopening must not rewrite the corrupt journal");
        }
        assertArrayEquals(before, Files.readAllBytes(journalPath));
        assertFalse(Files.exists(compactTmpSibling(journalPath)));
    }

    @Test
    void repairedJournalReadsCompletelyOnFreshInstanceAndCompactsAgain() throws Exception {
        Path journalPath = temp.resolve("repaired/journal.jsonl");
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.appendDeliveryCompleted(42L));
        Files.writeString(journalPath, "UNKNOWN_TYPE\tfoo\n",
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        DurabilityJournal corrupt = new DurabilityJournal(journalPath);
        assertTrue(corrupt.isLoadIncomplete());
        assertFalse(corrupt.compact(Set.of("42"), Set.of(), Set.of()));

        // Operator repairs the file and restarts: the fresh instance reads it completely.
        Files.writeString(journalPath, "DELIVERY_DONE\t55\n", StandardCharsets.UTF_8);
        DurabilityJournal repaired = new DurabilityJournal(journalPath);
        assertFalse(repaired.isLoadIncomplete());
        assertEquals(0, repaired.corruptLineCount());
        assertEquals(Set.of("55"), repaired.readCompletedDeliveryKeys());
        assertTrue(repaired.compact(Set.of("55"), Set.of(), Set.of()));
        assertFalse(repaired.isLoadIncomplete());
        assertTrue(Files.readString(journalPath, StandardCharsets.UTF_8)
                .contains("DELIVERY_DONE\t55"));
    }

    @Test
    void partialTailFreezesGenerationAppliesCompleteLinesAndRefusesAppends() throws Exception {
        Path journalPath = temp.resolve("partial-tail/journal.jsonl");
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.appendDeliveryCompleted(1L));
        // Torn final write: no terminating newline.
        Files.writeString(journalPath, "DELIVERY_PROG\t2\t1",
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        byte[] before = Files.readAllBytes(journalPath);

        DurabilityJournal reopened = new DurabilityJournal(journalPath);
        assertTrue(reopened.isLoadIncomplete());
        assertTrue(reopened.isGenerationFrozen(), "a partial tail freezes the generation");
        assertEquals(Set.of("1"), reopened.readCompletedDeliveryKeys(),
                "complete newline-closed lines before the tail stay readable");
        assertTrue(reopened.readDeliveryProgressByKey().isEmpty(),
                "the partial segment itself is never applied");

        assertFalse(reopened.appendDeliveryProgress(9L, 1));
        assertFalse(reopened.appendDeliveryCompleted(9L));
        assertFalse(reopened.compact(Set.of("1"), Set.of(), Set.of()));
        assertArrayEquals(before, Files.readAllBytes(journalPath),
                "refused appends/compaction must leave the torn file byte-identical");
        assertFalse(Files.exists(compactTmpSibling(journalPath)));
    }

    @Test
    void shrinkFreezesGenerationAndRefusesAppendsAndCompact() throws Exception {
        Path journalPath = temp.resolve("shrink/journal.jsonl");
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.appendDeliveryCompleted(1L));
        assertTrue(journal.appendDeliveryCompleted(2L));
        assertFalse(journal.isLoadIncomplete());

        // External truncation below the consumed offset (same inode, shorter content).
        Files.write(journalPath, "DELIVERY_DONE\t1\n".getBytes(StandardCharsets.UTF_8));
        byte[] shrunk = Files.readAllBytes(journalPath);

        assertTrue(journal.isLoadIncomplete(), "shrink must be detected on the next sync");
        assertTrue(journal.isGenerationFrozen());
        assertFalse(journal.appendDeliveryProgress(9L, 1));
        assertFalse(journal.appendDeliveryCompleted(9L));
        assertFalse(journal.compact(Set.of(), Set.of(), Set.of()));
        assertArrayEquals(shrunk, Files.readAllBytes(journalPath));
        assertFalse(Files.exists(compactTmpSibling(journalPath)));
    }

    @Test
    void replacementByMoveFreezesGenerationAndDoesNotAdoptNewContents() throws Exception {
        Path journalPath = temp.resolve("replaced/journal.jsonl");
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.appendDeliveryCompleted(1L));
        assertFalse(journal.isLoadIncomplete());

        Path replacement = temp.resolve("replaced/incoming.jsonl");
        Files.writeString(replacement, "DELIVERY_DONE\t999\n", StandardCharsets.UTF_8);
        Files.move(replacement, journalPath, StandardCopyOption.REPLACE_EXISTING);
        byte[] replacedBytes = Files.readAllBytes(journalPath);

        assertTrue(journal.isLoadIncomplete(), "file-identity replacement must freeze");
        assertTrue(journal.isGenerationFrozen());
        assertEquals(Set.of("1"), journal.readCompletedDeliveryKeys(),
                "the replacement generation's lines are never adopted by this instance");
        assertFalse(journal.appendDeliveryProgress(9L, 1));
        assertFalse(journal.compact(Set.of("999"), Set.of(), Set.of()));
        assertArrayEquals(replacedBytes, Files.readAllBytes(journalPath));
        assertFalse(Files.exists(compactTmpSibling(journalPath)));
    }

    @Test
    void disappearanceFreezesGenerationAndAppendsDoNotRecreateFile() throws Exception {
        Path journalPath = temp.resolve("disappeared/journal.jsonl");
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.appendDeliveryCompleted(1L));
        Files.delete(journalPath);

        assertTrue(journal.isLoadIncomplete(), "disappearance of a verified file must freeze");
        assertTrue(journal.isGenerationFrozen());
        assertFalse(journal.appendDeliveryProgress(9L, 1));
        assertFalse(journal.appendDeliveryCompleted(9L));
        assertFalse(journal.compact(Set.of(), Set.of(), Set.of()));
        assertFalse(Files.exists(journalPath),
                "refused appends/compaction must not recreate the journal file");
        assertFalse(Files.exists(compactTmpSibling(journalPath)));
    }

    @Test
    void duplicateAndConflictingEntityLinesAreInvalidAndBlockCompaction() throws Exception {
        Path journalPath = temp.resolve("duplicates/journal.jsonl");
        Files.createDirectories(journalPath.getParent());
        UUID player = UUID.randomUUID();
        String chargeLine = "AI_CHARGE\tk-charge\tk-refund\t" + player
                + "\t100\tcooking_ai_overflow_refund\t1000\n";
        String refundLine = "REFUND\tk-refund\t" + player + "\t100\tcooking_ai_overflow_refund\t1000\n";
        Files.writeString(journalPath,
                chargeLine
                        + chargeLine.replace("\t100\t", "\t50\t") // same key, conflicting payload
                        + refundLine
                        + refundLine.replace("\t100\t", "\t50\t") // same key, conflicting payload
                        + "AI_CHARGE_RESOLVED\tk-charge\n"
                        + chargeLine, // entity arrives after its resolution marker
                StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(journalPath);

        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.isLoadIncomplete());
        assertEquals(3, journal.corruptLineCount(),
                "conflicting charge duplicate, conflicting refund duplicate, and "
                        + "charge-after-resolved are each invalid");
        assertTrue(journal.readUnresolvedAiCharges().isEmpty(),
                "the first charge was resolved by its marker and must stay resolved");
        assertEquals(1, journal.readUnresolvedRefunds().size());
        assertEquals(100L, journal.readUnresolvedRefunds().get(0).coins(),
                "the first adopted refund payload wins; the conflict is never applied");
        assertFalse(journal.compact(Set.of(), Set.of(), Set.of()));
        assertArrayEquals(before, Files.readAllBytes(journalPath));
    }

    @Test
    void nonCanonicalNumericEscapeAndNegativeLinesAreInvalid() throws Exception {
        Path journalPath = temp.resolve("non-canonical/journal.jsonl");
        Files.createDirectories(journalPath.getParent());
        Files.writeString(journalPath,
                "DELIVERY_PROG\t01\t1\n"          // numeric normalization collision with "1"
                        + "DELIVERY_PROG\t2\t-1\n"        // negative progress
                        + "DELIVERY_DONE\ta\\qb\n"        // non-canonical escape (\q)
                        + "HIGH_WATER\t-5\n"              // negative high-water
                        + "AI_CHARGE\tk\t\toops\n",       // wrong field count / blank key
                StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(journalPath);

        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.isLoadIncomplete());
        assertEquals(5, journal.corruptLineCount());
        assertTrue(journal.readDeliveryProgressByKey().isEmpty());
        assertTrue(journal.readCompletedDeliveryKeys().isEmpty());
        assertEquals(0L, journal.maxNumericDeliveryId());
        assertFalse(journal.compact(Set.of(), Set.of(), Set.of()));
        assertArrayEquals(before, Files.readAllBytes(journalPath));
    }

    @Test
    void voidEraApisFailWithoutUpdatingMemoryAndCleanResolutionsSucceed() throws Exception {
        UUID player = UUID.randomUUID();
        long now = 1_700_000_300_000L;

        // (a) Directory-blocked journal: every void-era API reports failure, nothing registers.
        Path blockedPath = temp.resolve("void-blocked/journal-as-directory");
        Files.createDirectories(blockedPath);
        DurabilityJournal blocked = new DurabilityJournal(blockedPath);
        CookingDatabase.PendingAiChargeRow charge = new CookingDatabase.PendingAiChargeRow(
                "cook-sink-x", "cook-refund-x", player.toString(), 100L, "reason", now);
        CookingDatabase.PendingRefundRow refund = new CookingDatabase.PendingRefundRow(
                "cook-refund-x", player.toString(), 100L, "reason", now);
        assertFalse(blocked.appendPendingAiCharge(charge));
        assertFalse(blocked.appendPendingRefund(refund));
        assertFalse(blocked.markAiChargeResolved("cook-sink-x"));
        assertFalse(blocked.markRefundResolved("cook-refund-x"));
        assertTrue(blocked.readUnresolvedAiCharges().isEmpty());
        assertTrue(blocked.readUnresolvedRefunds().isEmpty());

        // (b) Clean journal: append + resolution succeed; re-append after resolution fails.
        Path cleanPath = temp.resolve("void-clean/journal.jsonl");
        DurabilityJournal clean = new DurabilityJournal(cleanPath);
        assertTrue(clean.appendPendingAiCharge(charge));
        assertTrue(clean.appendPendingRefund(refund));
        assertEquals(List.of(charge), clean.readUnresolvedAiCharges());
        assertEquals(List.of(refund), clean.readUnresolvedRefunds());
        assertTrue(clean.markAiChargeResolved("cook-sink-x"));
        assertTrue(clean.markRefundResolved("cook-refund-x"));
        assertTrue(clean.readUnresolvedAiCharges().isEmpty());
        assertTrue(clean.readUnresolvedRefunds().isEmpty());
        assertFalse(clean.appendPendingAiCharge(charge),
                "re-appending a resolved charge key is a conflict, never a new entity");
        assertTrue(clean.markAiChargeResolved("cook-sink-x"),
                "an already-persisted resolution marker is idempotent");

        // (c) Corrupt journal: adopting lines stay readable, but resolutions (including for
        // a never-seen target) are refused and stay unresolved across a restart.
        Path corruptPath = temp.resolve("void-corrupt/journal.jsonl");
        Files.createDirectories(corruptPath.getParent());
        Files.writeString(corruptPath,
                "AI_CHARGE\tcook-sink-x\tcook-refund-x\t" + player + "\t100\treason\t" + now + "\n"
                        + "REFUND\tcook-refund-x\t" + player + "\t100\treason\t" + now + "\n"
                        + "UNKNOWN_TYPE\tfoo\n",
                StandardCharsets.UTF_8);
        DurabilityJournal corrupt = new DurabilityJournal(corruptPath);
        assertTrue(corrupt.isLoadIncomplete());
        assertEquals(List.of(charge), corrupt.readUnresolvedAiCharges());
        assertFalse(corrupt.markAiChargeResolved("cook-sink-x"));
        assertFalse(corrupt.markRefundResolved("cook-refund-x"));
        assertFalse(corrupt.markAiChargeResolved("never-seen-charge"),
                "unknown-target resolutions are refused while corrupt lines exist");
        assertEquals(List.of(charge), corrupt.readUnresolvedAiCharges());
        assertEquals(List.of(refund), corrupt.readUnresolvedRefunds());
        DurabilityJournal restarted = new DurabilityJournal(corruptPath);
        assertEquals(List.of(charge), restarted.readUnresolvedAiCharges(),
                "refused resolutions persist nothing across restart");
    }

    @Test
    void deliveryEngineHandsOverNothingWhenJournalLoadIsIncomplete() throws Exception {
        Path caseDir = temp.resolve("delivery-guard");
        Path dbPath = caseDir.resolve("cooking.db");
        Path journalPath = caseDir.resolve("cooking-durability-journal.jsonl");
        Files.createDirectories(caseDir);
        Files.writeString(journalPath, "UNKNOWN_TYPE\tfoo\n", StandardCharsets.UTF_8);
        UUID player = UUID.randomUUID();
        AtomicInteger handovers = new AtomicInteger();
        AtomicInteger deliveredNotifications = new AtomicInteger();

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            assertTrue(db.durabilityJournal().isLoadIncomplete());
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "guard-row-1", player.toString(), "custom", "thing", 1, 0L, 1_700_000_400_000L));

            int completed = FuguCookingPlugin.processPendingDeliveries(
                    player,
                    FuguCookingPlugin.DeliveryStore.wrapping(db),
                    row -> Optional.of(List.of("item")),
                    (deliveryId, itemIndex, item) -> {
                        handovers.incrementAndGet();
                        return true;
                    },
                    FuguCookingPlugin.RecipientReceiptStore.none(),
                    message -> {},
                    row -> deliveredNotifications.incrementAndGet());

            assertEquals(0, completed);
            assertEquals(0, handovers.get(),
                    "no item may be handed over from an incomplete journal");
            assertEquals(0, deliveredNotifications.get(),
                    "no success notification may fire for a refused delivery");
            assertEquals(1, db.listPendingDeliveries(player).size(),
                    "the pending row is kept untouched for a repaired restart");
        }
    }

    // ---- B-271 revised §8.3: downgrade protection / legacy-format compatibility ----
    // Grounds for replacing the former OP_* lifecycle tests below: revision forbids adding
    // OP_* lines to this legacy file (an old deployment's compaction could erase unknown
    // lines). The lifecycle migrated to CookingOperationJournalTest (separate file,
    // fsync + readback, single writer); the tests here pin the legacy journal to its
    // pre-existing record types only.

    @Test
    void legacyJournalWritesOnlyLegacyRecordTypesAndCompacts() throws Exception {
        Path journalPath = temp.resolve("legacy-format/journal.jsonl");
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.appendDeliveryProgress(42L, 1));
        assertTrue(journal.appendDeliveryCompleted(42L));
        assertTrue(journal.appendPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                "cook-sink-ai_overflow-legacy", "cook-refund-ai_overflow-legacy",
                UUID.randomUUID().toString(), 100L, "cooking_ai_overflow_refund",
                1_700_000_600_000L)));
        assertTrue(journal.appendPendingRefund(new CookingDatabase.PendingRefundRow(
                "cook-refund-ai_overflow-legacy", UUID.randomUUID().toString(), 100L,
                "cooking_ai_overflow_refund", 1_700_000_600_001L)));

        assertTrue(journal.compact(Set.of("42"), Set.of("cook-sink-ai_overflow-legacy"),
                Set.of("cook-refund-ai_overflow-legacy")));
        List<String> lines = Files.readAllLines(journalPath, StandardCharsets.UTF_8);
        assertFalse(lines.isEmpty());
        assertTrue(lines.stream().noneMatch(line -> line.startsWith("OP_")),
                "the legacy journal must never contain operation-lifecycle lines: " + lines);
        assertTrue(lines.stream().allMatch(line -> line.startsWith("DELIVERY_")
                        || line.startsWith("PENDING_DELIVERY") || line.startsWith("HIGH_WATER")
                        || line.startsWith("AI_CHARGE") || line.startsWith("REFUND")),
                "only pre-existing legacy record types are written: " + lines);
        assertFalse(journal.isLoadIncomplete());
    }

    @Test
    void operationLinesInLegacyJournalFreezeAndAreNeverCompactedAway() throws Exception {
        // Downgrade protection: if OP_* lines ever appear in this legacy file, they are
        // unknown record types — the generation freezes, compaction is refused, and the
        // original bytes are preserved instead of being silently dropped by compaction.
        Path journalPath = temp.resolve("legacy-op-lines/journal.jsonl");
        Files.createDirectories(journalPath.getParent());
        UUID opId = UUID.randomUUID();
        Files.writeString(journalPath,
                "DELIVERY_PROG\t42\t1\n"
                        + "OP_BEGIN\t" + opId + "\tAI_CHARGE\tcook-sink-x\tcook-refund-x\t"
                        + UUID.randomUUID() + "\tai_overflow\t100\t1700000700000\n"
                        + "OP_CONFIRMED\t" + opId + "\n",
                StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(journalPath);

        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.isLoadIncomplete(),
                "OP_* lines are unknown types in the legacy journal and freeze the generation");
        assertEquals(2, journal.corruptLineCount(), "both OP_* lines count as corrupt/unknown");
        assertFalse(journal.compact(Set.of("42"), Set.of(), Set.of()),
                "an incomplete generation is never compacted over the original");
        assertArrayEquals(before, Files.readAllBytes(journalPath),
                "unknown operation lines are preserved byte-identical, never erased");
    }

    @Test
    void legacyCompactionNeverTouchesSiblingOperationJournalFile() throws Exception {
        // The separate operation journal is invisible to the legacy reader: compacting
        // (or appending to) the legacy journal leaves cooking-durability-ops.tsv
        // byte-identical, so an old deployment can never erase operation state.
        Path dir = temp.resolve("legacy-sibling");
        Path journalPath = dir.resolve("cooking-durability-journal.jsonl");
        Path opsPath = dir.resolve(CookingOperationJournal.FILE_NAME);
        Files.createDirectories(dir);
        String opsContent = CookingOperationJournal.HEADER + "\n"
                + "OP_BEGIN\t" + UUID.randomUUID()
                + "\t-\tAI_CHARGE\tAI_CHARGE\tcook-sink-x\tcook-refund-x\t-\t"
                + UUID.randomUUID() + "\tai_overflow\t100\t1700000700000\n";
        Files.writeString(opsPath, opsContent, StandardCharsets.UTF_8);

        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.appendDeliveryProgress(7L, 1));
        assertTrue(journal.compact(Set.of(), Set.of(), Set.of()));
        assertEquals(opsContent, Files.readString(opsPath, StandardCharsets.UTF_8),
                "legacy appends/compaction must not modify the operation journal file");
    }

    // ---- B-271 revised §8.3 latest (Dot e292afeb): legal repeats vs illegal duplicates,
    // limited-append scope, and the §8.1/§8.7-2 startup publication gate ----

    @Test
    void legalLegacyProgressAndCompletionRepeatsStayReadableAndCompactable() throws Exception {
        // Old-format fixture: same-key DELIVERY_PROG repeats before completion and
        // repeated DELIVERY_DONE / resolved markers are the legacy writer's idempotent
        // shape. They remain readable, are not corrupt/frozen, and compaction still
        // works — but a repeat evidences only the recorded count/completion already in
        // the file, never a new effect beyond it.
        Path journalPath = temp.resolve("legal-repeats/journal.jsonl");
        Files.createDirectories(journalPath.getParent());
        UUID player = UUID.randomUUID();
        Files.writeString(journalPath,
                "HIGH_WATER\t42\n"
                        + "DELIVERY_PROG\t42\t1\n"
                        + "DELIVERY_PROG\t42\t2\n"
                        + "DELIVERY_PROG\t42\t2\n"
                        + "DELIVERY_PROG\t42\t1\n"
                        + "DELIVERY_DONE\t42\n"
                        + "DELIVERY_DONE\t42\n"
                        + "DELIVERY_PROG\t43\t1\n"
                        + "DELIVERY_PROG\t43\t1\n"
                        + "AI_CHARGE\tk-charge-r\tk-refund-r\t" + player
                        + "\t100\tcooking_ai_overflow_refund\t1700000900000\n"
                        + "AI_CHARGE_RESOLVED\tk-charge-r\n"
                        + "AI_CHARGE_RESOLVED\tk-charge-r\n"
                        + "REFUND\tk-refund-r\t" + player
                        + "\t100\tcooking_ai_overflow_refund\t1700000900001\n"
                        + "REFUND_RESOLVED\tk-refund-r\n"
                        + "REFUND_RESOLVED\tk-refund-r\n",
                StandardCharsets.UTF_8);

        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertFalse(journal.isLoadIncomplete(), "legal legacy repeats are not corrupt");
        assertEquals(0, journal.corruptLineCount());
        assertFalse(journal.isGenerationFrozen());
        assertEquals(Map.of("42", 2, "43", 1), journal.readDeliveryProgressByKey(),
                "progress keeps the maximum recorded count across repeats");
        assertEquals(Set.of("42"), journal.readCompletedDeliveryKeys());
        assertTrue(journal.readUnresolvedAiCharges().isEmpty());
        assertTrue(journal.readUnresolvedRefunds().isEmpty());
        assertEquals(43L, journal.maxNumericDeliveryId());

        assertTrue(journal.verifyDeliveryProgressPersistedOnDisk("43", 1));
        assertFalse(journal.verifyDeliveryProgressPersistedOnDisk("43", 2),
                "a repeat is not evidence of an effect beyond the recorded count");
        assertTrue(journal.verifyDeliveryCompletedPersistedOnDisk("42"));
        assertFalse(journal.verifyDeliveryCompletedPersistedOnDisk("43"));

        assertTrue(journal.compact(Set.of("42", "43"), Set.of("k-charge-r"), Set.of("k-refund-r")),
                "a generation with only legal repeats still compacts");
        DurabilityJournal reopened = new DurabilityJournal(journalPath);
        assertFalse(reopened.isLoadIncomplete());
        assertEquals(Map.of("43", 1), reopened.readDeliveryProgressByKey());
        assertEquals(Set.of("42"), reopened.readCompletedDeliveryKeys());
        assertEquals(43L, reopened.maxNumericDeliveryId(), "HIGH_WATER survives compaction");
    }

    @Test
    void legacyDoneRepeatRowIsCleanupOnlyAndProgressRepeatResumesOnlyRecordedItems() throws Exception {
        // Engine level: a repeated DONE for a still-pending DB row converges as cleanup
        // only (row deleted, no handover, no success notification); a repeated PROG
        // resumes after exactly the recorded items. Repeats are never evidence that a
        // new item was handed over in this run. (Startup compaction on reopen normalizes
        // the raw repeats — the journal-level fixture above pins raw repeat reading.)
        Path caseDir = temp.resolve("legal-repeats-engine");
        Path dbPath = caseDir.resolve("cooking.db");
        Path journalPath = caseDir.resolve("cooking-durability-journal.jsonl");
        UUID player = UUID.randomUUID();
        long now = 1_700_000_950_000L;
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "42", player.toString(), "custom", "thing", 2, 0L, now));
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "43", player.toString(), "custom", "thing", 2, 0L, now));
        }
        Files.writeString(journalPath,
                "DELIVERY_PROG\t42\t2\nDELIVERY_PROG\t42\t2\n"
                        + "DELIVERY_DONE\t42\nDELIVERY_DONE\t42\n"
                        + "DELIVERY_PROG\t43\t1\nDELIVERY_PROG\t43\t1\n",
                StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);

        List<String> handovers = new ArrayList<>();
        List<String> notified = new ArrayList<>();
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            int completed = FuguCookingPlugin.processPendingDeliveries(
                    player,
                    FuguCookingPlugin.DeliveryStore.wrapping(db),
                    row -> Optional.of(List.of("item-a", "item-b")),
                    (deliveryId, itemIndex, item) -> {
                        handovers.add(deliveryId + ":" + itemIndex);
                        return true;
                    },
                    FuguCookingPlugin.RecipientReceiptStore.none(),
                    message -> {},
                    row -> notified.add(row.id()));

            assertEquals(2, completed);
            assertEquals(List.of("43:1"), handovers,
                    "42 is cleanup-only and 43 resumes after its one recorded item");
            assertEquals(List.of("43"), notified,
                    "cleanup of the repeated DONE sends no success notification");
            assertTrue(db.listPendingDeliveries(player).isEmpty());
            assertEquals(Set.of("42", "43"), db.durabilityJournal().readCompletedDeliveryKeys());
            assertEquals(2, db.durabilityJournal().readDeliveryProgressByKey().get("43"));
        }
    }

    @Test
    void illegalDuplicatesAndUnknownVersionLinesBlockCompactionAndPreserveBytes() throws Exception {
        // The illegal side of §8.3 latest: PROG after DONE, a duplicate entity line, and
        // an unknown version-contract type each reject whole, mark the generation
        // incomplete (compact frozen), and keep the original bytes intact.
        Path journalPath = temp.resolve("illegal-duplicates/journal.jsonl");
        Files.createDirectories(journalPath.getParent());
        UUID player = UUID.randomUUID();
        String pendingLine = "PENDING_DELIVERY\trow-1\t" + player
                + "\tcustom\tthing\t1\t0\t1700000960000\n";
        Files.writeString(journalPath,
                "DELIVERY_PROG\t42\t1\n"
                        + "DELIVERY_DONE\t42\n"
                        + "DELIVERY_PROG\t42\t2\n"
                        + pendingLine
                        + pendingLine
                        + "DELIVERY_PROG_V2\t9\t1\n",
                StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(journalPath);

        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(journal.isLoadIncomplete());
        assertEquals(3, journal.corruptLineCount(),
                "progress-after-completion, duplicate entity, and unknown version type");
        assertEquals(Map.of("42", 1), journal.readDeliveryProgressByKey(),
                "the illegal progress repeat is never applied");
        assertEquals(Set.of("42"), journal.readCompletedDeliveryKeys());
        assertEquals(1, journal.readPendingDeliveryFallbacks(player).size(),
                "the first pending-delivery entity stays readable exactly once");

        assertFalse(journal.compact(Set.of("42"), Set.of(), Set.of()));
        assertArrayEquals(before, Files.readAllBytes(journalPath));
        assertFalse(Files.exists(compactTmpSibling(journalPath)));
    }

    @Test
    void limitedAppendWhileIncompleteConvergesOnlyAndNeverLiftsTheBlock() throws Exception {
        // §3.2/§8.3 latest scope: while completed corrupt lines exist, only independent
        // post-effect convergence records may append (after exact-prefix proof).
        // Resolution markers stay refused, the generation stays incomplete/blocked, and
        // an appended line is never a send permission or a new ACCEPTED/PROCESSING basis.
        // After an identity freeze (partial tail) every append is refused.
        Path caseDir = temp.resolve("limited-append");
        Path dbPath = caseDir.resolve("cooking.db");
        Path journalPath = caseDir.resolve("cooking-durability-journal.jsonl");
        Files.createDirectories(caseDir);
        Files.writeString(journalPath, "UNKNOWN_TYPE\tfoo\n", StandardCharsets.UTF_8);
        UUID player = UUID.randomUUID();
        long now = 1_700_001_000_000L;
        CookingDatabase.PendingAiChargeRow charge = new CookingDatabase.PendingAiChargeRow(
                "cook-sink-limited", "cook-refund-limited", player.toString(), 100L, "reason", now);
        CookingDatabase.PendingRefundRow refund = new CookingDatabase.PendingRefundRow(
                "cook-refund-limited", player.toString(), 100L, "reason", now);

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            DurabilityJournal journal = db.durabilityJournal();
            assertTrue(journal.isLoadIncomplete());
            assertTrue(db.isOperationLifecycleBlocked());

            assertTrue(journal.appendPendingAiCharge(charge),
                    "post-effect obligation record may converge while incomplete");
            assertTrue(journal.appendPendingRefund(refund));
            assertTrue(journal.appendDeliveryProgress("42", 1),
                    "progress for an already-handed item is a convergence record");

            assertFalse(journal.markAiChargeResolved("cook-sink-limited"),
                    "resolution markers stay refused while incomplete");
            assertFalse(journal.markRefundResolved("cook-refund-limited"));
            assertFalse(journal.appendDeliveryCompleted("42"),
                    "completion resolution stays refused while incomplete");

            assertTrue(journal.isLoadIncomplete(), "appends never lift the incomplete generation");
            assertTrue(db.isOperationLifecycleBlocked(),
                    "an appended convergence line is not a send permission");
            assertFalse(db.compactDurabilityJournal());

            String text = Files.readString(journalPath, StandardCharsets.UTF_8);
            assertTrue(text.contains("UNKNOWN_TYPE\tfoo"), "original corrupt bytes preserved");
            assertFalse(text.contains("DELIVERY_DONE"), text);
            assertFalse(text.contains("AI_CHARGE_RESOLVED"), text);
            assertFalse(text.contains("REFUND_RESOLVED"), text);
        }

        DurabilityJournal restarted = new DurabilityJournal(journalPath);
        assertTrue(restarted.isLoadIncomplete());
        assertEquals(List.of(charge), restarted.readUnresolvedAiCharges());
        assertEquals(List.of(refund), restarted.readUnresolvedRefunds());

        Path frozenPath = temp.resolve("limited-append-frozen/journal.jsonl");
        DurabilityJournal frozenSetup = new DurabilityJournal(frozenPath);
        assertTrue(frozenSetup.appendDeliveryCompleted(1L));
        Files.writeString(frozenPath, "DELIVERY_PROG\t2\t1",
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        DurabilityJournal frozen = new DurabilityJournal(frozenPath);
        assertTrue(frozen.isGenerationFrozen());
        assertFalse(frozen.appendPendingAiCharge(charge));
        assertFalse(frozen.appendPendingRefund(refund));
        assertFalse(frozen.appendPendingDeliveryFallbackBatch(List.of(
                new CookingDatabase.PendingDeliveryRow(
                        "frozen-row", player.toString(), "custom", "thing", 1, 0L, now))));
        assertFalse(frozen.appendDeliveryProgress("42", 1));
    }

    @Test
    void startupGatePassesOnlyGenuineFirstRunAndBlocksSeededBadGenerations() throws Exception {
        // §8.1/§8.7-2: the plugin publication gate passes a genuine first run (nothing
        // on disk) while a pre-seeded incomplete durability generation or a degraded
        // operation-journal generation blocks publication, with startup compaction
        // refusing to replace either original.
        Path freshDir = temp.resolve("startup-fresh");
        try (CookingDatabase db = new CookingDatabase(freshDir.resolve("cooking.db"))) {
            assertFalse(db.isOperationLifecycleBlocked(), "genuine first run is publishable");
            assertFalse(FuguCookingPlugin.isStartupPublicationBlocked(db));
        }

        Path corruptDir = temp.resolve("startup-corrupt");
        Files.createDirectories(corruptDir);
        Path corruptJournal = corruptDir.resolve("cooking-durability-journal.jsonl");
        Files.writeString(corruptJournal, "UNKNOWN_TYPE\tfoo\n", StandardCharsets.UTF_8);
        byte[] corruptBefore = Files.readAllBytes(corruptJournal);
        try (CookingDatabase db = new CookingDatabase(corruptDir.resolve("cooking.db"))) {
            assertTrue(db.isOperationLifecycleBlocked());
            assertTrue(FuguCookingPlugin.isStartupPublicationBlocked(db),
                    "incomplete durability generation must not be published");
            assertArrayEquals(corruptBefore, Files.readAllBytes(corruptJournal),
                    "startup compaction must not replace the incomplete generation");
        }

        Path degradedDir = temp.resolve("startup-ops-degraded");
        Files.createDirectories(degradedDir);
        Path opsPath = degradedDir.resolve(CookingOperationJournal.FILE_NAME);
        Files.writeString(opsPath,
                CookingOperationJournal.HEADER + "\nOP_PROCESSING\t" + UUID.randomUUID(),
                StandardCharsets.UTF_8);
        byte[] opsBefore = Files.readAllBytes(opsPath);
        try (CookingDatabase db = new CookingDatabase(degradedDir.resolve("cooking.db"))) {
            assertTrue(db.operationJournal().isDegraded());
            assertTrue(FuguCookingPlugin.isStartupPublicationBlocked(db),
                    "degraded operation journal must not be published");
            assertArrayEquals(opsBefore, Files.readAllBytes(opsPath));
        }
    }

    // The former OP_* corrupt/partial/blocked cases now live in CookingOperationJournalTest
    // (corruptDuplicateAndPartialLinesDegradeWithPreservationCopy,
    // blockedJournalRegistersNothing, fsyncFailureDegradesAndUnsavableUnknownKeepsProcessingBasis):
    // those lines are unknown types in this legacy file by design (see above).
}
