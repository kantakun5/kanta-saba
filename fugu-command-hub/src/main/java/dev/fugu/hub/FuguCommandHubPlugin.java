package dev.fugu.hub;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguCommandHubPlugin extends JavaPlugin {
    private int snapshotTask = -1;
    private HubDashboardService dashboard;
    private HubPanelService panelService;
    private HubChannelHandler hubChannel;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        PriceBasketSettings.Loaded loaded = PriceBasketCommand.loadSettings(this);
        for (String warning : loaded.warnings()) {
            getLogger().warning("bukka: " + warning);
        }

        dashboard = new HubDashboardService(this);
        MailboxIcons.bind(dashboard);
        getServer().getPluginManager().registerEvents(dashboard, this);

        HubGui gui = new HubGui(this, dashboard);
        getServer().getPluginManager().registerEvents(new HubGuiListener(gui), this);

        panelService = new HubPanelService(this);
        hubChannel = new HubChannelHandler(this, dashboard, panelService);
        hubChannel.register();
        getServer().getPluginManager().registerEvents(hubChannel, this);

        PluginCommand menu = getCommand("menu");
        if (menu != null) {
            MenuCommand executor = new MenuCommand(gui, hubChannel);
            menu.setExecutor(executor);
            menu.setTabCompleter(executor);
        } else {
            getLogger().warning("menu command missing");
        }
        if (getCommand("bukka") != null) {
            getCommand("bukka").setExecutor(new PriceBasketCommand(this));
        } else {
            getLogger().warning("bukka command missing");
        }

        // 20s after enable, then every snapshot-period-minutes. Core is a softdepend.
        long periodTicks = loaded.settings().snapshotPeriodMinutes() * 60L * 20L;
        snapshotTask =
                getServer()
                        .getScheduler()
                        .runTaskTimer(this, () -> PriceBasketCommand.snapshot(this), 400L, periodTicks)
                        .getTaskId();
        getLogger().info("FuguCommandHub enabled — /menu (9 categories + home) /bukka");
    }

    @Override
    public void onDisable() {
        if (hubChannel != null) {
            hubChannel.close();
            hubChannel = null;
        }
        if (panelService != null) {
            panelService.shutdown();
            panelService = null;
        }
        if (dashboard != null) {
            dashboard.shutdown();
            dashboard = null;
        }
        MailboxIcons.bind(null);
        if (snapshotTask != -1) {
            getServer().getScheduler().cancelTask(snapshotTask);
            snapshotTask = -1;
        }
    }
}
