package dev.fugu.jukebox.core.policy;

import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.protocol.StrictJson;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SyncDriftControllerTest {

    @Test
    void ignoresDriftWithin300msAndResyncsBeyond300msWith1500msCooldown() {
        SyncDriftController ctrl = new SyncDriftController();

        // Initial observation at clientNow=1000, serverNow=1500 (offset=+500ms), pos=5000ms
        var d1 = ctrl.evaluate(1500L, 5000L, false, 5150L, 1000L);
        assertFalse(d1.shouldSeek());
        assertEquals(5000L, d1.targetPositionMs());
        assertEquals(150L, d1.driftMs());

        // Within +/-300ms boundary -> no seek
        var dBoundary = ctrl.evaluate(2500L, 6000L, false, 6300L, 2000L);
        assertFalse(dBoundary.shouldSeek());

        // Drift +350ms (> 300ms) -> triggers resync seek
        var dDrift = ctrl.evaluate(3500L, 7000L, false, 7350L, 3000L);
        assertTrue(dDrift.shouldSeek());
        assertEquals(7000L, dDrift.targetPositionMs());
        assertEquals(350L, dDrift.driftMs());

        // Within 1500ms cooldown (clientNow=4000, elapsed=1000ms) -> suppressed even if drift=500ms
        var dCooldown = ctrl.evaluate(4500L, 8000L, false, 8500L, 4000L);
        assertFalse(dCooldown.shouldSeek());

        // After >= 1500ms cooldown (clientNow=4500, elapsed=1500ms) -> resync allowed again
        var dAfterCooldown = ctrl.evaluate(5000L, 8500L, false, 7900L, 4500L);
        assertTrue(dAfterCooldown.shouldSeek());
        assertEquals(8500L, dAfterCooldown.targetPositionMs());
        assertEquals(-600L, dAfterCooldown.driftMs());
    }

    @Test
    void emaSmoothsSinglePacketLatencyJitterAndHandlesPauseAndReset() {
        SyncDriftController ctrl = new SyncDriftController(300L, 1500L, 0.2);
        // Offset = 1000ms
        ctrl.evaluate(2000L, 1000L, false, 1000L, 1000L);
        assertEquals(1000.0, ctrl.clockOffsetMs(), 1e-6);

        // Next packet arrives 100ms late (serverNow=2900 at clientNow=2000 -> sample offset=900)
        // EMA offset = 0.2*900 + 0.8*1000 = 980 -> estServerNow = 2980 -> expectedPos = 1900 + 80 = 1980
        var d = ctrl.evaluate(2900L, 1900L, false, 1980L, 2000L);
        assertFalse(d.shouldSeek());
        assertEquals(1980L, d.targetPositionMs());
        assertEquals(0L, d.driftMs());

        // Paused state does not extrapolate beyond serverPositionMs
        var dPaused = ctrl.evaluate(3500L, 2500L, true, 3000L, 2500L);
        assertTrue(dPaused.shouldSeek());
        assertEquals(2500L, dPaused.targetPositionMs());

        ctrl.reset();
        assertFalse(ctrl.isOffsetInitialized());
    }

    @Test
    void protocolAndSettingsMaintainV1BackwardCompatibilityAndSyncPayloads() {
        // Legacy settings JSON without allowSyncListen -> defaults to true
        PlayerJukeboxSettings legacyDefaults = PlayerJukeboxSettings.defaults();
        Map<String, Object> legacyMap = new LinkedHashMap<>(JukeboxProtocol.settingsToMap(legacyDefaults));
        legacyMap.remove("allowSyncListen");
        PlayerJukeboxSettings decodedLegacy = JukeboxProtocol.settingsFromMap(legacyMap);
        assertTrue(decodedLegacy.allowSyncListen());

        // Explicit allowSyncListen=false round-trips cleanly
        PlayerJukeboxSettings denied = legacyDefaults.withAllowSyncListen(false);
        Map<String, Object> deniedMap = JukeboxProtocol.settingsToMap(denied);
        assertEquals(false, deniedMap.get("allowSyncListen"));
        assertFalse(JukeboxProtocol.settingsFromMap(deniedMap).allowSyncListen());

        // SESSION_UPSERT omitted sync fields default to (false, "", "", 0L)
        var omittedSync = JukeboxProtocol.sessionSyncInfoFromMap(Map.of("sessionId", "ses_1"));
        assertFalse(omittedSync.syncListen());
        assertEquals("", omittedSync.syncHostUuid());
        assertEquals("", omittedSync.syncHostName());
        assertEquals(0L, omittedSync.syncSeq());

        // SYNC_STATE & SYNC_CLOCK & SYNC_TARGETS round-trip
        JukeboxProtocol.SyncState state = new JukeboxProtocol.SyncState(true, "h-uuid", "Host", "ses_1", "2D");
        byte[] stateBytes = JukeboxProtocol.encodeEnvelope(JukeboxProtocol.OP_SYNC_STATE, JukeboxProtocol.syncStateToMap(state));
        assertEquals(state, JukeboxProtocol.syncStateFromMap(JukeboxProtocol.decodeEnvelope(stateBytes).payload()));

        JukeboxProtocol.SyncClock clock = new JukeboxProtocol.SyncClock("ses_1", 123456L, 4200L, false, 7L);
        byte[] clockBytes = JukeboxProtocol.encodeEnvelope(JukeboxProtocol.OP_SYNC_CLOCK, JukeboxProtocol.syncClockToMap(clock));
        assertEquals(clock, JukeboxProtocol.syncClockFromMap(JukeboxProtocol.decodeEnvelope(clockBytes).payload()));

        JukeboxProtocol.SyncTarget target = new JukeboxProtocol.SyncTarget(
                "p-1", "Alice", "ses_1", "p-1", "Alice", "trk_1", "Song", "Artist",
                "a".repeat(64), 180_000L, 12_000L, 62.5, true, false, 2
        );
        byte[] targetsBytes = JukeboxProtocol.encodeEnvelope(
                JukeboxProtocol.OP_SYNC_TARGETS,
                Map.of("entries", List.of(JukeboxProtocol.syncTargetToMap(target)))
        );
        var decodedTargetEnv = JukeboxProtocol.decodeEnvelope(targetsBytes);
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) StrictJson.requireArray(decodedTargetEnv.payload(), "entries").get(0);
        assertEquals(target, JukeboxProtocol.syncTargetFromMap(first));
    }
}
