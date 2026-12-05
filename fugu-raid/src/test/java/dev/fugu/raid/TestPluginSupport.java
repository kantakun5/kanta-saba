package dev.fugu.raid;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Test-only factory that allocates a {@link JavaPlugin} subclass without running
 * {@code JavaPlugin()}, which requires Paper's {@code InternalAPIBridge} service (only present on a
 * running server). The tests below only call the two overridden accessors, so an uninitialised
 * plugin instance is safe and keeps the production contract under test.
 */
final class TestPluginSupport {
    private TestPluginSupport() {}

    static JavaPlugin plugin(FileConfiguration config, Logger logger) {
        return plugin(config, logger, false);
    }

    static JavaPlugin enabledPlugin(FileConfiguration config, Logger logger) {
        return plugin(config, logger, true);
    }

    private static JavaPlugin plugin(FileConfiguration config, Logger logger, boolean enabled) {
        TestPlugin plugin = allocate(TestPlugin.class);
        plugin.config = config;
        plugin.logger = logger;
        if (enabled) {
            try {
                Field enabledField = JavaPlugin.class.getDeclaredField("isEnabled");
                enabledField.setAccessible(true);
                enabledField.setBoolean(plugin, true);
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException("Unable to mark test plugin enabled", ex);
            }
        }
        return plugin;
    }

    private static final class TestPlugin extends JavaPlugin {
        private FileConfiguration config;
        private Logger logger;

        @Override
        public FileConfiguration getConfig() {
            return config;
        }

        @Override
        public Logger getLogger() {
            return logger;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocate(Class<T> type) {
        try {
            Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
            Field field = unsafeType.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Object unsafe = field.get(null);
            Method allocateInstance = unsafeType.getMethod("allocateInstance", Class.class);
            return (T) allocateInstance.invoke(unsafe, type);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Unable to allocate test plugin " + type.getName(), ex);
        }
    }
}
