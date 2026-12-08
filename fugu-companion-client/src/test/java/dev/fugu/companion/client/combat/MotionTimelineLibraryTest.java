package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimelineLibrary;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MotionTimelineLibraryTest {
    @TempDir
    Path tempDir;

    @Test
    void loadsBundledDefaultsAndAppliesPrimaryAndCustomOverrides() throws Exception {
        Path primary = tempDir.resolve("config").resolve("fugu-companion").resolve("motions");
        Path custom = tempDir.resolve("studio-motions");
        Files.createDirectories(primary);
        Files.createDirectories(custom);

        Files.writeString(
                primary.resolve("hunter_basic_1.json"),
                "{\"schemaVersion\":1,\"id\":\"hunter_basic_1\",\"name\":\"PrimaryOverride\",\"totalFrames\":33}",
                StandardCharsets.UTF_8);
        Files.writeString(
                primary.resolve("custom_primary.json"),
                "{\"schemaVersion\":1,\"id\":\"custom_primary\",\"name\":\"FromPrimary\",\"totalFrames\":18}",
                StandardCharsets.UTF_8);
        Files.writeString(
                custom.resolve("hunter_basic_1.json"),
                "{\"schemaVersion\":1,\"id\":\"hunter_basic_1\",\"name\":\"CustomOverride\",\"totalFrames\":44}",
                StandardCharsets.UTF_8);

        MotionTimelineLibrary lib = MotionTimelineLibrary.forGameDir(tempDir, custom.toString());
        assertEquals(109, lib.listIds().size());
        assertTrue(lib.listIds().containsAll(
                java.util.List.of(
                        "custom_primary",
                        "hunter_basic_1",
                        "hunter_heavy",
                        "hunter_plunge",
                        "hunter_dash_attack",
                        "warrior_plunge",
                        "warrior_dash_attack",
                        "mage_plunge",
                        "mage_dash_attack",
                        "assassin_plunge",
                        "assassin_dash_attack",
                        "priest_plunge",
                        "priest_dash_attack",
                        "necromancer_plunge",
                        "necromancer_dash_attack",
                        "hunter_rapid",
                        "hunter_ult")));
        assertEquals("CustomOverride", lib.get("hunter_basic_1").orElseThrow().name());
        assertEquals(44, lib.get("hunter_basic_1").orElseThrow().totalFrames());
        assertEquals("FromPrimary", lib.get("custom_primary").orElseThrow().name());
    }

    @Test
    void hotReloadsOnMtimeChangeAndKeepsLastValidClipOnSyntaxError() throws Exception {
        Path primary = tempDir.resolve("config").resolve("fugu-companion").resolve("motions");
        Files.createDirectories(primary);
        Path clipFile = primary.resolve("hot_clip.json");

        Instant t1 = Instant.parse("2026-12-04T00:00:00Z");
        Files.writeString(
                clipFile,
                "{\"schemaVersion\":1,\"id\":\"hot_clip\",\"name\":\"V1\",\"totalFrames\":24}",
                StandardCharsets.UTF_8);
        Files.setLastModifiedTime(clipFile, FileTime.from(t1));

        MotionTimelineLibrary lib = MotionTimelineLibrary.forGameDir(tempDir, "");
        long rev1 = lib.revision();
        MotionTimeline v1 = lib.get("hot_clip").orElseThrow();
        assertEquals("V1", v1.name());
        assertEquals(24, v1.totalFrames());
        assertFalse(lib.reloadIfChanged());

        // Update to V2 with new mtime -> hot-reloads.
        Instant t2 = t1.plusSeconds(2);
        Files.writeString(
                clipFile,
                "{\"schemaVersion\":1,\"id\":\"hot_clip\",\"name\":\"V2\",\"totalFrames\":36}",
                StandardCharsets.UTF_8);
        Files.setLastModifiedTime(clipFile, FileTime.from(t2));
        assertTrue(lib.reloadIfChanged());
        assertTrue(lib.revision() > rev1);
        assertEquals("V2", lib.get("hot_clip").orElseThrow().name());
        assertEquals(36, lib.get("hot_clip").orElseThrow().totalFrames());

        // Corrupt file with new mtime -> keeps V2 and records error.
        Instant t3 = t2.plusSeconds(2);
        Files.writeString(clipFile, "{ broken json", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(clipFile, FileTime.from(t3));
        lib.reloadIfChanged();
        assertEquals("V2", lib.get("hot_clip").orElseThrow().name());
        assertEquals(36, lib.get("hot_clip").orElseThrow().totalFrames());
        assertTrue(lib.lastErrors().containsKey(clipFile.toAbsolutePath().normalize()));

        // Repair file -> reloads V3 and clears error.
        Instant t4 = t3.plusSeconds(2);
        Files.writeString(
                clipFile,
                "{\"schemaVersion\":1,\"id\":\"hot_clip\",\"name\":\"V3\",\"totalFrames\":48}",
                StandardCharsets.UTF_8);
        Files.setLastModifiedTime(clipFile, FileTime.from(t4));
        assertTrue(lib.reloadIfChanged());
        assertEquals("V3", lib.get("hot_clip").orElseThrow().name());
        assertTrue(lib.lastErrors().isEmpty());

        // Delete file -> clip removed.
        Files.delete(clipFile);
        assertTrue(lib.reloadIfChanged());
        assertTrue(lib.get("hot_clip").isEmpty());
    }

    @Test
    void invalidCustomMotionDirReturnsNullAndRecordsErrorWithoutThrowing() {
        String badDir = "invalid\u0000path*?<>";
        assertEquals(null, MotionTimelineLibrary.resolveCustomDir(badDir));

        MotionTimelineLibrary lib = MotionTimelineLibrary.forGameDir(tempDir, badDir);
        assertEquals(null, lib.customDir());
        assertFalse(lib.lastErrors().isEmpty());
        assertTrue(lib.customDirError() != null && !lib.customDirError().isBlank());
        // Bundled defaults remain usable and polling does not throw.
        assertTrue(lib.get("hunter_ult").isPresent());
        assertFalse(lib.reloadIfChanged());
    }
}
