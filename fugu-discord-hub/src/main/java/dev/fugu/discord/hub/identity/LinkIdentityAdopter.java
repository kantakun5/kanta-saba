package dev.fugu.discord.hub.identity;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.PersonId;
import dev.fugu.contracts.ids.PrincipalId;
import dev.fugu.identity.IdentityRegistry;
import dev.fugu.discord.hub.presence.PresenceBridge;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Adopts DiscordSRV-verified MC↔Discord link into the identity registry as one active person_id.
 *
 * <p>Does not copy DiscordSRV's link database; only writes principal→person correlation.
 */
public final class LinkIdentityAdopter {
    public enum Outcome {
        NOT_LINKED,
        ADOPTED,
        ALREADY_BOUND,
        CONFLICT,
        ERROR
    }

    public record Result(Outcome outcome, PersonId personId, long revision, String detail) {}

    private final IdentityRegistry registry;
    private final Logger logger;

    public LinkIdentityAdopter(IdentityRegistry registry, Logger logger) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public static PrincipalId mcPrincipal(UUID minecraftUuid) {
        return new PrincipalId("mc:" + minecraftUuid);
    }

    public static PrincipalId discordPrincipal(String discordUserId) {
        return new PrincipalId("discord:" + discordUserId);
    }

    public Result adopt(UUID minecraftUuid, Optional<String> discordUserId) {
        if (discordUserId.isEmpty() || discordUserId.get().isBlank()) {
            return new Result(Outcome.NOT_LINKED, null, registry.revision(), "no discord link");
        }
        String discordId = discordUserId.get().trim();
        PrincipalId mc = mcPrincipal(minecraftUuid);
        PrincipalId discord = discordPrincipal(discordId);
        try {
            Optional<PersonId> mcPerson = registry.resolve(mc);
            Optional<PersonId> discordPerson = registry.resolve(discord);

            if (mcPerson.isPresent() && discordPerson.isPresent()) {
                if (mcPerson.get().value().equals(discordPerson.get().value())) {
                    return new Result(
                            Outcome.ALREADY_BOUND,
                            mcPerson.get(),
                            registry.revision(),
                            "both bound");
                }
                logger.warning(
                        "identity CONFLICT mc="
                                + minecraftUuid
                                + " discord="
                                + PresenceBridge.maskDiscordId(discordId)
                                + " persons="
                                + mcPerson.get().value()
                                + "/"
                                + discordPerson.get().value());
                return new Result(
                        Outcome.CONFLICT,
                        null,
                        registry.revision(),
                        "mc and discord map to different person_id");
            }

            PersonId person;
            if (mcPerson.isPresent()) {
                person = mcPerson.get();
            } else if (discordPerson.isPresent()) {
                person = discordPerson.get();
            } else {
                person = new PersonId("person-" + UUID.randomUUID());
            }

            FuguErrorCode mcBind = registry.bind(mc, person);
            if (mcBind == FuguErrorCode.IDEMPOTENCY_CONFLICT
                    || mcBind == FuguErrorCode.PERMISSION_DENIED) {
                return conflict(mcBind, "mc bind");
            }
            FuguErrorCode discordBind = registry.bind(discord, person);
            if (discordBind == FuguErrorCode.IDEMPOTENCY_CONFLICT
                    || discordBind == FuguErrorCode.PERMISSION_DENIED) {
                return conflict(discordBind, "discord bind");
            }
            if (mcBind != FuguErrorCode.OK || discordBind != FuguErrorCode.OK) {
                return new Result(
                        Outcome.ERROR,
                        null,
                        registry.revision(),
                        "unexpected bind codes mc=" + mcBind + " discord=" + discordBind);
            }

            logger.info(
                    "identity adopt person="
                            + person.value()
                            + " mc="
                            + minecraftUuid
                            + " discord="
                            + PresenceBridge.maskDiscordId(discordId)
                            + " revision="
                            + registry.revision());
            return new Result(Outcome.ADOPTED, person, registry.revision(), "ok");
        } catch (RuntimeException ex) {
            logger.warning("identity adopt failed: " + ex.getMessage());
            return new Result(Outcome.ERROR, null, registry.revision(), ex.getMessage());
        }
    }

    public Optional<PersonId> resolveMinecraft(UUID minecraftUuid) {
        return registry.resolve(mcPrincipal(minecraftUuid));
    }

    public long revision() {
        return registry.revision();
    }

    private Result conflict(FuguErrorCode code, String where) {
        logger.warning("identity CONFLICT at " + where + " code=" + code);
        return new Result(Outcome.CONFLICT, null, registry.revision(), where + " " + code);
    }
}
