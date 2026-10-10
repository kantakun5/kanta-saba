package dev.fugu.discord.hub.link;

import java.util.Objects;
import java.util.UUID;

/** Pure gate decision for required Discord link. */
public final class DiscordLinkGate {
    public enum Decision {
        ALLOW,
        DENY_NOT_LINKED
    }

    private final boolean linkRequired;
    private final DiscordLinkSource source;

    public DiscordLinkGate(boolean linkRequired, DiscordLinkSource source) {
        this.linkRequired = linkRequired;
        this.source = Objects.requireNonNull(source, "source");
    }

    public Decision evaluate(UUID minecraftUuid) {
        if (!linkRequired) {
            return Decision.ALLOW;
        }
        return source.isLinked(minecraftUuid) ? Decision.ALLOW : Decision.DENY_NOT_LINKED;
    }
}
