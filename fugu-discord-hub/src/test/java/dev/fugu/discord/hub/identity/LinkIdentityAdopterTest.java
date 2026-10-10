package dev.fugu.discord.hub.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.fugu.contracts.ids.PersonId;
import dev.fugu.contracts.ids.PrincipalId;
import dev.fugu.identity.IdentityRegistry;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LinkIdentityAdopterTest {
    @TempDir Path temp;

    @Test
    void adoptsBothPrincipalsToOnePerson() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id.db"))) {
            LinkIdentityAdopter adopter =
                    new LinkIdentityAdopter(registry, Logger.getLogger("test"));
            UUID mc = UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");
            LinkIdentityAdopter.Result r = adopter.adopt(mc, Optional.of("1234567890"));
            assertEquals(LinkIdentityAdopter.Outcome.ADOPTED, r.outcome());
            assertNotNull(r.personId());
            assertEquals(
                    r.personId().value(),
                    registry.resolve(new PrincipalId("mc:" + mc)).orElseThrow().value());
            assertEquals(
                    r.personId().value(),
                    registry.resolve(new PrincipalId("discord:1234567890")).orElseThrow().value());
            LinkIdentityAdopter.Result again = adopter.adopt(mc, Optional.of("1234567890"));
            assertEquals(LinkIdentityAdopter.Outcome.ALREADY_BOUND, again.outcome());
        }
    }

    @Test
    void conflictWhenPrincipalsAlreadyDifferentPersons() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id2.db"))) {
            registry.bind(new PrincipalId("mc:aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"), new PersonId("person-a"));
            registry.bind(new PrincipalId("discord:999"), new PersonId("person-b"));
            LinkIdentityAdopter adopter =
                    new LinkIdentityAdopter(registry, Logger.getLogger("test"));
            UUID mc = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
            LinkIdentityAdopter.Result r = adopter.adopt(mc, Optional.of("999"));
            assertEquals(LinkIdentityAdopter.Outcome.CONFLICT, r.outcome());
            assertNull(r.personId());
        }
    }

    @Test
    void notLinkedWhenDiscordMissing() {
        try (IdentityRegistry registry = new IdentityRegistry(temp.resolve("id3.db"))) {
            LinkIdentityAdopter adopter =
                    new LinkIdentityAdopter(registry, Logger.getLogger("test"));
            LinkIdentityAdopter.Result r =
                    adopter.adopt(UUID.randomUUID(), Optional.empty());
            assertEquals(LinkIdentityAdopter.Outcome.NOT_LINKED, r.outcome());
        }
    }
}
