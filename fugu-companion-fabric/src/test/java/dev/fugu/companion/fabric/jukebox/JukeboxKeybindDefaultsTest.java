package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

class JukeboxKeybindDefaultsTest {
    @Test
    void playPauseDefaultKeyUsesMAndAvoidsVanillaAndCompanionConflicts() {
        assertEquals(GLFW.GLFW_KEY_M, JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY);
        assertNotEquals(GLFW.GLFW_KEY_P, JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY);
        assertNotEquals(GLFW.GLFW_KEY_O, JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY);

        List<Integer> otherCompanionDefaults =
                List.of(
                        GLFW.GLFW_KEY_U,
                        GLFW.GLFW_KEY_J,
                        GLFW.GLFW_KEY_R,
                        GLFW.GLFW_KEY_G,
                        GLFW.GLFW_KEY_F8,
                        GLFW.GLFW_KEY_F9,
                        JukeboxClientMod.DEFAULT_OPEN_UI_KEY,
                        JukeboxClientMod.DEFAULT_PREV_KEY,
                        JukeboxClientMod.DEFAULT_NEXT_KEY,
                        JukeboxClientMod.DEFAULT_VOL_UP_KEY,
                        JukeboxClientMod.DEFAULT_VOL_DOWN_KEY,
                        HubClientMod.DEFAULT_HUB_MENU_KEY);
        assertFalse(
                otherCompanionDefaults.contains(JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY),
                "Jukebox play/pause default key must not collide with any other Fugu Companion default key");

        Set<Integer> distinctKeys = new HashSet<>(otherCompanionDefaults);
        distinctKeys.add(JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY);
        assertEquals(
                otherCompanionDefaults.size() + 1,
                distinctKeys.size(),
                "All Fugu Companion default keybinds must be unique");
    }
}
