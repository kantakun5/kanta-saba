package dev.fugu.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.cover.CoverArtService;
import dev.fugu.jukebox.ingest.CatalogSearchService;
import dev.fugu.jukebox.ingest.YtDlpIngestService;
import dev.fugu.jukebox.net.JukeboxChannelHandler;
import dev.fugu.jukebox.service.PlaybackManager;
import dev.fugu.jukebox.store.LibraryStore;
import dev.fugu.jukebox.store.QuotaManager;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-243a Wave 1a: FuguJukeboxPlugin.onDisable emits the machine-readable egressProxy-closed
 * line (port captured before close; unavailable on the enable-abort path) and clears
 * ingestService / enableCompleted in its finally block.
 */
class FuguJukeboxPluginDisableLogTest {
    @Test
    void onDisableWithoutIngestLogsEnableAbortWithUnavailablePort(@TempDir Path tempDir) throws Exception {
        CapturingLogger capturing = new CapturingLogger();
        FuguJukeboxPlugin plugin = allocatePlugin(capturing.logger);
        // Freshly allocated instance: ingestService == null and enableCompleted == false,
        // exactly the enable-abort shape (e.g. egress bind failed during onEnable).
        assertNull(getField(plugin, "ingestService"));
        assertFalse(getBooleanField(plugin, "enableCompleted"));

        plugin.onDisable();

        assertTrue(
                capturing.messages.contains("egressProxy closed reason=enable_abort port=unavailable"),
                capturing.messages.toString());
        assertNull(getField(plugin, "ingestService"));
        assertFalse(plugin.isEnableCompleted());
    }

    @Test
    void onDisableAfterEnableLogsPluginDisableWithCapturedPort(@TempDir Path tempDir) throws Exception {
        CapturingLogger capturing = new CapturingLogger();
        FuguJukeboxPlugin plugin = allocatePlugin(capturing.logger);

        JukeboxConfig config = makeConfig(tempDir);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        QuotaManager quotaManager =
                new QuotaManager(config.maxJobBytes(), config.maxUserBytes(), config.maxTotalBytes());
        CoverArtService cover = new CoverArtService(store, null);
        YtDlpIngestService ingest =
                new YtDlpIngestService(
                        config, store, quotaManager, cover, tempDir.resolve("tmp"), null, null, null);
        int port = ingest.egressProxyPort();
        assertTrue(port > 0, "egress proxy must bind an ephemeral loopback port");

        setField(plugin, "ingestService", ingest);
        setField(plugin, "enableCompleted", true);

        plugin.onDisable();

        assertTrue(
                capturing.messages.contains(
                        "egressProxy closed reason=plugin_disable port=" + port),
                capturing.messages.toString());
        assertNull(getField(plugin, "ingestService"), "finally block must clear ingestService");
        assertFalse(plugin.isEnableCompleted(), "finally block must reset enableCompleted");
    }

    @Test
    void onDisableContinuesAfterPriorCleanupExceptionsAndLogsClosedOnce(@TempDir Path tempDir)
            throws Exception {
        CapturingLogger capturing = new CapturingLogger();
        FuguJukeboxPlugin plugin = allocatePlugin(capturing.logger);

        JukeboxConfig config = makeConfig(tempDir);
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        QuotaManager quotaManager =
                new QuotaManager(config.maxJobBytes(), config.maxUserBytes(), config.maxTotalBytes());
        CoverArtService cover = new CoverArtService(store, null);
        YtDlpIngestService ingest =
                new YtDlpIngestService(
                        config, store, quotaManager, cover, tempDir.resolve("tmp"), null, null, null);
        int port = ingest.egressProxyPort();
        assertTrue(port > 0);

        // Unsafe-allocated services have null internals, so shutdown()/unregister()/close()
        // throw NullPointerException: exactly the prior-cleanup failure shape.
        setField(plugin, "playbackManager", allocateInstance(PlaybackManager.class));
        setField(plugin, "channelHandler", allocateInstance(JukeboxChannelHandler.class));
        setField(plugin, "catalogSearchService", allocateInstance(CatalogSearchService.class));
        setField(plugin, "ingestService", ingest);
        setField(plugin, "enableCompleted", true);

        plugin.onDisable();

        String expected = "egressProxy closed reason=plugin_disable port=" + port;
        assertEquals(1, countOccurrences(capturing.messages, expected), capturing.messages.toString());
        assertNull(getField(plugin, "ingestService"));
        assertFalse(plugin.isEnableCompleted());
        assertNull(getField(plugin, "catalogSearchService"));
    }

    @Test
    void onDisableLogsCloseErrorWhenIngestCloseThrows(@TempDir Path tempDir) throws Exception {
        CapturingLogger capturing = new CapturingLogger();
        FuguJukeboxPlugin plugin = allocatePlugin(capturing.logger);

        // Unsafe-allocated ingest: egressProxy is null (port=unavailable) and close() throws.
        setField(plugin, "ingestService", allocateInstance(YtDlpIngestService.class));
        setField(plugin, "enableCompleted", true);

        plugin.onDisable();

        String expected = "egressProxy closed reason=close_error port=unavailable";
        assertEquals(1, countOccurrences(capturing.messages, expected), capturing.messages.toString());
        assertNull(getField(plugin, "ingestService"));
        assertFalse(plugin.isEnableCompleted());
    }

    @Test
    void handleEgressBindFailureLogsBindFailedAndDisablesPlugin() throws Exception {
        CapturingLogger capturing = new CapturingLogger();
        FuguJukeboxPlugin plugin = allocatePlugin(capturing.logger);
        List<Object> disabledPlugins = new ArrayList<>();
        PluginManager pluginManager =
                (PluginManager)
                        Proxy.newProxyInstance(
                                PluginManager.class.getClassLoader(),
                                new Class<?>[] {PluginManager.class},
                                (proxy, method, args) -> {
                                    if ("disablePlugin".equals(method.getName()) && args != null && args.length == 1) {
                                        disabledPlugins.add(args[0]);
                                    }
                                    return defaultReturn(method.getReturnType());
                                });
        Server server =
                (Server)
                        Proxy.newProxyInstance(
                                Server.class.getClassLoader(),
                                new Class<?>[] {Server.class},
                                (proxy, method, args) ->
                                        "getPluginManager".equals(method.getName())
                                                ? pluginManager
                                                : defaultReturn(method.getReturnType()));
        Server previous = installServer(server);
        try {
            plugin.handleEgressBindFailure(new IOException("bind boom\nsecond line"));
        } finally {
            installServer(previous);
        }

        assertTrue(
                capturing.messages.contains("egressProxy bind_failed reason=bind boom second line"),
                capturing.messages.toString());
        assertEquals(List.of(plugin), disabledPlugins);
    }

    private static long countOccurrences(List<String> messages, String expected) {
        return messages.stream().filter(expected::equals).count();
    }

    private static Server installServer(Server server) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        Server previous = (Server) field.get(null);
        field.set(null, server);
        return previous;
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }

    private static JukeboxConfig makeConfig(Path tempDir) {
        return new JukeboxConfig(
                "yt-dlp-nonexistent-test", "ffmpeg-nonexistent-test", "ffprobe-nonexistent-test",
                "opus", 192, false,
                300, 50, 1, 8, 20,
                180, 600, 300,
                2_000_000L, 10_000_000L, 20_000_000L, Set.of("youtube.com", "youtu.be"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                "test-secret-0123456789", false, true, false,
                "deploy-test", tempDir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, false);
    }

    private static FuguJukeboxPlugin allocatePlugin(Logger logger) throws Exception {
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeType.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method allocateInstance = unsafeType.getMethod("allocateInstance", Class.class);
        FuguJukeboxPlugin plugin =
                (FuguJukeboxPlugin) allocateInstance.invoke(unsafe, FuguJukeboxPlugin.class);
        // JavaPlugin.getLogger() returns its private logger field; inject the capturing logger.
        Field loggerField = JavaPlugin.class.getDeclaredField("logger");
        loggerField.setAccessible(true);
        loggerField.set(plugin, logger);
        return plugin;
    }

    private static <T> T allocateInstance(Class<T> type) throws Exception {
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeType.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method allocateInstance = unsafeType.getMethod("allocateInstance", Class.class);
        return type.cast(allocateInstance.invoke(unsafe, type));
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = FuguJukeboxPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static boolean getBooleanField(Object target, String name) throws Exception {
        return (Boolean) getField(target, name);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = FuguJukeboxPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        if (value instanceof Boolean bool) {
            field.setBoolean(target, bool);
        } else {
            field.set(target, value);
        }
    }

    private static final class CapturingLogger {
        private final Logger logger =
                Logger.getLogger("FuguJukeboxPluginDisableLogTest-" + UUID.randomUUID());
        private final List<String> messages = new ArrayList<>();

        CapturingLogger() {
            logger.setLevel(Level.ALL);
            logger.setUseParentHandlers(false);
            logger.addHandler(
                    new Handler() {
                        @Override
                        public void publish(LogRecord record) {
                            messages.add(record.getMessage());
                        }

                        @Override
                        public void flush() {}

                        @Override
                        public void close() {}
                    });
        }
    }
}
