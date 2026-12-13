package dev.fugu.villager;

import dev.fugu.api.map.MapEventProvider;
import org.bukkit.plugin.ServicePriority;

/**
 * Isolates optional {@link MapEventProvider} references so {@link FuguVillagerBridgePlugin}
 * loads cleanly when {@code FuguCore} is absent or predates the map event SPI.
 */
final class TraderMapEventBridge {
    private TraderMapEventBridge() {}

    static Runnable register(
            FuguVillagerBridgePlugin plugin,
            TraderLocationStore locationStore,
            TraderCatalog traders) {
        TraderMapEventProvider provider = new TraderMapEventProvider(locationStore, traders);
        plugin.getServer()
                .getServicesManager()
                .register(MapEventProvider.class, provider, plugin, ServicePriority.Normal);
        return () ->
                plugin.getServer()
                        .getServicesManager()
                        .unregister(MapEventProvider.class, provider);
    }
}
