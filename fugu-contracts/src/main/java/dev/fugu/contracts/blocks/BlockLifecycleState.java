package dev.fugu.contracts.blocks;

public enum BlockLifecycleState {
    ACTIVE,
    DELETED_TOMBSTONE;

    public boolean isDeletedTombstone() {
        return this == DELETED_TOMBSTONE;
    }
}
