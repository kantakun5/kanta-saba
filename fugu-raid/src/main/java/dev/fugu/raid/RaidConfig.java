package dev.fugu.raid;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/** Typed view of FuguRaid config. */
public final class RaidConfig {
    private final JavaPlugin plugin;

    public RaidConfig(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    private FileConfiguration config() {
        return plugin.getConfig();
    }

    public boolean enabled() {
        return config().getBoolean("enabled", true);
    }

    public String worldName() {
        String value = config().getString("raid.world", "fugu_raid");
        return value == null || value.isBlank() ? "fugu_raid" : value;
    }

    public int moduleSize() {
        return Math.max(8, Math.min(25, config().getInt("raid.module.size", 16)));
    }

    public int layoutWidth() {
        return Math.max(2, Math.min(8, config().getInt("raid.layout.width", 3)));
    }

    public int layoutDepth() {
        return Math.max(2, Math.min(8, config().getInt("raid.layout.depth", 4)));
    }

    public int bottomFloorY() {
        return Math.max(-60, Math.min(300, config().getInt("raid.module.bottom-floor-y", 63)));
    }

    public int topFloorY() {
        return Math.max(bottomFloorY() + 8, config().getInt("raid.module.top-floor-y", 79));
    }

    public int interiorHeight() {
        return Math.max(4, Math.min(12, config().getInt("raid.module.interior-height", 4)));
    }

    public long elevatorCooldownMillis() {
        return Math.max(0L, config().getLong("raid.elevator.cooldown-ms", 1_000L));
    }
}
