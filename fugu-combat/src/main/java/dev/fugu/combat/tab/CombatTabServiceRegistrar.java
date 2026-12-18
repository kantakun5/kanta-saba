package dev.fugu.combat.tab;

import dev.fugu.api.tab.TabDataSource;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** Registers the combat TAB source, matching the other Fugu Bukkit service registrars. */
public final class CombatTabServiceRegistrar {
    private CombatTabServiceRegistrar() {}

    public static void register(JavaPlugin plugin, CombatTabSource source) {
        Bukkit.getServicesManager()
                .register(TabDataSource.class, source, plugin, ServicePriority.Normal);
        plugin.getLogger()
                .info(
                        "Registered TabDataSource (combat, class-visible="
                                + source.classVisible()
                                + ")");
    }

    public static void unregister(JavaPlugin plugin, CombatTabSource source) {
        if (source != null) {
            Bukkit.getServicesManager().unregister(TabDataSource.class, source);
            plugin.getLogger().info("Unregistered TabDataSource (combat)");
        }
    }
}
