package dev.fugu.discord.hub.identity;

import dev.fugu.api.map.FuguIdentityLookupService;
import dev.fugu.contracts.ids.PersonId;
import dev.fugu.contracts.ids.PrincipalId;
import dev.fugu.discord.hub.link.DiscordLinkSource;
import dev.fugu.discord.hub.presence.PresenceBridge;
import dev.fugu.identity.IdentityRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Fail-closed {@link FuguIdentityLookupService} implementation backed by {@link IdentityRegistry},
 * live {@link DiscordLinkSource}, DiscordSRV reverse lookup, guild membership, and MC ban status.
 */
public final class DiscordHubIdentityLookupService implements FuguIdentityLookupService {
    public static final int MAX_TRACKED_MC_UUIDS = 1024;
    private static final Pattern DISCORD_SNOWFLAKE = Pattern.compile("^\\d{17,20}$");
    private static final Pattern NON_NAME_SNOWFLAKE = Pattern.compile("^\\d{17,20}$");

    private final IdentityRegistry registry;
    private final Supplier<DiscordLinkSource> linkSourceSupplier;
    private final Function<String, Optional<Boolean>> guildMembershipCheck;
    private final Function<String, Optional<UUID>> discordToMcLookup;
    private final Function<String, Optional<String>> discordNameLookup;
    private final Predicate<UUID> mcBanCheck;
    private final Function<UUID, Optional<String>> mcNameLookup;
    private final LongSupplier clock;
    private final Logger logger;

    private final CopyOnWriteArrayList<IdentityRevocationListener> revocationListeners =
            new CopyOnWriteArrayList<>();
    private final Object trackedLock = new Object();
    private final Map<UUID, Boolean> trackedMcUuids =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<UUID, Boolean> eldest) {
                    return size() > MAX_TRACKED_MC_UUIDS;
                }
            };
    private volatile Consumer<UUID> nonBannedObserver;

    public DiscordHubIdentityLookupService(
            IdentityRegistry registry,
            Supplier<DiscordLinkSource> linkSourceSupplier,
            Function<String, Optional<Boolean>> guildMembershipCheck,
            Function<String, Optional<UUID>> discordToMcLookup,
            Function<String, Optional<String>> discordNameLookup,
            Predicate<UUID> mcBanCheck,
            Function<UUID, Optional<String>> mcNameLookup,
            LongSupplier clock,
            Logger logger) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.linkSourceSupplier =
                linkSourceSupplier == null ? () -> null : linkSourceSupplier;
        this.guildMembershipCheck =
                Objects.requireNonNull(guildMembershipCheck, "guildMembershipCheck");
        this.discordToMcLookup =
                discordToMcLookup == null ? id -> Optional.empty() : discordToMcLookup;
        this.discordNameLookup =
                discordNameLookup == null ? id -> Optional.empty() : discordNameLookup;
        this.mcBanCheck = Objects.requireNonNull(mcBanCheck, "mcBanCheck");
        this.mcNameLookup = mcNameLookup == null ? uuid -> Optional.empty() : mcNameLookup;
        this.clock = clock == null ? System::currentTimeMillis : clock;
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public void setNonBannedObserver(Consumer<UUID> observer) {
        this.nonBannedObserver = observer;
    }

    @Override
    public MinecraftIdentityResolution resolveMinecraftByDiscordId(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return unlinked(Optional.empty(), "blank_discord_id");
        }
        String id = discordUserId.strip();
        if (!isValidDiscordSnowflake(id)) {
            return unlinked(Optional.empty(), "invalid_discord_id");
        }

        final Optional<Boolean> membership;
        try {
            membership = guildMembershipCheck.apply(id);
        } catch (RuntimeException ex) {
            logger.warning(
                    "Guild membership check failed for discord="
                            + PresenceBridge.maskDiscordId(id)
                            + " cause="
                            + ex.getClass().getSimpleName());
            return unavailable(id, "guild_check_exception");
        }
        if (membership == null || membership.isEmpty()) {
            return unavailable(id, "guild_unavailable");
        }
        if (!membership.get()) {
            return new MinecraftIdentityResolution(
                    IdentityLookupStatus.NOT_IN_GUILD,
                    Optional.empty(),
                    Optional.empty(),
                    Optional.of(id),
                    Optional.empty(),
                    "not_in_guild");
        }

        try {
            Optional<PersonId> discordPersonOpt =
                    registry.resolve(LinkIdentityAdopter.discordPrincipal(id));
            DiscordLinkSource linkSource = linkSourceSupplier.get();
            Optional<UUID> reverseUuid = safeNullableOptional(discordToMcLookup.apply(id));

            if (discordPersonOpt.isPresent()) {
                PersonId personId = discordPersonOpt.get();
                List<PrincipalId> principals = registry.findActivePrincipals(personId);
                List<UUID> mcUuids = new ArrayList<>();
                for (PrincipalId principal : principals) {
                    String value = principal == null ? null : principal.value();
                    if (value == null) {
                        continue;
                    }
                    if (value.startsWith("mc:")) {
                        Optional<UUID> parsed = parseMcPrincipalUuid(value);
                        if (parsed.isEmpty()) {
                            return conflict(Optional.empty(), id, "malformed_mc_principal");
                        }
                        mcUuids.add(parsed.get());
                    } else if (value.startsWith("discord:")) {
                        String otherDiscord = value.substring("discord:".length()).strip();
                        if (!otherDiscord.equals(id)) {
                            return conflict(Optional.empty(), id, "multiple_discord_principals");
                        }
                    }
                }

                if (mcUuids.size() >= 2) {
                    return conflict(Optional.empty(), id, "multiple_mc_principals");
                }
                if (mcUuids.size() == 1) {
                    UUID mcUuid = mcUuids.get(0);
                    Optional<String> sourceDiscordId = readLinkSourceDiscordId(linkSource, mcUuid);
                    if (sourceDiscordId.isPresent() && !sourceDiscordId.get().equals(id)) {
                        return conflict(Optional.of(mcUuid), id, "link_source_discord_mismatch");
                    }
                    if (reverseUuid.isPresent() && !reverseUuid.get().equals(mcUuid)) {
                        return conflict(Optional.of(mcUuid), id, "discordsrv_uuid_mismatch");
                    }
                    if (sourceDiscordId.isEmpty() && reverseUuid.isEmpty()) {
                        if (linkSource == null) {
                            return unavailable(id, "link_source_unavailable");
                        }
                        return unlinked(Optional.of(id), "unlinked_stale_registry");
                    }
                    return finalizeLinkedOrBanned(mcUuid, id);
                }

                // discord:<id> is bound to personId, but no mc:* principal yet.
                if (reverseUuid.isEmpty()) {
                    return unlinked(Optional.of(id), "no_mc_principal");
                }
                UUID mcUuid = reverseUuid.get();
                Optional<PersonId> mcPersonOpt =
                        registry.resolve(LinkIdentityAdopter.mcPrincipal(mcUuid));
                if (mcPersonOpt.isPresent() && !mcPersonOpt.get().equals(personId)) {
                    return conflict(Optional.of(mcUuid), id, "mc_bound_to_other_person");
                }
                Optional<String> sourceDiscordId = readLinkSourceDiscordId(linkSource, mcUuid);
                if (sourceDiscordId.isPresent() && !sourceDiscordId.get().equals(id)) {
                    return conflict(Optional.of(mcUuid), id, "link_source_discord_mismatch");
                }
                return finalizeLinkedOrBanned(mcUuid, id);
            }

            // discord:<id> is not registered in IdentityRegistry.
            if (reverseUuid.isEmpty()) {
                return unlinked(Optional.of(id), "not_linked");
            }
            UUID mcUuid = reverseUuid.get();
            Optional<String> sourceDiscordId = readLinkSourceDiscordId(linkSource, mcUuid);
            if (sourceDiscordId.isPresent() && !sourceDiscordId.get().equals(id)) {
                return conflict(Optional.of(mcUuid), id, "link_source_discord_mismatch");
            }
            Optional<PersonId> mcPersonOpt =
                    registry.resolve(LinkIdentityAdopter.mcPrincipal(mcUuid));
            if (mcPersonOpt.isPresent()) {
                return conflict(Optional.of(mcUuid), id, "mc_bound_to_other_person");
            }
            return finalizeLinkedOrBanned(mcUuid, id);
        } catch (RuntimeException ex) {
            logger.warning(
                    "Identity lookup failed for discord="
                            + PresenceBridge.maskDiscordId(id)
                            + " cause="
                            + ex.getClass().getSimpleName());
            return unavailable(id, "lookup_exception");
        }
    }

    @Override
    public Optional<String> resolveDiscordByMinecraftUuid(UUID mcUuid) {
        if (mcUuid == null) {
            return Optional.empty();
        }
        try {
            DiscordLinkSource linkSource = linkSourceSupplier.get();
            if (linkSource == null) {
                return Optional.empty();
            }
            Optional<String> direct = readLinkSourceDiscordId(linkSource, mcUuid);
            if (direct.isEmpty()) {
                return Optional.empty();
            }
            String discordId = direct.get();
            Optional<UUID> reverseUuid = safeNullableOptional(discordToMcLookup.apply(discordId));
            if (reverseUuid.isPresent() && !reverseUuid.get().equals(mcUuid)) {
                return Optional.empty();
            }
            Optional<PersonId> mcPersonOpt =
                    registry.resolve(LinkIdentityAdopter.mcPrincipal(mcUuid));
            Optional<PersonId> discordPersonOpt =
                    registry.resolve(LinkIdentityAdopter.discordPrincipal(discordId));
            if (mcPersonOpt.isPresent()
                    && discordPersonOpt.isPresent()
                    && !mcPersonOpt.get().equals(discordPersonOpt.get())) {
                return Optional.empty();
            }
            if (mcPersonOpt.isPresent()
                    && hasPrincipalConflict(
                            registry.findActivePrincipals(mcPersonOpt.get()), mcUuid, discordId)) {
                return Optional.empty();
            }
            if (discordPersonOpt.isPresent()
                    && (mcPersonOpt.isEmpty() || !discordPersonOpt.get().equals(mcPersonOpt.get()))
                    && hasPrincipalConflict(
                            registry.findActivePrincipals(discordPersonOpt.get()),
                            mcUuid,
                            discordId)) {
                return Optional.empty();
            }
            trackMcUuid(mcUuid);
            return Optional.of(discordId);
        } catch (RuntimeException ex) {
            logger.warning(
                    "Reverse Discord lookup failed for mc="
                            + mcUuid
                            + " cause="
                            + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /**
     * Internal revocation-only helper: prefers live {@link DiscordLinkSource}, falling back to
     * single-binding {@link IdentityRegistry} entries only when enriching revocation events.
     */
    public Optional<String> findDiscordIdForRevocation(UUID mcUuid) {
        if (mcUuid == null) {
            return Optional.empty();
        }
        try {
            DiscordLinkSource linkSource = linkSourceSupplier.get();
            Optional<String> direct = readLinkSourceDiscordId(linkSource, mcUuid);
            if (direct.isPresent()) {
                return direct;
            }
            Optional<PersonId> personOpt =
                    registry.resolve(LinkIdentityAdopter.mcPrincipal(mcUuid));
            if (personOpt.isEmpty()) {
                return Optional.empty();
            }
            List<PrincipalId> principals = registry.findActivePrincipals(personOpt.get());
            String foundDiscordId = null;
            for (PrincipalId principal : principals) {
                String value = principal == null ? null : principal.value();
                if (value == null || !value.startsWith("discord:")) {
                    continue;
                }
                String candidate = value.substring("discord:".length()).strip();
                if (!isValidDiscordSnowflake(candidate)) {
                    continue;
                }
                if (foundDiscordId != null && !foundDiscordId.equals(candidate)) {
                    return Optional.empty();
                }
                foundDiscordId = candidate;
            }
            return Optional.ofNullable(foundDiscordId);
        } catch (RuntimeException ex) {
            logger.warning(
                    "Revocation Discord lookup failed for mc="
                            + mcUuid
                            + " cause="
                            + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    @Override
    public boolean isGuildMember(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return false;
        }
        String id = discordUserId.strip();
        if (!isValidDiscordSnowflake(id)) {
            return false;
        }
        try {
            Optional<Boolean> member = guildMembershipCheck.apply(id);
            return member != null && member.isPresent() && Boolean.TRUE.equals(member.get());
        } catch (RuntimeException ex) {
            logger.warning(
                    "Guild membership check failed for discord="
                            + PresenceBridge.maskDiscordId(id)
                            + " cause="
                            + ex.getClass().getSimpleName());
            return false;
        }
    }

    @Override
    public boolean isMinecraftBanned(UUID mcUuid) {
        if (mcUuid == null) {
            return false;
        }
        try {
            boolean banned = mcBanCheck.test(mcUuid);
            if (!banned) {
                notifyNonBanned(mcUuid);
            }
            return banned;
        } catch (RuntimeException ex) {
            logger.warning(
                    "MC ban check failed (fail-closed) for mc="
                            + mcUuid
                            + " cause="
                            + ex.getClass().getSimpleName());
            return true;
        }
    }

    @Override
    public void addRevocationListener(IdentityRevocationListener listener) {
        if (listener != null) {
            revocationListeners.addIfAbsent(listener);
        }
    }

    @Override
    public void removeRevocationListener(IdentityRevocationListener listener) {
        if (listener != null) {
            revocationListeners.remove(listener);
        }
    }

    public void fireRevocation(
            Optional<UUID> mcUuid, Optional<String> discordId, IdentityRevocationReason reason) {
        Objects.requireNonNull(reason, "reason");
        Optional<UUID> safeMc = mcUuid == null ? Optional.empty() : mcUuid;
        Optional<String> safeDiscord =
                discordId == null
                        ? Optional.empty()
                        : discordId.map(String::strip).filter(s -> !s.isEmpty());
        long occurredAtMs = clock.getAsLong();
        for (IdentityRevocationListener listener : revocationListeners) {
            try {
                listener.onIdentityRevoked(safeMc, safeDiscord, reason, occurredAtMs);
            } catch (RuntimeException ex) {
                logger.warning(
                        "Identity revocation listener failed reason="
                                + reason
                                + " mc="
                                + safeMc.map(UUID::toString).orElse("-")
                                + " discord="
                                + safeDiscord.map(PresenceBridge::maskDiscordId).orElse("-")
                                + " cause="
                                + ex.getClass().getSimpleName());
            }
        }
    }

    public Set<UUID> trackedMcUuids() {
        synchronized (trackedLock) {
            return Set.copyOf(trackedMcUuids.keySet());
        }
    }

    public void trackMcUuid(UUID mcUuid) {
        if (mcUuid == null) {
            return;
        }
        synchronized (trackedLock) {
            trackedMcUuids.put(mcUuid, Boolean.TRUE);
        }
    }

    public Optional<UUID> findMinecraftUuidForRevocation(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        String id = discordUserId.strip();
        if (!isValidDiscordSnowflake(id)) {
            return Optional.empty();
        }
        try {
            Optional<UUID> direct = safeNullableOptional(discordToMcLookup.apply(id));
            if (direct.isPresent()) {
                return direct;
            }
        } catch (RuntimeException ex) {
            logger.fine(
                    "Revocation MC lookup via DiscordSRV failed for discord="
                            + PresenceBridge.maskDiscordId(id));
        }
        try {
            Optional<PersonId> personOpt =
                    registry.resolve(LinkIdentityAdopter.discordPrincipal(id));
            if (personOpt.isEmpty()) {
                return Optional.empty();
            }
            List<PrincipalId> principals = registry.findActivePrincipals(personOpt.get());
            UUID found = null;
            for (PrincipalId principal : principals) {
                String value = principal == null ? null : principal.value();
                if (value == null || !value.startsWith("mc:")) {
                    continue;
                }
                Optional<UUID> parsed = parseMcPrincipalUuid(value);
                if (parsed.isEmpty()) {
                    return Optional.empty();
                }
                if (found != null && !found.equals(parsed.get())) {
                    return Optional.empty();
                }
                found = parsed.get();
            }
            return Optional.ofNullable(found);
        } catch (RuntimeException ex) {
            logger.fine(
                    "Revocation MC lookup via registry failed for discord="
                            + PresenceBridge.maskDiscordId(id));
            return Optional.empty();
        }
    }

    private MinecraftIdentityResolution finalizeLinkedOrBanned(UUID mcUuid, String discordId) {
        trackMcUuid(mcUuid);
        if (isMinecraftBanned(mcUuid)) {
            return new MinecraftIdentityResolution(
                    IdentityLookupStatus.BANNED,
                    Optional.of(mcUuid),
                    Optional.empty(),
                    Optional.of(discordId),
                    Optional.empty(),
                    "mc_banned");
        }
        Optional<String> mcName = safeMcName(mcUuid);
        Optional<String> discordName = safeDiscordName(discordId);
        return new MinecraftIdentityResolution(
                IdentityLookupStatus.LINKED,
                Optional.of(mcUuid),
                mcName,
                Optional.of(discordId),
                discordName,
                "linked");
    }

    private void notifyNonBanned(UUID mcUuid) {
        Consumer<UUID> observer = this.nonBannedObserver;
        if (observer != null) {
            try {
                observer.accept(mcUuid);
            } catch (RuntimeException ignored) {
                // Non-critical hint.
            }
        }
    }

    private static boolean hasPrincipalConflict(
            List<PrincipalId> principals, UUID expectedMcUuid, String expectedDiscordId) {
        for (PrincipalId principal : principals) {
            String value = principal == null ? null : principal.value();
            if (value == null) {
                continue;
            }
            if (value.startsWith("mc:")) {
                Optional<UUID> parsed = parseMcPrincipalUuid(value);
                if (parsed.isEmpty() || !parsed.get().equals(expectedMcUuid)) {
                    return true;
                }
            } else if (value.startsWith("discord:")) {
                String otherDiscord = value.substring("discord:".length()).strip();
                if (!isValidDiscordSnowflake(otherDiscord)
                        || !otherDiscord.equals(expectedDiscordId)) {
                    return true;
                }
            }
        }
        return false;
    }

    private Optional<String> safeMcName(UUID mcUuid) {
        try {
            return safeNullableOptional(mcNameLookup.apply(mcUuid))
                    .map(String::strip)
                    .filter(s -> !s.isEmpty());
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private Optional<String> safeDiscordName(String discordId) {
        try {
            return safeNullableOptional(discordNameLookup.apply(discordId))
                    .map(String::strip)
                    .filter(s -> !s.isEmpty() && !NON_NAME_SNOWFLAKE.matcher(s).matches());
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private Optional<String> readLinkSourceDiscordId(DiscordLinkSource linkSource, UUID mcUuid) {
        if (linkSource == null || mcUuid == null) {
            return Optional.empty();
        }
        return safeNullableOptional(linkSource.discordId(mcUuid))
                .map(String::strip)
                .filter(DiscordHubIdentityLookupService::isValidDiscordSnowflake);
    }

    private static Optional<UUID> parseMcPrincipalUuid(String principalValue) {
        try {
            return Optional.of(UUID.fromString(principalValue.substring("mc:".length()).strip()));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private static <T> Optional<T> safeNullableOptional(Optional<T> opt) {
        return opt == null ? Optional.empty() : opt;
    }

    static boolean isValidDiscordSnowflake(String id) {
        if (id == null) {
            return false;
        }
        String trimmed = id.strip();
        if (!DISCORD_SNOWFLAKE.matcher(trimmed).matches()) {
            return false;
        }
        try {
            Long.parseUnsignedLong(trimmed);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static MinecraftIdentityResolution unlinked(
            Optional<String> discordId, String detail) {
        return new MinecraftIdentityResolution(
                IdentityLookupStatus.UNLINKED,
                Optional.empty(),
                Optional.empty(),
                discordId,
                Optional.empty(),
                detail);
    }

    private static MinecraftIdentityResolution conflict(
            Optional<UUID> mcUuid, String discordId, String detail) {
        return new MinecraftIdentityResolution(
                IdentityLookupStatus.CONFLICT,
                mcUuid,
                Optional.empty(),
                Optional.of(discordId),
                Optional.empty(),
                detail);
    }

    private static MinecraftIdentityResolution unavailable(String discordId, String detail) {
        return new MinecraftIdentityResolution(
                IdentityLookupStatus.UNAVAILABLE,
                Optional.empty(),
                Optional.empty(),
                Optional.of(discordId),
                Optional.empty(),
                detail);
    }
}
