package dev.fugu.gacha;

import java.io.File;
import java.time.Instant;
import org.bukkit.NamespacedKey;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguGachaPlugin extends JavaPlugin {
    private GachaPullService pullService;
    private GachaChestClaimStore chestClaims;
    private GachaChestListener chestListener;
    private GachaResourcePackService resourcePackService;
    private CoinflipService coinflipService;
    private BlackjackService blackjackService;
    private SlotService slotService;
    private SlotMachineManager slotMachineManager;
    private SlotMachineStore slotMachineStore;
    private GachaQolQueryBridge qolBridge;
    private long qolRegistrationGeneration;
    private CasinoWagerBook casinoWagers;
    private CasinoStatsStore casinoStats;
    private CrashService crashService;
    private RouletteService rouletteService;
    private CasinoCompanionBridge casinoBridge;
    private GachaCompanionBridge gachaBridge;
    private NamespacedKey ticketUpgradeRecipeKey;
    private NamespacedKey ticketDowngradeRecipeKey;
    private Runnable hubPanelCleanup;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        JaLang.load(getResource("lang/ja_jp.json"), getLogger());
        pullService = new GachaPullService(this);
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
        long jpCap = getConfig().getLong("casino-jackpot-cap-minor", CasinoStatsStore.DEFAULT_JACKPOT_CAP_MINOR);
        int jpContrib = getConfig().getInt("casino-jackpot-contrib-bps", CasinoStatsStore.DEFAULT_JACKPOT_CONTRIB_BPS);
        casinoStats = CasinoStatsStore.open(new File(getDataFolder(), "casino.db"), getLogger(), jpCap, jpContrib);
        coinflipService = new CoinflipService(this, wagerGate);
        coinflipService.setStatsStore(casinoStats);
        coinflipService.start();
        blackjackService = new BlackjackService(this, wagerGate);
        blackjackService.setStatsStore(casinoStats);
        blackjackService.start();
        SlotReelGui slotReelGui = new SlotReelGui(this);
        slotService = new SlotService(this, slotReelGui, pullService, wagerGate);
        slotService.setStatsStore(casinoStats);
        slotService.start();
        crashService = new CrashService(this, wagerGate, casinoStats);
        crashService.start();
        rouletteService = new RouletteService(this, wagerGate, casinoStats);
        rouletteService.start();
        casinoBridge =
                new CasinoCompanionBridge(
                        this,
                        wagerGate,
                        casinoStats,
                        crashService,
                        rouletteService,
                        blackjackService,
                        slotService,
                        coinflipService);
        crashService.setEventSink(casinoBridge);
        rouletteService.setEventSink(casinoBridge);
        blackjackService.setEventSink(casinoBridge);
        slotService.setEventSink(casinoBridge);
        coinflipService.setEventSink(casinoBridge);
        casinoBridge.start();
        SlotMachineStore slotStore = new SlotMachineStore(getDataFolder(), getLogger());
        slotMachineStore = slotStore;
        slotMachineManager = new SlotMachineManager(this, slotService, slotStore);
        slotMachineManager.start();
        registerQolSpi();
        ticketUpgradeRecipeKey = GachaTicketCraftListener.registerUpgradeRecipe(this);
        ticketDowngradeRecipeKey = GachaTicketCraftListener.registerDowngradeRecipe(this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new GachaTicketCraftListener(this, ticketUpgradeRecipeKey, ticketDowngradeRecipeKey),
                        this);
        getServer().getPluginManager().registerEvents(new GachaTicketListener(pullService), this);
        getServer().getPluginManager().registerEvents(new GachaReelGuiListener(pullService, reelGui), this);
        getServer().getPluginManager().registerEvents(new SlotReelGuiListener(slotService), this);
        getServer().getPluginManager().registerEvents(new SlotMachineListener(slotMachineManager), this);
        getServer().getPluginManager().registerEvents(new SlotFxListener(this), this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new GachaSessionListener(
                                pullService,
                                slotService,
                                blackjackService,
                                coinflipService,
                                crashService,
                                rouletteService),
                        this);
        getServer().getPluginManager().registerEvents(casinoBridge, this);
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
        gachaBridge = new GachaCompanionBridge(this, pullService, gachaMenu);
        gachaBridge.start();
        getServer().getPluginManager().registerEvents(gachaBridge, this);
        BlackjackGui blackjackGui = new BlackjackGui(this, blackjackService);
        CoinflipGui coinflipGui = new CoinflipGui(this, coinflipService);
        CasinoHubGui casinoHubGui = new CasinoHubGui(this, wagerGate, casinoStats, casinoBridge);
        CrashGui crashGui = new CrashGui(this, crashService, casinoBridge);
        RouletteGui rouletteGui = new RouletteGui(this, rouletteService, casinoBridge);
        casinoBridge.setVanillaCallbacks(
                casinoHubGui::open,
                p -> {
                    casinoHubGui.refresh(p);
                    crashGui.refresh(p);
                    rouletteGui.refresh(p);
                    blackjackGui.refresh(p);
                });
        CasinoCommand casinoCmd =
                new CasinoCommand(
                        casinoBridge,
                        casinoHubGui,
                        crashGui,
                        rouletteGui,
                        blackjackGui,
                        coinflipGui,
                        casinoStats,
                        wagerGate,
                        getConfig().getInt("currency-scale", 2));
        getServer()
                .getPluginManager()
                .registerEvents(new GachaMenusListener(gachaMenu, blackjackGui, coinflipGui), this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new CasinoMenusListener(
                                casinoHubGui,
                                crashGui,
                                rouletteGui,
                                blackjackGui,
                                coinflipGui,
                                crashService,
                                rouletteService,
                                slotService,
                                casinoBridge,
                                casinoCmd),
                        this);
        if (getCommand("gacha") != null) {
            var gacha = new GachaCommand(pullService, resourcePackService, gachaMenu, gachaBridge);
            getCommand("gacha").setExecutor(gacha);
            getCommand("gacha").setTabCompleter(gacha);
        }
        if (getCommand("casino") != null) {
            getCommand("casino").setExecutor(casinoCmd);
            getCommand("casino").setTabCompleter(casinoCmd);
        }
        if (getCommand("coinflip") != null) {
            getCommand("coinflip").setExecutor(new CoinflipCommand(coinflipService, coinflipGui));
        }
        if (getCommand("blackjack") != null) {
            var bj = new BlackjackCommand(blackjackService, blackjackGui);
            getCommand("blackjack").setExecutor(bj);
            getCommand("blackjack").setTabCompleter(bj);
        }
        hubPanelCleanup = registerHubPanels();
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

    private void registerQolSpi() {
        unregisterQolSpi();
        if (slotMachineManager == null || slotMachineStore == null) {
            return;
        }
        try {
            qolBridge =
                    new GachaQolQueryBridge(
                            slotMachineManager, slotMachineStore, ++qolRegistrationGeneration);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.qol.ProtectedBlockQuerySpi.class,
                            qolBridge,
                            this,
                            ServicePriority.Normal);
        } catch (LinkageError ex) {
            qolBridge = null;
            getLogger().warning("QoL SPI registration unavailable: " + ex.getMessage());
        }
    }

    private void unregisterQolSpi() {
        if (qolBridge == null) {
            return;
        }
        try {
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.qol.ProtectedBlockQuerySpi.class, qolBridge);
        } catch (LinkageError | RuntimeException ignored) {
            // FuguCore API unavailable during shutdown; nothing left to unregister.
        } finally {
            qolBridge = null;
        }
    }

    @Override
    public void onDisable() {
        unregisterQolSpi();
        if (hubPanelCleanup != null) {
            try {
                hubPanelCleanup.run();
            } catch (LinkageError ignored) {
                // FuguCore hub panel API unavailable.
            }
            hubPanelCleanup = null;
        }
        if (gachaBridge != null) {
            gachaBridge.stop();
        }
        if (casinoBridge != null) {
            casinoBridge.stop();
        }
        if (crashService != null) {
            crashService.shutdown();
        }
        if (rouletteService != null) {
            rouletteService.shutdown();
        }
        if (blackjackService != null) {
            blackjackService.shutdown();
        }
        if (coinflipService != null) {
            coinflipService.shutdown();
        }
        if (slotService != null) {
            slotService.shutdown();
        }
        if (casinoWagers != null) {
            casinoWagers.save();
        }
        if (casinoStats != null) {
            casinoStats.close();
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
            pullService.shutdown();
            getServer().getServicesManager().unregister(GachaTicketShopService.class, pullService);
            pullService.pity().save();
            pullService.pending().save();
            pullService.sessions().save();
            pullService.gokujoWins().save();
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

    public GachaCompanionBridge gachaBridge() {
        return gachaBridge;
    }

    private Runnable registerHubPanels() {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isHubPanelApiPresent()) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider not available; skipping gacha/casino companion panels");
            return null;
        }
        try {
            return GachaHubPanelBridge.register(
                    this, pullService, slotMachineManager, resourcePackService);
        } catch (LinkageError ex) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider linkage unavailable; skipping gacha/casino companion panels");
            return null;
        }
    }

    private static boolean isHubPanelApiPresent() {
        ClassLoader loader = FuguGachaPlugin.class.getClassLoader();
        try {
            Class.forName("dev.fugu.api.hub.HubPanelProvider", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelRequest", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelView", false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }
}
