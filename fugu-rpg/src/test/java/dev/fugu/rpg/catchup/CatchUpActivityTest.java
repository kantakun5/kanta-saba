package dev.fugu.rpg.catchup;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class CatchUpActivityTest {
    @Test
    void idleUntilMarkedAndAgainAfterSixtySeconds() {
        CatchUpActivity activity = new CatchUpActivity(60);
        UUID id = UUID.randomUUID();
        assertFalse(activity.active(id, 0));
        activity.mark(id, 1_000);
        assertTrue(activity.active(id, 61_000));
        assertFalse(activity.active(id, 61_001));
        activity.forget(id);
        assertFalse(activity.active(id, 61_001));
    }

    @Test
    void zeroSecondsLeavesTheGateOpen() {
        CatchUpActivity activity = new CatchUpActivity(0);
        assertTrue(activity.active(UUID.randomUUID(), 0));
    }

    @Test
    void tinyLookDoesNotCountAsAMove() {
        assertFalse(CatchUpActivity.movedEnough(0, 0, 0, 0.25));
        assertFalse(CatchUpActivity.movedEnough(0.2, 0, 0, 0.25));
        assertTrue(CatchUpActivity.movedEnough(0.25, 0, 0, 0.25));
        assertTrue(CatchUpActivity.movedEnough(0, 0.3, 0, 0.25));
        assertTrue(CatchUpActivity.movedEnough(0.1, 0, 0, 0));
    }
}
