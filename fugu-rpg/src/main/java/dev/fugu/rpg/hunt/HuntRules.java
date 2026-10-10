package dev.fugu.rpg.hunt;

/** Pure hunt gates (D-034 / D-052). min-players is config; design default is 3. */
public final class HuntRules {
    private HuntRules() {}

    public static boolean enoughPlayers(int online, int minPlayers) {
        if (minPlayers < 1) {
            throw new IllegalArgumentException("minPlayers must be >= 1");
        }
        return online >= minPlayers;
    }

    /** Strict majority: more than half of currently online players. */
    public static boolean majority(int yesVotes, int online) {
        return online > 0 && yesVotes * 2 > online;
    }

    public static boolean afk(long nowMs, long lastActivityMs, long afkMs) {
        if (lastActivityMs <= 0L) {
            return true;
        }
        return nowMs - lastActivityMs >= afkMs;
    }

    public static boolean contributed(
            double damage, int supportScore, long presentMs, long minPresentMs) {
        return damage > 0.0d || supportScore > 0 || presentMs >= minPresentMs;
    }

    public static boolean eligible(
            long nowMs,
            long lastActivityMs,
            long afkMs,
            double damage,
            int supportScore,
            long presentMs,
            long minPresentMs) {
        return !afk(nowMs, lastActivityMs, afkMs)
                && contributed(damage, supportScore, presentMs, minPresentMs);
    }
}
