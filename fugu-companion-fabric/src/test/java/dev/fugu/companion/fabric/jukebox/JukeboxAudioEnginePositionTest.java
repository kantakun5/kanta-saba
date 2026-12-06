package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.companion.fabric.client.jukebox.JukeboxAudioEngine;
import dev.fugu.jukebox.core.model.TrackMeta;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JukeboxAudioEnginePositionTest {
    private static final String AUDIO_HASH = "a".repeat(64);
    private static final String COVER_HASH = "b".repeat(64);

    @Test
    void placedAndVanillaDiscIgnoreStaleLivePositionAndClearLivePositionRemovesEntry(@TempDir Path dir) {
        JukeboxClientState state = new JukeboxClientState();
        ProgressiveRangeAudioSource source =
                new ProgressiveRangeAudioSource(new ClientAudioCache(dir, 1024 * 1024));
        JukeboxAudioEngine engine = new JukeboxAudioEngine(state, source);

        TrackMeta track =
                new TrackMeta("t-1", AUDIO_HASH, COVER_HASH, "Title", "Artist", 120_000L, "yt:1", "opus", "", 1L);
        String sessionId = "sess-mode-switch";

        JukeboxClientState.ClientJukeboxSession backpackSession =
                sessionWithMode(sessionId, JukeboxClientState.SessionMode.BACKPACK, "minecraft:overworld", 10.0, 64.0, 10.0, track);
        engine.updateLivePosition(sessionId, "minecraft:overworld", 50.5, 70.0, -25.5);

        JukeboxAudioEngine.LivePosition backpackPos = engine.resolveSessionPosition(backpackSession);
        assertEquals(new JukeboxAudioEngine.LivePosition("minecraft:overworld", 50.5, 70.0, -25.5), backpackPos);

        // Switching BACKPACK -> PLACED with the same sessionId must immediately resolve to session.(x,y,z)
        JukeboxClientState.ClientJukeboxSession placedSession =
                sessionWithMode(sessionId, JukeboxClientState.SessionMode.PLACED, "minecraft:overworld", 100.5, 65.0, 200.5, track);
        JukeboxAudioEngine.LivePosition placedPos = engine.resolveSessionPosition(placedSession);
        assertEquals(new JukeboxAudioEngine.LivePosition("minecraft:overworld", 100.5, 65.0, 200.5), placedPos);

        // Switching to VANILLA_DISC with the same sessionId must also resolve to session.(x,y,z)
        JukeboxClientState.ClientJukeboxSession vanillaDiscSession =
                sessionWithMode(sessionId, JukeboxClientState.SessionMode.VANILLA_DISC, "minecraft:the_nether", 12.5, 80.0, -4.5, track);
        JukeboxAudioEngine.LivePosition vanillaPos = engine.resolveSessionPosition(vanillaDiscSession);
        assertEquals(new JukeboxAudioEngine.LivePosition("minecraft:the_nether", 12.5, 80.0, -4.5), vanillaPos);

        // Cached live position is still present until clearLivePosition is called
        assertEquals(
                new JukeboxAudioEngine.LivePosition("minecraft:overworld", 50.5, 70.0, -25.5),
                engine.resolveSessionPosition(backpackSession));

        engine.clearLivePosition(sessionId);

        // After clearLivePosition, even BACKPACK resolves to session.(x,y,z) instead of the removed entry
        assertEquals(
                new JukeboxAudioEngine.LivePosition("minecraft:overworld", 10.0, 64.0, 10.0),
                engine.resolveSessionPosition(backpackSession));
    }

    private static JukeboxClientState.ClientJukeboxSession sessionWithMode(
            String sessionId,
            JukeboxClientState.SessionMode mode,
            String world,
            double x,
            double y,
            double z,
            TrackMeta track) {
        return new JukeboxClientState.ClientJukeboxSession(
                sessionId,
                "inst-1",
                "owner-uuid",
                "Player1",
                mode,
                world,
                x,
                y,
                z,
                48.0,
                track,
                "",
                0L,
                "/v1/jukebox/audio/" + AUDIO_HASH,
                "",
                1_000L,
                1_000L,
                1_000L,
                0L,
                false,
                null,
                0L,
                false,
                "",
                "",
                0L);
    }
}
