package dev.fugu.rpg.hunt;

import java.io.File;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;

/** Persists arena and vote cooldown. */
public final class HuntStateStore {
    private final File file;
    private final YamlConfiguration yaml;
    private final Logger logger;

    public HuntStateStore(File dataFolder, Logger logger) {
        this.file = new File(Objects.requireNonNull(dataFolder), "hunt-state.yml");
        this.logger = Objects.requireNonNull(logger);
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    public Optional<String> storedArenaWorld() {
        String worldName = yaml.getString("arena.world", "");
        if (worldName == null || worldName.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(worldName.trim());
    }

    public boolean hasStoredArena() {
        return storedArenaWorld().isPresent();
    }

    public Optional<Location> arena() {
        Optional<String> worldOpt = storedArenaWorld();
        if (worldOpt.isEmpty()) {
            return Optional.empty();
        }
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(worldOpt.get());
        if (world == null) {
            return Optional.empty();
        }
        return Optional.of(
                new Location(
                        world,
                        yaml.getDouble("arena.x"),
                        yaml.getDouble("arena.y"),
                        yaml.getDouble("arena.z"),
                        (float) yaml.getDouble("arena.yaw"),
                        (float) yaml.getDouble("arena.pitch")));
    }

    public void setArena(Location loc) {
        Objects.requireNonNull(loc, "loc");
        if (loc.getWorld() == null) {
            return;
        }
        yaml.set("arena.world", loc.getWorld().getName());
        yaml.set("arena.x", loc.getX());
        yaml.set("arena.y", loc.getY());
        yaml.set("arena.z", loc.getZ());
        yaml.set("arena.yaw", loc.getYaw());
        yaml.set("arena.pitch", loc.getPitch());
        save();
    }

    public long voteCooldownUntilMs() {
        return yaml.getLong("vote-cooldown-until", 0L);
    }

    public void setVoteCooldownUntilMs(long epochMs) {
        yaml.set("vote-cooldown-until", epochMs);
        save();
    }

    public void save() {
        try {
            yaml.save(file);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "hunt-state.yml save failed", ex);
        }
    }
}
