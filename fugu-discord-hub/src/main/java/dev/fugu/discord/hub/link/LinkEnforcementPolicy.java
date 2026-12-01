package dev.fugu.discord.hub.link;

/** Fail-closed decision for required Discord link enforcement (BUG-057). */
public final class LinkEnforcementPolicy {
    private LinkEnforcementPolicy() {}

    public static boolean shouldEnforce(
            boolean configured, boolean discordSrvAttached, int allowlistSize) {
        return configured;
    }
}
