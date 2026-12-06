package dev.fugu.playerux;

import org.bukkit.configuration.ConfigurationSection;

/**
 * Pet-gear knobs. {@code enabled} is the kill switch for combat effects.
 * The old {@code max-reduction-percent} and {@code armor-reduction-percent} keys are ignored.
 */
public final class PetGearSettings {
    public static final int DEFAULT_WEAPON_ENCHANT_LEVEL_CAP = 20;

    private final boolean enabled;
    private final double weaponDamageFraction;
    private final int weaponEnchantLevelCap;

    public PetGearSettings(boolean enabled, double weaponDamageFraction) {
        this(enabled, weaponDamageFraction, DEFAULT_WEAPON_ENCHANT_LEVEL_CAP);
    }

    public PetGearSettings(boolean enabled, double weaponDamageFraction, int weaponEnchantLevelCap) {
        this.enabled = enabled;
        this.weaponDamageFraction = weaponDamageFraction;
        this.weaponEnchantLevelCap = Math.max(0, weaponEnchantLevelCap);
    }

    public static PetGearSettings defaults() {
        return new PetGearSettings(true, 1.0d, DEFAULT_WEAPON_ENCHANT_LEVEL_CAP);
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
        int cap = Math.max(0, section.getInt("weapon-enchant-level-cap", DEFAULT_WEAPON_ENCHANT_LEVEL_CAP));
        return new PetGearSettings(enabled, fraction, cap);
    }

    public boolean enabled() {
        return enabled;
    }

    public double weaponDamageFraction() {
        return weaponDamageFraction;
    }

    public int weaponEnchantLevelCap() {
        return weaponEnchantLevelCap;
    }
}
