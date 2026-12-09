package dev.fugu.paper.pay;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** P2-7: a REUSED /pay must not arm a second 3-second timer for the same intent. */
class PayConfirmationArmerTest {
    private static final UUID INTENT = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final UUID OTHER = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");

    @Test
    void oneTimerPerIntent() {
        PayConfirmationArmer armer = new PayConfirmationArmer();

        assertTrue(armer.arm(INTENT));
        assertFalse(armer.arm(INTENT), "a reused intent must not arm twice");
        assertTrue(armer.isArmed(INTENT));
        assertTrue(armer.arm(OTHER), "different intents are independent");

        armer.release(INTENT);
        assertFalse(armer.isArmed(INTENT));
        assertTrue(armer.arm(INTENT), "after the window opened/cancelled it can be armed again");
        assertTrue(armer.isArmed(OTHER));
    }

    @Test
    void nullIsIgnored() {
        PayConfirmationArmer armer = new PayConfirmationArmer();
        assertFalse(armer.arm(null));
        armer.release(null);
        assertFalse(armer.isArmed(null));
        assertTrue(armer.size() == 0);
    }
}
