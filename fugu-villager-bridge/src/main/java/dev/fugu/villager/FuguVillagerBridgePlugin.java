package dev.fugu.villager;

import dev.fugu.api.reward.DailyChallengeProgressService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguVillagerBridgePlugin extends JavaPlugin {
    private VillagerPurchaseService purchaseService;
    private VillagerTradeGui tradeGui;
    private ShopHubGui shopHubGui;
    private TraderKeys traderKeys;
    private TraderCatalog traders;
    private TraderSpawnService traderSpawn;
    private TraderRestockService traderRestock;
    private BetterModelHook betterModel;
    private TraderDeliveryService traderDelivery;
    private TraderSellService traderSell;
    private TraderHaggleStore haggleStore;
    private TraderAiClient aiClient;
    private TraderHaggleService haggleService;
    private ShopCompanionBridge shopBridge;
    private DailyChallengeProgressService dailyProgress;
    private TraderLocationStore locationStore;
    private Runnable mapEventCleanup;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        traderKeys = new TraderKeys(this);
        TraderHaggleRules.HaggleConfig haggleConfig =
                TraderHaggleRules.HaggleConfig.fromConfig(getConfig());
        traders = new TraderCatalog(this, new VillagerPricing(this), traderKeys);
        traders.setHaggleConfig(haggleConfig);
        traders.reload();
        haggleStore =
                new TraderHaggleStore(
                        getDataFolder().toPath().resolve("haggle-state.yml"), getLogger());
        aiClient = new TraderAiClient(haggleConfig, getDataFolder().toPath(), getLogger());
        haggleService = new TraderHaggleService(this, haggleStore, aiClient, haggleConfig);
        traders.setHaggleService(haggleService);
        tradeGui = new VillagerTradeGui(this);
        shopHubGui = new ShopHubGui(this);
        purchaseService = new VillagerPurchaseService(this);
        betterModel = new BetterModelHook(this);
        locationStore =
                new TraderLocationStore(
                        getDataFolder().toPath().resolve("trader-locations.yml"), getLogger());
        locationStore.load();
        traderSpawn = new TraderSpawnService(traders, traderKeys, betterModel, locationStore);
        traderRestock = new TraderRestockService(this, traderKeys, traderSpawn, traders);
        traderDelivery = new TraderDeliveryService(this, traders);
        traderSell = new TraderSellService(this, traders);
        shopBridge = new ShopCompanionBridge(this, haggleService);
        shopBridge.start();
        getServer()
                .getScheduler()
                .runTaskLater(
                        this,
                        () ->
                                betterModel.logModelKeys(
                                        traders.all().stream()
                                                .map(TraderDefinition::model)
                                                .toList()),
                        200L);
        getServer().getPluginManager().registerEvents(new VillagerInteractListener(this), this);
        getServer().getPluginManager().registerEvents(new VillagerTradeGuiListener(this), this);
        getServer().getPluginManager().registerEvents(new TraderProtectionListener(traderKeys), this);
        getServer()
                .getPluginManager()
                .registerEvents(new TraderLocationListener(traderKeys, locationStore), this);
        getServer().getPluginManager().registerEvents(traderRestock, this);
        getServer().getPluginManager().registerEvents(shopBridge, this);
        traderSpawn.reapplyAll();
        mapEventCleanup = registerMapEventProvider();
        traderRestock.start();
        if (getCommand("fuguvillager") != null) {
            var cmd = new FuguVillagerCommand(this);
            getCommand("fuguvillager").setExecutor(cmd);
            getCommand("fuguvillager").setTabCompleter(cmd);
        }
        if (getCommand("shop") != null) {
            var shopCmd = new ShopCommand(this);
            getCommand("shop").setExecutor(shopCmd);
            getCommand("shop").setTabCompleter(shopCmd);
        }
        getLogger()
                .info(
                        "FuguVillagerBridge enabled (Oracle-priced SINK buys + barter + "
                                + traders.all().size()
                                + " fixed traders + /shop hub)");
    }

    @Override
    public void onDisable() {
        if (mapEventCleanup != null) {
            try {
                mapEventCleanup.run();
            } catch (LinkageError | RuntimeException ignored) {
            }
            mapEventCleanup = null;
        }
        if (locationStore != null) {
            locationStore.flush();
        }
        if (shopBridge != null) {
            shopBridge.stop();
        }
        if (aiClient != null) {
            aiClient.close();
        }
        if (traderRestock != null) {
            traderRestock.stop();
        }
    }

    private Runnable registerMapEventProvider() {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isMapEventApiPresent()) {
            getLogger()
                    .info("FuguCore MapEventProvider not available; skipping trader map events");
            return null;
        }
        try {
            return TraderMapEventBridge.register(this, locationStore, traders);
        } catch (LinkageError ex) {
            getLogger()
                    .info(
                            "FuguCore MapEventProvider linkage unavailable; skipping trader map events");
            return null;
        }
    }

    private static boolean isMapEventApiPresent() {
        try {
            Class.forName(
                    "dev.fugu.api.map.MapEventProvider",
                    false,
                    FuguVillagerBridgePlugin.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    public VillagerPurchaseService purchaseService() {
        return purchaseService;
    }

    public VillagerTradeGui tradeGui() {
        return tradeGui;
    }

    public ShopHubGui shopHubGui() {
        return shopHubGui;
    }

    public TraderCatalog traders() {
        return traders;
    }

    public TraderSpawnService traderSpawn() {
        return traderSpawn;
    }

    public TraderRestockService traderRestock() {
        return traderRestock;
    }

    public TraderKeys traderKeys() {
        return traderKeys;
    }

    public BetterModelHook betterModel() {
        return betterModel;
    }

    public TraderDeliveryService traderDelivery() {
        return traderDelivery;
    }

    public TraderSellService traderSell() {
        return traderSell;
    }

    public TraderHaggleService haggleService() {
        return haggleService;
    }

    public ShopCompanionBridge shopBridge() {
        return shopBridge;
    }

    public TraderLocationStore locationStore() {
        return locationStore;
    }

    public DailyChallengeProgressService dailyProgress() {
        if (dailyProgress == null) {
            dailyProgress = Bukkit.getServicesManager().load(DailyChallengeProgressService.class);
        }
        return dailyProgress;
    }
}
