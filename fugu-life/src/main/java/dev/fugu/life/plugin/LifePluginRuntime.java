package dev.fugu.life.plugin;

/**
 * Thin execution boundary between the Bukkit main thread and the Life DB
 * worker (Wave 3 P1 fix): every DB-touching job (C2S handling, join/world
 * initialisation, commands) is submitted through {@link #submitDbTask} and
 * every player-visible result is returned through {@link #runOnMain}, so the
 * main thread never blocks on SQLite. Production uses
 * {@link BukkitLifePluginRuntime}; unit tests use {@link DirectLifePluginRuntime}
 * (same-thread) so behaviour stays deterministic without a server.
 */
public interface LifePluginRuntime {

    /** Default bounded DB queue capacity for the production runtime. */
    int DEFAULT_DB_QUEUE_CAPACITY = 64;

    /**
     * Submits one DB task. Returns {@code false} when the task was rejected
     * (queue saturated or runtime shut down); rejection never throws.
     */
    boolean submitDbTask(Runnable task);

    /** Returns a result/send action to the main thread (runs inline in tests). */
    void runOnMain(Runnable task);

    /** Idempotent shutdown of the DB executor. */
    void shutdown();

    default boolean isShutdown() {
        return false;
    }
}
