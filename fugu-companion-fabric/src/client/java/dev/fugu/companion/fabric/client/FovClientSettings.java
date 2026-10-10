package dev.fugu.companion.fabric.client;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** {@code config/fugu-companion/fov.properties}. FOV演出 defaults on. */
public final class FovClientSettings {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static boolean loaded;
    private static boolean fovEffect = true;
    private static boolean reduceMotion;
    private static Path file;

    private FovClientSettings() {}

    public static boolean fovEffect() {
        return fovEffect;
    }

    public static boolean reduceMotion() {
        return reduceMotion;
    }

    public static void ensureLoaded(Path gameDir) {
        if (loaded || gameDir == null) {
            return;
        }
        try {
            Path dir = gameDir.resolve("config").resolve("fugu-companion");
            Files.createDirectories(dir);
            file = dir.resolve("fov.properties");
            if (!Files.isRegularFile(file)) {
                writeFile();
            }
            Properties properties = new Properties();
            try (var in = Files.newInputStream(file)) {
                properties.load(in);
            }
            fovEffect = !"false".equalsIgnoreCase(properties.getProperty("fovEffect", "true").trim());
            reduceMotion = Boolean.parseBoolean(properties.getProperty("reduceMotion", "false").trim());
            loaded = true;
            LOG.info("fov config fovEffect={} reduceMotion={}", fovEffect, reduceMotion);
        } catch (Exception ex) {
            loaded = true;
            LOG.warn("fov config load failed: {}", ex.toString());
        }
    }

    public static void toggleFovEffect() {
        fovEffect = !fovEffect;
        save();
    }

    public static void toggleReduceMotion() {
        reduceMotion = !reduceMotion;
        save();
    }

    private static void save() {
        if (file == null) {
            return;
        }
        try {
            writeFile();
        } catch (Exception ex) {
            LOG.warn("fov config save failed: {}", ex.toString());
        }
    }

    private static void writeFile() throws Exception {
        Files.writeString(
                file,
                "fovEffect=" + fovEffect + "\nreduceMotion=" + reduceMotion + "\n",
                StandardCharsets.UTF_8);
    }
}
