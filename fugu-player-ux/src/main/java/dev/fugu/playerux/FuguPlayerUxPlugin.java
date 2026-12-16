package dev.fugu.playerux;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguPlayerUxPlugin extends JavaPlugin {
    private EconomyClient economy;
    private DeathLocationStore deathLocations;
    private DeathEscrowStore deathEscrowStore;
    private DeathKeptResidueStore<org.bukkit.inventory.ItemStack> deathKeptResidueStore;
    private DeathKeepListener deathKeepListener;
    private DeathKeepPricing deathKeepPricing;
    private DeathKeepGui deathKeepGui;
    private DeathKeepService deathKeepService;
    private int expiryTaskId = -1;
    private final Map<UUID, Long> rtpCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> mirrorCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastDamagedMs = new ConcurrentHashMap<>();
    private PetGearListener petGear;
    private PetRegistryStore petRegistryStore;
    private PetRpgService petRpgService;
    private PetHubGui petHubGui;
    private PetCompanionBridge petCompanionBridge;
    private Runnable hubPanelCleanup;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        economy = new EconomyClient(this);
        deathLocations = new DeathLocationStore(this);
        deathEscrowStore = new DeathEscrowStore(this);
        // Loads death-kept-residues.yml here (onEnable): residue pending across a restart
        // is restored and handed out via the listener's onJoin/onRespawn paths.
        deathKeptResidueStore = DeathKeptResidueStore.paper(this);
        deathKeepPricing = new DeathKeepPricing(this);
        deathKeepGui = new DeathKeepGui(this, deathKeepPricing, economy);
        deathKeepService = new DeathKeepService(this, deathEscrowStore, deathKeepPricing);

        getServer().getPluginManager().registerEvents(new CombatTracker(lastDamagedMs), this);
        getServer().getPluginManager().registerEvents(new MirrorItemListener(this), this);
        getServer().getPluginManager().registerEvents(new RtpItemListener(this), this);

        PetGearSettings petGearSettings = PetGearSettings.from(getConfig().getConfigurationSection("pet-gear"));
        PetRpgSettings petRpgSettings = PetRpgSettings.from(getConfig().getConfigurationSection("pet-rpg"));
        PetGearTexts petGearTexts = new PetGearTexts(petGearSettings);
        PetGearKeys petGearKeys = new PetGearKeys(this);
        PetGearStore petGearStore = new PetGearStore(this, petGearKeys);
        petRegistryStore = new PetRegistryStore(this);
        PetVisualService petVisualService =
                new PetVisualService(this, petRpgSettings, petGearKeys, petGearStore, petRegistryStore);
        petRpgService =
                new PetRpgService(
                        this,
                        petGearSettings,
                        petRpgSettings,
                        petGearKeys,
                        petGearStore,
                        petRegistryStore,
                        petVisualService,
                        economy);
        PetGearGui petGearGui =
                new PetGearGui(this, petGearTexts, petGearKeys, petGearSettings, petGearStore, petRpgService);
        petRpgService.setPetGearGui(petGearGui);
        petHubGui = new PetHubGui(this, petRpgService, petGearGui, petGearTexts, petGearKeys);
        petCompanionBridge =
                new PetCompanionBridge(
                        this,
                        petRpgService,
                        petGearGui,
                        petHubGui,
                        petGearTexts,
                        petGearKeys,
                        petGearSettings,
                        petGearStore);
        petHubGui.setCompanionBridge(petCompanionBridge);
        petRpgService.setOwnerUpdateListener(petCompanionBridge::notifyOwnerUpdated);
        petGear =
                new PetGearListener(
                        this,
                        petGearSettings,
                        petGearStore,
                        petGearGui,
                        petGearTexts,
                        petGearKeys,
                        petRpgService,
                        petHubGui,
                        petCompanionBridge);

        petRpgService.start();
        petCompanionBridge.start();
        getServer().getPluginManager().registerEvents(petRpgService, this);
        getServer().getPluginManager().registerEvents(petGear, this);
        getServer().getPluginManager().registerEvents(petHubGui, this);
        getServer().getPluginManager().registerEvents(petCompanionBridge, this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new PetInteractListener(
                                petGearGui, petGearTexts, petRpgService, petGearKeys, petCompanionBridge),
                        this);
        deathKeepListener =
                new DeathKeepListener(
                        this, deathLocations, deathEscrowStore, deathKeepGui, deathKeptResidueStore);
        getServer().getPluginManager().registerEvents(deathKeepListener, this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new DeathKeepGuiListener(this, deathEscrowStore, deathKeepGui, deathKeepService),
                        this);

        if (getCommand("rtp") != null) {
            getCommand("rtp").setExecutor(new RtpCommand(this));
        }
        if (getCommand("mirror") != null) {
            getCommand("mirror").setExecutor(new MirrorCommand(this));
        }
        if (getCommand("pet") != null) {
            PetCommand petCommand =
                    new PetCommand(petGearTexts, petRpgService, petHubGui, petCompanionBridge, petGearKeys);
            getCommand("pet").setExecutor(petCommand);
            getCommand("pet").setTabCompleter(petCommand);
        }
        if (getCommand("deathcoords") != null) {
            getCommand("deathcoords").setExecutor(new DeathCoordsCommand(deathLocations));
        }
        if (getCommand("deathkeep") != null) {
            getCommand("deathkeep").setExecutor(new DeathKeepCommand(deathEscrowStore, deathKeepGui));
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
        hubPanelCleanup = registerHubPanels(moneyTopCache, moneyTopExcludes.ids());

        long sweepTicks = Math.max(200L, getConfig().getLong("deathkeep-expiry-sweep-ticks", 6000L));
        expiryTaskId =
                Bukkit.getScheduler()
                        .runTaskTimer(this, deathEscrowStore::expireSweep, sweepTicks, sweepTicks)
                        .getTaskId();
        petGear.resyncLoadedFoxes();

        getLogger().info("FuguPlayerUx enabled (RTP/mirror/pet-rpg/deathkeep/coords-death/baltop)");
    }

    @Override
    public void onDisable() {
        if (hubPanelCleanup != null) {
            try {
                hubPanelCleanup.run();
            } catch (LinkageError ignored) {
                // FuguCore hub panel API unavailable.
            }
            hubPanelCleanup = null;
        }
        if (petCompanionBridge != null) {
            petCompanionBridge.stop();
        }
        if (petHubGui != null) {
            petHubGui.closeAll();
        }
        if (petGear != null) {
            petGear.closeAll();
        }
        if (petRpgService != null) {
            petRpgService.shutdown();
        }
        if (petRegistryStore != null) {
            petRegistryStore.saveSync();
        }
        Bukkit.getScheduler().cancelTasks(this);
        expiryTaskId = -1;
        if (deathEscrowStore != null) {
            deathEscrowStore.saveSync();
        }
        if (deathKeptResidueStore != null) {
            deathKeptResidueStore.saveSync();
        }
    }

    private Runnable registerHubPanels(MoneyTopCache moneyTopCache, Set<String> excludeIds) {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isHubPanelApiPresent()) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider not available; skipping player-ux companion panels");
            return null;
        }
        try {
            return PlayerUxHubPanelBridge.register(
                    this,
                    moneyTopCache,
                    excludeIds,
                    deathLocations,
                    deathEscrowStore,
                    deathKeepGui);
        } catch (LinkageError ex) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider linkage unavailable; skipping player-ux companion panels");
            return null;
        }
    }

    private static boolean isHubPanelApiPresent() {
        ClassLoader loader = FuguPlayerUxPlugin.class.getClassLoader();
        try {
            Class.forName("dev.fugu.api.hub.HubPanelProvider", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelRequest", false, loader);
            Class.forName("dev.fugu.api.hub.HubPanelView", false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    public EconomyClient economy() {
        return economy;
    }

    public DeathLocationStore deathLocations() {
        return deathLocations;
    }

    public PetRpgService petRpgService() {
        return petRpgService;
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
