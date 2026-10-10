package dev.fugu.companion.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.protocol.NoticeS2C;
import org.junit.jupiter.api.Test;

class ChatSoundCueTest {
    @Test
    void recognizesChatSoundNotice() {
        assertTrue(ChatSoundCue.shouldPlay(ChatSoundCue.create()));
        assertFalse(ChatSoundCue.shouldPlay(NoticeS2C.plain("other", "x")));
    }
}
