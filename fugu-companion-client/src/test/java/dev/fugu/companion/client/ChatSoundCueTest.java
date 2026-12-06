package dev.fugu.companion.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.protocol.NoticeS2C;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ChatSoundCueTest {
    @Test
    void recognizesChatSoundNotice() {
        assertTrue(ChatSoundCue.shouldPlay(ChatSoundCue.create()));
        assertFalse(ChatSoundCue.shouldPlay(NoticeS2C.plain("other", "x")));
    }

    @Test
    void invokesChatSoundListenerOnNoticeBytes() {
        AtomicInteger count = new AtomicInteger();
        CompanionHudState state = CompanionHudState.get();
        try {
            state.setChatSoundListener(count::incrementAndGet);
            state.onNoticeBytes(ChatSoundCue.create().encode());
            state.onNoticeBytes(NoticeS2C.plain("other", "x").encode());
            assertEquals(1, count.get());
        } finally {
            state.setChatSoundListener(null);
        }
    }
}
