package dev.fugu.enchant;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguEnchantBridgePlugin extends JavaPlugin {
    private EnchantBridgeConfig bridgeConfig;
    private EnchantLoreService loreService;
    private DroppedEnchantItemListener dropRecovery;
    private PlacedEnchantSnapshotListener placedSnapshots;
    private Object opPanelProvider;

    @Override
    public void onEnable() {
        saveDefaultConfig();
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
                .registerEvents(new BindingCurseListener(bridgeConfig, this), this);
        getServer().getPluginManager().registerEvents(new VanishingCurseListener(bridgeConfig), this);
        MovementEnchantListener movement = new MovementEnchantListener(bridgeConfig, this);
        getServer().getPluginManager().registerEvents(movement, this);
        movement.start();
        EnchantLoreListener loreListener = new EnchantLoreListener(loreService, this);
        getServer().getPluginManager().registerEvents(loreListener, this);
        loreListener.start();
        getServer()
                .getPluginManager()
                .registerEvents(new CraftEnchantListener(loreService, bridgeConfig), this);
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
        tools.setPlacedSnapshots(placedSnapshots);
        tools.setLoreService(loreService);
        getServer().getPluginManager().registerEvents(placedSnapshots, this);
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
        FuguEnchantCommand enchantCommand = new FuguEnchantCommand(this);
        var cmd = getCommand("fuguenchant");
        if (cmd != null) {
            cmd.setExecutor(enchantCommand);
            cmd.setTabCompleter(enchantCommand);
        } else {
            getLogger().warning("fuguenchant command missing from plugin.yml");
        }
        registerOpPanelIfAvailable();
        getLogger()
                .info(
                        "FuguEnchantBridge enabled (pct-prot+stat-lore="
                                + statLore
                                + "; dropRecovery="
                                + dropRecoveryConfig.enabled()
                                + "; ranged+trident+mace; invincibleLv="
                                + bridgeConfig.protectionInvincibleLevel()
                                + ")");
    }

    @Override
    public void onDisable() {
        unregisterOpPanel();
        if (dropRecovery != null) {
            dropRecovery.stop();
        }
        if (placedSnapshots != null) {
            placedSnapshots.stop();
        }
    }

    public EnchantBridgeConfig bridgeConfig() {
        return bridgeConfig;
    }

    public EnchantLoreService loreService() {
        return loreService;
    }

    private void registerOpPanelIfAvailable() {
        try {
            EnchantOpHubPanelProvider provider = new EnchantOpHubPanelProvider(this);
            getServer().getPluginManager().registerEvents(provider, this);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.hub.HubPanelProvider.class,
                            provider,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
            opPanelProvider = provider;
        } catch (LinkageError ignored) {
            // FuguCore optional dependency absent.
        }
    }

    private void unregisterOpPanel() {
        if (opPanelProvider == null) {
            return;
        }
        try {
            EnchantOpHubPanelProvider provider = (EnchantOpHubPanelProvider) opPanelProvider;
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.hub.HubPanelProvider.class, provider);
            provider.clearState();
        } catch (LinkageError ignored) {
            // FuguCore optional dependency absent.
        } finally {
            opPanelProvider = null;
        }
    }
}
