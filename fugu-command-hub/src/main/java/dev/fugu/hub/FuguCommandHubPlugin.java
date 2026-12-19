package dev.fugu.hub;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguCommandHubPlugin extends JavaPlugin {
    private int snapshotTask = -1;
    private PriceBasketHistoryStore historyStore;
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
        historyStore = PriceBasketHistoryStore.open(this, loaded.settings().scale());

        dashboard = new HubDashboardService(this);
        MailboxIcons.bind(dashboard);
        getServer().getPluginManager().registerEvents(dashboard, this);

        HubGui gui = new HubGui(this, dashboard);
        EarningGuideGui guideGui = new EarningGuideGui(this);

        panelService = new HubPanelService(this, historyStore);
        hubChannel = new HubChannelHandler(this, dashboard, panelService);
        hubChannel.register();
        getServer().getPluginManager().registerEvents(hubChannel, this);

        getServer().getPluginManager().registerEvents(new HubGuiListener(gui), this);
        getServer()
                .getPluginManager()
                .registerEvents(new EarningGuideGuiListener(guideGui, gui, hubChannel), this);

        PluginCommand menu = getCommand("menu");
        if (menu != null) {
            MenuCommand executor = new MenuCommand(gui, hubChannel);
            menu.setExecutor(executor);
            menu.setTabCompleter(executor);
        } else {
            getLogger().warning("menu command missing");
        }
        if (getCommand("kasegi") != null) {
            EarningGuideCommand guideCmd = new EarningGuideCommand(guideGui);
            getCommand("kasegi").setExecutor(guideCmd);
            getCommand("kasegi").setTabCompleter(guideCmd);
        }
        if (getCommand("bukka") != null) {
            getCommand("bukka").setExecutor(new PriceBasketCommand(this, historyStore));
        } else {
            getLogger().warning("bukka command missing");
        }

        // 20s after enable, then every snapshot-period-minutes. Core is a softdepend.
        long periodTicks = loaded.settings().snapshotPeriodMinutes() * 60L * 20L;
        snapshotTask =
                getServer()
                        .getScheduler()
                        .runTaskTimer(
                                this,
                                () -> PriceBasketCommand.snapshot(this, historyStore),
                                400L,
                                periodTicks)
                        .getTaskId();
        getLogger().info("FuguCommandHub enabled — /menu (9 categories + home) /kasegi /bukka");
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
        if (historyStore != null) {
            historyStore.flushAndClose();
            historyStore = null;
        }
    }
}
