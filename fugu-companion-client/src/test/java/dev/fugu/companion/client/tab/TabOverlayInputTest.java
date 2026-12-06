package dev.fugu.companion.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TabOverlayInputTest {
    private static final long T0 = 100_000L;

    private static TabOverlayInput ready() {
        TabOverlayInput input = new TabOverlayInput();
        // First observation with Alt up arms the latch.
        assertEquals(TabOverlayInput.Action.NONE, input.update(false, false, false, true, T0));
        return input;
    }

    @Test
    void opensAfterThreeHundredMilliseconds() {
        TabOverlayInput input = ready();
        assertEquals(TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 1));
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 300));
        // The tick that first observes Alt down starts the hold, so 300 ms completes one tick later.
        assertEquals(
                TabOverlayInput.Action.OPEN, input.update(true, false, false, true, T0 + 301));
        assertTrue(input.latched());
        // Already open: no second open.
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, true, false, true, T0 + 400));
    }

    @Test
    void releaseBeforeTheHoldDoesNotOpen() {
        TabOverlayInput input = ready();
        input.update(true, false, false, true, T0 + 1);
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(false, false, false, true, T0 + 299));
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 300));
    }

    @Test
    void altReleaseClosesAnOpenScreen() {
        TabOverlayInput input = ready();
        input.update(true, false, false, true, T0 + 1);
        assertEquals(TabOverlayInput.Action.OPEN, input.update(true, false, false, true, T0 + 301));
        assertEquals(
                TabOverlayInput.Action.CLOSE, input.update(false, true, false, true, T0 + 400));
        assertFalse(input.latched());
    }

    @Test
    void escWhileAltIsStillHeldDoesNotReopen() {
        TabOverlayInput input = ready();
        input.update(true, false, false, true, T0 + 1);
        assertEquals(TabOverlayInput.Action.OPEN, input.update(true, false, false, true, T0 + 301));
        // Esc closed the screen; Alt is still down.
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 320));
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 900));
        // Release, then a fresh hold opens again.
        input.update(false, false, false, true, T0 + 1000);
        input.update(true, false, false, true, T0 + 1100);
        assertEquals(
                TabOverlayInput.Action.OPEN, input.update(true, false, false, true, T0 + 1400));
    }

    @Test
    void focusLossCancelsAndRequiresAFreshPress() {
        TabOverlayInput input = ready();
        input.update(true, false, false, true, T0 + 1);
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, false, T0 + 100));
        // Alt is still physically down when focus returns.
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 200));
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 900));
        input.update(false, false, false, true, T0 + 1000);
        input.update(true, false, false, true, T0 + 1100);
        assertEquals(
                TabOverlayInput.Action.OPEN, input.update(true, false, false, true, T0 + 1400));
    }

    @Test
    void focusLossClosesAnOpenScreen() {
        TabOverlayInput input = ready();
        input.update(true, false, false, true, T0 + 1);
        assertEquals(TabOverlayInput.Action.OPEN, input.update(true, false, false, true, T0 + 301));
        assertEquals(
                TabOverlayInput.Action.CLOSE, input.update(true, true, false, false, T0 + 400));
    }

    @Test
    void anotherScreenCancelsTheLatch() {
        TabOverlayInput input = ready();
        input.update(true, false, false, true, T0 + 1);
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, true, true, T0 + 100));
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 900));
    }

    @Test
    void tabWhileAltIsHeldCancelsThePendingOpen() {
        TabOverlayInput input = ready();
        input.update(true, false, false, true, T0 + 1);
        assertTrue(input.onTabPressed(false, T0 + 100));
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 500));
        // Tab inside the screen belongs to the screen, not this canceller.
        assertFalse(input.onTabPressed(true, T0 + 600));
    }

    @Test
    void altHeldAtSessionStartDoesNotOpen() {
        TabOverlayInput input = new TabOverlayInput();
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 1));
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 900));
        input.update(false, false, false, true, T0 + 1000);
        input.update(true, false, false, true, T0 + 1100);
        assertEquals(
                TabOverlayInput.Action.OPEN, input.update(true, false, false, true, T0 + 1400));
    }

    @Test
    void resetClearsEverything() {
        TabOverlayInput input = ready();
        input.update(true, false, false, true, T0 + 1);
        assertEquals(TabOverlayInput.Action.OPEN, input.update(true, false, false, true, T0 + 301));
        input.reset();
        assertFalse(input.latched());
        assertEquals(
                TabOverlayInput.Action.NONE, input.update(true, false, false, true, T0 + 900));
    }
}
