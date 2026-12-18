package dev.fugu.companion.client.voice;

import org.junit.jupiter.api.Test;

import static dev.fugu.companion.client.voice.VoiceSessionModel.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

class VoiceSessionModelTest {

    @Test
    void initialStateIsIdle() {
        VoiceSessionModel m = new VoiceSessionModel();
        assertEquals(IDLE, m.phase());
        assertTrue(m.isIdle());
        assertEquals(0, m.elapsedMs(123456));
        assertEquals(0, m.durationMs(123456));
        assertFalse(m.atLimit(123456));
        assertFalse(m.autoStopped(123456));
        assertEquals("0:00", m.timeLabel(123456));
        assertEquals(30_000, VoiceSessionModel.MAX_DURATION_MS);
        assertEquals(VoiceOggEncoder.MAX_DURATION_MS, VoiceSessionModel.MAX_DURATION_MS);
    }

    @Test
    void startEntersRecordingAndElapsedTracksClock() {
        VoiceSessionModel m = new VoiceSessionModel();
        m.start(1000);
        assertEquals(RECORDING, m.phase());
        assertTrue(m.isRecording());
        assertEquals(0, m.elapsedMs(1000));
        assertEquals(7000, m.elapsedMs(8000));
        assertEquals("0:07", m.timeLabel(8000));
        // Clock skew never goes negative.
        assertEquals(0, m.elapsedMs(500));
    }

    @Test
    void startWhileRecordingOrPreviewIsNoOp() {
        VoiceSessionModel m = new VoiceSessionModel();
        m.start(1000);
        m.start(5000); // must not reset the start time
        assertEquals(RECORDING, m.phase());
        assertEquals(5000, m.elapsedMs(6000));

        m.stop(6000);
        assertEquals(PREVIEW, m.phase());
        m.start(7000); // preview cannot re-record without discard
        assertEquals(PREVIEW, m.phase());
        assertEquals(5000, m.elapsedMs(99999));
    }

    @Test
    void stopFreezesDurationInPreview() {
        VoiceSessionModel m = new VoiceSessionModel();
        m.start(2000);
        m.stop(9000);
        assertEquals(PREVIEW, m.phase());
        assertTrue(m.isPreview());
        assertEquals(7000, m.elapsedMs(9000));
        assertEquals(7000, m.elapsedMs(1_000_000));
        assertEquals(7000, m.durationMs(1_000_000));
        assertFalse(m.autoStopped(1_000_000));
        // A second stop is a no-op.
        m.stop(2_000_000);
        assertEquals(7000, m.elapsedMs(2_000_000));
    }

    @Test
    void discardOnlyFromPreviewAndCancelFromAnywhere() {
        VoiceSessionModel m = new VoiceSessionModel();
        m.discard(); // IDLE: no-op
        assertEquals(IDLE, m.phase());

        m.start(0);
        m.discard(); // RECORDING: no-op (cancel is the recording abort)
        assertEquals(RECORDING, m.phase());

        m.cancel();
        assertEquals(IDLE, m.phase());
        assertEquals(0, m.elapsedMs(5000));

        m.start(100);
        m.stop(200);
        assertEquals(PREVIEW, m.phase());
        m.discard();
        assertEquals(IDLE, m.phase());
        assertEquals(0, m.elapsedMs(300));

        m.start(0);
        m.stop(10);
        m.cancel(); // PREVIEW -> IDLE via cancel too
        assertEquals(IDLE, m.phase());
    }

    @Test
    void canRestartAfterDiscardAndAfterCancel() {
        VoiceSessionModel m = new VoiceSessionModel();
        m.start(0);
        m.stop(5000);
        m.discard();
        m.start(10_000);
        assertEquals(RECORDING, m.phase());
        assertEquals(2000, m.elapsedMs(12_000));
        m.cancel();
        m.start(20_000);
        assertEquals(1000, m.elapsedMs(21_000));
    }

    @Test
    void boundaryAtThirtySeconds() {
        VoiceSessionModel m = new VoiceSessionModel();
        m.start(1000);

        assertFalse(m.atLimit(1000 + 29_999));
        assertFalse(m.tick(1000 + 29_999));
        assertEquals(RECORDING, m.phase());

        assertTrue(m.atLimit(1000 + 30_000));
        assertTrue(m.tick(1000 + 30_000));
        assertEquals(PREVIEW, m.phase());
        assertEquals(30_000, m.elapsedMs(1000 + 30_000));
        assertEquals(30_000, m.elapsedMs(9_999_999));
        assertEquals("0:30", m.timeLabel(9_999_999));

        // tick reports only the transition call; autoStopped stays sticky.
        assertFalse(m.tick(9_999_999));
        assertTrue(m.autoStopped(9_999_999));
        assertTrue(m.atLimit(9_999_999));
    }

    @Test
    void autoStoppedPerformsTheTransitionItself() {
        VoiceSessionModel m = new VoiceSessionModel();
        m.start(0);
        assertFalse(m.autoStopped(29_999));
        assertEquals(RECORDING, m.phase());
        assertTrue(m.autoStopped(30_000));
        assertEquals(PREVIEW, m.phase());
        assertEquals(30_000, m.elapsedMs(123_456));
    }

    @Test
    void manualStopAfterLimitClampsAndCountsAsAutoStopped() {
        VoiceSessionModel m = new VoiceSessionModel();
        m.start(5000);
        m.stop(5000 + 45_000);
        assertEquals(PREVIEW, m.phase());
        assertEquals(30_000, m.elapsedMs(5000 + 45_000));
        assertTrue(m.autoStopped(5000 + 45_000));
    }

    @Test
    void manualStopJustBelowLimitIsNotAutoStopped() {
        VoiceSessionModel m = new VoiceSessionModel();
        m.start(0);
        m.stop(29_999);
        assertEquals(PREVIEW, m.phase());
        assertEquals(29_999, m.elapsedMs(29_999));
        assertFalse(m.autoStopped(1_000_000));
        assertFalse(m.atLimit(1_000_000));
    }

    @Test
    void stopInIdleIsNoOpAndClockSkewStopFreezesZero() {
        VoiceSessionModel m = new VoiceSessionModel();
        m.stop(1000);
        assertEquals(IDLE, m.phase());

        m.start(10_000);
        m.stop(5_000); // now before start
        assertEquals(PREVIEW, m.phase());
        assertEquals(0, m.elapsedMs(20_000));
    }

    @Test
    void autoStopFlagClearsOnRestart() {
        VoiceSessionModel m = new VoiceSessionModel();
        m.start(0);
        assertTrue(m.tick(30_000));
        assertTrue(m.autoStopped(30_000));
        m.discard();
        assertFalse(m.autoStopped(40_000));
        m.start(50_000);
        assertFalse(m.autoStopped(51_000));
        assertEquals(RECORDING, m.phase());
    }
}
