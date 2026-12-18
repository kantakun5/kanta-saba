package dev.fugu.tv.playback;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Target-TV-bound, revocable actor mutation lease (design section 5.1).
 * A lease is issued on the Paper main thread only after every entry
 * precondition passed; {@code tv-db-writer} re-checks {@link #active} twice
 * (before {@code BEGIN IMMEDIATE} and again immediately before the update)
 * and the second passing check is the single linearization point.
 *
 * <p>At most one lease with {@code active == true} exists per player at any
 * moment (the registry synchronously revokes the old lease before issuing a
 * replacement). Revocation is a one-way edge: only the first
 * {@code true -> false} transition submits one {@code INVALIDATE_ACTOR_EPOCH}.</p>
 */
public final class ActorMutationLease {

    public final UUID actorUuid;
    public final String targetTvId;
    public final String connectionId;
    public final long subscriptionGeneration;
    public final long controlEpoch;
    /** Target anchor (TV footprint center) captured at issuance on the main thread. */
    public final String worldName;
    public final double x;
    public final double y;
    public final double z;
    /** The single mutable bit; read on the writer thread, flipped on the main thread. */
    public final AtomicBoolean active = new AtomicBoolean(true);

    public ActorMutationLease(UUID actorUuid, String targetTvId, String connectionId,
            long subscriptionGeneration, long controlEpoch, String worldName, double x, double y, double z) {
        this.actorUuid = actorUuid;
        this.targetTvId = targetTvId;
        this.connectionId = connectionId == null ? "" : connectionId;
        this.subscriptionGeneration = subscriptionGeneration;
        this.controlEpoch = controlEpoch;
        this.worldName = worldName == null ? "" : worldName;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public boolean isActive() {
        return active.get();
    }

    /** @return true only for the first caller that flips the edge. */
    public boolean invalidate() {
        return active.compareAndSet(true, false);
    }

    public double distanceSquaredTo(String otherWorld, double otherX, double otherY, double otherZ) {
        if (otherWorld == null || !otherWorld.equals(worldName)) {
            return Double.POSITIVE_INFINITY;
        }
        double dx = otherX - x;
        double dy = otherY - y;
        double dz = otherZ - z;
        return dx * dx + dy * dy + dz * dz;
    }
}
