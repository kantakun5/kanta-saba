package dev.fugu.signshop;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Atomic YAML file writes with a one-generation backup. */
final class ShopYamlFile {
    private ShopYamlFile() {}

    static YamlConfiguration read(File file) throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        return yaml;
    }

    /**
     * Writes {@code yaml} to {@code file} via a temp file. The previous file is copied to
     * {@code backup} before the replace, so a failed write never leaves a truncated main file.
     */
    static void write(File file, File backup, YamlConfiguration yaml) throws IOException {
        Path target = file.toPath();
        Path temp = target.resolveSibling(file.getName() + ".tmp");
        File parent = file.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        try {
            yaml.save(temp.toFile());
            if (Files.isRegularFile(target)) {
                Files.copy(target, backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            moveReplacing(temp, target);
        } catch (IOException ex) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // best effort
            }
            throw ex;
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(
                    source,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
