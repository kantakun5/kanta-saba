package dev.fugu.rpg.hunt;

import org.bukkit.configuration.file.FileConfiguration;

/** Pure hunt gates (D-034 / D-052). min-players is config; design default is 4 for production. */
public final class HuntRules {
    private HuntRules() {}

    public static boolean enoughPlayers(int online, int minPlayers) {
        if (minPlayers < 1) {
            throw new IllegalArgumentException("minPlayers must be >= 1");
        }
        return online >= minPlayers;
    }

    /** Strict majority: more than half of currently eligible players. */
    public static boolean majority(int yesVotes, int online) {
        return online > 0 && yesVotes * 2 > online;
    }

    public static boolean afk(long nowMs, long lastActivityMs, long afkMs) {
        if (lastActivityMs <= 0L) {
            return true;
        }
        return nowMs - lastActivityMs >= afkMs;
    }

    /** Base rewards require actual damage or support. Presence alone is not enough. */
    public static boolean contributed(double damage, int supportScore) {
        return damage > 0.0d || supportScore > 0;
    }

    public static final double MIN_BOSS_HEALTH = 50.0d;
    public static final double MAX_BOSS_HEALTH = 50_000.0d;
    public static final double DEFAULT_BOSS_HEALTH = 400.0d;
    public static final double DEFAULT_ASHVALD_HEALTH = 10_000.0d;
    public static final double PARTY_HP_STEP = 0.45d;

    public static boolean eligible(
            long nowMs,
            long lastActivityMs,
            long afkMs,
            double damage,
            int supportScore) {
        return !afk(nowMs, lastActivityMs, afkMs)
                && contributed(damage, supportScore);
    }

    /**
     * Resolves the base HP for {@code kind} from config. Ashvald uses {@code hunt.ashvald-health}
     * (default 10,000.0) while the legacy 4 bosses use {@code hunt.boss-health} (default 400.0).
     */
    public static double resolveBaseHealth(FileConfiguration config, HuntKitKind kind) {
        HuntKitKind safeKind = kind == null ? HuntKitKind.NIKILLUM : kind;
        double override = safeKind.baseHealthOverride();
        if (override > 0.0d) {
            if (config == null) {
                return override;
            }
            double configured = config.getDouble("hunt.ashvald-health", override);
            return Double.isFinite(configured) && configured > 0.0d ? configured : override;
        }
        if (config == null) {
            return DEFAULT_BOSS_HEALTH;
        }
        double configured = config.getDouble("hunt.boss-health", DEFAULT_BOSS_HEALTH);
        return Double.isFinite(configured) && configured > 0.0d ? configured : DEFAULT_BOSS_HEALTH;
    }

    /**
     * Config-aware boss health scaling that applies {@link #resolveBaseHealth(FileConfiguration, HuntKitKind)}
     * before party (+45%/extra player) and boss-multiplier scaling.
     */
    public static double scaledBossHealth(FileConfiguration config, int playerCount, HuntKitKind kind) {
        return scaledBossHealth(resolveBaseHealth(config, kind), playerCount, kind);
    }

    /**
     * Party- and boss-scaled HP: {@code baseHp * (1.0 + 0.45 * max(0, players - 1)) * kind.hpMultiplier()},
     * clamped safely to [{@link #MIN_BOSS_HEALTH}, {@link #MAX_BOSS_HEALTH}].
     */
    public static double scaledBossHealth(double baseHp, int playerCount, HuntKitKind kind) {
        if (!Double.isFinite(baseHp) || baseHp <= 0.0d) {
            return MIN_BOSS_HEALTH;
        }
        HuntKitKind safeKind = kind == null ? HuntKitKind.NIKILLUM : kind;
        int extraPlayers = Math.max(0, playerCount - 1);
        double raw = baseHp * (1.0d + PARTY_HP_STEP * extraPlayers) * safeKind.hpMultiplier();
        if (!Double.isFinite(raw)) {
            return MAX_BOSS_HEALTH;
        }
        return Math.max(MIN_BOSS_HEALTH, Math.min(MAX_BOSS_HEALTH, raw));
    }
}
