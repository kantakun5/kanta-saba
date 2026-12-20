package dev.fugu.bags;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-271/LB01: an incomplete {@code bags.yml} load must block every save path and leave the
 * original file byte-identical (with a {@code .corrupt-<epochMillis>} preservation copy), while
 * a missing file, a serializer-produced empty file and a fully readable existing file remain
 * writable exactly as before.
 */
class BagStorePreservationTest {
    private static final String BAG1 = "11111111-1111-1111-1111-111111111111";
    private static final String BAG2 = "22222222-2222-2222-2222-222222222222";
    private static final String BAG3 = "33333333-3333-3333-3333-333333333333";
    private static final Logger LOGGER = newLogger();

    @TempDir Path tempDir;

    private static Logger newLogger() {
        Logger logger = Logger.getLogger("BagStorePreservationTest");
        logger.setUseParentHandlers(false);
        return logger;
    }

    private Path storePath() {
        return tempDir.resolve("bags.yml");
    }

    private static BagStore newStore(Path path) {
        return new BagStore(path.toFile(), LOGGER);
    }

    /**
     * Establishes the journal-era side files (header-only operation journal + existence
     * marker) next to an established canonical fixture. Root cause for adding this to the
     * clean-canonical fixtures below (Dot改訂 §8.1 startup gate): an established canonical
     * file with neither journal nor marker is provenance-unknown journal loss and now
     * degrades {@code opsDegraded}; the normal established state under the journal contract
     * includes both files, which these fixtures must now represent.
     */
    private static void establishJournal(Path canonical) throws Exception {
        Files.writeString(
                canonical.resolveSibling(BagOperationJournal.FILE_NAME),
                BagOperationJournal.HEADER + "\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                canonical.resolveSibling(BagOperationJournal.MARKER_FILE_NAME),
                "FUBAGOPS2-EXISTS\n",
                StandardCharsets.UTF_8);
    }

    private static byte[] write(Path path, String content) throws Exception {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        Files.write(path, bytes);
        return bytes;
    }

    private static String bagYaml(String id, String rarity, int generation, long revision, String lock) {
        return "  " + id + ":\n"
                + "    rarity: " + rarity + "\n"
                + "    generation: " + generation + "\n"
                + "    revision: " + revision + "\n"
                + "    lock: " + lock + "\n"
                + "    lock-reason: ''\n";
    }

    private static String bagsYaml(String... bagBlocks) {
        StringBuilder out = new StringBuilder("bags:\n");
        for (String block : bagBlocks) {
            out.append(block);
        }
        return out.toString();
    }

    private void assertBlockedPreservesOriginal(Path path, byte[] before, BagStore store) throws Exception {
        assertTrue(store.isWriteBlocked(), "expected writes to be blocked: " + store.loadIssue());
        assertNotNull(store.loadIssue());
        store.saveSync();
        store.saveAsync();
        assertArrayEquals(before, Files.readAllBytes(path), "original bags.yml must be byte-identical");
    }

    private void assertCorruptCopyMatches(Path path, byte[] before) throws Exception {
        String prefix = path.getFileName().toString() + ".corrupt-";
        List<Path> copies = new ArrayList<>();
        try (Stream<Path> stream = Files.list(path.getParent())) {
            stream.filter(candidate -> candidate.getFileName().toString().startsWith(prefix))
                    .forEach(copies::add);
        }
        assertFalse(copies.isEmpty(), "expected a .corrupt-* preservation copy");
        boolean matches = false;
        for (Path copy : copies) {
            if (Files.isRegularFile(copy) && Arrays.equals(before, Files.readAllBytes(copy))) {
                matches = true;
                break;
            }
        }
        assertTrue(matches, "expected a .corrupt-* copy identical to the original");
    }

    @Test
    void missingFileIsNormalAndSaveAsyncSubmitsTaskThatPersists() throws Exception {
        // B-271 §8.2 supersedes the previous expectation that create() queues one async task
        // and persists only when it runs: ledger operations must reach CONFIRMED (synchronous
        // atomic save) before any item is issued, and queue submission is never success. The
        // async queue/submission behavior is now verified through saveAsyncWithResult's future.
        // Root cause for the rename (Dot改訂 §8.2 L365): the public saveSync()/saveAsync()
        // signatures must stay the original void ones, so result-bearing expectations move to
        // the separate saveSyncForOperation()/saveAsyncWithResult() boundaries.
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
        assertFalse(store.isWriteBlocked());
        assertNull(store.loadIssue());

        BagInstance bag = store.create(BagRarity.UNCOMMON);
        assertNotNull(bag);
        assertEquals(0, submitted.get(), "confirmed create persists synchronously, not via queue");
        assertTrue(Files.exists(path), "confirmed create has already replaced bags.yml");

        java.util.concurrent.CompletableFuture<Boolean> future = store.saveAsyncWithResult();
        assertEquals(1, submitted.get());
        assertFalse(future.isDone(), "queued save is not success until the write completes");

        tasks.get(0).run();
        assertTrue(future.get(), "executed saveAsyncWithResult completes true after the atomic write");
        assertTrue(Files.exists(path));

        assertTrue(store.saveSyncForOperation());
        BagStore reloaded = newStore(path);
        assertFalse(reloaded.isWriteBlocked());
        assertNull(reloaded.loadIssue());
        BagInstance loaded = reloaded.get(bag.id());
        assertNotNull(loaded);
        assertEquals(BagRarity.UNCOMMON, loaded.rarity());
    }

    @Test
    void missingFileIsNormalAndSaveSyncPersists() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        assertFalse(store.isWriteBlocked());

        BagInstance bag = store.create(BagRarity.COMMON);
        assertTrue(Files.exists(path));
        store.saveSync();
        assertTrue(Files.readString(path, StandardCharsets.UTF_8).contains(bag.id().toString()));
    }

    @Test
    void publicSaveApiKeepsOriginalVoidSignatures() throws Exception {
        // Dot改訂 §8.2 L365: the public void saveSync()/saveAsync() signatures are the original
        // API contract and must survive; the result-bearing outcomes live on the separate
        // saveSyncForOperation()/saveAsyncWithResult() boundaries approved callers use.
        assertEquals(
                void.class,
                BagStore.class.getMethod("saveSync").getReturnType(),
                "public saveSync must stay void");
        assertEquals(
                void.class,
                BagStore.class.getMethod("saveAsync").getReturnType(),
                "public saveAsync must stay void");
        assertEquals(
                boolean.class,
                BagStore.class.getMethod("saveSyncForOperation").getReturnType());
        assertEquals(
                java.util.concurrent.CompletableFuture.class,
                BagStore.class.getMethod("saveAsyncWithResult").getReturnType());
    }

    @Test
    void emptyBracesFileIsNormalAndWritable() throws Exception {
        Path path = storePath();
        write(path, "{}\n");
        establishJournal(path); // journal-era established state (see helper root cause)
        BagStore store = newStore(path);
        assertFalse(store.isWriteBlocked());
        assertNull(store.loadIssue());
        assertTrue(store.snapshot().isEmpty());

        BagInstance bag = store.create(BagRarity.RARE);
        store.saveSync();
        assertTrue(Files.readString(path, StandardCharsets.UTF_8).contains(bag.id().toString()));

        BagStore reloaded = newStore(path);
        assertFalse(reloaded.isWriteBlocked());
        assertNotNull(reloaded.get(bag.id()));
    }

    @Test
    void emptyBagsSectionFileIsNormalAndWritable() throws Exception {
        Path path = storePath();
        write(path, "bags: {}\n");
        establishJournal(path); // journal-era established state (see helper root cause)
        BagStore store = newStore(path);
        assertFalse(store.isWriteBlocked());
        assertNull(store.loadIssue());
        assertTrue(store.snapshot().isEmpty());

        BagInstance bag = store.create(BagRarity.EPIC);
        store.saveSync();

        BagStore reloaded = newStore(path);
        assertFalse(reloaded.isWriteBlocked());
        assertNotNull(reloaded.get(bag.id()));
    }

    @Test
    void syntaxCorruptYamlBlocksWritesAndPreservesOriginalWithCopy() throws Exception {
        Path path = storePath();
        byte[] before = write(path, "bags:\n  " + BAG1 + ": [unclosed\n");
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertTrue(store.snapshot().isEmpty());
    }

    @Test
    void existingEmptyOrBlankFileBlocksWritesAndPreservesOriginalWithCopy() throws Exception {
        Path path = storePath();
        byte[] before = write(path, "");
        assertBlockedPreservesOriginal(path, before, newStore(path));
        assertCorruptCopyMatches(path, before);

        Path blankPath = tempDir.resolve("bags-blank.yml");
        byte[] blankBefore = write(blankPath, "  \n\n");
        assertBlockedPreservesOriginal(blankPath, blankBefore, newStore(blankPath));
        assertCorruptCopyMatches(blankPath, blankBefore);
    }

    @Test
    void unknownRootKeyWithoutBagsBlocksWrites() throws Exception {
        Path path = storePath();
        byte[] before = write(path, "version: 1\narchive:\n  note: old\n");
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertTrue(store.snapshot().isEmpty());
    }

    @Test
    void unknownRootKeyAlongsideBagsBlocksWrites() throws Exception {
        Path path = storePath();
        byte[] before = write(path, bagsYaml(bagYaml(BAG1, "COMMON", 1, 1, "NONE")) + "version: 1\n");
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
    }

    @Test
    void bagsNonSectionBlocksWrites() throws Exception {
        Path path = storePath();
        byte[] before = write(path, "bags: []\n");
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertTrue(store.snapshot().isEmpty());
    }

    @Test
    void allBagRowsInvalidBlocksWrites() throws Exception {
        Path path = storePath();
        String content =
                "bags:\n"
                        + "  not-a-uuid:\n"
                        + "    rarity: COMMON\n"
                        + "    generation: 0\n"
                        + "    revision: 0\n"
                        + "    lock: NONE\n"
                        + "    lock-reason: ''\n"
                        + "  " + BAG2 + ": not-a-section\n";
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertTrue(store.snapshot().isEmpty());
    }

    @Test
    void partiallyValidBagsAreReadableButWritesStayBlocked() throws Exception {
        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "RARE", 3, 9, "NONE"),
                        "  not-a-uuid:\n    rarity: COMMON\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertTrue(store.isWriteBlocked());
        BagInstance valid = store.get(UUID.fromString(BAG1));
        assertNotNull(valid, "the fully valid bag must remain readable");
        assertEquals(BagRarity.RARE, valid.rarity());
        assertEquals(3, valid.generation());
        assertEquals(9L, valid.revision());

        // B-271 §7.2 supersedes the earlier expectation that create() still registers in memory
        // while blocked: blocked mutations must refuse before any state change (create -> null).
        BagInstance created = store.create(BagRarity.COMMON);
        assertNull(created, "blocked create must refuse before registering anything");
        assertEquals(1, store.snapshot().size(), "only the readable valid bag may be present");

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
    }

    @Test
    void unknownRarityBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        byte[] before = write(path, bagsYaml(bagYaml(BAG1, "MYTHIC", 1, 1, "NONE")));
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)), "unknown rarity must not be rounded to COMMON");
    }

    @Test
    void missingRarityBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        String content =
                "bags:\n"
                        + "  " + BAG1 + ":\n"
                        + "    generation: 1\n"
                        + "    revision: 1\n"
                        + "    lock: NONE\n"
                        + "    lock-reason: ''\n";
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void outOfRangeSlotBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "COMMON", 1, 1, "NONE")
                                + "    slots:\n"
                                + "      99:\n"
                                + "        count: 1\n"
                                + "        item-bytes: \"AAAA\"\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)), "COMMON has 9 slots, so index 99 is out of range");
    }

    @Test
    void undecodableItemBytesBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "RARE", 1, 1, "NONE")
                                + "    slots:\n"
                                + "      0:\n"
                                + "        count: 5\n"
                                + "        item-bytes: \"!!!not-base64!!!\"\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void unknownBagKeyBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        String content = bagsYaml(bagYaml(BAG1, "COMMON", 1, 1, "NONE") + "    bogus-key: true\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void unknownSlotKeyBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "COMMON", 1, 1, "NONE")
                                + "    slots:\n"
                                + "      0:\n"
                                + "        count: 1\n"
                                + "        item-bytes: \"AAAA\"\n"
                                + "        bogus: 1\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void nonPositiveCountBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "COMMON", 1, 1, "NONE")
                                + "    slots:\n"
                                + "      0:\n"
                                + "        count: 0\n"
                                + "        item-bytes: \"AAAA\"\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void nonIntegerRevisionBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        String content =
                "bags:\n"
                        + "  " + BAG1 + ":\n"
                        + "    rarity: COMMON\n"
                        + "    generation: 1\n"
                        + "    revision: soon\n"
                        + "    lock: NONE\n"
                        + "    lock-reason: ''\n";
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void blockedSaveAsyncDoesNotSubmitAsyncTask() throws Exception {
        Path path = storePath();
        byte[] before = write(path, "bags:\n  " + BAG1 + ": [unclosed\n");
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
        assertTrue(store.isWriteBlocked());

        store.saveAsync();
        store.saveSync();

        assertEquals(0, submitted.get(), "blocked saveAsync must not submit any async task");
        assertTrue(tasks.isEmpty());
        assertArrayEquals(before, Files.readAllBytes(path));
        assertCorruptCopyMatches(path, before);
    }

    @Test
    void storeFileBeingADirectoryBlocksWritesAndStaysUntouched() throws Exception {
        Path path = tempDir.resolve("bags-dir.yml");
        Files.createDirectories(path);
        BagStore store = newStore(path);

        assertTrue(store.isWriteBlocked());
        assertNotNull(store.loadIssue());
        store.saveSync();
        store.saveAsync();

        assertTrue(Files.isDirectory(path), "the directory must not be replaced by a save");
    }

    @Test
    void normalExistingBagsReloadAndCanSaveUpdates() throws Exception {
        Path path = storePath();
        write(
                path,
                bagsYaml(
                        bagYaml(BAG1, "COMMON", 2, 7, "NONE"),
                        bagYaml(BAG2, "LEGENDARY", 5, 42, "ESCROW"),
                        bagYaml(BAG3, "EPIC", 0, 0, "NONE")));
        establishJournal(path); // journal-era established state (see helper root cause)
        BagStore store = newStore(path);
        assertFalse(store.isWriteBlocked());
        assertNull(store.loadIssue());

        BagInstance common = store.get(UUID.fromString(BAG1));
        assertNotNull(common);
        assertEquals(BagRarity.COMMON, common.rarity());
        assertEquals(2, common.generation());
        assertEquals(7L, common.revision());
        assertEquals(9, common.slotCount());

        BagInstance legendary = store.get(UUID.fromString(BAG2));
        assertNotNull(legendary);
        assertEquals(BagRarity.LEGENDARY, legendary.rarity());
        assertEquals(5, legendary.generation());
        assertEquals(BagInstance.Lock.ESCROW, legendary.lock());
        assertEquals(54, legendary.slotCount());

        BagInstance epic = store.get(UUID.fromString(BAG3));
        assertNotNull(epic);
        assertEquals(BagRarity.EPIC, epic.rarity());
        assertEquals(36, epic.slotCount());

        BagInstance created = store.create(BagRarity.UNCOMMON);
        store.saveSync();
        assertTrue(Files.readString(path, StandardCharsets.UTF_8).contains(created.id().toString()));

        BagStore reloaded = newStore(path);
        assertFalse(reloaded.isWriteBlocked());
        assertEquals(4, reloaded.snapshot().size());
        assertNotNull(reloaded.get(created.id()));
        assertEquals(
                BagInstance.Lock.ESCROW, reloaded.get(UUID.fromString(BAG2)).lock());
    }

    @Test
    void normalExistingBagWithSlotItemsReloadsWhenHeadlessCodecAvailable() throws Exception {
        // Headless unit tests cannot exercise Paper's ItemStack byte codec (see the DeathKept /
        // Koma precedents in fugu-player-ux); probe it and abort only this slot-item check when
        // the codec is unavailable, instead of failing the whole preservation suite.
        String encoded = null;
        Material decodedType = null;
        try {
            encoded =
                    Base64.getEncoder()
                            .encodeToString(new ItemStack(Material.DIAMOND).serializeAsBytes());
            ItemStack probe = ItemStack.deserializeBytes(Base64.getDecoder().decode(encoded));
            decodedType = probe == null ? null : probe.getType();
        } catch (Throwable ex) {
            encoded = null;
            decodedType = null;
        }
        Assumptions.assumeTrue(
                encoded != null && decodedType == Material.DIAMOND,
                "headless ItemStack codec unavailable; slot-item reload is covered on a live server");

        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "RARE", 1, 4, "NONE")
                                + "    slots:\n"
                                + "      0:\n"
                                + "        count: 64\n"
                                + "        item-bytes: \"" + encoded + "\"\n"
                                + "      3:\n"
                                + "        count: 2\n"
                                + "        item-bytes: \"" + encoded + "\"\n");
        write(path, content);
        establishJournal(path); // journal-era established state (see helper root cause)
        BagStore store = newStore(path);

        assertFalse(store.isWriteBlocked());
        BagInstance bag = store.get(UUID.fromString(BAG1));
        assertNotNull(bag);
        assertFalse(bag.slot(0).isEmpty());
        assertEquals(64L, bag.slot(0).count());
        assertEquals(Material.DIAMOND, bag.slot(0).prototype().getType());
        assertEquals(2L, bag.slot(3).count());

        store.saveSync();
        assertFalse(newStore(path).isWriteBlocked());
    }

    // ---- B-271 §7.1/§7.2 additions: duplicate keys, normalized collisions, strict shapes ----

    @Test
    void duplicateExactBagKeyBlocksWrites() throws Exception {
        Path path = storePath();
        byte[] before =
                write(
                        path,
                        bagsYaml(
                                bagYaml(BAG1, "COMMON", 1, 1, "NONE"),
                                bagYaml(BAG1, "RARE", 2, 2, "NONE")));
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertTrue(store.snapshot().isEmpty(), "duplicate-key file must not publish accepted rows");
    }

    @Test
    void duplicateBagFieldKeyBlocksWrites() throws Exception {
        Path path = storePath();
        String content =
                "bags:\n"
                        + "  " + BAG1 + ":\n"
                        + "    rarity: COMMON\n"
                        + "    rarity: RARE\n"
                        + "    generation: 1\n"
                        + "    revision: 1\n"
                        + "    lock: NONE\n"
                        + "    lock-reason: ''\n";
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertTrue(store.snapshot().isEmpty());
    }

    @Test
    void duplicateRootBagsKeyBlocksWrites() throws Exception {
        Path path = storePath();
        byte[] before =
                write(
                        path,
                        bagsYaml(bagYaml(BAG1, "COMMON", 1, 1, "NONE"))
                                + bagsYaml(bagYaml(BAG2, "RARE", 1, 1, "NONE")));
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertTrue(store.snapshot().isEmpty());
    }

    @Test
    void normalizedUuidCaseCollisionBlocksWrites() throws Exception {
        Path path = storePath();
        String lower = "abcdefab-cdef-abcd-efab-cdefabcdef";
        String upper = "ABCDEFAB-CDEF-ABCD-EFAB-CDEFABCDEF";
        byte[] before =
                write(
                        path,
                        bagsYaml(
                                bagYaml(lower, "COMMON", 1, 1, "NONE"),
                                bagYaml(upper, "RARE", 1, 1, "NONE")));
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertTrue(store.snapshot().isEmpty());
        assertNull(store.get(UUID.fromString(lower)));
    }

    @Test
    void normalizedSlotKeyCollisionBlocksWrites() throws Exception {
        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "RARE", 1, 1, "NONE")
                                + "    slots:\n"
                                + "      01:\n"
                                + "        count: 1\n"
                                + "        item-bytes: \"AAAA\"\n"
                                + "      1:\n"
                                + "        count: 2\n"
                                + "        item-bytes: \"AAAA\"\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void duplicateSlotFieldKeyBlocksWrites() throws Exception {
        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "COMMON", 1, 1, "NONE")
                                + "    slots:\n"
                                + "      0:\n"
                                + "        count: 1\n"
                                + "        count: 2\n"
                                + "        item-bytes: \"AAAA\"\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void flowDuplicateKeyBlocksWrites() throws Exception {
        Path path = storePath();
        byte[] before =
                write(
                        path,
                        "bags: {" + BAG1 + ": {rarity: COMMON}, " + BAG1 + ": {rarity: RARE}}\n");
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
    }

    @Test
    void commentOnlyExistingFileBlocksWrites() throws Exception {
        Path path = storePath();
        byte[] before = write(path, "# just a comment\n# and another\n");
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
    }

    @Test
    void invalidUtf8BlocksWrites() throws Exception {
        Path path = storePath();
        byte[] before = new byte[] {(byte) 0xC3, (byte) 0x28};
        Files.write(path, before);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
    }

    @Test
    void slotsNonSectionBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        byte[] before =
                write(path, bagsYaml(bagYaml(BAG1, "COMMON", 1, 1, "NONE") + "    slots: not-a-section\n"));
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void nonIntegerSlotKeyBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "COMMON", 1, 1, "NONE")
                                + "    slots:\n"
                                + "      abc:\n"
                                + "        count: 1\n"
                                + "        item-bytes: \"AAAA\"\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void missingSlotCountBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "COMMON", 1, 1, "NONE")
                                + "    slots:\n"
                                + "      0:\n"
                                + "        item-bytes: \"AAAA\"\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void blankItemBytesBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "COMMON", 1, 1, "NONE")
                                + "    slots:\n"
                                + "      0:\n"
                                + "        count: 1\n"
                                + "        item-bytes: ''\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)));
    }

    @Test
    void unknownLockBlocksWritesAndRejectsBag() throws Exception {
        Path path = storePath();
        byte[] before = write(path, bagsYaml(bagYaml(BAG1, "COMMON", 1, 1, "SEALED")));
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)), "unknown lock must reject the bag row");
    }

    @Test
    void airItemRowBlocksWritesAndRejectsBagWhenHeadlessCodecAvailable() throws Exception {
        // Same headless-codec limitation as the slot reload test above: probe and abort only
        // this AIR check when Paper's byte codec is unavailable outside a live server.
        String encodedAir = null;
        try {
            byte[] airBytes = new ItemStack(Material.AIR).serializeAsBytes();
            ItemStack probe = ItemStack.deserializeBytes(airBytes);
            if (probe != null && BagCurseRules.isAir(probe.getType())) {
                encodedAir = Base64.getEncoder().encodeToString(airBytes);
            }
        } catch (Throwable ignored) {
            encodedAir = null;
        }
        Assumptions.assumeTrue(
                encodedAir != null, "headless ItemStack codec unavailable; AIR row covered on a live server");

        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "COMMON", 1, 1, "NONE")
                                + "    slots:\n"
                                + "      0:\n"
                                + "        count: 1\n"
                                + "        item-bytes: \"" + encodedAir + "\"\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
        assertNull(store.get(UUID.fromString(BAG1)), "an AIR item row must reject the bag");
    }

    @Test
    void blockedStoreMutationsRefuseWithoutStateChange() throws Exception {
        Path path = storePath();
        String content =
                bagsYaml(
                        bagYaml(BAG1, "RARE", 3, 9, "NONE"),
                        "  not-a-uuid:\n    rarity: COMMON\n");
        byte[] before = write(path, content);
        BagStore store = newStore(path);
        UUID validId = UUID.fromString(BAG1);
        assertTrue(store.isWriteBlocked());
        assertNotNull(store.get(validId), "the valid row stays readable");
        assertEquals(1, store.snapshot().size());

        assertNull(store.create(BagRarity.COMMON), "blocked create must return null");
        assertFalse(store.deleteInstance(validId), "blocked deleteInstance must return false");
        assertNotNull(store.get(validId), "blocked deleteInstance must not remove the row");
        store.remove(validId);
        assertNotNull(store.get(validId), "blocked remove must be a no-op");
        assertNull(
                store.getOrMissing(UUID.randomUUID(), BagRarity.COMMON),
                "blocked getOrMissing must not create a placeholder");
        assertEquals(1, store.snapshot().size());

        assertBlockedPreservesOriginal(path, before, store);
        assertCorruptCopyMatches(path, before);
    }

    @Test
    void cleanStoreMutationsStillWork() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        assertFalse(store.isWriteBlocked());

        BagInstance created = store.create(BagRarity.UNCOMMON);
        assertNotNull(created);
        assertNotNull(store.getOrMissing(created.id(), BagRarity.COMMON));
        assertTrue(store.deleteInstance(created.id()));
        assertNull(store.get(created.id()));
        assertFalse(store.deleteInstance(created.id()));
    }

    @Test
    void staleGenerationSnapshotIsRefusedAtWriteTime() throws Exception {
        Path path = storePath();
        BagStore store = newStore(path);
        long generation = store.loadGeneration();

        BagSnapshot.StoreSnapshot stale =
                new BagSnapshot.StoreSnapshot(9999L, List.of(), generation + 999L);
        store.writeSnapshot(stale);
        assertFalse(Files.exists(path), "a stale-generation snapshot must never be written");

        BagSnapshot.StoreSnapshot fresh = new BagSnapshot.StoreSnapshot(9998L, List.of(), generation);
        store.writeSnapshot(fresh);
        assertTrue(Files.exists(path), "a current-generation snapshot still writes");
    }

    @Test
    void blockedStoreRechecksAtWriteSnapshotExecution() throws Exception {
        Path path = storePath();
        byte[] before = write(path, "bags:\n  " + BAG1 + ": [unclosed\n");
        BagStore store = newStore(path);
        assertTrue(store.isWriteBlocked());

        BagSnapshot.StoreSnapshot snapshot =
                new BagSnapshot.StoreSnapshot(5L, List.of(), store.loadGeneration());
        store.writeSnapshot(snapshot);
        assertArrayEquals(before, Files.readAllBytes(path));
    }

    @Test
    void atomicMoveUnsupportedFailsWithoutNonAtomicFallback() throws Exception {
        Path target = tempDir.resolve("bags.yml");
        write(target, "original\n");

        assertThrows(
                IOException.class,
                () ->
                        BagSnapshot.writeAtomically(
                                target,
                                "replacement\n",
                                (from, to) -> {
                                    throw new AtomicMoveNotSupportedException(from.toString(), to.toString(), "forced");
                                }));
        assertEquals("original\n", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(Files.exists(tempDir.resolve("bags.yml.tmp")), "temp file must be cleaned up");
    }

    @Test
    void atomicWriteForcesCompleteTempFileBeforeAtomicMove() throws Exception {
        // B-271追加: writeAtomically must hand the mover a fully written temp file (written
        // via FileChannel and force(true) before the move), never a partially buffered one,
        // and the target only ever becomes the complete replacement.
        Path target = tempDir.resolve("bags.yml");
        write(target, "original\n");
        java.util.concurrent.atomic.AtomicReference<String> seenAtMove = new java.util.concurrent.atomic.AtomicReference<>();

        BagSnapshot.writeAtomically(
                target,
                "replacement\n",
                (from, to) -> {
                    seenAtMove.set(Files.readString(from, StandardCharsets.UTF_8));
                    Files.move(
                            from,
                            to,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                });

        assertEquals("replacement\n", seenAtMove.get(), "temp file must be complete at move time");
        assertEquals("replacement\n", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(Files.exists(tempDir.resolve("bags.yml.tmp")), "temp file must be gone after the move");
    }

    @Test
    void preservationCopiesAreNeverOverwrittenAcrossLoads() throws Exception {
        Path path = storePath();
        byte[] before = write(path, "bags:\n  " + BAG1 + ": [unclosed\n");
        newStore(path);
        newStore(path);

        String prefix = path.getFileName().toString() + ".corrupt-";
        List<Path> copies = new ArrayList<>();
        try (Stream<Path> stream = Files.list(path.getParent())) {
            stream.filter(candidate -> candidate.getFileName().toString().startsWith(prefix))
                    .forEach(copies::add);
        }
        assertTrue(copies.size() >= 2, "each blocked load must create its own preservation copy");
        for (Path copy : copies) {
            assertArrayEquals(before, Files.readAllBytes(copy), "every copy must match the original");
        }
    }

    // ---- Caller-side refusal (BagWriteGuard + BagService + BagCommand) ----------------------

    /** Minimal headless stack (same subclassing precedent as B154Lane3A3BagsCurseAndLoreTest). */
    private static final class SimpleFakeItemStack extends ItemStack {
        private final Material type;
        private int amount;

        SimpleFakeItemStack(Material type, int amount) {
            this.type = type;
            this.amount = amount;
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
        public ItemStack clone() {
            return new SimpleFakeItemStack(type, amount);
        }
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

    private static Player fakePlayer(
            List<String> messages, AtomicInteger calls, AtomicInteger inventoryCalls) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            calls.incrementAndGet();
                            String name = method.getName();
                            if ("getInventory".equals(name)) {
                                inventoryCalls.incrementAndGet();
                            }
                            if ("isOnline".equals(name)) {
                                return true;
                            }
                            if ("hasPermission".equals(name)) {
                                return true;
                            }
                            if ("sendMessage".equals(name) && args != null && args.length >= 1) {
                                messages.add(String.valueOf(args[0]));
                                return null;
                            }
                            if ("getName".equals(name)) {
                                return "tester";
                            }
                            if ("toString".equals(name)) {
                                return "fakePlayer";
                            }
                            if ("equals".equals(name)) {
                                return proxy == args[0];
                            }
                            if ("hashCode".equals(name)) {
                                return System.identityHashCode(proxy);
                            }
                            return fakeDefault(method.getReturnType());
                        });
    }

    private static CommandSender fakeSender(List<String> messages) {
        return (CommandSender)
                Proxy.newProxyInstance(
                        CommandSender.class.getClassLoader(),
                        new Class<?>[] {CommandSender.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("hasPermission".equals(name)) {
                                return true;
                            }
                            if ("sendMessage".equals(name) && args != null && args.length >= 1) {
                                messages.add(String.valueOf(args[0]));
                                return null;
                            }
                            if ("getName".equals(name)) {
                                return "tester";
                            }
                            if ("toString".equals(name)) {
                                return "fakeSender";
                            }
                            if ("equals".equals(name)) {
                                return proxy == args[0];
                            }
                            if ("hashCode".equals(name)) {
                                return System.identityHashCode(proxy);
                            }
                            return fakeDefault(method.getReturnType());
                        });
    }

    private BagStore blockedStoreWithValidBag() throws Exception {
        Path path = storePath();
        write(
                path,
                bagsYaml(
                        bagYaml(BAG1, "RARE", 3, 9, "NONE"),
                        "  not-a-uuid:\n    rarity: COMMON\n"));
        BagStore store = newStore(path);
        assertTrue(store.isWriteBlocked());
        assertNotNull(store.get(UUID.fromString(BAG1)));
        return store;
    }

    @Test
    void writeGuardBlocksSideEffectsExactlyOnceWhenBlocked() throws Exception {
        write(storePath(), "bags:\n  " + BAG1 + ": [unclosed\n");
        BagStore blocked = newStore(storePath());
        BagStore clean = newStore(tempDir.resolve("clean-bags.yml"));

        AtomicInteger messages = new AtomicInteger();
        AtomicInteger sideEffects = new AtomicInteger();
        boolean refused = BagWriteGuard.refuseIfBlocked(blocked, () -> messages.incrementAndGet());
        if (!refused) {
            sideEffects.incrementAndGet(); // caller would-proceed marker
        }
        assertTrue(refused);
        assertEquals(1, messages.get(), "refusal message must fire exactly once");
        assertEquals(0, sideEffects.get(), "no guarded side effect may run while blocked");

        boolean refusedClean = BagWriteGuard.refuseIfBlocked(clean, () -> messages.incrementAndGet());
        if (!refusedClean) {
            sideEffects.incrementAndGet();
        }
        assertFalse(refusedClean);
        assertEquals(1, messages.get());
        assertEquals(1, sideEffects.get(), "clean stores proceed exactly as before");

        List<String> sink = new ArrayList<>();
        assertTrue(
                BagWriteGuard.refuseIfBlocked(blocked, () -> sink.add(BagWriteGuard.BLOCKED_MESSAGE)));
        assertEquals(List.of(BagWriteGuard.BLOCKED_MESSAGE), sink);
        assertFalse(BagWriteGuard.isBlocked(null));
    }

    @Test
    void blockedServiceRefusesCreationDeletionStrippingDepositAndOpen() throws Exception {
        BagStore store = blockedStoreWithValidBag();
        BagService service = new BagService(store, new BagGui());
        BagInstance bag = store.get(UUID.fromString(BAG1));
        bag.setSlot(0, new SimpleFakeItemStack(Material.DIAMOND, 1), 5L);
        long revisionBefore = bag.revision();

        // Item creation / registration must not happen.
        assertNull(service.createBag(BagRarity.COMMON));
        assertNull(service.createEmptyBag("common"));
        assertEquals(1, store.snapshot().size());

        // Deletion must not happen.
        assertFalse(service.deleteBagInstance(bag.id()));
        assertNotNull(store.get(bag.id()));

        // Vanishing-strip (item deletion) must not happen.
        assertEquals(0, service.stripVanishingItemsInBag(bag.id()));
        assertEquals(5L, bag.slot(0).count());
        assertEquals(revisionBefore, bag.revision());

        // Auto-deposit (ground -> bag movement) must not touch the player or the bag.
        List<String> messages = new ArrayList<>();
        AtomicInteger playerCalls = new AtomicInteger();
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(messages, playerCalls, inventoryCalls);
        assertEquals(0L, service.autoDeposit(player, new SimpleFakeItemStack(Material.DIAMOND, 5)));
        assertEquals(0, playerCalls.get(), "blocked autoDeposit must not touch the player at all");
        assertEquals(5L, bag.slot(0).count());

        // Opening (which enables GUI item movement) must refuse with the blocked message.
        assertFalse(service.open(player, null));
        assertEquals(0, inventoryCalls.get());
        assertTrue(messages.contains(BagWriteGuard.BLOCKED_MESSAGE));
    }

    @Test
    void blockedCommandGiveRefusesBeforeAnyItemOrLookup() throws Exception {
        BagStore store = blockedStoreWithValidBag();
        BagService service = new BagService(store, new BagGui());
        List<String> messages = new ArrayList<>();
        CommandSender sender = fakeSender(messages);

        boolean result =
                new BagCommand(service)
                        .onCommand(sender, null, "bag", new String[] {"give", "someone", "common"});

        assertTrue(result);
        assertEquals(
                List.of(BagWriteGuard.BLOCKED_MESSAGE),
                messages,
                "give must refuse before creating an item, looking the player up, or claiming success");
        assertEquals(1, store.snapshot().size());
    }

    @Test
    void blockedCommandOpenRefusesBeforeInventoryAccess() throws Exception {
        BagStore store = blockedStoreWithValidBag();
        BagService service = new BagService(store, new BagGui());
        List<String> messages = new ArrayList<>();
        AtomicInteger playerCalls = new AtomicInteger();
        AtomicInteger inventoryCalls = new AtomicInteger();
        Player player = fakePlayer(messages, playerCalls, inventoryCalls);

        boolean result = new BagCommand(service).onCommand(player, null, "bag", new String[0]);

        assertTrue(result);
        assertEquals(List.of(BagWriteGuard.BLOCKED_MESSAGE), messages);
        assertEquals(0, inventoryCalls.get());
    }

    @Test
    void blockedCommandAuditStaysReadOnlyButReportsBlocked() throws Exception {
        BagStore store = blockedStoreWithValidBag();
        BagService service = new BagService(store, new BagGui());
        List<String> messages = new ArrayList<>();
        CommandSender sender = fakeSender(messages);

        boolean result =
                new BagCommand(service)
                        .onCommand(sender, null, "bag", new String[] {"audit", BAG1});

        assertTrue(result);
        assertTrue(
                messages.stream().anyMatch(line -> line.contains("書込遮断中")),
                "audit must report the blocked state instead of implying saves are possible");
    }

    @Test
    void emptyFirstRunSaveSyncReloadsCleanlyWithoutSelfBlocking() throws Exception {
        Path path = storePath();
        assertFalse(Files.exists(path), "test must start from a true first run without bags.yml");

        BagStore first = newStore(path);
        assertFalse(first.isLoadBlocked());
        assertFalse(first.isWriteBlocked());
        assertTrue(first.snapshot().isEmpty());

        assertTrue(first.saveSyncForOperation(), "empty first-run saveSyncForOperation must succeed");
        assertEquals("{}\n", Files.readString(path, StandardCharsets.UTF_8));
        assertTrue(Files.size(path) > 0L, "written bags.yml must not be a zero-byte file");

        BagStore reloaded = newStore(path);
        assertFalse(reloaded.isLoadBlocked(), "reloaded empty first-run file must not self-block");
        assertFalse(reloaded.isWriteBlocked());
        assertTrue(reloaded.snapshot().isEmpty());

        String prefix = path.getFileName().toString() + ".corrupt-";
        List<Path> corruptCopies = new ArrayList<>();
        try (Stream<Path> stream = Files.list(path.getParent())) {
            stream.filter(candidate -> candidate.getFileName().toString().startsWith(prefix))
                    .forEach(corruptCopies::add);
        }
        assertTrue(
                corruptCopies.isEmpty(),
                "empty first-run save must not create a .corrupt-* preservation copy");
    }
}
