package dev.fugu.api.map;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Discord-linked identity lookup SPI (pure Java, no Bukkit/Paper types).
 *
 * <p>Resolves Minecraft identities against the linked Discord account/guild state and notifies
 * registered listeners immediately when a link is revoked (unlink, guild leave, ban, or a
 * conflicting kick) so map/stream consumers can drop stale visibility grants at once.
 */
public interface FuguIdentityLookupService {

    enum IdentityLookupStatus {
        LINKED,
        UNLINKED,
        CONFLICT,
        TOMBSTONED,
        NOT_IN_GUILD,
        BANNED,
        UNAVAILABLE
    }

    record MinecraftIdentityResolution(
            IdentityLookupStatus status,
            Optional<UUID> mcUuid,
            Optional<String> mcName,
            Optional<String> discordId,
            Optional<String> discordName,
            String detail) {
        public MinecraftIdentityResolution {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(mcUuid, "mcUuid");
            Objects.requireNonNull(mcName, "mcName");
            Objects.requireNonNull(discordId, "discordId");
            Objects.requireNonNull(discordName, "discordName");
            Objects.requireNonNull(detail, "detail");
        }
    }

    enum IdentityRevocationReason {
        UNLINKED,
        GUILD_LEFT,
        BANNED,
        KICKED_CONFLICT
    }

    @FunctionalInterface
    interface IdentityRevocationListener {
        void onIdentityRevoked(
                Optional<UUID> mcUuid,
                Optional<String> discordId,
                IdentityRevocationReason reason,
                long occurredAtMs);
    }

    MinecraftIdentityResolution resolveMinecraftByDiscordId(String discordUserId);

    Optional<String> resolveDiscordByMinecraftUuid(UUID mcUuid);

    boolean isGuildMember(String discordUserId);

    boolean isMinecraftBanned(UUID mcUuid);

    void addRevocationListener(IdentityRevocationListener listener);

    void removeRevocationListener(IdentityRevocationListener listener);
}
