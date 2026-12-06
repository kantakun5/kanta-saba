package dev.fugu.discord.hub.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.ids.PersonId;
import dev.fugu.contracts.ids.PrincipalId;
import dev.fugu.identity.IdentityRegistry;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-134: /fugudiscord identity inspect/unbind/rebind/resolve against a real registry. */
class IdentityCommandTest {
    @TempDir Path temp;

    private IdentityRegistry registry;
    private IdentityCommand command;
    private final UUID mc = UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");

    @BeforeEach
    void setUp() {
        registry = new IdentityRegistry(temp.resolve("identity.db"));
        command =
                new IdentityCommand(
                        registry,
                        name -> "Alice".equalsIgnoreCase(name) ? Optional.of(mc) : Optional.empty());
    }

    @AfterEach
    void tearDown() {
        registry.close();
    }

    @Test
    void requiresAdmin() {
        IdentityCommand.Outcome outcome = command.execute(new String[] {"inspect", "mc:" + mc}, false);
        assertFalse(outcome.ok());
        assertEquals(java.util.List.of(IdentityCommand.ADMIN_ONLY), outcome.lines());
    }

    @Test
    void inspectReportsBindingAndSiblings() {
        String discordPrincipal = "discord:999000000000000001";
        registry.bind(new PrincipalId("mc:" + mc), new PersonId("person-1"));
        registry.bind(new PrincipalId(discordPrincipal), new PersonId("person-1"));

        IdentityCommand.Outcome outcome = command.execute(new String[] {"inspect", "Alice"}, true);

        assertTrue(outcome.ok());
        assertTrue(outcome.lines().contains("対象: mc:" + mc));
        assertTrue(outcome.lines().contains("personId: person-1"));
        assertTrue(
                outcome.lines().stream()
                        .anyMatch(
                                line ->
                                        line.contains("mc:" + mc)
                                                && line.contains(discordPrincipal)
                                                && line.startsWith("同じ person")));
    }

    @Test
    void unbindThenAdoptSucceeds() {
        String discordId = "123000000000000001";
        registry.bind(new PrincipalId("mc:" + mc), new PersonId("person-old"));
        registry.bind(new PrincipalId("discord:" + discordId), new PersonId("person-other"));

        IdentityCommand.Outcome outcome =
                command.execute(new String[] {"unbind", "mc:" + mc}, true);
        assertTrue(outcome.ok());
        assertTrue(registry.findByPrincipal("mc:" + mc).isEmpty());

        LinkIdentityAdopter adopter = new LinkIdentityAdopter(registry, Logger.getLogger("test"));
        LinkIdentityAdopter.Result adopted = adopter.adopt(mc, Optional.of(discordId));
        assertEquals(LinkIdentityAdopter.Outcome.ADOPTED, adopted.outcome());
        assertEquals("person-other", adopted.personId().value());
    }

    @Test
    void rebindMovesPrincipal() {
        String discordPrincipal = "discord:555000000000000001";
        registry.bind(new PrincipalId(discordPrincipal), new PersonId("person-a"));

        IdentityCommand.Outcome outcome =
                command.execute(new String[] {"rebind", discordPrincipal, "person-b"}, true);

        assertTrue(outcome.ok());
        assertEquals("person-b", registry.findByPrincipal(discordPrincipal).orElseThrow());
        assertEquals(java.util.List.of(discordPrincipal), registry.listPrincipals("person-b"));
    }

    @Test
    void resolveUnbindsMinecraftConflictAndAllowsRelink() {
        String discordId = "777000000000000001";
        String discordPrincipal = "discord:" + discordId;
        registry.bind(new PrincipalId("mc:" + mc), new PersonId("person-mc"));
        registry.bind(new PrincipalId(discordPrincipal), new PersonId("person-dc"));

        IdentityCommand.Outcome outcome = command.execute(new String[] {"resolve", mc.toString()}, true);

        assertTrue(outcome.ok());
        assertTrue(registry.findByPrincipal("mc:" + mc).isEmpty());
        assertEquals("person-dc", registry.findByPrincipal(discordPrincipal).orElseThrow());

        LinkIdentityAdopter adopter = new LinkIdentityAdopter(registry, Logger.getLogger("test"));
        LinkIdentityAdopter.Result adopted = adopter.adopt(mc, Optional.of(discordId));
        assertEquals(LinkIdentityAdopter.Outcome.ADOPTED, adopted.outcome());
        assertEquals(
                "person-dc",
                registry.findByPrincipal("mc:" + mc).orElseThrow());
    }

    @Test
    void resolveRejectsDiscordPrincipal() {
        IdentityCommand.Outcome outcome =
                command.execute(new String[] {"resolve", "discord:123000000000000001"}, true);
        assertFalse(outcome.ok());
    }

    @Test
    void rejectsInvalidUuidSnowflakeAndPersonIdWithoutTouchingDb() {
        String mcPrincipal = "mc:" + mc;
        registry.bind(new PrincipalId(mcPrincipal), new PersonId("person-existing"));
        long beforeRev = registry.revision();

        IdentityCommand.Outcome badMc =
                command.execute(new String[] {"rebind", "mc:not-a-uuid", "person-new"}, true);
        assertFalse(badMc.ok());
        assertTrue(badMc.lines().get(0).contains("UUID"));

        IdentityCommand.Outcome badDiscord =
                command.execute(new String[] {"rebind", "discord:abc", "person-new"}, true);
        assertFalse(badDiscord.ok());
        assertTrue(badDiscord.lines().get(0).contains("Discord ID"));

        IdentityCommand.Outcome shortDiscord =
                command.execute(new String[] {"rebind", "discord:12345", "person-new"}, true);
        assertFalse(shortDiscord.ok());
        assertTrue(shortDiscord.lines().get(0).contains("Discord ID"));

        String tooLongPersonId = "a".repeat(65);
        IdentityCommand.Outcome longPerson =
                command.execute(new String[] {"rebind", mcPrincipal, tooLongPersonId}, true);
        assertFalse(longPerson.ok());
        assertTrue(longPerson.lines().get(0).contains("personId"));

        IdentityCommand.Outcome spacePerson =
                command.execute(new String[] {"rebind", mcPrincipal, "person with space"}, true);
        assertFalse(spacePerson.ok());
        assertTrue(spacePerson.lines().get(0).contains("personId"));

        IdentityCommand.Outcome badInspect =
                command.execute(new String[] {"inspect", "mc:not-a-uuid"}, true);
        assertFalse(badInspect.ok());
        IdentityCommand.Outcome badUnbind =
                command.execute(new String[] {"unbind", "discord:abc"}, true);
        assertFalse(badUnbind.ok());
        IdentityCommand.Outcome badResolve =
                command.execute(new String[] {"resolve", "mc:not-a-uuid"}, true);
        assertFalse(badResolve.ok());

        assertEquals(beforeRev, registry.revision());
        assertEquals("person-existing", registry.findByPrincipal(mcPrincipal).orElseThrow());
        assertTrue(registry.listPrincipals("person-new").isEmpty());
        assertTrue(registry.listPrincipals(tooLongPersonId).isEmpty());
    }
}
