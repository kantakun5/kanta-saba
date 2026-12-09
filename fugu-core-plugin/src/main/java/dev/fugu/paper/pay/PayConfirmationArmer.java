package dev.fugu.paper.pay;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps at most one 3-second confirmation timer per intent. A repeated {@code /pay} with the same
 * parameters returns REUSED; that must not arm a second timer or open a second window.
 */
final class PayConfirmationArmer {
    private final Set<UUID> armed = ConcurrentHashMap.newKeySet();

    /** True when this call actually armed the intent (the first one). */
    boolean arm(UUID intentId) {
        return intentId != null && armed.add(intentId);
    }

    /** Releases the slot when the window opened, the intent ended, or the user cancelled. */
    void release(UUID intentId) {
        if (intentId != null) {
            armed.remove(intentId);
        }
    }

    boolean isArmed(UUID intentId) {
        return intentId != null && armed.contains(intentId);
    }

    int size() {
        return armed.size();
    }
}
