package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-271 Lane D1 (UX04): DeathEscrowStore load hardening, blocked-state side-effect refusal, and
 * caller guards (listener/service/GUI/command) verified with side-effect counters where Bukkit
 * allows headless execution.
 */
class DeathEscrowCallerGuardTest {
    private static final long TTL_MS = 48L * 60L * 60L * 1000L;

    @BeforeAll
    static void silenceStoreLoggers() {
        Logger.getLogger(DeathEscrowStore.class.getName()).setUseParentHandlers(false);
    }

    // ---------- load hardening ----------

    @Test
    void duplicateOpenForSamePlayerBlocksWrites(@TempDir Path dir) throws Exception {
        // §8.1 fixture rationale: journal initialized via genuine first run first (see helper),
        // so the duplicate-row rejection — not provenance degradation — blocks writes.
        Path file = dir.resolve("death-escrow.yml");
        seedInitializedDeathJournal(file);
        UUID player = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        byte[] before =
                write(
                        file,
                        "escrows:\n"
                                + deathRow(UUID.randomUUID(), player, "OPEN", expires, "\"\"")
                                + deathRow(UUID.randomUUID(), player, "OPEN", expires, "\"\""));
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "two OPEN rows for one player must block writes");
        assertTrue(store.openFor(player).isPresent(), "first verified row stays readable");
        store.saveSync();
        assertPreserved(file, before, dir);
    }

    @Test
    void escrowIdCaseCollisionBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        UUID id = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        byte[] before =
                write(
                        file,
                        "escrows:\n"
                                + deathRow(id, UUID.randomUUID(), "OPEN", expires, "\"\"")
                                + "  "
                                + id.toString().toUpperCase(Locale.ROOT)
                                + ":\n"
                                + escrowFields(
                                        UUID.randomUUID().toString(), "OPEN", expires, "\"\""));
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "UUID case-collision ids must block writes");
        store.saveSync();
        assertPreserved(file, before, dir);
    }

    @Test
    void exactDuplicateEscrowKeyBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        UUID id = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        byte[] before =
                write(
                        file,
                        "escrows:\n"
                                + deathRow(id, UUID.randomUUID(), "OPEN", expires, "\"\"")
                                + deathRow(id, UUID.randomUUID(), "OPEN", expires, "\"\""));
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "exact duplicate keys must block writes");
        store.saveSync();
        assertPreserved(file, before, dir);
    }

    @Test
    void bothItemsAndItemsBytesBlocksWrites(@TempDir Path dir) throws Exception {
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
                        + "    items: []\n";
        byte[] before = write(file, content);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "items + items-bytes both present must block");
        assertTrue(store.openFor(player).isEmpty(), "ambiguous row must not be published");
        store.saveSync();
        assertPreserved(file, before, dir);
    }

    @Test
    void nestedLegacyItemTypeBlocksWrites(@TempDir Path dir) throws Exception {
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
                        + "    world: world\n"
                        + "    x: 1.5\n"
                        + "    y: 64.0\n"
                        + "    z: -2.5\n"
                        + "    created: 1000\n"
                        + "    expires: "
                        + expires
                        + "\n"
                        + "    status: OPEN\n"
                        + "    items:\n"
                        + "      - type: [STONE]\n"
                        + "        amount: 1\n";
        byte[] before = write(file, content);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "nested non-scalar legacy type must block");
        assertTrue(store.openFor(player).isEmpty());
        store.saveSync();
        assertPreserved(file, before, dir);
    }

    @Test
    void nestedItemsBytesElementBlocksWrites(@TempDir Path dir) throws Exception {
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
                        + "    world: world\n"
                        + "    x: 1.5\n"
                        + "    y: 64.0\n"
                        + "    z: -2.5\n"
                        + "    created: 1000\n"
                        + "    expires: "
                        + expires
                        + "\n"
                        + "    status: OPEN\n"
                        + "    items-bytes:\n"
                        + "      - {nested: 1}\n";
        byte[] before = write(file, content);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "non-string items-bytes element must block");
        assertTrue(store.openFor(player).isEmpty());
        store.saveSync();
        assertPreserved(file, before, dir);
    }

    @Test
    void nonFiniteCoordinateBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        String content =
                "escrows:\n"
                        + deathRowWithX(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                ".inf",
                                System.currentTimeMillis() + 3_600_000L);
        byte[] before = write(file, content);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "infinite coordinate must block");
        store.saveSync();
        assertPreserved(file, before, dir);
    }

    @Test
    void fractionalExpiresBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        long expires = System.currentTimeMillis() + 3_600_000L;
        String content =
                "escrows:\n"
                        + deathRow(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                "OPEN",
                                expires,
                                "\"\"")
                                .replace("expires: " + expires, "expires: " + expires + ".5");
        byte[] before = write(file, content);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "non-integral expires must not be truncated silently");
        store.saveSync();
        assertPreserved(file, before, dir);
    }

    @Test
    void commentOnlyExistingFileBlocksWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        byte[] before = write(file, "# hive\n");
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked(), "comment-only existing file is not a normal empty");
        store.saveSync();
        assertPreserved(file, before, dir);
    }

    @Test
    void malformedUtf8BlocksWritesAndPreservesBytes(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        byte[] before = new byte[] {(byte) 0xFF, (byte) 0xFE, 'a', '\n'};
        Files.write(file, before);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertTrue(store.isWriteBlocked());
        store.saveSync();
        assertPreserved(file, before, dir);
    }

    @Test
    void twoNormalRowsAreNotBlockedByRawKeyScan(@TempDir Path dir) throws Exception {
        // §8.1 fixture rationale: seed the durable INIT journal + marker via a genuine first
        // run before writing the normal rows, so the file is journal-paired and stays saveable.
        Path file = dir.resolve("death-escrow.yml");
        seedInitializedDeathJournal(file);
        UUID first = UUID.randomUUID();
        UUID secondPlayer = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(
                file,
                "escrows:\n"
                        + deathRow(first, UUID.randomUUID(), "OPEN", expires, "\"\"")
                        + deathRow(UUID.randomUUID(), secondPlayer, "OPEN", expires, "\"\""),
                StandardCharsets.UTF_8);
        DeathEscrowStore store = deathStore(file, new ArrayList<>());
        assertFalse(store.isWriteBlocked(), "normal writer-shaped file must stay saveable");
        store.saveSync();
        DeathEscrowStore reloaded = deathStore(file, new ArrayList<>());
        assertFalse(reloaded.isWriteBlocked());
        assertTrue(reloaded.openFor(secondPlayer).isPresent());
    }

    @Test
    void rawKeyScannerDistinguishesDuplicatesFromRepeatedItemKeys() {
        assertTrue(DeathEscrowStore.containsDuplicateOrCollidingKey("escrows:\n  a: 1\n  a: 2\n"));
        assertFalse(
                DeathEscrowStore.containsDuplicateOrCollidingKey(
                        "escrows:\n  "
                                + UUID.randomUUID()
                                + ": {}\n  "
                                + UUID.randomUUID()
                                + ": {}\n"),
                "distinct escrow ids do not collide");
        UUID id = UUID.randomUUID();
        assertTrue(
                DeathEscrowStore.containsDuplicateOrCollidingKey(
                        "escrows:\n  "
                                + id
                                + ": {}\n  "
                                + id.toString().toUpperCase(Locale.ROOT)
                                + ": {}\n"),
                "UUID case variants collide");
        assertTrue(
                DeathEscrowStore.containsDuplicateOrCollidingKey("x:\n  01: a\n  1: b\n"),
                "integer leading-zero variants collide");
        assertTrue(
                DeathEscrowStore.containsDuplicateOrCollidingKey("escrows: {a: 1, a: 2}\n"),
                "flow mapping duplicates are detected");
        assertFalse(
                DeathEscrowStore.containsDuplicateOrCollidingKey(
                        "items: [{type: STONE}, {type: DIRT}]\n"),
                "repeated keys in different flow items do not collide");
        String legacyItems =
                "escrows:\n  "
                        + id
                        + ":\n"
                        + "    items:\n"
                        + "      - type: STONE\n"
                        + "        amount: 1\n"
                        + "      - type: DIRT\n"
                        + "        amount: 2\n";
        assertFalse(
                DeathEscrowStore.containsDuplicateOrCollidingKey(legacyItems),
                "repeated keys across legacy items are legitimate");
        String legacyDuplicate =
                "escrows:\n  "
                        + id
                        + ":\n"
                        + "    items:\n"
                        + "      - type: STONE\n"
                        + "        type: DIRT\n";
        assertTrue(
                DeathEscrowStore.containsDuplicateOrCollidingKey(legacyDuplicate),
                "duplicate key inside one legacy item collides");
    }

    @Test
    void preservedCopyIsVerifiedAndNeverOverwritten(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("death-escrow.yml");
        UUID id = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        byte[] before =
                write(
                        file,
                        "escrows:\n"
                                + deathRow(id, UUID.randomUUID(), "OPEN", expires, "\"\"")
                                + "  "
                                + UUID.randomUUID()
                                + ":\n"
                                + escrowFields("not-a-uuid", "OPEN", expires, "\"\""));
        DeathEscrowStore first = deathStore(file, new ArrayList<>());
        assertTrue(first.isWriteBlocked());
        Path firstCopy = findCorruptCopy(dir).orElseThrow();
        byte[] firstCopyBytes = Files.readAllBytes(firstCopy);
        assertArrayEquals(before, firstCopyBytes);
        assertEquals(sha256Hex(before), sha256Hex(firstCopyBytes), "copy SHA-256 must match");
        assertEquals(before.length, firstCopyBytes.length, "copy size must match");

        DeathEscrowStore second = deathStore(file, new ArrayList<>());
        assertTrue(second.isWriteBlocked());
        assertArrayEquals(
                firstCopyBytes,
                Files.readAllBytes(firstCopy),
                "a later load must not overwrite the earlier preserved copy");
        assertArrayEquals(before, Files.readAllBytes(file), "original stays untouched");
    }

    @Test
    void atomicMoveFailureDoesNotFallBackToNonAtomicOverwrite(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("death-escrow.yml");
        Files.writeString(target, "original", StandardCharsets.UTF_8);
        long[] seq = {0L};
        Object lock = new Object();
        assertThrows(
                IOException.class,
                () ->
                        DeathEscrowStore.writeTextIfNewer(
                                target,
                                1L,
                                seq,
                                lock,
                                "new",
                                (tmp, dest) -> {
                                    throw new AtomicMoveNotSupportedException(
                                            tmp.toString(), dest.toString(), "test");
                                }));
        assertEquals("original", Files.readString(target), "target must be untouched on failure");
        assertEquals(0L, seq[0], "sequence must not advance on a failed atomic move");
        assertFalse(
                Files.exists(dir.resolve("death-escrow.yml.tmp")), "temp file must be cleaned up");
        assertTrue(DeathEscrowStore.writeTextIfNewer(target, 1L, seq, lock, "new"));
        assertEquals("new", Files.readString(target));
        assertEquals(1L, seq[0]);
    }

    // ---------- blocked store mutators: no side effects ----------

    @Test
    void blockedMutatorsHaveNoSideEffects(@TempDir Path dir) throws Exception {
        // §8.1 fixture rationale: journal initialized via genuine first run first, so the bad
        // row's rejection (not provenance degradation) is what blocks writes and leaves the
        // good row published as OPEN for the side-effect assertions below.
        Path file = dir.resolve("death-escrow.yml");
        seedInitializedDeathJournal(file);
        UUID goodId = UUID.randomUUID();
        long expiresPast = 2_000L;
        String content =
                "escrows:\n"
                        + deathRow(goodId, UUID.randomUUID(), "OPEN", expiresPast, "\"\"")
                        + "  "
                        + UUID.randomUUID()
                        + ":\n"
                        + escrowFields("not-a-uuid", "OPEN", expiresPast, "\"\"");
        byte[] before = write(file, content);
        List<Runnable> tasks = new ArrayList<>();
        DeathEscrowStore store = deathStore(file, tasks);
        assertTrue(store.isWriteBlocked());
        Map<UUID, DeathEscrow> byId = byIdOf(store);
        DeathEscrow good = byId.get(goodId);
        assertNotNull(good);
        assertEquals(DeathEscrow.Status.OPEN, good.status());

        DeathEscrow created =
                store.create(
                        fakePlayer(UUID.randomUUID()),
                        new Location(fakeWorld(), 1.0, 64.0, 1.0),
                        Arrays.asList((ItemStack) null));
        assertNull(created, "blocked create must refuse without creating");

        store.closeAfterPaid(good);
        store.closeAfterPaid(good, List.of());
        store.dropAllAndClose(good);
        store.finalizeEscrow(good, false);
        store.dropItems(good, List.of());
        store.expireSweep();

        assertEquals(DeathEscrow.Status.OPEN, good.status(), "blocked ops must not close");
        assertFalse(good.isPaying(), "blocked ops must not start settling/paying");
        assertSame(good, byId.get(goodId), "blocked ops must not remove or replace the row");
        assertEquals(1, byId.size(), "blocked ops must not mutate the store maps");
        assertTrue(tasks.isEmpty(), "blocked ops must not submit async saves");
        // §8.5 revised: the result boundary reports the refusal as false (never success);
        // the public void saveSync()/saveAsync() entries remain statement-compatible.
        assertFalse(store.saveSyncConfirmed(), "confirmed boundary must report blocked=false");
        assertFalse(store.saveAsyncConfirmed(), "confirmed async boundary must report blocked=false");
        assertTrue(tasks.isEmpty(), "blocked confirmed saves must not submit async tasks");
        assertArrayEquals(before, Files.readAllBytes(file), "original file must be unchanged");
    }

    // ---------- caller guards ----------

    @Test
    void deathListenerDecisionsRefuseEscrowWhileBlocked() {
        assertTrue(DeathKeepListener.shouldEscrowOnDeath(true, false));
        assertFalse(DeathKeepListener.shouldEscrowOnDeath(true, true));
        assertFalse(DeathKeepListener.shouldEscrowOnDeath(false, false));
        assertFalse(DeathKeepListener.shouldEscrowOnDeath(false, true));
        assertTrue(DeathKeepListener.shouldOpenEscrowGuiOnRespawn(true, false));
        assertFalse(DeathKeepListener.shouldOpenEscrowGuiOnRespawn(true, true));
        assertFalse(DeathKeepListener.shouldOpenEscrowGuiOnRespawn(false, false));
    }

    @Test
    void guiListenerRefusesAllLedgerActionsWhileBlocked() {
        for (String action : List.of("pay", "select_all", "clear", "close")) {
            assertEquals(
                    DeathKeepGuiListener.ClickDecision.REJECT_BLOCKED,
                    DeathKeepGuiListener.decideTopClick(true, false, true, action, 49, true),
                    action);
        }
        assertEquals(
                DeathKeepGuiListener.ClickDecision.REJECT_BLOCKED,
                DeathKeepGuiListener.decideTopClick(true, false, true, null, 0, true));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.LATER,
                DeathKeepGuiListener.decideTopClick(true, false, true, "later", 51, true),
                "closing the view without touching the ledger stays available");
        assertEquals(
                DeathKeepGuiListener.ClickDecision.IGNORE,
                DeathKeepGuiListener.decideTopClick(true, false, true, "noop", 50, true));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.IGNORE,
                DeathKeepGuiListener.decideTopClick(true, false, false, "pay", 49, true));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.CLOSE_VIEW,
                DeathKeepGuiListener.decideTopClick(false, false, true, "pay", 49, true));
        assertEquals(
                DeathKeepGuiListener.ClickDecision.PAY,
                DeathKeepGuiListener.decideTopClick(true, false, true, "pay", 49, false));
    }

    @Test
    void serviceBeginPayWhileBlockedChargesNothingAndStartsNothing(@TempDir Path dir)
            throws Exception {
        // §8.1 fixture rationale: journal initialized via genuine first run first, so the bad
        // row blocks the ledger while the good OPEN row stays readable for beginPay refusal.
        Path file = dir.resolve("death-escrow.yml");
        seedInitializedDeathJournal(file);
        UUID playerId = UUID.randomUUID();
        long expires = System.currentTimeMillis() + 3_600_000L;
        write(
                file,
                "escrows:\n"
                        + deathRow(UUID.randomUUID(), playerId, "OPEN", expires, "\"\"")
                        + "  "
                        + UUID.randomUUID()
                        + ":\n"
                        + escrowFields("not-a-uuid", "OPEN", expires, "\"\""));
        List<Runnable> tasks = new ArrayList<>();
        DeathEscrowStore store = deathStore(file, tasks);
        assertTrue(store.isWriteBlocked());
        DeathEscrow escrow = store.openFor(playerId).orElseThrow();

        List<String> messages = new ArrayList<>();
        Player player = recordingPlayer(playerId, messages);
        // plugin/pricing are null: reaching the economy/pricing path would fail the test, so
        // a clean refusal proves no charge was attempted.
        DeathKeepService service = new DeathKeepService(null, store, null);
        assertFalse(service.beginPay(player, escrow));
        assertEquals(1, messages.size());
        assertTrue(messages.get(0).contains("読込が不完全"), messages.get(0));
        assertFalse(service.isPaying(playerId), "paying flag must not be set while blocked");
        assertFalse(escrow.isPaying(), "escrow must not enter the paying state while blocked");
        assertEquals(DeathEscrow.Status.OPEN, escrow.status());
        assertTrue(tasks.isEmpty(), "no save may be submitted while blocked");
    }

    @Test
    void servicePostChargeDecisionRefundsWhileBlocked() {
        assertEquals(
                DeathKeepService.PostChargeDecision.REFUND_BLOCKED,
                DeathKeepService.decidePostCharge(true, true, true, true, true));
        assertEquals(
                DeathKeepService.PostChargeDecision.REFUND_BLOCKED,
                DeathKeepService.decidePostCharge(true, false, false, false, true));
        assertEquals(
                DeathKeepService.PostChargeDecision.FAILED_NO_REFUND,
                DeathKeepService.decidePostCharge(false, true, true, true, true));
        assertEquals(
                DeathKeepService.PostChargeDecision.DELIVER,
                DeathKeepService.decidePostCharge(true, true, true, true, false));
    }

    @Test
    void commandDecisionOpensReadOnlyWhileBlocked() {
        assertEquals(
                DeathKeepCommand.OpenDecision.NO_ESCROW,
                DeathKeepCommand.decideOpen(false, true));
        assertEquals(
                DeathKeepCommand.OpenDecision.NO_ESCROW,
                DeathKeepCommand.decideOpen(false, false));
        assertEquals(
                DeathKeepCommand.OpenDecision.OPEN_READ_ONLY,
                DeathKeepCommand.decideOpen(true, true));
        assertEquals(
                DeathKeepCommand.OpenDecision.OPEN_NORMAL,
                DeathKeepCommand.decideOpen(true, false));
    }

    @Test
    void publicVoidSaveSignaturesPreservedBehindConfirmedBoundary() throws Exception {
        // §8.5 L399 (revised): the public saveSync()/saveAsync() signatures stay void for
        // binary/source compatibility; results live on the separate package-private confirmed
        // boundary. A void call is never confirmation.
        assertEquals(void.class, DeathEscrowStore.class.getMethod("saveSync").getReturnType());
        assertEquals(void.class, DeathEscrowStore.class.getMethod("saveAsync").getReturnType());
        assertTrue(
                Modifier.isPublic(DeathEscrowStore.class.getMethod("saveSync").getModifiers()));
        assertTrue(
                Modifier.isPublic(DeathEscrowStore.class.getMethod("saveAsync").getModifiers()));
        var syncConfirmed = DeathEscrowStore.class.getDeclaredMethod("saveSyncConfirmed");
        var asyncConfirmed = DeathEscrowStore.class.getDeclaredMethod("saveAsyncConfirmed");
        assertEquals(boolean.class, syncConfirmed.getReturnType());
        assertEquals(boolean.class, asyncConfirmed.getReturnType());
        assertFalse(Modifier.isPublic(syncConfirmed.getModifiers()), "result boundary is internal");
        assertFalse(Modifier.isPublic(asyncConfirmed.getModifiers()), "result boundary is internal");
    }

    @Test
    void unconfirmedOpenIsInvisibleToCommandAndGui(@TempDir Path dir) throws Exception {
        // §8.5/§8.7-3: an OPEN yml row whose DEATH_CREATE is still PROCESSING (leftover
        // normalized to UNKNOWN at journal-first load) is quarantined from listing: the
        // command sees no escrow at all and the GUI decision closes the view (escrow not open),
        // while a normal OPEN remains command/GUI-visible.
        Path file = dir.resolve("death-escrow.yml");
        UUID escrowId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        UUID opId = UUID.randomUUID();
        long future = System.currentTimeMillis() + 3_600_000L;
        Files.writeString(
                file,
                "escrows:\n" + deathRow(escrowId, playerId, "OPEN", future, "\"\""),
                StandardCharsets.UTF_8);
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
        assertTrue(store.openFor(playerId).isEmpty(), "unconfirmed OPEN must not be listed");
        assertEquals(
                DeathKeepCommand.OpenDecision.NO_ESCROW,
                DeathKeepCommand.decideOpen(
                        store.openFor(playerId).isPresent(), store.isWriteBlocked()),
                "/deathkeep must not open a quarantined escrow");
        assertEquals(
                DeathKeepGuiListener.ClickDecision.CLOSE_VIEW,
                DeathKeepGuiListener.decideTopClick(false, false, true, "pay", 49, false),
                "GUI must close rather than operate on a non-open (quarantined) escrow");
        // Contrast: the same row with a CONFIRMED create in a sibling dir is visible normally.
        Path sub = Files.createDirectories(dir.resolve("confirmed"));
        Path file2 = sub.resolve("death-escrow.yml");
        UUID escrow2 = UUID.randomUUID();
        UUID player2 = UUID.randomUUID();
        UUID op2 = UUID.randomUUID();
        Files.writeString(
                file2,
                "escrows:\n" + deathRow(escrow2, player2, "OPEN", future, "\"\""),
                StandardCharsets.UTF_8);
        Files.writeString(
                sub.resolve("death-escrow-ops.tsv"),
                "FUDEATHOPS1\n"
                        + "BEGIN\t"
                        + op2
                        + "\tDEATH_CREATE\t0\t"
                        + escrow2
                        + "\t-\t-\t-\t1000\n"
                        + "TRANS\t"
                        + op2
                        + "\tCONFIRMED\t-\t1001\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                sub.resolve("death-escrow-ops.tsv.exists"),
                "FUDEATHOPS1-EXISTS\n",
                StandardCharsets.UTF_8);
        DeathEscrowStore confirmedStore = deathStore(file2, new ArrayList<>());
        assertTrue(confirmedStore.openFor(player2).isPresent(), "confirmed OPEN stays visible");
        assertEquals(
                DeathKeepCommand.OpenDecision.OPEN_NORMAL,
                DeathKeepCommand.decideOpen(
                        confirmedStore.openFor(player2).isPresent(),
                        confirmedStore.isWriteBlocked()));
    }

    @Test
    void guiLoreMarksBlockedViewAsReadOnly() {
        String blocked =
                plainText(
                        DeathKeepGui.buildDisplayLore(
                                List.of(), Map.of(), false, "100.00", "80.00", "80", true));
        assertTrue(blocked.contains("操作できません"), blocked);
        assertFalse(blocked.contains("クリックで買い戻し"), blocked);
        String normal =
                plainText(
                        DeathKeepGui.buildDisplayLore(
                                List.of(), Map.of(), false, "100.00", "80.00", "80"));
        assertTrue(normal.contains("クリックで買い戻し"), normal);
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
        Logger logger = Logger.getLogger("playerux-caller-guard-test-death");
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

    private static void assertPreserved(Path file, byte[] before, Path dir) throws Exception {
        assertArrayEquals(before, Files.readAllBytes(file), "original file must be unchanged");
        assertTrue(
                findCorruptCopy(dir).isPresent(),
                "expected a preserved .corrupt- copy");
        assertArrayEquals(before, Files.readAllBytes(findCorruptCopy(dir).orElseThrow()));
    }

    private static java.util.Optional<Path> findCorruptCopy(Path dir) throws Exception {
        try (var stream = Files.list(dir)) {
            return stream
                    .filter(p -> p.getFileName().toString().startsWith("death-escrow.yml.corrupt-"))
                    .findFirst();
        }
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String plainText(List<Component> lore) {
        StringBuilder out = new StringBuilder();
        for (Component line : lore) {
            out.append(PlainTextComponentSerializer.plainText().serialize(line)).append('\n');
        }
        return out.toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, DeathEscrow> byIdOf(DeathEscrowStore store) throws Exception {
        Field field = DeathEscrowStore.class.getDeclaredField("byId");
        field.setAccessible(true);
        return (Map<UUID, DeathEscrow>) field.get(store);
    }

    private static String deathRow(
            UUID id, UUID player, String status, long expires, String itemsBytesEntry) {
        return "  " + id + ":\n" + escrowFields(player.toString(), status, expires, itemsBytesEntry);
    }

    private static String deathRowWithX(UUID id, UUID player, String x, long expires) {
        return "  "
                + id
                + ":\n"
                + "    player: "
                + player
                + "\n"
                + "    world: world\n"
                + "    x: "
                + x
                + "\n"
                + "    y: 64.0\n"
                + "    z: -2.5\n"
                + "    created: 1000\n"
                + "    expires: "
                + expires
                + "\n"
                + "    status: OPEN\n"
                + "    items-bytes:\n"
                + "      - \"\"\n";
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

    private static Player fakePlayer(UUID playerId) {
        return recordingPlayer(playerId, new ArrayList<>());
    }

    private static Player recordingPlayer(UUID playerId, List<String> messages) {
        return (Player)
                Proxy.newProxyInstance(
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
                                case "isDead" -> {
                                    return false;
                                }
                                case "hasPermission" -> {
                                    return true;
                                }
                                case "sendMessage" -> {
                                    if (args != null && args.length == 1) {
                                        Object arg = args[0];
                                        messages.add(
                                                arg instanceof Component component
                                                        ? PlainTextComponentSerializer.plainText()
                                                                .serialize(component)
                                                        : String.valueOf(arg));
                                    }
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
