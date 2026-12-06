package dev.fugu.rpg.hunt;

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
    public static final double MAX_BOSS_HEALTH = 10_000.0d;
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
