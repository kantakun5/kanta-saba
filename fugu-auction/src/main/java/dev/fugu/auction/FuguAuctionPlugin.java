package dev.fugu.auction;

import dev.fugu.api.hub.HubPanelProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguAuctionPlugin extends JavaPlugin {
    private AuctionService service;
    private AuctionHubPanelProvider hubPanelProvider;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        int scale = Math.max(0, getConfig().getInt("auction.currency-scale", 2));
        int tax = Math.max(0, getConfig().getInt("auction.tax-percent", 2));
        long announceMs = Math.max(1, getConfig().getInt("auction.announce-seconds", 120)) * 1000L;
        long bidMs = Math.max(1, getConfig().getInt("auction.bid-seconds", 120)) * 1000L;
        long extendWithinMs = Math.max(1, getConfig().getInt("auction.extend-within-seconds", 10)) * 1000L;
        long extendByMs = Math.max(1, getConfig().getInt("auction.extend-by-seconds", 15)) * 1000L;
        long debounceMs = Math.max(0L, getConfig().getLong("auction.debounce-ms", 500L));
        long maxMinor = Math.max(1L, getConfig().getLong("auction.max-bid-minor", 1_000_000_000L));
        String currency = getConfig().getString("auction.currency-id", "fugu_coin");
        AuctionEconomy economy = new AuctionEconomy(this, currency);
        service =
                new AuctionService(
                        this,
                        economy,
                        new AuctionStore(getDataFolder(), getLogger()),
                        new AuctionPendingStore(getDataFolder(), getLogger()),
                        scale,
                        tax,
                        announceMs,
                        bidMs,
                        extendWithinMs,
                        extendByMs,
                        debounceMs,
                        maxMinor);
        AuctionGui gui = new AuctionGui(this, service);
        getServer().getPluginManager().registerEvents(new AuctionListener(this, service), this);
        getServer().getPluginManager().registerEvents(gui, this);
        hubPanelProvider = new AuctionHubPanelProvider(this, service);
        getServer().getPluginManager().registerEvents(hubPanelProvider, this);
        getServer()
                .getServicesManager()
                .register(HubPanelProvider.class, hubPanelProvider, this, ServicePriority.Normal);
        if (getCommand("auction") != null) {
            AuctionCommand command = new AuctionCommand(service, gui);
            getCommand("auction").setExecutor(command);
            getCommand("auction").setTabCompleter(command);
        }
        getServer().getScheduler().runTaskTimer(this, service::tick, 20L, 10L);
        getLogger()
                .info(
                        "FuguAuction enabled tax="
                                + tax
                                + "% FLOOR treasuryShare="
                                + economy.treasurySharePercent()
                                + "% announceSec="
                                + (announceMs / 1000L)
                                + " bidSec="
                                + (bidMs / 1000L));
    }

    @Override
    public void onDisable() {
        if (hubPanelProvider != null) {
            getServer().getServicesManager().unregister(HubPanelProvider.class, hubPanelProvider);
            hubPanelProvider.clearState();
            hubPanelProvider = null;
        }
        if (service != null) {
            service.shutdown();
        }
    }
}
