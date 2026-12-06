package dev.fugu.fishing;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;

/**
 * Isolates optional {@link HubPanelProvider} references so {@link FuguFishingPlugin} loads cleanly
 * when {@code FuguCore} is absent or predates the hub panel API.
 */
final class FishingHubPanelBridge {
    private FishingHubPanelBridge() {}

    static Runnable register(
            FuguFishingPlugin plugin,
            FishingConfig config,
            FishingDatabase database,
            FishingGameplayService gameplayService,
            FishingTournamentService tourneyService,
            FishDisplayManager displayManager,
            FishingCompanionBridge companionBridge,
            FishingChestGui chestGui) {
        FishingHubPanelProvider provider =
                new FishingHubPanelProvider(
                        plugin,
                        config,
                        database,
                        gameplayService,
                        tourneyService,
                        displayManager,
                        companionBridge,
                        chestGui);
        plugin.getServer().getPluginManager().registerEvents(provider, plugin);
        Bukkit.getServicesManager()
                .register(HubPanelProvider.class, provider, plugin, ServicePriority.Normal);
        return () -> {
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, provider);
            } catch (LinkageError ignored) {
            }
            provider.clearState();
        };
    }
}
