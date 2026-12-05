package dev.fugu.trade;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Atomic YAML persistence via temp file + ATOMIC_MOVE with fallback. */
final class TradeYamlFile {
    private TradeYamlFile() {}

    static YamlConfiguration loadOrPreserveCorrupt(File file, Logger logger) {
        YamlConfiguration yaml = new YamlConfiguration();
        if (file == null || !file.isFile()) {
            return yaml;
        }
        try {
            yaml.load(file);
            return yaml;
        } catch (IOException | InvalidConfigurationException ex) {
            preserveCorrupt(file, logger, ex);
            return new YamlConfiguration();
        }
    }

    static boolean writeAtomically(File file, YamlConfiguration yaml, Logger logger) {
        if (file == null || yaml == null) {
            return false;
        }
        try {
            writeAtomically(file.toPath(), yaml.saveToString());
            return true;
        } catch (IOException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, file.getName() + " save failed", ex);
            }
            return false;
        }
    }

    static void writeAtomically(Path target, String content) throws IOException {
        Path abs = target.toAbsolutePath();
        Path dir = abs.getParent();
        if (dir == null) {
            throw new IOException("no parent directory for " + target);
        }
        Files.createDirectories(dir);
        String prefix = abs.getFileName().toString() + ".";
        Path tmp = Files.createTempFile(dir, prefix, ".tmp");
        try {
            Files.writeString(tmp, content == null ? "" : content, java.nio.charset.StandardCharsets.UTF_8);
            try {
                Files.move(
                        tmp,
                        abs,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void preserveCorrupt(File file, Logger logger, Exception cause) {
        Path src = file.toPath();
        Path copy = src.resolveSibling(file.getName() + ".corrupt-" + System.currentTimeMillis());
        try {
            Files.copy(src, copy, StandardCopyOption.REPLACE_EXISTING);
            if (logger != null) {
                logger.log(
                        Level.SEVERE,
                        "Corrupt " + file.getName() + " preserved at " + copy.getFileName(),
                        cause);
            }
        } catch (IOException ex) {
            if (logger != null) {
                logger.log(Level.SEVERE, "Corrupt " + file.getName() + " failed to preserve", ex);
            }
        }
    }
}
