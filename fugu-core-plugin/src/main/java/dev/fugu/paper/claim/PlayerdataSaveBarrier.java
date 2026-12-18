package dev.fugu.paper.claim;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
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
        World world = resolvePrimaryWorld(player);
        return PlayerdataPaths.resolve(world.getWorldFolder().toPath(), player.getUniqueId());
    }

    private static World resolvePrimaryWorld(Player player) {
        if (Bukkit.getServer() != null) {
            List<World> worlds = Bukkit.getWorlds();
            if (worlds != null && !worlds.isEmpty()) {
                return worlds.getFirst();
            }
        }
        if (player.getServer() != null) {
            List<World> worlds = player.getServer().getWorlds();
            if (worlds != null && !worlds.isEmpty()) {
                return worlds.getFirst();
            }
        }
        return player.getWorld();
    }

    /**
     * Plain {@code saveData()} invocation for the B-238 claim pipeline, where durability is
     * proven afterwards by authoritative {@code .dat} read-back ({@code PlayerdataNbtInspector})
     * rather than by mtime observation. Returns {@code false} only when the save itself throws;
     * callers must still verify the saved image before confirming anything.
     */
    public boolean saveData(Player player) {
        Objects.requireNonNull(player, "player");
        try {
            player.saveData();
            return true;
        } catch (RuntimeException ex) {
            logger.warning("player.saveData failed for " + player.getUniqueId() + ": " + ex.getMessage());
            return false;
        }
    }

    public boolean observeSave(Player player) {
        Objects.requireNonNull(player, "player");
        Path dat = playerdataPath(player);
        FileSnapshot before = readSnapshot(dat);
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
        FileSnapshot after = readSnapshot(dat);
        boolean ok = observedChange(before, after);
        if (!ok) {
            logger.warning(
                    "playerdata save not observed for "
                            + player.getUniqueId()
                            + " path="
                            + dat
                            + " before="
                            + before.status()
                            + " after="
                            + after.status());
        } else {
            logger.info(
                    "playerdata save observed path="
                            + dat
                            + " mtime="
                            + after.mtime()
                            + " size="
                            + after.size());
        }
        return ok;
    }

    /** Fail closed when the mtime did not advance or could not be read. */
    static boolean advanced(long before, long after) {
        return after >= 0 && (before < 0 || after > before);
    }

    static boolean observedChange(FileSnapshot before, FileSnapshot after) {
        if (before == null || after == null) {
            return false;
        }
        if (before.status() == SnapshotStatus.READ_ERROR
                || after.status() == SnapshotStatus.READ_ERROR) {
            return false;
        }
        if (after.status() != SnapshotStatus.PRESENT || after.mtime() == null) {
            return false;
        }
        if (before.status() == SnapshotStatus.MISSING || before.mtime() == null) {
            return true;
        }
        if (after.mtime().isAfter(before.mtime())) {
            return true;
        }
        if (after.size() != before.size()) {
            return true;
        }
        return before.sha256() != null
                && after.sha256() != null
                && !MessageDigest.isEqual(before.sha256(), after.sha256());
    }

    static FileSnapshot readSnapshot(Path dat) {
        try {
            if (Files.notExists(dat)) {
                return FileSnapshot.MISSING;
            }
            if (!Files.isRegularFile(dat)) {
                return FileSnapshot.READ_ERROR;
            }
            Instant mtime = Files.getLastModifiedTime(dat).toInstant();
            long size = Files.size(dat);
            byte[] bytes = Files.readAllBytes(dat);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return new FileSnapshot(SnapshotStatus.PRESENT, mtime, size, digest);
        } catch (Exception ex) {
            return FileSnapshot.READ_ERROR;
        }
    }

    enum SnapshotStatus {
        PRESENT,
        MISSING,
        READ_ERROR
    }

    record FileSnapshot(SnapshotStatus status, Instant mtime, long size, byte[] sha256) {
        static final FileSnapshot MISSING = new FileSnapshot(SnapshotStatus.MISSING, null, -1L, null);
        static final FileSnapshot READ_ERROR = new FileSnapshot(SnapshotStatus.READ_ERROR, null, -1L, null);
    }
}
