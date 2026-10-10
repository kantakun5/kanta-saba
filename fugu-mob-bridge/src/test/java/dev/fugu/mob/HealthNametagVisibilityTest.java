package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

class HealthNametagVisibilityTest {
    @Test
    void fovAcceptsForwardAndRejectsBehind() {
        Vector look = new Vector(0, 0, 1);
        assertTrue(HealthNametagVisibility.inFov(look, new Vector(0, 0, 10), 70));
        assertTrue(HealthNametagVisibility.inFov(look, new Vector(1, 0, 1), 70));
        assertFalse(HealthNametagVisibility.inFov(look, new Vector(0, 0, -10), 70));
        assertFalse(HealthNametagVisibility.inFov(look, new Vector(10, 0, 0), 70));
    }

    @Test
    void fovTreatsOnTopOfObserverAsVisible() {
        assertTrue(HealthNametagVisibility.inFov(new Vector(0, 0, 1), new Vector(0, 0, 0), 70));
    }

    @Test
    void nullVisionMaterialDoesNotBlock() {
        assertFalse(HealthNametagVisibility.blocksVision(null));
    }
}
