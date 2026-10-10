package dev.fugu.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.PersonId;
import dev.fugu.contracts.ids.PrincipalId;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IdentityRegistryTest {
    @TempDir
    Path tempDir;

    @Test
    void bindsAndResolvesPerson() {
        try (IdentityRegistry registry = new IdentityRegistry(tempDir.resolve("id.db"))) {
            long before = registry.revision();
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(new PrincipalId("mc:uuid-1"), new PersonId("person-1")));
            assertTrue(registry.revision() > before);
            assertEquals(
                    "person-1",
                    registry.resolve(new PrincipalId("mc:uuid-1")).orElseThrow().value());
            assertEquals(
                    FuguErrorCode.IDEMPOTENCY_CONFLICT,
                    registry.bind(new PrincipalId("mc:uuid-1"), new PersonId("person-2")));
        }
    }
}
