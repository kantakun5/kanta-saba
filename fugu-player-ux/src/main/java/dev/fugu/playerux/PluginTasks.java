package dev.fugu.playerux;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Scheduler helpers that never register Bukkit tasks after disable.
 *
 * <p>Paper throws {@code IllegalPluginAccessException} if a disabled plugin
 * calls {@code runTask*} / {@code runTaskAsynchronously}.
 */
public final class PluginTasks {
    private PluginTasks() {}

    public static void runSync(JavaPlugin plugin, Runnable task) {
        switch (PluginTaskPolicy.sync(plugin.isEnabled(), Bukkit.isPrimaryThread())) {
            case RUN_NOW -> task.run();
            case SCHEDULE -> Bukkit.getScheduler().runTask(plugin, task);
            case SKIP -> {
            }
        }
    }

    public static void runAsync(JavaPlugin plugin, Runnable task) {
        switch (PluginTaskPolicy.async(plugin.isEnabled())) {
            case RUN_NOW -> task.run();
            case SCHEDULE -> Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
            case SKIP -> {
            }
        }
    }

    public static void runLater(JavaPlugin plugin, Runnable task, long delayTicks) {
        switch (PluginTaskPolicy.later(plugin.isEnabled())) {
            case RUN_NOW -> task.run();
            case SCHEDULE -> Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks);
            case SKIP -> {
            }
        }
    }
}
