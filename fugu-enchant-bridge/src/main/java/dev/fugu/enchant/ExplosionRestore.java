package dev.fugu.enchant;

/**
 * Explosion restore policy (B-131 PC-02).
 *
 * <p>When a placed-enchant snapshot was restored successfully, the rotated block must be removed
 * from the explosion block list and cleared so vanilla does not also drop a plain block. When the
 * restore failed, the block is left for vanilla so the item is never lost.
 */
final class ExplosionRestore {
    enum Action {
        /** Remove from {@code blockList} and set air without drops. */
        CLEAR_BLOCK,
        /** Leave the block in {@code blockList}; vanilla handles the drop. */
        LEAVE_FOR_VANILLA
    }

    private ExplosionRestore() {}

    static Action decide(boolean restored) {
        return restored ? Action.CLEAR_BLOCK : Action.LEAVE_FOR_VANILLA;
    }
}
