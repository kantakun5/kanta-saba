package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

class JukeboxKeybindDefaultsTest {
    @Test
    void playPauseDefaultKeyUsesPeriodAndJukeboxKeybindsAreDistinctFromBaseCompanionKeys() {
        assertEquals(GLFW.GLFW_KEY_PERIOD, JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY);
        assertEquals(GLFW.GLFW_KEY_COMMA, JukeboxClientMod.DEFAULT_OPEN_UI_KEY);
        assertNotEquals(GLFW.GLFW_KEY_P, JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY);
        assertNotEquals(GLFW.GLFW_KEY_O, JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY);

        // B-288 removed the U clipboard-upload binding (Ctrl+V in chat instead).
        List<Integer> otherKeys =
                List.of(
                        GLFW.GLFW_KEY_J,
                        GLFW.GLFW_KEY_SEMICOLON,
                        GLFW.GLFW_KEY_APOSTROPHE,
                        GLFW.GLFW_KEY_H,
                        JukeboxClientMod.DEFAULT_OPEN_UI_KEY,
                        JukeboxClientMod.DEFAULT_PREV_KEY,
                        JukeboxClientMod.DEFAULT_NEXT_KEY,
                        JukeboxClientMod.DEFAULT_VOL_UP_KEY,
                        JukeboxClientMod.DEFAULT_VOL_DOWN_KEY);
        assertFalse(
                otherKeys.contains(JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY),
                "Jukebox play/pause default key must not collide with any other Jukebox or base Companion key");

        Set<Integer> distinctKeys = new HashSet<>(otherKeys);
        distinctKeys.add(JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY);
        assertEquals(
                otherKeys.size() + 1,
                distinctKeys.size(),
                "All Jukebox & base Companion default keybinds must be unique");
    }
}
