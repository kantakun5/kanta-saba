package dev.fugu.enchant;

import dev.fugu.core.api.EnchantBridgeQuery;
import dev.fugu.enchant.forge.ForgeAnvilListener;
import dev.fugu.enchant.forge.ForgeClassicGui;
import dev.fugu.enchant.forge.ForgeCommand;
import dev.fugu.enchant.forge.ForgeCompanionBridge;
import dev.fugu.enchant.forge.ForgeEconomyBridge;
import dev.fugu.enchant.forge.ForgeSessionService;
import dev.fugu.enchant.forge.ForgeWorldStage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

public final class FuguEnchantBridgePlugin extends JavaPlugin {
    private EnchantBridgeConfig bridgeConfig;
    private EnchantLoreService loreService;
    private DroppedEnchantItemListener dropRecovery;
    private PlacedEnchantSnapshotListener placedSnapshots;
    private PlacedBlockTracker placedBlocks;
    private MovementEnchantListener movement;
    private ToolEnchantListener tools;
    private ExternalMiningVisualCompatListener externalMiningCompat;
    private RangedEnchantListener ranged;
    private TridentEnchantBridgeListener trident;
    private PiercingReachListener piercing;
    private ForgeWorldStage forgeWorldStage;
    private ForgeSessionService forgeSessionService;
    private ForgeCompanionBridge forgeCompanionBridge;
    private EnchantLoreListener loreListener;
    private MendingOpsStore mendingStore;
    private BetterMendingListener betterMending;
    private EnchantActionGuardHelper guardHelper;
    private final AtomicLong configGeneration = new AtomicLong(1L);
    private boolean additionalFeaturesAllowedFlag = true;

    @Override
    public void onEnable() {
        FileConfiguration loadedConfig = loadStrictConfig();
        bridgeConfig = new EnchantBridgeConfig(loadedConfig, additionalFeaturesAllowedFlag);
        DropRecoveryConfig dropRecoveryConfig = new DropRecoveryConfig(loadedConfig);
        boolean statLore = loadedConfig.getBoolean("stat-lore", true);
        mendingStore =
                new MendingOpsStore(
                        getDataFolder().toPath().resolve(MendingOpsStore.DB_FILE_NAME), getLogger());
        boolean mendingOpened = mendingStore.open();
        if (mendingOpened) {
            EnchantDiagCommand.logBootIdentity(getLogger(), mendingStore);
        } else {
            getLogger().warning("mending-ops.db unavailable; BetterMending intake stays closed");
        }
        guardHelper = createGuardHelper();
        EnchantDiagCommand diagCommand = new EnchantDiagCommand(this, mendingStore, guardHelper);
        getServer().getPluginManager().registerEvents(diagCommand, this);
        var diagCmd = getCommand("enchantbridge");
        if (diagCmd != null) {
            diagCmd.setExecutor(diagCommand);
            diagCmd.setTabCompleter(diagCommand);
        }
        loreService = new EnchantLoreService(bridgeConfig, this, statLore);
        getServer().getPluginManager().registerEvents(new LastPlayerDamager(this), this);
        getServer().getPluginManager().registerEvents(new CombatEnchantListener(bridgeConfig), this);
        getServer()
                .getPluginManager()
                .registerEvents(new ArmorEnchantListener(bridgeConfig, this), this);
        tools = new ToolEnchantListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(tools, this);
        tools.start();
        getServer()
                .getPluginManager()
                .registerEvents(new DurabilityEnchantListener(bridgeConfig, this), this);
        getServer().getPluginManager().registerEvents(new LootingEnchantListener(bridgeConfig), this);
        ranged = new RangedEnchantListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(ranged, this);
        ranged.start();
        trident = new TridentEnchantBridgeListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(trident, this);
        trident.start();
        BlockArmorEquipListener blockArmorEquip = new BlockArmorEquipListener(bridgeConfig);
        getServer().getPluginManager().registerEvents(blockArmorEquip, this);
        getServer()
                .getPluginManager()
                .registerEvents(new BindingCurseListener(bridgeConfig, this, loreService), this);
        getServer().getPluginManager().registerEvents(new VanishingCurseListener(bridgeConfig), this);
        movement = new MovementEnchantListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(movement, this);
        movement.start();
        loreListener = new EnchantLoreListener(loreService, this);
        getServer().getPluginManager().registerEvents(loreListener, this);
        loreListener.start();
        getServer()
                .getPluginManager()
                .registerEvents(new CraftEnchantListener(loreService, bridgeConfig, this), this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new GrindstoneEnchantListener(loreService, bridgeConfig, this), this);
        getServer()
                .getPluginManager()
                .registerEvents(new AnvilEnchantListener(loreService, bridgeConfig, this), this);
        getServer()
                .getPluginManager()
                .registerEvents(new GachaPrizeAnvilListener(), this);
        getServer()
                .getPluginManager()
                .registerEvents(new ConsumedEnchantListener(bridgeConfig), this);
        for (Player online : getServer().getOnlinePlayers()) {
            ConsumedEnchantStore.warm(online);
        }
        dropRecovery = new DroppedEnchantItemListener(this, loreService, dropRecoveryConfig);
        getServer().getPluginManager().registerEvents(dropRecovery, this);
        dropRecovery.start();
        placedSnapshots = new PlacedEnchantSnapshotListener(this, loreService, bridgeConfig);
        placedBlocks = new PlacedBlockTracker(this, bridgeConfig);
        tools.setPlacedSnapshots(placedSnapshots);
        tools.setPlacedBlocks(placedBlocks);
        tools.setLoreService(loreService);
        getServer().getPluginManager().registerEvents(placedSnapshots, this);
        getServer().getPluginManager().registerEvents(placedBlocks, this);
        placedSnapshots.start();
        externalMiningCompat = new ExternalMiningVisualCompatListener(bridgeConfig, this);
        externalMiningCompat.setPlacedBlocks(placedBlocks);
        externalMiningCompat.setPlacedSnapshots(placedSnapshots);
        externalMiningCompat.setGuardHelper(guardHelper);
        getServer().getPluginManager().registerEvents(externalMiningCompat, this);
        externalMiningCompat.start();
        getServer()
                .getPluginManager()
                .registerEvents(new PlacedVehicleSnapshotListener(this, loreService, bridgeConfig), this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new InfinityItemListener(
                                bridgeConfig, this, placedSnapshots, loreService),
                        this);
        piercing = new PiercingReachListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(piercing, this);
        piercing.start();
        getServer().getPluginManager().registerEvents(new LungeEnchantListener(bridgeConfig), this);
        EnchantBridgeQuery queryImpl =
                new EnchantBridgeQuery() {
                    @Override
                    public List<String> loadoutLines(UUID playerId) {
                        if (playerId == null || !bridgeConfig.enabled()) {
                            return List.of();
                        }
                        Player player = Bukkit.getPlayer(playerId);
                        if (player == null || !player.isOnline()) {
                            return List.of();
                        }
                        return EnchantLoadoutCatalog.lines(player, bridgeConfig);
                    }

                    @Override
                    public double sharpnessBonus(UUID playerId) {
                        if (playerId == null || !bridgeConfig.enabled()) {
                            return 0.0;
                        }
                        Player player = Bukkit.getPlayer(playerId);
                        if (player == null || !player.isOnline()) {
                            return 0.0;
                        }
                        int sharpness =
                                EnchantHands.mainOffSum(
                                        player,
                                        Enchantment.SHARPNESS,
                                        bridgeConfig.softCap(Enchantment.SHARPNESS));
                        if (sharpness <= 0) {
                            return 0.0;
                        }
                        return bridgeConfig.clampBonusDamage(0.5 * sharpness + 0.5);
                    }

                    @Override
                    public double protectionFlat(UUID playerId) {
                        if (playerId == null || !bridgeConfig.enabled()) {
                            return 0.0;
                        }
                        Player player = Bukkit.getPlayer(playerId);
                        if (player == null || !player.isOnline()) {
                            return 0.0;
                        }
                        int prot =
                                EnchantHands.gearPowerSum(
                                        player,
                                        Enchantment.PROTECTION,
                                        bridgeConfig.softCap(Enchantment.PROTECTION));
                        if (prot <= 0) {
                            return 0.0;
                        }
                        return bridgeConfig.clampFlatProtection(
                                bridgeConfig.protectionPerLevel() * prot);
                    }
                };
        Bukkit.getServicesManager()
                .register(EnchantBridgeQuery.class, queryImpl, this, ServicePriority.Normal);
        FuguEnchantCommand enchantCommand = new FuguEnchantCommand(this);
        var cmd = getCommand("fuguenchant");
        if (cmd != null) {
            cmd.setExecutor(enchantCommand);
            cmd.setTabCompleter(enchantCommand);
        } else {
            getLogger().warning("fuguenchant command missing from plugin.yml");
        }
        // B-202 Enchant Forge (Anvil Shift+Right-click, 3D world hammering + Companion tug-of-war UI)
        ForgeEconomyBridge forgeEconomy = new ForgeEconomyBridge(this);
        forgeWorldStage = new ForgeWorldStage(this);
        forgeSessionService =
                new ForgeSessionService(this, bridgeConfig, loreService, forgeEconomy, forgeWorldStage);
        blockArmorEquip.setBusyGuard(forgeSessionService::isForgeBusy);
        forgeCompanionBridge = new ForgeCompanionBridge(this, forgeSessionService);
        ForgeClassicGui forgeClassicGui = new ForgeClassicGui(forgeSessionService);
        forgeWorldStage.setMotionBroadcaster(forgeCompanionBridge::broadcastMotion);
        forgeSessionService.setSnapshotPusher(forgeCompanionBridge::pushSnapshot);
        forgeSessionService.setClassicGuiUpdater(forgeClassicGui::openOrUpdate);
        forgeCompanionBridge.register();
        forgeWorldStage.start();
        getServer().getPluginManager().registerEvents(forgeWorldStage, this);
        getServer().getPluginManager().registerEvents(forgeCompanionBridge, this);
        getServer().getPluginManager().registerEvents(forgeClassicGui, this);
        getServer()
                .getPluginManager()
                .registerEvents(new ForgeAnvilListener(forgeSessionService, forgeCompanionBridge), this);
        ForgeCommand forgeCommand = new ForgeCommand(forgeSessionService, forgeCompanionBridge);
        var forgeCmd = getCommand("forge");
        if (forgeCmd != null) {
            forgeCmd.setExecutor(forgeCommand);
            forgeCmd.setTabCompleter(forgeCommand);
        }
        betterMending =
                new BetterMendingListener(
                        this,
                        bridgeConfig,
                        loreService,
                        mendingStore,
                        forgeSessionService,
                        forgeWorldStage,
                        guardHelper,
                        configGeneration::get);
        betterMending.start();
        getServer().getPluginManager().registerEvents(betterMending, this);
        if (loreListener != null) {
            loreListener.setBetterMendingListener(betterMending);
        }
        registerQolSpis(forgeSessionService, forgeWorldStage);
        getLogger()
                .info(
                        "FuguEnchantBridge enabled (flat-prot+stat-lore="
                                + statLore
                                + "; dropRecovery="
                                + dropRecoveryConfig.enabled()
                                + "; ranged+trident+mace; flatCap="
                                + bridgeConfig.protectionFlatCap()
                                + ")");
    }

    /**
     * Lazily creates the action-guard helper through an inner holder (ForgeSmithingBridge-style
     * isolation): a missing/version-mismatched core-api surface must never abort {@code onEnable}.
     * Returns {@code null} (guard evaluation fails closed downstream) on any linkage failure.
     */
    private EnchantActionGuardHelper createGuardHelper() {
        try {
            return GuardHelperHolder.create(this);
        } catch (LinkageError | RuntimeException e) {
            getLogger()
                    .warning(
                            "QoL action guard helper unavailable (core-api linkage); "
                                    + "BetterMending guards will fail closed: "
                                    + e.getMessage());
            return null;
        }
    }

    private static final class GuardHelperHolder {
        private GuardHelperHolder() {}

        static EnchantActionGuardHelper create(FuguEnchantBridgePlugin plugin) {
            EnchantActionGuardHelper helper = new EnchantActionGuardHelper(plugin);
            helper.start();
            return helper;
        }
    }

    /**
     * Registers the three QoL SPI contracts. Isolated: any {@code LinkageError} (core-api surface
     * unavailable) is logged and skipped; stale own registrations are removed first.
     */
    private void registerQolSpis(ForgeSessionService sessions, ForgeWorldStage stage) {
        try {
            EnchantQolQueryBridge bridge =
                    new EnchantQolQueryBridge(
                            this, bridgeConfig, placedSnapshots, sessions, stage, mendingStore);
            bridge.refreshLoadGeneration();
            var services = Bukkit.getServicesManager();
            unregisterOwn(services, dev.fugu.api.qol.ProtectedBlockQuerySpi.class);
            unregisterOwn(services, dev.fugu.api.qol.PlayerActionGuardSpi.class);
            unregisterOwn(services, dev.fugu.api.qol.EnchantDurabilityQuerySpi.class);
            services.register(
                    dev.fugu.api.qol.ProtectedBlockQuerySpi.class, bridge, this, ServicePriority.Normal);
            services.register(
                    dev.fugu.api.qol.PlayerActionGuardSpi.class, bridge, this, ServicePriority.Normal);
            services.register(
                    dev.fugu.api.qol.EnchantDurabilityQuerySpi.class, bridge, this, ServicePriority.Normal);
            bridge.bumpRegistrationGeneration();
            if (guardHelper != null) {
                guardHelper.refreshInventory();
            }
        } catch (LinkageError e) {
            getLogger()
                    .warning("QoL SPI registration skipped (core-api unavailable): " + e.getMessage());
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void unregisterOwn(org.bukkit.plugin.ServicesManager services, Class<?> contract) {
        try {
            @SuppressWarnings("unchecked")
            java.util.Collection<org.bukkit.plugin.RegisteredServiceProvider<?>> registrations =
                    (java.util.Collection<org.bukkit.plugin.RegisteredServiceProvider<?>>)
                            (java.util.Collection) services.getRegistrations((Class) contract);
            for (org.bukkit.plugin.RegisteredServiceProvider<?> registration : registrations) {
                if (registration.getPlugin() == this) {
                    services.unregister((Class) contract, registration.getProvider());
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // best effort stale cleanup
        }
    }

    /**
     * Two-stage strict config load (B-243a section 2.3): raw SnakeYAML (duplicate keys forbidden,
     * {@code config-version: null} detected before Bukkit can strip it) followed by Bukkit
     * {@code YamlConfiguration}. Migration to v4 is persisted atomically with a preserved backup.
     */
    private FileConfiguration loadStrictConfig() {
        additionalFeaturesAllowedFlag = true;
        Path configPath = getDataFolder().toPath().resolve("config.yml");
        try {
            Files.createDirectories(configPath.getParent());
        } catch (IOException ignored) {
            // saveDefaultConfig will surface real problems below
        }
        if (!Files.exists(configPath)) {
            saveDefaultConfig();
        }
        String rawText = null;
        Map<?, ?> rawMap = null;
        boolean strictOk = true;
        try {
            rawText = Files.readString(configPath, StandardCharsets.UTF_8);
        } catch (Exception e) {
            strictOk = false;
            getLogger().warning("config.yml could not be read strictly: " + e.getMessage());
        }
        if (strictOk) {
            try {
                LoaderOptions options = new LoaderOptions();
                options.setAllowDuplicateKeys(false);
                Object raw = new Yaml(options).load(rawText);
                if (raw == null) {
                    strictOk = false;
                } else if (!(raw instanceof Map<?, ?> map)) {
                    strictOk = false;
                } else {
                    rawMap = map;
                    if (map.containsKey("config-version") && map.get("config-version") == null) {
                        strictOk = false;
                    }
                }
            } catch (Exception e) {
                strictOk = false;
                getLogger().warning("config.yml raw parse failed: " + e.getMessage());
            }
        }
        YamlConfiguration loaded = null;
        if (strictOk) {
            try {
                loaded = new YamlConfiguration();
                loaded.loadFromString(rawText);
            } catch (Exception e) {
                strictOk = false;
                getLogger().warning("config.yml Bukkit parse failed: " + e.getMessage());
            }
        }
        if (!strictOk || loaded == null) {
            additionalFeaturesAllowedFlag = false;
            getLogger()
                    .warning(
                            "config.yml strict pre-parse failed; additional features (E-01/E-02) "
                                    + "disabled, existing features continue with defaults");
            try {
                return getConfig();
            } catch (RuntimeException | LinkageError e) {
                return new YamlConfiguration();
            }
        }
        EnchantConfigMigration.Outcome outcome =
                EnchantConfigMigration.migrateDetailed(loaded, rawMap);
        return switch (outcome.status()) {
            case UP_TO_DATE -> loaded;
            case MIGRATED -> {
                if (saveMigratedAtomically(configPath, loaded)) {
                    getLogger()
                            .info(
                                    "Migrated FuguEnchantBridge config.yml to config-version="
                                            + EnchantConfigMigration.CURRENT_VERSION);
                    try {
                        reloadConfig();
                        yield getConfig();
                    } catch (RuntimeException | LinkageError e) {
                        additionalFeaturesAllowedFlag = false;
                        yield loaded;
                    }
                }
                additionalFeaturesAllowedFlag = false;
                yield loaded;
            }
            case INVALID_VERSION -> {
                additionalFeaturesAllowedFlag = false;
                getLogger()
                        .warning(
                                "config.yml has an invalid config-version (old="
                                        + outcome.oldVersion()
                                        + "); additional features disabled, file left unchanged");
                yield loaded;
            }
            case FUTURE_VERSION -> {
                additionalFeaturesAllowedFlag = false;
                getLogger()
                        .warning(
                                "config.yml config-version="
                                        + outcome.oldVersion()
                                        + " is newer than supported "
                                        + EnchantConfigMigration.CURRENT_VERSION
                                        + "; additional features disabled, file left unchanged");
                yield loaded;
            }
        };
    }

    private boolean saveMigratedAtomically(Path configPath, FileConfiguration loaded) {
        Path tmp = configPath.resolveSibling("config.yml.tmp-b243a");
        Path backupTmpPath = configPath.resolveSibling("config.yml.bak-b243a.tmp");
        try {
            byte[] original = Files.readAllBytes(configPath);
            String originalSha = sha256Hex(original);
            Path backup = configPath.resolveSibling("config.yml.bak-b243a");
            Path backupTmp = configPath.resolveSibling("config.yml.bak-b243a.tmp");
            if (Files.exists(backup)) {
                String existingSha = sha256Hex(Files.readAllBytes(backup));
                if (!existingSha.equals(originalSha)) {
                    getLogger()
                            .warning(
                                    "config.yml.bak-b243a already exists with a different SHA-256; "
                                            + "refusing to overwrite it, migration not persisted");
                    return false;
                }
            } else {
                // Backup via temp file + SHA-256 re-read verification + atomic rename.
                Files.write(backupTmp, original);
                String backupSha = sha256Hex(Files.readAllBytes(backupTmp));
                if (!backupSha.equals(originalSha)) {
                    getLogger().warning("config backup verification failed; migration not persisted");
                    Files.deleteIfExists(backupTmp);
                    return false;
                }
                try {
                    Files.move(backupTmp, backup, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(backupTmp, backup);
                }
            }
            Files.writeString(tmp, loaded.saveToString(), StandardCharsets.UTF_8);
            YamlConfiguration verify = new YamlConfiguration();
            verify.loadFromString(Files.readString(tmp, StandardCharsets.UTF_8));
            if (!verify.isInt("config-version")
                    || verify.getInt("config-version") != EnchantConfigMigration.CURRENT_VERSION) {
                getLogger().warning("migrated config verification failed before replace; original kept");
                Files.deleteIfExists(tmp);
                return false;
            }
            // Re-confirm the original is byte-identical immediately before the replace; any
            // concurrent edit aborts the migration with the live file untouched.
            String preReplaceSha = sha256Hex(Files.readAllBytes(configPath));
            if (!preReplaceSha.equals(originalSha)) {
                getLogger()
                        .warning(
                                "config.yml changed since migration snapshot; aborting replace, "
                                        + "live file left unchanged");
                Files.deleteIfExists(tmp);
                return false;
            }
            try {
                Files.move(
                        tmp,
                        configPath,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING);
            }
            YamlConfiguration readBack = new YamlConfiguration();
            readBack.loadFromString(Files.readString(configPath, StandardCharsets.UTF_8));
            if (!readBack.isInt("config-version")
                    || readBack.getInt("config-version") != EnchantConfigMigration.CURRENT_VERSION) {
                getLogger()
                        .warning(
                                "migrated config read-back verification failed; new file and backup "
                                        + "are preserved, additional features stay disabled");
                return false;
            }
            return true;
        } catch (Exception e) {
            getLogger().warning("config migration persistence failed: " + e.getMessage());
            try {
                Files.deleteIfExists(tmp);
                Files.deleteIfExists(backupTmpPath);
            } catch (IOException ignored) {
                // best effort cleanup
            }
            return false;
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    @Override
    public void onDisable() {
        Bukkit.getServicesManager().unregisterAll(this);
        if (betterMending != null) {
            betterMending.stop();
        }
        if (mendingStore != null) {
            mendingStore.shutdown(
                    System.nanoTime()
                            + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
                                    MendingOpsStore.SHUTDOWN_DEADLINE_MS));
        }
        if (movement != null) {
            movement.stop();
        }
        if (ranged != null) {
            ranged.stop();
        }
        if (tools != null) {
            tools.stop();
        }
        if (externalMiningCompat != null) {
            externalMiningCompat.stop();
        }
        if (trident != null) {
            trident.stop();
        }
        if (piercing != null) {
            piercing.stop();
        }
        if (dropRecovery != null) {
            dropRecovery.stop();
        }
        if (placedSnapshots != null) {
            placedSnapshots.stop();
        }
        if (placedBlocks != null) {
            placedBlocks.stop();
        }
        if (forgeSessionService != null) {
            forgeSessionService.shutdown();
        }
        if (forgeCompanionBridge != null) {
            forgeCompanionBridge.unregister();
        }
        LastPlayerDamager.clear();
        ConsumedEnchantStore.clearCache();
    }

    public EnchantBridgeConfig bridgeConfig() {
        return bridgeConfig;
    }

    public EnchantLoreService loreService() {
        return loreService;
    }

    public MendingOpsStore mendingStore() {
        return mendingStore;
    }

    public BetterMendingListener betterMendingListener() {
        return betterMending;
    }

    public EnchantActionGuardHelper actionGuardHelper() {
        return guardHelper;
    }
}
