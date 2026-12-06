package dev.fugu.rpg;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.rpg.catchup.CatchUpBonus;
import dev.fugu.rpg.hunt.HuntService;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.ServicePriority;

/**
 * Isolates optional {@link HubPanelProvider} references so {@link FuguRpgPlugin} loads cleanly
 * even if {@code FuguCore} predates the hub panel API.
 */
final class RpgHubPanelBridge {
    private RpgHubPanelBridge() {}

    static Runnable register(
            FuguRpgPlugin plugin,
            LifetimeXpStore xpStore,
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            CatchUpBonus catchUp,
            RunesGui runesGui,
            HuntService huntService) {
        RpgHubPanelProvider provider =
                new RpgHubPanelProvider(
                        plugin, xpStore, skillPoints, attackTree, catchUp, runesGui, huntService);
        plugin.getServer().getPluginManager().registerEvents(provider, plugin);
        Bukkit.getServicesManager()
                .register(HubPanelProvider.class, provider, plugin, ServicePriority.Normal);
        return () -> {
            try {
                Bukkit.getServicesManager().unregister(HubPanelProvider.class, provider);
            } catch (LinkageError ignored) {
                // FuguCore API unavailable during shutdown.
            }
            HandlerList.unregisterAll(provider);
            provider.clearAll();
        };
    }
}
