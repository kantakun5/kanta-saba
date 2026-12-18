package dev.fugu.api.skill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.skill.BulkMiningGuard.AcquireResult;
import dev.fugu.api.skill.BulkMiningGuard.AcquireStatus;
import dev.fugu.api.skill.BulkMiningGuard.Lease;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class BulkMiningGuardTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final Instant T0 = Instant.parse("2026-12-13T00:00:00Z");

    /** Mutable test clock; lives only in tests. */
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static BulkMiningGuard guard() {
        return BulkMiningGuard.create(Clock.fixed(T0, ZoneOffset.UTC));
    }

    @Test
    void exactlyThreeNestedTypes() {
        assertEquals(3, BulkMiningGuard.class.getDeclaredClasses().length);
    }

    @Test
    void sharedIsSameInstanceAndCreateIsIsolated() {
        assertSame(BulkMiningGuard.shared(), BulkMiningGuard.shared());
        BulkMiningGuard a = guard();
        BulkMiningGuard b = guard();
        AcquireResult fromA = a.tryAcquire(PLAYER, "op", 1L, 10, Duration.ofSeconds(30));
        assertEquals(AcquireStatus.ACQUIRED, fromA.status());
        assertEquals(AcquireStatus.ACQUIRED, b.tryAcquire(PLAYER, "op", 1L, 10, Duration.ofSeconds(30)).status());
    }

    @Test
    void acquireBuildsLeaseFromClock() {
        BulkMiningGuard guard = guard();
        AcquireResult result = guard.tryAcquire(PLAYER, "op-1", 3L, 24, Duration.ofSeconds(45));
        assertEquals(AcquireStatus.ACQUIRED, result.status());
        Lease lease = result.lease();
        assertEquals(PLAYER, lease.playerId());
        assertEquals("op-1", lease.operationId());
        assertEquals(3L, lease.generation());
        assertTrue(lease.token() >= 1);
        assertEquals(24, lease.maxBlocks());
        assertEquals(T0, lease.acquiredAt());
        assertEquals(T0.plusSeconds(45), lease.deadlineAt());
        assertEquals(24, guard.remainingBlocks(lease));
        assertEquals(lease, guard.currentLease(PLAYER).orElseThrow());
    }

    @Test
    void reentryForSamePlayerIsDeniedButOtherPlayerIsIndependent() {
        BulkMiningGuard guard = guard();
        assertEquals(
                AcquireStatus.ACQUIRED,
                guard.tryAcquire(PLAYER, "parent", 1L, 24, Duration.ofSeconds(30)).status());
        AcquireResult second = guard.tryAcquire(PLAYER, "child", 1L, 24, Duration.ofSeconds(30));
        assertEquals(AcquireStatus.ALREADY_ACTIVE, second.status());
        assertEquals(null, second.lease());
        assertEquals(
                AcquireStatus.ACQUIRED,
                guard.tryAcquire(OTHER, "other", 1L, 24, Duration.ofSeconds(30)).status());
    }

    @Test
    void consumeSharesOneParentBudgetAndNeverExceedsIt() {
        BulkMiningGuard guard = guard();
        Lease lease = guard.tryAcquire(PLAYER, "op", 1L, 10, Duration.ofSeconds(30)).lease();
        assertTrue(guard.tryConsume(lease, 4));
        assertEquals(6, guard.remainingBlocks(lease));
        assertTrue(guard.tryConsume(lease, 6));
        assertEquals(0, guard.remainingBlocks(lease));
        assertFalse(guard.tryConsume(lease, 1));
        assertFalse(guard.tryConsume(lease, 0));
        assertFalse(guard.tryConsume(lease, -3));
        assertFalse(guard.tryConsume(null, 1));
        assertEquals(0, guard.remainingBlocks(null));
    }

    @Test
    void releaseRequiresExactLeaseAndFreesOnlyThatLease() {
        BulkMiningGuard guard = guard();
        Lease first = guard.tryAcquire(PLAYER, "op-1", 1L, 10, Duration.ofSeconds(30)).lease();
        assertTrue(guard.release(first));
        assertFalse(guard.release(first));
        assertTrue(guard.currentLease(PLAYER).isEmpty());

        Lease second = guard.tryAcquire(PLAYER, "op-2", 1L, 10, Duration.ofSeconds(30)).lease();
        assertTrue(second.token() > first.token());
        // A stale lease must not clear the current owner's lease.
        assertFalse(guard.release(first));
        assertTrue(guard.currentLease(PLAYER).isPresent());
        assertEquals(second, guard.currentLease(PLAYER).orElseThrow());
        assertFalse(guard.release(null));
        assertTrue(guard.release(second));
    }

    @Test
    void expiryRequestsAbortButDoesNotFreeTheSlot() {
        MutableClock clock = new MutableClock(T0);
        BulkMiningGuard guard = BulkMiningGuard.create(clock);
        Lease lease = guard.tryAcquire(PLAYER, "op", 1L, 10, Duration.ofSeconds(10)).lease();
        assertFalse(guard.isAbortRequested(lease));
        clock.advance(Duration.ofSeconds(10));
        assertTrue(guard.isAbortRequested(lease));
        assertFalse(guard.tryConsume(lease, 1));
        // Still held: reentry denied and current lease retained until exact release.
        assertEquals(lease, guard.currentLease(PLAYER).orElseThrow());
        assertEquals(
                AcquireStatus.ALREADY_ACTIVE,
                guard.tryAcquire(PLAYER, "op-2", 1L, 10, Duration.ofSeconds(10)).status());
        assertTrue(guard.release(lease));
        assertEquals(
                AcquireStatus.ACQUIRED,
                guard.tryAcquire(PLAYER, "op-2", 1L, 10, Duration.ofSeconds(10)).status());
    }

    @Test
    void invalidArgumentsReturnInvalidArgument() {
        BulkMiningGuard guard = guard();
        assertEquals(
                AcquireStatus.INVALID_ARGUMENT,
                guard.tryAcquire(null, "op", 1L, 10, Duration.ofSeconds(1)).status());
        assertEquals(
                AcquireStatus.INVALID_ARGUMENT,
                guard.tryAcquire(PLAYER, "", 1L, 10, Duration.ofSeconds(1)).status());
        assertEquals(
                AcquireStatus.INVALID_ARGUMENT,
                guard.tryAcquire(PLAYER, "op", -1L, 10, Duration.ofSeconds(1)).status());
        assertEquals(
                AcquireStatus.INVALID_ARGUMENT,
                guard.tryAcquire(PLAYER, "op", 1L, 0, Duration.ofSeconds(1)).status());
        assertEquals(
                AcquireStatus.INVALID_ARGUMENT,
                guard.tryAcquire(PLAYER, "op", 1L, 10, Duration.ZERO).status());
        assertEquals(
                AcquireStatus.INVALID_ARGUMENT,
                guard.tryAcquire(PLAYER, "op", 1L, 10, Duration.ofSeconds(-1)).status());
        assertEquals(
                AcquireStatus.INVALID_ARGUMENT,
                guard.tryAcquire(PLAYER, "op", 1L, 10, null).status());
        assertTrue(guard.currentLease(PLAYER).isEmpty());
        assertTrue(guard.currentLease(null).isEmpty());
        assertThrows(NullPointerException.class, () -> BulkMiningGuard.create(null));
    }

    @Test
    void leaseAndResultInvariants() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new Lease(PLAYER, "op", 1L, 0L, 10, T0, T0.plusSeconds(1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new Lease(PLAYER, "", 1L, 1L, 10, T0, T0.plusSeconds(1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new Lease(PLAYER, "op", -1L, 1L, 10, T0, T0.plusSeconds(1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new Lease(PLAYER, "op", 1L, 1L, 0, T0, T0.plusSeconds(1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new Lease(PLAYER, "op", 1L, 1L, 10, T0, T0));
        Lease lease = new Lease(PLAYER, "op", 1L, 1L, 10, T0, T0.plusSeconds(1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new AcquireResult(AcquireStatus.ALREADY_ACTIVE, lease));
        assertThrows(
                NullPointerException.class, () -> new AcquireResult(AcquireStatus.ACQUIRED, null));
        assertThrows(
                IllegalArgumentException.class, () -> AcquireResult.denied(AcquireStatus.ACQUIRED));
        assertEquals(AcquireStatus.ALREADY_ACTIVE, AcquireResult.denied(AcquireStatus.ALREADY_ACTIVE).status());
        assertEquals(
                AcquireStatus.ACQUIRED, AcquireResult.acquired(lease).status());
    }

    @Test
    void concurrentAcquireAllowsExactlyOneWinner() throws Exception {
        BulkMiningGuard guard = guard();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<AcquireStatus>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(
                        pool.submit(
                                () -> {
                                    start.await();
                                    return guard
                                            .tryAcquire(
                                                    PLAYER, "op", 1L, 10, Duration.ofSeconds(30))
                                            .status();
                                }));
            }
            start.countDown();
            long acquired = 0;
            for (Future<AcquireStatus> future : futures) {
                if (future.get() == AcquireStatus.ACQUIRED) {
                    acquired++;
                }
            }
            assertEquals(1, acquired);
        } finally {
            pool.shutdownNow();
        }
    }
}
