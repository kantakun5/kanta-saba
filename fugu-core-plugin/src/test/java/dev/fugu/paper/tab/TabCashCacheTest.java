package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** R7: a lost background read must not leave every target on "not loaded" forever. */
class TabCashCacheTest {
    private static final UUID A = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final long TTL = 5_000L;

    private final AtomicLong clock = new AtomicLong(1_700_000_000_000L);

    @Test
    void pendingIsNotTheSameAsFailed() {
        AtomicInteger reads = new AtomicInteger();
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            reads.incrementAndGet();
                            return OptionalLong.empty();
                        },
                        TTL,
                        TTL,
                        clock::get,
                        Runnable::run);
        assertEquals(TabCashCache.Status.PENDING, cache.read(A).status());
        assertEquals(TabCashCache.Status.FAILED, cache.read(A).status());
        assertEquals(1, reads.get());
        assertTrue(cache.describe().contains("failures=1"));
    }

    @Test
    void aValueIsReturnedUntilTheTtlExpires() {
        TabCashCache cache =
                new TabCashCache(id -> OptionalLong.of(50L), TTL, TTL, clock::get, Runnable::run);
        assertEquals(TabCashCache.Status.PENDING, cache.read(A).status());
        TabCashCache.Read read = cache.read(A);
        assertEquals(TabCashCache.Status.VALUE, read.status());
        assertEquals(50L, read.value().amountMinor());
        clock.addAndGet(TTL + 1);
        // R9: an expired value is still the last known balance; it refreshes in the background
        // instead of turning the detail into "not loaded".
        TabCashCache.Read stale = cache.read(A);
        assertEquals(TabCashCache.Status.VALUE, stale.status());
        assertEquals(50L, stale.value().amountMinor());
        assertTrue(cache.describe().contains("withValue=1"));
    }

    @Test
    void aLostRefreshIsRetriedAfterTheTimeoutInsteadOfStayingPending() {
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger dropped = new AtomicInteger();
        java.util.concurrent.Executor flaky =
                task -> {
                    if (dropped.getAndIncrement() == 0) {
                        return;
                    }
                    task.run();
                };
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            reads.incrementAndGet();
                            return OptionalLong.of(77L);
                        },
                        TTL,
                        TTL,
                        clock::get,
                        flaky);
        assertEquals(TabCashCache.Status.PENDING, cache.read(A).status());
        clock.addAndGet(TabCashCache.LOADING_TIMEOUT_MS - 1);
        assertEquals(TabCashCache.Status.PENDING, cache.read(A).status(), "still within the deadline");
        clock.addAndGet(2);
        assertEquals(TabCashCache.Status.PENDING, cache.read(A).status(), "lost read is re-queued");
        assertEquals(TabCashCache.Status.VALUE, cache.read(A).status());
        assertEquals(1, reads.get(), "the dropped task never reached the reader");
        assertTrue(cache.describe().contains("expired=1"));
    }

    @Test
    void anErrorFromTheReaderFailsTheEntryInsteadOfLeavingItPending() {
        AtomicInteger calls = new AtomicInteger();
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            if (calls.getAndIncrement() == 0) {
                                throw new IllegalStateException("boom");
                            }
                            return OptionalLong.of(1L);
                        },
                        TTL,
                        TTL,
                        clock::get,
                        Runnable::run);
        assertEquals(TabCashCache.Status.PENDING, cache.read(A).status());
        assertEquals(TabCashCache.Status.FAILED, cache.read(A).status());
        clock.addAndGet(TTL + 1);
        assertEquals(TabCashCache.Status.PENDING, cache.read(A).status());
        assertEquals(1L, cache.read(A).value().amountMinor());
    }

    @Test
    void aRejectedExecutorFailsInsteadOfStayingPending() {
        TabCashCache cache =
                new TabCashCache(
                        id -> OptionalLong.of(1L),
                        TTL,
                        TTL,
                        clock::get,
                        task -> {
                            throw new java.util.concurrent.RejectedExecutionException("shutdown");
                        });
        assertEquals(TabCashCache.Status.PENDING, cache.read(A).status());
        assertEquals(TabCashCache.Status.FAILED, cache.read(A).status());
    }

    @Test
    void invalidateDropsTheValueSoTheOptInRefetches() {
        AtomicInteger reads = new AtomicInteger();
        AtomicLong amount = new AtomicLong(100L);
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            reads.incrementAndGet();
                            return OptionalLong.of(amount.get());
                        },
                        TTL,
                        TTL,
                        clock::get,
                        Runnable::run);
        cache.read(A);
        assertEquals(100L, cache.read(A).value().amountMinor());
        amount.set(250L);
        cache.invalidate(A);
        assertEquals(TabCashCache.Status.PENDING, cache.read(A).status());
        assertEquals(250L, cache.read(A).value().amountMinor());
        assertEquals(2, reads.get());
    }

    @Test
    void aCommitRefreshKeepsTheOldAmountUntilTheNewOneArrives() {
        AtomicLong amount = new AtomicLong(100L);
        java.util.concurrent.atomic.AtomicInteger calls =
                new java.util.concurrent.atomic.AtomicInteger();
        // Runs the read later, like the real background thread.
        java.util.Queue<Runnable> queued = new java.util.ArrayDeque<>();
        TabCashCache cache =
                new TabCashCache(
                        id -> {
                            calls.incrementAndGet();
                            return OptionalLong.of(amount.get());
                        },
                        TTL,
                        TTL,
                        clock::get,
                        queued::add);
        cache.read(A); // queue fetch #1
        queued.poll().run();
        assertEquals(100L, cache.read(A).value().amountMinor());

        amount.set(250L);
        cache.refresh(A); // commit notification
        TabCashCache.Read during = cache.read(A);
        assertEquals(TabCashCache.Status.VALUE, during.status(), "old value kept while refreshing");
        assertEquals(100L, during.value().amountMinor());
        queued.poll().run();
        assertEquals(250L, cache.read(A).value().amountMinor());
    }

    @Test
    void refreshForcesEvenWhenTheValueIsStillFresh() {
        AtomicLong amount = new AtomicLong(1L);
        TabCashCache cache =
                new TabCashCache(id -> OptionalLong.of(amount.get()), TTL, TTL, clock::get, Runnable::run);
        cache.read(A);
        assertEquals(1L, cache.read(A).value().amountMinor());
        amount.set(2L);
        cache.refresh(A);
        assertEquals(2L, cache.read(A).value().amountMinor(), "a commit must not wait for the TTL");
    }

    @Test
    void clearDropsEverything() {
        TabCashCache cache =
                new TabCashCache(id -> OptionalLong.of(1L), TTL, TTL, clock::get, Runnable::run);
        cache.read(A);
        cache.read(A);
        assertEquals(1, cache.size());
        cache.clear();
        assertEquals(0, cache.size());
        assertFalse(cache.get(A).isPresent());
    }
}
