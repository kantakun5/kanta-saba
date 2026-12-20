package dev.fugu.playerux;

import dev.fugu.api.guide.AdventureGuideSink;
import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.playerux.guide.GuideAdvancementRegistrar;
import dev.fugu.playerux.guide.GuideChestGui;
import dev.fugu.playerux.guide.GuideCommand;
import dev.fugu.playerux.guide.GuideCompanionBridge;
import dev.fugu.playerux.guide.GuideHubShownBridge;
import dev.fugu.playerux.guide.GuideService;
import dev.fugu.playerux.guide.GuideStore;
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
import dev.fugu.playerux.plaza.PlazaCommand;
import dev.fugu.playerux.plaza.PlazaConfig;
import dev.fugu.playerux.plaza.PlazaDummyController;
import dev.fugu.playerux.plaza.PlazaKioskService;
import dev.fugu.playerux.plaza.PlazaOwnershipStore;
import dev.fugu.playerux.plaza.PlazaPetRanchController;
import dev.fugu.playerux.plaza.PlazaProtectionListener;
import dev.fugu.playerux.plaza.PlazaRegenResourceController;
import dev.fugu.playerux.plaza.PlazaSeederCoordinator;
import dev.fugu.playerux.plaza.PlazaStore;
import dev.fugu.playerux.plaza.PlazaTeleportService;
import dev.fugu.playerux.plaza.PlazaTrialKit;
import dev.fugu.playerux.plaza.PlazaWorldService;
import dev.fugu.playerux.plaza.TrialKitProtectionListener;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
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
    private GuideStore guideStore;
    private GuideService guideService;
    private GuideCompanionBridge guideBridge;
    private GuideChestGui guideGui;
    private GuideChestGui.Listener guideGuiListener;
    private GuideHubShownBridge guideHubShownBridge;
    // B-304 adventure plaza runtime (Lane C2)
    private PlazaConfig plazaConfig;
    private PlazaStore plazaStore;
    private PlazaOwnershipStore plazaOwnershipStore;
    private PlazaWorldService plazaWorldService;
    private PlazaTeleportService plazaTeleportService;
    private PlazaTrialKit plazaTrialKit;
    private PlazaRegenResourceController plazaRegenController;
    private PlazaDummyController plazaDummyController;
    private PlazaPetRanchController plazaPetRanchController;
    private PlazaKioskService plazaKioskService;
    private PlazaProtectionListener plazaProtectionListener;
    private TrialKitProtectionListener trialKitProtectionListener;
    private PlazaSeederCoordinator plazaSeederCoordinator;
    private PlazaCommand plazaCommand;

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
        startGuide();
        // B-304: 広場ランタイムは隔離初期化する（失敗しても既存機能を止めない）。
        // OFF時はワールド作成・所有記録を行わず、/hub は従来の /menu 委譲のまま。
        startPlaza(petGearKeys.petOwner);

        long sweepTicks = Math.max(200L, getConfig().getLong("deathkeep-expiry-sweep-ticks", 6000L));
        expiryTaskId =
                Bukkit.getScheduler()
                        .runTaskTimer(this, deathEscrowStore::expireSweep, sweepTicks, sweepTicks)
                        .getTaskId();
        petGear.resyncLoadedFoxes();

        getLogger().info("FuguPlayerUx enabled (RTP/mirror/pet-rpg/deathkeep/coords-death/baltop)");
    }

    private void startPlaza(NamespacedKey petOwnerKey) {
        try {
            startPlazaInternal(petOwnerKey);
        } catch (RuntimeException | LinkageError ex) {
            // 隔離: 広場初期化失敗で onEnable 全体を止めない（部分登録は quietStop で戻す）。
            getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 adventure plaza failed to start; continuing without it", ex);
            quietStopPlazaPartial();
        }
    }

    private void startPlazaInternal(NamespacedKey petOwnerKey) {
        plazaConfig = PlazaConfig.from(getConfig().getConfigurationSection("plaza"));
        plazaStore = new PlazaStore(this, plazaConfig.enabled());
        plazaOwnershipStore = new PlazaOwnershipStore(this,
                AdventurePlazaConstants.BLUEPRINT_GENERATION,
                AdventurePlazaConstants.CONFIG_GENERATION);
        plazaWorldService = new PlazaWorldService(
                this, plazaConfig, plazaStore, plazaOwnershipStore);
        // enabled=false / store不健全 / 所有不一致ではワールドに一切触らず available=false。
        plazaWorldService.start();
        plazaTeleportService = new PlazaTeleportService(this, plazaWorldService, plazaStore);
        plazaStore.setOnUnhealthyCallback(() -> PluginTasks.runSync(this, () -> {
            plazaWorldService.onRuntimeUnavailable("plaza store became unhealthy");
            plazaTeleportService.evacuateStrandedOnlinePlayers();
        }));
        plazaTrialKit = new PlazaTrialKit(
                this, plazaWorldService, plazaStore, plazaTeleportService, plazaConfig);
        plazaRegenController = new PlazaRegenResourceController(
                this, plazaWorldService, plazaStore, plazaConfig);
        plazaDummyController = new PlazaDummyController(this, plazaWorldService);
        plazaPetRanchController = new PlazaPetRanchController(
                this, plazaWorldService, plazaOwnershipStore, petOwnerKey);
        plazaKioskService = new PlazaKioskService(
                this, plazaWorldService, plazaTeleportService, plazaTrialKit);
        plazaProtectionListener = new PlazaProtectionListener(this, plazaWorldService);
        trialKitProtectionListener = new TrialKitProtectionListener();
        getServer().getPluginManager().registerEvents(plazaTeleportService, this);
        getServer().getPluginManager().registerEvents(plazaRegenController, this);
        getServer().getPluginManager().registerEvents(plazaDummyController, this);
        getServer().getPluginManager().registerEvents(plazaKioskService, this);
        getServer().getPluginManager().registerEvents(plazaProtectionListener, this);
        getServer().getPluginManager().registerEvents(trialKitProtectionListener, this);
        plazaCommand = new PlazaCommand(this, plazaWorldService, plazaTeleportService,
                plazaTrialKit,
                () -> plazaSeederCoordinator == null ? "未初期化"
                        : plazaSeederCoordinator.statusSummary());
        getServer().getPluginManager().registerEvents(plazaCommand, this);
        if (getCommand("hub") != null) {
            getCommand("hub").setExecutor(plazaCommand);
            getCommand("hub").setTabCompleter(plazaCommand);
        }
        plazaSeederCoordinator = new PlazaSeederCoordinator(this, plazaWorldService);
        getServer().getPluginManager().registerEvents(plazaSeederCoordinator, this);
        plazaSeederCoordinator.start();
        plazaDummyController.start();
        plazaPetRanchController.start();
        plazaKioskService.start();
        // R3: /reload 等で既に広場名ワールドに滞留しているオンライン滞留者を安全退避する。
        plazaTeleportService.evacuateStrandedOnlinePlayers();
        getLogger().info("B-304 adventure plaza "
                + (plazaWorldService.isPlazaAvailable() ? "enabled" : "unavailable (legacy /hub)"));
    }

    private void quietStopPlazaPartial() {
        try {
            if (plazaSeederCoordinator != null) {
                plazaSeederCoordinator.shutdown();
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (plazaDummyController != null) {
                plazaDummyController.shutdown();
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (plazaPetRanchController != null) {
                plazaPetRanchController.shutdown();
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (plazaKioskService != null) {
                plazaKioskService.shutdown();
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (plazaTeleportService != null) {
                plazaTeleportService.shutdown();
            }
        } catch (RuntimeException ignored) {
        }
        unregisterQuietly(plazaTeleportService);
        unregisterQuietly(plazaRegenController);
        unregisterQuietly(plazaDummyController);
        unregisterQuietly(plazaKioskService);
        unregisterQuietly(plazaProtectionListener);
        unregisterQuietly(trialKitProtectionListener);
        unregisterQuietly(plazaCommand);
        unregisterQuietly(plazaSeederCoordinator);
        try {
            var hubCommand = getCommand("hub");
            if (hubCommand != null) {
                hubCommand.setExecutor(null);
                hubCommand.setTabCompleter(null);
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (plazaStore != null) {
                plazaStore.closeIntakeAndShutdown(5000L);
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (plazaWorldService != null) {
                plazaWorldService.shutdown();
            }
        } catch (RuntimeException ignored) {
        }
        plazaConfig = null;
        plazaStore = null;
        plazaOwnershipStore = null;
        plazaWorldService = null;
        plazaTeleportService = null;
        plazaTrialKit = null;
        plazaRegenController = null;
        plazaDummyController = null;
        plazaPetRanchController = null;
        plazaKioskService = null;
        plazaProtectionListener = null;
        trialKitProtectionListener = null;
        plazaSeederCoordinator = null;
        plazaCommand = null;
    }

    // B-304 停止順序: 新規受付停止→再生プレースホルダ同期復元→ストア閉鎖→SPI解除。
    private void stopPlazaForDisable() {
        if (plazaTeleportService != null) {
            plazaTeleportService.shutdown();
        }
        if (plazaRegenController != null) {
            plazaRegenController.shutdownSyncRestore();
        }
        if (plazaSeederCoordinator != null) {
            plazaSeederCoordinator.shutdown();
        }
        if (plazaDummyController != null) {
            plazaDummyController.shutdown();
        }
        if (plazaPetRanchController != null) {
            plazaPetRanchController.shutdown();
        }
        if (plazaKioskService != null) {
            plazaKioskService.shutdown();
        }
        if (plazaStore != null) {
            plazaStore.closeIntakeAndShutdown(5000L);
        }
        if (plazaWorldService != null) {
            plazaWorldService.shutdown();
        }
    }

    @Override
    public void onDisable() {
        stopPlazaForDisable();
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
        // B-287 guide: bridge/command/store を安全に停止し、ガイドストアは flushSync 付きで閉じる
        // （GuideStore.close() が flushSync を行う）。実績ノード自体は削除しない（進捗保護）。
        quietStopGuidePartial();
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

    private void startGuide() {
        boolean enabled = getConfig().getBoolean("guide.enabled", true);
        if (!enabled) {
            getLogger().info("B-287 adventure guide disabled by config (guide.enabled=false)");
            return;
        }
        try {
            startGuideInternal();
        } catch (RuntimeException | LinkageError ex) {
            // Isolated like onboarding: a broken guide init must never abort onEnable or
            // affect pet/deathkeep/onboarding. Partial registrations are rolled back below.
            getLogger().log(java.util.logging.Level.WARNING,
                    "B-287 adventure guide failed to start; continuing without it", ex);
            quietStopGuidePartial();
        }
    }

    private void quietStopGuidePartial() {
        try {
            if (guideService != null) {
                Bukkit.getServicesManager().unregister(AdventureGuideSink.class, guideService);
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
        try {
            if (guideBridge != null) {
                guideBridge.stop();
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
        try {
            if (guideHubShownBridge != null) {
                guideHubShownBridge.stop();
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
        unregisterQuietly(guideService);
        unregisterQuietly(guideGuiListener);
        try {
            var guideCommand = getCommand("guide");
            if (guideCommand != null) {
                guideCommand.setExecutor(null);
                guideCommand.setTabCompleter(null);
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
        try {
            if (guideStore != null) {
                guideStore.close(); // flushSync + writer shutdown
            }
        } catch (RuntimeException ignored) {
        }
        guideBridge = null;
        guideHubShownBridge = null;
        guideGui = null;
        guideGuiListener = null;
        guideService = null;
        guideStore = null;
    }

    private void startGuideInternal() {
        guideStore = new GuideStore(this);
        // 実績ノード登録を先に行う（失敗時はガイドだけ隔離停止し、ストアは quietStop で閉じる）。
        GuideAdvancementRegistrar registrar = new GuideAdvancementRegistrar(this);
        if (!registrar.registerAll()) {
            throw new IllegalStateException("guide advancement registration failed");
        }
        GuideService.TaskPort tasks = task -> PluginTasks.runSync(this, task);
        GuideService.CriteriaAwarder awarder =
                (playerId, advancementKey) -> {
                    try {
                        if (playerId == null) {
                            return;
                        }
                        Player player = Bukkit.getPlayer(playerId);
                        if (player == null) {
                            return;
                        }
                        NamespacedKey key = NamespacedKey.fromString(advancementKey);
                        org.bukkit.advancement.Advancement advancement =
                                key == null ? null : Bukkit.getAdvancement(key);
                        if (advancement == null) {
                            getLogger().warning(
                                    "B-287 guide advancement not registered: " + advancementKey);
                            return;
                        }
                        player.getAdvancementProgress(advancement).awardCriteria("done");
                    } catch (Throwable ex) {
                        getLogger().log(
                                java.util.logging.Level.WARNING,
                                "B-287 guide awardCriteria failed: " + advancementKey,
                                ex);
                    }
                };
        GuideService.ChatPort chat =
                (playerId, message) -> {
                    try {
                        if (playerId == null) {
                            return;
                        }
                        Player player = Bukkit.getPlayer(playerId);
                        if (player != null && player.isOnline()) {
                            player.sendMessage(message);
                        }
                    } catch (RuntimeException ignored) {
                    }
                };
        guideService = new GuideService(guideStore, true, tasks, awarder, chat, getLogger());
        // B-287 P1: onboarding.enabled=false／初期化失敗で onboardingBridge が無い場合、そのままでは
        // HUB_SHOWN を受けるリスナーが無く ch1/menu に到達できない。ガイド専用の軽量ブリッジで
        // fugu:onboarding_c2s の TYPE_HUB_SHOWN を受ける。onboarding 有効時は既存ブリッジ側フックが
        // 担当するため登録しない（二重登録しない）。
        if (onboardingBridge == null) {
            guideHubShownBridge = new GuideHubShownBridge(this, guideService);
            guideHubShownBridge.start();
        }
        guideBridge = new GuideCompanionBridge(this, guideService);
        guideBridge.start();
        guideGui = new GuideChestGui(guideService);
        guideGuiListener = new GuideChestGui.Listener(guideGui);
        getServer().getPluginManager().registerEvents(guideService, this);
        getServer().getPluginManager().registerEvents(guideGuiListener, this);
        Bukkit.getServicesManager()
                .register(
                        AdventureGuideSink.class,
                        guideService,
                        this,
                        org.bukkit.plugin.ServicePriority.Normal);
        if (getCommand("guide") != null) {
            GuideCommand guideCommand = new GuideCommand(guideService, guideGui, guideBridge);
            getCommand("guide").setExecutor(guideCommand);
            getCommand("guide").setTabCompleter(guideCommand);
        }
        // 起動時点でオンラインのプレイヤー（/reload 等）には保存済み criteria の再付与だけ行う（遡及なし）。
        for (Player online : Bukkit.getOnlinePlayers()) {
            guideService.syncOnJoin(online.getUniqueId());
        }
        getLogger().info("B-287 adventure guide enabled");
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
