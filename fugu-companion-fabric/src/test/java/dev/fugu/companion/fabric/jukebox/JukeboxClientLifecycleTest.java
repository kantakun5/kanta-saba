package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.jukebox.core.model.ListeningEntry;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JukeboxClientLifecycleTest {
    private static final String AUDIO_HASH = "1".repeat(64);
    private static final String COVER_HASH_1 = "2".repeat(64);
    private static final String COVER_HASH_2 = "3".repeat(64);

    @Test
    void fullLifecycleAndCleanDisconnectReset() {
        JukeboxClientState state = new JukeboxClientState();
        List<String> requestedCovers = new ArrayList<>();
        state.setCoverTokenRequester(requestedCovers::add);
        state.setCoverCachedChecker(hash -> COVER_HASH_2.equals(hash));

        // 1. HELLO_ACK
        Map<String, Object> helloAck = new LinkedHashMap<>();
        helloAck.put("epoch", 42L);
        helloAck.put("mediaBaseUrl", "https://media.example.com");
        helloAck.put("gatewayMode", "GATEWAY");
        helloAck.put("settings", JukeboxProtocol.settingsToMap(PlayerJukeboxSettings.defaults()));
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("HELLO_ACK", helloAck));
        assertTrue(state.isHelloReceived());
        assertEquals(42L, state.connectionEpoch());

        // Gateway URL routing inherits loopback short-circuit and strips any query string
        URI routed =
                state.resolveMediaUri("/v1/jukebox/audio/" + AUDIO_HASH + "?token=leaked", "http://127.0.0.1:8787")
                        .orElseThrow();
        assertEquals("http://127.0.0.1:8787/v1/jukebox/audio/" + AUDIO_HASH, routed.toString());
        assertNull(routed.getRawQuery());

        // 2. SESSION_UPSERT
        TrackMeta track =
                new TrackMeta(
                        "t-1", AUDIO_HASH, COVER_HASH_1, "Night Drive", "Synth", 180_000L, "yt:abc", "opus", "itunes", 100L);
        Map<String, Object> upsert = new LinkedHashMap<>();
        upsert.put("sessionId", "s-1");
        upsert.put("instanceId", "i-1");
        upsert.put("ownerUuid", "11111111-1111-1111-1111-111111111111");
        upsert.put("ownerName", "Alice");
        upsert.put("mode", "PLACED");
        upsert.put("world", "minecraft:overworld");
        upsert.put("x", 12.5);
        upsert.put("y", 65.0);
        upsert.put("z", -4.5);
        upsert.put("maxRange", 48.0);
        upsert.put("track", JukeboxProtocol.trackMetaToMap(track));
        upsert.put("audioUrl", "/v1/jukebox/audio/" + AUDIO_HASH);
        upsert.put("coverUrl", "/v1/jukebox/cover/" + COVER_HASH_1);
        upsert.put("audioToken", "tok-audio-1");
        upsert.put("coverToken", "tok-cover-1");
        upsert.put("positionMs", 1000L);
        upsert.put("paused", false);
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("SESSION_UPSERT", upsert));

        assertNotNull(state.session("s-1"));
        assertEquals("tok-audio-1", state.audioToken("s-1"));
        assertTrue(state.hasAnyTokens());

        // 3. Binary VIZ_BUNDLE routes via FNV-1a sessionId hash into lookahead buffer
        byte[][] frames = new byte[][] {new byte[16], new byte[16]};
        frames[0][0] = (byte) 200;
        frames[1][0] = (byte) 180;
        byte[] vizBytes =
                JukeboxProtocol.encodeVizBundle(
                        new JukeboxProtocol.VizBundle(JukeboxProtocol.hashSessionId("s-1"), 1000L, 50, 150, frames));
        state.handleS2cBytes(vizBytes);
        assertEquals(2, state.vizBuffer("s-1").bufferedFrameCount());

        // 4. TAB_ROSTER contains ZERO tokens and requests cover token ONCE per uncached hash
        UUID listener1 = UUID.fromString("22222222-2222-2222-2222-222222222222");
        UUID listener2 = UUID.fromString("33333333-3333-3333-3333-333333333333");
        String uncachedHash = "4".repeat(64);
        ListeningEntry e1 =
                new ListeningEntry(listener1.toString(), "Bob", "s-2", "", "Alice", "Song", "Artist", uncachedHash, false, new byte[8]);
        ListeningEntry e2 =
                new ListeningEntry(listener2.toString(), "Carol", "s-3", "", "Alice", "Song2", "Artist", COVER_HASH_2, false, new byte[8]);
        Map<String, Object> roster = new LinkedHashMap<>();
        roster.put("entries", List.of(JukeboxProtocol.listeningEntryToMap(e1), JukeboxProtocol.listeningEntryToMap(e2)));
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("TAB_ROSTER", roster));
        // Sending TAB_ROSTER again must NOT duplicate REQUEST_COVER_TOKEN
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("TAB_ROSTER", roster));

        assertNotNull(state.tabEntry(listener1));
        assertNull(state.coverTokenForHash(uncachedHash), "TAB_ROSTER must never populate cover tokens directly");
        assertEquals(List.of(uncachedHash), requestedCovers, "Must request cover token once per uncached hash");

        // 5. COVER_TOKEN arrives for uncachedHash
        state.handleS2cBytes(
                JukeboxProtocol.encodeEnvelope(
                        "COVER_TOKEN",
                        Map.of(
                                "hash", uncachedHash,
                                "coverUrl", "/v1/jukebox/cover/" + uncachedHash,
                                "coverToken", "tok-cover-self")));
        assertEquals("tok-cover-self", state.coverTokenForHash(uncachedHash).coverToken());

        // 6. DISCONNECT clears ALL state, tokens, sessions, viz buffers, interrupts, and TAB roster
        state.onDisconnect();
        assertFalse(state.isHelloReceived());
        assertTrue(state.sessions().isEmpty());
        assertFalse(state.hasAnyTokens());
        assertNull(state.vizBuffer("s-1"));
        assertTrue(state.vanillaDiscInterrupts().isEmpty());
        assertTrue(state.tabRosterSnapshot().isEmpty());
        assertTrue(state.volumeController().isAwaitingHello());
    }

    @Test
    void levelChangeClearsSessionsTokensInterruptsAndNearby() {
        JukeboxClientState state = new JukeboxClientState();
        Map<String, Object> helloAck = new LinkedHashMap<>();
        helloAck.put("epoch", 7L);
        helloAck.put("mediaBaseUrl", "https://media.example.com");
        helloAck.put("gatewayMode", "STANDALONE");
        helloAck.put("settings", JukeboxProtocol.settingsToMap(PlayerJukeboxSettings.defaults()));
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("HELLO_ACK", helloAck));

        Map<String, Object> upsert = new LinkedHashMap<>();
        upsert.put("sessionId", "disc-sess");
        upsert.put("mode", "VANILLA_DISC");
        upsert.put("world", "minecraft:overworld");
        upsert.put("x", 1.5);
        upsert.put("y", 64.5);
        upsert.put("z", 1.5);
        upsert.put("discSoundId", "minecraft:music_disc.cat");
        upsert.put("interruptEpoch", 3L);
        upsert.put("audioToken", "tok-x");
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("SESSION_UPSERT", upsert));
        assertFalse(state.vanillaDiscInterrupts().isEmpty());
        assertTrue(state.hasAnyTokens());

        state.onLevelChange();
        assertTrue(state.sessions().isEmpty());
        assertTrue(state.vanillaDiscInterrupts().isEmpty());
        assertFalse(state.hasAnyTokens());
        assertTrue(state.nearbyPlaying().isEmpty());
        assertTrue(state.isHelloReceived(), "Level change on same server keeps HELLO handshake");
    }
}
