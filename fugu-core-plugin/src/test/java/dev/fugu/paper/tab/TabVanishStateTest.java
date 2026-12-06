package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** B-134 F-3: vanish is spectator or explicit vanish metadata, never a plain invisibility potion. */
class TabVanishStateTest {

    @Test
    void spectatorIsVanished() {
        assertTrue(TabVanishState.isVanished(true, false));
    }

    @Test
    void vanishMetadataIsVanished() {
        assertTrue(TabVanishState.isVanished(false, true));
        assertTrue(TabVanishState.isVanished(true, true));
    }

    @Test
    void plainInvisibilityPotionIsNotVanished() {
        // Player#isInvisible() is true for a potion but it is deliberately not an input here.
        assertFalse(TabVanishState.isVanished(false, false));
    }

    @Test
    void documentedMetadataKeysOnly() {
        assertTrue(TabVanishState.METADATA_KEYS.contains("vanished"));
        assertTrue(TabVanishState.METADATA_KEYS.contains("vanish"));
        // Generic keys that a potion / minigame plugin may set are not vanish signals.
        assertFalse(TabVanishState.METADATA_KEYS.contains("invisible"));
        assertFalse(TabVanishState.METADATA_KEYS.contains("invisible_player"));
    }
}
