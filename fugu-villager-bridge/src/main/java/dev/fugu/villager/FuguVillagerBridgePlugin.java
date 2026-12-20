package dev.fugu.villager;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.entitlement.MailboxItemPayloadVerifier;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.api.plaza.PlazaTraderSeeder;
import dev.fugu.api.reward.DailyChallengeProgressService;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.api.trader.TrainingDummyLedgerService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.CoreLocalState;
import java.nio.file.Path;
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
    private VillagerPurchaseJournal purchaseJournal;
    private PlazaTraderSeederImpl plazaTraderSeeder;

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
        purchaseJournal = createPurchaseJournal();
        // The service restores non-terminal journal orders into its pending set at construction,
        // so unknown purchases after a restart keep blocking those players (no auto re-charge,
        // guessed refund, or auto-grant). A null journal fails every charge path closed.
        purchaseService = new VillagerPurchaseService(this, purchaseJournal);
        betterModel = new BetterModelHook(this);
        locationStore =
                new TraderLocationStore(
                        getDataFolder().toPath().resolve("trader-locations.yml"), getLogger());
        locationStore.load();
        traderSpawn = new TraderSpawnService(traders, traderKeys, betterModel, locationStore);
        traderSpawn.setAuthorityStore(traderAuthorityStore);
        plazaTraderSeeder =
                new PlazaTraderSeederImpl(this, traders, traderSpawn, traderAuthorityStore);
        Bukkit.getServicesManager()
                .register(PlazaTraderSeeder.class, plazaTraderSeeder, this, ServicePriority.Normal);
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
                        getLogger(),
                        () -> !getConfig().getBoolean("purchases-enabled", true));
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

    /**
     * Durable purchase journal ({@code purchase-orders.db}, WAL + synchronous=FULL). Normal
     * startup only ever opens an existing, fully validated journal ({@code openExisting}) and
     * never creates a DB — even when the DB, its generation marker, its init-consumption ledger,
     * and both WAL sidecars are all absent, because an operated folder whose files were all
     * deleted (or an empty/switched save destination) is indistinguishable from a genuine first
     * run. The sole initialization path is this plugin startup: {@code openExisting} failed
     * <em>and</em> all five files are provably absent <em>and</em> a valid bound one-time operator
     * approval file ({@code purchase-orders.init-approval}: regular file in the exact V2 format
     * of {@link VillagerPurchaseJournal#formatInitApproval(Path, String)}, bound to this DB's
     * canonical environment, the fixed init purpose, and a fresh nonce) is present, then {@code
     * initializeNew(dbPath, approvalPath)} runs its durable sequence (DB {@code PENDING} meta →
     * marker → independent consumption ledger → meta {@code CONSUMED} → re-validation → approval
     * deletion) and returns the consumed journal. An existing DB opens normally and never
     * consumes a leftover approval file; a half-initialised journal (PENDING meta, missing or
     * mismatched ledger, or a leftover approval bearing the consumed nonce) never opens. A
     * schema-v4 (or older) journal is a foreign generation for the v5 journal: it fails closed
     * here with no migration attempted (purchases stay refused until an operator reconciles
     * provisioned a v5 journal). Every
     * other state — no approval, invalid/symlink/foreign-environment approval, a marker or ledger
     * whose DB was deleted, a foreign/corrupt DB, an isolated WAL sidecar — returns {@code null}
     * without creating or repairing anything (originals, including any approval file, untouched):
     * the purchase service then fails every charge path closed before sending, while the rest of
     * the plugin stays up, pending operator-approved recovery / original-transaction
     * reconciliation.
     */
    private VillagerPurchaseJournal createPurchaseJournal() {
        Path dbPath = getDataFolder().toPath().resolve("purchase-orders.db");
        Path approvalPath = VillagerPurchaseJournal.initApprovalFileFor(dbPath);
        try {
            // Existing journal: normal openExisting success; any approval file stays untouched.
            return VillagerPurchaseJournal.openExisting(dbPath);
        } catch (RuntimeException openEx) {
            if (!VillagerPurchaseJournal.isUninitialized(dbPath)) {
                getLogger()
                        .severe(
                                "purchase-orders.db unavailable; purchases fail closed: "
                                        + openEx.getMessage());
                return null;
            }
            if (!VillagerPurchaseJournal.isValidInitApproval(dbPath, approvalPath)) {
                // All-absent without a valid operator approval: never create an empty journal.
                getLogger()
                        .severe(
                                "purchase-orders.db absent without a valid init approval;"
                                        + " purchases fail closed (no database created): "
                                        + openEx.getMessage());
                return null;
            }
            try {
                VillagerPurchaseJournal journal =
                        VillagerPurchaseJournal.initializeNew(dbPath, approvalPath);
                getLogger()
                        .info("purchase-orders.db initialized (operator-approved first run)");
                return journal;
            } catch (RuntimeException initEx) {
                getLogger()
                        .severe(
                                "purchase-orders.db initialization failed; purchases fail closed: "
                                        + initEx.getMessage());
                return null;
            }
        }
    }

    private void scheduleEquipmentRecovery() {
        // Capture the collaborators before the async lambda so onDisable nulling the fields
        // cannot race the recovery stages; each stage also re-checks isEnabled() first.
        TraderAuthorityStore authorityStore = traderAuthorityStore;
        TraderUnlockVerifier unlockVerifier = traderUnlockVerifier;
        EquipmentOrderCoordinator coordinator = equipmentCoordinator;
        TraderSellService sellService = traderSell;
        VillagerPurchaseService purchases = purchaseService;
        getServer()
                .getScheduler()
                .runTaskAsynchronously(
                        this,
                        () -> {
                            if (!isEnabled()) {
                                return;
                            }
                            try {
                                if (authorityStore != null) {
                                    authorityStore.syncAllToCore();
                                }
                            } catch (RuntimeException ex) {
                                getLogger().warning("NPC authority startup sync failed: " + ex.getMessage());
                            }
                            if (!isEnabled()) {
                                return;
                            }
                            try {
                                if (unlockVerifier != null) {
                                    unlockVerifier.recoverPendingAsync().join();
                                }
                            } catch (RuntimeException ex) {
                                getLogger().warning("NPC encounter recovery failed: " + ex.getMessage());
                            }
                            if (!isEnabled()) {
                                return;
                            }
                            try {
                                if (coordinator != null) {
                                    coordinator.recoverPendingOnStartupAsync().join();
                                }
                            } catch (RuntimeException ex) {
                                getLogger()
                                        .warning("equipment order recovery failed: " + ex.getMessage());
                            }
                            if (!isEnabled()) {
                                return;
                            }
                            try {
                                if (sellService != null) {
                                    sellService.recoverPendingOnStartupAsync().join();
                                }
                            } catch (RuntimeException ex) {
                                getLogger().warning("trader sell recovery failed: " + ex.getMessage());
                            }
                            if (!isEnabled()) {
                                return;
                            }
                            try {
                                if (purchases != null) {
                                    purchases.reconcilePendingOrdersAsync(null).get(30, TimeUnit.SECONDS);
                                }
                            } catch (Exception ex) {
                                if (ex instanceof InterruptedException) {
                                    Thread.currentThread().interrupt();
                                }
                                getLogger()
                                        .warning(
                                                "purchase order reconciliation failed: "
                                                        + ex.getMessage());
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
        if (plazaTraderSeeder != null) {
            try {
                getServer()
                        .getServicesManager()
                        .unregister(PlazaTraderSeeder.class, plazaTraderSeeder);
            } catch (RuntimeException | LinkageError ignored) {
            }
            plazaTraderSeeder = null;
        }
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
        if (purchaseJournal != null) {
            try {
                purchaseJournal.close();
            } catch (RuntimeException ignored) {
            }
            purchaseJournal = null;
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

    public VillagerPurchaseJournal purchaseJournal() {
        return purchaseJournal;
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

    public PlazaTraderSeeder plazaTraderSeeder() {
        return plazaTraderSeeder;
    }

    public DailyChallengeProgressService dailyProgress() {
        if (dailyProgress == null) {
            dailyProgress = Bukkit.getServicesManager().load(DailyChallengeProgressService.class);
        }
        return dailyProgress;
    }
}
