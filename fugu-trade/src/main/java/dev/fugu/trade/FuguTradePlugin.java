package dev.fugu.trade;

import dev.fugu.api.trade.TradeSessionView;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguTradePlugin extends JavaPlugin {
    private TradeService service;
    private TradeSessionViewImpl sessionView;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        TradeEconomy economy = new TradeEconomy(this);
        TradePersistence persistence = new TradePersistence(getDataFolder(), getLogger());
        TradePendingStore pending = new TradePendingStore(getDataFolder(), getLogger());
        service = new TradeService(this, economy, persistence, pending);
        TradeGui gui = new TradeGui(this, service);
        service.setGui(gui);
        TradePickerGui picker = new TradePickerGui(this);
        getServer().getPluginManager().registerEvents(new TradeListeners(service, gui, picker), this);
        if (getCommand("trade") != null) {
            TradeCommand command = new TradeCommand(service);
            getCommand("trade").setExecutor(command);
            getCommand("trade").setTabCompleter(command);
        }
        sessionView = new TradeSessionViewImpl(service);
        getServer()
                .getServicesManager()
                .register(TradeSessionView.class, sessionView, this, ServicePriority.Normal);
        getServer().getScheduler().runTask(this, service::recoverOnEnable);
        getServer().getScheduler().runTaskTimer(this, service::refreshOpenCountdowns, 20L, 20L);
        getLogger()
                .info(
                        "FuguTrade enabled tax="
                                + getConfig().getInt("tax-percent", 2)
                                + "% FLOOR treasuryShare="
                                + economy.treasurySharePercent()
                                + "% windowMs="
                                + getConfig().getLong("final-window-ms", 3000));
    }

    @Override
    public void onDisable() {
        if (sessionView != null) {
            getServer().getServicesManager().unregister(TradeSessionView.class, sessionView);
            sessionView = null;
        }
        if (service != null) {
            service.saveAll();
        }
    }
}
