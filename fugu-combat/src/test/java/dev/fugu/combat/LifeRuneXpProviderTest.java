package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.LifeRuneXpSpi;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

final class LifeRuneXpProviderTest {

    /** Recording sink; {@code onlinePlayers} decides the online/offline path. */
    private static final class RecordingSink implements LifeRuneXpProvider.Sink {
        final Set<UUID> onlinePlayers = ConcurrentHashMap.newKeySet();
        final AtomicInteger onlineCalls = new AtomicInteger();
        final AtomicInteger offlineCalls = new AtomicInteger();
        final AtomicLong onlineTotal = new AtomicLong();
        final AtomicLong offlineTotal = new AtomicLong();
        volatile boolean throwOnIsOnline;
        volatile boolean throwOnGrant;

        @Override
        public boolean isOnline(UUID playerId) {
            if (throwOnIsOnline) {
                throw new IllegalStateException("isOnline boom");
            }
            return onlinePlayers.contains(playerId);
        }

        @Override
        public void grantOnline(UUID playerId, long amount) {
            onlineCalls.incrementAndGet();
            onlineTotal.addAndGet(amount);
            if (throwOnGrant) {
                throw new IllegalStateException("grantOnline boom");
            }
        }

        @Override
        public void grantOffline(UUID playerId, long amount) {
            offlineCalls.incrementAndGet();
            offlineTotal.addAndGet(amount);
            if (throwOnGrant) {
                throw new IllegalStateException("grantOffline boom");
            }
        }

        int totalCalls() {
            return onlineCalls.get() + offlineCalls.get();
        }
    }

    @Test
    void grantsOfflineWhenPlayerIsNotOnline() {
        RecordingSink sink = new RecordingSink();
        LifeRuneXpSpi provider = new LifeRuneXpProvider(sink);
        UUID player = UUID.randomUUID();

        provider.grantLifeRuneXp(player, 30L, "life_quest", "life_quest:2026-12-18:0");

        assertEquals(0, sink.onlineCalls.get());
        assertEquals(1, sink.offlineCalls.get());
        assertEquals(30L, sink.offlineTotal.get());
    }

    @Test
    void grantsOnlineWhenPlayerIsOnline() {
        RecordingSink sink = new RecordingSink();
        UUID player = UUID.randomUUID();
        sink.onlinePlayers.add(player);
        LifeRuneXpProvider provider = new LifeRuneXpProvider(sink);

        provider.grantLifeRuneXp(player, 12L, "life_quest", "op-online");

        assertEquals(1, sink.onlineCalls.get());
        assertEquals(12L, sink.onlineTotal.get());
        assertEquals(0, sink.offlineCalls.get());
    }

    @Test
    void sameOperationIdIsDeduplicatedForSamePlayer() {
        RecordingSink sink = new RecordingSink();
        LifeRuneXpProvider provider = new LifeRuneXpProvider(sink);
        UUID player = UUID.randomUUID();

        provider.grantLifeRuneXp(player, 10L, "life_quest", "op-1");
        provider.grantLifeRuneXp(player, 10L, "life_quest", "op-1");
        provider.grantLifeRuneXp(player, 99L, "life_quest", "op-1");

        assertEquals(1, sink.totalCalls());
        assertEquals(10L, sink.offlineTotal.get());
    }

    @Test
    void differentOperationIdAndDifferentPlayerEachGrant() {
        RecordingSink sink = new RecordingSink();
        LifeRuneXpProvider provider = new LifeRuneXpProvider(sink);
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        provider.grantLifeRuneXp(player, 10L, "life_quest", "op-1");
        provider.grantLifeRuneXp(player, 20L, "life_quest", "op-2");
        // Same operationId under a different player is a different deduplication key.
        provider.grantLifeRuneXp(other, 5L, "life_quest", "op-1");

        assertEquals(3, sink.totalCalls());
        assertEquals(35L, sink.offlineTotal.get());
    }

    @Test
    void invalidArgumentsAreIgnoredWithoutThrowing() {
        RecordingSink sink = new RecordingSink();
        LifeRuneXpProvider provider = new LifeRuneXpProvider(sink);
        UUID player = UUID.randomUUID();

        assertDoesNotThrow(
                () -> {
                    provider.grantLifeRuneXp(null, 10L, "life_quest", "op-1");
                    provider.grantLifeRuneXp(player, 10L, "life_quest", null);
                    provider.grantLifeRuneXp(player, 10L, "life_quest", "");
                    provider.grantLifeRuneXp(player, 10L, "life_quest", "   ");
                    provider.grantLifeRuneXp(player, 0L, "life_quest", "op-zero");
                    provider.grantLifeRuneXp(player, -5L, "life_quest", "op-negative");
                });

        assertEquals(0, sink.totalCalls());
    }

    @Test
    void nullSourceKeyStillGrants() {
        RecordingSink sink = new RecordingSink();
        LifeRuneXpProvider provider = new LifeRuneXpProvider(sink);

        provider.grantLifeRuneXp(UUID.randomUUID(), 7L, null, "op-null-source");

        assertEquals(1, sink.totalCalls());
        assertEquals(7L, sink.offlineTotal.get());
    }

    @Test
    void sinkFailuresNeverPropagate() {
        RecordingSink sink = new RecordingSink();
        LifeRuneXpProvider provider = new LifeRuneXpProvider(sink);
        UUID player = UUID.randomUUID();
        sink.onlinePlayers.add(player);

        sink.throwOnGrant = true;
        assertDoesNotThrow(
                () -> provider.grantLifeRuneXp(player, 10L, "life_quest", "op-boom-grant"));

        sink.throwOnGrant = false;
        sink.throwOnIsOnline = true;
        assertDoesNotThrow(
                () -> provider.grantLifeRuneXp(player, 10L, "life_quest", "op-boom-is-online"));
    }

    @Test
    void concurrentDuplicateCallsGrantExactlyOnce() throws Exception {
        RecordingSink sink = new RecordingSink();
        LifeRuneXpProvider provider = new LifeRuneXpProvider(sink);
        UUID player = UUID.randomUUID();
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(
                        () -> {
                            ready.countDown();
                            try {
                                start.await();
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                            }
                            provider.grantLifeRuneXp(player, 10L, "life_quest", "op-concurrent");
                            return null;
                        });
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, sink.totalCalls());
        assertEquals(10L, sink.offlineTotal.get());
    }

    @Test
    void dedupMemoryIsBoundedAndEvictsOldest() {
        RecordingSink sink = new RecordingSink();
        LifeRuneXpProvider provider = new LifeRuneXpProvider(sink, 2);
        UUID player = UUID.randomUUID();

        provider.grantLifeRuneXp(player, 1L, "life_quest", "op-oldest");
        provider.grantLifeRuneXp(player, 1L, "life_quest", "op-2");
        provider.grantLifeRuneXp(player, 1L, "life_quest", "op-3"); // evicts op-oldest
        assertEquals(3, sink.totalCalls());

        // op-oldest was evicted, so it is granted again; op-3 is still remembered.
        provider.grantLifeRuneXp(player, 1L, "life_quest", "op-oldest");
        assertEquals(4, sink.totalCalls());
        provider.grantLifeRuneXp(player, 1L, "life_quest", "op-3");
        assertEquals(4, sink.totalCalls());
    }

    @Test
    void publicConstructorWithNullTreeServiceNeverThrows() {
        LifeRuneXpProvider provider = new LifeRuneXpProvider((CombatTreeService) null);

        assertDoesNotThrow(
                () ->
                        provider.grantLifeRuneXp(
                                UUID.randomUUID(), 10L, "life_quest", "op-null-tree"));
    }
}
