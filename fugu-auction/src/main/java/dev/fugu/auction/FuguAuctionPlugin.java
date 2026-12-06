package dev.fugu.auction;

import java.io.IOException;
import java.util.logging.Level;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguAuctionPlugin extends JavaPlugin {
    private AuctionService service;
    private AuctionHouseService houseService;
    private AuctionCompanionBridge companionBridge;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        int scale = Math.max(0, getConfig().getInt("auction.currency-scale", 2));
        int tax = TaxSplit.clampPercent(getConfig().getInt("auction.tax-percent", AuctionLogic.DEFAULT_TAX_PERCENT));
        long announceMs = Math.max(1, getConfig().getInt("auction.announce-seconds", 120)) * 1000L;
        long bidMs = Math.max(1, getConfig().getInt("auction.bid-seconds", 120)) * 1000L;
        long extendWithinMs = Math.max(1, getConfig().getInt("auction.extend-within-seconds", 10)) * 1000L;
        long extendByMs = Math.max(1, getConfig().getInt("auction.extend-by-seconds", 15)) * 1000L;
        int maxExtensions =
                Math.max(0, getConfig().getInt("auction.max-extensions", AuctionLogic.DEFAULT_MAX_EXTENSIONS));
        long debounceMs = Math.max(0L, getConfig().getLong("auction.debounce-ms", 500L));
        long maxMinor = Math.max(1L, getConfig().getLong("auction.max-bid-minor", 1_000_000_000L));
        String currency = getConfig().getString("auction.currency-id", "fugu_coin");
        AuctionEconomy economy = new AuctionEconomy(this, currency);
        AuctionPendingStore pendingStore = new AuctionPendingStore(getDataFolder(), getLogger());
        service =
                new AuctionService(
                        this,
                        economy,
                        new AuctionStore(getDataFolder(), getLogger()),
                        pendingStore,
                        scale,
                        tax,
                        announceMs,
                        bidMs,
                        extendWithinMs,
                        extendByMs,
                        debounceMs,
                        maxMinor,
                        maxExtensions);
        AuctionHouseGui houseGui = null;
        AuctionHouseService.Config houseConfig = AuctionHouseService.Config.fromPlugin(this);
        if (houseConfig.enabled()) {
            try {
                AuctionHouseStore houseStore = new AuctionHouseStore(getDataFolder());
                houseService = new AuctionHouseService(this, economy, houseStore, pendingStore, houseConfig);
                houseGui = new AuctionHouseGui(houseService, service);
                getServer()
                        .getPluginManager()
                        .registerEvents(new AuctionHouseGuiListener(this, houseService, houseGui, service), this);
                companionBridge = new AuctionCompanionBridge(this, houseService, houseGui, service);
                getServer().getPluginManager().registerEvents(companionBridge, this);
                companionBridge.start();
            } catch (IOException ex) {
                getLogger().log(Level.SEVERE, "FuguAuctionHouse failed to initialize SQLite store; continuing with timed chat auction only", ex);
                houseService = null;
                houseGui = null;
                companionBridge = null;
            }
        }
        getServer().getPluginManager().registerEvents(new AuctionListener(this, service, houseService), this);

        if (getCommand("auction") != null) {
            AuctionCommand command = new AuctionCommand(service, houseService, houseGui, companionBridge);
            getCommand("auction").setExecutor(command);
            getCommand("auction").setTabCompleter(command);
        }
        getServer()
                .getScheduler()
                .runTaskTimer(
                        this,
                        () -> {
                            service.tick();
                            if (houseService != null) {
                                try {
                                    houseService.tick();
                                } catch (RuntimeException ex) {
                                    getLogger().log(Level.WARNING, "auction-house tick failed", ex);
                                }
                            }
                        },
                        1L,
                        10L);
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
        if (houseService != null) {
            getLogger()
                    .info(
                            "FuguAuctionHouse enabled maxPerPlayer="
                                    + houseConfig.maxListingsPerPlayer()
                                    + " maxActive="
                                    + houseConfig.maxActiveListings()
                                    + " tax="
                                    + houseConfig.taxPercent()
                                    + "% wire=FAH1/FAA1");
        }
    }

    @Override
    public void onDisable() {
        if (companionBridge != null) {
            companionBridge.stop();
        }
        if (houseService != null) {
            houseService.shutdown();
        }
        if (service != null) {
            service.shutdown();
        }
    }
}
