package dev.fugu.paper.claim;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * Observes playerdata durability by invoking {@link Player#saveData()} and verifying the primary
 * world's playerdata .dat file actually changed (creation, nanosecond mtime advance, size change,
 * or SHA-256 content change).
 */
public final class PlayerdataSaveBarrier {
    private final Logger logger;

    public PlayerdataSaveBarrier(Logger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    static Path primaryWorldFolder(Player player) {
        Objects.requireNonNull(player, "player");
        try {
            if (Bukkit.getServer() != null) {
                List<World> worlds = Bukkit.getWorlds();
                if (worlds != null && !worlds.isEmpty() && worlds.get(0) != null) {
                    return worlds.get(0).getWorldFolder().toPath();
                }
            }
        } catch (Throwable ignored) {
            // Offline unit test without Bukkit server.
        }
        return player.getWorld().getWorldFolder().toPath();
    }

    static Path playerdataPath(Player player) {
        Objects.requireNonNull(player, "player");
        return PlayerdataPaths.resolve(primaryWorldFolder(player), player.getUniqueId());
    }

    public boolean observeSave(Player player) {
        Objects.requireNonNull(player, "player");
        Path datBefore = playerdataPath(player);
        FileSnapshot before = readSnapshot(datBefore);
        try {
            player.saveData();
        } catch (RuntimeException ex) {
            logger.warning(
                    "player.saveData failed for " + player.getUniqueId() + ": " + ex.getMessage());
            return false;
        }
        // Re-resolve after saveData so first-save creation of players/data/<uuid>.dat is detected.
        Path datAfter = playerdataPath(player);
        if (!Files.isRegularFile(datAfter)) {
            logger.warning("playerdata missing after saveData: " + datAfter);
            return false;
        }
        FileSnapshot after = readSnapshot(datAfter);
        boolean ok = observedChange(before, after);
        if (!ok) {
            logger.warning(
                    "playerdata unchanged after saveData for "
                            + player.getUniqueId()
                            + " path="
                            + datAfter);
        } else {
            logger.info(
                    "playerdata save observed path="
                            + datAfter
                            + " mtime="
                            + after.mtime().toEpochMilli()
                            + " size="
                            + after.size());
        }
        return ok;
    }

    /** Fail closed when the mtime did not advance or could not be read. */
    static boolean advanced(long before, long after) {
        return after >= 0 && (before < 0 || after > before);
    }

    /**
     * Returns true when {@code after} proves a real write occurred relative to {@code before}:
     * newly created file, strictly newer high-precision mtime, different size, or different content
     * hash (handles same-ms / coarse NTFS timestamp writes during rapid batch claims).
     */
    static boolean observedChange(FileSnapshot before, FileSnapshot after) {
        if (after == null) {
            return false;
        }
        if (before == null) {
            return true;
        }
        if (after.mtime().isAfter(before.mtime())) {
            return true;
        }
        if (after.size() != before.size()) {
            return true;
        }
        return !Arrays.equals(before.sha256(), after.sha256());
    }

    static FileSnapshot readSnapshot(Path dat) {
        try {
            if (dat == null || !Files.isRegularFile(dat)) {
                return null;
            }
            Instant mtime = Files.getLastModifiedTime(dat).toInstant();
            byte[] bytes = Files.readAllBytes(dat);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return new FileSnapshot(mtime, bytes.length, digest);
        } catch (Exception ex) {
            return null;
        }
    }

    record FileSnapshot(Instant mtime, long size, byte[] sha256) {}
}
