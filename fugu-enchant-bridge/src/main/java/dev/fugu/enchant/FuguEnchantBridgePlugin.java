package dev.fugu.enchant;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguEnchantBridgePlugin extends JavaPlugin {
    private EnchantBridgeConfig bridgeConfig;
    private EnchantLoreService loreService;
    private DroppedEnchantItemListener dropRecovery;
    private PlacedEnchantSnapshotListener placedSnapshots;
    private PlacedBlockTracker placedBlocks;
    private MovementEnchantListener movement;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (EnchantConfigMigration.migrateIfNeeded(getConfig())) {
            saveConfig();
            getLogger()
                    .info(
                            "Migrated FuguEnchantBridge config.yml to config-version="
                                    + EnchantConfigMigration.CURRENT_VERSION);
        }
        bridgeConfig = new EnchantBridgeConfig(getConfig());
        DropRecoveryConfig dropRecoveryConfig = new DropRecoveryConfig(getConfig());
        boolean statLore = getConfig().getBoolean("stat-lore", true);
        loreService = new EnchantLoreService(bridgeConfig, this, statLore);
        getServer().getPluginManager().registerEvents(new LastPlayerDamager(this), this);
        getServer().getPluginManager().registerEvents(new CombatEnchantListener(bridgeConfig), this);
        getServer()
                .getPluginManager()
                .registerEvents(new ArmorEnchantListener(bridgeConfig, this), this);
        ToolEnchantListener tools = new ToolEnchantListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(tools, this);
        tools.start();
        getServer()
                .getPluginManager()
                .registerEvents(new DurabilityEnchantListener(bridgeConfig, this), this);
        getServer().getPluginManager().registerEvents(new LootingEnchantListener(bridgeConfig), this);
        RangedEnchantListener ranged = new RangedEnchantListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(ranged, this);
        ranged.start();
        TridentEnchantBridgeListener trident =
                new TridentEnchantBridgeListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(trident, this);
        trident.start();
        getServer().getPluginManager().registerEvents(new BlockArmorEquipListener(bridgeConfig), this);
        getServer()
                .getPluginManager()
                .registerEvents(new BindingCurseListener(bridgeConfig, this, loreService), this);
        getServer().getPluginManager().registerEvents(new VanishingCurseListener(bridgeConfig), this);
        movement = new MovementEnchantListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(movement, this);
        movement.start();
        EnchantLoreListener loreListener = new EnchantLoreListener(loreService, this);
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
        getServer()
                .getPluginManager()
                .registerEvents(new PlacedVehicleSnapshotListener(this, loreService, bridgeConfig), this);
        getServer()
                .getPluginManager()
                .registerEvents(
                        new InfinityItemListener(
                                bridgeConfig, this, placedSnapshots, loreService),
                        this);
        PiercingReachListener piercing = new PiercingReachListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(piercing, this);
        piercing.start();
        getServer().getPluginManager().registerEvents(new LungeEnchantListener(bridgeConfig), this);
        FuguEnchantCommand enchantCommand = new FuguEnchantCommand(this);
        var cmd = getCommand("fuguenchant");
        if (cmd != null) {
            cmd.setExecutor(enchantCommand);
            cmd.setTabCompleter(enchantCommand);
        } else {
            getLogger().warning("fuguenchant command missing from plugin.yml");
        }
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

    @Override
    public void onDisable() {
        if (dropRecovery != null) {
            dropRecovery.stop();
        }
        if (placedSnapshots != null) {
            placedSnapshots.stop();
        }
        if (placedBlocks != null) {
            placedBlocks.stop();
        }
        if (movement != null) {
            movement.stop();
        }
    }

    public EnchantBridgeConfig bridgeConfig() {
        return bridgeConfig;
    }

    public EnchantLoreService loreService() {
        return loreService;
    }
}
