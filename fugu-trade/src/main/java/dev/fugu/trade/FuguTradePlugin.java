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
        migrateB180ZeroTaxDefault();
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
        getServer().getScheduler().runTaskTimer(this, service::tick, 20L, 20L);
        getLogger()
                .info(
                        "FuguTrade enabled tax="
                                + service.taxPercent()
                                + "% FLOOR treasuryShare="
                                + economy.treasurySharePercent()
                                + "% windowMs="
                                + getConfig().getLong("final-window-ms", 3000));
    }

    /** One-time B-180 migration: legacy pre-v2 configs with old default tax-percent=2 migrate to 0%. */
    private void migrateB180ZeroTaxDefault() {
        int ver = getConfig().isSet("config-version") ? getConfig().getInt("config-version", 1) : 1;
        if (ver >= 2) {
            return;
        }
        if (getConfig().isSet("tax-percent") && getConfig().getInt("tax-percent", 0) == 2) {
            getConfig().set("tax-percent", TradeLogic.DEFAULT_TAX_PERCENT);
            getLogger().info("FuguTrade migrated legacy default tax-percent 2 -> 0 (B-180 config-version=2)");
        }
        getConfig().set("config-version", 2);
        saveConfig();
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
