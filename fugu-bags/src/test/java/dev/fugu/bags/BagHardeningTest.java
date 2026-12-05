package dev.fugu.bags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BagHardeningTest {
    @Test
    void viewOwnedOpenLockPreventsDoubleOpenAndIgnoresNonOwningClose() {
        UUID bagId = UUID.randomUUID();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        Object view1 = new Object();
        Object view2 = new Object();

        BagInstance bag = new BagInstance(bagId, BagRarity.RARE);
        assertTrue(bag.tryLockOpen(alice, view1));
        assertTrue(bag.isOpen());
        assertTrue(bag.isOwnedBy(alice, view1));
        assertFalse(bag.isOwnedBy(alice, view2));
        assertFalse(bag.isOwnedBy(bob, view1));

        // Re-opening into a second window must be blocked while view1 is active.
        assertFalse(bag.tryLockOpen(alice, view2));
        assertFalse(bag.tryLockOpen(bob, view2));

        // Closing an unowned or wrong-player view must NOT drop view1's OPEN lock.
        assertFalse(bag.unlockOpen(alice, view2));
        assertFalse(bag.unlockOpen(bob, view1));
        assertTrue(bag.isOpen());
        assertEquals(alice, bag.openBy());
        assertEquals(view1, bag.openView());

        // Closing the owning view unlocks cleanly.
        assertTrue(bag.unlockOpen(alice, view1));
        assertFalse(bag.isOpen());
        assertTrue(bag.tryLockOpen(bob, view2));
        assertTrue(bag.isOwnedBy(bob, view2));

        // Escrow clears open ownership as well.
        bag.lockEscrow();
        assertEquals(BagInstance.Lock.ESCROW, bag.lock());
        assertFalse(bag.isOwnedBy(bob, view2));
    }

    @Test
    void snapshotRendersValidYamlAndWritesAtomicallyWithoutTmpLeftover(@TempDir Path tempDir) throws Exception {
        UUID bagId = UUID.randomUUID();
        BagSnapshot.StoreSnapshot snapshot = new BagSnapshot.StoreSnapshot(
                1L,
                List.of(new BagSnapshot.BagRecord(
                        bagId,
                        BagRarity.EPIC,
                        2,
                        7L,
                        BagInstance.Lock.ESCROW,
                        "escrow",
                        List.of(new BagSnapshot.SlotRecord(3, 128L, "AQID")))));

        String yamlText = BagSnapshot.renderYaml(snapshot);
        Path target = tempDir.resolve("bags.yml");
        BagSnapshot.writeAtomically(target, yamlText);

        assertTrue(Files.exists(target));
        assertFalse(Files.exists(tempDir.resolve("bags.yml.tmp")));

        YamlConfiguration parsed = YamlConfiguration.loadConfiguration(target.toFile());
        String base = "bags." + bagId;
        assertEquals("EPIC", parsed.getString(base + ".rarity"));
        assertEquals(2, parsed.getInt(base + ".generation"));
        assertEquals(7L, parsed.getLong(base + ".revision"));
        assertEquals("ESCROW", parsed.getString(base + ".lock"));
        assertEquals(128L, parsed.getLong(base + ".slots.3.count"));
        assertEquals("AQID", parsed.getString(base + ".slots.3.item-bytes"));
    }

    @Test
    void sequencedWriterRejectsStaleSnapshotsAndConcurrentWritesConvergeToLatest(@TempDir Path tempDir) throws Exception {
        Path target = tempDir.resolve("bags.yml");
        BagSnapshot.SequencedFileWriter writer = new BagSnapshot.SequencedFileWriter(target);

        assertTrue(writer.writeIfNewer(2L, () -> "seq: 2\n"));
        assertFalse(writer.writeIfNewer(1L, () -> "seq: 1\n"));
        assertEquals("seq: 2\n", Files.readString(target, StandardCharsets.UTF_8));
        assertTrue(writer.writeIfNewer(3L, () -> "seq: 3\n"));
        assertEquals("seq: 3\n", Files.readString(target, StandardCharsets.UTF_8));

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (long seq = 4L; seq <= 24L; seq++) {
                long s = seq;
                tasks.add(() -> writer.writeIfNewer(s, () -> "seq: " + s + "\n"));
            }
            for (Future<Boolean> f : pool.invokeAll(tasks)) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertTrue(writer.writeIfNewer(25L, () -> "seq: 25\n"));
        assertEquals(25L, writer.lastWrittenSeq());
        assertEquals("seq: 25\n", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(Files.exists(tempDir.resolve("bags.yml.tmp")));
    }

    @Test
    void startupPurgeClearsPersistedPhantomAndEmptyBagsAcrossRestart(@TempDir Path tempDir) throws Exception {
        Path knownFile = tempDir.resolve("known-bag-holdings.txt");
        Set<String> session1Known = Set.of("gone-bag", "emptied-bag", "active-bag");
        BagSnapshot.writeAtomically(knownFile, BagSnapshot.formatLines(session1Known));

        Set<String> reloadedKnown = BagSnapshot.loadLines(knownFile);
        assertEquals(session1Known, reloadedKnown);

        Map<String, Map<String, Long>> current = new LinkedHashMap<>();
        current.put("active-bag", Map.of("minecraft:diamond", 16L));
        Set<String> emptyExisting = Set.of("emptied-bag", "pre-upgrade-empty");

        Map<String, Map<String, Long>> firstSync = byId(BagHoldingsCount.diffWithStartupPurge(
                Map.of(), current, reloadedKnown, emptyExisting, true));

        assertEquals(Map.of("minecraft:diamond", 16L), firstSync.get("active-bag"));
        assertEquals(Map.of(), firstSync.get("gone-bag"));
        assertEquals(Map.of(), firstSync.get("emptied-bag"));
        assertEquals(Map.of(), firstSync.get("pre-upgrade-empty"));
        assertEquals(4, firstSync.size());

        // Failed bag reads must be excluded from startup purge candidates.
        Set<String> purgeWithoutFailed = BagHoldingsCount.excludeIds(
                Set.of("gone-bag", "failed-bag"), Set.of("failed-bag"));
        Map<String, Map<String, Long>> failedSafeSync = byId(BagHoldingsCount.diffWithStartupPurge(
                Map.of(), current, purgeWithoutFailed, Set.of(), true));
        assertFalse(failedSafeSync.containsKey("failed-bag"));
        assertEquals(Map.of(), failedSafeSync.get("gone-bag"));

        // Subsequent tick with no changes emits nothing.
        List<BagHoldingsCount.Report> secondSync = BagHoldingsCount.diffWithStartupPurge(
                current, current, current.keySet(), emptyExisting, false);
        assertTrue(secondSync.isEmpty());
    }

    private static Map<String, Map<String, Long>> byId(List<BagHoldingsCount.Report> reports) {
        Map<String, Map<String, Long>> out = new LinkedHashMap<>();
        for (BagHoldingsCount.Report report : reports) {
            out.put(report.bagId(), report.counts());
        }
        return out;
    }
}
