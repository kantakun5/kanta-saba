package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.fabric.media.VoicePlaybackModel.Kind;
import dev.fugu.companion.fabric.media.VoicePlaybackModel.Phase;
import org.junit.jupiter.api.Test;

class VoicePlaybackModelTest {
    @Test
    void loadingThenPlayingThenFinish() {
        VoicePlaybackModel model = new VoicePlaybackModel();
        assertEquals(Phase.IDLE, model.phase());

        model.beginLoading(Kind.REMOTE, "asset-1", 12000);
        assertTrue(model.isLoading());
        assertTrue(model.isActive());
        assertEquals("asset-1", model.assetId());
        assertEquals(12000, model.durationMs());

        model.beginPlaying(Kind.REMOTE, "asset-1", 12000);
        assertTrue(model.isPlaying());

        model.finish();
        assertEquals(Phase.IDLE, model.phase());
        assertEquals("", model.assetId());
        assertEquals(0, model.durationMs());
    }

    @Test
    void newClipReplacesPreviousAndStopClears() {
        VoicePlaybackModel model = new VoicePlaybackModel();
        model.beginPlaying(Kind.REMOTE, "asset-remote", 5000);
        model.beginLoading(Kind.PREVIEW, "", 3000);
        assertEquals(Kind.PREVIEW, model.kind());
        model.beginPlaying(Kind.PREVIEW, "", 3000);
        assertTrue(model.isPlaying());
        model.stop();
        assertTrue(model.isIdle());
    }

    @Test
    void stopCommandParsingAcceptsOnlyOurCommand() {
        assertTrue(VoicePlaybackModel.isStopCommand("fugu voice stop"));
        assertTrue(VoicePlaybackModel.isStopCommand("/fugu voice stop"));
        assertTrue(VoicePlaybackModel.isStopCommand("  FUGU   VOICE   STOP  "));
        assertEquals("fugu voice stop", VoicePlaybackModel.STOP_COMMAND);

        assertFalse(VoicePlaybackModel.isStopCommand(null));
        assertFalse(VoicePlaybackModel.isStopCommand(""));
        assertFalse(VoicePlaybackModel.isStopCommand("media voice show abc"));
        assertFalse(VoicePlaybackModel.isStopCommand("fugu voice play"));
        assertFalse(VoicePlaybackModel.isStopCommand("fugu voice stop now"));
        assertFalse(VoicePlaybackModel.isStopCommand("voice stop"));
    }
}
