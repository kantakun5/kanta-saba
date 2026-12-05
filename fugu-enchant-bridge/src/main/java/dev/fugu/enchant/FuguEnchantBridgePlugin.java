package dev.fugu.enchant;

import dev.fugu.core.api.EnchantBridgeQuery;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguEnchantBridgePlugin extends JavaPlugin {
    private EnchantBridgeConfig bridgeConfig;
    private EnchantLoreService loreService;
    private DroppedEnchantItemListener dropRecovery;
    private PlacedEnchantSnapshotListener placedSnapshots;
    private PlacedBlockTracker placedBlocks;
    private MovementEnchantListener movement;
    private ToolEnchantListener tools;
    private RangedEnchantListener ranged;
    private TridentEnchantBridgeListener trident;
    private PiercingReachListener piercing;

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
        Bukkit.getServicesManager().unregisterAll(this);
        if (movement != null) {
            movement.stop();
        }
        if (ranged != null) {
            ranged.stop();
        }
        if (tools != null) {
            tools.stop();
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
        LastPlayerDamager.clear();
        ConsumedEnchantStore.clearCache();
    }

    public EnchantBridgeConfig bridgeConfig() {
        return bridgeConfig;
    }

    public EnchantLoreService loreService() {
        return loreService;
    }
}
