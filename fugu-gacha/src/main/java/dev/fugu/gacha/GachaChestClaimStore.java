package dev.fugu.gacha;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/** One ticket roll per player per chest block (stops open/close farming). */
public final class GachaChestClaimStore {
    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;

    public GachaChestClaimStore(File dataFolder, Logger logger) {
        this.file = new File(Objects.requireNonNull(dataFolder), "chest-claims.yml");
        this.logger = Objects.requireNonNull(logger);
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    /** @return true if this open is the first claim (caller should roll). */
    public boolean tryClaim(UUID playerId, Block... blocks) {
        Objects.requireNonNull(playerId, "playerId");
        if (blocks == null || blocks.length == 0) {
            return false;
        }
        for (Block block : blocks) {
            if (block != null && yaml.getBoolean(path(playerId, block), false)) {
                return false;
            }
        }
        for (Block block : blocks) {
            if (block != null) {
                yaml.set(path(playerId, block), true);
            }
        }
        if (!save()) {
            // Do not roll when the claim cannot be persisted; otherwise the same
            // chest can pay out again after a restart.
            for (Block block : blocks) {
                if (block != null) {
                    yaml.set(path(playerId, block), null);
                }
            }
            logger.warning("chest-claims.yml is not writable; skipping this chest roll");
            return false;
        }
        return true;
    }

    public boolean save() {
        if (file.getParentFile() != null
                && new File(file.getParentFile(), "gacha-ledger.db").isFile()) {
            return true; // migrated to ledger chest_claims; do not recreate legacy YAML
        }
        try {
            yaml.save(file);
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "chest-claims.yml save failed", ex);
            return false;
        }
    }

    /** Flat key — avoid YAML nesting from dotted world/xyz paths. */
    static String path(UUID playerId, Block block) {
        return "claims." + playerId + "_" + key(block);
    }

    static String key(Block block) {
        World world = block.getWorld();
        String worldKey =
                world == null ? "unknown" : world.getUID().toString().toLowerCase(Locale.ROOT);
        return worldKey
                + "_"
                + block.getX()
                + "_"
                + block.getY()
                + "_"
                + block.getZ();
    }
}
