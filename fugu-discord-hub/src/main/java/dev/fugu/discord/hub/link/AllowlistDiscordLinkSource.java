package dev.fugu.discord.hub.link;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Test / offline stub: explicit allowlist of linked UUIDs. */
public final class AllowlistDiscordLinkSource implements DiscordLinkSource {
    private final Map<UUID, String> links = new ConcurrentHashMap<>();

    public AllowlistDiscordLinkSource put(UUID minecraftUuid, String discordId) {
        links.put(Objects.requireNonNull(minecraftUuid), Objects.requireNonNull(discordId));
        return this;
    }

    @Override
    public Optional<String> discordId(UUID minecraftUuid) {
        return Optional.ofNullable(links.get(minecraftUuid));
    }

    public int size() {
        return links.size();
    }
}
