package dev.fugu.playerux;

import org.bukkit.configuration.ConfigurationSection;

/**
 * Pet-gear knobs. {@code enabled} is the kill switch for combat effects.
 * The old {@code max-reduction-percent} and {@code armor-reduction-percent} keys are ignored.
 */
public final class PetGearSettings {
    private final boolean enabled;
    private final double weaponDamageFraction;

    public PetGearSettings(boolean enabled, double weaponDamageFraction) {
        this.enabled = enabled;
        this.weaponDamageFraction = weaponDamageFraction;
    }

    public static PetGearSettings defaults() {
        return new PetGearSettings(true, 1.0d);
    }

    public static PetGearSettings from(ConfigurationSection section) {
        if (section == null) {
            return defaults();
        }
        boolean enabled = section.getBoolean("enabled", true);
        double fraction = section.getDouble("weapon-damage-fraction", 1.0d);
        if (!Double.isFinite(fraction)) {
            fraction = 1.0d;
        }
        return new PetGearSettings(enabled, fraction);
    }

    public boolean enabled() {
        return enabled;
    }

    public double weaponDamageFraction() {
        return weaponDamageFraction;
    }
}
