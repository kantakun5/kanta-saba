package dev.fugu.hub;

import org.bukkit.plugin.java.JavaPlugin;

public final class FuguCommandHubPlugin extends JavaPlugin {
    @Override
    public void onEnable() {
        HubGui gui = new HubGui(this);
        getServer().getPluginManager().registerEvents(new HubGuiListener(gui), this);
        if (getCommand("menu") != null) {
            getCommand("menu").setExecutor(new MenuCommand(gui));
        }
        getLogger().info("FuguCommandHub enabled — /menu");
    }
}
