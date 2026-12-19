package dev.fugu.companion.fabric.update;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PatchApplierTest {
    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-19T12:34:56Z"), ZoneOffset.UTC);
    private static final String STAMP = "20261219-123456";

    @TempDir
    Path temp;

    private Path modsDir() {
        return temp.resolve("minecraft/mods");
    }

    private Path filesDir() {
        return temp.resolve("updates/files");
    }

    private UpdateJob.Patch patch(String oldName, String newName, byte[] newContent) {
        Path oldPath = oldName == null ? null : modsDir().resolve(oldName);
        return new UpdateJob.Patch(0, oldPath, newName,
                "https://www.knt5.com/downloads/" + newName,
                UpdateTestSupport.sha256Hex(newContent), newContent.length);
    }

    private void writeDownloaded(String filename, byte[] content) throws IOException {
        Files.createDirectories(filesDir());
        Files.write(filesDir().resolve(filename), content);
    }

    private Path findRemovedFile(String filename) throws IOException {
        Path removedRoot = modsDir().resolve("_removed");
        if (!Files.isDirectory(removedRoot)) {
            return null;
        }
        try (Stream<Path> walk = Files.walk(removedRoot)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().equals(filename))
                    .findFirst()
                    .orElse(null);
        }
    }

    @Test
    void appliesNewJarAndEvacuatesOldToRemoved() throws IOException {
        byte[] oldContent = "old companion".getBytes(StandardCharsets.UTF_8);
        byte[] newContent = "new companion".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(modsDir());
        Files.write(modsDir().resolve("FuguCompanion-0.1.6-S9.jar"), oldContent);
        writeDownloaded("FuguCompanion-0.1.7-S9.jar", newContent);

        PatchApplier.Result result = new PatchApplier(FIXED_CLOCK).apply(
                List.of(patch("FuguCompanion-0.1.6-S9.jar", "FuguCompanion-0.1.7-S9.jar", newContent)),
                modsDir(), filesDir());

        assertEquals(1, result.placedCount());
        assertArrayEquals(newContent, Files.readAllBytes(modsDir().resolve("FuguCompanion-0.1.7-S9.jar")));
        assertFalse(Files.exists(modsDir().resolve("FuguCompanion-0.1.6-S9.jar")));
        Path removed = modsDir().resolve("_removed").resolve(STAMP + "-selfupdate/FuguCompanion-0.1.6-S9.jar");
        assertArrayEquals(oldContent, Files.readAllBytes(removed));
        // downloaded cache remains for reuse
        assertArrayEquals(newContent, Files.readAllBytes(filesDir().resolve("FuguCompanion-0.1.7-S9.jar")));
    }

    @Test
    void skipsWhenOldPathAlreadyMatches() throws IOException {
        byte[] newContent = "new companion".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(modsDir());
        Path dest = modsDir().resolve("FuguCompanion-0.1.7-S9.jar");
        Files.write(dest, newContent);
        writeDownloaded("FuguCompanion-0.1.7-S9.jar", newContent);

        PatchApplier.Result result = new PatchApplier(FIXED_CLOCK).apply(
                List.of(patch("FuguCompanion-0.1.7-S9.jar", "FuguCompanion-0.1.7-S9.jar", newContent)),
                modsDir(), filesDir());

        assertEquals(0, result.placedCount());
        assertEquals(1, result.skippedCount());
        assertArrayEquals(newContent, Files.readAllBytes(dest));
        assertFalse(Files.exists(modsDir().resolve("_removed")));
    }

    @Test
    void destAlreadyNewEvacuatesSeparateOldPath() throws IOException {
        byte[] oldContent = "old separate".getBytes(StandardCharsets.UTF_8);
        byte[] newContent = "new companion".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(modsDir());
        Files.write(modsDir().resolve("FuguCompanion-0.1.6-S9.jar"), oldContent);
        Files.write(modsDir().resolve("FuguCompanion-0.1.7-S9.jar"), newContent);
        writeDownloaded("FuguCompanion-0.1.7-S9.jar", newContent);

        PatchApplier.Result result = new PatchApplier(FIXED_CLOCK).apply(
                List.of(patch("FuguCompanion-0.1.6-S9.jar", "FuguCompanion-0.1.7-S9.jar", newContent)),
                modsDir(), filesDir());

        assertEquals(1, result.skippedCount());
        assertEquals(1, result.evacuatedCount());
        assertArrayEquals(newContent, Files.readAllBytes(modsDir().resolve("FuguCompanion-0.1.7-S9.jar")));
        Path removed = findRemovedFile("FuguCompanion-0.1.6-S9.jar");
        assertTrue(removed != null);
        assertArrayEquals(oldContent, Files.readAllBytes(removed));
    }

    @Test
    void allocatesUniqueRemovedDirWhenStampDirExists() throws IOException {
        byte[] oldContent = "old".getBytes(StandardCharsets.UTF_8);
        byte[] newContent = "new".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(modsDir());
        Files.write(modsDir().resolve("old.jar"), oldContent);
        Path existing = modsDir().resolve("_removed").resolve(STAMP + "-selfupdate");
        Files.createDirectories(existing);
        Files.write(existing.resolve("keep.txt"), "keep".getBytes(StandardCharsets.UTF_8));
        writeDownloaded("new.jar", newContent);

        new PatchApplier(FIXED_CLOCK).apply(
                List.of(patch("old.jar", "new.jar", newContent)), modsDir(), filesDir());

        assertArrayEquals("keep".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(existing.resolve("keep.txt")));
        Path removed = modsDir().resolve("_removed").resolve(STAMP + "-selfupdate-2/old.jar");
        assertArrayEquals(oldContent, Files.readAllBytes(removed));
    }

    @Test
    void evacuatesBothOldPathAndExistingDest() throws IOException {
        byte[] oldContent = "old separate".getBytes(StandardCharsets.UTF_8);
        byte[] staleDest = "stale dest".getBytes(StandardCharsets.UTF_8);
        byte[] newContent = "new companion".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(modsDir());
        Files.write(modsDir().resolve("FuguCompanion-0.1.6-S9.jar"), oldContent);
        Files.write(modsDir().resolve("FuguCompanion-0.1.7-S9.jar"), staleDest);
        writeDownloaded("FuguCompanion-0.1.7-S9.jar", newContent);

        PatchApplier.Result result = new PatchApplier(FIXED_CLOCK).apply(
                List.of(patch("FuguCompanion-0.1.6-S9.jar", "FuguCompanion-0.1.7-S9.jar", newContent)),
                modsDir(), filesDir());

        assertEquals(1, result.placedCount());
        assertEquals(2, result.evacuatedCount());
        assertArrayEquals(newContent, Files.readAllBytes(modsDir().resolve("FuguCompanion-0.1.7-S9.jar")));
        assertFalse(Files.exists(modsDir().resolve("FuguCompanion-0.1.6-S9.jar")));
        Path removedOld = findRemovedFile("FuguCompanion-0.1.6-S9.jar");
        Path removedDest = modsDir().resolve("_removed").resolve(STAMP + "-selfupdate/FuguCompanion-0.1.7-S9.jar");
        assertTrue(removedOld != null);
        assertArrayEquals(oldContent, Files.readAllBytes(removedOld));
        assertArrayEquals(staleDest, Files.readAllBytes(removedDest));
    }

    @Test
    void dualEvacuationRollsBackBothFilesOnLaterFailure() throws IOException {
        byte[] oldContent = "old separate".getBytes(StandardCharsets.UTF_8);
        byte[] staleDest = "stale dest".getBytes(StandardCharsets.UTF_8);
        byte[] newContent = "new companion".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(modsDir());
        Files.write(modsDir().resolve("FuguCompanion-0.1.6-S9.jar"), oldContent);
        Files.write(modsDir().resolve("FuguCompanion-0.1.7-S9.jar"), staleDest);
        writeDownloaded("FuguCompanion-0.1.7-S9.jar", newContent);
        // second patch: downloaded file missing -> failure after first patch applied
        UpdateJob.Patch p1 = patch("FuguCompanion-0.1.6-S9.jar", "FuguCompanion-0.1.7-S9.jar", newContent);
        UpdateJob.Patch p2 = new UpdateJob.Patch(1, modsDir().resolve("missing-old.jar"), "missing-new.jar",
                "https://www.knt5.com/downloads/missing-new.jar",
                UpdateTestSupport.sha256Hex("x".getBytes(StandardCharsets.UTF_8)), 1);

        assertThrows(IOException.class,
                () -> new PatchApplier(FIXED_CLOCK).apply(List.of(p1, p2), modsDir(), filesDir()));

        assertArrayEquals(oldContent, Files.readAllBytes(modsDir().resolve("FuguCompanion-0.1.6-S9.jar")));
        assertArrayEquals(staleDest, Files.readAllBytes(modsDir().resolve("FuguCompanion-0.1.7-S9.jar")));
    }

    @Test
    void rollsBackAllPatchesWhenLaterPatchFails() throws IOException {
        byte[] oldOne = "old one".getBytes(StandardCharsets.UTF_8);
        byte[] newOne = "new one".getBytes(StandardCharsets.UTF_8);
        byte[] oldTwo = "old two".getBytes(StandardCharsets.UTF_8);
        byte[] newTwo = "new two".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(modsDir());
        Files.write(modsDir().resolve("one-old.jar"), oldOne);
        Files.write(modsDir().resolve("two-old.jar"), oldTwo);
        writeDownloaded("one-new.jar", newOne);
        // second downloaded file has wrong content for its declared sha
        writeDownloaded("two-new.jar", "wrong".getBytes(StandardCharsets.UTF_8));

        UpdateJob.Patch p1 = patch("one-old.jar", "one-new.jar", newOne);
        UpdateJob.Patch p2 = new UpdateJob.Patch(1, modsDir().resolve("two-old.jar"), "two-new.jar",
                "https://www.knt5.com/downloads/two-new.jar",
                UpdateTestSupport.sha256Hex(newTwo), newTwo.length);

        assertThrows(IOException.class,
                () -> new PatchApplier(FIXED_CLOCK).apply(List.of(p1, p2), modsDir(), filesDir()));

        // patch1 rolled back: new dest removed, old restored
        assertFalse(Files.exists(modsDir().resolve("one-new.jar")));
        assertArrayEquals(oldOne, Files.readAllBytes(modsDir().resolve("one-old.jar")));
        // patch2 untouched
        assertFalse(Files.exists(modsDir().resolve("two-new.jar")));
        assertArrayEquals(oldTwo, Files.readAllBytes(modsDir().resolve("two-old.jar")));
        // no .part temp files left in mods root
        try (Stream<Path> list = Files.list(modsDir())) {
            assertTrue(list.noneMatch(p -> p.getFileName().toString().contains(".part-")));
        }
    }
}
