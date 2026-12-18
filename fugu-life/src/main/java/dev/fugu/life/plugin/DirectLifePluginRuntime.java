package dev.fugu.life.plugin;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Same-thread {@link LifePluginRuntime} for unit tests: DB tasks and main
 * actions run inline on the caller thread, so fake-player tests can assert
 * results immediately after dispatch without sleeps or a Bukkit server.
 */
public final class DirectLifePluginRuntime implements LifePluginRuntime {

    private final AtomicBoolean shutdown = new AtomicBoolean(false);

    @Override
    public boolean submitDbTask(Runnable task) {
        Objects.requireNonNull(task, "task");
        if (shutdown.get()) {
            return false;
        }
        task.run();
        return true;
    }

    @Override
    public void runOnMain(Runnable task) {
        Objects.requireNonNull(task, "task");
        task.run();
    }

    @Override
    public void shutdown() {
        shutdown.set(true);
    }

    @Override
    public boolean isShutdown() {
        return shutdown.get();
    }
}
