package dev.fugu.mob;

import dev.fugu.api.map.MapEventProvider;
import dev.fugu.mob.koma.KomaBattleService;
import org.bukkit.plugin.ServicePriority;

/**
 * Isolates optional {@link MapEventProvider} references so {@link FuguMobBridgePlugin} loads
 * cleanly when {@code FuguCore} is absent or predates the map event SPI.
 */
final class MobMapEventBridge {
    private MobMapEventBridge() {}

    static Runnable register(
            FuguMobBridgePlugin plugin,
            RainbowMobHandler rainbowHandler,
            CrazyPackTracker crazyPackTracker,
            KomaBattleService komaBattleService) {
        MobKomaMapEventProvider provider =
                new MobKomaMapEventProvider(rainbowHandler, crazyPackTracker, komaBattleService);
        plugin.getServer()
                .getServicesManager()
                .register(MapEventProvider.class, provider, plugin, ServicePriority.Normal);
        return () ->
                plugin.getServer()
                        .getServicesManager()
                        .unregister(MapEventProvider.class, provider);
    }
}
