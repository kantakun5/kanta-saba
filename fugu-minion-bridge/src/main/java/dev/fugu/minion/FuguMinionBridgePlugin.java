package dev.fugu.minion;

import dev.fugu.api.delivery.WorldChunkSaveVerifier;
import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.operation.PrincipalHandle;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguMinionBridgePlugin extends JavaPlugin {
    private OwnerBook book = new OwnerBook();
    private Path bookFile;
    private MinionBatchRunner runner;
    private int taskId = -1;
    private int intervalMinutes = 10;
    private long capCoins;
    private Runnable hubPanelCleanup;
    // B-238 Core wiring: obtained from ServicesManager in onEnable. The principal handle is
    // revoked by FuguCore on PluginDisableEvent; onDisable also drops our reference so no new
    // token can be issued from this plugin on the way down.
    private PrincipalHandle principal;
    private OperationAuthorizationService authorizationService;
    private OperationService operationService;
    private WorldChunkSaveVerifier chunkSaveVerifier;
    private ItemTradeLogService tradeLogService;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        intervalMinutes = MinionSchedule.minutes(getConfig().getInt("interval-minutes", 10));
        capCoins = getConfig().getLong("daily-cap-coins", 0L);
        if (capCoins < 0L) {
            capCoins = 0L;
        }
        String currency = getConfig().getString("currency-id", "fugu_coin");
        if (currency == null || currency.isBlank()) {
            currency = "fugu_coin";
        }
        bookFile = getDataFolder().toPath().resolve("owners.txt");
        book = OwnerBook.load(bookFile);
        SellJournal journal = new SellJournal(getDataFolder().toPath().resolve("pending"), getLogger());
        authorizationService = loadCoreService(OperationAuthorizationService.class);
        if (authorizationService != null) {
            try {
                // Direct call site: Core verifies the StackWalker caller class loader against
                // this plugin instance (design §3.1) and issues the opaque principal handle.
                principal = authorizationService.registerPrincipal(this);
            } catch (RuntimeException | LinkageError ex) {
                principal = null;
                getLogger().warning("FuguCore principal registration refused: " + ex.getMessage());
            }
        }
        operationService = loadCoreService(OperationService.class);
        chunkSaveVerifier = loadCoreService(WorldChunkSaveVerifier.class);
        tradeLogService = loadCoreService(ItemTradeLogService.class);
        MinionTradeLog tradeLogWriter = new MinionTradeLog(this, tradeLogService);
        if (getCommand("minionsell") != null) {
            MinionSellCommand command = new MinionSellCommand(this);
            getCommand("minionsell").setExecutor(command);
            getCommand("minionsell").setTabCompleter(command);
        }
        if (getServer().getPluginManager().getPlugin("AxMinions") != null) {
            runner =
                    new MinionBatchRunner(
                            this,
                            book,
                            bookFile,
                            journal,
                            intervalMinutes,
                            capCoins,
                            currency,
                            this::principal,
                            authorizationService,
                            operationService,
                            chunkSaveVerifier,
                            tradeLogWriter);
            getServer().getScheduler().runTaskLater(this, runner::recover, 20L);
            long ticks = MinionSchedule.intervalTicks(intervalMinutes);
            taskId =
                    getServer()
                            .getScheduler()
                            .runTaskTimer(this, runner::runScheduled, ticks, ticks)
                            .getTaskId();
        } else {
            getLogger().warning("AxMinions is absent; minion autosell will not run");
        }
        hubPanelCleanup = registerHubPanel();
        getLogger()
                .info(
                        "FuguMinionBridge enabled intervalMinutes="
                                + intervalMinutes
                                + " capCoins="
                                + capCoins);
    }

    @Override
    public void onDisable() {
        // Drop the principal reference first so no abort token can be issued while shutting
        // down; FuguCore revokes the handle itself on PluginDisableEvent.
        principal = null;
        authorizationService = null;
        operationService = null;
        chunkSaveVerifier = null;
        tradeLogService = null;
        if (hubPanelCleanup != null) {
            try {
                hubPanelCleanup.run();
            } catch (LinkageError ignored) {
                // FuguCore hub panel API unavailable.
            }
            hubPanelCleanup = null;
        }
        if (taskId >= 0) {
            getServer().getScheduler().cancelTask(taskId);
            taskId = -1;
        }
        if (bookFile != null && !book.save(bookFile)) {
            getLogger().warning("minion owner book not saved");
        }
    }

    String toggle(UUID playerId, Boolean force) {
        boolean next = force != null ? force : !book.enabled(playerId);
        boolean previous = book.enabled(playerId);
        book.setEnabled(playerId, next);
        if (!book.save(bookFile)) {
            book.setEnabled(playerId, previous);
            return MinionTexts.saveFailed();
        }
        return MinionTexts.toggled(next);
    }

    String status(UUID playerId) {
        boolean on = book.enabled(playerId);
        MinionPriceMath.ShopRates rates = ShopRatesReader.rates(this);
        if (rates == null) {
            return MinionTexts.statusBare(on);
        }
        try {
            long spent = book.spent(playerId, MinionDay.dayKey(Instant.now()));
            String spentText = MinionPriceMath.formatMinor(spent, rates.scale());
            if (capCoins <= 0L) {
                return MinionTexts.statusOpen(on, spentText);
            }
            long cap = MinionPriceMath.capMinor(capCoins, rates.scale());
            return MinionTexts.status(on, spentText, MinionPriceMath.formatMinor(cap, rates.scale()));
        } catch (ArithmeticException ex) {
            return MinionTexts.statusBare(on);
        }
    }

    String runNow() {
        if (runner == null) {
            return MinionTexts.noMinions();
        }
        return runner.runNow();
    }

    OwnerBook book() {
        return book;
    }

    PrincipalHandle principal() {
        return principal;
    }

    OperationAuthorizationService authorizationService() {
        return authorizationService;
    }

    OperationService operationService() {
        return operationService;
    }

    WorldChunkSaveVerifier chunkSaveVerifier() {
        return chunkSaveVerifier;
    }

    ItemTradeLogService tradeLogService() {
        return tradeLogService;
    }

    private <T> T loadCoreService(Class<T> type) {
        try {
            return getServer().getServicesManager().load(type);
        } catch (RuntimeException | LinkageError ex) {
            getLogger().warning("FuguCore service unavailable: " + type.getSimpleName());
            return null;
        }
    }

    long capCoins() {
        return capCoins;
    }

    int intervalMinutes() {
        return intervalMinutes;
    }

    private Runnable registerHubPanel() {
        if (getServer().getPluginManager().getPlugin("FuguCore") == null
                || !isHubPanelApiPresent()) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider not available; skipping minionsell companion panel");
            return null;
        }
        try {
            return MinionHubPanelBridge.register(this);
        } catch (LinkageError ex) {
            getLogger()
                    .info(
                            "FuguCore HubPanelProvider linkage unavailable; skipping minionsell companion panel");
            return null;
        }
    }

    private static boolean isHubPanelApiPresent() {
        ClassLoader loader = FuguMinionBridgePlugin.class.getClassLoader();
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
