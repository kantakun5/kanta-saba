package dev.fugu.villager;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.entitlement.MailboxItemPayloadVerifier;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.api.reward.DailyChallengeProgressService;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.api.trader.TrainingDummyLedgerService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguVillagerBridgePlugin extends JavaPlugin {
    private VillagerPurchaseService purchaseService;
    private VillagerTradeGui tradeGui;
    private ShopHubGui shopHubGui;
    private TraderKeys traderKeys;
    private TraderCatalog traders;
    private TraderSpawnService traderSpawn;
    private TraderRestockService traderRestock;
    private BetterModelHook betterModel;
    private TraderDeliveryService traderDelivery;
    private TraderSellService traderSell;
    private TraderHaggleStore haggleStore;
    private TraderAiClient aiClient;
    private TraderHaggleService haggleService;
    private ShopCompanionBridge shopBridge;
    private DailyChallengeProgressService dailyProgress;
    private TraderLocationStore locationStore;
    private Runnable mapEventCleanup;
    private PrincipalHandle principalHandle;
    private EquipmentOrderStore equipmentOrderStore;
    private TraderAuthorityStore traderAuthorityStore;
    private TraderEquipmentRegistry equipmentRegistry;
    private EquipmentOrderCoordinator equipmentCoordinator;
    private TraderUnlockVerifier traderUnlockVerifier;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        initEquipmentFoundation();
        traderKeys = new TraderKeys(this);
        TraderHaggleRules.HaggleConfig haggleConfig =
                TraderHaggleRules.HaggleConfig.fromConfig(getConfig());
        traders = new TraderCatalog(this, new VillagerPricing(this), traderKeys);
        traders.setHaggleConfig(haggleConfig);
        traders.reload();
        haggleStore =
                new TraderHaggleStore(
                        getDataFolder().toPath().resolve("haggle-state.yml"), getLogger());
        aiClient = new TraderAiClient(haggleConfig, getDataFolder().toPath(), getLogger());
        haggleService = new TraderHaggleService(this, haggleStore, aiClient, haggleConfig);
        traders.setHaggleService(haggleService);
        tradeGui = new VillagerTradeGui(this);
        shopHubGui = new ShopHubGui(this);
        purchaseService = new VillagerPurchaseService(this);
        betterModel = new BetterModelHook(this);
        locationStore =
                new TraderLocationStore(
                        getDataFolder().toPath().resolve("trader-locations.yml"), getLogger());
        locationStore.load();
        traderSpawn = new TraderSpawnService(traders, traderKeys, betterModel, locationStore);
        traderSpawn.setAuthorityStore(traderAuthorityStore);
        traderRestock = new TraderRestockService(this, traderKeys, traderSpawn, traders);
        traderDelivery = new TraderDeliveryService(this, traders);
        traderSell = new TraderSellService(this, traders);
        traderSell.setOrderStore(equipmentOrderStore);
        traderSell.setPrincipalSupplier(() -> principalHandle);
        traderSell.setAuthorizationSupplier(() -> loadService(OperationAuthorizationService.class));
        traderSell.setSnapshotReaderSupplier(
                () -> loadService(dev.fugu.api.delivery.PlayerdataSnapshotReader.class));
        traderSell.setOperationServiceSupplier(() -> loadService(OperationService.class));
        shopBridge = new ShopCompanionBridge(this, haggleService);
        shopBridge.start();
        getServer()
                .getScheduler()
                .runTaskLater(
                        this,
                        () ->
                                betterModel.logModelKeys(
                                        traders.all().stream()
                                                .map(TraderDefinition::model)
                                                .toList()),
                        200L);
        getServer().getPluginManager().registerEvents(new VillagerInteractListener(this), this);
        getServer().getPluginManager().registerEvents(new VillagerTradeGuiListener(this), this);
        getServer().getPluginManager().registerEvents(new TraderProtectionListener(traderKeys), this);
        TraderLocationListener locationListener = new TraderLocationListener(traderKeys, locationStore);
        locationListener.setAuthorityStore(traderAuthorityStore);
        getServer().getPluginManager().registerEvents(locationListener, this);
        getServer().getPluginManager().registerEvents(traderRestock, this);
        getServer().getPluginManager().registerEvents(shopBridge, this);
        traderSpawn.reapplyAll();
        mapEventCleanup = registerMapEventProvider();
        traderRestock.start();
        if (getCommand("fuguvillager") != null) {
            var cmd = new FuguVillagerCommand(this);
            getCommand("fuguvillager").setExecutor(cmd);
            getCommand("fuguvillager").setTabCompleter(cmd);
        }
        if (getCommand("shop") != null) {
            var shopCmd = new ShopCommand(this);
            getCommand("shop").setExecutor(shopCmd);
            getCommand("shop").setTabCompleter(shopCmd);
        }
        scheduleEquipmentRecovery();
        getLogger()
                .info(
                        "FuguVillagerBridge enabled (Oracle-priced SINK buys + barter + "
                                + traders.all().size()
                                + " fixed traders + /shop hub)");
    }

    /**
     * B-238 equipment foundation (design §3.1/§4): Core principal registration, the durable
     * order ledger, the provider registry, and the {@link TraderEquipmentService} facade. Any
     * failure here leaves the coordinator {@code null}, which fails equipment purchases closed
     * (legacy non-equipment trade keeps working).
     */
    private void initEquipmentFoundation() {
        OperationAuthorizationService authorization = loadService(OperationAuthorizationService.class);
        if (authorization != null) {
            try {
                principalHandle = authorization.registerPrincipal(this);
            } catch (RuntimeException ex) {
                getLogger()
                        .warning(
                                "FuguVillagerBridge principal registration failed; equipment purchases fail closed: "
                                        + ex.getMessage());
                principalHandle = null;
            }
        }
        try {
            equipmentOrderStore =
                    new EquipmentOrderStore(
                            getDataFolder().toPath().resolve("equipment-orders.db"));
        } catch (RuntimeException ex) {
            getLogger()
                    .severe(
                            "equipment-orders.db unavailable; equipment purchases disabled: "
                                    + ex.getMessage());
            equipmentOrderStore = null;
            return;
        }
        equipmentRegistry = new TraderEquipmentRegistry();
        traderAuthorityStore =
                new TraderAuthorityStore(
                        equipmentOrderStore,
                        () -> loadService(OperationAuthorizationService.class),
                        () -> principalHandle,
                        getLogger());
        traderUnlockVerifier =
                new TraderUnlockVerifier(
                        equipmentOrderStore,
                        traderAuthorityStore,
                        () -> loadService(TraderStateService.class),
                        getLogger());
        equipmentCoordinator =
                new EquipmentOrderCoordinator(
                        equipmentOrderStore,
                        equipmentRegistry,
                        getConfig().getString("currency-id", "fugu_coin"),
                        () -> principalHandle,
                        () -> loadService(TraderStateService.class),
                        () -> loadService(OperationAuthorizationService.class),
                        () -> loadService(OperationService.class),
                        () -> loadService(MailboxItemPayloadVerifier.class),
                        () -> loadService(TrainingDummyLedgerService.class),
                        inventoryDummyScanner(),
                        inventorySpaceChecker(),
                        () -> activeControlContext().orElse(null),
                        allowAbsentTraderServiceCompat(),
                        getLogger());
        getServer()
                .getServicesManager()
                .register(
                        TraderEquipmentService.class,
                        equipmentCoordinator,
                        this,
                        ServicePriority.Normal);
        getServer().getPluginManager().registerEvents(equipmentRegistry, this);
        equipmentRegistry.refreshFromServicesManager(getServer().getServicesManager());
    }

    private void scheduleEquipmentRecovery() {
        getServer()
                .getScheduler()
                .runTaskAsynchronously(
                        this,
                        () -> {
                            try {
                                if (traderAuthorityStore != null) {
                                    traderAuthorityStore.syncAllToCore();
                                }
                            } catch (RuntimeException ex) {
                                getLogger().warning("NPC authority startup sync failed: " + ex.getMessage());
                            }
                            try {
                                if (traderUnlockVerifier != null) {
                                    traderUnlockVerifier.recoverPendingAsync().join();
                                }
                            } catch (RuntimeException ex) {
                                getLogger().warning("NPC encounter recovery failed: " + ex.getMessage());
                            }
                            try {
                                if (equipmentCoordinator != null) {
                                    equipmentCoordinator.recoverPendingOnStartupAsync().join();
                                }
                            } catch (RuntimeException ex) {
                                getLogger()
                                        .warning("equipment order recovery failed: " + ex.getMessage());
                            }
                            try {
                                if (traderSell != null) {
                                    traderSell.recoverPendingOnStartupAsync().join();
                                }
                            } catch (RuntimeException ex) {
                                getLogger().warning("trader sell recovery failed: " + ex.getMessage());
                            }
                        });
    }

    private EquipmentOrderCoordinator.DummyOriginInventoryScanner inventoryDummyScanner() {
        return playerId ->
                callOnMainThread(
                        () -> {
                            Player player = getServer().getPlayer(playerId);
                            return player == null
                                    ? null
                                    : EquipmentOrderCoordinator.scanPlayerInventoryDummyOrigins(player);
                        });
    }

    private EquipmentOrderCoordinator.InventorySpaceChecker inventorySpaceChecker() {
        return playerId -> {
            Boolean hasSpace =
                    callOnMainThread(
                            () -> {
                                Player player = getServer().getPlayer(playerId);
                                return player != null
                                        && EquipmentOrderCoordinator.playerHasInventorySpace(player);
                            });
            return Boolean.TRUE.equals(hasSpace);
        };
    }

    private <T> T callOnMainThread(Supplier<T> supplier) {
        if (getServer().isPrimaryThread()) {
            return supplier.get();
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        getServer()
                .getScheduler()
                .runTask(
                        this,
                        () -> {
                            try {
                                future.complete(supplier.get());
                            } catch (RuntimeException ex) {
                                future.completeExceptionally(ex);
                            }
                        });
        try {
            return future.get(10, TimeUnit.SECONDS);
        } catch (Exception ex) {
            return null;
        }
    }

    /** Fail-closed test compat (design §1-2): config {@code false} by default + JVM flag required. */
    public boolean allowAbsentTraderServiceCompat() {
        return getConfig().getBoolean("trader-unlock-gate.allow-when-service-absent", false)
                && Boolean.parseBoolean(
                        System.getProperty("fugu.test.allowAbsentTraderService", "false"));
    }

    /** Core-owned connection epoch for an online player (single source; empty when unknown). */
    public OptionalLong currentConnectionEpoch(UUID playerId) {
        OperationAuthorizationService authorization = loadService(OperationAuthorizationService.class);
        if (authorization == null || playerId == null) {
            return OptionalLong.empty();
        }
        try {
            OptionalLong epoch = authorization.currentConnectionEpoch(playerId);
            return epoch == null ? OptionalLong.empty() : epoch;
        } catch (RuntimeException ex) {
            return OptionalLong.empty();
        }
    }

    /** Adopted ACTIVE control context, when the Core control plane reports one. */
    public Optional<ControlContext> activeControlContext() {
        RegisteredServiceProvider<ControlPlaneService> rsp =
                getServer().getServicesManager().getRegistration(ControlPlaneService.class);
        if (rsp == null) {
            return Optional.empty();
        }
        ControlPlaneService.StatusResult status = rsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return status.adoptedContext();
    }

    private <T> T loadService(Class<T> type) {
        try {
            return getServer().getServicesManager().load(type);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    @Override
    public void onDisable() {
        // The PrincipalHandle is revoked by Core on PluginDisableEvent; drop our reference so no
        // further token/NPC-sync call can be attempted with a stale handle.
        principalHandle = null;
        if (equipmentCoordinator != null) {
            try {
                equipmentCoordinator.close();
            } catch (RuntimeException ignored) {
            }
            equipmentCoordinator = null;
        }
        if (traderUnlockVerifier != null) {
            try {
                traderUnlockVerifier.close();
            } catch (RuntimeException ignored) {
            }
            traderUnlockVerifier = null;
        }
        if (equipmentOrderStore != null) {
            try {
                equipmentOrderStore.close();
            } catch (RuntimeException ignored) {
            }
            equipmentOrderStore = null;
        }
        if (mapEventCleanup != null) {
            try {
                mapEventCleanup.run();
            } catch (LinkageError | RuntimeException ignored) {
            }
            mapEventCleanup = null;
        }
        if (locationStore != null) {
            locationStore.flush();
        }
        if (shopBridge != null) {
            shopBridge.stop();
        }
        if (aiClient != null) {
            aiClient.close();
        }
        if (traderRestock != null) {
            traderRestock.stop();
        }
    }

    private Runnable registerMapEventProvider() {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isMapEventApiPresent()) {
            getLogger()
                    .info("FuguCore MapEventProvider not available; skipping trader map events");
            return null;
        }
        try {
            return TraderMapEventBridge.register(this, locationStore, traders);
        } catch (LinkageError ex) {
            getLogger()
                    .info(
                            "FuguCore MapEventProvider linkage unavailable; skipping trader map events");
            return null;
        }
    }

    private static boolean isMapEventApiPresent() {
        try {
            Class.forName(
                    "dev.fugu.api.map.MapEventProvider",
                    false,
                    FuguVillagerBridgePlugin.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    public VillagerPurchaseService purchaseService() {
        return purchaseService;
    }

    public VillagerTradeGui tradeGui() {
        return tradeGui;
    }

    public ShopHubGui shopHubGui() {
        return shopHubGui;
    }

    public TraderCatalog traders() {
        return traders;
    }

    public TraderSpawnService traderSpawn() {
        return traderSpawn;
    }

    public TraderRestockService traderRestock() {
        return traderRestock;
    }

    public TraderKeys traderKeys() {
        return traderKeys;
    }

    public BetterModelHook betterModel() {
        return betterModel;
    }

    public TraderDeliveryService traderDelivery() {
        return traderDelivery;
    }

    public TraderSellService traderSell() {
        return traderSell;
    }

    public TraderHaggleService haggleService() {
        return haggleService;
    }

    public ShopCompanionBridge shopBridge() {
        return shopBridge;
    }

    public TraderLocationStore locationStore() {
        return locationStore;
    }

    public PrincipalHandle principalHandle() {
        return principalHandle;
    }

    public EquipmentOrderStore equipmentOrderStore() {
        return equipmentOrderStore;
    }

    public TraderAuthorityStore traderAuthorityStore() {
        return traderAuthorityStore;
    }

    public TraderEquipmentRegistry equipmentRegistry() {
        return equipmentRegistry;
    }

    public EquipmentOrderCoordinator equipmentCoordinator() {
        return equipmentCoordinator;
    }

    public TraderUnlockVerifier traderUnlockVerifier() {
        return traderUnlockVerifier;
    }

    public DailyChallengeProgressService dailyProgress() {
        if (dailyProgress == null) {
            dailyProgress = Bukkit.getServicesManager().load(DailyChallengeProgressService.class);
        }
        return dailyProgress;
    }
}
