package dev.fugu.gacha;

import dev.fugu.api.hub.HubPanelProvider;
import java.io.File;
import java.time.Instant;
import org.bukkit.NamespacedKey;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguGachaPlugin extends JavaPlugin {
    private GachaPullService pullService;
    private GachaChestClaimStore chestClaims;
    private GachaResourcePackService resourcePackService;
    private GachaChestListener chestListener;
    private CoinflipService coinflipService;
    private BlackjackService blackjackService;
    private SlotService slotService;
    private SlotMachineManager slotMachineManager;
    private CasinoWagerBook casinoWagers;
    private CasinoHoldRecovery holdRecovery;
    private NamespacedKey ticketUpgradeRecipeKey;
    private NamespacedKey ticketDowngradeRecipeKey;
    private SlotOddsHubPanelProvider slotOddsHubPanelProvider;
    private GachaHubPanelProvider gachaHubPanelProvider;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        JaLang.load(getResource("lang/ja_jp.json"), getLogger());
        pullService = new GachaPullService(this);
        pullService.start();
        getServer()
                .getServicesManager()
                .register(GachaTicketShopService.class, pullService, this, ServicePriority.Normal);
        chestClaims = new GachaChestClaimStore(getDataFolder(), getLogger());
        resourcePackService = new GachaResourcePackService(this);
        resourcePackService.start();
        GachaReelGui reelGui = new GachaReelGui(this, pullService);
        pullService.setReelGui(reelGui);
        casinoWagers = CasinoWagerBook.load(new File(getDataFolder(), "casino-wagers.yml"), getLogger());
        CasinoWagerGate wagerGate =
                new CasinoWagerGate(
                        casinoWagers,
                        new BukkitJobsGross(getLogger()),
                        CasinoWagerGate.settings(this),
                        Instant::now);
        coinflipService = new CoinflipService(this, wagerGate);
        blackjackService = new BlackjackService(this, wagerGate);
        SlotReelGui slotReelGui = new SlotReelGui(this);
        slotService = new SlotService(this, slotReelGui, pullService, wagerGate);
        holdRecovery =
                new CasinoHoldRecovery(
                        this,
                        wagerGate,
                        slotService.scale(),
                        opId ->
                                slotService.isTrackedHold(opId)
                                        || blackjackService.isTrackedHold(opId)
                                        || coinflipService.isTrackedHold(opId));
        slotService.setHoldRecovery(holdRecovery);
        coinflipService.start();
        blackjackService.start();
        slotService.start();
        SlotMachineStore slotStore = new SlotMachineStore(getDataFolder(), getLogger());
        slotMachineManager = new SlotMachineManager(this, slotService, slotStore);
        slotMachineManager.start();
        ticketUpgradeRecipeKey = GachaTicketCraftListener.registerUpgradeRecipe(this);
        ticketDowngradeRecipeKey = GachaTicketCraftListener.registerDowngradeRecipe(this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new GachaTicketCraftListener(this, ticketUpgradeRecipeKey, ticketDowngradeRecipeKey),
                        this);
        getServer().getPluginManager().registerEvents(new GachaPrizePropagationListener(), this);
        getServer().getPluginManager().registerEvents(new GachaTicketListener(pullService), this);
        getServer().getPluginManager().registerEvents(new GachaReelGuiListener(pullService, reelGui), this);
        getServer().getPluginManager().registerEvents(new SlotReelGuiListener(slotService), this);
        getServer().getPluginManager().registerEvents(new SlotMachineListener(slotMachineManager), this);
        getServer().getPluginManager().registerEvents(new SlotFxListener(this), this);
        getServer()
                .getPluginManager()
                .registerEvents(new GachaSessionListener(pullService, slotService, holdRecovery), this);
        getServer()
                .getPluginManager()
                .registerEvents(new GachaResourcePackListener(resourcePackService), this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        chestListener = new GachaChestListener(this, pullService, chestClaims),
                        this);
        getServer()
                .getPluginManager()
                .registerEvents(new GachaFishingListener(pullService), this);
        GachaMenuGui gachaMenu = new GachaMenuGui(this, pullService);
        BlackjackGui blackjackGui = new BlackjackGui(this, blackjackService);
        CoinflipGui coinflipGui = new CoinflipGui(this, coinflipService);
        getServer()
                .getPluginManager()
                .registerEvents(new GachaMenusListener(gachaMenu, blackjackGui, coinflipGui), this);
        if (getCommand("gacha") != null) {
            var gacha = new GachaCommand(pullService, resourcePackService, gachaMenu);
            getCommand("gacha").setExecutor(gacha);
            getCommand("gacha").setTabCompleter(gacha);
        }
        if (getCommand("coinflip") != null) {
            getCommand("coinflip").setExecutor(new CoinflipCommand(coinflipService, coinflipGui));
        }
        if (getCommand("blackjack") != null) {
            var bj = new BlackjackCommand(blackjackService, blackjackGui);
            getCommand("blackjack").setExecutor(bj);
            getCommand("blackjack").setTabCompleter(bj);
        }
        slotOddsHubPanelProvider = new SlotOddsHubPanelProvider();
        getServer().getPluginManager().registerEvents(slotOddsHubPanelProvider, this);
        getServer()
                .getServicesManager()
                .register(
                        HubPanelProvider.class,
                        slotOddsHubPanelProvider,
                        this,
                        ServicePriority.Normal);
        gachaHubPanelProvider =
                new GachaHubPanelProvider(
                        this, pullService, slotService, slotMachineManager, resourcePackService);
        getServer().getPluginManager().registerEvents(gachaHubPanelProvider, this);
        getServer()
                .getServicesManager()
                .register(
                        HubPanelProvider.class,
                        gachaHubPanelProvider,
                        this,
                        ServicePriority.Normal);
        if (getCommand("slot") != null) {
            var slot = new SlotCommand(slotService, slotMachineManager);
            getCommand("slot").setExecutor(slot);
            getCommand("slot").setTabCompleter(slot);
        }
        getLogger()
                .info(
                        "FuguGacha enabled (reel+shop+chest+craft9+D-028/031 + coinflip + blackjack="
                                + blackjackService.enabled()
                                + " + slot="
                                + slotService.enabled()
                                + " gsit="
                                + slotMachineManager.sitBridge.gsitPresent()
                                + ")");
    }

    @Override
    public void onDisable() {
        if (gachaHubPanelProvider != null) {
            getServer()
                    .getServicesManager()
                    .unregister(HubPanelProvider.class, gachaHubPanelProvider);
            gachaHubPanelProvider.clearAll();
            gachaHubPanelProvider = null;
        }
        if (slotOddsHubPanelProvider != null) {
            getServer()
                    .getServicesManager()
                    .unregister(HubPanelProvider.class, slotOddsHubPanelProvider);
            slotOddsHubPanelProvider.clearAll();
            slotOddsHubPanelProvider = null;
        }
        if (slotService != null) {
            slotService.shutdown();
        }
        if (blackjackService != null) {
            blackjackService.shutdown();
        }
        if (coinflipService != null) {
            coinflipService.shutdown();
        }
        if (casinoWagers != null) {
            casinoWagers.save();
        }
        if (slotMachineManager != null) {
            slotMachineManager.shutdown();
        }
        if (ticketUpgradeRecipeKey != null) {
            getServer().removeRecipe(ticketUpgradeRecipeKey);
            ticketUpgradeRecipeKey = null;
        }
        if (ticketDowngradeRecipeKey != null) {
            getServer().removeRecipe(ticketDowngradeRecipeKey);
            ticketDowngradeRecipeKey = null;
        }
        if (resourcePackService != null) {
            resourcePackService.stop();
        }
        if (pullService != null) {
            getServer().getServicesManager().unregister(GachaTicketShopService.class, pullService);
            pullService.shutdown();
        }
        if (chestClaims != null) {
            chestClaims.save();
        }
    }

    public GachaPullService pullService() {
        return pullService;
    }

    /** Overworld chest ticket lottery (Silk Touch Bridge etc.). No-op if chest listener missing. */
    public void rollOverworldChestTickets(org.bukkit.entity.Player player, org.bukkit.Location at) {
        if (chestListener != null) {
            chestListener.rollOverworldChestTickets(player, at);
        }
    }

    /**
     * Same gate as rod fishing ({@link GachaFishingListener}). Used by job-skill 投網 so each caught
     * fish can roll a ticket.
     */
    public void rollFishingCatchTickets(org.bukkit.entity.Player player, boolean openWater) {
        if (pullService == null || player == null) {
            return;
        }
        GachaFishingListener.roll(pullService, player, openWater);
    }

    public CoinflipService coinflipService() {
        return coinflipService;
    }

    public BlackjackService blackjackService() {
        return blackjackService;
    }

    public SlotService slotService() {
        return slotService;
    }

    public GachaResourcePackService resourcePackService() {
        return resourcePackService;
    }
}
