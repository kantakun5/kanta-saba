package dev.fugu.companion.fabric.client.voice;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-281 client-local microphone input selection persisted to
 * {@code config/fugu-companion/voice.properties} (key {@code microphone};
 * empty means the system default microphone). Never sent to the server.
 * All failures degrade to the system default instead of throwing.
 */
public final class VoiceInputSettings {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private static boolean loaded;
    private static String selected = "";
    private static Path file;

    private VoiceInputSettings() {}

    public static synchronized void ensureLoaded(Path gameDir) {
        if (loaded || gameDir == null) {
            return;
        }
        try {
            Path dir = gameDir.resolve("config").resolve("fugu-companion");
            Files.createDirectories(dir);
            file = dir.resolve("voice.properties");
            if (Files.isRegularFile(file)) {
                Properties properties = new Properties();
                try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    properties.load(reader);
                }
                selected = normalize(properties.getProperty("microphone", ""));
            } else {
                selected = "";
            }
            loaded = true;
        } catch (Exception ex) {
            selected = "";
            loaded = true;
            LOG.warn("voice input settings load failed, using system default: {}", ex.toString());
        }
    }

    /** Always non-null; {@code ""} means the system default microphone. */
    public static synchronized String selectedDevice() {
        return selected == null ? "" : selected;
    }

    /** Trims (null becomes {@code ""} = system default) and saves immediately. */
    public static synchronized void selectDevice(String key) {
        selected = normalize(key);
        save();
    }

    private static void save() {
        if (file == null) {
            return;
        }
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Properties properties = new Properties();
            properties.setProperty("microphone", selected);
            try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                properties.store(writer, "Fugu Companion voice microphone (empty = system default)");
            }
        } catch (IOException | RuntimeException ex) {
            LOG.warn("voice input settings save failed: {}", ex.toString());
        }
    }

    static String normalize(String key) {
        return key == null ? "" : key.trim();
    }

    public static synchronized void resetForTest() {
        loaded = false;
        selected = "";
        file = null;
    }
}
