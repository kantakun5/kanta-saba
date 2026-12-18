package dev.fugu.playerux.onboarding;

import dev.fugu.playerux.PluginTasks;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/** Production {@link OnboardingPorts.TaskPort} backed by the Bukkit scheduler. */
public final class BukkitOnboardingTasks implements OnboardingPorts.TaskPort {

    private final JavaPlugin plugin;

    public BukkitOnboardingTasks(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void async(Runnable task) {
        PluginTasks.runAsync(plugin, task);
    }

    @Override
    public void sync(Runnable task) {
        PluginTasks.runSync(plugin, task);
    }

    @Override
    public void laterAsync(Runnable task, long delayMs) {
        if (!plugin.isEnabled()) {
            return;
        }
        long ticks = Math.max(1L, (delayMs + 49L) / 50L);
        try {
            Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, task, ticks);
        } catch (RuntimeException ex) {
            // Plugin already disabled mid-shutdown: drop (PENDING is persisted and resumes).
            plugin.getLogger().fine("onboarding laterAsync dropped: " + ex.getMessage());
        }
    }
}
