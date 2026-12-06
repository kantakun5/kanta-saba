package dev.fugu.hub;

import org.bukkit.plugin.java.JavaPlugin;

public final class FuguCommandHubPlugin extends JavaPlugin {
    private int snapshotTask = -1;
    private PriceBasketHistoryStore historyStore;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        PriceBasketSettings.Loaded loaded = PriceBasketCommand.loadSettings(this);
        for (String warning : loaded.warnings()) {
            getLogger().warning("bukka: " + warning);
        }
        historyStore = PriceBasketHistoryStore.open(this, loaded.settings().scale());
        HubGui gui = new HubGui(this);
        EarningGuideGui guideGui = new EarningGuideGui(this);
        getServer().getPluginManager().registerEvents(new HubGuiListener(gui), this);
        getServer().getPluginManager().registerEvents(new EarningGuideGuiListener(guideGui, gui), this);
        if (getCommand("menu") != null) {
            getCommand("menu").setExecutor(new MenuCommand(gui));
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
        getLogger().info("FuguCommandHub enabled — /menu /kasegi /bukka");
    }

    @Override
    public void onDisable() {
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
