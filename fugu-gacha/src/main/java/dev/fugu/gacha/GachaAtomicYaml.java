package dev.fugu.gacha;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;

/** Atomic sibling-temp YAML persistence helper for fugu-gacha durable stores. */
final class GachaAtomicYaml {
    private GachaAtomicYaml() {}

    static boolean save(File file, FileConfiguration yaml, Logger logger, String label) {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(yaml, "yaml");
        Objects.requireNonNull(logger, "logger");
        File tmp = null;
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
                logger.warning(label + " mkdirs failed for " + parent);
                return false;
            }
            tmp = new File(parent, file.getName() + ".tmp");
            yaml.save(tmp);
            try {
                Files.move(
                        tmp.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, label + " save failed", ex);
            if (tmp != null && tmp.isFile()) {
                tmp.delete();
            }
            return false;
        }
    }
}
