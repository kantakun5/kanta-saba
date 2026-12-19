package dev.fugu.cooking;

import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.ai.CookingAiClient;
import dev.fugu.cooking.buff.CookingBuffManager;
import dev.fugu.cooking.buff.DishConsumeListener;
import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.ChefJournalMilestone;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingRank;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.DexEntry;
import dev.fugu.cooking.db.CookingDatabase.ProfileRow;
import dev.fugu.cooking.economy.CookingEconomy;
import dev.fugu.cooking.farming.CropListener;
import dev.fugu.cooking.farming.CropManager;
import dev.fugu.cooking.farming.IngredientDropListener;
import dev.fugu.cooking.feast.FeastDisplayManager;
import dev.fugu.cooking.feast.FeastProtectionListener;
import dev.fugu.cooking.api.CookingShopCatalogService;
import dev.fugu.cooking.api.CookingShopCatalogServiceImpl;
import dev.fugu.cooking.companion.CookingCompanionBridge;
import dev.fugu.cooking.daily.DailyCookingRequestService;
import dev.fugu.cooking.gui.CookingGui;
import dev.fugu.cooking.gui.CookingTexts;
import dev.fugu.cooking.hub.CookingHubPanelBridge;
import dev.fugu.cooking.visual.CookingVisualAiClient;
import dev.fugu.cooking.visual.CookingVisualService;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.pack.CookingResourcePackService;
import dev.fugu.cooking.station.CauldronCookingManager;
import dev.fugu.cooking.station.CookCompletionCallback;
import dev.fugu.cooking.station.KitchenStationManager;
import dev.fugu.cooking.station.SkilletCookingManager;
import dev.fugu.cooking.station.StationListener;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.Tag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * Main entry point for FuguCooking: wires SQLite persistence, resource pack HTTP hosting,
 * core economy bridge, Sarashina AI creative recipes, 3D crops, cooking stations, shared feasts,
 * 1-slot buffs, Chest GUI, and {@code /cook} command.
 */
public final class FuguCookingPlugin extends JavaPlugin implements Listener {
    private CookingConfig config;
    private CookingDatabase database;
    private CookingResourcePackService resourcePackService;
    private CookingEconomy economy;
    private CookingAiClient aiClient;
    private AiRecipeService aiRecipeService;
    private CookingBuffManager buffManager;
    private CropManager cropManager;
    private FeastDisplayManager feastManager;
    private CookingGui cookingGui;
    private CauldronCookingManager cauldronManager;
    private SkilletCookingManager skilletManager;
    private KitchenStationManager kitchenStationManager;
    private CookingVisualAiClient visualAiClient;
    private CookingVisualService visualService;
    private CookingCompanionBridge companionBridge;
    private CookingQolQueryBridge qolBridge;
    private DailyCookingRequestService dailyRequestService;
    private Runnable hubPanelUnregister;
    private final Map<UtensilType, NamespacedKey> utensilRecipeKeys = new EnumMap<>(UtensilType.class);
    private final Set<UUID> inFlightDeliveries = ConcurrentHashMap.newKeySet();
    // R4-P1-1: overflow remainders whose durable persist failed. The accepted
    // portion is already in the inventory, so a retry must re-attempt ONLY
    // these remainders (never addToInventory again) and must not receipt or
    // complete the source row until they are durable.
    private final UnpersistedRemainderBuffer<ItemStack> unpersistedRemainders =
            new UnpersistedRemainderBuffer<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        config = CookingConfig.fromConfig(getConfig());

        Path dbPath = getDataFolder().toPath().resolve("cooking.db");
        try {
            database = new CookingDatabase(dbPath);
        } catch (IOException ex) {
            getLogger().log(Level.SEVERE, "cooking.db unreadable; disabling FuguCooking", ex);
            closeDatabaseQuietly();
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        resourcePackService = new CookingResourcePackService(this, config);
        resourcePackService.start();

        economy = new CookingEconomy(config);
        aiClient = new CookingAiClient(config, getDataFolder().toPath(), getLogger());
        aiRecipeService = new AiRecipeService(config, database, aiClient, economy);

        buffManager = new CookingBuffManager(this, () -> config.bossDishesEnabled());
        buffManager.start();

        cropManager = new CropManager(this, config, database);
        cropManager.start();

        feastManager = new FeastDisplayManager(this, config, database, buffManager);
        feastManager.start();

        cookingGui = new CookingGui(this, config, database, economy, aiRecipeService);
        // B-262: daily ingredient request service (wired into GUI + companion below).
        dailyRequestService = new DailyCookingRequestService(this, config, database, economy);
        cookingGui.setDailyRequestService(dailyRequestService);
        CookCompletionCallback callback = new PluginCookCallback();

        cauldronManager = new CauldronCookingManager(this, config, database, aiRecipeService, callback);
        cauldronManager.start();

        skilletManager = new SkilletCookingManager(this, config, database, aiRecipeService, callback);
        skilletManager.start();

        kitchenStationManager = new KitchenStationManager(
                this, config, database, aiRecipeService, callback,
                (player, suppressedIds) -> deliverPendingForPlayer(player, suppressedIds));
        kitchenStationManager.start();

        // B-240: visual AI pair generation + custom PNG studio backend.
        visualAiClient = new CookingVisualAiClient(config, getDataFolder().toPath(), getLogger());
        visualService = new CookingVisualService(config, database, visualAiClient);
        companionBridge = new CookingCompanionBridge(
                this, config, database, economy, aiRecipeService, cookingGui,
                visualService, feastManager, kitchenStationManager);
        companionBridge.setDailyRequestService(dailyRequestService);
        // B-262 P1-1: after the completion TX commits, hand the queued seed over immediately
        // through the existing idempotent pending-delivery engine (row deleted on delivery).
        dailyRequestService.setImmediateDeliverer(this::deliverPendingForPlayer);
        dailyRequestService.setAfterChange(player -> {
            if (cookingGui != null) {
                cookingGui.refresh(player);
            }
            if (companionBridge != null) {
                companionBridge.refreshPlayer(player);
            }
        });
        visualService.setVisualUpdatedListener(companionBridge::notifyVisualUpdated);
        visualService.setVisualDeletedListener(companionBridge::notifyVisualDeleted);
        visualService.setVisualKeyClearedListener((visualKey, reason) -> {
            Runnable clear = () -> {
                if (feastManager != null) {
                    feastManager.clearVisualIdOnPlacedFeasts(visualKey);
                }
            };
            if (!Bukkit.isPrimaryThread()) {
                Bukkit.getScheduler().runTask(this, clear);
            } else {
                clear.run();
            }
        });
        companionBridge.start();
        pmRegisterCompanion(companionBridge);

        // B-240: shop catalog SPI for FuguVillagerBridge (マロン先行陳列).
        Bukkit.getServicesManager().register(
                CookingShopCatalogService.class,
                new CookingShopCatalogServiceImpl(config),
                this,
                org.bukkit.plugin.ServicePriority.Normal);

        // B-238 Wave C2b: common equipment provider (food / マロン, 5 utensils).
        try {
            if (Class.forName("dev.fugu.api.trader.TraderEquipmentProvider", false,
                    FuguCookingPlugin.class.getClassLoader()) != null) {
                Bukkit.getServicesManager().register(
                        dev.fugu.api.trader.TraderEquipmentProvider.class,
                        new CookingEquipmentProvider(config),
                        this,
                        org.bukkit.plugin.ServicePriority.Normal);
            }
        } catch (LinkageError | ClassNotFoundException ex) {
            getLogger().log(Level.WARNING,
                    "TraderEquipmentProvider linkage unavailable; skipping cooking equipment provider", ex);
        }

        // B-240: /menu hub panel (isolated so a missing FuguCore cannot break enable).
        try {
            hubPanelUnregister = CookingHubPanelBridge.register(
                    this, database, cookingGui, companionBridge);
        } catch (LinkageError | RuntimeException ex) {
            getLogger().log(Level.WARNING, "cooking hub panel registration skipped", ex);
            hubPanelUnregister = null;
        }

        registerUtensilRecipes();

        PluginManager pm = getServer().getPluginManager();
        pm.registerEvents(new CropListener(cropManager), this);
        pm.registerEvents(new IngredientDropListener(), this);
        pm.registerEvents(new DishConsumeListener(this, buffManager), this);
        pm.registerEvents(new StationListener(cauldronManager, skilletManager, kitchenStationManager), this);
        registerQolBridges();
        pm.registerEvents(new FeastProtectionListener(feastManager), this);
        pm.registerEvents(cookingGui, this);
        pm.registerEvents(this, this);

        CookingCommand command = new CookingCommand(
                this,
                config,
                database,
                resourcePackService,
                aiRecipeService,
                cropManager,
                feastManager,
                cauldronManager,
                skilletManager,
                kitchenStationManager,
                cookingGui,
                companionBridge,
                visualService);
        PluginCommand cookCommand = getCommand("cook");
        if (cookCommand != null) {
            cookCommand.setExecutor(command);
            cookCommand.setTabCompleter(command);
        }

        // B-222 durability: re-issue any persisted AI-overflow refunds under their original keys.
        if (economy != null && database != null) {
            economy.retryPendingRefundsAsync(database).whenComplete((count, err) -> {
                if (err != null) {
                    getLogger().log(Level.WARNING, "pending refund retry on enable failed", err);
                } else if (count != null && count > 0) {
                    getLogger().info("retried pending AI-overflow refunds: " + count);
                }
            });
        }

        getLogger().info("FuguCooking enabled: dishes=" + DishCatalog.allDishes().size()
                + " pack=" + resourcePackService.enabled() + ":" + resourcePackService.boundPort()
                + " ai=" + config.aiEnabled() + ":" + config.aiModel());
    }

    /** B-243a QoL SPI registration (depend on FuguCore): old bridge is unregistered first. */
    private void registerQolBridges() {
        unregisterQolBridges();
        qolBridge =
                new CookingQolQueryBridge(
                        cauldronManager, skilletManager, kitchenStationManager, cropManager, feastManager);
        qolBridge.markRegistered();
        Bukkit.getServicesManager()
                .register(
                        dev.fugu.api.qol.ProtectedBlockQuerySpi.class,
                        qolBridge,
                        this,
                        org.bukkit.plugin.ServicePriority.Normal);
        Bukkit.getServicesManager()
                .register(
                        dev.fugu.api.qol.PlayerActionGuardSpi.class,
                        qolBridge,
                        this,
                        org.bukkit.plugin.ServicePriority.Normal);
    }

    private void unregisterQolBridges() {
        if (qolBridge == null) {
            return;
        }
        try {
            Bukkit.getServicesManager()
                    .unregister(dev.fugu.api.qol.ProtectedBlockQuerySpi.class, qolBridge);
            Bukkit.getServicesManager()
                    .unregister(dev.fugu.api.qol.PlayerActionGuardSpi.class, qolBridge);
        } catch (RuntimeException ignored) {
            // Services may already be gone during shutdown.
        } finally {
            qolBridge = null;
        }
    }

    private void pmRegisterCompanion(CookingCompanionBridge bridge) {
        if (bridge != null) {
            getServer().getPluginManager().registerEvents(bridge, this);
        }
    }

    /** B-240 companion bridge accessor (used by {@code /cook} routing). */
    public CookingCompanionBridge companionBridge() {
        return companionBridge;
    }

    /** B-262 daily-request service accessor. */
    public DailyCookingRequestService dailyRequestService() {
        return dailyRequestService;
    }

    /** B-240 visual service accessor (used by {@code /cook} art/admin commands). */
    public CookingVisualService visualService() {
        return visualService;
    }

    @Override
    public void onDisable() {
        unregisterQolBridges();
        if (hubPanelUnregister != null) {
            try {
                hubPanelUnregister.run();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "cooking hub panel unregister failed", ex);
            }
            hubPanelUnregister = null;
        }
        if (companionBridge != null) {
            try {
                companionBridge.awaitPendingPurchases(1_000L);
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "companionBridge awaitPendingPurchases failed", ex);
            }
            try {
                companionBridge.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "companionBridge stop failed", ex);
            }
            companionBridge = null;
        }
        try {
            Bukkit.getServicesManager().unregisterAll(this);
        } catch (RuntimeException ex) {
            getLogger().log(Level.WARNING, "service unregisterAll failed", ex);
        }
        if (visualService != null) {
            try {
                visualService.close();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "visualService close failed", ex);
            }
        }
        if (visualAiClient != null) {
            try {
                visualAiClient.close();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "visualAiClient close failed", ex);
            }
            visualAiClient = null;
        }
        visualService = null;
        getServer().getScheduler().cancelTasks(this);
        for (Map.Entry<UtensilType, NamespacedKey> entry : utensilRecipeKeys.entrySet()) {
            try {
                getServer().removeRecipe(entry.getValue());
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING,
                        "failed to remove " + entry.getKey().id() + " recipe", ex);
            }
        }
        utensilRecipeKeys.clear();
        if (cauldronManager != null) {
            try {
                cauldronManager.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "cauldronManager stop failed", ex);
            }
            cauldronManager = null;
        }
        if (skilletManager != null) {
            try {
                skilletManager.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "skilletManager stop failed", ex);
            }
            skilletManager = null;
        }
        if (kitchenStationManager != null) {
            try {
                kitchenStationManager.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "kitchenStationManager stop failed", ex);
            }
            kitchenStationManager = null;
        }
        if (feastManager != null) {
            try {
                feastManager.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "feastManager stop failed", ex);
            }
            feastManager = null;
        }
        if (cropManager != null) {
            try {
                cropManager.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "cropManager stop failed", ex);
            }
            cropManager = null;
        }
        if (buffManager != null) {
            try {
                buffManager.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "buffManager stop failed", ex);
            }
            buffManager = null;
        }
        if (resourcePackService != null) {
            try {
                resourcePackService.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "resourcePackService stop failed", ex);
            }
            resourcePackService = null;
        }
        if (aiClient != null) {
            try {
                aiClient.close();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "aiClient close failed", ex);
            }
            aiClient = null;
        }
        if (cookingGui != null) {
            cookingGui.awaitPendingPurchases(1_000L);
        }
        if (dailyRequestService != null) {
            dailyRequestService.awaitPendingClaims(1_000L);
            dailyRequestService = null;
        }
        closeDatabaseQuietly();
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        deliverPendingShopPurchases(player);
        if (economy != null && database != null && !database.isClosed()) {
            UUID joinerUuid = player.getUniqueId();
            economy.retryPendingRefundsAsync(database, joinerUuid).whenComplete((count, err) -> {
                if (err != null) {
                    getLogger().log(Level.WARNING, "pending refund retry on join failed for " + joinerUuid, err);
                }
            });
        }
        if (!isEnabled() || resourcePackService == null || !resourcePackService.enabled()) {
            return;
        }
        getServer().getScheduler().runTaskLater(this, () -> {
            if (isEnabled() && resourcePackService != null && player.isOnline()) {
                resourcePackService.sendTo(player);
            }
        }, 20L);
    }

    @EventHandler
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        if (!isEnabled()) {
            return;
        }
        Player player = event.getPlayer();
        getServer().getScheduler().runTask(this, () -> {
            if (isEnabled() && player.isOnline() && !player.isDead()) {
                deliverPendingShopPurchases(player);
            }
        });
    }

    /**
     * Public pending-delivery entry point (R2-P1-1/R2-P1-2): handed to
     * {@link KitchenStationManager} as the immediate outbox deliverer so a
     * freshly committed outbox row reaches an online recipient through the
     * same idempotent journal engine used on login.
     */
    public void deliverPendingForPlayer(Player player) {
        deliverPendingForPlayer(player, Set.of());
    }

    public void deliverPendingForPlayer(Player player, Set<String> suppressedOutboxRowIds) {
        deliverPendingShopPurchases(player, suppressedOutboxRowIds);
    }

    public void deliverPendingShopPurchases(Player player) {
        deliverPendingShopPurchases(player, Set.of());
    }

    /**
     * Live-test UX fix (Bukkit-free): decides the chat notification for one
     * delivered pending row. Immediate online outbox deliveries
     * ({@code item_b64} / {@code station_utensil}) return {@code null} because
     * {@link KitchenStationManager} already sent its canonical message;
     * login/restart recovery of the same rows reports them as held items,
     * while genuine shop purchases always report as offline shop purchases.
     */
    public static String pendingDeliveryNotificationMessage(
            CookingDatabase.PendingDeliveryRow row, String label, boolean immediateOnlineOutbox) {
        String safeLabel = (label == null || label.isBlank()) ? "預かり品" : label;
        String kind = normalizePendingItemKind(row);
        boolean isOutboxItem = row != null
                && ("item_b64".equals(kind)
                        || "station_utensil".equals(kind)
                        || (row.itemId() != null && row.itemId().startsWith("item_b64:")));
        if (isOutboxItem) {
            if (immediateOnlineOutbox) {
                return null;
            }
            return "預かり中の料理・調理器具「" + safeLabel + "」を受け取りました！";
        }
        return "オフライン中のショップ購入品「" + safeLabel + "」を受け取りました！";
    }

    /**
     * R7-P2-1: suppresses only the exact outbox row ids committed by the
     * actor's own action. Older leftover rows, non-actor deliveries and
     * genuine shop purchases (which ignore the flag in the boolean overload)
     * still notify.
     */
    public static String pendingDeliveryNotificationMessage(
            CookingDatabase.PendingDeliveryRow row, String label, Set<String> suppressedOutboxRowIds) {
        boolean suppress = row != null && suppressedOutboxRowIds != null && row.id() != null
                && suppressedOutboxRowIds.contains(row.id());
        return pendingDeliveryNotificationMessage(row, label, suppress);
    }

    /** Shared kind normalization (R7-P2-2): notification and restore decisions must agree. */
    public static String normalizePendingItemKind(CookingDatabase.PendingDeliveryRow row) {
        return row == null || row.itemKind() == null ? "" : row.itemKind().strip().toLowerCase(Locale.ROOT);
    }

    private void deliverPendingShopPurchases(Player player, Set<String> suppressedOutboxRowIds) {
        if (database == null || database.isClosed() || player == null || !player.isOnline()) {
            return;
        }
        UUID playerUuid = player.getUniqueId();
        if (!inFlightDeliveries.add(playerUuid)) {
            return;
        }
        try {
            Map<String, String> labelsByRowId = new HashMap<>();
            // R3-P1-1: recipient-side idempotency receipts live in the player's
            // own PDC (saved atomically with playerdata/inventory), and the
            // inventory add + overflow drop is wrapped so a drop failure after
            // a partial add requeues only the undropped remainder instead of
            // ever redelivering the whole stack.
            RecipientReceiptStore receipts = new PlayerPdcReceiptStore(this, player);
            FuguCookingPlugin.<ItemStack>processPendingDeliveries(
                    playerUuid,
                    DeliveryStore.wrapping(database),
                    row -> {
                        Optional<List<ItemStack>> stacks = resolvePendingDeliveryStacks(row);
                        stacks.ifPresent(list -> labelsByRowId.put(
                                row.id(), list.isEmpty() ? "預かり品" : pendingItemLabel(list.get(0))));
                        return stacks;
                    },
                    (deliveryId, itemIndex, stack) -> handoverWithSafeOverflow(
                            deliveryId,
                            itemIndex,
                            stack,
                            s -> {
                                int original = s.getAmount();
                                Map<Integer, ItemStack> ovf =
                                        player.getInventory().addItem(s.clone());
                                int ovfAmount = ovf.values().stream()
                                        .mapToInt(ItemStack::getAmount)
                                        .sum();
                                int accepted = Math.max(0, original - ovfAmount);
                                return new InventoryAddResult<>(accepted, List.copyOf(ovf.values()));
                            },
                            extra -> player.getWorld().dropItemNaturally(player.getLocation(), extra),
                            // R4-P1-1: persist ALL remainders atomically in one batch
                            // (SQLite single TX, with the fsync DurabilityJournal
                            // fallback rescuing the whole batch under the same
                            // stable ids when the TX rolls back). The boolean
                            // result is returned verbatim — a failure is never
                            // swallowed here, so handoverWithSafeOverflow keeps
                            // the source row uncompleted and buffers the remainder.
                            (batchKey, remainders) -> {
                                List<CookingDatabase.OutboxEntry> entries = new ArrayList<>();
                                if (remainders != null) {
                                    for (ItemStack extra : remainders) {
                                        if (extra == null) {
                                            continue;
                                        }
                                        entries.add(new CookingDatabase.OutboxEntry(
                                                playerUuid,
                                                "item_b64",
                                                "item_b64:" + Base64.getEncoder()
                                                        .encodeToString(extra.serializeAsBytes()),
                                                Math.max(1, extra.getAmount())));
                                    }
                                }
                                return database.persistPendingDeliveriesAtomicWithJournalFallback(
                                        batchKey,
                                        entries,
                                        System.currentTimeMillis(),
                                        msg -> getLogger().log(Level.SEVERE, msg));
                            },
                            unpersistedRemainders,
                            receipts,
                            message -> getLogger().log(Level.WARNING, message)),
                    receipts,
                    message -> getLogger().log(Level.WARNING, message),
                    row -> {
                        String label = labelsByRowId.getOrDefault(row.id(), "預かり品");
                        String notice = pendingDeliveryNotificationMessage(row, label, suppressedOutboxRowIds);
                        if (notice != null) {
                            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.25f);
                            CookingTexts.sendSuccess(player, notice);
                        }
                    });
        } finally {
            inFlightDeliveries.remove(playerUuid);
        }
    }

    /**
     * Delivery persistence port (R2-P1-1): the default implementation wraps
     * {@link CookingDatabase} plus its fsync {@code DurabilityJournal}; tests
     * wrap it further to inject {@code deletePendingDelivery} false/SQLException
     * failures after a successful handover. Delivery keys are the row's String
     * {@code id()} (UUID strings for shop purchases, numeric strings for outbox
     * rows) so both sources share one idempotent path.
     */
    public interface DeliveryStore {
        List<CookingDatabase.PendingDeliveryRow> listPendingDeliveries(UUID playerUuid) throws SQLException;

        boolean deletePendingDelivery(String deliveryId) throws SQLException;

        boolean updatePendingDeliveryProgress(String deliveryId, int deliveredCount) throws SQLException;

        void appendDeliveryProgress(String deliveryId, int deliveredCount);

        void appendDeliveryCompleted(String deliveryId);

        Map<String, Integer> readDeliveryProgress();

        Set<String> readCompletedDeliveryIds();

        /** Default store backed by a real database (and its durability journal). */
        static DeliveryStore wrapping(CookingDatabase db) {
            Objects.requireNonNull(db, "db");
            return new DeliveryStore() {
                @Override
                public List<CookingDatabase.PendingDeliveryRow> listPendingDeliveries(UUID playerUuid)
                        throws SQLException {
                    return db.listPendingDeliveries(playerUuid);
                }

                @Override
                public boolean deletePendingDelivery(String deliveryId) throws SQLException {
                    return db.deletePendingDelivery(deliveryId);
                }

                @Override
                public boolean updatePendingDeliveryProgress(String deliveryId, int deliveredCount)
                        throws SQLException {
                    return db.updatePendingDeliveryProgress(deliveryId, deliveredCount);
                }

                @Override
                public void appendDeliveryProgress(String deliveryId, int deliveredCount) {
                    boolean persisted;
                    try {
                        persisted = db.durabilityJournal().appendDeliveryProgress(deliveryId, deliveredCount);
                    } catch (Exception ex) {
                        throw new IllegalStateException(
                                "durability journal appendDeliveryProgress failed delivery=" + deliveryId, ex);
                    }
                    if (!persisted) {
                        throw new IllegalStateException(
                                "durability journal appendDeliveryProgress disk fsync failed delivery=" + deliveryId);
                    }
                }

                @Override
                public void appendDeliveryCompleted(String deliveryId) {
                    boolean persisted;
                    try {
                        persisted = db.durabilityJournal().appendDeliveryCompleted(deliveryId);
                    } catch (Exception ex) {
                        throw new IllegalStateException(
                                "durability journal appendDeliveryCompleted failed delivery=" + deliveryId, ex);
                    }
                    if (!persisted) {
                        throw new IllegalStateException(
                                "durability journal appendDeliveryCompleted disk fsync failed delivery=" + deliveryId);
                    }
                }

                @Override
                public Map<String, Integer> readDeliveryProgress() {
                    try {
                        Map<String, Integer> progress = db.durabilityJournal().readDeliveryProgressByKey();
                        return progress == null ? Map.of() : Map.copyOf(progress);
                    } catch (Exception ex) {
                        throw new IllegalStateException("durability journal readDeliveryProgressByKey failed", ex);
                    }
                }

                @Override
                public Set<String> readCompletedDeliveryIds() {
                    try {
                        Set<String> completed = db.durabilityJournal().readCompletedDeliveryKeys();
                        return completed == null ? Set.of() : Set.copyOf(completed);
                    } catch (Exception ex) {
                        throw new IllegalStateException("durability journal readCompletedDeliveryKeys failed", ex);
                    }
                }
            };
        }
    }

    /**
     * Recipient-side idempotency receipts (R3-P1-1, R4-P1-2): one receipt per
     * {@code (deliveryId, itemIndex)} handed over to this recipient, held only
     * while uncompleted and released once progress/completion is durable
     * (never FIFO-evicted). The production store ({@link PlayerPdcReceiptStore})
     * persists them in the player's own {@code PersistentDataContainer};
     * Minecraft saves
     * {@code playerdata/<uuid>.dat} (PDC included) atomically with the
     * inventory, so a handed-over item whose delivery progress was never
     * recorded before a restart is still never handed over twice.
     */
    public interface RecipientReceiptStore {
        boolean hasReceipt(String deliveryId, int itemIndex);

        void recordReceipt(String deliveryId, int itemIndex);

        /**
         * R4-P1-2: drops the receipt for one item once its delivery progress
         * is durable (fsync journal), so the item will never be visited again
         * and its receipt slot can be reused. Default no-op for legacy stores.
         */
        default void releaseReceipt(String deliveryId, int itemIndex) {
        }

        /** R4-P1-2: drops every receipt for one delivery once it is journal-completed. */
        default void releaseDelivery(String deliveryId) {
        }

        /** R4-P1-2: {@code true} when no NEW receipt can be recorded without evicting an uncompleted one. */
        default boolean isAtCapacity() {
            return false;
        }

        /** R4-P1-2: number of currently held (uncompleted) receipts. */
        default int size() {
            return 0;
        }

        /**
         * R4-P1-2 migration safeguard: drops receipts whose delivery is not in
         * {@code deliveryIds}. Only invoked by the engine when the store is at
         * capacity at the start of a run — e.g. a legacy PDC ring full of
         * receipts for long-completed deliveries would otherwise block every
         * new delivery forever. Receipts for still-pending deliveries are
         * always kept. Default no-op for legacy stores.
         */
        default void pruneReceiptsToDeliveries(Set<String> deliveryIds) {
        }

        /** No-op store used by the legacy {@code Consumer<T>} overloads (always {@code false}). */
        static RecipientReceiptStore none() {
            return new RecipientReceiptStore() {
                @Override
                public boolean hasReceipt(String deliveryId, int itemIndex) {
                    return false;
                }

                @Override
                public void recordReceipt(String deliveryId, int itemIndex) {
                }
            };
        }
    }

    /** Legacy name for the per-recipient receipt capacity (see {@link #MAX_RECEIPT_RING_SIZE}). */
    public static final int RECEIPT_RING_CAPACITY = 256;

    /**
     * R4-P1-2: default capacity of the uncompleted-receipt store. Receipts are
     * held only until their progress/completion is durable and are then
     * RELEASED — they are never FIFO-evicted while still uncompleted.
     */
    public static final int MAX_RECEIPT_RING_SIZE = 256;

    /** Raw receipt token for one handed-over item: {@code deliveryId + "#" + itemIndex}. */
    public static String receiptToken(String deliveryId, int itemIndex) {
        return (deliveryId == null ? "" : deliveryId) + "#" + itemIndex;
    }

    /** Escapes one receipt-token component ({@code deliveryId}) for prefix matching / encoding. */
    public static String escapeReceiptPart(String part) {
        return escapeReceiptToken(part == null ? "" : part);
    }

    /**
     * R4-P1-2: escaped prefix shared by every receipt token of one delivery:
     * {@code escapeReceiptPart(deliveryId) + "#"}. Production tokens are raw
     * {@link #receiptToken} values, so {@code releaseDelivery} also matches the
     * raw prefix (identical for UUID/numeric/batch ids without escapable chars).
     */
    public static String receiptDeliveryPrefix(String deliveryId) {
        return escapeReceiptPart(deliveryId) + "#";
    }

    /**
     * Encodes a receipt ring for storage: tokens are escaped ({@code \} ->
     * {@code \\}, {@code #} -> {@code \#}, LF -> {@code \n}, CR -> {@code \r})
     * and joined with LF separators. R4-P1-2: the codec is LOSSLESS — it never
     * truncates/evicts tokens, because every token it encodes is an
     * UNCOMPLETED receipt whose eviction could redeliver its item. Capacity
     * is enforced by {@link BoundedReceiptStore} refusing NEW receipts at
     * capacity, never by dropping existing ones.
     */
    public static String encodeReceiptRing(List<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tokens.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(escapeReceiptToken(tokens.get(i) == null ? "" : tokens.get(i)));
        }
        return sb.toString();
    }

    /** Decodes a receipt ring produced by {@link #encodeReceiptRing(List)} back to raw tokens (lossless, R4-P1-2). */
    public static List<String> decodeReceiptRing(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String segment : encoded.split("\n", -1)) {
            if (segment.isEmpty()) {
                continue;
            }
            out.add(unescapeReceiptToken(segment));
        }
        return List.copyOf(out);
    }

    /** Appends one raw receipt token to an encoded ring (lossless, deduplicated; R4-P1-2). */
    public static String appendReceiptToken(String encodedRing, String token) {
        List<String> tokens = new ArrayList<>(decodeReceiptRing(encodedRing));
        String raw = token == null ? "" : token;
        if (!tokens.contains(raw)) {
            tokens.add(raw);
        }
        return encodeReceiptRing(tokens);
    }

    private static String escapeReceiptToken(String token) {
        StringBuilder sb = new StringBuilder(token.length() + 4);
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '#' -> sb.append("\\#");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String unescapeReceiptToken(String escaped) {
        StringBuilder sb = new StringBuilder(escaped.length());
        for (int i = 0; i < escaped.length(); i++) {
            char c = escaped.charAt(i);
            if (c == '\\' && i + 1 < escaped.length()) {
                char next = escaped.charAt(++i);
                switch (next) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    default -> sb.append(next);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * R4-P1-2: bounded store holding ONLY uncompleted receipts. A receipt is
     * added right after its handover side effect and RELEASED as soon as the
     * delivery progress (per item) or completion (per delivery) is durable.
     * At capacity, recording a NEW receipt throws {@link IllegalStateException}
     * instead of evicting an existing uncompleted receipt — eviction would
     * silently re-enable redelivery of that item. Callers (the delivery
     * engine) check {@link #isAtCapacity()} before handing over a new item, so
     * an already-receipted uncompleted item can always resume and release its
     * slot.
     */
    public static final class BoundedReceiptStore implements RecipientReceiptStore {
        /** Default capacity (uncompleted receipts only; released on durable progress/completion). */
        public static final int MAX_RECEIPT_RING_SIZE = FuguCookingPlugin.MAX_RECEIPT_RING_SIZE;

        private final int maxEntries;
        private final LinkedHashSet<String> tokens = new LinkedHashSet<>();

        public BoundedReceiptStore() {
            this(MAX_RECEIPT_RING_SIZE);
        }

        public BoundedReceiptStore(int maxEntries) {
            if (maxEntries < 0) {
                throw new IllegalArgumentException("maxEntries must not be negative: " + maxEntries);
            }
            this.maxEntries = maxEntries;
        }

        public int maxEntries() {
            return maxEntries;
        }

        @Override
        public synchronized boolean hasReceipt(String deliveryId, int itemIndex) {
            return tokens.contains(receiptToken(deliveryId, itemIndex));
        }

        @Override
        public synchronized void recordReceipt(String deliveryId, int itemIndex) {
            String token = receiptToken(deliveryId, itemIndex);
            if (tokens.contains(token)) {
                return;
            }
            if (tokens.size() >= maxEntries) {
                throw new IllegalStateException(
                        "recipient receipt store at capacity (" + maxEntries
                                + "); refusing to evict an uncompleted receipt for " + token);
            }
            tokens.add(token);
        }

        @Override
        public synchronized void releaseReceipt(String deliveryId, int itemIndex) {
            tokens.remove(receiptToken(deliveryId, itemIndex));
        }

        @Override
        public synchronized void releaseDelivery(String deliveryId) {
            String escapedPrefix = receiptDeliveryPrefix(deliveryId);
            String rawPrefix = (deliveryId == null ? "" : deliveryId) + "#";
            tokens.removeIf(token -> token.startsWith(escapedPrefix) || token.startsWith(rawPrefix));
        }

        @Override
        public synchronized boolean isAtCapacity() {
            return tokens.size() >= maxEntries;
        }

        @Override
        public synchronized int size() {
            return tokens.size();
        }

        @Override
        public synchronized void pruneReceiptsToDeliveries(Set<String> deliveryIds) {
            if (deliveryIds == null) {
                return;
            }
            tokens.removeIf(token -> {
                int sep = token.lastIndexOf('#');
                String ownerDeliveryId = sep >= 0 ? token.substring(0, sep) : token;
                return !deliveryIds.contains(ownerDeliveryId);
            });
        }

        /** Encodes every held (uncompleted) token losslessly via {@link #encodeReceiptRing(List)}. */
        public synchronized String encode() {
            return encodeReceiptRing(new ArrayList<>(tokens));
        }

        /**
         * Restores a store from {@link #encode()} output. Every decoded token
         * is kept even when there are more than {@code maxEntries} of them
         * (legacy over-capacity PDC): uncompleted receipts are never dropped,
         * the store simply reports {@link #isAtCapacity()} until enough are
         * released.
         */
        public static BoundedReceiptStore fromEncoded(String raw, int maxEntries) {
            BoundedReceiptStore store = new BoundedReceiptStore(maxEntries);
            store.restoreAll(decodeReceiptRing(raw));
            return store;
        }

        public static BoundedReceiptStore fromEncoded(String raw) {
            return fromEncoded(raw, MAX_RECEIPT_RING_SIZE);
        }

        private synchronized void restoreAll(List<String> restored) {
            if (restored != null) {
                tokens.addAll(restored);
            }
        }
    }

    /**
     * Production {@link RecipientReceiptStore} backed by the player's PDC
     * ({@code delivery_receipts} key): the same {@link BoundedReceiptStore}
     * logic/codec as the in-memory store, persisted to PDC after every
     * record/release. Because PDC data is saved in the same playerdata NBT
     * as the inventory, a receipt recorded after a successful handover
     * survives a restart even when the delivery progress row was never
     * advanced — the item is never re-granted. R4-P1-2: releases happen once
     * progress/completion is durable, and no receipt is ever FIFO-evicted.
     */
    public static final class PlayerPdcReceiptStore implements RecipientReceiptStore {
        private final Player player;
        private final NamespacedKey key;
        private final BoundedReceiptStore store;

        public PlayerPdcReceiptStore(FuguCookingPlugin plugin, Player player) {
            this(player, new NamespacedKey(Objects.requireNonNull(plugin, "plugin"), "delivery_receipts"));
        }

        public PlayerPdcReceiptStore(Player player, NamespacedKey key) {
            this.player = Objects.requireNonNull(player, "player");
            this.key = Objects.requireNonNull(key, "key");
            String encoded = player.getPersistentDataContainer().get(key, PersistentDataType.STRING);
            this.store = BoundedReceiptStore.fromEncoded(encoded, MAX_RECEIPT_RING_SIZE);
        }

        @Override
        public boolean hasReceipt(String deliveryId, int itemIndex) {
            return store.hasReceipt(deliveryId, itemIndex);
        }

        @Override
        public synchronized void recordReceipt(String deliveryId, int itemIndex) {
            store.recordReceipt(deliveryId, itemIndex);
            saveToPdc();
        }

        @Override
        public synchronized void releaseReceipt(String deliveryId, int itemIndex) {
            store.releaseReceipt(deliveryId, itemIndex);
            saveToPdc();
        }

        @Override
        public synchronized void releaseDelivery(String deliveryId) {
            store.releaseDelivery(deliveryId);
            saveToPdc();
        }

        @Override
        public boolean isAtCapacity() {
            return store.isAtCapacity();
        }

        @Override
        public int size() {
            return store.size();
        }

        @Override
        public synchronized void pruneReceiptsToDeliveries(Set<String> deliveryIds) {
            store.pruneReceiptsToDeliveries(deliveryIds);
            saveToPdc();
        }

        private void saveToPdc() {
            player.getPersistentDataContainer().set(key, PersistentDataType.STRING, store.encode());
        }
    }

    /**
     * One handover with receipt awareness (R3-P1-1): returns {@code true} when
     * the item is fully handled (or was already handed over earlier), and
     * {@code false} when nothing was handed over and the caller may safely
     * retry the whole item. Implementations must record the recipient receipt
     * immediately after their side effect, before any post-processing that
     * could throw.
     */
    @FunctionalInterface
    public interface ItemHandover<T> {
        boolean handover(String deliveryId, int itemIndex, T item);
    }

    /** Result of adding one stack to an inventory: how many units were accepted and what overflowed. */
    public record InventoryAddResult<S>(int acceptedCount, List<S> overflowStacks) {
        public InventoryAddResult {
            acceptedCount = Math.max(0, acceptedCount);
            overflowStacks = overflowStacks == null ? List.of() : List.copyOf(overflowStacks);
        }
    }

    /**
     * R4-P1-1: batch persister for undropped overflow remainders. Returns
     * {@code true} only when EVERY remainder is durable (SQLite commit or
     * fsync journal fallback); {@code false} (or a throw) means the caller
     * must keep the remainders buffered and must NOT receipt/complete the
     * source delivery.
     */
    @FunctionalInterface
    public interface RemainderPersister<S> {
        boolean persistRemainders(String batchKey, List<S> remainders);
    }

    /**
     * R4-P1-1: thread-safe holding area for overflow remainders whose durable
     * persist failed after a partial side effect (some units already accepted
     * into the inventory). Keyed by {@link #receiptToken(String, int)}. On a
     * retry the held remainders are re-dropped / re-persisted WITHOUT ever
     * calling the inventory add again, so accepted units are never duplicated.
     */
    public static final class UnpersistedRemainderBuffer<S> {
        private final ConcurrentHashMap<String, List<S>> remaindersByToken = new ConcurrentHashMap<>();

        /** Held remainders for this item, or {@code null} when none are buffered. */
        public List<S> get(String deliveryId, int itemIndex) {
            return remaindersByToken.get(receiptToken(deliveryId, itemIndex));
        }

        /** Buffers a defensive copy of {@code remainders} (an empty/null list clears the entry). */
        public void put(String deliveryId, int itemIndex, List<S> remainders) {
            String token = receiptToken(deliveryId, itemIndex);
            if (remainders == null || remainders.isEmpty()) {
                remaindersByToken.remove(token);
            } else {
                remaindersByToken.put(token, Collections.unmodifiableList(new ArrayList<>(remainders)));
            }
        }

        /** Removes and returns the held remainders for this item (or {@code null}). */
        public List<S> remove(String deliveryId, int itemIndex) {
            return remaindersByToken.remove(receiptToken(deliveryId, itemIndex));
        }

        public boolean isEmpty() {
            return remaindersByToken.isEmpty();
        }

        public int size() {
            return remaindersByToken.size();
        }
    }

    private static String remainderBatchKey(String deliveryId, int itemIndex, int k) {
        return k == 0
                ? deliveryId + ":ovf:" + itemIndex
                : deliveryId + ":ovf:" + itemIndex + ":s" + k;
    }

    private static <S> boolean tryPersistRemainders(
            RemainderPersister<S> persistRemainders,
            String batchKey,
            List<S> remaining,
            Consumer<String> warnLog,
            String deliveryId,
            int itemIndex) {
        if (persistRemainders == null) {
            warnLog.accept("No remainder persister for pending delivery " + deliveryId + " item "
                    + itemIndex + " (remainders kept uncompleted): " + batchKey);
            return false;
        }
        try {
            return persistRemainders.persistRemainders(batchKey, remaining);
        } catch (RuntimeException ex) {
            warnLog.accept("Failed to persist overflow remainders " + batchKey
                    + " for pending delivery " + deliveryId + " (remainders kept uncompleted): "
                    + ex.getMessage());
            return false;
        }
    }

    /**
     * Inventory-add + overflow-drop handover that never duplicates and never
     * loses items (R3-P1-1, R4-P1-1). State machine:
     * <ul>
     *   <li>Already receipted: drop any buffered remainders and return {@code true}.</li>
     *   <li>Buffered unpersisted remainders exist (a previous attempt accepted
     *       units into the inventory but could not persist the undropped
     *       remainder): NEVER call {@code addToInventory} again; re-try only
     *       the overflow drops / remainder persist. Receipt + {@code true}
     *       only once every remainder is durable or dropped; otherwise the
     *       still-undropped slice stays buffered, NO receipt is recorded and
     *       {@code false} keeps the source row uncompleted.</li>
     *   <li>First attempt: a failed add, or a drop failure with no side effect
     *       yet, returns {@code false} with no receipt (safe whole-item
     *       retry). A drop failure AFTER any side effect persists ONLY the
     *       still-undropped remainder under a deterministic batch key; the
     *       receipt is recorded (and {@code true} returned) ONLY when that
     *       persist succeeds. On persist failure the remainder is buffered
     *       and {@code false} is returned WITHOUT a receipt, so the source
     *       row is never completed/lost.</li>
     * </ul>
     */
    public static <S> boolean handoverWithSafeOverflow(
            String deliveryId,
            int itemIndex,
            S stack,
            Function<S, InventoryAddResult<S>> addToInventory,
            Consumer<S> dropOverflow,
            RemainderPersister<S> persistRemainders,
            UnpersistedRemainderBuffer<S> unpersistedBuffer,
            RecipientReceiptStore receipts,
            Consumer<String> warn) {
        Consumer<String> warnLog = warn == null ? message -> {} : warn;
        if (receipts != null && receipts.hasReceipt(deliveryId, itemIndex)) {
            if (unpersistedBuffer != null) {
                unpersistedBuffer.remove(deliveryId, itemIndex);
            }
            return true;
        }
        // Retry of a partially handed-over item whose remainder persist failed:
        // the accepted units are already in the inventory — NEVER add again.
        List<S> heldRemainders = unpersistedBuffer == null ? null : unpersistedBuffer.get(deliveryId, itemIndex);
        if (heldRemainders != null && !heldRemainders.isEmpty()) {
            for (int k = 0; k < heldRemainders.size(); k++) {
                try {
                    if (dropOverflow != null) {
                        dropOverflow.accept(heldRemainders.get(k));
                    }
                } catch (RuntimeException ex) {
                    List<S> remaining = List.copyOf(heldRemainders.subList(k, heldRemainders.size()));
                    String remBatchKey = remainderBatchKey(deliveryId, itemIndex, k);
                    boolean persisted = tryPersistRemainders(
                            persistRemainders, remBatchKey, remaining, warnLog, deliveryId, itemIndex);
                    if (persisted) {
                        unpersistedBuffer.remove(deliveryId, itemIndex);
                        if (receipts != null) {
                            receipts.recordReceipt(deliveryId, itemIndex);
                        }
                        return true;
                    }
                    warnLog.accept("SEVERE overflow remainders for pending delivery " + deliveryId
                            + " item " + itemIndex + " are still unpersisted (no receipt recorded;"
                            + " source row kept uncompleted): " + ex.getMessage());
                    unpersistedBuffer.put(deliveryId, itemIndex, remaining);
                    return false;
                }
            }
            unpersistedBuffer.remove(deliveryId, itemIndex);
            if (receipts != null) {
                receipts.recordReceipt(deliveryId, itemIndex);
            }
            return true;
        }
        InventoryAddResult<S> result;
        try {
            result = addToInventory == null ? null : addToInventory.apply(stack);
        } catch (RuntimeException ex) {
            warnLog.accept("Failed to add pending delivery " + deliveryId + " item " + itemIndex
                    + " to inventory (no receipt recorded; safe to retry): " + ex.getMessage());
            return false;
        }
        if (result == null) {
            warnLog.accept("Inventory add for pending delivery " + deliveryId + " item " + itemIndex
                    + " returned no result (no receipt recorded; safe to retry)");
            return false;
        }
        boolean anySideEffect = result.acceptedCount() > 0;
        List<S> overflow = result.overflowStacks();
        for (int k = 0; k < overflow.size(); k++) {
            S extra = overflow.get(k);
            try {
                if (dropOverflow != null) {
                    dropOverflow.accept(extra);
                }
                anySideEffect = true;
            } catch (RuntimeException ex) {
                if (!anySideEffect) {
                    warnLog.accept("Failed to hand over pending delivery " + deliveryId + " item " + itemIndex
                            + ": nothing reached the inventory and the overflow drop failed"
                            + " (no receipt recorded; safe to retry): " + ex.getMessage());
                    return false;
                }
                // Some units are already with the recipient: NEVER retry the
                // whole item and NEVER rethrow. Persist ONLY the still-
                // undropped remainder; receipt + done ONLY on durable persist.
                List<S> remaining = List.copyOf(overflow.subList(k, overflow.size()));
                String remBatchKey = remainderBatchKey(deliveryId, itemIndex, k);
                boolean persisted = tryPersistRemainders(
                        persistRemainders, remBatchKey, remaining, warnLog, deliveryId, itemIndex);
                if (persisted) {
                    if (receipts != null) {
                        receipts.recordReceipt(deliveryId, itemIndex);
                    }
                    return true;
                }
                warnLog.accept("SEVERE overflow remainders " + remBatchKey + " for pending delivery "
                        + deliveryId + " item " + itemIndex + " failed to persist (no receipt recorded;"
                        + " source row kept uncompleted; remainder buffered for retry): " + ex.getMessage());
                if (unpersistedBuffer != null) {
                    unpersistedBuffer.put(deliveryId, itemIndex, remaining);
                }
                return false;
            }
        }
        if (receipts != null) {
            receipts.recordReceipt(deliveryId, itemIndex);
        }
        return true;
    }

    /**
     * Legacy per-row ({@link BiConsumer}) overload kept for backward
     * compatibility (R4-P1-1): delegates to the batch overload, invoking the
     * per-row callback once per remainder under the legacy deterministic
     * {@code deliveryId + ":ovf:" + itemIndex + ":" + remIdx} keys. If any
     * per-row persist throws, the batch reports {@code false} so the new
     * overload records no receipt and keeps the source row uncompleted
     * (instead of swallowing the failure and completing it).
     */
    public static <S> boolean handoverWithSafeOverflow(
            String deliveryId,
            int itemIndex,
            S stack,
            Function<S, InventoryAddResult<S>> addToInventory,
            Consumer<S> dropOverflow,
            BiConsumer<String, S> persistRemainderRow,
            RecipientReceiptStore receipts,
            Consumer<String> warn) {
        RemainderPersister<S> persister = (batchKey, remainders) -> {
            if (persistRemainderRow == null) {
                return remainders == null || remainders.isEmpty();
            }
            int start = 0;
            if (batchKey != null) {
                int sPos = batchKey.lastIndexOf(":s");
                if (sPos >= 0) {
                    try {
                        start = Integer.parseInt(batchKey.substring(sPos + 2));
                    } catch (NumberFormatException ignored) {
                        start = 0;
                    }
                }
            }
            try {
                if (remainders != null) {
                    for (int i = 0; i < remainders.size(); i++) {
                        String remKey = deliveryId + ":ovf:" + itemIndex + ":" + (start + i);
                        persistRemainderRow.accept(remKey, remainders.get(i));
                    }
                }
            } catch (RuntimeException ex) {
                return false;
            }
            return true;
        };
        return handoverWithSafeOverflow(
                deliveryId, itemIndex, stack, addToInventory, dropOverflow,
                persister, new UnpersistedRemainderBuffer<>(), receipts, warn);
    }

    /**
     * Idempotent pending-delivery engine (R2-P1-1, supersedes P1-4):
     * per-row journal snapshot first; a journal-completed row is NEVER handed
     * over again (delete-cleanup only); partial handovers resume at the exact
     * persisted item index; each successful item is journal-progressed
     * (fsync) and DB-progressed BEFORE the next item; completion is journaled
     * before the DB delete, so a failed/false delete (or a crash/restart in
     * between) can never redeliver. Corrupt rows stay for retry.
     *
     * <p>R3-P1-1: the {@link ItemHandover} overload additionally consults a
     * {@link RecipientReceiptStore} before each item — an item whose receipt
     * was already recorded (side effect done, progress not yet appended) is
     * skipped entirely and only its progress advances, so a throw/interruption
     * after the side effect can never redeliver it. The legacy
     * {@code Consumer<T>} overloads delegate with
     * {@link RecipientReceiptStore#none()} and a {@code null} progress hook.</p>
     *
     * @return number of rows completed by this run (handed over, or replay-cleaned)
     */
    public static <T> int processPendingDeliveries(
            UUID playerUuid,
            CookingDatabase db,
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<T>>> resolver,
            Consumer<T> deliverer,
            Consumer<String> warnLogger) {
        return processPendingDeliveries(playerUuid, db, resolver, deliverer, warnLogger, null);
    }

    public static <T> int processPendingDeliveries(
            UUID playerUuid,
            CookingDatabase db,
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<T>>> resolver,
            Consumer<T> deliverer,
            Consumer<String> warnLogger,
            Consumer<CookingDatabase.PendingDeliveryRow> onDelivered) {
        if (db == null) {
            return 0;
        }
        return processPendingDeliveries(
                playerUuid, DeliveryStore.wrapping(db), resolver, deliverer, warnLogger, onDelivered);
    }

    public static <T> int processPendingDeliveries(
            UUID playerUuid,
            DeliveryStore store,
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<T>>> resolver,
            Consumer<T> deliverer,
            Consumer<String> warnLogger) {
        return processPendingDeliveries(playerUuid, store, resolver, deliverer, warnLogger, null);
    }

    public static <T> int processPendingDeliveries(
            UUID playerUuid,
            DeliveryStore store,
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<T>>> resolver,
            Consumer<T> deliverer,
            Consumer<String> warnLogger,
            Consumer<CookingDatabase.PendingDeliveryRow> onDelivered) {
        if (store == null || playerUuid == null || resolver == null || deliverer == null) {
            return 0;
        }
        ItemHandover<T> handover = (deliveryId, itemIndex, item) -> {
            deliverer.accept(item);
            return true;
        };
        return processPendingDeliveries(
                playerUuid, store, resolver, handover,
                RecipientReceiptStore.none(), warnLogger, onDelivered, null);
    }

    /** Receipt-aware overload without a progress-append test hook (R3-P1-1). */
    public static <T> int processPendingDeliveries(
            UUID playerUuid,
            DeliveryStore store,
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<T>>> resolver,
            ItemHandover<T> handover,
            RecipientReceiptStore receipts,
            Consumer<String> warnLogger,
            Consumer<CookingDatabase.PendingDeliveryRow> onDelivered) {
        return processPendingDeliveries(
                playerUuid, store, resolver, handover, receipts, warnLogger, onDelivered, null);
    }

    /**
     * Receipt-aware pending-delivery engine (R3-P1-1). Per item: skip items
     * with a recorded recipient receipt; otherwise hand over (receipt recorded
     * by the handover right after its side effect), then run
     * {@code beforeProgressAppendHook} (test seam: an exception here models a
     * crash between handover and progress append and propagates), then journal
     * and DB progress.
     */
    public static <T> int processPendingDeliveries(
            UUID playerUuid,
            DeliveryStore store,
            Function<CookingDatabase.PendingDeliveryRow, Optional<List<T>>> resolver,
            ItemHandover<T> handover,
            RecipientReceiptStore receipts,
            Consumer<String> warnLogger,
            Consumer<CookingDatabase.PendingDeliveryRow> onDelivered,
            Runnable beforeProgressAppendHook) {
        if (store == null || playerUuid == null || resolver == null || handover == null) {
            return 0;
        }
        RecipientReceiptStore effectiveReceipts =
                receipts == null ? RecipientReceiptStore.none() : receipts;
        Consumer<String> warn = warnLogger == null ? message -> {} : warnLogger;
        List<CookingDatabase.PendingDeliveryRow> pending;
        try {
            pending = store.listPendingDeliveries(playerUuid);
        } catch (SQLException ex) {
            warn.accept("Failed to list pending deliveries for " + playerUuid + ": " + ex.getMessage());
            return 0;
        }
        if (pending == null || pending.isEmpty()) {
            return 0;
        }
        // R4-P1-2 migration safeguard: at capacity, drop only receipts whose
        // delivery is not pending at all (long-completed legacy PDC tokens).
        // Receipts for pending deliveries are kept, so uncompleted items can
        // always resume and release their slots below.
        try {
            if (effectiveReceipts.isAtCapacity()) {
                Set<String> pendingDeliveryIds = new HashSet<>();
                for (CookingDatabase.PendingDeliveryRow pendingRow : pending) {
                    if (pendingRow != null) {
                        pendingDeliveryIds.add(pendingRow.id());
                    }
                }
                effectiveReceipts.pruneReceiptsToDeliveries(pendingDeliveryIds);
            }
        } catch (RuntimeException ex) {
            warn.accept("Failed to prune stale recipient receipts for " + playerUuid
                    + " (pending deliveries kept for resume): " + ex.getMessage());
        }
        int completedRows = 0;
        for (CookingDatabase.PendingDeliveryRow row : pending) {
            if (row == null) {
                continue;
            }
            String deliveryId = row.id();

            // Fresh journal snapshot per row: completed replay + partial progress.
            Set<String> completedIds;
            Map<String, Integer> journalProgress;
            try {
                completedIds = store.readCompletedDeliveryIds();
                journalProgress = store.readDeliveryProgress();
            } catch (RuntimeException ex) {
                warn.accept("Failed to read durability journal for pending delivery " + deliveryId
                        + " (row kept for retry): " + ex.getMessage());
                continue;
            }
            if (completedIds == null) {
                completedIds = Set.of();
            }
            if (journalProgress == null) {
                journalProgress = Map.of();
            }

            if (completedIds.contains(deliveryId)) {
                // Handed over in a previous run; only the DB delete failed/was cut off.
                // Never deliver again — cleanup only (exactly-once replay guard).
                try {
                    boolean deleted = store.deletePendingDelivery(deliveryId);
                    if (!deleted) {
                        warn.accept("Pending delivery " + deliveryId
                                + " is journal-completed but DB delete returned false (cleanup deferred)");
                    }
                } catch (SQLException ex) {
                    warn.accept("Pending delivery " + deliveryId
                            + " is journal-completed but DB cleanup failed (cleanup deferred): "
                            + ex.getMessage());
                }
                // R4-P1-2: completion is already durable in the journal, so this
                // delivery's receipts are no longer needed to prevent redelivery.
                try {
                    effectiveReceipts.releaseDelivery(deliveryId);
                } catch (RuntimeException ex) {
                    warn.accept("Failed to release receipts for journal-completed pending delivery "
                            + deliveryId + " (completion is durable; no redelivery): " + ex.getMessage());
                }
                completedRows++;
                continue;
            }

            Optional<List<T>> resolved;
            try {
                resolved = resolver.apply(row);
            } catch (RuntimeException ex) {
                warn.accept("Failed to resolve pending delivery " + deliveryId
                        + " kind=" + row.itemKind() + " id=" + row.itemId()
                        + " (row kept for retry): " + ex.getMessage());
                continue;
            }
            if (resolved == null || resolved.isEmpty() || resolved.get().isEmpty()) {
                warn.accept("Could not restore pending delivery " + deliveryId
                        + " kind=" + row.itemKind() + " id=" + row.itemId() + " (row kept for retry)");
                continue;
            }
            List<T> items = resolved.get();
            boolean anyDeliverable = items.stream().anyMatch(item -> item != null);
            if (!anyDeliverable) {
                warn.accept("Pending delivery " + deliveryId + " resolved to no items (row kept for retry)");
                continue;
            }

            int alreadyDelivered = Math.max(row.deliveredCount(), journalProgress.getOrDefault(deliveryId, 0));
            if (alreadyDelivered >= items.size()) {
                // Every item was handed over previously; only finalization was cut off.
                if (!finalizeCompletedDelivery(store, deliveryId, warn)) {
                    continue;
                }
                // R4-P1-2: finalize fsynced DELIVERY_DONE — release every receipt.
                try {
                    effectiveReceipts.releaseDelivery(deliveryId);
                } catch (RuntimeException ex) {
                    warn.accept("Failed to release receipts for completed pending delivery "
                            + deliveryId + " (completion is durable; no redelivery): " + ex.getMessage());
                }
                completedRows++;
                continue;
            }

            boolean handoverFailed = false;
            for (int i = alreadyDelivered; i < items.size(); i++) {
                T item = items.get(i);
                if (item != null) {
                    boolean alreadyReceipted;
                    try {
                        alreadyReceipted = effectiveReceipts.hasReceipt(deliveryId, i);
                    } catch (RuntimeException ex) {
                        warn.accept("Failed to read recipient receipt for pending delivery " + deliveryId
                                + " at item " + i + " (row kept for resume): " + ex.getMessage());
                        handoverFailed = true;
                        break;
                    }
                    if (!alreadyReceipted) {
                        // R4-P1-2 capacity guard: never hand over a NEW item when
                        // recording its receipt would require evicting an
                        // uncompleted receipt. Already-receipted items skip this
                        // check, so they always resume, progress and release.
                        boolean atCapacity;
                        try {
                            atCapacity = effectiveReceipts.isAtCapacity();
                        } catch (RuntimeException ex) {
                            warn.accept("Failed to check recipient receipt capacity for pending delivery "
                                    + deliveryId + " at item " + i + " (row kept for resume): "
                                    + ex.getMessage());
                            handoverFailed = true;
                            break;
                        }
                        if (atCapacity) {
                            warn.accept("Recipient receipt store is at capacity for pending delivery "
                                    + deliveryId + " at item " + i
                                    + " (row kept for resume; existing uncompleted receipts are never evicted)");
                            handoverFailed = true;
                            break;
                        }
                        boolean handedOver;
                        try {
                            handedOver = handover.handover(deliveryId, i, item);
                        } catch (RuntimeException ex) {
                            // Receipt-aware handovers record their receipt right after the side
                            // effect; if one is already recorded, the next run skips this item
                            // entirely and only advances progress (R3-P1-1).
                            // Progress for items [0, i) is already journaled; resume restarts at i.
                            warn.accept("Failed to hand over pending delivery " + deliveryId
                                    + " at item " + i + " (progress " + i + " persisted; row kept for resume): "
                                    + ex.getMessage());
                            handoverFailed = true;
                            break;
                        }
                        if (!handedOver) {
                            warn.accept("Handover returned false for pending delivery " + deliveryId
                                    + " at item " + i + " (progress " + i + " persisted; row kept for resume)");
                            handoverFailed = true;
                            break;
                        }
                    }
                }
                if (beforeProgressAppendHook != null) {
                    beforeProgressAppendHook.run();
                }
                try {
                    store.appendDeliveryProgress(deliveryId, i + 1);
                } catch (RuntimeException ex) {
                    warn.accept("Failed to persist delivery progress for " + deliveryId
                            + " at " + (i + 1) + " (row kept; next item not handed over): " + ex.getMessage());
                    handoverFailed = true;
                    break;
                }
                // R4-P1-2 / R5-P1-1: progress for item i is now fsynced in the journal,
                // so an intermediate item will never be visited again — release its
                // receipt slot. The FINAL item's receipt is kept until
                // finalizeCompletedDelivery has fsynced DELIVERY_DONE and returned
                // true (releaseDelivery there), so neither a PROGRESS failure nor a
                // DONE failure (+ failed/unreached DB delete) can ever redeliver it
                // after a restart, while at most one receipt stays held at a time.
                if (i + 1 < items.size()) {
                    try {
                        effectiveReceipts.releaseReceipt(deliveryId, i);
                    } catch (RuntimeException ex) {
                        warn.accept("Failed to release recipient receipt for pending delivery " + deliveryId
                                + " at item " + i + " (journal progress is durable; resume is safe): "
                                + ex.getMessage());
                    }
                }
                try {
                    store.updatePendingDeliveryProgress(deliveryId, i + 1);
                } catch (SQLException | RuntimeException ex) {
                    // Journal already recorded i+1; the DB progress write is best-effort mirror.
                    warn.accept("Failed to persist DB delivery progress for " + deliveryId
                            + " at " + (i + 1) + " (journal recorded; resume is safe): " + ex.getMessage());
                }
            }
            if (handoverFailed) {
                continue;
            }

            if (!finalizeCompletedDelivery(store, deliveryId, warn)) {
                continue;
            }
            // R4-P1-2: finalize fsynced DELIVERY_DONE — release every receipt.
            try {
                effectiveReceipts.releaseDelivery(deliveryId);
            } catch (RuntimeException ex) {
                warn.accept("Failed to release receipts for completed pending delivery "
                        + deliveryId + " (completion is durable; no redelivery): " + ex.getMessage());
            }
            completedRows++;
            if (onDelivered != null) {
                try {
                    onDelivered.accept(row);
                } catch (RuntimeException ex) {
                    warn.accept("Post-delivery notification failed for " + deliveryId + ": " + ex.getMessage());
                }
            }
        }
        return completedRows;
    }

    /**
     * Journals completion FIRST (fsync), then attempts the DB delete. A false /
     * failed delete after journaling is safe: the next run replays as
     * cleanup-only. Returns false only when the journal append itself failed
     * (R5-P1-1: a DONE fsync failure, surfaced as an exception by
     * {@link DeliveryStore#wrapping}, returns false immediately here — the DB
     * delete is never reached and the final receipt stays held by the caller).
     */
    private static boolean finalizeCompletedDelivery(
            DeliveryStore store, String deliveryId, Consumer<String> warn) {
        try {
            store.appendDeliveryCompleted(deliveryId);
        } catch (RuntimeException ex) {
            warn.accept("Failed to persist delivery completion for " + deliveryId
                    + " (row kept; retry resumes from progress without redelivery): " + ex.getMessage());
            return false;
        }
        try {
            boolean deleted = store.deletePendingDelivery(deliveryId);
            if (!deleted) {
                warn.accept("Pending delivery " + deliveryId
                        + " completed in journal but DB delete returned false (cleanup deferred; no redelivery)");
            }
        } catch (SQLException ex) {
            warn.accept("Pending delivery " + deliveryId
                    + " completed in journal but DB delete failed (cleanup deferred; no redelivery): "
                    + ex.getMessage());
        }
        return true;
    }

    /** Decodes a bare Base64 payload or an {@code item_b64:...} value; empty on any failure. */
    public static Optional<byte[]> decodeItemB64Bytes(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String b64 = raw.strip();
        if (b64.startsWith("item_b64:")) {
            b64 = b64.substring("item_b64:".length()).strip();
        }
        if (b64.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Base64.getDecoder().decode(b64));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    /**
     * Restores a pending-delivery row to item stacks. Unknown kinds, unknown
     * utensil/seasoning ids, corrupt Base64, deserialize failures and null/AIR
     * stacks all resolve to {@link Optional#empty()} so the caller keeps the row.
     */
    public static Optional<List<ItemStack>> resolvePendingDeliveryStacks(CookingDatabase.PendingDeliveryRow row) {
        if (row == null) {
            return Optional.empty();
        }
        String rawItemId = row.itemId() == null ? "" : row.itemId();
        String kind = normalizePendingItemKind(row);
        if ("item_b64".equals(kind) || rawItemId.startsWith("item_b64:")) {
            Optional<byte[]> bytes = decodeItemB64Bytes(rawItemId);
            if (bytes.isEmpty()) {
                return Optional.empty();
            }
            ItemStack restored;
            try {
                restored = ItemStack.deserializeBytes(bytes.get());
                if (restored == null || restored.getType().isAir()) {
                    return Optional.empty();
                }
            } catch (RuntimeException ex) {
                return Optional.empty();
            }
            return Optional.of(List.of(restored));
        }
        if ("utensil".equals(kind) || "station_utensil".equals(kind)) {
            Optional<UtensilType> utensilOpt = UtensilType.byId(rawItemId);
            if (utensilOpt.isEmpty()) {
                return Optional.empty();
            }
            List<ItemStack> stacks = new ArrayList<>();
            int count = Math.max(1, row.amount());
            for (int i = 0; i < count; i++) {
                stacks.add(CookingItems.createUtensil(utensilOpt.get(), 1));
            }
            return Optional.of(stacks);
        }
        if ("seasoning".equals(kind)) {
            Optional<SeasoningType> typeOpt = SeasoningType.byId(rawItemId);
            if (typeOpt.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(List.of(
                    CookingItems.createSeasoning(typeOpt.get(), Math.max(1, row.amount()))));
        }
        if ("seed".equals(kind)) {
            Optional<CropType> cropOpt = CropType.byId(rawItemId);
            if (cropOpt.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(List.of(
                    CookingItems.createSeed(cropOpt.get(), Math.max(1, row.amount()))));
        }
        if ("skillet".equals(kind)) {
            List<ItemStack> stacks = new ArrayList<>();
            int count = Math.max(1, row.amount());
            for (int i = 0; i < count; i++) {
                stacks.add(CookingItems.createUtensil(UtensilType.IRON_SKILLET, 1));
            }
            return Optional.of(stacks);
        }
        return Optional.empty();
    }

    private static String pendingItemLabel(ItemStack stack) {
        try {
            if (stack == null) {
                return "預かり品";
            }
            var utensil = CookingItems.readUtensilType(stack);
            if (utensil.isPresent()) {
                return utensil.get().displayName();
            }
            var seasoning = CookingItems.readSeasoningType(stack);
            if (seasoning.isPresent()) {
                return seasoning.get().displayName();
            }
            var seed = CookingItems.readSeedCrop(stack);
            if (seed.isPresent()) {
                return seed.get().seedDisplayName();
            }
            var ingredient = CookingItems.readIngredientId(stack);
            if (ingredient.isPresent()) {
                return ingredient.get().displayName();
            }
            var dish = CookingItems.readDishMeta(stack);
            if (dish.isPresent()) {
                var catalogDish = DishCatalog.byId(dish.get().dishId());
                if (catalogDish.isPresent()
                        && catalogDish.get().displayName() != null
                        && !catalogDish.get().displayName().isBlank()) {
                    return catalogDish.get().displayName();
                }
                if (dish.get().displayName() != null && !dish.get().displayName().isBlank()) {
                    return dish.get().displayName();
                }
            }
            try {
                var meta = stack.getItemMeta();
                if (meta != null && meta.displayName() != null) {
                    String plain = PlainTextComponentSerializer.plainText().serialize(meta.displayName());
                    if (plain != null && !plain.isBlank()) {
                        return plain;
                    }
                }
            } catch (RuntimeException ignored) {
                // Fall through to the generic held-item label below.
            }
            return "預かり品";
        } catch (RuntimeException ignored) {
            return "預かり品";
        }
    }

    /** Registers all 5 placeable-utensil crafting recipes (§1.2); removed again in onDisable. */
    private void registerUtensilRecipes() {
        RecipeChoice planks = new RecipeChoice.MaterialChoice(new ArrayList<>(Tag.PLANKS.getValues()));

        NamespacedKey skilletKey = registerRecipe(
                UtensilType.IRON_SKILLET, "iron_skillet_craft", CookingItems.createUtensil(UtensilType.IRON_SKILLET, 1),
                recipe -> {
                    recipe.shape("III", " S ");
                    recipe.setIngredient('I', Material.IRON_INGOT);
                    recipe.setIngredient('S', Material.STICK);
                });
        utensilRecipeKeys.put(UtensilType.IRON_SKILLET, skilletKey);

        NamespacedKey cuttingKey = registerRecipe(
                UtensilType.CUTTING_BOARD, "cutting_board_craft",
                CookingItems.createUtensil(UtensilType.CUTTING_BOARD, 1),
                recipe -> {
                    recipe.shape(" I ", "PPP");
                    recipe.setIngredient('I', Material.IRON_INGOT);
                    recipe.setIngredient('P', planks);
                });
        utensilRecipeKeys.put(UtensilType.CUTTING_BOARD, cuttingKey);

        NamespacedKey ovenKey = registerRecipe(
                UtensilType.STONE_OVEN, "stone_oven_craft",
                CookingItems.createUtensil(UtensilType.STONE_OVEN, 1),
                recipe -> {
                    recipe.shape("BBB", "BFB", "CCC");
                    recipe.setIngredient('B', Material.BRICKS);
                    recipe.setIngredient('F', Material.FURNACE);
                    recipe.setIngredient('C', Material.COBBLESTONE);
                });
        utensilRecipeKeys.put(UtensilType.STONE_OVEN, ovenKey);

        NamespacedKey cafeKey = registerRecipe(
                UtensilType.CAFE_COUNTER, "cafe_counter_craft",
                CookingItems.createUtensil(UtensilType.CAFE_COUNTER, 1),
                recipe -> {
                    recipe.shape("GSG", "PPP");
                    recipe.setIngredient('G', Material.GLASS_BOTTLE);
                    recipe.setIngredient('S', Material.SUGAR);
                    recipe.setIngredient('P', planks);
                });
        utensilRecipeKeys.put(UtensilType.CAFE_COUNTER, cafeKey);

        NamespacedKey smokerKey = registerRecipe(
                UtensilType.SMOKER_HEARTH, "smoker_hearth_craft",
                CookingItems.createUtensil(UtensilType.SMOKER_HEARTH, 1),
                recipe -> {
                    recipe.shape("ICI", "CSC", "CCC");
                    recipe.setIngredient('I', Material.IRON_INGOT);
                    recipe.setIngredient('C', Material.COBBLESTONE);
                    recipe.setIngredient('S', Material.SMOKER);
                });
        utensilRecipeKeys.put(UtensilType.SMOKER_HEARTH, smokerKey);
    }

    private NamespacedKey registerRecipe(
            UtensilType utensil, String keyName, ItemStack result,
            java.util.function.Consumer<ShapedRecipe> shaper) {
        NamespacedKey key = new NamespacedKey(this, keyName);
        getServer().removeRecipe(key);
        ShapedRecipe recipe = new ShapedRecipe(key, result);
        shaper.accept(recipe);
        getServer().addRecipe(recipe);
        return key;
    }

    private void closeDatabaseQuietly() {
        if (database != null) {
            try {
                database.close();
            } catch (IOException ex) {
                getLogger().log(Level.WARNING, "cooking db close failed", ex);
            }
            database = null;
        }
    }

    /** Attribution target for DB writes: the chef when known, otherwise the outcome player. */
    static UUID cookAttributionUuid(UUID chefUuid, CookCompletionCallback.CookOutcome outcome) {
        if (chefUuid != null) {
            return chefUuid;
        }
        return outcome == null || outcome.player() == null ? null : outcome.player().getUniqueId();
    }

    private final class PluginCookCallback implements StationListener.ChefAttributionCallback {
        @Override
        public void onCookCompleteWithChef(
                CookOutcome outcome, UUID chefUuid, String chefName, Player collector) {
            if (outcome == null || database == null) {
                return;
            }
            // R2-P2-1: XP/Dex/journal/title attribution ALWAYS targets the chef
            // (job starter for proxy-collected smoker dishes); only the
            // notifications prefer an online chef, falling back to the collector.
            // In these handlers `player` is the notification target and
            // `playerUuid` is the attribution target.
            UUID attributionUuid = cookAttributionUuid(chefUuid, outcome);
            String attributionName = chefName != null && !chefName.isBlank()
                    ? chefName : outcome.player().getName();
            Player notifyPlayer = collector != null ? collector : outcome.player();
            try {
                Player chefOnline = Bukkit.getPlayer(attributionUuid);
                if (chefOnline != null && chefOnline.isOnline()) {
                    notifyPlayer = chefOnline;
                }
            } catch (RuntimeException ignored) {
            }
            Player player = notifyPlayer;
            UUID playerUuid = attributionUuid;
            long nowMs = System.currentTimeMillis();

            ProfileRow beforeProfile;
            try {
                beforeProfile = database.getOrCreateProfile(playerUuid, nowMs);
            } catch (SQLException ex) {
                getLogger().log(Level.WARNING, "Failed to load profile before cook complete", ex);
                beforeProfile = null;
            }

            switch (outcome.kind()) {
                case STANDARD_DISH -> handleStandardComplete(
                        player, playerUuid, attributionName, outcome, beforeProfile, nowMs);
                case AI_CUSTOM -> handleAiComplete(
                        player, playerUuid, attributionName, outcome, beforeProfile, nowMs);
                case AGED_CHEESE -> handleAgedCheeseComplete(player, playerUuid, beforeProfile, nowMs);
                case CAULDRON_SUB_RECIPE -> handleCauldronSubRecipeComplete(player, playerUuid, outcome, beforeProfile, nowMs);
            }
            try {
                AdventureGuideSignals.markStep(playerUuid, AdventureGuideSteps.CH3_COOK);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
            recordThreeStarCookForJournal(player, playerUuid, outcome, beforeProfile, nowMs);
        }

        /**
         * 案B (§4.2/§4.3): non-bizarre ★★★ cooks feed the Chef's Journal axes
         * (THREE_STAR_COOKS + STATION_MASTERY) with zero coin issuance.
         */
        private void recordThreeStarCookForJournal(
                Player player, UUID playerUuid, CookOutcome outcome, ProfileRow beforeProfile, long nowMs) {
            if (outcome.bizarre() || outcome.stars() < 3 || database == null) {
                return;
            }
            try {
                int aiDiscoveries = database.countAiDiscoveriesByPlayer(playerUuid);
                java.util.Set<ChefJournalMilestone> beforeUnlocked = beforeProfile == null
                        ? java.util.Set.of()
                        : new java.util.HashSet<>(ChefJournalMilestone.newlyUnlocked(
                                beforeProfile.claimedMilestones(),
                                aiDiscoveries,
                                beforeProfile.threeStarCooks(),
                                beforeProfile.feastGuestsServed(),
                                beforeProfile.masteredStations().size()));
                ProfileRow after = database.recordThreeStarCook(playerUuid, outcome.station(), nowMs);
                for (ChefJournalMilestone milestone : ChefJournalMilestone.newlyUnlocked(
                        after.claimedMilestones(),
                        aiDiscoveries,
                        after.threeStarCooks(),
                        after.feastGuestsServed(),
                        after.masteredStations().size())) {
                    if (beforeUnlocked.contains(milestone)) {
                        continue;
                    }
                    CookingTexts.sendHighlight(
                            player,
                            "シェフ手帳で新称号「" + milestone.title() + "」を解放しました！"
                                    + "「/cook rank」で特典を受け取れます！");
                    player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.25f);
                }
            } catch (SQLException ex) {
                getLogger().log(Level.WARNING, "Failed to record three-star cook for journal", ex);
            }
        }

        @Override
        public boolean onOpenRecipeBook(Player player, DishStation station) {
            if (player == null || cookingGui == null) {
                return false;
            }
            cookingGui.openDex(player);
            return true;
        }
    }

    private void handleStandardComplete(
            Player player,
            UUID playerUuid,
            String chefName,
            CookCompletionCallback.CookOutcome outcome,
            ProfileRow beforeProfile,
            long nowMs) {
        DishDefinition dish = outcome.standardDish();
        if (dish == null) {
            return;
        }
        try {
            DexEntry entry = database.recordCook(playerUuid, dish.id(), outcome.stars(), nowMs);

            long xp = 15L
                    + (outcome.stars() * 5L)
                    + (outcome.preferredStationMatched() ? 10L : 0L)
                    + (dish.isFeastPlatter() ? 15L : 0L);
            boolean dailyDouble = DailySpecial.forToday().id().equals(dish.id())
                    && database.tryClaimDailyBonusDay(playerUuid, DailySpecial.currentDayKey(), nowMs);
            if (dailyDouble) {
                xp *= 2L;
            }

            ProfileRow afterProfile = database.addXpAndUpdateRank(playerUuid, xp, nowMs);
            if (entry.cookCount() == 1) {
                CookingTexts.sendHighlight(player, "新レシピ発見！図鑑に「" + dish.displayName() + "」を登録しました！");
            }
            if (dailyDouble) {
                CookingTexts.sendHighlight(player, "本日のまかないボーナス！獲得XP 2倍（+" + xp + " XP）");
            } else {
                CookingTexts.sendInfo(
                        player,
                        "「" + dish.displayName() + " " + CookingTexts.starsSolid(outcome.stars())
                                + "」が完成！（+" + xp + " XP）");
            }

            notifyRankUpIfNeeded(player, beforeProfile, afterProfile);

            handleLegendaryFishOutcome(player, playerUuid, chefName, outcome, afterProfile, nowMs);
        } catch (SQLException ex) {
            getLogger().log(Level.WARNING, "Failed to record standard cook completion", ex);
        }
    }

    private void handleAiComplete(
            Player player,
            UUID playerUuid,
            String chefName,
            CookCompletionCallback.CookOutcome outcome,
            ProfileRow beforeProfile,
            long nowMs) {
        long xp = outcome.bizarre() ? 5L : (15L + outcome.stars() * 5L);
        try {
            ProfileRow afterProfile = database.addXpAndUpdateRank(playerUuid, xp, nowMs);
            AiRecipeRecord ai = outcome.aiRecipe();
            if (ai != null) {
                if (outcome.bizarre()) {
                    CookingTexts.sendWarn(player, "AI珍味「" + ai.displayName() + "」が誕生…（+" + xp + " XP）");
                } else {
                    CookingTexts.sendInfo(
                            player,
                            "AI創作「" + ai.displayName() + " " + CookingTexts.starsSolid(outcome.stars())
                                    + "」が完成！（+" + xp + " XP）");
                }
                if (!ai.comment().isBlank()) {
                    CookingTexts.sendInfo(player, "[AI食レポ] 「" + ai.comment() + "」");
                }
                if (!ai.comboHash().isBlank() && config.visualEnabled()) {
                    net.kyori.adventure.text.Component studioButton = net.kyori.adventure.text.Component
                            .text("[見た目スタジオ]", net.kyori.adventure.text.format.NamedTextColor.GOLD)
                            .clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand(
                                    "/cook studio " + ai.comboHash()))
                            .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(
                                    net.kyori.adventure.text.Component.text(
                                            "この料理のAI見た目（24x24＋3D）を作成・編集します",
                                            net.kyori.adventure.text.format.NamedTextColor.WHITE)));
                    player.sendMessage(CookingTexts.prefix().append(studioButton));
                }
                if (!ai.fromCache()) {
                    CookingTexts.sendHighlight(
                            player,
                            "初考案レシピ登録！考案者クレジット: " + chefName + "（共有図鑑へ保存）");
                } else if (!ai.discovererName().isBlank()) {
                    CookingTexts.sendInfo(
                            player,
                            "考案者: " + ai.discovererName() + "（累計調理 " + ai.timesCooked() + " 回）");
                }
            }
            notifyRankUpIfNeeded(player, beforeProfile, afterProfile);
            handleLegendaryFishOutcome(player, playerUuid, chefName, outcome, afterProfile, nowMs);
        } catch (SQLException ex) {
            getLogger().log(Level.WARNING, "Failed to record AI cook completion", ex);
        }
    }

    private void handleAgedCheeseComplete(
            Player player, UUID playerUuid, ProfileRow beforeProfile, long nowMs) {
        long xp = 10L;
        try {
            ProfileRow afterProfile = database.addXpAndUpdateRank(playerUuid, xp, nowMs);
            CookingTexts.sendSuccess(player, "熟成チーズ ×2 が完成しました！（+" + xp + " XP）");
            notifyRankUpIfNeeded(player, beforeProfile, afterProfile);
        } catch (SQLException ex) {
            getLogger().log(Level.WARNING, "Failed to record aged cheese cook completion", ex);
        }
    }

    /**
     * B-253: cauldron ingredient crafting completes like aged cheese (same XP, no dish dex
     * registration) but is reported as an ingredient obtained.
     */
    private void handleCauldronSubRecipeComplete(
            Player player, UUID playerUuid, CookCompletionCallback.CookOutcome outcome,
            ProfileRow beforeProfile, long nowMs) {
        long xp = 10L;
        try {
            ProfileRow afterProfile = database.addXpAndUpdateRank(playerUuid, xp, nowMs);
            int count = outcome != null && outcome.resultItem() != null ? outcome.resultItem().getAmount() : 1;
            String label = outcome != null ? outcome.displayName() : "食材";
            CookingTexts.sendSuccess(player, label + " ×" + count + " を獲得しました！（+" + xp + " XP）");
            notifyRankUpIfNeeded(player, beforeProfile, afterProfile);
        } catch (SQLException ex) {
            getLogger().log(Level.WARNING, "Failed to record cauldron sub-recipe completion", ex);
        }
    }

    private void notifyRankUpIfNeeded(Player player, ProfileRow beforeProfile, ProfileRow afterProfile) {
        if (beforeProfile == null || afterProfile == null) {
            return;
        }
        if (afterProfile.rankLevel() <= beforeProfile.rankLevel()) {
            return;
        }
        CookingRank rank = CookingRank.forLevel(afterProfile.rankLevel());
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.25f);
        String extra = rank.extraFeastServings() > 0
                ? " / 特典: 大皿 +" + rank.extraFeastServings() + "人前"
                : (rank.qualityBonusPercent() > 0 ? " / 品質補正 +" + rank.qualityBonusPercent() + "%" : "");
        CookingTexts.sendHighlight(
                player,
                "料理人ランクアップ！ Lv." + rank.level() + "「" + rank.title() + "」" + extra);
    }

    private void handleLegendaryFishOutcome(
            Player player,
            UUID playerUuid,
            String chefName,
            CookCompletionCallback.CookOutcome outcome,
            ProfileRow profile,
            long nowMs) throws SQLException {
        if (!outcome.fishEvaluation().hasLegendary()) {
            return;
        }
        String hiddenTitle = outcome.fishEvaluation().hiddenTitleUnlock();
        if (!hiddenTitle.isBlank()
                && profile != null
                && profile.title().isBlank()
                && !config.all3StarTitle().equals(profile.title())) {
            database.setTitle(playerUuid, hiddenTitle, nowMs);
            CookingTexts.sendHighlight(player, "特別称号「" + hiddenTitle + "」を獲得しました！");
        }
        String fishCredit = outcome.fishEvaluation().fishCredit().isBlank()
                ? "伝説の魚"
                : outcome.fishEvaluation().fishCredit();
        Bukkit.broadcast(CookingTexts.highlight(
                chefName
                        + " が伝説の魚「"
                        + fishCredit
                        + "」を捌き、「"
                        + outcome.displayName()
                        + " "
                        + CookingTexts.starsSolid(outcome.stars())
                        + "」を完成させました！"));
    }
}
