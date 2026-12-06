package dev.fugu.playerux;

import org.bukkit.configuration.ConfigurationSection;

/** Configuration knobs for B-169 pet RPG progression, Soul Sanctuary, and visuals. */
public record PetRpgSettings(
        boolean enabled,
        boolean soulSanctuaryEnabled,
        int maxPetsPerPlayer,
        int callCooldownSeconds,
        int reviveCooldownSeconds,
        int treatCooldownSeconds,
        double shardDropChance,
        double shardLootingBonusPerLevel,
        double shardDropMaxChance,
        boolean friendlyFireProtect,
        double tpFollowRadius,
        boolean wolfWeaponDisplay,
        boolean backpackEnabled,
        int bondMaxLevel,
        double bondMaxHpBonus,
        double bondMaxAtkBonus,
        double bondMaxSpeedBonus) {

    public PetRpgSettings {
        maxPetsPerPlayer = Math.max(1, maxPetsPerPlayer);
        callCooldownSeconds = Math.max(0, callCooldownSeconds);
        reviveCooldownSeconds = Math.max(0, reviveCooldownSeconds);
        treatCooldownSeconds = Math.max(0, treatCooldownSeconds);
        shardDropChance = clampProb(shardDropChance, 0.03d);
        shardLootingBonusPerLevel = clampProb(shardLootingBonusPerLevel, 0.01d);
        shardDropMaxChance = Math.max(shardDropChance, clampProb(shardDropMaxChance, 0.08d));
        tpFollowRadius = finiteNonNeg(tpFollowRadius, 16.0d);
        bondMaxLevel = Math.max(1, bondMaxLevel);
        bondMaxHpBonus = finiteNonNeg(bondMaxHpBonus, 1.50d);
        bondMaxAtkBonus = finiteNonNeg(bondMaxAtkBonus, 1.00d);
        bondMaxSpeedBonus = finiteNonNeg(bondMaxSpeedBonus, 0.20d);
    }

    public static PetRpgSettings defaults() {
        return new PetRpgSettings(
                true,
                true,
                12,
                15,
                30,
                60,
                0.03d,
                0.01d,
                0.08d,
                true,
                16.0d,
                true,
                true,
                20,
                1.50d,
                1.00d,
                0.20d);
    }

    public static PetRpgSettings from(ConfigurationSection section) {
        if (section == null) {
            return defaults();
        }
        PetRpgSettings d = defaults();
        return new PetRpgSettings(
                section.getBoolean("enabled", d.enabled()),
                section.getBoolean("soul-sanctuary-enabled", d.soulSanctuaryEnabled()),
                section.getInt("max-pets-per-player", d.maxPetsPerPlayer()),
                section.getInt("call-cooldown-seconds", d.callCooldownSeconds()),
                section.getInt("revive-cooldown-seconds", d.reviveCooldownSeconds()),
                section.getInt("treat-cooldown-seconds", d.treatCooldownSeconds()),
                section.getDouble("shard-drop-chance", d.shardDropChance()),
                section.getDouble("shard-looting-bonus-per-level", d.shardLootingBonusPerLevel()),
                section.getDouble("shard-drop-max-chance", d.shardDropMaxChance()),
                section.getBoolean("friendly-fire-protect", d.friendlyFireProtect()),
                section.getDouble("tp-follow-radius", d.tpFollowRadius()),
                section.getBoolean("wolf-weapon-display", d.wolfWeaponDisplay()),
                section.getBoolean("backpack-enabled", d.backpackEnabled()),
                section.getInt("bond-max-level", d.bondMaxLevel()),
                section.getDouble("bond-max-hp-bonus", d.bondMaxHpBonus()),
                section.getDouble("bond-max-atk-bonus", d.bondMaxAtkBonus()),
                section.getDouble("bond-max-speed-bonus", d.bondMaxSpeedBonus()));
    }

    private static double clampProb(double value, double fallback) {
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(0.0d, Math.min(1.0d, value));
    }

    private static double finiteNonNeg(double value, double fallback) {
        if (!Double.isFinite(value) || value < 0.0d) {
            return fallback;
        }
        return value;
    }
}
