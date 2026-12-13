package dev.fugu.jukebox.service;

import dev.fugu.api.map.JukeboxMapSnapshotSpi.JukeboxMediaKind;
import dev.fugu.api.map.JukeboxMapSnapshotSpi.JukeboxMode;
import dev.fugu.api.map.JukeboxMapSnapshotSpi.JukeboxReadTokenResult;
import dev.fugu.api.map.JukeboxMapSnapshotSpi.JukeboxSessionSnapshot;
import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.security.JukeboxToken;
import dev.fugu.jukebox.core.viz.VizFile;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.LibraryStore;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

final class JukeboxMapSnapshotServiceTest {
    private static final String TEST_SECRET = "test-secret-0123456789abcdef";
    private static final String TEST_DEPLOYMENT = "deploy-test-map";

    private static JukeboxConfig testConfig(Path tempDir, String secret, String deploymentId) {
        return new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe",
                "opus", 192, false,
                1800, 50, 2, 16, 3,
                180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                secret, false, true, false,
                deploymentId, tempDir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, false
        );
    }

    private static PlaybackManager createPlaybackManager(Path tempDir, JukeboxConfig cfg, LibraryStore store) {
        JukeboxRegistry reg = new JukeboxRegistry(tempDir.resolve("data").resolve("reg.ndjson"));
        Plugin plugin = (Plugin) Proxy.newProxyInstance(
                JukeboxMapSnapshotServiceTest.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (p, m, a) -> ("getName".equals(m.getName()) || "namespace".equals(m.getName())) ? "fugujukebox" : null
        );
        return new PlaybackManager(
                cfg, store, reg, new VanillaDiscCoordinator(), new ListeningRosterService(),
                new WorldHologramService(plugin, false), new MobHeadbangService(cfg, store), null
        );
    }

    private static World stubWorld(String name) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[]{World.class},
                (p, m, a) -> "getName".equals(m.getName()) ? name : null
        );
    }

    private static VizFile sampleViz(int baseEnergy) {
        byte[] energies = new byte[3 * VizFile.BAND_COUNT];
        for (int f = 0; f < 3; f++) {
            int base = baseEnergy + f * 10;
            for (int b = 0; b < VizFile.BAND_COUNT; b++) {
                energies[f * VizFile.BAND_COUNT + b] = (byte) (base + b);
            }
        }
        return new VizFile(120.0f, 50, VizFile.BAND_COUNT, 3, new int[]{0, 500}, energies);
    }

    @Test
    void snapshotsPlacedBackpackVanillaDiscWithRawBukkitWorldNamesClampingAndFailClosedSkips(@TempDir Path tempDir) throws Exception {
        JukeboxConfig cfg = testConfig(tempDir, TEST_SECRET, TEST_DEPLOYMENT);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        PlaybackManager pm = createPlaybackManager(tempDir, cfg, store);

        assertEquals("", PlaybackManager.bukkitWorldNameString(null));
        assertEquals("world_nether", PlaybackManager.bukkitWorldNameString(stubWorld("world_nether")));

        String audioHash = "a".repeat(64);
        String coverHash = "b".repeat(64);
        String missingVizHash = "c".repeat(64);
        VizFile viz = sampleViz(10);
        Files.write(store.vizFilePath(audioHash), viz.toBytes());

        UUID overworldId = UUID.randomUUID();
        UUID owner1 = UUID.randomUUID();
        UUID owner2 = UUID.randomUUID();
        UUID owner3 = UUID.randomUUID();
        UUID owner4 = UUID.randomUUID();
        UUID owner5 = UUID.randomUUID();

        long baseNowMs = 1_700_000_000_000L;
        TrackMeta track1 = new TrackMeta(
                "trk_1", audioHash, coverHash, "Blue Bird", "Fugu Band", 185_000L, "yt:1", "opus", "itunes", 1000L
        );
        // Started 120ms ago -> frame 2 (120 / 50 = 2)
        PlaybackSession placed = new PlaybackSession(
                "ses_placed", UUID.randomUUID(), owner1, "Alice", PlaybackSession.Mode.PLACED,
                overworldId, "minecraft:overworld", "world", 10.5, 64.5, -20.5, 48.0,
                track1, "", List.of(track1), 0, "", "", 1L, baseNowMs, 120L, false,
                DefaultEqProfiles.FLAT, 1L
        );

        TrackMeta track2 = new TrackMeta(
                "trk_2", missingVizHash, "", "Silent Night", "Choir", 90_000L, "yt:2", "opus", "", 1000L
        );
        PlaybackSession backpackPaused = new PlaybackSession(
                "ses_backpack", UUID.randomUUID(), owner2, "Bob", PlaybackSession.Mode.BACKPACK,
                overworldId, "minecraft:the_nether", "world_nether", 1.0, 70.0, 2.0, 32.0,
                track2, "", List.of(track2), 0, "", "", 1L, baseNowMs, 4_500L, true,
                DefaultEqProfiles.FLAT, 1L
        );

        PlaybackSession vanillaDisc = new PlaybackSession(
                "disc_1", UUID.randomUUID(), owner3, "Charlie", PlaybackSession.Mode.VANILLA_DISC,
                overworldId, "minecraft:overworld", "world_restricted", 5.5, 65.5, 5.5, 48.0,
                null, "", List.of(), 0, "minecraft:music_disc.pigstep", "Pigstep", 2L, baseNowMs, 2_000L, false,
                DefaultEqProfiles.FLAT, 1L
        );

        // Empty bukkitWorldName + positionMs past track duration
        PlaybackSession clampedAndBlankWorld = new PlaybackSession(
                "ses_clamped", UUID.randomUUID(), owner4, "Dave", PlaybackSession.Mode.PLACED,
                overworldId, "minecraft:overworld", "", 0.5, 64.5, 0.5, 48.0,
                track2, "", List.of(track2), 0, "", "", 1L, baseNowMs, 250_000L, false,
                DefaultEqProfiles.FLAT, 1L
        );

        // Malformed non-VANILLA_DISC session with track == null must be skipped fail-closed
        PlaybackSession malformedNullTrack = new PlaybackSession(
                "ses_malformed", UUID.randomUUID(), owner5, "Eve", PlaybackSession.Mode.PLACED,
                overworldId, "minecraft:overworld", "world", 2.5, 64.5, 2.5, 48.0,
                null, "", List.of(), 0, "", "", 1L, baseNowMs, 0L, false,
                DefaultEqProfiles.FLAT, 1L
        );

        pm.putSessionForTesting(placed);
        pm.putSessionForTesting(backpackPaused);
        pm.putSessionForTesting(vanillaDisc);
        pm.putSessionForTesting(clampedAndBlankWorld);
        pm.putSessionForTesting(malformedNullTrack);

        AtomicLong clock = new AtomicLong(baseNowMs);
        JukeboxMapSnapshotService service = new JukeboxMapSnapshotService(pm, store, () -> cfg, clock::get);
        List<JukeboxSessionSnapshot> snapshots = service.snapshotActiveSessions();
        assertEquals(4, snapshots.size());

        Map<String, JukeboxSessionSnapshot> byId = snapshots.stream()
                .collect(Collectors.toMap(JukeboxSessionSnapshot::sessionId, Function.identity()));

        assertFalse(byId.containsKey("ses_malformed"));
        assertEquals("session_not_found", service.mintReadToken(owner5, "ses_malformed", JukeboxMediaKind.AUDIO, baseNowMs).denialReason());

        JukeboxSessionSnapshot placedSnap = byId.get("ses_placed");
        assertEquals(JukeboxMode.PLACED, placedSnap.mode());
        assertEquals(owner1, placedSnap.ownerUuid());
        assertEquals("Alice", placedSnap.ownerName());
        assertEquals("world", placedSnap.worldName());
        assertEquals(10.5, placedSnap.x(), 0.0001);
        assertEquals(64.5, placedSnap.y(), 0.0001);
        assertEquals(-20.5, placedSnap.z(), 0.0001);
        assertEquals(48.0, placedSnap.maxRange(), 0.0001);
        assertEquals("Blue Bird", placedSnap.trackTitle());
        assertEquals("Fugu Band", placedSnap.artist());
        assertEquals(audioHash, placedSnap.audioHash());
        assertEquals(coverHash, placedSnap.coverHash());
        assertEquals(120L, placedSnap.positionMs());
        assertEquals(185_000L, placedSnap.durationMs());
        assertFalse(placedSnap.paused());
        assertArrayEquals(ListeningRosterService.downsample16To8(viz.frameBytes(2)), placedSnap.vizSample8());

        JukeboxSessionSnapshot backpackSnap = byId.get("ses_backpack");
        assertEquals(JukeboxMode.BACKPACK, backpackSnap.mode());
        assertEquals("world_nether", backpackSnap.worldName());
        assertEquals(4_500L, backpackSnap.positionMs());
        assertEquals(90_000L, backpackSnap.durationMs());
        assertTrue(backpackSnap.paused());
        assertEquals(0, backpackSnap.vizSample8().length);

        JukeboxSessionSnapshot discSnap = byId.get("disc_1");
        assertEquals(JukeboxMode.VANILLA_DISC, discSnap.mode());
        assertEquals("world_restricted", discSnap.worldName());
        assertEquals("Pigstep", discSnap.trackTitle());
        assertEquals("", discSnap.artist());
        assertEquals("", discSnap.audioHash());
        assertEquals("", discSnap.coverHash());
        assertEquals(2_000L, discSnap.positionMs());
        assertEquals(0L, discSnap.durationMs());
        assertFalse(discSnap.paused());
        assertEquals(0, discSnap.vizSample8().length);

        JukeboxSessionSnapshot clampedSnap = byId.get("ses_clamped");
        assertEquals("", clampedSnap.worldName());
        assertEquals(90_000L, clampedSnap.positionMs());
        assertEquals(90_000L, clampedSnap.durationMs());
    }

    @Test
    void corruptAndMissingVizFallbackSafelyAndRespectNegativeCacheTtl(@TempDir Path tempDir) throws Exception {
        JukeboxConfig cfg = testConfig(tempDir, TEST_SECRET, TEST_DEPLOYMENT);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        PlaybackManager pm = createPlaybackManager(tempDir, cfg, store);

        String badMagicHash = "e".repeat(64);
        String badCrcHash = "f".repeat(64);
        Files.write(store.vizFilePath(badMagicHash), "BAD!corrupt".getBytes(StandardCharsets.UTF_8));
        byte[] badCrcBytes = sampleViz(20).toBytes();
        badCrcBytes[badCrcBytes.length - 1] ^= (byte) 0xFF;
        Files.write(store.vizFilePath(badCrcHash), badCrcBytes);

        long baseNowMs = 1_700_000_000_000L;
        AtomicLong clock = new AtomicLong(baseNowMs);
        UUID worldId = UUID.randomUUID();
        TrackMeta badMagicTrack = new TrackMeta(
                "trk_bm", badMagicHash, "", "Bad Magic", "Artist", 60_000L, "yt:bm", "opus", "", 1000L
        );
        TrackMeta badCrcTrack = new TrackMeta(
                "trk_bc", badCrcHash, "", "Bad CRC", "Artist", 60_000L, "yt:bc", "opus", "", 1000L
        );
        pm.putSessionForTesting(new PlaybackSession(
                "ses_bm", UUID.randomUUID(), UUID.randomUUID(), "Alice", PlaybackSession.Mode.PLACED,
                worldId, "minecraft:overworld", "world", 0.5, 64.5, 0.5, 48.0,
                badMagicTrack, "", List.of(badMagicTrack), 0, "", "", 1L, baseNowMs, 100L, false,
                DefaultEqProfiles.FLAT, 1L
        ));
        pm.putSessionForTesting(new PlaybackSession(
                "ses_bc", UUID.randomUUID(), UUID.randomUUID(), "Bob", PlaybackSession.Mode.PLACED,
                worldId, "minecraft:overworld", "world", 2.5, 64.5, 2.5, 48.0,
                badCrcTrack, "", List.of(badCrcTrack), 0, "", "", 1L, baseNowMs, 100L, false,
                DefaultEqProfiles.FLAT, 1L
        ));

        JukeboxMapSnapshotService service = new JukeboxMapSnapshotService(pm, store, () -> cfg, clock::get);
        Map<String, JukeboxSessionSnapshot> first = service.snapshotActiveSessions().stream()
                .collect(Collectors.toMap(JukeboxSessionSnapshot::sessionId, Function.identity()));
        assertEquals(0, first.get("ses_bm").vizSample8().length);
        assertEquals(0, first.get("ses_bc").vizSample8().length);

        // Replace with valid .viz on disk while negative cache TTL (10s) is still active
        VizFile repaired = sampleViz(30);
        Files.write(store.vizFilePath(badCrcHash), repaired.toBytes());
        clock.set(baseNowMs + 5_000L);
        Map<String, JukeboxSessionSnapshot> cachedNegative = service.snapshotActiveSessions().stream()
                .collect(Collectors.toMap(JukeboxSessionSnapshot::sessionId, Function.identity()));
        assertEquals(0, cachedNegative.get("ses_bc").vizSample8().length);

        // Once TTL expires (>= 10s), service reloads repaired .viz from LibraryStore
        clock.set(baseNowMs + 10_000L);
        Map<String, JukeboxSessionSnapshot> reloaded = service.snapshotActiveSessions().stream()
                .collect(Collectors.toMap(JukeboxSessionSnapshot::sessionId, Function.identity()));
        assertEquals(8, reloaded.get("ses_bc").vizSample8().length);
    }

    @Test
    void mintsAndVerifiesShortLivedTokensAndEnforcesDenials(@TempDir Path tempDir) throws Exception {
        JukeboxConfig cfg = testConfig(tempDir, TEST_SECRET, TEST_DEPLOYMENT);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        PlaybackManager pm = createPlaybackManager(tempDir, cfg, store);

        UUID owner = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        UUID worldId = UUID.randomUUID();
        long nowMs = 1_700_000_000_500L;
        long expectedExpSec = (nowMs / 1000L) + 90L;

        String audioHash = "1".repeat(64);
        String coverHash = "2".repeat(64);
        TrackMeta fullTrack = new TrackMeta(
                "trk_full", audioHash, coverHash, "Full Track", "Artist", 120_000L, "yt:1", "opus", "", 1000L
        );
        PlaybackSession fullSession = new PlaybackSession(
                "ses_full", UUID.randomUUID(), owner, "Owner", PlaybackSession.Mode.PLACED,
                worldId, "minecraft:overworld", "world", 0.5, 64.5, 0.5, 48.0,
                fullTrack, "", List.of(fullTrack), 0, "", "", 1L, nowMs, 0L, false,
                DefaultEqProfiles.FLAT, 1L
        );
        TrackMeta backpackTrack = new TrackMeta(
                "trk_nocover", audioHash, coverHash, "Backpack Track", "Artist", 120_000L, "yt:2", "opus", "", 1000L
        );
        PlaybackSession backpackSession = new PlaybackSession(
                "ses_backpack", UUID.randomUUID(), owner, "Owner", PlaybackSession.Mode.BACKPACK,
                worldId, "minecraft:overworld", "world", 0.5, 64.5, 0.5, 48.0,
                backpackTrack, "", List.of(backpackTrack), 0, "", "", 1L, nowMs, 0L, false,
                DefaultEqProfiles.FLAT, 1L
        );
        TrackMeta badHexTrack = new TrackMeta(
                "trk_badhex", "A".repeat(64), "", "Bad Hex", "Artist", 120_000L, "yt:3", "opus", "", 1000L
        );
        PlaybackSession badHexSession = new PlaybackSession(
                "ses_badhex", UUID.randomUUID(), owner, "Owner", PlaybackSession.Mode.PLACED,
                worldId, "minecraft:overworld", "world", 0.5, 64.5, 0.5, 48.0,
                badHexTrack, "", List.of(badHexTrack), 0, "", "", 1L, nowMs, 0L, false,
                DefaultEqProfiles.FLAT, 1L
        );
        PlaybackSession discSession = new PlaybackSession(
                "ses_disc", UUID.randomUUID(), owner, "Owner", PlaybackSession.Mode.VANILLA_DISC,
                worldId, "minecraft:overworld", "world", 0.5, 64.5, 0.5, 48.0,
                null, "", List.of(), 0, "minecraft:music_disc.cat", "", 1L, nowMs, 0L, false,
                DefaultEqProfiles.FLAT, 1L
        );

        pm.putSessionForTesting(fullSession);
        pm.putSessionForTesting(backpackSession);
        pm.putSessionForTesting(badHexSession);
        pm.putSessionForTesting(discSession);

        JukeboxMapSnapshotService service = new JukeboxMapSnapshotService(pm, store, () -> cfg, () -> nowMs);

        // 1. AUDIO & COVER tokens succeed with 90s TTL and reject mismatched hash/kind
        JukeboxReadTokenResult audioRes = service.mintReadToken(viewer, "ses_full", JukeboxMediaKind.AUDIO, nowMs);
        assertTrue(audioRes.allowed());
        assertEquals("", audioRes.denialReason());
        assertEquals(audioHash, audioRes.targetHash());
        assertEquals(expectedExpSec * 1000L, audioRes.expiresAtMs());
        var audioVerified = JukeboxToken.verifyForSubject(
                TEST_SECRET, audioRes.bearerToken(), viewer.toString(), TEST_DEPLOYMENT,
                audioHash, JukeboxToken.KIND_AUDIO, nowMs / 1000L
        );
        assertTrue(audioVerified.valid());
        assertEquals(expectedExpSec, audioVerified.claims().exp());
        assertFalse(JukeboxToken.verify(
                TEST_SECRET, audioRes.bearerToken(), TEST_DEPLOYMENT,
                audioHash, JukeboxToken.KIND_AUDIO, expectedExpSec + 1L
        ).valid());
        assertFalse(JukeboxToken.verifyForSubject(
                TEST_SECRET, audioRes.bearerToken(), viewer.toString(), TEST_DEPLOYMENT,
                coverHash, JukeboxToken.KIND_AUDIO, nowMs / 1000L
        ).valid());
        assertFalse(JukeboxToken.verifyForSubject(
                TEST_SECRET, audioRes.bearerToken(), viewer.toString(), TEST_DEPLOYMENT,
                audioHash, JukeboxToken.KIND_COVER, nowMs / 1000L
        ).valid());

        JukeboxReadTokenResult coverRes = service.mintReadToken(viewer, "ses_full", JukeboxMediaKind.COVER, nowMs);
        assertTrue(coverRes.allowed());
        assertEquals(coverHash, coverRes.targetHash());
        assertEquals(expectedExpSec * 1000L, coverRes.expiresAtMs());
        assertTrue(JukeboxToken.verifyForSubject(
                TEST_SECRET, coverRes.bearerToken(), viewer.toString(), TEST_DEPLOYMENT,
                coverHash, JukeboxToken.KIND_COVER, nowMs / 1000L
        ).valid());

        // 2. VANILLA_DISC rejected
        JukeboxReadTokenResult discRes = service.mintReadToken(viewer, "ses_disc", JukeboxMediaKind.AUDIO, nowMs);
        assertFalse(discRes.allowed());
        assertEquals("vanilla_disc_unsupported", discRes.denialReason());
        assertEquals("", discRes.bearerToken());

        // 3. allowSyncListen=false rejects non-owner for PLACED, BACKPACK, and COVER; allows owner
        PlayerJukeboxSettings disabledSync = store.getSettings(owner).withAllowSyncListen(false);
        store.updateSettings(owner, disabledSync);

        JukeboxReadTokenResult deniedOther = service.mintReadToken(viewer, "ses_full", JukeboxMediaKind.AUDIO, nowMs);
        assertFalse(deniedOther.allowed());
        assertEquals("sync_listen_disabled", deniedOther.denialReason());

        JukeboxReadTokenResult deniedCover = service.mintReadToken(viewer, "ses_full", JukeboxMediaKind.COVER, nowMs);
        assertFalse(deniedCover.allowed());
        assertEquals("sync_listen_disabled", deniedCover.denialReason());

        JukeboxReadTokenResult deniedBackpack = service.mintReadToken(viewer, "ses_backpack", JukeboxMediaKind.AUDIO, nowMs);
        assertFalse(deniedBackpack.allowed());
        assertEquals("sync_listen_disabled", deniedBackpack.denialReason());

        JukeboxReadTokenResult allowedOwner = service.mintReadToken(owner, "ses_full", JukeboxMediaKind.AUDIO, nowMs);
        assertTrue(allowedOwner.allowed());

        // Restore allowSyncListen=true
        store.updateSettings(owner, disabledSync.withAllowSyncListen(true));

        // 4. Empty coverHash & invalid hex hash rejected
        JukeboxReadTokenResult noCoverRes = service.mintReadToken(viewer, "ses_badhex", JukeboxMediaKind.COVER, nowMs);
        assertFalse(noCoverRes.allowed());
        assertEquals("media_hash_missing", noCoverRes.denialReason());

        JukeboxReadTokenResult invalidHexAudio = service.mintReadToken(viewer, "ses_badhex", JukeboxMediaKind.AUDIO, nowMs);
        assertFalse(invalidHexAudio.allowed());
        assertEquals("media_hash_missing", invalidHexAudio.denialReason());

        // 5. Missing session & blank input rejected
        assertEquals("session_not_found", service.mintReadToken(viewer, "missing", JukeboxMediaKind.AUDIO, nowMs).denialReason());
        assertEquals("session_not_found", service.mintReadToken(viewer, "  ", JukeboxMediaKind.AUDIO, nowMs).denialReason());
        assertEquals("session_not_found", service.mintReadToken(null, "ses_full", JukeboxMediaKind.AUDIO, nowMs).denialReason());

        // 6. Unconfigured secret rejected
        JukeboxConfig blankSecretCfg = testConfig(tempDir, "", TEST_DEPLOYMENT);
        JukeboxMapSnapshotService unconfiguredService = new JukeboxMapSnapshotService(pm, store, blankSecretCfg);
        JukeboxReadTokenResult noSecretRes = unconfiguredService.mintReadToken(viewer, "ses_full", JukeboxMediaKind.AUDIO, nowMs);
        assertFalse(noSecretRes.allowed());
        assertEquals("secret_not_configured", noSecretRes.denialReason());
    }

    @Test
    void snapshotAndFindSessionByIdAreSafeUnderConcurrentMutationAndReplacement(@TempDir Path tempDir) throws Exception {
        JukeboxConfig cfg = testConfig(tempDir, TEST_SECRET, TEST_DEPLOYMENT);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        PlaybackManager pm = createPlaybackManager(tempDir, cfg, store);
        JukeboxMapSnapshotService service = new JukeboxMapSnapshotService(pm, store, cfg);

        UUID worldId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        TrackMeta track = new TrackMeta(
                "trk_conc", "d".repeat(64), "", "Concurrent", "Artist", 60_000L, "yt:c", "opus", "", 1000L
        );
        long nowMs = 1_700_000_000_000L;

        // Replacement under same instanceId must evict stale sessionId mapping
        UUID sharedInst = UUID.randomUUID();
        pm.putSessionForTesting(new PlaybackSession(
                "ses_old", sharedInst, ownerId, "Owner", PlaybackSession.Mode.PLACED,
                worldId, "minecraft:overworld", "world", 0.5, 64.5, 0.5, 48.0,
                track, "", List.of(track), 0, "", "", 1L, nowMs, 0L, false,
                DefaultEqProfiles.FLAT, 1L
        ));
        pm.putSessionForTesting(new PlaybackSession(
                "ses_new", sharedInst, ownerId, "Owner", PlaybackSession.Mode.PLACED,
                worldId, "minecraft:overworld", "world", 0.5, 64.5, 0.5, 48.0,
                track, "", List.of(track), 0, "", "", 1L, nowMs, 0L, false,
                DefaultEqProfiles.FLAT, 1L
        ));
        assertTrue(pm.findSessionById("ses_old").isEmpty());
        assertEquals("ses_new", pm.findSessionById("ses_new").orElseThrow().sessionId());
        pm.stopSession(sharedInst);

        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread writer = new Thread(() -> {
            try {
                for (int i = 0; i < 200; i++) {
                    UUID instId = UUID.randomUUID();
                    PlaybackSession s = new PlaybackSession(
                            "ses_c_" + i, instId, ownerId, "Owner", PlaybackSession.Mode.PLACED,
                            worldId, "minecraft:overworld", "world", 0.5, 64.5, 0.5, 48.0,
                            track, "", List.of(track), 0, "", "", 1L, nowMs, 0L, false,
                            DefaultEqProfiles.FLAT, 1L
                    );
                    pm.putSessionForTesting(s);
                    if (i % 3 == 0) {
                        pm.stopSession(instId);
                    }
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        });
        Thread reader = new Thread(() -> {
            try {
                for (int i = 0; i < 200; i++) {
                    service.snapshotActiveSessions();
                    pm.findSessionById("ses_c_" + i);
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        });
        writer.start();
        reader.start();
        writer.join(5000L);
        reader.join(5000L);
        assertNull(failure.get());
    }

    @Test
    void sessionSnapshotsHaveNoTearingUnderConcurrentStateMutations(@TempDir Path tempDir) throws Exception {
        JukeboxConfig cfg = testConfig(tempDir, TEST_SECRET, TEST_DEPLOYMENT);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        PlaybackManager pm = createPlaybackManager(tempDir, cfg, store);

        UUID overworldId = UUID.randomUUID();
        UUID netherId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        long nowMs = 1_700_000_000_000L;
        TrackMeta trackA = new TrackMeta(
                "trk_a", "1".repeat(64), "2".repeat(64), "TitleA", "ArtistA", 120_000L, "yt:a", "opus", "", 1000L
        );
        TrackMeta trackB = new TrackMeta(
                "trk_b", "3".repeat(64), "4".repeat(64), "TitleB", "ArtistB", 150_000L, "yt:b", "opus", "", 1000L
        );
        PlaybackSession session = new PlaybackSession(
                "ses_tear", UUID.randomUUID(), ownerId, "Owner", PlaybackSession.Mode.PLACED,
                overworldId, "minecraft:overworld", "world", 10.5, 64.5, -20.5, 48.0,
                trackA, "", List.of(trackA, trackB), 0, "", "", 1L, nowMs, 0L, false,
                DefaultEqProfiles.FLAT, 1L
        );
        pm.putSessionForTesting(session);
        JukeboxMapSnapshotService service = new JukeboxMapSnapshotService(pm, store, () -> cfg, () -> nowMs);

        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread writer = new Thread(() -> {
            try {
                for (int i = 0; i < 2000; i++) {
                    if ((i & 1) == 0) {
                        session.transitionModeAndLocation(
                                PlaybackSession.Mode.BACKPACK,
                                netherId, "minecraft:the_nether", "world_nether",
                                50.5, 70.5, 80.5
                        );
                        session.updateLocation(netherId, "minecraft:the_nether", "world_nether", 50.5, 70.5, 80.5);
                        session.switchTrack(trackB, 1, nowMs);
                        session.setPaused(true, nowMs);
                    } else {
                        session.transitionModeAndLocation(
                                PlaybackSession.Mode.PLACED,
                                overworldId, "minecraft:overworld", "world",
                                10.5, 64.5, -20.5
                        );
                        session.updateLocation(overworldId, "minecraft:overworld", "world", 10.5, 64.5, -20.5);
                        session.switchTrack(trackA, 0, nowMs);
                        session.setPaused(false, nowMs);
                    }
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        });
        Thread reader = new Thread(() -> {
            try {
                for (int i = 0; i < 2000; i++) {
                    List<JukeboxSessionSnapshot> snaps = service.snapshotActiveSessions();
                    assertEquals(1, snaps.size());
                    JukeboxSessionSnapshot s = snaps.get(0);
                    if (s.mode() == JukeboxMode.PLACED) {
                        assertEquals("world", s.worldName());
                        assertEquals(10.5, s.x());
                        assertEquals(64.5, s.y());
                        assertEquals(-20.5, s.z());
                    } else {
                        assertEquals(JukeboxMode.BACKPACK, s.mode());
                        assertEquals("world_nether", s.worldName());
                        assertEquals(50.5, s.x());
                        assertEquals(70.5, s.y());
                        assertEquals(80.5, s.z());
                    }
                    if ("TitleA".equals(s.trackTitle())) {
                        assertEquals("ArtistA", s.artist());
                        assertEquals(trackA.audioHash(), s.audioHash());
                        assertEquals(trackA.coverHash(), s.coverHash());
                        assertEquals(120_000L, s.durationMs());
                    } else {
                        assertEquals("TitleB", s.trackTitle());
                        assertEquals("ArtistB", s.artist());
                        assertEquals(trackB.audioHash(), s.audioHash());
                        assertEquals(trackB.coverHash(), s.coverHash());
                        assertEquals(150_000L, s.durationMs());
                    }
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        });
        writer.start();
        reader.start();
        writer.join(10_000L);
        reader.join(10_000L);
        assertNull(failure.get());
    }
}
