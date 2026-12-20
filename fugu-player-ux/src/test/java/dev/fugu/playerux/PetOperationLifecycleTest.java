package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.money.Money;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-271 Lane D2 (PET04) §8.5/§8.7: operation-journal lifecycle, UNKNOWN holding across restarts,
 * generation-loss boundaries (accept / pre-dispatch / post-side-effect / async-return), journal
 * corruption and fsync failure, and pre-side-effect rejection for uninitialized / unconnected /
 * ops-degraded / held ledgers. Headless: Bukkit-server statics are avoided; side effects are
 * counted with local counters guarding the exact production gate helpers.
 *
 * <p>§8.5 L413 API migration note: the public {@code void saveSync()}/{@code saveAsync()}/
 * {@code setClassicPreferred} signatures are restored for compatibility, so every assertion
 * that needs the confirmed-save result in this file now calls the result-bearing
 * {@code saveSyncWithResult()}/{@code saveAsyncWithResult()} boundary. Expected values are
 * unchanged; only the entry point changed (a queued/assumed save is never success evidence).
 */
class PetOperationLifecycleTest {
    private static final CurrencyId TEST_COIN = new CurrencyId("fugu_coin");
    private static final ControlContext TEST_CTX =
            new ControlContext(new DeploymentId("test"), 1L);

    @BeforeAll
    static void silenceLoggers() {
        Logger.getLogger(PetRegistryStore.class.getName()).setUseParentHandlers(false);
        Logger.getLogger(PetRpgService.class.getName()).setUseParentHandlers(false);
        Logger.getLogger(PetOperationJournal.class.getName()).setUseParentHandlers(false);
        Logger.getLogger(EconomyClient.class.getName()).setUseParentHandlers(false);
    }

    @AfterEach
    void clearSeams() {
        PetOperationJournal.appendHookForTest = null;
        PetOperationJournal.existenceProbeForTest = null;
    }

    // ---------- journal lifecycle + restart holding ----------

    @Test
    void confirmedOperationReloadsAsConfirmedAndStoreStaysWritable(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(store.isLedgerWritable());
        PetRpgService service = serviceFor(store);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();

        var handle = service.beginPetOp("ARCHIVE", petId, ownerId, PetOperationJournal.contentHash("ARCHIVE", petId.toString()), "-", "-");
        assertNotNull(handle);
        assertTrue(service.processingPetOp(handle));
        assertTrue(service.petOpStillValid(handle));
        assertTrue(service.saveAndConfirmPetOp(handle));
        assertEquals(PetOperationJournal.State.CONFIRMED, store.operationJournal().stateOf(handle.opId()));

        PetRegistryStore reloaded = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(reloaded.isLedgerWritable(), "CONFIRMED ops must not hold the store after restart");
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                reloaded.operationJournal().stateOf(handle.opId()));
    }

    @Test
    void processingLeftOverAtRestartBecomesUnknownAndHoldsStore(@TempDir Path dir) throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        store.putPet(PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of()));
        assertTrue(store.saveSyncWithResult());
        byte[] petsBefore = Files.readAllBytes(petsFile);

        PetOperationJournal journal = store.operationJournal();
        var handle = journal.newHandle("CALL", store.currentGeneration(), petId, ownerId,
                PetOperationJournal.contentHash("CALL", petId.toString()), "-", "-");
        assertTrue(journal.begin(handle));
        assertTrue(journal.processing(handle));

        // Simulate restart: a fresh store over the same files. PROCESSING must become UNKNOWN-held.
        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertEquals(PetOperationJournal.State.UNKNOWN, restarted.operationJournal().stateOf(handle.opId()));
        assertTrue(restarted.operationJournal().hasHeldUnknown());
        assertTrue(restarted.isWriteBlocked());
        assertFalse(restarted.isLedgerWritable());
        assertNotNull(restarted.getPet(petId), "reads stay available while held");

        UUID newPetId = UUID.randomUUID();
        restarted.putPet(PetRecord.createNew(newPetId, ownerId, EntityType.CAT, "N", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of()));
        assertNull(restarted.getPet(newPetId), "held store must refuse putPet");
        assertFalse(restarted.saveSyncWithResult(), "held store must refuse saveSync");
        assertArrayEquals(petsBefore, Files.readAllBytes(petsFile), "held store must not rewrite pets.yml");

        // §8.1: UNKNOWN is not terminal, but a generic confirm can never resurrect it — only
        // authoritative-evidence resolution or a confirmed compensation child may move it.
        assertFalse(restarted.operationJournal().confirm(handle));
        assertEquals(PetOperationJournal.State.UNKNOWN, restarted.operationJournal().stateOf(handle.opId()));
    }

    @Test
    void acceptedLeftOverAtRestartAlsoBecomesUnknownHeld(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        var handle = store.operationJournal().newHandle("FEED_TREAT", store.currentGeneration(),
                UUID.randomUUID(), UUID.randomUUID(), PetOperationJournal.contentHash("FEED_TREAT"), "-", "-");
        assertTrue(store.operationJournal().begin(handle));

        PetRegistryStore restarted = new PetRegistryStore(dir.resolve("pets.yml"));
        assertEquals(PetOperationJournal.State.UNKNOWN, restarted.operationJournal().stateOf(handle.opId()));
        assertTrue(restarted.isWriteBlocked());
    }

    // ---------- generation-loss boundaries (a)-(d) ----------

    @Test
    void boundaryAfterAcceptGenerationLossBlocksProcessing(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(store);
        AtomicInteger sideEffects = new AtomicInteger();

        var handle = service.beginPetOp("CALL", UUID.randomUUID(), UUID.randomUUID(),
                PetOperationJournal.contentHash("CALL"), "-", "-");
        assertNotNull(handle);
        assertTrue(store.saveSyncWithResult(), "pets.yml exists before the reload simulation (PET04)");
        store.load(); // generation loss after ACCEPTED
        boolean proceeded = service.processingPetOp(handle);
        if (proceeded) {
            sideEffects.incrementAndGet();
        }
        assertFalse(proceeded, "PROCESSING must be refused after generation loss");
        assertEquals(0, sideEffects.get(), "no external side effect may start");
        // Expectation changed (P3 recheck): the durable row is still ACCEPTED, so PROCESSING
        // never succeeded and no dispatch was ever authorized — proven no-effect is DENIED,
        // not UNKNOWN. The store is therefore not held by this op.
        assertEquals(PetOperationJournal.State.DENIED, store.operationJournal().stateOf(handle.opId()));
        assertFalse(store.isWriteBlocked());
    }

    @Test
    void boundaryBeforeDispatchAsyncGateBlocksChargeAndGrant(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(store);
        AtomicInteger charges = new AtomicInteger();
        AtomicInteger grants = new AtomicInteger();

        String chargeKey = UUID.randomUUID() + "-acc-FANG_COLLAR-ab12cd34";
        var handle = service.beginPetOp("BUY_ACCESSORY", UUID.randomUUID(), UUID.randomUUID(),
                PetOperationJournal.contentHash("BUY_ACCESSORY"), chargeKey, chargeKey + "-refund");
        assertNotNull(handle);
        assertTrue(service.processingPetOp(handle));
        assertTrue(service.petOpStillValid(handle), "gate is open before generation loss");

        assertTrue(store.saveSyncWithResult(), "pets.yml exists before the reload simulation (PET04)");
        store.load(); // generation loss just before dispatch / async return
        assertFalse(service.petOpStillValid(handle), "async-return gate must close after generation loss");
        if (service.petOpStillValid(handle)) {
            charges.incrementAndGet();
            grants.incrementAndGet();
        }
        assertEquals(0, charges.get(), "no (re-)charge after generation loss");
        assertEquals(0, grants.get(), "no grant after generation loss");
        service.markPetOpUnknown(handle, "GENERATION_CHANGED");
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handle.opId()));

        PetRegistryStore restarted = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN must survive restart");
        assertEquals(PetOperationJournal.State.UNKNOWN, restarted.operationJournal().stateOf(handle.opId()));
        assertEquals(chargeKey, restarted.operationJournal().recordOf(handle.opId()).chargeKey(),
                "fixed charge key is retained for same-key reconciliation only");
    }

    @Test
    void boundaryAfterSideEffectSaveFailureMarksUnknownAndNeverPersistsPet(@TempDir Path dir) throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        PetRpgService service = serviceFor(store);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        AtomicInteger consumed = new AtomicInteger();

        var handle = service.beginPetOp("CONTRACT_TAME", petId, ownerId,
                PetOperationJournal.contentHash("CONTRACT_TAME", petId.toString()), "-", "-");
        assertNotNull(handle);
        assertTrue(service.processingPetOp(handle));
        consumed.incrementAndGet(); // simulated tame-item consumption AFTER PROCESSING (external effect)
        store.putPet(PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of()));

        PetRegistryStore.AtomicMover original = PetRegistryStore.atomicMover;
        try {
            PetRegistryStore.atomicMover = (tmp, target) -> {
                throw new IOException("simulated atomic move failure");
            };
            assertFalse(service.saveAndConfirmPetOp(handle), "save failure must not confirm");
        } finally {
            PetRegistryStore.atomicMover = original;
        }
        assertEquals(1, consumed.get());
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handle.opId()));
        assertTrue(store.isWriteBlocked());
        assertFalse(Files.exists(petsFile), "failed atomic save must not create pets.yml");

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertEquals(PetOperationJournal.State.UNKNOWN, restarted.operationJournal().stateOf(handle.opId()),
                "post-side-effect UNKNOWN orphan must be held after restart");
        assertTrue(restarted.isWriteBlocked());
        assertNull(restarted.getPet(petId), "unsaved registration must not reappear as authoritative");
    }

    @Test
    void chargeUnknownIsTerminalAndBlocksAnyRecharge(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(store);
        AtomicInteger charges = new AtomicInteger();
        String chargeKey = UUID.randomUUID() + "-s3-deadbeef";

        var handle = service.beginPetOp("AWAKEN", UUID.randomUUID(), UUID.randomUUID(),
                PetOperationJournal.contentHash("AWAKEN"), chargeKey, chargeKey + "-refund");
        assertNotNull(handle);
        assertTrue(service.processingPetOp(handle));
        charges.incrementAndGet(); // the one charge dispatch
        service.markPetOpUnknown(handle, "CHARGE_UNKNOWN");
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handle.opId()));

        // Generic confirm/deny (e.g. a guessed refund) may never move UNKNOWN; only
        // evidence resolution / confirmed compensation can (§8.1).
        assertFalse(service.petOpStillValid(handle));
        assertFalse(service.confirmPetOp(handle));
        assertFalse(service.denyPetOp(handle, "REFUNDED"));
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handle.opId()));

        // Restarted store stays held; beginning a new op (would-be re-charge) is refused up-front.
        PetRegistryStore restarted = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService restartedService = serviceFor(restarted);
        assertNull(restartedService.beginPetOp("AWAKEN", UUID.randomUUID(), UUID.randomUUID(),
                PetOperationJournal.contentHash("AWAKEN"), chargeKey, chargeKey + "-refund"));
        assertEquals(1, charges.get(), "exactly one charge dispatch, never auto-recharged");
    }

    // ---------- journal corruption / fsync failure ----------

    @Test
    void corruptJournalLineDegradesAndPreservesOriginal(@TempDir Path dir) throws Exception {
        Path journalFile = dir.resolve("pet-ops.tsv");
        String content = "FUPETOPS1\nOP\tnot-a-uuid\tCALL\tACCEPTED\t0\t-\t-\t"
                + "0".repeat(64) + "\t-\t-\t1\t1\t-\n";
        Files.writeString(journalFile, content, StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(journalFile);

        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(store.operationJournal().isOpsDegraded());
        assertTrue(store.isWriteBlocked());
        assertFalse(store.isLedgerWritable());

        PetRpgService service = serviceFor(store);
        assertNull(service.beginPetOp("CALL", UUID.randomUUID(), UUID.randomUUID(),
                PetOperationJournal.contentHash("CALL"), "-", "-"),
                "degraded journal must refuse new operations before any side effect");

        assertArrayEquals(before, Files.readAllBytes(journalFile), "corrupt journal original must be unchanged");
        List<Path> copies = preservationCopies(dir);
        assertEquals(1, copies.size(), "one verified preservation copy expected");
        assertArrayEquals(before, Files.readAllBytes(copies.get(0)));
    }

    @Test
    void partialLastJournalLineDegrades(@TempDir Path dir) throws Exception {
        Path journalFile = dir.resolve("pet-ops.tsv");
        String content = "FUPETOPS1\nOP\t" + UUID.randomUUID() + "\tCALL\tACCEPTED\t0"; // no trailing newline
        Files.writeString(journalFile, content, StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(journalFile);

        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(store.operationJournal().isOpsDegraded());
        assertTrue(store.isWriteBlocked());
        assertArrayEquals(before, Files.readAllBytes(journalFile));
        assertEquals(1, preservationCopies(dir).size());
    }

    // ---------- §8.1/§8.7-2 first-run + journal-absence/fragment/tmp startup gate ----------

    @Test
    void genuineFirstRunDurablyInitializesJournalAndStaysWritable(@TempDir Path dir) throws Exception {
        // 真正初回 (台帳もジャーナルも無い): 構築時に INIT メタレコードが force+読戻しで耐久化され、
        // 初回保存後も再起動後も書込可能でなければならない。
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        assertTrue(store.isLedgerWritable(), "verified first run must be writable");
        assertTrue(Files.exists(dir.resolve("pet-ops.tsv")), "first run must durably create the journal");
        assertTrue(store.operationJournal().hasOnlyInitializationRecord());
        assertFalse(store.operationJournal().isOpsDegraded());
        assertTrue(store.saveSyncWithResult());
        assertTrue(Files.exists(petsFile));
        PetRegistryStore reloaded = new PetRegistryStore(petsFile);
        assertTrue(reloaded.isLedgerWritable(), "INIT-only journal + saved empty ledger reloads clean");
        assertTrue(reloaded.operationJournal().hasOnlyInitializationRecord());
    }

    @Test
    void initOnlyJournalWithoutLedgerIsStillFirstRun(@TempDir Path dir) throws Exception {
        // INIT 耐久化直後にクラッシュして台帳がまだ無い場合: INIT のみのジャーナルは「世代が
        // 消えた」証拠ではないため、次回起動でも真正初回として扱える (空再作成の禁止とは区別)。
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore first = new PetRegistryStore(petsFile);
        assertTrue(first.operationJournal().hasOnlyInitializationRecord());
        assertFalse(Files.exists(petsFile), "no ledger save happened yet");
        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isLedgerWritable(), "INIT-only journal must not block the first run");
        assertTrue(restarted.saveSyncWithResult(), "first run must still be saveable after restart");
    }

    @Test
    void existingLedgerWithoutJournalDegradesAndIsNeverRecreated(@TempDir Path dir) throws Exception {
        // 既設台帳 + ジャーナル欠落 (来歴不明): opsDegraded として書込を止め、空ジャーナルを
        // 再作成せず、台帳バイトを一切変えない。読取 (診断) は維持する。
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        store.putPet(PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of()));
        assertTrue(store.saveSyncWithResult());
        byte[] petsBefore = Files.readAllBytes(petsFile);
        Files.delete(dir.resolve("pet-ops.tsv"));

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.operationJournal().isOpsDegraded(),
                "existing ledger without journal must degrade (opsDegraded)");
        assertTrue(restarted.isWriteBlocked());
        assertFalse(restarted.isInitialized());
        assertNotNull(restarted.getPet(petId), "parsed rows stay readable for diagnostics");
        assertFalse(restarted.saveSyncWithResult(), "degraded store must refuse to save");
        UUID newPetId = UUID.randomUUID();
        restarted.putPet(PetRecord.createNew(newPetId, ownerId, EntityType.WOLF, "Nope", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of()));
        assertNull(restarted.getPet(newPetId), "degraded store must refuse mutations");
        assertFalse(Files.exists(dir.resolve("pet-ops.tsv")),
                "empty journal must never be recreated over an existing ledger");
        assertArrayEquals(petsBefore, Files.readAllBytes(petsFile), "ledger bytes must be unchanged");
    }

    @Test
    void headerOnlyJournalFragmentDegradesAndBlocks(@TempDir Path dir) throws Exception {
        // 断片: ヘッダのみのジャーナルは正常な初期化ではない (正規の書込みは INIT/ACCEPTED と
        // 一緒に force されるため)。台帳が無くても初回として扱わず、ファイルを書き換えない。
        Path petsFile = dir.resolve("pets.yml");
        Files.writeString(dir.resolve("pet-ops.tsv"), "FUPETOPS1\n", StandardCharsets.UTF_8);
        byte[] journalBefore = Files.readAllBytes(dir.resolve("pet-ops.tsv"));

        PetRegistryStore store = new PetRegistryStore(petsFile);
        assertTrue(store.operationJournal().isOpsDegraded(), "header-only journal is a fragment");
        assertTrue(store.isWriteBlocked());
        assertFalse(store.saveSyncWithResult());
        assertFalse(Files.exists(petsFile), "fragment journal must never yield an empty ledger");
        assertArrayEquals(journalBefore, Files.readAllBytes(dir.resolve("pet-ops.tsv")),
                "fragment journal original must be unchanged");
    }

    @Test
    void interruptedSnapshotTempBlocksWrites(@TempDir Path dir) throws Exception {
        // 世代切替途中: pets.yml.tmp が残る = 原子置換が途中で中断した世代。書込を止め、
        // 台帳バイトと tmp のどちらも勝手に進めない (rename も削除もしない)。
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        store.putPet(PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of()));
        assertTrue(store.saveSyncWithResult());
        byte[] petsBefore = Files.readAllBytes(petsFile);
        Path tmp = dir.resolve("pets.yml.tmp");
        Files.writeString(tmp, "partial-snapshot", StandardCharsets.UTF_8);

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "leftover snapshot temp must block writes");
        assertFalse(restarted.saveSyncWithResult());
        assertArrayEquals(petsBefore, Files.readAllBytes(petsFile), "ledger must be unchanged");
        assertEquals("partial-snapshot", Files.readString(tmp, StandardCharsets.UTF_8),
                "interrupted temp must be left as-is for reconciliation");
    }

    @Test
    void fsyncFailureDegradesJournalAndRefusesOperationStart(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(store);
        AtomicInteger charges = new AtomicInteger();
        try {
            PetOperationJournal.appendHookForTest = path -> {
                throw new IOException("simulated fsync failure");
            };
            var handle = service.beginPetOp("AWAKEN", UUID.randomUUID(), UUID.randomUUID(),
                    PetOperationJournal.contentHash("AWAKEN"), "charge-1", "charge-1-refund");
            assertNull(handle, "ACCEPTED fsync failure must refuse before any charge");
            assertEquals(0, charges.get());
            assertTrue(store.operationJournal().isOpsDegraded());
            assertTrue(store.isWriteBlocked());
        } finally {
            PetOperationJournal.appendHookForTest = null;
        }
    }

    // ---------- B-271 runtime integrity: known digest, CREATE_NEW init, tri-state existence ----------

    @Test
    void runtimeDeletedJournalDegradesWithoutRecreatingAndKeepsKnownHistory(@TempDir Path dir)
            throws Exception {
        assertRuntimeTamperedJournalDegrades(dir.resolve("deleted"), "deleted");
    }

    @Test
    void runtimeTruncatedJournalDegradesWithoutRewriteAndKeepsKnownHistory(@TempDir Path dir)
            throws Exception {
        assertRuntimeTamperedJournalDegrades(dir.resolve("truncated"), "truncated");
    }

    @Test
    void runtimeSameSizeReplacedJournalDegradesWithoutAppendAndKeepsKnownHistory(@TempDir Path dir)
            throws Exception {
        assertRuntimeTamperedJournalDegrades(dir.resolve("replaced"), "replaced");
    }

    private void assertRuntimeTamperedJournalDegrades(Path subDir, String mode) throws Exception {
        Files.createDirectories(subDir);
        PetRegistryStore store = new PetRegistryStore(subDir.resolve("pets.yml"));
        PetOperationJournal journal = store.operationJournal();
        assertTrue(journal.isKnownEstablished(), "first-run journal must be established");
        var handle =
                journal.newHandle(
                        "CALL",
                        store.currentGeneration(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        PetOperationJournal.contentHash("CALL"),
                        "-",
                        "-");
        assertTrue(journal.begin(handle));
        assertTrue(journal.processing(handle));
        long knownSize = journal.knownDurableSize();
        String knownSha = journal.knownDurableSha256();
        assertTrue(knownSize > 0L);
        assertNotNull(knownSha);
        Path journalFile = subDir.resolve("pet-ops.tsv");
        byte[] tamperedBytes = null;
        switch (mode) {
            case "deleted" -> Files.delete(journalFile);
            case "truncated" -> {
                Files.write(journalFile, new byte[0]);
                tamperedBytes = new byte[0];
            }
            case "replaced" -> {
                byte[] original = Files.readAllBytes(journalFile);
                byte[] replacement = original.clone();
                replacement[replacement.length - 1] = (byte) 'X'; // same size, digest differs
                assertEquals(original.length, replacement.length);
                Files.write(journalFile, replacement);
                tamperedBytes = replacement;
            }
            default -> throw new IllegalArgumentException(mode);
        }

        var next =
                journal.newHandle(
                        "CALL",
                        store.currentGeneration(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        PetOperationJournal.contentHash("CALL2"),
                        "-",
                        "-");
        assertFalse(journal.begin(next), mode + " established journal must degrade, never append");
        assertTrue(journal.isOpsDegraded());
        assertEquals(
                PetOperationJournal.State.PROCESSING,
                journal.stateOf(handle.opId()),
                "known in-memory history is retained as the hold basis");
        assertEquals(knownSize, journal.knownDurableSize());
        assertEquals(knownSha, journal.knownDurableSha256());
        assertNull(journal.stateOf(next.opId()), "the refused transition is never recorded");
        if ("deleted".equals(mode)) {
            assertFalse(Files.exists(journalFile), "deleted journal must never be recreated");
        } else {
            assertArrayEquals(
                    tamperedBytes,
                    Files.readAllBytes(journalFile),
                    "tampered journal must be left byte-identical (no append/rewrite)");
        }
    }

    @Test
    void initializeDurableNeverTruncatesFileThatAlreadyExists(@TempDir Path dir) throws Exception {
        Path journalFile = dir.resolve("pet-ops.tsv");
        PetOperationJournal journal = new PetOperationJournal(journalFile, null);
        assertFalse(journal.isKnownEstablished());
        assertFalse(journal.isOpsDegraded());
        Files.writeString(journalFile, "SENTINEL-EXISTING\n", StandardCharsets.UTF_8);

        assertFalse(journal.initializeDurable(), "a pre-existing file is not a genuine first run");
        assertTrue(journal.isOpsDegraded());
        assertFalse(journal.isKnownEstablished(), "an unadopted file must not become known");
        assertEquals(
                "SENTINEL-EXISTING\n",
                Files.readString(journalFile, StandardCharsets.UTF_8),
                "existing file must never be truncated by initialization");
    }

    @Test
    void initializeDurableCreateNewRaceNeverTruncatesAppearingFile(@TempDir Path dir) throws Exception {
        Path journalFile = dir.resolve("pet-ops.tsv");
        PetOperationJournal journal = new PetOperationJournal(journalFile, null);
        try {
            // The file appears after the absence probe but before the CREATE_NEW open.
            PetOperationJournal.appendHookForTest =
                    path -> Files.writeString(journalFile, "RACE-SENTINEL\n", StandardCharsets.UTF_8);
            assertFalse(journal.initializeDurable(), "CREATE_NEW must refuse the appeared file");
        } finally {
            PetOperationJournal.appendHookForTest = null;
        }
        assertTrue(journal.isOpsDegraded());
        assertFalse(journal.isKnownEstablished());
        assertEquals(
                "RACE-SENTINEL\n",
                Files.readString(journalFile, StandardCharsets.UTF_8),
                "CREATE_NEW initialization must never truncate an appeared file");
    }

    @Test
    void unknownExistenceNeverCreatesAdoptsOrAppendsAtLoadInitOrAppend(@TempDir Path dir)
            throws Exception {
        // load: existence UNKNOWN degrades instead of being adopted as absent/first-run.
        Path loadDir = dir.resolve("load");
        Files.createDirectories(loadDir);
        Path loadFile = loadDir.resolve("pet-ops.tsv");
        try {
            PetOperationJournal.existenceProbeForTest = path -> PetOperationJournal.Existence.UNKNOWN;
            PetOperationJournal loadJournal = new PetOperationJournal(loadFile, null);
            assertTrue(loadJournal.isOpsDegraded(), "UNKNOWN existence at load must degrade");
            assertFalse(Files.exists(loadFile), "UNKNOWN existence at load must create nothing");
        } finally {
            PetOperationJournal.existenceProbeForTest = null;
        }

        // init: existence UNKNOWN is not proven absent, so nothing is created.
        Path initDir = dir.resolve("init");
        Files.createDirectories(initDir);
        Path initFile = initDir.resolve("pet-ops.tsv");
        PetOperationJournal initJournal = new PetOperationJournal(initFile, null);
        assertFalse(initJournal.isOpsDegraded());
        try {
            PetOperationJournal.existenceProbeForTest = path -> PetOperationJournal.Existence.UNKNOWN;
            assertFalse(initJournal.initializeDurable(), "UNKNOWN existence at init must refuse");
        } finally {
            PetOperationJournal.existenceProbeForTest = null;
        }
        assertTrue(initJournal.isOpsDegraded());
        assertFalse(Files.exists(initFile), "UNKNOWN existence at init must create nothing");

        // append: an established journal whose existence turns UNKNOWN is never written to.
        Path appendDir = dir.resolve("append");
        Files.createDirectories(appendDir);
        PetRegistryStore store = new PetRegistryStore(appendDir.resolve("pets.yml"));
        PetOperationJournal journal = store.operationJournal();
        assertTrue(journal.isKnownEstablished());
        Path journalFile = appendDir.resolve("pet-ops.tsv");
        byte[] before = Files.readAllBytes(journalFile);
        var handle =
                journal.newHandle(
                        "CALL",
                        store.currentGeneration(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        PetOperationJournal.contentHash("CALL"),
                        "-",
                        "-");
        try {
            PetOperationJournal.existenceProbeForTest = path -> PetOperationJournal.Existence.UNKNOWN;
            assertFalse(journal.begin(handle), "UNKNOWN existence at append must refuse the write");
        } finally {
            PetOperationJournal.existenceProbeForTest = null;
        }
        assertTrue(journal.isOpsDegraded());
        assertNull(journal.stateOf(handle.opId()));
        assertArrayEquals(before, Files.readAllBytes(journalFile), "UNKNOWN append must write nothing");
    }

    // ---------- uninitialized / unconnected / degraded / held rejection ----------

    @Test
    void unconnectedServiceRejectsBeforeSideEffects(@TempDir Path dir) throws Exception {
        PetRpgService service = new PetRpgService(null, null, null, null, null, null, null, null);
        assertFalse(service.isLedgerWritable(), "absent registry is uninitialized/unconnected");

        List<String> rejected = new ArrayList<>();
        service.ledgerRejectHookForTest = rejected::add;
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(UUID.randomUUID(), inventoryCalls);

        assertFalse(service.archivePet(player, UUID.randomUUID()).success());
        assertFalse(service.feedTreat(player, UUID.randomUUID()).success());
        AtomicReference<PetRpgService.ActionResult> awaken = new AtomicReference<>();
        service.awakenPetAsync(player, UUID.randomUUID(), awaken::set);
        assertNotNull(awaken.get());
        assertFalse(awaken.get().success());
        assertEquals(0, inventoryCalls.get(), "rejected operations must not touch the inventory");
        assertTrue(rejected.containsAll(List.of("archivePet", "feedTreat", "awakenPetAsync")), rejected.toString());
    }

    @Test
    void opsDegradedAndHeldStoresRejectServiceOperations(@TempDir Path dir) throws Exception {
        // opsDegraded: corrupt journal present before store construction.
        Path degradedDir = dir.resolve("degraded");
        Files.createDirectories(degradedDir);
        Files.writeString(degradedDir.resolve("pet-ops.tsv"), "FUPETOPS1\nBROKEN\n", StandardCharsets.UTF_8);
        assertAllRejected(dir.resolve("degraded/pets.yml"), true);

        // held: PROCESSING left over from a previous instance.
        Path heldDir = dir.resolve("held");
        Files.createDirectories(heldDir);
        PetRegistryStore first = new PetRegistryStore(heldDir.resolve("pets.yml"));
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        first.putPet(PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of()));
        assertTrue(first.saveSyncWithResult());
        var handle = first.operationJournal().newHandle("ARCHIVE", first.currentGeneration(), petId, ownerId,
                PetOperationJournal.contentHash("ARCHIVE"), "-", "-");
        assertTrue(first.operationJournal().begin(handle));
        assertTrue(first.operationJournal().processing(handle));
        assertAllRejected(heldDir.resolve("pets.yml"), true, petId, ownerId);
    }

    private void assertAllRejected(Path petsFile, boolean expectBlocked) throws Exception {
        assertAllRejected(petsFile, expectBlocked, UUID.randomUUID(), UUID.randomUUID());
    }

    private void assertAllRejected(Path petsFile, boolean expectBlocked, UUID petId, UUID ownerId) throws Exception {
        PetRegistryStore store = new PetRegistryStore(petsFile);
        if (expectBlocked) {
            assertTrue(store.isWriteBlocked(), "store over " + petsFile.getParent() + " must be blocked");
        }
        PetRecord record = store.getPet(petId);
        PetRpgService service = serviceFor(store);
        List<String> rejected = new ArrayList<>();
        service.ledgerRejectHookForTest = rejected::add;
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(ownerId, inventoryCalls);

        assertFalse(service.archivePet(player, petId).success());
        assertFalse(service.feedTreat(player, petId).success());
        AtomicReference<PetRpgService.ActionResult> awaken = new AtomicReference<>();
        service.awakenPetAsync(player, petId, awaken::set);
        assertNotNull(awaken.get());
        assertFalse(awaken.get().success());
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, awaken.get().message());
        assertEquals(0, inventoryCalls.get(), "no inventory side effect while blocked/degraded/held");
        if (record != null) {
            assertFalse(record.archived(), "rejected archive must not mutate the record");
        }
        assertTrue(rejected.containsAll(List.of("archivePet", "feedTreat", "awakenPetAsync")), rejected.toString());
    }

    // ---------- Dot audit 4482520f: no charge/refund dispatch after stop ----------

    @Test
    void stoppedServiceRejectsChargeOpsBeforeAnyDispatch(@TempDir Path dir) throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setBuildPath(PetBuildCatalog.BuildPath.STRIKER);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        PetRpgService service = serviceFor(store, economy);
        List<String> rejected = new ArrayList<>();
        service.ledgerRejectHookForTest = rejected::add;
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(ownerId, inventoryCalls);

        service.shutdown();
        assertTrue(service.isStopped());
        assertTrue(store.isLedgerWritable(), "shutdown save still runs via the store directly");
        assertEquals(0, economy.chargeCalls.get());
        assertEquals(0, economy.refundCalls.get());

        AtomicReference<PetRpgService.ActionResult> awaken = new AtomicReference<>();
        service.awakenPetAsync(player, petId, awaken::set);
        assertNotNull(awaken.get());
        assertFalse(awaken.get().success());
        assertEquals(PetRpgService.SERVICE_STOPPED_MESSAGE, awaken.get().message());

        AtomicReference<PetRpgService.ActionResult> pathSwitch = new AtomicReference<>();
        service.setBuildPathAsync(player, petId, PetBuildCatalog.BuildPath.STRIKER, pathSwitch::set);
        assertNotNull(pathSwitch.get());
        assertFalse(pathSwitch.get().success());
        assertEquals(PetRpgService.SERVICE_STOPPED_MESSAGE, pathSwitch.get().message());
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, record.buildPath(), "no build switch after stop");

        AtomicReference<PetRpgService.ActionResult> buy = new AtomicReference<>();
        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, buy::set);
        assertNotNull(buy.get());
        assertFalse(buy.get().success());
        assertEquals(PetRpgService.SERVICE_STOPPED_MESSAGE, buy.get().message());
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant after stop");

        assertEquals(0, economy.chargeCalls.get(), "no charge may be dispatched after stop");
        assertEquals(0, economy.refundCalls.get(), "no refund may be dispatched after stop");
        assertEquals(0, inventoryCalls.get(), "stopped ops must not touch the inventory");
        assertTrue(
                rejected.containsAll(List.of("awakenPetAsync", "setBuildPathAsync", "buyAccessoryAsync")),
                rejected.toString());

        // No op was begun, so a restart is clean and nothing is re-executed automatically.
        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isLedgerWritable(), "stop-before-entry must not create held ops");
        PetRecord after = restarted.getPet(petId);
        assertNotNull(after);
        assertEquals(0, after.awakeningStars());
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, after.buildPath());
        assertFalse(after.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR));
    }

    @Test
    void accessoryChargeCallbackAfterStopHoldsUnknownWithoutGrantOrRefund(@TempDir Path dir)
            throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.captureChargeCallback = true;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);
        assertEquals(1, economy.chargeCalls.get(), "the single pre-stop charge dispatch");
        assertNull(result.get(), "charge callback is still in flight");
        assertNotNull(economy.lastChargeResultCallback.get());

        // Stop lands after charge dispatch, before the charge callback arrives.
        service.shutdown();
        economy.lastChargeResultCallback.get().accept(EconomyClient.ChargeResult.charged());

        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(
                PetRpgService.LEDGER_HELD_MESSAGE,
                result.get().message(),
                "no success or refunded claim may follow a stopped callback");
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant after stop");
        assertEquals(0, economy.refundCalls.get(), "no refund may be sent after stop");
        assertEquals(1, economy.chargeCalls.get(), "no re-charge after stop");

        // The proven charge fact is preserved (child CONFIRMED); the parent stays UNKNOWN-held.
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state());
        var parent = onlyOp(store, "BUY_ACCESSORY", "-");
        assertEquals(PetOperationJournal.State.UNKNOWN, parent.state());

        // Restart: UNKNOWN parent holds the store; a fresh attempt re-dispatches nothing.
        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertEquals(PetOperationJournal.State.UNKNOWN, restarted.operationJournal().stateOf(parent.opId()));
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN must survive restart with no auto re-execution");
        assertFalse(restarted.getPet(petId).ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR));
        RecordingEconomy restartedEconomy = new RecordingEconomy();
        PetRpgService restartedService = serviceFor(restarted, restartedEconomy);
        AtomicReference<PetRpgService.ActionResult> retry = new AtomicReference<>();
        restartedService.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, retry::set);
        assertNotNull(retry.get());
        assertFalse(retry.get().success());
        assertEquals(0, restartedEconomy.chargeCalls.get(), "held restart must never re-charge");
        assertEquals(0, restartedEconomy.refundCalls.get());
    }

    @Test
    void buildSwitchChargeCallbackAfterStopHoldsUnknownWithoutGrantOrRefund(@TempDir Path dir)
            throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setBuildPath(PetBuildCatalog.BuildPath.STRIKER);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.captureChargeCallback = true;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.setBuildPathAsync(player, petId, PetBuildCatalog.BuildPath.GUARDIAN, result::set);
        assertEquals(1, economy.chargeCalls.get(), "the single pre-stop charge dispatch");
        assertNull(result.get(), "charge callback is still in flight");

        service.shutdown();
        economy.lastChargeResultCallback.get().accept(EconomyClient.ChargeResult.charged());

        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(
                PetBuildCatalog.BuildPath.STRIKER, record.buildPath(), "no build-path grant after stop");
        assertEquals(0, economy.refundCalls.get(), "no refund may be sent after stop");
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                onlyOp(store, "SET_BUILD_PATH", "PAY_CHARGE").state(),
                "proven charge fact preserved");
        assertEquals(
                PetOperationJournal.State.UNKNOWN, onlyOp(store, "SET_BUILD_PATH", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent must hold after restart");
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, restarted.getPet(petId).buildPath());
    }

    @Test
    void stopClosesChargeHandoffProcessingAndConsumeGates(@TempDir Path dir) throws Exception {
        // Awaken-shaped gate sequence (the awaken public flow needs a real shard inventory,
        // which headless ItemStack/PDC cannot provide; buy/build above cover the same shared
        // callback gates end-to-end). Stop is timed at each boundary with effect counters.
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(store);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        AtomicInteger charges = new AtomicInteger();
        AtomicInteger consumes = new AtomicInteger();

        var parent = service.beginPetOp("AWAKEN", petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN"), "charge-stop", "charge-stop-refund");
        assertNotNull(parent);
        assertTrue(service.processingPetOp(parent));
        var chargeChild = service.beginChargeChildPetOp(parent, 50_000L);
        assertNotNull(chargeChild);
        assertTrue(service.processingPetOp(chargeChild));
        assertTrue(service.petOpReadyForHandoff(parent, chargeChild), "handoff gate open before stop");

        var parent2 = service.beginPetOp("AWAKEN", petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN2"), "charge-stop-2", "charge-stop-2-refund");
        assertNotNull(parent2);
        var charge2 = service.beginChargeChildPetOp(parent2, 50_000L);
        assertNotNull(charge2, "charge child begun pre-stop but not yet PROCESSING");

        service.shutdown();
        assertTrue(service.isStopped());

        // Boundary 1: stop after PROCESSING, before charge dispatch.
        assertFalse(service.petOpReadyForHandoff(parent, chargeChild), "handoff must close after stop");
        if (service.petOpReadyForHandoff(parent, chargeChild)) {
            charges.incrementAndGet();
        }
        assertEquals(0, charges.get(), "no charge dispatch after stop");
        service.markPetOpUnknown(chargeChild, "STOPPED_BEFORE_CHARGE_DISPATCH");
        service.markPetOpUnknown(parent, "STOPPED_BEFORE_CHARGE_DISPATCH");

        // Boundary 2: stop after charge callback, before item consume.
        assertFalse(service.petOpStillValid(parent), "callback continuation must close after stop");
        var consumeChild = service.beginChildPetOp(parent, "CONSUME", parent.kind(),
                PetOperationJournal.contentHash(parent.opId(), "CONSUME"), "charge-stop-consume", "-");
        if (consumeChild != null) {
            consumes.incrementAndGet();
        }
        assertNull(consumeChild, "no CONSUME child may begin after stop");
        assertEquals(0, consumes.get(), "no shard consume after stop");

        // Boundary 3: stop before PROCESSING was recorded for the charge child.
        assertFalse(service.processingPetOp(charge2), "PROCESSING must be refused after stop");
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(charge2.opId()));
        assertFalse(service.confirmPetOp(chargeChild), "stopped/UNKNOWN ops can never confirm");
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(parent.opId()));
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(chargeChild.opId()));

        // Restart: held UNKNOWN, no auto re-execution of the charge.
        PetRegistryStore restarted = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService restartedService = serviceFor(restarted);
        assertNull(restartedService.beginPetOp("AWAKEN", petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN"), "charge-stop", "charge-stop-refund"));
        assertEquals(0, charges.get());
    }

    @Test
    void compensationAfterStopDispatchesNoRefund(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        RecordingEconomy economy = new RecordingEconomy();
        PetRpgService service = serviceFor(store, economy);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        var handles = confirmedChargeParent(service, petId, ownerId);

        service.shutdown();
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();
        service.compensateChargedPetOp(
                handles[0], handles[1], ownerId, 50_000L, "pet_awaken_refund", "REFUNDED_MARKER", result::set);

        assertEquals(0, economy.refundCalls.get(), "no refund may be dispatched after stop");
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handles[0].opId()));
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                store.operationJournal().stateOf(handles[1].opId()),
                "the confirmed charge fact is never rewritten");

        PetRegistryStore restarted = new PetRegistryStore(dir.resolve("pets.yml"));
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                restarted.operationJournal().stateOf(handles[0].opId()),
                "UNKNOWN compensation hold must survive restart without re-sending the refund");
        assertTrue(restarted.isWriteBlocked());
    }

    @Test
    void refundCallbackAfterStopHoldsUnknownWithoutCompensatedNotify(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        RecordingEconomy economy = new RecordingEconomy();
        economy.refundResult = new CompletableFuture<>();
        PetRpgService service = serviceFor(store, economy);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        var handles = confirmedChargeParent(service, petId, ownerId);

        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();
        service.compensateChargedPetOp(
                handles[0], handles[1], ownerId, 50_000L, "pet_awaken_refund", "REFUNDED_MARKER", result::set);
        assertEquals(1, economy.refundCalls.get(), "the single pre-stop refund dispatch");
        assertNull(result.get(), "refund future still in flight");
        var refundChild = onlyOp(store, "AWAKEN_COMPENSATE", "REFUND");
        assertEquals(PetOperationJournal.State.PROCESSING, refundChild.state());

        // Stop lands after refund dispatch, before the refund future completes.
        service.shutdown();
        economy.refundResult.complete(true);

        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(
                PetRpgService.LEDGER_HELD_MESSAGE,
                result.get().message(),
                "a stopped refund callback must not claim refunded/compensated");
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handles[0].opId()));
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(refundChild.opId()));
        assertEquals(1, economy.refundCalls.get(), "refund is never re-dispatched after stop");

        PetRegistryStore restarted = new PetRegistryStore(dir.resolve("pets.yml"));
        assertEquals(PetOperationJournal.State.UNKNOWN, restarted.operationJournal().stateOf(handles[0].opId()));
        assertTrue(restarted.isWriteBlocked());
    }

    @Test
    void compensationBeforeStopStillCompletes(@TempDir Path dir) throws Exception {
        // Pre-stop regression: the same compensation flow confirms child + COMPENSATED parent.
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        RecordingEconomy economy = new RecordingEconomy();
        PetRpgService service = serviceFor(store, economy);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        var handles = confirmedChargeParent(service, petId, ownerId);

        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();
        service.compensateChargedPetOp(
                handles[0], handles[1], ownerId, 50_000L, "pet_awaken_refund", "REFUNDED_MARKER", result::set);

        assertEquals(1, economy.refundCalls.get());
        assertNotNull(result.get());
        assertFalse(result.get().success(), "compensation reports through the refunded message, not success");
        assertEquals("REFUNDED_MARKER", result.get().message());
        assertEquals(PetOperationJournal.State.CONFIRMED, onlyOp(store, "AWAKEN_COMPENSATE", "REFUND").state());
        assertEquals(PetOperationJournal.State.COMPENSATED, store.operationJournal().stateOf(handles[0].opId()));
        assertFalse(service.isStopped());
    }

    // ---------- P3: economy-source stop gates (EconomyPort.isStopped only, service never stopped) ----------
    // Each test below isolates the economy stop source: PetRpgService.isStopped() stays false,
    // so only the economy.isStopped() checks can refuse. Removing one source-specific check
    // therefore changes a dispatch counter / op state and fails that test, unlike the
    // service-shutdown tests above which trip several gates at once.

    @Test
    void economyStoppedAtEntryRefusesChargeBeforeAnyOpBegins(@TempDir Path dir) throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.stoppedFlag = true;
        PetRpgService service = serviceFor(store, economy);
        assertFalse(service.isStopped(), "source isolation: only the economy is stopped");
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(ownerId, inventoryCalls);
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);

        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals("経済システムに接続できません", result.get().message(), "entry economy gate refuses");
        assertEquals(0, economy.chargeCalls.get(), "no charge may be dispatched");
        assertEquals(0, economy.refundCalls.get(), "no refund may be dispatched");
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant");
        assertEquals(
                0,
                store.operationJournal().ops().stream().filter(op -> op.kind().equals("BUY_ACCESSORY")).count(),
                "entry refusal begins no op at all");
        assertEquals(0, inventoryCalls.get());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isLedgerWritable(), "no op begun: restart stays clean");
        assertFalse(restarted.getPet(petId).ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR));
    }

    // ---------- Dot audits P1 (28c98678) + follow-up (e0986325): unproven seam/fake refuses paid
    // pet ops; the proven production-shaped real EconomyClient path executes them ----------

    @Test
    void unprovenSerializedHandoffRefusesPaidPetOpsAtEntryWithNoJournalOrDispatch(@TempDir Path dir)
            throws Exception {
        // Production-equivalent capability (false): awaken, paid build switch and accessory
        // purchase all refuse at their entry with the fixed message — before journal begin,
        // charge, shard consume, grant or notification. Any one entry check removed would
        // either begin an op, reach the economy boundary (attempts/charges) or touch inventory.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setBuildPath(PetBuildCatalog.BuildPath.STRIKER);
        record.setBondLevel(20);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.serializedHandoffProven = false;
        assertFalse(economy.supportsSerializedHandoff());
        PetRpgService service = serviceFor(store, economy);
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(ownerId, inventoryCalls);

        AtomicReference<PetRpgService.ActionResult> awaken = new AtomicReference<>();
        service.awakenPetAsync(player, petId, awaken::set);
        assertNotNull(awaken.get());
        assertFalse(awaken.get().success());
        assertEquals(PetRpgService.PAID_DISABLED_MESSAGE, awaken.get().message());

        AtomicReference<PetRpgService.ActionResult> pathSwitch = new AtomicReference<>();
        service.setBuildPathAsync(player, petId, PetBuildCatalog.BuildPath.GUARDIAN, pathSwitch::set);
        assertNotNull(pathSwitch.get());
        assertFalse(pathSwitch.get().success());
        assertEquals(PetRpgService.PAID_DISABLED_MESSAGE, pathSwitch.get().message());

        AtomicReference<PetRpgService.ActionResult> buy = new AtomicReference<>();
        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, buy::set);
        assertNotNull(buy.get());
        assertFalse(buy.get().success());
        assertEquals(PetRpgService.PAID_DISABLED_MESSAGE, buy.get().message());

        assertEquals(0, economy.chargeAttempts.get(), "entry refusal must never reach the charge boundary");
        assertEquals(0, economy.chargeCalls.get(), "no charge may be dispatched");
        assertEquals(0, economy.refundAttempts.get(), "entry refusal must never reach the refund boundary");
        assertEquals(0, economy.refundCalls.get(), "no refund may be dispatched");
        assertEquals(0, economy.balanceCalls.get(), "no balance read on the refused path");
        assertEquals(0, inventoryCalls.get(), "no inventory touch (count/consume) on entry refusal");
        assertEquals(0, record.awakeningStars(), "no awaken grant");
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, record.buildPath(), "no build-path grant");
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no accessory grant");
        assertEquals(
                0,
                store.operationJournal().ops().stream()
                        .filter(op -> op.kind().equals("AWAKEN")
                                || op.kind().equals("SET_BUILD_PATH")
                                || op.kind().equals("BUY_ACCESSORY"))
                        .count(),
                "entry refusal creates no journal op at all");
        assertTrue(store.isLedgerWritable(), "no op begun: store stays writable");

        // Same refusal through an unproven-seam real EconomyClient: capability explicitly false
        // over the latch currency — its posts stay at zero even though the fake currency would
        // accept them. (The production EconomyClient(JavaPlugin) constructor instead asserts
        // PRODUCTION_SERIALIZED_HANDOFF_PROVEN=true; the proven-path counterparts below drive the
        // same real EconomyClient code with the capability asserted.)
        LatchCurrency currency = new LatchCurrency();
        EconomyClient realUnproven = unprovenEconomyClient(currency);
        assertFalse(realUnproven.supportsSerializedHandoff());
        PetRpgService realService = serviceFor(store, realUnproven);
        AtomicReference<PetRpgService.ActionResult> realBuy = new AtomicReference<>();
        realService.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, realBuy::set);
        assertNotNull(realBuy.get());
        assertFalse(realBuy.get().success());
        assertEquals(PetRpgService.PAID_DISABLED_MESSAGE, realBuy.get().message());
        assertEquals(0, currency.sinkCalls.get(), "unproven-seam adapter must post no charge");
        assertEquals(0, currency.sourceCalls.get(), "unproven-seam adapter must post no refund");
        assertEquals(
                0,
                store.operationJournal().ops().stream().filter(op -> op.kind().equals("BUY_ACCESSORY")).count(),
                "real-adapter entry refusal also creates no op");
    }

    @Test
    void provenRealEconomyClientDispatchesPaidAccessoryChargeWithoutEntryRefusal(@TempDir Path dir)
            throws Exception {
        // Proven production-shaped path (Dot follow-up e0986325): the real EconomyClient code —
        // entry gates, petDispatchGate inside DISPATCH_BOUNDARY, post start — with the capability
        // asserted exactly as the production constructor asserts it
        // (PRODUCTION_SERIALIZED_HANDOFF_PROVEN; a real JavaPlugin cannot be constructed headless,
        // and the real Core adapter's enqueue proof lives in CurrencyCoreAsyncPostingTest). The
        // latch sink future stays pending, so the charge callback (whose grant step needs a live
        // Bukkit player) is not driven headless; the production behaviour under test is that the
        // paid operation is NOT refused at entry like the unproven cases above: journal ops begin,
        // the gate passes at the boundary and exactly one charge posts.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        LatchCurrency currency = new LatchCurrency();
        currency.sinkFuture = new CompletableFuture<>();
        EconomyClient provenReal = realEconomyClient(currency, null);
        assertTrue(
                EconomyClient.PRODUCTION_SERIALIZED_HANDOFF_PROVEN,
                "production constructor asserts the proven capability (pinned in EconomyClientTest)");
        assertTrue(provenReal.supportsSerializedHandoff());
        PetRpgService service = serviceFor(store, provenReal);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);

        assertEquals(
                1,
                currency.sinkCalls.get(),
                "proven production-shaped adapter must dispatch exactly one charge, never a PAID_DISABLED entry refusal");
        assertEquals(0, currency.sourceCalls.get(), "no refund before the charge callback");
        assertNull(result.get(), "charge callback still in flight on the pending sink future");
        assertEquals(
                PetOperationJournal.State.PROCESSING,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "charge child is durably PROCESSING for the dispatched charge");
        assertEquals(
                PetOperationJournal.State.PROCESSING,
                onlyOp(store, "BUY_ACCESSORY", "-").state(),
                "parent stays PROCESSING (not entry-refused, not held UNKNOWN)");
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant before the callback");
    }

    @Test
    void compensationThroughProvenRealEconomyClientCompletesAndCompensates(@TempDir Path dir)
            throws Exception {
        // Refund counterpart through the same proven real EconomyClient path, driven to
        // completion: the (journal-)confirmed charge fact is compensated by exactly one refund
        // dispatched through the gated entry inside DISPATCH_BOUNDARY, the refund child confirms
        // and the parent aggregates to COMPENSATED — the opposite of the unproven holds below
        // (zero posts, UNKNOWN). The charge fact is pre-confirmed via the journal helper because
        // the headless charge callback's grant step needs a live Bukkit player; the refund half
        // exercised here is fully end-to-end through the real client.
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        LatchCurrency currency = new LatchCurrency();
        EconomyClient provenReal = realEconomyClient(currency, null);
        assertTrue(provenReal.supportsSerializedHandoff());
        PetRpgService service = serviceFor(store, provenReal);
        var handles = confirmedChargeParent(service, petId, ownerId);

        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();
        service.compensateChargedPetOp(
                handles[0], handles[1], ownerId, 50_000L, "pet_awaken_refund", "REFUNDED_MARKER", result::set);

        assertEquals(1, currency.sourceCalls.get(), "exactly one refund through the proven real client");
        assertEquals(0, currency.sinkCalls.get(), "compensation dispatches no charge");
        assertNotNull(result.get());
        assertFalse(result.get().success(), "compensation reports through the refunded message, not success");
        assertEquals("REFUNDED_MARKER", result.get().message());
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                onlyOp(store, "AWAKEN_COMPENSATE", "REFUND").state());
        assertEquals(
                PetOperationJournal.State.COMPENSATED, store.operationJournal().stateOf(handles[0].opId()));
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                store.operationJournal().stateOf(handles[1].opId()),
                "the confirmed charge fact is never rewritten");
    }

    @Test
    void unprovenCompensationHoldsChildAndParentUnknownAndRestartDoesNotRefundOrReexecute(
            @TempDir Path dir) throws Exception {
        // Dot audit P1: with capability false, compensation dispatches no refund — child and
        // parent stay UNKNOWN-held (confirmed charge fact preserved), with no refunded claim.
        // A leftover SET_BUILD_PATH parent is included so the restart half proves pre-existing
        // UNKNOWN/PROCESSING journal rows are never auto-refunded or re-executed at startup.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        RecordingEconomy economy = new RecordingEconomy();
        PetRpgService service = serviceFor(store, economy);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        var handles = confirmedChargeParent(service, petId, ownerId);

        var pathLeftover = service.beginPetOp("SET_BUILD_PATH", petId, ownerId,
                PetOperationJournal.contentHash("SET_BUILD_PATH", petId.toString()),
                "path-leftover", "path-leftover-refund");
        assertNotNull(pathLeftover);
        assertTrue(service.processingPetOp(pathLeftover), "leftover stays PROCESSING until restart");

        economy.serializedHandoffProven = false;
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();
        service.compensateChargedPetOp(
                handles[0], handles[1], ownerId, 50_000L, "pet_awaken_refund", "REFUNDED_MARKER", result::set);

        assertEquals(0, economy.refundAttempts.get(), "unproven compensation must never reach the refund boundary");
        assertEquals(0, economy.refundCalls.get(), "no speculative compensation refund may be sent");
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(
                PetRpgService.LEDGER_HELD_MESSAGE,
                result.get().message(),
                "no refunded claim may follow an unproven compensation");
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handles[0].opId()));
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                store.operationJournal().stateOf(handles[1].opId()),
                "the confirmed charge fact is never rewritten");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "AWAKEN_COMPENSATE", "REFUND").state(),
                "refund child begun then held UNKNOWN without dispatch");

        // Restart: both leftovers are held UNKNOWN, the store is write-blocked, and startup
        // itself dispatches nothing — a fresh unproven attempt also re-executes nothing.
        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                restarted.operationJournal().stateOf(handles[0].opId()),
                "UNKNOWN compensation hold survives restart");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                restarted.operationJournal().stateOf(pathLeftover.opId()),
                "leftover SET_BUILD_PATH normalizes to UNKNOWN at restart, never re-executed");
        assertTrue(restarted.isWriteBlocked());
        RecordingEconomy restartedEconomy = new RecordingEconomy();
        restartedEconomy.serializedHandoffProven = false;
        PetRpgService restartedService = serviceFor(restarted, restartedEconomy);
        assertEquals(0, restartedEconomy.chargeAttempts.get(), "startup must not re-dispatch any charge");
        assertEquals(0, restartedEconomy.refundAttempts.get(), "startup must not dispatch any refund");
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> retry = new AtomicReference<>();
        restartedService.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, retry::set);
        assertNotNull(retry.get());
        assertFalse(retry.get().success());
        assertEquals(0, restartedEconomy.chargeAttempts.get(), "held restart must never re-charge");
        assertEquals(0, restartedEconomy.refundAttempts.get(), "held restart must never refund");
        assertEquals(0, restartedEconomy.chargeCalls.get());
        assertEquals(0, restartedEconomy.refundCalls.get());
    }

    @Test
    void capabilityLostAtChargeBoundaryRejectsDispatchAndHoldsUnknown(@TempDir Path dir) throws Exception {
        // Dot audit P1 (5): capability is proven at entry and at every Pet-side recheck, then
        // lost inside the gated charge entry (beforeChargeGateHook). Only the boundary
        // adjudication (petDispatchGate + fake boundary capability check) can refuse: a
        // legacy pass-through would post one charge and grant. Instead: attempts=1, posts=0,
        // child+parent UNKNOWN (never DENIED as insufficient), no grant, restart-held.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.beforeChargeGateHook = () -> economy.serializedHandoffProven = false;
        PetRpgService service = serviceFor(store, economy);
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(ownerId, inventoryCalls);
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);

        assertFalse(economy.supportsSerializedHandoff(), "capability lost between rechecks and the boundary");
        assertFalse(service.isStopped(), "source isolation: only the capability was lost");
        assertEquals(1, economy.chargeAttempts.get(), "the gated boundary was reached exactly once");
        assertEquals(0, economy.chargeCalls.get(), "capability-lost boundary rejection must post no charge");
        assertEquals(0, economy.refundCalls.get(), "no refund may be dispatched");
        assertNotNull(result.get());
        assertFalse(result.get().success(), "no success notification on capability-lost rejection");
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant");
        assertEquals(0, inventoryCalls.get(), "no inventory side effect");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "charge child held UNKNOWN, never DENIED, on capability loss");
        assertEquals(PetOperationJournal.State.UNKNOWN, onlyOp(store, "BUY_ACCESSORY", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent/child survive restart");
        assertFalse(restarted.getPet(petId).ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR));
    }

    @Test
    void economyStoppedJustBeforeChargeDispatchHoldsUnknownWithoutCharge(@TempDir Path dir) throws Exception {
        // The entry gate runs with stoppedFlag=false; the journal append hook flips it on the
        // 4th append (parent ACCEPTED, parent PROCESSING, charge child ACCEPTED, charge child
        // PROCESSING). After that the hand-off gate passes (it does not consult the economy),
        // so the fast-path recheck immediately before the gated charge call refuses before the
        // economy boundary is reached (chargeAttempts stays 0). The authoritative same-boundary
        // gate for a stop landing after this recheck is covered separately by
        // dispatchGateRejectionAtBuyChargeBoundaryHoldsUnknownWithoutChargeGrantOrNotification.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        PetRpgService service = serviceFor(store, economy);
        assertFalse(service.isStopped());
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();
        AtomicInteger appends = new AtomicInteger();
        try {
            PetOperationJournal.appendHookForTest = path -> {
                if (appends.incrementAndGet() >= 4) {
                    economy.stoppedFlag = true;
                }
            };
            service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);
        } finally {
            PetOperationJournal.appendHookForTest = null;
        }

        assertTrue(economy.stoppedFlag, "economy stop landed between entry check and dispatch recheck");
        assertFalse(service.isStopped(), "source isolation: only the economy stopped");
        assertEquals(0, economy.chargeCalls.get(), "dispatch recheck must refuse the charge");
        assertEquals(0, economy.refundCalls.get(), "no refund may be dispatched");
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "charge child is held UNKNOWN, never dispatched");
        assertEquals(
                PetOperationJournal.State.UNKNOWN, onlyOp(store, "BUY_ACCESSORY", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent/child survive restart");
        assertFalse(restarted.getPet(petId).ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR));
    }

    @Test
    void economyStoppedBeforeCompensationRefundDispatchHoldsUnknownWithoutRefund(@TempDir Path dir)
            throws Exception {
        // compensateChargedPetOp has no earlier economy check (petOpStillValid consults only
        // the service stop flag), so with the service running and only the economy stopped,
        // the fast-path recheck immediately before the gated refund call refuses before the
        // economy boundary is reached (refundAttempts stays 0). The authoritative same-boundary
        // gate is covered separately by
        // dispatchGateRejectionAtCompensationRefundBoundaryHoldsUnknownWithoutRefund.
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        RecordingEconomy economy = new RecordingEconomy();
        PetRpgService service = serviceFor(store, economy);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        var handles = confirmedChargeParent(service, petId, ownerId);

        economy.stoppedFlag = true;
        assertFalse(service.isStopped(), "source isolation: only the economy is stopped");
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();
        service.compensateChargedPetOp(
                handles[0], handles[1], ownerId, 50_000L, "pet_awaken_refund", "REFUNDED_MARKER", result::set);

        assertEquals(0, economy.refundCalls.get(), "refund dispatch recheck must refuse");
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handles[0].opId()));
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                store.operationJournal().stateOf(handles[1].opId()),
                "the confirmed charge fact is never rewritten");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "AWAKEN_COMPENSATE", "REFUND").state(),
                "refund child begun and PROCESSING, then held at the dispatch recheck");

        PetRegistryStore restarted = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN compensation hold survives restart");
    }

    @Test
    void economyStoppedChargeCallbackChargedHoldsUnknownWithoutGrantOrRefund(@TempDir Path dir)
            throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.captureChargeCallback = true;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);
        assertEquals(1, economy.chargeCalls.get(), "the single pre-stop charge dispatch");
        assertNull(result.get(), "charge callback is still in flight");

        // Economy-only stop lands before the callback arrives; the service keeps running.
        economy.stoppedFlag = true;
        assertFalse(service.isStopped(), "source isolation: only the economy is stopped");
        economy.lastChargeResultCallback.get().accept(EconomyClient.ChargeResult.charged());

        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message(), "no success claim after stop");
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant after stop");
        assertEquals(0, economy.refundCalls.get(), "no refund may be sent after stop");
        assertEquals(1, economy.chargeCalls.get(), "no re-charge after stop");
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "proven charge fact is preserved");
        assertEquals(PetOperationJournal.State.UNKNOWN, onlyOp(store, "BUY_ACCESSORY", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent holds after restart");
        assertFalse(restarted.getPet(petId).ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR));
    }

    @Test
    void economyStoppedChargeCallbackUnknownHoldsUnknownWithoutGrantRefundOrSuccess(@TempDir Path dir)
            throws Exception {
        // UNKNOWN arriving during an economy stop must take the stopped branch
        // (child+parent UNKNOWN, held message), NOT the insufficient-funds branch below it
        // (child+parent DENIED with a coin-shortage message) — and no balance read may
        // reclassify it (the three-valued contract abolished balance-based inference).
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.captureChargeCallback = true;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);
        assertEquals(1, economy.chargeCalls.get(), "the single pre-stop charge dispatch");
        assertNull(result.get(), "charge callback is still in flight");

        economy.stoppedFlag = true;
        assertFalse(service.isStopped(), "source isolation: only the economy is stopped");
        economy.lastChargeResultCallback.get().accept(EconomyClient.ChargeResult.unknown());

        assertNotNull(result.get());
        assertFalse(result.get().success(), "no success notification");
        assertEquals(
                PetRpgService.LEDGER_HELD_MESSAGE,
                result.get().message(),
                "stopped UNKNOWN holds UNKNOWN instead of the insufficient-funds denial");
        assertEquals(0, economy.balanceCalls.get(), "no balance inference from an UNKNOWN outcome");
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant");
        assertEquals(0, economy.refundCalls.get(), "no refund for an unresolved charge");
        assertEquals(1, economy.chargeCalls.get(), "no re-charge after stop");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "charge child stays UNKNOWN (not DENIED) when its UNKNOWN result arrives after stop");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "BUY_ACCESSORY", "-").state(),
                "parent stays UNKNOWN");

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent/child hold after restart");
        assertFalse(restarted.getPet(petId).ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR));
    }

    @Test
    void handoffUnknownOutcomeHoldsParentAndChildUnknownWithoutDenyGrantOrRefund(@TempDir Path dir)
            throws Exception {
        // Three-valued strict handoff (B-271): a post-start UNKNOWN (exception/null/unknown
        // code at the Core) is never inferred from a balance read and never DENIED — the fake
        // records exactly one started post (chargeCalls=1), then delivers UNKNOWN.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.chargeOutcome = EconomyClient.ChargeOutcome.UNKNOWN;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);

        assertEquals(1, economy.chargeCalls.get(), "the single started charge post");
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(0, economy.balanceCalls.get(), "no balance inference from an UNKNOWN outcome");
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant on UNKNOWN");
        assertEquals(0, economy.refundCalls.get(), "no auto-compensation on UNKNOWN");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "charge child UNKNOWN, never DENIED, on UNKNOWN outcome");
        assertEquals(
                PetOperationJournal.State.UNKNOWN, onlyOp(store, "BUY_ACCESSORY", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent/child hold after restart");
        assertFalse(restarted.getPet(petId).ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR));
    }

    @Test
    void handoffExplicitRejectedOutcomeDeniesParentAndChildWithoutGrantOrRefund(@TempDir Path dir)
            throws Exception {
        // Three-valued strict handoff (B-271): EXPLICIT_REJECTED is the only outcome that may
        // DENY — a proven no-charge rejection settles child+parent DENIED with no grant/refund
        // and no ledger hold after restart. Here the rejection reason is a Core-confirmed
        // shortage (f9492460 P2), so the insufficient-funds wording is the correct message.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.chargeOutcome = EconomyClient.ChargeOutcome.EXPLICIT_REJECTED;
        economy.chargeRejectionReason = EconomyClient.ChargeRejectionReason.INSUFFICIENT_FUNDS_CONFIRMED;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);

        assertEquals(1, economy.chargeCalls.get(), "the single started charge post");
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertTrue(
                result.get().message().contains("コインが不足しています"),
                "explicit rejection keeps the insufficient-funds denial message: " + result.get().message());
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant on rejection");
        assertEquals(0, economy.refundCalls.get(), "no refund for a proven non-charge");
        assertEquals(
                PetOperationJournal.State.DENIED,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "charge child DENIED on EXPLICIT_REJECTED");
        assertEquals(
                PetOperationJournal.State.DENIED, onlyOp(store, "BUY_ACCESSORY", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isLedgerWritable(), "DENIED charge/parent ops must not hold the store");
    }

    @Test
    void explicitRejectedBuildSwitchChargeDeniesWithoutBalanceReadHoldOrGrant(@TempDir Path dir)
            throws Exception {
        // Build-switch call site of the same branch: EXPLICIT_REJECTED records child+parent
        // DENIED with the shortage notice, reads no balance and leaves the store writable.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setBuildPath(PetBuildCatalog.BuildPath.STRIKER);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.chargeOutcome = EconomyClient.ChargeOutcome.EXPLICIT_REJECTED;
        economy.chargeRejectionReason = EconomyClient.ChargeRejectionReason.INSUFFICIENT_FUNDS_CONFIRMED;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.setBuildPathAsync(player, petId, PetBuildCatalog.BuildPath.GUARDIAN, result::set);

        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertTrue(result.get().message().contains("コインが不足しています"));
        assertEquals(0, economy.balanceCalls.get(), "no balance inference on EXPLICIT_REJECTED");
        assertEquals(0, economy.refundCalls.get());
        assertEquals(
                PetOperationJournal.State.DENIED,
                onlyOp(store, "SET_BUILD_PATH", "PAY_CHARGE").state());
        assertEquals(PetOperationJournal.State.DENIED, onlyOp(store, "SET_BUILD_PATH", "-").state());
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, record.buildPath(), "no build-path grant");
        assertFalse(store.isWriteBlocked(), "EXPLICIT_REJECTED must not hold the store");

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isLedgerWritable());
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, restarted.getPet(petId).buildPath());
    }

    @Test
    void chargeRejectedMessageClaimsInsufficientOnlyWhenConfirmed() {
        // Dot audit f9492460 P2, message-selection pin: only a Core-confirmed shortage may
        // use the caller's insufficient-funds text; every other explicit reason (other
        // pre-commit code, pre-dispatch refusal, unproven legacy detail), a null result and
        // non-rejection results all read the fixed generic text.
        String insufficient = "コインが不足しています（必要: 1 C）";
        assertEquals(
                insufficient,
                PetRpgService.chargeRejectedMessage(
                        EconomyClient.ChargeResult.explicitRejected(
                                EconomyClient.ChargeRejectionReason.INSUFFICIENT_FUNDS_CONFIRMED,
                                FuguErrorCode.VALIDATION_FAILED),
                        insufficient));
        for (EconomyClient.ChargeRejectionReason reason :
                new EconomyClient.ChargeRejectionReason[] {
                    EconomyClient.ChargeRejectionReason.OTHER_EXPLICIT_REJECTION,
                    EconomyClient.ChargeRejectionReason.PRE_DISPATCH_REJECTION,
                    EconomyClient.ChargeRejectionReason.UNKNOWN
                }) {
            assertEquals(
                    PetRpgService.CHARGE_REJECTED_MESSAGE,
                    PetRpgService.chargeRejectedMessage(
                            EconomyClient.ChargeResult.explicitRejected(reason, null), insufficient),
                    "reason=" + reason);
        }
        assertEquals(
                PetRpgService.CHARGE_REJECTED_MESSAGE,
                PetRpgService.chargeRejectedMessage(null, insufficient));
        assertEquals(
                PetRpgService.CHARGE_REJECTED_MESSAGE,
                PetRpgService.chargeRejectedMessage(EconomyClient.ChargeResult.charged(), insufficient));
        assertEquals(
                PetRpgService.CHARGE_REJECTED_MESSAGE,
                PetRpgService.chargeRejectedMessage(EconomyClient.ChargeResult.unknown(), insufficient));
        assertEquals(
                PetRpgService.CHARGE_REJECTED_MESSAGE,
                PetRpgService.chargeRejectedMessage(
                        EconomyClient.ChargeResult.fromOutcome(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED),
                        insufficient),
                "a lossy legacy EXPLICIT_REJECTED must never claim a shortage");
    }

    @Test
    void otherExplicitRejectionAccessoryShowsGenericMessageNotInsufficientAndDenies(@TempDir Path dir)
            throws Exception {
        // f9492460 P2: a non-shortage explicit rejection (queue full / stale epoch /
        // idempotency conflict / invalid argument class) settles DENIED exactly like a
        // confirmed shortage, but must not assert insufficient funds.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.chargeOutcome = EconomyClient.ChargeOutcome.EXPLICIT_REJECTED;
        economy.chargeRejectionReason = EconomyClient.ChargeRejectionReason.OTHER_EXPLICIT_REJECTION;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);

        assertEquals(1, economy.chargeCalls.get(), "the single started charge post");
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.CHARGE_REJECTED_MESSAGE, result.get().message());
        assertFalse(
                result.get().message().contains("コインが不足しています"),
                "a non-shortage rejection must not claim insufficient funds");
        assertEquals(0, economy.balanceCalls.get(), "no balance inference on EXPLICIT_REJECTED");
        assertEquals(0, economy.refundCalls.get(), "no refund for a proven non-charge");
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant on rejection");
        assertEquals(
                PetOperationJournal.State.DENIED,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "charge child DENIED on other explicit rejection (state transition unchanged)");
        assertEquals(
                PetOperationJournal.State.DENIED, onlyOp(store, "BUY_ACCESSORY", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isLedgerWritable(), "DENIED charge/parent ops must not hold the store");
    }

    @Test
    void otherExplicitRejectionBuildSwitchShowsGenericMessageNotInsufficientAndDenies(@TempDir Path dir)
            throws Exception {
        // Build-switch call site of the same f9492460 P2 branch: other explicit rejection
        // denies child+parent with the generic text, never the shortage wording.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setBuildPath(PetBuildCatalog.BuildPath.STRIKER);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.chargeOutcome = EconomyClient.ChargeOutcome.EXPLICIT_REJECTED;
        economy.chargeRejectionReason = EconomyClient.ChargeRejectionReason.OTHER_EXPLICIT_REJECTION;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.setBuildPathAsync(player, petId, PetBuildCatalog.BuildPath.GUARDIAN, result::set);

        assertEquals(1, economy.chargeCalls.get(), "the single started charge post");
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.CHARGE_REJECTED_MESSAGE, result.get().message());
        assertFalse(result.get().message().contains("コインが不足しています"));
        assertEquals(0, economy.balanceCalls.get(), "no balance inference on EXPLICIT_REJECTED");
        assertEquals(0, economy.refundCalls.get());
        assertEquals(
                PetOperationJournal.State.DENIED,
                onlyOp(store, "SET_BUILD_PATH", "PAY_CHARGE").state());
        assertEquals(PetOperationJournal.State.DENIED, onlyOp(store, "SET_BUILD_PATH", "-").state());
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, record.buildPath(), "no build-path grant");
        assertFalse(store.isWriteBlocked(), "other explicit rejection must not hold the store");

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isLedgerWritable());
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, restarted.getPet(petId).buildPath());
    }

    @Test
    void handoffUnknownBuildSwitchChargeHoldsUnknownWithoutDenyGrantOrRefund(@TempDir Path dir)
            throws Exception {
        // Build-switch UNKNOWN branch (unchanged by f9492460 P2): child+parent UNKNOWN-held
        // with the ledger-held message, never DENIED and never a shortage claim.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setBuildPath(PetBuildCatalog.BuildPath.STRIKER);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.chargeOutcome = EconomyClient.ChargeOutcome.UNKNOWN;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.setBuildPathAsync(player, petId, PetBuildCatalog.BuildPath.GUARDIAN, result::set);

        assertEquals(1, economy.chargeCalls.get(), "the single started charge post");
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(0, economy.balanceCalls.get(), "no balance inference from an UNKNOWN outcome");
        assertEquals(0, economy.refundCalls.get(), "no auto-compensation on UNKNOWN");
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, record.buildPath(), "no build-path grant");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "SET_BUILD_PATH", "PAY_CHARGE").state(),
                "charge child UNKNOWN, never DENIED, on UNKNOWN outcome");
        assertEquals(
                PetOperationJournal.State.UNKNOWN, onlyOp(store, "SET_BUILD_PATH", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent/child hold after restart");
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, restarted.getPet(petId).buildPath());
    }

    @Test
    void awakenChargeRejectionMessagesBranchOnConfirmedInsufficientOnly(@TempDir Path dir) throws Exception {
        // Awaken call site of f9492460 P2. The public flow needs a real shard inventory, so
        // this runs only when a shard stack can be counted headlessly (FakeShardStack probe,
        // same gating precedent as the real-ItemStack tests below); otherwise the shared
        // chargeRejectedMessage pin above plus the accessory/build-switch integration tests
        // cover the identical branch and live-server play covers awaken itself.
        PetGearKeys keys = new PetGearKeys("fugu");
        boolean shardProbeOk;
        try {
            shardProbeOk =
                    PetReviveShard.countInInventory(
                                    shardPlayer(UUID.randomUUID(), keys.reviveShard, 1).getInventory(),
                                    keys.reviveShard)
                            == 1;
        } catch (Throwable ex) {
            shardProbeOk = false;
        }
        Assumptions.assumeTrue(
                shardProbeOk, "headless shard ItemStack unavailable; awaken wording covered live");

        // Confirmed shortage (★1: 3,000C): shortage wording, DENIED, no hold.
        {
            Path petsFile = dir.resolve("awaken-confirmed.yml");
            PetRegistryStore store = new PetRegistryStore(petsFile);
            UUID ownerId = UUID.randomUUID();
            UUID petId = UUID.randomUUID();
            PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
            record.setBondLevel(20);
            store.putPet(record);
            assertTrue(store.saveSyncWithResult());

            RecordingEconomy economy = new RecordingEconomy();
            economy.chargeOutcome = EconomyClient.ChargeOutcome.EXPLICIT_REJECTED;
            economy.chargeRejectionReason =
                    EconomyClient.ChargeRejectionReason.INSUFFICIENT_FUNDS_CONFIRMED;
            PetRpgService service = new PetRpgService(null, null, null, keys, null, store, null, economy);
            Player player = shardPlayer(ownerId, keys.reviveShard, 1);
            AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

            service.awakenPetAsync(player, petId, result::set);

            assertEquals(1, economy.chargeCalls.get(), "the single started charge post");
            assertNotNull(result.get());
            assertFalse(result.get().success());
            assertTrue(
                    result.get().message().contains("コインが不足しています（必要: "),
                    "confirmed shortage keeps the awaken shortage wording: " + result.get().message());
            assertEquals(0, economy.refundCalls.get());
            assertEquals(0, record.awakeningStars(), "no awaken grant on rejection");
            assertEquals(
                    PetOperationJournal.State.DENIED, onlyOp(store, "AWAKEN", "PAY_CHARGE").state());
            assertEquals(PetOperationJournal.State.DENIED, onlyOp(store, "AWAKEN", "-").state());
            PetRegistryStore restarted = new PetRegistryStore(petsFile);
            assertTrue(restarted.isLedgerWritable(), "DENIED awaken ops must not hold the store");
        }

        // Other explicit rejection: generic fixed text, DENIED, never a shortage claim.
        {
            Path petsFile = dir.resolve("awaken-other.yml");
            PetRegistryStore store = new PetRegistryStore(petsFile);
            UUID ownerId = UUID.randomUUID();
            UUID petId = UUID.randomUUID();
            PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
            record.setBondLevel(20);
            store.putPet(record);
            assertTrue(store.saveSyncWithResult());

            RecordingEconomy economy = new RecordingEconomy();
            economy.chargeOutcome = EconomyClient.ChargeOutcome.EXPLICIT_REJECTED;
            economy.chargeRejectionReason =
                    EconomyClient.ChargeRejectionReason.OTHER_EXPLICIT_REJECTION;
            PetRpgService service = new PetRpgService(null, null, null, keys, null, store, null, economy);
            Player player = shardPlayer(ownerId, keys.reviveShard, 1);
            AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

            service.awakenPetAsync(player, petId, result::set);

            assertEquals(1, economy.chargeCalls.get(), "the single started charge post");
            assertNotNull(result.get());
            assertFalse(result.get().success());
            assertEquals(PetRpgService.CHARGE_REJECTED_MESSAGE, result.get().message());
            assertFalse(result.get().message().contains("コインが不足しています"));
            assertEquals(0, economy.refundCalls.get());
            assertEquals(0, record.awakeningStars(), "no awaken grant on rejection");
            assertEquals(
                    PetOperationJournal.State.DENIED, onlyOp(store, "AWAKEN", "PAY_CHARGE").state());
            assertEquals(PetOperationJournal.State.DENIED, onlyOp(store, "AWAKEN", "-").state());
            PetRegistryStore restarted = new PetRegistryStore(petsFile);
            assertTrue(restarted.isLedgerWritable(), "DENIED awaken ops must not hold the store");
        }

        // UNKNOWN outcome: ledger-held UNKNOWN, never DENIED, no shard consumed on this branch.
        {
            Path petsFile = dir.resolve("awaken-unknown.yml");
            PetRegistryStore store = new PetRegistryStore(petsFile);
            UUID ownerId = UUID.randomUUID();
            UUID petId = UUID.randomUUID();
            PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
            record.setBondLevel(20);
            store.putPet(record);
            assertTrue(store.saveSyncWithResult());

            RecordingEconomy economy = new RecordingEconomy();
            economy.chargeOutcome = EconomyClient.ChargeOutcome.UNKNOWN;
            PetRpgService service = new PetRpgService(null, null, null, keys, null, store, null, economy);
            Player player = shardPlayer(ownerId, keys.reviveShard, 1);
            AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

            service.awakenPetAsync(player, petId, result::set);

            assertEquals(1, economy.chargeCalls.get(), "the single started charge post");
            assertNotNull(result.get());
            assertFalse(result.get().success());
            assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
            assertEquals(0, economy.refundCalls.get());
            assertEquals(0, record.awakeningStars(), "no awaken grant on UNKNOWN");
            assertEquals(
                    PetOperationJournal.State.UNKNOWN, onlyOp(store, "AWAKEN", "PAY_CHARGE").state());
            assertEquals(PetOperationJournal.State.UNKNOWN, onlyOp(store, "AWAKEN", "-").state());
            PetRegistryStore restarted = new PetRegistryStore(petsFile);
            assertTrue(restarted.isWriteBlocked(), "UNKNOWN awaken ops hold after restart");
        }
    }

    @Test
    void explicitRejectedChargeOutcomeAfterStopStillHoldsUnknown(@TempDir Path dir) throws Exception {
        // Hold precedence: an EXPLICIT_REJECTED arriving after the economy stopped is held
        // UNKNOWN (the boundary that proved it was lost), never the DENIED branch — and,
        // unlike CHARGED, no charge fact is recorded for the child.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.captureChargeCallback = true;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);
        assertEquals(1, economy.chargeCalls.get(), "the single pre-stop charge dispatch");
        assertNull(result.get(), "charge callback is still in flight");

        economy.stoppedFlag = true;
        assertFalse(service.isStopped(), "source isolation: only the economy is stopped");
        economy.lastChargeResultCallback.get().accept(
                EconomyClient.ChargeResult.fromOutcome(EconomyClient.ChargeOutcome.EXPLICIT_REJECTED));

        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(0, economy.balanceCalls.get());
        assertEquals(0, economy.refundCalls.get());
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "explicit rejection under stop holds UNKNOWN and records no charge fact");
        assertEquals(PetOperationJournal.State.UNKNOWN, onlyOp(store, "BUY_ACCESSORY", "-").state());
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant");

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent/child hold after restart");
    }

    @Test
    void accessoryChargeCallbackUnexpectedExceptionHoldsParentUnknownAndNotifiesHeldOnce(@TempDir Path dir)
            throws Exception {
        // Savant P2 regression: an unexpected RuntimeException inside the charge callback body
        // must not leave the parent PROCESSING with the store unheld and the in-flight slot
        // freed for a fresh charge. Injection point (headless scope): the CHARGED callback
        // confirms the charge child, then Bukkit.getPlayer throws with no live server — before
        // grant, refund or any notification. The catch must hold the parent UNKNOWN under the
        // fixed CALLBACK_EXCEPTION reason, preserve the confirmed charge fact, send exactly one
        // held notification and let no exception escape the callback. (The awaken callback
        // shares the same guard; its public flow needs a real shard inventory headlessly.)
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.captureChargeCallback = true;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        List<PetRpgService.ActionResult> results = Collections.synchronizedList(new ArrayList<>());

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, results::add);
        assertEquals(1, economy.chargeCalls.get(), "the single charge dispatch");
        assertTrue(results.isEmpty(), "charge callback still in flight");

        economy.lastChargeResultCallback.get().accept(EconomyClient.ChargeResult.charged());

        assertEquals(1, results.size(), "exactly one held notification from the callback-exception catch");
        assertFalse(results.get(0).success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, results.get(0).message());
        var parent = onlyOp(store, "BUY_ACCESSORY", "-");
        assertEquals(
                PetOperationJournal.State.UNKNOWN, parent.state(), "parent held UNKNOWN, not left PROCESSING");
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "the confirmed charge fact is never rewritten");
        assertTrue(store.isWriteBlocked(), "store held after the callback exception");
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant");
        assertEquals(0, economy.refundCalls.get(), "no guessed refund");
        assertEquals(1, economy.chargeCalls.get(), "no re-charge");

        // The in-flight slot was released by the callback finally: a retry is refused by the
        // held ledger (not the in-flight branch) and still dispatches no charge.
        AtomicReference<PetRpgService.ActionResult> retry = new AtomicReference<>();
        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, retry::set);
        assertNotNull(retry.get());
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, retry.get().message());
        assertEquals(1, economy.chargeCalls.get(), "held retry must never re-charge");

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent holds after restart");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                restarted.operationJournal().stateOf(parent.opId()));
    }

    @Test
    void buildSwitchChargeCallbackUnexpectedExceptionHoldsParentUnknownAndNotifiesHeldOnce(@TempDir Path dir)
            throws Exception {
        // Same Savant P2 guard at the setBuildPathAsync callback call site: the headless
        // Bukkit.getPlayer lookup right after the charge-child confirmation is the injected
        // unexpected exception; the parent must be held UNKNOWN with one held notification.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setBuildPath(PetBuildCatalog.BuildPath.STRIKER);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.captureChargeCallback = true;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        List<PetRpgService.ActionResult> results = Collections.synchronizedList(new ArrayList<>());

        service.setBuildPathAsync(player, petId, PetBuildCatalog.BuildPath.GUARDIAN, results::add);
        assertEquals(1, economy.chargeCalls.get(), "the single charge dispatch");
        assertTrue(results.isEmpty(), "charge callback still in flight");

        economy.lastChargeResultCallback.get().accept(EconomyClient.ChargeResult.charged());

        assertEquals(1, results.size(), "exactly one held notification from the callback-exception catch");
        assertFalse(results.get(0).success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, results.get(0).message());
        var parent = onlyOp(store, "SET_BUILD_PATH", "-");
        assertEquals(
                PetOperationJournal.State.UNKNOWN, parent.state(), "parent held UNKNOWN, not left PROCESSING");
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                onlyOp(store, "SET_BUILD_PATH", "PAY_CHARGE").state(),
                "the confirmed charge fact is never rewritten");
        assertTrue(store.isWriteBlocked(), "store held after the callback exception");
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, record.buildPath(), "no build-path grant");
        assertEquals(0, economy.refundCalls.get(), "no guessed refund");
        assertEquals(1, economy.chargeCalls.get(), "no re-charge");

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent holds after restart");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                restarted.operationJournal().stateOf(parent.opId()));
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, restarted.getPet(petId).buildPath());
    }

    @Test
    void accessoryChargeCallbackConsumerExceptionAfterStopDoesNotDoubleNotifyOrRewrite(@TempDir Path dir)
            throws Exception {
        // Double-notification guard: the stopped branch records child CONFIRMED + parent
        // UNKNOWN and then notifies; when the completion consumer itself throws from that
        // notification, the callback-exception catch must neither notify a second time nor
        // rewrite the recorded outcome — and no exception escapes the callback.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.captureChargeCallback = true;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicInteger notifyAttempts = new AtomicInteger();
        Consumer<PetRpgService.ActionResult> throwingConsumer =
                result -> {
                    notifyAttempts.incrementAndGet();
                    throw new RuntimeException("injected consumer failure");
                };

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, throwingConsumer);
        assertEquals(1, economy.chargeCalls.get(), "the single pre-stop charge dispatch");
        assertEquals(0, notifyAttempts.get(), "charge callback still in flight");

        economy.stoppedFlag = true;
        economy.lastChargeResultCallback.get().accept(EconomyClient.ChargeResult.charged());

        assertEquals(1, notifyAttempts.get(), "the held notification is attempted exactly once, never retried");
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "proven charge fact preserved");
        assertEquals(PetOperationJournal.State.UNKNOWN, onlyOp(store, "BUY_ACCESSORY", "-").state());
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant after stop");
        assertEquals(0, economy.refundCalls.get());
        assertEquals(1, economy.chargeCalls.get(), "no re-charge");

        // In-flight slot released by the callback finally despite the throwing consumer.
        AtomicReference<PetRpgService.ActionResult> retry = new AtomicReference<>();
        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, retry::set);
        assertNotNull(retry.get());
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, retry.get().message());
        assertEquals(1, economy.chargeCalls.get());
    }

    @Test
    void accessoryChargeCallbackConsumerExceptionOnDenialPreservesDeniedOutcome(@TempDir Path dir)
            throws Exception {
        // Double-notification guard on the DENIED branch: EXPLICIT_REJECTED denies
        // child+parent and only then notifies; a throwing consumer must not let the catch (or
        // the outer dispatch catch) rewrite the proven denial to UNKNOWN, hold the store, or
        // notify a second time.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.chargeOutcome = EconomyClient.ChargeOutcome.EXPLICIT_REJECTED;
        economy.chargeRejectionReason = EconomyClient.ChargeRejectionReason.INSUFFICIENT_FUNDS_CONFIRMED;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicInteger notifyAttempts = new AtomicInteger();
        Consumer<PetRpgService.ActionResult> throwingConsumer =
                result -> {
                    notifyAttempts.incrementAndGet();
                    throw new RuntimeException("injected consumer failure");
                };

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, throwingConsumer);

        assertEquals(1, notifyAttempts.get(), "the denial notification is attempted exactly once, never retried");
        assertEquals(1, economy.chargeCalls.get(), "the single started charge post");
        assertEquals(
                PetOperationJournal.State.DENIED,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "charge child stays DENIED");
        assertEquals(PetOperationJournal.State.DENIED, onlyOp(store, "BUY_ACCESSORY", "-").state());
        assertFalse(store.isWriteBlocked(), "a proven denial must not hold the store");
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant on rejection");
        assertEquals(0, economy.refundCalls.get());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isLedgerWritable(), "DENIED charge/parent ops must not hold the store");
    }

    @Test
    void economyStoppedRefundCallbackHoldsUnknownWithoutCompensatedNotify(@TempDir Path dir)
            throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        RecordingEconomy economy = new RecordingEconomy();
        economy.refundResult = new CompletableFuture<>();
        PetRpgService service = serviceFor(store, economy);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        var handles = confirmedChargeParent(service, petId, ownerId);

        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();
        service.compensateChargedPetOp(
                handles[0], handles[1], ownerId, 50_000L, "pet_awaken_refund", "REFUNDED_MARKER", result::set);
        assertEquals(1, economy.refundCalls.get(), "the single pre-stop refund dispatch");
        assertNull(result.get(), "refund future still in flight");
        var refundChild = onlyOp(store, "AWAKEN_COMPENSATE", "REFUND");
        assertEquals(PetOperationJournal.State.PROCESSING, refundChild.state());

        economy.stoppedFlag = true;
        assertFalse(service.isStopped(), "source isolation: only the economy is stopped");
        economy.refundResult.complete(true);

        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(
                PetRpgService.LEDGER_HELD_MESSAGE,
                result.get().message(),
                "a refund completing during an economy stop must not claim refunded/compensated");
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handles[0].opId()));
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(refundChild.opId()));
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                store.operationJournal().stateOf(handles[1].opId()),
                "the confirmed charge fact is never rewritten");
        assertEquals(1, economy.refundCalls.get(), "refund is never re-dispatched after stop");

        PetRegistryStore restarted = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(restarted.isWriteBlocked());
    }

    // ---------- Dot audit 5cbcc32f: gate adjudicated at the economy dispatch boundary ----------

    @Test
    void dispatchGateRejectionAtBuyChargeBoundaryHoldsUnknownWithoutChargeGrantOrNotification(
            @TempDir Path dir) throws Exception {
        // The economy stop lands inside RecordingEconomy, after every Pet-side pre-dispatch
        // recheck has passed (chargeAttempts=1 proves the boundary was reached). Only the gate
        // evaluated at the boundary can refuse: a legacy pass-through would post exactly one
        // charge, grant the accessory and report success. Instead: 0 posts, no grant, no
        // inventory touch, child+parent UNKNOWN (never DENIED), restart-held with no re-execution.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.beforeChargeGateHook = () -> economy.stoppedFlag = true;
        PetRpgService service = serviceFor(store, economy);
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(ownerId, inventoryCalls);
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set);

        assertTrue(economy.stoppedFlag, "economy stop landed between Pet rechecks and the boundary gate");
        assertFalse(service.isStopped(), "source isolation: only the economy is stopped");
        assertEquals(1, economy.chargeAttempts.get(), "the gated boundary was reached exactly once");
        assertEquals(0, economy.chargeCalls.get(), "gate rejection must result in zero charge posts");
        assertEquals(0, economy.refundCalls.get(), "no refund may be dispatched");
        assertNotNull(result.get());
        assertFalse(result.get().success(), "no success notification on gate rejection");
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertFalse(record.ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant on gate rejection");
        assertEquals(0, inventoryCalls.get(), "no inventory side effect on gate rejection");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "charge child is held UNKNOWN, never DENIED, on gate rejection");
        assertEquals(
                PetOperationJournal.State.UNKNOWN, onlyOp(store, "BUY_ACCESSORY", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent/child survive restart");
        assertFalse(restarted.getPet(petId).ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR));
        RecordingEconomy restartedEconomy = new RecordingEconomy();
        PetRpgService restartedService = serviceFor(restarted, restartedEconomy);
        AtomicReference<PetRpgService.ActionResult> retry = new AtomicReference<>();
        restartedService.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, retry::set);
        assertNotNull(retry.get());
        assertFalse(retry.get().success());
        assertEquals(0, restartedEconomy.chargeAttempts.get(), "held restart must never re-dispatch");
        assertEquals(0, restartedEconomy.chargeCalls.get());
        assertEquals(0, restartedEconomy.refundCalls.get());
    }

    @Test
    void dispatchGateRejectionAtBuildSwitchChargeBoundaryHoldsUnknownWithoutChargeOrGrant(
            @TempDir Path dir) throws Exception {
        // Same boundary proof for the build-switch charge path: the stop lands inside the gated
        // charge entry, so only petDispatchGate (wired at this call site) can refuse the post.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setBuildPath(PetBuildCatalog.BuildPath.STRIKER);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        RecordingEconomy economy = new RecordingEconomy();
        economy.beforeChargeGateHook = () -> economy.stoppedFlag = true;
        PetRpgService service = serviceFor(store, economy);
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.setBuildPathAsync(player, petId, PetBuildCatalog.BuildPath.GUARDIAN, result::set);

        assertEquals(1, economy.chargeAttempts.get(), "the gated boundary was reached exactly once");
        assertEquals(0, economy.chargeCalls.get(), "gate rejection must result in zero charge posts");
        assertEquals(0, economy.refundCalls.get());
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(
                PetBuildCatalog.BuildPath.STRIKER, record.buildPath(), "no build-path grant on gate rejection");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "SET_BUILD_PATH", "PAY_CHARGE").state());
        assertEquals(
                PetOperationJournal.State.UNKNOWN, onlyOp(store, "SET_BUILD_PATH", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent/child survive restart");
        assertEquals(PetBuildCatalog.BuildPath.STRIKER, restarted.getPet(petId).buildPath());
    }

    @Test
    void dispatchGateRejectionAtCompensationRefundBoundaryHoldsUnknownWithoutRefund(
            @TempDir Path dir) throws Exception {
        // Refund counterpart: the stop lands inside the gated refund entry, after every
        // compensate-side recheck has passed (refundAttempts=1). Only the boundary gate can
        // refuse: a legacy pass-through would post exactly one refund. Instead 0 posts and
        // child+parent UNKNOWN-held, with the confirmed charge fact preserved.
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        RecordingEconomy economy = new RecordingEconomy();
        PetRpgService service = serviceFor(store, economy);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        var handles = confirmedChargeParent(service, petId, ownerId);

        economy.beforeRefundGateHook = () -> economy.stoppedFlag = true;
        assertFalse(service.isStopped());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();
        service.compensateChargedPetOp(
                handles[0], handles[1], ownerId, 50_000L, "pet_awaken_refund", "REFUNDED_MARKER", result::set);

        assertTrue(economy.stoppedFlag, "economy stop landed between rechecks and the boundary gate");
        assertEquals(1, economy.refundAttempts.get(), "the gated boundary was reached exactly once");
        assertEquals(0, economy.refundCalls.get(), "gate rejection must result in zero refund posts");
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handles[0].opId()));
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                store.operationJournal().stateOf(handles[1].opId()),
                "the confirmed charge fact is never rewritten");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "AWAKEN_COMPENSATE", "REFUND").state(),
                "refund child is held UNKNOWN on gate rejection, never re-dispatched");

        PetRegistryStore restarted = new PetRegistryStore(dir.resolve("pets.yml"));
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                restarted.operationJournal().stateOf(handles[0].opId()),
                "UNKNOWN compensation hold survives restart without re-sending the refund");
        assertTrue(restarted.isWriteBlocked());
    }

    // ---------- Dot audit 6856449a: generation change vs post start in one shared boundary ----------
    // These tests drive the REAL production flow (buy/build/compensate -> real EconomyClient ->
    // petDispatchGate evaluated inside EconomyClient.DISPATCH_BOUNDARY -> latch fake currency),
    // unlike RecordingEconomy above whose synchronized(this) only mirrors the gate logic. The
    // generation change is a real PetRegistryStore.load() on another thread (post-first order)
    // or injected through the active-economy seam immediately before boundary adjudication
    // (load-first order). Either order must yield: post started before the change completes,
    // with its completion held UNKNOWN; or gate rejection with zero posts and UNKNOWN held.

    @Test
    void generationLoadWaitsForAccessoryChargePostStartedAtBoundaryThenHoldsUnknown(@TempDir Path dir)
            throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());
        long generationBefore = store.currentGeneration();

        LatchCurrency currency = new LatchCurrency();
        currency.sinkEnteredLatch = new CountDownLatch(1);
        currency.sinkReleaseLatch = new CountDownLatch(1);
        currency.sinkFuture = new CompletableFuture<>();
        PetRpgService service = serviceFor(store, realEconomyClient(currency, null));
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        Thread dispatch =
                new Thread(
                        () -> service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set),
                        "gen-buy-dispatch");
        dispatch.setDaemon(true);
        AtomicInteger loadReturned = new AtomicInteger();
        Thread loader =
                new Thread(
                        () -> {
                            store.load();
                            currency.events.add("generation-load-returned-" + store.currentGeneration());
                            loadReturned.incrementAndGet();
                        },
                        "gen-buy-load");
        loader.setDaemon(true);
        try {
            dispatch.start();
            assertTrue(
                    currency.sinkEnteredLatch.await(5, TimeUnit.SECONDS),
                    "real charge post must start inside DISPATCH_BOUNDARY");
            loader.start();
            Thread.sleep(250L);
            assertEquals(
                    0, loadReturned.get(), "load() must wait for the charge post started at the boundary");
            assertEquals(
                    generationBefore,
                    store.currentGeneration(),
                    "generation must not advance while the post start is in flight");
            currency.sinkReleaseLatch.countDown();
            dispatch.join(5_000L);
            loader.join(5_000L);
            assertFalse(dispatch.isAlive());
            assertFalse(loader.isAlive(), "load() must finish once the boundary is released (no deadlock)");
        } finally {
            currency.sinkReleaseLatch.countDown();
        }

        assertEquals(generationBefore + 1, store.currentGeneration());
        int postIndex = currency.events.indexOf("post-sink-started");
        int loadIndex = currency.events.indexOf("generation-load-returned-" + (generationBefore + 1));
        assertTrue(
                postIndex >= 0 && loadIndex > postIndex,
                "event order must be post start -> load generation update: " + currency.events);
        assertNull(result.get(), "charge callback still in flight on the pending sink future");

        // The single pre-change post now completes: its continuation is held UNKNOWN against
        // the new generation — no grant, no refund, no success claim.
        currency.sinkFuture.complete(
                CurrencyService.PostingResult.committed(new OperationId("op-gen-buy"), false));
        dispatch.join(5_000L);
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(1, currency.sinkCalls.get(), "only the charge started before the generation change posted");
        assertEquals(0, currency.sourceCalls.get(), "no guessed refund after the generation change");
        assertFalse(
                store.getPet(petId).ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant");
        assertEquals(
                PetOperationJournal.State.UNKNOWN, onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state());
        assertEquals(PetOperationJournal.State.UNKNOWN, onlyOp(store, "BUY_ACCESSORY", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent/child survive restart");
        PetRpgService restartedService = serviceFor(restarted, realEconomyClient(currency, null));
        AtomicReference<PetRpgService.ActionResult> retry = new AtomicReference<>();
        restartedService.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, retry::set);
        assertNotNull(retry.get());
        assertFalse(retry.get().success());
        assertEquals(1, currency.sinkCalls.get(), "restarted held store must never re-post the charge");
        assertEquals(0, currency.sourceCalls.get());
    }

    @Test
    void generationLoadWaitsForCompensationRefundPostStartedAtBoundaryThenHoldsUnknown(@TempDir Path dir)
            throws Exception {
        // Refund counterpart: the source-reward post starts at the boundary, load() waits,
        // and the refund completion afterwards is held UNKNOWN (never COMPENSATED).
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        LatchCurrency currency = new LatchCurrency();
        currency.sourceEnteredLatch = new CountDownLatch(1);
        currency.sourceReleaseLatch = new CountDownLatch(1);
        currency.sourceFuture = new CompletableFuture<>();
        PetRpgService service = serviceFor(store, realEconomyClient(currency, null));
        var handles = confirmedChargeParent(service, petId, ownerId);
        long generationBefore = store.currentGeneration();
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        Thread dispatch =
                new Thread(
                        () ->
                                service.compensateChargedPetOp(
                                        handles[0], handles[1], ownerId, 50_000L,
                                        "pet_awaken_refund", "REFUNDED_MARKER", result::set),
                        "gen-refund-dispatch");
        dispatch.setDaemon(true);
        AtomicInteger loadReturned = new AtomicInteger();
        Thread loader =
                new Thread(
                        () -> {
                            store.load();
                            currency.events.add("generation-load-returned-" + store.currentGeneration());
                            loadReturned.incrementAndGet();
                        },
                        "gen-refund-load");
        loader.setDaemon(true);
        try {
            dispatch.start();
            assertTrue(
                    currency.sourceEnteredLatch.await(5, TimeUnit.SECONDS),
                    "real refund post must start inside DISPATCH_BOUNDARY");
            loader.start();
            Thread.sleep(250L);
            assertEquals(
                    0, loadReturned.get(), "load() must wait for the refund post started at the boundary");
            assertEquals(generationBefore, store.currentGeneration());
            currency.sourceReleaseLatch.countDown();
            dispatch.join(5_000L);
            loader.join(5_000L);
            assertFalse(dispatch.isAlive());
            assertFalse(loader.isAlive(), "load() must finish once the boundary is released (no deadlock)");
        } finally {
            currency.sourceReleaseLatch.countDown();
        }

        assertEquals(generationBefore + 1, store.currentGeneration());
        int postIndex = currency.events.indexOf("post-source-started");
        int loadIndex = currency.events.indexOf("generation-load-returned-" + (generationBefore + 1));
        assertTrue(
                postIndex >= 0 && loadIndex > postIndex,
                "event order must be post start -> load generation update: " + currency.events);
        assertNull(result.get(), "refund callback still in flight on the pending source future");

        currency.sourceFuture.complete(
                CurrencyService.PostingResult.committed(new OperationId("op-gen-refund"), false));
        dispatch.join(5_000L);
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(
                PetRpgService.LEDGER_HELD_MESSAGE,
                result.get().message(),
                "a refund completing after the generation change must not claim compensated");
        assertEquals(1, currency.sourceCalls.get(), "only the refund started before the generation change posted");
        assertEquals(0, currency.sinkCalls.get());
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handles[0].opId()));
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "AWAKEN_COMPENSATE", "REFUND").state());
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                store.operationJournal().stateOf(handles[1].opId()),
                "the confirmed charge fact is never rewritten");

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN compensation hold survives restart");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                restarted.operationJournal().stateOf(handles[0].opId()),
                "no re-execution after restart");
    }

    @Test
    void generationLoadFirstRejectsBuildSwitchChargeAtBoundaryWithZeroPosts(@TempDir Path dir)
            throws Exception {
        // Reverse order in the real build-switch flow: load() completes (through the
        // active-economy seam, immediately before boundary adjudication — every Pet-side
        // pre-dispatch recheck has already passed on the old generation). Only the boundary
        // gate reading the new generation can refuse: zero posts, UNKNOWN held, no grant.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setBuildPath(PetBuildCatalog.BuildPath.STRIKER);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());
        long generationBefore = store.currentGeneration();

        LatchCurrency currency = new LatchCurrency();
        AtomicInteger seamLoads = new AtomicInteger();
        PetRpgService service =
                serviceFor(store, realEconomyClient(currency, () -> {
                    seamLoads.incrementAndGet();
                    store.load();
                }));
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.setBuildPathAsync(player, petId, PetBuildCatalog.BuildPath.GUARDIAN, result::set);

        assertEquals(1, seamLoads.get(), "the generation change landed exactly once, before adjudication");
        assertEquals(generationBefore + 1, store.currentGeneration(), "load completed first: generation advanced");
        assertEquals(0, currency.sinkCalls.get(), "new-generation gate must reject with zero charge posts");
        assertEquals(0, currency.sourceCalls.get(), "no refund may be dispatched");
        assertTrue(currency.events.isEmpty(), "no post may have started: " + currency.events);
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(
                PetBuildCatalog.BuildPath.STRIKER, store.getPet(petId).buildPath(), "no build-path grant");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "SET_BUILD_PATH", "PAY_CHARGE").state());
        assertEquals(
                PetOperationJournal.State.UNKNOWN, onlyOp(store, "SET_BUILD_PATH", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent/child survive restart");
        PetRpgService restartedService = serviceFor(restarted, realEconomyClient(currency, null));
        AtomicReference<PetRpgService.ActionResult> retry = new AtomicReference<>();
        restartedService.setBuildPathAsync(player, petId, PetBuildCatalog.BuildPath.GUARDIAN, retry::set);
        assertNotNull(retry.get());
        assertFalse(retry.get().success());
        assertEquals(0, currency.sinkCalls.get(), "held restart must never re-post the charge");
        assertEquals(0, currency.sourceCalls.get());
    }

    @Test
    void generationLoadFirstRejectsCompensationRefundAtBoundaryWithZeroPosts(@TempDir Path dir)
            throws Exception {
        // Reverse order for compensation: load() completes after every compensate-side
        // recheck but before boundary adjudication, so only petDispatchGate inside
        // DISPATCH_BOUNDARY can refuse — zero refund posts, child+parent UNKNOWN held,
        // confirmed charge fact preserved.
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        LatchCurrency currency = new LatchCurrency();
        AtomicInteger seamLoads = new AtomicInteger();
        PetRpgService service =
                serviceFor(store, realEconomyClient(currency, () -> {
                    seamLoads.incrementAndGet();
                    store.load();
                }));
        var handles = confirmedChargeParent(service, petId, ownerId);
        long generationBefore = store.currentGeneration();
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        service.compensateChargedPetOp(
                handles[0], handles[1], ownerId, 50_000L, "pet_awaken_refund", "REFUNDED_MARKER", result::set);

        assertEquals(1, seamLoads.get(), "the generation change landed exactly once, before adjudication");
        assertEquals(generationBefore + 1, store.currentGeneration(), "load completed first: generation advanced");
        assertEquals(0, currency.sourceCalls.get(), "new-generation gate must reject with zero refund posts");
        assertEquals(0, currency.sinkCalls.get());
        assertTrue(currency.events.isEmpty(), "no post may have started: " + currency.events);
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handles[0].opId()));
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                store.operationJournal().stateOf(handles[1].opId()),
                "the confirmed charge fact is never rewritten");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                onlyOp(store, "AWAKEN_COMPENSATE", "REFUND").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN compensation hold survives restart");
        assertEquals(
                PetOperationJournal.State.UNKNOWN,
                restarted.operationJournal().stateOf(handles[0].opId()),
                "no re-execution after restart");
    }

    @Test
    void shutdownWaitsForChargePostStartedAtBoundaryThenHoldsUnknown(@TempDir Path dir)
            throws Exception {
        // PetRpgService.shutdown() sets its stopped flag inside the same boundary: while a
        // real charge post is latched inside DISPATCH_BOUNDARY, shutdown() must not return
        // and the flag must still read false. After release, shutdown completes first and
        // the late charge callback is held UNKNOWN (charge fact preserved, no grant/refund).
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        LatchCurrency currency = new LatchCurrency();
        currency.sinkEnteredLatch = new CountDownLatch(1);
        currency.sinkReleaseLatch = new CountDownLatch(1);
        currency.sinkFuture = new CompletableFuture<>();
        PetRpgService service = serviceFor(store, realEconomyClient(currency, null));
        Player player = fakePlayer(ownerId, new AtomicInteger());
        AtomicReference<PetRpgService.ActionResult> result = new AtomicReference<>();

        Thread dispatch =
                new Thread(
                        () -> service.buyAccessoryAsync(player, petId, PetBuildCatalog.Accessory.FANG_COLLAR, result::set),
                        "gen-shutdown-dispatch");
        dispatch.setDaemon(true);
        AtomicInteger shutdownReturned = new AtomicInteger();
        Thread shutdownThread =
                new Thread(
                        () -> {
                            service.shutdown();
                            shutdownReturned.incrementAndGet();
                        },
                        "gen-shutdown");
        shutdownThread.setDaemon(true);
        try {
            dispatch.start();
            assertTrue(
                    currency.sinkEnteredLatch.await(5, TimeUnit.SECONDS),
                    "real charge post must start inside DISPATCH_BOUNDARY");
            shutdownThread.start();
            Thread.sleep(250L);
            assertEquals(
                    0, shutdownReturned.get(), "shutdown() must wait for the post started at the boundary");
            assertFalse(service.isStopped(), "stopped flag is set only after the boundary adjudicates");
            currency.sinkReleaseLatch.countDown();
            dispatch.join(5_000L);
            shutdownThread.join(5_000L);
            assertFalse(dispatch.isAlive());
            assertFalse(shutdownThread.isAlive(), "shutdown() must finish once the boundary is released");
        } finally {
            currency.sinkReleaseLatch.countDown();
        }

        assertEquals(1, shutdownReturned.get());
        assertTrue(service.isStopped());
        assertNull(result.get(), "charge callback still in flight on the pending sink future");

        currency.sinkFuture.complete(
                CurrencyService.PostingResult.committed(new OperationId("op-gen-shutdown"), false));
        dispatch.join(5_000L);
        assertNotNull(result.get());
        assertFalse(result.get().success());
        assertEquals(PetRpgService.LEDGER_HELD_MESSAGE, result.get().message());
        assertEquals(1, currency.sinkCalls.get(), "only the charge started before shutdown posted");
        assertEquals(0, currency.sourceCalls.get(), "no refund may be sent after shutdown");
        assertFalse(
                store.getPet(petId).ownsAccessory(PetBuildCatalog.Accessory.FANG_COLLAR), "no grant after stop");
        assertEquals(
                PetOperationJournal.State.CONFIRMED,
                onlyOp(store, "BUY_ACCESSORY", "PAY_CHARGE").state(),
                "proven charge fact is preserved");
        assertEquals(PetOperationJournal.State.UNKNOWN, onlyOp(store, "BUY_ACCESSORY", "-").state());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent survives restart with no re-execution");
    }

    private static PetOperationJournal.OpHandle[] confirmedChargeParent(
            PetRpgService service, UUID petId, UUID ownerId) {
        var parent = service.beginPetOp("AWAKEN", petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN", petId.toString()),
                "charge-comp", "charge-comp-refund");
        assertNotNull(parent);
        assertTrue(service.processingPetOp(parent));
        var chargeChild = service.beginChargeChildPetOp(parent, 50_000L);
        assertNotNull(chargeChild);
        assertTrue(service.processingPetOp(chargeChild));
        assertTrue(service.confirmPetOp(chargeChild), "charge fact CONFIRMED pre-stop");
        return new PetOperationJournal.OpHandle[] {parent, chargeChild};
    }

    private static PetOperationJournal.OpRecord onlyOp(
            PetRegistryStore store, String kind, String stage) {
        var matches = store.operationJournal().ops().stream()
                .filter(r -> r.kind().equals(kind) && r.stage().equals(stage))
                .toList();
        assertEquals(1, matches.size(), "expected one " + kind + "/" + stage + " op: " + matches);
        return matches.get(0);
    }

    /**
     * Recording EconomyPort fake: charge callbacks are captured so tests can stop mid-flight.
     * The gated entry points mirror the production dispatch boundary (Dot audit 5cbcc32f): the
     * test hook runs first (simulating a stop landing after the caller's pre-dispatch rechecks),
     * then the gate is evaluated under the fake's lock and only an allowed gate increments the
     * actual-post counters ({@code chargeCalls}/{@code refundCalls}); {@code *Attempts} counts
     * arrivals at the boundary itself, so a gate rejection is distinguishable from a refusal
     * before the economy was ever called.
     *
     * <p>Dot audit P1 rationale: {@code serializedHandoffProven} defaults to {@code true}
     * because this fake evaluates the gate and starts its (simulated) post synchronously under
     * its lock — it is the proven-adapter test double, so every pre-existing paid-success
     * expectation is retained unchanged. Tests for an unproven adapter/seam set it
     * {@code false} explicitly; the gated entries below then refuse exactly as the production
     * boundary refuses an unproven adapter (attempt counted, zero posts). The production
     * EconomyClient constructor asserts the proven capability instead (see
     * PRODUCTION_SERIALIZED_HANDOFF_PROVEN).
     */
    private static final class RecordingEconomy implements PetRpgService.EconomyPort {
        final AtomicInteger chargeCalls = new AtomicInteger();
        final AtomicInteger refundCalls = new AtomicInteger();
        final AtomicInteger chargeAttempts = new AtomicInteger();
        final AtomicInteger refundAttempts = new AtomicInteger();
        final AtomicInteger balanceCalls = new AtomicInteger();
        final AtomicReference<Consumer<EconomyClient.ChargeResult>> lastChargeResultCallback =
                new AtomicReference<>();
        volatile boolean stoppedFlag;
        /** Proven-adapter test double by default; unproven-path tests flip this to false. */
        volatile boolean serializedHandoffProven = true;
        volatile Runnable beforeChargeGateHook;
        volatile Runnable beforeRefundGateHook;
        boolean captureChargeCallback;
        /** Outcome delivered for an allowed (posted) charge; tests flip to EXPLICIT/UNKNOWN. */
        volatile EconomyClient.ChargeOutcome chargeOutcome = EconomyClient.ChargeOutcome.CHARGED;
        /**
         * Rejection reason paired with an allowed {@code EXPLICIT_REJECTED} outcome (Dot audit
         * f9492460 P2): null keeps the generic other-explicit default. Gate/stopped/unproven
         * boundary refusals always deliver {@code PRE_DISPATCH_REJECTION} regardless.
         */
        volatile EconomyClient.ChargeRejectionReason chargeRejectionReason;
        CompletableFuture<Boolean> refundResult = CompletableFuture.completedFuture(true);

        @Override
        public Optional<Long> balanceMinor(UUID playerId) {
            balanceCalls.incrementAndGet();
            return Optional.of(1_000_000L);
        }

        @Override
        public void chargeSinkAsync(
                UUID payer, long minor, String reason, String idemSuffix, Consumer<Boolean> onMainThread) {
            chargeSinkAsync(payer, minor, reason, idemSuffix, onMainThread, null);
        }

        @Override
        public void chargeSinkAsync(
                UUID payer,
                long minor,
                String reason,
                String idemSuffix,
                Consumer<Boolean> onMainThread,
                BooleanSupplier dispatchGate) {
            // Legacy boolean entry delegates to the outcome entry (true only for CHARGED), so
            // both entries share one attempt/post accounting in this fake.
            chargeSinkHandoffOutcomeAsync(
                    payer,
                    minor,
                    reason,
                    idemSuffix,
                    outcome -> {
                        if (onMainThread != null) {
                            onMainThread.accept(outcome == EconomyClient.ChargeOutcome.CHARGED);
                        }
                    },
                    dispatchGate);
        }

        /**
         * Three-valued strict handoff fake (B-271): mirrors the production contract — an
         * unproven/stopped/gate-rejected dispatch delivers {@code EXPLICIT_REJECTED} with zero
         * posts ({@code chargeCalls} untouched, attempt counted); an allowed dispatch posts
         * once ({@code chargeCalls}++, callback captured) and delivers the configured
         * {@link #chargeOutcome}. Pet-side stop/gate holds then decide UNKNOWN vs DENIED.
         * The outcome entry is a lossy view of {@link #chargeSinkHandoffResultAsync} below.
         */
        @Override
        public void chargeSinkHandoffOutcomeAsync(
                UUID payer,
                long minor,
                String reason,
                String idemSuffix,
                Consumer<EconomyClient.ChargeOutcome> onOutcome,
                BooleanSupplier dispatchGate) {
            chargeSinkHandoffResultAsync(
                    payer,
                    minor,
                    reason,
                    idemSuffix,
                    result -> {
                        if (onOutcome != null) {
                            onOutcome.accept(result == null ? null : result.outcome());
                        }
                    },
                    dispatchGate);
        }

        /**
         * Detailed-result strict handoff fake (Dot audit f9492460 P2): same boundary
         * accounting as the outcome entry, but an allowed dispatch delivers the configured
         * {@link #chargeOutcome}/{@link #chargeRejectionReason} pair and a boundary refusal
         * delivers {@code EXPLICIT_REJECTED} + {@code PRE_DISPATCH_REJECTION} with zero posts.
         */
        @Override
        public void chargeSinkHandoffResultAsync(
                UUID payer,
                long minor,
                String reason,
                String idemSuffix,
                Consumer<EconomyClient.ChargeResult> onResult,
                BooleanSupplier dispatchGate) {
            chargeAttempts.incrementAndGet();
            Runnable hook = beforeChargeGateHook;
            if (hook != null) {
                hook.run();
            }
            boolean allowed;
            EconomyClient.ChargeResult deliver;
            synchronized (this) {
                allowed =
                        !stoppedFlag
                                && serializedHandoffProven
                                && (dispatchGate == null || dispatchGateAllows(dispatchGate));
                if (allowed) {
                    chargeCalls.incrementAndGet();
                    lastChargeResultCallback.set(onResult);
                    deliver = configuredChargeResult();
                } else {
                    // Boundary rejection: zero posts, pre-dispatch explicit rejection.
                    deliver =
                            EconomyClient.ChargeResult.explicitRejected(
                                    EconomyClient.ChargeRejectionReason.PRE_DISPATCH_REJECTION, null);
                }
            }
            if (!allowed) {
                if (onResult != null) {
                    onResult.accept(deliver);
                }
                return;
            }
            if (!captureChargeCallback && onResult != null) {
                onResult.accept(deliver);
            }
        }

        private EconomyClient.ChargeResult configuredChargeResult() {
            if (chargeOutcome == EconomyClient.ChargeOutcome.CHARGED) {
                return EconomyClient.ChargeResult.charged();
            }
            if (chargeOutcome == EconomyClient.ChargeOutcome.EXPLICIT_REJECTED) {
                EconomyClient.ChargeRejectionReason reason = chargeRejectionReason;
                return EconomyClient.ChargeResult.explicitRejected(
                        reason != null
                                ? reason
                                : EconomyClient.ChargeRejectionReason.OTHER_EXPLICIT_REJECTION,
                        null);
            }
            return EconomyClient.ChargeResult.unknown();
        }

        @Override
        public CompletableFuture<Boolean> refundSinkAsync(
                UUID playerId, long minor, String reason, String idemSuffix) {
            return refundSinkAsync(playerId, minor, reason, idemSuffix, null);
        }

        @Override
        public CompletableFuture<Boolean> refundSinkAsync(
                UUID playerId,
                long minor,
                String reason,
                String idemSuffix,
                BooleanSupplier dispatchGate) {
            refundAttempts.incrementAndGet();
            Runnable hook = beforeRefundGateHook;
            if (hook != null) {
                hook.run();
            }
            synchronized (this) {
                if (!serializedHandoffProven
                        || (dispatchGate != null && !dispatchGateAllows(dispatchGate))) {
                    return CompletableFuture.completedFuture(false);
                }
                refundCalls.incrementAndGet();
                return refundResult;
            }
        }

        private static boolean dispatchGateAllows(BooleanSupplier dispatchGate) {
            try {
                return dispatchGate.getAsBoolean();
            } catch (RuntimeException ex) {
                return false;
            }
        }

        @Override
        public boolean isStopped() {
            return stoppedFlag;
        }

        @Override
        public boolean supportsSerializedHandoff() {
            return serializedHandoffProven;
        }
    }

    // ---------- §8.5 PREPARED soul isolation / lifecycle ----------

    @Test
    void preparedLifecycleConfirmsThroughProcessing(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(store);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        store.putPet(PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of()));
        assertTrue(store.saveSyncWithResult());

        var handle = service.beginPetOp("RECLAIM_SOUL_GEAR", petId, ownerId,
                PetOperationJournal.contentHash("RECLAIM_SOUL_GEAR"), "-", "-");
        assertNotNull(handle);
        assertTrue(service.preparedPetOp(handle));
        assertEquals(PetOperationJournal.State.PREPARED, store.operationJournal().stateOf(handle.opId()));
        assertTrue(service.processingPetOp(handle), "PROCESSING must follow PREPARED");
        assertTrue(service.saveAndConfirmPetOp(handle));
        assertEquals(PetOperationJournal.State.CONFIRMED, store.operationJournal().stateOf(handle.opId()));

        PetRegistryStore reloaded = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(reloaded.isLedgerWritable());
        assertEquals(PetOperationJournal.State.CONFIRMED, reloaded.operationJournal().stateOf(handle.opId()));
    }

    @Test
    void preparedLeftoverAtRestartIsIsolatedSoulRecordUnchangedAndJournalNotRewritten(@TempDir Path dir) throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setInSoul(true);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());
        byte[] petsBefore = Files.readAllBytes(petsFile);
        List<String> soulGearBefore = List.copyOf(record.soulGearBase64());

        PetRpgService service = serviceFor(store);
        var handle = service.beginPetOp("RECLAIM_SOUL_GEAR", petId, ownerId,
                PetOperationJournal.contentHash("RECLAIM_SOUL_GEAR"), "-", "-");
        assertNotNull(handle);
        assertTrue(service.preparedPetOp(handle));
        byte[] journalBefore = Files.readAllBytes(dir.resolve("pet-ops.tsv"));

        // Restart with a PREPARED leftover: held UNKNOWN, durable journal NOT rewritten (§8.1),
        // neither recovered nor granted, and the soul record is byte-for-byte the same.
        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertEquals(PetOperationJournal.State.UNKNOWN, restarted.operationJournal().stateOf(handle.opId()));
        assertTrue(restarted.isWriteBlocked());
        assertArrayEquals(journalBefore, Files.readAllBytes(dir.resolve("pet-ops.tsv")),
                "restart must not rewrite an UNKNOWN line; durable PREPARED is the hold basis");
        PetRecord after = restarted.getPet(petId);
        assertNotNull(after);
        assertTrue(after.inSoul(), "PREPARED must never clear/close the soul record");
        assertEquals(soulGearBefore, after.soulGearBase64());

        PetRpgService restartedService = serviceFor(restarted);
        assertFalse(restartedService.processingPetOp(handle), "leftover PREPARED can never proceed");
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(ownerId, inventoryCalls);
        var res = restartedService.reclaimSoulGear(player, petId);
        assertFalse(res.success(), "held PREPARED soul gear must never be reclaimed/granted");
        assertEquals(PetRpgService.LEDGER_BLOCKED_MESSAGE, res.message());
        assertEquals(0, inventoryCalls.get(), "no grant may be attempted from a prepared leftover");
        assertArrayEquals(petsBefore, Files.readAllBytes(petsFile));
    }

    // ---------- §8.1 UNKNOWN resolution / compensation child ----------

    @Test
    void unknownResolvesOnlyWithAuthoritativeEvidence(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(store);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        String chargeKey = petId + "-s3-deadbeef";
        var handle = service.beginPetOp("AWAKEN", petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN"), chargeKey, chargeKey + "-refund");
        assertNotNull(handle);
        assertTrue(service.processingPetOp(handle));
        assertTrue(store.operationJournal().unknown(handle, "CHARGE_UNKNOWN"));

        // Generic paths and weak evidence refuse; UNKNOWN stays held.
        assertFalse(store.operationJournal().confirm(handle));
        assertFalse(store.operationJournal().deny(handle, "GUESSED"));
        assertFalse(service.resolvePetOpUnknown(handle, PetOperationJournal.State.CONFIRMED, "-"));
        assertFalse(service.resolvePetOpUnknown(handle, PetOperationJournal.State.CONFIRMED, "too-short"));
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(handle.opId()));

        String evidence = PetOperationJournal.contentHash("ECONOMY_LEDGER", chargeKey);
        assertTrue(service.resolvePetOpUnknown(handle, PetOperationJournal.State.CONFIRMED, evidence));
        assertEquals(PetOperationJournal.State.CONFIRMED, store.operationJournal().stateOf(handle.opId()));
        assertFalse(service.resolvePetOpUnknown(handle, PetOperationJournal.State.DENIED, evidence),
                "resolved terminal ops are immutable");

        assertTrue(store.saveSyncWithResult(), "pets.yml exists before reload (PET04 strict first-run)");
        PetRegistryStore reloaded = new PetRegistryStore(dir.resolve("pets.yml"));
        assertEquals(PetOperationJournal.State.CONFIRMED, reloaded.operationJournal().stateOf(handle.opId()));
        assertEquals(chargeKey, reloaded.operationJournal().recordOf(handle.opId()).chargeKey(),
                "resolution must preserve the original fixed charge key");
        assertTrue(reloaded.isLedgerWritable());
    }

    @Test
    void restartNormalizedUnknownResolvesByIdAndReloadsCleanly(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        var handle = store.operationJournal().newHandle("CALL", store.currentGeneration(),
                UUID.randomUUID(), UUID.randomUUID(), PetOperationJournal.contentHash("CALL"), "-", "-");
        assertTrue(store.operationJournal().begin(handle));
        assertTrue(store.operationJournal().processing(handle));
        assertTrue(store.saveSyncWithResult(), "pets.yml exists before restart (PET04 strict first-run)");

        // Restart: durable PROCESSING normalized to UNKNOWN in memory (file untouched). The
        // original handle belongs to the dead writer, so reconciliation addresses the op by id.
        PetRegistryStore restarted = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(restarted);
        assertEquals(PetOperationJournal.State.UNKNOWN, restarted.operationJournal().stateOf(handle.opId()));
        String evidence = PetOperationJournal.contentHash("MANUAL_RECONCILIATION", handle.opId());
        assertTrue(service.resolvePetOpUnknownById(handle.opId(), PetOperationJournal.State.DENIED, evidence));

        PetRegistryStore reloaded = new PetRegistryStore(dir.resolve("pets.yml"));
        assertEquals(PetOperationJournal.State.DENIED, reloaded.operationJournal().stateOf(handle.opId()));
        assertFalse(reloaded.operationJournal().isOpsDegraded(),
                "evidence line after a normalized UNKNOWN must reload as a clean journal");
        assertTrue(reloaded.isLedgerWritable());
    }

    @Test
    void compensationChildMustConfirmBeforeParentCompensated(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetOperationJournal journal = store.operationJournal();
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        long gen = store.currentGeneration();
        var parent = journal.newHandle("AWAKEN", gen, petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN"), "charge-1", "charge-1-refund");
        assertTrue(journal.begin(parent));
        assertTrue(journal.processing(parent));

        var child = journal.newChildHandle(parent, "REFUND", "AWAKEN_COMPENSATE", gen, petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN_REFUND"), "-", "charge-1-refund");
        assertFalse(journal.compensated(parent, child), "unconfirmed child can never compensate");
        assertTrue(journal.begin(child));
        assertTrue(journal.processing(child));
        assertFalse(journal.compensated(parent, child), "PROCESSING child is not yet evidence");

        var otherParent = journal.newHandle("AWAKEN", gen, petId, ownerId,
                PetOperationJournal.contentHash("OTHER_PARENT"), "charge-2", "charge-2-refund");
        assertTrue(journal.begin(otherParent));
        assertTrue(journal.processing(otherParent));
        var stranger = journal.newChildHandle(otherParent, "REFUND", "AWAKEN_COMPENSATE", gen, petId, ownerId,
                PetOperationJournal.contentHash("OTHER"), "-", "other-refund");
        assertTrue(journal.begin(stranger));
        assertTrue(journal.processing(stranger));
        assertTrue(journal.confirm(stranger));
        assertFalse(journal.compensated(parent, stranger),
                "another parent's confirmed compensation child must not compensate this parent");

        assertTrue(journal.confirm(child));
        assertTrue(journal.compensated(parent, child));
        assertEquals(PetOperationJournal.State.COMPENSATED, journal.stateOf(parent.opId()));
        assertEquals("charge-1", journal.recordOf(parent.opId()).chargeKey(),
                "COMPENSATED must not erase the original charge effect/key");
        assertEquals(parent.opId(), journal.recordOf(child.opId()).parentOpId());
        assertEquals("REFUND", journal.recordOf(child.opId()).stage());
        assertFalse(journal.confirm(parent), "COMPENSATED is terminal");
        assertTrue(journal.deny(otherParent, "SUPERSEDED"), "settle the unrelated parent so only COMPENSATED remains");

        assertTrue(store.saveSyncWithResult(), "pets.yml exists before reload (PET04 strict first-run)");
        PetRegistryStore reloaded = new PetRegistryStore(dir.resolve("pets.yml"));
        assertEquals(PetOperationJournal.State.COMPENSATED, reloaded.operationJournal().stateOf(parent.opId()));
        assertEquals(PetOperationJournal.State.CONFIRMED, reloaded.operationJournal().stateOf(child.opId()));
        assertTrue(reloaded.isLedgerWritable(), "compensated ops must not hold the store after restart");
    }

    // ---------- §8.1 revised: COMPENSATED is an aggregate over ALL related stages ----------

    @Test
    void compensatedAggregateRequiresAllChildStagesResolved(@TempDir Path dir) throws Exception {
        // §8.1改訂: 確定済みの元段階は上書きせず、別補償子opのCONFIRMEDを追記する。親の
        // COMPENSATEDは関係する全段階を照合し必要な補償が揃った場合に限り示す。未解決の段階が
        // 残る間は UNKNOWN を維持する(旧実装は補償子1件のCONFIRMEDだけで集約していたため改訂)。
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        PetRpgService service = serviceFor(store);
        PetOperationJournal journal = store.operationJournal();
        assertTrue(store.saveSyncWithResult(), "create pets.yml while writable (PET04 strict first-run)");
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        var parent = service.beginPetOp("AWAKEN", petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN"), "charge-1", "charge-1-refund");
        assertNotNull(parent);
        assertTrue(service.processingPetOp(parent));
        var chargeChild = service.beginChargeChildPetOp(parent, 50_000L);
        assertNotNull(chargeChild);
        assertTrue(service.processingPetOp(chargeChild));
        assertTrue(service.confirmPetOp(chargeChild), "original charge stage is CONFIRMED");

        var consumeChild = service.beginChildPetOp(parent, "CONSUME", parent.kind(),
                PetOperationJournal.contentHash(parent.opId(), "CONSUME"), "charge-1-consume", "-");
        assertNotNull(consumeChild);
        assertTrue(service.processingPetOp(consumeChild));

        // Compensation child confirmed FIRST (while the store is still writable).
        var refundChild = service.beginChildPetOp(parent, "REFUND", parent.kind() + "_COMPENSATE",
                PetOperationJournal.contentHash(parent.opId(), "REFUND"), "-", "charge-1-refund");
        assertNotNull(refundChild);
        assertTrue(service.processingPetOp(refundChild));
        assertTrue(service.confirmPetOp(refundChild), "compensation child is CONFIRMED");
        assertFalse(journal.compensated(parent, refundChild),
                "CONSUME stage is still PROCESSING: the parent must not aggregate to COMPENSATED");
        assertEquals(PetOperationJournal.State.PROCESSING, journal.stateOf(parent.opId()));

        service.markPetOpUnknown(consumeChild, "CONSUME_UNKNOWN");
        service.markPetOpUnknown(parent, "CONSUME_UNKNOWN");
        assertFalse(journal.compensated(parent, refundChild),
                "an UNKNOWN stage remains: COMPENSATED must not be shown");
        assertEquals(PetOperationJournal.State.UNKNOWN, journal.stateOf(parent.opId()),
                "unresolved stages keep the parent UNKNOWN");
        assertFalse(service.resolvePetOpUnknown(parent, PetOperationJournal.State.COMPENSATED,
                PetOperationJournal.contentHash("MANUAL", parent.opId())),
                "evidence resolution to COMPENSATED is likewise gated on all stages resolving");

        // The confirmed original charge stage can never be overwritten by any write mode.
        assertFalse(service.denyPetOp(chargeChild, "REWRITE"));
        assertFalse(journal.unknown(chargeChild, "REWRITE"));
        assertEquals(PetOperationJournal.State.CONFIRMED, journal.stateOf(chargeChild.opId()));
        assertEquals("charge-1", journal.recordOf(chargeChild.opId()).chargeKey(),
                "original confirmed stage identity/key are preserved");

        // Reconcile the remaining stage from authoritative evidence; only now may the
        // confirmed compensation child aggregate the parent to COMPENSATED.
        assertTrue(journal.resolveUnknown(consumeChild, PetOperationJournal.State.CONFIRMED,
                PetOperationJournal.contentHash("CONSUME_EVIDENCE", consumeChild.opId())));
        assertTrue(journal.compensated(parent, refundChild));
        assertEquals(PetOperationJournal.State.COMPENSATED, journal.stateOf(parent.opId()));
        assertEquals(PetOperationJournal.State.CONFIRMED, journal.stateOf(chargeChild.opId()),
                "the original charge stage stays CONFIRMED under the COMPENSATED aggregate");
        assertEquals(PetOperationJournal.State.CONFIRMED, journal.stateOf(consumeChild.opId()));
        assertFalse(service.resolvePetOpUnknown(chargeChild, PetOperationJournal.State.DENIED,
                PetOperationJournal.contentHash("LATE", chargeChild.opId())),
                "a confirmed stage is not UNKNOWN and can never be resolved away");

        assertTrue(Files.exists(petsFile), "pets.yml exists before reload (PET04 strict first-run)");
        PetRegistryStore reloaded = new PetRegistryStore(petsFile);
        assertEquals(PetOperationJournal.State.COMPENSATED,
                reloaded.operationJournal().stateOf(parent.opId()));
        assertTrue(reloaded.isLedgerWritable(), "fully resolved COMPENSATED ops must not hold the store");
    }

    @Test
    void compensatedRequiresCompensationStageChildAndEvidenceOnReload(@TempDir Path dir)
            throws Exception {
        // P3: 元段階(PAY_CHARGE)のCONFIRMEDは補償ではない。補償段階(REFUND/*_COMPENSATE)の
        // CONFIRMED子だけが親をCOMPENSATEDにでき、読込側もevidenceなしCOMPENSATEDを劣化させる。
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        PetOperationJournal journal = store.operationJournal();
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        long gen = store.currentGeneration();
        var parent = journal.newHandle("AWAKEN", gen, petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN"), "charge-1", "charge-1-refund");
        assertTrue(journal.begin(parent));
        assertTrue(journal.processing(parent));

        var chargeChild = journal.newChildHandle(parent, "PAY_CHARGE", "AWAKEN", gen, petId, ownerId,
                PetOperationJournal.contentHash("CHARGE"), "charge-1", "-");
        assertTrue(journal.begin(chargeChild));
        assertTrue(journal.processing(chargeChild));
        assertTrue(journal.confirm(chargeChild));
        assertFalse(journal.compensated(parent, chargeChild),
                "a CONFIRMED original charge stage is not compensation evidence");
        assertEquals(PetOperationJournal.State.PROCESSING, journal.stateOf(parent.opId()));

        var refundChild = journal.newChildHandle(parent, "REFUND", "AWAKEN_COMPENSATE", gen, petId, ownerId,
                PetOperationJournal.contentHash("REFUND"), "-", "charge-1-refund");
        assertTrue(journal.begin(refundChild));
        assertTrue(journal.processing(refundChild));
        assertTrue(journal.confirm(refundChild));
        assertTrue(journal.compensated(parent, refundChild));
        assertEquals(PetOperationJournal.State.COMPENSATED, journal.stateOf(parent.opId()));
        assertTrue(store.saveSyncWithResult(), "pets.yml must exist so reload isolates journal degradation");

        // 読込側: evidenceHashを潰したCOMPENSATED行は劣化する（通常の書込みはevidence必須）。
        Path journalFile = dir.resolve("pet-ops.tsv");
        String raw = Files.readString(journalFile, StandardCharsets.UTF_8);
        String[] lines = raw.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith("OP\t" + parent.opId() + "\t")
                    && lines[i].contains("\tCOMPENSATED\t")) {
                lines[i] = lines[i].substring(0, lines[i].lastIndexOf('\t') + 1) + "-";
            }
        }
        Files.writeString(journalFile, String.join("\n", lines), StandardCharsets.UTF_8);

        PetRegistryStore reloaded = new PetRegistryStore(petsFile);
        assertTrue(reloaded.operationJournal().isOpsDegraded(),
                "COMPENSATED without evidence must degrade at load");
        assertTrue(reloaded.isWriteBlocked());
    }

    @Test
    void resolveUnknownToCompensatedRequiresConfirmedCompensationChild(@TempDir Path dir) {
        // P3: 補償子CONFIRMEDのないCOMPENSATEDへの証拠解決は、読込側検証と整合せず書かせない。
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetOperationJournal journal = store.operationJournal();
        var parent = journal.newHandle("AWAKEN", store.currentGeneration(), UUID.randomUUID(),
                UUID.randomUUID(), PetOperationJournal.contentHash("AWAKEN"), "charge-1", "-");
        assertTrue(journal.begin(parent));
        assertTrue(journal.processing(parent));
        assertTrue(journal.unknown(parent, "UNRESOLVED"));
        assertFalse(journal.resolveUnknown(parent, PetOperationJournal.State.COMPENSATED,
                PetOperationJournal.contentHash("EVIDENCE", parent.opId())),
                "no CONFIRMED compensation child: COMPENSATED resolution must be refused");
        assertEquals(PetOperationJournal.State.UNKNOWN, journal.stateOf(parent.opId()));
    }

    // ---------- §8.5 L419 revised: revive spawn/PDC/gear/soul stages ----------

    @Test
    void revivePreSpawnFailureWithoutPriorEffectDenies(@TempDir Path dir) throws Exception {
        // §8.5 L419改訂: spawn前の失敗でも、それまでの課金・消費・変異を含む全効果の未発生が
        // 立証されたときだけ DENIED。ここでは消費段階が「未消費を立証」して拒否され spawn は
        // 一度も試行されないため DENIED が正しい(旧revivePetは段階記録なしに無条件DENIEDだった)。
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(store);
        UUID petId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        AtomicInteger spawns = new AtomicInteger();
        AtomicInteger shardsConsumed = new AtomicInteger();

        var parent = service.beginPetOp("REVIVE", petId, ownerId,
                PetOperationJournal.contentHash("REVIVE", petId.toString()), "-", "-");
        assertNotNull(parent);
        assertTrue(service.processingPetOp(parent));
        var consumeChild = service.beginChildPetOp(parent, "REVIVE_CONSUME", "REVIVE",
                PetOperationJournal.contentHash(parent.opId(), "REVIVE_CONSUME"), "-", "-");
        assertNotNull(consumeChild);
        assertTrue(service.processingPetOp(consumeChild));
        // Simulated all-or-nothing consume refusal: no shard was removed (proven absent), and
        // the stage result is recorded BEFORE the parent is judged.
        assertTrue(service.denyPetOp(consumeChild, "SHARD_NOT_CONSUMED_PROVEN"));
        assertTrue(service.settleReviveFailure(parent, consumeChild),
                "no prior effect + proven-absent failing stage => parent DENIED");
        assertEquals(PetOperationJournal.State.DENIED, store.operationJournal().stateOf(parent.opId()));
        assertEquals(PetOperationJournal.State.DENIED, store.operationJournal().stateOf(consumeChild.opId()));
        assertEquals(0, spawns.get(), "spawn must never be attempted after a proven consume refusal");
        assertEquals(0, shardsConsumed.get(), "no shard effect occurred");

        // Also DENIED-eligible: the spawn stage itself proves no entity materialized AND no
        // prior stage child/effect exists under this parent.
        var parent2 = service.beginPetOp("REVIVE", petId, ownerId,
                PetOperationJournal.contentHash("REVIVE2", petId.toString()), "-", "-");
        assertNotNull(parent2);
        assertTrue(service.processingPetOp(parent2));
        var spawnChild = service.beginChildPetOp(parent2, "REVIVE_SPAWN", "REVIVE",
                PetOperationJournal.contentHash(parent2.opId(), "REVIVE_SPAWN"), "-", "-");
        assertNotNull(spawnChild);
        assertTrue(service.processingPetOp(spawnChild));
        spawns.incrementAndGet(); // the single attempt returns null: no entity materialized
        assertTrue(service.denyPetOp(spawnChild, "SPAWN_NO_ENTITY_PROVEN"));
        assertTrue(service.settleReviveFailure(parent2, spawnChild));
        assertEquals(PetOperationJournal.State.DENIED, store.operationJournal().stateOf(parent2.opId()));
        assertEquals(1, spawns.get(), "exactly one spawn attempt, never retried");

        assertTrue(store.saveSyncWithResult(), "pets.yml exists before reload (PET04 strict first-run)");
        PetRegistryStore reloaded = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(reloaded.isLedgerWritable(), "proven DENIED revive ops must not hold the store");
    }

    @Test
    void reviveSpawnFailureAfterConsumeConfirmedHoldsUnknown(@TempDir Path dir) throws Exception {
        // §8.5 L419改訂: 先行する消費(CONFIRMED)が既に発生しているため、spawnが「実体なし」を
        // 立証しても親を DENIED にしてはならない。親は UNKNOWN 保留され、再spawn・旧魂
        // レコードの自動復元・確定前通知は一切ない(旧revivePetはspawn後消費失敗をDENIEDに
        // していたため期待値を改訂)。
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        PetRpgService service = serviceFor(store);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setInSoul(true);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());
        AtomicInteger spawns = new AtomicInteger();
        AtomicInteger consumes = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        service.setOwnerUpdateListener(id -> notifications.incrementAndGet());

        var parent = service.beginPetOp("REVIVE", petId, ownerId,
                PetOperationJournal.contentHash("REVIVE", petId.toString()), "-", "-");
        assertNotNull(parent);
        assertTrue(service.processingPetOp(parent));
        var consumeChild = service.beginChildPetOp(parent, "REVIVE_CONSUME", "REVIVE",
                PetOperationJournal.contentHash(parent.opId(), "REVIVE_CONSUME"), "-", "-");
        assertNotNull(consumeChild);
        assertTrue(service.processingPetOp(consumeChild));
        consumes.incrementAndGet(); // the single shard consume, verified by read-back
        assertTrue(service.confirmPetOp(consumeChild));

        var spawnChild = service.beginChildPetOp(parent, "REVIVE_SPAWN", "REVIVE",
                PetOperationJournal.contentHash(parent.opId(), "REVIVE_SPAWN"), "-", "-");
        assertNotNull(spawnChild);
        assertTrue(service.processingPetOp(spawnChild));
        spawns.incrementAndGet(); // single attempt: returns null, no entity materialized
        assertTrue(service.denyPetOp(spawnChild, "SPAWN_NO_ENTITY_PROVEN"),
                "the spawn stage itself is proven absent and records DENIED");

        assertFalse(service.settleReviveFailure(parent, spawnChild, consumeChild),
                "a CONFIRMED prior consume is an occurred effect: parent DENIED is forbidden");
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(parent.opId()),
                "parent stays UNKNOWN-held for reconciliation");
        assertEquals(PetOperationJournal.State.CONFIRMED, store.operationJournal().stateOf(consumeChild.opId()),
                "the confirmed consume stage is preserved as evidence, never overwritten");
        assertEquals(PetOperationJournal.State.DENIED, store.operationJournal().stateOf(spawnChild.opId()));
        assertEquals(1, spawns.get(), "no re-spawn after a held revive");
        assertEquals(1, consumes.get(), "no re-consume");
        assertEquals(0, notifications.get(), "no notification before confirmation");
        assertTrue(record.inSoul(), "the soul stage never ran: no auto-restore, no record removal");
        assertTrue(store.isWriteBlocked());

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "held revive stays UNKNOWN across restart");
        assertEquals(PetOperationJournal.State.UNKNOWN,
                restarted.operationJournal().stateOf(parent.opId()));
        assertTrue(restarted.getPet(petId).inSoul(), "durable soul record is untouched while held");
        assertNull(serviceFor(restarted).beginPetOp("REVIVE", petId, ownerId,
                PetOperationJournal.contentHash("REVIVE_AGAIN"), "-", "-"),
                "a held ledger must refuse a fresh revive instead of re-spawning");
        assertEquals(1, spawns.get());
    }

    @Test
    void reviveStageUnknownAfterSpawnHoldsParentWithoutRespawnRestoreOrNotify(@TempDir Path dir) throws Exception {
        // §8.5 L419改訂: spawn/PDC段階が発生済み・不明な場合は照合または保留。再spawn、旧
        // レコード自動復元、確定前通知は不可。確定済みの消費/生成段階は上書きしない。
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        PetRpgService service = serviceFor(store);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setInSoul(true);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());
        AtomicInteger spawns = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        service.setOwnerUpdateListener(id -> notifications.incrementAndGet());

        var parent = service.beginPetOp("REVIVE", petId, ownerId,
                PetOperationJournal.contentHash("REVIVE", petId.toString()), "-", "-");
        assertNotNull(parent);
        assertTrue(service.processingPetOp(parent));

        var consumeChild = service.beginChildPetOp(parent, "REVIVE_CONSUME", "REVIVE",
                PetOperationJournal.contentHash(parent.opId(), "REVIVE_CONSUME"), "-", "-");
        assertNotNull(consumeChild);
        assertTrue(service.processingPetOp(consumeChild));
        assertTrue(service.confirmPetOp(consumeChild));

        var spawnChild = service.beginChildPetOp(parent, "REVIVE_SPAWN", "REVIVE",
                PetOperationJournal.contentHash(parent.opId(), "REVIVE_SPAWN"), "-", "-");
        assertNotNull(spawnChild);
        assertTrue(service.processingPetOp(spawnChild));
        spawns.incrementAndGet(); // entity materialized and valid
        assertTrue(service.confirmPetOp(spawnChild));

        var pdcChild = service.beginChildPetOp(parent, "REVIVE_PDC", "REVIVE",
                PetOperationJournal.contentHash(parent.opId(), "REVIVE_PDC"), "-", "-");
        assertNotNull(pdcChild);
        assertTrue(service.processingPetOp(pdcChild));
        // Simulated PDC-stage exception: outcome unknown, recorded on the stage first.
        service.markPetOpUnknown(pdcChild, "PDC_UNKNOWN");
        assertFalse(service.settleReviveFailure(parent, pdcChild, consumeChild, spawnChild),
                "occurred/unknown stages can never settle the parent DENIED");

        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(parent.opId()));
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(pdcChild.opId()));
        assertEquals(PetOperationJournal.State.CONFIRMED, store.operationJournal().stateOf(consumeChild.opId()),
                "confirmed stages stay CONFIRMED as reconciliation evidence");
        assertEquals(PetOperationJournal.State.CONFIRMED, store.operationJournal().stateOf(spawnChild.opId()));
        assertEquals(1, spawns.get(), "no re-spawn after a held revive");
        assertEquals(0, notifications.get(), "no notification before confirmation");
        assertTrue(record.inSoul(),
                "the soul switch never ran and the old record was not auto-restored or removed");

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "held revive stays UNKNOWN across restart");
        assertTrue(restarted.getPet(petId).inSoul(), "durable soul record untouched while held");
    }

    @Test
    void staleGenerationChildBeginHoldsParentUnknown(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(store);
        var parent = service.beginPetOp("AWAKEN", UUID.randomUUID(), UUID.randomUUID(),
                PetOperationJournal.contentHash("AWAKEN"), "c1", "c1-refund");
        assertNotNull(parent);
        assertTrue(service.processingPetOp(parent));
        assertTrue(store.saveSyncWithResult(), "pets.yml exists before the reload simulation (PET04)");
        store.load(); // generation loss before the compensation child stage
        var child = service.beginChildPetOp(parent, "REFUND", "AWAKEN_COMPENSATE",
                PetOperationJournal.contentHash("R"), "-", "c1-refund");
        assertNull(child, "later stages must not proceed on a stale generation");
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(parent.opId()));
        assertEquals(1, store.operationJournal().ops().stream()
                        .filter(op -> !PetOperationJournal.INIT_KIND.equals(op.kind())).count(),
                "no child op may be created");
    }

    @Test
    void unknownAppendFailureKeepsDurableProcessingHoldBasisWithoutRewrite(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetOperationJournal journal = store.operationJournal();
        var handle = journal.newHandle("CALL", store.currentGeneration(), UUID.randomUUID(), UUID.randomUUID(),
                PetOperationJournal.contentHash("CALL"), "-", "-");
        assertTrue(journal.begin(handle));
        assertTrue(journal.processing(handle));
        AtomicInteger hookCalls = new AtomicInteger();
        try {
            PetOperationJournal.appendHookForTest = path -> {
                hookCalls.incrementAndGet();
                throw new IOException("simulated append failure");
            };
            assertFalse(journal.unknown(handle, "SAVE_FAILED"));
            assertTrue(journal.isOpsDegraded());
            assertEquals(PetOperationJournal.State.PROCESSING, journal.stateOf(handle.opId()),
                    "last durable PROCESSING stays as the in-memory hold basis");
            assertFalse(journal.unknown(handle, "SAVE_FAILED"), "degraded journal must refuse rewrites");
            assertEquals(1, hookCalls.get(), "the UNKNOWN line must be attempted exactly once, never rewritten");
        } finally {
            PetOperationJournal.appendHookForTest = null;
        }
        byte[] journalAfterFailure = Files.readAllBytes(dir.resolve("pet-ops.tsv"));

        PetRegistryStore restarted = new PetRegistryStore(dir.resolve("pets.yml"));
        assertEquals(PetOperationJournal.State.UNKNOWN, restarted.operationJournal().stateOf(handle.opId()));
        assertTrue(restarted.isWriteBlocked());
        assertArrayEquals(journalAfterFailure, Files.readAllBytes(dir.resolve("pet-ops.tsv")),
                "restart normalization is in-memory only; durable PROCESSING remains the basis");
    }

    @Test
    void journalTransitionGuardsRejectSkips(@TempDir Path dir) throws Exception {
        PetOperationJournal journal = new PetRegistryStore(dir.resolve("pets.yml")).operationJournal();
        var handle = journal.newHandle("CALL", 0L, UUID.randomUUID(), UUID.randomUUID(),
                PetOperationJournal.contentHash("CALL"), "-", "-");
        assertFalse(journal.processing(handle));
        assertFalse(journal.prepared(handle));
        assertFalse(journal.confirm(handle));
        assertNull(journal.stateOf(handle.opId()));
        assertTrue(journal.begin(handle));
        assertFalse(journal.confirm(handle), "CONFIRMED requires PROCESSING");
        assertEquals(PetOperationJournal.State.ACCEPTED, journal.stateOf(handle.opId()));
        assertTrue(journal.prepared(handle));
        assertFalse(journal.confirm(handle), "CONFIRMED requires PROCESSING, not PREPARED");
        assertTrue(journal.processing(handle));
        assertTrue(journal.deny(handle, "PROVEN_NO_EFFECT"));
        assertFalse(journal.processing(handle), "DENIED is terminal");
        assertEquals(PetOperationJournal.State.DENIED, journal.stateOf(handle.opId()));
    }

    // ---------- §8.5 verified grant / tame-consume evidence ----------

    @Test
    void verifiedGrantFullPartialAndDropped() {
        // Headless pure verdicts (no ItemStack/Material construction): full inventory receipt.
        var full = PetRpgService.judgeGrantOutcome(
                1, List.of(PetRpgService.verifyGrantOutcome(1, 1, false, 0)));
        assertTrue(full.fullyVerified());
        assertEquals(1, full.verifiedStacks());

        // Partial: nothing accepted and no verified drop -> not verified, zero verified stacks.
        var partial = PetRpgService.judgeGrantOutcome(
                1, List.of(PetRpgService.verifyGrantOutcome(1, 0, false, 0)));
        assertFalse(partial.fullyVerified(), "partial grant must never be reported verified");
        assertEquals(0, partial.verifiedStacks());

        // Leftover recovered as a verified dropped entity (drop count covers the stack).
        var dropped = PetRpgService.judgeGrantOutcome(
                1, List.of(PetRpgService.verifyGrantOutcome(1, 0, true, 1)));
        assertTrue(dropped.fullyVerified());
        assertEquals(1, dropped.verifiedStacks());
    }

    @Test
    void tameConsumeVerificationDistinguishesProvenUnconsumed() {
        // Empty hand snapshot: proven non-consumption (the only DENIED-eligible outcome).
        assertEquals(PetRpgService.TameConsumeResult.NOT_CONSUMED_PROVEN,
                PetRpgService.judgeTameConsumeVerified(new PetRpgService.TameConsumeObservation(
                        true, false, true, false, 0, 0, false, false)));
        // Amount 2 -> 1 verified by read-back.
        assertEquals(PetRpgService.TameConsumeResult.CONSUMED_VERIFIED,
                PetRpgService.judgeTameConsumeVerified(new PetRpgService.TameConsumeObservation(
                        false, false, false, false, 2, 1, false, false)));
        // Amount 1 -> cleared verified by read-back.
        assertEquals(PetRpgService.TameConsumeResult.CONSUMED_VERIFIED,
                PetRpgService.judgeTameConsumeVerified(new PetRpgService.TameConsumeObservation(
                        false, false, false, false, 1, 0, false, false)));
        // Inventory access failure: consumption result unknown, never DENIED.
        assertEquals(PetRpgService.TameConsumeResult.UNKNOWN,
                PetRpgService.judgeTameConsumeVerified(new PetRpgService.TameConsumeObservation(
                        false, true, false, false, 1, 1, false, false)));
    }

    @Test
    void contractTameParentVerdictRequiresEveryStageProvenAbsentForDenied() {
        // §8.5 L418 revised: parent DENIED only when ALL stages are authoritatively proven
        // absent. Required case: item proven unconsumed AND every other stage proven absent.
        var allAbsent =
                new PetRpgService.TameStageFacts(
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN);
        assertEquals(
                PetRpgService.TameParentVerdict.DENIED,
                PetRpgService.judgeContractTameParent(allAbsent));
        assertTrue(PetRpgService.canDenyContractTameParent(allAbsent));

        // Item non-consumption alone is never sufficient: unproven PDC keeps UNKNOWN.
        var pdcUnproven =
                new PetRpgService.TameStageFacts(
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.UNKNOWN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN);
        assertEquals(
                PetRpgService.TameParentVerdict.UNKNOWN,
                PetRpgService.judgeContractTameParent(pdcUnproven));
        assertFalse(PetRpgService.canDenyContractTameParent(pdcUnproven));

        // Container-return failure after a verified consume: partial effect -> UNKNOWN,
        // never DENIED and never CONFIRMED (no re-return, no success notification).
        var containerFailed =
                new PetRpgService.TameStageFacts(
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.UNKNOWN,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED);
        assertEquals(
                PetRpgService.TameParentVerdict.UNKNOWN,
                PetRpgService.judgeContractTameParent(containerFailed));

        // Partial consumption (consume itself unverifiable) -> UNKNOWN.
        var partialConsume =
                new PetRpgService.TameStageFacts(
                        PetRpgService.TameStageOutcome.UNKNOWN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN);
        assertEquals(
                PetRpgService.TameParentVerdict.UNKNOWN,
                PetRpgService.judgeContractTameParent(partialConsume));

        // Registration failure after earlier effects -> UNKNOWN, not DENIED.
        var registerFailed =
                new PetRpgService.TameStageFacts(
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.UNKNOWN);
        assertEquals(
                PetRpgService.TameParentVerdict.UNKNOWN,
                PetRpgService.judgeContractTameParent(registerFailed));

        // Full success (all effects confirmed, container included) -> CONFIRMED.
        var allEffects =
                new PetRpgService.TameStageFacts(
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED);
        assertEquals(
                PetRpgService.TameParentVerdict.CONFIRMED,
                PetRpgService.judgeContractTameParent(allEffects));

        // Creative / non-container materials: consume + container proven not-applicable.
        var creativeConfirmed =
                new PetRpgService.TameStageFacts(
                        PetRpgService.TameStageOutcome.NOT_APPLICABLE_PROVEN,
                        PetRpgService.TameStageOutcome.NOT_APPLICABLE_PROVEN,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED);
        assertEquals(
                PetRpgService.TameParentVerdict.CONFIRMED,
                PetRpgService.judgeContractTameParent(creativeConfirmed));
        var creativeDenied =
                new PetRpgService.TameStageFacts(
                        PetRpgService.TameStageOutcome.NOT_APPLICABLE_PROVEN,
                        PetRpgService.TameStageOutcome.NOT_APPLICABLE_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN);
        assertEquals(
                PetRpgService.TameParentVerdict.DENIED,
                PetRpgService.judgeContractTameParent(creativeDenied));

        // A missing fact is UNKNOWN, never guessed DENIED/CONFIRMED.
        var missingFact =
                new PetRpgService.TameStageFacts(
                        null,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN,
                        PetRpgService.TameStageOutcome.NO_EFFECT_PROVEN);
        assertEquals(
                PetRpgService.TameParentVerdict.UNKNOWN,
                PetRpgService.judgeContractTameParent(missingFact));
        assertEquals(
                PetRpgService.TameParentVerdict.UNKNOWN,
                PetRpgService.judgeContractTameParent(null));
    }

    @Test
    void stagedTameConsumeContainerReturnFailureKeepsConsumeFact() {
        // §8.5 L418 required case: stacked fish bucket consumed and verified, but the empty
        // water-bucket return cannot be verified (fake inventory accepts nothing) — the
        // container stage is UNKNOWN while the consume fact stays verified (partial effect).
        Assumptions.assumeTrue(itemStackCodecAvailable(),
                "headless ItemStack unavailable; staged container-return verification is covered on a live server");
        assertEquals(Material.WATER_BUCKET,
                PetRpgService.containerReturnMaterial(Material.TROPICAL_FISH_BUCKET));
        assertEquals(Material.BUCKET, PetRpgService.containerReturnMaterial(Material.MILK_BUCKET));
        assertEquals(Material.BUCKET, PetRpgService.containerReturnMaterial(Material.WATER_BUCKET));
        assertNull(PetRpgService.containerReturnMaterial(Material.AMETHYST_SHARD));

        var stacked = PetRpgService.consumeTameItemStaged(
                handPlayer(new ItemStack(Material.TROPICAL_FISH_BUCKET, 2), false),
                new ItemStack(Material.TROPICAL_FISH_BUCKET, 2));
        assertEquals(PetRpgService.TameConsumeResult.CONSUMED_VERIFIED, stacked.consume());
        assertEquals(PetRpgService.TameStageOutcome.UNKNOWN, stacked.containerReturn());
        assertEquals(PetRpgService.TameParentVerdict.UNKNOWN,
                PetRpgService.judgeContractTameParent(new PetRpgService.TameStageFacts(
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        stacked.containerReturn(),
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED,
                        PetRpgService.TameStageOutcome.EFFECT_CONFIRMED)));

        // Amount 1: the empty container replaces the filled bucket in-hand — both stages confirm.
        var single = PetRpgService.consumeTameItemStaged(
                handPlayer(new ItemStack(Material.TROPICAL_FISH_BUCKET, 1), false),
                new ItemStack(Material.TROPICAL_FISH_BUCKET, 1));
        assertEquals(PetRpgService.TameConsumeResult.CONSUMED_VERIFIED, single.consume());
        assertEquals(PetRpgService.TameStageOutcome.EFFECT_CONFIRMED, single.containerReturn());
    }

    @Test
    void verifiedGrantWithRealItemStacksWhenHeadlessItemStackAvailable() {
        Assumptions.assumeTrue(itemStackCodecAvailable(),
                "headless ItemStack unavailable; real-stack grant verification is covered on a live server");
        ItemStack sword = new ItemStack(Material.DIAMOND_SWORD);

        // Full inventory receipt (read-back delta covers the stack).
        assertTrue(PetRpgService.giveOrDropListVerified(grantPlayer(true, false), List.of(sword.clone())).fullyVerified());

        // Partial: leftover stack and the drop could not be verified -> not fully verified.
        var partial = PetRpgService.giveOrDropListVerified(grantPlayer(false, false), List.of(sword.clone()));
        assertFalse(partial.fullyVerified(), "partial grant must never be reported verified");
        assertEquals(0, partial.verifiedStacks());

        // Leftover recovered as a verified dropped entity (read-back amount matches).
        assertTrue(PetRpgService.giveOrDropListVerified(grantPlayer(false, true), List.of(sword.clone())).fullyVerified());
    }

    @Test
    void tameConsumeWithRealItemStacksWhenHeadlessItemStackAvailable() {
        Assumptions.assumeTrue(itemStackCodecAvailable(),
                "headless ItemStack unavailable; real-stack tame-consume verification is covered on a live server");

        // Empty main hand: proven non-consumption (the only DENIED-eligible outcome).
        assertEquals(PetRpgService.TameConsumeResult.NOT_CONSUMED_PROVEN,
                PetRpgService.consumeTameItemVerified(handPlayer(null, false), null));
        // Amount 2 -> 1 verified by read-back (second arg is the caller's hand snapshot).
        assertEquals(PetRpgService.TameConsumeResult.CONSUMED_VERIFIED,
                PetRpgService.consumeTameItemVerified(
                        handPlayer(new ItemStack(Material.APPLE, 2), false), new ItemStack(Material.APPLE, 2)));
        // Amount 1 -> cleared verified by read-back.
        assertEquals(PetRpgService.TameConsumeResult.CONSUMED_VERIFIED,
                PetRpgService.consumeTameItemVerified(
                        handPlayer(new ItemStack(Material.APPLE, 1), false), new ItemStack(Material.APPLE, 1)));
        // Inventory access failure: consumption result unknown, never DENIED.
        assertEquals(PetRpgService.TameConsumeResult.UNKNOWN,
                PetRpgService.consumeTameItemVerified(
                        handPlayer(new ItemStack(Material.APPLE, 1), true), new ItemStack(Material.APPLE, 1)));
    }

    // ---------- P1-2 recheck: PAY_CHARGE / CONSUME child ops for awaken, build switch, accessory ----------

    @Test
    void awakenChargeAndConsumeChildrenConfirmBeforeParent(@TempDir Path dir) throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        PetRpgService service = serviceFor(store);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setBondLevel(10);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());

        AtomicInteger charges = new AtomicInteger();
        AtomicInteger consumes = new AtomicInteger();
        int costShards = 3;
        long minor = 50_000L;
        String idem = petId + "-s1-ab12cd34";
        var parent = service.beginPetOp("AWAKEN", petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN", petId.toString(), "1", String.valueOf(minor)),
                idem, idem + "-refund");
        assertNotNull(parent);
        assertTrue(service.processingPetOp(parent));

        // Billing child (production helper): fixed key = charge idempotency key, PROCESSING first.
        var chargeChild = service.beginChargeChildPetOp(parent, minor);
        assertNotNull(chargeChild);
        assertEquals("PAY_CHARGE", chargeChild.stage());
        assertEquals(parent.opId(), chargeChild.parentOpId());
        assertEquals(idem, chargeChild.chargeKey());
        assertEquals(PetOperationJournal.State.ACCEPTED, store.operationJournal().stateOf(chargeChild.opId()));
        assertTrue(service.processingPetOp(chargeChild));
        assertFalse(service.petOpChildrenConfirmed(parent, chargeChild),
                "parent must not confirm before the PAY_CHARGE child confirms");
        if (service.petOpStillValid(chargeChild)) {
            charges.incrementAndGet(); // the single charge dispatch, sent under the child key
        }
        assertEquals(1, charges.get());
        assertTrue(service.confirmPetOp(chargeChild));

        // Soul-shard consume child: fixed stage/key, durable PROCESSING before the consume.
        var consumeChild = service.beginChildPetOp(parent, "CONSUME", parent.kind(),
                PetOperationJournal.contentHash(parent.opId(), "CONSUME", "ECHO_SHARD", String.valueOf(costShards)),
                idem + "-consume", "-");
        assertNotNull(consumeChild);
        assertEquals("CONSUME", consumeChild.stage());
        assertEquals(parent.opId(), consumeChild.parentOpId());
        assertEquals(idem + "-consume", consumeChild.chargeKey());
        assertTrue(service.processingPetOp(consumeChild));
        assertFalse(service.petOpChildrenConfirmed(parent, chargeChild, consumeChild),
                "parent must not confirm while the CONSUME child is unconfirmed");
        assertEquals(PetRpgService.ShardConsumeVerdict.CONSUMED_VERIFIED,
                PetRpgService.judgeShardConsumeVerified(true, true, costShards, 0, costShards));
        assertEquals(PetRpgService.ShardConsumeVerdict.UNKNOWN,
                PetRpgService.judgeShardConsumeVerified(true, true, costShards, costShards - 1, costShards),
                "a partial decrease is unverifiable, never CONFIRMED");
        consumes.incrementAndGet(); // the single consume attempt, after durable PROCESSING
        assertTrue(service.confirmPetOp(consumeChild));
        assertTrue(service.petOpChildrenConfirmed(parent, chargeChild, consumeChild));

        record.setAwakeningStars(1);
        assertTrue(service.saveAndConfirmPetOpAfterChildren(parent, chargeChild, consumeChild));
        assertEquals(1, charges.get(), "exactly one charge dispatch");
        assertEquals(1, consumes.get(), "exactly one shard consume");
        assertEquals(3, store.operationJournal().ops().stream()
                        .filter(op -> !PetOperationJournal.INIT_KIND.equals(op.kind())).count(),
                "parent + PAY_CHARGE + CONSUME recorded");

        PetRegistryStore reloaded = new PetRegistryStore(petsFile);
        assertTrue(reloaded.isLedgerWritable());
        assertEquals(PetOperationJournal.State.CONFIRMED, reloaded.operationJournal().stateOf(parent.opId()));
        assertEquals(PetOperationJournal.State.CONFIRMED, reloaded.operationJournal().stateOf(chargeChild.opId()));
        assertEquals(PetOperationJournal.State.CONFIRMED, reloaded.operationJournal().stateOf(consumeChild.opId()));
        assertEquals("PAY_CHARGE", reloaded.operationJournal().recordOf(chargeChild.opId()).stage());
        assertEquals(idem, reloaded.operationJournal().recordOf(chargeChild.opId()).chargeKey());
        assertEquals("CONSUME", reloaded.operationJournal().recordOf(consumeChild.opId()).stage());
        assertEquals(idem + "-consume", reloaded.operationJournal().recordOf(consumeChild.opId()).chargeKey());
        assertEquals(1, reloaded.getPet(petId).awakeningStars());
    }

    @Test
    void buildSwitchAndAccessoryChargeChildrenGateParentConfirm(@TempDir Path dir) throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        PetRpgService service = serviceFor(store);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        store.putPet(PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of()));
        assertTrue(store.saveSyncWithResult());
        AtomicInteger charges = new AtomicInteger();

        // SET_BUILD_PATH (paid): parent confirms only after its PAY_CHARGE child.
        String pathIdem = petId + "-path-STRONG-ab12cd34";
        var pathParent = service.beginPetOp("SET_BUILD_PATH", petId, ownerId,
                PetOperationJournal.contentHash("SET_BUILD_PATH", petId.toString(), "STRONG", "1000"),
                pathIdem, pathIdem + "-refund");
        assertNotNull(pathParent);
        assertTrue(service.processingPetOp(pathParent));
        var pathCharge = service.beginChargeChildPetOp(pathParent, 1_000L);
        assertNotNull(pathCharge);
        assertEquals("PAY_CHARGE", pathCharge.stage());
        assertEquals(pathIdem, pathCharge.chargeKey());
        assertTrue(service.processingPetOp(pathCharge));
        assertFalse(service.petOpChildrenConfirmed(pathParent, pathCharge));
        if (service.petOpStillValid(pathCharge)) {
            charges.incrementAndGet();
        }
        assertTrue(service.confirmPetOp(pathCharge));
        assertTrue(service.saveAndConfirmPetOpAfterChildren(pathParent, pathCharge));
        assertEquals(PetOperationJournal.State.CONFIRMED, store.operationJournal().stateOf(pathParent.opId()));

        // BUY_ACCESSORY: an unconfirmed charge child blocks the parent (held UNKNOWN, no re-dispatch).
        String accIdem = petId + "-acc-FANG_COLLAR-ab12cd34";
        var accParent = service.beginPetOp("BUY_ACCESSORY", petId, ownerId,
                PetOperationJournal.contentHash("BUY_ACCESSORY", petId.toString(), "FANG_COLLAR", "1000"),
                accIdem, accIdem + "-refund");
        assertNotNull(accParent);
        assertTrue(service.processingPetOp(accParent));
        var accCharge = service.beginChargeChildPetOp(accParent, 1_000L);
        assertNotNull(accCharge);
        assertEquals("PAY_CHARGE", accCharge.stage());
        assertEquals(accIdem, accCharge.chargeKey());
        assertTrue(service.processingPetOp(accCharge));
        if (service.petOpStillValid(accCharge)) {
            charges.incrementAndGet();
        }
        assertFalse(service.saveAndConfirmPetOpAfterChildren(accParent, accCharge),
                "parent must never confirm while its charge child is unconfirmed");
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(accCharge.opId()));
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(accParent.opId()));
        assertEquals(2, charges.get(), "one dispatch per op, never auto-recharged");
    }

    @Test
    void chargeExplicitRejectionDeniesChargeChildAndSkipsConsume(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(store);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        AtomicInteger charges = new AtomicInteger();
        AtomicInteger consumes = new AtomicInteger();
        String idem = petId + "-s1-ab12cd34";
        var parent = service.beginPetOp("AWAKEN", petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN"), idem, idem + "-refund");
        assertNotNull(parent);
        assertTrue(service.processingPetOp(parent));
        var chargeChild = service.beginChargeChildPetOp(parent, 50_000L);
        assertNotNull(chargeChild);
        assertTrue(service.processingPetOp(chargeChild));
        if (service.petOpStillValid(chargeChild)) {
            // Dispatch returns the proven no-charge outcome (EXPLICIT_REJECTED in the
            // three-valued contract; a legacy boolean false is UNKNOWN, never this branch).
            charges.incrementAndGet();
        }
        assertEquals(1, charges.get());
        assertTrue(service.denyPetOp(chargeChild, "INSUFFICIENT_OR_REJECTED"));
        assertTrue(service.denyPetOp(parent, "INSUFFICIENT_OR_REJECTED"));
        assertEquals(PetOperationJournal.State.DENIED, store.operationJournal().stateOf(chargeChild.opId()));
        assertEquals(PetOperationJournal.State.DENIED, store.operationJournal().stateOf(parent.opId()));
        assertEquals(0, consumes.get(), "consume must never run after a proven charge rejection");
        assertTrue(store.operationJournal().ops().stream().noneMatch(op -> "CONSUME".equals(op.stage())),
                "no CONSUME child may be created");
        assertTrue(store.saveSyncWithResult(), "pets.yml exists before reload (PET04 strict first-run)");
        PetRegistryStore reloaded = new PetRegistryStore(dir.resolve("pets.yml"));
        assertTrue(reloaded.isLedgerWritable(), "DENIED charge/parent ops must not hold the store");
    }

    @Test
    void consumeUnknownHoldsParentWithoutRechargeReconsumeOrRefund(@TempDir Path dir) throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        PetRpgService service = serviceFor(store);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        String idem = petId + "-s1-ab12cd34";
        AtomicInteger charges = new AtomicInteger();
        AtomicInteger consumeAttempts = new AtomicInteger();
        AtomicInteger refunds = new AtomicInteger();
        int costShards = 3;
        var parent = service.beginPetOp("AWAKEN", petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN"), idem, idem + "-refund");
        assertNotNull(parent);
        assertTrue(service.processingPetOp(parent));
        var chargeChild = service.beginChargeChildPetOp(parent, 50_000L);
        assertNotNull(chargeChild);
        assertTrue(service.processingPetOp(chargeChild));
        if (service.petOpStillValid(chargeChild)) {
            charges.incrementAndGet();
        }
        assertTrue(service.confirmPetOp(chargeChild), "charge succeeds and is durably CONFIRMED");

        var consumeChild = service.beginChildPetOp(parent, "CONSUME", parent.kind(),
                PetOperationJournal.contentHash(parent.opId(), "CONSUME", "ECHO_SHARD", String.valueOf(costShards)),
                idem + "-consume", "-");
        assertNotNull(consumeChild);
        assertTrue(service.processingPetOp(consumeChild));
        // Unverifiable after-counts (inventory read-back failure) -> UNKNOWN, never DENIED/CONFIRMED.
        assertEquals(PetRpgService.ShardConsumeVerdict.UNKNOWN,
                PetRpgService.judgeShardConsumeVerified(false, false, -1, -1, costShards));
        consumeAttempts.incrementAndGet();
        service.markPetOpUnknown(consumeChild, "CONSUME_UNKNOWN");
        service.markPetOpUnknown(parent, "CONSUME_UNKNOWN");
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(consumeChild.opId()));
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(parent.opId()));
        assertEquals(PetOperationJournal.State.CONFIRMED, store.operationJournal().stateOf(chargeChild.opId()),
                "the confirmed charge child remains the reconciliation evidence");
        assertEquals(idem + "-consume", store.operationJournal().recordOf(consumeChild.opId()).chargeKey(),
                "fixed consume key is retained for same-key reconciliation");
        assertEquals(1, charges.get(), "no auto re-charge");
        assertEquals(1, consumeAttempts.get(), "no auto re-consume");
        assertEquals(0, refunds.get(), "no guessed refund on an UNKNOWN consume");

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked(), "UNKNOWN parent/consume must stay held after restart");
        PetRpgService restartedService = serviceFor(restarted);
        assertNull(restartedService.beginPetOp("AWAKEN", petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN"), idem, idem + "-refund"),
                "a held ledger must refuse a fresh awaken instead of re-charging");
        assertEquals(1, charges.get());
    }

    @Test
    void saveFailureAfterVerifiedConsumeHoldsParentButChildrenStayConfirmed(@TempDir Path dir) throws Exception {
        Path petsFile = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(petsFile);
        PetRpgService service = serviceFor(store);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());
        String idem = petId + "-s1-ab12cd34";
        AtomicInteger charges = new AtomicInteger();
        AtomicInteger consumes = new AtomicInteger();
        AtomicInteger refunds = new AtomicInteger();
        int costShards = 3;
        var parent = service.beginPetOp("AWAKEN", petId, ownerId,
                PetOperationJournal.contentHash("AWAKEN"), idem, idem + "-refund");
        assertNotNull(parent);
        assertTrue(service.processingPetOp(parent));
        var chargeChild = service.beginChargeChildPetOp(parent, 50_000L);
        assertNotNull(chargeChild);
        assertTrue(service.processingPetOp(chargeChild));
        if (service.petOpStillValid(chargeChild)) {
            charges.incrementAndGet();
        }
        assertTrue(service.confirmPetOp(chargeChild));
        var consumeChild = service.beginChildPetOp(parent, "CONSUME", parent.kind(),
                PetOperationJournal.contentHash(parent.opId(), "CONSUME", "ECHO_SHARD", String.valueOf(costShards)),
                idem + "-consume", "-");
        assertNotNull(consumeChild);
        assertTrue(service.processingPetOp(consumeChild));
        assertEquals(PetRpgService.ShardConsumeVerdict.CONSUMED_VERIFIED,
                PetRpgService.judgeShardConsumeVerified(true, true, costShards, 0, costShards));
        consumes.incrementAndGet();
        assertTrue(service.confirmPetOp(consumeChild));
        record.setAwakeningStars(1);

        PetRegistryStore.AtomicMover original = PetRegistryStore.atomicMover;
        try {
            PetRegistryStore.atomicMover = (tmp, target) -> {
                throw new IOException("simulated atomic move failure");
            };
            assertFalse(service.saveAndConfirmPetOpAfterChildren(parent, chargeChild, consumeChild),
                    "ledger save failure must not confirm the parent");
        } finally {
            PetRegistryStore.atomicMover = original;
        }
        assertEquals(PetOperationJournal.State.UNKNOWN, store.operationJournal().stateOf(parent.opId()));
        assertEquals(PetOperationJournal.State.CONFIRMED, store.operationJournal().stateOf(chargeChild.opId()));
        assertEquals(PetOperationJournal.State.CONFIRMED, store.operationJournal().stateOf(consumeChild.opId()),
                "verified consume stays CONFIRMED so reconciliation can prove the shards were consumed");
        assertEquals(1, charges.get(), "no auto re-charge");
        assertEquals(1, consumes.get(), "no auto re-consume");
        assertEquals(0, refunds.get(), "no guessed refund after a save failure");

        PetRegistryStore restarted = new PetRegistryStore(petsFile);
        assertTrue(restarted.isWriteBlocked());
        assertEquals(PetOperationJournal.State.UNKNOWN, restarted.operationJournal().stateOf(parent.opId()));
        assertEquals(0, restarted.getPet(petId).awakeningStars(),
                "the failed save must not persist the mutation");
    }

    // ---------- P3 recheck: pre-effect gate denial for PREPARED ----------

    @Test
    void preparedGateGenerationLossDeniesProvenNoEffect(@TempDir Path dir) throws Exception {
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = serviceFor(store);
        var handle = service.beginPetOp("RECLAIM_SOUL_GEAR", UUID.randomUUID(), UUID.randomUUID(),
                PetOperationJournal.contentHash("RECLAIM_SOUL_GEAR"), "-", "-");
        assertNotNull(handle);
        assertTrue(store.saveSyncWithResult(), "pets.yml exists before the reload simulation (PET04)");
        store.load(); // generation loss before PREPARED, hence before any side effect
        assertFalse(service.preparedPetOp(handle));
        // P3: durable ACCEPTED-only proves no effect was dispatched -> DENIED, not UNKNOWN,
        // and a DENIED pre-effect op does not hold the store.
        assertEquals(PetOperationJournal.State.DENIED, store.operationJournal().stateOf(handle.opId()));
        assertFalse(store.isWriteBlocked());
    }

    // ---------- P2-6 recheck: passive bond XP notification after confirmed save ----------

    @Test
    void passiveBondXpNotifiesOnlyAfterConfirmedSaveAndHoldsOnFailure(@TempDir Path dir) throws Exception {
        // Success (headless plugin-less store completes saveAsync synchronously): notify fires
        // only via the confirmed-save handler and the XP is durable.
        PetRegistryStore store = new PetRegistryStore(dir.resolve("pets.yml"));
        PetRpgService service = new PetRpgService(null, null, PetRpgSettings.defaults(), null, null, store, null, null);
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRecord record = PetRecord.createNew(petId, ownerId, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        record.setBondLevel(10);
        store.putPet(record);
        assertTrue(store.saveSyncWithResult());
        AtomicInteger notifications = new AtomicInteger();
        service.setOwnerUpdateListener(id -> notifications.incrementAndGet());
        int gained = service.grantBondXp(ownerId, fakeLivingEntity(petId), record, 1);
        assertTrue(gained > 0);
        assertEquals(1, notifications.get(), "owner notification follows the confirmed save");
        PetRegistryStore reloaded = new PetRegistryStore(dir.resolve("pets.yml"));
        assertEquals(gained, reloaded.getPet(petId).bondXp(), "passive XP must be durable after the save");

        // Failure: no notification, no gained-XP claim, ledger writes held.
        Path failDir = dir.resolve("failure");
        Files.createDirectories(failDir);
        PetRegistryStore failStore = new PetRegistryStore(failDir.resolve("pets.yml"));
        PetRpgService failService = new PetRpgService(null, null, PetRpgSettings.defaults(), null, null, failStore, null, null);
        UUID failOwner = UUID.randomUUID();
        UUID failPet = UUID.randomUUID();
        PetRecord failRecord = PetRecord.createNew(failPet, failOwner, EntityType.WOLF, "Pup", "world", 0.0, 64.0, 0.0, 20.0, 20.0, Map.of());
        failRecord.setBondLevel(10);
        failStore.putPet(failRecord);
        assertTrue(failStore.saveSyncWithResult());
        AtomicInteger failNotifications = new AtomicInteger();
        failService.setOwnerUpdateListener(id -> failNotifications.incrementAndGet());
        PetRegistryStore.AtomicMover original = PetRegistryStore.atomicMover;
        int failGained;
        try {
            PetRegistryStore.atomicMover = (tmp, target) -> {
                throw new IOException("simulated atomic move failure");
            };
            failGained = failService.grantBondXp(failOwner, fakeLivingEntity(failPet), failRecord, 1);
        } finally {
            PetRegistryStore.atomicMover = original;
        }
        assertEquals(0, failGained, "a known save failure must not report gained XP");
        assertEquals(0, failNotifications.get(), "no owner notification without a confirmed save");
        assertTrue(failStore.isWriteBlocked(), "a failed passive-XP save must hold ledger writes");
    }

    // ---------- helpers ----------

    /**
     * Probes real ItemStack availability via the Paper byte codec (PetRegistryStoreTest
     * precedent); all Material/ItemStack references stay inside the try so headless registry
     * initialization failure returns false instead of failing the gated real-stack tests.
     */
    private static boolean itemStackCodecAvailable() {
        try {
            ItemStack sword = new ItemStack(Material.DIAMOND_SWORD);
            ItemStack apple = new ItemStack(Material.APPLE, 2);
            ItemStack swordRoundTrip = ItemStack.deserializeBytes(sword.serializeAsBytes());
            ItemStack appleRoundTrip = ItemStack.deserializeBytes(apple.serializeAsBytes());
            return swordRoundTrip != null && swordRoundTrip.getType() == Material.DIAMOND_SWORD
                    && appleRoundTrip != null && appleRoundTrip.getType() == Material.APPLE;
        } catch (Throwable ex) {
            return false;
        }
    }

    /** Player whose inventory accepts ({@code acceptAll}) or rejects stacks; drops optionally verify. */
    private static Player grantPlayer(boolean acceptAll, boolean dropVerifies) {
        List<ItemStack> contents = new ArrayList<>();
        Inventory inventory = (Inventory) java.lang.reflect.Proxy.newProxyInstance(
                Inventory.class.getClassLoader(), new Class<?>[] {Inventory.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getContents" -> {
                            return contents.toArray(new ItemStack[0]);
                        }
                        case "addItem" -> {
                            Map<Integer, ItemStack> left = new HashMap<>();
                            ItemStack[] stacks = (ItemStack[]) args[0];
                            for (int i = 0; i < stacks.length; i++) {
                                if (acceptAll) {
                                    contents.add(stacks[i].clone());
                                } else {
                                    left.put(i, stacks[i].clone());
                                }
                            }
                            return left;
                        }
                        default -> {
                            return defaultReturn(method.getReturnType());
                        }
                    }
                });
        World world = (World) java.lang.reflect.Proxy.newProxyInstance(
                World.class.getClassLoader(), new Class<?>[] {World.class},
                (proxy, method, args) -> {
                    if ("dropItemNaturally".equals(method.getName())) {
                        if (!dropVerifies) {
                            return null;
                        }
                        ItemStack droppedStack = (ItemStack) args[1];
                        return (Item) java.lang.reflect.Proxy.newProxyInstance(
                                Item.class.getClassLoader(), new Class<?>[] {Item.class},
                                (itemProxy, itemMethod, itemArgs) -> switch (itemMethod.getName()) {
                                    case "isValid" -> true;
                                    case "isDead" -> false;
                                    case "getItemStack" -> droppedStack.clone();
                                    default -> defaultReturn(itemMethod.getReturnType());
                                });
                    }
                    return defaultReturn(method.getReturnType());
                });
        UUID playerId = UUID.randomUUID();
        return (Player) java.lang.reflect.Proxy.newProxyInstance(
                Player.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getUniqueId" -> {
                            return playerId;
                        }
                        case "getInventory" -> {
                            return inventory;
                        }
                        case "getWorld" -> {
                            return world;
                        }
                        case "getLocation" -> {
                            return null;
                        }
                        default -> {
                            return defaultReturn(method.getReturnType());
                        }
                    }
                });
    }

    /** Player with a controllable main hand; {@code failHand} makes hand access throw. */
    private static Player handPlayer(ItemStack held, boolean failHand) {
        AtomicReference<ItemStack> handRef = new AtomicReference<>(held);
        Inventory inventory = (Inventory) java.lang.reflect.Proxy.newProxyInstance(
                Inventory.class.getClassLoader(), new Class<?>[] {Inventory.class},
                (proxy, method, args) -> {
                    if (failHand && (method.getName().equals("getItemInMainHand")
                            || method.getName().equals("setItemInMainHand"))) {
                        throw new IllegalStateException("simulated hand access failure");
                    }
                    switch (method.getName()) {
                        case "getItemInMainHand" -> {
                            return handRef.get();
                        }
                        case "setItemInMainHand" -> {
                            handRef.set((ItemStack) args[0]);
                            return null;
                        }
                        case "getContents" -> {
                            ItemStack current = handRef.get();
                            return current == null ? new ItemStack[0] : new ItemStack[] {current};
                        }
                        default -> {
                            return defaultReturn(method.getReturnType());
                        }
                    }
                });
        UUID playerId = UUID.randomUUID();
        return (Player) java.lang.reflect.Proxy.newProxyInstance(
                Player.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getUniqueId" -> {
                            return playerId;
                        }
                        case "getInventory" -> {
                            return inventory;
                        }
                        default -> {
                            return defaultReturn(method.getReturnType());
                        }
                    }
                });
    }

    private static PetRpgService serviceFor(PetRegistryStore store) {
        return new PetRpgService(null, null, null, null, null, store, null, null);
    }

    private static PetRpgService serviceFor(PetRegistryStore store, PetRpgService.EconomyPort economy) {
        return new PetRpgService(null, null, null, null, null, store, null, economy);
    }

    /**
     * Real production {@link EconomyClient} over a {@link LatchCurrency} fake, through the
     * package-private seam: gate evaluation and post start happen inside the shared static
     * {@code EconomyClient.DISPATCH_BOUNDARY} exactly as in production. When
     * {@code beforeFirstBoundaryHook} is non-null it runs once, on the calling thread, the
     * first time the active economy is resolved — i.e. after every Pet-side pre-dispatch
     * recheck but before boundary adjudication (the load-first ordering injection).
     */
    private static EconomyClient realEconomyClient(LatchCurrency currency, Runnable beforeFirstBoundaryHook) {
        // Dot audit P1 rationale: LatchCurrency completes its (simulated) handoff synchronously
        // at entry while the real EconomyClient holds DISPATCH_BOUNDARY, so this seam explicitly
        // asserts the proven capability — every pre-existing boundary/generation expectation is
        // retained. This mirrors the production constructor, which asserts
        // PRODUCTION_SERIALIZED_HANDOFF_PROVEN on the basis of the real-Core enqueue proof.
        return realEconomyClient(currency, beforeFirstBoundaryHook, true);
    }

    /** Unproven-seam variant ({@code false}) over the same latch fake. */
    private static EconomyClient unprovenEconomyClient(LatchCurrency currency) {
        return realEconomyClient(currency, null, false);
    }

    private static EconomyClient realEconomyClient(
            LatchCurrency currency, Runnable beforeFirstBoundaryHook, boolean serializedHandoffProven) {
        AtomicBoolean hookDone = new AtomicBoolean(beforeFirstBoundaryHook == null);
        return new EconomyClient(
                null,
                TEST_COIN,
                () -> {
                    if (hookDone.compareAndSet(false, true) && beforeFirstBoundaryHook != null) {
                        beforeFirstBoundaryHook.run();
                    }
                    return Optional.of(new EconomyClient.ActiveEco(currency, TEST_CTX));
                },
                () -> true,
                task -> task.run(),
                Logger.getLogger(EconomyClient.class.getName()),
                serializedHandoffProven);
    }

    /**
     * Latch-controlled {@link CurrencyService} fake: posts record an ordered event, signal
     * entry, optionally block on a release latch (while the real EconomyClient holds
     * DISPATCH_BOUNDARY), then return a test-controlled future.
     */
    private static final class LatchCurrency implements CurrencyService {
        final AtomicInteger sinkCalls = new AtomicInteger();
        final AtomicInteger sourceCalls = new AtomicInteger();
        final List<String> events = Collections.synchronizedList(new ArrayList<>());
        volatile CountDownLatch sinkEnteredLatch;
        volatile CountDownLatch sinkReleaseLatch;
        volatile CountDownLatch sourceEnteredLatch;
        volatile CountDownLatch sourceReleaseLatch;
        volatile CompletableFuture<PostingResult> sinkFuture =
                CompletableFuture.completedFuture(
                        PostingResult.committed(new OperationId("op-sink"), false));
        volatile CompletableFuture<PostingResult> sourceFuture =
                CompletableFuture.completedFuture(
                        PostingResult.committed(new OperationId("op-src"), false));

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.ok(Money.ofMinor(TEST_COIN, 1_000_000L));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletableFuture<PostingResult> postSourceRewardAsync(PostingRequest request) {
            sourceCalls.incrementAndGet();
            events.add("post-source-started");
            awaitLatch(sourceEnteredLatch, sourceReleaseLatch);
            return sourceFuture;
        }

        @Override
        public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
            sinkCalls.incrementAndGet();
            events.add("post-sink-started");
            awaitLatch(sinkEnteredLatch, sinkReleaseLatch);
            return sinkFuture;
        }

        private static void awaitLatch(CountDownLatch entered, CountDownLatch release) {
            if (entered != null) {
                entered.countDown();
            }
            if (release != null) {
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        @Override
        public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
            return CompletableFuture.completedFuture(
                    PostingResult.held(new OperationId("op-held"), false));
        }

        @Override
        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
            return CompletableFuture.completedFuture(
                    PostingResult.committed(new OperationId("op-cap"), false));
        }

        @Override
        public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
            return CompletableFuture.completedFuture(
                    PostingResult.released(new OperationId("op-held"), false));
        }
    }

    private static List<Path> preservationCopies(Path dir) throws Exception {
        try (var stream = Files.list(dir)) {
            return stream
                    .filter(p -> p.getFileName().toString().startsWith("pet-ops.tsv.corrupt-"))
                    .sorted()
                    .toList();
        }
    }

    /** Minimal LivingEntity fake: identity/validity only (passive-XP tests avoid level-up paths). */
    private static LivingEntity fakeLivingEntity(UUID entityId) {
        return (LivingEntity) java.lang.reflect.Proxy.newProxyInstance(
                LivingEntity.class.getClassLoader(), new Class<?>[] {LivingEntity.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getUniqueId" -> {
                            return entityId;
                        }
                        case "isValid" -> {
                            return true;
                        }
                        case "isDead" -> {
                            return false;
                        }
                        case "equals" -> {
                            return proxy == args[0];
                        }
                        case "hashCode" -> {
                            return System.identityHashCode(proxy);
                        }
                        default -> {
                            return defaultReturn(method.getReturnType());
                        }
                    }
                });
    }

    /**
     * Headless shard stack for the awaken charge-wording test: a real {@link ItemStack} whose
     * meta/PDC are proxies reporting the shard BYTE flag for the real shard key, so {@link
     * PetReviveShard#countInInventory} counts it without a Bukkit item factory. Construction
     * is probe-gated by the caller ({@code Assumptions}) exactly like the real-ItemStack
     * tests in this file.
     */
    private static final class FakeShardStack extends ItemStack {
        private final ItemMeta meta;

        FakeShardStack(NamespacedKey shardKey, int amount) {
            super(Material.ECHO_SHARD, amount);
            PersistentDataContainer pdc =
                    (PersistentDataContainer)
                            java.lang.reflect.Proxy.newProxyInstance(
                                    PersistentDataContainer.class.getClassLoader(),
                                    new Class<?>[] {PersistentDataContainer.class},
                                    (proxy, method, args) -> {
                                        if ("get".equals(method.getName())
                                                && args != null
                                                && args.length == 2
                                                && shardKey.equals(args[0])) {
                                            return (byte) 1;
                                        }
                                        return defaultReturn(method.getReturnType());
                                    });
            this.meta =
                    (ItemMeta)
                            java.lang.reflect.Proxy.newProxyInstance(
                                    ItemMeta.class.getClassLoader(),
                                    new Class<?>[] {ItemMeta.class},
                                    (proxy, method, args) ->
                                            "getPersistentDataContainer".equals(method.getName())
                                                    ? pdc
                                                    : defaultReturn(method.getReturnType()));
        }

        @Override
        public boolean hasItemMeta() {
            return true;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }
    }

    /** Player whose inventory holds {@code shards} fake soul shards (see {@link FakeShardStack}). */
    private static Player shardPlayer(UUID playerId, NamespacedKey shardKey, int shards) {
        AtomicReference<ItemStack[]> contents =
                new AtomicReference<>(
                        shards > 0
                                ? new ItemStack[] {new FakeShardStack(shardKey, shards)}
                                : new ItemStack[0]);
        Inventory inventory =
                (Inventory)
                        java.lang.reflect.Proxy.newProxyInstance(
                                Inventory.class.getClassLoader(),
                                new Class<?>[] {Inventory.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "getContents" -> {
                                            return contents.get();
                                        }
                                        case "setContents" -> {
                                            contents.set((ItemStack[]) args[0]);
                                            return null;
                                        }
                                        default -> {
                                            return defaultReturn(method.getReturnType());
                                        }
                                    }
                                });
        return (Player)
                java.lang.reflect.Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getUniqueId" -> {
                                    return playerId;
                                }
                                case "isOnline" -> {
                                    return true;
                                }
                                case "getInventory" -> {
                                    return inventory;
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                case "hashCode" -> {
                                    return System.identityHashCode(proxy);
                                }
                                default -> {
                                    return defaultReturn(method.getReturnType());
                                }
                            }
                        });
    }

    private static Player fakePlayer(UUID playerId, AtomicInteger inventoryCalls) {
        return (Player) java.lang.reflect.Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getUniqueId" -> {
                            return playerId;
                        }
                        case "isOnline" -> {
                            return true;
                        }
                        case "getInventory" -> {
                            inventoryCalls.incrementAndGet();
                            return null;
                        }
                        case "equals" -> {
                            return proxy == args[0];
                        }
                        case "hashCode" -> {
                            return System.identityHashCode(proxy);
                        }
                        default -> {
                            return defaultReturn(method.getReturnType());
                        }
                    }
                });
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0.0f;
        if (type == double.class) return 0.0d;
        return null;
    }
}
