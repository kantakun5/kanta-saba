package dev.fugu.companion.bridge;

import dev.fugu.companion.protocol.CompanionChannel;
import java.util.Objects;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** Installs {@link CompanionFovService} on the Bukkit services manager. */
public final class CompanionFovServices {
    private static CompanionFovBukkitService installed;

    private CompanionFovServices() {}

    public static synchronized CompanionFovService install(JavaPlugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        if (installed != null) {
            return installed;
        }
        CompanionFovBukkitService service = new CompanionFovBukkitService(plugin);
        service.start();
        Bukkit.getServicesManager()
                .register(CompanionFovService.class, service, plugin, ServicePriority.Normal);
        installed = service;
        plugin.getLogger()
                .info("Companion FOV service registered channel=" + CompanionChannel.FOV_S2C.namespacedId());
        return service;
    }

    public static synchronized void uninstall(JavaPlugin plugin) {
        CompanionFovBukkitService service = installed;
        if (service == null || plugin == null || !service.ownedBy(plugin)) {
            return;
        }
        installed = null;
        service.stop();
        Bukkit.getServicesManager().unregister(CompanionFovService.class, service);
    }
}
