package dev.fugu.raid;

/**
 * B-133: regeneration is allowed only when the raid world is known to be empty.
 * An unknown/negative count is treated as "players inside" (safe side).
 */
public final class RaidRegenerationGuard {
    private RaidRegenerationGuard() {}

    public static boolean canRegenerate(int playersInRaid) {
        return playersInRaid == 0;
    }
}
