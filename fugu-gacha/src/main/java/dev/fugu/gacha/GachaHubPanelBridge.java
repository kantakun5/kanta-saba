package dev.fugu.gacha;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.ServicePriority;

/**
 * Isolates optional {@link HubPanelProvider} references so {@link FuguGachaPlugin} loads cleanly
 * even if {@code FuguCore} predates the hub panel API.
 */
final class GachaHubPanelBridge {
    private GachaHubPanelBridge() {}

    static Runnable register(
            FuguGachaPlugin plugin,
            GachaPullService pullService,
            SlotMachineManager slotMachineManager,
            GachaResourcePackService resourcePackService) {
        SlotOddsHubPanelProvider slotOddsProvider = new SlotOddsHubPanelProvider(plugin);
        GachaHubPanelProvider opCasinoProvider =
                new GachaHubPanelProvider(
                        plugin, pullService, slotMachineManager, resourcePackService);
        plugin.getServer().getPluginManager().registerEvents(slotOddsProvider, plugin);
        plugin.getServer().getPluginManager().registerEvents(opCasinoProvider, plugin);
        Bukkit.getServicesManager()
                .register(HubPanelProvider.class, slotOddsProvider, plugin, ServicePriority.Normal);
        Bukkit.getServicesManager()
                .register(HubPanelProvider.class, opCasinoProvider, plugin, ServicePriority.Normal);
        return () -> {
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, opCasinoProvider);
            } catch (LinkageError ignored) {
                // FuguCore API unavailable during shutdown.
            }
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, slotOddsProvider);
            } catch (LinkageError ignored) {
                // FuguCore API unavailable during shutdown.
            }
            HandlerList.unregisterAll(opCasinoProvider);
            HandlerList.unregisterAll(slotOddsProvider);
            opCasinoProvider.clearAll();
            slotOddsProvider.clearAll();
        };
    }
}
