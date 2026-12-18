package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-230 G7-M40-02: write-ahead exchange journal. Covers intent-before-removal, separate
 * removal/settlement/return recording, explicit-rejection file-only return while disabled,
 * OUTCOME_UNKNOWN retention and same-id replay after restart, partial removal, save failures at
 * each phase boundary, and journal corruption/atomicity.
 */
final class RaidArtifactExchangeWalTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-0000000000b1");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    // ---------------------------------------------------------------- journal unit tests

    private static RaidExchangeJournal.Entry sampleEntry(String idem, long now) {
        return new RaidExchangeJournal.Entry(
                idem,
                P1,
                "fugu_coin",
                10L,
                12_345L,
                2,
                now,
                now,
                RaidExchangeJournal.Phase.INTENT,
                "",
                false,
                "prepared",
                List.of(
                        new RaidExchangeJournal.StoredItem("QUFBQQ==", 1, 0, false),
                        new RaidExchangeJournal.StoredItem(
                                "QkJCQg==",
                                2,
                                -1,
                                true,
                                RaidExchangeJournal.ReturnState.INVENTORY_PARTIAL,
                                "UkVN",
                                1)));
    }

    @Test
    void journalRoundTripPreservesAmountsUnitPhasesAndItemStates(@TempDir Path tempDir) {
        Path file = tempDir.resolve("exchange-journal.yml");
        long now = System.currentTimeMillis();
        RaidExchangeJournal journal = new RaidExchangeJournal(file, silent());
        assertTrue(journal.upsert(sampleEntry("raid:exchange:" + P1 + ":one", now)));
        assertTrue(
                journal.transition(
                        "raid:exchange:" + P1 + ":one",
                        RaidExchangeJournal.Phase.REMOVED,
                        "",
                        true,
                        "removal-confirmed"));
        assertTrue(
                journal.updateItem(
                        "raid:exchange:" + P1 + ":one",
                        0,
                        new RaidExchangeJournal.StoredItem(
                                "QUFBQQ==",
                                1,
                                0,
                                false,
                                RaidExchangeJournal.ReturnState.INVENTORY_DONE,
                                "",
                                0)));

        RaidExchangeJournal reloaded = new RaidExchangeJournal(file, silent());
        RaidExchangeJournal.Entry actual = reloaded.find("raid:exchange:" + P1 + ":one").orElseThrow();
        assertEquals(P1, actual.playerId());
        assertEquals("fugu_coin", actual.currencyId());
        assertEquals(10L, actual.minorPerCoin(), "currency unit snapshot must survive restart");
        assertEquals(12_345L, actual.totalMinor());
        assertEquals(2, actual.itemCount());
        assertEquals(RaidExchangeJournal.Phase.REMOVED, actual.phase());
        assertTrue(actual.removalConfirmed());
        assertEquals(2, actual.items().size());
        assertEquals(
                RaidExchangeJournal.ReturnState.INVENTORY_DONE, actual.items().get(0).returnState());
        assertEquals(
                RaidExchangeJournal.ReturnState.INVENTORY_PARTIAL, actual.items().get(1).returnState());
        assertEquals("UkVN", actual.items().get(1).remainderItemB64());
        assertEquals(1, actual.items().get(1).remainderCount());
        assertTrue(actual.items().get(1).offHand());

        // Empty snapshot deletes the file rather than leaving an empty journal behind.
        assertTrue(reloaded.remove(actual.idem()));
        assertFalse(Files.exists(file));
        assertTrue(new RaidExchangeJournal(file, silent()).listEntries().isEmpty());
    }

    @Test
    void journalWriteAndMoveFailuresKeepPreviousFileBytes(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("exchange-journal.yml");
        long now = System.currentTimeMillis();
        RaidExchangeJournal.Entry first = sampleEntry("raid:exchange:" + P1 + ":first", now);
        assertTrue(new RaidExchangeJournal(file, silent()).upsert(first));
        byte[] before = Files.readAllBytes(file);

        FailOps failWrite = new FailOps();
        failWrite.failWrite = true;
        RaidExchangeJournal failingWrite = new RaidExchangeJournal(file, silent(), failWrite);
        assertFalse(failingWrite.upsert(sampleEntry("raid:exchange:" + P1 + ":second", now + 1)));
        assertTrue(
                java.util.Arrays.equals(before, Files.readAllBytes(file)),
                "write failure must not corrupt the previous journal");

        FailOps failMove = new FailOps();
        failMove.failMove = true;
        RaidExchangeJournal failingMove = new RaidExchangeJournal(file, silent(), failMove);
        assertFalse(failingMove.upsert(sampleEntry("raid:exchange:" + P1 + ":second", now + 1)));
        assertTrue(
                java.util.Arrays.equals(before, Files.readAllBytes(file)),
                "move failure must leave the previous journal intact");

        FailOps failDelete = new FailOps();
        failDelete.failDelete = true;
        RaidExchangeJournal failingDelete = new RaidExchangeJournal(file, silent(), failDelete);
        assertFalse(
                failingDelete.remove(first.idem()),
                "removing the last entry deletes the file; a delete failure must report false");
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(file)));

        RaidExchangeJournal reloaded = new RaidExchangeJournal(file, silent());
        assertEquals(1, reloaded.listEntries().size());
        assertEquals(first.idem(), reloaded.listEntries().get(0).idem());
    }

    @Test
    void journalCorruptionIsQuarantinedWithOriginalBytes(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("exchange-journal.yml");
        byte[] corrupt = "entries: [broken".getBytes(StandardCharsets.UTF_8);
        Files.write(file, corrupt);

        RaidExchangeJournal journal = new RaidExchangeJournal(file, silent());
        assertTrue(journal.listEntries().isEmpty());
        assertFalse(journal.isDegraded(), "successful quarantine must preserve the original");
        Path quarantined = journal.lastQuarantinedPath();
        assertNotNull(quarantined);
        assertTrue(
                quarantined.getFileName().toString().startsWith("exchange-journal.yml.corrupt-"));
        assertTrue(java.util.Arrays.equals(corrupt, Files.readAllBytes(quarantined)));
        assertFalse(Files.exists(file));

        long now = System.currentTimeMillis();
        assertTrue(journal.upsert(sampleEntry("raid:exchange:" + P1 + ":after", now)));
        assertEquals(
                1, new RaidExchangeJournal(file, silent()).listEntries().size());
    }

    @Test
    void journalCorruptionWithFailedQuarantineDegradesAndRefusesSaves(@TempDir Path tempDir)
            throws IOException {
        Path file = tempDir.resolve("exchange-journal.yml");
        byte[] corrupt = ":: not yaml ::".getBytes(StandardCharsets.UTF_8);
        Files.write(file, corrupt);

        FailOps ops = new FailOps();
        ops.failMove = true;
        RaidExchangeJournal journal = new RaidExchangeJournal(file, silent(), ops);
        assertTrue(journal.listEntries().isEmpty());
        assertTrue(journal.isDegraded(), "failed quarantine must force read-only degraded mode");
        assertTrue(Files.exists(file), "original corrupt file must be preserved");
        assertTrue(java.util.Arrays.equals(corrupt, Files.readAllBytes(file)));

        long now = System.currentTimeMillis();
        assertFalse(journal.upsert(sampleEntry("raid:exchange:" + P1 + ":blocked", now)));
        assertFalse(journal.flush());
        assertTrue(
                java.util.Arrays.equals(corrupt, Files.readAllBytes(file)),
                "degraded journal must never overwrite the unreadable original");
    }

    // ---------------------------------------------------------------- service tests

    @Test
    void intentIsPersistedBeforeRemovalAndOkClearsJournal(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            ItemStack art = extractedArtifact(3, 1L, "run-wal-ok");
            long expectedMinor = RaidArtifactItems.appraiseExtractedUnitMinor(art);
            h.storage[0] = art;

            List<String> phasesAtRemoval = new ArrayList<>();
            h.onSetItem =
                    idx -> {
                        RaidExchangeJournal onDisk = new RaidExchangeJournal(journalPath, silent());
                        onDisk
                                .listEntries()
                                .forEach(e -> phasesAtRemoval.add(e.phase().name()));
                    };
            AtomicReference<String> seenIdem = new AtomicReference<>();
            AtomicReference<Long> seenMinorPerCoin = new AtomicReference<>();
            RaidArtifactExchangeService exchange =
                    h.newService(
                            (uuid, currency, minor, idem) -> {
                                seenIdem.set(idem);
                                assertEquals(expectedMinor, minor);
                                assertEquals("fugu_coin", currency);
                                assertNull(h.storage[0], "removal happens before settlement dispatch");
                                seenMinorPerCoin.set(
                                        h.journal()
                                                .find(idem)
                                                .map(RaidExchangeJournal.Entry::minorPerCoin)
                                                .orElse(-1L));
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            h.journal());

            exchange.exchangeAllExtracted(h.player());

            assertEquals(List.of("INTENT"), phasesAtRemoval, "WAL intent must be on disk before removal");
            assertNotNull(seenIdem.get());
            assertEquals(
                    Math.max(1L, h.config.minorPerCoin()),
                    seenMinorPerCoin.get(),
                    "journal snapshot must store config.minorPerCoin() at intent time");
            assertNull(h.storage[0]);
            assertTrue(
                    new RaidExchangeJournal(journalPath, silent()).listEntries().isEmpty(),
                    "OK settlement must clear the journal entry");
            assertTrue(h.messages.stream().anyMatch(m -> m.contains("ふぐコイン")));
        }
    }

    @Test
    void explicitRejectedRestoresInventoryAndRestartDoesNotDoubleReturn(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            ItemStack art = extractedArtifact(3, 1L, "run-wal-reject");
            long expectedMinor = RaidArtifactItems.appraiseExtractedUnitMinor(art);
            h.storage[0] = art;
            CompletableFuture<RaidArtifactExchangeService.RewardOutcome> pending =
                    new CompletableFuture<>();
            RaidArtifactExchangeService exchange =
                    h.newService((u, c, m, i) -> pending, h.journal());
            exchange.exchangeAllExtracted(h.player());
            assertNull(h.storage[0]);

            pending.complete(RaidArtifactExchangeService.RewardOutcome.EXPLICIT_REJECTED);

            assertNotNull(h.storage[0], "explicit rejection must restore the consumed artifact");
            assertEquals(
                    expectedMinor, RaidArtifactItems.appraiseExtractedUnitMinor(h.storage[0]));
            assertTrue(h.journal().listEntries().isEmpty());

            AtomicReference<Integer> replayCalls = new AtomicReference<>(0);
            RaidArtifactExchangeService restarted =
                    h.newService(
                            (u, c, m, i) -> {
                                replayCalls.set(replayCalls.get() + 1);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            new RaidExchangeJournal(journalPath, silent()));
            assertEquals(0, restarted.recoverPendingOnEnable(), "nothing pending after a completed return");
            assertEquals(0, replayCalls.get(), "restart must not re-pay a returned exchange");
            long artifactsInInventory =
                    java.util.Arrays.stream(h.storage)
                            .filter(s -> RaidArtifactItems.appraiseExtractedUnitMinor(s) > 0)
                            .count();
            assertEquals(1, artifactsInInventory, "restart must not duplicate the returned artifact");
        }
    }

    @Test
    void outcomeUnknownIsRetainedAndRestartReplaysSameIdemUntilResolved(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            // The unit snapshot comes from RaidConfig.minorPerCoin() at intent time (canonical
            // 100 after L5; the stored-unit replay itself is covered by the crafted-entry test).
            long expectedUnit = Math.max(1L, h.config.minorPerCoin());
            ItemStack art = extractedArtifact(3, 1L, "run-wal-unknown");
            long expectedMinor = RaidArtifactItems.appraiseExtractedUnitMinor(art);
            h.storage[0] = art;

            AtomicReference<String> firstIdem = new AtomicReference<>();
            RaidArtifactExchangeService exchange =
                    h.newService(
                            (u, c, m, i) -> {
                                firstIdem.set(i);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OUTCOME_UNKNOWN);
                            },
                            h.journal());
            exchange.exchangeAllExtracted(h.player());

            assertNull(h.storage[0], "unknown outcome must never auto-return (double-mint guard)");
            RaidExchangeJournal.Entry retained = h.journal().find(firstIdem.get()).orElseThrow();
            assertEquals(RaidExchangeJournal.Phase.OUTCOME_UNKNOWN, retained.phase());
            assertTrue(retained.removalConfirmed());
            assertEquals("OUTCOME_UNKNOWN", retained.settlementOutcome());
            assertEquals(expectedUnit, retained.minorPerCoin(), "unit snapshot from intent time");
            assertEquals(expectedMinor, retained.totalMinor());

            // Restart replay that is still unknown: retained again, still no return.
            RaidArtifactExchangeService unknownRestart =
                    h.newService(
                            (u, c, m, i) -> {
                                assertEquals(firstIdem.get(), i, "replay must reuse the operation id");
                                assertEquals(expectedMinor, m);
                                assertEquals("fugu_coin", c);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OUTCOME_UNKNOWN);
                            },
                            new RaidExchangeJournal(journalPath, silent()));
            assertEquals(1, unknownRestart.recoverPendingOnEnable());
            assertNull(h.storage[0]);
            assertTrue(h.journal().find(firstIdem.get()).isPresent());

            // Restart replay resolving OK: settled under the same id, coins from the stored unit.
            RaidArtifactExchangeService okRestart =
                    h.newService(
                            (u, c, m, i) -> {
                                assertEquals(firstIdem.get(), i);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            new RaidExchangeJournal(journalPath, silent()));
            assertEquals(1, okRestart.recoverPendingOnEnable());
            assertNull(h.storage[0], "settled-after-unknown must not return items");
            assertTrue(new RaidExchangeJournal(journalPath, silent()).listEntries().isEmpty());
            String formatted =
                    NumberFormat.getIntegerInstance(Locale.US).format(expectedMinor / expectedUnit);
            assertTrue(
                    h.messages.stream().anyMatch(m -> m.contains("+¥" + formatted)),
                    "OK replay message must use the snapshotted minorPerCoin");
        }
    }

    @Test
    void replayUsesStoredUnitAndAmountNotCurrentConfig(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            // Pre-existing unresolved exchange recorded under the old unit (1 minor/coin).
            ItemStack art = extractedArtifact(3, 13L, "run-wal-legacy-unit");
            long expectedMinor = RaidArtifactItems.appraiseExtractedUnitMinor(art);
            String idem = "raid:exchange:" + P1 + ":legacy-unit";
            String b64 = Base64.getEncoder().encodeToString(art.clone().serializeAsBytes());
            long now = System.currentTimeMillis();
            RaidExchangeJournal.Entry legacy =
                    new RaidExchangeJournal.Entry(
                            idem,
                            P1,
                            "fugu_coin",
                            1L,
                            expectedMinor,
                            art.getAmount(),
                            now,
                            now,
                            RaidExchangeJournal.Phase.OUTCOME_UNKNOWN,
                            "OUTCOME_UNKNOWN",
                            true,
                            "settlement-unknown",
                            List.of(new RaidExchangeJournal.StoredItem(b64, art.getAmount(), 0, false)));
            assertTrue(h.journal().upsert(legacy));

            RaidArtifactExchangeService restarted =
                    h.newService(
                            (u, c, m, i) -> {
                                assertEquals(idem, i, "replay must reuse the stored operation id");
                                assertEquals(expectedMinor, m, "replay must not reprice the stored amount");
                                assertEquals("fugu_coin", c, "replay must use the stored currency");
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            freshJournal(journalPath));
            assertEquals(1, restarted.recoverPendingOnEnable());
            assertTrue(freshJournal(journalPath).listEntries().isEmpty());
            String formatted =
                    NumberFormat.getIntegerInstance(Locale.US).format(expectedMinor);
            assertTrue(
                    h.messages.stream().anyMatch(m -> m.contains("+¥" + formatted)),
                    "legacy unit 1 must be honored for the stored entry (coins == totalMinor)");
        }
    }

    @Test
    void intentOnlyUnknownIsRetainedWithoutPayOrReturnThenResolveDeniedCancels(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            ItemStack art = extractedArtifact(2, 3L, "run-wal-intent");
            h.storage[0] = art;
            String idem = "raid:exchange:" + P1 + ":intent-only";
            assertTrue(h.journal().upsert(craftIntent(idem, art, 0, false)));

            AtomicReference<Integer> gatewayCalls = new AtomicReference<>(0);
            RaidArtifactExchangeService restarted =
                    h.newService(
                            (u, c, m, i) -> {
                                gatewayCalls.set(gatewayCalls.get() + 1);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            new RaidExchangeJournal(journalPath, silent()));
            assertEquals(1, restarted.recoverPendingOnEnable());
            assertEquals(0, gatewayCalls.get(), "unconfirmed removal must never be paid by guessing");
            assertNotNull(h.storage[0], "unconfirmed removal must never be returned by guessing");
            RaidExchangeJournal.Entry retained =
                    freshJournal(journalPath).find(idem).orElseThrow();
            assertEquals(RaidExchangeJournal.Phase.OUTCOME_UNKNOWN, retained.phase());
            assertFalse(retained.removalConfirmed());

            assertTrue(restarted.resolveUnknownRemoval(idem, false));
            assertEquals(0, gatewayCalls.get());
            assertTrue(freshJournal(journalPath).find(idem).isEmpty());
            assertNotNull(h.storage[0], "denied removal means the player still holds the item once");
        }
    }

    @Test
    void intentOnlyUnknownResolveConfirmedReplaysSameIdem(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            ItemStack art = extractedArtifact(2, 4L, "run-wal-intent-confirmed");
            long expectedMinor = RaidArtifactItems.appraiseExtractedUnitMinor(art);
            String idem = "raid:exchange:" + P1 + ":intent-confirmed";
            // Simulate: crash after INTENT; storage slot is empty (authoritative check by caller).
            assertTrue(h.journal().upsert(craftIntent(idem, art, 0, false)));

            AtomicReference<String> seenIdem = new AtomicReference<>();
            RaidArtifactExchangeService service =
                    h.newService(
                            (u, c, m, i) -> {
                                seenIdem.set(i);
                                assertEquals(expectedMinor, m);
                                assertEquals("fugu_coin", c);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            new RaidExchangeJournal(journalPath, silent()));
            assertEquals(1, service.recoverPendingOnEnable());
            assertNull(seenIdem.get(), "recover must retain intent-only entries without paying");

            assertTrue(service.resolveUnknownRemoval(idem, true));
            assertEquals(idem, seenIdem.get());
            assertTrue(freshJournal(journalPath).find(idem).isEmpty());
        }
    }

    @Test
    void partialRemovalHoldsUnknownWithoutDispatchThenResolveConfirmedPays(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            ItemStack first = extractedArtifact(2, 5L, "run-wal-partial-a");
            ItemStack second = extractedArtifact(2, 6L, "run-wal-partial-b");
            long expectedMinor =
                    RaidArtifactItems.appraiseExtractedUnitMinor(first)
                            + RaidArtifactItems.appraiseExtractedUnitMinor(second);
            h.storage[0] = first;
            h.storage[1] = second;
            h.failSetItemIndex = 1;

            AtomicReference<Integer> gatewayCalls = new AtomicReference<>(0);
            AtomicReference<String> seenIdem = new AtomicReference<>();
            RaidArtifactExchangeService exchange =
                    h.newService(
                            (u, c, m, i) -> {
                                gatewayCalls.set(gatewayCalls.get() + 1);
                                seenIdem.set(i);
                                assertEquals(expectedMinor, m);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            h.journal());
            exchange.exchangeAllExtracted(h.player());

            assertNull(h.storage[0], "first slot was removed before the failure");
            assertNotNull(h.storage[1], "second slot removal threw, so it stays with the player");
            assertEquals(0, gatewayCalls.get(), "partial removal must not dispatch payment");
            assertEquals(1, h.journal().listEntries().size());
            RaidExchangeJournal.Entry retained = h.journal().listEntries().get(0);
            assertEquals(RaidExchangeJournal.Phase.OUTCOME_UNKNOWN, retained.phase());
            assertFalse(retained.removalConfirmed());
            assertEquals(expectedMinor, retained.totalMinor());

            // Authoritative resolution: operator verifies/removes the remaining slot, then confirms.
            h.storage[1] = null;
            h.failSetItemIndex = -1;
            assertTrue(exchange.resolveUnknownRemoval(retained.idem(), true));
            assertEquals(1, gatewayCalls.get());
            assertEquals(retained.idem(), seenIdem.get());
            assertTrue(h.journal().listEntries().isEmpty());
        }
    }

    @Test
    void journalSaveFailureBeforeRemovalAbortsWithoutConsuming(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            ItemStack art = extractedArtifact(3, 7L, "run-wal-savefail");
            h.storage[0] = art;
            FailOps ops = new FailOps();
            ops.failWrite = true;
            RaidExchangeJournal journal = new RaidExchangeJournal(journalPath, silent(), ops);
            AtomicReference<Integer> gatewayCalls = new AtomicReference<>(0);
            RaidArtifactExchangeService exchange =
                    h.newService(
                            (u, c, m, i) -> {
                                gatewayCalls.set(gatewayCalls.get() + 1);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            journal);

            exchange.exchangeAllExtracted(h.player());

            assertNotNull(h.storage[0], "no WAL record => no removal");
            assertEquals(0, gatewayCalls.get());
            assertFalse(Files.exists(journalPath));
            assertTrue(h.messages.stream().anyMatch(m -> m.contains("記録保存に失敗")));
        }
    }

    @Test
    void removalConfirmedSaveFailureSkipsDispatchAndRestartSeesIntentUnknown(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            ItemStack art = extractedArtifact(3, 8L, "run-wal-removedfail");
            long expectedMinor = RaidArtifactItems.appraiseExtractedUnitMinor(art);
            h.storage[0] = art;
            FailOps ops = new FailOps();
            ops.failOnWriteNumber = 2; // write #1 = INTENT (ok), write #2 = REMOVED (fails)
            RaidExchangeJournal journal = new RaidExchangeJournal(journalPath, silent(), ops);
            AtomicReference<Integer> gatewayCalls = new AtomicReference<>(0);
            RaidArtifactExchangeService exchange =
                    h.newService(
                            (u, c, m, i) -> {
                                gatewayCalls.set(gatewayCalls.get() + 1);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            journal);
            exchange.exchangeAllExtracted(h.player());

            assertNull(h.storage[0], "slots were removed after INTENT was persisted");
            assertEquals(0, gatewayCalls.get(), "unpersisted removal confirmation must not dispatch");
            RaidExchangeJournal.Entry onDisk =
                    new RaidExchangeJournal(journalPath, silent()).listEntries().get(0);
            assertEquals(RaidExchangeJournal.Phase.INTENT, onDisk.phase());

            AtomicReference<String> seenIdem = new AtomicReference<>();
            RaidArtifactExchangeService restarted =
                    h.newService(
                            (u, c, m, i) -> {
                                gatewayCalls.set(gatewayCalls.get() + 1);
                                seenIdem.set(i);
                                assertEquals(expectedMinor, m);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            new RaidExchangeJournal(journalPath, silent()));
            assertEquals(1, restarted.recoverPendingOnEnable());
            assertEquals(0, gatewayCalls.get(), "restart must retain INTENT as unknown, not pay");
            assertEquals(
                    RaidExchangeJournal.Phase.OUTCOME_UNKNOWN,
                    h.journal().find(onDisk.idem()).isPresent()
                            ? new RaidExchangeJournal(journalPath, silent())
                                    .find(onDisk.idem())
                                    .orElseThrow()
                                    .phase()
                            : null);

            assertTrue(restarted.resolveUnknownRemoval(onDisk.idem(), true));
            assertEquals(onDisk.idem(), seenIdem.get());
            assertEquals(1, gatewayCalls.get());
            assertTrue(new RaidExchangeJournal(journalPath, silent()).listEntries().isEmpty());
        }
    }

    @Test
    void explicitRejectedOffThreadWhileDisabledReturnsViaRecoveryFileWithoutLoss(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        List<String> mailKeys = new ArrayList<>();
        RaidMailboxFallback.MailGateway mailGateway =
                (p, k, b, c) -> {
                    mailKeys.add(k);
                    return RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
                };
        try (Harness h = new Harness(journalPath, recoveryPath, mailGateway)) {
            ItemStack art = extractedArtifact(2, 9L, "run-wal-offthread");
            h.storage[0] = art;
            CompletableFuture<RaidArtifactExchangeService.RewardOutcome> pending =
                    new CompletableFuture<>();
            AtomicReference<String> seenIdem = new AtomicReference<>();
            AtomicBoolean callbackInvoked = new AtomicBoolean(false);
            RaidArtifactExchangeService exchange =
                    h.newService(
                            (u, c, m, i) -> {
                                seenIdem.set(i);
                                return pending;
                            },
                            h.journal());
            exchange.exchangeAllExtracted(h.player(), () -> callbackInvoked.set(true));
            assertTrue(exchange.isInFlight(P1));

            h.primary.set(false);
            pending.complete(RaidArtifactExchangeService.RewardOutcome.EXPLICIT_REJECTED);

            assertFalse(exchange.isInFlight(P1));
            assertFalse(callbackInvoked.get(), "disabled off-thread completion must not fire callbacks");
            assertFalse(
                    h.onlineCheckedOffThread.get(),
                    "file-only return must not call Player.isOnline() off-thread");
            assertNull(h.storage[0], "file-only return must not touch the inventory");
            assertEquals(List.of(seenIdem.get() + "-ret-0"), mailKeys);

            RaidRecoveryStore checkStore = new RaidRecoveryStore(recoveryPath, silent());
            var recovered = checkStore.load();
            assertTrue(recovered.containsKey(P1) && recovered.get(P1).items().size() == 1);
            assertEquals(seenIdem.get() + "-ret-0", recovered.get(P1).items().get(0).idempotencyKey());
            assertFalse(recovered.get(P1).items().get(0).outcomeUnknown());
            assertTrue(h.journal().listEntries().isEmpty(), "recovery handoff finishes the journal entry");

            // Restart: nothing to replay, no duplicate mail or payment.
            h.primary.set(true);
            AtomicReference<Integer> gatewayCalls = new AtomicReference<>(0);
            RaidArtifactExchangeService restarted =
                    h.newService(
                            (u, c, m, i) -> {
                                gatewayCalls.set(gatewayCalls.get() + 1);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            new RaidExchangeJournal(journalPath, silent()));
            assertEquals(0, restarted.recoverPendingOnEnable());
            assertEquals(0, gatewayCalls.get());
            assertEquals(1, mailKeys.size(), "restart must not re-deliver the returned item");
            assertEquals(
                    1,
                    new RaidRecoveryStore(recoveryPath, silent()).load().get(P1).items().size());
        }
    }

    @Test
    void offhandOnlyExchangeConsumesOffhandAndClearsJournal(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            h.offHand.set(extractedArtifact(4, 11L, "run-wal-offhand"));
            RaidArtifactExchangeService exchange =
                    h.newService(
                            (u, c, m, i) ->
                                    CompletableFuture.completedFuture(
                                            RaidArtifactExchangeService.RewardOutcome.OK),
                            h.journal());
            exchange.exchangeAllExtracted(h.player());
            assertNull(h.offHand.get());
            assertTrue(h.journal().listEntries().isEmpty());
        }
    }

    @Test
    void reconcileForPlayerReplaysUnknownWithSameIdem(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            ItemStack art = extractedArtifact(2, 12L, "run-wal-login");
            h.storage[0] = art;
            AtomicReference<String> firstIdem = new AtomicReference<>();
            RaidArtifactExchangeService exchange =
                    h.newService(
                            (u, c, m, i) -> {
                                firstIdem.set(i);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OUTCOME_UNKNOWN);
                            },
                            h.journal());
            exchange.exchangeAllExtracted(h.player());
            assertTrue(h.journal().find(firstIdem.get()).isPresent());

            RaidArtifactExchangeService loginService =
                    h.newService(
                            (u, c, m, i) -> {
                                assertEquals(firstIdem.get(), i);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            new RaidExchangeJournal(journalPath, silent()));
            assertEquals(1, loginService.reconcilePendingForPlayer(h.player()));
            assertTrue(freshJournal(journalPath).listEntries().isEmpty());
            assertNull(h.storage[0]);
        }
    }

    @Test
    void currencyGateClosedRejectsExchangeWithoutTouchingItemsOrJournal(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            ItemStack art = extractedArtifact(3, 21L, "run-wal-gate-closed");
            ItemStack offhandArt = extractedArtifact(2, 22L, "run-wal-gate-closed-off");
            h.storage[0] = art;
            h.offHand.set(offhandArt);
            // probe <= 0 => Core unit UNVERIFIABLE => canStartNewRaidCurrencyTransaction() == false.
            bindBillingWithProbe(h, -1L);
            assertFalse(
                    h.runService.canStartNewRaidCurrencyTransaction(),
                    "precondition: currency gate must be closed");

            AtomicReference<Integer> gatewayCalls = new AtomicReference<>(0);
            AtomicBoolean callbackInvoked = new AtomicBoolean(false);
            RaidArtifactExchangeService exchange =
                    h.newService(
                            (u, c, m, i) -> {
                                gatewayCalls.set(gatewayCalls.get() + 1);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            h.journal());
            exchange.exchangeAllExtracted(h.player(), () -> callbackInvoked.set(true));

            assertEquals(0, gatewayCalls.get(), "closed gate must not start any payment");
            assertTrue(callbackInvoked.get(), "gate rejection must still run the completion callback");
            assertFalse(exchange.isInFlight(P1));
            assertTrue(
                    h.storage[0] == art,
                    "closed gate must not remove (or replace) the stored artifact");
            assertTrue(h.offHand.get() == offhandArt, "closed gate must not touch the offhand");
            assertFalse(Files.exists(journalPath), "closed gate must not write any journal entry");
            assertTrue(freshJournal(journalPath).listEntries().isEmpty());
            assertTrue(
                    h.messages.stream().anyMatch(m -> m.contains("通貨単位")),
                    "closed gate must notify the player in Japanese, messages=" + h.messages);
        }
    }

    @Test
    void currencyGateOpenAllowsNormalExchange(@TempDir Path tempDir) {
        Path journalPath = tempDir.resolve("exchange-journal.yml");
        Path recoveryPath = tempDir.resolve("pending-recoveries.yml");
        try (Harness h = new Harness(journalPath, recoveryPath, mailboxUnavailable())) {
            ItemStack art = extractedArtifact(3, 23L, "run-wal-gate-open");
            long expectedMinor = RaidArtifactItems.appraiseExtractedUnitMinor(art);
            h.storage[0] = art;
            // probe == raid minorPerCoin (canonical 100) => MATCH => gate open.
            bindBillingWithProbe(h, Math.max(1L, h.config.minorPerCoin()));
            assertTrue(
                    h.runService.canStartNewRaidCurrencyTransaction(),
                    "precondition: currency gate must be open");

            AtomicReference<Integer> gatewayCalls = new AtomicReference<>(0);
            RaidArtifactExchangeService exchange =
                    h.newService(
                            (u, c, m, i) -> {
                                gatewayCalls.set(gatewayCalls.get() + 1);
                                assertEquals(expectedMinor, m);
                                assertEquals("fugu_coin", c);
                                return CompletableFuture.completedFuture(
                                        RaidArtifactExchangeService.RewardOutcome.OK);
                            },
                            h.journal());
            exchange.exchangeAllExtracted(h.player());

            assertEquals(1, gatewayCalls.get());
            assertNull(h.storage[0], "open gate must allow the normal exchange to consume the artifact");
            assertTrue(freshJournal(journalPath).listEntries().isEmpty());
            assertTrue(h.messages.stream().anyMatch(m -> m.contains("ふぐコイン")));
        }
    }

    // ---------------------------------------------------------------- helpers

    private static java.util.logging.Logger silent() {
        return RaidLootTagVanillaTest.PaperRuntime.silentLogger();
    }

    /** Fresh journal instance over the same file (simulates re-reading after a restart). */
    private static RaidExchangeJournal freshJournal(Path path) {
        return new RaidExchangeJournal(path, silent());
    }

    private static RaidMailboxFallback.MailGateway mailboxUnavailable() {
        return (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
    }

    private static ItemStack extractedArtifact(int tier, long seed, String runId) {
        var roll = RaidArtifactCatalog.rollArtifact(tier, new SplittableRandom(seed));
        ItemStack stack = RaidArtifactItems.createArtifact(roll, runId);
        RaidLootTag.clearToVanilla(stack);
        return stack;
    }

    private static RaidExchangeJournal.Entry craftIntent(
            String idem, ItemStack art, int slot, boolean offHand) {
        String b64 = Base64.getEncoder().encodeToString(art.clone().serializeAsBytes());
        long now = System.currentTimeMillis();
        return new RaidExchangeJournal.Entry(
                idem,
                P1,
                "fugu_coin",
                100L,
                RaidArtifactItems.appraiseExtractedUnitMinor(art),
                art.getAmount(),
                now,
                now,
                RaidExchangeJournal.Phase.INTENT,
                "",
                false,
                "prepared",
                List.of(
                        new RaidExchangeJournal.StoredItem(
                                b64, art.getAmount(), slot, offHand)));
    }

    /** Binds a billing service whose Core-unit probe returns {@code probe} to the harness run service. */
    private static void bindBillingWithProbe(Harness h, long probe) {
        RaidEntryBillingService billing =
                new RaidEntryBillingService(
                        h.config, null, silent(), new StubProbeGateway(probe), System::currentTimeMillis);
        h.runService.bindEntryBillingService(billing);
    }

    /** Minimal billing gateway stub: only the currency-unit probe varies per test. */
    static final class StubProbeGateway implements RaidEntryBillingService.BillingGateway {
        private final AtomicLong probe;

        StubProbeGateway(long probe) {
            this.probe = new AtomicLong(probe);
        }

        @Override
        public boolean isEconomyActive() {
            return true;
        }

        @Override
        public CompletableFuture<Long> getBalanceMinorAsync(UUID playerId, String currencyId) {
            return CompletableFuture.completedFuture(0L);
        }

        @Override
        public CompletableFuture<RaidEntryBillingService.PostingOutcome> postSinkChargeAsync(
                UUID playerId, String currencyId, long minorCost, String idempotencyKey, String reason) {
            return CompletableFuture.completedFuture(RaidEntryBillingService.PostingOutcome.COMMITTED);
        }

        @Override
        public CompletableFuture<RaidEntryBillingService.PostingOutcome> postSourceRefundAsync(
                UUID playerId, String currencyId, long minorAmount, String idempotencyKey, String reason) {
            return CompletableFuture.completedFuture(RaidEntryBillingService.PostingOutcome.COMMITTED);
        }

        @Override
        public long probeMinorPerCoin() {
            return probe.get();
        }
    }

    /** Fault-injectable journal file ops (mirrors the RecoveryStore test pattern). */
    static final class FailOps implements RaidExchangeJournal.FileOps {
        boolean failWrite;
        boolean failMove;
        boolean failDelete;
        int failOnWriteNumber = -1;
        int writeCount;

        @Override
        public void write(Path path, String content) throws IOException {
            writeCount++;
            if (failWrite || writeCount == failOnWriteNumber) {
                throw new IOException("injected write failure #" + writeCount);
            }
            Files.writeString(path, content, StandardCharsets.UTF_8);
        }

        @Override
        public void moveAtomicOrReplace(Path source, Path target) throws IOException {
            if (failMove) {
                throw new IOException("injected move failure");
            }
            try {
                Files.move(
                        source,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }

        @Override
        public boolean deleteIfExists(Path path) throws IOException {
            if (failDelete) {
                throw new IOException("injected delete failure");
            }
            return Files.deleteIfExists(path);
        }

        @Override
        public boolean exists(Path path) {
            return Files.exists(path);
        }

        @Override
        public String readString(Path path) throws IOException {
            return Files.readString(path, StandardCharsets.UTF_8);
        }

        @Override
        public void createDirectories(Path dir) throws IOException {
            Files.createDirectories(dir);
        }
    }

    /** Minimal Paper/Bukkit proxy harness mirroring RaidArtifactCatalogTest's exchange setup. */
    static final class Harness implements AutoCloseable {
        final AtomicBoolean primary = new AtomicBoolean(true);
        final AtomicBoolean online = new AtomicBoolean(true);
        final AtomicBoolean onlineCheckedOffThread = new AtomicBoolean(false);
        final AtomicReference<Player> playerRef = new AtomicReference<>();
        final List<String> messages = new ArrayList<>();
        final ItemStack[] storage = new ItemStack[36];
        final AtomicReference<ItemStack> offHand = new AtomicReference<>();
        volatile int failSetItemIndex = -1;
        volatile Consumer<Integer> onSetItem;

        final YamlConfiguration configYaml = new YamlConfiguration();
        final JavaPlugin plugin;
        final RaidConfig config;
        final RaidWorldService worldService;
        final RaidRunService runService;
        final RaidMailboxFallback mailbox;
        final Player player;
        final PlayerInventory inventory;
        final World world;
        final Path journalPath;
        final Path recoveryPath;
        private final RaidExchangeJournal journal;
        private final Server previousServer;

        Harness(Path journalPath, Path recoveryPath, RaidMailboxFallback.MailGateway mailGateway) {
            this.journalPath = journalPath;
            this.recoveryPath = recoveryPath;
            this.world =
                    BukkitServerTestSupport.proxy(
                            World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
            this.inventory =
                    BukkitServerTestSupport.proxy(
                            PlayerInventory.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getStorageContents" -> storage.clone();
                                        case "getItemInOffHand" -> offHand.get();
                                        case "setItemInOffHand" -> {
                                            offHand.set((ItemStack) a[0]);
                                            yield null;
                                        }
                                        case "setItem" -> {
                                            int idx = (Integer) a[0];
                                            if (onSetItem != null) {
                                                onSetItem.accept(idx);
                                            }
                                            if (idx == failSetItemIndex) {
                                                throw new RuntimeException("injected setItem failure");
                                            }
                                            storage[idx] = (ItemStack) a[1];
                                            yield null;
                                        }
                                        case "addItem" -> {
                                            ItemStack[] items = (ItemStack[]) a[0];
                                            Map<Integer, ItemStack> overflow = new HashMap<>();
                                            for (int k = 0; k < items.length; k++) {
                                                ItemStack item = items[k];
                                                boolean placed = false;
                                                for (int i = 0; i < storage.length; i++) {
                                                    if (storage[i] == null) {
                                                        storage[i] = item;
                                                        placed = true;
                                                        break;
                                                    }
                                                }
                                                if (!placed) {
                                                    overflow.put(k, item);
                                                }
                                            }
                                            yield overflow;
                                        }
                                        default -> null;
                                    });
            this.player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> P1;
                                        case "getName" -> "seller";
                                        case "isOnline" -> {
                                            if (!primary.get()) {
                                                onlineCheckedOffThread.set(true);
                                            }
                                            yield online.get();
                                        }
                                        case "getWorld" -> world;
                                        case "getInventory" -> inventory;
                                        case "sendMessage" -> {
                                            messages.add(String.valueOf(a[0]));
                                            yield null;
                                        }
                                        default -> null;
                                    });
            this.playerRef.set(player);
            this.previousServer =
                    BukkitServerTestSupport.install(
                            RaidLootTagVanillaTest.PaperRuntime.serverWith(
                                    (m, a) ->
                                            switch (m.getName()) {
                                                case "isPrimaryThread" -> primary.get();
                                                case "getPlayer" -> playerRef.get();
                                                default -> null;
                                            }));
            this.plugin = TestPluginSupport.plugin(configYaml, silent());
            this.config = new RaidConfig(plugin);
            this.worldService =
                    new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
            this.mailbox = new RaidMailboxFallback(silent(), mailGateway);
            this.runService =
                    new RaidRunService(
                            plugin,
                            config,
                            worldService,
                            mailbox,
                            new RaidRecoveryStore(recoveryPath, silent()));
            this.journal = new RaidExchangeJournal(journalPath, silent());
        }

        Player player() {
            return player;
        }

        RaidExchangeJournal journal() {
            return journal;
        }

        RaidArtifactExchangeService newService(
                RaidArtifactExchangeService.ExchangeGateway gateway, RaidExchangeJournal journal) {
            return new RaidArtifactExchangeService(
                    plugin, config, worldService, runService, mailbox, gateway, journal);
        }

        @Override
        public void close() {
            try {
                worldService.shutdown();
            } finally {
                BukkitServerTestSupport.restore(previousServer);
            }
        }
    }
}
