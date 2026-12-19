package dev.fugu.companion.client.voice;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VoiceTimeTest {

    @Test
    void formatsMinutesAndSeconds() {
        assertEquals("0:00", VoiceTime.format(0));
        assertEquals("0:00", VoiceTime.format(1));
        assertEquals("0:00", VoiceTime.format(999));
        assertEquals("0:01", VoiceTime.format(1000));
        assertEquals("0:07", VoiceTime.format(7000));
        assertEquals("0:07", VoiceTime.format(7999));
        assertEquals("0:30", VoiceTime.format(30_000));
        assertEquals("0:59", VoiceTime.format(59_999));
        assertEquals("1:00", VoiceTime.format(60_000));
        assertEquals("1:01", VoiceTime.format(61_001));
        assertEquals("1:30", VoiceTime.format(90_000));
        assertEquals("10:05", VoiceTime.format(605_000));
    }

    @Test
    void negativeIsZeroAndLongValuesAreNotClamped() {
        assertEquals("0:00", VoiceTime.format(-1));
        assertEquals("0:00", VoiceTime.format(-123_456));
        assertEquals("60:00", VoiceTime.format(3_600_000));
        assertEquals("61:01", VoiceTime.format(3_661_000));
    }
}
