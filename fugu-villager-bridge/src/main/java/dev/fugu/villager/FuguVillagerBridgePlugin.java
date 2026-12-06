package dev.fugu.villager;

import dev.fugu.api.reward.DailyChallengeProgressService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguVillagerBridgePlugin extends JavaPlugin {
    private VillagerPurchaseService purchaseService;
    private VillagerTradeGui tradeGui;
    private TraderKeys traderKeys;
    private TraderCatalog traders;
    private TraderSpawnService traderSpawn;
    private TraderRestockService traderRestock;
    private BetterModelHook betterModel;
    private TraderDeliveryService traderDelivery;
    private TraderSellService traderSell;
    private DailyChallengeProgressService dailyProgress;
    private BuybackPolicy buybackPolicy;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        buybackPolicy =
                BuybackPolicy.load(
                        getResource(BuybackPolicy.RESOURCE),
                        message -> getLogger().warning("buyback policy: " + message));
        if (buybackPolicy.isFailClosed()) {
            getLogger()
                    .warning(
                            "buyback policy is fail-closed: the black market buyback refuses"
                                    + " every item (the seven theme traders are unchanged)");
        } else {
            getLogger().info("buyback policy " + buybackPolicy.describe());
        }
        traderKeys = new TraderKeys(this);
        traders = new TraderCatalog(this, new VillagerPricing(this), traderKeys);
        traders.reload();
        tradeGui = new VillagerTradeGui(this);
        purchaseService = new VillagerPurchaseService(this);
        betterModel = new BetterModelHook(this);
        traderSpawn = new TraderSpawnService(traders, traderKeys, betterModel);
        traderRestock = new TraderRestockService(this, traderKeys, traderSpawn);
        traderDelivery = new TraderDeliveryService(this, traders);
        traderSell = new TraderSellService(this, traders, buybackPolicy);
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
        getServer().getPluginManager().registerEvents(traderRestock, this);
        traderSpawn.reapplyAll();
        traderRestock.start();
        if (getCommand("fuguvillager") != null) {
            var cmd = new FuguVillagerCommand(this);
            getCommand("fuguvillager").setExecutor(cmd);
            getCommand("fuguvillager").setTabCompleter(cmd);
        }
        getLogger()
                .info(
                        "FuguVillagerBridge enabled (Oracle-priced emerald buys + barter + "
                                + traders.all().size()
                                + " fixed traders)");
    }

    @Override
    public void onDisable() {
        if (traderRestock != null) {
            traderRestock.stop();
        }
    }

    public VillagerPurchaseService purchaseService() {
        return purchaseService;
    }

    public VillagerTradeGui tradeGui() {
        return tradeGui;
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

    /** B-132 buyback gate (single policy for the black market sell tab). */
    public BuybackPolicy buybackPolicy() {
        return buybackPolicy;
    }

    public DailyChallengeProgressService dailyProgress() {
        if (dailyProgress == null) {
            dailyProgress = Bukkit.getServicesManager().load(DailyChallengeProgressService.class);
        }
        return dailyProgress;
    }
}
