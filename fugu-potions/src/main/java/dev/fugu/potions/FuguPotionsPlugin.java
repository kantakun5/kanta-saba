package dev.fugu.potions;

import dev.fugu.potions.alchemy.AlchemyCauldronListener;
import dev.fugu.potions.alchemy.AlchemyCauldronManager;
import dev.fugu.potions.alchemy.AlchemyCauldronStore;
import dev.fugu.potions.alchemy.AlchemyCommand;
import dev.fugu.potions.alchemy.AlchemyCompanionBridge;
import dev.fugu.potions.alchemy.AlchemyEconomyBridge;
import dev.fugu.potions.alchemy.AlchemyHost;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.plaza.PlazaPotionSeeder;
import dev.fugu.potions.alchemy.AlchemyProgressStore;
import dev.fugu.potions.alchemy.PlazaPotionSeederImpl;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguPotionsPlugin extends JavaPlugin {
    private PotionService service;
    private PotionCatalog catalog;
    private PotionBrews brews;
    private AlchemyProgressStore progressStore;
    private AlchemyCauldronStore cauldronStore;
    private AlchemyCauldronManager cauldronManager;
    private AlchemyCompanionBridge companionBridge;
    private PlazaPotionSeeder plazaPotionSeeder;
    private PotionResourcePackService resourcePackService;
    private NamespacedKey cauldronRecipeKey;
    private PotionsQolQueryBridge qolBridge;
    private PotionEquipmentProvider equipmentProvider;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        PotionTuning tuning = PotionTuningConfig.load(getConfig());
        if (!tuning.rejected().isEmpty()) {
            getLogger().warning("potion config reset to default: " + String.join(", ", tuning.rejected()));
        }
        PotionItems items = new PotionItems(this, tuning);
        catalog = PotionCatalog.load(this, items);
        service = new PotionService(this, items, tuning);
        service.setBossPotionsEnabled(catalog.bossPotionsEnabled());
        getServer()
                .getServicesManager()
                .register(PotionItemService.class, catalog, this, ServicePriority.Normal);
        equipmentProvider = new PotionEquipmentProvider(catalog, items);
        getServer()
                .getServicesManager()
                .register(TraderEquipmentProvider.class, equipmentProvider, this, ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(new PotionListener(service), this);
        getServer().getPluginManager().registerEvents(new PotionBrewListener(this, items), this);
        brews = new PotionBrews(this, catalog, items);
        brews.register();
        PotionCommand command = new PotionCommand(service);
        if (getCommand("fugupotion") != null) {
            getCommand("fugupotion").setExecutor(command);
            getCommand("fugupotion").setTabCompleter(command);
        }
        getServer().getScheduler().runTaskTimer(this, service::tick, 10L, 10L);

        initAlchemy(items, tuning);
        registerQolBridgeListener();
        registerQolBridges();
        getLogger().info("FuguPotions enabled mixes=" + brews.registered() + " kinds=" + catalog.kinds().size());
    }

    @Override
    public void onDisable() {
        if (plazaPotionSeeder != null) {
            try {
                getServer().getServicesManager().unregister(PlazaPotionSeeder.class, plazaPotionSeeder);
            } catch (RuntimeException ignored) {
                // Services may already be gone during shutdown.
            }
            plazaPotionSeeder = null;
        }
        unregisterQolBridges();
        if (cauldronRecipeKey != null) {
            try {
                Bukkit.removeRecipe(cauldronRecipeKey);
            } catch (RuntimeException ignored) {
                // Server shutting down
            }
            cauldronRecipeKey = null;
        }
        if (companionBridge != null) {
            companionBridge.shutdown();
            companionBridge = null;
        }
        if (cauldronManager != null) {
            cauldronManager.shutdown();
            cauldronManager = null;
        }
        if (resourcePackService != null) {
            resourcePackService.stop();
            resourcePackService = null;
        }
        if (cauldronStore != null) {
            cauldronStore.shutdown();
            cauldronStore = null;
        }
        if (progressStore != null) {
            progressStore.shutdown();
            progressStore = null;
        }
        if (brews != null) {
            brews.clear();
            brews = null;
        }
        if (equipmentProvider != null) {
            try {
                getServer().getServicesManager().unregister(TraderEquipmentProvider.class, equipmentProvider);
            } catch (RuntimeException ignored) {
                // Services may already be gone during shutdown.
            }
            equipmentProvider = null;
        }
        if (catalog != null) {
            getServer().getServicesManager().unregister(PotionItemService.class, catalog);
            catalog = null;
        }
        if (service != null) {
            service.shutdown();
            service = null;
        }
    }

    /**
     * Delayed QoL SPI registration (B-243a, {@code softdepend} on FuguCore): registers
     * immediately when FuguCore is already enabled, otherwise on its later {@code
     * PluginEnableEvent}. Caller-side {@link LinkageError} isolation keeps {@code
     * dev.fugu.api.qol.*} unreachable while FuguCore / fugu-core-api is absent.
     */
    private void registerQolBridgeListener() {
        getServer()
                .getPluginManager()
                .registerEvents(
                        new Listener() {
                            @EventHandler
                            public void onPluginEnable(PluginEnableEvent event) {
                                if ("FuguCore".equals(event.getPlugin().getName())) {
                                    registerQolBridges();
                                }
                            }
                        },
                        this);
    }

    private void registerQolBridges() {
        try {
            Plugin core = getServer().getPluginManager().getPlugin("FuguCore");
            if (core == null || !core.isEnabled()) {
                return;
            }
            unregisterQolBridges();
            qolBridge = new PotionsQolQueryBridge(service, cauldronManager);
            qolBridge.markRegistered();
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.qol.ProtectedBlockQuerySpi.class,
                            qolBridge,
                            this,
                            ServicePriority.Normal);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.qol.PlayerActionGuardSpi.class,
                            qolBridge,
                            this,
                            ServicePriority.Normal);
        } catch (LinkageError | RuntimeException ex) {
            qolBridge = null;
            getLogger().fine("FuguPotions QoL SPI registration skipped: " + ex);
        }
    }

    private void unregisterQolBridges() {
        if (qolBridge == null) {
            return;
        }
        try {
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.qol.ProtectedBlockQuerySpi.class, qolBridge);
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.qol.PlayerActionGuardSpi.class, qolBridge);
        } catch (LinkageError | RuntimeException ignored) {
            // Services may already be gone during shutdown.
        } finally {
            qolBridge = null;
        }
    }

    private void initAlchemy(PotionItems items, PotionTuning tuning) {
        resourcePackService = new PotionResourcePackService(this);
        resourcePackService.start(getConfig());

        progressStore = new AlchemyProgressStore(this);
        progressStore.load();
        if (!progressStore.isLoadedSuccessfully()) {
            getLogger().warning(
                    "alchemy-progress.yml の読み込みに失敗したため進捗データ保護モードで起動します"
                            + "（調合・記録・保存を抑止します）");
        }
        cauldronStore = new AlchemyCauldronStore(this);
        cauldronStore.load();
        if (!cauldronStore.isLoadedSuccessfully()) {
            getLogger().warning(
                    "alchemy-cauldrons.yml の読み込みに失敗したため錬金炉データ保護モードで起動します"
                            + "（設置・撤去・表示同期を抑止します）");
        }

        int maxFurnacesPerPlayer = AlchemyCauldronManager.clampMaxFurnaces(
                getConfig().getInt(
                        "alchemy.max-furnaces-per-player",
                        AlchemyCauldronManager.DEFAULT_MAX_FURNACES_PER_PLAYER));
        AlchemyHost host = new PluginAlchemyHost(this, service, catalog, items, tuning, maxFurnacesPerPlayer);
        cauldronManager = new AlchemyCauldronManager(host, progressStore, cauldronStore);
        cauldronManager.start();

        companionBridge = new AlchemyCompanionBridge(host, progressStore, cauldronManager);
        companionBridge.start();
        cauldronManager.setOpenCompanionUiCallback(companionBridge::openFor);

        // B-304: 冒険者広場「禁断の錬金炉（2×2）」公共設備シード SPI（B-308 ゲート内蔵）。
        plazaPotionSeeder = new PlazaPotionSeederImpl(cauldronStore, cauldronManager);
        getServer().getServicesManager().register(
                PlazaPotionSeeder.class, plazaPotionSeeder, this, ServicePriority.Normal);

        getServer()
                .getPluginManager()
                .registerEvents(new AlchemyCauldronListener(host, cauldronManager, resourcePackService), this);

        AlchemyCommand alchemyCommand = new AlchemyCommand(host, progressStore, cauldronManager, companionBridge);
        if (getCommand("alchemy") != null) {
            getCommand("alchemy").setExecutor(alchemyCommand);
            getCommand("alchemy").setTabCompleter(alchemyCommand);
        }

        registerCauldronRecipe(items);
    }

    private void registerCauldronRecipe(PotionItems items) {
        cauldronRecipeKey = new NamespacedKey(this, "forbidden_alchemy_cauldron");
        try {
            Bukkit.removeRecipe(cauldronRecipeKey);
        } catch (RuntimeException ignored) {
            // First boot
        }
        ItemStack result = items.createCauldronItem(1);
        ShapedRecipe recipe = new ShapedRecipe(cauldronRecipeKey, result);
        recipe.shape("ANA", "BCB", "ANA");
        recipe.setIngredient('A', Material.AMETHYST_SHARD);
        recipe.setIngredient('N', Material.NETHER_WART);
        recipe.setIngredient('B', Material.BLAZE_POWDER);
        recipe.setIngredient('C', Material.CAULDRON);
        Bukkit.addRecipe(recipe);
    }

    private static final class PluginAlchemyHost implements AlchemyHost {
        private final FuguPotionsPlugin plugin;
        private final PotionService service;
        private final PotionCatalog catalog;
        private final PotionItems items;
        private final PotionTuning tuning;
        private final int maxFurnacesPerPlayer;

        PluginAlchemyHost(
                FuguPotionsPlugin plugin,
                PotionService service,
                PotionCatalog catalog,
                PotionItems items,
                PotionTuning tuning,
                int maxFurnacesPerPlayer) {
            this.plugin = plugin;
            this.service = service;
            this.catalog = catalog;
            this.items = items;
            this.tuning = tuning;
            this.maxFurnacesPerPlayer = maxFurnacesPerPlayer;
        }

        @Override
        public JavaPlugin plugin() {
            return plugin;
        }

        @Override
        public PotionItems items() {
            return items;
        }

        @Override
        public PotionTuning tuning() {
            return tuning;
        }

        @Override
        public ItemStack createFuguPotion(PotionKind kind, int count, boolean concentrated) {
            return service.createItem(kind, count, concentrated);
        }

        @Override
        public PotionKind kindOf(ItemStack stack) {
            return items.kindOf(stack);
        }

        @Override
        public boolean isConcentrated(ItemStack stack) {
            return items.isConcentrated(stack);
        }

        @Override
        public ItemStack createCauldronItem(int count) {
            return items.createCauldronItem(count);
        }

        @Override
        public boolean isAlchemyCauldronItem(ItemStack stack) {
            return items.isAlchemyCauldronItem(stack);
        }

        @Override
        public boolean blocksVanillaModifier(boolean fuguPotion, String ingredientMaterial) {
            return PotionBrewRules.blocksVanillaModifier(fuguPotion, ingredientMaterial);
        }

        @Override
        public boolean isKindEnabled(PotionKind kind) {
            if (kind == null) {
                return false;
            }
            for (PotionOffers.Offer offer : catalog.offers()) {
                if (offer.kindId().equals(kind.id())) {
                    return offer.enabled();
                }
            }
            return true;
        }

        @Override
        public long shopPrice(PotionKind kind) {
            return kind == null ? 0L : catalog.price(kind.id());
        }

        @Override
        public void drink(Player player, PotionKind kind, boolean concentrated) {
            service.drink(player, kind, concentrated);
        }

        @Override
        public List<PotionKind> discardAll(Player player) {
            return service.discard(player);
        }

        @Override
        public boolean clearKind(Player player, PotionKind kind) {
            return service.clearKind(player, kind);
        }

        @Override
        public Map<PotionKind, Long> activeRemainingMillis(Player player) {
            return service.activeRemainingMillis(player);
        }

        @Override
        public Component chatComponent(String text) {
            return PotionFeedback.chat(text);
        }

        @Override
        public int maxFurnacesPerPlayer() {
            return maxFurnacesPerPlayer;
        }

        @Override
        public boolean grantCompletionReward(
                UUID playerId,
                String playerName,
                Consumer<Boolean> onConfirmedAnyThread,
                Consumer<Boolean> onGrantedMain,
                Runnable onFailedMain) {
            return AlchemyEconomyBridge.grantCompletionReward(
                    plugin, playerId, playerName, onConfirmedAnyThread, onGrantedMain, onFailedMain);
        }
    }
}
