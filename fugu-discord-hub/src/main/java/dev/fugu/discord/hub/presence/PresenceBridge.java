package dev.fugu.discord.hub.presence;

import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Short-lived Discord presence cache for TAB / status. Invisible is stored as OFFLINE (never guessed online).
 */
public final class PresenceBridge {
    public enum DiscordPresence {
        ONLINE,
        IDLE,
        DND,
        OFFLINE,
        UNKNOWN
    }

    public record Entry(
            UUID minecraftUuid, String discordId, DiscordPresence presence, long updatedAtMillis) {
        public String maskedDiscordId() {
            return maskDiscordId(discordId);
        }

        @Override
        public String toString() {
            return "Entry[minecraftUuid="
                    + minecraftUuid
                    + ", discordId="
                    + maskedDiscordId()
                    + ", presence="
                    + presence
                    + ", updatedAtMillis="
                    + updatedAtMillis
                    + "]";
        }
    }

    public static String maskDiscordId(String discordId) {
        if (discordId == null || discordId.isBlank()) {
            return "";
        }
        String trimmed = discordId.trim();
        if (trimmed.length() <= 8) {
            return "…";
        }
        return trimmed.substring(0, 4) + "…" + trimmed.substring(trimmed.length() - 4);
    }

    private final Map<UUID, Entry> byMinecraft = new ConcurrentHashMap<>();
    private final long ttlMillis;
    private final LongSupplier clock;

    public PresenceBridge(long ttlMillis) {
        this(ttlMillis, System::currentTimeMillis);
    }

    public PresenceBridge(long ttlMillis, LongSupplier clock) {
        this.ttlMillis = Math.max(5_000L, ttlMillis);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Poll/update path: never clobber a known status with UNKNOWN (JDA miss / cache cold).
     */
    public void putObserved(UUID minecraftUuid, String discordId, DiscordPresence presence) {
        Objects.requireNonNull(minecraftUuid, "minecraftUuid");
        Objects.requireNonNull(discordId, "discordId");
        DiscordPresence next = presence == null ? DiscordPresence.UNKNOWN : presence;
        if (next == DiscordPresence.UNKNOWN) {
            Entry existing = byMinecraft.get(minecraftUuid);
            if (existing != null
                    && existing.presence() != DiscordPresence.UNKNOWN
                    && clock.getAsLong() - existing.updatedAtMillis() <= ttlMillis) {
                // Refresh TTL of last known good status instead of wiping to unknown.
                byMinecraft.put(
                        minecraftUuid,
                        new Entry(
                                minecraftUuid,
                                existing.discordId(),
                                existing.presence(),
                                clock.getAsLong()));
                return;
            }
        }
        put(minecraftUuid, discordId, next);
    }

    public void put(UUID minecraftUuid, String discordId, DiscordPresence presence) {
        Objects.requireNonNull(minecraftUuid, "minecraftUuid");
        Objects.requireNonNull(discordId, "discordId");
        DiscordPresence safe = presence == null ? DiscordPresence.UNKNOWN : presence;
        byMinecraft.put(
                minecraftUuid,
                new Entry(minecraftUuid, discordId, safe, clock.getAsLong()));
    }

    public Optional<Entry> get(UUID minecraftUuid) {
        Entry entry = byMinecraft.get(minecraftUuid);
        if (entry == null) {
            return Optional.empty();
        }
        if (clock.getAsLong() - entry.updatedAtMillis() > ttlMillis) {
            byMinecraft.remove(minecraftUuid, entry);
            return Optional.empty();
        }
        return Optional.of(entry);
    }

    public void clear(UUID minecraftUuid) {
        byMinecraft.remove(minecraftUuid);
    }

    public Collection<Entry> snapshot() {
        long now = clock.getAsLong();
        byMinecraft
                .entrySet()
                .removeIf(e -> now - e.getValue().updatedAtMillis() > ttlMillis);
        return byMinecraft.values();
    }

    /** Map JDA/Discord raw status. Invisible must become OFFLINE (never ONLINE). */
    public static DiscordPresence normalize(DiscordPresence raw) {
        if (raw == null || raw == DiscordPresence.UNKNOWN) {
            return DiscordPresence.UNKNOWN;
        }
        if (raw == DiscordPresence.ONLINE
                || raw == DiscordPresence.IDLE
                || raw == DiscordPresence.DND
                || raw == DiscordPresence.OFFLINE) {
            return raw;
        }
        return DiscordPresence.OFFLINE;
    }

    public static DiscordPresence parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return DiscordPresence.UNKNOWN;
        }
        String key = raw.trim().toLowerCase();
        return switch (key) {
            case "online" -> DiscordPresence.ONLINE;
            case "idle" -> DiscordPresence.IDLE;
            case "dnd", "do_not_disturb" -> DiscordPresence.DND;
            case "offline", "invisible" -> DiscordPresence.OFFLINE;
            default -> DiscordPresence.UNKNOWN;
        };
    }
}
