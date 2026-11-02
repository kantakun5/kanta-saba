package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class MediaOwnershipTest {
    @Test
    void onlyTheCanonicalOwnerMatches() {
        UUID player = UUID.fromString("11111111-1111-1111-1111-111111111111");
        assertTrue(MediaOwnership.owns(player.toString(), player));
        assertTrue(MediaOwnership.owns(player.toString().toUpperCase(), player));
        assertFalse(
                MediaOwnership.owns("22222222-2222-2222-2222-222222222222", player));
        assertFalse(MediaOwnership.owns("restored", player));
        assertFalse(MediaOwnership.owns(null, player));
        assertFalse(MediaOwnership.owns(player.toString(), null));
    }
}
