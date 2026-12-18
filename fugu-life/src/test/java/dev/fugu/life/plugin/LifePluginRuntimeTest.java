package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** P1 fix: bounded DB executor rejects on saturation and shuts down idempotently. */
class LifePluginRuntimeTest {

    @Test
    void boundedExecutorRejectsWhenQueueIsFullWithoutThrowing() throws Exception {
        BukkitLifePluginRuntime runtime = new BukkitLifePluginRuntime(null, 1);
        try {
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger ran = new AtomicInteger(0);
            assertTrue(runtime.submitDbTask(() -> {
                started.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                ran.incrementAndGet();
            }));
            assertTrue(started.await(10, TimeUnit.SECONDS));
            // One running + capacity 1 queued: the next submission is rejected.
            assertTrue(runtime.submitDbTask(() -> ran.incrementAndGet()));
            assertFalse(runtime.submitDbTask(() -> ran.incrementAndGet()));
            release.countDown();
        } finally {
            runtime.shutdown();
        }
        runtime.shutdown();
        assertTrue(runtime.isShutdown());
        assertFalse(runtime.submitDbTask(() -> {
        }));
    }

    @Test
    void directRuntimeRunsInlineAndShutdownIsIdempotent() {
        DirectLifePluginRuntime runtime = new DirectLifePluginRuntime();
        AtomicInteger ran = new AtomicInteger(0);
        assertTrue(runtime.submitDbTask(() -> ran.incrementAndGet()));
        runtime.runOnMain(() -> ran.incrementAndGet());
        assertEquals(2, ran.get());
        runtime.shutdown();
        runtime.shutdown();
        assertTrue(runtime.isShutdown());
        assertFalse(runtime.submitDbTask(() -> ran.incrementAndGet()));
        assertEquals(2, ran.get());
    }
}
