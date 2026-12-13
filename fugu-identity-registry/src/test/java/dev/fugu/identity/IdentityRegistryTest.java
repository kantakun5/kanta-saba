package dev.fugu.identity;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.PersonId;
import dev.fugu.contracts.ids.PrincipalId;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

    @Test
    void findActivePrincipalsReturnsSortedActiveRowsOnly() throws Exception {
        Path dbPath = tempDir.resolve("reverse.db");
        try (IdentityRegistry registry = new IdentityRegistry(dbPath)) {
            PersonId person1 = new PersonId("person-1");
            PersonId person2 = new PersonId("person-2");
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(new PrincipalId("mc:uuid-1"), person1));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(new PrincipalId("discord:111"), person1));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(new PrincipalId("inactive:1"), person1));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(new PrincipalId("tombstoned:1"), person1));
            assertEquals(
                    FuguErrorCode.OK,
                    registry.bind(new PrincipalId("mc:uuid-2"), person2));

            updateBinding(dbPath, "UPDATE person_bindings SET active = 0 WHERE principal_id = ?", "inactive:1");
            updateBinding(
                    dbPath,
                    "UPDATE person_bindings SET tombstoned = 1 WHERE principal_id = ?",
                    "tombstoned:1");

            List<PrincipalId> principals = registry.findActivePrincipals(person1);
            // principal_id ASC: "discord:111" < "mc:uuid-1"; inactive/tombstoned rows excluded.
            assertEquals(
                    List.of(new PrincipalId("discord:111"), new PrincipalId("mc:uuid-1")),
                    principals);
            assertThrows(
                    UnsupportedOperationException.class,
                    () -> principals.add(new PrincipalId("mc:extra")));
            assertTrue(registry.resolve(new PrincipalId("inactive:1")).isEmpty());
            assertTrue(registry.resolve(new PrincipalId("tombstoned:1")).isEmpty());

            assertEquals(
                    List.of(new PrincipalId("mc:uuid-2")),
                    registry.findActivePrincipals(person2));
            assertEquals(
                    List.of(), registry.findActivePrincipals(new PersonId("person-unknown")));
            assertThrows(
                    NullPointerException.class, () -> registry.findActivePrincipals(null));
        }
    }

    @Test
    void operationsAfterCloseFailAndDoubleCloseIsSafe() {
        IdentityRegistry registry = new IdentityRegistry(tempDir.resolve("closed.db"));
        assertEquals(
                FuguErrorCode.OK,
                registry.bind(new PrincipalId("mc:uuid-1"), new PersonId("person-1")));
        registry.close();
        assertDoesNotThrow(registry::close);
        assertThrows(
                IllegalStateException.class,
                () -> registry.resolve(new PrincipalId("mc:uuid-1")));
        assertThrows(
                IllegalStateException.class,
                () ->
                        registry.bind(
                                new PrincipalId("mc:uuid-2"), new PersonId("person-1")));
        assertThrows(
                IllegalStateException.class,
                () -> registry.findActivePrincipals(new PersonId("person-1")));
        assertThrows(IllegalStateException.class, registry::revision);
    }

    @Test
    void concurrentBindResolveAndReverseLookupStayConsistent() throws Exception {
        Path dbPath = tempDir.resolve("concurrent.db");
        int threads = 8;
        int iterations = 50;
        try (IdentityRegistry registry = new IdentityRegistry(dbPath)) {
            long initialRevision = registry.revision();
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int threadIndex = t;
                PersonId person = new PersonId("person-thread-" + threadIndex);
                futures.add(
                        pool.submit(
                                () -> {
                                    ready.countDown();
                                    start.await();
                                    for (int i = 0; i < iterations; i++) {
                                        PrincipalId principal =
                                                new PrincipalId(
                                                        "mc:thread-" + threadIndex + "-" + i);
                                        assertEquals(
                                                FuguErrorCode.OK,
                                                registry.bind(principal, person));
                                        // Idempotent re-bind of the same pair must stay OK.
                                        assertEquals(
                                                FuguErrorCode.OK,
                                                registry.bind(principal, person));
                                        assertEquals(
                                                person,
                                                registry.resolve(principal).orElseThrow());
                                        assertTrue(
                                                registry.findActivePrincipals(person)
                                                        .contains(principal));
                                        assertTrue(registry.revision() >= initialRevision);
                                    }
                                    return null;
                                }));
            }
            ready.await();
            start.countDown();
            try {
                for (Future<?> future : futures) {
                    // Any assertion or SQLException inside a worker fails the test here.
                    future.get(60, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            // Each iteration binds exactly one new principal (the re-bind is idempotent),
            // so revision advanced by threads * iterations from its initial value.
            assertEquals(
                    initialRevision + (long) threads * iterations, registry.revision());
            for (int t = 0; t < threads; t++) {
                PersonId person = new PersonId("person-thread-" + t);
                List<PrincipalId> expected = new ArrayList<>();
                for (int i = 0; i < iterations; i++) {
                    PrincipalId principal = new PrincipalId("mc:thread-" + t + "-" + i);
                    expected.add(principal);
                    assertEquals(person, registry.resolve(principal).orElseThrow());
                }
                expected.sort(Comparator.comparing(PrincipalId::value));
                assertEquals(expected, registry.findActivePrincipals(person));
            }
        }
    }

    private static void updateBinding(Path dbPath, String sql, String principalId)
            throws Exception {
        try (Connection connection =
                        DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
                PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, principalId);
            ps.executeUpdate();
        }
    }
}
