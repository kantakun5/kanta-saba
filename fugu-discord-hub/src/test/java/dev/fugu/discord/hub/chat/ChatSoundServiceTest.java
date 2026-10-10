package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChatSoundServiceTest {
    @Test
    void defaultOnAndToggle() {
        ChatSoundService svc = new ChatSoundService(500);
        UUID id = UUID.randomUUID();
        assertTrue(svc.isEnabled(id));
        assertFalse(svc.toggle(id));
        assertFalse(svc.isEnabled(id));
        assertTrue(svc.toggle(id));
    }
}
