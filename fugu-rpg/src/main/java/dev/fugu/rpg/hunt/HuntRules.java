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

    public static boolean eligible(
            long nowMs,
            long lastActivityMs,
            long afkMs,
            double damage,
            int supportScore) {
        return !afk(nowMs, lastActivityMs, afkMs)
                && contributed(damage, supportScore);
    }
}
