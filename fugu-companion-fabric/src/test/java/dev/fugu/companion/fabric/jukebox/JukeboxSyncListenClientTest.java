package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.fabric.client.jukebox.JukeboxAudioEngine;
import dev.fugu.jukebox.core.dsp.StereoSpatializer;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.SyncDriftController;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.protocol.StrictJson;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JukeboxSyncListenClientTest {
    private static final String AUDIO_HASH = "5".repeat(64);
    private static final String COVER_HASH = "6".repeat(64);

    @Test
    void decodesSyncUpsertSyncStateSyncTargetsSyncClockAndAllowSyncListenSettings() {
        JukeboxClientState state = new JukeboxClientState();
        List<String> requestedCovers = new ArrayList<>();
        List<JukeboxProtocol.SyncState> seenSyncStates = new ArrayList<>();
        List<List<JukeboxProtocol.SyncTarget>> seenTargets = new ArrayList<>();
        List<JukeboxProtocol.SyncClock> seenClocks = new ArrayList<>();
        state.setCoverTokenRequester(requestedCovers::add);
        state.setEventListener(new JukeboxClientState.StateEventListener() {
            @Override
            public void onSyncState(JukeboxProtocol.SyncState syncState) {
                seenSyncStates.add(syncState);
            }

            @Override
            public void onSyncTargets(List<JukeboxProtocol.SyncTarget> syncTargets) {
                seenTargets.add(syncTargets);
            }

            @Override
            public void onSyncClock(JukeboxProtocol.SyncClock syncClock, long nowClientMs) {
                seenClocks.add(syncClock);
            }
        });

        // HELLO_ACK with allowSyncListen = false
        PlayerJukeboxSettings initialSettings = PlayerJukeboxSettings.defaults().withAllowSyncListen(false);
        Map<String, Object> helloAck = new LinkedHashMap<>();
        helloAck.put("epoch", 10L);
        helloAck.put("mediaBaseUrl", "https://media.example.com");
        helloAck.put("gatewayMode", "GATEWAY");
        helloAck.put("settings", JukeboxProtocol.settingsToMap(initialSettings));
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("HELLO_ACK", helloAck));
        assertFalse(state.settings().allowSyncListen());

        // Optimistic EQ/headbang must preserve allowSyncListen, and toggle updates it
        state.applyOptimisticHeadbang(false);
        assertFalse(state.settings().allowSyncListen());
        state.applyOptimisticAllowSyncListen(true);
        assertTrue(state.settings().allowSyncListen());

        // SETTINGS_SYNC with allowSyncListen = false updates state cleanly
        Map<String, Object> syncMap = new LinkedHashMap<>();
        syncMap.put("epoch", 10L);
        syncMap.put("ackSeq", 0L);
        syncMap.put("settings", JukeboxProtocol.settingsToMap(initialSettings));
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("SETTINGS_SYNC", syncMap));
        assertFalse(state.settings().allowSyncListen());

        // SESSION_UPSERT with syncListen fields
        TrackMeta track = new TrackMeta("t-sync", AUDIO_HASH, COVER_HASH, "Sync Track", "HostArtist", 210_000L, "yt:sync", "opus", "itunes", 1L);
        Map<String, Object> upsert = new LinkedHashMap<>();
        upsert.put("sessionId", "sess-sync-1");
        upsert.put("instanceId", "inst-sync-1");
        upsert.put("ownerUuid", "aaaa1111-1111-1111-1111-111111111111");
        upsert.put("ownerName", "fugubot2");
        upsert.put("mode", "PLACED");
        upsert.put("world", "minecraft:overworld");
        upsert.put("x", 100.5);
        upsert.put("y", 64.5);
        upsert.put("z", 100.5);
        upsert.put("maxRange", 48.0);
        upsert.put("track", JukeboxProtocol.trackMetaToMap(track));
        upsert.put("audioUrl", "/v1/jukebox/audio/" + AUDIO_HASH);
        upsert.put("coverUrl", "/v1/jukebox/cover/" + COVER_HASH);
        upsert.put("positionMs", 5_000L);
        upsert.put("serverNowMs", 1_000_000L);
        upsert.put("paused", false);
        upsert.put("syncListen", true);
        upsert.put("syncHostUuid", "aaaa1111-1111-1111-1111-111111111111");
        upsert.put("syncHostName", "fugubot2");
        upsert.put("syncSeq", 4L);
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("SESSION_UPSERT", upsert), 1_000_000L);

        JukeboxClientState.ClientJukeboxSession s = state.session("sess-sync-1");
        assertNotNull(s);
        assertTrue(s.syncListen());
        assertEquals("aaaa1111-1111-1111-1111-111111111111", s.syncHostUuid());
        assertEquals("fugubot2", s.syncHostName());
        assertEquals(4L, s.syncSeq());

        // SYNC_STATE
        JukeboxProtocol.SyncState syncState = new JukeboxProtocol.SyncState(
                true, "aaaa1111-1111-1111-1111-111111111111", "fugubot2", "sess-sync-1", JukeboxProtocol.SPATIAL_MODE_3D);
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope(JukeboxProtocol.OP_SYNC_STATE, JukeboxProtocol.syncStateToMap(syncState)));
        assertTrue(state.syncState().active());
        assertEquals("3D", state.syncState().spatialMode());
        assertEquals(1, seenSyncStates.size());

        // SYNC_TARGETS (zero tokens; schedules per-self cover token request once)
        String uncachedCover = "7".repeat(64);
        JukeboxProtocol.SyncTarget target = new JukeboxProtocol.SyncTarget(
                "aaaa1111-1111-1111-1111-111111111111", "fugubot2", "sess-sync-1",
                "aaaa1111-1111-1111-1111-111111111111", "fugubot2",
                "t-sync", "Sync Track", "HostArtist", uncachedCover,
                210_000L, 5_000L, 12.4, true, true, 1);
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope(
                JukeboxProtocol.OP_SYNC_TARGETS,
                Map.of("entries", List.of(JukeboxProtocol.syncTargetToMap(target)))));
        assertEquals(1, state.syncTargets().size());
        assertEquals("fugubot2", state.syncTargets().get(0).playerName());
        assertEquals(1, seenTargets.size());
        assertTrue(requestedCovers.contains(uncachedCover));

        // SYNC_CLOCK updates session clock & notifies listener
        JukeboxProtocol.SyncClock clock = new JukeboxProtocol.SyncClock("sess-sync-1", 1_005_000L, 10_000L, false, 5L);
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope(JukeboxProtocol.OP_SYNC_CLOCK, JukeboxProtocol.syncClockToMap(clock)), 1_005_000L);
        assertEquals(1, seenClocks.size());
        assertEquals(10_000L, state.session("sess-sync-1").positionMs());
        assertEquals(5L, state.session("sess-sync-1").syncSeq());
    }

    @Test
    void audioEngineResolves3dWithin48mAnd2dBeyondOrCrossWorldAndEnforcesDriftResyncCooldown(@TempDir Path dir) {
        JukeboxClientState state = new JukeboxClientState();
        ProgressiveRangeAudioSource source = new ProgressiveRangeAudioSource(new ClientAudioCache(dir, 1024 * 1024));
        JukeboxAudioEngine engine = new JukeboxAudioEngine(state, source);

        TrackMeta track = new TrackMeta("t-1", AUDIO_HASH, COVER_HASH, "Title", "Artist", 120_000L, "yt:1", "opus", "", 1L);
        JukeboxClientState.ClientJukeboxSession syncSession = new JukeboxClientState.ClientJukeboxSession(
                "sess-1", "inst-1", "host-uuid", "fugubot2", JukeboxClientState.SessionMode.PLACED,
                "minecraft:overworld", 100.0, 64.0, 100.0, 48.0, track, "", 0L,
                "/v1/jukebox/audio/" + AUDIO_HASH, "", 1000L, 1000L, 1000L, 0L, false, null, 0L,
                true, "host-uuid", "fugubot2", 1L);
        JukeboxClientState.ClientJukeboxSession nonSyncSession = new JukeboxClientState.ClientJukeboxSession(
                "sess-2", "inst-2", "host-uuid", "fugubot2", JukeboxClientState.SessionMode.PLACED,
                "minecraft:overworld", 100.0, 64.0, 100.0, 48.0, track, "", 0L,
                "/v1/jukebox/audio/" + AUDIO_HASH, "", 1000L, 1000L, 1000L, 0L, false, null, 0L,
                false, "", "", 0L);

        // 1. Non-sync session returns NONE
        assertEquals(JukeboxProtocol.SPATIAL_MODE_NONE, engine.resolveEffectiveSpatialMode(nonSyncSession));
        assertEquals(JukeboxProtocol.SPATIAL_MODE_NONE, engine.resolveEffectiveSpatialMode(null));

        // 2. Same world <= 48m returns 3D
        engine.updateListenerPose(new JukeboxAudioEngine.ListenerPose(
                "minecraft:overworld", 110.0, 64.0, 100.0, 0.0, 1.0, 1.0, "listener-uuid"));
        assertEquals(JukeboxProtocol.SPATIAL_MODE_3D, engine.resolveEffectiveSpatialMode(syncSession));

        // 3. Same world > 48m returns 2D
        engine.updateListenerPose(new JukeboxAudioEngine.ListenerPose(
                "minecraft:overworld", 165.0, 64.0, 100.0, 0.0, 1.0, 1.0, "listener-uuid"));
        assertEquals(JukeboxProtocol.SPATIAL_MODE_2D, engine.resolveEffectiveSpatialMode(syncSession));

        // 4. Different world returns 2D and StereoSpatializer produces full 2D direct stereo gain
        engine.updateListenerPose(new JukeboxAudioEngine.ListenerPose(
                "minecraft:the_nether", 0.0, 64.0, 0.0, 0.0, 1.0, 1.0, "listener-uuid"));
        assertEquals(JukeboxProtocol.SPATIAL_MODE_2D, engine.resolveEffectiveSpatialMode(syncSession));
        StereoSpatializer.StereoGains gains2d = StereoSpatializer.computeSyncAwareGains(
                100.0, 64.0, 100.0, 0.0, 64.0, 0.0, 0.0, true, false, 48.0);
        assertEquals(1.0f, gains2d.lToL(), 1e-6f);
        assertEquals(1.0f, gains2d.rToR(), 1e-6f);

        // 5. SyncDriftController integration: <=300ms does not seek, >300ms seeks, <1500ms cooldown suppresses, >=1500ms seeks
        SyncDriftController.DriftDecision small = engine.evaluateSyncDrift("sess-1", 10_000L, 5_000L, false, 5_250L, 10_000L);
        assertFalse(small.shouldSeek());

        SyncDriftController.DriftDecision large = engine.evaluateSyncDrift("sess-1", 11_000L, 6_000L, false, 6_450L, 11_000L);
        assertTrue(large.shouldSeek());
        assertEquals(6_000L, large.targetPositionMs());

        SyncDriftController.DriftDecision cooled = engine.evaluateSyncDrift("sess-1", 11_800L, 6_800L, false, 7_400L, 11_800L);
        assertFalse(cooled.shouldSeek(), "Cooldown < 1500ms must suppress resync stutter");

        SyncDriftController.DriftDecision afterCooldown = engine.evaluateSyncDrift("sess-1", 12_600L, 7_600L, false, 8_200L, 12_600L);
        assertTrue(afterCooldown.shouldSeek(), "After 1500ms cooldown, >300ms drift triggers resync seek");
    }

    @Test
    void explicitHostSeekWithIncreasedSyncSeqAndLargeJumpBypassesCooldown(@TempDir Path dir) {
        JukeboxClientState state = new JukeboxClientState();
        ProgressiveRangeAudioSource source = new ProgressiveRangeAudioSource(new ClientAudioCache(dir, 1024 * 1024));
        JukeboxAudioEngine engine = new JukeboxAudioEngine(state, source);

        // Initial seek at t=10_000ms establishes syncSeq=1 and starts 1500ms cooldown
        SyncDriftController.DriftDecision initial = engine.evaluateSyncDrift("sess-seek", 10_000L, 5_000L, false, 5_500L, 10_000L, 1L);
        assertTrue(initial.shouldSeek());

        // Same syncSeq with large jump inside cooldown must remain suppressed
        SyncDriftController.DriftDecision sameSeqLarge = engine.evaluateSyncDrift("sess-seek", 10_500L, 40_000L, false, 5_500L, 10_500L, 1L);
        assertFalse(sameSeqLarge.shouldSeek(), "Without syncSeq increase, cooldown still suppresses seek");

        // Increased syncSeq with small jump (<= 2500ms) inside cooldown must remain suppressed
        SyncDriftController.DriftDecision bumpedSeqSmall = engine.evaluateSyncDrift("sess-seek", 10_600L, 6_500L, false, 5_600L, 10_600L, 2L);
        assertFalse(bumpedSeqSmall.shouldSeek(), "Small jump <=2500ms respects cooldown even when syncSeq increments");

        // Increased syncSeq with large jump (> 2500ms) inside cooldown must bypass cooldown immediately
        SyncDriftController.DriftDecision explicitSeek = engine.evaluateSyncDrift("sess-seek", 10_800L, 45_000L, false, 5_800L, 10_800L, 3L);
        assertTrue(explicitSeek.shouldSeek(), "Explicit host SEEK (syncSeq++ and >2500ms jump) must bypass 1500ms cooldown");
        assertEquals(45_000L, explicitSeek.targetPositionMs());

        // Immediately after bypass seek, cooldown is reset around 10_800ms
        SyncDriftController.DriftDecision postBypassCooled = engine.evaluateSyncDrift("sess-seek", 11_200L, 45_400L, false, 46_000L, 11_200L, 3L);
        assertFalse(postBypassCooled.shouldSeek(), "Cooldown should apply after explicit seek bypass");
    }

    @Test
    @SuppressWarnings("unchecked")
    void jukeboxV2SeedScriptProducesStrictProtocolCompliantJson() throws Exception {
        Path repoRoot = Path.of("").toAbsolutePath().normalize();
        Path seedScript = null;
        for (Path cur = repoRoot; cur != null; cur = cur.getParent()) {
            Path candidate = cur.resolve("distribution/scripts/jukebox-v2-seed.mjs");
            if (Files.isRegularFile(candidate)) {
                seedScript = candidate;
                break;
            }
        }
        assertNotNull(seedScript, "Could not locate distribution/scripts/jukebox-v2-seed.mjs from " + repoRoot);

        Process proc = new ProcessBuilder("node", seedScript.toString(), "print-json")
                .redirectErrorStream(true)
                .start();
        String stdout = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = proc.waitFor();
        assertEquals(0, exit, "node print-json failed: " + stdout);

        Map<String, Object> root = StrictJson.parseObject(stdout);
        PlayerJukeboxSettings settings = JukeboxProtocol.settingsFromMap(StrictJson.requireObject(root, "settings"));
        assertEquals(0.8, settings.ownVolume(), 1e-6);
        assertEquals(0.65, settings.othersVolume(), 1e-6);
        assertEquals(1L, settings.volumeRevision());
        assertTrue(settings.mobHeadbangEnabled());
        assertTrue(settings.allowSyncListen());
        assertEquals("flat", settings.eq().activeProfileId());
        assertEquals(10, settings.eq().othersProfile().bands().size());

        Album album = JukeboxProtocol.albumFromMap(StrictJson.requireObject(root, "album"));
        assertEquals("alb_v2shot01", album.albumId());
        assertEquals(2, album.trackIds().size());
        assertFalse(album.coverHash().isBlank());
        assertTrue(album.updatedAtEpochSec() > 0L);

        List<Object> rawTracks = StrictJson.requireArray(root, "tracks");
        assertEquals(2, rawTracks.size());
        for (Object item : rawTracks) {
            TrackMeta track = JukeboxProtocol.trackMetaFromMap((Map<String, Object>) item);
            assertFalse(track.trackId().isBlank());
        }
    }
}
