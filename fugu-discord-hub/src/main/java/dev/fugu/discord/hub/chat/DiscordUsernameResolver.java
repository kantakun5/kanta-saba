package dev.fugu.discord.hub.chat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/**
 * Resolves Discord friend-add username for a Minecraft UUID with bounded LRU + TTL caching and a
 * short negative cache.
 */
public final class DiscordUsernameResolver {
    public static final long DEFAULT_TTL_MILLIS = 10L * 60L * 1000L;
    public static final long NEGATIVE_TTL_MILLIS = 15L * 1000L;
    public static final int MAX_ENTRIES = 1024;

    private record CacheEntry(String username, long expiresAtMillis) {
        boolean isNegative() {
            return username == null;
        }
    }

    private final Logger logger;
    private final long ttlMillis;
    private final LongSupplier clock;
    private final Map<UUID, CacheEntry> cache =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<UUID, CacheEntry> eldest) {
                    return size() > MAX_ENTRIES;
                }
            };
    private volatile Function<UUID, Optional<String>> lookup = uuid -> Optional.empty();

    public DiscordUsernameResolver(Logger logger) {
        this(logger, DEFAULT_TTL_MILLIS, System::currentTimeMillis);
    }

    public DiscordUsernameResolver(Logger logger, long ttlMillis, LongSupplier clock) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.ttlMillis = Math.max(0L, ttlMillis);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public void setLookup(Function<UUID, Optional<String>> lookup) {
        this.lookup = lookup == null ? uuid -> Optional.empty() : lookup;
    }

    public Optional<String> resolve(UUID minecraftUuid) {
        if (minecraftUuid == null) {
            return Optional.empty();
        }
        long now = clock.getAsLong();
        synchronized (cache) {
            CacheEntry cached = cache.get(minecraftUuid);
            if (cached != null && now < cached.expiresAtMillis()) {
                if (cached.isNegative()) {
                    return Optional.empty();
                }
                if (!cached.username().isBlank()
                        && !LinkedChatFormatter.isSnowflake(cached.username())) {
                    return Optional.of(cached.username());
                }
            }
        }
        try {
            Optional<String> resolved = lookup.apply(minecraftUuid);
            Optional<String> safe =
                    resolved == null
                            ? Optional.empty()
                            : resolved.map(String::strip)
                                    .filter(
                                            s ->
                                                    !s.isBlank()
                                                            && !LinkedChatFormatter.isSnowflake(s));
            long after = clock.getAsLong();
            synchronized (cache) {
                if (safe.isPresent()) {
                    if (ttlMillis > 0L) {
                        cache.put(minecraftUuid, new CacheEntry(safe.get(), after + ttlMillis));
                    }
                } else if (ttlMillis > 0L) {
                    cache.put(minecraftUuid, new CacheEntry(null, after + NEGATIVE_TTL_MILLIS));
                }
            }
            return safe;
        } catch (RuntimeException ex) {
            logger.fine("discord username resolve failed: " + ex.getMessage());
            return Optional.empty();
        }
    }

    public void put(UUID minecraftUuid, String username) {
        if (minecraftUuid == null || username == null) {
            return;
        }
        String clean = username.strip();
        if (clean.isBlank() || LinkedChatFormatter.isSnowflake(clean) || ttlMillis <= 0L) {
            return;
        }
        long expires = clock.getAsLong() + ttlMillis;
        synchronized (cache) {
            cache.put(minecraftUuid, new CacheEntry(clean, expires));
        }
    }

    public void invalidate(UUID minecraftUuid) {
        if (minecraftUuid != null) {
            synchronized (cache) {
                cache.remove(minecraftUuid);
            }
        }
    }
}
