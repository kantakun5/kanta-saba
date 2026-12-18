package dev.fugu.companion.client.tab;

/**
 * Alt-hold latch for the TAB overlay (B-135 §6.1 / T-6).
 *
 * <p>Opening is a <b>left-Alt hold of 300 ms</b>, not {@code Alt+Tab}: the OS handles {@code Alt+Tab}
 * before the game sees it, so the overlay must never depend on that chord. {@code Tab} inside the
 * screen only moves the selection (the screen consumes it); {@code Tab} pressed while Alt is still
 * being held for less than 300 ms cancels the latch, because the OS may have taken the chord and the
 * window may have lost focus.
 *
 * <p>The latch is one-shot: after an open, or after focus loss / another screen, Alt must be
 * released once before it can open again. That prevents "Esc then it instantly re-opens".
 */
public final class TabOverlayInput {
    public static final long HOLD_MS = 300L;

    public enum Action {
        NONE,
        OPEN,
        CLOSE
    }

    private boolean armed;
    private boolean holdActive;
    private long holdSince;
    private boolean altHeld;
    private boolean latched;

    /**
     * @param altDown current physical state of the left Alt key
     * @param ourScreenOpen the TAB overlay is the current screen
     * @param otherScreenOpen some other screen (chat, inventory, pause) is open
     * @param windowActive the game window has OS focus
     */
    public Action update(
            boolean altDown,
            boolean ourScreenOpen,
            boolean otherScreenOpen,
            boolean windowActive,
            long now) {
        if (!windowActive) {
            resetHold();
            altHeld = false;
            latched = false;
            armed = false;
            return ourScreenOpen ? Action.CLOSE : Action.NONE;
        }
        if (otherScreenOpen) {
            resetHold();
            altHeld = altDown;
            latched = false;
            armed = !altDown;
            return Action.NONE;
        }
        if (!altDown) {
            resetHold();
            altHeld = false;
            latched = false;
            armed = true;
            return ourScreenOpen ? Action.CLOSE : Action.NONE;
        }

        boolean firstObservation = !altHeld;
        altHeld = true;
        if (ourScreenOpen || latched) {
            return Action.NONE;
        }
        if (!armed) {
            // Alt was already down when this context started (join, focus regain). Wait for a
            // release so a stale held key cannot pop the screen open.
            if (firstObservation) {
                resetHold();
            }
            return Action.NONE;
        }
        if (!holdActive) {
            holdActive = true;
            holdSince = now;
        }
        if (now - holdSince >= HOLD_MS) {
            holdActive = false;
            latched = true;
            armed = false;
            return Action.OPEN;
        }
        return Action.NONE;
    }

    /**
     * Called when Tab is pressed. Returns true when the press cancelled a pending open (possible OS
     * {@code Alt+Tab}). Inside the overlay the screen consumes Tab itself.
     */
    public boolean onTabPressed(boolean ourScreenOpen, long now) {
        if (ourScreenOpen) {
            return false;
        }
        if (altHeld && holdActive && now - holdSince < HOLD_MS) {
            resetHold();
            armed = false;
            return true;
        }
        return false;
    }

    /** Logout / disconnect: no latch may survive into the next session. */
    public void reset() {
        resetHold();
        altHeld = false;
        latched = false;
        armed = false;
    }

    public boolean latched() {
        return latched;
    }

    public boolean holding(long now) {
        return holdActive && now - holdSince < HOLD_MS;
    }

    private void resetHold() {
        holdActive = false;
        holdSince = 0L;
    }
}
