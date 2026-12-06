package dev.fugu.discord.hub.link;

/** Fail-closed decision for required Discord link enforcement (BUG-057). */
public final class LinkEnforcementPolicy {
    private LinkEnforcementPolicy() {}

    /**
     * B-132 BUG-057 compatible overload: never fail open just because DiscordSRV is late.
     */
    public static boolean shouldEnforce(
            boolean configured, boolean discordSrvAttached, int allowlistSize) {
        return configured;
    }

    /**
     * B-134: explicit emergency escape hatch.
     *
     * <p>Still fail-closed by default. Enforcement is skipped only when the operator turned on
     * {@code link-fail-open-when-discord-offline} and DiscordSRV is not attached while the allowlist
     * is empty (i.e. there is no way to link at all).
     */
    public static boolean shouldEnforce(
            boolean configured,
            boolean discordSrvAttached,
            int allowlistSize,
            boolean failOpenWhenDiscordOffline) {
        if (!configured) {
            return false;
        }
        if (!discordSrvAttached && allowlistSize == 0 && failOpenWhenDiscordOffline) {
            return false;
        }
        return true;
    }
}
