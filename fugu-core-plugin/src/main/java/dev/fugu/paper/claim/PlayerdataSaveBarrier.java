package dev.fugu.paper.claim;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Objects;
import java.util.logging.Logger;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * Observes playerdata durability by invoking {@link Player#saveData()} and checking the .dat file.
 */
public final class PlayerdataSaveBarrier {
    private final Logger logger;

    public PlayerdataSaveBarrier(Logger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    static Path playerdataPath(Player player) {
        Objects.requireNonNull(player, "player");
        World world = player.getWorld();
        return PlayerdataPaths.resolve(world.getWorldFolder().toPath(), player.getUniqueId());
    }

    public boolean observeSave(Player player) {
        Objects.requireNonNull(player, "player");
        Path dat = playerdataPath(player);
        long before = readMtime(dat);
        try {
            player.saveData();
        } catch (RuntimeException ex) {
            logger.warning("player.saveData failed for " + player.getUniqueId() + ": " + ex.getMessage());
            return false;
        }
        if (!Files.isRegularFile(dat)) {
            logger.warning("playerdata missing after saveData: " + dat);
            return false;
        }
        long after = readMtime(dat);
        boolean ok = advanced(before, after);
        if (!ok) {
            logger.warning("playerdata mtime did not advance for " + player.getUniqueId() + " path=" + dat);
        } else {
            logger.info("playerdata save observed path=" + dat + " mtime=" + after);
        }
        return ok;
    }

    /** Fail closed when the mtime did not advance or could not be read. */
    static boolean advanced(long before, long after) {
        return after >= 0 && (before < 0 || after > before);
    }

    private static long readMtime(Path dat) {
        try {
            if (!Files.exists(dat)) {
                return -1L;
            }
            FileTime ft = Files.getLastModifiedTime(dat);
            return ft.toMillis();
        } catch (Exception ex) {
            return -1L;
        }
    }
}
