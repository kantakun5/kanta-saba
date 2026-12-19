package dev.fugu.companion.fabric.update;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PatchDownloaderTest {
    private static final String URL = "https://www.knt5.com/downloads/FuguCompanion-0.1.7-S9.jar";
    private static final String REDIRECT_URL = "https://www.knt5.com/downloads/redirected.jar";

    @TempDir
    Path temp;

    private record FakeSpec(int status, String location, long contentLength, byte[] body) {
    }

    private static final class FakeFetcher implements PatchDownloader.Fetcher {
        final Map<String, FakeSpec> specs = new HashMap<>();
        final List<String> requested = new ArrayList<>();

        @Override
        public PatchDownloader.Response open(String url) {
            requested.add(url);
            FakeSpec spec = specs.get(url);
            if (spec == null) {
                return new PatchDownloader.Response(404, null, -1, new ByteArrayInputStream(new byte[0]));
            }
            byte[] body = spec.body() == null ? new byte[0] : spec.body();
            return new PatchDownloader.Response(
                    spec.status(), spec.location(), spec.contentLength(), new ByteArrayInputStream(body));
        }
    }

    private UpdateJob.Patch patchFor(byte[] content) {
        return new UpdateJob.Patch(0, null, "FuguCompanion-0.1.7-S9.jar", URL,
                UpdateTestSupport.sha256Hex(content), content.length);
    }

    private Path filesDir() {
        return temp.resolve("updates/files");
    }

    @Test
    void downloadsAndVerifiesSuccess() throws IOException {
        byte[] content = "fake companion jar content".getBytes(StandardCharsets.UTF_8);
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.specs.put(URL, new FakeSpec(200, null, content.length, content));
        PatchDownloader downloader = new PatchDownloader(fetcher);

        Path result = downloader.ensureDownloaded(patchFor(content), filesDir(), null);
        assertArrayEquals(content, Files.readAllBytes(result));
        assertFalse(Files.exists(filesDir().resolve("FuguCompanion-0.1.7-S9.jar.part")));
        assertEquals(List.of(URL), fetcher.requested);
    }

    @Test
    void reportsProgressForLargeFile() throws IOException {
        byte[] content = new byte[600_000];
        for (int i = 0; i < content.length; i++) {
            content[i] = (byte) ('a' + (i % 26));
        }
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.specs.put(URL, new FakeSpec(200, null, content.length, content));
        List<Long> progress = new ArrayList<>();
        new PatchDownloader(fetcher).ensureDownloaded(patchFor(content), filesDir(), progress::add);
        assertTrue(progress.size() >= 2, "progress reported multiple times: " + progress);
        assertEquals((long) content.length, progress.get(progress.size() - 1));
    }

    @Test
    void rejectsShaMismatchAndLeavesNoFile() throws IOException {
        byte[] content = "actual bytes".getBytes(StandardCharsets.UTF_8);
        byte[] expected = "expected bytes".getBytes(StandardCharsets.UTF_8);
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.specs.put(URL, new FakeSpec(200, null, content.length, content));
        UpdateJob.Patch patch = new UpdateJob.Patch(0, null, "FuguCompanion-0.1.7-S9.jar", URL,
                UpdateTestSupport.sha256Hex(expected), content.length);
        PatchDownloader downloader = new PatchDownloader(fetcher);
        assertThrows(IOException.class, () -> downloader.ensureDownloaded(patch, filesDir(), null));
        assertFalse(Files.exists(filesDir().resolve("FuguCompanion-0.1.7-S9.jar")));
        assertFalse(Files.exists(filesDir().resolve("FuguCompanion-0.1.7-S9.jar.part")));
    }

    @Test
    void rejectsSizeExceeded() throws IOException {
        byte[] content = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        FakeFetcher fetcher = new FakeFetcher();
        // contentLength unknown (-1) but body longer than declared size
        fetcher.specs.put(URL, new FakeSpec(200, null, -1, content));
        UpdateJob.Patch patch = new UpdateJob.Patch(0, null, "FuguCompanion-0.1.7-S9.jar", URL,
                UpdateTestSupport.sha256Hex(content), 4);
        assertThrows(IOException.class,
                () -> new PatchDownloader(fetcher).ensureDownloaded(patch, filesDir(), null));
        assertFalse(Files.exists(filesDir().resolve("FuguCompanion-0.1.7-S9.jar")));
    }

    @Test
    void rejectsContentLengthMismatch() throws IOException {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.specs.put(URL, new FakeSpec(200, null, 999, content));
        assertThrows(IOException.class,
                () -> new PatchDownloader(fetcher).ensureDownloaded(patchFor(content), filesDir(), null));
    }

    @Test
    void rejectsNon200Status() throws IOException {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.specs.put(URL, new FakeSpec(500, null, content.length, content));
        assertThrows(IOException.class,
                () -> new PatchDownloader(fetcher).ensureDownloaded(patchFor(content), filesDir(), null));
    }

    @Test
    void followsRedirectToAllowedHost() throws IOException {
        byte[] content = "redirected jar".getBytes(StandardCharsets.UTF_8);
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.specs.put(URL, new FakeSpec(302, REDIRECT_URL, -1, new byte[0]));
        fetcher.specs.put(REDIRECT_URL, new FakeSpec(200, null, content.length, content));
        Path result = new PatchDownloader(fetcher).ensureDownloaded(patchFor(content), filesDir(), null);
        assertArrayEquals(content, Files.readAllBytes(result));
        assertEquals(List.of(URL, REDIRECT_URL), fetcher.requested);
    }

    @Test
    void rejectsRedirectToDisallowedHostWithoutFetchingIt() throws IOException {
        byte[] content = "jar".getBytes(StandardCharsets.UTF_8);
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.specs.put(URL, new FakeSpec(302, "https://evil.example/x.jar", -1, new byte[0]));
        fetcher.specs.put("https://evil.example/x.jar", new FakeSpec(200, null, content.length, content));
        assertThrows(IOException.class,
                () -> new PatchDownloader(fetcher).ensureDownloaded(patchFor(content), filesDir(), null));
        assertEquals(List.of(URL), fetcher.requested);
    }

    @Test
    void rejectsTooManyRedirects() throws IOException {
        byte[] content = "jar".getBytes(StandardCharsets.UTF_8);
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.specs.put(URL, new FakeSpec(302, URL, -1, new byte[0]));
        assertThrows(IOException.class,
                () -> new PatchDownloader(fetcher).ensureDownloaded(patchFor(content), filesDir(), null));
        assertEquals(PatchDownloader.MAX_REDIRECTS + 1, fetcher.requested.size());
    }

    @Test
    void reusesExistingVerifiedFileWithoutFetching() throws IOException {
        byte[] content = "already downloaded".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(filesDir());
        Files.write(filesDir().resolve("FuguCompanion-0.1.7-S9.jar"), content);
        FakeFetcher fetcher = new FakeFetcher();
        Path result = new PatchDownloader(fetcher).ensureDownloaded(patchFor(content), filesDir(), null);
        assertArrayEquals(content, Files.readAllBytes(result));
        assertTrue(fetcher.requested.isEmpty());
    }

    @Test
    void replacesExistingInvalidFile() throws IOException {
        byte[] content = "fresh jar".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(filesDir());
        Files.write(filesDir().resolve("FuguCompanion-0.1.7-S9.jar"),
                "stale".getBytes(StandardCharsets.UTF_8));
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.specs.put(URL, new FakeSpec(200, null, content.length, content));
        Path result = new PatchDownloader(fetcher).ensureDownloaded(patchFor(content), filesDir(), null);
        assertArrayEquals(content, Files.readAllBytes(result));
    }
}
