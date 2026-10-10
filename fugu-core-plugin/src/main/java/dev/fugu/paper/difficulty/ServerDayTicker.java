package dev.fugu.paper.difficulty;

import java.util.Objects;
import java.util.logging.Level;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Flushes operating-day uptime every minute while Paper is running. */
public final class ServerDayTicker {
    private final ServerDayService service;
    private BukkitTask task;

    public ServerDayTicker(ServerDayService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    public void start(JavaPlugin plugin) {
        service.startSession();
        task =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    try {
                                        service.flush();
                                    } catch (NoClassDefFoundError ex) {
                                        plugin.getLogger()
                                                .log(
                                                        Level.SEVERE,
                                                        "server-day class missing — replace FuguCore.jar then fully restart Paper",
                                                        ex);
                                        stop();
                                    } catch (RuntimeException ex) {
                                        plugin.getLogger()
                                                .log(Level.WARNING, "server-day flush failed", ex);
                                    }
                                },
                                20L * 60L,
                                20L * 60L);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        try {
            service.flush();
        } catch (RuntimeException ignored) {
            // shutdown best-effort
        }
    }
}
