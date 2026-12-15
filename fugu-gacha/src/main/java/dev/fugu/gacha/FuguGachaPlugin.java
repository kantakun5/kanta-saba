package dev.fugu.gacha;

import java.io.File;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.bukkit.Location;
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
    private CasinoWagerBook casinoWagers;
    private CasinoStatsStore casinoStats;
    private CrashService crashService;
    private RouletteService rouletteService;
    private CasinoCompanionBridge casinoBridge;
    private GachaCompanionBridge gachaBridge;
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
        GachaLedgerDb.RecoveryReport recovery =
                gachaLedgerDb.runStartupRecovery(
                        new GachaLedgerDb.RecoveryHooks() {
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
        pullService = new GachaPullService(this);
        pullService.bindLedger(gachaLedgerDb, loginEpochRegistry);
        pullService.pity().bindLedger(gachaLedgerDb);
        GachaDropPityService dropPityService =
                new GachaDropPityService(this, gachaLedgerDb, pullService, dropPityPolicy);
        setCrazyMobTicketResolver(dropPityService);
        setSilkChestTicketResolver(dropPityService);
        setFishingTicketResolver(dropPityService);
        getServer().getPluginManager().registerEvents(loginEpochRegistry, this);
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
        slotMachineManager = new SlotMachineManager(this, slotService, slotStore);
        slotMachineManager.start();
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

    @Override
    public void onDisable() {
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
