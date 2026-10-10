package dev.fugu.paper.control;

import dev.fugu.api.control.ControlPlaneService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** Registers Core {@link ControlPlaneService} so Bridges can read ACTIVE fence context. */
public final class ControlPlaneServiceRegistrar {
    private ControlPlaneServiceRegistrar() {}

    public static void register(JavaPlugin plugin, ControlPlaneService controlPlane) {
        Bukkit.getServicesManager()
                .register(ControlPlaneService.class, controlPlane, plugin, ServicePriority.Highest);
        plugin.getLogger()
                .info("Registered ControlPlaneService (priority=Highest) for Bridge context");
    }

    public static void unregister(JavaPlugin plugin, ControlPlaneService controlPlane) {
        if (controlPlane != null) {
            Bukkit.getServicesManager().unregister(ControlPlaneService.class, controlPlane);
            plugin.getLogger().info("Unregistered ControlPlaneService");
        }
    }
}
