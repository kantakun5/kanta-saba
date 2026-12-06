package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

    @Test
    void minecraftChatIsQuietByDefaultWhileDiscordStaysOn() {
        ChatSoundService svc = new ChatSoundService(500);
        UUID id = UUID.randomUUID();
        ChatSoundService configured = new ChatSoundService(500, null, false);
        assertEquals(ChatSoundService.Mode.DISCORD, configured.mode(id));
        assertFalse(configured.shouldPlay(id, ChatSoundService.Source.MINECRAFT));
        assertTrue(configured.shouldPlay(id, ChatSoundService.Source.DISCORD));
        assertTrue(svc.isEnabled(id));
    }

    @Test
    void preferencePersistsAcrossReloadWithAtomicSave(@TempDir Path temp) throws Exception {
        Path prefs = temp.resolve("FuguDiscordHub").resolve("chatsound-prefs.yml");
        UUID id = UUID.randomUUID();
        ChatSoundService first = new ChatSoundService(500, prefs, false);
        assertFalse(Files.exists(prefs));

        first.setMode(id, ChatSoundService.Mode.MINECRAFT);
        assertTrue(Files.isRegularFile(prefs));
        assertTrue(first.shouldPlay(id, ChatSoundService.Source.MINECRAFT));
        assertFalse(first.shouldPlay(id, ChatSoundService.Source.DISCORD));
        assertFalse(Files.exists(prefs.resolveSibling("chatsound-prefs.yml.tmp")));

        ChatSoundService reloaded = new ChatSoundService(500, prefs, false);
        assertEquals(ChatSoundService.Mode.MINECRAFT, reloaded.mode(id));
        assertEquals(1, reloaded.storedPreferenceCount());
    }

    @Test
    void offIsPersistedAndModesParse(@TempDir Path temp) {
        Path prefs = temp.resolve("chatsound-prefs.yml");
        UUID id = UUID.randomUUID();
        ChatSoundService first = new ChatSoundService(500, prefs, false);
        first.setEnabled(id, false);
        assertEquals(ChatSoundService.Mode.OFF, first.mode(id));

        ChatSoundService reloaded = new ChatSoundService(500, prefs, false);
        assertEquals(ChatSoundService.Mode.OFF, reloaded.mode(id));
        assertFalse(reloaded.shouldPlay(id, ChatSoundService.Source.DISCORD));

        assertEquals(ChatSoundService.Mode.MINECRAFT, ChatSoundService.Mode.parse("mc").orElseThrow());
        assertEquals(ChatSoundService.Mode.BOTH, ChatSoundService.Mode.parse("both").orElseThrow());
        assertTrue(ChatSoundService.Mode.parse("nonsense").isEmpty());
    }
}
