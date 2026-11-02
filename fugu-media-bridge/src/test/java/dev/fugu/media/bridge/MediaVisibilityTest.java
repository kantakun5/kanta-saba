package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MediaVisibilityTest {
    @Test
    void ownerAndAdminOnly() {
        assertTrue(MediaVisibility.showOwner(false, true));
        assertTrue(MediaVisibility.showOwner(true, false));
        assertFalse(MediaVisibility.showOwner(false, false));
    }
}
