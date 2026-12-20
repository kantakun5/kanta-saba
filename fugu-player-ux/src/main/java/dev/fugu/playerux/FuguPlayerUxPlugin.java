package dev.fugu.playerux;

import dev.fugu.playerux.onboarding.BukkitOnboardingTasks;
import dev.fugu.playerux.onboarding.FirstActionToastListener;
import dev.fugu.playerux.onboarding.OnboardingBukkitBridge;
import dev.fugu.playerux.onboarding.OnboardingCommand;
import dev.fugu.playerux.onboarding.OnboardingPorts;
import dev.fugu.playerux.onboarding.OnboardingService;
import dev.fugu.playerux.onboarding.OnboardingSpiBindings;
import dev.fugu.playerux.onboarding.OnboardingStore;
import dev.fugu.playerux.onboarding.QuickActionBridge;
import dev.fugu.playerux.onboarding.QuickActionSessions;
import dev.fugu.playerux.onboarding.ReturnDigestService;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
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
    private OnboardingStore onboardingStore;
    private OnboardingService onboardingService;
    private OnboardingBukkitBridge onboardingBridge;
    private QuickActionBridge quickActionBridge;
    private FirstActionToastListener onboardingToastListener;
    private OnboardingSpiBindings onboardingBindings;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        economy = new EconomyClient(this);
        deathLocations = new DeathLocationStore(this);
        // §8.1 startup/public gate: construct BOTH ledger stores first and let their
        // constructors complete load + operation-journal verification and held-op application
        // (unresolved UNKNOWN/PROCESSING leftovers become write-held) BEFORE any dependent
        // bridge/GUI/listener/periodic task/legacy queue below is created or started. While
        // degraded/held, dependents still register for safe diagnostics but every
        // ledger-dependent effect refuses at its own gate (existing §8.5 guard pattern).
        deathEscrowStore = new DeathEscrowStore(this);
        petRegistryStore = new PetRegistryStore(this);
        if (deathEscrowStore.isWriteBlocked()) {
            getLogger().warning(
                    "death escrow registry is not writable (opsDegraded=" + deathEscrowStore.isOpsDegraded()
                            + ", writeHeld=" + deathEscrowStore.isWriteHeld()
                            + "); escrow-dependent changes are blocked until the escrow/journal is "
                            + "repaired and the server is restarted");
        }
        if (!petRegistryStore.isInitialized()) {
            getLogger().warning(
                    "pets registry is not writable (load incomplete=" + (petRegistryStore.loadIssue() != null)
                            + ", opsDegraded=" + petRegistryStore.isOpsDegraded()
                            + ", writeHeld=" + petRegistryStore.isWriteHeld()
                            + "); pet ledger changes are blocked until the registry/journal is "
                            + "repaired and the server is restarted");
        }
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
        // petRegistryStore was already constructed and pending-applied above (§8.1 gate).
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
        // Paid pet operations are enabled: the production EconomyClient(JavaPlugin) asserts the
        // serialized-handoff capability proven against the real Core adapter (synchronous writer
        // enqueue inside DISPATCH_BOUNDARY; see EconomyClient.PRODUCTION_SERIALIZED_HANDOFF_PROVEN),
        // so no paid-operations-disabled startup warning is emitted.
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
        startOnboarding();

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
        // First stop step (Dot audits 4482520f + 6856449a): close all new charge/refund
        // dispatch before any other teardown, so in-flight completions and compensation
        // callbacks can no longer send charges/refunds or deliver main-thread callbacks after
        // this point. economy.stop() and petRpgService.shutdown() below both adjudicate on
        // the shared static EconomyClient.DISPATCH_BOUNDARY — the same boundary that starts
        // irreversible posts and serializes PetRegistryStore.load() generation changes — so
        // no post can start between the two stop steps.
        if (economy != null) {
            economy.stop();
        }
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
            if (petRegistryStore.isWriteBlocked()) {
                getLogger().warning(
                        "pets registry is not writable; skipping pets.yml save on shutdown");
            } else {
                petRegistryStore.saveSyncWithResult();
            }
        }
        if (quickActionBridge != null) {
            quickActionBridge.stop();
            quickActionBridge = null;
        }
        if (onboardingBridge != null) {
            onboardingBridge.stop();
            onboardingBridge = null;
        }
        if (onboardingService != null) {
            long now = System.currentTimeMillis();
            for (org.bukkit.entity.Player online : Bukkit.getOnlinePlayers()) {
                onboardingService.markLastQuit(online.getUniqueId(), now);
            }
        }
        if (onboardingStore != null) {
            onboardingStore.close();
            onboardingStore = null;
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

    private void startOnboarding() {
        boolean enabled = getConfig().getBoolean("onboarding.enabled", true);
        if (!enabled) {
            getLogger().info("B-239 onboarding disabled by config (onboarding.enabled=false)");
            return;
        }
        try {
            startOnboardingInternal();
        } catch (RuntimeException | LinkageError ex) {
            // Isolated: a broken onboarding init must never abort onEnable (the expiry sweep
            // and pet resync below still have to run). Best-effort partial cleanup follows.
            getLogger().log(java.util.logging.Level.WARNING,
                    "B-239 onboarding failed to start; continuing without it", ex);
            quietStopOnboardingPartial();
        }
    }

    private void quietStopOnboardingPartial() {
        // Stop periodic tasks + messenger channels first, then detach every listener that
        // may already be registered (the plugin itself stays enabled, so Bukkit will not
        // unregister them for us), drop the JoinDigestGate, and finally close the store.
        try {
            if (quickActionBridge != null) {
                quickActionBridge.stop();
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
        try {
            if (onboardingBridge != null) {
                onboardingBridge.stop();
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
        unregisterQuietly(onboardingBridge);
        unregisterQuietly(onboardingToastListener);
        unregisterQuietly(quickActionBridge);
        try {
            if (onboardingBindings != null) {
                onboardingBindings.unregisterJoinDigestGate();
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
        try {
            if (onboardingStore != null) {
                onboardingStore.close();
            }
        } catch (RuntimeException ignored) {
        }
        quickActionBridge = null;
        onboardingBridge = null;
        onboardingToastListener = null;
        onboardingBindings = null;
        onboardingService = null;
        onboardingStore = null;
    }

    private static void unregisterQuietly(Listener listener) {
        if (listener == null) {
            return;
        }
        try {
            HandlerList.unregisterAll(listener);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    private void startOnboardingInternal() {
        long digestHours = getConfig().getLong("onboarding.return-digest-offline-hours", 6L);
        long digestDelayTicks = getConfig().getLong("onboarding.return-digest-delay-ticks", 40L);
        onboardingStore = new OnboardingStore(this);
        OnboardingPorts.TaskPort tasks = new BukkitOnboardingTasks(this);
        OnboardingSpiBindings bindings = new OnboardingSpiBindings(this, economy);
        onboardingBindings = bindings;
        ReturnDigestService digestService =
                new ReturnDigestService(
                        onboardingStore,
                        bindings.mailboxProbe(),
                        bindings.summaryProbe(),
                        bindings.signShopProbe(),
                        System::currentTimeMillis,
                        true,
                        digestHours);
        onboardingBridge =
                new OnboardingBukkitBridge(this, null, digestService, tasks, digestDelayTicks);
        onboardingService =
                new OnboardingService(
                        onboardingStore,
                        bindings.traderProbe(),
                        bindings.combatProbe(),
                        bindings.rewardGateway(),
                        onboardingBridge,
                        tasks,
                        System::currentTimeMillis,
                        getLogger(),
                        true,
                        digestHours);
        onboardingBridge.bind(onboardingService);
        OnboardingPorts.CombatProbe combatProbe = bindings.combatProbe();
        quickActionBridge =
                new QuickActionBridge(
                        this,
                        new QuickActionSessions(
                                System::currentTimeMillis,
                                ignored -> ThreadLocalRandom.current().nextLong()),
                        combatProbe);
        getServer().getPluginManager().registerEvents(onboardingBridge, this);
        onboardingToastListener = new FirstActionToastListener(onboardingService);
        getServer().getPluginManager().registerEvents(onboardingToastListener, this);
        getServer().getPluginManager().registerEvents(quickActionBridge, this);
        onboardingBridge.start();
        quickActionBridge.start();
        bindings.registerJoinDigestGate(onboardingService);
        if (getCommand("onboarding") != null) {
            OnboardingCommand onboardingCommand = new OnboardingCommand(onboardingService, onboardingBridge);
            getCommand("onboarding").setExecutor(onboardingCommand);
            getCommand("onboarding").setTabCompleter(onboardingCommand);
        }
        getLogger().info("B-239 onboarding/quick-action enabled (digest >= " + digestHours + "h)");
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
