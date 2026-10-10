package dev.fugu.discord.hub.link;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Minecraft UUID ↔ Discord user id lookup used by the join gate. */
public interface DiscordLinkSource {
    Optional<String> discordId(UUID minecraftUuid);

    default boolean isLinked(UUID minecraftUuid) {
        return discordId(Objects.requireNonNull(minecraftUuid, "minecraftUuid")).isPresent();
    }
}
