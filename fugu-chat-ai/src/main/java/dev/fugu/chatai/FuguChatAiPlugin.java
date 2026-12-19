package dev.fugu.chatai;

import dev.fugu.chatai.consent.ConsentPolicy;
import dev.fugu.chatai.consent.ConsentService;
import dev.fugu.chatai.data.PlayerDataCollector;
import dev.fugu.chatai.knowledge.KnowledgeBase;
import dev.fugu.chatai.prompt.ChatPromptBuilder;
import dev.fugu.chatai.store.ChatAiDatabase;
import java.io.File;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-270 entry point. Startup, command handling and basic chat must not link Core API types:
 * those are confined to optional adapters (for example {@code core/ActionBarLease}, owned by
 * another lane). A missing/old Core, a failed database initialization, or a failed service
 * wiring therefore degrades to fail-closed chat/docs behavior instead of breaking the server.
 *
 * <p>Action-bar output stays disabled (chat-only) until the separate owner-use approval and
 * B-270-specific equivalent evidence exist (Dot P1); this plugin wires the default
 * {@link ProgressNotifier}, which never attempts a lease.
 */
public class FuguChatAiPlugin extends JavaPlugin {

    private ChatAiService service;
    private ChatAiDatabase database;
    private ChatAiCommand commandExecutor;
    private ChatAiConfig loadedConfig;
    private ExecutorService workerExecutor;

    @Override
    public void onEnable() {
        try {
            saveDefaultConfig();
            ChatAiConfig config = loadConfigOrDisabled();
            this.loadedConfig = config;

            File dataFolder = getDataFolder();
            try {
                if (!dataFolder.exists()) {
                    // Best-effort only; SQLite creation below reports real IO failures.
                    dataFolder.mkdirs();
                }
            } catch (RuntimeException ignored) {
                // Database initialization below surfaces the actual failure fail-closed.
            }
            Path databasePath = dataFolder.toPath().resolve("chat-ai.db");
            ChatAiDatabase db = new ChatAiDatabase(databasePath, getLogger());
            this.database = db;
            try {
                db.initialize();
            } catch (RuntimeException | LinkageError ex) {
                // Fail-closed: the service is still created so /ai docs and consent revoke
                // remain reachable, but durable questions cannot succeed without a database.
                getLogger().log(Level.WARNING, "チャットAIデータベースを初期化できませんでした。", ex);
            }

            KnowledgeBase knowledgeBase = new KnowledgeBase(config.knowledge());
            try {
                knowledgeBase.reload(this::getResource);
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "チャットAI知識ベースを読み込めませんでした。", ex);
            }

            ConsentPolicy consentPolicy = new ConsentPolicy(config);
            ConsentService consentService =
                    new ConsentService(
                            config,
                            consentPolicy,
                            db,
                            dataFolder.toPath().resolve("consent-tombstones.dat"));
            ChatAiClient client = null;
            try {
                client = new ChatAiClient(config);
            } catch (RuntimeException | LinkageError ex) {
                getLogger().log(Level.WARNING, "チャットAIクライアントを初期化できませんでした。", ex);
            }
            ChatRateLimiter rateLimiter = new ChatRateLimiter(config);
            Path pluginsDir = pluginsDirectory();
            PlayerDataCollector collector = null;
            try {
                collector = new PlayerDataCollector(pluginsDir);
            } catch (Throwable ex) {
                // The collector links an optional Core adapter (L3); its absence must degrade
                // collection to unavailable sections, never to a dead plugin/chat/docs.
                getLogger().log(Level.WARNING, "プレイヤーデータ収集を初期化できませんでした。", ex);
            }
            ChatPromptBuilder promptBuilder = new ChatPromptBuilder(config);
            ProgressNotifier progressNotifier = new ProgressNotifier();
            AnswerFormatter answerFormatter = new AnswerFormatter(config.answer());

            ChatAiService.Hooks hooks = new ChatAiService.Hooks();
            ExecutorService workers = newWorkerExecutor(config);
            this.workerExecutor = workers;
            hooks.asyncExecutor = workers;
            hooks.mainDispatcher =
                    task -> {
                        try {
                            if (getServer().isPrimaryThread()) {
                                task.run();
                            } else {
                                getServer().getScheduler().runTask(this, task);
                            }
                        } catch (RuntimeException dispatchError) {
                            task.run();
                        }
                    };
            hooks.bundledResourceOpener = this::getResource;

            ChatAiService createdService =
                    new ChatAiService(
                            config,
                            client,
                            rateLimiter,
                            db,
                            knowledgeBase,
                            collector,
                            promptBuilder,
                            consentService,
                            progressNotifier,
                            answerFormatter,
                            hooks);
            this.service = createdService;

            ChatAiCommand command = new ChatAiCommand(createdService);
            command.setReloadAction(this::reloadPluginConfig);
            this.commandExecutor = command;
            registerAiCommand(command);

            getServer().getPluginManager().registerEvents(new LoginListener(), this);
            for (Player online : getServer().getOnlinePlayers()) {
                createdService.onPlayerJoin(online);
            }
            createdService.start();
            getLogger().info("FuguChatAi を有効化しました（AI送信: " + (config.enabled() ? "有効" : "無効") + "）。");
        } catch (Throwable fatal) {
            // Never let wiring failures break server startup: install a graceful command shell
            // when possible so /ai explains unavailability instead of vanishing.
            getLogger().log(Level.SEVERE, "FuguChatAi の初期化に失敗しました。", fatal);
            if (commandExecutor == null) {
                try {
                    ChatAiCommand fallback = new ChatAiCommand(null);
                    this.commandExecutor = fallback;
                    registerAiCommand(fallback);
                } catch (RuntimeException ignored) {
                    // Nothing safe left to register; plugin.yml command may stay unhandled.
                }
            }
        }
    }

    @Override
    public void onDisable() {
        try {
            if (service != null) {
                service.stop();
            }
        } catch (RuntimeException ex) {
            getLogger().log(Level.WARNING, "チャットAIサービスの停止に失敗しました。", ex);
        }
        try {
            if (database != null) {
                database.close();
            }
        } catch (RuntimeException ex) {
            getLogger().log(Level.WARNING, "チャットAIデータベースの終了に失敗しました。", ex);
        }
        if (workerExecutor != null) {
            workerExecutor.shutdownNow();
            workerExecutor = null;
        }
        service = null;
        database = null;
        commandExecutor = null;
        loadedConfig = null;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        CommandExecutor executor = commandExecutor;
        if (executor != null) {
            return executor.onCommand(sender, command, label, args);
        }
        return false;
    }

    private void reloadPluginConfig() {
        reloadConfig();
        ChatAiConfig fresh = ChatAiConfig.from(getConfig());
        this.loadedConfig = fresh;
        ChatAiService currentService = service;
        if (currentService != null) {
            currentService.reload(fresh);
        }
    }

    private ChatAiConfig loadConfigOrDisabled() {
        try {
            ChatAiConfig loaded = ChatAiConfig.from(getConfig());
            return loaded == null ? disabledCopy(ChatAiConfig.defaults()) : loaded;
        } catch (RuntimeException | LinkageError ex) {
            getLogger().log(Level.WARNING, "チャットAI設定を読み込めなかったため停止状態で起動します。", ex);
            return disabledCopy(ChatAiConfig.defaults());
        }
    }

    private static ChatAiConfig disabledCopy(ChatAiConfig base) {
        ChatAiConfig source = base == null ? ChatAiConfig.defaults() : base;
        return new ChatAiConfig(
                false,
                source.provider(),
                source.local(),
                source.sarashina(),
                source.request(),
                source.limits(),
                source.answer(),
                source.history(),
                source.persona(),
                source.knowledge(),
                source.consent(),
                source.budget());
    }

    private Path pluginsDirectory() {
        try {
            File dataFolder = getDataFolder();
            File parent = dataFolder.getParentFile();
            return parent == null ? dataFolder.toPath() : parent.toPath();
        } catch (RuntimeException ex) {
            return Path.of("plugins");
        }
    }

    private void registerAiCommand(CommandExecutor executor) {
        PluginCommand ai = getCommand("ai");
        if (ai == null) {
            getLogger().warning("コマンド ai が plugin.yml に見つかりません。");
            return;
        }
        ai.setExecutor(executor);
        if (executor instanceof org.bukkit.command.TabCompleter completer) {
            ai.setTabCompleter(completer);
        }
    }

    private static ExecutorService newWorkerExecutor(ChatAiConfig config) {
        int poolSize = 2;
        try {
            if (config != null && config.request() != null) {
                poolSize = Math.max(1, Math.min(8, config.request().maxConcurrent()));
            }
        } catch (RuntimeException ignored) {
            poolSize = 2;
        }
        AtomicInteger sequence = new AtomicInteger(0);
        ThreadFactory factory =
                runnable -> {
                    Thread thread = new Thread(runnable, "fugu-chatai-worker-" + sequence.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                };
        return Executors.newFixedThreadPool(poolSize, factory);
    }

    /** Package-private diagnostics for wiring tests/inspection (no secrets involved). */
    ChatAiService service() {
        return service;
    }

    ChatAiDatabase database() {
        return database;
    }

    ChatAiConfig loadedConfig() {
        return loadedConfig;
    }

    private final class LoginListener implements Listener {
        @EventHandler
        public void onPlayerJoin(PlayerJoinEvent event) {
            ChatAiService currentService = service;
            if (currentService != null && event != null) {
                currentService.onPlayerJoin(event.getPlayer());
            }
        }

        @EventHandler
        public void onPlayerQuit(PlayerQuitEvent event) {
            ChatAiService currentService = service;
            if (currentService != null && event != null) {
                Player player = event.getPlayer();
                UUID playerId = player == null ? null : player.getUniqueId();
                if (playerId != null) {
                    currentService.invalidatePlayer(playerId);
                    currentService.onPlayerQuit(playerId);
                }
            }
        }
    }
}
