package dev.fugu.mob;

import dev.fugu.mob.b243ce3.B243ce3ExternalPluginGuards;
import dev.fugu.mob.koma.KomaBattleGuiListener;
import dev.fugu.mob.koma.KomaBattleManager;
import dev.fugu.mob.koma.KomaBattleService;
import dev.fugu.mob.koma.KomaCompanionBridge;
import dev.fugu.mob.koma.KomaPendingStore;
import dev.fugu.mob.koma.KomaRewardDeliverer;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguMobBridgePlugin extends JavaPlugin {
    private MobBridgeConfig bridgeConfig;
    private KomaPendingStore komaPendingStore;
    private KomaCompanionBridge komaCompanionBridge;
    private KomaBattleManager komaBattleManager;
    private CrazyPackTracker crazyPackTracker;
    private RainbowMobListener rainbowMobListener;
    private CrazyPackSpawner crazyPackSpawner;
    private CrazyMobSpawnListener crazyMobListener;
    private HealthNametagService healthNametags;
    private RainbowMobHandler rainbowHandler;
    private Runnable mapEventCleanup;
    private B243ce3ExternalPluginGuards b243ce3Guards;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        bridgeConfig = new MobBridgeConfig(getConfig());

        komaPendingStore = new KomaPendingStore(this, getDataFolder(), getLogger());
        KomaRewardDeliverer deliverer = new KomaRewardDeliverer(komaPendingStore, getLogger());
        komaCompanionBridge = new KomaCompanionBridge(this);
        komaBattleManager =
                new KomaBattleManager(this, komaPendingStore, deliverer, komaCompanionBridge);
        komaCompanionBridge.setActionHandler(komaBattleManager::handleCompanionAction);
        komaCompanionBridge.register();
        getServer()
                .getServicesManager()
                .register(KomaBattleService.class, komaBattleManager, this, ServicePriority.Normal);
        getServer()
                .getPluginManager()
                .registerEvents(new KomaBattleGuiListener(this, komaBattleManager, komaPendingStore), this);

        rainbowHandler = new RainbowMobHandler(bridgeConfig, this);
        rainbowMobListener =
                new RainbowMobListener(
                        bridgeConfig,
                        rainbowHandler,
                        this,
                        komaBattleManager,
                        deliverer,
                        komaPendingStore);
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
        crazyMobListener = crazy;
        getServer().getPluginManager().registerEvents(crazy, this);

        crazyPackTracker = new CrazyPackTracker(this);
        crazyPackSpawner = new CrazyPackSpawner(this, bridgeConfig, crazy, crazyPackTracker);
        crazyPackSpawner.start();
        getServer()
                .getPluginManager()
                .registerEvents(
                        new CrazyMobDropListener(
                                this, bridgeConfig, crazyPackTracker, komaBattleManager, deliverer),
                        this);

        var lootCmd =
                new LootCommand(
                        bridgeConfig,
                        komaBattleManager,
                        komaPendingStore,
                        deliverer,
                        crazyPackSpawner);
        var lootRegistered = getCommand("loot");
        if (lootRegistered != null) {
            lootRegistered.setExecutor(lootCmd);
            lootRegistered.setTabCompleter(lootCmd);
        } else {
            getLogger().warning("Command /loot missing from plugin.yml");
        }

        if (bridgeConfig.healthNametag()) {
            healthNametags = new HealthNametagService(this, bridgeConfig);
            getServer()
                    .getPluginManager()
                    .registerEvents(new HealthNametagListener(this, bridgeConfig, healthNametags), this);
            healthNametags.start();
        }
        mapEventCleanup = registerMapEventProvider();
        b243ce3Guards = new B243ce3ExternalPluginGuards(this);
        b243ce3Guards.start();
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
                                + ", koma=enabled)");
    }

    @Override
    public void onDisable() {
        if (b243ce3Guards != null) {
            try {
                b243ce3Guards.shutdown();
            } catch (LinkageError | RuntimeException ignored) {
            }
            b243ce3Guards = null;
        }
        if (mapEventCleanup != null) {
            try {
                mapEventCleanup.run();
            } catch (LinkageError | RuntimeException ignored) {
            }
            mapEventCleanup = null;
        }
        rainbowHandler = null;
        if (komaBattleManager != null) {
            komaBattleManager.shutdown();
            getServer()
                    .getServicesManager()
                    .unregister(KomaBattleService.class, komaBattleManager);
            komaBattleManager = null;
        }
        if (komaCompanionBridge != null) {
            komaCompanionBridge.unregister();
            komaCompanionBridge = null;
        }
        if (komaPendingStore != null) {
            komaPendingStore.flushNow();
            komaPendingStore = null;
        }
        if (crazyPackTracker != null) {
            crazyPackTracker.clear();
            crazyPackTracker = null;
        }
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

    private Runnable registerMapEventProvider() {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isMapEventApiPresent()) {
            getLogger()
                    .info("FuguCore MapEventProvider not available; skipping mob/koma map events");
            return null;
        }
        try {
            return MobMapEventBridge.register(
                    this, rainbowHandler, crazyPackTracker, komaBattleManager);
        } catch (LinkageError ex) {
            getLogger()
                    .info(
                            "FuguCore MapEventProvider linkage unavailable; skipping mob/koma map events");
            return null;
        }
    }

    private static boolean isMapEventApiPresent() {
        try {
            Class.forName(
                    "dev.fugu.api.map.MapEventProvider",
                    false,
                    FuguMobBridgePlugin.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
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
}
