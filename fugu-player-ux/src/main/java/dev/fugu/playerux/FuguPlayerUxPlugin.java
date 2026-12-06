package dev.fugu.playerux;

import dev.fugu.api.hub.HubPanelProvider;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguPlayerUxPlugin extends JavaPlugin {
    private static final long UPGRADE_REFUND_SWEEP_TICKS = 600L;

    private EconomyClient economy;
    private DeathLocationStore deathLocations;
    private DeathEscrowStore deathEscrowStore;
    private DeathKeepUpgradeStore deathKeepUpgradeStore;
    private UpgradeTransactionStore upgradeTransactionStore;
    private DeathKeepPricing deathKeepPricing;
    private DeathKeepGui deathKeepGui;
    private DeathKeepUpgradeGui deathKeepUpgradeGui;
    private DeathKeepService deathKeepService;
    private int expiryTaskId = -1;
    private int upgradeRefundSweepTaskId = -1;
    private final Map<UUID, Long> rtpCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> mirrorCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastDamagedMs = new ConcurrentHashMap<>();
    private PetGearListener petGear;
    private PetPickupService petPickupService;
    private BaltopHubPanelProvider baltopPanelProvider;
    private PlayerUxHubPanelProvider playerUxPanelProvider;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        economy = new EconomyClient(this);
        deathLocations = new DeathLocationStore(this);
        deathEscrowStore = new DeathEscrowStore(this);
        DeathKeepUpgradeConfig dkUpgradeConfig =
                DeathKeepUpgradeConfig.from(getConfig().getConfigurationSection("deathkeep-upgrades"));
        deathKeepUpgradeStore = new DeathKeepUpgradeStore(this, dkUpgradeConfig);
        upgradeTransactionStore = new UpgradeTransactionStore(this);
        deathKeepPricing = new DeathKeepPricing(this, dkUpgradeConfig);
        deathKeepGui = new DeathKeepGui(this, deathKeepPricing, economy, deathKeepUpgradeStore);
        deathKeepUpgradeGui =
                new DeathKeepUpgradeGui(this, deathKeepUpgradeStore, deathKeepPricing, economy);
        deathKeepService =
                new DeathKeepService(this, deathEscrowStore, deathKeepPricing, deathKeepUpgradeStore);

        getServer().getPluginManager().registerEvents(new CombatTracker(lastDamagedMs), this);
        getServer().getPluginManager().registerEvents(new MirrorItemListener(this), this);
        getServer().getPluginManager().registerEvents(new RtpItemListener(this), this);

        PetGearSettings petGearSettings = PetGearSettings.from(getConfig().getConfigurationSection("pet-gear"));
        PetGearTexts petGearTexts = new PetGearTexts(petGearSettings);
        PetGearKeys petGearKeys = new PetGearKeys(this);
        PetGearStore petGearStore = new PetGearStore(this, petGearKeys);
        PetUpgradeConfig petUpgradeConfig =
                PetUpgradeConfig.from(getConfig().getConfigurationSection("pet-upgrades"));
        PetUpgradeStore petUpgradeStore = new PetUpgradeStore(this, petUpgradeConfig);
        petPickupService = new PetPickupService(this, petUpgradeStore);
        PetGearGui petGearGui =
                new PetGearGui(this, petGearTexts, petGearKeys, petGearSettings, petGearStore, petUpgradeStore);
        PetUpgradeGui petUpgradeGui = new PetUpgradeGui(this, petUpgradeStore, economy, petGearGui);
        petGear =
                new PetGearListener(
                        this,
                        petGearSettings,
                        petGearStore,
                        petGearGui,
                        petGearTexts,
                        petGearKeys,
                        petUpgradeStore,
                        petUpgradeGui);
        getServer().getPluginManager().registerEvents(petGear, this);
        getServer().getPluginManager().registerEvents(new PetInteractListener(petGearGui, petGearTexts), this);
        getServer().getPluginManager().registerEvents(petPickupService, this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new PetUpgradeListener(
                                this,
                                petUpgradeStore,
                                petUpgradeGui,
                                petGearGui,
                                economy,
                                upgradeTransactionStore,
                                petPickupService,
                                deathKeepUpgradeStore),
                        this);

        getServer()
                .getPluginManager()
                .registerEvents(
                        new DeathKeepListener(
                                this,
                                deathLocations,
                                deathEscrowStore,
                                deathKeepGui,
                                deathKeepService,
                                deathKeepUpgradeStore),
                        this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new DeathKeepGuiListener(
                                this, deathEscrowStore, deathKeepGui, deathKeepService, deathKeepUpgradeGui),
                        this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new DeathKeepUpgradeListener(
                                this,
                                deathKeepUpgradeStore,
                                deathKeepUpgradeGui,
                                deathEscrowStore,
                                deathKeepGui,
                                economy,
                                upgradeTransactionStore,
                                petUpgradeStore),
                        this);

        DeathCoordsGui deathCoordsGui =
                new DeathCoordsGui(this, deathLocations, deathEscrowStore, deathKeepGui, deathKeepService);
        getServer().getPluginManager().registerEvents(deathCoordsGui, this);
        PetListGui petListGui = new PetListGui(this, petGearGui, petUpgradeGui, petGearTexts);
        getServer().getPluginManager().registerEvents(petListGui, this);

        if (getCommand("rtp") != null) {
            getCommand("rtp").setExecutor(new RtpCommand(this));
        }
        if (getCommand("mirror") != null) {
            getCommand("mirror").setExecutor(new MirrorCommand(this));
        }
        if (getCommand("pet") != null) {
            PetCommand petCmd = new PetCommand(petGearTexts, petUpgradeGui, petListGui);
            getCommand("pet").setExecutor(petCmd);
            getCommand("pet").setTabCompleter(petCmd);
        }
        if (getCommand("deathcoords") != null) {
            getCommand("deathcoords").setExecutor(new DeathCoordsCommand(deathLocations, deathCoordsGui));
        }
        if (getCommand("deathkeep") != null) {
            DeathKeepCommand dkCmd =
                    new DeathKeepCommand(deathEscrowStore, deathKeepGui, deathKeepService, deathKeepUpgradeGui);
            getCommand("deathkeep").setExecutor(dkCmd);
            getCommand("deathkeep").setTabCompleter(dkCmd);
        }
        MoneyTopSettings.Excludes moneyTopExcludes =
                MoneyTopSettings.excludes(
                        getConfig().getString("treasury-player-uuid"),
                        getConfig().getStringList("money-top-hidden-players"));
        for (String invalid : moneyTopExcludes.invalid()) {
            getLogger().warning("money-top skip invalid id " + invalid);
        }
        MoneyTopCache moneyTopCache = new MoneyTopCache();
        if (getCommand("baltop") != null) {
            getCommand("baltop")
                    .setExecutor(new MoneyTopCommand(this, moneyTopCache, moneyTopExcludes.ids()));
        }
        baltopPanelProvider =
                new BaltopHubPanelProvider(this, moneyTopCache, moneyTopExcludes.ids());
        getServer()
                .getServicesManager()
                .register(
                        HubPanelProvider.class,
                        baltopPanelProvider,
                        this,
                        ServicePriority.Normal);
        playerUxPanelProvider =
                new PlayerUxHubPanelProvider(
                        this,
                        deathLocations,
                        deathEscrowStore,
                        deathKeepGui,
                        deathKeepService,
                        petGearGui,
                        petUpgradeGui);
        getServer().getPluginManager().registerEvents(playerUxPanelProvider, this);
        getServer()
                .getServicesManager()
                .register(
                        HubPanelProvider.class,
                        playerUxPanelProvider,
                        this,
                        ServicePriority.Normal);

        long sweepTicks = Math.max(200L, getConfig().getLong("deathkeep-expiry-sweep-ticks", 6000L));
        expiryTaskId =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                this,
                                () -> {
                                    deathEscrowStore.expireSweep();
                                    deathKeepService.sweepPendingDeliveries();
                                },
                                sweepTicks,
                                sweepTicks)
                        .getTaskId();
        Runnable upgradeTxSweep = () -> {
            upgradeTransactionStore.reconcileAppliedCharges(deathKeepUpgradeStore, petUpgradeStore);
            upgradeTransactionStore.sweepAllPendingRefunds(economy, treasuryUuid(), this);
        };
        upgradeRefundSweepTaskId =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                this,
                                upgradeTxSweep,
                                UPGRADE_REFUND_SWEEP_TICKS,
                                UPGRADE_REFUND_SWEEP_TICKS)
                        .getTaskId();
        PluginTasks.runLater(this, deathKeepService::sweepPendingDeliveries, 1L);
        PluginTasks.runLater(this, upgradeTxSweep, 1L);
        petGear.resyncLoadedPets();
        petPickupService.start();

        getLogger().info("FuguPlayerUx enabled (RTP/mirror/pet/deathkeep/coords-death/baltop)");
    }

    @Override
    public void onDisable() {
        if (playerUxPanelProvider != null) {
            getServer()
                    .getServicesManager()
                    .unregister(HubPanelProvider.class, playerUxPanelProvider);
            playerUxPanelProvider.clearAll();
            playerUxPanelProvider = null;
        }
        if (baltopPanelProvider != null) {
            getServer()
                    .getServicesManager()
                    .unregister(HubPanelProvider.class, baltopPanelProvider);
            baltopPanelProvider = null;
        }
        if (petPickupService != null) {
            petPickupService.stop();
            petPickupService = null;
        }
        if (petGear != null) {
            petGear.closeAll();
        }
        Bukkit.getScheduler().cancelTasks(this);
        expiryTaskId = -1;
        upgradeRefundSweepTaskId = -1;
        if (deathKeepService != null) {
            deathKeepService.flushStagedUnselectedWorldsOnShutdown();
        }
        if (upgradeTransactionStore != null) {
            upgradeTransactionStore.saveSync();
        }
        if (deathKeepUpgradeStore != null) {
            deathKeepUpgradeStore.saveSync();
        }
        if (deathEscrowStore != null) {
            deathEscrowStore.saveSync();
        }
    }

    public EconomyClient economy() {
        return economy;
    }

    public DeathLocationStore deathLocations() {
        return deathLocations;
    }

    public boolean inCombat(UUID playerId) {
        Long last = lastDamagedMs.get(playerId);
        if (last == null) {
            return false;
        }
        return System.currentTimeMillis() - last < getConfig().getLong("combat-block-ms", 5000L);
    }

    public boolean checkCooldown(Map<UUID, Long> map, UUID id, long cooldownMs) {
        long now = System.currentTimeMillis();
        Long until = map.get(id);
        if (until != null && until > now) {
            return false;
        }
        map.put(id, now + cooldownMs);
        return true;
    }

    public Map<UUID, Long> rtpCooldownUntil() {
        return rtpCooldownUntil;
    }

    public Map<UUID, Long> mirrorCooldownUntil() {
        return mirrorCooldownUntil;
    }

    public UUID treasuryUuid() {
        return UUID.fromString(
                getConfig().getString("treasury-player-uuid", "00000000-0000-0000-0000-000000000001"));
    }

    public static void syncMessage(JavaPlugin plugin, UUID playerId, String msg) {
        PluginTasks.runSync(
                plugin,
                () -> {
                    var p = Bukkit.getPlayer(playerId);
                    if (p != null) {
                        p.sendMessage(msg);
                    }
                });
    }
}
