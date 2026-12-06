package dev.fugu.bags;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguBagsPlugin extends JavaPlugin {
    private BagStore store;
    private BagService service;
    private BagOpHubPanelProvider hubPanelProvider;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        store = new BagStore(this);
        BagGui gui = new BagGui();
        service = new BagService(store, gui);
        getServer()
                .getServicesManager()
                .register(BagQueryService.class, service, this, ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(new BagGuiListener(service), this);
        getServer().getPluginManager().registerEvents(new BagInteractListener(service), this);
        getServer().getPluginManager().registerEvents(new BagProtectListener(service), this);
        getServer().getPluginManager().registerEvents(new BagPickupListener(service), this);
        hubPanelProvider = new BagOpHubPanelProvider(this, service);
        getServer().getPluginManager().registerEvents(hubPanelProvider, this);
        getServer()
                .getServicesManager()
                .register(HubPanelProvider.class, hubPanelProvider, this, ServicePriority.Normal);
        if (getCommand("bag") != null) {
            BagCommand cmd = new BagCommand(service);
            getCommand("bag").setExecutor(cmd);
            getCommand("bag").setTabCompleter(cmd);
        }
        try {
            new BagHoldingsReporter(this, store).start();
        } catch (LinkageError ignored) {
        }
        getLogger()
                .info(
                        "FuguBags enabled (D-036) rarities="
                                + BagRarity.values().length
                                + " stored="
                                + store.snapshot().size());
    }

    @Override
    public void onDisable() {
        if (hubPanelProvider != null) {
            getServer().getServicesManager().unregister(HubPanelProvider.class, hubPanelProvider);
            hubPanelProvider.clearState();
            hubPanelProvider = null;
        }
        getServer().getScheduler().cancelTasks(this);
        if (service != null) {
            getServer().getServicesManager().unregister(BagQueryService.class, service);
        }
        if (store != null) {
            store.saveSync();
        }
    }

    public BagService bags() {
        return service;
    }
}
