package dev.fugu.rpg.tab;

import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Main-thread snapshot of the Jobs membership of online players.
 *
 * <p>TAB placeholders may run off the main thread and repeat many times per second, so
 * {@link #find} never calls Jobs, Bukkit, or any reflection. {@link JobsSnapshotService} replaces
 * the immutable map on the server thread once per configured cycle.
 */
public final class JobsTabCache {
    /** Why a snapshot is not trustworthy. */
    public enum ReadStatus {
        OK,
        /** The Jobs lookup failed for this player; show {@code ?}, not {@code —}. */
        FAILED,
        /** Jobs answered, but the {@code jobsr} check disagreed. Show "not determined". */
        UNCERTAIN
    }

    /** One player's cached Jobs answer. */
    public record Snapshot(List<JoinedJob> jobs, ReadStatus status, long updatedAtEpochMs) {
        public Snapshot {
            Objects.requireNonNull(status, "status");
            jobs = List.copyOf(jobs);
            if (updatedAtEpochMs < 0) {
                throw new IllegalArgumentException("updatedAtEpochMs must be >= 0");
            }
        }

        public static Snapshot ok(List<JoinedJob> jobs, long now) {
            return new Snapshot(jobs, ReadStatus.OK, now);
        }

        public static Snapshot failed(long now) {
            return new Snapshot(List.of(), ReadStatus.FAILED, now);
        }

        public static Snapshot uncertain(List<JoinedJob> jobs, long now) {
            return new Snapshot(jobs, ReadStatus.UNCERTAIN, now);
        }
    }

    private volatile Map<UUID, Snapshot> byTarget = Map.of();

    public synchronized void put(UUID targetId, Snapshot snapshot) {
        if (targetId == null || snapshot == null) {
            return;
        }
        Map<UUID, Snapshot> next = new HashMap<>(byTarget);
        next.put(targetId, snapshot);
        byTarget = Map.copyOf(next);
    }

    public synchronized void remove(UUID targetId) {
        if (targetId == null || !byTarget.containsKey(targetId)) {
            return;
        }
        Map<UUID, Snapshot> next = new HashMap<>(byTarget);
        next.remove(targetId);
        byTarget = Map.copyOf(next);
    }

    /** Replaces the whole map so readers keep seeing one complete cycle. */
    public synchronized void replaceAll(Map<UUID, Snapshot> next) {
        Objects.requireNonNull(next, "next");
        byTarget = Map.copyOf(next);
    }

    public synchronized void clear() {
        byTarget = Map.of();
    }

    /**
     * Returns only a snapshot that is still fresh. A missing entry or a stale timestamp is
     * {@code empty}, which callers must report as unknown rather than as "not joined".
     */
    public Optional<Snapshot> find(UUID targetId, long nowEpochMs, long ttlMillis) {
        if (targetId == null) {
            return Optional.empty();
        }
        if (ttlMillis < 0) {
            throw new IllegalArgumentException("ttlMillis must be >= 0");
        }
        Snapshot snapshot = byTarget.get(targetId);
        if (snapshot == null) {
            return Optional.empty();
        }
        long age = nowEpochMs - snapshot.updatedAtEpochMs();
        if (age < 0 || age > ttlMillis) {
            return Optional.empty();
        }
        return Optional.of(snapshot);
    }

    /** Diagnostics only. */
    public int size() {
        return byTarget.size();
    }
}
