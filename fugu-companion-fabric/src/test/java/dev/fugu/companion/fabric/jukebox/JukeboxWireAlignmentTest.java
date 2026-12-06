package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.fabric.client.jukebox.JukeboxNetworking;
import dev.fugu.companion.fabric.client.jukebox.JukeboxSettingsScreen;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.policy.EqPolicy;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JukeboxWireAlignmentTest {
    @Test
    void controlUsesPositionMsAndGrabTrackUsesAutoPlay() {
        Map<String, Object> ctrl = JukeboxNetworking.buildControlFields("inst-1", "SEEK", 12_345L);
        assertEquals("inst-1", ctrl.get("instanceId"));
        assertEquals("SEEK", ctrl.get("action"));
        assertEquals(12_345L, ctrl.get("positionMs"));
        assertFalse(ctrl.containsKey("seekMs"), "CONTROL must send positionMs, not seekMs");

        Map<String, Object> ctrlNoPos = JukeboxNetworking.buildControlFields("inst-1", "STOP", -1L);
        assertFalse(ctrlNoPos.containsKey("positionMs"));
        assertFalse(ctrlNoPos.containsKey("seekMs"));

        Map<String, Object> grab = JukeboxNetworking.buildGrabTrackFields("sess-1", "track-1", true);
        assertEquals("sess-1", grab.get("sessionId"));
        assertEquals("track-1", grab.get("trackId"));
        assertEquals(Boolean.TRUE, grab.get("autoPlay"));
        assertFalse(grab.containsKey("playNow"), "GRAB_TRACK must send autoPlay, not playNow");
    }

    @Test
    void syncListenWirePayloadsEncodeCleanly() {
        Map<String, Object> listen = JukeboxNetworking.buildSyncListenFields("11111111-1111-1111-1111-111111111111");
        assertEquals("11111111-1111-1111-1111-111111111111", listen.get("hostUuid"));
        JukeboxProtocol.Envelope envListen = JukeboxProtocol.decodeEnvelope(
                JukeboxProtocol.encodeEnvelope(JukeboxProtocol.OP_SYNC_LISTEN, listen));
        assertEquals(JukeboxProtocol.OP_SYNC_LISTEN, envListen.op());

        Map<String, Object> allow = JukeboxNetworking.buildSyncAllowToggleFields(false);
        assertEquals(Boolean.FALSE, allow.get("allow"));
        JukeboxProtocol.Envelope envAllow = JukeboxProtocol.decodeEnvelope(
                JukeboxProtocol.encodeEnvelope(JukeboxProtocol.OP_SYNC_ALLOW_TOGGLE, allow));
        assertEquals(JukeboxProtocol.OP_SYNC_ALLOW_TOGGLE, envAllow.op());
        assertEquals(Boolean.FALSE, envAllow.payload().get("allow"));
    }

    @Test
    void eqUpdateOmitsRedundantEqBlobAndSetBypassMatchesWireContract() {
        PlayerEqState state = PlayerJukeboxSettings.defaults().eq();
        for (int i = 0; i < 12; i++) {
            state =
                    EqPolicy.createCustomProfile(
                            state, "custom_" + i, "Custom Profile " + i, DefaultEqProfiles.FLAT.id());
        }
        PlayerEqState bypassed = EqPolicy.setBypassEmitterEq(state, true);

        Map<String, Object> payload =
                JukeboxSettingsScreen.buildEqUpdatePayload(
                        bypassed, "SET_BYPASS", Map.of("bypass", true));
        assertEquals("SET_BYPASS", payload.get("action"));
        assertEquals(Boolean.TRUE, payload.get("bypass"));
        assertEquals(bypassed.revision(), payload.get("revision"));
        assertFalse(payload.containsKey("eq"), "EQ_UPDATE must not embed full eq blob");

        byte[] encoded = JukeboxProtocol.encodeEnvelope("EQ_UPDATE", payload);
        assertTrue(
                encoded.length < 512 && encoded.length <= JukeboxProtocol.MAX_FRAME_BYTES,
                "EQ_UPDATE frame must remain tiny even with many custom profiles, got " + encoded.length + " bytes");
    }

    @Test
    void openUiTabMatchingIsCaseInsensitive() {
        assertEquals(0, JukeboxSettingsScreen.parseTab("library"));
        assertEquals(0, JukeboxSettingsScreen.parseTab("LIBRARY"));
        assertEquals(0, JukeboxSettingsScreen.parseTab("  Library  "));
        assertEquals(0, JukeboxSettingsScreen.parseTab(null));
        assertEquals(1, JukeboxSettingsScreen.parseTab("album"));
        assertEquals(1, JukeboxSettingsScreen.parseTab("ALBUMS"));
        assertEquals(2, JukeboxSettingsScreen.parseTab("eq"));
        assertEquals(2, JukeboxSettingsScreen.parseTab("EQUALIZER"));
        assertEquals(3, JukeboxSettingsScreen.parseTab("settings"));
        assertEquals(3, JukeboxSettingsScreen.parseTab("NEARBY"));
        assertEquals(3, JukeboxSettingsScreen.parseTab("sync"));
    }
}
