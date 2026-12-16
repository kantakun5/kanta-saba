package dev.fugu.api.skill;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * JVM-wide reentry guard for bulk/chained mining-style operations (pure Java).
 *
 * <p>At most one parent operation may hold a lease per player. Derived child operations never
 * acquire a new lease and never restart the budget: they consume from the parent lease's
 * remaining blocks via {@link #tryConsume}. Passing the deadline only requests abort ({@link
 * #isAbortRequested}); the slot is never freed early — it stays held until the exact lease is
 * released with {@link #release}, which removes only that lease (token/record match), never
 * another owner's lease.
 */
public final class BulkMiningGuard {

    /** Outcome of {@link #tryAcquire}. */
    public enum AcquireStatus {
        ACQUIRED,
        ALREADY_ACTIVE,
        INVALID_ARGUMENT
    }

    /**
     * Immutable parent-operation lease. {@code token} is unique per guard instance; equality of
     * the whole record is the release match (the {@code active.remove(playerId, expectedLease)}
     * equivalent), so callers must release the exact lease returned by {@link #tryAcquire}.
     */
    public record Lease(
            UUID playerId,
            String operationId,
            long generation,
            long token,
            int maxBlocks,
            Instant acquiredAt,
            Instant deadlineAt) {
        public Lease {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(operationId, "operationId");
            if (operationId.isEmpty()) {
                throw new IllegalArgumentException("operationId must be non-empty");
            }
            if (generation < 0) {
                throw new IllegalArgumentException("generation must be >= 0: " + generation);
            }
            if (token < 1) {
                throw new IllegalArgumentException("token must be >= 1: " + token);
            }
            if (maxBlocks < 1) {
                throw new IllegalArgumentException("maxBlocks must be >= 1: " + maxBlocks);
            }
            Objects.requireNonNull(acquiredAt, "acquiredAt");
            Objects.requireNonNull(deadlineAt, "deadlineAt");
            if (!deadlineAt.isAfter(acquiredAt)) {
                throw new IllegalArgumentException("deadlineAt must be after acquiredAt");
            }
        }
    }

    /** Acquisition result; {@code lease} is non-null exactly when status is {@code ACQUIRED}. */
    public record AcquireResult(AcquireStatus status, Lease lease) {
        public AcquireResult {
            Objects.requireNonNull(status, "status");
            if (status == AcquireStatus.ACQUIRED) {
                Objects.requireNonNull(lease, "lease");
            } else if (lease != null) {
                throw new IllegalArgumentException("lease must be null unless status is ACQUIRED");
            }
        }

        public static AcquireResult acquired(Lease lease) {
            return new AcquireResult(AcquireStatus.ACQUIRED, Objects.requireNonNull(lease, "lease"));
        }

        public static AcquireResult denied(AcquireStatus status) {
            Objects.requireNonNull(status, "status");
            if (status == AcquireStatus.ACQUIRED) {
                throw new IllegalArgumentException("denied status must not be ACQUIRED");
            }
            return new AcquireResult(status, null);
        }
    }

    private static final BulkMiningGuard SHARED = new BulkMiningGuard(Clock.systemUTC());

    private final Clock clock;
    private final AtomicLong tokenSequence = new AtomicLong(0L);
    private final Map<UUID, Lease> active = new HashMap<>();
    private final Map<UUID, Integer> remainingByPlayer = new HashMap<>();

    private BulkMiningGuard(Clock clock) {
        this.clock = clock;
    }

    /** The JVM-shared guard instance used by every entry point. */
    public static BulkMiningGuard shared() {
        return SHARED;
    }

    /** Creates an isolated guard (tests). */
    public static BulkMiningGuard create(Clock clock) {
        return new BulkMiningGuard(Objects.requireNonNull(clock, "clock"));
    }

    /**
     * Tries to acquire the parent-operation lease for {@code playerId}. A second acquisition for
     * the same player — including a derived child operation — is denied with {@link
     * AcquireStatus#ALREADY_ACTIVE}; derived work must consume the existing lease instead.
     * Invalid arguments (null player, empty operation id, negative generation, non-positive
     * budget or TTL) yield {@link AcquireStatus#INVALID_ARGUMENT} rather than an exception.
     */
    public synchronized AcquireResult tryAcquire(
            UUID playerId, String operationId, long generation, int maxBlocks, Duration ttl) {
        if (playerId == null
                || operationId == null
                || operationId.isEmpty()
                || generation < 0
                || maxBlocks < 1
                || ttl == null
                || ttl.isNegative()
                || ttl.isZero()) {
            return AcquireResult.denied(AcquireStatus.INVALID_ARGUMENT);
        }
        if (active.containsKey(playerId)) {
            return AcquireResult.denied(AcquireStatus.ALREADY_ACTIVE);
        }
        Instant acquiredAt = clock.instant();
        Instant deadlineAt;
        try {
            deadlineAt = acquiredAt.plus(ttl);
        } catch (DateTimeException | ArithmeticException e) {
            return AcquireResult.denied(AcquireStatus.INVALID_ARGUMENT);
        }
        Lease lease =
                new Lease(
                        playerId,
                        operationId,
                        generation,
                        tokenSequence.incrementAndGet(),
                        maxBlocks,
                        acquiredAt,
                        deadlineAt);
        active.put(playerId, lease);
        remainingByPlayer.put(playerId, maxBlocks);
        return AcquireResult.acquired(lease);
    }

    /**
     * Consumes {@code blocks} from the parent lease budget. Fails (consuming nothing) when the
     * lease is not the player's current lease, when the budget is insufficient, or when the
     * deadline has passed (abort requested). The parent budget is shared by all derived children;
     * it is never refreshed per child.
     */
    public synchronized boolean tryConsume(Lease lease, int blocks) {
        if (lease == null || blocks < 1) {
            return false;
        }
        Lease current = active.get(lease.playerId());
        if (current == null || !current.equals(lease)) {
            return false;
        }
        if (!clock.instant().isBefore(current.deadlineAt())) {
            return false;
        }
        int remaining = remainingByPlayer.getOrDefault(lease.playerId(), 0);
        if (remaining < blocks) {
            return false;
        }
        remainingByPlayer.put(lease.playerId(), remaining - blocks);
        return true;
    }

    /** Remaining blocks of the current lease, or {@code 0} when {@code lease} is not current. */
    public synchronized int remainingBlocks(Lease lease) {
        if (lease == null) {
            return 0;
        }
        Lease current = active.get(lease.playerId());
        if (current == null || !current.equals(lease)) {
            return 0;
        }
        return remainingByPlayer.getOrDefault(lease.playerId(), 0);
    }

    /** The player's current lease, if any. An expired lease is still current until released. */
    public synchronized Optional<Lease> currentLease(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(active.get(playerId));
    }

    /**
     * Whether {@code lease}'s deadline has been reached. This is an abort request only: the
     * lease remains held (and the player blocked) until {@link #release} is called with it.
     */
    public boolean isAbortRequested(Lease lease) {
        return lease != null && !clock.instant().isBefore(lease.deadlineAt());
    }

    /**
     * Releases exactly {@code lease} when it is still the player's current lease. Any other
     * lease (stale, foreign or null) releases nothing and returns {@code false}.
     */
    public synchronized boolean release(Lease lease) {
        if (lease == null) {
            return false;
        }
        Lease current = active.get(lease.playerId());
        if (current == null || !current.equals(lease)) {
            return false;
        }
        active.remove(lease.playerId());
        remainingByPlayer.remove(lease.playerId());
        return true;
    }
}
