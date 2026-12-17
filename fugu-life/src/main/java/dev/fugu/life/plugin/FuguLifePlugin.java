package dev.fugu.life.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.logging.Level;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.ledger.LifeClock;

/**
 * FuguLife Wave 3 plugin entry point (B-245c Lane 4b): registers the
 * {@code /life} / {@code /life1} / {@code /life2} commands, the
 * {@code fugu:life_c2s} incoming channel with the three outgoing channels
 * ({@code fugu:life_s2c} / {@code fugu:life_hud_s2c} /
 * {@code fugu:life_vfx_s2c}), and join/world/quit events. Business time comes
 * from the live {@link LifeClock} system clock, and all DB work runs on the
 * bounded {@link BukkitLifePluginRuntime} executor shared by the bridge and
 * the command executor — the main thread only captures sessions and delivers
 * results. Real economy, tax, protection, crafting/repair effects and
 * external-plugin skill linkage are intentionally absent in Wave 3: the UI
 * service keeps every feature flag at {@code 0x00000000} and refused actions
 * stay refused, so enabling this plugin never moves money or applies a world
 * effect. {@code onEnable} is guarded against double invocation and
 * {@code onDisable} is idempotent (channels unregistered, executor shut
 * down, service closed exactly once).
 */
public final class FuguLifePlugin extends JavaPlugin {

    private LifeCompanionUiService service;
    private LifeCompanionBridge bridge;
    private LifeCommandExecutor commandExecutor;
    private LifePluginRuntime runtime;

    @Override
    public void onEnable() {
        if (service != null || bridge != null || runtime != null) {
            getLogger().warning("FuguLife は既に有効化されています（二重 onEnable を無視します）");
            return;
        }
        saveDefaultConfig();
        LifePluginSettings settings = LifePluginSettings.of(
                getConfig().getString("database-file", LifePluginSettings.DEFAULT_DATABASE_FILE),
                getConfig().getBoolean("verification-fixture",
                        LifePluginSettings.DEFAULT_VERIFICATION_FIXTURE));
        try {
            Files.createDirectories(getDataFolder().toPath());
        } catch (IOException ex) {
            getLogger().log(Level.SEVERE, "FuguLife のデータフォルダを作成できませんでした", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        Path dbPath = settings.resolveDatabaseFile(getDataFolder().toPath());
        try {
            service = new LifeCompanionUiService(dbPath,
                    LifeClock.system(),
                    settings.verificationFixture());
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
        getLogger().info("FuguLife Wave 3 Companion UI/HUD を有効化しました"
                + "（実効果 OFF・featureFlagsMask=0x00000000）");
    }

    @Override
    public void onDisable() {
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
}
