package dev.fugu.qol.command;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.junit.jupiter.api.Test;

/**
 * {@link CommandSupport#runOnMain} fail-closed contract (Re-Patrol 4 P1-2): a scheduler failure
 * on a non-main (SQL writer) thread must never fall back to inline execution on that thread.
 */
class CommandSupportTest {

    /** Fake plugin whose scheduler always throws {@link IllegalPluginAccessException}. */
    private static org.bukkit.plugin.Plugin throwingSchedulerPlugin() {
        org.bukkit.scheduler.BukkitScheduler scheduler =
                (org.bukkit.scheduler.BukkitScheduler)
                        Proxy.newProxyInstance(
                                CommandSupportTest.class.getClassLoader(),
                                new Class<?>[] {org.bukkit.scheduler.BukkitScheduler.class},
                                (proxy, method, methodArgs) -> {
                                    if ("runTask".equals(method.getName())) {
                                        throw new IllegalPluginAccessException("plugin is disabling (test)");
                                    }
                                    return FakeSenders.defaultValue(method.getReturnType());
                                });
        org.bukkit.Server server =
                (org.bukkit.Server)
                        Proxy.newProxyInstance(
                                CommandSupportTest.class.getClassLoader(),
                                new Class<?>[] {org.bukkit.Server.class},
                                (proxy, method, methodArgs) -> {
                                    if ("getScheduler".equals(method.getName())) {
                                        return scheduler;
                                    }
                                    return FakeSenders.defaultValue(method.getReturnType());
                                });
        return (org.bukkit.plugin.Plugin)
                Proxy.newProxyInstance(
                        CommandSupportTest.class.getClassLoader(),
                        new Class<?>[] {org.bukkit.plugin.Plugin.class},
                        (proxy, method, methodArgs) -> {
                            if ("getServer".equals(method.getName())) {
                                return server;
                            }
                            return FakeSenders.defaultValue(method.getReturnType());
                        });
    }

    @Test
    void schedulerFailureOnNonMainThreadDiscardsTaskInsteadOfRunningInline() throws Exception {
        AtomicBoolean ran = new AtomicBoolean(false);
        Thread writerLike = new Thread(
                () -> {
                    boolean accepted = CommandSupport.executeOnMain(
                            throwingSchedulerPlugin(), () -> ran.set(true), false);
                    assertFalse(accepted, "scheduler rejection must be reported as discarded");
                },
                "fake-sql-writer");
        writerLike.start();
        writerLike.join(5_000L);
        assertFalse(writerLike.isAlive());
        assertFalse(ran.get(), "task must never run inline on the non-main writer thread");
    }

    @Test
    void publicRunOnMainWithThrowingSchedulerNeverRunsInlineOnCallingThread() throws Exception {
        AtomicBoolean ran = new AtomicBoolean(false);
        // No Bukkit server in unit tests, but a non-null plugin forces the scheduler path
        // (the primary-thread check cannot pass), so the throwing scheduler must discard.
        CommandSupport.runOnMain(throwingSchedulerPlugin(), () -> ran.set(true));
        assertFalse(ran.get(), "runTask failure must discard, never inline-run on the caller thread");
    }

    @Test
    void inlineExecutionIsAllowedOnlyWhenCallerIsAlreadyPrimaryThread() {
        AtomicBoolean ran = new AtomicBoolean(false);
        boolean accepted = CommandSupport.executeOnMain(
                throwingSchedulerPlugin(), () -> ran.set(true), true);
        assertTrue(accepted);
        assertTrue(ran.get(), "already-primary callers may run inline even if scheduling would fail");
    }

    @Test
    void nullPluginOnNonMainThreadDiscardsFailClosed() {
        AtomicBoolean ran = new AtomicBoolean(false);
        boolean accepted = CommandSupport.executeOnMain(null, () -> ran.set(true), false);
        assertFalse(accepted);
        assertFalse(ran.get());
    }
}
