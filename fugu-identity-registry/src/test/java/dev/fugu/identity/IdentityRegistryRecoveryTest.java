package dev.fugu.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.PersonId;
import dev.fugu.contracts.ids.PrincipalId;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-134: operator conflict recovery on a real temporary SQLite database. */
final class IdentityRegistryRecoveryTest {
    @TempDir Path tempDir;

    @Test
    void unbindRemovesBindingAndAllowsAdoptAgain() {
        try (IdentityRegistry registry = new IdentityRegistry(tempDir.resolve("unbind.db"))) {
            PrincipalId mc = new PrincipalId("mc:11111111-1111-1111-1111-111111111111");
            assertEquals(FuguErrorCode.OK, registry.bind(mc, new PersonId("person-a")));
            assertTrue(registry.findByPrincipal(mc.value()).isPresent());

            assertEquals(1, registry.unbind(mc.value()));
            assertTrue(registry.findByPrincipal(mc.value()).isEmpty());
            assertEquals(0, registry.unbind(mc.value()));

            // Re-adopt after unbind must not hit the tombstone path.
            assertEquals(FuguErrorCode.OK, registry.bind(mc, new PersonId("person-b")));
            assertEquals("person-b", registry.resolve(mc).orElseThrow().value());
            assertEquals(
                    List.of(mc.value()),
                    registry.auditForPerson("person-a").stream()
                            .map(IdentityRegistry.AuditEntry::principalId)
                            .toList());
        }
    }

    @Test
    void rebindCreatesMovesAndKeepsIdempotentState() {
        try (IdentityRegistry registry = new IdentityRegistry(tempDir.resolve("rebind.db"))) {
            PrincipalId discord = new PrincipalId("discord:424242000000000001");
            IdentityRegistry.RebindResult created =
                    registry.rebind(discord.value(), "person-new");
            assertEquals(IdentityRegistry.RebindStatus.CREATED, created.status());
            assertTrue(created.changed());
            assertEquals("person-new", registry.findByPrincipal(discord.value()).orElseThrow());

            IdentityRegistry.RebindResult unchanged =
                    registry.rebind(discord.value(), "person-new");
            assertEquals(IdentityRegistry.RebindStatus.UNCHANGED, unchanged.status());
            assertFalse(unchanged.changed());

            IdentityRegistry.RebindResult moved = registry.rebind(discord.value(), "person-other");
            assertEquals(IdentityRegistry.RebindStatus.REBOUND, moved.status());
            assertEquals("person-new", moved.previousPersonId());
            assertEquals("person-other", moved.personId());

            assertEquals(
                    IdentityRegistry.RebindStatus.INVALID,
                    registry.rebind(" ", "person-other").status());
        }
    }

    @Test
    void tombstoneReleasesEveryPrincipalAndWritesAudit() {
        try (IdentityRegistry registry = new IdentityRegistry(tempDir.resolve("tombstone.db"))) {
            PrincipalId mc = new PrincipalId("mc:22222222-2222-2222-2222-222222222222");
            PrincipalId discord = new PrincipalId("discord:777777000000000001");
            PersonId person = new PersonId("person-conflict");
            registry.bind(mc, person);
            registry.bind(discord, person);
            assertEquals(
                    List.of("discord:777777000000000001", mc.value()),
                    registry.listPrincipals("person-conflict"));

            assertEquals(2, registry.tombstone("person-conflict"));
            assertTrue(registry.listPrincipals("person-conflict").isEmpty());
            assertEquals(0, registry.tombstone("person-conflict"));

            List<IdentityRegistry.AuditEntry> audit = registry.auditForPerson("person-conflict");
            assertEquals(2, audit.size());
            assertTrue(audit.stream().allMatch(e -> e.action().equals("tombstone")));

            // Both accounts can be linked to a fresh person afterwards.
            PersonId fresh = new PersonId("person-fresh");
            assertEquals(FuguErrorCode.OK, registry.bind(mc, fresh));
            assertEquals(FuguErrorCode.OK, registry.bind(discord, fresh));
            assertEquals(fresh.value(), registry.resolve(discord).orElseThrow().value());
        }
    }

    @Test
    void rejectsInvalidPrincipalsAndPersonIdsWithoutModifyingDb() {
        try (IdentityRegistry registry = new IdentityRegistry(tempDir.resolve("invalid.db"))) {
            String validMc = "mc:33333333-3333-3333-3333-333333333333";
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(new PrincipalId(validMc), new PersonId("person-valid")));
            long beforeRev = registry.revision();

            for (String badPrincipal :
                    List.of(
                            "mc:not-a-uuid",
                            "mc:1-2-3-4-5",
                            "mc: 33333333-3333-3333-3333-333333333333",
                            " mc:33333333-3333-3333-3333-333333333333",
                            "discord:abc",
                            "discord:1234567890123456",
                            "discord:123456789012345678901",
                            "other:12345")) {
                assertEquals(
                        IdentityRegistry.RebindStatus.INVALID,
                        registry.rebind(badPrincipal, "person-other").status(),
                        badPrincipal);
                assertEquals(0, registry.unbind(badPrincipal), badPrincipal);
                assertTrue(registry.findByPrincipal(badPrincipal).isEmpty(), badPrincipal);
            }

            String tooLong = "a".repeat(65);
            for (String badPerson :
                    List.of(tooLong, "person bad", " person-a", "person-a\n", "person$1", " ")) {
                assertEquals(
                        IdentityRegistry.RebindStatus.INVALID,
                        registry.rebind(validMc, badPerson).status(),
                        badPerson);
                assertEquals(0, registry.tombstone(badPerson), badPerson);
            }

            assertEquals(beforeRev, registry.revision());
            assertEquals("person-valid", registry.findByPrincipal(validMc).orElseThrow());
            assertTrue(registry.auditForPerson("person-valid").isEmpty());
        }
    }

    @Test
    void normalizesUppercaseUuidAndAcceptsSnowflakeAndPersonBounds() {
        try (IdentityRegistry registry = new IdentityRegistry(tempDir.resolve("normalize.db"))) {
            String upperMc = "mc:44444444-4444-4444-4444-44444444444A";
            String lowerMc = "mc:44444444-4444-4444-4444-44444444444a";
            String maxPerson = "p".repeat(64);

            IdentityRegistry.RebindResult mcRes = registry.rebind(upperMc, maxPerson);
            assertEquals(IdentityRegistry.RebindStatus.CREATED, mcRes.status());
            assertEquals(lowerMc, mcRes.principal());
            assertEquals(maxPerson, registry.findByPrincipal(upperMc).orElseThrow());

            String sf17 = "discord:12345678901234567";
            String sf20 = "discord:12345678901234567890";
            assertEquals(
                    IdentityRegistry.RebindStatus.CREATED,
                    registry.rebind(sf17, "person_1.a:b-c").status());
            assertEquals(
                    IdentityRegistry.RebindStatus.CREATED,
                    registry.rebind(sf20, "person_1.a:b-c").status());
            assertEquals(2, registry.tombstone("person_1.a:b-c"));
        }
    }
}
