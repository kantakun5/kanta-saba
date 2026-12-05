package dev.fugu.auction;

import org.bukkit.plugin.java.JavaPlugin;

public final class FuguAuctionPlugin extends JavaPlugin {
    private AuctionService service;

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
                        maxMinor,
                        maxExtensions);
        getServer().getPluginManager().registerEvents(new AuctionListener(this, service), this);
        if (getCommand("auction") != null) {
            AuctionCommand command = new AuctionCommand(service);
            getCommand("auction").setExecutor(command);
            getCommand("auction").setTabCompleter(command);
        }
        getServer().getScheduler().runTaskTimer(this, service::tick, 1L, 10L);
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
        if (service != null) {
            service.shutdown();
        }
    }
}
