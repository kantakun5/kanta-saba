package dev.fugu.companion.fabric.client.tv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TvBinaryResolverTest {

    @Test
    void envValueWinsOverLocalAppDataAndPath(@TempDir Path tmp) throws Exception {
        Path envExe = Files.createFile(tmp.resolve("env-yt-dlp.exe"));
        Path localBin = Files.createDirectory(tmp.resolve("bin"));
        Files.createFile(localBin.resolve("yt-dlp.exe"));
        Path pathDir = Files.createDirectory(tmp.resolve("pathdir"));
        Files.createFile(pathDir.resolve("yt-dlp.exe"));

        TvBinaryResolver.Resolution resolution = TvBinaryResolver.resolveFirst(
                envExe.toString(), localBin, pathDir.toString(), "yt-dlp", "TEST_ENV");

        assertEquals(envExe.toAbsolutePath().normalize(), resolution.path());
        assertEquals("TEST_ENV", resolution.source());
    }

    @Test
    void localAppDataBinIsSecondChoice(@TempDir Path tmp) throws Exception {
        Path localBin = Files.createDirectory(tmp.resolve("bin"));
        Path expected = Files.createFile(localBin.resolve("ffmpeg.exe"));
        Path pathDir = Files.createDirectory(tmp.resolve("pathdir"));
        Files.createFile(pathDir.resolve("ffmpeg.exe"));

        TvBinaryResolver.Resolution resolution = TvBinaryResolver.resolveFirst(
                null, localBin, pathDir.toString(), "ffmpeg", "TEST_ENV");

        assertEquals(expected.toAbsolutePath().normalize(), resolution.path());
        assertEquals(TvBinaryResolver.SOURCE_LOCAL_APPDATA, resolution.source());
    }

    @Test
    void pathEntriesAreSearchedInOrderExesFirst(@TempDir Path tmp) throws Exception {
        Path first = Files.createDirectory(tmp.resolve("p1"));
        Path second = Files.createDirectory(tmp.resolve("p2"));
        Path expected = Files.createFile(second.resolve("yt-dlp.exe"));
        Files.createFile(second.resolve("yt-dlp"));

        TvBinaryResolver.Resolution resolution = TvBinaryResolver.resolveFirst(
                " ", null, first + File.pathSeparator + second, "yt-dlp", "TEST_ENV");

        assertEquals(expected.toAbsolutePath().normalize(), resolution.path());
        assertEquals(TvBinaryResolver.SOURCE_PATH, resolution.source());
    }

    @Test
    void missingToolingAndBadEnvResolveToNull(@TempDir Path tmp) throws Exception {
        Path emptyDir = Files.createDirectory(tmp.resolve("empty"));
        assertNull(TvBinaryResolver.resolveFirst(
                tmp.resolve("does-not-exist.exe").toString(), emptyDir, emptyDir.toString(), "yt-dlp", "TEST_ENV"));
        assertNull(TvBinaryResolver.resolveFirst(null, null, null, "ffmpeg", "TEST_ENV"));
        assertTrue(TvBinaryResolver.resolveFirst(null, null, "", "ffmpeg", "TEST_ENV") == null);
    }
}
