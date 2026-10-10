package dev.fugu.mob;

import org.bukkit.plugin.java.JavaPlugin;

public final class FuguMobBridgePlugin extends JavaPlugin {
    private MobBridgeConfig bridgeConfig;
    private RainbowMobListener rainbowMobListener;
    private CrazyPackSpawner crazyPackSpawner;
    private HealthNametagService healthNametags;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        bridgeConfig = new MobBridgeConfig(getConfig());
        RainbowMobHandler rainbowHandler = new RainbowMobHandler(bridgeConfig, this);
        rainbowMobListener = new RainbowMobListener(bridgeConfig, rainbowHandler, this);
        getServer().getPluginManager().registerEvents(rainbowMobListener, this);
        var rgbCmd = new RainbowMobCommand(rainbowHandler);
        var rgbRegistered = getCommand("rgbmob");
        if (rgbRegistered != null) {
            rgbRegistered.setExecutor(rgbCmd);
            rgbRegistered.setTabCompleter(rgbCmd);
        } else {
            getLogger().warning("Command /rgbmob missing from plugin.yml");
        }
        CrazyMobSpawnListener crazy = new CrazyMobSpawnListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(crazy, this);
        crazyPackSpawner = new CrazyPackSpawner(this, bridgeConfig, crazy);
        crazyPackSpawner.start();
        if (bridgeConfig.healthNametag()) {
            healthNametags = new HealthNametagService(this, bridgeConfig);
            getServer()
                    .getPluginManager()
                    .registerEvents(new HealthNametagListener(this, bridgeConfig, healthNametags), this);
            healthNametags.start();
        }
        getLogger()
                .info(
                        "FuguMobBridge enabled (crazy chance="
                                + bridgeConfig.chance()
                                + ", rainbow chance="
                                + bridgeConfig.rainbowChance()
                                + ", enchant "
                                + bridgeConfig.enchantLevelMin()
                                + "-"
                                + bridgeConfig.enchantLevelMax()
                                + ", pack="
                                + bridgeConfig.packSpawn().enabled()
                                + ")");
    }

    @Override
    public void onDisable() {
        if (healthNametags != null) {
            healthNametags.shutdown();
            healthNametags = null;
        }
        if (crazyPackSpawner != null) {
            crazyPackSpawner.stop();
            crazyPackSpawner = null;
        }
        if (rainbowMobListener != null) {
            rainbowMobListener.shutdown();
        }
    }

    public MobBridgeConfig bridgeConfig() {
        return bridgeConfig;
    }
}
