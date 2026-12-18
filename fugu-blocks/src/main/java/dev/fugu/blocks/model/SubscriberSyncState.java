package dev.fugu.blocks.model;

/**
 * Per-subscriber chunk sync state (B-233b design 5.4). Only {@link #ACTIVE} may receive
 * normal {@code FBD1} deltas; {@link #AWAITING_RECOVERY_ACK} withholds normal deltas
 * until the point-1 {@code chunk_sync_ack} confirms the applied full image, and the two
 * suspended states stop that subscriber's deltas entirely (other subscribers and the
 * shared {@code chunkGen} are never moved by one subscriber's state).
 */
public enum SubscriberSyncState {
    ACTIVE,
    AWAITING_RECOVERY_ACK,
    SYNC_SUSPENDED_CAPABILITY_REQUIRED,
    SYNC_SUSPENDED_UNRECOVERABLE;

    public boolean isActive() {
        return this == ACTIVE;
    }

    public boolean allowsNormalDeltas() {
        return this == ACTIVE;
    }

    public boolean isSuspended() {
        return this == SYNC_SUSPENDED_CAPABILITY_REQUIRED || this == SYNC_SUSPENDED_UNRECOVERABLE;
    }
}
