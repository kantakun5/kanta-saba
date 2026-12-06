package dev.fugu.jukebox.ingest;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.viz.VizFile;
import dev.fugu.jukebox.cover.CoverArtService;
import dev.fugu.jukebox.store.LibraryStore;
import dev.fugu.jukebox.store.QuotaManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import dev.fugu.jukebox.core.security.UrlSafety;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for JB-20 (process-tree kill + shutdown queued quota release),
 * JB-21 (aggregate playlist byte budget, counted stream, atomic publish rollback, commit fail-closed),
 * and JB-22 (unknown/zero/negative metadata & decoded duration gate, zero-floor remainingTimeout).
 */
class IngestAndQuotaHardeningTest {

    private static JukeboxConfig makeConfig(Path tempDir, long maxJobBytes, long maxUserBytes, long maxTotalBytes) {
        return new JukeboxConfig(
                "yt-dlp-nonexistent-test", "ffmpeg-nonexistent-test", "ffprobe-nonexistent-test",
                "opus", 192, false,
                300, 50, 1, 8, 20,
                180, 600, 300,
                maxJobBytes, maxUserBytes, maxTotalBytes, Set.of("youtube.com", "youtu.be"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                "test-secret-0123456789", false, true, false,
                "deploy-test", tempDir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, false
        );
    }

    @Test
    void commitReservationFailsClosedWhenActualExceedsReservationOrLimits_JB21() throws Exception {
        QuotaManager qm = new QuotaManager(1000L, 1200L, 1500L);
        UUID u1 = UUID.randomUUID();

        assertTrue(qm.tryReserve(u1, "job_over_res", 500L).granted());
        QuotaManager.QuotaExceededException ex = assertThrows(
                QuotaManager.QuotaExceededException.class,
                () -> qm.commitReservation("job_over_res", 501L)
        );
        assertEquals("commit_exceeds_reservation", ex.reason());
        // Reservation must be released with ZERO committed bytes (fail-closed rollback)
        assertEquals(0L, qm.activeReservationCount());
        assertEquals(0L, qm.userUsedBytes(u1));
        assertEquals(0L, qm.totalUsedBytes());

        // Aggregate playlist JobByteBudget caps combined entries through wrapCountedStream
        QuotaManager.JobByteBudget budget = qm.newJobBudget(1000L);
        budget.consume(350L); // entry 1 raw download
        try (OutputStream out = budget.wrapCountedStream(new ByteArrayOutputStream())) {
            out.write(new byte[300]); // entry 1 encoded + viz + cover
        }
        assertEquals(350L, budget.remainingBytes());
        // Entry 2 tries to write 400 bytes > 350 remaining -> MUST throw QuotaExceededException
        try (OutputStream out2 = budget.wrapCountedStream(new ByteArrayOutputStream())) {
            assertThrows(QuotaManager.QuotaExceededException.class, () -> out2.write(new byte[400]));
        }
        assertTrue(budget.consumedBytes() <= 1000L);
    }

    @Test
    void atomicPublishEnforcesRemainingQuotaAndRollsBackFilesOnFailure_JB21(@TempDir Path tempDir) throws Exception {
        JukeboxConfig cfg = makeConfig(tempDir, 2_000_000L, 10_000_000L, 20_000_000L);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        QuotaManager qm = new QuotaManager(cfg.maxJobBytes(), cfg.maxUserBytes(), cfg.maxTotalBytes());
        CoverArtService cover = new CoverArtService(store, null);

        try (YtDlpIngestService svc = new YtDlpIngestService(cfg, store, qm, cover, tempDir.resolve("tmp"), null, null, null)) {
            UUID user = UUID.randomUUID();
            Path stagedAudio = tempDir.resolve("staged.ogg");
            byte[] audioBytes = new byte[4096];
            Files.write(stagedAudio, audioBytes);
            String audioHash = "1".repeat(64);
            String coverHash = "2".repeat(64);
            byte[] vizBytes = new VizFile(120.0f, 50, VizFile.BAND_COUNT, 2, new int[]{500}, new byte[2 * VizFile.BAND_COUNT]).toBytes();
            byte[] coverBytes = new byte[512];

            // 0. Staged bytes + permanent publication together cannot exceed aggregate JobByteBudget (JB-21 Round 3)
            QuotaManager.JobByteBudget tightBudget = qm.newJobBudget(10_000L);
            tightBudget.consume(6_000L); // staged raw + encoded + viz + cover already consumed 6,000 bytes (4,000 remaining)
            assertThrows(QuotaManager.QuotaExceededException.class, () -> svc.publishStagedArtifacts(
                    user, tightBudget, audioHash, "opus", stagedAudio, audioBytes.length,
                    null, vizBytes, coverHash, "itunes-JP", coverBytes,
                    "Tight Budget Track", "Artist", 120_000L, "yt:tight"
            ));
            assertFalse(Files.exists(store.audioFilePath(audioHash, "opus")));
            assertFalse(Files.exists(store.vizFilePath(audioHash)));
            assertFalse(Files.exists(store.coverFilePath(coverHash)));
            assertEquals(4_000L, tightBudget.remainingBytes());

            // Sufficient aggregate JobByteBudget deducts every published permanent artifact atomically
            QuotaManager.JobByteBudget fitBudget = qm.newJobBudget(20_000L);
            fitBudget.consume(6_000L);
            String fitAudioHash = "3".repeat(64);
            String fitCoverHash = "4".repeat(64);
            UUID fitUser = UUID.randomUUID();
            YtDlpIngestService.PublishRecord fitPub = svc.publishStagedArtifacts(
                    fitUser, fitBudget, fitAudioHash, "opus", stagedAudio, audioBytes.length,
                    null, vizBytes, fitCoverHash, "itunes-JP", coverBytes,
                    "Fit Track", "Artist", 120_000L, "yt:fit"
            );
            assertEquals(14_000L - fitPub.newDiskBytes(), fitBudget.remainingBytes());

            // 1. Exceeding remaining reservation fails before leaving any permanent files behind
            assertThrows(QuotaManager.QuotaExceededException.class, () -> svc.publishStagedArtifacts(
                    user, 1024L, audioHash, "opus", stagedAudio, audioBytes.length,
                    null, vizBytes, coverHash, "itunes-JP", coverBytes,
                    "Big Track", "Artist", 120_000L, "yt:big"
            ));
            assertFalse(Files.exists(store.audioFilePath(audioHash, "opus")));
            assertFalse(Files.exists(store.vizFilePath(audioHash)));
            assertFalse(Files.exists(store.coverFilePath(coverHash)));
            assertTrue(store.listTracks(user).isEmpty());

            // 2. Valid publish succeeds atomically
            YtDlpIngestService.PublishRecord pub = svc.publishStagedArtifacts(
                    user, 100_000L, audioHash, "opus", stagedAudio, audioBytes.length,
                    null, vizBytes, coverHash, "itunes-JP", coverBytes,
                    "Good Track", "Artist", 120_000L, "yt:good"
            );
            assertEquals(audioBytes.length + vizBytes.length + coverBytes.length, pub.newDiskBytes());
            assertTrue(Files.isRegularFile(store.audioFilePath(audioHash, "opus")));
            assertTrue(Files.isRegularFile(store.vizFilePath(audioHash)));
            assertTrue(Files.isRegularFile(store.coverFilePath(coverHash)));
            assertEquals(1, store.listTracks(user).size());

            // 3. Rollback on LibraryStore failure (fill user library to MAX_TRACKS_PER_USER so addTrack throws)
            UUID fullUser = UUID.randomUUID();
            for (int i = 0; i < LibraryStore.MAX_TRACKS_PER_USER; i++) {
                store.addTrack(fullUser, new TrackMeta(
                        "trk_fill_" + i, "a".repeat(64), "", "T" + i, "A", 10_000L, "", "opus", "", 1000L
                ));
            }
            String rollbackHash = "9".repeat(64);
            String rollbackCover = "8".repeat(64);
            assertThrows(IllegalStateException.class, () -> svc.publishStagedArtifacts(
                    fullUser, 100_000L, rollbackHash, "opus", stagedAudio, audioBytes.length,
                    null, vizBytes, rollbackCover, "itunes-JP", coverBytes,
                    "Overflow Track", "Artist", 60_000L, "yt:over"
            ));
            // Every newly written permanent file MUST have been rolled back!
            assertFalse(Files.exists(store.audioFilePath(rollbackHash, "opus")));
            assertFalse(Files.exists(store.vizFilePath(rollbackHash)));
            assertFalse(Files.exists(store.coverFilePath(rollbackCover)));
            assertTrue(store.findMediaAsset(rollbackHash).isEmpty());
        }
    }

    @Test
    void unknownZeroNegativeDurationRejectedAndExpiredDeadlineThrowsImmediately_JB22(@TempDir Path tempDir) throws Exception {
        JukeboxConfig cfg = makeConfig(tempDir, 2_000_000L, 10_000_000L, 20_000_000L);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        QuotaManager qm = new QuotaManager(cfg.maxJobBytes(), cfg.maxUserBytes(), cfg.maxTotalBytes());
        CoverArtService cover = new CoverArtService(store, null);

        IngestPolicy policy = IngestPolicy.fromConfig(cfg);
        assertFalse(policy.isDurationAllowed(0.0));
        assertFalse(policy.isDurationAllowed(-10.0));
        assertFalse(policy.isDurationAllowed(Double.NaN));
        assertFalse(policy.isDurationAllowed(Double.POSITIVE_INFINITY));
        assertTrue(policy.isDurationAllowed(300.0));
        assertFalse(policy.isDurationAllowed(300.1));

        try (YtDlpIngestService svc = new YtDlpIngestService(cfg, store, qm, cover, tempDir.resolve("tmp"), null, null, null)) {
            // Pre-download metadata gate: unknown / zero / negative rejected unless bounded probe establishes 0 < d <= max
            assertFalse(svc.isMetadataDurationAccepted(0.0, null));
            assertFalse(svc.isMetadataDurationAccepted(-5.0, null));
            assertFalse(svc.isMetadataDurationAccepted(Double.NaN, null));
            assertFalse(svc.isMetadataDurationAccepted(0.0, 0.0));
            assertFalse(svc.isMetadataDurationAccepted(0.0, 301.0));
            assertTrue(svc.isMetadataDurationAccepted(0.0, 125.5));
            assertTrue(svc.isMetadataDurationAccepted(180.0, null));
            assertFalse(svc.isMetadataDurationAccepted(301.0, null));

            // Post-decode actual duration gate
            VizFile validViz = new VizFile(120.0f, 50, VizFile.BAND_COUNT, 20, new int[]{}, new byte[20 * VizFile.BAND_COUNT]);
            assertEquals(1000L, svc.validateDecodedDurationMs(validViz, null));

            // Decoded duration exceeding 300s maxDurationSeconds -> rejected (-1)
            VizFile tooLongViz = new VizFile(120.0f, 50, VizFile.BAND_COUNT, 6020, new int[]{}, new byte[6020 * VizFile.BAND_COUNT]);
            assertEquals(-1L, svc.validateDecodedDurationMs(tooLongViz, null));

            // Missing viz with no valid probe -> rejected (-1)
            assertEquals(-1L, svc.validateDecodedDurationMs(null, null));
            assertEquals(-1L, svc.validateDecodedDurationMs(null, 0.0));
            assertEquals(-1L, svc.validateDecodedDurationMs(null, 350.0));
            assertEquals(45_000L, svc.validateDecodedDurationMs(null, 45.0));

            // Expired deadline MUST throw immediately (no 5-second floor!)
            assertThrows(
                    YtDlpIngestService.IngestTimeoutException.class,
                    () -> YtDlpIngestService.remainingTimeout(System.currentTimeMillis() - 1L, 60L)
            );
            Duration shortRem = YtDlpIngestService.remainingTimeout(System.currentTimeMillis() + 500L, 60L);
            assertTrue(shortRem.toMillis() > 0L && shortRem.toMillis() <= 500L);
        }
    }

    @Test
    void shutdownReleasesQueuedReservationsAndProcessTreeRunnerTerminatesChildren_JB20(@TempDir Path tempDir) throws Exception {
        // 1. Shutdown releases ALL queued unstarted job reservations cleanly
        UrlSafety.DnsResolver fakePublicDns = host ->
                new InetAddress[]{InetAddress.getByAddress(host, new byte[]{(byte) 93, (byte) 184, (byte) 216, 34})};
        // Use powershell sleep-like slow command as ytDlpPath? No: yt-dlp gets --ignore-config args.
        // Point ytDlpPath to cmd/sleep wrapper script or java so worker 1 blocks while jobs 2 & 3 stay queued!
        boolean isWin = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path sleeper = tempDir.resolve(isWin ? "slow-ytdlp.cmd" : "slow-ytdlp.sh");
        if (isWin) {
            Files.writeString(sleeper, "@echo off\r\nping -n 30 127.0.0.1 >nul\r\n");
        } else {
            Files.writeString(sleeper, "#!/bin/sh\nsleep 30\n");
            sleeper.toFile().setExecutable(true);
        }
        JukeboxConfig cfg = new JukeboxConfig(
                sleeper.toString(), "ffmpeg-nonexistent", "ffprobe-nonexistent",
                "opus", 192, false,
                300, 50, 1, 8, 20,
                180, 600, 300,
                2_000_000L, 20_000_000L, 40_000_000L, Set.of("youtube.com", "youtu.be"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                "test-secret-0123456789", false, true, false,
                "deploy-test", tempDir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, false
        );
        IngestPolicy testPolicy = new IngestPolicy(300, 50, 20, Set.of("youtube.com", "youtu.be"), fakePublicDns);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        QuotaManager qm = new QuotaManager(cfg.maxJobBytes(), cfg.maxUserBytes(), cfg.maxTotalBytes());
        CoverArtService cover = new CoverArtService(store, null);

        YtDlpIngestService svc = new YtDlpIngestService(cfg, testPolicy, store, qm, cover, tempDir.resolve("tmp"), null, null, null);
        UUID user = UUID.randomUUID();
        assertTrue(svc.submit(user, "https://www.youtube.com/watch?v=job1", false).accepted());
        assertTrue(svc.submit(user, "https://www.youtube.com/watch?v=job2", false).accepted());
        assertTrue(svc.submit(user, "https://www.youtube.com/watch?v=job3", false).accepted());
        // At least the 2 queued jobs (and running job 1) hold reservations right now
        assertTrue(qm.activeReservationCount() >= 2);

        // Shutdown MUST release ALL unstarted queued reservations + running job cleanly
        svc.shutdown();
        assertEquals(0, qm.activeReservationCount());
        assertEquals(0L, qm.totalReservedBytes());
        assertEquals(0, svc.activeJobCount());
        assertFalse(svc.submit(user, "https://www.youtube.com/watch?v=job4", false).accepted());

        // 2. ProcessTreeRunner kills a real process tree (parent + child) cleanly on timeout
        List<String> treeCmd = isWin
                ? List.of("cmd.exe", "/c", "ping -n 30 127.0.0.1 >nul")
                : List.of("sh", "-c", "sleep 30 & wait");
        ProcessTreeRunner.CancellationToken token = new ProcessTreeRunner.CancellationToken();
        ProcessTreeRunner.ProcessResult timedOut = ProcessTreeRunner.run(treeCmd, tempDir, Duration.ofMillis(300), token, 4096);
        assertTrue(timedOut.timedOut());
        assertFalse(timedOut.success());

        // Zero/expired timeout returns timedOut immediately without spawning
        ProcessTreeRunner.ProcessResult expired = ProcessTreeRunner.run(treeCmd, tempDir, Duration.ZERO, token, 4096);
        assertTrue(expired.timedOut());
        assertFalse(expired.success());
    }
}
