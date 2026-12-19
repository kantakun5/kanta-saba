package dev.fugu.gacha;

import dev.fugu.api.currency.CurrencyService;
import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.Location;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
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
    private GachaReelGui reelGui;
    private NamespacedKey ticketUpgradeRecipeKey;
    private NamespacedKey ticketDowngradeRecipeKey;
    private Runnable hubPanelCleanup;

    // B-248 Wave 0 contracts. The ledger DB itself is opened only via initializeGachaLedgerDb
    // (Lane A1 supplies the YAML migration callback during onEnable wiring); creating it here
    // would pre-empt the documented saveDefaultConfig -> decision tree -> recovery -> config
    // migration order, so Wave 0 keeps existing behaviour intact.
    private GachaLedgerDb gachaLedgerDb;
    private LoginEpochRegistry loginEpochRegistry;
    private GachaDropPityPolicy dropPityPolicy;
    private volatile boolean shuttingDown;
    private volatile CrazyMobTicketResolver crazyMobTicketResolver;
    private volatile SilkChestTicketResolver silkChestTicketResolver;
    private volatile FishingTicketResolver fishingTicketResolver;

    /** Lane A1 resolver for the CRAZY_MOB one-kill pity path (design contract 5.2). */
    @FunctionalInterface
    public interface CrazyMobTicketResolver {
        CrazyMobAttemptResult resolve(Player killer, UUID mobUuid, double ticketChance);
    }

    /** Lane A1 resolver for the SILK pity path; called only after the silk probability passed. */
    @FunctionalInterface
    public interface SilkChestTicketResolver {
        boolean resolve(Player player, Location at, UUID attemptId);
    }

    /** Lane A1 resolver for rod/cast-net fishing pity (authoritative ids already captured). */
    public interface FishingTicketResolver {
        void rollRod(Player player, boolean openWater, UUID caughtEntityUuid);

        void rollCastNet(Player player, boolean openWater, UUID castBatchUuid, int fishIndex, UUID itemUuid);
    }

    @Override
    public void onEnable() {
        shuttingDown = false;
        saveDefaultConfig();
        // B-248: Core-mail transfer is forbidden outright — check BEFORE any startup recovery.
        if (getConfig().getBoolean("delivery.core-mail-transfer-enabled", false)) {
            getLogger().severe(
                    "FuguGacha fail-closed: delivery.core-mail-transfer-enabled=true is forbidden (B-248)");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        // Raw schema-version read: non-numeric/broken types fail closed instead of coercing to 0.
        Object rawSchemaVersion = getConfig().get(GachaConfigMigration.SCHEMA_VERSION_KEY);
        if (rawSchemaVersion != null && !(rawSchemaVersion instanceof Number)) {
            getLogger().severe("FuguGacha fail-closed: config-schema-version has invalid type");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        // B-248 init order (design 1.1): decision tree + YAML migration callback -> ledger startup
        // + recovery (3a->3b->3c->3d) -> config migration -> Core-mail fail-closed -> resolvers.
        loginEpochRegistry = new LoginEpochRegistry();
        dropPityPolicy = GachaDropPityPolicy.fromConfig(getConfig());
        gachaLedgerDb = new GachaLedgerDb(getDataFolder().toPath(), getLogger());
        GachaLedgerYamlMigration yamlMigration = new GachaLedgerYamlMigration(getLogger());
        try {
            boolean schemaV2 = rawSchemaVersion instanceof Number rn && rn.doubleValue() >= 2;
            GachaLedgerDb.StartupResult startup =
                    gachaLedgerDb.startupInitialize(
                            yamlMigration.probe(getDataFolder().toPath()),
                            yamlMigration.callback(),
                            schemaV2);
            getLogger().info("gacha ledger startup: " + startup);
        } catch (RuntimeException ex) {
            getLogger().log(java.util.logging.Level.SEVERE,
                    "FuguGacha fail-closed: gacha-ledger.db startup rejected (see ledger log)", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (!gachaLedgerDb.isOpen() || gachaLedgerDb.isFailClosed()) {
            getLogger().severe("FuguGacha fail-closed: ledger not open after startup");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        long jpCapEarly = getConfig().getLong("casino-jackpot-cap-minor", CasinoStatsStore.DEFAULT_JACKPOT_CAP_MINOR);
        int jpContribEarly = getConfig().getInt("casino-jackpot-contrib-bps", CasinoStatsStore.DEFAULT_JACKPOT_CONTRIB_BPS);
        casinoStats = CasinoStatsStore.open(new File(getDataFolder(), "casino.db"), getLogger(), jpCapEarly, jpContribEarly);
        final CasinoStatsStore statsForHooks = casinoStats;
        // B-279 D-5 phase 1 (design §3.6): Core charge lookup BEFORE runStartupRecovery/stage3a
        // freezes PENDING_CHARGE rows. Read-only; UNSUPPORTED/ERROR/timeout simply keep the
        // legacy CHARGE_UNKNOWN_FROZEN outcome. The same service backs the RecoveryHooks
        // lookupPendingCharge consulted again (cached) inside runStartupRecovery.
        GachaRecoveryService recoveryService =
                new GachaRecoveryService(
                        gachaLedgerDb,
                        () -> {
                            var rsp =
                                    getServer().getServicesManager().getRegistration(CurrencyService.class);
                            return rsp == null ? null : rsp.getProvider();
                        },
                        getLogger());
        try {
            recoveryService.runPendingChargeLookupPhase();
        } catch (RuntimeException ex) {
            getLogger()
                    .log(
                            java.util.logging.Level.WARNING,
                            "gacha pending-charge lookup phase failed (rows keep legacy freeze)",
                            ex);
        }
        GachaLedgerDb.RecoveryReport recovery =
                gachaLedgerDb.runStartupRecovery(
                        new GachaLedgerDb.RecoveryHooks() {
                            @Override
                            public GachaLedgerDb.PendingChargeDecision lookupPendingCharge(
                                    GachaLedgerDb.PaymentAttemptRow row) {
                                return recoveryService.lookupPendingCharge(row);
                            }
                            @Override
                            public GachaLedgerDb.SlotStatsRedriveResult redriveRoundStats(
                                    String spinId, RoundStatsSnapshot snapshot) {
                                return switch (statsForHooks.recordRoundBySpinId(spinId, snapshot)) {
                                    case RECORDED, ALREADY_RECORDED -> GachaLedgerDb.SlotStatsRedriveResult.RECORDED;
                                    case CONFLICT_FROZEN -> GachaLedgerDb.SlotStatsRedriveResult.CONFLICT_FROZEN;
                                };
                            }

                            @Override
                            public GachaLedgerDb.JackpotReconcileResult reconcileJackpot(
                                    String spinId, GachaLedgerDb.SlotSpinRow row) {
                                // casino.db claim states map onto slot_spins.jackpot_state
                                // vocabulary (CLAIMED -> JACKPOT_UNKNOWN_FROZEN,
                                // TRANSFERRED -> COMMITTED); raw casino states are never persisted.
                                return statsForHooks
                                        .getJackpotClaim(spinId)
                                        .map(c -> new GachaLedgerDb.JackpotReconcileResult(
                                                GachaLedgerDb.mapCasinoJackpotClaimState(c.state()),
                                                c.opId(), c.claimMinor()))
                                        .orElseGet(GachaLedgerDb.JackpotReconcileResult::unknownFrozen);
                            }
                        });
        getLogger().info("gacha ledger startup recovery (3a-3d): " + recovery);
        try {
            GachaConfigMigration.MigrationResult migration =
                    GachaConfigMigration.migrateFile(new File(getDataFolder(), "config.yml"), false);
            if (migration.isFailClosed()) {
                getLogger().severe("FuguGacha fail-closed: unknown config schema version/type");
                getServer().getPluginManager().disablePlugin(this);
                return;
            }
            reloadConfig();
        } catch (RuntimeException ex) {
            getLogger().log(java.util.logging.Level.SEVERE,
                    "FuguGacha fail-closed: config migration failed", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        dropPityPolicy = GachaDropPityPolicy.fromConfig(getConfig());
        JaLang.load(getResource("lang/ja_jp.json"), getLogger());
        // B-279 A-6/D-8 startup fail-closed (design §3.5): invalid gokujo/level-band/reroll/
        // free-spin config disables the plugin with a clear log, exactly like
        // delivery.core-mail-transfer-enabled above, instead of escaping onEnable.
        try {
            validateStartupConfig(getConfig());
        } catch (RuntimeException ex) {
            getLogger()
                    .log(
                            java.util.logging.Level.SEVERE,
                            "FuguGacha fail-closed: invalid gacha config (B-279 A-6/D-8): "
                                    + ex.getMessage(),
                            ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            pullService = new GachaPullService(this);
        } catch (RuntimeException ex) {
            getLogger()
                    .log(
                            java.util.logging.Level.SEVERE,
                            "FuguGacha fail-closed: gacha core construction rejected invalid config (B-279 A-6/D-8)",
                            ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        pullService.bindLedger(gachaLedgerDb, loginEpochRegistry);
        pullService.pity().bindLedger(gachaLedgerDb);
        GachaDropPityService dropPityService =
                new GachaDropPityService(this, gachaLedgerDb, pullService, dropPityPolicy);
        setCrazyMobTicketResolver(dropPityService);
        setSilkChestTicketResolver(dropPityService);
        setFishingTicketResolver(dropPityService);
        getServer().getPluginManager().registerEvents(loginEpochRegistry, this);
        // B-279 D-5 login recovery: ticket-consumption re-verification on join (S1 entry point).
        // Registered right after LoginEpochRegistry so the login epoch exists for its capture.
        getServer()
                .getPluginManager()
                .registerEvents(new GachaLoginRecoveryListener(pullService, getLogger()), this);
        getServer()
                .getServicesManager()
                .register(GachaTicketShopService.class, pullService, this, ServicePriority.Normal);
        chestClaims = new GachaChestClaimStore(getDataFolder(), getLogger());
        resourcePackService = new GachaResourcePackService(this);
        resourcePackService.start();
        reelGui = new GachaReelGui(this, pullService);
        pullService.setReelGui(reelGui);
        // B-279 D-5 phase 2: auto-refulfill charge-confirmed attempts without a completion row
        // (S1 refulfill entry point re-checks completion in its TX). Runs during onEnable,
        // before listeners/commands are live; failures keep the frozen state.
        try {
            recoveryService.refulfillConfirmedAttempts(
                    attemptId -> pullService.refulfillPaymentAttemptFromRecovery(attemptId));
        } catch (RuntimeException ex) {
            getLogger()
                    .log(
                            java.util.logging.Level.WARNING,
                            "gacha startup refulfill phase failed (attempts stay frozen)",
                            ex);
        }
        casinoWagers = CasinoWagerBook.load(new File(getDataFolder(), "casino-wagers.yml"), getLogger());
        CasinoWagerGate wagerGate =
                new CasinoWagerGate(
                        casinoWagers,
                        new BukkitJobsGross(getLogger()),
                        CasinoWagerGate.settings(this),
                        Instant::now);
        wagerGate.bindLedger(gachaLedgerDb);
        long jpCap = getConfig().getLong("casino-jackpot-cap-minor", CasinoStatsStore.DEFAULT_JACKPOT_CAP_MINOR);
        int jpContrib = getConfig().getInt("casino-jackpot-contrib-bps", CasinoStatsStore.DEFAULT_JACKPOT_CONTRIB_BPS);
        if (casinoStats == null) {
            casinoStats = CasinoStatsStore.open(new File(getDataFolder(), "casino.db"), getLogger(), jpCap, jpContrib);
        }
        coinflipService = new CoinflipService(this, wagerGate);
        coinflipService.setStatsStore(casinoStats);
        coinflipService.start();
        blackjackService = new BlackjackService(this, wagerGate);
        blackjackService.setStatsStore(casinoStats);
        blackjackService.start();
        SlotReelGui slotReelGui = new SlotReelGui(this);
        slotService = new SlotService(this, slotReelGui, pullService, wagerGate);
        slotService.setStatsStore(casinoStats);
        slotService.setLedger(gachaLedgerDb, dropPityService);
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
        GachaTicketListener ticketListener = new GachaTicketListener(pullService);
        SlotMachineListener slotMachineListener = new SlotMachineListener(slotMachineManager);
        // B-279 A-1 (EC105): wire the slot<->gacha mutual-exclusion ports the S1 listeners
        // expose (interface setters). Detection is name/interface based so this compiles and
        // runs against either the pre-S1 listeners (port absent, logged) or the S1 ports.
        wireMutualBusyExclusion(ticketListener, slotMachineListener);
        getServer().getPluginManager().registerEvents(ticketListener, this);
        getServer().getPluginManager().registerEvents(new GachaReelGuiListener(reelGui), this);
        getServer().getPluginManager().registerEvents(new SlotReelGuiListener(slotService), this);
        getServer().getPluginManager().registerEvents(slotMachineListener, this);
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
        chestListener = new GachaChestListener(this, pullService, chestClaims);
        chestListener.bindLedger(gachaLedgerDb, dropPityService, dropPityPolicy);
        getServer().getPluginManager().registerEvents(chestListener, this);
        getServer()
                .getPluginManager()
                .registerEvents(new GachaFishingListener(this, pullService), this);
        GachaMenuGui gachaMenu = new GachaMenuGui(this, pullService);
        gachaBridge = new GachaCompanionBridge(this, pullService, gachaMenu);
        gachaBridge.bindLedger(gachaLedgerDb, dropPityPolicy);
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
            var gacha = new GachaCommand(pullService, resourcePackService, gachaMenu, gachaBridge, reelGui);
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
        shuttingDown = true;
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
        // B-248 close order: SlotFx displays first, then machine manager, then slot service
        // (state-check only), then pull service; casino.db closes (checkpoint-verified) before
        // gacha-ledger.db closes last.
        SlotFx.cleanupAll();
        if (reelGui != null) reelGui.cleanupAll();
        if (slotMachineManager != null) {
            slotMachineManager.shutdown();
        }
        if (slotService != null) {
            slotService.shutdown();
        }
        if (casinoWagers != null && (gachaLedgerDb == null || !gachaLedgerDb.isOpen())) {
            casinoWagers.save();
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
        if (casinoStats != null) {
            casinoStats.close();
        }
        if (chestClaims != null) {
            chestClaims.save();
        }
        if (loginEpochRegistry != null) {
            loginEpochRegistry.clearAll();
        }
        // Last: checkpoint (TRUNCATE) + close inside GachaLedgerDb.close().
        if (gachaLedgerDb != null) {
            gachaLedgerDb.close();
            gachaLedgerDb = null;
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
        FishingTicketResolver resolver = fishingTicketResolver;
        if (resolver != null && gachaLedgerDb != null && gachaLedgerDb.isOpen()
                && !gachaLedgerDb.isFailClosed()) {
            // Legacy two-arg entry (job-skill integration): rod pity with a one-shot dedup key.
            resolver.rollRod(player, openWater, null);
            return;
        }
        GachaFishingListener.roll(pullService, player, openWater);
    }

    /**
     * Rod fishing with the authoritative caught-entity id ({@code fish-rod:<uuid>} dedup key).
     * Lane A1's resolver owns natural+pity counting; without it the legacy rod roll is preserved.
     */
    public void rollFishingCatchTickets(Player player, boolean openWater, UUID caughtEntityUuid) {
        if (player == null) {
            return;
        }
        FishingTicketResolver resolver = fishingTicketResolver;
        if (resolver != null) {
            resolver.rollRod(player, openWater, caughtEntityUuid);
            return;
        }
        rollFishingCatchTickets(player, openWater);
    }

    /**
     * Cast-net fishing with the starter ids captured by {@code JobSkillCastNet} (design 5.2):
     * {@code fish-net:<castBatchUuid>:<fishIndex>:<itemUuid>}. Falls back to the legacy per-fish
     * roll until Lane A1/B2 wiring registers a resolver.
     */
    public void rollFishingCastNetTickets(
            Player player, boolean openWater, UUID castBatchUuid, int fishIndex, UUID itemUuid) {
        if (player == null) {
            return;
        }
        FishingTicketResolver resolver = fishingTicketResolver;
        if (resolver != null && dropPityPolicy != null && dropPityPolicy.castNetEnabled()) {
            resolver.rollCastNet(player, openWater, castBatchUuid, fishIndex, itemUuid);
            return;
        }
        if (resolver != null) {
            // Cast-net pity explicitly disabled: preserve the existing natural-only roll
            // (no pity TX, no rod resolver dedup).
            GachaFishingListener.roll(pullService, player, openWater);
            return;
        }
        rollFishingCatchTickets(player, openWater);
    }

    /** Alias for {@link #rollFishingCastNetTickets} under the legacy fishing entry-point name. */
    public void rollFishingCatchTickets(
            Player player, boolean openWater, UUID castBatchUuid, int fishIndex, UUID itemUuid) {
        rollFishingCastNetTickets(player, openWater, castBatchUuid, fishIndex, itemUuid);
    }

    /**
     * CRAZY_MOB one-kill resolution (design 5.2): the mob bridge calls this exactly once per
     * eligible single crazy-mob kill with the cause's {@code ticketChance}; FuguGacha (Lane A1
     * resolver) completes the natural roll, miss increment, pity firing and delivery. Without a
     * resolver or with the ledger fail-closed this returns {@code UNAVAILABLE} (never a legacy
     * fallback grant), matching the old-build {@code LinkageError} separation.
     */
    public CrazyMobAttemptResult resolveCrazyMobTicketAttempt(
            Player killer, UUID mobUuid, double ticketChance) {
        if (killer == null || mobUuid == null) {
            return CrazyMobAttemptResult.ineligible(mobUuid);
        }
        if (Double.isNaN(ticketChance) || ticketChance < 0.0 || ticketChance > 1.0) {
            return CrazyMobAttemptResult.ineligible(mobUuid);
        }
        CrazyMobTicketResolver resolver = crazyMobTicketResolver;
        if (resolver == null || gachaLedgerDb == null || !gachaLedgerDb.isOpen() || gachaLedgerDb.isFailClosed()) {
            return CrazyMobAttemptResult.unavailable(mobUuid);
        }
        if (dropPityPolicy != null && !dropPityPolicy.crazyMobEnabled()) {
            return CrazyMobAttemptResult.unavailable(mobUuid);
        }
        try {
            CrazyMobAttemptResult result = resolver.resolve(killer, mobUuid, ticketChance);
            return result == null ? CrazyMobAttemptResult.unavailable(mobUuid) : result;
        } catch (LinkageError ex) {
            return CrazyMobAttemptResult.unavailable(mobUuid);
        }
    }

    /**
     * SILK pity entry point for {@code ToolEnchantListener.onSilkChestProc}: call only after the
     * existing silk probability has passed, with the authoritative {@code BlockBreakEvent} unit
     * {@code attemptId} (never mint a new id on duplicate notification). A {@code null} attemptId
     * is the legacy no-id shim and is refused as unavailable without touching supply. Without an
     * A1 resolver the legacy overworld-chest roll is preserved.
     *
     * @return true when the attempt was handled (resolver accepted or legacy roll performed)
     */
    public boolean trySilkChestRoll(Player player, Location at, UUID attemptId) {
        if (player == null || !player.isOnline() || attemptId == null) {
            return false;
        }
        if (player.getGameMode() == org.bukkit.GameMode.CREATIVE
                || player.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
            return false;
        }
        SilkChestTicketResolver resolver = silkChestTicketResolver;
        if (resolver != null) {
            try {
                return resolver.resolve(player, at, attemptId);
            } catch (LinkageError ex) {
                return false;
            }
        }
        return false; // no resolver: fail closed, never a legacy unverified grant
    }

    /** Legacy no-id silk shim: refused (returns false signalled via no-supply) in Wave 0. */
    public boolean trySilkChestRoll(Player player, Location at) {
        return trySilkChestRoll(player, at, null);
    }

    public void setCrazyMobTicketResolver(CrazyMobTicketResolver resolver) {
        this.crazyMobTicketResolver = resolver;
    }

    public void setSilkChestTicketResolver(SilkChestTicketResolver resolver) {
        this.silkChestTicketResolver = resolver;
    }

    public void setFishingTicketResolver(FishingTicketResolver resolver) {
        this.fishingTicketResolver = resolver;
    }

    public GachaLedgerDb getGachaLedgerDb() {
        return gachaLedgerDb;
    }

    public GachaLedgerDb gachaLedgerDb() {
        return gachaLedgerDb;
    }

    public LoginEpochRegistry getLoginEpochRegistry() {
        return loginEpochRegistry;
    }

    public LoginEpochRegistry loginEpochRegistry() {
        return loginEpochRegistry;
    }

    public GachaDropPityPolicy getDropPityPolicy() {
        return dropPityPolicy;
    }

    public GachaDropPityPolicy dropPityPolicy() {
        return dropPityPolicy;
    }

    public boolean isShuttingDown() {
        return shuttingDown;
    }

    public long currentBootGeneration() {
        return gachaLedgerDb == null ? 0L : gachaLedgerDb.currentBootGeneration();
    }

    /**
     * Opens the Wave-0 ledger through the Step 1/2/3 decision tree. Lane A1 wiring calls this
     * during {@code onEnable} after {@code saveDefaultConfig()} and before config migration,
     * supplying the YAML migration callback; Wave 0 intentionally does not call it yet.
     */
    public GachaLedgerDb.StartupResult initializeGachaLedgerDb(
            GachaLedgerDb.YamlMigrationCallback migration) {
        if (gachaLedgerDb == null) {
            gachaLedgerDb = new GachaLedgerDb(Path.of(getDataFolder().getPath()), getLogger());
        }
        Object rawSchema = getConfig().get(GachaConfigMigration.SCHEMA_VERSION_KEY);
        if (rawSchema != null && !(rawSchema instanceof Number)) {
            throw new IllegalStateException("config-schema-version has invalid type");
        }
        boolean schemaV2 = rawSchema instanceof Number rn && rn.doubleValue() >= 2;
        return gachaLedgerDb.startupInitialize(
                GachaLedgerDb.defaultYamlProbe(gachaLedgerDb.pluginDir()), migration, schemaV2);
    }

    public GachaLedgerDb.StartupResult initializeGachaLedgerDb() {
        return initializeGachaLedgerDb(null);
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

    /**
     * B-279 A-6/D-8 startup config validation (design §3.5). Runs the same constructors
     * {@code GachaPullService} uses (so S1's stricter fail-closed checks apply) plus explicit
     * range checks that also hold against the pre-S1 clamping constructors. Every bundled
     * {@code config.yml} default is inside all ranges. Package-private static for unit tests.
     */
    static void validateStartupConfig(FileConfiguration config) {
        Objects.requireNonNull(config, "config");
        double freeSpin = config.getDouble("free-spin-chance-percent", 3.0);
        if (!Double.isFinite(freeSpin) || freeSpin < 0.0 || freeSpin > 100.0) {
            throw new IllegalArgumentException(
                    "free-spin-chance-percent must be finite 0..100: " + freeSpin);
        }
        int mainWeight = config.getInt("level-band-main-weight", GachaLevelBands.DEFAULT_MAIN_WEIGHT);
        int upsideWeight =
                config.getInt("level-band-upside-weight", GachaLevelBands.DEFAULT_UPSIDE_WEIGHT);
        if (mainWeight <= 0 || upsideWeight <= 0) {
            throw new IllegalArgumentException(
                    "level-band weights must be > 0: main=" + mainWeight + " upside=" + upsideWeight);
        }
        // Throws on enchant-max-level < 1 (and, after S1 D-8, on either weight <= 0).
        GachaLevelBands.fromConfig(config);

        double winChance =
                config.getDouble("gokujo.win-chance-percent", GokujoPrizePool.DEFAULT_WIN_CHANCE_PERCENT);
        if (!Double.isFinite(winChance) || winChance < 0.0 || winChance > 100.0) {
            throw new IllegalArgumentException(
                    "gokujo.win-chance-percent must be finite 0..100: " + winChance);
        }
        validateGokujoPrizes(config);
        // Throws after S1 A-6 on empty prizes / blank id-label / weight <= 0.
        GokujoPrizePool pool = GokujoPrizePool.fromConfig(config);
        if (!Double.isFinite(pool.winChancePercent())
                || pool.winChancePercent() < 0.0
                || pool.winChancePercent() > 100.0) {
            throw new IllegalArgumentException(
                    "gokujo.win-chance-percent must be finite 0..100: " + pool.winChancePercent());
        }

        long dirtItem = config.getLong("reroll-cost-dirt-item-minor", GachaRerollCosts.DEFAULT_DIRT_ITEM);
        long dirtEnchant =
                config.getLong("reroll-cost-dirt-enchant-minor", GachaRerollCosts.DEFAULT_DIRT_ENCHANT);
        long dirtLevel =
                config.getLong("reroll-cost-dirt-level-minor", GachaRerollCosts.DEFAULT_DIRT_LEVEL);
        if (dirtItem < 0L || dirtEnchant < 0L || dirtLevel < 0L) {
            throw new IllegalArgumentException(
                    "reroll dirt costs must be >= 0: item="
                            + dirtItem
                            + " enchant="
                            + dirtEnchant
                            + " level="
                            + dirtLevel);
        }
        GachaRerollCosts costs = GachaRerollCosts.fromConfig(config);
        // Force the largest FULL computation (S1 EC398): overflow/int-cap violations throw here
        // instead of surfacing at player reroll time.
        long fullMorimori = costs.cost(GachaTicketItems.Rarity.MORIMORI, GachaRerollMode.FULL);
        if (fullMorimori < 0L) {
            throw new IllegalArgumentException("reroll FULL cost overflowed for MORIMORI");
        }
    }

    private static void validateGokujoPrizes(FileConfiguration config) {
        java.util.List<?> rawList = config.getList("gokujo.prizes");
        var section = config.getConfigurationSection("gokujo.prizes");
        boolean hasList = rawList != null && !rawList.isEmpty();
        boolean hasSection = section != null && !section.getKeys(false).isEmpty();
        if (!hasList && !hasSection) {
            throw new IllegalArgumentException("gokujo.prizes must not be empty");
        }
        if (hasList) {
            for (Object entry : rawList) {
                String id = null;
                String label = null;
                Object weight = null;
                if (entry instanceof java.util.Map<?, ?> map) {
                    id = map.get("id") == null ? null : String.valueOf(map.get("id"));
                    label = map.get("label") == null ? null : String.valueOf(map.get("label"));
                    weight = map.get("weight");
                } else if (entry instanceof org.bukkit.configuration.ConfigurationSection entrySection) {
                    id = entrySection.getString("id");
                    label = entrySection.getString("label");
                    weight = entrySection.get("weight");
                }
                if (id == null || id.isBlank() || label == null || label.isBlank()) {
                    throw new IllegalArgumentException("gokujo prize id/label must not be blank");
                }
                if (weight instanceof Number number && number.longValue() <= 0L) {
                    throw new IllegalArgumentException("gokujo prize weight must be > 0: " + id);
                }
            }
        }
        if (hasSection) {
            for (String key : section.getKeys(false)) {
                var prize = section.getConfigurationSection(key);
                if (prize == null) {
                    continue;
                }
                String id = prize.getString("id");
                String label = prize.getString("label");
                if (id == null || id.isBlank() || label == null || label.isBlank()) {
                    throw new IllegalArgumentException("gokujo prize id/label must not be blank");
                }
                if (prize.isSet("weight") && prize.getLong("weight", 1L) <= 0L) {
                    throw new IllegalArgumentException("gokujo prize weight must be > 0: " + id);
                }
            }
        }
    }

    /**
     * B-279 A-1 wiring: inject the mutual busy predicates into the S1 listener ports. The slot
     * predicate is seated-or-spinning; the gacha predicate prefers the S1 {@code isBusyFor}
     * entry point when present and otherwise falls back to {@code isBusy} plus a live session.
     * Port detection is reflective (single-arg setter with a functional-interface parameter) so
     * the wiring compiles before the S1 port lands and activates automatically once it does; a
     * missing port is logged, never fatal.
     */
    private void wireMutualBusyExclusion(GachaTicketListener ticketListener, SlotMachineListener slotListener) {
        Predicate<UUID> slotBusy =
                playerId -> {
                    if (playerId == null) {
                        return false;
                    }
                    Player player = getServer().getPlayer(playerId);
                    if (player != null && slotMachineManager != null) {
                        try {
                            if (slotMachineManager.liveForSeated(player) != null) {
                                return true;
                            }
                        } catch (RuntimeException ignored) {
                            // fall through to the spinning check below
                        }
                    }
                    return slotService != null && slotService.isSpinning(playerId);
                };
        Method gachaBusyFor = null;
        if (pullService != null) {
            try {
                gachaBusyFor = pullService.getClass().getMethod("isBusyFor", UUID.class);
            } catch (NoSuchMethodException ignored) {
                gachaBusyFor = null;
            }
        }
        final Method busyForMethod = gachaBusyFor;
        Predicate<UUID> gachaBusy =
                playerId -> {
                    if (playerId == null || pullService == null) {
                        return false;
                    }
                    if (busyForMethod != null) {
                        try {
                            Object result = busyForMethod.invoke(pullService, playerId);
                            if (result instanceof Boolean bool) {
                                return bool;
                            }
                        } catch (ReflectiveOperationException ignored) {
                            // fall through to the legacy check
                        }
                    }
                    return pullService.isBusy(playerId)
                            || (pullService.sessions() != null
                                    && pullService.sessions().get(playerId) != null);
                };
        boolean ticketWired =
                wireBusyChecker(
                        ticketListener,
                        new String[] {
                            "setSlotBusyChecker",
                            "setSlotBusyCheck",
                            "setSlotBusyPredicate",
                            "setSlotMachineBusyChecker",
                            "setBusyChecker",
                            "setExternalBusyChecker"
                        },
                        slotBusy);
        boolean slotWired =
                wireBusyChecker(
                        slotListener,
                        new String[] {
                            "setGachaBusyChecker",
                            "setGachaBusyCheck",
                            "setGachaBusyPredicate",
                            "setGachaBusyFor",
                            "setBusyChecker",
                            "setExternalBusyChecker"
                        },
                        gachaBusy);
        getLogger()
                .info(
                        "B-279 A-1 mutual busy-exclusion wiring: ticketListener(slotBusy)="
                                + ticketWired
                                + " slotListener(gachaBusy)="
                                + slotWired);
        if (!ticketWired || !slotWired) {
            getLogger()
                    .warning(
                            "B-279 A-1: busy-checker port not found on an S1 listener; mutual exclusion relies on the S1 listener-internal check");
        }
    }

    private boolean wireBusyChecker(Object target, String[] candidateNames, Predicate<UUID> busy) {
        if (target == null || busy == null) {
            return false;
        }
        // Named candidates first, then any other single-arg *busy* setter the S1 listener may
        // expose (its parameter must still be a functional interface / Predicate alike).
        java.util.List<String> names = new java.util.ArrayList<>(java.util.List.of(candidateNames));
        for (Method method : target.getClass().getMethods()) {
            String methodName = method.getName();
            if (method.getParameterCount() == 1
                    && methodName.toLowerCase(java.util.Locale.ROOT).contains("busy")
                    && !names.contains(methodName)) {
                names.add(methodName);
            }
        }
        for (String name : names) {
            for (Method method : target.getClass().getMethods()) {
                if (!method.getName().equals(name) || method.getParameterCount() != 1) {
                    continue;
                }
                Class<?> param = method.getParameterTypes()[0];
                Object argument;
                if (param.isInstance(busy)) {
                    argument = busy;
                } else if (param.isInterface()) {
                    InvocationHandler handler =
                            (proxy, invoked, callArgs) -> {
                                if ("toString".equals(invoked.getName())) {
                                    return "B279BusyCheckerProxy";
                                }
                                UUID id = null;
                                if (callArgs != null) {
                                    for (Object callArg : callArgs) {
                                        if (callArg instanceof UUID uuid) {
                                            id = uuid;
                                        } else if (callArg instanceof Player playerArg) {
                                            id = playerArg.getUniqueId();
                                        }
                                    }
                                }
                                if (id == null) {
                                    Class<?> returnType = invoked.getReturnType();
                                    if (returnType == boolean.class || returnType == Boolean.class) {
                                        return Boolean.FALSE;
                                    }
                                    return null;
                                }
                                return busy.test(id);
                            };
                    try {
                        argument =
                                Proxy.newProxyInstance(
                                        param.getClassLoader(), new Class<?>[] {param}, handler);
                    } catch (RuntimeException ex) {
                        continue;
                    }
                } else {
                    continue;
                }
                try {
                    method.invoke(target, argument);
                    return true;
                } catch (ReflectiveOperationException ex) {
                    getLogger()
                            .log(
                                    java.util.logging.Level.WARNING,
                                    "B-279 A-1 busy-checker injection failed method=" + name,
                                    ex);
                }
            }
        }
        return false;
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
