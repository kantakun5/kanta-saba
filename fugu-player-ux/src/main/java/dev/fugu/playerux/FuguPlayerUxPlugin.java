package dev.fugu.playerux;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguPlayerUxPlugin extends JavaPlugin {
    private EconomyClient economy;
    private DeathLocationStore deathLocations;
    private DeathEscrowStore deathEscrowStore;
    private DeathKeepPricing deathKeepPricing;
    private DeathKeepGui deathKeepGui;
    private DeathKeepService deathKeepService;
    private int expiryTaskId = -1;
    private final Map<UUID, Long> rtpCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> mirrorCooldownUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastDamagedMs = new ConcurrentHashMap<>();
    private PetGearListener petGear;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        economy = new EconomyClient(this);
        deathLocations = new DeathLocationStore(this);
        deathEscrowStore = new DeathEscrowStore(this);
        deathKeepPricing = new DeathKeepPricing(this);
        deathKeepGui = new DeathKeepGui(this, deathKeepPricing, economy);
        deathKeepService = new DeathKeepService(this, deathEscrowStore, deathKeepPricing);

        getServer().getPluginManager().registerEvents(new CombatTracker(lastDamagedMs), this);
        getServer().getPluginManager().registerEvents(new MirrorItemListener(this), this);
        getServer().getPluginManager().registerEvents(new RtpItemListener(this), this);
        PetGearSettings petGearSettings = PetGearSettings.from(getConfig().getConfigurationSection("pet-gear"));
        PetGearTexts petGearTexts = new PetGearTexts(petGearSettings);
        PetGearKeys petGearKeys = new PetGearKeys(this);
        PetGearStore petGearStore = new PetGearStore(this, petGearKeys);
        PetGearGui petGearGui = new PetGearGui(this, petGearTexts, petGearKeys, petGearSettings, petGearStore);
        petGear = new PetGearListener(this, petGearSettings, petGearStore, petGearGui, petGearTexts, petGearKeys);
        getServer().getPluginManager().registerEvents(petGear, this);
        getServer().getPluginManager().registerEvents(new PetInteractListener(petGearGui, petGearTexts), this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new DeathKeepListener(
                                this, deathLocations, deathEscrowStore, deathKeepGui, deathKeepService),
                        this);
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
            getCommand("pet").setExecutor(new PetCommand(petGearTexts));
        }
        if (getCommand("deathcoords") != null) {
            getCommand("deathcoords").setExecutor(new DeathCoordsCommand(deathLocations));
        }
        if (getCommand("deathkeep") != null) {
            getCommand("deathkeep")
                    .setExecutor(new DeathKeepCommand(deathEscrowStore, deathKeepGui, deathKeepService));
        }
        MoneyTopSettings.Excludes moneyTopExcludes =
                MoneyTopSettings.excludes(
                        getConfig().getString("treasury-player-uuid"),
                        getConfig().getStringList("money-top-hidden-players"));
        for (String invalid : moneyTopExcludes.invalid()) {
            getLogger().warning("money-top skip invalid id " + invalid);
        }
        if (getCommand("baltop") != null) {
            getCommand("baltop")
                    .setExecutor(new MoneyTopCommand(this, new MoneyTopCache(), moneyTopExcludes.ids()));
        }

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
        PluginTasks.runLater(this, deathKeepService::sweepPendingDeliveries, 1L);
        petGear.resyncLoadedFoxes();

        getLogger().info("FuguPlayerUx enabled (RTP/mirror/pet/deathkeep/coords-death/baltop)");
    }

    @Override
    public void onDisable() {
        if (petGear != null) {
            petGear.closeAll();
        }
        Bukkit.getScheduler().cancelTasks(this);
        expiryTaskId = -1;
        if (deathKeepService != null) {
            deathKeepService.flushStagedUnselectedWorldsOnShutdown();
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
