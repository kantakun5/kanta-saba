package dev.fugu.bags;

/**
 * B-271/LB01 caller-side fail-closed gate.
 *
 * <p>Callers that would create items, move items between the hand/ground/bag, delete or lock a
 * bag, persist state, or report success must consult this guard <em>before</em> the first side
 * effect. When the store load was incomplete ({@link BagStore#isWriteBlocked()}), the guarded
 * operation must be refused entirely: no item movement, no registration, no success message.
 * Read-only queries remain available through the store/service query methods.
 *
 * <p>B-271 §8.2: the gate covers all three refusal states — load blocked, operation-journal
 * degraded, and write held for an unknown outcome. {@link #messageFor(BagStore)} picks the
 * held-specific text when an unknown outcome is the only reason, so callers never show a
 * success-style message for a held ledger.
 */
final class BagWriteGuard {
    static final String BLOCKED_MESSAGE = "§cバッグデータが不完全なため操作できません";
    static final String HELD_MESSAGE = "§c結果不明の操作があるためバッグ操作は保留中です";

    private BagWriteGuard() {}

    static boolean isBlocked(BagStore store) {
        return store != null && store.isWriteBlocked();
    }

    static boolean isWritable(BagStore store) {
        return store != null && store.isLedgerWritable();
    }

    /** Refusal text matching the store's current state (held-only gets the held message). */
    static String messageFor(BagStore store) {
        if (store != null
                && store.isWriteHeld()
                && !store.isLoadBlocked()
                && !store.isOpsDegraded()) {
            return HELD_MESSAGE;
        }
        return BLOCKED_MESSAGE;
    }

    /**
     * Returns {@code true} when writes are blocked (the caller must abort its operation).
     * {@code rejectAction}, when given, runs exactly once in the blocked case only.
     */
    static boolean refuseIfBlocked(BagStore store, Runnable rejectAction) {
        if (!isBlocked(store)) {
            return false;
        }
        if (rejectAction != null) {
            rejectAction.run();
        }
        return true;
    }
}
