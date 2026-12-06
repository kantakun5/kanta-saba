package dev.fugu.jukebox.ingest;

import dev.fugu.jukebox.core.security.UrlSafety;
import dev.fugu.jukebox.store.QuotaManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class QuotaAndIngestPolicyTest {
    private static final UrlSafety.DnsResolver FAKE_PUBLIC_DNS = host ->
            new InetAddress[]{InetAddress.getByAddress(host, new byte[]{(byte) 93, (byte) 184, (byte) 216, 34})};

    @Test
    void quotaAtomicReserveCommitReleaseAndCountedStream(@TempDir Path tempDir) throws Exception {
        QuotaManager qm = new QuotaManager(1000L, 1500L, 2000L);
        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();

        assertFalse(qm.tryReserve(u1, "too_big", 1001L).granted());
        assertTrue(qm.tryReserve(u1, "j1", 800L).granted());
        assertEquals(800L, qm.userUsedBytes(u1));
        assertEquals(800L, qm.totalUsedBytes());

        // Second job for u1 would push 800 + 800 = 1600 > 1500 maxUserBytes
        QuotaManager.Reservation userDenied = qm.tryReserve(u1, "j2", 800L);
        assertFalse(userDenied.granted());
        assertEquals("user_quota_exceeded", userDenied.rejectReason());

        // Another user u2 can reserve 900 (total 1700 <= 2000), then a third 500 hits global cap
        assertTrue(qm.tryReserve(u2, "j3", 900L).granted());
        QuotaManager.Reservation globalDenied = qm.tryReserve(u2, "j4", 500L);
        assertFalse(globalDenied.granted());
        assertEquals("global_quota_exceeded", globalDenied.rejectReason());

        // Commit j1 with actual 300 bytes -> frees 500 reserved
        qm.commitReservation("j1", 300L);
        assertEquals(300L, qm.userUsedBytes(u1));
        qm.releaseReservation("j3");
        assertEquals(0L, qm.userUsedBytes(u2));
        assertEquals(300L, qm.totalUsedBytes());

        // Counted stream throws QuotaExceededException when limit breached
        try (OutputStream out = qm.wrapCountedStream(new ByteArrayOutputStream(), 16L)) {
            out.write(new byte[16]);
            assertThrows(QuotaManager.QuotaExceededException.class, () -> out.write(1));
        }

        // Stale temp sweeper removes leftover directories safely
        Path stale = tempDir.resolve("job_stale");
        Files.createDirectories(stale);
        Files.writeString(stale.resolve("part.bin"), "abc");
        assertEquals(1, QuotaManager.sweepStaleTempDirs(tempDir));
        assertFalse(Files.exists(stale));
    }

    @Test
    void ingestPolicyEnforcesHostsRateLimitPlaylistCapFfmpegWhitelistAndRedaction(@TempDir Path tempDir) {
        List<String> allowedHosts = List.of("youtube.com", "youtu.be", "soundcloud.com");
        IngestPolicy policy = new IngestPolicy(1800, 50, 3, allowedHosts, FAKE_PUBLIC_DNS);

        // Allowed vs blocked hosts & schemes
        assertTrue(policy.validateEntryUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ").allowed());
        assertFalse(policy.validateEntryUrl("https://evil.example.com/track.mp3").allowed());
        assertFalse(policy.validateEntryUrl("file:///etc/passwd").allowed());
        assertFalse(policy.validateEntryUrl("http://127.0.0.1/secret").allowed());
        assertFalse(policy.validateEntryUrl("--exec=calc.exe").allowed());

        // Duration cap
        assertTrue(policy.isDurationAllowed(1800.0));
        assertFalse(policy.isDurationAllowed(1801.0));
        assertFalse(policy.isDurationAllowed(Double.NaN));

        // Rate limit 3/min
        UUID u = UUID.randomUUID();
        assertTrue(policy.tryConsumeRateLimit(u, 10_000L));
        assertTrue(policy.tryConsumeRateLimit(u, 20_000L));
        assertTrue(policy.tryConsumeRateLimit(u, 30_000L));
        assertFalse(policy.tryConsumeRateLimit(u, 40_000L));
        assertTrue(policy.tryConsumeRateLimit(u, 70_001L)); // window slid

        // Playlist 50-item cap & per-entry validation
        List<String> rawEntries = new ArrayList<>();
        rawEntries.add("file:///C:/Windows/win.ini"); // rejected
        for (int i = 0; i < 65; i++) {
            rawEntries.add("https://youtu.be/id" + i);
        }
        List<String> capped = policy.enforcePlaylistCap(rawEntries);
        assertEquals(49, capped.size()); // first 50 examined, 1 was file: -> 49 accepted, <= 50

        // yt-dlp args include --ignore-config --no-exec --no-cookies --proxy and -- before URL
        List<String> ytArgs = IngestPolicy.buildSingleMetadataArgs("yt-dlp", "http://127.0.0.1:9999", "https://youtu.be/abc");
        assertTrue(ytArgs.contains("--ignore-config"));
        assertTrue(ytArgs.contains("--no-exec"));
        assertTrue(ytArgs.contains("--no-cookies"));
        assertTrue(ytArgs.contains("--no-playlist"));
        assertEquals("--", ytArgs.get(ytArgs.size() - 2));

        // ffmpeg args MUST include -protocol_whitelist file,pipe and -nostdin
        List<String> ffArgs = IngestPolicy.buildFfmpegTranscodeArgs(
                "ffmpeg", tempDir.resolve("in.webm"), tempDir.resolve("out.ogg"), "opus", 192, false
        );
        int wlIdx = ffArgs.indexOf("-protocol_whitelist");
        assertTrue(wlIdx >= 0);
        assertEquals("file,pipe", ffArgs.get(wlIdx + 1));
        assertTrue(ffArgs.contains("-nostdin"));

        List<String> pcmArgs = IngestPolicy.buildFfmpegPcmVizArgs("ffmpeg", tempDir.resolve("out.ogg"));
        int pcmWlIdx = pcmArgs.indexOf("-protocol_whitelist");
        assertTrue(pcmWlIdx >= 0);
        assertEquals("file,pipe", pcmArgs.get(pcmWlIdx + 1));

        // Log redaction strips query parameters
        String redacted = IngestPolicy.redactUrlForLog("https://www.youtube.com/watch?v=abc&token=SECRET123");
        assertFalse(redacted.contains("SECRET123"));
        assertFalse(redacted.contains("token="));
        assertEquals("https://www.youtube.com/watch", redacted);

        // ProcessTreeRunner sanitized env contains only basic OS vars
        Map<String, String> env = ProcessTreeRunner.buildSanitizedEnvironment(tempDir);
        assertEquals(tempDir.toAbsolutePath().normalize().toString(), env.get("TEMP"));
        assertFalse(env.containsKey("FUGU_MEDIA_SECRET"));
    }
}
