package dev.fugu.discord.hub.link;

/** Fail-open decision for link enforcement when DiscordSRV is not ready. */
public final class LinkEnforcementPolicy {
    private LinkEnforcementPolicy() {}

    public static boolean shouldEnforce(
            boolean configured, boolean discordSrvAttached, int allowlistSize) {
        return configured && (discordSrvAttached || allowlistSize > 0);
    }
}
