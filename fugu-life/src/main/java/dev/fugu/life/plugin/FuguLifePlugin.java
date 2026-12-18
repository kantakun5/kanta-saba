package dev.fugu.life.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.payout.LifePayoutDispatcher;

/**
 * FuguLife plugin entry point (Wave 3 UI/HUD base + B-245b Slice 1
 * wiring): registers the {@code /life} / {@code /life1} / {@code /life2}
 * commands, the {@code fugu:life_c2s} incoming channel with the three
 * outgoing channels ({@code fugu:life_s2c} / {@code fugu:life_hud_s2c} /
 * {@code fugu:life_vfx_s2c}), join/world/quit events, the Slice 1 mining
 * listener, and the periodic payout retry. Business time comes from the
 * live {@link LifeClock} system clock, and all DB work runs on the bounded
 * {@link BukkitLifePluginRuntime} executor shared by the bridge, the
 * command executor and the mining listener — the main thread only captures
 * sessions/blocks and delivers results. Slice 1 connects only the miner
 * activity recording, quest claim, coin payout and life-rune XP return;
 * every other feature stays OFF ({@code featureFlagsMask=0x00000000}).
 * {@code onEnable} is guarded against double invocation and
 * {@code onDisable} is idempotent (retry task cancelled, dispatcher
 * reference dropped, channels unregistered, executor shut down, service
 * closed exactly once, preserving the existing shutdown order).
 */
public final class FuguLifePlugin extends JavaPlugin {

    private LifeCompanionUiService service;
    private LifeCompanionBridge bridge;
    private LifeCommandExecutor commandExecutor;
    private LifePluginRuntime runtime;
    private volatile LifePayoutDispatcher payoutDispatcher;
    private BukkitTask payoutRetryTask;

    @Override
    public void onEnable() {
        if (service != null || bridge != null || runtime != null || payoutDispatcher != null) {
            getLogger().warning("FuguLife は既に有効化されています（二重 onEnable を無視します）");
            return;
        }
        saveDefaultConfig();
        LifePluginSettings settings = LifePluginSettings.of(
                getConfig().getString("database-file", LifePluginSettings.DEFAULT_DATABASE_FILE),
                getConfig().getBoolean("verification-fixture",
                        LifePluginSettings.DEFAULT_VERIFICATION_FIXTURE),
                getConfig().getString("currency-id", LifePluginSettings.DEFAULT_CURRENCY_ID),
                getConfig().getLong("payout-retry-ticks",
                        LifePluginSettings.DEFAULT_PAYOUT_RETRY_TICKS));
        try {
            Files.createDirectories(getDataFolder().toPath());
        } catch (IOException ex) {
            getLogger().log(Level.SEVERE, "FuguLife のデータフォルダを作成できませんでした", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        Path dbPath = settings.resolveDatabaseFile(getDataFolder().toPath());
        LifeClock clock = LifeClock.system();
        try {
            service = new LifeCompanionUiService(dbPath,
                    clock,
                    settings.verificationFixture(),
                    new DynamicLifeRuneXpSpi(this),
                    this::triggerPayoutDispatch);
        } catch (SQLException ex) {
            getLogger().log(Level.SEVERE, "FuguLife の DB を開けませんでした。無効化します。", ex);
            service = null;
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        runtime = new BukkitLifePluginRuntime(this);
        bridge = new LifeCompanionBridge(this, service, runtime);
        commandExecutor = new LifeCommandExecutor(this, service, bridge, runtime);
        registerCommand("life");
        registerCommand("life1");
        registerCommand("life2");
        bridge.registerChannels();
        getServer().getPluginManager().registerEvents(bridge, this);
        BukkitLifeCurrencyGateway payoutGateway =
                new BukkitLifeCurrencyGateway(this, settings.currencyId());
        payoutDispatcher = new LifePayoutDispatcher(service.engine(), clock, payoutGateway,
                message -> getLogger().info(message));
        LifePlacedBlockStore placedBlocks = new LifePlacedBlockStore(this);
        getServer().getPluginManager().registerEvents(
                new LifeMiningListener(service, runtime, placedBlocks, getLogger()), this);
        payoutRetryTask = Bukkit.getScheduler().runTaskTimer(this, this::triggerPayoutDispatch,
                20L, settings.payoutRetryTicks());
        triggerPayoutDispatch();
        getLogger().info("FuguLife Wave 2 Slice 1 を有効化しました"
                + "（採掘師の活動記録・依頼受取・コイン支給・生活ルーンXP還元のみ接続、他は OFF）");
    }

    /**
     * Submits one payout dispatch to the DB executor when runtime and
     * dispatcher are live; saturation and failures are swallowed so neither
     * mining recording nor the retry timer can crash the server.
     */
    private void triggerPayoutDispatch() {
        LifePayoutDispatcher dispatcher = payoutDispatcher;
        LifePluginRuntime activeRuntime = runtime;
        if (dispatcher == null || activeRuntime == null || activeRuntime.isShutdown()) {
            return;
        }
        try {
            if (!activeRuntime.submitDbTask(dispatcher::dispatchPending)) {
                getLogger().log(Level.FINE, "life payout dispatch dropped (db queue saturated)");
            }
        } catch (RuntimeException ex) {
            getLogger().log(Level.FINE, "life payout dispatch submit skipped", ex);
        }
    }

    @Override
    public void onDisable() {
        if (payoutRetryTask != null) {
            try {
                payoutRetryTask.cancel();
            } catch (RuntimeException ex) {
                getLogger().log(Level.FINE, "life payout retry cancel skipped", ex);
            }
            payoutRetryTask = null;
        }
        payoutDispatcher = null;
        if (bridge != null) {
            try {
                bridge.unregisterChannels();
            } catch (RuntimeException ex) {
                getLogger().log(Level.FINE, "life channel unregister skipped", ex);
            }
            bridge = null;
        }
        if (runtime != null) {
            try {
                runtime.shutdown();
            } catch (RuntimeException ex) {
                getLogger().log(Level.FINE, "life db runtime shutdown skipped", ex);
            }
            runtime = null;
        }
        if (service != null) {
            try {
                service.close();
            } catch (RuntimeException ex) {
                getLogger().log(Level.FINE, "life ui service close skipped", ex);
            }
            service = null;
        }
        commandExecutor = null;
    }

    private void registerCommand(String name) {
        PluginCommand command = getCommand(name);
        if (command == null || commandExecutor == null) {
            getLogger().warning("FuguLife コマンドが plugin.yml にありません: /" + name);
            return;
        }
        command.setExecutor(commandExecutor);
    }

    /** Active UI service, or {@code null} before enable / after disable (tests). */
    LifeCompanionUiService uiService() {
        return service;
    }

    LifeCompanionBridge companionBridge() {
        return bridge;
    }

    LifeCommandExecutor commandExecutor() {
        return commandExecutor;
    }

    LifePluginRuntime runtime() {
        return runtime;
    }

    LifePayoutDispatcher payoutDispatcher() {
        return payoutDispatcher;
    }
}
