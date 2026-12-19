package dev.fugu.companion.fabric.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpdateJobAndStateTest {
    @TempDir
    Path temp;

    private Properties validJob() {
        return UpdateTestSupport.properties(
                "version", "0.1.7-S9",
                "updateDir", temp.resolve("updates/0.1.7-S9").toString(),
                "stateFile", temp.resolve("updates/0.1.7-S9/state.properties").toString(),
                "logFile", temp.resolve("logs/update.log").toString(),
                "parentPid", "4242",
                "parentStartEpochMs", "",
                "gameDir", temp.resolve("minecraft").toString(),
                "modsDir", temp.resolve("minecraft/mods").toString(),
                "patchCount", "1",
                "patch.0.oldPath", "",
                "patch.0.filename", "FuguCompanion-0.1.7-S9.jar",
                "patch.0.url", "https://www.knt5.com/downloads/FuguCompanion-0.1.7-S9.jar",
                "patch.0.sha256", "a".repeat(64),
                "patch.0.sizeBytes", "12345");
    }

    @Test
    void parsesValidJobWithEmptyOptionalFields() throws IOException {
        UpdateJob job = UpdateJob.parse(validJob());
        assertEquals("0.1.7-S9", job.version());
        assertEquals(4242L, job.parentPid());
        assertEquals(0L, job.parentStartEpochMs());
        assertEquals(1, job.patches().size());
        assertNull(job.patches().get(0).oldPath());
        assertEquals(12345L, job.totalBytes());
    }

    @Test
    void parsesJobFromUtf8File() throws IOException {
        Path jobPath = temp.resolve("job.properties");
        UpdateTestSupport.writeProperties(jobPath, validJob());
        UpdateJob job = UpdateJob.load(jobPath);
        assertEquals("FuguCompanion-0.1.7-S9.jar", job.patches().get(0).filename());
    }

    @Test
    void rejectsMissingRequiredKeys() {
        Properties missingVersion = validJob();
        missingVersion.remove("version");
        assertThrows(IOException.class, () -> UpdateJob.parse(missingVersion));

        Properties missingUrl = validJob();
        missingUrl.remove("patch.0.url");
        assertThrows(IOException.class, () -> UpdateJob.parse(missingUrl));

        Properties zeroPatches = validJob();
        zeroPatches.setProperty("patchCount", "0");
        assertThrows(IOException.class, () -> UpdateJob.parse(zeroPatches));

        Properties badPid = validJob();
        badPid.setProperty("parentPid", "not-a-number");
        assertThrows(IOException.class, () -> UpdateJob.parse(badPid));
    }

    @Test
    void rejectsInvalidPatchValues() {
        Properties badSha = validJob();
        badSha.setProperty("patch.0.sha256", "xyz");
        assertThrows(IOException.class, () -> UpdateJob.parse(badSha));

        Properties oversize = validJob();
        oversize.setProperty("patch.0.sizeBytes", Long.toString(SelfUpdatePolicy.MAX_PATCH_BYTES + 1));
        assertThrows(IOException.class, () -> UpdateJob.parse(oversize));

        Properties badFilename = validJob();
        badFilename.setProperty("patch.0.filename", "../evil.jar");
        assertThrows(IOException.class, () -> UpdateJob.parse(badFilename));

        Properties badUrl = validJob();
        badUrl.setProperty("patch.0.url", "http://www.knt5.com/downloads/x.jar");
        assertThrows(IOException.class, () -> UpdateJob.parse(badUrl));
    }

    @Test
    void rejectsRelativePaths() {
        for (String key : new String[]{"updateDir", "stateFile", "logFile", "gameDir", "modsDir"}) {
            Properties relative = validJob();
            relative.setProperty(key, "relative/path");
            assertThrows(IOException.class, () -> UpdateJob.parse(relative), key);
        }
        Properties relativeOldPath = validJob();
        relativeOldPath.setProperty("patch.0.oldPath", "mods/old.jar");
        assertThrows(IOException.class, () -> UpdateJob.parse(relativeOldPath));
    }

    @Test
    void rejectsDuplicateFilenameAndOldPath() {
        Properties duplicateFilename = validJob();
        duplicateFilename.setProperty("patchCount", "2");
        duplicateFilename.setProperty("patch.1.oldPath", "");
        duplicateFilename.setProperty("patch.1.filename", "FuguCompanion-0.1.7-S9.jar");
        duplicateFilename.setProperty("patch.1.url", "https://www.knt5.com/downloads/other.jar");
        duplicateFilename.setProperty("patch.1.sha256", "b".repeat(64));
        duplicateFilename.setProperty("patch.1.sizeBytes", "999");
        assertThrows(IOException.class, () -> UpdateJob.parse(duplicateFilename));

        Properties duplicateOldPath = validJob();
        String oldPath = temp.resolve("minecraft/mods/old.jar").toString();
        duplicateOldPath.setProperty("patchCount", "2");
        duplicateOldPath.setProperty("patch.0.oldPath", oldPath);
        duplicateOldPath.setProperty("patch.1.oldPath", oldPath);
        duplicateOldPath.setProperty("patch.1.filename", "Other-0.1.7.jar");
        duplicateOldPath.setProperty("patch.1.url", "https://www.knt5.com/downloads/Other-0.1.7.jar");
        duplicateOldPath.setProperty("patch.1.sha256", "b".repeat(64));
        duplicateOldPath.setProperty("patch.1.sizeBytes", "999");
        assertThrows(IOException.class, () -> UpdateJob.parse(duplicateOldPath));
    }

    @Test
    void stateWriterUpdatesAtomicallyAndRoundTrips() throws IOException {
        Path stateFile = temp.resolve("updates/v/state.properties");
        UpdateState.Writer writer = new UpdateState.Writer(stateFile, "0.1.7-S9", () -> 1700000000000L);
        writer.write("downloading", 10L, 100L, "downloading");
        UpdateState first = UpdateState.read(stateFile);
        assertEquals("downloading", first.phase());
        assertEquals(10L, first.downloadedBytes());
        assertEquals(1700000000000L, first.updatedAtEpochMs());

        writer.write("ready", 100L, 100L, "ready");
        UpdateState second = UpdateState.read(stateFile);
        assertEquals("ready", second.phase());
        assertEquals("0.1.7-S9", second.version());

        try (Stream<Path> files = Files.list(stateFile.getParent())) {
            assertTrue(files.allMatch(p -> !p.getFileName().toString().contains(".tmp-")),
                    "no temp files left behind");
        }
    }

    @Test
    void stateWriterSanitizesMessageToSingleLine() throws IOException {
        Path stateFile = temp.resolve("state.properties");
        UpdateState.Writer writer = new UpdateState.Writer(stateFile, "v1", () -> 1L);
        writer.write("error", 0L, 0L, "bad\nline\r\ttoken");
        UpdateState state = UpdateState.read(stateFile);
        assertFalse(state.message().contains("\n"));
        assertFalse(state.message().contains("\r"));
    }

    @Test
    void propertiesStoreAtomicRoundTripsUnicode() throws IOException {
        Path file = temp.resolve("nested/dir/value.properties");
        Properties properties = new Properties();
        properties.setProperty("name", "日本語表示名");
        PropertiesFiles.storeAtomic(file, properties);
        assertEquals("日本語表示名", PropertiesFiles.load(file).getProperty("name"));
    }

    @Test
    void rejectsUnknownPhaseOnRead() throws IOException {
        Path stateFile = temp.resolve("state.properties");
        UpdateTestSupport.writeProperties(stateFile, UpdateTestSupport.properties(
                "phase", "bogus",
                "version", "v1",
                "downloadedBytes", "0",
                "totalBytes", "0",
                "message", "",
                "updatedAtEpochMs", "1"));
        assertThrows(IOException.class, () -> UpdateState.read(stateFile));
    }
}
