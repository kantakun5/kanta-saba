package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-271 Lane D: fail-closed original preservation for DeathEscrowStore / PetRegistryStore. */
class PlayerUxStorePreservationTest {
    private static final long TTL_MS = 48L * 60L * 60L * 1000L;

    @BeforeAll
    static void silenceStoreLoggers() {
        Logger.getLogger(PetRegistryStore.class.getName()).setUseParentHandlers(false);
        Logger.getLogger(DeathEscrowStore.class.getName()).setUseParentHandlers(false);
    }

    // ---------- DeathEscrowStore ----------

    @Test
    void deathMissingFileCreateSavesAndReloads(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        List<Runnable> tasks = new ArrayList<>();
        DeathEscrowStore store = deathStore(file, tasks);
        assertFalse(store.isWriteBlocked());
        assertNull(store.loadIssue());

        UUID playerId = UUID.randomUUID();
        List<ItemStack> items = new ArrayList<>();
        items.add(null);
        DeathEscrow created =
                store.create(fakePlayer(playerId), new Location(fakeWorld(), 1.5, 64.0, -2.5), items);
        assertEquals(playerId, created.playerId());
        assertTrue(Files.exists(file), "create must persist before returning");
        // B-271 §8.5 expectation change (root cause: create is now a confirmed operation —
        // ACCEPTED→PROCESSING→synchronous confirmed save→CONFIRMED — so it no longer queues
        // an async save; the async runner must stay unused here).
        assertTrue(tasks.isEmpty(), "confirmed create must not queue an async save");

        List<Runnable> reloadTasks = new ArrayList<>();
        DeathEscrowStore reloaded = deathStore(file, reloadTasks);
        assertFalse(reloaded.isWriteBlocked());
        assertTrue(reloaded.openFor(playerId).isPresent());
        assertEquals(1, reloaded.openFor(playerId).orElseThrow().items().size());
        assertNull(reloaded.openFor(playerId).orElseThrow().items().get(0));
        reloaded.saveSync();
        assertFalse(deathStore(file, new ArrayList<>()).isWriteBlocked());
    }

    @Test
    void deathNormalEmptyBracesIsSaveable(@TempDir Path dir) throws Exception {
        // §8.1 rationale for the fixture change: under the journal regime a normal empty ledger
        // is paired with the durable INIT journal + existence marker from the verified first
        // run, so the {} file is produced by an initialized store's own save. A raw {} file with
        // NO journal is unknown-provenance legacy and now degrades (see
        // deathExistingLedgerWithoutJournalDegradesAndIsNotRecreated below).
        Path file = dir.resolve("death-escrow.yml");
        DeathEscrowStore seed = deathStore(file, new ArrayList<>());
        assertTrue(seed.saveSyncConfirmed(), "first-run empty save writes the normal {} ledger");
        assertEquals("{}\n", Files.readString(file, StandardCharsets.UTF_8).trim() + "\n");
        List<Runnable> tasks = new ArrayList<>();
        DeathEscrowStore store = deathStore(file, tasks);
        assertFalse(store.isWriteBlocked());
        // §8.5 revised: public saveSync()/saveAsync() are void again (compatibility); result
        // assertions use the confirmed boundary. Expectation changed for that reason only —
        // the save itself (one async task submitted) is unchanged.
        assertTrue(store.saveSyncConfirmed());
        assertTrue(store.saveAsyncConfirmed());
        assertEquals(1, tasks.size(), "normal saveAsync must submit the async task");
        assertTrue(Files.exists(file));
        assertFalse(deathStore(file, new ArrayList<>()).isWriteBlocked());
    }

    @Test
    void deathNormalOpenPlusClosedIsSaveable(@TempDir Path dir) throws Exception {
        // §8.1 fixture rationale: the yml below is written only AFTER a genuine first-run store
        // construction durably initialized the operation journal (INIT record) + existence
        // marker, so this is a journal-paired normal ledger — not a provenance-unknown legacy
        // file placed beside an absent journal.
        Path file = dir.resolve("death-escrow.yml");
        seedInitializedDeathJournal(file);
        UUID openId = UUID.randomUUID();
        UUID openPlayer = UUID.randomUUID();
        UUID closedId = UUID.randomUUID();
        UUID closedPlayer = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(
                file,
                "escrows:\n"
                        + deathRow(openId, openPlayer, "OPEN", expires, "\"\"")
                        + deathRow(closedId, closedPlayer, "CLOSED", expires, "\"\""),
                StandardCharsets.UTF_8);

        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertFalse(store.isWriteBlocked(), "normal OPEN + CLOSED rows must be normal");
        assertTrue(store.openFor(openPlayer).isPresent());
        assertTrue(store.openFor(closedPlayer).isEmpty(), "CLOSED rows are skipped");
        store.saveSync();
        String saved = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(saved.contains(openId.toString()), saved);

        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertFalse(reloaded.isWriteBlocked());
        assertTrue(reloaded.openFor(openPlayer).isPresent());
    }

    @Test
    void deathSyntaxDamageBlocksWritesAndPreservesOriginal(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        byte[] before = write(file, "escrows:\n  bad: [unclosed\n");
        List<Runnable> tasks = new ArrayList<>();
        DeathEscrowStore store = deathStore(file, tasks);
        assertTrue(store.isWriteBlocked());
        assertNotNull(store.loadIssue());
        store.saveSync();
        store.saveAsync();
        assertTrue(tasks.isEmpty(), "blocked saveAsync must not submit a task");
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathEmptyFileBlocksWritesAndPreservesOriginal(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        byte[] before = write(file, "");
        List<Runnable> tasks = new ArrayList<>();
        DeathEscrowStore store = deathStore(file, tasks);
        assertTrue(store.isWriteBlocked());
        store.saveSync();
        store.saveAsync();
        assertTrue(tasks.isEmpty());
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathMissingEscrowsSectionWithOtherKeyBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        byte[] before = write(file, "version: 1\n");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked());
        store.saveSync();
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathEscrowsNonSectionBlockWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        byte[] before = write(file, "escrows: []\n");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked());
        store.saveSync();
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathUnknownRootKeyBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        byte[] before = write(file, "escrows: {}\nextra: 1\n");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked());
        store.saveSync();
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathAllRowsInvalidBlockWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        UUID scalarId = UUID.randomUUID();
        UUID badPlayerId = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        String content =
                "escrows:\n"
                        + "  not-a-uuid:\n"
                        + escrowFields(UUID.randomUUID().toString(), "OPEN", expires, "\"\"")
                        + "  "
                        + scalarId
                        + ": hello\n"
                        + "  "
                        + badPlayerId
                        + ":\n"
                        + escrowFields("not-a-uuid", "OPEN", expires, "\"\"");
        byte[] before = write(file, content);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked());
        assertTrue(store.openFor(UUID.randomUUID()).isEmpty());
        store.saveSync();
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathPartialRowsBlockWritesButNormalRowRemainsReadable(@TempDir Path dir)
            throws Exception {
        // §8.1 fixture rationale (same seeding as deathNormalOpenPlusClosedIsSaveable): the
        // journal is initialized by a genuine first run first, so the partial-row rejection —
        // not provenance degradation — is what blocks writes and keeps the good row readable.
        Path file = dir.resolve("death-escrow.yml");
        seedInitializedDeathJournal(file);
        UUID goodId = UUID.randomUUID();
        UUID goodPlayer = UUID.randomUUID();
        UUID badId = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        String content =
                "escrows:\n"
                        + deathRow(goodId, goodPlayer, "OPEN", expires, "\"\"")
                        + "  "
                        + badId
                        + ":\n"
                        + escrowFields("not-a-uuid", "OPEN", expires, "\"\"");
        byte[] before = write(file, content);
        List<Runnable> tasks = new ArrayList<>();
        DeathEscrowStore store = deathStore(file, tasks);
        assertTrue(store.isWriteBlocked());
        assertTrue(store.openFor(goodPlayer).isPresent(), "normal row stays readable");
        store.saveSync();
        store.saveAsync();
        assertTrue(tasks.isEmpty());
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathUndecodableItemsBytesBlocksWritesAndKeepsOriginal(@TempDir Path dir)
            throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        UUID id = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        byte[] before =
                write(file, "escrows:\n" + deathRow(id, player, "OPEN", expires, "\"!!!not-valid!!!\""));
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked());
        assertTrue(store.openFor(player).isEmpty(), "undecodable row must be rejected");
        store.saveSync();
        assertArrayEquals(before, Files.readAllBytes(file));
        assertTrue(
                Files.readString(file, StandardCharsets.UTF_8).contains("!!!not-valid!!!"),
                "original undecodable entry must not be blanked out");
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathUnknownRowKeyBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        UUID id = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        String content =
                "escrows:\n"
                        + "  "
                        + id
                        + ":\n"
                        + escrowFields(player.toString(), "OPEN", expires, "\"\"")
                        + "    bogus: 1\n";
        byte[] before = write(file, content);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked());
        store.saveSync();
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathMissingRequiredWorldBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        UUID id = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        String content =
                "escrows:\n"
                        + "  "
                        + id
                        + ":\n"
                        + "    player: "
                        + player
                        + "\n"
                        + "    x: 1.5\n"
                        + "    y: 64.0\n"
                        + "    z: -2.5\n"
                        + "    created: 1000\n"
                        + "    expires: "
                        + expires
                        + "\n"
                        + "    status: OPEN\n"
                        + "    items-bytes:\n"
                        + "      - \"\"\n";
        byte[] before = write(file, content);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "OPEN row without required world must be rejected");
        store.saveSync();
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    // ---------- DeathEscrowStore: CLOSED rows are validated, never hidden (§3.4) ----------

    @Test
    void deathClosedRowWithUnknownKeyBlocksWrites(@TempDir Path dir) throws Exception {
        // §3.4: CLOSED rows get the same known-key validation as OPEN rows. Expectation
        // changed from the pre-revision load (CLOSED skipped before key validation, so an
        // unknown key on a CLOSED row was silently dropped on the next save) because the
        // revised §3.4 requires every row to be verified and retained rows never hidden.
        Path file = dir.resolve("death-escrow.yml");
        UUID id = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        String content =
                "escrows:\n"
                        + "  "
                        + id
                        + ":\n"
                        + escrowFields(player.toString(), "CLOSED", expires, "\"\"")
                        + "    bogus: 1\n";
        byte[] before = write(file, content);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "CLOSED row with unknown key must block writes");
        assertFalse(store.saveSyncConfirmed());
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathClosedRowWithInvalidPlayerBlocksWrites(@TempDir Path dir) throws Exception {
        // §3.4: player UUID type/value is verified for CLOSED rows too, not skipped.
        Path file = dir.resolve("death-escrow.yml");
        UUID id = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        String content =
                "escrows:\n"
                        + "  "
                        + id
                        + ":\n"
                        + escrowFields("not-a-uuid", "CLOSED", expires, "\"\"");
        byte[] before = write(file, content);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "CLOSED row with invalid player must block writes");
        assertFalse(store.saveSyncConfirmed());
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathClosedRowWithUndecodableItemsBlocksWrites(@TempDir Path dir) throws Exception {
        // §3.4: items strict decode applies to CLOSED rows as well; an undecodable entry must
        // not be blanked out by a later save.
        Path file = dir.resolve("death-escrow.yml");
        UUID id = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        byte[] before =
                write(
                        file,
                        "escrows:\n"
                                + deathRow(id, player, "CLOSED", expires, "\"!!!not-valid!!!\""));
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "CLOSED row with undecodable items must block writes");
        assertFalse(store.saveSyncConfirmed());
        assertTrue(
                Files.readString(file, StandardCharsets.UTF_8).contains("!!!not-valid!!!"),
                "original undecodable CLOSED entry must stay intact");
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathClosedRowTiedToUnconfirmedCreateIsRetainedNotExcluded(@TempDir Path dir)
            throws Exception {
        // §3.4/§8.5: a validated CLOSED row is excluded from user processing only when tied to
        // no unconfirmed operation. Here the DEATH_CREATE never CONFIRMED (PROCESSING leftover
        // normalized to UNKNOWN at journal-first load), so the row is retained evidence: the
        // load blocks and the original is preserved instead of silently dropping the row.
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        byte[] before =
                write(file, "escrows:\n" + deathRow(escrowId, playerId, "CLOSED", expires, "\"\""));
        Files.writeString(
                dir.resolve("death-escrow-ops.tsv"),
                "FUDEATHOPS1\n"
                        + "BEGIN\t"
                        + opId
                        + "\tDEATH_CREATE\t0\t"
                        + escrowId
                        + "\t-\t-\t-\t1000\n"
                        + "TRANS\t"
                        + opId
                        + "\tPROCESSING\tPREPARED\t1001\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                dir.resolve("death-escrow-ops.tsv.exists"),
                "FUDEATHOPS1-EXISTS\n",
                StandardCharsets.UTF_8);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "CLOSED tied to an unconfirmed create must block");
        assertNotNull(store.loadIssue());
        assertTrue(
                store.loadIssue().contains("CLOSED row retained"),
                "retained row must be reported, not hidden: " + store.loadIssue());
        assertFalse(store.saveSyncConfirmed());
        assertTrue(store.openFor(playerId).isEmpty());
        assertPreserved(file, before, dir, "death-escrow.yml.corrupt-");
    }

    @Test
    void deathExistingLedgerWithoutJournalDegradesAndIsNotRecreated(@TempDir Path dir)
            throws Exception {
        // §8.1/§8.7-2 (D1 residual resolved): an existing canonical ledger whose operation
        // journal AND existence marker are missing (unknown provenance — including a
        // pre-journal legacy ledger) is opsDegraded. The empty journal is never recreated,
        // the validated OPEN row is NOT resurrected as collectible OPEN (quarantined as a
        // PREPARED diagnostic only), no save/recovery/effect runs, and the original is
        // byte-unchanged. Expectation changed from the pre-revision load (legacy OPEN loaded
        // normally) because revised §8.1 prohibits auto-normalizing provenance-unknown rows
        // and one-sided (canonical-only) publication.
        Path file = dir.resolve("death-escrow.yml");
        UUID id = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        byte[] before =
                write(file, "escrows:\n" + deathRow(id, player, "OPEN", expires, "\"\""));
        List<Runnable> tasks = new ArrayList<>();
        DeathEscrowStore store = deathStore(file, tasks);
        assertTrue(store.isOpsDegraded(), "provenance-unknown journal absence must degrade");
        assertTrue(store.isWriteBlocked());
        assertNotNull(store.loadIssue());
        assertTrue(store.openFor(player).isEmpty(), "legacy OPEN must not resurrect as OPEN");
        assertTrue(
                store.preparedFor(player).isPresent(),
                "validated row stays diagnostic-readable as quarantined PREPARED");
        assertFalse(store.saveSyncConfirmed());
        assertFalse(store.saveAsyncConfirmed());
        assertTrue(tasks.isEmpty(), "blocked saves must not submit async tasks");
        DeathEscrow quarantined = store.preparedFor(player).orElseThrow();
        assertFalse(store.closeAfterPaid(quarantined, List.of()), "quarantined row must not collect");
        assertFalse(store.dropAllAndClose(quarantined), "quarantined row must not drop/close");
        assertFalse(store.expireSweep(), "quarantined row must not expire");
        assertNull(
                store.create(
                        fakePlayer(UUID.randomUUID()),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        java.util.Collections.singletonList((ItemStack) null)),
                "degraded store must refuse new escrows");
        assertFalse(
                Files.exists(dir.resolve("death-escrow-ops.tsv")),
                "journal must not be recreated empty");
        assertFalse(
                Files.exists(dir.resolve("death-escrow-ops.tsv.exists")),
                "marker must not be fabricated over a provenance-unknown ledger");
        assertArrayEquals(before, Files.readAllBytes(file), "existing ledger must be unchanged");
    }

    // ---------- PetRegistryStore ----------

    @Test
    void petMissingFileNormalSaveAndReload(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pets.yml");
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        PetRegistryStore store = new PetRegistryStore(file);
        assertFalse(store.isWriteBlocked());
        assertNull(store.loadIssue());
        store.setHudEnabledWithResult(ownerId, false);
        store.putPet(
                new PetRecord(
                        petId,
                        ownerId,
                        EntityType.WOLF,
                        "シロ",
                        7,
                        42,
                        PetBehaviorMode.AGGRESSIVE,
                        false,
                        false,
                        true,
                        24.5,
                        30.0,
                        "world",
                        12.5,
                        68.0,
                        -44.25,
                        123456L,
                        0L,
                        1000L,
                        Map.of("wolfVariant", "minecraft:pale", "collarColor", "CYAN"),
                        PetRecord.emptyGearBase64()));
        store.saveSyncWithResult();
        assertTrue(Files.exists(file));

        PetRegistryStore reloaded = new PetRegistryStore(file);
        assertFalse(reloaded.isWriteBlocked(), "writer output must reload as normal");
        assertNull(reloaded.loadIssue());
        assertEquals(1, reloaded.totalCount(ownerId));
        assertNotNull(reloaded.getPet(petId));
        assertFalse(reloaded.isHudEnabled(ownerId));
        reloaded.saveSyncWithResult();
        assertFalse(new PetRegistryStore(file).isWriteBlocked());
    }

    @Test
    void petMissingYmlWithNoHistoryIsNormalFirstRun(@TempDir Path dir) throws Exception {
        // §8.5 PET04 対照: pets.yml・ジャーナル履歴・corrupt兄弟が全くない完全初回だけ正常。
        Path file = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(file);
        assertFalse(store.isWriteBlocked());
        assertNull(store.loadIssue());
        assertTrue(store.saveSyncWithResult(), "verified first run must be saveable");
        assertTrue(Files.exists(file));
        assertFalse(new PetRegistryStore(file).isWriteBlocked());
    }

    @Test
    void petMissingYmlWithConfirmedJournalHistoryBlocksAndNeverRegenerates(@TempDir Path dir)
            throws Exception {
        // §8.5 PET04: 全てCONFIRMEDの正常なジャーナル履歴が残るまま pets.yml が消失したら
        // 初回ではない。劣化し、saveSync/saveAsync/操作でも空 pets.yml を再生成しない。
        Path file = dir.resolve("pets.yml");
        PetRegistryStore store = new PetRegistryStore(file);
        assertFalse(store.isWriteBlocked());
        PetOperationJournal journal = store.operationJournal();
        var handle =
                journal.newHandle(
                        "AWAKEN",
                        store.currentGeneration(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        PetOperationJournal.contentHash("AWAKEN"),
                        "charge-1",
                        "-");
        assertTrue(journal.begin(handle));
        assertTrue(journal.processing(handle));
        assertTrue(journal.confirm(handle));
        assertTrue(store.saveSyncWithResult());
        assertTrue(Files.exists(file));

        Files.delete(file);
        PetRegistryStore restarted = new PetRegistryStore(file);
        assertFalse(
                restarted.operationJournal().isOpsDegraded(), "the journal itself is healthy");
        assertTrue(
                restarted.isWriteBlocked(),
                "missing pets.yml with journal history must degrade fail-closed");
        assertNotNull(restarted.loadIssue());
        assertNull(restarted.lastPreservedCopy(), "no preservation copy of a missing original");
        assertFalse(Files.exists(file));

        assertFalse(restarted.saveSyncWithResult());
        assertFalse(restarted.saveAsyncWithResult().join().booleanValue());
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        restarted.putPet(
                PetRecord.createNew(
                        petId, ownerId, EntityType.WOLF, "ポチ", "world", 0, 64, 0, 20, 20, Map.of()));
        assertNull(restarted.getPet(petId), "blocked ledger must refuse mutations");
        assertFalse(restarted.setHudEnabledWithResult(ownerId, false));
        assertFalse(Files.exists(file), "blocked store must never regenerate an empty pets.yml");

        PetRegistryStore again = new PetRegistryStore(file);
        assertTrue(again.isWriteBlocked(), "degradation must persist across restarts");
        assertFalse(Files.exists(file));
    }

    @Test
    void petMissingYmlWithOnlyCorruptSiblingBlocksAndNeverRegenerates(@TempDir Path dir)
            throws Exception {
        // §8.5 PET04: ジャーナルがなくても pets.yml.corrupt-* 兄弟だけが残る消失は劣化する。
        Path file = dir.resolve("pets.yml");
        Path sibling = dir.resolve("pets.yml.corrupt-12345");
        byte[] before = write(sibling, "pets:\n  bad: [unclosed\n");

        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked(), "missing pets.yml with a corrupt sibling must degrade");
        assertNotNull(store.loadIssue());
        assertNull(store.lastPreservedCopy(), "no preservation copy of a missing original");
        assertFalse(store.saveSyncWithResult());
        assertFalse(store.saveAsyncWithResult().join().booleanValue());
        UUID petId = UUID.randomUUID();
        store.putPet(
                PetRecord.createNew(
                        petId,
                        UUID.randomUUID(),
                        EntityType.WOLF,
                        "ポチ",
                        "world",
                        0,
                        64,
                        0,
                        20,
                        20,
                        Map.of()));
        assertNull(store.getPet(petId), "blocked ledger must refuse mutations");
        assertFalse(Files.exists(file), "blocked store must never regenerate pets.yml");
        assertArrayEquals(before, Files.readAllBytes(sibling));
    }

    @Test
    void petNormalEmptyBracesIsSaveable(@TempDir Path dir) throws Exception {
        // §8.1 rationale for the fixture change: under the journal regime a normal empty
        // ledger is paired with the durable INIT journal from the verified first run, so the
        // {} file is produced by an initialized store's own save. A raw {} file with NO
        // journal is unknown-provenance legacy and now degrades (see
        // petExistingLedgerWithoutJournalDegradesAndIsNotRecreated below).
        Path file = dir.resolve("pets.yml");
        PetRegistryStore seed = new PetRegistryStore(file);
        assertTrue(seed.saveSyncWithResult(), "first-run empty save writes the normal {} ledger");
        assertEquals("{}\n", Files.readString(file, StandardCharsets.UTF_8).trim() + "\n");
        PetRegistryStore store = new PetRegistryStore(file);
        assertFalse(store.isWriteBlocked());
        store.saveSyncWithResult();
        store.saveAsyncWithResult();
        assertFalse(new PetRegistryStore(file).isWriteBlocked());
    }

    @Test
    void petExistingLedgerWithoutJournalDegradesAndIsNotRecreated(@TempDir Path dir) throws Exception {
        // §8.1/§8.7-2: an existing canonical ledger whose operation journal is missing
        // (unknown provenance) is opsDegraded — never silently recreate an empty journal
        // over it, and never write the ledger.
        Path file = dir.resolve("pets.yml");
        byte[] before = write(file, "{}\n");
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.operationJournal().isOpsDegraded());
        assertTrue(store.isWriteBlocked());
        assertFalse(store.saveSyncWithResult());
        assertFalse(Files.exists(dir.resolve("pet-ops.tsv")), "journal must not be recreated");
        assertArrayEquals(before, Files.readAllBytes(file), "existing ledger must be unchanged");
    }

    @Test
    void petOwnersOnlyFileIsNormal(@TempDir Path dir) throws Exception {
        // Same §8.1 fixture rationale as petNormalEmptyBracesIsSaveable: the owners-only
        // ledger is the zero-pet serializer output of an initialized store, so seed the
        // durable INIT journal via a genuine first-run construction first.
        Path file = dir.resolve("pets.yml");
        UUID ownerId = UUID.randomUUID();
        assertTrue(new PetRegistryStore(file).saveSyncWithResult());
        Files.writeString(
                file,
                "owners:\n"
                        + "  "
                        + ownerId
                        + ":\n"
                        + "    hud-enabled: false\n"
                        + "    classic-preferred: true\n",
                StandardCharsets.UTF_8);
        PetRegistryStore store = new PetRegistryStore(file);
        assertFalse(store.isWriteBlocked(), "owners-only file is the normal zero-pet output");
        assertFalse(store.isHudEnabled(ownerId));
        assertTrue(store.isClassicPreferred(ownerId));
        store.saveSyncWithResult();
        PetRegistryStore reloaded = new PetRegistryStore(file);
        assertFalse(reloaded.isWriteBlocked());
        assertFalse(reloaded.isHudEnabled(ownerId));
        assertTrue(reloaded.isClassicPreferred(ownerId));
    }

    @Test
    void petSyntaxDamageBlocksWritesPreservesOriginalAndCopies(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pets.yml");
        byte[] before = write(file, "pets:\n  bad: [unclosed");
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked());
        assertNotNull(store.loadIssue());
        assertTrue(store.petsOf(UUID.randomUUID()).isEmpty());
        store.saveSyncWithResult();
        store.saveAsyncWithResult();
        assertPreserved(file, before, dir, "pets.yml.corrupt-");
    }

    @Test
    void petEmptyFileBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pets.yml");
        byte[] before = write(file, "");
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked());
        store.saveSyncWithResult();
        store.saveAsyncWithResult();
        assertPreserved(file, before, dir, "pets.yml.corrupt-");
    }

    @Test
    void petPetsNonSectionBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pets.yml");
        byte[] before = write(file, "pets: []\n");
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked());
        store.saveSyncWithResult();
        assertPreserved(file, before, dir, "pets.yml.corrupt-");
    }

    @Test
    void petOwnersNonSectionBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pets.yml");
        byte[] before = write(file, "owners: []\npets: {}\n");
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked());
        store.saveSyncWithResult();
        assertPreserved(file, before, dir, "pets.yml.corrupt-");
    }

    @Test
    void petUnknownRootKeyBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pets.yml");
        byte[] before = write(file, "pets: {}\nextra: 1\n");
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked());
        store.saveSync();
        assertPreserved(file, before, dir, "pets.yml.corrupt-");
    }

    @Test
    void petAllRowsInvalidBlockWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pets.yml");
        UUID ownerId = UUID.randomUUID();
        UUID badSpeciesId = UUID.randomUUID();
        UUID badOwnerId = UUID.randomUUID();
        String content =
                "pets:\n"
                        + "  not-a-uuid:\n"
                        + "    owner: "
                        + ownerId
                        + "\n"
                        + "    species: WOLF\n"
                        + "  "
                        + badSpeciesId
                        + ":\n"
                        + "    owner: "
                        + ownerId
                        + "\n"
                        + "    species: NOT_A_SPECIES\n"
                        + "  "
                        + badOwnerId
                        + ":\n"
                        + "    owner: not-a-uuid\n"
                        + "    species: WOLF\n";
        byte[] before = write(file, content);
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked());
        assertEquals(0, store.totalCount(ownerId));
        store.saveSync();
        assertPreserved(file, before, dir, "pets.yml.corrupt-");
    }

    @Test
    void petPartialRowsBlockWritesButNormalRowRemainsReadable(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pets.yml");
        UUID ownerId = UUID.randomUUID();
        UUID goodId = UUID.randomUUID();
        UUID badId = UUID.randomUUID();
        String content =
                "pets:\n"
                        + petRow(goodId, ownerId, "WOLF", "Pup")
                        + petRow(badId, ownerId, "NOT_A_SPECIES", "Bad");
        byte[] before = write(file, content);
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked());
        assertNotNull(store.getPet(goodId), "normal row stays readable");
        assertEquals(1, store.totalCount(ownerId));
        store.saveSync();
        store.saveAsync();
        assertPreserved(file, before, dir, "pets.yml.corrupt-");
    }

    @Test
    void petRowUnknownKeyBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pets.yml");
        UUID ownerId = UUID.randomUUID();
        UUID petId = UUID.randomUUID();
        String content = "pets:\n" + petRow(petId, ownerId, "WOLF", "Pup") + "    bogus: 1\n";
        byte[] before = write(file, content);
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked());
        assertNull(store.getPet(petId));
        store.saveSync();
        assertPreserved(file, before, dir, "pets.yml.corrupt-");
    }

    @Test
    void petOwnerRowInvalidBlocksWritesButGoodOwnerRemainsReadable(@TempDir Path dir)
            throws Exception {
        Path file = dir.resolve("pets.yml");
        UUID goodOwner = UUID.randomUUID();
        UUID badOwner = UUID.randomUUID();
        String content =
                "owners:\n"
                        + "  "
                        + goodOwner
                        + ":\n"
                        + "    hud-enabled: false\n"
                        + "    classic-preferred: true\n"
                        + "  "
                        + badOwner
                        + ":\n"
                        + "    hud-enabled: \"not-a-boolean\"\n"
                        + "pets: {}\n";
        byte[] before = write(file, content);
        PetRegistryStore store = new PetRegistryStore(file);
        assertTrue(store.isWriteBlocked());
        assertFalse(store.isHudEnabled(goodOwner));
        assertTrue(store.isClassicPreferred(goodOwner));
        store.saveSync();
        assertPreserved(file, before, dir, "pets.yml.corrupt-");
    }

    // ---------- helpers ----------

    /**
     * §8.1 fixture seeding: constructs a store on the still-absent ledger (verified genuine
     * first run), which durably initializes the operation journal (INIT meta record) plus its
     * existence marker. Fixture yml written afterwards is therefore journal-paired; writing the
     * yml first would instead be a provenance-unknown legacy ledger and degrade by design.
     */
    private static void seedInitializedDeathJournal(Path file) throws Exception {
        DeathEscrowStore seed = deathStore(file, new ArrayList<>());
        assertFalse(seed.isWriteBlocked(), "genuine first-run seeding must initialize cleanly");
        assertTrue(Files.exists(file.resolveSibling("death-escrow-ops.tsv")));
        assertTrue(Files.exists(file.resolveSibling("death-escrow-ops.tsv.exists")));
        assertFalse(Files.exists(file), "seeding initializes the journal only, not the ledger");
    }

    private static DeathEscrowStore deathStore(Path file, List<Runnable> tasks) {
        Logger logger = Logger.getLogger("playerux-preservation-test-death");
        logger.setUseParentHandlers(false);
        Consumer<Runnable> runner =
                task -> {
                    tasks.add(task);
                    task.run();
                };
        return new DeathEscrowStore(file, TTL_MS, logger, runner);
    }

    private static byte[] write(Path file, String content) throws Exception {
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return Files.readAllBytes(file);
    }

    private static void assertPreserved(Path file, byte[] before, Path dir, String corruptPrefix)
            throws Exception {
        assertArrayEquals(before, Files.readAllBytes(file), "original file must be unchanged");
        boolean foundCopy = false;
        try (var stream = Files.list(dir)) {
            for (Path candidate : stream.toList()) {
                if (candidate.getFileName().toString().startsWith(corruptPrefix)
                        && java.util.Arrays.equals(before, Files.readAllBytes(candidate))) {
                    foundCopy = true;
                    break;
                }
            }
        }
        assertTrue(foundCopy, "expected a preserved corrupt copy with prefix " + corruptPrefix);
    }

    private static String deathRow(
            UUID id, UUID player, String status, long expires, String itemsBytesEntry) {
        return "  "
                + id
                + ":\n"
                + escrowFields(player.toString(), status, expires, itemsBytesEntry);
    }

    private static String escrowFields(
            String player, String status, long expires, String itemsBytesEntry) {
        return "    player: "
                + player
                + "\n"
                + "    world: world\n"
                + "    x: 1.5\n"
                + "    y: 64.0\n"
                + "    z: -2.5\n"
                + "    created: 1000\n"
                + "    expires: "
                + expires
                + "\n"
                + "    status: "
                + status
                + "\n"
                + "    items-bytes:\n"
                + "      - "
                + itemsBytesEntry
                + "\n";
    }

    private static String petRow(UUID petId, UUID ownerId, String species, String name) {
        return "  "
                + petId
                + ":\n"
                + "    owner: "
                + ownerId
                + "\n"
                + "    species: "
                + species
                + "\n"
                + "    name: "
                + name
                + "\n";
    }

    private static Player fakePlayer(UUID playerId) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> playerId;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static World fakeWorld() {
        UUID worldId = UUID.randomUUID();
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUID" -> worldId;
                                    case "getName" -> "world";
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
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
