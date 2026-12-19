package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class AxMinionPlatformGateTest {

    private static AxMinionPlatform platformWithQueue(List<Runnable> queue) {
        AxMinionPlatform platform = new AxMinionPlatform(Logger.getLogger("test-gate"), () -> true, () -> true);
        platform.setQueueSubmitterForTest(queue::add);
        return platform;
    }

    @Test
    void submitApplyRunsBodyWhenDrained() {
        ArrayList<Runnable> queue = new ArrayList<>();
        AxMinionPlatform platform = platformWithQueue(queue);
        AtomicBoolean ran = new AtomicBoolean();
        assertTrue(platform.submitApply(() -> ran.set(true)));
        assertFalse(ran.get());
        queue.forEach(Runnable::run);
        assertTrue(ran.get());
    }

    @Test
    void queuedTaskAfterGateCloseWritesNothing() {
        ArrayList<Runnable> queue = new ArrayList<>();
        AxMinionPlatform platform = platformWithQueue(queue);
        AtomicBoolean ran = new AtomicBoolean();
        assertTrue(platform.submitApply(() -> ran.set(true)));
        platform.closeGateAndAwait();
        queue.forEach(Runnable::run);
        assertFalse(ran.get(), "epoch-changed task must not run its body");
        assertFalse(platform.submitApply(() -> ran.set(true)));
    }

    @Test
    void closeGateAndAwaitWaitsForRunningTaskWithoutTimeout() throws Exception {
        ArrayList<Runnable> queue = new ArrayList<>();
        AxMinionPlatform platform = platformWithQueue(queue);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean finished = new AtomicBoolean();
        assertTrue(
                platform.submitApply(
                        () -> {
                            entered.countDown();
                            try {
                                release.await(5, TimeUnit.SECONDS);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            finished.set(true);
                        }));
        Thread drainer = new Thread(() -> queue.forEach(Runnable::run), "drainer");
        drainer.start();
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        AtomicBoolean closeReturned = new AtomicBoolean();
        Thread closer =
                new Thread(
                        () -> {
                            platform.closeGateAndAwait();
                            closeReturned.set(true);
                        },
                        "closer");
        closer.start();
        Thread.sleep(250L);
        assertFalse(closeReturned.get(), "stop barrier must wait for the running apply task");
        release.countDown();
        closer.join(3_000L);
        drainer.join(3_000L);
        assertTrue(closeReturned.get());
        assertTrue(finished.get());
    }

    @Test
    void reloadCommandMatchingIsExactWord() {
        assertTrue(AxReloadListener.isReloadCommand("/axminions reload"));
        assertTrue(AxReloadListener.isReloadCommand("/AXMINIONS RELOAD"));
        assertTrue(AxReloadListener.isReloadCommand("  /axminions reload confirm  "));
        assertFalse(AxReloadListener.isReloadCommand("/axminions reloadx"));
        assertFalse(AxReloadListener.isReloadCommand("/axminions reloadall"));
        assertFalse(AxReloadListener.isReloadCommand("/axminions"));
        assertFalse(AxReloadListener.isReloadCommand(null));
    }

    @Test
    void reopenGateAllowsNewWorkButEpochStaysMonotonic() {
        ArrayList<Runnable> queue = new ArrayList<>();
        AxMinionPlatform platform = platformWithQueue(queue);
        long firstEpoch = platform.applyEpoch();
        platform.closeGateAndAwait();
        assertEquals(firstEpoch + 1, platform.applyEpoch());
        platform.reopenGate();
        AtomicBoolean ran = new AtomicBoolean();
        assertTrue(platform.submitApply(() -> ran.set(true)));
        queue.forEach(Runnable::run);
        assertTrue(ran.get());
    }
}
