package dev.fugu.life.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.payout.LifePayoutDispatcher;

/**
 * FuguLife plugin entry point (Wave 3 UI/HUD base + B-245b Slice 2B
 * wiring): registers the {@code /life} / {@code /life1} / {@code /life2}
 * commands, the {@code fugu:life_c2s} incoming channel with the three
 * outgoing channels ({@code fugu:life_s2c} / {@code fugu:life_hud_s2c} /
 * {@code fugu:life_vfx_s2c}), join/world/quit events, the mining listener
 * with placed-block origin tracking, the furnace/brewing lot listeners,
 * startup payout recovery and the periodic payout retry. Business time
 * comes from the live {@link LifeClock} system clock, and all DB work runs
 * on the bounded {@link BukkitLifePluginRuntime} executor shared by the
 * bridge, the command executor and the mining listener — the main thread
 * only captures sessions/blocks and delivers results; life-rune XP grants
 * hop back to the main thread inside {@link DynamicLifeRuneXpSpi}. Slice 2B
 * additionally connects the smelting/brewing reward routes (furnace and
 * brewing lot listeners record real manual-claim activity through
 * {@link LifeCompanionUiService}) and pushes the refreshed state page/HUD
 * to the settled player as soon as a {@code LIFE_QUEST} payout commits
 * ({@code CLAIMED} immediate reflection, no {@code /life} reopen), on top
 * of the Slice 2A miner recording, quest claim, coin/treasury payout,
 * life-rune XP return and placed/furnace/brewing lot tracking; every other
 * feature stays OFF ({@code featureFlagsMask=0x00000000}).
 * {@code onEnable} is guarded against double invocation and
 * {@code onDisable} is idempotent (retry task cancelled, dispatcher
 * reference dropped, placed-block memory stopped, channels unregistered,
 * executor shut down, service closed exactly once, preserving the existing
 * shutdown order; the quest-settled notifier also null-checks the bridge
 * field so a late commit during shutdown cannot push).
 */
public final class FuguLifePlugin extends JavaPlugin {

    private LifeCompanionUiService service;
    private LifeCompanionBridge bridge;
    private LifeCommandExecutor commandExecutor;
    private LifePluginRuntime runtime;
    private volatile LifePayoutDispatcher payoutDispatcher;
    private LifePlacedBlockStore placedBlockStore;
    private BukkitTask payoutRetryTask;
    private final AtomicBoolean inFlightRecoveryDone = new AtomicBoolean(false);

    @Override
    public void onEnable() {
        if (service != null || bridge != null || runtime != null || payoutDispatcher != null
                || placedBlockStore != null) {
            getLogger().warning("FuguLife は既に有効化されています（二重 onEnable を無視します）");
            return;
        }
        inFlightRecoveryDone.set(false);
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
        LifePayoutDispatcher dispatcher = new LifePayoutDispatcher(service.engine(), clock,
                payoutGateway, message -> getLogger().info(message),
                playerId -> {
                    LifeCompanionBridge b = bridge;
                    if (b != null) {
                        b.pushStateToPlayer(playerId);
                    }
                });
        payoutDispatcher = dispatcher;
        LifePlacedBlockStore placedBlocks = new LifePlacedBlockStore(this);
        placedBlockStore = placedBlocks;
        getServer().getPluginManager().registerEvents(
                new LifePlacedBlockListener(this, placedBlocks), this);
        getServer().getPluginManager().registerEvents(
                new LifeMiningListener(service, runtime, placedBlocks, getLogger()), this);
        getServer().getPluginManager().registerEvents(
                new LifeFurnaceLotListener(this, service, runtime, getLogger()), this);
        getServer().getPluginManager().registerEvents(
                new LifeBrewingLotListener(this, service, runtime, getLogger()), this);
        payoutRetryTask = Bukkit.getScheduler().runTaskTimer(this, this::triggerPayoutDispatch,
                20L, settings.payoutRetryTicks());
        // Single initial dispatch: the DB task piggybacks the one-time startup
        // recovery (see triggerPayoutDispatch), so no separate recovery-only
        // submission exists and nothing is submitted twice here.
        triggerPayoutDispatch();
        getLogger().info("FuguLife Wave 2 Slice 2B を有効化しました（採掘師の採掘・精錬、錬金術師のバニラ醸造の報酬導線・依頼受取・コイン/国庫支給・生活ルーンXP還元・設置/炉/醸造ロット追跡・CLAIMED 即時反映、他は OFF）");
    }

    /**
     * Submits one payout dispatch to the DB executor when runtime and
     * dispatcher are live; saturation and failures are swallowed so neither
     * mining recording nor the retry timer can crash the server. The first
     * submitted task that actually runs also performs the one-time startup
     * recovery ({@code recoverInFlight}) before dispatching, guarded by
     * {@link #inFlightRecoveryDone}: because the flag flips only inside the
     * executed task, a submission dropped by a saturated queue or a failed
     * submit leaves it false and the next periodic retry still runs the
     * recovery exactly once instead of losing it until the next restart.
     */
    private void triggerPayoutDispatch() {
        LifePayoutDispatcher dispatcher = payoutDispatcher;
        LifePluginRuntime activeRuntime = runtime;
        if (dispatcher == null || activeRuntime == null || activeRuntime.isShutdown()) {
            return;
        }
        try {
            boolean accepted = activeRuntime.submitDbTask(() -> {
                if (inFlightRecoveryDone.compareAndSet(false, true)) {
                    int recovered = dispatcher.recoverInFlight();
                    if (recovered > 0) {
                        getLogger().info("FuguLife 支給復旧: IN_FLIGHT から UNKNOWN_PENDING へ戻した行=" + recovered);
                    }
                }
                dispatcher.dispatchPending();
            });
            if (!accepted) {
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
        if (placedBlockStore != null) {
            try {
                placedBlockStore.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.FINE, "life placed-block store stop skipped", ex);
            }
            placedBlockStore = null;
        }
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
