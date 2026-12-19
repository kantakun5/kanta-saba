package dev.fugu.paper.actionbar;

import dev.fugu.api.actionbar.ActionBarService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Registers the canonical {@link ActionBarService} with the Bukkit services manager (B-272).
 *
 * <p>{@link ServicePriority#Highest} follows the existing registrar style but is never treated
 * as proof of ownership: registration is refused when another provider already owns the service,
 * and unregistration only ever removes our own exact instance. The pure {@code should*} helpers
 * carry the ownership decisions so they can be unit-tested without a running server.
 */
public final class ActionBarServiceRegistrar {
    private ActionBarServiceRegistrar() {}

    /** Returns true only when this call actually registered {@code service}. */
    public static boolean register(JavaPlugin plugin, ActionBarService service) {
        if (plugin == null || service == null) {
            return false;
        }
        Object existingProvider = currentProviderOrNull();
        if (!shouldRegister(existingProvider, service)) {
            plugin.getLogger()
                    .warning(
                            "ActionBarService already registered by another provider; not registering");
            return false;
        }
        Bukkit.getServicesManager()
                .register(ActionBarService.class, service, plugin, ServicePriority.Highest);
        plugin.getLogger().info("Registered ActionBarService (priority=Highest)");
        return true;
    }

    public static void unregister(JavaPlugin plugin, ActionBarService service) {
        if (service == null) {
            return;
        }
        if (!shouldUnregister(currentProviderOrNull(), service)) {
            return;
        }
        Bukkit.getServicesManager().unregister(ActionBarService.class, service);
        if (plugin != null) {
            plugin.getLogger().info("Unregistered ActionBarService");
        }
    }

    private static Object currentProviderOrNull() {
        RegisteredServiceProvider<ActionBarService> registration =
                Bukkit.getServicesManager().getRegistration(ActionBarService.class);
        return registration == null ? null : registration.getProvider();
    }

    /** True when nobody owns the service yet, or we already do (idempotent re-register). */
    static boolean shouldRegister(Object existingProvider, Object ourProvider) {
        return ourProvider != null
                && (existingProvider == null || existingProvider == ourProvider);
    }

    /** True only when the current registration is exactly our instance. */
    static boolean shouldUnregister(Object existingProvider, Object ourProvider) {
        return ourProvider != null && existingProvider == ourProvider;
    }
}
