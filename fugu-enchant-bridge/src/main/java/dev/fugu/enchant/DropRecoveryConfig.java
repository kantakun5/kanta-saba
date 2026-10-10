package dev.fugu.enchant;

import org.bukkit.configuration.file.FileConfiguration;

/** Knobs for accidental-drop recovery (particles + snapshot restore). */
public final class DropRecoveryConfig {
    private final boolean enabled;
    private final boolean particles;

    public DropRecoveryConfig(FileConfiguration config) {
        this.enabled = config.getBoolean("drop-recovery.enabled", true);
        this.particles = config.getBoolean("drop-recovery.particles", true);
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean particles() {
        return particles;
    }
}
