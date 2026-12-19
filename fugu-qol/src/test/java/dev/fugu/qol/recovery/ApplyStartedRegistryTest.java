package dev.fugu.qol.recovery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ApplyStartedRegistryTest {

    @Test
    void markClearAndSnapshotAreConsistent() {
        ApplyStartedRegistry registry = new ApplyStartedRegistry();
        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        assertTrue(registry.snapshot().isEmpty());
        registry.markApplyStarted(a);
        registry.markApplyStarted(b);
        registry.markApplyStarted(a); // idempotent
        assertTrue(registry.hasApplyStarted(a));
        assertTrue(registry.isApplyStarted(b));
        assertEquals(Set.of(a, b), registry.snapshot());
        registry.clearApplyStarted(a);
        assertFalse(registry.hasApplyStarted(a));
        assertEquals(Set.of(b), registry.snapshot());
        registry.clearAll();
        assertTrue(registry.snapshot().isEmpty());
    }

    @Test
    void nullAndBlankIdsAreIgnored() {
        ApplyStartedRegistry registry = new ApplyStartedRegistry();
        registry.markApplyStarted(null);
        registry.markApplyStarted("  ");
        registry.clearApplyStarted(null);
        assertEquals(0, registry.size());
        assertFalse(registry.hasApplyStarted(null));
    }

    @Test
    void snapshotIsCopySafeUnderConcurrentMarks() throws Exception {
        ApplyStartedRegistry registry = new ApplyStartedRegistry();
        int threads = 8;
        int perThread = 250;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int t = 0; t < threads; t++) {
                int base = t;
                pool.submit(() -> {
                    for (int i = 0; i < perThread; i++) {
                        registry.markApplyStarted("op-" + base + "-" + i);
                    }
                    return null;
                });
            }
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(threads * perThread, registry.snapshot().size());
    }
}
