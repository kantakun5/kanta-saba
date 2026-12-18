package dev.fugu.combat;

import dev.fugu.api.trader.TraderEquipmentService;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/** Typed view of config.yml. */
public final class CombatConfig {
    private final JavaPlugin plugin;
    private final FileConfiguration overrideConfig;

    public CombatConfig(JavaPlugin plugin) {
        this(plugin, null);
    }

    CombatConfig(FileConfiguration overrideConfig) {
        this(null, overrideConfig);
    }

    private CombatConfig(JavaPlugin plugin, FileConfiguration overrideConfig) {
        this.plugin = plugin;
        this.overrideConfig = overrideConfig;
    }

    private FileConfiguration config() {
        return overrideConfig != null ? overrideConfig : plugin.getConfig();
    }

    public boolean enabled() {
        return config().getBoolean("enabled", true);
    }

    public int soulBaseCap() {
        return Math.max(1, config().getInt("soul.base-cap", 100));
    }

    public int soulPerKill() {
        return Math.max(0, config().getInt("soul.per-kill", 10));
    }

    public int soulPerEliteKill() {
        return Math.max(0, config().getInt("soul.per-elite-kill", 50));
    }

    public int soulPerSkillHit() {
        return Math.max(0, config().getInt("soul.per-skill-hit", 1));
    }

    public double critBasePercent() {
        return Math.max(0.0, config().getDouble("combat.crit-base-percent", 5.0));
    }

    public double critDamageBasePercent() {
        return Math.max(0.0, config().getDouble("combat.crit-damage-base-percent", 50.0));
    }

    public double skillDamageCap() {
        return Math.max(1.0, config().getDouble("combat.skill-damage-cap", 250.0));
    }

    public int globalCooldownCapPercent() {
        return Math.max(0, Math.min(90, config().getInt("combat.global-cooldown-cap-percent", 60)));
    }

    public int crazyHealthPercent() {
        return Math.max(0, config().getInt("crazy.buff.health-percent", 50));
    }

    public int crazyDamagePercent() {
        return Math.max(0, config().getInt("crazy.buff.damage-percent", 20));
    }

    public int crazySpeedPercent() {
        return Math.max(0, config().getInt("crazy.buff.speed-percent", 10));
    }

    public double participationMinPercent() {
        return Math.max(0.0, Math.min(100.0, config().getDouble("crazy.participation-min-percent", 1.0)));
    }

    public double dropChance() {
        return Math.max(0.0, Math.min(1.0, config().getDouble("crazy.drop-chance", 0.18)));
    }

    public int pity() {
        return Math.max(0, config().getInt("crazy.pity", 12));
    }

    public int skillLevelMin() {
        return Math.max(1, Math.min(5, config().getInt("crazy.skill-level-min", 1)));
    }

    public int skillLevelMax() {
        return Math.max(skillLevelMin(), Math.min(5, config().getInt("crazy.skill-level-max", 2)));
    }

    public int coinMin() {
        return Math.max(0, config().getInt("crazy.coins-min", 30));
    }

    public int coinMax() {
        return Math.max(coinMin(), config().getInt("crazy.coins-max", 60));
    }

    public int crazyBonusProofs() {
        return Math.max(0, config().getInt("crazy.bonus-proofs", 1));
    }

    public boolean huntGuaranteedBossSkill() {
        return config().getBoolean("hunt.guaranteed-boss-skill", true);
    }

    /**
     * Whether the combat job name may be published to the server-side TAB (B-134 / B-215).
     *
     * <p>Read once at enable and kept in memory; the TAB snapshot must not re-read YAML.
     */
    public boolean tabClassVisible() {
        return config().getBoolean("tab.class-visible", true);
    }

    public String currencyId() {
        return config().getString("rewards.currency-id", "fugu_coin");
    }

    public int currencyScale() {
        return Math.max(0, config().getInt("rewards.currency-scale", 2));
    }

    /** B-238: training-dummy equipment sales gate ({@code dummy.enabled}). */
    public boolean dummyEnabled() {
        return config().getBoolean("dummy.enabled", true);
    }

    /** B-238: training-dummy list price in whole coins ({@code dummy.price-coins}, default 500). */
    public long dummyPriceCoins() {
        return config().getLong("dummy.price-coins", 500L);
    }

    /** B-238: training-dummy list price in minor units (coins x100); 0 when non-positive. */
    public long dummyPriceMinor() {
        long coins = dummyPriceCoins();
        if (coins <= 0L) {
            return 0L;
        }
        try {
            return Math.multiplyExact(coins, 100L);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    /** B-238: dummy sales are open only when enabled and the price is within the common ceiling. */
    public boolean dummyPurchaseEnabled() {
        long priceMinor = dummyPriceMinor();
        return dummyEnabled()
                && priceMinor >= 1L
                && priceMinor <= TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR;
    }

    /** Optional virtual storage cap (0 = unlimited). */
    public int virtualStorageCap() {
        return Math.max(0, config().getInt("crazy.virtual-storage-cap", 0));
    }
}
