package dev.fugu.tv.playback;

import dev.fugu.tv.config.TvPluginConfig;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Main-thread in-memory actor session + lease registry (design section 5.1,
 * transitions 1-3). Join creates a fresh server-issued {@code connectionId}
 * with zero DB writes; lease issuance synchronously revokes the previous
 * lease first (at most one active lease per player); the first revocation
 * edge submits exactly one epoch invalidation to the persistence sink
 * (normally the {@code tv-db-writer} in {@link TvPlaybackManager}).
 */
public final class TvActorSessionRegistry {

    /** One queued {@code INVALIDATE_ACTOR_EPOCH} fact for the writer FIFO. */
    public record InvalidatedEpoch(
            UUID actorUuid, String connectionId, long subscriptionGeneration, long newControlEpoch,
            String targetTvId, boolean watchAlong, long atMs) {}

    @FunctionalInterface
    public interface EpochInvalidationSink {
        void onInvalidated(InvalidatedEpoch epoch);
    }

    /** Mutable per-connection memory state; touched on the main thread only. */
    public static final class Session {
        private final UUID actorUuid;
        private final String connectionId;
        private long nextControlEpoch = 1L;
        private ActorMutationLease activeLease;
        private boolean watchAlong;

        private Session(UUID actorUuid, String connectionId) {
            this.actorUuid = actorUuid;
            this.connectionId = connectionId;
        }

        public UUID actorUuid() { return actorUuid; }
        public String connectionId() { return connectionId; }
        public long nextControlEpoch() { return nextControlEpoch; }
        public ActorMutationLease activeLease() { return activeLease; }
        public boolean watchAlong() { return watchAlong; }
        public void setWatchAlong(boolean watchAlong) { this.watchAlong = watchAlong; }
    }

    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private volatile EpochInvalidationSink sink = epoch -> {};
    private final LongSupplier clockMs;
    /** Move-invalidation boundary squared; wired from TvPluginConfig in production. */
    private volatile double controlRadiusSq = defaultControlRadiusSq();

    private static double defaultControlRadiusSq() {
        double blocks = TvPluginConfig.builder().build().interactionMaxControlRadiusBlocks();
        return blocks * blocks;
    }

    public TvActorSessionRegistry() {
        this(System::currentTimeMillis);
    }

    public TvActorSessionRegistry(LongSupplier clockMs) {
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
    }

    public void setInvalidationSink(EpochInvalidationSink sink) {
        this.sink = sink == null ? epoch -> {} : sink;
    }

    /** Sets the move-invalidation boundary from plugin config (blocks). */
    public void setControlRadiusBlocks(double blocks) {
        double sq = blocks * blocks;
        this.controlRadiusSq = sq > 0.0d && Double.isFinite(sq) ? sq : defaultControlRadiusSq();
    }

    public double controlRadiusSq() {
        return controlRadiusSq;
    }

    /** Transition 1: join. New connection id, epochs reset, no DB write. */
    public Session initOnJoin(UUID actorUuid) {
        Objects.requireNonNull(actorUuid, "actorUuid");
        Session fresh = new Session(actorUuid, UUID.randomUUID().toString());
        Session previous = sessions.put(actorUuid, fresh);
        if (previous != null && previous.activeLease != null && previous.activeLease.invalidate()) {
            // The replaced connection's lease is revoked: submit exactly one
            // epoch invalidation to the writer FIFO (strict DB match there).
            long newEpoch = previous.nextControlEpoch++;
            sink.onInvalidated(new InvalidatedEpoch(
                    actorUuid, previous.activeLease().connectionId,
                    previous.activeLease().subscriptionGeneration, newEpoch,
                    previous.activeLease().targetTvId, previous.watchAlong, clockMs.getAsLong()));
        }
        return fresh;
    }

    public Optional<Session> session(UUID actorUuid) {
        return actorUuid == null ? Optional.empty() : Optional.ofNullable(sessions.get(actorUuid));
    }

    public String connectionIdOf(UUID actorUuid) {
        return session(actorUuid).map(Session::connectionId).orElse("");
    }

    public Optional<ActorMutationLease> activeLease(UUID actorUuid) {
        return session(actorUuid)
                .map(Session::activeLease)
                .filter(ActorMutationLease::isActive);
    }

    public boolean isWatchAlong(UUID actorUuid) {
        return session(actorUuid).map(Session::watchAlong).orElse(false);
    }

    public void setWatchAlong(UUID actorUuid, boolean watchAlong) {
        session(actorUuid).ifPresent(s -> s.setWatchAlong(watchAlong));
    }

    /**
     * Transition 2: on-demand lease issuance after every main-thread entry
     * precondition passed. Any previous lease is synchronously revoked first.
     */
    public ActorMutationLease activateLease(UUID actorUuid, String targetTvId, long subscriptionGeneration,
            String worldName, double x, double y, double z) {
        Session session = session(actorUuid).orElseGet(() -> initOnJoin(actorUuid));
        ActorMutationLease old = session.activeLease;
        if (old != null && old.invalidate()) {
            // Lease replacement revokes the old lease first: submit exactly one
            // epoch invalidation (valid_for_control=0) to the writer FIFO before
            // the replacement lease exists, so FIFO order plus the strict DB
            // match in TvPlaybackManager can never resurrect the old session.
            long invalidationEpoch = session.nextControlEpoch++;
            sink.onInvalidated(new InvalidatedEpoch(
                    actorUuid, old.connectionId, old.subscriptionGeneration, invalidationEpoch,
                    old.targetTvId, session.watchAlong, clockMs.getAsLong()));
        }
        long epoch = session.nextControlEpoch++;
        ActorMutationLease lease = new ActorMutationLease(
                actorUuid, targetTvId, session.connectionId, subscriptionGeneration, epoch, worldName, x, y, z);
        session.activeLease = lease;
        return lease;
    }

    /**
     * Transition 3 (edge): revoke the active lease if present. Only the first
     * {@code true -> false} flip submits one epoch invalidation.
     *
     * @return true when this call was the revoking edge
     */
    public boolean invalidateLease(UUID actorUuid) {
        Session session = actorUuid == null ? null : sessions.get(actorUuid);
        if (session == null || session.activeLease == null) {
            return false;
        }
        ActorMutationLease lease = session.activeLease;
        if (!lease.invalidate()) {
            return false;
        }
        long newEpoch = session.nextControlEpoch++;
        sink.onInvalidated(new InvalidatedEpoch(
                actorUuid, lease.connectionId, lease.subscriptionGeneration, newEpoch,
                lease.targetTvId, session.watchAlong, clockMs.getAsLong()));
        return true;
    }

    /**
     * Memory-only lease revocation for shutdown drain: flips the in-memory
     * lease edge exactly like {@link #invalidateLease} but submits nothing to
     * the epoch-invalidation sink, so the persistence queue (and therefore the
     * DB) sees zero writes while draining.
     *
     * @return true when this call was the revoking edge
     */
    public boolean invalidateLeaseMemoryOnly(UUID actorUuid) {
        Session session = actorUuid == null ? null : sessions.get(actorUuid);
        if (session == null || session.activeLease == null) {
            return false;
        }
        return session.activeLease.invalidate();
    }

    /**
     * Memory-only revocation of every session's active lease (shutdown drain).
     * Iterates a snapshot of the registered actor ids; sessions without an
     * active lease are untouched and no sink/DB write is ever submitted.
     *
     * @return how many leases this call revoked
     */
    public int invalidateAllLeasesMemoryOnly() {
        int revoked = 0;
        for (UUID actorUuid : java.util.List.copyOf(sessions.keySet())) {
            if (invalidateLeaseMemoryOnly(actorUuid)) {
                revoked++;
            }
        }
        return revoked;
    }

    /** Quit/kick: revoke (edge submission included) and drop the session. */
    public boolean clearOnQuit(UUID actorUuid) {
        boolean revoked = invalidateLease(actorUuid);
        if (actorUuid != null) {
            sessions.remove(actorUuid);
        }
        return revoked;
    }

    /**
     * 12 m real-coordinate edge check for move/teleport events. The caller
     * supplies the already-observed from/to positions; a move with no real
     * coordinate change never revokes. Non-lease-holders never write.
     */
    public boolean onMoveEdge(UUID actorUuid, String fromWorld, double fromX, double fromY, double fromZ,
            String toWorld, double toX, double toY, double toZ) {
        boolean changed = !Objects.equals(fromWorld, toWorld)
                || fromX != toX || fromY != toY || fromZ != toZ;
        if (!changed) {
            return false;
        }
        return revokeIfOutside(actorUuid, toWorld, toX, toY, toZ);
    }

    public boolean onTeleportEdge(UUID actorUuid, String toWorld, double toX, double toY, double toZ) {
        return revokeIfOutside(actorUuid, toWorld, toX, toY, toZ);
    }

    private boolean revokeIfOutside(UUID actorUuid, String world, double x, double y, double z) {
        Session session = actorUuid == null ? null : sessions.get(actorUuid);
        if (session == null || session.activeLease == null || !session.activeLease.isActive()) {
            return false;
        }
        ActorMutationLease lease = session.activeLease;
        if (lease.distanceSquaredTo(world, x, y, z) > controlRadiusSq) {
            return invalidateLease(actorUuid);
        }
        return false;
    }
}
