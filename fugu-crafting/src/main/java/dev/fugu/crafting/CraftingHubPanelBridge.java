package dev.fugu.crafting;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;

/**
 * Isolates optional {@link HubPanelProvider} references so {@link FuguCraftingPlugin} loads cleanly
 * when {@code FuguCore} is absent or predates the hub panel API.
 */
final class CraftingHubPanelBridge {
    private CraftingHubPanelBridge() {}

    static Runnable register(
            FuguCraftingPlugin plugin,
            CraftTables tables,
            PlayerCraftProgress progress,
            CraftGui craftGui) {
        CraftingHubPanelProvider provider =
                new CraftingHubPanelProvider(plugin, tables, progress, craftGui);
        plugin.getServer().getPluginManager().registerEvents(provider, plugin);
        Bukkit.getServicesManager()
                .register(HubPanelProvider.class, provider, plugin, ServicePriority.Normal);
        return () -> {
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, provider);
            } catch (LinkageError ignored) {
                // FuguCore API unavailable during shutdown.
            }
            provider.clearState();
        };
    }
}
