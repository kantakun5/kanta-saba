package dev.fugu.bags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.ToLongFunction;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.BlockType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemType;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-271 §8.2/§8.7 synthetic lifecycle tests (headless): operation-journal integrity, the four
 * generation-loss boundaries (after accept, before the effect, after the effect before confirm,
 * on async return), UNKNOWN retention across restart without auto-reexecution, save-failure
 * side-effect counters, both-sides durable confirmation (source-removal / receipt deltas +
 * {@code bags.yml} save + read-back under one op), and the Dot改訂 §8.2 escrow-link contract
 * (legacy void signatures preserved; typed {@code try*} results CONFIRMED/NOT_APPLIED/UNKNOWN/
 * UNSUPPORTED/STALE). Root cause for replacing the earlier boolean {@code lockEscrow} contract:
 * changing the public void return type broke {@code BagQueryService} compatibility (Dot改訂 §8.2).
 *
 * <p>Headless limits follow the {@link BagStorePreservationTest} precedent: paths that need a
 * live Paper item codec/meta factory are probe-guarded with {@code Assumptions} instead of
 * failing, and fake-encoded slot items are never reload-asserted as clean (their bytes are not
 * real Paper codec output). Everything else asserts journal states, in-memory counters, and
 * on-disk bytes directly.
 */
class BagOperationLifecycleTest {
    private static final Logger LOGGER = newLogger();

    static {
        // Also bootstrap at class-init (test discovery) time, not only in @BeforeAll:
        // in a shared test JVM another class may run first and poison org.bukkit.Registry
        // (its <clinit> fails without a RegistryAccess), after which installing one is
        // too late. Discovery loads this class before any test executes.
        ensureHeadlessRegistry();
    }

    @TempDir Path tempDir;

    private static Logger newLogger() {
        Logger logger = Logger.getLogger("BagOperationLifecycleTest");
        logger.setUseParentHandlers(false);
        return logger;
    }

    private Path storePath() {
        return tempDir.resolve("bags.yml");
    }

    private static Path opsPath(Path storeFile) {
        return storeFile.resolveSibling(BagOperationJournal.FILE_NAME);
    }

    private static BagStore newStore(Path path) {
        return new BagStore(path.toFile(), LOGGER);
    }

    // ---- journal file helpers (test-side TSV parse, FUBAGOPS2:
    // parentOpId, childOpId, stageKey, generation, kind, state, created, updated, payloadB64url)
    // Root cause for the index changes: Dot改訂 §8.1 requires a parent op id plus a child id and
    // fixed key per effective stage, so the v1 one-line-per-op layout was replaced by v2 rows.

    private static List<String[]> journalRows(Path opsFile) throws Exception {
        List<String[]> rows = new ArrayList<>();
        for (String line : Files.readAllLines(opsFile, StandardCharsets.UTF_8)) {
            rows.add(line.split("\t", -1));
        }
        return rows;
    }

    private static String lastStateForKind(List<String[]> rows, String kind) {
        String last = null;
        for (String[] row : rows) {
            if (row.length >= 6 && kind.equals(row[4])) {
                last = row[5];
            }
        }
        return last;
    }

    /** States of the {@code PARENT} stage child of one parent op, in file order. */
    private static List<String> statesForOp(List<String[]> rows, UUID opId) {
        List<String> states = new ArrayList<>();
        for (String[] row : rows) {
            if (row.length >= 6 && opId.toString().equals(row[0]) && "PARENT".equals(row[2])) {
                states.add(row[5]);
            }
        }
        return states;
    }

    private static boolean anyState(List<String[]> rows, String kind, String state) {
        for (String[] row : rows) {
            if (row.length >= 6 && kind.equals(row[4]) && state.equals(row[5])) {
                return true;
            }
        }
        return false;
    }

    private static boolean anyStageState(List<String[]> rows, String kind, String stage, String state) {
        for (String[] row : rows) {
            if (row.length >= 6
                    && kind.equals(row[4])
                    && stage.equals(row[2])
                    && state.equals(row[5])) {
                return true;
            }
        }
        return false;
    }

    /** Decoded recovery payload of the {@code PARENT ACCEPTED} row for a parent op. */
    private static String decodedParentPayload(List<String[]> rows, UUID parentOpId) {
        for (String[] row : rows) {
            if (row.length >= 9
                    && parentOpId.toString().equals(row[0])
                    && "PARENT".equals(row[2])
                    && "ACCEPTED".equals(row[5])) {
                return new String(Base64.getUrlDecoder().decode(row[8]), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    /** Swaps the (currently regular or missing) bags.yml for a directory so saves fail. */
    private static void replaceStoreFileWithDirectory(Path path) throws Exception {
        if (Files.isRegularFile(path)) {
            Files.delete(path);
        }
        Files.createDirectories(path);
    }

    @Test
    void confirmedCreateJournalsFullLifecycleAndReloadsClean() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        assertTrue(store.isLedgerWritable());

        BagInstance bag = store.create(BagRarity.UNCOMMON);
        assertNotNull(bag, "create must confirm synchronously before returning the instance");

        Path ops = opsPath(path);
        assertTrue(Files.isRegularFile(ops));
        List<String> rawLines = Files.readAllLines(ops, StandardCharsets.UTF_8);
        assertEquals(BagOperationJournal.HEADER, rawLines.get(0));
        List<String[]> rows = journalRows(ops);
        // Row 0 is the FUBAGOPS2 header; data rows start at index 1.
        UUID opId = UUID.fromString(rows.get(1)[0]);
        assertEquals(List.of("ACCEPTED", "PROCESSING", "CONFIRMED"), statesForOp(rows, opId));
        assertEquals("CREATE", rows.get(1)[4]);
        assertTrue(
                anyStageState(rows, "CREATE", "BAG_LEDGER", "CONFIRMED"),
                "the ledger stage must confirm separately from the parent result");
        assertFalse(store.operationJournal().isDegraded());
        assertFalse(store.operationJournal().hasUnresolved());
        assertFalse(store.isWriteHeld());

        BagStore reloaded = newStore(path);
        assertFalse(reloaded.isWriteBlocked());
        assertFalse(reloaded.isOpsDegraded());
        assertFalse(reloaded.isWriteHeld());
        assertNotNull(reloaded.get(bag.id()));
        assertEquals(BagRarity.UNCOMMON, reloaded.get(bag.id()).rarity());
    }

    @Test
    void journalCorruptTruncatedAndBadHeaderAllDegradeWithPreservation() throws Exception {
        // Corrupt middle row.
        Path dirA = Files.createDirectories(tempDir.resolve("a"));
        Path pathA = dirA.resolve("bags.yml");
        Path opsA = opsPath(pathA);
        byte[] corruptOps =
                (BagOperationJournal.HEADER + "\nnot-a-valid-row\n").getBytes(StandardCharsets.UTF_8);
        Files.write(opsA, corruptOps);
        BagStore storeA = newStore(pathA);
        assertTrue(
                storeA.isOpsDegraded(),
                "corrupt row must degrade the journal: " + storeA.operationJournal().issue());
        assertTrue(storeA.isWriteBlocked());
        assertFalse(storeA.isLedgerWritable());
        assertNull(storeA.create(BagRarity.COMMON));
        assertTrue(storeA.snapshot().isEmpty(), "degraded create must not register anything");
        // Result-bearing boundary (Dot改訂 §8.2: public saveSync stays void; root cause for
        // the rename from the earlier boolean saveSync expectation).
        assertFalse(storeA.saveSyncForOperation());
        assertEquals(
                new String(corruptOps, StandardCharsets.UTF_8),
                Files.readString(opsA, StandardCharsets.UTF_8),
                "degraded journal original must stay byte-identical");
        assertCorruptOpsCopyMatches(opsA, corruptOps);

        // Truncated tail line (no trailing newline).
        Path dirB = Files.createDirectories(tempDir.resolve("b"));
        Path pathB = dirB.resolve("bags.yml");
        String truncated =
                BagOperationJournal.HEADER
                        + "\n"
                        + UUID.randomUUID()
                        + "\t"
                        + UUID.randomUUID()
                        + "\tPARENT\t1\tCREATE\tACCEPTED\t1000\t1000\t"; // no trailing newline
        Files.write(opsPath(pathB), truncated.getBytes(StandardCharsets.UTF_8));
        BagStore storeB = newStore(pathB);
        assertTrue(storeB.isOpsDegraded(), "truncated tail must degrade the journal");
        assertNull(storeB.create(BagRarity.COMMON));

        // Bad header.
        Path dirC = Files.createDirectories(tempDir.resolve("c"));
        Path pathC = dirC.resolve("bags.yml");
        Files.writeString(opsPath(pathC), "WRONGHEADER\n", StandardCharsets.UTF_8);
        BagStore storeC = newStore(pathC);
        assertTrue(storeC.isOpsDegraded(), "bad header must degrade the journal");
        assertNull(storeC.create(BagRarity.COMMON));
    }

    private void assertCorruptOpsCopyMatches(Path opsFile, byte[] before) throws Exception {
        String prefix = opsFile.getFileName().toString() + ".corrupt-";
        boolean matches = false;
        try (var stream = Files.list(opsFile.getParent())) {
            for (Path copy : stream.filter(c -> c.getFileName().toString().startsWith(prefix)).toList()) {
                if (java.util.Arrays.equals(before, Files.readAllBytes(copy))) {
                    matches = true;
                }
            }
        }
        assertTrue(matches, "expected a non-overwriting .corrupt-* copy identical to the ops original");
    }

    @Test
    void journalFsyncFailureAtAcceptDeniesWithoutEffect() throws Exception {
        Path path = storePath();
        AtomicInteger syncCalls = new AtomicInteger();
        BagOperationJournal.Fsync alwaysFail =
                channel -> {
                    syncCalls.incrementAndGet();
                    throw new IOException("forced fsync failure");
                };
        BagStore store =
                new BagStore(path.toFile(), LOGGER, () -> false, Runnable::run, alwaysFail);

        assertNull(store.create(BagRarity.COMMON), "fsync-failed ACCEPTED must deny creation");
        assertTrue(store.snapshot().isEmpty(), "effect counter: nothing may be registered");
        assertTrue(store.isOpsDegraded(), "failed append degrades the journal for this instance");
        assertTrue(store.isWriteBlocked());
        assertFalse(Files.exists(path), "no bags.yml write may happen behind a failed accept");
        assertEquals(1, syncCalls.get());
    }

    @Test
    void journalFsyncFailureAtProcessingDeniesWithoutEffect() throws Exception {
        // Staged append order (Dot改訂 §8.1): 1st sync = PARENT ACCEPTED, 2nd = PARENT PROCESSING.
        // Failing the 2nd must still deny before any effect runs.
        Path path = storePath();
        AtomicInteger syncCalls = new AtomicInteger();
        BagOperationJournal.Fsync failSecond =
                channel -> {
                    int call = syncCalls.incrementAndGet();
                    if (call == 2) {
                        throw new IOException("forced second fsync failure");
                    }
                };
        BagStore store =
                new BagStore(path.toFile(), LOGGER, () -> false, Runnable::run, failSecond);

        assertNull(store.create(BagRarity.COMMON), "fsync-failed PROCESSING must deny before effect");
        assertTrue(store.snapshot().isEmpty(), "effect counter: registration must not have run");
        assertTrue(store.isOpsDegraded());
        assertFalse(Files.exists(path));
    }

    @Test
    void saveFailureAfterEffectMarksUnknownHoldsAndRestartRetainsUnknown() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        BagInstance bagA = store.create(BagRarity.COMMON);
        assertNotNull(bagA);
        byte[] confirmedBytes = Files.readAllBytes(path);

        replaceStoreFileWithDirectory(path);
        assertNull(store.create(BagRarity.RARE), "unconfirmed create must not return an instance");
        assertEquals(2, store.snapshot().size(), "effect ran in memory (held, not persisted)");
        assertTrue(store.isWriteHeld());
        assertFalse(store.saveSyncForOperation(), "held store must refuse shutdown-style saves");
        assertTrue(Files.isDirectory(path), "failed save must not replace the directory");
        List<String[]> rows = journalRows(opsPath(path));
        assertTrue(anyState(rows, "CREATE", "UNKNOWN"), "failed confirm must journal UNKNOWN");

        // Operator restores the last confirmed bags.yml bytes; the UNKNOWN op must survive the
        // restart as held (never auto-resolved, never re-executed) and block new writes.
        Files.delete(path);
        Files.write(path, confirmedBytes);
        BagStore restarted = newStore(path);
        assertTrue(restarted.isWriteHeld(), "UNKNOWN must be retained across restart");
        assertEquals(1, restarted.operationJournal().unresolvedCount());
        assertNotNull(restarted.get(bagA.id()));
        assertEquals(1, restarted.snapshot().size(), "the unknown create must not be replayed");
        assertNull(restarted.create(BagRarity.EPIC));
        assertEquals(1, restarted.snapshot().size());
        assertFalse(restarted.saveSyncForOperation());
        assertTrue(
                java.util.Arrays.equals(confirmedBytes, Files.readAllBytes(path)),
                "held restart must leave bags.yml byte-identical");
        List<String[]> rowsAfter = journalRows(opsPath(path));
        assertEquals(
                rows.size(),
                rowsAfter.size(),
                "no automatic re-execution may append journal rows after restart");
    }

    @Test
    void heldAfterAcceptAndAfterProcessingDenyWithoutEffect() throws Exception {
        // Boundary (a): generation/hold loss right after ACCEPTED, before PROCESSING.
        Path pathA = Files.createDirectories(tempDir.resolve("a")).resolve("a.yml");
        BagStore storeA = newStore(pathA);
        storeA.setOpPhaseHookForTest(
                (phase, opId) -> {
                    if ("accepted".equals(phase)) {
                        storeA.markWriteHeld("boundary-test");
                    }
                });
        assertNull(storeA.create(BagRarity.COMMON));
        assertTrue(storeA.snapshot().isEmpty(), "effect counter: registration must not run");
        assertEquals("DENIED", lastStateForKind(journalRows(opsPath(pathA)), "CREATE"));

        // Boundary (b): hold loss after PROCESSING persisted, before the effect is sent.
        Path pathB = Files.createDirectories(tempDir.resolve("b")).resolve("b.yml");
        BagStore storeB = newStore(pathB);
        storeB.setOpPhaseHookForTest(
                (phase, opId) -> {
                    if ("processing".equals(phase)) {
                        storeB.markWriteHeld("boundary-test");
                    }
                });
        assertNull(storeB.create(BagRarity.COMMON));
        assertTrue(storeB.snapshot().isEmpty(), "effect counter: registration must not run");
        assertEquals("DENIED", lastStateForKind(journalRows(opsPath(pathB)), "CREATE"));
    }

    @Test
    void heldAfterEffectBeforeConfirmMarksUnknown() throws Exception {
        // Boundary (c): hold/generation loss after the external effect, before domain confirm.
        Path path = storePath();
        BagStore store = newStore(path);
        store.setOpPhaseHookForTest(
                (phase, opId) -> {
                    if ("effect-done".equals(phase)) {
                        store.markWriteHeld("boundary-test");
                    }
                });

        assertNull(store.create(BagRarity.COMMON), "unconfirmed create must not hand out the instance");
        assertEquals(1, store.snapshot().size(), "effect ran in memory and is now held");
        assertTrue(store.isWriteHeld());
        assertFalse(Files.exists(path), "held confirm must not write bags.yml");
        assertTrue(
                anyState(journalRows(opsPath(path)), "CREATE", "UNKNOWN"),
                "post-effect hold loss must journal UNKNOWN");
    }

    @Test
    void asyncSaveQueueIsNotSuccessAndLateHoldRefusesWrite() throws Exception {
        // Boundary (d): the async write executes after the store was held; it must refuse.
        Path path = storePath();
        AtomicInteger submitted = new AtomicInteger();
        List<Runnable> tasks = new ArrayList<>();
        BagStore store =
                new BagStore(
                        path.toFile(),
                        LOGGER,
                        () -> true,
                        task -> {
                            submitted.incrementAndGet();
                            tasks.add(task);
                        });
        BagInstance bag = store.create(BagRarity.COMMON);
        assertNotNull(bag);
        assertEquals(0, submitted.get(), "confirmed create does not use the async queue");
        byte[] confirmedBytes = Files.readAllBytes(path);

        // Result-bearing async boundary (Dot改訂 §8.2: public saveAsync stays void).
        CompletableFuture<Boolean> future = store.saveAsyncWithResult();
        assertEquals(1, submitted.get());
        assertFalse(future.isDone(), "queue submission alone must never count as success");

        store.markWriteHeld("boundary-test");
        tasks.get(0).run();
        assertFalse(future.get(), "late-executing write must refuse under the hold");
        assertTrue(
                java.util.Arrays.equals(confirmedBytes, Files.readAllBytes(path)),
                "refused late write must leave bags.yml byte-identical");
    }

    @Test
    void danglingProcessingOpRestartsAsUnknownWithoutAutoReexecution() throws Exception {
        Path path = storePath();
        BagStore first = newStore(path);
        assertNotNull(first.create(BagRarity.COMMON));
        byte[] bagsBefore = Files.readAllBytes(path);

        // Simulate a crash after PROCESSING was synced but before any outcome was journaled.
        Path ops = opsPath(path);
        BagOperationJournal journal =
                new BagOperationJournal(ops, LOGGER, BagOperationJournal.FORCE_TRUE);
        UUID crashedOp = UUID.randomUUID();
        assertTrue(journal.append(crashedOp, "GUI_WITHDRAW", 1L, BagOperationJournal.State.ACCEPTED, "bag=manual"));
        assertTrue(journal.append(crashedOp, "GUI_WITHDRAW", 1L, BagOperationJournal.State.PROCESSING, ""));
        byte[] opsBeforeRestart = Files.readAllBytes(ops);

        BagStore restarted = newStore(path);
        assertEquals(
                BagOperationJournal.State.UNKNOWN,
                restarted.operationJournal().stateOf(crashedOp),
                "PROCESSING must be retained as UNKNOWN after restart");
        assertTrue(restarted.isWriteHeld());
        assertNull(restarted.create(BagRarity.COMMON), "held restart must refuse new operations");
        assertFalse(restarted.saveSyncForOperation());
        assertTrue(
                java.util.Arrays.equals(opsBeforeRestart, Files.readAllBytes(ops)),
                "restart must not auto-resolve or append for the dangling operation");
        assertTrue(java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)));
    }

    @Test
    void escrowLinkVoidRestoredAndTypedResultConfirmedOnly() throws Exception {
        // Root cause for replacing the old boolean contract: Dot改訂 §8.2 requires the original
        // public void lockEscrow/unlockEscrow signatures to survive; the typed try* entry (with
        // EscrowLinkResult) is the only confirmation-bearing death-escrow link.
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.RARE);
        assertNotNull(bag);
        ItemStack shell = fakeShell(bag.id(), BagRarity.RARE);
        assertTrue(service.isLedgerWritable());
        assertEquals(1, service.deathKeepLinkVersion());
        long generation = service.bagLoadGeneration();
        assertEquals(store.loadGeneration(), generation);
        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryLockEscrowForDeathKeep(shell, "op-lock-1", generation, 7L),
                "save + read-back confirmed lock must return CONFIRMED");
        assertEquals(BagInstance.Lock.ESCROW, bag.lock());
        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryUnlockEscrowForDeathKeep(shell, "op-unlock-1", generation, 7L),
                "confirmed unlock must return CONFIRMED");
        assertEquals(BagInstance.Lock.NONE, bag.lock());
        assertEquals(
                BagQueryService.EscrowLinkResult.NOT_APPLIED,
                service.tryLockEscrowForDeathKeep(null, "op-null", generation, 7L),
                "unresolvable stack is provably not applied");

        // Legacy void entries still apply on a clean ledger, but carry no confirmation value.
        service.lockEscrow(shell);
        assertEquals(BagInstance.Lock.ESCROW, bag.lock(), "void lock applies when writable");
        service.unlockEscrow(shell);
        assertEquals(BagInstance.Lock.NONE, bag.lock(), "void unlock applies when writable");

        // Held path: NOT_APPLIED before any effect, lock untouched; void must not apply either.
        // Own subdirectory: each store owns its sibling bags-ops.tsv journal.
        Path heldPath = Files.createDirectories(tempDir.resolve("held")).resolve("held.yml");
        BagStore heldStore = newStore(heldPath);
        BagService heldService = new BagService(heldStore, new BagGui());
        BagInstance heldBag = heldStore.create(BagRarity.COMMON);
        assertNotNull(heldBag);
        ItemStack heldShell = fakeShell(heldBag.id(), BagRarity.COMMON);
        heldStore.markWriteHeld("boundary-test");
        assertFalse(heldService.isLedgerWritable());
        assertEquals(
                BagQueryService.EscrowLinkResult.NOT_APPLIED,
                heldService.tryLockEscrowForDeathKeep(
                        heldShell, "op-held-lock", heldService.bagLoadGeneration(), 3L),
                "held lock is certain NOT_APPLIED, not a success and not UNKNOWN");
        assertEquals(
                BagQueryService.EscrowLinkResult.NOT_APPLIED,
                heldService.tryUnlockEscrowForDeathKeep(
                        heldShell, "op-held-unlock", heldService.bagLoadGeneration(), 3L));
        heldService.lockEscrow(heldShell);
        assertEquals(BagInstance.Lock.NONE, heldBag.lock(), "no effect may run while held");

        // Save-failure path: effect runs but confirmation fails -> UNKNOWN + held.
        Path failPath = Files.createDirectories(tempDir.resolve("fail")).resolve("fail.yml");
        BagStore failStore = newStore(failPath);
        BagService failService = new BagService(failStore, new BagGui());
        BagInstance failBag = failStore.create(BagRarity.COMMON);
        assertNotNull(failBag);
        ItemStack failShell = fakeShell(failBag.id(), BagRarity.COMMON);
        replaceStoreFileWithDirectory(failPath);
        assertEquals(
                BagQueryService.EscrowLinkResult.UNKNOWN,
                failService.tryLockEscrowForDeathKeep(
                        failShell, "op-fail-lock", failService.bagLoadGeneration(), 5L),
                "unconfirmed lock after the effect must be UNKNOWN, never a success");
        assertTrue(failStore.isWriteHeld());
        assertTrue(
                anyState(journalRows(opsPath(failPath)), "LOCK_ESCROW", "UNKNOWN"),
                "failed lock confirmation must journal UNKNOWN");
    }

    @Test
    void guiDepositWithdrawConfirmedOnlyWithSideEffectCounters() throws Exception {
        assumeHeadlessRegistryUsable();
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.RARE);
        assertNotNull(bag);
        bag.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 3L);

        ItemStack[] storage = new ItemStack[36];
        storage[0] = new FakeItemStack(Material.DIAMOND, 5, Map.of());
        PlayerInventory inv = fakePlayerInventory(storage);
        Player player = fakePlayer(inv);

        BagService.GuiDepositResult deposit = service.guiDeposit(player, bag, inv, 0);
        assertEquals(BagStore.OpOutcome.CONFIRMED, deposit.outcome());
        assertEquals(5L, deposit.accepted());
        assertEquals(8L, bag.slot(0).count(), "similar slot must absorb the deposit");
        assertNull(storage[0], "player stack must be consumed by the confirmed deposit");
        assertTrue(anyState(journalRows(opsPath(path)), "GUI_DEPOSIT", "CONFIRMED"));
        // Dot改訂 §8.1/§8.2: source removal, bag receipt, ledger save, and the parent result are
        // separate stage children of one op and must each confirm before success is reported.
        assertTrue(anyStageState(journalRows(opsPath(path)), "GUI_DEPOSIT", "SOURCE_REMOVAL", "CONFIRMED"));
        assertTrue(anyStageState(journalRows(opsPath(path)), "GUI_DEPOSIT", "BAG_RECEIPT", "CONFIRMED"));
        assertTrue(anyStageState(journalRows(opsPath(path)), "GUI_DEPOSIT", "BAG_LEDGER", "CONFIRMED"));
        assertTrue(anyStageState(journalRows(opsPath(path)), "GUI_DEPOSIT", "PARENT", "CONFIRMED"));

        BagService.GuiWithdrawResult withdraw = service.guiWithdraw(player, bag, 0, 3L);
        assertEquals(BagStore.OpOutcome.CONFIRMED, withdraw.outcome());
        assertEquals(5L, bag.slot(0).count());
        assertTrue(
                containsAmount(storage, Material.DIAMOND, 3),
                "withdrawn stack must reach the player inventory only behind CONFIRMED");

        // Save failure after the deposit effect: UNKNOWN, held, no success-shaped outcome.
        replaceStoreFileWithDirectory(path);
        storage[1] = new FakeItemStack(Material.EMERALD, 4, Map.of());
        BagService.GuiDepositResult failed = service.guiDeposit(player, bag, inv, 1);
        assertEquals(BagStore.OpOutcome.UNKNOWN, failed.outcome());
        assertEquals(0L, failed.accepted(), "unconfirmed deposit must report no accepted count");
        assertTrue(store.isWriteHeld());
        assertTrue(anyState(journalRows(opsPath(path)), "GUI_DEPOSIT", "UNKNOWN"));
    }

    @Test
    void autoDepositReturnsTakenOnlyOnConfirmed() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.RARE);
        assertNotNull(bag);
        bag.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 3L);

        ItemStack[] storage = new ItemStack[36];
        storage[1] = fakeShell(bag.id(), BagRarity.RARE);
        Player player = fakePlayer(fakePlayerInventory(storage));

        assertEquals(
                5L,
                service.autoDeposit(player, new FakeItemStack(Material.DIAMOND, 5, Map.of())),
                "corresponding ground item stays only behind a confirmed deposit");
        assertEquals(8L, bag.slot(0).count());
        assertTrue(anyState(journalRows(opsPath(path)), "AUTO_DEPOSIT", "CONFIRMED"));

        Path failPath = Files.createDirectories(tempDir.resolve("fail")).resolve("fail.yml");
        BagStore failStore = newStore(failPath);
        BagService failService = new BagService(failStore, new BagGui());
        BagInstance failBag = failStore.create(BagRarity.RARE);
        assertNotNull(failBag);
        failBag.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 3L);
        ItemStack[] failStorage = new ItemStack[36];
        failStorage[1] = fakeShell(failBag.id(), BagRarity.RARE);
        Player failPlayer = fakePlayer(fakePlayerInventory(failStorage));
        replaceStoreFileWithDirectory(failPath);
        assertEquals(
                0L,
                failService.autoDeposit(
                        failPlayer, new FakeItemStack(Material.DIAMOND, 5, Map.of())),
                "UNKNOWN deposit must report 0 so the pickup stays vanilla-side");
        assertTrue(failStore.isWriteHeld());
        assertTrue(anyState(journalRows(opsPath(failPath)), "AUTO_DEPOSIT", "UNKNOWN"));
    }

    @Test
    void guiWithdrawFullInventoryDeniedWithoutJournalSaveOrSideEffects() throws Exception {
        // B-271追加: a full player inventory withdraws nothing and journals/saves nothing.
        // The pre-effect room re-verification in guiWithdraw must DENY before runOperation,
        // so there is no overflow drop, no UNKNOWN hold, and no ground duplicate on restart.
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.RARE);
        assertNotNull(bag);
        bag.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 5L);
        ItemStack[] storage = new ItemStack[36];
        for (int i = 0; i < storage.length; i++) {
            storage[i] = new FakeItemStack(Material.DIRT, 1, Map.of());
        }
        Player player = fakePlayer(fakePlayerInventory(storage));
        byte[] bagsBefore = Files.readAllBytes(path);
        byte[] opsBefore = Files.readAllBytes(opsPath(path));

        BagService.GuiWithdrawResult result = service.guiWithdraw(player, bag, 0, 64L);

        assertEquals(BagStore.OpOutcome.DENIED, result.outcome());
        assertEquals(5L, bag.slot(0).count(), "bag contents must be untouched");
        for (ItemStack stack : storage) {
            assertEquals(Material.DIRT, stack.getType());
            assertEquals(1, stack.getAmount());
        }
        assertFalse(store.isWriteHeld(), "full-inventory withdraw must not hold the ledger");
        assertFalse(store.isOpsDegraded());
        assertTrue(
                java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)),
                "no bags.yml save may happen for a refused withdraw");
        assertTrue(
                java.util.Arrays.equals(opsBefore, Files.readAllBytes(opsPath(path))),
                "no journal append may happen for a refused withdraw");
        assertFalse(anyState(journalRows(opsPath(path)), "GUI_WITHDRAW", "UNKNOWN"));
    }

    @Test
    void guiWithdrawPartialRoomCapsRequestToAvailableRoom() throws Exception {
        // B-271追加: requesting more than fits is capped to the available room (one similar
        // stack with 4 left), and only that capped quantity moves under a CONFIRMED op.
        assumeHeadlessRegistryUsable();
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.RARE);
        assertNotNull(bag);
        bag.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 10L);
        ItemStack[] storage = new ItemStack[36];
        for (int i = 0; i < storage.length; i++) {
            storage[i] = new FakeItemStack(Material.DIRT, 1, Map.of());
        }
        storage[35] = new FakeItemStack(Material.DIAMOND, 60, Map.of());
        Player player = fakePlayer(fakeStackingPlayerInventory(storage));

        BagService.GuiWithdrawResult result = service.guiWithdraw(player, bag, 0, 64L);

        assertEquals(BagStore.OpOutcome.CONFIRMED, result.outcome());
        assertEquals(6L, bag.slot(0).count(), "exactly the 4 that fit must leave the bag");
        assertEquals(64, storage[35].getAmount(), "the similar stack must be topped up to full");
        assertFalse(store.isWriteHeld());
        assertTrue(anyState(journalRows(opsPath(path)), "GUI_WITHDRAW", "CONFIRMED"));
    }

    @Test
    void autoDepositWithoutCandidateOrRoomDeniesWithoutJournalOrSave() throws Exception {
        // B-271追加 (P1 pickup): no candidate bag, a bag that does not store the type, and a
        // matching bag with zero room are all provable no-ops. The detailed entry must answer
        // DENIED without runOperation: no journal append, no fsync-driven save, no bag change.
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.COMMON);
        assertNotNull(bag);
        // COMMON max stack is 512: this matching slot is completely full.
        bag.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 512L);
        byte[] bagsBefore = Files.readAllBytes(path);
        byte[] opsBefore = Files.readAllBytes(opsPath(path));

        // (a) No bag shell carried at all.
        ItemStack[] emptyStorage = new ItemStack[36];
        Player noBagPlayer = fakePlayer(fakePlayerInventory(emptyStorage));
        BagService.AutoDepositResult noBag =
                service.autoDepositDetailed(
                        noBagPlayer, new FakeItemStack(Material.DIAMOND, 5, Map.of()), new FakeGround(5));
        assertEquals(BagStore.OpOutcome.DENIED, noBag.outcome());
        assertEquals(0L, noBag.taken());
        assertEquals(
                0L,
                service.autoDeposit(
                        noBagPlayer, new FakeItemStack(Material.DIAMOND, 5, Map.of())),
                "legacy long entry stays 0 on the fast path");

        // (b) Bag carried and type matches, but the matching slot has zero room.
        ItemStack[] shellStorage = new ItemStack[36];
        shellStorage[1] = fakeShell(bag.id(), BagRarity.COMMON);
        Player shellPlayer = fakePlayer(fakePlayerInventory(shellStorage));
        FakeGround ground = new FakeGround(5);
        BagService.AutoDepositResult full =
                service.autoDepositDetailed(
                        shellPlayer, new FakeItemStack(Material.DIAMOND, 5, Map.of()), ground);
        assertEquals(BagStore.OpOutcome.DENIED, full.outcome());
        assertEquals(0L, full.taken());
        assertEquals(5, ground.currentAmount(), "the ground side must be untouched");
        assertEquals(512L, bag.slot(0).count());

        // (c) Bag carried but the incoming type is not stored in it (no matching slot).
        BagService.AutoDepositResult noMatch =
                service.autoDepositDetailed(
                        shellPlayer, new FakeItemStack(Material.EMERALD, 5, Map.of()), new FakeGround(5));
        assertEquals(BagStore.OpOutcome.DENIED, noMatch.outcome());
        assertEquals(0L, noMatch.taken());

        assertFalse(store.isWriteHeld());
        assertFalse(store.isOpsDegraded());
        assertTrue(
                java.util.Arrays.equals(opsBefore, Files.readAllBytes(opsPath(path))),
                "fast-path pickups must append no journal rows");
        assertTrue(
                java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)),
                "fast-path pickups must not save bags.yml");
        assertFalse(anyState(journalRows(opsPath(path)), "AUTO_DEPOSIT", "ACCEPTED"));
    }

    @Test
    void deleteAndStripOutcomesAreConfirmedOnly() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());

        BagInstance bag = store.create(BagRarity.EPIC);
        assertNotNull(bag);
        Map<NamespacedKey, Object> vanishPdc = new LinkedHashMap<>();
        vanishPdc.put(NamespacedKey.fromString("fugu:enchant_true_vanishing_curse"), 2048);
        bag.setSlot(1, new FakeItemStack(Material.DIAMOND_SWORD, 1, vanishPdc), 1L);
        assertEquals(1, service.stripVanishingItemsInBag(bag.id()));
        assertTrue(bag.slot(1).isEmpty());
        assertTrue(anyState(journalRows(opsPath(path)), "STRIP_VANISHING", "CONFIRMED"));

        assertTrue(service.deleteBagInstance(bag.id()));
        assertNull(store.get(bag.id()));
        assertFalse(service.deleteBagInstance(bag.id()), "absent instance stays a plain false");
        assertTrue(anyState(journalRows(opsPath(path)), "DELETE", "CONFIRMED"));

        // Held store: no strip/delete effect at all.
        Path heldPath = Files.createDirectories(tempDir.resolve("held")).resolve("held.yml");
        BagStore heldStore = newStore(heldPath);
        BagService heldService = new BagService(heldStore, new BagGui());
        BagInstance heldBag = heldStore.create(BagRarity.EPIC);
        assertNotNull(heldBag);
        heldBag.setSlot(1, new FakeItemStack(Material.DIAMOND_SWORD, 1, vanishPdc), 1L);
        heldStore.markWriteHeld("boundary-test");
        assertFalse(heldService.deleteBagInstance(heldBag.id()));
        assertNotNull(heldStore.get(heldBag.id()));
        assertEquals(0, heldService.stripVanishingItemsInBag(heldBag.id()));
        assertFalse(heldBag.slot(1).isEmpty(), "held strip must not clear the vanishing slot");
    }

    @Test
    void createBagIssuesNoItemWhenOutcomeUnknown() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        // Headless shell seam: the default factory builds a real ItemStack, which needs a
        // live Paper registry and fails headless before the save-failure path is reached.
        service.setShellFactoryForTest(instance -> fakeShell(instance.id(), instance.rarity()));
        replaceStoreFileWithDirectory(path);

        assertNull(
                service.createBag(BagRarity.COMMON),
                "no physical bag item may be issued without CONFIRMED");
        assertTrue(store.isWriteHeld());
        assertTrue(anyState(journalRows(opsPath(path)), "CREATE", "UNKNOWN"));
        assertFalse(
                anyStageState(journalRows(opsPath(path)), "CREATE", "PARENT", "CONFIRMED"),
                "unconfirmed create must never reach parent CONFIRMED");
    }

    @Test
    void escrowLinkDefaultsUnsupportedAndVoidSignaturesPreserved() throws Exception {
        assertEquals(
                void.class,
                BagQueryService.class.getMethod("lockEscrow", ItemStack.class).getReturnType(),
                "legacy void lockEscrow signature must be preserved");
        assertEquals(
                void.class,
                BagQueryService.class.getMethod("unlockEscrow", ItemStack.class).getReturnType(),
                "legacy void unlockEscrow signature must be preserved");
        BagQueryService legacy = new LegacyStubBagQueryService();
        assertEquals(0, legacy.deathKeepLinkVersion());
        assertEquals(-1L, legacy.bagLoadGeneration());
        assertFalse(legacy.isLedgerWritable(), "older implementations must fail closed");
        assertEquals(
                BagQueryService.EscrowLinkResult.UNSUPPORTED,
                legacy.tryLockEscrowForDeathKeep(null, "shared", 1L, 1L));
        assertEquals(
                BagQueryService.EscrowLinkResult.UNSUPPORTED,
                legacy.tryUnlockEscrowForDeathKeep(null, "shared", 1L, 1L));
    }

    @Test
    void tryLockEscrowConfirmedRecordsSharedOpAndBothGenerationsIdempotently() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.RARE);
        assertNotNull(bag);
        ItemStack shell = fakeShell(bag.id(), BagRarity.RARE);
        long generation = service.bagLoadGeneration();

        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryLockEscrowForDeathKeep(shell, "deathkeep-op-42", generation, 7L));
        // The shared op id maps deterministically to the journal parent id per (shared, bag,
        // kind): the same shared op on another bag or for unlock derives a different parent.
        UUID parent =
                UUID.nameUUIDFromBytes(
                        ("bag-deathkeep:deathkeep-op-42:bag=" + bag.id() + ":kind=LOCK_ESCROW")
                                .getBytes(StandardCharsets.UTF_8));
        List<String[]> rows = journalRows(opsPath(path));
        String payload = decodedParentPayload(rows, parent);
        assertNotNull(payload, "parent ACCEPTED row must carry the recovery payload");
        assertTrue(payload.contains("shared=deathkeep-op-42"), payload);
        assertTrue(payload.contains("bagGen=" + generation), payload);
        assertTrue(payload.contains("peerGen=7"), payload);
        assertTrue(payload.contains("bag=" + bag.id()), payload);
        assertTrue(payload.contains("kind=LOCK_ESCROW"), payload);
        assertEquals(BagOperationJournal.State.CONFIRMED, store.operationJournal().parentState(parent));
        assertEquals(
                BagOperationJournal.State.CONFIRMED,
                store.operationJournal().childState(parent, "BAG_LEDGER"));
        assertEquals(
                BagOperationJournal.State.CONFIRMED,
                store.operationJournal().childState(parent, "EFFECT"));

        // Idempotent retry under the same shared op: journaled CONFIRMED answers without
        // re-applying the effect (revision must not move), even with a stale expected generation.
        long revision = bag.revision();
        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryLockEscrowForDeathKeep(shell, "deathkeep-op-42", generation + 99L, 7L));
        assertEquals(revision, bag.revision(), "retry must not re-apply the lock effect");
        assertEquals(BagInstance.Lock.ESCROW, bag.lock());

        // A UUID-shaped shared op id derives its parent per (shared, bag, kind) like any other
        // shared id (it never passes through unchanged, so it cannot collide across bags).
        UUID uuidShared = UUID.randomUUID();
        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryUnlockEscrowForDeathKeep(shell, uuidShared.toString(), generation, 8L));
        UUID unlockParent =
                UUID.nameUUIDFromBytes(
                        ("bag-deathkeep:" + uuidShared + ":bag=" + bag.id() + ":kind=UNLOCK_ESCROW")
                                .getBytes(StandardCharsets.UTF_8));
        assertTrue(store.operationJournal().hasParent(unlockParent));
        assertFalse(
                store.operationJournal().hasParent(uuidShared),
                "the raw shared id must not be the journal parent");
        assertEquals(BagInstance.Lock.NONE, bag.lock());
    }

    @Test
    void tryEscrowLinkStaleAppliesNothing() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.COMMON);
        assertNotNull(bag);
        ItemStack shell = fakeShell(bag.id(), BagRarity.COMMON);
        assertEquals(
                BagQueryService.EscrowLinkResult.STALE,
                service.tryLockEscrowForDeathKeep(
                        shell, "stale-op", service.bagLoadGeneration() + 99L, 1L));
        assertEquals(BagInstance.Lock.NONE, bag.lock(), "stale generation must apply nothing");
        assertFalse(
                anyState(journalRows(opsPath(path)), "LOCK_ESCROW", "ACCEPTED"),
                "a stale refusal happens before any journal/effect work");
    }

    /** Expected journal parent for one (shared op, bag, kind) triple under the current derivation. */
    private static UUID expectedEscrowParent(String shared, UUID bagId, String kind) {
        return UUID.nameUUIDFromBytes(
                ("bag-deathkeep:" + shared + ":bag=" + bagId + ":kind=" + kind)
                        .getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void sharedOpLocksEachBagAndUnlocksUnderSameSharedOp() throws Exception {
        // P1-1 regression: one shared death-escrow op is presented once per bag. The second
        // bag must really lock (not replay the first bag's CONFIRMED), lock->unlock under the
        // same shared op must really unlock, and only the exact same (shared, bag, kind)
        // retry is idempotent.
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag1 = store.create(BagRarity.RARE);
        BagInstance bag2 = store.create(BagRarity.RARE);
        assertNotNull(bag1);
        assertNotNull(bag2);
        ItemStack shell1 = fakeShell(bag1.id(), BagRarity.RARE);
        ItemStack shell2 = fakeShell(bag2.id(), BagRarity.RARE);
        long generation = service.bagLoadGeneration();
        String shared = "deathkeep-op-multi";

        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryLockEscrowForDeathKeep(shell1, shared, generation, 7L));
        assertEquals(BagInstance.Lock.ESCROW, bag1.lock());
        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryLockEscrowForDeathKeep(shell2, shared, generation, 7L));
        assertEquals(
                BagInstance.Lock.ESCROW,
                bag2.lock(),
                "second bag under the same shared op must actually be locked");
        UUID lockParent1 = expectedEscrowParent(shared, bag1.id(), "LOCK_ESCROW");
        UUID lockParent2 = expectedEscrowParent(shared, bag2.id(), "LOCK_ESCROW");
        assertFalse(lockParent1.equals(lockParent2), "each bag gets its own journal parent");
        assertEquals(
                BagOperationJournal.State.CONFIRMED, store.operationJournal().parentState(lockParent1));
        assertEquals(
                BagOperationJournal.State.CONFIRMED, store.operationJournal().parentState(lockParent2));
        List<String[]> rows = journalRows(opsPath(path));
        String payload2 = decodedParentPayload(rows, lockParent2);
        assertNotNull(payload2);
        assertTrue(payload2.contains("bag=" + bag2.id()), payload2);
        assertTrue(payload2.contains("kind=LOCK_ESCROW"), payload2);
        assertTrue(payload2.contains("shared=" + shared), payload2);

        // Same (shared, bag, kind) retry: journaled CONFIRMED, effect not re-applied.
        long revision1 = bag1.revision();
        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryLockEscrowForDeathKeep(shell1, shared, generation + 99L, 7L));
        assertEquals(revision1, bag1.revision(), "same-bag same-kind retry must not re-apply");

        // lock -> unlock under the SAME shared op must really unlock each bag.
        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryUnlockEscrowForDeathKeep(shell1, shared, generation, 7L));
        assertEquals(
                BagInstance.Lock.NONE, bag1.lock(), "unlock under the lock's shared op must apply");
        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryUnlockEscrowForDeathKeep(shell2, shared, generation, 7L));
        assertEquals(BagInstance.Lock.NONE, bag2.lock());
        assertEquals(
                BagOperationJournal.State.CONFIRMED,
                store.operationJournal().parentState(
                        expectedEscrowParent(shared, bag1.id(), "UNLOCK_ESCROW")));
        assertEquals(
                BagOperationJournal.State.CONFIRMED,
                store.operationJournal().parentState(
                        expectedEscrowParent(shared, bag2.id(), "UNLOCK_ESCROW")));
    }

    @Test
    void sharedOpSecondBagFailureStaysUnknownFirstStaysConfirmed() throws Exception {
        // P1-1 partial failure: under one shared op the first bag confirms, the second bag's
        // save fails -> UNKNOWN/held for that bag only; the first bag's CONFIRMED stands.
        Path failPath = tempDir.resolve("fail-multi.yml");
        BagStore failStore = newStore(failPath);
        BagService failService = new BagService(failStore, new BagGui());
        BagInstance bagA = failStore.create(BagRarity.COMMON);
        BagInstance bagB = failStore.create(BagRarity.COMMON);
        assertNotNull(bagA);
        assertNotNull(bagB);
        ItemStack shellA = fakeShell(bagA.id(), BagRarity.COMMON);
        ItemStack shellB = fakeShell(bagB.id(), BagRarity.COMMON);
        long generation = failService.bagLoadGeneration();
        String shared = "deathkeep-op-partial-fail";

        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                failService.tryLockEscrowForDeathKeep(shellA, shared, generation, 3L));
        replaceStoreFileWithDirectory(failPath);
        assertEquals(
                BagQueryService.EscrowLinkResult.UNKNOWN,
                failService.tryLockEscrowForDeathKeep(shellB, shared, generation, 3L),
                "the second bag must not inherit the first bag's CONFIRMED");
        assertTrue(failStore.isWriteHeld());
        assertEquals(
                BagOperationJournal.State.CONFIRMED,
                failStore.operationJournal().parentState(
                        expectedEscrowParent(shared, bagA.id(), "LOCK_ESCROW")));
        assertEquals(
                BagOperationJournal.State.UNKNOWN,
                failStore.operationJournal().parentState(
                        expectedEscrowParent(shared, bagB.id(), "LOCK_ESCROW")));
    }

    @Test
    void autoDepositGroundReductionReconcilesBothSides() throws Exception {
        // P1-2 normal/partial: the ground reduction runs inside the effect and the verifier
        // requires ground decrease == bag increase for the same op before CONFIRMED.
        assumeVanillaStackProbe();
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.RARE);
        assertNotNull(bag);
        bag.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 3L);
        ItemStack[] storage = new ItemStack[36];
        storage[1] = fakeShell(bag.id(), BagRarity.RARE);
        Player player = fakePlayer(fakePlayerInventory(storage));

        FakeGround ground = new FakeGround(5);
        assertEquals(
                5L,
                service.autoDeposit(player, new FakeItemStack(Material.DIAMOND, 5, Map.of()), ground));
        assertEquals(8L, bag.slot(0).count());
        assertEquals(0, ground.currentAmount(), "full take must remove the ground side in-effect");
        List<String[]> rows = journalRows(opsPath(path));
        assertTrue(anyStageState(rows, "AUTO_DEPOSIT", "SOURCE_REMOVAL", "CONFIRMED"));
        assertTrue(anyStageState(rows, "AUTO_DEPOSIT", "BAG_RECEIPT", "CONFIRMED"));
        assertTrue(anyStageState(rows, "AUTO_DEPOSIT", "PARENT", "CONFIRMED"));

        // Partial fill: bag accepts only 2 of 5, so exactly 2 must leave the ground.
        Path partialPath =
                Files.createDirectories(tempDir.resolve("partial-ground"))
                        .resolve("partial-ground.yml");
        BagStore partialStore = newStore(partialPath);
        BagService partialService = new BagService(partialStore, new BagGui());
        BagInstance partialBag = partialStore.create(BagRarity.COMMON);
        assertNotNull(partialBag);
        partialBag.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 510L);
        ItemStack[] partialStorage = new ItemStack[36];
        partialStorage[1] = fakeShell(partialBag.id(), BagRarity.COMMON);
        Player partialPlayer = fakePlayer(fakePlayerInventory(partialStorage));
        FakeGround partialGround = new FakeGround(5);
        assertEquals(
                2L,
                partialService.autoDeposit(
                        partialPlayer, new FakeItemStack(Material.DIAMOND, 5, Map.of()), partialGround),
                "COMMON max stack 512 minus 510 leaves room for exactly 2");
        assertEquals(512L, partialBag.slot(0).count());
        assertEquals(3, partialGround.currentAmount(), "source decrease must equal bag increase");
        assertTrue(
                anyStageState(journalRows(opsPath(partialPath)), "AUTO_DEPOSIT", "PARENT", "CONFIRMED"));
    }

    @Test
    void autoDepositGroundRemovalFailureStaysUnknownWithoutConfirmation() throws Exception {
        // P1-2 failure: ground removal that silently does not happen, or throws, must leave
        // the op UNKNOWN/held with no confirmed taken count (no duplication is presented).
        assumeVanillaStackProbe();
        // Independent subdirectories: the first store's UNKNOWN must not hold the second.
        Path path =
                Files.createDirectories(tempDir.resolve("fail-ground")).resolve("fail-ground.yml");
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.RARE);
        assertNotNull(bag);
        bag.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 3L);
        ItemStack[] storage = new ItemStack[36];
        storage[1] = fakeShell(bag.id(), BagRarity.RARE);
        Player player = fakePlayer(fakePlayerInventory(storage));

        FakeGround silent = FakeGround.silentlyFailing(5);
        assertEquals(
                0L,
                service.autoDeposit(player, new FakeItemStack(Material.DIAMOND, 5, Map.of()), silent),
                "unreconciled ground side must report 0 taken");
        assertEquals(5, silent.currentAmount(), "the ground item was not actually removed");
        assertTrue(store.isWriteHeld());
        List<String[]> rows = journalRows(opsPath(path));
        assertTrue(anyStageState(rows, "AUTO_DEPOSIT", "SOURCE_REMOVAL", "UNKNOWN"));
        assertFalse(anyStageState(rows, "AUTO_DEPOSIT", "PARENT", "CONFIRMED"));

        Path throwPath =
                Files.createDirectories(tempDir.resolve("throw-ground")).resolve("throw-ground.yml");
        BagStore throwStore = newStore(throwPath);
        BagService throwService = new BagService(throwStore, new BagGui());
        BagInstance throwBag = throwStore.create(BagRarity.RARE);
        assertNotNull(throwBag);
        throwBag.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 3L);
        ItemStack[] throwStorage = new ItemStack[36];
        throwStorage[1] = fakeShell(throwBag.id(), BagRarity.RARE);
        Player throwPlayer = fakePlayer(fakePlayerInventory(throwStorage));
        FakeGround throwing = FakeGround.throwing(5);
        assertEquals(
                0L,
                throwService.autoDeposit(
                        throwPlayer, new FakeItemStack(Material.DIAMOND, 5, Map.of()), throwing),
                "a throwing ground removal must stay UNKNOWN with no confirmed taken count");
        assertEquals(5, throwing.currentAmount());
        assertTrue(throwStore.isWriteHeld());
        assertTrue(
                anyStageState(journalRows(opsPath(throwPath)), "AUTO_DEPOSIT", "SOURCE_REMOVAL", "UNKNOWN"));
        assertFalse(
                anyStageState(journalRows(opsPath(throwPath)), "AUTO_DEPOSIT", "PARENT", "CONFIRMED"));
    }

    @Test
    void depositWithSourceNotRemovedStaysUnknown() throws Exception {
        // 先書き票のみ: the bag gained the items in memory, but the real player slot was never
        // drained (simulated by restoring it after the effect, before verification). The two
        // sides do not reconcile to the same quantity, so confirmation must stay UNKNOWN.
        assumeVanillaStackProbe();
        assumeHeadlessRegistryUsable();
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.RARE);
        assertNotNull(bag);
        bag.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 3L);
        ItemStack[] storage = new ItemStack[36];
        storage[0] = new FakeItemStack(Material.DIAMOND, 5, Map.of());
        PlayerInventory inv = fakePlayerInventory(storage);
        Player player = fakePlayer(inv);
        store.setOpPhaseHookForTest(
                (phase, opId) -> {
                    if ("effect-done".equals(phase)) {
                        storage[0] = new FakeItemStack(Material.DIAMOND, 5, Map.of());
                    }
                });

        BagService.GuiDepositResult result = service.guiDeposit(player, bag, inv, 0);
        assertEquals(BagStore.OpOutcome.UNKNOWN, result.outcome());
        assertEquals(0L, result.accepted(), "unreconciled deposit reports no accepted count");
        assertEquals(8L, bag.slot(0).count(), "the in-memory effect ran but is unconfirmed");
        assertTrue(store.isWriteHeld());
        List<String[]> rows = journalRows(opsPath(path));
        assertTrue(anyState(rows, "GUI_DEPOSIT", "UNKNOWN"));
        assertFalse(
                anyStageState(rows, "GUI_DEPOSIT", "PARENT", "CONFIRMED"),
                "a ticket-only move must never reach parent CONFIRMED");
    }

    @Test
    void readBackMismatchAfterSaveStaysUnknown() throws Exception {
        // bags.yml was saved, but the read-back finds different content (simulated torn/stale
        // write by replacing the file at the "saved" boundary): save alone is not confirmation.
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.COMMON);
        assertNotNull(bag);
        ItemStack shell = fakeShell(bag.id(), BagRarity.COMMON);
        store.setOpPhaseHookForTest(
                (phase, opId) -> {
                    if ("saved".equals(phase)) {
                        try {
                            Files.writeString(path, "{}\n", StandardCharsets.UTF_8);
                        } catch (IOException ex) {
                            throw new IllegalStateException(ex);
                        }
                    }
                });
        assertEquals(
                BagQueryService.EscrowLinkResult.UNKNOWN,
                service.tryLockEscrowForDeathKeep(
                        shell, "readback-op", service.bagLoadGeneration(), 1L));
        assertTrue(store.isWriteHeld());
        List<String[]> rows = journalRows(opsPath(path));
        assertTrue(anyStageState(rows, "LOCK_ESCROW", "BAG_LEDGER", "UNKNOWN"));
        assertFalse(anyStageState(rows, "LOCK_ESCROW", "PARENT", "CONFIRMED"));
    }

    @Test
    void partialMultiBagAutoDepositMismatchStaysUnknown() throws Exception {
        // 複数品の部分成功: two carried bags exist; after the effect one bag's gain is rolled
        // back (simulating a partial multi-destination move), so the per-bag gains no longer
        // reconcile to the taken quantity and the whole op stays UNKNOWN.
        assumeVanillaStackProbe();
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag1 = store.create(BagRarity.RARE);
        BagInstance bag2 = store.create(BagRarity.RARE);
        assertNotNull(bag1);
        assertNotNull(bag2);
        bag1.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 3L);
        bag2.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 3L);
        ItemStack[] storage = new ItemStack[36];
        storage[1] = fakeShell(bag1.id(), BagRarity.RARE);
        storage[2] = fakeShell(bag2.id(), BagRarity.RARE);
        Player player = fakePlayer(fakePlayerInventory(storage));
        store.setOpPhaseHookForTest(
                (phase, opId) -> {
                    if ("effect-done".equals(phase)) {
                        bag1.setSlot(0, new FakeItemStack(Material.DIAMOND, 1, Map.of()), 3L);
                    }
                });

        assertEquals(
                0L,
                service.autoDeposit(player, new FakeItemStack(Material.DIAMOND, 5, Map.of())),
                "unreconciled partial move must report 0 taken");
        assertTrue(store.isWriteHeld());
        assertTrue(anyState(journalRows(opsPath(path)), "AUTO_DEPOSIT", "UNKNOWN"));
        assertFalse(anyStageState(journalRows(opsPath(path)), "AUTO_DEPOSIT", "PARENT", "CONFIRMED"));
    }

    @Test
    void journalCompensationAndEvidenceResolutionLifecycle() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("comp"));
        Path ops = dir.resolve(BagOperationJournal.FILE_NAME);
        BagOperationJournal journal = new BagOperationJournal(ops, LOGGER);
        // Dot監査指摘対応: 通常appendは未確立ジャーナルを初回作成しなくなったため、真正初回
        // 初期化 (initializeDurably) を明示してから始める。期待変更の根拠は本体の確立ゲート。
        assertTrue(journal.initializeDurably(), "true first run must durably initialize header+marker");
        UUID parent = UUID.randomUUID();
        UUID parentChild = UUID.randomUUID();
        assertTrue(journal.beginStage(parent, parentChild, "PARENT", "CREATE", 1L, "bag=comp-target"));
        assertTrue(journal.transitionStage(parent, "PARENT", BagOperationJournal.State.PROCESSING));
        assertTrue(
                journal.beginStage(parent, UUID.randomUUID(), "EFFECT", "CREATE", 1L, ""));
        assertTrue(journal.transitionStage(parent, "EFFECT", BagOperationJournal.State.PROCESSING));
        assertTrue(
                journal.beginStage(parent, UUID.randomUUID(), "BAG_LEDGER", "CREATE", 1L, ""));
        assertTrue(journal.transitionStage(parent, "BAG_LEDGER", BagOperationJournal.State.PROCESSING));
        assertTrue(journal.transitionStage(parent, "BAG_LEDGER", BagOperationJournal.State.CONFIRMED));
        assertTrue(journal.transitionStage(parent, "EFFECT", BagOperationJournal.State.UNKNOWN));
        assertTrue(journal.transitionStage(parent, "PARENT", BagOperationJournal.State.UNKNOWN));
        assertEquals(BagOperationJournal.State.UNKNOWN, journal.parentState(parent));

        // COMPENSATED requires a *separate, confirmed* compensation operation.
        assertFalse(
                journal.appendCompensated(parent, UUID.randomUUID()),
                "unconfirmed compensation must not mark the parent compensated");
        assertFalse(journal.isDegraded(), "precondition refusal must not degrade the journal");
        UUID compensation = UUID.randomUUID();
        assertTrue(
                journal.beginStage(
                        compensation,
                        UUID.randomUUID(),
                        "PARENT",
                        "COMPENSATE",
                        1L,
                        "compensates=" + parent));
        assertTrue(
                journal.transitionStage(compensation, "PARENT", BagOperationJournal.State.PROCESSING));
        assertTrue(
                journal.beginStage(compensation, UUID.randomUUID(), "BAG_LEDGER", "COMPENSATE", 1L, ""));
        assertTrue(
                journal.transitionStage(compensation, "BAG_LEDGER", BagOperationJournal.State.PROCESSING));
        assertTrue(
                journal.transitionStage(compensation, "BAG_LEDGER", BagOperationJournal.State.CONFIRMED));
        assertTrue(
                journal.transitionStage(compensation, "PARENT", BagOperationJournal.State.CONFIRMED));
        assertTrue(journal.appendCompensated(parent, compensation));
        assertEquals(BagOperationJournal.State.COMPENSATED, journal.parentState(parent));
        assertEquals(
                BagOperationJournal.State.CONFIRMED,
                journal.childState(parent, "BAG_LEDGER"),
                "compensation must not erase the original ledger confirmation");
        assertEquals(BagOperationJournal.State.UNKNOWN, journal.childState(parent, "EFFECT"));

        // UNKNOWN is not terminal: authoritative evidence can resolve it.
        UUID evidenceParent = UUID.randomUUID();
        assertTrue(
                journal.beginStage(
                        evidenceParent, UUID.randomUUID(), "PARENT", "CREATE", 1L, "bag=evidence"));
        assertTrue(
                journal.transitionStage(evidenceParent, "PARENT", BagOperationJournal.State.PROCESSING));
        assertTrue(
                journal.beginStage(evidenceParent, UUID.randomUUID(), "EFFECT", "CREATE", 1L, ""));
        assertTrue(
                journal.transitionStage(evidenceParent, "EFFECT", BagOperationJournal.State.PROCESSING));
        // Plain transitions may not leave UNKNOWN.
        assertTrue(journal.transitionStage(evidenceParent, "EFFECT", BagOperationJournal.State.UNKNOWN));
        assertTrue(journal.transitionStage(evidenceParent, "PARENT", BagOperationJournal.State.UNKNOWN));
        assertFalse(
                journal.resolveStageFromEvidence(
                        evidenceParent, "EFFECT", BagOperationJournal.State.PROCESSING),
                "evidence resolution only accepts CONFIRMED/DENIED");
        assertTrue(
                journal.resolveStageFromEvidence(
                        evidenceParent, "EFFECT", BagOperationJournal.State.CONFIRMED));
        assertTrue(
                journal.resolveStageFromEvidence(
                        evidenceParent, "PARENT", BagOperationJournal.State.CONFIRMED));
        assertEquals(BagOperationJournal.State.CONFIRMED, journal.parentState(evidenceParent));

        BagOperationJournal restarted = new BagOperationJournal(ops, LOGGER);
        assertFalse(restarted.isDegraded(), "staged history must reload strictly: " + restarted.issue());
        assertEquals(BagOperationJournal.State.COMPENSATED, restarted.parentState(parent));
        assertEquals(BagOperationJournal.State.CONFIRMED, restarted.parentState(evidenceParent));
        assertFalse(restarted.hasUnresolved(), "compensated/confirmed parents are resolved");
    }

    @Test
    void unknownAppendFailureKeepsLastDurableProcessingAndRestartHolds() throws Exception {
        // Staged append order for create: 1 PARENT ACCEPTED, 2 PARENT PROCESSING, 3 EFFECT
        // ACCEPTED, 4 BAG_LEDGER ACCEPTED, 5 EFFECT PROCESSING, 6 EFFECT CONFIRMED, 7 BAG_LEDGER
        // PROCESSING, 8 BAG_LEDGER CONFIRMED. Failing from #8 onward means even the UNKNOWN
        // lines cannot be saved; the last durable PROCESSING must remain the hold evidence.
        Path path = storePath();
        AtomicInteger syncCalls = new AtomicInteger();
        BagOperationJournal.Fsync failFromConfirm =
                channel -> {
                    if (syncCalls.incrementAndGet() >= 8) {
                        throw new IOException("forced confirm-window fsync failure");
                    }
                };
        BagStore store =
                new BagStore(path.toFile(), LOGGER, () -> false, Runnable::run, failFromConfirm);
        assertNull(store.create(BagRarity.COMMON), "unconfirmed create must not return an instance");
        assertEquals(8, syncCalls.get(), "degraded journal must not keep attempting syncs");
        assertTrue(store.isWriteHeld());
        assertTrue(store.isOpsDegraded());
        List<String[]> rowsBefore = journalRows(opsPath(path));
        UUID parent = UUID.fromString(rowsBefore.get(1)[0]);
        assertEquals(
                BagOperationJournal.State.PROCESSING,
                store.operationJournal().childState(parent, "BAG_LEDGER"),
                "an unsavable UNKNOWN must not be claimed as written in memory");
        assertEquals(
                BagOperationJournal.State.PROCESSING,
                store.operationJournal().parentState(parent));

        byte[] opsBeforeRestart = Files.readAllBytes(opsPath(path));
        BagStore restarted = newStore(path);
        assertTrue(restarted.isWriteHeld(), "dangling PROCESSING must retain the hold after restart");
        assertEquals(1, restarted.operationJournal().unresolvedCount());
        assertEquals(
                BagOperationJournal.State.UNKNOWN,
                restarted.operationJournal().parentState(parent),
                "restart normalizes the dangling PROCESSING evidence to UNKNOWN");
        assertNull(restarted.create(BagRarity.COMMON), "held restart must refuse new operations");
        assertTrue(
                java.util.Arrays.equals(opsBeforeRestart, Files.readAllBytes(opsPath(path))),
                "restart must not rewrite or re-append for the unresolved operation");
    }

    @Test
    void externalWriterLockExcludesJournalAppend() throws Exception {
        Path ops = tempDir.resolve(BagOperationJournal.FILE_NAME);
        BagOperationJournal journal = new BagOperationJournal(ops, LOGGER);
        // Dot監査指摘対応: 通常appendは未確立ジャーナルを初回作成しなくなったため、真正初回
        // 初期化してからロック競合を検証する。サイズ期待 (0 -> ヘッダのみ) の変更根拠もこれ。
        assertTrue(journal.initializeDurably(), "true first run must durably initialize header+marker");
        UUID opId = UUID.randomUUID();
        try (FileChannel channel = FileChannel.open(ops, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var lock = channel.tryLock()) {
            assertNotNull(lock, "test must hold the journal file lock");
            assertFalse(
                    journal.append(opId, "CREATE", 1L, BagOperationJournal.State.ACCEPTED, "bag=x"),
                    "a second writer holding the file lock must exclude this append");
        }
        assertTrue(journal.isDegraded());
        assertNull(journal.stateOf(opId), "the excluded append must not be claimed in memory");
        assertEquals(
                (BagOperationJournal.HEADER + "\n").getBytes(StandardCharsets.UTF_8).length,
                Files.size(ops),
                "the excluded append must not write any journal bytes beyond the initialized header");
    }

    @Test
    void readBackFailureAfterForceDoesNotConfirm() throws Exception {
        // Fsync "succeeds" but the durable bytes are gone (torn write simulation): the read-back
        // mismatch must refuse the append, degrade, and never reach the effect.
        Path path = storePath();
        BagOperationJournal.Fsync truncateOnSync =
                channel -> {
                    channel.truncate(0L);
                    channel.force(true);
                };
        BagStore store =
                new BagStore(path.toFile(), LOGGER, () -> false, Runnable::run, truncateOnSync);
        assertNull(store.create(BagRarity.COMMON), "read-back failure must deny before the effect");
        assertTrue(store.snapshot().isEmpty(), "effect counter: nothing may be registered");
        assertTrue(store.isOpsDegraded());
        assertFalse(Files.exists(path), "no bags.yml write may happen behind a failed accept");
    }

    // ---- Dot改訂 §8.2: grant/delete/strip/escrow one-sided outcomes must stay UNKNOWN ----

    @Test
    void grantBagConfirmsOnlyWithShellRegistrationAndInventoryReceipt() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        AtomicInteger shellsCreated = new AtomicInteger();
        service.setShellFactoryForTest(
                instance -> {
                    shellsCreated.incrementAndGet();
                    return fakeShell(instance.id(), instance.rarity());
                });
        ItemStack[] storage = new ItemStack[36];
        Player player = fakePlayer(fakeDeliveryInventory(storage, false));

        ItemStack granted = service.grantBag(player, BagRarity.RARE);

        assertNotNull(granted, "registration + shell + inventory receipt + save must confirm");
        assertEquals(1, shellsCreated.get());
        UUID grantedId = BagItems.instanceId(granted).orElse(null);
        assertNotNull(grantedId);
        assertNotNull(store.get(grantedId));
        assertEquals(
                1L, countShells(storage, grantedId), "the exact shell must be in the inventory");
        List<String[]> rows = journalRows(opsPath(path));
        assertTrue(anyStageState(rows, "CREATE", "EFFECT", "CONFIRMED"));
        assertTrue(anyStageState(rows, "CREATE", "PLAYER_DELIVERY", "CONFIRMED"));
        assertTrue(anyStageState(rows, "CREATE", "BAG_LEDGER", "CONFIRMED"));
        assertTrue(anyStageState(rows, "CREATE", "PARENT", "CONFIRMED"));
        BagStore reloaded = newStore(path);
        assertNotNull(reloaded.get(grantedId), "confirmed grant must reload from bags.yml");
    }

    @Test
    void grantBagFullInventoryRefusedBeforeRegistrationWithoutUnknown() throws Exception {
        // B-271追加: a full target inventory is refused before registerNow/addItem and before
        // any journal append, so there is no UNKNOWN/held ledger, no registration, no shell
        // creation, and no bags.yml save to replay as a duplicate after a restart.
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        AtomicInteger shellsCreated = new AtomicInteger();
        service.setShellFactoryForTest(
                instance -> {
                    shellsCreated.incrementAndGet();
                    return fakeShell(instance.id(), instance.rarity());
                });
        ItemStack[] storage = new ItemStack[36];
        for (int i = 0; i < storage.length; i++) {
            storage[i] = new FakeItemStack(Material.DIRT, 1, Map.of());
        }
        Player player = fakePlayer(fakeDeliveryInventory(storage, true));
        assertEquals(1, journalRows(opsPath(path)).size(), "only the journal header exists");

        assertNull(
                service.grantBag(player, BagRarity.COMMON),
                "a full inventory must refuse the grant instead of handing out a shell");
        assertEquals(0, shellsCreated.get(), "no shell may be created for a refused grant");
        assertTrue(store.snapshot().isEmpty(), "no registration may survive a refused grant");
        assertFalse(store.isWriteHeld(), "a refused grant must not hold the ledger as UNKNOWN");
        assertFalse(store.isOpsDegraded());
        assertEquals(
                1,
                journalRows(opsPath(path)).size(),
                "a refused grant must append no journal rows (header only)");
        assertFalse(anyState(journalRows(opsPath(path)), "CREATE", "UNKNOWN"));
        assertFalse(Files.exists(path), "a refused grant must not save bags.yml");
        for (ItemStack stack : storage) {
            assertEquals(Material.DIRT, stack.getType(), "target inventory must be unchanged");
        }
    }

    @Test
    void createBagShellFailureOrRegistrationLossStaysUnknown() throws Exception {
        // Shell creation itself fails inside the effect: a ledger-only outcome cannot confirm.
        // Independent subdirectories: the first store's UNKNOWN must not hold the second.
        Path failPath =
                Files.createDirectories(tempDir.resolve("shell-fail")).resolve("shell-fail.yml");
        BagStore failStore = newStore(failPath);
        BagService failService = new BagService(failStore, new BagGui());
        failService.setShellFactoryForTest(
                instance -> {
                    throw new IllegalStateException("forced shell failure");
                });
        assertNull(failService.createBag(BagRarity.COMMON));
        assertTrue(failStore.isWriteHeld());
        assertTrue(anyState(journalRows(opsPath(failPath)), "CREATE", "UNKNOWN"));
        assertFalse(anyStageState(journalRows(opsPath(failPath)), "CREATE", "PARENT", "CONFIRMED"));

        // Shell created, but the registration side is gone before verification (one-sided):
        // the PDC shell alone is not receipt evidence, so the op stays UNKNOWN.
        Path lossPath =
                Files.createDirectories(tempDir.resolve("shell-loss")).resolve("shell-loss.yml");
        BagStore lossStore = newStore(lossPath);
        BagService lossService = new BagService(lossStore, new BagGui());
        lossService.setShellFactoryForTest(instance -> fakeShell(instance.id(), instance.rarity()));
        lossStore.setOpPhaseHookForTest(
                (phase, opId) -> {
                    if ("effect-done".equals(phase)) {
                        new ArrayList<>(lossStore.snapshot().keySet())
                                .forEach(id -> lossStore.removeNow(id));
                    }
                });
        assertNull(
                lossService.createBag(BagRarity.RARE),
                "a shell without its ledger registration must not be handed out as confirmed");
        assertTrue(lossStore.isWriteHeld());
        assertTrue(lossStore.snapshot().isEmpty());
        List<String[]> rows = journalRows(opsPath(lossPath));
        assertTrue(anyState(rows, "CREATE", "UNKNOWN"));
        assertFalse(anyStageState(rows, "CREATE", "PARENT", "CONFIRMED"));
    }

    @Test
    void deleteAndStripSaveFailureReportNoSuccessAndStayUnknown() throws Exception {
        // Strip: the effect clears slots in memory, but the cleared count is reported only on
        // CONFIRMED; a failed save stays UNKNOWN/held with no confirmed strip.
        // Independent subdirectories: each store owns its sibling bags-ops.tsv journal, so the
        // strip store's retained UNKNOWN cannot hold the delete store at construction.
        Path stripPath =
                Files.createDirectories(tempDir.resolve("strip")).resolve("strip-fail.yml");
        BagStore stripStore = newStore(stripPath);
        BagService stripService = new BagService(stripStore, new BagGui());
        BagInstance stripBag = stripStore.create(BagRarity.EPIC);
        assertNotNull(stripBag);
        Map<NamespacedKey, Object> vanishPdc = new LinkedHashMap<>();
        vanishPdc.put(NamespacedKey.fromString("fugu:enchant_true_vanishing_curse"), 2048);
        stripBag.setSlot(1, new FakeItemStack(Material.DIAMOND_SWORD, 1, vanishPdc), 1L);
        replaceStoreFileWithDirectory(stripPath);
        assertEquals(
                0,
                stripService.stripVanishingItemsInBag(stripBag.id()),
                "the cleared count must not be reported without CONFIRMED");
        assertTrue(stripBag.slot(1).isEmpty(), "the in-memory effect ran but is unconfirmed/held");
        assertTrue(stripStore.isWriteHeld());
        List<String[]> stripRows = journalRows(opsPath(stripPath));
        assertTrue(anyState(stripRows, "STRIP_VANISHING", "UNKNOWN"));
        assertFalse(anyStageState(stripRows, "STRIP_VANISHING", "PARENT", "CONFIRMED"));

        // Delete: in-memory removal ran inside the effect, but a failed save means the deletion
        // is unconfirmed (UNKNOWN/held), never a success-shaped true.
        Path deletePath =
                Files.createDirectories(tempDir.resolve("delete")).resolve("delete-fail.yml");
        BagStore deleteStore = newStore(deletePath);
        BagService deleteService = new BagService(deleteStore, new BagGui());
        BagInstance deleteBag = deleteStore.create(BagRarity.COMMON);
        assertNotNull(deleteBag);
        replaceStoreFileWithDirectory(deletePath);
        assertFalse(
                deleteService.deleteBagInstance(deleteBag.id()),
                "unconfirmed deletion must not report success");
        assertNull(deleteStore.get(deleteBag.id()), "in-memory removal ran inside the held effect");
        assertTrue(deleteStore.isWriteHeld());
        List<String[]> deleteRows = journalRows(opsPath(deletePath));
        assertTrue(anyState(deleteRows, "DELETE", "UNKNOWN"));
        assertFalse(anyStageState(deleteRows, "DELETE", "PARENT", "CONFIRMED"));
    }

    @Test
    void escrowRetryWithChangedCurrentLockStaysUnknown() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.create(BagRarity.RARE);
        assertNotNull(bag);
        ItemStack shell = fakeShell(bag.id(), BagRarity.RARE);
        long generation = service.bagLoadGeneration();

        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryLockEscrowForDeathKeep(shell, "retry-lock", generation, 1L));
        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryUnlockEscrowForDeathKeep(shell, "retry-unlock", generation, 1L));
        assertEquals(BagInstance.Lock.NONE, bag.lock());
        long revision = bag.revision();
        // Retry of the old lock op: the journaled CONFIRMED describes a past state, but the
        // current lock is NONE (a later unlock changed it). Reporting CONFIRMED would falsely
        // claim the bag is escrow-locked; the retry stays UNKNOWN and never re-applies.
        assertEquals(
                BagQueryService.EscrowLinkResult.UNKNOWN,
                service.tryLockEscrowForDeathKeep(shell, "retry-lock", generation, 1L));
        assertEquals(BagInstance.Lock.NONE, bag.lock());
        assertEquals(revision, bag.revision(), "retry must not re-apply the lock effect");

        // Symmetric: lock again under a new shared op, then retry the old unlock op.
        assertEquals(
                BagQueryService.EscrowLinkResult.CONFIRMED,
                service.tryLockEscrowForDeathKeep(shell, "retry-lock-2", generation, 1L));
        revision = bag.revision();
        assertEquals(
                BagQueryService.EscrowLinkResult.UNKNOWN,
                service.tryUnlockEscrowForDeathKeep(shell, "retry-unlock", generation, 1L));
        assertEquals(BagInstance.Lock.ESCROW, bag.lock());
        assertEquals(revision, bag.revision(), "retry must not re-apply the unlock effect");
    }

    @Test
    void compensationRequiresLinkedCompensateOpAndSettledStages() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("comp2"));
        Path ops = dir.resolve(BagOperationJournal.FILE_NAME);
        BagOperationJournal journal = new BagOperationJournal(ops, LOGGER);
        // Dot監査指摘対応: 未確立ジャーナルへの通常append初回作成は禁止されたため明示初期化する。
        assertTrue(journal.initializeDurably(), "true first run must durably initialize header+marker");

        // Parent with a live PROCESSING effect stage and an UNKNOWN parent stage.
        UUID parent = newUnsettledParent(journal);
        assertEquals(BagOperationJournal.State.UNKNOWN, journal.parentState(parent));

        // Wrong link: payload compensates a different parent.
        UUID wrongLink =
                newConfirmedCompensation(
                        journal, "COMPENSATE", "compensates=" + UUID.randomUUID());
        assertFalse(
                journal.appendCompensated(parent, wrongLink),
                "an unlinked compensation must not mark the parent compensated");
        // Wrong kind: correct link payload but kind is not COMPENSATE.
        UUID wrongKind = newConfirmedCompensation(journal, "CREATE", "compensates=" + parent);
        assertFalse(
                journal.appendCompensated(parent, wrongKind),
                "a non-COMPENSATE operation must not mark the parent compensated");
        // Correctly linked COMPENSATE, but a related stage is still live (PROCESSING): the
        // aggregate must stay UNKNOWN until every related stage has settled.
        UUID linked = newConfirmedCompensation(journal, "COMPENSATE", "compensates=" + parent);
        assertFalse(
                journal.appendCompensated(parent, linked),
                "compensation must not aggregate while a related stage is still live");
        assertEquals(BagOperationJournal.State.UNKNOWN, journal.parentState(parent));
        assertFalse(journal.isDegraded(), "precondition refusals must not degrade the journal");

        assertTrue(journal.transitionStage(parent, "EFFECT", BagOperationJournal.State.UNKNOWN));
        assertTrue(journal.appendCompensated(parent, linked));
        assertEquals(BagOperationJournal.State.COMPENSATED, journal.parentState(parent));
        assertEquals(
                BagOperationJournal.State.UNKNOWN,
                journal.childState(parent, "EFFECT"),
                "compensation appends a parent line; settled stage history is never rewritten");

        BagOperationJournal restarted = new BagOperationJournal(ops, LOGGER);
        assertFalse(restarted.isDegraded(), "compensated history must reload strictly: " + restarted.issue());
        assertEquals(BagOperationJournal.State.COMPENSATED, restarted.parentState(parent));
        assertFalse(restarted.hasUnresolved(), "the compensated parent is resolved after reload");

        // A compensation whose own stage is UNKNOWN is not aggregate-CONFIRMED, even when its
        // PARENT line says CONFIRMED. Kept in a separate journal file: the store lifecycle never
        // writes PARENT CONFIRMED over an UNKNOWN stage (reload validation rejects that shape),
        // so only the in-memory aggregate gate is asserted here.
        Path partialDir = Files.createDirectories(tempDir.resolve("comp-partial"));
        BagOperationJournal partialJournal =
                new BagOperationJournal(partialDir.resolve(BagOperationJournal.FILE_NAME), LOGGER);
        // Dot監査指摘対応: 未確立ジャーナルへの通常append初回作成は禁止されたため明示初期化する。
        assertTrue(partialJournal.initializeDurably(), "true first run must durably initialize header+marker");
        UUID parent2 = newUnsettledParent(partialJournal);
        assertTrue(
                partialJournal.transitionStage(parent2, "EFFECT", BagOperationJournal.State.UNKNOWN));
        UUID partialCompensation = UUID.randomUUID();
        assertTrue(
                partialJournal.beginStage(
                        partialCompensation,
                        UUID.randomUUID(),
                        "PARENT",
                        "COMPENSATE",
                        1L,
                        "compensates=" + parent2));
        assertTrue(
                partialJournal.beginStage(
                        partialCompensation, UUID.randomUUID(), "BAG_LEDGER", "COMPENSATE", 1L, ""));
        assertTrue(
                partialJournal.transitionStage(
                        partialCompensation, "PARENT", BagOperationJournal.State.PROCESSING));
        assertTrue(
                partialJournal.transitionStage(
                        partialCompensation, "BAG_LEDGER", BagOperationJournal.State.PROCESSING));
        assertTrue(
                partialJournal.transitionStage(
                        partialCompensation, "BAG_LEDGER", BagOperationJournal.State.UNKNOWN));
        assertTrue(
                partialJournal.transitionStage(
                        partialCompensation, "PARENT", BagOperationJournal.State.CONFIRMED));
        assertEquals(
                BagOperationJournal.State.UNKNOWN, partialJournal.parentState(partialCompensation));
        assertFalse(
                partialJournal.appendCompensated(parent2, partialCompensation),
                "a compensation with an unresolved stage must not aggregate COMPENSATED");
        assertEquals(BagOperationJournal.State.UNKNOWN, partialJournal.parentState(parent2));
    }

    /** Parent whose EFFECT stage is still live (PROCESSING) while PARENT is already UNKNOWN. */
    private static UUID newUnsettledParent(BagOperationJournal journal) {
        UUID parent = UUID.randomUUID();
        assertTrue(journal.beginStage(parent, UUID.randomUUID(), "PARENT", "CREATE", 1L, "bag=x"));
        assertTrue(journal.beginStage(parent, UUID.randomUUID(), "EFFECT", "CREATE", 1L, ""));
        assertTrue(journal.transitionStage(parent, "PARENT", BagOperationJournal.State.PROCESSING));
        assertTrue(journal.transitionStage(parent, "EFFECT", BagOperationJournal.State.PROCESSING));
        assertTrue(journal.transitionStage(parent, "PARENT", BagOperationJournal.State.UNKNOWN));
        return parent;
    }

    /** Fully confirmed parent (PARENT + BAG_LEDGER) with the given kind/recovery payload. */
    private static UUID newConfirmedCompensation(
            BagOperationJournal journal, String kind, String payload) {
        UUID compensation = UUID.randomUUID();
        assertTrue(
                journal.beginStage(
                        compensation, UUID.randomUUID(), "PARENT", kind, 1L, payload));
        assertTrue(
                journal.beginStage(
                        compensation, UUID.randomUUID(), "BAG_LEDGER", kind, 1L, ""));
        assertTrue(
                journal.transitionStage(compensation, "PARENT", BagOperationJournal.State.PROCESSING));
        assertTrue(
                journal.transitionStage(
                        compensation, "BAG_LEDGER", BagOperationJournal.State.PROCESSING));
        assertTrue(
                journal.transitionStage(
                        compensation, "BAG_LEDGER", BagOperationJournal.State.CONFIRMED));
        assertTrue(
                journal.transitionStage(
                        compensation, "PARENT", BagOperationJournal.State.CONFIRMED));
        return compensation;
    }

    @Test
    void legacyFubagops1JournalFailsClosedWithPreservation() throws Exception {
        // Format decision (Dot改訂 §8.2 note): the staged journal header stays FUBAGOPS2. A
        // pre-staged FUBAGOPS1 journal (one-line-per-op layout) fails closed as degraded with a
        // non-overwriting preservation copy instead of being silently reinterpreted, so renaming
        // the header alone would only collide two different formats under one name.
        Path dir = Files.createDirectories(tempDir.resolve("legacy"));
        Path path = dir.resolve("bags.yml");
        Path ops = opsPath(path);
        byte[] legacy =
                ("FUBAGOPS1\n" + UUID.randomUUID() + "\tCREATE\tACCEPTED\t1\tbag=legacy\n")
                        .getBytes(StandardCharsets.UTF_8);
        Files.write(ops, legacy);

        BagStore store = newStore(path);
        assertTrue(store.isOpsDegraded(), "FUBAGOPS1 composite must fail closed: " + store.operationJournal().issue());
        assertEquals("bad-header", store.operationJournal().issue());
        assertNull(store.create(BagRarity.COMMON));
        assertEquals(
                new String(legacy, StandardCharsets.UTF_8),
                Files.readString(ops, StandardCharsets.UTF_8),
                "the legacy journal original must stay byte-identical");
        assertCorruptOpsCopyMatches(ops, legacy);
    }

    // ---- Dot改訂 §8.1/§8.7-2 startup gate: canonical/journal existence, completeness, generation ----

    private static Path markerPath(Path storeFile) {
        return storeFile.resolveSibling(BagOperationJournal.MARKER_FILE_NAME);
    }

    /** One valid ACCEPTED parent row at the given store generation (hand-written journal fixture). */
    private static String acceptedRow(long generation) {
        return UUID.randomUUID()
                + "\t"
                + UUID.randomUUID()
                + "\tPARENT\t"
                + generation
                + "\tCREATE\tACCEPTED\t1000\t1000\t\n";
    }

    @Test
    void trueFirstRunInitializesJournalAndMarkerDurablyAndDetectsLaterLoss() throws Exception {
        // §8.7-2 真正初回: neither canonical, journal, nor marker exists, so construction must
        // durably create the journal (header + force + read-back) and its existence marker,
        // after which the store is normally writable.
        Path path = storePath();
        BagStore store = newStore(path);
        assertFalse(store.isWriteBlocked());
        assertTrue(Files.isRegularFile(opsPath(path)), "first run must create the operation journal");
        assertEquals(
                BagOperationJournal.HEADER,
                Files.readAllLines(opsPath(path), StandardCharsets.UTF_8).get(0));
        assertTrue(Files.isRegularFile(markerPath(path)), "first run must create the existence marker");

        BagInstance bag = store.create(BagRarity.COMMON);
        assertNotNull(bag);

        // Later disappearance of the established journal is detected via the marker and the
        // empty journal is never recreated; canonical diagnostic reads stay available.
        byte[] bagsBefore = Files.readAllBytes(path);
        Files.delete(opsPath(path));
        BagStore restarted = newStore(path);
        assertTrue(restarted.isOpsDegraded(), "deleted established journal must degrade ops");
        assertEquals("missing-journal", restarted.operationJournal().issue());
        assertTrue(restarted.isWriteBlocked());
        assertNotNull(restarted.get(bag.id()), "safe diagnostic read of the canonical file stays available");
        assertNull(restarted.create(BagRarity.RARE), "no dependent effect may run after journal loss");
        assertFalse(restarted.saveSyncForOperation());
        assertFalse(Files.exists(opsPath(path)), "a lost journal must never be recreated empty");
        assertTrue(
                java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)),
                "canonical file must stay byte-identical after journal loss");
    }

    @Test
    void runtimeJournalDeletionWithMarkerRetainedRefusesAppendAndNeverRecreates() throws Exception {
        // Dot監査指摘 (最大): 稼働中にジャーナルだけが消えても通常appendが空ヘッダで作り直して
        // 履歴なしに成功してはならない。マーカー残存時は次opで検知・劣化し、ジャーナルは
        // 再作成されず、bags.ymlは不変で、劣化はisWriteBlocked/isOpsDegradedへ伝播する。
        Path path = storePath();
        BagStore store = newStore(path);
        BagInstance bag = store.create(BagRarity.COMMON);
        assertNotNull(bag);
        byte[] bagsBefore = Files.readAllBytes(path);
        assertTrue(Files.isRegularFile(markerPath(path)), "marker must be present before deletion");

        Files.delete(opsPath(path));
        assertNull(store.create(BagRarity.RARE), "append after runtime journal deletion must be refused");
        assertEquals(1, store.snapshot().size(), "refused op must run no effect");
        assertTrue(store.operationJournal().isDegraded());
        assertEquals("journal-missing-runtime", store.operationJournal().issue());
        assertTrue(store.isOpsDegraded());
        assertTrue(store.isWriteBlocked(), "degraded journal must propagate to the store write block");
        assertFalse(Files.exists(opsPath(path)), "deleted journal must never be recreated by a plain append");
        assertTrue(Files.isRegularFile(markerPath(path)), "existing marker must be left as-is");
        assertTrue(
                java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)),
                "bags.yml must stay byte-identical");
        assertNull(store.create(BagRarity.EPIC), "degraded instance keeps refusing later ops");
        assertFalse(Files.exists(opsPath(path)));

        // 再起動でも欠落検知は維持される (起動時ゲート: マーカーあり+ジャーナルなし)。
        BagStore restarted = newStore(path);
        assertTrue(restarted.isOpsDegraded());
        assertEquals("missing-journal", restarted.operationJournal().issue());
        assertNull(restarted.create(BagRarity.RARE));
        assertFalse(Files.exists(opsPath(path)), "restart must not recreate the lost journal empty");
        assertTrue(java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)));
    }

    @Test
    void runtimeDeletionOfJournalAndMarkerBothRefusedAndNeverRecreated() throws Exception {
        // 両方削除でも、通常appendが履歴なしの新規ジャーナルを作り直してはならない。
        Path path = storePath();
        BagStore store = newStore(path);
        assertNotNull(store.create(BagRarity.COMMON));
        byte[] bagsBefore = Files.readAllBytes(path);

        Files.delete(opsPath(path));
        Files.delete(markerPath(path));
        assertNull(store.create(BagRarity.RARE), "both-files runtime deletion must refuse the next append");
        assertEquals(1, store.snapshot().size(), "refused op must run no effect");
        assertTrue(store.operationJournal().isDegraded());
        assertEquals("journal-missing-runtime", store.operationJournal().issue());
        assertTrue(store.isOpsDegraded());
        assertTrue(store.isWriteBlocked());
        assertFalse(Files.exists(opsPath(path)), "no empty journal recreation");
        assertFalse(Files.exists(markerPath(path)), "no marker recreation on a plain append");
        assertTrue(java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)));

        BagStore restarted = newStore(path);
        assertTrue(restarted.isOpsDegraded(), "canonical-only restart stays provenance-unknown degraded");
        assertFalse(Files.exists(opsPath(path)));
        assertFalse(Files.exists(markerPath(path)));
    }

    @Test
    void runtimeMarkerDeletionOrCorruptionRefusesAppendWithoutRecreatingMarker() throws Exception {
        // マーカーだけの削除/破損も確立済みジャーナルへのランタイム改変として検知する:
        // ジャーナル自体が無傷でも追記は拒否され、マーカーは作り直されず履歴は不変。
        Path deletePath =
                Files.createDirectories(tempDir.resolve("marker-delete")).resolve("bags.yml");
        BagStore deleteStore = newStore(deletePath);
        assertNotNull(deleteStore.create(BagRarity.COMMON));
        byte[] opsBefore = Files.readAllBytes(opsPath(deletePath));
        byte[] bagsBefore = Files.readAllBytes(deletePath);

        Files.delete(markerPath(deletePath));
        assertNull(deleteStore.create(BagRarity.RARE), "marker-only deletion must refuse the next append");
        assertEquals("marker-missing-runtime", deleteStore.operationJournal().issue());
        assertTrue(deleteStore.isOpsDegraded());
        assertTrue(deleteStore.isWriteBlocked());
        assertFalse(Files.exists(markerPath(deletePath)), "plain append must not recreate a deleted marker");
        assertTrue(
                java.util.Arrays.equals(opsBefore, Files.readAllBytes(opsPath(deletePath))),
                "journal history must stay byte-identical");
        assertTrue(java.util.Arrays.equals(bagsBefore, Files.readAllBytes(deletePath)));
        assertEquals(1, deleteStore.snapshot().size(), "refused op must run no effect");

        Path corruptPath =
                Files.createDirectories(tempDir.resolve("marker-corrupt")).resolve("bags.yml");
        BagStore corruptStore = newStore(corruptPath);
        assertNotNull(corruptStore.create(BagRarity.COMMON));
        byte[] corruptBagsBefore = Files.readAllBytes(corruptPath);
        Files.writeString(markerPath(corruptPath), "tampered\n", StandardCharsets.UTF_8);

        assertNull(corruptStore.create(BagRarity.RARE), "marker corruption must refuse the next append");
        assertEquals("marker-altered-runtime", corruptStore.operationJournal().issue());
        assertTrue(corruptStore.isWriteBlocked());
        assertEquals(
                "tampered\n",
                Files.readString(markerPath(corruptPath), StandardCharsets.UTF_8),
                "corrupt marker must not be repaired by a plain append");
        assertTrue(java.util.Arrays.equals(corruptBagsBefore, Files.readAllBytes(corruptPath)));
    }

    @Test
    void runtimeJournalTruncateToEmptyRefusesAppendAndWritesNothing() throws Exception {
        // 起動後のtruncate (空化) は縮小として検知する: 新ヘッダ+新規行の再作成は一切しない。
        Path path = storePath();
        BagStore store = newStore(path);
        assertNotNull(store.create(BagRarity.COMMON));
        byte[] bagsBefore = Files.readAllBytes(path);

        Files.write(opsPath(path), new byte[0]);
        assertNull(store.create(BagRarity.RARE), "truncate must be detected before any append");
        assertTrue(store.operationJournal().isDegraded());
        assertEquals("journal-altered-runtime", store.operationJournal().issue());
        assertTrue(store.isOpsDegraded());
        assertTrue(store.isWriteBlocked());
        assertEquals(0L, Files.size(opsPath(path)), "truncated journal must not gain a fresh header/row");
        assertEquals(1, store.snapshot().size(), "refused op must run no effect");
        assertTrue(java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)));
    }

    @Test
    void runtimeJournalSameSizeReplacementRefusesAppendByDigest() throws Exception {
        // サイズが一致する置換でも追跡中SHA-256と不一致なら拒否する (サイズ確認だけでは不足)。
        Path path = storePath();
        BagStore store = newStore(path);
        assertNotNull(store.create(BagRarity.COMMON));
        byte[] bagsBefore = Files.readAllBytes(path);

        byte[] replaced = Files.readAllBytes(opsPath(path));
        int flipAt = replaced.length - 2;
        replaced[flipAt] = (byte) (replaced[flipAt] == 'A' ? 'B' : 'A');
        Files.write(opsPath(path), replaced);

        assertNull(store.create(BagRarity.RARE), "same-size replacement must be detected by digest");
        assertEquals("journal-altered-runtime", store.operationJournal().issue());
        assertTrue(store.isWriteBlocked());
        assertTrue(
                java.util.Arrays.equals(replaced, Files.readAllBytes(opsPath(path))),
                "refused append must not touch the replaced file");
        assertTrue(java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)));
        assertEquals(1, store.snapshot().size(), "refused op must run no effect");
    }

    @Test
    void unestablishedAppendRefusedButTrueFirstInitializeThenAppendsSucceed() throws Exception {
        // ヘッダ/マーカー新規作成は真正初回初期化だけが許される。通常appendは未確立のまま
        // 何も作らず拒否し、初期化後の通常append連鎖は従来どおり成功して再読込もクリーン。
        Path ops = tempDir.resolve(BagOperationJournal.FILE_NAME);
        Path marker = ops.resolveSibling(BagOperationJournal.MARKER_FILE_NAME);

        BagOperationJournal refused = new BagOperationJournal(ops, LOGGER);
        assertFalse(
                refused.beginStage(
                        UUID.randomUUID(), UUID.randomUUID(), "PARENT", "CREATE", 1L, "bag=x"),
                "plain append must not create an unestablished journal");
        assertTrue(refused.isDegraded());
        assertEquals("journal-not-established", refused.issue());
        assertFalse(Files.exists(ops), "refused append must create no journal file");
        assertFalse(Files.exists(marker), "refused append must create no marker");

        BagOperationJournal journal = new BagOperationJournal(ops, LOGGER);
        assertTrue(journal.initializeDurably(), "proven true first run initializes header+marker durably");
        assertTrue(Files.isRegularFile(ops));
        assertTrue(Files.isRegularFile(marker));
        UUID parent = UUID.randomUUID();
        assertTrue(journal.beginStage(parent, UUID.randomUUID(), "PARENT", "CREATE", 1L, "bag=first"));
        assertTrue(
                journal.transitionStage(parent, "PARENT", BagOperationJournal.State.PROCESSING));
        assertTrue(
                journal.transitionStage(parent, "PARENT", BagOperationJournal.State.CONFIRMED));
        assertFalse(journal.isDegraded());

        BagOperationJournal restarted = new BagOperationJournal(ops, LOGGER);
        assertFalse(restarted.isDegraded(), "initialized history must reload clean: " + restarted.issue());
        assertEquals(BagOperationJournal.State.CONFIRMED, restarted.parentState(parent));
    }

    @Test
    void markerOnlyCutoverInterruptedDegradesWithoutRecreatingJournal() throws Exception {
        // §8.7-2 世代切替途中: marker present but journal (and canonical) absent is an
        // interrupted establishment, not a first run — degrade without recreating either side.
        Path path = storePath();
        Files.writeString(markerPath(path), "FUBAGOPS2-EXISTS\n", StandardCharsets.UTF_8);

        BagStore store = newStore(path);
        assertTrue(store.isOpsDegraded());
        assertEquals("missing-journal", store.operationJournal().issue());
        assertNull(store.create(BagRarity.COMMON));
        assertFalse(Files.exists(opsPath(path)), "interrupted cutover must not recreate the journal");
        assertFalse(Files.exists(path), "interrupted cutover must not create a canonical file");
    }

    @Test
    void canonicalOnlyWithoutJournalOrMarkerDegradesWithoutRecreation() throws Exception {
        // §8.7-2 来歴不明の欠落 (Dot改訂 §8.1): an established canonical file with neither a
        // journal nor its existence marker is provenance-unknown journal loss — opsDegraded,
        // no empty journal/marker recreation, no dependent effect, canonical bytes untouched,
        // and only safe diagnostic reads remain. (A pre-journal legacy file therefore fails
        // closed for operator reconciliation instead of silently cutting over.)
        Path path = storePath();
        byte[] before =
                ("bags:\n"
                                + "  11111111-1111-1111-1111-111111111111:\n"
                                + "    rarity: COMMON\n"
                                + "    generation: 1\n"
                                + "    revision: 1\n"
                                + "    lock: NONE\n"
                                + "    lock-reason: ''\n")
                        .getBytes(StandardCharsets.UTF_8);
        Files.write(path, before);

        BagStore store = newStore(path);
        assertTrue(store.isOpsDegraded(), "canonical-only provenance-unknown loss must degrade ops");
        assertEquals("missing-journal", store.operationJournal().issue());
        assertTrue(store.isWriteBlocked());
        assertNotNull(
                store.get(UUID.fromString("11111111-1111-1111-1111-111111111111")),
                "safe diagnostic read of the canonical row stays available");
        assertNull(store.create(BagRarity.RARE), "no dependent effect may run on an unproven ledger");
        assertFalse(store.saveSyncForOperation());
        assertFalse(Files.exists(opsPath(path)), "an empty journal must never be recreated");
        assertFalse(Files.exists(markerPath(path)), "a marker must never be fabricated retroactively");
        assertTrue(
                java.util.Arrays.equals(before, Files.readAllBytes(path)),
                "canonical original must stay byte-identical");
    }

    @Test
    void journalGenerationMismatchWithCanonicalDegradesWithoutTouchingOriginals() throws Exception {
        // §8.7-2 正本との不一致: journal rows belong to another store generation.
        Path path = storePath();
        Files.writeString(path, "{}\n", StandardCharsets.UTF_8);
        byte[] bagsBefore = Files.readAllBytes(path);
        String rows = BagOperationJournal.HEADER + "\n" + acceptedRow(999L);
        Files.writeString(opsPath(path), rows, StandardCharsets.UTF_8);

        BagStore store = newStore(path);
        assertTrue(store.isOpsDegraded(), "generation mismatch must degrade ops");
        // B-271追加: this fixture has a valid journal but no marker, so the journal itself
        // degrades as marker-missing at load (no backfill, no adoption) before the store
        // generation reconciliation is ever reached.
        assertEquals("marker-missing", store.operationJournal().issue());
        assertFalse(Files.exists(markerPath(path)), "a missing marker must never be backfilled");
        assertNull(store.create(BagRarity.COMMON));
        assertFalse(store.saveSyncForOperation());
        assertTrue(java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)));
        assertEquals(
                rows,
                Files.readString(opsPath(path), StandardCharsets.UTF_8),
                "mismatched journal original must stay byte-identical");
        assertTrue(store.snapshot().isEmpty(), "diagnostic reads remain available on degraded startup");
    }

    @Test
    void journalRecordsWithoutCanonicalDegradesWithoutRecreatingEitherSide() throws Exception {
        // §8.7-2 正本欠落・片側公開禁止: journal records exist but the canonical file is gone.
        Path path = storePath();
        String rows = BagOperationJournal.HEADER + "\n" + acceptedRow(1L);
        Files.writeString(opsPath(path), rows, StandardCharsets.UTF_8);

        BagStore store = newStore(path);
        assertTrue(store.isOpsDegraded());
        // B-271追加: no marker accompanies this journal, so load degrades marker-missing
        // (no backfill/adoption) before canonical reconciliation can report canonical-missing.
        assertEquals("marker-missing", store.operationJournal().issue());
        assertFalse(Files.exists(markerPath(path)), "a missing marker must never be backfilled");
        assertNull(store.create(BagRarity.COMMON));
        assertFalse(store.saveSyncForOperation());
        assertFalse(Files.exists(path), "a missing canonical file must not be recreated from one side");
        assertEquals(rows, Files.readString(opsPath(path), StandardCharsets.UTF_8));
    }

    @Test
    void existingJournalWithoutMarkerDegradesWithoutBackfillOrAdoption() throws Exception {
        // B-271追加 (marker欠落): an existing valid FUBAGOPS2 journal with a certainly absent
        // marker is neither backfilled nor adopted. Both originals stay byte-identical, no
        // marker is recreated, writes are refused, and the parsed records stay invisible.
        Path dir = Files.createDirectories(tempDir.resolve("marker-missing"));
        Path path = dir.resolve("bags.yml");
        Files.writeString(path, "{}\n", StandardCharsets.UTF_8);
        byte[] bagsBefore = Files.readAllBytes(path);
        String rows = BagOperationJournal.HEADER + "\n" + acceptedRow(1L);
        Files.writeString(opsPath(path), rows, StandardCharsets.UTF_8);

        BagStore store = newStore(path);
        assertTrue(store.isOpsDegraded(), "marker-missing journal must degrade ops");
        assertEquals("marker-missing", store.operationJournal().issue());
        assertTrue(store.isWriteBlocked());
        assertFalse(
                store.operationJournal().hasAnyRecord(),
                "journal contents must not be adopted without a marker");
        assertEquals(0, store.operationJournal().unresolvedCount());
        assertFalse(Files.exists(markerPath(path)), "the marker must never be backfilled");
        assertEquals(rows, Files.readString(opsPath(path), StandardCharsets.UTF_8));
        assertTrue(java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)));
        assertNull(store.create(BagRarity.COMMON));
        assertFalse(store.saveSyncForOperation());

        // Header-only journal without a marker takes the same degrade path.
        Path headerDir = Files.createDirectories(tempDir.resolve("marker-missing-header"));
        Path headerOps = headerDir.resolve(BagOperationJournal.FILE_NAME);
        Files.writeString(headerOps, BagOperationJournal.HEADER + "\n", StandardCharsets.UTF_8);
        BagOperationJournal headerJournal = new BagOperationJournal(headerOps, LOGGER);
        assertTrue(headerJournal.isDegraded());
        assertEquals("marker-missing", headerJournal.issue());
        assertFalse(
                Files.exists(headerDir.resolve(BagOperationJournal.MARKER_FILE_NAME)),
                "header-only adoption must not fabricate a marker either");
    }

    @Test
    void startupHoldIsAppliedByConstructionBeforeAnyOperationOrQueue() throws Exception {
        // §8.7-2 起動ゲート: construction alone (before FuguBagsPlugin registers any listener,
        // periodic task, or user operation) applies the unresolved hold, appends nothing, and
        // leaves both originals byte-identical; diagnostic reads remain.
        Path path = storePath();
        BagStore first = newStore(path);
        BagInstance bag = first.create(BagRarity.COMMON);
        assertNotNull(bag);
        Path ops = opsPath(path);
        BagOperationJournal journal = new BagOperationJournal(ops, LOGGER, BagOperationJournal.FORCE_TRUE);
        UUID crashedOp = UUID.randomUUID();
        assertTrue(journal.append(crashedOp, "GUI_WITHDRAW", 1L, BagOperationJournal.State.ACCEPTED, "bag=manual"));
        assertTrue(journal.append(crashedOp, "GUI_WITHDRAW", 1L, BagOperationJournal.State.PROCESSING, ""));
        byte[] opsBefore = Files.readAllBytes(ops);
        byte[] bagsBefore = Files.readAllBytes(path);

        BagStore restarted = newStore(path);
        assertTrue(restarted.isWriteHeld(), "hold must be applied by construction alone");
        assertTrue(restarted.isWriteBlocked());
        assertNotNull(restarted.get(bag.id()), "safe diagnostic read stays available while held");
        assertTrue(
                java.util.Arrays.equals(opsBefore, Files.readAllBytes(ops)),
                "startup must append nothing before the gate is applied");
        assertTrue(java.util.Arrays.equals(bagsBefore, Files.readAllBytes(path)));
        assertNull(restarted.create(BagRarity.EPIC), "no dependent operation may start while held");
        assertFalse(restarted.saveSyncForOperation());
        assertTrue(java.util.Arrays.equals(opsBefore, Files.readAllBytes(ops)), "refused ops append nothing");
    }

    @Test
    void dispatchInvalidationDuringEffectSerializesExactlyOnceToUnknown() throws Exception {
        // §8.1/§8.7-1: a hold issued while the external effect is in flight is serialized by
        // the dispatch boundary — the effect runs exactly once (never re-sent), the outcome
        // is UNKNOWN, and no CONFIRMED/success is ever recorded.
        Path path = storePath();
        BagStore store = newStore(path);
        java.util.concurrent.CountDownLatch effectEntered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseEffect = new java.util.concurrent.CountDownLatch(1);
        AtomicInteger effectRuns = new AtomicInteger();
        AtomicBoolean holdReturned = new AtomicBoolean(false);

        Thread opThread =
                new Thread(
                        () ->
                                store.runOperation(
                                        "CREATE",
                                        "bag=dispatch-boundary",
                                        List.of("EFFECT"),
                                        () -> {
                                            effectRuns.incrementAndGet();
                                            effectEntered.countDown();
                                            try {
                                                releaseEffect.await(10, java.util.concurrent.TimeUnit.SECONDS);
                                            } catch (InterruptedException ex) {
                                                Thread.currentThread().interrupt();
                                            }
                                        },
                                        () -> true));
        opThread.setDaemon(true);
        opThread.start();
        assertTrue(
                effectEntered.await(10, java.util.concurrent.TimeUnit.SECONDS),
                "dispatch must reach the effect");
        Thread holdThread =
                new Thread(
                        () -> {
                            store.markWriteHeld("boundary-test");
                            holdReturned.set(true);
                        });
        holdThread.setDaemon(true);
        holdThread.start();
        // Deterministic synchronization: wait until the hold request is visible (the volatile
        // flag is set before the invalidator blocks on the dispatch lock), then release.
        long deadline = System.currentTimeMillis() + 5_000L;
        while (!store.isWriteHeld() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
        assertTrue(store.isWriteHeld(), "hold request must become visible while dispatch is in flight");
        assertFalse(
                holdReturned.get(),
                "invalidation must serialize behind the in-flight dispatch, not interleave with it");
        releaseEffect.countDown();
        opThread.join(10_000L);
        holdThread.join(10_000L);
        assertFalse(opThread.isAlive());
        assertFalse(holdThread.isAlive());
        assertEquals(1, effectRuns.get(), "the dispatched effect must run exactly once");
        assertTrue(store.isWriteHeld());
        List<String[]> rows = journalRows(opsPath(path));
        assertTrue(anyState(rows, "CREATE", "UNKNOWN"), "post-dispatch invalidation must stay UNKNOWN");
        assertFalse(anyStageState(rows, "CREATE", "PARENT", "CONFIRMED"));
    }

    private static PlayerInventory fakeDeliveryInventory(ItemStack[] storage, boolean overflow) {
        return (PlayerInventory)
                Proxy.newProxyInstance(
                        PlayerInventory.class.getClassLoader(),
                        new Class<?>[] {PlayerInventory.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getItem".equals(name) && args != null && args.length == 1) {
                                return storage[(Integer) args[0]];
                            }
                            if ("setItem".equals(name) && args != null && args.length == 2) {
                                storage[(Integer) args[0]] = (ItemStack) args[1];
                                return null;
                            }
                            if ("getContents".equals(name) || "getStorageContents".equals(name)) {
                                ItemStack[] copy = new ItemStack[storage.length];
                                System.arraycopy(storage, 0, copy, 0, storage.length);
                                return copy;
                            }
                            if ("addItem".equals(name)
                                    && args != null
                                    && args.length == 1
                                    && args[0] instanceof ItemStack[] stacks
                                    && stacks.length > 0) {
                                ItemStack stack = stacks[0];
                                if (!overflow) {
                                    for (int i = 0; i < storage.length; i++) {
                                        if (storage[i] == null
                                                || BagCurseRules.isAir(storage[i].getType())) {
                                            storage[i] = stack;
                                            // addItem declares a HashMap return: Map.of()
                                            // would fail the proxy cast and abort the effect.
                                            return new HashMap<>();
                                        }
                                    }
                                }
                                Map<Integer, ItemStack> leftover = new HashMap<>();
                                leftover.put(0, stack);
                                return leftover;
                            }
                            return fakeDefault(method.getReturnType());
                        });
    }

    private static long countShells(ItemStack[] storage, UUID bagId) {
        long total = 0L;
        for (ItemStack stack : storage) {
            if (stack != null && bagId.equals(BagItems.instanceId(stack).orElse(null))) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    /** Legacy implementation that only carries the defaults (version 0 / UNSUPPORTED). */
    private static final class LegacyStubBagQueryService implements BagQueryService {
        @Override public boolean isBag(ItemStack stack) { return false; }
        @Override public boolean isEmptyBag(ItemStack stack) { return false; }
        @Override public boolean isFilledBag(ItemStack stack) { return false; }
        @Override public String rarityName(ItemStack stack) { return null; }
        @Override public ItemStack createEmptyBag(String rarity) { return null; }
        @Override public boolean retireIfEmpty(ItemStack stack) { return false; }
        @Override public UUID instanceId(ItemStack stack) { return null; }
        @Override public void lockEscrow(ItemStack stack) {}
        @Override public void unlockEscrow(ItemStack stack) {}
        @Override public void closeOpenView(UUID instanceId) {}
        @Override public long contentsValueMinor(ItemStack bag, ToLongFunction<ItemStack> quoteUnit) { return 0L; }
        @Override public int usedSlots(ItemStack bag) { return 0; }
        @Override public int slotCount(ItemStack bag) { return 0; }
        @Override public List<BagInstance.PreviewLine> contentsPreview(ItemStack bag, int maxLines) { return List.of(); }
    }

    // ---- headless fakes (trimmed B154 precedent) -------------------------------------------

    @BeforeAll
    static void bootstrapHeadlessRegistry() {
        ensureHeadlessRegistry();
    }

    private static volatile boolean headlessRegistryReady;

    /**
     * Minimal headless Paper bootstrap (fugu-map/fugu-raid precedent): {@code Material#isAir}
     * initializes {@code org.bukkit.Registry}, which dies without a server
     * {@code RegistryAccess} and then poisons every later {@code isAir} call in the JVM.
     * Installing a deterministic fake {@code RegistryAccess} into
     * {@code RegistryAccessHolder} before any test in this class touches Paper registries
     * keeps {@code getType().isAir()} usable headless. Best-effort only: if an earlier test
     * class already poisoned {@code Registry} in this JVM, registry-free tests must still
     * run, so bootstrap failures are swallowed instead of failing the whole class.
     */
    private static synchronized void ensureHeadlessRegistry() {
        if (headlessRegistryReady) {
            return;
        }
        try {
            Class<?> holderClass = Class.forName("io.papermc.paper.registry.RegistryAccessHolder");
            Field instanceField = holderClass.getDeclaredField("INSTANCE");
            instanceField.setAccessible(true);
            Optional<?> existing = (Optional<?>) instanceField.get(null);
            if (existing == null || existing.isEmpty()) {
                setStaticFinalField(instanceField, Optional.of(fakeRegistryAccess()));
            }
            headlessRegistryReady = true;
        } catch (Throwable ignored) {
            // see javadoc: never fail the whole class for the bootstrap
        }
    }

    private static void setStaticFinalField(Field field, Object value)
            throws ReflectiveOperationException {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field unsafeField = unsafeClass.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Object unsafe = unsafeField.get(null);
        long offset =
                (Long) unsafeClass.getMethod("staticFieldOffset", Field.class).invoke(unsafe, field);
        Object base = unsafeClass.getMethod("staticFieldBase", Field.class).invoke(unsafe, field);
        unsafeClass
                .getMethod("putObject", Object.class, long.class, Object.class)
                .invoke(unsafe, base, offset, value);
    }

    /**
     * BLOCK/ITEM lookups get keyed proxies; every other registry resolves to null (the
     * {@code DataComponentTypes} probe in production tolerates that headless). Registries
     * are created lazily, only after {@code RegistryAccessHolder} holds this access:
     * eagerly proxying {@code org.bukkit.Registry} triggers {@code Registry.<clinit>},
     * which queries {@code RegistryAccess} and would fail (and poison {@code Registry})
     * mid-bootstrap. BLOCK and ITEM must stay separate proxies: a single proxy
     * implementing both interfaces fails generation ({@code typed()} return-type clash).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static RegistryAccess fakeRegistryAccess() {
        return new RegistryAccess() {
            private Registry blockRegistry;
            private Registry itemRegistry;
            private Registry otherRegistry;

            private synchronized Registry blockRegistry() {
                if (blockRegistry == null) {
                    blockRegistry = fakeRegistry(BagOperationLifecycleTest::fakeBlockType);
                }
                return blockRegistry;
            }

            private synchronized Registry itemRegistry() {
                if (itemRegistry == null) {
                    itemRegistry = fakeRegistry(BagOperationLifecycleTest::fakeItemType);
                }
                return itemRegistry;
            }

            private synchronized Registry otherRegistry() {
                if (otherRegistry == null) {
                    otherRegistry = fakeRegistry(null);
                }
                return otherRegistry;
            }

            @Override
            public <T extends Keyed> Registry<T> getRegistry(Class<T> type) {
                if (type == BlockType.class) {
                    return (Registry) blockRegistry();
                }
                if (type == ItemType.class) {
                    return (Registry) itemRegistry();
                }
                return (Registry) otherRegistry();
            }

            @Override
            public <T extends Keyed> Registry<T> getRegistry(RegistryKey<T> registryKey) {
                if (registryKey == RegistryKey.BLOCK) {
                    return (Registry) blockRegistry();
                }
                if (registryKey == RegistryKey.ITEM) {
                    return (Registry) itemRegistry();
                }
                return (Registry) otherRegistry();
            }
        };
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Registry<Keyed> fakeRegistry(
            java.util.function.Function<NamespacedKey, Object> factory) {
        Map<NamespacedKey, Object> cache = new ConcurrentHashMap<>();
        return (Registry<Keyed>)
                Proxy.newProxyInstance(
                        BagOperationLifecycleTest.class.getClassLoader(),
                        new Class<?>[] {Registry.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "get", "getOrThrow" -> {
                                    NamespacedKey key = registryKeyArg(args);
                                    if (key == null || factory == null) {
                                        if ("getOrThrow".equals(method.getName())) {
                                            throw new IllegalArgumentException("unknown key: " + key);
                                        }
                                        return null;
                                    }
                                    return cache.computeIfAbsent(key, factory);
                                }
                                case "stream" -> {
                                    return new ArrayList<>(cache.values()).stream();
                                }
                                case "iterator" -> {
                                    return new ArrayList<>(cache.values()).iterator();
                                }
                                case "size" -> {
                                    return cache.size();
                                }
                                case "toString" -> {
                                    return "HeadlessTestRegistry[size=" + cache.size() + "]";
                                }
                                case "hashCode" -> {
                                    return System.identityHashCode(proxy);
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                default -> {
                                    return fakeDefault(method.getReturnType());
                                }
                            }
                        });
    }

    private static NamespacedKey registryKeyArg(Object[] args) {
        if (args == null || args.length != 1 || args[0] == null) {
            return null;
        }
        try {
            if (args[0] instanceof NamespacedKey key) {
                return key;
            }
            if (args[0] instanceof String str) {
                return NamespacedKey.fromString(str.contains(":") ? str : "minecraft:" + str);
            }
            if (args[0] instanceof net.kyori.adventure.key.Key adventureKey) {
                return NamespacedKey.fromString(adventureKey.asString());
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }

    private static Material materialForKey(NamespacedKey key) {
        try {
            return Material.valueOf(key.getKey().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Object fakeBlockType(NamespacedKey key) {
        String upper = key.getKey().toUpperCase(java.util.Locale.ROOT);
        boolean air = upper.equals("AIR") || upper.equals("CAVE_AIR") || upper.equals("VOID_AIR");
        Material asMaterial = materialForKey(key);
        return Proxy.newProxyInstance(
                BagOperationLifecycleTest.class.getClassLoader(),
                new Class<?>[] {BlockType.class},
                (proxy, method, args) ->
                        switch (method.getName()) {
                            case "getKey", "key" -> key;
                            case "isAir" -> air;
                            case "asMaterial" -> asMaterial;
                            case "toString" -> "HeadlessBlockType[" + key + "]";
                            case "hashCode" -> key.hashCode();
                            case "equals" -> {
                                boolean eq = args != null && args.length == 1 && args[0] == proxy;
                                if (!eq && args != null && args.length == 1
                                        && args[0] instanceof BlockType other) {
                                    try {
                                        eq = key.equals(other.getKey());
                                    } catch (RuntimeException ignored) {
                                        eq = false;
                                    }
                                }
                                yield eq;
                            }
                            default -> fakeDefault(method.getReturnType());
                        });
    }

    private static Object fakeItemType(NamespacedKey key) {
        String upper = key.getKey().toUpperCase(java.util.Locale.ROOT);
        Material asMaterial = materialForKey(key);
        return Proxy.newProxyInstance(
                BagOperationLifecycleTest.class.getClassLoader(),
                new Class<?>[] {ItemType.class},
                (proxy, method, args) ->
                        switch (method.getName()) {
                            case "getKey", "key" -> key;
                            case "asMaterial" -> asMaterial;
                            case "getMaxStackSize" -> upper.contains("SWORD") ? 1 : 64;
                            case "toString" -> "HeadlessItemType[" + key + "]";
                            case "hashCode" -> key.hashCode();
                            case "equals" -> {
                                boolean eq = args != null && args.length == 1 && args[0] == proxy;
                                if (!eq && args != null && args.length == 1
                                        && args[0] instanceof ItemType other) {
                                    try {
                                        eq = key.equals(other.getKey());
                                    } catch (RuntimeException ignored) {
                                        eq = false;
                                    }
                                }
                                yield eq;
                            }
                            default -> fakeDefault(method.getReturnType());
                        });
    }

    /**
     * Guards only the {@code Material.isAir()} production paths ({@code PlayerFit}):
     * {@code isAir} initializes {@code org.bukkit.Registry}, and if another test class in
     * the same JVM already poisoned {@code Registry} (failed {@code <clinit>} without a
     * {@code RegistryAccess}) before this class bootstrapped, every later {@code isAir}
     * throws {@code NoClassDefFoundError} and the class cannot be resurrected in-process.
     * Targeted runs of this class always bootstrap first and execute; this assumption only
     * skips in the poisoned full-suite ordering instead of failing.
     */
    private static void assumeHeadlessRegistryUsable() {
        boolean usable;
        try {
            usable = !Material.DIAMOND.isAir();
        } catch (Throwable ex) {
            usable = false;
        }
        assumeTrue(usable, "headless org.bukkit.Registry already poisoned by an earlier test class");
    }

    private static void assumeVanillaStackProbe() {
        try {
            int probe = new FakeItemStack(Material.DIAMOND, 1, Map.of()).getMaxStackSize();
            assumeTrue(probe > 0, "headless max-stack probe unavailable");
        } catch (Throwable ex) {
            assumeTrue(false, "headless ItemStack surface unavailable: " + ex.getClass().getSimpleName());
        }
    }

    private static boolean containsAmount(ItemStack[] storage, Material type, int amount) {
        for (ItemStack stack : storage) {
            if (stack != null && stack.getType() == type && stack.getAmount() == amount) {
                return true;
            }
        }
        return false;
    }

    /** Ground-side seam fake: a working reduction, a silent no-op, or a throwing removal. */
    private static final class FakeGround implements BagService.GroundItemHandle {
        private int amount;
        private final boolean silentFailure;
        private final boolean throwing;

        FakeGround(int amount) {
            this(amount, false, false);
        }

        private FakeGround(int amount, boolean silentFailure, boolean throwing) {
            this.amount = amount;
            this.silentFailure = silentFailure;
            this.throwing = throwing;
        }

        static FakeGround silentlyFailing(int amount) {
            return new FakeGround(amount, true, false);
        }

        static FakeGround throwing(int amount) {
            return new FakeGround(amount, false, true);
        }

        @Override
        public int currentAmount() {
            return amount;
        }

        @Override
        public boolean reduceBy(long taken) {
            if (throwing) {
                throw new IllegalStateException("forced ground removal failure");
            }
            if (silentFailure) {
                return true; // claims success but removes nothing: the verifier must catch it
            }
            if (taken < 0L || taken > amount) {
                return false;
            }
            amount -= (int) taken;
            return true;
        }
    }

    private static ItemStack fakeShell(UUID bagId, BagRarity rarity) {
        Map<NamespacedKey, Object> pdc = new LinkedHashMap<>();
        pdc.put(BagItems.INSTANCE_KEY, bagId.toString());
        pdc.put(BagItems.RARITY_KEY, rarity.name());
        pdc.put(BagItems.GENERATION_KEY, 0);
        return new FakeItemStack(Material.BUNDLE, 1, pdc);
    }

    /**
     * Inventory fake whose {@code addItem} stacks onto similar slots like real Bukkit (the
     * plain {@link #fakePlayerInventory} only fills empty slots, which cannot express a
     * partial-room withdraw against a similar stack).
     */
    private static PlayerInventory fakeStackingPlayerInventory(ItemStack[] storage) {
        return (PlayerInventory)
                Proxy.newProxyInstance(
                        PlayerInventory.class.getClassLoader(),
                        new Class<?>[] {PlayerInventory.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getItem".equals(name) && args != null && args.length == 1) {
                                return storage[(Integer) args[0]];
                            }
                            if ("setItem".equals(name) && args != null && args.length == 2) {
                                storage[(Integer) args[0]] = (ItemStack) args[1];
                                return null;
                            }
                            if ("getContents".equals(name) || "getStorageContents".equals(name)) {
                                ItemStack[] copy = new ItemStack[storage.length];
                                System.arraycopy(storage, 0, copy, 0, storage.length);
                                return copy;
                            }
                            if ("addItem".equals(name) && args != null) {
                                Map<Integer, ItemStack> leftover = new HashMap<>();
                                int leftoverSlot = 0;
                                List<ItemStack> incoming = new ArrayList<>();
                                for (Object arg : args) {
                                    if (arg instanceof ItemStack[] stacks) {
                                        incoming.addAll(java.util.Arrays.asList(stacks));
                                    } else if (arg instanceof ItemStack stack) {
                                        incoming.add(stack);
                                    }
                                }
                                for (ItemStack stack : incoming) {
                                    int max = stack.getMaxStackSize();
                                    if (max < 1) {
                                        max = 64;
                                    }
                                    int remaining = stack.getAmount();
                                    for (int i = 0; i < storage.length && remaining > 0; i++) {
                                        ItemStack slot = storage[i];
                                        if (slot != null
                                                && slot.isSimilar(stack)
                                                && slot.getAmount() < max) {
                                            int add = Math.min(max - slot.getAmount(), remaining);
                                            slot.setAmount(slot.getAmount() + add);
                                            remaining -= add;
                                        }
                                    }
                                    if (remaining > 0) {
                                        boolean placed = false;
                                        for (int i = 0; i < storage.length; i++) {
                                            if (storage[i] == null) {
                                                stack.setAmount(remaining);
                                                storage[i] = stack;
                                                placed = true;
                                                break;
                                            }
                                        }
                                        if (!placed) {
                                            stack.setAmount(remaining);
                                            leftover.put(leftoverSlot++, stack);
                                        }
                                    }
                                }
                                return leftover;
                            }
                            return fakeDefault(method.getReturnType());
                        });
    }

    private static PlayerInventory fakePlayerInventory(ItemStack[] storage) {
        return (PlayerInventory)
                Proxy.newProxyInstance(
                        PlayerInventory.class.getClassLoader(),
                        new Class<?>[] {PlayerInventory.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getItem".equals(name) && args != null && args.length == 1) {
                                return storage[(Integer) args[0]];
                            }
                            if ("setItem".equals(name) && args != null && args.length == 2) {
                                storage[(Integer) args[0]] = (ItemStack) args[1];
                                return null;
                            }
                            if ("getContents".equals(name) || "getStorageContents".equals(name)) {
                                ItemStack[] copy = new ItemStack[storage.length];
                                System.arraycopy(storage, 0, copy, 0, storage.length);
                                return copy;
                            }
                            if ("addItem".equals(name) && args != null) {
                                // Varargs arrive as one ItemStack[] argument, never bare stacks.
                                Map<Integer, ItemStack> leftover = new HashMap<>();
                                int leftoverSlot = 0;
                                List<ItemStack> incoming = new ArrayList<>();
                                for (Object arg : args) {
                                    if (arg instanceof ItemStack[] stacks) {
                                        for (ItemStack stack : stacks) {
                                            incoming.add(stack);
                                        }
                                    } else if (arg instanceof ItemStack stack) {
                                        incoming.add(stack);
                                    }
                                }
                                for (ItemStack stack : incoming) {
                                    boolean placed = false;
                                    for (int i = 0; i < storage.length; i++) {
                                        if (storage[i] == null) {
                                            storage[i] = stack;
                                            placed = true;
                                            break;
                                        }
                                    }
                                    if (!placed) {
                                        leftover.put(leftoverSlot++, stack);
                                    }
                                }
                                return leftover;
                            }
                            return fakeDefault(method.getReturnType());
                        });
    }

    private static Player fakePlayer(PlayerInventory inventory) {
        Inventory top =
                (Inventory)
                        Proxy.newProxyInstance(
                                Inventory.class.getClassLoader(),
                                new Class<?>[] {Inventory.class},
                                (proxy, method, args) -> fakeDefault(method.getReturnType()));
        InventoryView view =
                (InventoryView)
                        Proxy.newProxyInstance(
                                InventoryView.class.getClassLoader(),
                                new Class<?>[] {InventoryView.class},
                                (proxy, method, args) ->
                                        "getTopInventory".equals(method.getName())
                                                ? top
                                                : fakeDefault(method.getReturnType()));
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("getInventory".equals(name)) {
                                return inventory;
                            }
                            if ("getOpenInventory".equals(name)) {
                                return view;
                            }
                            if ("isOnline".equals(name)) {
                                return true;
                            }
                            if ("getUniqueId".equals(name)) {
                                return UUID.fromString("99999999-9999-9999-9999-999999999999");
                            }
                            if ("getName".equals(name)) {
                                return "tester";
                            }
                            return fakeDefault(method.getReturnType());
                        });
    }

    private static Object fakeDefault(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        return null;
    }

    private static final class FakeItemStack extends ItemStack {
        private final Material type;
        private int amount;
        private final Map<NamespacedKey, Object> pdc;
        private ItemMeta meta;

        FakeItemStack(Material type, int amount, Map<NamespacedKey, Object> pdc) {
            this.type = type;
            this.amount = amount;
            this.pdc = pdc == null ? new LinkedHashMap<>() : new LinkedHashMap<>(pdc);
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public int getMaxStackSize() {
            // Headless fake: the inherited ItemStack/Material probe needs a live Paper
            // registry and fails without a server, which used to skip every
            // vanilla-stack-dependent test. Deterministic table for this suite's materials
            // (vanilla values): the sword stacks to 1, everything else (diamond, dirt,
            // emerald, bundle) stacks to 64.
            return type == Material.DIAMOND_SWORD ? 1 : 64;
        }

        @Override
        public boolean hasItemMeta() {
            return true; // fake stacks always carry a readable meta proxy
        }

        @Override
        public ItemMeta getItemMeta() {
            if (meta == null) {
                meta = fakeMeta(pdc);
            }
            return meta;
        }

        @Override
        public boolean setItemMeta(ItemMeta itemMeta) {
            meta = itemMeta;
            return true;
        }

        @Override
        public byte[] serializeAsBytes() {
            return type.name().getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public boolean isSimilar(ItemStack other) {
            return other != null && other.getType() == type;
        }

        @Override
        public ItemStack clone() {
            return new FakeItemStack(type, amount, pdc);
        }
    }

    private static ItemMeta fakeMeta(Map<NamespacedKey, Object> pdc) {
        PersistentDataContainer pdcProxy = fakePdc(pdc);
        return (ItemMeta)
                Proxy.newProxyInstance(
                        ItemMeta.class.getClassLoader(),
                        new Class<?>[] {ItemMeta.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getEnchants", "getStoredEnchants" -> Map.of();
                                    case "hasEnchants", "hasStoredEnchants" -> false;
                                    case "getPersistentDataContainer" -> pdcProxy;
                                    case "lore" -> List.of();
                                    default -> fakeDefault(method.getReturnType());
                                });
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("set".equals(name) && args != null && args.length == 3) {
                                store.put((NamespacedKey) args[0], args[2]);
                                return null;
                            }
                            if ("remove".equals(name) && args != null && args.length == 1) {
                                store.remove((NamespacedKey) args[0]);
                                return null;
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2
                                        && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            return fakeDefault(method.getReturnType());
                        });
    }
}
