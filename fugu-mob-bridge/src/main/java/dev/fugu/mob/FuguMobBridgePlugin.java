package dev.fugu.mob;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguMobBridgePlugin extends JavaPlugin {
    private MobBridgeConfig bridgeConfig;
    private RainbowMobListener rainbowMobListener;
    private CrazyPackSpawner crazyPackSpawner;
    private CrazyMobSpawnListener crazyMobListener;
    private HealthNametagService healthNametags;
    private RainbowMobHandler rainbowHandler;
    private Object opPanelProvider;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        bridgeConfig = new MobBridgeConfig(getConfig());
        rainbowHandler = new RainbowMobHandler(bridgeConfig, this);
        rainbowMobListener = new RainbowMobListener(bridgeConfig, rainbowHandler, this);
        getServer().getPluginManager().registerEvents(rainbowMobListener, this);
        if (bridgeConfig.enabled() && bridgeConfig.rainbowEnabled()) {
            rainbowHandler.reattachLoadedWorlds();
        }
        var rgbCmd = new RainbowMobCommand(rainbowHandler);
        var rgbRegistered = getCommand("rgbmob");
        if (rgbRegistered != null) {
            rgbRegistered.setExecutor(rgbCmd);
            rgbRegistered.setTabCompleter(rgbCmd);
        } else {
            getLogger().warning("Command /rgbmob missing from plugin.yml");
        }
        CrazyMobSpawnListener crazy = new CrazyMobSpawnListener(bridgeConfig, this);
        crazyMobListener = crazy;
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
        registerOpPanelIfAvailable();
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
        unregisterOpPanel();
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
        crazyMobListener = null;
    }

    public MobBridgeConfig bridgeConfig() {
        return bridgeConfig;
    }

    /** Test/API spawn: creates a normal entity and applies the crazy equipment/name/tag. */
    public LivingEntity spawnCrazy(Location location, EntityType type) {
        if (location == null || location.getWorld() == null || type == null) {
            return null;
        }
        Entity entity =
                location.getWorld()
                        .spawnEntity(location, type, CreatureSpawnEvent.SpawnReason.CUSTOM);
        if (!(entity instanceof LivingEntity living)) {
            entity.remove();
            return null;
        }
        if (crazyMobListener != null) {
            crazyMobListener.applyCrazy(living);
        }
        return living;
    }

    private void registerOpPanelIfAvailable() {
        try {
            MobOpHubPanelProvider provider = new MobOpHubPanelProvider(this, rainbowHandler);
            getServer().getPluginManager().registerEvents(provider, this);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.hub.HubPanelProvider.class,
                            provider,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
            opPanelProvider = provider;
        } catch (LinkageError ignored) {
            // FuguCore optional dependency absent.
        }
    }

    private void unregisterOpPanel() {
        if (opPanelProvider == null) {
            return;
        }
        try {
            MobOpHubPanelProvider provider = (MobOpHubPanelProvider) opPanelProvider;
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.hub.HubPanelProvider.class, provider);
            provider.clearState();
        } catch (LinkageError ignored) {
            // FuguCore optional dependency absent.
        } finally {
            opPanelProvider = null;
        }
    }
}
