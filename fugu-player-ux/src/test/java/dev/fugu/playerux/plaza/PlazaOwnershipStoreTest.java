package dev.fugu.playerux.plaza;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-304 Lane C1: plaza world ownership proof (Dot R1〜R3 fail-closed rules). */
class PlazaOwnershipStoreTest {

    @BeforeAll
    static void silenceLogger() {
        Logger.getLogger(PlazaOwnershipStore.class.getName()).setUseParentHandlers(false);
    }

    private static PlazaOwnershipStore store(Path dir) {
        return new PlazaOwnershipStore(dir.resolve("plaza-ownership.yml"), 1, 1);
    }

    private static byte[] write(Path file, String content) throws Exception {
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return Files.readAllBytes(file);
    }

    private static void assertCorruptPreserved(Path dir, Path file, byte[] before) throws Exception {
        assertArrayEquals(before, Files.readAllBytes(file), "ownership original must be unchanged");
        boolean foundCopy = false;
        try (var stream = Files.list(dir)) {
            for (Path candidate : stream.toList()) {
                if (candidate.getFileName().toString().startsWith("plaza-ownership.yml.corrupt-")
                        && java.util.Arrays.equals(before, Files.readAllBytes(candidate))) {
                    foundCopy = true;
                    break;
                }
            }
        }
        assertTrue(foundCopy, "expected a preserved .corrupt-*.bak copy of the ownership file");
    }

    @Test
    void createNewAllowedWhenNothingExists(@TempDir Path dir) {
        PlazaOwnershipStore store = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.CREATE_NEW_ALLOWED,
                store.inspectBeforeWorldLoad(false));
        assertFalse(Files.exists(dir.resolve("plaza-ownership.yml")));
        assertFalse(Files.exists(dir.resolve("plaza-ownership.yml.halted")));
        assertFalse(store.isVerifiedOwned());
    }

    @Test
    void unknownExistingWorldDirectoryHaltsWithoutTouchingAnything(@TempDir Path dir) throws Exception {
        Path worldDir = dir.resolve("fugu_hub");
        Files.createDirectories(worldDir);
        byte[] sentinel = write(worldDir.resolve("level.dat"), "unknown-world-data");

        PlazaOwnershipStore store = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.HALTED_UNOWNED_OR_CORRUPT,
                store.inspectBeforeWorldLoad(true));
        assertFalse(Files.exists(dir.resolve("plaza-ownership.yml")),
                "no ownership file may be fabricated over an unknown world");
        assertFalse(Files.exists(dir.resolve("plaza-ownership.yml.halted")),
                "unknown-world halt must not write the latch");
        assertArrayEquals(sentinel, Files.readAllBytes(worldDir.resolve("level.dat")));
        assertFalse(store.isVerifiedOwned());
        assertFalse(store.recordNewlyCreatedWorld("fugu_hub", UUID.randomUUID(), 1, 1));

        PlazaOwnershipStore restarted = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.HALTED_UNOWNED_OR_CORRUPT,
                restarted.inspectBeforeWorldLoad(true));
        assertArrayEquals(sentinel, Files.readAllBytes(worldDir.resolve("level.dat")));
    }

    @Test
    void recordAndVerifyOwnWorldRoundTrips(@TempDir Path dir) throws Exception {
        UUID uid = UUID.randomUUID();
        PlazaOwnershipStore store = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.CREATE_NEW_ALLOWED,
                store.inspectBeforeWorldLoad(false));
        assertTrue(store.recordNewlyCreatedWorld("fugu_hub", uid, 1, 1));
        assertTrue(store.isVerifiedOwned());
        assertTrue(Files.exists(dir.resolve("plaza-ownership.yml")));
        String saved = Files.readString(dir.resolve("plaza-ownership.yml"), StandardCharsets.UTF_8);
        assertTrue(saved.contains("write-seq: 1"), saved);

        PlazaOwnershipStore reloaded = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.OWNED_CANDIDATE,
                reloaded.inspectBeforeWorldLoad(true));
        assertFalse(reloaded.isVerifiedOwned(), "candidate is not trusted before UID verification");
        assertTrue(reloaded.verifyLoadedWorld("fugu_hub", uid));
        assertTrue(reloaded.isVerifiedOwned());
        assertEquals(uid, reloaded.worldUid().orElseThrow());
    }

    @Test
    void uidOrNameMismatchLatchesHaltedAcrossRestart(@TempDir Path dir) throws Exception {
        UUID uid = UUID.randomUUID();
        PlazaOwnershipStore store = store(dir);
        assertTrue(store.recordNewlyCreatedWorld("fugu_hub", uid, 1, 1));
        byte[] recorded = Files.readAllBytes(dir.resolve("plaza-ownership.yml"));

        PlazaOwnershipStore reloaded = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.OWNED_CANDIDATE,
                reloaded.inspectBeforeWorldLoad(true));
        assertFalse(reloaded.verifyLoadedWorld("fugu_hub", UUID.randomUUID()));
        assertTrue(Files.exists(dir.resolve("plaza-ownership.yml.halted")));
        assertFalse(reloaded.isVerifiedOwned());
        assertFalse(reloaded.updateRanchSlot("allay_1", UUID.randomUUID()));
        assertArrayEquals(recorded, Files.readAllBytes(dir.resolve("plaza-ownership.yml")));

        PlazaOwnershipStore restarted = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.HALTED_UNOWNED_OR_CORRUPT,
                restarted.inspectBeforeWorldLoad(true));
        assertFalse(restarted.verifyLoadedWorld("fugu_hub", uid));
        assertArrayEquals(recorded, Files.readAllBytes(dir.resolve("plaza-ownership.yml")));
    }

    @Test
    void corruptOwnershipPreservesOriginalAndSurvivesRestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("plaza-ownership.yml");
        byte[] before = write(file,
                "schema-version: 1\n"
                        + "world-name: fugu_hub\n"
                        + "world-uid: not-a-uuid\n"
                        + "blueprint-generation: 1\n"
                        + "config-generation: 1\n"
                        + "write-seq: 3\n");

        PlazaOwnershipStore store = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.HALTED_UNOWNED_OR_CORRUPT,
                store.inspectBeforeWorldLoad(true));
        assertTrue(Files.exists(dir.resolve("plaza-ownership.yml.halted")));
        assertCorruptPreserved(dir, file, before);

        PlazaOwnershipStore restarted = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.HALTED_UNOWNED_OR_CORRUPT,
                restarted.inspectBeforeWorldLoad(true));
        assertCorruptPreserved(dir, file, before);
        assertFalse(restarted.recordNewlyCreatedWorld("fugu_hub", UUID.randomUUID(), 1, 1));
        assertCorruptPreserved(dir, file, before);
    }

    @Test
    void generationMismatchAndInvalidRanchUuidAreCorrupt(@TempDir Path dir) throws Exception {
        Path genDir = dir.resolve("gen");
        Files.createDirectories(genDir);
        Path genFile = genDir.resolve("plaza-ownership.yml");
        UUID uid = UUID.randomUUID();
        byte[] genBefore = write(genFile,
                "schema-version: 1\n"
                        + "world-name: fugu_hub\n"
                        + "world-uid: " + uid + "\n"
                        + "blueprint-generation: 99\n"
                        + "config-generation: 1\n"
                        + "write-seq: 1\n");
        assertEquals(PlazaOwnershipStore.StartupVerdict.HALTED_UNOWNED_OR_CORRUPT,
                store(genDir).inspectBeforeWorldLoad(true));
        assertCorruptPreserved(genDir, genFile, genBefore);

        Path ranchDir = dir.resolve("ranch");
        Files.createDirectories(ranchDir);
        Path ranchFile = ranchDir.resolve("plaza-ownership.yml");
        byte[] ranchBefore = write(ranchFile,
                "schema-version: 1\n"
                        + "world-name: fugu_hub\n"
                        + "world-uid: " + uid + "\n"
                        + "blueprint-generation: 1\n"
                        + "config-generation: 1\n"
                        + "write-seq: 1\n"
                        + "ranch-slots:\n"
                        + "  allay_1: not-a-uuid\n");
        assertEquals(PlazaOwnershipStore.StartupVerdict.HALTED_UNOWNED_OR_CORRUPT,
                store(ranchDir).inspectBeforeWorldLoad(true));
        assertCorruptPreserved(ranchDir, ranchFile, ranchBefore);
    }

    @Test
    void ranchSlotUpdatesAreAtomicAndReadBackVerified(@TempDir Path dir) throws Exception {
        UUID worldUid = UUID.randomUUID();
        PlazaOwnershipStore store = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.CREATE_NEW_ALLOWED,
                store.inspectBeforeWorldLoad(false));
        assertFalse(store.updateRanchSlot("allay_1", UUID.randomUUID()),
                "slot updates require a recorded+verified world");
        assertFalse(Files.exists(dir.resolve("plaza-ownership.yml")));

        assertTrue(store.recordNewlyCreatedWorld("fugu_hub", worldUid, 1, 1));
        UUID allay = UUID.randomUUID();
        assertTrue(store.updateRanchSlot("allay_1", allay));
        assertEquals(allay, store.ranchSlot("allay_1").orElseThrow());
        assertEquals(2L, store.writeSeq());

        PlazaOwnershipStore reloaded = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.OWNED_CANDIDATE,
                reloaded.inspectBeforeWorldLoad(true));
        assertTrue(reloaded.verifyLoadedWorld("fugu_hub", worldUid));
        assertEquals(allay, reloaded.ranchSlot("allay_1").orElseThrow());

        UUID replacement = UUID.randomUUID();
        assertTrue(reloaded.updateRanchSlot("allay_1", replacement));
        assertEquals(3L, reloaded.writeSeq());

        PlazaOwnershipStore again = store(dir);
        assertEquals(PlazaOwnershipStore.StartupVerdict.OWNED_CANDIDATE,
                again.inspectBeforeWorldLoad(true));
        assertEquals(replacement, again.ranchSlot("allay_1").orElseThrow());
    }
}
