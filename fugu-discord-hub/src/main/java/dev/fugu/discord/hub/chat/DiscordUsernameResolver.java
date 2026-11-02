package dev.fugu.discord.hub.chat;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * Resolves Discord friend-add username for a Minecraft UUID. Cache only; lookup supplied by caller
 * (DiscordSRV/JDA when available).
 */
public final class DiscordUsernameResolver {
    private final Logger logger;
    private final Map<UUID, String> cache = new ConcurrentHashMap<>();
    private volatile Function<UUID, Optional<String>> lookup = uuid -> Optional.empty();

    public DiscordUsernameResolver(Logger logger) {
        this.logger = Objects.requireNonNull(logger);
    }

    public void setLookup(Function<UUID, Optional<String>> lookup) {
        this.lookup = lookup == null ? uuid -> Optional.empty() : lookup;
    }

    public Optional<String> resolve(UUID minecraftUuid) {
        if (minecraftUuid == null) {
            return Optional.empty();
        }
        String cached = cache.get(minecraftUuid);
        if (cached != null
                && !cached.isBlank()
                && !LinkedChatFormatter.isSnowflake(cached)) {
            return Optional.of(cached);
        }
        try {
            Optional<String> resolved = lookup.apply(minecraftUuid);
            resolved.filter(s -> !s.isBlank() && !LinkedChatFormatter.isSnowflake(s))
                    .ifPresent(name -> cache.put(minecraftUuid, name));
            return resolved.filter(s -> !s.isBlank() && !LinkedChatFormatter.isSnowflake(s));
        } catch (RuntimeException ex) {
            logger.fine("discord username resolve failed: " + ex.getMessage());
            return Optional.empty();
        }
    }

    public void put(UUID minecraftUuid, String username) {
        if (minecraftUuid != null
                && username != null
                && !username.isBlank()
                && !LinkedChatFormatter.isSnowflake(username)) {
            cache.put(minecraftUuid, username);
        }
    }

    public void invalidate(UUID minecraftUuid) {
        if (minecraftUuid != null) {
            cache.remove(minecraftUuid);
        }
    }
}
