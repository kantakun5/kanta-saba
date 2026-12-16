package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Disconnection proof for the sandbox entry point: lifecycle methods run here
 * against an uninitialised-server instance, the production class bytes contain
 * no registration calls, and the production source contains none either.
 */
class FuguLifePluginConnectionProofTest {

    private static FuguLifePlugin allocate() {
        try {
            Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
            Field field = unsafeType.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Object unsafe = field.get(null);
            Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
            return (FuguLifePlugin) allocate.invoke(unsafe, FuguLifePlugin.class);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to allocate FuguLifePlugin", e);
        }
    }

    @Test
    void sandboxModeIsFixedTrue() {
        assertTrue(FuguLifePlugin.SANDBOX_MODE);
        assertTrue(allocate().isSandboxMode());
    }

    @Test
    void lifecycleMethodsAreHarmlessWithoutAServer() {
        FuguLifePlugin plugin = allocate();
        plugin.onEnable();
        plugin.onEnable();
        plugin.onDisable();
        plugin.onDisable();
        assertTrue(plugin.isSandboxMode());
    }

    @Test
    void productionClassBytesContainNoRegistrationCalls() throws Exception {
        byte[] bytes;
        try (InputStream in = getClass().getResourceAsStream("/dev/fugu/life/plugin/FuguLifePlugin.class")) {
            if (in == null) {
                fail("FuguLifePlugin.class resource not found on test classpath");
            }
            bytes = in.readAllBytes();
        }
        String constantPoolText = new String(bytes, StandardCharsets.ISO_8859_1);
        assertFalse(constantPoolText.contains("getServicesManager"),
            "plugin class must not reference the services manager");
        assertFalse(constantPoolText.contains("registerEvents"),
            "plugin class must not reference event registration");
        assertFalse(constantPoolText.contains("getServer"),
            "plugin class must not reach the server");
    }

    @Test
    void productionSourceAndClassContainNoNetworkOrSqliteReferences() throws Exception {
        Path source = Path.of("src/main/java/dev/fugu/life/plugin/FuguLifePlugin.java");
        assertTrue(Files.exists(source), "plugin source must exist at " + source.toAbsolutePath());
        String text = Files.readString(source, StandardCharsets.UTF_8);
        assertFalse(text.contains("java.net."), "source must not reference java.net");
        assertFalse(text.contains("java.nio.channels."), "source must not reference NIO channels");
        assertFalse(text.contains("DriverManager"), "source must not reference DriverManager");
        assertFalse(text.contains("org.sqlite"), "source must not reference org.sqlite");

        byte[] bytes;
        try (InputStream in = getClass().getResourceAsStream("/dev/fugu/life/plugin/FuguLifePlugin.class")) {
            if (in == null) {
                fail("FuguLifePlugin.class resource not found on test classpath");
            }
            bytes = in.readAllBytes();
        }
        String constantPoolText = new String(bytes, StandardCharsets.ISO_8859_1);
        assertFalse(constantPoolText.contains("java/net/"), "class must not reference java.net");
        assertFalse(constantPoolText.contains("java/nio/channels/"),
            "class must not reference NIO channels");
        assertFalse(constantPoolText.contains("DriverManager"),
            "class must not reference DriverManager");
        assertFalse(constantPoolText.contains("org/sqlite/"), "class must not reference org.sqlite");
        assertFalse(constantPoolText.contains("org.sqlite"), "class must not reference org.sqlite");
    }

    @Test
    void productionSourceContainsNoRegistrationCalls() throws Exception {
        Path source = Path.of("src/main/java/dev/fugu/life/plugin/FuguLifePlugin.java");
        assertTrue(Files.exists(source), "plugin source must exist at " + source.toAbsolutePath());
        String text = Files.readString(source, StandardCharsets.UTF_8);
        assertFalse(text.contains("getServicesManager"), "source must not query services");
        assertFalse(text.contains("registerEvents"), "source must not register events");
        assertFalse(text.contains(".register("), "source must not register anything");
        assertFalse(text.contains("getServer()"), "source must not touch the server");
        assertTrue(text.contains("SANDBOX_MODE = true"), "sandbox flag must be fixed true in source");
    }
}
